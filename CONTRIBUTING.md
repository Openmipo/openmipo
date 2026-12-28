# Contributing to Mipo Home (`openmipo`)

Thank you for helping make home safety simpler, warmer, and more private for families!

> **Note**: Mipo Home is an **auxiliary home safety and activity journal tool**, **NOT a medical device**.
>
> **Privacy & Hosted Cloud Boundary**: This repository contains the complete open-source hub app, LAN Web Admin, detection rules, localization files, and public API contracts. The optional hosted Cloud Mode (`api.mipohome.com`) is a separate service. **If you use your own keys (BYOK / Direct mode), Mipo Home has zero interaction with the hosted gateway by default** — all video processing, local logs, and direct alerts stay under your household's own control.

---

## Where to Contribute (Top Priorities)

### 1. Native-Language Translations & Idiomatic Copy *(No coding required!)*
- [`locales/en.json`](locales/en.json) is the canonical reference; [`locales/zh.json`](locales/zh.json) is co-maintained by the project maintainers.
- We warmly welcome **native speakers** to refine existing translations or contribute new languages (copy `en.json` to `<lang>.json`, translate values only, and preserve placeholders like `%1$s`, `%1$d`, `{room}`).
- Prioritize warm, dignified everyday wording (**`Companion`**, **`Family`**, **`Active`**, **`Companion Clock`**) over clinical or patronizing phrasing (`Caregiver`, `Guardian`, `Bedside`, `Sandbox`).
- Validate and regenerate Android/Kotlin strings with:
  ```bash
  python3 scripts/sync_locales.py --check
  ```

### 2. Camera Compatibility Feedback & Discovery Support
- Test Mipo Home with your plug-in Wi-Fi cameras (Tapo, Reolink, Wyze, Eufy, Amcrest, Hikvision, Dahua, etc.) and open an Issue (or PR) sharing:
  - Brand, model, and firmware version
  - Whether 4s LAN auto-discovery (ONVIF / mDNS / port 554) found it automatically
  - Sub-stream RTSP path & auth notes (never post real passwords, tokens, or private photos!)
- Fixes to brand defaults or URI handling live in `android/app/src/main/java/com/openmipo/hub/core/OnvifDiscoveryParser.kt` (pure Kotlin, easy to unit test).

### 3. Android UI & LAN Web Admin Optimization
- **LAN Web Admin (`web-admin/`)**: Pure HTML/CSS/JS with zero build step — ideal for improving mobile layout, accessibility contrast, RTL support, and printable report templates (`report-packs/`).
- **Android UI (`android/.../ui/`)**: Compose screens are decoupled from vision/storage/network internals through thin controllers (`service/HubAppController.kt`, `service/PreviewVisionController.kt`), making layout, typography, large-font, tablet, and `@Preview` PRs safe and easy to review.

### 4. Pose Rules, Safety Tests & Roadmap *(Open an Issue first)*
- **Pose rules & false-positive cases** (`config/rules/mipo_rules.yaml`): Share anonymized bounding-box/keypoint geometry and unit tests that reduce false alarms **without** hurting real-fall recall.
- **Longer-term roadmap**: Local person-clip NVR (`1.5B`), ECharts doctor-visit report packs (`1.5C`), direct ESPHome LAN sensors (`Phase 2`), and iOS/iPadOS hub (`Phase 3`).
- If a proposed change affects the optional cloud API (`contracts/cloud_api_v1.yaml`), please open an Issue first to align on backward compatibility.

---

## Key Project Boundaries

Please review [`AGENTS.md`](AGENTS.md) before opening a PR. In short:
- Keep `com.openmipo.hub.core` **100% pure Kotlin** (zero `android.*` imports).
- Keep Compose UI screens/components free of direct `alert/cloud/storage/server/vision` imports.
- Never commit secrets, API keys, `.env` files, `local.properties`, APKs, or real household images/emails/IPs.
- Preserve safety invariants: never cancel an active fall countdown on `detections.isEmpty()`, keep the `150s` prolonged-down override safety net, keep built-in camera OFF by default, and keep the 17-point skeleton ON in live views.
- We do not accept: hardcoded developer keys, default telemetry, hidden `Stealth` mode, or cross-platform framework rewrites (Flutter/React Native).

---

## Pull Request Checklist

1. **Follow Conventional Commits 1.0.0** (e.g., `feat(web-admin): ...`, `fix(android): ...`, `docs(locales): ...`).
2. **Keep PRs small and focused** — one logical change per PR.
3. **Run checks locally**:
   ```bash
   # Localization validation (if editing locales/)
   python3 scripts/sync_locales.py --check

   # Android offline unit tests & build (if editing android/)
   cd android && ./build-local.sh --offline :app:testDebugUnitTest :app:assembleDebug
   ```
4. **Hardware changes**: If modifying CameraX, Media3 RTSP, ONNX, foreground services, or fall rules, include your test phone model, Android version, and brief results/screenshots (with personal details masked).
5. **Docs**: Keep `.zh-CN.md` companion docs updated when editing Markdown guides.

*(Chinese companion: [`CONTRIBUTING.zh-CN.md`](CONTRIBUTING.zh-CN.md))*
