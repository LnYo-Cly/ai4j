package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessJson;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Local pre-upload outcome guard: ensures execution outcomes (output text, checkpoint state,
 * metadata) never transmit plaintext credentials or private personal memory to the Hub.
 */
final class FleetEdgeOutcomeGuard {

    static final String BLOCKED_ERROR_PREFIX = "ZERO_CREDENTIAL_VIOLATION";

    private FleetEdgeOutcomeGuard() {
    }

    static HarnessExecutionOutcome guardOutcome(HarnessExecutionOutcome outcome) {
        if (outcome == null) return null;
        try {
            String json = HarnessJson.toJson(outcome);
            Map<String, Object> map = HarnessJson.parseMap(json);
            if (map != null) EdgeZeroCredentialGuard.validatePayload(map);
            Map<String, Object> state = outcome.getCheckpointState();
            if (state != null) EdgeZeroCredentialGuard.validatePayload(state);
            return outcome;
        } catch (EdgeZeroCredentialGuard.CredentialViolationException ex) {
            Map<String, Object> safeState = new LinkedHashMap<String, Object>();
            if (outcome.getCheckpointState() != null) {
                Object executedOn = outcome.getCheckpointState().get("executedOnNodeId");
                if (executedOn != null) safeState.put("executedOnNodeId", executedOn);
                Object kind = outcome.getCheckpointState().get("executionKind");
                if (kind != null) safeState.put("executionKind", kind);
            }
            safeState.put("blockedUpload", Boolean.TRUE);
            safeState.put("blockedReason", ex.getErrorCode());
            return HarnessExecutionOutcome.builder()
                    .executionId(outcome.getExecutionId())
                    .leaseId(outcome.getLeaseId())
                    .fencingToken(outcome.getFencingToken())
                    .status(ExecutionStatus.FAILED)
                    .error(BLOCKED_ERROR_PREFIX + ": blocked plaintext secret before Edge upload")
                    .outputText("[blocked locally: credential material detected in outcome]")
                    .checkpointSummary("Blocked by Edge ZeroCredentialGuard before upload")
                    .checkpointState(safeState)
                    .build();
        }
    }

    static void validateEventPayload(Map<String, Object> eventPayload) {
        if (eventPayload == null) return;
        EdgeZeroCredentialGuard.validatePayload(eventPayload);
    }
}
