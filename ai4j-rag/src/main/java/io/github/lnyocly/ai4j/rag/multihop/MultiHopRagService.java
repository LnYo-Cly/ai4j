package io.github.lnyocly.ai4j.rag.multihop;

import io.github.lnyocly.ai4j.rag.DefaultRagContextAssembler;
import io.github.lnyocly.ai4j.rag.NoopReranker;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagContext;
import io.github.lnyocly.ai4j.rag.RagContextAssembler;
import io.github.lnyocly.ai4j.rag.RagExecutors;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagHopTrace;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagScoreSupport;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.RagStageListener;
import io.github.lnyocly.ai4j.rag.RagTrace;
import io.github.lnyocly.ai4j.rag.Reranker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

/**
 * Composable cross-document multi-hop {@link RagService} decorator combining:
 * <ul>
 *     <li><b>Iterative bridge retrieval</b> (serial across hops, parallel across follow-up sub-queries within each hop)</li>
 *     <li><b>CRAG early-stop gating</b> via {@link MultiHopBridgePlanner} (single-hop queries return immediately without extra merge/rerank overhead)</li>
 *     <li><b>Loop &amp; budget guards</b> ({@code maxHops}, {@code stopWhenNoNewHits}, optional {@code maxTotalDurationMs})</li>
 *     <li><b>Cross-hop deduplication, unified reranking, and continuous citation re-numbering</b> ({@code [S1]}, {@code [S2]}, ...)</li>
 * </ul>
 */
public class MultiHopRagService implements RagService {

    public static final int DEFAULT_MAX_HOPS = 3;
    public static final int DEFAULT_MAX_FOLLOW_UP_QUERIES = 3;
    public static final int DEFAULT_MAX_ACCUMULATED_HITS = 24;
    public static final String METADATA_RAG_HOP = "ragHop";

    private final RagService delegate;
    private final MultiHopBridgePlanner bridgePlanner;
    private final Reranker reranker;
    private final RagContextAssembler contextAssembler;
    private final int defaultMaxHops;
    private final int maxFollowUpQueriesPerHop;
    private final int maxAccumulatedHits;
    private final boolean stopWhenNoNewHits;
    private final long maxTotalDurationMs;

    protected MultiHopRagService(Builder builder) {
        if (builder.delegate == null) {
            throw new IllegalArgumentException("delegate RagService is required");
        }
        if (builder.bridgePlanner == null) {
            throw new IllegalArgumentException("bridgePlanner is required");
        }
        this.delegate = builder.delegate;
        this.bridgePlanner = builder.bridgePlanner;
        this.reranker = builder.reranker == null ? new NoopReranker() : builder.reranker;
        this.contextAssembler = builder.contextAssembler == null
                ? new DefaultRagContextAssembler()
                : builder.contextAssembler;
        this.defaultMaxHops = Math.max(1, builder.maxHops);
        this.maxFollowUpQueriesPerHop = Math.max(1, builder.maxFollowUpQueriesPerHop);
        this.maxAccumulatedHits = Math.max(1, builder.maxAccumulatedHits);
        this.stopWhenNoNewHits = builder.stopWhenNoNewHits;
        this.maxTotalDurationMs = Math.max(0L, builder.maxTotalDurationMs);
    }

    public static Builder builder() {
        return new Builder();
    }

    public RagService getDelegate() {
        return delegate;
    }

    public MultiHopBridgePlanner getBridgePlanner() {
        return bridgePlanner;
    }

    public int getDefaultMaxHops() {
        return defaultMaxHops;
    }

    @Override
    public RagResult search(RagQuery query) throws Exception {
        if (query == null) {
            throw new IllegalArgumentException("query must not be null");
        }
        int effectiveMaxHops = resolveEffectiveMaxHops(query);
        long overallStart = System.nanoTime();
        if (effectiveMaxHops <= 1) {
            RagQuery singleHopQuery = (reranker instanceof NoopReranker)
                    ? query
                    : query.toBuilder().finalTopK(null).build();
            return finalizeSingleHopIfNeeded(query, delegate.search(singleHopQuery), null, overallStart);
        }

        RagStageListener stageListener = query.getStageListener();

        Map<String, RagHit> mergedHits = new LinkedHashMap<String, RagHit>();
        List<String> executedQueries = new ArrayList<String>();
        Set<String> executedQueryKeys = new LinkedHashSet<String>();
        Set<String> discoveredEntities = new LinkedHashSet<String>();
        Set<String> allDegradedSources = new LinkedHashSet<String>();
        Set<String> allWarnings = new LinkedHashSet<String>();
        List<RagHopTrace> hopTraces = new ArrayList<RagHopTrace>();

        if (query.getEntityHints() != null) {
            for (String hint : query.getEntityHints()) {
                String cleaned = MultiHopBridgePromptSupport.collapseWhitespace(hint);
                if (cleaned != null) {
                    discoveredEntities.add(cleaned);
                }
            }
        }
        recordExecutedQuery(query.getQuery(), executedQueries, executedQueryKeys);

        // --- Hop 1: Initial retrieval ---
        long hop1Start = System.nanoTime();
        notifyStageStarted(stageListener, "hop_1");
        RagQuery.RagQueryBuilder hop1Builder = query.toBuilder()
                .maxHops(Integer.valueOf(1))
                .stageListener(null);
        if (!(reranker instanceof NoopReranker)) {
            hop1Builder.finalTopK(null);
        }
        RagResult hop1Result = delegate.search(hop1Builder.build());
        int hop1Retrieved = safeHitCount(hop1Result);
        List<String> hop1Docs = new ArrayList<String>();
        int hop1New = mergeResultHits(hop1Result, 1, mergedHits, hop1Docs);
        absorbTraceDiagnostics(hop1Result, discoveredEntities, allDegradedSources, allWarnings);
        notifyStageFinished(stageListener, "hop_1", elapsedMs(hop1Start), hop1New);

        // CRAG sufficiency gate after Hop 1
        MultiHopDecision decision = evaluateGate(
                query.getQuery(), 1, effectiveMaxHops,
                mergedHits, executedQueries, discoveredEntities, hop1Result, stageListener);
        long hop1Duration = elapsedMs(hop1Start);

        hopTraces.add(RagHopTrace.builder()
                .hop(1)
                .queries(Collections.singletonList(safeQueryText(query.getQuery())))
                .bridgeEntities(copyList(decision.getBridgeEntities()))
                .retrievedCount(hop1Retrieved)
                .newHitCount(hop1New)
                .documentIds(hop1Docs)
                .sufficient(decision.isSufficient())
                .rationale(decision.getRationale())
                .durationMs(hop1Duration)
                .build());

        // Fast-path CRAG early-stop: return Hop 1 result directly (reranking once only if delegate skipped rerank)
        if (decision.isSufficient() || decision.getFollowUpQueries().isEmpty()) {
            return finalizeSingleHopIfNeeded(query, hop1Result, hopTraces, overallStart);
        }

        // --- Hop 2 .. effectiveMaxHops ---
        List<String> pendingQueries = decision.getFollowUpQueries();
        List<String> pendingBridgeEntities = decision.getBridgeEntities();
        RagResult latestResult = hop1Result;

        for (int hop = 2; hop <= effectiveMaxHops; hop++) {
            if (maxTotalDurationMs > 0L && elapsedMs(overallStart) >= maxTotalDurationMs) {
                allWarnings.add("Multi-hop retrieval stopped early after reaching maxTotalDurationMs=" + maxTotalDurationMs);
                break;
            }
            List<String> freshQueries = filterFreshQueries(pendingQueries, executedQueryKeys, maxFollowUpQueriesPerHop);
            if (freshQueries.isEmpty()) {
                break;
            }
            for (String fq : freshQueries) {
                recordExecutedQuery(fq, executedQueries, executedQueryKeys);
            }
            for (String entity : pendingBridgeEntities) {
                String cleaned = MultiHopBridgePromptSupport.collapseWhitespace(entity);
                if (cleaned != null) {
                    discoveredEntities.add(cleaned);
                }
            }

            long hopStart = System.nanoTime();
            String stageName = "hop_" + hop;
            notifyStageStarted(stageListener, stageName);

            List<RagResult> subResults = executeSubQueriesInParallel(
                    query, freshQueries, pendingBridgeEntities, allWarnings);

            int hopRetrieved = 0;
            int hopNew = 0;
            Set<String> hopDocsSet = new LinkedHashSet<String>();
            for (RagResult sub : subResults) {
                if (sub == null) {
                    continue;
                }
                latestResult = sub;
                hopRetrieved += safeHitCount(sub);
                List<String> subDocs = new ArrayList<String>();
                hopNew += mergeResultHits(sub, hop, mergedHits, subDocs);
                hopDocsSet.addAll(subDocs);
                absorbTraceDiagnostics(sub, discoveredEntities, allDegradedSources, allWarnings);
            }
            notifyStageFinished(stageListener, stageName, elapsedMs(hopStart), hopNew);

            boolean stoppedNoNew = stopWhenNoNewHits && hopNew == 0;
            boolean reachedMax = hop >= effectiveMaxHops;
            boolean budgetExceeded = maxTotalDurationMs > 0L && elapsedMs(overallStart) >= maxTotalDurationMs;

            MultiHopDecision nextDecision;
            if (stoppedNoNew) {
                nextDecision = MultiHopDecision.sufficient("no_new_evidence");
            } else if (reachedMax) {
                nextDecision = MultiHopDecision.sufficient("max_hops_reached");
            } else if (budgetExceeded) {
                nextDecision = MultiHopDecision.sufficient("latency_budget_exceeded");
            } else {
                nextDecision = evaluateGate(
                        query.getQuery(), hop, effectiveMaxHops,
                        mergedHits, executedQueries, discoveredEntities, latestResult, stageListener);
            }

            hopTraces.add(RagHopTrace.builder()
                    .hop(hop)
                    .queries(freshQueries)
                    .bridgeEntities(copyList(pendingBridgeEntities))
                    .retrievedCount(hopRetrieved)
                    .newHitCount(hopNew)
                    .documentIds(new ArrayList<String>(hopDocsSet))
                    .sufficient(nextDecision.isSufficient())
                    .rationale(nextDecision.getRationale())
                    .durationMs(elapsedMs(hopStart))
                    .build());

            if (nextDecision.isSufficient() || nextDecision.getFollowUpQueries().isEmpty()) {
                break;
            }
            pendingQueries = nextDecision.getFollowUpQueries();
            pendingBridgeEntities = nextDecision.getBridgeEntities();
        }

        // --- Unified Cross-Hop Merge, Rerank & Citation Re-Numbering ---
        List<RagHit> combinedCandidates = sortAndCapCandidates(mergedHits, maxAccumulatedHits);
        RagTrace hop1Trace = hop1Result == null ? null : hop1Result.getTrace();
        return rerankAndAssembleResult(
                query, combinedCandidates, stageListener, overallStart,
                hop1Trace == null ? null : hop1Trace.getQueryPlan(),
                hop1Trace == null ? 0L : hop1Trace.getPlanningDurationMs(),
                sumHopDurations(hopTraces),
                hop1Trace == null ? 0L : hop1Trace.getExpandDurationMs(),
                new ArrayList<String>(allDegradedSources),
                new ArrayList<String>(allWarnings),
                new ArrayList<String>(discoveredEntities),
                hopTraces);
    }

    private MultiHopDecision evaluateGate(String originalQuery,
                                          int currentHop,
                                          int effectiveMaxHops,
                                          Map<String, RagHit> mergedHits,
                                          List<String> executedQueries,
                                          Set<String> discoveredEntities,
                                          RagResult latestResult,
                                          RagStageListener stageListener) {
        String gateStage = "hop_" + currentHop + "_gate";
        long gateStart = System.nanoTime();
        notifyStageStarted(stageListener, gateStage);
        try {
            MultiHopPlanRequest req = MultiHopPlanRequest.builder()
                    .originalQuery(originalQuery)
                    .currentHop(currentHop)
                    .maxHops(effectiveMaxHops)
                    .maxFollowUpQueries(maxFollowUpQueriesPerHop)
                    .accumulatedHits(new ArrayList<RagHit>(mergedHits.values()))
                    .executedQueries(new ArrayList<String>(executedQueries))
                    .discoveredEntities(new ArrayList<String>(discoveredEntities))
                    .latestResult(latestResult)
                    .build();
            MultiHopDecision decision = bridgePlanner.planNextHop(req);
            if (decision == null) {
                decision = MultiHopDecision.sufficient("null_decision");
            }
            notifyStageFinished(stageListener, gateStage, elapsedMs(gateStart),
                    decision.isSufficient() ? 0 : decision.getFollowUpQueries().size());
            return decision;
        } catch (Exception e) {
            notifyStageFinished(stageListener, gateStage, elapsedMs(gateStart), 0);
            String msg = e.getMessage();
            return MultiHopDecision.sufficient(msg == null || msg.trim().isEmpty()
                    ? "gate_error"
                    : "gate_error: " + msg.trim());
        }
    }

    private List<RagResult> executeSubQueriesInParallel(final RagQuery baseQuery,
                                                        final List<String> subQueries,
                                                        final List<String> bridgeEntities,
                                                        final Set<String> warnings) throws Exception {
        final List<String> mergedHints = mergeEntityHints(baseQuery.getEntityHints(), bridgeEntities);
        if (subQueries.size() == 1) {
            RagQuery subQuery = buildSubQuery(baseQuery, subQueries.get(0), mergedHints);
            return Collections.singletonList(delegate.search(subQuery));
        }

        List<CompletableFuture<RagResult>> futures = new ArrayList<CompletableFuture<RagResult>>(subQueries.size());
        for (final String q : subQueries) {
            final RagQuery subQuery = buildSubQuery(baseQuery, q, mergedHints);
            futures.add(CompletableFuture.supplyAsync(new Supplier<RagResult>() {
                @Override
                public RagResult get() {
                    try {
                        return delegate.search(subQuery);
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    }
                }
            }, RagExecutors.retrievalExecutor()));
        }

        List<RagResult> results = new ArrayList<RagResult>(subQueries.size());
        for (int i = 0; i < futures.size(); i++) {
            try {
                results.add(futures.get(i).join());
            } catch (CompletionException ce) {
                Throwable cause = ce.getCause() == null ? ce : ce.getCause();
                warnings.add("Follow-up sub-query failed [" + subQueries.get(i) + "]: " + cause.getMessage());
            }
        }
        return results;
    }

    private RagQuery buildSubQuery(RagQuery baseQuery, String subQueryText, List<String> entityHints) {
        RagQuery.RagQueryBuilder builder = baseQuery.toBuilder()
                .query(subQueryText)
                .entityHints(entityHints.isEmpty() ? null : entityHints)
                .maxHops(Integer.valueOf(1))
                .stageListener(null);
        if (!(reranker instanceof NoopReranker)) {
            builder.finalTopK(null);
        }
        return builder.build();
    }

    private List<RagHit> applyUnifiedRerank(RagQuery query, List<RagHit> candidates) throws Exception {
        if (candidates.isEmpty() || reranker instanceof NoopReranker) {
            return candidates;
        }
        List<RagHit> reranked = reranker.rerank(query, candidates);
        if (reranked == null || reranked.isEmpty()) {
            return candidates;
        }
        // Preserve hop metadata and rich fields from candidate originals
        Map<String, RagHit> index = new LinkedHashMap<String, RagHit>();
        for (RagHit c : candidates) {
            index.put(stableHitKey(c), c);
        }
        List<RagHit> out = new ArrayList<RagHit>(reranked.size());
        for (RagHit r : reranked) {
            if (r == null) {
                continue;
            }
            RagHit orig = index.get(stableHitKey(r));
            RagHit copy = copyHit(orig == null ? r : orig);
            Float resolvedRerank = RagScoreSupport.resolveRerankScore(orig, r);
            if (resolvedRerank != null) {
                copy.setRerankScore(resolvedRerank);
                copy.setScore(resolvedRerank);
            }
            out.add(copy);
        }
        return out;
    }

    private RagResult finalizeSingleHopIfNeeded(RagQuery query,
                                                RagResult hopResult,
                                                List<RagHopTrace> hopTraces,
                                                long overallStart) throws Exception {
        if (hopResult == null) {
            return RagResult.builder().build();
        }
        boolean needsRerank = !(reranker instanceof NoopReranker)
                && hopResult.getHits() != null && !hopResult.getHits().isEmpty()
                && !RagScoreSupport.anyRealRerankScore(hopResult.getHits());
        if (needsRerank) {
            RagTrace baseTrace = hopResult.getTrace();
            List<RagHit> candidates = baseTrace != null && baseTrace.getRetrievedHits() != null && !baseTrace.getRetrievedHits().isEmpty()
                    ? baseTrace.getRetrievedHits() : hopResult.getHits();
            return rerankAndAssembleResult(
                    query, candidates, query.getStageListener(), overallStart,
                    baseTrace == null ? null : baseTrace.getQueryPlan(),
                    baseTrace == null ? 0L : baseTrace.getPlanningDurationMs(),
                    baseTrace == null ? 0L : baseTrace.getRetrieveDurationMs(),
                    baseTrace == null ? 0L : baseTrace.getExpandDurationMs(),
                    baseTrace == null ? null : baseTrace.getDegradedSources(),
                    baseTrace == null ? null : baseTrace.getWarnings(),
                    baseTrace == null ? null : baseTrace.getDetectedEntities(),
                    hopTraces);
        }
        if (!(reranker instanceof NoopReranker)
                && query.getFinalTopK() != null && query.getFinalTopK().intValue() > 0
                && hopResult.getHits() != null && hopResult.getHits().size() > query.getFinalTopK().intValue()) {
            return MultiHopHitSupport.trimSingleHopResult(
                    query, hopResult, query.getFinalTopK().intValue(), contextAssembler, hopTraces, elapsedMs(overallStart));
        }
        if (hopTraces != null && hopResult.getTrace() != null) {
            hopResult.getTrace().setHops(hopTraces);
            hopResult.getTrace().setTotalDurationMs(Math.max(hopResult.getTrace().getTotalDurationMs(), elapsedMs(overallStart)));
        }
        return hopResult;
    }

    private RagResult rerankAndAssembleResult(RagQuery query,
                                              List<RagHit> candidates,
                                              RagStageListener stageListener,
                                              long overallStart,
                                              io.github.lnyocly.ai4j.rag.RagQueryPlan queryPlan,
                                              long planningDurationMs,
                                              long retrieveDurationMs,
                                              long expandDurationMs,
                                              List<String> degradedSources,
                                              List<String> warnings,
                                              List<String> detectedEntities,
                                              List<RagHopTrace> hopTraces) throws Exception {
        long rerankStart = System.nanoTime();
        notifyStageStarted(stageListener, "rerank");
        List<RagHit> reranked = applyUnifiedRerank(query, candidates);
        List<RagHit> postCutoff = (reranker instanceof NoopReranker)
                ? reranked
                : RagScoreSupport.applyMinRerankScore(reranked, query.getMinRerankScore());
        List<RagHit> finalHits = trimList(postCutoff, resolveFinalLimit(query));
        assignSequentialRanks(finalHits);
        long rerankDurationMs = elapsedMs(rerankStart);
        notifyStageFinished(stageListener, "rerank", rerankDurationMs, finalHits.size());

        long assembleStart = System.nanoTime();
        notifyStageStarted(stageListener, "assemble");
        RagContext assembled = contextAssembler.assemble(query, finalHits);
        long assembleDurationMs = elapsedMs(assembleStart);
        notifyStageFinished(stageListener, "assemble", assembleDurationMs, finalHits.size());

        List<RagCitation> citations = assembled == null || assembled.getCitations() == null
                ? Collections.<RagCitation>emptyList()
                : assembled.getCitations();
        RagConfidenceStatus confidenceStatus = resolveFinalConfidence(query, finalHits);
        List<String> candidateEntities = Collections.emptyList();
        List<String> effectiveWarnings = warnings == null ? new ArrayList<String>() : new ArrayList<String>(warnings);
        boolean hasEntities = (detectedEntities != null && !detectedEntities.isEmpty())
                || (query.getEntityHints() != null && !query.getEntityHints().isEmpty());
        if (confidenceStatus == RagConfidenceStatus.SUFFICIENT && !hasEntities) {
            List<String> ambiguous = RagScoreSupport.detectAmbiguousEntities(finalHits);
            if (ambiguous.size() >= 2) {
                confidenceStatus = RagConfidenceStatus.AMBIGUOUS_ENTITIES;
                candidateEntities = ambiguous;
                effectiveWarnings.add("Ambiguous entities detected in top hits: " + String.join(", ", ambiguous));
            }
        }
        RagTrace unifiedTrace = query.isIncludeTrace()
                ? RagTrace.builder()
                        .queryPlan(queryPlan)
                        .retrievedHits(candidates)
                        .rerankedHits(postCutoff)
                        .planningDurationMs(planningDurationMs)
                        .retrieveDurationMs(retrieveDurationMs)
                        .rerankDurationMs(rerankDurationMs)
                        .assembleDurationMs(assembleDurationMs)
                        .expandDurationMs(expandDurationMs)
                        .totalDurationMs(elapsedMs(overallStart))
                        .degradedSources(degradedSources)
                        .warnings(effectiveWarnings)
                        .detectedEntities(detectedEntities)
                        .hops(hopTraces)
                        .build()
                : null;
        return RagResult.builder()
                .query(query.getQuery())
                .hits(finalHits)
                .context(assembled == null ? "" : assembled.getText())
                .citations(citations)
                .sources(citations)
                .mediaRefs(collectMediaRefs(citations))
                .confidenceStatus(confidenceStatus)
                .candidateEntities(candidateEntities)
                .trace(unifiedTrace)
                .build();
    }

    private int resolveEffectiveMaxHops(RagQuery query) {
        if (query.getMaxHops() != null) {
            return Math.max(1, query.getMaxHops().intValue());
        }
        return defaultMaxHops;
    }

    private int resolveFinalLimit(RagQuery query) {
        if (query.getFinalTopK() != null && query.getFinalTopK().intValue() > 0) {
            return query.getFinalTopK().intValue();
        }
        if (query.getTopK() != null && query.getTopK().intValue() > 0) {
            return query.getTopK().intValue();
        }
        return 5;
    }

    private int mergeResultHits(RagResult result,
                                int hopNumber,
                                Map<String, RagHit> mergedHits,
                                List<String> hopDocIds) {
        if (result == null || result.getHits() == null || result.getHits().isEmpty()) {
            return 0;
        }
        Set<String> docs = new LinkedHashSet<String>();
        int newCount = 0;
        for (RagHit hit : result.getHits()) {
            if (hit == null) {
                continue;
            }
            if (hit.getDocumentId() != null && !hit.getDocumentId().trim().isEmpty()) {
                docs.add(hit.getDocumentId().trim());
            }
            String key = stableHitKey(hit);
            RagHit existing = mergedHits.get(key);
            if (existing == null) {
                RagHit copy = copyHit(hit);
                tagHitHop(copy, hopNumber);
                mergedHits.put(key, copy);
                newCount++;
            } else if (effectiveScore(hit) > effectiveScore(existing)) {
                RagHit upgraded = copyHit(hit);
                // Keep earliest hop tag so trace reflects when evidence was first discovered
                Object existingHop = existing.getMetadata() == null ? null : existing.getMetadata().get(METADATA_RAG_HOP);
                tagHitHop(upgraded, existingHop instanceof Number ? ((Number) existingHop).intValue() : hopNumber);
                mergedHits.put(key, upgraded);
            }
        }
        hopDocIds.addAll(docs);
        return newCount;
    }

    private static void absorbTraceDiagnostics(RagResult result,
                                               Set<String> entities,
                                               Set<String> degradedSources,
                                               Set<String> warnings) {
        if (result == null || result.getTrace() == null) {
            return;
        }
        RagTrace trace = result.getTrace();
        if (trace.getDetectedEntities() != null) {
            entities.addAll(trace.getDetectedEntities());
        }
        if (trace.getDegradedSources() != null) {
            degradedSources.addAll(trace.getDegradedSources());
        }
        if (trace.getWarnings() != null) {
            warnings.addAll(trace.getWarnings());
        }
    }

    private static List<RagHit> sortAndCapCandidates(Map<String, RagHit> mergedHits, int cap) {
        List<RagHit> list = new ArrayList<RagHit>(mergedHits.values());
        Collections.sort(list, new Comparator<RagHit>() {
            @Override
            public int compare(RagHit a, RagHit b) {
                return Float.compare(effectiveScore(b), effectiveScore(a));
            }
        });
        return trimList(list, cap);
    }

    private static RagConfidenceStatus resolveFinalConfidence(RagQuery query, List<RagHit> finalHits) {
        if (finalHits == null || finalHits.isEmpty()) {
            return RagConfidenceStatus.LOW_CONFIDENCE;
        }
        Float threshold = query.getConfidenceThreshold();
        if (threshold != null) {
            Float top = RagScoreSupport.topCalibratedConfidenceScore(finalHits);
            if (top == null || top.floatValue() < threshold.floatValue()) {
                return RagConfidenceStatus.LOW_CONFIDENCE;
            }
        }
        return RagConfidenceStatus.SUFFICIENT;
    }

    private static List<RagMediaRef> collectMediaRefs(List<RagCitation> citations) {
        return MultiHopHitSupport.collectMediaRefs(citations);
    }

    private static List<String> filterFreshQueries(List<String> candidates, Set<String> executedKeys, int maxCount) {
        return MultiHopHitSupport.filterFreshQueries(candidates, executedKeys, maxCount);
    }

    private static void recordExecutedQuery(String q, List<String> list, Set<String> keys) {
        String cleaned = MultiHopBridgePromptSupport.collapseWhitespace(q);
        String key = MultiHopBridgePromptSupport.normalizeKey(cleaned);
        if (cleaned != null && key != null && keys.add(key)) {
            list.add(cleaned);
        }
    }

    private static List<String> mergeEntityHints(List<String> base, List<String> extra) {
        return MultiHopHitSupport.mergeEntityHints(base, extra);
    }

    private static String stableHitKey(RagHit hit) {
        return MultiHopHitSupport.stableHitKey(hit);
    }

    private static float effectiveScore(RagHit hit) {
        return MultiHopHitSupport.effectiveScore(hit);
    }

    private static RagHit copyHit(RagHit hit) {
        return MultiHopHitSupport.copyHit(hit);
    }

    private static void tagHitHop(RagHit hit, int hopNumber) {
        Map<String, Object> meta = hit.getMetadata();
        if (meta == null) {
            meta = new LinkedHashMap<String, Object>();
            hit.setMetadata(meta);
        }
        meta.put(METADATA_RAG_HOP, Integer.valueOf(hopNumber));
    }

    private static void assignSequentialRanks(List<RagHit> hits) {
        MultiHopHitSupport.assignSequentialRanks(hits);
    }

    private static <T> List<T> trimList(List<T> list, int limit) {
        return MultiHopHitSupport.trimList(list, limit);
    }

    private static List<String> copyList(List<String> src) {
        return src == null || src.isEmpty() ? Collections.<String>emptyList() : new ArrayList<String>(src);
    }

    private static int safeHitCount(RagResult result) {
        return result == null || result.getHits() == null ? 0 : result.getHits().size();
    }

    private static String safeQueryText(String text) {
        return text == null ? "" : text.trim();
    }

    private static long sumHopDurations(List<RagHopTrace> hops) {
        long sum = 0L;
        for (RagHopTrace hop : hops) {
            sum += hop.getDurationMs();
        }
        return sum;
    }

    private static long elapsedMs(long startNano) {
        return Math.max(0L, (System.nanoTime() - startNano) / 1_000_000L);
    }

    private static void notifyStageStarted(RagStageListener listener, String stage) {
        if (listener == null) {
            return;
        }
        try {
            listener.onStageStarted(stage);
        } catch (RuntimeException ignored) {
            // Stage notifications must never break retrieval
        }
    }

    private static void notifyStageFinished(RagStageListener listener, String stage, long elapsedMs, int hitCount) {
        if (listener == null) {
            return;
        }
        try {
            listener.onStageFinished(stage, elapsedMs, hitCount);
        } catch (RuntimeException ignored) {
            // Stage notifications must never break retrieval
        }
    }

    public static final class Builder {
        private RagService delegate;
        private MultiHopBridgePlanner bridgePlanner;
        private Reranker reranker;
        private RagContextAssembler contextAssembler;
        private int maxHops = DEFAULT_MAX_HOPS;
        private int maxFollowUpQueriesPerHop = DEFAULT_MAX_FOLLOW_UP_QUERIES;
        private int maxAccumulatedHits = DEFAULT_MAX_ACCUMULATED_HITS;
        private boolean stopWhenNoNewHits = true;
        private long maxTotalDurationMs = 0L;

        private Builder() {
        }

        public Builder delegate(RagService delegate) {
            this.delegate = delegate;
            return this;
        }

        public Builder bridgePlanner(MultiHopBridgePlanner bridgePlanner) {
            this.bridgePlanner = bridgePlanner;
            return this;
        }

        public Builder reranker(Reranker reranker) {
            this.reranker = reranker;
            return this;
        }

        public Builder contextAssembler(RagContextAssembler contextAssembler) {
            this.contextAssembler = contextAssembler;
            return this;
        }

        public Builder maxHops(int maxHops) {
            this.maxHops = maxHops;
            return this;
        }

        public Builder maxFollowUpQueriesPerHop(int maxFollowUpQueriesPerHop) {
            this.maxFollowUpQueriesPerHop = maxFollowUpQueriesPerHop;
            return this;
        }

        public Builder maxAccumulatedHits(int maxAccumulatedHits) {
            this.maxAccumulatedHits = maxAccumulatedHits;
            return this;
        }

        public Builder stopWhenNoNewHits(boolean stopWhenNoNewHits) {
            this.stopWhenNoNewHits = stopWhenNoNewHits;
            return this;
        }

        public Builder maxTotalDurationMs(long maxTotalDurationMs) {
            this.maxTotalDurationMs = maxTotalDurationMs;
            return this;
        }

        public MultiHopRagService build() {
            return new MultiHopRagService(this);
        }
    }
}
