# VR Cinema (Android)

An Android app for watching **any normal 2D video** inside a mobile-insert VR headset (Google Cardboard / universal phone VR box), powered by **LibVLC** (the same playback engine as VLC Media Player) and a custom **OpenGL ES 2.0** dual-eye cinema renderer.

![Version](https://img.shields.io/badge/version-2.4.0-38bdf8)
![License](https://img.shields.io/badge/license-GPL--3.0-a855f7)
![Min SDK](https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-34d399)
![Engine](https://img.shields.io/badge/engine-LibVLC%203.6.5-f97316)

## Features

- **Play Any Format (LibVLC Engine)**
  - Supports virtually every video, audio, container, and stream format VLC plays: `MKV`, `AVI`, `MP4`, `MOV`, `WMV`, `FLV`, `WebM`, `TS`, `VOB`, `MPG`, `RMVB`, `3GP`, `OGV`, `AC3`, `EAC3`, `DTS`, `FLAC`, `AAC`, `Opus`, `MP3`, `Vorbis`, and more.
  - Smooth **4K (`3840×2160`)** playback with hardware acceleration (`--avcodec-hw=any`), zero per-frame matrix allocations, `GL_MAX_TEXTURE_SIZE` safety clamping, and multi-threaded FFmpeg software fallback (`--avcodec-threads=0`).
  - **Auto HDR / Wide Color Gamut & High Refresh Rate** (`DisplayAudioOptimizer.kt`): automatically enables `COLOR_MODE_HDR` (HDR10 / HDR10+ / HLG / Dolby Vision), Wide Color Gamut, and your display's highest refresh rate (90Hz / 120Hz+) on AMOLED/HDR screens.
  - **Hi-Res Audio Engine**: uses LibVLC's `audiotrack` output + **SoX high-precision resampler** (`--audio-resampler=soxr`), detects USB DAC / wired / Bluetooth / Spatial audio hardware, includes **Audio Gain / Boost (`50% – 200%`)**, and handles Android **Audio Focus** (pauses on calls, ducks on notifications).
  - **Software Decoder (All Formats)** toggle inside Settings to bypass buggy device hardware decoders (e.g. 10-bit HEVC, Hi10p H.264, Xvid/AVI, WMV, RMVB, VC-1) while resuming at the exact same timestamp.
  - Opens local files (`*/*` picker so mislabeled containers are never hidden), streams (`http://`, `https://`, `rtsp://`, `rtmp://`, `mms://`), and external intents (**Open with** / **Share**).
- **Dual-Eye VR Cinema Rendering (OpenGL ES 2.0)**
  - Side-by-side stereo split with optional center nose-bridge divider and instant **VR Split / 2D Preview** toggle.
  - **Flat** and **Curved IMAX** virtual cinema screen geometry with automatic aspect-ratio and SAR correction.
  - Adjustable **Screen Size (`50% – 200%`, default `115%`)** with **automatic eye-focus convergence** (`1 / sqrt(screenSize)`) and focal-distance scaling (`2.2m – 3.7m`) so larger screens stay comfortable on your eyes.
  - Adjustable **Eye Separation (IPD)** and **Barrel Lens Distortion (`0% – 60%`)** via a 2-pass offscreen FBO warp shader (with automatic direct-draw fallback if an FBO is incomplete).
  - Pure `#000000` OLED black surround to eliminate light bleed inside the headset.
- **Smooth, Gimbal-Free Head Tracking & Calibration**
  - Uses `TYPE_GAME_ROTATION_VECTOR` (with `TYPE_ROTATION_VECTOR` fallback), correctly remapped for `ROTATION_90` / `ROTATION_270` landscape headset orientations and parsed from Android's **row-major** matrix format.
  - Pure unit-quaternion NLERP smoothing, axis-angle sensitivity scaling (`50% – 150%`), optional axis inversion, and **Calibrate Gyro (Keep Still)** drift-bias cancellation.
  - **Double-tap anywhere** (with haptic feedback) or tap **Recenter** to align the screen straight ahead in any posture (sitting, standing, or lying down).
  - Toggle **Gyro ON/OFF** anytime to lock the screen fixed in front of your eyes.
- **Headset-Ready Controls & Brightness**
  - Dedicated **Screen Brightness (`10% – 100%`, default `95%`)** slider overriding auto-brightness so videos never dim inside a dark VR box.
  - Immersive sticky landscape mode with `FLAG_KEEP_SCREEN_ON`, single-tap auto-hiding controls, ±10s seek, scrub bar, mute, and persistent **Recent Videos** with resume timestamps.

## Controls Quick Reference

| Action | Gesture / Button |
| --- | --- |
| Show / hide controls | Single-tap anywhere |
| Recenter screen | **Double-tap** anywhere or tap Recenter icon |
| Adjust **Brightness** (`10%–100%`) | Swipe **up / down on LEFT side** |
| Adjust **Volume** (`0%–100%`) | Swipe **up / down on RIGHT side** |
| Toggle VR Split / 2D Preview | Top bar toggle button |
| Switch Gyro ON / OFF | `Gyro ON/OFF` badge or Settings switch |
| Adjust brightness, size, IPD, distortion, decoder, calibration | Gear (Settings) icon |

## Documentation

- [Architecture & VR Math](docs/ARCHITECTURE.md) — Rendering pipeline, LibVLC binding, auto eye focus, and 6-DOF quaternion head tracking.
- [VR Game Mode Guide](docs/GAME_MODE.md) — Apollo / Sunshine LAN discovery, Artemis bridge, native SBS 3D gaming, and low-latency streaming.
- [Building & Signing Guide](docs/BUILDING_AND_SIGNING.md) — Prerequisites, Gradle builds, creating a release keystore, and installing via ADB.
- [Changelog](CHANGELOG.md) — Complete release history from `v1.0.0` to `v2.4.0`.

## Automated Builds & Releases (GitHub Actions)

Every push to `main` builds `app-release.apk` via [.github/workflows/build-release.yml](.github/workflows/build-release.yml) and uploads it as a downloadable workflow artifact. Pushing a version tag (e.g. `git tag v1.0.7 && git push origin v1.0.7`) automatically publishes a **GitHub Release** with `app-release.apk` attached.

To sign CI releases with your own keystore, add these optional repository secrets under **Settings → Secrets and variables → Actions**:
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. (Without them, CI falls back to debug signing so release APKs remain installable.)

## Quick Start

Download the latest pre-built APK from **[GitHub Releases (v1.0.9)](https://github.com/SNAN-RAZER/vr-cinema-android/releases/tag/v1.0.9)**, or build from source:

```bash
git clone https://github.com/SNAN-RAZER/vr-cinema-android.git
cd vr-cinema-android
./gradlew assembleRelease
```

Install onto a connected Android device with USB debugging enabled:

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

See [docs/BUILDING_AND_SIGNING.md](docs/BUILDING_AND_SIGNING.md) for setting up `local.properties` and your own `keystore.properties` (signing keys and generated APKs are excluded via `.gitignore`).

## License

This project is licensed under the **[GNU General Public License v3.0 (GPL-3.0)](LICENSE)** because it embeds **Artemis** (`ClassicOldSong/moonlight-android`, branch `moonlight-noir`).

### Third-Party Components
- [Artemis / Moonlight Android](https://github.com/ClassicOldSong/moonlight-android) & `moonlight-common-c` (`:artemis` module) — GPL-3.0
- [LibVLC for Android](https://code.videolan.org/videolan/vlc-android) (`org.videolan.android:libvlc-all`) — LGPLv2.1+
- AndroidX / Material Components — Apache-2.0
- External PC host companion (not bundled): [Apollo](https://github.com/ClassicOldSong/Apollo) / [Sunshine](https://github.com/LizardByte/Sunshine) — GPL-3.0
