package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Aggregate benchmark metrics, latency percentiles, failure attribution breakdown, and per-case results.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class BenchmarkReport {

    private String runId;

    private ExperimentSnapshot snapshot;

    private int totalCases;

    private int passedCases;

    private double avgPrecisionAtK;

    private double avgRecallAtK;

    private double avgMrr;

    private double avgNdcg;

    private double crossEntityContaminationRate;

    private double avgFaithfulness;

    private double avgContextRelevance;

    private double avgAnswerRelevance;

    private long p50LatencyMs;

    private long p95LatencyMs;

    private long totalTokens;

    @Builder.Default
    private Map<FailureAttribution, Integer> attributionBreakdown = Collections.emptyMap();

    @Builder.Default
    private List<BenchmarkCaseResult> caseResults = Collections.emptyList();

    public double getPassRate() {
        return totalCases <= 0 ? 0.0d : (double) passedCases / (double) totalCases;
    }
}
