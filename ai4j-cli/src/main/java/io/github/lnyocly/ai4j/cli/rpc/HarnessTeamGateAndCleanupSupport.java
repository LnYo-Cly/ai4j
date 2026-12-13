package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.harness.dispatch.SquadPackageManifest;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Enforces equivalent completion gates across direct, parallel subagent, and predefined Squad
 * execution modes, deterministic temporary resource reclamation on failure/cancellation,
 * explicit failed-subtask reporting, and secret/private-context stripping on Squad save/export.
 */
final class HarnessTeamGateAndCleanupSupport {

    enum ExecutionMode {
        DIRECT,
        PARALLEL_SUBAGENT,
        PREDEFINED_SQUAD
    }

    static final class GateVerificationResult {
        final ExecutionMode mode;
        final boolean passed;
        final boolean independentReviewApproved;
        final List<String> requiredGates;
        final List<String> passedGates;
        final List<String> missingGates;
        final List<String> failedGates;
        final String summary;

        GateVerificationResult(ExecutionMode mode,
                               boolean passed,
                               boolean independentReviewApproved,
                               List<String> requiredGates,
                               List<String> passedGates,
                               List<String> missingGates,
                               List<String> failedGates,
                               String summary) {
            this.mode = mode;
            this.passed = passed;
            this.independentReviewApproved = independentReviewApproved;
            this.requiredGates = Collections.unmodifiableList(new ArrayList<String>(requiredGates));
            this.passedGates = Collections.unmodifiableList(new ArrayList<String>(passedGates));
            this.missingGates = Collections.unmodifiableList(new ArrayList<String>(missingGates));
            this.failedGates = Collections.unmodifiableList(new ArrayList<String>(failedGates));
            this.summary = summary;
        }

        Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("mode", mode.name());
            out.put("passed", Boolean.valueOf(passed));
            out.put("independentReviewApproved", Boolean.valueOf(independentReviewApproved));
            out.put("requiredGates", requiredGates);
            out.put("passedGates", passedGates);
            out.put("missingGates", missingGates);
            out.put("failedGates", failedGates);
            out.put("summary", summary);
            return out;
        }
    }

    static final class FailedSubtaskRecord {
        final String subtaskId;
        final String role;
        final String status;
        final String errorReason;
        final List<String> reclaimedResources;

        FailedSubtaskRecord(String subtaskId,
                            String role,
                            String status,
                            String errorReason,
                            List<String> reclaimedResources) {
            this.subtaskId = subtaskId;
            this.role = role;
            this.status = status;
            this.errorReason = errorReason;
            this.reclaimedResources = reclaimedResources == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(reclaimedResources));
        }

        Map<String, Object> toMap() {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("subtaskId", subtaskId);
            row.put("role", role);
            row.put("status", status);
            row.put("errorReason", errorReason);
            row.put("reclaimedResources", reclaimedResources);
            return row;
        }
    }

    static final class CleanupReport {
        final String runId;
        final int reclaimedCount;
        final List<String> reclaimedResourceIds;
        final boolean alreadyReclaimed;
        final List<String> failedReclaims;

        CleanupReport(String runId,
                      int reclaimedCount,
                      List<String> reclaimedResourceIds,
                      boolean alreadyReclaimed,
                      List<String> failedReclaims) {
            this.runId = runId;
            this.reclaimedCount = reclaimedCount;
            this.reclaimedResourceIds = Collections.unmodifiableList(new ArrayList<String>(reclaimedResourceIds));
            this.alreadyReclaimed = alreadyReclaimed;
            this.failedReclaims = Collections.unmodifiableList(new ArrayList<String>(failedReclaims));
        }

        Map<String, Object> toMap() {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("runId", runId);
            row.put("reclaimedCount", Integer.valueOf(reclaimedCount));
            row.put("reclaimedResourceIds", reclaimedResourceIds);
            row.put("alreadyReclaimed", Boolean.valueOf(alreadyReclaimed));
            row.put("failedReclaims", failedReclaims);
            return row;
        }
    }

    static final class SquadDefinition {
        String id;
        String name;
        String displayName;
        String description;
        String scopeKey;
        String leaderAgentId;
        int defaultLeaderTurnBudget = 4;
        String reviewPolicy;
        String workspacePath;
        String privateContext;
        List<String> memberAgentIds = new ArrayList<String>();
        List<String> requiredTags = new ArrayList<String>();
        Map<String, String> headers = new LinkedHashMap<String, String>();
        Map<String, String> env = new LinkedHashMap<String, String>();
        Map<String, Object> personalMemory = new LinkedHashMap<String, Object>();
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
    }

    private static final class ResourceHandle {
        final String resourceId;
        final String resourceType;
        final String ownerRole;
        final Runnable releaser;

        ResourceHandle(String resourceId, String resourceType, String ownerRole, Runnable releaser) {
            this.resourceId = resourceId;
            this.resourceType = resourceType;
            this.ownerRole = ownerRole;
            this.releaser = releaser;
        }
    }

    private static final class RunResourceState {
        final List<ResourceHandle> handles = new ArrayList<ResourceHandle>();
        final List<String> reclaimedIds = new ArrayList<String>();
        final Map<String, List<String>> reclaimedByRole = new LinkedHashMap<String, List<String>>();
        boolean reclaimed;
    }

    private static final int MAX_TRACKED_RUNS = 256;
    private static final Map<String, RunResourceState> RUN_RESOURCES =
            new ConcurrentHashMap<String, RunResourceState>();
    private static final java.util.concurrent.ConcurrentLinkedQueue<String> RUN_ORDER =
            new java.util.concurrent.ConcurrentLinkedQueue<String>();

    private static final Pattern SECRET_VALUE_PATTERN = Pattern.compile(
            "(?i)(?:\\bsk-(?:proj-|ant-)?[A-Za-z0-9_-]{12,}\\b"
                    + "|\\bAIza[0-9A-Za-z_-]{20,}\\b"
                    + "|\\b(?:ghp|gho|ghu|ghs)_[A-Za-z0-9]{20,}\\b"
                    + "|\\bxox[baprs]-[A-Za-z0-9-]{12,}\\b"
                    + "|\\bBearer\\s+[A-Za-z0-9._~+/=-]{8,}"
                    + "|-----BEGIN\\s+(?:RSA\\s+|EC\\s+|OPENSSH\\s+)?PRIVATE\\s+KEY-----)");

    private static final Pattern PRIVATE_PATH_PATTERN = Pattern.compile(
            "(?i)(?:[A-Za-z]:\\\\Users\\\\[^\\\\\\s\"']+|[A-Za-z]:/Users/[^/\\s\"']+"
                    + "|/Users/[^/\\s\"']+|/home/[^/\\s\"']+|\\\\\\\\\\?\\\\[A-Za-z]:\\\\)");

    private static final Set<String> SENSITIVE_KEY_TOKENS;
    private static final Set<String> PRIVATE_CONTEXT_KEYS;

    static {
        Set<String> sensitive = new LinkedHashSet<String>();
        sensitive.add("apikey");
        sensitive.add("api_key");
        sensitive.add("secret");
        sensitive.add("token");
        sensitive.add("password");
        sensitive.add("passwd");
        sensitive.add("credential");
        sensitive.add("authorization");
        sensitive.add("proxy-authorization");
        sensitive.add("x-api-key");
        sensitive.add("x-auth-token");
        sensitive.add("cookie");
        sensitive.add("set-cookie");
        sensitive.add("privatekey");
        sensitive.add("private_key");
        sensitive.add("bearer");
        SENSITIVE_KEY_TOKENS = Collections.unmodifiableSet(sensitive);

        Set<String> priv = new LinkedHashSet<String>();
        priv.add("privatecontext");
        priv.add("private_context");
        priv.add("personalmemory");
        priv.add("personal_memory");
        priv.add("privatememory");
        priv.add("private_memory");
        priv.add("usermemory");
        priv.add("user_memory");
        priv.add("personalnotes");
        priv.add("privatenotes");
        priv.add("sessiontranscript");
        priv.add("privatesessionid");
        priv.add("workspacepath");
        priv.add("workspace_path");
        priv.add("localpath");
        priv.add("local_path");
        priv.add("homedir");
        priv.add("home_dir");
        PRIVATE_CONTEXT_KEYS = Collections.unmodifiableSet(priv);
    }

    private HarnessTeamGateAndCleanupSupport() {
    }

    static ExecutionMode resolveExecutionMode(ObjectNode params, List<String> uniqueMembers, boolean parallel) {
        if (params != null && params.has("executionMode")) {
            String raw = safeTrim(params.path("executionMode").asText(null));
            if (raw != null) {
                String upper = raw.toUpperCase(Locale.ROOT).replace('-', '_');
                if ("DIRECT".equals(upper)) {
                    return ExecutionMode.DIRECT;
                }
                if ("PREDEFINED_SQUAD".equals(upper) || "SQUAD".equals(upper)) {
                    return ExecutionMode.PREDEFINED_SQUAD;
                }
                if ("PARALLEL_SUBAGENT".equals(upper) || "SUBAGENT".equals(upper) || "EPHEMERAL_SUBAGENT".equals(upper)) {
                    return ExecutionMode.PARALLEL_SUBAGENT;
                }
            }
        }
        if (params != null && (hasNonBlank(params, "squadId") || hasNonBlank(params, "squadName")
                || hasNonBlank(params, "squadPackage"))) {
            return ExecutionMode.PREDEFINED_SQUAD;
        }
        int memberCount = uniqueMembers == null ? 0 : uniqueMembers.size();
        if (memberCount <= 1 && !parallel) {
            return ExecutionMode.DIRECT;
        }
        return ExecutionMode.PARALLEL_SUBAGENT;
    }

    /**
     * Enforces identical completion gate checklist and independent review verification across
     * {@link ExecutionMode#DIRECT}, {@link ExecutionMode#PARALLEL_SUBAGENT}, and
     * {@link ExecutionMode#PREDEFINED_SQUAD} with zero shortcuts.
     */
    static GateVerificationResult verifyEquivalentGates(ExecutionMode mode,
                                                        Collection<String> requiredGates,
                                                        Map<String, Boolean> evidence,
                                                        boolean independentReviewApproved) {
        if (mode == null) {
            throw new IllegalArgumentException("ExecutionMode is required for gate verification");
        }
        List<String> normalizedRequired = new ArrayList<String>();
        Set<String> seen = new LinkedHashSet<String>();
        if (requiredGates != null) {
            for (String gate : requiredGates) {
                String trimmed = safeTrim(gate);
                if (trimmed != null && seen.add(trimmed)) {
                    normalizedRequired.add(trimmed);
                }
            }
        }
        List<String> passedGates = new ArrayList<String>();
        List<String> missingGates = new ArrayList<String>();
        List<String> failedGates = new ArrayList<String>();
        Map<String, Boolean> safeEvidence = evidence == null
                ? Collections.<String, Boolean>emptyMap()
                : evidence;
        for (String gate : normalizedRequired) {
            if (!safeEvidence.containsKey(gate) || safeEvidence.get(gate) == null) {
                missingGates.add(gate);
            } else if (Boolean.TRUE.equals(safeEvidence.get(gate))) {
                passedGates.add(gate);
            } else {
                failedGates.add(gate);
            }
        }
        boolean passed = missingGates.isEmpty() && failedGates.isEmpty() && independentReviewApproved;
        StringBuilder summary = new StringBuilder();
        summary.append("mode=").append(mode.name())
                .append(" passed=").append(passed)
                .append(" independentReview=").append(independentReviewApproved ? "approved" : "required");
        if (!missingGates.isEmpty()) {
            summary.append(" missing=").append(missingGates);
        }
        if (!failedGates.isEmpty()) {
            summary.append(" failed=").append(failedGates);
        }
        return new GateVerificationResult(
                mode,
                passed,
                independentReviewApproved,
                normalizedRequired,
                passedGates,
                missingGates,
                failedGates,
                summary.toString()
        );
    }

    static GateVerificationResult evaluateParamsGates(ExecutionMode mode, ObjectNode params) {
        if (params == null) {
            return null;
        }
        boolean enforceGates = params.path("enforceGates").asBoolean(false);
        if (!enforceGates && !params.has("requiredGates") && !params.has("gateEvidence")
                && !params.has("independentReviewApproved")) {
            return null;
        }
        List<String> required = new ArrayList<String>();
        JsonNode reqNode = params.get("requiredGates");
        if (reqNode != null && reqNode.isArray()) {
            for (JsonNode n : reqNode) {
                String g = safeTrim(n.asText(null));
                if (g != null) {
                    required.add(g);
                }
            }
        }
        Map<String, Boolean> evidence = new LinkedHashMap<String, Boolean>();
        JsonNode evNode = params.get("gateEvidence");
        if (evNode != null && evNode.isObject()) {
            java.util.Iterator<Map.Entry<String, JsonNode>> it = evNode.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                if (entry.getValue() != null && entry.getValue().isBoolean()) {
                    evidence.put(entry.getKey(), Boolean.valueOf(entry.getValue().asBoolean()));
                }
            }
        }
        boolean reviewApproved = params.path("independentReviewApproved").asBoolean(false);
        return verifyEquivalentGates(mode, required, evidence, reviewApproved);
    }

    static void registerTemporaryResource(String runId,
                                          String resourceId,
                                          String resourceType,
                                          String ownerRole,
                                          Runnable releaser) {
        String key = safeTrim(runId);
        String rid = safeTrim(resourceId);
        if (key == null || rid == null) {
            return;
        }
        RunResourceState state = getOrCreateRunState(key);
        synchronized (state) {
            if (state.reclaimed) {
                state.reclaimed = false;
            }
            state.handles.add(new ResourceHandle(
                    rid,
                    safeTrim(resourceType) == null ? "temp-resource" : resourceType.trim(),
                    safeTrim(ownerRole),
                    releaser
            ));
        }
    }

    static void registerTemporaryWorkdir(String runId, String resourceId, String ownerRole, final Path workdir) {
        if (workdir == null) {
            return;
        }
        registerTemporaryResource(runId, resourceId, "temp-workdir", ownerRole, new Runnable() {
            @Override
            public void run() {
                deleteDirectoryQuietly(workdir);
            }
        });
    }

    /**
     * Deterministically reclaims all registered temporary resources (leases, workdirs, subagent handles)
     * for {@code runId}. Idempotent across repeated calls.
     */
    static CleanupReport reclaimTemporaryResources(String runId) {
        String key = safeTrim(runId);
        if (key == null) {
            return new CleanupReport("", 0, Collections.<String>emptyList(), true, Collections.<String>emptyList());
        }
        RunResourceState state = RUN_RESOURCES.get(key);
        if (state == null) {
            return new CleanupReport(key, 0, Collections.<String>emptyList(), true, Collections.<String>emptyList());
        }
        synchronized (state) {
            if (state.reclaimed && state.handles.isEmpty()) {
                return new CleanupReport(key, 0, Collections.<String>emptyList(), true, Collections.<String>emptyList());
            }
            List<ResourceHandle> toReclaim = new ArrayList<ResourceHandle>(state.handles);
            state.handles.clear();
            List<String> reclaimedNow = new ArrayList<String>();
            List<String> failed = new ArrayList<String>();
            for (ResourceHandle handle : toReclaim) {
                try {
                    if (handle.releaser != null) {
                        handle.releaser.run();
                    }
                    reclaimedNow.add(handle.resourceId);
                    state.reclaimedIds.add(handle.resourceId);
                    if (handle.ownerRole != null) {
                        List<String> roleList = state.reclaimedByRole.get(handle.ownerRole);
                        if (roleList == null) {
                            roleList = new ArrayList<String>();
                            state.reclaimedByRole.put(handle.ownerRole, roleList);
                        }
                        roleList.add(handle.resourceId);
                    }
                } catch (RuntimeException ex) {
                    failed.add(handle.resourceId + ": " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
                }
            }
            state.reclaimed = true;
            return new CleanupReport(key, reclaimedNow.size(), reclaimedNow, false, failed);
        }
    }

    static List<String> getReclaimedResourcesForRole(String runId, String role) {
        String key = safeTrim(runId);
        if (key == null) {
            return Collections.emptyList();
        }
        RunResourceState state = RUN_RESOURCES.get(key);
        if (state == null) {
            return Collections.emptyList();
        }
        synchronized (state) {
            if (role != null) {
                List<String> specific = state.reclaimedByRole.get(role.trim());
                if (specific != null && !specific.isEmpty()) {
                    return Collections.unmodifiableList(new ArrayList<String>(specific));
                }
            }
            return Collections.unmodifiableList(new ArrayList<String>(state.reclaimedIds));
        }
    }

    static int activeTemporaryResourceCount(String runId) {
        String key = safeTrim(runId);
        if (key == null) {
            return 0;
        }
        RunResourceState state = RUN_RESOURCES.get(key);
        if (state == null) {
            return 0;
        }
        synchronized (state) {
            return state.handles.size();
        }
    }

    static void clearRunTracking(String runId) {
        String key = safeTrim(runId);
        if (key != null) {
            RUN_RESOURCES.remove(key);
        }
    }

    /**
     * Produces a safe deep copy of a {@link SquadDefinition} with API keys, bearer/secret tokens,
     * auth headers, private local workspace paths, and personal/private memory context stripped.
     */
    static SquadDefinition sanitizeSquadDefinitionForSave(SquadDefinition source) {
        if (source == null) {
            throw new IllegalArgumentException("SquadDefinition must not be null");
        }
        SquadDefinition clean = new SquadDefinition();
        clean.id = safeTrim(source.id);
        clean.name = safeTrim(source.name);
        clean.displayName = sanitizeStringValue(source.displayName);
        clean.description = sanitizeStringValue(source.description);
        clean.scopeKey = isSensitiveOrPrivateValue(source.scopeKey) ? null : safeTrim(source.scopeKey);
        clean.leaderAgentId = safeTrim(source.leaderAgentId);
        clean.defaultLeaderTurnBudget = Math.max(1, source.defaultLeaderTurnBudget);
        clean.reviewPolicy = sanitizeStringValue(source.reviewPolicy);
        clean.workspacePath = null;
        clean.privateContext = null;
        if (source.memberAgentIds != null) {
            for (String m : source.memberAgentIds) {
                String trimmed = safeTrim(m);
                if (trimmed != null) {
                    clean.memberAgentIds.add(trimmed);
                }
            }
        }
        if (source.requiredTags != null) {
            for (String tag : source.requiredTags) {
                String trimmed = safeTrim(tag);
                if (trimmed != null && !isSensitiveOrPrivateValue(trimmed)) {
                    clean.requiredTags.add(trimmed);
                }
            }
        }
        if (source.headers != null) {
            for (Map.Entry<String, String> entry : source.headers.entrySet()) {
                if (!isSensitiveKey(entry.getKey()) && !isPrivateContextKey(entry.getKey())
                        && !isSensitiveOrPrivateValue(entry.getValue())) {
                    clean.headers.put(entry.getKey(), entry.getValue());
                }
            }
        }
        if (source.env != null) {
            for (Map.Entry<String, String> entry : source.env.entrySet()) {
                if (!isSensitiveKey(entry.getKey()) && !isPrivateContextKey(entry.getKey())
                        && !isSensitiveOrPrivateValue(entry.getValue())) {
                    clean.env.put(entry.getKey(), entry.getValue());
                }
            }
        }
        clean.personalMemory = new LinkedHashMap<String, Object>();
        clean.metadata = sanitizeMap(source.metadata);
        return clean;
    }

    /**
     * Produces a sanitized copy of a {@link SquadPackageManifest} safe for persisting or sharing.
     */
    static SquadPackageManifest sanitizeSquadManifestForSave(SquadPackageManifest source) {
        if (source == null) {
            throw new IllegalArgumentException("SquadPackageManifest must not be null");
        }
        List<String> cleanTags = new ArrayList<String>();
        if (source.getRequiredTags() != null) {
            for (String tag : source.getRequiredTags()) {
                String trimmed = safeTrim(tag);
                if (trimmed != null && !isSensitiveOrPrivateValue(trimmed)) {
                    cleanTags.add(trimmed);
                }
            }
        }
        return source.toBuilder()
                .displayName(sanitizeStringValue(source.getDisplayName()))
                .description(sanitizeStringValue(source.getDescription()))
                .scopeKey(isSensitiveOrPrivateValue(source.getScopeKey()) ? null : safeTrim(source.getScopeKey()))
                .reviewPolicy(sanitizeStringValue(source.getReviewPolicy()))
                .requiredTags(cleanTags)
                .metadata(sanitizeMap(source.getMetadata()))
                .build();
    }

    static Map<String, Object> sanitizeMap(Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            String key = entry.getKey();
            if (key == null || isSensitiveKey(key) || isPrivateContextKey(key)) {
                continue;
            }
            Object sanitized = sanitizeObject(entry.getValue());
            if (sanitized != null) {
                out.put(key, sanitized);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Object sanitizeObject(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String) {
            String str = (String) value;
            if (isSensitiveOrPrivateValue(str)) {
                return null;
            }
            return str;
        }
        if (value instanceof Map) {
            return sanitizeMap((Map<String, Object>) value);
        }
        if (value instanceof List) {
            List<Object> cleanList = new ArrayList<Object>();
            for (Object item : (List<?>) value) {
                Object cleaned = sanitizeObject(item);
                if (cleaned != null) {
                    cleanList.add(cleaned);
                }
            }
            return cleanList;
        }
        return value;
    }

    private static String sanitizeStringValue(String value) {
        String trimmed = safeTrim(value);
        if (trimmed == null) {
            return null;
        }
        if (SECRET_VALUE_PATTERN.matcher(trimmed).find() || PRIVATE_PATH_PATTERN.matcher(trimmed).find()) {
            return null;
        }
        return trimmed;
    }

    static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String norm = key.trim().toLowerCase(Locale.ROOT);
        if (SENSITIVE_KEY_TOKENS.contains(norm)) {
            return true;
        }
        String compact = norm.replace("-", "").replace("_", "");
        for (String token : SENSITIVE_KEY_TOKENS) {
            String compactToken = token.replace("-", "").replace("_", "");
            if (compact.contains(compactToken)) {
                return true;
            }
        }
        return false;
    }

    static boolean isPrivateContextKey(String key) {
        if (key == null) {
            return false;
        }
        String norm = key.trim().toLowerCase(Locale.ROOT);
        if (PRIVATE_CONTEXT_KEYS.contains(norm)) {
            return true;
        }
        String compact = norm.replace("-", "").replace("_", "");
        return compact.contains("privatecontext")
                || compact.contains("personalmemory")
                || compact.contains("privatememory")
                || compact.contains("workspacepath")
                || compact.contains("personalnotes")
                || compact.contains("privatenotes");
    }

    static boolean isSensitiveOrPrivateValue(String value) {
        if (value == null || value.trim().isEmpty()) {
            return false;
        }
        return SECRET_VALUE_PATTERN.matcher(value).find() || PRIVATE_PATH_PATTERN.matcher(value).find();
    }

    private static RunResourceState getOrCreateRunState(String runId) {
        RunResourceState existing = RUN_RESOURCES.get(runId);
        if (existing != null) {
            return existing;
        }
        RunResourceState created = new RunResourceState();
        RunResourceState raced = RUN_RESOURCES.putIfAbsent(runId, created);
        if (raced != null) {
            return raced;
        }
        RUN_ORDER.add(runId);
        evictExcessRunStates();
        return created;
    }

    private static void evictExcessRunStates() {
        while (RUN_RESOURCES.size() > MAX_TRACKED_RUNS) {
            String oldest = RUN_ORDER.poll();
            if (oldest == null) {
                break;
            }
            RunResourceState candidate = RUN_RESOURCES.get(oldest);
            if (candidate != null) {
                synchronized (candidate) {
                    if (candidate.reclaimed && candidate.handles.isEmpty()) {
                        RUN_RESOURCES.remove(oldest, candidate);
                    }
                }
            }
        }
    }

    private static void deleteDirectoryQuietly(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup of temp workdir.
        }
    }

    private static boolean hasNonBlank(ObjectNode node, String field) {
        return node != null && node.has(field) && safeTrim(node.path(field).asText(null)) != null;
    }

    private static String safeTrim(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
