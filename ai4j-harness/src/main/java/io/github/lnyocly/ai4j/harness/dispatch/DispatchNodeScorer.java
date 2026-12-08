package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.RuntimeAccountHealthState;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Health-state eligibility checks, dynamic multi-signal node scoring, and deterministic
 * candidate ordering for {@link HarnessDispatchService}.
 */
public final class DispatchNodeScorer {

    public static final double INELIGIBLE_SCORE = -1000.0;

    private static final Comparator<DispatchCandidateMatch> CANDIDATE_COMPARATOR =
            new Comparator<DispatchCandidateMatch>() {
                @Override
                public int compare(DispatchCandidateMatch left, DispatchCandidateMatch right) {
                    if (left == null && right == null) {
                        return 0;
                    }
                    if (left == null) {
                        return 1;
                    }
                    if (right == null) {
                        return -1;
                    }
                    if (left.isEligible() != right.isEligible()) {
                        return left.isEligible() ? -1 : 1;
                    }
                    int scoreCmp = Double.compare(right.getScore(), left.getScore());
                    if (scoreCmp != 0) {
                        return scoreCmp;
                    }
                    int cap = Integer.compare(right.getRemainingCapacity(), left.getRemainingCapacity());
                    if (cap != 0) {
                        return cap;
                    }
                    int hb = Long.compare(right.getLastHeartbeatEpochMs(), left.getLastHeartbeatEpochMs());
                    if (hb != 0) {
                        return hb;
                    }
                    return String.valueOf(left.getNodeId()).compareTo(String.valueOf(right.getNodeId()));
                }
            };

    private DispatchNodeScorer() {
    }

    /**
     * Checks whether {@code node} is health-routable at {@code nowEpochMs}; if not,
     * appends {@code "NODE_" + state.name()} to {@code mismatchReasons}.
     */
    public static void checkHealthEligibility(FleetNodeRecord node,
                                              long nowEpochMs,
                                              List<String> mismatchReasons) {
        if (node == null || mismatchReasons == null) {
            return;
        }
        if (!node.isHealthRoutable(nowEpochMs)) {
            RuntimeAccountHealthState state = node.getHealthState() == null
                    ? RuntimeAccountHealthState.HEALTHY : node.getHealthState();
            mismatchReasons.add("NODE_" + state.name());
        }
    }

    /**
     * Computes a dynamic dispatch routing score combining weighted remaining capacity,
     * error rate / consecutive failure penalties, EMA latency penalty, quota factor,
     * affinity bonus, and deterministic anti-thundering-herd tie-break jitter.
     */
    public static double scoreCandidate(FleetNodeRecord node,
                                        DispatchCandidateQuery query,
                                        int remainingCapacity,
                                        int maxConcurrent) {
        if (node == null) {
            return INELIGIBLE_SCORE;
        }

        double capacityScore = Math.max(1, node.getWeight())
                * ((double) Math.max(0, remainingCapacity) / Math.max(1, maxConcurrent));

        double clampedErrorRate = Math.min(1.0, Math.max(0.0, node.getErrorRate()));
        int clampedFailures = Math.min(5, Math.max(0, node.getConsecutiveFailures()));
        double errorPenalty = clampedErrorRate * 80.0 + clampedFailures * 10.0;

        double latencyPenalty = Math.min(40.0, Math.max(0L, node.getEmaLatencyMs()) / 250.0);

        double quotaFactor = 0.0;
        int quotaRemaining = node.getQuotaRemaining();
        if (quotaRemaining == 0) {
            quotaFactor = -100.0;
        } else if (quotaRemaining > 0 && quotaRemaining < 10) {
            quotaFactor = -15.0;
        } else if (quotaRemaining >= 50) {
            quotaFactor = 5.0;
        }

        String scopeKey = query == null ? null : HarnessSupport.normalizeScope(query.getScopeKey());
        String agentId = query == null ? null : HarnessSupport.trimToNull(query.getAgentId());
        List<String> requiredTags = query == null ? null : query.getRequiredTags();

        double affinityBonus = hasAffinityMatch(node.getAffinityKeys(), scopeKey, agentId, requiredTags)
                ? 20.0 : 0.0;

        double jitter = computeDeterministicJitter(scopeKey, agentId, node.getNodeId());

        return capacityScore - errorPenalty - latencyPenalty + quotaFactor + affinityBonus + jitter;
    }

    /**
     * Sorts candidates by eligibility first, then {@code score DESC},
     * {@code remainingCapacity DESC}, {@code lastHeartbeatEpochMs DESC}, {@code nodeId ASC}.
     */
    public static void sortCandidates(List<DispatchCandidateMatch> matches) {
        if (matches == null || matches.size() <= 1) {
            return;
        }
        Collections.sort(matches, CANDIDATE_COMPARATOR);
    }

    private static boolean hasAffinityMatch(List<String> affinityKeys,
                                            String scopeKey,
                                            String agentId,
                                            List<String> requiredTags) {
        if (affinityKeys == null || affinityKeys.isEmpty()) {
            return false;
        }
        Set<String> normalizedKeys = new LinkedHashSet<String>();
        for (String key : affinityKeys) {
            String trimmed = HarnessSupport.trimToNull(key);
            if (trimmed != null) {
                normalizedKeys.add(trimmed);
            }
        }
        if (normalizedKeys.isEmpty()) {
            return false;
        }
        if (scopeKey != null && normalizedKeys.contains(scopeKey)) {
            return true;
        }
        if (agentId != null && normalizedKeys.contains(agentId)) {
            return true;
        }
        if (requiredTags != null) {
            for (String tag : requiredTags) {
                String trimmed = HarnessSupport.trimToNull(tag);
                if (trimmed != null && normalizedKeys.contains(trimmed)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double computeDeterministicJitter(String scopeKey, String agentId, String nodeId) {
        if (scopeKey == null && agentId == null) {
            return 0.0;
        }
        String seed = (scopeKey == null ? "" : scopeKey)
                + "|" + (agentId == null ? "" : agentId)
                + "|" + (nodeId == null ? "" : nodeId);
        int positiveHash = seed.hashCode() & 0x7fffffff;
        return (positiveHash % 501) / 1000.0;
    }
}
