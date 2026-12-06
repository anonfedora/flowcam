//! Safety contract for every `unsafe extern "C"` fn below: pointers must be NULL or valid for
//! the duration of the call, and handles must come from the matching *_open/*_start function.
#![allow(clippy::missing_safety_doc)]
//! C ABI for the OBS plugin. All functions are null-safe.

mod ffi_types;
mod hub;
mod session;

pub use ffi_types::*;

use flowcam_proto::{CameraCommand, Codec, ControlMsg, LatencyMode, StreamConfig};
use flowcam_transport::identity::{local_ip, pairing_uri, PairingInfo};
use hub::{Hub, HubInner};
use session::SessionInner;
use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};

/// Opaque handle.
pub struct FlowcamHub(Hub);

/// Opaque handle.
pub struct FlowcamSession {
    inner: Arc<SessionInner>,
    hub: Arc<HubInner>,
}

unsafe fn cstr(p: *const c_char) -> String {
    if p.is_null() {
        String::new()
    } else {
        CStr::from_ptr(p).to_string_lossy().into_owned()
    }
}

fn fill<const N: usize>(dst: &mut [c_char; N], s: &str) {
    let b = s.as_bytes();
    let n = b.len().min(N - 1);
    for i in 0..n {
        dst[i] = b[i] as c_char;
    }
    dst[n] = 0;
}

unsafe fn write_buf(buf: *mut c_char, cap: usize, s: &str) -> usize {
    if buf.is_null() || cap == 0 {
        return s.len() + 1;
    }
    let n = s.len().min(cap - 1);
    std::ptr::copy_nonoverlapping(s.as_ptr() as *const c_char, buf, n);
    *buf.add(n) = 0;
    s.len() + 1
}

// ---------------------------------------------------------------- logging

static LOG_CB: OnceLock<FlowcamLogFn> = OnceLock::new();

struct LogWriter(Vec<u8>);
impl std::io::Write for LogWriter {
    fn write(&mut self, b: &[u8]) -> std::io::Result<usize> {
        self.0.extend_from_slice(b);
        Ok(b.len())
    }
    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}
impl Drop for LogWriter {
    fn drop(&mut self) {
        if let Some(cb) = LOG_CB.get() {
            let line = String::from_utf8_lossy(&self.0);
            let line = line.trim_end();
            let level = if line.contains("ERROR") {
                0
            } else if line.contains("WARN") {
                1
            } else {
                2
            };
            if let Ok(c) = CString::new(line) {
                cb(level, c.as_ptr());
            }
        }
    }
}

/// Route Rust logs into OBS `blog()`. Call once, before flowcam_hub_start.
#[no_mangle]
pub extern "C" fn flowcam_set_log_callback(cb: FlowcamLogFn) {
    if LOG_CB.set(cb).is_ok() {
        let _ = tracing_subscriber::fmt()
            .with_writer(|| LogWriter(Vec::with_capacity(128)))
            .with_ansi(false)
            .without_time()
            .with_target(false)
            .with_max_level(tracing::Level::INFO)
            .try_init();
    }
}

// ---------------------------------------------------------------- hub

#[no_mangle]
pub unsafe extern "C" fn flowcam_hub_start(cfg: *const FlowcamHubConfig) -> *mut FlowcamHub {
    if cfg.is_null() {
        return std::ptr::null_mut();
    }
    let cfg = &*cfg;
    let port = if cfg.port == 0 {
        flowcam_proto::DEFAULT_PORT
    } else {
        cfg.port
    };
    let mut name = cstr(cfg.instance_name);
    if name.is_empty() {
        name = "FlowCam OBS".into();
    }
    match Hub::start(port, &PathBuf::from(cstr(cfg.data_dir)), name) {
        Ok(h) => Box::into_raw(Box::new(FlowcamHub(h))),
        Err(e) => {
            tracing::error!("FlowCam hub failed to start: {e}");
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn flowcam_hub_stop(hub: *mut FlowcamHub) {
    if !hub.is_null() {
        drop(Box::from_raw(hub));
    }
}

#[no_mangle]
pub unsafe extern "C" fn flowcam_hub_port(hub: *const FlowcamHub) -> u16 {
    hub.as_ref().map_or(0, |h| h.0.inner.port)
}

/// Returns number of devices written (at most `cap`).
#[no_mangle]
pub unsafe extern "C" fn flowcam_hub_list_devices(
    hub: *const FlowcamHub,
    out: *mut FlowcamDeviceInfo,
    cap: usize,
) -> usize {
    let Some(h) = hub.as_ref() else { return 0 };
    if out.is_null() {
        return 0;
    }
    let devs = h.0.inner.devices.lock();
    let n = devs.len().min(cap);
    for (i, d) in devs.iter().take(n).enumerate() {
        let st = d.status.lock().clone();
        let mut info = FlowcamDeviceInfo {
            id: [0; 64],
            name: [0; 64],
            model: [0; 64],
            link: d.link as i32,
            battery_pct: st.battery_pct as i32,
            thermal: st.thermal as i32,
            max_width: d.caps.max_width,
            max_height: d.caps.max_height,
            max_fps: d.caps.max_fps,
            hevc: d.caps.hevc,
            torch: d.caps.torch,
            zoom_max: d.caps.zoom_max,
            lens_count: d.caps.lenses.len().min(6) as u32,
            lens_ids: [[0; 32]; 6],
            lens_labels: [[0; 32]; 6],
        };
        fill(&mut info.id, &d.id);
        fill(&mut info.name, &d.name);
        fill(&mut info.model, &d.model);
        for (j, l) in d.caps.lenses.iter().take(6).enumerate() {
            fill(&mut info.lens_ids[j], &l.id);
            fill(&mut info.lens_labels[j], &l.label);
        }
        *out.add(i) = info;
    }
    n
}

/// `flowcam://pair?...` string for the pairing QR. Returns required size incl. NUL.
#[no_mangle]
pub unsafe extern "C" fn flowcam_hub_pairing_uri(
    hub: *const FlowcamHub,
    buf: *mut c_char,
    cap: usize,
) -> usize {
    let Some(h) = hub.as_ref() else { return 0 };
    let i = &h.0.inner;
    let uri = pairing_uri(&PairingInfo {
        host: local_ip()
            .map(|ip| ip.to_string())
            .unwrap_or_else(|| "0.0.0.0".into()),
        port: i.port,
        fingerprint: i.identity.fingerprint.clone(),
        token: i.identity.pair_token.clone(),
    });
    write_buf(buf, cap, &uri)
}

#[no_mangle]
pub unsafe extern "C" fn flowcam_hub_pairing_token(
    hub: *const FlowcamHub,
    buf: *mut c_char,
    cap: usize,
) -> usize {
    let Some(h) = hub.as_ref() else { return 0 };
    write_buf(buf, cap, &h.0.inner.identity.pair_token)
}

#[no_mangle]
pub unsafe extern "C" fn flowcam_hub_local_ip(buf: *mut c_char, cap: usize) -> usize {
    write_buf(
        buf,
        cap,
        &local_ip().map(|i| i.to_string()).unwrap_or_default(),
    )
}

/// Encode text as a QR code. `modules` receives width*width bytes (1 = dark).
#[no_mangle]
pub unsafe extern "C" fn flowcam_qr_encode(
    text: *const c_char,
    modules: *mut u8,
    cap: usize,
    width: *mut u32,
) -> bool {
    let Ok(code) = qrcode::QrCode::new(cstr(text).as_bytes()) else {
        return false;
    };
    let w = code.width();
    if !width.is_null() {
        *width = w as u32;
    }
    if modules.is_null() || cap < w * w {
        return false;
    }
    for (i, c) in code.to_colors().iter().enumerate() {
        *modules.add(i) = (*c == qrcode::Color::Dark) as u8;
    }
    true
}

/// Microseconds on the FlowCam monotonic clock (use to convert to os_gettime_ns()).
#[no_mangle]
pub extern "C" fn flowcam_now_us() -> i64 {
    flowcam_proto::time::now_us()
}

// ---------------------------------------------------------------- sessions

/// `device_id` = "" or NULL binds to the first free phone (auto).
#[no_mangle]
pub unsafe extern "C" fn flowcam_session_open(
    hub: *const FlowcamHub,
    device_id: *const c_char,
    cb: *const FlowcamCallbacks,
) -> *mut FlowcamSession {
    let (Some(h), Some(cb)) = (hub.as_ref(), cb.as_ref()) else {
        return std::ptr::null_mut();
    };
    let inner = Arc::new(SessionInner::new(cstr(device_id), *cb));
    h.0.inner.sessions.lock().push(inner.clone());
    h.0.inner.bump();
    Box::into_raw(Box::new(FlowcamSession {
        inner,
        hub: h.0.inner.clone(),
    }))
}

/// Blocks until no callback is running; none will run afterwards.
#[no_mangle]
pub unsafe extern "C" fn flowcam_session_close(s: *mut FlowcamSession) {
    if s.is_null() {
        return;
    }
    let s = Box::from_raw(s);
    s.inner.clear_callbacks();
    s.hub.sessions.lock().retain(|x| !Arc::ptr_eq(x, &s.inner));
    s.hub.bump();
}

#[no_mangle]
pub unsafe extern "C" fn flowcam_session_set_device(
    s: *const FlowcamSession,
    device_id: *const c_char,
) {
    if let Some(s) = s.as_ref() {
        *s.inner.device_id.lock() = cstr(device_id);
        s.hub.bump();
    }
}

#[no_mangle]
pub unsafe extern "C" fn flowcam_session_configure(
    s: *const FlowcamSession,
    c: *const FlowcamStreamConfig,
) {
    let (Some(s), Some(c)) = (s.as_ref(), c.as_ref()) else {
        return;
    };
    let cfg = StreamConfig {
        width: c.width,
        height: c.height,
        fps: c.fps,
        codec: if c.codec == 1 {
            Codec::Hevc
        } else {
            Codec::H264
        },
        max_bitrate_bps: c.max_bitrate_bps,
        min_bitrate_bps: c.min_bitrate_bps,
        intra_refresh: c.intra_refresh,
        audio: c.audio,
        record_on_phone: c.record_on_phone,
        portrait: c.portrait,
    };
    let changed = s.inner.config.lock().as_ref() != Some(&cfg);
    *s.inner.config.lock() = Some(cfg.clone());
    if changed {
        s.inner.send(ControlMsg::Configure(cfg));
    }
}

/// 0 = lowest (never buffer), 1 = adaptive (default), 2 = smooth.
#[no_mangle]
pub unsafe extern "C" fn flowcam_session_set_latency_mode(s: *const FlowcamSession, mode: i32) {
    if let Some(s) = s.as_ref() {
        s.inner.set_latency_mode(match mode {
            0 => LatencyMode::Lowest,
            2 => LatencyMode::Smooth,
            _ => LatencyMode::Adaptive,
        });
    }
}

#[no_mangle]
pub unsafe extern "C" fn flowcam_session_request_keyframe(s: *const FlowcamSession) {
    if let Some(s) = s.as_ref() {
        s.inner.send(ControlMsg::RequestKeyframe);
    }
}

/// The C++ decoder reports corrupt frames here; feeds ReceiverReport.decode_errors.
#[no_mangle]
pub unsafe extern "C" fn flowcam_session_report_decode_error(s: *const FlowcamSession) {
    if let Some(m) = s.as_ref().and_then(|s| s.inner.metrics()) {
        m.add_decode_error();
    }
}

#[no_mangle]
pub unsafe extern "C" fn flowcam_session_camera(
    s: *const FlowcamSession,
    c: *const FlowcamCameraCmd,
) {
    let (Some(s), Some(c)) = (s.as_ref(), c.as_ref()) else {
        return;
    };
    let cmd = match c.kind {
        FlowcamCameraCmdKind::Lens => CameraCommand::Lens(cstr(c.value_s.as_ptr())),
        FlowcamCameraCmdKind::Zoom => CameraCommand::Zoom(c.value_f),
        FlowcamCameraCmdKind::Torch => CameraCommand::Torch(c.value_i != 0),
        FlowcamCameraCmdKind::AutoFocus => CameraCommand::AutoFocus,
        FlowcamCameraCmdKind::FocusLock => CameraCommand::FocusLock(c.value_i != 0),
        FlowcamCameraCmdKind::ExposureLock => CameraCommand::ExposureLock(c.value_i != 0),
        FlowcamCameraCmdKind::ExposureCompensation => {
            CameraCommand::ExposureCompensation(c.value_i)
        }
        FlowcamCameraCmdKind::WhiteBalanceLock => CameraCommand::WhiteBalanceLock(c.value_i != 0),
        FlowcamCameraCmdKind::Ois => CameraCommand::Ois(c.value_i != 0),
    };
    s.inner.send(ControlMsg::Camera(cmd));
}

/// Map a phone timestamp to the FlowCam local clock (see flowcam_now_us). False until clock sync
/// has at least one sample (~first 500 ms).
#[no_mangle]
pub unsafe extern "C" fn flowcam_session_remote_to_local_us(
    s: *const FlowcamSession,
    remote_us: i64,
    out: *mut i64,
) -> bool {
    let Some(m) = s.as_ref().and_then(|s| s.inner.metrics()) else {
        return false;
    };
    let local = m.clock.lock().remote_to_local(remote_us);
    match local {
        Some(v) if !out.is_null() => {
            *out = v;
            true
        }
        _ => false,
    }
}

/// Current playout delay the decoder thread should hold frames for (0 = present immediately).
#[no_mangle]
pub unsafe extern "C" fn flowcam_session_target_delay_us(s: *const FlowcamSession) -> u32 {
    s.as_ref().map_or(0, |s| s.inner.target_delay_us())
}

#[no_mangle]
pub unsafe extern "C" fn flowcam_session_stats(s: *const FlowcamSession, out: *mut FlowcamStats) {
    if let (Some(s), Some(out)) = (s.as_ref(), out.as_mut()) {
        s.inner.fill_stats(out);
    }
}
