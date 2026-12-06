package io.github.lnyocly.ai4j.flowgram.springboot.node;

import io.github.lnyocly.ai4j.RagAutoConfiguration;
import io.github.lnyocly.ai4j.agent.flowgram.FlowGramNodeExecutionContext;
import io.github.lnyocly.ai4j.agent.flowgram.FlowGramNodeExecutionResult;
import io.github.lnyocly.ai4j.agent.flowgram.model.FlowGramNodeSchema;
import io.github.lnyocly.ai4j.flowgram.springboot.autoconfigure.FlowGramAutoConfiguration;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.DefaultRagContextAssembler;
import io.github.lnyocly.ai4j.rag.NoopReranker;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.RagTrace;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import io.github.lnyocly.ai4j.service.IAudioService;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IImageService;
import io.github.lnyocly.ai4j.service.IRealtimeService;
import io.github.lnyocly.ai4j.service.IResponsesService;
import io.github.lnyocly.ai4j.service.factory.AiServiceRegistration;
import io.github.lnyocly.ai4j.service.factory.AiServiceRegistry;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorStoreCapabilities;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class FlowGramKnowledgeRetrieveNodeExecutorTest {

    @Test
    public void shouldProduceStructuredKnowledgeOutputs() throws Exception {
        FlowGramKnowledgeRetrieveNodeExecutor executor = new FlowGramKnowledgeRetrieveNodeExecutor(
                new FakeRegistry(),
                new FakeVectorStore(),
                new NoopReranker(),
                new DefaultRagContextAssembler()
        );

        FlowGramNodeExecutionResult result = executor.execute(FlowGramNodeExecutionContext.builder()
                .taskId("task-knowledge")
                .node(node("knowledge_0", "KNOWLEDGE", Collections.<String, Object>emptyMap()))
                .inputs(mapOf(
                        "serviceId", "main",
                        "embeddingModel", "text-embedding-3-small",
                        "namespace", "tenant_docs",
                        "query", "vacation policy",
                        "topK", 3,
                        "filter", "{\"tenant\":\"acme\"}"
                ))
                .taskInputs(Collections.<String, Object>emptyMap())
                .nodeOutputs(Collections.<String, Object>emptyMap())
                .locals(Collections.<String, Object>emptyMap())
                .build());

        Assert.assertEquals(1, result.getOutputs().get("count"));
        Assert.assertTrue(String.valueOf(result.getOutputs().get("context")).contains("[S1]"));
        Assert.assertTrue(result.getOutputs().containsKey("matches"));
        Assert.assertTrue(result.getOutputs().containsKey("hits"));
        Assert.assertTrue(result.getOutputs().containsKey("citations"));
        Assert.assertTrue(result.getOutputs().containsKey("sources"));
        Assert.assertTrue(result.getOutputs().containsKey("trace"));
        Assert.assertTrue(result.getOutputs().containsKey("retrievedHits"));
        Assert.assertTrue(result.getOutputs().containsKey("rerankedHits"));

        List<Map<String, Object>> hits = (List<Map<String, Object>>) result.getOutputs().get("hits");
        Assert.assertEquals(1, hits.size());
        Assert.assertEquals(1, ((Number) hits.get(0).get("rank")).intValue());
        Assert.assertEquals("dense", String.valueOf(hits.get(0).get("retrieverSource")));
        Assert.assertEquals(0.91d, ((Number) hits.get(0).get("retrievalScore")).doubleValue(), 0.0001d);
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT.name(), result.getOutputs().get("confidenceStatus"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void shouldPreferInjectedRagServicePreserveFullCitationMetadataAndConfidenceStatus() throws Exception {
        final RagQuery[] capturedQuery = new RagQuery[1];
        RagService ragService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                capturedQuery[0] = query;
                RagBoundingBox box = RagBoundingBox.fromNormalized1000(4, 100, 200, 500, 400);
                RagMediaRef media = RagMediaRef.builder()
                        .assetId("img-42")
                        .kind("image")
                        .url("/api/rag/assets/img-42")
                        .caption("Refund flow diagram")
                        .pageNumber(Integer.valueOf(4))
                        .build();
                RagCitation citation = RagCitation.builder()
                        .citationId("S1")
                        .documentId("doc-refund")
                        .chunkId("chunk-9")
                        .sourceName("refund-policy.pdf")
                        .sourcePath("/kb/refund-policy.pdf")
                        .sourceUri("https://kb.example.com/refund")
                        .previewUrl("/preview/doc-refund?page=4")
                        .pageNumber(Integer.valueOf(4))
                        .pageEnd(Integer.valueOf(5))
                        .sectionTitle("Refund Window")
                        .sectionPath(Arrays.asList("Billing", "Refund Window"))
                        .charStart(Integer.valueOf(120))
                        .charEnd(Integer.valueOf(280))
                        .score(Float.valueOf(0.94f))
                        .entityLabel("Enterprise Plan")
                        .version("2.1")
                        .knowledgeLayer("OFFICIAL_DOC")
                        .snippet("Refunds are issued within 30 days.")
                        .bboxes(Collections.singletonList(box))
                        .mediaRefs(Collections.singletonList(media))
                        .build();
                return RagResult.builder()
                        .query(query.getQuery())
                        .context("[S1] Refunds are issued within 30 days.")
                        .hits(Collections.singletonList(RagHit.builder()
                                .id("chunk-9")
                                .documentId("doc-refund")
                                .score(Float.valueOf(0.94f))
                                .rank(Integer.valueOf(1))
                                .retrieverSource("hybrid")
                                .content("Refunds are issued within 30 days.")
                                .build()))
                        .citations(Collections.singletonList(citation))
                        .mediaRefs(Collections.singletonList(media))
                        .confidenceStatus(RagConfidenceStatus.AMBIGUOUS_ENTITIES)
                        .candidateEntities(Arrays.asList("Enterprise Plan", "Starter Plan"))
                        .trace(RagTrace.builder()
                                .retrievedHits(Collections.<RagHit>emptyList())
                                .rerankedHits(Collections.<RagHit>emptyList())
                                .totalDurationMs(23L)
                                .build())
                        .build();
            }
        };

        FlowGramKnowledgeRetrieveNodeExecutor executor = new FlowGramKnowledgeRetrieveNodeExecutor(ragService);
        FlowGramNodeExecutionResult result = executor.execute(FlowGramNodeExecutionContext.builder()
                .taskId("task-rag-service")
                .node(node("knowledge_rag", "KNOWLEDGE", Collections.<String, Object>emptyMap()))
                .inputs(mapOf(
                        "dataset", "enterprise_kb",
                        "query", "refund policy",
                        "retrievalMode", "hybrid",
                        "topK", 5,
                        "filter", "{\"tenant\":\"acme\"}"
                ))
                .taskInputs(Collections.<String, Object>emptyMap())
                .nodeOutputs(Collections.<String, Object>emptyMap())
                .locals(Collections.<String, Object>emptyMap())
                .build());

        Assert.assertEquals("enterprise_kb", capturedQuery[0].getDataset());
        Assert.assertEquals("acme", capturedQuery[0].getFilter().get("tenant"));
        Assert.assertEquals("AMBIGUOUS_ENTITIES", result.getOutputs().get("confidenceStatus"));
        Assert.assertEquals(Arrays.asList("Enterprise Plan", "Starter Plan"), result.getOutputs().get("candidateEntities"));
        Assert.assertEquals("hybrid", result.getOutputs().get("retrievalMode"));

        List<Map<String, Object>> citations = (List<Map<String, Object>>) result.getOutputs().get("citations");
        Assert.assertEquals(1, citations.size());
        Map<String, Object> c = citations.get(0);
        Assert.assertEquals("S1", c.get("citationId"));
        Assert.assertEquals("doc-refund", c.get("documentId"));
        Assert.assertEquals("chunk-9", c.get("chunkId"));
        Assert.assertEquals("refund-policy.pdf", c.get("sourceName"));
        Assert.assertEquals("/kb/refund-policy.pdf", c.get("sourcePath"));
        Assert.assertEquals("/preview/doc-refund?page=4", c.get("previewUrl"));
        Assert.assertEquals(Integer.valueOf(4), c.get("pageNumber"));
        Assert.assertEquals(Integer.valueOf(5), c.get("pageEnd"));
        Assert.assertEquals("Refund Window", c.get("sectionTitle"));
        Assert.assertEquals(Arrays.asList("Billing", "Refund Window"), c.get("sectionPath"));
        Assert.assertEquals(Integer.valueOf(120), c.get("charStart"));
        Assert.assertEquals(Integer.valueOf(280), c.get("charEnd"));
        Assert.assertEquals(0.94d, ((Number) c.get("score")).doubleValue(), 0.0001d);
        Assert.assertEquals("Enterprise Plan", c.get("entityLabel"));
        Assert.assertEquals("2.1", c.get("version"));
        Assert.assertEquals("OFFICIAL_DOC", c.get("knowledgeLayer"));
        Assert.assertNotNull(c.get("bboxes"));
        Assert.assertNotNull(c.get("mediaRefs"));
    }

    @Test
    public void malformedJsonFilterMustFailClosedWithoutExecutingUnfilteredSearch() throws Exception {
        final boolean[] searchInvoked = new boolean[]{false};
        RagService guardService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                searchInvoked[0] = true;
                return RagResult.builder().query(query.getQuery()).context("leaked").build();
            }
        };
        FlowGramKnowledgeRetrieveNodeExecutor executor = new FlowGramKnowledgeRetrieveNodeExecutor(guardService);

        for (Object badFilter : Arrays.<Object>asList("{broken-json", "[1,2,3]", Integer.valueOf(42))) {
            try {
                executor.execute(FlowGramNodeExecutionContext.builder()
                        .taskId("task-bad-filter")
                        .node(node("knowledge_bad", "KNOWLEDGE", Collections.<String, Object>emptyMap()))
                        .inputs(mapOf(
                                "dataset", "enterprise_kb",
                                "query", "secret",
                                "filter", badFilter
                        ))
                        .taskInputs(Collections.<String, Object>emptyMap())
                        .nodeOutputs(Collections.<String, Object>emptyMap())
                        .locals(Collections.<String, Object>emptyMap())
                        .build());
                Assert.fail("Malformed filter must fail closed: " + badFilter);
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().toLowerCase().contains("filter"));
            }
        }
        Assert.assertFalse("Search must NEVER be invoked when filter is malformed", searchInvoked[0]);
    }

    @Test
    public void flowGramAutoConfigurationDeclaresAutoConfigureAfterRagAutoConfiguration() {
        AutoConfigureAfter annotation = FlowGramAutoConfiguration.class.getAnnotation(AutoConfigureAfter.class);
        Assert.assertNotNull(annotation);
        List<Class<?>> afterClasses = Arrays.asList(annotation.value());
        Assert.assertTrue("FlowGramAutoConfiguration must run after RagAutoConfiguration",
                afterClasses.contains(RagAutoConfiguration.class));
    }

    private static FlowGramNodeSchema node(String id, String type, Map<String, Object> data) {
        return FlowGramNodeSchema.builder()
                .id(id)
                .type(type)
                .name(id)
                .data(data)
                .build();
    }

    private static Map<String, Object> mapOf(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private static class FakeRegistry implements AiServiceRegistry {
        @Override
        public AiServiceRegistration find(String id) {
            return null;
        }

        @Override
        public Set<String> ids() {
            return Collections.singleton("main");
        }

        @Override
        public IEmbeddingService getEmbeddingService(String id) {
            return new IEmbeddingService() {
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
                                    .embedding(Arrays.asList(0.1f, 0.2f))
                                    .object("embedding")
                                    .build()))
                            .build();
                }
            };
        }

        @Override
        public IChatService getChatService(String id) {
            return null;
        }

        @Override
        public IAudioService getAudioService(String id) {
            return null;
        }

        @Override
        public IRealtimeService getRealtimeService(String id) {
            return null;
        }

        @Override
        public IImageService getImageService(String id) {
            return null;
        }

        @Override
        public IResponsesService getResponsesService(String id) {
            return null;
        }
    }

    private static class FakeVectorStore implements VectorStore {
        @Override
        public int upsert(VectorUpsertRequest request) {
            return 0;
        }

        @Override
        public List<VectorSearchResult> search(VectorSearchRequest request) {
            return Collections.singletonList(VectorSearchResult.builder()
                    .id("chunk-1")
                    .score(0.91f)
                    .content("Employees receive 15 days of annual leave.")
                    .metadata(mapOf(
                            "sourceName", "employee-handbook.pdf",
                            "sourcePath", "/docs/employee-handbook.pdf",
                            "pageNumber", "6",
                            "sectionTitle", "Vacation Policy"
                    ))
                    .build());
        }

        @Override
        public boolean delete(VectorDeleteRequest request) {
            return false;
        }

        @Override
        public VectorStoreCapabilities capabilities() {
            return VectorStoreCapabilities.builder().dataset(true).metadataFilter(true).build();
        }
    }
}
