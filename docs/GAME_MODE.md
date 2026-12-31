# VR Game Mode (Apollo & Artemis PC Streaming)

`VR Game Mode` is an isolated feature inside **VR Cinema** (`com.vrcinema.player.gamemode`) designed for playing PC games inside a mobile-insert VR headset without affecting video playback (`VrPlayerActivity` / `VrCinemaRenderer` remain untouched).

## What It Includes

- **Apollo / Sunshine LAN Host Discovery (`ApolloHostDiscovery.kt`)**:
  - Uses Android `NsdManager` (`_nvstream._tcp.`) to automatically discover Apollo / Sunshine PC hosts on your Wi-Fi/LAN.
  - Probes each host's GameStream HTTP `/serverinfo` endpoint (port `47989`) to display hostname, server version, online status, and pairing state.
- **Built-in Low-Latency VR Stream Viewer (`VrGameStreamActivity.kt` + `VrGameRenderer.kt`)**:
  - Streams any low-latency PC feed (`rtsp://`, `srt://`, `udp://`, `tcp://`, `http://`, `https://`, `rtmp://`) inside your VR headset.
  - Uses ultra-low-latency LibVLC settings (`--network-caching=40`, `--live-caching=40`, `--clock-jitter=0`, `--clock-synchro=0`, `--avcodec-hw=any`).
  - Supports **2D Game-in-VR** (flat or curved IMAX) AND **Native Side-by-Side (SBS) 3D** (left half → left eye, right half → right eye for ReShade SuperDepth3D / VR mods).
  - Reuses the verified `HeadTracker` (double-tap to recenter), auto eye focus, barrel lens distortion, IPD offset, and left/right vertical swipe gestures (Brightness / Volume).
- **Apollo + Artemis Open-Source Bridge (`GameStreamBridge.kt`)**:
  - Detects installed **Artemis** (`com.limelight.noir`, `com.limelight.root.noir`, `com.limelight.noirdebug`) or **Moonlight** (`com.limelight`, `com.limelight.root`).
  - One-tap launch copies your selected PC host IP to the clipboard for instant pairing/connection inside Artemis.
  - Direct links to official open-source releases:
    - [Apollo (PC Host)](https://github.com/ClassicOldSong/Apollo/releases)
    - [Artemis (Android Client)](https://github.com/ClassicOldSong/moonlight-android/releases)
- **Live Gamepad Detection**:
  - Automatically detects connected Bluetooth / USB gamepads (`SOURCE_GAMEPAD` / `SOURCE_JOYSTICK`) and displays the active controller in both the Game Mode hub and in-game HUD.

## Built-In Artemis Engine (`:artemis` Module — v2.0.0)
As of **v2.0.0**, the full **Artemis** Android client (`ClassicOldSong/moonlight-android`, branch `moonlight-noir`, GPL-3.0, including `moonlight-common-c` & `enet`) is **compiled directly into VR Cinema** as the `:artemis` Gradle library module.

- **No separate app download required!**
- Tap **VR Game Mode → Open Artemis PC Gaming** (or tap any discovered Apollo / Sunshine host) to launch native `com.limelight.PcView` right inside VR Cinema.
- Full native support for:
  - Apollo (Windows) & Sunshine (Linux) pairing with 4-digit PIN
  - Encrypted Moonlight/GameStream protocol (ports `47984`, `47989`, `48010`)
  - 120Hz, HDR, virtual display resolution matching, and low-latency hardware decoding
  - Xbox / PlayStation / Bluetooth / USB gamepads, keyboard, and mouse

## Note on Licensing
Because `:artemis` embeds GPL-3.0 source code, this repository is now licensed under **GNU GPL-3.0** (`LICENSE`).
