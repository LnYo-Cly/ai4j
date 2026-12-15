use std::collections::HashSet;
use std::path::{Path, PathBuf};

#[cfg(unix)]
use std::env;
#[cfg(unix)]
use std::io::Read;
#[cfg(unix)]
use std::process::{Command, Stdio};
#[cfg(unix)]
use std::sync::OnceLock;
#[cfg(unix)]
use std::thread;
#[cfg(unix)]
use std::time::{Duration, Instant};

pub const PATH_MARKER_START: &str = "__AI4J_PATH_BEGIN__";
pub const PATH_MARKER_END: &str = "__AI4J_PATH_END__";

#[cfg(unix)]
static ENRICHED_UNIX_PATH: OnceLock<Option<String>> = OnceLock::new();

/// Extracts the shell `PATH` wrapped inside sentinel markers so noisy shell
/// startup banners (oh-my-zsh, conda, MOTD, etc.) do not corrupt the result.
pub fn extract_marked_path(stdout: &str) -> Option<String> {
    let start = stdout.find(PATH_MARKER_START)? + PATH_MARKER_START.len();
    let rest = &stdout[start..];
    let end = rest.find(PATH_MARKER_END)?;
    let raw = rest[..end].trim();
    if raw.is_empty() {
        None
    } else {
        Some(raw.to_string())
    }
}

/// Parses a leading semver-like version tuple (e.g. `v22.14.0` -> `(22, 14, 0)`)
/// for deterministic descending sorting of nvm/fnm Node directories.
fn parse_semver_key(name: &str) -> (u64, u64, u64, String) {
    let trimmed = name.trim().trim_start_matches(['v', 'V']);
    let core = trimmed.split(['-', '+']).next().unwrap_or(trimmed);
    let mut parts = core.split('.');
    let major = parts.next().and_then(|s| s.parse::<u64>().ok()).unwrap_or(0);
    let minor = parts.next().and_then(|s| s.parse::<u64>().ok()).unwrap_or(0);
    let patch = parts.next().and_then(|s| s.parse::<u64>().ok()).unwrap_or(0);
    (major, minor, patch, name.to_string())
}

fn collect_nvm_bin_dirs(home: &Path, existing_only: bool) -> Vec<PathBuf> {
    let mut out = Vec::new();
    let nvm_root = home.join(".nvm");
    let versions_dir = nvm_root.join("versions").join("node");

    let mut version_entries: Vec<(String, PathBuf)> = Vec::new();
    if let Ok(entries) = std::fs::read_dir(&versions_dir) {
        for entry in entries.flatten() {
            let bin = entry.path().join("bin");
            if !existing_only || bin.is_dir() {
                if let Some(name) = entry.file_name().to_str() {
                    version_entries.push((name.to_string(), bin));
                }
            }
        }
    }

    // Prefer ~/.nvm/alias/default if it resolves to an installed version prefix.
    if let Ok(alias_raw) = std::fs::read_to_string(nvm_root.join("alias").join("default")) {
        let alias = alias_raw.trim();
        if !alias.is_empty() {
            let normalized = if alias.starts_with('v') {
                alias.to_string()
            } else {
                format!("v{}", alias)
            };
            let mut matched: Vec<&(String, PathBuf)> = version_entries
                .iter()
                .filter(|(name, _)| name == alias || name == &normalized || name.starts_with(&normalized))
                .collect();
            matched.sort_by(|a, b| parse_semver_key(&b.0).cmp(&parse_semver_key(&a.0)));
            if let Some((_, bin)) = matched.first() {
                out.push(bin.clone());
            }
        }
    }

    version_entries.sort_by(|a, b| parse_semver_key(&b.0).cmp(&parse_semver_key(&a.0)));
    for (_, bin) in version_entries {
        if !out.contains(&bin) {
            out.push(bin);
        }
    }
    out
}

fn collect_fnm_bin_dirs(base: &Path, existing_only: bool) -> Vec<PathBuf> {
    let mut entries_with_ver: Vec<(String, PathBuf)> = Vec::new();
    let versions_dir = base.join("node-versions");
    if let Ok(entries) = std::fs::read_dir(&versions_dir) {
        for entry in entries.flatten() {
            let bin = entry.path().join("installation").join("bin");
            if !existing_only || bin.is_dir() {
                if let Some(name) = entry.file_name().to_str() {
                    entries_with_ver.push((name.to_string(), bin));
                }
            }
        }
    }
    entries_with_ver.sort_by(|a, b| parse_semver_key(&b.0).cmp(&parse_semver_key(&a.0)));
    entries_with_ver.into_iter().map(|(_, p)| p).collect()
}

/// Discovers common macOS / Unix CLI installation directories (Homebrew, Claude
/// native installer, nvm, fnm, volta, bun, pnpm, cargo, mise, asdf, etc.).
pub fn discover_common_unix_bin_dirs(home: Option<&Path>, existing_only: bool) -> Vec<PathBuf> {
    let mut candidates: Vec<PathBuf> = vec![
        PathBuf::from("/opt/homebrew/bin"),
        PathBuf::from("/opt/homebrew/sbin"),
        PathBuf::from("/usr/local/bin"),
        PathBuf::from("/usr/local/sbin"),
    ];

    if let Some(h) = home {
        let rel_dirs = [
            ".local/bin",
            ".claude/local",
            ".claude/local/node_modules/.bin",
            ".opencode/bin",
            ".bun/bin",
            ".volta/bin",
            ".cargo/bin",
            ".npm-global/bin",
            ".pnpm-global/bin",
            "Library/pnpm",
            ".local/share/pnpm",
            ".local/share/mise/shims",
            ".asdf/shims",
            ".nodenv/shims",
            ".fnm/current/bin",
            "Library/Application Support/fnm/aliases/default/bin",
            ".nvm/current/bin",
        ];
        for rel in rel_dirs {
            candidates.push(h.join(rel));
        }
        candidates.extend(collect_nvm_bin_dirs(h, existing_only));
        candidates.extend(collect_fnm_bin_dirs(
            &h.join("Library").join("Application Support").join("fnm"),
            existing_only,
        ));
        candidates.extend(collect_fnm_bin_dirs(&h.join(".fnm"), existing_only));
    }

    candidates.push(PathBuf::from("/usr/bin"));
    candidates.push(PathBuf::from("/bin"));
    candidates.push(PathBuf::from("/usr/sbin"));
    candidates.push(PathBuf::from("/sbin"));

    if existing_only {
        candidates.into_iter().filter(|p| p.is_dir()).collect()
    } else {
        candidates
    }
}

/// Merges multiple PATH strings and extra directory paths, preserving priority
/// order and deduplicating entries.
pub fn merge_path_entries(sources: &[&str], extra_dirs: &[PathBuf], sep: &str) -> String {
    let mut seen: HashSet<String> = HashSet::new();
    let mut ordered: Vec<String> = Vec::new();

    for source in sources {
        for raw in source.split(sep) {
            let trimmed = raw.trim();
            if trimmed.is_empty() {
                continue;
            }
            if seen.insert(trimmed.to_string()) {
                ordered.push(trimmed.to_string());
            }
        }
    }

    for dir in extra_dirs {
        let s = dir.to_string_lossy();
        let trimmed = s.trim();
        if trimmed.is_empty() {
            continue;
        }
        if seen.insert(trimmed.to_string()) {
            ordered.push(trimmed.to_string());
        }
    }

    ordered.join(sep)
}

#[cfg(unix)]
fn run_shell_path_probe(shell: &str, args: &[&str], timeout: Duration) -> Option<String> {
    let mut cmd = Command::new(shell);
    cmd.args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    let mut child = cmd.spawn().ok()?;
    let mut stdout_pipe = child.stdout.take()?;

    let reader = thread::spawn(move || {
        let mut buf = Vec::with_capacity(1024);
        let _ = stdout_pipe.read_to_end(&mut buf);
        String::from_utf8_lossy(&buf).to_string()
    });

    let deadline = Instant::now() + timeout;
    loop {
        match child.try_wait() {
            Ok(Some(_)) => break,
            Ok(None) => {
                if Instant::now() >= deadline {
                    let _ = child.kill();
                    let _ = child.wait();
                    return None;
                }
                thread::sleep(Duration::from_millis(25));
            }
            Err(_) => {
                let _ = child.kill();
                let _ = child.wait();
                return None;
            }
        }
    }

    let output = reader.join().ok()?;
    extract_marked_path(&output)
}

#[cfg(unix)]
fn probe_login_shell_path() -> Option<String> {
    let default_shell = if cfg!(target_os = "macos") {
        "/bin/zsh"
    } else {
        "/bin/sh"
    };
    let shell = env::var("SHELL")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty() && Path::new(s).is_file())
        .unwrap_or_else(|| default_shell.to_string());

    let is_fish = shell.ends_with("/fish") || shell == "fish";
    if is_fish {
        let script = format!(
            "printf '{0}%s{1}' (string join ':' $PATH)",
            PATH_MARKER_START, PATH_MARKER_END
        );
        return run_shell_path_probe(&shell, &["-l", "-c", &script], Duration::from_millis(1800));
    }

    let script = format!(
        "printf '{0}%s{1}' \"$PATH\"",
        PATH_MARKER_START, PATH_MARKER_END
    );
    // Try interactive login shell first (loads both .zprofile and .zshrc on macOS),
    // then fall back to non-interactive login shell if interactive startup is slow.
    run_shell_path_probe(
        &shell,
        &["-l", "-i", "-c", &script],
        Duration::from_millis(1800),
    )
    .or_else(|| {
        run_shell_path_probe(&shell, &["-l", "-c", &script], Duration::from_millis(1200))
    })
}

/// Resolves the enriched Unix PATH (login shell + process PATH + well-known CLI
/// directories) once per process and caches it.
#[cfg(unix)]
pub fn resolve_enriched_unix_path() -> Option<String> {
    ENRICHED_UNIX_PATH
        .get_or_init(|| {
            let shell_path = probe_login_shell_path();
            let current_path = env::var("PATH").unwrap_or_default();
            let home = env::var_os("HOME").map(PathBuf::from);
            let extras = discover_common_unix_bin_dirs(home.as_deref(), true);

            let mut sources: Vec<&str> = Vec::new();
            if let Some(ref sp) = shell_path {
                sources.push(sp.as_str());
            }
            if !current_path.trim().is_empty() {
                sources.push(current_path.as_str());
            }
            let merged = merge_path_entries(&sources, &extras, ":");
            if merged.is_empty() {
                None
            } else {
                Some(merged)
            }
        })
        .clone()
}

/// Injects the enriched login-shell PATH into the spawned daemon command on
/// macOS/Linux so GUI-launched `.app` bundles can detect & execute Homebrew,
/// nvm, volta, Claude, Codex, and other user-installed CLIs.
pub fn apply_daemon_path_env(cmd: &mut std::process::Command) {
    #[cfg(unix)]
    {
        if let Some(path) = resolve_enriched_unix_path() {
            cmd.env("PATH", path);
        }
    }
    #[cfg(not(unix))]
    {
        let _ = cmd;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    #[test]
    fn extracts_path_from_noisy_shell_output() {
        let noisy = "Welcome to zsh!\nconda init\n__AI4J_PATH_BEGIN__/opt/homebrew/bin:/Users/dev/.nvm/versions/node/v22.14.0/bin:/usr/bin__AI4J_PATH_END__\nbye\n";
        assert_eq!(
            extract_marked_path(noisy).as_deref(),
            Some("/opt/homebrew/bin:/Users/dev/.nvm/versions/node/v22.14.0/bin:/usr/bin")
        );
        assert_eq!(extract_marked_path("no markers here"), None);
    }

    #[test]
    fn merges_and_deduplicates_paths_in_priority_order() {
        let extras = vec![
            PathBuf::from("/opt/homebrew/bin"),
            PathBuf::from("/Users/dev/.local/bin"),
            PathBuf::from("/usr/bin"),
        ];
        let merged = merge_path_entries(
            &[
                "/Users/dev/.volta/bin:/opt/homebrew/bin",
                "/usr/bin:/bin",
            ],
            &extras,
            ":",
        );
        assert_eq!(
            merged,
            "/Users/dev/.volta/bin:/opt/homebrew/bin:/usr/bin:/bin:/Users/dev/.local/bin"
        );
    }

    #[test]
    fn discovers_nvm_default_alias_and_sorts_node_versions_descending() {
        let tmp = std::env::temp_dir().join(format!(
            "ai4j-shell-env-test-{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&tmp);
        fs::create_dir_all(tmp.join(".local/bin")).unwrap();
        fs::create_dir_all(tmp.join(".claude/local")).unwrap();
        fs::create_dir_all(tmp.join(".nvm/alias")).unwrap();
        fs::create_dir_all(tmp.join(".nvm/versions/node/v9.9.9/bin")).unwrap();
        fs::create_dir_all(tmp.join(".nvm/versions/node/v18.20.0/bin")).unwrap();
        fs::create_dir_all(tmp.join(".nvm/versions/node/v22.14.0/bin")).unwrap();
        fs::write(tmp.join(".nvm/alias/default"), "18\n").unwrap();

        let dirs = discover_common_unix_bin_dirs(Some(&tmp), true);
        let strs: Vec<String> = dirs.iter().map(|p| p.to_string_lossy().to_string()).collect();

        let idx_v18 = strs.iter().position(|s| s.contains("v18.20.0")).expect("v18 present");
        let idx_v22 = strs.iter().position(|s| s.contains("v22.14.0")).expect("v22 present");
        let idx_v9 = strs.iter().position(|s| s.contains("v9.9.9")).expect("v9 present");
        assert!(strs.iter().any(|s| s.ends_with(".local\\bin") || s.ends_with(".local/bin")));
        assert!(strs.iter().any(|s| s.ends_with(".claude\\local") || s.ends_with(".claude/local")));
        // Alias default (18) comes first, then descending semver (v22 > v9)
        assert!(idx_v18 < idx_v22);
        assert!(idx_v22 < idx_v9);

        let _ = fs::remove_dir_all(&tmp);
    }
}
