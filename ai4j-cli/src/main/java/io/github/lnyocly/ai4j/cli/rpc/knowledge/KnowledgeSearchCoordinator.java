package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagQueryPlan;
import io.github.lnyocly.ai4j.rag.RagQueryPlanner;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagTrace;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IRerankService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Coordinates multi-dataset search (local + remote), full {@link RagTrace} X-ray aggregation,
 * document detail inspection (normalized content + parent/child chunks + offsets + tables/assets),
 * non-mutating live chunk preview, and asset serving.
 */
final class KnowledgeSearchCoordinator {

    private final KnowledgeStorageContext storage;
    private final KnowledgeExecutionEngine engine;
    private final RemoteRagConnector remoteConnector;
    private final Map<String, String> env;

    KnowledgeSearchCoordinator(KnowledgeStorageContext storage,
                               KnowledgeExecutionEngine engine,
                               RemoteRagConnector remoteConnector,
                               Map<String, String> env) {
        this.storage = storage;
        this.engine = engine;
        this.remoteConnector = remoteConnector;
        this.env = env;
    }

    KnowledgeDatasetModels.SearchResponse search(List<KnowledgeDatasetModels.DatasetRecord> targets,
                                                 KnowledgeDatasetModels.SearchRequest req,
                                                 IEmbeddingService emb,
                                                 String defaultEmbModel,
                                                 IRerankService rerank,
                                                 String rerankModel) {
        return search(targets, req, emb, defaultEmbModel, rerank, rerankModel, (Function<Boolean, RagQueryPlanner>) null);
    }

    KnowledgeDatasetModels.SearchResponse search(List<KnowledgeDatasetModels.DatasetRecord> targets,
                                                 KnowledgeDatasetModels.SearchRequest req,
                                                 IEmbeddingService emb,
                                                 String defaultEmbModel,
                                                 IRerankService rerank,
                                                 String rerankModel,
                                                 Supplier<RagQueryPlanner> queryPlannerSupplier) {
        return search(targets, req, emb, defaultEmbModel, rerank, rerankModel,
                queryPlannerSupplier == null ? null : new Function<Boolean, RagQueryPlanner>() {
                    @Override
                    public RagQueryPlanner apply(Boolean lexicalExpansion) {
                        return queryPlannerSupplier.get();
                    }
                });
    }

    KnowledgeDatasetModels.SearchResponse search(List<KnowledgeDatasetModels.DatasetRecord> targets,
                                                 KnowledgeDatasetModels.SearchRequest req,
                                                 IEmbeddingService emb,
                                                 String defaultEmbModel,
                                                 IRerankService rerank,
                                                 String rerankModel,
                                                 Function<Boolean, RagQueryPlanner> queryPlannerFactory) {
        long startNs = System.nanoTime();
        KnowledgeDatasetModels.SearchResponse resp = new KnowledgeDatasetModels.SearchResponse();
        resp.query = req.query.trim();

        List<ScoredHit> scoredHits = new ArrayList<ScoredHit>();
        List<RagHit> allRetrieved = new ArrayList<RagHit>();
        List<RagHit> allReranked = new ArrayList<RagHit>();
        List<String> allDegraded = new ArrayList<String>();
        List<String> allWarnings = new ArrayList<String>();
        Set<String> allCandidateEntities = new LinkedHashSet<String>();
        boolean anySufficient = false;
        boolean anyAmbiguous = false;
        boolean anyLowConfidence = false;
        long sumPlanMs = 0L, sumRetMs = 0L, sumRerankMs = 0L, sumAsmMs = 0L, sumExpMs = 0L;
        RagQueryPlan firstQueryPlan = null;
        RagQueryPlanner standardPlanner = null;
        boolean standardPlannerResolved = false;
        RagQueryPlanner lexicalPlanner = null;
        boolean lexicalPlannerResolved = false;

        for (KnowledgeDatasetModels.DatasetRecord rec : targets) {
            resp.searchedDatasetIds.add(rec.id);
            try {
                RagResult result;
                ScoreStrategy datasetStrategy;
                if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                    String token = remoteConnector.resolveToken(
                            rec.scope, storage.getRepoHash(), rec.id, rec.remote, storage.getCredentialsStore(), env);
                    RagQuery rq = RagQuery.builder()
                            .query(req.query.trim())
                            .dataset(rec.remote.remoteDataset)
                            .topK(req.topK == null ? Integer.valueOf(5) : req.topK)
                            .minScore(req.minScore)
                            .confidenceThreshold(req.confidenceThreshold)
                            .includeTrace(true)
                            .build();
                    result = remoteConnector.search(rec.remote, token, rq);
                    datasetStrategy = ScoreStrategy.REMOTE;
                } else {
                    RagPipelineProfile effectiveProfile =
                            KnowledgeDatasetRegistry.mergeRetrievalOverride(rec.profile, req.overrideProfile);
                    String embModel = !isBlank(effectiveProfile.getEmbeddingModel())
                            ? effectiveProfile.getEmbeddingModel().trim() : defaultEmbModel;
                    KnowledgeStorageContext.ScopeStores scopeStores = storage.storesFor(rec.scope);
                    boolean embeddingReady = emb != null && !isBlank(embModel) && scopeStores.vectorStore.size(rec.id) > 0;
                    boolean lexicalMode = effectiveProfile.getRetrievalMode() == RagPipelineProfile.RetrievalMode.LEXICAL_ONLY
                            || !embeddingReady;
                    RagQueryPlanner planner = null;
                    if (Boolean.TRUE.equals(effectiveProfile.getEnableQueryPlanner()) && queryPlannerFactory != null) {
                        if (lexicalMode) {
                            if (!lexicalPlannerResolved) {
                                lexicalPlanner = queryPlannerFactory.apply(Boolean.TRUE);
                                lexicalPlannerResolved = true;
                            }
                            planner = lexicalPlanner;
                        } else {
                            if (!standardPlannerResolved) {
                                standardPlanner = queryPlannerFactory.apply(Boolean.FALSE);
                                standardPlannerResolved = true;
                            }
                            planner = standardPlanner;
                        }
                    }
                    KnowledgeExecutionEngine.LocalSearchOutcome local = engine.searchLocalDataset(
                            scopeStores, rec, effectiveProfile, req, emb, embModel, rerank, rerankModel, planner);
                    result = local.result;
                    if (local.degradedToLexical) {
                        resp.degradedToLexical = true;
                    }
                    datasetStrategy = resolveDatasetStrategy(effectiveProfile, local.degradedToLexical);
                }
                if (result != null) {
                    boolean datasetHasHits = result.getHits() != null && !result.getHits().isEmpty();
                    if (datasetHasHits) {
                        for (RagHit hit : result.getHits()) {
                            if (hit != null) {
                                KnowledgeDatasetModels.SearchHitView hitView = KnowledgeExecutionEngine.toHitView(rec, hit, null);
                                ScoreStrategy hitStrategy = resolveHitStrategy(hitView, datasetStrategy);
                                scoredHits.add(new ScoredHit(hitView, hitStrategy, scoredHits.size()));
                            }
                        }
                    }
                    if (result.getCandidateEntities() != null) {
                        for (String entity : result.getCandidateEntities()) {
                            if (!isBlank(entity)) {
                                allCandidateEntities.add(entity.trim());
                            }
                        }
                    }
                    RagConfidenceStatus st = result.getConfidenceStatus();
                    if (st == RagConfidenceStatus.AMBIGUOUS_ENTITIES) {
                        anyAmbiguous = true;
                    } else if (st == RagConfidenceStatus.LOW_CONFIDENCE) {
                        anyLowConfidence = true;
                    } else if (st == RagConfidenceStatus.SUFFICIENT) {
                        if (datasetHasHits) {
                            anySufficient = true;
                        } else {
                            anyLowConfidence = true;
                        }
                    }
                    if (result.getTrace() != null) {
                        resp.perDatasetTraces.put(rec.id, result.getTrace());
                        if (firstQueryPlan == null && result.getTrace().getQueryPlan() != null) {
                            firstQueryPlan = result.getTrace().getQueryPlan();
                        }
                        if (result.getTrace().getRetrievedHits() != null) {
                            allRetrieved.addAll(result.getTrace().getRetrievedHits());
                        }
                        if (result.getTrace().getRerankedHits() != null) {
                            allReranked.addAll(result.getTrace().getRerankedHits());
                        }
                        if (result.getTrace().getDegradedSources() != null) {
                            allDegraded.addAll(result.getTrace().getDegradedSources());
                        }
                        if (result.getTrace().getWarnings() != null) {
                            allWarnings.addAll(result.getTrace().getWarnings());
                        }
                        sumPlanMs += result.getTrace().getPlanningDurationMs();
                        sumRetMs += result.getTrace().getRetrieveDurationMs();
                        sumRerankMs += result.getTrace().getRerankDurationMs();
                        sumAsmMs += result.getTrace().getAssembleDurationMs();
                        sumExpMs += result.getTrace().getExpandDurationMs();
                    }
                }
            } catch (Exception ex) {
                resp.datasetErrors.put(rec.id, ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            }
        }

        int limit = req.topK != null && req.topK.intValue() > 0 ? req.topK.intValue() : 8;
        List<KnowledgeDatasetModels.SearchHitView> allHits = mergeAndNormalizeHits(scoredHits, limit);

        StringBuilder ctx = new StringBuilder();
        for (int i = 0; i < allHits.size(); i++) {
            KnowledgeDatasetModels.SearchHitView hit = allHits.get(i);
            hit.citationId = "S" + (i + 1);
            RagCitation citation = KnowledgeExecutionEngine.toCitation(hit);
            resp.citations.add(citation);
            if (hit.mediaRefs != null) {
                resp.mediaRefs.addAll(hit.mediaRefs);
            }
            if (ctx.length() > 0) {
                ctx.append("\n\n");
            }
            ctx.append('[').append(hit.citationId).append("] ")
                    .append(firstNonBlank(hit.sourceName, hit.documentId, hit.datasetName));
            if (hit.pageNumber != null) {
                ctx.append(" / p.").append(hit.pageNumber);
            }
            if (!isBlank(hit.sectionTitle)) {
                ctx.append(" / ").append(hit.sectionTitle);
            }
            ctx.append('\n').append(isBlank(hit.displayContent) ? hit.content : hit.displayContent);
        }
        resp.hits = allHits;
        resp.context = ctx.toString();
        resp.elapsedMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
        resp.candidateEntities = new ArrayList<String>(allCandidateEntities);
        if (allHits.isEmpty()) {
            resp.confidenceStatus = RagConfidenceStatus.LOW_CONFIDENCE;
        } else if (req.confidenceThreshold != null && !meetsThreshold(allHits, req.confidenceThreshold)) {
            resp.confidenceStatus = RagConfidenceStatus.LOW_CONFIDENCE;
        } else if (anyAmbiguous) {
            resp.confidenceStatus = RagConfidenceStatus.AMBIGUOUS_ENTITIES;
        } else if (anySufficient) {
            resp.confidenceStatus = RagConfidenceStatus.SUFFICIENT;
        } else if (anyLowConfidence) {
            resp.confidenceStatus = RagConfidenceStatus.LOW_CONFIDENCE;
        } else {
            resp.confidenceStatus = RagConfidenceStatus.SUFFICIENT;
        }
        if (!Boolean.FALSE.equals(req.includeTrace)) {
            resp.trace = RagTrace.builder()
                    .queryPlan(firstQueryPlan)
                    .retrievedHits(allRetrieved)
                    .rerankedHits(allReranked)
                    .planningDurationMs(sumPlanMs)
                    .retrieveDurationMs(sumRetMs)
                    .rerankDurationMs(sumRerankMs)
                    .assembleDurationMs(sumAsmMs)
                    .expandDurationMs(sumExpMs)
                    .totalDurationMs(resp.elapsedMs)
                    .degradedSources(allDegraded)
                    .warnings(allWarnings)
                    .build();
        }
        return resp;
    }

    Map<String, Object> getDocumentDetail(KnowledgeDatasetModels.DatasetRecord rec, String documentId) throws IOException {
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return null;
        }
        KnowledgeStorageContext.ScopeStores stores = storage.storesFor(rec.scope);
        LocalFileDocumentChunkStore.StoredDocument doc = stores.chunkStore.getDocument(rec.id, documentId);
        if (doc == null) {
            return null;
        }
        List<RagMediaRef> assets = KnowledgeExecutionEngine.rewriteMediaRefUrls(
                rec.id, stores.mediaStore.listByDocument(rec.id, documentId));
        List<Map<String, Object>> chunkRows = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> tables = new ArrayList<Map<String, Object>>();
        if (doc.getChunks() != null) {
            for (RagChunk chunk : doc.getChunks()) {
                chunkRows.add(toChunkMap(rec.id, chunk));
                if (chunk.getContent() != null && looksLikeMarkdownTable(chunk.getContent())) {
                    Map<String, Object> tbl = new LinkedHashMap<String, Object>();
                    tbl.put("chunkId", chunk.getChunkId());
                    tbl.put("sectionTitle", chunk.getSectionTitle());
                    tbl.put("startOffset", chunk.getCharStart());
                    tbl.put("endOffset", chunk.getCharEnd());
                    tbl.put("content", chunk.getContent());
                    tables.add(tbl);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", rec.id);
        out.put("documentId", doc.getDocumentId());
        out.put("title", doc.getTitle());
        out.put("sourceName", doc.getSourceName());
        out.put("sourcePath", doc.getSourcePath());
        out.put("normalizedContent", doc.getNormalizedContent());
        out.put("metadata", doc.getMetadata());
        out.put("updatedAt", Long.valueOf(doc.getUpdatedAt()));
        out.put("chunks", chunkRows);
        out.put("mediaAssets", assets);
        out.put("tables", tables);
        return out;
    }

    Map<String, Object> previewDocumentChunks(KnowledgeDatasetModels.DatasetRecord rec,
                                              String documentId,
                                              String fileName,
                                              String content,
                                              String contentBase64,
                                              RagPipelineProfile.Preset preset,
                                              RagPipelineProfile customProfile) throws Exception {
        RagPipelineProfile effective = KnowledgeDatasetRegistry.mergeProfileUpdate(rec.profile, preset, customProfile);
        IngestionSource source;
        RagDocument doc;

        if (!isBlank(documentId) && isBlank(content) && isBlank(contentBase64)) {
            if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                throw new IllegalArgumentException("Document preview requires inline content for REMOTE datasets");
            }
            LocalFileDocumentChunkStore.StoredDocument stored =
                    storage.storesFor(rec.scope).chunkStore.getDocument(rec.id, documentId.trim());
            if (stored == null) {
                throw new IllegalArgumentException("Document not found: " + documentId);
            }
            source = IngestionSource.builder()
                    .name(firstNonBlank(stored.getSourceName(), stored.getDocumentId()))
                    .content(stored.getNormalizedContent())
                    .build();
            doc = RagDocument.builder()
                    .documentId(stored.getDocumentId())
                    .title(stored.getTitle())
                    .sourceName(stored.getSourceName())
                    .sourcePath(stored.getSourcePath())
                    .build();
        } else {
            String text = content != null ? content : decodeBase64Utf8(contentBase64);
            if (text == null) {
                throw new IllegalArgumentException("Either documentId, content, or contentBase64 is required");
            }
            String resolvedName = firstNonBlank(fileName, "preview.md");
            source = IngestionSource.builder().name(resolvedName).content(text).build();
            doc = RagDocument.builder()
                    .documentId(firstNonBlank(documentId, "preview"))
                    .title(resolvedName)
                    .sourceName(resolvedName)
                    .build();
        }

        KnowledgeExecutionEngine.PreviewOutcome preview = engine.previewChunks(doc, source, effective);
        List<Map<String, Object>> chunkRows = new ArrayList<Map<String, Object>>(preview.chunks.size());
        int parentCount = 0;
        for (RagChunk chunk : preview.chunks) {
            if (chunk.getChunkRole() == ChunkRole.PARENT) {
                parentCount++;
            }
            chunkRows.add(toChunkMap(rec.id, chunk));
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", rec.id);
        out.put("documentId", preview.document.getDocumentId());
        out.put("profile", preview.profile);
        out.put("normalizedContent", preview.normalizedContent);
        out.put("chunkCount", Integer.valueOf(chunkRows.size()));
        out.put("parentChunkCount", Integer.valueOf(parentCount));
        out.put("chunks", chunkRows);
        return out;
    }

    RemoteRagConnector.RemoteAsset loadAsset(KnowledgeDatasetModels.DatasetRecord rec, String assetId) throws IOException {
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            String token = remoteConnector.resolveToken(
                    rec.scope, storage.getRepoHash(), rec.id, rec.remote, storage.getCredentialsStore(), env);
            return remoteConnector.fetchAsset(rec.remote, token, assetId);
        }
        MediaAsset asset = storage.storesFor(rec.scope).mediaStore.load(assetId);
        if (asset == null || asset.getBytes() == null) {
            return null;
        }
        if (!isBlank(asset.getDataset()) && !rec.id.equals(asset.getDataset())) {
            return null;
        }
        return new RemoteRagConnector.RemoteAsset(
                asset.getBytes(),
                isBlank(asset.getMimeType()) ? "application/octet-stream" : asset.getMimeType());
    }

    private static boolean meetsThreshold(List<KnowledgeDatasetModels.SearchHitView> hits, Float threshold) {
        if (threshold == null) {
            return true;
        }
        Float best = null;
        for (KnowledgeDatasetModels.SearchHitView hit : hits) {
            if (hit != null && hit.score != null && (best == null || hit.score.floatValue() > best.floatValue())) {
                best = hit.score;
            }
        }
        return best != null && best.floatValue() >= threshold.floatValue();
    }

    static Map<String, Object> toChunkMap(String datasetId, RagChunk chunk) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("chunkId", chunk.getChunkId());
        m.put("documentId", chunk.getDocumentId());
        m.put("parentChunkId", chunk.getParentChunkId());
        m.put("chunkRole", chunk.getChunkRole() == null ? ChunkRole.STANDALONE.name() : chunk.getChunkRole().name());
        m.put("chunkStrategy", chunk.getChunkStrategy());
        m.put("chunkIndex", chunk.getChunkIndex());
        m.put("pageNumber", chunk.getPageNumber());
        m.put("pageEnd", chunk.getPageEnd());
        m.put("sectionTitle", chunk.getSectionTitle());
        m.put("startOffset", chunk.getCharStart());
        m.put("endOffset", chunk.getCharEnd());
        m.put("charStart", chunk.getCharStart());
        m.put("charEnd", chunk.getCharEnd());
        m.put("content", chunk.getContent());
        m.put("displayContent", isBlank(chunk.getDisplayContent()) ? chunk.getContent() : chunk.getDisplayContent());
        m.put("mediaRefs", KnowledgeExecutionEngine.rewriteMediaRefUrls(datasetId, chunk.getMediaRefs()));
        m.put("metadata", chunk.getMetadata());
        return m;
    }

    private static boolean looksLikeMarkdownTable(String text) {
        return text.contains("|") && text.contains("\n|") && (text.contains("---") || text.contains("|-"));
    }

    private static String decodeBase64Utf8(String raw) {
        if (isBlank(raw)) {
            return null;
        }
        String clean = raw.trim();
        int idx = clean.indexOf(";base64,");
        if (clean.startsWith("data:") && idx > 0) {
            clean = clean.substring(idx + ";base64,".length());
        }
        return new String(Base64.getMimeDecoder().decode(clean), StandardCharsets.UTF_8);
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) return null;
        for (String v : vals) {
            if (!isBlank(v)) return v.trim();
        }
        return null;
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }

    enum ScoreStrategy {
        RERANK(4),
        HYBRID_RRF(3),
        DENSE(2),
        REMOTE(1),
        BM25(0);

        final int priority;

        ScoreStrategy(int priority) {
            this.priority = priority;
        }
    }

    static final class ScoredHit {
        final KnowledgeDatasetModels.SearchHitView hit;
        final ScoreStrategy strategy;
        final int insertionOrder;
        float sortScore;

        ScoredHit(KnowledgeDatasetModels.SearchHitView hit, ScoreStrategy strategy, int insertionOrder) {
            this.hit = hit;
            this.strategy = strategy == null ? ScoreStrategy.BM25 : strategy;
            this.insertionOrder = insertionOrder;
            this.sortScore = hit == null || hit.score == null ? Float.NEGATIVE_INFINITY : hit.score.floatValue();
        }
    }

    static ScoreStrategy resolveDatasetStrategy(RagPipelineProfile effectiveProfile, boolean degradedToLexical) {
        if (degradedToLexical) {
            return ScoreStrategy.BM25;
        }
        RagPipelineProfile.RetrievalMode mode = effectiveProfile == null
                ? RagPipelineProfile.RetrievalMode.HYBRID
                : effectiveProfile.effectiveRetrievalMode();
        if (mode == RagPipelineProfile.RetrievalMode.LEXICAL_ONLY) {
            return ScoreStrategy.BM25;
        }
        if (mode == RagPipelineProfile.RetrievalMode.DENSE_ONLY) {
            return ScoreStrategy.DENSE;
        }
        return ScoreStrategy.HYBRID_RRF;
    }

    static ScoreStrategy resolveHitStrategy(KnowledgeDatasetModels.SearchHitView hit, ScoreStrategy fallback) {
        if (hit == null) {
            return fallback == null ? ScoreStrategy.BM25 : fallback;
        }
        if (hit.rerankScore != null) {
            return ScoreStrategy.RERANK;
        }
        if (hit.fusionScore != null) {
            return ScoreStrategy.HYBRID_RRF;
        }
        if (!isBlank(hit.retrieverSource)) {
            String src = hit.retrieverSource.trim().toLowerCase(java.util.Locale.ROOT);
            if (src.contains("hybrid") || src.contains("rrf")) {
                return ScoreStrategy.HYBRID_RRF;
            }
            if (src.contains("bm25") || src.contains("lexical")) {
                return ScoreStrategy.BM25;
            }
            if (src.contains("dense") || src.contains("vector")) {
                return ScoreStrategy.DENSE;
            }
        }
        return fallback == null ? ScoreStrategy.BM25 : fallback;
    }

    static List<KnowledgeDatasetModels.SearchHitView> mergeAndNormalizeHits(List<ScoredHit> candidates, int limit) {
        if (candidates == null || candidates.isEmpty()) {
            return new ArrayList<KnowledgeDatasetModels.SearchHitView>();
        }
        Map<ScoreStrategy, List<ScoredHit>> byStrategy = new LinkedHashMap<ScoreStrategy, List<ScoredHit>>();
        for (ScoredHit sh : candidates) {
            if (sh == null || sh.hit == null) {
                continue;
            }
            List<ScoredHit> group = byStrategy.get(sh.strategy);
            if (group == null) {
                group = new ArrayList<ScoredHit>();
                byStrategy.put(sh.strategy, group);
            }
            group.add(sh);
        }

        List<ScoredHit> merged = new ArrayList<ScoredHit>(candidates.size());
        if (byStrategy.size() <= 1) {
            for (List<ScoredHit> group : byStrategy.values()) {
                merged.addAll(group);
            }
            Collections.sort(merged, new Comparator<ScoredHit>() {
                @Override
                public int compare(ScoredHit a, ScoredHit b) {
                    int cmp = Float.compare(b.sortScore, a.sortScore);
                    return cmp != 0 ? cmp : Integer.compare(a.insertionOrder, b.insertionOrder);
                }
            });
        } else {
            // Multiple retrieval strategies (e.g. unbounded BM25 5-20 vs Hybrid RRF ~0.016):
            // normalize scores within each strategy into [0, 1] combining min-max & reciprocal rank.
            for (List<ScoredHit> group : byStrategy.values()) {
                Collections.sort(group, new Comparator<ScoredHit>() {
                    @Override
                    public int compare(ScoredHit a, ScoredHit b) {
                        int cmp = Float.compare(b.sortScore, a.sortScore);
                        return cmp != 0 ? cmp : Integer.compare(a.insertionOrder, b.insertionOrder);
                    }
                });
                float maxRaw = Float.NEGATIVE_INFINITY;
                float minRaw = Float.POSITIVE_INFINITY;
                for (ScoredHit sh : group) {
                    if (Float.isFinite(sh.sortScore)) {
                        if (sh.sortScore > maxRaw) maxRaw = sh.sortScore;
                        if (sh.sortScore < minRaw) minRaw = sh.sortScore;
                    }
                }
                boolean hasSpan = Float.isFinite(maxRaw) && Float.isFinite(minRaw) && (maxRaw - minRaw) > 1e-9f;
                for (int rank = 0; rank < group.size(); rank++) {
                    ScoredHit sh = group.get(rank);
                    float raw = sh.sortScore;
                    double valueNorm;
                    if (!Float.isFinite(raw)) {
                        valueNorm = 0.0d;
                    } else if (hasSpan) {
                        valueNorm = (double) (raw - minRaw) / (double) (maxRaw - minRaw);
                    } else {
                        valueNorm = raw > 0.0f ? 1.0d : 0.0d;
                    }
                    double rankNorm = 1.0d / (1.0d + 0.25d * (double) rank);
                    float normalized = (float) (0.55d * valueNorm + 0.45d * rankNorm);
                    if (sh.hit.retrievalScore == null && sh.hit.fusionScore == null
                            && sh.hit.rerankScore == null && Float.isFinite(raw)) {
                        sh.hit.retrievalScore = Float.valueOf(raw);
                    }
                    sh.hit.score = Float.valueOf(normalized);
                    sh.sortScore = normalized;
                    merged.add(sh);
                }
            }
            Collections.sort(merged, new Comparator<ScoredHit>() {
                @Override
                public int compare(ScoredHit a, ScoredHit b) {
                    int scoreCmp = Long.compare(quantizeNormalizedScore(b.sortScore), quantizeNormalizedScore(a.sortScore));
                    if (scoreCmp != 0) {
                        return scoreCmp;
                    }
                    int stratCmp = Integer.compare(b.strategy.priority, a.strategy.priority);
                    return stratCmp != 0 ? stratCmp : Integer.compare(a.insertionOrder, b.insertionOrder);
                }
            });
        }

        int cap = limit > 0 ? Math.min(limit, merged.size()) : merged.size();
        List<KnowledgeDatasetModels.SearchHitView> result = new ArrayList<KnowledgeDatasetModels.SearchHitView>(cap);
        for (int i = 0; i < cap; i++) {
            result.add(merged.get(i).hit);
        }
        return result;
    }

    private static long quantizeNormalizedScore(float score) {
        if (!Float.isFinite(score)) {
            return Long.MIN_VALUE;
        }
        double clamped = Math.max(0.0d, Math.min(1.0d, (double) score));
        return Math.round(clamped * 1_000_000.0d);
    }
}
