package io.github.lnyocly.ai4j.vector.store.qdrant;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.config.QdrantConfig;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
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

public class QdrantVectorStoreTest {

    @Test
    public void shouldUpsertWithPutMapNonUuidIdsAndRestoreOriginalIds() throws Exception {
        AtomicReference<String> upsertMethod = new AtomicReference<String>();
        AtomicReference<String> upsertBody = new AtomicReference<String>();
        AtomicReference<String> queryMethod = new AtomicReference<String>();
        AtomicReference<String> queryBody = new AtomicReference<String>();
        AtomicReference<String> scrollBody = new AtomicReference<String>();
        AtomicReference<String> deleteMethod = new AtomicReference<String>();
        AtomicReference<String> deleteBody = new AtomicReference<String>();

        String rawChunkId = "doc-1#chunk-0";
        String mappedUuid = QdrantVectorStore.toDeterministicUuid(rawChunkId);
        String validUuid = "550e8400-e29b-41d4-a716-446655440000";

        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/collections/demo/points", jsonHandler("{\"status\":\"ok\"}", upsertBody, upsertMethod));
        server.createContext("/collections/demo/points/query", jsonHandler(
                "{\"result\":{\"points\":["
                        + "{\"id\":\"" + mappedUuid + "\",\"score\":0.87,\"payload\":{\"content\":\"snippet\",\"sourceName\":\"manual.pdf\",\"_ai4j_original_id\":\"" + rawChunkId + "\"}},"
                        + "{\"id\":\"pt-1\",\"score\":0.50,\"payload\":{\"content\":\"legacy\"}}"
                        + "]}}",
                queryBody, queryMethod));
        server.createContext("/collections/demo/points/scroll", jsonHandler(
                "{\"result\":{\"points\":[{\"id\":\"pt-1\"}]}}",
                scrollBody, new AtomicReference<String>()));
        server.createContext("/collections/demo/points/delete", jsonHandler(
                "{\"status\":\"ok\"}",
                deleteBody, deleteMethod));
        server.start();
        try {
            Configuration configuration = new Configuration();
            configuration.setOkHttpClient(new OkHttpClient());
            QdrantConfig qdrantConfig = new QdrantConfig();
            qdrantConfig.setHost("http://127.0.0.1:" + server.getAddress().getPort());
            configuration.setQdrantConfig(qdrantConfig);

            QdrantVectorStore store = new QdrantVectorStore(configuration);
            int inserted = store.upsert(VectorUpsertRequest.builder()
                    .dataset("demo")
                    .records(Arrays.asList(
                            VectorRecord.builder()
                                    .id(rawChunkId)
                                    .vector(Arrays.asList(0.1f, 0.2f))
                                    .content("hello")
                                    .metadata(mapOf("sourceName", "manual.pdf"))
                                    .build(),
                            VectorRecord.builder()
                                    .id("42")
                                    .vector(Arrays.asList(0.3f, 0.4f))
                                    .content("numeric id")
                                    .build(),
                            VectorRecord.builder()
                                    .id(validUuid)
                                    .vector(Arrays.asList(0.5f, 0.6f))
                                    .content("uuid id")
                                    .build()))
                    .build());

            List<VectorSearchResult> results = store.search(VectorSearchRequest.builder()
                    .dataset("demo")
                    .vector(Arrays.asList(0.2f, 0.3f))
                    .topK(3)
                    .filter(mapOf("tenant", "acme"))
                    .build());
            boolean exists = store.exists(VectorExistsRequest.builder()
                    .dataset("demo")
                    .filter(mapOf("contentHash", "hash-1"))
                    .build());
            boolean deleted = store.delete(VectorDeleteRequest.builder()
                    .dataset("demo")
                    .ids(Arrays.asList(rawChunkId, "42", validUuid))
                    .build());

            Assert.assertEquals(3, inserted);
            Assert.assertEquals("PUT", upsertMethod.get());
            Assert.assertEquals("POST", queryMethod.get());
            Assert.assertEquals("POST", deleteMethod.get());
            Assert.assertTrue(upsertBody.get().contains("\"id\":\"" + mappedUuid + "\""));
            Assert.assertTrue(upsertBody.get().contains("\"_ai4j_original_id\":\"" + rawChunkId + "\""));
            Assert.assertTrue(upsertBody.get().contains("\"id\":42"));
            Assert.assertTrue(upsertBody.get().contains("\"id\":\"" + validUuid + "\""));
            Assert.assertTrue(upsertBody.get().contains("\"sourceName\":\"manual.pdf\""));
            Assert.assertTrue(queryBody.get().contains("\"limit\":3"));
            Assert.assertTrue(queryBody.get().contains("\"tenant\""));
            Assert.assertTrue(scrollBody.get().contains("\"limit\":1"));
            Assert.assertTrue(scrollBody.get().contains("\"contentHash\""));
            Assert.assertTrue(exists);
            Assert.assertTrue(deleted);
            Assert.assertTrue(deleteBody.get().contains("\"" + mappedUuid + "\""));
            Assert.assertTrue(deleteBody.get().contains("42"));
            Assert.assertTrue(deleteBody.get().contains("\"" + validUuid + "\""));

            Assert.assertEquals(2, results.size());
            Assert.assertEquals(rawChunkId, results.get(0).getId());
            Assert.assertEquals("snippet", results.get(0).getContent());
            Assert.assertFalse("Internal original id marker must be stripped from metadata",
                    results.get(0).getMetadata().containsKey(QdrantVectorStore.ORIGINAL_ID_KEY));
            Assert.assertEquals("pt-1", results.get(1).getId());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void shouldPreserveServerErrorBodyOnNon2xxResponse() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/collections/demo/points", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) {
                try {
                    read(exchange.getRequestBody());
                    byte[] response = "{\"status\":{\"error\":\"Wrong input: Vector dimension error: expected dim: 1536, got 2\"}}"
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(400, response.length);
                    OutputStream os = exchange.getResponseBody();
                    try {
                        os.write(response);
                    } finally {
                        os.close();
                    }
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }
        });
        server.start();
        try {
            Configuration configuration = new Configuration();
            configuration.setOkHttpClient(new OkHttpClient());
            QdrantConfig qdrantConfig = new QdrantConfig();
            qdrantConfig.setHost("http://127.0.0.1:" + server.getAddress().getPort());
            configuration.setQdrantConfig(qdrantConfig);

            QdrantVectorStore store = new QdrantVectorStore(configuration);
            try {
                store.upsert(VectorUpsertRequest.builder()
                        .dataset("demo")
                        .records(Collections.singletonList(VectorRecord.builder()
                                .id("doc-1")
                                .vector(Arrays.asList(0.1f, 0.2f))
                                .content("hello")
                                .build()))
                        .build());
                Assert.fail("Expected IOException on Qdrant 400");
            } catch (java.io.IOException expected) {
                Assert.assertTrue(expected.getMessage().contains("400"));
                Assert.assertTrue(expected.getMessage().contains("expected dim: 1536, got 2"));
            }
        } finally {
            server.stop(0);
        }
    }

    private HttpHandler jsonHandler(final String responseBody,
                                    final AtomicReference<String> requestBody,
                                    final AtomicReference<String> requestMethod) {
        return new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) {
                try {
                    requestMethod.set(exchange.getRequestMethod());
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
