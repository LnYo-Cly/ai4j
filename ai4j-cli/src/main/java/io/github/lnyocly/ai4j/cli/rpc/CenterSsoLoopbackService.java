package io.github.lnyocly.ai4j.cli.rpc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Ephemeral loopback ({@code 127.0.0.1:<port>}) callback receiver for Desktop system-browser SSO.
 *
 * <p>Opens a short-lived local HTTP callback server (5-minute TTL) so AI4J Desktop can launch the
 * OS default browser (reusing corporate Entra/Beyond certificates and cookies) and automatically
 * capture the single-use Hub {@code sso_*} exchange code without manual copy/paste.</p>
 */
final class CenterSsoLoopbackService {

    static final long DEFAULT_FLOW_TTL_MILLIS = 5L * 60L * 1000L;
    private static final int MAX_ACTIVE_FLOWS = 16;

    private final SecureRandom random = new SecureRandom();
    private final ConcurrentHashMap<String, LoopbackFlow> flows = new ConcurrentHashMap<String, LoopbackFlow>();
    private final ScheduledExecutorService cleanupExecutor;
    private final long flowTtlMillis;

    CenterSsoLoopbackService() {
        this(DEFAULT_FLOW_TTL_MILLIS);
    }

    CenterSsoLoopbackService(long flowTtlMillis) {
        this.flowTtlMillis = flowTtlMillis > 0L ? flowTtlMillis : DEFAULT_FLOW_TTL_MILLIS;
        this.cleanupExecutor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ai4j-center-sso-loopback-cleanup");
                t.setDaemon(true);
                return t;
            }
        });
    }

    Map<String, Object> startFlow(String centerUrl,
                                  String basePath,
                                  String tenantId,
                                  String providerId) throws IOException {
        purgeExpiredFlows();
        String normCenter = normalizeCenterUrl(centerUrl);
        String normBasePath = normalizeBasePath(basePath);
        String normTenant = trimToNull(tenantId);
        String normProvider = trimToNull(providerId);

        if (flows.size() >= MAX_ACTIVE_FLOWS) {
            closeOldestFlow();
        }

        final String flowId = "ssoflow_" + randomToken(18);
        final String state = randomToken(24);
        final long now = System.currentTimeMillis();
        final long expiresAt = now + flowTtlMillis;

        final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        final int port = server.getAddress().getPort();
        final String redirectUri = "http://127.0.0.1:" + port + "/callback";
        final LoopbackFlow flow = new LoopbackFlow(flowId, state, redirectUri, server, expiresAt);

        server.createContext("/callback", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                handleCallback(flow, exchange);
            }
        });
        server.setExecutor(null);
        server.start();
        flows.put(flowId, flow);

        cleanupExecutor.schedule(new Runnable() {
            @Override
            public void run() {
                expireFlow(flowId);
            }
        }, flowTtlMillis, TimeUnit.MILLISECONDS);

        boolean isProxy = normProvider != null && normProvider.toLowerCase(Locale.ROOT).contains("proxy");
        String endpoint = isProxy ? "/auth/proxy/session" : "/auth/oidc/authorize";
        StringBuilder url = new StringBuilder();
        url.append(normCenter).append(normBasePath).append(endpoint)
                .append("?client=desktop")
                .append("&redirectUri=").append(urlEncode(redirectUri))
                .append("&state=").append(urlEncode(state));
        if (normTenant != null) {
            url.append("&tenantId=").append(urlEncode(normTenant));
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("flowId", flowId);
        out.put("state", state);
        out.put("redirectUri", redirectUri);
        out.put("authorizeUrl", url.toString());
        out.put("expiresAtEpochMs", Long.valueOf(expiresAt));
        return out;
    }

    Map<String, Object> pollFlow(String flowId) {
        purgeExpiredFlows();
        String key = trimToNull(flowId);
        if (key == null) {
            throw new IllegalArgumentException("flowId is required");
        }
        LoopbackFlow flow = flows.get(key);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("flowId", key);
        if (flow == null) {
            out.put("status", "EXPIRED");
            return out;
        }
        if (System.currentTimeMillis() >= flow.expiresAtEpochMs && "PENDING".equals(flow.status)) {
            expireFlow(key);
            out.put("status", "EXPIRED");
            return out;
        }
        out.put("status", flow.status);
        out.put("redirectUri", flow.redirectUri);
        if (flow.ssoCode != null) {
            out.put("ssoCode", flow.ssoCode);
        }
        if (flow.error != null) {
            out.put("error", flow.error);
        }
        return out;
    }

    void closeAll() {
        for (LoopbackFlow flow : flows.values()) {
            flow.stopServerQuietly();
        }
        flows.clear();
        cleanupExecutor.shutdownNow();
    }

    private void handleCallback(final LoopbackFlow flow, HttpExchange exchange) throws IOException {
        try {
            Map<String, String> params = parseQuery(exchange.getRequestURI());
            String receivedState = trimToNull(params.get("state"));
            String error = trimToNull(params.get("error"));
            String code = trimToNull(params.get("code"));
            if (code == null) {
                code = trimToNull(params.get("sso_code"));
            }

            if (receivedState == null || !constantTimeEquals(flow.state, receivedState)) {
                flow.error = "SSO state mismatch";
                flow.status = "ERROR";
                writeHtml(exchange, 400, "SSO verification failed",
                        "State parameter did not match. Please restart sign-in from AI4J Desktop.");
                return;
            }
            if (error != null) {
                flow.error = error;
                flow.status = "ERROR";
                writeHtml(exchange, 400, "Sign-in cancelled or failed",
                        "Error: " + escapeHtml(error) + ". Return to AI4J Desktop to retry.");
                return;
            }
            if (code == null) {
                flow.error = "Missing one-time SSO exchange code";
                flow.status = "ERROR";
                writeHtml(exchange, 400, "Missing sign-in code",
                        "No exchange code was returned. You may paste the one-time code manually in AI4J Desktop.");
                return;
            }
            flow.ssoCode = code;
            flow.status = "COMPLETED";
            writeHtml(exchange, 200, "Signed in to AI4J Studio",
                    "Authentication succeeded. You can close this browser tab and return to AI4J Desktop.");
        } finally {
            cleanupExecutor.schedule(new Runnable() {
                @Override
                public void run() {
                    flow.stopServerQuietly();
                }
            }, 500L, TimeUnit.MILLISECONDS);
        }
    }

    private void expireFlow(String flowId) {
        LoopbackFlow flow = flows.get(flowId);
        if (flow == null) {
            return;
        }
        flow.stopServerQuietly();
        if (System.currentTimeMillis() >= flow.expiresAtEpochMs) {
            flows.remove(flowId, flow);
        }
    }

    private void purgeExpiredFlows() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, LoopbackFlow>> it = flows.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, LoopbackFlow> e = it.next();
            if (now >= e.getValue().expiresAtEpochMs) {
                e.getValue().stopServerQuietly();
                it.remove();
            }
        }
    }

    private void closeOldestFlow() {
        String oldestKey = null;
        long oldestExp = Long.MAX_VALUE;
        for (Map.Entry<String, LoopbackFlow> e : flows.entrySet()) {
            if (e.getValue().expiresAtEpochMs < oldestExp) {
                oldestExp = e.getValue().expiresAtEpochMs;
                oldestKey = e.getKey();
            }
        }
        if (oldestKey != null) {
            LoopbackFlow removed = flows.remove(oldestKey);
            if (removed != null) {
                removed.stopServerQuietly();
            }
        }
    }

    private String randomToken(int byteLen) {
        byte[] bytes = new byte[byteLen];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static void writeHtml(HttpExchange exchange, int status, String title, String message) throws IOException {
        String html = "<!doctype html><html><head><meta charset=\"utf-8\"><title>" + escapeHtml(title)
                + "</title><style>body{font-family:-apple-system,BlinkMacSystemFont,sans-serif;background:#f8fafc;"
                + "color:#0f172a;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;}"
                + ".card{background:#fff;border:1px solid #e2e8f0;border-radius:12px;padding:28px 32px;max-width:440px;"
                + "box-shadow:0 4px 20px rgba(15,23,42,.06);}h1{font-size:18px;margin:0 0 8px;}p{font-size:14px;"
                + "color:#475569;margin:0;line-height:1.5;}</style></head><body><div class=\"card\"><h1>"
                + escapeHtml(title) + "</h1><p>" + escapeHtml(message) + "</p></div></body></html>";
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    private static Map<String, String> parseQuery(URI uri) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (uri == null || uri.getRawQuery() == null) {
            return map;
        }
        for (String pair : uri.getRawQuery().split("&")) {
            int idx = pair.indexOf('=');
            String k = idx >= 0 ? urlDecode(pair.substring(0, idx)) : urlDecode(pair);
            String v = idx >= 0 ? urlDecode(pair.substring(idx + 1)) : "";
            if (!k.isEmpty()) {
                map.put(k, v);
            }
        }
        return map;
    }

    private static String normalizeCenterUrl(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            throw new IllegalArgumentException("centerUrl is required");
        }
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            throw new IllegalArgumentException("centerUrl must start with http:// or https://");
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String normalizeBasePath(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            return "/api/harness";
        }
        if (!trimmed.startsWith("/")) {
            trimmed = "/" + trimmed;
        }
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String urlDecode(String value) {
        try {
            return URLDecoder.decode(value == null ? "" : value, "UTF-8");
        } catch (UnsupportedEncodingException ex) {
            return value == null ? "" : value;
        }
    }

    private static String escapeHtml(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static final class LoopbackFlow {
        final String flowId;
        final String state;
        final String redirectUri;
        final HttpServer server;
        final long expiresAtEpochMs;
        volatile String status = "PENDING";
        volatile String ssoCode;
        volatile String error;
        volatile boolean stopped;

        LoopbackFlow(String flowId, String state, String redirectUri, HttpServer server, long expiresAtEpochMs) {
            this.flowId = flowId;
            this.state = state;
            this.redirectUri = redirectUri;
            this.server = server;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }

        void stopServerQuietly() {
            if (!stopped) {
                stopped = true;
                try {
                    server.stop(0);
                } catch (RuntimeException ignored) {
                    // Best-effort loopback socket shutdown.
                }
            }
        }
    }
}
