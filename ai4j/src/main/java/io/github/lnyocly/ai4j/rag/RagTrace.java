package io.github.lnyocly.ai4j.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagTrace {

    private RagQueryPlan queryPlan;

    @Builder.Default
    private List<RagHit> retrievedHits = Collections.emptyList();

    @Builder.Default
    private List<RagHit> rerankedHits = Collections.emptyList();

    /** query planning 耗时，单位毫秒。 */
    private long planningDurationMs;

    /** 召回耗时（含 query embedding / KNN / pre-filter），单位毫秒。 */
    private long retrieveDurationMs;

    /** 重排耗时（LlmReranker 时含 N 次 GLM 打分调用，是 rerank 成本的耗时 proxy），单位毫秒。 */
    private long rerankDurationMs;

    /** 上下文组装耗时（含引用标注 / truncate），单位毫秒。 */
    private long assembleDurationMs;

    /** 父块扩展耗时，单位毫秒。 */
    private long expandDurationMs;

    /** 整个 search 总耗时（planning + retrieve + rerank + assemble），单位毫秒。 */
    private long totalDurationMs;

    /** 多路检索中发生异常降级的路标识列表，便于可观测告警。 */
    @Builder.Default
    private List<String> degradedSources = Collections.emptyList();

    /** 非致命警告列表（如模型降级、实体歧义提醒等）。 */
    @Builder.Default
    private List<String> warnings = Collections.emptyList();

    /** 实体路由器识别到的目标型号/实体列表。 */
    @Builder.Default
    private List<String> detectedEntities = Collections.emptyList();

    /** 多跳检索各跳轨迹（单跳检索时为空列表）。 */
    @Builder.Default
    private List<RagHopTrace> hops = Collections.emptyList();

    private RagGenerationUsage generationUsage;

    private RagJudgeEvaluation judgeEvaluation;
}
