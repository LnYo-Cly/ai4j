package io.github.lnyocly.ai4j.rag;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.client.ModelCall;
import io.github.lnyocly.ai4j.client.ModelClient;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.extension.tool.ExtensionToolCall;
import io.github.lnyocly.ai4j.extension.tool.ExtensionToolExecutor;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.model.Message;
import io.github.lnyocly.ai4j.model.ModelEventListener;
import io.github.lnyocly.ai4j.model.ModelItem;
import io.github.lnyocly.ai4j.model.ModelRequest;
import io.github.lnyocly.ai4j.model.ModelResult;
import io.github.lnyocly.ai4j.model.Protocol;
import io.github.lnyocly.ai4j.protocol.Capabilities;
import io.github.lnyocly.ai4j.protocol.Capability;
import io.github.lnyocly.ai4j.protocol.Endpoint;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.chat.enums.ChatMessageType;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.multihop.ChatMultiHopBridgePlanner;
import io.github.lnyocly.ai4j.rag.multihop.ModelClientMultiHopBridgePlanner;
import io.github.lnyocly.ai4j.rag.multihop.MultiHopBridgePlanner;
import io.github.lnyocly.ai4j.rag.multihop.MultiHopDecision;
import io.github.lnyocly.ai4j.rag.multihop.MultiHopPlanRequest;
import io.github.lnyocly.ai4j.rag.multihop.MultiHopRagService;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskRequest;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskResponse;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.rag.pipeline.RagStreamListener;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.vector.store.memory.InMemoryVectorStore;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class MultiHopRagServiceTest {

    @Test
    public void testCrossDocumentTwoHopBridgeRetrievalAndUnifiedCitations() throws Exception {
        final AtomicInteger searchCalls = new AtomicInteger(0);
        final List<RagQuery> observedQueries = new CopyOnWriteArrayList<RagQuery>();

        RagService baseService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                searchCalls.incrementAndGet();
                observedQueries.add(query);
                String q = query.getQuery() == null ? "" : query.getQuery();
                List<RagHit> hits = new ArrayList<RagHit>();
                if (q.contains("Sentinel")) {
                    hits.add(RagHit.builder()
                            .id("docB-c1")
                            .documentId("doc-ops-manual")
                            .sourceName("ops-manual.md")
                            .sectionTitle("Circuit Breaker Defaults")
                            .score(0.93f)
                            .content("Sentinel default error ratio circuit breaker threshold is 50% with 10s recovery window.")
                            .entityKeys(Collections.singletonList("Sentinel"))
                            .build());
                } else {
                    hits.add(RagHit.builder()
                            .id("docA-c1")
                            .documentId("doc-order-arch")
                            .sourceName("order-architecture.md")
                            .sectionTitle("Rate Limiting")
                            .score(0.88f)
                            .content("OrderService uses Sentinel as its default rate-limiting and circuit-breaking component.")
                            .entityKeys(Arrays.asList("OrderService", "Sentinel"))
                            .build());
                }
                RagContext ctx = new DefaultRagContextAssembler().assemble(query, hits);
                return RagResult.builder()
                        .query(q)
                        .hits(hits)
                        .context(ctx.getText())
                        .citations(ctx.getCitations())
                        .sources(ctx.getCitations())
                        .trace(RagTrace.builder().retrievedHits(hits).rerankedHits(hits).build())
                        .build();
            }
        };

        MultiHopBridgePlanner planner = new MultiHopBridgePlanner() {
            @Override
            public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
                if (request.getCurrentHop() == 1) {
                    return MultiHopDecision.continueWith(
                            Collections.singletonList("Sentinel default circuit breaker threshold"),
                            Collections.singletonList("Sentinel"),
                            "Need Sentinel threshold from ops manual");
                }
                return MultiHopDecision.sufficient("Both OrderService component and Sentinel threshold retrieved");
            }
        };

        MultiHopRagService multiHop = MultiHopRagService.builder()
                .delegate(baseService)
                .bridgePlanner(planner)
                .maxHops(3)
                .build();

        RagResult result = multiHop.search(RagQuery.builder()
                .query("What is the default circuit breaker threshold for OrderService's rate limiter?")
                .topK(5)
                .finalTopK(4)
                .build());

        Assert.assertEquals(2, searchCalls.get());
        Assert.assertEquals(2, result.getHits().size());
        Assert.assertEquals(2, result.getCitations().size());
        Assert.assertEquals("S1", result.getCitations().get(0).getCitationId());
        Assert.assertEquals("S2", result.getCitations().get(1).getCitationId());
        Assert.assertTrue(result.getContext().contains("Sentinel default error ratio"));
        Assert.assertTrue(result.getContext().contains("OrderService uses Sentinel"));

        // Verify bridge entity propagated to Hop 2 query
        Assert.assertEquals(Collections.singletonList("Sentinel"), observedQueries.get(1).getEntityHints());

        // Verify hop trace diagnostics
        Assert.assertNotNull(result.getTrace());
        Assert.assertEquals(2, result.getTrace().getHops().size());
        RagHopTrace hop1 = result.getTrace().getHops().get(0);
        RagHopTrace hop2 = result.getTrace().getHops().get(1);
        Assert.assertEquals(1, hop1.getHop());
        Assert.assertFalse(hop1.isSufficient());
        Assert.assertEquals(Collections.singletonList("doc-order-arch"), hop1.getDocumentIds());
        Assert.assertEquals(Collections.singletonList("Sentinel"), hop1.getBridgeEntities());
        Assert.assertEquals(2, hop2.getHop());
        Assert.assertTrue(hop2.isSufficient());
        Assert.assertEquals(Collections.singletonList("doc-ops-manual"), hop2.getDocumentIds());
        Assert.assertEquals(1, hop2.getNewHitCount());
    }

    @Test
    public void testCragEarlyStopAvoidsExtraHops() throws Exception {
        final AtomicInteger searchCalls = new AtomicInteger(0);
        final AtomicInteger gateCalls = new AtomicInteger(0);

        RagService baseService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                searchCalls.incrementAndGet();
                RagHit hit = RagHit.builder()
                        .id("c1")
                        .documentId("doc-1")
                        .score(0.95f)
                        .content("The timeout is 30 seconds.")
                        .build();
                return RagResult.builder()
                        .query(query.getQuery())
                        .hits(Collections.singletonList(hit))
                        .context("[S1] The timeout is 30 seconds.")
                        .trace(RagTrace.builder().retrievedHits(Collections.singletonList(hit)).build())
                        .build();
            }
        };

        MultiHopBridgePlanner planner = new MultiHopBridgePlanner() {
            @Override
            public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
                gateCalls.incrementAndGet();
                return MultiHopDecision.sufficient("Already answered in hop 1");
            }
        };

        MultiHopRagService multiHop = MultiHopRagService.builder()
                .delegate(baseService)
                .bridgePlanner(planner)
                .maxHops(3)
                .build();

        RagResult result = multiHop.search(RagQuery.builder().query("What is the timeout?").build());
        Assert.assertEquals(1, searchCalls.get());
        Assert.assertEquals(1, gateCalls.get());
        Assert.assertEquals(1, result.getTrace().getHops().size());
        Assert.assertTrue(result.getTrace().getHops().get(0).isSufficient());
        Assert.assertEquals("Already answered in hop 1", result.getTrace().getHops().get(0).getRationale());
    }

    @Test
    public void testLoopBreakerStopsWhenFollowUpYieldsNoNewHitsAndPerQuerySingleHopBypass() throws Exception {
        final AtomicInteger searchCalls = new AtomicInteger(0);
        final AtomicInteger gateCalls = new AtomicInteger(0);

        RagService baseService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                searchCalls.incrementAndGet();
                RagHit sameHit = RagHit.builder()
                        .id("same-chunk")
                        .documentId("doc-a")
                        .score(0.75f)
                        .content("Repeated content")
                        .build();
                return RagResult.builder()
                        .query(query.getQuery())
                        .hits(Collections.singletonList(sameHit))
                        .context("[S1] Repeated content")
                        .trace(RagTrace.builder().retrievedHits(Collections.singletonList(sameHit)).build())
                        .build();
            }
        };

        MultiHopBridgePlanner alwaysContinue = new MultiHopBridgePlanner() {
            @Override
            public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
                gateCalls.incrementAndGet();
                return MultiHopDecision.continueWith(
                        Collections.singletonList("follow up hop " + (request.getCurrentHop() + 1)),
                        Collections.<String>emptyList(),
                        "needs more");
            }
        };

        MultiHopRagService multiHop = MultiHopRagService.builder()
                .delegate(baseService)
                .bridgePlanner(alwaysContinue)
                .maxHops(4)
                .stopWhenNoNewHits(true)
                .build();

        // Loop breaker stops after hop 2 contributes 0 net-new hits
        RagResult loopBroken = multiHop.search(RagQuery.builder().query("initial query").build());
        Assert.assertEquals(2, searchCalls.get());
        Assert.assertEquals(1, gateCalls.get());
        Assert.assertEquals(2, loopBroken.getTrace().getHops().size());
        Assert.assertEquals("no_new_evidence", loopBroken.getTrace().getHops().get(1).getRationale());

        // Per-query maxHops=1 bypasses planner completely
        searchCalls.set(0);
        gateCalls.set(0);
        multiHop.search(RagQuery.builder().query("single hop only").maxHops(1).build());
        Assert.assertEquals(1, searchCalls.get());
        Assert.assertEquals(0, gateCalls.get());
    }

    @Test
    public void testCalibratedConfidenceNoFabricatedRerankAndSingleRerankOnSingleHopAndEarlyStop() throws Exception {
        // 1. Hybrid RRF hit (fusionScore=0.016, retrievalScore=0.88) + NoopReranker + minRerankScore=0.70
        //    must return SUFFICIENT, keep hits, and keep rerankScore == null.
        RagService hybridRrfDelegate = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                RagHit hit = RagHit.builder()
                        .id("c-rrf")
                        .documentId("doc-rrf")
                        .content("Calibrated dense hybrid hit")
                        .score(Float.valueOf(0.0164f))
                        .fusionScore(Float.valueOf(0.0164f))
                        .retrievalScore(Float.valueOf(0.88f))
                        .retrieverSource("hybrid")
                        .build();
                return RagResult.builder()
                        .query(query.getQuery())
                        .hits(Collections.singletonList(hit))
                        .context("[S1] Calibrated dense hybrid hit")
                        .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                        .trace(RagTrace.builder().retrievedHits(Collections.singletonList(hit)).build())
                        .build();
            }
        };
        MultiHopBridgePlanner twoHopPlanner = new MultiHopBridgePlanner() {
            @Override
            public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
                if (request.getCurrentHop() == 1) {
                    return MultiHopDecision.continueWith(
                            Collections.singletonList("second hop query"),
                            Collections.singletonList("EntityX"),
                            "expand");
                }
                return MultiHopDecision.sufficient("done");
            }
        };
        MultiHopRagService noopRerankMultiHop = MultiHopRagService.builder()
                .delegate(hybridRrfDelegate)
                .bridgePlanner(twoHopPlanner)
                .reranker(new NoopReranker())
                .maxHops(2)
                .stopWhenNoNewHits(false)
                .build();
        RagResult rrfResult = noopRerankMultiHop.search(RagQuery.builder()
                .query("calibrated multi-hop")
                .minRerankScore(Float.valueOf(0.70f))
                .confidenceThreshold(Float.valueOf(0.50f))
                .build());
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, rrfResult.getConfidenceStatus());
        Assert.assertEquals(1, rrfResult.getHits().size());
        Assert.assertNull("NoopReranker must not fabricate rerankScore", rrfResult.getHits().get(0).getRerankScore());

        // 2. Fallback reranker (returns hits unchanged without real rerank scores) must neither fabricate
        //    rerankScore nor let minRerankScore wipe all hits.
        Reranker fallbackReranker = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                return hits;
            }
        };
        MultiHopRagService fallbackMultiHop = MultiHopRagService.builder()
                .delegate(hybridRrfDelegate)
                .bridgePlanner(twoHopPlanner)
                .reranker(fallbackReranker)
                .maxHops(2)
                .stopWhenNoNewHits(false)
                .build();
        RagResult fallbackRes = fallbackMultiHop.search(RagQuery.builder()
                .query("fallback multi-hop")
                .minRerankScore(Float.valueOf(0.70f))
                .confidenceThreshold(Float.valueOf(0.50f))
                .build());
        Assert.assertEquals(RagConfidenceStatus.SUFFICIENT, fallbackRes.getConfidenceStatus());
        Assert.assertEquals(1, fallbackRes.getHits().size());
        Assert.assertNull("Fallback reranker must not fabricate rerankScore", fallbackRes.getHits().get(0).getRerankScore());

        // 3. Single-hop (maxHops=1) and CRAG early-stop with delegate using NoopReranker and outer real Reranker:
        //    reranker MUST run exactly once (never 0 times, never twice).
        final AtomicInteger rerankCalls = new AtomicInteger(0);
        Reranker countingReranker = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                rerankCalls.incrementAndGet();
                List<RagHit> out = new ArrayList<RagHit>(hits.size());
                for (RagHit hit : hits) {
                    RagHit copy = RagHitSupport.copy(hit);
                    copy.setScore(Float.valueOf(0.91f));
                    copy.setRerankScore(Float.valueOf(0.91f));
                    out.add(copy);
                }
                return out;
            }
        };
        MultiHopBridgePlanner earlyStopPlanner = new MultiHopBridgePlanner() {
            @Override
            public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
                return MultiHopDecision.sufficient("hop 1 enough");
            }
        };
        DefaultRagService delegateNoRerank = new DefaultRagService(
                new Retriever() {
                    @Override
                    public List<RagHit> retrieve(RagQuery query) {
                        return Collections.singletonList(RagHit.builder()
                                .id("c-1")
                                .documentId("doc-1")
                                .content("Reset takes 10 seconds.")
                                .score(Float.valueOf(0.82f))
                                .retrievalScore(Float.valueOf(0.82f))
                                .retrieverSource("dense")
                                .build());
                    }
                },
                new NoopReranker(),
                new DefaultRagContextAssembler());
        MultiHopRagService singleRerankService = MultiHopRagService.builder()
                .delegate(delegateNoRerank)
                .bridgePlanner(earlyStopPlanner)
                .reranker(countingReranker)
                .maxHops(3)
                .build();

        // 3a) maxHops=1 path
        RagResult singleHopRes = singleRerankService.search(RagQuery.builder()
                .query("single hop rerank")
                .maxHops(Integer.valueOf(1))
                .build());
        Assert.assertEquals("Single-hop must invoke reranker exactly once", 1, rerankCalls.get());
        Assert.assertEquals(0.91f, singleHopRes.getHits().get(0).getRerankScore().floatValue(), 0.0001f);

        // 3b) CRAG early-stop path
        rerankCalls.set(0);
        RagResult earlyStopRes = singleRerankService.search(RagQuery.builder()
                .query("early stop rerank")
                .build());
        Assert.assertEquals("CRAG early-stop must invoke reranker exactly once", 1, rerankCalls.get());
        Assert.assertEquals(0.91f, earlyStopRes.getHits().get(0).getRerankScore().floatValue(), 0.0001f);

        // 3c) Multi-hop (2 hops) path
        rerankCalls.set(0);
        MultiHopRagService twoHopSingleRerank = MultiHopRagService.builder()
                .delegate(delegateNoRerank)
                .bridgePlanner(twoHopPlanner)
                .reranker(countingReranker)
                .maxHops(2)
                .stopWhenNoNewHits(false)
                .build();
        twoHopSingleRerank.search(RagQuery.builder().query("two hop rerank").build());
        Assert.assertEquals("Multi-hop must invoke reranker exactly once at final merge", 1, rerankCalls.get());
    }

    @Test
    public void testUnifiedRerankPreservesCandidatesBeyondFinalTopKAndDetectsAmbiguousEntities() throws Exception {
        // Retriever returns 6 candidates (c-1..c-6) in descending retrieval order; c-4 will receive the highest rerankScore.
        Retriever sixHitRetriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                int limit = query.getTopK() == null ? 6 : Math.min(6, query.getTopK().intValue());
                List<RagHit> hits = new ArrayList<RagHit>(limit);
                for (int i = 1; i <= limit; i++) {
                    hits.add(RagHit.builder()
                            .id("c-" + i)
                            .documentId("doc-" + i)
                            .content("Candidate content #" + i)
                            .score(Float.valueOf(0.90f - i * 0.05f))
                            .retrievalScore(Float.valueOf(0.90f - i * 0.05f))
                            .retrieverSource("dense")
                            .build());
                }
                return hits;
            }
        };
        Reranker promoteCandidate4 = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                List<RagHit> scored = new ArrayList<RagHit>(hits.size());
                for (RagHit hit : hits) {
                    RagHit copy = RagHitSupport.copy(hit);
                    float rs = "c-4".equals(hit.getId()) ? 0.98f : ("c-5".equals(hit.getId()) ? 0.85f : 0.40f);
                    copy.setScore(Float.valueOf(rs));
                    copy.setRerankScore(Float.valueOf(rs));
                    scored.add(copy);
                }
                Collections.sort(scored, new java.util.Comparator<RagHit>() {
                    @Override
                    public int compare(RagHit a, RagHit b) {
                        return Float.compare(b.getRerankScore().floatValue(), a.getRerankScore().floatValue());
                    }
                });
                return scored;
            }
        };
        DefaultRagService noRerankDelegate = new DefaultRagService(
                sixHitRetriever, new NoopReranker(), new DefaultRagContextAssembler());
        MultiHopBridgePlanner earlyStopPlanner = new MultiHopBridgePlanner() {
            @Override
            public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
                return MultiHopDecision.sufficient("hop 1 sufficient");
            }
        };
        MultiHopBridgePlanner twoHopPlanner = new MultiHopBridgePlanner() {
            @Override
            public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
                if (request.getCurrentHop() == 1) {
                    return MultiHopDecision.continueWith(
                            Collections.singletonList("follow up query"),
                            Collections.<String>emptyList(),
                            "expand");
                }
                return MultiHopDecision.sufficient("done");
            }
        };

        // 1. Single-hop (maxHops=1) with includeTrace=false: topK=8, finalTopK=2 -> c-4 must survive and rank #1
        MultiHopRagService earlyStopSvc = MultiHopRagService.builder()
                .delegate(noRerankDelegate)
                .bridgePlanner(earlyStopPlanner)
                .reranker(promoteCandidate4)
                .maxHops(3)
                .build();
        RagResult singleHopNoTrace = earlyStopSvc.search(RagQuery.builder()
                .query("rank candidate four")
                .topK(Integer.valueOf(8))
                .finalTopK(Integer.valueOf(2))
                .maxHops(Integer.valueOf(1))
                .includeTrace(false)
                .build());
        Assert.assertEquals(2, singleHopNoTrace.getHits().size());
        Assert.assertEquals("Single-hop must not truncate to finalTopK before reranking",
                "c-4", singleHopNoTrace.getHits().get(0).getId());
        Assert.assertEquals(0.98f, singleHopNoTrace.getHits().get(0).getRerankScore().floatValue(), 0.0001f);

        // 2. CRAG early-stop with includeTrace=false: topK=8, finalTopK=2 -> c-4 must survive and rank #1
        RagResult earlyStopNoTrace = earlyStopSvc.search(RagQuery.builder()
                .query("rank candidate four")
                .topK(Integer.valueOf(8))
                .finalTopK(Integer.valueOf(2))
                .includeTrace(false)
                .build());
        Assert.assertEquals(2, earlyStopNoTrace.getHits().size());
        Assert.assertEquals("CRAG early-stop must not truncate to finalTopK before reranking",
                "c-4", earlyStopNoTrace.getHits().get(0).getId());

        // 3. Multi-hop (2 hops): topK=8, finalTopK=2 -> c-4 must survive hop merge and rank #1
        MultiHopRagService multiHopSvc = MultiHopRagService.builder()
                .delegate(noRerankDelegate)
                .bridgePlanner(twoHopPlanner)
                .reranker(promoteCandidate4)
                .maxHops(2)
                .stopWhenNoNewHits(false)
                .build();
        RagResult multiHopRes = multiHopSvc.search(RagQuery.builder()
                .query("rank candidate four")
                .topK(Integer.valueOf(8))
                .finalTopK(Integer.valueOf(2))
                .build());
        Assert.assertEquals(2, multiHopRes.getHits().size());
        Assert.assertEquals("Multi-hop must not truncate candidates to finalTopK before unified reranking",
                "c-4", multiHopRes.getHits().get(0).getId());

        // 4. N-01(1): Single-hop / early-stop with real reranker emits AMBIGUOUS_ENTITIES for competing entities
        Retriever ambiguousEntityRetriever = new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) {
                return Arrays.asList(
                        RagHit.builder().id("e-1").documentId("d1").entityLabel("XR-3000").content("XR-3000 80W")
                                .score(0.85f).retrievalScore(0.85f).retrieverSource("dense").build(),
                        RagHit.builder().id("e-2").documentId("d2").entityLabel("XR-3000 Pro").content("XR-3000 Pro 120W")
                                .score(0.84f).retrievalScore(0.84f).retrieverSource("dense").build()
                );
            }
        };
        Reranker closeEntityReranker = new Reranker() {
            @Override
            public List<RagHit> rerank(String query, List<RagHit> hits) {
                List<RagHit> out = new ArrayList<RagHit>(hits.size());
                float score = 0.88f;
                for (RagHit hit : hits) {
                    RagHit copy = RagHitSupport.copy(hit);
                    copy.setScore(Float.valueOf(score));
                    copy.setRerankScore(Float.valueOf(score));
                    out.add(copy);
                    score -= 0.02f;
                }
                return out;
            }
        };
        MultiHopRagService ambiguousMultiHop = MultiHopRagService.builder()
                .delegate(new DefaultRagService(ambiguousEntityRetriever, new NoopReranker(), new DefaultRagContextAssembler()))
                .bridgePlanner(earlyStopPlanner)
                .reranker(closeEntityReranker)
                .maxHops(3)
                .build();
        RagResult ambiguousRes = ambiguousMultiHop.search(RagQuery.builder()
                .query("rated power")
                .confidenceThreshold(Float.valueOf(0.50f))
                .build());
        Assert.assertEquals(RagConfidenceStatus.AMBIGUOUS_ENTITIES, ambiguousRes.getConfidenceStatus());
        Assert.assertEquals(Arrays.asList("XR-3000", "XR-3000 Pro"), ambiguousRes.getCandidateEntities());
    }

    @Test
    public void testChatAndModelClientBridgePlannersParseJsonAndDeduplicateQueries() throws Exception {
        // 1. ChatMultiHopBridgePlanner with markdown-fenced JSON and duplicate query
        IChatService mockChat = new StubChatService(
                "```json\n{\"sufficient\": false, \"bridgeEntities\": [\"Sentinel\", \"sentinel\"], "
                        + "\"followUpQueries\": [\"Original Q\", \"Sentinel threshold\", \"Sentinel threshold\"], "
                        + "\"rationale\": \"Missing Sentinel details\"}\n```");
        ChatMultiHopBridgePlanner chatPlanner = ChatMultiHopBridgePlanner.builder()
                .chatService(mockChat)
                .model("gpt-4o-mini")
                .build();

        MultiHopDecision decision = chatPlanner.planNextHop(MultiHopPlanRequest.builder()
                .originalQuery("Original Q")
                .currentHop(1)
                .maxHops(3)
                .maxFollowUpQueries(3)
                .executedQueries(Collections.singletonList("Original Q"))
                .build());

        Assert.assertFalse(decision.isSufficient());
        Assert.assertEquals(Collections.singletonList("Sentinel"), decision.getBridgeEntities());
        Assert.assertEquals(Collections.singletonList("Sentinel threshold"), decision.getFollowUpQueries());
        Assert.assertEquals("Missing Sentinel details", decision.getRationale());

        // 2. ModelClientMultiHopBridgePlanner fail-safe on unparseable output
        ModelClient badClient = new StubModelClient("not json at all");
        ModelClientMultiHopBridgePlanner modelPlanner = ModelClientMultiHopBridgePlanner.builder()
                .modelClient(badClient)
                .model("gpt-4o-mini")
                .build();
        MultiHopDecision fallback = modelPlanner.planNextHop(MultiHopPlanRequest.builder()
                .originalQuery("Original Q")
                .currentHop(1)
                .maxHops(3)
                .maxFollowUpQueries(2)
                .build());
        Assert.assertTrue(fallback.isSufficient());
        Assert.assertEquals("unparseable_planner_output", fallback.getRationale());
    }

    @Test
    public void testRagPipelineAskStreamEmitsHopStagesAndRagExtensionSupportsReadDocument() throws Exception {
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        chunkStore.save("kb", Arrays.asList(
                RagChunk.builder()
                        .chunkId("c-p1")
                        .documentId("doc-ops")
                        .pageNumber(1)
                        .sectionTitle("Circuit Breaker")
                        .content("Sentinel error threshold is 50%.")
                        .build(),
                RagChunk.builder()
                        .chunkId("c-p2")
                        .documentId("doc-ops")
                        .pageNumber(2)
                        .sectionTitle("Recovery")
                        .content("Recovery window is 10 seconds.")
                        .build()
        ));

        RagService baseService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                boolean isHop2 = query.getQuery().contains("Sentinel");
                RagHit hit = RagHit.builder()
                        .id(isHop2 ? "c-p1" : "c-arch")
                        .documentId(isHop2 ? "doc-ops" : "doc-arch")
                        .sourceName(isHop2 ? "ops.md" : "arch.md")
                        .score(isHop2 ? 0.92f : 0.85f)
                        .content(isHop2 ? "Sentinel error threshold is 50%." : "OrderService uses Sentinel.")
                        .build();
                RagContext ctx = new DefaultRagContextAssembler().assemble(query, Collections.singletonList(hit));
                return RagResult.builder()
                        .query(query.getQuery())
                        .hits(Collections.singletonList(hit))
                        .context(ctx.getText())
                        .citations(ctx.getCitations())
                        .sources(ctx.getCitations())
                        .trace(RagTrace.builder().retrievedHits(Collections.singletonList(hit)).build())
                        .build();
            }
        };

        MultiHopRagService multiHop = MultiHopRagService.builder()
                .delegate(baseService)
                .bridgePlanner(new MultiHopBridgePlanner() {
                    @Override
                    public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
                        if (request.getCurrentHop() == 1) {
                            return MultiHopDecision.continueWith(
                                    Collections.singletonList("Sentinel error threshold"),
                                    Collections.singletonList("Sentinel"),
                                    "bridge");
                        }
                        return MultiHopDecision.sufficient("complete");
                    }
                })
                .maxHops(3)
                .build();

        IChatService answerChat = new StubChatService("OrderService uses Sentinel [S2] with 50% threshold [S1].");
        RagPipeline pipeline = RagPipeline.builder()
                .ragService(multiHop)
                .chatService(answerChat)
                .defaultChatModel("test-model")
                .defaultDataset("kb")
                .documentChunkStore(chunkStore)
                .build();

        final List<String> finishedStages = new ArrayList<String>();
        final AtomicReference<RagAskResponse> completed = new AtomicReference<RagAskResponse>();
        pipeline.askStream(RagAskRequest.builder()
                .query("What threshold does OrderService use?")
                .maxHops(2)
                .build(), new RagStreamListener() {
            @Override
            public void onStage(String stage, long elapsedMs, int hitCount) {
                finishedStages.add(stage);
            }

            @Override
            public void onComplete(RagAskResponse response) {
                completed.set(response);
            }
        });

        Assert.assertNotNull(completed.get());
        Assert.assertTrue(finishedStages.contains("hop_1"));
        Assert.assertTrue(finishedStages.contains("hop_1_gate"));
        Assert.assertTrue(finishedStages.contains("hop_2"));
        Assert.assertTrue(finishedStages.contains("generation"));
        Assert.assertEquals(2, completed.get().getCitations().size());

        // Verify RagExtension registers both rag_search (with hops) and rag_read_document
        ExtensionRegistry registry = ExtensionRegistry.of(new RagExtension(pipeline, new InMemoryVectorStore()))
                .enable(RagExtension.EXTENSION_ID)
                .exposeTool(RagExtension.NAMESPACED_SEARCH_TOOL_NAME)
                .exposeTool(RagExtension.NAMESPACED_READ_DOCUMENT_TOOL_NAME);
        try {
            ExtensionToolExecutor searchExec = registry.snapshot().getToolExecutors()
                    .get(RagExtension.NAMESPACED_SEARCH_TOOL_NAME);
            Assert.assertNotNull(searchExec);
            String searchJson = searchExec.execute(new ExtensionToolCall(
                    RagExtension.NAMESPACED_SEARCH_TOOL_NAME,
                    "{\"query\":\"What threshold does OrderService use?\",\"maxHops\":2}"));
            JsonNode searchNode = JsonCodec.readTreeLenient(searchJson);
            Assert.assertEquals(2, searchNode.path("hops").size());

            ExtensionToolExecutor readExec = registry.snapshot().getToolExecutors()
                    .get(RagExtension.NAMESPACED_READ_DOCUMENT_TOOL_NAME);
            Assert.assertNotNull(readExec);
            String readJson = readExec.execute(new ExtensionToolCall(
                    RagExtension.NAMESPACED_READ_DOCUMENT_TOOL_NAME,
                    "{\"documentId\":\"doc-ops\",\"sectionTitle\":\"Recovery\"}"));
            JsonNode readNode = JsonCodec.readTreeLenient(readJson);
            Assert.assertEquals("doc-ops", readNode.path("documentId").asText());
            Assert.assertEquals(1, readNode.path("chunkCount").asInt());
            Assert.assertTrue(readNode.path("content").asText().contains("10 seconds"));
        } finally {
            registry.close();
        }
    }

    private static final class StubChatService implements IChatService {
        private final String reply;

        StubChatService(String reply) {
            this.reply = reply;
        }

        @Override
        public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
            return buildResponse();
        }

        @Override
        public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
            return buildResponse();
        }

        @Override
        public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener eventSourceListener) {
            throw new UnsupportedOperationException("fallback to non-streaming");
        }

        @Override
        public void chatCompletionStream(ChatCompletion chatCompletion, SseListener eventSourceListener) {
            throw new UnsupportedOperationException("fallback to non-streaming");
        }

        private ChatCompletionResponse buildResponse() {
            Choice choice = new Choice();
            choice.setIndex(0);
            choice.setMessage(new ChatMessage(ChatMessageType.ASSISTANT, reply));
            ChatCompletionResponse resp = new ChatCompletionResponse();
            resp.setChoices(Collections.singletonList(choice));
            return resp;
        }
    }

    private static final class StubModelClient implements ModelClient {
        private final String text;

        StubModelClient(String text) {
            this.text = text;
        }

        @Override
        public Endpoint endpoint() {
            return Endpoint.builder(Protocol.CHAT_COMPLETIONS).baseUrl("https://api.example.com").build();
        }

        @Override
        public Capabilities capabilities() {
            return Capabilities.none(Protocol.CHAT_COMPLETIONS);
        }

        @Override
        public void require(Capability capability) {
        }

        @Override
        public ModelResult create(ModelRequest request) {
            return ModelResult.builder()
                    .items(Collections.<ModelItem>singletonList(
                            Message.assistant().text(text).build()))
                    .build();
        }

        @Override
        public ModelCall createStream(ModelRequest request, ModelEventListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}
