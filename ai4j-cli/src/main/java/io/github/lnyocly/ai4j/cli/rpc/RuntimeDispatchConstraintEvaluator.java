package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.fleet.RuntimeAccountHealthState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.enabledOf;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.firstNonBlank;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.isBuiltin;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.maxConcurrentOf;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.poolGroupOf;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.safeTrim;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.tagsOf;
import static io.github.lnyocly.ai4j.cli.rpc.RuntimePoolFailureClassifier.tierOf;

/**
 * Pure stateless constraint evaluator and sanitizer for {@link RuntimeDispatchGuard}.
 *
 * <p>Evaluates runtime candidates strictly against whitelist, project channel isolation,
 * model/profile allow-lists, permission mode, isolation mode, capability tags, tier,
 * readiness/quota health, and per-instance concurrency without ever silently falling back
 * to an unauthorized or unrestricted instance.</p>
 */
final class RuntimeDispatchConstraintEvaluator {

    private static final Set<String> UNREADY_PROBE_HEALTH = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("blocked", "offline", "error", "unhealthy", "unavailable", "failed")
    ));

    private RuntimeDispatchConstraintEvaluator() {
    }

    static final class EffectiveConstraints {
        final Set<String> allowedModels;
        final Set<String> allowedProfiles;
        final Set<String> allowedRuntimeIds;
        final String requiredPermissionMode;
        final String requiredIsolationMode;
        final List<String> requiredCapabilities;
        final int minTier;
        final boolean policyConflict;
        final String policyConflictDetail;

        private EffectiveConstraints(Set<String> allowedModels, Set<String> allowedProfiles,
                                     Set<String> allowedRuntimeIds, String requiredPermissionMode,
                                     String requiredIsolationMode, List<String> requiredCapabilities,
                                     int minTier, boolean policyConflict, String policyConflictDetail) {
            this.allowedModels = allowedModels;
            this.allowedProfiles = allowedProfiles;
            this.allowedRuntimeIds = allowedRuntimeIds;
            this.requiredPermissionMode = requiredPermissionMode;
            this.requiredIsolationMode = requiredIsolationMode;
            this.requiredCapabilities = requiredCapabilities;
            this.minTier = minTier;
            this.policyConflict = policyConflict;
            this.policyConflictDetail = policyConflictDetail;
        }

        static EffectiveConstraints merge(RuntimeDispatchGuard.DispatchRequest req,
                                          RuntimeDispatchGuard.AgentModelPolicy policy) {
            if (policy == null) {
                return new EffectiveConstraints(req.allowedModels, req.allowedProfiles, req.allowedRuntimeIds,
                        req.requiredPermissionMode, req.requiredIsolationMode, req.requiredCapabilities,
                        req.minTier, false, null);
            }
            Set<String> models = intersectOrSingle(policy.getAllowedModels(), req.allowedModels);
            boolean conflict = !policy.getAllowedModels().isEmpty() && !req.allowedModels.isEmpty() && models.isEmpty();
            String conflictDetail = conflict
                    ? "Requested allowedModels has no intersection with Worker policy allowedModels." : null;

            Set<String> profiles = intersectOrSingle(policy.getAllowedProfiles(), req.allowedProfiles);
            if (!conflict && !policy.getAllowedProfiles().isEmpty() && !req.allowedProfiles.isEmpty() && profiles.isEmpty()) {
                conflict = true;
                conflictDetail = "Requested allowedProfiles has no intersection with Worker policy allowedProfiles.";
            }

            Set<String> rtIds = intersectOrSingle(policy.getAllowedRuntimeIds(), req.allowedRuntimeIds);
            if (!conflict && !policy.getAllowedRuntimeIds().isEmpty() && !req.allowedRuntimeIds.isEmpty() && rtIds.isEmpty()) {
                conflict = true;
                conflictDetail = "Requested allowedRuntimeIds has no intersection with Worker policy allowedRuntimeIds.";
            }

            String perm = firstNonBlank(req.requiredPermissionMode, policy.getRequiredPermissionMode());
            if (!conflict && policy.getRequiredPermissionMode() != null && req.requiredPermissionMode != null
                    && !isPermissionEqualOrStricter(req.requiredPermissionMode, policy.getRequiredPermissionMode())) {
                conflict = true;
                conflictDetail = "Requested permissionMode '" + req.requiredPermissionMode
                        + "' cannot widen Worker policy permissionMode '" + policy.getRequiredPermissionMode() + "'.";
            }

            String iso = firstNonBlank(req.requiredIsolationMode, policy.getRequiredIsolationMode());
            if (!conflict && "isolated".equals(policy.getRequiredIsolationMode())
                    && req.requiredIsolationMode != null && !"isolated".equals(req.requiredIsolationMode)) {
                conflict = true;
                conflictDetail = "Requested isolationMode '" + req.requiredIsolationMode
                        + "' cannot relax Worker policy isolationMode 'isolated'.";
            }

            List<String> caps = new ArrayList<String>(policy.getRequiredCapabilities());
            caps.addAll(req.requiredCapabilities);
            int tier = Math.max(policy.getMinTier(), req.minTier);
            return new EffectiveConstraints(models, profiles, rtIds, perm, iso, immutableCleanList(caps),
                    tier, conflict, conflictDetail);
        }

        private static Set<String> intersectOrSingle(Set<String> policySet, Set<String> reqSet) {
            if (policySet.isEmpty()) return reqSet;
            if (reqSet.isEmpty()) return policySet;
            Set<String> out = new LinkedHashSet<String>();
            for (String item : reqSet) {
                if (policySet.contains(item)) out.add(item);
            }
            return Collections.unmodifiableSet(out);
        }
    }

    static List<Map<String, Object>> evaluateCandidate(Map<String, Object> cand,
                                                       RuntimeDispatchGuard.DispatchRequest req,
                                                       EffectiveConstraints eff,
                                                       boolean whitelistActive,
                                                       boolean channelRestricted,
                                                       ProjectIsolationPolicyStore projectPolicy,
                                                       String activeWorkspaceProfile,
                                                       RuntimePoolRouter router,
                                                       long now) {
        List<Map<String, Object>> misses = new ArrayList<Map<String, Object>>();
        String id = safeTrim(cand.get("id"));
        String type = firstNonBlank(safeTrim(cand.get("runtimeType")), HarnessRuntimeOrchestrator.RUNTIME_SDK);
        String model = safeTrim(cand.get("model"));
        String profile = firstNonBlank(safeTrim(cand.get("profileName")), safeTrim(cand.get("providerProfile")));
        boolean builtin = isBuiltin(cand);

        if (id == null) {
            misses.add(constraintMap("INVALID_RUNTIME", "pool", "id", "Runtime entry is missing an id."));
            return misses;
        }
        if (whitelistActive && builtin) {
            misses.add(constraintMap("WHITELIST_REQUIRED", "whitelist", "whitelisted runtime",
                    "Built-in sdk-default is forbidden while Worker whitelist is active (D22)."));
        }
        if (whitelistActive && HarnessRuntimeOrchestrator.RUNTIME_SDK.equalsIgnoreCase(type)
                && !ProviderProfileRuntimeResolver.isWhitelistEntry(cand)) {
            misses.add(constraintMap("WHITELIST_REQUIRED", "whitelist", "whitelisted runtime",
                    "Runtime '" + id + "' is not authorized in the active Worker whitelist."));
        }
        if (channelRestricted && !projectPolicy.isRuntimeAllowed(cand, activeWorkspaceProfile)) {
            misses.add(constraintMap("PROJECT_CHANNEL_RESTRICTED", "channel", "project allowedChannels",
                    "Runtime '" + id + "' violates project channel isolation policy (D23)."));
        }
        if (req.requestedRuntimeId != null && !"auto".equalsIgnoreCase(req.requestedRuntimeId)
                && !req.allowFailover && !req.requestedRuntimeId.equals(id)) {
            misses.add(constraintMap("RUNTIME_ID_MISMATCH", "runtime", req.requestedRuntimeId,
                    "Only explicitly requested runtime '" + req.requestedRuntimeId + "' is allowed."));
        }
        if (!eff.allowedRuntimeIds.isEmpty() && !eff.allowedRuntimeIds.contains(id)) {
            misses.add(constraintMap("RUNTIME_NOT_ALLOWED", "whitelist", joinValues(eff.allowedRuntimeIds),
                    "Runtime '" + id + "' is not in allowedRuntimeIds."));
        }
        if (!eff.allowedProfiles.isEmpty()
                && (profile == null || !eff.allowedProfiles.contains(profile.toLowerCase(Locale.ROOT)))) {
            misses.add(constraintMap("PROFILE_NOT_ALLOWED", "whitelist", joinValues(eff.allowedProfiles),
                    "Runtime '" + id + "' profile '" + profile + "' is not in allowedProfiles."));
        }
        if (!eff.allowedModels.isEmpty()) {
            boolean anyAllowed = false;
            for (String enabledModel : HarnessRuntimePoolRoutes.enabledModelsOf(cand)) {
                if (eff.allowedModels.contains(enabledModel.toLowerCase(Locale.ROOT))) {
                    anyAllowed = true;
                    break;
                }
            }
            if (!anyAllowed) {
                misses.add(constraintMap("MODEL_NOT_ALLOWED", "model", joinValues(eff.allowedModels),
                        "Runtime '" + id + "' enabled models do not overlap with Worker allowedModels."));
            }
        }
        if (req.targetModel != null && !HarnessRuntimePoolRoutes.matchesModel(cand, req.targetModel)) {
            misses.add(constraintMap("TARGET_MODEL_MISMATCH", "model", req.targetModel,
                    "Runtime '" + id + "' does not allow dispatch for model '" + req.targetModel + "'."));
        }
        if (req.poolGroup != null && !req.poolGroup.equalsIgnoreCase(poolGroupOf(cand))) {
            misses.add(constraintMap("POOL_GROUP_MISMATCH", "pool", req.poolGroup,
                    "Runtime '" + id + "' belongs to pool '" + poolGroupOf(cand) + "'."));
        }
        if (req.runtimeType != null && !req.runtimeType.equalsIgnoreCase(type)) {
            misses.add(constraintMap("RUNTIME_TYPE_MISMATCH", "capability", req.runtimeType,
                    "Runtime '" + id + "' has type '" + type + "' instead of '" + req.runtimeType + "'."));
        }
        if (eff.requiredPermissionMode != null) {
            String candPerm = resolvePermissionMode(cand);
            if (!permissionSatisfies(candPerm, eff.requiredPermissionMode)) {
                misses.add(constraintMap("PERMISSION_MISMATCH", "permission", eff.requiredPermissionMode,
                        "Runtime '" + id + "' permissionMode '" + candPerm
                                + "' does not satisfy required '" + eff.requiredPermissionMode + "'."));
            }
        }
        if (eff.requiredIsolationMode != null) {
            String candIso = resolveIsolationMode(cand);
            if (!eff.requiredIsolationMode.equalsIgnoreCase(candIso)) {
                misses.add(constraintMap("ISOLATION_MISMATCH", "isolation", eff.requiredIsolationMode,
                        "Runtime '" + id + "' isolationMode '" + candIso
                                + "' does not satisfy required '" + eff.requiredIsolationMode + "'."));
            }
        }
        if (!eff.requiredCapabilities.isEmpty()) {
            List<String> missingCaps = findMissingCapabilities(cand, eff.requiredCapabilities);
            if (!missingCaps.isEmpty()) {
                misses.add(constraintMap("CAPABILITY_MISSING", "capability", joinValues(missingCaps),
                        "Runtime '" + id + "' lacks required capabilities: " + joinValues(missingCaps) + "."));
            }
        }
        if (eff.minTier > 0 && tierOf(cand) < eff.minTier) {
            misses.add(constraintMap("TIER_INSUFFICIENT", "capability", "tier>=" + eff.minTier,
                    "Runtime '" + id + "' tier " + tierOf(cand) + " is below required minTier " + eff.minTier + "."));
        }
        if (!enabledOf(cand)) {
            misses.add(constraintMap("INSTANCE_DISABLED", "availability", "enabled=true",
                    "Runtime '" + id + "' is disabled."));
        }
        String probeHealth = safeTrim(cand.get("health"));
        if (probeHealth != null && UNREADY_PROBE_HEALTH.contains(probeHealth.toLowerCase(Locale.ROOT))) {
            misses.add(constraintMap("INSTANCE_NOT_READY", "availability", "health=ready",
                    "Runtime '" + id + "' probe health is '" + probeHealth + "'."));
        }
        RuntimeAccountHealthState health = router.getHealthState(id);
        long cooldownUntil = router.getCooldownUntilEpochMs(id);
        if (!health.isRoutable(now, cooldownUntil)) {
            String code = health == RuntimeAccountHealthState.QUOTA_EXHAUSTED ? "QUOTA_EXHAUSTED"
                    : (health == RuntimeAccountHealthState.COOLDOWN_429 ? "RATE_LIMITED"
                    : (health == RuntimeAccountHealthState.AUTH_EXPIRED ? "AUTH_EXPIRED" : "CIRCUIT_OPEN"));
            misses.add(constraintMap(code, "quota_health", "healthState=HEALTHY",
                    "Runtime '" + id + "' is currently unavailable (" + health.name() + ")."));
        }
        int inFlight = router.getInFlightCount(id);
        int maxConc = maxConcurrentOf(cand);
        if (inFlight >= maxConc) {
            misses.add(constraintMap("INSTANCE_CONCURRENCY_FULL", "concurrency", "inFlight<" + maxConc,
                    "Runtime '" + id + "' concurrency slots are full (" + inFlight + "/" + maxConc + ")."));
        }
        return misses;
    }

    static Map<String, Object> sanitizeRuntimeSummary(Map<String, Object> cand,
                                                      RuntimePoolRouter router,
                                                      List<Map<String, Object>> mismatches) {
        String id = safeTrim(cand.get("id"));
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("id", id);
        if (safeTrim(cand.get("name")) != null) row.put("name", safeTrim(cand.get("name")));
        row.put("runtimeType", firstNonBlank(safeTrim(cand.get("runtimeType")), HarnessRuntimeOrchestrator.RUNTIME_SDK));
        if (safeTrim(cand.get("model")) != null) row.put("model", safeTrim(cand.get("model")));
        String prof = firstNonBlank(safeTrim(cand.get("profileName")), safeTrim(cand.get("providerProfile")));
        if (prof != null) row.put("profileName", prof);
        row.put("permissionMode", resolvePermissionMode(cand));
        row.put("isolationMode", resolveIsolationMode(cand));
        row.put("enabled", Boolean.valueOf(enabledOf(cand)));
        if (router != null && id != null) {
            row.put("healthState", router.getHealthState(id).name());
            row.put("inFlight", Integer.valueOf(router.getInFlightCount(id)));
        }
        row.put("maxConcurrent", Integer.valueOf(maxConcurrentOf(cand)));
        if (mismatches != null && !mismatches.isEmpty()) {
            List<String> codes = new ArrayList<String>(mismatches.size());
            for (Map<String, Object> mm : mismatches) {
                codes.add(String.valueOf(mm.get("code")));
            }
            row.put("mismatchReasons", codes);
        }
        return row;
    }

    static int permissionRank(String mode) {
        if ("read-only".equals(mode)) return 0;
        if ("safe".equals(mode)) return 1;
        if ("auto".equals(mode)) return 2;
        if ("unrestricted".equals(mode)) return 3;
        return -1;
    }

    static boolean isPermissionEqualOrStricter(String requestedPermission, String policyPermission) {
        if (policyPermission == null || requestedPermission == null) return true;
        if (policyPermission.equalsIgnoreCase(requestedPermission)) return true;
        int reqRank = permissionRank(requestedPermission);
        int polRank = permissionRank(policyPermission);
        return reqRank >= 0 && polRank >= 0 && reqRank <= polRank;
    }

    static boolean permissionSatisfies(String candidatePermission, String requiredPermission) {
        if (requiredPermission == null) return true;
        if (candidatePermission == null) return false;
        if ("read-only".equals(requiredPermission)) return "read-only".equals(candidatePermission);
        if ("safe".equals(requiredPermission)) return "safe".equals(candidatePermission);
        if ("auto".equals(requiredPermission)) {
            return "auto".equals(candidatePermission) || "unrestricted".equals(candidatePermission);
        }
        return requiredPermission.equalsIgnoreCase(candidatePermission);
    }

    static String resolvePermissionMode(Map<String, Object> cand) {
        String explicit = normalizePermission(safeTrim(cand.get("permissionMode")));
        if (explicit != null) return explicit;
        if (isBuiltin(cand)) return "unrestricted";
        String type = safeTrim(cand.get("runtimeType"));
        return HarnessRuntimeOrchestrator.RUNTIME_ACP.equalsIgnoreCase(type) ? "safe" : "unrestricted";
    }

    static String resolveIsolationMode(Map<String, Object> cand) {
        String explicit = normalizeIsolation(safeTrim(cand.get("isolationMode")));
        if (explicit != null) return explicit;
        String type = safeTrim(cand.get("runtimeType"));
        return HarnessRuntimeOrchestrator.RUNTIME_ACP.equalsIgnoreCase(type) ? "isolated" : "shared";
    }

    static String buildWaitingReason(RuntimeDispatchGuard.DispatchKind kind, List<Map<String, Object>> unmet) {
        List<String> codes = new ArrayList<String>(unmet.size());
        for (Map<String, Object> u : unmet) {
            Object code = u.get("code");
            if (code != null && !codes.contains(String.valueOf(code))) {
                codes.add(String.valueOf(code));
            }
        }
        return "No eligible ready runtime instance satisfies " + kind.name()
                + " constraints (" + joinValues(codes) + "); dispatch placed in WAITING_RESOURCE queue.";
    }

    static void addUnmet(Map<String, Map<String, Object>> target,
                         String code, String dimension, String required, String detail) {
        String key = code + "::" + required;
        if (!target.containsKey(key)) {
            target.put(key, constraintMap(code, dimension, required, detail));
        }
    }

    static Map<String, Object> constraintMap(String code, String dimension, String required, String detail) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("code", code);
        m.put("dimension", dimension);
        m.put("required", required);
        m.put("detail", detail);
        return m;
    }

    static String normalizePermission(String raw) {
        String t = safeTrim(raw);
        if (t == null) return null;
        String lower = t.toLowerCase(Locale.ROOT);
        return ("readonly".equals(lower) || "read_only".equals(lower)) ? "read-only" : lower;
    }

    static String normalizeIsolation(String raw) {
        String t = safeTrim(raw);
        return t == null ? null : t.toLowerCase(Locale.ROOT);
    }

    static Set<String> immutableLowerSet(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptySet();
        Set<String> out = new LinkedHashSet<String>();
        for (String s : raw) {
            String t = safeTrim(s);
            if (t != null) out.add(t.toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableSet(out);
    }

    static Set<String> immutableExactSet(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptySet();
        Set<String> out = new LinkedHashSet<String>();
        for (String s : raw) {
            String t = safeTrim(s);
            if (t != null) out.add(t);
        }
        return Collections.unmodifiableSet(out);
    }

    static List<String> immutableCleanList(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<String>();
        Set<String> seen = new HashSet<String>();
        for (String s : raw) {
            String t = safeTrim(s);
            if (t != null && seen.add(t.toLowerCase(Locale.ROOT))) {
                out.add(t);
            }
        }
        return Collections.unmodifiableList(out);
    }

    static String joinValues(Collection<String> values) {
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(v);
        }
        return sb.toString();
    }

    private static List<String> findMissingCapabilities(Map<String, Object> cand, List<String> required) {
        Set<String> available = new HashSet<String>();
        for (String tag : tagsOf(cand)) {
            available.add(tag.toLowerCase(Locale.ROOT));
        }
        Object rawCaps = cand.get("capabilities");
        if (rawCaps instanceof List) {
            for (Object item : (List<?>) rawCaps) {
                String c = safeTrim(item);
                if (c != null) available.add(c.toLowerCase(Locale.ROOT));
            }
        }
        List<String> missing = new ArrayList<String>();
        for (String req : required) {
            if (!available.contains(req.toLowerCase(Locale.ROOT))) {
                missing.add(req);
            }
        }
        return missing;
    }
}
