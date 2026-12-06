package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.config.ChromaConfig;
import io.github.lnyocly.ai4j.config.ElasticsearchConfig;
import io.github.lnyocly.ai4j.config.MilvusConfig;
import io.github.lnyocly.ai4j.config.PgVectorConfig;
import io.github.lnyocly.ai4j.config.QdrantConfig;
import io.github.lnyocly.ai4j.config.RedisVectorConfig;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.vector.pinecone.PineconeDelete;
import io.github.lnyocly.ai4j.vector.pinecone.PineconeQuery;
import io.github.lnyocly.ai4j.vector.pinecone.PineconeQueryResponse;
import io.github.lnyocly.ai4j.vector.service.PineconeService;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import io.github.lnyocly.ai4j.vector.store.chroma.ChromaVectorStore;
import io.github.lnyocly.ai4j.vector.store.elasticsearch.ElasticsearchVectorStore;
import io.github.lnyocly.ai4j.vector.store.memory.InMemoryVectorStore;
import io.github.lnyocly.ai4j.vector.store.milvus.MilvusVectorStore;
import io.github.lnyocly.ai4j.vector.store.pgvector.PgVectorStore;
import io.github.lnyocly.ai4j.vector.store.pinecone.PineconeVectorStore;
import io.github.lnyocly.ai4j.vector.store.qdrant.QdrantVectorStore;
import io.github.lnyocly.ai4j.vector.store.redis.RedisVectorStore;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Assert;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;

public class FilterExpressionAndVectorStoreTest {

    @Test
    public void shouldEvaluateFilterExpressionsAndDetectPostFilterRequirements() {
        FilterExpression expr = FilterExpression.and(
                FilterExpression.eq("tenant", "acme"),
                FilterExpression.containsAny("allowedRoles", Arrays.asList("finance", "admin")),
                FilterExpression.range("effectiveFrom", 20240101L, 20261231L),
                FilterExpression.not(FilterExpression.eq("docStatus", "REVOKED"))
        );

        Map<String, Object> allowed = mapOf(
                "tenant", "acme",
                "allowedRoles", Arrays.asList("hr", "finance"),
                "effectiveFrom", 20250601L,
                "docStatus", "ACTIVE"
        );
        Map<String, Object> wrongRole = mapOf(
                "tenant", "acme",
                "allowedRoles", Arrays.asList("guest"),
                "effectiveFrom", 20250601L,
                "docStatus", "ACTIVE"
        );
        Map<String, Object> revoked = mapOf(
                "tenant", "acme",
                "allowedRoles", Arrays.asList("admin"),
                "effectiveFrom", 20250601L,
                "docStatus", "REVOKED"
        );
        Map<String, Object> expired = mapOf(
                "tenant", "acme",
                "allowedRoles", Arrays.asList("admin"),
                "effectiveFrom", 20230101L,
                "docStatus", "ACTIVE"
        );

        Assert.assertTrue(FilterEvaluator.matches(allowed, expr));
        Assert.assertFalse(FilterEvaluator.matches(wrongRole, expr));
        Assert.assertFalse(FilterEvaluator.matches(revoked, expr));
        Assert.assertFalse(FilterEvaluator.matches(expired, expr));
        Assert.assertFalse(FilterEvaluator.matches(Collections.<String, Object>emptyMap(), expr));

        Map<String, Object> pushdown = FilterEvaluator.extractPushdownEqualityFilters(expr);
        Assert.assertEquals(1, pushdown.size());
        Assert.assertEquals("acme", pushdown.get("tenant"));
        Assert.assertTrue(FilterEvaluator.requiresPostFilter(expr));
        Assert.assertFalse(FilterEvaluator.requiresPostFilter(FilterExpression.and(
                FilterExpression.eq("tenant", "acme"),
                FilterExpression.eq("biz", "erp"))));
        Assert.assertTrue(FilterEvaluator.requiresPostFilter(
                FilterExpression.eq("tenant", "acme"),
                mapOf("tenant", "other")));
    }

    @Test
    public void shouldFilterAndDeleteWithFilterExpressionInInMemoryVectorStore() throws Exception {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsert(VectorUpsertRequest.builder()
                .dataset("kb")
                .records(Arrays.asList(
                        VectorRecord.builder().id("doc-ok").vector(Arrays.asList(1f, 0f)).content("ok")
                                .metadata(mapOf("tenant", "acme", "allowedRoles", Arrays.asList("eng", "admin"), "version", 2))
                                .build(),
                        VectorRecord.builder().id("doc-acl-deny").vector(Arrays.asList(1f, 0f)).content("deny")
                                .metadata(mapOf("tenant", "acme", "allowedRoles", Arrays.asList("sales"), "version", 2))
                                .build(),
                        VectorRecord.builder().id("doc-old").vector(Arrays.asList(1f, 0f)).content("old")
                                .metadata(mapOf("tenant", "acme", "allowedRoles", Arrays.asList("eng"), "version", 1))
                                .build()
                ))
                .build());

        FilterExpression aclAndVersion = FilterExpression.and(
                FilterExpression.containsAny("allowedRoles", Arrays.asList("eng")),
                FilterExpression.gte("version", 2)
        );
        List<VectorSearchResult> results = store.search(VectorSearchRequest.builder()
                .dataset("kb")
                .vector(Arrays.asList(1f, 0f))
                .filter(mapOf("tenant", "acme"))
                .filterExpression(aclAndVersion)
                .topK(5)
                .build());

        Assert.assertEquals(1, results.size());
        Assert.assertEquals("doc-ok", results.get(0).getId());

        // Delete only records with version < 2 via FilterExpression
        Assert.assertTrue(store.delete(VectorDeleteRequest.builder()
                .dataset("kb")
                .filterExpression(FilterExpression.lt("version", 2))
                .build()));

        List<VectorSearchResult> remaining = store.search(VectorSearchRequest.builder()
                .dataset("kb")
                .vector(Arrays.asList(1f, 0f))
                .topK(10)
                .build());
        Assert.assertEquals(2, remaining.size());
    }

    @Test
    public void shouldPushdownOversampleAndPostFilterInElasticsearchVectorStore() throws Exception {
        MockWebServer server = new MockWebServer();
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{"
                + "\"hits\":{\"hits\":["
                + "{\"_id\":\"blocked\",\"_score\":0.95,\"_source\":{\"content\":\"secret\",\"metadata\":{\"tenant\":\"acme\",\"allowedRoles\":[\"hr\"],\"version\":1}}},"
                + "{\"_id\":\"allowed-1\",\"_score\":0.90,\"_source\":{\"content\":\"public-1\",\"metadata\":{\"tenant\":\"acme\",\"allowedRoles\":[\"eng\"],\"version\":2}}},"
                + "{\"_id\":\"allowed-2\",\"_score\":0.85,\"_source\":{\"content\":\"public-2\",\"metadata\":{\"tenant\":\"acme\",\"allowedRoles\":[\"eng\"],\"version\":3}}}"
                + "]}}"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"deleted\":1}"));
        server.start();
        try {
            Configuration config = new Configuration();
            config.setOkHttpClient(new OkHttpClient());
            ElasticsearchConfig esConfig = new ElasticsearchConfig();
            esConfig.setHost(server.url("/").toString());
            esConfig.setIndexName("test_vec");
            config.setElasticsearchConfig(esConfig);

            ElasticsearchVectorStore store = new ElasticsearchVectorStore(config);
            FilterExpression expr = FilterExpression.and(
                    FilterExpression.eq("tenant", "acme"),
                    FilterExpression.containsAny("allowedRoles", Arrays.asList("eng")),
                    FilterExpression.gte("version", 2)
            );
            List<VectorSearchResult> hits = store.search(VectorSearchRequest.builder()
                    .dataset("ds1")
                    .vector(Arrays.asList(1f, 0f))
                    .topK(1)
                    .filterExpression(expr)
                    .build());

            RecordedRequest searchReq = server.takeRequest();
            String searchBody = searchReq.getBody().readUtf8();
            Assert.assertTrue("Should push down tenant equality", searchBody.contains("\"metadata.tenant\":\"acme\""));
            Assert.assertTrue("Should oversample k >= 50", searchBody.contains("\"k\":50"));
            Assert.assertEquals(1, hits.size());
            Assert.assertEquals("allowed-1", hits.get(0).getId());

            Assert.assertTrue(store.delete(VectorDeleteRequest.builder()
                    .dataset("ds1")
                    .filterExpression(FilterExpression.eq("documentId", "doc-9"))
                    .build()));
            RecordedRequest deleteReq = server.takeRequest();
            Assert.assertTrue(deleteReq.getBody().readUtf8().contains("\"metadata.documentId\":\"doc-9\""));
        } finally {
            server.shutdown();
        }
    }

    @Test
    public void shouldPushdownOversampleAndPostFilterInQdrantMilvusChromaAndPinecone() throws Exception {
        // Qdrant
        MockWebServer qdrantServer = new MockWebServer();
        qdrantServer.enqueue(new MockResponse().setResponseCode(200).setBody("{"
                + "\"result\":{\"points\":["
                + "{\"id\":\"deny\",\"score\":0.99,\"payload\":{\"content\":\"a\",\"tenant\":\"acme\",\"allowedRoles\":[\"hr\"]}},"
                + "{\"id\":\"allow\",\"score\":0.88,\"payload\":{\"content\":\"b\",\"tenant\":\"acme\",\"allowedRoles\":[\"eng\"]}}"
                + "]}}"));
        qdrantServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"status\":\"ok\"}"));
        qdrantServer.start();
        try {
            Configuration config = new Configuration();
            config.setOkHttpClient(new OkHttpClient());
            QdrantConfig qConfig = new QdrantConfig();
            qConfig.setHost(qdrantServer.url("/").toString());
            config.setQdrantConfig(qConfig);

            QdrantVectorStore store = new QdrantVectorStore(config);
            List<VectorSearchResult> hits = store.search(VectorSearchRequest.builder()
                    .dataset("demo")
                    .vector(Arrays.asList(1f, 0f))
                    .topK(2)
                    .includeMetadata(Boolean.FALSE)
                    .filterExpression(FilterExpression.and(
                            FilterExpression.eq("tenant", "acme"),
                            FilterExpression.containsAny("allowedRoles", Arrays.asList("eng"))))
                    .build());

            String qBody = qdrantServer.takeRequest().getBody().readUtf8();
            Assert.assertTrue(qBody.contains("\"limit\":50"));
            Assert.assertTrue(qBody.contains("\"with_payload\":true"));
            Assert.assertTrue(qBody.contains("\"tenant\""));
            Assert.assertEquals(1, hits.size());
            Assert.assertEquals("allow", hits.get(0).getId());
            Assert.assertTrue(hits.get(0).getMetadata().isEmpty());

            Assert.assertTrue(store.delete(VectorDeleteRequest.builder()
                    .dataset("demo")
                    .filterExpression(FilterExpression.eq("documentId", "d1"))
                    .build()));
            Assert.assertTrue(qdrantServer.takeRequest().getBody().readUtf8().contains("\"documentId\""));
        } finally {
            qdrantServer.shutdown();
        }

        // Milvus
        MockWebServer milvusServer = new MockWebServer();
        milvusServer.enqueue(new MockResponse().setResponseCode(200).setBody("{"
                + "\"data\":["
                + "{\"id\":\"m-old\",\"distance\":0.05,\"entity\":{\"content\":\"old\",\"tenant\":\"acme\",\"version\":1}},"
                + "{\"id\":\"m-new\",\"distance\":0.10,\"entity\":{\"content\":\"new\",\"tenant\":\"acme\",\"version\":3}}"
                + "]}"));
        milvusServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"code\":0}"));
        milvusServer.start();
        try {
            Configuration config = new Configuration();
            config.setOkHttpClient(new OkHttpClient());
            MilvusConfig mConfig = new MilvusConfig();
            mConfig.setHost(milvusServer.url("/").toString());
            config.setMilvusConfig(mConfig);

            MilvusVectorStore store = new MilvusVectorStore(config);
            List<VectorSearchResult> hits = store.search(VectorSearchRequest.builder()
                    .dataset("col1")
                    .vector(Arrays.asList(1f, 0f))
                    .topK(2)
                    .filterExpression(FilterExpression.and(
                            FilterExpression.eq("tenant", "acme"),
                            FilterExpression.gt("version", 2)))
                    .build());

            String mBody = milvusServer.takeRequest().getBody().readUtf8();
            Assert.assertTrue(mBody.contains("\"limit\":50"));
            Assert.assertTrue(mBody.contains("tenant == \\\"acme\\\""));
            Assert.assertEquals(1, hits.size());
            Assert.assertEquals("m-new", hits.get(0).getId());

            Assert.assertTrue(store.delete(VectorDeleteRequest.builder()
                    .dataset("col1")
                    .filterExpression(FilterExpression.eq("documentId", "d1"))
                    .build()));
            Assert.assertTrue(milvusServer.takeRequest().getBody().readUtf8().contains("documentId == \\\"d1\\\""));
        } finally {
            milvusServer.shutdown();
        }

        // Chroma
        MockWebServer chromaServer = new MockWebServer();
        chromaServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"id\":\"col-1\"}"));
        chromaServer.enqueue(new MockResponse().setResponseCode(200).setBody("{"
                + "\"ids\":[[\"c-deny\",\"c-ok\"]],"
                + "\"documents\":[[\"deny\",\"ok\"]],"
                + "\"metadatas\":[[{\"dataset\":\"ds\",\"tenant\":\"acme\",\"tier\":\"legacy\"},{\"dataset\":\"ds\",\"tenant\":\"acme\",\"tier\":\"pro\"}]],"
                + "\"distances\":[[0.05,0.12]]}"));
        chromaServer.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
        chromaServer.start();
        try {
            Configuration config = new Configuration();
            config.setOkHttpClient(new OkHttpClient());
            ChromaConfig cConfig = new ChromaConfig();
            cConfig.setHost(chromaServer.url("/").toString());
            config.setChromaConfig(cConfig);

            ChromaVectorStore store = new ChromaVectorStore(config);
            List<VectorSearchResult> hits = store.search(VectorSearchRequest.builder()
                    .dataset("ds")
                    .vector(Arrays.asList(1f, 0f))
                    .topK(2)
                    .filterExpression(FilterExpression.and(
                            FilterExpression.eq("tenant", "acme"),
                            FilterExpression.ne("tier", "legacy")))
                    .build());
            chromaServer.takeRequest(); // collection lookup
            String cBody = chromaServer.takeRequest().getBody().readUtf8();
            Assert.assertTrue(cBody.contains("\"n_results\":50"));
            Assert.assertTrue(cBody.contains("\"tenant\""));
            Assert.assertEquals(1, hits.size());
            Assert.assertEquals("c-ok", hits.get(0).getId());

            Assert.assertTrue(store.delete(VectorDeleteRequest.builder()
                    .dataset("ds")
                    .filterExpression(FilterExpression.eq("documentId", "d1"))
                    .build()));
            Assert.assertTrue(chromaServer.takeRequest().getBody().readUtf8().contains("\"documentId\""));
        } finally {
            chromaServer.shutdown();
        }

        // Pinecone
        final PineconeQuery[] capturedQuery = new PineconeQuery[1];
        final PineconeDelete[] capturedDelete = new PineconeDelete[1];
        PineconeVectorStore pineconeStore = new PineconeVectorStore(new PineconeService(new Configuration()) {
            @Override
            public PineconeQueryResponse query(PineconeQuery req) {
                capturedQuery[0] = req;
                PineconeQueryResponse.Match m1 = new PineconeQueryResponse.Match();
                m1.setId("p-old");
                m1.setScore(0.95f);
                Map<String, String> meta1 = new LinkedHashMap<String, String>();
                meta1.put("content", "old");
                meta1.put("tenant", "acme");
                meta1.put("version", "1");
                m1.setMetadata(meta1);

                PineconeQueryResponse.Match m2 = new PineconeQueryResponse.Match();
                m2.setId("p-new");
                m2.setScore(0.88f);
                Map<String, String> meta2 = new LinkedHashMap<String, String>();
                meta2.put("content", "new");
                meta2.put("tenant", "acme");
                meta2.put("version", "5");
                m2.setMetadata(meta2);

                PineconeQueryResponse resp = new PineconeQueryResponse();
                resp.setMatches(Arrays.asList(m1, m2));
                return resp;
            }

            @Override
            public Boolean delete(PineconeDelete req) {
                capturedDelete[0] = req;
                return Boolean.TRUE;
            }
        });

        List<VectorSearchResult> pHits = pineconeStore.search(VectorSearchRequest.builder()
                .dataset("ns1")
                .vector(Arrays.asList(1f, 0f))
                .topK(2)
                .filterExpression(FilterExpression.and(
                        FilterExpression.eq("tenant", "acme"),
                        FilterExpression.gte("version", 3)))
                .build());
        Assert.assertEquals(Integer.valueOf(50), capturedQuery[0].getTopK());
        Assert.assertEquals("acme", capturedQuery[0].getFilter().get("tenant"));
        Assert.assertEquals(1, pHits.size());
        Assert.assertEquals("p-new", pHits.get(0).getId());

        Assert.assertTrue(pineconeStore.delete(VectorDeleteRequest.builder()
                .dataset("ns1")
                .filterExpression(FilterExpression.eq("documentId", "doc-p1"))
                .build()));
        Assert.assertEquals("doc-p1", capturedDelete[0].getFilter().get("documentId"));
    }

    @Test
    public void shouldPushdownOversampleAndPostFilterInPgVectorStore() throws Exception {
        final List<String> executedSql = new ArrayList<String>();
        final List<List<Object>> executedParams = new ArrayList<List<Object>>();
        Driver mockDriver = new MockPgDriver(executedSql, executedParams);
        DriverManager.registerDriver(mockDriver);
        try {
            PgVectorConfig config = new PgVectorConfig();
            config.setJdbcUrl("jdbc:ai4j-mockpg://local/test");
            PgVectorStore store = new PgVectorStore(config);

            List<VectorSearchResult> hits = store.search(VectorSearchRequest.builder()
                    .dataset("ds_pg")
                    .vector(Arrays.asList(1f, 0f))
                    .topK(1)
                    .filterExpression(FilterExpression.and(
                            FilterExpression.eq("tenant", "acme"),
                            FilterExpression.containsAny("allowedRoles", Arrays.asList("eng"))))
                    .build());

            Assert.assertEquals(1, executedSql.size());
            Assert.assertTrue(executedSql.get(0).contains("metadata ->> 'tenant' = ?"));
            Assert.assertEquals(Integer.valueOf(50), executedParams.get(0).get(executedParams.get(0).size() - 1));
            Assert.assertEquals(1, hits.size());
            Assert.assertEquals("pg-allowed", hits.get(0).getId());

            Assert.assertTrue(store.delete(VectorDeleteRequest.builder()
                    .dataset("ds_pg")
                    .filterExpression(FilterExpression.eq("documentId", "doc-pg-1"))
                    .build()));
            Assert.assertEquals(2, executedSql.size());
            Assert.assertTrue(executedSql.get(1).contains("metadata ->> 'documentId' = ?"));
        } finally {
            DriverManager.deregisterDriver(mockDriver);
        }
    }

    private static Map<String, Object> mapOf(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private static final class MockPgDriver implements Driver {
        private final List<String> executedSql;
        private final List<List<Object>> executedParams;

        private MockPgDriver(List<String> executedSql, List<List<Object>> executedParams) {
            this.executedSql = executedSql;
            this.executedParams = executedParams;
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            if (!acceptsURL(url)) {
                return null;
            }
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("prepareStatement".equals(method.getName())) {
                                final String sql = String.valueOf(args[0]);
                                executedSql.add(sql);
                                final List<Object> params = new ArrayList<Object>();
                                executedParams.add(params);
                                return createPreparedStatement(params);
                            }
                            if ("close".equals(method.getName())) {
                                return null;
                            }
                            return null;
                        }
                    });
        }

        private PreparedStatement createPreparedStatement(final List<Object> params) {
            return (PreparedStatement) Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String name = method.getName();
                            if ("setObject".equals(name) || "setString".equals(name)) {
                                int idx = ((Integer) args[0]).intValue();
                                while (params.size() < idx) {
                                    params.add(null);
                                }
                                params.set(idx - 1, args[1]);
                                return null;
                            }
                            if ("executeQuery".equals(name)) {
                                return createResultSet();
                            }
                            if ("executeUpdate".equals(name)) {
                                return Integer.valueOf(1);
                            }
                            return null;
                        }
                    });
        }

        private ResultSet createResultSet() {
            final int[] cursor = new int[]{-1};
            final String[][] rows = new String[][]{
                    {"pg-denied", "secret", "{\"tenant\":\"acme\",\"allowedRoles\":[\"hr\"]}", "0.05"},
                    {"pg-allowed", "public", "{\"tenant\":\"acme\",\"allowedRoles\":[\"eng\"]}", "0.10"}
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
                            if ("getString".equals(name)) {
                                String col = String.valueOf(args[0]);
                                if ("id".equals(col)) {
                                    return rows[cursor[0]][0];
                                }
                                if ("content".equals(col)) {
                                    return rows[cursor[0]][1];
                                }
                                if ("metadata_json".equals(col)) {
                                    return rows[cursor[0]][2];
                                }
                            }
                            if ("getFloat".equals(name)) {
                                return Float.valueOf(Float.parseFloat(rows[cursor[0]][3]));
                            }
                            return null;
                        }
                    });
        }

        @Override
        public boolean acceptsURL(String url) {
            return url != null && url.startsWith("jdbc:ai4j-mockpg:");
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getGlobal();
        }
    }

    @Test
    public void shouldFailClosedOnNonEqConflictingOrNullDeletesAcrossAllSevenRemoteVectorStores() throws Exception {
        MockWebServer server = new MockWebServer();
        server.start();
        try {
            String baseUrl = server.url("/").toString();
            Configuration config = new Configuration();
            config.setOkHttpClient(new OkHttpClient());

            ChromaConfig chromaCfg = new ChromaConfig();
            chromaCfg.setHost(baseUrl);
            chromaCfg.setCollection("col1");
            config.setChromaConfig(chromaCfg);

            ElasticsearchConfig esCfg = new ElasticsearchConfig();
            esCfg.setHost(baseUrl);
            esCfg.setIndexName("idx1");
            config.setElasticsearchConfig(esCfg);

            MilvusConfig milvusCfg = new MilvusConfig();
            milvusCfg.setHost(baseUrl);
            config.setMilvusConfig(milvusCfg);

            QdrantConfig qdrantCfg = new QdrantConfig();
            qdrantCfg.setHost(baseUrl);
            config.setQdrantConfig(qdrantCfg);

            PgVectorConfig pgCfg = new PgVectorConfig();
            pgCfg.setJdbcUrl("jdbc:ai4j-mockpg:fail-closed");
            pgCfg.setTableName("ai4j_vectors");
            config.setPgVectorConfig(pgCfg);

            RedisVectorConfig redisCfg = new RedisVectorConfig();
            redisCfg.setHost("127.0.0.1");
            redisCfg.setPort(16379);
            redisCfg.setIndexName("idx_redis");

            final List<PineconeDelete> pineconeDeletes = new ArrayList<PineconeDelete>();
            PineconeService recordingPinecone = new PineconeService(config) {
                @Override
                public Boolean delete(PineconeDelete pineconeDelete) {
                    pineconeDeletes.add(pineconeDelete);
                    return Boolean.TRUE;
                }
            };

            List<VectorStore> stores = Arrays.<VectorStore>asList(
                    new ChromaVectorStore(config),
                    new ElasticsearchVectorStore(config),
                    new MilvusVectorStore(config),
                    new PgVectorStore(config),
                    new PineconeVectorStore(recordingPinecone),
                    new QdrantVectorStore(config),
                    new RedisVectorStore(redisCfg)
            );

            List<FilterExpression> unsafeFilters = Arrays.asList(
                    FilterExpression.and(FilterExpression.eq("tenant", "acme"), FilterExpression.lt("expiresAt", 100L)),
                    FilterExpression.and(FilterExpression.eq("tenant", "acme"), FilterExpression.in("documentId", "d1", "d2")),
                    FilterExpression.and(FilterExpression.eq("tenant", "A"), FilterExpression.eq("tenant", "B")),
                    FilterExpression.eq("tenant", null)
            );

            for (VectorStore store : stores) {
                for (FilterExpression unsafe : unsafeFilters) {
                    try {
                        store.delete(VectorDeleteRequest.builder()
                                .dataset("ds1")
                                .filterExpression(unsafe)
                                .build());
                        Assert.fail("Expected UnsupportedOperationException for " + store.getClass().getSimpleName());
                    } catch (UnsupportedOperationException expected) {
                        Assert.assertTrue(expected.getMessage().contains("delete()"));
                    }
                }
            }

            // Pinecone must also fail closed when a pushdown value is whitespace-only (would serialize to null)
            PineconeVectorStore pineconeStore = new PineconeVectorStore(recordingPinecone);
            try {
                pineconeStore.delete(VectorDeleteRequest.builder()
                        .dataset("ds1")
                        .filterExpression(FilterExpression.eq("tenant", "   "))
                        .build());
                Assert.fail("Expected UnsupportedOperationException for blank Pinecone delete filter");
            } catch (UnsupportedOperationException expected) {
                Assert.assertTrue(expected.getMessage().contains("PineconeVectorStore"));
            }

            Assert.assertEquals("No HTTP delete calls must be issued on refused filters", 0, server.getRequestCount());
            Assert.assertTrue("No Pinecone delete calls must be issued on refused filters", pineconeDeletes.isEmpty());
        } finally {
            server.shutdown();
        }
    }

    @Test
    public void shouldFailClosedOnNullEqAndPreserveExact64BitAndLeadingZeroIdEquality() throws Exception {
        // 1. Null-valued EQ and collection exactFilters MUST require post-filter and fail closed
        FilterExpression nullTenant = FilterExpression.eq("tenant", null);
        Assert.assertTrue(FilterEvaluator.requiresPostFilter(nullTenant));
        Assert.assertTrue(FilterEvaluator.requiresPostFilter(null, mapOf("allowedRoles", Arrays.asList("admin"))));
        Assert.assertFalse(FilterEvaluator.matches(mapOf("tenant", "acme"), nullTenant));
        Assert.assertFalse("Missing field must NOT match EQ(field, null) fail-closed",
                FilterEvaluator.matches(Collections.<String, Object>emptyMap(), nullTenant));

        // 2. 64-bit Snowflake IDs > 2^53 and leading-zero string IDs must never collide
        long snowflake1 = 1800000000000000001L;
        long snowflake2 = 1800000000000000002L;
        Assert.assertTrue(FilterEvaluator.matches(mapOf("tenantId", snowflake1), FilterExpression.eq("tenantId", snowflake1)));
        Assert.assertFalse("64-bit Long IDs must not collide via double coercion",
                FilterEvaluator.matches(mapOf("tenantId", snowflake1), FilterExpression.eq("tenantId", snowflake2)));
        Assert.assertFalse("64-bit numeric String IDs must not collide via double coercion",
                FilterEvaluator.matches(mapOf("tenantId", "1800000000000000001"),
                        FilterExpression.eq("tenantId", "1800000000000000002")));
        Assert.assertFalse("Leading-zero string IDs must not collide with stripped string IDs",
                FilterEvaluator.matches(mapOf("accountCode", "00123"), FilterExpression.eq("accountCode", "123")));
        Assert.assertTrue(FilterEvaluator.matches(mapOf("accountCode", "00123"), FilterExpression.eq("accountCode", "00123")));
        Assert.assertTrue("Long vs Integer numeric equality still works",
                FilterEvaluator.matches(mapOf("version", Long.valueOf(2L)), FilterExpression.eq("version", Integer.valueOf(2))));

        // 3. End-to-end remote store check: EQ("tenant", null) returns 0 hits instead of leaking all tenants
        MockWebServer server = new MockWebServer();
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{"
                + "\"hits\":{\"hits\":["
                + "{\"_id\":\"t1\",\"_score\":0.95,\"_source\":{\"content\":\"tenant-a secret\",\"metadata\":{\"tenant\":\"alpha\"}}},"
                + "{\"_id\":\"t2\",\"_score\":0.90,\"_source\":{\"content\":\"untagged\",\"metadata\":{}}}"
                + "]}}"));
        server.start();
        try {
            Configuration config = new Configuration();
            config.setOkHttpClient(new OkHttpClient());
            ElasticsearchConfig esCfg = new ElasticsearchConfig();
            esCfg.setHost(server.url("/").toString());
            esCfg.setIndexName("test_vec_null");
            config.setElasticsearchConfig(esCfg);

            ElasticsearchVectorStore store = new ElasticsearchVectorStore(config);
            List<VectorSearchResult> hits = store.search(VectorSearchRequest.builder()
                    .dataset("ds1")
                    .vector(Arrays.asList(1f, 0f))
                    .topK(5)
                    .filterExpression(nullTenant)
                    .build());
            Assert.assertTrue("Null tenant ACL must return 0 hits fail-closed", hits.isEmpty());
        } finally {
            server.shutdown();
        }
    }

    @Test
    public void shouldRoundTripFilterExpressionAndRagQueryViaJackson() throws Exception {
        FilterExpression expr = FilterExpression.and(
                FilterExpression.eq("tenant", "acme"),
                FilterExpression.ne("status", "ARCHIVED"),
                FilterExpression.in("region", Arrays.<Object>asList("us-east", "eu-west")),
                FilterExpression.containsAny("allowedRoles", Arrays.<Object>asList("finance", "admin")),
                FilterExpression.or(
                        FilterExpression.gte("version", 2),
                        FilterExpression.lt("priority", 5)),
                FilterExpression.not(FilterExpression.eq("deleted", Boolean.TRUE))
        );

        String exprJson = JsonCodec.toJson(expr);
        FilterExpression decoded = JsonCodec.fromJson(exprJson, FilterExpression.class);
        Assert.assertNotNull(decoded);
        Assert.assertEquals(FilterExpression.Operator.AND, decoded.getOperator());
        Assert.assertEquals(6, decoded.getChildren().size());

        Map<String, Object> allowed = mapOf(
                "tenant", "acme",
                "status", "ACTIVE",
                "region", "us-east",
                "allowedRoles", Arrays.asList("finance"),
                "version", 3,
                "priority", 10,
                "deleted", Boolean.FALSE);
        Map<String, Object> blockedTenant = mapOf(
                "tenant", "other",
                "status", "ACTIVE",
                "region", "us-east",
                "allowedRoles", Arrays.asList("finance"),
                "version", 3,
                "priority", 10,
                "deleted", Boolean.FALSE);
        Map<String, Object> blockedDeleted = mapOf(
                "tenant", "acme",
                "status", "ACTIVE",
                "region", "us-east",
                "allowedRoles", Arrays.asList("finance"),
                "version", 3,
                "priority", 10,
                "deleted", Boolean.TRUE);

        Assert.assertTrue(FilterEvaluator.matches(allowed, decoded));
        Assert.assertFalse(FilterEvaluator.matches(blockedTenant, decoded));
        Assert.assertFalse(FilterEvaluator.matches(blockedDeleted, decoded));

        // RagQuery carrying FilterExpression (e.g. REST POST /search JSON payload) must deserialize cleanly
        RagQuery query = RagQuery.builder()
                .query("reimbursement policy")
                .dataset("corp")
                .filterExpression(expr)
                .build();
        RagQuery decodedQuery = JsonCodec.fromJson(JsonCodec.toJson(query), RagQuery.class);
        Assert.assertNotNull(decodedQuery.getFilterExpression());
        Assert.assertTrue(FilterEvaluator.matches(allowed, decodedQuery.getFilterExpression()));
        Assert.assertFalse(FilterEvaluator.matches(blockedTenant, decodedQuery.getFilterExpression()));
    }
}
