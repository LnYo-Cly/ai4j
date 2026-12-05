package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagQueryPlan;
import io.github.lnyocly.ai4j.rag.RagQueryPlanner;
import io.github.lnyocly.ai4j.rag.RagQueryVariant;
import io.github.lnyocly.ai4j.rag.RagQueryVariantType;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rerank.entity.RerankRequest;
import io.github.lnyocly.ai4j.rerank.entity.RerankResponse;
import io.github.lnyocly.ai4j.rerank.entity.RerankResult;
import io.github.lnyocly.ai4j.service.IRerankService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Regression tests for {@link KnowledgeExecutionEngine} confidence gating and auto-abstain
 * on un-reranked RRF fusion ({@code TECH_DOC} / {@code MULTIMODAL_DOC} presets).
 */
public class KnowledgeExecutionEngineTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void techDocAndMultimodalPresetsShouldNotFalseAbstainOnUnrerankedRrfFusion() throws Exception {
        Path kbHome = temp.newFolder("kb-rrf").toPath();
        Path ws = temp.newFolder("ws-rrf").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);
        KnowledgeExecutionEngine engine = new KnowledgeExecutionEngine(new DocumentParserLoaderAdapter(parser));

        KnowledgeStorageContext.ScopeStores stores = storage.storesFor(KnowledgeDatasetModels.DatasetScope.PERSONAL);
        KnowledgeDatasetModels.DatasetRecord dataset = new KnowledgeDatasetModels.DatasetRecord();
        dataset.id = "ds-tech-doc";
        dataset.name = "Tech Doc KB";
        dataset.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;

        RagPipelineProfile techDoc = RagPipelineProfile.techDoc();
        dataset.profile = techDoc;

        RagDocument doc = RagDocument.builder()
                .documentId("doc-rrf-1")
                .title("Gateway Deployment Guide")
                .sourceName("gateway-guide.md")
                .build();
        IngestionSource source = IngestionSource.builder()
                .name("gateway-guide.md")
                .content("# Gateway Deployment Guide\n\n"
                        + "The AI4J gateway binds port 18800 and supports circuit breaker cooldown of 30 seconds.")
                .build();
        engine.ingestDocument(stores, dataset.id, doc, source, techDoc, null, null, true);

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
                                        .query("gateway port 18800 circuit breaker cooldown")
                                        .type(RagQueryVariantType.REWRITE)
                                        .weight(1.0f)
                                        .build()
                        ))
                        .build();
            }
        };

        KnowledgeDatasetModels.SearchRequest req = new KnowledgeDatasetModels.SearchRequest();
        req.query = "gateway port 18800";
        req.topK = Integer.valueOf(5);
        req.includeTrace = Boolean.TRUE;

        // 1. Positive (TECH_DOC, autoAbstain=true, confidenceThreshold=0.30, NoopReranker + 2-variant RRF):
        //    RRF fusionScore is <= 2/61 (~0.0328 < 0.30), but underlying BM25 retrievalScore >> 0.30.
        //    Must return SUFFICIENT and preserve hits instead of wiping them via autoAbstain.
        KnowledgeExecutionEngine.LocalSearchOutcome noopOutcome = engine.searchLocalDataset(
                stores, dataset, techDoc, req, null, null, null, null, twoVariantPlanner);
        assertEquals(RagConfidenceStatus.SUFFICIENT, noopOutcome.result.getConfidenceStatus());
        assertFalse("TECH_DOC must not false-abstain on strong un-reranked RRF hit",
                noopOutcome.result.getHits().isEmpty());
        RagHit topHit = noopOutcome.result.getHits().get(0);
        assertNotNull(topHit.getFusionScore());
        assertTrue("Expected RRF fusionScore below 0.30 threshold", topHit.getFusionScore().floatValue() < 0.30f);
        assertTrue("Expected underlying BM25 retrievalScore above 0.30 threshold",
                topHit.getRetrievalScore().floatValue() >= 0.30f);

        // 2. Positive (MULTIMODAL_DOC, autoAbstain=true, SafeFallbackReranker when rerankService throws):
        //    SafeFallbackReranker returns hits unchanged (rerankScore == fusionScore), must still assess
        //    confidence via underlying retrievalScore and preserve hits.
        IRerankService failingRerankService = new IRerankService() {
            @Override
            public RerankResponse rerank(String baseUrl, String apiKey, RerankRequest request) {
                throw new RuntimeException("rerank timeout");
            }

            @Override
            public RerankResponse rerank(RerankRequest request) {
                throw new RuntimeException("rerank timeout");
            }
        };
        RagPipelineProfile multimodalDoc = RagPipelineProfile.multimodalDoc();
        KnowledgeExecutionEngine.LocalSearchOutcome fallbackOutcome = engine.searchLocalDataset(
                stores, dataset, multimodalDoc, req, null, null, failingRerankService, "bge-reranker", twoVariantPlanner);
        assertEquals(RagConfidenceStatus.SUFFICIENT, fallbackOutcome.result.getConfidenceStatus());
        assertFalse("MULTIMODAL_DOC with SafeFallbackReranker must not false-abstain",
                fallbackOutcome.result.getHits().isEmpty());
        assertTrue(fallbackOutcome.result.getTrace().getDegradedSources().contains("reranker_fallback: rerank timeout"));

        // 3. Negative control (a): threshold higher than underlying retrievalScore with autoAbstain=true
        //    MUST still abstain (LOW_CONFIDENCE + empty hits/context/citations).
        RagPipelineProfile highThresholdProfile = techDoc.toBuilder()
                .confidenceThreshold(Float.valueOf(999.0f))
                .build();
        KnowledgeExecutionEngine.LocalSearchOutcome weakOutcome = engine.searchLocalDataset(
                stores, dataset, highThresholdProfile, req, null, null, null, null, twoVariantPlanner);
        assertEquals(RagConfidenceStatus.LOW_CONFIDENCE, weakOutcome.result.getConfidenceStatus());
        assertTrue("Weak underlying retrievalScore must still trigger autoAbstain",
                weakOutcome.result.getHits().isEmpty());
        assertTrue(weakOutcome.result.getContext().isEmpty());
        assertTrue(weakOutcome.result.getCitations().isEmpty());

        // 4. Negative control (b): Real IRerankService returning relevanceScore=0.12 (< 0.30) on a
        //    high-retrievalScore fused hit MUST still return LOW_CONFIDENCE and trigger autoAbstain.
        IRerankService lowScoreRerankService = new IRerankService() {
            @Override
            public RerankResponse rerank(String baseUrl, String apiKey, RerankRequest request) {
                return lowScoreResponse();
            }

            @Override
            public RerankResponse rerank(RerankRequest request) {
                return lowScoreResponse();
            }

            private RerankResponse lowScoreResponse() {
                return RerankResponse.builder()
                        .results(Collections.singletonList(
                                RerankResult.builder()
                                        .index(Integer.valueOf(0))
                                        .relevanceScore(Float.valueOf(0.12f))
                                        .build()
                        ))
                        .build();
            }
        };
        KnowledgeExecutionEngine.LocalSearchOutcome rerankRejectedOutcome = engine.searchLocalDataset(
                stores, dataset, techDoc, req, null, null, lowScoreRerankService, "bge-reranker", twoVariantPlanner);
        assertEquals(RagConfidenceStatus.LOW_CONFIDENCE, rerankRejectedOutcome.result.getConfidenceStatus());
        assertTrue("Real reranker score below threshold must still trigger autoAbstain",
                rerankRejectedOutcome.result.getHits().isEmpty());
        assertTrue(rerankRejectedOutcome.result.getContext().isEmpty());
        assertTrue(rerankRejectedOutcome.result.getCitations().isEmpty());
    }
}
