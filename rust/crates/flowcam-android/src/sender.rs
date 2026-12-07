//! Connection manager + media sender (phone side).

use crate::audio::AudioCapture;
use crate::types::*;
use flowcam_proto::abr::AbrController;
use flowcam_proto::keyframe::KeyframeLimiter;
use flowcam_proto::time::now_us;
use flowcam_proto::{
    flags, Capabilities, ControlMsg, Hello, LensInfo, MediaHeader, MediaKind, PhoneStatus,
    StreamInfo, PROTOCOL_VERSION,
};
use flowcam_transport::{quic, stream, Inbound, LinkKind, LinkTx, SendError};
use parking_lot::Mutex;
use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering::Relaxed};
use std::sync::Arc;
use std::time::Duration;
use tokio::runtime::Runtime;
use tokio::sync::mpsc;

/// USB media queue depth in frames. Small on purpose: latency > completeness.
const USB_MEDIA_QUEUE: usize = 3;

pub(crate) struct Shared {
    pub(crate) link: Mutex<Option<LinkTx>>,
    video_id: AtomicU32,
    audio_id: AtomicU32,
    need_sync: AtomicBool,
    running: AtomicBool,
    abr: Mutex<AbrController>,
    kf: Mutex<KeyframeLimiter>,
    listener: Box<dyn SenderListener>,
    config: Mutex<SenderConfig>,
    stream_info: Mutex<Option<StreamInfo>>,
    hevc: AtomicBool,
    frames_sent: AtomicU64,
    frames_dropped: AtomicU64,
    bytes_sent: AtomicU64,
    audio_packets: AtomicU64,
    /// RMS of the most recent 10ms mic frame, bit-packed f32 (no stable AtomicF32 in std) so the
    /// level meter on the phone's Live screen can read it lock-free from the stats-poll thread
    /// while the audio thread writes it in audio.rs's on_audio_ready.
    mic_level_bits: AtomicU32,
    last_report: Mutex<flowcam_proto::ReceiverReport>,
}

impl Shared {
    /// HOT PATH: called once per encoded video frame from the MediaCodec callback thread via JNI.
    pub(crate) fn push_video(&self, data: &[u8], pts_us: i64, codec_flags: u8) {
        let Some(link) = self.link.lock().clone() else {
            return;
        };
        let mut fl = codec_flags;
        if self.hevc.load(Relaxed) {
            fl |= flags::HEVC;
        }
        let is_key = fl & (flags::KEYFRAME | flags::CONFIG) != 0;

        // After any drop we must not send P-frames that reference missing data: wait for a sync frame.
        if self.need_sync.load(Relaxed) && !is_key {
            self.frames_dropped.fetch_add(1, Relaxed);
            return;
        }
        // Proactive drop: link is choking, sending more would only add latency.
        if !is_key && link.backlog_ratio() > 0.75 {
            self.drop_and_resync();
            return;
        }
        if is_key && self.need_sync.swap(false, Relaxed) {
            fl |= flags::DISCONTINUITY;
        }
        let id = self.video_id.fetch_add(1, Relaxed);
        match link.send_media(MediaHeader::new(MediaKind::Video, fl, id, pts_us), data) {
            Ok(()) => {
                self.frames_sent.fetch_add(1, Relaxed);
                self.bytes_sent.fetch_add(data.len() as u64, Relaxed);
            }
            Err(SendError::Backlog) => self.drop_and_resync(),
            Err(_) => {}
        }
    }

    pub(crate) fn push_audio(&self, opus: &[u8], pts_us: i64) {
        let Some(link) = self.link.lock().clone() else {
            return;
        };
        let id = self.audio_id.fetch_add(1, Relaxed);
        if link
            .send_media(MediaHeader::new(MediaKind::Audio, 0, id, pts_us), opus)
            .is_ok()
        {
            self.audio_packets.fetch_add(1, Relaxed);
        }
    }

    pub(crate) fn set_mic_level(&self, rms: f32) {
        self.mic_level_bits.store(rms.to_bits(), Relaxed);
    }

    fn mic_level(&self) -> f32 {
        f32::from_bits(self.mic_level_bits.load(Relaxed))
    }

    fn drop_and_resync(&self) {
        self.frames_dropped.fetch_add(1, Relaxed);
        self.need_sync.store(true, Relaxed);
        self.request_keyframe(false);
    }

    fn request_keyframe(&self, force: bool) {
        let now = now_us();
        let ok = {
            let mut kf = self.kf.lock();
            if force {
                kf.force(now);
                true
            } else {
                kf.should_request(now)
            }
        };
        if ok {
            self.listener.on_keyframe_request();
        }
    }
}

#[derive(uniffi::Object)]
pub struct FlowSender {
    pub(crate) shared: Arc<Shared>,
    rt: Mutex<Option<Runtime>>,
    audio: Mutex<Option<AudioCapture>>,
}

#[uniffi::export]
impl FlowSender {
    #[uniffi::constructor]
    pub fn new(config: SenderConfig, listener: Box<dyn SenderListener>) -> Arc<Self> {
        let abr = AbrController::new(
            config.min_bitrate_bps,
            config.max_bitrate_bps,
            config.start_bitrate_bps,
        );
        Arc::new(Self {
            shared: Arc::new(Shared {
                link: Mutex::new(None),
                video_id: AtomicU32::new(0),
                audio_id: AtomicU32::new(0),
                need_sync: AtomicBool::new(true),
                running: AtomicBool::new(false),
                abr: Mutex::new(abr),
                kf: Mutex::new(KeyframeLimiter::new(300_000)),
                listener,
                config: Mutex::new(config),
                stream_info: Mutex::new(None),
                hevc: AtomicBool::new(false),
                frames_sent: AtomicU64::new(0),
                frames_dropped: AtomicU64::new(0),
                bytes_sent: AtomicU64::new(0),
                audio_packets: AtomicU64::new(0),
                mic_level_bits: AtomicU32::new(0f32.to_bits()),
                last_report: Mutex::new(Default::default()),
            }),
            rt: Mutex::new(None),
            audio: Mutex::new(None),
        })
    }

    /// Opaque pointer for the JNI hot path (NativeBridge.pushVideo). Valid while this object lives.
    pub fn native_handle(&self) -> u64 {
        Arc::as_ptr(&self.shared) as u64
    }

    pub fn start(&self) {
        let mut rt = self.rt.lock();
        if rt.is_some() {
            return;
        }
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("flowcam-net")
            .enable_all()
            .build()
            .expect("tokio runtime");
        self.shared.running.store(true, Relaxed);
        runtime.spawn(connection_loop(self.shared.clone()));
        *rt = Some(runtime);
    }

    pub fn stop(&self) {
        self.stop_audio();
        self.shared.running.store(false, Relaxed);
        if let Some(l) = self.shared.link.lock().take() {
            let _ = l.send_control(ControlMsg::Bye);
        }
        if let Some(rt) = self.rt.lock().take() {
            rt.shutdown_timeout(Duration::from_millis(300));
        }
        self.shared
            .listener
            .on_state(LinkState::Idle, String::new());
    }

    pub fn update_config(&self, config: SenderConfig) {
        if let Some(b) = self
            .shared
            .abr
            .lock()
            .set_limits(config.min_bitrate_bps, config.max_bitrate_bps)
        {
            self.shared.listener.on_bitrate(b);
        }
        *self.shared.config.lock() = config;
    }

    /// Call whenever the encoder (re)starts. Also forces a keyframe so OBS resyncs instantly.
    pub fn set_stream_info(&self, info: EncoderInfo) {
        self.shared
            .hevc
            .store(info.codec == VideoCodec::Hevc, Relaxed);
        let si = StreamInfo {
            codec: info.codec.into(),
            width: info.width,
            height: info.height,
            fps: info.fps,
            rotation_deg: info.rotation_deg,
        };
        if let Some(l) = self.shared.link.lock().as_ref() {
            let _ = l.send_control(ControlMsg::StreamInfo(si.clone()));
        }
        *self.shared.stream_info.lock() = Some(si);
        self.shared.need_sync.store(true, Relaxed);
    }

    /// Thermal / battery cap from ThermalGovernor.kt.
    pub fn set_bitrate_ceiling(&self, bps: u32) {
        if let Some(b) = self.shared.abr.lock().set_ceiling(bps) {
            self.shared.listener.on_bitrate(b);
        }
    }

    /// User-facing quality/latency bias (Settings -> Connection). No immediate bitrate change —
    /// unlike set_bitrate_ceiling, this only affects how the ABR reacts to the *next* report.
    pub fn set_abr_bias(&self, bias: AbrBias) {
        self.shared.abr.lock().set_bias(bias.into());
    }

    pub fn report_health(&self, h: PhoneHealth) {
        if let Some(l) = self.shared.link.lock().as_ref() {
            let _ = l.send_control(ControlMsg::PhoneStatus(PhoneStatus {
                thermal: h.thermal_status,
                thermal_headroom: h.thermal_headroom,
                battery_pct: h.battery_pct,
                charging: h.charging,
                encoder_bitrate_bps: h.encoder_bitrate_bps,
                fps: h.fps,
            }));
        }
    }

    /// Low-latency mic capture (Oboe/AAudio, exclusive, 48 kHz mono) -> Opus 10 ms frames.
    pub fn start_audio(&self, unprocessed: bool) -> bool {
        let mut a = self.audio.lock();
        if a.is_some() {
            return true;
        }
        match AudioCapture::start(self.shared.clone(), unprocessed) {
            Ok(c) => {
                *a = Some(c);
                true
            }
            Err(e) => {
                tracing::warn!("audio start failed: {e}");
                false
            }
        }
    }

    pub fn stop_audio(&self) {
        self.audio.lock().take();
        self.shared.set_mic_level(0.0);
    }

    pub fn stats(&self) -> SenderStats {
        let s = &self.shared;
        let link = s.link.lock().clone();
        let r = s.last_report.lock().clone();
        SenderStats {
            frames_sent: s.frames_sent.load(Relaxed),
            frames_dropped: s.frames_dropped.load(Relaxed),
            bytes_sent: s.bytes_sent.load(Relaxed),
            audio_packets: s.audio_packets.load(Relaxed),
            bitrate_target_bps: s.abr.lock().current(),
            rtt_ms: link.as_ref().and_then(|l| l.rtt_us()).unwrap_or(0) as f32 / 1000.0,
            remote_loss_permille: r.loss_permille,
            remote_jitter_ms: r.jitter_us as f32 / 1000.0,
            remote_buffer_ms: r.target_delay_us as f32 / 1000.0,
            backlog: link.map(|l| l.backlog_ratio()).unwrap_or(0.0),
            mic_level: s.mic_level(),
        }
    }
}

impl Drop for FlowSender {
    fn drop(&mut self) {
        self.shared.running.store(false, Relaxed);
        if let Some(rt) = self.rt.lock().take() {
            rt.shutdown_background();
        }
    }
}

// ---------------------------------------------------------------------------------------------

type Link = (LinkTx, mpsc::Receiver<Inbound>);

async fn connection_loop(s: Arc<Shared>) {
    let quic_ep = quic::client_endpoint().ok();
    let mut backoff = Duration::from_millis(250);
    while s.running.load(Relaxed) {
        match connect_once(&s, quic_ep.as_ref()).await {
            Ok((tx, rx)) => {
                backoff = Duration::from_millis(250);
                run_session(&s, tx, rx).await;
                *s.link.lock() = None;
                if s.running.load(Relaxed) {
                    s.listener
                        .on_state(LinkState::Disconnected, "link lost, reconnecting".into());
                }
            }
            Err(e) => s.listener.on_state(LinkState::Disconnected, e),
        }
        tokio::time::sleep(backoff).await;
        backoff = (backoff * 2).min(Duration::from_secs(2));
    }
}

async fn connect_once(s: &Arc<Shared>, ep: Option<&quinn::Endpoint>) -> Result<Link, String> {
    let cfg = s.config.lock().clone();
    if matches!(cfg.mode, ConnectMode::Auto | ConnectMode::Usb) {
        s.listener.on_state(LinkState::Connecting, "USB".into());
        // `adb reverse tcp:P tcp:P` (run automatically by the OBS plugin) maps phone localhost -> PC.
        let addr = SocketAddr::from(([127, 0, 0, 1], cfg.port));
        match tokio::time::timeout(
            Duration::from_millis(300),
            stream::connect(addr, USB_MEDIA_QUEUE),
        )
        .await
        {
            Ok(Ok(l)) => return Ok(l),
            _ if cfg.mode == ConnectMode::Usb => {
                return Err("USB: OBS not reachable via adb reverse".into())
            }
            _ => {}
        }
    }
    let ep = ep.ok_or("QUIC unavailable")?;
    let (addr, fp) = match &cfg.pairing {
        Some(p) => (
            format!("{}:{}", p.host, p.port)
                .parse::<SocketAddr>()
                .map_err(|e| e.to_string())?,
            // Manual IP entry has no fingerprint: trust-on-first-use, the PIN still authorizes.
            Some(p.fingerprint.clone()).filter(|f| !f.is_empty()),
        ),
        None => {
            s.listener.on_state(LinkState::Searching, "mDNS".into());
            let hosts = tokio::task::spawn_blocking(|| {
                flowcam_transport::discovery::browse(Duration::from_millis(1500))
            })
            .await
            .map_err(|e| e.to_string())?;
            let h = hosts
                .into_iter()
                .next()
                .ok_or("no OBS found on this network")?;
            (
                SocketAddr::new(*h.addrs.first().ok_or("no address")?, h.port),
                h.fingerprint,
            )
        }
    };
    s.listener.on_state(LinkState::Connecting, addr.to_string());
    tokio::time::timeout(
        Duration::from_secs(3),
        quic::connect(ep, addr, fp.as_deref()),
    )
    .await
    .map_err(|_| "Wi-Fi connect timeout".to_string())?
    .map_err(|e| e.to_string())
}

async fn run_session(s: &Arc<Shared>, tx: LinkTx, mut rx: mpsc::Receiver<Inbound>) {
    let cfg = s.config.lock().clone();
    let caps = Capabilities {
        max_width: cfg.caps.max_width,
        max_height: cfg.caps.max_height,
        max_fps: cfg.caps.max_fps,
        hevc: cfg.caps.hevc,
        low_latency_encoder: cfg.caps.low_latency_encoder,
        high_speed_fps: cfg.caps.high_speed_fps.clone(),
        lenses: cfg
            .caps
            .lenses
            .iter()
            .map(|l| LensInfo {
                id: l.id.clone(),
                label: l.label.clone(),
            })
            .collect(),
        zoom_max: cfg.caps.zoom_max,
        torch: cfg.caps.torch,
        ois: cfg.caps.ois,
    };
    let _ = tx.send_control(ControlMsg::Hello(Hello {
        protocol_version: PROTOCOL_VERSION,
        device_id: cfg.device_id.clone(),
        device_name: cfg.device_name.clone(),
        model: cfg.model.clone(),
        pair_token: cfg.pairing.as_ref().map(|p| p.token.clone()),
        caps,
    }));

    // Wait for Welcome.
    let welcome = tokio::time::timeout(Duration::from_secs(3), async {
        while let Some(m) = rx.recv().await {
            match m {
                Inbound::Control(ControlMsg::Welcome { accepted, reason }) => {
                    return Some((accepted, reason))
                }
                Inbound::Closed(_) => return None,
                _ => {}
            }
        }
        None
    })
    .await;
    match welcome {
        Ok(Some((true, _))) => {}
        Ok(Some((false, reason))) => {
            s.listener
                .on_state(LinkState::Rejected, reason.unwrap_or_default());
            tokio::time::sleep(Duration::from_secs(3)).await;
            return;
        }
        _ => return,
    }

    if let Some(si) = s.stream_info.lock().clone() {
        let _ = tx.send_control(ControlMsg::StreamInfo(si));
    }
    *s.link.lock() = Some(tx.clone());
    s.need_sync.store(true, Relaxed);
    s.listener.on_state(
        if tx.kind == LinkKind::Usb {
            LinkState::ConnectedUsb
        } else {
            LinkState::ConnectedWifi
        },
        String::new(),
    );
    s.request_keyframe(true);

    while let Some(m) = rx.recv().await {
        match m {
            Inbound::Control(c) => match c {
                ControlMsg::Ping { t0_us } => {
                    let t = now_us();
                    let _ = tx.send_control(ControlMsg::Pong {
                        t0_us,
                        t1_us: t,
                        t2_us: now_us(),
                    });
                }
                ControlMsg::ReceiverReport(r) => {
                    let backlog = tx.backlog_ratio();
                    let nb =
                        s.abr
                            .lock()
                            .on_report(r.loss_permille, r.jitter_us, backlog, now_us());
                    if let Some(b) = nb {
                        s.listener.on_bitrate(b);
                    }
                    *s.last_report.lock() = r;
                }
                ControlMsg::RequestKeyframe => {
                    s.need_sync.store(true, Relaxed);
                    s.request_keyframe(false);
                }
                ControlMsg::Configure(c) => {
                    if let Some(b) = s
                        .abr
                        .lock()
                        .set_limits(c.min_bitrate_bps, c.max_bitrate_bps)
                    {
                        s.listener.on_bitrate(b);
                    }
                    s.listener.on_configure(c.into());
                }
                ControlMsg::Camera(c) => s.listener.on_camera_command(c.into()),
                ControlMsg::Bye => break,
                _ => {}
            },
            Inbound::Closed(_) => break,
            Inbound::Media(_) => {}
        }
    }
}
