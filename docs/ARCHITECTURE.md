# Architecture & VR Math

## Project Structure

```text
app/src/main/java/com/vrcinema/player/
├── MainActivity.kt          # Library home screen, file picker (*/*), URL dialog, Game Mode card
├── VrPlayerActivity.kt      # Fullscreen VR player, LibVLC lifecycle, Audio Focus, gestures & UI
├── VrCinemaRenderer.kt      # 2-pass OpenGL ES 2.0 stereo cinema, barrel distortion & release()
├── HeadTracker.kt           # Row-major quaternion 6-DOF tracker & drift calibration
├── DisplayAudioOptimizer.kt # HDR/WCG, max refresh rate (90/120Hz+), DAC & Spatializer detection
├── VrPreferences.kt         # SharedPreferences persistence for VR settings & recent videos
└── gamemode/                # Isolated PC game streaming module (see docs/GAME_MODE.md)
    ├── GameModeActivity.kt
    ├── VrGameStreamActivity.kt
    ├── VrGameRenderer.kt
    ├── ApolloHostDiscovery.kt
    ├── GameStreamBridge.kt
    └── GameModePrefs.kt
```

## Playback Pipeline

```mermaid
flowchart LR
    Src["Local File (content://) or Stream URL"] --> VLC["LibVLC 3.6.5 (HW + SW fallback)"]
    VLC --> ST["SurfaceTexture (GL_TEXTURE_EXTERNAL_OES)"]
    ST --> Pass1["Pass 1: Flat / Curved IMAX Screen → Offscreen FBO"]
    HT["HeadTracker (Quaternion View Matrix)"] --> Pass1
    Pass1 --> Pass2["Pass 2: Left/Right Barrel Lens Distortion"]
    Pass2 --> Screen["Landscape Display (OLED Black Surround)"]
```

### LibVLC Binding Details
- **`content://` URIs**: Opened via `contentResolver.openFileDescriptor(uri, "r")` and passed as `Media(vlc, pfd.fileDescriptor)` so Android Storage Access Framework files play reliably across all container types.
- **Direct `SurfaceTexture` output**: Bound via `vout.setVideoSurface(surfaceTexture)` followed by `vout.attachViews(this)` and `vout.setWindowSize(viewW, viewH)` on both initial attach and `onSurfaceChanged`.
- **Aspect Ratio**: `IVLCVout.OnNewVideoLayoutListener` computes SAR-adjusted width (`visibleWidth * sarNum / sarDen`) and updates `VrCinemaRenderer.setVideoSize(...)`.
- **4K Clarity & Stability**: `SurfaceTexture.setDefaultBufferSize` preserves full decoded resolution (e.g. `3840×2160`), clamping only if a video exceeds the GPU's `GL_MAX_TEXTURE_SIZE`. Pre-allocated matrices avoid per-frame GC stalls, and `release()` frees all GL textures, FBOs, and shader programs in `onDestroy()`.
- **Display & Hi-Res Audio (`DisplayAudioOptimizer.kt`)**: Automatically enables `COLOR_MODE_HDR` (HDR10 / HDR10+ / HLG / Dolby Vision) or `COLOR_MODE_WIDE_COLOR_GAMUT` and the highest physical refresh rate (90Hz / 120Hz+) when supported. Uses LibVLC `--aout=audiotrack` + `--audio-resampler=soxr`, detects USB DAC / wired / Bluetooth / Spatializer hardware, supports `50% – 200%` audio gain boost, and manages Android `AudioFocus`.

## Stereo & Auto Eye-Focus Math

For each eye (`eyeSide ∈ {-1, +1}`):
- `autoFocus = clamp(1 / sqrt(screenSize), 0.68, 1.35)`
- `eyeShift = eyeSide * ipdOffset * 0.45 * autoFocus`
- `warpCenterShift = eyeSide * ipdOffset * 0.28 * autoFocus`
- Focal distance scales gently with screen size: `screenZ = -clamp(2.7 + (screenSize - 1.15) * 0.70, 2.2, 3.7)`.
- `combinedView = viewMatrix * headMatrix` keeps IPD eye separation horizontal relative to the viewer's head orientation.
- Screen scale is `(screenSize, screenSize, 1.0)` so resizing expands width/height symmetrically around the focal center without distorting curvature depth.

### Barrel Distortion Shader (Pass 2)
```glsl
vec2 center = vec2(0.5 + uCenterShift, 0.5);
vec2 p = (vTexCoord - center) * 2.0;
float r2 = dot(p, p);
float scale = 1.0 + (uDistortion * 0.55) * r2 + (uDistortion * 0.25) * r2 * r2;
vec2 uv = (p * scale) * 0.5 + 0.5;
```
Out-of-bounds pixels render as pure OLED black `(0, 0, 0, 1)`.

If an older GPU reports an incomplete offscreen framebuffer (`glCheckFramebufferStatus != GL_FRAMEBUFFER_COMPLETE`), Pass 1 draws directly to framebuffer `0` so video remains visible.

## Head Tracking (`HeadTracker.kt`)

1. Reads `Sensor.TYPE_GAME_ROTATION_VECTOR` (falling back to `Sensor.TYPE_ROTATION_VECTOR`).
2. Calls `SensorManager.getRotationMatrixFromVector` and `remapCoordinateSystem` for the active display rotation:
   - `ROTATION_90` (earpiece on left): `(AXIS_MINUS_Y, AXIS_X)`
   - `ROTATION_270` (earpiece on right): `(AXIS_Y, AXIS_MINUS_X)`
   - `ROTATION_180`: `(AXIS_MINUS_X, AXIS_MINUS_Y)`
   - `ROTATION_0`: `(AXIS_X, AXIS_Y)`
3. Converts the **row-major** rotation matrix to a unit quaternion (`matrixToQuatRowMajor`).
4. Computes relative orientation `targetRel = refQ⁻¹ * currentQ` and smooths it with shortest-arc quaternion NLERP (`t = 0.22`).
5. Applies optional drift-bias cancellation (measured over ~1.5s during *Calibrate Gyro*), axis inversion, and axis-angle sensitivity scaling (`quatScaleAngle`).
6. Outputs the conjugate quaternion (`viewQ = headQ⁻¹`) as a pure orthonormal 4×4 OpenGL column-major view matrix.
