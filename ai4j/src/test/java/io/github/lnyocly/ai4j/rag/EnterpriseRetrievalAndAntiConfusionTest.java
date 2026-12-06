package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.config.ElasticsearchConfig;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rerank.entity.RerankRequest;
import io.github.lnyocly.ai4j.rerank.entity.RerankResponse;
import io.github.lnyocly.ai4j.rerank.entity.RerankResult;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IRerankService;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import io.github.lnyocly.ai4j.vector.store.memory.InMemoryVectorStore;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class EnterpriseRetrievalAndAntiConfusionTest {

    @Test
    public void shouldTokenizeCompoundIdentifiersCjkBigramsAndMinimalStopwords() {
        DefaultTextTokenizer tokenizer = new DefaultTextTokenizer();

        List<String> modelTokens = tokenizer.tokenize("XR-3000-Pro STM32F407 GB/T-1234");
        Assert.assertTrue(modelTokens.contains("xr-3000-pro"));
        Assert.assertTrue(modelTokens.contains("xr"));
        Assert.assertTrue(modelTokens.contains("3000"));
        Assert.assertTrue(modelTokens.contains("pro"));
        Assert.assertTrue(modelTokens.contains("stm32f407"));
        Assert.assertTrue(modelTokens.contains("gb/t-1234"));
        Assert.assertTrue(modelTokens.contains("gb"));
        Assert.assertTrue(modelTokens.contains("1234"));

        List<String> cjkTokens = tokenizer.tokenize("电源模块参数");
        Assert.assertTrue(cjkTokens.contains("电"));
        Assert.assertTrue(cjkTokens.contains("电源"));
        Assert.assertTrue(cjkTokens.contains("源模"));
        Assert.assertTrue(cjkTokens.contains("模块"));
        Assert.assertTrue(cjkTokens.contains("参数"));

        List<String> filtered = tokenizer.tokenize("vacation policy for the employees");
        Assert.assertFalse(filtered.contains("for"));
        Assert.assertFalse(filtered.contains("the"));
        Assert.assertTrue(filtered.contains("vacation"));

        // Single-stopword queries must never go empty
        Assert.assertEquals(Collections.singletonList("the"), tokenizer.tokenize("the"));
        Assert.assertEquals(Collections.singletonList("的"), tokenizer.tokenize("的"));
    }

    @Test
    public void shouldEnforceMultiTenantIsolationAndHydrationInBm25AndInMemoryLexicalStore() throws Exception {
        RagBoundingBox box = RagBoundingBox.fromNormalized1000(4, 100, 200, 500, 350);
        RagMediaRef media = RagMediaRef.builder()
                .assetId("img-1")
                .url("https://cdn.example.com/xr3000pro.png")
                .caption("XR-3000-Pro schematic")
                .pageNumber(4)
                .build();

        RagChunk tenantAChunk = RagChunk.builder()
                .chunkId("c-a1")
                .documentId("doc-a")
                .parentChunkId("parent-a")
                .chunkRole(ChunkRole.CHILD)
                .content("XR-3000-Pro rated power is 120W")
                .displayContent("XR-3000-Pro rated power: 120W")
                .pageNumber(4)
                .pageEnd(5)
                .sectionTitle("Electrical Specs")
                .sectionPath(Arrays.asList("Chapter 2", "Electrical Specs"))
                .charStart(10)
                .charEnd(45)
                .bboxes(Collections.singletonList(box))
                .mediaRefs(Collections.singletonList(media))
                .entityKeys(Collections.singletonList("XR-3000 Pro"))
                .metadata(mapOf(
                        RagMetadataKeys.DATASET, "tenant_a",
                        RagMetadataKeys.ALLOWED_ROLES, Arrays.asList("engineer"),
                        RagMetadataKeys.ENTITY_LABEL, "XR-3000 Pro",
                        RagMetadataKeys.VERSION, "v2.0",
                        RagMetadataKeys.KNOWLEDGE_LAYER, "official"
                ))
                .build();

        RagChunk tenantBChunk = RagChunk.builder()
                .chunkId("c-b1")
                .documentId("doc-b")
                .content("XR-3000-Pro rated power is 999W secret tenant B")
                .metadata(mapOf(
                        RagMetadataKeys.DATASET, "tenant_b",
                        RagMetadataKeys.ALLOWED_ROLES, Arrays.asList("engineer")
                ))
                .build();

        // Direct Bm25Retriever strict dataset + ACL isolation + full field hydration
        Bm25Retriever directBm25 = Bm25Retriever.fromChunks(Arrays.asList(tenantAChunk, tenantBChunk));
        List<RagHit> directHits = directBm25.retrieve(RagQuery.builder()
                .query("XR-3000-Pro rated power")
                .dataset("tenant_a")
                .filterExpression(FilterExpression.containsAny(RagMetadataKeys.ALLOWED_ROLES, Arrays.asList("engineer")))
                .topK(5)
                .build());
        Assert.assertEquals(1, directHits.size());
        RagHit hydrated = directHits.get(0);
        Assert.assertEquals("c-a1", hydrated.getId());
        Assert.assertEquals("parent-a", hydrated.getParentChunkId());
        Assert.assertEquals(ChunkRole.CHILD, hydrated.getChunkRole());
        Assert.assertEquals(Integer.valueOf(5), hydrated.getPageEnd());
        Assert.assertEquals(Arrays.asList("Chapter 2", "Electrical Specs"), hydrated.getSectionPath());
        Assert.assertEquals(Integer.valueOf(10), hydrated.getCharStart());
        Assert.assertEquals(Integer.valueOf(45), hydrated.getCharEnd());
        Assert.assertEquals(1, hydrated.getBboxes().size());
        Assert.assertEquals(1, hydrated.getMediaRefs().size());
        Assert.assertEquals("XR-3000 Pro", hydrated.getEntityLabel());
        Assert.assertEquals("v2.0", hydrated.getVersion());
        Assert.assertEquals("official", hydrated.getKnowledgeLayer());
        Assert.assertEquals("XR-3000-Pro rated power: 120W", hydrated.getDisplayContent());

        // Role denied -> empty
        Assert.assertTrue(directBm25.retrieve(RagQuery.builder()
                .query("XR-3000-Pro rated power")
                .dataset("tenant_a")
                .filterExpression(FilterExpression.containsAny(RagMetadataKeys.ALLOWED_ROLES, Arrays.asList("guest")))
                .build()).isEmpty());

        // InMemoryLexicalIndexStore + JSONL persistence + Bm25Retriever(LexicalIndexStore) adapter
        InMemoryLexicalIndexStore store = new InMemoryLexicalIndexStore();
        Assert.assertEquals(1, store.upsert("tenant_a", Collections.singletonList(tenantAChunk)));
        Assert.assertEquals(1, store.upsert("tenant_b", Collections.singletonList(tenantBChunk)));

        Path jsonl = Files.createTempFile("ai4j-lexical", ".jsonl");
        try {
            store.saveToFile(jsonl);
            InMemoryLexicalIndexStore restored = InMemoryLexicalIndexStore.loadFromFile(jsonl);
            Bm25Retriever adapter = new Bm25Retriever(restored);

            List<RagHit> restoredHits = adapter.retrieve(RagQuery.builder()
                    .query("XR-3000-Pro power")
                    .dataset("tenant_a")
                    .topK(5)
                    .build());
            Assert.assertEquals(1, restoredHits.size());
            Assert.assertEquals("c-a1", restoredHits.get(0).getId());
            Assert.assertEquals("parent-a", restoredHits.get(0).getParentChunkId());

            Assert.assertTrue(restored.deleteByDocument("tenant_a", "doc-a"));
            Assert.assertTrue(restored.search(RagQuery.builder().query("XR-3000-Pro").dataset("tenant_a").build()).isEmpty());
            Assert.assertEquals(1, restored.size("tenant_b"));
            Assert.assertTrue(restored.deleteDataset("tenant_b"));
            Assert.assertEquals(0, restored.size("tenant_b"));
        } finally {
            Files.deleteIfExists(jsonl);
        }
    }

    @Test
    public void shouldExecuteElasticsearchAndPostgresLexicalIndexStoresLocally() throws Exception {
        // ElasticsearchLexicalIndexStore via MockWebServer
        MockWebServer esServer = new MockWebServer();
        esServer.enqueue(new MockResponse().setResponseCode(404)); // HEAD index missing
        esServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"acknowledged\":true}")); // PUT mapping
        esServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"errors\":false}")); // _bulk
        esServer.enqueue(new MockResponse().setResponseCode(200).setBody("{"
                + "\"hits\":{\"hits\":[{"
                + "\"_id\":\"es-1\",\"_score\":4.2,\"_source\":{"
                + "\"chunkId\":\"es-1\",\"documentId\":\"doc-1\",\"parentChunkId\":\"p-1\",\"chunkRole\":\"CHILD\","
                + "\"content\":\"XR-3000-Pro manual\",\"displayContent\":\"XR-3000-Pro manual\","
                + "\"entityKeys\":[\"XR-3000 Pro\"],"
                + "\"metadata\":{\"tenant\":\"acme\",\"entityLabel\":\"XR-3000 Pro\",\"version\":\"v2\"}"
                + "}}]}}"));
        esServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"deleted\":1}")); // deleteByDocument
        esServer.start();
        try {
            ElasticsearchConfig cfg = new ElasticsearchConfig();
            cfg.setHost(esServer.url("/").toString());
            cfg.setIndexName("ai4j_lexical");
            ElasticsearchLexicalIndexStore esStore = new ElasticsearchLexicalIndexStore(new OkHttpClient(), cfg);

            int upserted = esStore.upsert("ds1", Collections.singletonList(RagChunk.builder()
                    .chunkId("es-1").documentId("doc-1").content("XR-3000-Pro manual").build()));
            Assert.assertEquals(1, upserted);

            FilterExpression expr = FilterExpression.and(
                    FilterExpression.eq("tenant", "acme"),
                    FilterExpression.containsAny("allowedRoles", Arrays.asList("eng", "admin")),
                    FilterExpression.range("effectiveFrom", 20240101L, 20261231L),
                    FilterExpression.not(FilterExpression.eq("docStatus", "REVOKED"))
            );
            List<RagHit> hits = esStore.search(RagQuery.builder()
                    .query("XR-3000-Pro")
                    .dataset("ds1")
                    .filterExpression(expr)
                    .topK(5)
                    .build());

            esServer.takeRequest(); // HEAD
            esServer.takeRequest(); // PUT
            RecordedRequest bulkReq = esServer.takeRequest();
            Assert.assertTrue(bulkReq.getBody().readUtf8().contains("\"documentId\":\"doc-1\""));
            RecordedRequest searchReq = esServer.takeRequest();
            String searchJson = searchReq.getBody().readUtf8();
            Assert.assertTrue(searchJson.contains("\"multi_match\""));
            Assert.assertTrue(searchJson.contains("\"title^2\""));
            Assert.assertTrue(searchJson.contains("\"sectionTitle^1.5\""));
            Assert.assertTrue(searchJson.contains("\"content\""));
            Assert.assertTrue(searchJson.contains("\"terms\""));
            Assert.assertTrue(searchJson.contains("\"range\""));
            Assert.assertTrue(searchJson.contains("\"must_not\""));
            Assert.assertEquals(1, hits.size());
            Assert.assertEquals("es-1", hits.get(0).getId());
            Assert.assertEquals("p-1", hits.get(0).getParentChunkId());

            Assert.assertTrue(esStore.deleteByDocument("ds1", "doc-1"));
            RecordedRequest delReq = esServer.takeRequest();
            Assert.assertTrue(delReq.getBody().readUtf8().contains("\"documentId\":\"doc-1\""));
        } finally {
            esServer.shutdown();
        }

        // PostgresLexicalIndexStore via lightweight JDBC Proxy
        final List<String> sqlLog = new ArrayList<String>();
        final List<List<Object>> paramLog = new ArrayList<List<Object>>();
        PostgresLexicalIndexStore pgStore = new PostgresLexicalIndexStore(new PostgresLexicalIndexStore.ConnectionSupplier() {
            @Override
            public Connection get() {
                return createMockPgLexicalConnection(sqlLog, paramLog);
            }
        });

        List<RagHit> pgHits = pgStore.search(RagQuery.builder()
                .query("XR-3000-Pro specs")
                .dataset("ds_pg")
                .topK(2)
                .filterExpression(FilterExpression.and(
                        FilterExpression.eq("tenant", "acme"),
                        FilterExpression.containsAny("allowedRoles", Arrays.asList("eng"))))
                .build());

        Assert.assertEquals(1, sqlLog.size());
        Assert.assertTrue(sqlLog.get(0).contains("to_tsvector('simple', content)"));
        Assert.assertTrue(sqlLog.get(0).contains("plainto_tsquery('simple', ?)"));
        Assert.assertTrue(sqlLog.get(0).contains("ts_rank_cd"));
        Assert.assertTrue(sqlLog.get(0).contains("metadata @> cast(? as jsonb)"));
        Assert.assertEquals("{\"tenant\":\"acme\"}", paramLog.get(0).get(3));
        Assert.assertEquals(Integer.valueOf(50), paramLog.get(0).get(5));
        Assert.assertEquals(1, pgHits.size());
        Assert.assertEquals("pg-hit-ok", pgHits.get(0).getId());
        Assert.assertEquals("XR-3000 Pro", pgHits.get(0).getEntityLabel());
    }

    @Test
    public void shouldSupportDenseMultimodalRedactionAndFullHydration() throws Exception {
        final Embedding[] capturedEmbedding = new Embedding[1];
        IEmbeddingService fakeEmbedding = new IEmbeddingService() {
            @Override
            public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
                return embedding(embeddingReq);
            }

            @Override
            public EmbeddingResponse embedding(Embedding embeddingReq) {
                capturedEmbedding[0] = embeddingReq;
                return EmbeddingResponse.builder()
                        .data(Collections.singletonList(EmbeddingObject.builder()
                                .index(0).embedding(Arrays.asList(1f, 0f)).object("embedding").build()))
                        .model(embeddingReq.getModel()).object("list").build();
            }
        };

        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsert(VectorUpsertRequest.builder()
                .dataset("kb")
                .records(Collections.singletonList(VectorRecord.builder()
                        .id("c-1")
                        .vector(Arrays.asList(1f, 0f))
                        .content("Wiring diagram")
                        .metadata(mapOf(
                                RagMetadataKeys.DOCUMENT_ID, "doc-1",
                                RagMetadataKeys.PARENT_CHUNK_ID, "parent-1",
                                RagMetadataKeys.CHUNK_ROLE, "IMAGE",
                                RagMetadataKeys.DISPLAY_CONTENT, "Clean wiring diagram",
                                RagMetadataKeys.PAGE_NUMBER, 2,
                                RagMetadataKeys.PAGE_END, 3,
                                RagMetadataKeys.SECTION_PATH, Arrays.asList("Manual", "Wiring"),
                                RagMetadataKeys.CHAR_START, 0,
                                RagMetadataKeys.CHAR_END, 14,
                                RagMetadataKeys.ENTITY_KEYS, Collections.singletonList("XR-3000 Pro"),
                                RagMetadataKeys.ENTITY_LABEL, "XR-3000 Pro",
                                RagMetadataKeys.VERSION, "v3",
                                RagMetadataKeys.KNOWLEDGE_LAYER, "official",
                                RagMetadataKeys.ALLOWED_ROLES, Arrays.asList("eng"),
                                RagMetadataKeys.BBOXES, Collections.singletonList(mapOf("page", 2, "x1", 0.1, "y1", 0.2, "x2", 0.8, "y2", 0.9)),
                                RagMetadataKeys.MEDIA_REFS, Collections.singletonList(mapOf("assetId", "img-w", "url", "https://cdn/w.png"))
                        ))
                        .build()))
                .build());

        DenseRetriever retriever = new DenseRetriever(
                fakeEmbedding, store, "qwen3-vl-embed",
                EmbeddingInputAdapter.multimodal(),
                TextRedactor.standardPii());

        List<RagHit> hits = retriever.retrieve(RagQuery.builder()
                .query("contact alice@acme.com about wiring")
                .dataset("kb")
                .queryImages(Collections.singletonList(RagMediaRef.builder().url("https://cdn/query.png").build()))
                .filterExpression(FilterExpression.containsAny(RagMetadataKeys.ALLOWED_ROLES, Arrays.asList("eng")))
                .topK(3)
                .build());

        Assert.assertTrue(capturedEmbedding[0].getInput() instanceof List);
        @SuppressWarnings("unchecked")
        Map<String, Object> item = (Map<String, Object>) ((List<?>) capturedEmbedding[0].getInput()).get(0);
        Assert.assertTrue(String.valueOf(item.get("text")).contains("[REDACTED_EMAIL]"));
        Assert.assertEquals("https://cdn/query.png", item.get("image"));

        Assert.assertEquals(1, hits.size());
        RagHit hit = hits.get(0);
        Assert.assertEquals("parent-1", hit.getParentChunkId());
        Assert.assertEquals(ChunkRole.IMAGE, hit.getChunkRole());
        Assert.assertEquals("Clean wiring diagram", hit.getDisplayContent());
        Assert.assertEquals(Integer.valueOf(3), hit.getPageEnd());
        Assert.assertEquals(Arrays.asList("Manual", "Wiring"), hit.getSectionPath());
        Assert.assertEquals(1, hit.getBboxes().size());
        Assert.assertEquals(1, hit.getMediaRefs().size());
        Assert.assertEquals("img-w", hit.getMediaRefs().get(0).getAssetId());
    }

    @Test
    public void shouldRunHybridInParallelAndSurfaceDegradedSourcesInRagTrace() throws Exception {
        Assume.assumeTrue(ForkJoinPool.getCommonPoolParallelism() > 1);
        final CountDownLatch bothStarted = new CountDownLatch(2);
        Retriever slowDense = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) throws Exception {
                bothStarted.countDown();
                Assert.assertTrue(bothStarted.await(5, TimeUnit.SECONDS));
                throw new IllegalStateException("vector db timeout");
            }

            @Override
            public String retrieverSource() {
                return "dense";
            }
        };
        Retriever fastBm25 = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) throws Exception {
                bothStarted.countDown();
                Assert.assertTrue(bothStarted.await(5, TimeUnit.SECONDS));
                return Collections.singletonList(RagHit.builder().id("bm-1").content("XR-3000 Pro specs").score(5.0f).build());
            }

            @Override
            public String retrieverSource() {
                return "bm25";
            }
        };

        HybridRetriever hybrid = new HybridRetriever(Arrays.asList(slowDense, fastBm25));
        DefaultRagService ragService = new DefaultRagService(hybrid);
        RagResult result = ragService.search(RagQuery.builder().query("XR-3000 Pro").topK(5).build());

        Assert.assertEquals(1, result.getHits().size());
        Assert.assertEquals(Collections.singletonList("dense"), hybrid.lastDegradedSources());
        Assert.assertNotNull(result.getTrace());
        Assert.assertEquals(Collections.singletonList("dense"), result.getTrace().getDegradedSources());
    }

    @Test
    public void shouldSupportMultimodalRerankWithAutomaticTextFallback() throws Exception {
        final List<RerankRequest> requests = new ArrayList<RerankRequest>();
        final AtomicInteger calls = new AtomicInteger(0);
        IRerankService fallbackService = new IRerankService() {
            @Override
            public RerankResponse rerank(String baseUrl, String apiKey, RerankRequest request) {
                return rerank(request);
            }

            @Override
            public RerankResponse rerank(RerankRequest request) {
                requests.add(request);
                if (calls.getAndIncrement() == 0) {
                    throw new IllegalStateException("multimodal endpoint unavailable");
                }
                return RerankResponse.builder()
                        .model(request.getModel())
                        .results(Collections.singletonList(RerankResult.builder().index(0).relevanceScore(0.88f).build()))
                        .build();
            }
        };

        ModelReranker reranker = new ModelReranker(fallbackService, "qwen3-vl-rerank", true);
        RagHit hit = RagHit.builder()
                .id("h1")
                .content("diagram")
                .mediaRefs(Collections.singletonList(RagMediaRef.builder().assetId("a1").url("https://cdn/doc.png").build()))
                .build();
        RagQuery query = RagQuery.builder()
                .query("wiring diagram")
                .queryImages(Collections.singletonList(RagMediaRef.builder().url("https://cdn/q.png").build()))
                .build();

        List<RagHit> reranked = reranker.rerank(query, Collections.singletonList(hit));
        Assert.assertEquals(2, requests.size());
        Assert.assertTrue("First call should pass multimodal query map", requests.get(0).getQuery() instanceof Map);
        Assert.assertEquals("https://cdn/doc.png", requests.get(0).getDocuments().get(0).getImage());
        Assert.assertEquals("wiring diagram", requests.get(1).getQuery());
        Assert.assertNull("Fallback call must omit document image", requests.get(1).getDocuments().get(0).getImage());
        Assert.assertEquals(Float.valueOf(0.88f), reranked.get(0).getRerankScore());
    }

    @Test
    public void shouldPlanMultipleStrategiesInSingleJsonLlmCall() throws Exception {
        final List<ChatCompletion> calls = new ArrayList<ChatCompletion>();
        IChatService fakeChat = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
                return chatCompletion(chatCompletion);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
                calls.add(chatCompletion);
                Choice choice = new Choice();
                choice.setMessage(ChatMessage.withAssistant("{"
                        + "\"rewrite\":\"XR-3000 Pro power consumption\","
                        + "\"multiQueries\":[\"XR-3000 Pro wattage\",\"XR-3000 Pro electrical spec\"],"
                        + "\"stepBack\":\"XR series electrical specification\""
                        + "}"));
                ChatCompletionResponse response = new ChatCompletionResponse();
                response.setChoices(Collections.singletonList(choice));
                return response;
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener eventSourceListener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener eventSourceListener) {
                throw new UnsupportedOperationException();
            }
        };

        ModelRagQueryPlanner planner = new ModelRagQueryPlanner(
                fakeChat,
                "gpt-4o-mini",
                Arrays.asList(
                        RagQueryVariantType.REWRITE,
                        RagQueryVariantType.MULTI_QUERY,
                        RagQueryVariantType.HYDE,
                        RagQueryVariantType.STEP_BACK),
                6,
                true);

        RagQueryPlan plan = planner.plan(RagQuery.builder().query("三千专业版功耗").build());
        Assert.assertEquals(1, calls.size());
        Assert.assertFalse(plan.isFallback());
        // ORIGINAL + REWRITE + 2 MULTI_QUERY + STEP_BACK (HYDE missing cleanly skipped)
        Assert.assertEquals(5, plan.getVariants().size());
        Assert.assertEquals(RagQueryVariantType.ORIGINAL, plan.getVariants().get(0).getType());
        Assert.assertEquals(RagQueryVariantType.REWRITE, plan.getVariants().get(1).getType());
        Assert.assertEquals(RagQueryVariantType.MULTI_QUERY, plan.getVariants().get(2).getType());
        Assert.assertEquals(RagQueryVariantType.MULTI_QUERY, plan.getVariants().get(3).getType());
        Assert.assertEquals(RagQueryVariantType.STEP_BACK, plan.getVariants().get(4).getType());
    }

    @Test
    public void shouldExpandParentsDeduplicateSiblingsAndMergeBboxesAndMediaRefs() throws Exception {
        final RagChunk parent = RagChunk.builder()
                .chunkId("parent-1")
                .documentId("doc-1")
                .chunkRole(ChunkRole.PARENT)
                .content("Full section describing XR-3000 Pro electrical specs and thermal protection.")
                .pageNumber(3)
                .pageEnd(4)
                .sectionTitle("Electrical Specs")
                .build();

        DocumentChunkStore chunkStore = new DocumentChunkStore() {
            @Override
            public void save(String dataset, List<RagChunk> chunks) {
            }

            @Override
            public RagChunk getById(String dataset, String chunkId) {
                return "parent-1".equals(chunkId) ? parent : null;
            }

            @Override
            public List<RagChunk> getByIds(String dataset, List<String> chunkIds) {
                return chunkIds.contains("parent-1") ? Collections.singletonList(parent) : Collections.<RagChunk>emptyList();
            }

            @Override
            public List<RagChunk> listByDocument(String dataset, String documentId) {
                return Collections.emptyList();
            }

            @Override
            public List<RagChunk> listByDocumentAndPage(String dataset, String documentId, int pageNumber) {
                return Collections.emptyList();
            }

            @Override
            public List<RagChunk> listByDocumentAndSection(String dataset, String documentId, String sectionTitle) {
                return Collections.emptyList();
            }

            @Override
            public boolean deleteByDocument(String dataset, String documentId) {
                return false;
            }
        };

        Retriever childRetriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Arrays.asList(
                        RagHit.builder()
                                .id("child-1").parentChunkId("parent-1").score(0.75f).content("child-1")
                                .bboxes(Collections.singletonList(RagBoundingBox.fromNormalized1000(3, 100, 100, 400, 200)))
                                .mediaRefs(Collections.singletonList(RagMediaRef.builder().assetId("img-1").url("https://cdn/1.png").build()))
                                .build(),
                        RagHit.builder()
                                .id("child-2").parentChunkId("parent-1").score(0.92f).content("child-2")
                                .bboxes(Collections.singletonList(RagBoundingBox.fromNormalized1000(4, 100, 300, 500, 400)))
                                .mediaRefs(Collections.singletonList(RagMediaRef.builder().assetId("img-2").url("https://cdn/2.png").build()))
                                .build()
                );
            }
        };

        ParentExpandingRetriever expanding = new ParentExpandingRetriever(childRetriever, chunkStore);
        List<RagHit> expanded = expanding.retrieve(RagQuery.builder().query("specs").dataset("ds").expandParent(true).build());

        Assert.assertEquals(1, expanded.size());
        Assert.assertEquals("parent-1", expanded.get(0).getId());
        Assert.assertEquals(ChunkRole.PARENT, expanded.get(0).getChunkRole());
        Assert.assertEquals(Float.valueOf(0.92f), expanded.get(0).getScore());
        Assert.assertEquals(2, expanded.get(0).getBboxes().size());
        Assert.assertEquals(2, expanded.get(0).getMediaRefs().size());

        // When expandParent == false, return original child hits untouched
        List<RagHit> unexpanded = expanding.retrieve(RagQuery.builder().query("specs").dataset("ds").expandParent(false).build());
        Assert.assertEquals(2, unexpanded.size());
        Assert.assertEquals("child-1", unexpanded.get(0).getId());
    }

    @Test
    public void shouldResolveAliasesPreventEntityConfusionAndInterleaveComparisonQueries() throws Exception {
        EntityAliasRegistry registry = new EntityAliasRegistry()
                .register("XR-3000 Pro", "三千专业版", "xr3000pro")
                .register("XR-3000", "三千标准版");

        Assert.assertEquals(Collections.singletonList("XR-3000 Pro"),
                registry.extractEntities("请问三千专业版的额定功耗是多少？"));
        Assert.assertEquals(Collections.singletonList("XR-3000 Pro"),
                registry.extractEntities("XR-3000 Pro 额定功耗"));
        Assert.assertEquals(Arrays.asList("XR-3000", "XR-3000 Pro"),
                registry.extractEntities("对比 XR-3000 和 XR-3000 Pro 的功耗"));
        Assert.assertEquals(Arrays.asList("STM32F407", "XR-3000S"),
                registry.extractEntities("STM32F407 与 XR-3000S 选型 [S1]"));

        // Scenario 1: Single entity BOOST_AND_PENALIZE -> XR-3000 Pro beats XR-3000 even with lower raw score
        Retriever rawDelegate = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Arrays.asList(
                        RagHit.builder().id("std-1").content("XR-3000 power is 80W")
                                .entityKeys(Collections.singletonList("XR-3000")).entityLabel("XR-3000").score(0.90f).build(),
                        RagHit.builder().id("pro-1").content("XR-3000 Pro power is 120W")
                                .entityKeys(Collections.singletonList("XR-3000 Pro")).entityLabel("XR-3000 Pro").score(0.75f).build()
                );
            }
        };

        EntityAwareRetrievalRouter boostRouter = new EntityAwareRetrievalRouter(rawDelegate, registry);
        List<RagHit> boosted = boostRouter.retrieve(RagQuery.builder().query("三千专业版功耗").topK(2).build());
        Assert.assertEquals("pro-1", boosted.get(0).getId());
        Assert.assertTrue(boosted.get(0).getScore() > boosted.get(1).getScore());
        Assert.assertEquals(Collections.singletonList("XR-3000 Pro"), boostRouter.lastDetectedEntities());

        // Scenario 2: STRICT_FILTER with real InMemoryLexicalIndexStore
        InMemoryLexicalIndexStore lexStore = new InMemoryLexicalIndexStore();
        lexStore.upsert("kb", Arrays.asList(
                RagChunk.builder().chunkId("std-1").content("XR-3000 rated power 80W")
                        .entityKeys(Collections.singletonList("XR-3000"))
                        .metadata(mapOf(RagMetadataKeys.ENTITY_LABEL, "XR-3000")).build(),
                RagChunk.builder().chunkId("std-2").content("XR-3000 standby power 5W")
                        .entityKeys(Collections.singletonList("XR-3000"))
                        .metadata(mapOf(RagMetadataKeys.ENTITY_LABEL, "XR-3000")).build(),
                RagChunk.builder().chunkId("pro-1").content("XR-3000 Pro rated power 120W")
                        .entityKeys(Collections.singletonList("XR-3000 Pro"))
                        .metadata(mapOf(RagMetadataKeys.ENTITY_LABEL, "XR-3000 Pro")).build()
        ));

        EntityAwareRetrievalRouter strictRouter = new EntityAwareRetrievalRouter(
                new Bm25Retriever(lexStore), registry, EntityAwareRetrievalRouter.Mode.STRICT_FILTER);
        List<RagHit> strictHits = strictRouter.retrieve(RagQuery.builder()
                .query("三千专业版 rated power").dataset("kb").topK(5).build());
        Assert.assertEquals(1, strictHits.size());
        Assert.assertEquals("pro-1", strictHits.get(0).getId());

        // Scenario 3: Comparison query interleaves both XR-3000 and XR-3000 Pro fairly
        EntityAwareRetrievalRouter comparisonRouter = new EntityAwareRetrievalRouter(new Bm25Retriever(lexStore), registry);
        List<RagHit> compared = comparisonRouter.retrieve(RagQuery.builder()
                .query("对比 XR-3000 和 XR-3000 Pro rated power").dataset("kb").topK(2).build());
        Assert.assertEquals(2, compared.size());
        Assert.assertEquals("XR-3000", compared.get(0).getEntityLabel());
        Assert.assertEquals("XR-3000 Pro", compared.get(1).getEntityLabel());
    }

    @Test
    public void shouldEnforceDefaultRagServiceGuardrailsConfidenceStatusMediaRefsAndRedaction() throws Exception {
        final String[] seenQuery = new String[1];
        RagMediaRef media1 = RagMediaRef.builder().assetId("fig-1").url("https://cdn/fig1.png").caption("Power curve").build();

        Retriever ambiguousRetriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                seenQuery[0] = query.getQuery();
                return Arrays.asList(
                        RagHit.builder().id("h1").content("XR-3000 power 80W")
                                .entityLabel("XR-3000").score(0.86f)
                                .mediaRefs(Collections.singletonList(media1)).build(),
                        RagHit.builder().id("h2").content("XR-3000 Pro power 120W")
                                .entityLabel("XR-3000 Pro").score(0.84f).build()
                );
            }
        };

        // 1. Ambiguous entities (query does not specify entity, top hits span 2 entities with close scores) + PII redaction + mediaRefs
        DefaultRagService service = new DefaultRagService(
                ambiguousRetriever, new NoopReranker(), new DefaultRagContextAssembler(), null, TextRedactor.standardPii());
        RagResult ambiguous = service.search(RagQuery.builder()
                .query("my phone 13812345678 asks rated power")
                .confidenceThreshold(0.5f)
                .build());

        Assert.assertTrue(seenQuery[0].contains("[REDACTED_PHONE]"));
        Assert.assertEquals(RagConfidenceStatus.AMBIGUOUS_ENTITIES, ambiguous.getConfidenceStatus());
        Assert.assertEquals(Arrays.asList("XR-3000", "XR-3000 Pro"), ambiguous.getCandidateEntities());
        Assert.assertEquals(1, ambiguous.getMediaRefs().size());
        Assert.assertEquals("fig-1", ambiguous.getMediaRefs().get(0).getAssetId());
        Assert.assertFalse(ambiguous.getTrace().getWarnings().isEmpty());

        // 2. minRerankScore drops all hits -> LOW_CONFIDENCE
        Reranker lowScoreReranker = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                List<RagHit> out = new ArrayList<RagHit>(hits.size());
                for (RagHit hit : hits) {
                    hit.setScore(0.25f);
                    out.add(hit);
                }
                return out;
            }
        };
        DefaultRagService strictRerankService = new DefaultRagService(
                ambiguousRetriever, lowScoreReranker, new DefaultRagContextAssembler());
        RagResult lowConf = strictRerankService.search(RagQuery.builder()
                .query("rated power")
                .minRerankScore(0.5f)
                .confidenceThreshold(0.5f)
                .build());
        Assert.assertTrue(lowConf.getHits().isEmpty());
        Assert.assertEquals(RagConfidenceStatus.LOW_CONFIDENCE, lowConf.getConfidenceStatus());

        // 3. Entity specified via EntityAwareRetrievalRouter -> SUFFICIENT & detectedEntities recorded in trace
        EntityAliasRegistry registry = new EntityAliasRegistry().register("XR-3000 Pro", "三千专业版");
        EntityAwareRetrievalRouter router = new EntityAwareRetrievalRouter(ambiguousRetriever, registry);
        DefaultRagService groundedService = new DefaultRagService(router);
        RagResult grounded = groundedService.search(RagQuery.builder()
                .query("三千专业版功耗")
                .confidenceThreshold(0.5f)
                .build());
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, grounded.getConfidenceStatus());
        Assert.assertEquals(Collections.singletonList("XR-3000 Pro"), grounded.getTrace().getDetectedEntities());
    }

    @Test
    public void shouldAssessConfidenceUsingUnderlyingRetrievalScoreWhenUnrerankedRrfFusionRan() throws Exception {
        RagQueryPlanner twoVariantPlanner = new RagQueryPlanner() {
            @Override
            public RagQueryPlan plan(RagQuery query) {
                return RagQueryPlan.builder()
                        .originalQuery(query.getQuery())
                        .variants(Arrays.asList(
                                RagQueryVariant.builder()
                                        .query(query.getQuery())
                                        .type(RagQueryVariantType.ORIGINAL)
                                        .weight(1.0f)
                                        .build(),
                                RagQueryVariant.builder()
                                        .query(query.getQuery() + " architecture")
                                        .type(RagQueryVariantType.REWRITE)
                                        .weight(1.0f)
                                        .build()
                        ))
                        .build();
            }
        };

        Retriever strongBm25Retriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.singletonList(
                        RagHit.builder().id("doc-strong").content("AI4J RAG pipeline confidence gating").score(7.0469046f).build()
                );
            }

            @Override
            public String retrieverSource() {
                return "bm25";
            }
        };

        // 1. Positive: QueryPlanner multi-variant RRF + NoopReranker -> fusionScore ~= 0.0328 < 0.30,
        //    but underlying retrievalScore = 7.0469 >= 0.30 => SUFFICIENT while preserving RRF fusionScore.
        DefaultRagService plannedNoopService = new DefaultRagService(
                strongBm25Retriever, new NoopReranker(), new DefaultRagContextAssembler(), twoVariantPlanner);
        RagResult plannedResult = plannedNoopService.search(RagQuery.builder()
                .query("confidence gating")
                .confidenceThreshold(Float.valueOf(0.30f))
                .build());
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, plannedResult.getConfidenceStatus());
        Assert.assertEquals(1, plannedResult.getHits().size());
        RagHit plannedHit = plannedResult.getHits().get(0);
        Assert.assertNotNull(plannedHit.getFusionScore());
        Assert.assertTrue("RRF fusionScore formula must remain unchanged (< 0.05)", plannedHit.getFusionScore().floatValue() < 0.05f);
        Assert.assertEquals(plannedHit.getFusionScore(), plannedHit.getScore());
        Assert.assertEquals(7.0469046f, plannedHit.getRetrievalScore().floatValue(), 0.0001f);
        Assert.assertNull(plannedHit.getRerankScore());

        // 2. Positive: HybridRetriever RRF + NoopReranker -> fusionScore ~= 0.0328 < 0.30,
        //    but underlying retrievalScore = 0.88 >= 0.30 => SUFFICIENT.
        Retriever strongDenseRetriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.singletonList(
                        RagHit.builder().id("doc-hybrid").content("Dense hybrid hit").score(0.88f).build()
                );
            }

            @Override
            public String retrieverSource() {
                return "dense";
            }
        };
        Retriever strongLexRetriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.singletonList(
                        RagHit.builder().id("doc-hybrid").content("Dense hybrid hit").score(0.76f).build()
                );
            }

            @Override
            public String retrieverSource() {
                return "bm25";
            }
        };
        DefaultRagService hybridNoopService = new DefaultRagService(
                new HybridRetriever(Arrays.asList(strongDenseRetriever, strongLexRetriever)),
                new NoopReranker(),
                new DefaultRagContextAssembler());
        RagResult hybridResult = hybridNoopService.search(RagQuery.builder()
                .query("hybrid confidence")
                .confidenceThreshold(Float.valueOf(0.30f))
                .build());
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, hybridResult.getConfidenceStatus());
        Assert.assertTrue(hybridResult.getHits().get(0).getFusionScore().floatValue() < 0.05f);
        Assert.assertEquals(0.88f, hybridResult.getHits().get(0).getRetrievalScore().floatValue(), 0.0001f);

        // 3. Positive: Fallback Reranker (non-NoopReranker returning hits unchanged)
        //    MUST NOT fabricate rerankScore and MUST still use underlying retrievalScore to return SUFFICIENT.
        Reranker fallbackReranker = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                return hits;
            }
        };
        DefaultRagService fallbackRerankService = new DefaultRagService(
                strongBm25Retriever, fallbackReranker, new DefaultRagContextAssembler(), twoVariantPlanner);
        RagResult fallbackResult = fallbackRerankService.search(RagQuery.builder()
                .query("confidence gating")
                .confidenceThreshold(Float.valueOf(0.30f))
                .build());
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, fallbackResult.getConfidenceStatus());
        Assert.assertNull(fallbackResult.getHits().get(0).getRerankScore());

        // 4. Negative control (a): Un-reranked RRF hit with weak retrievalScore (< confidenceThreshold)
        //    MUST still return LOW_CONFIDENCE.
        Retriever weakRetriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.singletonList(
                        RagHit.builder().id("doc-weak").content("Weak peripheral mention").score(0.12f).build()
                );
            }

            @Override
            public String retrieverSource() {
                return "dense";
            }
        };
        DefaultRagService weakPlannedService = new DefaultRagService(
                weakRetriever, new NoopReranker(), new DefaultRagContextAssembler(), twoVariantPlanner);
        RagResult weakResult = weakPlannedService.search(RagQuery.builder()
                .query("weak match")
                .confidenceThreshold(Float.valueOf(0.30f))
                .build());
        Assert.assertEquals(RagConfidenceStatus.LOW_CONFIDENCE, weakResult.getConfidenceStatus());
        Assert.assertEquals(0.12f, weakResult.getHits().get(0).getRetrievalScore().floatValue(), 0.0001f);

        // 5. Negative control (b): Real Reranker returning rerankScore < confidenceThreshold on a
        //    high-retrievalScore fused hit MUST still return LOW_CONFIDENCE.
        Reranker rejectingReranker = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                List<RagHit> out = new ArrayList<RagHit>(hits.size());
                for (RagHit hit : hits) {
                    hit.setScore(Float.valueOf(0.15f));
                    out.add(hit);
                }
                return out;
            }
        };
        DefaultRagService realRejectService = new DefaultRagService(
                strongBm25Retriever, rejectingReranker, new DefaultRagContextAssembler(), twoVariantPlanner);
        RagResult rejectedResult = realRejectService.search(RagQuery.builder()
                .query("confidence gating")
                .confidenceThreshold(Float.valueOf(0.30f))
                .build());
        Assert.assertEquals(RagConfidenceStatus.LOW_CONFIDENCE, rejectedResult.getConfidenceStatus());
        Assert.assertEquals(0.15f, rejectedResult.getHits().get(0).getRerankScore().floatValue(), 0.0001f);

        // 6. Real Reranker returning rerankScore >= confidenceThreshold on a low-retrievalScore fused hit
        //    MUST override retrievalScore and return SUFFICIENT.
        Reranker promotingReranker = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                List<RagHit> out = new ArrayList<RagHit>(hits.size());
                for (RagHit hit : hits) {
                    hit.setScore(Float.valueOf(0.82f));
                    out.add(hit);
                }
                return out;
            }
        };
        DefaultRagService realPromoteService = new DefaultRagService(
                weakRetriever, promotingReranker, new DefaultRagContextAssembler(), twoVariantPlanner);
        RagResult promotedResult = realPromoteService.search(RagQuery.builder()
                .query("weak match")
                .confidenceThreshold(Float.valueOf(0.30f))
                .build());
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, promotedResult.getConfidenceStatus());
        Assert.assertEquals(0.82f, promotedResult.getHits().get(0).getRerankScore().floatValue(), 0.0001f);
    }

    @Test
    public void shouldCalibrateRrfBm25DenseScoresPreventFabricatedRerankAndGateMinScorePerRetriever() throws Exception {
        // 1. HybridRetriever keeps calibrated dense retrievalScore (0.82f) and dense metadata even when BM25 score is unbounded (12.5f)
        Retriever denseOne = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                Map<String, Object> denseMeta = new LinkedHashMap<String, Object>();
                denseMeta.put("origin", "dense-rich");
                return Collections.singletonList(RagHit.builder()
                        .id("shared-1")
                        .documentId("doc-1")
                        .entityLabel("XR-3000 Pro")
                        .content("XR-3000 Pro supports 240W charging.")
                        .score(Float.valueOf(0.82f))
                        .retrievalScore(Float.valueOf(0.82f))
                        .retrieverSource("dense")
                        .metadata(denseMeta)
                        .build());
            }

            @Override
            public String retrieverSource() {
                return "dense";
            }
        };
        Retriever bm25Unbounded = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                Map<String, Object> bm25Meta = new LinkedHashMap<String, Object>();
                bm25Meta.put("origin", "bm25-minimal");
                return Collections.singletonList(RagHit.builder()
                        .id("shared-1")
                        .documentId("doc-1")
                        .entityLabel("XR-3000 Pro")
                        .content("XR-3000 Pro supports 240W charging.")
                        .score(Float.valueOf(12.5f))
                        .retrievalScore(Float.valueOf(12.5f))
                        .retrieverSource("bm25")
                        .metadata(bm25Meta)
                        .build());
            }

            @Override
            public String retrieverSource() {
                return "bm25";
            }
        };
        HybridRetriever hybrid = new HybridRetriever(Arrays.asList(denseOne, bm25Unbounded));
        List<RagHit> merged = hybrid.retrieve(RagQuery.builder().query("XR-3000 Pro 240W").build());
        Assert.assertEquals(1, merged.size());
        Assert.assertEquals("Dense calibrated score must win over unbounded BM25 score",
                0.82f, merged.get(0).getRetrievalScore().floatValue(), 0.0001f);
        Assert.assertEquals("Dense metadata must not be overwritten by BM25 hit",
                "dense-rich", merged.get(0).getMetadata().get("origin"));

        // 2. EntityAwareRetrievalRouter preserves original calibrated retrievalScore under Hybrid RRF
        EntityAliasRegistry registry = new EntityAliasRegistry();
        registry.register("XR-3000 Pro", "XR-3000 Pro", "xr-3000-pro");
        EntityAwareRetrievalRouter router = new EntityAwareRetrievalRouter(hybrid, registry);
        List<RagHit> routed = router.retrieve(RagQuery.builder().query("XR-3000 Pro 240W").build());
        Assert.assertEquals(1, routed.size());
        Assert.assertTrue("Fusion score remains in RRF scale", routed.get(0).getFusionScore().floatValue() < 0.1f);
        Assert.assertEquals("Router must preserve calibrated retrievalScore instead of overwriting with weighted RRF",
                0.82f, routed.get(0).getRetrievalScore().floatValue(), 0.0001f);

        // 3. NoopReranker + minRerankScore must NOT drop all hits
        DefaultRagService noopService = new DefaultRagService(router, new NoopReranker(), new DefaultRagContextAssembler());
        RagResult noopRes = noopService.search(RagQuery.builder()
                .query("XR-3000 Pro 240W")
                .minRerankScore(Float.valueOf(0.80f))
                .confidenceThreshold(Float.valueOf(0.50f))
                .build());
        Assert.assertEquals(1, noopRes.getHits().size());
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, noopRes.getConfidenceStatus());
        Assert.assertNull(noopRes.getHits().get(0).getRerankScore());

        // 4. ChatReranker fallback (chat exception) leaves rerankScore == null and skips minRerankScore cutoff;
        //    un-reranked tail hit also keeps rerankScore == null.
        IChatService failingChat = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
                throw new RuntimeException("rerank upstream down");
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
                throw new RuntimeException("rerank upstream down");
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }
        };
        DefaultRagService failingChatRerankSvc = new DefaultRagService(
                router,
                new ChatReranker(failingChat, "gpt-4o-mini"),
                new DefaultRagContextAssembler());
        RagResult fallbackRes = failingChatRerankSvc.search(RagQuery.builder()
                .query("XR-3000 Pro 240W")
                .minRerankScore(Float.valueOf(0.85f))
                .confidenceThreshold(Float.valueOf(0.50f))
                .build());
        Assert.assertEquals("Fallback reranker must not drop hits via minRerankScore", 1, fallbackRes.getHits().size());
        Assert.assertNull("Fallback reranker must not fabricate rerankScore", fallbackRes.getHits().get(0).getRerankScore());
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, fallbackRes.getConfidenceStatus());

        IChatService partialChat = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
                return chatCompletion(chatCompletion);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
                Choice choice = new Choice();
                choice.setMessage(ChatMessage.withAssistant("{\"results\":[{\"index\":0,\"score\":0.91}]}"));
                ChatCompletionResponse resp = new ChatCompletionResponse();
                resp.setChoices(Collections.singletonList(choice));
                return resp;
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }
        };
        Retriever twoHitRetriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Arrays.asList(
                        RagHit.builder().id("h1").content("First hit").score(0.80f).retrievalScore(0.80f).retrieverSource("dense").build(),
                        RagHit.builder().id("h2").content("Tail hit").score(0.70f).retrievalScore(0.70f).retrieverSource("dense").build());
            }
        };
        DefaultRagService partialRerankSvc = new DefaultRagService(
                twoHitRetriever,
                new ChatReranker(partialChat, "gpt-4o-mini"),
                new DefaultRagContextAssembler());
        RagResult partialRes = partialRerankSvc.search(RagQuery.builder().query("test partial").build());
        Assert.assertEquals(2, partialRes.getHits().size());
        Assert.assertEquals(0.91f, partialRes.getHits().get(0).getRerankScore().floatValue(), 0.0001f);
        Assert.assertNull("Un-reranked tail hit must not receive fabricated rerankScore",
                partialRes.getHits().get(1).getRerankScore());

        // 5. detectAmbiguousEntities under Hybrid RRF:
        //    Clearly separated dense scores (0.92 vs 0.50) MUST NOT falsely trigger AMBIGUOUS_ENTITIES
        //    just because RRF fusion scores (0.0164 vs 0.0161) are within 0.05!
        Retriever separatedEntitiesRrf = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Arrays.asList(
                        RagHit.builder().id("e1").entityLabel("XR-3000 Pro").content("Pro spec")
                                .score(0.0164f).fusionScore(0.0164f).retrievalScore(0.92f).retrieverSource("hybrid").build(),
                        RagHit.builder().id("e2").entityLabel("XR-3000S").content("S spec")
                                .score(0.0161f).fusionScore(0.0161f).retrievalScore(0.50f).retrieverSource("hybrid").build());
            }
        };
        DefaultRagService sepSvc = new DefaultRagService(separatedEntitiesRrf, new NoopReranker(), new DefaultRagContextAssembler());
        RagResult sepRes = sepSvc.search(RagQuery.builder().query("charging power").build());
        Assert.assertEquals("Separated calibrated scores must NOT falsely trigger AMBIGUOUS_ENTITIES under RRF",
                RagConfidenceStatus.SUFFICIENT, sepRes.getConfidenceStatus());

        // Truly close calibrated scores (0.86 vs 0.84) MUST still trigger AMBIGUOUS_ENTITIES
        Retriever closeEntitiesRrf = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Arrays.asList(
                        RagHit.builder().id("e1").entityLabel("XR-3000 Pro").content("Pro spec")
                                .score(0.0164f).fusionScore(0.0164f).retrievalScore(0.86f).retrieverSource("hybrid").build(),
                        RagHit.builder().id("e2").entityLabel("XR-3000S").content("S spec")
                                .score(0.0161f).fusionScore(0.0161f).retrievalScore(0.84f).retrieverSource("hybrid").build());
            }
        };
        DefaultRagService closeSvc = new DefaultRagService(closeEntitiesRrf, new NoopReranker(), new DefaultRagContextAssembler());
        RagResult closeRes = closeSvc.search(RagQuery.builder().query("charging power").build());
        Assert.assertEquals(RagConfidenceStatus.AMBIGUOUS_ENTITIES, closeRes.getConfidenceStatus());

        // 6. RagQuery.minScore applies to Dense only; BM25 ignores minScore and honors minLexicalScore
        InMemoryLexicalIndexStore lexStore = new InMemoryLexicalIndexStore();
        lexStore.upsert("kb-scale", Collections.singletonList(
                RagChunk.builder().chunkId("lex-1").documentId("doc-lex").content("quantum widget calibration procedure").build()));
        Bm25Retriever bm25Retriever = new Bm25Retriever(lexStore);
        List<RagHit> bm25WithDenseMin = bm25Retriever.retrieve(RagQuery.builder()
                .dataset("kb-scale")
                .query("quantum widget")
                .minScore(Float.valueOf(0.95f))
                .build());
        Assert.assertEquals("Dense minScore must NOT drop BM25 hits", 1, bm25WithDenseMin.size());

        List<RagHit> bm25WithHighLexMin = bm25Retriever.retrieve(RagQuery.builder()
                .dataset("kb-scale")
                .query("quantum widget")
                .minLexicalScore(Float.valueOf(999.0f))
                .build());
        Assert.assertTrue("Explicit minLexicalScore must filter BM25 hits", bm25WithHighLexMin.isEmpty());

        // 7. F-03(a): Partial rerank with low real rerankScore (0.20) + high un-reranked tail retrievalScore (0.95)
        //    MUST trigger LOW_CONFIDENCE at threshold 0.50 (un-reranked tail must NOT override real rerank scores).
        IChatService lowPartialChat = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
                return chatCompletion(chatCompletion);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
                Choice choice = new Choice();
                choice.setMessage(ChatMessage.withAssistant("{\"results\":[{\"index\":0,\"score\":0.20}]}"));
                ChatCompletionResponse resp = new ChatCompletionResponse();
                resp.setChoices(Collections.singletonList(choice));
                return resp;
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
                throw new UnsupportedOperationException();
            }
        };
        Retriever highTailRetriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Arrays.asList(
                        RagHit.builder().id("r-1").content("Reranked weak hit").score(0.85f).retrievalScore(0.85f).retrieverSource("dense").build(),
                        RagHit.builder().id("r-2").content("Un-reranked tail hit").score(0.95f).retrievalScore(0.95f).retrieverSource("dense").build());
            }
        };
        DefaultRagService partialLowSvc = new DefaultRagService(
                highTailRetriever,
                new ChatReranker(lowPartialChat, "gpt-4o-mini"),
                new DefaultRagContextAssembler());
        RagResult partialLowRes = partialLowSvc.search(RagQuery.builder()
                .query("low rerank vs high tail")
                .confidenceThreshold(Float.valueOf(0.50f))
                .build());
        Assert.assertEquals("Low real rerankScore (0.20) must trigger LOW_CONFIDENCE despite 0.95 un-reranked tail",
                RagConfidenceStatus.LOW_CONFIDENCE, partialLowRes.getConfidenceStatus());
        Assert.assertEquals(0.20f, RagScoreSupport.topCalibratedConfidenceScore(partialLowRes.getHits()).floatValue(), 0.0001f);

        // 8. F-03(b): Hybrid weak Dense hit (0.20) + unbounded BM25-only hit (8.5) under NoopReranker
        //    MUST trigger LOW_CONFIDENCE at threshold 0.50 (unbounded BM25 must NOT override calibrated Dense scale).
        Retriever weakDenseOnly = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.singletonList(RagHit.builder()
                        .id("dense-weak").documentId("d-1").content("Weak dense match")
                        .score(Float.valueOf(0.20f)).retrievalScore(Float.valueOf(0.20f)).retrieverSource("dense").build());
            }

            @Override
            public String retrieverSource() {
                return "dense";
            }
        };
        Retriever highBm25Disjoint = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Collections.singletonList(RagHit.builder()
                        .id("bm25-disjoint").documentId("d-2").content("Keyword-only match")
                        .score(Float.valueOf(8.5f)).retrievalScore(Float.valueOf(8.5f)).retrieverSource("bm25").build());
            }

            @Override
            public String retrieverSource() {
                return "bm25";
            }
        };
        DefaultRagService hybridScaleSvc = new DefaultRagService(
                new HybridRetriever(Arrays.asList(weakDenseOnly, highBm25Disjoint)),
                new NoopReranker(),
                new DefaultRagContextAssembler());
        RagResult hybridScaleRes = hybridScaleSvc.search(RagQuery.builder()
                .query("weak dense vs unbounded bm25")
                .confidenceThreshold(Float.valueOf(0.50f))
                .build());
        Assert.assertEquals("Unbounded BM25-only hit (8.5) must NOT promote weak [0,1] Dense hit (0.20) above 0.50",
                RagConfidenceStatus.LOW_CONFIDENCE, hybridScaleRes.getConfidenceStatus());
        Assert.assertEquals(0.20f, RagScoreSupport.topCalibratedConfidenceScore(hybridScaleRes.getHits()).floatValue(), 0.0001f);

        // 9. N-01(2): Pure-Dense + EntityAwareRetrievalRouter keeps monotonic boosted hit.score in DefaultRagService
        //    while preserving original calibrated retrievalScore.
        Retriever pureDenseEntities = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Arrays.asList(
                        RagHit.builder().id("std-1").content("XR-3000 80W").entityKeys(Collections.singletonList("XR-3000"))
                                .entityLabel("XR-3000").score(Float.valueOf(0.90f)).retrievalScore(Float.valueOf(0.90f))
                                .retrieverSource("dense").build(),
                        RagHit.builder().id("pro-1").content("XR-3000 Pro 120W").entityKeys(Collections.singletonList("XR-3000 Pro"))
                                .entityLabel("XR-3000 Pro").score(Float.valueOf(0.75f)).retrievalScore(Float.valueOf(0.75f))
                                .retrieverSource("dense").build());
            }

            @Override
            public String retrieverSource() {
                return "dense";
            }
        };
        DefaultRagService pureDenseRoutedSvc = new DefaultRagService(
                new EntityAwareRetrievalRouter(pureDenseEntities, registry),
                new NoopReranker(),
                new DefaultRagContextAssembler());
        RagResult pureDenseRouted = pureDenseRoutedSvc.search(RagQuery.builder()
                .query("XR-3000 Pro 功耗")
                .confidenceThreshold(Float.valueOf(0.50f))
                .build());
        Assert.assertEquals("pro-1", pureDenseRouted.getHits().get(0).getId());
        Assert.assertTrue("Pure-Dense entity-boosted hit.score must remain monotonic after DefaultRagService",
                pureDenseRouted.getHits().get(0).getScore().floatValue()
                        > pureDenseRouted.getHits().get(1).getScore().floatValue());
        Assert.assertEquals(0.75f, pureDenseRouted.getHits().get(0).getRetrievalScore().floatValue(), 0.0001f);
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, pureDenseRouted.getConfidenceStatus());
    }

    private static Connection createMockPgLexicalConnection(final List<String> sqlLog,
                                                            final List<List<Object>> paramLog) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("prepareStatement".equals(method.getName())) {
                            sqlLog.add(String.valueOf(args[0]));
                            final List<Object> params = new ArrayList<Object>();
                            paramLog.add(params);
                            return createMockPgLexicalStatement(params);
                        }
                        return null;
                    }
                });
    }

    private static PreparedStatement createMockPgLexicalStatement(final List<Object> params) {
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("setString".equals(name) || "setInt".equals(name) || "setObject".equals(name)) {
                            int idx = ((Integer) args[0]).intValue();
                            while (params.size() < idx) {
                                params.add(null);
                            }
                            params.set(idx - 1, args[1]);
                            return null;
                        }
                        if ("executeQuery".equals(name)) {
                            return createMockPgLexicalResultSet();
                        }
                        return null;
                    }
                });
    }

    private static ResultSet createMockPgLexicalResultSet() {
        final int[] cursor = new int[]{-1};
        final Object[][] rows = new Object[][]{
                {"pg-hit-deny", "doc-1", null, "STANDALONE", "XR-3000-Pro secret", null,
                        "{\"tenant\":\"acme\",\"allowedRoles\":[\"hr\"]}", null, Float.valueOf(0.90f)},
                {"pg-hit-ok", "doc-2", "parent-2", "CHILD", "XR-3000-Pro specs", "Clean specs",
                        "{\"tenant\":\"acme\",\"allowedRoles\":[\"eng\"],\"entityLabel\":\"XR-3000 Pro\"}", null, Float.valueOf(0.80f)}
        };
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("next".equals(name)) {
                            cursor[0]++;
                            return Boolean.valueOf(cursor[0] < rows.length);
                        }
                        if ("wasNull".equals(name)) {
                            return Boolean.TRUE;
                        }
                        if ("getInt".equals(name)) {
                            return Integer.valueOf(0);
                        }
                        if ("getFloat".equals(name)) {
                            return rows[cursor[0]][8];
                        }
                        if ("getString".equals(name)) {
                            String col = String.valueOf(args[0]);
                            if ("id".equals(col)) {
                                return rows[cursor[0]][0];
                            }
                            if ("document_id".equals(col)) {
                                return rows[cursor[0]][1];
                            }
                            if ("parent_chunk_id".equals(col)) {
                                return rows[cursor[0]][2];
                            }
                            if ("chunk_role".equals(col)) {
                                return rows[cursor[0]][3];
                            }
                            if ("content".equals(col)) {
                                return rows[cursor[0]][4];
                            }
                            if ("display_content".equals(col)) {
                                return rows[cursor[0]][5];
                            }
                            if ("metadata_json".equals(col)) {
                                return rows[cursor[0]][6];
                            }
                            if ("chunk_payload".equals(col)) {
                                return rows[cursor[0]][7];
                            }
                        }
                        return null;
                    }
                });
    }

    @Test
    public void shouldEmitRealTimeStageEventsAndExcludeStageListenerFromJson() throws Exception {
        final List<String> events = new ArrayList<String>();
        Retriever retriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                events.add("exec:retrieve");
                return Collections.singletonList(
                        RagHit.builder().id("h1").documentId("d1").content("XR-3000 specs").score(0.92f).build());
            }
        };
        DefaultRagService ragService = new DefaultRagService(retriever);
        RagStageListener stageListener = new RagStageListener() {
            @Override
            public void onStageStarted(String stage) {
                events.add("start:" + stage);
            }

            @Override
            public void onStageFinished(String stage, long elapsedMs, int hitCount) {
                events.add("finish:" + stage + ":" + hitCount);
            }
        };

        RagQuery query = RagQuery.builder()
                .query("XR-3000")
                .dataset("kb")
                .topK(3)
                .stageListener(stageListener)
                .build();

        String json = io.github.lnyocly.ai4j.codec.JsonCodec.toJson(query);
        Assert.assertFalse("stageListener must be excluded from JSON", json.contains("stageListener"));

        RagResult result = ragService.search(query);
        Assert.assertEquals(1, result.getHits().size());
        Assert.assertEquals(
                Arrays.asList(
                        "start:retrieve",
                        "exec:retrieve",
                        "finish:retrieve:1",
                        "start:rerank",
                        "finish:rerank:1",
                        "start:assemble",
                        "finish:assemble:1"),
                events);
    }

    @Test
    public void elasticsearchLexicalStoreShouldScopeIdsMapMetadataStringsAsKeywordTranslateNeNullAndRejectBulkErrors() throws Exception {
        MockWebServer esServer = new MockWebServer();
        esServer.enqueue(new MockResponse().setResponseCode(404)); // HEAD missing
        esServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"acknowledged\":true}")); // PUT mapping
        esServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"errors\":false}")); // upsert dataset-a
        esServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"errors\":false}")); // upsert dataset-b
        esServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"deleted\":1}")); // deleteByIds dataset-a
        esServer.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"errors\":true,\"items\":[{\"index\":{\"status\":400,\"error\":{\"type\":\"mapper_parsing_exception\",\"reason\":\"bad field\"}}}]}")); // bulk error
        esServer.start();
        try {
            ElasticsearchConfig cfg = new ElasticsearchConfig();
            cfg.setHost(esServer.url("/").toString());
            cfg.setIndexName("ai4j_lexical_f05");
            ElasticsearchLexicalIndexStore esStore = new ElasticsearchLexicalIndexStore(new OkHttpClient(), cfg);

            RagChunk chunk = RagChunk.builder().chunkId("doc1#0").documentId("doc1").content("Enterprise guide").build();
            esStore.upsert("dataset-a", Collections.singletonList(chunk));
            esStore.upsert("dataset-b", Collections.singletonList(chunk));
            esStore.deleteByIds("dataset-a", Collections.singletonList("doc1#0"));

            esServer.takeRequest(); // HEAD
            RecordedRequest mappingReq = esServer.takeRequest();
            String mappingJson = mappingReq.getBody().readUtf8();
            Assert.assertTrue("Mapping must declare dynamic_templates for metadata.* strings as keyword",
                    mappingJson.contains("dynamic_templates")
                            && mappingJson.contains("metadata.*")
                            && mappingJson.contains("\"type\":\"keyword\""));
            Assert.assertTrue("Mapping must declare chunkId as keyword", mappingJson.contains("\"chunkId\":{\"type\":\"keyword\"}"));

            String bulkA = esServer.takeRequest().getBody().readUtf8();
            String bulkB = esServer.takeRequest().getBody().readUtf8();
            String expectedIdA = ElasticsearchLexicalIndexStore.esDocumentId("dataset-a", "doc1#0");
            String expectedIdB = ElasticsearchLexicalIndexStore.esDocumentId("dataset-b", "doc1#0");
            Assert.assertNotEquals("Same chunkId across datasets must produce distinct ES _id values", expectedIdA, expectedIdB);
            Assert.assertTrue(bulkA.contains("\"_id\":\"" + expectedIdA + "\""));
            Assert.assertTrue(bulkB.contains("\"_id\":\"" + expectedIdB + "\""));

            String deleteIdsBody = esServer.takeRequest().getBody().readUtf8();
            Assert.assertTrue(deleteIdsBody.contains(expectedIdA));
            Assert.assertFalse(deleteIdsBody.contains(expectedIdB));

            // toEsQuery semantics for NE, NE(null), and EQ(null)
            String neJson = esStore.toEsQuery(FilterExpression.ne("tenant", "Tenant-A")).toString();
            Assert.assertTrue("NE must require field existence", neJson.contains("\"exists\":{\"field\":\"metadata.tenant\"}"));
            Assert.assertTrue("NE must exclude matching term", neJson.contains("\"must_not\"") && neJson.contains("Tenant-A"));

            String neNullJson = esStore.toEsQuery(FilterExpression.ne("tenant", null)).toString();
            Assert.assertTrue(neNullJson.contains("\"exists\":{\"field\":\"metadata.tenant\"}"));

            String eqNullJson = esStore.toEsQuery(FilterExpression.eq("tenant", null)).toString();
            Assert.assertTrue("EQ(field, null) must translate to match_none", eqNullJson.contains("match_none"));

            // HTTP 200 _bulk with errors:true MUST throw IOException
            try {
                esStore.upsert("dataset-a", Collections.singletonList(chunk));
                Assert.fail("Expected IOException on _bulk errors:true");
            } catch (java.io.IOException expected) {
                Assert.assertTrue(expected.getMessage().contains("mapper_parsing_exception"));
            }
        } finally {
            esServer.shutdown();
        }
    }

    private static Map<String, Object> mapOf(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }
}
