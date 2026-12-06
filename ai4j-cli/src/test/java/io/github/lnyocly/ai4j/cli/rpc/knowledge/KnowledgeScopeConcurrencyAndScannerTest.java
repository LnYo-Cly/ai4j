package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.eval.EvalCase;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocument;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Positive-control regression suite covering:
 * <ul>
 *   <li>{@code CLI-P1-1}: Scope-isolated Wiki / Eval / Auto-Tune / Remote credentials + legacy
 *       read-only flat fallback + reserved {@code datasetId} rejection;</li>
 *   <li>{@code CLI-P1-2} &amp; {@code CLI-P1-4}: Shadow rebuild atomic {@code mediaStore} swap and
 *       {@code ingestLexicalOnly} stale vector cleanup;</li>
 *   <li>{@code CLI-P1-3}: Per-dataset {@code ReentrantLock} concurrency serialization and Wiki
 *       {@code compile} vs {@code updatePage} {@code humanEdited} preservation;</li>
 *   <li>{@code CLI-P1-5} &amp; {@code CLI-P1-6}: {@link LinkedFolderScanner} workspace
 *       {@code .gitignore} scoping, {@code dirOnly}, nested no-slash patterns, and {@code readOnly}
 *       linked-folder sync deletion.</li>
 * </ul>
 */
public class KnowledgeScopeConcurrencyAndScannerTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testCrossWorkspaceScopeIsolationReservedIdsAndLegacyReadOnlyFallback() throws Exception {
        Path kbHome = temp.newFolder("kb-scope").toPath();
        Path wsA = temp.newFolder("ws-alpha").toPath();
        Path wsB = temp.newFolder("ws-beta").toPath();

        SharedPersonalKnowledgeContext sharedPersonal = new SharedPersonalKnowledgeContext(kbHome);
        KnowledgeStorageContext storageA = new KnowledgeStorageContext(kbHome, wsA, sharedPersonal);
        KnowledgeStorageContext storageB = new KnowledgeStorageContext(kbHome, wsB, sharedPersonal);

        try (KnowledgeBaseService kbA = new KnowledgeBaseService(storageA, new DocumentParserService(wsA), Collections.<String, String>emptyMap());
             KnowledgeBaseService kbB = new KnowledgeBaseService(storageB, new DocumentParserService(wsB), Collections.<String, String>emptyMap())) {

            // 1. Positive control: reserved datasetIds MUST be rejected on creation & direct resolution
            for (String reserved : Arrays.asList("personal", "Personal", "workspaces", "eval", "sources", "vectors", "../escape")) {
                KnowledgeBaseService.CreateDatasetRequest bad = new KnowledgeBaseService.CreateDatasetRequest();
                bad.id = reserved;
                bad.name = "Bad " + reserved;
                bad.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
                try {
                    kbA.createDataset(bad);
                    fail("Expected reserved datasetId to be rejected: " + reserved);
                } catch (IllegalArgumentException expected) {
                    assertNotNull(expected.getMessage());
                }
                try {
                    kbA.getWikiService().getStore().resolveWikiDir(reserved);
                    fail("Expected WikiStore to reject reserved datasetId: " + reserved);
                } catch (IllegalArgumentException expected) {
                    assertNotNull(expected.getMessage());
                }
                try {
                    kbA.getEvalDatasetStore().resolveEvalFile(reserved);
                    fail("Expected EvalDatasetStore to reject reserved datasetId: " + reserved);
                } catch (IllegalArgumentException expected) {
                    assertNotNull(expected.getMessage());
                }
            }

            // 2. Same datasetId across Workspace A and Workspace B: Wiki / Eval / AutoTune / Remote creds isolated
            KnowledgeBaseService.CreateDatasetRequest reqA = new KnowledgeBaseService.CreateDatasetRequest();
            reqA.id = "team-docs";
            reqA.name = "Alpha Docs";
            reqA.scope = KnowledgeDatasetModels.DatasetScope.WORKSPACE;
            kbA.createDataset(reqA);
            kbA.upsertInlineNote("team-docs", "d1", "Alpha Guide", "# Alpha\n\nAlpha timeout is 15s.", null);

            KnowledgeBaseService.CreateDatasetRequest reqB = new KnowledgeBaseService.CreateDatasetRequest();
            reqB.id = "team-docs";
            reqB.name = "Beta Docs";
            reqB.scope = KnowledgeDatasetModels.DatasetScope.WORKSPACE;
            kbB.createDataset(reqB);
            kbB.upsertInlineNote("team-docs", "d1", "Beta Guide", "# Beta\n\nBeta timeout is 45s.", null);

            // Distinct Wiki edits
            Map<String, Object> editA = new LinkedHashMap<String, Object>();
            editA.put("title", "Alpha Wiki Page");
            editA.put("markdownBody", "Alpha-only wiki body.");
            kbA.getWikiService().updatePage("team-docs", "overview", editA);

            Map<String, Object> editB = new LinkedHashMap<String, Object>();
            editB.put("title", "Beta Wiki Page");
            editB.put("markdownBody", "Beta-only wiki body.");
            kbB.getWikiService().updatePage("team-docs", "overview", editB);

            // Distinct Eval datasets & tune reports
            KnowledgeEvalDatasetStore.EvalDatasetSaveRequest evalA = new KnowledgeEvalDatasetStore.EvalDatasetSaveRequest();
            evalA.name = "Alpha Eval";
            evalA.cases = Collections.singletonList(EvalCase.builder().caseId("ca").query("Alpha timeout?").build());
            kbA.getEvalDatasetStore().saveEvalDataset("team-docs", evalA);
            KnowledgeAutoTuneModels.AutoTuneReport tuneA = new KnowledgeAutoTuneModels.AutoTuneReport();
            tuneA.datasetId = "team-docs";
            kbA.getEvalDatasetStore().saveLastTuneReport("team-docs", tuneA);

            KnowledgeEvalDatasetStore.EvalDatasetSaveRequest evalB = new KnowledgeEvalDatasetStore.EvalDatasetSaveRequest();
            evalB.name = "Beta Eval";
            evalB.cases = Collections.singletonList(EvalCase.builder().caseId("cb").query("Beta timeout?").build());
            kbB.getEvalDatasetStore().saveEvalDataset("team-docs", evalB);
            KnowledgeAutoTuneModels.AutoTuneReport tuneB = new KnowledgeAutoTuneModels.AutoTuneReport();
            tuneB.datasetId = "team-docs";
            kbB.getEvalDatasetStore().saveLastTuneReport("team-docs", tuneB);

            // Distinct Remote credentials under same remote datasetId
            KnowledgeBaseService.CreateDatasetRequest remA = new KnowledgeBaseService.CreateDatasetRequest();
            remA.id = "corp-kb";
            remA.name = "Corp A";
            remA.scope = KnowledgeDatasetModels.DatasetScope.REMOTE;
            remA.remote = new KnowledgeDatasetModels.RemoteConfig();
            remA.remote.endpointUrl = "https://rag-a.example.com/api/rag";
            remA.remoteBearerToken = "token-alpha-111";
            kbA.createDataset(remA);

            KnowledgeBaseService.CreateDatasetRequest remB = new KnowledgeBaseService.CreateDatasetRequest();
            remB.id = "corp-kb";
            remB.name = "Corp B";
            remB.scope = KnowledgeDatasetModels.DatasetScope.REMOTE;
            remB.remote = new KnowledgeDatasetModels.RemoteConfig();
            remB.remote.endpointUrl = "https://rag-b.example.com/api/rag";
            remB.remoteBearerToken = "token-beta-222";
            kbB.createDataset(remB);

            assertEquals("token-alpha-111", storageA.getCredentialsStore()
                    .getToken(KnowledgeDatasetModels.DatasetScope.REMOTE, storageA.getRepoHash(), "corp-kb"));
            assertEquals("token-beta-222", storageB.getCredentialsStore()
                    .getToken(KnowledgeDatasetModels.DatasetScope.REMOTE, storageB.getRepoHash(), "corp-kb"));

            // Delete Workspace A datasets -> Workspace B artifacts & credentials MUST remain intact!
            assertTrue(kbA.deleteDataset("team-docs"));
            assertTrue(kbA.deleteDataset("corp-kb"));

            Map<String, Object> betaPage = kbB.getWikiService().getPage("team-docs", "overview", false);
            assertNotNull("Deleting Workspace A dataset must NOT remove Workspace B Wiki", betaPage);
            assertTrue(String.valueOf(betaPage.get("markdownBody")).contains("Beta-only wiki body"));
            assertEquals("Beta Eval", kbB.getEvalDatasetStore().getEvalDataset("team-docs").name);
            assertNotNull("Workspace B tune report must remain intact",
                    kbB.getEvalDatasetStore().getLastTuneReport("team-docs"));
            assertEquals("token-beta-222", storageB.getCredentialsStore()
                    .getToken(KnowledgeDatasetModels.DatasetScope.REMOTE, storageB.getRepoHash(), "corp-kb"));

            // 3. Read-only legacy flat fallback for Wiki, Eval, and Credentials
            KnowledgeBaseService.CreateDatasetRequest legacyReq = new KnowledgeBaseService.CreateDatasetRequest();
            legacyReq.id = "legacy-ds";
            legacyReq.name = "Legacy DS";
            legacyReq.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            kbA.createDataset(legacyReq);

            // Seed legacy flat wiki under <kbHome>/legacy-ds/wiki/
            Path legacyWikiDir = kbHome.resolve("legacy-ds").resolve("wiki");
            Files.createDirectories(legacyWikiDir.resolve("pages"));
            Files.write(legacyWikiDir.resolve("INDEX.md"), "# Legacy Index\n".getBytes(StandardCharsets.UTF_8));
            Files.write(legacyWikiDir.resolve("pages").resolve("intro.md"),
                    "---\ntitle: Legacy Intro\n---\n\nLegacy flat wiki content.\n".getBytes(StandardCharsets.UTF_8));
            KnowledgeWikiModels.WikiManifest legacyManifest = KnowledgeWikiModels.WikiManifest.builder()
                    .datasetId("legacy-ds")
                    .datasetName("Legacy DS")
                    .wikiRevision(3)
                    .pages(Collections.singletonList(KnowledgeWikiModels.WikiPageMeta.builder()
                            .slug("intro").title("Legacy Intro").build()))
                    .build();
            Files.write(legacyWikiDir.resolve("manifest.json"),
                    io.github.lnyocly.ai4j.cli.CliJson.toPrettyJsonBytes(legacyManifest));

            // Seed legacy flat eval under <kbHome>/eval/legacy-ds.json
            Path legacyEvalFile = kbHome.resolve("eval").resolve("legacy-ds.json");
            Files.createDirectories(legacyEvalFile.getParent());
            Files.write(legacyEvalFile,
                    "{\"datasetId\":\"legacy-ds\",\"name\":\"Legacy Flat Eval\",\"version\":\"1.0\",\"cases\":[{\"caseId\":\"lc1\",\"query\":\"legacy?\"}]}"
                            .getBytes(StandardCharsets.UTF_8));

            // Seed legacy flat credential key
            storageA.getCredentialsStore().saveToken("legacy-remote", "legacy-flat-token");

            assertTrue(kbA.getWikiService().getStore().exists(KnowledgeDatasetModels.DatasetScope.PERSONAL, "legacy-ds"));
            assertEquals(3, kbA.getWikiService().getCurrentWikiRevision("legacy-ds"));
            assertEquals("Legacy Flat Eval", kbA.getEvalDatasetStore().getEvalDataset("legacy-ds").name);
            assertEquals("legacy-flat-token", storageA.getCredentialsStore()
                    .getToken(KnowledgeDatasetModels.DatasetScope.REMOTE, storageA.getRepoHash(), "legacy-remote"));
        }
    }

    @Test
    public void testShadowRebuildSwapsMediaAssetsAndIngestLexicalOnlyClearsStaleVectors() throws Exception {
        Path kbHome = temp.newFolder("kb-shadow-media").toPath();
        Path ws = temp.newFolder("ws-shadow-media").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        final byte[] pngBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};

        DocumentParserLoaderAdapter mediaInjectingLoader = new DocumentParserLoaderAdapter(new DocumentParserService(ws)) {
            @Override
            public LoadedDocument load(IngestionSource source) throws Exception {
                LoadedDocument base = super.load(source);
                MediaAsset asset = MediaAsset.builder()
                        .assetId("img-diagram-1")
                        .fileName("diagram.png")
                        .kind("image")
                        .mimeType("image/png")
                        .bytes(pngBytes)
                        .caption("Architecture diagram")
                        .build();
                return base.toBuilder().assets(Collections.singletonList(asset)).build();
            }
        };

        KnowledgeExecutionEngine engine = new KnowledgeExecutionEngine(mediaInjectingLoader);
        KnowledgeStorageContext.ScopeStores stores = storage.getPersonalStores();
        IEmbeddingService stubEmb = new StubEmbeddingService();

        // Preserve unrelated dataset's media asset to verify isolation during replaceDatasetFrom
        stores.mediaStore.save(MediaAsset.builder()
                .assetId("other-ds-asset")
                .dataset("other-ds")
                .documentId("doc-other")
                .mimeType("image/png")
                .bytes(new byte[]{9, 8, 7})
                .build());

        RagDocument doc = RagDocument.builder()
                .documentId("doc-arch")
                .title("Arch")
                .sourceName("arch.md")
                .build();
        IngestionSource source = IngestionSource.builder()
                .name("arch.md")
                .content("# Architecture\n\nSystem topology overview with diagram.")
                .build();

        // 1. Shadow rebuild in dense mode -> must swap mediaStore atomically BEFORE deleting shadowBase
        KnowledgeExecutionEngine.ShadowRebuildOutcome outcome = engine.shadowRebuild(
                stores,
                "media-ds",
                Collections.singletonList(new KnowledgeExecutionEngine.ReindexInput(doc, source)),
                RagPipelineProfile.autoRouting(),
                stubEmb,
                "stub-embed-v1",
                null,
                null,
                null
        );
        assertEquals(1, outcome.documentCount);
        assertTrue(outcome.hasVectors);
        assertTrue(stores.vectorStore.size("media-ds") > 0);

        MediaAsset swapped = stores.mediaStore.load("img-diagram-1");
        assertNotNull("Media asset built in shadowStore must be swapped into live mediaStore", swapped);
        assertArrayEquals(pngBytes, swapped.getBytes());
        assertEquals("media-ds", swapped.getDataset());
        assertNotNull("Other dataset media asset must remain untouched", stores.mediaStore.load("other-ds-asset"));

        // 2. CLI-P1-4: Overwriting the same doc in lexical-only mode MUST purge stale vectors for doc-arch
        RagPipelineProfile lexicalProfile = RagPipelineProfile.autoRouting().toBuilder()
                .retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                .build();
        IngestionSource updatedSource = IngestionSource.builder()
                .name("arch.md")
                .content("# Architecture Updated\n\nRewritten in lexical-only mode.")
                .build();
        engine.ingestDocument(stores, "media-ds", doc, updatedSource, lexicalProfile, null, null, true);

        assertEquals("Overwriting document in ingestLexicalOnly must delete stale vectors for doc-arch",
                0, stores.vectorStore.size("media-ds"));
    }

    @Test
    public void testPerDatasetConcurrencyLockAndWikiCompilePreservesConcurrentHumanEdit() throws Exception {
        Path kbHome = temp.newFolder("kb-conc").toPath();
        Path ws = temp.newFolder("ws-conc").toPath();
        Path linkedDir = temp.newFolder("linked-conc").toPath();
        Files.write(linkedDir.resolve("a.md"), "# Doc A\n\nInitial content.".getBytes(StandardCharsets.UTF_8));
        Files.write(linkedDir.resolve("b.md"), "# Doc B\n\nSecond doc content.".getBytes(StandardCharsets.UTF_8));

        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, ws);
        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(ws), Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "conc-ds";
            req.name = "Concurrent DS";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            req.linkedFolderPath = linkedDir.toString();
            kb.createDataset(req);

            // Concurrent sync + upload + note + dirty view + reindex on the SAME dataset -> zero CME / errors
            ExecutorService pool = Executors.newFixedThreadPool(4);
            try {
                List<Future<?>> futures = new ArrayList<Future<?>>();
                for (int i = 0; i < 4; i++) {
                    final int idx = i;
                    futures.add(pool.submit(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                kb.syncLinkedFolder("conc-ds", null);
                                kb.upsertInlineNote("conc-ds", "note-" + idx, "Note " + idx,
                                        "Concurrent note body " + idx, null);
                                kb.getDataset("conc-ds");
                                kb.getSyncStatus("conc-ds");
                                if (idx == 0) {
                                    kb.reindexDatasetShadow("conc-ds", null, null);
                                }
                            } catch (Exception ex) {
                                throw new RuntimeException(ex);
                            }
                        }
                    }));
                }
                for (Future<?> f : futures) {
                    f.get(30L, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            // Wiki compile vs concurrent updatePage: human edit made mid-compile MUST NOT be overwritten
            final CountDownLatch llmEntered = new CountDownLatch(1);
            final CountDownLatch allowLlmReturn = new CountDownLatch(1);
            kb.setChatServiceOverride(new StubChatService() {
                @Override
                public ChatCompletionResponse chatCompletion(ChatCompletion request) {
                    llmEntered.countDown();
                    try {
                        allowLlmReturn.await(15L, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                    String json = "{\"pages\":["
                            + "{\"slug\":\"retry-policy\",\"title\":\"Retry Policy\",\"summary\":\"LLM summary\","
                            + "\"markdownBody\":\"LLM stale overwrite content.\",\"outboundLinks\":[],\"sourceDocIds\":[\"note-0\"]},"
                            + "{\"slug\":\"sla-guide\",\"title\":\"SLA Guide\",\"summary\":\"New LLM page\","
                            + "\"markdownBody\":\"Freshly compiled SLA page.\",\"outboundLinks\":[],\"sourceDocIds\":[\"note-0\"]}"
                            + "]}";
                    return wrapChatResponse(request.getModel(), json);
                }
            }, "mock-wiki-llm");

            final AtomicReference<Map<String, Object>> compileOut = new AtomicReference<Map<String, Object>>();
            final AtomicReference<Throwable> compileErr = new AtomicReference<Throwable>();
            Thread compilerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        compileOut.set(kb.getWikiService().compile("conc-ds", false, "en", null, null));
                    } catch (Throwable ex) {
                        compileErr.set(ex);
                    }
                }
            }, "wiki-compile-race");
            compilerThread.start();

            assertTrue("Compile should reach mock LLM", llmEntered.await(15L, TimeUnit.SECONDS));

            // Perform concurrent human edit while LLM compilation is still running
            Map<String, Object> humanPayload = new LinkedHashMap<String, Object>();
            humanPayload.put("title", "Retry Policy (Human Verified)");
            humanPayload.put("markdownBody", "HUMAN EDITED DURING COMPILE - DO NOT OVERWRITE.");
            kb.getWikiService().updatePage("conc-ds", "retry-policy", humanPayload);

            allowLlmReturn.countDown();
            compilerThread.join(15_000L);
            assertNull("Compile must not fail: " + compileErr.get(), compileErr.get());
            assertNotNull(compileOut.get());

            Map<String, Object> retryPage = kb.getWikiService().getPage("conc-ds", "retry-policy", false);
            assertNotNull(retryPage);
            assertEquals(Boolean.TRUE, retryPage.get("humanEdited"));
            assertTrue("Concurrent human edit must survive compile commit",
                    String.valueOf(retryPage.get("markdownBody")).contains("HUMAN EDITED DURING COMPILE"));

            Map<String, Object> slaPage = kb.getWikiService().getPage("conc-ds", "sla-guide", false);
            assertNotNull("Non-conflicting LLM compiled page must also be saved", slaPage);
            assertTrue(String.valueOf(slaPage.get("markdownBody")).contains("Freshly compiled SLA page"));
        }
    }

    @Test
    public void testLinkedFolderScannerGitIgnoreRulesAndReadOnlySyncDelete() throws Exception {
        Path ws = temp.newFolder("ws-git").toPath();
        Files.write(ws.resolve(".gitignore"), "*.md\ndocs/\n/subdocs/secret.txt\n".getBytes(StandardCharsets.UTF_8));

        // 1. External PERSONAL folder outside workspace MUST NOT inherit workspace .gitignore
        Path externalVault = temp.newFolder("external-vault").toPath();
        Files.createDirectories(externalVault.resolve("docs"));
        Files.write(externalVault.resolve("keep.md"), "# Keep External\n".getBytes(StandardCharsets.UTF_8));
        Files.write(externalVault.resolve("docs").resolve("guide.md"), "# Guide External\n".getBytes(StandardCharsets.UTF_8));

        LinkedFolderScanner scanner = new LinkedFolderScanner();
        LinkedFolderScanner.ScanDiff extDiff = scanner.scanDiff(externalVault, ws, null);
        assertEquals("External folder must ignore workspace .gitignore", 2, extDiff.added.size());

        // 2. dirOnly rule & nested .gitignore without '/' matching deeper subdirs
        Path localDir = temp.newFolder("nested-ignore-root").toPath();
        Files.write(localDir.resolve(".gitignore"), "notes.md/\n".getBytes(StandardCharsets.UTF_8));
        // Regular file named notes.md MUST NOT be ignored by dirOnly rule 'notes.md/'
        Files.write(localDir.resolve("notes.md"), "# Regular file named notes.md\n".getBytes(StandardCharsets.UTF_8));
        // Subdir with nested .gitignore containing '*.txt' (no slash -> matches deep) and '/root-only.md'
        Path sub = localDir.resolve("sub");
        Path deep = sub.resolve("deep");
        Path other = localDir.resolve("other");
        Files.createDirectories(deep);
        Files.createDirectories(other);
        Files.write(sub.resolve(".gitignore"), "*.txt\n/root-only.md\n".getBytes(StandardCharsets.UTF_8));
        Files.write(sub.resolve("a.txt"), "ignore direct".getBytes(StandardCharsets.UTF_8));
        Files.write(deep.resolve("b.txt"), "ignore deep".getBytes(StandardCharsets.UTF_8));
        Files.write(sub.resolve("root-only.md"), "ignore root only".getBytes(StandardCharsets.UTF_8));
        Files.write(deep.resolve("root-only.md"), "keep deep root-only".getBytes(StandardCharsets.UTF_8));
        Files.write(other.resolve("c.txt"), "keep sibling other/c.txt".getBytes(StandardCharsets.UTF_8));

        LinkedFolderScanner.ScanDiff nestedDiff = scanner.scanDiff(localDir, null, null);
        List<String> scannedPaths = new ArrayList<String>();
        for (LinkedFolderScanner.ScannedFile sf : nestedDiff.added) {
            scannedPaths.add(sf.relativePath);
        }
        assertTrue("dirOnly 'notes.md/' must NOT ignore regular file notes.md", scannedPaths.contains("notes.md"));
        assertFalse("Nested '*.txt' must ignore sub/a.txt", scannedPaths.contains("sub/a.txt"));
        assertFalse("Nested '*.txt' must ignore sub/deep/b.txt", scannedPaths.contains("sub/deep/b.txt"));
        assertFalse("Anchored '/root-only.md' must ignore sub/root-only.md", scannedPaths.contains("sub/root-only.md"));
        assertTrue("Anchored '/root-only.md' must NOT ignore sub/deep/root-only.md",
                scannedPaths.contains("sub/deep/root-only.md"));
        assertTrue("Nested sub/.gitignore must NOT leak into sibling other/c.txt",
                scannedPaths.contains("other/c.txt"));

        // 3. Workspace subdirectory DOES apply workspace .gitignore anchored to workspace root
        Path wsSubdocs = ws.resolve("subdocs");
        Files.createDirectories(wsSubdocs);
        Files.write(wsSubdocs.resolve("secret.txt"), "secret".getBytes(StandardCharsets.UTF_8));
        Files.write(wsSubdocs.resolve("public.txt"), "public".getBytes(StandardCharsets.UTF_8));
        LinkedFolderScanner.ScanDiff wsSubDiff = scanner.scanDiff(wsSubdocs, ws, null);
        assertEquals(1, wsSubDiff.added.size());
        assertEquals("public.txt", wsSubDiff.added.get(0).relativePath);

        // 4. CLI-P1-6: readOnly linked folder sync deletes vanished local files without IllegalStateException
        Path kbHome = temp.newFolder("kb-readonly-sync").toPath();
        Path roFolder = temp.newFolder("ro-folder").toPath();
        Path f1 = roFolder.resolve("first.md");
        Path f2 = roFolder.resolve("second.md");
        Files.write(f1, "# First\n\nContent one.".getBytes(StandardCharsets.UTF_8));
        Files.write(f2, "# Second\n\nContent two.".getBytes(StandardCharsets.UTF_8));

        KnowledgeStorageContext roStorage = new KnowledgeStorageContext(kbHome, ws);
        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                roStorage, new DocumentParserService(ws), Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest roReq = new KnowledgeBaseService.CreateDatasetRequest();
            roReq.id = "ro-linked";
            roReq.name = "ReadOnly Linked";
            roReq.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            roReq.linkedFolderPath = roFolder.toString();
            roReq.readOnly = true;
            kb.createDataset(roReq);

            Map<String, Object> firstSync = kb.syncLinkedFolder("ro-linked", null);
            assertEquals(Integer.valueOf(2), firstSync.get("indexedCount"));
            assertEquals(2, kb.listDocuments("ro-linked").size());

            // Direct user delete MUST still be rejected by readOnly guard
            String docIdToProtect = kb.listDocuments("ro-linked").get(0).getDocumentId();
            try {
                kb.deleteDocument("ro-linked", docIdToProtect);
                fail("Direct user deleteDocument must still fail on readOnly dataset");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("read-only"));
            }

            // Deleting local file on disk and syncing MUST succeed and prune the vanished doc
            Files.delete(f2);
            Map<String, Object> secondSync = kb.syncLinkedFolder("ro-linked", null);
            assertEquals(Integer.valueOf(1), secondSync.get("deletedCount"));
            assertEquals(1, kb.listDocuments("ro-linked").size());
        }
    }

    private static final class StubEmbeddingService implements IEmbeddingService {
        @Override
        public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
            return embedding(embeddingReq);
        }

        @Override
        public EmbeddingResponse embedding(Embedding embeddingReq) {
            List<EmbeddingObject> objs = new ArrayList<EmbeddingObject>();
            Object input = embeddingReq.getInput();
            int count = (input instanceof List) ? ((List<?>) input).size() : 1;
            for (int i = 0; i < count; i++) {
                EmbeddingObject eo = new EmbeddingObject();
                eo.setIndex(i);
                eo.setEmbedding(Arrays.asList(0.25f, 0.5f, 0.75f));
                objs.add(eo);
            }
            return EmbeddingResponse.builder().model(embeddingReq.getModel()).data(objs).build();
        }
    }

    private abstract static class StubChatService implements IChatService {
        @Override
        public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) throws Exception {
            return chatCompletion(chatCompletion);
        }

        @Override
        public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener eventSourceListener) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void chatCompletionStream(ChatCompletion chatCompletion, SseListener eventSourceListener) {
            throw new UnsupportedOperationException();
        }

        static ChatCompletionResponse wrapChatResponse(String model, String content) {
            Choice choice = new Choice();
            choice.setIndex(Integer.valueOf(0));
            choice.setMessage(ChatMessage.withAssistant(content));
            choice.setFinishReason("stop");
            ChatCompletionResponse resp = new ChatCompletionResponse();
            resp.setModel(model);
            resp.setChoices(Collections.singletonList(choice));
            return resp;
        }
    }
}
