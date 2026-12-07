//! Adaptive bitrate controller (runs on the phone, fed by ReceiverReports + local send backlog).
//!
//! Multiplicative decrease (x0.7 by default, at most every 500 ms) on loss / backlog / jitter
//! spikes, slow additive-ish increase (x1.08 per second) after 3 s of clean reports.
//! A thermal ceiling (from ThermalGovernor.kt) caps the maximum.
//!
//! [AbrBias] biases how readily that decrease triggers — the user-facing "prioritize quality vs.
//! latency" choice. It only affects the decrease side (thresholds + cut severity); the increase
//! side is unchanged by design, since "grow back faster" isn't part of that choice.

/// User-facing bias on the ABR's congestion sensitivity. Quality tolerates worse network
/// conditions before cutting bitrate (and cuts less when it does); Latency reacts sooner and
/// cuts harder. Balanced preserves this controller's original, un-biased behavior.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum AbrBias {
    Quality,
    #[default]
    Balanced,
    Latency,
}

impl AbrBias {
    fn loss_threshold_permille(&self) -> u16 {
        match self {
            AbrBias::Quality => 35,
            AbrBias::Balanced => 20,
            AbrBias::Latency => 10,
        }
    }
    fn backlog_threshold(&self) -> f32 {
        match self {
            AbrBias::Quality => 0.65,
            AbrBias::Balanced => 0.5,
            AbrBias::Latency => 0.35,
        }
    }
    fn jitter_threshold_us(&self) -> u32 {
        match self {
            AbrBias::Quality => 60_000,
            AbrBias::Balanced => 40_000,
            AbrBias::Latency => 25_000,
        }
    }
    fn decrease_factor(&self) -> f64 {
        match self {
            AbrBias::Quality => 0.85,
            AbrBias::Balanced => 0.7,
            AbrBias::Latency => 0.6,
        }
    }
}

pub struct AbrController {
    pub min_bps: u32,
    pub max_bps: u32,
    ceiling_bps: u32,
    current_bps: u32,
    last_decrease_us: i64,
    last_increase_us: i64,
    clean_since_us: Option<i64>,
    bias: AbrBias,
}

impl AbrController {
    pub fn new(min_bps: u32, max_bps: u32, start_bps: u32) -> Self {
        Self {
            min_bps,
            max_bps,
            ceiling_bps: u32::MAX,
            current_bps: start_bps.clamp(min_bps, max_bps),
            last_decrease_us: i64::MIN / 2,
            last_increase_us: i64::MIN / 2,
            clean_since_us: None,
            bias: AbrBias::default(),
        }
    }

    pub fn set_bias(&mut self, bias: AbrBias) {
        self.bias = bias;
    }

    pub fn current(&self) -> u32 {
        self.current_bps
    }

    fn cap(&self) -> u32 {
        self.max_bps.min(self.ceiling_bps).max(self.min_bps)
    }

    pub fn set_limits(&mut self, min_bps: u32, max_bps: u32) -> Option<u32> {
        self.min_bps = min_bps;
        self.max_bps = max_bps.max(min_bps);
        self.clamp_now()
    }

    /// Thermal / battery cap. Returns new bitrate if it changed.
    pub fn set_ceiling(&mut self, ceiling_bps: u32) -> Option<u32> {
        self.ceiling_bps = ceiling_bps;
        self.clamp_now()
    }

    fn clamp_now(&mut self) -> Option<u32> {
        let c = self.current_bps.clamp(self.min_bps, self.cap());
        (c != self.current_bps).then(|| {
            self.current_bps = c;
            c
        })
    }

    pub fn on_report(
        &mut self,
        loss_permille: u16,
        jitter_us: u32,
        backlog_ratio: f32,
        now_us: i64,
    ) -> Option<u32> {
        let congested = loss_permille > self.bias.loss_threshold_permille()
            || backlog_ratio > self.bias.backlog_threshold()
            || jitter_us > self.bias.jitter_threshold_us();
        if congested {
            self.clean_since_us = None;
            if now_us - self.last_decrease_us >= 500_000 {
                let new = ((self.current_bps as f64) * self.bias.decrease_factor()) as u32;
                let new = new.clamp(self.min_bps, self.cap());
                self.last_decrease_us = now_us;
                if new != self.current_bps {
                    self.current_bps = new;
                    return Some(new);
                }
            }
            return None;
        }
        let since = *self.clean_since_us.get_or_insert(now_us);
        if now_us - since >= 3_000_000 && now_us - self.last_increase_us >= 1_000_000 {
            let new = (((self.current_bps as f64) * 1.08) as u32 + 50_000).min(self.cap());
            self.last_increase_us = now_us;
            if new != self.current_bps {
                self.current_bps = new;
                return Some(new);
            }
        }
        self.clamp_now()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn decreases_on_loss_and_recovers() {
        let mut a = AbrController::new(1_000_000, 10_000_000, 8_000_000);
        assert_eq!(a.on_report(100, 0, 0.0, 0), Some(5_600_000));
        assert_eq!(a.on_report(100, 0, 0.0, 100_000), None); // cooldown
        let mut t = 1_000_000;
        let mut last = None;
        while t < 10_000_000 {
            if let Some(b) = a.on_report(0, 1_000, 0.0, t) {
                last = Some(b);
            }
            t += 250_000;
        }
        assert!(last.unwrap() > 5_600_000);
        assert_eq!(a.set_ceiling(2_000_000), Some(2_000_000));
    }
}
