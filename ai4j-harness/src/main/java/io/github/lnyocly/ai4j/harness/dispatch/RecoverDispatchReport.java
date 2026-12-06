package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Aggregate report returned by tenant-wide stale dispatch recovery.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class RecoverDispatchReport {

    private int recoveredCount;
    private int requeuedCount;
    private int markedUnknownCount;

    @Builder.Default
    private List<String> fencedLeaseIds = new ArrayList<String>();

    @Builder.Default
    private List<String> staleNodeIds = new ArrayList<String>();

    @Builder.Default
    private List<ExecutionRecord> recoveredExecutions = new ArrayList<ExecutionRecord>();
}
