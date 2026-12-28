# DESIGN_BRIEF.zh-CN.md — Mipo Home（毛毛）统一产品、交互与架构设计蓝图

> **面向 AI 与开发者的唯一设计真源**：合并了产品规划、PM v2.0 双端交互重构方案、视觉设计规范（原 `DESIGN_TOKENS.zh-CN.md`）、端侧核心工程方案与分阶段路线图。
> - 英文原件（保持同步）：[`DESIGN_BRIEF.md`](DESIGN_BRIEF.md)
> - 云端网关后端：独立托管私有服务（接口契约：[`contracts/cloud_api_v1.yaml`](contracts/cloud_api_v1.yaml)）
> - Android 工程规范与发包门禁：[`AGENTS.zh-CN.md`](AGENTS.zh-CN.md) · [`android/AGENTS.zh-CN.md`](android/AGENTS.zh-CN.md)

---

## 一、品牌心智与已拍板的产品原则

- **统一品牌心智（英文 `Mipo` / 中文 `毛毛`）**：
  - 产品与应用名：**`Mipo Home`**（默认家庭名 `My Home` / `温馨小家`，不带 `-01` 后缀）。
  - 面向用户的界面、事件记录与提示中，本地端侧中枢和视觉能力在英文中统一称 **`Mipo`**、在中文中统一称 **`毛毛`**（严禁出现 `"local model"`、`"本地模型"`、`"米宝"`、`"米波"`），与 **`云端 AI / Cloud AI`** 明确区分。
  - 严禁向普通家庭暴露工程术语（如 `Fail-Open`、`ONNX`、`XNNPACK`、`No AWS`、`Zero AWS`、`OpenFallGuard`）。
  - 所有提醒与页脚均保留清晰免责声明：毛毛是居家安全辅助伙伴，并非医疗设备，紧急情况请及时拨打急救电话。
- **一户一中枢 · 24 小时常驻床头大时钟**：
  - 安装 Mipo Home 的旧手机 24 小时插电摆在客厅或床头，作为永久常亮的 OLED 大时钟伴侣（`GuardScreen`），并通过系统原生 **`RoleManager.ROLE_HOME`** 设为**默认开机桌面**，断电重启自动回到大时钟。
  - **永久取消隐藏/息屏路由模式（Stealth / Headless）**：产品定位永远是陪伴在身边的床头电子钟，不再以“省电”为卖点（温控保护仅用于保护机身安全）。
- **摄像头来源互斥（外置 RTSP 长期主力，本机镜头仅作零成本体验卡）**：
  - 本机摄像头默认**关闭**（`useBuiltInCamera = false`），仅在家里尚未添置外置摄像头时提供 1–2 个月零成本体验。
  - 只要启用任何局域网 RTSP 摄像头，即自动接管长期守护并让本机镜头休眠（禁用开关与预览入口）；多路外置 RTSP 共享同一个 `YOLO26n-pose` ONNX 会话（按来源邮箱保留最新帧）。
- **V1 不做老人端语音交互**：
  - V1 阶段不向老人发起语音对话或麦克风指令（避免方言、口齿不清、跨房间听不清与责任风险）。Phase 1.5A 的语音能力仅指**紧急告警无人确认时自动给家人拨打语音电话叫醒**。
- **安全优先双阶段识别 + 超时躺地安全兜底**：
  - 第一阶段（毛毛本地）：单阶段免 NMS **`YOLO26n-pose`**（17 点骨骼）+ 休息区过滤（`ExclusionZoneFilter`）+ 多线索检测（`MultiCueFallDetector`）+ **`10s` 透明起身等待**（10 秒内站起静默取消）。
  - 第二阶段（云端 AI 三帧复核）：发送**上下竖排三帧拼图**（上：跌倒前 / 中：跌倒瞬间 / 下：10s 仍躺地，约 `652×1184` 贴合手机竖屏阅读），使用跨平台共享英文核心提示词 [`config/prompts/verify_system.txt`](config/prompts/verify_system.txt)（JSON 先写 `"reason"` 客观观察再判 `"is_fall"`，`max_tokens: 3072` 并在截断时自动 `4096` 重试，不加字数阉割）。**方案 A 动态多语言回复**：核心判别规则保持纯英文以保证 JSON 最高准确度，运行时自动按客户选择或系统语言（支持全部 9 语）指令云端 AI 用对应母语撰写 `"reason"` 观察说明。
  - **超时躺地安全兜底（默认 `150s`）**：即使云端 AI 初判 `is_fall = false`，只要家人在休息区外持续躺地超过 `150s` 且未恢复直立（遮挡绝不误取消），毛毛自动覆盖并附上通俗解释通知家人。
  - **跨平台唯一共享配置源与异常兜底**：规则（[`config/rules/mipo_rules.yaml`](config/rules/mipo_rules.yaml)）与提示词（[`config/prompts/verify_system.txt`](config/prompts/verify_system.txt)）统一存放于 `openmipo/config/`，供 Android、未来 iOS 与云端共享。Cloud AI 提示词由云端管理、App 与 Web Admin 均不开放修改；进阶用户可在 Web Admin 的「高级」中编辑姿态规则 YAML，保存前严格校验，运行时如遇 YAML/JSON 格式损坏自动回退到内置出厂默认配置，绝不崩溃。

---

## 二、双端信息架构（PM v2.0 · 已落地）

> **核心 UX 原则**：旧手机 **99%** 的时间是安静的陪伴大时钟，只有 **1%** 的时间被子女拿在手里设置。因此旧手机端极致克制，复杂配置交给子女用**主力手机扫一扫二维码**（或电脑浏览器）在 `:8080` Web Admin 完成。

```mermaid
flowchart TD
    Clock["🕰️ 陪伴大时钟 (GuardScreen · 日常 99% 常驻 · OLED + 可选 SOS)"] -->|"左上角长按 2 秒"| Hub["📱 旧手机 Hub 端 (4 栏)"]

    Hub --> T1["💚 Tab 1: 今日 (Today)"]
    Hub --> T2["🏠 Tab 2: 设备 (Devices)"]
    Hub --> T3["🔔 Tab 3: 提醒 (Alerts)"]
    Hub --> T4["⚙️ Tab 4: 设置 (Settings)"]

    T1 --> T1A["安心主卡 + 一键打开陪伴大时钟"]
    T1 --> T1B["☀️ 今日平安小结 (连续守护天数)"]
    T1 --> T1C["🎬 25 秒本地趣味假摔测试 (纯本地看 17 点，绝不发提醒不入库)"]

    T2 --> T2A["已连外置房间摄像头 + 17 点只读调角度"]
    T2 --> T2B["📱 本机镜头免费试用 (有外置摄像头时自动休眠)"]
    T2 --> T2C["+ 添加新设备 (4 秒局域网扫描 · 去重 · 选购指引)"]

    T3 --> T3A["提醒方式：云端 / 直连"]
    T3 --> T3B["Cloud Free / Cloud Plus 邮箱激活、剩余额度与升级"]
    T3 --> T3C["直连：自有 AI / Pushover / Healthchecks 摘要（去设置扫码配置）"]

    T4 -->|"主力手机扫二维码 (#qr=token) 免输码直达 / 电脑浏览器"| Web["💻 Web Admin 家庭管理台 (:8080 · 响应式 5 区)"]
    T4 --> T4B["家庭名 · 语言 · SOS 显隐 · 默认大时钟 · 权限"]

    Web --> W1["1. 总览 (状态摘要 + 事件时间线)"]
    Web --> W2["2. 画面与休息区 (17 点骨骼常开 · 4 顶点透视休息区)"]
    Web --> W3["3. 家人提醒 (按云端 / 直连模式分开呈现)"]
    Web --> W4["4. 设置 (家庭、语言、大时钟、简报周期、访问码)"]
    Web --> W5["5. 高级 (YAML 规则 + 主机健康与维护)"]
```

### 严格的功能职责边界（零入口重叠、零误发告警）
1. **实时 17 点调角度（`LiveCameraTestScreen`）**：所有实时画面默认常开 17 点骨骼（无多余开关），纯粹用来核对头部、髋部与脚踝是否在画面内；**严禁**在预览页放真实告警按钮，绝不写入事件库。
2. **25 秒本地趣味假摔沙盒（`GuardHomeScreen`）**：允许家人录一段 25 秒内的模拟摔倒，在本机回放实时 17 点识别过程；**纯本地沙盒**，绝不发通知、绝不污染事件记录。
3. **纯通道测试通知（`Web Admin → 家人提醒`）**：`POST /api/test/pushover` 仅发送普通优先级测试推送确认通道畅通，**不写入**任何假跌倒事件。
4. **自动发现去重（`LanDeviceDeduplicator`）**：3 合 1 免 Root 局域网扫描（ONVIF + mDNS `_rtsp._tcp` / `_esphomelib._tcp` + TCP 554）按 `hardwareUuid` 与已存 RTSP Host IP 双重匹配；已添加设备自动排在下方置灰显示 **`✓ 已在「<房间名>」守护`** 并禁用重复添加。
5. **跨设备扫码接力（`QrCodeEncoder` + `QrLoginTokenManager`）**：纯 Kotlin 离线生成标准 ISO/IEC 18004 二维码，内含 `http://<lan-ip>:8080/#qr=<24位随机令牌>`（Fragment 不经过服务端日志与 Referer，15 分钟有效且可手动刷新）。手机浏览器打开后立即清除 URL Fragment 并通过受 CSRF 保护的 `POST /api/login/qr` 换取 `HttpOnly; SameSite=Strict` 会话 Cookie；电脑浏览器保留 6 位访问码登录。
6. **Cloud AI 提示词永不开放编辑**：`verify_system.txt` 由云端管理，App 与 Web Admin 对所有用户都不提供提示词编辑器；仅「高级」中保留供进阶用户编辑的姿态规则 YAML。
7. **五步成长 journey 暂时隐藏**：本期不展示，后续再评估是否恢复。

---

## 三、视觉设计规范与品牌 Token（原 `DESIGN_TOKENS.zh-CN.md` 并入）

视觉语言源自官方拼布小熊吉祥物 **毛毛（Mipo）**。以下两处代码为唯一真源，改动必须同步更新：
- **Android**：`android/app/src/main/java/com/openmipo/hub/ui/theme/MipoTheme.kt`
- **Web Admin**：`web-admin/index.html` 顶部 `:root` 自定义属性

### 3.1 品牌暖色盘

| 角色 | Token（Android / Web） | 色值 |
| :--- | :--- | :--- |
| 页面底色 | `OatBackground` / `--oat` | `#FAF6F0` |
| 较深燕麦面 | `OatDeep` / `--oat-deep` | `#F2EAE0` |
| 卡片底色 / 描边 | `CardWhite` / `CardBorder` | `#FFFFFF` / `#E8DFD3` |
| 主文字 / 次文字 | `InkPrimary` / `InkMuted` | `#2E2925` / `#736A63` |
| 浅粉面 / 描边 / 文字 | `OatBlush` / `OatBlushBorder` / `OatBlushText` | `#F4EAE6` / `#E3CEC4` / `#6B473E` |
| 鼠尾草品牌色 / 深字 / 浅面 / 描边 | `SagePrimary` / `SageDark` / `SageSoft` / `SageBorder` | `#5E8E5A` / `#3A6337` / `#E8F2E6` / `#B8D2B5` |
| **深鼠尾草实心按钮**（白字 AA 对比度） | `SageAction` / `--sage-solid` | `#4A7647` |
| 灰蓝 / 深字 / 浅面 / 描边 | `DustyBlue` / `DustyBlueDark` / `DustyBlueSoft` / `DustyBlueBorder` | `#6C92AC` / `#2B4D63` / `#E7F0F5` / `#B7CDDC` |
| 蜂蜜金 / 浅面 / 描边 / 文字 | `HoneyGold` / `HoneySoft` / `HoneyBorder` / `HoneyText` | `#D9A76A` / `#FBF1E3` / `#E8D2AB` / `#6E4B23` |
| 橙花点缀 / 浅面 / 文字 | `OrangeFlower` / `OrangeSoft` / `OrangeText` | `#E07A3F` / `#FCECE2` / `#9A4519` |
| **深橙实心按钮**（白字 AA 对比度） | `OrangeAction` / `--orange-solid` | `#B3531F` |
| 告警红 / 浅面 / 文字 | `AlertRed` / `AlertRedSoft` / `AlertRedText` | `#C84444` / `#FDECEC` / `#8B1D1D` |

### 3.2 圆角、排版、功能色与吉祥物规范
- **圆角与间距**：`10 / 14 / 20 / 26 / 32 dp`（首屏主卡 `30–32 dp`，常规卡片 `24–28 dp`，胶囊全圆角）；页面左右边距 `18 dp`，区块间距 `16–20 dp`，卡片内边距 `18–24 dp`。
- **字体**：系统无衬线字体；大标题 `27 sp` ExtraBold、`titleLarge` `24 sp` Bold、`titleMedium` `19 sp`、`titleSmall` `16 sp` SemiBold、正文 `15/14/13 sp`、标签 `14/12 sp`。
- **功能色（刻意独立于品牌暖色盘）**：
  - 17 点骨骼图：连线 `#38BDF8`，关键点 `#FACC15`（清爽点线姿态图，不做医疗 X 光风）。
  - 检测框：安全 `#43A047` / `#22C55E`、候选 `#F59E0B`、跌倒 `#E53935` / `#EF4444`。
  - 休息区框选：`#E07A3F`（22% 填充），拖拽虚线 `#FACC15`。
  - 床头大时钟（`GuardScreen`）：纯黑 `#000000` OLED 底、主文字 `#F5F5F5`、次文字 `#B0B8C1`、夜间微红 `#B33939` / `#7D2A2A`、SOS `#C62828`、每 5 分钟防烧屏像素微移，表盘不显示任何运行状态字样。
- **吉祥物素材**：App 与 Web Admin 统一使用 2D 矢量插画（`mipo_bear_wave`、`mipo_bear_scan`、`mipo_bear_relieved`），需在 `drawable-nodpi/` 与 `web-admin/assets/` 保持字节一致；Pixar 3D 毛绒与绘本风留给官网与品牌宣传片。
- **修改铁律**：屏幕代码禁止散写裸色值 `Color(0x...)`；改色值时必须同步修改 `MipoTheme.kt` 与 `web-admin/index.html`；复用 `MipoComponents.kt`（`MipoCard`、`MipoPill`、`MipoTopBar`）。

---

## 四、端侧核心管线、安全加固与契约

- **硬件优先解码与计算**：
  - RTSP 优先使用硬件解码器（`Media3` / `MediaCodec`），通过离屏 EGL14/GLES2 `SurfaceTexture`（`GlSurfaceTextureFrameGrabber`）抓帧，**严禁**直接把 `ImageReader(YUV_420_888)` 挂到高通硬件解码器上（防底层 `SIGABRT`）。
  - ONNX Runtime 显式注册 `addXnnpack(...)`（4 线程）运行 `YOLO26n-pose`（输入 `pixel_values [1, 3, 640, 640]`，原生免 NMS 输出 `logits [1, 300, 57]`）。
  - Y 亮度平面 `FrameDiffGate` 在静止房间跳过 `59%–83%` 的帧（Web Admin 实时画面轮询时临时绕过以保持画面刷新）；复用 letterbox/像素/NCHW 缓冲消除大对象 GC 风暴。
  - 后台静默硬件自校准自动选择档位（`<120 ms` → `2.0 FPS`，`120–260 ms` → `1.5 FPS`，`>260 ms` → `1.0 FPS`）；温控守卫 `>= 42°C` 降频、`>= 46°C` 暂停、`< 40°C` 恢复。
- **极简双模式架构（Milestone 1.6 收敛定案 · 砍掉半云半本地混搭）**：
  - **模式 1 — 云端模式（Cloud Mode，全走 `openmipo-saas` 网关一条龙）**：手机端零第三方密钥配置，三帧图在手机拼好上传，系统提示词（System Prompt）严格锁死在 AWS 网关侧（防抓包白嫖且支持免发版热调优）：
    - **`Cloud Free`（免费版 · 填邮箱激活）**：仅需验证 1 个接收邮箱，即刻提供月度免费额度的云端 AI 零留存三帧复核、带三帧截图的 SES 报警邮件、家属点击确认同步、以及 30 分钟断电/断网离线邮件提醒。
    - **`Cloud Plus`（付费版 · 订阅 + 绑定手机号）**：付费订阅并完成手机号双向 OTP 验证，解锁高额度云端 AI 复核、无人确认时两级自动语音电话叫醒（支持电话按键直接确认消音）、以及防二手手机损坏的轻量配置与本地账本云备份（新手机同邮箱激活一键恢复并接管）。
  - **模式 2 — 直连模式（Direct Mode，自备 AI / 通知服务，0 字节经过官方网关）**：用户在本地/Web Admin 自行配置 AI API Key、Pushover、Healthchecks.io 或自有 Twilio，整套闭环 100% 由二手手机本地直连运行（充分发挥二手手机 64–128 GB 大容量闪存优势，免买存储卡、免买云录像会员即可长期保存本地事件片段与完整 SQLite 账本）；彻底取消“半自备 + 半云端”交叉混搭与 BYOK 失效减半兜底分支。
  - **双语国际化（`openmipo/locales/*.json`）**：App、Web Admin 与解耦提醒文案（`LocalizedAlertTemplates.kt`）当前仅维护 **英文 `en` 与简体中文 `zh`**，由 `openmipo/scripts/sync_locales.py` 统一校验生成。
  - **i18n 边界与本版 To Do**：
    - 有意保持纯英文（无需多语言适配）：`YOLO26n-pose` `mipo_rules.yaml`/JSON 技术键名与 Schema、`verify_system.txt` 英文核心判别规则（由方案 A 运行时要求母语输出 `"reason"`）、以及底层 ADB 诊断日志。
    - 暂缓 / 后续 To Do：Easy Cloud 免费邮箱/云端配额前端入口（方案未定型，本版暂从 App 与 Web Admin 移除）、各品牌摄像头详细引导弹窗步骤与 25 秒假摔录屏指引文案的逐语精翻。
- **局域网管理台安全加固（`contracts/local_admin_api_v1.yaml`）**：
  - `Host` 白名单防 DNS Rebinding、`X-OpenMipo-Request: 1` + `Origin` 防 CSRF、PIN/QR 失败限流锁定（`429 + Retry-After`）、密钥只写不回显、按摄像头独立缓存快照（彻底不串镜头）、支持在线热编辑 `mipo_rules.yaml`；Cloud AI 提示词由云端管理，不开放编辑。
- **核心契约（`openmipo/contracts/`）**：
  - `local_admin_api_v1.yaml`（`:8080` 管理台接口）
  - `cloud_api_v1.yaml`（`openmipo-saas` 云端与匿名遥测接口）
  - `open_activity_schema_v1.json`（本地活动导出 Schema，供医生报告与 `report-packs/` 使用）

---

## 五、渐进式留存与硬件自然扩充飞轮

1. **第 1 阶段（Day 1–7 · 零成本建立信任）**：旧手机插电变床头大时钟 + 邮箱提醒 + 第 1 天即免费内置的 **「今日平安小结」**（连续守护天数）+ 25 秒本地趣味假摔沙盒，不花一分钱先跑通信任闭环。
2. **第 2 阶段（Day 7–30 · 升级独立广角摄像头 & Pushover）**：自然引导添置一台约 \$25 插电款 Tapo/Reolink 广角摄像头（4 秒自动发现、连上即自动接管并让手机镜头休眠）及约 \$5 的 Pushover 夜间强提醒。
3. **Cloud Plus 订阅（可选）**：需要更多 AI 复核、自动电话提醒与换机恢复时可升级；此前「满 30 天解锁语音电话」的成长路线本期不在 App 展示（后台兼容 tier 仍保留）。
4. **第 3 阶段（Month 2+ · 隐私禁区与日常活力全屋扩展）**：零摄像头 60GHz 毫米波雷达（卫生间跌倒 / 床头呼吸）与 \$5 冰箱/入户门磁直接接入同一套「设备」卡片、「画面与休息区」2D 网格与「今日平安小结」（*“07:38 早起活动 · 冰箱已开 3 次”*）。

---

## 六、架构里程碑摘要

*（当前待办与下版本计划统一维护在 [`TODO.md`](TODO.md)；本文档保持为稳定的架构与设计规范档案。）*

- **Phase 1 & 1.5D（已完成）**：`YOLO26n-pose` 17 点骨骼、`GlSurfaceTextureFrameGrabber` 硬件 RTSP 解码、`MultiCueFallDetector` + `150s` 超时兜底、`config/` 跨平台共享配置、Pushover 分级升级 + 起身附图、OLED `GuardScreen` + 可选 `ROLE_HOME`、4 栏 App、去重 4 秒局域网发现、二维码免密登录、5 区 Web Admin 及多语言同步脚本。
- **Milestone 1.6（端侧已完成，云端动态语言待发版）**：双模式隔离（`Cloud Free` / `Cloud Plus` vs 直连模式）、线上 `api.mipohome.com` 联调（Bedrock Nova 2 Lite + Nova Lite 兜底、SES 带图邮件、防预加载 `/ack`）、UI 薄控制器解耦（`0 fail / 0 warn`）、邮箱域名护栏、边缘残体防误报规则、动态用户语言透传。
- **Milestone 1.7（代码已完成并经真机实测，待 `adb reboot` 冷重启验收）**：`SecureConfigStore` 进程级懒加载单例、`EdgeWatcherService` 异步初始化 + 冷启动错峰、`BootCompletedReceiver` 的 `goAsync()` 与 `ROLE_HOME` 启动去重；`Media3RtspSource` **`18s` 无帧静默停帧看门狗**自动重连；`LiveCameraTestScreen` **单流复用** `EdgeWatcherService` 活跃 RTSP 帧；**4 顶点透视四边形休息区**（角点拖拽微调、内部挪动、自定义改名、射线法判断及按摄像头 `source_id` 独立绑定）；以及心跳 `timezone` 同步（云端配套改动已完成本地单测、待 `sam deploy`）。
- **待优化检测与调优数据项（`2026-12-27` 实测梳理）**：
  - **休息区判定精细化（`ExclusionZoneFilter.kt` 与 `local_admin_api_v1.yaml`）**：
    - *问题*：目前仅检查人体矩形框（bbox）的**中心点**与**底边中点**，且采用 **`||`（任一命中即忽略）**，完全没有使用 `YOLO26n-pose` 已输出的 17 个关键点。人贴着床/沙发边缘倒下或伸手探入休息区时，外接框中心/底边极易偏移进区域内导致整个人被屏蔽；斜拍机位下水平矩形也容易多框进周边地面。
    - *改进建议*：（1）**关键点优先**：可见肩/髋关键点时，要求**肩部中点与髋部中点同时**在休息区内才忽略；（2）**重叠面积比例兜底**：关键点缺失时改为 `交集面积 / 人体框面积 >= 0.60–0.70`，替代单点 `||`；（3）**规则可配置（可选）**：将模式与阈值暴露到 `DeclarativeRulesConfig.kt`；（4）**多边形休息区（二期）**：在 `ExclusionZone` 增加可选 `points` 顶点列表（兼容旧 `x1,y1,x2,y2` 矩形），同步支持射线法判定、Web Admin 画布顶点编辑与手机端多边形绘制（`OverlayCoordinateMapper.kt`、`LiveCameraTestScreen.kt`）。
  - **正面对镜头倒地漏检（`MultiCueFallDetector.kt`）**：
    - *问题*：侧躺及头部低于髋部的俯趴能无条件触发 `POSE_TORSO_HORIZONTAL`（`torsoTiltDeg >= 52°`）；但**正面对镜头正面倒下**时 `dx ≈ 0`，躯干角度可能小于 `52°`，只能走 `POSE_AXIAL_FALL`，而该分支目前被 4 道严格门槛拦截：（a）`isBottomCroppedCloseUp`（底边 `y2 >= 95%` 高度 **且** 宽 `>= 48%` 画面宽）会直接禁用 `POSE_AXIAL_FALL` 和 `POSE_WALL_SLUMP`；（b）`transitionAllowed` 强制要求 `10s` 内曾识别为直立（起始就在地面、超过 10s 或中途丢追踪 ID 均失效）；（c）`edgeIncompleteTorso` 会在贴边且髋/肩被遮挡时直接丢弃该帧；（d）`axialFallTorsoSpanRatio <= 0.28f` 与 `aspectRatio >= 0.85f` 在斜拍机位下偏严；且 `poseRules.enabled = true` 时旧版纯框兜底已关闭。
    - *改进建议*：先在预览/测试页输出诊断日志（`isBottomCroppedCloseUp`、`hasTorso`、`torsoTiltDeg`、`axialSpan/shoulderWidth`、`aspectRatio`、`transitionAllowed`）精确定位卡在哪一关；再有针对性地放宽“已有直立过渡/明显轴向塌缩”场景下的 `isBottomCroppedCloseUp` 拦截，检查追踪连续性与过渡时间窗，并谨慎校准 `axialFallTorsoSpanRatio` / `aspectRatio`（同时避免把贴脸坐桌前误判为跌倒）。
  - **本地 `pose_trace` 脱敏轨迹记录（`MipoLocalDatabase.kt`）**：
    - *问题*：大模型判定为 `FILTERED_FALSE_POSITIVE` 时，手机本地仅保存事件元数据、AI 结论/置信度/理由与 3 帧拼图 JPEG，**未记录** YOLO 矩形框和 17 个关键点坐标；云端严格执行零留存（内存处理拼图，仅计数字与统计指标）。
    - *改进建议*：在本地 SQLite 新增轻量表（`event_id`、`timestamp`、`room`、`cue_reason`、`ai_verdict`、`ai_confidence` 作结构化索引列 + `pose_trace_json` 存 `frameWidth/Height`、当前 `exclusion_zones` 与触发前后约 10 帧坐标，单条约 5–15 KB，并限制保留条数如最近 500 条 / 30 天），在 Web Admin 增加 JSONL 脱敏导出供离线回放调优。默认**仅存本地、不静默上传云端**；后续如需汇聚训练第二级轻量时序分类器（如 LightGBM / 小型 TCN / ST-GCN，而非直接微调 YOLO26n-pose），须经用户显式授权（opt-in）。
- **后续阶段**：本地有人片段录像 NVR（1.5B）、ECharts 随访报告（1.5C）、ESPHome 局域网雷达/门磁（Phase 2）、iOS/iPadOS 伴侣与音频监测（Phase 3）。

---

## 七、真机实测基准（`M2007J17C` · 骁龙 750G · PixelOS Android 14）

| 指标 | 优化前（`YOLOv10n` 默认 CPU） | 当前版本（`YOLO26n-pose` + XNNPACK + Y 跳帧 + EGL RTSP） |
| :--- | :--- | :--- |
| 单帧推理耗时 | 平均 `277.5 ms`（未开 XNNPACK） | 稳态 `~205–230 ms`（`ONNX XNNPACK` 4 线程，自校准 `1.0 FPS`） |
| 静止房间跳帧率 | `0%` | `~60%–83%` 在 Y 亮度平面直接跳过 |
| 硬件 RTSP 稳定性 | 高通 `ImageReader` 触发 `SIGABRT` 闪退 | 连续 8 小时+ 实测 Tapo C100 **0 崩溃 / 0 ANR**（`GlSurfaceTextureFrameGrabber`） |
| 内存与温度 | `273 MB PSS`、每 4s 爆发 `60 MB` LOS GC、`37.8°C` | `161–240 MB PSS`、机身 `29.5°C–31.2°C`（远低于 `42°C` 降频线） |
