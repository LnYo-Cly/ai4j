package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Jackson-serializable request, streaming progress, estimate, comparison report, and safe-apply
 * DTOs for the two-tier Knowledge Base V2 AI Auto-Tuning Engine ({@code FAST_RETRIEVAL} and
 * {@code DEEP_PIPELINE}).
 */
public final class KnowledgeAutoTuneModels {

    private KnowledgeAutoTuneModels() {
    }

    public enum TuneMode {
        FAST_RETRIEVAL,
        DEEP_PIPELINE;

        @JsonCreator
        public static TuneMode fromValue(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return FAST_RETRIEVAL;
            }
            String norm = raw.trim().replace('-', '_').toUpperCase(Locale.ROOT);
            if ("FAST".equals(norm) || "RETRIEVAL".equals(norm)) {
                return FAST_RETRIEVAL;
            }
            if ("DEEP".equals(norm) || "PIPELINE".equals(norm) || "FULL".equals(norm)) {
                return DEEP_PIPELINE;
            }
            return TuneMode.valueOf(norm);
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class AutoTuneRequest {
        public TuneMode mode = TuneMode.FAST_RETRIEVAL;
        public boolean useLlmJudge;
        public boolean autoGenerateEvalIfEmpty;
        public Integer maxVariants;
        public String locale;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class AutoTuneEstimate {
        public String datasetId;
        public String datasetName;
        public TuneMode mode = TuneMode.FAST_RETRIEVAL;
        public boolean useLlmJudge;
        public int caseCount;
        public int documentCount;
        public int variantCount;
        public int reindexedVariantCount;
        public int estimatedEmbeddingCalls;
        public int estimatedLlmCalls;
        public int estimatedJudgeCalls;
        public boolean embeddingConfigured;
        public boolean rerankerConfigured;
        public boolean llmConfigured;
        public boolean restrictedToLexicalOnly;
        public List<String> candidateVariantNames = new ArrayList<String>();
        public List<String> warnings = new ArrayList<String>();
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class AutoTuneProgressEvent {
        public String runId;
        public String datasetId;
        public TuneMode mode;
        public String stage;
        public String variantName;
        public int variantIndex;
        public int totalVariants;
        public int completedCases;
        public int totalCases;
        public int percent;
        public String message;
        public long timestamp;

        public static AutoTuneProgressEvent of(String runId,
                                               String datasetId,
                                               TuneMode mode,
                                               String stage,
                                               String variantName,
                                               int variantIndex,
                                               int totalVariants,
                                               int completedCases,
                                               int totalCases,
                                               int percent,
                                               String message) {
            AutoTuneProgressEvent ev = new AutoTuneProgressEvent();
            ev.runId = runId;
            ev.datasetId = datasetId;
            ev.mode = mode;
            ev.stage = stage;
            ev.variantName = variantName;
            ev.variantIndex = variantIndex;
            ev.totalVariants = totalVariants;
            ev.completedCases = completedCases;
            ev.totalCases = totalCases;
            ev.percent = Math.max(0, Math.min(100, percent));
            ev.message = message;
            ev.timestamp = System.currentTimeMillis();
            return ev;
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class VariantMetrics {
        public int totalCases;
        public int passedCases;
        public double passRate;
        public double avgRecallAtK;
        public double avgMrr;
        public double avgNdcg;
        public double avgPrecisionAtK;
        public double crossEntityContaminationRate;
        public double avgFaithfulness;
        public double avgContextRelevance;
        public double avgAnswerRelevance;
        public long p50LatencyMs;
        public long p95LatencyMs;
        public long totalTokens;
        public Map<String, Integer> attributionBreakdown = new LinkedHashMap<String, Integer>();
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class MetricDiff {
        public double passRateDelta;
        public double recallAtKDelta;
        public double mrrDelta;
        public double ndcgDelta;
        public double precisionAtKDelta;
        public double faithfulnessDelta;
        public long p50LatencyMsDelta;
        public long p95LatencyMsDelta;
        public int improvedCount;
        public int regressedCount;
        public int unchangedCount;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class VariantOutcome {
        public String variantName;
        public String label;
        public String description;
        public int rank;
        public boolean baseline;
        public boolean recommended;
        public boolean requiresReindex;
        public RagPipelineProfile profile;
        public VariantMetrics metrics;
        public MetricDiff diffVsBaseline;
        public String attributionExplanation;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class AutoTuneReport {
        public String runId;
        public String datasetId;
        public String datasetName;
        public TuneMode mode = TuneMode.FAST_RETRIEVAL;
        public boolean useLlmJudge;
        public boolean embeddingConfigured;
        public boolean restrictedToLexicalOnly;
        public int caseCount;
        public int variantCount;
        public String baselineName;
        public String recommendedVariantName;
        public RagPipelineProfile recommendedProfile;
        public boolean reindexRequired;
        public VariantMetrics baselineMetrics;
        public VariantMetrics recommendedMetrics;
        public MetricDiff recommendedDiff;
        public String summaryZh;
        public String summaryEn;
        public List<String> attributionInsights = new ArrayList<String>();
        public List<VariantOutcome> variants = new ArrayList<VariantOutcome>();
        public long elapsedMs;
        public long completedAt;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ApplyTuneRequest {
        public RagPipelineProfile profile;
        public String variantName;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ApplyTuneResponse {
        public String datasetId;
        public RagPipelineProfile appliedProfile;
        public boolean reindexRequired;
        public boolean hotApplied;
        public KnowledgeDatasetModels.DatasetView dataset;
        public String message;
    }
}
