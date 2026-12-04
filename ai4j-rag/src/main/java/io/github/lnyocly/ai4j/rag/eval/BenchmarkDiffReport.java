package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.rag.RagEvaluation;
import io.github.lnyocly.ai4j.rag.RagJudgeEvaluation;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Metric delta and case-by-case regression comparison between a baseline and candidate {@link BenchmarkReport}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class BenchmarkDiffReport {

    private static final double SCORE_EPSILON = 1.0e-6d;

    private String baselineRunId;

    private String candidateRunId;

    private String baselineLabel;

    private String candidateLabel;

    private double passRateDelta;

    private double precisionAtKDelta;

    private double recallAtKDelta;

    private double mrrDelta;

    private double ndcgDelta;

    private double crossEntityContaminationRateDelta;

    private double faithfulnessDelta;

    private double contextRelevanceDelta;

    private double answerRelevanceDelta;

    private long p50LatencyMsDelta;

    private long p95LatencyMsDelta;

    private long totalTokensDelta;

    private int improvedCount;

    private int regressedCount;

    private int unchangedCount;

    @Builder.Default
    private List<CaseDiff> caseDiffs = Collections.emptyList();

    /**
     * Computes exact aggregate metric deltas and classifies each case as {@link CaseDiffStatus#IMPROVED},
     * {@link CaseDiffStatus#REGRESSED}, or {@link CaseDiffStatus#UNCHANGED}.
     */
    public static BenchmarkDiffReport diff(BenchmarkReport baseline, BenchmarkReport candidate) {
        if (baseline == null) {
            throw new IllegalArgumentException("baseline report must not be null");
        }
        if (candidate == null) {
            throw new IllegalArgumentException("candidate report must not be null");
        }

        Map<String, BenchmarkCaseResult> baseById = indexByCaseId(baseline.getCaseResults());
        Map<String, BenchmarkCaseResult> candById = indexByCaseId(candidate.getCaseResults());

        Set<String> allCaseIds = new LinkedHashSet<String>();
        allCaseIds.addAll(baseById.keySet());
        allCaseIds.addAll(candById.keySet());

        List<CaseDiff> diffs = new ArrayList<CaseDiff>(allCaseIds.size());
        int improved = 0;
        int regressed = 0;
        int unchanged = 0;

        for (String caseId : allCaseIds) {
            BenchmarkCaseResult baseCase = baseById.get(caseId);
            BenchmarkCaseResult candCase = candById.get(caseId);
            CaseDiff caseDiff = compareCase(caseId, baseCase, candCase);
            diffs.add(caseDiff);
            if (caseDiff.getStatus() == CaseDiffStatus.IMPROVED) {
                improved++;
            } else if (caseDiff.getStatus() == CaseDiffStatus.REGRESSED) {
                regressed++;
            } else {
                unchanged++;
            }
        }

        return BenchmarkDiffReport.builder()
                .baselineRunId(baseline.getRunId())
                .candidateRunId(candidate.getRunId())
                .baselineLabel(baseline.getSnapshot() == null ? null : baseline.getSnapshot().getLabel())
                .candidateLabel(candidate.getSnapshot() == null ? null : candidate.getSnapshot().getLabel())
                .passRateDelta(candidate.getPassRate() - baseline.getPassRate())
                .precisionAtKDelta(candidate.getAvgPrecisionAtK() - baseline.getAvgPrecisionAtK())
                .recallAtKDelta(candidate.getAvgRecallAtK() - baseline.getAvgRecallAtK())
                .mrrDelta(candidate.getAvgMrr() - baseline.getAvgMrr())
                .ndcgDelta(candidate.getAvgNdcg() - baseline.getAvgNdcg())
                .crossEntityContaminationRateDelta(
                        candidate.getCrossEntityContaminationRate() - baseline.getCrossEntityContaminationRate())
                .faithfulnessDelta(candidate.getAvgFaithfulness() - baseline.getAvgFaithfulness())
                .contextRelevanceDelta(candidate.getAvgContextRelevance() - baseline.getAvgContextRelevance())
                .answerRelevanceDelta(candidate.getAvgAnswerRelevance() - baseline.getAvgAnswerRelevance())
                .p50LatencyMsDelta(candidate.getP50LatencyMs() - baseline.getP50LatencyMs())
                .p95LatencyMsDelta(candidate.getP95LatencyMs() - baseline.getP95LatencyMs())
                .totalTokensDelta(candidate.getTotalTokens() - baseline.getTotalTokens())
                .improvedCount(improved)
                .regressedCount(regressed)
                .unchangedCount(unchanged)
                .caseDiffs(diffs)
                .build();
    }

    private static CaseDiff compareCase(String caseId, BenchmarkCaseResult base, BenchmarkCaseResult cand) {
        String query = cand != null && cand.getQuery() != null
                ? cand.getQuery()
                : (base == null ? null : base.getQuery());
        double recallDelta = recallOf(cand) - recallOf(base);
        double mrrDelta = mrrOf(cand) - mrrOf(base);
        double ndcgDelta = ndcgOf(cand) - ndcgOf(base);
        double faithfulnessDelta = faithfulnessOf(cand) - faithfulnessOf(base);

        CaseDiffStatus status = classifyStatus(base, cand);
        String summary = buildSummary(status, base, cand, recallDelta, mrrDelta, faithfulnessDelta);

        return CaseDiff.builder()
                .caseId(caseId)
                .query(query)
                .status(status)
                .baseline(base)
                .candidate(cand)
                .recallDelta(recallDelta)
                .mrrDelta(mrrDelta)
                .ndcgDelta(ndcgDelta)
                .faithfulnessDelta(faithfulnessDelta)
                .summary(summary)
                .build();
    }

    private static CaseDiffStatus classifyStatus(BenchmarkCaseResult base, BenchmarkCaseResult cand) {
        if (base == null && cand == null) {
            return CaseDiffStatus.UNCHANGED;
        }
        if (base == null) {
            return cand.isPassed() ? CaseDiffStatus.IMPROVED : CaseDiffStatus.REGRESSED;
        }
        if (cand == null) {
            return CaseDiffStatus.REGRESSED;
        }
        if (cand.isPassed() != base.isPassed()) {
            return cand.isPassed() ? CaseDiffStatus.IMPROVED : CaseDiffStatus.REGRESSED;
        }
        if (cand.isCrossEntityContaminated() != base.isCrossEntityContaminated()) {
            return !cand.isCrossEntityContaminated() ? CaseDiffStatus.IMPROVED : CaseDiffStatus.REGRESSED;
        }
        double scoreDelta = compositeScore(cand) - compositeScore(base);
        if (scoreDelta > SCORE_EPSILON) {
            return CaseDiffStatus.IMPROVED;
        }
        if (scoreDelta < -SCORE_EPSILON) {
            return CaseDiffStatus.REGRESSED;
        }
        return CaseDiffStatus.UNCHANGED;
    }

    private static double compositeScore(BenchmarkCaseResult result) {
        double score = recallOf(result) + mrrOf(result) + ndcgOf(result);
        RagJudgeEvaluation judge = result.getJudgeEvaluation();
        if (judge != null) {
            if (judge.getFaithfulnessScore() != null) {
                score += judge.getFaithfulnessScore().doubleValue();
            }
            if (judge.getContextRelevanceScore() != null) {
                score += judge.getContextRelevanceScore().doubleValue();
            }
            if (judge.getAnswerRelevanceScore() != null) {
                score += judge.getAnswerRelevanceScore().doubleValue();
            }
        }
        return score;
    }

    private static String buildSummary(CaseDiffStatus status,
                                       BenchmarkCaseResult base,
                                       BenchmarkCaseResult cand,
                                       double recallDelta,
                                       double mrrDelta,
                                       double faithfulnessDelta) {
        String baseAttr = base == null || base.getFailureAttribution() == null
                ? "N/A"
                : base.getFailureAttribution().name();
        String candAttr = cand == null || cand.getFailureAttribution() == null
                ? "N/A"
                : cand.getFailureAttribution().name();
        return status.name()
                + " (attribution: " + baseAttr + " -> " + candAttr
                + ", recallDelta=" + round4(recallDelta)
                + ", mrrDelta=" + round4(mrrDelta)
                + ", faithfulnessDelta=" + round4(faithfulnessDelta) + ")";
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0d) / 10000.0d;
    }

    private static double recallOf(BenchmarkCaseResult result) {
        if (result == null || result.getRetrievalEvaluation() == null || result.getRetrievalEvaluation().getRecallAtK() == null) {
            return 0.0d;
        }
        return result.getRetrievalEvaluation().getRecallAtK().doubleValue();
    }

    private static double mrrOf(BenchmarkCaseResult result) {
        RagEvaluation eval = result == null ? null : result.getRetrievalEvaluation();
        return eval == null || eval.getMrr() == null ? 0.0d : eval.getMrr().doubleValue();
    }

    private static double ndcgOf(BenchmarkCaseResult result) {
        RagEvaluation eval = result == null ? null : result.getRetrievalEvaluation();
        return eval == null || eval.getNdcg() == null ? 0.0d : eval.getNdcg().doubleValue();
    }

    private static double faithfulnessOf(BenchmarkCaseResult result) {
        RagJudgeEvaluation judge = result == null ? null : result.getJudgeEvaluation();
        return judge == null || judge.getFaithfulnessScore() == null ? 0.0d : judge.getFaithfulnessScore().doubleValue();
    }

    private static Map<String, BenchmarkCaseResult> indexByCaseId(List<BenchmarkCaseResult> results) {
        if (results == null || results.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, BenchmarkCaseResult> indexed = new LinkedHashMap<String, BenchmarkCaseResult>(results.size());
        for (int i = 0; i < results.size(); i++) {
            BenchmarkCaseResult item = results.get(i);
            if (item == null) {
                continue;
            }
            String key = item.getCaseId() == null || item.getCaseId().trim().isEmpty()
                    ? "case-" + i
                    : item.getCaseId().trim();
            indexed.put(key, item);
        }
        return indexed;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CaseDiff {

        private String caseId;

        private String query;

        private CaseDiffStatus status;

        private BenchmarkCaseResult baseline;

        private BenchmarkCaseResult candidate;

        private double recallDelta;

        private double mrrDelta;

        private double ndcgDelta;

        private double faithfulnessDelta;

        private String summary;
    }
}
