package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.DefaultRagService;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.LexicalIndexStore;
import io.github.lnyocly.ai4j.rag.LocalFileLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.Retriever;
import io.github.lnyocly.ai4j.rag.ingestion.DocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionPipeline;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionRequest;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocument;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAssetStore;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskRequest;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.vector.store.LocalFileVectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.memory.InMemoryVectorStore;
import io.github.lnyocly.ai4j.web.rag.RagAguiAdapter;
import io.github.lnyocly.ai4j.web.spring.AiWebStreamOptions;
import io.github.lnyocly.ai4j.web.sse.AiSseSink;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class RagWave2AutoConfigurationTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AiConfigAutoConfiguration.class, RagAutoConfiguration.class));

    @Test
    public void localFileStorageModeBootsCleanlyAndPersistsAcrossPipeline() throws Exception {
        final Path storageRoot = temporaryFolder.newFolder("rag-local-root").toPath();

        contextRunner
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withPropertyValues(
                        "ai.rag.default-dataset=local_kb",
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat",
                        "ai.rag.storage.mode=local-file",
                        "ai.rag.storage.local-root-dir=" + storageRoot.toAbsolutePath().toString()
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());

                    VectorStore vectorStore = context.getBean(VectorStore.class);
                    LexicalIndexStore lexicalStore = context.getBean(LexicalIndexStore.class);
                    DocumentChunkStore chunkStore = context.getBean(DocumentChunkStore.class);
                    MediaAssetStore mediaAssetStore = context.getBean(MediaAssetStore.class);
                    RagPipeline pipeline = context.getBean(RagPipeline.class);
                    RagService ragService = context.getBean(RagService.class);

                    Assert.assertTrue("Expected LocalFileVectorStore", vectorStore instanceof LocalFileVectorStore);
                    Assert.assertTrue("Expected LocalFileLexicalIndexStore", lexicalStore instanceof LocalFileLexicalIndexStore);
                    Assert.assertTrue("Expected LocalFileDocumentChunkStore", chunkStore instanceof LocalFileDocumentChunkStore);
                    Assert.assertTrue("Expected LocalFileMediaAssetStore", mediaAssetStore instanceof LocalFileMediaAssetStore);
                    Assert.assertNotNull(pipeline);
                    Assert.assertNotNull(ragService);

                    IngestionResult ingestResult = pipeline.ingest(IngestionRequest.builder()
                            .dataset("local_kb")
                            .document(RagDocument.builder()
                                    .documentId("docs/refund-policy.md")
                                    .sourceName("refund-policy.md")
                                    .title("Refund Policy")
                                    .build())
                            .source(IngestionSource.text("Enterprise customers can request a refund within 30 days."))
                            .build());
                    Assert.assertTrue(ingestResult.getUpsertedCount() > 0);
                    Assert.assertFalse(ingestResult.getChunks().isEmpty());
                    Assert.assertTrue(Files.isDirectory(storageRoot.resolve("vectors")));
                    Assert.assertTrue(Files.isDirectory(storageRoot.resolve("lexical")));
                    Assert.assertTrue(Files.isDirectory(storageRoot.resolve("chunks")));

                    RagResult searchResult = pipeline.search(RagQuery.builder()
                            .dataset("local_kb")
                            .query("refund within 30 days")
                            .topK(3)
                            .build());
                    Assert.assertFalse(searchResult.getHits().isEmpty());
                    Assert.assertTrue(searchResult.getContext().contains("30 days"));
                });
    }

    @Test
    public void askAguiPopulatesHitCountAndIngestStreamEmitsSingleRunErrorOnFailure() throws Exception {
        final AtomicInteger capturedHitCount = new AtomicInteger(-1);
        final List<String> emittedRunErrors = new CopyOnWriteArrayList<String>();
        final CountDownLatch askFinished = new CountDownLatch(1);

        RagAguiAdapter spyingAdapter = new RagAguiAdapter() {
            @Override
            public void emitRagResultBeforeAnswer(AiSseSink sink, RagResult result, Integer hitCountOverride) throws IOException {
                if (hitCountOverride != null) {
                    capturedHitCount.set(hitCountOverride.intValue());
                }
                super.emitRagResultBeforeAnswer(sink, result, hitCountOverride);
            }

            @Override
            public void emitRunFinished(AiSseSink sink, String threadId, String runId, Object result) throws IOException {
                super.emitRunFinished(sink, threadId, runId, result);
                askFinished.countDown();
            }

            @Override
            public void emitRunError(AiSseSink sink, String message, String code) throws IOException {
                emittedRunErrors.add(code + ":" + message);
                super.emitRunError(sink, message, code);
            }
        };

        Retriever fourHitRetriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Arrays.asList(
                        RagHit.builder().id("h1").sourceName("guide.md").score(0.95f).content("SLA is 99.95%").build(),
                        RagHit.builder().id("h2").sourceName("guide.md").score(0.90f).content("24/7 support").build(),
                        RagHit.builder().id("h3").sourceName("guide.md").score(0.85f).content("Response in 15m").build(),
                        RagHit.builder().id("h4").sourceName("guide.md").score(0.80f).content("Credits on outage").build());
            }
        };
        IngestionPipeline failingIngestion = IngestionPipeline.builder()
                .embeddingService(new FakeEmbeddingService())
                .vectorStore(new InMemoryVectorStore())
                .documentLoaders(Collections.<DocumentLoader>singletonList(new DocumentLoader() {
                    @Override
                    public boolean supports(IngestionSource source) {
                        return true;
                    }

                    @Override
                    public LoadedDocument load(IngestionSource source) throws Exception {
                        throw new IOException("Corrupted document");
                    }
                }))
                .build();

        RagPipeline realPipeline = RagPipeline.builder()
                .ragService(new DefaultRagService(fourHitRetriever))
                .ingestionPipeline(failingIngestion)
                .chatService(new FakeChatService())
                .defaultChatModel("fake-chat")
                .defaultDataset("default")
                .defaultEmbeddingModel("fake-embed")
                .build();

        Executor directExecutor = new Executor() {
            @Override
            public void execute(Runnable command) {
                command.run();
            }
        };

        RagProperties properties = new RagProperties();
        RagRestController controller = new RagRestController(
                realPipeline,
                properties,
                null,
                spyingAdapter,
                AiWebStreamOptions.builder().timeoutMs(5000L).build(),
                null,
                null,
                directExecutor);

        SseEmitter askEmitter = controller.askAgui(RagAskRequest.builder().query("What is SLA?").build());
        Assert.assertNotNull(askEmitter);
        Assert.assertTrue(askFinished.await(5, TimeUnit.SECONDS));
        Assert.assertEquals("askAgui must pass real retrieval hitCount into emitRagResultBeforeAnswer",
                4, capturedHitCount.get());

        RagRestController.IngestPayload payload = new RagRestController.IngestPayload();
        payload.setDataset("default");
        payload.setDocumentId("bad-doc");
        payload.setContent("broken");
        SseEmitter ingestEmitter = controller.ingestStream(payload);
        Assert.assertNotNull(ingestEmitter);
        Assert.assertEquals("ingestStream must emit only ONE RUN_ERROR when FAILED progress already fired",
                1, emittedRunErrors.size());
        Assert.assertTrue(emittedRunErrors.get(0).contains("Corrupted document"));
    }

    private static final class FakeEmbeddingService implements IEmbeddingService {
        @Override
        public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
            return embedding(embeddingReq);
        }

        @Override
        public EmbeddingResponse embedding(Embedding embeddingReq) {
            return EmbeddingResponse.builder()
                    .object("list")
                    .model(embeddingReq.getModel())
                    .data(Collections.singletonList(EmbeddingObject.builder()
                            .index(0)
                            .embedding(Arrays.asList(0.6f, 0.8f))
                            .object("embedding")
                            .build()))
                    .build();
        }
    }

    private static final class FakeChatService implements IChatService {
        @Override
        public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion req) {
            return chatCompletion(req);
        }

        @Override
        public ChatCompletionResponse chatCompletion(ChatCompletion req) {
            ChatCompletionResponse resp = new ChatCompletionResponse();
            Choice choice = new Choice();
            choice.setMessage(ChatMessage.withAssistant("Refunds are allowed within 30 days [S1]."));
            resp.setChoices(Collections.singletonList(choice));
            return resp;
        }

        @Override
        public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion req, SseListener l) {
            chatCompletionStream(req, l);
        }

        @Override
        public void chatCompletionStream(ChatCompletion req, SseListener l) {
            l.onEvent(null, null, null, "{\"choices\":[{\"delta\":{\"content\":\"SLA is 99.95% [S1].\"}}]}");
            l.onEvent(null, null, null, "[DONE]");
            l.onClosed(null);
        }
    }
}
