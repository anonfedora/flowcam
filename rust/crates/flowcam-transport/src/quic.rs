//! Wi-Fi link: QUIC via quinn.
//!
//! * Media = unreliable DATAGRAMS (a lost packet is a glitch, never a stall waiting for retransmit).
//! * Control = one reliable bidirectional stream, length-prefixed postcard messages.
//! * BBR congestion controller (better than Cubic for realtime video over Wi-Fi).
//! * PMTU discovery on, so fragments are as large as the path allows.
//! * TLS 1.3 with the OBS certificate pinned by SHA-256 fingerprint (from QR / mDNS TXT).
//! * 2 s keep-alive, 6 s idle timeout -> fast dead-link detection and reconnect.

use crate::identity::Identity;
use crate::{Inbound, LinkError, LinkKind, LinkTx, MediaTx};
use flowcam_proto::{ControlMsg, ALPN};
use quinn::{Endpoint, TransportConfig};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::CryptoProvider;
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use rustls::{DigitallySignedStruct, SignatureScheme};
use sha2::{Digest, Sha256};
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;
use tokio::io::AsyncReadExt;
use tokio::sync::mpsc;

const DATAGRAM_SEND_BUF: usize = 2 * 1024 * 1024;

// ring is used (not aws-lc-rs) because it cross-compiles to Android with no extra toolchain.
// Post-quantum key exchange is irrelevant for a LAN camera link.
#[allow(deprecated)]
fn provider() -> Arc<CryptoProvider> {
    Arc::new(rustls::crypto::ring::default_provider())
}

fn transport_config() -> Arc<TransportConfig> {
    let mut t = TransportConfig::default();
    t.keep_alive_interval(Some(Duration::from_secs(2)));
    t.max_idle_timeout(Some(Duration::from_secs(6).try_into().unwrap()));
    t.datagram_receive_buffer_size(Some(8 * 1024 * 1024));
    t.datagram_send_buffer_size(DATAGRAM_SEND_BUF);
    t.congestion_controller_factory(Arc::new(quinn::congestion::BbrConfig::default()));
    t.mtu_discovery_config(Some(quinn::MtuDiscoveryConfig::default()));
    Arc::new(t)
}

pub fn server_endpoint(bind: SocketAddr, id: &Identity) -> Result<Endpoint, LinkError> {
    let mut tls = rustls::ServerConfig::builder_with_provider(provider())
        .with_protocol_versions(&[&rustls::version::TLS13])?
        .with_no_client_auth()
        .with_single_cert(
            vec![CertificateDer::from(id.cert_der.clone())],
            PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(id.key_der.clone())),
        )?;
    tls.alpn_protocols = vec![ALPN.to_vec()];
    tls.max_early_data_size = 0;
    let crypto = quinn::crypto::rustls::QuicServerConfig::try_from(tls)
        .map_err(|e| LinkError::Other(e.to_string()))?;
    let mut cfg = quinn::ServerConfig::with_crypto(Arc::new(crypto));
    cfg.transport_config(transport_config());
    Ok(Endpoint::server(cfg, bind)?)
}

pub fn client_endpoint() -> Result<Endpoint, LinkError> {
    Ok(Endpoint::client("0.0.0.0:0".parse().unwrap())?)
}

#[derive(Debug)]
struct PinnedVerifier {
    fingerprint: Option<[u8; 32]>,
    provider: Arc<CryptoProvider>,
}

impl ServerCertVerifier for PinnedVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        match self.fingerprint {
            // Trust-on-first-use is only allowed when no fingerprint is known; the pairing
            // token is still required by the server in that case.
            None => Ok(ServerCertVerified::assertion()),
            Some(fp) if Sha256::digest(end_entity.as_ref()).as_slice() == fp => {
                Ok(ServerCertVerified::assertion())
            }
            Some(_) => Err(rustls::Error::General(
                "OBS certificate fingerprint mismatch".into(),
            )),
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

fn client_config(fingerprint_hex: Option<&str>) -> Result<quinn::ClientConfig, LinkError> {
    let fingerprint = match fingerprint_hex {
        Some(h) => {
            let v = hex::decode(h).map_err(|e| LinkError::Other(e.to_string()))?;
            Some(
                <[u8; 32]>::try_from(v.as_slice())
                    .map_err(|_| LinkError::Other("bad fingerprint".into()))?,
            )
        }
        None => None,
    };
    let p = provider();
    let mut tls = rustls::ClientConfig::builder_with_provider(p.clone())
        .with_protocol_versions(&[&rustls::version::TLS13])?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(PinnedVerifier {
            fingerprint,
            provider: p,
        }))
        .with_no_client_auth();
    tls.alpn_protocols = vec![ALPN.to_vec()];
    let crypto = quinn::crypto::rustls::QuicClientConfig::try_from(tls)
        .map_err(|e| LinkError::Other(e.to_string()))?;
    let mut cfg = quinn::ClientConfig::new(Arc::new(crypto));
    cfg.transport_config(transport_config());
    Ok(cfg)
}

/// Phone side.
pub async fn connect(
    ep: &Endpoint,
    addr: SocketAddr,
    fingerprint_hex: Option<&str>,
) -> Result<(LinkTx, mpsc::Receiver<Inbound>), LinkError> {
    let conn = ep
        .connect_with(client_config(fingerprint_hex)?, addr, "flowcam")?
        .await?;
    let (send, recv) = conn.open_bi().await?;
    Ok(spawn(conn, send, recv))
}

/// OBS side.
pub async fn accept(
    incoming: quinn::Incoming,
) -> Result<(LinkTx, mpsc::Receiver<Inbound>), LinkError> {
    let conn = incoming.await?;
    let (send, recv) = conn.accept_bi().await?;
    Ok(spawn(conn, send, recv))
}

fn spawn(
    conn: quinn::Connection,
    send: quinn::SendStream,
    recv: quinn::RecvStream,
) -> (LinkTx, mpsc::Receiver<Inbound>) {
    let (ctrl_tx, ctrl_rx) = mpsc::unbounded_channel();
    let (in_tx, in_rx) = mpsc::channel(1024);
    tokio::spawn(control_writer(send, ctrl_rx));
    tokio::spawn(control_reader(recv, in_tx.clone()));
    tokio::spawn(datagram_reader(conn.clone(), in_tx));
    (
        LinkTx {
            kind: LinkKind::Wifi,
            media: MediaTx::Quic {
                conn,
                buf_cap: DATAGRAM_SEND_BUF,
            },
            ctrl: ctrl_tx,
        },
        in_rx,
    )
}

async fn control_writer(mut send: quinn::SendStream, mut rx: mpsc::UnboundedReceiver<ControlMsg>) {
    while let Some(m) = rx.recv().await {
        let b = m.encode();
        if send
            .write_all(&(b.len() as u32).to_le_bytes())
            .await
            .is_err()
            || send.write_all(&b).await.is_err()
        {
            break;
        }
    }
    let _ = send.finish();
}

async fn control_reader(mut recv: quinn::RecvStream, tx: mpsc::Sender<Inbound>) {
    loop {
        let len = match recv.read_u32_le().await {
            Ok(l) if l < 1 << 20 => l as usize,
            _ => break,
        };
        let mut buf = vec![0u8; len];
        if recv.read_exact(&mut buf).await.is_err() {
            break;
        }
        if let Ok(m) = ControlMsg::decode(&buf) {
            if tx.send(Inbound::Control(m)).await.is_err() {
                return;
            }
        }
    }
    let _ = tx
        .send(Inbound::Closed("control stream closed".into()))
        .await;
}

async fn datagram_reader(conn: quinn::Connection, tx: mpsc::Sender<Inbound>) {
    let reason = loop {
        match conn.read_datagram().await {
            Ok(d) => {
                // try_send: if the consumer is behind, dropping a datagram is better than stalling.
                let _ = tx.try_send(Inbound::Media(d));
            }
            Err(e) => break e.to_string(),
        }
    };
    let _ = tx.send(Inbound::Closed(reason)).await;
}
