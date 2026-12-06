//! Transport layer shared by phone (client) and OBS plugin (server).
//!
//! * `stream`  – USB path: TCP over `adb reverse`, TCP_NODELAY, bounded media queue (drop, don't queue).
//! * `quic`    – Wi-Fi path: QUIC (quinn) with unreliable DATAGRAMS for media, one reliable
//!               bidirectional stream for control, BBR congestion control, TLS with pinned cert.
//! * `identity`– self-signed cert + fingerprint + pairing token, pairing URI for the QR code.
//! * `discovery` – mDNS/DNS-SD advertise (OBS) and browse (phone).

pub mod discovery;
pub mod identity;
pub mod quic;
pub mod stream;

use bytes::{Bytes, BytesMut};
use flowcam_proto::frag::fragment;
use flowcam_proto::{ControlMsg, MediaHeader, HEADER_LEN};
use tokio::sync::mpsc;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum LinkKind {
    Usb = 1,
    Wifi = 2,
}

#[derive(Debug)]
pub enum Inbound {
    /// Raw media datagram/record: header + payload.
    Media(Bytes),
    Control(ControlMsg),
    Closed(String),
}

#[derive(Debug, thiserror::Error)]
pub enum SendError {
    /// Outgoing queue is full: caller should drop this frame and resync on a keyframe.
    #[error("backlog")]
    Backlog,
    #[error("closed")]
    Closed,
    #[error("datagrams unsupported by peer")]
    Unsupported,
}

#[derive(Debug, thiserror::Error)]
pub enum LinkError {
    #[error("io: {0}")]
    Io(#[from] std::io::Error),
    #[error("quic connect: {0}")]
    Connect(#[from] quinn::ConnectError),
    #[error("quic connection: {0}")]
    Connection(#[from] quinn::ConnectionError),
    #[error("tls: {0}")]
    Tls(#[from] rustls::Error),
    #[error("{0}")]
    Other(String),
}

#[derive(Clone)]
enum MediaTx {
    Tcp {
        tx: mpsc::Sender<Bytes>,
        cap: usize,
    },
    Quic {
        conn: quinn::Connection,
        buf_cap: usize,
    },
}

/// Cheap-to-clone sending half of a link.
#[derive(Clone)]
pub struct LinkTx {
    pub kind: LinkKind,
    media: MediaTx,
    ctrl: mpsc::UnboundedSender<ControlMsg>,
}

impl LinkTx {
    /// Send one encoded frame. Never blocks. Returns `Backlog` instead of queueing stale video.
    pub fn send_media(&self, hdr: MediaHeader, payload: &[u8]) -> Result<(), SendError> {
        match &self.media {
            MediaTx::Tcp { tx, .. } => {
                let mut b = BytesMut::with_capacity(HEADER_LEN + payload.len());
                MediaHeader {
                    frag_idx: 0,
                    frag_count: 1,
                    ..hdr
                }
                .write(&mut b);
                b.extend_from_slice(payload);
                tx.try_send(b.freeze()).map_err(|e| match e {
                    mpsc::error::TrySendError::Full(_) => SendError::Backlog,
                    mpsc::error::TrySendError::Closed(_) => SendError::Closed,
                })
            }
            MediaTx::Quic { conn, .. } => {
                let max = conn.max_datagram_size().ok_or(SendError::Unsupported)?;
                // Drop-don't-queue: if the datagram buffer can't take this frame, refuse it.
                if !hdr.is_key() && conn.datagram_send_buffer_space() < payload.len() {
                    return Err(SendError::Backlog);
                }
                for d in fragment(hdr, payload, max) {
                    conn.send_datagram(d).map_err(|e| match e {
                        quinn::SendDatagramError::ConnectionLost(_) => SendError::Closed,
                        quinn::SendDatagramError::UnsupportedByPeer
                        | quinn::SendDatagramError::Disabled => SendError::Unsupported,
                        quinn::SendDatagramError::TooLarge => SendError::Backlog,
                    })?;
                }
                Ok(())
            }
        }
    }

    pub fn send_control(&self, msg: ControlMsg) -> Result<(), SendError> {
        self.ctrl.send(msg).map_err(|_| SendError::Closed)
    }

    /// 0.0 = empty, 1.0 = full. Feeds the adaptive bitrate controller.
    pub fn backlog_ratio(&self) -> f32 {
        match &self.media {
            MediaTx::Tcp { tx, cap } => 1.0 - (tx.capacity() as f32 / *cap as f32),
            MediaTx::Quic { conn, buf_cap } => {
                1.0 - (conn.datagram_send_buffer_space() as f32 / *buf_cap as f32).min(1.0)
            }
        }
    }

    pub fn rtt_us(&self) -> Option<i64> {
        match &self.media {
            MediaTx::Quic { conn, .. } => Some(conn.rtt().as_micros() as i64),
            _ => None,
        }
    }
}
