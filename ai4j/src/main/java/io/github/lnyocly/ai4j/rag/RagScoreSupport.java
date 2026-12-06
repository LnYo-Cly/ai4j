package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared score-scale calibration helpers separating real reranker scores, calibrated retrieval
 * confidence scores (e.g. dense cosine similarity), unbounded lexical scores (BM25/FTS), and
 * rank-fusion scores (RRF/RSF/DBSF).
 */
public final class RagScoreSupport {

    private static final float AMBIGUITY_SCORE_RATIO = 0.75f;
    private static final float AMBIGUITY_ABS_TOLERANCE = 0.15f;
    private static final int AMBIGUITY_TOP_WINDOW = 5;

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
     * Enforces 3-tier scale precedence so un-reranked tail hits never override real rerank scores
     * and unbounded lexical BM25-only hits never override weak bounded Dense hits:
     * <ol>
     *     <li>If any hit carries a real {@code rerankScore}, consider strictly real rerank scores.</li>
     *     <li>Otherwise, if any non-lexical hit carries a calibrated retrieval score, ignore lexical-only hits.</li>
     *     <li>Otherwise (all hits lexical-only), fall back to lexical retrieval scores.</li>
     * </ol>
     */
    public static Float topCalibratedConfidenceScore(List<RagHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return null;
        }
        boolean hasRerank = false;
        boolean hasCalibratedNonLexical = false;
        for (RagHit hit : hits) {
            if (hasRealRerankScore(hit)) {
                hasRerank = true;
            } else if (hit != null && !isLexicalOnlyHit(hit) && calibratedConfidenceScore(hit) != null) {
                hasCalibratedNonLexical = true;
            }
        }
        Float best = null;
        for (RagHit hit : hits) {
            Float candidate = tieredConfidenceScore(hit, hasRerank, hasCalibratedNonLexical);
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
     * Detects ambiguous competing entities among the top window of {@code finalHits} using the
     * same 3-tier calibrated score precedence as {@link #topCalibratedConfidenceScore(List)}.
     */
    public static List<String> detectAmbiguousEntities(List<RagHit> finalHits) {
        if (finalHits == null || finalHits.size() < 2) {
            return Collections.emptyList();
        }
        int window = Math.min(AMBIGUITY_TOP_WINDOW, finalHits.size());
        boolean hasRerank = false;
        boolean hasCalibratedNonLexical = false;
        for (int i = 0; i < window; i++) {
            RagHit hit = finalHits.get(i);
            if (hasRealRerankScore(hit)) {
                hasRerank = true;
            } else if (hit != null && !isLexicalOnlyHit(hit) && calibratedConfidenceScore(hit) != null) {
                hasCalibratedNonLexical = true;
            }
        }
        Map<String, EntityScore> entityBestScores = new LinkedHashMap<String, EntityScore>();
        for (int i = 0; i < window; i++) {
            RagHit hit = finalHits.get(i);
            if (hit == null) {
                continue;
            }
            String label = resolveHitEntityLabel(hit);
            if (label == null) {
                continue;
            }
            Float hitScore = tieredConfidenceScore(hit, hasRerank, hasCalibratedNonLexical);
            if (hitScore == null) {
                continue;
            }
            String normalized = EntityAliasRegistry.normalizeKey(label);
            EntityScore existing = entityBestScores.get(normalized);
            if (existing == null) {
                entityBestScores.put(normalized, new EntityScore(label, hitScore));
            } else if (existing.score == null || hitScore.floatValue() > existing.score.floatValue()) {
                existing.score = hitScore;
            }
        }
        if (entityBestScores.size() < 2) {
            return Collections.emptyList();
        }
        List<EntityScore> ranked = new ArrayList<EntityScore>(entityBestScores.values());
        Collections.sort(ranked, new Comparator<EntityScore>() {
            @Override
            public int compare(EntityScore left, EntityScore right) {
                float l = left.score == null ? Float.NEGATIVE_INFINITY : left.score.floatValue();
                float r = right.score == null ? Float.NEGATIVE_INFINITY : right.score.floatValue();
                return Float.compare(r, l);
            }
        });
        Float topScore = ranked.get(0).score;
        Float secondScore = ranked.get(1).score;
        if (!areAmbiguityScoresClose(topScore, secondScore)) {
            return Collections.emptyList();
        }
        List<String> candidates = new ArrayList<String>(ranked.size());
        candidates.add(ranked.get(0).label);
        for (int i = 1; i < ranked.size(); i++) {
            if (areAmbiguityScoresClose(topScore, ranked.get(i).score)) {
                candidates.add(ranked.get(i).label);
            }
        }
        return candidates;
    }

    private static Float tieredConfidenceScore(RagHit hit, boolean hasRerank, boolean hasCalibratedNonLexical) {
        if (hit == null) {
            return null;
        }
        if (hasRerank) {
            return hasRealRerankScore(hit) ? hit.getRerankScore() : null;
        }
        if (hasCalibratedNonLexical && isLexicalOnlyHit(hit)) {
            return null;
        }
        return calibratedConfidenceScore(hit);
    }

    private static boolean areAmbiguityScoresClose(Float topScore, Float candidateScore) {
        if (topScore == null || candidateScore == null) {
            return false;
        }
        float top = topScore.floatValue();
        float cand = candidateScore.floatValue();
        if (top > 0.0f) {
            return cand >= top * AMBIGUITY_SCORE_RATIO;
        }
        return Math.abs(top - cand) <= AMBIGUITY_ABS_TOLERANCE;
    }

    private static String resolveHitEntityLabel(RagHit hit) {
        if (hit.getEntityLabel() != null && !hit.getEntityLabel().trim().isEmpty()) {
            return hit.getEntityLabel().trim();
        }
        if (hit.getEntityKeys() != null) {
            for (String key : hit.getEntityKeys()) {
                if (key != null && !key.trim().isEmpty()) {
                    return key.trim();
                }
            }
        }
        Map<String, Object> metadata = hit.getMetadata();
        if (metadata != null && !metadata.isEmpty()) {
            String metaLabel = RagHitSupport.metadataString(metadata, RagMetadataKeys.ENTITY_LABEL);
            if (metaLabel != null) {
                return metaLabel;
            }
            List<String> metaKeys = RagHitSupport.parseStringList(metadata.get(RagMetadataKeys.ENTITY_KEYS));
            if (metaKeys != null && !metaKeys.isEmpty()) {
                return metaKeys.get(0);
            }
        }
        return null;
    }

    private static final class EntityScore {
        private final String label;
        private Float score;

        private EntityScore(String label, Float score) {
            this.label = label;
            this.score = score;
        }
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
