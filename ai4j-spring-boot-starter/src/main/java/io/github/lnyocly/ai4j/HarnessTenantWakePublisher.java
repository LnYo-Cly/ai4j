package io.github.lnyocly.ai4j;

/**
 * Decoupled non-authoritative tenant wake publisher used by {@link HarnessCenterController}
 * so web auto-configuration has zero direct bytecode dependency on {@code ai4j-plugin-redis}.
 */
public interface HarnessTenantWakePublisher {

    /**
     * Best-effort publishes a tenant-isolated wake hint after an authoritative DB write.
     * Implementations must swallow transport failures so DB commits never fail when Redis is down.
     */
    void publishWake(String tenantId,
                     String executionId,
                     String scopeKey,
                     String targetNodeId,
                     String eventType);
}
