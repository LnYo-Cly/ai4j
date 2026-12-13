package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Atomic, epoch-fenced continuation envelope bundling WIP Git commit SHA,
 * optional git bundle path, receipt references, worktree materialization
 * parameters, and stewardship epoch for peer handoff, checkpoint, and
 * human-confirmed force takeover.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ContinuationPacketRecord {

    public enum Status {
        CHECKPOINTED,
        HANDOFF_PENDING,
        ACCEPTED,
        TAKEN_OVER,
        SUPERSEDED,
        REVOKED
    }

    private String packetId;
    private String scopeKey;
    private String taskId;
    private String executionId;
    private String checkpointId;
    private String previousPacketId;
    private long stewardshipEpoch;
    private Status status;
    private HarnessActor fromActor;
    private HarnessActor toActor;
    private HarnessActor stewardActor;
    private HarnessActor confirmedByHuman;
    private String fromNodeId;
    private String toNodeId;
    private String workerId;
    private String leaseId;
    private long fencingToken;
    private String branchName;
    private String baseCommitSha;
    private String wipCommitSha;
    private String bundlePath;
    private WorktreeMaterializationSpec materializeWorktree;
    private String summary;
    private String reason;
    private String packetDigest;
    private long createdAtEpochMs;
    private long updatedAtEpochMs;
    private long acceptedAtEpochMs;
    private long takenOverAtEpochMs;
    @Builder.Default
    private long version = 1L;

    @Builder.Default
    private List<String> receiptRefs = new ArrayList<String>();

    @Builder.Default
    private List<String> evidenceIds = new ArrayList<String>();

    @Builder.Default
    private List<String> artifactIds = new ArrayList<String>();

    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

    public ContinuationPacketRecord copy() {
        return HarnessJson.copy(this, ContinuationPacketRecord.class);
    }

    public String computeCanonicalDigest() {
        Map<String, Object> canonical = new LinkedHashMap<String, Object>();
        canonical.put("packetId", packetId);
        canonical.put("taskId", taskId);
        canonical.put("executionId", executionId);
        canonical.put("checkpointId", checkpointId);
        canonical.put("previousPacketId", previousPacketId);
        canonical.put("stewardshipEpoch", Long.valueOf(stewardshipEpoch));
        canonical.put("status", status == null ? null : status.name());
        canonical.put("fromActor", fromActor == null ? null : fromActor.getId());
        canonical.put("toActor", toActor == null ? null : toActor.getId());
        canonical.put("stewardActor", stewardActor == null ? null : stewardActor.getId());
        canonical.put("workerId", workerId);
        canonical.put("leaseId", leaseId);
        canonical.put("fencingToken", Long.valueOf(fencingToken));
        canonical.put("branchName", branchName);
        canonical.put("baseCommitSha", baseCommitSha);
        canonical.put("wipCommitSha", wipCommitSha);
        canonical.put("bundlePath", bundlePath);
        canonical.put("receiptRefs", HarnessSupport.copyList(receiptRefs));
        canonical.put("evidenceIds", HarnessSupport.copyList(evidenceIds));
        canonical.put("artifactIds", HarnessSupport.copyList(artifactIds));
        canonical.put("summary", summary);
        canonical.put("reason", reason);
        return HarnessDigests.sha256Hex(HarnessJson.toJson(canonical));
    }

    /** Optional declarative specification describing how the receiving peer materializes a Git worktree. */
    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class WorktreeMaterializationSpec {
        private boolean enabled;
        private String targetWorktreePath;
        private String branchName;
        private String sourceBundlePath;
        private String baseCommitSha;
        private String wipCommitSha;
        private boolean cleanCheckout;

        public WorktreeMaterializationSpec copy() {
            return HarnessJson.copy(this, WorktreeMaterializationSpec.class);
        }
    }
}
