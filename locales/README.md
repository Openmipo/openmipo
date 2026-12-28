# Mipo Home Translations (`openmipo/locales/`)

> **No coding or Android Studio required!** Every user-facing string across the **Android App**, **LAN Web Admin**, **Caregiver Alerts**, and future **iOS App** is generated from the pure JSON files in this folder.

## Supported Languages (2)

| File | Language | Direction | Android Resource |
| :--- | :--- | :--- | :--- |
| `en.json` | English (Source) | LTR | `values/` |
| `zh.json` | 简体中文 (毛毛) | LTR | `values-zh/` |

## How to Improve a Translation (2 Minutes on GitHub Web)

1. Open the language file you want to edit (`en.json` or `zh.json`) and click the **Edit (pencil)** icon on GitHub.
2. Edit any phrase inside `"app"`, `"web"`, or `"alerts"`.
3. **Keep placeholders intact**:
   - In `"app"`: keep `%1$s` and `%1$d` untouched.
   - In `"alerts"`: keep `{home}`, `{room}`, `{ai_confidence}`, `{ai_reason}`, and `{down_duration_minutes}` untouched.
4. **Culture-First Transcreation (Never Translate Literally)**: Different languages represent different cultures — adapt wording naturally instead of word-for-word translation.
   - Keep the tone **warm, calm, dignified, and everyday** (no engineering jargon like `Fail-Open`, `ONNX`, `XNNPACK`, `Sandbox`, or `local model`).
   - In **English**, avoid clinical or patronizing words like **`Care`**, **`Caregiver`**, **`Guardian`**, or **`Guarding`** — use **`Companion`**, **`Family`**, **`Active`**, and **`Mipo`**. Do not restrict the clock to **`Bedside`** (use **`Companion Clock`** / **`Clock`**).
   - Chinese companion name: **`毛毛`**; English companion name: **`Mipo`**. The client currently maintains `en` and `zh`; other languages can be added by copying `en.json`.
5. Click **Propose changes** to open a Pull Request!

## Adding a Brand-New Language

1. Copy `en.json` to `<bcp47-code>.json` (for example `de.json` or `vi.json`).
2. Update `_meta` (`code`, `native_name`, `english_name`, `dir`, `android_res_dir`).
3. Translate `"app"`, `"web"`, and `"alerts"`, then run:
   ```bash
   python3 openmipo/scripts/sync_locales.py
   ```
   (Maintainers or GitHub Actions CI can also run the sync step on your PR automatically.)
