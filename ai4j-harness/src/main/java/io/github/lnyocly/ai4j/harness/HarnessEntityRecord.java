package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Materialized entity projection row stored in {@code ai4j_harness_entities}
 * and {@code entities.json}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class HarnessEntityRecord {

    private String tenantId;
    private String harnessId;
    private String entityType;
    private String entityId;
    private long entityVersion;
    private String scopeKey;
    private String taskId;
    private String executionId;
    private String refId;
    private String status;
    private long updatedAtEpochMs;
    private String payloadJson;

    /** Legacy 7-argument constructor retained for binary/source compatibility. */
    public HarnessEntityRecord(String harnessId,
                               String entityType,
                               String entityId,
                               long entityVersion,
                               String status,
                               long updatedAtEpochMs,
                               String payloadJson) {
        this(null, harnessId, entityType, entityId, entityVersion,
                null, null, null, null, status, updatedAtEpochMs, payloadJson);
    }

    public <T> T decode(Class<T> type) {
        return payloadJson == null ? null : HarnessJson.fromJson(payloadJson, type);
    }

    public HarnessEntityRecord copy() {
        return new HarnessEntityRecord(tenantId, harnessId, entityType, entityId, entityVersion,
                scopeKey, taskId, executionId, refId, status, updatedAtEpochMs, payloadJson);
    }
}
