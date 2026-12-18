package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Persisted multi-center project binding registry & scoped isolation store (W08 / T12, T13).
 *
 * <p>Every binding, draft, cache bucket, and search index is strictly keyed by the normalized
 * 4-tuple {@code (centerId, tenantId, projectId, workspacePath)} so workspaces sharing the same
 * basename across Center A, Center B, and personal local mode never collide.</p>
 */
public final class CenterBindingRegistryStore {

    public static final String REGISTRY_FILENAME = "center-bindings.json";
    public static final String AUTHORITY_REMOTE_REQUIRED = "REMOTE_CENTER_REQUIRED";
    public static final String AUTHORITY_LOCAL_PERSONAL = "LOCAL_PERSONAL";
    public static final String ERROR_LOCAL_LEDGER_CHOICE_REQUIRED = "LOCAL_LEDGER_CHOICE_REQUIRED";
    public static final String ERROR_CENTER_UNREACHABLE = "CENTER_UNREACHABLE";
    public static final String RESOLUTION_KEEP_PERSONAL = "KEEP_PERSONAL";
    public static final String RESOLUTION_PICK_ANOTHER_DIR = "PICK_ANOTHER_DIR";
    public static final String RESOLUTION_MIGRATE_PLANNED = "MIGRATE_PLANNED";
    public static final List<String> LOCAL_LEDGER_CHOICES = Collections.unmodifiableList(Arrays.asList(
            RESOLUTION_KEEP_PERSONAL, RESOLUTION_PICK_ANOTHER_DIR, RESOLUTION_MIGRATE_PLANNED));

    public static final class CenterBindingRecord {
        private final String scopeKey, centerId, centerUrl, tenantId, projectId, workspacePath, canonicalWorkspacePath;
        private final String displayName, authority, localLedgerResolution, migrationStatus, repoFingerprint;
        private final List<String> allowedRepoRemotes;
        private final long createdAtEpochMs, updatedAtEpochMs;

        public CenterBindingRecord(String scopeKey, String centerId, String centerUrl, String tenantId, String projectId,
                                   String workspacePath, String canonicalWorkspacePath, String displayName, String authority,
                                   String localLedgerResolution, String migrationStatus, List<String> allowedRepoRemotes,
                                   String repoFingerprint, long createdAtEpochMs, long updatedAtEpochMs) {
            this.scopeKey = scopeKey; this.centerId = centerId; this.centerUrl = centerUrl;
            this.tenantId = tenantId; this.projectId = projectId; this.workspacePath = workspacePath;
            this.canonicalWorkspacePath = canonicalWorkspacePath; this.displayName = displayName; this.authority = authority;
            this.localLedgerResolution = localLedgerResolution; this.migrationStatus = migrationStatus;
            this.allowedRepoRemotes = allowedRepoRemotes == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<String>(allowedRepoRemotes));
            this.repoFingerprint = repoFingerprint; this.createdAtEpochMs = createdAtEpochMs; this.updatedAtEpochMs = updatedAtEpochMs;
        }

        public String getScopeKey() { return scopeKey; }
        public String getCenterId() { return centerId; }
        public String getCenterUrl() { return centerUrl; }
        public String getTenantId() { return tenantId; }
        public String getProjectId() { return projectId; }
        public String getWorkspacePath() { return workspacePath; }
        public String getCanonicalWorkspacePath() { return canonicalWorkspacePath; }
        public String getDisplayName() { return displayName; }
        public String getAuthority() { return authority; }
        public String getLocalLedgerResolution() { return localLedgerResolution; }
        public String getMigrationStatus() { return migrationStatus; }
        public List<String> getAllowedRepoRemotes() { return allowedRepoRemotes; }
        public String getRepoFingerprint() { return repoFingerprint; }
        public long getCreatedAtEpochMs() { return createdAtEpochMs; }
        public long getUpdatedAtEpochMs() { return updatedAtEpochMs; }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("scopeKey", scopeKey); m.put("centerId", centerId);
            if (centerUrl != null) m.put("centerUrl", centerUrl);
            m.put("tenantId", tenantId); m.put("projectId", projectId);
            m.put("workspacePath", workspacePath); m.put("canonicalWorkspacePath", canonicalWorkspacePath);
            if (displayName != null) m.put("displayName", displayName);
            m.put("authority", authority);
            if (localLedgerResolution != null) m.put("localLedgerResolution", localLedgerResolution);
            if (migrationStatus != null) m.put("migrationStatus", migrationStatus);
            m.put("allowedRepoRemotes", new ArrayList<String>(allowedRepoRemotes));
            if (repoFingerprint != null) m.put("repoFingerprint", repoFingerprint);
            m.put("createdAtEpochMs", Long.valueOf(createdAtEpochMs)); m.put("updatedAtEpochMs", Long.valueOf(updatedAtEpochMs));
            return m;
        }
    }

    public static final class CenterConnectivityState {
        private final String centerId, lastError;
        private final boolean reachable;
        private final long updatedAtEpochMs;
        public CenterConnectivityState(String centerId, boolean reachable, String lastError, long updatedAtEpochMs) {
            this.centerId = centerId; this.reachable = reachable; this.lastError = lastError; this.updatedAtEpochMs = updatedAtEpochMs;
        }
        public String getCenterId() { return centerId; }
        public boolean isReachable() { return reachable; }
        public String getLastError() { return lastError; }
        public long getUpdatedAtEpochMs() { return updatedAtEpochMs; }
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("centerId", centerId); m.put("reachable", Boolean.valueOf(reachable));
            if (lastError != null) m.put("lastError", lastError);
            m.put("updatedAtEpochMs", Long.valueOf(updatedAtEpochMs));
            return m;
        }
    }

    public static final class LocalLedgerChoiceRequiredException extends RuntimeException {
        private final String workspacePath;
        private final List<String> detectedMarkers;
        public LocalLedgerChoiceRequiredException(String workspacePath, List<String> detectedMarkers) {
            super("Workspace already contains a local personal ledger (" + detectedMarkers
                    + "); explicit choice required: KEEP_PERSONAL, PICK_ANOTHER_DIR, or MIGRATE_PLANNED");
            this.workspacePath = workspacePath;
            this.detectedMarkers = detectedMarkers == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<String>(detectedMarkers));
        }
        public String getWorkspacePath() { return workspacePath; }
        public List<String> getDetectedMarkers() { return detectedMarkers; }
    }

    public static final class CenterUnreachableException extends RuntimeException {
        private final String centerId, tenantId, projectId, workspacePath;
        public CenterUnreachableException(String centerId, String tenantId, String projectId, String workspacePath, String detail) {
            super(detail == null || detail.trim().isEmpty()
                    ? "Center '" + centerId + "' is unreachable; remote project will not fall back to local ledger" : detail);
            this.centerId = centerId; this.tenantId = tenantId; this.projectId = projectId; this.workspacePath = workspacePath;
        }
        public String getCenterId() { return centerId; }
        public String getTenantId() { return tenantId; }
        public String getProjectId() { return projectId; }
        public String getWorkspacePath() { return workspacePath; }
    }

    public static final class BindOutcome {
        public final boolean bound, localLedgerPreserved, migrationPlanned, requiresAlternatePath;
        public final String resolution;
        public final CenterBindingRecord binding;
        BindOutcome(boolean bound, boolean localLedgerPreserved, boolean migrationPlanned,
                    boolean requiresAlternatePath, String resolution, CenterBindingRecord binding) {
            this.bound = bound; this.localLedgerPreserved = localLedgerPreserved; this.migrationPlanned = migrationPlanned;
            this.requiresAlternatePath = requiresAlternatePath; this.resolution = resolution; this.binding = binding;
        }
    }

    private final Path registryFile;
    private final Object lock = new Object();
    private final Map<String, CenterBindingRecord> bindingsByScope = new LinkedHashMap<String, CenterBindingRecord>();
    private final Map<String, CenterConnectivityState> connectivityByCenter = new LinkedHashMap<String, CenterConnectivityState>();
    private final Map<String, Map<String, String>> draftsByScope = new LinkedHashMap<String, Map<String, String>>();
    private final Map<String, List<Map<String, Object>>> cacheByScope = new LinkedHashMap<String, List<Map<String, Object>>>();
    private long lastLoadedMtimeMs = -1L;

    public CenterBindingRegistryStore(Path stateDir) {
        Path base = stateDir == null
                ? MobileRemoteAccessService.resolveDefaultAi4jHome()
                : stateDir.toAbsolutePath().normalize();
        this.registryFile = base.resolve(REGISTRY_FILENAME).toAbsolutePath().normalize();
        reloadIfChangedLocked();
    }

    public Path getRegistryFile() { return registryFile; }

    public static String normalizeWorkspacePath(String rawPath) {
        String p = trimToNull(rawPath);
        if (p == null) return "";
        if (p.startsWith("\\\\?\\")) p = p.substring(4);
        p = p.replace('\\', '/');
        while (p.contains("//")) p = p.replace("//", "/");
        while (p.length() > 1 && p.endsWith("/") && !(p.length() == 3 && p.charAt(1) == ':')) {
            p = p.substring(0, p.length() - 1);
        }
        return (p.length() >= 2 && p.charAt(1) == ':' && Character.isLetter(p.charAt(0)))
                ? p.toLowerCase(Locale.ROOT) : p;
    }

    public static String buildScopeKey(String centerId, String tenantId, String projectId, String workspacePath) {
        String normPath = normalizeWorkspacePath(workspacePath);
        String c = trimToNull(centerId);
        String p = trimToNull(projectId);
        if (c == null || p == null) return "local::" + normPath;
        String t = trimToNull(tenantId);
        return "remote::" + c + "::" + (t == null ? "default" : t) + "::" + p + "::" + normPath;
    }

    public static List<String> detectLocalLedgerMarkers(Path workspacePath) {
        if (workspacePath == null) return Collections.emptyList();
        Path norm = workspacePath.toAbsolutePath().normalize();
        List<String> markers = new ArrayList<String>();
        if (Files.exists(norm.resolve(".harness"))) markers.add(".harness");
        if (Files.exists(norm.resolve(".ai4j"))) markers.add(".ai4j");
        return markers;
    }

    public static String normalizeLocalLedgerResolution(String raw) {
        String t = trimToNull(raw);
        if (t == null) return null;
        String upper = t.toUpperCase(Locale.ROOT).replace('-', '_');
        return LOCAL_LEDGER_CHOICES.contains(upper) ? upper : null;
    }

    public static boolean isAuthRevocationFailure(int httpStatus, String errorCode) {
        if (httpStatus == 401 || httpStatus == 403) return true;
        String code = trimToNull(errorCode);
        if (code == null) return false;
        String u = code.toUpperCase(Locale.ROOT);
        return "MEMBER_NOT_ACTIVE".equals(u) || "AUTH_REVOKED".equals(u) || "AUTH_TOKEN_REVOKED".equals(u)
                || "AUTH_FORBIDDEN".equals(u) || "AUTH_UNAUTHENTICATED".equals(u)
                || "DEVICE_REVOKED".equals(u) || "MEMBER_REVOKED_REINVITE_REQUIRED".equals(u);
    }

    public static boolean isPrivateRecord(Map<String, Object> record) {
        if (record == null) return false;
        if (isTruthy(record.get("private")) || isTruthy(record.get("privateSession"))) return true;
        if (isPrivateString(record.get("scope")) || isPrivateString(record.get("visibility"))) return true;
        String sk = trimToNull(asString(record.get("scopeKey")));
        if (sk != null) {
            String l = sk.toLowerCase(Locale.ROOT);
            if (l.startsWith("private:") || l.startsWith("personal:")
                    || l.startsWith("local-private:") || l.startsWith("local::")) {
                return true;
            }
        }
        Object metaObj = record.get("metadata");
        if (metaObj instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> meta = (Map<String, Object>) metaObj;
            if (isTruthy(meta.get("private")) || isTruthy(meta.get("privateSession"))
                    || isPrivateString(meta.get("visibility")) || isPrivateString(meta.get("scope"))
                    || isPrivateString(meta.get("sessionScope"))) {
                return true;
            }
        }
        return false;
    }

    public BindOutcome bindProject(String centerId, String centerUrl, String tenantId, String projectId,
                                   String workspacePath, String displayName, String localLedgerResolution,
                                   String alternateWorkspacePath, List<String> allowedRepoRemotes,
                                   String repoFingerprint) {
        String c = requireText(centerId, "centerId");
        String t = trimToNull(tenantId) == null ? "default" : tenantId.trim();
        String p = requireText(projectId, "projectId");
        String ws = requireText(workspacePath, "workspacePath");
        String resolution = normalizeLocalLedgerResolution(localLedgerResolution);
        if (trimToNull(localLedgerResolution) != null && resolution == null) {
            throw new IllegalArgumentException("localLedgerResolution must be KEEP_PERSONAL, PICK_ANOTHER_DIR, or MIGRATE_PLANNED");
        }

        synchronized (lock) {
            reloadIfChangedLocked();
            String targetWs = ws;
            String canonicalTarget = normalizeWorkspacePath(targetWs);
            String targetScopeKey = buildScopeKey(c, t, p, targetWs);
            CenterBindingRecord existingSameTuple = bindingsByScope.get(targetScopeKey);

            List<String> markers = detectLocalLedgerMarkers(Paths.get(targetWs));
            if (!markers.isEmpty() && existingSameTuple == null) {
                if (resolution == null) throw new LocalLedgerChoiceRequiredException(targetWs, markers);
                if (RESOLUTION_KEEP_PERSONAL.equals(resolution)) {
                    return new BindOutcome(false, true, false, false, resolution, null);
                }
                if (RESOLUTION_PICK_ANOTHER_DIR.equals(resolution)) {
                    String alt = trimToNull(alternateWorkspacePath);
                    if (alt == null) return new BindOutcome(false, true, false, true, resolution, null);
                    List<String> altMarkers = detectLocalLedgerMarkers(Paths.get(alt));
                    if (!altMarkers.isEmpty()) throw new LocalLedgerChoiceRequiredException(alt, altMarkers);
                    targetWs = alt;
                    canonicalTarget = normalizeWorkspacePath(targetWs);
                    targetScopeKey = buildScopeKey(c, t, p, targetWs);
                }
            }

            long now = System.currentTimeMillis();
            long createdAt = existingSameTuple == null ? now : existingSameTuple.getCreatedAtEpochMs();
            Path targetPath = Paths.get(targetWs);
            String effectiveName = trimToNull(displayName);
            if (effectiveName == null) {
                effectiveName = targetPath.getFileName() == null ? p : targetPath.getFileName().toString();
            }
            CenterBindingRecord record = new CenterBindingRecord(
                    targetScopeKey, c, trimToNull(centerUrl), t, p, targetWs, canonicalTarget, effectiveName,
                    AUTHORITY_REMOTE_REQUIRED, resolution, RESOLUTION_MIGRATE_PLANNED.equals(resolution) ? "PLANNED" : null,
                    allowedRepoRemotes, trimToNull(repoFingerprint), createdAt, now);
            bindingsByScope.put(targetScopeKey, record);
            if (!connectivityByCenter.containsKey(c)) {
                connectivityByCenter.put(c, new CenterConnectivityState(c, true, null, now));
            }
            saveLocked();
            if (Files.isDirectory(targetPath) && !RESOLUTION_MIGRATE_PLANNED.equals(resolution)) {
                new ProjectIsolationPolicyStore(targetPath).setRemoteCenterBinding(
                        new ProjectIsolationPolicyStore.RemoteCenterBindingRef(
                                c, t, p, trimToNull(centerUrl), AUTHORITY_REMOTE_REQUIRED));
            }
            return new BindOutcome(true, !markers.isEmpty(), RESOLUTION_MIGRATE_PLANNED.equals(resolution), false, resolution, record);
        }
    }

    public boolean unbindScope(String scopeKey) {
        String key = trimToNull(scopeKey);
        if (key == null) return false;
        synchronized (lock) {
            reloadIfChangedLocked();
            CenterBindingRecord removed = bindingsByScope.remove(key);
            if (removed == null) return false;
            cacheByScope.remove(key);
            draftsByScope.remove(key);
            saveLocked();
            Path ws = removed.getWorkspacePath() == null ? null : Paths.get(removed.getWorkspacePath());
            if (ws != null && Files.isDirectory(ws)) {
                ProjectIsolationPolicyStore policy = new ProjectIsolationPolicyStore(ws);
                if (Files.exists(policy.getPolicyFile())) policy.setRemoteCenterBinding(null);
            }
            return true;
        }
    }

    public List<CenterBindingRecord> listBindings(String centerIdFilter, String workspacePathFilter) {
        String cFilter = trimToNull(centerIdFilter);
        String wsNorm = trimToNull(workspacePathFilter) == null ? null : normalizeWorkspacePath(workspacePathFilter);
        synchronized (lock) {
            reloadIfChangedLocked();
            List<CenterBindingRecord> out = new ArrayList<CenterBindingRecord>();
            for (CenterBindingRecord rec : bindingsByScope.values()) {
                if (cFilter != null && !cFilter.equalsIgnoreCase(rec.getCenterId())) continue;
                if (wsNorm != null && !wsNorm.equals(rec.getCanonicalWorkspacePath())) continue;
                out.add(rec);
            }
            return out;
        }
    }

    public CenterBindingRecord findByScopeKey(String scopeKey) {
        String key = trimToNull(scopeKey);
        if (key == null) return null;
        synchronized (lock) { reloadIfChangedLocked(); return bindingsByScope.get(key); }
    }

    /** Updates only the persisted {@code migrationStatus} of an existing binding. */
    public boolean updateMigrationStatus(String scopeKey, String migrationStatus) {
        String key = trimToNull(scopeKey);
        if (key == null) return false;
        synchronized (lock) {
            reloadIfChangedLocked();
            CenterBindingRecord existing = bindingsByScope.get(key);
            if (existing == null) return false;
            long now = System.currentTimeMillis();
            CenterBindingRecord updated = new CenterBindingRecord(
                    existing.getScopeKey(), existing.getCenterId(), existing.getCenterUrl(),
                    existing.getTenantId(), existing.getProjectId(), existing.getWorkspacePath(),
                    existing.getCanonicalWorkspacePath(), existing.getDisplayName(), existing.getAuthority(),
                    existing.getLocalLedgerResolution(), trimToNull(migrationStatus),
                    existing.getAllowedRepoRemotes(), existing.getRepoFingerprint(),
                    existing.getCreatedAtEpochMs(), now);
            bindingsByScope.put(key, updated);
            saveLocked();
            return true;
        }
    }

    public CenterBindingRecord findByWorkspacePath(String workspacePath) {
        synchronized (lock) { reloadIfChangedLocked(); return findByWorkspacePathLocked(workspacePath); }
    }

    public CenterConnectivityState setCenterReachable(String centerId, boolean reachable, String errorMessage) {
        String c = requireText(centerId, "centerId");
        synchronized (lock) {
            reloadIfChangedLocked();
            CenterConnectivityState state = new CenterConnectivityState(
                    c, reachable, reachable ? null : trimToNull(errorMessage), System.currentTimeMillis());
            connectivityByCenter.put(c, state);
            saveLocked();
            return state;
        }
    }

    public boolean isCenterReachable(String centerId) {
        String c = trimToNull(centerId);
        if (c == null) return true;
        synchronized (lock) {
            reloadIfChangedLocked();
            CenterConnectivityState st = connectivityByCenter.get(c);
            return st == null || st.isReachable();
        }
    }

    public Map<String, CenterConnectivityState> listConnectivity() {
        synchronized (lock) {
            reloadIfChangedLocked();
            return new LinkedHashMap<String, CenterConnectivityState>(connectivityByCenter);
        }
    }

    public String assertAuthority(String scopeKey, String workspacePath) {
        synchronized (lock) {
            reloadIfChangedLocked();
            CenterBindingRecord rec = trimToNull(scopeKey) != null
                    ? bindingsByScope.get(scopeKey.trim())
                    : findByWorkspacePathLocked(workspacePath);
            if (rec == null && trimToNull(workspacePath) != null && (scopeKey == null || !scopeKey.startsWith("local::"))) {
                rec = findByWorkspacePathLocked(workspacePath);
            }
            if (rec == null) return AUTHORITY_LOCAL_PERSONAL;
            CenterConnectivityState st = connectivityByCenter.get(rec.getCenterId());
            if (st != null && !st.isReachable()) {
                throw new CenterUnreachableException(
                        rec.getCenterId(), rec.getTenantId(), rec.getProjectId(), rec.getWorkspacePath(), st.getLastError());
            }
            return AUTHORITY_REMOTE_REQUIRED;
        }
    }

    public void putDraft(String scopeKey, String draftKey, String content) {
        String sk = requireText(scopeKey, "scopeKey");
        String dk = trimToNull(draftKey) == null ? "default" : draftKey.trim();
        synchronized (lock) {
            assertAuthority(sk, null);
            Map<String, String> bucket = draftsByScope.get(sk);
            if (bucket == null) {
                bucket = new LinkedHashMap<String, String>();
                draftsByScope.put(sk, bucket);
            }
            bucket.put(dk, content == null ? "" : content);
        }
    }

    public Map<String, String> getDrafts(String scopeKey) {
        String sk = requireText(scopeKey, "scopeKey");
        synchronized (lock) {
            assertAuthority(sk, null);
            Map<String, String> bucket = draftsByScope.get(sk);
            return bucket == null ? Collections.<String, String>emptyMap() : new LinkedHashMap<String, String>(bucket);
        }
    }

    public int putCachedBodies(String scopeKey, List<Map<String, Object>> records) {
        String sk = requireText(scopeKey, "scopeKey");
        synchronized (lock) {
            assertAuthority(sk, null);
            List<Map<String, Object>> safe = new ArrayList<Map<String, Object>>();
            if (records != null) {
                for (Map<String, Object> rec : records) {
                    if (rec == null || (sk.startsWith("remote::") && isPrivateRecord(rec))) continue;
                    safe.add(new LinkedHashMap<String, Object>(rec));
                }
            }
            cacheByScope.put(sk, safe);
            return safe.size();
        }
    }

    public List<Map<String, Object>> getCachedBodies(String scopeKey) {
        String sk = requireText(scopeKey, "scopeKey");
        synchronized (lock) {
            assertAuthority(sk, null);
            List<Map<String, Object>> list = cacheByScope.get(sk);
            if (list == null) return Collections.emptyList();
            List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>(list.size());
            for (Map<String, Object> item : list) copy.add(new LinkedHashMap<String, Object>(item));
            return copy;
        }
    }

    public List<Map<String, Object>> searchScoped(String scopeKey, String query) {
        String sk = requireText(scopeKey, "scopeKey");
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        synchronized (lock) {
            assertAuthority(sk, null);
            List<Map<String, Object>> list = cacheByScope.get(sk);
            if (list == null || list.isEmpty()) return Collections.emptyList();
            List<Map<String, Object>> hits = new ArrayList<Map<String, Object>>();
            for (Map<String, Object> item : list) {
                if (sk.startsWith("remote::") && isPrivateRecord(item)) continue;
                if (q.isEmpty() || matchesQuery(item, q)) hits.add(new LinkedHashMap<String, Object>(item));
            }
            return hits;
        }
    }

    public Map<String, Object> purgeCacheForProject(String centerId, String tenantId, String projectId,
                                                    String scopeKey, int httpStatus, String errorCode, String reason) {
        synchronized (lock) {
            String targetPrefix = (trimToNull(centerId) != null && trimToNull(projectId) != null)
                    ? "remote::" + centerId.trim() + "::" + (trimToNull(tenantId) == null ? "default" : tenantId.trim())
                    + "::" + projectId.trim() + "::" : null;
            String exactScope = trimToNull(scopeKey);
            int purgedEntries = 0;
            List<String> purgedScopes = new ArrayList<String>();
            Iterator<Map.Entry<String, List<Map<String, Object>>>> it = cacheByScope.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, List<Map<String, Object>>> entry = it.next();
                String key = entry.getKey();
                if ((exactScope != null && exactScope.equals(key)) || (targetPrefix != null && key.startsWith(targetPrefix))) {
                    purgedEntries += entry.getValue() == null ? 0 : entry.getValue().size();
                    purgedScopes.add(key);
                    it.remove();
                }
            }
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("purged", Boolean.TRUE);
            result.put("purgedEntries", Integer.valueOf(purgedEntries));
            result.put("purgedScopes", purgedScopes);
            if (httpStatus > 0) result.put("httpStatus", Integer.valueOf(httpStatus));
            if (trimToNull(errorCode) != null) result.put("errorCode", errorCode.trim());
            if (trimToNull(reason) != null) result.put("reason", reason.trim());
            return result;
        }
    }

    private CenterBindingRecord findByWorkspacePathLocked(String workspacePath) {
        String norm = normalizeWorkspacePath(workspacePath);
        if (norm.isEmpty()) return null;
        for (CenterBindingRecord rec : bindingsByScope.values()) {
            if (norm.equals(rec.getCanonicalWorkspacePath())) return rec;
        }
        return null;
    }

    private void reloadIfChangedLocked() {
        if (!Files.isRegularFile(registryFile)) return;
        try {
            long mtime = Files.getLastModifiedTime(registryFile).toMillis();
            if (mtime == lastLoadedMtimeMs) return;
            ObjectNode root = CliJson.parseObject(Files.readAllBytes(registryFile));
            bindingsByScope.clear();
            connectivityByCenter.clear();
            if (root != null) {
                JsonNode bNode = root.get("bindings");
                if (bNode != null && bNode.isArray()) {
                    for (JsonNode item : bNode) {
                        CenterBindingRecord rec = parseBinding(item);
                        if (rec != null) bindingsByScope.put(rec.getScopeKey(), rec);
                    }
                }
                JsonNode cNode = root.get("connectivity");
                if (cNode != null && cNode.isArray()) {
                    for (JsonNode item : cNode) {
                        String cid = trimToNull(item.path("centerId").asText(null));
                        if (cid != null) {
                            connectivityByCenter.put(cid, new CenterConnectivityState(cid,
                                    item.path("reachable").asBoolean(true),
                                    trimToNull(item.path("lastError").asText(null)),
                                    item.path("updatedAtEpochMs").asLong(0L)));
                        }
                    }
                }
            }
            lastLoadedMtimeMs = mtime;
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void saveLocked() {
        try {
            Path parent = registryFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            List<Map<String, Object>> bList = new ArrayList<Map<String, Object>>();
            for (CenterBindingRecord rec : bindingsByScope.values()) bList.add(rec.toMap());
            List<Map<String, Object>> cList = new ArrayList<Map<String, Object>>();
            for (CenterConnectivityState st : connectivityByCenter.values()) cList.add(st.toMap());
            Map<String, Object> doc = new LinkedHashMap<String, Object>();
            doc.put("version", Integer.valueOf(1)); doc.put("bindings", bList); doc.put("connectivity", cList);
            Files.write(registryFile, CliJson.toPrettyJson(doc).getBytes(StandardCharsets.UTF_8));
            lastLoadedMtimeMs = Files.getLastModifiedTime(registryFile).toMillis();
        } catch (IOException ignored) { }
    }

    private static CenterBindingRecord parseBinding(JsonNode item) {
        if (item == null || !item.isObject()) return null;
        String cid = trimToNull(item.path("centerId").asText(null));
        String pid = trimToNull(item.path("projectId").asText(null));
        String ws = trimToNull(item.path("workspacePath").asText(null));
        if (cid == null || pid == null || ws == null) return null;
        String tid = trimToNull(item.path("tenantId").asText(null));
        if (tid == null) tid = "default";
        String sk = trimToNull(item.path("scopeKey").asText(null));
        if (sk == null) sk = buildScopeKey(cid, tid, pid, ws);
        List<String> remotes = new ArrayList<String>();
        JsonNode rNode = item.get("allowedRepoRemotes");
        if (rNode != null && rNode.isArray()) {
            for (JsonNode r : rNode) { String v = trimToNull(r.asText(null)); if (v != null) remotes.add(v); }
        }
        String auth = trimToNull(item.path("authority").asText(null));
        return new CenterBindingRecord(sk, cid, trimToNull(item.path("centerUrl").asText(null)), tid, pid, ws,
                normalizeWorkspacePath(ws), trimToNull(item.path("displayName").asText(null)),
                auth == null ? AUTHORITY_REMOTE_REQUIRED : auth, trimToNull(item.path("localLedgerResolution").asText(null)),
                trimToNull(item.path("migrationStatus").asText(null)), remotes, trimToNull(item.path("repoFingerprint").asText(null)),
                item.path("createdAtEpochMs").asLong(0L), item.path("updatedAtEpochMs").asLong(0L));
    }

    private static boolean matchesQuery(Map<String, Object> item, String q) {
        for (Object val : item.values()) {
            if (val != null && String.valueOf(val).toLowerCase(Locale.ROOT).contains(q)) return true;
        }
        return false;
    }

    private static boolean isTruthy(Object val) {
        return (val instanceof Boolean && ((Boolean) val).booleanValue())
                || (val != null && "true".equalsIgnoreCase(String.valueOf(val).trim()));
    }

    private static boolean isPrivateString(Object val) {
        if (val == null) return false;
        String s = String.valueOf(val).trim().toUpperCase(Locale.ROOT);
        return "PRIVATE".equals(s) || "PERSONAL".equals(s) || "LOCAL_PRIVATE".equals(s);
    }

    private static String asString(Object v) { return v == null ? null : String.valueOf(v); }
    private static String trimToNull(String s) { return s == null || s.trim().isEmpty() ? null : s.trim(); }
    private static String requireText(String s, String field) {
        String t = trimToNull(s);
        if (t == null) throw new IllegalArgumentException(field + " is required");
        return t;
    }
}
