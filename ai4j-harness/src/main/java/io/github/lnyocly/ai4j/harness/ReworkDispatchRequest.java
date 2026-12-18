package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Input envelope for dispatching a rework iteration from a {@code CHANGES_REQUESTED}
 * review carrying structured {@link ReviewFinding}s. The task branch and PR are
 * always reused; only the git progress and rebase inputs change per round.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ReworkDispatchRequest {

    private String taskId;
    private String executionId;
    private String reviewId;
    private String submissionId;
    private String branchName;
    private String prUrl;
    private String headCommitSha;
    private String baseCommitSha;
    private String originMainHeadSha;
    @Builder.Default
    private boolean rebaseRequired = false;
    @Builder.Default
    private List<ReviewFinding> findings = new ArrayList<ReviewFinding>();
    private String escalationTargetActorId;
}