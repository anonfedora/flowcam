//! One OBS source <-> one phone binding, plus per-connection metrics.

use crate::ffi_types::FlowcamCallbacks;
use flowcam_proto::clock::ClockSync;
use flowcam_proto::jitter::JitterEstimator;
use flowcam_proto::{Codec, ControlMsg, LatencyMode, PhoneStatus, StreamConfig, StreamInfo};
use flowcam_transport::{LinkKind, LinkTx};
use parking_lot::Mutex;
use std::sync::atomic::{AtomicU32, AtomicU64, AtomicU8, Ordering::Relaxed};
use std::sync::Arc;

pub struct ConnMetrics {
    pub link: LinkKind,
    pub clock: Mutex<ClockSync>,
    pub jitter: Mutex<JitterEstimator>,
    pub status: Arc<Mutex<PhoneStatus>>,
    pub info: Mutex<Option<StreamInfo>>,
    bytes_window: AtomicU64,
    frames_total: AtomicU64,
    lost_total: AtomicU64,
    decode_errors: AtomicU32,
    decode_errors_total: AtomicU32,
    // f32 values stored as bits
    fps: AtomicU32,
    kbps: AtomicU32,
    loss_permille: AtomicU32,
    jitter_us: AtomicU32,
    buffer_us: AtomicU32,
    rtt_us: AtomicU32,
}

fn f(v: &AtomicU32) -> f32 {
    f32::from_bits(v.load(Relaxed))
}
fn set_f(v: &AtomicU32, x: f32) {
    v.store(x.to_bits(), Relaxed)
}

impl ConnMetrics {
    pub fn new(link: LinkKind, status: Arc<Mutex<PhoneStatus>>) -> Self {
        Self {
            link,
            clock: Mutex::new(ClockSync::default()),
            jitter: Mutex::new(JitterEstimator::default()),
            status,
            info: Mutex::new(None),
            bytes_window: AtomicU64::new(0),
            frames_total: AtomicU64::new(0),
            lost_total: AtomicU64::new(0),
            decode_errors: AtomicU32::new(0),
            decode_errors_total: AtomicU32::new(0),
            fps: AtomicU32::new(0),
            kbps: AtomicU32::new(0),
            loss_permille: AtomicU32::new(0),
            jitter_us: AtomicU32::new(0),
            buffer_us: AtomicU32::new(0),
            rtt_us: AtomicU32::new(0),
        }
    }

    pub fn on_video(&self, bytes: usize, pts_us: i64, arrival_us: i64) {
        self.bytes_window.fetch_add(bytes as u64, Relaxed);
        self.jitter.lock().on_frame(pts_us, arrival_us);
    }

    /// Called every 250 ms. Exponentially smoothed so the OBS stats are readable.
    pub fn update_window(
        &self,
        frames: u64,
        lost: u64,
        loss: u16,
        jitter_us: u32,
        buffer_us: u32,
        rtt_us: Option<i64>,
    ) {
        self.frames_total.fetch_add(frames, Relaxed);
        self.lost_total.fetch_add(lost, Relaxed);
        let bytes = self.bytes_window.swap(0, Relaxed);
        let smooth = |a: &AtomicU32, x: f32| set_f(a, f(a) * 0.7 + x * 0.3);
        smooth(&self.fps, frames as f32 * 4.0);
        smooth(&self.kbps, bytes as f32 * 8.0 * 4.0 / 1000.0);
        self.loss_permille.store(loss as u32, Relaxed);
        self.jitter_us.store(jitter_us, Relaxed);
        self.buffer_us.store(buffer_us, Relaxed);
        let rtt = rtt_us.unwrap_or_else(|| self.clock.lock().rtt_us());
        self.rtt_us.store(rtt.max(0) as u32, Relaxed);
    }

    pub fn add_decode_error(&self) {
        self.decode_errors.fetch_add(1, Relaxed);
        self.decode_errors_total.fetch_add(1, Relaxed);
    }
    pub fn take_decode_errors(&self) -> u32 {
        self.decode_errors.swap(0, Relaxed)
    }
}

#[derive(Clone, Copy)]
pub struct CallbackBox(pub FlowcamCallbacks);
// SAFETY: the C++ side guarantees `user` stays valid until flowcam_session_close returns and
// that the callbacks are thread-safe (they only enqueue work).
unsafe impl Send for CallbackBox {}
unsafe impl Sync for CallbackBox {}

pub struct SessionInner {
    pub device_id: Mutex<String>,
    cb: Mutex<Option<CallbackBox>>,
    latency_mode: AtomicU8,
    pub config: Mutex<Option<StreamConfig>>,
    current: Mutex<Option<(u64, Arc<ConnMetrics>, LinkTx)>>,
}

use crate::ffi_types::{
    FLOWCAM_STATE_CONNECTED as STATE_CONNECTED, FLOWCAM_STATE_DISCONNECTED as STATE_DISCONNECTED,
};

impl SessionInner {
    pub fn new(device_id: String, cb: FlowcamCallbacks) -> Self {
        Self {
            device_id: Mutex::new(device_id),
            cb: Mutex::new(Some(CallbackBox(cb))),
            latency_mode: AtomicU8::new(1),
            config: Mutex::new(None),
            current: Mutex::new(None),
        }
    }

    /// After this returns no callback is running or will run.
    pub fn clear_callbacks(&self) {
        *self.cb.lock() = None;
    }

    pub fn set_latency_mode(&self, m: LatencyMode) {
        self.latency_mode.store(m as u8, Relaxed);
    }

    pub fn latency_mode(&self) -> LatencyMode {
        match self.latency_mode.load(Relaxed) {
            0 => LatencyMode::Lowest,
            2 => LatencyMode::Smooth,
            _ => LatencyMode::Adaptive,
        }
    }

    pub fn attach(&self, conn_id: u64, m: Arc<ConnMetrics>, tx: LinkTx) {
        if let Some(c) = self.config.lock().clone() {
            let _ = tx.send_control(ControlMsg::Configure(c));
        }
        let link = m.link as i32;
        let info = m.info.lock().clone();
        *self.current.lock() = Some((conn_id, m, tx));
        if let Some(cb) = *self.cb.lock() {
            if let Some(f) = cb.0.on_state {
                f(cb.0.user, STATE_CONNECTED, link);
            }
        }
        if let Some(si) = info {
            self.stream_info(&si);
        }
    }

    pub fn detach(&self, conn_id: u64) {
        let mut cur = self.current.lock();
        if cur.as_ref().map(|c| c.0) == Some(conn_id) {
            *cur = None;
            drop(cur);
            if let Some(cb) = *self.cb.lock() {
                if let Some(f) = cb.0.on_state {
                    f(cb.0.user, STATE_DISCONNECTED, 0);
                }
            }
        }
    }

    pub fn send(&self, m: ControlMsg) -> bool {
        self.current
            .lock()
            .as_ref()
            .map(|c| c.2.send_control(m).is_ok())
            .unwrap_or(false)
    }

    pub fn metrics(&self) -> Option<Arc<ConnMetrics>> {
        self.current.lock().as_ref().map(|c| c.1.clone())
    }

    pub fn target_delay_us(&self) -> u32 {
        self.metrics()
            .map_or(0, |m| m.jitter.lock().target_delay_us(self.latency_mode()))
    }

    pub fn video(&self, data: &[u8], pts_us: i64, flags: u8) {
        let g = self.cb.lock();
        if let Some(cb) = g.as_ref() {
            if let Some(f) = cb.0.on_video {
                f(cb.0.user, data.as_ptr(), data.len(), pts_us, flags as u32);
            }
        }
    }

    pub fn audio(&self, pcm: &[f32], pts_us: i64) {
        let g = self.cb.lock();
        if let Some(cb) = g.as_ref() {
            if let Some(f) = cb.0.on_audio {
                f(cb.0.user, pcm.as_ptr(), pcm.len(), 1, 48_000, pts_us);
            }
        }
    }

    pub fn stream_info(&self, si: &StreamInfo) {
        let g = self.cb.lock();
        if let Some(cb) = g.as_ref() {
            if let Some(f) = cb.0.on_stream_info {
                let codec = match si.codec {
                    Codec::H264 => 0,
                    Codec::Hevc => 1,
                };
                f(
                    cb.0.user,
                    codec,
                    si.width,
                    si.height,
                    si.fps,
                    si.rotation_deg as u32,
                );
            }
        }
    }

    pub fn fill_stats(&self, out: &mut crate::ffi_types::FlowcamStats) {
        *out = Default::default();
        let Some(m) = self.metrics() else { return };
        let st = m.status.lock().clone();
        out.connected = true;
        out.link = m.link as i32;
        out.fps_in = f(&m.fps);
        out.bitrate_kbps = f(&m.kbps);
        out.loss_permille = m.loss_permille.load(Relaxed);
        out.jitter_ms = m.jitter_us.load(Relaxed) as f32 / 1000.0;
        out.buffer_ms = m.buffer_us.load(Relaxed) as f32 / 1000.0;
        out.rtt_ms = m.rtt_us.load(Relaxed) as f32 / 1000.0;
        out.frames_received = m.frames_total.load(Relaxed);
        out.frames_lost = m.lost_total.load(Relaxed);
        out.decode_errors = m.decode_errors_total.load(Relaxed);
        out.phone_battery_pct = st.battery_pct as i32;
        out.phone_charging = st.charging;
        out.phone_thermal = st.thermal as i32;
        out.phone_fps = st.fps;
        out.phone_bitrate_kbps = st.encoder_bitrate_bps as f32 / 1000.0;
    }
}
