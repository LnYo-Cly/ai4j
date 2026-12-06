package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.config.ElasticsearchConfig;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.rag.ingestion.SelfHostedMinerUDocumentLoader;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import io.github.lnyocly.ai4j.vector.store.memory.InMemoryVectorStore;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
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
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class Wave2SdkP2StorageAndEntityTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void postgresLexicalStoreUsesWeightedMultiFieldAndCjkFallback() throws Exception {
        Assert.assertTrue(PostgresLexicalIndexStore.SQL_CREATE_FTS_INDEX.contains("metadata->>'title'"));
        Assert.assertTrue(PostgresLexicalIndexStore.SQL_CREATE_FTS_INDEX.contains("section_title"));
        Assert.assertTrue(PostgresLexicalIndexStore.SQL_CREATE_FTS_INDEX.contains("to_tsvector('simple', content)"));

        final List<String> sqlLog = new ArrayList<String>();
        final List<List<Object>> paramLog = new ArrayList<List<Object>>();
        PostgresLexicalIndexStore store = new PostgresLexicalIndexStore(new PostgresLexicalIndexStore.ConnectionSupplier() {
            @Override
            public Connection get() {
                return createMockConnection(sqlLog, paramLog);
            }
        });

        store.search(RagQuery.builder().dataset("kb").query("退款政策 100%_规则").topK(5).build());
        Assert.assertEquals(1, sqlLog.size());
        String cjkSql = sqlLog.get(0);
        Assert.assertTrue("CJK query should use unnest/ILIKE multi-field fallback",
                cjkSql.contains("string_to_array(?, chr(31))"));
        Assert.assertTrue(cjkSql.contains("metadata->>'title'"));
        Assert.assertTrue(cjkSql.contains("section_title"));
        Assert.assertTrue(cjkSql.contains("ilike term escape"));
        String termListParam = String.valueOf(paramLog.get(0).get(0));
        Assert.assertTrue("CJK bigrams should be present", termListParam.contains("退款"));
        Assert.assertTrue("CJK bigrams should include 规则", termListParam.contains("规则"));
        Assert.assertEquals("100\\%\\_a\\\\b", PostgresLexicalIndexStore.escapeLikePattern("100%_a\\b"));
    }

    @Test
    public void elasticsearchLexicalStoreHandlesMissingIndex404GracefullyAndThrowsOn500() throws Exception {
        MockWebServer server = new MockWebServer();
        server.start();
        try {
            // 1. Cold-start search against missing index returns 404 -> empty list (no hard failure)
            server.enqueue(new MockResponse().setResponseCode(404)
                    .setBody("{\"error\":{\"type\":\"index_not_found_exception\",\"reason\":\"no such index\"}}"));
            // 2. Delete against missing index returns 404 -> false
            server.enqueue(new MockResponse().setResponseCode(404)
                    .setBody("{\"error\":{\"type\":\"index_not_found_exception\",\"reason\":\"no such index\"}}"));
            // 3. Server 500 still throws IOException
            server.enqueue(new MockResponse().setResponseCode(500).setBody("{\"error\":\"internal\"}"));

            ElasticsearchConfig cfg = new ElasticsearchConfig();
            cfg.setHost(server.url("/").toString());
            cfg.setIndexName("cold_idx");
            ElasticsearchLexicalIndexStore store = new ElasticsearchLexicalIndexStore(new OkHttpClient(), cfg);

            List<RagHit> hits = store.search(RagQuery.builder().dataset("ds").query("hello").topK(5).build());
            Assert.assertTrue(hits.isEmpty());
            RecordedRequest searchReq = server.takeRequest();
            String body = searchReq.getBody().readUtf8();
            Assert.assertTrue(body.contains("\"multi_match\""));
            Assert.assertTrue(body.contains("\"title^2\""));
            Assert.assertTrue(body.contains("\"sectionTitle^1.5\""));
            Assert.assertTrue(body.contains("\"content\""));

            Assert.assertFalse(store.deleteByDocument("ds", "doc-missing"));
            server.takeRequest();

            try {
                store.search(RagQuery.builder().dataset("ds").query("hello").topK(5).build());
                Assert.fail("500 response must still throw IOException");
            } catch (IOException expected) {
                Assert.assertTrue(expected.getMessage().contains("500"));
            }
        } finally {
            server.shutdown();
        }
    }

    @Test
    public void inMemoryVectorStoreMaintainsConsistencyUnderConcurrentMutations() throws Exception {
        final InMemoryVectorStore store = new InMemoryVectorStore();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        final CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<Future<?>>();
        try {
            for (int t = 0; t < 4; t++) {
                final int worker = t;
                futures.add(pool.submit(new Callable<Void>() {
                    @Override
                    public Void call() throws Exception {
                        start.await();
                        for (int i = 0; i < 40; i++) {
                            String id = "rec-" + (i % 10);
                            store.upsert(VectorUpsertRequest.builder()
                                    .dataset("concurrent")
                                    .records(Collections.singletonList(VectorRecord.builder()
                                            .id(id)
                                            .content("worker-" + worker + "-" + i)
                                            .vector(Arrays.asList(1.0f, (float) worker / 10.0f))
                                            .metadata(Collections.<String, Object>singletonMap("worker", Integer.valueOf(worker)))
                                            .build()))
                                    .build());
                            if (i % 7 == 0) {
                                store.delete(VectorDeleteRequest.builder()
                                        .dataset("concurrent")
                                        .ids(Collections.singletonList("rec-" + ((i + 3) % 10)))
                                        .build());
                            }
                        }
                        return null;
                    }
                }));
            }
            for (int t = 0; t < 4; t++) {
                futures.add(pool.submit(new Callable<Void>() {
                    @Override
                    public Void call() throws Exception {
                        start.await();
                        for (int i = 0; i < 60; i++) {
                            List<VectorSearchResult> hits = store.search(VectorSearchRequest.builder()
                                    .dataset("concurrent")
                                    .vector(Arrays.asList(1.0f, 0.2f))
                                    .topK(20)
                                    .build());
                            Set<String> ids = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
                            for (VectorSearchResult hit : hits) {
                                Assert.assertTrue("Duplicate ID detected in search snapshot: " + hit.getId(),
                                        ids.add(hit.getId()));
                            }
                        }
                        return null;
                    }
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void lexicalStoresCacheCorpusStatsAcrossSearchesAndInvalidateOnMutation() throws Exception {
        InMemoryLexicalIndexStore mem = new InMemoryLexicalIndexStore();
        mem.upsert("ds", Arrays.asList(
                RagChunk.builder().chunkId("c1").documentId("d1").content("alpha beta gamma").build(),
                RagChunk.builder().chunkId("c2").documentId("d2").content("delta beta epsilon").build()));

        Assert.assertNull(mem.cachedCorpusStats("ds"));
        Assert.assertEquals(2, mem.search(RagQuery.builder().dataset("ds").query("beta").topK(5).build()).size());
        Bm25FieldSupport.CorpusStats firstMemStats = mem.cachedCorpusStats("ds");
        Assert.assertNotNull(firstMemStats);

        Assert.assertEquals(1, mem.search(RagQuery.builder().dataset("ds").query("alpha").topK(5).build()).size());
        Assert.assertSame("Repeated search without mutation must reuse cached CorpusStats",
                firstMemStats, mem.cachedCorpusStats("ds"));

        mem.upsert("ds", Collections.singletonList(
                RagChunk.builder().chunkId("c3").documentId("d3").content("zeta beta").build()));
        Assert.assertNull("Mutation must invalidate cached CorpusStats", mem.cachedCorpusStats("ds"));
        Assert.assertEquals(3, mem.search(RagQuery.builder().dataset("ds").query("beta").topK(5).build()).size());
        Assert.assertNotSame(firstMemStats, mem.cachedCorpusStats("ds"));

        // LocalFileLexicalIndexStore
        Path dir = temporaryFolder.newFolder("lex-cache").toPath();
        LocalFileLexicalIndexStore local = new LocalFileLexicalIndexStore(dir);
        local.upsert("ds", Arrays.asList(
                RagChunk.builder().chunkId("c1").documentId("d1").content("alpha beta gamma").build(),
                RagChunk.builder().chunkId("c2").documentId("d2").content("delta beta epsilon").build()));

        Assert.assertEquals(2, local.search(RagQuery.builder().dataset("ds").query("beta").topK(5).build()).size());
        Bm25FieldSupport.CorpusStats firstLocalStats = local.cachedCorpusStats("ds");
        Assert.assertNotNull(firstLocalStats);
        Assert.assertEquals(1, local.search(RagQuery.builder().dataset("ds").query("delta").topK(5).build()).size());
        Assert.assertSame("Repeated search must reuse cached CorpusStats on LocalFileLexicalIndexStore",
                firstLocalStats, local.cachedCorpusStats("ds"));

        local.deleteByIds("ds", Collections.singletonList("c2"));
        Assert.assertEquals(1, local.search(RagQuery.builder().dataset("ds").query("beta").topK(5).build()).size());
        Assert.assertNotSame(firstLocalStats, local.cachedCorpusStats("ds"));
    }

    @Test
    public void parentExpandingRetrieverEliminatesNPlusOneQueriesForMissingParents() throws Exception {
        final AtomicInteger batchCalls = new AtomicInteger();
        final AtomicInteger singleCalls = new AtomicInteger();
        final RagChunk existingParent = RagChunk.builder()
                .chunkId("p-exists").documentId("doc-1").chunkRole(ChunkRole.PARENT).content("parent body").build();

        DocumentChunkStore batchStore = new DocumentChunkStore() {
            @Override
            public void save(String dataset, List<RagChunk> chunks) {
            }

            @Override
            public RagChunk getById(String dataset, String chunkId) {
                singleCalls.incrementAndGet();
                return "p-exists".equals(chunkId) ? existingParent : null;
            }

            @Override
            public List<RagChunk> getByIds(String dataset, List<String> chunkIds) {
                batchCalls.incrementAndGet();
                return chunkIds.contains("p-exists")
                        ? Collections.singletonList(existingParent)
                        : Collections.<RagChunk>emptyList();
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
                        RagHit.builder().id("c1").parentChunkId("p-exists").score(0.9f).content("child1").build(),
                        RagHit.builder().id("c2").parentChunkId("p-missing-1").score(0.8f).content("child2").build(),
                        RagHit.builder().id("c3").parentChunkId("p-missing-2").score(0.7f).content("child3").build(),
                        RagHit.builder().id("c4").parentChunkId("p-missing-1").score(0.6f).content("child4").build());
            }
        };

        ParentExpandingRetriever retriever = new ParentExpandingRetriever(childRetriever, batchStore);
        List<RagHit> hits = retriever.retrieve(RagQuery.builder().dataset("ds").query("q").expandParent(true).build());
        Assert.assertEquals(4, hits.size());
        Assert.assertEquals("Batch lookup should run exactly once", 1, batchCalls.get());
        Assert.assertEquals("Missing parents returned absent from getByIds must NOT trigger N+1 getById calls",
                0, singleCalls.get());
    }

    @Test
    public void selfHostedMinerULoaderDefaultsTo300sReadTimeoutAndSupportsOverride() {
        SelfHostedMinerUDocumentLoader defaultLoader = new SelfHostedMinerUDocumentLoader("http://localhost:8000");
        Assert.assertEquals(300_000L, defaultLoader.getReadTimeoutMillis());

        OkHttpClient shortClient = new OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build();
        SelfHostedMinerUDocumentLoader upgradedLoader = SelfHostedMinerUDocumentLoader.builder()
                .baseUrl("http://localhost:8000")
                .okHttpClient(shortClient)
                .build();
        Assert.assertEquals(300_000L, upgradedLoader.getReadTimeoutMillis());
        Assert.assertEquals("Shared client must not be mutated", 10_000, shortClient.readTimeoutMillis());

        SelfHostedMinerUDocumentLoader customLoader = SelfHostedMinerUDocumentLoader.builder()
                .baseUrl("http://localhost:8000")
                .okHttpClient(shortClient)
                .readTimeoutSeconds(45)
                .build();
        Assert.assertEquals(45_000L, customLoader.getReadTimeoutMillis());
    }

    @Test
    public void parallelRetrievalUsesDedicatedBoundedDaemonExecutorNotCommonPool() throws Exception {
        final Set<String> threadNames = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
        Retriever r1 = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                threadNames.add(Thread.currentThread().getName());
                return Collections.singletonList(RagHit.builder().id("h1").score(0.9f).content("doc1").build());
            }
        };
        Retriever r2 = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                threadNames.add(Thread.currentThread().getName());
                return Collections.singletonList(RagHit.builder().id("h2").score(0.8f).content("doc2").build());
            }
        };
        HybridRetriever hybrid = new HybridRetriever(Arrays.asList(r1, r2));
        List<RagHit> hits = hybrid.retrieve(RagQuery.builder().query("test").topK(5).build());
        Assert.assertEquals(2, hits.size());
        for (String name : threadNames) {
            Assert.assertFalse("Must not execute retrieval I/O on ForkJoinPool.commonPool: " + name,
                    name.contains("ForkJoinPool.commonPool"));
        }
        boolean sawDedicatedPool = false;
        for (String name : threadNames) {
            if (name.startsWith("ai4j-rag-io-")) {
                sawDedicatedPool = true;
            }
        }
        Assert.assertTrue("Expected dedicated ai4j-rag-io-* worker thread, got: " + threadNames, sawDedicatedPool);
    }

    @Test
    public void entityAliasRegistryRejectsUnitsVersionsAndEncodingsWhileAcceptingRealProductCodes() {
        EntityAliasRegistry registry = new EntityAliasRegistry();

        // Negative controls: units, versions, encodings, protocols must NOT be extracted as product codes
        List<String> noise = registry.extractEntities(
                "Latency is 50ms with 10GB VRAM, 100MB cache, 24h uptime, UTF-8 encoding, v2.0 release, "
                + "v1.2.3-rc1, 120W power, 48V rail, 2.5GHz clock, 1080p stream, HTTP/2, SHA-256, 10GB/s.");
        Assert.assertTrue("Non-entity tokens must be rejected, but extracted: " + noise, noise.isEmpty());

        // Positive controls: real hardware/product/spec codes MUST still match
        List<String> realCodes = registry.extractEntities(
                "Compare A100, RTX-4090, RX-7800XT, H200, V100, M3-Max, XR-3000 Pro, STM32F407 and GB/T-1234 at 50ms and 10GB.");
        Assert.assertEquals(
                Arrays.asList("A100", "RTX-4090", "RX-7800XT", "H200", "V100", "M3-Max", "XR-3000 Pro", "STM32F407", "GB/T-1234"),
                realCodes);
    }

    @Test
    public void chatRagJudgeSupportsHitsFallbackSnakeCaseAndFailFastValidation() throws Exception {
        final ChatCompletion[] captured = new ChatCompletion[1];
        IChatService fakeChat = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion req) {
                return chatCompletion(req);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                captured[0] = req;
                ChatCompletionResponse resp = new ChatCompletionResponse();
                Choice choice = new Choice();
                choice.setMessage(ChatMessage.withAssistant(
                        "```json\n{\"faithfulness_score\":\"0.85\",\"context_relevance\":1.5,\"answer_relevance_score\":0.75,\"explanation\":\"grounded\"}\n```"));
                resp.setChoices(Collections.singletonList(choice));
                return resp;
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion c, SseListener l) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion c, SseListener l) {
                throw new UnsupportedOperationException();
            }
        };

        ChatRagJudge judge = ChatRagJudge.builder().chatService(fakeChat).model("gpt-4o-mini").maxContextChars(512).build();
        RagJudgeEvaluation eval = judge.judge(RagJudgeRequest.builder()
                .query("What is SLA?")
                .answer("99.95%")
                .hits(Collections.singletonList(RagHit.builder().sourceName("sla.md").content("SLA is 99.95%").build()))
                .build());

        Assert.assertTrue(captured[0].getMessages().get(1).getContent().getText().contains("sla.md: SLA is 99.95%"));
        Assert.assertEquals(0.85d, eval.getFaithfulnessScore().doubleValue(), 0.0001d);
        Assert.assertEquals(1.0d, eval.getContextRelevanceScore().doubleValue(), 0.0001d);
        Assert.assertEquals(0.75d, eval.getAnswerRelevanceScore().doubleValue(), 0.0001d);
        Assert.assertEquals("grounded", eval.getReason());

        // Malformed output fails fast with IllegalStateException
        ChatRagJudge badJudge = new ChatRagJudge(new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String b, String k, ChatCompletion c) {
                return chatCompletion(c);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion c) {
                ChatCompletionResponse resp = new ChatCompletionResponse();
                Choice ch = new Choice();
                ch.setMessage(ChatMessage.withAssistant("{\"reason\":\"no scores\"}"));
                resp.setChoices(Collections.singletonList(ch));
                return resp;
            }

            @Override
            public void chatCompletionStream(String b, String k, ChatCompletion c, SseListener l) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion c, SseListener l) {
                throw new UnsupportedOperationException();
            }
        }, "gpt-4o-mini");

        try {
            badJudge.judge(RagJudgeRequest.builder().query("q").answer("a").context("c").build());
            Assert.fail("Judge JSON without numeric score fields must fail fast");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("no numeric score"));
        }
    }

    @Test
    public void ragGrepSupportHasExactTruncationCountsAcrossAllModes() {
        List<RagGrepSupport.GrepDocument> docs = Arrays.asList(
                RagGrepSupport.GrepDocument.builder().datasetId("kb").documentId("d1")
                        .content("ERR_1 line1\nERR_1 line2\nERR_1 line3").build(),
                RagGrepSupport.GrepDocument.builder().datasetId("kb").documentId("d2")
                        .content("ERR_1 lineA\nERR_1 lineB").build(),
                RagGrepSupport.GrepDocument.builder().datasetId("kb").documentId("d3")
                        .content("ERR_1 lineX").build());

        // content mode truncated at 2: totalMatches must be 2 (not 3!), documentsMatched=1
        RagGrepSupport.GrepOutcome contentTruncated = RagGrepSupport.grepDocuments(
                docs, "ERR_1", null, false, true, 0, "content", 2, null);
        Assert.assertTrue(contentTruncated.truncated);
        Assert.assertEquals(2, contentTruncated.items.size());
        Assert.assertEquals(2, contentTruncated.totalMatches);
        Assert.assertEquals(1, contentTruncated.documentsMatched);

        // files_with_matches truncated at 2: documentsMatched must be 2 (not 3!), totalMatches=2
        RagGrepSupport.GrepOutcome filesTruncated = RagGrepSupport.grepDocuments(
                docs, "ERR_1", null, false, true, 0, "files_with_matches", 2, null);
        Assert.assertTrue(filesTruncated.truncated);
        Assert.assertEquals(2, filesTruncated.items.size());
        Assert.assertEquals(2, filesTruncated.documentsMatched);
        Assert.assertEquals(2, filesTruncated.totalMatches);

        // count mode truncated at 2: documentsMatched must be 2 (not 3!), totalMatches=3+2=5 (not 6!)
        RagGrepSupport.GrepOutcome countTruncated = RagGrepSupport.grepDocuments(
                docs, "ERR_1", null, false, true, 0, "count", 2, null);
        Assert.assertTrue(countTruncated.truncated);
        Assert.assertEquals(2, countTruncated.items.size());
        Assert.assertEquals(2, countTruncated.documentsMatched);
        Assert.assertEquals(5, countTruncated.totalMatches);
    }

    private static Connection createMockConnection(final List<String> sqlLog, final List<List<Object>> paramLog) {
        return (Connection) Proxy.newProxyInstance(
                Wave2SdkP2StorageAndEntityTest.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("prepareStatement".equals(method.getName())) {
                            sqlLog.add(String.valueOf(args[0]));
                            final List<Object> params = new ArrayList<Object>();
                            paramLog.add(params);
                            return createMockPreparedStatement(params);
                        }
                        if ("close".equals(method.getName())) {
                            return null;
                        }
                        return defaultValue(method.getReturnType());
                    }
                });
    }

    private static PreparedStatement createMockPreparedStatement(final List<Object> params) {
        return (PreparedStatement) Proxy.newProxyInstance(
                Wave2SdkP2StorageAndEntityTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("setString".equals(name) || "setInt".equals(name)) {
                            int idx = ((Integer) args[0]).intValue() - 1;
                            while (params.size() <= idx) {
                                params.add(null);
                            }
                            params.set(idx, args[1]);
                            return null;
                        }
                        if ("executeQuery".equals(name)) {
                            return createEmptyResultSet();
                        }
                        return defaultValue(method.getReturnType());
                    }
                });
    }

    private static ResultSet createEmptyResultSet() {
        return (ResultSet) Proxy.newProxyInstance(
                Wave2SdkP2StorageAndEntityTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("next".equals(method.getName())) {
                            return Boolean.FALSE;
                        }
                        return defaultValue(method.getReturnType());
                    }
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == int.class) {
            return Integer.valueOf(0);
        }
        if (type == long.class) {
            return Long.valueOf(0L);
        }
        if (type == float.class) {
            return Float.valueOf(0.0f);
        }
        if (type == double.class) {
            return Double.valueOf(0.0d);
        }
        return null;
    }
}
