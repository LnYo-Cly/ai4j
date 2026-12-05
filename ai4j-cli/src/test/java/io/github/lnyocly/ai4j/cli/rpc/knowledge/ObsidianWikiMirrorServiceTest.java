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
        }
    }
}
