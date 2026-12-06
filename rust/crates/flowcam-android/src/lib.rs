#![cfg_attr(not(target_os = "android"), allow(dead_code))]
//! FlowCam phone core (loaded by the Android app as `libflowcam_android.so`).
//!
//! Two API surfaces on purpose:
//! * **UniFFI** (generated Kotlin) for the control plane: start/stop, config, callbacks, stats.
//!   Ergonomic, type-safe, called a few times per second at most.
//! * **Raw JNI** (`jni_bridge.rs`) for the hot path: one call per encoded frame, reading the
//!   MediaCodec output `ByteBuffer` directly via `GetDirectBufferAddress` — no Java array copies,
//!   no per-frame allocations on the Kotlin side, no GC pressure.

uniffi::setup_scaffolding!();

mod audio;
mod jni_bridge;
mod sender;
mod types;

pub use sender::FlowSender;
pub use types::*;

#[uniffi::export]
pub fn init_logging() {
    #[cfg(target_os = "android")]
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag("FlowCamNative"),
    );
}

#[uniffi::export]
pub fn now_us() -> i64 {
    flowcam_proto::time::now_us()
}

/// Parse a `flowcam://pair?...` QR payload.
#[uniffi::export]
pub fn parse_pairing(uri: String) -> Option<Pairing> {
    flowcam_transport::identity::parse_pairing_uri(&uri).map(|p| Pairing {
        host: p.host,
        port: p.port,
        fingerprint: p.fingerprint,
        token: p.token,
    })
}

/// mDNS browse for OBS instances (blocking, call from a background coroutine).
#[uniffi::export]
pub fn discover_hosts(timeout_ms: u32) -> Vec<DiscoveredHost> {
    flowcam_transport::discovery::browse(std::time::Duration::from_millis(timeout_ms as u64))
        .into_iter()
        .filter_map(|h| {
            Some(DiscoveredHost {
                name: h.name,
                host: h.addrs.first()?.to_string(),
                port: h.port,
                fingerprint: h.fingerprint,
            })
        })
        .collect()
}
