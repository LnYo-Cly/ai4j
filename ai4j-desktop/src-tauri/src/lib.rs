use std::env;
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use serde::Serialize;
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, RunEvent, State, WindowEvent};
use tauri_plugin_dialog::{DialogExt, FilePath};

mod center_transport;
mod proxy_config;
mod shell_env;
mod standalone_service;
mod updater;
mod window_state;
mod windows_atomic_updater;

pub fn maybe_run_internal_apply_update() -> Option<i32> {
    windows_atomic_updater::maybe_run_internal_apply_update()
}

static QUITTING: AtomicBool = AtomicBool::new(false);
static QUIT_CHECK_IN_FLIGHT: AtomicBool = AtomicBool::new(false);

pub(crate) fn mark_quitting() {
    QUITTING.store(true, Ordering::SeqCst);
}

pub(crate) fn clear_quitting() {
    QUITTING.store(false, Ordering::SeqCst);
}

pub(crate) fn is_quitting() -> bool {
    QUITTING.load(Ordering::SeqCst)
}

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[cfg(target_os = "windows")]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

const HEALTH_POLL_TIMEOUT: Duration = Duration::from_secs(20);
const HEALTH_POLL_INTERVAL: Duration = Duration::from_millis(150);
const GRACEFUL_SHUTDOWN_TIMEOUT: Duration = Duration::from_millis(1500);
const SHUTDOWN_POLL_TIMEOUT: Duration = Duration::from_secs(4);
const SHUTDOWN_POLL_INTERVAL: Duration = Duration::from_millis(100);
const CHILD_EXIT_POLL_INTERVAL: Duration = Duration::from_millis(50);

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DaemonSessionAuth {
    pub url: String,
    pub port: u16,
    pub running: bool,
    pub ready: bool,
    pub auth_token: Option<String>,
    pub auth_mode: String,
    pub lifecycle_mode: standalone_service::HostLifecycleMode,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DaemonInfo {
    pub url: String,
    pub port: u16,
    pub running: bool,
    pub ready: bool,
    pub bundled_jre: bool,
    pub java_major_version: Option<u32>,
    pub last_error: Option<String>,
    pub auth_token: Option<String>,
    pub lifecycle_mode: standalone_service::HostLifecycleMode,
    pub detached: bool,
    pub token_path: Option<String>,
    pub lock_path: Option<String>,
}

struct DaemonInner {
    child: Option<Child>,
    port: u16,
    ready: bool,
    bundled_jre: bool,
    java_major_version: Option<u32>,
    last_error: Option<String>,
    auth_token: Option<String>,
    lifecycle_mode: standalone_service::HostLifecycleMode,
    detached: bool,
    token_path: Option<String>,
    lock_path: Option<String>,
}

impl Default for DaemonInner {
    fn default() -> Self {
        Self {
            child: None,
            port: 0,
            ready: false,
            bundled_jre: false,
            java_major_version: None,
            last_error: None,
            auth_token: None,
            lifecycle_mode: standalone_service::HostLifecycleMode::DesktopManaged,
            detached: false,
            token_path: None,
            lock_path: None,
        }
    }
}

pub struct DaemonProcessState {
    inner: Mutex<DaemonInner>,
}

impl DaemonProcessState {
    pub fn new() -> Self {
        let initial_mode = standalone_service::default_ai4j_dir()
            .map(|dir| standalone_service::load_lifecycle_mode(&dir))
            .unwrap_or_default();
        let mut inner = DaemonInner::default();
        inner.lifecycle_mode = initial_mode;
        Self {
            inner: Mutex::new(inner),
        }
    }

    pub fn lifecycle_mode(&self) -> standalone_service::HostLifecycleMode {
        self.inner
            .lock()
            .map(|g| g.lifecycle_mode)
            .unwrap_or_default()
    }

    pub fn set_lifecycle_mode(
        &self,
        mode: standalone_service::HostLifecycleMode,
    ) -> Result<(), String> {
        let ai4j_dir = standalone_service::default_ai4j_dir()?;
        standalone_service::save_lifecycle_mode(&ai4j_dir, mode)?;
        self.apply_lifecycle_mode_preference(mode);
        Ok(())
    }

    /// Update the configured lifecycle mode preference without falsifying `guard.detached`
    /// for an already-running process (`guard.detached` is strictly owned by `start()`).
    pub(crate) fn apply_lifecycle_mode_preference(
        &self,
        mode: standalone_service::HostLifecycleMode,
    ) {
        if let Ok(mut guard) = self.inner.lock() {
            guard.lifecycle_mode = mode;
            if guard.child.is_some() {
                guard.detached = false;
            }
        }
    }

    pub fn start(&self, app: &AppHandle) -> Result<DaemonInfo, String> {
        let ai4j_dir = standalone_service::default_ai4j_dir()?;
        let mode = standalone_service::load_lifecycle_mode(&ai4j_dir);
        let token_path = standalone_service::token_file_path(&ai4j_dir);
        let lock_path = standalone_service::lock_file_path(&ai4j_dir);
        let persistent_token = standalone_service::ensure_persistent_token(&token_path)?;
        let app_version = app.package_info().version.to_string();

        if mode == standalone_service::HostLifecycleMode::StandaloneLocalService {
            let discovered = standalone_service::discover_lock_with_probes(
                &ai4j_dir,
                &app_version,
                standalone_service::is_pid_alive,
                probe_health_endpoint,
            );
            if discovered.found && discovered.alive && discovered.healthy {
                if let Some(lock) = discovered.lock.clone() {
                    let active_token = discovered
                        .auth_token
                        .clone()
                        .unwrap_or_else(|| persistent_token.clone());
                    if discovered.upgrade_required {
                        let _ = standalone_service::request_graceful_shutdown_for_upgrade(
                            lock.port,
                            &active_token,
                        );
                        let _ = wait_for_daemon_shutdown(
                            Some(lock.pid),
                            lock.port,
                            SHUTDOWN_POLL_TIMEOUT,
                        );
                    } else {
                        if let Ok(mut guard) = self.inner.lock() {
                            guard.child = None;
                            guard.port = lock.port;
                            guard.ready = true;
                            guard.last_error = None;
                            guard.auth_token = Some(active_token.clone());
                            guard.lifecycle_mode = mode;
                            guard.detached = true;
                            guard.token_path = Some(lock.token_path.clone());
                            guard.lock_path = Some(discovered.lock_path.clone());
                        }
                        return Ok(DaemonInfo {
                            url: lock.url,
                            port: lock.port,
                            running: true,
                            ready: true,
                            bundled_jre: false,
                            java_major_version: None,
                            last_error: None,
                            auth_token: Some(active_token),
                            lifecycle_mode: mode,
                            detached: true,
                            token_path: Some(lock.token_path),
                            lock_path: Some(discovered.lock_path),
                        });
                    }
                }
            }
        } else {
            self.stop_managed_child();
        }

        let port = if mode == standalone_service::HostLifecycleMode::StandaloneLocalService {
            pick_standalone_port()?
        } else {
            pick_daemon_port()?
        };
        let (java_path_raw, bundled_jre) = resolve_java_binary(app)
            .ok_or_else(|| "Unable to locate bundled JRE or system Java executable".to_string())?;
        let jar_path_raw = resolve_cli_jar(app)
            .ok_or_else(|| "Unable to locate runtime/ai4j-cli.jar or AI4J_CLI_JAR".to_string())?;
        let java_path = normalize_windows_path(java_path_raw);
        let jar_path = normalize_windows_path(jar_path_raw);
        let java_major_version = detect_java_major_version(&java_path);
        let workspace_dir = resolve_default_workspace().map(normalize_windows_path);

        let mut cmd = Command::new(&java_path);
        apply_optimal_jvm_flags(&mut cmd, java_major_version, &jar_path, bundled_jre);
        // SECURITY MANDATE (T25): Never pass `--no-auth`. Always pass `--token-file` and `--lock-file`.
        let launch_args = standalone_service::build_daemon_launch_args(
            mode,
            &jar_path,
            "127.0.0.1",
            port,
            workspace_dir.as_deref(),
            &token_path,
            &lock_path,
        );
        for arg in &launch_args {
            cmd.arg(arg);
        }
        if let Some(ws) = workspace_dir.as_deref() {
            cmd.current_dir(ws);
        }
        if let Some(rg_path_raw) = resolve_ripgrep_binary(app) {
            let rg_path = normalize_windows_path(rg_path_raw);
            cmd.env("AI4J_RG_PATH", &rg_path);
        }
        cmd.env("AI4J_APP_VERSION", &app_version);
        shell_env::apply_daemon_path_env(&mut cmd);

        let (stdout_cfg, stderr_cfg) = open_sidecar_log_stdio();
        cmd.stdin(Stdio::null())
            .stdout(stdout_cfg)
            .stderr(stderr_cfg);

        if mode == standalone_service::HostLifecycleMode::StandaloneLocalService {
            standalone_service::configure_detached_command(&mut cmd);
        } else {
            #[cfg(target_os = "windows")]
            {
                cmd.creation_flags(CREATE_NO_WINDOW);
            }
        }

        let child = cmd.spawn().map_err(|err| {
            let msg = format!(
                "Failed to spawn AI4J local engine ({} -jar {}): {}",
                java_path.display(),
                jar_path.display(),
                err
            );
            if let Ok(mut guard) = self.inner.lock() {
                guard.last_error = Some(msg.clone());
            }
            msg
        })?;
        let spawned_pid = child.id();
        let is_detached = mode == standalone_service::HostLifecycleMode::StandaloneLocalService;

        let lock_record = standalone_service::DaemonLockFile {
            url: format!("http://127.0.0.1:{}", port),
            port,
            pid: spawned_pid,
            mode,
            token_path: token_path.to_string_lossy().to_string(),
            started_at: standalone_service::now_epoch_millis(),
            version: app_version,
        };
        let _ = standalone_service::write_lock_file_atomic(&lock_path, &lock_record);

        {
            let mut guard = self
                .inner
                .lock()
                .map_err(|_| "Daemon state lock poisoned".to_string())?;
            guard.child = if is_detached { None } else { Some(child) };
            guard.port = port;
            guard.ready = false;
            guard.bundled_jre = bundled_jre;
            guard.java_major_version = java_major_version;
            guard.last_error = None;
            guard.auth_token = Some(persistent_token.clone());
            guard.lifecycle_mode = mode;
            guard.detached = is_detached;
            guard.token_path = Some(token_path.to_string_lossy().to_string());
            guard.lock_path = Some(lock_path.to_string_lossy().to_string());
        }

        let healthy = if is_detached {
            wait_for_detached_health(spawned_pid, port, HEALTH_POLL_TIMEOUT)
        } else {
            self.wait_for_health(port, HEALTH_POLL_TIMEOUT)
        };
        let running = healthy
            || if is_detached {
                standalone_service::is_pid_alive(spawned_pid)
            } else {
                self.is_child_alive()
            };
        if let Ok(mut guard) = self.inner.lock() {
            guard.ready = healthy;
            if !healthy {
                guard.last_error = Some(format!(
                    "AI4J local engine on port {} did not become healthy within {}s",
                    port,
                    HEALTH_POLL_TIMEOUT.as_secs()
                ));
            }
        }

        Ok(DaemonInfo {
            url: format!("http://127.0.0.1:{}", port),
            port,
            running,
            ready: healthy,
            bundled_jre,
            java_major_version,
            last_error: if healthy {
                None
            } else {
                Some("Health check timed out".to_string())
            },
            auth_token: Some(persistent_token),
            lifecycle_mode: mode,
            detached: is_detached,
            token_path: Some(token_path.to_string_lossy().to_string()),
            lock_path: Some(lock_path.to_string_lossy().to_string()),
        })
    }

    pub fn restart(&self, app: &AppHandle) -> Result<DaemonInfo, String> {
        let (has_managed_child, old_port, old_token, old_lock_path) = {
            if let Ok(guard) = self.inner.lock() {
                let tok = guard.auth_token.clone().or_else(|| {
                    guard
                        .token_path
                        .as_deref()
                        .and_then(|p| standalone_service::read_token_file(Path::new(p)))
                });
                (
                    guard.child.is_some(),
                    guard.port,
                    tok,
                    guard.lock_path.clone(),
                )
            } else {
                (false, 0, None, None)
            }
        };

        if has_managed_child {
            // Stop the currently running managed child regardless of whether the configured
            // lifecycle mode was just switched to StandaloneLocalService.
            self.stop_managed_child();
            if old_port > 0 {
                let _ = wait_for_daemon_shutdown(None, old_port, SHUTDOWN_POLL_TIMEOUT);
            }
        } else {
            let mut target_port = old_port;
            let mut target_token = old_token;
            let mut target_pid = old_lock_path
                .as_deref()
                .and_then(|lp| standalone_service::read_lock_file(Path::new(lp)).ok().flatten())
                .filter(|lock| target_port == 0 || lock.port == target_port)
                .map(|lock| lock.pid);

            if target_port == 0
                && self.lifecycle_mode()
                    == standalone_service::HostLifecycleMode::StandaloneLocalService
            {
                if let Ok(ai4j_dir) = standalone_service::default_ai4j_dir() {
                    let lock_path = standalone_service::lock_file_path(&ai4j_dir);
                    if let Ok(Some(lock)) = standalone_service::read_lock_file(&lock_path) {
                        if standalone_service::is_pid_alive(lock.pid) {
                            target_port = lock.port;
                            target_pid = Some(lock.pid);
                            if target_token.is_none() {
                                let tok_path = if lock.token_path.trim().is_empty() {
                                    standalone_service::token_file_path(&ai4j_dir)
                                } else {
                                    PathBuf::from(lock.token_path.trim())
                                };
                                target_token = standalone_service::read_token_file(&tok_path);
                            }
                        }
                    }
                }
            }

            if target_port > 0 {
                if let Some(tok) = target_token.as_deref().filter(|t| !t.trim().is_empty()) {
                    let _ = standalone_service::request_graceful_shutdown_for_upgrade(
                        target_port,
                        tok,
                    );
                }
                let _ = wait_for_daemon_shutdown(target_pid, target_port, SHUTDOWN_POLL_TIMEOUT);
            }

            if let Ok(mut guard) = self.inner.lock() {
                guard.ready = false;
                guard.detached = false;
                guard.port = 0;
            }
        }
        self.start(app)
    }

    /// Terminate only a desktop-managed child process.
    /// Attempts a short-timeout graceful `POST /shutdown` first so SQLite, lockfiles,
    /// and MCP child processes flush cleanly before falling back to `child.kill()`.
    pub fn stop_managed_child(&self) {
        let (child_opt, port, token) = {
            let Ok(mut guard) = self.inner.lock() else {
                return;
            };
            guard.ready = false;
            let child = guard.child.take();
            let port = guard.port;
            let token = guard.auth_token.clone().or_else(|| {
                guard
                    .token_path
                    .as_deref()
                    .and_then(|p| standalone_service::read_token_file(Path::new(p)))
            });
            (child, port, token)
        };

        let Some(mut child) = child_opt else {
            return;
        };

        if matches!(child.try_wait(), Ok(Some(_))) {
            return;
        }

        if port > 0 {
            if let Some(tok) = token.as_deref().filter(|t| !t.trim().is_empty()) {
                let shutdown_sent = standalone_service::request_graceful_shutdown_with_timeout(
                    port,
                    tok,
                    Duration::from_millis(600),
                )
                .unwrap_or(false);
                if shutdown_sent {
                    let deadline = Instant::now() + GRACEFUL_SHUTDOWN_TIMEOUT;
                    while Instant::now() < deadline {
                        if matches!(child.try_wait(), Ok(Some(_))) {
                            return;
                        }
                        std::thread::sleep(CHILD_EXIT_POLL_INTERVAL);
                    }
                }
            }
        }

        if !matches!(child.try_wait(), Ok(Some(_))) {
            let _ = child.kill();
            let _ = child.wait();
        }
    }

    /// Invoked when the desktop application exits.
    /// Terminates only a currently running desktop-managed child process;
    /// NEVER kills a detached `standalone_local_service` daemon.
    pub fn stop_for_desktop_exit(&self) {
        let should_stop = self
            .inner
            .lock()
            .map(|g| !g.detached && g.child.is_some())
            .unwrap_or(false);
        if should_stop {
            self.stop_managed_child();
        }
    }

    pub fn stop(&self) {
        self.stop_for_desktop_exit();
    }

    /// Invoked right before applying an update. Stops both a desktop-managed child AND a
    /// detached `standalone_local_service` daemon so `runtime\jre\lib\modules` is released cleanly.
    pub fn stop_for_update(&self) {
        self.stop_managed_child();
        let detached_target = self
            .inner
            .lock()
            .ok()
            .and_then(|g| {
                if g.detached && g.port > 0 {
                    g.auth_token.clone().map(|tok| (g.port, tok))
                } else {
                    None
                }
            });
        if let Some((port, token)) = detached_target {
            if standalone_service::request_graceful_shutdown_for_upgrade(port, &token)
                .unwrap_or(false)
            {
                let deadline = Instant::now() + Duration::from_secs(3);
                while Instant::now() < deadline && probe_health_endpoint(port) {
                    std::thread::sleep(Duration::from_millis(80));
                }
            }
        }
    }

    pub fn info(&self) -> DaemonInfo {
        let mut guard = match self.inner.lock() {
            Ok(g) => g,
            Err(_) => {
                return DaemonInfo {
                    url: String::new(),
                    port: 0,
                    running: false,
                    ready: false,
                    bundled_jre: false,
                    java_major_version: None,
                    last_error: Some("Daemon state lock poisoned".to_string()),
                    auth_token: None,
                    lifecycle_mode: standalone_service::HostLifecycleMode::DesktopManaged,
                    detached: false,
                    token_path: None,
                    lock_path: None,
                };
            }
        };

        let running = if guard.detached {
            guard.port > 0 && probe_health_endpoint(guard.port)
        } else {
            match guard.child.as_mut() {
                Some(child) => match child.try_wait() {
                    Ok(None) => true,
                    Ok(Some(_)) => {
                        guard.child = None;
                        guard.ready = false;
                        false
                    }
                    Err(_) => {
                        guard.ready = false;
                        false
                    }
                },
                None => {
                    guard.ready = false;
                    false
                }
            }
        };

        let url = if guard.port > 0 {
            format!("http://127.0.0.1:{}", guard.port)
        } else {
            String::new()
        };

        DaemonInfo {
            url,
            port: guard.port,
            running,
            ready: running && (guard.ready || guard.detached),
            bundled_jre: guard.bundled_jre,
            java_major_version: guard.java_major_version,
            last_error: guard.last_error.clone(),
            auth_token: guard.auth_token.clone(),
            lifecycle_mode: guard.lifecycle_mode,
            detached: guard.detached,
            token_path: guard.token_path.clone(),
            lock_path: guard.lock_path.clone(),
        }
    }

    /// Return the local daemon session token directly over Tauri IPC for private in-memory
    /// storage in the frontend client (never injected into HTML, window globals, or localStorage).
    pub fn session_auth(&self) -> DaemonSessionAuth {
        let info = self.info();
        let resolved_token = info
            .auth_token
            .filter(|t| !t.trim().is_empty())
            .or_else(|| {
                info.token_path
                    .as_deref()
                    .and_then(|p| standalone_service::read_token_file(Path::new(p)))
            });
        DaemonSessionAuth {
            url: info.url,
            port: info.port,
            running: info.running,
            ready: info.ready,
            auth_token: resolved_token,
            auth_mode: "tauri".to_string(),
            lifecycle_mode: info.lifecycle_mode,
        }
    }

    fn is_child_alive(&self) -> bool {
        if let Ok(mut guard) = self.inner.lock() {
            if let Some(child) = guard.child.as_mut() {
                return matches!(child.try_wait(), Ok(None));
            }
        }
        false
    }

    fn wait_for_health(&self, port: u16, timeout: Duration) -> bool {
        let deadline = Instant::now() + timeout;
        while Instant::now() < deadline {
            if !self.is_child_alive() {
                return false;
            }
            if probe_health_endpoint(port) {
                return true;
            }
            std::thread::sleep(HEALTH_POLL_INTERVAL);
        }
        false
    }
}

fn wait_for_detached_health(pid: u32, port: u16, timeout: Duration) -> bool {
    let deadline = Instant::now() + timeout;
    while Instant::now() < deadline {
        if !standalone_service::is_pid_alive(pid) {
            return false;
        }
        if probe_health_endpoint(port) {
            return true;
        }
        std::thread::sleep(HEALTH_POLL_INTERVAL);
    }
    false
}

fn is_loopback_port_available(port: u16) -> bool {
    port == 0 || TcpListener::bind(("127.0.0.1", port)).is_ok()
}

fn wait_for_daemon_shutdown(pid: Option<u32>, port: u16, timeout: Duration) -> bool {
    let deadline = Instant::now() + timeout;
    loop {
        let pid_exited = pid
            .map(|p| !standalone_service::is_pid_alive(p))
            .unwrap_or(true);
        let port_released = is_loopback_port_available(port);
        if pid_exited && port_released {
            return true;
        }
        if Instant::now() >= deadline {
            return false;
        }
        std::thread::sleep(SHUTDOWN_POLL_INTERVAL);
    }
}

fn pick_standalone_port() -> Result<u16, String> {
    if let Ok(raw) = env::var("AI4J_DAEMON_PORT") {
        let trimmed = raw.trim();
        if !trimmed.is_empty() {
            let parsed = trimmed
                .parse::<u16>()
                .map_err(|_| format!("Invalid AI4J_DAEMON_PORT value: {}", trimmed))?;
            if parsed > 0 {
                return Ok(parsed);
            }
        }
    }
    if TcpListener::bind(("127.0.0.1", standalone_service::DEFAULT_STANDALONE_PORT)).is_ok() {
        return Ok(standalone_service::DEFAULT_STANDALONE_PORT);
    }
    pick_daemon_port()
}

impl Default for DaemonProcessState {
    fn default() -> Self {
        Self::new()
    }
}

fn pick_daemon_port() -> Result<u16, String> {
    if let Ok(raw) = env::var("AI4J_DAEMON_PORT") {
        let trimmed = raw.trim();
        if !trimmed.is_empty() {
            let parsed = trimmed
                .parse::<u16>()
                .map_err(|_| format!("Invalid AI4J_DAEMON_PORT value: {}", trimmed))?;
            if parsed > 0 {
                return Ok(parsed);
            }
        }
    }

    let listener = TcpListener::bind("127.0.0.1:0")
        .map_err(|err| format!("Failed to allocate ephemeral loopback port: {}", err))?;
    let port = listener
        .local_addr()
        .map_err(|err| format!("Failed to read allocated port: {}", err))?
        .port();
    drop(listener);
    Ok(port)
}

fn probe_health_endpoint(port: u16) -> bool {
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let mut stream = match TcpStream::connect_timeout(&addr, Duration::from_millis(300)) {
        Ok(s) => s,
        Err(_) => return false,
    };

    let _ = stream.set_read_timeout(Some(Duration::from_millis(500)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(500)));

    let request = format!(
        "GET /health HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n",
        port
    );
    if stream.write_all(request.as_bytes()).is_err() {
        return false;
    }

    let mut buf = [0u8; 256];
    match stream.read(&mut buf) {
        Ok(n) if n > 0 => {
            let head = String::from_utf8_lossy(&buf[..n]);
            head.starts_with("HTTP/1.1 200") || head.starts_with("HTTP/1.0 200")
        }
        _ => false,
    }
}

fn java_executable_name() -> &'static str {
    #[cfg(target_os = "windows")]
    {
        "java.exe"
    }
    #[cfg(not(target_os = "windows"))]
    {
        "java"
    }
}

/// Detect the JVM major version with zero subprocess overhead by inspecting `<jre>/release`,
/// falling back to `java -version` only when the release file is unavailable.
fn detect_java_major_version(java_path: &Path) -> Option<u32> {
    if let Some(jre_root) = java_path.parent().and_then(|p| p.parent()) {
        let release_file = jre_root.join("release");
        if let Ok(content) = std::fs::read_to_string(&release_file) {
            for line in content.lines() {
                if let Some(rest) = line.strip_prefix("JAVA_VERSION=") {
                    if let Some(major) = parse_java_major(rest) {
                        return Some(major);
                    }
                }
            }
        }
    }

    let mut probe = Command::new(java_path);
    probe.arg("-version");
    #[cfg(target_os = "windows")]
    {
        probe.creation_flags(CREATE_NO_WINDOW);
    }
    if let Ok(output) = probe.output() {
        let combined = format!(
            "{}\n{}",
            String::from_utf8_lossy(&output.stdout),
            String::from_utf8_lossy(&output.stderr)
        );
        for token in combined.split('"').skip(1).step_by(2) {
            if let Some(major) = parse_java_major(token) {
                return Some(major);
            }
        }
    }
    None
}

fn parse_java_major(raw: &str) -> Option<u32> {
    let cleaned = raw.trim().trim_matches('"');
    if let Some(rest) = cleaned.strip_prefix("1.") {
        return rest
            .split(|c: char| !c.is_ascii_digit())
            .next()
            .and_then(|s| s.parse::<u32>().ok());
    }
    cleaned
        .split(|c: char| !c.is_ascii_digit())
        .next()
        .and_then(|s| s.parse::<u32>().ok())
}

/// Collect JVM performance flags tuned for the detected runtime generation:
/// - JDK 25+ LTS: G1GC (default, preserving CompressedOops for lean desktop RAM) +
///   Compact Object Headers (JEP 519) + periodic idle heap uncommit (JEP 346) +
///   native access for JLine + Leyden AOT Cache (JEP 483/514/515, full AOT-linked classes)
///   strictly when `bundled_jre == true` (unless `AI4J_AOT_CACHE` is explicitly set).
/// - JDK 21-24: G1GC with periodic idle heap uncommit.
fn collect_optimal_jvm_flags_with_overrides(
    java_major: Option<u32>,
    jar_path: &Path,
    bundled_jre: bool,
    explicit_aot_cache: Option<&str>,
    extra_jvm_opts: Option<&str>,
) -> Vec<String> {
    let mut flags = vec!["-Dfile.encoding=UTF-8".to_string()];

    if let Some(major) = java_major {
        if major >= 25 {
            flags.push("-XX:+UseCompactObjectHeaders".to_string());
            flags.push("-XX:G1PeriodicGCInterval=60000".to_string());
            flags.push("--enable-native-access=ALL-UNNAMED".to_string());

            let explicit_cache = explicit_aot_cache
                .map(str::trim)
                .filter(|v| !v.is_empty())
                .map(PathBuf::from)
                .filter(|p| p.is_file());
            let bundled_cache = if bundled_jre {
                jar_path
                    .parent()
                    .map(|dir| dir.join("ai4j-cli.aot"))
                    .filter(|p| p.is_file())
            } else {
                None
            };
            if let Some(cache_path) = explicit_cache.or(bundled_cache) {
                let normalized = normalize_windows_path(cache_path);
                flags.push(format!("-XX:AOTCache={}", normalized.display()));
            }
        } else if major >= 21 {
            flags.push("-XX:G1PeriodicGCInterval=60000".to_string());
        }
    }

    if let Some(extra_opts) = extra_jvm_opts {
        for opt in extra_opts.split_whitespace() {
            flags.push(opt.to_string());
        }
    }

    flags
}

fn collect_optimal_jvm_flags(
    java_major: Option<u32>,
    jar_path: &Path,
    bundled_jre: bool,
) -> Vec<String> {
    let explicit_aot = env::var("AI4J_AOT_CACHE").ok();
    let extra_opts = env::var("AI4J_JVM_OPTS").ok();
    collect_optimal_jvm_flags_with_overrides(
        java_major,
        jar_path,
        bundled_jre,
        explicit_aot.as_deref(),
        extra_opts.as_deref(),
    )
}

fn apply_optimal_jvm_flags(
    cmd: &mut Command,
    java_major: Option<u32>,
    jar_path: &Path,
    bundled_jre: bool,
) {
    for flag in collect_optimal_jvm_flags(java_major, jar_path, bundled_jre) {
        cmd.arg(flag);
    }
}

fn normalize_windows_path(path: PathBuf) -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        let s = path.to_string_lossy();
        if let Some(stripped) = s.strip_prefix(r"\\?\UNC\") {
            return PathBuf::from(format!(r"\\{}", stripped));
        }
        if let Some(stripped) = s.strip_prefix(r"\\?\") {
            return PathBuf::from(stripped);
        }
    }
    path
}

fn open_sidecar_log_stdio() -> (Stdio, Stdio) {
    if let Some(home) = user_home_dir() {
        let log_dir = home.join(".ai4j");
        if std::fs::create_dir_all(&log_dir).is_ok() {
            let log_path = log_dir.join("desktop-sidecar.log");
            if let Ok(file) = std::fs::OpenOptions::new()
                .create(true)
                .write(true)
                .truncate(true)
                .open(&log_path)
            {
                if let Ok(err_file) = file.try_clone() {
                    return (Stdio::from(file), Stdio::from(err_file));
                }
            }
        }
    }
    (Stdio::null(), Stdio::null())
}

fn resolve_default_workspace() -> Option<PathBuf> {
    // 1. Explicit AI4J_WORKSPACE override
    if let Ok(raw) = env::var("AI4J_WORKSPACE") {
        let trimmed = raw.trim();
        if !trimmed.is_empty() {
            let p = PathBuf::from(trimmed);
            if p.is_dir() {
                return Some(p);
            }
        }
    }

    // 2. Most recently registered valid workspace in ~/.ai4j/workspaces.json
    if let Some(home) = user_home_dir() {
        let registry = home.join(".ai4j").join("workspaces.json");
        if let Ok(content) = std::fs::read_to_string(&registry) {
            if let Ok(parsed) = serde_json::from_str::<serde_json::Value>(&content) {
                if let Some(arr) = parsed.get("workspaces").and_then(|v| v.as_array()) {
                    let mut best: Option<(i64, PathBuf)> = None;
                    for item in arr {
                        if let Some(path_str) = item.get("path").and_then(|v| v.as_str()) {
                            let candidate = PathBuf::from(path_str);
                            if candidate.is_dir() {
                                let ts = item
                                    .get("lastOpenedAt")
                                    .or_else(|| item.get("updatedAt"))
                                    .or_else(|| item.get("createdAt"))
                                    .and_then(|v| v.as_i64())
                                    .unwrap_or(0);
                                if best.as_ref().map(|(b, _)| ts >= *b).unwrap_or(true) {
                                    best = Some((ts, candidate));
                                }
                            }
                        }
                    }
                    if let Some((_, best_path)) = best {
                        return Some(best_path);
                    }
                }
            }
        }
        // 3. Fallback to the built-in default workspace (~/.ai4j/workspaces/default)
        // matching Ai4jHttpDaemonServer::resolveBuiltinDefaultWorkspace() so the user's
        // entire home directory is not mounted as a workspace on first launch.
        let builtin_default = home.join(".ai4j").join("workspaces").join("default");
        if builtin_default.is_dir() || std::fs::create_dir_all(&builtin_default).is_ok() {
            return Some(builtin_default);
        }
        // 4. Last-resort fallback to user home directory (never the exe install/build folder)
        if home.is_dir() {
            return Some(home);
        }
    }
    None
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

fn resolve_java_binary(app: &AppHandle) -> Option<(PathBuf, bool)> {
    let bin_name = java_executable_name();

    // 1. Bundled jlink JRE inside Tauri app resources (zero host Java dependency)
    if let Ok(resource_dir) = app.path().resource_dir() {
        let candidate = resource_dir
            .join("runtime")
            .join("jre")
            .join("bin")
            .join(bin_name);
        if candidate.is_file() {
            return Some((candidate, true));
        }
    }

    // Dev fallback: src-tauri/runtime/jre next to executable, working directory, or cargo manifest dir
    if let Ok(exe) = env::current_exe() {
        if let Some(exe_dir) = exe.parent() {
            let candidate = exe_dir.join("runtime").join("jre").join("bin").join(bin_name);
            if candidate.is_file() {
                return Some((candidate, true));
            }
        }
    }
    if let Ok(cwd) = env::current_dir() {
        for base in [cwd.join("runtime"), cwd.join("src-tauri").join("runtime")] {
            let candidate = base.join("jre").join("bin").join(bin_name);
            if candidate.is_file() {
                return Some((candidate, true));
            }
        }
    }
    if let Some(manifest_dir) = option_env!("CARGO_MANIFEST_DIR") {
        let candidate = Path::new(manifest_dir)
            .join("runtime")
            .join("jre")
            .join("bin")
            .join(bin_name);
        if candidate.is_file() {
            return Some((candidate, true));
        }
    }

    // 2. Cached portable JRE installed by install.sh / install.ps1 (~/.ai4j/runtime/jre)
    if let Some(home) = user_home_dir() {
        let candidate = home
            .join(".ai4j")
            .join("runtime")
            .join("jre")
            .join("bin")
            .join(bin_name);
        if candidate.is_file() {
            return Some((candidate, true));
        }
    }

    // 3. JAVA_HOME
    if let Ok(java_home) = env::var("JAVA_HOME") {
        let candidate = Path::new(&java_home).join("bin").join(bin_name);
        if candidate.is_file() {
            return Some((candidate, false));
        }
    }

    // 4. PATH lookup
    Some((PathBuf::from(bin_name), false))
}

fn resolve_cli_jar(app: &AppHandle) -> Option<PathBuf> {
    // 1. Explicit override via environment variable
    if let Ok(explicit) = env::var("AI4J_CLI_JAR") {
        let candidate = PathBuf::from(explicit.trim());
        if candidate.is_file() {
            return Some(candidate);
        }
    }

    // 2. Bundled runtime/ai4j-cli.jar inside Tauri resources
    if let Ok(resource_dir) = app.path().resource_dir() {
        let candidate = resource_dir.join("runtime").join("ai4j-cli.jar");
        if candidate.is_file() {
            return Some(candidate);
        }
    }

    // 3. Dev fallback relative to executable, working directory, or cargo manifest dir
    if let Ok(exe) = env::current_exe() {
        if let Some(exe_dir) = exe.parent() {
            let candidate = exe_dir.join("runtime").join("ai4j-cli.jar");
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }
    if let Ok(cwd) = env::current_dir() {
        for candidate in [
            cwd.join("runtime").join("ai4j-cli.jar"),
            cwd.join("src-tauri").join("runtime").join("ai4j-cli.jar"),
        ] {
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }
    if let Some(manifest_dir) = option_env!("CARGO_MANIFEST_DIR") {
        let candidate = Path::new(manifest_dir)
            .join("runtime")
            .join("ai4j-cli.jar");
        if candidate.is_file() {
            return Some(candidate);
        }
    }

    // 4. User-level installation (~/.ai4j/runtime/ai4j-cli.jar)
    if let Some(home) = user_home_dir() {
        let candidate = home.join(".ai4j").join("runtime").join("ai4j-cli.jar");
        if candidate.is_file() {
            return Some(candidate);
        }
    }

    None
}

fn rg_executable_name() -> &'static str {
    #[cfg(target_os = "windows")]
    {
        "rg.exe"
    }
    #[cfg(not(target_os = "windows"))]
    {
        "rg"
    }
}

fn resolve_ripgrep_binary(app: &AppHandle) -> Option<PathBuf> {
    let bin_name = rg_executable_name();

    // 1. Explicit override via AI4J_RG_PATH
    if let Ok(explicit) = env::var("AI4J_RG_PATH") {
        let trimmed = explicit.trim();
        if !trimmed.is_empty() {
            let candidate = PathBuf::from(trimmed);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }

    // 2. Bundled runtime/bin/rg(.exe) inside Tauri resources
    if let Ok(resource_dir) = app.path().resource_dir() {
        let candidate = resource_dir.join("runtime").join("bin").join(bin_name);
        if candidate.is_file() {
            return Some(candidate);
        }
    }

    // 3. Dev fallback next to executable, working directory, or cargo manifest dir
    if let Ok(exe) = env::current_exe() {
        if let Some(exe_dir) = exe.parent() {
            let candidate = exe_dir.join("runtime").join("bin").join(bin_name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }
    if let Ok(cwd) = env::current_dir() {
        for base in [cwd.join("runtime"), cwd.join("src-tauri").join("runtime")] {
            let candidate = base.join("bin").join(bin_name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }
    if let Some(manifest_dir) = option_env!("CARGO_MANIFEST_DIR") {
        let candidate = Path::new(manifest_dir)
            .join("runtime")
            .join("bin")
            .join(bin_name);
        if candidate.is_file() {
            return Some(candidate);
        }
    }

    // 4. User-level CLI/TUI installation (~/.ai4j/bin/rg(.exe))
    if let Some(home) = user_home_dir() {
        let candidate = home.join(".ai4j").join("bin").join(bin_name);
        if candidate.is_file() {
            return Some(candidate);
        }
    }

    None
}

fn focus_main_window(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
    }
}

fn collect_monitor_rects(
    window: &tauri::WebviewWindow,
) -> Vec<(window_state::MonitorRect, f64)> {
    window
        .available_monitors()
        .unwrap_or_default()
        .into_iter()
        .map(|monitor| {
            let scale = monitor.scale_factor();
            let work = monitor.work_area();
            let rect = if work.size.width > 0 && work.size.height > 0 {
                window_state::MonitorRect {
                    x: work.position.x,
                    y: work.position.y,
                    width: work.size.width,
                    height: work.size.height,
                }
            } else {
                let pos = monitor.position();
                let size = monitor.size();
                window_state::MonitorRect {
                    x: pos.x,
                    y: pos.y,
                    width: size.width,
                    height: size.height,
                }
            };
            (rect, scale)
        })
        .collect()
}

fn apply_initial_window_state(
    window: &tauri::WebviewWindow,
    state: &window_state::WindowState,
) {
    let monitors_with_scale = collect_monitor_rects(window);
    let monitor_rects: Vec<window_state::MonitorRect> =
        monitors_with_scale.iter().map(|(r, _)| *r).collect();

    let valid_restore_bounds = state.x.zip(state.y).and_then(|(x, y)| {
        if !window_state::is_valid_unmaximized_geometry(
            x,
            y,
            state.width,
            state.height,
            &monitor_rects,
        ) {
            return None;
        }
        let matched_idx = window_state::find_matching_monitor_index(
            x,
            y,
            state.width,
            state.height,
            &monitor_rects,
        );
        let (target_monitor, scale) = matched_idx
            .and_then(|idx| monitors_with_scale.get(idx))
            .map(|(rect, scale)| (Some(rect), *scale))
            .unwrap_or_else(|| (None, window.scale_factor().unwrap_or(1.0)));
        let (w, h) = window_state::clamp_restored_physical_size(
            state.width,
            state.height,
            scale,
            target_monitor,
        );
        Some((x, y, w, h))
    });

    if state.maximized {
        if let Some((x, y, w, h)) = valid_restore_bounds {
            let _ = window.set_position(tauri::Position::Physical(
                tauri::PhysicalPosition::new(x, y),
            ));
            let _ = window.set_size(tauri::Size::Physical(tauri::PhysicalSize::new(w, h)));
        } else {
            let _ = window.center();
        }
        let _ = window.maximize();
    } else if let Some((x, y, w, h)) = valid_restore_bounds {
        let _ = window.set_position(tauri::Position::Physical(
            tauri::PhysicalPosition::new(x, y),
        ));
        let _ = window.set_size(tauri::Size::Physical(tauri::PhysicalSize::new(w, h)));
    } else {
        let _ = window.center();
    }
}

fn capture_window_state(window: &tauri::Window, flush_immediately: bool) {
    let Some(tracker) = window.app_handle().try_state::<window_state::WindowStateTracker>() else {
        return;
    };
    if matches!(window.is_visible(), Ok(false)) {
        if flush_immediately {
            tracker.flush();
        }
        return;
    }
    let minimized = window.is_minimized().unwrap_or(false);
    let maximized = window.is_maximized().unwrap_or(false);
    let outer_pos = window.outer_position().ok().map(|p| (p.x, p.y));
    let outer_size = window.outer_size().ok().map(|s| (s.width, s.height));
    tracker.record_bounds(maximized, minimized, outer_pos, outer_size);
    if flush_immediately {
        tracker.flush();
    }
}

fn capture_webview_window_state(window: &tauri::WebviewWindow, flush_immediately: bool) {
    let Some(tracker) = window.app_handle().try_state::<window_state::WindowStateTracker>() else {
        return;
    };
    if matches!(window.is_visible(), Ok(false)) {
        if flush_immediately {
            tracker.flush();
        }
        return;
    }
    let minimized = window.is_minimized().unwrap_or(false);
    let maximized = window.is_maximized().unwrap_or(false);
    let outer_pos = window.outer_position().ok().map(|p| (p.x, p.y));
    let outer_size = window.outer_size().ok().map(|s| (s.width, s.height));
    tracker.record_bounds(maximized, minimized, outer_pos, outer_size);
    if flush_immediately {
        tracker.flush();
    }
}

#[tauri::command]
fn get_daemon_info(state: State<'_, DaemonProcessState>) -> DaemonInfo {
    state.info()
}

#[tauri::command]
fn get_daemon_session_token(state: State<'_, DaemonProcessState>) -> DaemonSessionAuth {
    state.session_auth()
}

#[tauri::command]
fn restart_daemon(
    app: AppHandle,
    state: State<'_, DaemonProcessState>,
) -> Result<DaemonInfo, String> {
    state.restart(&app)
}

fn build_service_descriptor_spec(
    app: &AppHandle,
    ai4j_dir: &Path,
) -> standalone_service::ServiceDescriptorSpec {
    let (java_path_buf, bundled_jre) = resolve_java_binary(app)
        .map(|(p, bundled)| (normalize_windows_path(p), bundled))
        .unwrap_or_else(|| (PathBuf::from(java_executable_name()), false));
    let jar_path_buf = resolve_cli_jar(app)
        .map(normalize_windows_path)
        .unwrap_or_else(|| ai4j_dir.join("runtime").join("ai4j-cli.jar"));
    let java_major = detect_java_major_version(&java_path_buf);
    let jvm_args = collect_optimal_jvm_flags(java_major, &jar_path_buf, bundled_jre);
    let workspace_dir = resolve_default_workspace()
        .map(|p| normalize_windows_path(p).to_string_lossy().to_string());
    standalone_service::ServiceDescriptorSpec {
        java_path: java_path_buf.to_string_lossy().to_string(),
        jar_path: jar_path_buf.to_string_lossy().to_string(),
        jvm_args,
        workspace_dir,
        host: "127.0.0.1".to_string(),
        port: standalone_service::DEFAULT_STANDALONE_PORT,
        token_path: standalone_service::token_file_path(ai4j_dir)
            .to_string_lossy()
            .to_string(),
        lock_path: standalone_service::lock_file_path(ai4j_dir)
            .to_string_lossy()
            .to_string(),
        log_path: ai4j_dir
            .join("standalone-daemon.log")
            .to_string_lossy()
            .to_string(),
    }
}

#[tauri::command]
fn get_host_lifecycle_mode(
    app: AppHandle,
    state: State<'_, DaemonProcessState>,
) -> Result<standalone_service::HostLifecycleConfig, String> {
    let ai4j_dir = standalone_service::default_ai4j_dir()?;
    let mode = state.lifecycle_mode();
    let platform = standalone_service::current_platform_name().to_string();
    let spec = build_service_descriptor_spec(&app, &ai4j_dir);
    let preview = standalone_service::build_service_descriptor(
        &platform,
        &ai4j_dir.join("service"),
        &spec,
    )?;
    Ok(standalone_service::HostLifecycleConfig {
        mode,
        platform,
        token_path: spec.token_path,
        lock_path: spec.lock_path,
        supported_modes: vec![
            standalone_service::HostLifecycleMode::DesktopManaged
                .as_str()
                .to_string(),
            standalone_service::HostLifecycleMode::StandaloneLocalService
                .as_str()
                .to_string(),
        ],
        never_passes_no_auth: true,
        descriptor_preview: preview,
    })
}

#[tauri::command]
fn set_host_lifecycle_mode(
    app: AppHandle,
    state: State<'_, DaemonProcessState>,
    mode: String,
) -> Result<standalone_service::HostLifecycleConfig, String> {
    let parsed = standalone_service::HostLifecycleMode::parse(&mode)?;
    state.set_lifecycle_mode(parsed)?;
    get_host_lifecycle_mode(app, state)
}

fn compute_quit_impact_summary(
    state: &DaemonProcessState,
) -> standalone_service::QuitImpactSummary {
    let info = state.info();
    let (active_run_count, impacted_schedules) = if info.running && info.port > 0 {
        standalone_service::query_daemon_quit_impact(info.port, info.auth_token.as_deref())
            .unwrap_or((0, Vec::new()))
    } else {
        (0, Vec::new())
    };
    let effective_mode = if info.detached {
        standalone_service::HostLifecycleMode::StandaloneLocalService
    } else if info.running {
        standalone_service::HostLifecycleMode::DesktopManaged
    } else {
        info.lifecycle_mode
    };
    standalone_service::build_quit_impact_summary(
        effective_mode,
        info.running,
        active_run_count,
        impacted_schedules,
    )
}

fn should_prompt_quit_impact(
    summary: &standalone_service::QuitImpactSummary,
    has_main_window: bool,
) -> bool {
    has_main_window
        && summary.will_kill_daemon
        && (summary.active_run_count > 0
            || summary.enabled_schedule_count > 0
            || summary.recommended_action == "hide_to_tray")
}

#[tauri::command]
fn get_quit_impact_summary(
    state: State<'_, DaemonProcessState>,
) -> standalone_service::QuitImpactSummary {
    compute_quit_impact_summary(&state)
}

#[tauri::command]
fn hide_main_window_to_tray(window: tauri::WebviewWindow) -> Result<(), String> {
    capture_webview_window_state(&window, true);
    window.hide().map_err(|e| e.to_string())
}

#[tauri::command]
fn confirm_full_quit(app: AppHandle, state: State<'_, DaemonProcessState>) -> Result<(), String> {
    if let Some(window) = app.get_webview_window("main") {
        capture_webview_window_state(&window, true);
    } else if let Some(tracker) = app.try_state::<window_state::WindowStateTracker>() {
        tracker.flush();
    }
    mark_quitting();
    state.stop_for_desktop_exit();
    app.exit(0);
    Ok(())
}

#[tauri::command]
fn install_standalone_service_descriptor(
    app: AppHandle,
    platform: Option<String>,
    install_dir: Option<String>,
) -> Result<standalone_service::InstalledServiceDescriptor, String> {
    let ai4j_dir = standalone_service::default_ai4j_dir()?;
    let token_path = standalone_service::token_file_path(&ai4j_dir);
    let _ = standalone_service::ensure_persistent_token(&token_path)?;
    let target_platform = platform
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| standalone_service::current_platform_name().to_string());
    let target_dir = install_dir
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(|| ai4j_dir.join("service"));
    let spec = build_service_descriptor_spec(&app, &ai4j_dir);
    standalone_service::write_service_descriptor(&target_platform, &target_dir, &spec)
}

#[tauri::command]
fn discover_standalone_daemon_lock(
    app: AppHandle,
) -> Result<standalone_service::StandaloneLockDiscovery, String> {
    let ai4j_dir = standalone_service::default_ai4j_dir()?;
    let app_version = app.package_info().version.to_string();
    Ok(standalone_service::discover_lock_with_probes(
        &ai4j_dir,
        &app_version,
        standalone_service::is_pid_alive,
        probe_health_endpoint,
    ))
}

#[tauri::command]
fn window_minimize(window: tauri::WebviewWindow) -> Result<(), String> {
    window.minimize().map_err(|e| e.to_string())
}

#[tauri::command]
fn window_toggle_maximize(
    window: tauri::WebviewWindow,
    tracker: State<'_, window_state::WindowStateTracker>,
) -> Result<bool, String> {
    let currently_max = window.is_maximized().map_err(|e| e.to_string())?;
    if currently_max {
        window.unmaximize().map_err(|e| e.to_string())?;
        let minimized = window.is_minimized().unwrap_or(false);
        let still_max = window.is_maximized().unwrap_or(false);
        let (outer_pos, outer_size) = if still_max {
            (None, None)
        } else {
            (
                window.outer_position().ok().map(|p| (p.x, p.y)),
                window.outer_size().ok().map(|s| (s.width, s.height)),
            )
        };
        tracker.record_bounds(false, minimized, outer_pos, outer_size);
        Ok(false)
    } else {
        let minimized = window.is_minimized().unwrap_or(false);
        if !minimized {
            let outer_pos = window.outer_position().ok().map(|p| (p.x, p.y));
            let outer_size = window.outer_size().ok().map(|s| (s.width, s.height));
            tracker.record_bounds(false, false, outer_pos, outer_size);
        }
        window.maximize().map_err(|e| e.to_string())?;
        tracker.record_bounds(true, false, None, None);
        Ok(true)
    }
}

#[tauri::command]
fn window_is_maximized(window: tauri::WebviewWindow) -> Result<bool, String> {
    window.is_maximized().map_err(|e| e.to_string())
}

#[tauri::command]
fn window_close(window: tauri::WebviewWindow) -> Result<(), String> {
    window.close().map_err(|e| e.to_string())
}

#[tauri::command]
fn window_start_dragging(window: tauri::WebviewWindow) -> Result<(), String> {
    window.start_dragging().map_err(|e| e.to_string())
}

fn clamp_zoom_factor(factor: f64) -> f64 {
    if !factor.is_finite() {
        1.0
    } else {
        factor.clamp(0.8, 1.5)
    }
}

#[tauri::command]
fn window_set_zoom(window: tauri::WebviewWindow, factor: f64) -> Result<f64, String> {
    let clamped = clamp_zoom_factor(factor);
    window.set_zoom(clamped).map_err(|e| e.to_string())?;
    Ok(clamped)
}

fn resolve_picker_initial_dir(default_path: Option<&str>) -> Option<PathBuf> {
    let trimmed = default_path.map(str::trim).filter(|s| !s.is_empty())?;
    let candidate: PathBuf = PathBuf::from(trimmed).components().collect();
    if candidate.is_dir() {
        return Some(candidate);
    }
    candidate
        .parent()
        .filter(|p| p.is_dir())
        .map(Path::to_path_buf)
}

fn picked_file_path_to_string(picked: FilePath) -> Option<String> {
    picked
        .into_path()
        .ok()
        .map(|p| normalize_windows_path(p).to_string_lossy().to_string())
}

#[tauri::command]
async fn pick_folder(
    app: AppHandle,
    window: tauri::WebviewWindow,
    default_path: Option<String>,
    title: Option<String>,
) -> Result<Option<String>, String> {
    let mut dialog = app.dialog().file().set_can_create_directories(true);

    #[cfg(any(windows, target_os = "macos"))]
    {
        dialog = dialog.set_parent(&window);
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    {
        let _ = &window;
    }

    if let Some(t) = title.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        dialog = dialog.set_title(t);
    }
    if let Some(dir) = resolve_picker_initial_dir(default_path.as_deref()) {
        dialog = dialog.set_directory(dir);
    }

    let (tx, rx) = std::sync::mpsc::channel();
    dialog.pick_folder(move |picked| {
        let _ = tx.send(picked);
    });

    let picked = tauri::async_runtime::spawn_blocking(move || rx.recv())
        .await
        .map_err(|err| format!("Native folder picker task failed: {}", err))?
        .map_err(|_| "Native folder picker channel closed unexpectedly".to_string())?;

    Ok(picked.and_then(picked_file_path_to_string))
}

fn sanitize_download_filename(raw: Option<&str>) -> String {
    let candidate = raw
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("download");
    let base = candidate
        .rsplit(|c| c == '/' || c == '\\')
        .next()
        .unwrap_or(candidate);
    let cleaned: String = base
        .chars()
        .map(|c| match c {
            '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => '_',
            c if c.is_control() => '_',
            other => other,
        })
        .collect();
    let trimmed = cleaned.trim();
    if trimmed.is_empty() {
        "download".to_string()
    } else {
        trimmed.to_string()
    }
}

#[tauri::command]
async fn save_download_url(
    app: AppHandle,
    window: tauri::WebviewWindow,
    url: String,
    file_name: Option<String>,
) -> Result<Option<String>, String> {
    let trimmed_url = url.trim().to_string();
    if !updater::is_allowed_external_http_url(&trimmed_url) {
        return Err("Only http:// or https:// download URLs are allowed".to_string());
    }

    let suggested = sanitize_download_filename(file_name.as_deref());
    let mut dialog = app.dialog().file().set_file_name(&suggested);

    #[cfg(any(windows, target_os = "macos"))]
    {
        dialog = dialog.set_parent(&window);
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    {
        let _ = &window;
    }

    let (tx, rx) = std::sync::mpsc::channel();
    dialog.save_file(move |picked| {
        let _ = tx.send(picked);
    });

    let picked = tauri::async_runtime::spawn_blocking(move || rx.recv())
        .await
        .map_err(|err| format!("Native save dialog task failed: {}", err))?
        .map_err(|_| "Native save dialog channel closed unexpectedly".to_string())?;

    let Some(target_path) = picked.and_then(|fp| fp.into_path().ok()).map(normalize_windows_path) else {
        return Ok(None);
    };

    let proxy_policy = proxy_config::resolve_update_proxy_policy();
    let client_builder = reqwest::Client::builder().timeout(Duration::from_secs(60));
    let client = proxy_config::apply_to_reqwest_builder_for_url(
        client_builder,
        &proxy_policy,
        &trimmed_url,
    )?
    .build()
    .map_err(|err| {
        format!(
            "Failed to initialize download client: {}",
            updater::format_reqwest_error(&err)
        )
    })?;

    let response = client
        .get(&trimmed_url)
        .send()
        .await
        .map_err(|err| {
            format!(
                "Failed to fetch '{}': {}",
                trimmed_url,
                updater::format_reqwest_error(&err)
            )
        })?;

    if !response.status().is_success() {
        return Err(format!(
            "Download request failed with HTTP {}",
            response.status().as_u16()
        ));
    }

    let bytes = response.bytes().await.map_err(|err| {
        format!(
            "Failed to read download body: {}",
            updater::format_reqwest_error(&err)
        )
    })?;

    std::fs::write(&target_path, &bytes)
        .map_err(|err| format!("Failed to write '{}': {}", target_path.display(), err))?;

    Ok(Some(target_path.to_string_lossy().to_string()))
}

fn setup_tray(app: &tauri::App) -> tauri::Result<()> {
    let show_item = MenuItem::with_id(app, "show", "打开 AI4J Studio", true, None::<&str>)?;
    let check_update_item =
        MenuItem::with_id(app, "check-update", "检查更新", true, None::<&str>)?;
    let sep = PredefinedMenuItem::separator(app)?;
    let quit_item = MenuItem::with_id(app, "quit", "退出 AI4J Studio", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&show_item, &check_update_item, &sep, &quit_item])?;

    let mut tray_builder = TrayIconBuilder::with_id("ai4j-studio-tray")
        .tooltip("AI4J Studio")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id().as_ref() {
            "show" => focus_main_window(app),
            "check-update" => {
                focus_main_window(app);
                let _ = app.emit("studio://check-update", ());
            }
            "quit" => {
                if is_quitting() || QUIT_CHECK_IN_FLIGHT.swap(true, Ordering::SeqCst) {
                    return;
                }
                let app_handle = app.clone();
                std::thread::spawn(move || {
                    struct QuitCheckResetGuard;
                    impl Drop for QuitCheckResetGuard {
                        fn drop(&mut self) {
                            QUIT_CHECK_IN_FLIGHT.store(false, Ordering::SeqCst);
                        }
                    }
                    let _reset = QuitCheckResetGuard;

                    let has_main_window = app_handle.get_webview_window("main").is_some();
                    if let Some(state) = app_handle.try_state::<DaemonProcessState>() {
                        let info = state.info();
                        if has_main_window && info.running && !info.detached {
                            let summary = compute_quit_impact_summary(&state);
                            if should_prompt_quit_impact(&summary, has_main_window) {
                                focus_main_window(&app_handle);
                                let _ = app_handle.emit("studio://request-quit", &summary);
                                return;
                            }
                        }
                        mark_quitting();
                        state.stop_for_desktop_exit();
                    } else {
                        mark_quitting();
                    }
                    app_handle.exit(0);
                });
            }
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                focus_main_window(tray.app_handle());
            }
        });

    if let Some(icon) = app.default_window_icon().cloned() {
        tray_builder = tray_builder.icon(icon);
    }

    tray_builder.build(app)?;
    Ok(())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let app = tauri::Builder::default()
        .manage(DaemonProcessState::new())
        .manage(center_transport::HubStreams::default())
        .manage(window_state::WindowStateTracker::new())
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            focus_main_window(app);
        }))
        .plugin(tauri_plugin_shell::init())
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .invoke_handler(tauri::generate_handler![
            center_transport::center_set_http_trust,
            center_transport::center_request,
            center_transport::center_stream_open,
            center_transport::center_stream_close,
            get_daemon_info,
            get_daemon_session_token,
            restart_daemon,
            get_host_lifecycle_mode,
            set_host_lifecycle_mode,
            get_quit_impact_summary,
            hide_main_window_to_tray,
            confirm_full_quit,
            install_standalone_service_descriptor,
            discover_standalone_daemon_lock,
            window_minimize,
            window_toggle_maximize,
            window_is_maximized,
            window_close,
            window_start_dragging,
            window_set_zoom,
            pick_folder,
            save_download_url,
            updater::get_app_version,
            updater::check_app_update,
            updater::download_and_install_update,
            updater::cancel_update_download,
            updater::open_external_url,
            updater::open_logs_dir
        ])
        .on_page_load(|webview, payload| {
            if webview.label() == "main"
                && matches!(payload.event(), tauri::webview::PageLoadEvent::Started)
            {
                webview.state::<center_transport::HubStreams>().clear_http_trust();
            }
        })
        .on_window_event(|window, event| match event {
            WindowEvent::Resized(_) | WindowEvent::Moved(_) => {
                if window.label() == "main" {
                    capture_window_state(window, false);
                }
            }
            WindowEvent::CloseRequested { api, .. } => {
                if window.label() == "main" {
                    capture_window_state(window, true);
                }
                if !QUITTING.load(Ordering::SeqCst) {
                    api.prevent_close();
                    let _ = window.hide();
                }
            }
            _ => {}
        })
        .setup(|app| {
            if let Some(window) = app.get_webview_window("main") {
                #[cfg(not(target_os = "macos"))]
                {
                    let _ = window.set_decorations(false);
                    let _ = window.set_shadow(true);
                }

                let (restored_state, loaded_from_disk) =
                    if let Some(tracker) = app.try_state::<window_state::WindowStateTracker>() {
                        tracker.load_initial()
                    } else {
                        (window_state::WindowState::default(), false)
                    };

                apply_initial_window_state(&window, &restored_state);

                if let Some(tracker) = app.try_state::<window_state::WindowStateTracker>() {
                    tracker.mark_initialized(restored_state, loaded_from_disk);
                }

                let _ = window.show();
                let _ = window.set_focus();
            }

            setup_tray(app)?;
            windows_atomic_updater::spawn_startup_cleanup_if_needed();

            let app_handle = app.handle().clone();
            std::thread::spawn(move || {
                if let Some(state) = app_handle.try_state::<DaemonProcessState>() {
                    if let Err(err) = state.start(&app_handle) {
                        eprintln!(
                            "[ai4j-studio] Local engine auto-start skipped or failed: {}",
                            err
                        );
                    }
                }
            });

            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while building AI4J Studio Tauri application");

    app.run(|app_handle, event| match event {
        RunEvent::ExitRequested { .. } => {
            if let Some(window) = app_handle.get_webview_window("main") {
                capture_webview_window_state(&window, true);
            } else if let Some(tracker) = app_handle.try_state::<window_state::WindowStateTracker>()
            {
                tracker.flush();
            }
            if let Some(state) = app_handle.try_state::<DaemonProcessState>() {
                state.stop_for_desktop_exit();
            }
        }
        RunEvent::Exit => {
            if let Some(tracker) = app_handle.try_state::<window_state::WindowStateTracker>() {
                tracker.flush();
            }
            if let Some(state) = app_handle.try_state::<DaemonProcessState>() {
                state.stop_for_desktop_exit();
            }
        }
        _ => {}
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolve_picker_initial_dir_handles_existing_dir_parent_and_blank() {
        assert_eq!(resolve_picker_initial_dir(None), None);
        assert_eq!(resolve_picker_initial_dir(Some("   ")), None);

        let temp_dir = env::temp_dir();
        let temp_str = temp_dir.to_string_lossy().to_string();
        assert_eq!(
            resolve_picker_initial_dir(Some(&temp_str)),
            Some(temp_dir.components().collect())
        );

        let missing_child = temp_dir.join("ai4j-nonexistent-subdir-for-picker-test");
        let missing_str = missing_child.to_string_lossy().to_string();
        assert_eq!(
            resolve_picker_initial_dir(Some(&missing_str)),
            Some(temp_dir.components().collect())
        );
    }

    #[test]
    fn picked_file_path_to_string_normalizes_path() {
        let temp_dir = env::temp_dir();
        let converted = picked_file_path_to_string(FilePath::Path(temp_dir.clone()));
        assert_eq!(
            converted,
            Some(normalize_windows_path(temp_dir).to_string_lossy().to_string())
        );
    }

    #[test]
    fn sanitize_download_filename_preserves_unicode_and_strips_unsafe_chars() {
        assert_eq!(
            sanitize_download_filename(Some("nested/dir/河南天气过程总结.docx")),
            "河南天气过程总结.docx"
        );
        assert_eq!(
            sanitize_download_filename(Some("report:2026?.docx")),
            "report_2026_.docx"
        );
        assert_eq!(sanitize_download_filename(Some("   ")), "download");
        assert_eq!(sanitize_download_filename(None), "download");
    }

    #[test]
    fn allowed_external_http_url_validates_scheme() {
        assert!(updater::is_allowed_external_http_url(
            "https://mp.weixin.qq.com/s?__biz=abc&mid=123#rd"
        ));
        assert!(updater::is_allowed_external_http_url(
            "http://127.0.0.1:8080/files/raw?path=a.docx&download=1"
        ));
        assert!(!updater::is_allowed_external_http_url("javascript:alert(1)"));
        assert!(!updater::is_allowed_external_http_url("file:///etc/passwd"));
        assert!(!updater::is_allowed_external_http_url("   "));
    }

    #[test]
    fn clamp_zoom_factor_bounds_and_handles_non_finite() {
        assert!((clamp_zoom_factor(1.0) - 1.0).abs() < 1e-9);
        assert!((clamp_zoom_factor(1.2) - 1.2).abs() < 1e-9);
        assert!((clamp_zoom_factor(0.4) - 0.8).abs() < 1e-9);
        assert!((clamp_zoom_factor(2.5) - 1.5).abs() < 1e-9);
        assert!((clamp_zoom_factor(f64::NAN) - 1.0).abs() < 1e-9);
        assert!((clamp_zoom_factor(f64::INFINITY) - 1.0).abs() < 1e-9);
    }

    #[test]
    fn stop_for_desktop_exit_preserves_detached_standalone_service() {
        let state = DaemonProcessState::new();
        {
            let mut guard = state.inner.lock().expect("lock");
            guard.lifecycle_mode = standalone_service::HostLifecycleMode::StandaloneLocalService;
            guard.detached = true;
            guard.port = 18080;
            guard.ready = true;
        }
        state.stop_for_desktop_exit();
        let guard = state.inner.lock().expect("lock");
        assert!(guard.ready, "detached standalone service must not be stopped on desktop exit");
        assert!(guard.detached);
    }

    #[test]
    fn switching_mode_preference_never_orphans_running_managed_child_on_exit() {
        let state = DaemonProcessState::new();
        #[cfg(target_os = "windows")]
        let child = {
            let mut cmd = Command::new("cmd");
            cmd.args(["/C", "ping -n 30 127.0.0.1 >nul"])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .creation_flags(CREATE_NO_WINDOW);
            cmd.spawn().expect("spawn dummy managed child")
        };
        #[cfg(not(target_os = "windows"))]
        let child = Command::new("sleep")
            .arg("30")
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .expect("spawn dummy managed child");
        let child_pid = child.id();

        {
            let mut guard = state.inner.lock().expect("lock");
            guard.lifecycle_mode = standalone_service::HostLifecycleMode::DesktopManaged;
            guard.detached = false;
            guard.child = Some(child);
            guard.ready = true;
        }

        // Toggle DesktopManaged -> StandaloneLocalService -> DesktopManaged
        state.apply_lifecycle_mode_preference(
            standalone_service::HostLifecycleMode::StandaloneLocalService,
        );
        {
            let guard = state.inner.lock().expect("lock");
            assert!(
                !guard.detached,
                "toggling mode preference must NOT mark a running managed child as detached"
            );
        }
        state.apply_lifecycle_mode_preference(
            standalone_service::HostLifecycleMode::DesktopManaged,
        );
        state.stop_for_desktop_exit();

        let guard = state.inner.lock().expect("lock");
        assert!(guard.child.is_none(), "managed child handle must be reaped");
        assert!(!guard.ready);
        assert!(
            !standalone_service::is_pid_alive(child_pid),
            "managed child process must be terminated on desktop exit"
        );
    }

    #[test]
    fn session_auth_returns_in_memory_token_with_tauri_auth_mode() {
        let state = DaemonProcessState::new();
        {
            let mut guard = state.inner.lock().expect("lock");
            guard.port = 18123;
            guard.ready = true;
            guard.detached = true;
            guard.auth_token = Some("tauri-ipc-secret-token-123".to_string());
            guard.lifecycle_mode = standalone_service::HostLifecycleMode::StandaloneLocalService;
        }
        let auth = state.session_auth();
        assert_eq!(auth.url, "http://127.0.0.1:18123");
        assert_eq!(auth.port, 18123);
        assert_eq!(auth.auth_mode, "tauri");
        assert_eq!(auth.auth_token.as_deref(), Some("tauri-ipc-secret-token-123"));
    }

    #[test]
    fn apply_optimal_jvm_flags_gates_aot_cache_on_bundled_jre_unless_env_explicit() {
        let dir = env::temp_dir().join(format!("ai4j-aot-gating-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).expect("create test dir");
        let jar = dir.join("ai4j-cli.jar");
        let bundled_aot = dir.join("ai4j-cli.aot");
        let explicit_aot = dir.join("custom.aot");
        std::fs::write(&jar, b"jar").expect("write jar");
        std::fs::write(&bundled_aot, b"aot").expect("write bundled aot");
        std::fs::write(&explicit_aot, b"explicit").expect("write explicit aot");

        // 1. Bundled JDK 25 uses sibling ai4j-cli.aot via apply_optimal_jvm_flags
        let mut bundled_cmd = Command::new("java");
        apply_optimal_jvm_flags(&mut bundled_cmd, Some(25), &jar, true);
        let bundled_args: Vec<String> = bundled_cmd
            .get_args()
            .map(|a| a.to_string_lossy().to_string())
            .collect();
        assert!(bundled_args.contains(&"-XX:+UseCompactObjectHeaders".to_string()));
        assert!(bundled_args.contains(&"-XX:G1PeriodicGCInterval=60000".to_string()));
        assert!(bundled_args.contains(&"--enable-native-access=ALL-UNNAMED".to_string()));
        if env::var("AI4J_AOT_CACHE").is_err() {
            assert!(
                bundled_args
                    .iter()
                    .any(|a| a == &format!("-XX:AOTCache={}", normalize_windows_path(bundled_aot.clone()).display())),
                "bundled JDK 25 must pass sibling -XX:AOTCache: {:?}",
                bundled_args
            );
        }

        // 2. System JDK 25 (bundled_jre = false) must NOT pass sibling ai4j-cli.aot
        let mut system_cmd = Command::new("java");
        apply_optimal_jvm_flags(&mut system_cmd, Some(25), &jar, false);
        let system_args: Vec<String> = system_cmd
            .get_args()
            .map(|a| a.to_string_lossy().to_string())
            .collect();
        assert!(system_args.contains(&"-XX:+UseCompactObjectHeaders".to_string()));
        if env::var("AI4J_AOT_CACHE").is_err() {
            assert!(
                !system_args.iter().any(|a| a.starts_with("-XX:AOTCache=")),
                "system JDK 25 must NOT pass bundled -XX:AOTCache: {:?}",
                system_args
            );
        }

        // 3. Explicit AI4J_AOT_CACHE override works even when bundled_jre == false
        let explicit_str = explicit_aot.to_string_lossy().to_string();
        let override_args = collect_optimal_jvm_flags_with_overrides(
            Some(25),
            &jar,
            false,
            Some(&explicit_str),
            None,
        );
        assert!(
            override_args.iter().any(|a| {
                a == &format!(
                    "-XX:AOTCache={}",
                    normalize_windows_path(explicit_aot.clone()).display()
                )
            }),
            "explicit AI4J_AOT_CACHE must override bundled_jre gate: {:?}",
            override_args
        );

        // 4. System JDK 25 with no explicit override omits -XX:AOTCache deterministically
        let no_override_sys =
            collect_optimal_jvm_flags_with_overrides(Some(25), &jar, false, None, None);
        assert!(
            !no_override_sys.iter().any(|a| a.starts_with("-XX:AOTCache=")),
            "system JDK 25 without override must omit -XX:AOTCache: {:?}",
            no_override_sys
        );

        // 5. JDK 21 never passes JDK 25 flags or AOTCache
        let jdk21_args = collect_optimal_jvm_flags_with_overrides(Some(21), &jar, true, None, None);
        assert!(jdk21_args.contains(&"-XX:G1PeriodicGCInterval=60000".to_string()));
        assert!(!jdk21_args.contains(&"-XX:+UseCompactObjectHeaders".to_string()));
        assert!(!jdk21_args.iter().any(|a| a.starts_with("-XX:AOTCache=")));

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn stop_managed_child_sends_graceful_shutdown_before_kill() {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind mock daemon");
        let port = listener.local_addr().expect("addr").port();
        let (tx, rx) = std::sync::mpsc::channel::<String>();

        let server = std::thread::spawn(move || {
            if let Ok((mut stream, _)) = listener.accept() {
                let mut buf = [0u8; 512];
                let n = stream.read(&mut buf).unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]).to_string();
                let _ = stream.write_all(
                    b"HTTP/1.1 200 OK\r\nContent-Length: 17\r\nConnection: close\r\n\r\n{\"shutdown\":true}",
                );
                let _ = tx.send(req);
            }
        });

        #[cfg(target_os = "windows")]
        let child = {
            let mut cmd = Command::new("cmd");
            cmd.args(["/C", "ping -n 3 127.0.0.1 >nul"])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .creation_flags(CREATE_NO_WINDOW);
            cmd.spawn().expect("spawn short managed child")
        };
        #[cfg(not(target_os = "windows"))]
        let child = Command::new("sleep")
            .arg("2")
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .expect("spawn short managed child");
        let child_pid = child.id();

        let state = DaemonProcessState::new();
        {
            let mut guard = state.inner.lock().expect("lock");
            guard.child = Some(child);
            guard.port = port;
            guard.ready = true;
            guard.detached = false;
            guard.auth_token = Some("graceful-shutdown-secret".to_string());
        }

        state.stop_managed_child();
        let _ = server.join();

        let req = rx
            .recv_timeout(Duration::from_secs(2))
            .expect("expected POST /shutdown before kill");
        assert!(req.starts_with("POST /shutdown HTTP/1.1"), "unexpected request: {}", req);
        assert!(
            req.contains("Authorization: Bearer graceful-shutdown-secret"),
            "missing bearer token: {}",
            req
        );
        assert!(!standalone_service::is_pid_alive(child_pid));
    }

    #[test]
    fn wait_for_daemon_shutdown_polls_until_port_releases() {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind temp listener");
        let port = listener.local_addr().expect("addr").port();
        let releaser = std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(200));
            drop(listener);
        });

        let start = Instant::now();
        let released = wait_for_daemon_shutdown(None, port, Duration::from_secs(3));
        let elapsed = start.elapsed();
        let _ = releaser.join();

        assert!(released, "expected port release before timeout");
        assert!(
            elapsed >= Duration::from_millis(150) && elapsed < Duration::from_secs(2),
            "expected bounded poll after port release, took {:?}",
            elapsed
        );
    }

    #[test]
    fn should_prompt_quit_impact_guards_active_runs_and_schedules() {
        let sched = standalone_service::ImpactedScheduleSummary {
            id: "s-1".to_string(),
            name: "Nightly audit".to_string(),
            active_run: false,
            next_run_at: None,
            host_location: "desktop_managed".to_string(),
        };

        let with_runs = standalone_service::build_quit_impact_summary(
            standalone_service::HostLifecycleMode::DesktopManaged,
            true,
            1,
            vec![],
        );
        assert!(should_prompt_quit_impact(&with_runs, true));
        assert!(!should_prompt_quit_impact(&with_runs, false));

        let with_schedules = standalone_service::build_quit_impact_summary(
            standalone_service::HostLifecycleMode::DesktopManaged,
            true,
            0,
            vec![sched.clone()],
        );
        assert!(should_prompt_quit_impact(&with_schedules, true));

        let idle_managed = standalone_service::build_quit_impact_summary(
            standalone_service::HostLifecycleMode::DesktopManaged,
            true,
            0,
            vec![],
        );
        assert!(!should_prompt_quit_impact(&idle_managed, true));

        let standalone_active = standalone_service::build_quit_impact_summary(
            standalone_service::HostLifecycleMode::StandaloneLocalService,
            true,
            2,
            vec![sched],
        );
        assert!(!should_prompt_quit_impact(&standalone_active, true));
    }
}
