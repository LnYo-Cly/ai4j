package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.rag.Bm25Retriever;
import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.DefaultRagContextAssembler;
import io.github.lnyocly.ai4j.rag.DefaultRagService;
import io.github.lnyocly.ai4j.rag.DenseRetriever;
import io.github.lnyocly.ai4j.rag.HybridRetriever;
import io.github.lnyocly.ai4j.rag.LocalFileLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.ModelReranker;
import io.github.lnyocly.ai4j.rag.NoopReranker;
import io.github.lnyocly.ai4j.rag.ParentExpandingRetriever;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagQueryPlanner;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.RagTrace;
import io.github.lnyocly.ai4j.rag.Reranker;
import io.github.lnyocly.ai4j.rag.Retriever;
import io.github.lnyocly.ai4j.rag.RrfFusionStrategy;
import io.github.lnyocly.ai4j.rag.TextRedactor;
import io.github.lnyocly.ai4j.rag.ingestion.ChunkOffsetLocator;
import io.github.lnyocly.ai4j.rag.ingestion.Chunker;
import io.github.lnyocly.ai4j.rag.ingestion.DefaultMetadataEnricher;
import io.github.lnyocly.ai4j.rag.ingestion.DocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionPipeline;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionRequest;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionTrace;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocument;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.WhitespaceNormalizingDocumentProcessor;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IRerankService;
import io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport;
import io.github.lnyocly.ai4j.vector.store.LocalFileVectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Stateless execution engine handling ingestion (pure BM25 lexical-only fallback and full Hybrid
 * vector+lexical), live non-mutating chunk preview, local RAG search with full {@link RagTrace},
 * and atomic shadow reindexing across vector/lexical/chunk stores.
 */
public final class KnowledgeExecutionEngine {

    private final DocumentParserLoaderAdapter loaderAdapter;

    public KnowledgeExecutionEngine(DocumentParserLoaderAdapter loaderAdapter) {
        if (loaderAdapter == null) {
            throw new IllegalArgumentException("loaderAdapter is required");
        }
        this.loaderAdapter = loaderAdapter;
    }

    public IngestionResult ingestDocument(KnowledgeStorageContext.ScopeStores stores,
                                          String datasetId,
                                          RagDocument document,
                                          IngestionSource source,
                                          RagPipelineProfile profile,
                                          IEmbeddingService embeddingService,
                                          String embeddingModel,
                                          boolean replaceExisting) throws Exception {
        RagPipelineProfile effectiveProfile = profile == null ? RagPipelineProfile.autoRouting() : profile;
        Chunker chunker = effectiveProfile.buildChunker();
        boolean useDense = embeddingService != null
                && !isBlank(embeddingModel)
                && effectiveProfile.getRetrievalMode() != RagPipelineProfile.RetrievalMode.LEXICAL_ONLY;

        if (useDense) {
            IngestionPipeline.Builder pb = IngestionPipeline.builder()
                    .embeddingService(embeddingService)
                    .vectorStore(stores.vectorStore)
                    .lexicalIndexStore(stores.lexicalStore)
                    .documentChunkStore(stores.chunkStore)
                    .mediaAssetStore(stores.mediaStore)
                    .documentLoaders(Collections.<DocumentLoader>singletonList(loaderAdapter))
                    .defaultChunker(chunker)
                    .defaultEmbeddingModel(embeddingModel);
            if (Boolean.TRUE.equals(effectiveProfile.getEnableRedactor())) {
                pb.textRedactor(TextRedactor.standardPii());
            }
            IngestionPipeline pipeline = pb.build();
            IngestionRequest request = IngestionRequest.builder()
                    .dataset(datasetId)
                    .embeddingModel(embeddingModel)
                    .document(document)
                    .source(source)
                    .chunker(chunker)
                    .replaceExisting(Boolean.valueOf(replaceExisting))
                    .skipExistingContentHash(Boolean.FALSE)
                    .build();
            return pipeline.ingest(request);
        }

        return ingestLexicalOnly(stores, datasetId, document, source,
                effectiveProfile, chunker, replaceExisting);
    }

    public PreviewOutcome previewChunks(RagDocument document,
                                        IngestionSource source,
                                        RagPipelineProfile profile) throws Exception {
        RagPipelineProfile effectiveProfile = profile == null ? RagPipelineProfile.autoRouting() : profile;
        LoadedDocument loaded = loaderAdapter.load(source);
        loaded = new WhitespaceNormalizingDocumentProcessor().process(source, loaded);
        String content = loaded == null || loaded.getContent() == null ? "" : loaded.getContent();
        if (Boolean.TRUE.equals(effectiveProfile.getEnableRedactor())) {
            content = TextRedactor.standardPii().redact(content);
        }
        RagDocument resolvedDoc = mergeDocumentMetadata(document, source, loaded);
        List<RagChunk> normalized = chunkAndEnrich(resolvedDoc, content, effectiveProfile.buildChunker(), null);
        return new PreviewOutcome(resolvedDoc, content, effectiveProfile, normalized);
    }

    public LocalSearchOutcome searchLocalDataset(KnowledgeStorageContext.ScopeStores stores,
                                                 KnowledgeDatasetModels.DatasetRecord dataset,
                                                 RagPipelineProfile effectiveProfile,
                                                 KnowledgeDatasetModels.SearchRequest req,
                                                 IEmbeddingService embeddingService,
                                                 String embeddingModel,
                                                 IRerankService rerankService,
                                                 String rerankModel) throws Exception {
        return searchLocalDataset(stores, dataset, effectiveProfile, req,
                embeddingService, embeddingModel, rerankService, rerankModel, null);
    }

    public LocalSearchOutcome searchLocalDataset(KnowledgeStorageContext.ScopeStores stores,
                                                 KnowledgeDatasetModels.DatasetRecord dataset,
                                                 RagPipelineProfile effectiveProfile,
                                                 KnowledgeDatasetModels.SearchRequest req,
                                                 IEmbeddingService embeddingService,
                                                 String embeddingModel,
                                                 IRerankService rerankService,
                                                 String rerankModel,
                                                 RagQueryPlanner queryPlanner) throws Exception {
        RagPipelineProfile profile = effectiveProfile == null ? RagPipelineProfile.autoRouting() : effectiveProfile;
        LocalRagRuntime runtime = buildLocalRagRuntime(
                stores, dataset.id, profile, embeddingService, embeddingModel, rerankService, rerankModel, queryPlanner);

        int topK = req.topK != null && req.topK.intValue() > 0
                ? req.topK.intValue()
                : (profile.getTopK() != null && profile.getTopK().intValue() > 0 ? profile.getTopK().intValue() : 5);
        int searchTopK = profile.getSearchTopK() != null && profile.getSearchTopK().intValue() > topK
                ? profile.getSearchTopK().intValue()
                : Math.max(topK * 3, 15);
        Float confidenceThreshold = req.confidenceThreshold != null
                ? req.confidenceThreshold
                : profile.getConfidenceThreshold();

        RagQuery ragQuery = RagQuery.builder()
                .query(req.query)
                .dataset(dataset.id)
                .embeddingModel(runtime.embeddingReady ? embeddingModel : null)
                .topK(Integer.valueOf(searchTopK))
                .finalTopK(Integer.valueOf(topK))
                .minScore(req.minScore)
                .confidenceThreshold(confidenceThreshold)
                .includeTrace(!Boolean.FALSE.equals(req.includeTrace))
                .build();

        RagResult result = applyAutoAbstainIfNeeded(runtime.ragService.search(ragQuery), profile);
        if ((runtime.degradedNotice != null || !runtime.extraDegraded.isEmpty()) && result != null && result.getTrace() != null) {
            List<String> degraded = new ArrayList<String>(
                    result.getTrace().getDegradedSources() == null
                            ? Collections.<String>emptyList()
                            : result.getTrace().getDegradedSources());
            if (runtime.degradedNotice != null && !degraded.contains(runtime.degradedNotice)) {
                degraded.add(runtime.degradedNotice);
            }
            for (String item : runtime.extraDegraded) {
                if (!degraded.contains(item)) {
                    degraded.add(item);
                }
            }
            result.getTrace().setDegradedSources(degraded);
        }
        return new LocalSearchOutcome(result, runtime.degradedToLexical);
    }

    static RagResult applyAutoAbstainIfNeeded(RagResult result, RagPipelineProfile profile) {
        if (result == null || profile == null || !Boolean.TRUE.equals(profile.getAutoAbstain())
                || result.getConfidenceStatus() != RagConfidenceStatus.LOW_CONFIDENCE) {
            return result;
        }
        return RagResult.builder()
                .query(result.getQuery())
                .hits(Collections.<RagHit>emptyList())
                .context("")
                .citations(Collections.<RagCitation>emptyList())
                .sources(Collections.<RagCitation>emptyList())
                .mediaRefs(Collections.<RagMediaRef>emptyList())
                .confidenceStatus(result.getConfidenceStatus())
                .candidateEntities(result.getCandidateEntities())
                .trace(result.getTrace())
                .build();
    }

    LocalRagRuntime buildLocalRagRuntime(KnowledgeStorageContext.ScopeStores stores,
                                         String datasetId,
                                         RagPipelineProfile effectiveProfile,
                                         IEmbeddingService embeddingService,
                                         String embeddingModel,
                                         IRerankService rerankService,
                                         String rerankModel,
                                         RagQueryPlanner queryPlanner) throws Exception {
        RagPipelineProfile profile = effectiveProfile == null ? RagPipelineProfile.autoRouting() : effectiveProfile;
        int vectorSize = stores.vectorStore.size(datasetId);
        boolean embeddingReady = embeddingService != null && !isBlank(embeddingModel) && vectorSize > 0;
        RagPipelineProfile.RetrievalMode requestedMode = profile.getRetrievalMode() == null
                ? RagPipelineProfile.RetrievalMode.HYBRID
                : profile.getRetrievalMode();

        Retriever baseRetriever;
        boolean degradedToLexical = false;
        String degradedNotice = null;
        if (requestedMode == RagPipelineProfile.RetrievalMode.LEXICAL_ONLY || !embeddingReady) {
            baseRetriever = Bm25Retriever.fromStore(stores.lexicalStore);
            if (requestedMode != RagPipelineProfile.RetrievalMode.LEXICAL_ONLY) {
                degradedToLexical = true;
                degradedNotice = embeddingService == null || isBlank(embeddingModel)
                        ? "embedding_unconfigured->bm25"
                        : "empty_vector_index->bm25";
            }
        } else if (requestedMode == RagPipelineProfile.RetrievalMode.DENSE_ONLY) {
            baseRetriever = new DenseRetriever(embeddingService, stores.vectorStore);
        } else {
            Retriever dense = new DenseRetriever(embeddingService, stores.vectorStore);
            Retriever lexical = Bm25Retriever.fromStore(stores.lexicalStore);
            Double denseWeight = profile.getHybridVectorWeight();
            if (denseWeight != null && Math.abs(denseWeight.doubleValue() - 0.5d) >= 0.01d) {
                baseRetriever = KnowledgeModelClientAdapter.weightedHybridRetriever(dense, lexical, denseWeight.doubleValue());
            } else {
                baseRetriever = new HybridRetriever(Arrays.asList(dense, lexical), new RrfFusionStrategy());
            }
        }

        Retriever effectiveRetriever = new ParentExpandingRetriever(baseRetriever, stores.chunkStore);
        List<String> extraDegraded = new ArrayList<String>();
        Reranker reranker = new NoopReranker();
        if (Boolean.TRUE.equals(profile.getEnableReranker()) && rerankService != null && !isBlank(rerankModel)) {
            reranker = new SafeFallbackReranker(new ModelReranker(rerankService, rerankModel), extraDegraded);
        }
        RagQueryPlanner activePlanner = (Boolean.TRUE.equals(profile.getEnableQueryPlanner())
                || (degradedToLexical && queryPlanner != null)) ? queryPlanner : null;
        DefaultRagService ragService = new DefaultRagService(
                effectiveRetriever,
                reranker,
                new DefaultRagContextAssembler(),
                activePlanner,
                Boolean.TRUE.equals(profile.getEnableRedactor()) ? TextRedactor.standardPii() : TextRedactor.noop()
        );
        return new LocalRagRuntime(ragService, embeddingReady, degradedToLexical, degradedNotice, extraDegraded);
    }

    /**
     * Atomically rebuilds a dataset in isolated temporary shadow directories and swaps all three
     * local stores (vector, lexical, chunk) only after every document succeeds. Any failure or
     * cancellation cleans up shadow directories and leaves live indexes 100% untouched.
     */
    public ShadowRebuildOutcome shadowRebuild(KnowledgeStorageContext.ScopeStores liveStores,
                                              String datasetId,
                                              List<ReindexInput> inputs,
                                              RagPipelineProfile targetProfile,
                                              IEmbeddingService embeddingService,
                                              String embeddingModel,
                                              Consumer<KnowledgeDatasetModels.ProgressEvent> progressSink,
                                              AtomicBoolean cancelled,
                                              ShadowFaultInjector faultInjector) throws Exception {
        Path shadowBase = liveStores.shadowRootDir.resolve(UUID.randomUUID().toString());
        Files.createDirectories(shadowBase);
        KnowledgeStorageContext.ScopeStores shadowStores = new KnowledgeStorageContext.ScopeStores(shadowBase);
        int total = inputs == null ? 0 : inputs.size();
        int indexedDocs = 0;
        int totalChunks = 0;
        try {
            emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                    datasetId, "reindex", "preparing", 0, total, null,
                    "Preparing isolated shadow index for " + total + " documents"));
            if (inputs != null) {
                for (int i = 0; i < inputs.size(); i++) {
                    if (cancelled != null && cancelled.get()) {
                        emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                                datasetId, "reindex", "cancelled", i, total, null, "Shadow reindex cancelled"));
                        throw new IllegalStateException("Shadow reindex cancelled by user");
                    }
                    ReindexInput input = inputs.get(i);
                    emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                            datasetId, "reindex", "reindexing", i, total, input.document.getDocumentId(),
                            "Reindexing document " + (i + 1) + "/" + total));
                    if (faultInjector != null) {
                        faultInjector.beforeDocument(datasetId, input.document.getDocumentId(), i);
                    }
                    IngestionResult res = ingestDocument(
                            shadowStores, datasetId, input.document, input.source,
                            targetProfile, embeddingService, embeddingModel, true);
                    indexedDocs++;
                    if (res != null && res.getChunks() != null) {
                        totalChunks += res.getChunks().size();
                    }
                }
            }

            if (cancelled != null && cancelled.get()) {
                emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                        datasetId, "reindex", "cancelled", total, total, null, "Shadow reindex cancelled before swap"));
                throw new IllegalStateException("Shadow reindex cancelled before atomic swap");
            }

            // Ensure empty datasets still materialize valid shadow files so atomic swap clears old docs
            if (shadowStores.lexicalStore.size(datasetId) == 0) {
                shadowStores.lexicalStore.deleteDataset(datasetId);
            }
            if (shadowStores.chunkStore.listDocuments(datasetId).isEmpty()) {
                shadowStores.chunkStore.deleteDataset(datasetId);
            }
            boolean hasShadowVectors = shadowStores.vectorStore.size(datasetId) > 0;
            if (!hasShadowVectors) {
                shadowStores.vectorStore.delete(VectorDeleteRequest.builder()
                        .dataset(datasetId).deleteAll(true).build());
            }

            emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                    datasetId, "reindex", "swapping", total, total, null,
                    "Atomically swapping shadow indexes into live stores"));
            if (faultInjector != null) {
                faultInjector.beforeSwap(datasetId);
            }

            liveStores.mediaStore.replaceDatasetFrom(datasetId, shadowStores.mediaStore, datasetId);
            liveStores.chunkStore.replaceDatasetFrom(datasetId, shadowStores.chunkStore, datasetId);
            liveStores.lexicalStore.replaceDatasetFrom(datasetId, shadowStores.lexicalStore, datasetId);
            liveStores.vectorStore.replaceDatasetFrom(datasetId, shadowStores.vectorStore, datasetId);

            emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                    datasetId, "reindex", "completed", total, total, null,
                    "Shadow reindex completed (" + indexedDocs + " docs, " + totalChunks + " chunks)"));
            return new ShadowRebuildOutcome(indexedDocs, totalChunks, hasShadowVectors);
        } catch (Exception ex) {
            emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                    datasetId, "reindex", "failed", indexedDocs, total, null,
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
            throw ex;
        } finally {
            LocalFileStoreSupport.deleteQuietly(shadowBase);
        }
    }

    private IngestionResult ingestLexicalOnly(KnowledgeStorageContext.ScopeStores stores,
                                              String datasetId,
                                              RagDocument document,
                                              IngestionSource source,
                                              RagPipelineProfile profile,
                                              Chunker chunker,
                                              boolean replaceExisting) throws Exception {
        long t0 = System.nanoTime();
        LoadedDocument loaded = loaderAdapter.load(source);
        loaded = new WhitespaceNormalizingDocumentProcessor().process(source, loaded);
        String content = loaded == null || loaded.getContent() == null ? "" : loaded.getContent();
        if (Boolean.TRUE.equals(profile.getEnableRedactor())) {
            content = TextRedactor.standardPii().redact(content);
        }
        if (content.trim().isEmpty()) {
            throw new IllegalStateException("Loaded document content is empty");
        }
        RagDocument resolvedDoc = mergeDocumentMetadata(document, source, loaded);
        long t1 = System.nanoTime();

        List<RagChunk> allChunks = chunkAndEnrich(resolvedDoc, content, chunker, datasetId);
        List<RagChunk> parentChunks = new ArrayList<RagChunk>();
        List<RagChunk> searchableChunks = new ArrayList<RagChunk>();
        for (RagChunk chunk : allChunks) {
            if (chunk.getChunkRole() == ChunkRole.PARENT) {
                parentChunks.add(chunk);
            } else {
                searchableChunks.add(chunk);
            }
        }
        long t2 = System.nanoTime();

        if (replaceExisting) {
            stores.vectorStore.delete(VectorDeleteRequest.builder()
                    .dataset(datasetId)
                    .filter(Collections.<String, Object>singletonMap(RagMetadataKeys.DOCUMENT_ID, resolvedDoc.getDocumentId()))
                    .build());
            stores.lexicalStore.deleteByDocument(datasetId, resolvedDoc.getDocumentId());
            if (loaded != null && loaded.getAssets() != null && !loaded.getAssets().isEmpty()) {
                stores.mediaStore.deleteByDocument(datasetId, resolvedDoc.getDocumentId());
            }
        }
        if (loaded != null && loaded.getAssets() != null && !loaded.getAssets().isEmpty()) {
            for (io.github.lnyocly.ai4j.rag.ingestion.MediaAsset asset : loaded.getAssets()) {
                if (asset != null) {
                    stores.mediaStore.save(asset.toBuilder()
                            .dataset(datasetId)
                            .documentId(resolvedDoc.getDocumentId())
                            .build());
                }
            }
        }
        int upserted = stores.lexicalStore.upsert(datasetId, searchableChunks);
        stores.chunkStore.saveDocument(datasetId, resolvedDoc, content, allChunks);
        long t3 = System.nanoTime();

        return IngestionResult.builder()
                .dataset(datasetId)
                .embeddingModel(null)
                .source(source)
                .document(resolvedDoc)
                .chunks(allChunks)
                .records(Collections.<io.github.lnyocly.ai4j.vector.store.VectorRecord>emptyList())
                .upsertedCount(upserted)
                .skippedCount(0)
                .deletedCount(0)
                .parentChunkCount(parentChunks.size())
                .trace(IngestionTrace.builder()
                        .loadDurationMs(ms(t1 - t0))
                        .chunkDurationMs(ms(t2 - t1))
                        .embedDurationMs(0L)
                        .upsertDurationMs(ms(t3 - t2))
                        .totalDurationMs(ms(t3 - t0))
                        .chunkCount(allChunks.size())
                        .parentChunkCount(parentChunks.size())
                        .build())
                .build();
    }

    private static List<RagChunk> chunkAndEnrich(RagDocument document,
                                                 String normalizedContent,
                                                 Chunker chunker,
                                                 String datasetId) throws Exception {
        List<RagChunk> rawChunks = chunker.chunk(document, normalizedContent);
        List<RagChunk> normalized = new ArrayList<RagChunk>(rawChunks == null ? 0 : rawChunks.size());
        if (rawChunks != null) {
            int idx = 0;
            for (RagChunk chunk : rawChunks) {
                if (chunk == null || isBlank(chunk.getContent())) {
                    continue;
                }
                String chunkId = isBlank(chunk.getChunkId())
                        ? (document.getDocumentId() + "#c" + idx)
                        : chunk.getChunkId().trim();
                RagChunk copy = chunk.toBuilder()
                        .chunkId(chunkId)
                        .documentId(document.getDocumentId())
                        .chunkIndex(chunk.getChunkIndex() == null ? Integer.valueOf(idx) : chunk.getChunkIndex())
                        .chunkRole(chunk.getChunkRole() == null ? ChunkRole.STANDALONE : chunk.getChunkRole())
                        .displayContent(isBlank(chunk.getDisplayContent()) ? chunk.getContent() : chunk.getDisplayContent())
                        .build();
                normalized.add(copy);
                idx++;
            }
        }
        ChunkOffsetLocator.locateAll(normalized, normalizedContent);

        DefaultMetadataEnricher enricher = new DefaultMetadataEnricher();
        for (RagChunk chunk : normalized) {
            Map<String, Object> meta = new LinkedHashMap<String, Object>();
            if (document.getMetadata() != null) {
                meta.putAll(document.getMetadata());
            }
            if (chunk.getMetadata() != null) {
                meta.putAll(chunk.getMetadata());
            }
            enricher.enrich(document, chunk, meta);
            if (!isBlank(datasetId)) {
                meta.put(RagMetadataKeys.DATASET, datasetId);
            }
            meta.put(RagMetadataKeys.CONTENT_HASH,
                    DocumentParserService.sha256Hex(chunk.getContent().getBytes(StandardCharsets.UTF_8)));
            chunk.setMetadata(meta);
        }
        return normalized;
    }

    private static RagDocument mergeDocumentMetadata(RagDocument base, IngestionSource source, LoadedDocument loaded) {
        String docId = base != null && !isBlank(base.getDocumentId())
                ? base.getDocumentId().trim()
                : ("doc-" + UUID.randomUUID().toString().substring(0, 8));
        String sourceName = firstNonBlank(
                base == null ? null : base.getSourceName(),
                loaded == null ? null : loaded.getSourceName(),
                source == null ? null : source.getName(),
                docId);
        String sourcePath = firstNonBlank(
                base == null ? null : base.getSourcePath(),
                loaded == null ? null : loaded.getSourcePath(),
                source == null ? null : source.getPath());
        String baseTitle = base == null ? null : base.getTitle();
        String obsidianTitle = loaded != null && loaded.getMetadata() != null && loaded.getMetadata().get("obsidianTitle") != null
                ? String.valueOf(loaded.getMetadata().get("obsidianTitle")) : null;
        boolean baseIsPathOrName = isBlank(baseTitle) || baseTitle.equals(sourceName) || baseTitle.equals(sourcePath);
        String title = baseIsPathOrName ? firstNonBlank(obsidianTitle, baseTitle, sourceName, docId) : firstNonBlank(baseTitle, sourceName, docId);
        String sourceUri = firstNonBlank(
                base == null ? null : base.getSourceUri(),
                loaded == null ? null : loaded.getSourceUri(),
                source == null ? null : source.getUri());
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        if (loaded != null && loaded.getMetadata() != null) {
            meta.putAll(loaded.getMetadata());
        }
        if (base != null && base.getMetadata() != null) {
            meta.putAll(base.getMetadata());
        }
        if (loaded != null && !isBlank(loaded.getMimeType())) {
            meta.put("mimeType", loaded.getMimeType());
        }
        return RagDocument.builder()
                .documentId(docId)
                .title(title)
                .sourceName(sourceName)
                .sourcePath(sourcePath)
                .sourceUri(sourceUri)
                .tenant(base == null ? null : base.getTenant())
                .biz(base == null ? null : base.getBiz())
                .version(base == null ? null : base.getVersion())
                .entityKeys(base == null ? null : base.getEntityKeys())
                .entityLabel(base == null ? null : base.getEntityLabel())
                .allowedRoles(base == null ? null : base.getAllowedRoles())
                .knowledgeLayer(base == null ? null : base.getKnowledgeLayer())
                .metadata(meta)
                .build();
    }

    public static KnowledgeDatasetModels.SearchHitView toHitView(KnowledgeDatasetModels.DatasetRecord dataset,
                                                                 RagHit hit,
                                                                 String citationId) {
        KnowledgeDatasetModels.SearchHitView view = new KnowledgeDatasetModels.SearchHitView();
        view.citationId = citationId;
        view.datasetId = dataset.id;
        view.datasetName = dataset.name;
        view.scope = dataset.scope;
        view.chunkId = hit.getId();
        view.documentId = hit.getDocumentId();
        view.parentChunkId = hit.getParentChunkId();
        view.sourceName = hit.getSourceName();
        view.sourcePath = hit.getSourcePath();
        view.sectionTitle = hit.getSectionTitle();
        view.pageNumber = hit.getPageNumber();
        view.pageEnd = hit.getPageEnd();
        view.chunkIndex = hit.getChunkIndex();

        Map<String, Object> meta = hit.getMetadata();
        Integer startOffset = hit.getCharStart();
        if (startOffset == null && meta != null) {
            startOffset = parseInteger(meta.get(RagMetadataKeys.START_OFFSET));
            if (startOffset == null) {
                startOffset = parseInteger(meta.get(RagMetadataKeys.CHAR_START));
            }
        }
        Integer endOffset = hit.getCharEnd();
        if (endOffset == null && meta != null) {
            endOffset = parseInteger(meta.get(RagMetadataKeys.END_OFFSET));
            if (endOffset == null) {
                endOffset = parseInteger(meta.get(RagMetadataKeys.CHAR_END));
            }
        }
        view.startOffset = startOffset;
        view.endOffset = endOffset;
        view.charStart = startOffset;
        view.charEnd = endOffset;
        view.score = hit.getScore();
        view.retrievalScore = hit.getRetrievalScore();
        view.fusionScore = hit.getFusionScore();
        view.rerankScore = hit.getRerankScore();
        view.retrieverSource = hit.getRetrieverSource();
        view.content = hit.getContent();
        view.displayContent = isBlank(hit.getDisplayContent()) ? hit.getContent() : hit.getDisplayContent();
        view.mediaRefs = rewriteMediaRefUrls(dataset.id, hit.getMediaRefs());
        view.scoreDetails = hit.getScoreDetails();
        view.metadata = meta == null ? null : new LinkedHashMap<String, Object>(meta);
        return view;
    }

    public static List<RagMediaRef> rewriteMediaRefUrls(String datasetId, List<RagMediaRef> refs) {
        if (refs == null || refs.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagMediaRef> out = new ArrayList<RagMediaRef>(refs.size());
        for (RagMediaRef ref : refs) {
            if (ref == null) {
                continue;
            }
            String url = ref.getUrl();
            if (!isBlank(ref.getAssetId()) && !isBlank(datasetId)) {
                url = "/api/knowledge/assets/" + datasetId + "/" + ref.getAssetId().trim();
            }
            out.add(RagMediaRef.builder()
                    .assetId(ref.getAssetId())
                    .kind(ref.getKind())
                    .url(url)
                    .mimeType(ref.getMimeType())
                    .caption(ref.getCaption())
                    .visualDescription(ref.getVisualDescription())
                    .pageNumber(ref.getPageNumber())
                    .bbox(ref.getBbox())
                    .build());
        }
        return out;
    }

    public static RagCitation toCitation(KnowledgeDatasetModels.SearchHitView hit) {
        String text = isBlank(hit.displayContent) ? hit.content : hit.displayContent;
        String snippet = text == null ? "" : (text.length() > 360 ? text.substring(0, 360) + "..." : text);
        return RagCitation.builder()
                .citationId(hit.citationId)
                .documentId(hit.documentId)
                .chunkId(hit.chunkId)
                .sourceName(firstNonBlank(hit.sourceName, hit.documentId, hit.datasetName))
                .sourcePath(hit.sourcePath)
                .pageNumber(hit.pageNumber)
                .pageEnd(hit.pageEnd)
                .sectionTitle(hit.sectionTitle)
                .charStart(hit.startOffset)
                .charEnd(hit.endOffset)
                .mediaRefs(hit.mediaRefs)
                .score(hit.score)
                .snippet(snippet)
                .build();
    }

    private static void emit(Consumer<KnowledgeDatasetModels.ProgressEvent> sink,
                             KnowledgeDatasetModels.ProgressEvent ev) {
        if (sink != null && ev != null) {
            sink.accept(ev);
        }
    }

    private static long ms(long nanos) {
        return Math.max(0L, nanos / 1_000_000L);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (!isBlank(v)) return v.trim();
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static Integer parseInteger(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Integer.valueOf(((Number) value).intValue());
        }
        try {
            return Integer.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static final class SafeFallbackReranker implements Reranker {
        private final Reranker delegate;
        private final List<String> warnings;

        SafeFallbackReranker(Reranker delegate, List<String> warnings) {
            this.delegate = delegate;
            this.warnings = warnings;
        }

        @Override
        public List<RagHit> rerank(String query, List<RagHit> hits) {
            try {
                return delegate.rerank(query, hits);
            } catch (Exception ex) {
                if (warnings != null) {
                    warnings.add("reranker_fallback: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
                }
                return hits == null ? Collections.<RagHit>emptyList() : hits;
            }
        }

        @Override
        public List<RagHit> rerank(RagQuery query, List<RagHit> hits) {
            try {
                return delegate.rerank(query, hits);
            } catch (Exception ex) {
                if (warnings != null) {
                    warnings.add("reranker_fallback: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
                }
                return hits == null ? Collections.<RagHit>emptyList() : hits;
            }
        }
    }

    public interface ShadowFaultInjector {
        void beforeDocument(String datasetId, String documentId, int index) throws Exception;
        void beforeSwap(String datasetId) throws Exception;
    }

    public static final class ReindexInput {
        public final RagDocument document;
        public final IngestionSource source;

        public ReindexInput(RagDocument document, IngestionSource source) {
            this.document = document;
            this.source = source;
        }
    }

    public static final class PreviewOutcome {
        public final RagDocument document;
        public final String normalizedContent;
        public final RagPipelineProfile profile;
        public final List<RagChunk> chunks;

        public PreviewOutcome(RagDocument document, String normalizedContent, RagPipelineProfile profile, List<RagChunk> chunks) {
            this.document = document;
            this.normalizedContent = normalizedContent;
            this.profile = profile;
            this.chunks = chunks;
        }
    }

    public static final class LocalSearchOutcome {
        public final RagResult result;
        public final boolean degradedToLexical;

        public LocalSearchOutcome(RagResult result, boolean degradedToLexical) {
            this.result = result;
            this.degradedToLexical = degradedToLexical;
        }
    }

    static final class LocalRagRuntime {
        final RagService ragService;
        final boolean embeddingReady;
        final boolean degradedToLexical;
        final String degradedNotice;
        final List<String> extraDegraded;

        LocalRagRuntime(RagService ragService,
                        boolean embeddingReady,
                        boolean degradedToLexical,
                        String degradedNotice,
                        List<String> extraDegraded) {
            this.ragService = ragService;
            this.embeddingReady = embeddingReady;
            this.degradedToLexical = degradedToLexical;
            this.degradedNotice = degradedNotice;
            this.extraDegraded = extraDegraded;
        }
    }

    public static final class ShadowRebuildOutcome {
        public final int documentCount;
        public final int chunkCount;
        public final boolean hasVectors;

        public ShadowRebuildOutcome(int documentCount, int chunkCount, boolean hasVectors) {
            this.documentCount = documentCount;
            this.chunkCount = chunkCount;
            this.hasVectors = hasVectors;
        }
    }
}
