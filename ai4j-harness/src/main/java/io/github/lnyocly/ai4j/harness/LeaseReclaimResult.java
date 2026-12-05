package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Structured result summarizing safe reclamation and optional re-dispatch of
 * expired orphan execution leases.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class LeaseReclaimResult {

    private int reclaimedCount;
    private int requeuedCount;
    private int markedUnknownCount;

    @Builder.Default
    private List<String> reclaimedLeaseIds = new ArrayList<String>();

    @Builder.Default
    private List<String> reclaimedExecutionIds = new ArrayList<String>();

    @Builder.Default
    private List<String> requeuedExecutionIds = new ArrayList<String>();

    @Builder.Default
    private List<String> fencedWorkerIds = new ArrayList<String>();
}
