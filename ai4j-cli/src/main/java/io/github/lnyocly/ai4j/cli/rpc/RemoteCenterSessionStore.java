package io.github.lnyocly.ai4j.cli.rpc;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory-only Hub session registry owned by the local daemon process.
 *
 * <p>Never serializes access tokens to disk, logs, or responses. Sessions are
 * pushed by the Desktop UI on sign-in and cleared on sign-out, HTTP trust
 * revocation, or profile removal.</p>
 */
final class RemoteCenterSessionStore {

    static final class Session {
        private final String centerId;
        private final String baseUrl;
        private final String basePath;
        private final String tenantId;
        private final String accessToken;
        private final String principalId;
        private final long updatedAtEpochMs;

        Session(String centerId,
                String baseUrl,
                String basePath,
                String tenantId,
                String accessToken,
                String principalId,
                long updatedAtEpochMs) {
            this.centerId = centerId;
            this.baseUrl = baseUrl;
            this.basePath = basePath;
            this.tenantId = tenantId;
            this.accessToken = accessToken;
            this.principalId = principalId;
            this.updatedAtEpochMs = updatedAtEpochMs;
        }

        String getCenterId() { return centerId; }
        String getBaseUrl() { return baseUrl; }
        String getBasePath() { return basePath; }
        String getTenantId() { return tenantId; }
        String getAccessToken() { return accessToken; }
        String getPrincipalId() { return principalId; }
        long getUpdatedAtEpochMs() { return updatedAtEpochMs; }

        Map<String, Object> toRedactedMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("centerId", centerId);
            m.put("baseUrl", baseUrl);
            m.put("basePath", basePath);
            m.put("tenantId", tenantId);
            if (principalId != null) m.put("principalId", principalId);
            m.put("authenticated", Boolean.TRUE);
            m.put("updatedAtEpochMs", Long.valueOf(updatedAtEpochMs));
            return m;
        }
    }

    private final ConcurrentHashMap<String, Session> sessionsByCenterId = new ConcurrentHashMap<String, Session>();

    Session put(String centerId,
                String baseUrl,
                String basePath,
                String tenantId,
                String accessToken,
                String principalId) {
        String cid = trimToNull(centerId);
        String url = normalizeUrl(baseUrl);
        String token = trimToNull(accessToken);
        if (cid == null || url == null || token == null) {
            if (cid != null) sessionsByCenterId.remove(cid);
            return null;
        }
        String normalizedBasePath = normalizeBasePath(basePath);
        String tid = trimToNull(tenantId);
        if (tid == null) tid = "default";
        Session created = new Session(cid, url, normalizedBasePath, tid, token, trimToNull(principalId),
                System.currentTimeMillis());
        sessionsByCenterId.put(cid, created);
        return created;
    }

    boolean remove(String centerId) {
        String cid = trimToNull(centerId);
        return cid != null && sessionsByCenterId.remove(cid) != null;
    }

    void clear() {
        sessionsByCenterId.clear();
    }

    /**
     * Resolves an active session strictly matching the bound center tuple.
     * Never falls back to another profile, URL, or tenant.
     */
    Session resolveForBinding(String centerId, String boundUrl, String boundTenantId) {
        String cid = trimToNull(centerId);
        if (cid == null) return null;
        Session session = sessionsByCenterId.get(cid);
        if (session == null) return null;
        String expectedUrl = normalizeUrl(boundUrl);
        if (expectedUrl != null && !expectedUrl.equalsIgnoreCase(session.getBaseUrl())) {
            return null;
        }
        String expectedTenant = trimToNull(boundTenantId);
        if (expectedTenant != null && !expectedTenant.equals(session.getTenantId())) {
            return null;
        }
        return session;
    }

    Map<String, Object> listRedactedStatus() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Session> entry : sessionsByCenterId.entrySet()) {
            out.put(entry.getKey(), entry.getValue().toRedactedMap());
        }
        return Collections.unmodifiableMap(out);
    }

    static String normalizeUrl(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) return null;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return null;
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String normalizeBasePath(String raw) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) return "/api/harness";
        if (!trimmed.startsWith("/")) trimmed = "/" + trimmed;
        while (trimmed.length() > 1 && trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
