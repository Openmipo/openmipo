# `openmipo` TODO

> Keep this file short (≤ 50 lines). Delete completed items — Git history is the archive.
> Architecture reference: [`DESIGN_BRIEF.md`](DESIGN_BRIEF.md). Rules: [`AGENTS.md`](AGENTS.md).

## Now (Active Fixes & Verification)

- [ ] **Milestone 1.7 cold-boot check**: Run `adb reboot` on test phone with `ROLE_HOME` enabled and confirm `0` `data_app_anr` / `system_server_anr` in `dumpsys dropbox`.
- [ ] **Live E2E closeout**: After deploying updated `openmipo-saas` (`sam deploy`), verify bot-safe email `/ack` (`PENDING → ACKED`) + Claim Sync email and 30-min offline / `CAMERA_STALLED` + `[Back Online]` recovery email with localized timezone.

## Next

- [ ] **Milestone 1.5B Spike — Single-Stream RTSP H.264 Passthrough Remux**: Verify on `C100` that we can tap raw H.264 packets from the existing Media3 RTSP stream (**zero extra camera connection, zero re-encoding**) to save short local MP4 clips (`is_starred_for_doctor` FIFO budget), gated by `YOLO26n-pose` rules for **mobility assessment, post-fracture home recovery, daily activity volume, and sit-to-stand duration** (framed strictly as personal activity journal reference for doctor visits).
- [ ] Move the lightweight `web-admin` mock preview server into `web-admin/mock_server.py` (with `/api/snapshot.jpg` route) so UI tweaks need no phone or APK build.
- [ ] Add a repeatable offline real-image regression script (`demo_scenes/` + saved `C100` false-positive frames) for `mipo_rules.yaml` tuning.

## Later (Post-1.7)

- [ ] **Evaluate full Option A (Track + lightweight ST-GCN / TCN ONNX)**: After Milestone 1.5B records enough real overhead household clips (falls vs. sitting/bending), benchmark an offline skeleton-sequence model on desktop before shipping on Android.
- [ ] **Evaluate Option B (On-device small VLM local review)**: After collecting real overhead clips, benchmark 4-bit `Qwen` / `SmolVLM` via `llama.cpp` / `MNN` on desktop/mid-range phones for latency, thermals, RAM, and **zero missed real falls** before considering mobile integration.
- [ ] Printable ECharts A4 doctor-visit report packs (`report-packs/`).
- [ ] Phase 2: ESPHome LAN sensors (`MR60FDA2`, `MR60BHA2`, contact sensors).
- [ ] Phase 3: iOS/iPadOS hub (`openmipo/ios/`).
