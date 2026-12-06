# Wire protocol (v1)

Source of truth: `rust/crates/flowcam-proto`.

## Media header (20 bytes, little endian)

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | kind: 1 = video, 2 = audio |
| 1 | 1 | flags: 1 KEYFRAME, 2 CONFIG (SPS/PPS/VPS), 4 HEVC, 8 DISCONTINUITY |
| 2 | 2 | fragment index |
| 4 | 2 | fragment count |
| 6 | 2 | reserved |
| 8 | 4 | frame id (per kind, wrapping) |
| 12 | 8 | pts, µs, phone CLOCK_BOOTTIME |

Video payload: Annex-B H.264/HEVC access unit as produced by MediaCodec.
Audio payload: one Opus packet (48 kHz mono, 10 ms).

## Framing

* **USB / TCP:** `[channel u8][len u32 LE][payload]`; channel 0 = media (header + whole frame,
  fragment count 1), channel 1 = control.
* **Wi-Fi / QUIC:** media = DATAGRAM frames (header + fragment); control = first bidirectional
  stream, `[len u32 LE][postcard ControlMsg]`. ALPN `flowcam/1`, TLS 1.3.

## Control messages (postcard)

| Message | Direction | Purpose |
|---|---|---|
| `Hello{version, device_id, name, model, pair_token?, caps}` | phone → OBS | first message |
| `Welcome{accepted, reason?}` | OBS → phone | accept/reject |
| `Configure(StreamConfig)` | OBS → phone | resolution, fps, codec, bitrate range, intra-refresh, audio, record, portrait |
| `RequestKeyframe` | OBS → phone | decoder resync (rate limited) |
| `Camera(CameraCommand)` | OBS → phone | lens, zoom, torch, AF, locks, EV, OIS |
| `Ping{t0}` / `Pong{t0,t1,t2}` | OBS ↔ phone | clock offset + RTT |
| `ReceiverReport{loss‰, jitter, target_delay, frames, decode_errors}` | OBS → phone, 4 Hz | drives ABR |
| `PhoneStatus{thermal, headroom, battery, charging, bitrate, fps}` | phone → OBS, 1 Hz | stats |
| `StreamInfo{codec, w, h, fps, rotation}` | phone → OBS | on encoder (re)start |
| `Bye` | both | clean close |

## Pairing URI (QR)

`flowcam://pair?host=<ip>&port=<port>&fp=<sha256 hex of OBS cert>&token=<6 digits>`

Files kept in the OBS module config dir: `cert.der`, `key.der`, `pair_token.txt`
(delete `pair_token.txt` to revoke all paired phones).

## Versioning

`PROTOCOL_VERSION` is checked in `Hello`; a mismatch is rejected with a readable reason.
