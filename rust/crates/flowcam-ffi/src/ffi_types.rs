//! `#[repr(C)]` types shared with the C++ OBS plugin. `include/flowcam.h` is generated
//! from this crate with cbindgen (see cbindgen.toml) — do not edit the header by hand.

use std::os::raw::{c_char, c_void};

pub const FLOWCAM_STATE_DISCONNECTED: i32 = 0;
pub const FLOWCAM_STATE_CONNECTED: i32 = 1;
/// Media flags passed to on_video (same values as the wire protocol).
pub const FLOWCAM_FLAG_KEYFRAME: u32 = 1;
pub const FLOWCAM_FLAG_CONFIG: u32 = 2;
pub const FLOWCAM_FLAG_HEVC: u32 = 4;
pub const FLOWCAM_FLAG_DISCONTINUITY: u32 = 8;

pub type FlowcamLogFn = extern "C" fn(level: i32, msg: *const c_char);

/// Callbacks run on FlowCam network threads. They must be fast (enqueue only) and must
/// NOT call flowcam_session_close() (deadlock).
#[repr(C)]
#[derive(Clone, Copy)]
pub struct FlowcamCallbacks {
    pub user: *mut c_void,
    pub on_video: Option<
        extern "C" fn(user: *mut c_void, data: *const u8, len: usize, pts_us: i64, flags: u32),
    >,
    pub on_audio: Option<
        extern "C" fn(
            user: *mut c_void,
            pcm: *const f32,
            frames: usize,
            channels: u32,
            sample_rate: u32,
            pts_us: i64,
        ),
    >,
    /// state: FLOWCAM_STATE_*, link: 1 = USB, 2 = Wi-Fi
    pub on_state: Option<extern "C" fn(user: *mut c_void, state: i32, link: i32)>,
    /// codec: 0 = H.264, 1 = HEVC
    pub on_stream_info: Option<
        extern "C" fn(
            user: *mut c_void,
            codec: i32,
            width: u32,
            height: u32,
            fps: u32,
            rotation_deg: u32,
        ),
    >,
}

#[repr(C)]
pub struct FlowcamHubConfig {
    pub port: u16,
    /// UTF-8 path where cert/key/pairing token are stored (OBS module config dir).
    pub data_dir: *const c_char,
    /// Name shown on phones during discovery.
    pub instance_name: *const c_char,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct FlowcamDeviceInfo {
    pub id: [c_char; 64],
    pub name: [c_char; 64],
    pub model: [c_char; 64],
    /// 1 = USB, 2 = Wi-Fi
    pub link: i32,
    pub battery_pct: i32,
    pub thermal: i32,
    pub max_width: u32,
    pub max_height: u32,
    pub max_fps: u32,
    pub hevc: bool,
    pub torch: bool,
    pub zoom_max: f32,
    pub lens_count: u32,
    pub lens_ids: [[c_char; 32]; 6],
    pub lens_labels: [[c_char; 32]; 6],
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct FlowcamStreamConfig {
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    /// 0 = H.264, 1 = HEVC
    pub codec: i32,
    pub max_bitrate_bps: u32,
    pub min_bitrate_bps: u32,
    pub intra_refresh: bool,
    pub audio: bool,
    pub record_on_phone: bool,
    pub portrait: bool,
}

#[repr(i32)]
#[derive(Clone, Copy, Debug)]
pub enum FlowcamCameraCmdKind {
    Lens = 0,
    Zoom = 1,
    Torch = 2,
    AutoFocus = 3,
    FocusLock = 4,
    ExposureLock = 5,
    ExposureCompensation = 6,
    WhiteBalanceLock = 7,
    Ois = 8,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct FlowcamCameraCmd {
    pub kind: FlowcamCameraCmdKind,
    pub value_f: f32,
    pub value_i: i32,
    pub value_s: [c_char; 32],
}

#[repr(C)]
#[derive(Clone, Copy, Default)]
pub struct FlowcamStats {
    pub connected: bool,
    pub link: i32,
    pub fps_in: f32,
    pub bitrate_kbps: f32,
    pub loss_permille: u32,
    pub jitter_ms: f32,
    pub buffer_ms: f32,
    pub rtt_ms: f32,
    pub frames_received: u64,
    pub frames_lost: u64,
    pub decode_errors: u32,
    pub phone_battery_pct: i32,
    pub phone_charging: bool,
    pub phone_thermal: i32,
    pub phone_fps: f32,
    pub phone_bitrate_kbps: f32,
}
