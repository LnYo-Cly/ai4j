package io.github.lnyocly.ai4j.ambient.ceo;

import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Result of evaluating whether a Resident CEO session must rotate. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ResidentCeoRotationResult {

    private boolean rotated;
    private String reason;
    private String previousSessionId;
    private String nextSessionId;
    /** Deterministic cold-start summary that carries over into the next session. */
    private String coldStartSummary;
    private ResidentCeoSessionState nextState;

    public static ResidentCeoRotationResult notRotated(String reason, ResidentCeoSessionState state) {
        return ResidentCeoRotationResult.builder()
                .rotated(false)
                .reason(reason)
                .previousSessionId(state == null ? null : state.getSessionId())
                .nextSessionId(state == null ? null : state.getSessionId())
                .nextState(state)
                .build();
    }
}
