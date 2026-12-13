package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.eval.EvalCase;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiDistillPatchResult;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiManifest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
 * Deterministic unit & positive-control tests for Wave 2 CLI Knowledge Base P2/P3 polish (W2-1):
 * <ul>
 *   <li>Codex ({@code bearer_token_env_var}/{@code env_vars}) &amp; Cursor ({@code ${env:AI4J_DAEMON_TOKEN}}) MCP templates</li>
 *   <li>{@code kb_search} / {@code kb_grep} JSON Schema &lt;-&gt; runtime parameter parity</li>
 *   <li>Obsidian mirror idempotency for spaced filenames &amp; non-resurrection of deleted managed pages</li>
 *   <li>Manifest regex allowing {@code "Q: FAQ"} while rejecting {@code C:\secret} and {@code D:/abs/path}</li>
 *   <li>{@code RemoteRagConnector} bare environment variable resolution</li>
 *   <li>Multi-dataset cross-strategy score normalization (BM25 12.0 vs Hybrid RRF 0.016)</li>
 *   <li>{@code GET /datasets} short-TTL dirty state cache + invalidation</li>
 *   <li>Async {@code autoCompileWikiOnSync=true} non-blocking sync completion</li>
 *   <li>Zero-vector AutoTune {@code baseline} skipping unnecessary LLM QueryPlanner</li>
 * </ul>
 */
public class KnowledgeWorkbenchPolishTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    @SuppressWarnings("unchecked")
    public void testMcpCodexCursorTemplatesAndSchemaRuntimeParityPositiveControl() throws Exception {
        Map<String, Object> payload = KnowledgeMcpConfigSupport.buildClientConfigPayload(
                "http://127.0.0.1:41234", "sess-w2", "/tmp/ws", true);
        String payloadJson = CliJson.toJson(payload);
        assertFalse("Templates must never embed plaintext token", payloadJson.contains("secret-token"));

        Map<String, Object> clients = (Map<String, Object>) payload.get("clients");
        Map<String, Object> codex = (Map<String, Object>) clients.get("codex");
        Map<String, Object> codexHttp = (Map<String, Object>) codex.get("http");
        Map<String, Object> codexStdio = (Map<String, Object>) codex.get("stdio");

        String codexHttpToml = String.valueOf(codexHttp.get("toml"));
        String codexStdioToml = String.valueOf(codexStdio.get("toml"));
        String codexJson = CliJson.toJson(codex);

        assertTrue("Codex HTTP TOML must use bearer_token_env_var",
                codexHttpToml.contains("bearer_token_env_var = \"AI4J_DAEMON_TOKEN\""));
        assertFalse("Codex HTTP TOML must NOT use invalid ${AI4J_DAEMON_TOKEN} header placeholder",
                codexHttpToml.contains("${AI4J_DAEMON_TOKEN}"));
        assertTrue("Codex Stdio TOML must use env_vars = [\"AI4J_DAEMON_TOKEN\"]",
                codexStdioToml.contains("env_vars = [\"AI4J_DAEMON_TOKEN\"]"));
        assertFalse("Codex config must NEVER emit literal ${AI4J_DAEMON_TOKEN}",
                codexJson.contains("${AI4J_DAEMON_TOKEN}"));

        Map<String, Object> cursor = (Map<String, Object>) clients.get("cursor");
        String cursorHttpJson = CliJson.toJson(cursor.get("http"));
        String cursorStdioJson = CliJson.toJson(cursor.get("stdio"));
        assertTrue("Cursor HTTP must use ${env:AI4J_DAEMON_TOKEN}",
                cursorHttpJson.contains("${env:AI4J_DAEMON_TOKEN}"));
        assertTrue("Cursor Stdio must use ${env:AI4J_DAEMON_TOKEN}",
                cursorStdioJson.contains("${env:AI4J_DAEMON_TOKEN}"));
        assertFalse("Cursor must NOT use bare ${AI4J_DAEMON_TOKEN}",
                cursorHttpJson.contains("\"${AI4J_DAEMON_TOKEN}\"") || cursorStdioJson.contains("\"${AI4J_DAEMON_TOKEN}\""));

        // Verify kb_search and kb_grep schemas strictly match runtime parameters
        List<Map<String, Object>> schemas = KnowledgeMcpConfigSupport.buildToolSchemas();
        Map<String, Map<String, Object>> schemaByName = new LinkedHashMap<String, Map<String, Object>>();
        for (Map<String, Object> s : schemas) {
            schemaByName.put(String.valueOf(s.get("name")), s);
        }

        Map<String, Object> searchProps = (Map<String, Object>) ((Map<String, Object>) schemaByName.get("kb_search").get("inputSchema")).get("properties");
        assertTrue("kb_search schema must declare query", searchProps.containsKey("query"));
        assertTrue("kb_search schema must declare datasetIds", searchProps.containsKey("datasetIds"));
        assertTrue("kb_search schema must declare singular datasetId matching runtime", searchProps.containsKey("datasetId"));
        assertTrue("kb_search schema must declare topK", searchProps.containsKey("topK"));

        Map<String, Object> grepProps = (Map<String, Object>) ((Map<String, Object>) schemaByName.get("kb_grep").get("inputSchema")).get("properties");
        Set<String> expectedGrepKeys = new java.util.LinkedHashSet<String>(Arrays.asList(
                "pattern", "datasetIds", "datasetId", "documentId", "caseInsensitive",
                "fixedStrings", "contextLines", "outputMode", "maxResults"));
        assertEquals("kb_grep schema keys must match runtime parameters exactly", expectedGrepKeys, grepProps.keySet());

        // Exercise runtime handler with singular datasetId, documentId, outputMode, maxResults
        Path kbHome = temp.newFolder("kb-mcp-parity").toPath();
        Path ws = temp.newFolder("ws-mcp-parity").toPath();
        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                new KnowledgeStorageContext(kbHome, ws), new DocumentParserService(ws), Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "ops-kb";
            req.name = "Ops KB";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            kb.createDataset(req);
            kb.upsertInlineNote("ops-kb", "doc-err", "Error Codes",
                    "ERR_TIMEOUT_504 occurs when upstream exceeds 15s.", null);

            KnowledgeSessionBinder binder = new KnowledgeSessionBinder(kb);
            ObjectNode searchRpc = CliJson.parseObject(
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_search\","
                            + "\"arguments\":{\"query\":\"ERR_TIMEOUT_504\",\"datasetId\":\"ops-kb\",\"topK\":3}}}");
            JsonNode searchResp = invokeMcpJsonRpc(searchRpc, kb, binder);
            assertFalse(searchResp.path("result").path("isError").asBoolean(true));
            assertTrue(searchResp.path("result").path("content").get(0).path("text").asText().contains("ERR_TIMEOUT_504"));

            ObjectNode grepRpc = CliJson.parseObject(
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"kb_grep\","
                            + "\"arguments\":{\"pattern\":\"ERR_TIMEOUT_504\",\"datasetId\":\"ops-kb\","
                            + "\"documentId\":\"doc-err\",\"outputMode\":\"count\",\"maxResults\":5}}}");
            JsonNode grepResp = invokeMcpJsonRpc(grepRpc, kb, binder);
            assertFalse(grepResp.path("result").path("isError").asBoolean(true));
            assertEquals(1, grepResp.path("result").path("structuredContent").path("totalMatches").asInt());
        }
    }

    @Test
    public void testObsidianMirrorSpacedFilenameIdempotencyAndDeletedPageNonResurrectionPositiveControl() throws Exception {
        ObsidianWikiMirrorService mirror = new ObsidianWikiMirrorService();
        Path vaultRoot = temp.newFolder("vault-w2-mirror").toPath();
        Files.createDirectories(vaultRoot.resolve(".obsidian"));
        Path mirrorDir = vaultRoot.resolve("AI4J-Wiki");

        // 1. Seed initial managed pages (keep-me + delete-me) and push via syncMirror
        Map<String, WikiPage> managed = new LinkedHashMap<String, WikiPage>();
        managed.put("keep-me", WikiPage.builder()
                .slug("keep-me").title("Keep Me").summary("Kept page")
                .markdownBody("Core architecture specification.").wikiRevision(Integer.valueOf(1)).build());
        managed.put("delete-me", WikiPage.builder()
                .slug("delete-me").title("Delete Me").summary("Temporary page")
                .markdownBody("Old deprecated instructions.").wikiRevision(Integer.valueOf(1)).build());

        WikiManifest initManifest = WikiManifest.builder()
                .schemaVersion(1).datasetId("ds-mirror").datasetName("Mirror KB").wikiRevision(1).build();
        ObsidianWikiMirrorService.MirrorSyncReport s0 = mirror.syncMirror(
                "ds-mirror", "Mirror KB", mirrorDir.toString(), initManifest, managed, null);
        assertTrue(Files.isRegularFile(mirrorDir.resolve("pages").resolve("keep-me.md")));
        assertTrue(Files.isRegularFile(mirrorDir.resolve("pages").resolve("delete-me.md")));
        assertTrue(Files.isRegularFile(mirrorDir.resolve(ObsidianWikiMirrorService.MIRROR_MANIFEST_FILE)));

        // 2. Add a file containing SPACES in pages/ -> Sync #1 pulls once, Sync #2 & #3 MUST be strictly idempotent!
        Path spacedFile = mirrorDir.resolve("pages").resolve("My Spaced Architecture Note.md");
        Files.write(spacedFile, "# My Spaced Architecture Note\n\nHuman notes with spaces in filename.\n"
                .getBytes(StandardCharsets.UTF_8));

        ObsidianWikiMirrorService.MirrorSyncReport s1 = mirror.syncMirror(
                "ds-mirror", "Mirror KB", mirrorDir.toString(),
                s0.updatedManifest, s0.updatedPages, s0.updatedIndexMarkdown);
        assertTrue("First sync must import spaced note", s1.pulledHumanEdits.contains("my-spaced-architecture-note"));
        assertTrue(s1.managedStoreUpdated);
        int revAfterFirstPull = s1.wikiRevision;
        assertTrue("Revision should advance on initial pull", revAfterFirstPull > s0.wikiRevision);

        // Positive control: repeating syncMirror twice MUST NOT increment wikiRevision or re-pull!
        ObsidianWikiMirrorService.MirrorSyncReport s2 = mirror.syncMirror(
                "ds-mirror", "Mirror KB", mirrorDir.toString(),
                s1.updatedManifest, s1.updatedPages, s1.updatedIndexMarkdown);
        assertFalse("Repeat sync #2 must NOT mark managedStoreUpdated", s2.managedStoreUpdated);
        assertTrue("Repeat sync #2 must NOT pull unchanged spaced file: " + s2.pulledHumanEdits,
                s2.pulledHumanEdits.isEmpty());
        assertEquals("wikiRevision must stay stable on repeat sync #2", revAfterFirstPull, s2.wikiRevision);

        ObsidianWikiMirrorService.MirrorSyncReport s3 = mirror.syncMirror(
                "ds-mirror", "Mirror KB", mirrorDir.toString(),
                s2.updatedManifest, s2.updatedPages, s2.updatedIndexMarkdown);
        assertFalse("Repeat sync #3 must NOT mark managedStoreUpdated", s3.managedStoreUpdated);
        assertEquals("wikiRevision must stay stable on repeat sync #3", revAfterFirstPull, s3.wikiRevision);
        assertFalse("Must not create duplicate slugified file alongside spaced filename",
                Files.exists(mirrorDir.resolve("pages").resolve("my-spaced-architecture-note.md")));

        // 3. Positive control: delete a managed page ("delete-me") from managedPages;
        //    next syncMirror MUST NOT resurrect it AND MUST prune stale mirror file!
        Map<String, WikiPage> afterDelete = new LinkedHashMap<String, WikiPage>(s3.updatedPages);
        afterDelete.remove("delete-me");
        ObsidianWikiMirrorService.MirrorSyncReport s4 = mirror.syncMirror(
                "ds-mirror", "Mirror KB", mirrorDir.toString(),
                s3.updatedManifest, afterDelete, s3.updatedIndexMarkdown);
        assertFalse("Deleted managed page must NOT resurrect into updatedPages",
                s4.updatedPages.containsKey("delete-me"));
        assertFalse("Deleted managed page must NOT appear in pulledHumanEdits",
                s4.pulledHumanEdits.contains("delete-me"));
        assertFalse("Stale mirror file for deleted managed page must be removed from disk",
                Files.exists(mirrorDir.resolve("pages").resolve("delete-me.md")));
        assertTrue("Unrelated pages must remain intact", s4.updatedPages.containsKey("keep-me"));
        assertTrue("Spaced human note must remain intact", s4.updatedPages.containsKey("my-spaced-architecture-note"));
    }

    @Test
    public void testManifestRegexAllowsColonTitlesAndRejectsWindowsAbsolutePathsPositiveControl() {
        assertFalse("Q: FAQ must NOT be flagged as Windows absolute path",
                WorkspaceKnowledgeManifest.isAbsoluteLocalPath("Q: FAQ"));
        assertFalse("A: answer notes must NOT be flagged as Windows absolute path",
                WorkspaceKnowledgeManifest.isAbsoluteLocalPath("A: Team runbook"));
        assertTrue("C:\\secret must be rejected as Windows absolute path",
                WorkspaceKnowledgeManifest.isAbsoluteLocalPath("C:\\secret"));
        assertTrue("D:/abs/path must be rejected as Windows absolute path",
                WorkspaceKnowledgeManifest.isAbsoluteLocalPath("D:/abs/path"));

        // Full manifest JSON validation positive controls
        String validJson = "{\"schemaVersion\":1,\"datasets\":[{\"id\":\"faq\",\"name\":\"Q: FAQ\","
                + "\"description\":\"A: Frequently asked questions\",\"relativePath\":\"docs/faq\"}]}";
        WorkspaceKnowledgeManifest.validateRawManifestJson(validJson);

        String badWinBackslash = "{\"schemaVersion\":1,\"datasets\":[{\"id\":\"bad1\",\"name\":\"Bad\","
                + "\"relativePath\":\"C:\\\\secret\\\\docs\"}]}";
        try {
            WorkspaceKnowledgeManifest.validateRawManifestJson(badWinBackslash);
            fail("Must reject Windows backslash absolute path C:\\secret");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("absolute"));
        }

        String badWinForwardSlash = "{\"schemaVersion\":1,\"datasets\":[{\"id\":\"bad2\",\"name\":\"Bad\","
                + "\"description\":\"D:/abs/path\"}]}";
        try {
            WorkspaceKnowledgeManifest.validateRawManifestJson(badWinForwardSlash);
            fail("Must reject Windows forward-slash absolute path D:/abs/path");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("absolute"));
        }
    }

    @Test
    public void testRemoteRagConnectorResolvesBareAndPlaceholderEnvVars() {
        RemoteRagConnector connector = new RemoteRagConnector();
        Map<String, String> env = Collections.singletonMap("MY_RAG_TOKEN", "resolved-token-999");

        KnowledgeDatasetModels.RemoteConfig bare = new KnowledgeDatasetModels.RemoteConfig();
        bare.endpointUrl = "http://127.0.0.1:9000/api/rag";
        bare.authEnvVar = "MY_RAG_TOKEN";
        assertEquals("resolved-token-999",
                connector.resolveToken("remote-1", bare, null, env));

        KnowledgeDatasetModels.RemoteConfig placeholder = new KnowledgeDatasetModels.RemoteConfig();
        placeholder.endpointUrl = "http://127.0.0.1:9000/api/rag";
        placeholder.authEnvVar = "${MY_RAG_TOKEN}";
        assertEquals("resolved-token-999",
                connector.resolveToken("remote-1", placeholder, null, env));

        KnowledgeDatasetModels.RemoteConfig unset = new KnowledgeDatasetModels.RemoteConfig();
        unset.endpointUrl = "http://127.0.0.1:9000/api/rag";
        unset.authEnvVar = "UNSET_TEST_RAG_TOKEN_W2_99999";
        assertNull("Unset bare env var must resolve to null, never literal env var name",
                connector.resolveToken("remote-1", unset, null, Collections.<String, String>emptyMap()));
    }

    @Test
    public void testCrossDatasetScoreNormalizationPreventsBm25CrushingHybridRrfPositiveControl() throws Exception {
        // 1. Direct positive control: BM25 raw scores (12.0, 9.0, 6.0) vs Hybrid RRF raw scores (0.01639, 0.01613)
        List<KnowledgeSearchCoordinator.ScoredHit> candidates = new ArrayList<KnowledgeSearchCoordinator.ScoredHit>();
        candidates.add(scoredHit("ds-bm25", "bm25-1", 12.0f, KnowledgeSearchCoordinator.ScoreStrategy.BM25, 0));
        candidates.add(scoredHit("ds-bm25", "bm25-2", 9.0f, KnowledgeSearchCoordinator.ScoreStrategy.BM25, 1));
        candidates.add(scoredHit("ds-bm25", "bm25-3", 6.0f, KnowledgeSearchCoordinator.ScoreStrategy.BM25, 2));
        candidates.add(scoredHit("ds-hybrid", "rrf-1", 0.01639f, KnowledgeSearchCoordinator.ScoreStrategy.HYBRID_RRF, 3));
        candidates.add(scoredHit("ds-hybrid", "rrf-2", 0.01613f, KnowledgeSearchCoordinator.ScoreStrategy.HYBRID_RRF, 4));

        List<KnowledgeDatasetModels.SearchHitView> merged = KnowledgeSearchCoordinator.mergeAndNormalizeHits(candidates, 4);
        assertEquals(4, merged.size());
        // Hybrid RRF #1 must NOT be crushed below BM25 #2/#3; top 2 must contain BOTH ds-hybrid and ds-bm25!
        List<String> top2Datasets = Arrays.asList(merged.get(0).datasetId, merged.get(1).datasetId);
        assertTrue("Top 2 must contain Hybrid RRF dataset: " + top2Datasets, top2Datasets.contains("ds-hybrid"));
        assertTrue("Top 2 must contain BM25 dataset: " + top2Datasets, top2Datasets.contains("ds-bm25"));
        assertEquals("Hybrid RRF #1 must rank ahead of BM25 #2", "rrf-1", merged.get(0).chunkId);
        assertEquals("BM25 #1 must rank in top 2", "bm25-1", merged.get(1).chunkId);
        for (KnowledgeDatasetModels.SearchHitView h : merged) {
            assertTrue("Normalized score must lie within [0,1]: " + h.score,
                    h.score != null && h.score.floatValue() >= 0.0f && h.score.floatValue() <= 1.0001f);
        }

        // 2. End-to-end KnowledgeBaseService multi-dataset search mixing LEXICAL_ONLY + HYBRID datasets
        Path kbHome = temp.newFolder("kb-norm-e2e").toPath();
        Path ws = temp.newFolder("ws-norm-e2e").toPath();
        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                new KnowledgeStorageContext(kbHome, ws), new DocumentParserService(ws), Collections.<String, String>emptyMap())) {
            kb.setEmbeddingServiceOverride(deterministicEmbeddingService());

            KnowledgeBaseService.CreateDatasetRequest bm25Req = new KnowledgeBaseService.CreateDatasetRequest();
            bm25Req.id = "lex-ds";
            bm25Req.name = "Lexical Only";
            bm25Req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            bm25Req.profile = RagPipelineProfile.autoRouting().toBuilder()
                    .retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY).build();
            kb.createDataset(bm25Req);
            kb.upsertInlineNote("lex-ds", "lex-1", "Gateway Retry",
                    "Gateway retry gateway retry gateway retry policy uses 30 seconds backoff.", null);
            kb.upsertInlineNote("lex-ds", "lex-2", "Gateway Retry Secondary",
                    "Gateway retry secondary note mentions backoff interval.", null);

            KnowledgeBaseService.CreateDatasetRequest hybridReq = new KnowledgeBaseService.CreateDatasetRequest();
            hybridReq.id = "hyb-ds";
            hybridReq.name = "Hybrid Dataset";
            hybridReq.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            hybridReq.profile = RagPipelineProfile.autoRouting().toBuilder()
                    .retrievalMode(RagPipelineProfile.RetrievalMode.HYBRID)
                    .embeddingModel("mock-embed").build();
            kb.createDataset(hybridReq);
            kb.upsertInlineNote("hyb-ds", "hyb-1", "Hybrid Retry",
                    "Gateway retry policy uses 30 seconds exponential backoff with jitter.", null);

            KnowledgeDatasetModels.SearchRequest sr = new KnowledgeDatasetModels.SearchRequest();
            sr.query = "gateway retry backoff";
            sr.datasetIds = Arrays.asList("lex-ds", "hyb-ds");
            sr.topK = Integer.valueOf(3);
            KnowledgeDatasetModels.SearchResponse res = kb.search(sr);
            assertTrue(res.hits.size() >= 2);
            List<String> firstTwoDs = Arrays.asList(res.hits.get(0).datasetId, res.hits.get(1).datasetId);
            assertTrue("Hybrid dataset hit must appear in top 2 alongside BM25: " + firstTwoDs,
                    firstTwoDs.contains("hyb-ds"));
            assertTrue("BM25 dataset hit must appear in top 2 alongside Hybrid: " + firstTwoDs,
                    firstTwoDs.contains("lex-ds"));
        }
    }

    @Test
    public void testGetDatasetsCachesDirtyStateWithShortTtlAndInvalidatesOnSync() throws Exception {
        Path kbHome = temp.newFolder("kb-dirty-cache").toPath();
        Path ws = temp.newFolder("ws-dirty-cache").toPath();
        Path docsDir = ws.resolve("docs");
        Files.createDirectories(docsDir);
        Files.write(docsDir.resolve("a.md"), "# Doc A\n\nInitial content.\n".getBytes(StandardCharsets.UTF_8));

        final AtomicInteger scanCalls = new AtomicInteger(0);
        LinkedFolderScanner countingScanner = new LinkedFolderScanner() {
            @Override
            public ScanDiff scanDiff(Path linkedRoot, Path workspaceRoot, Map<String, KnowledgeDatasetModels.FileFingerprint> existingManifest)
                    throws IOException {
                scanCalls.incrementAndGet();
                return super.scanDiff(linkedRoot, workspaceRoot, existingManifest);
            }
        };

        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                new KnowledgeStorageContext(kbHome, ws), new DocumentParserService(ws), Collections.<String, String>emptyMap())) {
            kb.setFolderScanner(countingScanner);
            kb.getRegistry().setDirtyCacheTtlMs(5_000L);

            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "cached-docs";
            req.name = "Cached Docs";
            req.scope = KnowledgeDatasetModels.DatasetScope.WORKSPACE;
            req.linkedFolderPath = docsDir.toString();
            kb.createDataset(req);
            int afterCreateScans = scanCalls.get();

            // Repeated listDatasets() polls within TTL MUST hit cache (0 additional scans)
            List<KnowledgeDatasetModels.DatasetView> poll1 = kb.listDatasets(null);
            List<KnowledgeDatasetModels.DatasetView> poll2 = kb.listDatasets(null);
            List<KnowledgeDatasetModels.DatasetView> poll3 = kb.listDatasets(null);
            assertEquals(1, poll1.get(0).dirtyCount);
            assertEquals(1, poll2.get(0).dirtyCount);
            assertEquals(1, poll3.get(0).dirtyCount);
            assertEquals("Repeated GET /datasets within TTL must reuse cached dirtyCount without re-hashing",
                    afterCreateScans, scanCalls.get());

            // Sync invalidates cache -> next listDatasets() reflects 0 dirty
            kb.syncLinkedFolder("cached-docs", null);
            int afterSyncScans = scanCalls.get();
            List<KnowledgeDatasetModels.DatasetView> afterSyncList = kb.listDatasets(null);
            assertEquals(0, afterSyncList.get(0).dirtyCount);
            assertEquals("Cache must refresh once after sync invalidation", afterSyncScans + 1, scanCalls.get());

            // Short TTL expiry refreshes automatically
            kb.getRegistry().setDirtyCacheTtlMs(25L);
            Thread.sleep(45L);
            kb.listDatasets(null);
            assertEquals("Expired TTL must trigger fresh scan", afterSyncScans + 2, scanCalls.get());
        }
    }

    @Test
    public void testAutoCompileWikiOnSyncRunsAsynchronouslyWithoutBlockingSyncCompletion() throws Exception {
        Path kbHome = temp.newFolder("kb-async-wiki").toPath();
        Path ws = temp.newFolder("ws-async-wiki").toPath();
        Path docsDir = ws.resolve("notes");
        Files.createDirectories(docsDir);
        Files.write(docsDir.resolve("guide.md"), "# Guide\n\nAsync wiki compile test.\n".getBytes(StandardCharsets.UTF_8));

        final CountDownLatch compileStarted = new CountDownLatch(1);
        final CountDownLatch allowCompileFinish = new CountDownLatch(1);
        final CountDownLatch compileFinished = new CountDownLatch(1);

        IChatService slowChat = new KnowledgeWikiServiceTest.MockChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                compileStarted.countDown();
                try {
                    allowCompileFinish.await(10L, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                compileFinished.countDown();
                return KnowledgeWikiServiceTest.wrapChatResponse(req.getModel(),
                        "{\"pages\":[{\"slug\":\"guide\",\"title\":\"Async Guide\","
                                + "\"summary\":\"Compiled asynchronously.\","
                                + "\"markdownBody\":\"## Async Body\\n\\nCompiled in background [S1].\","
                                + "\"outboundLinks\":[],\"sourceDocIds\":[]}]}");
            }
        };

        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                new KnowledgeStorageContext(kbHome, ws), new DocumentParserService(ws), Collections.<String, String>emptyMap())) {
            kb.setChatServiceOverride(slowChat, "mock-wiki-model");

            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "async-wiki-kb";
            req.name = "Async Wiki KB";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            req.linkedFolderPath = docsDir.toString();
            req.autoCompileWikiOnSync = true;
            kb.createDataset(req);

            final List<String> stages = new ArrayList<String>();
            long startMs = System.currentTimeMillis();
            Map<String, Object> syncResult = kb.syncLinkedFolder("async-wiki-kb", ev -> {
                if (ev != null) stages.add(ev.stage);
            });
            long elapsedMs = System.currentTimeMillis() - startMs;

            assertEquals(Integer.valueOf(1), syncResult.get("indexedCount"));
            assertTrue("Sync must emit completed stage immediately", stages.contains("completed"));
            assertTrue("Sync must return immediately without blocking on slow LLM wiki compile (took " + elapsedMs + "ms)",
                    elapsedMs < 3000L);
            assertTrue("Async wiki compile should start in background", compileStarted.await(5L, TimeUnit.SECONDS));
            assertEquals("Compile must still be blocked on latch after sync returned", 1L, allowCompileFinish.getCount());

            allowCompileFinish.countDown();
            assertTrue("Async wiki compile should finish after latch release", compileFinished.await(5L, TimeUnit.SECONDS));
        }
    }

    @Test
    public void testAutoTuneBaselineSkipsLlmQueryPlannerWhenVectorCountIsZero() throws Exception {
        Path kbHome = temp.newFolder("kb-tune-zerovec").toPath();
        Path ws = temp.newFolder("ws-tune-zerovec").toPath();
        final AtomicInteger llmCalls = new AtomicInteger(0);

        IChatService countingChat = new KnowledgeWikiServiceTest.MockChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                llmCalls.incrementAndGet();
                return KnowledgeWikiServiceTest.wrapChatResponse(req.getModel(),
                        "{\"rewrittenQuery\":\"circuit breaker cooldown\"}");
            }
        };

        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                new KnowledgeStorageContext(kbHome, ws), new DocumentParserService(ws), Collections.<String, String>emptyMap())) {
            kb.setChatServiceOverride(countingChat, "mock-planner-model");

            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "zero-vec-ds";
            req.name = "Zero Vector DS";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            // Deliberately enable queryPlanner on dataset profile while vector count == 0
            req.profile = RagPipelineProfile.autoRouting().toBuilder()
                    .enableQueryPlanner(Boolean.TRUE)
                    .build();
            kb.createDataset(req);

            kb.upsertInlineNote("zero-vec-ds", "doc-cb", "Circuit Breaker",
                    "Circuit breaker opens after 5 timeouts and cools down for 30 seconds.", null);
            assertEquals(0, kb.getDataset("zero-vec-ds").vectorCount);

            KnowledgeEvalDatasetStore.EvalDatasetSaveRequest saveReq = new KnowledgeEvalDatasetStore.EvalDatasetSaveRequest();
            saveReq.name = "Zero Vector Eval";
            saveReq.cases = Collections.singletonList(EvalCase.builder()
                    .caseId("c1")
                    .query("circuit breaker cooldown")
                    .expectedDocIds(Collections.singletonList("doc-cb"))
                    .mustContain(Collections.singletonList("30 seconds"))
                    .build());
            kb.getEvalDatasetStore().saveEvalDataset("zero-vec-ds", saveReq);

            KnowledgeAutoTuneModels.AutoTuneRequest tuneReq = new KnowledgeAutoTuneModels.AutoTuneRequest();
            tuneReq.mode = KnowledgeAutoTuneModels.TuneMode.FAST_RETRIEVAL;
            tuneReq.useLlmJudge = false;

            KnowledgeAutoTuneModels.AutoTuneEstimate est = kb.getAutoTuneService().estimate("zero-vec-ds", tuneReq);
            assertEquals("Zero-vector estimate must schedule 0 LLM planner calls", 0, est.estimatedLlmCalls);

            KnowledgeAutoTuneModels.AutoTuneReport report = kb.getAutoTuneService().run("zero-vec-ds", tuneReq, null, null);
            assertNotNull(report);
            assertEquals("AutoTune baseline with 0 vectors must NOT invoke LLM QueryPlanner", 0, llmCalls.get());
        }
    }

    @Test
    public void testWikiServicePreservesSpacedObsidianFilenameAcrossAllFourPaths() throws Exception {
        Path kbHome = temp.newFolder("kb-wiki-b1").toPath();
        Path ws = temp.newFolder("ws-wiki-b1").toPath();
        Path mirrorDir = temp.newFolder("obsidian-b1-mirror").toPath();
        Path pagesDir = mirrorDir.resolve("pages");

        IChatService wikiChat = new KnowledgeWikiServiceTest.MockChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                return KnowledgeWikiServiceTest.wrapChatResponse(req.getModel(),
                        "{\"pages\":[{\"slug\":\"service-guide\",\"title\":\"Service Guide\","
                                + "\"summary\":\"Compiled guide.\",\"markdownBody\":\"## Compiled\\n\\nBody [S1].\","
                                + "\"outboundLinks\":[],\"sourceDocIds\":[\"doc-guide\"]}]}");
            }
        };

        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                new KnowledgeStorageContext(kbHome, ws), new DocumentParserService(ws), Collections.<String, String>emptyMap())) {
            kb.setChatServiceOverride(wikiChat, "mock-wiki-model");

            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "b1-mirror-kb";
            req.name = "B1 Mirror KB";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            req.wikiMirrorDir = mirrorDir.toString();
            kb.createDataset(req);

            // Initial document bootstraps sentinel & pages/ via structural refresh (no manual syncMirror)
            kb.upsertInlineNote("b1-mirror-kb", "doc-guide", "Service Guide",
                    "# Service Guide\n\nProduction checklist.", null);
            assertTrue(Files.isDirectory(pagesDir));

            // Path 4 (refreshStructuralWikiIfEligible): brand-new spaced Obsidian file without manual syncMirror
            Path refreshSpaced = pagesDir.resolve("Refresh Spaced Note.md");
            Path refreshDup = pagesDir.resolve("refresh-spaced-note.md");
            Files.write(refreshSpaced, "# Refresh Spaced Note\n\nHuman authored refresh note.\n".getBytes(StandardCharsets.UTF_8));
            kb.getWikiService().onDatasetDocumentsChanged("b1-mirror-kb", false);
            assertTrue("Spaced mirror file must remain present after refresh", Files.isRegularFile(refreshSpaced));
            assertFalse("Refresh must NOT create duplicate pages/refresh-spaced-note.md", Files.exists(refreshDup));
            int revAfterRefresh = kb.getWikiService().getCurrentWikiRevision("b1-mirror-kb");

            // Repeated structural refresh MUST keep wikiRevision stable and not overwrite/duplicate
            kb.getWikiService().onDatasetDocumentsChanged("b1-mirror-kb", false);
            assertEquals("Repeated structural refresh must keep wikiRevision stable",
                    revAfterRefresh, kb.getWikiService().getCurrentWikiRevision("b1-mirror-kb"));
            assertTrue(Files.isRegularFile(refreshSpaced));
            assertFalse(Files.exists(refreshDup));

            // Path 1 (updatePage): brand-new spaced Obsidian file pulled & pushed by updatePage
            Path updateSpaced = pagesDir.resolve("Update Spaced Note.md");
            Path updateDup = pagesDir.resolve("update-spaced-note.md");
            Files.write(updateSpaced, "# Update Spaced Note\n\nInitial spaced content.\n".getBytes(StandardCharsets.UTF_8));
            Map<String, Object> updateBody = new LinkedHashMap<String, Object>();
            updateBody.put("title", "Update Spaced Note");
            updateBody.put("markdownBody", "Updated managed human note.");
            kb.getWikiService().updatePage("b1-mirror-kb", "update-spaced-note", updateBody);
            assertTrue(Files.isRegularFile(updateSpaced));
            assertFalse("updatePage must NOT create duplicate pages/update-spaced-note.md", Files.exists(updateDup));
            String afterUpdateDisk = new String(Files.readAllBytes(updateSpaced), StandardCharsets.UTF_8);
            assertTrue("Spaced file must receive updatePage content", afterUpdateDisk.contains("Updated managed human note."));

            // Path 2 (compile): brand-new spaced Obsidian file pulled & pushed by compile
            Path compileSpaced = pagesDir.resolve("Compile Spaced Note.md");
            Path compileDup = pagesDir.resolve("compile-spaced-note.md");
            Files.write(compileSpaced, "# Compile Spaced Note\n\nHuman note before compile.\n".getBytes(StandardCharsets.UTF_8));
            kb.getWikiService().compile("b1-mirror-kb", false, "en", null, new AtomicBoolean(false));
            assertTrue(Files.isRegularFile(compileSpaced));
            assertFalse("compile must NOT create duplicate pages/compile-spaced-note.md", Files.exists(compileDup));
            String afterCompileDisk = new String(Files.readAllBytes(compileSpaced), StandardCharsets.UTF_8);
            assertTrue("compile must not overwrite managed human edits", afterCompileDisk.contains("Human note before compile."));
            assertTrue(new String(Files.readAllBytes(updateSpaced), StandardCharsets.UTF_8).contains("Updated managed human note."));

            // Path 3 (applyDistillMerge): brand-new spaced Obsidian file pulled & pushed by applyDistillMerge
            Path distillSpaced = pagesDir.resolve("Distill Spaced Note.md");
            Path distillDup = pagesDir.resolve("distill-spaced-note.md");
            Files.write(distillSpaced, "# Distill Spaced Note\n\nHuman note before distill.\n".getBytes(StandardCharsets.UTF_8));
            KnowledgeCandidate cand = KnowledgeCandidate.builder()
                    .candidateId("cand-b1")
                    .status(KnowledgeCandidate.Status.APPROVED)
                    .question("What is the retry backoff?")
                    .canonicalAnswer("Use exponential backoff starting at 250ms.")
                    .build();
            WikiDistillPatchResult patched = kb.getWikiService().applyDistillMerge(
                    "b1-mirror-kb", Collections.singletonList(cand));
            assertTrue(patched.getMergedCandidateCount() > 0);
            assertTrue(Files.isRegularFile(distillSpaced));
            assertFalse("applyDistillMerge must NOT create duplicate pages/distill-spaced-note.md", Files.exists(distillDup));
            assertFalse(Files.exists(refreshDup));
            assertFalse(Files.exists(updateDup));
            assertFalse(Files.exists(compileDup));
        }
    }

    @Test
    public void testCrossDatasetComparatorStrictWeakOrderUnderTimSort() {
        // 48 mixed-strategy hits (>= 32 triggers Java 8 TimSort merge) with scores clustered around 1e-6f
        List<KnowledgeSearchCoordinator.ScoredHit> hits = new ArrayList<KnowledgeSearchCoordinator.ScoredHit>();
        int order = 0;
        for (int i = 0; i < 24; i++) {
            float bm25Raw = 10.0f - (i * 1.1e-6f);
            float rrfRaw = 0.016f - (i * 1.1e-9f);
            hits.add(scoredHit("bm25-ds", "b-" + i, bm25Raw, KnowledgeSearchCoordinator.ScoreStrategy.BM25, order++));
            hits.add(scoredHit("rrf-ds", "r-" + i, rrfRaw, KnowledgeSearchCoordinator.ScoreStrategy.HYBRID_RRF, order++));
        }
        // Also verify determinism across several shuffled input orders (stress-tests TimSort contract)
        Random rng = new Random(42L);
        List<String> baselineChunkOrder = null;
        for (int trial = 0; trial < 5; trial++) {
            List<KnowledgeSearchCoordinator.ScoredHit> copy = new ArrayList<KnowledgeSearchCoordinator.ScoredHit>(hits.size());
            for (KnowledgeSearchCoordinator.ScoredHit sh : hits) {
                copy.add(scoredHit(sh.hit.datasetId, sh.hit.chunkId, sh.sortScore, sh.strategy, sh.insertionOrder));
            }
            if (trial > 0) {
                Collections.shuffle(copy, rng);
            }
            List<KnowledgeDatasetModels.SearchHitView> sorted = KnowledgeSearchCoordinator.mergeAndNormalizeHits(copy, 48);
            assertEquals(48, sorted.size());
            // Rank-0 top-1 tie (normalized == 1.0f) must prefer HYBRID_RRF over BM25
            assertEquals("rrf-ds", sorted.get(0).datasetId);
            assertEquals("r-0", sorted.get(0).chunkId);
            assertEquals("bm25-ds", sorted.get(1).datasetId);
            assertEquals("b-0", sorted.get(1).chunkId);
            List<String> ids = new ArrayList<String>(48);
            for (KnowledgeDatasetModels.SearchHitView v : sorted) {
                ids.add(v.chunkId);
            }
            if (baselineChunkOrder == null) {
                baselineChunkOrder = ids;
            } else {
                assertEquals("Strict weak order must yield identical ranking regardless of shuffle", baselineChunkOrder, ids);
            }
        }
    }

    private static KnowledgeSearchCoordinator.ScoredHit scoredHit(String datasetId,
                                                                  String chunkId,
                                                                  float score,
                                                                  KnowledgeSearchCoordinator.ScoreStrategy strategy,
                                                                  int order) {
        KnowledgeDatasetModels.SearchHitView view = new KnowledgeDatasetModels.SearchHitView();
        view.datasetId = datasetId;
        view.datasetName = datasetId;
        view.chunkId = chunkId;
        view.documentId = "doc-" + chunkId;
        view.score = Float.valueOf(score);
        view.content = "Content for " + chunkId;
        return new KnowledgeSearchCoordinator.ScoredHit(view, strategy, order);
    }

    private static JsonNode invokeMcpJsonRpc(ObjectNode rpc,
                                             KnowledgeBaseService kb,
                                             KnowledgeSessionBinder binder) throws IOException {
        final AtomicReference<Object> captured = new AtomicReference<Object>();
        KnowledgeMcpHandler.handleJsonRpc(rpc, Collections.<String, String>emptyMap(),
                Collections.<String, String>emptyMap(), kb, binder,
                new KnowledgeHttpRoutes.HttpResponder() {
                    @Override public void writeJson(int status, String reason, Object payload) { captured.set(payload); }
                    @Override public void writeError(int status, String reason, String message) { captured.set(message); }
                    @Override public void writeBinary(int status, String reason, String contentType, byte[] bytes) { }
                    @Override public OutputStream beginSseStream() { throw new UnsupportedOperationException(); }
                });
        return CliJson.parseObject(CliJson.toJson(captured.get()));
    }

    private static IEmbeddingService deterministicEmbeddingService() {
        return new IEmbeddingService() {
            @Override
            public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) {
                return embedding(embeddingReq);
            }

            @Override
            public EmbeddingResponse embedding(Embedding embeddingReq) {
                Object input = embeddingReq.getInput();
                List<String> texts = new ArrayList<String>();
                if (input instanceof List) {
                    for (Object o : (List<?>) input) texts.add(String.valueOf(o));
                } else if (input != null) {
                    texts.add(String.valueOf(input));
                }
                List<EmbeddingObject> data = new ArrayList<EmbeddingObject>(texts.size());
                for (int i = 0; i < texts.size(); i++) {
                    String lower = texts.get(i).toLowerCase(java.util.Locale.ROOT);
                    List<Float> vec = Arrays.asList(
                            Float.valueOf(lower.contains("gateway") || lower.contains("retry") ? 0.9f : 0.1f),
                            Float.valueOf(lower.contains("backoff") || lower.contains("30") ? 0.9f : 0.1f),
                            Float.valueOf(0.5f),
                            Float.valueOf(0.2f));
                    EmbeddingObject obj = new EmbeddingObject();
                    obj.setIndex(i);
                    obj.setEmbedding(vec);
                    data.add(obj);
                }
                EmbeddingResponse resp = new EmbeddingResponse();
                resp.setData(data);
                return resp;
            }
        };
    }
}
