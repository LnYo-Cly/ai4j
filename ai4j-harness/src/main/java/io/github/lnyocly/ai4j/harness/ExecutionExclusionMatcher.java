package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Shared canonical actor and node exclusion matcher enforcing the no-self-review
 * invariant across {@link HarnessLeaseCoordinator}, {@link JdbcHarnessStore},
 * {@link io.github.lnyocly.ai4j.harness.fleet.FleetCenterService}, and
 * {@link io.github.lnyocly.ai4j.harness.dispatch.HarnessDispatchService}.
 */
public final class ExecutionExclusionMatcher {

    private static final String[] ACTOR_PREFIXES = new String[]{
            "human:", "owner:", "agent:", "worker:", "user:",
            "fleet-node:", "fleet-worker:", "edge-worker:"
    };

    private static final String[] NODE_WORKER_PREFIXES = new String[]{
            "edge-worker:", "fleet-worker:", "fleet-node:"
    };

    private ExecutionExclusionMatcher() {
    }

    /** Strips known actor prefixes and returns a trimmed lowercase canonical identifier. */
    public static String canonicalActorKey(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String prefix : ACTOR_PREFIXES) {
            if (lower.startsWith(prefix)) {
                String rest = lower.substring(prefix.length()).trim();
                return rest.isEmpty() ? null : rest;
            }
        }
        return lower;
    }

    /** Returns true when two actor strings represent the same actor (exact or prefix-stripped). */
    public static boolean sameActor(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        String a = left.trim();
        String b = right.trim();
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        if (a.equalsIgnoreCase(b)) {
            return true;
        }
        String canonA = canonicalActorKey(a);
        String canonB = canonicalActorKey(b);
        return canonA != null && canonA.equals(canonB);
    }

    /** Extracts a fleet node id when {@code workerId} uses a standard node-worker prefix. */
    public static String extractNodeIdFromWorkerId(String workerId) {
        String trimmed = HarnessSupport.trimToNull(workerId);
        if (trimmed == null) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String prefix : NODE_WORKER_PREFIXES) {
            if (lower.startsWith(prefix)) {
                String rest = trimmed.substring(prefix.length()).trim();
                if (rest.isEmpty()) {
                    return null;
                }
                int colon = rest.indexOf(':');
                String node = colon >= 0 ? rest.substring(0, colon).trim() : rest;
                return node.isEmpty() ? null : node;
            }
        }
        return null;
    }

    /** Returns true if the given claimant (node/worker/actor/AuthContext) is excluded by {@code execution}. */
    public static boolean isExcluded(ExecutionRecord execution,
                                     String nodeId,
                                     String workerId,
                                     String explicitActorId) {
        if (execution == null) {
            return false;
        }
        List<String> excludedNodes = execution.getExcludedNodeIds();
        if (excludedNodes != null && !excludedNodes.isEmpty()) {
            Set<String> claimantNodes = collectNodeTerms(nodeId, workerId);
            if (!claimantNodes.isEmpty()) {
                for (String excluded : excludedNodes) {
                    String normalized = normalizeLower(excluded);
                    if (normalized != null && claimantNodes.contains(normalized)) {
                        return true;
                    }
                }
            }
        }
        List<String> excludedActors = execution.getExcludedActors();
        if (excludedActors != null && !excludedActors.isEmpty()) {
            Set<String> claimantActors = collectActorTerms(workerId, explicitActorId);
            if (!claimantActors.isEmpty()) {
                for (String excluded : excludedActors) {
                    String exact = normalizeLower(excluded);
                    String canonical = canonicalActorKey(excluded);
                    if ((exact != null && claimantActors.contains(exact))
                            || (canonical != null && claimantActors.contains(canonical))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Lowercase node terms (explicit nodeId + worker-derived nodeId) for SQL JSONB matching. */
    public static List<String> buildSqlExcludedNodeTerms(String nodeId, String workerId) {
        return new ArrayList<String>(collectNodeTerms(nodeId, workerId));
    }

    /** Lowercase exact and canonical actor terms (worker + explicit actor + AuthContext) for SQL JSONB matching. */
    public static List<String> buildSqlExcludedActorTerms(String workerId, String explicitActorId) {
        return new ArrayList<String>(collectActorTerms(workerId, explicitActorId));
    }

    private static Set<String> collectNodeTerms(String nodeId, String workerId) {
        Set<String> terms = new LinkedHashSet<String>();
        addLower(terms, nodeId);
        addLower(terms, extractNodeIdFromWorkerId(workerId));
        AuthPrincipal principal = AuthContext.currentPrincipal();
        if (principal != null) {
            addLower(terms, principal.getNodeId());
        }
        return terms;
    }

    private static Set<String> collectActorTerms(String workerId, String explicitActorId) {
        Set<String> terms = new LinkedHashSet<String>();
        addActorVariants(terms, workerId);
        addActorVariants(terms, explicitActorId);
        AuthPrincipal principal = AuthContext.currentPrincipal();
        if (principal != null) {
            addActorVariants(terms, principal.getPrincipalId());
            HarnessActor actor = principal.toHarnessActor();
            if (actor != null) {
                addActorVariants(terms, actor.getId());
                addActorVariants(terms, HarnessSupport.actorKey(actor, null));
            }
        }
        return terms;
    }

    private static void addActorVariants(Set<String> target, String raw) {
        String lower = normalizeLower(raw);
        if (lower != null) {
            target.add(lower);
        }
        String canonical = canonicalActorKey(raw);
        if (canonical != null) {
            target.add(canonical);
        }
    }

    private static void addLower(Set<String> target, String raw) {
        String lower = normalizeLower(raw);
        if (lower != null) {
            target.add(lower);
        }
    }

    private static String normalizeLower(String raw) {
        String trimmed = HarnessSupport.trimToNull(raw);
        return trimmed == null ? null : trimmed.toLowerCase(Locale.ROOT);
    }
}
