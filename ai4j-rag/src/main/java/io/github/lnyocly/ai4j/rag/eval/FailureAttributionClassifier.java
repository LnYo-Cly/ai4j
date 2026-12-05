package io.github.lnyocly.ai4j.rag.eval;

import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagEvaluation;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagJudgeEvaluation;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagTrace;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Deterministic rule-based failure attribution classifier inspecting expected documents/chunks/entities,
 * pre-rerank retrieved hits, final reranked hits, text constraints, and LLM judge scores to assign
 * the exact {@link FailureAttribution} root cause.
 */
public class FailureAttributionClassifier {

    private static final int MIN_HEALTHY_CONTENT_LENGTH = 5;

    private final double minRecallThreshold;
    private final double minMrrThreshold;
    private final double minFaithfulnessThreshold;
    private final double minContextRelevanceThreshold;
    private final double minAnswerRelevanceThreshold;

    public FailureAttributionClassifier() {
        this(builder());
    }

    private FailureAttributionClassifier(Builder builder) {
        this.minRecallThreshold = builder.minRecallThreshold;
        this.minMrrThreshold = builder.minMrrThreshold;
        this.minFaithfulnessThreshold = builder.minFaithfulnessThreshold;
        this.minContextRelevanceThreshold = builder.minContextRelevanceThreshold;
        this.minAnswerRelevanceThreshold = builder.minAnswerRelevanceThreshold;
    }

    public static Builder builder() {
        return new Builder();
    }

    public FailureAttribution classify(EvalCase evalCase,
                                       RagResult ragResult,
                                       RagEvaluation retrievalEvaluation,
                                       RagJudgeEvaluation judgeEvaluation,
                                       boolean crossEntityContaminated,
                                       boolean mustContainPassed,
                                       boolean mustNotContainPassed) {
        return classify(
                evalCase,
                ragResult,
                retrievalEvaluation,
                judgeEvaluation,
                crossEntityContaminated,
                mustContainPassed,
                mustNotContainPassed,
                null
        );
    }

    public FailureAttribution classify(EvalCase evalCase,
                                       RagResult ragResult,
                                       RagEvaluation retrievalEvaluation,
                                       RagJudgeEvaluation judgeEvaluation,
                                       boolean crossEntityContaminated,
                                       boolean mustContainPassed,
                                       boolean mustNotContainPassed,
                                       Boolean expectedPresentInCorpus) {
        if (Boolean.FALSE.equals(expectedPresentInCorpus)) {
            return FailureAttribution.KNOWLEDGE_GAP;
        }

        Set<String> expectedChunkIds = normalizeSet(evalCase == null ? null : evalCase.getExpectedChunkIds());
        Set<String> expectedDocIds = normalizeSet(evalCase == null ? null : evalCase.getExpectedDocIds());
        boolean hasExpectation = !expectedChunkIds.isEmpty() || !expectedDocIds.isEmpty();

        List<RagHit> finalHits = ragResult == null || ragResult.getHits() == null
                ? Collections.<RagHit>emptyList()
                : ragResult.getHits();
        RagTrace trace = ragResult == null ? null : ragResult.getTrace();
        List<RagHit> retrievedHits = trace == null || trace.getRetrievedHits() == null
                ? Collections.<RagHit>emptyList()
                : trace.getRetrievedHits();
        List<RagHit> rerankedHits = trace == null || trace.getRerankedHits() == null
                ? Collections.<RagHit>emptyList()
                : trace.getRerankedHits();

        // 1. Cross-entity contamination takes top diagnostic priority when target entities were violated.
        if (crossEntityContaminated) {
            return FailureAttribution.ENTITY_CONTAMINATION;
        }
        if (evalCase != null
                && evalCase.getTargetEntities() != null
                && !evalCase.getTargetEntities().isEmpty()
                && ragResult != null
                && ragResult.getConfidenceStatus() == RagConfidenceStatus.AMBIGUOUS_ENTITIES) {
            return FailureAttribution.ENTITY_CONTAMINATION;
        }

        boolean expectedInRetrieved = hasExpectation && containsExpected(retrievedHits, expectedChunkIds, expectedDocIds);
        boolean expectedInFinal = hasExpectation && containsExpected(finalHits, expectedChunkIds, expectedDocIds);
        boolean expectedDocInFinal = !expectedDocIds.isEmpty() && containsDoc(finalHits, expectedDocIds);

        // 2. Rerank order error: expected evidence was recalled before reranking, but dropped or demoted.
        if (hasExpectation && !retrievedHits.isEmpty() && expectedInRetrieved) {
            if (!expectedInFinal) {
                return FailureAttribution.RERANK_ORDER_ERROR;
            }
            int preRank = bestExpectedRank(retrievedHits, expectedChunkIds, expectedDocIds);
            int postRank = bestExpectedRank(
                    rerankedHits.isEmpty() ? finalHits : rerankedHits,
                    expectedChunkIds,
                    expectedDocIds
            );
            Double mrr = retrievalEvaluation == null ? null : retrievalEvaluation.getMrr();
            if (preRank > 0 && postRank > preRank && (mrr == null || mrr.doubleValue() < minMrrThreshold)) {
                return FailureAttribution.RERANK_ORDER_ERROR;
            }
        }

        // 3. Ingestion defect vs Retrieval miss when expected docs/chunks are declared.
        if (hasExpectation) {
            if (expectedDocInFinal && hasCorruptedOrMissingContent(finalHits, expectedChunkIds, expectedDocIds, evalCase, judgeEvaluation)) {
                return FailureAttribution.INGESTION_DEFECT;
            }
            if (expectedInFinal && hasCorruptedOrMissingContent(finalHits, expectedChunkIds, expectedDocIds, evalCase, judgeEvaluation)) {
                return FailureAttribution.INGESTION_DEFECT;
            }
            if (!expectedInFinal) {
                if (expectedDocInFinal) {
                    return FailureAttribution.INGESTION_DEFECT;
                }
                return FailureAttribution.RETRIEVAL_MISS;
            }
            if (retrievalEvaluation != null
                    && retrievalEvaluation.getRecallAtK() != null
                    && retrievalEvaluation.getRecallAtK().doubleValue() < minRecallThreshold) {
                return FailureAttribution.RETRIEVAL_MISS;
            }
        } else {
            // No expected doc/chunk IDs: empty hits, LOW_CONFIDENCE, or low context relevance indicates a knowledge gap.
            boolean lowContextRel = judgeEvaluation != null
                    && judgeEvaluation.getContextRelevanceScore() != null
                    && judgeEvaluation.getContextRelevanceScore().doubleValue() < minContextRelevanceThreshold;
            if (finalHits.isEmpty()
                    || (ragResult != null && ragResult.getConfidenceStatus() == RagConfidenceStatus.LOW_CONFIDENCE)
                    || lowContextRel) {
                return FailureAttribution.KNOWLEDGE_GAP;
            }
        }

        // 4. Generation / Agent defect: evidence was retrieved cleanly, yet answer failed constraints or judge scores.
        boolean lowFaithfulness = judgeEvaluation != null
                && judgeEvaluation.getFaithfulnessScore() != null
                && judgeEvaluation.getFaithfulnessScore().doubleValue() < minFaithfulnessThreshold;
        boolean lowAnswerRelevance = judgeEvaluation != null
                && judgeEvaluation.getAnswerRelevanceScore() != null
                && judgeEvaluation.getAnswerRelevanceScore().doubleValue() < minAnswerRelevanceThreshold;

        if (!mustContainPassed || !mustNotContainPassed || lowFaithfulness || lowAnswerRelevance) {
            return FailureAttribution.AGENT_OR_GEN_DEFECT;
        }

        return FailureAttribution.NONE;
    }

    private boolean hasCorruptedOrMissingContent(List<RagHit> finalHits,
                                                 Set<String> expectedChunkIds,
                                                 Set<String> expectedDocIds,
                                                 EvalCase evalCase,
                                                 RagJudgeEvaluation judgeEvaluation) {
        boolean matchedAny = false;
        StringBuilder matchedText = new StringBuilder();
        for (RagHit hit : finalHits) {
            if (hit == null || !matchesExpected(hit, expectedChunkIds, expectedDocIds)) {
                continue;
            }
            matchedAny = true;
            String content = hit.getContent() == null ? "" : hit.getContent().trim();
            if (content.length() < MIN_HEALTHY_CONTENT_LENGTH) {
                return true;
            }
            if (matchedText.length() > 0) {
                matchedText.append('\n');
            }
            matchedText.append(content);
        }
        if (!matchedAny) {
            return false;
        }
        if (judgeEvaluation != null
                && judgeEvaluation.getContextRelevanceScore() != null
                && judgeEvaluation.getContextRelevanceScore().doubleValue() < minContextRelevanceThreshold) {
            return true;
        }
        if (evalCase != null && evalCase.getMustContain() != null && !evalCase.getMustContain().isEmpty()) {
            String lowerContext = matchedText.toString().toLowerCase(Locale.ROOT);
            for (String required : evalCase.getMustContain()) {
                if (required == null || required.trim().isEmpty()) {
                    continue;
                }
                if (!lowerContext.contains(required.trim().toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean containsExpected(List<RagHit> hits, Set<String> expectedChunkIds, Set<String> expectedDocIds) {
        if (hits == null || hits.isEmpty()) {
            return false;
        }
        for (RagHit hit : hits) {
            if (matchesExpected(hit, expectedChunkIds, expectedDocIds)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsDoc(List<RagHit> hits, Set<String> expectedDocIds) {
        if (hits == null || hits.isEmpty() || expectedDocIds.isEmpty()) {
            return false;
        }
        for (RagHit hit : hits) {
            if (hit != null && hit.getDocumentId() != null && expectedDocIds.contains(hit.getDocumentId().trim())) {
                return true;
            }
        }
        return false;
    }

    private static int bestExpectedRank(List<RagHit> hits, Set<String> expectedChunkIds, Set<String> expectedDocIds) {
        if (hits == null || hits.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < hits.size(); i++) {
            if (matchesExpected(hits.get(i), expectedChunkIds, expectedDocIds)) {
                return i + 1;
            }
        }
        return -1;
    }

    private static boolean matchesExpected(RagHit hit, Set<String> expectedChunkIds, Set<String> expectedDocIds) {
        if (hit == null) {
            return false;
        }
        if (!expectedChunkIds.isEmpty()) {
            return hit.getId() != null && expectedChunkIds.contains(hit.getId().trim());
        }
        return !expectedDocIds.isEmpty()
                && hit.getDocumentId() != null
                && expectedDocIds.contains(hit.getDocumentId().trim());
    }

    private static Set<String> normalizeSet(List<String> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<String>();
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                result.add(value.trim());
            }
        }
        return result;
    }

    public static final class Builder {

        private double minRecallThreshold = 0.5d;
        private double minMrrThreshold = 0.5d;
        private double minFaithfulnessThreshold = 0.7d;
        private double minContextRelevanceThreshold = 0.6d;
        private double minAnswerRelevanceThreshold = 0.7d;

        private Builder() {
        }

        public Builder minRecallThreshold(double minRecallThreshold) {
            this.minRecallThreshold = minRecallThreshold;
            return this;
        }

        public Builder minMrrThreshold(double minMrrThreshold) {
            this.minMrrThreshold = minMrrThreshold;
            return this;
        }

        public Builder minFaithfulnessThreshold(double minFaithfulnessThreshold) {
            this.minFaithfulnessThreshold = minFaithfulnessThreshold;
            return this;
        }

        public Builder minContextRelevanceThreshold(double minContextRelevanceThreshold) {
            this.minContextRelevanceThreshold = minContextRelevanceThreshold;
            return this;
        }

        public Builder minAnswerRelevanceThreshold(double minAnswerRelevanceThreshold) {
            this.minAnswerRelevanceThreshold = minAnswerRelevanceThreshold;
            return this;
        }

        public FailureAttributionClassifier build() {
            return new FailureAttributionClassifier(this);
        }
    }
}
