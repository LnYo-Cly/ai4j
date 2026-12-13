package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.a2a.A2AClient;
import io.github.lnyocly.ai4j.agent.a2a.A2AJson;
import io.github.lnyocly.ai4j.agent.a2a.A2ASkill;
import io.github.lnyocly.ai4j.agent.a2a.AgentCard;
import io.github.lnyocly.ai4j.agent.a2a.TaskState;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.peer.A2aPayloadIntegrityGuard;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Outbound A2A 1.0 bridge for {@link HarnessRuntimeOrchestrator}, backed by {@code ai4j-a2a}'s
 * {@link A2AClient}.
 *
 * <p>Prefers A2A 1.0 discovery ({@code /.well-known/agent-card.json}) and JSON-RPC 2.0 streaming
 * ({@code SendStreamingMessage}) / blocking ({@code SendMessage}), while retaining transparent
 * fallback to legacy {@code /.well-known/agent.json} and {@code tasks/sendSubscribe} /
 * {@code tasks/send} endpoints.</p>
 */
final class A2aRuntimeBridge {

    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 5000;
    private static final int DEFAULT_READ_TIMEOUT_MS = 120000;

    interface StepRecorder {
        void record(String kind, String title, String detail);
    }

    private A2aRuntimeBridge() {
    }

    static A2AClient buildClient(Map<String, Object> runtime) {
        String token = safeTrim(runtime == null ? null : asString(runtime.get("token")));
        String apiKey = safeTrim(runtime == null ? null : asString(runtime.get("apiKey")));
        if (token != null) {
            return A2AClient.bearerToken(token, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
        }
        if (apiKey != null) {
            return new A2AClient(apiKey, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
        }
        return new A2AClient(DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
    }

    /**
     * Probes an A2A runtime entry using {@link A2AClient#discover(String)} and enriches the entry
     * with A2A 1.0 AgentCard metadata (protocol, version, capabilities, skills).
     */
    static void probe(Map<String, Object> entry) {
        if (entry == null) {
            return;
        }
        entry.put("icon", "a2a");
        String baseUrl = safeTrim(asString(entry.get("baseUrl")));
        if (baseUrl == null) {
            entry.put("health", "blocked");
            entry.put("probeMessage", "Missing A2A baseUrl");
            return;
        }
        try {
            A2AClient client = buildClient(entry);
            AgentCard card = client.discover(baseUrl);
            String agentName = card == null ? null : safeTrim(card.getName());
            String protocol = resolveProtocol(card);
            String version = card == null ? null : safeTrim(card.getVersion());
            List<Map<String, Object>> skills = extractSkills(card);
            List<String> capabilities = card != null && card.getCapabilities() != null
                    ? new ArrayList<String>(card.getCapabilities())
                    : Collections.<String>emptyList();

            entry.put("health", "ready");
            if (agentName != null) {
                entry.put("agentCardName", agentName);
            }
            entry.put("protocol", protocol);
            if (version != null) {
                entry.put("version", version);
            }
            if (card != null && safeTrim(card.getAgentUri()) != null) {
                entry.put("agentUri", card.getAgentUri().trim());
            }
            entry.put("capabilities", capabilities);
            entry.put("skills", skills);

            StringBuilder msg = new StringBuilder("A2A AgentCard discovered");
            if (agentName != null) {
                msg.append(": ").append(agentName);
            }
            msg.append(" (").append(protocol);
            if (!skills.isEmpty()) {
                msg.append(", ").append(skills.size()).append(" skills");
            }
            msg.append(")");
            entry.put("probeMessage", msg.toString());
        } catch (Exception ex) {
            entry.put("health", "blocked");
            entry.put("probeMessage", "A2A probe failed: " + safeErr(ex));
        }
    }

    /**
     * Invokes an outbound A2A peer. Tries A2A 1.0 SSE ({@code SendStreamingMessage}) first when
     * streaming is enabled, then A2A 1.0 blocking ({@code SendMessage}) via {@link A2AClient},
     * and finally falls back to legacy root JSON-RPC ({@code tasks/sendSubscribe} /
     * {@code tasks/send}) for older pre-1.0 servers.
     */
    static String invoke(Map<String, Object> runtime,
                         String promptText,
                         boolean stream,
                         StepRecorder stepRecorder) throws IOException {
        String baseUrl = safeTrim(runtime == null ? null : asString(runtime.get("baseUrl")));
        if (baseUrl == null) {
            throw new IllegalArgumentException("A2A runtime requires a `baseUrl`");
        }
        A2AClient client = buildClient(runtime);
        boolean streamEnabled = stream && !Boolean.FALSE.equals(runtime.get("stream"));
        boolean missingStandardEndpoint = false;

        if (streamEnabled) {
            try {
                return invokeStandardStreaming(client, baseUrl, promptText, stepRecorder);
            } catch (IOException ex) {
                if (isMissingStandardEndpoint(ex)) {
                    missingStandardEndpoint = true;
                } else if (!isUnsupportedMethodOrCapability(ex)) {
                    throw ex;
                }
            }
        }

        if (!missingStandardEndpoint) {
            try {
                return invokeStandardBlocking(client, baseUrl, promptText, stepRecorder);
            } catch (IOException ex) {
                if (isMissingStandardEndpoint(ex) || isUnsupportedMethodOrCapability(ex)) {
                    missingStandardEndpoint = true;
                } else {
                    throw ex;
                }
            }
        }

        // Legacy pre-1.0 fallback (only when peer lacks A2A 1.0 JSON-RPC support)
        return invokeLegacyRootJsonRpc(runtime, baseUrl, promptText, streamEnabled, stepRecorder);
    }

    /**
     * Sends exact frozen payload bytes with SHA-256 digest header and scoped Bearer token
     * to a single-expert A2A service endpoint (loopback {@code 127.0.0.1}, Hub {@code /peers/a2a/*},
     * or authenticated mesh tunnel).
     */
    static ObjectNode invokeFrozenExpertService(String serviceInvokeUrl,
                                                String scopedBearerToken,
                                                byte[] exactFrozenBytes,
                                                String expectedDigest,
                                                boolean meshActive) throws IOException {
        String url = safeTrim(serviceInvokeUrl);
        if (url == null) {
            throw new IllegalArgumentException("serviceInvokeUrl is required");
        }
        if (!isPermittedExpertEndpoint(url, meshActive)) {
            throw new IllegalArgumentException(
                    "DIRECT_A2A_EXPOSURE_FORBIDDEN: cross-machine A2A must route via Hub /peers/a2a/* or active mesh tunnel");
        }
        byte[] payload = exactFrozenBytes == null ? new byte[0] : exactFrozenBytes;
        if (!A2aPayloadIntegrityGuard.verifyPayloadDigest(payload, expectedDigest)) {
            throw new IllegalArgumentException(
                    A2aPayloadIntegrityGuard.ERROR_PAYLOAD_DIGEST_MISMATCH
                            + ": expectedDigest does not match frozen payload bytes");
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(DEFAULT_CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(DEFAULT_READ_TIMEOUT_MS);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty(InboundA2aServerManager.HEADER_PAYLOAD_DIGEST, expectedDigest);
            if (safeTrim(scopedBearerToken) != null) {
                conn.setRequestProperty("Authorization", "Bearer " + scopedBearerToken.trim());
            }
            conn.setDoOutput(true);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String resp = readUtf8(stream);
            if (code >= 400) {
                throw new IOException("HTTP " + code + " from " + url + ": " + clip(resp, 300));
            }
            ObjectNode parsed = CliJson.parseObject(resp);
            return parsed != null ? parsed : CliJson.newObject().put("raw", resp);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    static boolean isPermittedExpertEndpoint(String rawUrl, boolean meshActive) {
        try {
            URI uri = new URI(rawUrl);
            String host = uri.getHost();
            String path = uri.getPath() == null ? "" : uri.getPath();
            if (A2aPayloadIntegrityGuard.isLoopbackHost(host)) {
                return true;
            }
            if (path.contains("/peers/a2a/") || path.contains("/api/harness/a2a/")) {
                return true;
            }
            return meshActive && host != null && (host.startsWith("10.") || host.endsWith(".mesh") || host.endsWith(".easytier"));
        } catch (Exception ex) {
            return false;
        }
    }

    private static String invokeStandardBlocking(A2AClient client,
                                                 String baseUrl,
                                                 String promptText,
                                                 StepRecorder stepRecorder) throws IOException {
        ObjectNode result = client.sendTaskResponse(baseUrl, promptText, false);
        String response = extractStandardResultOrThrow(result);
        if (stepRecorder != null && response != null && !response.isEmpty()) {
            stepRecorder.record("a2a", "completed", clip(response, 140));
        }
        return response;
    }

    private static String extractStandardResultOrThrow(ObjectNode result) throws IOException {
        if (result == null) {
            return "";
        }
        ObjectNode task = A2AJson.objectField(result, "task");
        if (task != null) {
            throwIfTaskFailed(task);
            return extractTaskNodeText(task);
        }
        ObjectNode msg = A2AJson.objectField(result, "message");
        if (msg != null) {
            return extractPartsText(A2AJson.arrayField(msg, "parts"));
        }
        throwIfTaskFailed(result);
        return extractTaskNodeText(result);
    }

    private static void throwIfTaskFailed(ObjectNode taskLike) throws IOException {
        ObjectNode status = A2AJson.objectField(taskLike, "status");
        if (status == null) {
            return;
        }
        TaskState state = TaskState.fromValue(A2AJson.text(status, "state"));
        if (state != null && state.isFailure()) {
            String detail = extractStatusMessage(status);
            throw new IOException("A2A task " + state.getValue()
                    + (detail == null || detail.isEmpty() ? "" : (": " + detail)));
        }
    }

    private static boolean isMissingStandardEndpoint(IOException ex) {
        String msg = ex == null ? null : ex.getMessage();
        return msg != null && msg.contains("does not advertise an A2A 1.0 JSON-RPC endpoint");
    }

    private static boolean isUnsupportedMethodOrCapability(IOException ex) {
        if (isMissingStandardEndpoint(ex)) {
            return true;
        }
        String msg = ex == null ? null : ex.getMessage();
        if (msg == null) {
            return false;
        }
        String lower = msg.toLowerCase(Locale.ROOT);
        return msg.contains("-32601")
                || lower.contains("method not found")
                || msg.contains("HTTP 404")
                || msg.contains("HTTP 405")
                || msg.contains("HTTP 501");
    }

    private static String invokeStandardStreaming(A2AClient client,
                                                  String baseUrl,
                                                  String promptText,
                                                  final StepRecorder stepRecorder) throws IOException {
        final StringBuilder artifactText = new StringBuilder();
        final String[] lastSnapshot = new String[1];
        final AtomicLong lastEmitAt = new AtomicLong(0L);
        final String[] terminalFailure = new String[1];

        client.sendStreamingTask(baseUrl, promptText, new Consumer<ObjectNode>() {
            @Override
            public void accept(ObjectNode event) {
                if (event == null) {
                    return;
                }
                ObjectNode statusUpdate = A2AJson.objectField(event, "statusUpdate");
                if (statusUpdate != null) {
                    ObjectNode status = A2AJson.objectField(statusUpdate, "status");
                    String stateStr = status == null ? null : A2AJson.text(status, "state");
                    String detail = extractStatusMessage(status);
                    if (stepRecorder != null && stateStr != null) {
                        stepRecorder.record("a2a", "status:" + stateStr,
                                detail == null || detail.isEmpty() ? "A2A peer status update" : clip(detail, 140));
                    }
                    TaskState state = TaskState.fromValue(stateStr);
                    if (state != null && state.isFailure()) {
                        terminalFailure[0] = "A2A task " + state.getValue()
                                + (detail == null || detail.isEmpty() ? "" : (": " + detail));
                    } else if (detail != null && !detail.isEmpty()) {
                        lastSnapshot[0] = detail;
                    }
                }

                ObjectNode artifactUpdate = A2AJson.objectField(event, "artifactUpdate");
                if (artifactUpdate != null) {
                    ObjectNode artifact = A2AJson.objectField(artifactUpdate, "artifact");
                    String text = extractPartsText(artifact == null ? null : A2AJson.arrayField(artifact, "parts"));
                    if (!text.isEmpty()) {
                        boolean append = A2AJson.booleanValue(artifactUpdate, "append");
                        if (append) {
                            artifactText.append(text);
                        } else {
                            artifactText.setLength(0);
                            artifactText.append(text);
                            lastSnapshot[0] = text;
                        }
                        long now = System.currentTimeMillis();
                        if (stepRecorder != null && now - lastEmitAt.get() >= 350L) {
                            lastEmitAt.set(now);
                            String preview = artifactText.length() > 0 ? artifactText.toString() : lastSnapshot[0];
                            stepRecorder.record("a2a", "stream", clip(preview, 140));
                        }
                    }
                }

                ObjectNode task = A2AJson.objectField(event, "task");
                if (task != null) {
                    ObjectNode taskStatus = A2AJson.objectField(task, "status");
                    TaskState taskState = taskStatus == null ? null : TaskState.fromValue(A2AJson.text(taskStatus, "state"));
                    if (taskState != null && taskState.isFailure()) {
                        String detail = extractStatusMessage(taskStatus);
                        terminalFailure[0] = "A2A task " + taskState.getValue()
                                + (detail == null || detail.isEmpty() ? "" : (": " + detail));
                    } else {
                        String taskText = extractTaskNodeText(task);
                        if (!taskText.isEmpty()) {
                            lastSnapshot[0] = taskText;
                        }
                    }
                }

                ObjectNode msg = A2AJson.objectField(event, "message");
                if (msg != null) {
                    String msgText = extractPartsText(A2AJson.arrayField(msg, "parts"));
                    if (!msgText.isEmpty()) {
                        lastSnapshot[0] = msgText;
                    }
                }
            }
        });

        if (terminalFailure[0] != null) {
            throw new IOException(terminalFailure[0]);
        }
        if (artifactText.length() > 0) {
            return artifactText.toString();
        }
        return lastSnapshot[0] == null ? "" : lastSnapshot[0];
    }

    private static String invokeLegacyRootJsonRpc(Map<String, Object> runtime,
                                                  String baseUrl,
                                                  String promptText,
                                                  boolean stream,
                                                  StepRecorder stepRecorder) throws IOException {
        String token = safeTrim(runtime.get("token") == null ? null : String.valueOf(runtime.get("token")));
        String apiKey = safeTrim(runtime.get("apiKey") == null ? null : String.valueOf(runtime.get("apiKey")));
        String taskId = "a2a_" + UUID.randomUUID().toString().substring(0, 12);

        Map<String, Object> part = new LinkedHashMap<String, Object>();
        part.put("type", "text");
        part.put("text", promptText);

        Map<String, Object> message = new LinkedHashMap<String, Object>();
        message.put("role", "user");
        message.put("parts", Collections.singletonList(part));

        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put("id", taskId);
        params.put("message", message);

        if (stream && !Boolean.FALSE.equals(runtime.get("stream"))) {
            String streamed = tryLegacySse(baseUrl, token, apiKey, taskId, params, stepRecorder);
            if (streamed != null) {
                return streamed;
            }
        }

        Map<String, Object> rpc = new LinkedHashMap<String, Object>();
        rpc.put("jsonrpc", "2.0");
        rpc.put("id", taskId);
        rpc.put("method", "tasks/send");
        rpc.put("params", params);

        String bodyJson = CliJson.toJson(rpc);
        String raw;
        try {
            raw = postJson(baseUrl, token, apiKey, bodyJson);
        } catch (IOException ex) {
            if (isUnsupportedMethodOrCapability(ex) && !baseUrl.endsWith("/tasks/send")) {
                String trimmedBase = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
                raw = postJson(trimmedBase + "/tasks/send", token, apiKey, bodyJson);
            } else {
                throw ex;
            }
        }
        return extractLegacyResponseText(raw);
    }

    private static String tryLegacySse(String baseUrl,
                                       String token,
                                       String apiKey,
                                       String taskId,
                                       Map<String, Object> params,
                                       StepRecorder stepRecorder) throws IOException {
        HttpURLConnection conn = null;
        try {
            Map<String, Object> rpc = new LinkedHashMap<String, Object>();
            rpc.put("jsonrpc", "2.0");
            rpc.put("id", taskId);
            rpc.put("method", "tasks/sendSubscribe");
            rpc.put("params", params);

            conn = (HttpURLConnection) new URL(baseUrl).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(DEFAULT_CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("Accept", "text/event-stream, application/json");
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            applyLegacyAuth(conn, token, apiKey);
            conn.setDoOutput(true);
            byte[] bytes = CliJson.toJson(rpc).getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }

            int code = conn.getResponseCode();
            if (code == 404 || code == 405 || code == 501) {
                return null;
            }
            String contentType = conn.getContentType();
            boolean isSse = contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/event-stream");
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (code >= 400) {
                String errBody = readUtf8(in);
                throw new IOException("HTTP " + code + " from " + baseUrl + ": " + clip(errBody, 300));
            }
            if (in == null) {
                return null;
            }
            if (!isSse) {
                String body = readUtf8(in);
                if (body.contains("Method not found") || body.contains("-32601")) {
                    return null;
                }
                return extractLegacyResponseText(body);
            }

            StringBuilder collected = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String trimmed = line.trim();
                    if (!trimmed.startsWith("data:")) {
                        continue;
                    }
                    String data = trimmed.substring(5).trim();
                    if (data.isEmpty() || "[DONE]".equals(data)) {
                        continue;
                    }
                    ObjectNode ev = CliJson.parseObject(data);
                    if (ev == null) {
                        continue;
                    }
                    if (ev.has("error") && !ev.get("error").isNull()) {
                        String errText = ev.get("error").toString();
                        if (errText.contains("-32601") || errText.contains("Method not found")) {
                            return null;
                        }
                        throw new IOException("A2A SSE error: " + errText);
                    }
                    JsonNode result = ev.has("result") ? ev.get("result") : ev;
                    String state = result.path("status").path("state").asText(null);
                    if (state != null) {
                        if (stepRecorder != null) {
                            stepRecorder.record("a2a", "status:" + state, "A2A peer state: " + state);
                        }
                        TaskState parsedState = TaskState.fromValue(state);
                        if (parsedState != null && parsedState.isFailure()) {
                            String detail = extractLegacyChunkText(result);
                            throw new IOException("A2A task " + parsedState.getValue()
                                    + (detail == null || detail.isEmpty() ? "" : (": " + detail)));
                        }
                    }
                    String chunk = extractLegacyChunkText(result);
                    if (chunk != null && !chunk.isEmpty()) {
                        if (collected.length() > 0) {
                            collected.append('\n');
                        }
                        collected.append(chunk);
                        if (stepRecorder != null) {
                            stepRecorder.record("a2a", "stream", clip(collected.toString(), 4000));
                        }
                    }
                    if (result.path("final").asBoolean(false)) {
                        break;
                    }
                }
            }
            return collected.length() == 0 ? null : collected.toString();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String postJson(String url, String token, String apiKey, String jsonBody) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(DEFAULT_CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(DEFAULT_READ_TIMEOUT_MS);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            applyLegacyAuth(conn, token, apiKey);
            conn.setDoOutput(true);
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String resp = readUtf8(stream);
            if (code >= 400) {
                throw new IOException("HTTP " + code + " from " + url + ": " + clip(resp, 300));
            }
            return resp;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static void applyLegacyAuth(HttpURLConnection conn, String token, String apiKey) {
        if (token != null) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        } else if (apiKey != null) {
            conn.setRequestProperty("X-API-Key", apiKey);
        }
    }

    private static String resolveProtocol(AgentCard card) {
        if (card == null) {
            return "a2a/1.0";
        }
        String proto = safeTrim(card.getProtocol());
        if (proto != null) {
            return proto;
        }
        String ver = safeTrim(card.getProtocolVersion());
        if (ver != null) {
            return ver.startsWith("a2a/") ? ver : ("a2a/" + ver);
        }
        return "a2a/1.0";
    }

    private static List<Map<String, Object>> extractSkills(AgentCard card) {
        if (card == null || card.getSkills() == null || card.getSkills().isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (A2ASkill skill : card.getSkills()) {
            if (skill == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            if (safeTrim(skill.getId()) != null) {
                item.put("id", skill.getId().trim());
            }
            if (safeTrim(skill.getName()) != null) {
                item.put("name", skill.getName().trim());
            }
            if (safeTrim(skill.getDescription()) != null) {
                item.put("description", skill.getDescription().trim());
            }
            if (!item.isEmpty()) {
                out.add(item);
            }
        }
        return out;
    }

    private static String extractTaskNodeText(ObjectNode task) {
        ArrayNode artifacts = A2AJson.arrayField(task, "artifacts");
        if (artifacts != null && artifacts.size() > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < artifacts.size(); i++) {
                ObjectNode art = A2AJson.objectAt(artifacts, i);
                String t = extractPartsText(art == null ? null : A2AJson.arrayField(art, "parts"));
                if (!t.isEmpty()) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(t);
                }
            }
            if (sb.length() > 0) {
                return sb.toString();
            }
        }
        ObjectNode status = A2AJson.objectField(task, "status");
        return status == null ? "" : extractStatusMessage(status);
    }

    private static String extractStatusMessage(ObjectNode status) {
        if (status == null) {
            return "";
        }
        JsonNode msg = status.get("message");
        if (msg instanceof ObjectNode) {
            return extractPartsText(A2AJson.arrayField((ObjectNode) msg, "parts"));
        }
        return msg == null || msg.isNull() ? "" : msg.asText("");
    }

    private static String extractPartsText(ArrayNode parts) {
        if (parts == null || parts.size() == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            ObjectNode part = A2AJson.objectAt(parts, i);
            String text = part == null ? null : A2AJson.text(part, "text");
            if (text != null && !text.isEmpty()) {
                sb.append(text);
            }
        }
        return sb.toString();
    }

    private static String extractLegacyChunkText(JsonNode result) {
        if (result == null || result.isNull()) {
            return null;
        }
        if (result.has("delta") && result.get("delta").isTextual()) {
            return result.get("delta").asText();
        }
        StringBuilder sb = new StringBuilder();
        JsonNode singleArt = result.path("artifact").path("parts");
        if (singleArt.isArray()) {
            for (JsonNode p : singleArt) {
                if (p.has("text")) sb.append(p.get("text").asText());
            }
        }
        if (sb.length() > 0) return sb.toString();

        JsonNode statusParts = result.path("status").path("message").path("parts");
        if (statusParts.isArray()) {
            for (JsonNode p : statusParts) {
                if (p.has("text")) sb.append(p.get("text").asText());
            }
        }
        if (sb.length() > 0) return sb.toString();

        JsonNode artifacts = result.path("artifacts");
        if (artifacts.isArray()) {
            for (JsonNode art : artifacts) {
                JsonNode parts = art.path("parts");
                if (parts.isArray()) {
                    for (JsonNode p : parts) {
                        if (p.has("text")) sb.append(p.get("text").asText());
                    }
                }
            }
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    private static String extractLegacyResponseText(String raw) throws IOException {
        ObjectNode resp = CliJson.parseObject(raw);
        if (resp == null) {
            return raw;
        }
        if (resp.has("error") && !resp.get("error").isNull()) {
            throw new IOException("A2A RPC error: " + resp.get("error").toString());
        }
        JsonNode result = resp.path("result");
        String stateStr = result.path("status").path("state").asText(null);
        if (stateStr == null) {
            stateStr = result.path("task").path("status").path("state").asText(null);
        }
        TaskState state = TaskState.fromValue(stateStr);
        if (state != null && state.isFailure()) {
            String detail = extractLegacyChunkText(result);
            throw new IOException("A2A task " + state.getValue()
                    + (detail == null || detail.isEmpty() ? "" : (": " + detail)));
        }
        String text = extractLegacyChunkText(result);
        return text != null && !text.isEmpty() ? text : raw;
    }

    private static String readUtf8(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = stream.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
        } finally {
            try {
                stream.close();
            } catch (IOException ignored) {
            }
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String asString(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String safeTrim(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String safeErr(Throwable ex) {
        if (ex == null) return "unknown error";
        String m = ex.getMessage();
        return m == null || m.trim().isEmpty() ? ex.getClass().getSimpleName() : m.trim();
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }
}
