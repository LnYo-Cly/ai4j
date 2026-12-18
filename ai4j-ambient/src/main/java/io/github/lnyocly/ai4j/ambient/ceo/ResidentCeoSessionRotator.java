package io.github.lnyocly.ai4j.ambient.ceo;

import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic session rotation for a project-scoped Resident CEO.
 *
 * <p>Rotates when the session exceeds any profile budget: {@code maxIdleMs},
 * {@code maxInputTokens}, or {@code maxTurns}. The replacement session starts with a
 * deterministic cold-start summary derived only from the profile key and prior session
 * state, so the same inputs always yield the same summary.</p>
 */
public final class ResidentCeoSessionRotator {

    public static final String REASON_NONE = "within_budget";
    public static final String REASON_IDLE_EXCEEDED = "idle_budget_exceeded";
    public static final String REASON_INPUT_TOKENS_EXCEEDED = "input_token_budget_exceeded";
    public static final String REASON_TURNS_EXCEEDED = "turn_budget_exceeded";

    /** Evaluates rotation; when a budget is exceeded returns a fresh session with a cold-start summary. */
    public ResidentCeoRotationResult rotateIfNeeded(ResidentCeoProfile profile,
                                                    ResidentCeoSessionState state,
                                                    long nowEpochMs) {
        if (profile == null || state == null) {
            return ResidentCeoRotationResult.notRotated(REASON_NONE, state);
        }
        String reason = rotateReason(profile, state, nowEpochMs);
        if (reason == null) {
            return ResidentCeoRotationResult.notRotated(REASON_NONE, state);
        }
        ResidentCeoSessionState next = ResidentCeoSessionState.builder()
                .sessionId("session-" + Ambients.profileDigest(profile.key()) + "-" + (state.getTurns() + 1))
                .lastActivityEpochMs(nowEpochMs)
                .inputTokens(0L)
                .turns(0)
                .openRequestIds(new ArrayList<String>(state.getOpenRequestIds()))
                .recentNotes(new ArrayList<String>(state.getRecentNotes()))
                .build();
        return ResidentCeoRotationResult.builder()
                .rotated(true)
                .reason(reason)
                .previousSessionId(state.getSessionId())
                .nextSessionId(next.getSessionId())
                .coldStartSummary(buildColdStartSummary(profile, state, reason))
                .nextState(next)
                .build();
    }

    /** Forces a rotation regardless of budgets (used by an explicit operator session reset). */
    public ResidentCeoRotationResult rotateNow(ResidentCeoProfile profile,
                                               ResidentCeoSessionState state,
                                               long nowEpochMs,
                                               String reason) {
        if (profile == null || state == null) {
            return ResidentCeoRotationResult.notRotated(REASON_NONE, state);
        }
        ResidentCeoSessionState next = ResidentCeoSessionState.builder()
                .sessionId("session-" + Ambients.profileDigest(profile.key()) + "-" + (state.getTurns() + 1))
                .lastActivityEpochMs(nowEpochMs)
                .inputTokens(0L)
                .turns(0)
                .openRequestIds(new ArrayList<String>(state.getOpenRequestIds()))
                .recentNotes(new ArrayList<String>(state.getRecentNotes()))
                .build();
        return ResidentCeoRotationResult.builder()
                .rotated(true)
                .reason(reason)
                .previousSessionId(state.getSessionId())
                .nextSessionId(next.getSessionId())
                .coldStartSummary(buildColdStartSummary(profile, state, reason))
                .nextState(next)
                .build();
    }

    private static String rotateReason(ResidentCeoProfile profile,
                                       ResidentCeoSessionState state,
                                       long nowEpochMs) {
        if (profile.getMaxIdleMs() > 0L && state.getLastActivityEpochMs() > 0L
                && nowEpochMs - state.getLastActivityEpochMs() >= profile.getMaxIdleMs()) {
            return REASON_IDLE_EXCEEDED;
        }
        if (profile.getMaxInputTokens() > 0L && state.getInputTokens() >= profile.getMaxInputTokens()) {
            return REASON_INPUT_TOKENS_EXCEEDED;
        }
        if (profile.getMaxTurns() > 0 && state.getTurns() >= profile.getMaxTurns()) {
            return REASON_TURNS_EXCEEDED;
        }
        return null;
    }

    /** Builds a deterministic cold-start summary for the next session. */
    public String buildColdStartSummary(ResidentCeoProfile profile,
                                        ResidentCeoSessionState priorState,
                                        String rotationReason) {
        StringBuilder sb = new StringBuilder();
        sb.append("ResidentCEO[")
                .append(AmbientSupport.trimToNull(profile.getProjectId()))
                .append('/')
                .append(AmbientSupport.trimToNull(profile.getPersonId()))
                .append("] rotated=")
                .append(AmbientSupport.emptyToEmpty(rotationReason));
        sb.append(" priorSession=").append(AmbientSupport.emptyToEmpty(priorState.getSessionId()));
        sb.append(" turns=").append(priorState.getTurns());
        sb.append(" inputTokens=").append(priorState.getInputTokens());
        List<String> openIds = priorState.getOpenRequestIds();
        sb.append(" openRequests=");
        if (openIds == null || openIds.isEmpty()) {
            sb.append("none");
        } else {
            List<String> sorted = new ArrayList<String>(openIds);
            java.util.Collections.sort(sorted);
            for (int i = 0; i < sorted.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(AmbientSupport.emptyToEmpty(sorted.get(i)));
            }
        }
        List<String> notes = priorState.getRecentNotes();
        sb.append(" recentNotes=");
        if (notes == null || notes.isEmpty()) {
            sb.append("none");
        } else {
            for (int i = 0; i < notes.size(); i++) {
                if (i > 0) {
                    sb.append('|');
                }
                sb.append(AmbientSupport.emptyToEmpty(notes.get(i)));
            }
        }
        return sb.toString();
    }

    /** Internal digest helper to keep session ids stable and Java 8 compatible. */
    private static final class Ambients {
        static String profileDigest(String key) {
            String digest = AmbientSupport.sha256Hex(AmbientSupport.emptyToEmpty(key));
            return digest.substring(0, 12);
        }
    }
}
