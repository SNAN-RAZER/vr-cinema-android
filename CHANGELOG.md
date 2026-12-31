# Changelog

All notable changes to **VR Cinema** are documented in this file.

## [1.0.8] — 2026-12-31
### Added
- **Isolated VR Game Mode (`com.vrcinema.player.gamemode`)** — separate PC game streaming feature leaving existing video playback (`VrPlayerActivity` / `VrCinemaRenderer`) completely untouched:
  - **Apollo / Sunshine LAN Discovery** (`_nvstream._tcp.` via `NsdManager`) + live HTTP `/serverinfo` probing (port `47989`).
  - **Low-Latency VR Game Stream Viewer** (`VrGameStreamActivity` + `VrGameRenderer`): 40ms LibVLC live cache profile, `rtsp/srt/udp/tcp/http` streams, **2D VR** and **Native SBS 3D** (ReShade SuperDepth3D) modes, curved IMAX toggle, shared `HeadTracker` (double-tap recenter), and left/right swipe Brightness/Volume HUD.
  - **Apollo & Artemis Bridge**: detects installed Artemis (`com.limelight.noir`) / Moonlight clients, copies host IP on one-tap launch, and links to official open-source GitHub releases.
  - **Live Gamepad Detection** (`SOURCE_GAMEPAD` / `SOURCE_JOYSTICK`) in Game Mode hub and HUD.
- Added [docs/GAME_MODE.md](docs/GAME_MODE.md).

## [1.0.7] — 2026-12-31
### Added
- **Left-side / Right-side vertical swipe gestures** with an auto-hiding HUD pill:
  - Swipe **up / down on the left half** to adjust **Screen Brightness (`10% – 100%`)** and persist the setting.
  - Swipe **up / down on the right half** to adjust **Media Volume (`0% – 100%`)** (automatically unmutes when swiping up).
- **GitHub Actions Build & Release workflow** (`.github/workflows/build-release.yml`): builds & verifies `app-release.apk` on every push to `main`, supports optional `KEYSTORE_*` signing secrets, uploads APK artifacts, and auto-publishes **GitHub Releases** on `v*` tag pushes or manual dispatch.

## [1.0.6] — 2026-12-31
### Added
- **Double-tap to recenter** anywhere on the player (controls visible or hidden) with subtle haptic feedback.
- **4K video optimizations**: full `3840×2160` `SurfaceTexture` buffer sizing safely clamped to `GL_MAX_TEXTURE_SIZE`, LibVLC `--file-caching=2000`, `--network-caching=3000`, `--avcodec-hw=any`, and `--avcodec-threads=0`, plus `android:hardwareAccelerated="true"` and `android:largeHeap="true"`.
### Performance
- Pre-allocated `combinedView` matrix inside `VrCinemaRenderer` to eliminate per-frame GC allocations during heavy 4K playback.

## [1.0.5] — 2026-12-31
### Fixed
- **Gyro matrix transpose bug**: `SensorManager.getRotationMatrixFromVector()` returns a row-major matrix; updated `HeadTracker` to use `matrixToQuatRowMajor()`.
- **Landscape axis flip**: corrected `ROTATION_90` (`AXIS_MINUS_Y`, `AXIS_X`) and `ROTATION_270` (`AXIS_Y`, `AXIS_MINUS_X`) coordinate remapping so tilting right/left stays horizon-level and never flips.
- Fixed axis inversion so inverting yaw/pitch never distorts roll.
### Added
- **Screen Brightness** slider (`10% – 100%`, default `95%`) overriding auto-brightness inside dark VR headsets.
- Larger default virtual cinema screen (`baseHeight = 2.40f`, `Screen Size` range `50% – 200%`, default `115%`, `fovY = 68°`, default lens distortion `15%`).

## [1.0.4] — 2026-12-31
### Fixed
- Switched `HeadTracker` tilt math entirely to pure quaternion space (`quatScaleAngle`, `eulerToQuat`, `quatToMatrix`) to eliminate gimbal lock and axis cross-talk.
### Added
- **Automatic eye focus (convergence)** scaling (`1 / sqrt(screenSize)`) and gentle focal-distance scaling (`2.2m – 3.7m`) when resizing the virtual screen.

## [1.0.3] — 2026-12-31
### Fixed
- Replaced broken element-wise linear 4×4 matrix blending with shortest-arc unit-quaternion NLERP smoothing.
- Corrected stereo view multiplication order (`viewMatrix * headMatrix`) and stopped scaling the screen's Z axis during resize.
### Added
- **Gyro Calibration** UI: *Calibrate Gyro (Keep Still)* drift-bias cancellation, **Gyro Sensitivity (`50% – 150%`)**, and **Invert Left/Right** & **Invert Up/Down** toggles.

## [1.0.2] — 2026-12-31
### Added
- **Software Decoder (All Formats)** toggle in Settings that reloads playback seamlessly at the same timestamp using LibVLC's FFmpeg software decoder.
- Expanded `ACTION_VIEW` MIME filters (`application/x-matroska`, `application/vnd.rn-realmedia`, `application/vnd.rn-realmedia-vbr`, `application/x-mpegURL`, `application/vnd.apple.mpegurl`, `application/dash+xml`).

## [1.0.1] — 2026-12-31
### Fixed
- Fixed audio-only / blank-video playback with LibVLC by binding `vout.setVideoSurface(surfaceTexture)` directly and calling `vout.setWindowSize(viewW, viewH)` on attach and viewport changes.
- Added FBO completeness check (`glCheckFramebufferStatus`) with direct-draw fallback and synchronized `frameAvailable` updates.
- Removed aggressive `--avcodec-fast`, `--drop-late-frames`, and `--skip-frames` flags.

## [1.0.0] — 2026-12-31
### Added
- Initial release of **VR Cinema** with OpenGL ES 2.0 dual-eye VR rendering, flat & curved IMAX screen modes, barrel lens distortion, IPD offset, head tracking with recenter, OLED black surround, and recent-video resume list.
- Upgraded playback engine from Media3 ExoPlayer to **LibVLC (`3.6.5`)** for full VLC-class video/audio/container/stream format support, with `*/*` document picker and `http/https/rtsp/rtmp/mms` stream URLs.
- Configured signed release APK builds (`isDebuggable = false`, APK Signature Scheme v2).
