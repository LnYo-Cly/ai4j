package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.exception.AiAuthException;
import io.github.lnyocly.ai4j.exception.AiClientException;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.EmbeddingInputAdapter;
import io.github.lnyocly.ai4j.rag.LexicalIndexStore;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.TextRedactor;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorExistsRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorStoreCapabilities;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Enterprise RAG ingestion orchestration layer:
 * source -> load -> media extraction / vision processors -> chunking -> layout-anchor mapping ->
 * metadata enrichment -> PII redaction -> resilient embedding -> atomic replace / dual-write indexing.
 */
public class IngestionPipeline {

    private static final int DEFAULT_BATCH_SIZE = 32;
    private static final int DEFAULT_MAX_RETRY_ATTEMPTS = 3;
    private static final long DEFAULT_RETRY_BACKOFF_MS = 250L;

    private final IEmbeddingService embeddingService;
    private final VectorStore vectorStore;
    private final LexicalIndexStore lexicalIndexStore;
    private final DocumentChunkStore documentChunkStore;
    private final MediaAssetStore mediaAssetStore;
    private final TextRedactor textRedactor;
    private final EmbeddingInputAdapter embeddingInputAdapter;
    private final List<DocumentLoader> documentLoaders;
    private final Chunker defaultChunker;
    private final List<LoadedDocumentProcessor> defaultDocumentProcessors;
    private final List<MetadataEnricher> defaultMetadataEnrichers;
    private final String defaultEmbeddingModel;

    public IngestionPipeline(IEmbeddingService embeddingService, VectorStore vectorStore) {
        this(
                embeddingService,
                vectorStore,
                Arrays.<DocumentLoader>asList(new TextDocumentLoader(), new TikaDocumentLoader()),
                new RecursiveTextChunker(1000, 200),
                Collections.<LoadedDocumentProcessor>singletonList(new WhitespaceNormalizingDocumentProcessor()),
                Collections.<MetadataEnricher>singletonList(new DefaultMetadataEnricher())
        );
    }

    public IngestionPipeline(IEmbeddingService embeddingService,
                             VectorStore vectorStore,
                             List<DocumentLoader> documentLoaders,
                             Chunker defaultChunker,
                             List<MetadataEnricher> defaultMetadataEnrichers) {
        this(embeddingService, vectorStore, documentLoaders, defaultChunker, null, defaultMetadataEnrichers);
    }

    public IngestionPipeline(IEmbeddingService embeddingService,
                             VectorStore vectorStore,
                             List<DocumentLoader> documentLoaders,
                             Chunker defaultChunker,
                             List<LoadedDocumentProcessor> defaultDocumentProcessors,
                             List<MetadataEnricher> defaultMetadataEnrichers) {
        this(embeddingService, vectorStore, documentLoaders, defaultChunker, defaultDocumentProcessors, defaultMetadataEnrichers, null);
    }

    public IngestionPipeline(IEmbeddingService embeddingService,
                             VectorStore vectorStore,
                             List<DocumentLoader> documentLoaders,
                             Chunker defaultChunker,
                             List<LoadedDocumentProcessor> defaultDocumentProcessors,
                             List<MetadataEnricher> defaultMetadataEnrichers,
                             String defaultEmbeddingModel) {
        if (embeddingService == null) {
            throw new IllegalArgumentException("embeddingService is required");
        }
        if (vectorStore == null) {
            throw new IllegalArgumentException("vectorStore is required");
        }
        this.embeddingService = embeddingService;
        this.vectorStore = vectorStore;
        this.lexicalIndexStore = null;
        this.documentChunkStore = null;
        this.mediaAssetStore = null;
        this.textRedactor = TextRedactor.noop();
        this.embeddingInputAdapter = EmbeddingInputAdapter.textOnly();
        this.documentLoaders = documentLoaders == null
                ? Collections.<DocumentLoader>emptyList()
                : new ArrayList<DocumentLoader>(documentLoaders);
        this.defaultChunker = defaultChunker == null ? new RecursiveTextChunker(1000, 200) : defaultChunker;
        this.defaultDocumentProcessors = defaultDocumentProcessors == null
                ? Collections.<LoadedDocumentProcessor>singletonList(new WhitespaceNormalizingDocumentProcessor())
                : new ArrayList<LoadedDocumentProcessor>(defaultDocumentProcessors);
        this.defaultMetadataEnrichers = defaultMetadataEnrichers == null
                ? Collections.<MetadataEnricher>singletonList(new DefaultMetadataEnricher())
                : new ArrayList<MetadataEnricher>(defaultMetadataEnrichers);
        this.defaultEmbeddingModel = defaultEmbeddingModel;
    }

    private IngestionPipeline(Builder builder) {
        this.embeddingService = builder.embeddingService;
        this.vectorStore = builder.vectorStore;
        this.lexicalIndexStore = builder.lexicalIndexStore;
        this.documentChunkStore = builder.documentChunkStore;
        this.mediaAssetStore = builder.mediaAssetStore;
        this.textRedactor = builder.textRedactor == null ? TextRedactor.noop() : builder.textRedactor;
        this.embeddingInputAdapter = builder.embeddingInputAdapter == null
                ? EmbeddingInputAdapter.textOnly()
                : builder.embeddingInputAdapter;
        this.documentLoaders = builder.documentLoaders == null
                ? Arrays.<DocumentLoader>asList(new TextDocumentLoader(), new TikaDocumentLoader())
                : new ArrayList<DocumentLoader>(builder.documentLoaders);
        this.defaultChunker = builder.defaultChunker == null
                ? new RecursiveTextChunker(1000, 200)
                : builder.defaultChunker;
        this.defaultDocumentProcessors = builder.defaultDocumentProcessors == null
                ? Collections.<LoadedDocumentProcessor>singletonList(new WhitespaceNormalizingDocumentProcessor())
                : new ArrayList<LoadedDocumentProcessor>(builder.defaultDocumentProcessors);
        this.defaultMetadataEnrichers = builder.defaultMetadataEnrichers == null
                ? Collections.<MetadataEnricher>singletonList(new DefaultMetadataEnricher())
                : new ArrayList<MetadataEnricher>(builder.defaultMetadataEnrichers);
        this.defaultEmbeddingModel = builder.defaultEmbeddingModel;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Re-indexes a document cleanly by enabling {@code replaceExisting=true} (and disabling content-hash skipping)
     * so previous chunks across all configured stores are removed before new chunks are written.
     */
    public IngestionResult reindex(IngestionRequest request) throws Exception {
        if (request == null) {
            throw new IllegalArgumentException("request is required");
        }
        IngestionRequest reindexRequest = IngestionRequest.builder()
                .dataset(request.getDataset())
                .embeddingModel(request.getEmbeddingModel())
                .document(request.getDocument())
                .source(request.getSource())
                .chunker(request.getChunker())
                .documentProcessors(request.getDocumentProcessors())
                .metadataEnrichers(request.getMetadataEnrichers())
                .batchSize(request.getBatchSize())
                .upsert(request.getUpsert())
                .skipExistingContentHash(Boolean.FALSE)
                .replaceExisting(Boolean.TRUE)
                .progressListener(request.getProgressListener())
                .maxRetryAttempts(request.getMaxRetryAttempts())
                .retryBackoffMs(request.getRetryBackoffMs())
                .build();
        return ingest(reindexRequest);
    }

    /**
     * Deletes a document and all of its artifacts across {@link VectorStore}, {@link LexicalIndexStore},
     * {@link DocumentChunkStore}, and {@link MediaAssetStore}.
     */
    public boolean deleteDocument(String dataset, String documentId) throws Exception {
        if (isBlank(dataset)) {
            throw new IllegalArgumentException("dataset is required");
        }
        if (isBlank(documentId)) {
            throw new IllegalArgumentException("documentId is required");
        }
        String trimmedDataset = dataset.trim();
        String trimmedDocId = documentId.trim();
        boolean deletedAny = false;
        if (vectorStore != null) {
            boolean removed = vectorStore.delete(VectorDeleteRequest.builder()
                    .dataset(trimmedDataset)
                    .filter(Collections.<String, Object>singletonMap(RagMetadataKeys.DOCUMENT_ID, trimmedDocId))
                    .build());
            deletedAny = deletedAny || removed;
        }
        if (lexicalIndexStore != null) {
            boolean removed = lexicalIndexStore.deleteByDocument(trimmedDataset, trimmedDocId);
            deletedAny = deletedAny || removed;
        }
        if (documentChunkStore != null) {
            boolean removed = documentChunkStore.deleteByDocument(trimmedDataset, trimmedDocId);
            deletedAny = deletedAny || removed;
        }
        if (mediaAssetStore != null) {
            boolean removed = mediaAssetStore.deleteByDocument(trimmedDocId);
            deletedAny = deletedAny || removed;
        }
        return deletedAny;
    }

    /**
     * Dry-run preview for frontend chunking consoles: executes Load + Process + Chunk + Layout-Anchor Mapping +
     * Metadata Enrichment WITHOUT calling the embedding model or writing to any store.
     */
    public List<RagChunk> previewChunks(IngestionRequest request) throws Exception {
        if (request == null) {
            throw new IllegalArgumentException("request is required");
        }
        PreparedIngestion prepared = prepareIngestion(request, false, request.getProgressListener());
        return prepared.chunks;
    }

    public IngestionResult ingest(IngestionRequest request) throws Exception {
        if (request == null) {
            throw new IllegalArgumentException("request is required");
        }
        if (isBlank(request.getDataset())) {
            throw new IllegalArgumentException("dataset is required");
        }
        if (embeddingService == null) {
            throw new IllegalStateException("embeddingService is required for ingest");
        }
        if (vectorStore == null) {
            throw new IllegalStateException("vectorStore is required for ingest");
        }
        String embeddingModel = isBlank(request.getEmbeddingModel()) ? defaultEmbeddingModel : request.getEmbeddingModel();
        if (isBlank(embeddingModel)) {
            throw new IllegalArgumentException("embeddingModel is required");
        }

        IngestionProgressListener listener = request.getProgressListener();
        String currentDocId = request.getDocument() == null ? null : request.getDocument().getDocumentId();
        try {
            PreparedIngestion prepared = prepareIngestion(request, true, listener);
            RagDocument document = prepared.document;
            currentDocId = document.getDocumentId();
            List<RagChunk> chunks = prepared.chunks;

            if (chunks.isEmpty()) {
                long tEnd = System.nanoTime();
                emitProgress(listener, IngestionProgressEvent.Stage.COMPLETED, currentDocId, 1, 1,
                        "Ingestion completed with 0 chunks");
                return IngestionResult.builder()
                        .dataset(request.getDataset())
                        .embeddingModel(embeddingModel)
                        .source(request.getSource())
                        .document(document)
                        .chunks(Collections.<RagChunk>emptyList())
                        .records(Collections.<VectorRecord>emptyList())
                        .upsertedCount(0)
                        .skippedCount(0)
                        .deletedCount(0)
                        .parentChunkCount(0)
                        .warnings(prepared.warnings)
                        .trace(IngestionTrace.builder()
                                .loadDurationMs(ms(prepared.t1 - prepared.t0))
                                .chunkDurationMs(ms(prepared.t2 - prepared.t1))
                                .embedDurationMs(0L)
                                .upsertDurationMs(0L)
                                .totalDurationMs(ms(tEnd - prepared.t0))
                                .chunkCount(0)
                                .parentChunkCount(0)
                                .mediaAssetCount(prepared.mediaAssetCount)
                                .visionDurationMs(prepared.visionDurationMs)
                                .warnings(prepared.warnings)
                                .build())
                        .build();
            }

            List<RagChunk> parentChunks = new ArrayList<RagChunk>();
            List<RagChunk> searchableChunks = new ArrayList<RagChunk>();
            for (RagChunk chunk : chunks) {
                if (chunk.getChunkRole() == ChunkRole.PARENT) {
                    parentChunks.add(chunk);
                } else {
                    searchableChunks.add(chunk);
                }
            }

            boolean replaceExisting = Boolean.TRUE.equals(request.getReplaceExisting());
            List<RagChunk> ingestableChunks = new ArrayList<RagChunk>(searchableChunks.size());
            int skippedCount = 0;
            for (RagChunk chunk : searchableChunks) {
                if (!replaceExisting && shouldSkipExistingContentHash(request, chunk.getMetadata())) {
                    skippedCount++;
                    continue;
                }
                ingestableChunks.add(chunk);
            }

            emitProgress(listener, IngestionProgressEvent.Stage.EMBEDDING, currentDocId,
                    0, ingestableChunks.size(), "Embedding " + ingestableChunks.size() + " chunks");
            List<VectorRecord> records = buildRecords(embeddingModel, request, ingestableChunks, currentDocId, listener);
            long t3 = System.nanoTime();

            emitProgress(listener, IngestionProgressEvent.Stage.INDEXING, currentDocId,
                    0, 1, "Indexing chunks into configured stores");
            int deletedCount = 0;
            int upsertedCount = 0;
            if (!Boolean.FALSE.equals(request.getUpsert())) {
                if (replaceExisting) {
                    deletedCount = deleteExistingForReplace(request.getDataset(), currentDocId);
                }
                if (!records.isEmpty()) {
                    upsertedCount = vectorStore.upsert(VectorUpsertRequest.builder()
                            .dataset(request.getDataset())
                            .records(records)
                            .build());
                }
                persistSecondaryStoresWithRollback(
                        request.getDataset(),
                        records,
                        ingestableChunks,
                        parentChunks
                );
            }
            emitProgress(listener, IngestionProgressEvent.Stage.INDEXING, currentDocId,
                    1, 1, "Indexed " + upsertedCount + " vector records");
            long t4 = System.nanoTime();

            emitProgress(listener, IngestionProgressEvent.Stage.COMPLETED, currentDocId,
                    1, 1, "Ingestion completed");

            return IngestionResult.builder()
                    .dataset(request.getDataset())
                    .embeddingModel(embeddingModel)
                    .source(request.getSource())
                    .document(document)
                    .chunks(chunks)
                    .records(records)
                    .upsertedCount(upsertedCount)
                    .skippedCount(skippedCount)
                    .deletedCount(deletedCount)
                    .parentChunkCount(parentChunks.size())
                    .warnings(prepared.warnings)
                    .trace(IngestionTrace.builder()
                            .loadDurationMs(ms(prepared.t1 - prepared.t0))
                            .chunkDurationMs(ms(prepared.t2 - prepared.t1))
                            .embedDurationMs(ms(t3 - prepared.t2))
                            .upsertDurationMs(ms(t4 - t3))
                            .totalDurationMs(ms(t4 - prepared.t0))
                            .chunkCount(chunks.size())
                            .parentChunkCount(parentChunks.size())
                            .mediaAssetCount(prepared.mediaAssetCount)
                            .visionDurationMs(prepared.visionDurationMs)
                            .warnings(prepared.warnings)
                            .build())
                    .build();
        } catch (Exception failure) {
            emitProgress(listener, IngestionProgressEvent.Stage.FAILED, currentDocId,
                    0, 1, failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage());
            throw failure;
        }
    }

    private PreparedIngestion prepareIngestion(IngestionRequest request,
                                               boolean persistMedia,
                                               IngestionProgressListener listener) throws Exception {
        long t0 = System.nanoTime();
        String initialDocId = request.getDocument() == null ? null : request.getDocument().getDocumentId();
        emitProgress(listener, IngestionProgressEvent.Stage.LOADING, initialDocId, 0, 1, "Loading source document");

        LoadedDocument loadedDocument = load(request.getSource());
        RagDocument preliminaryDoc = resolveDocument(request.getDocument(), request.getSource(), loadedDocument);
        String resolvedDocId = preliminaryDoc.getDocumentId();
        loadedDocument = attachDocumentIdHint(loadedDocument, resolvedDocId);

        if (loadedDocument != null && loadedDocument.getAssets() != null && !loadedDocument.getAssets().isEmpty()) {
            int assetTotal = loadedDocument.getAssets().size();
            emitProgress(listener, IngestionProgressEvent.Stage.EXTRACTING_MEDIA, resolvedDocId,
                    assetTotal, assetTotal, "Extracted " + assetTotal + " media assets");
        }

        loadedDocument = processLoadedDocument(
                request.getSource(),
                loadedDocument,
                mergeDocumentProcessors(request.getDocumentProcessors()),
                resolvedDocId,
                listener
        );
        if (loadedDocument == null || isBlank(loadedDocument.getContent())) {
            throw new IllegalStateException("Loaded document content is empty");
        }

        List<String> warnings = extractWarnings(loadedDocument.getMetadata());
        long visionDurationMs = extractLong(loadedDocument.getMetadata(), VisionDescriptionDocumentProcessor.VISION_DURATION_MS_KEY);

        MediaResolution mediaResolution = resolveDocumentMedia(loadedDocument, resolvedDocId, persistMedia);
        LoadedDocument cleanedLoaded = stripTransientMetadata(loadedDocument);
        RagDocument document = resolveDocument(request.getDocument(), request.getSource(), cleanedLoaded);
        long t1 = System.nanoTime();

        emitProgress(listener, IngestionProgressEvent.Stage.CHUNKING, document.getDocumentId(),
                0, 1, "Chunking document content");
        Chunker effectiveChunker = request.getChunker() == null ? defaultChunker : request.getChunker();
        List<RagChunk> chunks = normalizeChunks(
                document,
                effectiveChunker.chunk(document, cleanedLoaded.getContent()),
                cleanedLoaded.getContent()
        );
        attachLayoutAnchors(chunks, cleanedLoaded, mediaResolution);

        List<MetadataEnricher> enrichers = mergeEnrichers(request.getMetadataEnrichers());
        for (RagChunk chunk : chunks) {
            Map<String, Object> metadata = buildChunkMetadata(document, chunk, enrichers);
            metadata.put(RagMetadataKeys.CONTENT_HASH, sha256Hex(chunk.getContent()));
            chunk.setMetadata(metadata);
        }
        emitProgress(listener, IngestionProgressEvent.Stage.CHUNKING, document.getDocumentId(),
                chunks.size(), Math.max(1, chunks.size()), "Produced " + chunks.size() + " chunks");
        long t2 = System.nanoTime();

        return new PreparedIngestion(
                document,
                chunks,
                warnings,
                mediaResolution.totalMediaCount,
                visionDurationMs,
                t0,
                t1,
                t2
        );
    }

    private int deleteExistingForReplace(String dataset, String documentId) throws Exception {
        int knownCount = 0;
        if (documentChunkStore != null) {
            try {
                List<RagChunk> existing = documentChunkStore.listByDocument(dataset, documentId);
                if (existing != null) {
                    knownCount = existing.size();
                }
            } catch (Exception ignored) {
                // Best-effort count before deletion.
            }
        }
        boolean vectorDeleted = vectorStore.delete(VectorDeleteRequest.builder()
                .dataset(dataset)
                .filter(Collections.<String, Object>singletonMap(RagMetadataKeys.DOCUMENT_ID, documentId))
                .build());
        boolean lexicalDeleted = lexicalIndexStore != null && lexicalIndexStore.deleteByDocument(dataset, documentId);
        boolean chunkStoreDeleted = documentChunkStore != null && documentChunkStore.deleteByDocument(dataset, documentId);
        if (knownCount > 0) {
            return knownCount;
        }
        return (vectorDeleted || lexicalDeleted || chunkStoreDeleted) ? 1 : 0;
    }

    private void persistSecondaryStoresWithRollback(String dataset,
                                                    List<VectorRecord> writtenRecords,
                                                    List<RagChunk> searchableChunks,
                                                    List<RagChunk> parentChunks) throws Exception {
        boolean lexicalWritten = false;
        try {
            if (lexicalIndexStore != null && !searchableChunks.isEmpty()) {
                lexicalIndexStore.upsert(dataset, searchableChunks);
                lexicalWritten = true;
            }
            if (documentChunkStore != null) {
                List<RagChunk> toSave = new ArrayList<RagChunk>(parentChunks.size() + searchableChunks.size());
                toSave.addAll(parentChunks);
                toSave.addAll(searchableChunks);
                if (!toSave.isEmpty()) {
                    documentChunkStore.save(dataset, toSave);
                }
            }
        } catch (Exception writeFailure) {
            List<String> writtenIds = extractRecordIds(writtenRecords);
            if (!writtenIds.isEmpty()) {
                try {
                    vectorStore.delete(VectorDeleteRequest.builder()
                            .dataset(dataset)
                            .ids(writtenIds)
                            .build());
                } catch (Exception ignored) {
                    // Preserve original writeFailure as the surfaced exception.
                }
                if (lexicalWritten && lexicalIndexStore != null) {
                    try {
                        lexicalIndexStore.deleteByIds(dataset, writtenIds);
                    } catch (Exception ignored) {
                        // Preserve original writeFailure as the surfaced exception.
                    }
                }
            }
            throw writeFailure;
        }
    }

    private static List<String> extractRecordIds(List<VectorRecord> records) {
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> ids = new ArrayList<String>(records.size());
        for (VectorRecord record : records) {
            if (record != null && !isBlank(record.getId())) {
                ids.add(record.getId());
            }
        }
        return ids;
    }

    private MediaResolution resolveDocumentMedia(LoadedDocument loadedDocument,
                                                 String documentId,
                                                 boolean persistMedia) throws Exception {
        List<RagMediaRef> refs = new ArrayList<RagMediaRef>();
        Set<String> seenAssetIds = new LinkedHashSet<String>();
        Map<String, RagMediaRef> byOriginalRef = new LinkedHashMap<String, RagMediaRef>();

        if (loadedDocument.getMetadata() != null) {
            Object existing = loadedDocument.getMetadata().get(RagMetadataKeys.MEDIA_REFS);
            if (existing instanceof Collection) {
                for (Object item : (Collection<?>) existing) {
                    if (item instanceof RagMediaRef) {
                        RagMediaRef ref = (RagMediaRef) item;
                        refs.add(ref);
                        if (!isBlank(ref.getAssetId())) {
                            seenAssetIds.add(ref.getAssetId().trim());
                        }
                    }
                }
            }
        }

        List<MediaAsset> assets = loadedDocument.getAssets();
        if (assets != null && !assets.isEmpty()) {
            // Link already-persisted RagMediaRefs to their asset's originalRef
            Map<String, RagMediaRef> refById = new LinkedHashMap<String, RagMediaRef>();
            for (RagMediaRef ref : refs) {
                if (ref != null && !isBlank(ref.getAssetId())) {
                    refById.put(ref.getAssetId().trim(), ref);
                }
            }
            for (MediaAsset asset : assets) {
                if (asset == null) {
                    continue;
                }
                String assetId = isBlank(asset.getAssetId()) ? null : asset.getAssetId().trim();
                RagMediaRef existingRef = assetId == null ? null : refById.get(assetId);
                if (existingRef != null && (!persistMedia || mediaAssetStore == null || mediaAssetStore.load(assetId) != null)) {
                    indexOriginalRef(byOriginalRef, asset.getOriginalRef(), existingRef);
                    continue;
                }
                String resolvedAssetId = assetId == null ? UUID.randomUUID().toString() : assetId;
                MediaAsset preparedAsset = asset.toBuilder()
                        .assetId(resolvedAssetId)
                        .documentId(isBlank(asset.getDocumentId()) ? documentId : asset.getDocumentId())
                        .kind(isBlank(asset.getKind()) ? "image" : asset.getKind())
                        .visualDescription(firstNonBlank(asset.getVisualDescription(),
                                existingRef == null ? null : existingRef.getVisualDescription()))
                        .build();
                RagMediaRef ref;
                if (persistMedia && mediaAssetStore != null) {
                    ref = mediaAssetStore.save(preparedAsset);
                } else {
                    String previewUrl = mediaAssetStore != null
                            ? mediaAssetStore.resolveUrl(resolvedAssetId)
                            : preparedAsset.getOriginalRef();
                    ref = RagMediaRef.builder()
                            .assetId(resolvedAssetId)
                            .kind(preparedAsset.getKind())
                            .url(previewUrl)
                            .mimeType(preparedAsset.getMimeType())
                            .caption(preparedAsset.getCaption())
                            .visualDescription(preparedAsset.getVisualDescription())
                            .pageNumber(preparedAsset.getPageNumber())
                            .bbox(preparedAsset.getBbox())
                            .build();
                }
                if (existingRef != null) {
                    int idx = refs.indexOf(existingRef);
                    if (idx >= 0) {
                        refs.set(idx, ref);
                    }
                } else if (seenAssetIds.add(ref.getAssetId())) {
                    refs.add(ref);
                }
                indexOriginalRef(byOriginalRef, preparedAsset.getOriginalRef(), ref);
            }
        }
        int totalCount = Math.max(assets == null ? 0 : assets.size(), refs.size());
        return new MediaResolution(refs, byOriginalRef, totalCount);
    }

    private static void indexOriginalRef(Map<String, RagMediaRef> map, String originalRef, RagMediaRef ref) {
        if (isBlank(originalRef) || ref == null) {
            return;
        }
        String trimmed = originalRef.trim();
        map.put(trimmed, ref);
        String normalized = normalizeRefPath(trimmed);
        map.put(normalized, ref);
        int slash = normalized.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < normalized.length()) {
            String baseName = normalized.substring(slash + 1);
            if (!map.containsKey(baseName)) {
                map.put(baseName, ref);
            }
        }
    }

    private static void attachLayoutAnchors(List<RagChunk> chunks,
                                            LoadedDocument loadedDocument,
                                            MediaResolution mediaResolution) {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        List<LoadedLayoutBlock> blocks = loadedDocument == null || loadedDocument.getLayoutBlocks() == null
                ? Collections.<LoadedLayoutBlock>emptyList()
                : loadedDocument.getLayoutBlocks();
        boolean hasBlocks = !blocks.isEmpty();
        boolean hasMedia = mediaResolution != null && !mediaResolution.refs.isEmpty();
        if (!hasBlocks && !hasMedia) {
            return;
        }

        Map<String, RagChunk> parentById = new LinkedHashMap<String, RagChunk>();
        for (RagChunk chunk : chunks) {
            if (chunk != null && chunk.getChunkRole() == ChunkRole.PARENT && !isBlank(chunk.getChunkId())) {
                parentById.put(chunk.getChunkId(), chunk);
            }
        }

        for (RagChunk chunk : chunks) {
            if (chunk == null) {
                continue;
            }
            String matchText = firstNonBlank(chunk.getDisplayContent(), chunk.getContent());
            Integer minPage = chunk.getPageNumber();
            Integer maxPage = chunk.getPageEnd() != null ? chunk.getPageEnd() : chunk.getPageNumber();

            List<RagBoundingBox> bboxes = chunk.getBboxes() == null
                    ? new ArrayList<RagBoundingBox>()
                    : new ArrayList<RagBoundingBox>(chunk.getBboxes());
            List<RagMediaRef> chunkMedia = chunk.getMediaRefs() == null
                    ? new ArrayList<RagMediaRef>()
                    : new ArrayList<RagMediaRef>(chunk.getMediaRefs());
            Set<String> seenMediaIds = new LinkedHashSet<String>();
            for (RagMediaRef existing : chunkMedia) {
                if (existing != null && !isBlank(existing.getAssetId())) {
                    seenMediaIds.add(existing.getAssetId().trim());
                }
            }

            if (hasBlocks) {
                for (LoadedLayoutBlock block : blocks) {
                    if (!blockOverlapsChunk(block, chunk, matchText)) {
                        continue;
                    }
                    if (block.getPageNumber() != null) {
                        int p = block.getPageNumber().intValue();
                        minPage = minPage == null ? Integer.valueOf(p) : Integer.valueOf(Math.min(minPage.intValue(), p));
                        maxPage = maxPage == null ? Integer.valueOf(p) : Integer.valueOf(Math.max(maxPage.intValue(), p));
                    }
                    if (block.getBbox() != null && !bboxes.contains(block.getBbox())) {
                        bboxes.add(block.getBbox());
                    }
                    if (hasMedia && !isBlank(block.getImageRef())) {
                        RagMediaRef matchedRef = findMediaRefByImageRef(mediaResolution.byOriginalRef, block.getImageRef());
                        if (matchedRef != null && seenMediaIds.add(matchedRef.getAssetId())) {
                            chunkMedia.add(matchedRef);
                        }
                    }
                }
            }

            if (hasMedia && !isBlank(chunk.getContent())) {
                String fullChunkText = chunk.getContent();
                for (Map.Entry<String, RagMediaRef> entry : mediaResolution.byOriginalRef.entrySet()) {
                    String refKey = entry.getKey();
                    RagMediaRef ref = entry.getValue();
                    if (ref == null || isBlank(ref.getAssetId())) {
                        continue;
                    }
                    if (fullChunkText.contains(refKey) || fullChunkText.contains(ref.getAssetId())
                            || (!isBlank(ref.getUrl()) && fullChunkText.contains(ref.getUrl()))) {
                        if (seenMediaIds.add(ref.getAssetId())) {
                            chunkMedia.add(ref);
                        }
                    }
                }
                for (RagMediaRef ref : mediaResolution.refs) {
                    if (ref != null && !isBlank(ref.getAssetId()) && !seenMediaIds.contains(ref.getAssetId())) {
                        if (fullChunkText.contains(ref.getAssetId())
                                || (!isBlank(ref.getUrl()) && fullChunkText.contains(ref.getUrl()))) {
                            seenMediaIds.add(ref.getAssetId());
                            chunkMedia.add(ref);
                        }
                    }
                }
            }

            if (minPage != null) {
                chunk.setPageNumber(minPage);
            }
            if (maxPage != null && minPage != null && maxPage.intValue() > minPage.intValue()) {
                chunk.setPageEnd(maxPage);
            }
            if (!bboxes.isEmpty()) {
                chunk.setBboxes(bboxes);
            }
            if (!chunkMedia.isEmpty()) {
                chunk.setMediaRefs(chunkMedia);
            }
        }

        // Child fallback: inherit pageNumber from parent when child didn't match a layout block directly
        for (RagChunk chunk : chunks) {
            if (chunk != null && chunk.getChunkRole() == ChunkRole.CHILD
                    && chunk.getPageNumber() == null && !isBlank(chunk.getParentChunkId())) {
                RagChunk parent = parentById.get(chunk.getParentChunkId());
                if (parent != null) {
                    chunk.setPageNumber(parent.getPageNumber());
                    if (chunk.getPageEnd() == null) {
                        chunk.setPageEnd(parent.getPageEnd());
                    }
                }
            }
        }
    }

    private static boolean blockOverlapsChunk(LoadedLayoutBlock block, RagChunk chunk, String matchText) {
        if (block == null) {
            return false;
        }
        if (chunk.getCharStart() != null && chunk.getCharEnd() != null
                && block.getCharStart() != null && block.getCharEnd() != null) {
            int cStart = chunk.getCharStart().intValue();
            int cEnd = chunk.getCharEnd().intValue();
            int bStart = block.getCharStart().intValue();
            int bEnd = block.getCharEnd().intValue();
            if (cStart < bEnd && bStart < cEnd) {
                return true;
            }
        }
        if (!isBlank(block.getImageRef()) && !isBlank(chunk.getContent())
                && chunk.getContent().contains(block.getImageRef().trim())) {
            return true;
        }
        if (!isBlank(block.getText()) && !isBlank(matchText)) {
            String blockText = block.getText().trim();
            if (blockText.length() >= 8) {
                String probe = blockText.length() > 60 ? blockText.substring(0, 60) : blockText;
                if (matchText.contains(probe)) {
                    return true;
                }
            }
            String chunkTrim = matchText.trim();
            if (chunkTrim.length() >= 8 && blockText.contains(chunkTrim)) {
                return true;
            }
        }
        return false;
    }

    private static RagMediaRef findMediaRefByImageRef(Map<String, RagMediaRef> map, String imageRef) {
        if (map == null || isBlank(imageRef)) {
            return null;
        }
        String trimmed = imageRef.trim();
        RagMediaRef direct = map.get(trimmed);
        if (direct != null) {
            return direct;
        }
        String normalized = normalizeRefPath(trimmed);
        RagMediaRef normMatch = map.get(normalized);
        if (normMatch != null) {
            return normMatch;
        }
        int slash = normalized.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < normalized.length()) {
            return map.get(normalized.substring(slash + 1));
        }
        return null;
    }

    private static String normalizeRefPath(String path) {
        String normalized = path.replace('\\', '/').trim();
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }

    private static long ms(long nanos) {
        return Math.max(0L, nanos / 1_000_000L);
    }

    private LoadedDocument load(IngestionSource source) throws Exception {
        if (source == null) {
            throw new IllegalArgumentException("source is required");
        }
        for (DocumentLoader loader : documentLoaders) {
            if (loader != null && loader.supports(source)) {
                return loader.load(source);
            }
        }
        throw new IllegalArgumentException("No DocumentLoader can handle the provided source");
    }

    private LoadedDocument attachDocumentIdHint(LoadedDocument loadedDocument, String documentId) {
        if (loadedDocument == null || isBlank(documentId)) {
            return loadedDocument;
        }
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (loadedDocument.getMetadata() != null) {
            metadata.putAll(loadedDocument.getMetadata());
        }
        if (!metadata.containsKey(RagMetadataKeys.DOCUMENT_ID)) {
            metadata.put(RagMetadataKeys.DOCUMENT_ID, documentId);
            return loadedDocument.toBuilder().metadata(metadata).build();
        }
        return loadedDocument;
    }

    private LoadedDocument stripTransientMetadata(LoadedDocument loadedDocument) {
        if (loadedDocument == null || loadedDocument.getMetadata() == null || loadedDocument.getMetadata().isEmpty()) {
            return loadedDocument;
        }
        Map<String, Object> metadata = new LinkedHashMap<String, Object>(loadedDocument.getMetadata());
        metadata.remove(VisionDescriptionDocumentProcessor.WARNINGS_METADATA_KEY);
        metadata.remove(VisionDescriptionDocumentProcessor.VISION_DURATION_MS_KEY);
        metadata.remove(RagMetadataKeys.MEDIA_REFS);
        return loadedDocument.toBuilder().metadata(metadata).build();
    }

    private RagDocument resolveDocument(RagDocument requestedDocument, IngestionSource source, LoadedDocument loadedDocument) {
        RagDocument base = requestedDocument == null ? new RagDocument() : requestedDocument;
        Map<String, Object> mergedMetadata = new LinkedHashMap<String, Object>();
        if (loadedDocument != null && loadedDocument.getMetadata() != null) {
            mergedMetadata.putAll(loadedDocument.getMetadata());
        }
        if (loadedDocument != null && !isBlank(loadedDocument.getMimeType()) && !mergedMetadata.containsKey("mimeType")) {
            mergedMetadata.put("mimeType", loadedDocument.getMimeType());
        }
        if (source != null && source.getMetadata() != null) {
            mergedMetadata.putAll(source.getMetadata());
        }
        if (base.getMetadata() != null) {
            mergedMetadata.putAll(base.getMetadata());
        }

        String sourceName = firstNonBlank(
                base.getSourceName(),
                loadedDocument == null ? null : loadedDocument.getSourceName(),
                source == null ? null : source.getName(),
                source != null && source.getFile() != null ? source.getFile().getName() : null
        );
        String sourcePath = firstNonBlank(
                base.getSourcePath(),
                loadedDocument == null ? null : loadedDocument.getSourcePath(),
                source == null ? null : source.getPath(),
                source != null && source.getFile() != null ? source.getFile().getAbsolutePath() : null
        );
        String sourceUri = firstNonBlank(
                base.getSourceUri(),
                loadedDocument == null ? null : loadedDocument.getSourceUri(),
                source == null ? null : source.getUri(),
                source != null && source.getFile() != null ? source.getFile().toURI().toString() : null
        );

        String documentId = firstNonBlank(
                base.getDocumentId(),
                stringValue(mergedMetadata.get(RagMetadataKeys.DOCUMENT_ID))
        );
        if (isBlank(documentId)) {
            String seed = firstNonBlank(sourceUri, sourcePath, sourceName);
            documentId = isBlank(seed)
                    ? UUID.randomUUID().toString()
                    : UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
        }

        return RagDocument.builder()
                .documentId(documentId)
                .sourceName(sourceName)
                .sourcePath(sourcePath)
                .sourceUri(sourceUri)
                .title(firstNonBlank(base.getTitle(), sourceName))
                .tenant(firstNonBlank(base.getTenant(), stringValue(mergedMetadata.get(RagMetadataKeys.TENANT))))
                .biz(firstNonBlank(base.getBiz(), stringValue(mergedMetadata.get(RagMetadataKeys.BIZ))))
                .version(firstNonBlank(base.getVersion(), stringValue(mergedMetadata.get(RagMetadataKeys.VERSION))))
                .entityKeys(base.getEntityKeys() == null ? null : new ArrayList<String>(base.getEntityKeys()))
                .entityLabel(firstNonBlank(base.getEntityLabel(), stringValue(mergedMetadata.get(RagMetadataKeys.ENTITY_LABEL))))
                .allowedRoles(base.getAllowedRoles() == null ? null : new ArrayList<String>(base.getAllowedRoles()))
                .effectiveFrom(base.getEffectiveFrom())
                .expiresAt(base.getExpiresAt())
                .status(firstNonBlank(base.getStatus(), stringValue(mergedMetadata.get(RagMetadataKeys.DOC_STATUS))))
                .knowledgeLayer(firstNonBlank(base.getKnowledgeLayer(), stringValue(mergedMetadata.get(RagMetadataKeys.KNOWLEDGE_LAYER))))
                .metadata(mergedMetadata)
                .build();
    }

    private List<RagChunk> normalizeChunks(RagDocument document, List<RagChunk> chunks, String fullContent) {
        if (chunks == null || chunks.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagChunk> normalized = new ArrayList<RagChunk>(chunks.size());
        Set<String> seenIds = new LinkedHashSet<String>();
        int ordinal = 0;
        int searchCursor = 0;
        for (RagChunk chunk : chunks) {
            if (chunk == null || isBlank(chunk.getContent())) {
                continue;
            }
            Integer chunkIndex = chunk.getChunkIndex() == null ? Integer.valueOf(ordinal) : chunk.getChunkIndex();
            String defaultId = chunk.getChunkRole() == ChunkRole.PARENT
                    ? document.getDocumentId() + "#parent-" + chunkIndex
                    : buildChunkId(document.getDocumentId(), chunkIndex);
            String chunkId = ensureUniqueChunkId(firstNonBlank(chunk.getChunkId(), defaultId), seenIds);

            String trimmedContent = chunk.getContent().trim();
            String displayContent = isBlank(chunk.getDisplayContent()) ? null : chunk.getDisplayContent().trim();

            Integer charStart = chunk.getCharStart();
            Integer charEnd = chunk.getCharEnd();
            if ((charStart == null || charEnd == null) && !isBlank(fullContent)) {
                String probe = displayContent != null ? displayContent : trimmedContent;
                int found = fullContent.indexOf(probe, searchCursor);
                if (found < 0) {
                    found = fullContent.indexOf(probe);
                }
                if (found >= 0) {
                    charStart = Integer.valueOf(found);
                    charEnd = Integer.valueOf(found + probe.length());
                    searchCursor = found + 1;
                }
            }

            normalized.add(RagChunk.builder()
                    .chunkId(chunkId)
                    .documentId(firstNonBlank(chunk.getDocumentId(), document.getDocumentId()))
                    .parentChunkId(chunk.getParentChunkId())
                    .chunkRole(chunk.getChunkRole())
                    .chunkStrategy(chunk.getChunkStrategy())
                    .content(trimmedContent)
                    .displayContent(displayContent)
                    .chunkIndex(chunkIndex)
                    .pageNumber(chunk.getPageNumber())
                    .pageEnd(chunk.getPageEnd())
                    .sectionTitle(chunk.getSectionTitle())
                    .sectionPath(chunk.getSectionPath() == null ? null : new ArrayList<String>(chunk.getSectionPath()))
                    .charStart(charStart)
                    .charEnd(charEnd)
                    .bboxes(chunk.getBboxes() == null ? null : new ArrayList<RagBoundingBox>(chunk.getBboxes()))
                    .mediaRefs(chunk.getMediaRefs() == null ? null : new ArrayList<RagMediaRef>(chunk.getMediaRefs()))
                    .entityKeys(chunk.getEntityKeys() == null ? null : new ArrayList<String>(chunk.getEntityKeys()))
                    .metadata(copyMetadata(chunk.getMetadata()))
                    .build());
            ordinal++;
        }
        return normalized;
    }

    private static String ensureUniqueChunkId(String candidate, Set<String> seenIds) {
        if (seenIds.add(candidate)) {
            return candidate;
        }
        int suffix = 1;
        String unique = candidate + "-" + suffix;
        while (!seenIds.add(unique)) {
            suffix++;
            unique = candidate + "-" + suffix;
        }
        return unique;
    }

    private List<VectorRecord> buildRecords(String embeddingModel,
                                            IngestionRequest request,
                                            List<RagChunk> chunks,
                                            String documentId,
                                            IngestionProgressListener listener) throws Exception {
        if (chunks == null || chunks.isEmpty()) {
            return Collections.emptyList();
        }
        List<List<Float>> vectors = embedChunks(chunks, embeddingModel, request, documentId, listener);
        if (vectors.size() != chunks.size()) {
            throw new IllegalStateException("Embedding vector count does not match chunk count");
        }
        List<VectorRecord> records = new ArrayList<VectorRecord>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            RagChunk chunk = chunks.get(i);
            records.add(VectorRecord.builder()
                    .id(chunk.getChunkId())
                    .vector(vectors.get(i))
                    .content(chunk.getContent())
                    .metadata(chunk.getMetadata())
                    .build());
        }
        return records;
    }

    private List<List<Float>> embedChunks(List<RagChunk> chunks,
                                          String model,
                                          IngestionRequest request,
                                          String documentId,
                                          IngestionProgressListener listener) throws Exception {
        if (chunks == null || chunks.isEmpty()) {
            return Collections.emptyList();
        }
        Integer batchSize = request.getBatchSize();
        int effectiveBatchSize = batchSize == null || batchSize.intValue() <= 0 ? DEFAULT_BATCH_SIZE : batchSize.intValue();
        int maxAttempts = request.getMaxRetryAttempts() == null || request.getMaxRetryAttempts().intValue() <= 0
                ? DEFAULT_MAX_RETRY_ATTEMPTS
                : request.getMaxRetryAttempts().intValue();
        long backoffMs = request.getRetryBackoffMs() == null || request.getRetryBackoffMs().longValue() < 0L
                ? DEFAULT_RETRY_BACKOFF_MS
                : request.getRetryBackoffMs().longValue();

        List<List<Float>> vectors = new ArrayList<List<Float>>(chunks.size());
        for (int start = 0; start < chunks.size(); start += effectiveBatchSize) {
            int end = Math.min(start + effectiveBatchSize, chunks.size());
            List<RagChunk> batch = chunks.subList(start, end);
            List<RagChunk> redactedBatch = redactForEmbedding(batch);
            Embedding embeddingRequest = embeddingInputAdapter.buildChunkBatchRequest(model, redactedBatch);
            EmbeddingResponse response = executeEmbeddingWithRetry(embeddingRequest, maxAttempts, backoffMs);
            vectors.addAll(extractEmbeddings(response, batch.size()));
            emitProgress(listener, IngestionProgressEvent.Stage.EMBEDDING, documentId,
                    end, chunks.size(), "Embedded " + end + "/" + chunks.size() + " chunks");
        }
        return vectors;
    }

    private List<RagChunk> redactForEmbedding(List<RagChunk> batch) {
        List<RagChunk> redacted = new ArrayList<RagChunk>(batch.size());
        for (RagChunk chunk : batch) {
            if (chunk == null) {
                redacted.add(null);
                continue;
            }
            String original = chunk.getContent();
            String safeText = textRedactor.redact(original);
            if (safeText == null ? original == null : safeText.equals(original)) {
                redacted.add(chunk);
            } else {
                redacted.add(chunk.toBuilder().content(safeText).build());
            }
        }
        return redacted;
    }

    private EmbeddingResponse executeEmbeddingWithRetry(Embedding request,
                                                        int maxAttempts,
                                                        long backoffMs) throws Exception {
        Exception lastFailure = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return embeddingService.embedding(request);
            } catch (Exception e) {
                lastFailure = e;
                if (isNonRetryable(e) || attempt >= maxAttempts) {
                    throw e;
                }
                if (backoffMs > 0L) {
                    long shift = Math.min(attempt - 1, 6);
                    long delay = backoffMs * (1L << shift);
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw ie;
                    }
                }
            }
        }
        throw lastFailure == null ? new IllegalStateException("Embedding failed") : lastFailure;
    }

    private static boolean isNonRetryable(Exception e) {
        return e instanceof IllegalArgumentException
                || e instanceof AiAuthException
                || e instanceof AiClientException;
    }

    private Map<String, Object> buildChunkMetadata(RagDocument document,
                                                   RagChunk chunk,
                                                   List<MetadataEnricher> enrichers) throws Exception {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (document != null && document.getMetadata() != null) {
            metadata.putAll(document.getMetadata());
        }
        if (chunk != null && chunk.getMetadata() != null) {
            metadata.putAll(chunk.getMetadata());
        }
        for (MetadataEnricher enricher : enrichers) {
            if (enricher != null) {
                enricher.enrich(document, chunk, metadata);
            }
        }
        return metadata;
    }

    private List<MetadataEnricher> mergeEnrichers(List<MetadataEnricher> enrichers) {
        List<MetadataEnricher> merged = new ArrayList<MetadataEnricher>(defaultMetadataEnrichers);
        if (enrichers != null && !enrichers.isEmpty()) {
            merged.addAll(enrichers);
        }
        return merged;
    }

    private List<LoadedDocumentProcessor> mergeDocumentProcessors(List<LoadedDocumentProcessor> processors) {
        List<LoadedDocumentProcessor> merged = new ArrayList<LoadedDocumentProcessor>(defaultDocumentProcessors);
        if (processors != null && !processors.isEmpty()) {
            merged.addAll(processors);
        }
        return merged;
    }

    private LoadedDocument processLoadedDocument(IngestionSource source,
                                                 LoadedDocument loadedDocument,
                                                 List<LoadedDocumentProcessor> processors,
                                                 String documentId,
                                                 IngestionProgressListener listener) throws Exception {
        LoadedDocument current = loadedDocument;
        if (processors == null || processors.isEmpty()) {
            return current;
        }
        for (LoadedDocumentProcessor processor : processors) {
            if (processor == null || current == null) {
                continue;
            }
            boolean isVision = processor instanceof VisionDescriptionDocumentProcessor
                    && current.getAssets() != null && !current.getAssets().isEmpty();
            int assetCount = isVision ? current.getAssets().size() : 0;
            if (isVision) {
                emitProgress(listener, IngestionProgressEvent.Stage.DESCRIBING_IMAGES, documentId,
                        0, assetCount, "Describing " + assetCount + " images with vision model");
            }
            LoadedDocument processed = processor.process(source, current);
            if (processed != null) {
                current = processed;
            }
            if (isVision) {
                emitProgress(listener, IngestionProgressEvent.Stage.DESCRIBING_IMAGES, documentId,
                        assetCount, assetCount, "Completed vision description for " + assetCount + " images");
            }
        }
        return current;
    }

    private List<List<Float>> extractEmbeddings(EmbeddingResponse response, int expectedSize) {
        List<EmbeddingObject> data = response == null ? null : response.getData();
        if (data == null || data.isEmpty()) {
            throw new IllegalStateException("Failed to generate embeddings for ingestion pipeline");
        }
        Map<Integer, List<Float>> indexed = new LinkedHashMap<Integer, List<Float>>();
        int fallbackIndex = 0;
        for (EmbeddingObject object : data) {
            if (object == null || object.getEmbedding() == null) {
                continue;
            }
            Integer index = object.getIndex();
            indexed.put(index == null ? Integer.valueOf(fallbackIndex) : index, object.getEmbedding());
            fallbackIndex++;
        }
        if (indexed.size() < expectedSize) {
            throw new IllegalStateException("Embedding response size is smaller than the requested batch size");
        }
        List<List<Float>> vectors = new ArrayList<List<Float>>(expectedSize);
        for (int i = 0; i < expectedSize; i++) {
            List<Float> vector = indexed.get(Integer.valueOf(i));
            if (vector == null) {
                throw new IllegalStateException("Missing embedding vector at index " + i);
            }
            vectors.add(new ArrayList<Float>(vector));
        }
        return vectors;
    }

    private static void emitProgress(IngestionProgressListener listener,
                                     IngestionProgressEvent.Stage stage,
                                     String documentId,
                                     int current,
                                     int total,
                                     String message) {
        if (listener == null) {
            return;
        }
        listener.onProgress(IngestionProgressEvent.builder()
                .stage(stage)
                .documentId(documentId)
                .current(current)
                .total(total)
                .message(message)
                .build());
    }

    private static List<String> extractWarnings(Map<String, Object> metadata) {
        if (metadata == null) {
            return Collections.emptyList();
        }
        Object raw = metadata.get(VisionDescriptionDocumentProcessor.WARNINGS_METADATA_KEY);
        if (!(raw instanceof Collection)) {
            return Collections.emptyList();
        }
        List<String> warnings = new ArrayList<String>();
        for (Object item : (Collection<?>) raw) {
            if (item != null && !String.valueOf(item).trim().isEmpty()) {
                warnings.add(String.valueOf(item).trim());
            }
        }
        return warnings;
    }

    private static long extractLong(Map<String, Object> metadata, String key) {
        if (metadata == null || key == null) {
            return 0L;
        }
        Object raw = metadata.get(key);
        if (raw instanceof Number) {
            return ((Number) raw).longValue();
        }
        if (raw == null) {
            return 0L;
        }
        try {
            return Long.parseLong(String.valueOf(raw).trim());
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private String buildChunkId(String documentId, Integer chunkIndex) {
        return documentId + "#chunk-" + (chunkIndex == null ? 0 : chunkIndex.intValue());
    }

    private Map<String, Object> copyMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        return new LinkedHashMap<String, Object>(metadata);
    }

    private boolean shouldSkipExistingContentHash(IngestionRequest request, Map<String, Object> metadata) {
        if (!Boolean.TRUE.equals(request.getSkipExistingContentHash())
                || Boolean.FALSE.equals(request.getUpsert())
                || metadata == null
                || !supportsMetadataLookup()) {
            return false;
        }
        Object contentHash = metadata.get(RagMetadataKeys.CONTENT_HASH);
        if (contentHash == null || isBlank(String.valueOf(contentHash))) {
            return false;
        }
        try {
            return vectorStore.exists(VectorExistsRequest.builder()
                    .dataset(request.getDataset())
                    .filter(Collections.<String, Object>singletonMap(RagMetadataKeys.CONTENT_HASH, contentHash))
                    .build());
        } catch (Exception ignored) {
            // Fail open: ingestion should not stop because a backend cannot do metadata lookup.
            return false;
        }
    }

    private boolean supportsMetadataLookup() {
        try {
            VectorStoreCapabilities capabilities = vectorStore.capabilities();
            return capabilities != null && capabilities.isMetadataLookup();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private String sha256Hex(String value) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] bytes = digest.digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            String hex = Integer.toHexString(b & 0xff);
            if (hex.length() == 1) {
                builder.append('0');
            }
            builder.append(hex);
        }
        return builder.toString();
    }

    private static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class MediaResolution {
        final List<RagMediaRef> refs;
        final Map<String, RagMediaRef> byOriginalRef;
        final int totalMediaCount;

        MediaResolution(List<RagMediaRef> refs, Map<String, RagMediaRef> byOriginalRef, int totalMediaCount) {
            this.refs = refs;
            this.byOriginalRef = byOriginalRef;
            this.totalMediaCount = totalMediaCount;
        }
    }

    private static final class PreparedIngestion {
        final RagDocument document;
        final List<RagChunk> chunks;
        final List<String> warnings;
        final int mediaAssetCount;
        final long visionDurationMs;
        final long t0;
        final long t1;
        final long t2;

        PreparedIngestion(RagDocument document,
                          List<RagChunk> chunks,
                          List<String> warnings,
                          int mediaAssetCount,
                          long visionDurationMs,
                          long t0,
                          long t1,
                          long t2) {
            this.document = document;
            this.chunks = chunks;
            this.warnings = warnings;
            this.mediaAssetCount = mediaAssetCount;
            this.visionDurationMs = visionDurationMs;
            this.t0 = t0;
            this.t1 = t1;
            this.t2 = t2;
        }
    }

    /**
     * Fluent builder for configuring enterprise {@link IngestionPipeline} instances.
     */
    public static final class Builder {
        private IEmbeddingService embeddingService;
        private VectorStore vectorStore;
        private LexicalIndexStore lexicalIndexStore;
        private DocumentChunkStore documentChunkStore;
        private MediaAssetStore mediaAssetStore;
        private TextRedactor textRedactor;
        private EmbeddingInputAdapter embeddingInputAdapter;
        private String defaultEmbeddingModel;
        private List<DocumentLoader> documentLoaders;
        private Chunker defaultChunker;
        private List<LoadedDocumentProcessor> defaultDocumentProcessors;
        private List<MetadataEnricher> defaultMetadataEnrichers;

        public Builder embeddingService(IEmbeddingService embeddingService) {
            this.embeddingService = embeddingService;
            return this;
        }

        public Builder vectorStore(VectorStore vectorStore) {
            this.vectorStore = vectorStore;
            return this;
        }

        public Builder lexicalIndexStore(LexicalIndexStore lexicalIndexStore) {
            this.lexicalIndexStore = lexicalIndexStore;
            return this;
        }

        public Builder documentChunkStore(DocumentChunkStore documentChunkStore) {
            this.documentChunkStore = documentChunkStore;
            return this;
        }

        public Builder mediaAssetStore(MediaAssetStore mediaAssetStore) {
            this.mediaAssetStore = mediaAssetStore;
            return this;
        }

        public Builder textRedactor(TextRedactor textRedactor) {
            this.textRedactor = textRedactor;
            return this;
        }

        public Builder embeddingInputAdapter(EmbeddingInputAdapter embeddingInputAdapter) {
            this.embeddingInputAdapter = embeddingInputAdapter;
            return this;
        }

        public Builder defaultEmbeddingModel(String defaultEmbeddingModel) {
            this.defaultEmbeddingModel = defaultEmbeddingModel;
            return this;
        }

        public Builder documentLoaders(List<DocumentLoader> documentLoaders) {
            this.documentLoaders = documentLoaders == null
                    ? Collections.<DocumentLoader>emptyList()
                    : new ArrayList<DocumentLoader>(documentLoaders);
            return this;
        }

        public Builder addDocumentLoader(DocumentLoader loader) {
            if (loader != null) {
                if (this.documentLoaders == null) {
                    this.documentLoaders = new ArrayList<DocumentLoader>();
                }
                this.documentLoaders.add(loader);
            }
            return this;
        }

        public Builder defaultChunker(Chunker defaultChunker) {
            this.defaultChunker = defaultChunker;
            return this;
        }

        public Builder defaultDocumentProcessors(List<LoadedDocumentProcessor> defaultDocumentProcessors) {
            this.defaultDocumentProcessors = defaultDocumentProcessors == null
                    ? Collections.<LoadedDocumentProcessor>emptyList()
                    : new ArrayList<LoadedDocumentProcessor>(defaultDocumentProcessors);
            return this;
        }

        public Builder addDocumentProcessor(LoadedDocumentProcessor processor) {
            if (processor != null) {
                if (this.defaultDocumentProcessors == null) {
                    this.defaultDocumentProcessors = new ArrayList<LoadedDocumentProcessor>();
                }
                this.defaultDocumentProcessors.add(processor);
            }
            return this;
        }

        public Builder defaultMetadataEnrichers(List<MetadataEnricher> defaultMetadataEnrichers) {
            this.defaultMetadataEnrichers = defaultMetadataEnrichers == null
                    ? Collections.<MetadataEnricher>emptyList()
                    : new ArrayList<MetadataEnricher>(defaultMetadataEnrichers);
            return this;
        }

        public Builder addMetadataEnricher(MetadataEnricher enricher) {
            if (enricher != null) {
                if (this.defaultMetadataEnrichers == null) {
                    this.defaultMetadataEnrichers = new ArrayList<MetadataEnricher>();
                }
                this.defaultMetadataEnrichers.add(enricher);
            }
            return this;
        }

        public IngestionPipeline build() {
            return new IngestionPipeline(this);
        }
    }
}
