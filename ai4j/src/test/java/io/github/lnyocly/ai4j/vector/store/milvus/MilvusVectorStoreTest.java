package io.github.lnyocly.ai4j.vector.store.milvus;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.config.MilvusConfig;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.vector.store.VectorExistsRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import okhttp3.OkHttpClient;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public class MilvusVectorStoreTest {

    @Test
    public void shouldUpsertAndSearchAgainstMilvusHttpApi() throws Exception {
        AtomicReference<String> upsertBody = new AtomicReference<String>();
        AtomicReference<String> searchBody = new AtomicReference<String>();
        AtomicReference<String> queryBody = new AtomicReference<String>();

        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v2/vectordb/entities/upsert", jsonHandler("{\"code\":0}", upsertBody));
        server.createContext("/v2/vectordb/entities/search", jsonHandler(
                "{\"code\":0,\"data\":[{\"id\":\"1\",\"distance\":0.92,\"entity\":{\"content\":\"snippet\",\"sourceName\":\"handbook.pdf\",\"pageNumber\":3}}]}",
                searchBody));
        server.createContext("/v2/vectordb/entities/query", jsonHandler(
                "{\"code\":0,\"data\":[{\"id\":\"1\"}]}",
                queryBody));
        server.start();
        try {
            Configuration configuration = new Configuration();
            configuration.setOkHttpClient(new OkHttpClient());
            MilvusConfig milvusConfig = new MilvusConfig();
            milvusConfig.setHost("http://127.0.0.1:" + server.getAddress().getPort());
            configuration.setMilvusConfig(milvusConfig);

            MilvusVectorStore store = new MilvusVectorStore(configuration);
            int inserted = store.upsert(VectorUpsertRequest.builder()
                    .dataset("demo_collection")
                    .records(Collections.singletonList(VectorRecord.builder()
                            .id("doc-1")
                            .vector(Arrays.asList(0.1f, 0.2f))
                            .content("hello milvus")
                            .metadata(mapOf("sourceName", "handbook.pdf"))
                            .build()))
                    .build());

            List<VectorSearchResult> results = store.search(VectorSearchRequest.builder()
                    .dataset("demo_collection")
                    .vector(Arrays.asList(0.2f, 0.3f))
                    .topK(2)
                    .filter(mapOf("tenant", "acme"))
                    .build());
            boolean exists = store.exists(VectorExistsRequest.builder()
                    .dataset("demo_collection")
                    .filter(mapOf("contentHash", "hash-1"))
                    .build());

            Assert.assertEquals(1, inserted);
            Assert.assertTrue(upsertBody.get().contains("\"collectionName\":\"demo_collection\""));
            Assert.assertTrue(upsertBody.get().contains("\"sourceName\":\"handbook.pdf\""));
            Assert.assertTrue(searchBody.get().contains("\"annsField\":\"vector\""));
            Assert.assertTrue(searchBody.get().contains("\"parentChunkId\""));
            Assert.assertTrue(searchBody.get().contains("\"entityKeys\""));
            Assert.assertTrue(searchBody.get().contains("\"allowedRoles\""));
            Assert.assertTrue(searchBody.get().contains("\"effectiveFrom\""));
            Assert.assertTrue(searchBody.get().contains("\"expiresAt\""));
            Assert.assertTrue(searchBody.get().contains("\"bboxes\""));
            Assert.assertTrue(searchBody.get().contains("\"mediaRefs\""));
            Assert.assertTrue(searchBody.get().contains("\"tenant == \\\"acme\\\"\""));
            Assert.assertTrue(queryBody.get().contains("\"limit\":1"));
            Assert.assertTrue(queryBody.get().contains("\"contentHash == \\\"hash-1\\\"\""));
            Assert.assertTrue(exists);
            Assert.assertEquals(1, results.size());
            Assert.assertEquals("1", results.get(0).getId());
            Assert.assertEquals("snippet", results.get(0).getContent());
            Assert.assertEquals(0.92f, results.get(0).getScore(), 0.001f);
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void shouldThrowOnNonZeroMilvusCodeAndComputeMetricScoresCorrectly() throws Exception {
        Assert.assertEquals(0.92f, MilvusVectorStore.toSimilarityScore("COSINE", 0.92f), 0.0001f);
        Assert.assertEquals(0.85f, MilvusVectorStore.toSimilarityScore("IP", 0.85f), 0.0001f);
        Assert.assertTrue(MilvusVectorStore.toSimilarityScore("L2", 0.08f) > 0.9f);
        Assert.assertEquals(0.2f, MilvusVectorStore.toSimilarityScore("L2", 4.0f), 0.0001f);

        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v2/vectordb/entities/upsert", jsonHandler(
                "{\"code\":1100,\"message\":\"collection not found\"}", new AtomicReference<String>()));
        server.createContext("/v2/vectordb/entities/search", jsonHandler(
                "{\"code\":0,\"data\":[{\"id\":\"near\",\"distance\":0.1,\"entity\":{\"content\":\"near\"}},"
                        + "{\"id\":\"far\",\"distance\":4.0,\"entity\":{\"content\":\"far\"}}]}",
                new AtomicReference<String>()));
        server.start();
        try {
            Configuration configuration = new Configuration();
            configuration.setOkHttpClient(new OkHttpClient());
            MilvusConfig milvusConfig = new MilvusConfig();
            milvusConfig.setHost("http://127.0.0.1:" + server.getAddress().getPort());
            milvusConfig.setMetricType("L2");
            configuration.setMilvusConfig(milvusConfig);

            MilvusVectorStore store = new MilvusVectorStore(configuration);
            try {
                store.upsert(VectorUpsertRequest.builder()
                        .dataset("missing_col")
                        .records(Collections.singletonList(VectorRecord.builder()
                                .id("1").vector(Arrays.asList(0.1f, 0.2f)).content("x").build()))
                        .build());
                Assert.fail("Expected IOException when Milvus returns code != 0");
            } catch (java.io.IOException expected) {
                Assert.assertTrue(expected.getMessage().contains("1100"));
                Assert.assertTrue(expected.getMessage().contains("collection not found"));
            }

            List<VectorSearchResult> l2Hits = store.search(VectorSearchRequest.builder()
                    .dataset("l2_col").vector(Arrays.asList(0.1f, 0.2f)).topK(2).build());
            Assert.assertEquals(2, l2Hits.size());
            Assert.assertTrue("L2 near vector must outscore far vector",
                    l2Hits.get(0).getScore() > l2Hits.get(1).getScore());
        } finally {
            server.stop(0);
        }
    }

    private HttpHandler jsonHandler(final String responseBody, final AtomicReference<String> requestBody) {
        return new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) {
                try {
                    requestBody.set(read(exchange.getRequestBody()));
                    byte[] response = responseBody.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    OutputStream outputStream = exchange.getResponseBody();
                    try {
                        outputStream.write(response);
                    } finally {
                        outputStream.close();
                    }
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }
        };
    }

    private String read(InputStream inputStream) throws Exception {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        byte[] buffer = new byte[256];
        int len;
        while ((len = inputStream.read(buffer)) != -1) {
            outputStream.write(buffer, 0, len);
        }
        return new String(outputStream.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Map<String, Object> mapOf(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }
}
