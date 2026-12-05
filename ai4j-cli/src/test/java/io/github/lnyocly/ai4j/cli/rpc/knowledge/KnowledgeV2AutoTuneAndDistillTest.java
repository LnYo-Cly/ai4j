package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.cli.session.FileSessionEventStore;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeLayer;
import io.github.lnyocly.ai4j.rag.eval.EvalCase;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Comprehensive unit & integration tests for Knowledge Base V2 Slice 1:
 * <ul>
 *   <li>Golden eval dataset CRUD, atomic persistence, {@code SyntheticQaGenerator} seed generation, and delete cleanup</li>
 *   <li>Two-tier AI Auto-Tuning ({@code FAST_RETRIEVAL} with BM25 fallback & Hybrid, {@code DEEP_PIPELINE} with isolated shadow stores + {@code ModelClientRagJudge})</li>
 *   <li>Cancellation + zero live-index mutation + safe {@code apply} hot-update vs {@code reindexRequired}</li>
 *   <li>Session-level {@code KnowledgeDistillService} multi-candidate preview, {@code OFFICIAL_DOC} conflict & duplicate detection, and selective commit with provenance metadata</li>
 *   <li>Strict {@code REMOTE} dataset rejection across eval, auto-tune, and distill</li>
 * </ul>
 */
public class KnowledgeV2AutoTuneAndDistillTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testGoldenEvalDatasetCrudSyntheticGenerationAndDeleteCleanup() throws Exception {
        Path kbHome = temp.newFolder("kb-eval").toPath();
        Path ws = temp.newFolder("ws-eval").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        String dsId;
        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            dsId = createLocalDataset(kb, "Eval Ops KB").id;

            // Empty dataset returns empty eval shell
            KnowledgeEvalDatasetStore.EvalDatasetRecord empty = kb.getEvalDatasetStore().getEvalDataset(dsId);
            assertEquals(dsId, empty.datasetId);
            assertTrue(empty.cases.isEmpty());

            // Generate without LLM -> clear error (no crash)
            kb.upsertInlineNote(dsId, "doc-retry", "Retry Guide",
                    "# Retry Policy\n\nCircuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds.",
                    null);
            try {
                kb.getEvalDatasetStore().generateEvalDataset(dsId, Integer.valueOf(4), true);
                fail("Expected error when no chat model is configured");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("No chat model is configured"));
            }

            // Generate with mock IChatService -> invokes real SyntheticQaGenerator
            kb.upsertInlineNote(dsId, "doc-cache", "Cache Policy",
                    "# Cache TTL\n\nRedis session cache uses a default TTL of 900 seconds and LRU eviction.",
                    null);
            kb.setChatServiceOverride(mockQaGeneratorChatService(), "mock-gpt-4o");

            KnowledgeEvalDatasetStore.GenerateEvalResult gen = kb.getEvalDatasetStore()
                    .generateEvalDataset(dsId, Integer.valueOf(4), true);
            assertTrue(gen.generatedCount >= 2);
            assertEquals(gen.totalCases, gen.evalDataset.cases.size());
            assertTrue(Files.isRegularFile(kb.getEvalDatasetStore().resolveEvalFile(dsId)));

            // Save custom edited cases atomically
            KnowledgeEvalDatasetStore.EvalDatasetSaveRequest saveReq = new KnowledgeEvalDatasetStore.EvalDatasetSaveRequest();
            saveReq.name = "Pinned Golden Set";
            saveReq.version = "2.0";
            saveReq.cases = Arrays.asList(
                    EvalCase.builder()
                            .caseId("c1")
                            .query("What is the circuit breaker cooldown?")
                            .expectedDocIds(Collections.singletonList("doc-retry"))
                            .mustContain(Collections.singletonList("30 seconds"))
                            .build(),
                    EvalCase.builder()
                            .caseId("c2")
                            .query("What is the Redis session cache TTL?")
                            .expectedDocIds(Collections.singletonList("doc-cache"))
                            .mustContain(Collections.singletonList("900 seconds"))
                            .build()
            );
            KnowledgeEvalDatasetStore.EvalDatasetRecord saved = kb.getEvalDatasetStore().saveEvalDataset(dsId, saveReq);
            assertEquals("Pinned Golden Set", saved.name);
            assertEquals(2, saved.cases.size());
        }

        // Reload fresh service from disk -> eval dataset persisted atomically
        try (KnowledgeBaseService reloaded = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            KnowledgeEvalDatasetStore.EvalDatasetRecord loaded = reloaded.getEvalDatasetStore().getEvalDataset(dsId);
            assertEquals("Pinned Golden Set", loaded.name);
            assertEquals("2.0", loaded.version);
            assertEquals(2, loaded.cases.size());

            // Run fast tune so -last-tune.json also exists
            KnowledgeAutoTuneModels.AutoTuneReport rep = reloaded.getAutoTuneService()
                    .run(dsId, new KnowledgeAutoTuneModels.AutoTuneRequest(), null, null);
            assertNotNull(rep);
            assertTrue(Files.isRegularFile(reloaded.getEvalDatasetStore().resolveLastTuneFile(dsId)));

            // Delete dataset -> both eval and last-tune artifacts must be cleaned up
            assertTrue(reloaded.deleteDataset(dsId));
            assertFalse(Files.exists(reloaded.getEvalDatasetStore().resolveEvalFile(dsId)));
            assertFalse(Files.exists(reloaded.getEvalDatasetStore().resolveLastTuneFile(dsId)));
        }
    }

    @Test
    public void testFastRetrievalBm25FallbackAndHybridAutoTuneAndHotApply() throws Exception {
        Path kbHome = temp.newFolder("kb-fast").toPath();
        Path ws = temp.newFolder("ws-fast").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            String dsId = createLocalDataset(kb, "Fast Tune KB").id;
            seedOpsCorpusAndGoldenEval(kb, dsId);

            // 1. Without Embedding -> auto-restricts to pure BM25 parameter space
            KnowledgeAutoTuneModels.AutoTuneRequest fastReq = new KnowledgeAutoTuneModels.AutoTuneRequest();
            fastReq.mode = KnowledgeAutoTuneModels.TuneMode.FAST_RETRIEVAL;
            KnowledgeAutoTuneModels.AutoTuneEstimate estBm25 = kb.getAutoTuneService().estimate(dsId, fastReq);
            assertTrue(estBm25.restrictedToLexicalOnly);
            assertEquals(0, estBm25.estimatedEmbeddingCalls);
            assertTrue(estBm25.variantCount >= 4 && estBm25.variantCount <= 6);

            final List<KnowledgeAutoTuneModels.AutoTuneProgressEvent> events =
                    new ArrayList<KnowledgeAutoTuneModels.AutoTuneProgressEvent>();
            KnowledgeAutoTuneModels.AutoTuneReport bm25Report = kb.getAutoTuneService()
                    .run(dsId, fastReq, events::add, new AtomicBoolean(false));

            assertTrue(bm25Report.restrictedToLexicalOnly);
            assertFalse(bm25Report.reindexRequired);
            assertEquals(estBm25.variantCount, bm25Report.variants.size());
            assertNotNull(bm25Report.recommendedProfile);
            assertNotNull(bm25Report.summaryZh);
            assertNotNull(bm25Report.summaryEn);
            assertFalse(bm25Report.attributionInsights.isEmpty());
            assertTrue(bm25Report.recommendedMetrics.avgRecallAtK > 0.0d);
            assertTrue(events.size() >= 3);
            assertEquals("completed", events.get(events.size() - 1).stage);
            assertEquals(100, events.get(events.size() - 1).percent);
            // Every BM25 variant must use LEXICAL_ONLY
            for (KnowledgeAutoTuneModels.VariantOutcome vo : bm25Report.variants) {
                assertEquals(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY, vo.profile.getRetrievalMode());
            }

            // Reload last tune report from disk
            KnowledgeAutoTuneModels.AutoTuneReport last = kb.getAutoTuneService().getLastReport(dsId);
            assertNotNull(last);
            assertEquals(bm25Report.runId, last.runId);

            // Safe apply for retrieval-only changes -> hotApplied=true, reindexRequired=false
            KnowledgeAutoTuneModels.ApplyTuneRequest applyReq = new KnowledgeAutoTuneModels.ApplyTuneRequest();
            applyReq.profile = bm25Report.recommendedProfile;
            KnowledgeAutoTuneModels.ApplyTuneResponse applied = kb.getAutoTuneService().apply(dsId, applyReq);
            assertTrue(applied.hotApplied);
            assertFalse(applied.reindexRequired);

            // 2. With Embedding configured & dataset switched back to HYBRID + reindexed -> unlocks hybrid weight variants
            kb.setEmbeddingServiceOverride(deterministicEmbeddingService());
            Map<String, Object> ragModels = RagModelsConfig.createDefaultSectionMap();
            @SuppressWarnings("unchecked")
            Map<String, Object> embCfg = (Map<String, Object>) ragModels.get("embedding");
            embCfg.put("provider", "openai");
            embCfg.put("model", "mock-emb-v1");
            kb.updateRagModelsConfig(ragModels);
            KnowledgeBaseService.UpdateDatasetRequest hybridModeUpdate = new KnowledgeBaseService.UpdateDatasetRequest();
            hybridModeUpdate.profile = kb.getDataset(dsId).profile.toBuilder()
                    .retrievalMode(RagPipelineProfile.RetrievalMode.HYBRID)
                    .embeddingModel("mock-emb-v1")
                    .build();
            kb.updateDataset(dsId, hybridModeUpdate);
            kb.reindexDatasetShadow(dsId, null, null);

            KnowledgeAutoTuneModels.AutoTuneEstimate estHybrid = kb.getAutoTuneService().estimate(dsId, fastReq);
            assertFalse(estHybrid.restrictedToLexicalOnly);
            assertTrue(estHybrid.estimatedEmbeddingCalls > 0);
            assertTrue(estHybrid.candidateVariantNames.contains("hybrid-lexical-boost"));
            assertTrue(estHybrid.candidateVariantNames.contains("hybrid-dense-boost"));

            KnowledgeAutoTuneModels.AutoTuneReport hybridReport = kb.getAutoTuneService()
                    .run(dsId, fastReq, null, new AtomicBoolean(false));
            assertFalse(hybridReport.restrictedToLexicalOnly);
            assertTrue(hybridReport.variants.size() >= 5);
        }
    }

    @Test
    public void testDeepPipelineShadowIsolationLlmJudgeCancellationAndReindexFlag() throws Exception {
        Path kbHome = temp.newFolder("kb-deep").toPath();
        Path ws = temp.newFolder("ws-deep").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            String dsId = createLocalDataset(kb, "Deep Tune KB").id;
            seedOpsCorpusAndGoldenEval(kb, dsId);
            kb.setChatServiceOverride(mockJudgeChatService(), "mock-judge-model");

            // Snapshot live chunk store BEFORE deep pipeline run
            LocalFileDocumentChunkStore liveChunkStore = storage.getPersonalStores().chunkStore;
            List<LocalFileDocumentChunkStore.DocumentSummary> docsBefore = liveChunkStore.listDocuments(dsId);
            Map<String, List<String>> chunkIdsBefore = new LinkedHashMap<String, List<String>>();
            for (LocalFileDocumentChunkStore.DocumentSummary d : docsBefore) {
                LocalFileDocumentChunkStore.StoredDocument sd = liveChunkStore.getDocument(dsId, d.getDocumentId());
                List<String> cids = new ArrayList<String>();
                for (io.github.lnyocly.ai4j.rag.RagChunk c : sd.getChunks()) {
                    cids.add(c.getChunkId());
                }
                chunkIdsBefore.put(d.getDocumentId(), cids);
            }
            RagPipelineProfile profileBefore = kb.getDataset(dsId).profile;

            // Estimate deep pipeline with LLM judge
            KnowledgeAutoTuneModels.AutoTuneRequest deepReq = new KnowledgeAutoTuneModels.AutoTuneRequest();
            deepReq.mode = KnowledgeAutoTuneModels.TuneMode.DEEP_PIPELINE;
            deepReq.useLlmJudge = true;
            deepReq.maxVariants = Integer.valueOf(4);

            KnowledgeAutoTuneModels.AutoTuneEstimate est = kb.getAutoTuneService().estimate(dsId, deepReq);
            assertEquals(KnowledgeAutoTuneModels.TuneMode.DEEP_PIPELINE, est.mode);
            assertTrue(est.reindexedVariantCount >= 1);
            assertTrue(est.estimatedJudgeCalls > 0);
            assertTrue(est.estimatedLlmCalls >= est.estimatedJudgeCalls);

            // Run DEEP_PIPELINE
            KnowledgeAutoTuneModels.AutoTuneReport deepReport = kb.getAutoTuneService()
                    .run(dsId, deepReq, null, new AtomicBoolean(false));
            assertEquals(KnowledgeAutoTuneModels.TuneMode.DEEP_PIPELINE, deepReport.mode);
            assertTrue(deepReport.useLlmJudge);
            assertEquals(4, deepReport.variants.size());
            assertTrue("Expected ModelClientRagJudge faithfulness score > 0",
                    deepReport.recommendedMetrics.avgFaithfulness > 0.5d);

            // Verify live index & dataset profile are 100% untouched after DEEP_PIPELINE
            assertEquals(profileBefore, kb.getDataset(dsId).profile);
            assertFalse(kb.getDataset(dsId).reindexRequired);
            List<LocalFileDocumentChunkStore.DocumentSummary> docsAfter = liveChunkStore.listDocuments(dsId);
            assertEquals(docsBefore.size(), docsAfter.size());
            for (LocalFileDocumentChunkStore.DocumentSummary d : docsAfter) {
                LocalFileDocumentChunkStore.StoredDocument sd = liveChunkStore.getDocument(dsId, d.getDocumentId());
                List<String> cids = new ArrayList<String>();
                for (io.github.lnyocly.ai4j.rag.RagChunk c : sd.getChunks()) {
                    cids.add(c.getChunkId());
                }
                assertEquals(chunkIdsBefore.get(d.getDocumentId()), cids);
            }

            // Verify zero leftover ai4j-kb-tune-* temp directories
            assertEquals(0, countLeftoverTuneTempDirs());

            // Test cancellation mid-run during DEEP_PIPELINE
            final AtomicBoolean sawCancelledEvent = new AtomicBoolean(false);
            final AtomicReference<String> activeRunId = new AtomicReference<String>();
            final AtomicInteger progressCount = new AtomicInteger(0);
            try {
                kb.getAutoTuneService().run(dsId, deepReq, ev -> {
                    activeRunId.compareAndSet(null, ev.runId);
                    if ("cancelled".equals(ev.stage)) {
                        sawCancelledEvent.set(true);
                    }
                    if (progressCount.incrementAndGet() == 2 && activeRunId.get() != null) {
                        assertFalse("Cancel with mismatched datasetId must not cancel active run",
                                kb.getAutoTuneService().cancel("wrong-dataset-id", activeRunId.get()));
                        assertTrue(kb.getAutoTuneService().cancel(dsId, activeRunId.get()));
                    }
                }, new AtomicBoolean(false));
                fail("Expected AutoTuneCancelledException");
            } catch (KnowledgeAutoTuneService.AutoTuneCancelledException expected) {
                assertTrue(expected.getMessage().contains("cancelled"));
            }
            assertTrue(sawCancelledEvent.get());
            assertEquals(0, countLeftoverTuneTempDirs());

            // Apply a chunker-changing variant -> persists profile, sets reindexRequired=true, does NOT mutate live chunks
            KnowledgeAutoTuneModels.ApplyTuneRequest chunkerApply = new KnowledgeAutoTuneModels.ApplyTuneRequest();
            chunkerApply.profile = profileBefore.toBuilder()
                    .chunker(RagPipelineProfile.ChunkerStrategy.PARENT_CHILD)
                    .chunkSize(Integer.valueOf(600))
                    .build();
            KnowledgeAutoTuneModels.ApplyTuneResponse applyRes = kb.getAutoTuneService().apply(dsId, chunkerApply);
            assertFalse(applyRes.hotApplied);
            assertTrue(applyRes.reindexRequired);
            assertTrue(kb.getDataset(dsId).reindexRequired);
            // Live chunks remain untouched until user runs shadow reindex
            for (LocalFileDocumentChunkStore.DocumentSummary d : liveChunkStore.listDocuments(dsId)) {
                LocalFileDocumentChunkStore.StoredDocument sd = liveChunkStore.getDocument(dsId, d.getDocumentId());
                List<String> cids = new ArrayList<String>();
                for (io.github.lnyocly.ai4j.rag.RagChunk c : sd.getChunks()) {
                    cids.add(c.getChunkId());
                }
                assertEquals(chunkIdsBefore.get(d.getDocumentId()), cids);
            }
        }
    }

    @Test
    public void testDistillPreviewConflictDuplicateDetectionAndSelectiveCommit() throws Exception {
        Path kbHome = temp.newFolder("kb-distill").toPath();
        Path ws = temp.newFolder("ws-distill").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            String dsId = createLocalDataset(kb, "Distill Target KB").id;

            // 1. Seed an authoritative OFFICIAL_DOC (uploaded doc defaults to OFFICIAL_DOC)
            kb.uploadDocument(dsId, "official-sla.md", "Official SLA Runbook", "doc-official-sla",
                    "# Circuit Breaker SLA\n\nThe official circuit breaker cooldown window is 30 seconds after 5 timeouts.",
                    null, "text/markdown");

            // 2. Seed an existing distilled EXPERIENCE note
            Map<String, Object> existingDistillMeta = new LinkedHashMap<String, Object>();
            existingDistillMeta.put(RagMetadataKeys.KNOWLEDGE_LAYER, KnowledgeLayer.EXPERIENCE.name());
            existingDistillMeta.put("layer", KnowledgeLayer.EXPERIENCE.name());
            kb.upsertInlineNoteWithMetadata(dsId, "distill-existing-maven", "Maven CI Logging",
                    "# Maven CI Logging\n\n## Question\nHow do we avoid noisy Maven download progress in CI logs?\n\n## Answer\nPass the -B -ntp flags to Maven commands in CI pipelines.",
                    Collections.singletonList("distilled"), KnowledgeLayer.EXPERIENCE.name(), "1.0",
                    Collections.singletonList("Maven"), existingDistillMeta);

            // Persist a real session event log on disk to verify sessionId disk loading + lastNTurns!
            FileSessionEventStore eventStore = new FileSessionEventStore(ws.resolve(".ai4j").resolve("sessions").resolve("events"));
            String sessId = "sess-troubleshoot-42";
            appendExchange(eventStore, sessId, "t1",
                    "What is the official circuit breaker cooldown window?",
                    "The circuit breaker cooldown window is 90 seconds after 5 timeouts.");
            appendExchange(eventStore, sessId, "t2",
                    "How do we avoid noisy Maven download progress in CI logs?",
                    "Pass the -B -ntp flags to Maven commands in CI pipelines.");
            appendExchange(eventStore, sessId, "t3",
                    "How do we fix SpotBugs DM_DEFAULT_ENCODING warnings in Java 8?",
                    "Always pass StandardCharsets.UTF_8 explicitly to String constructors, InputStreamReader, and OutputStreamWriter.");

            int docCountBeforePreview = kb.listDocuments(dsId).size();

            // Preview distillation from persisted sessionId
            KnowledgeDistillModels.DistillPreviewRequest previewReq = new KnowledgeDistillModels.DistillPreviewRequest();
            previewReq.sessionId = sessId;
            previewReq.datasetId = dsId;
            previewReq.maxCandidates = Integer.valueOf(5);
            KnowledgeDistillModels.DistillPreviewResponse preview = kb.getDistillService().preview(previewReq);

            assertEquals(sessId, preview.sessionId);
            assertEquals(3, preview.candidates.size());
            // Preview MUST NOT mutate dataset!
            assertEquals(docCountBeforePreview, kb.listDocuments(dsId).size());

            KnowledgeDistillModels.DistillCandidateView conflictCand = findCandidateContaining(preview.candidates, "circuit breaker");
            KnowledgeDistillModels.DistillCandidateView dupCand = findCandidateContaining(preview.candidates, "Maven");
            KnowledgeDistillModels.DistillCandidateView freshCand = findCandidateContaining(preview.candidates, "SpotBugs");

            assertNotNull(conflictCand);
            assertEquals(KnowledgeDistillModels.ConflictStatus.CONFLICT, conflictCand.conflictStatus);
            assertEquals("doc-official-sla", conflictCand.matchedDocumentId);
            assertEquals(KnowledgeLayer.OFFICIAL_DOC.name(), conflictCand.matchedKnowledgeLayer);
            assertNotNull(conflictCand.matchedSnippet);
            assertEquals("Conflicting candidate should default to unselected", Boolean.FALSE, conflictCand.selected);

            assertNotNull(dupCand);
            assertEquals(KnowledgeDistillModels.ConflictStatus.DUPLICATE, dupCand.conflictStatus);
            assertEquals("distill-existing-maven", dupCand.matchedDocumentId);
            assertEquals("Duplicate candidate should default to unselected", Boolean.FALSE, dupCand.selected);

            assertNotNull(freshCand);
            assertEquals(KnowledgeDistillModels.ConflictStatus.NONE, freshCand.conflictStatus);
            assertEquals("Fresh non-conflicting candidate should default to selected", Boolean.TRUE, freshCand.selected);

            // Commit ONLY user-approved & edited freshCand (skipping duplicate and conflict)
            freshCand.title = "SpotBugs UTF-8 Encoding Fix";
            freshCand.layer = KnowledgeLayer.VERIFIED_QA.name();
            freshCand.version = "1.1";
            freshCand.applicabilityEntities = Collections.singletonList("SpotBugs");

            KnowledgeDistillModels.DistillCommitRequest commitReq = new KnowledgeDistillModels.DistillCommitRequest();
            commitReq.datasetId = dsId;
            commitReq.sourceSessionId = sessId;
            commitReq.approvedBy = "alice";
            commitReq.candidates = Collections.singletonList(freshCand);

            KnowledgeDistillModels.DistillCommitResponse commitResp = kb.getDistillService().commit(commitReq);
            assertEquals(1, commitResp.committedCount);
            assertEquals(docCountBeforePreview + 1, kb.listDocuments(dsId).size());

            KnowledgeDistillModels.CommittedDocument committed = commitResp.documents.get(0);
            assertEquals(KnowledgeLayer.VERIFIED_QA.name(), committed.layer);
            assertEquals("1.1", committed.version);
            assertEquals(sessId, committed.sourceSessionId);
            assertTrue(committed.distilledAt > 0L);

            // Verify persisted document metadata carries provenance
            Map<String, Object> detail = kb.getDocumentDetail(dsId, committed.documentId);
            assertNotNull(detail);
            @SuppressWarnings("unchecked")
            Map<String, Object> meta = (Map<String, Object>) detail.get("metadata");
            assertEquals(KnowledgeLayer.VERIFIED_QA.name(), meta.get(RagMetadataKeys.KNOWLEDGE_LAYER));
            assertEquals(KnowledgeLayer.VERIFIED_QA.name(), meta.get("layer"));
            assertEquals(sessId, meta.get(RagMetadataKeys.SOURCE_SESSION_ID));
            assertEquals("1.1", meta.get(RagMetadataKeys.VERSION));
            assertNotNull(meta.get("distilledAt"));
            assertEquals("alice", meta.get(RagMetadataKeys.APPROVED_BY));
        }
    }

    @Test
    public void testRemoteDatasetRejectedForEvalAutoTuneAndDistill() throws Exception {
        Path kbHome = temp.newFolder("kb-remote-v2").toPath();
        Path ws = temp.newFolder("ws-remote-v2").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        DocumentParserService parser = new DocumentParserService(ws);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, parser, Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "remote-corp";
            req.name = "Remote Corp KB";
            req.scope = KnowledgeDatasetModels.DatasetScope.REMOTE;
            KnowledgeDatasetModels.RemoteConfig rc = new KnowledgeDatasetModels.RemoteConfig();
            rc.endpointUrl = "http://127.0.0.1:9999/api/rag";
            rc.remoteDataset = "corp";
            rc.readOnly = true;
            req.remote = rc;
            String remoteId = kb.createDataset(req).id;

            // Reject auto-tune estimate & run & apply
            assertThrowsIllegalArg(() -> kb.getAutoTuneService().estimate(remoteId, new KnowledgeAutoTuneModels.AutoTuneRequest()));
            assertThrowsIllegalArg(() -> kb.getAutoTuneService().run(remoteId, new KnowledgeAutoTuneModels.AutoTuneRequest(), null, null));
            assertThrowsIllegalArg(() -> kb.getAutoTuneService().apply(remoteId, new KnowledgeAutoTuneModels.ApplyTuneRequest()));

            // Reject eval dataset save & generate
            assertThrowsIllegalArg(() -> kb.getEvalDatasetStore().saveEvalDataset(remoteId, new KnowledgeEvalDatasetStore.EvalDatasetSaveRequest()));
            assertThrowsIllegalArg(() -> kb.getEvalDatasetStore().generateEvalDataset(remoteId, Integer.valueOf(4), true));

            // Reject distill preview & commit
            KnowledgeDistillModels.DistillPreviewRequest pr = new KnowledgeDistillModels.DistillPreviewRequest();
            pr.datasetId = remoteId;
            pr.turns = Arrays.asList(
                    new KnowledgeDistillModels.ConversationTurn("user", "Question?"),
                    new KnowledgeDistillModels.ConversationTurn("assistant", "Answer.")
            );
            assertThrowsIllegalArg(() -> kb.getDistillService().preview(pr));

            KnowledgeDistillModels.DistillCommitRequest cr = new KnowledgeDistillModels.DistillCommitRequest();
            cr.datasetId = remoteId;
            KnowledgeDistillModels.DistillCandidateView c = new KnowledgeDistillModels.DistillCandidateView();
            c.question = "Q";
            c.canonicalAnswer = "A";
            cr.candidates = Collections.singletonList(c);
            assertThrowsIllegalArg(() -> kb.getDistillService().commit(cr));
        }
    }

    private static KnowledgeDatasetModels.DatasetView createLocalDataset(KnowledgeBaseService kb, String name) throws Exception {
        KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
        req.name = name;
        req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
        return kb.createDataset(req);
    }

    private static void seedOpsCorpusAndGoldenEval(KnowledgeBaseService kb, String dsId) throws Exception {
        kb.upsertInlineNote(dsId, "doc-retry", "Retry Policy",
                "# Retry Policy\n\nCircuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds before half-open probes.",
                null);
        kb.upsertInlineNote(dsId, "doc-cache", "Cache Architecture",
                "# Redis Cache\n\nSession tokens are cached in Redis with a 900 second TTL and evicted via allkeys-lru.",
                null);
        kb.upsertInlineNote(dsId, "doc-deploy", "Canary Deployment",
                "# Canary Rollout\n\nCanary deployments shift 10 percent traffic for 15 minutes and rollback if HTTP 5xx exceeds 1 percent.",
                null);

        KnowledgeEvalDatasetStore.EvalDatasetSaveRequest save = new KnowledgeEvalDatasetStore.EvalDatasetSaveRequest();
        save.name = "Ops Golden Eval";
        save.version = "1.0";
        save.cases = Arrays.asList(
                EvalCase.builder().caseId("q1").query("circuit breaker cooldown seconds")
                        .expectedDocIds(Collections.singletonList("doc-retry"))
                        .mustContain(Collections.singletonList("30 seconds")).build(),
                EvalCase.builder().caseId("q2").query("Redis session token TTL eviction")
                        .expectedDocIds(Collections.singletonList("doc-cache"))
                        .mustContain(Collections.singletonList("900")).build(),
                EvalCase.builder().caseId("q3").query("canary deployment traffic rollback 5xx")
                        .expectedDocIds(Collections.singletonList("doc-deploy"))
                        .mustContain(Collections.singletonList("15 minutes")).build()
        );
        kb.getEvalDatasetStore().saveEvalDataset(dsId, save);
    }

    private static void appendExchange(FileSessionEventStore store, String sessId, String turnId, String user, String assistant) throws Exception {
        Map<String, Object> uPayload = new LinkedHashMap<String, Object>();
        uPayload.put("input", user);
        store.append(SessionEvent.builder()
                .sessionId(sessId).turnId(turnId).type(SessionEventType.USER_MESSAGE)
                .summary(user).payload(uPayload).timestamp(System.currentTimeMillis()).build());
        Map<String, Object> aPayload = new LinkedHashMap<String, Object>();
        aPayload.put("output", assistant);
        store.append(SessionEvent.builder()
                .sessionId(sessId).turnId(turnId).type(SessionEventType.ASSISTANT_MESSAGE)
                .summary(assistant).payload(aPayload).timestamp(System.currentTimeMillis()).build());
    }

    private static KnowledgeDistillModels.DistillCandidateView findCandidateContaining(
            List<KnowledgeDistillModels.DistillCandidateView> list, String keyword) {
        String lower = keyword.toLowerCase(Locale.ROOT);
        for (KnowledgeDistillModels.DistillCandidateView item : list) {
            String hay = ((item.question == null ? "" : item.question) + " " + (item.canonicalAnswer == null ? "" : item.canonicalAnswer))
                    .toLowerCase(Locale.ROOT);
            if (hay.contains(lower)) return item;
        }
        return null;
    }

    private static int countLeftoverTuneTempDirs() throws Exception {
        Path tmp = Paths.get(System.getProperty("java.io.tmpdir"));
        int count = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(tmp, "ai4j-kb-tune-*")) {
            for (Path ignored : ds) {
                count++;
            }
        }
        return count;
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void assertThrowsIllegalArg(ThrowingRunnable runnable) {
        try {
            runnable.run();
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        } catch (Exception other) {
            fail("Expected IllegalArgumentException but got: " + other);
        }
    }

    private static IChatService mockQaGeneratorChatService() {
        return new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion req) {
                return chatCompletion(req);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                String userPrompt = req.getMessages().get(req.getMessages().size() - 1).getContent().getText();
                String json = userPrompt.toLowerCase(Locale.ROOT).contains("redis")
                        ? "[{\"query\":\"What is the default Redis session cache TTL?\",\"referenceAnswer\":\"900 seconds with LRU eviction.\",\"mustContain\":[\"900 seconds\"],\"tags\":[\"cache\"],\"difficulty\":\"easy\"}]"
                        : "[{\"query\":\"How long does the circuit breaker cool down?\",\"referenceAnswer\":\"30 seconds after 5 timeouts.\",\"mustContain\":[\"30 seconds\"],\"tags\":[\"retry\"],\"difficulty\":\"easy\"}]";
                return responseWithText(json);
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion req, SseListener listener) {
            }

            @Override
            public void chatCompletionStream(ChatCompletion req, SseListener listener) {
            }
        };
    }

    private static IChatService mockJudgeChatService() {
        return new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion req) {
                return chatCompletion(req);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                return responseWithText("{\"faithfulnessScore\":0.92,\"contextRelevanceScore\":0.88,\"answerRelevanceScore\":0.90,\"reason\":\"Well grounded in retrieved chunk.\"}");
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

    private static IEmbeddingService deterministicEmbeddingService() {
        return new IEmbeddingService() {
            @Override
            public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embedding) {
                return embedding(embedding);
            }

            @Override
            public EmbeddingResponse embedding(Embedding embedding) {
                List<String> inputs = new ArrayList<String>();
                Object raw = embedding.getInput();
                if (raw instanceof List) {
                    for (Object o : (List<?>) raw) {
                        inputs.add(o == null ? "" : String.valueOf(o));
                    }
                } else if (raw != null) {
                    inputs.add(String.valueOf(raw));
                }
                List<EmbeddingObject> objs = new ArrayList<EmbeddingObject>(inputs.size());
                for (int i = 0; i < inputs.size(); i++) {
                    EmbeddingObject eo = new EmbeddingObject();
                    eo.setIndex(Integer.valueOf(i));
                    eo.setEmbedding(hashVector(inputs.get(i)));
                    objs.add(eo);
                }
                EmbeddingResponse resp = new EmbeddingResponse();
                resp.setData(objs);
                return resp;
            }
        };
    }

    private static List<Float> hashVector(String text) {
        float[] vec = new float[8];
        String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (lower.contains("circuit") || lower.contains("timeout") || lower.contains("cooldown") || lower.contains("retry")) vec[0] += 1.0f;
        if (lower.contains("redis") || lower.contains("cache") || lower.contains("ttl") || lower.contains("lru")) vec[1] += 1.0f;
        if (lower.contains("canary") || lower.contains("rollback") || lower.contains("5xx") || lower.contains("traffic")) vec[2] += 1.0f;
        byte[] bytes = lower.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < bytes.length; i++) {
            vec[3 + (i % 5)] += ((bytes[i] & 0xFF) % 13) / 100.0f;
        }
        float norm = 0.0f;
        for (float f : vec) norm += f * f;
        norm = norm == 0.0f ? 1.0f : (float) Math.sqrt(norm);
        List<Float> out = new ArrayList<Float>(vec.length);
        for (float f : vec) out.add(Float.valueOf(f / norm));
        return out;
    }
}
