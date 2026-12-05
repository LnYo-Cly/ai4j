package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.Closeable;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Authorized HTTP route handler for {@code /api/hub/*} (routed after {@code /api} prefix stripping
 * and Bearer token authorization in {@link Ai4jHttpDaemonServer}).
 */
final class HarnessHubRoutes implements Closeable {

    static final String PATH_STATUS = "/hub/status";
    static final String PATH_START = "/hub/start";
    static final String PATH_STOP = "/hub/stop";

    static final class Response {
        final int status;
        final String statusText;
        final Map<String, Object> payload;

        Response(int status, String statusText, Map<String, Object> payload) {
            this.status = status;
            this.statusText = statusText;
            this.payload = payload;
        }
    }

    private final HarnessHubProcessManager manager;

    HarnessHubRoutes(Map<String, String> env,
                     Path workingDir,
                     HarnessHubProcessManager.LocalEdgeRegistrar localEdgeRegistrar) {
        this(new HarnessHubProcessManager(env, workingDir, localEdgeRegistrar));
    }

    HarnessHubRoutes(HarnessHubProcessManager manager) {
        if (manager == null) {
            throw new IllegalArgumentException("manager must not be null");
        }
        this.manager = manager;
    }

    HarnessHubProcessManager getManager() {
        return manager;
    }

    Response handleHttp(String method, String path, ObjectNode body) {
        String normalizedMethod = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        if (PATH_STATUS.equals(path)) {
            if (!"GET".equals(normalizedMethod)) {
                return error(405, "Method Not Allowed", "Method " + normalizedMethod + " not allowed for " + path);
            }
            return okStatus(manager.status());
        }
        if (PATH_START.equals(path)) {
            if (!"POST".equals(normalizedMethod)) {
                return error(405, "Method Not Allowed", "Method " + normalizedMethod + " not allowed for " + path);
            }
            return handleStart(body);
        }
        if (PATH_STOP.equals(path)) {
            if (!"POST".equals(normalizedMethod)) {
                return error(405, "Method Not Allowed", "Method " + normalizedMethod + " not allowed for " + path);
            }
            return okStatus(manager.stop());
        }
        return error(404, "Not Found", "Unknown hub route: " + normalizedMethod + " " + path);
    }

    private Response handleStart(ObjectNode body) {
        try {
            Integer port = readOptionalInt(body, "port");
            if (port != null && (port.intValue() < 1 || port.intValue() > 65535)) {
                return error(400, "Bad Request", "port must be between 1 and 65535");
            }
            String dataDir = readOptionalString(body, "dataDir");
            Boolean noUi = Boolean.valueOf(readBooleanOrDefault(body, "noUi", false));
            String jarPath = readOptionalString(body, "jarPath");
            Boolean autoRegister = Boolean.valueOf(readBooleanOrDefault(body, "autoRegisterLocalEdge", true));
            HarnessHubProcessManager.StartRequest req = new HarnessHubProcessManager.StartRequest(
                    port, dataDir, noUi, jarPath, autoRegister);
            return okStatus(manager.start(req));
        } catch (IllegalArgumentException ex) {
            return error(400, "Bad Request", ex.getMessage());
        }
    }

    private static Response okStatus(HarnessHubProcessManager.HubStatus status) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("ok", Boolean.TRUE);
        payload.putAll(status.toMap());
        return new Response(200, "OK", payload);
    }

    private static Response error(int status, String statusText, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("error", message == null ? statusText : message);
        return new Response(status, statusText, out);
    }

    private static String readOptionalString(ObjectNode node, String key) {
        if (node == null || !node.has(key) || node.get(key).isNull()) {
            return null;
        }
        String value = CliJson.getString(node, key);
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    private static Integer readOptionalInt(ObjectNode node, String key) {
        if (node == null || !node.has(key) || node.get(key).isNull()) {
            return null;
        }
        JsonNode child = node.get(key);
        if (child.isIntegralNumber()) {
            return Integer.valueOf(child.asInt());
        }
        if (child.isTextual()) {
            String raw = child.asText().trim();
            if (raw.isEmpty()) {
                return null;
            }
            try {
                return Integer.valueOf(Integer.parseInt(raw));
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid integer for " + key + ": " + raw);
            }
        }
        throw new IllegalArgumentException("Invalid integer for " + key);
    }

    private static boolean readBooleanOrDefault(ObjectNode node, String key, boolean defaultValue) {
        if (node == null || !node.has(key) || node.get(key).isNull()) {
            return defaultValue;
        }
        JsonNode child = node.get(key);
        if (child.isBoolean()) {
            return child.asBoolean();
        }
        if (child.isTextual()) {
            String text = child.asText().trim().toLowerCase(Locale.ROOT);
            if ("true".equals(text) || "1".equals(text) || "yes".equals(text)) {
                return true;
            }
            if ("false".equals(text) || "0".equals(text) || "no".equals(text)) {
                return false;
            }
        }
        return defaultValue;
    }

    @Override
    public void close() {
        manager.close();
    }
}
