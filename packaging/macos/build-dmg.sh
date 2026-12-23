#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
VERSION="${VORTEX_VERSION:-2.0.0}"
ARCH="${MACOS_ARCH:-$(uname -m)}"
APP_NAME="Vortex Studio.app"
STAGE="${ROOT_DIR}/target/macos-stage"
APP_DIR="${STAGE}/${APP_NAME}"

cd "${ROOT_DIR}"
if [ ! -f "${ROOT_DIR}/target/release/vortex" ]; then
  cargo build --release -p vortex-app
fi

rm -rf "${STAGE}"
mkdir -p "${APP_DIR}/Contents/MacOS" "${APP_DIR}/Contents/Resources" "${ROOT_DIR}/target/dist"

cp "${ROOT_DIR}/target/release/vortex" "${APP_DIR}/Contents/MacOS/vortex"
chmod +x "${APP_DIR}/Contents/MacOS/vortex"

for tool in yt-dlp ffmpeg; do
  if [ -f "${ROOT_DIR}/target/release/${tool}" ]; then
    cp "${ROOT_DIR}/target/release/${tool}" "${APP_DIR}/Contents/MacOS/${tool}"
    chmod +x "${APP_DIR}/Contents/MacOS/${tool}"
  fi
done

cat > "${APP_DIR}/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleName</key><string>Vortex Studio</string>
  <key>CFBundleIdentifier</key><string>com.vortex.studio</string>
  <key>CFBundleVersion</key><string>${VERSION}</string>
  <key>CFBundleShortVersionString</key><string>${VERSION}</string>
  <key>CFBundleExecutable</key><string>vortex</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleURLTypes</key>
  <array>
    <dict>
      <key>CFBundleURLName</key><string>BitTorrent Magnet URI</string>
      <key>CFBundleURLSchemes</key><array><string>magnet</string></array>
    </dict>
  </array>
  <key>CFBundleDocumentTypes</key>
  <array>
    <dict>
      <key>CFBundleTypeName</key><string>BitTorrent Metainfo</string>
      <key>CFBundleTypeExtensions</key><array><string>torrent</string></array>
      <key>CFBundleTypeRole</key><string>Viewer</string>
    </dict>
  </array>
</dict>
</plist>
EOF

# Ad-hoc sign so Gatekeeper allows after user's initial approval
codesign --force --deep --sign - "${APP_DIR}" >/dev/null 2>&1 || true

# Self-updater tarball
tar -C "${APP_DIR}/Contents/MacOS" -czf "${ROOT_DIR}/target/dist/vortex-macos-${ARCH}.tar.gz" vortex

OUT_DMG="${ROOT_DIR}/target/dist/VortexStudio-${VERSION}-macos-${ARCH}.dmg"
rm -f "${OUT_DMG}"
hdiutil create -volname "Vortex Studio" -srcfolder "${STAGE}" -ov -format UDZO "${OUT_DMG}"
echo "[+] Built ${OUT_DMG} and vortex-macos-${ARCH}.tar.gz"
