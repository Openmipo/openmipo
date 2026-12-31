#!/usr/bin/env python3
"""Automated static quality gate for OpenMipo Android Hub (safety, hardware-first, truthfulness, copy hygiene)."""

from __future__ import annotations

import re
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
ANDROID_ROOT = REPO_ROOT / "android"
SRC_MAIN = ANDROID_ROOT / "app/src/main"
JAVA_ROOT = SRC_MAIN / "java/com/openmipo/hub"

FAILS: list[str] = []
WARNS: list[str] = []
PASSES: list[str] = []


def check_core_purity() -> None:
    core_dir = JAVA_ROOT / "core"
    bad: list[str] = []
    for kt in sorted(core_dir.rglob("*.kt")):
        for idx, line in enumerate(kt.read_text(encoding="utf-8").splitlines(), 1):
            if line.strip().startswith("import android."):
                bad.append(f"{kt.relative_to(ANDROID_ROOT)}:{idx}: {line.strip()}")
    if bad:
        FAILS.append("Core purity violated (android.* import in core/):\n  " + "\n  ".join(bad))
    else:
        PASSES.append("Core purity: 0 android.* imports in com/openmipo/hub/core/.")


def check_user_copy_hygiene() -> None:
    patterns = [
        re.compile(r"\bno aws\b", re.IGNORECASE),
        re.compile(r"\bzero aws\b", re.IGNORECASE),
        re.compile(r"openfallguard", re.IGNORECASE),
    ]
    targets = list((JAVA_ROOT / "ui").rglob("*.kt")) + list((SRC_MAIN / "res/values").rglob("*.xml"))
    hits: list[str] = []
    for path in sorted(targets):
        for idx, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            for pat in patterns:
                if pat.search(line):
                    hits.append(f"{path.relative_to(ANDROID_ROOT)}:{idx}: {line.strip()}")
    if hits:
        FAILS.append("User-facing copy hygiene violated (legacy/AWS reference found):\n  " + "\n  ".join(hits))
    else:
        PASSES.append("Copy hygiene: 0 legacy/No-AWS/Zero-AWS strings in UI or res/values.")


def check_execution_provider_truthfulness() -> None:
    claims_xnnpack: list[str] = []
    for kt in sorted(JAVA_ROOT.rglob("*.kt")):
        text = kt.read_text(encoding="utf-8")
        if "XNNPACK" in text:
            claims_xnnpack.append(str(kt.relative_to(ANDROID_ROOT)))

    detector_path = JAVA_ROOT / "vision/OnnxPersonDetector.kt"
    detector_text = detector_path.read_text(encoding="utf-8") if detector_path.exists() else ""
    calls_add_xnnpack = "addXnnpack(" in detector_text

    if claims_xnnpack and not calls_add_xnnpack:
        FAILS.append(
            "Truthful telemetry violated: UI/logs claim XNNPACK "
            f"({', '.join(claims_xnnpack)}) but OnnxPersonDetector.kt never calls addXnnpack(...)."
        )
    elif calls_add_xnnpack:
        PASSES.append("Execution provider: addXnnpack(...) is explicitly called in OnnxPersonDetector.kt.")
    else:
        WARNS.append("Execution provider: XNNPACK not enabled or referenced yet.")


def check_hardware_first_codec() -> None:
    rtsp_path = JAVA_ROOT / "vision/Media3RtspSource.kt"
    if not rtsp_path.exists():
        WARNS.append("Hardware-first codec: Media3RtspSource.kt not found.")
        return
    text = rtsp_path.read_text(encoding="utf-8")
    has_sw_sort = "if (info.softwareOnly) 0 else 1" in text
    is_gated_fallback = "if (useSoftwareDecoderFallback)" in text and "Log.w(" in text
    if has_sw_sort and not is_gated_fallback:
        FAILS.append(
            "Hardware-first codec violated: Media3RtspSource.kt unconditionally prioritizes "
            "softwareOnly decoders instead of hardware-first with per-device fallback."
        )
    else:
        PASSES.append("Hardware-first codec: Hardware-first default with logged per-device software fallback.")


def check_large_bitmap_guard() -> None:
    tester_path = JAVA_ROOT / "vision/OfflineMediaTester.kt"
    if not tester_path.exists():
        WARNS.append("Large-bitmap guard: OfflineMediaTester.kt not found.")
        return
    text = tester_path.read_text(encoding="utf-8")
    if "BitmapFactory.decodeStream" in text and "inSampleSize" not in text:
        FAILS.append(
            "Large-bitmap crash risk: OfflineMediaTester.kt calls BitmapFactory.decodeStream "
            "without two-pass inJustDecodeBounds / inSampleSize downsampling."
        )
    else:
        PASSES.append("Large-bitmap guard: Gallery image decoding safely downsamples via inSampleSize.")


def check_image_close_in_finally() -> None:
    vision_dir = JAVA_ROOT / "vision"
    missing: list[str] = []
    for name in ("CameraXFrameSource.kt", "Media3RtspSource.kt"):
        path = vision_dir / name
        if not path.exists():
            continue
        text = path.read_text(encoding="utf-8")
        if "finally" not in text or ".close()" not in text:
            missing.append(name)
    if missing:
        FAILS.append(f"Resource leak risk: missing finally {{ .close() }} in {', '.join(missing)}.")
    else:
        PASSES.append("Resource cleanup: finally { .close() } present in CameraXFrameSource & Media3RtspSource.")


def check_hot_path_luma_gate() -> None:
    service_path = JAVA_ROOT / "service/EdgeWatcherService.kt"
    cam_path = JAVA_ROOT / "vision/CameraXFrameSource.kt"
    if not service_path.exists() or not cam_path.exists():
        return
    cam_text = cam_path.read_text(encoding="utf-8")
    if "FrameDiffGate" not in cam_text and "shouldSkip" not in cam_text:
        WARNS.append(
            "Hot-path optimization: CameraXFrameSource still decodes YUV->RGB + rotates before FrameDiffGate "
            "(expect elevated CPU & GC churn until Y-plane pre-gating is implemented)."
        )
    else:
        PASSES.append("Hot-path optimization: Luma-first gating detected before full RGB decode.")


def check_ui_layer_decoupling() -> None:
    """Enforce clean UI boundary so UI changes/PRs cannot accidentally break core/alert/storage/vision logic."""
    ui_dir = JAVA_ROOT / "ui"
    if not ui_dir.exists():
        return

    forbidden_import = re.compile(
        r"^\s*import\s+com\.openmipo\.hub\.(alert|cloud|storage|server|vision)\."
    )
    # MainActivity.kt is the Android Activity host/bridge; all Compose UI screens/components
    # must route backend/vision/storage/server access through HubAppController / PreviewVisionController.
    bridge_allowed = {"MainActivity.kt"}
    legacy_warn_allowlist: set[str] = set()

    hard_violations: list[str] = []
    legacy_warnings: list[str] = []
    for kt in sorted(ui_dir.rglob("*.kt")):
        rel = kt.relative_to(ANDROID_ROOT)
        name = kt.name
        if name in bridge_allowed and kt.parent == ui_dir:
            continue
        in_strict_subpkg = kt.parent.name in {"screens", "components", "theme"}
        for idx, line in enumerate(kt.read_text(encoding="utf-8").splitlines(), 1):
            if forbidden_import.match(line):
                entry = f"{rel}:{idx}: {line.strip()}"
                if in_strict_subpkg or name not in legacy_warn_allowlist:
                    hard_violations.append(entry)
                else:
                    legacy_warnings.append(entry)

    if hard_violations:
        FAILS.append(
            "UI layer decoupling violated (forbidden non-UI import in UI screen/component):\n  "
            + "\n  ".join(hard_violations)
        )
    else:
        PASSES.append("UI decoupling: 0 forbidden backend/vision/storage imports in strict UI screens/components.")

    if legacy_warnings:
        WARNS.append(
            f"UI decoupling debt ({len(legacy_warnings)} legacy direct imports in grandfathered UI files — "
            "migrate to thin controller/vision session, do not add new ones):\n  "
            + "\n  ".join(legacy_warnings)
        )


def check_single_source_of_truth_fall_detection() -> None:
    """Forbid duplicate/hardcoded fall classification (aspectRatio checks or hasHorizontalPerson) outside MultiCueFallDetector."""
    allowed_files = {
        "core/MultiCueFallDetector.kt",
        "core/YoloOnnxParser.kt",
    }
    forbidden_patterns = [
        ("direct hasHorizontalPerson call", re.compile(r"\bhasHorizontalPerson\s*\(")),
        ("hardcoded aspectRatio threshold comparison", re.compile(r"\.aspectRatio\s*[<>]=?")),
    ]
    violations: list[str] = []
    for kt in sorted(JAVA_ROOT.rglob("*.kt")):
        rel_pkg = str(kt.relative_to(JAVA_ROOT)).replace("\\", "/")
        if rel_pkg in allowed_files:
            continue
        for idx, line in enumerate(kt.read_text(encoding="utf-8").splitlines(), 1):
            stripped = line.strip()
            if stripped.startswith("//") or stripped.startswith("*"):
                continue
            for label, pat in forbidden_patterns:
                if pat.search(line):
                    violations.append(f"{kt.relative_to(ANDROID_ROOT)}:{idx} ({label}): {stripped}")
    if violations:
        FAILS.append(
            "Single Source of Truth violated — only MultiCueFallDetector may classify fall candidates "
            "(UI overlays, Web Admin renderers, and testers must consume MultiCueOutcome):\n  "
            + "\n  ".join(violations)
        )
    else:
        PASSES.append("Fall SSOT: 0 duplicate aspectRatio/hasHorizontalPerson heuristics outside MultiCueFallDetector.")


def check_observability_logs() -> None:
    detector_path = JAVA_ROOT / "vision/OnnxPersonDetector.kt"
    service_path = JAVA_ROOT / "service/EdgeWatcherService.kt"
    has_log = any(
        p.exists() and "Log.i(" in p.read_text(encoding="utf-8")
        for p in (detector_path, service_path)
    )
    if not has_log:
        WARNS.append("Observability: Add sanitized Log.i(\"OpenMipo\", ...) telemetry for EP, benchmark ms, and FPS.")
    else:
        PASSES.append("Observability: Sanitized Log.i telemetry present.")


def main() -> int:
    check_core_purity()
    check_single_source_of_truth_fall_detection()
    check_ui_layer_decoupling()
    check_user_copy_hygiene()
    check_execution_provider_truthfulness()
    check_hardware_first_codec()
    check_large_bitmap_guard()
    check_image_close_in_finally()
    check_hot_path_luma_gate()
    check_observability_logs()

    print("=== OpenMipo Android Quality Gate ===")
    for msg in PASSES:
        print(f"[PASS] {msg}")
    for msg in WARNS:
        print(f"[WARN] {msg}")
    for msg in FAILS:
        print(f"[FAIL] {msg}")
    print(f"Summary: {len(PASSES)} pass, {len(WARNS)} warn, {len(FAILS)} fail")
    return 1 if FAILS else 0


if __name__ == "__main__":
    sys.exit(main())
