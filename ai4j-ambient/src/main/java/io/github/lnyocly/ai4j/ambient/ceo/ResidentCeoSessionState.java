package io.github.lnyocly.ai4j.ambient.ceo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** Mutable counters defining one Resident CEO conversational session. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ResidentCeoSessionState {

    private String sessionId;
    private long lastActivityEpochMs;
    private long inputTokens;
    private int turns;
    @Builder.Default
    private List<String> openRequestIds = new ArrayList<String>();
    @Builder.Default
    private List<String> recentNotes = new ArrayList<String>();

    public void recordTurn(long inputTokenDelta, long nowEpochMs) {
        this.turns += 1;
        this.inputTokens += Math.max(0L, inputTokenDelta);
        this.lastActivityEpochMs = nowEpochMs;
    }
}
