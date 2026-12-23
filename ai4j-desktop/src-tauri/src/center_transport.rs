//! Desktop-only Hub transport. Keep the WebView's network policy local.
use reqwest::{redirect::Policy, Client, Method, RequestBuilder, Url};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::net::IpAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tauri::{async_runtime, ipc::Channel, State};

type HubResult<T> = Result<T, &'static str>;
const INVALID: &str = "Invalid Hub request";
const INSECURE: &str = "Hub sign-in requires HTTPS or a loopback tunnel";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HubRequest {
    url: String,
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

fn prepare(req: HubRequest, stream: bool) -> HubResult<RequestBuilder> {
    let url = Url::parse(&req.url).map_err(|_| INVALID)?;
    let hub = Url::parse(&req.hub_url).map_err(|_| INVALID)?;
    if url.origin() != hub.origin()
        || !hub.username().is_empty()
        || hub.password().is_some()
        || hub.query().is_some()
        || hub.fragment().is_some()
    {
        return Err(INVALID);
    }
    // Public routes are relative to the gateway, not the configured API base path.
    let path = url
        .path()
        .strip_prefix(hub.path().trim_end_matches('/'))
        .ok_or(INVALID)?;
    if !matches!(url.scheme(), "http" | "https")
        || url.host().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
        || url.fragment().is_some()
        || !req.base_path.starts_with('/')
        || req.base_path.ends_with('/')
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
        path.strip_prefix(&req.base_path)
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
    let insecure = !local && url.scheme() == "http";
    if insecure && !discovery {
        return Err(INSECURE);
    }
    let mut client = Client::builder()
        .redirect(Policy::none())
        .connect_timeout(Duration::from_secs(10))
        .read_timeout(Duration::from_secs(90));
    if local {
        // Never forward loopback tunnel credentials via an operating system proxy.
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
    Ok(request)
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
pub async fn center_request(request: HubRequest) -> HubResult<HubResponse> {
    let response = prepare(request, false)?
        .send()
        .await
        .map_err(network_error)?;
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

#[derive(Default)]
pub struct HubStreams(Arc<Mutex<HashMap<u32, async_runtime::JoinHandle<()>>>>);

#[tauri::command]
pub fn center_stream_open(
    request: HubRequest,
    events: Channel<StreamEvent>,
    streams: State<'_, HubStreams>,
) -> HubResult<u32> {
    streams.open(request, events)
}

impl HubStreams {
    fn open(&self, request: HubRequest, events: Channel<StreamEvent>) -> HubResult<u32> {
        let request = prepare(request, true)?;
        let id = events.id();
        let active = self.0.clone();
        let mut handles = self.0.lock().unwrap();
        if handles.contains_key(&id) {
            return Err("Hub stream already open");
        }
        let handle = async_runtime::spawn(async move {
            let last = match pump(request, &events).await {
                Ok(()) => StreamEvent::End,
                Err(message) => StreamEvent::Error { message },
            };
            let _ = events.send(last);
            active.lock().unwrap().remove(&id);
        });
        handles.insert(id, handle);
        Ok(id)
    }

    fn close(&self, id: u32) {
        if let Some(handle) = self.0.lock().unwrap().remove(&id) {
            handle.abort();
        }
    }
}

#[tauri::command]
pub fn center_stream_close(id: u32, streams: State<'_, HubStreams>) {
    streams.close(id);
}

#[cfg(test)]
mod tests;
