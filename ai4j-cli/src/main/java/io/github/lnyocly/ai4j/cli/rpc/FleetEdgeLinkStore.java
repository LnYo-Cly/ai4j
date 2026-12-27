package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Persists attached local Fleet Edge center links across Studio/daemon restarts while storing
 * node credential tokens exclusively inside the AES-256-GCM {@link RuntimeSecretVault}.
 */
final class FleetEdgeLinkStore {

    static final String LINKS_FILENAME = "fleet-edge-links.json";

    private final Path linksFile;
    private final RuntimeSecretVault secretVault;
    private final Object lock = new Object();

    FleetEdgeLinkStore(Path stateDir) {
        Path normalized = stateDir.toAbsolutePath().normalize();
        this.linksFile = normalized.resolve(LINKS_FILENAME);
        this.secretVault = new RuntimeSecretVault(normalized);
    }

    Path getLinksFile() {
        return linksFile;
    }

    void save(FleetEdgeMultiCenterManager.AttachOptions options) {
        if (options == null || trimToNull(options.centerUrl) == null || trimToNull(options.centerToken) == null) {
            return;
        }
        String centerId = FleetEdgeMultiCenterManager.normalizeCenterId(options.centerId, options.centerUrl);
        String key = centerKey(centerId);
        String vaultId = vaultKey(centerId);
        synchronized (lock) {
            String tokenRef = secretVault.putSecret(vaultId, "token", options.centerToken.trim());
            if (tokenRef == null) {
                return;
            }
            Map<String, Map<String, Object>> all = loadRawLocked();
            Map<String, Object> rec = new LinkedHashMap<String, Object>();
            rec.put("centerId", centerId);
            rec.put("centerUrl", options.centerUrl.trim());
            if (trimToNull(options.basePath) != null) rec.put("basePath", options.basePath.trim());
            if (trimToNull(options.tenantId) != null) rec.put("tenantId", options.tenantId.trim());
            if (trimToNull(options.nodeId) != null) rec.put("nodeId", options.nodeId.trim());
            if (trimToNull(options.displayName) != null) rec.put("displayName", options.displayName.trim());
            rec.put("tags", options.tags == null ? new ArrayList<String>() : new ArrayList<String>(options.tags));
            rec.put("pollIntervalMs", Long.valueOf(options.pollIntervalMs));
            rec.put("useWorktree", Boolean.valueOf(options.useWorktree));
            rec.put("autoAccept", Boolean.valueOf(options.autoAccept == null || options.autoAccept.booleanValue()));
            rec.put("tokenRef", tokenRef);
            all.put(key, rec);
            writeRawLocked(all);
        }
    }

    void remove(String centerId) {
        String resolved = FleetEdgeMultiCenterManager.normalizeCenterId(centerId, null);
        String key = centerKey(resolved);
        synchronized (lock) {
            Map<String, Map<String, Object>> all = loadRawLocked();
            if (all.remove(key) != null) {
                writeRawLocked(all);
            }
            secretVault.removeRuntimeSecrets(vaultKey(resolved));
        }
    }

    List<FleetEdgeMultiCenterManager.AttachOptions> loadAll() {
        List<FleetEdgeMultiCenterManager.AttachOptions> out = new ArrayList<FleetEdgeMultiCenterManager.AttachOptions>();
        synchronized (lock) {
            Map<String, Map<String, Object>> all = loadRawLocked();
            for (Map<String, Object> rec : all.values()) {
                if (rec == null) continue;
                String centerUrl = str(rec.get("centerUrl"));
                String tokenRef = str(rec.get("tokenRef"));
                if (centerUrl == null || tokenRef == null) continue;
                String token = secretVault.getSecret(tokenRef);
                if (trimToNull(token) == null) continue;
                List<String> tags = new ArrayList<String>();
                Object rawTags = rec.get("tags");
                if (rawTags instanceof List) {
                    for (Object item : (List<?>) rawTags) {
                        String s = str(item);
                        if (s != null) tags.add(s);
                    }
                }
                long pollMs = rec.get("pollIntervalMs") instanceof Number
                        ? ((Number) rec.get("pollIntervalMs")).longValue() : 3000L;
                boolean useWt = !(rec.get("useWorktree") instanceof Boolean) || ((Boolean) rec.get("useWorktree")).booleanValue();
                boolean autoAccept = !(rec.get("autoAccept") instanceof Boolean) || ((Boolean) rec.get("autoAccept")).booleanValue();
                out.add(new FleetEdgeMultiCenterManager.AttachOptions()
                        .centerId(str(rec.get("centerId")))
                        .centerUrl(centerUrl)
                        .basePath(str(rec.get("basePath")))
                        .tenantId(str(rec.get("tenantId")))
                        .centerToken(token)
                        .nodeId(str(rec.get("nodeId")))
                        .displayName(str(rec.get("displayName")))
                        .tags(tags)
                        .pollIntervalMs(pollMs)
                        .useWorktree(useWt)
                        .autoAccept(autoAccept));
            }
        }
        return out;
    }

    private Map<String, Map<String, Object>> loadRawLocked() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<String, Map<String, Object>>();
        if (!Files.isRegularFile(linksFile)) {
            return out;
        }
        try {
            String raw = new String(Files.readAllBytes(linksFile), StandardCharsets.UTF_8);
            ObjectNode root = CliJson.parseObjectOrNull(raw);
            JsonNode links = root == null ? null : root.get("links");
            if (links != null && links.isObject()) {
                Iterator<Map.Entry<String, JsonNode>> it = links.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> e = it.next();
                    if (e.getValue() != null && e.getValue().isObject()) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> m = CliJson.toPlainMap(e.getValue());
                        if (m != null) out.put(e.getKey(), m);
                    }
                }
            }
        } catch (Exception ignored) {
            return out;
        }
        return out;
    }

    private void writeRawLocked(Map<String, Map<String, Object>> all) {
        try {
            Path parent = linksFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            Map<String, Object> envelope = new LinkedHashMap<String, Object>();
            envelope.put("version", Integer.valueOf(1));
            envelope.put("links", all);
            Files.write(linksFile, CliJson.toJson(envelope).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private static String centerKey(String centerId) {
        return centerId.trim().toLowerCase(Locale.ROOT);
    }

    private static String vaultKey(String centerId) {
        String cleaned = centerId == null ? "edge" : centerId.trim().replaceAll("[^A-Za-z0-9._-]+", "_");
        return "edge-" + (cleaned.isEmpty() ? "default" : cleaned);
    }

    private static String str(Object v) {
        return v == null ? null : trimToNull(String.valueOf(v));
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
