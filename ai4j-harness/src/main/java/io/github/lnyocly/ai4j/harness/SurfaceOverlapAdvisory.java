package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure advisory cross-task or cross-edge write-surface overlap signal derived from
 * read-only ledger projections (zero DB schema migrations, zero WAL events, zero locks).
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class SurfaceOverlapAdvisory {

    public static final String CONFIDENCE_HIGH = "high";
    public static final String CONFIDENCE_MEDIUM = "medium";
    public static final String CONFIDENCE_LOW = "low";

    public static final String SOURCE_WORKTREE_DIRTY = "worktree_dirty";
    public static final String SOURCE_SUBMIT_BUNDLE = "submit_bundle";
    public static final String SOURCE_BRANCH_DIFF = "branch_diff";
    public static final String SOURCE_ACTIVE_PLAN = "active_plan";
    public static final String SOURCE_TOKEN_HINT = "token_hint";

    private String taskId;
    private String title;
    private String status;
    private String nodeId;

    private String targetTaskId;
    private String targetTitle;
    private String targetStatus;
    private String targetNodeId;

    @Builder.Default
    private List<String> paths = new ArrayList<String>();

    /** {@code high} (exact business file), {@code medium} (directory prefix), or {@code low} (hotspot manifest / token hint). */
    @Builder.Default
    private String confidence = CONFIDENCE_HIGH;

    /** {@code worktree_dirty}, {@code submit_bundle}, {@code branch_diff}, {@code active_plan}, or {@code token_hint}. */
    @Builder.Default
    private String source = SOURCE_ACTIVE_PLAN;

    /** Non-zero when matched by zero-LLM token overlap during pre-create preview. */
    private int tokenOverlapScore;

    public SurfaceOverlapAdvisory copy() {
        return HarnessJson.copy(this, SurfaceOverlapAdvisory.class);
    }
}
