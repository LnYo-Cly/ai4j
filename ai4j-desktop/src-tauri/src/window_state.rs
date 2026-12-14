use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};

pub const WINDOW_STATE_FILE_NAME: &str = "window-state.json";
pub const DEFAULT_WINDOW_WIDTH: u32 = 1380;
pub const DEFAULT_WINDOW_HEIGHT: u32 = 880;
pub const MIN_WINDOW_WIDTH: u32 = 1024;
pub const MIN_WINDOW_HEIGHT: u32 = 660;
pub const MINIMIZED_COORD_SENTINEL: i32 = -10_000;

const TITLEBAR_BAND_HEIGHT: i64 = 60;
const MIN_VISIBLE_TITLEBAR_WIDTH: i64 = 120;
const MIN_VISIBLE_TITLEBAR_HEIGHT: i64 = 40;
const DEFAULT_PERSIST_DEBOUNCE: Duration = Duration::from_millis(500);

static TMP_WRITE_SEQ: AtomicU64 = AtomicU64::new(0);

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WindowState {
    pub maximized: bool,
    pub width: u32,
    pub height: u32,
    pub x: Option<i32>,
    pub y: Option<i32>,
}

impl Default for WindowState {
    fn default() -> Self {
        Self {
            maximized: true,
            width: DEFAULT_WINDOW_WIDTH,
            height: DEFAULT_WINDOW_HEIGHT,
            x: None,
            y: None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MonitorRect {
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawWindowState {
    maximized: Option<bool>,
    width: Option<u32>,
    height: Option<u32>,
    x: Option<i32>,
    y: Option<i32>,
}

fn ai4j_home_dir() -> Option<PathBuf> {
    #[cfg(target_os = "windows")]
    let home = env::var_os("USERPROFILE")
        .map(PathBuf::from)
        .or_else(|| env::var_os("HOME").map(PathBuf::from));
    #[cfg(not(target_os = "windows"))]
    let home = env::var_os("HOME").map(PathBuf::from);
    home.map(|h| h.join(".ai4j"))
}

pub fn window_state_file_path(ai4j_dir: &Path) -> PathBuf {
    ai4j_dir.join(WINDOW_STATE_FILE_NAME)
}

pub fn default_window_state_path() -> Option<PathBuf> {
    ai4j_home_dir().map(|dir| window_state_file_path(&dir))
}

pub fn is_minimized_coord(x: i32, y: i32) -> bool {
    x <= MINIMIZED_COORD_SENTINEL || y <= MINIMIZED_COORD_SENTINEL
}

pub fn parse_window_state(raw: &str) -> WindowState {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return WindowState::default();
    }
    let Ok(parsed) = serde_json::from_str::<RawWindowState>(trimmed) else {
        return WindowState::default();
    };

    let Some(maximized) = parsed.maximized else {
        return WindowState::default();
    };

    let (width, height) = match (parsed.width, parsed.height) {
        (Some(w), Some(h)) if w >= MIN_WINDOW_WIDTH && h >= MIN_WINDOW_HEIGHT => (w, h),
        (None, None) => (DEFAULT_WINDOW_WIDTH, DEFAULT_WINDOW_HEIGHT),
        // Invalid or tiny dimensions (< 1024x660) — e.g. Windows minimized taskbar box
        // or corrupted file — fall back cleanly to default maximized window state.
        _ => return WindowState::default(),
    };

    let (x, y) = match (parsed.x, parsed.y) {
        (Some(px), Some(py)) if !is_minimized_coord(px, py) => (Some(px), Some(py)),
        _ => (None, None),
    };

    WindowState {
        maximized,
        width,
        height,
        x,
        y,
    }
}

fn titlebar_intersection_area(
    x: i32,
    y: i32,
    width: u32,
    height: u32,
    monitor: &MonitorRect,
) -> Option<i64> {
    if monitor.width == 0 || monitor.height == 0 {
        return None;
    }

    let wx0 = i64::from(x);
    let wx1 = wx0 + i64::from(width);
    let wy0 = i64::from(y);
    let wy1 = wy0 + TITLEBAR_BAND_HEIGHT.min(i64::from(height));

    let mx0 = i64::from(monitor.x);
    let mx1 = mx0 + i64::from(monitor.width);
    let my0 = i64::from(monitor.y);
    let my1 = my0 + i64::from(monitor.height);

    let overlap_w = wx1.min(mx1) - wx0.max(mx0);
    let overlap_h = wy1.min(my1) - wy0.max(my0);

    if overlap_w >= MIN_VISIBLE_TITLEBAR_WIDTH && overlap_h >= MIN_VISIBLE_TITLEBAR_HEIGHT {
        Some(overlap_w * overlap_h)
    } else {
        None
    }
}

pub fn find_matching_monitor_index(
    x: i32,
    y: i32,
    width: u32,
    height: u32,
    monitors: &[MonitorRect],
) -> Option<usize> {
    if is_minimized_coord(x, y) || width < MIN_WINDOW_WIDTH || height < MIN_WINDOW_HEIGHT {
        return None;
    }

    monitors
        .iter()
        .enumerate()
        .filter_map(|(idx, monitor)| {
            titlebar_intersection_area(x, y, width, height, monitor).map(|area| (idx, area))
        })
        .max_by_key(|(_, area)| *area)
        .map(|(idx, _)| idx)
}

pub fn is_valid_unmaximized_geometry(
    x: i32,
    y: i32,
    width: u32,
    height: u32,
    monitors: &[MonitorRect],
) -> bool {
    find_matching_monitor_index(x, y, width, height, monitors).is_some()
}

pub fn clamp_restored_physical_size(
    width: u32,
    height: u32,
    scale_factor: f64,
    monitor: Option<&MonitorRect>,
) -> (u32, u32) {
    let scale = if scale_factor.is_finite() && scale_factor > 1.0 {
        scale_factor
    } else {
        1.0
    };
    let mut min_w = (MIN_WINDOW_WIDTH as f64 * scale).round() as u32;
    let mut min_h = (MIN_WINDOW_HEIGHT as f64 * scale).round() as u32;
    if let Some(m) = monitor {
        if m.width > 0 {
            min_w = min_w.min(m.width);
        }
        if m.height > 0 {
            min_h = min_h.min(m.height);
        }
    }
    (width.max(min_w), height.max(min_h))
}

pub fn update_state_from_bounds(
    prev: &WindowState,
    maximized: bool,
    minimized: bool,
    outer_pos: Option<(i32, i32)>,
    outer_size: Option<(u32, u32)>,
) -> WindowState {
    if minimized {
        return prev.clone();
    }
    if let Some((x, y)) = outer_pos {
        if is_minimized_coord(x, y) {
            return prev.clone();
        }
    }
    if let Some((w, h)) = outer_size {
        if w == 0 || h == 0 {
            return prev.clone();
        }
    }
    if maximized {
        return WindowState {
            maximized: true,
            ..prev.clone()
        };
    }

    let mut next = prev.clone();
    next.maximized = false;

    let size_valid = match outer_size {
        Some((w, h)) => {
            if w >= MIN_WINDOW_WIDTH && h >= MIN_WINDOW_HEIGHT {
                next.width = w;
                next.height = h;
                true
            } else {
                false
            }
        }
        None => true,
    };

    if size_valid {
        if let Some((x, y)) = outer_pos {
            next.x = Some(x);
            next.y = Some(y);
        }
    }

    next
}

pub fn load_window_state_from_path(path: &Path) -> (WindowState, bool) {
    let Ok(raw) = fs::read_to_string(path) else {
        return (WindowState::default(), false);
    };
    let parsed = parse_window_state(&raw);
    let matches_clean_disk_json = serde_json::from_str::<WindowState>(&raw)
        .map(|exact| exact == parsed)
        .unwrap_or(false);
    (parsed, matches_clean_disk_json)
}

pub fn save_window_state_to_path(path: &Path, state: &WindowState) -> Result<(), String> {
    let bytes = serde_json::to_vec_pretty(state)
        .map_err(|err| format!("Failed to serialize window state: {}", err))?;
    write_atomic(path, &bytes)
}

fn write_atomic(target: &Path, content: &[u8]) -> Result<(), String> {
    if let Some(parent) = target.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent)
                .map_err(|err| format!("Failed to create '{}': {}", parent.display(), err))?;
        }
    }
    let seq = TMP_WRITE_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp_name = format!(
        "{}.{}.{}.tmp",
        target
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("window-state"),
        std::process::id(),
        seq
    );
    let tmp_path = target
        .parent()
        .unwrap_or_else(|| Path::new("."))
        .join(tmp_name);

    fs::write(&tmp_path, content)
        .map_err(|err| format!("Failed to write temp file '{}': {}", tmp_path.display(), err))?;

    match fs::rename(&tmp_path, target) {
        Ok(()) => Ok(()),
        Err(rename_err) => {
            let _ = fs::remove_file(&tmp_path);
            #[cfg(target_os = "windows")]
            {
                fs::write(target, content).map_err(|write_err| {
                    format!(
                        "Failed to persist '{}' (rename error: {}; direct write error: {})",
                        target.display(),
                        rename_err,
                        write_err
                    )
                })
            }
            #[cfg(not(target_os = "windows"))]
            {
                Err(format!(
                    "Failed to move '{}' -> '{}': {}",
                    tmp_path.display(),
                    target.display(),
                    rename_err
                ))
            }
        }
    }
}

struct TrackerInner {
    state: WindowState,
    last_persisted: Option<WindowState>,
    dirty: bool,
    initialized: bool,
    last_change_at: Option<Instant>,
    revision: u64,
    debounce_active: bool,
}

struct TrackerShared {
    inner: Mutex<TrackerInner>,
    persist_lock: Mutex<()>,
    path: Option<PathBuf>,
    debounce: Duration,
}

pub struct WindowStateTracker {
    shared: Arc<TrackerShared>,
}

impl Default for WindowStateTracker {
    fn default() -> Self {
        Self::new()
    }
}

impl WindowStateTracker {
    pub fn new() -> Self {
        Self::with_path_and_debounce(default_window_state_path(), DEFAULT_PERSIST_DEBOUNCE)
    }

    pub fn with_path_and_debounce(path: Option<PathBuf>, debounce: Duration) -> Self {
        Self {
            shared: Arc::new(TrackerShared {
                inner: Mutex::new(TrackerInner {
                    state: WindowState::default(),
                    last_persisted: None,
                    dirty: false,
                    initialized: false,
                    last_change_at: None,
                    revision: 0,
                    debounce_active: false,
                }),
                persist_lock: Mutex::new(()),
                path,
                debounce,
            }),
        }
    }

    pub fn load_initial(&self) -> (WindowState, bool) {
        match self.shared.path.as_deref() {
            Some(path) => load_window_state_from_path(path),
            None => (WindowState::default(), false),
        }
    }

    pub fn mark_initialized(&self, state: WindowState, loaded_from_disk: bool) {
        if let Ok(mut inner) = self.shared.inner.lock() {
            inner.state = state.clone();
            inner.last_persisted = if loaded_from_disk { Some(state) } else { None };
            inner.dirty = !loaded_from_disk;
            inner.initialized = true;
            inner.last_change_at = None;
        }
    }

    pub fn record_bounds(
        &self,
        maximized: bool,
        minimized: bool,
        outer_pos: Option<(i32, i32)>,
        outer_size: Option<(u32, u32)>,
    ) {
        let should_spawn = {
            let Ok(mut inner) = self.shared.inner.lock() else {
                return;
            };
            if !inner.initialized {
                return;
            }
            let next = update_state_from_bounds(
                &inner.state,
                maximized,
                minimized,
                outer_pos,
                outer_size,
            );
            if next == inner.state {
                return;
            }
            inner.state = next;
            inner.revision = inner.revision.wrapping_add(1);
            inner.dirty = inner.last_persisted.as_ref() != Some(&inner.state);
            if inner.dirty {
                inner.last_change_at = Some(Instant::now());
                if self.shared.path.is_some() && !inner.debounce_active {
                    inner.debounce_active = true;
                    true
                } else {
                    false
                }
            } else {
                false
            }
        };

        if should_spawn {
            let shared = Arc::clone(&self.shared);
            std::thread::spawn(move || run_debounce_loop(&shared));
        }
    }

    pub fn flush(&self) {
        let _ = persist_latest(&self.shared);
    }

    #[cfg(test)]
    pub fn current_state(&self) -> WindowState {
        self.shared
            .inner
            .lock()
            .map(|inner| inner.state.clone())
            .unwrap_or_default()
    }
}

fn run_debounce_loop(shared: &Arc<TrackerShared>) {
    loop {
        let wait_duration = {
            let Ok(mut inner) = shared.inner.lock() else {
                return;
            };
            if !inner.dirty || !inner.initialized {
                inner.debounce_active = false;
                return;
            }
            match inner.last_change_at {
                Some(ts) => shared.debounce.saturating_sub(ts.elapsed()),
                None => Duration::ZERO,
            }
        };

        if !wait_duration.is_zero() {
            std::thread::sleep(wait_duration);
            continue;
        }

        let persist_result = persist_latest(shared);

        let Ok(mut inner) = shared.inner.lock() else {
            return;
        };
        if !inner.dirty || persist_result.is_err() {
            inner.debounce_active = false;
            return;
        }
    }
}

fn persist_latest(shared: &TrackerShared) -> Result<(), String> {
    let Some(path) = shared.path.as_deref() else {
        return Ok(());
    };
    let _persist_guard = shared
        .persist_lock
        .lock()
        .map_err(|_| "Window state persist lock poisoned".to_string())?;

    let snapshot = {
        let inner = shared
            .inner
            .lock()
            .map_err(|_| "Window state lock poisoned".to_string())?;
        if !inner.initialized || !inner.dirty {
            return Ok(());
        }
        (inner.state.clone(), inner.revision)
    };

    save_window_state_to_path(path, &snapshot.0)?;

    if let Ok(mut inner) = shared.inner.lock() {
        inner.last_persisted = Some(snapshot.0);
        if inner.revision == snapshot.1 {
            inner.dirty = false;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn unique_temp_dir(label: &str) -> PathBuf {
        let seq = TMP_WRITE_SEQ.fetch_add(1, Ordering::Relaxed);
        let dir = env::temp_dir().join(format!(
            "ai4j-window-state-{}-{}-{}",
            label,
            std::process::id(),
            seq
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).expect("create temp dir");
        dir
    }

    #[test]
    fn default_state_is_maximized_1380x880() {
        let state = WindowState::default();
        assert!(state.maximized);
        assert_eq!(state.width, 1380);
        assert_eq!(state.height, 880);
        assert_eq!(state.x, None);
        assert_eq!(state.y, None);
    }

    #[test]
    fn parse_window_state_falls_back_on_missing_corrupt_and_tiny_dimensions() {
        let default = WindowState::default();

        assert_eq!(parse_window_state(""), default);
        assert_eq!(parse_window_state("   \n  "), default);
        assert_eq!(parse_window_state("{not valid json"), default);
        assert_eq!(parse_window_state("[]"), default);
        assert_eq!(parse_window_state("{}"), default);

        // Tiny dimensions (< 1024x660) fall back to default maximized state.
        assert_eq!(
            parse_window_state(r#"{"maximized":false,"width":500,"height":400,"x":100,"y":100}"#),
            default
        );
        assert_eq!(
            parse_window_state(r#"{"maximized":false,"width":1023,"height":800,"x":50,"y":50}"#),
            default
        );
        assert_eq!(
            parse_window_state(r#"{"maximized":false,"width":1200,"height":659,"x":50,"y":50}"#),
            default
        );
        assert_eq!(
            parse_window_state(r#"{"maximized":true,"width":160,"height":28,"x":-32000,"y":-32000}"#),
            default
        );

        // Minimized sentinel coords are stripped while preserving valid dimensions.
        assert_eq!(
            parse_window_state(r#"{"maximized":false,"width":1440,"height":900,"x":-32000,"y":-32000}"#),
            WindowState {
                maximized: false,
                width: 1440,
                height: 900,
                x: None,
                y: None,
            }
        );

        // Valid persisted unmaximized state parses intact.
        assert_eq!(
            parse_window_state(r#"{"maximized":false,"width":1520,"height":960,"x":120,"y":80}"#),
            WindowState {
                maximized: false,
                width: 1520,
                height: 960,
                x: Some(120),
                y: Some(80),
            }
        );
    }

    #[test]
    fn load_missing_file_returns_default_maximized_state() {
        let dir = unique_temp_dir("missing");
        let missing_path = window_state_file_path(&dir);
        let (loaded, from_disk) = load_window_state_from_path(&missing_path);
        assert_eq!(loaded, WindowState::default());
        assert!(!from_disk);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn roundtrip_json_save_and_load_at_temp_path() {
        let dir = unique_temp_dir("roundtrip");
        let path = window_state_file_path(&dir);
        let saved = WindowState {
            maximized: false,
            width: 1600,
            height: 980,
            x: Some(140),
            y: Some(72),
        };

        save_window_state_to_path(&path, &saved).expect("save window state");
        let (loaded, from_disk) = load_window_state_from_path(&path);
        assert!(from_disk);
        assert_eq!(loaded, saved);

        // Overwriting existing file atomically succeeds cleanly.
        let updated = WindowState {
            maximized: true,
            ..saved
        };
        save_window_state_to_path(&path, &updated).expect("overwrite window state");
        let (reloaded, reloaded_from_disk) = load_window_state_from_path(&path);
        assert!(reloaded_from_disk);
        assert_eq!(reloaded, updated);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn minimized_window_never_overwrites_saved_geometry() {
        let saved = WindowState {
            maximized: false,
            width: 1440,
            height: 920,
            x: Some(180),
            y: Some(90),
        };

        // Explicit minimized == true with Windows sentinel coords.
        let after_min = update_state_from_bounds(
            &saved,
            false,
            true,
            Some((-32000, -32000)),
            Some((160, 28)),
        );
        assert_eq!(after_min, saved);

        // Transient sentinel coords arriving before is_minimized() flips.
        let after_sentinel = update_state_from_bounds(
            &saved,
            false,
            false,
            Some((-32000, -32000)),
            Some((1440, 920)),
        );
        assert_eq!(after_sentinel, saved);

        // Zero size during minimize transition never clobbers maximized or bounds.
        let saved_max = WindowState {
            maximized: true,
            ..saved.clone()
        };
        let after_zero = update_state_from_bounds(&saved_max, false, false, None, Some((0, 0)));
        assert_eq!(after_zero, saved_max);

        // Minimizing while maximized preserves maximized: true and restore bounds.
        let after_min_from_max = update_state_from_bounds(
            &saved_max,
            false,
            true,
            Some((-32000, -32000)),
            Some((160, 28)),
        );
        assert_eq!(after_min_from_max, saved_max);
    }

    #[test]
    fn maximizing_preserves_last_unmaximized_geometry() {
        let unmaximized = WindowState {
            maximized: false,
            width: 1500,
            height: 940,
            x: Some(210),
            y: Some(64),
        };

        // Maximizing reports full monitor size & (-8, -8) frame offset, which must NOT overwrite
        // the saved unmaximized restore geometry.
        let maximized = update_state_from_bounds(
            &unmaximized,
            true,
            false,
            Some((-8, -8)),
            Some((2560, 1400)),
        );
        assert_eq!(
            maximized,
            WindowState {
                maximized: true,
                width: 1500,
                height: 940,
                x: Some(210),
                y: Some(64),
            }
        );

        // Unmaximizing updates coordinates and size when valid.
        let restored = update_state_from_bounds(
            &maximized,
            false,
            false,
            Some((240, 80)),
            Some((1420, 900)),
        );
        assert_eq!(
            restored,
            WindowState {
                maximized: false,
                width: 1420,
                height: 900,
                x: Some(240),
                y: Some(80),
            }
        );

        // Unmaximizing with invalid tiny dimensions flips maximized: false without corrupting size.
        let tiny = update_state_from_bounds(
            &maximized,
            false,
            false,
            Some((240, 80)),
            Some((640, 480)),
        );
        assert_eq!(
            tiny,
            WindowState {
                maximized: false,
                width: 1500,
                height: 940,
                x: Some(210),
                y: Some(64),
            }
        );
    }

    #[test]
    fn monitor_bounds_validation_accepts_visible_primary_and_secondary_and_rejects_offscreen() {
        let primary = MonitorRect {
            x: 0,
            y: 0,
            width: 1920,
            height: 1040,
        };
        let secondary_right = MonitorRect {
            x: 1920,
            y: 0,
            width: 2560,
            height: 1400,
        };
        let secondary_left = MonitorRect {
            x: -1920,
            y: 0,
            width: 1920,
            height: 1040,
        };
        let dual = [primary, secondary_right];
        let left_and_primary = [secondary_left, primary];

        // Normal centered window on primary monitor.
        assert!(is_valid_unmaximized_geometry(270, 80, 1380, 880, &dual));

        // Normal window on secondary monitor (right and negative-x left).
        assert!(is_valid_unmaximized_geometry(2100, 120, 1500, 960, &dual));
        assert!(is_valid_unmaximized_geometry(
            -1700,
            100,
            1400,
            900,
            &left_and_primary
        ));

        // Disconnected monitor: window positioned where secondary_right used to be.
        assert!(!is_valid_unmaximized_geometry(
            2100,
            120,
            1500,
            960,
            &[primary]
        ));

        // Barely peeking at right edge (< 120px visible width) is rejected.
        assert!(!is_valid_unmaximized_geometry(
            1830,
            100,
            1380,
            880,
            &[primary]
        ));
        // Exactly 120px visible width at right edge is accepted.
        assert!(is_valid_unmaximized_geometry(
            1800,
            100,
            1380,
            880,
            &[primary]
        ));

        // Titlebar pushed off top of screen (< 40px of 60px top band visible) is rejected.
        assert!(!is_valid_unmaximized_geometry(
            200,
            -30,
            1380,
            880,
            &[primary]
        ));
        // Titlebar pushed below bottom of work area (< 40px visible) is rejected.
        assert!(!is_valid_unmaximized_geometry(
            200,
            1010,
            1380,
            880,
            &[primary]
        ));

        // Windows minimized sentinel coordinates are always rejected.
        assert!(!is_valid_unmaximized_geometry(
            -32000,
            -32000,
            1380,
            880,
            &left_and_primary
        ));

        // Undersized window is always rejected.
        assert!(!is_valid_unmaximized_geometry(
            100,
            100,
            900,
            700,
            &[primary]
        ));

        // No connected monitors rejects restoration so caller falls back to center().
        assert!(!is_valid_unmaximized_geometry(100, 100, 1380, 880, &[]));
    }

    #[test]
    fn clamp_restored_physical_size_respects_hidpi_scale_and_monitor_bounds() {
        let monitor_hd = MonitorRect {
            x: 0,
            y: 0,
            width: 1920,
            height: 1080,
        };
        let monitor_4k = MonitorRect {
            x: 0,
            y: 0,
            width: 3840,
            height: 2100,
        };

        assert_eq!(
            clamp_restored_physical_size(1380, 880, 1.0, Some(&monitor_hd)),
            (1380, 880)
        );
        // On 150% DPI 4K monitor, logical min 1024x660 -> physical 1536x990.
        assert_eq!(
            clamp_restored_physical_size(1200, 800, 1.5, Some(&monitor_4k)),
            (1536, 990)
        );
        // Never clamps above the monitor's own work area on extreme 200% scale 1080p.
        assert_eq!(
            clamp_restored_physical_size(1600, 900, 2.0, Some(&monitor_hd)),
            (1920, 1080)
        );
    }

    #[test]
    fn tracker_debounces_updates_and_flushes_on_demand() {
        let dir = unique_temp_dir("tracker");
        let path = window_state_file_path(&dir);
        let tracker =
            WindowStateTracker::with_path_and_debounce(Some(path.clone()), Duration::from_millis(60));

        // Events prior to mark_initialized are ignored.
        tracker.record_bounds(false, false, Some((10, 10)), Some((1100, 700)));
        assert_eq!(tracker.current_state(), WindowState::default());

        tracker.mark_initialized(WindowState::default(), false);
        tracker.record_bounds(false, false, Some((120, 80)), Some((1400, 900)));
        tracker.record_bounds(false, false, Some((160, 95)), Some((1480, 920)));
        assert_eq!(
            tracker.current_state(),
            WindowState {
                maximized: false,
                width: 1480,
                height: 920,
                x: Some(160),
                y: Some(95),
            }
        );

        // Wait for debounce idle flush to persist latest state automatically.
        let deadline = Instant::now() + Duration::from_secs(2);
        let mut persisted = None;
        while Instant::now() < deadline {
            if path.is_file() {
                let (loaded, ok) = load_window_state_from_path(&path);
                if ok && loaded.width == 1480 {
                    persisted = Some(loaded);
                    break;
                }
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        assert_eq!(
            persisted,
            Some(WindowState {
                maximized: false,
                width: 1480,
                height: 920,
                x: Some(160),
                y: Some(95),
            })
        );

        // Synchronous flush persists immediately without waiting for debounce.
        tracker.record_bounds(true, false, None, None);
        tracker.flush();
        let (reloaded, ok) = load_window_state_from_path(&path);
        assert!(ok);
        assert!(reloaded.maximized);
        assert_eq!(reloaded.width, 1480);
        assert_eq!(reloaded.height, 920);
        assert_eq!(reloaded.x, Some(160));
        assert_eq!(reloaded.y, Some(95));

        let _ = fs::remove_dir_all(&dir);
    }
}
