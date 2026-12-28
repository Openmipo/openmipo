# DESIGN_BRIEF.md — Mipo Home (`openmipo`) Unified Product, UX & Architecture Blueprint

> **Single Source of Truth for AI & Human Contributors** — consolidates product vision, PM v2.0 dual-surface UX architecture, visual design tokens (formerly `DESIGN_TOKENS.md`), core edge engineering specs, and the phased roadmap for **`Mipo Home`** (`openmipo` · `https://openmipo.com`).
> - Chinese companion edition (kept in sync): [`DESIGN_BRIEF.zh-CN.md`](DESIGN_BRIEF.zh-CN.md)
> - Cloud Gateway backend: private hosted service (contract: [`contracts/cloud_api_v1.yaml`](contracts/cloud_api_v1.yaml))
> - Android engineering & quality-gate rules: [`AGENTS.md`](AGENTS.md) · [`android/AGENTS.md`](android/AGENTS.md)

---

## 1. Brand Identity, Mental Model & Settled Product Principles

- **Unified Brand Mental Model (`Mipo` / `毛毛`)**:
  - Product & app name: **`Mipo Home`** (default home name: `My Home`, no `-01` suffix).
  - Always refer to the on-device hub and its local vision/pose engine as **`Mipo`** in English and **`毛毛`** in Chinese (never `"local model"`, `"本地模型"`, `"米宝"`, or `"米波"`), contrasted cleanly against **`Cloud AI` / `云端 AI`**.
  - Never expose engineering jargon (`Fail-Open`, `BYOK` in consumer alerts, `ONNX`, `XNNPACK`, `No AWS`, `Zero AWS`, `OpenFallGuard`) in user-facing copy or family notifications.
  - Non-medical auxiliary disclaimer on all alerts, legal flows, and footers: Mipo Home is a home safety assistant, not a medical device.
- **1 Household = 1 Permanent Always-On Companion Hub**:
  - The spare Android phone/tablet stays plugged into AC power 24/7 as a permanent bedside/living-room OLED digital clock (`GuardScreen`) configured as the **Default Home Launcher** (`RoleManager.ROLE_HOME`) so it auto-starts into the clock after any power outage or reboot.
  - **No Stealth / Headless mode**: retired permanently. Never frame product messaging around "saving electricity / battery life" — thermal safeguards exist strictly for hardware longevity and safety.
- **Camera Source Exclusivity (External RTSP First, Built-In Camera = Zero-Cost Trial)**:
  - The built-in phone camera defaults to **OFF** (`useBuiltInCamera = false`). It serves only as a zero-hardware Day-1 trial / short-term (1–2 month) card when no external camera is enabled.
  - Whenever **any** LAN RTSP camera is enabled, it automatically takes over long-term visual guarding and puts the built-in phone camera to rest (disabled in UI and preview). Multiple external RTSP cameras share a single `YOLO26n-pose` ONNX session via a latest-frame-per-source mailbox.
- **Zero Voice Interaction With the Elder in V1**:
  - No spoken check-in dialogue or microphone commands in V1 (avoids dialect/slurred-speech errors, cross-room inaudibility, and false liability). Voice in Phase 1.5A refers strictly to **automated wake-up phone calls to family caregivers** when an urgent alert goes unconfirmed.
- **Safety-First Two-Stage Vision + Prolonged-Down Safety Override**:
  - Stage 1 (On-Device Mipo): Single-stage NMS-free **`YOLO26n-pose`** (17-keypoint skeleton) + `ExclusionZoneFilter` (sofa/bed rest zones) + `MultiCueFallDetector` + transparent **`10s` recovery wait** (standing back up within `10s` cancels silently).
  - Stage 2 (Cloud AI 3-Frame Review): Sends a **vertical top-to-bottom 3-panel collage** (`[Top: Before, Middle: Onset, Bottom: Still Down @ 10s]`, ~`652×1184` mobile-friendly aspect ratio) using the cross-platform English safety rubric [`config/prompts/verify_system.txt`](config/prompts/verify_system.txt) (`"reason"` before `"is_fall"`, `max_tokens: 3072` with 1-shot `4096` retry, zero arbitrary word-count caps). **Plan A Dynamic Response Language**: the rubric stays pure English for maximum JSON accuracy, while runtime dynamically instructs Cloud AI to write `"reason"` in the household's selected/system language across all 9 locales.
  - **Prolonged-Down Safety Override (`150s` default)**: Even if Cloud AI dismisses an event (`is_fall = false`), if the person remains continuously down outside rest zones past `150s` without confirmed upright recovery (`StandUpRecoveryTracker` never cancels on occlusion), Mipo overrides and alerts family with transparent plain-language context.
  - **Cross-Platform Shared Config & Safe Fallback**: All rules ([`config/rules/mipo_rules.yaml`](config/rules/mipo_rules.yaml)) and Cloud AI prompts ([`config/prompts/verify_system.txt`](config/prompts/verify_system.txt)) live exclusively in `openmipo/config/` (bundled at build time for Android, future iOS, and Cloud). User edits are validated on save, and any corrupted YAML/JSON/prompt at runtime automatically falls back to factory defaults without crashing.

---

## 2. Dual-Surface Information Architecture (PM v2.0 — Shipped)

> **Core UX Rule**: The Hub phone spends **99%** of its life as a quiet companion clock; family members touch it only **1%** of the time (initial setup or adding a camera/sensor). Keep the phone ruthlessly clean and route complex configuration to the family member's **primary phone (via QR scan)** or **desktop browser** (`:8080`).

```mermaid
flowchart TD
    Clock["Companion Clock (GuardScreen · 99% Always-On · OLED + optional SOS)"] -->|"Long-press top-left 2s"| Hub["Android Hub App (4 Tabs)"]

    Hub --> T1["Tab 1: Today (今日)"]
    Hub --> T2["Tab 2: Devices (设备)"]
    Hub --> T3["Tab 3: Alerts (提醒)"]
    Hub --> T4["Tab 4: Settings (设置)"]

    T1 --> T1A["Calm hero + Open Companion Clock"]
    T1 --> T1B["Today at a Glance (daily summary + streak)"]
    T1 --> T1C["25-second local practice-fall sandbox (never alerts or logs)"]

    T2 --> T2A["Connected room cameras + 17-point read-only angle check"]
    T2 --> T2B["Built-in phone camera free trial (auto-rests when RTSP is active)"]
    T2 --> T2C["Unified + Add Device (4s LAN scan · dedupe · brand/buying guides)"]

    T3 --> T3A["Alert mode: Cloud or Direct"]
    T3 --> T3B["Cloud Free / Cloud Plus email activation, quota, upgrade"]
    T3 --> T3C["Direct: own AI / Pushover / Healthchecks summary (configure in Web Admin)"]

    T4 -->|"Scan QR (#qr=token) on primary phone or open on PC"| Web["LAN Web Admin (:8080 · 5 Responsive Sections)"]
    T4 --> T4B["Home name · language · SOS visibility · default Home clock · permissions"]

    Web --> W1["1. Overview (status summary + event timeline)"]
    Web --> W2["2. Live View & Rest Zones (always-on 17-point skeleton · 4-point perspective rest zones)"]
    Web --> W3["3. Family Alerts (Cloud Free / Cloud Plus OR Direct channels — mode-aware)"]
    Web --> W4["4. Settings (home, language, clock, summary schedule, access PIN)"]
    Web --> W5["5. Advanced (YAML pose rules + hub health/maintenance)"]
```

### Strict Functional Separation Rules (Zero Overlap / Zero Accidental Alarms)
1. **Live 17-Point Angle Check (`LiveCameraTestScreen`)**: Always displays the 17-point skeleton by default (zero opt-in toggle) so families confirm head, hips, and ankles are visible. **Never** contains real-alarm trigger buttons or writes to `care_events`.
2. **25-second Local Practice-Fall Sandbox (`GuardHomeScreen`)**: Lets families film a gentle pretend fall and watch Mipo's 17-point skeleton respond right on the phone. **100% local** — never sends notifications or writes events.
3. **Channel-Only Notification Test (`Web Admin → Family Alerts`)**: `POST /api/test/pushover` sends a normal-priority Pushover confirmation message to verify delivery **without** creating a fake fall event in `care_events`.
4. **Deduplicated LAN Auto-Discovery (`LanDeviceDeduplicator`)**: 3-in-1 zero-root Wi-Fi scan (ONVIF WS-Discovery + mDNS `_rtsp._tcp` / `_esphomelib._tcp` + TCP 554) matches discovered devices by `hardwareUuid` **or** saved RTSP host IP. Already-added devices sort below new ones, styled muted with `✓ Already added · <Room>` and disabled from re-adding.
5. **QR Cross-Device Handoff (`QrCodeEncoder` + `QrLoginTokenManager`)**: Zero-dependency ISO/IEC 18004 QR code encodes `http://<lan-ip>:8080/#qr=<24-hex-token>` (URL fragment never hits server logs/Referers, 15-minute TTL, rotatable). Web Admin clears the hash immediately and exchanges it via CSRF-protected `POST /api/login/qr` for an `HttpOnly; SameSite=Strict` session cookie; PC browsers retain 6-digit PIN login.
6. **Cloud AI prompt is never editable**: `verify_system.txt` stays server-managed and no prompt editor is exposed in the App or Web Admin at any level. Only the pose-rules YAML remains editable for advanced users under Advanced.
7. **The 5-step growth journey is intentionally hidden** for now — revisit it later before exposing it again.

---

## 3. Visual Design System & Brand Tokens (Merged from `DESIGN_TOKENS.md`)

Derived directly from the official patchwork bear mascot **Mipo (`毛毛`)**. Two code sources of truth must always stay in sync:
- **Android**: `android/app/src/main/java/com/openmipo/hub/ui/theme/MipoTheme.kt` (`MipoPalette`, `MipoShapes`, `MipoTypography`, `MipoBackdropBrush`, `MipoHeroBrush`)
- **Web Admin**: `:root` CSS custom properties in `web-admin/index.html`

### 3.1 Warm Brand Color Roles

| Role | Token (Android / Web) | Hex |
| :--- | :--- | :--- |
| Page background | `OatBackground` / `--oat` | `#FAF6F0` |
| Deeper oat surface | `OatDeep` / `--oat-deep` | `#F2EAE0` |
| Card / surface | `CardWhite` / `--card` | `#FFFFFF` |
| Card border | `CardBorder` / `--border` | `#E8DFD3` |
| Primary ink | `InkPrimary` / `--ink` | `#2E2925` |
| Muted ink | `InkMuted` / `--muted` | `#736A63` |
| Blush card surface / border / text | `OatBlush` / `OatBlushBorder` / `OatBlushText` | `#F4EAE6` / `#E3CEC4` / `#6B473E` |
| Sage brand / dark / soft / border | `SagePrimary` / `SageDark` / `SageSoft` / `SageBorder` | `#5E8E5A` / `#3A6337` / `#E8F2E6` / `#B8D2B5` |
| **Filled sage CTA** (white text, AA contrast) | `SageAction` / `--sage-solid` | `#4A7647` |
| Dusty sky blue / dark / soft / border | `DustyBlue` / `DustyBlueDark` / `DustyBlueSoft` / `DustyBlueBorder` | `#6C92AC` / `#2B4D63` / `#E7F0F5` / `#B7CDDC` |
| Honey gold / soft / border / text | `HoneyGold` / `HoneySoft` / `HoneyBorder` / `HoneyText` | `#D9A76A` / `#FBF1E3` / `#E8D2AB` / `#6E4B23` |
| Orange flower / soft / text | `OrangeFlower` / `OrangeSoft` / `OrangeText` | `#E07A3F` / `#FCECE2` / `#9A4519` |
| **Filled orange CTA** (white text, AA contrast) | `OrangeAction` / `--orange-solid` | `#B3531F` |
| Alert red / soft / text | `AlertRed` / `AlertRedSoft` / `AlertRedText` | `#C84444` / `#FDECEC` / `#8B1D1D` |

### 3.2 Shapes, Typography, Functional Colors & Mascot Rules
- **Shapes & Spacing**: Radii `10 / 14 / 20 / 26 / 32 dp` (hero cards `30–32 dp`, ordinary cards `24–28 dp`, pills fully rounded). Gutter `18 dp`, section gap `16–20 dp`, card inner padding `18–24 dp`.
- **Typography**: System sans; `headlineSmall` `27 sp` ExtraBold, `titleLarge` `24 sp` Bold, `titleMedium` `19 sp`, `titleSmall` `16 sp` SemiBold, body `15/14/13 sp`, labels `14/12 sp`.
- **Functional Colors (deliberately outside warm palette)**:
  - 17-point pose graph: lines `#38BDF8`, keypoints `#FACC15` (clean dot-and-line graph, never X-ray/medical).
  - Detection boxes: safe `#43A047` / `#22C55E`, candidate `#F59E0B`, fall `#E53935` / `#EF4444`.
  - Rest-zone editor: `#E07A3F` @ 22% fill; drag preview dashes `#FACC15`.
  - Bedside clock (`GuardScreen`): pure `#000000` OLED background, `#F5F5F5` primary, `#B0B8C1` secondary, night dim red `#B33939` / `#7D2A2A`, SOS `#C62828`, subtle 5-min anti-burn-in pixel shift, zero status badges on clock face.
- **Mascot Assets**: 2D vector bear illustrations (`mipo_bear_wave`, `mipo_bear_scan`, `mipo_bear_relieved`) stay byte-identical across `android/.../drawable-nodpi/` and `web-admin/assets/`. Pixar 3D plush / storybook style is reserved for the website and brand video.
- **Token Change Rules**: Never hardcode raw `Color(0x...)` in screens when a semantic token exists; update `MipoTheme.kt` and `web-admin/index.html` `:root` together; reuse `ui/components/MipoComponents.kt` (`MipoCard`, `MipoPill`, `MipoTopBar`).

---

## 4. Core Edge Pipeline, Security & Contracts

- **Hardware-First Decode & Compute**:
  - RTSP streams decode hardware-first (`Media3` / `MediaCodec`) into an offscreen EGL14/GLES2 `SurfaceTexture` (`GlSurfaceTextureFrameGrabber`) — **never** attach `ImageReader(YUV_420_888)` directly to Qualcomm hardware decoders (prevents native `SIGABRT`).
  - ONNX Runtime explicitly registers `addXnnpack(...)` (4 threads) on `YOLO26n-pose` (`pixel_values [1, 3, 640, 640]` → native NMS-free `logits [1, 300, 57]`).
  - Raw Y-plane `FrameDiffGate` skips `59%–83%` of static-room frames before RGB conversion (bypassed temporarily while Web Admin live view polls snapshots). Reusable letterbox/pixel/NCHW buffers prevent LOS GC storms.
  - Silent first-launch auto-calibration picks `FPS` and resolution (`<120 ms` → `2.0 FPS`, `120–260 ms` → `1.5 FPS`, `>260 ms` → `1.0 FPS`); `BatteryThermalGuard` throttles at `>= 42°C`, pauses at `>= 46°C`, resumes `< 40°C`.
- **Clean Two-Mode Delivery Model (Milestone 1.6 Simplification — Zero Hybrid Combinatorics)**:
  - **Mode 1 — Cloud Mode (`openmipo-saas` All-in-One)**: Zero third-party keys or server setup on the phone. All cloud verification prompts stay locked on the AWS gateway (never uploaded by the client):
    - **`Cloud Free` (Email Activation)**: Enter & confirm email only → unlocks capped zero-retention Cloud AI 3-frame verification, inline-photo SES alert emails, caregiver confirmation sync, and 30-minute power/Wi-Fi outage heartbeat emails.
    - **`Cloud Plus` (Paid Subscription + Verified Phone)**: Paid plan + two-way OTP phone binding → unlocks expanded Cloud AI quota, two-stage interactive automated wake-up phone calls (DTMF keypad confirmation), and lightweight cross-phone config/journal backup for broken-phone replacement.
  - **Mode 2 — Direct Mode (your own services; Zero Bytes to Official Gateway)**: Household configures its own Vision AI key, Pushover, Healthchecks.io, and/or Twilio directly in local settings. Runs 100% standalone on the spare phone (leveraging its 64–128 GB local storage for months of clips and SQLite history without cloud storage fees); no half-cloud/half-local fallback cross-wiring.
  - **Bilingual i18n (`openmipo/locales/*.json`)**: App, Web Admin and decoupled alert templates (`LocalizedAlertTemplates.kt`) currently ship **English and Simplified Chinese** (`en` / `zh`), synced via `openmipo/scripts/sync_locales.py`. Cloud AI reply language is passed to the gateway separately.
  - **i18n Boundary & Current Version To Do**:
    - Intentionally kept pure English (not localized): `YOLO26n-pose` `mipo_rules.yaml`/JSON technical keys & schema, `verify_system.txt` core safety rubric (runtime Plan A handles native-language `"reason"` output), and internal ADB diagnostic logs.
    - Deferred To Do items: Easy Cloud email/voice UI (removed from App/Web UI until product model is finalized), brand-specific camera onboarding wizard steps & 25-second sandbox guide strings (incremental localization pass).
- **LAN Web Admin Hardening (`contracts/local_admin_api_v1.yaml`)**:
  - `Host` whitelist (DNS rebinding guard), `X-OpenMipo-Request: 1` + `Origin` check (CSRF guard), per-IP rate-limited lockout (`429 + Retry-After`) on PIN and QR logins, write-only secrets, per-camera snapshot isolation (`ConcurrentHashMap`), live hot-reload editor for `mipo_rules.yaml` (the Cloud AI prompt is server-managed and never exposed for editing).
- **Canonical Contracts (`openmipo/contracts/`)**:
  - `local_admin_api_v1.yaml` — `:8080` LAN Web Admin API
  - `cloud_api_v1.yaml` — `openmipo-saas` cloud gateway & telemetry API
  - `open_activity_schema_v1.json` — local SQLite activity export schema for doctor reports & `report-packs/`

---

## 5. Progressive Growth Funnel & Retention Loop

1. **Stage 1 (Day 1–7 · Zero-Cost Trust)**: Spare phone becomes a warm OLED bedside clock + email alerts + built-in **Today at a Glance** (`No fall alerts today · N-day streak`) + 25-second local practice-fall sandbox. Zero hardware purchase required.
2. **Stage 2 (Day 7–30 · Dedicated Camera & Pushover)**: Smooth upgrade to a ~$25 plug-in wide-angle camera (Tapo C110/C120/C200 or Reolink E1, auto-discovered in 4s) — which automatically takes over and rests the phone lens — plus ~$5 Pushover for silent-mode break-through alerts.
3. **Cloud Plus subscription (optional)**: For more AI reviews, automated phone alerts and replacement-phone recovery. The older 30-day phone-call journey is hidden in this release (the compatible backend tier still exists).
4. **Stage 3 (Month 2+ · Whole-Home Privacy & Daily Rhythm)**: Zero-camera 60GHz mmWave radars (bathroom fall / bedside breathing) and $5 fridge/door contact sensors feed directly into the same `Devices` cards, `Live View & Rest Zones` 2D grid, and `Today at a Glance` (*"07:38 morning activity · Fridge opened 3 times"*).

---

## 6. Architecture Milestone Summary

*(Active tasks and next-release items live in [`TODO.md`](TODO.md) — this file stays as the stable architecture & design-token reference.)*

- **Phase 1 & 1.5D (Shipped)**: `YOLO26n-pose` 17-point skeleton, `GlSurfaceTextureFrameGrabber` hardware RTSP decode, `MultiCueFallDetector` + `150s` prolonged-down override, cross-platform `config/`, Pushover escalation + upright-recovery photo, OLED `GuardScreen` + optional `ROLE_HOME`, warm 4-tab Android UI, deduplicated 4s LAN discovery, QR auto-login, 5-section Web Admin, and cross-platform `locales/` sync.
- **Milestone 1.6 (Shipped Locally — Gateway Sync Pending)**: Clean Two-Mode split (`Cloud Free` / `Cloud Plus` vs. Direct), live AWS `api.mipohome.com` integration (Bedrock Nova 2 Lite + Nova Lite fallback, SES inline-photo emails, bot-safe `/ack`), UI thin-controller decoupling (`0 fail / 0 warn`), email domain guardrail, edge partial-body false-positive guards, and dynamic user-language sync.
- **Milestone 1.7 (Implemented & Live-Verified on `M2007J17C` — Cold-Reboot Check Pending)**: Process-wide lazy singleton `SecureConfigStore`, off-main-thread `EdgeWatcherService` init with cold-boot stagger, `goAsync()` + `ROLE_HOME` launch dedup in `BootCompletedReceiver`; **`18s` no-frame silent-stall watchdog** in `Media3RtspSource`; **single-stream RTSP frame sharing** between `EdgeWatcherService` and `LiveCameraTestScreen`; **4-vertex perspective-quad rest zones** with corner drag-resize, interior drag-move, inline rename, ray-casting `ExclusionZoneFilter`, and per-camera `source_id` scoping; plus heartbeat `timezone` sync (paired with Gateway updates ready for `sam deploy`).
- **Planned Detection & Telemetry Hardening (`2026-12-27` Field Findings)**:
  - **Rest Zone Precision (`ExclusionZoneFilter.kt` & `local_admin_api_v1.yaml`)**:
    - *Problem*: Currently suppresses a detection if **either** the axis-aligned bbox `centroid` **or** `bottomCenter` falls inside a rectangular zone (`||`), ignoring `YOLO26n-pose` COCO-17 keypoints. A person lying right next to a bed/sofa edge (or with an arm stretching across the line) easily shifts one of those two points inside the zone and gets suppressed completely. Perspective-angled cameras also cause rectangular zones to cover adjacent floor area.
    - *Recommended Fix*: (1) **Pose-first rule** — when shoulder/hip keypoints are visible, require both **shoulder midpoint and hip midpoint** inside the zone before suppressing; (2) **Overlap-ratio fallback** — when torso keypoints are missing, require `intersectionArea / personBoxArea >= 0.60–0.70` instead of single-point `||`; (3) **Optional rules config** — expose the overlap threshold and mode in `DeclarativeRulesConfig.kt`; (4) **Polygon zones (phase 2)** — add optional `points` vertices to `ExclusionZone` (backward-compatible with `x1,y1,x2,y2`), update point-in-polygon check + Web Admin canvas editor + mobile overlay (`OverlayCoordinateMapper.kt`, `LiveCameraTestScreen.kt`).
  - **Front-Facing / Axial Fall Detection Misses (`MultiCueFallDetector.kt`)**:
    - *Problem*: Side-lying and head-down prone falls trigger `POSE_TORSO_HORIZONTAL` unconditionally (`torsoTiltDeg >= 52°`). When someone falls **straight toward the camera**, `dx ≈ 0` and `torsoTiltDeg` can stay below `52°`, leaving only `POSE_AXIAL_FALL` — which is currently blocked by 4 strict gates: (a) `isBottomCroppedCloseUp` (`y2 >= 95%` height **and** `width >= 48%` frame width) disables both `POSE_AXIAL_FALL` and `POSE_WALL_SLUMP`; (b) `transitionAllowed` requires a prior upright sighting within `TRANSITION_WINDOW_SECONDS = 10.0s` (breaks if starting on the floor, taking >10s, or losing track ID mid-fall); (c) `edgeIncompleteTorso` drops detections touching any edge when shoulders or hips are occluded; (d) `axialFallTorsoSpanRatio <= 0.28f` and `aspectRatio >= 0.85f` are too tight under angled views. With `poseRules.enabled = true`, legacy bbox fallback is also disabled.
    - *Recommended Fix*: First add diagnostic logging in preview/test mode (`isBottomCroppedCloseUp`, `hasTorso`, `torsoTiltDeg`, `axialSpan/shoulderWidth`, `aspectRatio`, `transitionAllowed`) to confirm the exact gate hit on real clips; then selectively soften `isBottomCroppedCloseUp` when a prior upright transition or strong axial collapse is present, verify track continuity / transition window during falls, and tune `axialFallTorsoSpanRatio` / `aspectRatio` carefully while guarding against seated desk-bust false positives.
  - **Local-Only `pose_trace` Telemetry for Tuning (`MipoLocalDatabase.kt`)**:
    - *Problem*: When Vision AI dismisses a fall (`FILTERED_FALSE_POSITIVE`), the app records the event metadata, AI verdict/confidence/reason, and local 3-frame JPEG collage — but **no** YOLO bounding boxes or 17-keypoint coordinate sequences. Cloud SaaS strictly enforces Zero-Retention (RAM-only collage, counters/analytics only).
    - *Recommended Fix*: Add a small local SQLite table (`event_id`, `timestamp`, `room`, `cue_reason`, `ai_verdict`, `ai_confidence` as indexed columns + compact `pose_trace_json` holding `frameWidth/Height`, active `exclusion_zones`, and ~10 frames of `[x1,y1,x2,y2,score]` + 17 `[x,y,c]` keypoints, ~5–15 KB/event with rolling retention e.g. 500 events / 30 days) plus a Web Admin JSONL export for offline rule replay. Keep it **local-only** by default (no silent cloud upload); if ever shared/uploaded for training a lightweight second-stage temporal classifier (e.g. LightGBM / compact TCN / ST-GCN on real low-FPS sequences, **not** raw YOLO26n-pose fine-tuning), gate behind explicit opt-in consent.
- **Future Phases**: Local person-clip NVR (1.5B), ECharts doctor-visit reports (1.5C), ESPHome LAN sensors (Phase 2), and iOS/iPadOS hub + acoustic monitoring (Phase 3).

---

## 7. Real-Device Measured Baseline (`M2007J17C`, Snapdragon 750G, PixelOS Android 14)

| Metric | Pre-Hardening (`YOLOv10n` default CPU) | Current Hardened (`YOLO26n-pose` + XNNPACK + Y-Diff + EGL RTSP) |
| :--- | :--- | :--- |
| Inference latency | `277.5 ms` avg (`addXnnpack` missing) | `~205–230 ms` steady-state (`ONNX XNNPACK`, 4 threads, auto-calibrated `1.0 FPS`) |
| Static-room skip rate | `0%` | `~60%–83%` skipped on raw Y plane before RGB decode |
| Hardware RTSP stability | Qualcomm `ImageReader` `SIGABRT` crash | **0 crashes / 0 ANRs** over 8+ hours continuous Tapo C100 streaming (`GlSurfaceTextureFrameGrabber`) |
| Memory & Thermal | `273 MB PSS`, `~60 MB` LOS GC / 4s, `37.8°C` | `161–240 MB PSS`, `29.5°C–31.2°C` steady-state (well below `42°C` throttle) |
