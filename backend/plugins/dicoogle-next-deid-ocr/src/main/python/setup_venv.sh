#!/usr/bin/env sh
# Creates the Python environment for the OCR de-identification plugin.
#
# Usage (from the backend/ directory):
#     sh plugins/dicoogle-next-deid-ocr/src/main/python/setup_venv.sh [venv-directory]
#
# By default, creates ./data/deid-ocr/venv, which is where the plugin looks for Python
# when app.deid.ocr.python is not defined.
set -eu

HERE=$(cd "$(dirname "$0")" && pwd)
VENV=${1:-./data/deid-ocr/venv}
PY=${PYTHON:-python3}

if ! command -v tesseract >/dev/null 2>&1; then
  echo "Warning: Tesseract was not found in PATH. Install it before using the plugin:" >&2
  echo "  Debian/Ubuntu: sudo apt install tesseract-ocr" >&2
  echo "  macOS:         brew install tesseract" >&2
fi

"$PY" -m venv "$VENV"
"$VENV/bin/python" -m pip install --upgrade pip
"$VENV/bin/python" -m pip install -r "$HERE/requirements.txt"

echo
echo "Environment ready: $VENV"
echo "The plugin uses it automatically, or set app.deid.ocr.python=$VENV/bin/python"
