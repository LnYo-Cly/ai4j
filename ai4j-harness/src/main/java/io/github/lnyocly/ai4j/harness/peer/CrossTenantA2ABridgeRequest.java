package io.github.lnyocly.ai4j.harness.peer;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Outbound request for sending a cross-tenant collaboration message through the
 * allowlisted {@code ai4j-a2a} security bridge.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class CrossTenantA2ABridgeRequest {

    private String sourceTenantId;
    private String targetTenantId;
    private String targetAgentEndpoint;
    private String scope;
    private String sourceActorId;
    private String targetRecipientActorId;
    private String topic;
    private String messageType;
    private String body;
    @Builder.Default
    private Map<String, Object> payload = new LinkedHashMap<String, Object>();
    private String idempotencyKey;
    private String correlationId;
    private Long ttlMillis;
}
