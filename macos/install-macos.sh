#!/usr/bin/env bash
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(dirname "$SCRIPT_DIR")"
export PATH="/opt/homebrew/bin:/opt/homebrew/opt/python@3.13/bin:/opt/homebrew/opt/python@3.12/bin:/opt/homebrew/opt/python@3.11/bin:/usr/local/bin:$PATH"

if [ -w "/Applications" ]; then
  APP_DEST="/Applications/Perfect Offline Captcha Decoder.app"
else
  mkdir -p "$HOME/Applications"
  APP_DEST="$HOME/Applications/Perfect Offline Captcha Decoder.app"
fi

find_python() {
  for cand in python3.13 python3.12 python3.11 python3; do
    resolved="$(command -v "$cand" 2>/dev/null || true)"
    if [ -n "$resolved" ] && "$resolved" -c 'import sys; raise SystemExit(0 if sys.version_info >= (3,11) else 1)' >/dev/null 2>&1; then
      printf '%s\n' "$resolved"
      return 0
    fi
  done
  return 1
}

PYTHON_BIN="$(find_python || true)"
if [ -z "$PYTHON_BIN" ]; then
  if command -v brew >/dev/null 2>&1; then
    brew install python@3.12
    PYTHON_BIN="$(find_python || true)"
  fi
fi
[ -n "$PYTHON_BIN" ] || { echo "ERROR: Python 3.11+ is required (brew install python@3.12)." >&2; exit 1; }

DATA_DIR="${HOME}/Library/Application Support/captcha-decoder"
mkdir -p "$DATA_DIR"
if [ ! -x "$DATA_DIR/venv/bin/python" ]; then
  "$PYTHON_BIN" -m venv "$DATA_DIR/venv"
fi
"$DATA_DIR/venv/bin/pip" install --quiet --upgrade pip
"$DATA_DIR/venv/bin/pip" install --quiet -r "$PROJECT_DIR/requirements.txt"

rm -rf "$APP_DEST"
mkdir -p "$APP_DEST/Contents/MacOS" "$APP_DEST/Contents/Resources"
cp "$SCRIPT_DIR/Perfect Offline Captcha Decoder.app/Contents/Info.plist" "$APP_DEST/Contents/Info.plist"
cp "$PROJECT_DIR/assets/icon.icns" "$APP_DEST/Contents/Resources/AppIcon.icns" 2>/dev/null || true
cat > "$APP_DEST/Contents/MacOS/CaptchaDecoder" <<EOF
#!/usr/bin/env bash
export PYTHONPATH="${PROJECT_DIR}\${PYTHONPATH:+:\$PYTHONPATH}"
exec "${DATA_DIR}/venv/bin/python" -m captchadecoder.desktop_launcher "\$@"
EOF
chmod +x "$APP_DEST/Contents/MacOS/CaptchaDecoder"
xattr -cr "$APP_DEST" || true
codesign --force --deep --sign - "$APP_DEST"
codesign --verify --deep --strict "$APP_DEST"
"$APP_DEST/Contents/MacOS/CaptchaDecoder" --smoke-test
echo "Installed: $APP_DEST"
echo "On first launch the app downloads the CaptchaKraken model from Hugging Face (~3.8 GB) and then runs 100% offline."
