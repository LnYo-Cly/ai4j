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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Per-workspace/project isolation policy store (D23) persisted at
 * {@code <workspace>/.ai4j/project-policy.json}.
 *
 * <p>Covers two hard isolation boundaries without adding top-level multi-identity switchers:</p>
 * <ol>
 *   <li>{@code forbidGlobalMemory}: blocks writing or promoting memories into the personal
 *       {@code GLOBAL} memory scope so sensitive project details stay strictly inside {@code PROJECT}.</li>
 *   <li>{@code allowedProfiles} / {@code allowedChannels}: restricts Worker/model execution for this
 *       project to explicitly permitted {@code (profileName, model?)} channels so company/sensitive
 *       code never routes to unauthorized relays.</li>
 * </ol>
 */
public final class ProjectIsolationPolicyStore {

    public static final String POLICY_FILENAME = "project-policy.json";

    public static final class AllowedChannel {
        private final String profileName;
        private final String model;

        public AllowedChannel(String profileName, String model) {
            this.profileName = safeTrim(profileName);
            this.model = safeTrim(model);
        }

        public String getProfileName() {
            return profileName;
        }

        public String getModel() {
            return model;
        }

        public boolean matches(String candidateProfile, String candidateModel) {
            String cp = safeTrim(candidateProfile);
            if (profileName == null || cp == null || !profileName.equalsIgnoreCase(cp)) {
                return false;
            }
            if (model == null || "*".equals(model)) {
                return true;
            }
            String cm = safeTrim(candidateModel);
            return cm != null && model.equalsIgnoreCase(cm);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("profileName", profileName);
            if (model != null) {
                m.put("model", model);
            }
            return m;
        }
    }

    public static final class RemoteCenterBindingRef {
        private final String centerId;
        private final String tenantId;
        private final String projectId;
        private final String centerUrl;
        private final String authority;

        public RemoteCenterBindingRef(String centerId, String tenantId, String projectId, String centerUrl, String authority) {
            this.centerId = safeTrim(centerId);
            this.tenantId = safeTrim(tenantId);
            this.projectId = safeTrim(projectId);
            this.centerUrl = safeTrim(centerUrl);
            this.authority = safeTrim(authority) == null
                    ? CenterBindingRegistryStore.AUTHORITY_REMOTE_REQUIRED : safeTrim(authority);
        }

        public String getCenterId() { return centerId; }
        public String getTenantId() { return tenantId; }
        public String getProjectId() { return projectId; }
        public String getCenterUrl() { return centerUrl; }
        public String getAuthority() { return authority; }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            if (centerId != null) m.put("centerId", centerId);
            if (tenantId != null) m.put("tenantId", tenantId);
            if (projectId != null) m.put("projectId", projectId);
            if (centerUrl != null) m.put("centerUrl", centerUrl);
            m.put("authority", authority);
            return m;
        }
    }

    private final Path workspacePath;
    private final Path policyFile;
    private final Object lock = new Object();

    private boolean forbidGlobalMemory = false;
    private List<String> allowedProfiles = new ArrayList<String>();
    private List<AllowedChannel> allowedChannels = new ArrayList<AllowedChannel>();
    private RemoteCenterBindingRef remoteCenterBinding;
    private long lastLoadedMtimeMs = -1L;

    public ProjectIsolationPolicyStore(Path workspacePath) {
        this.workspacePath = workspacePath == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
        this.policyFile = this.workspacePath.resolve(".ai4j").resolve(POLICY_FILENAME).toAbsolutePath().normalize();
        reloadIfChangedLocked();
    }

    public Path getWorkspacePath() {
        return workspacePath;
    }

    public Path getPolicyFile() {
        return policyFile;
    }

    public boolean isForbidGlobalMemory() {
        synchronized (lock) {
            reloadIfChangedLocked();
            return forbidGlobalMemory;
        }
    }

    public void setForbidGlobalMemory(boolean forbidGlobalMemory) {
        synchronized (lock) {
            reloadIfChangedLocked();
            this.forbidGlobalMemory = forbidGlobalMemory;
            saveLocked();
        }
    }

    public List<String> getAllowedProfiles() {
        synchronized (lock) {
            reloadIfChangedLocked();
            return Collections.unmodifiableList(new ArrayList<String>(allowedProfiles));
        }
    }

    public void setAllowedProfiles(List<String> profiles) {
        synchronized (lock) {
            reloadIfChangedLocked();
            this.allowedProfiles = normalizeProfiles(profiles);
            saveLocked();
        }
    }

    public List<AllowedChannel> getAllowedChannels() {
        synchronized (lock) {
            reloadIfChangedLocked();
            return Collections.unmodifiableList(new ArrayList<AllowedChannel>(allowedChannels));
        }
    }

    public void setAllowedChannels(List<AllowedChannel> channels) {
        synchronized (lock) {
            reloadIfChangedLocked();
            this.allowedChannels = normalizeChannels(channels);
            saveLocked();
        }
    }

    public boolean isChannelRestricted() {
        synchronized (lock) {
            reloadIfChangedLocked();
            return !allowedProfiles.isEmpty() || !allowedChannels.isEmpty();
        }
    }

    public RemoteCenterBindingRef getRemoteCenterBinding() {
        synchronized (lock) {
            reloadIfChangedLocked();
            return remoteCenterBinding;
        }
    }

    public void setRemoteCenterBinding(RemoteCenterBindingRef ref) {
        synchronized (lock) {
            reloadIfChangedLocked();
            this.remoteCenterBinding = ref;
            saveLocked();
        }
    }

    public boolean isRemoteCenterBound() {
        synchronized (lock) {
            reloadIfChangedLocked();
            return remoteCenterBinding != null
                    && remoteCenterBinding.getCenterId() != null
                    && remoteCenterBinding.getProjectId() != null;
        }
    }

    /**
     * Checks whether a runtime entry is permitted under this project's channel restriction.
     * Returns {@code true} whenever no restriction is configured.
     */
    public boolean isRuntimeAllowed(Map<String, Object> runtimeEntry, String fallbackActiveProfile) {
        synchronized (lock) {
            reloadIfChangedLocked();
            if (allowedProfiles.isEmpty() && allowedChannels.isEmpty()) {
                return true;
            }
            if (runtimeEntry == null) {
                return false;
            }
            String profile = firstNonBlank(
                    safeTrim(runtimeEntry.get("profileName")),
                    safeTrim(runtimeEntry.get("providerProfile")));
            if (profile == null && RuntimePoolFailureClassifier.isBuiltin(runtimeEntry)) {
                profile = safeTrim(fallbackActiveProfile);
            }
            String model = safeTrim(runtimeEntry.get("model"));
            return matchesAllowedLocked(profile, model);
        }
    }

    public boolean isProfileAndModelAllowed(String profileName, String model) {
        synchronized (lock) {
            reloadIfChangedLocked();
            if (allowedProfiles.isEmpty() && allowedChannels.isEmpty()) {
                return true;
            }
            return matchesAllowedLocked(safeTrim(profileName), safeTrim(model));
        }
    }

    public Map<String, Object> updateFromParams(ObjectNode params) {
        synchronized (lock) {
            reloadIfChangedLocked();
            boolean changed = false;
            if (params != null) {
                if (params.has("forbidGlobalMemory") && !params.get("forbidGlobalMemory").isNull()) {
                    this.forbidGlobalMemory = params.get("forbidGlobalMemory").asBoolean(this.forbidGlobalMemory);
                    changed = true;
                }
                if (params.has("allowedProfiles")) {
                    List<String> nextProfiles = new ArrayList<String>();
                    JsonNode node = params.get("allowedProfiles");
                    if (node != null && node.isArray()) {
                        for (JsonNode item : node) {
                            String v = item == null || item.isNull() ? null : safeTrim(item.asText());
                            if (v != null) {
                                nextProfiles.add(v);
                            }
                        }
                    }
                    this.allowedProfiles = normalizeProfiles(nextProfiles);
                    changed = true;
                }
                if (params.has("allowedChannels")) {
                    List<AllowedChannel> nextChannels = parseChannelsNode(params.get("allowedChannels"));
                    this.allowedChannels = normalizeChannels(nextChannels);
                    changed = true;
                }
            }
            if (changed) {
                saveLocked();
            }
            return snapshotLocked();
        }
    }

    public Map<String, Object> snapshot() {
        synchronized (lock) {
            reloadIfChangedLocked();
            return snapshotLocked();
        }
    }

    private boolean matchesAllowedLocked(String profile, String model) {
        if (profile == null) {
            return false;
        }
        for (String allowed : allowedProfiles) {
            if (allowed.equalsIgnoreCase(profile)) {
                return true;
            }
        }
        for (AllowedChannel channel : allowedChannels) {
            if (channel.matches(profile, model)) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> snapshotLocked() {
        List<Map<String, Object>> channelsOut = new ArrayList<Map<String, Object>>();
        for (AllowedChannel ch : allowedChannels) {
            channelsOut.add(ch.toMap());
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("forbidGlobalMemory", Boolean.valueOf(forbidGlobalMemory));
        out.put("allowedProfiles", new ArrayList<String>(allowedProfiles));
        out.put("allowedChannels", channelsOut);
        out.put("restricted", Boolean.valueOf(!allowedProfiles.isEmpty() || !allowedChannels.isEmpty()));
        out.put("workspacePath", workspacePath.toString());
        out.put("remoteBound", Boolean.valueOf(remoteCenterBinding != null
                && remoteCenterBinding.getCenterId() != null && remoteCenterBinding.getProjectId() != null));
        if (remoteCenterBinding != null) {
            out.put("remoteCenterBinding", remoteCenterBinding.toMap());
        }
        return out;
    }

    private void reloadIfChangedLocked() {
        if (!Files.isRegularFile(policyFile)) {
            if (lastLoadedMtimeMs != -1L) {
                lastLoadedMtimeMs = -1L;
            }
            return;
        }
        try {
            long mtime = Files.getLastModifiedTime(policyFile).toMillis();
            if (mtime == lastLoadedMtimeMs) {
                return;
            }
            byte[] raw = Files.readAllBytes(policyFile);
            ObjectNode root = CliJson.parseObject(raw);
            if (root != null) {
                if (root.has("forbidGlobalMemory") && !root.get("forbidGlobalMemory").isNull()) {
                    this.forbidGlobalMemory = root.get("forbidGlobalMemory").asBoolean(false);
                } else {
                    this.forbidGlobalMemory = false;
                }
                List<String> profs = new ArrayList<String>();
                if (root.has("allowedProfiles") && root.get("allowedProfiles").isArray()) {
                    for (JsonNode n : root.get("allowedProfiles")) {
                        String v = n == null || n.isNull() ? null : safeTrim(n.asText());
                        if (v != null) {
                            profs.add(v);
                        }
                    }
                }
                this.allowedProfiles = normalizeProfiles(profs);
                this.allowedChannels = normalizeChannels(parseChannelsNode(root.get("allowedChannels")));
                JsonNode rb = root.get("remoteCenterBinding");
                if (rb != null && rb.isObject()) {
                    String cid = safeTrim(rb.path("centerId").asText(null));
                    String pid = safeTrim(rb.path("projectId").asText(null));
                    this.remoteCenterBinding = (cid != null && pid != null)
                            ? new RemoteCenterBindingRef(cid, rb.path("tenantId").asText(null), pid,
                                    rb.path("centerUrl").asText(null), rb.path("authority").asText(null))
                            : null;
                } else {
                    this.remoteCenterBinding = null;
                }
            }
            this.lastLoadedMtimeMs = mtime;
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void saveLocked() {
        try {
            Path parent = policyFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> doc = new LinkedHashMap<String, Object>();
            doc.put("forbidGlobalMemory", Boolean.valueOf(forbidGlobalMemory));
            doc.put("allowedProfiles", allowedProfiles);
            List<Map<String, Object>> channelsOut = new ArrayList<Map<String, Object>>();
            for (AllowedChannel ch : allowedChannels) {
                channelsOut.add(ch.toMap());
            }
            doc.put("allowedChannels", channelsOut);
            if (remoteCenterBinding != null) {
                doc.put("remoteCenterBinding", remoteCenterBinding.toMap());
            }
            Files.write(policyFile, CliJson.toPrettyJson(doc).getBytes(StandardCharsets.UTF_8));
            this.lastLoadedMtimeMs = Files.getLastModifiedTime(policyFile).toMillis();
        } catch (IOException ignored) {
        }
    }

    private static List<AllowedChannel> parseChannelsNode(JsonNode node) {
        List<AllowedChannel> out = new ArrayList<AllowedChannel>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode item : node) {
            if (item == null || item.isNull()) {
                continue;
            }
            if (item.isTextual()) {
                String raw = safeTrim(item.asText());
                if (raw != null) {
                    int sep = raw.indexOf(':');
                    if (sep > 0) {
                        out.add(new AllowedChannel(raw.substring(0, sep), raw.substring(sep + 1)));
                    } else {
                        out.add(new AllowedChannel(raw, null));
                    }
                }
            } else if (item.isObject()) {
                String p = firstNonBlank(safeTrim(item.path("profileName").asText(null)),
                        safeTrim(item.path("profile").asText(null)));
                String m = safeTrim(item.path("model").asText(null));
                if (p != null) {
                    out.add(new AllowedChannel(p, m));
                }
            }
        }
        return out;
    }

    private static List<String> normalizeProfiles(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return new ArrayList<String>();
        }
        Set<String> seen = new LinkedHashSet<String>();
        for (String item : raw) {
            String trimmed = safeTrim(item);
            if (trimmed != null) {
                seen.add(trimmed);
            }
        }
        return new ArrayList<String>(seen);
    }

    private static List<AllowedChannel> normalizeChannels(List<AllowedChannel> raw) {
        if (raw == null || raw.isEmpty()) {
            return new ArrayList<AllowedChannel>();
        }
        Map<String, AllowedChannel> dedup = new LinkedHashMap<String, AllowedChannel>();
        for (AllowedChannel ch : raw) {
            if (ch == null || ch.getProfileName() == null) {
                continue;
            }
            String key = ch.getProfileName().toLowerCase(Locale.ROOT) + "::"
                    + (ch.getModel() == null ? "*" : ch.getModel().toLowerCase(Locale.ROOT));
            dedup.put(key, ch);
        }
        return new ArrayList<AllowedChannel>(dedup.values());
    }

    private static String safeTrim(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }
}
