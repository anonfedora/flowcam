//! NTP-style clock offset estimation (phone clock -> OBS clock).
//!
//! The sample with the smallest RTT in a sliding window is the least affected by
//! queueing, so its offset is used. This lets the OBS side place phone timestamps
//! (camera sensor time) on its own timeline for pacing and A/V sync.

use std::collections::VecDeque;

#[derive(Clone, Copy, Debug)]
struct Sample {
    rtt_us: i64,
    offset_us: i64,
}

pub struct ClockSync {
    window: VecDeque<Sample>,
    cap: usize,
    best: Option<Sample>,
}

impl Default for ClockSync {
    fn default() -> Self {
        Self::new(16)
    }
}

impl ClockSync {
    pub fn new(cap: usize) -> Self {
        Self {
            window: VecDeque::with_capacity(cap),
            cap,
            best: None,
        }
    }

    /// t0 local send, t1 remote recv, t2 remote send, t3 local recv.
    pub fn add(&mut self, t0: i64, t1: i64, t2: i64, t3: i64) {
        let rtt = (t3 - t0) - (t2 - t1);
        if rtt < 0 {
            return;
        }
        let offset = ((t1 - t0) + (t2 - t3)) / 2; // remote - local
        if self.window.len() == self.cap {
            self.window.pop_front();
        }
        self.window.push_back(Sample {
            rtt_us: rtt,
            offset_us: offset,
        });
        self.best = self.window.iter().copied().min_by_key(|s| s.rtt_us);
    }

    pub fn is_synced(&self) -> bool {
        self.best.is_some()
    }

    pub fn rtt_us(&self) -> i64 {
        self.best.map_or(0, |s| s.rtt_us)
    }

    /// Convert a remote timestamp into the local clock domain.
    pub fn remote_to_local(&self, remote_us: i64) -> Option<i64> {
        self.best.map(|s| remote_us - s.offset_us)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn estimates_offset() {
        let mut c = ClockSync::default();
        // remote is +1_000_000 ahead; one-way 2ms
        c.add(0, 1_002_000, 1_002_100, 4_100);
        c.add(10_000, 1_015_000, 1_015_050, 20_050); // asymmetric/queued sample, larger rtt
        let l = c.remote_to_local(1_100_000).unwrap();
        assert!((l - 100_000).abs() < 100);
    }
}
