# Optimization map

Every recommendation from the design, and the file that implements it.
✅ = implemented · 🗺️ = designed, on the roadmap (see ROADMAP.md).

## 1. Tech stack

| Recommendation | Status | Where |
|---|---|---|
| Kotlin + Jetpack Compose UI | ✅ | `android/app/src/main/java/app/flowcam/ui/MainScreen.kt` |
| Rust core via UniFFI (control plane) | ✅ | `rust/crates/flowcam-android/src/{lib,types,sender}.rs`, `uniffi.toml` |
| Raw JNI for the per-frame hot path | ✅ | `rust/crates/flowcam-android/src/jni_bridge.rs`, `android/.../net/NativeBridge.kt` |
| cargo-ndk build wired into Gradle | ✅ | `android/app/build.gradle.kts` (`cargoBuild`, `uniffiBindgen`) |
| C++ OBS plugin + Rust static lib (Corrosion) | ✅ | `obs-plugin/CMakeLists.txt` |
| One shared protocol crate for both sides + cbindgen header | ✅ | `rust/crates/flowcam-proto`, `obs-plugin/src/flowcam.h`, `rust/crates/flowcam-ffi/cbindgen.toml` |
| No Tauri / no webview in the media path | ✅ | (by design) |

## 2. Camera capture

| Recommendation | Status | Where |
|---|---|---|
| Camera2 directly (not CameraX) | ✅ | `camera/CameraController.kt` |
| Camera writes straight into encoder input Surface (zero-copy) | ✅ | `stream/StreamPipeline.kt#restartVideo` |
| Preview on SurfaceView (not TextureView), can be turned off | ✅ | `ui/MainScreen.kt#PreviewView`, preview toggle |
| Fixed AE fps range `[fps, fps]` | ✅ | `CameraCaps.pickFpsRange` |
| OIS on, EIS off | ✅ | `CameraController.createSession/applyOis` |
| FAST noise-reduction/edge modes (HQ modes can drop fps) | ✅ | `CameraController.createSession` |
| Lens switching incl. physical cameras (ultrawide/tele) | ✅ | `CameraCaps.lenses`, `OutputConfiguration.setPhysicalCameraId` |
| Zoom (CONTROL_ZOOM_RATIO, crop fallback), torch, AF/AE/AWB locks, EV, tap-to-focus | ✅ | `CameraController.apply` |
| Constrained high-speed session for ≥120 fps | ✅ | `CameraController.open` (`SESSION_HIGH_SPEED`) |
| Camera timestamps normalized to CLOCK_BOOTTIME | ✅ | `StreamPipeline` (`ptsOffsetUs`), `flowcam-proto/src/time.rs` |

## 3. Video encoding

| Recommendation | Status | Where |
|---|---|---|
| H.264 default, HEVC option | ✅ | `EncoderParams.mime`, OBS "Codec" property |
| Hardware encoder preferred, FEATURE_LowLatency preferred | ✅ | `encoder/EncoderSelector.kt` |
| MediaCodec async mode on dedicated high-priority thread | ✅ | `VideoEncoder` (`setCallback`, `THREAD_PRIORITY_URGENT_DISPLAY`) |
| `KEY_LOW_LATENCY=1` | ✅ | `VideoEncoder.buildFormat` |
| `KEY_PRIORITY=0`, `KEY_OPERATING_RATE`, `KEY_LATENCY=1` | ✅ | `VideoEncoder.buildFormat` |
| `KEY_MAX_B_FRAMES=0` | ✅ | `VideoEncoder.buildFormat` |
| CBR | ✅ | `VideoEncoder.buildFormat` |
| High (AVC) / Main (HEVC) profile without B-frames | ✅ | `VideoEncoder.buildFormat` |
| Intra-refresh instead of periodic IDR spikes | ✅ | `KEY_INTRA_REFRESH_PERIOD` |
| `KEY_PREPEND_HEADER_TO_SYNC_FRAMES`, CSD cache fallback for API < 29 | ✅ | `VideoEncoder` |
| Live bitrate change / on-demand sync frame | ✅ | `VideoEncoder.setBitrate/requestKeyframe` |
| Fallback to minimal format if a vendor rejects optional keys | ✅ | `VideoEncoder.start` |
| Explicit BT.709 limited-range signalling | ✅ | `VideoEncoder.buildFormat` |
| Bitrate guide (720p60 8 / 1080p30 10-12 / 1080p60 15-20 Mbps USB) | ✅ | OBS "Max bitrate" slider (default 12) + ABR; table in BUILDING.md |

## 4. Audio

| Recommendation | Status | Where |
|---|---|---|
| Oboe / AAudio, exclusive, low-latency mode | ✅ | `flowcam-android/src/audio.rs` |
| Opus, 48 kHz, 10 ms frames, low-delay application | ✅ | `audio.rs#OpusPacketizer` |
| UNPROCESSED / CAMCORDER input presets | ✅ | `audio.rs`, "Raw microphone" toggle |
| Same clock as video for A/V sync | ✅ | `time.rs` (BOOTTIME), plugin `presentation_fc_us` |
| Opus packet-loss concealment on the receiver | ✅ | `flowcam-ffi/src/hub.rs` (`decode_float(None)`) |
| libopus linked statically (no runtime dep) | ✅ | `rust/.cargo/config.toml`, `audiopus_sys` `static` |

## 5. USB link

| Recommendation | Status | Where |
|---|---|---|
| `adb reverse` TCP, automatic on plug-in | ✅ | `obs-plugin/src/adb-manager.cpp` |
| Bundled adb support (falls back to PATH) | ✅ | `adb-manager.cpp#find_adb` (`data/adb/`) |
| TCP_NODELAY, small bounded send queue (3 frames), batched writes | ✅ | `flowcam-transport/src/stream.rs` |
| Control prioritized over media | ✅ | `stream.rs#writer` (biased select) |
| USB trusted without pairing (adb already authorized) | ✅ | `hub.rs#handle_conn(trusted)` |
| Android Open Accessory (driverless USB) | 🗺️ | ROADMAP.md |

## 6. Wi-Fi link

| Recommendation | Status | Where |
|---|---|---|
| QUIC (quinn): unreliable datagrams for media, reliable stream for control | ✅ | `flowcam-transport/src/quic.rs` |
| BBR congestion control, PMTU discovery, 2 s keep-alive, 6 s idle timeout | ✅ | `quic.rs#transport_config` |
| Fragmentation sized to live `max_datagram_size` | ✅ | `flowcam-proto/src/frag.rs#fragment` |
| `WIFI_MODE_FULL_LOW_LATENCY` lock | ✅ | `system/LinkLocks.kt` |
| 2.4 GHz detection + warning | ✅ | `LinkLocks.on24GHz`, `MainScreen` hint |
| SRT fallback (play `srt://` in OBS Media Source without plugin) | 🗺️ | ROADMAP.md |

## 7. Discovery, pairing, security

| Recommendation | Status | Where |
|---|---|---|
| mDNS/DNS-SD advertise (OBS) + browse (phone) | ✅ | `flowcam-transport/src/discovery.rs` |
| Multicast lock on Android | ✅ | `LinkLocks` |
| QR pairing (IP, port, cert fingerprint, token) | ✅ | `obs-plugin/src/pairing-dialog.cpp`, `pairing/QrPairing.kt`, `flowcam://` deep link |
| Manual IP + PIN fallback | ✅ | `MainScreen.ManualConnect` |
| TLS 1.3 with pinned self-signed cert, 6-digit token | ✅ | `quic.rs#PinnedVerifier`, `identity.rs` |

## 8. Smoothness: adaptive streaming and jitter

| Recommendation | Status | Where |
|---|---|---|
| Receiver reports every 250 ms (loss, jitter, buffer) | ✅ | `hub.rs` (`report` tick) |
| ABR: ×0.7 fast down, ×1.08/s slow up after 3 s clean | ✅ | `flowcam-proto/src/abr.rs` |
| Thermal bitrate ceiling | ✅ | `ThermalGovernor` → `FlowSender.set_bitrate_ceiling` |
| Drop, don't queue (phone) + resync on keyframe | ✅ | `sender.rs#push_video` (`need_sync`, backlog check) |
| Drop, don't queue (OBS decode queue > 6) | ✅ | `flowcam-source.cpp#cb_video` |
| Adaptive jitter buffer: 0 ms clean, 1-3 frames when jittery, fast attack/slow release | ✅ | `flowcam-proto/src/jitter.rs`, `flowcam-source.cpp#present` |
| Latency modes Lowest / Adaptive / Smooth | ✅ | OBS "Latency mode" property |
| NTP-style clock offset (min-RTT filter) | ✅ | `flowcam-proto/src/clock.rs` |
| Ordered reassembly with bounded wait; late packets discarded | ✅ | `frag.rs#Reassembler` |
| Rate-limited keyframe requests (no keyframe storms) | ✅ | `flowcam-proto/src/keyframe.rs` (both sides) |

## 9. OBS plugin

| Recommendation | Status | Where |
|---|---|---|
| `OBS_SOURCE_ASYNC_VIDEO`, `obs_source_output_video2` with timestamps | ✅ | `flowcam-source.cpp` |
| `obs_source_set_async_unbuffered(true)` | ✅ | `src_create` |
| Audio via `obs_source_output_audio`, same timeline | ✅ | `cb_audio` |
| FFmpeg HW decode: D3D11VA/DXVA2 (Win), VideoToolbox (mac), VAAPI/CUDA (Linux), SW fallback | ✅ | `decoder.cpp` |
| `AV_CODEC_FLAG_LOW_DELAY`, slice threads only (no frame threading) | ✅ | `decoder.cpp#open` (verified: 0-frame delay, `tests/decoder_test.cpp`) |
| Native NV12/I420/P010 output, GPU colour conversion in OBS | ✅ | `flowcam-source.cpp#to_obs_format` |
| Correct colour matrix/range from the bitstream | ✅ | `present` (`video_format_get_parameters_for_format`) |
| Pooled packet buffers (no per-frame allocation) | ✅ | `FlowcamSource::pool` |
| Properties: device, resolution (incl. 9:16), fps, codec, bitrate, latency, HW decode, audio, record-on-phone, lens, zoom, torch, AF, locks, EV, OIS | ✅ | `src_properties` |
| Live stats in properties + log | ✅ | `src_properties` (`stats`) |
| Multi-phone (one hub, many sources) | ✅ | `hub.rs#resolve` |
| Auto-reconnect + immediate keyframe (no black screen) | ✅ | `hub.rs` (re-bind, `RequestKeyframe`), `sender.rs#connection_loop` |
| Keyframe on scene activation | ✅ | `src_activate` |
| Virtual webcam for Zoom/Meet | ✅ | Use OBS Virtual Camera (built into OBS) |

## 10. Phone performance and heat

| Recommendation | Status | Where |
|---|---|---|
| Foreground service `camera|microphone`, works screen-off | ✅ | `stream/StreamService.kt`, manifest |
| No per-frame Kotlin allocations, direct ByteBuffer to Rust | ✅ | `VideoEncoder` callback, `NativeBridge` |
| Thermal headroom forecast + status listener, step-down 60→30 fps → 1080p→720p, recover after 60 s | ✅ | `system/ThermalGovernor.kt`, `StreamPipeline.effectiveConfig` |
| Sustained performance mode | ✅ | `MainActivity.onCreate` |
| Partial wake lock | ✅ | `LinkLocks` |
| Stealth (black) screen | ✅ | `MainActivity.setStealth` |
| Portrait 9:16 rendered on GPU (still zero-copy) | ✅ | `gl/GlRotator.kt` |
| Record backup on phone from the same bitstream (no 2nd encoder) | ✅ (video) / 🗺️ (audio track) | `record/LocalRecorder.kt` |

## 11. Build, packaging, quality

| Recommendation | Status | Where |
|---|---|---|
| arm64-v8a only, R8 + resource shrinking, uncompressed .so | ✅ | `android/app/build.gradle.kts` |
| Release profile: fat LTO, 1 codegen unit, panic=abort, strip | ✅ | `rust/Cargo.toml` |
| `tracing` logs → logcat (Android) / `blog` (OBS) | ✅ | `flowcam-android/src/lib.rs`, `flowcam_set_log_callback` |
| CI: Rust tests + clippy, OBS plugin matrix, Android build | ✅ | `.github/workflows/*.yml` |
| Stats overlay in app and OBS | ✅ | `MainScreen.StatsOverlay`, OBS properties |
| Perfetto profiling + glass-to-glass latency test procedure | ✅ | `docs/TESTING.md` |
