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

# Run offline JVM unit tests & build Debug APK (defaults to staging gateway)
./build-local.sh --offline :app:testDebugUnitTest :app:assembleDebug

# Build side-by-side Staging APK (com.openmipo.hub.debug.staging -> staging-api.mipohome.com)
./build-local.sh --offline :app:assembleStaging

# Optional: override debug/staging gateway URL for local mock testing (release stays pinned to prod!)
./build-local.sh --offline -PmipoCloudBaseUrl=http://<lan-host>:8000 :app:assembleDebug
```

### Staging & Local Mock Gateway Notes
- **Build-type separation**: `release` (`com.openmipo.hub`) is permanently pinned to `https://api.mipohome.com` and ignores `-PmipoCloudBaseUrl`. `debug` (`com.openmipo.hub.debug`) and `staging` (`com.openmipo.hub.debug.staging`) default to `https://staging-api.mipohome.com` so test installs coexist with production without sharing preferences or tokens.
- **AVD / Staging E2E**: Install `dist/openmipo-hub-staging.apk` (or distribute it via Firebase App Distribution) and verify the active gateway URL under Web Admin `:8080` → Family Alerts (`Gateway: ...`).
- **WSL2 local mock note**: If running `openmipo-saas` locally inside WSL2 with `MIPO_HOST=0.0.0.0`, use the host LAN IP (or `netsh interface portproxy` / mirrored networking) when passing `-PmipoCloudBaseUrl=http://<lan-host>:8000` so a physical phone on Wi-Fi can reach it.
- **Direct Boot (`LOCKED_BOOT_COMPLETED`)**: Dedicated 24/7 hub phones should disable the lockscreen passcode and auto-update reboots for full unattended recovery. When a PIN lockscreen is kept, `LockedBootReceiver` sends a single `BOOT_RECOVERY_PENDING` heartbeat from minimal DE storage (`cloudBaseUrl`, `cloudDeviceToken`, `language`, `timezone` only — zero RTSP/AI/SQLite secrets).

## References
- Engineering Rules: [`../AGENTS.md`](../AGENTS.md) · [`AGENTS.md`](AGENTS.md)
- Architecture & Design Tokens: [`../DESIGN_BRIEF.md`](../DESIGN_BRIEF.md)
- Active Tasks: [`../TODO.md`](../TODO.md)
- API & Schema Contracts: [`../contracts/README.md`](../contracts/README.md)
