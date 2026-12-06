//! Keyframe request rate limiter. Prevents "keyframe storms" (each IDR is 5-10x the size of a
//! P-frame; requesting them back to back on a lossy link makes the congestion worse).

pub struct KeyframeLimiter {
    min_interval_us: i64,
    last_us: i64,
}

impl KeyframeLimiter {
    pub fn new(min_interval_us: i64) -> Self {
        Self {
            min_interval_us,
            last_us: i64::MIN / 2,
        }
    }

    pub fn should_request(&mut self, now_us: i64) -> bool {
        if now_us - self.last_us >= self.min_interval_us {
            self.last_us = now_us;
            true
        } else {
            false
        }
    }

    pub fn force(&mut self, now_us: i64) {
        self.last_us = now_us;
    }
}
