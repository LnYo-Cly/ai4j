package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Actionable human-attention item rendered identically across GUI, TUI, and CLI
 * (open escalations, pending review/consent approvals, pending handoffs, blocked tasks).
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class NeedsYouItem {

    public enum Kind {
        ESCALATION,
        PENDING_CONSENT,
        PENDING_REVIEW,
        PENDING_HANDOFF,
        BLOCKED_TASK,
        FALSIFIED_DECISION,
        PENDING_NODE_APPROVAL
    }

    public enum Urgency {
        CRITICAL,
        HIGH,
        NORMAL,
        LOW
    }

    private String itemId;
    private Kind kind;
    private Urgency urgency;
    private String scopeKey;
    private String workId;
    private String taskId;
    private String executionId;
    private String entityRef;
    private String title;
    private String reason;
    private String recommendedAction;
    private long waitingSinceEpochMs;
    private long waitAgeMs;

    public NeedsYouItem copy() {
        return HarnessJson.copy(this, NeedsYouItem.class);
    }
}
