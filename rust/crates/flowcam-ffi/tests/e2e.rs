//! End-to-end: a fake phone connects to a real hub over USB (TCP) and Wi-Fi (QUIC),
//! sends video + Opus audio, and the C callbacks receive it. Also checks pairing rejection.

use flowcam_ffi::*;
use flowcam_proto::{
    flags, Capabilities, ControlMsg, Hello, MediaHeader, MediaKind, PROTOCOL_VERSION,
};
use flowcam_transport::identity::parse_pairing_uri;
use flowcam_transport::{quic, stream, Inbound, LinkTx, SendError};
use std::ffi::CString;
use std::os::raw::c_void;
use std::sync::atomic::{AtomicU32, AtomicUsize, Ordering};
use std::time::Duration;
use tokio::sync::mpsc;

#[derive(Default)]
struct Counters {
    video: AtomicUsize,
    video_bytes: AtomicUsize,
    audio_samples: AtomicUsize,
    state: AtomicU32,
}

extern "C" fn on_video(user: *mut c_void, _d: *const u8, len: usize, _pts: i64, _f: u32) {
    let c = unsafe { &*(user as *const Counters) };
    c.video.fetch_add(1, Ordering::SeqCst);
    c.video_bytes.fetch_add(len, Ordering::SeqCst);
}
extern "C" fn on_audio(
    user: *mut c_void,
    _p: *const f32,
    frames: usize,
    _c: u32,
    _r: u32,
    _pts: i64,
) {
    let c = unsafe { &*(user as *const Counters) };
    c.audio_samples.fetch_add(frames, Ordering::SeqCst);
}
extern "C" fn on_state(user: *mut c_void, state: i32, _link: i32) {
    let c = unsafe { &*(user as *const Counters) };
    c.state.store(state as u32, Ordering::SeqCst);
}

fn hello(id: &str, token: Option<String>) -> ControlMsg {
    ControlMsg::Hello(Hello {
        protocol_version: PROTOCOL_VERSION,
        device_id: id.into(),
        device_name: "Test Phone".into(),
        model: "Pixel Test".into(),
        pair_token: token,
        caps: Capabilities {
            max_width: 1920,
            max_height: 1080,
            max_fps: 60,
            ..Default::default()
        },
    })
}

async fn handshake(tx: &LinkTx, rx: &mut mpsc::Receiver<Inbound>, msg: ControlMsg) -> bool {
    tx.send_control(msg).unwrap();
    loop {
        match tokio::time::timeout(Duration::from_secs(3), rx.recv())
            .await
            .unwrap()
        {
            Some(Inbound::Control(ControlMsg::Welcome { accepted, .. })) => return accepted,
            Some(Inbound::Closed(_)) | None => return false,
            _ => {}
        }
    }
}

/// send_media never blocks — it returns Backlog instead of queueing when the writer task is
/// momentarily behind (by design: see flowcam-transport's LinkTx::send_media doc comment).
/// Production handles that by dropping the frame and resyncing on the next keyframe; this test
/// instead retries briefly, since what it actually wants to assert is "the data arrives", and a
/// CI runner being a bit slower than a dev machine to drain an 8-slot queue under a tight,
/// backpressure-blind send loop isn't a real bug — it's exactly the race this API is documented
/// to allow.
async fn send_retry(tx: &LinkTx, hdr: MediaHeader, payload: &[u8]) {
    for attempt in 0..200 {
        match tx.send_media(hdr, payload) {
            Ok(()) => return,
            Err(SendError::Backlog) if attempt < 199 => {
                tokio::time::sleep(Duration::from_millis(2)).await;
            }
            Err(e) => panic!("send_media failed after {attempt} attempts: {e:?}"),
        }
    }
}

async fn pump(tx: &LinkTx, rx: &mut mpsc::Receiver<Inbound>, frames: u32, frame_size: usize) {
    let enc = audiopus::coder::Encoder::new(
        audiopus::SampleRate::Hz48000,
        audiopus::Channels::Mono,
        audiopus::Application::LowDelay,
    )
    .unwrap();
    let mut opus = vec![0u8; 1500];
    let video = vec![0xABu8; frame_size];
    for i in 0..frames {
        // answer pings so clock sync works
        while let Ok(m) = rx.try_recv() {
            if let Inbound::Control(ControlMsg::Ping { t0_us }) = m {
                let t = flowcam_proto::time::now_us();
                tx.send_control(ControlMsg::Pong {
                    t0_us,
                    t1_us: t,
                    t2_us: t,
                })
                .unwrap();
            }
        }
        let fl = if i == 0 { flags::KEYFRAME } else { 0 };
        let pts = i as i64 * 33_333;
        send_retry(tx, MediaHeader::new(MediaKind::Video, fl, i, pts), &video).await;
        for k in 0..3 {
            let n = enc.encode_float(&[0.0f32; 480][..], &mut opus[..]).unwrap();
            send_retry(
                tx,
                MediaHeader::new(MediaKind::Audio, 0, i * 3 + k, pts + k as i64 * 10_000),
                &opus[..n],
            )
            .await;
        }
        tokio::time::sleep(Duration::from_millis(5)).await;
    }
}

#[test]
fn usb_and_wifi_end_to_end() {
    let dir = std::env::temp_dir().join(format!("flowcam-e2e-{}", std::process::id()));
    let data_dir = CString::new(dir.to_string_lossy().as_bytes()).unwrap();
    let name = CString::new("E2E OBS").unwrap();
    let port = 40_000 + (std::process::id() % 20_000) as u16;
    let cfg = FlowcamHubConfig {
        port,
        data_dir: data_dir.as_ptr(),
        instance_name: name.as_ptr(),
    };
    let hub = unsafe { flowcam_hub_start(&cfg) };
    assert!(!hub.is_null());

    let counters = Box::new(Counters::default());
    let cbs = FlowcamCallbacks {
        user: &*counters as *const Counters as *mut c_void,
        on_video: Some(on_video),
        on_audio: Some(on_audio),
        on_state: Some(on_state),
        on_stream_info: None,
    };
    let sess = unsafe { flowcam_session_open(hub, std::ptr::null(), &cbs) };

    let mut buf = vec![0 as std::os::raw::c_char; 512];
    unsafe { flowcam_hub_pairing_uri(hub, buf.as_mut_ptr(), buf.len()) };
    let uri = unsafe { std::ffi::CStr::from_ptr(buf.as_ptr()) }
        .to_string_lossy()
        .into_owned();
    let pairing = parse_pairing_uri(&uri).expect("pairing uri");

    let rt = tokio::runtime::Runtime::new().unwrap();
    rt.block_on(async {
        // ---- USB path (trusted, no token)
        let (tx, mut rx) = stream::connect(([127, 0, 0, 1], port).into(), 8)
            .await
            .unwrap();
        assert!(handshake(&tx, &mut rx, hello("phone-usb", None)).await);
        tokio::time::sleep(Duration::from_millis(100)).await;
        assert_eq!(counters.state.load(Ordering::SeqCst), 1);
        pump(&tx, &mut rx, 30, 50_000).await;
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert_eq!(counters.video.load(Ordering::SeqCst), 30);
        assert_eq!(counters.video_bytes.load(Ordering::SeqCst), 30 * 50_000);
        assert_eq!(counters.audio_samples.load(Ordering::SeqCst), 90 * 480);
        let mut st = FlowcamStats::default();
        unsafe { flowcam_session_stats(sess, &mut st) };
        assert!(st.connected && st.link == 1);
        drop(tx);
        drop(rx);
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert_eq!(
            counters.state.load(Ordering::SeqCst),
            0,
            "disconnect reported"
        );

        // ---- Wi-Fi path: wrong token rejected
        let ep = quic::client_endpoint().unwrap();
        let addr = ([127, 0, 0, 1], port).into();
        let (tx, mut rx) = quic::connect(&ep, addr, Some(&pairing.fingerprint))
            .await
            .unwrap();
        assert!(!handshake(&tx, &mut rx, hello("phone-wifi", Some("000000x".into()))).await);

        // ---- Wi-Fi path: correct token, 200 KB frames get fragmented into datagrams
        let (tx, mut rx) = quic::connect(&ep, addr, Some(&pairing.fingerprint))
            .await
            .unwrap();
        assert!(
            handshake(
                &tx,
                &mut rx,
                hello("phone-wifi", Some(pairing.token.clone()))
            )
            .await
        );
        tokio::time::sleep(Duration::from_millis(100)).await;
        let before = counters.video.load(Ordering::SeqCst);
        pump(&tx, &mut rx, 20, 200_000).await;
        tokio::time::sleep(Duration::from_millis(500)).await;
        let got = counters.video.load(Ordering::SeqCst) - before;
        assert!(got >= 18, "wifi frames received: {got}");
        let mut out = 0i64;
        assert!(
            unsafe { flowcam_session_remote_to_local_us(sess, 1_000, &mut out) },
            "clock synced"
        );

        // ---- wrong fingerprint is refused by the phone
        let bad = "00".repeat(32);
        assert!(quic::connect(&ep, addr, Some(&bad)).await.is_err());
    });

    unsafe {
        flowcam_session_close(sess);
        flowcam_hub_stop(hub);
    }
    let _ = std::fs::remove_dir_all(dir);
}
