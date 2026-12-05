use std::cmp::Ordering;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tauri::{AppHandle, Emitter, Manager};
use tauri_plugin_updater::UpdaterExt;

use crate::proxy_config::{self, UpdateProxyPolicy};

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[cfg(target_os = "windows")]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

const GITHUB_RELEASES_API: &str = "https://api.github.com/repos/LnYo-Cly/ai4j/releases?per_page=30";
const GITHUB_RELEASES_WEB: &str = "https://github.com/LnYo-Cly/ai4j/releases";
const ALLOWED_DOWNLOAD_PREFIX: &str = "https://github.com/LnYo-Cly/ai4j/releases/download/";
const UPDATE_PROGRESS_EVENT: &str = "studio://update-progress";

#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ReleaseEntry {
    pub version: String,
    pub tag_name: String,
    pub name: String,
    pub body: String,
    pub html_url: String,
    pub download_url: Option<String>,
    pub published_at: Option<String>,
}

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
    pub releases: Vec<ReleaseEntry>,
    pub sha256_sums_url: Option<String>,
    pub can_auto_install: bool,
    pub seamless_updater_ready: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateProgressEvent {
    pub stage: String,
    pub downloaded_bytes: u64,
    pub total_bytes: Option<u64>,
    pub percent: Option<u8>,
    pub message: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InstallUpdateOutcome {
    pub action: String,
    pub file_path: String,
    pub sha256: String,
    pub verified: bool,
}

#[derive(Debug, Clone, Deserialize)]
struct GithubAsset {
    name: String,
    browser_download_url: String,
}

#[derive(Debug, Clone, Deserialize)]
struct GithubRelease {
    tag_name: String,
    name: Option<String>,
    body: Option<String>,
    html_url: String,
    draft: bool,
    #[serde(default)]
    prerelease: bool,
    published_at: Option<String>,
    #[serde(default)]
    assets: Vec<GithubAsset>,
}

#[tauri::command]
pub fn get_app_version(app: AppHandle) -> String {
    app.package_info().version.to_string()
}

#[tauri::command]
pub async fn check_app_update(app: AppHandle) -> Result<UpdateCheckResult, String> {
    let current_version = app.package_info().version.to_string();
    let user_agent = format!("AI4J-Studio/{}", current_version);
    let proxy_policy = proxy_config::resolve_update_proxy_policy();

    let builder = reqwest::Client::builder()
        .timeout(Duration::from_secs(12))
        .user_agent(user_agent);
    let client = proxy_config::apply_to_reqwest_builder(builder, &proxy_policy)?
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

    let mut result = build_update_check_result(&current_version, releases);
    result.seamless_updater_ready = is_native_updater_configured(&app);
    Ok(result)
}

pub(crate) fn is_native_updater_configured(app: &AppHandle) -> bool {
    app.config()
        .plugins
        .0
        .get("updater")
        .and_then(|cfg| cfg.get("pubkey"))
        .and_then(|v| v.as_str())
        .map(|s| !s.trim().is_empty())
        .unwrap_or(false)
}

fn build_update_check_result(
    current_version: &str,
    releases: Vec<GithubRelease>,
) -> UpdateCheckResult {
    let allow_prerelease = current_version.contains('-');
    let mut studio_releases: Vec<(String, GithubRelease)> = releases
        .into_iter()
        .filter(|r| !r.draft && r.tag_name.starts_with("studio-v"))
        .filter(|r| allow_prerelease || !r.prerelease)
        .map(|r| (normalize_version(&r.tag_name), r))
        .collect();

    studio_releases.sort_by(|(va, _), (vb, _)| compare_semver(vb, va));

    let Some((latest_version, latest_release)) = studio_releases.first().cloned() else {
        return UpdateCheckResult {
            current_version: current_version.to_string(),
            latest_version: current_version.to_string(),
            has_update: false,
            release_name: "AI4J Studio".to_string(),
            release_notes: String::new(),
            release_url: GITHUB_RELEASES_WEB.to_string(),
            download_url: GITHUB_RELEASES_WEB.to_string(),
            published_at: None,
            source: "github-releases".to_string(),
            releases: Vec::new(),
            sha256_sums_url: None,
            can_auto_install: false,
            seamless_updater_ready: false,
        };
    };

    let has_update = is_newer_version(&latest_version, current_version);
    let picked_asset = pick_platform_asset(&latest_release.assets);
    let can_auto_install = picked_asset
        .as_deref()
        .is_some_and(is_allowed_release_download_url);
    let download_url = picked_asset.unwrap_or_else(|| latest_release.html_url.clone());
    let sha256_sums_url = pick_sha256_sums_asset(&latest_release.assets);

    let newer_releases: Vec<ReleaseEntry> = studio_releases
        .into_iter()
        .filter(|(ver, _)| is_newer_version(ver, current_version))
        .map(|(ver, rel)| ReleaseEntry {
            version: ver,
            tag_name: rel.tag_name.clone(),
            name: rel
                .name
                .filter(|s| !s.trim().is_empty())
                .unwrap_or(rel.tag_name),
            body: rel.body.unwrap_or_default(),
            html_url: rel.html_url,
            download_url: pick_platform_asset(&rel.assets),
            published_at: rel.published_at,
        })
        .collect();

    UpdateCheckResult {
        current_version: current_version.to_string(),
        latest_version,
        has_update,
        release_name: latest_release
            .name
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| latest_release.tag_name.clone()),
        release_notes: latest_release.body.unwrap_or_default(),
        release_url: latest_release.html_url,
        download_url,
        published_at: latest_release.published_at,
        source: "github-releases".to_string(),
        releases: newer_releases,
        sha256_sums_url,
        can_auto_install,
        seamless_updater_ready: false,
    }
}

async fn try_native_tauri_updater(
    app: &AppHandle,
    proxy_policy: &UpdateProxyPolicy,
) -> Option<Result<InstallUpdateOutcome, String>> {
    if !is_native_updater_configured(app) {
        return None;
    }

    let mut builder = app.updater_builder();
    match proxy_policy {
        UpdateProxyPolicy::Direct => {
            builder = builder.no_proxy();
        }
        UpdateProxyPolicy::Custom(raw_url) => {
            if let Ok(parsed) = tauri::Url::parse(raw_url) {
                builder = builder.proxy(parsed);
            }
        }
        UpdateProxyPolicy::SystemAuto => {}
    }

    let updater = match builder.build() {
        Ok(u) => u,
        Err(_) => return None,
    };

    let update = match updater.check().await {
        Ok(Some(u)) => u,
        Ok(None) => return None,
        Err(_) => return None,
    };

    emit_progress(app, "downloading", 0, None, Some(0), None);
    let app_chunk = app.clone();
    let app_finish = app.clone();
    let daemon_stopped = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
    let daemon_stopped_finish = std::sync::Arc::clone(&daemon_stopped);
    let mut downloaded: u64 = 0;
    let mut last_emit = Instant::now();
    let mut last_percent: Option<u8> = Some(0);

    let install_res = update
        .download_and_install(
            move |chunk_len, content_len| {
                downloaded = downloaded.saturating_add(chunk_len as u64);
                let percent = content_len.and_then(|total| {
                    downloaded
                        .saturating_mul(100)
                        .checked_div(total)
                        .map(|p| p.min(100) as u8)
                });
                if last_emit.elapsed() >= Duration::from_millis(80) || percent != last_percent {
                    emit_progress(&app_chunk, "downloading", downloaded, content_len, percent, None);
                    last_emit = Instant::now();
                    last_percent = percent;
                }
            },
            move || {
                emit_progress(&app_finish, "installing", 0, None, Some(100), None);
                crate::mark_quitting();
                if let Some(state) = app_finish.try_state::<crate::DaemonProcessState>() {
                    state.stop();
                    daemon_stopped_finish.store(true, std::sync::atomic::Ordering::SeqCst);
                }
            },
        )
        .await;

    match install_res {
        Ok(()) => {
            let app_restart = app.clone();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(350));
                app_restart.restart();
            });
            Some(Ok(InstallUpdateOutcome {
                action: "restarting".to_string(),
                file_path: "tauri-updater".to_string(),
                sha256: String::new(),
                verified: true,
            }))
        }
        Err(err) => {
            crate::clear_quitting();
            if daemon_stopped.load(std::sync::atomic::Ordering::SeqCst) {
                let app_recover = app.clone();
                let _ = tauri::async_runtime::spawn_blocking(move || {
                    if !crate::is_quitting() {
                        if let Some(state) = app_recover.try_state::<crate::DaemonProcessState>() {
                            let _ = state.start(&app_recover);
                        }
                    }
                })
                .await;
            }
            Some(Err(format!("Seamless update install failed: {}", err)))
        }
    }
}

#[tauri::command]
pub async fn download_and_install_update(
    app: AppHandle,
    download_url: String,
    version: String,
    sha256_sums_url: Option<String>,
) -> Result<InstallUpdateOutcome, String> {
    let proxy_policy = proxy_config::resolve_update_proxy_policy();
    if let Some(native_outcome) = try_native_tauri_updater(&app, &proxy_policy).await {
        if native_outcome.is_ok() {
            return native_outcome;
        }
        // If signed native updater fails (e.g. latest.json not yet propagated), fall through to SHA-256 installer fallback
    }

    let trimmed_url = download_url.trim();
    if !is_allowed_release_download_url(trimmed_url) {
        return Err(
            "Download URL is not an allowed AI4J Studio GitHub Release asset URL".to_string(),
        );
    }

    let trimmed_sums_url = sha256_sums_url
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    if let Some(ref sums_url) = trimmed_sums_url {
        if !is_allowed_release_download_url(sums_url) {
            return Err("SHA256SUMS URL is not an allowed AI4J Studio Release URL".to_string());
        }
    }

    let asset_filename = extract_url_filename(trimmed_url)
        .ok_or_else(|| "Unable to determine installer filename from download URL".to_string())?;
    let safe_version = sanitize_path_token(&version, "latest");
    let safe_filename = sanitize_path_token(&asset_filename, "ai4j-studio-installer");

    let update_dir = std::env::temp_dir()
        .join("ai4j-studio-updates")
        .join(&safe_version);
    fs::create_dir_all(&update_dir)
        .map_err(|err| format!("Failed to prepare update directory: {}", err))?;

    let target_path = update_dir.join(&safe_filename);
    let part_path = update_dir.join(format!("{}.part", safe_filename));

    let current_version = app.package_info().version.to_string();
    let user_agent = format!("AI4J-Studio/{}", current_version);

    let client_builder = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(15))
        .timeout(Duration::from_secs(600))
        .user_agent(&user_agent);
    let client = proxy_config::apply_to_reqwest_builder(client_builder, &proxy_policy)?
        .build()
        .map_err(|err| format!("Failed to initialize download HTTP client: {}", err))?;

    emit_progress(&app, "downloading", 0, None, Some(0), None);

    let mut response = client
        .get(trimmed_url)
        .send()
        .await
        .map_err(|err| format!("Failed to download update package: {}", err))?;

    if !response.status().is_success() {
        return Err(format!(
            "Update package download failed with HTTP {}",
            response.status().as_u16()
        ));
    }

    let total_bytes = response.content_length();
    let mut file = File::create(&part_path)
        .map_err(|err| format!("Failed to create temporary installer file: {}", err))?;

    let mut hasher = Sha256::new();
    let mut downloaded_bytes: u64 = 0;
    let mut last_emit = Instant::now();
    let mut last_percent: Option<u8> = Some(0);

    loop {
        let next_chunk = response.chunk().await;
        match next_chunk {
            Ok(Some(chunk)) => {
                if let Err(err) = file.write_all(&chunk) {
                    drop(file);
                    let _ = fs::remove_file(&part_path);
                    return Err(format!("Failed to write update installer to disk: {}", err));
                }
                hasher.update(&chunk);
                downloaded_bytes = downloaded_bytes.saturating_add(chunk.len() as u64);

                let percent = total_bytes.and_then(|total| {
                    downloaded_bytes
                        .saturating_mul(100)
                        .checked_div(total)
                        .map(|p| p.min(100) as u8)
                });

                if last_emit.elapsed() >= Duration::from_millis(80) || percent != last_percent {
                    emit_progress(&app, "downloading", downloaded_bytes, total_bytes, percent, None);
                    last_emit = Instant::now();
                    last_percent = percent;
                }
            }
            Ok(None) => break,
            Err(err) => {
                drop(file);
                let _ = fs::remove_file(&part_path);
                return Err(format!("Download interrupted: {}", err));
            }
        }
    }

    if let Err(err) = file.flush() {
        drop(file);
        let _ = fs::remove_file(&part_path);
        return Err(format!("Failed to flush update installer: {}", err));
    }
    drop(file);

    emit_progress(
        &app,
        "verifying",
        downloaded_bytes,
        total_bytes,
        Some(100),
        None,
    );

    let actual_sha256 = hex::encode(hasher.finalize());
    let mut verified = false;

    if let Some(sums_url) = trimmed_sums_url {
        let sums_builder = reqwest::Client::builder()
            .timeout(Duration::from_secs(15))
            .user_agent(&user_agent);
        let sums_client = proxy_config::apply_to_reqwest_builder(sums_builder, &proxy_policy)?
            .build()
            .map_err(|err| format!("Failed to initialize checksum HTTP client: {}", err))?;

        let sums_resp = sums_client.get(&sums_url).send().await.map_err(|err| {
            let _ = fs::remove_file(&part_path);
            format!("Failed to download SHA256SUMS.txt for verification: {}", err)
        })?;

        if !sums_resp.status().is_success() {
            let _ = fs::remove_file(&part_path);
            return Err(format!(
                "SHA256SUMS.txt request returned HTTP {}",
                sums_resp.status().as_u16()
            ));
        }

        let sums_text = sums_resp.text().await.map_err(|err| {
            let _ = fs::remove_file(&part_path);
            format!("Failed to read SHA256SUMS.txt: {}", err)
        })?;

        let expected_sha256 =
            find_expected_sha256(&sums_text, &asset_filename).ok_or_else(|| {
                let _ = fs::remove_file(&part_path);
                format!(
                    "SHA256SUMS.txt did not contain a checksum entry for '{}'",
                    asset_filename
                )
            })?;

        if !actual_sha256.eq_ignore_ascii_case(&expected_sha256) {
            let _ = fs::remove_file(&part_path);
            return Err(format!(
                "Installer SHA-256 checksum mismatch (expected {}, got {})",
                expected_sha256, actual_sha256
            ));
        }
        verified = true;
    }

    if target_path.exists() {
        let _ = fs::remove_file(&target_path);
    }
    fs::rename(&part_path, &target_path).map_err(|err| {
        let _ = fs::remove_file(&part_path);
        format!("Failed to finalize downloaded installer: {}", err)
    })?;

    emit_progress(
        &app,
        "installing",
        downloaded_bytes,
        total_bytes,
        Some(100),
        None,
    );

    let action = launch_downloaded_installer(&app, &target_path)?;

    Ok(InstallUpdateOutcome {
        action,
        file_path: target_path.to_string_lossy().to_string(),
        sha256: actual_sha256,
        verified,
    })
}

fn emit_progress(
    app: &AppHandle,
    stage: &str,
    downloaded_bytes: u64,
    total_bytes: Option<u64>,
    percent: Option<u8>,
    message: Option<String>,
) {
    let _ = app.emit(
        UPDATE_PROGRESS_EVENT,
        UpdateProgressEvent {
            stage: stage.to_string(),
            downloaded_bytes,
            total_bytes,
            percent,
            message,
        },
    );
}

fn launch_downloaded_installer(app: &AppHandle, installer_path: &Path) -> Result<String, String> {
    #[cfg(target_os = "windows")]
    {
        crate::mark_quitting();
        if let Some(state) = app.try_state::<crate::DaemonProcessState>() {
            state.stop();
        }

        let ext = installer_path
            .extension()
            .and_then(|s| s.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();

        let spawn_result = if ext == "msi" {
            Command::new("msiexec").arg("/i").arg(installer_path).spawn()
        } else {
            Command::new(installer_path).spawn()
        };

        if let Err(err) = spawn_result {
            crate::clear_quitting();
            let app_recover = app.clone();
            std::thread::spawn(move || {
                if !crate::is_quitting() {
                    if let Some(state) = app_recover.try_state::<crate::DaemonProcessState>() {
                        let _ = state.start(&app_recover);
                    }
                }
            });
            return Err(format!(
                "Failed to launch installer '{}': {}",
                installer_path.display(),
                err
            ));
        }

        let app_exit = app.clone();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(350));
            app_exit.exit(0);
        });

        Ok("restarting".to_string())
    }

    #[cfg(target_os = "macos")]
    {
        Command::new("open")
            .arg(installer_path)
            .spawn()
            .map_err(|err| {
                format!(
                    "Failed to open update package '{}': {}",
                    installer_path.display(),
                    err
                )
            })?;
        emit_progress(app, "opened", 0, None, Some(100), None);
        Ok("opened_package".to_string())
    }

    #[cfg(all(unix, not(target_os = "macos")))]
    {
        use std::os::unix::fs::PermissionsExt;

        let name_lower = installer_path
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();

        if name_lower.ends_with(".appimage") {
            if let Ok(meta) = fs::metadata(installer_path) {
                let mut perms = meta.permissions();
                perms.set_mode(0o755);
                let _ = fs::set_permissions(installer_path, perms);
            }
            let target = installer_path.parent().unwrap_or(installer_path);
            Command::new("xdg-open").arg(target).spawn().map_err(|err| {
                format!(
                    "Failed to reveal AppImage directory '{}': {}",
                    target.display(),
                    err
                )
            })?;
        } else {
            Command::new("xdg-open")
                .arg(installer_path)
                .spawn()
                .map_err(|err| {
                    format!(
                        "Failed to open update package '{}': {}",
                        installer_path.display(),
                        err
                    )
                })?;
        }
        emit_progress(app, "opened", 0, None, Some(100), None);
        Ok("opened_package".to_string())
    }
}

pub(crate) fn is_allowed_external_http_url(url: &str) -> bool {
    let trimmed = url.trim();
    trimmed.starts_with("https://") || trimmed.starts_with("http://")
}

pub(crate) fn is_allowed_release_download_url(url: &str) -> bool {
    let trimmed = url.trim();
    let Some(rest) = trimmed.strip_prefix(ALLOWED_DOWNLOAD_PREFIX) else {
        return false;
    };
    if rest.is_empty()
        || rest.contains("..")
        || rest.contains('\\')
        || rest.contains('?')
        || rest.contains('#')
        || rest.chars().any(|c| c.is_whitespace() || c.is_control())
    {
        return false;
    }
    let mut segments = rest.split('/');
    let tag = segments.next().unwrap_or("");
    let filename = segments.next().unwrap_or("");
    !tag.is_empty() && !filename.is_empty() && segments.next().is_none()
}

fn extract_url_filename(url: &str) -> Option<String> {
    let trimmed = url.trim();
    let segment = trimmed.rsplit('/').next()?;
    if segment.is_empty() || segment == "." || segment == ".." {
        return None;
    }
    Some(segment.to_string())
}

fn sanitize_path_token(raw: &str, fallback: &str) -> String {
    let cleaned: String = raw
        .trim()
        .replace("%20", " ")
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_' | ' ') {
                c
            } else {
                '_'
            }
        })
        .collect();
    let trimmed = cleaned.trim().trim_matches('.');
    if trimmed.is_empty() || trimmed.contains("..") {
        fallback.to_string()
    } else {
        trimmed.to_string()
    }
}

fn normalize_asset_name_key(name: &str) -> String {
    let basename = name.rsplit(['/', '\\']).next().unwrap_or(name).trim();
    basename
        .replace("%20", ".")
        .replace(' ', ".")
        .to_ascii_lowercase()
}

pub(crate) fn find_expected_sha256(sums_text: &str, target_filename: &str) -> Option<String> {
    let target_base = target_filename
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or(target_filename)
        .trim();
    let target_norm = normalize_asset_name_key(target_base);
    let mut normalized_match: Option<String> = None;

    for raw_line in sums_text.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let mut parts = line.splitn(2, char::is_whitespace);
        let digest = parts.next().unwrap_or("").trim();
        let remainder = parts.next().unwrap_or("").trim();
        if digest.len() != 64 || !digest.chars().all(|c| c.is_ascii_hexdigit()) || remainder.is_empty() {
            continue;
        }
        let entry_name = remainder
            .strip_prefix('*')
            .unwrap_or(remainder)
            .strip_prefix("./")
            .unwrap_or_else(|| remainder.strip_prefix('*').unwrap_or(remainder))
            .trim();
        let entry_base = entry_name.rsplit(['/', '\\']).next().unwrap_or(entry_name);

        if entry_base == target_base {
            return Some(digest.to_ascii_lowercase());
        }
        if normalized_match.is_none() && normalize_asset_name_key(entry_base) == target_norm {
            normalized_match = Some(digest.to_ascii_lowercase());
        }
    }

    normalized_match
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
    fs::create_dir_all(&log_dir)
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

fn compare_semver(a: &str, b: &str) -> Ordering {
    let a_core = parse_semver(a);
    let b_core = parse_semver(b);
    match a_core.cmp(&b_core) {
        Ordering::Equal => match (a.contains('-'), b.contains('-')) {
            (false, true) => Ordering::Greater,
            (true, false) => Ordering::Less,
            _ => a.cmp(b),
        },
        ord => ord,
    }
}

fn is_newer_version(candidate: &str, current: &str) -> bool {
    compare_semver(candidate, current) == Ordering::Greater
}

fn pick_sha256_sums_asset(assets: &[GithubAsset]) -> Option<String> {
    assets
        .iter()
        .find(|a| a.name.eq_ignore_ascii_case("SHA256SUMS.txt"))
        .map(|a| a.browser_download_url.clone())
        .filter(|url| is_allowed_release_download_url(url))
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

#[cfg(test)]
mod tests {
    use super::*;

    fn fake_release(tag: &str, body: &str, draft: bool, prerelease: bool) -> GithubRelease {
        GithubRelease {
            tag_name: tag.to_string(),
            name: Some(format!("AI4J Studio {}", tag)),
            body: Some(body.to_string()),
            html_url: format!("https://github.com/LnYo-Cly/ai4j/releases/tag/{}", tag),
            draft,
            prerelease,
            published_at: Some("2026-12-04T08:00:00Z".to_string()),
            assets: vec![
                GithubAsset {
                    name: format!("AI4J.Studio_{}_x64-setup.exe", normalize_version(tag)),
                    browser_download_url: format!(
                        "https://github.com/LnYo-Cly/ai4j/releases/download/{}/AI4J.Studio_{}_x64-setup.exe",
                        tag,
                        normalize_version(tag)
                    ),
                },
                GithubAsset {
                    name: format!("AI4J.Studio_{}_aarch64.dmg", normalize_version(tag)),
                    browser_download_url: format!(
                        "https://github.com/LnYo-Cly/ai4j/releases/download/{}/AI4J.Studio_{}_aarch64.dmg",
                        tag,
                        normalize_version(tag)
                    ),
                },
                GithubAsset {
                    name: format!("ai4j-studio_{}_amd64.AppImage", normalize_version(tag)),
                    browser_download_url: format!(
                        "https://github.com/LnYo-Cly/ai4j/releases/download/{}/ai4j-studio_{}_amd64.AppImage",
                        tag,
                        normalize_version(tag)
                    ),
                },
                GithubAsset {
                    name: "SHA256SUMS.txt".to_string(),
                    browser_download_url: format!(
                        "https://github.com/LnYo-Cly/ai4j/releases/download/{}/SHA256SUMS.txt",
                        tag
                    ),
                },
            ],
        }
    }

    #[test]
    fn release_download_url_allowlist_blocks_foreign_and_traversal_urls() {
        assert!(is_allowed_release_download_url(
            "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.2.0/AI4J.Studio_0.2.0_x64-setup.exe"
        ));
        assert!(is_allowed_release_download_url(
            "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.2.0/SHA256SUMS.txt"
        ));
        assert!(!is_allowed_release_download_url(
            "https://github.com/LnYo-Cly/ai4j/releases/tag/studio-v0.2.0"
        ));
        assert!(!is_allowed_release_download_url(
            "https://evil.example.com/LnYo-Cly/ai4j/releases/download/studio-v0.2.0/a.exe"
        ));
        assert!(!is_allowed_release_download_url(
            "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.2.0/../evil.exe"
        ));
        assert!(!is_allowed_release_download_url(
            "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.2.0/a.exe?foo=bar"
        ));
        assert!(!is_allowed_release_download_url(""));
    }

    #[test]
    fn find_expected_sha256_matches_exact_and_github_dot_normalized_names() {
        let digest_win = "a".repeat(64);
        let digest_linux = "b".repeat(64);
        let sums = format!(
            "# comment\n{}  AI4J Studio_0.2.0_x64-setup.exe\n{} *./ai4j-studio_0.2.0_amd64.AppImage\ninvalid  short.exe\n",
            digest_win, digest_linux
        );

        assert_eq!(
            find_expected_sha256(&sums, "AI4J.Studio_0.2.0_x64-setup.exe"),
            Some(digest_win.clone())
        );
        assert_eq!(
            find_expected_sha256(&sums, "AI4J%20Studio_0.2.0_x64-setup.exe"),
            Some(digest_win)
        );
        assert_eq!(
            find_expected_sha256(&sums, "ai4j-studio_0.2.0_amd64.AppImage"),
            Some(digest_linux)
        );
        assert_eq!(find_expected_sha256(&sums, "missing.exe"), None);
        assert_eq!(find_expected_sha256(&sums, "short.exe"), None);
    }

    #[test]
    fn build_update_check_result_collects_and_sorts_all_newer_studio_releases() {
        let releases = vec![
            fake_release("v2.9.0", "SDK release", false, false),
            fake_release("studio-v0.1.3", "### Bug Fixes\n- fix 3", false, false),
            fake_release("studio-v0.2.0-rc.1", "prerelease", false, true),
            fake_release("studio-v0.2.0", "### New Features\n- feat 2.0", false, false),
            fake_release("studio-v0.3.0", "draft", true, false),
            fake_release("studio-v0.1.2", "### Improvements\n- imp 1.2", false, false),
            fake_release("studio-v0.1.1", "current", false, false),
        ];

        let res = build_update_check_result("0.1.1", releases);
        assert!(res.has_update);
        assert_eq!(res.latest_version, "0.2.0");
        assert!(res.can_auto_install);
        assert_eq!(
            res.sha256_sums_url.as_deref(),
            Some("https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.2.0/SHA256SUMS.txt")
        );
        let versions: Vec<&str> = res.releases.iter().map(|r| r.version.as_str()).collect();
        assert_eq!(versions, vec!["0.2.0", "0.1.3", "0.1.2"]);
    }

    #[test]
    fn semver_comparison_handles_prerelease_and_numeric_order() {
        assert!(is_newer_version("0.2.0", "0.1.10"));
        assert!(is_newer_version("0.1.10", "0.1.9"));
        assert!(is_newer_version("0.2.0", "0.2.0-rc.1"));
        assert!(!is_newer_version("0.2.0-rc.1", "0.2.0"));
        assert!(!is_newer_version("0.1.1", "0.1.1"));
    }

    #[test]
    fn quitting_flag_can_be_marked_and_cleared_on_all_platforms() {
        crate::clear_quitting();
        assert!(!crate::is_quitting());
        crate::mark_quitting();
        assert!(crate::is_quitting());
        crate::clear_quitting();
        assert!(!crate::is_quitting());
    }
}
