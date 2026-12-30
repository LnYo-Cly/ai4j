package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Daemon-owned Hub sessions. Only the dedicated runtime vault holds credentials;
 * the atomic index contains redacted status and opaque references.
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
        private RemoteCenterSessionStore owner;
        private String tokenRef;
        private long expiresAtEpochMs;

        void invalidate() {
            if (owner != null) owner.removeIfCurrent(this);
        }

        boolean expired() {
            return expiresAtEpochMs > 0 && expiresAtEpochMs <= System.currentTimeMillis();
        }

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
            if (expiresAtEpochMs > 0) m.put("expiresAtEpochMs", expiresAtEpochMs);
            m.put("signedIn", Boolean.TRUE);
            m.put("authenticated", Boolean.TRUE);
            m.put("updatedAtEpochMs", Long.valueOf(updatedAtEpochMs));
            return m;
        }
    }

    private final ConcurrentHashMap<String, Session> sessionsByCenterId = new ConcurrentHashMap<String, Session>();

    private final Path index;
    private final RuntimeSecretVault vault;

    RemoteCenterSessionStore(Path stateDir) {
        // A separate vault avoids racing the Edge and runtime stores' read-modify-write cycles.
        Path dir = stateDir.resolve("hub-sessions");
        index = dir.resolve("sessions.json");
        vault = new RuntimeSecretVault(dir);
        if (!Files.isRegularFile(index)) return;
        ObjectNode records;
        try {
            records = CliJson.parseObject(Files.readAllBytes(index));
        } catch (IOException | IllegalArgumentException ignored) {
            return;
        }
        for (JsonNode record : records) {
            String id = trimToNull(record.path("centerId").asText(null));
            String url = normalizeUrl(record.path("baseUrl").asText(null));
            String tenant = trimToNull(record.path("tenantId").asText(null));
            String ref = record.path("tokenRef").asText(null);
            if (id == null || url == null || tenant == null || ref == null) continue;
            String credential = vault.getSecret(ref);
            if (credential == null) continue;
            Session restored = new Session(id, url, normalizeBasePath(record.path("basePath").asText(null)),
                    tenant, credential, record.path("principalId").asText(null), record.path("updatedAtEpochMs").asLong());
            restored.owner = this;
            restored.tokenRef = ref;
            restored.expiresAtEpochMs = record.path("expiresAtEpochMs").asLong();
            sessionsByCenterId.put(id, restored);
        }
        purgeExpired();
    }

    private void writeIndex(Map<String, Session> sessions) {
        Map<String, Object> records = new LinkedHashMap<>();
        for (Session current : sessions.values()) {
            Map<String, Object> row = current.toRedactedMap();
            row.put("tokenRef", current.tokenRef);
            records.put(current.centerId, row);
        }
        try {
            WorktreeBindingStore.writeAtomic(index, CliJson.toJson(records));
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot persist Hub session index", ex);
        }
    }

    private void forgetSecret(Session old) {
        if (old != null) {
            String key = old.tokenRef.substring(RuntimeSecretVault.REF_PREFIX.length(), old.tokenRef.lastIndexOf(':'));
            vault.removeRuntimeSecrets(key);
        }
    }

    synchronized Session put(String centerId, String baseUrl, String basePath, String tenantId,
                             String accessToken, String principalId, long expiresAtEpochMs) {
        String cid = trimToNull(centerId);
        String url = normalizeUrl(baseUrl);
        String token = trimToNull(accessToken);
        if (cid == null || url == null || token == null) {
            if (cid != null) remove(cid);
            return null;
        }
        String normalizedBasePath = normalizeBasePath(basePath);
        String tid = trimToNull(tenantId);
        if (tid == null) tid = "default";
        Session created = new Session(cid, url, normalizedBasePath, tid, token, trimToNull(principalId),
                System.currentTimeMillis());
        created.expiresAtEpochMs = expiresAtEpochMs;
        if (created.expired()) {
            remove(cid);
            return null;
        }
        created.owner = this;
        // Never overwrite the credential still referenced by a previous endpoint on disk.
        created.tokenRef = vault.putSecret(UUID.randomUUID().toString(), "token", token);
        Map<String, Session> next = new LinkedHashMap<>(sessionsByCenterId);
        Session old = next.put(cid, created);
        try {
            writeIndex(next);
        } catch (IllegalStateException ex) {
            forgetSecret(created);
            throw ex;
        }
        sessionsByCenterId.put(cid, created);
        forgetSecret(old);
        return created;
    }

    synchronized boolean remove(String centerId) {
        String cid = trimToNull(centerId);
        if (cid == null) return false;
        Session old = sessionsByCenterId.remove(cid);
        if (old == null) return false;
        try {
            writeIndex(sessionsByCenterId);
        } finally {
            forgetSecret(old);
        }
        return true;
    }

    private synchronized void removeIfCurrent(Session stale) {
        if (sessionsByCenterId.get(stale.centerId) == stale) remove(stale.centerId);
    }

    private void purgeExpired() {
        for (Session current : sessionsByCenterId.values()) {
            if (current.expired()) current.invalidate();
        }
    }

    synchronized void clear() {
        Map<String, Session> old = new LinkedHashMap<>(sessionsByCenterId);
        sessionsByCenterId.clear();
        try {
            writeIndex(sessionsByCenterId);
        } finally {
            for (Session current : old.values()) forgetSecret(current);
        }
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
        if (session.expired()) {
            session.invalidate();
            return null;
        }
        String expectedUrl = normalizeUrl(boundUrl);
        if (boundUrl != null && !session.getBaseUrl().equals(expectedUrl)) {
            return null;
        }
        String expectedTenant = trimToNull(boundTenantId);
        if (expectedTenant != null && !expectedTenant.equals(session.getTenantId())) {
            return null;
        }
        return session;
    }

    Map<String, Object> listRedactedStatus() {
        purgeExpired();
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
