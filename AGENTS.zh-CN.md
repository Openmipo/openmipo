# AGENTS.md — Mipo Home (`openmipo`) 中文伴读版

> 对应英文原件：[`AGENTS.md`](AGENTS.md)。
> - 任务与设计决策：统一使用 **GitHub Issues 与 GitHub Projects**（不再维护 `TODO.md` 或 `DESIGN_BRIEF.md`）
> - Android 目录规范：[`android/AGENTS.zh-CN.md`](android/AGENTS.zh-CN.md)

## 1. 仓库结构

```text
openmipo/
├── config/            # 跨平台共享规则 (mipo_rules.yaml) 与云端 AI 提示词 (verify_system.txt)
├── locales/           # 跨平台多语言 JSON（en.json 为基准，核心维护 en + zh）
├── scripts/           # sync_locales.py（校验并生成 Android XML 与 Kotlin 告警模板）
├── contracts/         # 唯一真相源 OpenAPI 与导出 Schema
│   ├── local_admin_api_v1.yaml
│   ├── cloud_api_v1.yaml
│   └── open_activity_schema_v1.json
├── web-admin/         # 响应式 HTML/CSS/JS 局域网管理台（:8080，5 个分区）
├── report-packs/      # 社区 ECharts 可打印报告包
├── android/           # 原生 Kotlin + Jetpack Compose 中枢（minSdk 26, targetSdk 35）
└── ios/               # 规划中的 Phase 3 iOS/iPadOS 中枢
```

## 2. 架构红线

1. **品牌与文化优先本地化**：
   - 本地端侧中枢与视觉引擎统一称为 **`Mipo`**（英文）/ **`毛毛`**（中文），与 **`Cloud AI` / `云端 AI`** 明确区分。
   - 界面用温暖、有尊严的表达（**`Companion` / `Family` / `Active` / `Companion Clock`（大时钟）**），避免生硬照护词、开发术语或直译。
   - 所有对外界面与提醒保留非医疗辅助免责声明。
2. **大时钟中枢（`GuardScreen`）**：
   - 闲置手机常电运行纯黑 OLED 大时钟（可选设为默认桌面 `ROLE_HOME`），左上角**长按 2 秒**解锁管理。
3. **摄像头隐私与独占原则**：
   - 内置镜头默认**关闭**；启用任意局域网 RTSP 摄像头后自动禁用内置镜头（`enforceCameraSourcePolicy()`）。多路 RTSP 共享单个 `YOLO26n-pose` ONNX 会话。
4. **17 点骨架常驻与只读预览**：
   - 所有实时画面默认开启 17 点人体骨架。调角度预览页严格只读，不放真实报警按钮；25 秒假摔演练位于 Tab 1。
   - 局域网发现必须经 `LanDeviceDeduplicator` 去重。
5. **跨平台配置与安全优先检测**：
   - 共享规则与提示词只存放在 `config/`，解析失败必须安全回退至出厂默认值。Cloud AI 提示词由云端管理，绝不在 App 或 Web Admin 暴露可编辑入口；只有姿态规则 YAML 可由进阶用户在「高级」中编辑。
   - 禁止在 `detections.isEmpty()` 时自动取消跌倒倒计时；保留 `150s` 长卧安全兜底（仅对云端高置信度否决的纯外框 `HORIZONTAL_POSTURE` 弱证据跳过强行发信）。
6. **硬件优先解码与纯 Kotlin 核心层**：
   - RTSP 统一经 `GlSurfaceTextureFrameGrabber`（`SurfaceTexture` + GLES2）解码，禁止将 `ImageReader(YUV_420_888)` 直连 `MediaCodec`。
   - `com.openmipo.hub.core` 保持 **100% 纯 Kotlin**（零 `android.*` 依赖）。

## 3. 明确不做（Anti-Goals）

- ❌ 不强求家庭自建 Docker / 树莓派 / Home Assistant。
- ❌ 不提供隐藏运行的 `Stealth` / `HEADLESS` 模式。
- ❌ 不在 APK 内硬编码开发者 API Key；默认不开启遥测（仅可选纯数值聚合）。
- ❌ 不滥用 `mediaPlayback` 前台服务类型，也不在 Android 15+ 上静默开机拉起 CameraX。
- ❌ 不改写为 Flutter/React Native，不内置动态 `.dex`/Python 运行时。

## 4. 契约、安全与校验

- 改动局域网管理 API、云端 API 或导出格式时同步更新 `contracts/` 下对应契约。
- 所有 RTSP/HTTP 凭据用 `UrlMasker` 脱敏；禁止打印 Key、Token、PIN 或二维码令牌；管理台密钥只写不回显。
- 保留管理台 `Host` 白名单、CSRF 请求头/Origin 校验、登录限流与 `HttpOnly; SameSite=Strict` Cookie。
- 修改 `locales/*.json` 后执行 `python3 scripts/sync_locales.py`。
- 提 PR 或打 APK 前在 `android/` 下执行：
  ```bash
  ./build-local.sh --offline :app:testDebugUnitTest :app:assembleDebug
  ```
- 更新工程文档时同步维护 `.zh-CN.md` 伴读版。

## 5. PR 审查纪律（所有 agent 通用）

1. 做 issue 的工作在 `feat/*` 或 `fix/*` 分支上进行，每个 issue 只开 **一个** PR——正文含 `Closes #<issue>`，打 `need-review` 标签。
2. **绝不自己合并自己开的 PR。** 开 PR 的 agent 的职责到“PR 建好且 CI 全绿”为止；由人或其他审查会话来 review 并合并。
3. CI 检查未完成时绝不合并（也不请求合并）——先等全部通过（Android PR：`sync_locales --check` + 质量门禁 + `:app:testDebugUnitTest`）。
