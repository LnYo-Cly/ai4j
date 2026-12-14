use std::fs;
use std::net::IpAddr;
use std::path::PathBuf;

use serde_json::Value;

const LOOPBACK_NO_PROXY: &str = "127.0.0.1,localhost,::1,127.0.0.0/8";

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UpdateProxyPolicy {
    SystemAuto,
    Direct,
    Custom(String),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct WindowsProxySettings {
    pub enabled: bool,
    pub server: String,
    pub override_list: String,
}

/// Resolve the effective proxy policy for AI4J Studio app updates by reading
/// `~/.ai4j/settings.json` (`values.network`, matching the Magpie-style proxy settings).
pub fn resolve_update_proxy_policy() -> UpdateProxyPolicy {
    let Some(path) = resolve_settings_file_path() else {
        return UpdateProxyPolicy::SystemAuto;
    };
    let Ok(raw) = fs::read_to_string(path) else {
        return UpdateProxyPolicy::SystemAuto;
    };
    parse_update_proxy_policy_from_json(&raw)
}

pub fn parse_update_proxy_policy_from_json(raw: &str) -> UpdateProxyPolicy {
    let Ok(root) = serde_json::from_str::<Value>(raw) else {
        return UpdateProxyPolicy::SystemAuto;
    };
    let network = root
        .get("values")
        .and_then(|v| v.get("network"))
        .or_else(|| root.get("network"));
    let Some(net) = network.and_then(Value::as_object) else {
        return UpdateProxyPolicy::SystemAuto;
    };

    let saved_proxies: Vec<(String, String)> = net
        .get("savedProxies")
        .and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .filter_map(|item| {
                    let obj = item.as_object()?;
                    let id = obj.get("id").and_then(Value::as_str)?.trim().to_string();
                    let url = obj.get("url").and_then(Value::as_str)?.trim().to_string();
                    if url.is_empty() {
                        None
                    } else {
                        Some((id, url))
                    }
                })
                .collect()
        })
        .unwrap_or_default();

    let lookup_custom = |preferred_id: &str, fallback_url: &str| -> Option<String> {
        if !preferred_id.is_empty() {
            if let Some((_, url)) = saved_proxies.iter().find(|(id, _)| id == preferred_id) {
                return Some(normalize_proxy_url(url));
            }
        }
        if !fallback_url.is_empty() {
            return Some(normalize_proxy_url(fallback_url));
        }
        saved_proxies.first().map(|(_, u)| normalize_proxy_url(u))
    };

    let global_mode = net
        .get("mode")
        .and_then(Value::as_str)
        .unwrap_or("auto")
        .trim()
        .to_ascii_lowercase();
    let global_custom_id = net
        .get("customProxyId")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim();
    let global_custom_url = net
        .get("customProxyUrl")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim();

    let app_update_mode = net
        .get("appUpdateMode")
        .and_then(Value::as_str)
        .unwrap_or("inherit")
        .trim()
        .to_ascii_lowercase();
    let app_update_proxy_id = net
        .get("appUpdateProxyId")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim();

    match app_update_mode.as_str() {
        "direct" | "off" => UpdateProxyPolicy::Direct,
        "custom" => match lookup_custom(app_update_proxy_id, global_custom_url) {
            Some(url) => UpdateProxyPolicy::Custom(url),
            None => UpdateProxyPolicy::SystemAuto,
        },
        _ => match global_mode.as_str() {
            "off" | "direct" => UpdateProxyPolicy::Direct,
            "custom" => match lookup_custom(global_custom_id, global_custom_url) {
                Some(url) => UpdateProxyPolicy::Custom(url),
                None => UpdateProxyPolicy::SystemAuto,
            },
            _ => UpdateProxyPolicy::SystemAuto,
        },
    }
}

/// Returns `true` when `url` targets a loopback address (`localhost`, `*.localhost`,
/// `127.0.0.0/8`, or `::1`) so local daemon traffic always bypasses proxies.
pub fn is_loopback_url(url: &str) -> bool {
    let Ok(parsed) = reqwest::Url::parse(url.trim()) else {
        return false;
    };
    let Some(host) = parsed.host_str() else {
        return false;
    };
    is_loopback_host(host)
}

fn is_loopback_host(host: &str) -> bool {
    let cleaned = strip_ipv6_brackets(host.trim());
    if cleaned.eq_ignore_ascii_case("localhost")
        || cleaned.to_ascii_lowercase().ends_with(".localhost")
    {
        return true;
    }
    cleaned
        .parse::<IpAddr>()
        .map(|ip| ip.is_loopback())
        .unwrap_or(false)
}

fn strip_ipv6_brackets(host: &str) -> &str {
    host.strip_prefix('[')
        .and_then(|s| s.strip_suffix(']'))
        .unwrap_or(host)
}

/// Parse a Windows Registry `ProxyServer` value (either plain `"127.0.0.1:10809"` or
/// per-scheme `"http=127.0.0.1:7890;https=127.0.0.1:7891;socks=127.0.0.1:10808"`) into a
/// normalized proxy URL suitable for `reqwest` and `tauri-plugin-updater`.
pub fn parse_windows_proxy_server(raw: &str, target_scheme: &str) -> Option<String> {
    let trimmed = raw
        .trim()
        .trim_matches(|c: char| c == ';' || c.is_whitespace());
    if trimmed.is_empty() {
        return None;
    }

    if !trimmed.contains('=') {
        return normalize_proxy_url_for_client(trimmed);
    }

    let scheme = target_scheme.trim().to_ascii_lowercase();
    let effective_scheme = if scheme.is_empty() {
        "https"
    } else {
        scheme.as_str()
    };

    let mut entries: Vec<(String, String)> = Vec::new();
    for segment in trimmed.split(';') {
        let part = segment.trim();
        if part.is_empty() {
            continue;
        }
        let Some((key, value)) = part.split_once('=') else {
            continue;
        };
        let key = key.trim().to_ascii_lowercase();
        let value = value.trim();
        if key.is_empty() || value.is_empty() {
            continue;
        }
        entries.push((key, value.to_string()));
    }

    if entries.is_empty() {
        return None;
    }

    let find_key = |candidate: &str| -> Option<&str> {
        entries
            .iter()
            .find(|(k, _)| k == candidate)
            .map(|(_, v)| v.as_str())
    };

    let format_http_entry = |value: &str| -> Option<String> {
        // In Windows ProxyServer, `https=host:port` specifies an HTTP CONNECT proxy
        // for HTTPS traffic, not an HTTPS-encrypted proxy endpoint.
        normalize_proxy_url_for_client(value)
    };

    let format_socks_entry = |value: &str| -> Option<String> {
        let trimmed_val = value.trim();
        if trimmed_val.is_empty() {
            return None;
        }
        if trimmed_val.contains("://") {
            normalize_proxy_url_for_client(trimmed_val)
        } else {
            Some(format!("socks5h://{}", trimmed_val))
        }
    };

    match effective_scheme {
        "https" => {
            if let Some(val) = find_key("https") {
                return format_http_entry(val);
            }
            if let Some(val) = find_key("http") {
                return format_http_entry(val);
            }
            if let Some(val) = find_key("socks")
                .or_else(|| find_key("socks5h"))
                .or_else(|| find_key("socks5"))
            {
                return format_socks_entry(val);
            }
            None
        }
        "http" => {
            if let Some(val) = find_key("http") {
                return format_http_entry(val);
            }
            if let Some(val) = find_key("socks")
                .or_else(|| find_key("socks5h"))
                .or_else(|| find_key("socks5"))
            {
                return format_socks_entry(val);
            }
            None
        }
        other => {
            if let Some(val) = find_key(other) {
                if other.starts_with("socks") {
                    return format_socks_entry(val);
                }
                return format_http_entry(val);
            }
            if let Some(val) = find_key("https").or_else(|| find_key("http")) {
                return format_http_entry(val);
            }
            if let Some(val) = find_key("socks")
                .or_else(|| find_key("socks5h"))
                .or_else(|| find_key("socks5"))
            {
                return format_socks_entry(val);
            }
            None
        }
    }
}

pub(crate) fn resolve_windows_proxy_from_settings(
    settings: &WindowsProxySettings,
    target_url: Option<&str>,
) -> Option<String> {
    if !settings.enabled {
        return None;
    }
    if let Some(url) = target_url {
        if is_loopback_url(url) || is_bypassed_by_windows_override(&settings.override_list, url) {
            return None;
        }
    }
    let target_scheme = target_url
        .and_then(|u| reqwest::Url::parse(u.trim()).ok())
        .map(|u| u.scheme().to_string())
        .unwrap_or_else(|| "https".to_string());
    parse_windows_proxy_server(&settings.server, &target_scheme)
}

pub(crate) fn is_bypassed_by_windows_override(override_list: &str, target_url: &str) -> bool {
    if is_loopback_url(target_url) {
        return true;
    }
    let Ok(parsed) = reqwest::Url::parse(target_url.trim()) else {
        return false;
    };
    let Some(raw_host) = parsed.host_str() else {
        return false;
    };
    let host = strip_ipv6_brackets(raw_host).to_ascii_lowercase();
    override_list
        .split([';', ','])
        .map(str::trim)
        .filter(|entry| !entry.is_empty())
        .any(|entry| host_matches_bypass_entry(&host, entry))
}

fn is_bypassed_by_no_proxy_env(target_url: &str) -> bool {
    if is_loopback_url(target_url) {
        return true;
    }
    let Some(no_proxy) = read_non_empty_env(&["NO_PROXY", "no_proxy"]) else {
        return false;
    };
    let Ok(parsed) = reqwest::Url::parse(target_url.trim()) else {
        return false;
    };
    let Some(raw_host) = parsed.host_str() else {
        return false;
    };
    let host = strip_ipv6_brackets(raw_host).to_ascii_lowercase();
    no_proxy
        .split([',', ';'])
        .map(str::trim)
        .filter(|entry| !entry.is_empty())
        .any(|entry| host_matches_bypass_entry(&host, entry))
}

fn host_matches_bypass_entry(host_lower: &str, entry: &str) -> bool {
    let pattern = entry.trim().to_ascii_lowercase();
    if pattern.is_empty() {
        return false;
    }
    if pattern == "*" {
        return true;
    }
    if pattern == "<local>" {
        return !host_lower.contains('.');
    }
    if let Some((net_str, prefix_str)) = pattern.split_once('/') {
        if let (Ok(host_ip), Ok(net_ip), Ok(prefix)) = (
            host_lower.parse::<IpAddr>(),
            strip_ipv6_brackets(net_str.trim()).parse::<IpAddr>(),
            prefix_str.trim().parse::<u8>(),
        ) {
            return ip_matches_cidr(host_ip, net_ip, prefix);
        }
    }
    if pattern.contains('*') {
        return wildcard_match(&pattern, host_lower);
    }
    let suffix = strip_ipv6_brackets(pattern.trim_start_matches('.'));
    if suffix.is_empty() {
        return false;
    }
    if host_lower == suffix {
        return true;
    }
    host_lower.len() > suffix.len()
        && host_lower.ends_with(suffix)
        && host_lower.as_bytes()[host_lower.len() - suffix.len() - 1] == b'.'
}

fn ip_matches_cidr(host: IpAddr, network: IpAddr, prefix_len: u8) -> bool {
    match (host, network) {
        (IpAddr::V4(h), IpAddr::V4(n)) if prefix_len <= 32 => {
            if prefix_len == 0 {
                return true;
            }
            let mask = u32::MAX << (32 - prefix_len);
            (u32::from(h) & mask) == (u32::from(n) & mask)
        }
        (IpAddr::V6(h), IpAddr::V6(n)) if prefix_len <= 128 => {
            if prefix_len == 0 {
                return true;
            }
            let mask = u128::MAX << (128 - prefix_len);
            (u128::from(h) & mask) == (u128::from(n) & mask)
        }
        _ => false,
    }
}

fn wildcard_match(pattern: &str, text: &str) -> bool {
    let p: Vec<char> = pattern.chars().collect();
    let t: Vec<char> = text.chars().collect();
    let (mut pi, mut ti) = (0usize, 0usize);
    let mut star_pi: Option<usize> = None;
    let mut star_ti: usize = 0;

    while ti < t.len() {
        if pi < p.len() && p[pi] == t[ti] {
            pi += 1;
            ti += 1;
        } else if pi < p.len() && p[pi] == '*' {
            star_pi = Some(pi);
            pi += 1;
            star_ti = ti;
        } else if let Some(sp) = star_pi {
            pi = sp + 1;
            star_ti += 1;
            ti = star_ti;
        } else {
            return false;
        }
    }
    while pi < p.len() && p[pi] == '*' {
        pi += 1;
    }
    pi == p.len()
}

/// Resolve the OS / environment system proxy URL for an optional target URL.
///
/// Priority:
/// 1. Loopback targets (`127.0.0.1`, `localhost`, `[::1]`) and `NO_PROXY` matches return `None`.
/// 2. Environment variables (`HTTPS_PROXY`/`https_proxy`/`HTTP_PROXY`/`http_proxy`/`ALL_PROXY`/`all_proxy`).
/// 3. OS system proxy settings (Windows `HKCU\...\Internet Settings`, macOS `scutil --proxy`).
pub fn resolve_system_proxy_url(target_url: Option<&str>) -> Option<String> {
    if let Some(url) = target_url {
        if is_loopback_url(url) || is_bypassed_by_no_proxy_env(url) {
            return None;
        }
    }

    let target_scheme = target_url
        .and_then(|u| reqwest::Url::parse(u.trim()).ok())
        .map(|u| u.scheme().to_ascii_lowercase())
        .unwrap_or_else(|| "https".to_string());

    let env_vars: &[&str] = if target_scheme == "http" {
        &["HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy"]
    } else {
        &[
            "HTTPS_PROXY",
            "https_proxy",
            "HTTP_PROXY",
            "http_proxy",
            "ALL_PROXY",
            "all_proxy",
        ]
    };

    if let Some(raw_env) = read_non_empty_env(env_vars) {
        if let Some(normalized) = normalize_proxy_url_for_client(&raw_env) {
            return Some(normalized);
        }
    }

    #[cfg(target_os = "windows")]
    {
        if let Some(settings) = read_windows_internet_settings() {
            return resolve_windows_proxy_from_settings(&settings, target_url);
        }
    }

    #[cfg(target_os = "macos")]
    {
        if let Some(proxy) = read_macos_system_proxy(&target_scheme, target_url) {
            return Some(proxy);
        }
    }

    None
}

/// Resolve the effective proxy URL for `target_url` under `policy`.
///
/// - Loopback targets (`127.0.0.1`, `localhost`, `[::1]`) ALWAYS return `None`.
/// - `UpdateProxyPolicy::Direct` returns `None`.
/// - `UpdateProxyPolicy::Custom(url)` returns `Some(normalized_url)` (normalizing
///   `socks5://` and `socks://` to `socks5h://` so DNS resolves cleanly through the proxy).
/// - `UpdateProxyPolicy::SystemAuto` delegates to [`resolve_system_proxy_url`].
pub fn resolve_effective_proxy_url(
    policy: &UpdateProxyPolicy,
    target_url: &str,
) -> Option<String> {
    if is_loopback_url(target_url) {
        return None;
    }
    match policy {
        UpdateProxyPolicy::Direct => None,
        UpdateProxyPolicy::Custom(url) => normalize_proxy_url_for_client(url),
        UpdateProxyPolicy::SystemAuto => resolve_system_proxy_url(Some(target_url)),
    }
}

pub fn apply_to_reqwest_builder(
    builder: reqwest::ClientBuilder,
    policy: &UpdateProxyPolicy,
) -> Result<reqwest::ClientBuilder, String> {
    match policy {
        UpdateProxyPolicy::Direct => Ok(builder.no_proxy()),
        UpdateProxyPolicy::Custom(url) => {
            let normalized = normalize_proxy_url_for_client(url)
                .ok_or_else(|| format!("Invalid update proxy '{}': empty proxy URL", url))?;
            let proxy = reqwest::Proxy::all(&normalized)
                .map_err(|err| format!("Invalid update proxy '{}': {}", url, err))?
                .no_proxy(reqwest::NoProxy::from_string(LOOPBACK_NO_PROXY));
            Ok(builder.proxy(proxy))
        }
        UpdateProxyPolicy::SystemAuto => {
            let https_proxy = resolve_system_proxy_url(Some("https://github.com"));
            let http_proxy = resolve_system_proxy_url(Some("http://github.com"));
            let no_proxy_list = build_effective_no_proxy_list();

            match (http_proxy, https_proxy) {
                (Some(http_url), Some(https_url)) if http_url == https_url => {
                    let proxy = reqwest::Proxy::all(&https_url)
                        .map_err(|err| format!("Invalid system proxy '{}': {}", https_url, err))?
                        .no_proxy(reqwest::NoProxy::from_string(&no_proxy_list));
                    Ok(builder.proxy(proxy))
                }
                (http_opt, https_opt) if http_opt.is_some() || https_opt.is_some() => {
                    let mut next = builder;
                    if let Some(https_url) = https_opt {
                        let proxy = reqwest::Proxy::https(&https_url)
                            .map_err(|err| {
                                format!("Invalid system HTTPS proxy '{}': {}", https_url, err)
                            })?
                            .no_proxy(reqwest::NoProxy::from_string(&no_proxy_list));
                        next = next.proxy(proxy);
                    }
                    if let Some(http_url) = http_opt {
                        let proxy = reqwest::Proxy::http(&http_url)
                            .map_err(|err| {
                                format!("Invalid system HTTP proxy '{}': {}", http_url, err)
                            })?
                            .no_proxy(reqwest::NoProxy::from_string(&no_proxy_list));
                        next = next.proxy(proxy);
                    }
                    Ok(next)
                }
                _ => Ok(builder),
            }
        }
    }
}

/// Apply proxy policy for a specific request `target_url`.
/// Loopback URLs always disable proxying so local daemon downloads never fail behind a system proxy.
pub fn apply_to_reqwest_builder_for_url(
    builder: reqwest::ClientBuilder,
    policy: &UpdateProxyPolicy,
    target_url: &str,
) -> Result<reqwest::ClientBuilder, String> {
    if is_loopback_url(target_url) {
        return Ok(builder.no_proxy());
    }

    match policy {
        UpdateProxyPolicy::Direct => Ok(builder.no_proxy()),
        UpdateProxyPolicy::Custom(_) => apply_to_reqwest_builder(builder, policy),
        UpdateProxyPolicy::SystemAuto => {
            if is_bypassed_by_no_proxy_env(target_url) {
                return Ok(builder.no_proxy());
            }
            #[cfg(target_os = "windows")]
            if let Some(settings) = read_windows_internet_settings() {
                if settings.enabled
                    && is_bypassed_by_windows_override(&settings.override_list, target_url)
                {
                    return Ok(builder.no_proxy());
                }
            }
            if let Some(proxy_url) = resolve_effective_proxy_url(policy, target_url) {
                let no_proxy_list = build_effective_no_proxy_list();
                let proxy = reqwest::Proxy::all(&proxy_url)
                    .map_err(|err| format!("Invalid system proxy '{}': {}", proxy_url, err))?
                    .no_proxy(reqwest::NoProxy::from_string(&no_proxy_list));
                Ok(builder.proxy(proxy))
            } else {
                Ok(builder)
            }
        }
    }
}

fn build_effective_no_proxy_list() -> String {
    let mut parts: Vec<String> = LOOPBACK_NO_PROXY
        .split(',')
        .map(str::to_string)
        .collect();

    if let Some(env_no) = read_non_empty_env(&["NO_PROXY", "no_proxy"]) {
        for item in env_no.split([',', ';']) {
            let trimmed = item.trim();
            if !trimmed.is_empty() && !parts.iter().any(|p| p.eq_ignore_ascii_case(trimmed)) {
                parts.push(trimmed.to_string());
            }
        }
    }

    #[cfg(target_os = "windows")]
    if let Some(settings) = read_windows_internet_settings() {
        if settings.enabled && !settings.override_list.trim().is_empty() {
            for item in normalize_windows_override_entries(&settings.override_list) {
                if !parts.iter().any(|p| p.eq_ignore_ascii_case(&item)) {
                    parts.push(item);
                }
            }
        }
    }

    parts.join(",")
}

#[cfg(any(target_os = "windows", test))]
fn normalize_windows_override_entries(override_list: &str) -> Vec<String> {
    let mut result = Vec::new();
    for raw_entry in override_list.split([';', ',']) {
        let entry = raw_entry.trim();
        if entry.is_empty() || entry.eq_ignore_ascii_case("<local>") {
            continue;
        }
        if let Some(cidr) = ipv4_wildcard_to_cidr(entry) {
            result.push(cidr);
        } else if let Some(domain) = entry.strip_prefix("*.") {
            if !domain.is_empty() {
                result.push(format!(".{}", domain));
            }
        } else {
            result.push(entry.to_string());
        }
    }
    result
}

#[cfg(any(target_os = "windows", test))]
fn ipv4_wildcard_to_cidr(value: &str) -> Option<String> {
    let parts: Vec<&str> = value.split('.').collect();
    let wildcard = parts.iter().position(|part| *part == "*")?;
    if wildcard == 0 || wildcard > 3 || parts[wildcard..].iter().any(|part| *part != "*") {
        return None;
    }
    let mut octets = [0u8; 4];
    for (idx, part) in parts[..wildcard].iter().enumerate() {
        octets[idx] = part.parse().ok()?;
    }
    Some(format!(
        "{}.{}.{}.{}/{}",
        octets[0],
        octets[1],
        octets[2],
        octets[3],
        wildcard * 8
    ))
}

#[cfg(target_os = "windows")]
fn read_windows_internet_settings() -> Option<WindowsProxySettings> {
    let key = windows_registry::CURRENT_USER
        .open("Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings")
        .ok()?;
    let enabled = key.get_u32("ProxyEnable").unwrap_or(0) != 0;
    let server = key.get_string("ProxyServer").unwrap_or_default();
    let override_list = key.get_string("ProxyOverride").unwrap_or_default();
    Some(WindowsProxySettings {
        enabled,
        server,
        override_list,
    })
}

#[cfg(target_os = "macos")]
fn read_macos_system_proxy(target_scheme: &str, target_url: Option<&str>) -> Option<String> {
    let output = std::process::Command::new("scutil")
        .arg("--proxy")
        .output()
        .ok()?;
    if !output.status.success() {
        return None;
    }
    let stdout = String::from_utf8_lossy(&output.stdout);
    parse_macos_scutil_proxy(&stdout, target_scheme, target_url)
}

#[cfg(any(target_os = "macos", test))]
fn parse_macos_scutil_proxy(
    output: &str,
    target_scheme: &str,
    target_url: Option<&str>,
) -> Option<String> {
    if let Some(url) = target_url {
        if is_loopback_url(url) {
            return None;
        }
    }

    let mut http_enable = false;
    let mut http_host: Option<String> = None;
    let mut http_port: Option<String> = None;
    let mut https_enable = false;
    let mut https_host: Option<String> = None;
    let mut https_port: Option<String> = None;
    let mut socks_enable = false;
    let mut socks_host: Option<String> = None;
    let mut socks_port: Option<String> = None;

    for raw_line in output.lines() {
        let line = raw_line.trim();
        let Some((key, val)) = line.split_once(':') else {
            continue;
        };
        let key = key.trim();
        let val = val.trim();
        match key {
            "HTTPEnable" => http_enable = val == "1",
            "HTTPProxy" if !val.is_empty() => http_host = Some(val.to_string()),
            "HTTPPort" if !val.is_empty() => http_port = Some(val.to_string()),
            "HTTPSEnable" => https_enable = val == "1",
            "HTTPSProxy" if !val.is_empty() => https_host = Some(val.to_string()),
            "HTTPSPort" if !val.is_empty() => https_port = Some(val.to_string()),
            "SOCKSEnable" => socks_enable = val == "1",
            "SOCKSProxy" if !val.is_empty() => socks_host = Some(val.to_string()),
            "SOCKSPort" if !val.is_empty() => socks_port = Some(val.to_string()),
            _ => {}
        }
    }

    let format_host_port = |scheme: &str, host: Option<String>, port: Option<String>| -> Option<String> {
        let h = host?;
        match port {
            Some(p) => Some(format!("{}://{}:{}", scheme, h, p)),
            None => Some(format!("{}://{}", scheme, h)),
        }
    };

    if target_scheme.eq_ignore_ascii_case("http") {
        if http_enable {
            if let Some(url) = format_host_port("http", http_host, http_port) {
                return Some(url);
            }
        }
        if socks_enable {
            return format_host_port("socks5h", socks_host, socks_port);
        }
        return None;
    }

    if https_enable {
        if let Some(url) = format_host_port("http", https_host, https_port) {
            return Some(url);
        }
    }
    if http_enable {
        if let Some(url) = format_host_port("http", http_host, http_port) {
            return Some(url);
        }
    }
    if socks_enable {
        return format_host_port("socks5h", socks_host, socks_port);
    }
    None
}

fn read_non_empty_env(names: &[&str]) -> Option<String> {
    for name in names {
        if let Ok(val) = std::env::var(name) {
            let trimmed = val.trim();
            if !trimmed.is_empty() {
                return Some(trimmed.to_string());
            }
        }
    }
    None
}

fn normalize_proxy_url(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.contains("://") {
        trimmed.to_string()
    } else {
        format!("http://{}", trimmed)
    }
}

/// Normalize a proxy URL for `reqwest` and `tauri-plugin-updater`.
/// - Bare `host:port` defaults to `http://host:port`.
/// - `socks5://` and `socks://` are normalized to `socks5h://` so remote DNS resolution
///   happens on the proxy side and avoids local DNS failures.
fn normalize_proxy_url_for_client(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let candidate = if let Some((scheme, rest)) = trimmed.split_once("://") {
        let scheme_lower = scheme.trim().to_ascii_lowercase();
        let rest_trimmed = rest.trim();
        if rest_trimmed.is_empty() {
            return None;
        }
        match scheme_lower.as_str() {
            "socks" | "socks5" => format!("socks5h://{}", rest_trimmed),
            _ => format!("{}://{}", scheme_lower, rest_trimmed),
        }
    } else {
        format!("http://{}", trimmed)
    };

    let parsed = reqwest::Url::parse(&candidate).ok()?;
    let host = parsed.host_str()?;
    if host.is_empty() || host.contains(';') {
        return None;
    }
    Some(candidate)
}

fn resolve_settings_file_path() -> Option<PathBuf> {
    #[cfg(target_os = "windows")]
    let home = std::env::var_os("USERPROFILE")
        .map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(PathBuf::from));
    #[cfg(not(target_os = "windows"))]
    let home = std::env::var_os("HOME").map(PathBuf::from);
    home.map(|h| h.join(".ai4j").join("settings.json"))
}

#[cfg(test)]
mod tests {
    use std::io::{Read, Write};
    use std::net::TcpListener;
    use std::time::Duration;

    use super::*;

    #[test]
    fn resolves_inherit_direct_and_custom_update_proxy_policies() {
        let json_auto = r#"{"values":{"network":{"mode":"auto","appUpdateMode":"inherit"}}}"#;
        assert_eq!(
            parse_update_proxy_policy_from_json(json_auto),
            UpdateProxyPolicy::SystemAuto
        );

        let json_off = r#"{"values":{"network":{"mode":"off","appUpdateMode":"inherit"}}}"#;
        assert_eq!(
            parse_update_proxy_policy_from_json(json_off),
            UpdateProxyPolicy::Direct
        );

        let json_direct_override =
            r#"{"values":{"network":{"mode":"custom","customProxyUrl":"127.0.0.1:7890","appUpdateMode":"direct"}}}"#;
        assert_eq!(
            parse_update_proxy_policy_from_json(json_direct_override),
            UpdateProxyPolicy::Direct
        );

        let json_custom = r#"{
            "values": {
                "network": {
                    "mode": "auto",
                    "appUpdateMode": "custom",
                    "appUpdateProxyId": "p2",
                    "savedProxies": [
                        {"id": "p1", "name": "HTTP", "url": "127.0.0.1:10809"},
                        {"id": "p2", "name": "SOCKS", "url": "socks5://127.0.0.1:10808"}
                    ]
                }
            }
        }"#;
        assert_eq!(
            parse_update_proxy_policy_from_json(json_custom),
            UpdateProxyPolicy::Custom("socks5://127.0.0.1:10808".to_string())
        );

        assert_eq!(
            parse_update_proxy_policy_from_json("not json"),
            UpdateProxyPolicy::SystemAuto
        );
    }

    #[test]
    fn parses_windows_proxy_server_plain_per_scheme_socks_and_empty() {
        assert_eq!(
            parse_windows_proxy_server("127.0.0.1:10809", "https"),
            Some("http://127.0.0.1:10809".to_string())
        );
        assert_eq!(
            parse_windows_proxy_server("127.0.0.1:10809", "http"),
            Some("http://127.0.0.1:10809".to_string())
        );
        assert_eq!(
            parse_windows_proxy_server(
                "http=127.0.0.1:7890;https=127.0.0.1:7891",
                "http"
            ),
            Some("http://127.0.0.1:7890".to_string())
        );
        assert_eq!(
            parse_windows_proxy_server(
                "http=127.0.0.1:7890;https=127.0.0.1:7891",
                "https"
            ),
            Some("http://127.0.0.1:7891".to_string())
        );
        assert_eq!(
            parse_windows_proxy_server("http=127.0.0.1:7890", "https"),
            Some("http://127.0.0.1:7890".to_string())
        );
        assert_eq!(
            parse_windows_proxy_server("socks=127.0.0.1:10808", "https"),
            Some("socks5h://127.0.0.1:10808".to_string())
        );
        assert_eq!(
            parse_windows_proxy_server("socks=127.0.0.1:10808", "http"),
            Some("socks5h://127.0.0.1:10808".to_string())
        );
        assert_eq!(
            parse_windows_proxy_server(
                "http=127.0.0.1:7890;https=127.0.0.1:7891;socks=127.0.0.1:10808",
                "https"
            ),
            Some("http://127.0.0.1:7891".to_string())
        );
        assert_eq!(
            parse_windows_proxy_server("socks5://127.0.0.1:10808", "https"),
            Some("socks5h://127.0.0.1:10808".to_string())
        );
        assert_eq!(parse_windows_proxy_server("", "https"), None);
        assert_eq!(parse_windows_proxy_server("   ", "https"), None);
        assert_eq!(parse_windows_proxy_server(";;;", "https"), None);
    }

    #[test]
    fn resolves_windows_proxy_settings_respecting_enabled_and_overrides() {
        let enabled_settings = WindowsProxySettings {
            enabled: true,
            server: "127.0.0.1:10809".to_string(),
            override_list: "<local>;localhost;127.*;10.*;192.168.*;*.corp.internal".to_string(),
        };
        assert_eq!(
            resolve_windows_proxy_from_settings(
                &enabled_settings,
                Some("https://api.github.com/repos/LnYo-Cly/ai4j/releases")
            ),
            Some("http://127.0.0.1:10809".to_string())
        );
        assert_eq!(
            resolve_windows_proxy_from_settings(
                &enabled_settings,
                Some("http://127.0.0.1:18080/api/files")
            ),
            None
        );
        assert_eq!(
            resolve_windows_proxy_from_settings(
                &enabled_settings,
                Some("http://localhost:18080/api/files")
            ),
            None
        );
        assert_eq!(
            resolve_windows_proxy_from_settings(
                &enabled_settings,
                Some("http://[::1]:18080/api/files")
            ),
            None
        );
        assert_eq!(
            resolve_windows_proxy_from_settings(
                &enabled_settings,
                Some("http://192.168.1.50:8080/file")
            ),
            None
        );
        assert_eq!(
            resolve_windows_proxy_from_settings(
                &enabled_settings,
                Some("http://intranet:8080/file")
            ),
            None
        );
        assert_eq!(
            resolve_windows_proxy_from_settings(
                &enabled_settings,
                Some("https://git.corp.internal/release")
            ),
            None
        );

        let disabled_settings = WindowsProxySettings {
            enabled: false,
            server: "127.0.0.1:10809".to_string(),
            override_list: String::new(),
        };
        assert_eq!(
            resolve_windows_proxy_from_settings(
                &disabled_settings,
                Some("https://api.github.com/repos/LnYo-Cly/ai4j/releases")
            ),
            None
        );

        let normalized = normalize_windows_override_entries(
            "<local>;localhost;127.*;192.168.*;*.corp.internal",
        );
        assert_eq!(
            normalized,
            vec!["localhost", "127.0.0.0/8", "192.168.0.0/16", ".corp.internal"]
        );
    }

    #[test]
    fn loopback_always_bypasses_and_custom_normalizes_socks5() {
        let http_custom = UpdateProxyPolicy::Custom("http://127.0.0.1:10809".to_string());
        let socks_custom = UpdateProxyPolicy::Custom("socks5://127.0.0.1:10808".to_string());

        assert_eq!(
            resolve_effective_proxy_url(&http_custom, "http://127.0.0.1:18080/api/files"),
            None
        );
        assert_eq!(
            resolve_effective_proxy_url(&http_custom, "http://localhost:18080/api/files"),
            None
        );
        assert_eq!(
            resolve_effective_proxy_url(&http_custom, "http://[::1]:18080/api/files"),
            None
        );
        assert_eq!(
            resolve_effective_proxy_url(&UpdateProxyPolicy::SystemAuto, "http://127.0.0.1:18080/api/files"),
            None
        );
        assert_eq!(
            resolve_effective_proxy_url(&UpdateProxyPolicy::Direct, "https://api.github.com/releases"),
            None
        );
        assert_eq!(
            resolve_effective_proxy_url(&http_custom, "https://api.github.com/releases"),
            Some("http://127.0.0.1:10809".to_string())
        );
        assert_eq!(
            resolve_effective_proxy_url(&socks_custom, "https://api.github.com/releases"),
            Some("socks5h://127.0.0.1:10808".to_string())
        );
    }

    #[test]
    fn parses_macos_scutil_proxy_http_https_and_socks() {
        let scutil_https = "\
<dictionary> {
  HTTPEnable : 1
  HTTPPort : 7890
  HTTPProxy : 127.0.0.1
  HTTPSEnable : 1
  HTTPSPort : 7891
  HTTPSProxy : 127.0.0.1
  SOCKSEnable : 1
  SOCKSPort : 7892
  SOCKSProxy : 127.0.0.1
}";
        assert_eq!(
            parse_macos_scutil_proxy(scutil_https, "https", Some("https://api.github.com")),
            Some("http://127.0.0.1:7891".to_string())
        );
        assert_eq!(
            parse_macos_scutil_proxy(scutil_https, "http", Some("http://example.com")),
            Some("http://127.0.0.1:7890".to_string())
        );
        assert_eq!(
            parse_macos_scutil_proxy(scutil_https, "http", Some("http://127.0.0.1:18080")),
            None
        );

        let scutil_socks_only = "\
<dictionary> {
  HTTPEnable : 0
  HTTPSEnable : 0
  SOCKSEnable : 1
  SOCKSPort : 10808
  SOCKSProxy : 127.0.0.1
}";
        assert_eq!(
            parse_macos_scutil_proxy(scutil_socks_only, "https", Some("https://api.github.com")),
            Some("socks5h://127.0.0.1:10808".to_string())
        );
    }

    #[test]
    fn reqwest_builder_supports_http_socks5_direct_and_system_auto() {
        let policies = [
            UpdateProxyPolicy::Direct,
            UpdateProxyPolicy::SystemAuto,
            UpdateProxyPolicy::Custom("http://127.0.0.1:10809".to_string()),
            UpdateProxyPolicy::Custom("socks5://127.0.0.1:10808".to_string()),
            UpdateProxyPolicy::Custom("socks5h://127.0.0.1:10808".to_string()),
        ];

        for policy in &policies {
            let builder = reqwest::Client::builder().timeout(Duration::from_secs(5));
            let client = apply_to_reqwest_builder(builder, policy)
                .expect("apply proxy policy")
                .build()
                .expect("build reqwest client");
            drop(client);
        }
    }

    #[test]
    fn reqwest_builder_for_loopback_bypasses_unreachable_custom_proxy() {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind local test server");
        let port = listener.local_addr().expect("local addr").port();

        let server = std::thread::spawn(move || {
            if let Ok((mut stream, _)) = listener.accept() {
                let mut buf = [0u8; 512];
                let _ = stream.read(&mut buf);
                let _ = stream.write_all(
                    b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok",
                );
            }
        });

        let dead_proxy = UpdateProxyPolicy::Custom("http://127.0.0.1:1".to_string());
        let url = format!("http://127.0.0.1:{}/api/files/test", port);
        let builder = reqwest::Client::builder().timeout(Duration::from_secs(5));
        let client = apply_to_reqwest_builder_for_url(builder, &dead_proxy, &url)
            .expect("apply proxy for loopback")
            .build()
            .expect("build client");

        let body = tauri::async_runtime::block_on(async {
            client
                .get(&url)
                .send()
                .await
                .expect("loopback request should bypass dead proxy")
                .text()
                .await
                .expect("read body")
        });
        let _ = server.join();
        assert_eq!(body, "ok");
    }
}
