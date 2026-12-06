package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Shared score-scale calibration helpers separating real reranker scores, calibrated retrieval
 * confidence scores (e.g. dense cosine similarity), unbounded lexical scores (BM25/FTS), and
 * rank-fusion scores (RRF/RSF/DBSF).
 */
public final class RagScoreSupport {

    private RagScoreSupport() {
    }

    /**
     * Returns {@code true} when {@code source} identifies an unbounded lexical retriever
     * (e.g. {@code bm25}, {@code lexical}, {@code fts}).
     */
    public static boolean isLexicalSource(String source) {
        if (source == null) {
            return false;
        }
        String normalized = source.trim().toLowerCase(Locale.ROOT);
        return "bm25".equals(normalized) || "lexical".equals(normalized) || "fts".equals(normalized);
    }

    /**
     * Returns {@code true} when this hit has no real rerank score and was recalled solely by
     * unbounded lexical retriever(s).
     */
    public static boolean isLexicalOnlyHit(RagHit hit) {
        if (hit == null || hasRealRerankScore(hit)) {
            return false;
        }
        if (isLexicalSource(hit.getRetrieverSource())) {
            return true;
        }
        List<RagScoreDetail> details = hit.getScoreDetails();
        if (details == null || details.isEmpty()) {
            return false;
        }
        boolean sawSource = false;
        for (RagScoreDetail detail : details) {
            if (detail == null || detail.getSource() == null || detail.getSource().trim().isEmpty()) {
                continue;
            }
            sawSource = true;
            if (!isLexicalSource(detail.getSource())) {
                return false;
            }
        }
        return sawSource;
    }

    /**
     * Returns {@code true} when {@code hit} carries a real reranker-produced relevance score
     * (not a fabricated copy of {@code fusionScore}).
     */
    public static boolean hasRealRerankScore(RagHit hit) {
        if (hit == null || hit.getRerankScore() == null) {
            return false;
        }
        Float fusionScore = hit.getFusionScore();
        if (fusionScore != null && Float.compare(hit.getRerankScore().floatValue(), fusionScore.floatValue()) == 0) {
            return false;
        }
        return true;
    }

    /**
     * Returns {@code true} when at least one hit in {@code hits} carries a real reranker score.
     */
    public static boolean anyRealRerankScore(List<RagHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return false;
        }
        for (RagHit hit : hits) {
            if (hasRealRerankScore(hit)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the calibrated confidence score for threshold comparisons:
     * prefers real {@code rerankScore}, then original {@code retrievalScore}, and finally
     * {@code score} only when no rank-fusion score is present.
     */
    public static Float calibratedConfidenceScore(RagHit hit) {
        if (hit == null) {
            return null;
        }
        if (hasRealRerankScore(hit)) {
            return hit.getRerankScore();
        }
        if (hit.getRetrievalScore() != null) {
            return hit.getRetrievalScore();
        }
        if (hit.getFusionScore() == null) {
            return hit.getScore();
        }
        return null;
    }

    /**
     * Returns a bounded calibrated score suitable for {@code [0, 1]} similarity thresholds
     * (such as distillation conflict detection): returns {@code null} for lexical-only BM25 hits
     * whose unbounded scores cannot be compared directly against a {@code [0, 1]} threshold.
     */
    public static Float calibratedBoundedScore(RagHit hit) {
        if (hit == null) {
            return null;
        }
        if (hasRealRerankScore(hit)) {
            return hit.getRerankScore();
        }
        if (isLexicalOnlyHit(hit)) {
            return null;
        }
        if (hit.getRetrievalScore() != null) {
            return hit.getRetrievalScore();
        }
        if (hit.getFusionScore() == null) {
            return hit.getScore();
        }
        return null;
    }

    /**
     * Returns the maximum calibrated confidence score across {@code hits}, or {@code null} if none.
     */
    public static Float topCalibratedConfidenceScore(List<RagHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return null;
        }
        Float best = null;
        for (RagHit hit : hits) {
            Float candidate = calibratedConfidenceScore(hit);
            if (candidate == null) {
                continue;
            }
            if (best == null || candidate.floatValue() > best.floatValue()) {
                best = candidate;
            }
        }
        return best;
    }

    /**
     * Resolves a real reranker score from {@code current} relative to its pre-rerank {@code original}.
     * Returns {@code null} for un-reranked tail hits or fallback passthrough hits so {@code rerankScore}
     * is never fabricated from a prior fusion or retrieval score.
     */
    public static Float resolveRerankScore(RagHit original, RagHit current) {
        if (current == null) {
            return null;
        }
        if (current.getRerankScore() != null) {
            return current.getRerankScore();
        }
        Float candidateScore = current.getScore();
        if (candidateScore == null) {
            return null;
        }
        if (original == null) {
            return candidateScore;
        }
        if (sameFloat(candidateScore, original.getScore())
                || sameFloat(candidateScore, original.getFusionScore())
                || sameFloat(candidateScore, original.getRetrievalScore())) {
            return null;
        }
        return candidateScore;
    }

    /**
     * Applies {@code minRerankScore} strictly when real reranker scores were produced.
     * When no hit has a real {@code rerankScore} (e.g. {@link NoopReranker} or reranker fallback),
     * returns {@code reranked} unchanged.
     */
    public static List<RagHit> applyMinRerankScore(List<RagHit> reranked, Float minRerankScore) {
        if (reranked == null || reranked.isEmpty() || minRerankScore == null) {
            return reranked == null ? Collections.<RagHit>emptyList() : reranked;
        }
        if (!anyRealRerankScore(reranked)) {
            return reranked;
        }
        float cutoff = minRerankScore.floatValue();
        List<RagHit> kept = new ArrayList<RagHit>(reranked.size());
        for (RagHit hit : reranked) {
            if (hit == null) {
                continue;
            }
            if (!hasRealRerankScore(hit) || hit.getRerankScore().floatValue() < cutoff) {
                continue;
            }
            kept.add(hit);
        }
        RagHitSupport.assignRanks(kept);
        return kept;
    }

    public static boolean sameFloat(Float left, Float right) {
        if (left == null || right == null) {
            return false;
        }
        return Float.compare(left.floatValue(), right.floatValue()) == 0;
    }
}
