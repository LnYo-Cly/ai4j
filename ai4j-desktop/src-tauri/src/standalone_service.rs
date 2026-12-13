use std::env;
use std::fs;
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[cfg(target_os = "windows")]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;
#[cfg(target_os = "windows")]
const DETACHED_PROCESS: u32 = 0x0000_0008;
#[cfg(target_os = "windows")]
const CREATE_NEW_PROCESS_GROUP: u32 = 0x0000_0200;

pub const DEFAULT_STANDALONE_PORT: u16 = 18080;
pub const TOKEN_FILE_NAME: &str = "daemon.token";
pub const LOCK_FILE_NAME: &str = "daemon.lock.json";
pub const MODE_FILE_NAME: &str = "host-lifecycle-mode.json";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HostLifecycleMode {
    DesktopManaged,
    StandaloneLocalService,
}

impl Default for HostLifecycleMode {
    fn default() -> Self {
        HostLifecycleMode::DesktopManaged
    }
}

impl HostLifecycleMode {
    pub fn parse(raw: &str) -> Result<Self, String> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "desktop_managed" | "desktop-managed" | "tray" | "desktop" => {
                Ok(HostLifecycleMode::DesktopManaged)
            }
            "standalone_local_service"
            | "standalone-local-service"
            | "standalone"
            | "service" => Ok(HostLifecycleMode::StandaloneLocalService),
            other => Err(format!("Unsupported host lifecycle mode: {}", other)),
        }
    }

    pub fn as_str(&self) -> &'static str {
        match self {
            HostLifecycleMode::DesktopManaged => "desktop_managed",
            HostLifecycleMode::StandaloneLocalService => "standalone_local_service",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PersistedLifecycleMode {
    mode: HostLifecycleMode,
    updated_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct DaemonLockFile {
    pub url: String,
    pub port: u16,
    pub pid: u32,
    pub mode: HostLifecycleMode,
    pub token_path: String,
    pub started_at: i64,
    pub version: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StandaloneLockDiscovery {
    pub found: bool,
    pub alive: bool,
    pub healthy: bool,
    pub stale_pid_cleaned: bool,
    pub upgrade_required: bool,
    pub lock: Option<DaemonLockFile>,
    pub auth_token: Option<String>,
    pub token_path: String,
    pub lock_path: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImpactedScheduleSummary {
    pub id: String,
    pub name: String,
    pub active_run: bool,
    pub next_run_at: Option<i64>,
    pub host_location: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct QuitImpactSummary {
    pub mode: HostLifecycleMode,
    pub will_kill_daemon: bool,
    pub daemon_running: bool,
    pub active_run_count: usize,
    pub enabled_schedule_count: usize,
    pub impacted_schedules: Vec<ImpactedScheduleSummary>,
    pub recommended_action: String,
    pub summary_message: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ServiceDescriptorSpec {
    pub java_path: String,
    pub jar_path: String,
    #[serde(default)]
    pub jvm_args: Vec<String>,
    pub workspace_dir: Option<String>,
    pub host: String,
    pub port: u16,
    pub token_path: String,
    pub lock_path: String,
    pub log_path: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InstalledServiceDescriptor {
    pub platform: String,
    pub file_name: String,
    pub file_path: String,
    pub helper_script_name: Option<String>,
    pub helper_script_path: Option<String>,
    pub content: String,
    pub helper_script_content: Option<String>,
    pub install_command: String,
    pub uninstall_command: String,
    pub never_passes_no_auth: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HostLifecycleConfig {
    pub mode: HostLifecycleMode,
    pub platform: String,
    pub token_path: String,
    pub lock_path: String,
    pub supported_modes: Vec<String>,
    pub never_passes_no_auth: bool,
    pub descriptor_preview: InstalledServiceDescriptor,
}

pub fn default_ai4j_dir() -> Result<PathBuf, String> {
    let home = user_home_dir().ok_or_else(|| "Unable to resolve user home directory".to_string())?;
    let dir = home.join(".ai4j");
    fs::create_dir_all(&dir)
        .map_err(|err| format!("Failed to create '{}': {}", dir.display(), err))?;
    Ok(dir)
}

fn user_home_dir() -> Option<PathBuf> {
    #[cfg(target_os = "windows")]
    {
        env::var_os("USERPROFILE")
            .map(PathBuf::from)
            .or_else(|| env::var_os("HOME").map(PathBuf::from))
    }
    #[cfg(not(target_os = "windows"))]
    {
        env::var_os("HOME").map(PathBuf::from)
    }
}

pub fn current_platform_name() -> &'static str {
    #[cfg(target_os = "windows")]
    {
        "windows"
    }
    #[cfg(target_os = "macos")]
    {
        "macos"
    }
    #[cfg(all(not(target_os = "windows"), not(target_os = "macos")))]
    {
        "linux"
    }
}

pub fn now_epoch_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

pub fn token_file_path(base_dir: &Path) -> PathBuf {
    base_dir.join(TOKEN_FILE_NAME)
}

pub fn lock_file_path(base_dir: &Path) -> PathBuf {
    base_dir.join(LOCK_FILE_NAME)
}

pub fn mode_file_path(base_dir: &Path) -> PathBuf {
    base_dir.join(MODE_FILE_NAME)
}

pub fn load_lifecycle_mode(base_dir: &Path) -> HostLifecycleMode {
    if let Ok(raw) = env::var("AI4J_HOST_LIFECYCLE_MODE") {
        if let Ok(parsed) = HostLifecycleMode::parse(&raw) {
            return parsed;
        }
    }
    let path = mode_file_path(base_dir);
    if let Ok(content) = fs::read_to_string(&path) {
        if let Ok(parsed) = serde_json::from_str::<PersistedLifecycleMode>(&content) {
            return parsed.mode;
        }
    }
    HostLifecycleMode::DesktopManaged
}

pub fn save_lifecycle_mode(base_dir: &Path, mode: HostLifecycleMode) -> Result<(), String> {
    fs::create_dir_all(base_dir)
        .map_err(|err| format!("Failed to create '{}': {}", base_dir.display(), err))?;
    let payload = PersistedLifecycleMode {
        mode,
        updated_at: now_epoch_millis(),
    };
    let bytes = serde_json::to_vec_pretty(&payload)
        .map_err(|err| format!("Failed to serialize lifecycle mode: {}", err))?;
    write_atomic(&mode_file_path(base_dir), &bytes)
}

/// Generate a 256-bit cryptographically random hex token using the OS CSPRNG.
pub fn generate_crypto_token() -> Result<String, String> {
    let mut bytes = [0u8; 32];
    fill_os_random(&mut bytes)?;
    Ok(hex::encode(bytes))
}

#[cfg(target_os = "windows")]
fn fill_os_random(buf: &mut [u8]) -> Result<(), String> {
    const BCRYPT_USE_SYSTEM_PREFERRED_RNG: u32 = 0x0000_0002;
    #[link(name = "bcrypt")]
    extern "system" {
        fn BCryptGenRandom(
            h_algorithm: *mut std::ffi::c_void,
            pb_buffer: *mut u8,
            cb_buffer: u32,
            dw_flags: u32,
        ) -> i32;
    }
    let status = unsafe {
        BCryptGenRandom(
            std::ptr::null_mut(),
            buf.as_mut_ptr(),
            buf.len() as u32,
            BCRYPT_USE_SYSTEM_PREFERRED_RNG,
        )
    };
    if status == 0 {
        Ok(())
    } else {
        Err(format!("BCryptGenRandom failed with NTSTATUS 0x{:08x}", status))
    }
}

#[cfg(not(target_os = "windows"))]
fn fill_os_random(buf: &mut [u8]) -> Result<(), String> {
    let mut f = fs::File::open("/dev/urandom")
        .map_err(|err| format!("Failed to open /dev/urandom: {}", err))?;
    f.read_exact(buf)
        .map_err(|err| format!("Failed to read random bytes: {}", err))
}

/// Ensure a persistent cryptographically random token exists at `token_path`
/// with owner-only filesystem permissions (`0600` on Unix, owner-only ACL on Windows).
pub fn ensure_persistent_token(token_path: &Path) -> Result<String, String> {
    if let Some(parent) = token_path.parent() {
        fs::create_dir_all(parent)
            .map_err(|err| format!("Failed to create token directory '{}': {}", parent.display(), err))?;
    }
    if token_path.is_file() {
        if let Ok(existing) = fs::read_to_string(token_path) {
            let trimmed = existing.trim();
            if trimmed.len() >= 32 {
                let _ = apply_owner_only_permissions(token_path);
                return Ok(trimmed.to_string());
            }
        }
    }
    let token = generate_crypto_token()?;
    write_atomic(token_path, token.as_bytes())?;
    apply_owner_only_permissions(token_path)?;
    Ok(token)
}

pub fn read_token_file(token_path: &Path) -> Option<String> {
    fs::read_to_string(token_path)
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

#[cfg(unix)]
pub fn apply_owner_only_permissions(path: &Path) -> Result<(), String> {
    use std::os::unix::fs::PermissionsExt;
    let perms = fs::Permissions::from_mode(0o600);
    fs::set_permissions(path, perms)
        .map_err(|err| format!("Failed to set 0600 on '{}': {}", path.display(), err))
}

#[cfg(target_os = "windows")]
pub fn apply_owner_only_permissions(path: &Path) -> Result<(), String> {
    if let Ok(user) = env::var("USERNAME") {
        let trimmed = user.trim();
        if !trimmed.is_empty() {
            let mut cmd = Command::new("icacls");
            cmd.arg(path)
                .arg("/inheritance:r")
                .arg("/grant:r")
                .arg(format!("{}:(R,W)", trimmed))
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .creation_flags(CREATE_NO_WINDOW);
            let _ = cmd.status();
        }
    }
    Ok(())
}

fn write_atomic(target: &Path, content: &[u8]) -> Result<(), String> {
    if let Some(parent) = target.parent() {
        fs::create_dir_all(parent)
            .map_err(|err| format!("Failed to create '{}': {}", parent.display(), err))?;
    }
    let tmp_name = format!(
        "{}.{}.tmp",
        target
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("ai4j"),
        std::process::id()
    );
    let tmp_path = target
        .parent()
        .unwrap_or_else(|| Path::new("."))
        .join(tmp_name);
    fs::write(&tmp_path, content)
        .map_err(|err| format!("Failed to write temp file '{}': {}", tmp_path.display(), err))?;
    if target.exists() {
        let _ = fs::remove_file(target);
    }
    fs::rename(&tmp_path, target).map_err(|err| {
        let _ = fs::remove_file(&tmp_path);
        format!("Failed to move '{}' -> '{}': {}", tmp_path.display(), target.display(), err)
    })
}

pub fn write_lock_file_atomic(lock_path: &Path, lock: &DaemonLockFile) -> Result<(), String> {
    let bytes = serde_json::to_vec_pretty(lock)
        .map_err(|err| format!("Failed to serialize lockfile: {}", err))?;
    write_atomic(lock_path, &bytes)
}

pub fn read_lock_file(lock_path: &Path) -> Result<Option<DaemonLockFile>, String> {
    if !lock_path.is_file() {
        return Ok(None);
    }
    let raw = fs::read_to_string(lock_path)
        .map_err(|err| format!("Failed to read lockfile '{}': {}", lock_path.display(), err))?;
    let parsed = serde_json::from_str::<DaemonLockFile>(&raw)
        .map_err(|err| format!("Invalid lockfile JSON '{}': {}", lock_path.display(), err))?;
    Ok(Some(parsed))
}

#[cfg(target_os = "windows")]
pub fn is_pid_alive(pid: u32) -> bool {
    if pid == 0 {
        return false;
    }
    const PROCESS_QUERY_LIMITED_INFORMATION: u32 = 0x1000;
    const STILL_ACTIVE: u32 = 259;
    #[link(name = "kernel32")]
    extern "system" {
        fn OpenProcess(access: u32, inherit_handle: i32, process_id: u32) -> *mut std::ffi::c_void;
        fn GetExitCodeProcess(process: *mut std::ffi::c_void, exit_code: *mut u32) -> i32;
        fn CloseHandle(handle: *mut std::ffi::c_void) -> i32;
    }
    unsafe {
        let handle = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if handle.is_null() {
            return false;
        }
        let mut exit_code: u32 = 0;
        let ok = GetExitCodeProcess(handle, &mut exit_code);
        CloseHandle(handle);
        ok != 0 && exit_code == STILL_ACTIVE
    }
}

#[cfg(not(target_os = "windows"))]
pub fn is_pid_alive(pid: u32) -> bool {
    if pid == 0 {
        return false;
    }
    extern "C" {
        fn kill(pid: i32, sig: i32) -> i32;
    }
    let rc = unsafe { kill(pid as i32, 0) };
    if rc == 0 {
        return true;
    }
    // EPERM (1) means process exists but owned by another user
    std::io::Error::last_os_error().raw_os_error() == Some(1)
}

pub fn discover_lock_with_probes<F, P>(
    base_dir: &Path,
    expected_version: &str,
    pid_probe: P,
    health_probe: F,
) -> StandaloneLockDiscovery
where
    P: Fn(u32) -> bool,
    F: Fn(u16) -> bool,
{
    let lock_path = lock_file_path(base_dir);
    let default_token_path = token_file_path(base_dir);
    let lock_path_str = lock_path.to_string_lossy().to_string();
    let default_token_str = default_token_path.to_string_lossy().to_string();

    let parsed = match read_lock_file(&lock_path) {
        Ok(Some(l)) => l,
        _ => {
            return StandaloneLockDiscovery {
                found: false,
                alive: false,
                healthy: false,
                stale_pid_cleaned: false,
                upgrade_required: false,
                lock: None,
                auth_token: read_token_file(&default_token_path),
                token_path: default_token_str,
                lock_path: lock_path_str,
            };
        }
    };

    let alive = pid_probe(parsed.pid);
    if !alive {
        let _ = fs::remove_file(&lock_path);
        return StandaloneLockDiscovery {
            found: false,
            alive: false,
            healthy: false,
            stale_pid_cleaned: true,
            upgrade_required: false,
            lock: None,
            auth_token: read_token_file(&default_token_path),
            token_path: default_token_str,
            lock_path: lock_path_str,
        };
    }

    let healthy = health_probe(parsed.port);
    let token_candidate = if parsed.token_path.trim().is_empty() {
        default_token_path.clone()
    } else {
        PathBuf::from(parsed.token_path.trim())
    };
    let auth_token = read_token_file(&token_candidate).or_else(|| read_token_file(&default_token_path));
    let upgrade_required = !expected_version.trim().is_empty()
        && !parsed.version.trim().is_empty()
        && parsed.version.trim() != expected_version.trim();

    StandaloneLockDiscovery {
        found: true,
        alive,
        healthy,
        stale_pid_cleaned: false,
        upgrade_required,
        token_path: token_candidate.to_string_lossy().to_string(),
        lock_path: lock_path_str,
        lock: Some(parsed),
        auth_token,
    }
}

/// Request a smooth graceful shutdown of a running local daemon over HTTP with a bounded timeout.
pub fn request_graceful_shutdown_with_timeout(
    port: u16,
    token: &str,
    timeout: Duration,
) -> Result<bool, String> {
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let connect_timeout = timeout.min(Duration::from_millis(800));
    let mut stream = TcpStream::connect_timeout(&addr, connect_timeout)
        .map_err(|err| format!("Failed to connect to daemon on port {}: {}", port, err))?;
    let _ = stream.set_read_timeout(Some(timeout));
    let _ = stream.set_write_timeout(Some(timeout));
    let req = format!(
        "POST /shutdown HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nAuthorization: Bearer {}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
        port,
        token.trim()
    );
    stream
        .write_all(req.as_bytes())
        .map_err(|err| format!("Failed to send shutdown request: {}", err))?;
    let mut buf = [0u8; 256];
    let n = stream.read(&mut buf).unwrap_or(0);
    let head = String::from_utf8_lossy(&buf[..n]);
    Ok(head.starts_with("HTTP/1.1 200") || head.starts_with("HTTP/1.0 200"))
}

/// Request a smooth graceful shutdown of a running standalone daemon before relaunching an upgraded version.
pub fn request_graceful_shutdown_for_upgrade(port: u16, token: &str) -> Result<bool, String> {
    request_graceful_shutdown_with_timeout(port, token, Duration::from_secs(2))
}

/// Build CLI arguments for spawning `ai4j-cli serve`.
///
/// SECURITY MANDATE (T25): Never emits `--no-auth`. Always supplies `--token-file` and `--lock-file`,
/// and adds `--standalone-service` when `mode == HostLifecycleMode::StandaloneLocalService`.
pub fn build_daemon_launch_args(
    mode: HostLifecycleMode,
    jar_path: &Path,
    host: &str,
    port: u16,
    workspace: Option<&Path>,
    token_path: &Path,
    lock_path: &Path,
) -> Vec<String> {
    let mut args = vec![
        "-jar".to_string(),
        jar_path.to_string_lossy().to_string(),
        "serve".to_string(),
        "--host".to_string(),
        host.to_string(),
        "--port".to_string(),
        port.to_string(),
        "--token-file".to_string(),
        token_path.to_string_lossy().to_string(),
        "--lock-file".to_string(),
        lock_path.to_string_lossy().to_string(),
    ];
    if mode == HostLifecycleMode::StandaloneLocalService {
        args.push("--standalone-service".to_string());
    }
    if let Some(ws) = workspace {
        args.push("--workspace".to_string());
        args.push(ws.to_string_lossy().to_string());
    }
    args
}

/// Configure a `Command` to launch detached from the desktop app's process group.
pub fn configure_detached_command(cmd: &mut Command) {
    #[cfg(target_os = "windows")]
    {
        cmd.creation_flags(CREATE_NO_WINDOW | DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP);
    }
    #[cfg(unix)]
    {
        use std::os::unix::process::CommandExt;
        cmd.process_group(0);
    }
    #[cfg(all(not(target_os = "windows"), not(unix)))]
    {
        let _ = cmd;
    }
}

pub fn build_quit_impact_summary(
    mode: HostLifecycleMode,
    daemon_running: bool,
    active_run_count: usize,
    impacted_schedules: Vec<ImpactedScheduleSummary>,
) -> QuitImpactSummary {
    let enabled_schedule_count = impacted_schedules.len();
    if mode == HostLifecycleMode::StandaloneLocalService {
        return QuitImpactSummary {
            mode,
            will_kill_daemon: false,
            daemon_running,
            active_run_count,
            enabled_schedule_count,
            impacted_schedules,
            recommended_action: "safe_quit_detached".to_string(),
            summary_message: "当前由本机独立服务托管，退出桌面端不会停止后台守护进程与定时巡检。".to_string(),
        };
    }

    let will_kill_daemon = daemon_running;
    let has_impact = will_kill_daemon && (active_run_count > 0 || enabled_schedule_count > 0);
    let recommended_action = if has_impact {
        "hide_to_tray".to_string()
    } else {
        "confirm_quit".to_string()
    };
    let summary_message = if has_impact {
        format!(
            "完全退出将停止本机桌面托管引擎，中断 {} 个运行中任务并使 {} 个已启用定时任务离线；建议改为最小化到托盘或切换为本机独立服务。",
            active_run_count, enabled_schedule_count
        )
    } else if will_kill_daemon {
        "完全退出将关闭桌面托管的本机守护进程。".to_string()
    } else {
        "本机守护进程未运行，可直接退出。".to_string()
    };

    QuitImpactSummary {
        mode,
        will_kill_daemon,
        daemon_running,
        active_run_count,
        enabled_schedule_count,
        impacted_schedules,
        recommended_action,
        summary_message,
    }
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct DaemonQuitImpactPayload {
    #[serde(default)]
    active_run_count: usize,
    #[serde(default)]
    impacted_schedules: Vec<ImpactedScheduleSummary>,
}

pub fn query_daemon_quit_impact(
    port: u16,
    token: Option<&str>,
) -> Option<(usize, Vec<ImpactedScheduleSummary>)> {
    if port == 0 {
        return None;
    }
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_millis(500)).ok()?;
    let _ = stream.set_read_timeout(Some(Duration::from_millis(1200)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(500)));

    let auth_line = token
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|t| format!("Authorization: Bearer {}\r\n", t))
        .unwrap_or_default();
    let req = format!(
        "GET /harness/host/quit-impact HTTP/1.1\r\nHost: 127.0.0.1:{}\r\n{}Connection: close\r\n\r\n",
        port, auth_line
    );
    stream.write_all(req.as_bytes()).ok()?;

    let mut raw = Vec::new();
    let _ = stream.read_to_end(&mut raw);
    let text = String::from_utf8_lossy(&raw);
    let body_idx = text.find("\r\n\r\n")?;
    let header_part = &text[..body_idx];
    if !header_part.starts_with("HTTP/1.1 200") && !header_part.starts_with("HTTP/1.0 200") {
        return None;
    }
    let body = &text[body_idx + 4..];
    let parsed = serde_json::from_str::<DaemonQuitImpactPayload>(body).ok()?;
    Some((parsed.active_run_count, parsed.impacted_schedules))
}

fn xml_escape(input: &str) -> String {
    input
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

fn ps_single_quote(input: &str) -> String {
    format!("'{}'", input.replace('\'', "''"))
}

fn quote_windows_arg(arg: &str) -> String {
    if arg.chars().any(char::is_whitespace) || arg.contains('"') {
        format!("\"{}\"", arg.replace('"', "\\\""))
    } else {
        arg.to_string()
    }
}

fn quote_systemd_arg(arg: &str) -> String {
    if arg.chars().any(char::is_whitespace) || arg.contains('"') || arg.contains('\\') {
        let escaped = arg.replace('\\', "\\\\").replace('"', "\\\"");
        format!("\"{}\"", escaped)
    } else {
        arg.to_string()
    }
}

pub fn render_windows_scheduled_task_xml(spec: &ServiceDescriptorSpec) -> String {
    let mut arg_parts: Vec<String> = spec
        .jvm_args
        .iter()
        .map(|a| a.trim())
        .filter(|a| !a.is_empty())
        .map(quote_windows_arg)
        .collect();
    arg_parts.extend([
        format!("-jar \"{}\"", spec.jar_path),
        "serve".to_string(),
        "--standalone-service".to_string(),
        format!("--host {}", spec.host),
        format!("--port {}", spec.port),
        format!("--token-file \"{}\"", spec.token_path),
        format!("--lock-file \"{}\"", spec.lock_path),
    ]);
    if let Some(ws) = spec.workspace_dir.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        arg_parts.push(format!("--workspace \"{}\"", ws));
    }
    let joined_args = arg_parts.join(" ");
    format!(
        r#"<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <RegistrationInfo>
    <Description>AI4J Studio Standalone Local Daemon Service (token-authenticated)</Description>
    <URI>\AI4J\StudioStandaloneDaemon</URI>
  </RegistrationInfo>
  <Triggers>
    <LogonTrigger>
      <Enabled>true</Enabled>
    </LogonTrigger>
  </Triggers>
  <Principals>
    <Principal id="Author">
      <LogonType>InteractiveToken</LogonType>
      <RunLevel>LeastPrivilege</RunLevel>
    </Principal>
  </Principals>
  <Settings>
    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
    <RestartOnFailure>
      <Interval>PT1M</Interval>
      <Count>5</Count>
    </RestartOnFailure>
    <Enabled>true</Enabled>
    <Hidden>true</Hidden>
  </Settings>
  <Actions Context="Author">
    <Exec>
      <Command>{command}</Command>
      <Arguments>{arguments}</Arguments>
    </Exec>
  </Actions>
</Task>
"#,
        command = xml_escape(&spec.java_path),
        arguments = xml_escape(&joined_args)
    )
}

pub fn render_windows_service_powershell(spec: &ServiceDescriptorSpec, xml_path: &Path) -> String {
    format!(
        r#"$ErrorActionPreference = 'Stop'
$taskName = 'AI4J-Studio-Standalone-Daemon'
$xmlPath = {xml}
$tokenPath = {token}
if (-not (Test-Path $tokenPath)) {{
    throw "Persistent daemon token missing at $tokenPath. Refusing to start without authentication."
}}
$xmlContent = Get-Content -Path $xmlPath -Raw -Encoding UTF8
Register-ScheduledTask -TaskName $taskName -Xml $xmlContent -Force | Out-Null
Start-ScheduledTask -TaskName $taskName
Write-Host "Installed and started $taskName (authenticated via $tokenPath)."
"#,
        xml = ps_single_quote(&xml_path.to_string_lossy()),
        token = ps_single_quote(&spec.token_path)
    )
}

pub fn render_macos_launch_agent_plist(spec: &ServiceDescriptorSpec) -> String {
    let mut args = vec![spec.java_path.clone()];
    args.extend(
        spec.jvm_args
            .iter()
            .map(|a| a.trim())
            .filter(|a| !a.is_empty())
            .map(str::to_string),
    );
    args.extend([
        "-jar".to_string(),
        spec.jar_path.clone(),
        "serve".to_string(),
        "--standalone-service".to_string(),
        "--host".to_string(),
        spec.host.clone(),
        "--port".to_string(),
        spec.port.to_string(),
        "--token-file".to_string(),
        spec.token_path.clone(),
        "--lock-file".to_string(),
        spec.lock_path.clone(),
    ]);
    if let Some(ws) = spec.workspace_dir.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        args.push("--workspace".to_string());
        args.push(ws.to_string());
    }
    let rendered_args = args
        .iter()
        .map(|a| format!("    <string>{}</string>", xml_escape(a)))
        .collect::<Vec<_>>()
        .join("\n");
    format!(
        r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>com.ai4j.studio.daemon</string>
  <key>ProgramArguments</key>
  <array>
{args}
  </array>
  <key>RunAtLoad</key>
  <true/>
  <key>KeepAlive</key>
  <dict>
    <key>SuccessfulExit</key>
    <false/>
  </dict>
  <key>StandardOutPath</key>
  <string>{log}</string>
  <key>StandardErrorPath</key>
  <string>{log}</string>
</dict>
</plist>
"#,
        args = rendered_args,
        log = xml_escape(&spec.log_path)
    )
}

pub fn render_linux_systemd_user_unit(spec: &ServiceDescriptorSpec) -> String {
    let mut exec_parts = vec![format!("\"{}\"", spec.java_path)];
    exec_parts.extend(
        spec.jvm_args
            .iter()
            .map(|a| a.trim())
            .filter(|a| !a.is_empty())
            .map(quote_systemd_arg),
    );
    exec_parts.extend([
        "-jar".to_string(),
        format!("\"{}\"", spec.jar_path),
        "serve".to_string(),
        "--standalone-service".to_string(),
        "--host".to_string(),
        spec.host.clone(),
        "--port".to_string(),
        spec.port.to_string(),
        "--token-file".to_string(),
        format!("\"{}\"", spec.token_path),
        "--lock-file".to_string(),
        format!("\"{}\"", spec.lock_path),
    ]);
    if let Some(ws) = spec.workspace_dir.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        exec_parts.push("--workspace".to_string());
        exec_parts.push(format!("\"{}\"", ws));
    }
    format!(
        r#"[Unit]
Description=AI4J Studio Standalone Local Daemon Service
After=network.target

[Service]
Type=simple
ExecStart={exec_start}
Restart=on-failure
RestartSec=3
StandardOutput=append:{log}
StandardError=append:{log}

[Install]
WantedBy=default.target
"#,
        exec_start = exec_parts.join(" "),
        log = spec.log_path
    )
}

pub fn build_service_descriptor(
    platform: &str,
    install_dir: &Path,
    spec: &ServiceDescriptorSpec,
) -> Result<InstalledServiceDescriptor, String> {
    let normalized = platform.trim().to_ascii_lowercase();
    match normalized.as_str() {
        "windows" | "win32" => {
            let file_name = "ai4j-studio-daemon-task.xml".to_string();
            let file_path = install_dir.join(&file_name);
            let helper_name = "install-ai4j-standalone-service.ps1".to_string();
            let helper_path = install_dir.join(&helper_name);
            let xml = render_windows_scheduled_task_xml(spec);
            let ps1 = render_windows_service_powershell(spec, &file_path);
            Ok(InstalledServiceDescriptor {
                platform: "windows".to_string(),
                file_name,
                file_path: file_path.to_string_lossy().to_string(),
                helper_script_name: Some(helper_name),
                helper_script_path: Some(helper_path.to_string_lossy().to_string()),
                content: xml,
                helper_script_content: Some(ps1),
                install_command: format!(
                    "powershell -ExecutionPolicy Bypass -File \"{}\"",
                    helper_path.display()
                ),
                uninstall_command: "Unregister-ScheduledTask -TaskName 'AI4J-Studio-Standalone-Daemon' -Confirm:$false".to_string(),
                never_passes_no_auth: true,
            })
        }
        "macos" | "darwin" => {
            let file_name = "com.ai4j.studio.daemon.plist".to_string();
            let file_path = install_dir.join(&file_name);
            let plist = render_macos_launch_agent_plist(spec);
            Ok(InstalledServiceDescriptor {
                platform: "macos".to_string(),
                file_name,
                file_path: file_path.to_string_lossy().to_string(),
                helper_script_name: None,
                helper_script_path: None,
                content: plist,
                helper_script_content: None,
                install_command: format!(
                    "launchctl bootstrap gui/$(id -u) \"{}\"",
                    file_path.display()
                ),
                uninstall_command: format!(
                    "launchctl bootout gui/$(id -u) \"{}\"",
                    file_path.display()
                ),
                never_passes_no_auth: true,
            })
        }
        "linux" => {
            let file_name = "ai4j-studio-daemon.service".to_string();
            let file_path = install_dir.join(&file_name);
            let unit = render_linux_systemd_user_unit(spec);
            Ok(InstalledServiceDescriptor {
                platform: "linux".to_string(),
                file_name,
                file_path: file_path.to_string_lossy().to_string(),
                helper_script_name: None,
                helper_script_path: None,
                content: unit,
                helper_script_content: None,
                install_command: "systemctl --user daemon-reload && systemctl --user enable --now ai4j-studio-daemon.service".to_string(),
                uninstall_command: "systemctl --user disable --now ai4j-studio-daemon.service".to_string(),
                never_passes_no_auth: true,
            })
        }
        other => Err(format!("Unsupported service descriptor platform: {}", other)),
    }
}

pub fn write_service_descriptor(
    platform: &str,
    install_dir: &Path,
    spec: &ServiceDescriptorSpec,
) -> Result<InstalledServiceDescriptor, String> {
    fs::create_dir_all(install_dir)
        .map_err(|err| format!("Failed to create service dir '{}': {}", install_dir.display(), err))?;
    let desc = build_service_descriptor(platform, install_dir, spec)?;
    write_atomic(Path::new(&desc.file_path), desc.content.as_bytes())?;
    if let (Some(helper_path), Some(helper_content)) =
        (desc.helper_script_path.as_deref(), desc.helper_script_content.as_deref())
    {
        write_atomic(Path::new(helper_path), helper_content.as_bytes())?;
    }
    Ok(desc)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    static TEST_SEQ: AtomicU64 = AtomicU64::new(1);

    fn make_temp_dir(label: &str) -> PathBuf {
        let seq = TEST_SEQ.fetch_add(1, Ordering::SeqCst);
        let dir = env::temp_dir().join(format!(
            "ai4j-w15-standalone-{}-{}-{}",
            label,
            std::process::id(),
            seq
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).expect("create temp test dir");
        dir
    }

    fn sample_spec(dir: &Path) -> ServiceDescriptorSpec {
        ServiceDescriptorSpec {
            java_path: dir.join("jre").join("bin").join("java").to_string_lossy().to_string(),
            jar_path: dir.join("runtime").join("ai4j-cli.jar").to_string_lossy().to_string(),
            jvm_args: vec![
                "-Dfile.encoding=UTF-8".to_string(),
                "-XX:+UseCompactObjectHeaders".to_string(),
                "-XX:G1PeriodicGCInterval=60000".to_string(),
                "--enable-native-access=ALL-UNNAMED".to_string(),
                format!(
                    "-XX:AOTCache={}",
                    dir.join("runtime").join("ai4j-cli.aot").display()
                ),
            ],
            workspace_dir: Some(dir.join("workspace").to_string_lossy().to_string()),
            host: "127.0.0.1".to_string(),
            port: DEFAULT_STANDALONE_PORT,
            token_path: token_file_path(dir).to_string_lossy().to_string(),
            lock_path: lock_file_path(dir).to_string_lossy().to_string(),
            log_path: dir.join("standalone-daemon.log").to_string_lossy().to_string(),
        }
    }

    #[test]
    fn persistent_token_is_crypto_random_persisted_and_reused() {
        let dir = make_temp_dir("token");
        let path = token_file_path(&dir);

        let token1 = ensure_persistent_token(&path).expect("generate token");
        assert_eq!(token1.len(), 64);
        assert!(token1.chars().all(|c| c.is_ascii_hexdigit()));

        let token2 = ensure_persistent_token(&path).expect("reuse token");
        assert_eq!(token1, token2);

        let other = generate_crypto_token().expect("second crypto token");
        assert_ne!(token1, other);

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(&path).expect("meta").permissions().mode() & 0o777;
            assert_eq!(mode, 0o600);
        }

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn launch_args_never_emit_no_auth_and_enable_standalone_flag() {
        let dir = make_temp_dir("args");
        let jar = dir.join("ai4j-cli.jar");
        let ws = dir.join("ws");
        let tok = token_file_path(&dir);
        let lock = lock_file_path(&dir);

        let standalone_args = build_daemon_launch_args(
            HostLifecycleMode::StandaloneLocalService,
            &jar,
            "127.0.0.1",
            18080,
            Some(&ws),
            &tok,
            &lock,
        );
        assert!(!standalone_args.iter().any(|a| a == "--no-auth"));
        assert!(standalone_args.iter().any(|a| a == "--standalone-service"));
        assert!(standalone_args.iter().any(|a| a == "--token-file"));
        assert!(standalone_args.iter().any(|a| a == "--lock-file"));

        let desktop_args = build_daemon_launch_args(
            HostLifecycleMode::DesktopManaged,
            &jar,
            "127.0.0.1",
            18081,
            Some(&ws),
            &tok,
            &lock,
        );
        assert!(!desktop_args.iter().any(|a| a == "--no-auth"));
        assert!(!desktop_args.iter().any(|a| a == "--standalone-service"));
        assert!(desktop_args.iter().any(|a| a == "--token-file"));

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn os_service_descriptors_cover_windows_macos_linux_without_no_auth() {
        let dir = make_temp_dir("descriptors");
        let spec = sample_spec(&dir);

        let win = write_service_descriptor("windows", &dir, &spec).expect("windows descriptor");
        assert!(win.never_passes_no_auth);
        assert!(win.content.contains("--standalone-service"));
        assert!(win.content.contains("--token-file"));
        assert!(win.content.contains("--lock-file"));
        assert!(!win.content.contains("--no-auth"));
        assert!(Path::new(&win.file_path).is_file());
        let ps_content = win.helper_script_content.expect("powershell helper");
        assert!(ps_content.contains("Register-ScheduledTask"));
        assert!(!ps_content.contains("--no-auth"));
        assert!(Path::new(win.helper_script_path.as_deref().unwrap()).is_file());

        let mac = write_service_descriptor("macos", &dir, &spec).expect("macos descriptor");
        assert!(mac.content.contains("com.ai4j.studio.daemon"));
        assert!(mac.content.contains("--standalone-service"));
        assert!(mac.content.contains("--token-file"));
        assert!(!mac.content.contains("--no-auth"));
        assert!(Path::new(&mac.file_path).is_file());

        let linux = write_service_descriptor("linux", &dir, &spec).expect("linux descriptor");
        assert!(linux.content.contains("[Service]"));
        assert!(linux.content.contains("WantedBy=default.target"));
        assert!(linux.content.contains("--standalone-service"));
        assert!(linux.content.contains("--token-file"));
        assert!(!linux.content.contains("--no-auth"));
        assert!(Path::new(&linux.file_path).is_file());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn lockfile_discovery_cleans_stale_pid_and_detects_upgrade_mismatch() {
        let dir = make_temp_dir("lock");
        let token_path = token_file_path(&dir);
        let lock_path = lock_file_path(&dir);
        let token = ensure_persistent_token(&token_path).expect("token");

        // 1. Stale PID gets cleaned up automatically
        let stale_lock = DaemonLockFile {
            url: "http://127.0.0.1:18080".to_string(),
            port: 18080,
            pid: 999_999,
            mode: HostLifecycleMode::StandaloneLocalService,
            token_path: token_path.to_string_lossy().to_string(),
            started_at: now_epoch_millis(),
            version: "0.1.0".to_string(),
        };
        write_lock_file_atomic(&lock_path, &stale_lock).expect("write stale lock");
        let stale_res = discover_lock_with_probes(&dir, "0.1.1", |_| false, |_| false);
        assert!(!stale_res.found);
        assert!(!stale_res.alive);
        assert!(stale_res.stale_pid_cleaned);
        assert!(!lock_path.exists());

        // 2. Live PID with older version signals smooth upgrade restart
        let live_lock = DaemonLockFile {
            url: "http://127.0.0.1:18080".to_string(),
            port: 18080,
            pid: std::process::id(),
            mode: HostLifecycleMode::StandaloneLocalService,
            token_path: token_path.to_string_lossy().to_string(),
            started_at: now_epoch_millis(),
            version: "0.1.0".to_string(),
        };
        write_lock_file_atomic(&lock_path, &live_lock).expect("write live lock");
        let live_res = discover_lock_with_probes(&dir, "0.1.1", is_pid_alive, |_| true);
        assert!(live_res.found);
        assert!(live_res.alive);
        assert!(live_res.healthy);
        assert!(!live_res.stale_pid_cleaned);
        assert!(live_res.upgrade_required);
        assert_eq!(live_res.auth_token.as_deref(), Some(token.as_str()));

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn quit_impact_never_kills_standalone_service_and_warns_desktop_managed() {
        let impacted = vec![ImpactedScheduleSummary {
            id: "sched-1".to_string(),
            name: "每日代码巡检".to_string(),
            active_run: true,
            next_run_at: Some(1_760_000_000_000),
            host_location: "desktop_managed".to_string(),
        }];

        let standalone_summary = build_quit_impact_summary(
            HostLifecycleMode::StandaloneLocalService,
            true,
            1,
            impacted.clone(),
        );
        assert!(!standalone_summary.will_kill_daemon);
        assert_eq!(standalone_summary.recommended_action, "safe_quit_detached");

        let desktop_summary = build_quit_impact_summary(
            HostLifecycleMode::DesktopManaged,
            true,
            1,
            impacted,
        );
        assert!(desktop_summary.will_kill_daemon);
        assert_eq!(desktop_summary.recommended_action, "hide_to_tray");
        assert_eq!(desktop_summary.active_run_count, 1);
        assert_eq!(desktop_summary.enabled_schedule_count, 1);
    }

    #[test]
    fn os_service_descriptors_propagate_jdk25_and_aot_flags_with_spaces() {
        let dir = make_temp_dir("descriptors-aot");
        let aot_with_spaces = dir.join("AI4J Studio").join("runtime").join("ai4j-cli.aot");
        let mut spec = sample_spec(&dir);
        spec.jvm_args = vec![
            "-Dfile.encoding=UTF-8".to_string(),
            "-XX:+UseCompactObjectHeaders".to_string(),
            "-XX:G1PeriodicGCInterval=60000".to_string(),
            "--enable-native-access=ALL-UNNAMED".to_string(),
            format!("-XX:AOTCache={}", aot_with_spaces.display()),
        ];

        let win = render_windows_scheduled_task_xml(&spec);
        assert!(win.contains("-Dfile.encoding=UTF-8"));
        assert!(win.contains("-XX:+UseCompactObjectHeaders"));
        assert!(win.contains("-XX:G1PeriodicGCInterval=60000"));
        assert!(win.contains("--enable-native-access=ALL-UNNAMED"));
        assert!(
            win.contains(&xml_escape(&format!(
                "\"-XX:AOTCache={}\"",
                aot_with_spaces.display()
            ))),
            "Windows Scheduled Task XML must quote -XX:AOTCache when path contains spaces"
        );
        assert!(
            win.find("-XX:+UseCompactObjectHeaders").unwrap()
                < win.find("-jar").unwrap()
        );

        let mac = render_macos_launch_agent_plist(&spec);
        assert!(mac.contains("<string>-XX:+UseCompactObjectHeaders</string>"));
        assert!(mac.contains(&format!(
            "<string>-XX:AOTCache={}</string>",
            xml_escape(&aot_with_spaces.to_string_lossy())
        )));
        assert!(
            mac.find("-XX:+UseCompactObjectHeaders").unwrap()
                < mac.find("<string>-jar</string>").unwrap()
        );

        let linux = render_linux_systemd_user_unit(&spec);
        assert!(linux.contains("-XX:+UseCompactObjectHeaders"));
        assert!(linux.contains("--enable-native-access=ALL-UNNAMED"));
        assert!(linux.contains("-XX:AOTCache="));
        assert!(
            linux.find("-XX:+UseCompactObjectHeaders").unwrap()
                < linux.find(" -jar ").unwrap()
        );

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn lifecycle_mode_persists_and_roundtrips() {
        let dir = make_temp_dir("mode");
        assert_eq!(load_lifecycle_mode(&dir), HostLifecycleMode::DesktopManaged);
        save_lifecycle_mode(&dir, HostLifecycleMode::StandaloneLocalService).expect("save mode");
        assert_eq!(
            load_lifecycle_mode(&dir),
            HostLifecycleMode::StandaloneLocalService
        );
        let _ = fs::remove_dir_all(&dir);
    }
}
