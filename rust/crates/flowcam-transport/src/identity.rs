//! OBS-side identity: a persistent self-signed certificate (pinned by the phone) and a
//! 6-digit pairing token. Both are encoded into the pairing QR code.

use sha2::{Digest, Sha256};
use std::fs;
use std::io;
use std::path::Path;

pub struct Identity {
    pub cert_der: Vec<u8>,
    pub key_der: Vec<u8>,
    pub fingerprint: String,
    pub pair_token: String,
}

impl Identity {
    pub fn load_or_create(dir: &Path) -> io::Result<Self> {
        fs::create_dir_all(dir)?;
        let (cp, kp, tp) = (
            dir.join("cert.der"),
            dir.join("key.der"),
            dir.join("pair_token.txt"),
        );
        let (cert_der, key_der) = match (fs::read(&cp), fs::read(&kp)) {
            (Ok(c), Ok(k)) => (c, k),
            _ => {
                let ck = rcgen::generate_simple_self_signed(vec!["flowcam".into()])
                    .map_err(|e| io::Error::other(e.to_string()))?;
                let c = ck.cert.der().to_vec();
                let k = ck.key_pair.serialize_der();
                fs::write(&cp, &c)?;
                fs::write(&kp, &k)?;
                (c, k)
            }
        };
        let pair_token = match fs::read_to_string(&tp) {
            Ok(t) if t.trim().len() == 6 => t.trim().to_string(),
            _ => {
                let t = Self::new_token();
                fs::write(&tp, &t)?;
                t
            }
        };
        Ok(Self {
            fingerprint: fingerprint_hex(&cert_der),
            cert_der,
            key_der,
            pair_token,
        })
    }

    pub fn new_token() -> String {
        format!("{:06}", rand::random::<u32>() % 1_000_000)
    }
}

pub fn fingerprint_hex(der: &[u8]) -> String {
    hex::encode(Sha256::digest(der))
}

#[derive(Debug, Clone, PartialEq)]
pub struct PairingInfo {
    pub host: String,
    pub port: u16,
    pub fingerprint: String,
    pub token: String,
}

pub fn pairing_uri(p: &PairingInfo) -> String {
    format!(
        "flowcam://pair?host={}&port={}&fp={}&token={}",
        p.host, p.port, p.fingerprint, p.token
    )
}

pub fn parse_pairing_uri(s: &str) -> Option<PairingInfo> {
    let q = s.strip_prefix("flowcam://pair?")?;
    let (mut host, mut port, mut fp, mut token) = (None, None, None, None);
    for kv in q.split('&') {
        let (k, v) = kv.split_once('=')?;
        match k {
            "host" => host = Some(v.to_string()),
            "port" => port = v.parse().ok(),
            "fp" => fp = Some(v.to_string()),
            "token" => token = Some(v.to_string()),
            _ => {}
        }
    }
    Some(PairingInfo {
        host: host?,
        port: port?,
        fingerprint: fp?,
        token: token?,
    })
}

/// Best-effort primary LAN IPv4 (no packets are sent).
pub fn local_ip() -> Option<std::net::IpAddr> {
    let s = std::net::UdpSocket::bind("0.0.0.0:0").ok()?;
    s.connect("192.0.2.1:9").ok()?; // TEST-NET, routing lookup only
    Some(s.local_addr().ok()?.ip())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn uri_roundtrip() {
        let p = PairingInfo {
            host: "192.168.1.5".into(),
            port: 47470,
            fingerprint: "ab".into(),
            token: "123456".into(),
        };
        assert_eq!(parse_pairing_uri(&pairing_uri(&p)), Some(p));
    }
}
