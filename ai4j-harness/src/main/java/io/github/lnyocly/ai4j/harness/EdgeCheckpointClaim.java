package io.github.lnyocly.ai4j.harness;

/** Projects the bound checkpoint summary only onto the outgoing Edge claim, never the stored input. */
final class EdgeCheckpointClaim {
    private EdgeCheckpointClaim() {
    }

    static ExecutionRecord from(HarnessIncrementalStore.WriteContext ctx, ExecutionRecord execution, String nodeId) {
        ExecutionRecord claim = execution.copy();
        String id = HarnessSupport.trimToNull(claim.getCheckpointId());
        if (nodeId == null || claim.reviewExecution() || id == null) return claim;

        HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_CHECKPOINT, id);
        CheckpointRecord saved = row == null ? null : row.decode(CheckpointRecord.class);
        if (saved == null || !id.equals(saved.getCheckpointId())
                || !claim.getExecutionId().equals(saved.getExecutionId())
                || !HarnessSupport.safeEquals(claim.getTaskId(), saved.getTaskId())
                || HarnessSupport.trimToNull(saved.getSummary()) == null) {
            // Edge rejects a checkpoint ID without a matching summary before invoking the model.
            return claim;
        }
        String input = claim.getInputSummary() == null ? "" : claim.getInputSummary();
        claim.setInputSummary(input + "\n\nHub checkpoint for " + claim.getExecutionId() + ": "
                + id + "\n" + saved.getSummary());
        return claim;
    }
}
