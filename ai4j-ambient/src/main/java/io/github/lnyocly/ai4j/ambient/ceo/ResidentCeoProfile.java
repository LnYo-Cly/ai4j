package io.github.lnyocly.ai4j.ambient.ceo;

import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Project-isolated Resident CEO profile keyed by {@code (projectId, personId)}.
 *
 * <p>A Resident CEO is always a read-only sandbox with MCP disabled. Profiles for different
 * projects or persons never share trusted senders, rotation budgets, or history.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ResidentCeoProfile {

    public static final long DEFAULT_MAX_IDLE_MS = 30L * 60L * 1000L;
    public static final long DEFAULT_MAX_INPUT_TOKENS = 200000L;
    public static final int DEFAULT_MAX_TURNS = 40;

    private String projectId;
    private String personId;
    @Builder.Default
    private boolean readOnly = true;
    @Builder.Default
    private boolean mcpDisabled = true;
    @Builder.Default
    private ResidentCeoPolicyMode policy = ResidentCeoPolicyMode.ADVISORY_ONLY;
    @Builder.Default
    private List<ResidentCeoTrustedSender> trustedSenders = new ArrayList<ResidentCeoTrustedSender>();
    @Builder.Default
    private long maxIdleMs = DEFAULT_MAX_IDLE_MS;
    @Builder.Default
    private long maxInputTokens = DEFAULT_MAX_INPUT_TOKENS;
    @Builder.Default
    private int maxTurns = DEFAULT_MAX_TURNS;

    /** Stable isolation key {@code ${projectId}:${personId}}. */
    public String key() {
        String project = AmbientSupport.trimToNull(projectId);
        String person = AmbientSupport.trimToNull(personId);
        return project + ":" + person;
    }

    public boolean hasIdentity() {
        return AmbientSupport.trimToNull(projectId) != null && AmbientSupport.trimToNull(personId) != null;
    }

    public boolean isReadOnlySandbox() {
        return readOnly && mcpDisabled;
    }

    /** Returns the matching trusted sender entry for {@code actorId}, or {@code null} when untrusted. */
    public ResidentCeoTrustedSender findTrustedSender(String actorId) {
        String target = AmbientSupport.trimToNull(actorId);
        if (target == null || trustedSenders == null) {
            return null;
        }
        for (ResidentCeoTrustedSender sender : trustedSenders) {
            if (sender != null && target.equals(AmbientSupport.trimToNull(sender.getActorId()))) {
                return sender;
            }
        }
        return null;
    }
}
