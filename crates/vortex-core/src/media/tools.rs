//! vortex-core/src/media/tools.rs
//! Dynamic discovery and managed provisioning of `yt-dlp` and `ffmpeg` binaries.
//! Checks bundled executable directory, `~/.vortex/bin`, and system paths.

use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::Command;

use crate::persistence::vortex_data_dir;

pub fn managed_bin_dir() -> PathBuf {
    vortex_data_dir().join("bin")
}

fn exe_name(base: &str) -> String {
    if cfg!(windows) {
        format!("{}.exe", base)
    } else {
        base.to_string()
    }
}

fn candidate_paths(base: &str) -> Vec<PathBuf> {
    let name = exe_name(base);
    let mut out = Vec::new();

    // 1. Bundled alongside the vortex binary (installer / portable bundle)
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            out.push(dir.join(&name));
            out.push(dir.join("bin").join(&name));
        }
    }

    // 2. Vortex managed tools directory (~/.vortex/bin)
    out.push(managed_bin_dir().join(&name));

    // 3. System / package-manager paths
    out.push(PathBuf::from(&name));
    #[cfg(not(windows))]
    {
        out.push(PathBuf::from(format!("/opt/homebrew/bin/{}", base)));
        out.push(PathBuf::from(format!("/usr/local/bin/{}", base)));
        out.push(PathBuf::from(format!("/usr/bin/{}", base)));
        if let Ok(home) = std::env::var("HOME") {
            out.push(PathBuf::from(format!("{}/.local/bin/{}", home, base)));
            out.push(PathBuf::from(format!(
                "{}/.local/share/uv/tools/{}/bin/{}",
                home, base, base
            )));
            out.push(PathBuf::from(format!("{}/.cargo/bin/{}", home, base)));
        }
    }

    out
}

fn is_executable_working(path: &Path, version_flag: &str) -> bool {
    Command::new(path)
        .arg(version_flag)
        .output()
        .is_ok_and(|o| o.status.success())
}

/// Finds a working `yt-dlp` binary across bundled, managed, and system paths.
pub fn find_yt_dlp() -> Option<PathBuf> {
    for p in candidate_paths("yt-dlp") {
        if (p.is_absolute() && !p.exists()) || !is_executable_working(&p, "--version") {
            continue;
        }
        return Some(p);
    }
    None
}

/// Finds a working `ffmpeg` binary across bundled, managed, and system paths.
pub fn find_ffmpeg() -> Option<PathBuf> {
    for p in candidate_paths("ffmpeg") {
        if (p.is_absolute() && !p.exists()) || !is_executable_working(&p, "-version") {
            continue;
        }
        return Some(p);
    }
    None
}

/// Official `yt-dlp` release download URL for the current OS and CPU architecture.
pub fn yt_dlp_download_url() -> Option<&'static str> {
    if cfg!(target_os = "windows") {
        Some("https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe")
    } else if cfg!(target_os = "macos") {
        Some("https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_macos")
    } else if cfg!(target_os = "linux") {
        if cfg!(target_arch = "aarch64") {
            Some("https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux_aarch64")
        } else {
            Some("https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux")
        }
    } else {
        None
    }
}

/// Ensures `yt-dlp` is available, downloading the official binary into `~/.vortex/bin/` if missing.
pub fn ensure_yt_dlp() -> Result<PathBuf, String> {
    if let Some(existing) = find_yt_dlp() {
        return Ok(existing);
    }
    let url = yt_dlp_download_url()
        .ok_or_else(|| "Unsupported OS/architecture for automatic yt-dlp download".to_string())?;

    let bin_dir = managed_bin_dir();
    fs::create_dir_all(&bin_dir).map_err(|e| format!("Failed to create {}: {}", bin_dir.display(), e))?;
    let dest = bin_dir.join(exe_name("yt-dlp"));
    let tmp = bin_dir.join(format!("{}.tmp", exe_name("yt-dlp")));

    let resp = minreq::get(url)
        .with_header("User-Agent", "VortexStudio/2.0")
        .with_timeout(60)
        .send()
        .map_err(|e| format!("Failed to download yt-dlp: {}", e))?;

    if resp.status_code < 200 || resp.status_code >= 300 {
        return Err(format!("yt-dlp download returned HTTP {}", resp.status_code));
    }

    let bytes = resp.as_bytes();
    if bytes.len() < 100_000 {
        return Err("Downloaded yt-dlp binary looks incomplete".into());
    }

    {
        let mut f = File::create(&tmp).map_err(|e| format!("Create {}: {}", tmp.display(), e))?;
        f.write_all(bytes)
            .map_err(|e| format!("Write {}: {}", tmp.display(), e))?;
    }

    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(&tmp, fs::Permissions::from_mode(0o755));
    }

    fs::rename(&tmp, &dest).map_err(|e| format!("Rename yt-dlp binary: {}", e))?;
    if is_executable_working(&dest, "--version") {
        Ok(dest)
    } else {
        Err("Downloaded yt-dlp failed verification".into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_tool_candidate_paths_and_url() {
        let cands = candidate_paths("yt-dlp");
        assert!(cands.iter().any(|p| p.ends_with(exe_name("yt-dlp"))));
        assert!(yt_dlp_download_url().is_some());
    }
}
