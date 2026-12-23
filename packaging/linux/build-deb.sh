#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
VERSION="${VORTEX_VERSION:-2.0.0}"
ARCH="${DEB_ARCH:-amd64}"
PKG_NAME="vortex-studio"
EXT_ID="${VORTEX_CHROME_EXT_ID:-}"

cd "${ROOT_DIR}"
cargo build --release -p vortex-app

STAGE="${ROOT_DIR}/target/deb-stage/${PKG_NAME}_${VERSION}_${ARCH}"
rm -rf "${STAGE}"
mkdir -p "${STAGE}/DEBIAN"
mkdir -p "${STAGE}/usr/bin"
mkdir -p "${STAGE}/usr/share/applications"

cp "${ROOT_DIR}/target/release/vortex" "${STAGE}/usr/bin/vortex"
chmod 755 "${STAGE}/usr/bin/vortex"

# Optional bundled tools if present in target/release/
for tool in yt-dlp ffmpeg; do
  if [ -f "${ROOT_DIR}/target/release/${tool}" ]; then
    cp "${ROOT_DIR}/target/release/${tool}" "${STAGE}/usr/bin/${tool}"
    chmod 755 "${STAGE}/usr/bin/${tool}"
  fi
done

cat > "${STAGE}/usr/share/applications/vortex-studio.desktop" <<'EOF'
[Desktop Entry]
Type=Application
Name=Vortex Studio
Comment=BitTorrent Swarm & IDM Multi-Thread Video Downloader
Exec=/usr/bin/vortex %U
Terminal=false
Categories=Network;FileTransfer;P2P;
MimeType=x-scheme-handler/magnet;application/x-bittorrent;
EOF

cat > "${STAGE}/DEBIAN/control" <<EOF
Package: ${PKG_NAME}
Version: ${VERSION}
Section: net
Priority: optional
Architecture: ${ARCH}
Maintainer: Vortex Studio
Description: Unified BitTorrent Client & IDM-Style Multi-Thread Video Downloader
EOF

cat > "${STAGE}/DEBIAN/postinst" <<EOF
#!/bin/sh
set -e
update-desktop-database /usr/share/applications >/dev/null 2>&1 || true

# System-wide Chromium/Brave/Edge/Firefox Native Messaging Hosts
for dir in \
  /etc/opt/chrome/native-messaging-hosts \
  /etc/chromium/native-messaging-hosts \
  /etc/opt/edge/native-messaging-hosts \
  /etc/brave/native-messaging-hosts; do
  mkdir -p "\$dir"
  cat > "\$dir/com.vortex.studio.json" <<JSON
{
  "name": "com.vortex.studio",
  "description": "Vortex Studio Native Messaging Host",
  "path": "/usr/bin/vortex",
  "type": "stdio",
  "allowed_origins": [$( [ -n "${EXT_ID}" ] && echo "\"chrome-extension://${EXT_ID}/\"" )]
}
JSON
done

mkdir -p /usr/lib/mozilla/native-messaging-hosts
cat > /usr/lib/mozilla/native-messaging-hosts/com.vortex.studio.json <<JSON
{
  "name": "com.vortex.studio",
  "description": "Vortex Studio Native Messaging Host",
  "path": "/usr/bin/vortex",
  "type": "stdio",
  "allowed_extensions": ["vortex-idm@novaos.org"]
}
JSON

if [ -n "${EXT_ID}" ]; then
  for extdir in \
    /usr/share/google-chrome/extensions \
    /usr/share/chromium/extensions \
    /usr/share/brave-browser/extensions; do
    mkdir -p "\$extdir"
    echo '{"external_update_url":"https://clients2.google.com/service/update2/crx"}' > "\$extdir/${EXT_ID}.json"
  done
fi
EOF
chmod 755 "${STAGE}/DEBIAN/postinst"

OUT_DEB="${ROOT_DIR}/target/${PKG_NAME}_${VERSION}_${ARCH}.deb"
dpkg-deb --build "${STAGE}" "${OUT_DEB}"
echo "[+] Built ${OUT_DEB}"
