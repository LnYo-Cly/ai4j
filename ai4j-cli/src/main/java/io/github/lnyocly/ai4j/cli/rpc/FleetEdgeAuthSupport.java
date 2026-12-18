package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Locale;

/**
 * Edge authentication recovery helpers: silent one-shot token renewal and immediate stop
 * classification for revoked devices/members ({@code DEVICE_REVOKED}, {@code MEMBER_NOT_ACTIVE}).
 */
final class FleetEdgeAuthSupport {

    interface TokenRefresher {
        /** Returns a fresh bearer token for the current expired/rotated token, or null if unavailable. */
        String refresh(String currentToken) throws Exception;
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
