#!/usr/bin/env bash
# Convenience local build helper for OpenMipo Android Hub (uses $MIPO_TOOLCHAIN_DIR,
# ~/openmipo-toolchain, or workspace .toolchain if present).
# Usage:
#   ./build-local.sh                           # runs unit tests + builds Debug APK
#   ./build-local.sh :app:testDebugUnitTest    # runs fast offline JVM unit tests only
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [ -n "${MIPO_TOOLCHAIN_DIR:-}" ]; then
  TOOLCHAIN_DIR="$MIPO_TOOLCHAIN_DIR"
elif [ -d "${HOME:-/nonexistent}/openmipo-toolchain" ]; then
  TOOLCHAIN_DIR="${HOME}/openmipo-toolchain"
else
  TOOLCHAIN_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)/.toolchain"
fi

if [ ! -w "${HOME:-/nonexistent}" ] && [ -d "$TOOLCHAIN_DIR" ]; then
  mkdir -p "$TOOLCHAIN_DIR/home"
  export HOME="$TOOLCHAIN_DIR/home"
fi

if [ -d "$TOOLCHAIN_DIR" ] && [ ! -w "${HOME:-/nonexistent}/.android" ]; then
  mkdir -p "$TOOLCHAIN_DIR/android-home"
  export ANDROID_USER_HOME="$TOOLCHAIN_DIR/android-home"
fi

if [ -z "${JAVA_HOME:-}" ] && [ -d "$TOOLCHAIN_DIR/jdk" ]; then
  export JAVA_HOME="$TOOLCHAIN_DIR/jdk"
fi

if [ -z "${ANDROID_SDK_ROOT:-}" ] && [ -d "$TOOLCHAIN_DIR/android-sdk" ]; then
  export ANDROID_SDK_ROOT="$TOOLCHAIN_DIR/android-sdk"
  export ANDROID_HOME="$ANDROID_SDK_ROOT"
fi

if [ -z "${GRADLE_USER_HOME:-}" ] && [ -d "$TOOLCHAIN_DIR/gradle-home" ]; then
  export GRADLE_USER_HOME="$TOOLCHAIN_DIR/gradle-home"
fi

if [ $# -eq 0 ]; then
  set -- :app:testDebugUnitTest :app:assembleDebug
fi

if [ -x "$TOOLCHAIN_DIR/gradle-dist/gradle-8.11.1/bin/gradle" ]; then
  exec "$TOOLCHAIN_DIR/gradle-dist/gradle-8.11.1/bin/gradle" -p "$SCRIPT_DIR" "$@"
fi

exec "$SCRIPT_DIR/gradlew" -p "$SCRIPT_DIR" "$@"
