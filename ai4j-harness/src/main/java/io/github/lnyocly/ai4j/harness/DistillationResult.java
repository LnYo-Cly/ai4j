package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Outcome of an incremental watermark knowledge distillation execution.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DistillationResult {

    private String tenantId;
    private String harnessId;
    private String pipelineName;
    private boolean dryRun;
    private long previousWatermarkSeq;
    private long newWatermarkSeq;
    private int scannedWorks;
    private int scannedTasks;
    private int distilledWorks;
    private int distilledTasks;
    private int skippedAlreadyDistilled;
    private long runAtEpochMs;

    @Builder.Default
    private List<String> createdFactIds = new ArrayList<String>();

    @Builder.Default
    private List<FactRecord> createdFacts = new ArrayList<FactRecord>();
}
