package io.github.lnyocly.ai4j.harness.peer;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Delivery outcome returned by an outbound cross-tenant {@code ai4j-a2a} bridge invocation.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class CrossTenantA2ABridgeResult {

    private String ruleId;
    private String sourceTenantId;
    private String targetTenantId;
    private String targetAgentEndpoint;
    private String scope;
    private String mappedSourceActorId;
    private String targetRecipientActorId;
    private String remoteMessageId;
    private String correlationId;
    private String status;
    private boolean idempotentReplay;
}
