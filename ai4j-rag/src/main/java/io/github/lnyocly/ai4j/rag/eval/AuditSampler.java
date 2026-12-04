package io.github.lnyocly.ai4j.rag.eval;

import io.github.lnyocly.ai4j.rag.RagEvaluation;
import io.github.lnyocly.ai4j.rag.RagJudgeEvaluation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Audit sampling & judge-calibration engine:
 * <ul>
 *     <li>Extracts 100% of low-score / failed / entity-contaminated bad cases;</li>
 *     <li>Draws a deterministic, seeded stratified random sample from remaining cases;</li>
 *     <li>Computes {@link HumanJudgeAgreement} (agreement rate + MAE) between human reviewers and LLM judges.</li>
 * </ul>
 */
public class AuditSampler {

    private final double lowScoreThreshold;
    private final double randomSampleRatio;
    private final Integer randomSampleCount;
    private final long seed;
    private final double judgePassThreshold;

    public AuditSampler() {
        this(builder());
    }

    private AuditSampler(Builder builder) {
        this.lowScoreThreshold = builder.lowScoreThreshold;
        this.randomSampleRatio = Math.max(0.0d, Math.min(1.0d, builder.randomSampleRatio));
        this.randomSampleCount = builder.randomSampleCount;
        this.seed = builder.seed;
        this.judgePassThreshold = builder.judgePassThreshold;
    }

    public static Builder builder() {
        return new Builder();
    }

    public AuditSampleSet sample(BenchmarkReport report) {
        if (report == null || report.getCaseResults() == null || report.getCaseResults().isEmpty()) {
            return AuditSampleSet.builder()
                    .reportRunId(report == null ? null : report.getRunId())
                    .seed(seed)
                    .badCases(Collections.<BenchmarkCaseResult>emptyList())
                    .randomSamples(Collections.<BenchmarkCaseResult>emptyList())
                    .allSamples(Collections.<BenchmarkCaseResult>emptyList())
                    .build();
        }

        List<BenchmarkCaseResult> badCases = new ArrayList<BenchmarkCaseResult>();
        List<BenchmarkCaseResult> healthyHigh = new ArrayList<BenchmarkCaseResult>();
        List<BenchmarkCaseResult> healthyMedium = new ArrayList<BenchmarkCaseResult>();

        for (BenchmarkCaseResult item : report.getCaseResults()) {
            if (item == null) {
                continue;
            }
            if (isBadCase(item)) {
                badCases.add(item);
            } else if (qualityBandScore(item) >= 0.90d) {
                healthyHigh.add(item);
            } else {
                healthyMedium.add(item);
            }
        }

        int totalHealthy = healthyHigh.size() + healthyMedium.size();
        int targetRandomCount = resolveTargetRandomCount(totalHealthy);
        List<BenchmarkCaseResult> randomSamples = drawStratified(healthyHigh, healthyMedium, targetRandomCount, seed);

        List<BenchmarkCaseResult> combined = new ArrayList<BenchmarkCaseResult>(badCases.size() + randomSamples.size());
        Set<String> seenIds = new LinkedHashSet<String>();
        for (BenchmarkCaseResult item : badCases) {
            if (seenIds.add(caseKey(item, combined.size()))) {
                combined.add(item);
            }
        }
        for (BenchmarkCaseResult item : randomSamples) {
            if (seenIds.add(caseKey(item, combined.size()))) {
                combined.add(item);
            }
        }

        return AuditSampleSet.builder()
                .reportRunId(report.getRunId())
                .seed(seed)
                .badCases(badCases)
                .randomSamples(randomSamples)
                .allSamples(combined)
                .build();
    }

    public HumanJudgeAgreement computeAgreement(BenchmarkReport report, List<HumanAuditReview> reviews) {
        if (report == null || report.getCaseResults() == null || reviews == null || reviews.isEmpty()) {
            return HumanJudgeAgreement.builder()
                    .comparedCases(0)
                    .agreedCases(0)
                    .agreementRate(0.0d)
                    .faithfulnessMae(0.0d)
                    .relevanceMae(0.0d)
                    .overallMae(0.0d)
                    .scoreComparedCount(0)
                    .build();
        }

        Map<String, BenchmarkCaseResult> caseById = new LinkedHashMap<String, BenchmarkCaseResult>();
        for (BenchmarkCaseResult item : report.getCaseResults()) {
            if (item != null && item.getCaseId() != null) {
                caseById.put(item.getCaseId().trim(), item);
            }
        }

        int comparedCases = 0;
        int agreedCases = 0;
        double sumFaithErr = 0.0d;
        int faithCount = 0;
        double sumRelErr = 0.0d;
        int relCount = 0;

        for (HumanAuditReview review : reviews) {
            if (review == null || review.getCaseId() == null) {
                continue;
            }
            BenchmarkCaseResult caseResult = caseById.get(review.getCaseId().trim());
            if (caseResult == null) {
                continue;
            }
            boolean judgePassed = resolveJudgePassVerdict(caseResult);
            comparedCases++;
            if (review.isHumanPassed() == judgePassed) {
                agreedCases++;
            }

            RagJudgeEvaluation judgeEval = caseResult.getJudgeEvaluation();
            if (judgeEval != null) {
                if (review.getHumanFaithfulnessScore() != null && judgeEval.getFaithfulnessScore() != null) {
                    sumFaithErr += Math.abs(
                            review.getHumanFaithfulnessScore().doubleValue()
                                    - judgeEval.getFaithfulnessScore().doubleValue());
                    faithCount++;
                }
                if (review.getHumanRelevanceScore() != null && judgeEval.getAnswerRelevanceScore() != null) {
                    sumRelErr += Math.abs(
                            review.getHumanRelevanceScore().doubleValue()
                                    - judgeEval.getAnswerRelevanceScore().doubleValue());
                    relCount++;
                }
            }
        }

        double agreementRate = comparedCases == 0 ? 0.0d : (double) agreedCases / (double) comparedCases;
        double faithMae = faithCount == 0 ? 0.0d : sumFaithErr / (double) faithCount;
        double relMae = relCount == 0 ? 0.0d : sumRelErr / (double) relCount;
        int scoreCount = faithCount + relCount;
        double overallMae = scoreCount == 0 ? 0.0d : (sumFaithErr + sumRelErr) / (double) scoreCount;

        return HumanJudgeAgreement.builder()
                .comparedCases(comparedCases)
                .agreedCases(agreedCases)
                .agreementRate(agreementRate)
                .faithfulnessMae(faithMae)
                .relevanceMae(relMae)
                .overallMae(overallMae)
                .scoreComparedCount(scoreCount)
                .build();
    }

    private boolean isBadCase(BenchmarkCaseResult item) {
        if (!item.isPassed()
                || item.isCrossEntityContaminated()
                || !item.isMustContainPassed()
                || !item.isMustNotContainPassed()
                || (item.getFailureAttribution() != null && item.getFailureAttribution() != FailureAttribution.NONE)) {
            return true;
        }
        RagJudgeEvaluation judgeEval = item.getJudgeEvaluation();
        if (judgeEval != null) {
            if (judgeEval.getFaithfulnessScore() != null
                    && judgeEval.getFaithfulnessScore().doubleValue() < lowScoreThreshold) {
                return true;
            }
            if (judgeEval.getAnswerRelevanceScore() != null
                    && judgeEval.getAnswerRelevanceScore().doubleValue() < lowScoreThreshold) {
                return true;
            }
            if (judgeEval.getContextRelevanceScore() != null
                    && judgeEval.getContextRelevanceScore().doubleValue() < lowScoreThreshold) {
                return true;
            }
        }
        RagEvaluation retrievalEval = item.getRetrievalEvaluation();
        if (retrievalEval != null
                && retrievalEval.getRelevantCount() != null
                && retrievalEval.getRelevantCount().intValue() > 0
                && retrievalEval.getRecallAtK() != null
                && retrievalEval.getRecallAtK().doubleValue() < lowScoreThreshold) {
            return true;
        }
        return false;
    }

    private boolean resolveJudgePassVerdict(BenchmarkCaseResult caseResult) {
        RagJudgeEvaluation judgeEval = caseResult.getJudgeEvaluation();
        if (judgeEval == null) {
            return caseResult.isPassed();
        }
        double sum = 0.0d;
        int count = 0;
        if (judgeEval.getFaithfulnessScore() != null) {
            sum += judgeEval.getFaithfulnessScore().doubleValue();
            count++;
        }
        if (judgeEval.getAnswerRelevanceScore() != null) {
            sum += judgeEval.getAnswerRelevanceScore().doubleValue();
            count++;
        }
        if (count == 0 && judgeEval.getContextRelevanceScore() != null) {
            sum += judgeEval.getContextRelevanceScore().doubleValue();
            count++;
        }
        if (count == 0) {
            return caseResult.isPassed();
        }
        return (sum / (double) count) >= judgePassThreshold;
    }

    private double qualityBandScore(BenchmarkCaseResult item) {
        RagJudgeEvaluation judgeEval = item.getJudgeEvaluation();
        if (judgeEval != null && judgeEval.getFaithfulnessScore() != null) {
            return judgeEval.getFaithfulnessScore().doubleValue();
        }
        RagEvaluation retrievalEval = item.getRetrievalEvaluation();
        if (retrievalEval != null && retrievalEval.getNdcg() != null) {
            return retrievalEval.getNdcg().doubleValue();
        }
        return 1.0d;
    }

    private int resolveTargetRandomCount(int totalHealthy) {
        if (totalHealthy <= 0) {
            return 0;
        }
        if (randomSampleCount != null) {
            return Math.max(0, Math.min(totalHealthy, randomSampleCount.intValue()));
        }
        if (randomSampleRatio <= 0.0d) {
            return 0;
        }
        return Math.min(totalHealthy, (int) Math.ceil(totalHealthy * randomSampleRatio));
    }

    private List<BenchmarkCaseResult> drawStratified(List<BenchmarkCaseResult> highBand,
                                                     List<BenchmarkCaseResult> mediumBand,
                                                     int targetCount,
                                                     long randomSeed) {
        if (targetCount <= 0) {
            return Collections.emptyList();
        }
        Random rng = new Random(randomSeed);
        List<BenchmarkCaseResult> highCopy = new ArrayList<BenchmarkCaseResult>(highBand);
        List<BenchmarkCaseResult> medCopy = new ArrayList<BenchmarkCaseResult>(mediumBand);
        Collections.shuffle(highCopy, rng);
        Collections.shuffle(medCopy, rng);

        int total = highCopy.size() + medCopy.size();
        int medQuota = total == 0
                ? 0
                : Math.min(medCopy.size(), (int) Math.round((double) targetCount * medCopy.size() / (double) total));
        int highQuota = Math.min(highCopy.size(), targetCount - medQuota);
        int remainder = targetCount - (medQuota + highQuota);
        if (remainder > 0 && medQuota < medCopy.size()) {
            int extra = Math.min(remainder, medCopy.size() - medQuota);
            medQuota += extra;
            remainder -= extra;
        }
        if (remainder > 0 && highQuota < highCopy.size()) {
            highQuota += Math.min(remainder, highCopy.size() - highQuota);
        }

        List<BenchmarkCaseResult> selected = new ArrayList<BenchmarkCaseResult>(medQuota + highQuota);
        for (int i = 0; i < medQuota; i++) {
            selected.add(medCopy.get(i));
        }
        for (int i = 0; i < highQuota; i++) {
            selected.add(highCopy.get(i));
        }
        return selected;
    }

    private static String caseKey(BenchmarkCaseResult item, int fallbackIdx) {
        if (item.getCaseId() != null && !item.getCaseId().trim().isEmpty()) {
            return item.getCaseId().trim();
        }
        return "sample-" + fallbackIdx;
    }

    public static final class Builder {

        private double lowScoreThreshold = 0.7d;
        private double randomSampleRatio = 0.10d;
        private Integer randomSampleCount;
        private long seed = 42L;
        private double judgePassThreshold = 0.7d;

        private Builder() {
        }

        public Builder lowScoreThreshold(double lowScoreThreshold) {
            this.lowScoreThreshold = lowScoreThreshold;
            return this;
        }

        public Builder randomSampleRatio(double randomSampleRatio) {
            this.randomSampleRatio = randomSampleRatio;
            return this;
        }

        public Builder randomSampleCount(Integer randomSampleCount) {
            this.randomSampleCount = randomSampleCount;
            return this;
        }

        public Builder seed(long seed) {
            this.seed = seed;
            return this;
        }

        public Builder judgePassThreshold(double judgePassThreshold) {
            this.judgePassThreshold = judgePassThreshold;
            return this;
        }

        public AuditSampler build() {
            return new AuditSampler(this);
        }
    }
}
