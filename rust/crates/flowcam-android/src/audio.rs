//! Low-latency microphone path: Oboe (AAudio, exclusive, low-latency performance mode)
//! -> 10 ms frames -> Opus (RESTRICTED_LOWDELAY, CELT only, ~5 ms algorithmic delay) -> link.
//!
//! Timestamps are taken from the same CLOCK_BOOTTIME domain as camera sensor timestamps, so
//! audio and video line up on the OBS side without manual sync offsets.

use crate::sender::Shared;
use std::sync::Arc;

pub const SAMPLE_RATE: u32 = 48_000;
pub const FRAME_SAMPLES: usize = 480; // 10 ms
pub const OPUS_BITRATE: i32 = 96_000;

pub struct OpusPacketizer {
    enc: audiopus::coder::Encoder,
    pcm: Vec<f32>,
    out: Vec<u8>,
}

impl OpusPacketizer {
    pub fn new() -> Result<Self, String> {
        let mut enc = audiopus::coder::Encoder::new(
            audiopus::SampleRate::Hz48000,
            audiopus::Channels::Mono,
            audiopus::Application::LowDelay,
        )
        .map_err(|e| e.to_string())?;
        enc.set_bitrate(audiopus::Bitrate::BitsPerSecond(OPUS_BITRATE))
            .map_err(|e| e.to_string())?;
        Ok(Self {
            enc,
            pcm: Vec::with_capacity(FRAME_SAMPLES * 4),
            out: vec![0u8; 1500],
        })
    }

    /// Feed captured samples; emits one Opus packet per complete 10 ms frame.
    pub fn feed(
        &mut self,
        samples: &[f32],
        first_sample_pts_us: i64,
        mut emit: impl FnMut(&[u8], i64),
    ) {
        let buffered_before = self.pcm.len() as i64;
        self.pcm.extend_from_slice(samples);
        let mut consumed = 0usize;
        while self.pcm.len() - consumed >= FRAME_SAMPLES {
            let frame = &self.pcm[consumed..consumed + FRAME_SAMPLES];
            let pts = first_sample_pts_us
                + ((consumed as i64 - buffered_before) * 1_000_000) / SAMPLE_RATE as i64;
            if let Ok(n) = self.enc.encode_float(frame, &mut self.out) {
                emit(&self.out[..n], pts);
            }
            consumed += FRAME_SAMPLES;
        }
        self.pcm.drain(..consumed);
    }
}

#[cfg(target_os = "android")]
mod imp {
    use super::*;
    use flowcam_proto::time::now_us;
    use oboe::{
        AudioInputCallback, AudioInputStreamSafe, AudioStream, AudioStreamAsync,
        AudioStreamBuilder, DataCallbackResult, Input, InputPreset, Mono, PerformanceMode,
        SharingMode,
    };

    struct Cb {
        shared: Arc<Shared>,
        opus: OpusPacketizer,
    }

    impl AudioInputCallback for Cb {
        type FrameType = (f32, Mono);
        fn on_audio_ready(
            &mut self,
            _s: &mut dyn AudioInputStreamSafe,
            frames: &[f32],
        ) -> DataCallbackResult {
            // Callback fires right after the buffer is filled: first sample ~= now - duration.
            let dur_us = frames.len() as i64 * 1_000_000 / SAMPLE_RATE as i64;
            let pts = now_us() - dur_us;
            let shared = &self.shared;
            if !frames.is_empty() {
                let rms = (frames.iter().map(|s| s * s).sum::<f32>() / frames.len() as f32).sqrt();
                shared.set_mic_level(rms);
            }
            self.opus
                .feed(frames, pts, |pkt, t| shared.push_audio(pkt, t));
            DataCallbackResult::Continue
        }
    }

    pub struct AudioCapture {
        stream: AudioStreamAsync<Input, Cb>,
    }

    // SAFETY: Oboe/AAudio stream handles may be started/stopped/closed from any thread (just not
    // from inside the data callback, which we never do). The callback state (Cb) is only touched by
    // the audio thread. FlowSender keeps this behind a Mutex, so access is serialized.
    unsafe impl Send for AudioCapture {}

    impl AudioCapture {
        pub fn start(shared: Arc<Shared>, unprocessed: bool) -> Result<Self, String> {
            let cb = Cb {
                shared,
                opus: OpusPacketizer::new()?,
            };
            let mut stream = AudioStreamBuilder::default()
                .set_input()
                .set_performance_mode(PerformanceMode::LowLatency)
                .set_sharing_mode(SharingMode::Exclusive)
                .set_input_preset(if unprocessed {
                    InputPreset::Unprocessed
                } else {
                    InputPreset::Camcorder
                })
                .set_sample_rate(SAMPLE_RATE as i32)
                .set_mono()
                .set_f32()
                .set_callback(cb)
                .open_stream()
                .map_err(|e| format!("{e:?}"))?;
            stream.start().map_err(|e| format!("{e:?}"))?;
            Ok(Self { stream })
        }
    }

    impl Drop for AudioCapture {
        fn drop(&mut self) {
            let _ = self.stream.stop();
        }
    }
}

#[cfg(not(target_os = "android"))]
mod imp {
    use super::*;
    /// Host builds (CI / unit tests): no microphone.
    pub struct AudioCapture;
    impl AudioCapture {
        pub fn start(_shared: Arc<Shared>, _unprocessed: bool) -> Result<Self, String> {
            Err("audio capture is only available on Android".into())
        }
    }
}

pub use imp::AudioCapture;

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn packetizes_10ms_frames() {
        let mut p = OpusPacketizer::new().unwrap();
        let mut n = 0;
        let mut pts = vec![];
        p.feed(&vec![0.0; 1000], 0, |_, t| {
            n += 1;
            pts.push(t)
        });
        assert_eq!(n, 2);
        assert_eq!(pts, vec![0, 10_000]);
        p.feed(&vec![0.0; 440], 20_833, |_, t| {
            n += 1;
            pts.push(t)
        });
        assert_eq!(n, 3);
    }
}
