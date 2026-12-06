//! Adaptive jitter-buffer sizing.
//!
//! This is the core "smooth without giving up latency" feature:
//! * RFC 3550 inter-arrival jitter estimate.
//! * Fast attack: buffer grows immediately when jitter appears.
//! * Slow release: shrinks ~2 ms per second once the network calms down.
//! * Below a threshold the target snaps to 0 => fully unbuffered on a clean link (USB).

use crate::control::LatencyMode;

pub struct JitterEstimator {
    last: Option<(i64, i64)>,
    jitter_us: f64,
    target_us: f64,
    last_update_us: i64,
    pub min_us: f64,
    pub max_us: f64,
    pub smooth_fixed_us: u32,
    /// Below this, report 0 (unbuffered).
    pub snap_to_zero_us: f64,
}

impl Default for JitterEstimator {
    fn default() -> Self {
        Self {
            last: None,
            jitter_us: 0.0,
            target_us: 0.0,
            last_update_us: 0,
            min_us: 0.0,
            max_us: 100_000.0,
            smooth_fixed_us: 120_000,
            snap_to_zero_us: 4_000.0,
        }
    }
}

impl JitterEstimator {
    pub fn reset(&mut self) {
        self.last = None;
        self.jitter_us = 0.0;
        self.target_us = 0.0;
    }

    pub fn on_frame(&mut self, pts_us: i64, arrival_us: i64) {
        if let Some((lp, la)) = self.last {
            let d = (arrival_us - la) - (pts_us - lp);
            self.jitter_us += ((d.abs() as f64) - self.jitter_us) / 16.0;
        }
        self.last = Some((pts_us, arrival_us));

        let wanted = (self.jitter_us * 3.0).clamp(self.min_us, self.max_us);
        let dt_s = if self.last_update_us == 0 {
            0.0
        } else {
            (arrival_us - self.last_update_us).max(0) as f64 / 1e6
        };
        self.last_update_us = arrival_us;
        if wanted > self.target_us {
            self.target_us = wanted; // fast attack
        } else {
            self.target_us = (self.target_us - 2_000.0 * dt_s).max(wanted); // slow release
        }
    }

    pub fn jitter_us(&self) -> u32 {
        self.jitter_us as u32
    }

    pub fn target_delay_us(&self, mode: LatencyMode) -> u32 {
        match mode {
            LatencyMode::Lowest => 0,
            LatencyMode::Smooth => self.smooth_fixed_us.max(self.target_us as u32),
            LatencyMode::Adaptive => {
                if self.target_us < self.snap_to_zero_us {
                    0
                } else {
                    self.target_us as u32
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn clean_link_is_unbuffered_and_jitter_grows_buffer() {
        let mut j = JitterEstimator::default();
        for i in 0..60 {
            j.on_frame(i * 33_333, 1_000_000 + i * 33_333);
        }
        assert_eq!(j.target_delay_us(LatencyMode::Adaptive), 0);
        for i in 60..120 {
            let wobble = if i % 2 == 0 { 25_000 } else { 0 };
            j.on_frame(i * 33_333, 1_000_000 + i * 33_333 + wobble);
        }
        assert!(j.target_delay_us(LatencyMode::Adaptive) > 20_000);
    }
}
