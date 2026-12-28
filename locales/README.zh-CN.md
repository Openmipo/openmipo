# Mipo Home（毛毛）多语言翻译目录（`openmipo/locales/`）

> **无需懂代码，无需安装 Android Studio！** Android App、局域网 Web Admin、家人提醒消息以及未来 iOS 端的所有文字，都由本目录下的纯 JSON 文件统一生成。

## 已支持的 2 种语言

| 文件 | 语言 | 排版方向 | Android 资源目录 |
| :--- | :--- | :--- | :--- |
| `en.json` | English（源词表） | LTR | `values/` |
| `zh.json` | 简体中文（毛毛） | LTR | `values-zh/` |

## 如何在 GitHub 网页上贡献翻译（2 分钟完成）

1. 打开对应语言的 JSON 文件（`en.json` 或 `zh.json`），点击右上角 **铅笔（编辑）** 图标。
2. 修改 `"app"`（手机端）、`"web"`（管理台）或 `"alerts"`（家人告警消息）里的文字即可。
3. **请保留占位符不要删改**：
   - `"app"` 中保留 `%1$s`、`%1$d`；
   - `"alerts"` 中保留 `{home}`、`{room}`、`{ai_confidence}`、`{ai_reason}`、`{down_duration_minutes}`。
4. **文化优先翻译原则（严禁生硬直译）**：不同语言代表不同文化，词汇用法不要逐字直译。
   - 保持温暖、平和、平等尊重且普通家庭一眼能懂（避免出现 `ONNX`、`XNNPACK`、`Fail-Open`、`Sandbox`、`本地模型` 等工程术语）。
   - 在 **英文** 中避免带有照护机构/监护压迫感的 **`Care`**、**`Caregiver`**、**`Guardian`**、**`Guarding`**，改用温暖平等的 **`Companion`（陪伴）**、**`Family`**、**`Active`** 与 **`Mipo`**；时钟不限床头，去掉 `Bedside` / `床头`，改用 **`Companion Clock` / `大时钟`**。
   - 中文统一称陪伴伙伴为 **`毛毛`**，英文称 **`Mipo`**。当前仅维护 `en` 与 `zh` 两套词表；其他语言可复制 `en.json` 添加。
5. 点击 **Propose changes** 提交 Pull Request 即可。

## 新增一门语言

1. 复制 `en.json` 为 `<语言代码>.json`（例如 `de.json`、`vi.json`）。
2. 更新 `_meta` 中的语言代码、本地名、排版方向（`ltr` / `rtl`）与 `android_res_dir`。
3. 翻译完后运行同步脚本（或在 PR 中由维护者 / CI 自动同步）：
   ```bash
   python3 openmipo/scripts/sync_locales.py
   ```
