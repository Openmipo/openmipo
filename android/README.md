# Mipo Home Android Hub (`openmipo/android/`)

> **Disclaimer**: Mipo Home is an **auxiliary home safety and activity journal tool**, **NOT a medical device** (not FDA / Health Canada cleared). It must never replace professional medical care, human supervision, or emergency services (911).

Native **Kotlin + Jetpack Compose** Android application (`com.openmipo.hub`, Android 8.0+ / API 26+, `targetSdk 35`, `arm64-v8a`) that turns a spare Android phone or tablet into a local-first aging-in-place companion hub.

---

## Module Architecture

- **Pure-Kotlin Core (`core/` — zero `android.*` imports)**:
  - `FrameDiffGate`, `YoloOnnxParser` (`YOLO26n-pose` end-to-end 17-pt pose + legacy fallbacks), `MultiCueFallDetector` (edge partial-body & seated-chair false-positive guards), `ExclusionZoneFilter`, `DwellTracker`, `StandUpRecoveryTracker`, `ProlongedDownTracker` (`150s` override), `BurstFrameBuffer`, `PipelineHealthGate`, `EmailValidator`, `QrCodeEncoder`, `LanDeviceDeduplicator`, and `UrlMasker`.
- **Video & Local Vision (`vision/`)**:
  - `CameraXFrameSource` (optional built-in camera trial, OFF by default) and `Media3RtspSource` (hardware-first RTSP decode via `GlSurfaceTextureFrameGrabber` / `SurfaceTexture` + EGL/GLES2, audio disabled, TCP→UDP fallback).
  - `OnnxPersonDetector` & `OnnxModelManager`: `onnxruntime-android` running `yolo26n-pose.onnx` with explicit `addXnnpack(...)` acceleration.
  - `CanvasCollageRenderer`: Stitches 3 chronological burst frames (`Before`, `Onset`, `Still Down`) into a single timestamped JPEG.
- **Two-Mode Alert Routing (`alert/` & `cloud/`)**:
  - **Cloud Mode (`Cloud Free` / `Cloud Plus`, default)**: Connects to `https://api.mipohome.com` implementing [`../contracts/cloud_api_v1.yaml`](../contracts/cloud_api_v1.yaml) (dynamic user language sync, zero-retention Cloud AI review, SES inline-photo alerts, bot-safe `/ack`, 30-min outage watchdog).
  - **Direct Mode (your own services)**: Zero bytes sent to Mipo Cloud — BYOK OpenAI-compatible `OpenAiVisionVerifier`, `PushoverEscalator`, `Healthchecks.io` heartbeat, and `DirectTwilioClient`.
- **Embedded LAN Web Admin (`server/`)**:
  - Serves [`../web-admin/`](../web-admin/) on port `:8080` implementing [`../contracts/local_admin_api_v1.yaml`](../contracts/local_admin_api_v1.yaml) with 6-digit PIN lockout, QR auto-login, `Host` whitelist, CSRF checks, and write-only secrets.
- **Thin Controllers & Background Service (`service/`)**:
  - `HubAppController` and `PreviewVisionController` keep Compose UI screens decoupled from storage/vision/network internals.
  - `EdgeWatcherService` & `BootCompletedReceiver`: Android 14/15 (`targetSdk 35`) FGS compliance, `goAsync()` + `ROLE_HOME` cold-boot hardening, and `BatteryThermalGuard` (`42°C` throttle / `46°C` pause).
- **Encrypted Config & Journal (`storage/`)**:
  - Process-wide singleton `SecureConfigStore` (`EncryptedSharedPreferences`) and SQLite journal exporting [`../contracts/open_activity_schema_v1.json`](../contracts/open_activity_schema_v1.json).

---

## Building & Testing

### Option A: Android Studio
1. Open `openmipo/android/` in Android Studio (JDK 17, Android SDK 35).
2. Run unit tests or deploy to an `arm64-v8a` device / emulator.

### Option B: Command Line
```bash
cd android

# Run offline JVM unit tests & build Debug APK
./build-local.sh --offline :app:testDebugUnitTest :app:assembleDebug
```

## References
- Engineering Rules: [`../AGENTS.md`](../AGENTS.md) · [`AGENTS.md`](AGENTS.md)
- Architecture & Design Tokens: [`../DESIGN_BRIEF.md`](../DESIGN_BRIEF.md)
- Active Tasks: [`../TODO.md`](../TODO.md)
- API & Schema Contracts: [`../contracts/README.md`](../contracts/README.md)
