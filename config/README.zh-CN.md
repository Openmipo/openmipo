# Mipo 跨平台共享配置目录（`openmipo/config/`）

[English](README.md) | **中文**

本目录是 Mipo Home 的跨平台唯一配置真相源，由 **Android**（`openmipo/android/`）、未来 **iOS**（`openmipo/ios/`）与 **云端服务**（`openmipo-saas/`）共同读取，避免多端配置漂移。

## 目录结构

- `rules/mipo_rules.yaml`：YOLO26n-pose 模型规格、17 点姿态与跌倒判定阈值、久躺安全兜底参数与 AI 预算。
- `prompts/verify_system.txt`：发给云端视觉大模型的 System Prompt（强制先写 `"reason"` 客观观察再判定 `"is_fall"`，安全第一）。

## 运行时热修改

编译打包时由构建脚本自动同步进安装包（Android 为 Gradle `bundleSharedConfig`；未来 iOS 为 Xcode 资源打包步骤）；运行时也可直接在局域网电脑管理台的 **维护与高级** 页面在线修改并热生效（覆盖保存在设备本地 `filesDir/config/`），支持随时一键恢复默认。
