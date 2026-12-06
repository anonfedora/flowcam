# Roadmap

## Milestones

| # | Milestone | State |
|---|---|---|
| 1 | USB, H.264, 1080p30, OBS source, video | ✅ code complete |
| 2 | Opus audio + A/V sync | ✅ code complete |
| 3 | Wi-Fi (QUIC), mDNS, QR pairing, manual IP | ✅ code complete |
| 4 | ABR, thermal step-down, stats overlays | ✅ code complete |
| 5 | Manual camera controls, lens switching, HEVC, 60/120 fps, portrait | ✅ code complete |
| 6 | First Android device build + tuning pass on 3–5 phones (Samsung, Pixel, Xiaomi/Tecno/Infinix) | ⏳ next |
| 7 | Items below | 🗺️ |

## Designed, not yet built

* **SRT fallback mode** — phone also exposes `srt://<phone>:9000?mode=listener&latency=60`
  (libsrt via the `srt-rs` bindings, MPEG-TS mux of the same H.264 bitstream) so OBS's built-in
  Media Source can play it with no plugin. Lower priority than QUIC; useful for machines where the
  plugin can't be installed.
* **Android Open Accessory (AOA)** — driverless USB without developer mode: the plugin opens the phone
  as an accessory via libusb, the app receives a `UsbAccessory` stream. Removes the adb requirement.
* **Audio in the phone-side backup recording** — encode AAC from the same PCM (MediaCodec) and mux
  with `LocalRecorder`.
* **Live stats dock in OBS** — a Qt dock (obs-frontend-api) showing every FlowCam source's stats live.
* **HDR/10-bit HEVC** — `COLOR_TRANSFER_HLG`, `HEVCProfileMain10`; the plugin already maps P010/I010
  and BT.2100 to OBS formats.
* **GPU zero-copy decode on Windows** — D3D11 shared texture into a sync OBS source instead of
  downloading NV12 (saves one ~3 MB copy per 1080p frame).
* **iOS app** — the Rust core is portable; needs AVFoundation + VideoToolbox front end.
