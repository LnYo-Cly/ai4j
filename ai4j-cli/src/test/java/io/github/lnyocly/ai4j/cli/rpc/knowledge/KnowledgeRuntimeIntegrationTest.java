package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Integration tests covering Slice 2 Knowledge Base runtime, negative controls #1-#4,
 * BM25 unconfigured-embedding degradation, manifest secret/path hard gate, linked folder
 * safety ignores + incremental sync, inline notes, live preview, and atomic shadow reindex.
 */
public class KnowledgeRuntimeIntegrationTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private KnowledgeBaseService createService(Path knowledgeRoot, Path workspace) {
        KnowledgeStorageContext ctx = new KnowledgeStorageContext(knowledgeRoot, workspace);
        DocumentParserService parser = new DocumentParserService(workspace);
        return new KnowledgeBaseService(ctx, parser, Collections.<String, String>emptyMap());
    }

    /**
     * Negative Control #1:
     * With NO Embedding configured, create a local dataset, import Markdown + PDF,
     * and verify BM25 search returns hits with startOffset/endOffset and RagTrace.
     */
    @Test
    public void testUnconfiguredEmbeddingDegradesToBm25ForMarkdownAndPdf() throws Exception {
        Path knowledgeRoot = temp.newFolder("kb-home-1").toPath();
        Path workspace = temp.newFolder("ws-1").toPath();
        try (KnowledgeBaseService service = createService(knowledgeRoot, workspace)) {
            assertFalse(service.getRagModelsConfig().isEmbeddingConfigured());

            KnowledgeBaseService.CreateDatasetRequest createReq = new KnowledgeBaseService.CreateDatasetRequest();
            createReq.name = "Local Docs";
            createReq.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            KnowledgeDatasetModels.DatasetView ds = service.createDataset(createReq);
            assertEquals("LEXICAL_ONLY", ds.effectiveRetrievalMode);

            String md = "# Retry Policy Guide\n\nExponential backoff retries transient HTTP 429 and 503 failures safely.\n";
            IngestionResult mdRes = service.uploadDocument(ds.id, "retry-guide.md", "Retry Guide", "doc-md", md, null, "text/markdown");
            assertTrue(mdRes.getUpsertedCount() > 0);

            // Minimal valid uncompressed PDF with embedded text block
            byte[] pdfBytes = ("%PDF-1.4\n1 0 obj << /Type /Page >> endobj\nstream\nBT (Quantum Ledger Protocol Specification) Tj ET\nendstream\n%%EOF\n")
                    .getBytes(StandardCharsets.ISO_8859_1);
            String pdfB64 = Base64.getEncoder().encodeToString(pdfBytes);
            IngestionResult pdfRes = service.uploadDocument(ds.id, "quantum.pdf", "Quantum Spec", "doc-pdf", null, pdfB64, "application/pdf");
            assertTrue(pdfRes.getUpsertedCount() > 0);

            // Inspect document detail: normalized content + offsets
            Map<String, Object> mdDetail = service.getDocumentDetail(ds.id, "doc-md");
            assertNotNull(mdDetail);
            assertTrue(String.valueOf(mdDetail.get("normalizedContent")).contains("Exponential backoff"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> chunks = (List<Map<String, Object>>) mdDetail.get("chunks");
            assertFalse(chunks.isEmpty());
            assertNotNull(chunks.get(0).get("startOffset"));
            assertNotNull(chunks.get(0).get("endOffset"));
            assertTrue(((Number) chunks.get(0).get("endOffset")).intValue() > ((Number) chunks.get(0).get("startOffset")).intValue());

            // Search Markdown hit via pure BM25
            KnowledgeDatasetModels.SearchRequest searchMd = new KnowledgeDatasetModels.SearchRequest();
            searchMd.query = "exponential backoff HTTP 429";
            searchMd.datasetIds = Collections.singletonList(ds.id);
            searchMd.topK = Integer.valueOf(5);
            KnowledgeDatasetModels.SearchResponse respMd = service.search(searchMd);
            assertTrue(respMd.degradedToLexical);
            assertFalse(respMd.hits.isEmpty());
            assertEquals("doc-md", respMd.hits.get(0).documentId);
            assertNotNull(respMd.hits.get(0).startOffset);
            assertNotNull(respMd.hits.get(0).endOffset);
            assertNotNull(respMd.trace);

            // Search PDF hit via pure BM25
            KnowledgeDatasetModels.SearchRequest searchPdf = new KnowledgeDatasetModels.SearchRequest();
            searchPdf.query = "Quantum Ledger Protocol";
            searchPdf.datasetIds = Collections.singletonList(ds.id);
            KnowledgeDatasetModels.SearchResponse respPdf = service.search(searchPdf);
            assertFalse(respPdf.hits.isEmpty());
            assertEquals("doc-pdf", respPdf.hits.get(0).documentId);
            assertNotNull(respPdf.hits.get(0).startOffset);
            assertNotNull(respPdf.hits.get(0).endOffset);
        }
    }

    /**
     * Negative Control #2:
     * .ai4j/knowledge.json MUST reject plaintext sk-xxx tokens, Bearer secrets, and absolute paths,
     * while accepting workspace-relative paths + ${ENV_VAR} placeholders.
     */
    @Test
    public void testWorkspaceManifestRejectsPlaintextTokensAndAbsolutePaths() throws Exception {
        Path workspace = temp.newFolder("ws-manifest").toPath();
        WorkspaceKnowledgeManifest manifest = new WorkspaceKnowledgeManifest(workspace);

        // 1. Plaintext sk-xxx token rejected
        try {
            manifest.validateAndWriteRawJson("{\"schemaVersion\":1,\"datasets\":[{\"id\":\"r1\",\"name\":\"Corp\",\"remote\":{\"endpointUrl\":\"https://rag.corp/api/rag\",\"authEnvVar\":\"sk-proj-1234567890\"}}]}");
            fail("Expected plaintext sk- token to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("Rejected .ai4j/knowledge.json"));
        }

        // 2. Plaintext apiKey field rejected
        try {
            manifest.validateAndWriteRawJson("{\"schemaVersion\":1,\"datasets\":[{\"id\":\"r1\",\"apiKey\":\"hardcoded-secret\"}]}");
            fail("Expected plaintext apiKey field to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("Rejected .ai4j/knowledge.json"));
        }

        // 3. Windows absolute path rejected
        try {
            manifest.validateAndWriteRawJson("{\"schemaVersion\":1,\"datasets\":[{\"id\":\"w1\",\"relativePath\":\"C:\\\\Users\\\\alice\\\\docs\"}]}");
            fail("Expected Windows absolute path to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("absolute local path"));
        }

        // 4. POSIX absolute path rejected
        try {
            manifest.validateAndWriteRawJson("{\"schemaVersion\":1,\"datasets\":[{\"id\":\"w1\",\"relativePath\":\"/home/alice/docs\"}]}");
            fail("Expected POSIX absolute path to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("absolute local path"));
        }

        // 5. Path traversal rejected
        try {
            manifest.validateAndWriteRawJson("{\"schemaVersion\":1,\"datasets\":[{\"id\":\"w1\",\"relativePath\":\"../secrets\"}]}");
            fail("Expected path traversal to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains(".."));
        }

        // 6. Clean manifest with relativePath + ${ENV_VAR} succeeds
        String cleanJson = "{\"schemaVersion\":1,\"datasets\":[{\"id\":\"ws-docs\",\"name\":\"Docs\",\"scope\":\"WORKSPACE\",\"sourceType\":\"LINKED_FOLDER\",\"relativePath\":\"docs/guides\",\"remote\":{\"endpointUrl\":\"https://rag.corp/api/rag\",\"authEnvVar\":\"${CORP_RAG_TOKEN}\",\"readOnly\":true}}]}";
        manifest.validateAndWriteRawJson(cleanJson);
        assertTrue(manifest.exists());
        WorkspaceKnowledgeManifest.ManifestDocument loaded = manifest.load();
        assertEquals(1, loaded.datasets.size());
        assertEquals("docs/guides", loaded.datasets.get(0).relativePath);
        assertEquals("${CORP_RAG_TOKEN}", loaded.datasets.get(0).remote.authEnvVar);
    }

    /**
     * Negative Control #3:
     * Linked Folder scanner ignores .git/, node_modules/, target/, .gitignore matches, binaries,
     * and oversized files, and supports lightweight incremental diff + sync.
     */
    @Test
    public void testLinkedFolderIgnoresAndIncrementalSync() throws Exception {
        Path knowledgeRoot = temp.newFolder("kb-home-3").toPath();
        Path workspace = temp.newFolder("ws-3").toPath();
        Path linked = workspace.resolve("docs");
        Files.createDirectories(linked.resolve(".git"));
        Files.createDirectories(linked.resolve("node_modules/pkg"));
        Files.createDirectories(linked.resolve("target/classes"));
        Files.createDirectories(linked.resolve("drafts"));
        Files.createDirectories(linked.resolve("guides"));

        Files.write(linked.resolve(".gitignore"), "drafts/\n*.draft.md\n".getBytes(StandardCharsets.UTF_8));
        Files.write(linked.resolve("guides/arch.md"), "# Architecture\n\nZero-dependency local vector and lexical stores.\n".getBytes(StandardCharsets.UTF_8));
        Files.write(linked.resolve("guides/ops.txt"), "Runbook for production failover procedures.\n".getBytes(StandardCharsets.UTF_8));
        // Should be ignored:
        Files.write(linked.resolve(".git/HEAD.md"), "git internal".getBytes(StandardCharsets.UTF_8));
        Files.write(linked.resolve("node_modules/pkg/README.md"), "npm module".getBytes(StandardCharsets.UTF_8));
        Files.write(linked.resolve("target/classes/out.md"), "build output".getBytes(StandardCharsets.UTF_8));
        Files.write(linked.resolve("drafts/wip.md"), "gitignored dir".getBytes(StandardCharsets.UTF_8));
        Files.write(linked.resolve("notes.draft.md"), "gitignored glob".getBytes(StandardCharsets.UTF_8));
        Files.write(linked.resolve("guides/binary.txt"), new byte[]{0x41, 0x00, 0x42, 0x00});
        // Oversized file (> 1024 bytes threshold configured for this test)
        byte[] huge = new byte[2048];
        Arrays.fill(huge, (byte) 'a');
        Files.write(linked.resolve("guides/oversized.md"), huge);

        try (KnowledgeBaseService service = createService(knowledgeRoot, workspace)) {
            service.setFolderScanner(new LinkedFolderScanner(1024L));

            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.name = "Workspace Docs";
            req.scope = KnowledgeDatasetModels.DatasetScope.WORKSPACE;
            req.manifestRelativePath = "docs";
            req.persistToManifest = true;
            KnowledgeDatasetModels.DatasetView ds = service.createDataset(req);

            KnowledgeDatasetModels.SyncStatus st0 = service.getSyncStatus(ds.id);
            assertEquals(2, st0.addedCount);
            assertEquals(2, st0.dirtyCount);
            assertTrue(st0.added.contains("guides/arch.md"));
            assertTrue(st0.added.contains("guides/ops.txt"));
            assertTrue(st0.skippedCount >= 5);

            List<KnowledgeDatasetModels.ProgressEvent> events = new ArrayList<KnowledgeDatasetModels.ProgressEvent>();
            Map<String, Object> syncRes1 = service.syncLinkedFolder(ds.id, events::add);
            assertEquals(Integer.valueOf(2), syncRes1.get("indexedCount"));
            assertFalse(events.isEmpty());
            assertEquals("completed", events.get(events.size() - 1).stage);

            // Second status check -> 0 dirty
            assertEquals(0, service.getSyncStatus(ds.id).dirtyCount);

            // Mutate: modify ops.txt, delete arch.md, add faq.md
            Files.write(linked.resolve("guides/ops.txt"), "Updated runbook with canary rollback checklist.\n".getBytes(StandardCharsets.UTF_8));
            Files.delete(linked.resolve("guides/arch.md"));
            Files.write(linked.resolve("guides/faq.md"), "# FAQ\n\nFrequently asked questions about deployment.\n".getBytes(StandardCharsets.UTF_8));

            KnowledgeDatasetModels.SyncStatus st1 = service.getSyncStatus(ds.id);
            assertEquals(1, st1.addedCount);
            assertEquals(1, st1.modifiedCount);
            assertEquals(1, st1.deletedCount);
            assertEquals(3, st1.dirtyCount);

            Map<String, Object> syncRes2 = service.syncLinkedFolder(ds.id, null);
            assertEquals(Integer.valueOf(2), syncRes2.get("indexedCount"));
            assertEquals(Integer.valueOf(1), syncRes2.get("deletedCount"));
            assertEquals(0, service.getSyncStatus(ds.id).dirtyCount);

            // Verify deleted doc no longer matches and updated/added docs do match
            KnowledgeDatasetModels.SearchRequest s1 = new KnowledgeDatasetModels.SearchRequest();
            s1.query = "canary rollback checklist";
            s1.datasetIds = Collections.singletonList(ds.id);
            assertFalse(service.search(s1).hits.isEmpty());
        }
    }

    /**
     * Negative Control #4:
     * Retrieval-only updates hot-apply without reindex; ingestion chunker changes set reindexRequired;
     * a simulated failure during shadow reindex leaves the live index 100% intact and searchable;
     * subsequent clean shadow reindex succeeds and clears reindexRequired.
     */
    @Test
    public void testHotRetrievalVsShadowReindexWithFailurePreservesLiveIndex() throws Exception {
        Path knowledgeRoot = temp.newFolder("kb-home-4").toPath();
        Path workspace = temp.newFolder("ws-4").toPath();
        try (KnowledgeBaseService service = createService(knowledgeRoot, workspace)) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.name = "Shadow Test KB";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            KnowledgeDatasetModels.DatasetView ds = service.createDataset(req);

            String longDoc = "# Section Alpha\n\n"
                    + "Alpha turbine maintenance schedule requires inspecting bearing clearance every 500 hours.\n\n"
                    + "# Section Beta\n\n"
                    + "Beta coolant pressure must remain between 3.2 and 4.0 bar during full load.\n";
            service.uploadDocument(ds.id, "manual.md", "Turbine Manual", "doc-manual", longDoc, null, "text/markdown");

            // 1. Pure retrieval tuning -> hot-reload, NO reindex required
            KnowledgeBaseService.UpdateDatasetRequest retrievalUpdate = new KnowledgeBaseService.UpdateDatasetRequest();
            retrievalUpdate.profile = RagPipelineProfile.builder().topK(Integer.valueOf(8)).confidenceThreshold(Float.valueOf(0.15f)).build();
            KnowledgeDatasetModels.DatasetView afterHot = service.updateDataset(ds.id, retrievalUpdate);
            assertFalse(afterHot.reindexRequired);

            // 2. Ingestion-side change -> flags reindexRequired
            KnowledgeBaseService.UpdateDatasetRequest ingestionUpdate = new KnowledgeBaseService.UpdateDatasetRequest();
            ingestionUpdate.preset = RagPipelineProfile.Preset.TECH_DOC;
            ingestionUpdate.profile = RagPipelineProfile.builder()
                    .chunker(RagPipelineProfile.ChunkerStrategy.PARENT_CHILD)
                    .chunkSize(Integer.valueOf(200))
                    .chunkOverlap(Integer.valueOf(20))
                    .build();
            KnowledgeDatasetModels.DatasetView afterIngestEdit = service.updateDataset(ds.id, ingestionUpdate);
            assertTrue(afterIngestEdit.reindexRequired);

            // 3. Simulated failure during shadow reindex -> live index MUST stay intact & searchable!
            service.setShadowFaultInjector(new KnowledgeExecutionEngine.ShadowFaultInjector() {
                @Override
                public void beforeDocument(String datasetId, String documentId, int index) throws Exception {
                    throw new IOException("Simulated shadow rebuild crash");
                }
                @Override
                public void beforeSwap(String datasetId) {
                }
            });
            List<KnowledgeDatasetModels.ProgressEvent> failedEvents = new ArrayList<KnowledgeDatasetModels.ProgressEvent>();
            try {
                service.reindexDatasetShadow(ds.id, failedEvents::add, new AtomicBoolean(false));
                fail("Expected simulated failure during shadow rebuild");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("Simulated shadow rebuild crash"));
            }
            assertEquals("failed", failedEvents.get(failedEvents.size() - 1).stage);
            assertTrue(service.getDataset(ds.id).reindexRequired);

            // Verify live index is 100% intact and queryable after failed shadow rebuild
            KnowledgeDatasetModels.SearchRequest liveQuery = new KnowledgeDatasetModels.SearchRequest();
            liveQuery.query = "bearing clearance 500 hours";
            liveQuery.datasetIds = Collections.singletonList(ds.id);
            KnowledgeDatasetModels.SearchResponse liveAfterFail = service.search(liveQuery);
            assertFalse(liveAfterFail.hits.isEmpty());
            assertEquals("doc-manual", liveAfterFail.hits.get(0).documentId);

            // 4. Clear fault injector -> shadow rebuild succeeds atomically
            service.setShadowFaultInjector(null);
            List<KnowledgeDatasetModels.ProgressEvent> okEvents = new ArrayList<KnowledgeDatasetModels.ProgressEvent>();
            Map<String, Object> rebuildOut = service.reindexDatasetShadow(ds.id, okEvents::add, new AtomicBoolean(false));
            assertEquals(Boolean.FALSE, rebuildOut.get("reindexRequired"));
            assertFalse(service.getDataset(ds.id).reindexRequired);
            assertEquals("completed", okEvents.get(okEvents.size() - 1).stage);
            assertFalse(service.search(liveQuery).hits.isEmpty());
        }
    }

    @Test
    public void testInlineNotesAndNonMutatingLivePreview() throws Exception {
        Path knowledgeRoot = temp.newFolder("kb-home-5").toPath();
        Path workspace = temp.newFolder("ws-5").toPath();
        try (KnowledgeBaseService service = createService(knowledgeRoot, workspace)) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.name = "Notes KB";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            req.sourceType = KnowledgeDatasetModels.DatasetSourceType.INLINE_NOTE;
            KnowledgeDatasetModels.DatasetView ds = service.createDataset(req);

            IngestionResult created = service.upsertInlineNote(
                    ds.id, "note-1", "Deployment Notes",
                    "# Deploy\n\nAlways run smoke tests against staging before promoting to production.",
                    Arrays.asList("ops", "release"));
            assertEquals("note-1", created.getDocument().getDocumentId());

            // Non-mutating live preview with custom chunker
            Map<String, Object> preview = service.previewDocumentChunks(
                    ds.id, "note-1", null, null, null,
                    RagPipelineProfile.Preset.TECH_DOC,
                    RagPipelineProfile.builder().chunkSize(Integer.valueOf(80)).chunkOverlap(Integer.valueOf(10)).build());
            assertTrue(((Number) preview.get("chunkCount")).intValue() > 0);
            assertFalse(service.getDataset(ds.id).reindexRequired);

            // Update note -> replaces old content
            service.upsertInlineNote(
                    ds.id, "note-1", "Deployment Notes v2",
                    "# Deploy v2\n\nBlue-green canary verification is mandatory before traffic shift.",
                    Collections.singletonList("ops"));

            KnowledgeDatasetModels.SearchRequest s = new KnowledgeDatasetModels.SearchRequest();
            s.query = "Blue-green canary verification";
            s.datasetIds = Collections.singletonList(ds.id);
            KnowledgeDatasetModels.SearchResponse res = service.search(s);
            assertFalse(res.hits.isEmpty());
            assertEquals("note-1", res.hits.get(0).documentId);
        }
    }
}
