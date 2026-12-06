//! One monotonic clock per device, in microseconds.
//!
//! On Android we use CLOCK_BOOTTIME because that is the domain of Camera2
//! `SENSOR_TIMESTAMP` (TIMESTAMP_SOURCE_REALTIME) and `SystemClock.elapsedRealtimeNanos()`.
//! Video PTS (camera sensor time), audio PTS and clock-sync pings therefore all share
//! ONE clock, which is what keeps A/V in sync on the desktop.

#[cfg(target_os = "android")]
pub fn now_us() -> i64 {
    let mut ts = libc::timespec {
        tv_sec: 0,
        tv_nsec: 0,
    };
    // SAFETY: valid pointer to a timespec on the stack.
    unsafe { libc::clock_gettime(libc::CLOCK_BOOTTIME, &mut ts) };
    ts.tv_sec as i64 * 1_000_000 + ts.tv_nsec as i64 / 1_000
}

#[cfg(not(target_os = "android"))]
pub fn now_us() -> i64 {
    use std::sync::OnceLock;
    use std::time::Instant;
    static START: OnceLock<Instant> = OnceLock::new();
    START.get_or_init(Instant::now).elapsed().as_micros() as i64
}

/// Wrapping sequence comparison: true if `a` is before `b`.
#[inline]
pub fn seq_lt(a: u32, b: u32) -> bool {
    (a.wrapping_sub(b) as i32) < 0
}
