# AGENTS.md — Mipo Home (`openmipo`)

> Contributor & AI agent engineering guide for **`openmipo`**.
> - Architecture & design tokens: [`DESIGN_BRIEF.md`](DESIGN_BRIEF.md) ([中文](DESIGN_BRIEF.zh-CN.md))
> - Android rules: [`android/AGENTS.md`](android/AGENTS.md)
> - Chinese companion: [`AGENTS.zh-CN.md`](AGENTS.zh-CN.md)

## 1. Repository Layout

```text
openmipo/
├── config/            # Shared rules (mipo_rules.yaml) & Cloud AI prompt (verify_system.txt)
├── locales/           # Cross-platform i18n JSON (en.json is canonical; zh.json maintained alongside)
├── scripts/           # sync_locales.py (validates & generates Android XML + Kotlin alert templates)
├── contracts/         # Single-source-of-truth OpenAPI & JSON schemas
│   ├── local_admin_api_v1.yaml
│   ├── cloud_api_v1.yaml
│   └── open_activity_schema_v1.json
├── web-admin/         # Responsive HTML/CSS/JS LAN Admin UI (:8080, 5 sections)
├── report-packs/      # Community ECharts printable reports
├── android/           # Native Kotlin + Jetpack Compose Hub (minSdk 26, targetSdk 35)
└── ios/               # Planned Phase 3 iOS/iPadOS Hub
```

## 2. Architecture Invariants

1. **Brand & Culture-First Copy**:
   - Refer to the on-device hub and local pose engine as **`Mipo`** (EN) / **`毛毛`** (ZH), contrasted with **`Cloud AI` / `云端 AI`**.
   - Use warm, dignified phrasing (**`Companion`**, **`Family`**, **`Active`**, **`Companion Clock`** / **`大时钟`**). Avoid clinical/patronizing terms (`Care`, `Caregiver`, `Guardian`, `Bedside`, `Sandbox`) and engineering jargon in user-facing UI.
   - Always keep the non-medical auxiliary safety disclaimer visible.
2. **Companion Clock Hub (`GuardScreen`)**:
   - One plugged-in spare phone runs as an always-on OLED digital clock (optional Default Home Launcher `ROLE_HOME`). Long-press top-left **2s** to unlock management.
3. **Camera Privacy & Exclusivity**:
   - Built-in phone camera defaults to **OFF**. Enabling any LAN RTSP camera disables the built-in camera (`enforceCameraSourcePolicy()`). Multiple RTSP cameras share one `YOLO26n-pose` ONNX session.
4. **Always-On 17-Point Skeleton & Read-Only Preview**:
   - Every live camera view renders the 17-point skeleton ON by default. Angle-check preview is strictly read-only (no real-alarm triggers). Local 25s pretend-fall test lives in Tab 1 (`Today`).
   - LAN discovery deduplicates via `LanDeviceDeduplicator` (`hardwareUuid` + host IP).
5. **Cross-Platform Config & Safety-First Vision**:
   - Store shared rules and prompts exclusively in `config/` with mandatory fallback to factory defaults on parse error. The Cloud AI prompt stays server-managed and must never be exposed as an editable UI field; only the pose-rules YAML is user-editable (Advanced).
   - Never auto-cancel an active fall countdown on `detections.isEmpty()`. Keep the `150s` prolonged-down override (skipping only high-confidence AI dismissals of weak box-only `HORIZONTAL_POSTURE` cues).
6. **Hardware-First Media & Pure-Kotlin Core**:
   - Decode RTSP hardware-first via `GlSurfaceTextureFrameGrabber` (`SurfaceTexture` + GLES2) — never attach `ImageReader(YUV_420_888)` directly to `MediaCodec`.
   - Keep `com.openmipo.hub.core` **100% pure Kotlin** (zero `android.*` imports).

## 3. Anti-Goals

- ❌ No self-hosted Docker / Raspberry Pi / Home Assistant requirement.
- ❌ No `Stealth` / `HEADLESS` hidden mode.
- ❌ No embedded developer API keys in the APK, no default telemetry (strictly opt-in numeric aggregates only).
- ❌ No `foregroundServiceType="mediaPlayback"` abuse or silent `BOOT_COMPLETED` CameraX starts on Android 15+.
- ❌ No Flutter/React Native rewrite or dynamic `.dex`/Python runtimes.

## 4. Contracts, Security & Verification

- Update `contracts/*.yaml` or `contracts/open_activity_schema_v1.json` whenever changing API or export schemas.
- Mask RTSP/HTTP credentials via `UrlMasker`; never log API keys, tokens, PINs, or QR tokens; keep Web Admin secrets write-only.
- Preserve Web Admin `Host` whitelist, CSRF header/Origin check, `/api/login` rate limiting, and `HttpOnly; SameSite=Strict` cookies.
- After editing `locales/*.json`, run `python3 scripts/sync_locales.py`.
- Before opening a PR / cutting a build in `android/`, run:
  ```bash
  cd android && ./build-local.sh --offline :app:testDebugUnitTest :app:assembleDebug
  ```
- Keep `.zh-CN.md` companion docs in sync when updating Markdown guides.

## 5. Pull-Request Discipline (all agents)

1. Issue work happens on a `feat/*` or `fix/*` branch and produces exactly **one** pull request per issue — `Closes #<issue>` in the body, label `need-review`.
2. **Never merge your own PR.** The author agent's job ends at opening the PR with passing CI; a human or a separate reviewer session reviews and merges it.
3. Never merge (or request a merge) while CI checks are still pending — wait for checks to pass first (Android PRs: `sync_locales --check` + quality gate + `:app:testDebugUnitTest`).
