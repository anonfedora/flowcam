# Testing and measuring

## Automated

| Test | Command | Checks |
|---|---|---|
| Rust unit tests | `cd rust && cargo test` | header roundtrip, fragmentation/reassembly, loss timeout, late packets, clock offset, jitter sizing, ABR, pairing URI, Opus packetizer |
| End-to-end hub | `cargo test -p flowcam-ffi --test e2e` | real hub on TCP + QUIC, 50 KB and 200 KB frames, audio, wrong-token rejection, cert-pin mismatch, clock sync, disconnect event |
| Decoder latency | see below | 1 access unit in → 1 picture out (0-frame delay), H.264 and HEVC |

```bash
ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=30 -t 2 -c:v libx264 -bf 0 -g 30 -f h264 /tmp/t.h264
ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=30 -t 2 -c:v libx265 -bf 0 -g 30 -f hevc /tmp/t.hevc
g++ -std=c++17 -O2 -I/usr/include/obs obs-plugin/tests/decoder_test.cpp obs-plugin/src/decoder.cpp \
    -lavcodec -lavutil -o /tmp/decoder_test
/tmp/decoder_test /tmp/t.h264 && /tmp/decoder_test /tmp/t.hevc
```

## Glass-to-glass latency

1. On the PC open a millisecond stopwatch (e.g. a browser page with a ms counter) on a high-refresh monitor.
2. Point the phone at it; show the FlowCam source in an OBS projector next to the stopwatch.
3. Photograph both with a third camera (or use a 240 fps slow-motion video); difference = latency.
4. Repeat 10× per mode (USB / Wi-Fi 5 GHz / Wi-Fi 2.4 GHz) and per latency mode.

Targets: USB ≈ 50–80 ms, good 5 GHz Wi-Fi ≈ 80–150 ms.

## Smoothness under bad Wi-Fi

Linux PC as hotspot, then add impairment on the Wi-Fi interface:

```bash
sudo tc qdisc add dev wlan0 root netem delay 10ms 15ms loss 2%
# ... observe OBS stats (jitter, buffer, loss) and the picture ...
sudo tc qdisc del dev wlan0 root
```

Expected: buffer rises to 1–3 frames, bitrate steps down, picture stays fluid; after removing the
impairment the buffer returns to 0 ms within ~10 s and bitrate climbs back.

## Long-session / thermal

Run 1080p60 for 60 minutes without charging, then with charging. Watch the app overlay (heat,
quality step) and OBS stats. Expected: step-down before throttling, no dropped connection.

## Profiling

* **Android:** Perfetto (`adb shell perfetto` or ui.perfetto.dev) with `gfx`, `camera`, `video`,
  `sched`, `freq`, `thermal` categories. Check that `flowcam-encoder` callbacks are < 2 ms and that
  no GC events coincide with frame drops.
* **OBS:** *View → Stats* (skipped/lagged frames) and the FlowCam source's properties panel.
