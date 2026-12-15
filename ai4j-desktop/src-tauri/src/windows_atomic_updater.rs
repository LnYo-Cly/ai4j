use std::collections::HashMap;
use std::ffi::OsString;
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering as AtomicOrdering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use base64::Engine as _;
use filetime::{set_file_mtime, FileTime};
use flate2::read::GzDecoder;
use minisign_verify::{PublicKey, Signature};
use serde::Deserialize;
use sha2::{Digest, Sha256};
use tar::{Archive, EntryType};
use tauri::{AppHandle, Manager};

use crate::proxy_config::{self, UpdateProxyPolicy};
use crate::updater::{self, InstallUpdateOutcome};

pub const INTERNAL_APPLY_UPDATE_FLAG: &str = "--internal-apply-update";
const STAGING_ROOT_NAME: &str = ".update-staging";
const BACKUP_DIR_NAME: &str = ".update-backup";
const SWAP_LOG_FILENAME: &str = "updater-swap.log";
const UPDATE_CONNECT_TIMEOUT_SECS: u64 = 15;
const UPDATE_READ_TIMEOUT_SECS: u64 = 30;
const UPDATE_TOTAL_TIMEOUT_SECS: u64 = 600;
const SWAP_RETRY_ATTEMPTS: usize = 60;
const SWAP_RETRY_DELAY: Duration = Duration::from_millis(100);

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[cfg(target_os = "windows")]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ApplyUpdateArgs {
    pub parent_pid: u32,
    pub install_dir: PathBuf,
    pub staging_dir: PathBuf,
    pub target_version: String,
    pub exe_name: String,
}

#[derive(Debug, Deserialize)]
struct LatestManifest {
    version: String,
    #[serde(default)]
    platforms: HashMap<String, LatestManifestPlatform>,
}

#[derive(Debug, Deserialize)]
struct LatestManifestPlatform {
    url: String,
    signature: String,
}

#[derive(Debug, Clone)]
struct SwappedItem {
    target_path: PathBuf,
    backup_path: Option<PathBuf>,
    created_new: bool,
}

pub fn parse_apply_update_args<I>(args: I) -> Result<Option<ApplyUpdateArgs>, String>
where
    I: IntoIterator<Item = OsString>,
{
    let raw: Vec<OsString> = args.into_iter().collect();
    if !raw.iter().any(|arg| arg == INTERNAL_APPLY_UPDATE_FLAG) {
        return Ok(None);
    }

    let mut parent_pid: Option<u32> = None;
    let mut install_dir: Option<PathBuf> = None;
    let mut staging_dir: Option<PathBuf> = None;
    let mut target_version: Option<String> = None;
    let mut exe_name: Option<String> = None;

    let mut idx = 1usize;
    while idx < raw.len() {
        let key = raw[idx].to_string_lossy();
        match key.as_ref() {
            INTERNAL_APPLY_UPDATE_FLAG => {
                idx += 1;
            }
            "--parent-pid" => {
                let val = raw
                    .get(idx + 1)
                    .ok_or_else(|| "Missing value for --parent-pid".to_string())?;
                parent_pid = Some(
                    val.to_string_lossy()
                        .parse::<u32>()
                        .map_err(|_| "Invalid --parent-pid value".to_string())?,
                );
                idx += 2;
            }
            "--install-dir" => {
                let val = raw
                    .get(idx + 1)
                    .ok_or_else(|| "Missing value for --install-dir".to_string())?;
                install_dir = Some(PathBuf::from(val));
                idx += 2;
            }
            "--staging-dir" => {
                let val = raw
                    .get(idx + 1)
                    .ok_or_else(|| "Missing value for --staging-dir".to_string())?;
                staging_dir = Some(PathBuf::from(val));
                idx += 2;
            }
            "--target-version" => {
                let val = raw
                    .get(idx + 1)
                    .ok_or_else(|| "Missing value for --target-version".to_string())?;
                target_version = Some(val.to_string_lossy().trim().to_string());
                idx += 2;
            }
            "--exe-name" => {
                let val = raw
                    .get(idx + 1)
                    .ok_or_else(|| "Missing value for --exe-name".to_string())?;
                exe_name = Some(val.to_string_lossy().trim().to_string());
                idx += 2;
            }
            _ => {
                idx += 1;
            }
        }
    }

    Ok(Some(ApplyUpdateArgs {
        parent_pid: parent_pid.ok_or_else(|| "Missing --parent-pid".to_string())?,
        install_dir: install_dir.ok_or_else(|| "Missing --install-dir".to_string())?,
        staging_dir: staging_dir.ok_or_else(|| "Missing --staging-dir".to_string())?,
        target_version: target_version
            .filter(|v| !v.is_empty())
            .ok_or_else(|| "Missing --target-version".to_string())?,
        exe_name: exe_name
            .filter(|v| !v.is_empty())
            .ok_or_else(|| "Missing --exe-name".to_string())?,
    }))
}

pub fn maybe_run_internal_apply_update() -> Option<i32> {
    let parsed = match parse_apply_update_args(std::env::args_os()) {
        Ok(Some(args)) => args,
        Ok(None) => return None,
        Err(err) => {
            append_swap_log(&format!("Failed to parse internal apply-update args: {}", err));
            return Some(2);
        }
    };

    Some(execute_internal_apply_update(&parsed))
}

fn execute_internal_apply_update(args: &ApplyUpdateArgs) -> i32 {
    append_swap_log(&format!(
        "Starting atomic swap for v{} (parent_pid={}, install_dir={}, staging_dir={})",
        args.target_version,
        args.parent_pid,
        args.install_dir.display(),
        args.staging_dir.display()
    ));

    #[cfg(target_os = "windows")]
    {
        wait_for_process_exit_windows(args.parent_pid, Duration::from_secs(15));
        terminate_bundled_runtime_processes_windows(&args.install_dir, Duration::from_secs(5));
    }

    let swap_result = perform_atomic_swap(&args.install_dir, &args.staging_dir, &args.exe_name);
    match swap_result {
        Ok(swapped_count) => {
            append_swap_log(&format!(
                "Atomic swap succeeded ({} top-level items replaced) for v{}",
                swapped_count, args.target_version
            ));
            #[cfg(target_os = "windows")]
            {
                if let Err(err) =
                    update_uninstall_registry_version(&args.install_dir, &args.target_version)
                {
                    append_swap_log(&format!(
                        "Non-fatal: failed to update Windows Uninstall DisplayVersion: {}",
                        err
                    ));
                }
            }
            let relaunch_exe = args.install_dir.join(&args.exe_name);
            if let Err(err) = spawn_relaunched_app(&relaunch_exe) {
                append_swap_log(&format!(
                    "Failed to relaunch upgraded app '{}': {}",
                    relaunch_exe.display(),
                    err
                ));
                return 1;
            }
            0
        }
        Err(err) => {
            append_swap_log(&format!(
                "Atomic swap failed for v{} (rollback attempted): {}",
                args.target_version, err
            ));
            let relaunch_exe = args.install_dir.join(&args.exe_name);
            if relaunch_exe.is_file() {
                let _ = spawn_relaunched_app(&relaunch_exe);
            }
            1
        }
    }
}

fn spawn_relaunched_app(exe_path: &Path) -> Result<(), String> {
    let mut cmd = std::process::Command::new(exe_path);
    if let Some(parent) = exe_path.parent() {
        cmd.current_dir(parent);
    }
    cmd.spawn()
        .map(|_| ())
        .map_err(|err| format!("spawn failed: {}", err))
}

/// Asynchronously cleans up `.update-staging` and `.update-backup` left behind by a completed
/// atomic update once the short-lived swap helper has exited.
pub fn spawn_startup_cleanup_if_needed() {
    std::thread::spawn(|| {
        let Ok(exe_path) = std::env::current_exe() else {
            return;
        };
        let Some(install_dir) = exe_path.parent() else {
            return;
        };
        let staging_root = install_dir.join(STAGING_ROOT_NAME);
        let backup_root = install_dir.join(BACKUP_DIR_NAME);
        if !staging_root.exists() && !backup_root.exists() {
            return;
        }

        // Wait briefly so the swap helper running out of `.update-staging` finishes exiting.
        std::thread::sleep(Duration::from_secs(2));
        for target in [backup_root, staging_root] {
            if !target.exists() {
                continue;
            }
            for attempt in 0..8 {
                if fs::remove_dir_all(&target).is_ok() || !target.exists() {
                    break;
                }
                if attempt < 7 {
                    std::thread::sleep(Duration::from_millis(500));
                }
            }
        }
    });
}

fn append_swap_log(message: &str) {
    let Some(log_dir) = resolve_swap_log_dir() else {
        return;
    };
    let _ = fs::create_dir_all(&log_dir);
    let log_path = log_dir.join(SWAP_LOG_FILENAME);
    if let Ok(mut file) = fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(&log_path)
    {
        let ts = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let _ = writeln!(file, "[{}] {}", ts, message);
    }
}

fn resolve_swap_log_dir() -> Option<PathBuf> {
    #[cfg(target_os = "windows")]
    {
        if let Some(profile) = std::env::var_os("USERPROFILE") {
            return Some(PathBuf::from(profile).join(".ai4j").join("logs"));
        }
    }
    #[cfg(not(target_os = "windows"))]
    {
        if let Some(home) = std::env::var_os("HOME") {
            return Some(PathBuf::from(home).join(".ai4j").join("logs"));
        }
    }
    Some(std::env::temp_dir().join("ai4j-studio-logs"))
}

pub fn decode_minisign_pubkey(raw_pubkey: &str) -> Result<PublicKey, String> {
    let trimmed = raw_pubkey.trim();
    if trimmed.is_empty() {
        return Err("Updater public key is empty".to_string());
    }
    if trimmed.contains("untrusted comment:") {
        return PublicKey::decode(trimmed)
            .map_err(|err| format!("Invalid minisign public key: {}", err));
    }
    let decoded_bytes = base64::engine::general_purpose::STANDARD
        .decode(trimmed)
        .map_err(|err| format!("Invalid base64 updater public key: {}", err))?;
    let decoded_str = String::from_utf8(decoded_bytes)
        .map_err(|err| format!("Updater public key is not valid UTF-8: {}", err))?;
    PublicKey::decode(&decoded_str)
        .map_err(|err| format!("Invalid decoded minisign public key: {}", err))
}

pub fn decode_minisign_signature(raw_signature: &str) -> Result<Signature, String> {
    let trimmed = raw_signature.trim();
    if trimmed.is_empty() {
        return Err("Updater signature is empty".to_string());
    }
    if trimmed.contains("untrusted comment:") {
        return Signature::decode(trimmed)
            .map_err(|err| format!("Invalid minisign signature: {}", err));
    }
    let decoded_bytes = base64::engine::general_purpose::STANDARD
        .decode(trimmed)
        .map_err(|err| format!("Invalid base64 updater signature: {}", err))?;
    let decoded_str = String::from_utf8(decoded_bytes)
        .map_err(|err| format!("Updater signature is not valid UTF-8: {}", err))?;
    Signature::decode(&decoded_str)
        .map_err(|err| format!("Invalid decoded minisign signature: {}", err))
}

pub fn verify_minisign_file(
    file_path: &Path,
    raw_pubkey: &str,
    raw_signature: &str,
) -> Result<(), String> {
    let public_key = decode_minisign_pubkey(raw_pubkey)?;
    let signature = decode_minisign_signature(raw_signature)?;
    match public_key.verify_stream(&signature) {
        Ok(mut verifier) => {
            let mut file = File::open(file_path).map_err(|err| {
                format!("Failed to open archive for signature verification: {}", err)
            })?;
            let mut buf = [0u8; 64 * 1024];
            loop {
                let n = file.read(&mut buf).map_err(|err| {
                    format!("Failed reading archive during verification: {}", err)
                })?;
                if n == 0 {
                    break;
                }
                verifier.update(&buf[..n]);
            }
            verifier
                .finalize()
                .map_err(|err| format!("Minisign signature verification failed: {}", err))
        }
        Err(_) => {
            let data = fs::read(file_path).map_err(|err| {
                format!("Failed reading archive for legacy signature verification: {}", err)
            })?;
            public_key
                .verify(&data, &signature, true)
                .map_err(|err| format!("Minisign signature verification failed: {}", err))
        }
    }
}

fn validate_relative_archive_path(raw: &Path) -> Result<PathBuf, String> {
    let mut clean = PathBuf::new();
    for comp in raw.components() {
        match comp {
            Component::Normal(part) => {
                let s = part.to_string_lossy();
                if s.is_empty() || s.contains(':') || s.contains('\0') {
                    return Err(format!("Unsafe archive entry path component: {:?}", raw));
                }
                clean.push(part);
            }
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(format!(
                    "Archive entry attempts path traversal outside staging root: {:?}",
                    raw
                ));
            }
        }
    }
    if clean.as_os_str().is_empty() {
        return Err("Empty archive entry path".to_string());
    }
    Ok(clean)
}

/// Extract a verified `.tar.gz` update archive into `staging_dir`, rejecting path traversal and
/// links while preserving exact integer UTC `mtime` (required by JDK 25 Leyden AOT Cache).
pub fn extract_verified_archive<F>(
    archive_path: &Path,
    staging_dir: &Path,
    cancel_flag: &AtomicBool,
    mut on_progress: F,
) -> Result<u64, String>
where
    F: FnMut(u64, u64, u8),
{
    if staging_dir.exists() {
        let _ = fs::remove_dir_all(staging_dir);
    }
    fs::create_dir_all(staging_dir)
        .map_err(|err| format!("Failed to create staging directory: {}", err))?;

    let compressed_total = fs::metadata(archive_path).map(|m| m.len()).unwrap_or(0);
    let file = File::open(archive_path)
        .map_err(|err| format!("Failed to open verified update archive: {}", err))?;
    let counting = CountingReader::new(file);
    let gz = GzDecoder::new(counting);
    let mut archive = Archive::new(gz);

    let mut extracted_bytes: u64 = 0;
    let mut last_emit = Instant::now();
    let mut last_pct: u8 = 0;
    let mut dir_mtimes: Vec<(PathBuf, i64)> = Vec::new();

    let entries = archive
        .entries()
        .map_err(|err| format!("Failed to read update archive entries: {}", err))?;

    for entry_res in entries {
        if cancel_flag.load(AtomicOrdering::SeqCst) {
            let _ = fs::remove_dir_all(staging_dir);
            return Err("cancelled".to_string());
        }

        let mut entry =
            entry_res.map_err(|err| format!("Corrupt update archive entry: {}", err))?;
        let entry_type = entry.header().entry_type();
        let entry_mtime = entry.header().mtime().ok().map(|m| m as i64);
        let raw_path = entry
            .path()
            .map_err(|err| format!("Invalid archive entry path: {}", err))?
            .into_owned();

        // Skip tar metadata records handled internally by `tar` crate
        if matches!(
            entry_type,
            EntryType::XGlobalHeader | EntryType::XHeader | EntryType::GNULongName
        ) {
            continue;
        }

        let rel_path = validate_relative_archive_path(&raw_path)?;
        let dest_path = staging_dir.join(&rel_path);

        match entry_type {
            EntryType::Directory => {
                fs::create_dir_all(&dest_path).map_err(|err| {
                    format!(
                        "Failed to create staged directory '{}': {}",
                        dest_path.display(),
                        err
                    )
                })?;
                if let Some(m) = entry_mtime {
                    dir_mtimes.push((dest_path, m));
                }
            }
            EntryType::Regular | EntryType::Continuous => {
                if let Some(parent) = dest_path.parent() {
                    fs::create_dir_all(parent).map_err(|err| {
                        format!(
                            "Failed to create parent directory '{}': {}",
                            parent.display(),
                            err
                        )
                    })?;
                }
                let mut out = File::create(&dest_path).map_err(|err| {
                    format!(
                        "Failed to create staged file '{}': {}",
                        dest_path.display(),
                        err
                    )
                })?;
                let mut buf = [0u8; 64 * 1024];
                loop {
                    if cancel_flag.load(AtomicOrdering::SeqCst) {
                        drop(out);
                        let _ = fs::remove_dir_all(staging_dir);
                        return Err("cancelled".to_string());
                    }
                    let n = entry.read(&mut buf).map_err(|err| {
                        format!("Failed extracting '{}': {}", rel_path.display(), err)
                    })?;
                    if n == 0 {
                        break;
                    }
                    out.write_all(&buf[..n]).map_err(|err| {
                        format!("Failed writing '{}': {}", dest_path.display(), err)
                    })?;
                    extracted_bytes = extracted_bytes.saturating_add(n as u64);
                }
                out.flush().map_err(|err| {
                    format!("Failed flushing '{}': {}", dest_path.display(), err)
                })?;
                drop(out);

                if let Some(mtime_sec) = entry_mtime {
                    let ft = FileTime::from_unix_time(mtime_sec, 0);
                    set_file_mtime(&dest_path, ft).map_err(|err| {
                        format!(
                            "Failed preserving UTC mtime for '{}': {}",
                            dest_path.display(),
                            err
                        )
                    })?;
                }
            }
            _ => {
                let _ = fs::remove_dir_all(staging_dir);
                return Err(format!(
                    "Unsupported archive entry type ({:?}) for '{}'",
                    entry_type,
                    rel_path.display()
                ));
            }
        }

        let compressed_read = entry_compressed_read_estimate(&archive_path, compressed_total);
        // Compute progress from extracted bytes relative to compressed_total * 2.5 heuristic or
        // cap smoothly at 99% until extraction completes.
        let pct = if compressed_total > 0 {
            let est_uncompressed = compressed_total.saturating_mul(25) / 10;
            extracted_bytes
                .saturating_mul(99)
                .checked_div(est_uncompressed.max(1))
                .map(|p| p.min(99) as u8)
                .unwrap_or(0)
        } else {
            let _ = compressed_read;
            0
        };
        if last_emit.elapsed() >= Duration::from_millis(80) || pct > last_pct {
            on_progress(extracted_bytes, compressed_total, pct);
            last_emit = Instant::now();
            last_pct = pct;
        }
    }

    for (dir_path, mtime_sec) in dir_mtimes.into_iter().rev() {
        let _ = set_file_mtime(&dir_path, FileTime::from_unix_time(mtime_sec, 0));
    }

    on_progress(extracted_bytes, compressed_total, 100);
    Ok(extracted_bytes)
}

fn entry_compressed_read_estimate(_path: &Path, total: u64) -> u64 {
    total
}

struct CountingReader<R> {
    inner: R,
}

impl<R> CountingReader<R> {
    fn new(inner: R) -> Self {
        Self { inner }
    }
}

impl<R: Read> Read for CountingReader<R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.inner.read(buf)
    }
}

fn rename_with_retry(from: &Path, to: &Path) -> Result<(), String> {
    let mut last_err = None;
    for attempt in 0..SWAP_RETRY_ATTEMPTS {
        match fs::rename(from, to) {
            Ok(()) => return Ok(()),
            Err(err) => {
                last_err = Some(err);
                if attempt + 1 < SWAP_RETRY_ATTEMPTS {
                    std::thread::sleep(SWAP_RETRY_DELAY);
                }
            }
        }
    }
    Err(format!(
        "Failed to move '{}' -> '{}': {}",
        from.display(),
        to.display(),
        last_err
            .map(|e| e.to_string())
            .unwrap_or_else(|| "unknown error".to_string())
    ))
}

fn copy_with_retry(from: &Path, to: &Path) -> Result<(), String> {
    let mut last_err = None;
    for attempt in 0..SWAP_RETRY_ATTEMPTS {
        match fs::copy(from, to) {
            Ok(_) => return Ok(()),
            Err(err) => {
                last_err = Some(err);
                if attempt + 1 < SWAP_RETRY_ATTEMPTS {
                    std::thread::sleep(SWAP_RETRY_DELAY);
                }
            }
        }
    }
    Err(format!(
        "Failed to copy '{}' -> '{}': {}",
        from.display(),
        to.display(),
        last_err
            .map(|e| e.to_string())
            .unwrap_or_else(|| "unknown error".to_string())
    ))
}

fn rollback_swapped_items(swapped: &[SwappedItem]) {
    for item in swapped.iter().rev() {
        if item.target_path.exists() {
            if item.target_path.is_dir() {
                let _ = fs::remove_dir_all(&item.target_path);
            } else {
                let _ = fs::remove_file(&item.target_path);
            }
        }
        if let Some(backup) = item.backup_path.as_ref() {
            if backup.exists() {
                let _ = rename_with_retry(backup, &item.target_path);
            }
        } else if item.created_new && item.target_path.exists() {
            if item.target_path.is_dir() {
                let _ = fs::remove_dir_all(&item.target_path);
            } else {
                let _ = fs::remove_file(&item.target_path);
            }
        }
    }
}

/// Atomically swap staged application files into `install_dir`, backing up prior files to
/// `<install_dir>/.update-backup` and rolling back completely if any step fails.
///
/// The staged executable (`<staging_dir>/<exe_name>`) is COPIED into `<install_dir>/<exe_name>`
/// (rather than moved) because on Windows the swap helper itself is running from that staged
/// executable. All other top-level entries (including `runtime/`) are moved via O(1) rename.
pub fn perform_atomic_swap(
    install_dir: &Path,
    staging_dir: &Path,
    exe_name: &str,
) -> Result<usize, String> {
    let staged_exe = staging_dir.join(exe_name);
    if !staged_exe.is_file() {
        return Err(format!(
            "Staged executable missing: {}",
            staged_exe.display()
        ));
    }
    let staged_runtime = staging_dir.join("runtime");
    if !staged_runtime.is_dir() || !staged_runtime.join("ai4j-cli.jar").is_file() {
        return Err(format!(
            "Staged runtime/ai4j-cli.jar missing under {}",
            staging_dir.display()
        ));
    }

    let backup_dir = install_dir.join(BACKUP_DIR_NAME);
    if backup_dir.exists() {
        fs::remove_dir_all(&backup_dir).map_err(|err| {
            format!(
                "Failed to clear stale backup directory '{}': {}",
                backup_dir.display(),
                err
            )
        })?;
    }
    fs::create_dir_all(&backup_dir).map_err(|err| {
        format!(
            "Failed to create backup directory '{}': {}",
            backup_dir.display(),
            err
        )
    })?;

    let mut swapped: Vec<SwappedItem> = Vec::new();
    let result: Result<usize, String> = (|| {
        // 1. Replace primary executable (backup old via rename, place new via copy)
        let target_exe = install_dir.join(exe_name);
        let backup_exe = backup_dir.join(exe_name);
        let had_old_exe = target_exe.exists();
        if had_old_exe {
            rename_with_retry(&target_exe, &backup_exe)?;
        }
        swapped.push(SwappedItem {
            target_path: target_exe.clone(),
            backup_path: if had_old_exe { Some(backup_exe) } else { None },
            created_new: !had_old_exe,
        });
        copy_with_retry(&staged_exe, &target_exe)?;

        // 2. Replace `runtime/` directory via instant same-volume rename
        let target_runtime = install_dir.join("runtime");
        let backup_runtime = backup_dir.join("runtime");
        let had_old_runtime = target_runtime.exists();
        if had_old_runtime {
            rename_with_retry(&target_runtime, &backup_runtime)?;
        }
        swapped.push(SwappedItem {
            target_path: target_runtime.clone(),
            backup_path: if had_old_runtime {
                Some(backup_runtime)
            } else {
                None
            },
            created_new: !had_old_runtime,
        });
        rename_with_retry(&staged_runtime, &target_runtime)?;

        // 3. Replace any companion top-level files (e.g. DLLs), preserving uninstall.exe
        let entries = fs::read_dir(staging_dir).map_err(|err| {
            format!(
                "Failed to enumerate staging directory '{}': {}",
                staging_dir.display(),
                err
            )
        })?;
        for entry_res in entries {
            let entry = entry_res.map_err(|err| format!("Failed reading staging entry: {}", err))?;
            let name = entry.file_name();
            let name_lower = name.to_string_lossy().to_ascii_lowercase();
            if name_lower == exe_name.to_ascii_lowercase()
                || name_lower == "runtime"
                || name_lower == "uninstall.exe"
                || name_lower == STAGING_ROOT_NAME
                || name_lower == BACKUP_DIR_NAME
            {
                continue;
            }
            let src = entry.path();
            let dst = install_dir.join(&name);
            let bkp = backup_dir.join(&name);
            let had_old = dst.exists();
            if had_old {
                rename_with_retry(&dst, &bkp)?;
            }
            swapped.push(SwappedItem {
                target_path: dst.clone(),
                backup_path: if had_old { Some(bkp) } else { None },
                created_new: !had_old,
            });
            if src.is_file() {
                copy_with_retry(&src, &dst)?;
            } else {
                rename_with_retry(&src, &dst)?;
            }
        }

        Ok(swapped.len())
    })();

    if result.is_err() {
        rollback_swapped_items(&swapped);
    }
    result
}

#[cfg(target_os = "windows")]
fn wait_for_process_exit_windows(pid: u32, timeout: Duration) {
    use windows_sys::Win32::Foundation::{CloseHandle, WAIT_OBJECT_0};
    use windows_sys::Win32::System::Threading::{
        OpenProcess, WaitForSingleObject, PROCESS_SYNCHRONIZE,
    };

    if pid == 0 {
        return;
    }
    unsafe {
        let handle = OpenProcess(PROCESS_SYNCHRONIZE, 0, pid);
        if handle.is_null() {
            return;
        }
        let ms = timeout.as_millis().min(u32::MAX as u128) as u32;
        let _ = WaitForSingleObject(handle, ms) == WAIT_OBJECT_0;
        CloseHandle(handle);
    }
}

#[cfg(target_os = "windows")]
fn terminate_bundled_runtime_processes_windows(install_dir: &Path, timeout: Duration) {
    use windows_sys::Win32::Foundation::{CloseHandle, INVALID_HANDLE_VALUE};
    use windows_sys::Win32::System::Diagnostics::ToolHelp::{
        CreateToolhelp32Snapshot, Process32FirstW, Process32NextW, PROCESSENTRY32W,
        TH32CS_SNAPPROCESS,
    };
    use windows_sys::Win32::System::Threading::{
        OpenProcess, QueryFullProcessImageNameW, TerminateProcess, WaitForSingleObject,
        PROCESS_QUERY_LIMITED_INFORMATION, PROCESS_SYNCHRONIZE, PROCESS_TERMINATE,
    };

    let runtime_root = install_dir.join("runtime");
    let canonical_prefix = fs::canonicalize(&runtime_root)
        .unwrap_or(runtime_root)
        .to_string_lossy()
        .trim_start_matches(r"\\?\")
        .trim_end_matches('\\')
        .to_ascii_lowercase()
        + "\\";

    let mut terminated_handles = Vec::new();
    unsafe {
        let snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
        if snapshot == INVALID_HANDLE_VALUE || snapshot.is_null() {
            return;
        }

        let mut entry: PROCESSENTRY32W = std::mem::zeroed();
        entry.dwSize = std::mem::size_of::<PROCESSENTRY32W>() as u32;

        if Process32FirstW(snapshot, &mut entry) != 0 {
            loop {
                let exe_len = entry
                    .szExeFile
                    .iter()
                    .position(|&c| c == 0)
                    .unwrap_or(entry.szExeFile.len());
                let exe_name = String::from_utf16_lossy(&entry.szExeFile[..exe_len])
                    .to_ascii_lowercase();

                if exe_name == "java.exe" || exe_name == "rg.exe" {
                    let handle = OpenProcess(
                        PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_TERMINATE | PROCESS_SYNCHRONIZE,
                        0,
                        entry.th32ProcessID,
                    );
                    if !handle.is_null() {
                        let mut buf = [0u16; 1024];
                        let mut len = buf.len() as u32;
                        let matched =
                            if QueryFullProcessImageNameW(handle, 0, buf.as_mut_ptr(), &mut len)
                                != 0
                            {
                                let full_path = String::from_utf16_lossy(&buf[..len as usize])
                                    .trim_start_matches(r"\\?\")
                                    .to_ascii_lowercase();
                                full_path.starts_with(&canonical_prefix)
                            } else {
                                false
                            };
                        if matched {
                            let _ = TerminateProcess(handle, 0);
                            terminated_handles.push(handle);
                        } else {
                            CloseHandle(handle);
                        }
                    }
                }

                if Process32NextW(snapshot, &mut entry) == 0 {
                    break;
                }
            }
        }
        CloseHandle(snapshot);

        let deadline = Instant::now() + timeout;
        for handle in terminated_handles {
            let remaining = deadline.saturating_duration_since(Instant::now());
            let ms = remaining.as_millis().min(u32::MAX as u128) as u32;
            let _ = WaitForSingleObject(handle, ms);
            CloseHandle(handle);
        }
    }
}

#[cfg(target_os = "windows")]
fn update_uninstall_registry_version(install_dir: &Path, new_version: &str) -> Result<(), String> {
    use windows_registry::CURRENT_USER;

    let uninstall_root = r"Software\Microsoft\Windows\CurrentVersion\Uninstall";
    let parent = CURRENT_USER
        .open(uninstall_root)
        .map_err(|err| format!("Unable to open HKCU Uninstall root: {}", err))?;

    let target_norm = install_dir
        .to_string_lossy()
        .trim_start_matches(r"\\?\")
        .trim_end_matches('\\')
        .to_ascii_lowercase();

    let mut matched_subkey: Option<String> = None;
    if let Ok(keys) = parent.keys() {
        for subkey_name in keys {
            if let Ok(subkey) = parent.open(&subkey_name) {
                let loc_matches = subkey
                    .get_string("InstallLocation")
                    .ok()
                    .map(|loc| {
                        loc.trim()
                            .trim_matches('"')
                            .trim_end_matches('\\')
                            .to_ascii_lowercase()
                            == target_norm
                    })
                    .unwrap_or(false);
                let name_matches = subkey_name.eq_ignore_ascii_case("AI4J Studio")
                    || subkey_name.eq_ignore_ascii_case("io.github.lnyocly.ai4j.desktop");
                if loc_matches || name_matches {
                    matched_subkey = Some(subkey_name);
                    if loc_matches {
                        break;
                    }
                }
            }
        }
    }

    if let Some(subkey_name) = matched_subkey {
        let full_path = format!(r"{}\{}", uninstall_root, subkey_name);
        let key = CURRENT_USER
            .create(&full_path)
            .map_err(|err| format!("Failed opening '{}' for write: {}", full_path, err))?;
        key.set_string("DisplayVersion", new_version)
            .map_err(|err| format!("Failed writing DisplayVersion: {}", err))?;
    }
    Ok(())
}

#[cfg(target_os = "windows")]
fn resolve_writable_install_dir() -> Option<(PathBuf, String)> {
    let exe_path = std::env::current_exe().ok()?;
    let install_dir = exe_path.parent()?.to_path_buf();
    let exe_name = exe_path.file_name()?.to_string_lossy().to_string();

    // Require bundled `runtime/ai4j-cli.jar` beside the executable so dev builds under
    // `target/debug` or `target/release` never attempt self-replacement.
    if !install_dir.join("runtime").join("ai4j-cli.jar").is_file() {
        return None;
    }

    // Verify the current user can write to `install_dir` without UAC elevation.
    let probe = install_dir.join(format!(".ai4j-write-probe-{}", std::process::id()));
    match File::create(&probe) {
        Ok(_) => {
            let _ = fs::remove_file(&probe);
            Some((install_dir, exe_name))
        }
        Err(_) => None,
    }
}

#[cfg(target_os = "windows")]
fn seamless_platform_key() -> &'static str {
    if cfg!(target_arch = "aarch64") {
        "windows-aarch64-seamless"
    } else {
        "windows-x86_64-seamless"
    }
}

#[cfg(target_os = "windows")]
fn read_updater_config(app: &AppHandle) -> Option<(String, Vec<String>)> {
    let cfg = app.config().plugins.0.get("updater")?;
    let pubkey = cfg
        .get("pubkey")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())?
        .to_string();
    let endpoints: Vec<String> = cfg
        .get("endpoints")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|item| item.as_str().map(|s| s.trim().to_string()))
                .filter(|s| !s.is_empty())
                .collect()
        })
        .unwrap_or_default();
    if endpoints.is_empty() {
        return None;
    }
    Some((pubkey, endpoints))
}

#[cfg(target_os = "windows")]
pub async fn try_windows_atomic_update(
    app: &AppHandle,
    proxy_policy: &UpdateProxyPolicy,
    cancel_flag: &Arc<AtomicBool>,
    in_installing_stage: &Arc<AtomicBool>,
) -> Option<Result<InstallUpdateOutcome, String>> {
    if cancel_flag.load(AtomicOrdering::SeqCst) {
        return None;
    }

    let (pubkey, endpoints) = read_updater_config(app)?;
    let (install_dir, exe_name) = resolve_writable_install_dir()?;
    let current_version = app.package_info().version.to_string();
    let user_agent = format!("AI4J-Studio/{}", current_version);

    let client_builder = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(UPDATE_CONNECT_TIMEOUT_SECS))
        .read_timeout(Duration::from_secs(UPDATE_READ_TIMEOUT_SECS))
        .timeout(Duration::from_secs(UPDATE_TOTAL_TIMEOUT_SECS))
        .user_agent(&user_agent);
    let client = match proxy_config::apply_to_reqwest_builder(client_builder, proxy_policy)
        .and_then(|b| b.build().map_err(|e| updater::format_reqwest_error(&e)))
    {
        Ok(c) => c,
        Err(_) => return None,
    };

    let platform_key = seamless_platform_key();
    let mut picked: Option<(String, LatestManifestPlatform)> = None;
    for endpoint in &endpoints {
        if cancel_flag.load(AtomicOrdering::SeqCst) {
            return Some(Ok(updater::cancelled_outcome()));
        }
        let Ok(resp) = client.get(endpoint).send().await else {
            continue;
        };
        if !resp.status().is_success() {
            continue;
        }
        let Ok(manifest) = resp.json::<LatestManifest>().await else {
            continue;
        };
        if !updater::is_newer_version_pub(&manifest.version, &current_version) {
            continue;
        }
        if let Some(platform) = manifest.platforms.get(platform_key) {
            if updater::is_allowed_release_download_url(&platform.url)
                && !platform.signature.trim().is_empty()
            {
                picked = Some((
                    manifest.version.clone(),
                    LatestManifestPlatform {
                        url: platform.url.clone(),
                        signature: platform.signature.clone(),
                    },
                ));
                break;
            }
        }
    }

    let (target_version, platform) = picked?;
    let safe_version = updater::sanitize_path_token_pub(&target_version, "latest");
    let staging_root = install_dir.join(STAGING_ROOT_NAME);
    if let Err(err) = fs::create_dir_all(&staging_root) {
        return Some(Err(format!(
            "Failed to prepare update staging directory: {}",
            err
        )));
    }

    let archive_part_path = staging_root.join(format!("{}.tar.gz.part", safe_version));
    let archive_path = staging_root.join(format!("{}.tar.gz", safe_version));
    let staging_dir = staging_root.join(&safe_version);
    let _ = fs::remove_file(&archive_part_path);
    let _ = fs::remove_file(&archive_path);

    updater::emit_progress_pub(app, "downloading", 0, None, Some(0), None);
    let mut response = match client.get(&platform.url).send().await {
        Ok(r) => r,
        Err(err) => {
            return Some(Err(format!(
                "Failed to download seamless update package: {}",
                updater::format_reqwest_error(&err)
            )));
        }
    };

    if cancel_flag.load(AtomicOrdering::SeqCst) {
        return Some(Ok(updater::cancelled_outcome()));
    }
    if !response.status().is_success() {
        return Some(Err(format!(
            "Seamless update download failed with HTTP {}",
            response.status().as_u16()
        )));
    }

    let total_bytes = response.content_length();
    let mut file = match File::create(&archive_part_path) {
        Ok(f) => f,
        Err(err) => {
            return Some(Err(format!(
                "Failed to create staging archive file: {}",
                err
            )));
        }
    };

    let mut hasher = Sha256::new();
    let mut downloaded_bytes: u64 = 0;
    let mut last_emit = Instant::now();
    let mut last_percent: Option<u8> = Some(0);

    loop {
        if cancel_flag.load(AtomicOrdering::SeqCst) {
            drop(file);
            let _ = fs::remove_file(&archive_part_path);
            return Some(Ok(updater::cancelled_outcome()));
        }
        match response.chunk().await {
            Ok(Some(chunk)) => {
                if let Err(err) = file.write_all(&chunk) {
                    drop(file);
                    let _ = fs::remove_file(&archive_part_path);
                    return Some(Err(format!(
                        "Failed writing seamless update archive: {}",
                        err
                    )));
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
                    updater::emit_progress_pub(
                        app,
                        "downloading",
                        downloaded_bytes,
                        total_bytes,
                        percent,
                        None,
                    );
                    last_emit = Instant::now();
                    last_percent = percent;
                }
            }
            Ok(None) => break,
            Err(err) => {
                drop(file);
                let _ = fs::remove_file(&archive_part_path);
                return Some(Err(format!(
                    "Seamless update download interrupted: {}",
                    updater::format_reqwest_error(&err)
                )));
            }
        }
    }

    if let Err(err) = file.flush() {
        drop(file);
        let _ = fs::remove_file(&archive_part_path);
        return Some(Err(format!("Failed flushing update archive: {}", err)));
    }
    drop(file);

    if cancel_flag.load(AtomicOrdering::SeqCst) {
        let _ = fs::remove_file(&archive_part_path);
        return Some(Ok(updater::cancelled_outcome()));
    }

    if let Err(err) = fs::rename(&archive_part_path, &archive_path) {
        let _ = fs::remove_file(&archive_part_path);
        return Some(Err(format!(
            "Failed finalizing downloaded archive: {}",
            err
        )));
    }

    let actual_sha256 = hex::encode(hasher.finalize());
    updater::emit_progress_pub(
        app,
        "verifying",
        downloaded_bytes,
        total_bytes,
        Some(100),
        None,
    );

    let verify_path = archive_path.clone();
    let verify_pubkey = pubkey.clone();
    let verify_sig = platform.signature.clone();
    let verify_res = tauri::async_runtime::spawn_blocking(move || {
        verify_minisign_file(&verify_path, &verify_pubkey, &verify_sig)
    })
    .await
    .map_err(|err| format!("Signature verification task failed: {}", err))
    .and_then(|res| res);

    if let Err(err) = verify_res {
        let _ = fs::remove_file(&archive_path);
        return Some(Err(err));
    }

    if cancel_flag.load(AtomicOrdering::SeqCst) {
        let _ = fs::remove_file(&archive_path);
        return Some(Ok(updater::cancelled_outcome()));
    }

    updater::emit_progress_pub(app, "extracting", 0, None, Some(0), None);
    let extract_archive = archive_path.clone();
    let extract_staging = staging_dir.clone();
    let extract_cancel = Arc::clone(cancel_flag);
    let extract_app = app.clone();
    let extract_res = tauri::async_runtime::spawn_blocking(move || {
        extract_verified_archive(
            &extract_archive,
            &extract_staging,
            &extract_cancel,
            |bytes, _total, pct| {
                updater::emit_progress_pub(&extract_app, "extracting", bytes, None, Some(pct), None);
            },
        )
    })
    .await
    .map_err(|err| format!("Extraction task failed: {}", err))
    .and_then(|res| res);

    let _ = fs::remove_file(&archive_path);

    if let Err(err) = extract_res {
        let _ = fs::remove_dir_all(&staging_dir);
        if err == "cancelled" || cancel_flag.load(AtomicOrdering::SeqCst) {
            return Some(Ok(updater::cancelled_outcome()));
        }
        return Some(Err(err));
    }

    // Ensure the staged executable matches `exe_name` (standard is `ai4j-studio.exe`).
    let mut staged_exe = staging_dir.join(&exe_name);
    if !staged_exe.is_file() {
        let fallback_exe = staging_dir.join("ai4j-studio.exe");
        if fallback_exe.is_file() {
            if fs::rename(&fallback_exe, &staged_exe).is_err() {
                staged_exe = fallback_exe;
            }
        }
    }
    if !staged_exe.is_file() || !staging_dir.join("runtime").join("ai4j-cli.jar").is_file() {
        let _ = fs::remove_dir_all(&staging_dir);
        return Some(Err(
            "Extracted update archive is missing ai4j-studio.exe or runtime/ai4j-cli.jar"
                .to_string(),
        ));
    }

    if !updater::enter_installing_stage_pub(cancel_flag, in_installing_stage) {
        let _ = fs::remove_dir_all(&staging_dir);
        return Some(Ok(updater::cancelled_outcome()));
    }

    updater::emit_progress_pub(app, "installing", 0, None, Some(100), None);
    crate::mark_quitting();
    if let Some(state) = app.try_state::<crate::DaemonProcessState>() {
        state.stop_for_update();
    }

    let current_pid = std::process::id();
    let mut swap_cmd = std::process::Command::new(&staged_exe);
    swap_cmd
        .arg(INTERNAL_APPLY_UPDATE_FLAG)
        .arg("--parent-pid")
        .arg(current_pid.to_string())
        .arg("--install-dir")
        .arg(&install_dir)
        .arg("--staging-dir")
        .arg(&staging_dir)
        .arg("--target-version")
        .arg(&target_version)
        .arg("--exe-name")
        .arg(&exe_name)
        .creation_flags(CREATE_NO_WINDOW);

    if let Err(err) = swap_cmd.spawn() {
        in_installing_stage.store(false, AtomicOrdering::SeqCst);
        crate::clear_quitting();
        let _ = fs::remove_dir_all(&staging_dir);
        let app_recover = app.clone();
        let _ = tauri::async_runtime::spawn_blocking(move || {
            if !crate::is_quitting() {
                if let Some(state) = app_recover.try_state::<crate::DaemonProcessState>() {
                    let _ = state.start(&app_recover);
                }
            }
        })
        .await;
        return Some(Err(format!(
            "Failed to launch atomic update swap helper: {}",
            err
        )));
    }

    let app_exit = app.clone();
    std::thread::spawn(move || {
        std::thread::sleep(Duration::from_millis(180));
        app_exit.exit(0);
    });

    Some(Ok(InstallUpdateOutcome {
        action: "restarting".to_string(),
        file_path: "windows-atomic-updater".to_string(),
        sha256: actual_sha256,
        verified: true,
    }))
}

#[cfg(not(target_os = "windows"))]
pub async fn try_windows_atomic_update(
    _app: &AppHandle,
    _proxy_policy: &UpdateProxyPolicy,
    _cancel_flag: &Arc<AtomicBool>,
    _in_installing_stage: &Arc<AtomicBool>,
) -> Option<Result<InstallUpdateOutcome, String>> {
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::write::GzEncoder;
    use flate2::Compression;
    use tar::Builder;

    fn make_temp_dir(prefix: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "{}-{}-{}",
            prefix,
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn build_tar_gz(dest: &Path, entries: &[(&str, &[u8], u64)]) {
        let file = File::create(dest).unwrap();
        let enc = GzEncoder::new(file, Compression::default());
        let mut tar = Builder::new(enc);
        for (path, data, mtime) in entries {
            let mut header = tar::Header::new_gnu();
            header.set_size(data.len() as u64);
            header.set_mode(0o644);
            header.set_mtime(*mtime);
            header.set_entry_type(EntryType::Regular);
            header.set_cksum();
            tar.append_data(&mut header, path, *data).unwrap();
        }
        let enc = tar.into_inner().unwrap();
        enc.finish().unwrap();
    }

    #[test]
    fn parse_apply_update_args_handles_normal_and_internal_modes() {
        let normal = parse_apply_update_args(vec![OsString::from("ai4j-studio.exe")]).unwrap();
        assert!(normal.is_none());

        let parsed = parse_apply_update_args(vec![
            OsString::from("ai4j-studio.exe"),
            OsString::from(INTERNAL_APPLY_UPDATE_FLAG),
            OsString::from("--parent-pid"),
            OsString::from("4242"),
            OsString::from("--install-dir"),
            OsString::from(r"C:\Users\Test\AppData\Local\AI4J Studio"),
            OsString::from("--staging-dir"),
            OsString::from(r"C:\Users\Test\AppData\Local\AI4J Studio\.update-staging\0.9.0"),
            OsString::from("--target-version"),
            OsString::from("0.9.0"),
            OsString::from("--exe-name"),
            OsString::from("ai4j-studio.exe"),
        ])
        .unwrap()
        .expect("should parse apply-update args");

        assert_eq!(parsed.parent_pid, 4242);
        assert_eq!(parsed.target_version, "0.9.0");
        assert_eq!(parsed.exe_name, "ai4j-studio.exe");
    }

    #[test]
    fn extract_verified_archive_preserves_exact_even_utc_mtimes() {
        let root = make_temp_dir("ai4j-atomic-extract");
        let archive = root.join("update.tar.gz");
        let staging = root.join("staging");
        let even_mtime = 1_765_764_000u64;

        build_tar_gz(
            &archive,
            &[
                ("ai4j-studio.exe", b"MZ-new-exe", even_mtime),
                ("runtime/ai4j-cli.jar", b"PK-new-jar", even_mtime),
                ("runtime/ai4j-cli.aot", b"AOT-new-cache", even_mtime),
                ("runtime/jre/lib/modules", b"JIMAGE-modules", even_mtime),
            ],
        );

        let cancel = AtomicBool::new(false);
        let mut saw_100 = false;
        let bytes = extract_verified_archive(&archive, &staging, &cancel, |_, _, pct| {
            if pct == 100 {
                saw_100 = true;
            }
        })
        .expect("extract should succeed");

        assert!(saw_100);
        assert!(bytes > 0);
        assert_eq!(
            fs::read(staging.join("ai4j-studio.exe")).unwrap(),
            b"MZ-new-exe"
        );
        let jar_meta = fs::metadata(staging.join("runtime/ai4j-cli.jar")).unwrap();
        let jar_ft = FileTime::from_last_modification_time(&jar_meta);
        assert_eq!(jar_ft.unix_seconds(), even_mtime as i64);

        let modules_meta = fs::metadata(staging.join("runtime/jre/lib/modules")).unwrap();
        let modules_ft = FileTime::from_last_modification_time(&modules_meta);
        assert_eq!(modules_ft.unix_seconds(), even_mtime as i64);

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn extract_verified_archive_rejects_path_traversal() {
        let root = make_temp_dir("ai4j-atomic-traversal");
        let archive = root.join("evil.tar.gz");
        let staging = root.join("staging");

        // Construct a tar containing an explicit `../escape.txt` path bypassing Builder's guard
        let file = File::create(&archive).unwrap();
        let enc = GzEncoder::new(file, Compression::default());
        let mut tar = Builder::new(enc);
        let mut header = tar::Header::new_gnu();
        let payload = b"evil";
        header.set_size(payload.len() as u64);
        header.set_mode(0o644);
        header.set_entry_type(EntryType::Regular);
        let name_bytes = b"../escape.txt";
        header.as_gnu_mut().unwrap().name[..name_bytes.len()].copy_from_slice(name_bytes);
        header.set_cksum();
        tar.append(&header, &payload[..]).unwrap();
        tar.into_inner().unwrap().finish().unwrap();

        let cancel = AtomicBool::new(false);
        let err = extract_verified_archive(&archive, &staging, &cancel, |_, _, _| {})
            .expect_err("path traversal must be rejected");
        assert!(err.contains("traversal") || err.contains("Unsafe"));
        assert!(!root.join("escape.txt").exists());

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn perform_atomic_swap_replaces_exe_and_runtime_while_preserving_uninstaller() {
        let root = make_temp_dir("ai4j-atomic-swap");
        let install = root.join("install");
        let staging = install.join(".update-staging").join("0.9.0");
        fs::create_dir_all(install.join("runtime").join("jre")).unwrap();
        fs::create_dir_all(staging.join("runtime").join("jre")).unwrap();

        fs::write(install.join("ai4j-studio.exe"), b"old-exe").unwrap();
        fs::write(install.join("uninstall.exe"), b"keep-uninstaller").unwrap();
        fs::write(install.join("runtime").join("ai4j-cli.jar"), b"old-jar").unwrap();
        fs::write(
            install.join("runtime").join("jre").join("modules"),
            b"old-jre",
        )
        .unwrap();

        fs::write(staging.join("ai4j-studio.exe"), b"new-exe").unwrap();
        fs::write(staging.join("runtime").join("ai4j-cli.jar"), b"new-jar").unwrap();
        fs::write(
            staging.join("runtime").join("jre").join("modules"),
            b"new-jre",
        )
        .unwrap();

        let swapped = perform_atomic_swap(&install, &staging, "ai4j-studio.exe")
            .expect("atomic swap should succeed");
        assert_eq!(swapped, 2);

        assert_eq!(fs::read(install.join("ai4j-studio.exe")).unwrap(), b"new-exe");
        assert_eq!(
            fs::read(install.join("uninstall.exe")).unwrap(),
            b"keep-uninstaller"
        );
        assert_eq!(
            fs::read(install.join("runtime").join("ai4j-cli.jar")).unwrap(),
            b"new-jar"
        );
        assert_eq!(
            fs::read(install.join("runtime").join("jre").join("modules")).unwrap(),
            b"new-jre"
        );
        // Staged exe remains readable so a running swap helper isn't disrupted before exit
        assert!(staging.join("ai4j-studio.exe").is_file());

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn verify_minisign_file_accepts_real_tauri_signature_and_rejects_tampered_payload() {
        let root = make_temp_dir("ai4j-atomic-minisign");
        let file = root.join("payload.tar.gz");
        fs::write(&file, [1u8, 2, 3, 4]).unwrap();

        // Ephemeral throwaway keypair + signature generated by `@tauri-apps/cli signer sign --app-version 0.9.0`
        let test_pubkey_b64 = "dW50cnVzdGVkIGNvbW1lbnQ6IG1pbmlzaWduIHB1YmxpYyBrZXk6IDlCQjUxODM0OEFGOTZGMzUKUldRMWIvbUtOQmkxbS84RlJjcld6QUk5TFV6alBGSFdsZnhqMU1QL0M1bVMxTnJjN1kzT0xNNzYK";
        let valid_sig_b64 = "dW50cnVzdGVkIGNvbW1lbnQ6IHNpZ25hdHVyZSBmcm9tIHRhdXJpIHNlY3JldCBrZXkKUlVRMWIvbUtOQmkxbXplZng3TmJ4dlB3NHNodi9QV1ptUTg1dFMxR3RWTm9PaXYyaEhqbHNVemlJelVxNFpxRng1NmIxOENiZ3ZIKzB5WnZOWkRVMHVueXZPekZPd25yZEFjPQp0cnVzdGVkIGNvbW1lbnQ6IHRpbWVzdGFtcDoxNzk3MzAzNDY5CWZpbGU6cGF5bG9hZC50YXIuZ3oJdmVyc2lvbjowLjkuMAp3WFlwRythQmJMK1E0Q3RhZnFZcnEwQjcvVnNDNDNwZkdlNUFOaW5CVDlHR2wzQUhndkY1bmsydW9tZ2YrV01mUldBQ0o3c1gzSkdwTVdLQmJnYjRBZz09Cg==";
        verify_minisign_file(&file, test_pubkey_b64, valid_sig_b64)
            .expect("valid @tauri-apps/cli signature must pass");

        // Flip 1 byte -> must fail
        fs::write(&file, [1u8, 2, 3, 5]).unwrap();
        let err = verify_minisign_file(&file, test_pubkey_b64, valid_sig_b64)
            .expect_err("tampered payload must fail minisign verification");
        assert!(
            err.to_ascii_lowercase().contains("signature")
                || err.to_ascii_lowercase().contains("minisign")
        );

        // Also ensure embedded project pubkey decodes cleanly
        let project_pubkey_b64 = "dW50cnVzdGVkIGNvbW1lbnQ6IG1pbmlzaWduIHB1YmxpYyBrZXk6IDE3ODE1NzFEQzgzQUZBNDIKUldSQytqcklIVmVCRnlETGI3UHJaNlhvRXFDU05OVjFqWFY4NnNQc3NBUXh4Y3pzWnI3NjR6OGkK";
        assert!(decode_minisign_pubkey(project_pubkey_b64).is_ok());

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn perform_atomic_swap_rolls_back_when_staging_is_missing_runtime() {
        let root = make_temp_dir("ai4j-atomic-rollback");
        let install = root.join("install");
        let staging = install.join(".update-staging").join("0.9.0");
        fs::create_dir_all(install.join("runtime")).unwrap();
        fs::create_dir_all(&staging).unwrap();

        fs::write(install.join("ai4j-studio.exe"), b"old-exe").unwrap();
        fs::write(install.join("runtime").join("ai4j-cli.jar"), b"old-jar").unwrap();
        fs::write(staging.join("ai4j-studio.exe"), b"new-exe").unwrap();
        // Deliberately omit staging/runtime/ai4j-cli.jar

        let err = perform_atomic_swap(&install, &staging, "ai4j-studio.exe")
            .expect_err("incomplete staging must fail");
        assert!(err.contains("runtime/ai4j-cli.jar"));
        assert_eq!(fs::read(install.join("ai4j-studio.exe")).unwrap(), b"old-exe");
        assert_eq!(
            fs::read(install.join("runtime").join("ai4j-cli.jar")).unwrap(),
            b"old-jar"
        );

        let _ = fs::remove_dir_all(&root);
    }
}
