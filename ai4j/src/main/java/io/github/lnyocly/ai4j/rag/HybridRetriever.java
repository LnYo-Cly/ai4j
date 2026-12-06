package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

public class HybridRetriever implements Retriever {

    private final List<Retriever> retrievers;
    private final FusionStrategy fusionStrategy;
    private final Executor executor;
    private final ThreadLocal<List<String>> lastDegradedSources = new ThreadLocal<List<String>>();

    public HybridRetriever(List<Retriever> retrievers) {
        this(retrievers, new RrfFusionStrategy(), null);
    }

    public HybridRetriever(List<Retriever> retrievers, int rankConstant) {
        this(retrievers, new RrfFusionStrategy(rankConstant), null);
    }

    public HybridRetriever(List<Retriever> retrievers, FusionStrategy fusionStrategy) {
        this(retrievers, fusionStrategy, null);
    }

    public HybridRetriever(List<Retriever> retrievers, FusionStrategy fusionStrategy, Executor executor) {
        this.retrievers = retrievers == null ? Collections.<Retriever>emptyList() : new ArrayList<Retriever>(retrievers);
        this.fusionStrategy = fusionStrategy == null ? new RrfFusionStrategy() : fusionStrategy;
        this.executor = executor;
    }

    /**
     * Returns the retriever source names that failed and degraded during the most recent
     * {@link #retrieve(RagQuery)} call on the current thread.
     */
    public List<String> lastDegradedSources() {
        List<String> sources = lastDegradedSources.get();
        return sources == null || sources.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(sources));
    }

    @Override
    public List<RagHit> retrieve(final RagQuery query) throws Exception {
        lastDegradedSources.set(Collections.<String>emptyList());
        if (retrievers.isEmpty()) {
            return Collections.emptyList();
        }
        List<Retriever> active = new ArrayList<Retriever>(retrievers.size());
        for (Retriever retriever : retrievers) {
            if (retriever != null) {
                active.add(retriever);
            }
        }
        if (active.isEmpty()) {
            return Collections.emptyList();
        }

        final RetrievalDiagnostics diagnostics = RetrievalDiagnostics.current();
        List<RetrieverOutcome> outcomes = executeSubRetrievers(active, query, diagnostics);

        Map<String, RankedHit> merged = new LinkedHashMap<String, RankedHit>();
        List<String> degraded = new ArrayList<String>();
        Exception firstFailure = null;
        boolean anyRetrieverSucceeded = false;

        for (RetrieverOutcome outcome : outcomes) {
            if (outcome.failure != null) {
                if (firstFailure == null) {
                    firstFailure = outcome.failure;
                }
                if (outcome.source != null && !outcome.source.trim().isEmpty()) {
                    degraded.add(outcome.source);
                    if (diagnostics != null) {
                        diagnostics.addDegradedSource(outcome.source);
                    }
                }
                continue;
            }
            anyRetrieverSucceeded = true;
            List<RagHit> hits = outcome.hits;
            if (hits == null || hits.isEmpty()) {
                continue;
            }
            List<Double> contributions = fusionStrategy.scoreContributions(hits);
            boolean lexical = RagScoreSupport.isLexicalSource(outcome.source);
            for (int i = 0; i < hits.size(); i++) {
                RagHit hit = hits.get(i);
                if (hit == null) {
                    continue;
                }
                String key = keyOf(hit, i);
                RankedHit ranked = merged.get(key);
                if (ranked == null) {
                    ranked = new RankedHit(hit, lexical);
                    merged.put(key, ranked);
                }
                double contribution = contributionOf(contributions, i);
                ranked.score += contribution;
                ranked.addDetail(outcome.source, i + 1, retrievalScoreOf(hit), (float) contribution, lexical);
                ranked.maybeUpgradeHit(hit, lexical);
            }
        }
        lastDegradedSources.set(degraded.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(degraded));

        if (!anyRetrieverSucceeded && firstFailure != null) {
            throw firstFailure;
        }
        List<RagHit> result = new ArrayList<RagHit>();
        for (RankedHit ranked : merged.values()) {
            RagHit hit = RagHitSupport.copy(ranked.hit);
            hit.setRetrieverSource(retrieverSource());
            hit.setRetrievalScore(ranked.resolvedRetrievalScore());
            hit.setFusionScore((float) ranked.score);
            hit.setScore((float) ranked.score);
            hit.setScoreDetails(ranked.details);
            result.add(hit);
        }
        Collections.sort(result, new Comparator<RagHit>() {
            @Override
            public int compare(RagHit left, RagHit right) {
                float l = left == null || left.getScore() == null ? 0.0f : left.getScore();
                float r = right == null || right.getScore() == null ? 0.0f : right.getScore();
                return Float.compare(r, l);
            }
        });
        int topK = query == null || query.getTopK() == null
                ? 5
                : query.getTopK().intValue();
        int limit = topK <= 0 ? result.size() : Math.min(topK, result.size());
        return RagHitSupport.prepareRetrievedHits(new ArrayList<RagHit>(result.subList(0, limit)), retrieverSource());
    }

    @Override
    public String retrieverSource() {
        return "hybrid";
    }

    private List<RetrieverOutcome> executeSubRetrievers(List<Retriever> active,
                                                        final RagQuery query,
                                                        final RetrievalDiagnostics diagnostics) {
        if (active.size() == 1) {
            return Collections.singletonList(runSingle(active.get(0), query, diagnostics));
        }
        List<CompletableFuture<RetrieverOutcome>> futures =
                new ArrayList<CompletableFuture<RetrieverOutcome>>(active.size());
        Executor effectiveExecutor = executor == null ? RagExecutors.retrievalExecutor() : executor;
        for (final Retriever retriever : active) {
            Supplier<RetrieverOutcome> task = new Supplier<RetrieverOutcome>() {
                @Override
                public RetrieverOutcome get() {
                    return runSingle(retriever, query, diagnostics);
                }
            };
            futures.add(CompletableFuture.supplyAsync(task, effectiveExecutor));
        }
        List<RetrieverOutcome> outcomes = new ArrayList<RetrieverOutcome>(active.size());
        for (CompletableFuture<RetrieverOutcome> future : futures) {
            outcomes.add(future.join());
        }
        return outcomes;
    }

    private RetrieverOutcome runSingle(Retriever retriever, RagQuery query, RetrievalDiagnostics diagnostics) {
        String source = retriever.retrieverSource();
        RetrievalDiagnostics previous = RetrievalDiagnostics.enter(diagnostics);
        try {
            List<RagHit> hits = RagHitSupport.prepareRetrievedHits(retriever.retrieve(query), source);
            return new RetrieverOutcome(source, hits, null);
        } catch (Exception e) {
            return new RetrieverOutcome(source, null, e);
        } finally {
            RetrievalDiagnostics.restore(previous);
        }
    }

    private double contributionOf(List<Double> contributions, int index) {
        if (contributions == null || index < 0 || index >= contributions.size()) {
            return 0.0d;
        }
        Double contribution = contributions.get(index);
        if (contribution == null || Double.isNaN(contribution) || Double.isInfinite(contribution)) {
            return 0.0d;
        }
        return contribution;
    }

    private String keyOf(RagHit hit, int fallbackIndex) {
        if (hit.getId() != null && !hit.getId().trim().isEmpty()) {
            return hit.getId().trim();
        }
        if (hit.getDocumentId() != null && !hit.getDocumentId().trim().isEmpty()) {
            return hit.getDocumentId().trim() + "#" + normalizeIndex(hit.getChunkIndex());
        }
        if (hit.getSourcePath() != null && !hit.getSourcePath().trim().isEmpty()) {
            return hit.getSourcePath().trim() + "#" + normalizeIndex(hit.getChunkIndex());
        }
        if (hit.getSourceUri() != null && !hit.getSourceUri().trim().isEmpty()) {
            return hit.getSourceUri().trim() + "#" + normalizeIndex(hit.getChunkIndex());
        }
        if (hit.getSourceName() != null && !hit.getSourceName().trim().isEmpty()
                && hit.getSectionTitle() != null && !hit.getSectionTitle().trim().isEmpty()) {
            return hit.getSourceName().trim() + "#" + hit.getSectionTitle().trim() + "#" + normalizeIndex(hit.getChunkIndex());
        }
        String content = hit.getContent() == null ? "" : hit.getContent();
        if (!content.trim().isEmpty()) {
            return content.trim();
        }
        return String.valueOf(fallbackIndex);
    }

    private String normalizeIndex(Integer chunkIndex) {
        return chunkIndex == null ? "-" : String.valueOf(chunkIndex);
    }

    private Float retrievalScoreOf(RagHit hit) {
        if (hit == null) {
            return null;
        }
        if (hit.getRetrievalScore() != null) {
            return hit.getRetrievalScore();
        }
        return hit.getScore();
    }

    private static final class RetrieverOutcome {
        private final String source;
        private final List<RagHit> hits;
        private final Exception failure;

        private RetrieverOutcome(String source, List<RagHit> hits, Exception failure) {
            this.source = source;
            this.hits = hits;
            this.failure = failure;
        }
    }

    private static class RankedHit {
        private RagHit hit;
        private boolean hitFromLexical;
        private double score;
        private Float bestCalibratedRetrievalScore;
        private Float bestLexicalRetrievalScore;
        private List<RagScoreDetail> details;

        private RankedHit(RagHit hit, boolean lexical) {
            this.hit = copyStatic(hit);
            this.hitFromLexical = lexical;
            this.details = new ArrayList<RagScoreDetail>();
        }

        private void addDetail(String source, int rank, Float retrievalScore, Float fusionContribution, boolean lexical) {
            details.add(RagScoreDetail.builder()
                    .source(source)
                    .rank(rank)
                    .retrievalScore(retrievalScore)
                    .fusionContribution(fusionContribution)
                    .build());
            if (retrievalScore == null) {
                return;
            }
            if (lexical) {
                if (bestLexicalRetrievalScore == null || retrievalScore > bestLexicalRetrievalScore) {
                    bestLexicalRetrievalScore = retrievalScore;
                }
            } else {
                if (bestCalibratedRetrievalScore == null || retrievalScore > bestCalibratedRetrievalScore) {
                    bestCalibratedRetrievalScore = retrievalScore;
                }
            }
        }

        private void maybeUpgradeHit(RagHit candidate, boolean candidateLexical) {
            if (candidate == null) {
                return;
            }
            if (hit == null) {
                hit = copyStatic(candidate);
                hitFromLexical = candidateLexical;
                return;
            }
            // Never let an unbounded lexical (BM25) score overwrite a calibrated dense hit's metadata.
            if (!hitFromLexical && candidateLexical) {
                return;
            }
            if (hitFromLexical && !candidateLexical) {
                hit = copyStatic(candidate);
                hitFromLexical = false;
                return;
            }
            if (hit.getScore() == null || (candidate.getScore() != null && candidate.getScore() > hit.getScore())) {
                hit = copyStatic(candidate);
                hitFromLexical = candidateLexical;
            }
        }

        private Float resolvedRetrievalScore() {
            return bestCalibratedRetrievalScore != null ? bestCalibratedRetrievalScore : bestLexicalRetrievalScore;
        }

        private static RagHit copyStatic(RagHit hit) {
            return RagHitSupport.copy(hit);
        }
    }
}
