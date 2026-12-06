//! Reliable control channel messages (postcard-encoded, length-prefixed).

use serde::{Deserialize, Serialize};

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub enum ControlMsg {
    /// Phone -> OBS, first message on every connection.
    Hello(Hello),
    /// OBS -> phone, answer to Hello.
    Welcome {
        accepted: bool,
        reason: Option<String>,
    },
    /// OBS -> phone: desired stream settings (from the OBS source properties).
    Configure(StreamConfig),
    /// OBS -> phone: decoder lost sync, send an IDR (rate limited on both ends).
    RequestKeyframe,
    /// OBS -> phone: remote camera control.
    Camera(CameraCommand),
    /// OBS -> phone clock sync probe (OBS local time).
    Ping {
        t0_us: i64,
    },
    /// Phone -> OBS: t1 = phone receive time, t2 = phone send time.
    Pong {
        t0_us: i64,
        t1_us: i64,
        t2_us: i64,
    },
    /// OBS -> phone every 250 ms: drives adaptive bitrate.
    ReceiverReport(ReceiverReport),
    /// Phone -> OBS every 1 s: heat, battery, encoder state.
    PhoneStatus(PhoneStatus),
    /// Phone -> OBS whenever the encoder (re)starts.
    StreamInfo(StreamInfo),
    Bye,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Hello {
    pub protocol_version: u16,
    pub device_id: String,
    pub device_name: String,
    pub model: String,
    /// Required for Wi-Fi (QUIC). USB (adb-authorized localhost) is trusted.
    pub pair_token: Option<String>,
    pub caps: Capabilities,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
pub struct Capabilities {
    pub max_width: u32,
    pub max_height: u32,
    pub max_fps: u32,
    pub hevc: bool,
    pub low_latency_encoder: bool,
    pub high_speed_fps: Vec<u32>,
    pub lenses: Vec<LensInfo>,
    pub zoom_max: f32,
    pub torch: bool,
    pub ois: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct LensInfo {
    /// Camera2 camera id or physical camera id.
    pub id: String,
    /// "back-wide", "back-ultrawide", "back-tele", "front".
    pub label: String,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Codec {
    #[default]
    H264,
    Hevc,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum LatencyMode {
    /// Never buffer (DroidCam-style unbuffered). Lowest delay, can judder on bad Wi-Fi.
    Lowest,
    /// Default: 0 buffer on a clean link, grows to 1-3 frames only while jitter is present.
    #[default]
    Adaptive,
    /// Fixed ~120 ms buffer for very poor networks.
    Smooth,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct StreamConfig {
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub codec: Codec,
    pub max_bitrate_bps: u32,
    pub min_bitrate_bps: u32,
    pub intra_refresh: bool,
    pub audio: bool,
    pub record_on_phone: bool,
    /// Output 9:16 (rotated on the phone GPU, see GlRotator.kt).
    pub portrait: bool,
}

impl Default for StreamConfig {
    fn default() -> Self {
        Self {
            width: 1920,
            height: 1080,
            fps: 30,
            codec: Codec::H264,
            max_bitrate_bps: 12_000_000,
            min_bitrate_bps: 1_500_000,
            intra_refresh: true,
            audio: true,
            record_on_phone: false,
            portrait: false,
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub enum CameraCommand {
    Lens(String),
    Zoom(f32),
    Torch(bool),
    AutoFocus,
    FocusLock(bool),
    ExposureLock(bool),
    ExposureCompensation(i32),
    WhiteBalanceLock(bool),
    Ois(bool),
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
pub struct ReceiverReport {
    pub loss_permille: u16,
    pub jitter_us: u32,
    pub target_delay_us: u32,
    pub frames_received: u32,
    pub decode_errors: u32,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
pub struct PhoneStatus {
    /// PowerManager THERMAL_STATUS_* (0 none .. 6 shutdown).
    pub thermal: u8,
    pub thermal_headroom: f32,
    pub battery_pct: u8,
    pub charging: bool,
    pub encoder_bitrate_bps: u32,
    pub fps: f32,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct StreamInfo {
    pub codec: Codec,
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub rotation_deg: u16,
}

impl ControlMsg {
    pub fn encode(&self) -> Vec<u8> {
        postcard::to_allocvec(self).expect("control encode")
    }
    pub fn decode(b: &[u8]) -> Result<Self, crate::ProtoError> {
        Ok(postcard::from_bytes(b)?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn roundtrip() {
        let m = ControlMsg::Configure(StreamConfig::default());
        assert_eq!(ControlMsg::decode(&m.encode()).unwrap(), m);
    }
}
