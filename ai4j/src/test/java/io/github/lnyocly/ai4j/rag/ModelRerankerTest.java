package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.rerank.entity.RerankRequest;
import io.github.lnyocly.ai4j.rerank.entity.RerankResponse;
import io.github.lnyocly.ai4j.rerank.entity.RerankResult;
import io.github.lnyocly.ai4j.service.IRerankService;
import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class ModelRerankerTest {

    @Test
    public void shouldReorderHitsByModelScoresAndKeepTail() throws Exception {
        ModelReranker reranker = new ModelReranker(new IRerankService() {
            @Override
            public RerankResponse rerank(String baseUrl, String apiKey, RerankRequest request) {
                return rerank(request);
            }

            @Override
            public RerankResponse rerank(RerankRequest request) {
                return RerankResponse.builder()
                        .model(request.getModel())
                        .results(Arrays.asList(
                                RerankResult.builder().index(1).relevanceScore(0.93f).build(),
                                RerankResult.builder().index(0).relevanceScore(0.41f).build()
                        ))
                        .build();
            }
        }, "jina-reranker-v2-base-multilingual", 2, null, false, true);

        List<RagHit> hits = reranker.rerank("vacation policy", Arrays.asList(
                RagHit.builder().id("a").content("doc-a").retrievalScore(0.55f).build(),
                RagHit.builder().id("b").content("doc-b").retrievalScore(0.52f).build(),
                RagHit.builder().id("c").content("doc-c").retrievalScore(0.40f).build()
        ));

        Assert.assertEquals(3, hits.size());
        Assert.assertEquals("b", hits.get(0).getId());
        Assert.assertEquals(Float.valueOf(0.93f), hits.get(0).getRerankScore());
        Assert.assertEquals("a", hits.get(1).getId());
        Assert.assertEquals(Float.valueOf(0.41f), hits.get(1).getRerankScore());
        Assert.assertEquals("c", hits.get(2).getId());
        Assert.assertNull(hits.get(2).getRerankScore());
    }

    @Test
    public void shouldSendPlainStringDocumentsByDefaultAndEnforceStrictTopN() throws Exception {
        okhttp3.mockwebserver.MockWebServer server = new okhttp3.mockwebserver.MockWebServer();
        server.enqueue(new okhttp3.mockwebserver.MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"model\":\"BAAI/bge-reranker-v2-m3\",\"results\":["
                        + "{\"index\":0,\"relevance_score\":0.15},"
                        + "{\"index\":1,\"relevance_score\":0.95},"
                        + "{\"index\":2,\"relevance_score\":0.82},"
                        + "{\"index\":3,\"relevance_score\":0.40}"
                        + "]}"));
        server.start();
        try {
            io.github.lnyocly.ai4j.platform.standard.rerank.StandardRerankService service =
                    new io.github.lnyocly.ai4j.platform.standard.rerank.StandardRerankService(
                            new okhttp3.OkHttpClient(), server.url("/").toString(), "test-key", "v1/rerank");

            ModelReranker reranker = new ModelReranker(service, "BAAI/bge-reranker-v2-m3", 2, null, false, false);
            java.util.Map<String, Object> meta = java.util.Collections.<String, Object>singletonMap("tenant", "acme");
            List<RagHit> hits = reranker.rerank("vacation policy", Arrays.asList(
                    RagHit.builder().id("a").content("doc-a").sectionTitle("Intro").metadata(meta).build(),
                    RagHit.builder().id("b").content("doc-b").sectionTitle("Policy").metadata(meta).build(),
                    RagHit.builder().id("c").content("doc-c").sectionTitle("FAQ").metadata(meta).build(),
                    RagHit.builder().id("d").content("doc-d").sectionTitle("End").metadata(meta).build()
            ));

            okhttp3.mockwebserver.RecordedRequest recorded = server.takeRequest();
            String body = recorded.getBody().readUtf8();
            com.fasterxml.jackson.databind.JsonNode root = io.github.lnyocly.ai4j.codec.JsonCodec.readTree(body);
            com.fasterxml.jackson.databind.JsonNode docsNode = root.get("documents");
            Assert.assertTrue(docsNode.isArray());
            Assert.assertEquals(4, docsNode.size());
            for (int i = 0; i < docsNode.size(); i++) {
                Assert.assertTrue("Default rerank payload must send plain text strings for SiliconFlow/vLLM/TEI/Cohere compatibility",
                        docsNode.get(i).isTextual());
            }
            Assert.assertEquals("doc-a", docsNode.get(0).asText());

            Assert.assertEquals("Must strictly enforce topN=2 when appendRemainingHits=false", 2, hits.size());
            Assert.assertEquals("b", hits.get(0).getId());
            Assert.assertEquals("c", hits.get(1).getId());
        } finally {
            server.shutdown();
        }
    }

    @Test
    public void shouldSupportOptInStructuredDocumentsAndEnforceTopNWhenServiceIgnoresIt() throws Exception {
        final java.util.concurrent.atomic.AtomicReference<RerankRequest> captured =
                new java.util.concurrent.atomic.AtomicReference<RerankRequest>();
        ModelReranker structured = new ModelReranker(new IRerankService() {
            @Override
            public RerankResponse rerank(String baseUrl, String apiKey, RerankRequest request) {
                return rerank(request);
            }

            @Override
            public RerankResponse rerank(RerankRequest request) {
                captured.set(request);
                // Intentionally ignore topN and return all 3 unsorted results
                return RerankResponse.builder()
                        .results(Arrays.asList(
                                RerankResult.builder().index(0).relevanceScore(0.2f).build(),
                                RerankResult.builder().index(2).relevanceScore(0.9f).build(),
                                RerankResult.builder().index(1).relevanceScore(0.7f).build()
                        ))
                        .build();
            }
        }, "custom-rerank", 2, null, false, false, false, true);

        List<RagHit> hits = structured.rerank("q", Arrays.asList(
                RagHit.builder().id("h0").content("c0").sectionTitle("T0").build(),
                RagHit.builder().id("h1").content("c1").sectionTitle("T1").build(),
                RagHit.builder().id("h2").content("c2").sectionTitle("T2").build()
        ));
        Assert.assertEquals("h0", captured.get().getDocuments().get(0).getId());
        Assert.assertEquals("T0", captured.get().getDocuments().get(0).getTitle());
        Assert.assertEquals(2, hits.size());
        Assert.assertEquals("h2", hits.get(0).getId());
        Assert.assertEquals("h1", hits.get(1).getId());
    }
}
