; Vortex Studio Windows Installer (Inno Setup)
; Build with: iscc /DMyAppVersion="1.0.0" /DChromeExtId="YOUR_CWS_EXT_ID" packaging/windows/vortex-installer.iss

#ifndef MyAppVersion
  #define MyAppVersion "2.0.0"
#endif

#ifndef ChromeExtId
  #define ChromeExtId ""
#endif

[Setup]
AppName=Vortex Studio
AppVersion={#MyAppVersion}
DefaultDirName={localappdata}\Vortex Studio
DefaultGroupName=Vortex Studio
OutputDir=..\..\target\dist
OutputBaseFilename=VortexStudio-Setup-{#MyAppVersion}-windows-x86_64
Compression=lzma2
SolidCompression=yes
PrivilegesRequired=lowest
ChangesAssociations=yes

[Files]
Source: "..\..\target\release\vortex.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\..\target\release\yt-dlp.exe"; DestDir: "{app}"; Flags: ignoreversion skipifsourcedoesntexist
Source: "..\..\target\release\ffmpeg.exe"; DestDir: "{app}"; Flags: ignoreversion skipifsourcedoesntexist

[Icons]
Name: "{group}\Vortex Studio"; Filename: "{app}\vortex.exe"
Name: "{autodesktop}\Vortex Studio"; Filename: "{app}\vortex.exe"

[Registry]
; magnet: URI protocol handler (per-user, zero UAC)
Root: HKCU; Subkey: "Software\Classes\magnet"; ValueType: string; ValueData: "URL:Magnet Protocol"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\Classes\magnet"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""
Root: HKCU; Subkey: "Software\Classes\magnet\shell\open\command"; ValueType: string; ValueData: """{app}\vortex.exe"" ""%1"""

; .torrent file association (per-user, zero UAC)
Root: HKCU; Subkey: "Software\Classes\.torrent"; ValueType: string; ValueData: "VortexStudio.Torrent"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\Classes\VortexStudio.Torrent"; ValueType: string; ValueData: "BitTorrent Metainfo File"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\Classes\VortexStudio.Torrent\shell\open\command"; ValueType: string; ValueData: """{app}\vortex.exe"" ""%1"""

; External Extension auto-install via Chrome Web Store ID (when ChromeExtId is set)
#if ChromeExtId != ""
Root: HKCU; Subkey: "Software\Google\Chrome\Extensions\{#ChromeExtId}"; ValueType: string; ValueName: "update_url"; ValueData: "https://clients2.google.com/service/update2/crx"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\BraveSoftware\Brave-Browser\Extensions\{#ChromeExtId}"; ValueType: string; ValueName: "update_url"; ValueData: "https://clients2.google.com/service/update2/crx"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\Microsoft\Edge\Extensions\{#ChromeExtId}"; ValueType: string; ValueName: "update_url"; ValueData: "https://clients2.google.com/service/update2/crx"; Flags: uninsdeletekey
#endif

[Run]
Filename: "{app}\vortex.exe"; Parameters: "--install-integration"; Flags: runhidden waituntilterminated; Description: "Register browser Native Messaging & desktop integration"
