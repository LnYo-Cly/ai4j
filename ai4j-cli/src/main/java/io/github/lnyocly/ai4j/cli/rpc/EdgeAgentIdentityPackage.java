package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.dispatch.AgentPackageManifest;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Resolves Hub-dispatched {@code agent.json} identity packages into an execution plan selecting
 * the built-in SDK runtime or a local ACP executor (Claude/Codex/etc.), with a hard read-only
 * tool whitelist enforced for independent Reviewer executions.
 */
final class EdgeAgentIdentityPackage {

    static final String RUNTIME_SDK = "sdk";
    static final String RUNTIME_ACP = "acp";

    /** Optional lookup for Hub-provided {@code agent.json} identity packages (e.g. {@code GET /packages/agents/{name}}). */
    interface AgentPackageLookup {
        /** Returns a normalized agent.json-shaped map for {@code agentId}, or null when unavailable. */
        Map<String, Object> lookup(String agentId);
    }

    private static final Set<String> READ_ONLY_TOOL_WHITELIST = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList("read", "read_file", "glob", "grep", "list", "ls")));

    private EdgeAgentIdentityPackage() {
    }

    static final class AgentDispatchPlan {
        final String agentId;
        final String identitySource;
        final boolean manifestFound;
        final String runtimeKind;
        final boolean readOnly;
        final String model;
        final String systemPrompt;
        final Set<String> allowedTools;
        final String acpCommand;
        final List<String> acpArgs;
        final Map<String, Object> metadata;

        AgentDispatchPlan(String agentId, String identitySource, boolean manifestFound, String runtimeKind,
                          boolean readOnly, String model, String systemPrompt, Set<String> allowedTools,
                          String acpCommand, List<String> acpArgs, Map<String, Object> metadata) {
            this.agentId = agentId;
            this.identitySource = identitySource;
            this.manifestFound = manifestFound;
            this.runtimeKind = runtimeKind;
            this.readOnly = readOnly;
            this.model = model;
            this.systemPrompt = systemPrompt;
            this.allowedTools = Collections.unmodifiableSet(new LinkedHashSet<String>(allowedTools));
            this.acpCommand = acpCommand;
            this.acpArgs = Collections.unmodifiableList(new ArrayList<String>(acpArgs));
            this.metadata = metadata == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(metadata));
        }

        boolean isAcp() {
            return RUNTIME_ACP.equalsIgnoreCase(runtimeKind);
        }

        boolean isToolAllowed(String toolName) {
            String name = toolName == null ? "" : toolName.trim().toLowerCase(Locale.ROOT);
            if (name.isEmpty()) return !readOnly;
            if (readOnly) return READ_ONLY_TOOL_WHITELIST.contains(name);
            if (allowedTools.isEmpty()) return true;
            return allowedTools.contains(name) || allowedTools.contains("*");
        }

        List<String> effectiveToolWhitelist() {
            List<String> out = new ArrayList<String>();
            if (readOnly) {
                out.addAll(READ_ONLY_TOOL_WHITELIST);
            } else {
                out.addAll(allowedTools);
            }
            return out;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            if (agentId != null) m.put("agentId", agentId);
            m.put("identitySource", identitySource);
            m.put("manifestFound", Boolean.valueOf(manifestFound));
            m.put("runtimeKind", runtimeKind);
            m.put("readOnly", Boolean.valueOf(readOnly));
            if (model != null) m.put("model", model);
            m.put("allowedTools", new ArrayList<String>(allowedTools));
            m.put("effectiveToolWhitelist", effectiveToolWhitelist());
            if (acpCommand != null) m.put("acpCommand", acpCommand);
            if (!acpArgs.isEmpty()) m.put("acpArgs", new ArrayList<String>(acpArgs));
            return m;
        }
    }

    static AgentDispatchPlan resolve(ExecutionRecord exec, Path workspaceRoot) {
        return resolve(exec, workspaceRoot, null);
    }

    static AgentDispatchPlan resolve(ExecutionRecord exec, Path workspaceRoot, AgentPackageLookup packageLookup) {
        String agentId = trimToNull(exec == null ? null : exec.getAgentId());
        boolean review = exec != null && exec.reviewExecution();
        if (agentId == null) {
            agentId = review ? "reviewer" : "worker";
        }
        Path workspace = workspaceRoot == null ? null : workspaceRoot.toAbsolutePath().normalize();
        Path manifestPath = findManifest(workspace, agentId);
        AgentPackageManifest manifest = null;
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        String identitySource = "default";
        Map<String, Object> hubPackage = lookupHubPackage(packageLookup, agentId);
        if (hubPackage != null) {
            try {
                manifest = HarnessJson.fromJson(CliJson.toJson(hubPackage), AgentPackageManifest.class);
                Object hubMeta = hubPackage.get("metadata");
                if (hubMeta instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> parsedMeta = (Map<String, Object>) hubMeta;
                    metadata.putAll(parsedMeta);
                }
                identitySource = "hub";
            } catch (Exception ignored) {
                manifest = null;
            }
        }
        if (manifest == null && manifestPath != null) {
            try {
                String raw = new String(Files.readAllBytes(manifestPath), StandardCharsets.UTF_8);
                manifest = HarnessJson.fromJson(raw, AgentPackageManifest.class);
                JsonNode root = CliJson.parseObjectOrNull(raw);
                JsonNode metaNode = root == null ? null : root.get("metadata");
                if (metaNode != null && metaNode.isObject()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> parsedMeta = CliJson.toPlainMap(metaNode);
                    if (parsedMeta != null) metadata.putAll(parsedMeta);
                }
                identitySource = EdgeWorkspaceGitSupport.toPosixPath(manifestPath.toString());
            } catch (Exception ignored) {
                manifest = null;
            }
        } else if (manifest == null && hubPackage != null) {
            // Hub package present but unparseable into the v1 manifest model: still use its raw metadata.
            Object hubMeta = hubPackage.get("metadata");
            if (hubMeta instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> parsedMeta = (Map<String, Object>) hubMeta;
                metadata.putAll(parsedMeta);
            }
            identitySource = "hub";
        }
        if (manifest != null && manifest.getMetadata() != null) {
            for (Map.Entry<String, Object> e : manifest.getMetadata().entrySet()) {
                if (e.getKey() != null && e.getValue() != null && !metadata.containsKey(e.getKey())) {
                    metadata.put(e.getKey(), e.getValue());
                }
            }
        }
        String role = manifest == null ? null : trimToNull(manifest.getRole());
        boolean roleReviewer = role != null && (role.toLowerCase(Locale.ROOT).contains("review") || role.toLowerCase(Locale.ROOT).contains("audit"));
        boolean metaReadOnly = truthy(metadata.get("readOnly")) || truthy(metadata.get("readonly"))
                || truthy(metadata.get("read_only"));
        boolean readOnly = review || roleReviewer || metaReadOnly;

        Set<String> allowedTools = new LinkedHashSet<String>();
        if (manifest != null && manifest.getAllowedTools() != null) {
            for (String t : manifest.getAllowedTools()) {
                String norm = firstText(t);
                if (norm != null) allowedTools.add(norm);
            }
        }
        Object metaTools = metadata.get("allowedTools");
        if (metaTools instanceof Collection) {
            for (Object t : (Collection<?>) metaTools) {
                if (t != null && !String.valueOf(t).trim().isEmpty()) allowedTools.add(String.valueOf(t).trim());
            }
        }
        if (readOnly) {
            Set<String> filtered = new LinkedHashSet<String>();
            for (String t : allowedTools) {
                if (READ_ONLY_TOOL_WHITELIST.contains(t.toLowerCase(Locale.ROOT))) filtered.add(t.toLowerCase(Locale.ROOT));
            }
            if (filtered.isEmpty()) filtered.addAll(READ_ONLY_TOOL_WHITELIST);
            allowedTools = filtered;
        }

        String runtimeRaw = firstText(text(metadata, "runtimeType"), text(metadata, "runtime"),
                text(metadata, "backend"), text(metadata, "executor"));
        String acpCommand = firstText(text(metadata, "acpCommand"), text(metadata, "command"), text(metadata, "executable"));
        Object acpObj = metadata.get("acp");
        if (acpObj instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> acp = (Map<String, Object>) acpObj;
            if (runtimeRaw == null) runtimeRaw = firstText(text(acp, "runtimeType"), text(acp, "proxy"));
            if (acpCommand == null) acpCommand = firstText(text(acp, "command"), text(acp, "executable"), text(acp, "bin"));
        }
        boolean acp = runtimeRaw != null && (runtimeRaw.toLowerCase(Locale.ROOT).contains("acp")
                || runtimeRaw.toLowerCase(Locale.ROOT).contains("claude")
                || runtimeRaw.toLowerCase(Locale.ROOT).contains("codex"));
        if (!acp && acpCommand != null) acp = true;
        if (readOnly && !acp) {
            // Read-only reviewers default to the SDK sandbox with hard tool whitelist.
            acp = false;
        }
        String runtimeKind = acp ? RUNTIME_ACP : RUNTIME_SDK;
        List<String> acpArgs = firstStringList(metadata.get("acpArgs"), metadata.get("args"));
        String model = firstText(exec == null ? null : exec.getTargetModel(),
                manifest == null ? null : manifest.getModel(), text(metadata, "model"));
        String systemPrompt = manifest == null ? null : trimToNull(manifest.getSystemPrompt());
        return new AgentDispatchPlan(agentId, identitySource,
                manifest != null || hubPackage != null, runtimeKind, readOnly, model, systemPrompt, allowedTools, acpCommand, acpArgs, metadata);
    }

    private static Map<String, Object> lookupHubPackage(AgentPackageLookup lookup, String agentId) {
        if (lookup == null || agentId == null || agentId.trim().isEmpty()) {
            return null;
        }
        try {
            Map<String, Object> pkg = lookup.lookup(agentId.trim());
            return pkg == null || pkg.isEmpty() ? null : normalizeHubPackage(pkg);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * Accepts either a raw {@code agent.json} map or the Hub {@code AgentPackageDetail} envelope
     * ({@code {name, active: AgentBlueprintRecord, versions: [...]}}) and flattens it into the
     * agent.json shape consumed by {@link #resolve(ExecutionRecord, Path, AgentPackageLookup)}.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> normalizeHubPackage(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Object activeObj = raw.get("active");
        if (!(activeObj instanceof Map)) {
            return new LinkedHashMap<String, Object>(raw);
        }
        Map<String, Object> active = (Map<String, Object>) activeObj;
        Map<String, Object> flat = new LinkedHashMap<String, Object>();
        flat.put("name", firstText(str(active.get("name")), str(raw.get("name"))));
        if (active.get("model") != null) flat.put("model", active.get("model"));
        if (active.get("systemPrompt") != null) flat.put("systemPrompt", active.get("systemPrompt"));
        if (active.get("description") != null) flat.put("description", active.get("description"));
        if (active.get("allowedTools") != null) flat.put("allowedTools", active.get("allowedTools"));
        if (active.get("capabilities") != null) flat.put("capabilities", active.get("capabilities"));
        Object meta = active.get("metadata");
        if (meta instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> metaMap = (Map<String, Object>) meta;
            flat.put("metadata", new LinkedHashMap<String, Object>(metaMap));
        }
        return flat;
    }

    private static String str(Object raw) {
        return raw == null ? null : trimToNull(String.valueOf(raw));
    }

    /** Node-level allowed-agent whitelist check for auto-claim gating. */
    static boolean isAgentAllowed(Collection<String> allowedAgents, ExecutionRecord exec) {
        if (allowedAgents == null || allowedAgents.isEmpty()) return true;
        Set<String> normalized = new LinkedHashSet<String>();
        for (String a : allowedAgents) {
            if (a != null && !a.trim().isEmpty()) normalized.add(a.trim().toLowerCase(Locale.ROOT));
        }
        if (normalized.contains("*") || normalized.contains("any")) return true;
        if (exec == null) return false;
        boolean review = exec.reviewExecution();
        String agentId = trimToNull(exec.getAgentId());
        if (agentId != null && normalized.contains(agentId.toLowerCase(Locale.ROOT))) return true;
        if (agentId == null && review && (normalized.contains("reviewer") || normalized.contains("review"))) return true;
        if (agentId == null && !review && (normalized.contains("worker") || normalized.contains("default") || normalized.contains("implementer"))) return true;
        String squadId = trimToNull(exec.getSquadId());
        if (squadId != null && normalized.contains(squadId.toLowerCase(Locale.ROOT))) return true;
        String kind = exec.normalizedExecutionKind();
        return normalized.contains(kind.toLowerCase(Locale.ROOT));
    }

    private static Path findManifest(Path workspace, String agentId) {
        if (workspace == null || !Files.isDirectory(workspace)) return null;
        String safe = safeSegment(agentId);
        Path[] candidates = new Path[] {
                workspace.resolve(".harness").resolve("agents").resolve(safe).resolve("agent.json"),
                workspace.resolve(".ai4j").resolve("agents").resolve(safe).resolve("agent.json"),
                workspace.resolve("agents").resolve(safe).resolve("agent.json"),
                workspace.resolve(".harness").resolve("agents").resolve(agentId + ".json"),
                workspace.resolve(".harness").resolve("agent.json")
        };
        for (Path p : candidates) {
            if (p != null && Files.isRegularFile(p)) return p.toAbsolutePath().normalize();
        }
        return null;
    }

    private static String safeSegment(String raw) {
        String cleaned = raw == null ? "" : raw.trim().replaceAll("[^A-Za-z0-9._-]+", "-");
        return cleaned.isEmpty() ? "agent" : cleaned;
    }

    private static String text(Map<String, Object> map, String key) {
        if (map == null) return null;
        Object v = map.get(key);
        return v == null ? null : trimToNull(String.valueOf(v));
    }

    private static List<String> firstStringList(Object a, Object b) {
        Object chosen = a instanceof Collection ? a : (b instanceof Collection ? b : null);
        if (!(chosen instanceof Collection)) return Collections.emptyList();
        List<String> out = new ArrayList<String>();
        for (Object item : (Collection<?>) chosen) {
            String t = item == null ? null : trimToNull(String.valueOf(item));
            if (t != null) out.add(t);
        }
        return out;
    }

    private static boolean truthy(Object v) {
        return (v instanceof Boolean && ((Boolean) v).booleanValue())
                || (v != null && ("true".equalsIgnoreCase(String.valueOf(v).trim()) || "1".equals(String.valueOf(v).trim())
                || "readonly".equalsIgnoreCase(String.valueOf(v).trim())));
    }

    private static String firstText(String... values) {
        for (String v : values) {
            String t = trimToNull(v);
            if (t != null) return t;
        }
        return null;
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
