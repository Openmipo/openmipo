# Android 工程指南（`openmipo/android/`）

请遵守上级仓库规范 [`../AGENTS.zh-CN.md`](../AGENTS.zh-CN.md) 及以下 Android 约束：

- **Android 14/15 前台服务安全（`targetSdk 35`）**：启动 `CAMERA` 类型前台服务前检查权限；禁止开机静默拉起 CameraX；心跳经 `PipelineHealthGate` 门控。
- **冷启动与存储**：`SecureConfigStore`（`EncryptedSharedPreferences`）保持进程级单例，避免在 `onStartCommand` 主线程触发阻塞 Keystore IPC。
- **性能与零 GC 热路径**：显式注册 `addXnnpack(...)`；RTSP 走 `GlSurfaceTextureFrameGrabber`；RGB 解码前先跑 Y 平面帧差门控；复用缓冲区并在 `finally` 释放 Bitmap / `ImageProxy`。
- **UI 边界**：Compose 界面层禁止直接 import `alert/cloud/storage/server/vision`，统一通过 `service/` 下的薄控制器转发。
- **编译与单测**：
  ```bash
  ./build-local.sh --offline :app:testDebugUnitTest :app:assembleDebug
  ```
- **英文原件**：[`AGENTS.md`](AGENTS.md)
