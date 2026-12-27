#!/usr/bin/env bash
# Install from a local checkout (development / source install).
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(dirname "$SCRIPT_DIR")"
BIN_DIR="${HOME}/.local/bin"
APP_DIR="${HOME}/.local/share/applications"
ICON_DIR="${HOME}/.local/share/icons/hicolor/scalable/apps"
DATA_DIR="${XDG_DATA_HOME:-${HOME}/.local/share}/captcha-decoder"
mkdir -p "${BIN_DIR}" "${APP_DIR}" "${ICON_DIR}" "${DATA_DIR}"
if [ ! -x "${DATA_DIR}/venv/bin/python" ]; then
  python3 -m venv "${DATA_DIR}/venv"
fi
"${DATA_DIR}/venv/bin/pip" install --quiet --upgrade pip
"${DATA_DIR}/venv/bin/pip" install --quiet -r "${PROJECT_DIR}/requirements.txt"
cat > "${BIN_DIR}/captcha-decoder" <<EOF
#!/usr/bin/env bash
set -euo pipefail
export PYTHONPATH="${PROJECT_DIR}\${PYTHONPATH:+:\$PYTHONPATH}"
exec "${DATA_DIR}/venv/bin/python" -m captchadecoder.desktop_launcher "\$@"
EOF
chmod +x "${BIN_DIR}/captcha-decoder"
cp "${SCRIPT_DIR}/captcha-decoder.svg" "${ICON_DIR}/captcha-decoder.svg"
cat > "${APP_DIR}/app.captchadecoder.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Perfect Offline Captcha Decoder
GenericName=Offline CAPTCHA Decoder
Comment=100% offline local CAPTCHA decoding
Exec=${BIN_DIR}/captcha-decoder
Icon=captcha-decoder
Terminal=false
Categories=Utility;Security;Network;
EOF
echo "Installed ${BIN_DIR}/captcha-decoder"
