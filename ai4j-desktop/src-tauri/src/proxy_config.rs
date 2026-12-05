use std::fs;
use std::path::PathBuf;

use serde_json::Value;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UpdateProxyPolicy {
    SystemAuto,
    Direct,
    Custom(String),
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

pub fn apply_to_reqwest_builder(
    builder: reqwest::ClientBuilder,
    policy: &UpdateProxyPolicy,
) -> Result<reqwest::ClientBuilder, String> {
    match policy {
        UpdateProxyPolicy::SystemAuto => Ok(builder),
        UpdateProxyPolicy::Direct => Ok(builder.no_proxy()),
        UpdateProxyPolicy::Custom(url) => {
            let proxy = reqwest::Proxy::all(url)
                .map_err(|err| format!("Invalid update proxy '{}': {}", url, err))?;
            Ok(builder.proxy(proxy))
        }
    }
}

fn normalize_proxy_url(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.contains("://") {
        trimmed.to_string()
    } else {
        format!("http://{}", trimmed)
    }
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
}
