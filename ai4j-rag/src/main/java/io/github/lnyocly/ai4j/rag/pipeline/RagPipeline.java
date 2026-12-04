package io.github.lnyocly.ai4j.rag.pipeline;

import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.memory.ChatMemoryItem;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.StreamOptions;
import io.github.lnyocly.ai4j.platform.openai.chat.enums.ChatMessageType;
import io.github.lnyocly.ai4j.platform.openai.usage.Usage;
import io.github.lnyocly.ai4j.rag.CitationResolver;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.EntityAliasRegistry;
import io.github.lnyocly.ai4j.rag.LexicalIndexStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagGenerationUsage;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.RagStageListener;
import io.github.lnyocly.ai4j.rag.RagTrace;
import io.github.lnyocly.ai4j.rag.TextRedactor;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionPipeline;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionRequest;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAssetStore;
import io.github.lnyocly.ai4j.service.IChatService;
import okhttp3.Response;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Unified enterprise RAG facade combining ingestion lifecycle ({@code ingest}, {@code reindex},
 * {@code deleteDocument}, {@code previewChunks}), retrieval ({@code search}), and grounded
 * generation ({@code ask}, {@code askStream}) with confidence guardrails and KV-cache-friendly
 * prompt construction.
 */
public class RagPipeline {

    public static final String DEFAULT_SYSTEM_PROMPT =
            "You are an enterprise knowledge assistant. Answer the user's question strictly using "
            + "the retrieved context provided in the user message. Cite supporting sources inline "
            + "using their citation markers (for example [S1], [S2]). Do not invent facts that are "
            + "not supported by the retrieved context. If the retrieved context does not contain "
            + "enough information to answer, state that clearly.";

    public static final String DEFAULT_ABSTENTION_MESSAGE =
            "I could not find sufficient verified evidence in the knowledge base to answer this question accurately.";

    public static final String DEFAULT_DISAMBIGUATION_TEMPLATE =
            "Multiple matching entities or models were found in the knowledge base: {candidates}. "
            + "Please specify which one you are asking about.";

    private final IngestionPipeline ingestionPipeline;
    private final RagService ragService;
    private final IChatService chatService;
    private final String defaultChatModel;
    private final String defaultDataset;
    private final String defaultEmbeddingModel;
    private final String defaultSystemPrompt;
    private final String defaultAbstentionMessage;
    private final String defaultDisambiguationPromptTemplate;
    private final boolean autoAbstainOnLowConfidence;
    private final boolean autoDisambiguateEntities;
    private final Float defaultConfidenceThreshold;
    private final DocumentChunkStore documentChunkStore;
    private final MediaAssetStore mediaAssetStore;
    private final LexicalIndexStore lexicalIndexStore;
    private final EntityAliasRegistry entityAliasRegistry;
    private final TextRedactor textRedactor;

    private RagPipeline(Builder builder) {
        if (builder.ragService == null && builder.ingestionPipeline == null) {
            throw new IllegalArgumentException("At least one of ragService or ingestionPipeline is required");
        }
        this.ingestionPipeline = builder.ingestionPipeline;
        this.ragService = builder.ragService;
        this.chatService = builder.chatService;
        this.defaultChatModel = trimToNull(builder.defaultChatModel);
        this.defaultDataset = trimToNull(builder.defaultDataset);
        this.defaultEmbeddingModel = trimToNull(builder.defaultEmbeddingModel);
        this.defaultSystemPrompt = trimToNull(builder.defaultSystemPrompt) == null
                ? DEFAULT_SYSTEM_PROMPT
                : builder.defaultSystemPrompt.trim();
        this.defaultAbstentionMessage = trimToNull(builder.defaultAbstentionMessage) == null
                ? DEFAULT_ABSTENTION_MESSAGE
                : builder.defaultAbstentionMessage.trim();
        this.defaultDisambiguationPromptTemplate = trimToNull(builder.defaultDisambiguationPromptTemplate) == null
                ? DEFAULT_DISAMBIGUATION_TEMPLATE
                : builder.defaultDisambiguationPromptTemplate.trim();
        this.autoAbstainOnLowConfidence = builder.autoAbstainOnLowConfidence;
        this.autoDisambiguateEntities = builder.autoDisambiguateEntities;
        this.defaultConfidenceThreshold = builder.defaultConfidenceThreshold;
        this.documentChunkStore = builder.documentChunkStore;
        this.mediaAssetStore = builder.mediaAssetStore;
        this.lexicalIndexStore = builder.lexicalIndexStore;
        this.entityAliasRegistry = builder.entityAliasRegistry;
        this.textRedactor = builder.textRedactor == null ? TextRedactor.noop() : builder.textRedactor;
    }

    public static Builder builder() {
        return new Builder();
    }

    public IngestionResult ingest(IngestionRequest request) throws Exception {
        requireIngestionPipeline();
        return ingestionPipeline.ingest(applyIngestionDefaults(request));
    }

    public IngestionResult reindex(IngestionRequest request) throws Exception {
        requireIngestionPipeline();
        return ingestionPipeline.reindex(applyIngestionDefaults(request));
    }

    public boolean deleteDocument(String dataset, String documentId) throws Exception {
        requireIngestionPipeline();
        String resolvedDataset = firstNonBlank(dataset, defaultDataset);
        return ingestionPipeline.deleteDocument(resolvedDataset, documentId);
    }

    public List<RagChunk> previewChunks(IngestionRequest request) throws Exception {
        requireIngestionPipeline();
        return ingestionPipeline.previewChunks(applyIngestionDefaults(request));
    }

    public RagResult search(RagQuery query) throws Exception {
        requireRagService();
        if (query == null) {
            throw new IllegalArgumentException("query must not be null");
        }
        return ragService.search(applyQueryDefaults(query));
    }

    public RagAskResponse ask(RagAskRequest request) throws Exception {
        requireRagService();
        validateAskRequest(request);

        RagQuery ragQuery = applyQueryDefaults(request.toRagQuery());
        RagResult ragResult = ragService.search(ragQuery);
        RagConfidenceStatus status = resolveConfidenceStatus(ragResult);
        List<RagCitation> citations = safeCitations(ragResult);
        List<RagMediaRef> mediaRefs = resolveMediaRefs(ragResult, citations);
        List<String> candidateEntities = safeCandidateEntities(ragResult);

        RagAskResponse guardrail = checkGuardrails(request, ragResult, status, citations, mediaRefs, candidateEntities);
        if (guardrail != null) {
            return guardrail;
        }

        requireChatService();
        String model = resolveModel(request);
        ChatCompletion completion = buildChatCompletion(request, ragResult, model, false);
        ChatCompletionResponse chatResponse = chatService.chatCompletion(completion);
        String answer = extractAnswerText(chatResponse);
        RagGenerationUsage usage = toGenerationUsage(model, chatResponse == null ? null : chatResponse.getUsage());
        return finalizeResponse(request, ragResult, answer, citations, mediaRefs, status, candidateEntities, usage);
    }

    public RagAskResponse askStream(RagAskRequest request, final RagStreamListener listener) {
        if (listener == null) {
            throw new IllegalArgumentException("listener must not be null");
        }
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicReference<SseListener> activeSseListener = new AtomicReference<SseListener>();
        Runnable cancelHandle = new Runnable() {
            @Override
            public void run() {
                cancelled.set(true);
                SseListener active = activeSseListener.get();
                if (active != null) {
                    active.cancelStream();
                }
            }
        };
        try {
            listener.onCancelHandle(cancelHandle);
            if (cancelled.get()) {
                return null;
            }
            requireRagService();
            validateAskRequest(request);

            final AtomicBoolean liveStagesEmitted = new AtomicBoolean(false);
            RagStageListener stageListener = new RagStageListener() {
                @Override
                public void onStageStarted(String stage) {
                    if (cancelled.get()) {
                        return;
                    }
                    liveStagesEmitted.set(true);
                    listener.onStageStarted(stage);
                }

                @Override
                public void onStageFinished(String stage, long elapsedMs, int hitCount) {
                    if (cancelled.get()) {
                        return;
                    }
                    liveStagesEmitted.set(true);
                    listener.onStage(stage, elapsedMs, hitCount);
                }
            };

            long searchStart = System.nanoTime();
            RagQuery ragQuery = applyQueryDefaults(request.toRagQuery()).toBuilder()
                    .stageListener(stageListener)
                    .build();
            RagResult ragResult = ragService.search(ragQuery);
            if (cancelled.get()) {
                return null;
            }
            long searchElapsedMs = elapsedMs(searchStart);
            int hitCount = ragResult == null || ragResult.getHits() == null ? 0 : ragResult.getHits().size();
            if (!liveStagesEmitted.get()) {
                emitSearchStages(listener, ragResult, searchElapsedMs, hitCount);
            }
            if (cancelled.get()) {
                return null;
            }

            RagConfidenceStatus status = resolveConfidenceStatus(ragResult);
            List<RagCitation> citations = safeCitations(ragResult);
            List<RagMediaRef> mediaRefs = resolveMediaRefs(ragResult, citations);
            List<String> candidateEntities = safeCandidateEntities(ragResult);

            // Emit citations BEFORE any answer tokens begin streaming.
            listener.onCitations(citations, mediaRefs, status, candidateEntities);
            if (cancelled.get()) {
                return null;
            }

            RagAskResponse guardrail = checkGuardrails(request, ragResult, status, citations, mediaRefs, candidateEntities);
            if (guardrail != null) {
                if (trimToNull(guardrail.getAnswer()) != null) {
                    listener.onDelta(guardrail.getAnswer());
                }
                if (cancelled.get()) {
                    return null;
                }
                listener.onComplete(guardrail);
                return guardrail;
            }

            requireChatService();
            String model = resolveModel(request);
            listener.onStageStarted("generation");
            if (cancelled.get()) {
                return null;
            }
            long genStart = System.nanoTime();
            StreamCaptureResult capture = executeStreamWithFallback(
                    request,
                    ragResult,
                    model,
                    listener,
                    cancelled,
                    activeSseListener
            );
            if (cancelled.get() || capture.cancelled) {
                return null;
            }
            if (capture.error != null) {
                listener.onError(capture.error);
                return null;
            }
            listener.onStage("generation", elapsedMs(genStart), hitCount);
            if (cancelled.get()) {
                return null;
            }

            RagAskResponse response = finalizeResponse(
                    request,
                    ragResult,
                    capture.answer,
                    citations,
                    mediaRefs,
                    status,
                    candidateEntities,
                    capture.usage
            );
            listener.onComplete(response);
            return response;
        } catch (Exception e) {
            if (cancelled.get()) {
                return null;
            }
            listener.onError(e);
            return null;
        }
    }

    public IngestionPipeline getIngestionPipeline() {
        return ingestionPipeline;
    }

    public RagService getRagService() {
        return ragService;
    }

    public IChatService getChatService() {
        return chatService;
    }

    public String getDefaultChatModel() {
        return defaultChatModel;
    }

    public String getDefaultDataset() {
        return defaultDataset;
    }

    public String getDefaultEmbeddingModel() {
        return defaultEmbeddingModel;
    }

    public String getDefaultSystemPrompt() {
        return defaultSystemPrompt;
    }

    public boolean isAutoAbstainOnLowConfidence() {
        return autoAbstainOnLowConfidence;
    }

    public boolean isAutoDisambiguateEntities() {
        return autoDisambiguateEntities;
    }

    public DocumentChunkStore getDocumentChunkStore() {
        return documentChunkStore;
    }

    public MediaAssetStore getMediaAssetStore() {
        return mediaAssetStore;
    }

    public LexicalIndexStore getLexicalIndexStore() {
        return lexicalIndexStore;
    }

    public EntityAliasRegistry getEntityAliasRegistry() {
        return entityAliasRegistry;
    }

    public TextRedactor getTextRedactor() {
        return textRedactor;
    }

    private StreamCaptureResult executeStreamWithFallback(RagAskRequest request,
                                                          RagResult ragResult,
                                                          String model,
                                                          final RagStreamListener listener,
                                                          final AtomicBoolean cancelled,
                                                          final AtomicReference<SseListener> activeSseListener) throws Exception {
        ChatCompletion streamCompletion = buildChatCompletion(request, ragResult, model, true);
        final StringBuilder answerBuilder = new StringBuilder();
        final AtomicReference<Throwable> streamError = new AtomicReference<Throwable>();
        final SseListener sseListener = new SseListener() {
            @Override
            protected void send() {
                if (cancelled.get()) {
                    cancelStream();
                    return;
                }
                if (isReasoning()) {
                    return;
                }
                String delta = getCurrStr();
                if (delta != null && !delta.isEmpty()) {
                    answerBuilder.append(delta);
                    listener.onDelta(delta);
                    if (cancelled.get()) {
                        cancelStream();
                    }
                }
            }

            @Override
            protected void error(Throwable t, Response response) {
                if (cancelled.get()) {
                    return;
                }
                if (t != null) {
                    streamError.compareAndSet(null, t);
                } else {
                    streamError.compareAndSet(null, new IllegalStateException("Chat stream failed"));
                }
            }
        };

        activeSseListener.set(sseListener);
        if (cancelled.get()) {
            sseListener.cancelStream();
            activeSseListener.compareAndSet(sseListener, null);
            return StreamCaptureResult.cancelled();
        }

        boolean fallbackToBlocking = false;
        try {
            chatService.chatCompletionStream(streamCompletion, sseListener);
        } catch (UnsupportedOperationException unsupported) {
            if (cancelled.get()) {
                return StreamCaptureResult.cancelled();
            }
            fallbackToBlocking = true;
        } finally {
            activeSseListener.compareAndSet(sseListener, null);
        }

        if (cancelled.get()) {
            return StreamCaptureResult.cancelled();
        }

        if (!fallbackToBlocking) {
            Throwable failure = streamError.get();
            if (failure == null) {
                failure = sseListener.getFailure();
            }
            if (failure != null) {
                return StreamCaptureResult.failure(failure);
            }
            if (answerBuilder.length() == 0 && sseListener.getOutput().length() > 0) {
                String buffered = sseListener.getOutput().toString();
                answerBuilder.append(buffered);
                listener.onDelta(buffered);
                if (cancelled.get()) {
                    return StreamCaptureResult.cancelled();
                }
            }
            if (answerBuilder.length() > 0 || sseListener.hasReceivedEvent()) {
                RagGenerationUsage usage = sseListener.isUsagePresent()
                        ? toGenerationUsage(model, sseListener.getUsage())
                        : null;
                return StreamCaptureResult.success(answerBuilder.toString(), usage);
            }
            fallbackToBlocking = true;
        }

        if (cancelled.get()) {
            return StreamCaptureResult.cancelled();
        }

        ChatCompletion blockingCompletion = buildChatCompletion(request, ragResult, model, false);
        ChatCompletionResponse chatResponse = chatService.chatCompletion(blockingCompletion);
        if (cancelled.get()) {
            return StreamCaptureResult.cancelled();
        }
        String answer = extractAnswerText(chatResponse);
        if (answer != null && !answer.isEmpty()) {
            listener.onDelta(answer);
            if (cancelled.get()) {
                return StreamCaptureResult.cancelled();
            }
        }
        RagGenerationUsage usage = toGenerationUsage(model, chatResponse == null ? null : chatResponse.getUsage());
        return StreamCaptureResult.success(answer, usage);
    }

    private RagAskResponse checkGuardrails(RagAskRequest request,
                                           RagResult ragResult,
                                           RagConfidenceStatus status,
                                           List<RagCitation> citations,
                                           List<RagMediaRef> mediaRefs,
                                           List<String> candidateEntities) {
        if (status == RagConfidenceStatus.LOW_CONFIDENCE && autoAbstainOnLowConfidence) {
            String message = firstNonBlank(request.getAbstentionMessage(), defaultAbstentionMessage);
            return RagAskResponse.builder()
                    .query(request.getQuery())
                    .answer(message)
                    .ragResult(ragResult)
                    .citations(citations)
                    .usedCitations(Collections.<RagCitation>emptyList())
                    .usedCitationIds(Collections.<String>emptyList())
                    .mediaRefs(mediaRefs)
                    .confidenceStatus(status)
                    .candidateEntities(candidateEntities)
                    .abstained(true)
                    .disambiguationRequested(false)
                    .build();
        }
        if (status == RagConfidenceStatus.AMBIGUOUS_ENTITIES && autoDisambiguateEntities) {
            String prompt = renderDisambiguationPrompt(request, candidateEntities);
            return RagAskResponse.builder()
                    .query(request.getQuery())
                    .answer(prompt)
                    .ragResult(ragResult)
                    .citations(citations)
                    .usedCitations(Collections.<RagCitation>emptyList())
                    .usedCitationIds(Collections.<String>emptyList())
                    .mediaRefs(mediaRefs)
                    .confidenceStatus(status)
                    .candidateEntities(candidateEntities)
                    .abstained(false)
                    .disambiguationRequested(true)
                    .build();
        }
        return null;
    }

    private RagAskResponse finalizeResponse(RagAskRequest request,
                                            RagResult ragResult,
                                            String answer,
                                            List<RagCitation> citations,
                                            List<RagMediaRef> mediaRefs,
                                            RagConfidenceStatus status,
                                            List<String> candidateEntities,
                                            RagGenerationUsage usage) {
        String safeAnswer = answer == null ? "" : answer;
        List<String> usedCitationIds = CitationResolver.extractUsedCitationIds(safeAnswer);
        List<RagCitation> usedCitations = CitationResolver.filterUsedCitations(citations, safeAnswer);
        if (ragResult != null) {
            ragResult.setUsedCitationIds(usedCitationIds);
            if (usage != null && ragResult.getTrace() != null) {
                ragResult.getTrace().setGenerationUsage(usage);
            }
        }
        return RagAskResponse.builder()
                .query(request.getQuery())
                .answer(safeAnswer)
                .ragResult(ragResult)
                .citations(citations)
                .usedCitations(usedCitations)
                .usedCitationIds(usedCitationIds)
                .mediaRefs(mediaRefs)
                .confidenceStatus(status)
                .candidateEntities(candidateEntities)
                .abstained(false)
                .disambiguationRequested(false)
                .generationUsage(usage)
                .build();
    }

    private ChatCompletion buildChatCompletion(RagAskRequest request,
                                               RagResult ragResult,
                                               String model,
                                               boolean stream) {
        // KV-cache friendly layout: keep the System Prompt 100% static at index 0
        // and place retrieved grounded context strictly in the User message.
        String staticSystemPrompt = firstNonBlank(request.getSystemPrompt(), defaultSystemPrompt);
        List<ChatMessage> messages = new ArrayList<ChatMessage>();
        messages.add(ChatMessage.withSystem(staticSystemPrompt));

        if (request.getHistory() != null && !request.getHistory().isEmpty()) {
            for (ChatMemoryItem item : request.getHistory()) {
                if (item == null || item.isEmpty()) {
                    continue;
                }
                if (ChatMessageType.SYSTEM.getRole().equalsIgnoreCase(item.getRole())) {
                    continue;
                }
                messages.add(RagHistoryRedactor.redactItem(item, textRedactor).toChatMessage());
            }
        }

        String groundedUserText = buildGroundedUserMessage(request, ragResult);
        List<String> imageUrls = extractQueryImageUrls(request.getQueryImages());
        if (imageUrls.isEmpty()) {
            messages.add(ChatMessage.withUser(groundedUserText));
        } else {
            messages.add(ChatMessage.withUser(groundedUserText, imageUrls.toArray(new String[imageUrls.size()])));
        }

        ChatCompletion.ChatCompletionBuilder builder = ChatCompletion.builder()
                .model(model)
                .messages(messages)
                .stream(Boolean.valueOf(stream));
        if (stream) {
            builder.streamOptions(new StreamOptions(true));
        }
        if (request.getTemperature() != null) {
            builder.temperature(request.getTemperature());
        }
        if (request.getMaxTokens() != null) {
            builder.maxCompletionTokens(request.getMaxTokens());
        }
        return builder.build();
    }

    private String buildGroundedUserMessage(RagAskRequest request, RagResult ragResult) {
        String context = ragResult == null ? null : trimToNull(ragResult.getContext());
        if (context == null && ragResult != null && ragResult.getCitations() != null && !ragResult.getCitations().isEmpty()) {
            StringBuilder fallback = new StringBuilder();
            for (RagCitation citation : ragResult.getCitations()) {
                if (citation == null || trimToNull(citation.getSnippet()) == null) {
                    continue;
                }
                if (fallback.length() > 0) {
                    fallback.append("\n\n");
                }
                if (trimToNull(citation.getCitationId()) != null) {
                    fallback.append('[').append(citation.getCitationId().trim()).append("] ");
                }
                fallback.append(citation.getSnippet().trim());
            }
            context = trimToNull(fallback.toString());
        }
        String redactedQuery = redact(request.getQuery().trim());
        String redactedContext = context == null ? "(no retrieved context)" : redact(context);

        StringBuilder sb = new StringBuilder();
        sb.append("Retrieved Context:\n");
        sb.append(redactedContext);
        sb.append("\n\nQuestion:\n");
        sb.append(redactedQuery);
        return sb.toString();
    }

    private IngestionRequest applyIngestionDefaults(IngestionRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        String dataset = firstNonBlank(request.getDataset(), defaultDataset);
        String embeddingModel = firstNonBlank(request.getEmbeddingModel(), defaultEmbeddingModel);
        if (equalsNullable(dataset, request.getDataset()) && equalsNullable(embeddingModel, request.getEmbeddingModel())) {
            return request;
        }
        return IngestionRequest.builder()
                .dataset(dataset)
                .embeddingModel(embeddingModel)
                .document(request.getDocument())
                .source(request.getSource())
                .chunker(request.getChunker())
                .documentProcessors(request.getDocumentProcessors())
                .metadataEnrichers(request.getMetadataEnrichers())
                .batchSize(request.getBatchSize())
                .upsert(request.getUpsert())
                .skipExistingContentHash(request.getSkipExistingContentHash())
                .replaceExisting(request.getReplaceExisting())
                .progressListener(request.getProgressListener())
                .maxRetryAttempts(request.getMaxRetryAttempts())
                .retryBackoffMs(request.getRetryBackoffMs())
                .build();
    }

    private RagQuery applyQueryDefaults(RagQuery query) {
        String redactedQueryText = query.getQuery() == null ? null : redact(query.getQuery());
        String dataset = firstNonBlank(query.getDataset(), defaultDataset);
        String embeddingModel = firstNonBlank(query.getEmbeddingModel(), defaultEmbeddingModel);
        Float confidenceThreshold = query.getConfidenceThreshold() != null
                ? query.getConfidenceThreshold()
                : defaultConfidenceThreshold;
        List<String> entityHints = query.getEntityHints();
        if ((entityHints == null || entityHints.isEmpty())
                && entityAliasRegistry != null
                && trimToNull(redactedQueryText) != null) {
            List<String> extracted = entityAliasRegistry.extractEntities(redactedQueryText);
            if (!extracted.isEmpty()) {
                entityHints = extracted;
            }
        }
        return query.toBuilder()
                .query(redactedQueryText).history(RagHistoryRedactor.redactHistory(query.getHistory(), textRedactor))
                .dataset(dataset).embeddingModel(embeddingModel)
                .confidenceThreshold(confidenceThreshold).entityHints(entityHints)
                .build();
    }

    private void emitSearchStages(RagStreamListener listener, RagResult result, long searchElapsedMs, int hitCount) {
        RagTrace trace = result == null ? null : result.getTrace();
        if (trace != null) {
            int retrievedCount = trace.getRetrievedHits() == null ? hitCount : trace.getRetrievedHits().size();
            int rerankedCount = trace.getRerankedHits() == null ? hitCount : trace.getRerankedHits().size();
            listener.onStage("retrieve", trace.getRetrieveDurationMs(), retrievedCount);
            listener.onStage("rerank", trace.getRerankDurationMs(), rerankedCount);
            listener.onStage("assemble", trace.getAssembleDurationMs(), hitCount);
        } else {
            listener.onStage("search", searchElapsedMs, hitCount);
        }
    }

    private String renderDisambiguationPrompt(RagAskRequest request, List<String> candidateEntities) {
        String template = firstNonBlank(request.getDisambiguationPromptTemplate(), defaultDisambiguationPromptTemplate);
        String joined = candidateEntities == null || candidateEntities.isEmpty()
                ? "multiple candidates"
                : joinStrings(candidateEntities, ", ");
        if (template.contains("{candidates}")) {
            return template.replace("{candidates}", joined);
        }
        return template + " " + joined;
    }

    private void validateAskRequest(RagAskRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        if (trimToNull(request.getQuery()) == null) {
            throw new IllegalArgumentException("request.query must not be blank");
        }
    }

    private void requireIngestionPipeline() {
        if (ingestionPipeline == null) {
            throw new IllegalStateException("ingestionPipeline is not configured on this RagPipeline");
        }
    }

    private void requireRagService() {
        if (ragService == null) {
            throw new IllegalStateException("ragService is not configured on this RagPipeline");
        }
    }

    private void requireChatService() {
        if (chatService == null) {
            throw new IllegalStateException("chatService is required for grounded answer generation");
        }
    }

    private String resolveModel(RagAskRequest request) {
        String model = firstNonBlank(request.getModel(), defaultChatModel);
        if (model == null) {
            throw new IllegalStateException("chat model is required (set RagAskRequest.model or RagPipeline.defaultChatModel)");
        }
        return model;
    }

    private String redact(String text) {
        if (text == null || textRedactor == null) {
            return text;
        }
        return textRedactor.redact(text);
    }

    private static RagConfidenceStatus resolveConfidenceStatus(RagResult result) {
        if (result == null || result.getConfidenceStatus() == null) {
            return RagConfidenceStatus.SUFFICIENT;
        }
        return result.getConfidenceStatus();
    }

    private static List<RagCitation> safeCitations(RagResult result) {
        if (result == null || result.getCitations() == null || result.getCitations().isEmpty()) {
            return Collections.emptyList();
        }
        return new ArrayList<RagCitation>(result.getCitations());
    }

    private static List<RagMediaRef> resolveMediaRefs(RagResult result, List<RagCitation> citations) {
        if (result != null && result.getMediaRefs() != null && !result.getMediaRefs().isEmpty()) {
            return new ArrayList<RagMediaRef>(result.getMediaRefs());
        }
        return CitationResolver.collectMediaRefs(citations);
    }

    private static List<String> safeCandidateEntities(RagResult result) {
        if (result == null || result.getCandidateEntities() == null || result.getCandidateEntities().isEmpty()) {
            return Collections.emptyList();
        }
        return new ArrayList<String>(result.getCandidateEntities());
    }

    private static List<String> extractQueryImageUrls(List<RagMediaRef> queryImages) {
        if (queryImages == null || queryImages.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> urls = new ArrayList<String>(queryImages.size());
        for (RagMediaRef ref : queryImages) {
            if (ref != null && trimToNull(ref.getUrl()) != null) {
                urls.add(ref.getUrl().trim());
            }
        }
        return urls;
    }

    private static String extractAnswerText(ChatCompletionResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return "";
        }
        Choice first = response.getChoices().get(0);
        if (first == null) {
            return "";
        }
        ChatMessage message = first.getMessage() != null ? first.getMessage() : first.getDelta();
        if (message == null || message.getContent() == null) {
            return "";
        }
        String text = message.getContent().getText();
        return text == null ? "" : text;
    }

    private static RagGenerationUsage toGenerationUsage(String model, Usage usage) {
        if (usage == null) {
            return null;
        }
        long inputTokens = usage.getPromptTokens();
        long outputTokens = usage.getCompletionTokens();
        long totalTokens = usage.getTotalTokens();
        if (totalTokens == 0L && (inputTokens > 0L || outputTokens > 0L)) {
            totalTokens = inputTokens + outputTokens;
        }
        return RagGenerationUsage.builder()
                .model(model)
                .inputTokens(Long.valueOf(inputTokens))
                .outputTokens(Long.valueOf(outputTokens))
                .totalTokens(Long.valueOf(totalTokens))
                .build();
    }

    private static long elapsedMs(long startNano) {
        return Math.max(0L, (System.nanoTime() - startNano) / 1_000_000L);
    }

    private static String joinStrings(List<String> items, String delimiter) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            String item = items.get(i);
            if (item == null || item.trim().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(delimiter);
            }
            sb.append(item.trim());
        }
        return sb.toString();
    }

    private static boolean equalsNullable(String left, String right) {
        if (left == null) {
            return right == null;
        }
        return left.equals(right);
    }

    private static String firstNonBlank(String first, String second) {
        String trimmedFirst = trimToNull(first);
        return trimmedFirst != null ? trimmedFirst : trimToNull(second);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static final class StreamCaptureResult {
        private final String answer;
        private final RagGenerationUsage usage;
        private final Throwable error;
        private final boolean cancelled;

        private StreamCaptureResult(String answer, RagGenerationUsage usage, Throwable error, boolean cancelled) {
            this.answer = answer;
            this.usage = usage;
            this.error = error;
            this.cancelled = cancelled;
        }

        private static StreamCaptureResult success(String answer, RagGenerationUsage usage) {
            return new StreamCaptureResult(answer, usage, null, false);
        }

        private static StreamCaptureResult failure(Throwable error) {
            return new StreamCaptureResult(null, null, error, false);
        }

        private static StreamCaptureResult cancelled() {
            return new StreamCaptureResult(null, null, null, true);
        }
    }

    public static final class Builder {

        private IngestionPipeline ingestionPipeline;
        private RagService ragService;
        private IChatService chatService;
        private String defaultChatModel;
        private String defaultDataset;
        private String defaultEmbeddingModel;
        private String defaultSystemPrompt = DEFAULT_SYSTEM_PROMPT;
        private String defaultAbstentionMessage = DEFAULT_ABSTENTION_MESSAGE;
        private String defaultDisambiguationPromptTemplate = DEFAULT_DISAMBIGUATION_TEMPLATE;
        private boolean autoAbstainOnLowConfidence = true;
        private boolean autoDisambiguateEntities = true;
        private Float defaultConfidenceThreshold;
        private DocumentChunkStore documentChunkStore;
        private MediaAssetStore mediaAssetStore;
        private LexicalIndexStore lexicalIndexStore;
        private EntityAliasRegistry entityAliasRegistry;
        private TextRedactor textRedactor;

        private Builder() {
        }

        public Builder ingestionPipeline(IngestionPipeline ingestionPipeline) {
            this.ingestionPipeline = ingestionPipeline;
            return this;
        }

        public Builder ragService(RagService ragService) {
            this.ragService = ragService;
            return this;
        }

        public Builder chatService(IChatService chatService) {
            this.chatService = chatService;
            return this;
        }

        public Builder defaultChatModel(String defaultChatModel) {
            this.defaultChatModel = defaultChatModel;
            return this;
        }

        public Builder defaultDataset(String defaultDataset) {
            this.defaultDataset = defaultDataset;
            return this;
        }

        public Builder defaultEmbeddingModel(String defaultEmbeddingModel) {
            this.defaultEmbeddingModel = defaultEmbeddingModel;
            return this;
        }

        public Builder defaultSystemPrompt(String defaultSystemPrompt) {
            this.defaultSystemPrompt = defaultSystemPrompt;
            return this;
        }

        public Builder defaultAbstentionMessage(String defaultAbstentionMessage) {
            this.defaultAbstentionMessage = defaultAbstentionMessage;
            return this;
        }

        public Builder defaultDisambiguationPromptTemplate(String defaultDisambiguationPromptTemplate) {
            this.defaultDisambiguationPromptTemplate = defaultDisambiguationPromptTemplate;
            return this;
        }

        public Builder autoAbstainOnLowConfidence(boolean autoAbstainOnLowConfidence) {
            this.autoAbstainOnLowConfidence = autoAbstainOnLowConfidence;
            return this;
        }

        public Builder autoDisambiguateEntities(boolean autoDisambiguateEntities) {
            this.autoDisambiguateEntities = autoDisambiguateEntities;
            return this;
        }

        public Builder defaultConfidenceThreshold(Float defaultConfidenceThreshold) {
            this.defaultConfidenceThreshold = defaultConfidenceThreshold;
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

        public Builder lexicalIndexStore(LexicalIndexStore lexicalIndexStore) {
            this.lexicalIndexStore = lexicalIndexStore;
            return this;
        }

        public Builder entityAliasRegistry(EntityAliasRegistry entityAliasRegistry) {
            this.entityAliasRegistry = entityAliasRegistry;
            return this;
        }

        public Builder textRedactor(TextRedactor textRedactor) {
            this.textRedactor = textRedactor;
            return this;
        }

        public RagPipeline build() {
            return new RagPipeline(this);
        }
    }
}
