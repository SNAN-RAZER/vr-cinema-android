# Building & Signing Guide

## Prerequisites
- **JDK 17** (e.g. Eclipse Temurin 17)
- **Android SDK** with:
  - `platforms;android-35`
  - `build-tools;35.0.0`
  - `platform-tools`
- **Gradle Wrapper** (included: `./gradlew`, targets Gradle `8.11.1`)

## 1. Configure Local SDK Path
Create `local.properties` in the project root (ignored by git):

```properties
sdk.dir=/path/to/Android/Sdk
```

## 2. Generate a Release Keystore (Optional, for Signed Builds)
Never commit your `.jks` keystore or `keystore.properties` to GitHub.

```bash
keytool -genkeypair -v \
  -keystore vr-cinema-release.jks \
  -alias vrcinema \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000
```

Then create `keystore.properties` in the project root (ignored by git):

```properties
storeFile=../vr-cinema-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=vrcinema
keyPassword=YOUR_KEY_PASSWORD
```

## 3. Build APKs

### Debug APK
```bash
./gradlew assembleDebug
```
Output: `app/build/outputs/apk/debug/app-debug.apk`

### Signed Release APK
```bash
./gradlew assembleRelease
```
Output: `app/build/outputs/apk/release/app-release.apk`

> **Note:** `isMinifyEnabled` is intentionally `false` so LibVLC's JNI bindings are preserved without extra reflection rules.

### Verify APK Signature
```bash
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose \
  app/build/outputs/apk/release/app-release.apk
```

## 4. Install on an Android Phone

- **Sideload**: Copy `app-release.apk` to your device and tap to install (enable *Install unknown apps* if prompted).
- **Via ADB**:
  ```bash
  adb install -r app/build/outputs/apk/release/app-release.apk
  ```

## Publishing Release APKs on GitHub
Because the universal APK bundles LibVLC native libraries for all CPU architectures (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`), it is ~195 MB and should be attached to a **GitHub Release** (or split per ABI), not committed directly to git history.

### GitHub Actions CI/CD (`.github/workflows/build-release.yml`)
- Runs automatically on pushes to `main`, pushes of `v*` tags, and manual `workflow_dispatch`.
- Uses the runner's pre-installed Android SDK directly via `sdkmanager` (accepts licenses and installs `platform-tools`, `platforms;android-35`, and `build-tools;35.0.0`) — avoiding the deprecated `android-actions/setup-android@v3` legacy `tools` package error.
- Optional repository secrets under **Settings → Secrets and variables → Actions** for custom release signing:
  - `KEYSTORE_BASE64` (`base64 -w0 vr-cinema-release.jks`)
  - `KEYSTORE_PASSWORD`
  - `KEY_ALIAS`
  - `KEY_PASSWORD`
- Without those secrets, CI signs the release APK with the fallback debug key so every uploaded artifact and GitHub Release APK stays installable immediately.
