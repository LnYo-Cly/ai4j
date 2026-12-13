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

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class RagExtendedAutoConfigurationTest {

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

    @Test
    public void cloudMinerUAutoModeUsesV4WhenApiKeyConfiguredAndSkipsPlainText() throws Exception {
        final AtomicInteger v4BatchHits = new AtomicInteger(0);
        final AtomicReference<String> authHeader = new AtomicReference<String>();
        final byte[] zipPayload = buildMinerUZip(
                "# V4 Parsed PDF\n\nMinerU v4 parsed table content.",
                "[{\"type\":\"text\",\"text\":\"MinerU v4 parsed table content.\",\"page_idx\":0,\"bbox\":[100,200,900,400]}]");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final int port = server.getAddress().getPort();
        final String base = "http://127.0.0.1:" + port;
        server.createContext("/api/v4/file-urls/batch", exchange -> {
            v4BatchHits.incrementAndGet();
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            writeHttpResponse(exchange, 200, "application/json",
                    ("{\"code\":0,\"data\":{\"batch_id\":\"b-v4\",\"file_urls\":[\""
                            + base + "/oss/sample.pdf\"]},\"msg\":\"ok\"}").getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/oss/sample.pdf", exchange -> {
            writeHttpResponse(exchange, 200, "application/octet-stream", new byte[0]);
        });
        server.createContext("/api/v4/extract-results/batch/b-v4", exchange -> {
            writeHttpResponse(exchange, 200, "application/json",
                    ("{\"code\":0,\"data\":{\"batch_id\":\"b-v4\",\"extract_result\":["
                            + "{\"file_name\":\"sample.pdf\",\"state\":\"done\",\"full_zip_url\":\""
                            + base + "/result.zip\"}]},\"msg\":\"ok\"}").getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/result.zip", exchange -> {
            writeHttpResponse(exchange, 200, "application/zip", zipPayload);
        });
        server.start();
        try {
            final Path pdfFile = temporaryFolder.newFile("sample.pdf").toPath();
            Files.write(pdfFile, "%PDF-1.4\nplaceholder\n".getBytes(StandardCharsets.UTF_8));
            final Path txtFile = temporaryFolder.newFile("notes.txt").toPath();
            Files.write(txtFile, "Plain local text stays on TextDocumentLoader.".getBytes(StandardCharsets.UTF_8));

            contextRunner
                    .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                    .withBean(IChatService.class, FakeChatService::new)
                    .withBean(VectorStore.class, InMemoryVectorStore::new)
                    .withPropertyValues(
                            "ai.rag.default-dataset=mineru_kb",
                            "ai.rag.embedding-model=fake-embed",
                            "ai.rag.chat-model=fake-chat",
                            "ai.mineru.api-key=test-v4-key",
                            "ai.mineru.base-url=" + base + "/api/v4",
                            "ai.mineru.poll-interval-ms=10"
                    )
                    .run(context -> {
                        Assert.assertNull(context.getStartupFailure());
                        IngestionPipeline pipeline = context.getBean(IngestionPipeline.class);

                        IngestionResult pdfResult = pipeline.ingest(IngestionRequest.builder()
                                .dataset("mineru_kb")
                                .embeddingModel("fake-embed")
                                .document(RagDocument.builder().documentId("sample.pdf").sourceName("sample.pdf").build())
                                .source(IngestionSource.file(pdfFile.toFile()))
                                .build());
                        Assert.assertEquals(1, v4BatchHits.get());
                        Assert.assertEquals("Bearer test-v4-key", authHeader.get());
                        Assert.assertFalse(pdfResult.getChunks().isEmpty());
                        Assert.assertTrue(pdfResult.getChunks().get(0).getContent().contains("MinerU v4 parsed table content."));

                        IngestionResult txtResult = pipeline.ingest(IngestionRequest.builder()
                                .dataset("mineru_kb")
                                .embeddingModel("fake-embed")
                                .document(RagDocument.builder().documentId("notes.txt").sourceName("notes.txt").build())
                                .source(IngestionSource.file(txtFile.toFile()))
                                .build());
                        Assert.assertEquals("Plain .txt must NOT be routed through MinerU", 1, v4BatchHits.get());
                        Assert.assertTrue(txtResult.getChunks().get(0).getContent().contains("Plain local text"));
                    });
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void cloudMinerULiteModeUsesTokenFreePathWithoutAuthorizationHeader() throws Exception {
        final AtomicInteger liteHits = new AtomicInteger(0);
        final AtomicInteger v4Hits = new AtomicInteger(0);
        final AtomicReference<String> liteAuthHeader = new AtomicReference<String>("unset");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final int port = server.getAddress().getPort();
        final String base = "http://127.0.0.1:" + port;
        server.createContext("/api/v4/", exchange -> {
            v4Hits.incrementAndGet();
            writeHttpResponse(exchange, 500, "application/json", "{\"code\":-1}".getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/api/v1/agent/parse/file", exchange -> {
            liteHits.incrementAndGet();
            liteAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            writeHttpResponse(exchange, 200, "application/json",
                    ("{\"code\":0,\"data\":{\"task_id\":\"lt-1\",\"file_url\":\""
                            + base + "/oss/lite.pdf\"},\"msg\":\"ok\"}").getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/oss/lite.pdf", exchange -> {
            writeHttpResponse(exchange, 200, "application/octet-stream", new byte[0]);
        });
        server.createContext("/api/v1/agent/parse/lt-1", exchange -> {
            writeHttpResponse(exchange, 200, "application/json",
                    ("{\"code\":0,\"data\":{\"task_id\":\"lt-1\",\"state\":\"done\",\"markdown_url\":\""
                            + base + "/md/lite.md\"},\"msg\":\"ok\"}").getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/md/lite.md", exchange -> {
            writeHttpResponse(exchange, 200, "text/markdown",
                    "# Lite Parsed PDF\n\nToken-free lite markdown.".getBytes(StandardCharsets.UTF_8));
        });
        server.start();
        try {
            final Path pdfFile = temporaryFolder.newFile("lite.pdf").toPath();
            Files.write(pdfFile, "%PDF-1.4\nlite-placeholder\n".getBytes(StandardCharsets.UTF_8));

            contextRunner
                    .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                    .withBean(IChatService.class, FakeChatService::new)
                    .withBean(VectorStore.class, InMemoryVectorStore::new)
                    .withPropertyValues(
                            "ai.rag.default-dataset=mineru_lite_kb",
                            "ai.rag.embedding-model=fake-embed",
                            "ai.rag.chat-model=fake-chat",
                            "ai.rag.mineru.mode=lite",
                            "ai.mineru.api-key=ignored-in-lite-mode",
                            "ai.mineru.base-url=" + base + "/api/v4",
                            "ai.mineru.lite-base-url=" + base + "/api/v1/agent",
                            "ai.mineru.poll-interval-ms=10"
                    )
                    .run(context -> {
                        Assert.assertNull(context.getStartupFailure());
                        IngestionPipeline pipeline = context.getBean(IngestionPipeline.class);

                        IngestionResult result = pipeline.ingest(IngestionRequest.builder()
                                .dataset("mineru_lite_kb")
                                .embeddingModel("fake-embed")
                                .document(RagDocument.builder().documentId("lite.pdf").sourceName("lite.pdf").build())
                                .source(IngestionSource.file(pdfFile.toFile()))
                                .build());
                        Assert.assertEquals(1, liteHits.get());
                        Assert.assertEquals(0, v4Hits.get());
                        Assert.assertNull("Lite mode must NOT send Authorization header", liteAuthHeader.get());
                        Assert.assertTrue(result.getChunks().get(0).getContent().contains("Token-free lite markdown."));
                    });
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void cloudMinerUAutoWithoutApiKeyAndDisabledModeStayLocal() throws Exception {
        final AtomicInteger cloudHits = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final int port = server.getAddress().getPort();
        final String base = "http://127.0.0.1:" + port;
        server.createContext("/", exchange -> {
            cloudHits.incrementAndGet();
            writeHttpResponse(exchange, 500, "application/json", "{\"code\":-1}".getBytes(StandardCharsets.UTF_8));
        });
        server.start();
        try {
            final Path htmlFile = temporaryFolder.newFile("local.html").toPath();
            Files.write(htmlFile, "<html><body><h1>Local Tika HTML</h1></body></html>".getBytes(StandardCharsets.UTF_8));

            contextRunner
                    .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                    .withBean(IChatService.class, FakeChatService::new)
                    .withBean(VectorStore.class, InMemoryVectorStore::new)
                    .withPropertyValues(
                            "ai.rag.default-dataset=local_only_kb",
                            "ai.rag.embedding-model=fake-embed",
                            "ai.rag.chat-model=fake-chat",
                            "ai.mineru.base-url=" + base + "/api/v4",
                            "ai.mineru.lite-base-url=" + base + "/api/v1/agent"
                    )
                    .run(context -> {
                        Assert.assertNull(context.getStartupFailure());
                        IngestionPipeline pipeline = context.getBean(IngestionPipeline.class);
                        try {
                            pipeline.ingest(IngestionRequest.builder()
                                    .dataset("local_only_kb")
                                    .embeddingModel("fake-embed")
                                    .document(RagDocument.builder().documentId("local.html").sourceName("local.html").build())
                                    .source(IngestionSource.file(htmlFile.toFile()))
                                    .build());
                        } catch (IllegalStateException expectedWhenTikaAbsent) {
                            Assert.assertTrue(expectedWhenTikaAbsent.getMessage().contains("DocumentParser"));
                        }
                        Assert.assertEquals("auto mode without apiKey must stay local", 0, cloudHits.get());
                    });

            contextRunner
                    .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                    .withBean(IChatService.class, FakeChatService::new)
                    .withBean(VectorStore.class, InMemoryVectorStore::new)
                    .withPropertyValues(
                            "ai.rag.default-dataset=disabled_kb",
                            "ai.rag.embedding-model=fake-embed",
                            "ai.rag.chat-model=fake-chat",
                            "ai.rag.mineru.mode=disabled",
                            "ai.mineru.api-key=configured-but-disabled",
                            "ai.mineru.base-url=" + base + "/api/v4",
                            "ai.mineru.lite-base-url=" + base + "/api/v1/agent"
                    )
                    .run(context -> {
                        Assert.assertNull(context.getStartupFailure());
                        IngestionPipeline pipeline = context.getBean(IngestionPipeline.class);
                        try {
                            pipeline.ingest(IngestionRequest.builder()
                                    .dataset("disabled_kb")
                                    .embeddingModel("fake-embed")
                                    .document(RagDocument.builder().documentId("local.html").sourceName("local.html").build())
                                    .source(IngestionSource.file(htmlFile.toFile()))
                                    .build());
                        } catch (IllegalStateException expectedWhenTikaAbsent) {
                            Assert.assertTrue(expectedWhenTikaAbsent.getMessage().contains("DocumentParser"));
                        }
                        Assert.assertEquals("disabled mode must NOT call cloud MinerU", 0, cloudHits.get());
                    });
        } finally {
            server.stop(0);
        }
    }

    private static void writeHttpResponse(com.sun.net.httpserver.HttpExchange exchange,
                                          int status,
                                          String contentType,
                                          byte[] body) throws IOException {
        try (java.io.InputStream in = exchange.getRequestBody()) {
            byte[] buf = new byte[1024];
            while (in.read(buf) != -1) {
                // drain request body before replying
            }
        }
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static byte[] buildMinerUZip(String markdown, String contentListJson) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry("full.md"));
            zos.write(markdown.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            if (contentListJson != null) {
                zos.putNextEntry(new ZipEntry("content_list.json"));
                zos.write(contentListJson.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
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
