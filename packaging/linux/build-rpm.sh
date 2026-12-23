#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
VERSION="${VORTEX_VERSION:-2.0.0}"
ARCH="${RPM_ARCH:-x86_64}"
RPM_TOP="${ROOT_DIR}/target/rpmbuild"

cd "${ROOT_DIR}"
if [ ! -f "${ROOT_DIR}/target/release/vortex" ]; then
  cargo build --release -p vortex-app
fi

rm -rf "${RPM_TOP}"
mkdir -p "${RPM_TOP}/"{BUILD,RPMS,SOURCES,SPECS,SRPMS}

cat > "${RPM_TOP}/SPECS/vortex-studio.spec" <<EOF
Name:           vortex-studio
Version:        ${VERSION}
Release:        1%{?dist}
Summary:        Unified BitTorrent Client & IDM-Style Multi-Thread Video Downloader
License:        MIT OR Apache-2.0
BuildArch:      ${ARCH}

%description
Vortex Studio combines a BitTorrent swarm engine with an IDM-style multi-threaded HTTP/HLS downloader.

%install
mkdir -p %{buildroot}/usr/bin
mkdir -p %{buildroot}/usr/share/applications
cp ${ROOT_DIR}/target/release/vortex %{buildroot}/usr/bin/vortex
chmod 755 %{buildroot}/usr/bin/vortex

cat > %{buildroot}/usr/share/applications/vortex-studio.desktop <<DESKTOP
[Desktop Entry]
Type=Application
Name=Vortex Studio
Comment=BitTorrent Swarm & IDM Multi-Thread Video Downloader
Exec=/usr/bin/vortex %U
Terminal=false
Categories=Network;FileTransfer;P2P;
MimeType=x-scheme-handler/magnet;application/x-bittorrent;
DESKTOP

%files
/usr/bin/vortex
/usr/share/applications/vortex-studio.desktop

%post
update-desktop-database /usr/share/applications >/dev/null 2>&1 || true
EOF

rpmbuild --define "_topdir ${RPM_TOP}" -bb "${RPM_TOP}/SPECS/vortex-studio.spec"
mkdir -p "${ROOT_DIR}/target/dist"
cp "${RPM_TOP}/RPMS/${ARCH}/"*.rpm "${ROOT_DIR}/target/dist/"
echo "[+] Built RPM in ${ROOT_DIR}/target/dist/"
