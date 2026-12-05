package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

public class DefaultRagService implements RagService {

    private static final float AMBIGUITY_SCORE_RATIO = 0.75f;
    private static final float AMBIGUITY_ABS_TOLERANCE = 0.15f;
    private static final int AMBIGUITY_TOP_WINDOW = 5;

    private final Retriever retriever;
    private final Reranker reranker;
    private final RagContextAssembler contextAssembler;
    private final RagQueryPlanner queryPlanner;
    private final TextRedactor textRedactor;

    public DefaultRagService(Retriever retriever) {
        this(retriever, new NoopReranker(), new DefaultRagContextAssembler(), null, TextRedactor.noop());
    }

    public DefaultRagService(Retriever retriever, Reranker reranker, RagContextAssembler contextAssembler) {
        this(retriever, reranker, contextAssembler, null, TextRedactor.noop());
    }

    public DefaultRagService(Retriever retriever,
                             Reranker reranker,
                             RagContextAssembler contextAssembler,
                             RagQueryPlanner queryPlanner) {
        this(retriever, reranker, contextAssembler, queryPlanner, TextRedactor.noop());
    }

    public DefaultRagService(Retriever retriever,
                             Reranker reranker,
                             RagContextAssembler contextAssembler,
                             RagQueryPlanner queryPlanner,
                             TextRedactor textRedactor) {
        if (retriever == null) {
            throw new IllegalArgumentException("retriever is required");
        }
        this.retriever = retriever;
        this.reranker = reranker == null ? new NoopReranker() : reranker;
        this.contextAssembler = contextAssembler == null ? new DefaultRagContextAssembler() : contextAssembler;
        this.queryPlanner = queryPlanner;
        this.textRedactor = textRedactor == null ? TextRedactor.noop() : textRedactor;
    }

    @Override
    public RagResult search(RagQuery query) throws Exception {
        long t0 = System.nanoTime();
        RagQuery effectiveQuery = redactQuery(query);
        RetrievalDiagnostics diagnostics = new RetrievalDiagnostics();
        if (effectiveQuery != null && effectiveQuery.getEntityHints() != null) {
            diagnostics.addDetectedEntities(effectiveQuery.getEntityHints());
        }

        RetrievalDiagnostics previous = RetrievalDiagnostics.enter(diagnostics);
        RagStageListener stageListener = effectiveQuery == null ? null : effectiveQuery.getStageListener();
        try {
            if (queryPlanner != null) {
                notifyStageStarted(stageListener, "plan");
            }
            RagQueryPlan queryPlan = plan(effectiveQuery);
            long tp = System.nanoTime();
            if (queryPlanner != null) {
                int variantCount = queryPlan == null || queryPlan.getVariants() == null ? 0 : queryPlan.getVariants().size();
                notifyStageFinished(stageListener, "plan", Math.max(0L, (tp - t0) / 1_000_000L), variantCount);
            }

            notifyStageStarted(stageListener, "retrieve");
            List<RagHit> hits = retrieve(effectiveQuery, queryPlan, diagnostics);
            List<RagHit> rerankInput = RagHitSupport.copyList(hits);
            long t1 = System.nanoTime();
            notifyStageFinished(stageListener, "retrieve", Math.max(0L, (t1 - tp) / 1_000_000L), hits == null ? 0 : hits.size());

            notifyStageStarted(stageListener, "rerank");
            List<RagHit> rerankOutput = reranker.rerank(effectiveQuery, rerankInput);
            long t2 = System.nanoTime();
            List<RagHit> reranked = RagHitSupport.prepareRerankedHits(hits, rerankOutput, !(reranker instanceof NoopReranker));
            List<RagHit> postCutoff = applyMinRerankScore(reranked, effectiveQuery == null ? null : effectiveQuery.getMinRerankScore());
            List<RagHit> finalHits = trim(postCutoff, effectiveQuery == null ? null : effectiveQuery.getFinalTopK());
            notifyStageFinished(stageListener, "rerank", Math.max(0L, (t2 - t1) / 1_000_000L), finalHits.size());

            notifyStageStarted(stageListener, "assemble");
            RagContext context = contextAssembler.assemble(effectiveQuery, finalHits);
            long t3 = System.nanoTime();
            notifyStageFinished(stageListener, "assemble", Math.max(0L, (t3 - t2) / 1_000_000L), finalHits.size());

            List<RagCitation> citations = context == null || context.getCitations() == null
                    ? Collections.<RagCitation>emptyList()
                    : context.getCitations();
            List<RagMediaRef> mediaRefs = CitationResolver.collectMediaRefs(citations);
            List<String> detectedEntities = diagnostics.detectedEntities();
            ConfidenceAssessment assessment = assessConfidence(effectiveQuery, finalHits, detectedEntities);
            if (assessment.status == RagConfidenceStatus.AMBIGUOUS_ENTITIES && !assessment.candidateEntities.isEmpty()) {
                diagnostics.addWarning("Ambiguous entities detected in top hits: " + String.join(", ", assessment.candidateEntities));
            }

            long planningMs = Math.max(0L, (tp - t0) / 1_000_000L);
            long retrieveMs = Math.max(0L, (t1 - tp) / 1_000_000L);
            long rerankMs = Math.max(0L, (t2 - t1) / 1_000_000L);
            long assembleMs = Math.max(0L, (t3 - t2) / 1_000_000L);
            long totalMs = Math.max(0L, (t3 - t0) / 1_000_000L);

            return RagResult.builder()
                    .query(effectiveQuery == null ? null : effectiveQuery.getQuery())
                    .hits(finalHits)
                    .context(context == null ? "" : context.getText())
                    .citations(citations)
                    .sources(citations)
                    .mediaRefs(mediaRefs)
                    .confidenceStatus(assessment.status)
                    .candidateEntities(assessment.candidateEntities)
                    .trace(effectiveQuery != null && effectiveQuery.isIncludeTrace()
                            ? RagTrace.builder()
                                    .queryPlan(queryPlan)
                                    .retrievedHits(hits)
                                    .rerankedHits(postCutoff)
                                    .planningDurationMs(planningMs)
                                    .retrieveDurationMs(retrieveMs)
                                    .rerankDurationMs(rerankMs)
                                    .assembleDurationMs(assembleMs)
                                    .expandDurationMs(diagnostics.expandDurationMs())
                                    .totalDurationMs(totalMs)
                                    .degradedSources(diagnostics.degradedSources())
                                    .detectedEntities(detectedEntities)
                                    .warnings(diagnostics.warnings())
                                    .build()
                            : null)
                    .build();
        } finally {
            RetrievalDiagnostics.restore(previous);
        }
    }

    private RagQuery redactQuery(RagQuery query) {
        if (query == null || query.getQuery() == null) {
            return query;
        }
        String redacted = textRedactor.redact(query.getQuery());
        if (query.getQuery().equals(redacted)) {
            return query;
        }
        return query.toBuilder().query(redacted).build();
    }

    private static void notifyStageStarted(RagStageListener listener, String stage) {
        if (listener == null) {
            return;
        }
        try {
            listener.onStageStarted(stage);
        } catch (RuntimeException ignored) {
            // Stage telemetry callbacks must never break retrieval.
        }
    }

    private static void notifyStageFinished(RagStageListener listener, String stage, long elapsedMs, int hitCount) {
        if (listener == null) {
            return;
        }
        try {
            listener.onStageFinished(stage, elapsedMs, hitCount);
        } catch (RuntimeException ignored) {
            // Stage telemetry callbacks must never break retrieval.
        }
    }

    private List<RagHit> applyMinRerankScore(List<RagHit> reranked, Float minRerankScore) {
        if (reranked == null || reranked.isEmpty() || minRerankScore == null) {
            return reranked == null ? Collections.<RagHit>emptyList() : reranked;
        }
        float cutoff = minRerankScore.floatValue();
        List<RagHit> kept = new ArrayList<RagHit>(reranked.size());
        for (RagHit hit : reranked) {
            if (hit == null) {
                continue;
            }
            Float score = hit.getRerankScore() != null ? hit.getRerankScore() : hit.getScore();
            if (score != null && score.floatValue() < cutoff) {
                continue;
            }
            kept.add(hit);
        }
        RagHitSupport.assignRanks(kept);
        return kept;
    }

    private ConfidenceAssessment assessConfidence(RagQuery query,
                                                  List<RagHit> finalHits,
                                                  List<String> detectedEntities) {
        if (finalHits == null || finalHits.isEmpty()) {
            return new ConfidenceAssessment(RagConfidenceStatus.LOW_CONFIDENCE, Collections.<String>emptyList());
        }
        Float threshold = query == null ? null : query.getConfidenceThreshold();
        if (threshold != null) {
            Float topScore = topScoreOf(finalHits);
            if (topScore == null || topScore.floatValue() < threshold.floatValue()) {
                return new ConfidenceAssessment(RagConfidenceStatus.LOW_CONFIDENCE, Collections.<String>emptyList());
            }
        }
        if (detectedEntities == null || detectedEntities.isEmpty()) {
            List<String> ambiguousCandidates = detectAmbiguousEntities(finalHits);
            if (ambiguousCandidates.size() >= 2) {
                return new ConfidenceAssessment(RagConfidenceStatus.AMBIGUOUS_ENTITIES, ambiguousCandidates);
            }
        }
        return new ConfidenceAssessment(RagConfidenceStatus.SUFFICIENT, Collections.<String>emptyList());
    }

    private List<String> detectAmbiguousEntities(List<RagHit> finalHits) {
        int window = Math.min(AMBIGUITY_TOP_WINDOW, finalHits.size());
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
            String normalized = EntityAliasRegistry.normalizeKey(label);
            Float hitScore = hit.getScore();
            EntityScore existing = entityBestScores.get(normalized);
            if (existing == null) {
                entityBestScores.put(normalized, new EntityScore(label, hitScore));
            } else if (hitScore != null && (existing.score == null || hitScore.floatValue() > existing.score.floatValue())) {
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
        if (!areScoresClose(topScore, secondScore)) {
            return Collections.emptyList();
        }
        List<String> candidates = new ArrayList<String>(ranked.size());
        candidates.add(ranked.get(0).label);
        for (int i = 1; i < ranked.size(); i++) {
            if (areScoresClose(topScore, ranked.get(i).score)) {
                candidates.add(ranked.get(i).label);
            }
        }
        return candidates;
    }

    private boolean areScoresClose(Float topScore, Float candidateScore) {
        if (topScore == null || candidateScore == null) {
            return true;
        }
        float top = topScore.floatValue();
        float cand = candidateScore.floatValue();
        if (top > 0.0f) {
            return cand >= top * AMBIGUITY_SCORE_RATIO;
        }
        return Math.abs(top - cand) <= AMBIGUITY_ABS_TOLERANCE;
    }

    private String resolveHitEntityLabel(RagHit hit) {
        if (!isBlank(hit.getEntityLabel())) {
            return hit.getEntityLabel().trim();
        }
        if (hit.getEntityKeys() != null) {
            for (String key : hit.getEntityKeys()) {
                if (!isBlank(key)) {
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

    private Float topScoreOf(List<RagHit> hits) {
        Float best = null;
        for (RagHit hit : hits) {
            Float candidate = confidenceScoreOf(hit);
            if (candidate == null) {
                continue;
            }
            if (best == null || candidate.floatValue() > best.floatValue()) {
                best = candidate;
            }
        }
        return best;
    }

    private Float confidenceScoreOf(RagHit hit) {
        if (hit == null) {
            return null;
        }
        Float rerankScore = hit.getRerankScore();
        Float fusionScore = hit.getFusionScore();
        if (rerankScore != null && (fusionScore == null || Float.compare(rerankScore.floatValue(), fusionScore.floatValue()) != 0)) {
            return rerankScore;
        }
        Float retrievalScore = hit.getRetrievalScore();
        if (fusionScore != null && retrievalScore != null) {
            return retrievalScore;
        }
        return rerankScore != null ? rerankScore : hit.getScore();
    }

    private RagQueryPlan plan(RagQuery query) {
        if (queryPlanner == null || query == null || isBlank(query.getQuery())) {
            return null;
        }
        String originalQuery = query.getQuery();
        try {
            return normalizePlan(originalQuery, queryPlanner.plan(query), null);
        } catch (Exception ex) {
            return normalizePlan(originalQuery, null, ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
    }

    private RagQueryPlan normalizePlan(String originalQuery, RagQueryPlan plan, String fallbackReason) {
        if (isBlank(originalQuery)) {
            return null;
        }
        List<RagQueryVariant> variants = new ArrayList<RagQueryVariant>();
        if (plan != null && plan.getVariants() != null) {
            for (RagQueryVariant variant : plan.getVariants()) {
                if (variant == null || isBlank(variant.getQuery())) {
                    continue;
                }
                String variantQuery = variant.getQuery().trim();
                if (containsVariant(variants, variantQuery)) {
                    continue;
                }
                variants.add(RagQueryVariant.builder()
                        .query(variantQuery)
                        .type(variant.getType() == null ? RagQueryVariantType.CUSTOM : variant.getType())
                        .weight(variant.getWeight())
                        .description(variant.getDescription())
                        .build());
            }
        }
        if (variants.isEmpty()) {
            String reason = fallbackReason == null ? "planner returned no usable query variant" : fallbackReason;
            return RagQueryPlan.fallback(originalQuery, reason);
        }
        return RagQueryPlan.builder()
                .originalQuery(isBlank(plan == null ? null : plan.getOriginalQuery()) ? originalQuery : plan.getOriginalQuery())
                .variants(variants)
                .fallback(plan != null && plan.isFallback())
                .fallbackReason(plan == null ? fallbackReason : plan.getFallbackReason())
                .build();
    }

    private boolean containsVariant(List<RagQueryVariant> variants, String query) {
        for (RagQueryVariant variant : variants) {
            if (variant != null && variant.getQuery() != null && variant.getQuery().equals(query)) {
                return true;
            }
        }
        return false;
    }

    private List<RagHit> retrieve(final RagQuery originalQuery,
                                  RagQueryPlan queryPlan,
                                  final RetrievalDiagnostics diagnostics) throws Exception {
        if (queryPlan == null || queryPlan.getVariants() == null || queryPlan.getVariants().isEmpty()) {
            return RagHitSupport.prepareRetrievedHits(retriever.retrieve(originalQuery), retriever.retrieverSource());
        }
        if (queryPlan.getVariants().size() == 1) {
            RagQueryVariant variant = queryPlan.getVariants().get(0);
            return RagHitSupport.prepareRetrievedHits(
                    retriever.retrieve(copyWithQuery(originalQuery, variant.getQuery())),
                    retriever.retrieverSource());
        }
        List<RagQueryVariant> effectiveVariants = new ArrayList<RagQueryVariant>();
        for (RagQueryVariant variant : queryPlan.getVariants()) {
            if (variant != null && !isBlank(variant.getQuery())) {
                effectiveVariants.add(variant);
            }
        }
        // Fan out independent variant retrievals in parallel, then merge in
        // deterministic variant order. Failures surface in variant order:
        // the first failing variant's exception is thrown.
        List<CompletableFuture<List<RagHit>>> futures = new ArrayList<CompletableFuture<List<RagHit>>>(effectiveVariants.size());
        for (final RagQueryVariant variant : effectiveVariants) {
            futures.add(CompletableFuture.supplyAsync(new Supplier<List<RagHit>>() {
                @Override
                public List<RagHit> get() {
                    RetrievalDiagnostics previous = RetrievalDiagnostics.enter(diagnostics);
                    try {
                        return retriever.retrieve(copyWithQuery(originalQuery, variant.getQuery()));
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    } finally {
                        RetrievalDiagnostics.restore(previous);
                    }
                }
            }));
        }
        List<PlannedHit> merged = new ArrayList<PlannedHit>();
        Map<String, PlannedHit> index = new LinkedHashMap<String, PlannedHit>();
        for (int i = 0; i < effectiveVariants.size(); i++) {
            RagQueryVariant variant = effectiveVariants.get(i);
            List<RagHit> hits;
            try {
                hits = RagHitSupport.prepareRetrievedHits(futures.get(i).join(), retriever.retrieverSource());
            } catch (CompletionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof Exception) {
                    throw (Exception) cause;
                }
                throw ex;
            }
            for (int j = 0; j < hits.size(); j++) {
                RagHit hit = hits.get(j);
                if (hit == null) {
                    continue;
                }
                String key = RagHitSupport.stableKey(hit, j);
                PlannedHit plannedHit = index.get(key);
                if (plannedHit == null) {
                    plannedHit = new PlannedHit(RagHitSupport.copy(hit));
                    index.put(key, plannedHit);
                    merged.add(plannedHit);
                }
                float contribution = rrfContribution(j + 1, weight(variant));
                plannedHit.score += contribution;
                plannedHit.addDetail(variant, j + 1, hit.getRetrievalScore(), contribution);
                Float retrievalScore = hit.getRetrievalScore() == null ? hit.getScore() : hit.getRetrievalScore();
                if (retrievalScore != null && (plannedHit.bestRetrievalScore == null || retrievalScore > plannedHit.bestRetrievalScore)) {
                    plannedHit.bestRetrievalScore = retrievalScore;
                    plannedHit.hit = RagHitSupport.copy(hit);
                }
            }
        }
        Collections.sort(merged, new Comparator<PlannedHit>() {
            @Override
            public int compare(PlannedHit left, PlannedHit right) {
                return Float.compare(right.score, left.score);
            }
        });
        List<RagHit> result = new ArrayList<RagHit>();
        for (PlannedHit plannedHit : merged) {
            RagHit hit = RagHitSupport.copy(plannedHit.hit);
            hit.setRetrieverSource(retriever.retrieverSource());
            hit.setRetrievalScore(plannedHit.bestRetrievalScore);
            hit.setFusionScore(plannedHit.score);
            hit.setScore(plannedHit.score);
            hit.setScoreDetails(plannedHit.details);
            result.add(hit);
        }
        int limit = originalQuery == null || originalQuery.getTopK() == null || originalQuery.getTopK() <= 0
                ? result.size()
                : Math.min(originalQuery.getTopK(), result.size());
        return RagHitSupport.prepareRetrievedHits(new ArrayList<RagHit>(result.subList(0, limit)), retriever.retrieverSource());
    }

    private RagQuery copyWithQuery(RagQuery source, String queryText) {
        if (source == null) {
            return RagQuery.builder().query(queryText).build();
        }
        return source.toBuilder().query(queryText).build();
    }

    private float rrfContribution(int rank, float weight) {
        return weight / (60.0f + Math.max(1, rank));
    }

    private float weight(RagQueryVariant variant) {
        if (variant == null || variant.getWeight() == null || variant.getWeight() <= 0.0f) {
            return 1.0f;
        }
        return variant.getWeight();
    }

    private List<RagHit> trim(List<RagHit> hits, Integer finalTopK) {
        if (hits == null || hits.isEmpty()) {
            return Collections.emptyList();
        }
        if (finalTopK == null || finalTopK <= 0 || hits.size() <= finalTopK) {
            return new ArrayList<RagHit>(hits);
        }
        return new ArrayList<RagHit>(hits.subList(0, finalTopK));
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class ConfidenceAssessment {
        private final RagConfidenceStatus status;
        private final List<String> candidateEntities;

        private ConfidenceAssessment(RagConfidenceStatus status, List<String> candidateEntities) {
            this.status = status;
            this.candidateEntities = candidateEntities;
        }
    }

    private static final class EntityScore {
        private final String label;
        private Float score;

        private EntityScore(String label, Float score) {
            this.label = label;
            this.score = score;
        }
    }

    private static class PlannedHit {
        private RagHit hit;
        private float score;
        private Float bestRetrievalScore;
        private List<RagScoreDetail> details = new ArrayList<RagScoreDetail>();

        private PlannedHit(RagHit hit) {
            this.hit = hit;
            this.bestRetrievalScore = hit == null ? null : (hit.getRetrievalScore() == null ? hit.getScore() : hit.getRetrievalScore());
        }

        private void addDetail(RagQueryVariant variant, int rank, Float retrievalScore, Float contribution) {
            details.add(RagScoreDetail.builder()
                    .source(sourceOf(variant))
                    .rank(rank)
                    .retrievalScore(retrievalScore)
                    .fusionContribution(contribution)
                    .build());
        }

        private String sourceOf(RagQueryVariant variant) {
            if (variant == null || variant.getType() == null) {
                return "query-plan";
            }
            return "query-plan:" + variant.getType().name().toLowerCase(Locale.ROOT);
        }
    }
}
