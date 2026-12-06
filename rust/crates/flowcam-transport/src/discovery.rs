//! Zero-config discovery with mDNS / DNS-SD.
//! OBS advertises `_flowcam._udp.local.` with TXT {fp, ver, name}; the phone browses it.
//! (Android needs a WifiManager.MulticastLock while browsing — see LinkLocks.kt.)

use mdns_sd::{ServiceDaemon, ServiceEvent, ServiceInfo};
use std::collections::HashMap;
use std::net::IpAddr;
use std::time::{Duration, Instant};

pub const SERVICE_TYPE: &str = "_flowcam._udp.local.";

pub struct Advertiser {
    daemon: ServiceDaemon,
    fullname: String,
}

impl Drop for Advertiser {
    fn drop(&mut self) {
        let _ = self.daemon.unregister(&self.fullname);
        let _ = self.daemon.shutdown();
    }
}

pub fn advertise(
    instance: &str,
    port: u16,
    fingerprint: &str,
) -> Result<Advertiser, mdns_sd::Error> {
    let daemon = ServiceDaemon::new()?;
    let host: String = instance
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-')
        .collect();
    let host = format!(
        "{}.local.",
        if host.is_empty() {
            "flowcam-obs".into()
        } else {
            host
        }
    );
    let mut props = HashMap::new();
    props.insert("fp".to_string(), fingerprint.to_string());
    props.insert(
        "ver".to_string(),
        flowcam_proto::PROTOCOL_VERSION.to_string(),
    );
    props.insert("name".to_string(), instance.to_string());
    let info = ServiceInfo::new(SERVICE_TYPE, instance, &host, "", port, props)?.enable_addr_auto();
    let fullname = info.get_fullname().to_string();
    daemon.register(info)?;
    Ok(Advertiser { daemon, fullname })
}

#[derive(Debug, Clone)]
pub struct DiscoveredHost {
    pub name: String,
    pub addrs: Vec<IpAddr>,
    pub port: u16,
    pub fingerprint: Option<String>,
}

/// Blocking browse; run it on a blocking thread.
pub fn browse(timeout: Duration) -> Vec<DiscoveredHost> {
    let Ok(daemon) = ServiceDaemon::new() else {
        return vec![];
    };
    let Ok(rx) = daemon.browse(SERVICE_TYPE) else {
        return vec![];
    };
    let deadline = Instant::now() + timeout;
    let mut out: Vec<DiscoveredHost> = Vec::new();
    while let Some(left) = deadline.checked_duration_since(Instant::now()) {
        match rx.recv_timeout(left) {
            Ok(ServiceEvent::ServiceResolved(info)) => {
                let mut addrs: Vec<IpAddr> = info.get_addresses().iter().copied().collect();
                addrs.sort_by_key(|a| !a.is_ipv4()); // prefer IPv4
                out.push(DiscoveredHost {
                    name: info
                        .get_property_val_str("name")
                        .unwrap_or(info.get_fullname())
                        .to_string(),
                    addrs,
                    port: info.get_port(),
                    fingerprint: info.get_property_val_str("fp").map(str::to_string),
                });
            }
            Ok(_) => {}
            Err(_) => break,
        }
    }
    let _ = daemon.shutdown();
    out
}
