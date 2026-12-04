package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Worker claim request for concurrent {@code FOR UPDATE SKIP LOCKED} dispatch
 * against {@code ai4j_harness_leases}, matching tenant, scope, node affinity,
 * priority, and required capability tags.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class LeaseClaimRequest {

    private String workerId;
    private String nodeId;
    private String scopeKey;

    @Builder.Default
    private List<String> workerTags = new ArrayList<String>();

    @Builder.Default
    private long leaseDurationMillis = 60_000L;
}
