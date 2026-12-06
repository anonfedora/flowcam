//! FlowCam shared protocol crate.
//!
//! Compiled into BOTH the Android app (via `flowcam-android`) and the OBS plugin
//! (via `flowcam-ffi`), so the packet format and the realtime algorithms
//! (fragmentation, reassembly, clock sync, jitter buffer sizing, adaptive bitrate,
//! keyframe rate limiting) can never drift apart between the two sides.

pub mod abr;
pub mod clock;
pub mod control;
pub mod frag;
pub mod jitter;
pub mod keyframe;
pub mod packet;
pub mod time;

pub use control::*;
pub use packet::*;

/// Bump whenever the wire format changes incompatibly.
pub const PROTOCOL_VERSION: u16 = 1;

/// Default port: TCP on 127.0.0.1 (USB via `adb reverse`) and UDP/QUIC on all interfaces (Wi-Fi).
pub const DEFAULT_PORT: u16 = 47470;

/// QUIC ALPN identifier.
pub const ALPN: &[u8] = b"flowcam/1";

#[derive(Debug, thiserror::Error)]
pub enum ProtoError {
    #[error("packet too short")]
    TooShort,
    #[error("unknown media kind {0}")]
    UnknownKind(u8),
    #[error("bad fragment index")]
    BadFragment,
    #[error("control decode: {0}")]
    Control(#[from] postcard::Error),
}
