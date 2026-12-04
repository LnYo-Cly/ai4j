package io.github.lnyocly.ai4j.agent.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Structured single-variable A/B replay comparison report produced by {@link AgentReplayExperiment}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AgentReplayComparisonReport {

    public enum ChangeStatus {
        IMPROVED,
        REGRESSED,
        UNCHANGED
    }

    private String experimentName;

    private String baselineVariantName;

    private String candidateVariantName;

    private int totalCases;

    private int improvedCount;

    private int regressedCount;

    private int unchangedCount;

    private double avgBaselineScore;

    private double avgCandidateScore;

    private double scoreDelta;

    private double avgBaselineLatencyMs;

    private double avgCandidateLatencyMs;

    private double latencyDeltaMs;

    private long totalBaselineTokens;

    private long totalCandidateTokens;

    private long tokenDelta;

    @Builder.Default
    private List<CaseComparison> cases = Collections.emptyList();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ReplayOutcome {
        private String variantName;
        private String outputText;
        private long latencyMs;
        private long inputTokens;
        private long outputTokens;
        private boolean error;
        private String errorMessage;
        private Map<String, Object> metadata;

        public long totalTokens() {
            return Math.max(0L, inputTokens) + Math.max(0L, outputTokens);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CaseComparison {
        private String caseId;
        private String runId;
        private ReplayOutcome baselineOutcome;
        private ReplayOutcome candidateOutcome;
        private double baselineScore;
        private double candidateScore;
        private double scoreDelta;
        private long latencyDeltaMs;
        private long tokenDelta;
        private ChangeStatus status;
    }
}
