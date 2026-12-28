# Mipo Home (`openmipo`)

> **Disclaimer**: Mipo Home is an **auxiliary home safety and activity journal tool**, **NOT a medical device** (not FDA / Health Canada cleared). It cannot guarantee 100% detection accuracy or zero missed alerts, and must **never** replace professional medical care, human supervision, or emergency services (911).

Turn a spare Android phone or tablet into a privacy-first **aging-in-place companion hub** — no Docker, no Raspberry Pi, no mini PC required.

- Website: [mipohome.com](https://mipohome.com) · API Gateway: `https://api.mipohome.com`
- Contact: `hello@mipohome.com`

---

## Highlights

- **Companion Clock Hub (`GuardScreen`)**: Plug in a spare phone 24/7 as a high-contrast pure-black OLED digital clock with an optional oversized SOS button and automatic night dimming. Long-press top-left **2s** to unlock management.
- **On-Device 17-Point Pose Vision (`YOLO26n-pose` + XNNPACK)**: Runs locally with hardware-first RTSP decoding (`GlSurfaceTextureFrameGrabber`), static-room frame skipping, rest exclusion zones, and edge partial-body false-positive guards. Live views show the 17-point skeleton by default.
- **Clean Two-Mode Alerts**:
  - **Cloud Mode (`Cloud Free` / `Cloud Plus`, default)**: Enter your email to activate `Cloud Free` (20 monthly zero-retention 3-frame Cloud AI reviews, inline-photo alerts from `alerts@mipohome.com`, bot-safe web confirmation, and 30-min outage alerts). `Cloud Plus` adds 200 reviews, automated wake-up calls, and encrypted config/journal backup.
  - **Direct Mode (your own services)**: Bring your own Vision AI key, Pushover, and Healthchecks.io — sends **0 bytes** to Mipo Cloud.
- **Zero-Touch LAN Setup**: 4-second Wi-Fi camera discovery (ONVIF / mDNS / TCP 554) with deduplication, plus a scannable QR code that opens the 5-section LAN Web Admin (`:8080`) with zero manual IP/PIN entry.
- **Open Hardware Roadmap *(Phase 2)***: Direct LAN integration for ESPHome 60GHz mmWave radars (`MR60FDA2` / `MR60BHA2`) and contact sensors — no Home Assistant host required.

---

## Repository Structure

```text
openmipo/
├── AGENTS.md           # Contributor & AI agent engineering rules (+ .zh-CN.md)
├── DESIGN_BRIEF.md     # Architecture, UX & design-token reference (+ .zh-CN.md)
├── TODO.md             # Current post-design task list
├── config/             # Shared rules (mipo_rules.yaml) & AI prompt (verify_system.txt)
├── locales/            # Cross-platform i18n JSON (en.json canonical; zh.json co-maintained)
├── scripts/            # sync_locales.py (validates & generates Android XML + Kotlin templates)
├── contracts/          # OpenAPI 3.1 & activity export schemas
├── web-admin/          # Static HTML/CSS/JS LAN Web Admin (:8080)
├── report-packs/       # Community ECharts printable doctor-visit report packs
├── android/            # Native Kotlin + Jetpack Compose Hub (minSdk 26, targetSdk 35)
└── ios/                # Planned Phase 3 iOS/iPadOS companion
```

---

## Getting Started

```bash
# Sync locales after editing locales/*.json
python3 scripts/sync_locales.py

# Run Android offline unit tests & build Debug APK
cd android
./build-local.sh --offline :app:testDebugUnitTest :app:assembleDebug
```

See [`AGENTS.md`](AGENTS.md), [`CONTRIBUTING.md`](CONTRIBUTING.md), [`DESIGN_BRIEF.md`](DESIGN_BRIEF.md), [`TODO.md`](TODO.md), and [`contracts/README.md`](contracts/README.md).

## License

[MIT License](LICENSE)
