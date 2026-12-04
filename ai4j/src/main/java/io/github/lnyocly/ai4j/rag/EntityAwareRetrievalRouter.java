package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.vector.store.FilterExpression;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

/**
 * Entity/product-model anti-confusion retrieval router wrapping a delegate {@link Retriever}.
 *
 * <ul>
 *     <li>Detects canonical entities from {@link RagQuery#getEntityHints()} and
 *     {@link EntityAliasRegistry#extractEntities(String)}.</li>
 *     <li><b>Single entity</b>: either boosts exact entity matches and penalizes mismatched entity
 *     chunks ({@link Mode#BOOST_AND_PENALIZE}, default) so {@code XR-3000} does not outrank
 *     {@code XR-3000 Pro}, or applies a strict {@code containsAny(entityKeys, entities)} filter
 *     ({@link Mode#STRICT_FILTER}).</li>
 *     <li><b>Multiple entities</b> (e.g. comparison queries like {@code "对比 XR-3000 和 XR-3000 Pro"}):
 *     executes parallel per-entity scoped retrievals and interleaves hits round-robin so every
 *     compared entity is fairly represented.</li>
 * </ul>
 */
public class EntityAwareRetrievalRouter implements Retriever {

    public enum Mode {
        BOOST_AND_PENALIZE,
        STRICT_FILTER
    }

    public static final float DEFAULT_MATCH_BOOST = 1.35f;
    public static final float DEFAULT_MISMATCH_PENALTY = 0.45f;

    private final Retriever delegate;
    private final EntityAliasRegistry aliasRegistry;
    private final Mode mode;
    private final float matchBoostFactor;
    private final float mismatchPenaltyFactor;
    private final ThreadLocal<List<String>> lastDetectedEntities = new ThreadLocal<List<String>>();

    public EntityAwareRetrievalRouter(Retriever delegate) {
        this(delegate, new EntityAliasRegistry(), Mode.BOOST_AND_PENALIZE, DEFAULT_MATCH_BOOST, DEFAULT_MISMATCH_PENALTY);
    }

    public EntityAwareRetrievalRouter(Retriever delegate, EntityAliasRegistry aliasRegistry) {
        this(delegate, aliasRegistry, Mode.BOOST_AND_PENALIZE, DEFAULT_MATCH_BOOST, DEFAULT_MISMATCH_PENALTY);
    }

    public EntityAwareRetrievalRouter(Retriever delegate, EntityAliasRegistry aliasRegistry, Mode mode) {
        this(delegate, aliasRegistry, mode, DEFAULT_MATCH_BOOST, DEFAULT_MISMATCH_PENALTY);
    }

    public EntityAwareRetrievalRouter(Retriever delegate,
                                      EntityAliasRegistry aliasRegistry,
                                      Mode mode,
                                      float matchBoostFactor,
                                      float mismatchPenaltyFactor) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate retriever is required");
        }
        this.delegate = delegate;
        this.aliasRegistry = aliasRegistry == null ? new EntityAliasRegistry() : aliasRegistry;
        this.mode = mode == null ? Mode.BOOST_AND_PENALIZE : mode;
        this.matchBoostFactor = matchBoostFactor <= 0.0f ? DEFAULT_MATCH_BOOST : matchBoostFactor;
        this.mismatchPenaltyFactor = mismatchPenaltyFactor <= 0.0f ? DEFAULT_MISMATCH_PENALTY : mismatchPenaltyFactor;
    }

    /**
     * Returns the entities detected during the most recent {@link #retrieve(RagQuery)} call on the current thread.
     */
    public List<String> lastDetectedEntities() {
        List<String> entities = lastDetectedEntities.get();
        return entities == null || entities.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(entities));
    }

    @Override
    public List<RagHit> retrieve(RagQuery query) throws Exception {
        lastDetectedEntities.set(Collections.<String>emptyList());
        if (query == null) {
            return Collections.emptyList();
        }
        List<String> detected = detectEntities(query);
        lastDetectedEntities.set(detected.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(detected));

        RetrievalDiagnostics diagnostics = RetrievalDiagnostics.current();
        if (diagnostics != null && !detected.isEmpty()) {
            diagnostics.addDetectedEntities(detected);
        }

        if (detected.isEmpty()) {
            return delegate.retrieve(query);
        }
        if (detected.size() == 1) {
            return retrieveSingleEntity(query, detected.get(0));
        }
        return retrieveMultipleEntities(query, detected, diagnostics);
    }

    @Override
    public String retrieverSource() {
        return delegate.retrieverSource();
    }

    public List<String> detectEntities(RagQuery query) {
        if (query == null) {
            return Collections.emptyList();
        }
        List<String> entities = new ArrayList<String>();
        Set<String> seen = new LinkedHashSet<String>();
        if (query.getEntityHints() != null) {
            for (String hint : query.getEntityHints()) {
                String resolved = aliasRegistry.resolve(hint);
                addUniqueEntity(resolved, entities, seen);
            }
        }
        for (String extracted : aliasRegistry.extractEntities(query.getQuery())) {
            addUniqueEntity(extracted, entities, seen);
        }
        return entities;
    }

    private List<RagHit> retrieveSingleEntity(RagQuery query, String entity) throws Exception {
        int requestedTopK = query.getTopK() == null || query.getTopK() <= 0 ? 5 : query.getTopK().intValue();
        if (mode == Mode.STRICT_FILTER) {
            FilterExpression scopedFilter = FilterExpression.and(
                    query.getFilterExpression(),
                    FilterExpression.containsAny(RagMetadataKeys.ENTITY_KEYS, Collections.singletonList(entity)));
            RagQuery scopedQuery = query.toBuilder()
                    .filterExpression(scopedFilter)
                    .entityHints(Collections.singletonList(entity))
                    .build();
            return delegate.retrieve(scopedQuery);
        }

        int fetchTopK = Math.max(requestedTopK * 3, 15);
        RagQuery expandedQuery = query.toBuilder()
                .topK(Integer.valueOf(fetchTopK))
                .entityHints(Collections.singletonList(entity))
                .build();
        List<RagHit> rawHits = delegate.retrieve(expandedQuery);
        return scoreAndTrimForEntity(rawHits, entity, requestedTopK);
    }

    private List<RagHit> retrieveMultipleEntities(final RagQuery query,
                                                  final List<String> entities,
                                                  final RetrievalDiagnostics diagnostics) throws Exception {
        final int requestedTopK = query.getTopK() == null || query.getTopK() <= 0 ? 5 : query.getTopK().intValue();
        final int perEntityTopK = Math.max(2, (requestedTopK + entities.size() - 1) / entities.size() + 1);

        List<CompletableFuture<List<RagHit>>> futures =
                new ArrayList<CompletableFuture<List<RagHit>>>(entities.size());
        for (final String entity : entities) {
            futures.add(CompletableFuture.supplyAsync(new Supplier<List<RagHit>>() {
                @Override
                public List<RagHit> get() {
                    RetrievalDiagnostics previous = RetrievalDiagnostics.enter(diagnostics);
                    try {
                        return retrieveScopedBranch(query, entity, perEntityTopK);
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    } finally {
                        RetrievalDiagnostics.restore(previous);
                    }
                }
            }));
        }

        List<List<RagHit>> perEntityLists = new ArrayList<List<RagHit>>(entities.size());
        for (CompletableFuture<List<RagHit>> future : futures) {
            try {
                List<RagHit> branchHits = future.join();
                perEntityLists.add(branchHits == null ? Collections.<RagHit>emptyList() : branchHits);
            } catch (CompletionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof Exception) {
                    throw (Exception) cause;
                }
                throw ex;
            }
        }

        return interleaveRoundRobin(perEntityLists, requestedTopK);
    }

    private List<RagHit> retrieveScopedBranch(RagQuery query, String entity, int perEntityTopK) throws Exception {
        FilterExpression entityFilter = FilterExpression.and(
                query.getFilterExpression(),
                FilterExpression.containsAny(RagMetadataKeys.ENTITY_KEYS, Collections.singletonList(entity)));
        RagQuery strictQuery = query.toBuilder()
                .topK(Integer.valueOf(perEntityTopK))
                .filterExpression(entityFilter)
                .entityHints(Collections.singletonList(entity))
                .build();
        List<RagHit> scopedHits = delegate.retrieve(strictQuery);
        if (mode == Mode.STRICT_FILTER) {
            return scopedHits == null ? Collections.<RagHit>emptyList() : scopedHits;
        }
        if (scopedHits != null && !scopedHits.isEmpty()) {
            return scoreAndTrimForEntity(scopedHits, entity, perEntityTopK);
        }
        // Fallback if underlying store did not index entityKeys or chunks carry entityLabel only.
        RagQuery fallbackQuery = query.toBuilder()
                .topK(Integer.valueOf(Math.max(perEntityTopK * 3, 15)))
                .entityHints(Collections.singletonList(entity))
                .build();
        return scoreAndTrimForEntity(delegate.retrieve(fallbackQuery), entity, perEntityTopK);
    }

    private List<RagHit> scoreAndTrimForEntity(List<RagHit> rawHits, String targetEntity, int limit) {
        if (rawHits == null || rawHits.isEmpty()) {
            return Collections.emptyList();
        }
        String normalizedTarget = EntityAliasRegistry.normalizeKey(targetEntity);
        List<RagHit> adjusted = new ArrayList<RagHit>(rawHits.size());
        for (RagHit hit : rawHits) {
            if (hit == null) {
                continue;
            }
            RagHit copy = RagHitSupport.copy(hit);
            Set<String> hitEntities = extractHitEntities(copy);
            float baseScore = baseScore(copy);
            float factor = 1.0f;
            if (!hitEntities.isEmpty()) {
                if (hitEntities.contains(normalizedTarget)) {
                    factor = matchBoostFactor;
                } else {
                    factor = mismatchPenaltyFactor;
                }
            }
            float newScore = baseScore >= 0.0f ? baseScore * factor : baseScore / factor;
            copy.setScore(Float.valueOf(newScore));
            if (copy.getFusionScore() != null) {
                copy.setFusionScore(Float.valueOf(newScore));
            }
            if (copy.getRetrievalScore() != null || copy.getFusionScore() == null) {
                copy.setRetrievalScore(Float.valueOf(newScore));
            }
            adjusted.add(copy);
        }

        Collections.sort(adjusted, new Comparator<RagHit>() {
            @Override
            public int compare(RagHit left, RagHit right) {
                float l = left == null || left.getScore() == null ? Float.NEGATIVE_INFINITY : left.getScore().floatValue();
                float r = right == null || right.getScore() == null ? Float.NEGATIVE_INFINITY : right.getScore().floatValue();
                return Float.compare(r, l);
            }
        });

        int safeLimit = limit <= 0 ? adjusted.size() : Math.min(limit, adjusted.size());
        List<RagHit> trimmed = new ArrayList<RagHit>(adjusted.subList(0, safeLimit));
        RagHitSupport.assignRanks(trimmed);
        return trimmed;
    }

    private List<RagHit> interleaveRoundRobin(List<List<RagHit>> lists, int limit) {
        List<RagHit> result = new ArrayList<RagHit>();
        Set<String> seenKeys = new LinkedHashSet<String>();
        int maxDepth = 0;
        for (List<RagHit> list : lists) {
            if (list.size() > maxDepth) {
                maxDepth = list.size();
            }
        }
        for (int depth = 0; depth < maxDepth && result.size() < limit; depth++) {
            for (List<RagHit> list : lists) {
                if (depth >= list.size()) {
                    continue;
                }
                RagHit hit = list.get(depth);
                if (hit == null) {
                    continue;
                }
                String key = RagHitSupport.stableKey(hit, result.size());
                if (seenKeys.add(key)) {
                    result.add(RagHitSupport.copy(hit));
                    if (result.size() >= limit) {
                        break;
                    }
                }
            }
        }
        RagHitSupport.assignRanks(result);
        return result;
    }

    private Set<String> extractHitEntities(RagHit hit) {
        Set<String> entities = new LinkedHashSet<String>();
        if (hit.getEntityKeys() != null) {
            for (String key : hit.getEntityKeys()) {
                addNormalizedEntity(key, entities);
            }
        }
        addNormalizedEntity(hit.getEntityLabel(), entities);
        Map<String, Object> metadata = hit.getMetadata();
        if (metadata != null && !metadata.isEmpty()) {
            List<String> metaKeys = RagHitSupport.parseStringList(metadata.get(RagMetadataKeys.ENTITY_KEYS));
            if (metaKeys != null) {
                for (String key : metaKeys) {
                    addNormalizedEntity(key, entities);
                }
            }
            addNormalizedEntity(RagHitSupport.metadataString(metadata, RagMetadataKeys.ENTITY_LABEL), entities);
        }
        return entities;
    }

    private void addNormalizedEntity(String raw, Set<String> target) {
        if (raw == null || raw.trim().isEmpty()) {
            return;
        }
        String resolved = aliasRegistry.resolve(raw);
        String normalized = EntityAliasRegistry.normalizeKey(resolved);
        if (!normalized.isEmpty()) {
            target.add(normalized);
        }
        String rawNormalized = EntityAliasRegistry.normalizeKey(raw);
        if (!rawNormalized.isEmpty()) {
            target.add(rawNormalized);
        }
    }

    private void addUniqueEntity(String entity, List<String> target, Set<String> seen) {
        if (entity == null || entity.trim().isEmpty()) {
            return;
        }
        String normalized = EntityAliasRegistry.normalizeKey(entity);
        if (!normalized.isEmpty() && seen.add(normalized)) {
            target.add(entity.trim());
        }
    }

    private float baseScore(RagHit hit) {
        if (hit.getScore() != null) {
            return hit.getScore().floatValue();
        }
        if (hit.getFusionScore() != null) {
            return hit.getFusionScore().floatValue();
        }
        if (hit.getRetrievalScore() != null) {
            return hit.getRetrievalScore().floatValue();
        }
        return 1.0f;
    }
}
