//! Desktop-only Hub transport. Keep the WebView's network policy local.
use reqwest::{redirect::Policy, Client, Method, RequestBuilder, Url};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::net::IpAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tauri::{async_runtime, ipc::Channel, State};

type HubResult<T> = Result<T, &'static str>;
const INVALID: &str = "Invalid Hub request";
const INSECURE: &str = "Hub sign-in requires HTTPS, a loopback tunnel or explicit HTTP trust";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct HubRequest {
    url: String,
    profile_id: Option<String>,
    hub_url: String,
    base_path: String,
    method: String,
    headers: HashMap<String, String>,
    body: Option<String>,
}

fn is_loopback(url: &Url) -> bool {
    let host = url.host_str().unwrap_or_default();
    host == "localhost"
        || host
            .trim_matches(['[', ']'])
            .parse::<IpAddr>()
            .is_ok_and(|ip| ip.is_loopback())
}

#[derive(Clone, PartialEq, Eq, Hash)]
struct HttpScope {
    hub: Url,
    base_path: String,
    profile_id: String,
}

fn endpoint(hub_url: &str, base_path: &str) -> HubResult<(Url, String)> {
    let mut hub = Url::parse(hub_url).map_err(|_| INVALID)?;
    if !matches!(hub.scheme(), "http" | "https")
        || hub.host().is_none()
        || !hub.username().is_empty()
        || hub.password().is_some()
        || hub.query().is_some()
        || hub.fragment().is_some()
    {
        return Err(INVALID);
    }
    let gateway = hub.path().trim_end_matches('/').to_owned();
    hub.set_path(&gateway);
    let base = base_path.trim().trim_end_matches('/');
    if base.is_empty() || base.starts_with("//") || base.contains(['?', '#', '\\']) {
        return Err(INVALID);
    }
    let base = format!("/{}", base.trim_start_matches('/'));
    let mut checked = hub.clone();
    checked.set_path(&base);
    if checked.path() != base {
        return Err(INVALID);
    }
    Ok((hub, base))
}

fn prepare(
    req: HubRequest,
    stream: bool,
    grants: &HashSet<HttpScope>,
) -> HubResult<(RequestBuilder, Option<HttpScope>)> {
    let url = Url::parse(&req.url).map_err(|_| INVALID)?;
    let (hub, base_path) = endpoint(&req.hub_url, &req.base_path)?;
    // Public routes are relative to the gateway, not the configured API base path.
    let path = url
        .path()
        .strip_prefix(hub.path().trim_end_matches('/'))
        .ok_or(INVALID)?;
    if url.origin() != hub.origin()
        || !url.username().is_empty()
        || url.password().is_some()
        || url.fragment().is_some()
    {
        return Err(INVALID);
    }
    let method = match req.method.as_str() {
        "GET" if req.body.is_none() => Method::GET,
        "POST" => Method::POST,
        "PUT" => Method::PUT,
        _ => return Err(INVALID),
    };
    let board = path == "/api/public/harness/board";
    let manifest = path == "/api/auth/methods";
    let route = if board || manifest {
        ""
    } else {
        path.strip_prefix(&base_path)
            .ok_or("Check the Hub address and API base path")?
    };
    let discovery = manifest || route == "/auth/methods";
    let public = discovery || board;
    if public {
        if method != Method::GET || url.query().is_some() || stream {
            return Err(INVALID);
        }
    } else {
        let resource = route
            .strip_prefix('/')
            .and_then(|s| s.split('/').next())
            .ok_or(INVALID)?;
        if !matches!(
            resource,
            "admin"
                | "auth"
                | "projects"
                | "works"
                | "tasks"
                | "executions"
                | "agenda"
                | "nodes"
                | "peers"
                | "escalations"
                | "submissions"
                | "overlaps"
                | "relations"
                | "events"
                | "packages"
                | "artifacts"
                | "invites"
                | "dispatch"
        ) || stream != (route == "/events/stream")
            || (stream && method != Method::GET)
        {
            return Err(INVALID);
        }
    }
    let local = is_loopback(&url);
    let remote_http = !local && url.scheme() == "http";
    let scope = if remote_http {
        req.profile_id
            .map(|profile_id| HttpScope {
                hub,
                base_path,
                profile_id,
            })
            .filter(|key| grants.contains(key))
    } else {
        None
    };
    let insecure = remote_http && scope.is_none();
    if insecure && !discovery {
        return Err(INSECURE);
    }
    let mut client = Client::builder()
        .redirect(Policy::none())
        .connect_timeout(Duration::from_secs(10))
        .read_timeout(Duration::from_secs(90));
    if local || remote_http {
        // Discover the same direct endpoint used after the user grants HTTP trust.
        client = client.no_proxy();
        if url.host_str() == Some("localhost") {
            client = client.resolve("localhost", ([127, 0, 0, 1], 0).into());
        }
    }
    if !stream {
        client = client.timeout(Duration::from_secs(30));
    }
    let mut request = client
        .build()
        .map_err(|_| "Unable to initialize Hub transport")?
        .request(method, url);
    let accept = if stream {
        "text/event-stream"
    } else {
        "application/json"
    };
    for (name, value) in req.headers {
        match name.to_ascii_lowercase().as_str() {
            "accept" if value == accept => (),
            "content-type" if !public && value == "application/json" => (),
            "x-ai4j-tenant-id" if !insecure => (),
            "authorization"
            | "x-ai4j-project-id"
            | "x-ai4j-protocol-version"
            | "idempotency-key"
            | "last-event-id"
                if !public =>
            {
                ()
            }
            _ => return Err(INVALID),
        }
        request = request.header(name, value);
    }
    if let Some(body) = req.body {
        request = request.body(body);
    }
    Ok((request, scope))
}

fn network_error(error: reqwest::Error) -> &'static str {
    // URLs can contain invitation codes. Never forward the underlying error.
    if error.is_timeout() {
        "Hub request timed out"
    } else {
        "Hub connection failed. Check the address, network and TLS certificate."
    }
}

#[derive(Serialize)]
pub struct HubResponse {
    status: u16,
    body: String,
    binary: bool,
    headers: HashMap<String, String>,
}

#[tauri::command]
pub async fn center_request(
    request: HubRequest,
    streams: State<'_, HubStreams>,
) -> HubResult<HubResponse> {
    execute(request, &streams).await
}

async fn execute(request: HubRequest, streams: &HubStreams) -> HubResult<HubResponse> {
    let (request, _) = prepare(request, false, &streams.0.lock().unwrap().grants)?;
    let response = request.send().await.map_err(network_error)?;
    let status = response.status().as_u16();
    let headers = ["content-type", "etag", "x-ai4j-artifact-sha256"]
        .into_iter()
        .filter_map(|name| {
            Some((
                name.to_owned(),
                response.headers().get(name)?.to_str().ok()?.to_owned(),
            ))
        })
        .collect();
    let path = response.url().path();
    let binary = response.status().is_success()
        && path.contains("/artifacts/")
        && path.ends_with("/content");
    let body = if binary {
        use base64::Engine as _;
        base64::engine::general_purpose::STANDARD
            .encode(response.bytes().await.map_err(network_error)?)
    } else {
        response.text().await.map_err(network_error)?
    };
    Ok(HubResponse {
        status,
        body,
        binary,
        headers,
    })
}

#[derive(Serialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum StreamEvent {
    Start { status: u16 },
    Chunk { data: Vec<u8> },
    End,
    Error { message: &'static str },
}

async fn pump(request: RequestBuilder, events: &Channel<StreamEvent>) -> HubResult<()> {
    let mut response = request.send().await.map_err(network_error)?;
    let status = response.status().as_u16();
    events
        .send(StreamEvent::Start { status })
        .map_err(|_| "Hub stream closed")?;
    while let Some(chunk) = response.chunk().await.map_err(network_error)? {
        events
            .send(StreamEvent::Chunk {
                data: chunk.to_vec(),
            })
            .map_err(|_| "Hub stream closed")?;
    }
    Ok(())
}

struct ActiveStream {
    scope: Option<HttpScope>,
    events: Channel<StreamEvent>,
    handle: async_runtime::JoinHandle<()>,
}

#[derive(Default)]
struct Registry {
    grants: HashSet<HttpScope>,
    streams: HashMap<u32, ActiveStream>,
}

#[derive(Default)]
pub struct HubStreams(Arc<Mutex<Registry>>);

#[tauri::command]
pub fn center_set_http_trust(
    hub_url: String,
    base_path: String,
    profile_id: String,
    trusted: bool,
    streams: State<'_, HubStreams>,
) -> HubResult<()> {
    streams.set_trust(&hub_url, &base_path, profile_id, trusted)
}

#[tauri::command]
pub fn center_stream_open(
    request: HubRequest,
    events: Channel<StreamEvent>,
    streams: State<'_, HubStreams>,
) -> HubResult<u32> {
    streams.open(request, events)
}

impl HubStreams {
    fn set_trust(
        &self,
        hub_url: &str,
        base_path: &str,
        profile_id: String,
        trusted: bool,
    ) -> HubResult<()> {
        let (hub, base_path) = endpoint(hub_url, base_path)?;
        if hub.scheme() != "http" || is_loopback(&hub) || profile_id.trim().is_empty() {
            return Err(INVALID);
        }
        let scope = HttpScope {
            hub,
            base_path,
            profile_id,
        };
        if trusted {
            self.0.lock().unwrap().grants.insert(scope);
        } else {
            self.revoke(|key| key == &scope);
        }
        Ok(())
    }

    pub(crate) fn clear_http_trust(&self) {
        self.revoke(|_| true);
    }

    fn revoke(&self, matches: impl Fn(&HttpScope) -> bool) {
        let mut registry = self.0.lock().unwrap();
        registry.grants.retain(|scope| !matches(scope));
        let mut revoked = Vec::new();
        registry.streams.retain(|_, stream| {
            if stream.scope.as_ref().is_some_and(&matches) {
                stream.handle.abort();
                revoked.push(stream.events.clone());
                false
            } else {
                true
            }
        });
        drop(registry);
        for events in revoked {
            let _ = events.send(StreamEvent::Error { message: INSECURE });
        }
    }

    fn open(&self, request: HubRequest, events: Channel<StreamEvent>) -> HubResult<u32> {
        let id = events.id();
        let active = self.0.clone();
        // Check and register under one lock so revocation cannot miss a stream.
        let mut registry = self.0.lock().unwrap();
        let (request, scope) = prepare(request, true, &registry.grants)?;
        if registry.streams.contains_key(&id) {
            return Err("Hub stream already open");
        }
        let channel = events.clone();
        let handle = async_runtime::spawn(async move {
            let last = match pump(request, &channel).await {
                Ok(()) => StreamEvent::End,
                Err(message) => StreamEvent::Error { message },
            };
            if active.lock().unwrap().streams.remove(&id).is_some() {
                let _ = channel.send(last);
            }
        });
        registry.streams.insert(
            id,
            ActiveStream {
                scope,
                events,
                handle,
            },
        );
        Ok(id)
    }

    fn close(&self, id: u32) {
        if let Some(stream) = self.0.lock().unwrap().streams.remove(&id) {
            stream.handle.abort();
        }
    }
}

#[tauri::command]
pub fn center_stream_close(id: u32, streams: State<'_, HubStreams>) {
    streams.close(id);
}

#[cfg(test)]
mod tests;
