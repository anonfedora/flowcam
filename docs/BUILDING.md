# Building

## Prerequisites

| Part | Needs |
|---|---|
| Rust core | Rust ≥ 1.80 (`rustup`), CMake (builds the bundled libopus) |
| OBS plugin | OBS Studio ≥ 30 dev files (libobs + obs-frontend-api), FFmpeg ≥ 6 dev files, Qt 6, CMake ≥ 3.22, a C++17 compiler |
| Android app | Android Studio / SDK 35, NDK 27, JDK 17, `rustup target add aarch64-linux-android`, `cargo install cargo-ndk` |

## Rust

```bash
cd rust
cargo test                 # unit tests + tests/e2e.rs (real hub, USB + Wi-Fi)
cargo clippy --all-targets
# regenerate the C header after changing flowcam-ffi's C API:
cargo install cbindgen
cd crates/flowcam-ffi && cbindgen --config cbindgen.toml --crate flowcam-ffi --output ../../../obs-plugin/src/flowcam.h
```

## OBS plugin

```bash
# Linux (Ubuntu): sudo apt install libobs-dev libavcodec-dev libavutil-dev qt6-base-dev cmake
cmake -S obs-plugin -B build-obs -DCMAKE_BUILD_TYPE=Release
cmake --build build-obs -j
sudo cmake --install build-obs           # or copy flowcam.so + data/ into ~/.config/obs-studio/plugins/flowcam/
```

**Windows / macOS:** build OBS (or download obs-deps + the OBS source) and pass
`-DCMAKE_PREFIX_PATH="<obs-build>;<obs-deps>;<Qt6>"`. For signed installers and notarization, copy
`obs-plugin/src`, `obs-plugin/data` and the target definitions from `obs-plugin/CMakeLists.txt` into
[obs-plugintemplate](https://github.com/obsproject/obs-plugintemplate), which already has CI for
Windows (installer), macOS (`.pkg`) and Linux (`.deb`). Keep the `corrosion_import_crate` block.

**Bundling adb:** put `adb`/`adb.exe` (+ `AdbWinApi.dll`, `AdbWinUsbApi.dll` on Windows) in
`obs-plugin/data/adb/`. Without it, the plugin uses `adb` from `PATH`; Wi-Fi works either way.

## Android

```bash
cd android
./gradlew assembleRelease      # runs cargo-ndk + uniffi-bindgen automatically (preBuild)
adb install app/build/outputs/apk/release/app-release.apk
```

The Gradle `cargoBuild` task builds `libflowcam_android.so` into `app/build/rustJniLibs`, and
`uniffiBindgen` generates `app.flowcam.core.*` Kotlin bindings into `app/build/generated/uniffi`.

> The Android sources were written against the generated UniFFI API, but this repository has not yet
> been compiled with the Android SDK. Expect a first-build pass for small API mismatches (e.g.
> library version bumps). Bump versions in `gradle/libs.versions.toml` to the latest stable.

## Recommended defaults (bitrate guide)

| Mode | USB | Wi-Fi (5 GHz) |
|---|---|---|
| 720p60 | 8 Mbps | 5–6 Mbps |
| 1080p30 | 10–12 Mbps | 6–8 Mbps |
| 1080p60 | 15–20 Mbps | 10–12 Mbps |
| 4K30 (HEVC) | 30–40 Mbps | not recommended |

The value set in OBS is the *maximum*; the ABR controller moves below it as the link requires.

## First run

1. Install the plugin, start OBS: *Tools → FlowCam Pairing* shows the QR.
2. **USB:** enable USB debugging on the phone, plug in, accept the prompt. The plugin runs `adb reverse`.
3. **Wi-Fi:** in the app, *Pair with QR* (or let mDNS find OBS), same network, 5 GHz preferred.
4. Add source **FlowCam Phone Camera**, press *Start streaming* in the app.
