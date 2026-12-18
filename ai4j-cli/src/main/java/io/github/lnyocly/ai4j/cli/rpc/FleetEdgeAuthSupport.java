package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * Edge authentication recovery helpers: silent one-shot token renewal and immediate stop
 * classification for revoked devices/members ({@code DEVICE_REVOKED}, {@code MEMBER_NOT_ACTIVE}).
 */
final class FleetEdgeAuthSupport {

    static final String ENV_TOKEN_FILE = "AI4J_FLEET_TOKEN_FILE";
    static final String ENV_REFRESH_URL = "AI4J_FLEET_REFRESH_URL";

    interface TokenRefresher {
        /** Returns a fresh bearer token for the current expired/rotated token, or null if unavailable. */
        String refresh(String currentToken) throws Exception;
    }

    /**
     * Production default token refresher: re-reads a rotated credential from a token file and/or
     * calls a configured token-refresh HTTP endpoint ({@code POST {refreshUrl}} with
     * {@code {"nodeId":..., "refreshToken":...}}). Returns {@code null} when no source yields a
     * fresh token so the caller can fail closed with {@link EdgeAuthRevokedException}.
     */
    static final class DefaultTokenRefresher implements TokenRefresher {
        private final String nodeId;
        private final Path tokenFile;
        private final String refreshUrl;

        DefaultTokenRefresher(String nodeId, Path tokenFile, String refreshUrl) {
            this.nodeId = trimToNull(nodeId);
            this.tokenFile = tokenFile == null ? null : tokenFile.toAbsolutePath().normalize();
            this.refreshUrl = trimToNull(refreshUrl);
        }

        @Override
        public String refresh(String currentToken) throws Exception {
            String fromFile = readRotatedTokenFromFile(currentToken);
            if (fromFile != null) {
                return fromFile;
            }
            if (refreshUrl != null) {
                return requestRefreshedToken(currentToken);
            }
            return null;
        }

        private String readRotatedTokenFromFile(String currentToken) {
            if (tokenFile == null || !Files.isRegularFile(tokenFile)) {
                return null;
            }
            try {
                String raw = new String(Files.readAllBytes(tokenFile), StandardCharsets.UTF_8).trim();
                if (raw.isEmpty()) {
                    return null;
                }
                String token = raw;
                if (raw.startsWith("{")) {
                    JsonNode parsed = CliJson.parseObjectOrNull(raw);
                    token = firstText(parsed, "token", "accessToken", "credentialToken", "fleetToken", "bearerToken");
                }
                if (token == null) {
                    return null;
                }
                String trimmed = token.trim();
                if (trimmed.isEmpty() || trimmed.equals(currentToken)) {
                    return null;
                }
                return trimmed;
            } catch (IOException | RuntimeException ignored) {
                return null;
            }
        }

        private String requestRefreshedToken(String currentToken) throws IOException {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(refreshUrl);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(10000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                if (currentToken != null && !currentToken.trim().isEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer " + currentToken.trim());
                }
                StringBuilder body = new StringBuilder("{");
                if (nodeId != null) {
                    body.append("\"nodeId\":\"").append(escapeJson(nodeId)).append("\",");
                }
                body.append("\"currentToken\":\"").append(escapeJson(currentToken == null ? "" : currentToken))
                        .append("\",\"refreshToken\":\"").append(escapeJson(currentToken == null ? "" : currentToken))
                        .append("\"}");
                byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload);
                }
                int status = conn.getResponseCode();
                InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
                String raw = readFully(in);
                if (status < 200 || status >= 300) {
                    throw new IOException("Edge token refresh failed with HTTP " + status
                            + (raw == null || raw.trim().isEmpty() ? "" : (": " + raw.trim())));
                }
                JsonNode parsed = CliJson.parseObjectOrNull(raw);
                String token = firstText(parsed, "token", "accessToken", "credentialToken", "fleetToken", "bearerToken");
                if (token == null || token.trim().isEmpty()) {
                    return null;
                }
                return token.trim();
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
    }

    static TokenRefresher defaultTokenRefresher(String nodeId, Path tokenFile, String refreshUrl) {
        Path resolvedFile = tokenFile;
        if (resolvedFile == null) {
            String envFile = trimToNull(System.getenv(ENV_TOKEN_FILE));
            if (envFile != null) {
                resolvedFile = Paths.get(envFile);
            }
        }
        String resolvedUrl = trimToNull(refreshUrl);
        if (resolvedUrl == null) {
            resolvedUrl = trimToNull(System.getenv(ENV_REFRESH_URL));
        }
        return new DefaultTokenRefresher(nodeId, resolvedFile, resolvedUrl);
    }

    private static String firstText(JsonNode parsed, String... keys) {
        if (parsed == null || !parsed.isObject()) {
            return null;
        }
        for (String key : keys) {
            JsonNode v = parsed.get(key);
            if (v != null && !v.isNull()) {
                String s = v.asText("").trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return null;
    }

    private static String readFully(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream is = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String escapeJson(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\');
            }
            if (c >= 0x20) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    static final class EdgeAuthRevokedException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String errorCode;

        EdgeAuthRevokedException(String errorCode, String message) {
            super(message == null || message.trim().isEmpty()
                    ? ("Edge credentials revoked: " + (errorCode == null ? "AUTH_REVOKED" : errorCode))
                    : message);
            this.errorCode = errorCode == null ? "AUTH_REVOKED" : errorCode;
        }

        String getErrorCode() {
            return errorCode;
        }
    }

    private FleetEdgeAuthSupport() {
    }

    static boolean isRevocationCode(String errorCode) {
        if (errorCode == null) return false;
        String u = errorCode.trim().toUpperCase(Locale.ROOT);
        return "MEMBER_NOT_ACTIVE".equals(u) || "AUTH_REVOKED".equals(u) || "AUTH_TOKEN_REVOKED".equals(u)
                || "DEVICE_REVOKED".equals(u) || "MEMBER_REVOKED_REINVITE_REQUIRED".equals(u)
                || "AUTH_FORBIDDEN".equals(u);
    }

    static boolean isTokenExpiredCode(String errorCode) {
        if (errorCode == null) return false;
        String u = errorCode.trim().toUpperCase(Locale.ROOT);
        return "TOKEN_EXPIRED".equals(u) || "AUTH_TOKEN_EXPIRED".equals(u) || "AUTH_UNAUTHENTICATED".equals(u);
    }

    static String errorCodeOf(JsonNode parsed) {
        if (parsed == null || !parsed.isObject()) return null;
        String[] keys = new String[] {"errorCode", "code", "error"};
        for (String key : keys) {
            JsonNode v = parsed.get(key);
            if (v != null && !v.isNull()) {
                String s = v.asText("").trim();
                if (!s.isEmpty()) return s;
            }
        }
        return null;
    }

    static boolean isRevocationFailure(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof EdgeAuthRevokedException) return true;
            String msg = cursor.getMessage();
            if (msg != null) {
                String u = msg.toUpperCase(Locale.ROOT);
                if (u.contains("MEMBER_NOT_ACTIVE") || u.contains("DEVICE_REVOKED")
                        || u.contains("AUTH_REVOKED") || u.contains("MEMBER_REVOKED")
                        || u.contains("AUTH_FORBIDDEN")) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    static EdgeAuthRevokedException toRevoked(Throwable ex) {
        if (ex instanceof EdgeAuthRevokedException) return (EdgeAuthRevokedException) ex;
        String code = "AUTH_REVOKED";
        String msg = ex == null ? null : ex.getMessage();
        if (msg != null) {
            String u = msg.toUpperCase(Locale.ROOT);
            if (u.contains("MEMBER_NOT_ACTIVE")) code = "MEMBER_NOT_ACTIVE";
            else if (u.contains("DEVICE_REVOKED")) code = "DEVICE_REVOKED";
        }
        return new EdgeAuthRevokedException(code, msg);
    }
}
