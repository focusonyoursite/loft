#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

if ! command -v node >/dev/null 2>&1; then
  echo "Error: Node.js is not installed or not in PATH." >&2
  exit 1
fi

if ! command -v npm >/dev/null 2>&1; then
  echo "Error: npm is not installed or not in PATH." >&2
  exit 1
fi

if [ "$(uname -s)" = "Linux" ] && [ "$(uname -m)" = "x86_64" ]; then
  if [ ! -f "$SCRIPT_DIR/vendor/whisper/linux-x64/whisper-server" ] || [ ! -f "$SCRIPT_DIR/vendor/whisper/linux-x64/ggml-base-q5_1.bin" ]; then
    node "$SCRIPT_DIR/scripts/fetch-whisper.js" --target linux-x64
  fi
fi

if [ "$#" -gt 0 ]; then
  exec npm start -- "$@"
else
  exec npm start
fi
