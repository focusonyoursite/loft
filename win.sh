#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

for tool in cmd.exe powershell.exe robocopy.exe wslpath; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "Error: $tool is required (run from WSL with Windows interop enabled)." >&2
    exit 1
  fi
done

run_cmd() {
  (cd /mnt/c && cmd.exe /d /c "$@" </dev/null)
}

if ! run_cmd "where node >nul 2>nul && where npm >nul 2>nul"; then
  echo "Error: Windows Node.js or npm was not found in Windows PATH." >&2
  exit 1
fi

STOP_ONLY=false
SYNC_ONLY=false
BACKGROUND=false
NO_RESTART=false
APP_ARGS=()

for arg in "$@"; do
  case "$arg" in
    --stop)
      STOP_ONLY=true
      ;;
    --sync)
      SYNC_ONLY=true
      ;;
    --bg)
      BACKGROUND=true
      ;;
    --no-restart)
      NO_RESTART=true
      ;;
    *)
      APP_ARGS+=("$arg")
      ;;
  esac
done

WIN_LOCALAPPDATA="$(run_cmd "echo %LOCALAPPDATA%" | tr -d '\r\n')"
if [ -z "$WIN_LOCALAPPDATA" ] || [ "$WIN_LOCALAPPDATA" = "%LOCALAPPDATA%" ]; then
  echo "Error: Could not resolve Windows %LOCALAPPDATA%." >&2
  exit 1
fi

WIN_DIR="${LOFT_WIN_DIR:-${WIN_LOCALAPPDATA}\\Loft-dev}"
while [[ "$WIN_DIR" == *\\ ]]; do
  WIN_DIR="${WIN_DIR%\\}"
done

WSL_DIR="$(wslpath -u "$WIN_DIR")"
SRC_WIN="$(wslpath -w "$SCRIPT_DIR")"
while [[ "$SRC_WIN" == *\\ ]]; do
  SRC_WIN="${SRC_WIN%\\}"
done

stop_dev_loft() {
  LOFT_TARGET_DIR="$WIN_DIR" WSLENV="${WSLENV:+${WSLENV}:}LOFT_TARGET_DIR" \
    powershell.exe -NoProfile -NonInteractive -InputFormat None -Command '
      $target = $env:LOFT_TARGET_DIR.TrimEnd("\")
      $prefix = "$target\node_modules\electron\"
      Get-CimInstance Win32_Process -ErrorAction SilentlyContinue |
        Where-Object {
          $_.Name -eq "electron.exe" -and
          $_.ExecutablePath -and
          $_.ExecutablePath.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)
        } |
        ForEach-Object {
          Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue
        }
    ' </dev/null >/dev/null
}

run_robocopy() {
  local rc=0
  robocopy.exe "$@" </dev/null >/dev/null || rc=$?
  if [ "$rc" -ge 8 ]; then
    echo "Error: robocopy failed with exit code $rc ($1 -> $2)." >&2
    exit "$rc"
  fi
}

sync_files() {
  mkdir -p "$WSL_DIR"
  run_robocopy "${SRC_WIN}\\app" "${WIN_DIR}\\app" /MIR /FFT /R:1 /W:1 /NFL /NDL /NJH /NJS /NP
  run_robocopy "${SRC_WIN}\\assets" "${WIN_DIR}\\assets" /MIR /FFT /R:1 /W:1 /NFL /NDL /NJH /NJS /NP
  run_robocopy "${SRC_WIN}\\scripts" "${WIN_DIR}\\scripts" /MIR /FFT /R:1 /W:1 /NFL /NDL /NJH /NJS /NP
  if [ -d "$SCRIPT_DIR/bin" ]; then
    run_robocopy "${SRC_WIN}\\bin" "${WIN_DIR}\\bin" /MIR /FFT /R:1 /W:1 /NFL /NDL /NJH /NJS /NP
  fi
  if [ -d "$SCRIPT_DIR/vendor/whisper/win-x64" ]; then
    run_robocopy "${SRC_WIN}\\vendor\\whisper\\win-x64" "${WIN_DIR}\\vendor\\whisper\\win-x64" /MIR /FFT /R:1 /W:1 /NFL /NDL /NJH /NJS /NP
  fi
  run_robocopy "$SRC_WIN" "$WIN_DIR" package.json package-lock.json start.bat LICENSE /FFT /R:1 /W:1 /NFL /NDL /NJH /NJS /NP
}

ensure_whisper() {
  if [ ! -f "$SCRIPT_DIR/vendor/whisper/win-x64/whisper-server.exe" ] || [ ! -f "$SCRIPT_DIR/vendor/whisper/win-x64/ggml-base-q5_1.bin" ]; then
    node "$SCRIPT_DIR/scripts/fetch-whisper.js" --target win-x64
  fi
}

ensure_win_deps() {
  local lock_hash prev_hash=""
  lock_hash="$(sha256sum "$SCRIPT_DIR/package-lock.json" | awk '{print $1}')"
  if [ -f "$WSL_DIR/.loft-lock-hash" ]; then
    prev_hash="$(tr -d '\r\n' < "$WSL_DIR/.loft-lock-hash")"
  fi

  if [ "$lock_hash" != "$prev_hash" ] || [ ! -d "$WSL_DIR/node_modules/electron" ] || [ ! -d "$WSL_DIR/node_modules/koffi" ]; then
    echo "Installing Windows dependencies in $WIN_DIR..."
    stop_dev_loft
    (cd "$WSL_DIR" && cmd.exe /d /c "node scripts\check-lockfile.js && npm ci --ignore-scripts --legacy-peer-deps" </dev/null)
    printf '%s\n' "$lock_hash" > "$WSL_DIR/.loft-lock-hash"
  fi
}

if [ "$STOP_ONLY" = true ]; then
  stop_dev_loft
  exit 0
fi

ensure_whisper
sync_files
ensure_win_deps

if [ "$SYNC_ONLY" = true ]; then
  echo "Synced Loft to $WIN_DIR"
  exit 0
fi

if [ "$NO_RESTART" = false ]; then
  stop_dev_loft
fi

if [ "$BACKGROUND" = true ]; then
  # Pass forwarded args via newline-delimited env var to avoid cmd quoting issues.
  ARGS_NL=""
  if [ "${#APP_ARGS[@]}" -gt 0 ]; then
    ARGS_NL="$(printf '%s\n' "${APP_ARGS[@]}")"
  fi
  LOFT_TARGET_DIR="$WIN_DIR" LOFT_APP_ARGS="$ARGS_NL" WSLENV="${WSLENV:+${WSLENV}:}LOFT_TARGET_DIR:LOFT_APP_ARGS" \
    powershell.exe -NoProfile -NonInteractive -InputFormat None -Command '
      $dir = $env:LOFT_TARGET_DIR
      $extra = @()
      if ($env:LOFT_APP_ARGS) {
        $extra = $env:LOFT_APP_ARGS -split "`r?`n" | Where-Object { $_ -ne "" }
      }
      $allArgs = @("scripts\start.js") + $extra
      Start-Process -FilePath "node.exe" -ArgumentList $allArgs -WorkingDirectory $dir -WindowStyle Hidden
    ' </dev/null
else
  cd "$WSL_DIR"
  exec cmd.exe /d /c node 'scripts\start.js' "${APP_ARGS[@]}"
fi
