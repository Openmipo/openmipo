# OpenMipo LAN Web Admin (`web-admin/`)

100% platform-agnostic static frontend (vanilla HTML, CSS, JS + Apache ECharts) served over the home LAN on port `:8080` by the embedded HTTP server inside the Android Hub — and reused verbatim by the future iOS/iPadOS companion edition.

## Design & Security Rules
- **Zero Node/npm Build Step Required**: Plain static assets bundled directly into APK / app resources (`../../web-admin` mounted via Gradle `assets.srcDir`).
- **Contract-Driven REST Client**: Talks exclusively to the local JSON API defined in [`../contracts/local_admin_api_v1.yaml`](../contracts/local_admin_api_v1.yaml) (`/api/login`, `/api/status`, `/api/snapshot.jpg`, `/api/config`, `/api/events`, `/api/export/activity.json`, `/api/test/*`).
- **CSRF & Lockout Compliance**: Sends `X-OpenMipo-Request: 1` on every `POST` / `PUT` / `DELETE` request alongside the `HttpOnly; SameSite=Strict` session cookie, and renders remaining lockout countdowns cleanly on `429 Too Many Requests` (`Retry-After`).
- **Visual Exclusion-Zone Editor**: Lets caregivers click-and-drag normalized `[0.0..1.0]` sofa/recliner/bed rest zones directly over `/api/snapshot.jpg` to eliminate living-room nap false alarms.
- **Write-Only Secret Handling**: Stored API keys, Pushover tokens, Healthchecks URLs, and RTSP passwords are never echoed back to the browser (`has_*` boolean indicators only).


## Sections (5)
- **Overview** — status summary + event timeline (photo collage / 25 s replay).
- **Live View & Rest Zones** — always-on 17-point snapshot and per-camera 4-point perspective rest zones.
- **Family Alerts** — mode-aware: Cloud Free / Cloud Plus, or Direct (BYOK AI, Pushover, Healthchecks).
- **Settings** — home name, app/alert language, Companion Clock SOS/night dim, summary schedule, access PIN.
- **Advanced** — pose-rules YAML editor and hub health/maintenance/diagnostics.

The Cloud AI prompt (`verify_system.txt`) is server-managed and is **never** exposed as an editable field at any user level. The 5-step growth journey is intentionally hidden in the App for now.
