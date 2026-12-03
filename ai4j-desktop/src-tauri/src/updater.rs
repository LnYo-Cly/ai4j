use std::path::PathBuf;
use std::process::Command;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use tauri::AppHandle;

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[cfg(target_os = "windows")]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

const GITHUB_RELEASES_API: &str = "https://api.github.com/repos/LnYo-Cly/ai4j/releases?per_page=15";
const GITHUB_RELEASES_WEB: &str = "https://github.com/LnYo-Cly/ai4j/releases";

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateCheckResult {
    pub current_version: String,
    pub latest_version: String,
    pub has_update: bool,
    pub release_name: String,
    pub release_notes: String,
    pub release_url: String,
    pub download_url: String,
    pub published_at: Option<String>,
    pub source: String,
}

#[derive(Debug, Deserialize)]
struct GithubAsset {
    name: String,
    browser_download_url: String,
}

#[derive(Debug, Deserialize)]
struct GithubRelease {
    tag_name: String,
    name: Option<String>,
    body: Option<String>,
    html_url: String,
    draft: bool,
    published_at: Option<String>,
    #[serde(default)]
    assets: Vec<GithubAsset>,
}

#[tauri::command]
pub async fn check_app_update(app: AppHandle) -> Result<UpdateCheckResult, String> {
    let current_version = app.package_info().version.to_string();
    let user_agent = format!("AI4J-Studio/{}", current_version);

    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(12))
        .user_agent(user_agent)
        .build()
        .map_err(|err| format!("Failed to initialize HTTP client: {}", err))?;

    let response = client
        .get(GITHUB_RELEASES_API)
        .header("Accept", "application/vnd.github+json")
        .send()
        .await
        .map_err(|err| format!("Failed to reach GitHub Releases: {}", err))?;

    if !response.status().is_success() {
        return Err(format!(
            "GitHub Releases API returned HTTP {}",
            response.status().as_u16()
        ));
    }

    let releases: Vec<GithubRelease> = response
        .json()
        .await
        .map_err(|err| format!("Failed to parse GitHub Releases payload: {}", err))?;

    let target = releases
        .into_iter()
        .filter(|r| !r.draft)
        .find(|r| r.tag_name.starts_with("studio-v"));

    let Some(release) = target else {
        return Ok(UpdateCheckResult {
            current_version: current_version.clone(),
            latest_version: current_version,
            has_update: false,
            release_name: "AI4J Studio".to_string(),
            release_notes: String::new(),
            release_url: GITHUB_RELEASES_WEB.to_string(),
            download_url: GITHUB_RELEASES_WEB.to_string(),
            published_at: None,
            source: "github-releases".to_string(),
        });
    };

    let latest_version = normalize_version(&release.tag_name);
    let has_update = is_newer_version(&latest_version, &current_version);
    let download_url = pick_platform_asset(&release.assets)
        .unwrap_or_else(|| release.html_url.clone());

    Ok(UpdateCheckResult {
        current_version,
        latest_version,
        has_update,
        release_name: release
            .name
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| release.tag_name.clone()),
        release_notes: release.body.unwrap_or_default(),
        release_url: release.html_url,
        download_url,
        published_at: release.published_at,
        source: "github-releases".to_string(),
    })
}

pub(crate) fn is_allowed_external_http_url(url: &str) -> bool {
    let trimmed = url.trim();
    trimmed.starts_with("https://") || trimmed.starts_with("http://")
}

#[tauri::command]
pub fn open_external_url(url: String) -> Result<(), String> {
    let trimmed = url.trim();
    if !is_allowed_external_http_url(trimmed) {
        return Err("Only http:// or https:// URLs are allowed".to_string());
    }
    open_with_os(trimmed)
}

#[tauri::command]
pub fn open_logs_dir() -> Result<String, String> {
    let home = resolve_user_home()
        .ok_or_else(|| "Unable to resolve user home directory".to_string())?;
    let log_dir = home.join(".ai4j");
    std::fs::create_dir_all(&log_dir)
        .map_err(|err| format!("Failed to create log directory: {}", err))?;
    let path_str = log_dir.to_string_lossy().to_string();
    open_with_os(&path_str)?;
    Ok(path_str)
}

fn open_with_os(target: &str) -> Result<(), String> {
    #[cfg(target_os = "windows")]
    let status = {
        let mut cmd = if is_allowed_external_http_url(target) {
            // Invoke ShellExecute directly via url.dll so query strings with '&' are never split by cmd.exe.
            let mut c = Command::new("rundll32");
            c.args(["url.dll,FileProtocolHandler", target]);
            c
        } else {
            let mut c = Command::new("explorer");
            c.arg(target);
            c
        };
        cmd.creation_flags(CREATE_NO_WINDOW);
        cmd.spawn()
            .map_err(|err| format!("Failed to open '{}': {}", target, err))
    };

    #[cfg(target_os = "macos")]
    let status = Command::new("open")
        .arg(target)
        .spawn()
        .map_err(|err| format!("Failed to open '{}': {}", target, err));

    #[cfg(all(unix, not(target_os = "macos")))]
    let status = Command::new("xdg-open")
        .arg(target)
        .spawn()
        .map_err(|err| format!("Failed to open '{}': {}", target, err));

    status.map(|_| ())
}

fn resolve_user_home() -> Option<PathBuf> {
    #[cfg(target_os = "windows")]
    {
        std::env::var_os("USERPROFILE")
            .map(PathBuf::from)
            .or_else(|| std::env::var_os("HOME").map(PathBuf::from))
    }
    #[cfg(not(target_os = "windows"))]
    {
        std::env::var_os("HOME").map(PathBuf::from)
    }
}

fn normalize_version(tag: &str) -> String {
    let trimmed = tag.trim();
    let stripped = trimmed
        .strip_prefix("studio-v")
        .or_else(|| trimmed.strip_prefix("studio-"))
        .or_else(|| trimmed.strip_prefix('v'))
        .unwrap_or(trimmed);
    stripped.to_string()
}

fn parse_semver(ver: &str) -> (u64, u64, u64) {
    let core = ver.split('-').next().unwrap_or(ver);
    let mut parts = core.split('.');
    let major = parts.next().and_then(|s| s.parse().ok()).unwrap_or(0);
    let minor = parts.next().and_then(|s| s.parse().ok()).unwrap_or(0);
    let patch = parts.next().and_then(|s| s.parse().ok()).unwrap_or(0);
    (major, minor, patch)
}

fn is_newer_version(candidate: &str, current: &str) -> bool {
    let cand = parse_semver(candidate);
    let curr = parse_semver(current);
    if cand != curr {
        return cand > curr;
    }
    // Same numeric version: stable beats pre-release (e.g., 0.1.0 > 0.1.0-rc.1)
    !candidate.contains('-') && current.contains('-')
}

fn pick_platform_asset(assets: &[GithubAsset]) -> Option<String> {
    #[cfg(target_os = "windows")]
    let suffixes: &[&str] = &["-setup.exe", ".msi", ".exe"];

    #[cfg(target_os = "macos")]
    let suffixes: &[&str] = &[".dmg", ".app.tar.gz"];

    #[cfg(all(unix, not(target_os = "macos")))]
    let suffixes: &[&str] = &[".AppImage", ".deb", ".rpm"];

    for suffix in suffixes {
        if let Some(asset) = assets
            .iter()
            .find(|a| a.name.to_lowercase().ends_with(&suffix.to_lowercase()))
        {
            return Some(asset.browser_download_url.clone());
        }
    }
    None
}
