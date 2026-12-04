package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.memory.ChatMemoryItem;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.platform.openai.usage.Usage;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionPipeline;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionRequest;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.RecursiveTextChunker;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskRequest;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskResponse;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.rag.pipeline.RagStreamListener;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.vector.store.memory.InMemoryVectorStore;
import okhttp3.Request;
import okhttp3.sse.EventSource;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class RagPipelineTest {

    @Test
    public void ingestReindexDeleteAndPreviewChunksLifecycle() throws Exception {
        DeterministicEmbeddingService embeddingService = new DeterministicEmbeddingService();
        InMemoryVectorStore vectorStore = new InMemoryVectorStore();
        InMemoryLexicalIndexStore lexicalStore = new InMemoryLexicalIndexStore();
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();

        IngestionPipeline ingestionPipeline = IngestionPipeline.builder()
                .embeddingService(embeddingService)
                .vectorStore(vectorStore)
                .lexicalIndexStore(lexicalStore)
                .documentChunkStore(chunkStore)
                .defaultChunker(new RecursiveTextChunker(120, 0))
                .defaultEmbeddingModel("text-embedding-3-small")
                .build();

        DefaultRagService ragService = new DefaultRagService(
                new DenseRetriever(embeddingService, vectorStore, "text-embedding-3-small")
        );

        RagPipeline pipeline = RagPipeline.builder()
                .ingestionPipeline(ingestionPipeline)
                .ragService(ragService)
                .defaultDataset("enterprise-kb")
                .defaultEmbeddingModel("text-embedding-3-small")
                .documentChunkStore(chunkStore)
                .lexicalIndexStore(lexicalStore)
                .build();

        IngestionRequest previewReq = IngestionRequest.builder()
                .document(RagDocument.builder().documentId("doc-1").sourceName("xr-manual.md").build())
                .source(IngestionSource.text("XR-3000 Pro supports 240W fast charging and IP68 waterproof protection."))
                .build();

        List<RagChunk> preview = pipeline.previewChunks(previewReq);
        Assert.assertFalse(preview.isEmpty());
        Assert.assertEquals("previewChunks must not invoke embedding service", 0, embeddingService.callCount.get());
        Assert.assertTrue(chunkStore.listByDocument("enterprise-kb", "doc-1").isEmpty());

        IngestionResult ingested = pipeline.ingest(previewReq);
        Assert.assertTrue(ingested.getUpsertedCount() > 0);
        Assert.assertTrue(embeddingService.callCount.get() > 0);
        Assert.assertFalse(chunkStore.listByDocument("enterprise-kb", "doc-1").isEmpty());

        RagResult firstSearch = pipeline.search(RagQuery.builder().query("XR-3000 Pro 240W charging").topK(3).build());
        Assert.assertFalse(firstSearch.getHits().isEmpty());
        Assert.assertTrue(firstSearch.getContext().contains("240W"));

        IngestionRequest updatedReq = IngestionRequest.builder()
                .document(RagDocument.builder().documentId("doc-1").sourceName("xr-manual-v2.md").build())
                .source(IngestionSource.text("XR-3000 Pro V2 upgrades to 300W ultra charging."))
                .build();
        IngestionResult reindexed = pipeline.reindex(updatedReq);
        Assert.assertTrue(reindexed.getDeletedCount() > 0);
        Assert.assertEquals(1, chunkStore.listByDocument("enterprise-kb", "doc-1").size());

        RagResult secondSearch = pipeline.search(RagQuery.builder().query("XR-3000 Pro V2 300W").topK(3).build());
        Assert.assertFalse(secondSearch.getHits().isEmpty());
        Assert.assertTrue(secondSearch.getContext().contains("300W"));
        Assert.assertFalse(secondSearch.getContext().contains("240W"));

        boolean deleted = pipeline.deleteDocument("enterprise-kb", "doc-1");
        Assert.assertTrue(deleted);
        Assert.assertTrue(chunkStore.listByDocument("enterprise-kb", "doc-1").isEmpty());

        RagResult afterDelete = pipeline.search(RagQuery.builder().query("XR-3000 Pro 300W").topK(3).build());
        Assert.assertTrue(afterDelete.getHits().isEmpty());
    }

    @Test
    public void askResolvesUsedCitationsMediaRefsAndKeepsSystemPromptStaticForKvCache() throws Exception {
        RagMediaRef diagramRef = RagMediaRef.builder()
                .assetId("asset-fig-1")
                .kind("image")
                .url("/api/rag/assets/asset-fig-1")
                .caption("XR-3000 Pro Power Architecture")
                .build();

        final RagHit hit1 = RagHit.builder()
                .id("c-1")
                .documentId("doc-1")
                .sourceName("xr3000-pro.pdf")
                .pageNumber(Integer.valueOf(3))
                .score(Float.valueOf(0.95f))
                .content("XR-3000 Pro delivers 240W peak power output.")
                .mediaRefs(Collections.singletonList(diagramRef))
                .build();
        final RagHit hit2 = RagHit.builder()
                .id("c-2")
                .documentId("doc-2")
                .sourceName("warranty.pdf")
                .pageNumber(Integer.valueOf(1))
                .score(Float.valueOf(0.80f))
                .content("Standard warranty lasts 24 months.")
                .build();

        RagService ragService = new DefaultRagService(new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                if (query.getQuery().contains("warranty")) {
                    return Collections.singletonList(hit2);
                }
                return Arrays.asList(hit1, hit2);
            }
        });

        CapturingChatService chatService = new CapturingChatService(
                "According to the specification, XR-3000 Pro delivers 240W peak power [S1].",
                120L,
                25L
        );

        RagPipeline pipeline = RagPipeline.builder()
                .ragService(ragService)
                .chatService(chatService)
                .defaultChatModel("gpt-4o-mini")
                .build();

        RagAskResponse resp1 = pipeline.ask(RagAskRequest.builder()
                .query("What is XR-3000 Pro peak power?")
                .history(Collections.singletonList(ChatMemoryItem.user("Tell me about XR-3000 Pro.")))
                .build());

        RagAskResponse resp2 = pipeline.ask(RagAskRequest.builder()
                .query("How long is the warranty?")
                .build());

        Assert.assertFalse(resp1.isAbstained());
        Assert.assertFalse(resp1.isDisambiguationRequested());
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, resp1.getConfidenceStatus());
        Assert.assertEquals(2, resp1.getCitations().size());
        Assert.assertEquals(Collections.singletonList("S1"), resp1.getUsedCitationIds());
        Assert.assertEquals(1, resp1.getUsedCitations().size());
        Assert.assertEquals("S1", resp1.getUsedCitations().get(0).getCitationId());
        Assert.assertEquals(1, resp1.getMediaRefs().size());
        Assert.assertEquals("asset-fig-1", resp1.getMediaRefs().get(0).getAssetId());
        Assert.assertNotNull(resp1.getGenerationUsage());
        Assert.assertEquals(Long.valueOf(145L), resp1.getGenerationUsage().getTotalTokens());
        Assert.assertEquals(Collections.singletonList("S1"), resp1.getRagResult().getUsedCitationIds());

        // KV-cache verification: System prompt at index 0 must be 100% static across different queries,
        // and retrieved context must live strictly inside the User message.
        Assert.assertEquals(2, chatService.capturedRequests.size());
        ChatCompletion req1 = chatService.capturedRequests.get(0);
        ChatCompletion req2 = chatService.capturedRequests.get(1);

        ChatMessage sys1 = req1.getMessages().get(0);
        ChatMessage sys2 = req2.getMessages().get(0);
        Assert.assertEquals("system", sys1.getRole());
        Assert.assertEquals("system", sys2.getRole());
        Assert.assertEquals(sys1.getContent().getText(), sys2.getContent().getText());
        Assert.assertFalse(sys1.getContent().getText().contains("240W"));
        Assert.assertFalse(sys2.getContent().getText().contains("24 months"));

        ChatMessage user1 = req1.getMessages().get(req1.getMessages().size() - 1);
        ChatMessage user2 = req2.getMessages().get(req2.getMessages().size() - 1);
        Assert.assertEquals("user", user1.getRole());
        Assert.assertTrue(user1.getContent().getText().contains("240W peak power output"));
        Assert.assertTrue(user1.getContent().getText().contains("What is XR-3000 Pro peak power?"));
        Assert.assertTrue(user2.getContent().getText().contains("Standard warranty lasts 24 months."));
        Assert.assertNotNull(resp2.getAnswer());
    }

    @Test
    public void askAbstainsOnLowConfidenceWithoutCallingChatService() throws Exception {
        RagService emptyRagService = new DefaultRagService(new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.emptyList();
            }
        });
        CapturingChatService chatService = new CapturingChatService("Should never be called", 10L, 10L);

        RagPipeline pipeline = RagPipeline.builder()
                .ragService(emptyRagService)
                .chatService(chatService)
                .defaultChatModel("gpt-4o-mini")
                .autoAbstainOnLowConfidence(true)
                .build();

        RagAskResponse response = pipeline.ask(RagAskRequest.builder()
                .query("What is the Mars base budget?")
                .abstentionMessage("No verified evidence found for this question.")
                .build());

        Assert.assertTrue(response.isAbstained());
        Assert.assertFalse(response.isDisambiguationRequested());
        Assert.assertEquals(RagConfidenceStatus.LOW_CONFIDENCE, response.getConfidenceStatus());
        Assert.assertEquals("No verified evidence found for this question.", response.getAnswer());
        Assert.assertEquals(0, chatService.capturedRequests.size());
    }

    @Test
    public void askRequestsDisambiguationOnAmbiguousEntitiesWithoutCallingChatService() throws Exception {
        RagService ambiguousService = new DefaultRagService(new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Arrays.asList(
                        RagHit.builder()
                                .id("c-pro")
                                .documentId("doc-pro")
                                .entityLabel("XR-3000 Pro")
                                .score(Float.valueOf(0.92f))
                                .content("XR-3000 Pro max output is 240W.")
                                .build(),
                        RagHit.builder()
                                .id("c-s")
                                .documentId("doc-s")
                                .entityLabel("XR-3000S")
                                .score(Float.valueOf(0.89f))
                                .content("XR-3000S max output is 120W.")
                                .build()
                );
            }
        });
        CapturingChatService chatService = new CapturingChatService("Should never be called", 10L, 10L);

        RagPipeline pipeline = RagPipeline.builder()
                .ragService(ambiguousService)
                .chatService(chatService)
                .defaultChatModel("gpt-4o-mini")
                .autoDisambiguateEntities(true)
                .build();

        RagAskResponse response = pipeline.ask(RagAskRequest.builder()
                .query("What is the max output power?")
                .build());

        Assert.assertTrue(response.isDisambiguationRequested());
        Assert.assertFalse(response.isAbstained());
        Assert.assertEquals(RagConfidenceStatus.AMBIGUOUS_ENTITIES, response.getConfidenceStatus());
        Assert.assertEquals(Arrays.asList("XR-3000 Pro", "XR-3000S"), response.getCandidateEntities());
        Assert.assertTrue(response.getAnswer().contains("XR-3000 Pro"));
        Assert.assertTrue(response.getAnswer().contains("XR-3000S"));
        Assert.assertEquals(0, chatService.capturedRequests.size());
    }

    @Test
    public void askStreamEmitsStagesAndCitationsBeforeDeltasAndResolvesUsedCitations() {
        RagService ragService = new DefaultRagService(new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.singletonList(RagHit.builder()
                        .id("c-1")
                        .documentId("doc-1")
                        .sourceName("manual.pdf")
                        .score(Float.valueOf(0.91f))
                        .content("Battery capacity is 5000mAh.")
                        .build());
            }
        });

        StreamingMockChatService chatService = new StreamingMockChatService(
                Arrays.asList("Battery capacity ", "is 5000mAh ", "[S1].")
        );

        RagPipeline pipeline = RagPipeline.builder()
                .ragService(ragService)
                .chatService(chatService)
                .defaultChatModel("gpt-4o-mini")
                .build();

        final List<String> timeline = new ArrayList<String>();
        final StringBuilder streamed = new StringBuilder();
        final AtomicReference<RagAskResponse> completed = new AtomicReference<RagAskResponse>();
        final AtomicReference<Throwable> errorRef = new AtomicReference<Throwable>();

        pipeline.askStream(RagAskRequest.builder().query("What is the battery capacity?").build(), new RagStreamListener() {
            @Override
            public void onStage(String stage, long elapsedMs, int hitCount) {
                timeline.add("stage:" + stage);
            }

            @Override
            public void onCitations(List<RagCitation> citations,
                                    List<RagMediaRef> mediaRefs,
                                    RagConfidenceStatus status,
                                    List<String> candidateEntities) {
                timeline.add("citations:" + citations.size() + ":" + status.name());
            }

            @Override
            public void onDelta(String delta) {
                timeline.add("delta:" + delta);
                streamed.append(delta);
            }

            @Override
            public void onComplete(RagAskResponse response) {
                timeline.add("complete");
                completed.set(response);
            }

            @Override
            public void onError(Throwable error) {
                errorRef.set(error);
            }
        });

        Assert.assertNull(errorRef.get());
        Assert.assertNotNull(completed.get());
        Assert.assertEquals("Battery capacity is 5000mAh [S1].", streamed.toString());
        Assert.assertEquals(Collections.singletonList("S1"), completed.get().getUsedCitationIds());
        Assert.assertEquals(1, completed.get().getUsedCitations().size());

        int citationsIdx = -1;
        int firstDeltaIdx = -1;
        int completeIdx = -1;
        for (int i = 0; i < timeline.size(); i++) {
            String event = timeline.get(i);
            if (event.startsWith("citations:") && citationsIdx < 0) {
                citationsIdx = i;
            }
            if (event.startsWith("delta:") && firstDeltaIdx < 0) {
                firstDeltaIdx = i;
            }
            if ("complete".equals(event)) {
                completeIdx = i;
            }
        }
        Assert.assertTrue("Expected stage events before citations: " + timeline, citationsIdx > 0);
        Assert.assertTrue("Citations must be emitted strictly BEFORE answer deltas: " + timeline,
                citationsIdx < firstDeltaIdx);
        Assert.assertTrue("Complete must follow deltas: " + timeline, firstDeltaIdx < completeIdx);
    }

    @Test
    public void askStreamFallsBackCleanlyToBlockingChatCompletion() {
        RagService ragService = new DefaultRagService(new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.singletonList(RagHit.builder()
                        .id("c-1")
                        .documentId("doc-1")
                        .score(Float.valueOf(0.9f))
                        .content("Fallback content works.")
                        .build());
            }
        });
        IChatService blockingOnly = new CapturingChatService("Blocking answer [S1].", 50L, 15L) {
            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException("Streaming not supported");
            }
        };

        RagPipeline pipeline = RagPipeline.builder()
                .ragService(ragService)
                .chatService(blockingOnly)
                .defaultChatModel("gpt-4o-mini")
                .build();

        final StringBuilder deltas = new StringBuilder();
        final AtomicReference<RagAskResponse> completed = new AtomicReference<RagAskResponse>();
        pipeline.askStream(RagAskRequest.builder().query("Does fallback work?").build(), new RagStreamListener() {
            @Override
            public void onDelta(String delta) {
                deltas.append(delta);
            }

            @Override
            public void onComplete(RagAskResponse response) {
                completed.set(response);
            }
        });

        Assert.assertNotNull(completed.get());
        Assert.assertEquals("Blocking answer [S1].", deltas.toString());
        Assert.assertEquals(Collections.singletonList("S1"), completed.get().getUsedCitationIds());
    }

    @Test
    public void askStreamEmitsLiveStageStartedAndFinishedInOrderWithDefaultRagService() {
        final List<String> timeline = new ArrayList<String>();
        final AtomicReference<Runnable> cancelHandleRef = new AtomicReference<Runnable>();
        final AtomicBoolean handleBoundBeforeRetrieve = new AtomicBoolean(false);

        RagService ragService = new DefaultRagService(new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                handleBoundBeforeRetrieve.set(cancelHandleRef.get() != null);
                timeline.add("exec:retrieve");
                return Collections.singletonList(RagHit.builder()
                        .id("c-1")
                        .documentId("doc-1")
                        .sourceName("manual.pdf")
                        .score(Float.valueOf(0.95f))
                        .content("Live stage streaming works.")
                        .build());
            }
        });

        StreamingMockChatService chatService = new StreamingMockChatService(
                Arrays.asList("Live ", "answer [S1].")
        );

        RagPipeline pipeline = RagPipeline.builder()
                .ragService(ragService)
                .chatService(chatService)
                .defaultChatModel("gpt-4o-mini")
                .build();

        RagAskResponse response = pipeline.askStream(
                RagAskRequest.builder().query("How does live stage streaming work?").build(),
                new RagStreamListener() {
                    @Override
                    public void onCancelHandle(Runnable cancelHandle) {
                        cancelHandleRef.set(cancelHandle);
                        timeline.add("cancelHandle");
                    }

                    @Override
                    public void onStageStarted(String stage) {
                        timeline.add("start:" + stage);
                    }

                    @Override
                    public void onStage(String stage, long elapsedMs, int hitCount) {
                        timeline.add("finish:" + stage);
                    }

                    @Override
                    public void onCitations(List<RagCitation> citations,
                                            List<RagMediaRef> mediaRefs,
                                            RagConfidenceStatus status,
                                            List<String> candidateEntities) {
                        timeline.add("citations");
                    }

                    @Override
                    public void onDelta(String delta) {
                        timeline.add("delta:" + delta);
                    }

                    @Override
                    public void onComplete(RagAskResponse resp) {
                        timeline.add("complete");
                    }
                }
        );

        Assert.assertNotNull(response);
        Assert.assertTrue("Cancel handle must be provided before retrieval begins", handleBoundBeforeRetrieve.get());
        Assert.assertEquals(
                Arrays.asList(
                        "cancelHandle",
                        "start:retrieve",
                        "exec:retrieve",
                        "finish:retrieve",
                        "start:rerank",
                        "finish:rerank",
                        "start:assemble",
                        "finish:assemble",
                        "citations",
                        "start:generation",
                        "delta:Live ",
                        "delta:answer [S1].",
                        "finish:generation",
                        "complete"
                ),
                timeline
        );
    }

    @Test
    public void askStreamCancelHandleCancelsUpstreamSseListenerStopsDeltasAndSkipsFallback() {
        RagService ragService = new DefaultRagService(new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.singletonList(RagHit.builder()
                        .id("c-1")
                        .documentId("doc-1")
                        .score(Float.valueOf(0.92f))
                        .content("Cancellable streaming response.")
                        .build());
            }
        });

        final AtomicInteger blockingCalls = new AtomicInteger(0);
        final AtomicBoolean eventSourceCancelled = new AtomicBoolean(false);
        final AtomicReference<SseListener> capturedSseListener = new AtomicReference<SseListener>();

        IChatService cancellableChat = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
                blockingCalls.incrementAndGet();
                throw new AssertionError("Blocking fallback must not be called after cancellation");
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
                return chatCompletion(null, null, chatCompletion);
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
                capturedSseListener.set(listener);
                EventSource dummySource = new EventSource() {
                    @Override
                    public Request request() {
                        return new Request.Builder().url("http://localhost/mock").build();
                    }

                    @Override
                    public void cancel() {
                        eventSourceCancelled.set(true);
                    }
                };
                String[] chunks = new String[]{"chunk-1 ", "chunk-2 ", "chunk-3"};
                for (String chunk : chunks) {
                    String json = "{\"id\":\"chunk\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\""
                            + chunk + "\"}}]}";
                    listener.onEvent(dummySource, null, null, json);
                }
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
                chatCompletionStream(null, null, chatCompletion, listener);
            }
        };

        RagPipeline pipeline = RagPipeline.builder()
                .ragService(ragService)
                .chatService(cancellableChat)
                .defaultChatModel("gpt-4o-mini")
                .build();

        final AtomicReference<Runnable> cancelHandleRef = new AtomicReference<Runnable>();
        final List<String> receivedDeltas = new ArrayList<String>();
        final AtomicBoolean completedCalled = new AtomicBoolean(false);
        final AtomicBoolean errorCalled = new AtomicBoolean(false);
        final List<String> finishedStages = new ArrayList<String>();

        RagAskResponse result = pipeline.askStream(
                RagAskRequest.builder().query("Test cancellation").build(),
                new RagStreamListener() {
                    @Override
                    public void onCancelHandle(Runnable cancelHandle) {
                        cancelHandleRef.set(cancelHandle);
                    }

                    @Override
                    public void onStage(String stage, long elapsedMs, int hitCount) {
                        finishedStages.add(stage);
                    }

                    @Override
                    public void onDelta(String delta) {
                        receivedDeltas.add(delta);
                        // Cancel upstream stream immediately upon receiving the first delta.
                        cancelHandleRef.get().run();
                    }

                    @Override
                    public void onComplete(RagAskResponse response) {
                        completedCalled.set(true);
                    }

                    @Override
                    public void onError(Throwable error) {
                        errorCalled.set(true);
                    }
                }
        );

        Assert.assertNull(result);
        Assert.assertNotNull(capturedSseListener.get());
        Assert.assertTrue("Upstream SseListener must have cancelRequested=true", capturedSseListener.get().isCancelRequested());
        Assert.assertTrue("Underlying EventSource.cancel() must be invoked", eventSourceCancelled.get());
        Assert.assertEquals("No further deltas must be emitted after cancellation", Collections.singletonList("chunk-1 "), receivedDeltas);
        Assert.assertEquals("Blocking fallback must be skipped on cancellation", 0, blockingCalls.get());
        Assert.assertFalse("onComplete must not be emitted after cancellation", completedCalled.get());
        Assert.assertFalse("onError must not be emitted after cancellation", errorCalled.get());
        Assert.assertFalse("generation stage must not finish after cancellation", finishedStages.contains("generation"));
    }

    @Test
    public void askStreamCancelDuringRetrievalSkipsChatServiceAndFallbackStagesForCustomRagService() {
        final AtomicInteger chatCalls = new AtomicInteger(0);
        final AtomicReference<Runnable> cancelHandleRef = new AtomicReference<Runnable>();

        RagService customRagService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                if ("cancel-me".equals(query.getQuery())) {
                    cancelHandleRef.get().run();
                }
                return RagResult.builder()
                        .query(query.getQuery())
                        .hits(Collections.singletonList(RagHit.builder()
                                .id("c-1")
                                .documentId("doc-1")
                                .score(Float.valueOf(0.9f))
                                .content("Custom service hit.")
                                .build()))
                        .context("[S1] Custom service hit.")
                        .citations(Collections.singletonList(RagCitation.builder()
                                .citationId("S1")
                                .documentId("doc-1")
                                .chunkId("c-1")
                                .snippet("Custom service hit.")
                                .build()))
                        .build();
            }
        };

        IChatService countingChat = new CapturingChatService("Custom answer [S1].", 10L, 5L) {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
                chatCalls.incrementAndGet();
                return super.chatCompletion(baseUrl, apiKey, chatCompletion);
            }
        };

        RagPipeline pipeline = RagPipeline.builder()
                .ragService(customRagService)
                .chatService(countingChat)
                .defaultChatModel("gpt-4o-mini")
                .build();

        // 1. Cancelled during retrieval: chatService must never be invoked.
        RagAskResponse cancelledResp = pipeline.askStream(
                RagAskRequest.builder().query("cancel-me").build(),
                new RagStreamListener() {
                    @Override
                    public void onCancelHandle(Runnable cancelHandle) {
                        cancelHandleRef.set(cancelHandle);
                    }
                }
        );
        Assert.assertNull(cancelledResp);
        Assert.assertEquals(0, chatCalls.get());

        // 2. Non-cancelled custom RagService (does not invoke RagStageListener): fallback search stage still emitted.
        final List<String> stages = new ArrayList<String>();
        RagAskResponse normalResp = pipeline.askStream(
                RagAskRequest.builder().query("normal").build(),
                new RagStreamListener() {
                    @Override
                    public void onStage(String stage, long elapsedMs, int hitCount) {
                        stages.add(stage);
                    }
                }
        );
        Assert.assertNotNull(normalResp);
        Assert.assertEquals(1, chatCalls.get());
        Assert.assertEquals(Arrays.asList("search", "generation"), stages);
    }

    @Test
    public void ragExtensionExposesRagPipelineServiceKey() {
        RagService customService = new DefaultRagService(new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.emptyList();
            }
        });
        RagPipeline customPipeline = RagPipeline.builder()
                .ragService(customService)
                .defaultDataset("ext-kb")
                .build();

        ExtensionRegistry registry = ExtensionRegistry.of(new RagExtension(customPipeline, new InMemoryVectorStore()))
                .enable(RagExtension.EXTENSION_ID);
        Assert.assertSame(customPipeline, registry.service(RagExtension.RAG_PIPELINE_KEY));
        Assert.assertSame(customService, registry.service(RagExtension.RAG_SERVICE_KEY));
        registry.close();
    }

    @Test
    public void askAndSearchRedactPiiInConversationHistoryBeforeQueryPlannerAndChatService() throws Exception {
        final AtomicReference<RagQuery> capturedSearchQuery = new AtomicReference<RagQuery>();
        RagService capturingRagService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                capturedSearchQuery.set(query);
                return RagResult.builder()
                        .query(query.getQuery())
                        .context("[S1] Policy context.")
                        .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                        .hits(Collections.singletonList(RagHit.builder()
                                .id("c-1").documentId("d-1").score(Float.valueOf(0.95f))
                                .content("Policy context.").build()))
                        .citations(Collections.singletonList(RagCitation.builder()
                                .citationId("S1").documentId("d-1").chunkId("c-1").snippet("Policy context.").build()))
                        .build();
            }
        };
        CapturingChatService chatService = new CapturingChatService("Confirmed [S1].", 20L, 5L);

        RagPipeline pipeline = RagPipeline.builder()
                .ragService(capturingRagService)
                .chatService(chatService)
                .defaultChatModel("gpt-4o-mini")
                .textRedactor(TextRedactor.standardPii())
                .build();

        List<ChatMemoryItem> history = Arrays.asList(
                ChatMemoryItem.user("Earlier I shared my email ceo@secret.com and key sk-1234567890abcdef123456"),
                ChatMemoryItem.assistant("Got it, saved for ceo@secret.com.")
        );
        pipeline.ask(RagAskRequest.builder()
                .query("What is the retention policy for ops@secret.com?")
                .history(history)
                .build());

        // 1. History forwarded to RagService (query planner) MUST be redacted
        Assert.assertNotNull(capturedSearchQuery.get());
        Assert.assertEquals(2, capturedSearchQuery.get().getHistory().size());
        for (ChatMemoryItem item : capturedSearchQuery.get().getHistory()) {
            Assert.assertFalse("PII email leaked to query planner history", item.getText().contains("ceo@secret.com"));
            Assert.assertFalse("API key leaked to query planner history", item.getText().contains("sk-1234567890abcdef123456"));
            Assert.assertTrue(item.getText().contains("[REDACTED_EMAIL]"));
        }

        // 2. History forwarded to ChatService MUST also be redacted
        Assert.assertEquals(1, chatService.capturedRequests.size());
        List<ChatMessage> sentMessages = chatService.capturedRequests.get(0).getMessages();
        Assert.assertEquals(4, sentMessages.size()); // system + 2 history + grounded user
        String histUser = sentMessages.get(1).getContent().getText();
        String histAssistant = sentMessages.get(2).getContent().getText();
        Assert.assertFalse("PII email leaked to chat history", histUser.contains("ceo@secret.com"));
        Assert.assertFalse("API key leaked to chat history", histUser.contains("sk-1234567890abcdef123456"));
        Assert.assertTrue(histUser.contains("[REDACTED_EMAIL]") && histUser.contains("[REDACTED_KEY]"));
        Assert.assertFalse("Assistant history email leaked", histAssistant.contains("ceo@secret.com"));
        Assert.assertTrue(histAssistant.contains("[REDACTED_EMAIL]"));
    }

    private static final class DeterministicEmbeddingService implements IEmbeddingService {
        private final AtomicInteger callCount = new AtomicInteger(0);

        @Override
        public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
            callCount.incrementAndGet();
            Object input = embeddingReq.getInput();
            List<String> texts = new ArrayList<String>();
            if (input instanceof List) {
                for (Object item : (List<?>) input) {
                    texts.add(String.valueOf(item));
                }
            } else if (input != null) {
                texts.add(String.valueOf(input));
            }
            List<EmbeddingObject> data = new ArrayList<EmbeddingObject>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                EmbeddingObject obj = new EmbeddingObject();
                obj.setIndex(Integer.valueOf(i));
                obj.setEmbedding(encode(texts.get(i)));
                data.add(obj);
            }
            EmbeddingResponse response = new EmbeddingResponse();
            response.setData(data);
            return response;
        }

        @Override
        public EmbeddingResponse embedding(Embedding embeddingReq) {
            return embedding(null, null, embeddingReq);
        }

        private List<Float> encode(String text) {
            String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
            float f0 = lower.contains("xr-3000") ? 1.0f : 0.1f;
            float f1 = lower.contains("240w") ? 1.0f : 0.0f;
            float f2 = lower.contains("300w") ? 1.0f : 0.0f;
            float f3 = lower.contains("charging") ? 1.0f : 0.1f;
            return Arrays.asList(Float.valueOf(f0), Float.valueOf(f1), Float.valueOf(f2), Float.valueOf(f3));
        }
    }

    private static class CapturingChatService implements IChatService {
        private final String fixedReply;
        private final long promptTokens;
        private final long completionTokens;
        private final List<ChatCompletion> capturedRequests = new ArrayList<ChatCompletion>();

        private CapturingChatService(String fixedReply, long promptTokens, long completionTokens) {
            this.fixedReply = fixedReply;
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
        }

        @Override
        public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
            capturedRequests.add(chatCompletion);
            Choice choice = new Choice();
            choice.setIndex(Integer.valueOf(0));
            choice.setMessage(ChatMessage.withAssistant(fixedReply));
            choice.setFinishReason("stop");
            ChatCompletionResponse response = new ChatCompletionResponse();
            response.setModel(chatCompletion.getModel());
            response.setChoices(Collections.singletonList(choice));
            response.setUsage(new Usage(promptTokens, completionTokens, promptTokens + completionTokens));
            return response;
        }

        @Override
        public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
            return chatCompletion(null, null, chatCompletion);
        }

        @Override
        public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
            throw new UnsupportedOperationException("Not implemented");
        }

        @Override
        public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
            chatCompletionStream(null, null, chatCompletion, listener);
        }
    }

    private static final class StreamingMockChatService implements IChatService {
        private final List<String> chunks;

        private StreamingMockChatService(List<String> chunks) {
            this.chunks = chunks;
        }

        @Override
        public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
            throw new UnsupportedOperationException("Expected stream call");
        }

        @Override
        public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
            return chatCompletion(null, null, chatCompletion);
        }

        @Override
        public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
            EventSource dummySource = new EventSource() {
                @Override
                public Request request() {
                    return new Request.Builder().url("http://localhost/mock").build();
                }

                @Override
                public void cancel() {
                }
            };
            for (String chunk : chunks) {
                String json = "{\"id\":\"chunk\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\""
                        + escapeJson(chunk) + "\"}}]}";
                listener.onEvent(dummySource, null, null, json);
            }
            listener.onEvent(dummySource, null, null,
                    "{\"id\":\"chunk\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"prompt_tokens\":40,\"completion_tokens\":10,\"total_tokens\":50}}");
            listener.onEvent(dummySource, null, null, "[DONE]");
            listener.onClosed(dummySource);
        }

        @Override
        public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
            chatCompletionStream(null, null, chatCompletion, listener);
        }

        private static String escapeJson(String value) {
            return value.replace("\\", "\\\\").replace("\"", "\\\"");
        }
    }
}
