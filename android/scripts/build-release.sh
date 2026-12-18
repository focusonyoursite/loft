#!/usr/bin/env bash
set -euo pipefail

ANDROID_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEFAULT_JAVA_HOME="${HOME}/.local/share/rea/java/temurin-21.0.13+9"
DEFAULT_ANDROID_HOME="${HOME}/Android/Sdk"

if [[ -z "${JAVA_HOME:-}" && -d "$DEFAULT_JAVA_HOME" ]]; then
  export JAVA_HOME="$DEFAULT_JAVA_HOME"
fi
if [[ -n "${JAVA_HOME:-}" && -d "${JAVA_HOME}/bin" ]]; then
  export PATH="${JAVA_HOME}/bin:${PATH}"
fi

if [[ -z "${ANDROID_HOME:-}" ]]; then
  if [[ -n "${ANDROID_SDK_ROOT:-}" ]]; then
    export ANDROID_HOME="$ANDROID_SDK_ROOT"
  elif [[ -d "$DEFAULT_ANDROID_HOME" ]]; then
    export ANDROID_HOME="$DEFAULT_ANDROID_HOME"
  fi
fi
if [[ -n "${ANDROID_HOME:-}" ]]; then
  export ANDROID_SDK_ROOT="$ANDROID_HOME"
fi

if [[ ! -x "$ANDROID_DIR/gradlew" ]]; then
  chmod +x "$ANDROID_DIR/gradlew"
fi

VERSION_NAME="$(
  sed -nE 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' \
    "$ANDROID_DIR/app/build.gradle.kts" | head -n 1
)"
if [[ -z "$VERSION_NAME" ]]; then
  echo "Error: Could not determine versionName from android/app/build.gradle.kts" >&2
  exit 1
fi

RELEASE_OUT_DIR="$ANDROID_DIR/app/build/outputs/apk/release"
rm -f "$RELEASE_OUT_DIR/"*.apk

(
  cd "$ANDROID_DIR"
  ./gradlew testDebugUnitTest assembleRelease
)

if [[ -f "$RELEASE_OUT_DIR/app-release.apk" ]]; then
  SOURCE_APK="$RELEASE_OUT_DIR/app-release.apk"
  SIGN_STATUS="signed"
elif [[ -f "$RELEASE_OUT_DIR/app-release-unsigned.apk" ]]; then
  SOURCE_APK="$RELEASE_OUT_DIR/app-release-unsigned.apk"
  SIGN_STATUS="unsigned"
else
  echo "Error: No release APK found in $RELEASE_OUT_DIR" >&2
  exit 1
fi

DIST_DIR="$ANDROID_DIR/dist"
mkdir -p "$DIST_DIR"
rm -f "$DIST_DIR"/loft-android-*.apk "$DIST_DIR/SHA256SUMS.txt"

OUT_APK_NAME="loft-android-${VERSION_NAME}-${SIGN_STATUS}.apk"
OUT_APK_PATH="$DIST_DIR/$OUT_APK_NAME"
cp "$SOURCE_APK" "$OUT_APK_PATH"

(
  cd "$DIST_DIR"
  sha256sum "$OUT_APK_NAME" > SHA256SUMS.txt
  sha256sum -c SHA256SUMS.txt >/dev/null
)

APK_SIZE="$(du -h "$OUT_APK_PATH" | cut -f1)"
CHECKSUM_LINE="$(cat "$DIST_DIR/SHA256SUMS.txt")"

echo ""
echo "Loft Android release build complete"
echo "  Version : ${VERSION_NAME}"
echo "  Signing : ${SIGN_STATUS}"
echo "  APK     : ${OUT_APK_PATH} (${APK_SIZE})"
echo "  SHA-256 : ${CHECKSUM_LINE}"
echo "  Sums    : ${DIST_DIR}/SHA256SUMS.txt"
