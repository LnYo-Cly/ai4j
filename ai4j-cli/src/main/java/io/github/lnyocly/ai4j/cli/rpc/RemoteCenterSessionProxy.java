package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Owner-only transport for restored Desktop sessions. Never accept a caller-supplied destination or auth header. */
final class RemoteCenterSessionProxy {
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).readTimeout(30, TimeUnit.SECONDS).build();
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    static HarnessCenterBindingRoutes.Response forward(RemoteCenterSessionStore store, ObjectNode input) {
        if (input == null) return failure(400, "INVALID_HUB_REQUEST");
        String tenant = input.path("tenantId").asText("").trim();
        String baseUrl = input.path("baseUrl").asText("");
        String basePath = input.path("basePath").asText("");
        RemoteCenterSessionStore.Session active = store.resolveForBinding(input.path("centerId").asText(), baseUrl, tenant);
        if (active == null || tenant.isEmpty() || !active.getBasePath().equals(basePath)) {
            return failure(401, "HUB_AUTH_REQUIRED");
        }
        String path = input.path("path").asText("");
        String method = input.path("method").asText("");
        if (!path.startsWith("/") || path.startsWith("//") || path.contains("#")
                || !method.matches("GET|POST|PUT|PATCH|DELETE")) return failure(400, "INVALID_HUB_REQUEST");
        String root = active.getBaseUrl() + active.getBasePath();
        HttpUrl base = HttpUrl.parse(root);
        HttpUrl target = HttpUrl.parse(root + path);
        if (base == null || target == null || !target.encodedPath().startsWith(base.encodedPath() + "/")) {
            return failure(400, "INVALID_HUB_REQUEST");
        }
        String relative = target.encodedPath().substring(base.encodedPath().length());
        if (relative.startsWith("/auth/") && !(relative.equals("/auth/me") || relative.equals("/auth/logout")
                || relative.startsWith("/auth/directory/"))) return failure(400, "INVALID_HUB_REQUEST");
        RequestBody payload = "GET".equals(method) ? null : RequestBody.create(JSON, input.path("body").asText(""));
        Request.Builder builder = new Request.Builder().url(target).method(method, payload)
                .header("Authorization", "Bearer " + active.getAccessToken())
                .header("X-Ai4j-Tenant-Id", active.getTenantId()).header("Accept", "application/json");
        if (input.hasNonNull("protocolVersion")) builder.header("X-Ai4j-Protocol-Version", input.path("protocolVersion").asText());
        String idem = input.path("idempotencyKey").asText("");
        if (!idem.isEmpty()) builder.header("Idempotency-Key", idem);
        try (Response reply = HTTP.newCall(builder.build()).execute()) {
            if (reply.code() == 401) active.invalidate();
            byte[] bytes = reply.body() == null ? new byte[0] : reply.body().bytes();
            String contentType = reply.header("Content-Type", "application/json");
            boolean binary = !contentType.contains("json") && !contentType.startsWith("text/");
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("status", reply.code());
            data.put("binary", binary);
            data.put("body", binary ? Base64.getEncoder().encodeToString(bytes) : new String(bytes, StandardCharsets.UTF_8));
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("content-type", contentType);
            for (String name : new String[]{"etag", "x-ai4j-artifact-sha256"}) {
                if (reply.header(name) != null) headers.put(name, reply.header(name));
            }
            data.put("headers", headers);
            return new HarnessCenterBindingRoutes.Response(200, "OK", data);
        } catch (IOException ex) {
            return failure(503, "CENTER_UNREACHABLE");
        }
    }

    private static HarnessCenterBindingRoutes.Response failure(int status, String code) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("errorCode", code);
        data.put("error", code);
        return new HarnessCenterBindingRoutes.Response(status, "Hub request failed", data);
    }
}
