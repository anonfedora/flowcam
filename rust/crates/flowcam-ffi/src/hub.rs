//! Receiver hub (runs inside OBS).
//!
//! One hub per OBS process listens on:
//!   * TCP 127.0.0.1:PORT  – USB phones via `adb reverse` (trusted: adb already authorized them)
//!   * UDP 0.0.0.0:PORT    – QUIC for Wi-Fi phones (pairing token + pinned cert required)
//! and advertises itself over mDNS. Any number of phones can connect; each OBS source
//! ("session") binds to one device id, or "" = first free device (auto).
//! Sessions survive phone disconnects: when the phone comes back it re-binds and a keyframe
//! is requested immediately, so there is no black screen after reconnect.

use crate::session::{ConnMetrics, SessionInner};
use audiopus::coder::Decoder as OpusDecoder;
use flowcam_proto::frag::{Event, Reassembler};
use flowcam_proto::keyframe::KeyframeLimiter;
use flowcam_proto::time::now_us;
use flowcam_proto::{
    flags, Capabilities, ControlMsg, Hello, MediaHeader, MediaKind, PhoneStatus, ReceiverReport,
    PROTOCOL_VERSION,
};
use flowcam_transport::identity::Identity;
use flowcam_transport::{discovery, quic, stream, Inbound, LinkKind, LinkTx};
use parking_lot::Mutex;
use std::collections::HashSet;
use std::net::SocketAddr;
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
use std::sync::Arc;
use std::time::Duration;
use tokio::runtime::Runtime;
use tokio::sync::mpsc;

pub struct DeviceEntry {
    pub id: String,
    pub name: String,
    pub model: String,
    pub link: LinkKind,
    pub caps: Capabilities,
    pub status: Arc<Mutex<PhoneStatus>>,
    conn_id: u64,
}

pub struct HubInner {
    pub identity: Identity,
    pub port: u16,
    pub instance_name: String,
    pub devices: Mutex<Vec<DeviceEntry>>,
    pub sessions: Mutex<Vec<Arc<SessionInner>>>,
    pub generation: AtomicU64,
    next_conn: AtomicU64,
}

impl HubInner {
    pub fn bump(&self) {
        self.generation.fetch_add(1, Relaxed);
    }

    /// Lock order everywhere: sessions -> devices.
    fn resolve(&self, device_id: &str) -> Option<Arc<SessionInner>> {
        let sessions = self.sessions.lock();
        if let Some(s) = sessions.iter().find(|s| *s.device_id.lock() == device_id) {
            return Some(s.clone());
        }
        let claimed: HashSet<String> = sessions
            .iter()
            .map(|s| s.device_id.lock().clone())
            .filter(|d| !d.is_empty())
            .collect();
        let devices = self.devices.lock();
        let first_free = devices.iter().find(|d| !claimed.contains(&d.id))?;
        if first_free.id == device_id {
            sessions
                .iter()
                .find(|s| s.device_id.lock().is_empty())
                .cloned()
        } else {
            None
        }
    }
}

pub struct Hub {
    pub inner: Arc<HubInner>,
    rt: Option<Runtime>,
    _adv: Option<discovery::Advertiser>,
}

impl Drop for Hub {
    fn drop(&mut self) {
        if let Some(rt) = self.rt.take() {
            rt.shutdown_timeout(Duration::from_millis(500));
        }
    }
}

impl Hub {
    pub fn start(port: u16, data_dir: &Path, instance_name: String) -> Result<Self, String> {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("flowcam-hub")
            .enable_all()
            .build()
            .map_err(|e| e.to_string())?;
        let identity = Identity::load_or_create(data_dir).map_err(|e| e.to_string())?;
        let inner = Arc::new(HubInner {
            identity,
            port,
            instance_name,
            devices: Mutex::new(Vec::new()),
            sessions: Mutex::new(Vec::new()),
            generation: AtomicU64::new(1),
            next_conn: AtomicU64::new(1),
        });

        let tcp = rt
            .block_on(tokio::net::TcpListener::bind(SocketAddr::from((
                [127, 0, 0, 1],
                port,
            ))))
            .map_err(|e| format!("USB listener on 127.0.0.1:{port}: {e}"))?;
        let quic_ep = {
            let _g = rt.enter();
            quic::server_endpoint(SocketAddr::from(([0, 0, 0, 0], port)), &inner.identity)
        };

        {
            let inner = inner.clone();
            rt.spawn(async move {
                loop {
                    match tcp.accept().await {
                        Ok((s, _)) => {
                            let (tx, rx) = stream::spawn(s, 64);
                            tokio::spawn(handle_conn(inner.clone(), tx, rx, true));
                        }
                        Err(e) => {
                            tracing::warn!("usb accept: {e}");
                            tokio::time::sleep(Duration::from_millis(200)).await;
                        }
                    }
                }
            });
        }
        let adv = match quic_ep {
            Ok(ep) => {
                let i2 = inner.clone();
                rt.spawn(async move {
                    while let Some(incoming) = ep.accept().await {
                        let inner = i2.clone();
                        tokio::spawn(async move {
                            match quic::accept(incoming).await {
                                Ok((tx, rx)) => handle_conn(inner, tx, rx, false).await,
                                Err(e) => tracing::info!("wifi handshake failed: {e}"),
                            }
                        });
                    }
                });
                discovery::advertise(&inner.instance_name, port, &inner.identity.fingerprint)
                    .map_err(|e| tracing::warn!("mDNS advertise failed: {e}"))
                    .ok()
            }
            Err(e) => {
                tracing::warn!("Wi-Fi (QUIC) disabled: {e}");
                None
            }
        };
        tracing::info!("FlowCam hub listening on port {port} (USB tcp + Wi-Fi quic)");
        Ok(Self {
            inner,
            rt: Some(rt),
            _adv: adv,
        })
    }
}

async fn wait_hello(rx: &mut mpsc::Receiver<Inbound>) -> Option<Hello> {
    tokio::time::timeout(Duration::from_secs(3), async {
        while let Some(m) = rx.recv().await {
            match m {
                Inbound::Control(ControlMsg::Hello(h)) => return Some(h),
                Inbound::Closed(_) => return None,
                _ => {}
            }
        }
        None
    })
    .await
    .ok()
    .flatten()
}

struct Bound {
    session: Arc<SessionInner>,
}

async fn handle_conn(
    hub: Arc<HubInner>,
    tx: LinkTx,
    mut rx: mpsc::Receiver<Inbound>,
    trusted: bool,
) {
    let Some(hello) = wait_hello(&mut rx).await else {
        return;
    };
    let reject = |reason: &str| {
        let _ = tx.send_control(ControlMsg::Welcome {
            accepted: false,
            reason: Some(reason.into()),
        });
    };
    if hello.protocol_version != PROTOCOL_VERSION {
        reject("protocol version mismatch: update the app or the OBS plugin");
        return;
    }
    if !trusted && hello.pair_token.as_deref() != Some(hub.identity.pair_token.as_str()) {
        reject("pairing required: scan the QR code in OBS > Tools > FlowCam Pairing");
        return;
    }
    let _ = tx.send_control(ControlMsg::Welcome {
        accepted: true,
        reason: None,
    });

    let conn_id = hub.next_conn.fetch_add(1, Relaxed);
    let device_id = hello.device_id.clone();
    let status = Arc::new(Mutex::new(PhoneStatus::default()));
    {
        let mut devs = hub.devices.lock();
        devs.retain(|d| d.id != device_id); // reconnect replaces the stale entry
        devs.push(DeviceEntry {
            id: device_id.clone(),
            name: hello.device_name.clone(),
            model: hello.model.clone(),
            link: tx.kind,
            caps: hello.caps.clone(),
            status: status.clone(),
            conn_id,
        });
    }
    hub.bump();
    tracing::info!(
        "phone connected: {} ({}) via {:?}",
        hello.device_name,
        hello.model,
        tx.kind
    );

    let metrics = Arc::new(ConnMetrics::new(tx.kind, status));
    let mut reasm_v = Reassembler::new(60_000);
    let mut reasm_a = Reassembler::new(40_000);
    let mut opus = OpusDecoder::new(audiopus::SampleRate::Hz48000, audiopus::Channels::Mono).ok();
    let mut pcm = vec![0f32; 5760];
    let mut last_audio_pts: i64 = 0;
    let mut kf = KeyframeLimiter::new(500_000);
    let mut bound: Option<Bound> = None;
    let mut seen_gen = 0u64;
    let mut ev_v = Vec::with_capacity(16);
    let mut ev_a = Vec::with_capacity(16);
    let (mut last_frames, mut last_lost) = (0u64, 0u64);

    let mut ping = tokio::time::interval(Duration::from_millis(500));
    let mut report = tokio::time::interval(Duration::from_millis(250));
    let mut gap_tick = tokio::time::interval(Duration::from_millis(15));
    for t in [&mut ping, &mut report, &mut gap_tick] {
        t.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    }

    loop {
        // (Re)bind to the right OBS source whenever sessions or devices change.
        let gen = hub.generation.load(Relaxed);
        if gen != seen_gen {
            seen_gen = gen;
            let want = hub.resolve(&device_id);
            let same = match (&bound, &want) {
                (Some(b), Some(w)) => Arc::ptr_eq(&b.session, w),
                (None, None) => true,
                _ => false,
            };
            if !same {
                if let Some(b) = bound.take() {
                    b.session.detach(conn_id);
                }
                if let Some(s) = want {
                    s.attach(conn_id, metrics.clone(), tx.clone());
                    reasm_v.reset();
                    metrics.jitter.lock().reset();
                    let _ = tx.send_control(ControlMsg::RequestKeyframe);
                    kf.force(now_us());
                    bound = Some(Bound { session: s });
                }
            }
        }

        ev_v.clear();
        ev_a.clear();
        tokio::select! {
            m = rx.recv() => match m {
                Some(Inbound::Media(buf)) => {
                    let Ok((h, payload)) = MediaHeader::parse(&buf) else { continue };
                    let now = now_us();
                    match h.kind {
                        MediaKind::Video => reasm_v.push(h, payload, now, &mut ev_v),
                        MediaKind::Audio => reasm_a.push(h, payload, now, &mut ev_a),
                    }
                }
                Some(Inbound::Control(c)) => match c {
                    ControlMsg::Pong { t0_us, t1_us, t2_us } => {
                        metrics.clock.lock().add(t0_us, t1_us, t2_us, now_us());
                    }
                    ControlMsg::PhoneStatus(s) => *metrics.status.lock() = s,
                    ControlMsg::StreamInfo(si) => {
                        if let Some(b) = &bound { b.session.stream_info(&si); }
                        *metrics.info.lock() = Some(si);
                    }
                    ControlMsg::Bye => break,
                    _ => {}
                },
                Some(Inbound::Closed(_)) | None => break,
            },
            _ = ping.tick() => { let _ = tx.send_control(ControlMsg::Ping { t0_us: now_us() }); }
            _ = gap_tick.tick() => {
                let now = now_us();
                reasm_v.tick(now, &mut ev_v);
                reasm_a.tick(now, &mut ev_a);
            }
            _ = report.tick() => {
                let (f, l) = (reasm_v.stats.frames, reasm_v.stats.lost);
                let (df, dl) = (f - last_frames, l - last_lost);
                (last_frames, last_lost) = (f, l);
                let loss = (dl * 1000).checked_div(df + dl).unwrap_or(0) as u16;
                let target = bound.as_ref().map_or(0, |b| b.session.target_delay_us());
                let jitter = metrics.jitter.lock().jitter_us();
                metrics.update_window(df, dl, loss, jitter, target, tx.rtt_us());
                let _ = tx.send_control(ControlMsg::ReceiverReport(ReceiverReport {
                    loss_permille: loss,
                    jitter_us: jitter,
                    target_delay_us: target,
                    frames_received: df as u32,
                    decode_errors: metrics.take_decode_errors(),
                }));
            }
        }

        for ev in ev_v.drain(..) {
            match ev {
                Event::Frame(fr) => {
                    metrics.on_video(fr.data.len(), fr.pts_us, now_us());
                    if fr.flags & flags::DISCONTINUITY != 0 {
                        metrics.jitter.lock().reset();
                    }
                    if let Some(b) = &bound {
                        b.session.video(&fr.data, fr.pts_us, fr.flags);
                    }
                }
                // Lost video frame: decoder references are broken until the next IDR
                // (or until intra-refresh heals it). Ask for one, rate limited.
                Event::Lost { .. } => {
                    if kf.should_request(now_us()) {
                        let _ = tx.send_control(ControlMsg::RequestKeyframe);
                    }
                }
            }
        }
        for ev in ev_a.drain(..) {
            let Some(b) = &bound else { continue };
            let Some(dec) = opus.as_mut() else { continue };
            match ev {
                Event::Frame(fr) => {
                    last_audio_pts = fr.pts_us;
                    if let Ok(n) = dec.decode_float(Some(&fr.data[..]), &mut pcm[..], false) {
                        b.session.audio(&pcm[..n], fr.pts_us);
                    }
                }
                // Lost audio packet: Opus packet-loss concealment fills the 10 ms gap.
                Event::Lost { count, .. } => {
                    for _ in 0..count {
                        last_audio_pts += 10_000;
                        if let Ok(n) = dec.decode_float(None::<&[u8]>, &mut pcm[..480], false) {
                            b.session.audio(&pcm[..n], last_audio_pts);
                        }
                    }
                }
            }
        }
    }

    if let Some(b) = bound.take() {
        b.session.detach(conn_id);
    }
    hub.devices.lock().retain(|d| d.conn_id != conn_id);
    hub.bump();
    tracing::info!("phone disconnected: {}", hello.device_name);
}
