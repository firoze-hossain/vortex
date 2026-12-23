//! vortex-app/src/integration.rs
//! Native Messaging Host (Chrome/Brave/Edge/Firefox) and OS-level Desktop Integration
//! (External Extension registration, Native Messaging manifests, magnet: & .torrent handlers).

use std::fs;
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};

pub const NATIVE_HOST_NAME: &str = "com.vortex.studio";

/// Reads a single Chrome/Firefox Native Messaging frame (4-byte LE length + UTF-8 JSON).
pub fn read_native_message<R: Read>(reader: &mut R) -> io::Result<Option<serde_json::Value>> {
    let mut len_buf = [0u8; 4];
    match reader.read_exact(&mut len_buf) {
        Ok(()) => {}
        Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => return Ok(None),
        Err(e) => return Err(e),
    }
    let len = u32::from_le_bytes(len_buf) as usize;
    if len == 0 || len > 4 * 1024 * 1024 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "Invalid native message length"));
    }
    let mut buf = vec![0u8; len];
    reader.read_exact(&mut buf)?;
    let val: serde_json::Value = serde_json::from_slice(&buf)
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    Ok(Some(val))
}

/// Writes a single Chrome/Firefox Native Messaging frame (4-byte LE length + UTF-8 JSON).
pub fn write_native_message<W: Write>(writer: &mut W, val: &serde_json::Value) -> io::Result<()> {
    let bytes = serde_json::to_vec(val)
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    let len = (bytes.len() as u32).to_le_bytes();
    writer.write_all(&len)?;
    writer.write_all(&bytes)?;
    writer.flush()
}

fn is_bridge_alive() -> bool {
    minreq::get("http://127.0.0.1:47391/api/health")
        .with_timeout(1)
        .send()
        .is_ok_and(|r| r.status_code == 200)
}

fn ensure_vortex_desktop_running() -> Result<bool, String> {
    if is_bridge_alive() {
        return Ok(false);
    }
    let exe = std::env::current_exe().map_err(|e| format!("current_exe failed: {}", e))?;
    Command::new(&exe)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to launch {}: {}", exe.display(), e))?;

    let deadline = Instant::now() + Duration::from_secs(5);
    while Instant::now() < deadline {
        if is_bridge_alive() {
            return Ok(true);
        }
        std::thread::sleep(Duration::from_millis(150));
    }
    Err("Vortex Desktop launched, waiting for bridge timed out".into())
}

/// Runs the Native Messaging Host loop on stdin/stdout.
pub fn run_native_messaging_host() {
    let stdin = io::stdin();
    let stdout = io::stdout();
    let mut reader = stdin.lock();
    let mut writer = stdout.lock();

    while let Ok(Some(req)) = read_native_message(&mut reader) {
        let cmd = req.get("cmd").and_then(|v| v.as_str()).unwrap_or("");
        let resp = match cmd {
            "ping" => serde_json::json!({
                "ok": true,
                "bridge_online": is_bridge_alive(),
                "host": NATIVE_HOST_NAME
            }),
            "ensure_running" => match ensure_vortex_desktop_running() {
                Ok(started) => serde_json::json!({
                    "ok": true,
                    "bridge_online": true,
                    "started": started
                }),
                Err(e) => serde_json::json!({
                    "ok": false,
                    "bridge_online": is_bridge_alive(),
                    "error": e
                }),
            },
            _ => serde_json::json!({
                "ok": false,
                "error": format!("Unknown native command: {}", cmd)
            }),
        };
        if write_native_message(&mut writer, &resp).is_err() {
            break;
        }
    }
}

pub fn build_chromium_native_manifest(exe_path: &Path, chrome_ext_id: Option<&str>) -> serde_json::Value {
    let mut origins = Vec::new();
    if let Some(id) = chrome_ext_id {
        if !id.trim().is_empty() {
            origins.push(format!("chrome-extension://{}/", id.trim()));
        }
    }
    serde_json::json!({
        "name": NATIVE_HOST_NAME,
        "description": "Vortex Studio Native Messaging Host (Auto-Launch & IPC)",
        "path": exe_path.to_string_lossy(),
        "type": "stdio",
        "allowed_origins": origins
    })
}

pub fn build_firefox_native_manifest(exe_path: &Path) -> serde_json::Value {
    serde_json::json!({
        "name": NATIVE_HOST_NAME,
        "description": "Vortex Studio Native Messaging Host (Auto-Launch & IPC)",
        "path": exe_path.to_string_lossy(),
        "type": "stdio",
        "allowed_extensions": ["vortex-idm@novaos.org", "vortex-studio@vortex.app"]
    })
}

/// Installs Native Messaging manifests, External Extension config (if ext ID given),
/// and magnet:/torrent OS associations for the current user.
pub fn install_os_integration(chrome_ext_id: Option<&str>) -> Result<Vec<String>, String> {
    let exe = std::env::current_exe().map_err(|e| format!("current_exe failed: {}", e))?;
    let mut notes = Vec::new();

    #[cfg(target_os = "linux")]
    {
        let home = std::env::var("HOME").map_err(|_| "HOME not set".to_string())?;
        let wrapper_dir = PathBuf::from(&home).join(".vortex/bin");
        fs::create_dir_all(&wrapper_dir).map_err(|e| e.to_string())?;
        let host_sh = wrapper_dir.join("vortex-native-host.sh");
        fs::write(
            &host_sh,
            format!("#!/usr/bin/env sh\nexec \"{}\" --native-messaging \"$@\"\n", exe.display()),
        )
        .map_err(|e| e.to_string())?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&host_sh, fs::Permissions::from_mode(0o755));
        }

        let chromium_dirs = [
            format!("{}/.config/google-chrome/NativeMessagingHosts", home),
            format!("{}/.config/BraveSoftware/Brave-Browser/NativeMessagingHosts", home),
            format!("{}/.config/chromium/NativeMessagingHosts", home),
            format!("{}/.config/microsoft-edge/NativeMessagingHosts", home),
        ];
        let manifest = build_chromium_native_manifest(&host_sh, chrome_ext_id);
        let manifest_str = serde_json::to_string_pretty(&manifest).unwrap();
        for dir in &chromium_dirs {
            let d = PathBuf::from(dir);
            if fs::create_dir_all(&d).is_ok() {
                let p = d.join(format!("{}.json", NATIVE_HOST_NAME));
                if fs::write(&p, &manifest_str).is_ok() {
                    notes.push(format!("Installed Chromium Native Host: {}", p.display()));
                }
            }
        }

        let ff_dir = PathBuf::from(format!("{}/.mozilla/native-messaging-hosts", home));
        if fs::create_dir_all(&ff_dir).is_ok() {
            let ff_p = ff_dir.join(format!("{}.json", NATIVE_HOST_NAME));
            let ff_manifest = serde_json::to_string_pretty(&build_firefox_native_manifest(&host_sh)).unwrap();
            if fs::write(&ff_p, ff_manifest).is_ok() {
                notes.push(format!("Installed Firefox Native Host: {}", ff_p.display()));
            }
        }

        if let Some(ext_id) = chrome_ext_id.filter(|s| !s.trim().is_empty()) {
            let ext_json = serde_json::json!({
                "external_update_url": "https://clients2.google.com/service/update2/crx"
            })
            .to_string();
            for dir in [
                format!("{}/.config/google-chrome/External Extensions", home),
                format!("{}/.config/BraveSoftware/Brave-Browser/External Extensions", home),
                format!("{}/.config/chromium/External Extensions", home),
            ] {
                let d = PathBuf::from(&dir);
                if fs::create_dir_all(&d).is_ok() {
                    let p = d.join(format!("{}.json", ext_id.trim()));
                    if fs::write(&p, &ext_json).is_ok() {
                        notes.push(format!("Registered External Extension: {}", p.display()));
                    }
                }
            }
        }

        // Register .desktop + magnet: & .torrent MIME handlers
        let apps_dir = PathBuf::from(format!("{}/.local/share/applications", home));
        fs::create_dir_all(&apps_dir).map_err(|e| e.to_string())?;
        let desktop_path = apps_dir.join("vortex-studio.desktop");
        let desktop_content = format!(
            "[Desktop Entry]\n\
             Type=Application\n\
             Name=Vortex Studio\n\
             Comment=BitTorrent & IDM Multi-Thread Video Downloader\n\
             Exec=\"{}\" %U\n\
             Terminal=false\n\
             Categories=Network;FileTransfer;P2P;\n\
             MimeType=x-scheme-handler/magnet;application/x-bittorrent;\n",
            exe.display()
        );
        fs::write(&desktop_path, desktop_content).map_err(|e| e.to_string())?;
        let _ = Command::new("xdg-mime")
            .args(["default", "vortex-studio.desktop", "x-scheme-handler/magnet"])
            .status();
        let _ = Command::new("xdg-mime")
            .args(["default", "vortex-studio.desktop", "application/x-bittorrent"])
            .status();
        let _ = Command::new("update-desktop-database")
            .arg(&apps_dir)
            .status();
        notes.push(format!("Registered magnet:/torrent handler: {}", desktop_path.display()));
    }

    #[cfg(target_os = "macos")]
    {
        let home = std::env::var("HOME").map_err(|_| "HOME not set".to_string())?;
        let wrapper_dir = PathBuf::from(&home).join(".vortex/bin");
        fs::create_dir_all(&wrapper_dir).map_err(|e| e.to_string())?;
        let host_sh = wrapper_dir.join("vortex-native-host.sh");
        fs::write(
            &host_sh,
            format!("#!/usr/bin/env sh\nexec \"{}\" --native-messaging \"$@\"\n", exe.display()),
        )
        .map_err(|e| e.to_string())?;
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&host_sh, fs::Permissions::from_mode(0o755));
        }

        let chromium_dirs = [
            format!("{}/Library/Application Support/Google/Chrome/NativeMessagingHosts", home),
            format!("{}/Library/Application Support/BraveSoftware/Brave-Browser/NativeMessagingHosts", home),
            format!("{}/Library/Application Support/Microsoft Edge/NativeMessagingHosts", home),
        ];
        let manifest_str = serde_json::to_string_pretty(&build_chromium_native_manifest(&host_sh, chrome_ext_id)).unwrap();
        for dir in &chromium_dirs {
            let d = PathBuf::from(dir);
            if fs::create_dir_all(&d).is_ok() {
                let p = d.join(format!("{}.json", NATIVE_HOST_NAME));
                if fs::write(&p, &manifest_str).is_ok() {
                    notes.push(format!("Installed Chromium Native Host: {}", p.display()));
                }
            }
        }
        let ff_dir = PathBuf::from(format!("{}/Library/Application Support/Mozilla/NativeMessagingHosts", home));
        if fs::create_dir_all(&ff_dir).is_ok() {
            let ff_p = ff_dir.join(format!("{}.json", NATIVE_HOST_NAME));
            let ff_manifest = serde_json::to_string_pretty(&build_firefox_native_manifest(&host_sh)).unwrap();
            if fs::write(&ff_p, ff_manifest).is_ok() {
                notes.push(format!("Installed Firefox Native Host: {}", ff_p.display()));
            }
        }
    }

    #[cfg(target_os = "windows")]
    {
        let appdata = std::env::var("LOCALAPPDATA").unwrap_or_else(|_| ".".into());
        let host_dir = PathBuf::from(appdata).join("VortexStudio");
        fs::create_dir_all(&host_dir).map_err(|e| e.to_string())?;
        let bat_path = host_dir.join("vortex-native-host.cmd");
        fs::write(&bat_path, format!("@echo off\r\n\"{}\" --native-messaging %*\r\n", exe.display()))
            .map_err(|e| e.to_string())?;

        let cr_path = host_dir.join("com.vortex.studio.chromium.json");
        fs::write(&cr_path, serde_json::to_string_pretty(&build_chromium_native_manifest(&bat_path, chrome_ext_id)).unwrap())
            .map_err(|e| e.to_string())?;
        let ff_path = host_dir.join("com.vortex.studio.firefox.json");
        fs::write(&ff_path, serde_json::to_string_pretty(&build_firefox_native_manifest(&bat_path)).unwrap())
            .map_err(|e| e.to_string())?;

        for reg_key in [
            format!(r"HKCU\Software\Google\Chrome\NativeMessagingHosts\{}", NATIVE_HOST_NAME),
            format!(r"HKCU\Software\BraveSoftware\Brave-Browser\NativeMessagingHosts\{}", NATIVE_HOST_NAME),
            format!(r"HKCU\Software\Microsoft\Edge\NativeMessagingHosts\{}", NATIVE_HOST_NAME),
        ] {
            let _ = Command::new("reg")
                .args(["add", &reg_key, "/ve", "/t", "REG_SZ", "/d", &cr_path.to_string_lossy(), "/f"])
                .status();
        }
        let _ = Command::new("reg")
            .args([
                "add",
                &format!(r"HKCU\Software\Mozilla\NativeMessagingHosts\{}", NATIVE_HOST_NAME),
                "/ve",
                "/t",
                "REG_SZ",
                "/d",
                &ff_path.to_string_lossy(),
                "/f",
            ])
            .status();
        notes.push(format!("Registered Windows Native Messaging host at {}", host_dir.display()));
    }

    Ok(notes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn test_native_messaging_roundtrip_and_manifest() {
        let msg = serde_json::json!({"cmd": "ping"});
        let mut buf = Vec::new();
        write_native_message(&mut buf, &msg).unwrap();
        let mut cur = Cursor::new(buf);
        let decoded = read_native_message(&mut cur).unwrap().unwrap();
        assert_eq!(decoded["cmd"], "ping");

        let manifest = build_chromium_native_manifest(Path::new("/usr/bin/vortex"), Some("abcdefghijklmnopabcdefghijklmnop"));
        assert_eq!(manifest["name"], NATIVE_HOST_NAME);
        assert_eq!(
            manifest["allowed_origins"][0],
            "chrome-extension://abcdefghijklmnopabcdefghijklmnop/"
        );
    }
}
