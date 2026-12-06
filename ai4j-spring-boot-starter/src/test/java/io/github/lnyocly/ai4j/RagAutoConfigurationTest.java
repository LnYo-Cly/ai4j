package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.agent.rag.InMemoryTabularDataSource;
import io.github.lnyocly.ai4j.agent.rag.RagToolset;
import io.github.lnyocly.ai4j.agent.rag.TabularDataSource;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.config.ElasticsearchConfig;
import io.github.lnyocly.ai4j.config.PgVectorConfig;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.mcp.entity.McpToolDefinition;
import io.github.lnyocly.ai4j.mcp.rag.RagMcpServer;
import io.github.lnyocly.ai4j.mcp.rag.RagMcpServerAdapter;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.platform.openai.usage.Usage;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ElasticsearchLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.EmbeddingInputAdapter;
import io.github.lnyocly.ai4j.rag.EntityAliasRegistry;
import io.github.lnyocly.ai4j.rag.InMemoryLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.LexicalIndexStore;
import io.github.lnyocly.ai4j.rag.ModelReranker;
import io.github.lnyocly.ai4j.rag.NoopReranker;
import io.github.lnyocly.ai4j.rag.PostgresLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagContext;
import io.github.lnyocly.ai4j.rag.RagContextAssembler;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.Reranker;
import io.github.lnyocly.ai4j.rag.TextRedactor;
import io.github.lnyocly.ai4j.rag.TokenAwareRagContextAssembler;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidateStore;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistiller;
import io.github.lnyocly.ai4j.rag.eval.AnnotationCase;
import io.github.lnyocly.ai4j.rag.eval.AnnotationStore;
import io.github.lnyocly.ai4j.rag.eval.AuditSampler;
import io.github.lnyocly.ai4j.rag.multihop.MultiHopBridgePlanner;
import io.github.lnyocly.ai4j.rag.multihop.MultiHopDecision;
import io.github.lnyocly.ai4j.rag.multihop.MultiHopPlanRequest;
import io.github.lnyocly.ai4j.rag.multihop.MultiHopRagService;
import io.github.lnyocly.ai4j.rag.eval.FailureAttribution;
import io.github.lnyocly.ai4j.rag.eval.FeedbackRecord;
import io.github.lnyocly.ai4j.rag.eval.FeedbackStore;
import io.github.lnyocly.ai4j.rag.eval.OnlineCaseHarvester;
import io.github.lnyocly.ai4j.rag.ingestion.Chunker;
import io.github.lnyocly.ai4j.rag.ingestion.ContextualPrefixChunker;
import io.github.lnyocly.ai4j.rag.ingestion.DelimiterQaChunker;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryMediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionPipeline;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionProgressEvent;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.MarkdownStructureChunker;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.ParentChildChunker;
import io.github.lnyocly.ai4j.rag.ingestion.RecursiveTextChunker;
import io.github.lnyocly.ai4j.rag.ingestion.SentenceTextChunker;
import io.github.lnyocly.ai4j.rag.ingestion.TableAwareChunker;
import io.github.lnyocly.ai4j.rag.ingestion.VectorStoreDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskRequest;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskResponse;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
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
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;

public class RagAutoConfigurationTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final ApplicationContextRunner standaloneRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RagAutoConfiguration.class, RagWebAutoConfiguration.class));

    private final ApplicationContextRunner combinedRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AiConfigAutoConfiguration.class,
                    AiWebAutoConfiguration.class,
                    RagAutoConfiguration.class,
                    RagWebAutoConfiguration.class));

    @Test
    public void defaultBeansCreatedCleanlyInStandaloneModeAndWebControllerOptIn() {
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withPropertyValues(
                        "ai.rag.default-dataset=enterprise_kb",
                        "ai.rag.embedding-model=fake-embed-v1",
                        "ai.rag.chat-model=fake-chat-v1"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());

                    Assert.assertNotNull(context.getBean(RagPipeline.class));
                    Assert.assertNotNull(context.getBean(IngestionPipeline.class));
                    Assert.assertNotNull(context.getBean(RagService.class));
                    Assert.assertNotNull(context.getBean(RagToolset.class));
                    Assert.assertNotNull(context.getBean(RagAguiAdapter.class));
                    Assert.assertNotNull(context.getBean(EntityAliasRegistry.class));
                    Assert.assertNotNull(context.getBean(KnowledgeDistiller.class));
                    Assert.assertNotNull(context.getBean(OnlineCaseHarvester.class));
                    Assert.assertNotNull(context.getBean(AuditSampler.class));
                    Assert.assertNotNull(context.getBean(FeedbackStore.class));
                    Assert.assertNotNull(context.getBean(AnnotationStore.class));
                    Assert.assertNotNull(context.getBean(KnowledgeCandidateStore.class));
                    Assert.assertNotNull(context.getBean(RagMcpServerAdapter.class));
                    Assert.assertNotNull(context.getBean(RagMcpServer.class));

                    Assert.assertTrue(context.getBean(MediaAssetStore.class) instanceof InMemoryMediaAssetStore);
                    Assert.assertTrue(context.getBean(DocumentChunkStore.class) instanceof InMemoryDocumentChunkStore);
                    Assert.assertTrue(context.getBean(LexicalIndexStore.class) instanceof InMemoryLexicalIndexStore);
                    Assert.assertTrue(context.getBean(Chunker.class) instanceof ContextualPrefixChunker);
                    Assert.assertTrue(context.getBean(RagContextAssembler.class) instanceof TokenAwareRagContextAssembler);
                    Assert.assertTrue(context.getBean(Reranker.class) instanceof NoopReranker);

                    // Strictly opt-in: controller must NOT be registered by default
                    Assert.assertEquals(0, context.getBeansOfType(RagRestController.class).size());

                    RagToolset toolset = context.getBean(RagToolset.class);
                    Assert.assertEquals("enterprise_kb", toolset.getRagTool().getDataset());
                    Assert.assertEquals("fake-embed-v1", toolset.getRagTool().getEmbeddingModel());
                    Assert.assertEquals(2, toolset.tools().size()); // knowledge_search + knowledge_read_more
                });
    }

    @Test
    public void combinedAutoConfigurationsWireCleanlyWithTokenAwareAssemblerAndModelReranker() {
        combinedRunner
                .withBean("inMemoryVectorStore", VectorStore.class, InMemoryVectorStore::new)
                .withPropertyValues(
                        "ai.openai.api-key=test-openai-key",
                        "ai.jina.api-key=test-jina-key",
                        "ai.rag.embedding-model=text-embedding-3-small",
                        "ai.rag.chat-model=gpt-4o-mini",
                        "ai.rag.retrieval.max-context-tokens=2048",
                        "ai.rag.rerank.enabled=true",
                        "ai.rag.rerank.provider=jina",
                        "ai.rag.rerank.model=jina-reranker-v2-base-multilingual",
                        "ai.rag.rerank.multimodal=true"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertNotNull(context.getBean(RagPipeline.class));
                    Assert.assertNotNull(context.getBean(IngestionPipeline.class));
                    Assert.assertNotNull(context.getBean(RagService.class));
                    Assert.assertNotNull(context.getBean(RagToolset.class));
                    Assert.assertNotNull(context.getBean(RagAguiAdapter.class));

                    Assert.assertTrue(context.getBean(RagContextAssembler.class) instanceof TokenAwareRagContextAssembler);
                    Reranker reranker = context.getBean(Reranker.class);
                    Assert.assertTrue(reranker instanceof ModelReranker);
                    Assert.assertTrue(((ModelReranker) reranker).isMultimodalEnabled());
                    Assert.assertEquals(0, context.getBeansOfType(RagRestController.class).size());
                });
    }

    @Test
    public void customAssemblerAndRerankerBeansWinOverAutoConfiguration() {
        RagContextAssembler customAssembler = new RagContextAssembler() {
            @Override
            public RagContext assemble(RagQuery query, List<RagHit> hits) {
                return RagContext.builder().text("custom").citations(Collections.emptyList()).build();
            }
        };
        Reranker customReranker = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                return hits;
            }
        };

        combinedRunner
                .withBean("inMemoryVectorStore", VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(RagContextAssembler.class, () -> customAssembler)
                .withBean(Reranker.class, () -> customReranker)
                .withPropertyValues(
                        "ai.rag.rerank.enabled=true",
                        "ai.rag.rerank.provider=jina",
                        "ai.rag.rerank.model=jina-reranker-v2"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertSame(customAssembler, context.getBean(RagContextAssembler.class));
                    Assert.assertSame(customReranker, context.getBean(Reranker.class));
                });
    }

    @Test
    public void backsOffCleanlyWhenDisabled() {
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withPropertyValues("ai.rag.enabled=false", "ai.rag.web.enabled=true")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertEquals(0, context.getBeansOfType(RagPipeline.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(IngestionPipeline.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(RagService.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(RagToolset.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(RagAguiAdapter.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(MediaAssetStore.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(DocumentChunkStore.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(LexicalIndexStore.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(EntityAliasRegistry.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(RagRestController.class).size());
                });
    }

    @Test
    public void storageGuardrailMultimodalAndChunkingPropertiesAreHonored() throws Exception {
        File mediaDir = temporaryFolder.newFolder("rag-media");
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withPropertyValues(
                        "ai.rag.storage.media-root-dir=" + mediaDir.getAbsolutePath(),
                        "ai.rag.storage.media-url-prefix=/custom/assets/",
                        "ai.rag.storage.parent-store-mode=vector-store",
                        "ai.rag.storage.lexical-store-mode=none",
                        "ai.rag.guardrails.pii-redaction-enabled=true",
                        "ai.rag.multimodal.multimodal-embedding=true",
                        "ai.rag.chunking.strategy=markdown-parent-child",
                        "ai.rag.chunking.contextual-prefix=false"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    MediaAssetStore mediaStore = context.getBean(MediaAssetStore.class);
                    Assert.assertTrue(mediaStore instanceof LocalFileMediaAssetStore);
                    Assert.assertEquals("/custom/assets/", ((LocalFileMediaAssetStore) mediaStore).getUrlPrefix());

                    Assert.assertTrue(context.getBean(DocumentChunkStore.class) instanceof VectorStoreDocumentChunkStore);
                    Assert.assertEquals(0, context.getBeansOfType(LexicalIndexStore.class).size());
                    Assert.assertTrue(context.getBean(EmbeddingInputAdapter.class).supportsMultimodal());
                    Assert.assertTrue(context.getBean(Chunker.class) instanceof ParentChildChunker);

                    TextRedactor redactor = context.getBean(TextRedactor.class);
                    Assert.assertEquals("Contact [REDACTED_EMAIL]", redactor.redact("Contact alice@example.com"));
                });

        assertChunkerType("markdown", MarkdownStructureChunker.class);
        assertChunkerType("table-aware", TableAwareChunker.class);
        assertChunkerType("sentence", SentenceTextChunker.class);
        assertChunkerType("recursive", RecursiveTextChunker.class);
        assertChunkerType("qa", DelimiterQaChunker.class);
    }

    @Test
    public void restControllerOptInAndFullEndpointWorkflow() throws Exception {
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withPropertyValues(
                        "ai.rag.default-dataset=docs_v1",
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat",
                        "ai.rag.web.enabled=true"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertEquals(1, context.getBeansOfType(RagRestController.class).size());

                    RagRestController controller = context.getBean(RagRestController.class);
                    MediaAssetStore assetStore = context.getBean(MediaAssetStore.class);

                    // 1. /ingest/preview
                    RagRestController.IngestPayload ingestPayload = RagRestController.IngestPayload.builder()
                            .dataset("docs_v1")
                            .documentId("doc-xr3000")
                            .title("XR-3000 Pro Manual")
                            .sourceName("xr3000-manual.md")
                            .entityKeys(Collections.singletonList("XR-3000 Pro"))
                            .entityLabel("XR-3000 Pro")
                            .content("# Overview\nXR-3000 Pro supports dual-band Wi-Fi 6E and 48V PoE power input.\n\n"
                                    + "## Troubleshooting\nReset the XR-3000 Pro by holding the reset button for 10 seconds.")
                            .build();
                    List<RagChunk> previewChunks = controller.previewIngest(ingestPayload);
                    Assert.assertFalse(previewChunks.isEmpty());

                    // 2. /ingest
                    IngestionResult ingestionResult = controller.ingest(ingestPayload);
                    Assert.assertNotNull(ingestionResult);
                    Assert.assertEquals("doc-xr3000", ingestionResult.getDocument().getDocumentId());
                    Assert.assertTrue(ingestionResult.getUpsertedCount() > 0);

                    // 3. /search
                    RagResult searchResult = controller.search(RagQuery.builder()
                            .query("How do I reset XR-3000 Pro?")
                            .dataset("docs_v1")
                            .build());
                    Assert.assertNotNull(searchResult);
                    Assert.assertFalse(searchResult.getHits().isEmpty());
                    Assert.assertFalse(searchResult.getCitations().isEmpty());

                    // 4. /ask
                    RagAskResponse askResponse = controller.ask(RagAskRequest.builder()
                            .query("How do I reset XR-3000 Pro?")
                            .dataset("docs_v1")
                            .build());
                    Assert.assertNotNull(askResponse);
                    Assert.assertFalse(askResponse.isAbstained());
                    Assert.assertTrue(askResponse.getAnswer().contains("[S1]"));
                    Assert.assertTrue(askResponse.getUsedCitationIds().contains("S1"));

                    // 5. /ask/agui
                    SseEmitter emitter = controller.askAgui(RagAskRequest.builder()
                            .query("How do I reset XR-3000 Pro?")
                            .dataset("docs_v1")
                            .build());
                    Assert.assertNotNull(emitter);

                    // 6. /assets/{assetId} (200 & 404)
                    byte[] pngBytes = "fake-png-bytes".getBytes(StandardCharsets.UTF_8);
                    assetStore.save(MediaAsset.builder()
                            .assetId("img-001")
                            .documentId("doc-xr3000")
                            .mimeType("image/png")
                            .bytes(pngBytes)
                            .build());
                    ResponseEntity<byte[]> assetResponse = controller.getAsset("img-001");
                    Assert.assertEquals(HttpStatus.OK, assetResponse.getStatusCode());
                    Assert.assertEquals(MediaType.IMAGE_PNG, assetResponse.getHeaders().getContentType());
                    Assert.assertNotNull(assetResponse.getHeaders().getCacheControl());
                    Assert.assertArrayEquals(pngBytes, assetResponse.getBody());

                    ResponseEntity<byte[]> missingAsset = controller.getAsset("does-not-exist");
                    Assert.assertEquals(HttpStatus.NOT_FOUND, missingAsset.getStatusCode());

                    // 7. /feedback + /annotations + /distill/candidates
                    Map<String, Object> badFeedbackAck = controller.submitFeedback(FeedbackRecord.builder()
                            .query("XR-3000 Pro warranty duration?")
                            .answer("Unknown")
                            .rating(FeedbackRecord.Rating.THUMBS_DOWN)
                            .userComment("Missing warranty details")
                            .build());
                    Assert.assertEquals(Boolean.TRUE, badFeedbackAck.get("recorded"));
                    Assert.assertEquals(Integer.valueOf(1), badFeedbackAck.get("harvestedAnnotationCount"));

                    Map<String, Object> correctedAck = controller.submitFeedback(FeedbackRecord.builder()
                            .query("XR-3000 Pro PoE voltage?")
                            .answer("24V")
                            .correctedAnswer("XR-3000 Pro requires 48V PoE power input.")
                            .rating(FeedbackRecord.Rating.CORRECTED)
                            .build());
                    Assert.assertEquals(Integer.valueOf(1), correctedAck.get("harvestedAnnotationCount"));

                    List<AnnotationCase> allAnnotations = controller.listAnnotations(null);
                    Assert.assertEquals(2, allAnnotations.size());
                    List<AnnotationCase> pendingAnnotations = controller.listAnnotations("PENDING");
                    Assert.assertEquals(2, pendingAnnotations.size());
                    Assert.assertEquals(0, controller.listAnnotations("APPROVED").size());

                    List<KnowledgeCandidate> candidates = controller.distillCandidates(
                            RagRestController.DistillCandidatesRequest.builder()
                                    .dataset("docs_v1")
                                    .checkConflicts(true)
                                    .build());
                    Assert.assertEquals(1, candidates.size());
                    Assert.assertEquals("XR-3000 Pro requires 48V PoE power input.",
                            candidates.get(0).getCanonicalAnswer());

                    // 8. DELETE /documents/{dataset}/{documentId}
                    ResponseEntity<Map<String, Object>> deleteResp = controller.deleteDocument("docs_v1", "doc-xr3000");
                    Assert.assertEquals(HttpStatus.OK, deleteResp.getStatusCode());
                    Assert.assertEquals(Boolean.TRUE, deleteResp.getBody().get("deleted"));
                    Assert.assertEquals(HttpStatus.NOT_FOUND, controller.getAsset("img-001").getStatusCode());

                    RagResult afterDelete = controller.search(RagQuery.builder()
                            .query("How do I reset XR-3000 Pro?")
                            .dataset("docs_v1")
                            .build());
                    Assert.assertTrue(afterDelete.getHits().isEmpty());
                });
    }

    @Test
    public void backsOffGracefullyWhenOptionalModulesAbsentFromClasspath() {
        standaloneRunner
                .withClassLoader(new FilteredClassLoader(RagPipeline.class))
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withPropertyValues("ai.rag.web.enabled=true")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertNotNull(context.getBean(IngestionPipeline.class));
                    Assert.assertNotNull(context.getBean(RagService.class));
                    Assert.assertEquals(0, context.getBeansOfType(RagRestController.class).size());
                    Assert.assertFalse(context.containsBean("ragPipeline"));
                    Assert.assertFalse(context.containsBean("knowledgeDistiller"));
                    Assert.assertFalse(context.containsBean("onlineCaseHarvester"));
                    Assert.assertFalse(context.containsBean("auditSampler"));
                });

        standaloneRunner
                .withClassLoader(new FilteredClassLoader(RagToolset.class))
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertNotNull(context.getBean(RagPipeline.class));
                    Assert.assertNotNull(context.getBean(RagService.class));
                    Assert.assertFalse(context.containsBean("ragToolset"));
                });

        standaloneRunner
                .withClassLoader(new FilteredClassLoader(RagAguiAdapter.class))
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withPropertyValues("ai.rag.web.enabled=true")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertNotNull(context.getBean(RagPipeline.class));
                    Assert.assertNotNull(context.getBean(RagService.class));
                    Assert.assertFalse(context.containsBean("ragAguiAdapter"));
                    Assert.assertFalse(context.containsBean("ragRestController"));
                });
    }

    @Test
    public void distributedLexicalIndexStoreModesAutoConfigureElasticsearchAndPostgres() {
        combinedRunner
                .withBean("inMemoryVectorStore", VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withPropertyValues(
                        "ai.vector.elasticsearch.host=http://es.internal:9200",
                        "ai.vector.elasticsearch.index-name=rag_lexical_idx",
                        "ai.rag.storage.lexical-store-mode=elasticsearch"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    LexicalIndexStore store = context.getBean(LexicalIndexStore.class);
                    Assert.assertTrue(store instanceof ElasticsearchLexicalIndexStore);
                });

        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(ElasticsearchConfig.class, () -> {
                    ElasticsearchConfig cfg = new ElasticsearchConfig();
                    cfg.setHost("http://es-bean.internal:9200");
                    return cfg;
                })
                .withPropertyValues("ai.rag.storage.lexical-store-mode=elasticsearch")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertTrue(context.getBean(LexicalIndexStore.class) instanceof ElasticsearchLexicalIndexStore);
                });

        DataSource dummyDataSource = (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[]{DataSource.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        return null;
                    }
                });
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(DataSource.class, () -> dummyDataSource)
                .withPropertyValues("ai.rag.storage.lexical-store-mode=postgres")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertTrue(context.getBean(LexicalIndexStore.class) instanceof PostgresLexicalIndexStore);
                });

        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(PgVectorConfig.class, () -> {
                    PgVectorConfig cfg = new PgVectorConfig();
                    cfg.setJdbcUrl("jdbc:postgresql://pg.internal:5432/rag");
                    return cfg;
                })
                .withPropertyValues("ai.rag.storage.lexical-store-mode=postgres")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertTrue(context.getBean(LexicalIndexStore.class) instanceof PostgresLexicalIndexStore);
                });
    }

    @Test
    public void filterExpressionResolverAutoWiredIntoRagToolsetAndRestControllerEnforcesServerAcl() throws Exception {
        final AtomicReference<String> activeTenant = new AtomicReference<String>("tenant-alpha");
        RagFilterExpressionResolver tenantResolver = () -> FilterExpression.eq("tenant", activeTenant.get());

        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withBean(RagFilterExpressionResolver.class, () -> tenantResolver)
                .withPropertyValues(
                        "ai.rag.default-dataset=acl_kb",
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat",
                        "ai.rag.web.enabled=true"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    RagRestController controller = context.getBean(RagRestController.class);
                    RagToolset toolset = context.getBean(RagToolset.class);

                    controller.ingest(RagRestController.IngestPayload.builder()
                            .dataset("acl_kb")
                            .documentId("doc-alpha")
                            .title("Alpha Spec")
                            .tenant("tenant-alpha")
                            .content("Alpha secret: Reset XR-3000 Pro via ALPHA-PIN-1111.")
                            .build());
                    controller.ingest(RagRestController.IngestPayload.builder()
                            .dataset("acl_kb")
                            .documentId("doc-beta")
                            .title("Beta Spec")
                            .tenant("tenant-beta")
                            .content("Beta secret: Reset XR-3000 Pro via BETA-PIN-9999.")
                            .build());

                    // 1. RagToolset dynamically isolates tenant-alpha vs tenant-beta on a single shared bean
                    activeTenant.set("tenant-alpha");
                    String alphaToolOut = toolset.executor().execute(AgentToolCall.builder()
                            .name("knowledge_search")
                            .arguments("{\"query\":\"Reset XR-3000 Pro\"}")
                            .build());
                    Assert.assertTrue(alphaToolOut.contains("ALPHA-PIN-1111"));
                    Assert.assertFalse(alphaToolOut.contains("BETA-PIN-9999"));

                    activeTenant.set("tenant-beta");
                    String betaToolOut = toolset.executor().execute(AgentToolCall.builder()
                            .name("knowledge_search")
                            .arguments("{\"query\":\"Reset XR-3000 Pro\"}")
                            .build());
                    Assert.assertTrue(betaToolOut.contains("BETA-PIN-9999"));
                    Assert.assertFalse(betaToolOut.contains("ALPHA-PIN-1111"));

                    // 2. RagRestController /search and /ask enforce server-side ACL even when client spoofs tenant filter
                    activeTenant.set("tenant-alpha");
                    RagResult spoofedSearch = controller.search(RagQuery.builder()
                            .query("Reset XR-3000 Pro")
                            .dataset("acl_kb")
                            .filter(Collections.<String, Object>singletonMap("tenant", "tenant-beta"))
                            .build());
                    Assert.assertTrue("Spoofed cross-tenant filter must be AND-intersected and return 0 hits",
                            spoofedSearch.getHits().isEmpty());

                    RagResult authorizedSearch = controller.search(RagQuery.builder()
                            .query("Reset XR-3000 Pro")
                            .dataset("acl_kb")
                            .build());
                    Assert.assertEquals(1, authorizedSearch.getHits().size());
                    Assert.assertEquals("doc-alpha", authorizedSearch.getHits().get(0).getDocumentId());

                    RagAskResponse spoofedAsk = controller.ask(RagAskRequest.builder()
                            .query("Reset XR-3000 Pro")
                            .dataset("acl_kb")
                            .filter(Collections.<String, Object>singletonMap("tenant", "tenant-beta"))
                            .build());
                    Assert.assertTrue(spoofedAsk.isAbstained());
                    Assert.assertTrue(spoofedAsk.getCitations().isEmpty());

                    RagAskResponse authorizedAsk = controller.ask(RagAskRequest.builder()
                            .query("Reset XR-3000 Pro")
                            .dataset("acl_kb")
                            .build());
                    Assert.assertFalse(authorizedAsk.isAbstained());
                    Assert.assertEquals(1, authorizedAsk.getCitations().size());
                    Assert.assertEquals("doc-alpha", authorizedAsk.getCitations().get(0).getDocumentId());
                });
    }

    @Test
    public void ragMcpServerAutoConfiguresWithTabularAndAclAndBacksOffWithoutAgentModule() throws Exception {
        InMemoryTabularDataSource tabularDataSource = new InMemoryTabularDataSource()
                .registerCsv("pricing", "sku,price\nXR-3000,499\nXR-5000,899\n");

        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(TabularDataSource.class, () -> tabularDataSource)
                .withBean(RagFilterExpressionResolver.class, () -> () -> FilterExpression.eq("tenant", "acme"))
                .withPropertyValues(
                        "ai.rag.default-dataset=mcp_kb",
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.mcp.server-name=enterprise-rag-mcp",
                        "ai.rag.mcp.server-version=2.1.0",
                        "ai.rag.mcp.default-tabular-limit=25"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    RagMcpServerAdapter adapter = context.getBean(RagMcpServerAdapter.class);
                    RagMcpServer server = context.getBean(RagMcpServer.class);
                    Assert.assertEquals("enterprise-rag-mcp", adapter.getServerName());
                    Assert.assertEquals("2.1.0", adapter.getServerVersion());
                    Assert.assertSame(adapter, server.getAdapter());

                    List<String> toolNames = new ArrayList<String>();
                    for (McpToolDefinition def : adapter.listTools()) {
                        toolNames.add(def.getName());
                    }
                    Assert.assertTrue(toolNames.contains(RagMcpServerAdapter.TOOL_KNOWLEDGE_SEARCH));
                    Assert.assertTrue(toolNames.contains(RagMcpServerAdapter.TOOL_KNOWLEDGE_READ_MORE));
                    Assert.assertTrue(toolNames.contains(RagMcpServerAdapter.TOOL_TABULAR_QUERY));

                    Map<String, Object> args = new LinkedHashMap<String, Object>();
                    args.put("table_id", "pricing");
                    args.put("query", "sku=XR-5000");
                    RagMcpServerAdapter.McpRagToolCallResult tabularResult =
                            adapter.callTool(RagMcpServerAdapter.TOOL_TABULAR_QUERY, args);
                    Assert.assertFalse(tabularResult.isError());
                    Assert.assertTrue(tabularResult.getTextContent().contains("899"));
                    Assert.assertFalse(tabularResult.getTextContent().contains("499"));
                });

        // Clean backoff when ai4j-agent is completely absent from classpath
        standaloneRunner
                .withClassLoader(new FilteredClassLoader(RagToolset.class, TabularDataSource.class))
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertNotNull(context.getBean(RagMcpServerAdapter.class));
                    Assert.assertNotNull(context.getBean(RagMcpServer.class));
                    Assert.assertFalse(context.containsBean("ragToolset"));
                    Assert.assertFalse(context.containsBean("ragMcpTabularQueryHandler"));
                });

        // Disabled explicitly via ai.rag.mcp.enabled=false
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withPropertyValues("ai.rag.mcp.enabled=false")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertEquals(0, context.getBeansOfType(RagMcpServerAdapter.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(RagMcpServer.class).size());
                });
    }

    @Test
    public void sourcePathSecurityBlocksByDefaultAndPreventsPathTraversal() throws Exception {
        File allowedRoot = temporaryFolder.newFolder("allowed-docs");
        File siblingEvil = temporaryFolder.newFolder("allowed-docs-evil");
        File safeFile = new File(allowedRoot, "guide.md");
        File evilFile = new File(siblingEvil, "secret.md");
        Files.write(safeFile.toPath(), "# Safe Guide\nXR-3000 Pro safe doc.".getBytes(StandardCharsets.UTF_8));
        Files.write(evilFile.toPath(), "# Secret\nDo not read.".getBytes(StandardCharsets.UTF_8));

        // 1. Default empty allowedSourceRoots rejects any sourcePath
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withPropertyValues("ai.rag.web.enabled=true")
                .run(context -> {
                    RagRestController controller = context.getBean(RagRestController.class);
                    try {
                        controller.ingest(RagRestController.IngestPayload.builder()
                                .dataset("sec_kb")
                                .sourcePath(safeFile.getAbsolutePath())
                                .build());
                        Assert.fail("Expected sourcePath ingestion to be rejected by default");
                    } catch (IllegalArgumentException expected) {
                        Assert.assertTrue(expected.getMessage().contains("allowed-source-roots"));
                    }
                });

        // 2. Configured allowedSourceRoots permits files inside root and rejects traversal & prefix spoofing
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withPropertyValues(
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.web.enabled=true",
                        "ai.rag.web.allowed-source-roots[0]=" + allowedRoot.getAbsolutePath()
                )
                .run(context -> {
                    RagRestController controller = context.getBean(RagRestController.class);

                    IngestionResult allowedResult = controller.ingest(RagRestController.IngestPayload.builder()
                            .dataset("sec_kb")
                            .documentId("doc-safe")
                            .sourcePath(safeFile.getAbsolutePath())
                            .build());
                    Assert.assertTrue(allowedResult.getUpsertedCount() > 0);

                    String traversalPath = new File(allowedRoot, "../allowed-docs-evil/secret.md").getPath();
                    try {
                        controller.ingest(RagRestController.IngestPayload.builder()
                                .dataset("sec_kb")
                                .sourcePath(traversalPath)
                                .build());
                        Assert.fail("Expected path traversal outside allowedSourceRoots to be rejected");
                    } catch (IllegalArgumentException expected) {
                        Assert.assertTrue(expected.getMessage().contains("outside"));
                    }

                    try {
                        controller.ingest(RagRestController.IngestPayload.builder()
                                .dataset("sec_kb")
                                .sourcePath(evilFile.getAbsolutePath())
                                .build());
                        Assert.fail("Expected sibling prefix-spoof path to be rejected");
                    } catch (IllegalArgumentException expected) {
                        Assert.assertTrue(expected.getMessage().contains("outside"));
                    }
                });
    }

    @Test
    public void restControllerAssetEndpointEnforcesPrivateCacheAndAuthorizerHook() throws Exception {
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withBean(RagWebRequestAuthorizer.class, () -> new RagWebRequestAuthorizer() {
                    @Override
                    public FilterExpression resolveFilter() {
                        return null;
                    }

                    @Override
                    public boolean canAccessAsset(String assetId, MediaAsset asset) {
                        return !"secret-diagram".equals(assetId);
                    }
                })
                .withPropertyValues(
                        "ai.rag.default-dataset=asset_kb",
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat",
                        "ai.rag.web.enabled=true"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    MediaAssetStore store = context.getBean(MediaAssetStore.class);
                    RagRestController controller = context.getBean(RagRestController.class);

                    store.save(MediaAsset.builder()
                            .assetId("public-diagram")
                            .mimeType("image/png")
                            .bytes(new byte[]{1, 2, 3})
                            .build());
                    store.save(MediaAsset.builder()
                            .assetId("secret-diagram")
                            .mimeType("image/png")
                            .bytes(new byte[]{9, 9, 9})
                            .build());

                    ResponseEntity<byte[]> allowed = controller.getAsset("public-diagram");
                    Assert.assertEquals(HttpStatus.OK, allowed.getStatusCode());
                    Assert.assertArrayEquals(new byte[]{1, 2, 3}, allowed.getBody());
                    String cacheControl = allowed.getHeaders().getCacheControl();
                    Assert.assertNotNull(cacheControl);
                    Assert.assertTrue("Asset cache must be private, got: " + cacheControl, cacheControl.contains("private"));
                    Assert.assertFalse("Asset cache must not be public, got: " + cacheControl, cacheControl.contains("public"));

                    ResponseEntity<byte[]> denied = controller.getAsset("secret-diagram");
                    Assert.assertEquals(HttpStatus.FORBIDDEN, denied.getStatusCode());
                    Assert.assertNull(denied.getBody());

                    ResponseEntity<byte[]> missing = controller.getAsset("non-existent");
                    Assert.assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
                });
    }

    @Test
    public void restControllerUploadAnnotationUpdateDistillGovernanceAndStreamingWorkEndToEnd() throws Exception {
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withPropertyValues(
                        "ai.rag.default-dataset=flywheel_kb",
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat",
                        "ai.rag.web.enabled=true"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    RagRestController controller = context.getBean(RagRestController.class);

                    // 1. POST /ingest/upload
                    MultipartFile upload = new SimpleMultipartFile(
                            "file",
                            "manual-upload.md",
                            "text/markdown",
                            "# Upload\nXR-3000 Pro requires 48V PoE power input.".getBytes(StandardCharsets.UTF_8));
                    IngestionResult uploadResult = controller.ingestUpload(
                            upload, "flywheel_kb", "doc-upload-1", "Uploaded Manual",
                            "tenant-1", "support", "v1", "OFFICIAL_DOC");
                    Assert.assertEquals("doc-upload-1", uploadResult.getDocument().getDocumentId());
                    Assert.assertTrue(uploadResult.getUpsertedCount() > 0);

                    // 2. Feedback -> PUT /annotations/{caseId}
                    Map<String, Object> fbAck = controller.submitFeedback(FeedbackRecord.builder()
                            .query("XR-3000 Pro PoE voltage?")
                            .answer("24V")
                            .correctedAnswer("XR-3000 Pro supports 48V PoE power input.")
                            .rating(FeedbackRecord.Rating.CORRECTED)
                            .build());
                    @SuppressWarnings("unchecked")
                    List<AnnotationCase> harvested = (List<AnnotationCase>) fbAck.get("harvestedAnnotations");
                    Assert.assertEquals(1, harvested.size());
                    String caseId = harvested.get(0).getAnnotationId();

                    ResponseEntity<AnnotationCase> updatedResp = controller.updateAnnotation(
                            caseId,
                            RagRestController.AnnotationUpdateRequest.builder()
                                    .status(AnnotationCase.Status.APPROVED)
                                    .goldChunkIds(Collections.singletonList("chunk-poe-1"))
                                    .goldAnswer("XR-3000 Pro requires 48V PoE.")
                                    .failureAttribution(FailureAttribution.RETRIEVAL_MISS)
                                    .annotator("qa-lead")
                                    .notes("Verified against official hardware manual")
                                    .build());
                    Assert.assertEquals(HttpStatus.OK, updatedResp.getStatusCode());
                    AnnotationCase updated = updatedResp.getBody();
                    Assert.assertNotNull(updated);
                    Assert.assertEquals(AnnotationCase.Status.APPROVED, updated.getStatus());
                    Assert.assertEquals(Collections.singletonList("chunk-poe-1"), updated.getPositiveChunkIds());
                    Assert.assertEquals("XR-3000 Pro requires 48V PoE.", updated.getEvalCase().getReferenceAnswer());
                    Assert.assertEquals(FailureAttribution.RETRIEVAL_MISS, updated.getFailureAttribution());
                    Assert.assertEquals("qa-lead", updated.getAnnotator());
                    Assert.assertEquals("Verified against official hardware manual", updated.getReviewerNote());
                    Assert.assertEquals(1, controller.listAnnotations("APPROVED").size());

                    Assert.assertEquals(HttpStatus.NOT_FOUND,
                            controller.updateAnnotation("missing-case", new RagRestController.AnnotationUpdateRequest())
                                    .getStatusCode());

                    // 3. POST /distill/candidates -> GET /distill/candidates -> approve & reject
                    List<KnowledgeCandidate> distilled = controller.distillCandidates(
                            RagRestController.DistillCandidatesRequest.builder()
                                    .dataset("flywheel_kb")
                                    .checkConflicts(true)
                                    .build());
                    Assert.assertEquals(1, distilled.size());
                    String candidateId = distilled.get(0).getCandidateId();
                    Assert.assertEquals(1, controller.listDistillCandidates(null).size());

                    ResponseEntity<Map<String, Object>> approveResp = controller.approveCandidate(
                            candidateId,
                            RagRestController.ApproveCandidateRequest.builder()
                                    .approvedBy("kb-admin")
                                    .dataset("flywheel_kb")
                                    .forceApproveConflicts(true)
                                    .build());
                    Assert.assertEquals(HttpStatus.OK, approveResp.getStatusCode());
                    KnowledgeCandidate approvedCandidate = (KnowledgeCandidate) approveResp.getBody().get("candidate");
                    IngestionResult approvedIngestion = (IngestionResult) approveResp.getBody().get("ingestionResult");
                    Assert.assertEquals(KnowledgeCandidate.Status.APPROVED, approvedCandidate.getStatus());
                    Assert.assertEquals("kb-admin", approvedCandidate.getApprovedBy());
                    Assert.assertTrue(approvedIngestion.getUpsertedCount() > 0);
                    Assert.assertEquals(1, controller.listDistillCandidates("APPROVED").size());

                    // Create a second candidate and reject it
                    controller.submitFeedback(FeedbackRecord.builder()
                            .query("XR-3000 Pro waterproof rating?")
                            .answer("IP99")
                            .correctedAnswer("Indoor use only.")
                            .rating(FeedbackRecord.Rating.CORRECTED)
                            .build());
                    List<KnowledgeCandidate> secondBatch = controller.distillCandidates(
                            RagRestController.DistillCandidatesRequest.builder()
                                    .dataset("flywheel_kb")
                                    .checkConflicts(false)
                                    .feedbackRecords(Collections.singletonList(FeedbackRecord.builder()
                                            .query("XR-3000 Pro waterproof rating?")
                                            .correctedAnswer("Indoor use only.")
                                            .rating(FeedbackRecord.Rating.CORRECTED)
                                            .build()))
                                    .build());
                    String rejectId = secondBatch.get(0).getCandidateId();
                    ResponseEntity<KnowledgeCandidate> rejectResp = controller.rejectCandidate(rejectId);
                    Assert.assertEquals(HttpStatus.OK, rejectResp.getStatusCode());
                    Assert.assertEquals(KnowledgeCandidate.Status.REJECTED, rejectResp.getBody().getStatus());
                    Assert.assertEquals(1, controller.listDistillCandidates("REJECTED").size());
                    Assert.assertEquals(HttpStatus.NOT_FOUND, controller.rejectCandidate("unknown-kc").getStatusCode());
                    Assert.assertEquals(HttpStatus.NOT_FOUND,
                            controller.approveCandidate("unknown-kc",
                                    RagRestController.ApproveCandidateRequest.builder().approvedBy("admin").build())
                                    .getStatusCode());
                });
    }

    @Test
    public void ingestStreamAndAskAguiEmitRealTimeStagesAndPropagateUpstreamCancel() throws Exception {
        RecordingRagAguiAdapter recordingAdapter = new RecordingRagAguiAdapter();
        Executor syncExecutor = new Executor() {
            @Override
            public void execute(Runnable command) {
                command.run();
            }
        };

        // 1. Verify POST /ingest/stream emits RUN_STARTED -> progress -> RUN_FINISHED
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withPropertyValues("ai.rag.default-dataset=stream_kb", "ai.rag.embedding-model=fake-embed", "ai.rag.chat-model=fake-chat")
                .run(context -> {
                    RagPipeline pipeline = context.getBean(RagPipeline.class);
                    RagRestController controller = new RagRestController(
                            pipeline,
                            context.getBean(RagProperties.class),
                            context.getBean(MediaAssetStore.class),
                            recordingAdapter,
                            AiWebStreamOptions.builder().heartbeatIntervalMs(0L).build(),
                            context.getBean(OnlineCaseHarvester.class),
                            context.getBean(KnowledgeDistiller.class),
                            context.getBean(FeedbackStore.class),
                            context.getBean(AnnotationStore.class),
                            context.getBean(KnowledgeCandidateStore.class),
                            null,
                            null,
                            syncExecutor);

                    SseEmitter ingestEmitter = controller.ingestStream(RagRestController.IngestPayload.builder()
                            .dataset("stream_kb")
                            .documentId("doc-stream-1")
                            .title("Streamed Manual")
                            .content("Reset XR-3000 Pro by holding the reset button for 10 seconds.")
                            .build());
                    Assert.assertNotNull(ingestEmitter);
                    Assert.assertTrue(recordingAdapter.events.contains("RUN_STARTED"));
                    Assert.assertTrue(recordingAdapter.events.contains("INGEST_PROGRESS"));
                    Assert.assertTrue(recordingAdapter.events.contains("RUN_FINISHED"));

                    // 2. Verify POST /ask/agui emits real-time stage start/finish without duplicate STEP_STARTED
                    recordingAdapter.events.clear();
                    SseEmitter askEmitter = controller.askAgui(RagAskRequest.builder()
                            .query("How do I reset XR-3000 Pro?")
                            .dataset("stream_kb")
                            .build());
                    Assert.assertNotNull(askEmitter);
                    Assert.assertTrue(recordingAdapter.events.contains("RUN_STARTED"));
                    Assert.assertTrue(recordingAdapter.events.contains("STAGE_STARTED:retrieve"));
                    Assert.assertTrue(recordingAdapter.events.contains("STAGE_FINISHED:retrieve"));
                    Assert.assertTrue(recordingAdapter.events.contains("STAGE_STARTED:generation"));
                    Assert.assertTrue(recordingAdapter.events.contains("STAGE_FINISHED:generation"));
                    Assert.assertTrue(recordingAdapter.events.contains("RUN_FINISHED"));

                    // Ensure no duplicate STAGE_STARTED for the same stage
                    int retrieveStarts = 0;
                    int generationStarts = 0;
                    for (String ev : recordingAdapter.events) {
                        if ("STAGE_STARTED:retrieve".equals(ev)) {
                            retrieveStarts++;
                        } else if ("STAGE_STARTED:generation".equals(ev)) {
                            generationStarts++;
                        }
                    }
                    Assert.assertEquals(1, retrieveStarts);
                    Assert.assertEquals(1, generationStarts);
                });

        // 3. Verify POST /ask/agui propagates sink cancellation to upstream SseListener.cancelStream()
        final AtomicBoolean upstreamCancelled = new AtomicBoolean(false);
        final CountDownLatch streamStartedLatch = new CountDownLatch(1);
        final CountDownLatch cancelObservedLatch = new CountDownLatch(1);
        final AtomicReference<AiSseSink> capturedSink = new AtomicReference<AiSseSink>();

        RecordingRagAguiAdapter cancelAdapter = new RecordingRagAguiAdapter() {
            @Override
            public void emitRunStarted(AiSseSink sink, String threadId, String runId, String query) throws IOException {
                capturedSink.set(sink);
                super.emitRunStarted(sink, threadId, runId, query);
            }
        };

        IChatService cancellableChat = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
                throw new UnsupportedOperationException();
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
                chatCompletionStream(chatCompletion, listener);
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
                streamStartedLatch.countDown();
                long deadline = System.currentTimeMillis() + 3000L;
                while (System.currentTimeMillis() < deadline) {
                    if (listener.isCancelRequested()) {
                        upstreamCancelled.set(true);
                        cancelObservedLatch.countDown();
                        return;
                    }
                    try {
                        Thread.sleep(10L);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        };

        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, () -> cancellableChat)
                .withPropertyValues("ai.rag.default-dataset=cancel_kb", "ai.rag.embedding-model=fake-embed", "ai.rag.chat-model=fake-chat")
                .run(context -> {
                    RagPipeline pipeline = context.getBean(RagPipeline.class);
                    RagRestController controller = new RagRestController(
                            pipeline,
                            context.getBean(RagProperties.class),
                            context.getBean(MediaAssetStore.class),
                            cancelAdapter,
                            AiWebStreamOptions.builder().heartbeatIntervalMs(0L).build(),
                            context.getBean(OnlineCaseHarvester.class),
                            context.getBean(KnowledgeDistiller.class));

                    controller.ingest(RagRestController.IngestPayload.builder()
                            .dataset("cancel_kb")
                            .documentId("doc-cancel")
                            .content("Reset XR-3000 Pro by holding reset for 10 seconds.")
                            .build());

                    controller.askAgui(RagAskRequest.builder()
                            .query("Reset XR-3000 Pro")
                            .dataset("cancel_kb")
                            .build());

                    Assert.assertTrue("Stream should start", streamStartedLatch.await(3L, TimeUnit.SECONDS));
                    Assert.assertNotNull("Sink should be captured", capturedSink.get());
                    // Simulate client disconnect cancelling the SSE sink
                    capturedSink.get().completeWithError(new IOException("Client disconnected"));
                    Assert.assertTrue("Upstream cancel handle should fire", cancelObservedLatch.await(3L, TimeUnit.SECONDS));
                    Assert.assertTrue(upstreamCancelled.get());
                });
    }

    @Test
    public void configurationMetadataJsonIsGeneratedWithRagProperties() throws Exception {
        URL location = RagProperties.class.getProtectionDomain().getCodeSource().getLocation();
        Path classesDir = location != null ? Paths.get(location.toURI()) : Paths.get("target", "classes");
        Path metadataFile = classesDir.resolve("META-INF").resolve("spring-configuration-metadata.json");
        Assert.assertTrue("Expected spring-configuration-metadata.json at " + metadataFile,
                Files.isRegularFile(metadataFile));

        String json = new String(Files.readAllBytes(metadataFile), StandardCharsets.UTF_8);
        Assert.assertTrue(json.contains("\"ai.rag.enabled\""));
        Assert.assertTrue(json.contains("\"ai.rag.storage.lexical-store-mode\""));
        Assert.assertTrue(json.contains("\"ai.rag.web.allowed-source-roots\""));
        Assert.assertTrue(json.contains("\"ai.rag.mcp.server-name\""));
        Assert.assertTrue(json.contains("\"ai.rag.multi-hop.enabled\""));
        Assert.assertTrue(json.contains("\"ai.rag.multi-hop.max-hops\""));
    }

    @Test
    public void multiHopAutoConfiguresWhenEnabledAndBacksOffByDefault() {
        // Default: disabled, RagPipeline uses direct single-hop RagService
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withPropertyValues(
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertEquals(0, context.getBeansOfType(MultiHopBridgePlanner.class).size());
                    RagPipeline pipeline = context.getBean(RagPipeline.class);
                    Assert.assertFalse(pipeline.getRagService() instanceof MultiHopRagService);
                });

        // Opt-in: ai.rag.multi-hop.enabled=true auto-wires MultiHopBridgePlanner and wraps RagPipeline's RagService
        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withPropertyValues(
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat",
                        "ai.rag.multi-hop.enabled=true",
                        "ai.rag.multi-hop.max-hops=4"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertNotNull(context.getBean(MultiHopBridgePlanner.class));
                    RagPipeline pipeline = context.getBean(RagPipeline.class);
                    Assert.assertTrue(pipeline.getRagService() instanceof MultiHopRagService);
                    MultiHopRagService multiHop = (MultiHopRagService) pipeline.getRagService();
                    Assert.assertEquals(4, multiHop.getDefaultMaxHops());
                });
    }

    @Test
    public void defaultStackHonorsTopKBlankEmbeddingCustomVectorStoreAndMultiHopSingleRerankScope() throws Exception {
        // 1. Combined auto-config + user @Bean public VectorStore vectorStore() + blank embeddingModel + top-k=2
        combinedRunner
                .withUserConfiguration(CustomVectorStoreBeanConfig.class)
                .withPropertyValues(
                        "ai.rag.default-dataset=bm25_kb",
                        "ai.rag.retrieval.top-k=2",
                        "ai.rag.web.enabled=true"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    RagService ragService = context.getBean(RagService.class);
                    LexicalIndexStore lexicalStore = context.getBean(LexicalIndexStore.class);
                    RagToolset toolset = context.getBean(RagToolset.class);

                    Assert.assertNull("Blank ai.rag.embedding-model must not become 'default'",
                            toolset.getRagTool().getEmbeddingModel());

                    // Populate 4 BM25 chunks and verify ai.rag.retrieval.top-k=2 is actually honored
                    lexicalStore.upsert("bm25_kb", Arrays.asList(
                            RagChunk.builder().chunkId("b1").documentId("d1").content("alpha reset guide step one").build(),
                            RagChunk.builder().chunkId("b2").documentId("d2").content("alpha reset guide step two").build(),
                            RagChunk.builder().chunkId("b3").documentId("d3").content("alpha reset guide step three").build(),
                            RagChunk.builder().chunkId("b4").documentId("d4").content("alpha reset guide step four").build()
                    ));
                    RagResult result = ragService.search(RagQuery.builder()
                            .dataset("bm25_kb")
                            .query("alpha reset guide")
                            .build());
                    Assert.assertEquals("ai.rag.retrieval.top-k=2 must bound results when query.topK is unset",
                            2, result.getHits().size());
                    Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, result.getConfidenceStatus());
                    Assert.assertNull("NoopReranker must not fabricate rerankScore",
                            result.getHits().get(0).getRerankScore());
                });

        // 2. MultiHop enabled: single RagService bean shared across RagService/RagPipeline/RagToolset/RagMcpServerAdapter,
        //    and counting Reranker runs exactly once per query (zero double rerank).
        final AtomicInteger rerankCalls = new AtomicInteger(0);
        Reranker countingReranker = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                rerankCalls.incrementAndGet();
                List<RagHit> out = new ArrayList<RagHit>(hits.size());
                for (RagHit hit : hits) {
                    RagHit copy = RagHit.builder()
                            .id(hit.getId())
                            .documentId(hit.getDocumentId())
                            .content(hit.getContent())
                            .sourceName(hit.getSourceName())
                            .score(Float.valueOf(0.89f))
                            .retrievalScore(hit.getRetrievalScore())
                            .fusionScore(hit.getFusionScore())
                            .rerankScore(Float.valueOf(0.89f))
                            .retrieverSource(hit.getRetrieverSource())
                            .metadata(hit.getMetadata())
                            .build();
                    out.add(copy);
                }
                return out;
            }
        };
        MultiHopBridgePlanner twoHopPlanner = new MultiHopBridgePlanner() {
            @Override
            public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
                if (request.getCurrentHop() == 1) {
                    return MultiHopDecision.continueWith(
                            Collections.singletonList("XR-3000 Pro PoE voltage"),
                            Collections.singletonList("XR-3000 Pro"),
                            "need PoE spec");
                }
                return MultiHopDecision.sufficient("done");
            }
        };

        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withBean(Reranker.class, () -> countingReranker)
                .withBean(MultiHopBridgePlanner.class, () -> twoHopPlanner)
                .withPropertyValues(
                        "ai.rag.default-dataset=mh_kb",
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat",
                        "ai.rag.multi-hop.enabled=true",
                        "ai.rag.multi-hop.max-hops=3"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    RagService ragService = context.getBean(RagService.class);
                    RagPipeline pipeline = context.getBean(RagPipeline.class);
                    RagToolset toolset = context.getBean(RagToolset.class);
                    Assert.assertTrue("Primary RagService bean must be MultiHopRagService",
                            ragService instanceof MultiHopRagService);
                    Assert.assertSame("RagPipeline must share the MultiHopRagService bean",
                            ragService, pipeline.getRagService());

                    LexicalIndexStore lex = context.getBean(LexicalIndexStore.class);
                    lex.upsert("mh_kb", Arrays.asList(
                            RagChunk.builder().chunkId("m1").documentId("doc-1")
                                    .content("Reset XR-3000 Pro via button for 10 seconds.").build(),
                            RagChunk.builder().chunkId("m2").documentId("doc-2")
                                    .content("XR-3000 Pro PoE voltage is 48V.").build()
                    ));

                    // Multi-hop query -> reranker invoked exactly once
                    rerankCalls.set(0);
                    RagResult multiRes = ragService.search(RagQuery.builder()
                            .dataset("mh_kb")
                            .query("Reset XR-3000 Pro")
                            .build());
                    Assert.assertEquals("Multi-hop must invoke reranker exactly once (no double rerank)",
                            1, rerankCalls.get());
                    Assert.assertFalse(multiRes.getHits().isEmpty());

                    // RagToolset must ALSO route through the same MultiHopRagService bean with single rerank
                    rerankCalls.set(0);
                    io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor toolExec = toolset.executor();
                    String toolOut = toolExec.execute(AgentToolCall.builder()
                            .name("knowledge_search")
                            .arguments("{\"query\":\"Reset XR-3000 Pro\"}")
                            .build());
                    Assert.assertTrue(toolOut.contains("48V"));
                    Assert.assertEquals("RagToolset multi-hop must invoke reranker exactly once",
                            1, rerankCalls.get());
                    Assert.assertEquals(2, ((RagResult) toolExec.lastTrace()).getTrace().getHops().size());

                    // RagMcpServerAdapter must ALSO route through the same MultiHopRagService bean with single rerank
                    rerankCalls.set(0);
                    RagMcpServerAdapter mcpAdapter = context.getBean(RagMcpServerAdapter.class);
                    Map<String, Object> mcpArgs = new LinkedHashMap<String, Object>();
                    mcpArgs.put("query", "Reset XR-3000 Pro");
                    RagMcpServerAdapter.McpRagToolCallResult mcpRes =
                            mcpAdapter.callTool(RagMcpServerAdapter.TOOL_KNOWLEDGE_SEARCH, mcpArgs);
                    Assert.assertFalse(mcpRes.isError());
                    Assert.assertTrue(mcpRes.getTextContent().contains("48V"));
                    Assert.assertEquals("RagMcpServerAdapter multi-hop must invoke reranker exactly once",
                            1, rerankCalls.get());

                    // Single-hop override (maxHops=1) -> reranker invoked exactly once
                    rerankCalls.set(0);
                    ragService.search(RagQuery.builder()
                            .dataset("mh_kb")
                            .query("Reset XR-3000 Pro")
                            .maxHops(Integer.valueOf(1))
                            .build());
                    Assert.assertEquals("Single-hop override must invoke reranker exactly once",
                            1, rerankCalls.get());
                });
    }

    @Test
    public void restControllerEnforcesAssetAclDistillAclMutationAuthConflict409SlashDeleteAndSourceUriGuard() throws Exception {
        final AtomicReference<String> activeTenant = new AtomicReference<String>("tenant-a");
        final AtomicBoolean allowMutations = new AtomicBoolean(true);

        RagWebRequestAuthorizer authorizer = new RagWebRequestAuthorizer() {
            @Override
            public FilterExpression resolveFilter() {
                return FilterExpression.eq("tenant", activeTenant.get());
            }

            @Override
            public boolean canMutate(String operation, String dataset, String resourceId) {
                return allowMutations.get();
            }
        };

        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withBean(RagWebRequestAuthorizer.class, () -> authorizer)
                .withPropertyValues(
                        "ai.rag.default-dataset=sec_rest_kb",
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat",
                        "ai.rag.web.enabled=true",
                        "ai.rag.web.allowed-source-uri-hosts[0]=docs.example.com"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    RagRestController controller = context.getBean(RagRestController.class);
                    MediaAssetStore assetStore = context.getBean(MediaAssetStore.class);

                    // 1. Ingest tenant-a and tenant-b docs (including slash-containing documentId)
                    //    Note: FakeEmbeddingService maps "poe"/"48v" vs "reset" to orthogonal high dimensions (cosine ~0.59 < 0.75)
                    controller.ingest(RagRestController.IngestPayload.builder()
                            .dataset("sec_rest_kb")
                            .documentId("folder/sub/doc-a")
                            .tenant("tenant-a")
                            .knowledgeLayer("OFFICIAL_DOC")
                            .content("Tenant A official PoE policy: 48V power limit.")
                            .build());
                    controller.ingest(RagRestController.IngestPayload.builder()
                            .dataset("sec_rest_kb")
                            .documentId("doc-b")
                            .tenant("tenant-b")
                            .knowledgeLayer("OFFICIAL_DOC")
                            .content("Tenant B secret reset code is 9999.")
                            .build());

                    // 2. GET /assets/{assetId} fail-closed via server ACL filter (no explicit canAccessAsset override needed)
                    assetStore.save(MediaAsset.builder()
                            .assetId("asset-a")
                            .dataset("sec_rest_kb")
                            .documentId("folder/sub/doc-a")
                            .mimeType("image/png")
                            .bytes(new byte[]{1, 2})
                            .build());
                    assetStore.save(MediaAsset.builder()
                            .assetId("asset-b")
                            .dataset("sec_rest_kb")
                            .documentId("doc-b")
                            .mimeType("image/png")
                            .bytes(new byte[]{3, 4})
                            .build());
                    assetStore.save(MediaAsset.builder()
                            .assetId("asset-orphan")
                            .mimeType("image/png")
                            .bytes(new byte[]{5, 6})
                            .build());

                    activeTenant.set("tenant-a");
                    Assert.assertEquals(HttpStatus.OK, controller.getAsset("asset-a").getStatusCode());
                    Assert.assertEquals(HttpStatus.FORBIDDEN, controller.getAsset("asset-b").getStatusCode());
                    Assert.assertEquals("Unverifiable asset without metadata must fail closed with 403",
                            HttpStatus.FORBIDDEN, controller.getAsset("asset-orphan").getStatusCode());

                    // 3. POST /distill/candidates forwards server ACL to checkConflicts (tenant-a cannot conflict with tenant-b doc)
                    List<KnowledgeCandidate> tenantACandidates = controller.distillCandidates(
                            RagRestController.DistillCandidatesRequest.builder()
                                    .dataset("sec_rest_kb")
                                    .checkConflicts(true)
                                    .feedbackRecords(Collections.singletonList(FeedbackRecord.builder()
                                            .query("Tenant B secret reset code")
                                            .correctedAnswer("Reset code is 1234")
                                            .rating(FeedbackRecord.Rating.CORRECTED)
                                            .build()))
                                    .build());
                    Assert.assertEquals(1, tenantACandidates.size());
                    Assert.assertEquals("Tenant-A conflict check must not see Tenant-B private docs",
                            KnowledgeCandidate.Status.PENDING_REVIEW, tenantACandidates.get(0).getStatus());

                    // Positive control: Tenant-B running the same distill sees its own doc-b -> CONFLICT_DETECTED
                    activeTenant.set("tenant-b");
                    List<KnowledgeCandidate> tenantBCandidates = controller.distillCandidates(
                            RagRestController.DistillCandidatesRequest.builder()
                                    .dataset("sec_rest_kb")
                                    .checkConflicts(true)
                                    .feedbackRecords(Collections.singletonList(FeedbackRecord.builder()
                                            .query("Tenant B secret reset code")
                                            .correctedAnswer("Reset code is 1234")
                                            .rating(FeedbackRecord.Rating.CORRECTED)
                                            .build()))
                                    .build());
                    Assert.assertEquals(1, tenantBCandidates.size());
                    Assert.assertEquals("Tenant-B conflict check must detect conflict against its own official doc",
                            KnowledgeCandidate.Status.CONFLICT_DETECTED, tenantBCandidates.get(0).getStatus());
                    activeTenant.set("tenant-a");

                    // 4. IllegalStateException on CONFLICT_DETECTED approve maps to HTTP 409 Conflict
                    KnowledgeCandidateStore candStore = context.getBean(KnowledgeCandidateStore.class);
                    KnowledgeCandidate conflictCand = KnowledgeCandidate.builder()
                            .candidateId("kc-conflict")
                            .question("meal limit")
                            .canonicalAnswer("$999")
                            .status(KnowledgeCandidate.Status.CONFLICT_DETECTED)
                            .build();
                    candStore.save(conflictCand);
                    try {
                        controller.approveCandidate("kc-conflict",
                                RagRestController.ApproveCandidateRequest.builder()
                                        .approvedBy("admin")
                                        .dataset("sec_rest_kb")
                                        .forceApproveConflicts(false)
                                        .build());
                        Assert.fail("Expected IllegalStateException for unforced conflict approval");
                    } catch (IllegalStateException ex) {
                        ResponseEntity<Map<String, Object>> resp = controller.handleIllegalState(ex);
                        Assert.assertEquals(HttpStatus.CONFLICT, resp.getStatusCode());
                    }

                    // 5. DELETE /documents/{dataset}?documentId=folder/sub/doc-a handles slash-containing documentId
                    ResponseEntity<Map<String, Object>> delResp =
                            controller.deleteDocumentByQuery("sec_rest_kb", "folder/sub/doc-a");
                    Assert.assertEquals(HttpStatus.OK, delResp.getStatusCode());
                    Assert.assertEquals("folder/sub/doc-a", delResp.getBody().get("documentId"));
                    Assert.assertEquals(Boolean.TRUE, delResp.getBody().get("deleted"));

                    // 6. sourceUri SSRF/scheme/whitelist validation
                    try {
                        controller.ingest(RagRestController.IngestPayload.builder()
                                .dataset("sec_rest_kb")
                                .sourceUri("file:///etc/passwd")
                                .build());
                        Assert.fail("file:// scheme must be rejected");
                    } catch (IllegalArgumentException expected) {
                        Assert.assertTrue(expected.getMessage().contains("scheme"));
                    }
                    try {
                        controller.ingest(RagRestController.IngestPayload.builder()
                                .dataset("sec_rest_kb")
                                .sourceUri("http://127.0.0.1:8080/internal")
                                .build());
                        Assert.fail("Loopback host must be rejected");
                    } catch (IllegalArgumentException expected) {
                        Assert.assertTrue(expected.getMessage().contains("host") || expected.getMessage().contains("allowed"));
                    }
                    try {
                        controller.ingest(RagRestController.IngestPayload.builder()
                                .dataset("sec_rest_kb")
                                .sourceUri("https://evil.example.org/doc.pdf")
                                .build());
                        Assert.fail("Non-allowlisted host must be rejected");
                    } catch (IllegalArgumentException expected) {
                        Assert.assertTrue(expected.getMessage().contains("allowed-source-uri-hosts"));
                    }

                    // 7. canMutate == false blocks write/delete/annotation/distill endpoints with 403 handler
                    allowMutations.set(false);
                    try {
                        controller.ingest(RagRestController.IngestPayload.builder()
                                .dataset("sec_rest_kb").content("blocked").build());
                        Assert.fail("Expected RagAccessDeniedException on ingest");
                    } catch (RagRestSecuritySupport.RagAccessDeniedException ex) {
                        Assert.assertEquals(HttpStatus.FORBIDDEN, controller.handleAccessDenied(ex).getStatusCode());
                    }
                    try {
                        controller.deleteDocumentByQuery("sec_rest_kb", "doc-b");
                        Assert.fail("Expected RagAccessDeniedException on delete");
                    } catch (RagRestSecuritySupport.RagAccessDeniedException expected) {
                        Assert.assertTrue(expected.getMessage().contains("delete_document"));
                    }
                    try {
                        controller.rejectCandidate("kc-conflict");
                        Assert.fail("Expected RagAccessDeniedException on reject");
                    } catch (RagRestSecuritySupport.RagAccessDeniedException expected) {
                        Assert.assertTrue(expected.getMessage().contains("distill_reject"));
                    }
                });
    }

    @Test
    public void sourceUriBlocksLocalhostLoopbackAndPrivateLiteralIpsWithoutAllowlist() {
        RagProperties defaultProps = new RagProperties();
        String[] blockedUris = new String[]{
                "http://localhost:8080/a",
                "http://sub.localhost/a",
                "http://127.0.0.1/a",
                "http://127.10.20.30:9000/a",
                "http://[::1]/a",
                "http://[::]/a",
                "http://[fc00::1]/a",
                "http://[fd12:3456::1]/a",
                "http://[fe80::1]/a",
                "http://[::ffff:127.0.0.1]/a",
                "http://0.0.0.0/a",
                "http://10.0.0.5/a",
                "http://172.16.0.1/a",
                "http://192.168.1.1/a",
                "http://169.254.169.254/latest/meta-data/"
        };
        for (String blocked : blockedUris) {
            try {
                RagRestSecuritySupport.validateSourceUri(blocked, defaultProps);
                Assert.fail("Expected local/private sourceUri to be rejected without allowlist: " + blocked);
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("not allowed"));
            }
        }
        Assert.assertEquals("https://docs.example.com/guide",
                RagRestSecuritySupport.validateSourceUri("https://docs.example.com/guide", defaultProps));

        // Explicit operator allowlist override permits configured internal host while keeping metadata IP blocked
        RagProperties allowlistProps = new RagProperties();
        allowlistProps.getWeb().setAllowedSourceUriHosts(Collections.singletonList("10.0.0.5"));
        Assert.assertEquals("http://10.0.0.5/guide",
                RagRestSecuritySupport.validateSourceUri("http://10.0.0.5/guide", allowlistProps));
        try {
            RagRestSecuritySupport.validateSourceUri("http://169.254.169.254/latest/meta-data/", allowlistProps);
            Assert.fail("Cloud metadata IP must remain blocked even with allowlist");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("not allowed"));
        }
    }

    @Test
    public void restControllerRetainsFilterExpressionResolverWhenAuthorizerReturnsNullAndNormalizesMutationDataset() throws Exception {
        final AtomicReference<String> activeTenant = new AtomicReference<String>("tenant-a");
        final List<String> observedMutationDatasets = new ArrayList<String>();

        RagFilterExpressionResolver tenantResolver = () -> FilterExpression.eq("tenant", activeTenant.get());
        RagWebRequestAuthorizer mutationOnlyAuthorizer = new RagWebRequestAuthorizer() {
            @Override
            public FilterExpression resolveFilter() {
                return null;
            }

            @Override
            public boolean canMutate(String operation, String dataset, String resourceId) {
                observedMutationDatasets.add(operation + ":" + dataset);
                return true;
            }
        };

        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withBean(RagFilterExpressionResolver.class, () -> tenantResolver)
                .withBean(RagWebRequestAuthorizer.class, () -> mutationOnlyAuthorizer)
                .withPropertyValues(
                        "ai.rag.default-dataset=dual_acl_kb",
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat",
                        "ai.rag.web.enabled=true"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    RagRestController controller = context.getBean(RagRestController.class);
                    MediaAssetStore assetStore = context.getBean(MediaAssetStore.class);

                    // N-02: ingest with null dataset normalizes to defaultDataset before canMutate(...)
                    controller.ingest(RagRestController.IngestPayload.builder()
                            .documentId("doc-a")
                            .tenant("tenant-a")
                            .knowledgeLayer("OFFICIAL_DOC")
                            .content("Tenant A official PoE policy: 48V power limit.")
                            .build());
                    Assert.assertTrue("canMutate must receive normalized defaultDataset on ingest",
                            observedMutationDatasets.contains("ingest:dual_acl_kb"));

                    controller.ingest(RagRestController.IngestPayload.builder()
                            .dataset("dual_acl_kb")
                            .documentId("doc-b")
                            .tenant("tenant-b")
                            .knowledgeLayer("OFFICIAL_DOC")
                            .content("Tenant B secret reset code is 9999.")
                            .build());

                    assetStore.save(MediaAsset.builder()
                            .assetId("dual-asset-a")
                            .dataset("dual_acl_kb")
                            .documentId("doc-a")
                            .mimeType("image/png")
                            .bytes(new byte[]{1, 2})
                            .build());
                    assetStore.save(MediaAsset.builder()
                            .assetId("dual-asset-b")
                            .dataset("dual_acl_kb")
                            .documentId("doc-b")
                            .mimeType("image/png")
                            .bytes(new byte[]{3, 4})
                            .build());

                    // F-04: RagFilterExpressionResolver must stay enforced across /search, /ask, /assets, /distill/candidates
                    activeTenant.set("tenant-a");
                    RagResult searchA = controller.search(RagQuery.builder()
                            .dataset("dual_acl_kb")
                            .query("Tenant B secret reset code")
                            .build());
                    for (RagHit hit : searchA.getHits()) {
                        Assert.assertNotEquals("Tenant B doc must not leak on /search", "doc-b", hit.getDocumentId());
                    }

                    RagAskResponse spoofedAsk = controller.ask(RagAskRequest.builder()
                            .dataset("dual_acl_kb")
                            .query("Tenant B secret reset code")
                            .filter(Collections.<String, Object>singletonMap("tenant", "tenant-b"))
                            .build());
                    Assert.assertTrue("Spoofed /ask must abstain when resolver enforces tenant-a", spoofedAsk.isAbstained());

                    Assert.assertEquals(HttpStatus.OK, controller.getAsset("dual-asset-a").getStatusCode());
                    Assert.assertEquals("Tenant-B asset must return 403 when authorizer.resolveFilter() is null",
                            HttpStatus.FORBIDDEN, controller.getAsset("dual-asset-b").getStatusCode());

                    List<KnowledgeCandidate> candsA = controller.distillCandidates(
                            RagRestController.DistillCandidatesRequest.builder()
                                    .dataset("dual_acl_kb")
                                    .checkConflicts(true)
                                    .feedbackRecords(Collections.singletonList(FeedbackRecord.builder()
                                            .query("Tenant B secret reset code")
                                            .correctedAnswer("Reset code is 1234")
                                            .rating(FeedbackRecord.Rating.CORRECTED)
                                            .build()))
                                    .build());
                    Assert.assertEquals(KnowledgeCandidate.Status.PENDING_REVIEW, candsA.get(0).getStatus());

                    // N-02: approve with null dataset normalizes to defaultDataset before canMutate(...)
                    observedMutationDatasets.clear();
                    controller.approveCandidate(candsA.get(0).getCandidateId(),
                            RagRestController.ApproveCandidateRequest.builder()
                                    .approvedBy("kb-admin")
                                    .build());
                    Assert.assertTrue("canMutate must receive normalized defaultDataset on approve",
                            observedMutationDatasets.contains("distill_approve:dual_acl_kb"));
                });
    }

    @Test
    public void multiHopAutoConfigurationPreservesFullTopKPoolBeforeUnifiedReranking() throws Exception {
        Reranker promoteFourth = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                List<RagHit> out = new ArrayList<RagHit>(hits.size());
                for (RagHit hit : hits) {
                    RagHit copy = RagHit.builder()
                            .id(hit.getId())
                            .documentId(hit.getDocumentId())
                            .content(hit.getContent())
                            .score(Float.valueOf("c-4".equals(hit.getId()) ? 0.99f : 0.30f))
                            .retrievalScore(hit.getRetrievalScore())
                            .fusionScore(hit.getFusionScore())
                            .rerankScore(Float.valueOf("c-4".equals(hit.getId()) ? 0.99f : 0.30f))
                            .retrieverSource(hit.getRetrieverSource())
                            .metadata(hit.getMetadata())
                            .build();
                    out.add(copy);
                }
                Collections.sort(out, new java.util.Comparator<RagHit>() {
                    @Override
                    public int compare(RagHit a, RagHit b) {
                        return Float.compare(b.getRerankScore().floatValue(), a.getRerankScore().floatValue());
                    }
                });
                return out;
            }
        };
        MultiHopBridgePlanner earlyStopPlanner = new MultiHopBridgePlanner() {
            @Override
            public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
                return MultiHopDecision.sufficient("enough");
            }
        };

        standaloneRunner
                .withBean(VectorStore.class, InMemoryVectorStore::new)
                .withBean(IEmbeddingService.class, FakeEmbeddingService::new)
                .withBean(IChatService.class, FakeChatService::new)
                .withBean(Reranker.class, () -> promoteFourth)
                .withBean(MultiHopBridgePlanner.class, () -> earlyStopPlanner)
                .withPropertyValues(
                        "ai.rag.default-dataset=pool_kb",
                        "ai.rag.embedding-model=fake-embed",
                        "ai.rag.chat-model=fake-chat",
                        "ai.rag.retrieval.top-k=8",
                        "ai.rag.retrieval.final-top-k=2",
                        "ai.rag.multi-hop.enabled=true"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    RagService ragService = context.getBean(RagService.class);
                    LexicalIndexStore lex = context.getBean(LexicalIndexStore.class);
                    lex.upsert("pool_kb", Arrays.asList(
                            RagChunk.builder().chunkId("c-1").documentId("d1").content("alpha guide alpha alpha alpha").build(),
                            RagChunk.builder().chunkId("c-2").documentId("d2").content("alpha guide alpha alpha").build(),
                            RagChunk.builder().chunkId("c-3").documentId("d3").content("alpha guide alpha").build(),
                            RagChunk.builder().chunkId("c-4").documentId("d4").content("alpha guide target fourth").build(),
                            RagChunk.builder().chunkId("c-5").documentId("d5").content("alpha guide fifth").build()
                    ));
                    RagResult res = ragService.search(RagQuery.builder()
                            .dataset("pool_kb")
                            .query("alpha guide")
                            .includeTrace(false)
                            .build());
                    Assert.assertEquals(2, res.getHits().size());
                    Assert.assertEquals("Candidate #4 must survive delegate retrieval and rank #1 after unified rerank",
                            "c-4", res.getHits().get(0).getId());
                });
    }

    @Configuration
    static class CustomVectorStoreBeanConfig {
        @Bean
        public VectorStore vectorStore() {
            return new InMemoryVectorStore();
        }
    }

    static class RecordingRagAguiAdapter extends RagAguiAdapter {
        final List<String> events = new CopyOnWriteArrayList<String>();

        @Override
        public void emitRunStarted(AiSseSink sink, String threadId, String runId, String query) throws IOException {
            events.add("RUN_STARTED");
            super.emitRunStarted(sink, threadId, runId, query);
        }

        @Override
        public void emitRagStageStarted(AiSseSink sink, String stageName) throws IOException {
            events.add("STAGE_STARTED:" + stageName);
            super.emitRagStageStarted(sink, stageName);
        }

        @Override
        public void emitRagStageFinished(AiSseSink sink, String stageName, long elapsedMs, Integer hitCount) throws IOException {
            events.add("STAGE_FINISHED:" + stageName);
            super.emitRagStageFinished(sink, stageName, elapsedMs, hitCount);
        }

        @Override
        public void emitIngestionProgress(AiSseSink sink, String threadId, String runId, IngestionProgressEvent event) throws IOException {
            events.add("INGEST_PROGRESS");
            super.emitIngestionProgress(sink, threadId, runId, event);
        }

        @Override
        public void emitRunFinished(AiSseSink sink, String threadId, String runId, Object result) throws IOException {
            events.add("RUN_FINISHED");
            super.emitRunFinished(sink, threadId, runId, result);
        }
    }

    static final class SimpleMultipartFile implements MultipartFile {
        private final String name;
        private final String originalFilename;
        private final String contentType;
        private final byte[] bytes;

        SimpleMultipartFile(String name, String originalFilename, String contentType, byte[] bytes) {
            this.name = name;
            this.originalFilename = originalFilename;
            this.contentType = contentType;
            this.bytes = bytes == null ? new byte[0] : bytes.clone();
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getOriginalFilename() {
            return originalFilename;
        }

        @Override
        public String getContentType() {
            return contentType;
        }

        @Override
        public boolean isEmpty() {
            return bytes.length == 0;
        }

        @Override
        public long getSize() {
            return bytes.length;
        }

        @Override
        public byte[] getBytes() {
            return bytes.clone();
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(bytes);
        }

        @Override
        public void transferTo(File dest) throws IOException {
            Files.write(dest.toPath(), bytes);
        }
    }

    private void assertChunkerType(String strategy, Class<? extends Chunker> expectedType) {
        standaloneRunner
                .withPropertyValues(
                        "ai.rag.chunking.strategy=" + strategy,
                        "ai.rag.chunking.contextual-prefix=false"
                )
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertTrue("Expected " + expectedType.getSimpleName() + " for strategy " + strategy,
                            expectedType.isInstance(context.getBean(Chunker.class)));
                });
    }

    static final class FakeEmbeddingService implements IEmbeddingService {

        @Override
        public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
            return embedding(embeddingReq);
        }

        @Override
        public EmbeddingResponse embedding(Embedding embeddingReq) {
            List<String> texts = extractInputs(embeddingReq);
            List<EmbeddingObject> objects = new ArrayList<EmbeddingObject>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                EmbeddingObject obj = new EmbeddingObject();
                obj.setIndex(i);
                obj.setEmbedding(toVector(texts.get(i)));
                objects.add(obj);
            }
            EmbeddingResponse response = new EmbeddingResponse();
            response.setData(objects);
            response.setModel(embeddingReq == null ? "fake-embed" : embeddingReq.getModel());
            return response;
        }

        @SuppressWarnings("unchecked")
        private static List<String> extractInputs(Embedding req) {
            if (req == null || req.getInput() == null) {
                return Collections.singletonList("");
            }
            Object input = req.getInput();
            if (input instanceof String) {
                return Collections.singletonList((String) input);
            }
            if (input instanceof List) {
                List<?> raw = (List<?>) input;
                List<String> out = new ArrayList<String>(raw.size());
                for (Object item : raw) {
                    out.add(item == null ? "" : String.valueOf(item));
                }
                return out;
            }
            return Collections.singletonList(String.valueOf(input));
        }

        private static List<Float> toVector(String text) {
            String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
            float f0 = lower.contains("reset") ? 0.9f : 0.2f;
            float f1 = lower.contains("poe") || lower.contains("48v") ? 0.9f : 0.2f;
            float f2 = lower.contains("xr-3000") ? 0.9f : 0.3f;
            float f3 = 0.5f;
            return Arrays.asList(Float.valueOf(f0), Float.valueOf(f1), Float.valueOf(f2), Float.valueOf(f3));
        }
    }

    static final class FakeChatService implements IChatService {

        @Override
        public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
            return chatCompletion(chatCompletion);
        }

        @Override
        public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
            Choice choice = new Choice();
            choice.setIndex(0);
            choice.setMessage(ChatMessage.withAssistant(
                    "Hold the reset button on the XR-3000 Pro for 10 seconds to reset it [S1]."));
            choice.setFinishReason("stop");

            Usage usage = new Usage();
            usage.setPromptTokens(20L);
            usage.setCompletionTokens(15L);
            usage.setTotalTokens(35L);

            ChatCompletionResponse response = new ChatCompletionResponse();
            response.setChoices(Collections.singletonList(choice));
            response.setUsage(usage);
            return response;
        }

        @Override
        public void chatCompletionStream(String baseUrl,
                                         String apiKey,
                                         ChatCompletion chatCompletion,
                                         SseListener eventSourceListener) {
            throw new UnsupportedOperationException("Fallback to blocking in unit test");
        }

        @Override
        public void chatCompletionStream(ChatCompletion chatCompletion, SseListener eventSourceListener) {
            throw new UnsupportedOperationException("Fallback to blocking in unit test");
        }
    }
}
