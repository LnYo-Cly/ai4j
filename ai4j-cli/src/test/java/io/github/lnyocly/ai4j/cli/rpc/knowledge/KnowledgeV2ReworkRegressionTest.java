package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.RagQueryVariant;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeLayer;
import io.github.lnyocly.ai4j.rag.eval.EvalCase;
import io.github.lnyocly.ai4j.rag.eval.FailureAttribution;
import io.github.lnyocly.ai4j.service.IChatService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Targeted regression tests for V2 Slice 1 review findings F-01..F-04 and polishes N-01..N-02.
 */
public class KnowledgeV2ReworkRegressionTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    /**
     * F-01: commit() must skip candidates with selected==false, accept selected==true or null,
     * and return a clean empty/skipped response with zero writes when all candidates are unselected.
     */
    @Test
    public void testF01DistillCommitHonorsSelectedFalseAndEmptySkippedResult() throws Exception {
        Path kbHome = temp.newFolder("kb-f01").toPath();
        Path ws = temp.newFolder("ws-f01").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            String dsId = createLocalDataset(kb, "F01 Distill KB").id;

            KnowledgeDistillModels.DistillCandidateView approved = new KnowledgeDistillModels.DistillCandidateView();
            approved.candidateId = "kc-approved";
            approved.title = "Approved Card";
            approved.question = "How to run animal-sniffer?";
            approved.canonicalAnswer = "Run mvn -pl ai4j-cli animal-sniffer:check.";
            approved.selected = Boolean.TRUE;

            KnowledgeDistillModels.DistillCandidateView rejectedConflict = new KnowledgeDistillModels.DistillCandidateView();
            rejectedConflict.candidateId = "kc-conflict";
            rejectedConflict.title = "Conflicting Card";
            rejectedConflict.question = "What is the gateway port?";
            rejectedConflict.canonicalAnswer = "Port 9090.";
            rejectedConflict.conflictStatus = KnowledgeDistillModels.ConflictStatus.CONFLICT;
            rejectedConflict.selected = Boolean.FALSE;

            KnowledgeDistillModels.DistillCandidateView rejectedDup = new KnowledgeDistillModels.DistillCandidateView();
            rejectedDup.candidateId = "kc-dup";
            rejectedDup.title = "Duplicate Card";
            rejectedDup.question = "What flags silence Maven downloads?";
            rejectedDup.canonicalAnswer = "Use -B -ntp.";
            rejectedDup.conflictStatus = KnowledgeDistillModels.ConflictStatus.DUPLICATE;
            rejectedDup.selected = Boolean.FALSE;

            // 1. Mixed selected=true and selected=false -> ONLY selected=true is persisted
            KnowledgeDistillModels.DistillCommitRequest mixedReq = new KnowledgeDistillModels.DistillCommitRequest();
            mixedReq.datasetId = dsId;
            mixedReq.sourceSessionId = "sess-f01";
            mixedReq.candidates = Arrays.asList(approved, rejectedConflict, rejectedDup);

            KnowledgeDistillModels.DistillCommitResponse mixedResp = kb.getDistillService().commit(mixedReq);
            assertEquals(1, mixedResp.committedCount);
            assertEquals(2, mixedResp.skippedCount);
            assertEquals(1, mixedResp.documents.size());
            assertEquals("kc-approved", mixedResp.documents.get(0).candidateId);
            assertEquals(1, kb.listDocuments(dsId).size());
            assertNotNull(kb.getDocumentDetail(dsId, "distill-kc-approved"));
            assertNull(kb.getDocumentDetail(dsId, "distill-kc-conflict"));
            assertNull(kb.getDocumentDetail(dsId, "distill-kc-dup"));

            // 2. All selected=false -> nothing ingested, clean empty/skipped response
            KnowledgeDistillModels.DistillCommitRequest allFalseReq = new KnowledgeDistillModels.DistillCommitRequest();
            allFalseReq.datasetId = dsId;
            allFalseReq.candidates = Arrays.asList(rejectedConflict, rejectedDup);

            KnowledgeDistillModels.DistillCommitResponse allFalseResp = kb.getDistillService().commit(allFalseReq);
            assertEquals(0, allFalseResp.committedCount);
            assertEquals(2, allFalseResp.skippedCount);
            assertTrue(allFalseResp.documents.isEmpty());
            assertEquals(1, kb.listDocuments(dsId).size());

            // 3. selected==null -> treated as selected for callers passing pre-filtered candidates
            KnowledgeDistillModels.DistillCandidateView nullSelected = new KnowledgeDistillModels.DistillCandidateView();
            nullSelected.candidateId = "kc-null-selected";
            nullSelected.title = "Default Selected Card";
            nullSelected.question = "How to run spotbugs?";
            nullSelected.canonicalAnswer = "Run mvn -pl ai4j-cli spotbugs:check.";
            nullSelected.selected = null;

            KnowledgeDistillModels.DistillCommitRequest nullSelReq = new KnowledgeDistillModels.DistillCommitRequest();
            nullSelReq.datasetId = dsId;
            nullSelReq.candidates = Collections.singletonList(nullSelected);

            KnowledgeDistillModels.DistillCommitResponse nullSelResp = kb.getDistillService().commit(nullSelReq);
            assertEquals(1, nullSelResp.committedCount);
            assertEquals(0, nullSelResp.skippedCount);
            assertEquals(2, kb.listDocuments(dsId).size());
        }
    }

    /**
     * F-02: Under useLlmJudge=true, empty retrieval context must NEVER leak evalCase.getReferenceAnswer()
     * into the evaluated answer or inflate mustContain/passRate/judge scores.
     */
    @Test
    public void testF02AutoTuneNeverLeaksReferenceAnswerOnEmptyRetrievalContext() throws Exception {
        Path kbHome = temp.newFolder("kb-f02").toPath();
        Path ws = temp.newFolder("ws-f02").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            String dsId = createLocalDataset(kb, "F02 Judge Leak KB").id;
            kb.upsertInlineNote(dsId, "doc-retry", "Retry Policy",
                    "# Retry Policy\n\nCircuit breaker cools down for 30 seconds after 5 consecutive timeouts.",
                    null);

            final String secretGroundTruth = "SECRET_REFERENCE_ANSWER_778899";
            KnowledgeEvalDatasetStore.EvalDatasetSaveRequest save = new KnowledgeEvalDatasetStore.EvalDatasetSaveRequest();
            save.name = "Missed Retrieval Eval";
            save.version = "1.0";
            save.cases = Collections.singletonList(
                    EvalCase.builder()
                            .caseId("miss-1")
                            .query("quantum photonic warp propulsion calibration")
                            .expectedDocIds(Collections.singletonList("doc-nonexistent"))
                            .referenceAnswer(secretGroundTruth)
                            .mustContain(Collections.singletonList(secretGroundTruth))
                            .build()
            );
            kb.getEvalDatasetStore().saveEvalDataset(dsId, save);

            final List<String> judgePrompts = new ArrayList<String>();
            final AtomicInteger judgeCalls = new AtomicInteger(0);
            kb.setChatServiceOverride(recordingJudgeChatService(judgePrompts, judgeCalls), "mock-judge");

            KnowledgeAutoTuneModels.AutoTuneRequest req = new KnowledgeAutoTuneModels.AutoTuneRequest();
            req.mode = KnowledgeAutoTuneModels.TuneMode.FAST_RETRIEVAL;
            req.useLlmJudge = true;
            req.maxVariants = Integer.valueOf(2);

            KnowledgeAutoTuneModels.AutoTuneReport report = kb.getAutoTuneService()
                    .run(dsId, req, null, new AtomicBoolean(false));

            assertEquals("Empty retrieval context must not invoke LLM judge", 0, judgeCalls.get());
            for (String prompt : judgePrompts) {
                assertFalse("Reference answer must never be leaked to judge", prompt.contains(secretGroundTruth));
            }
            for (KnowledgeAutoTuneModels.VariantOutcome vo : report.variants) {
                assertEquals("Missed retrieval must not pass mustContain via referenceAnswer leak",
                        0.0d, vo.metrics.passRate, 0.0001d);
                assertEquals("Empty retrieval must not inflate avgFaithfulness",
                        0.0d, vo.metrics.avgFaithfulness, 0.0001d);
                assertTrue("Expected RETRIEVAL_MISS attribution",
                        vo.metrics.attributionBreakdown.containsKey(FailureAttribution.RETRIEVAL_MISS.name()));
            }
        }
    }

    /**
     * F-03: High-Jaccard (> 0.72) numeric contradiction against an authoritative OFFICIAL_DOC
     * must be flagged as CONFLICT, never DUPLICATE; identical numbers remain DUPLICATE.
     */
    @Test
    public void testF03DistillFlagsHighJaccardNumericContradictionAgainstOfficialDocAsConflict() throws Exception {
        Path kbHome = temp.newFolder("kb-f03").toPath();
        Path ws = temp.newFolder("ws-f03").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            String dsId = createLocalDataset(kb, "F03 Conflict KB").id;
            kb.uploadDocument(dsId, "gateway-port.md", "Gateway Port Official Spec", "doc-gateway-port",
                    "The default HTTP gateway port for the production API service is 8080 with mutual TLS enabled.",
                    null, "text/markdown");

            // Near-identical sentence (Jaccard > 0.72) contradicting 8080 -> 9090
            KnowledgeDistillModels.DistillPreviewRequest conflictReq = new KnowledgeDistillModels.DistillPreviewRequest();
            conflictReq.datasetId = dsId;
            conflictReq.sessionId = "sess-f03-conflict";
            conflictReq.turns = Arrays.asList(
                    new KnowledgeDistillModels.ConversationTurn("user",
                            "What is the default HTTP gateway port for the production API service with mutual TLS enabled?"),
                    new KnowledgeDistillModels.ConversationTurn("assistant",
                            "The default HTTP gateway port for the production API service is 9090 with mutual TLS enabled.")
            );

            KnowledgeDistillModels.DistillPreviewResponse conflictResp = kb.getDistillService().preview(conflictReq);
            assertEquals(1, conflictResp.candidates.size());
            KnowledgeDistillModels.DistillCandidateView cand = conflictResp.candidates.get(0);
            assertEquals("High-Jaccard numeric mismatch against OFFICIAL_DOC must be CONFLICT, not DUPLICATE",
                    KnowledgeDistillModels.ConflictStatus.CONFLICT, cand.conflictStatus);
            assertEquals("doc-gateway-port", cand.matchedDocumentId);
            assertEquals(KnowledgeLayer.OFFICIAL_DOC.name(), cand.matchedKnowledgeLayer);
            assertEquals(Boolean.FALSE, cand.selected);

            // Identical sentence with matching number 8080 -> still DUPLICATE
            KnowledgeDistillModels.DistillPreviewRequest dupReq = new KnowledgeDistillModels.DistillPreviewRequest();
            dupReq.datasetId = dsId;
            dupReq.sessionId = "sess-f03-dup";
            dupReq.turns = Arrays.asList(
                    new KnowledgeDistillModels.ConversationTurn("user",
                            "What is the default HTTP gateway port for the production API service with mutual TLS enabled?"),
                    new KnowledgeDistillModels.ConversationTurn("assistant",
                            "The default HTTP gateway port for the production API service is 8080 with mutual TLS enabled.")
            );

            KnowledgeDistillModels.DistillPreviewResponse dupResp = kb.getDistillService().preview(dupReq);
            assertEquals(1, dupResp.candidates.size());
            assertEquals(KnowledgeDistillModels.ConflictStatus.DUPLICATE, dupResp.candidates.get(0).conflictStatus);
            assertEquals(Boolean.FALSE, dupResp.candidates.get(0).selected);
        }
    }

    /**
     * F-04: Live KnowledgeExecutionEngine.searchLocalDataset() (via KnowledgeBaseService.search())
     * must wire enableQueryPlanner and autoAbstain + confidenceThreshold consistently with Auto-Tune.
     */
    @Test
    public void testF04LiveSearchWiresEnableQueryPlannerAndAutoAbstain() throws Exception {
        Path kbHome = temp.newFolder("kb-f04").toPath();
        Path ws = temp.newFolder("ws-f04").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            String dsId = createLocalDataset(kb, "F04 Live Search KB").id;
            kb.upsertInlineNote(dsId, "doc-retry", "Retry Policy",
                    "# Retry Policy\n\nCircuit breaker cools down for 30 seconds after 5 consecutive timeouts.",
                    null);

            // 1. Without enableQueryPlanner, vague query "cb wait window" gets 0 hits
            KnowledgeDatasetModels.SearchRequest vagueReq = new KnowledgeDatasetModels.SearchRequest();
            vagueReq.datasetIds = Collections.singletonList(dsId);
            vagueReq.query = "cb wait window";
            KnowledgeDatasetModels.SearchResponse beforePlanner = kb.search(vagueReq);
            assertTrue("Vague query without planner should miss", beforePlanner.hits.isEmpty());

            // 2. Wire mock chat model + hot-apply enableQueryPlanner=true -> rewrites query & retrieves doc-retry!
            kb.setChatServiceOverride(queryPlannerChatService("circuit breaker cooldown seconds"), "mock-planner");
            KnowledgeBaseService.UpdateDatasetRequest enablePlannerReq = new KnowledgeBaseService.UpdateDatasetRequest();
            enablePlannerReq.profile = kb.getDataset(dsId).profile.toBuilder()
                    .enableQueryPlanner(Boolean.TRUE)
                    .build();
            kb.updateDataset(dsId, enablePlannerReq);

            KnowledgeDatasetModels.SearchResponse withPlanner = kb.search(vagueReq);
            assertFalse("Live search with enableQueryPlanner=true must retrieve via rewritten query",
                    withPlanner.hits.isEmpty());
            assertEquals("doc-retry", withPlanner.hits.get(0).documentId);
            assertNotNull("Trace must capture executed RagQueryPlan", withPlanner.trace);
            assertNotNull("Trace queryPlan must be non-null", withPlanner.trace.getQueryPlan());
            boolean sawRewrite = false;
            for (RagQueryVariant v : withPlanner.trace.getQueryPlan().getVariants()) {
                if ("circuit breaker cooldown seconds".equals(v.getQuery())) {
                    sawRewrite = true;
                    break;
                }
            }
            assertTrue("Expected rewritten query variant in trace.queryPlan", sawRewrite);

            // 3. Graceful degradation when enableQueryPlanner=true but no chat model is configured
            kb.setChatServiceOverride(null, null);
            KnowledgeDatasetModels.SearchRequest exactReq = new KnowledgeDatasetModels.SearchRequest();
            exactReq.datasetIds = Collections.singletonList(dsId);
            exactReq.query = "circuit breaker cooldown";
            KnowledgeDatasetModels.SearchResponse degradedResp = kb.search(exactReq);
            assertFalse("Live search must degrade gracefully when chat model is absent", degradedResp.hits.isEmpty());

            // 4. autoAbstain=false with high confidenceThreshold -> still returns hits with LOW_CONFIDENCE
            KnowledgeBaseService.UpdateDatasetRequest lowConfNoAbstain = new KnowledgeBaseService.UpdateDatasetRequest();
            lowConfNoAbstain.profile = kb.getDataset(dsId).profile.toBuilder()
                    .enableQueryPlanner(Boolean.FALSE)
                    .confidenceThreshold(Float.valueOf(999.0f))
                    .autoAbstain(Boolean.FALSE)
                    .build();
            kb.updateDataset(dsId, lowConfNoAbstain);

            KnowledgeDatasetModels.SearchResponse noAbstainResp = kb.search(exactReq);
            assertFalse("autoAbstain=false should preserve hits below confidenceThreshold", noAbstainResp.hits.isEmpty());
            assertEquals(RagConfidenceStatus.LOW_CONFIDENCE, noAbstainResp.confidenceStatus);

            // 5. autoAbstain=true with high confidenceThreshold -> abstains (empty hits, context, citations)
            KnowledgeBaseService.UpdateDatasetRequest strictAbstain = new KnowledgeBaseService.UpdateDatasetRequest();
            strictAbstain.profile = kb.getDataset(dsId).profile.toBuilder()
                    .confidenceThreshold(Float.valueOf(999.0f))
                    .autoAbstain(Boolean.TRUE)
                    .build();
            kb.updateDataset(dsId, strictAbstain);

            KnowledgeDatasetModels.SearchResponse abstainedResp = kb.search(exactReq);
            assertTrue("autoAbstain=true must clear hits on LOW_CONFIDENCE", abstainedResp.hits.isEmpty());
            assertTrue("autoAbstain=true must clear context on LOW_CONFIDENCE", abstainedResp.context.isEmpty());
            assertTrue("autoAbstain=true must clear citations on LOW_CONFIDENCE", abstainedResp.citations.isEmpty());
            assertEquals(RagConfidenceStatus.LOW_CONFIDENCE, abstainedResp.confidenceStatus);
        }
    }

    /**
     * N-02: lastNTurns must slice AFTER pairing Q&A exchanges so turns with multiple assistant
     * messages are counted accurately instead of losing their user message.
     */
    @Test
    public void testN02DistillLastNTurnsSlicesAfterPairingMultiAssistantMessages() throws Exception {
        Path kbHome = temp.newFolder("kb-n02").toPath();
        Path ws = temp.newFolder("ws-n02").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            String dsId = createLocalDataset(kb, "N02 LastNTurns KB").id;

            KnowledgeDistillModels.DistillPreviewRequest req = new KnowledgeDistillModels.DistillPreviewRequest();
            req.datasetId = dsId;
            req.sessionId = "sess-n02";
            req.lastNTurns = Integer.valueOf(1);
            req.turns = Arrays.asList(
                    new KnowledgeDistillModels.ConversationTurn("user", "How do we build the project?"),
                    new KnowledgeDistillModels.ConversationTurn("assistant", "Run mvn -DskipTests package."),
                    new KnowledgeDistillModels.ConversationTurn("user", "How do we fix SpotBugs default encoding?"),
                    new KnowledgeDistillModels.ConversationTurn("assistant", "Inspecting spotbugsXml.xml..."),
                    new KnowledgeDistillModels.ConversationTurn("assistant", "Found DM_DEFAULT_ENCODING in FileReader."),
                    new KnowledgeDistillModels.ConversationTurn("assistant", "Pass StandardCharsets.UTF_8 explicitly.")
            );

            KnowledgeDistillModels.DistillPreviewResponse resp = kb.getDistillService().preview(req);
            assertEquals(1, resp.analyzedTurnCount);
            assertEquals(1, resp.candidates.size());
            KnowledgeDistillModels.DistillCandidateView only = resp.candidates.get(0);
            assertTrue(only.question.contains("SpotBugs"));
            assertTrue(only.canonicalAnswer.contains("StandardCharsets.UTF_8"));
        }
    }

    private static KnowledgeDatasetModels.DatasetView createLocalDataset(KnowledgeBaseService kb, String name) throws Exception {
        KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
        req.name = name;
        req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
        return kb.createDataset(req);
    }

    private static IChatService recordingJudgeChatService(final List<String> prompts, final AtomicInteger calls) {
        return new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion req) {
                return chatCompletion(req);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                calls.incrementAndGet();
                if (req != null && req.getMessages() != null) {
                    StringBuilder sb = new StringBuilder();
                    for (ChatMessage m : req.getMessages()) {
                        if (m != null && m.getContent() != null && m.getContent().getText() != null) {
                            sb.append(m.getContent().getText()).append('\n');
                        }
                    }
                    prompts.add(sb.toString());
                }
                return responseWithText(
                        "{\"faithfulnessScore\":0.95,\"contextRelevanceScore\":0.95,\"answerRelevanceScore\":0.95,\"reason\":\"ok\"}");
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion req, SseListener listener) {
            }

            @Override
            public void chatCompletionStream(ChatCompletion req, SseListener listener) {
            }
        };
    }

    private static IChatService queryPlannerChatService(final String rewrittenQuery) {
        return new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion req) {
                return chatCompletion(req);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                return responseWithText("{\"rewrite\":\"" + rewrittenQuery + "\"}");
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion req, SseListener listener) {
            }

            @Override
            public void chatCompletionStream(ChatCompletion req, SseListener listener) {
            }
        };
    }

    private static ChatCompletionResponse responseWithText(String text) {
        Choice ch = new Choice();
        ch.setIndex(Integer.valueOf(0));
        ch.setMessage(ChatMessage.withAssistant(text));
        ch.setFinishReason("stop");
        ChatCompletionResponse resp = new ChatCompletionResponse();
        resp.setChoices(Collections.singletonList(ch));
        return resp;
    }
}
