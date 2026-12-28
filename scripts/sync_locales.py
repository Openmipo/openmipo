#!/usr/bin/env python3
"""
Mipo Home Cross-Platform Localization Sync & Validator (`openmipo/locales/`).

Single source of truth for:
  1. Android App strings (`android/app/src/main/res/<android_res_dir>/strings.xml`)
  2. Pure-Kotlin caregiver alert templates (`android/app/src/main/java/com/openmipo/hub/core/GeneratedAlertTemplates.kt`)
  3. LAN Web Admin (`web-admin/locales/<lang>.json` bundled at Gradle build time)
  4. Future iOS / iPadOS builds

Usage:
  python3 openmipo/scripts/sync_locales.py          # Validate + regenerate Android XML & Kotlin
  python3 openmipo/scripts/sync_locales.py --check  # CI mode: validate + fail if generated files differ
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOCALES_DIR = ROOT / "locales"
ANDROID_RES_DIR = ROOT / "android" / "app" / "src" / "main" / "res"
ALERT_KT_PATH = (
    ROOT
    / "android"
    / "app"
    / "src"
    / "main"
    / "java"
    / "com"
    / "openmipo"
    / "hub"
    / "core"
    / "GeneratedAlertTemplates.kt"
)

PRINTF_RE = re.compile(r"%\d+\$[sd]|%[sd]")
BRACE_RE = re.compile(r"\{[a-zA-Z0-9_]+\}")

# Forbidden copy in user-facing UI & alerts (brand mental model + copy hygiene)
FORBIDDEN_ALERTS_SUBSTRINGS = [
    "fail-open",
    "failover",
    "byok",
    "onnx",
    "xnnpack",
    "no aws",
    "zero aws",
    "openfallguard",
    "local model",
    "本地模型",
    "米宝",
    "米波",
]
FORBIDDEN_UI_SUBSTRINGS = [
    "no aws",
    "zero aws",
    "openfallguard",
    "local model",
    "本地模型",
    "米宝",
    "米波",
]
# English cultural localization guard: avoid clinical/patronizing terms & "bedside"/"sandbox"
FORBIDDEN_EN_WORDS_RE = re.compile(
    r"\b(care|caregiver|caregivers|guardian|guardians|guarding|bedside|sandbox)\b",
    re.IGNORECASE,
)

ALERT_FIELDS = [
    "fallConfirmedTitle",
    "fallConfirmedBody",
    "fallProlongedOverrideTitle",
    "fallProlongedOverrideBody",
    "fallFailOpenTitle",
    "fallFailOpenBody",
    "fallDirectTitle",
    "fallDirectBody",
    "manualSosTitle",
    "manualSosBody",
]


def xml_escape_android(text: str) -> str:
    """Escape a UTF-8 string cleanly for Android strings.xml."""
    s = (
        text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace('"', '\\"')
        .replace("'", "\\'")
        .replace("\n", "\\n")
    )
    if s.startswith("?") or s.startswith("@"):
        s = "\\" + s
    return s


def kt_escape(text: str) -> str:
    """Escape a string literal cleanly for Kotlin double-quoted strings."""
    return (
        text.replace("\\", "\\\\")
        .replace('"', '\\"')
        .replace("$", "\\$")
        .replace("\n", "\\n")
    )


def render_strings_xml(lang_code: str, app_map: dict[str, str], ordered_keys: list[str], en_app: dict[str, str]) -> str:
    lines = [
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>",
        f"<!-- AUTO-GENERATED from openmipo/locales/{lang_code}.json by scripts/sync_locales.py — edit the JSON file instead! -->",
        "<resources>",
    ]
    for key in ordered_keys:
        val = app_map.get(key, en_app[key])
        lines.append(f'    <string name="{key}">{xml_escape_android(val)}</string>')
    lines.append("</resources>")
    return "\n".join(lines) + "\n"


def render_generated_alert_templates_kt(locales: dict[str, dict]) -> str:
    # Deterministic ordering: en first, then remaining codes sorted
    codes = sorted(locales.keys(), key=lambda c: ("" if c == "en" else c))
    lines = [
        "package com.openmipo.hub.core",
        "",
        "/**",
        " * AUTO-GENERATED from `openmipo/locales/` JSON files by `openmipo/scripts/sync_locales.py`.",
        " * Do NOT edit directly — update the JSON files under `openmipo/locales/` and re-run the sync script.",
        " * Strictly pure Kotlin (zero `android.*` imports).",
        " */",
        "internal object GeneratedAlertTemplates {",
        "",
        f"    val supportedLanguages: List<String> = listOf({', '.join('\"' + c + '\"' for c in codes)})",
        "",
        "    fun forNormalizedLanguage(code: String): AlertCopyTemplates = when (code) {",
    ]
    for code in codes:
        if code == "en":
            continue
        alerts = locales[code]["alerts"]
        lines.append(f'        "{code}" -> AlertCopyTemplates(')
        for field in ALERT_FIELDS:
            lines.append(f'            {field} = "{kt_escape(alerts[field])}",')
        lines.append("        )")

    en_alerts = locales["en"]["alerts"]
    lines.append("        else -> AlertCopyTemplates(")
    for field in ALERT_FIELDS:
        lines.append(f'            {field} = "{kt_escape(en_alerts[field])}",')
    lines.append("        )")
    lines.append("    }")
    lines.append("}")
    return "\n".join(lines) + "\n"


def validate_locales(locales: dict[str, dict]) -> list[str]:
    errors: list[str] = []
    if "en" not in locales:
        return ["Missing required source locale openmipo/locales/en.json"]

    en = locales["en"]
    en_app: dict[str, str] = en["app"]
    en_web: dict[str, str] = en["web"]
    en_alerts: dict[str, str] = en["alerts"]

    for code, data in sorted(locales.items()):
        meta = data.get("_meta", {})
        if meta.get("code") != code:
            errors.append(f"[{code}] _meta.code must equal filename stem '{code}'")
        if meta.get("dir") not in ("ltr", "rtl"):
            errors.append(f"[{code}] _meta.dir must be 'ltr' or 'rtl'")
        if not meta.get("android_res_dir"):
            errors.append(f"[{code}] missing _meta.android_res_dir")

        for section_name, en_section in (("app", en_app), ("web", en_web), ("alerts", en_alerts)):
            sec = data.get(section_name)
            if not isinstance(sec, dict):
                errors.append(f"[{code}] missing object section '{section_name}'")
                continue
            missing = [k for k in en_section if k not in sec or not str(sec[k]).strip()]
            if missing:
                errors.append(f"[{code}.{section_name}] missing/empty keys: {', '.join(missing[:8])}")
            for k, en_val in en_section.items():
                val = sec.get(k, "")
                if not isinstance(val, str):
                    errors.append(f"[{code}.{section_name}.{k}] value must be a string")
                    continue
                low = val.lower()
                banned = FORBIDDEN_ALERTS_SUBSTRINGS if section_name == "alerts" else FORBIDDEN_UI_SUBSTRINGS
                for bad in banned:
                    if bad in low:
                        errors.append(f"[{code}.{section_name}.{k}] contains forbidden term '{bad}'")
                if code == "en":
                    m = FORBIDDEN_EN_WORDS_RE.search(val)
                    if m:
                        errors.append(
                            f"[en.{section_name}.{k}] violates English cultural copy rule (found '{m.group(0)}' — use Companion / Family / Active / Clock)"
                        )
                if section_name == "app":
                    if sorted(PRINTF_RE.findall(en_val)) != sorted(PRINTF_RE.findall(val)):
                        errors.append(
                            f"[{code}.app.{k}] printf placeholders mismatch: expected {PRINTF_RE.findall(en_val)}, got {PRINTF_RE.findall(val)}"
                        )
                elif section_name == "alerts":
                    if sorted(BRACE_RE.findall(en_val)) != sorted(BRACE_RE.findall(val)):
                        errors.append(
                            f"[{code}.alerts.{k}] brace placeholders mismatch: expected {BRACE_RE.findall(en_val)}, got {BRACE_RE.findall(val)}"
                        )
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description="Validate and sync openmipo/locales/*.json")
    parser.add_argument("--check", action="store_true", help="Check only; exit non-zero if out of sync")
    args = parser.parse_args()

    json_files = sorted(LOCALES_DIR.glob("*.json"))
    if not json_files:
        print(f"ERROR: no locale JSON files found under {LOCALES_DIR}", file=sys.stderr)
        return 1

    locales: dict[str, dict] = {}
    for jf in json_files:
        try:
            locales[jf.stem] = json.loads(jf.read_text(encoding="utf-8"))
        except Exception as exc:
            print(f"ERROR: invalid JSON in {jf}: {exc}", file=sys.stderr)
            return 1

    errors = validate_locales(locales)
    if errors:
        print(f"LOCALE VALIDATION FAILED ({len(errors)} issue(s)):", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    en_app: dict[str, str] = locales["en"]["app"]
    ordered_app_keys = list(en_app.keys())
    dirty_files: list[Path] = []

    # 1. Generate Android strings.xml for each locale
    for code, data in sorted(locales.items()):
        res_dir_name = data["_meta"]["android_res_dir"]
        target = ANDROID_RES_DIR / res_dir_name / "strings.xml"
        rendered = render_strings_xml(code, data["app"], ordered_app_keys, en_app)
        current = target.read_text(encoding="utf-8") if target.exists() else None
        if current != rendered:
            dirty_files.append(target)
            if not args.check:
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(rendered, encoding="utf-8")

    # 2. Generate pure-Kotlin GeneratedAlertTemplates.kt
    kt_rendered = render_generated_alert_templates_kt(locales)
    kt_current = ALERT_KT_PATH.read_text(encoding="utf-8") if ALERT_KT_PATH.exists() else None
    if kt_current != kt_rendered:
        dirty_files.append(ALERT_KT_PATH)
        if not args.check:
            ALERT_KT_PATH.parent.mkdir(parents=True, exist_ok=True)
            ALERT_KT_PATH.write_text(kt_rendered, encoding="utf-8")

    if args.check and dirty_files:
        print("ERROR: generated locale artifacts are out of sync with openmipo/locales/*.json:", file=sys.stderr)
        for p in dirty_files:
            print(f"  - {p.relative_to(ROOT)}", file=sys.stderr)
        print("Run: python3 openmipo/scripts/sync_locales.py", file=sys.stderr)
        return 1

    action = "Verified" if args.check else "Synced"
    print(
        f"{action} {len(locales)} locale(s) "
        f"({', '.join(sorted(locales.keys()))}) — "
        f"{len(ordered_app_keys)} app keys, {len(locales['en']['web'])} web keys, {len(ALERT_FIELDS)} alert keys."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
