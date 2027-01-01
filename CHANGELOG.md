# Changelog

All notable changes to **VR Cinema** are documented in this file.

## [2.4.1] — 2027-01-01
### Added
- **Selectable per-eye VR Render Quality (`1.0×` / `1.25×` / `Stream`)** inside the floating `VR Setup` panel:
  - `1.0×` renders each eye FBO at native eye viewport resolution (lightest GPU load).
  - `1.25×` (default) supersamples each eye FBO up to `2048px`.
  - `Stream` supersamples each eye FBO to match the configured stream height (up to `1440p`, preserving exact eye aspect ratio and safely clamped to `GL_MAX_TEXTURE_SIZE` / `2560px`).

## [2.4.0] — 2027-01-01
### Added & Improved
- **Universal host support & in-app Connection Guide popup**:
  - Updated VR Game Mode for **Sunshine, Apollo, Moonshine, and Artemis** hosts and added a **Guide** button in the header with step-by-step pairing, Error 403 permissions, RTSP Error -1 firewall ports, 1440p virtual display setup, and sharpness troubleshooting.
- **Sharper VR rendering on all phones & GPUs**:
  - Upgraded `VrHeadsetRenderer` fragment shaders from `mediump` to **`highp`** float precision and supersampled the offscreen eye FBO (`1.25×`, capped safely at `2048px`) to eliminate UV shimmer and double-bilinear softness on phones like Samsung S21 FE.
  - Added **real decoded resolution** reporting in `MediaCodecDecoderRenderer` (from `INFO_OUTPUT_FORMAT_CHANGED`) so the performance overlay reveals when a host sends a lower resolution than requested.

## [2.3.4] — 2027-01-01
### Fixed
- **Fixed 1080p lock & bitrate reset when streaming PC games**:
  - `VrHeadsetRenderer` + `StreamContainer` now size the decoder `SurfaceTexture` buffer to the configured stream resolution (`prefConfig.width` × `prefConfig.height`) instead of hardcoded `1920×1080`.
  - `GameModeActivity` now syncs resolution/FPS/bitrate/codec *from* Artemis Settings on resume and no longer overwrites your chosen Artemis bitrate with `25 Mbps` (or pins a stale `seekbar_metered_bitrate_kbps`) when launching.
  - Updated the performance overlay bandwidth readout to show **both `MB/s` and `Mbps`** (upstream `M/s` was MegaBYTES/sec, so `2.2 M/s` was actually `~17.6 Mbps`).

## [2.3.3] — 2027-01-01
### Added & Improved
- **Smaller, user-resizable floating `VR Setup` button during PC streaming**:
  - Reduced the default floating button size (~75% scale, `26dp` min height, `9.5sp` text, `0.72` alpha) and trimmed the panel width from `300dp` to `280dp`.
  - Added a live **VR Button Size (`50%–150%`)** slider inside the `VR Setup` panel that dynamically resizes text, padding, height, and corner radius with crisp vector rendering and persists in `vr_cinema_prefs` (`vr_setup_btn_scale`).

## [2.3.2] — 2027-01-01
### Fixed
- **Fixed squashed / clipped button text across all screens and the in-stream VR Setup panel**:
  - Replaced rigid fixed heights (`34dp–44dp`) with `wrap_content` + `minHeight`, zeroed Material 3 vertical insets (`insetTop`/`insetBottom="0dp"`), and set balanced horizontal/vertical padding with centered single-line labels across `activity_main.xml`, `activity_game_mode.xml`, `activity_vr_player.xml`, `activity_vr_game_stream.xml`, and `vr_stream_setup_overlay.xml`.
  - Made **Open Artemis PC Gaming** full-width in Game Mode and paired **Apollo (PC)** + **Artemis APK** in a clean 2-column row underneath so no label gets cramped on standard phone screens.

## [2.3.1] — 2027-01-01
### Fixed
- **Bitrate stuck low (~2.7 Mbps) even when set to 50 Mbps**:
  - `GameModeActivity.kt` now writes the **Target Bitrate** slider directly into Artemis's `seekbar_bitrate_kbps` and `seekbar_metered_bitrate_kbps` preferences (previously it only saved to `vr_game_mode_prefs`).
  - Fixed `PreferenceConfiguration.java` silently slashing bitrate by **4×** (`config.bitrate / 4`) whenever Android marks a Wi-Fi network as metered — it now defaults to the full requested bitrate.

## [2.3.0] — 2026-12-31
### Fixed
- **Fixed screen edge clipping during VR streaming**: updated base virtual screen geometry across all 3 renderers (`baseHeight = 1.85f` at `3.2m` distance) so `100%` size + `100%` zoom fits completely inside both eye viewports with clean margins.
### Added
- **Live `VR Setup` floating panel inside Built-In Artemis streaming** (`vr_stream_setup_overlay.xml` + `StreamContainer.java`): tap the subtle **VR Setup** button anytime during a live PC stream to adjust **Zoom In / Out (`50% – 200%`, with `-` / `+` buttons)**, **Screen Size (`50% – 200%`, with `-` / `+` buttons)**, **Eye Separation (IPD)**, **Lens Distortion**, **Head Tracking ON/OFF**, **Curved IMAX**, **Center Divider**, **Recenter**, and **Reset** in real time.
- **Screen Zoom (`50% – 200%`)** added across Video Mode, Game Mode Hub, Custom VR Stream, and Built-In Artemis (all synced via `vr_cinema_prefs`).

## [2.2.1] — 2026-12-31
### Fixed
- **VR Optics IPD sign & baseline bug** across all 3 renderers (`VrCinemaRenderer.kt`, `VrGameRenderer.kt`, `VrHeadsetRenderer.java`):
  - Fixed `eyeShift` and `warpCenterShift` pulling each eye image in **opposite directions** (previously fighting each other!).
  - Baked in the real-world modern-phone inward baseline (`+0.085` per eye ≈ `63mm` human IPD on 6.5"–6.8" phones) so **`IPD = 0%`** aligns comfortably right out of the box without slamming the slider to `-100%`.
  - Updated default **`Screen Size`** to **`100%`** (`1.00f`) across Video Mode, Game Mode, and Built-In Artemis VR mode.

## [2.2.0] — 2026-12-31
### Fixed & Improved
- **Forced landscape launch in VR Headset mode (`Game.java`)**: Artemis's `Game` activity now locks to `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` when `renderMode == 3` (`MODE_VR_HEADSET`), preventing portrait-to-landscape 90° tilt bugs when inserting the phone into a headset.
- **Double-tap to recenter inside Artemis VR mode (`StreamContainer.java`)**: double-tap anywhere (with haptic feedback + toast) to recenter the VR screen without blocking mouse/controller input.
- **Upgraded head tracking in both `VrHeadsetRenderer.java` and `HeadTracker.kt`**:
  - Tracks `lastDisplayRotation` and automatically resets/settles the horizon when rotating from portrait → landscape or flipping `ROTATION_90` ↔ `ROTATION_270`.
  - Waits 4 settling samples before locking the initial reference pose to avoid noisy startup tilt.
  - Replaced fixed `0.22` lerp with **adaptive `dt`-normalized exponential smoothing** (steady on micro-jitter `< 0.18°`, snappy on real head turns across 50Hz/100Hz/200Hz phones).
  - Prefers API 30+ `context.getDisplay()` (keeping `Activity` context safely instead of `ApplicationContext`) with safe fallback.

## [2.1.0] — 2026-12-31
### Added
- **True Dual-Eye VR Headset Split Mode inside Built-In Artemis (`VrHeadsetRenderer.java` + `StreamContainer.MODE_VR_HEADSET`)**:
  - Splits any 2D Apollo / Sunshine PC game or desktop stream **side-by-side (`Left | Right`)** in real time with **< 1ms overhead** (hardware `MediaCodec` → `SurfaceTexture` → OpenGL ES 2.0, zero AI lag).
  - Features **curved IMAX or flat virtual screen**, **auto eye-focus convergence**, **barrel lens distortion**, **center nose-bridge divider**, **pure `#000000` OLED black surround**, and **verified row-major quaternion head tracking**.
  - Automatically shares calibration settings from `vr_cinema_prefs` so your Video Mode size, IPD, distortion, curve, and gyro calibration carry straight into PC VR gaming.
  - Added **`Auto Split Screen for VR Headset (SBS + Lens)`** switch (ON by default) in **VR Game Mode** and added **`VR Headset (SBS Split + Lens Distortion)`** (`3`) to Artemis's **Render Mode** menu.

## [2.0.1] — 2026-12-31
### Fixed
- **Play Protect sideload compatibility**: removed Artemis's unused `KeyboardAccessibilityService` (`BIND_ACCESSIBILITY_SERVICE`), stripped unused transitive permissions (`READ_PHONE_STATE`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_EPG_DATA`, `WRITE_EPG_DATA`), and changed `PosterContentProvider` to `exported="false"`.

## [2.0.0] — 2026-12-31
### Added
- **Built-in Artemis PC Game Streaming (`:artemis` library module)**: embedded `ClassicOldSong/moonlight-android` (`moonlight-noir` branch with `moonlight-common-c` & `enet` submodules) directly inside VR Cinema. No separate app required — tap **VR Game Mode → Open Artemis PC Gaming** (or any discovered Apollo/Sunshine host) to launch native pairing, PIN, encrypted RTSP, 120Hz, HDR, virtual display, and controller streaming right inside this APK.
- Upgraded build toolchain to **Gradle `8.13`**, **AGP `8.13.0`**, **Kotlin `2.1.20`**, **compileSdk `36`**, and **NDK `27.0.12077973`**.
- Updated `.github/workflows/build-release.yml` to install `android-36`, `build-tools;36.0.0`, and `ndk;27.0.12077973`.
### Legal
- Relicensed repository from **MIT** to **GNU GPL-3.0** (`LICENSE`) to comply with embedded Artemis / Moonlight source code.

## [1.0.10] — 2026-12-31
### Fixed
- **Apollo (Windows) / Sunshine (Linux) connection bug in VR Game Mode**: tapping a discovered host no longer prefills a nonexistent `rtsp://<ip>:8554/game` URL. Both Apollo and Sunshine use the encrypted Moonlight/GameStream protocol (ports `47984/47989/48010`), so the host dialog now prioritizes **Connect with Artemis / Moonlight** (with pairing status & Web UI `:47990` shortcut), separates custom OBS/FFmpeg RTSP/SRT/UDP URLs clearly, and shows a clear diagnostic toast if a custom stream fails to connect.

## [1.0.9] — 2026-12-31
### Added
- **Device-Aware HDR, Wide Color Gamut & High Refresh Rate (`DisplayAudioOptimizer.kt`)**: detects HDR10 / HDR10+ / HLG / Dolby Vision, Wide Color Gamut, and max display refresh rate (90Hz / 120Hz+) on AMOLED/HDR screens and automatically applies `COLOR_MODE_HDR` / `COLOR_MODE_WIDE_COLOR_GAMUT` and `preferredDisplayModeId`.
- **Hi-Res Audio Support**: switched LibVLC audio output to `--aout=audiotrack` + **SoX high-precision resampler** (`--audio-resampler=soxr`), added USB DAC / wired / Bluetooth / Spatializer detection badge in Settings, **Auto HDR & Max Hz** toggle, **Hi-Res Audio (SoX)** toggle, and **Audio Gain / Boost (`50% – 200%`)** slider.
- **Android Audio Focus**: cleanly pauses on phone calls, ducks on transient notifications, and resumes afterward.
### Fixed
- **GPU resource leak**: added `release()` to both `VrCinemaRenderer` and `VrGameRenderer` (queued on the GL thread in `onDestroy()`) to free `SurfaceTexture`, OES texture, FBO, renderbuffer, and shader programs.
- **Resume-at-end bug**: `onPause()` no longer overwrites the saved `0L` restart timestamp after `EndReached`.
- **Unmute / volume-swipe gain bug**: unmuting or swiping volume up now restores the user's `audioBoostPercent` instead of hardcoding `100%`.
- **Decoder reload bug**: `reloadCurrentMediaWithDecoder()` now preserves paused state, reapplies `vlcVout.setWindowSize(...)`, and restores `audioBoostPercent`.
- **GitHub Actions CI fix**: replaced `android-actions/setup-android@v3` (which failed requesting the removed `tools` package) with direct `sdkmanager` setup on the runner's pre-installed Android SDK.
### Legal
- Added **MIT License** (`LICENSE`, Copyright © 2026 SNAN-RAZER) and third-party license notices in `README.md`.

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
