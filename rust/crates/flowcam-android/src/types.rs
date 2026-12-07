//! UniFFI-exported mirror types (Kotlin data classes / enums are generated from these).

use flowcam_proto as p;

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum ConnectMode {
    /// Try USB (adb reverse -> localhost) first, then Wi-Fi.
    Auto,
    Usb,
    Wifi,
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum LinkState {
    Idle,
    Searching,
    Connecting,
    ConnectedUsb,
    ConnectedWifi,
    Rejected,
    Disconnected,
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum VideoCodec {
    H264,
    Hevc,
}

impl From<p::Codec> for VideoCodec {
    fn from(c: p::Codec) -> Self {
        match c {
            p::Codec::H264 => Self::H264,
            p::Codec::Hevc => Self::Hevc,
        }
    }
}
impl From<VideoCodec> for p::Codec {
    fn from(c: VideoCodec) -> Self {
        match c {
            VideoCodec::H264 => Self::H264,
            VideoCodec::Hevc => Self::Hevc,
        }
    }
}

/// User-facing "prioritize quality vs. latency" choice — biases the phone-side ABR's congestion
/// sensitivity (see flowcam_proto::abr::AbrBias doc comment). Does not touch the OBS-side jitter
/// buffer target delay; that's a separate, already-exposed control (OBS plugin's "FlowCam.Latency"
/// property, flowcam_proto::LatencyMode) since the jitter buffer lives receiver-side.
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum AbrBias {
    Quality,
    Balanced,
    Latency,
}

impl From<AbrBias> for p::abr::AbrBias {
    fn from(b: AbrBias) -> Self {
        match b {
            AbrBias::Quality => Self::Quality,
            AbrBias::Balanced => Self::Balanced,
            AbrBias::Latency => Self::Latency,
        }
    }
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct Pairing {
    pub host: String,
    pub port: u16,
    pub fingerprint: String,
    pub token: String,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct DiscoveredHost {
    pub name: String,
    pub host: String,
    pub port: u16,
    pub fingerprint: Option<String>,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct Lens {
    pub id: String,
    pub label: String,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct DeviceCaps {
    pub max_width: u32,
    pub max_height: u32,
    pub max_fps: u32,
    pub hevc: bool,
    pub low_latency_encoder: bool,
    pub high_speed_fps: Vec<u32>,
    pub lenses: Vec<Lens>,
    pub zoom_max: f32,
    pub torch: bool,
    pub ois: bool,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct SenderConfig {
    pub device_id: String,
    pub device_name: String,
    pub model: String,
    pub mode: ConnectMode,
    pub port: u16,
    /// From pairing QR (Wi-Fi). If None, mDNS discovery is used.
    pub pairing: Option<Pairing>,
    pub caps: DeviceCaps,
    pub min_bitrate_bps: u32,
    pub max_bitrate_bps: u32,
    pub start_bitrate_bps: u32,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct RemoteStreamConfig {
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub codec: VideoCodec,
    pub max_bitrate_bps: u32,
    pub min_bitrate_bps: u32,
    pub intra_refresh: bool,
    pub audio: bool,
    pub record_on_phone: bool,
    pub portrait: bool,
}

impl From<p::StreamConfig> for RemoteStreamConfig {
    fn from(c: p::StreamConfig) -> Self {
        Self {
            width: c.width,
            height: c.height,
            fps: c.fps,
            codec: c.codec.into(),
            max_bitrate_bps: c.max_bitrate_bps,
            min_bitrate_bps: c.min_bitrate_bps,
            intra_refresh: c.intra_refresh,
            audio: c.audio,
            record_on_phone: c.record_on_phone,
            portrait: c.portrait,
        }
    }
}

#[derive(uniffi::Enum, Clone, Debug)]
pub enum CameraCmd {
    Lens { id: String },
    Zoom { ratio: f32 },
    Torch { on: bool },
    AutoFocus,
    FocusLock { locked: bool },
    ExposureLock { locked: bool },
    ExposureCompensation { steps: i32 },
    WhiteBalanceLock { locked: bool },
    Ois { on: bool },
}

impl From<p::CameraCommand> for CameraCmd {
    fn from(c: p::CameraCommand) -> Self {
        use p::CameraCommand as C;
        match c {
            C::Lens(id) => Self::Lens { id },
            C::Zoom(ratio) => Self::Zoom { ratio },
            C::Torch(on) => Self::Torch { on },
            C::AutoFocus => Self::AutoFocus,
            C::FocusLock(locked) => Self::FocusLock { locked },
            C::ExposureLock(locked) => Self::ExposureLock { locked },
            C::ExposureCompensation(steps) => Self::ExposureCompensation { steps },
            C::WhiteBalanceLock(locked) => Self::WhiteBalanceLock { locked },
            C::Ois(on) => Self::Ois { on },
        }
    }
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct EncoderInfo {
    pub codec: VideoCodec,
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub rotation_deg: u16,
}

#[derive(uniffi::Record, Clone, Debug, Default)]
pub struct PhoneHealth {
    pub thermal_status: u8,
    pub thermal_headroom: f32,
    pub battery_pct: u8,
    pub charging: bool,
    pub encoder_bitrate_bps: u32,
    pub fps: f32,
}

#[derive(uniffi::Record, Clone, Debug, Default)]
pub struct SenderStats {
    pub frames_sent: u64,
    pub frames_dropped: u64,
    pub bytes_sent: u64,
    pub audio_packets: u64,
    pub bitrate_target_bps: u32,
    pub rtt_ms: f32,
    pub remote_loss_permille: u16,
    pub remote_jitter_ms: f32,
    pub remote_buffer_ms: f32,
    pub backlog: f32,
    /// RMS of the most recent 10ms mic frame (0.0 when muted/stopped), roughly 0..1 for a f32
    /// PCM sample range — not calibrated dBFS, just enough for a live level meter on-screen.
    pub mic_level: f32,
}

/// Implemented in Kotlin (SenderListenerImpl.kt). Called from Rust threads.
#[uniffi::export(callback_interface)]
pub trait SenderListener: Send + Sync {
    fn on_state(&self, state: LinkState, detail: String);
    /// Apply with MediaCodec.setParameters(PARAMETER_KEY_VIDEO_BITRATE).
    fn on_bitrate(&self, bps: u32);
    /// Apply with MediaCodec.setParameters(PARAMETER_KEY_REQUEST_SYNC_FRAME).
    fn on_keyframe_request(&self);
    fn on_configure(&self, config: RemoteStreamConfig);
    fn on_camera_command(&self, cmd: CameraCmd);
}
