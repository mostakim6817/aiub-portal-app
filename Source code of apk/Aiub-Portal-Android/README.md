# Aiub Portal — Android App (v1.0.8)

Unofficial Android companion app for `portal.aiub.edu`, developed by **Alpha.X** (`@me_alpha_x`).

## Features
- **Fast Auto Login & Custom AIUB Captcha OCR** (on-device Tesseract LSTM model fine-tuned for AIUB captchas at ~1.4 MB, paired with 3-pass checkerboard/morphological preprocessing and AES-256 encrypted local credential storage)
- **Offline Home Cache** (encrypted last-synced profile and class schedule, device-local date handling, background re-login with retry, and cache removal on sign-out)
- **Unified Light / Dark / Auto Theme** across both native app screens and WebView portal pages
- **Gesture / Customize Modules**: Mobile navigation drawer, Offered Courses filter & clash detector, Grade analytics, Exam Routine builder, Financials, Curriculum prerequisites, and TSF working-hour styling
- **In-App Notices & PDF Viewer**: Persistent read/unread/cleared tracking, in-app notice reader, and focal-point pinch-to-zoom PDF viewer with text search
- **Files Manager & Foreground Downloads**: Save documents and PNG schedules directly to your device Downloads folder
- **Hardware Haptic Feedback**: Crisp tactile response across native UI and portal controls

## Build Instructions
1. Build web portal assets from `Aiub-Portal-Web-Assets`:
   ```bash
   cd Aiub-Portal-Web-Assets
   npm install
   npx vite build --config vite.android.config.js
   cp dist-android/aiub_plus.css dist-android/aiub_plus.js ../Aiub-Portal-Android/app/src/main/assets/aiub_plus/
   ```
2. Build signed release APK from `Aiub-Portal-Android` (set `sdk.dir` in `local.properties`):
   ```bash
   cd Aiub-Portal-Android
   ./gradlew :app:assembleRelease
   ```
   - Package ID: `com.alphax.aiubportal`
   - Version: `1.0.8` (`versionCode = 9`)
   - Supported ABIs: `arm64-v8a`, `armeabi-v7a`
   - Signing Keystore: `alphax-release.keystore` (`alias = alpha_x`, default password configured in `app/build.gradle.kts`; override with `ALPHAX_STORE_PASSWORD` / `ALPHAX_KEY_PASSWORD` if desired)

## Developer Contact
- **Developer:** Alpha.X
- **Telegram:** [@me_alpha_x](https://t.me/me_alpha_x)
