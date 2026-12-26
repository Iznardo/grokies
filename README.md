<p align="center">
  <img src="assets/icon.svg" width="64" height="64" alt="Grokies">
</p>

<h1 align="center">Grokies for Android</h1>

<p align="center">
  Bring your Grok Bot assistants to your Android home screen with a clean, translucent Glance widget backed by a shared Rust core.
</p>

<p align="center">
  <a href="https://github.com/Iznardo/grokies/releases/latest"><img src="https://img.shields.io/github/v/release/Iznardo/grokies?style=flat-square&color=129963&label=release" alt="Latest release"></a>
  <a href="https://github.com/Iznardo/grokies/releases"><img src="https://img.shields.io/github/downloads/Iznardo/grokies/total?style=flat-square&color=129963&label=downloads" alt="Total downloads"></a>
  <a href="https://github.com/Iznardo/grokies/stargazers"><img src="https://img.shields.io/github/stars/Iznardo/grokies?style=flat-square&color=2b3137" alt="GitHub stars"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B_(API_26)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/Core-Rust_JNI-1f2328?style=flat-square&logo=rust&logoColor=white" alt="Rust JNI Core">
</p>

<p align="center">
  <a href="https://github.com/Iznardo/grokies/releases/latest"><strong>Download APK (v0.1.0)</strong></a>
</p>

<table align="center">
  <tr>
    <td align="center"><img src="assets/screenshots/home.png" width="260" alt="Grokies Android Home Screen Widget"></td>
    <td align="center"><img src="assets/screenshots/light.png" width="260" alt="Grokies Widget Light Theme"></td>
    <td align="center"><img src="assets/screenshots/privacy.png" width="260" alt="Grokies Widget Translucent Glass & Privacy Mode"></td>
  </tr>
  <tr>
    <td align="center"><sub>Home Screen (Translucent Glass)</sub></td>
    <td align="center"><sub>Light Theme</sub></td>
    <td align="center"><sub>Privacy Mode</sub></td>
  </tr>
</table>

---

## Highlights

- **iOS-inspired Android widget (Jetpack Glance):** clean 3-column layout (`4×2`) showing your 3 most recent Grokies (or `2×2` single-Grokie view) with overlapping speech bubbles, adaptive sizing for 1, 2, or 3 active bots, automatic light/dark theming, and configurable glass opacity (`100%`, `82%`, `65%`, `45%`).
- **Zero-server on-device sync:** the Android app requires **no `INTERNET` permission**, no tokens, and no external server. Once Notification Access is enabled, it listens exclusively to `ai.x.grok.bot` notifications on your device to capture each Grokie's name, latest message, official avatar, and direct conversation intent in real time.
- **Privacy by design:** automatic defensive secret redaction, Unicode bidi/control-character sanitization, optional widget Privacy Mode to hide message previews on the home screen, and Android cloud/device-to-device backup exclusion (`data_extraction_rules.xml`).
- **Shared Rust core (`grok_widget_core`):** deterministic ranking, secret redaction, truncation, atomic snapshot cache, and panic-safe C ABI + Android JNI bindings.
- **Optional feed ecosystem (`worker/` & `producer/`):** standalone multi-user Cloudflare Worker + zero-dependency Node CLI producer included in the monorepo for headless/server automations.

## Quick Start (Android)

### Requirements
- Android 8.0+ (API 26+) with **Grok Bot** (`ai.x.grok.bot`) installed
- For building from source: JDK 17, Android SDK (API 35), and optionally Android NDK r28+ + `cargo-ndk` for native Rust JNI binaries

### Build & Install

```bash
# 1. (Optional for debug; required for release builds) Build native Rust JNI libraries
./scripts/build-rust-android.sh

# 2. Build the debug APK
cd android
./gradlew :app:assembleDebug

# 3. Install on a connected device via ADB
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Setup on Device
1. Open **Grokies** and tap **Activar notificaciones** to grant Notification Access for `Grokies`.
2. Long-press your home screen → **Widgets** → add **Grokies**.
3. As your Grokies send notifications from Grok Bot, their latest messages and official avatars appear automatically in the widget. Tapping any Grokie jumps directly to its chat in Grok Bot.

## Repository Structure

```text
grokies/
├── android/               # Kotlin + Jetpack Glance widget (:widget) & config app (:app)
├── core/                  # Shared Rust crate (grok_widget_core): model, ranking, redaction, JNI/C ABI
├── fixtures/              # Synthetic sample feed used by Rust unit tests
├── worker/                # Optional standalone multi-user Cloudflare Worker feed service
├── producer/              # Optional standalone Node.js CLI feed producer
├── scripts/               # Android NDK Rust cross-compilation script (16 KB page-aligned)
├── docs/                  # Architecture and design documentation
└── promo/                 # Launch announcement animation
```

## Running Tests

```bash
# Rust core + JNI check
cd core && cargo test && cargo check --features android-jni

# Cloudflare Worker
cd worker && npm test

# Producer CLI
cd producer && npm test

# Android build & lint
cd android && ./gradlew :app:assembleDebug :app:lintDebug
```

## Documentation

- [Architecture Overview](docs/ARCHITECTURE.md)
- [Security Model & Hardening](SECURITY.md)

## Disclaimer

This is an independent, unofficial open-source project and is not affiliated with or endorsed by xAI.
