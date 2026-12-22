package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Validation, loopback enforcement, secret scrubbing, and JSON parsing helpers shared by the
 * controlled {@code da session preview-bridge} proxy.
 */
final class DaSessionBridgeSupport {

    private static final Pattern SESSION_ID_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$");
    private static final Pattern BIND_PATTERN =
            Pattern.compile("^(\\[[0-9A-Fa-f:.]+\\]|[A-Za-z0-9._-]+):(\\d{1,5})$");
    private static final int MAX_HANDSHAKE_BYTES = 64 * 1024;
    private static final int MAX_HTTP_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_META_BYTES = 1024 * 1024;

    static final class BridgeHandshake {
        final String baseUrl;
        final String token;
        /** Loopback WebSocket endpoint announced by the bridge, or {@code null} when absent. */
        final String wsUrl;

        BridgeHandshake(String baseUrl, String token) {
            this(baseUrl, token, null);
        }

        BridgeHandshake(String baseUrl, String token, String wsUrl) {
            this.baseUrl = baseUrl;
            this.token = token;
            this.wsUrl = wsUrl;
        }
    }

    private DaSessionBridgeSupport() {
    }

    static String validateSessionId(String raw) {
        if (raw == null || raw.isEmpty() || !raw.equals(raw.trim())
                || raw.startsWith("-") || !SESSION_ID_PATTERN.matcher(raw).matches()) {
            throw new DaSessionException(400, "INVALID_SESSION_ID",
                    "Invalid session_id: only [A-Za-z0-9][A-Za-z0-9._-]{0,127} is allowed");
        }
        return raw;
    }

    static boolean isValidSessionId(String raw) {
        return raw != null && !raw.isEmpty() && raw.equals(raw.trim())
                && !raw.startsWith("-") && SESSION_ID_PATTERN.matcher(raw).matches();
    }

    static String validateLoopbackBaseUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge endpoint is missing");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge endpoint is not a valid URL");
        }
        if (uri.getScheme() == null || !"http".equalsIgnoreCase(uri.getScheme())) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_NOT_LOOPBACK",
                    "preview-bridge endpoint must use plain http on a loopback host");
        }
        if (uri.getUserInfo() != null) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge endpoint must not contain user info");
        }
        String host = uri.getHost();
        if (host == null) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge endpoint is missing a host");
        }
        String normalizedHost = normalizeLoopbackHost(host);
        int port = uri.getPort();
        if (port <= 0 || port > 65535) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge endpoint must include an explicit port");
        }
        String path = uri.getRawPath();
        if (path != null && !path.isEmpty() && !"/".equals(path)) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge endpoint must not include a path prefix");
        }
        return "http://" + normalizedHost + ":" + port;
    }

    /**
     * Validates the {@code ws_url} announced by {@code da session preview-bridge}.
     *
     * <p>Only plain {@code ws} on a loopback host with an explicit port is accepted; user info,
     * query and fragment are rejected so a token can never be smuggled through the endpoint and
     * the connection can never be pointed at a non-loopback address.</p>
     */
    static String validateLoopbackWebSocketUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge websocket endpoint is missing");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge websocket endpoint is not a valid URL");
        }
        if (uri.getScheme() == null || !"ws".equalsIgnoreCase(uri.getScheme())) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_NOT_LOOPBACK",
                    "preview-bridge websocket endpoint must use plain ws on a loopback host");
        }
        if (uri.getUserInfo() != null) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge websocket endpoint must not contain user info");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge websocket endpoint must not contain a query or fragment");
        }
        String host = uri.getHost();
        if (host == null) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge websocket endpoint is missing a host");
        }
        String normalizedHost = normalizeLoopbackHost(host);
        int port = uri.getPort();
        if (port <= 0 || port > 65535) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge websocket endpoint must include an explicit port");
        }
        String path = uri.getRawPath();
        if (path == null || path.isEmpty() || !path.startsWith("/") || path.contains("..")) {
            throw new DaSessionException(502, "BRIDGE_ENDPOINT_INVALID",
                    "preview-bridge websocket endpoint must include an absolute path");
        }
        return "ws://" + normalizedHost + ":" + port + path;
    }

    static boolean isLoopbackHost(String host) {
        try {
            normalizeLoopbackHost(host);
            return true;
        } catch (DaSessionException ex) {
            return false;
        }
    }

    private static String normalizeLoopbackHost(String host) {
        String value = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        if ("127.0.0.1".equals(value) || "localhost".equals(value)) {
            return "127.0.0.1";
        }
        if ("::1".equals(value) || "0:0:0:0:0:0:0:1".equals(value)) {
            return "[::1]";
        }
        if (value.startsWith("127.")) {
            try {
                if (InetAddress.getByName(value).isLoopbackAddress()) {
                    return value;
                }
            } catch (Exception ignored) {
            }
        }
        throw new DaSessionException(502, "BRIDGE_ENDPOINT_NOT_LOOPBACK",
                "preview-bridge endpoint must use a loopback host (127.0.0.1)");
    }

    static Object sanitizeValue(Object value, String secretToken) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?>) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (isSecretKey(key)) {
                    out.put(key, "[REDACTED]");
                } else {
                    out.put(key, sanitizeValue(entry.getValue(), secretToken));
                }
            }
            return out;
        }
        if (value instanceof List<?>) {
            List<Object> out = new ArrayList<Object>();
            for (Object item : (List<?>) value) {
                out.add(sanitizeValue(item, secretToken));
            }
            return out;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value;
        }
        return scrubSecret(String.valueOf(value), secretToken);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> sanitizeMap(Map<String, Object> map, String secretToken) {
        if (map == null) {
            return new LinkedHashMap<String, Object>();
        }
        Object sanitized = sanitizeValue(map, secretToken);
        return sanitized instanceof Map<?, ?> ? (Map<String, Object>) sanitized : new LinkedHashMap<String, Object>();
    }

    private static boolean isSecretKey(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        return lower.contains("token") || lower.contains("secret") || lower.contains("password")
                || lower.contains("passwd") || lower.contains("authorization") || lower.contains("bearer")
                || lower.contains("cookie") || lower.contains("api_key") || lower.contains("api-key")
                || lower.contains("apikey");
    }

    static String scrubSecret(String text, String secret) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        if (secret == null || secret.length() < 4) {
            return text;
        }
        return text.replace(secret, "[REDACTED]");
    }

    static String firstText(JsonNode node, String... keys) {
        if (node == null) {
            return null;
        }
        for (String key : keys) {
            JsonNode value = node.get(key);
            if (value != null && !value.isNull() && value.isValueNode()) {
                String text = value.asText();
                if (text != null && !text.trim().isEmpty()) {
                    return text.trim();
                }
            }
        }
        return null;
    }

    static Boolean firstBoolean(JsonNode node, String... keys) {
        if (node == null) {
            return null;
        }
        for (String key : keys) {
            JsonNode value = node.get(key);
            if (value == null || value.isNull()) {
                continue;
            }
            if (value.isBoolean()) {
                return Boolean.valueOf(value.asBoolean());
            }
            if (value.isTextual()) {
                String text = value.asText().trim().toLowerCase(Locale.ROOT);
                if ("true".equals(text) || "1".equals(text) || "yes".equals(text)) {
                    return Boolean.TRUE;
                }
                if ("false".equals(text) || "0".equals(text) || "no".equals(text)) {
                    return Boolean.FALSE;
                }
            }
            if (value.isNumber()) {
                return Boolean.valueOf(value.asInt() != 0);
            }
        }
        return null;
    }

    static Integer firstInt(JsonNode node, String... keys) {
        if (node == null) {
            return null;
        }
        for (String key : keys) {
            JsonNode value = node.get(key);
            if (value == null || value.isNull()) {
                continue;
            }
            if (value.isIntegralNumber()) {
                return Integer.valueOf(value.asInt());
            }
            if (value.isTextual()) {
                try {
                    return Integer.valueOf(Integer.parseInt(value.asText().trim()));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return null;
    }

    static Boolean booleanField(Map<String, Object> map, String... keys) {
        if (map == null) {
            return null;
        }
        for (String key : keys) {
            Object value = map.get(key);
            if (value instanceof Boolean) {
                return (Boolean) value;
            }
            if (value instanceof Number) {
                return Boolean.valueOf(((Number) value).intValue() != 0);
            }
            if (value instanceof String) {
                String text = ((String) value).trim().toLowerCase(Locale.ROOT);
                if ("true".equals(text) || "1".equals(text) || "yes".equals(text)) {
                    return Boolean.TRUE;
                }
                if ("false".equals(text) || "0".equals(text) || "no".equals(text)) {
                    return Boolean.FALSE;
                }
            }
        }
        return null;
    }

    static String textField(Map<String, Object> map, String... keys) {
        if (map == null) {
            return null;
        }
        for (String key : keys) {
            Object value = map.get(key);
            if (value instanceof String && !((String) value).trim().isEmpty()) {
                return ((String) value).trim();
            }
        }
        return null;
    }

    static boolean isContainedRegularFile(Path ws, Path candidate) {
        if (candidate == null) {
            return false;
        }
        Path normalized = candidate.toAbsolutePath().normalize();
        if (!normalized.startsWith(ws)) {
            return false;
        }
        try {
            if (Files.exists(normalized)) {
                return normalized.toRealPath().startsWith(ws.toRealPath());
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    static ObjectNode readFirstJsonObject(Path dir, String[] names) {
        for (String name : names) {
            Path candidate = dir.resolve(name);
            if (!Files.isRegularFile(candidate)) {
                continue;
            }
            ObjectNode node = readJsonFile(candidate, MAX_META_BYTES);
            if (node != null) {
                return node;
            }
        }
        return null;
    }

    static ObjectNode readJsonFile(Path file, int maxBytes) {
        try {
            long size = Files.size(file);
            if (size <= 0L || size > maxBytes) {
                return null;
            }
            byte[] bytes = Files.readAllBytes(file);
            return CliJson.parseObjectOrNull(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            return null;
        }
    }

    static String readStreamUtf8(InputStream stream, int maxBytes) throws IOException {
        try (InputStream in = stream) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (total >= maxBytes) {
                    break;
                }
                int allowed = Math.min(n, maxBytes - total);
                baos.write(buf, 0, allowed);
                total += allowed;
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static BridgeHandshake tryParseHandshake(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        int start = text.indexOf('{');
        while (start >= 0) {
            int end = findMatchingBrace(text, start);
            if (end < 0) {
                return null;
            }
            ObjectNode node = CliJson.parseObjectOrNull(text.substring(start, end + 1));
            if (node != null) {
                BridgeHandshake handshake = parseHandshakeNode(node);
                if (handshake != null) {
                    return handshake;
                }
            }
            start = text.indexOf('{', end + 1);
        }
        return null;
    }

    static BridgeHandshake parseHandshakeNode(ObjectNode node) {
        if (node == null) {
            return null;
        }
        Integer protocolVersion = firstInt(node, "protocol_version", "protocolVersion");
        if (protocolVersion != null && protocolVersion.intValue() != 1) {
            throw new DaSessionException(502, "BRIDGE_PROTOCOL_UNSUPPORTED",
                    "preview-bridge protocol_version " + protocolVersion + " is not supported (expected 1)");
        }
        String url = firstText(node, "http_url", "httpUrl", "url", "base_url", "baseUrl",
                "bridge_url", "bridgeUrl", "endpoint");
        String token = firstText(node, "token", "bearer_token", "bearerToken", "auth_token", "authToken",
                "bridge_token", "bridgeToken");
        String wsUrl = firstText(node, "ws_url", "wsUrl", "websocket_url", "websocketUrl");
        if (url == null) {
            String bind = firstText(node, "bind", "bind_address", "bindAddress");
            if (bind != null && BIND_PATTERN.matcher(bind).matches()) {
                url = "http://" + bind;
            }
        }
        if (url == null) {
            Integer port = firstInt(node, "port", "bridge_port", "bridgePort");
            if (port != null) {
                String host = firstText(node, "host", "bridge_host", "bridgeHost");
                url = "http://" + (host == null ? "127.0.0.1" : host) + ":" + port.intValue();
            }
        }
        if (url == null || token == null) {
            return null;
        }
        String baseUrl = validateLoopbackBaseUrl(url);
        String validatedWsUrl = wsUrl == null ? null : validateLoopbackWebSocketUrl(wsUrl);
        return new BridgeHandshake(baseUrl, token, validatedWsUrl);
    }

    private static int findMatchingBrace(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    static Path normalizeWorkspace(Path workspacePath) {
        Path path = workspacePath == null ? java.nio.file.Paths.get(".") : workspacePath;
        path = path.toAbsolutePath().normalize();
        try {
            return path.toRealPath();
        } catch (IOException ignored) {
            return path;
        }
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    static String safeMessage(Throwable throwable) {
        if (throwable == null) {
            return "unknown error";
        }
        String message = throwable.getMessage();
        return message == null || message.trim().isEmpty()
                ? throwable.getClass().getSimpleName() : message.trim();
    }

    static int maxHandshakeBytes() {
        return MAX_HANDSHAKE_BYTES;
    }

    static int maxHttpResponseBytes() {
        return MAX_HTTP_RESPONSE_BYTES;
    }
}
