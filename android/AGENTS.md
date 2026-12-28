# Android Engineering Guide (`openmipo/android/`)

Follow the repository rules in [`../AGENTS.md`](../AGENTS.md) and these Android-specific constraints:

- **Target & FGS Safety (`targetSdk 35`)**: Check `CAMERA` permission before `FOREGROUND_SERVICE_TYPE_CAMERA`; avoid silent `BOOT_COMPLETED` CameraX starts; gate heartbeats via `PipelineHealthGate`.
- **Cold-Boot & Storage**: Keep `SecureConfigStore` (`EncryptedSharedPreferences`) as a process-wide singleton and avoid blocking Keystore IPC on the main thread during `onStartCommand`.
- **Performance & Zero-GC**: Register `addXnnpack(...)` explicitly; decode RTSP via `GlSurfaceTextureFrameGrabber`; run Y-plane `FrameDiffGate` before RGB decode; reuse scratch buffers; recycle Bitmaps and close `ImageProxy` in `finally`.
- **UI Boundary**: Keep Compose UI screens/components free of `alert/cloud/storage/server/vision` imports (route actions via thin controllers under `service/`).
- **Build & Test**:
  ```bash
  ./build-local.sh --offline :app:testDebugUnitTest :app:assembleDebug
  ```
- **Chinese companion**: [`AGENTS.zh-CN.md`](AGENTS.zh-CN.md)
