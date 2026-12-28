# 参与贡献 Mipo Home（`openmipo`）

感谢你一起为家庭打造更简单、更温暖、更注重隐私的居家安全陪伴工具！

> **免责声明**：Mipo Home 是**辅助性居家安全与活动记录工具**，**非医疗设备**。
>
> **隐私与托管云边界**：本仓库完整开源了客户端 App、局域网 Web 管理台、检测规则、多语言包与公开 API 契约。可选的官方托管云模式（`api.mipohome.com`）为独立服务；**如果你选择直连模式（BYOK / Direct），默认情况下 Mipo Home 不会与该云网关发生任何数据交互**——视频处理、本地日志与直连通知全部由你自己的设备掌控。

---

## 欢迎贡献的方向（按当前优先级排序）

### 1. 母语翻译与地道文案润色 *（零代码门槛，最优先）*
- [`locales/en.json`](locales/en.json) 是唯一英文基准，[`locales/zh.json`](locales/zh.json) 由维护者精校。
- 非常欢迎**母语贡献者**完善现有语言或新增语言：复制 `en.json` 为 `<lang>.json`，只翻译 value，保留 `%1$s`、`%1$d`、`{room}` 等占位符。
- 优先使用温暖、有尊严的日常表达（**`Companion` / `Family` / `Active` / `大时钟`**），避免临床照护感或生硬直译词（`Caregiver`、`Guardian`、`Bedside`、`Sandbox`）。
- 改完请运行校验与生成脚本：
  ```bash
  python3 scripts/sync_locales.py --check
  ```

### 2. 摄像头兼容性反馈与发现规则完善
- 如果你在不同品牌的插电式 Wi-Fi 摄像头（Tapo、Reolink、Wyze、Eufy、海康、大华等）上实测了 Mipo Home，欢迎提 Issue 或 PR 补充：
  - 品牌、型号与固件版本
  - 4 秒局域网自动发现（ONVIF / mDNS / 554 端口）是否成功
  - 子码流 RTSP 路径与认证注意事项（**切勿**贴出真实密码、Token 或实拍家庭画面）
- 品牌默认路径与 URI 处理集中在纯 Kotlin 文件 `android/app/src/main/java/com/openmipo/hub/core/OnvifDiscoveryParser.kt`，便于直接补单元测试。

### 3. Android UI 与局域网 Web Admin 优化
- **局域网 Web Admin（`web-admin/`）**：纯 HTML/CSS/JS，无需打包编译环境，非常适合优化手机端排版、无障碍对比度、RTL 布局以及 ECharts 报告模板（`report-packs/`）。
- **Android UI（`android/.../ui/`）**：界面层已通过薄控制器（`service/HubAppController.kt`、`service/PreviewVisionController.kt`）与底层解耦，欢迎优化排版、大字号、平板横屏适配和 Compose `@Preview`。

### 4. 姿态规则、防误报测试与进阶路线图 *（建议先开 Issue 对齐）*
- **检测规则调优**（`config/rules/mipo_rules.yaml`）：欢迎提交脱敏的误报边框/关键点几何数据及单元测试（须保证真实跌倒召回率不下降）。
- **后续阶段**：本地有人片段录像 NVR（`1.5B`）、ECharts 医生随访报告（`1.5C`）、ESPHome 局域网传感器（`Phase 2`）、iOS/iPadOS 伴侣端（`Phase 3`）。
- 若改动涉及可选云端契约（`contracts/cloud_api_v1.yaml`），请先开 Issue 对齐向后兼容性。

---

## 核心工程边界

提 PR 前请先阅读 [`AGENTS.zh-CN.md`](AGENTS.zh-CN.md)，核心原则包括：
- `com.openmipo.hub.core` 保持 **100% 纯 Kotlin**（零 `android.*` 依赖）。
- Compose 界面层禁止直接 import `alert/cloud/storage/server/vision`。
- 严禁提交密钥、Token、`.env`、`local.properties`、APK 及真实家庭照片/邮箱/IP。
- 坚守安全底线：禁止在 `detections.isEmpty()` 时取消跌倒倒计时；保留 `150s` 长卧安全兜底；内置摄像头默认关闭；实时预览默认常驻 17 点骨架。
- 不接受：硬编码开发者密钥、默认遥测、恢复隐藏 `Stealth` 模式或跨平台框架重写（Flutter/React Native）。

---

## 提交 PR 清单

1. **遵循 Conventional Commits 1.0.0**（如 `feat(web-admin): ...`、`fix(android): ...`、`docs(locales): ...`）。
2. **保持 PR 小而专注**，一个 PR 只解决一件事。
3. **本地跑通校验**：
   ```bash
   # 修改 locales/ 时运行
   python3 scripts/sync_locales.py --check

   # 修改 android/ 时运行
   cd android && ./build-local.sh --offline :app:testDebugUnitTest :app:assembleDebug
   ```
4. **涉及硬件或检测逻辑的改动**：请在 PR 描述中注明测试机型、Android 版本及脱敏截图/日志摘要。
5. **文档同步**：更新 Markdown 指南时同步维护 `.zh-CN.md` 伴读版。

*（英文原件：[`CONTRIBUTING.md`](CONTRIBUTING.md)）*
