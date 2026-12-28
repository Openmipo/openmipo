# OpenMipo Public Contracts (`contracts/`)

Canonical single source of truth for all cross-platform schemas and HTTP/JSON data boundaries across `android/`, `web-admin/`, `report-packs/`, `openmipo-web` (`/viewer/`), and future `ios/`:

1. **[`open_activity_schema_v1.json`](open_activity_schema_v1.json)** *(Phase 1 — JSON Schema Draft 2020-12)*:
   Hardware-agnostic structured activity, rest-zone, event, and optional motion-filtered passive sleep trend export format (~1 MB/year). Shared identically by camera households and Phase 2 100% camera-free mmWave radar households.
2. **[`local_admin_api_v1.yaml`](local_admin_api_v1.yaml)** *(Phase 1 — OpenAPI 3.1.0)*:
   Local home LAN REST contract (`http://<lan-ip>:8080`) connecting the platform-agnostic `web-admin/` static frontend to the embedded HTTP server on Android (and verbatim on Phase 3 iOS). Enforces PIN brute-force rate-limiting (`429` + `Retry-After`), `Host` DNS-rebinding checks, `HttpOnly; SameSite=Strict` session cookies + `X-OpenMipo-Request: 1` CSRF headers, and write-only secret masking.
3. **[`cloud_api_v1.yaml`](cloud_api_v1.yaml)** *(Milestone 1.6 — OpenAPI 3.1.0)*:
   Cloud gateway contract for the optional Cloud Free / Cloud Plus paths (registration & email verification, phone OTP, alerts, heartbeat, billing, voice callback, backup, unsubscribe, telemetry) so every field leaving the device is publicly auditable. Direct mode sends zero bytes to these endpoints.

## Contract-First Rule
Update the schema or OpenAPI file in this directory **before** adding or renaming JSON payload fields in Kotlin, static `web-admin/` JS, or ECharts `report-packs/`.
