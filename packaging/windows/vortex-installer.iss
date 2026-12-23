; Vortex Studio Windows Installer (Inno Setup)
; Build with: iscc /DChromeExtId="YOUR_CWS_EXT_ID" packaging/windows/vortex-installer.iss

#ifndef ChromeExtId
  #define ChromeExtId ""
#endif

[Setup]
AppName=Vortex Studio
AppVersion=2.0.0
DefaultDirName={autopf}\Vortex Studio
DefaultGroupName=Vortex Studio
OutputBaseFilename=VortexStudio-Setup-2.0.0
Compression=lzma2
SolidCompression=yes
PrivilegesRequired=admin
ChangesAssociations=yes

[Files]
Source: "..\..\target\release\vortex.exe"; DestDir: "{app}"; Flags: ignoreversion
; Optional bundled tools (ship alongside vortex.exe if present)
Source: "..\..\target\release\yt-dlp.exe"; DestDir: "{app}"; Flags: ignoreversion skipifsourcedoesntexist
Source: "..\..\target\release\ffmpeg.exe"; DestDir: "{app}"; Flags: ignoreversion skipifsourcedoesntexist

[Icons]
Name: "{group}\Vortex Studio"; Filename: "{app}\vortex.exe"
Name: "{autodesktop}\Vortex Studio"; Filename: "{app}\vortex.exe"

[Registry]
; magnet: URI protocol handler
Root: HKCR; Subkey: "magnet"; ValueType: string; ValueData: "URL:Magnet Protocol"; Flags: uninsdeletekey
Root: HKCR; Subkey: "magnet"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""
Root: HKCR; Subkey: "magnet\shell\open\command"; ValueType: string; ValueData: """{app}\vortex.exe"" ""%1"""

; .torrent file association
Root: HKCR; Subkey: ".torrent"; ValueType: string; ValueData: "VortexStudio.Torrent"; Flags: uninsdeletekey
Root: HKCR; Subkey: "VortexStudio.Torrent"; ValueType: string; ValueData: "BitTorrent Metainfo File"; Flags: uninsdeletekey
Root: HKCR; Subkey: "VortexStudio.Torrent\shell\open\command"; ValueType: string; ValueData: """{app}\vortex.exe"" ""%1"""

; External Extension auto-install via Chrome Web Store ID (when ChromeExtId is set)
#if ChromeExtId != ""
Root: HKLM; Subkey: "Software\Google\Chrome\Extensions\{#ChromeExtId}"; ValueType: string; ValueName: "update_url"; ValueData: "https://clients2.google.com/service/update2/crx"; Flags: uninsdeletekey
Root: HKLM; Subkey: "Software\BraveSoftware\Brave-Browser\Extensions\{#ChromeExtId}"; ValueType: string; ValueName: "update_url"; ValueData: "https://clients2.google.com/service/update2/crx"; Flags: uninsdeletekey
Root: HKLM; Subkey: "Software\Microsoft\Edge\Extensions\{#ChromeExtId}"; ValueType: string; ValueName: "update_url"; ValueData: "https://clients2.google.com/service/update2/crx"; Flags: uninsdeletekey
#endif

[Run]
Filename: "{app}\vortex.exe"; Parameters: "--install-integration"; Flags: runhidden waituntilterminated
Description: "Register browser Native Messaging & desktop integration"
