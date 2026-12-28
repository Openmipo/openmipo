# Mipo Shared Configuration (`openmipo/config/`)

**English** | [中文](README.zh-CN.md)

Cross-platform single source of truth for Mipo Home's declarative detection rules and Cloud AI vision verification prompt. Shared across **Android** (`openmipo/android/`), future **iOS** (`openmipo/ios/`), and **Cloud SaaS** (`openmipo-saas/`).

## Layout

- `rules/mipo_rules.yaml`: YOLO26n-pose model specification, pose & fall thresholds, prolonged-down safety override, and token budgets.
- `prompts/verify_system.txt`: Cloud AI vision verification System Prompt (keeps `"reason"` first in JSON output so objective observation guides `"is_fall"`).

## Runtime Overrides

Both files are bundled into app assets at build time (`bundleSharedConfig` in Gradle; Xcode Copy Resources phase on iOS) and can be edited live without rebuilding from the LAN Web Admin **Maintenance & Advanced** tab (`filesDir/config/`).
