package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.service.IChatService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Safety boundary &amp; bidirectional round-trip tests for {@link ObsidianWikiMirrorService}:
 * <ul>
 *   <li>Rejects {@code .obsidian}, paths inside {@code .obsidian/}, {@code .trash}, {@code .git}</li>
 *   <li>Rejects Obsidian Vault roots containing a {@code .obsidian/} subdirectory</li>
 *   <li>Rejects non-empty unmanaged directories lacking {@code .ai4j-wiki-managed}</li>
 *   <li>Writes sentinel on new/empty mirror dir, detects external human edits via SHA-256,
 *       marks {@code humanEdited=true}, and guarantees subsequent LLM compile preserves human prose</li>
 * </ul>
 */
public class ObsidianWikiMirrorServiceTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testMirrorRejectsProtectedPathsVaultRootAndUnmanagedNonEmptyDir() throws Exception {
        ObsidianWikiMirrorService mirror = new ObsidianWikiMirrorService();
        Path vaultRoot = temp.newFolder("obsidian-vault-guard").toPath();
        Path dotObsidian = vaultRoot.resolve(".obsidian");
        Files.createDirectories(dotObsidian);

        // 1. Reject .obsidian itself
        try {
            mirror.validateMirrorDirectory(dotObsidian.toString(), true);
            fail("Must reject .obsidian directory");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains(".obsidian"));
        }

        // 2. Reject subdirectory inside .obsidian/
        Path insideObsidian = dotObsidian.resolve("plugins/ai4j-wiki");
        try {
            mirror.validateMirrorDirectory(insideObsidian.toString(), true);
            fail("Must reject path inside .obsidian/");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains(".obsidian"));
        }
        assertFalse("Rejected path must not be created", Files.exists(insideObsidian));

        // 3. Reject Vault root (contains .obsidian/)
        try {
            mirror.validateMirrorDirectory(vaultRoot.toString(), true);
            fail("Must reject Obsidian Vault root containing .obsidian/");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("Vault root"));
        }
        assertFalse("Sentinel must NOT be written into Vault root",
                Files.exists(vaultRoot.resolve(ObsidianWikiMirrorService.SENTINEL_FILE)));

        // 4. Reject non-empty unmanaged directory without .ai4j-wiki-managed sentinel
        Path unmanagedDir = vaultRoot.resolve("PersonalNotes");
        Files.createDirectories(unmanagedDir);
        Files.write(unmanagedDir.resolve("diary.md"), "# My Private Diary\n".getBytes(StandardCharsets.UTF_8));
        try {
            mirror.validateMirrorDirectory(unmanagedDir.toString(), true);
            fail("Must reject non-empty directory lacking .ai4j-wiki-managed sentinel");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains(ObsidianWikiMirrorService.SENTINEL_FILE));
        }
        assertFalse("Sentinel must NOT be forced into unmanaged non-empty dir",
                Files.exists(unmanagedDir.resolve(ObsidianWikiMirrorService.SENTINEL_FILE)));
    }

    @Test
    public void testBidirectionalMirrorRoundTripDetectsHumanEditAndProtectsRecompile() throws Exception {
        Path kbHome = temp.newFolder("kb-mirror-rt").toPath();
        Path workspace = temp.newFolder("ws-mirror-rt").toPath();
        Path vaultRoot = temp.newFolder("vault-rt").toPath();
        Files.createDirectories(vaultRoot.resolve(".obsidian"));
        Path mirrorSubdir = vaultRoot.resolve("AI4J-Wiki");

        IChatService mockChat = new KnowledgeWikiServiceTest.MockChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                return KnowledgeWikiServiceTest.wrapChatResponse(req.getModel(),
                        "{\"pages\":[{\"slug\":\"deployment\",\"title\":\"Deployment Runbook\","
                                + "\"summary\":\"Blue-green rollout steps.\","
                                + "\"markdownBody\":\"## Automated Summary\\n\\nDeploy canary first and monitor p99 latency [S1].\","
                                + "\"outboundLinks\":[],\"sourceDocIds\":[\"doc-deploy\"]}]}");
            }
        };

        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);
        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(workspace), Collections.<String, String>emptyMap())) {
            kb.setChatServiceOverride(mockChat, "gpt-4o-mini");

            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "deploy-kb";
            req.name = "Deployment KB";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            req.wikiMirrorDir = mirrorSubdir.toString();
            kb.createDataset(req);

            kb.upsertInlineNote("deploy-kb", "doc-deploy", "Deploy Guide",
                    "# Deploy Guide\n\nAlways deploy canary instances for 10 minutes before full rollout.", null);

            // 1. Compile Wiki -> automatically pushes to mirror with .ai4j-wiki-managed sentinel
            Map<String, Object> compileRes = kb.getWikiService().compile(
                    "deploy-kb", true, "en", null, new AtomicBoolean(false));
            assertEquals(Boolean.TRUE, compileRes.get("mirrorSynced"));
            assertTrue(Files.isRegularFile(mirrorSubdir.resolve(ObsidianWikiMirrorService.SENTINEL_FILE)));
            assertTrue(Files.isRegularFile(mirrorSubdir.resolve("INDEX.md")));
            Path mirroredPage = mirrorSubdir.resolve("pages").resolve("deployment.md");
            assertTrue(Files.isRegularFile(mirroredPage));

            // 2. Simulate external human edit in Obsidian on mirrored page + adding a brand new note
            String originalMirrorContent = new String(Files.readAllBytes(mirroredPage), StandardCharsets.UTF_8);
            String editedMirrorContent = originalMirrorContent
                    + "\n\n## Human On-Call Note\n\nPing #release-ops channel before promoting canary.\n";
            Files.write(mirroredPage, editedMirrorContent.getBytes(StandardCharsets.UTF_8));
            Files.write(mirrorSubdir.resolve("pages").resolve("oncall-tips.md"),
                    "# On-Call Tips\n\nCheck Grafana dashboard first.\n".getBytes(StandardCharsets.UTF_8));

            // 3. Bidirectional syncMirror pulls human edit + new note & marks humanEdited=true
            Map<String, Object> syncReport = kb.getWikiService().syncMirror("deploy-kb", null);
            @SuppressWarnings("unchecked")
            List<String> pulled = (List<String>) syncReport.get("pulledHumanEdits");
            assertTrue("Expected deployment edit to be pulled: " + pulled, pulled.contains("deployment"));
            assertTrue("Expected new Obsidian note to be pulled: " + pulled, pulled.contains("oncall-tips"));
            assertEquals(Boolean.TRUE, syncReport.get("managedStoreUpdated"));

            Map<String, Object> managedPage = kb.getWikiService().getPage("deploy-kb", "deployment", true);
            assertEquals(Boolean.TRUE, managedPage.get("humanEdited"));
            assertTrue(String.valueOf(managedPage.get("markdownBody")).contains("Ping #release-ops channel"));

            // 4. Subsequent full LLM recompile MUST NOT overwrite human-edited content!
            Map<String, Object> recompileRes = kb.getWikiService().compile(
                    "deploy-kb", false, "en", null, new AtomicBoolean(false));
            assertEquals(Integer.valueOf(1), recompileRes.get("preservedHumanPageCount"));

            Map<String, Object> postRecompile = kb.getWikiService().getPage("deploy-kb", "deployment", false);
            assertEquals(Boolean.TRUE, postRecompile.get("humanEdited"));
            assertTrue("Human prose must survive full recompile",
                    String.valueOf(postRecompile.get("markdownBody")).contains("Ping #release-ops channel"));

            // Mirrored file also retains the human prose after push!
            String mirroredAfter = new String(Files.readAllBytes(mirroredPage), StandardCharsets.UTF_8);
            assertTrue(mirroredAfter.contains("Ping #release-ops channel"));

            // 5. N2: Root-level non-INDEX notes in mirror dir must NOT be duplicated into pages/*.md
            //    and repeated syncMirror calls must remain strictly idempotent
            Files.write(mirrorSubdir.resolve("My Scratch Note.md"),
                    "# My Scratch Note\n\nRoot-level scratchpad.\n".getBytes(StandardCharsets.UTF_8));
            int revBeforeRepeat = kb.getWikiService().getCurrentWikiRevision("deploy-kb");
            Map<String, Object> repeat1 = kb.getWikiService().syncMirror("deploy-kb", null);
            assertEquals(Boolean.FALSE, repeat1.get("managedStoreUpdated"));
            assertTrue(((List<?>) repeat1.get("pulledHumanEdits")).isEmpty());
            assertEquals(Integer.valueOf(revBeforeRepeat), repeat1.get("wikiRevision"));
            assertFalse("Root-level note must not be duplicated into pages/",
                    Files.exists(mirrorSubdir.resolve("pages").resolve("my-scratch-note.md")));

            Map<String, Object> repeat2 = kb.getWikiService().syncMirror("deploy-kb", null);
            assertEquals(Boolean.FALSE, repeat2.get("managedStoreUpdated"));
            assertEquals(Integer.valueOf(revBeforeRepeat), repeat2.get("wikiRevision"));
        }
    }

    @Test
    public void testStructuralWikiPreservesExternalObsidianEditsAcrossSyncUploadAndNoteUpdates() throws Exception {
        Path kbHome = temp.newFolder("kb-b1-preserve").toPath();
        Path workspace = temp.newFolder("ws-b1-preserve").toPath();
        Path vaultRoot = temp.newFolder("vault-b1-preserve").toPath();
        Files.createDirectories(vaultRoot.resolve(".obsidian"));
        Files.write(vaultRoot.resolve("guide.md"),
                "# Gateway Guide\n\nInitial gateway architecture notes.\n".getBytes(StandardCharsets.UTF_8));
        Path mirrorSubdir = vaultRoot.resolve("AI4J-Wiki");

        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);
        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(workspace), Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "vault-b1";
            req.name = "Vault B1";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            req.linkedFolderPath = vaultRoot.toString();
            req.wikiMirrorDir = mirrorSubdir.toString();
            kb.createDataset(req);

            // 1. Initial sync generates structural Wiki and mirrors it to <vault>/AI4J-Wiki
            kb.syncLinkedFolder("vault-b1", null);
            Path mirroredGuide = mirrorSubdir.resolve("pages").resolve("gateway-guide.md");
            assertTrue("Structural page must be mirrored", Files.isRegularFile(mirroredGuide));
            Map<String, Object> initialPage = kb.getWikiService().getPage("vault-b1", "gateway-guide", false);
            assertEquals(Boolean.FALSE, initialPage.get("humanEdited"));

            // 2. Simulate external edit in Obsidian to the mirrored structural Wiki page
            String externalEditMarker = "HUMAN STRUCTURAL EDIT: preserve this architecture decision across syncs.";
            String mirroredOriginal = new String(Files.readAllBytes(mirroredGuide), StandardCharsets.UTF_8);
            Files.write(mirroredGuide, (mirroredOriginal + "\n\n## Human Addendum\n\n" + externalEditMarker + "\n")
                    .getBytes(StandardCharsets.UTF_8));

            // 3. Trigger syncLinkedFolder with a new vault file -> external human edit MUST survive!
            Files.write(vaultRoot.resolve("runbook.md"),
                    "# Incident Runbook\n\nEscalate P1 incidents immediately.\n".getBytes(StandardCharsets.UTF_8));
            kb.syncLinkedFolder("vault-b1", null);

            Map<String, Object> afterSync = kb.getWikiService().getPage("vault-b1", "gateway-guide", false);
            assertEquals("External Obsidian edit must flip humanEdited=true", Boolean.TRUE, afterSync.get("humanEdited"));
            assertTrue("External edit must survive syncLinkedFolder",
                    String.valueOf(afterSync.get("markdownBody")).contains(externalEditMarker));
            assertTrue("Mirrored file must retain external edit after syncLinkedFolder",
                    new String(Files.readAllBytes(mirroredGuide), StandardCharsets.UTF_8).contains(externalEditMarker));
            assertTrue("New structural page must still be created alongside human-edited page",
                    kb.getWikiService().getPage("vault-b1", "incident-runbook", false) != null);

            // 4. Trigger uploadDocument -> external human edit MUST survive!
            kb.uploadDocument("vault-b1", "doc-upload", "uploaded-spec.md", "Uploaded Spec",
                    "# Uploaded Spec\n\nAPI timeout is 15s.", null, null);
            Map<String, Object> afterUpload = kb.getWikiService().getPage("vault-b1", "gateway-guide", false);
            assertEquals(Boolean.TRUE, afterUpload.get("humanEdited"));
            assertTrue("External edit must survive uploadDocument",
                    String.valueOf(afterUpload.get("markdownBody")).contains(externalEditMarker));

            // 5. Trigger upsertInlineNote -> external human edit MUST survive!
            kb.upsertInlineNote("vault-b1", "doc-note", "Inline Note",
                    "# Inline Note\n\nRemember canary validation.", null);
            Map<String, Object> afterNote = kb.getWikiService().getPage("vault-b1", "gateway-guide", false);
            assertEquals(Boolean.TRUE, afterNote.get("humanEdited"));
            assertTrue("External edit must survive upsertInlineNote",
                    String.valueOf(afterNote.get("markdownBody")).contains(externalEditMarker));
            assertTrue("Mirrored file must still contain external edit after note save",
                    new String(Files.readAllBytes(mirroredGuide), StandardCharsets.UTF_8).contains(externalEditMarker));
        }
    }

    @Test
    public void testLinkedFolderScannerSkipsSentinelManagedWikiMirrorSubdirectory() throws Exception {
        Path kbHome = temp.newFolder("kb-b2-sentinel").toPath();
        Path workspace = temp.newFolder("ws-b2-sentinel").toPath();
        Path vaultRoot = temp.newFolder("vault-b2-sentinel").toPath();
        Files.createDirectories(vaultRoot.resolve(".obsidian"));
        Files.write(vaultRoot.resolve("architecture.md"),
                "# System Architecture\n\nCore pipeline overview.\n".getBytes(StandardCharsets.UTF_8));
        Path mirrorSubdir = vaultRoot.resolve("AI4J-Wiki");

        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);
        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(workspace), Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "vault-b2";
            req.name = "Vault B2";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            req.linkedFolderPath = vaultRoot.toString();
            req.wikiMirrorDir = mirrorSubdir.toString();
            kb.createDataset(req);

            // 1. Initial sync indexes 1 source note and creates <vault>/AI4J-Wiki with .ai4j-wiki-managed
            Map<String, Object> sync1 = kb.syncLinkedFolder("vault-b2", null);
            assertEquals(Integer.valueOf(1), sync1.get("indexedCount"));
            assertTrue(Files.isRegularFile(mirrorSubdir.resolve(ObsidianWikiMirrorService.SENTINEL_FILE)));
            assertTrue(Files.isRegularFile(mirrorSubdir.resolve("INDEX.md")));
            assertTrue(Files.isRegularFile(mirrorSubdir.resolve("pages").resolve("system-architecture.md")));

            // 2. Direct LinkedFolderScanner.scanDiff MUST skip <vault>/AI4J-Wiki completely (dirtyCount == 0)
            KnowledgeDatasetModels.DatasetRecord rec = kb.findDatasetRecord("vault-b2");
            LinkedFolderScanner.ScanDiff diff = new LinkedFolderScanner().scanDiff(vaultRoot, workspace, rec.fileManifest);
            assertEquals("Mirrored AI4J-Wiki subtree must never appear dirty", 0, diff.dirtyCount());
            assertTrue(diff.added.isEmpty());
            assertTrue(diff.modified.isEmpty());
            assertTrue(diff.deleted.isEmpty());
            assertTrue("Skipped count should reflect ignored .obsidian + AI4J-Wiki subtrees", diff.skippedCount >= 2);

            // 3. Subsequent syncLinkedFolder MUST NOT re-ingest INDEX.md or pages/*.md
            KnowledgeDatasetModels.SyncStatus status = kb.getSyncStatus("vault-b2");
            assertEquals(0, status.dirtyCount);
            Map<String, Object> sync2 = kb.syncLinkedFolder("vault-b2", null);
            assertEquals(Integer.valueOf(0), sync2.get("indexedCount"));
            assertEquals(Integer.valueOf(0), sync2.get("deletedCount"));
            assertEquals("Dataset document count must remain strictly 1 (no mirror feedback loop)",
                    1, kb.getDataset("vault-b2").documentCount);
        }
    }
}
