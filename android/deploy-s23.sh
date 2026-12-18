#!/usr/bin/env bash
set -euo pipefail

# One-command WSL2 -> Galaxy S23 Ultra deploy & verification script for Loft Android.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_ID="app.loft.android"
MAIN_ACTIVITY="${APP_ID}/.MainActivity"
ACCESSIBILITY_COMPONENT="${APP_ID}/${APP_ID}.service.LoftAccessibilityService"

NO_BUILD=0
RELEASE_MODE=0
FORCE_LAUNCH=0
SCREENSHOT_PATH=""
TARGET_SERIAL=""
TEMP_WIN_APK=""

usage() {
  cat <<'EOF'
Usage: ./deploy-s23.sh [options]

Options:
  --no-build           Skip Gradle build and install the existing APK
  --release            Build/install release APK from android/dist/
  --screenshot <path>  Capture a PNG verification screenshot after install
  --launch             Explicitly start MainActivity after install
  --serial <id>        Use a specific ADB serial instead of auto-detecting
  -h, --help           Show this help message
EOF
}

cleanup() {
  if [[ -n "$TEMP_WIN_APK" && -f "$TEMP_WIN_APK" ]]; then
    rm -f "$TEMP_WIN_APK" || true
  fi
}
trap cleanup EXIT

while [[ $# -gt 0 ]]; do
  case "$1" in
    --no-build)
      NO_BUILD=1
      shift
      ;;
    --release)
      RELEASE_MODE=1
      shift
      ;;
    --launch)
      FORCE_LAUNCH=1
      shift
      ;;
    --screenshot)
      if [[ $# -lt 2 || -z "$2" ]]; then
        echo "Error: --screenshot requires a file path." >&2
        exit 2
      fi
      SCREENSHOT_PATH="$2"
      shift 2
      ;;
    --serial)
      if [[ $# -lt 2 || -z "$2" ]]; then
        echo "Error: --serial requires an ADB serial." >&2
        exit 2
      fi
      TARGET_SERIAL="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Error: unknown option '$1'" >&2
      usage >&2
      exit 2
      ;;
  esac
done

# Configure safe JAVA_HOME / ANDROID_HOME defaults when unset.
if [[ -z "${JAVA_HOME:-}" && -d "${HOME}/.local/share/rea/java/temurin-21.0.13+9" ]]; then
  export JAVA_HOME="${HOME}/.local/share/rea/java/temurin-21.0.13+9"
fi
if [[ -z "${ANDROID_HOME:-}" && -d "${HOME}/Android/Sdk" ]]; then
  export ANDROID_HOME="${HOME}/Android/Sdk"
fi

find_adb() {
  if [[ -n "${ADB_BIN:-}" && -x "${ADB_BIN}" ]]; then
    printf '%s\n' "${ADB_BIN}"
    return 0
  fi

  local candidate
  if candidate="$(command -v adb.exe 2>/dev/null || true)" && [[ -n "$candidate" && -x "$candidate" ]]; then
    printf '%s\n' "$candidate"
    return 0
  fi

  if [[ -x "/mnt/c/platform-tools/adb.exe" ]]; then
    printf '%s\n' "/mnt/c/platform-tools/adb.exe"
    return 0
  fi

  shopt -s nullglob
  local globs=(
    /mnt/c/Users/*/AppData/Local/Microsoft/WinGet/Packages/Google.PlatformTools*/platform-tools/adb.exe
    /mnt/c/Users/*/AppData/Local/Android/Sdk/platform-tools/adb.exe
  )
  shopt -u nullglob
  for candidate in "${globs[@]}"; do
    if [[ -x "$candidate" ]]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done

  if [[ -n "${ANDROID_HOME:-}" && -x "${ANDROID_HOME}/platform-tools/adb" ]]; then
    printf '%s\n' "${ANDROID_HOME}/platform-tools/adb"
    return 0
  fi

  if candidate="$(command -v adb 2>/dev/null || true)" && [[ -n "$candidate" && -x "$candidate" ]]; then
    printf '%s\n' "$candidate"
    return 0
  fi

  return 1
}

select_authorized_device() {
  local devices_output="$1"
  local s23_serial any_serial

  s23_serial="$(printf '%s\n' "$devices_output" | tr -d '\r' | awk '$2=="device" && ($0 ~ /SM_S918B|dm3q/) {print $1; exit}')"
  if [[ -n "$s23_serial" ]]; then
    printf '%s\n' "$s23_serial"
    return 0
  fi

  any_serial="$(printf '%s\n' "$devices_output" | tr -d '\r' | awk '$2=="device" {print $1; exit}')"
  if [[ -n "$any_serial" ]]; then
    printf '%s\n' "$any_serial"
    return 0
  fi

  return 1
}

detect_device() {
  local adb_bin="$1"
  if [[ -n "$TARGET_SERIAL" ]]; then
    printf '%s\n' "$TARGET_SERIAL"
    return 0
  fi

  local devices_out serial mdns_out addr
  devices_out="$(timeout 10 "$adb_bin" devices -l 2>&1 || true)"

  if serial="$(select_authorized_device "$devices_out")"; then
    printf '%s\n' "$serial"
    return 0
  fi

  if printf '%s\n' "$devices_out" | tr -d '\r' | awk '$2=="unauthorized" {found=1} END{exit !found}'; then
    echo "Error: device detected but unauthorized. Unlock your Galaxy S23 Ultra and accept the USB debugging RSA prompt." >&2
    return 1
  fi

  # Fall back to Wireless ADB mDNS discovery.
  mdns_out="$(timeout 10 "$adb_bin" mdns services 2>&1 || true)"
  addr="$(printf '%s\n' "$mdns_out" | tr -d '\r' | awk '/_adb-tls-connect\._tcp/ {print $3; exit}')"
  if [[ -n "$addr" ]]; then
    timeout 10 "$adb_bin" connect "$addr" >/dev/null 2>&1 || true
    devices_out="$(timeout 10 "$adb_bin" devices -l 2>&1 || true)"
    if serial="$(select_authorized_device "$devices_out")"; then
      printf '%s\n' "$serial"
      return 0
    fi
  fi

  echo "Error: no authorized Android device found via USB or Wireless ADB mDNS." >&2
  echo "Check USB cable/data mode, Developer Options -> USB Debugging, or Wireless Debugging." >&2
  return 1
}

resolve_windows_temp_dir() {
  local win_temp linux_temp
  if command -v cmd.exe >/dev/null 2>&1 && command -v wslpath >/dev/null 2>&1; then
    win_temp="$(timeout 5 cmd.exe /c echo %TEMP% 2>/dev/null | tr -d '\r\n' || true)"
    if [[ -n "$win_temp" && "$win_temp" != "%TEMP%" ]]; then
      linux_temp="$(wslpath -u "$win_temp" 2>/dev/null || true)"
      if [[ -n "$linux_temp" && -d "$linux_temp" && -w "$linux_temp" ]]; then
        printf '%s\n' "$linux_temp"
        return 0
      fi
    fi
  fi

  shopt -s nullglob
  local candidates=(/mnt/c/Users/*/AppData/Local/Temp /mnt/c/Windows/Temp)
  shopt -u nullglob
  local dir
  for dir in "${candidates[@]}"; do
    if [[ -d "$dir" && -w "$dir" ]]; then
      printf '%s\n' "$dir"
      return 0
    fi
  done

  return 1
}

resolve_apk_path() {
  if [[ "$RELEASE_MODE" -eq 0 ]]; then
    local debug_apk="${SCRIPT_DIR}/app/build/outputs/apk/debug/app-debug.apk"
    if [[ -f "$debug_apk" ]]; then
      printf '%s\n' "$debug_apk"
      return 0
    fi
    echo "Error: debug APK not found at ${debug_apk}" >&2
    return 1
  fi

  local signed_apk="" any_dist_apk=""
  if [[ -d "${SCRIPT_DIR}/dist" ]]; then
    signed_apk="$(ls -1t "${SCRIPT_DIR}"/dist/loft-android-*-signed.apk 2>/dev/null | head -n 1 || true)"
    if [[ -n "$signed_apk" && -f "$signed_apk" ]]; then
      printf '%s\n' "$signed_apk"
      return 0
    fi
    any_dist_apk="$(ls -1t "${SCRIPT_DIR}"/dist/loft-android-*.apk 2>/dev/null | head -n 1 || true)"
    if [[ -n "$any_dist_apk" && -f "$any_dist_apk" ]]; then
      printf '%s\n' "$any_dist_apk"
      return 0
    fi
  fi

  local gradle_release="${SCRIPT_DIR}/app/build/outputs/apk/release/app-release.apk"
  if [[ -f "$gradle_release" ]]; then
    printf '%s\n' "$gradle_release"
    return 0
  fi

  echo "Error: release APK not found in ${SCRIPT_DIR}/dist/ or app/build/outputs/apk/release/." >&2
  return 1
}

# 1. Build APK unless --no-build is specified.
if [[ "$NO_BUILD" -eq 0 ]]; then
  if [[ "$RELEASE_MODE" -eq 1 ]]; then
    if [[ -x "${SCRIPT_DIR}/scripts/build-release.sh" ]]; then
      echo "[1/4] Building release APK via scripts/build-release.sh..."
      "${SCRIPT_DIR}/scripts/build-release.sh"
    else
      echo "[1/4] Building release APK via ./gradlew assembleRelease..."
      (cd "$SCRIPT_DIR" && ./gradlew assembleRelease)
    fi
  else
    echo "[1/4] Building debug APK via ./gradlew assembleDebug..."
    (cd "$SCRIPT_DIR" && ./gradlew assembleDebug)
  fi
else
  echo "[1/4] Skipping Gradle build (--no-build)."
fi

APK_PATH="$(resolve_apk_path)"
if [[ "$RELEASE_MODE" -eq 1 && "$APK_PATH" == *"-unsigned.apk" ]]; then
  echo "Warning: ${APK_PATH} is unsigned; Android rejects installing unsigned APKs. Configure android/keystore.properties for a signed release install." >&2
fi
APK_SIZE="$(du -h "$APK_PATH" | awk '{print $1}')"

# 2. Locate ADB and connected Galaxy S23 Ultra.
ADB_EXEC="$(find_adb)" || {
  echo "Error: adb.exe / adb not found. Install Android Platform Tools or set ADB_BIN." >&2
  exit 1
}

SERIAL="$(detect_device "$ADB_EXEC")"
MODEL="$(timeout 10 "$ADB_EXEC" -s "$SERIAL" shell getprop ro.product.model 2>/dev/null | tr -d '\r\n' || echo "unknown")"
ANDROID_REL="$(timeout 10 "$ADB_EXEC" -s "$SERIAL" shell getprop ro.build.version.release 2>/dev/null | tr -d '\r\n' || echo "?")"
ANDROID_SDK="$(timeout 10 "$ADB_EXEC" -s "$SERIAL" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r\n' || echo "?")"

echo "[2/4] Target device: ${MODEL} (Android ${ANDROID_REL} / SDK ${ANDROID_SDK}) via ${SERIAL}"

# 3. Copy APK to Windows temp when invoking Windows adb.exe from WSL2, then install.
INSTALL_ARG="$APK_PATH"
if [[ "$ADB_EXEC" == *.exe ]]; then
  WIN_TEMP_LINUX="$(resolve_windows_temp_dir)" || {
    echo "Error: could not locate a writable Windows temp directory for adb.exe." >&2
    exit 1
  }
  TEMP_WIN_APK="${WIN_TEMP_LINUX}/loft-deploy-$$.apk"
  cp -f "$APK_PATH" "$TEMP_WIN_APK"
  INSTALL_ARG="$(wslpath -w "$TEMP_WIN_APK")"
fi

echo "[3/4] Installing $(basename "$APK_PATH") (${APK_SIZE})..."
timeout 10 "$ADB_EXEC" -s "$SERIAL" logcat -c >/dev/null 2>&1 || true
timeout 45 "$ADB_EXEC" -s "$SERIAL" install -r "$INSTALL_ARG"

# Allow AccessibilityService time to rebind automatically after package update.
ENABLED_A11Y="$(timeout 10 "$ADB_EXEC" -s "$SERIAL" shell settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r\n' || true)"
A11Y_ENABLED=0
if [[ "$ENABLED_A11Y" == *"${ACCESSIBILITY_COMPONENT}"* ]]; then
  A11Y_ENABLED=1
fi

if [[ "$FORCE_LAUNCH" -eq 1 || "$A11Y_ENABLED" -eq 0 ]]; then
  timeout 10 "$ADB_EXEC" -s "$SERIAL" shell am start -W -n "$MAIN_ACTIVITY" >/dev/null
  sleep 1
fi

# 4. Verify process health, overlay window (polling briefly for AccessibilityService rebind), and 0 crashes.
OVERLAY_STATUS="inactive"
POLL_MAX=1
if [[ "$A11Y_ENABLED" -eq 1 ]]; then
  POLL_MAX=6
fi
for ((attempt=1; attempt<=POLL_MAX; attempt++)); do
  WINDOWS_DUMP="$(timeout 10 "$ADB_EXEC" -s "$SERIAL" shell "dumpsys window windows | grep -E 'ty=ACCESSIBILITY_OVERLAY|app\.loft\.android'" 2>/dev/null | tr -d '\r' || true)"
  if [[ "$WINDOWS_DUMP" == *"ty=ACCESSIBILITY_OVERLAY"* && "$WINDOWS_DUMP" == *"$APP_ID"* ]]; then
    OVERLAY_STATUS="active"
    break
  fi
  if [[ "$attempt" -lt "$POLL_MAX" ]]; then
    sleep 1
  fi
done
PID="$(timeout 10 "$ADB_EXEC" -s "$SERIAL" shell pidof "$APP_ID" 2>/dev/null | tr -d '\r\n' || true)"

CRASH_LOG="$(timeout 10 "$ADB_EXEC" -s "$SERIAL" logcat -d -b crash 2>/dev/null | tr -d '\r' || true)"
if [[ "$CRASH_LOG" == *"$APP_ID"* ]]; then
  echo "Error: crash detected for ${APP_ID} in logcat -b crash:" >&2
  printf '%s\n' "$CRASH_LOG" | tail -n 30 >&2
  exit 1
fi

if [[ -n "$SCREENSHOT_PATH" ]]; then
  WAKE_STATE="$(timeout 10 "$ADB_EXEC" -s "$SERIAL" shell "dumpsys power | grep -m1 'mWakefulness='" 2>/dev/null | tr -d '\r\n' || true)"
  LOCK_STATE="$(timeout 10 "$ADB_EXEC" -s "$SERIAL" shell "dumpsys window policy | grep -m1 'showing='" 2>/dev/null | tr -d '\r\n' || true)"
  if [[ "$WAKE_STATE" == *"Dreaming"* && "$LOCK_STATE" == *"showing=false"* ]]; then
    timeout 10 "$ADB_EXEC" -s "$SERIAL" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
    sleep 1
  fi

  mkdir -p "$(dirname "$SCREENSHOT_PATH")"
  timeout 10 "$ADB_EXEC" -s "$SERIAL" exec-out screencap -p > "$SCREENSHOT_PATH"
  PNG_MAGIC="$(od -An -tx1 -N4 "$SCREENSHOT_PATH" 2>/dev/null | tr -d ' \r\n' || true)"
  if [[ ! -s "$SCREENSHOT_PATH" || "$PNG_MAGIC" != "89504e47" ]]; then
    echo "Error: captured screenshot at ${SCREENSHOT_PATH} is empty or not a valid PNG." >&2
    exit 1
  fi
fi

echo "[4/4] Deploy OK | device=${MODEL} (Android ${ANDROID_REL}/SDK ${ANDROID_SDK}) | serial=${SERIAL} | apk=$(basename "$APK_PATH") (${APK_SIZE}) | pid=${PID:-none} | overlay=${OVERLAY_STATUS} | crashes=0"
if [[ -n "$SCREENSHOT_PATH" ]]; then
  echo "Screenshot saved: ${SCREENSHOT_PATH}"
fi
