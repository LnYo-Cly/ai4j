package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessEventRecord;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Decoupled multi-replica SSE event fanout SPI used by {@link HarnessCenterSseHub}
 * so web auto-configuration maintains zero direct bytecode dependency on
 * {@code ai4j-plugin-redis}.
 */
public interface HarnessSseFanoutBridge {

    String MODE_LOCAL_ONLY = "LOCAL_ONLY";
    String MODE_REDIS_PUBSUB = "REDIS_PUBSUB";
    String MODE_REDIS_DEGRADED = "REDIS_DEGRADED";

    /** Returns the unique replica identifier for self-echo suppression. */
    String getReplicaId();

    /**
     * Returns the current fanout operating mode:
     * {@link #MODE_LOCAL_ONLY}, {@link #MODE_REDIS_PUBSUB}, or {@link #MODE_REDIS_DEGRADED}.
     */
    String getMode();

    /**
     * Best-effort broadcasts tenant-scoped events to peer Hub replicas.
     * Implementations must swallow transport failures so local SSE delivery never breaks.
     */
    void publish(String tenantId, List<HarnessEventRecord> events);

    /**
     * Subscribes to remote tenant-scoped events emitted by other Hub replicas.
     * Closing the returned handle tears down the underlying subscription cleanly.
     */
    AutoCloseable subscribe(BiConsumer<String, List<HarnessEventRecord>> remoteEventConsumer);

    /** Returns a diagnostic snapshot of the fanout bridge status. */
    default Map<String, Object> statusSnapshot() {
        Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("replicaId", getReplicaId());
        snapshot.put("mode", getMode());
        snapshot.put("degraded", Boolean.valueOf(MODE_REDIS_DEGRADED.equals(getMode())));
        return snapshot;
    }
}
