# Architecture

## Data path (one video frame)

1. **Camera2** renders the frame into MediaCodec's input `Surface` (GPU memory; for 9:16 portrait,
   `GlRotator` draws it rotated into that Surface instead). The sensor timestamp travels with it.
2. **MediaCodec** (hardware, async mode) emits an encoded access unit in a *direct* `ByteBuffer`.
3. `VideoEncoder` calls `NativeBridge.pushVideo(handle, buffer, offset, size, pts, flags)`.
   Rust reads the buffer in place (`GetDirectBufferAddress`).
4. `flowcam-android::Shared::push_video` applies **drop-don't-queue** (backlog > 75 % or queue full →
   drop, set `need_sync`, request a sync frame) and sends:
   * USB: one length-prefixed record on the TCP stream (adb reverse tunnel).
   * Wi-Fi: N QUIC datagrams sized to the live path MTU.
5. **OBS hub** (`flowcam-ffi`) reassembles in order (bounded wait, late packets discarded), updates
   the jitter estimator and hands the access unit to the bound source via a C callback.
6. `flowcam-source.cpp` copies it into a pooled buffer and wakes the **decode thread**.
7. **FFmpeg** decodes immediately (low-delay, hardware), the frame is held until its presentation
   time (`capture time + base one-way delay + adaptive jitter target`, 0 on a clean link), then
   `obs_source_output_video2` (unbuffered async source).

Audio: Oboe callback → 10 ms Opus frames (Rust) → same link → Opus decode/PLC in the hub →
`obs_source_output_audio` with a timestamp on the same timeline as video.

## Threads

| Side | Thread | Work |
|---|---|---|
| Phone | `flowcam-camera` | Camera2 callbacks, capture requests |
| Phone | `flowcam-encoder` (urgent display priority) | MediaCodec callbacks → JNI push |
| Phone | `flowcam-gl` | portrait rotation only |
| Phone | Oboe audio thread | capture + Opus encode + send |
| Phone | `flowcam-net` ×2 (tokio) | connect/reconnect, control, ABR |
| Phone | `flowcam-pipeline` | all pipeline reconfiguration (serialized) |
| OBS | `flowcam-hub` ×2 (tokio) | accept, reassemble, clock sync, reports, Opus decode |
| OBS | `flowcam-decode` (per source) | FFmpeg decode + pacing |
| OBS | adb manager | `adb devices` poll + `adb reverse` |

## Connection model

* The **OBS plugin is the server**: TCP `127.0.0.1:47470` (USB through `adb reverse`) and UDP
  `0.0.0.0:47470` (QUIC). It advertises `_flowcam._udp.local.`.
* The **phone is the client**. Auto mode: try `127.0.0.1:47470` for 300 ms (works only if adb reverse
  is active = USB), then Wi-Fi via the paired host or mDNS.
* `Hello` → `Welcome`. Wi-Fi requires the pairing token; the phone pins the OBS cert fingerprint.
* Each OBS source is a *session* bound to a device id, or "auto" (= first phone not claimed by another
  source). Sessions outlive connections: a reconnecting phone re-binds, and a keyframe is requested
  immediately so there is no black screen.

## Clock domains

* Phone: CLOCK_BOOTTIME µs (camera `SENSOR_TIMESTAMP` when the source is REALTIME; otherwise shifted
  from CLOCK_MONOTONIC in `StreamPipeline`), also used for audio and pong timestamps.
* OBS: Rust monotonic µs (`flowcam_now_us`), mapped to `os_gettime_ns()` at presentation.
* Offset: NTP-style ping/pong every 500 ms, minimum-RTT sample of the last 16.

## Why these choices

* **QUIC datagrams instead of TCP or reliable streams on Wi-Fi:** a lost packet must cost one glitch,
  never a retransmission stall that delays every later frame.
* **TCP on USB:** the adb tunnel is lossless and only carries TCP.
* **Decoder in OBS, not in Rust:** FFmpeg is already shipped with OBS and has the best hardware support.
* **Rust on both sides:** a single implementation of the packet format and the timing algorithms.
