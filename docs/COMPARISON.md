# FlowCam vs DroidCam OBS (design intent)

DroidCam OBS is mature: OBS plugin, Wi-Fi + USB, multiple phones, HEVC up to 4K60, hardware decode,
an "unbuffered" switch. Raw USB latency is near the hardware floor for both. FlowCam targets the gaps:

| Area | DroidCam OBS | FlowCam | Implementation |
|---|---|---|---|
| Bad Wi-Fi | manual choice between unbuffered (can judder) and buffered (adds delay) | adaptive: 0 ms buffer when clean, 1–3 frames only while jitter exists | `jitter.rs`, `present()` |
| Congestion | — | live ABR from 4 Hz receiver reports, drop-don't-queue | `abr.rs`, `sender.rs` |
| Packet loss | — | QUIC datagrams (no retransmit stalls) + intra-refresh + rate-limited IDR | `quic.rs`, `VideoEncoder`, `keyframe.rs` |
| Phone mic | developer recommends a separate mic | Opus 10 ms + shared-clock sync + PLC | `audio.rs`, `hub.rs` |
| Long sessions | user reports of drops/black screen | auto-reconnect + instant keyframe, thermal forecast step-down | `connection_loop`, `ThermalGovernor` |
| Portrait | 16:9/4:3 list; rotate in OBS | native 9:16 encode | `GlRotator` |
| Phone backup recording | requested by users | same bitstream muxed to MP4 | `LocalRecorder` |
| Diagnostics | — | live stats in app and OBS | `StatsOverlay`, OBS properties |

Pricing/licensing (free HD, open source) is a product decision, not code.
