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

mod proxy_config;
mod updater;

static QUITTING: AtomicBool = AtomicBool::new(false);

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
}

struct DaemonInner {
    child: Option<Child>,
    port: u16,
    ready: bool,
    bundled_jre: bool,
    java_major_version: Option<u32>,
    last_error: Option<String>,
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
        }
    }
}

pub struct DaemonProcessState {
    inner: Mutex<DaemonInner>,
}

impl DaemonProcessState {
    pub fn new() -> Self {
        Self {
            inner: Mutex::new(DaemonInner::default()),
        }
    }

    pub fn start(&self, app: &AppHandle) -> Result<DaemonInfo, String> {
        self.stop();

        let port = pick_daemon_port()?;
        let (java_path_raw, bundled_jre) = resolve_java_binary(app)
            .ok_or_else(|| "Unable to locate bundled JRE or system Java executable".to_string())?;
        let jar_path_raw = resolve_cli_jar(app)
            .ok_or_else(|| "Unable to locate runtime/ai4j-cli.jar or AI4J_CLI_JAR".to_string())?;
        let java_path = normalize_windows_path(java_path_raw);
        let jar_path = normalize_windows_path(jar_path_raw);
        let java_major_version = detect_java_major_version(&java_path);

        let mut cmd = Command::new(&java_path);
        apply_optimal_jvm_flags(&mut cmd, java_major_version, &jar_path);
        cmd.arg("-jar")
            .arg(&jar_path)
            .arg("serve")
            .arg("--host")
            .arg("127.0.0.1")
            .arg("--port")
            .arg(port.to_string());

        if let Some(workspace_dir) = resolve_default_workspace() {
            let normalized_ws = normalize_windows_path(workspace_dir);
            cmd.arg("--workspace").arg(&normalized_ws);
            cmd.current_dir(&normalized_ws);
        }

        if let Some(rg_path_raw) = resolve_ripgrep_binary(app) {
            let rg_path = normalize_windows_path(rg_path_raw);
            cmd.env("AI4J_RG_PATH", &rg_path);
        }

        // Bind strictly to 127.0.0.1; allow passwordless local desktop access unless a token is explicitly configured.
        if env::var("AI4J_SERVE_TOKEN")
            .map(|v| v.trim().is_empty())
            .unwrap_or(true)
        {
            cmd.arg("--no-auth");
        }

        let (stdout_cfg, stderr_cfg) = open_sidecar_log_stdio();
        cmd.stdin(Stdio::null())
            .stdout(stdout_cfg)
            .stderr(stderr_cfg);

        #[cfg(target_os = "windows")]
        {
            cmd.creation_flags(CREATE_NO_WINDOW);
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

        {
            let mut guard = self
                .inner
                .lock()
                .map_err(|_| "Daemon state lock poisoned".to_string())?;
            guard.child = Some(child);
            guard.port = port;
            guard.ready = false;
            guard.bundled_jre = bundled_jre;
            guard.java_major_version = java_major_version;
            guard.last_error = None;
        }

        let healthy = self.wait_for_health(port, HEALTH_POLL_TIMEOUT);
        let running = healthy || self.is_child_alive();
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
        })
    }

    pub fn restart(&self, app: &AppHandle) -> Result<DaemonInfo, String> {
        self.stop();
        self.start(app)
    }

    pub fn stop(&self) {
        if let Ok(mut guard) = self.inner.lock() {
            guard.ready = false;
            if let Some(mut child) = guard.child.take() {
                let _ = child.kill();
                let _ = child.wait();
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
                };
            }
        };

        let running = match guard.child.as_mut() {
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
            ready: running && guard.ready,
            bundled_jre: guard.bundled_jre,
            java_major_version: guard.java_major_version,
            last_error: guard.last_error.clone(),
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

/// Configure JVM performance flags tuned for the detected runtime generation:
/// - JDK 25+ LTS: G1GC (default, preserving CompressedOops for lean desktop RAM) +
///   Compact Object Headers (JEP 519) + periodic idle heap uncommit (JEP 346) +
///   native access for JLine + Leyden AOT Cache (JEP 483/514/515, full AOT-linked classes)
///   when `ai4j-cli.aot` exists.
/// - JDK 21-24: G1GC with periodic idle heap uncommit.
fn apply_optimal_jvm_flags(cmd: &mut Command, java_major: Option<u32>, jar_path: &Path) {
    cmd.arg("-Dfile.encoding=UTF-8");

    if let Some(major) = java_major {
        if major >= 25 {
            cmd.arg("-XX:+UseCompactObjectHeaders")
                .arg("-XX:G1PeriodicGCInterval=60000")
                .arg("--enable-native-access=ALL-UNNAMED");

            let aot_cache = env::var("AI4J_AOT_CACHE")
                .ok()
                .map(|v| PathBuf::from(v.trim()))
                .filter(|p| p.is_file())
                .or_else(|| {
                    jar_path
                        .parent()
                        .map(|dir| dir.join("ai4j-cli.aot"))
                        .filter(|p| p.is_file())
                });
            if let Some(cache_path) = aot_cache {
                let normalized = normalize_windows_path(cache_path);
                cmd.arg(format!("-XX:AOTCache={}", normalized.display()));
            }
        } else if major >= 21 {
            cmd.arg("-XX:G1PeriodicGCInterval=60000");
        }
    }

    if let Ok(extra_opts) = env::var("AI4J_JVM_OPTS") {
        for opt in extra_opts.split_whitespace() {
            cmd.arg(opt);
        }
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

#[tauri::command]
fn get_daemon_info(state: State<'_, DaemonProcessState>) -> DaemonInfo {
    state.info()
}

#[tauri::command]
fn restart_daemon(
    app: AppHandle,
    state: State<'_, DaemonProcessState>,
) -> Result<DaemonInfo, String> {
    state.restart(&app)
}

#[tauri::command]
fn window_minimize(window: tauri::WebviewWindow) -> Result<(), String> {
    window.minimize().map_err(|e| e.to_string())
}

#[tauri::command]
fn window_toggle_maximize(window: tauri::WebviewWindow) -> Result<bool, String> {
    let currently_max = window.is_maximized().map_err(|e| e.to_string())?;
    if currently_max {
        window.unmaximize().map_err(|e| e.to_string())?;
        Ok(false)
    } else {
        window.maximize().map_err(|e| e.to_string())?;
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

    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(60))
        .build()
        .map_err(|err| format!("Failed to initialize download client: {}", err))?;

    let response = client
        .get(&trimmed_url)
        .send()
        .await
        .map_err(|err| format!("Failed to fetch '{}': {}", trimmed_url, err))?;

    if !response.status().is_success() {
        return Err(format!(
            "Download request failed with HTTP {}",
            response.status().as_u16()
        ));
    }

    let bytes = response
        .bytes()
        .await
        .map_err(|err| format!("Failed to read download body: {}", err))?;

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
                mark_quitting();
                if let Some(state) = app.try_state::<DaemonProcessState>() {
                    state.stop();
                }
                app.exit(0);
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
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            focus_main_window(app);
        }))
        .plugin(tauri_plugin_shell::init())
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .invoke_handler(tauri::generate_handler![
            get_daemon_info,
            restart_daemon,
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
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                if !QUITTING.load(Ordering::SeqCst) {
                    api.prevent_close();
                    let _ = window.hide();
                }
            }
        })
        .setup(|app| {
            #[cfg(not(target_os = "macos"))]
            if let Some(window) = app.get_webview_window("main") {
                let _ = window.set_decorations(false);
                let _ = window.set_shadow(true);
            }

            setup_tray(app)?;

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
        RunEvent::ExitRequested { .. } | RunEvent::Exit => {
            if let Some(state) = app_handle.try_state::<DaemonProcessState>() {
                state.stop();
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
}
