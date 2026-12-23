//! vortex-core/src/updater.rs
//! Dynamic cross-platform self-updater using GitHub Releases API.
//! Performs in-place binary replacement (zero-hassle after initial OS permission)
//! with silent installer/escalation fallback when installed in a system-protected directory.

use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use serde::Deserialize;

use crate::persistence::vortex_data_dir;

pub const DEFAULT_GITHUB_REPO: &str = "firoze-hossain/vortex";

#[derive(Clone, Debug, Deserialize)]
pub struct ReleaseAsset {
    pub name: String,
    pub browser_download_url: String,
    #[serde(default)]
    pub size: u64,
}

#[derive(Clone, Debug, Deserialize)]
struct GitHubRelease {
    tag_name: String,
    #[serde(default)]
    html_url: String,
    #[serde(default)]
    body: String,
    #[serde(default)]
    assets: Vec<ReleaseAsset>,
}

#[derive(Clone, Debug)]
pub struct UpdateInfo {
    pub current_version: String,
    pub latest_version: String,
    pub release_url: String,
    pub release_notes: String,
    pub asset: ReleaseAsset,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum UpdateOutcome {
    ReplacedInPlace { new_version: String, path: PathBuf },
    LaunchedInstaller { new_version: String, installer_path: PathBuf },
    StagedForUser { new_version: String, path: PathBuf },
}

pub fn configured_repo() -> String {
    std::env::var("VORTEX_UPDATE_REPO")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| DEFAULT_GITHUB_REPO.to_string())
}

/// Parses `v1.2.3` or `1.2.3` (ignoring pre-release suffixes like `-beta.1`) into `(major, minor, patch)`.
pub fn parse_semver(version: &str) -> Option<(u64, u64, u64)> {
    let clean = version.trim().trim_start_matches(['v', 'V']);
    let core = clean.split(['-', '+']).next()?;
    let mut parts = core.split('.');
    let major = parts.next()?.parse::<u64>().ok()?;
    let minor = parts.next().unwrap_or("0").parse::<u64>().ok()?;
    let patch = parts.next().unwrap_or("0").parse::<u64>().ok()?;
    Some((major, minor, patch))
}

pub fn is_newer_version(current: &str, latest: &str) -> bool {
    match (parse_semver(current), parse_semver(latest)) {
        (Some(c), Some(l)) => l > c,
        _ => false,
    }
}

/// Selects the best self-update asset for `(os, arch)`.
/// Prefers direct binary / tarball for silent in-place replacement (avoids re-prompting Gatekeeper/SmartScreen),
/// falling back to OS installer packages (`.exe`, `.msi`, `.deb`, `.rpm`, `.dmg`).
pub fn select_asset_for_platform<'a>(
    assets: &'a [ReleaseAsset],
    os: &str,
    arch: &str,
) -> Option<&'a ReleaseAsset> {
    let arch_aliases: &[&str] = match arch {
        "x86_64" => &["x86_64", "amd64", "x64"],
        "aarch64" => &["aarch64", "arm64"],
        _ => &[arch],
    };

    let matches_arch = |name: &str| -> bool {
        let low = name.to_ascii_lowercase();
        arch_aliases.iter().any(|a| low.contains(a))
    };

    let find_matching = |preds: &[&str], exclude: &[&str]| -> Option<&'a ReleaseAsset> {
        // First pass: exact OS + arch match
        if let Some(a) = assets.iter().find(|a| {
            let low = a.name.to_ascii_lowercase();
            preds.iter().all(|p| low.contains(p))
                && !exclude.iter().any(|e| low.contains(e))
                && matches_arch(&low)
        }) {
            return Some(a);
        }
        // Second pass: OS match without strict arch token
        assets.iter().find(|a| {
            let low = a.name.to_ascii_lowercase();
            preds.iter().all(|p| low.contains(p)) && !exclude.iter().any(|e| low.contains(e))
        })
    };

    match os {
        "windows" => find_matching(&["windows", ".exe"], &["setup", "installer", ".msi"])
            .or_else(|| find_matching(&["windows", "setup", ".exe"], &[]))
            .or_else(|| find_matching(&["windows", ".msi"], &[])),
        "macos" => find_matching(&["macos", ".tar.gz"], &[])
            .or_else(|| find_matching(&["macos", ".dmg"], &[])),
        "linux" => find_matching(&["linux", ".tar.gz"], &[])
            .or_else(|| find_matching(&["linux"], &[".deb", ".rpm", ".tar", ".zip"]))
            .or_else(|| find_matching(&[".deb"], &[])),
        _ => None,
    }
}

/// Checks GitHub Releases `/latest` for a newer version matching the current OS/architecture.
pub fn check_for_update(repo: &str, current_version: &str) -> Result<Option<UpdateInfo>, String> {
    let url = format!("https://api.github.com/repos/{}/releases/latest", repo.trim());
    let resp = minreq::get(&url)
        .with_header("User-Agent", format!("VortexStudio/{}", current_version))
        .with_header("Accept", "application/vnd.github+json")
        .with_timeout(10)
        .send()
        .map_err(|e| format!("Update check failed: {}", e))?;

    if resp.status_code == 404 {
        return Ok(None);
    }
    if resp.status_code < 200 || resp.status_code >= 300 {
        return Err(format!("GitHub API HTTP {}", resp.status_code));
    }

    let release: GitHubRelease = serde_json::from_slice(resp.as_bytes())
        .map_err(|e| format!("Invalid GitHub release JSON: {}", e))?;

    if !is_newer_version(current_version, &release.tag_name) {
        return Ok(None);
    }

    let asset = select_asset_for_platform(
        &release.assets,
        std::env::consts::OS,
        std::env::consts::ARCH,
    )
    .cloned()
    .ok_or_else(|| {
        format!(
            "No compatible release asset found for {}/{} in {}",
            std::env::consts::OS,
            std::env::consts::ARCH,
            release.tag_name
        )
    })?;

    Ok(Some(UpdateInfo {
        current_version: current_version.to_string(),
        latest_version: release.tag_name.trim_start_matches(['v', 'V']).to_string(),
        release_url: release.html_url,
        release_notes: release.body,
        asset,
    }))
}

/// Downloads the update asset and applies it seamlessly (in-place binary swap when writable).
pub fn download_and_apply_update(info: &UpdateInfo) -> Result<UpdateOutcome, String> {
    let updates_dir = vortex_data_dir().join("updates");
    fs::create_dir_all(&updates_dir).map_err(|e| format!("Create updates dir: {}", e))?;
    let download_path = updates_dir.join(&info.asset.name);

    let resp = minreq::get(&info.asset.browser_download_url)
        .with_header("User-Agent", "VortexStudio-Updater/2.0")
        .with_timeout(120)
        .send()
        .map_err(|e| format!("Download update failed: {}", e))?;

    if resp.status_code < 200 || resp.status_code >= 300 {
        return Err(format!("Update download HTTP {}", resp.status_code));
    }
    let bytes = resp.as_bytes();
    if bytes.len() < 10_000 {
        return Err("Downloaded update payload is unexpectedly small".into());
    }
    {
        let mut f = File::create(&download_path).map_err(|e| format!("Write update: {}", e))?;
        f.write_all(bytes).map_err(|e| format!("Write update bytes: {}", e))?;
    }

    let exe = std::env::current_exe().map_err(|e| format!("current_exe failed: {}", e))?;
    let low_name = info.asset.name.to_ascii_lowercase();

    // Case 1: Tarball (.tar.gz) on macOS / Linux -> extract `vortex` binary and swap in-place
    if low_name.ends_with(".tar.gz") {
        let extract_dir = updates_dir.join("extracted");
        let _ = fs::remove_dir_all(&extract_dir);
        fs::create_dir_all(&extract_dir).map_err(|e| e.to_string())?;
        let status = Command::new("tar")
            .args([
                "-xzf",
                &download_path.to_string_lossy(),
                "-C",
                &extract_dir.to_string_lossy(),
            ])
            .status()
            .map_err(|e| format!("tar extraction failed: {}", e))?;
        if !status.success() {
            return Err("tar failed to extract update archive".into());
        }
        let new_bin = find_extracted_binary(&extract_dir, "vortex")
            .ok_or_else(|| "Extracted archive does not contain `vortex` binary".to_string())?;
        return apply_binary_replacement(&new_bin, &exe, &info.latest_version);
    }

    // Case 2: Windows Setup .exe or .msi
    if cfg!(target_os = "windows") && (low_name.contains("setup") || low_name.ends_with(".msi")) {
        if low_name.ends_with(".msi") {
            Command::new("msiexec")
                .args(["/i", &download_path.to_string_lossy(), "/passive", "/norestart"])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|e| format!("msiexec launch failed: {}", e))?;
        } else {
            Command::new(&download_path)
                .args(["/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|e| format!("Installer launch failed: {}", e))?;
        }
        return Ok(UpdateOutcome::LaunchedInstaller {
            new_version: info.latest_version.clone(),
            installer_path: download_path,
        });
    }

    // Case 3: Direct raw binary (`vortex-windows-x86_64.exe` or `vortex-linux-x86_64`)
    if !low_name.ends_with(".deb") && !low_name.ends_with(".rpm") && !low_name.ends_with(".dmg") {
        return apply_binary_replacement(&download_path, &exe, &info.latest_version);
    }

    Ok(UpdateOutcome::StagedForUser {
        new_version: info.latest_version.clone(),
        path: download_path,
    })
}

fn find_extracted_binary(dir: &Path, name: &str) -> Option<PathBuf> {
    let direct = dir.join(name);
    if direct.is_file() {
        return Some(direct);
    }
    if let Ok(entries) = fs::read_dir(dir) {
        for entry in entries.flatten() {
            let p = entry.path();
            if p.is_dir() {
                if let Some(found) = find_extracted_binary(&p, name) {
                    return Some(found);
                }
            } else if p.file_name().and_then(|s| s.to_str()) == Some(name) {
                return Some(p);
            }
        }
    }
    None
}

fn apply_binary_replacement(
    new_bin: &Path,
    target_exe: &Path,
    new_version: &str,
) -> Result<UpdateOutcome, String> {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(new_bin, fs::Permissions::from_mode(0o755));
    }

    // On macOS, strip quarantine attribute so unsigned updated binary runs without re-prompting
    #[cfg(target_os = "macos")]
    {
        let _ = Command::new("xattr")
            .args(["-d", "com.apple.quarantine"])
            .arg(new_bin)
            .status();
    }

    #[cfg(windows)]
    {
        let old_path = target_exe.with_extension("exe.old");
        let _ = fs::remove_file(&old_path);
        if fs::rename(target_exe, &old_path).is_ok() {
            if fs::copy(new_bin, target_exe).is_ok() {
                return Ok(UpdateOutcome::ReplacedInPlace {
                    new_version: new_version.to_string(),
                    path: target_exe.to_path_buf(),
                });
            }
            let _ = fs::rename(&old_path, target_exe);
        }
    }

    #[cfg(unix)]
    {
        let staged = target_exe.with_extension("vortexnew");
        if fs::copy(new_bin, &staged).is_ok() {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&staged, fs::Permissions::from_mode(0o755));
            if fs::rename(&staged, target_exe).is_ok() {
                return Ok(UpdateOutcome::ReplacedInPlace {
                    new_version: new_version.to_string(),
                    path: target_exe.to_path_buf(),
                });
            }
            let _ = fs::remove_file(&staged);
        }

        // System-owned install path (e.g. /usr/bin/vortex): try pkexec on Linux
        #[cfg(target_os = "linux")]
        {
            if Command::new("pkexec")
                .args(["install", "-m", "755"])
                .arg(new_bin)
                .arg(target_exe)
                .status()
                .is_ok_and(|s| s.success())
            {
                return Ok(UpdateOutcome::ReplacedInPlace {
                    new_version: new_version.to_string(),
                    path: target_exe.to_path_buf(),
                });
            }
        }
    }

    Ok(UpdateOutcome::StagedForUser {
        new_version: new_version.to_string(),
        path: new_bin.to_path_buf(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_semver_comparison_and_asset_selection() {
        assert_eq!(parse_semver("v1.2.3"), Some((1, 2, 3)));
        assert_eq!(parse_semver("1.0.0"), Some((1, 0, 0)));
        assert!(is_newer_version("0.1.0", "v1.0.0"));
        assert!(is_newer_version("1.0.0", "1.0.1"));
        assert!(!is_newer_version("1.0.0", "1.0.0"));
        assert!(!is_newer_version("2.0.0", "1.9.9"));

        let assets = vec![
            ReleaseAsset {
                name: "vortex-windows-x86_64.exe".into(),
                browser_download_url: "https://example.com/win.exe".into(),
                size: 100,
            },
            ReleaseAsset {
                name: "VortexStudio-Setup-1.0.0-windows-x86_64.exe".into(),
                browser_download_url: "https://example.com/setup.exe".into(),
                size: 200,
            },
            ReleaseAsset {
                name: "vortex-macos-aarch64.tar.gz".into(),
                browser_download_url: "https://example.com/mac.tar.gz".into(),
                size: 100,
            },
            ReleaseAsset {
                name: "vortex-linux-x86_64.tar.gz".into(),
                browser_download_url: "https://example.com/linux.tar.gz".into(),
                size: 100,
            },
        ];

        assert_eq!(
            select_asset_for_platform(&assets, "windows", "x86_64").unwrap().name,
            "vortex-windows-x86_64.exe"
        );
        assert_eq!(
            select_asset_for_platform(&assets, "macos", "aarch64").unwrap().name,
            "vortex-macos-aarch64.tar.gz"
        );
        assert_eq!(
            select_asset_for_platform(&assets, "linux", "x86_64").unwrap().name,
            "vortex-linux-x86_64.tar.gz"
        );
    }
}
