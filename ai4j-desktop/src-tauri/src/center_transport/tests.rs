use super::*;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::mpsc;
use tauri::ipc::InvokeResponseBody;

fn prepare(request: HubRequest, stream: bool) -> HubResult<RequestBuilder> {
    super::prepare(request, stream, &HashSet::new()).map(|(builder, _)| builder)
}

fn get(url: &str) -> HubRequest {
    HubRequest {
        url: url.into(),
        profile_id: None,
        hub_url: Url::parse(url).unwrap().origin().ascii_serialization(),
        base_path: "/api/harness".into(),
        method: "GET".into(),
        headers: HashMap::new(),
        body: None,
    }
}

#[test]
fn remote_plaintext_only_accepts_public_discovery() {
    for path in ["/api/auth/methods", "/api/harness/auth/methods"] {
        let url = format!("http://hub.example{path}");
        assert!(prepare(get(&url), false).is_ok());
        for header in ["Authorization", "X-Ai4j-Tenant-Id", "Cookie"] {
            let mut request = get(&url);
            request.headers.insert(header.into(), "test".into());
            assert!(prepare(request, false).is_err());
        }
        assert!(prepare(get(&format!("{url}?ticket=unused")), false).is_err());
    }
    for origin in [
        "http://hub.example",
        "http://localhost.example",
        "http://192.168.1.1",
    ] {
        assert!(prepare(get(&format!("{origin}/api/harness/auth/me")), false).is_err());
        let mut login = get(&format!("{origin}/api/harness/auth/login"));
        login.method = "POST".into();
        login.body = Some("{}".into());
        assert_eq!(prepare(login, false).err(), Some(INSECURE));
        assert!(prepare(get(&format!("{origin}/api/harness/events/stream")), true).is_err());
    }
}

#[test]
fn http_trust_is_process_local_and_matches_the_full_endpoint_and_profile() {
    let state = HubStreams::default();
    let hub = "http://hub.example/gateway";
    let login = |origin: &str, base: &str, profile: Option<&str>| {
        let mut request = get(&format!("{origin}{base}/auth/login"));
        request.hub_url = origin.into();
        request.base_path = base.into();
        request.profile_id = profile.map(String::from);
        request.method = "POST".into();
        request.body = Some("{}".into());
        request
            .headers
            .insert("X-Ai4j-Tenant-Id".into(), "tenant".into());
        request
    };
    let valid = || login(hub, "/control", Some("one"));
    let allowed = |request| super::prepare(request, false, &state.0.lock().unwrap().grants).is_ok();
    assert!(!allowed(valid()));
    state
        .set_trust(
            "http://HUB.example:80/gateway/",
            "/control/",
            "one".into(),
            true,
        )
        .unwrap();
    assert!(allowed(valid()));
    assert!(prepare(valid(), false).is_err());
    for request in [
        login("http://other.example/gateway", "/control", Some("one")),
        login("http://hub.example:8888/gateway", "/control", Some("one")),
        login("http://hub.example/other", "/control", Some("one")),
        login(hub, "/other", Some("one")),
        login(hub, "/control", Some("two")),
        login(hub, "/control", None),
    ] {
        assert!(!allowed(request));
    }
    let mut forged = valid();
    forged.url = "http://hub.example/other/control/auth/login".into();
    assert!(!allowed(forged));
    state
        .set_trust(hub, "/control", "one".into(), false)
        .unwrap();
    assert!(!allowed(valid()));
}

#[test]
fn trust_requires_a_separate_command_and_a_valid_remote_profile() {
    let state = HubStreams::default();
    let hub = "http://hub.example";
    let mut payload = serde_json::json!({"hubUrl": hub, "url":"http://hub.example/api/harness/auth/me", "basePath":"/api/harness", "method":"GET", "headers":{}});
    assert!(serde_json::from_value::<HubRequest>(payload.clone())
        .unwrap()
        .profile_id
        .is_none());
    payload["trusted"] = true.into();
    assert!(serde_json::from_value::<HubRequest>(payload).is_err());
    for (url, base, id) in [
        (hub, "/api", " "),
        (hub, "/../api", "one"),
        ("http://user@hub.example", "/api", "one"),
        ("http://hub.example/?q", "/api", "one"),
        ("https://hub.example", "/api", "one"),
        ("http://localhost", "/api", "one"),
    ] {
        assert!(state.set_trust(url, base, id.into(), true).is_err());
    }
}

#[test]
fn revocation_aborts_only_matching_streams_and_blocks_reconnect() {
    let state = HubStreams::default();
    let hub = "http://hub.example";
    let base = "/api/harness";
    let request = |id: &str| {
        let mut req = get("http://hub.example/api/harness/events/stream");
        req.profile_id = Some(id.into());
        req.headers
            .insert("Authorization".into(), "Bearer fixture".into());
        req
    };
    let (tx, rx) = mpsc::channel();
    let register = |profile: &'static str| {
        state.set_trust(hub, base, profile.into(), true).unwrap();
        let tx = tx.clone();
        let events = Channel::new(move |message| {
            if let InvokeResponseBody::Json(json) = message {
                tx.send((profile, json)).unwrap();
            }
            Ok(())
        });
        let id = events.id();
        let mut registry = state.0.lock().unwrap();
        let (_, scope) = super::prepare(request(profile), true, &registry.grants).unwrap();
        let handle = async_runtime::spawn(std::future::pending::<()>());
        registry.streams.insert(
            id,
            ActiveStream {
                events,
                handle,
                scope,
            },
        );
        id
    };
    let first = register("one");
    let second = register("two");
    state.set_trust(hub, base, "one".into(), false).unwrap();
    let (profile, json) = rx.recv_timeout(Duration::from_secs(3)).unwrap();
    assert_eq!(profile, "one");
    assert!(json.contains(INSECURE));
    assert!(!state.0.lock().unwrap().streams.contains_key(&first));
    assert!(state.0.lock().unwrap().streams.contains_key(&second));
    assert_eq!(
        state.open(request("one"), Channel::new(|_| Ok(()))).err(),
        Some(INSECURE)
    );
    state.clear_http_trust();
    assert_eq!(rx.recv_timeout(Duration::from_secs(3)).unwrap().0, "two");
    assert!(state.0.lock().unwrap().streams.is_empty());
    assert!(state.0.lock().unwrap().grants.is_empty());
}

#[test]
fn gateway_routes_stay_within_the_selected_profile() {
    let at_gateway = |url: &str| {
        let mut request = get(url);
        request.hub_url = "https://hub.example/gateway".into();
        request
    };
    for path in [
        "/api/auth/methods",
        "/api/public/harness/board",
        "/api/harness/auth/methods",
        "/api/harness/projects",
    ] {
        assert!(prepare(
            at_gateway(&format!("https://hub.example/gateway{path}")),
            false
        )
        .is_ok());
    }
    for url in [
        "https://other.example/gateway/api/harness/projects",
        "https://hub.example:8443/gateway/api/harness/projects",
        "https://hub.example/gateway2/api/auth/methods",
        "https://hub.example/api/auth/methods",
    ] {
        assert!(prepare(at_gateway(url), false).is_err());
    }
    let mut plain = get("http://hub.example/gateway/api/auth/methods");
    plain.hub_url = "http://hub.example/gateway".into();
    assert!(prepare(plain, false).is_ok());
}

#[test]
fn only_hub_routes_and_headers_are_forwarded() {
    for origin in [
        "https://hub.example",
        "http://localhost:1234",
        "http://[::1]",
        "http://127.0.0.1",
    ] {
        let mut request = get(&format!("{origin}/control/projects?tenantId=t"));
        request.base_path = "/control".into();
        assert!(prepare(request, false).is_ok());
    }
    for url in [
        "file:///api/harness/tasks",
        "https://user:pass@hub.example/api/harness/tasks",
        "https://hub.example/api/harness/other",
        "https://hub.example/actuator/env",
    ] {
        assert!(prepare(get(url), false).is_err());
    }
    let mut request = get("https://hub.example/api/harness/tasks");
    request
        .headers
        .insert("Host".into(), "other.example".into());
    assert!(prepare(request, false).is_err());
}

fn receive(stream: &TcpStream) -> (String, Vec<u8>) {
    stream
        .set_read_timeout(Some(Duration::from_secs(5)))
        .unwrap();
    let mut reader = BufReader::new(stream);
    let mut headers = String::new();
    while !headers.ends_with("\r\n\r\n") {
        assert_ne!(reader.read_line(&mut headers).unwrap(), 0);
    }
    let headers = headers.to_lowercase();
    let length = headers
        .lines()
        .find_map(|line| line.strip_prefix("content-length: "))
        .unwrap_or("0")
        .parse()
        .unwrap();
    let mut body = vec![0; length];
    reader.read_exact(&mut body).unwrap();
    (headers, body)
}

#[test]
fn loopback_preserves_json_status_and_does_not_follow_redirects() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let mut request = get(&format!(
        "http://{}/api/harness/dispatch",
        listener.local_addr().unwrap()
    ));
    request.method = "POST".into();
    request.body = Some("{}".into());
    for (name, value) in [
        ("Authorization", "Bearer test"),
        ("X-Ai4j-Tenant-Id", "demo"),
        ("Idempotency-Key", "unique"),
        ("Content-Type", "application/json"),
    ] {
        request.headers.insert(name.into(), value.into());
    }
    let server = std::thread::spawn(move || {
        let (mut stream, _) = listener.accept().unwrap();
        let (headers, body) = receive(&stream);
        assert!(headers.starts_with("post /api/harness/dispatch "));
        assert!(headers.contains("authorization: bearer test"));
        assert!(headers.contains("x-ai4j-tenant-id: demo"));
        assert!(headers.contains("idempotency-key: unique"));
        assert_eq!(body, b"{}");
        stream.write_all(b"HTTP/1.1 307 Temporary Redirect\r\nLocation: /elsewhere\r\nContent-Length: 2\r\n\r\n{}").unwrap();
    });
    let reply = async_runtime::block_on(execute(request, &HubStreams::default())).unwrap();
    server.join().unwrap();
    assert_eq!(reply.status, 307);
    assert_eq!(reply.body, "{}");
}

#[test]
fn event_stream_delivers_before_eof_and_cancel_closes_the_socket() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let mut request = get(&format!(
        "http://{}/api/harness/events/stream?afterSeq=4",
        listener.local_addr().unwrap()
    ));
    request
        .headers
        .insert("Accept".into(), "text/event-stream".into());
    request.headers.insert("Last-Event-ID".into(), "4".into());
    request
        .headers
        .insert("X-Ai4j-Project-Id".into(), "project".into());
    let server = std::thread::spawn(move || {
        let (mut stream, _) = listener.accept().unwrap();
        let (headers, _) = receive(&stream);
        assert!(headers.contains("last-event-id: 4"));
        assert!(headers.contains("x-ai4j-project-id: project"));
        stream
            .write_all(b"HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\ndata: test\n\n")
            .unwrap();
        assert_eq!(stream.read(&mut [0]).unwrap(), 0);
    });
    let (tx, rx) = mpsc::channel();
    let events = Channel::new(move |message| {
        if let InvokeResponseBody::Json(json) = message {
            tx.send(serde_json::from_str::<serde_json::Value>(&json).unwrap())
                .unwrap();
        }
        Ok(())
    });
    let streams = HubStreams::default();
    let id = streams.open(request, events).unwrap();
    let next = || rx.recv_timeout(Duration::from_secs(5)).unwrap();
    assert_eq!(next()["status"], 200);
    assert_eq!(next()["type"], "chunk");
    streams.close(id);
    server.join().unwrap();
}

#[test]
fn binary_artifact_keeps_non_utf8_bytes_and_download_headers() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let request = get(&format!(
        "http://{}/api/harness/artifacts/item/content",
        listener.local_addr().unwrap()
    ));
    let server = std::thread::spawn(move || {
        let (mut stream, _) = listener.accept().unwrap();
        receive(&stream);
        stream.write_all(b"HTTP/1.1 200 OK\r\nETag: v1\r\nContent-Type: image/png\r\nContent-Length: 3\r\n\r\n\x00\xff\x80").unwrap();
    });
    let response = async_runtime::block_on(execute(request, &HubStreams::default())).unwrap();
    server.join().unwrap();
    assert!(response.binary);
    assert_eq!(response.body, "AP+A");
    assert_eq!(response.headers["etag"], "v1");
    assert_eq!(response.headers["content-type"], "image/png");
}

#[test]
#[ignore = "requires a reachable Hub public discovery endpoint"]
fn live_discovery() {
    let origin = std::env::var("AI4J_TEST_HUB_ORIGIN").unwrap();
    let request = get(&format!("{origin}/api/auth/methods"));
    let response = async_runtime::block_on(execute(request, &HubStreams::default())).unwrap();
    assert_eq!(response.status, 200);
    let body: serde_json::Value = serde_json::from_str(&response.body).unwrap();
    assert!(!body["methods"].as_array().unwrap().is_empty());
}
