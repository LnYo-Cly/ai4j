use std::cmp::Ordering;
use std::collections::HashMap;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering as AtomicOrdering};
use std::sync::{Arc, Mutex, OnceLock};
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
const DEFAULT_UPDATER_MANIFEST_URL: &str =
    "https://github.com/LnYo-Cly/ai4j/releases/latest/download/latest.json";
const ALLOWED_DOWNLOAD_PREFIX: &str = "https://github.com/LnYo-Cly/ai4j/releases/download/";
const UPDATE_PROGRESS_EVENT: &str = "studio://update-progress";
const UPDATE_CONNECT_TIMEOUT_SECS: u64 = 15;
const UPDATE_READ_TIMEOUT_SECS: u64 = 30;
const UPDATE_TOTAL_TIMEOUT_SECS: u64 = 600;

struct ActiveUpdateDownload {
    id: u64,
    cancel_flag: Arc<AtomicBool>,
    in_installing_stage: Arc<AtomicBool>,
    abort_fn: Arc<dyn Fn() + Send + Sync>,
}

struct UpdateDownloadCoordinator {
    next_id: AtomicU64,
    active: Mutex<Option<ActiveUpdateDownload>>,
}

impl UpdateDownloadCoordinator {
    fn new() -> Self {
        Self {
            next_id: AtomicU64::new(1),
            active: Mutex::new(None),
        }
    }

    fn is_installing(&self) -> bool {
        self.active
            .lock()
            .ok()
            .and_then(|guard| {
                guard
                    .as_ref()
                    .map(|active| active.in_installing_stage.load(AtomicOrdering::SeqCst))
            })
            .unwrap_or(false)
    }

    fn register(
        &self,
        cancel_flag: Arc<AtomicBool>,
        in_installing_stage: Arc<AtomicBool>,
        abort_fn: Arc<dyn Fn() + Send + Sync>,
    ) -> Result<u64, String> {
        let mut guard = self
            .active
            .lock()
            .map_err(|_| "Update download coordinator lock poisoned".to_string())?;
        if let Some(existing) = guard.as_ref() {
            if existing.in_installing_stage.load(AtomicOrdering::SeqCst) {
                return Err("Update installation is already in progress".to_string());
            }
            existing.cancel_flag.store(true, AtomicOrdering::SeqCst);
            (existing.abort_fn)();
        }
        let id = self.next_id.fetch_add(1, AtomicOrdering::SeqCst);
        *guard = Some(ActiveUpdateDownload {
            id,
            cancel_flag,
            in_installing_stage,
            abort_fn,
        });
        Ok(id)
    }

    fn cancel_active(&self) -> bool {
        let Ok(mut guard) = self.active.lock() else {
            return false;
        };
        if let Some(existing) = guard.as_ref() {
            if existing.in_installing_stage.load(AtomicOrdering::SeqCst) {
                return false;
            }
        } else {
            return false;
        }
        if let Some(active) = guard.take() {
            active.cancel_flag.store(true, AtomicOrdering::SeqCst);
            (active.abort_fn)();
            return true;
        }
        false
    }

    fn finish(&self, id: u64) {
        if let Ok(mut guard) = self.active.lock() {
            if guard.as_ref().is_some_and(|active| active.id == id) {
                *guard = None;
            }
        }
    }
}

fn update_coordinator() -> &'static UpdateDownloadCoordinator {
    static COORDINATOR: OnceLock<UpdateDownloadCoordinator> = OnceLock::new();
    COORDINATOR.get_or_init(UpdateDownloadCoordinator::new)
}

pub(crate) fn cancelled_outcome() -> InstallUpdateOutcome {
    InstallUpdateOutcome {
        action: "cancelled".to_string(),
        file_path: String::new(),
        sha256: String::new(),
        verified: false,
    }
}

pub(crate) fn enter_installing_stage_pub(
    cancel_flag: &AtomicBool,
    in_installing_stage: &AtomicBool,
) -> bool {
    enter_installing_stage(cancel_flag, in_installing_stage)
}

fn enter_installing_stage(
    cancel_flag: &AtomicBool,
    in_installing_stage: &AtomicBool,
) -> bool {
    if cancel_flag.load(AtomicOrdering::SeqCst) {
        return false;
    }
    in_installing_stage.store(true, AtomicOrdering::SeqCst);
    if cancel_flag.load(AtomicOrdering::SeqCst) {
        in_installing_stage.store(false, AtomicOrdering::SeqCst);
        return false;
    }
    true
}

fn cleanup_temp_file(slot: &Mutex<Option<PathBuf>>) {
    if let Ok(mut guard) = slot.lock() {
        if let Some(path) = guard.take() {
            let _ = fs::remove_file(path);
        }
    }
}

#[tauri::command]
pub fn cancel_update_download() -> Result<bool, String> {
    Ok(update_coordinator().cancel_active())
}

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

#[derive(Debug, Clone, Deserialize)]
struct UpdaterManifestPlatform {
    url: String,
    #[serde(default)]
    #[allow(dead_code)]
    signature: String,
}

#[derive(Debug, Clone, Deserialize)]
struct UpdaterManifest {
    version: String,
    #[serde(default)]
    notes: String,
    #[serde(default)]
    pub_date: Option<String>,
    #[serde(default)]
    platforms: HashMap<String, UpdaterManifestPlatform>,
}

#[derive(Debug, Clone)]
struct CachedGithubReleases {
    etag: String,
    releases: Vec<GithubRelease>,
}

fn github_releases_cache() -> &'static Mutex<Option<CachedGithubReleases>> {
    static CACHE: OnceLock<Mutex<Option<CachedGithubReleases>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(None))
}

#[tauri::command]
pub fn get_app_version(app: AppHandle) -> String {
    app.package_info().version.to_string()
}

pub(crate) fn format_reqwest_error(err: &reqwest::Error) -> String {
    let mut hints: Vec<&'static str> = Vec::new();
    if err.is_timeout() {
        hints.push("timeout");
    } else if err.is_connect() {
        hints.push("connect");
    }
    let base = format_error_chain(err);
    if hints.is_empty() {
        base
    } else {
        let base_lower = base.to_ascii_lowercase();
        let missing_hints: Vec<&str> = hints
            .into_iter()
            .filter(|h| !base_lower.contains(h))
            .collect();
        if missing_hints.is_empty() {
            base
        } else {
            format!("{} [{}]", base, missing_hints.join(", "))
        }
    }
}

fn format_error_chain(err: &(dyn std::error::Error + 'static)) -> String {
    let primary = err.to_string().trim().to_string();
    let mut causes: Vec<String> = Vec::new();
    let mut current = err.source();
    let mut depth = 0usize;
    while let Some(source) = current {
        if depth >= 8 {
            break;
        }
        depth += 1;
        let msg = source.to_string().trim().to_string();
        if !msg.is_empty()
            && !primary.contains(&msg)
            && !causes
                .iter()
                .any(|existing| existing == &msg || existing.contains(&msg))
        {
            causes.push(msg);
        }
        current = source.source();
    }
    if causes.is_empty() {
        primary
    } else {
        format!("{} (cause: {})", primary, causes.join(" -> "))
    }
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
        .map_err(|err| format!("Failed to initialize HTTP client: {}", format_reqwest_error(&err)))?;

    let cached_etag = github_releases_cache()
        .lock()
        .ok()
        .and_then(|guard| guard.as_ref().map(|entry| entry.etag.clone()));

    let mut api_req = client
        .get(GITHUB_RELEASES_API)
        .header("Accept", "application/vnd.github+json");
    if let Some(etag) = cached_etag.as_deref() {
        api_req = api_req.header("If-None-Match", etag);
    }

    let api_error: String = match api_req.send().await {
        Ok(response) if response.status() == reqwest::StatusCode::NOT_MODIFIED => {
            if let Some(cached) = github_releases_cache()
                .lock()
                .ok()
                .and_then(|guard| guard.as_ref().map(|entry| entry.releases.clone()))
            {
                let mut result = build_update_check_result(&current_version, cached);
                result.seamless_updater_ready = is_native_updater_configured(&app);
                return Ok(result);
            }
            "GitHub Releases API returned HTTP 304 without cached payload".to_string()
        }
        Ok(response) if response.status().is_success() => {
            let etag = response
                .headers()
                .get(reqwest::header::ETAG)
                .and_then(|v| v.to_str().ok())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_string);
            match response.json::<Vec<GithubRelease>>().await {
                Ok(releases) => {
                    if let Some(etag_val) = etag {
                        if let Ok(mut guard) = github_releases_cache().lock() {
                            *guard = Some(CachedGithubReleases {
                                etag: etag_val,
                                releases: releases.clone(),
                            });
                        }
                    }
                    let mut result = build_update_check_result(&current_version, releases);
                    result.seamless_updater_ready = is_native_updater_configured(&app);
                    return Ok(result);
                }
                Err(err) => format!(
                    "Failed to parse GitHub Releases payload: {}",
                    format_reqwest_error(&err)
                ),
            }
        }
        Ok(response) => {
            let status = response.status().as_u16();
            let rate_limited = status == 403
                && response
                    .headers()
                    .get("x-ratelimit-remaining")
                    .and_then(|v| v.to_str().ok())
                    .map(str::trim)
                    == Some("0");
            if rate_limited {
                "GitHub Releases API rate limit exceeded (HTTP 403)".to_string()
            } else {
                format!("GitHub Releases API returned HTTP {}", status)
            }
        }
        Err(err) => format!(
            "Failed to reach GitHub Releases: {}",
            format_reqwest_error(&err)
        ),
    };

    // GitHub's unauthenticated REST API allows only 60 req/hr per IP (often exhausted behind
    // shared proxies/VPNs). Fall back to the CDN-backed `latest.json` release manifest, which
    // does not consume GitHub API quota.
    match fetch_update_from_manifest(&app, &client, &current_version).await {
        Ok(mut result) => {
            result.seamless_updater_ready = is_native_updater_configured(&app);
            Ok(result)
        }
        Err(manifest_err) => Err(format!("{} (manifest fallback: {})", api_error, manifest_err)),
    }
}

fn configured_manifest_endpoints(app: &AppHandle) -> Vec<String> {
    let mut endpoints: Vec<String> = app
        .config()
        .plugins
        .0
        .get("updater")
        .and_then(|cfg| cfg.get("endpoints"))
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|item| item.as_str().map(|s| s.trim().to_string()))
                .filter(|s| !s.is_empty())
                .collect()
        })
        .unwrap_or_default();
    if endpoints.is_empty() {
        endpoints.push(DEFAULT_UPDATER_MANIFEST_URL.to_string());
    }
    endpoints
}

async fn fetch_update_from_manifest(
    app: &AppHandle,
    client: &reqwest::Client,
    current_version: &str,
) -> Result<UpdateCheckResult, String> {
    let endpoints = configured_manifest_endpoints(app);
    let mut last_err = "no updater manifest endpoint configured".to_string();
    for endpoint in endpoints {
        match client.get(&endpoint).send().await {
            Ok(resp) if resp.status().is_success() => match resp.json::<UpdaterManifest>().await {
                Ok(manifest) => {
                    return Ok(build_update_check_result_from_manifest(
                        current_version,
                        manifest,
                    ));
                }
                Err(err) => {
                    last_err = format!("invalid latest.json payload: {}", format_reqwest_error(&err));
                }
            },
            Ok(resp) => {
                last_err = format!("latest.json returned HTTP {}", resp.status().as_u16());
            }
            Err(err) => {
                last_err = format!("failed to reach latest.json: {}", format_reqwest_error(&err));
            }
        }
    }
    Err(last_err)
}

fn manifest_platform_candidates() -> &'static [&'static str] {
    #[cfg(all(target_os = "windows", target_arch = "aarch64"))]
    {
        &["windows-aarch64", "windows-aarch64-seamless"]
    }
    #[cfg(all(target_os = "windows", not(target_arch = "aarch64")))]
    {
        &["windows-x86_64", "windows-x86_64-seamless"]
    }
    #[cfg(all(target_os = "macos", target_arch = "aarch64"))]
    {
        &["darwin-aarch64"]
    }
    #[cfg(all(target_os = "macos", not(target_arch = "aarch64")))]
    {
        &["darwin-x86_64"]
    }
    #[cfg(all(not(target_os = "windows"), not(target_os = "macos"), target_arch = "aarch64"))]
    {
        &["linux-aarch64"]
    }
    #[cfg(all(not(target_os = "windows"), not(target_os = "macos"), not(target_arch = "aarch64")))]
    {
        &["linux-x86_64"]
    }
}

fn pick_manifest_platform_url(platforms: &HashMap<String, UpdaterManifestPlatform>) -> Option<String> {
    for key in manifest_platform_candidates() {
        if let Some(entry) = platforms.get(*key) {
            let trimmed = entry.url.trim();
            if !trimmed.is_empty() {
                return Some(trimmed.to_string());
            }
        }
    }
    None
}

fn build_update_check_result_from_manifest(
    current_version: &str,
    manifest: UpdaterManifest,
) -> UpdateCheckResult {
    let latest_version = normalize_version(&manifest.version);
    let has_update = is_newer_version(&latest_version, current_version);
    let tag_name = format!("studio-v{}", latest_version);
    let release_name = format!("AI4J Studio {}", tag_name);
    let release_url = format!("{}/tag/{}", GITHUB_RELEASES_WEB, tag_name);
    let picked_asset = pick_manifest_platform_url(&manifest.platforms);
    let can_auto_install = picked_asset
        .as_deref()
        .is_some_and(is_allowed_release_download_url);
    let download_url = if can_auto_install {
        picked_asset.clone().unwrap_or_else(|| release_url.clone())
    } else {
        release_url.clone()
    };
    let sha256_sums_url = Some(format!("{}{}/SHA256SUMS.txt", ALLOWED_DOWNLOAD_PREFIX, tag_name));
    let releases = if has_update {
        vec![ReleaseEntry {
            version: latest_version.clone(),
            tag_name,
            name: release_name.clone(),
            body: manifest.notes.clone(),
            html_url: release_url.clone(),
            download_url: if can_auto_install { picked_asset } else { None },
            published_at: manifest.pub_date.clone(),
        }]
    } else {
        Vec::new()
    };

    UpdateCheckResult {
        current_version: current_version.to_string(),
        latest_version,
        has_update,
        release_name,
        release_notes: manifest.notes,
        release_url,
        download_url,
        published_at: manifest.pub_date,
        source: "updater-manifest".to_string(),
        releases,
        sha256_sums_url,
        can_auto_install,
        seamless_updater_ready: false,
    }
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
    cancel_flag: &Arc<AtomicBool>,
    in_installing_stage: &Arc<AtomicBool>,
) -> Option<Result<InstallUpdateOutcome, String>> {
    if !is_native_updater_configured(app) || cancel_flag.load(AtomicOrdering::SeqCst) {
        return None;
    }

    let mut builder = app.updater_builder().configure_client(|client| {
        client
            .connect_timeout(Duration::from_secs(UPDATE_CONNECT_TIMEOUT_SECS))
            .read_timeout(Duration::from_secs(UPDATE_READ_TIMEOUT_SECS))
    });
    match proxy_policy {
        UpdateProxyPolicy::Direct => {
            builder = builder.no_proxy();
        }
        UpdateProxyPolicy::Custom(_) | UpdateProxyPolicy::SystemAuto => {
            if let Some(effective_proxy) =
                proxy_config::resolve_effective_proxy_url(proxy_policy, "https://github.com")
            {
                if let Ok(parsed) = tauri::Url::parse(&effective_proxy) {
                    builder = builder.proxy(parsed);
                }
            }
        }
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

    if cancel_flag.load(AtomicOrdering::SeqCst) {
        return Some(Ok(cancelled_outcome()));
    }

    emit_progress(app, "downloading", 0, None, Some(0), None);
    let app_chunk = app.clone();
    let app_finish = app.clone();
    let cancel_chunk = Arc::clone(cancel_flag);
    let cancel_finish = Arc::clone(cancel_flag);
    let installing_finish = Arc::clone(in_installing_stage);
    let daemon_stopped = Arc::new(AtomicBool::new(false));
    let daemon_stopped_finish = Arc::clone(&daemon_stopped);
    let mut downloaded: u64 = 0;
    let mut last_emit = Instant::now();
    let mut last_percent: Option<u8> = Some(0);

    let install_res = update
        .download_and_install(
            move |chunk_len, content_len| {
                if cancel_chunk.load(AtomicOrdering::SeqCst) {
                    return;
                }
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
                if !enter_installing_stage(&cancel_finish, &installing_finish) {
                    return;
                }
                emit_progress(&app_finish, "installing", 0, None, Some(100), None);
                crate::mark_quitting();
                if let Some(state) = app_finish.try_state::<crate::DaemonProcessState>() {
                    state.stop_for_update();
                    daemon_stopped_finish.store(true, AtomicOrdering::SeqCst);
                }
            },
        )
        .await;

    if cancel_flag.load(AtomicOrdering::SeqCst) {
        return Some(Ok(cancelled_outcome()));
    }

    match install_res {
        Ok(()) => {
            let app_restart = app.clone();
            let cancel_restart = Arc::clone(cancel_flag);
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(350));
                if !cancel_restart.load(AtomicOrdering::SeqCst) {
                    app_restart.restart();
                }
            });
            Some(Ok(InstallUpdateOutcome {
                action: "restarting".to_string(),
                file_path: "tauri-updater".to_string(),
                sha256: String::new(),
                verified: true,
            }))
        }
        Err(err) => {
            in_installing_stage.store(false, AtomicOrdering::SeqCst);
            crate::clear_quitting();
            if daemon_stopped.load(AtomicOrdering::SeqCst) {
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
    let coordinator = update_coordinator();
    if coordinator.is_installing() {
        return Err("Update installation is already in progress".to_string());
    }

    let cancel_flag = Arc::new(AtomicBool::new(false));
    let in_installing_stage = Arc::new(AtomicBool::new(false));
    let part_path_slot: Arc<Mutex<Option<PathBuf>>> = Arc::new(Mutex::new(None));

    let task_cancel = Arc::clone(&cancel_flag);
    let task_installing = Arc::clone(&in_installing_stage);
    let task_part_slot = Arc::clone(&part_path_slot);

    let join_handle = tauri::async_runtime::spawn(async move {
        run_download_and_install_update(
            app,
            download_url,
            version,
            sha256_sums_url,
            task_cancel,
            task_installing,
            task_part_slot,
        )
        .await
    });

    let abort_handle = join_handle.inner().abort_handle();
    let download_id = match coordinator.register(
        Arc::clone(&cancel_flag),
        Arc::clone(&in_installing_stage),
        Arc::new(move || abort_handle.abort()),
    ) {
        Ok(id) => id,
        Err(err) => {
            cancel_flag.store(true, AtomicOrdering::SeqCst);
            join_handle.abort();
            return Err(err);
        }
    };

    let join_result = join_handle.await;
    coordinator.finish(download_id);

    if cancel_flag.load(AtomicOrdering::SeqCst) {
        cleanup_temp_file(&part_path_slot);
        return Ok(cancelled_outcome());
    }

    match join_result {
        Ok(outcome) => outcome,
        Err(err) => {
            cleanup_temp_file(&part_path_slot);
            Err(format!("Update download interrupted: {}", err))
        }
    }
}

async fn run_download_and_install_update(
    app: AppHandle,
    download_url: String,
    version: String,
    sha256_sums_url: Option<String>,
    cancel_flag: Arc<AtomicBool>,
    in_installing_stage: Arc<AtomicBool>,
    part_path_slot: Arc<Mutex<Option<PathBuf>>>,
) -> Result<InstallUpdateOutcome, String> {
    let proxy_policy = proxy_config::resolve_update_proxy_policy();
    if let Some(atomic_outcome) = crate::windows_atomic_updater::try_windows_atomic_update(
        &app,
        &proxy_policy,
        &cancel_flag,
        &in_installing_stage,
    )
    .await
    {
        if cancel_flag.load(AtomicOrdering::SeqCst) {
            return Ok(cancelled_outcome());
        }
        if atomic_outcome.is_ok() {
            return atomic_outcome;
        }
        if let Err(ref err) = atomic_outcome {
            let lower = err.to_ascii_lowercase();
            if lower.contains("signature") || lower.contains("minisign") {
                return atomic_outcome;
            }
        }
        // If Windows atomic update is unavailable or failed pre-install, fall through to native signed updater
    }

    if let Some(native_outcome) =
        try_native_tauri_updater(&app, &proxy_policy, &cancel_flag, &in_installing_stage).await
    {
        if cancel_flag.load(AtomicOrdering::SeqCst) {
            return Ok(cancelled_outcome());
        }
        if native_outcome.is_ok() {
            return native_outcome;
        }
        // If signed native updater fails (e.g. latest.json not yet propagated), fall through to SHA-256 installer fallback
    }

    if cancel_flag.load(AtomicOrdering::SeqCst) {
        return Ok(cancelled_outcome());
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
    if let Ok(mut guard) = part_path_slot.lock() {
        *guard = Some(part_path.clone());
    }

    let current_version = app.package_info().version.to_string();
    let user_agent = format!("AI4J-Studio/{}", current_version);

    let client_builder = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(UPDATE_CONNECT_TIMEOUT_SECS))
        .read_timeout(Duration::from_secs(UPDATE_READ_TIMEOUT_SECS))
        .timeout(Duration::from_secs(UPDATE_TOTAL_TIMEOUT_SECS))
        .user_agent(&user_agent);
    let client = proxy_config::apply_to_reqwest_builder(client_builder, &proxy_policy)?
        .build()
        .map_err(|err| {
            format!(
                "Failed to initialize download HTTP client: {}",
                format_reqwest_error(&err)
            )
        })?;

    emit_progress(&app, "downloading", 0, None, Some(0), None);

    let mut response = client
        .get(trimmed_url)
        .send()
        .await
        .map_err(|err| {
            format!(
                "Failed to download update package: {}",
                format_reqwest_error(&err)
            )
        })?;

    if cancel_flag.load(AtomicOrdering::SeqCst) {
        cleanup_temp_file(&part_path_slot);
        return Ok(cancelled_outcome());
    }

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
        if cancel_flag.load(AtomicOrdering::SeqCst) {
            drop(file);
            cleanup_temp_file(&part_path_slot);
            return Ok(cancelled_outcome());
        }
        let next_chunk = response.chunk().await;
        match next_chunk {
            Ok(Some(chunk)) => {
                if cancel_flag.load(AtomicOrdering::SeqCst) {
                    drop(file);
                    cleanup_temp_file(&part_path_slot);
                    return Ok(cancelled_outcome());
                }
                if let Err(err) = file.write_all(&chunk) {
                    drop(file);
                    cleanup_temp_file(&part_path_slot);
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
                cleanup_temp_file(&part_path_slot);
                return Err(format!("Download interrupted: {}", format_reqwest_error(&err)));
            }
        }
    }

    if let Err(err) = file.flush() {
        drop(file);
        cleanup_temp_file(&part_path_slot);
        return Err(format!("Failed to flush update installer: {}", err));
    }
    drop(file);

    if cancel_flag.load(AtomicOrdering::SeqCst) {
        cleanup_temp_file(&part_path_slot);
        return Ok(cancelled_outcome());
    }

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
            .connect_timeout(Duration::from_secs(UPDATE_CONNECT_TIMEOUT_SECS))
            .read_timeout(Duration::from_secs(UPDATE_READ_TIMEOUT_SECS))
            .timeout(Duration::from_secs(30))
            .user_agent(&user_agent);
        let sums_client = proxy_config::apply_to_reqwest_builder(sums_builder, &proxy_policy)?
            .build()
            .map_err(|err| {
                format!(
                    "Failed to initialize checksum HTTP client: {}",
                    format_reqwest_error(&err)
                )
            })?;

        let sums_resp = sums_client.get(&sums_url).send().await.map_err(|err| {
            cleanup_temp_file(&part_path_slot);
            format!(
                "Failed to download SHA256SUMS.txt for verification: {}",
                format_reqwest_error(&err)
            )
        })?;

        if cancel_flag.load(AtomicOrdering::SeqCst) {
            cleanup_temp_file(&part_path_slot);
            return Ok(cancelled_outcome());
        }

        if !sums_resp.status().is_success() {
            cleanup_temp_file(&part_path_slot);
            return Err(format!(
                "SHA256SUMS.txt request returned HTTP {}",
                sums_resp.status().as_u16()
            ));
        }

        let sums_text = sums_resp.text().await.map_err(|err| {
            cleanup_temp_file(&part_path_slot);
            format!("Failed to read SHA256SUMS.txt: {}", format_reqwest_error(&err))
        })?;

        let expected_sha256 =
            find_expected_sha256(&sums_text, &asset_filename).ok_or_else(|| {
                cleanup_temp_file(&part_path_slot);
                format!(
                    "SHA256SUMS.txt did not contain a checksum entry for '{}'",
                    asset_filename
                )
            })?;

        if !actual_sha256.eq_ignore_ascii_case(&expected_sha256) {
            cleanup_temp_file(&part_path_slot);
            return Err(format!(
                "Installer SHA-256 checksum mismatch (expected {}, got {})",
                expected_sha256, actual_sha256
            ));
        }
        verified = true;
    }

    if !enter_installing_stage(&cancel_flag, &in_installing_stage) {
        cleanup_temp_file(&part_path_slot);
        return Ok(cancelled_outcome());
    }

    if target_path.exists() {
        let _ = fs::remove_file(&target_path);
    }
    fs::rename(&part_path, &target_path).map_err(|err| {
        in_installing_stage.store(false, AtomicOrdering::SeqCst);
        cleanup_temp_file(&part_path_slot);
        format!("Failed to finalize downloaded installer: {}", err)
    })?;
    if let Ok(mut guard) = part_path_slot.lock() {
        *guard = None;
    }

    emit_progress(
        &app,
        "installing",
        downloaded_bytes,
        total_bytes,
        Some(100),
        None,
    );

    let action = match launch_downloaded_installer(&app, &target_path) {
        Ok(act) => act,
        Err(err) => {
            in_installing_stage.store(false, AtomicOrdering::SeqCst);
            return Err(err);
        }
    };

    Ok(InstallUpdateOutcome {
        action,
        file_path: target_path.to_string_lossy().to_string(),
        sha256: actual_sha256,
        verified,
    })
}

pub(crate) fn emit_progress_pub(
    app: &AppHandle,
    stage: &str,
    downloaded_bytes: u64,
    total_bytes: Option<u64>,
    percent: Option<u8>,
    message: Option<String>,
) {
    emit_progress(app, stage, downloaded_bytes, total_bytes, percent, message);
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
            state.stop_for_update();
        }

        let ext = installer_path
            .extension()
            .and_then(|s| s.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        let file_name_lower = installer_path
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();

        let spawn_result = if ext == "msi" {
            Command::new("msiexec").arg("/i").arg(installer_path).spawn()
        } else if file_name_lower.ends_with("-setup.exe") {
            Command::new(installer_path).arg("/P").spawn()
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

pub(crate) fn sanitize_path_token_pub(raw: &str, fallback: &str) -> String {
    sanitize_path_token(raw, fallback)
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

pub(crate) fn is_newer_version_pub(candidate: &str, current: &str) -> bool {
    is_newer_version(candidate, current)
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

    #[test]
    fn download_coordinator_cancels_active_download_and_invokes_abort() {
        let coordinator = UpdateDownloadCoordinator::new();
        let cancel_flag = Arc::new(AtomicBool::new(false));
        let in_installing = Arc::new(AtomicBool::new(false));
        let aborted = Arc::new(AtomicBool::new(false));
        let aborted_cb = Arc::clone(&aborted);

        let id = coordinator
            .register(
                Arc::clone(&cancel_flag),
                Arc::clone(&in_installing),
                Arc::new(move || aborted_cb.store(true, AtomicOrdering::SeqCst)),
            )
            .expect("register should succeed");

        assert!(coordinator.cancel_active());
        assert!(cancel_flag.load(AtomicOrdering::SeqCst));
        assert!(aborted.load(AtomicOrdering::SeqCst));
        // Second cancel is an idempotent no-op
        assert!(!coordinator.cancel_active());

        coordinator.finish(id);
    }

    #[test]
    fn download_coordinator_refuses_cancel_and_reentry_during_installing_handoff() {
        let coordinator = UpdateDownloadCoordinator::new();
        let cancel_flag = Arc::new(AtomicBool::new(false));
        let in_installing = Arc::new(AtomicBool::new(false));
        let aborted = Arc::new(AtomicBool::new(false));
        let aborted_cb = Arc::clone(&aborted);

        let id = coordinator
            .register(
                Arc::clone(&cancel_flag),
                Arc::clone(&in_installing),
                Arc::new(move || aborted_cb.store(true, AtomicOrdering::SeqCst)),
            )
            .expect("register should succeed");

        assert!(enter_installing_stage(&cancel_flag, &in_installing));
        assert!(coordinator.is_installing());
        assert!(!coordinator.cancel_active());
        assert!(!cancel_flag.load(AtomicOrdering::SeqCst));
        assert!(!aborted.load(AtomicOrdering::SeqCst));

        // Cannot start another download while OS installer handoff is active
        let second = coordinator.register(
            Arc::new(AtomicBool::new(false)),
            Arc::new(AtomicBool::new(false)),
            Arc::new(|| {}),
        );
        assert!(second.is_err());

        coordinator.finish(id);
        assert!(!coordinator.is_installing());
    }

    #[test]
    fn enter_installing_stage_rejects_already_cancelled_download_and_cleanup_deletes_part() {
        let cancel_flag = AtomicBool::new(true);
        let in_installing = AtomicBool::new(false);
        assert!(!enter_installing_stage(&cancel_flag, &in_installing));
        assert!(!in_installing.load(AtomicOrdering::SeqCst));

        let temp_part = std::env::temp_dir().join(format!(
            "ai4j-updater-cancel-test-{}.part",
            std::process::id()
        ));
        fs::write(&temp_part, b"partial-installer").expect("write temp part file");
        assert!(temp_part.exists());

        let slot = Mutex::new(Some(temp_part.clone()));
        cleanup_temp_file(&slot);
        assert!(!temp_part.exists());
        assert!(slot.lock().unwrap().is_none());
    }

    #[test]
    fn format_error_chain_appends_deduped_nested_sources() {
        #[derive(Debug)]
        struct LeafError(&'static str);
        impl std::fmt::Display for LeafError {
            fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                f.write_str(self.0)
            }
        }
        impl std::error::Error for LeafError {}

        #[derive(Debug)]
        struct WrapError {
            msg: &'static str,
            source: Box<dyn std::error::Error + 'static>,
        }
        impl std::fmt::Display for WrapError {
            fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                f.write_str(self.msg)
            }
        }
        impl std::error::Error for WrapError {
            fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
                Some(self.source.as_ref())
            }
        }

        let err = WrapError {
            msg: "error sending request for url (https://api.github.com/releases)",
            source: Box::new(WrapError {
                msg: "client error (Connect)",
                source: Box::new(WrapError {
                    msg: "client error (Connect)",
                    source: Box::new(LeafError("tcp connect error: connection refused")),
                }),
            }),
        };

        let formatted = format_error_chain(&err);
        assert_eq!(
            formatted,
            "error sending request for url (https://api.github.com/releases) (cause: client error (Connect) -> tcp connect error: connection refused)"
        );

        let leaf = LeafError("plain leaf failure");
        assert_eq!(format_error_chain(&leaf), "plain leaf failure");
    }

    #[test]
    fn format_reqwest_error_includes_underlying_cause_details() {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").expect("bind ephemeral port");
        let port = listener.local_addr().expect("addr").port();
        drop(listener);

        let client = reqwest::Client::builder()
            .no_proxy()
            .timeout(Duration::from_secs(3))
            .build()
            .expect("build client");

        let url = format!("http://127.0.0.1:{}/releases", port);
        let err = tauri::async_runtime::block_on(async {
            client
                .get(&url)
                .send()
                .await
                .expect_err("request to closed port must fail")
        });

        let raw = err.to_string();
        let formatted = format_reqwest_error(&err);
        assert!(
            formatted.contains(&raw),
            "expected formatted error to preserve primary message: {}",
            formatted
        );
        assert!(
            formatted.contains("(cause:") && formatted.len() > raw.len(),
            "expected formatted reqwest error to append root cause chain: {}",
            formatted
        );
    }

    #[test]
    fn build_update_check_result_from_manifest_handles_update_uptodate_and_foreign_url() {
        let mut platforms = HashMap::new();
        for key in manifest_platform_candidates() {
            platforms.insert(
                (*key).to_string(),
                UpdaterManifestPlatform {
                    url: "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.8.94/AI4J.Studio_0.8.94_x64-setup.exe".to_string(),
                    signature: "SIG".to_string(),
                },
            );
        }
        let manifest = UpdaterManifest {
            version: "0.8.94".to_string(),
            notes: "### New Features\n- Seamless Windows updater".to_string(),
            pub_date: Some("2026-12-15T03:00:00Z".to_string()),
            platforms,
        };

        let newer = build_update_check_result_from_manifest("0.8.93", manifest.clone());
        assert!(newer.has_update);
        assert_eq!(newer.latest_version, "0.8.94");
        assert_eq!(newer.source, "updater-manifest");
        assert!(newer.can_auto_install);
        assert_eq!(newer.releases.len(), 1);
        assert_eq!(newer.releases[0].tag_name, "studio-v0.8.94");

        let same = build_update_check_result_from_manifest("0.8.94", manifest);
        assert!(!same.has_update);
        assert!(same.releases.is_empty());

        let mut evil_platforms = HashMap::new();
        for key in manifest_platform_candidates() {
            evil_platforms.insert(
                (*key).to_string(),
                UpdaterManifestPlatform {
                    url: "https://evil.example.com/studio.exe".to_string(),
                    signature: "SIG".to_string(),
                },
            );
        }
        let rejected = build_update_check_result_from_manifest(
            "0.8.93",
            UpdaterManifest {
                version: "0.8.94".to_string(),
                notes: String::new(),
                pub_date: None,
                platforms: evil_platforms,
            },
        );
        assert!(rejected.has_update);
        assert!(!rejected.can_auto_install);
        assert_eq!(
            rejected.download_url,
            "https://github.com/LnYo-Cly/ai4j/releases/tag/studio-v0.8.94"
        );
    }
}
