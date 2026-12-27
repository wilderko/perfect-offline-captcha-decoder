#!/usr/bin/env bash
# Perfect Offline Captcha Decoder — 1-Line Linux Installer (Zero Root Required)
# Usage: curl -fsSL https://raw.githubusercontent.com/wilderko/perfect-offline-captcha-decoder/main/linux/install.sh | bash
set -euo pipefail

REPO="wilderko/perfect-offline-captcha-decoder"
BIN_DIR="${HOME}/.local/bin"
APP_DIR="${HOME}/.local/share/applications"
ICON_DIR="${HOME}/.local/share/icons/hicolor/scalable/apps"
DATA_DIR="${XDG_DATA_HOME:-${HOME}/.local/share}/captcha-decoder"

mkdir -p "${BIN_DIR}" "${APP_DIR}" "${ICON_DIR}" "${DATA_DIR}"

echo "=== Installing Perfect Offline Captcha Decoder for Linux ==="

ARCH="$(uname -m)"
if [ "${ARCH}" = "x86_64" ] || [ "${ARCH}" = "amd64" ]; then
  BIN_URL="https://github.com/${REPO}/releases/latest/download/captcha-decoder-linux-x64"
  TARGET_BIN="${BIN_DIR}/captcha-decoder"
  TMP_BIN="${TARGET_BIN}.tmp.$$"
  echo "Downloading standalone Linux x64 binary..."
  curl -fL --progress-bar "${BIN_URL}" -o "${TMP_BIN}"
  chmod +x "${TMP_BIN}"
  echo "Running self-check..."
  "${TMP_BIN}" --smoke-test
  mv -f "${TMP_BIN}" "${TARGET_BIN}"
  ln -sf "${TARGET_BIN}" "${BIN_DIR}/captcha-decoder-app"
else
  echo "Detected ${ARCH} Linux — installing isolated Python environment in ${DATA_DIR}..."
  command -v python3 >/dev/null 2>&1 || { echo "Error: python3 3.11+ is required on ${ARCH}." >&2; exit 1; }
  TAG="$(curl -fsSL "https://api.github.com/repos/${REPO}/releases/latest" | python3 -c 'import json,sys; print(json.load(sys.stdin)["tag_name"])')"
  ARCHIVE_URL="https://github.com/${REPO}/releases/download/${TAG}/perfect-offline-captcha-decoder-${TAG}-linux.tar.gz"
  TMP_TAR="$(mktemp)"
  trap 'rm -f "${TMP_TAR}"' EXIT
  curl -fL --progress-bar "${ARCHIVE_URL}" -o "${TMP_TAR}"
  rm -rf "${DATA_DIR}/app"
  mkdir -p "${DATA_DIR}/app"
  tar -xzf "${TMP_TAR}" --strip-components=1 -C "${DATA_DIR}/app"
  python3 -m venv "${DATA_DIR}/venv" 2>/dev/null || true
  "${DATA_DIR}/venv/bin/pip" install --quiet --upgrade pip
  "${DATA_DIR}/venv/bin/pip" install --quiet -r "${DATA_DIR}/app/requirements.txt"
  cat > "${BIN_DIR}/captcha-decoder" <<EOF
#!/usr/bin/env bash
set -euo pipefail
export CAPTCHA_DECODER_DATA_DIR="${DATA_DIR}"
export PYTHONPATH="${DATA_DIR}/app\${PYTHONPATH:+:\$PYTHONPATH}"
exec "${DATA_DIR}/venv/bin/python" -m captchadecoder.desktop_launcher "\$@"
EOF
  chmod +x "${BIN_DIR}/captcha-decoder"
  ln -sf "${BIN_DIR}/captcha-decoder" "${BIN_DIR}/captcha-decoder-app"
fi

curl -fsSL "https://raw.githubusercontent.com/${REPO}/main/linux/captcha-decoder.svg" -o "${ICON_DIR}/captcha-decoder.svg" 2>/dev/null || true

cat > "${APP_DIR}/app.captchadecoder.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Perfect Offline Captcha Decoder
GenericName=Offline CAPTCHA Decoder
Comment=100% offline local CAPTCHA decoding (zero cloud)
Exec=${BIN_DIR}/captcha-decoder-app
Icon=captcha-decoder
Terminal=false
Categories=Utility;Security;Network;
Keywords=captcha;decoder;ocr;offline;ai;privacy;
StartupWMClass=app.captchadecoder.Desktop
EOF

if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database "${APP_DIR}" 2>/dev/null || true
fi

echo "Installed: ${BIN_DIR}/captcha-decoder"
echo "On first launch the app downloads the CaptchaKraken model from Hugging Face (~3.8 GB) and then runs 100% offline."
echo "Install the Firefox/Chrome extension from the browser-extension folder or your browser store."
