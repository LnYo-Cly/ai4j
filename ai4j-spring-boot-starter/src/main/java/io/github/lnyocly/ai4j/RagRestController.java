package io.github.lnyocly.ai4j;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.distill.InMemoryKnowledgeCandidateStore;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidateStore;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistiller;
import io.github.lnyocly.ai4j.rag.eval.AnnotationCase;
import io.github.lnyocly.ai4j.rag.eval.AnnotationStore;
import io.github.lnyocly.ai4j.rag.eval.EvalCase;
import io.github.lnyocly.ai4j.rag.eval.FailureAttribution;
import io.github.lnyocly.ai4j.rag.eval.FeedbackRecord;
import io.github.lnyocly.ai4j.rag.eval.FeedbackStore;
import io.github.lnyocly.ai4j.rag.eval.InMemoryAnnotationStore;
import io.github.lnyocly.ai4j.rag.eval.InMemoryFeedbackStore;
import io.github.lnyocly.ai4j.rag.eval.OnlineCaseHarvester;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionProgressListener;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionRequest;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAssetStore;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskRequest;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskResponse;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.rag.pipeline.RagStreamListener;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import io.github.lnyocly.ai4j.web.rag.RagAguiAdapter;
import io.github.lnyocly.ai4j.web.spring.AiWebStreamOptions;
import io.github.lnyocly.ai4j.web.spring.AiWebStreams;
import io.github.lnyocly.ai4j.web.sse.AiSseSink;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Opt-in Boot 2/3/4-compatible Enterprise RAG REST and AG-UI SSE controller
 * enabled when {@code ai.rag.web.enabled=true}.
 */
@RestController
@RequestMapping("${ai.rag.web.base-path:/api/rag}")
public class RagRestController {

    private static final Logger log = LoggerFactory.getLogger(RagRestController.class);
    private static final Executor DEFAULT_STREAM_EXECUTOR = createDefaultStreamExecutor();

    private final RagPipeline ragPipeline;
    private final RagProperties ragProperties;
    private final MediaAssetStore mediaAssetStore;
    private final RagAguiAdapter ragAguiAdapter;
    private final AiWebStreamOptions streamOptions;
    private final OnlineCaseHarvester onlineCaseHarvester;
    private final KnowledgeDistiller knowledgeDistiller;
    private final FeedbackStore feedbackStore;
    private final AnnotationStore annotationStore;
    private final KnowledgeCandidateStore knowledgeCandidateStore;
    private final RagWebRequestAuthorizer webRequestAuthorizer;
    private final RagFilterExpressionResolver filterExpressionResolver;
    private final Executor streamExecutor;

    public RagRestController(RagPipeline ragPipeline,
                             RagProperties ragProperties,
                             MediaAssetStore mediaAssetStore,
                             RagAguiAdapter ragAguiAdapter,
                             AiWebStreamOptions streamOptions,
                             OnlineCaseHarvester onlineCaseHarvester,
                             KnowledgeDistiller knowledgeDistiller) {
        this(ragPipeline, ragProperties, mediaAssetStore, ragAguiAdapter, streamOptions,
                onlineCaseHarvester, knowledgeDistiller, null, null, null, null, null, null);
    }

    public RagRestController(RagPipeline ragPipeline,
                             RagProperties ragProperties,
                             MediaAssetStore mediaAssetStore,
                             RagAguiAdapter ragAguiAdapter,
                             AiWebStreamOptions streamOptions,
                             OnlineCaseHarvester onlineCaseHarvester,
                             KnowledgeDistiller knowledgeDistiller,
                             Executor streamExecutor) {
        this(ragPipeline, ragProperties, mediaAssetStore, ragAguiAdapter, streamOptions,
                onlineCaseHarvester, knowledgeDistiller, null, null, null, null, null, streamExecutor);
    }

    public RagRestController(RagPipeline ragPipeline,
                             RagProperties ragProperties,
                             MediaAssetStore mediaAssetStore,
                             RagAguiAdapter ragAguiAdapter,
                             AiWebStreamOptions streamOptions,
                             OnlineCaseHarvester onlineCaseHarvester,
                             KnowledgeDistiller knowledgeDistiller,
                             FeedbackStore feedbackStore,
                             AnnotationStore annotationStore,
                             KnowledgeCandidateStore knowledgeCandidateStore,
                             RagWebRequestAuthorizer webRequestAuthorizer,
                             RagFilterExpressionResolver filterExpressionResolver,
                             Executor streamExecutor) {
        if (ragPipeline == null) {
            throw new IllegalArgumentException("ragPipeline is required");
        }
        this.ragPipeline = ragPipeline;
        this.ragProperties = ragProperties == null ? new RagProperties() : ragProperties;
        this.mediaAssetStore = mediaAssetStore != null ? mediaAssetStore : ragPipeline.getMediaAssetStore();
        this.ragAguiAdapter = ragAguiAdapter != null ? ragAguiAdapter : new RagAguiAdapter();
        this.streamOptions = streamOptions != null ? streamOptions : AiWebStreamOptions.defaults();
        this.onlineCaseHarvester = onlineCaseHarvester != null ? onlineCaseHarvester : new OnlineCaseHarvester();
        this.knowledgeDistiller = knowledgeDistiller != null ? knowledgeDistiller : new KnowledgeDistiller();
        this.feedbackStore = feedbackStore != null ? feedbackStore : new InMemoryFeedbackStore();
        this.annotationStore = annotationStore != null ? annotationStore : new InMemoryAnnotationStore();
        this.knowledgeCandidateStore = knowledgeCandidateStore != null
                ? knowledgeCandidateStore
                : new InMemoryKnowledgeCandidateStore();
        this.webRequestAuthorizer = webRequestAuthorizer;
        this.filterExpressionResolver = filterExpressionResolver;
        this.streamExecutor = streamExecutor != null ? streamExecutor : DEFAULT_STREAM_EXECUTOR;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("error", ex.getMessage() == null ? "Invalid request" : ex.getMessage());
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalState(IllegalStateException ex) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("error", ex.getMessage() == null ? "Conflict" : ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    @ExceptionHandler(RagRestSecuritySupport.RagAccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleAccessDenied(RagRestSecuritySupport.RagAccessDeniedException ex) {
        return RagRestSecuritySupport.forbiddenResponse(ex);
    }

    @PostMapping("/search")
    public RagResult search(@RequestBody RagQuery query) throws Exception {
        if (query == null) {
            throw new IllegalArgumentException("query must not be null");
        }
        RagRestSecuritySupport.authorizeRead(webRequestAuthorizer, "search", resolveEffectiveDataset(query.getDataset()), null);
        return ragPipeline.search(applyServerAcl(query));
    }

    @PostMapping("/ask")
    public RagAskResponse ask(@RequestBody RagAskRequest request) throws Exception {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        RagRestSecuritySupport.authorizeRead(webRequestAuthorizer, "ask", resolveEffectiveDataset(request.getDataset()), null);
        return ragPipeline.ask(applyServerAcl(applyDefaultTopK(request)));
    }

    @PostMapping(value = "/ask/agui", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter askAgui(@RequestBody final RagAskRequest request) {
        if (request == null) throw new IllegalArgumentException("request must not be null");
        RagRestSecuritySupport.authorizeRead(webRequestAuthorizer, "ask", resolveEffectiveDataset(request.getDataset()), null);
        final RagAskRequest effectiveRequest = applyServerAcl(applyDefaultTopK(request));
        final String threadId = "rag-" + shortUuid();
        final String runId = "run-" + shortUuid();
        final String messageId = "msg-" + shortUuid();

        return AiWebStreams.sseEmitter(streamExecutor, streamOptions, new Consumer<AiSseSink>() {
            @Override
            public void accept(final AiSseSink sink) {
                try {
                    ragAguiAdapter.emitRunStarted(sink, threadId, runId, effectiveRequest.getQuery());
                } catch (IOException ex) {
                    sink.completeWithError(ex);
                    return;
                }

                final AtomicBoolean answerStarted = new AtomicBoolean(false);
                final AtomicInteger latestHitCount = new AtomicInteger(-1);
                final StringBuilder answerBuffer = new StringBuilder();
                final Set<String> startedStages = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

                ragPipeline.askStream(effectiveRequest, new RagStreamListener() {
                    @Override
                    public void onCancelHandle(Runnable cancelHandle) {
                        if (cancelHandle != null) {
                            sink.onCancel(cancelHandle);
                        }
                    }

                    @Override
                    public void onStageStarted(String stage) {
                        if (sink.isClosed() || trimToNull(stage) == null) {
                            return;
                        }
                        String normalized = stage.trim();
                        if (startedStages.add(normalized)) {
                            try {
                                ragAguiAdapter.emitRagStageStarted(sink, normalized);
                            } catch (IOException ex) {
                                log.debug("Failed to emit AG-UI stage start event", ex);
                                sink.completeWithError(ex);
                            }
                        }
                    }

                    @Override
                    public void onStage(String stage, long elapsedMs, int hitCount) {
                        if (sink.isClosed() || trimToNull(stage) == null) {
                            return;
                        }
                        String normalized = stage.trim();
                        if (!"plan".equalsIgnoreCase(normalized) && hitCount >= 0) {
                            latestHitCount.set(hitCount);
                        }
                        try {
                            if (!startedStages.remove(normalized)) {
                                ragAguiAdapter.emitRagStageStarted(sink, normalized);
                            }
                            ragAguiAdapter.emitRagStageFinished(sink, normalized, elapsedMs, Integer.valueOf(hitCount));
                        } catch (IOException ex) {
                            log.debug("Failed to emit AG-UI stage event", ex);
                            sink.completeWithError(ex);
                        }
                    }

                    @Override
                    public void onCitations(List<RagCitation> citations,
                                            List<RagMediaRef> mediaRefs,
                                            RagConfidenceStatus status,
                                            List<String> candidateEntities) {
                        if (sink.isClosed()) {
                            return;
                        }
                        RagResult preliminary = RagResult.builder()
                                .query(effectiveRequest.getQuery())
                                .citations(citations == null ? Collections.<RagCitation>emptyList() : citations)
                                .sources(citations == null ? Collections.<RagCitation>emptyList() : citations)
                                .mediaRefs(mediaRefs == null ? Collections.<RagMediaRef>emptyList() : mediaRefs)
                                .confidenceStatus(status == null ? RagConfidenceStatus.SUFFICIENT : status)
                                .candidateEntities(candidateEntities == null ? Collections.<String>emptyList() : candidateEntities)
                                .build();
                        Integer resolvedHitCount = latestHitCount.get() >= 0 ? Integer.valueOf(latestHitCount.get()) : null;
                        try {
                            ragAguiAdapter.emitRagResultBeforeAnswer(sink, preliminary, resolvedHitCount);
                        } catch (IOException ex) {
                            log.debug("Failed to emit AG-UI citation snapshot", ex);
                            sink.completeWithError(ex);
                        }
                    }

                    @Override
                    public void onDelta(String delta) {
                        if (sink.isClosed() || delta == null || delta.isEmpty()) {
                            return;
                        }
                        try {
                            if (answerStarted.compareAndSet(false, true)) {
                                ragAguiAdapter.emitAnswerStart(sink, messageId);
                            }
                            answerBuffer.append(delta);
                            ragAguiAdapter.emitAnswerDelta(sink, messageId, delta);
                        } catch (IOException ex) {
                            log.debug("Failed to emit AG-UI answer delta", ex);
                            sink.completeWithError(ex);
                        }
                    }

                    @Override
                    public void onComplete(RagAskResponse response) {
                        if (sink.isClosed()) {
                            return;
                        }
                        try {
                            if (answerStarted.compareAndSet(false, true)) {
                                ragAguiAdapter.emitAnswerStart(sink, messageId);
                            }
                            String fullAnswer = response != null && response.getAnswer() != null
                                    ? response.getAnswer()
                                    : answerBuffer.toString();
                            ragAguiAdapter.emitAnswerEnd(
                                    sink,
                                    messageId,
                                    fullAnswer,
                                    response == null ? null : response.getRagResult());
                            ragAguiAdapter.emitRunFinished(sink, threadId, runId, response);
                            sink.complete();
                        } catch (IOException ex) {
                            log.debug("Failed to emit AG-UI completion events", ex);
                            sink.completeWithError(ex);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        if (sink.isClosed()) {
                            return;
                        }
                        String message = error != null && trimToNull(error.getMessage()) != null
                                ? error.getMessage().trim()
                                : "RAG stream failed";
                        try {
                            ragAguiAdapter.emitRunError(sink, message, "RAG_STREAM_ERROR");
                        } catch (IOException ignored) {
                            // Fall through to sink.completeWithError.
                        }
                        sink.completeWithError(error != null ? error : new IllegalStateException(message));
                    }
                });
            }
        });
    }

    @PostMapping("/ingest")
    public IngestionResult ingest(@RequestBody IngestPayload payload) throws Exception {
        RagRestSecuritySupport.authorizeMutation(webRequestAuthorizer, "ingest",
                resolveEffectiveDataset(payload == null ? null : payload.getDataset()),
                payload == null ? null : payload.getDocumentId());
        return ragPipeline.ingest(toIngestionRequest(payload, null));
    }

    @PostMapping("/ingest/preview")
    public List<RagChunk> previewIngest(@RequestBody IngestPayload payload) throws Exception {
        RagRestSecuritySupport.authorizeMutation(webRequestAuthorizer, "ingest",
                resolveEffectiveDataset(payload == null ? null : payload.getDataset()),
                payload == null ? null : payload.getDocumentId());
        return ragPipeline.previewChunks(toIngestionRequest(payload, null));
    }

    @PostMapping(value = "/ingest/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public IngestionResult ingestUpload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "dataset", required = false) String dataset,
            @RequestParam(value = "documentId", required = false) String documentId,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "tenant", required = false) String tenant,
            @RequestParam(value = "biz", required = false) String biz,
            @RequestParam(value = "version", required = false) String version,
            @RequestParam(value = "knowledgeLayer", required = false) String knowledgeLayer) throws Exception {
        RagRestSecuritySupport.authorizeMutation(webRequestAuthorizer, "ingest",
                resolveEffectiveDataset(dataset), documentId);
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("file must not be null or empty");
        }
        String safeFileName = RagRestSecuritySupport.sanitizeFileName(file.getOriginalFilename());
        String contentType = trimToNull(file.getContentType());
        byte[] bytes = file.getBytes();

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("uploadedFileName", safeFileName);
        if (contentType != null) {
            metadata.put("mimeType", contentType);
        }

        Path tempFile = null;
        try {
            IngestionSource.IngestionSourceBuilder sourceBuilder = IngestionSource.builder()
                    .name(safeFileName)
                    .metadata(metadata);
            if (RagRestSecuritySupport.isPlainTextUpload(safeFileName, contentType)) {
                sourceBuilder.content(new String(bytes, StandardCharsets.UTF_8));
            } else {
                tempFile = Files.createTempFile("ai4j-rag-upload-", RagRestSecuritySupport.extractSafeExtension(safeFileName));
                Files.write(tempFile, bytes);
                sourceBuilder.file(tempFile.toFile());
            }

            RagDocument document = RagDocument.builder()
                    .documentId(trimToNull(documentId))
                    .title(firstNonBlank(title, safeFileName))
                    .sourceName(safeFileName)
                    .tenant(trimToNull(tenant))
                    .biz(trimToNull(biz))
                    .version(trimToNull(version))
                    .knowledgeLayer(trimToNull(knowledgeLayer))
                    .metadata(metadata)
                    .build();

            IngestionRequest request = IngestionRequest.builder()
                    .dataset(trimToNull(dataset))
                    .document(document)
                    .source(sourceBuilder.build())
                    .build();
            return ragPipeline.ingest(request);
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                    log.debug("Failed to delete temporary upload file {}", tempFile);
                }
            }
        }
    }

    @PostMapping(value = "/ingest/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter ingestStream(@RequestBody final IngestPayload payload) {
        RagRestSecuritySupport.authorizeMutation(webRequestAuthorizer, "ingest",
                resolveEffectiveDataset(payload == null ? null : payload.getDataset()),
                payload == null ? null : payload.getDocumentId());
        // Validate payload and sourcePath security synchronously before opening the SSE stream.
        final IngestionRequest validated = toIngestionRequest(payload, null);
        final String threadId = "ingest-" + shortUuid();
        final String runId = "run-" + shortUuid();
        final String label = validated.getDocument() != null
                ? firstNonBlank(validated.getDocument().getTitle(), validated.getDocument().getSourceName())
                : null;

        return AiWebStreams.sseEmitter(streamExecutor, streamOptions, new Consumer<AiSseSink>() {
            @Override
            public void accept(final AiSseSink sink) {
                try {
                    ragAguiAdapter.emitRunStarted(sink, threadId, runId, label);
                } catch (IOException ex) {
                    sink.completeWithError(ex);
                    return;
                }
                RagAguiAdapter.AguiIngestionProgressListener progressListener =
                        ragAguiAdapter.createIngestionProgressListener(sink, threadId, runId);
                try {
                    IngestionRequest streamRequest = withProgressListener(validated, progressListener);
                    IngestionResult result = ragPipeline.ingest(streamRequest);
                    if (!sink.isClosed()) {
                        progressListener.finishOpenStepIfNeeded();
                        ragAguiAdapter.emitRunFinished(sink, threadId, runId, result);
                        sink.complete();
                    }
                } catch (Exception ex) {
                    if (!sink.isClosed()) {
                        String message = trimToNull(ex.getMessage()) != null
                                ? ex.getMessage().trim()
                                : "RAG ingestion stream failed";
                        try {
                            progressListener.emitRunErrorOnce(message, "RAG_INGEST_ERROR");
                        } catch (IOException ignored) {
                            // Fall through to sink.completeWithError.
                        }
                        sink.completeWithError(ex);
                    }
                }
            }
        });
    }

    @DeleteMapping("/documents/{dataset}/{documentId}")
    public ResponseEntity<Map<String, Object>> deleteDocument(@PathVariable("dataset") String dataset,
                                                              @PathVariable("documentId") String documentId) throws Exception {
        if (trimToNull(documentId) == null) {
            throw new IllegalArgumentException("documentId must not be blank");
        }
        RagRestSecuritySupport.authorizeMutation(webRequestAuthorizer, "delete_document",
                resolveEffectiveDataset(dataset), documentId);
        boolean deleted = ragPipeline.deleteDocument(dataset, documentId);
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("dataset", dataset);
        body.put("documentId", documentId);
        body.put("deleted", Boolean.valueOf(deleted));
        return ResponseEntity.ok(body);
    }

    @DeleteMapping("/documents/{dataset}")
    public ResponseEntity<Map<String, Object>> deleteDocumentByQuery(
            @PathVariable("dataset") String dataset,
            @RequestParam("documentId") String documentId) throws Exception {
        return deleteDocument(dataset, documentId);
    }

    @GetMapping("/assets/{assetId}")
    public ResponseEntity<byte[]> getAsset(@PathVariable("assetId") String assetId) throws Exception {
        String trimmedAssetId = trimToNull(assetId);
        if (mediaAssetStore == null || trimmedAssetId == null) {
            return ResponseEntity.notFound().build();
        }
        MediaAsset asset = mediaAssetStore.load(trimmedAssetId);
        if (asset == null || asset.getBytes() == null) {
            return ResponseEntity.notFound().build();
        }
        if (webRequestAuthorizer != null && !webRequestAuthorizer.canAccessAsset(trimmedAssetId, asset)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        if (!RagRestSecuritySupport.isAssetAuthorizedByFilter(asset, trimmedAssetId, ragPipeline, resolveServerAclFilter())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        MediaType mediaType = resolveMediaType(asset.getMimeType());
        return ResponseEntity.ok()
                .contentType(mediaType)
                .cacheControl(CacheControl.maxAge(1L, TimeUnit.HOURS).cachePrivate())
                .body(asset.getBytes());
    }

    @PostMapping("/feedback")
    public Map<String, Object> submitFeedback(@RequestBody FeedbackRecord record) {
        if (record == null || trimToNull(record.getQuery()) == null) {
            throw new IllegalArgumentException("feedback record with non-blank query is required");
        }
        String dataset = resolveEffectiveDataset(record.getDataset());
        RagRestSecuritySupport.authorizeMutation(webRequestAuthorizer, "feedback", dataset, record.getFeedbackId());
        String feedbackId = trimToNull(record.getFeedbackId()) != null
                ? record.getFeedbackId().trim()
                : "fb-" + shortUuid();
        long timestamp = record.getTimestampEpochMs() > 0L
                ? record.getTimestampEpochMs()
                : System.currentTimeMillis();

        FeedbackRecord normalized = record.toBuilder()
                .feedbackId(feedbackId)
                .dataset(dataset)
                .timestampEpochMs(timestamp)
                .build();
        FeedbackRecord savedFeedback = feedbackStore.save(normalized);

        List<AnnotationCase> harvested = onlineCaseHarvester.harvestAnnotationCases(
                Collections.singletonList(savedFeedback));
        List<AnnotationCase> savedAnnotations = harvested.isEmpty()
                ? Collections.<AnnotationCase>emptyList()
                : annotationStore.saveAll(harvested);

        Map<String, Object> response = new LinkedHashMap<String, Object>();
        response.put("feedbackId", savedFeedback.getFeedbackId());
        response.put("recorded", Boolean.TRUE);
        response.put("harvestedAnnotationCount", Integer.valueOf(savedAnnotations.size()));
        response.put("harvestedAnnotations", savedAnnotations);
        return response;
    }

    @GetMapping("/annotations")
    public List<AnnotationCase> listAnnotations(@RequestParam(value = "status", required = false) String status) {
        String filterStatus = trimToNull(status);
        if (filterStatus == null) {
            return Collections.unmodifiableList(new ArrayList<AnnotationCase>(annotationStore.listAll()));
        }
        AnnotationCase.Status parsed = parseAnnotationStatus(filterStatus);
        if (parsed == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<AnnotationCase>(annotationStore.listByStatus(parsed)));
    }

    @PutMapping("/annotations/{caseId}")
    public ResponseEntity<AnnotationCase> updateAnnotation(
            @PathVariable("caseId") String caseId,
            @RequestBody AnnotationUpdateRequest update) {
        RagRestSecuritySupport.authorizeMutation(webRequestAuthorizer, "annotation", null, caseId);
        AnnotationCase existing = annotationStore.findById(caseId);
        if (existing == null) {
            return ResponseEntity.notFound().build();
        }
        if (update == null) {
            return ResponseEntity.ok(existing);
        }

        AnnotationCase.AnnotationCaseBuilder builder = existing.toBuilder();
        if (update.getStatus() != null) {
            builder.status(update.getStatus());
        }
        List<String> resolvedPositiveChunks = update.getGoldChunkIds() != null
                ? update.getGoldChunkIds()
                : update.getPositiveChunkIds();
        if (resolvedPositiveChunks != null) {
            builder.positiveChunkIds(new ArrayList<String>(resolvedPositiveChunks));
        }
        if (update.getHardNegativeChunkIds() != null) {
            builder.hardNegativeChunkIds(new ArrayList<String>(update.getHardNegativeChunkIds()));
        }
        if (update.getFailureAttribution() != null) {
            builder.failureAttribution(update.getFailureAttribution());
        }
        if (trimToNull(update.getAnnotator()) != null) {
            builder.annotator(update.getAnnotator().trim());
        }
        String note = firstNonBlank(update.getNotes(), update.getReviewerNote());
        if (note != null) {
            builder.reviewerNote(note);
        }

        boolean updateEvalCase = update.getGoldAnswer() != null || update.getGoldChunkIds() != null;
        if (updateEvalCase) {
            EvalCase baseEval = existing.getEvalCase();
            EvalCase.EvalCaseBuilder evalBuilder = baseEval != null
                    ? baseEval.toBuilder()
                    : EvalCase.builder().caseId(existing.getAnnotationId());
            if (update.getGoldAnswer() != null) {
                evalBuilder.referenceAnswer(update.getGoldAnswer());
            }
            if (update.getGoldChunkIds() != null) {
                evalBuilder.expectedChunkIds(new ArrayList<String>(update.getGoldChunkIds()));
            }
            builder.evalCase(evalBuilder.build());
        }
        builder.updatedAtEpochMs(System.currentTimeMillis());

        AnnotationCase saved = annotationStore.save(builder.build());
        return ResponseEntity.ok(saved);
    }

    @PostMapping("/distill/candidates")
    public List<KnowledgeCandidate> distillCandidates(
            @RequestBody(required = false) DistillCandidatesRequest request) throws Exception {
        String dataset = firstNonBlank(
                request == null ? null : request.getDataset(),
                ragPipeline.getDefaultDataset());
        RagRestSecuritySupport.authorizeMutation(webRequestAuthorizer, "distill", dataset, null);
        List<FeedbackRecord> sourceRecords = request != null && request.getFeedbackRecords() != null
                && !request.getFeedbackRecords().isEmpty()
                ? request.getFeedbackRecords()
                : feedbackStore.listAll();

        List<KnowledgeCandidate> candidates = onlineCaseHarvester.harvestKnowledgeCandidates(
                sourceRecords, knowledgeDistiller);
        boolean checkConflicts = request == null || request.isCheckConflicts();
        if (checkConflicts && ragPipeline.getRagService() != null && !candidates.isEmpty()) {
            FilterExpression serverAcl = resolveServerAclFilter();
            for (KnowledgeCandidate candidate : candidates) {
                knowledgeDistiller.checkConflicts(candidate, ragPipeline.getRagService(), dataset, serverAcl);
            }
        }
        return knowledgeCandidateStore.saveAll(candidates);
    }

    @GetMapping("/distill/candidates")
    public List<KnowledgeCandidate> listDistillCandidates(
            @RequestParam(value = "status", required = false) String status) {
        String filterStatus = trimToNull(status);
        if (filterStatus == null) {
            return Collections.unmodifiableList(new ArrayList<KnowledgeCandidate>(knowledgeCandidateStore.listAll()));
        }
        KnowledgeCandidate.Status parsed = parseCandidateStatus(filterStatus);
        if (parsed == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(
                new ArrayList<KnowledgeCandidate>(knowledgeCandidateStore.listByStatus(parsed)));
    }

    @PostMapping("/distill/candidates/{candidateId}/approve")
    public ResponseEntity<Map<String, Object>> approveCandidate(
            @PathVariable("candidateId") String candidateId,
            @RequestBody(required = false) ApproveCandidateRequest request) throws Exception {
        String dataset = resolveEffectiveDataset(request == null ? null : request.getDataset());
        RagRestSecuritySupport.authorizeMutation(webRequestAuthorizer, "distill_approve", dataset, candidateId);
        KnowledgeCandidate candidate = knowledgeCandidateStore.findById(candidateId);
        if (candidate == null) {
            return ResponseEntity.notFound().build();
        }
        String approvedBy = request == null ? null : trimToNull(request.getApprovedBy());
        if (approvedBy == null) {
            throw new IllegalArgumentException("approvedBy must not be blank");
        }
        if (request.isForceApproveConflicts()) {
            knowledgeDistiller.approve(candidate, approvedBy);
        }
        String embeddingModel = firstNonBlank(request.getEmbeddingModel(), ragPipeline.getDefaultEmbeddingModel());
        IngestionResult ingestionResult = knowledgeDistiller.approveAndIngest(
                candidate, approvedBy, ragPipeline, dataset, embeddingModel);
        KnowledgeCandidate saved = knowledgeCandidateStore.save(candidate);

        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("candidate", saved);
        body.put("ingestionResult", ingestionResult);
        return ResponseEntity.ok(body);
    }

    @PostMapping("/distill/candidates/{candidateId}/reject")
    public ResponseEntity<KnowledgeCandidate> rejectCandidate(@PathVariable("candidateId") String candidateId) {
        RagRestSecuritySupport.authorizeMutation(webRequestAuthorizer, "distill_reject", null, candidateId);
        KnowledgeCandidate candidate = knowledgeCandidateStore.findById(candidateId);
        if (candidate == null) {
            return ResponseEntity.notFound().build();
        }
        knowledgeDistiller.reject(candidate);
        KnowledgeCandidate saved = knowledgeCandidateStore.save(candidate);
        return ResponseEntity.ok(saved);
    }

    private FilterExpression resolveServerAclFilter() {
        FilterExpression authFilter = webRequestAuthorizer == null ? null : webRequestAuthorizer.resolveFilter();
        FilterExpression resolverFilter = filterExpressionResolver == null ? null : filterExpressionResolver.resolve();
        return FilterExpression.and(authFilter, resolverFilter);
    }

    private String resolveEffectiveDataset(String dataset) {
        return firstNonBlank(dataset, ragPipeline.getDefaultDataset());
    }

    private RagQuery applyServerAcl(RagQuery query) {
        FilterExpression serverAcl = resolveServerAclFilter();
        if (serverAcl == null) {
            return query;
        }
        FilterExpression effective = FilterExpression.and(query.getFilterExpression(), serverAcl);
        return query.toBuilder().filterExpression(effective).build();
    }

    private RagAskRequest applyServerAcl(RagAskRequest request) {
        FilterExpression serverAcl = resolveServerAclFilter();
        if (serverAcl == null) {
            return request;
        }
        FilterExpression effective = FilterExpression.and(request.getFilterExpression(), serverAcl);
        return request.toBuilder().filterExpression(effective).build();
    }

    private RagAskRequest applyDefaultTopK(RagAskRequest request) {
        if (request.getTopK() != null) {
            return request;
        }
        RagProperties.Retrieval retrieval = ragProperties.getRetrieval();
        if (retrieval == null || retrieval.getTopK() <= 0) {
            return request;
        }
        return request.toBuilder().topK(Integer.valueOf(retrieval.getTopK())).build();
    }

    private IngestionRequest toIngestionRequest(IngestPayload payload, IngestionProgressListener progressListener) {
        if (payload == null) {
            throw new IllegalArgumentException("ingest payload must not be null");
        }
        String content = trimToNull(payload.getContent());
        String sourcePath = trimToNull(payload.getSourcePath());
        String sourceUri = RagRestSecuritySupport.validateSourceUri(payload.getSourceUri(), ragProperties);
        if (content == null && sourcePath == null && sourceUri == null) {
            throw new IllegalArgumentException("At least one of content, sourcePath, or sourceUri is required");
        }

        File resolvedFile = null;
        if (sourcePath != null) {
            resolvedFile = RagRestSecuritySupport.validateAndCanonicalizeSourcePath(sourcePath, ragProperties);
            sourcePath = resolvedFile.getPath();
        }

        Map<String, Object> metadata = payload.getMetadata() == null
                ? Collections.<String, Object>emptyMap()
                : new LinkedHashMap<String, Object>(payload.getMetadata());

        String effectiveSourceName = firstNonBlank(
                payload.getSourceName(),
                resolvedFile == null ? null : resolvedFile.getName());

        IngestionSource.IngestionSourceBuilder sourceBuilder = IngestionSource.builder()
                .name(effectiveSourceName)
                .path(sourcePath)
                .uri(sourceUri)
                .metadata(metadata);
        if (content != null) {
            sourceBuilder.content(payload.getContent());
        } else if (resolvedFile != null) {
            sourceBuilder.file(resolvedFile);
            if (resolvedFile.isFile() && RagRestSecuritySupport.isPlainTextFileName(resolvedFile.getName())) {
                try {
                    byte[] rawBytes = Files.readAllBytes(resolvedFile.toPath());
                    sourceBuilder.content(new String(rawBytes, StandardCharsets.UTF_8));
                } catch (IOException ex) {
                    throw new IllegalArgumentException("Failed to read local sourcePath: " + sourcePath, ex);
                }
            }
        }

        RagDocument document = RagDocument.builder()
                .documentId(trimToNull(payload.getDocumentId()))
                .title(trimToNull(payload.getTitle()))
                .sourceName(effectiveSourceName)
                .sourcePath(sourcePath)
                .sourceUri(sourceUri)
                .tenant(trimToNull(payload.getTenant()))
                .biz(trimToNull(payload.getBiz()))
                .version(trimToNull(payload.getVersion()))
                .entityKeys(payload.getEntityKeys())
                .entityLabel(trimToNull(payload.getEntityLabel()))
                .allowedRoles(payload.getAllowedRoles())
                .effectiveFrom(payload.getEffectiveFrom())
                .expiresAt(payload.getExpiresAt())
                .status(trimToNull(payload.getStatus()))
                .knowledgeLayer(trimToNull(payload.getKnowledgeLayer()))
                .metadata(metadata.isEmpty() ? null : metadata)
                .build();

        IngestionRequest.IngestionRequestBuilder reqBuilder = IngestionRequest.builder()
                .dataset(trimToNull(payload.getDataset()))
                .embeddingModel(trimToNull(payload.getEmbeddingModel()))
                .document(document)
                .source(sourceBuilder.build())
                .progressListener(progressListener);
        if (payload.getReplaceExisting() != null) {
            reqBuilder.replaceExisting(payload.getReplaceExisting());
        }
        if (payload.getSkipExistingContentHash() != null) {
            reqBuilder.skipExistingContentHash(payload.getSkipExistingContentHash());
        }
        if (payload.getBatchSize() != null && payload.getBatchSize().intValue() > 0) {
            reqBuilder.batchSize(payload.getBatchSize());
        }
        return reqBuilder.build();
    }

    private static IngestionRequest withProgressListener(IngestionRequest base,
                                                         IngestionProgressListener listener) {
        return IngestionRequest.builder()
                .dataset(base.getDataset())
                .embeddingModel(base.getEmbeddingModel())
                .document(base.getDocument())
                .source(base.getSource())
                .chunker(base.getChunker())
                .documentProcessors(base.getDocumentProcessors())
                .metadataEnrichers(base.getMetadataEnrichers())
                .batchSize(base.getBatchSize())
                .upsert(base.getUpsert())
                .skipExistingContentHash(base.getSkipExistingContentHash())
                .replaceExisting(base.getReplaceExisting())
                .progressListener(listener)
                .maxRetryAttempts(base.getMaxRetryAttempts())
                .retryBackoffMs(base.getRetryBackoffMs())
                .build();
    }

    private static AnnotationCase.Status parseAnnotationStatus(String value) {
        try {
            return AnnotationCase.Status.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static KnowledgeCandidate.Status parseCandidateStatus(String value) {
        try {
            return KnowledgeCandidate.Status.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static MediaType resolveMediaType(String mimeType) {
        if (trimToNull(mimeType) == null) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
        try {
            return MediaType.parseMediaType(mimeType.trim());
        } catch (IllegalArgumentException ignored) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private static Executor createDefaultStreamExecutor() {
        final AtomicInteger counter = new AtomicInteger(1);
        return Executors.newCachedThreadPool(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "ai4j-rag-web-sse-" + counter.getAndIncrement());
                thread.setDaemon(true);
                return thread;
            }
        });
    }

    private static String shortUuid() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static String firstNonBlank(String first, String second) {
        String trimmed = trimToNull(first);
        return trimmed != null ? trimmed : trimToNull(second);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class IngestPayload {
        private String dataset;
        private String embeddingModel;
        private String documentId;
        private String title;
        private String sourceName;
        private String sourcePath;
        private String sourceUri;
        private String content;
        private String tenant;
        private String biz;
        private String version;
        private List<String> entityKeys;
        private String entityLabel;
        private List<String> allowedRoles;
        private Long effectiveFrom;
        private Long expiresAt;
        private String status;
        private String knowledgeLayer;
        private Map<String, Object> metadata;
        private Boolean replaceExisting;
        private Boolean skipExistingContentHash;
        private Integer batchSize;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DistillCandidatesRequest {
        private String dataset;
        @Builder.Default
        private boolean checkConflicts = true;
        private List<FeedbackRecord> feedbackRecords;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class AnnotationUpdateRequest {
        private AnnotationCase.Status status;
        private List<String> goldChunkIds;
        private List<String> positiveChunkIds;
        private List<String> hardNegativeChunkIds;
        private String goldAnswer;
        private FailureAttribution failureAttribution;
        private String annotator;
        private String notes;
        private String reviewerNote;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ApproveCandidateRequest {
        private String approvedBy;
        private String dataset;
        private String embeddingModel;
        private boolean forceApproveConflicts;
    }
}
