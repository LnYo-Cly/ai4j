package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Options controlling an incremental watermark knowledge distillation run.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DistillationOptions {

    @Builder.Default
    private String pipelineName = JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION;

    /** Optional scope filter; when null, distills across all scopes of the active tenant. */
    private String scopeKey;

    /** Maximum number of terminal Work/Task entities distilled per invocation. */
    @Builder.Default
    private int maxItems = 100;

    @Builder.Default
    private boolean includeWorks = true;

    @Builder.Default
    private boolean includeTasks = true;

    /** When true, scans and reports candidate summaries without writing Facts or advancing watermarks. */
    @Builder.Default
    private boolean dryRun = false;

    /**
     * When false (default), distilled summaries exclude SUPERSEDED/FALSIFIED/REJECTED
     * decisions and produce active Facts. When true, the run distills the full audit
     * history into isolated audit-only Facts (separate watermark, fact id, and
     * idempotency key) that never enter the active execution context.
     */
    @Builder.Default
    private boolean includeHistorical = false;

    /** Optional actor recorded on distilled Facts and events. */
    private HarnessActor actor;

    /** Optional custom summarizer; defaults to {@link DistillationSummarizer#DETERMINISTIC}. */
    private DistillationSummarizer summarizer;
}
