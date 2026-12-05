package io.github.lnyocly.ai4j.coding;

import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.coding.prompt.CodingContextPromptAssembler;
import io.github.lnyocly.ai4j.coding.tool.ApplyPatchToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.GlobToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.GrepToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.WorkspacePathGuard;
import io.github.lnyocly.ai4j.coding.workspace.LocalWorkspaceFileService;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceFolder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class MultiFolderWorkspaceContextTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void readOnlyReferenceFolderIsReadableSearchableButWriteBlocked() throws Exception {
        Path primary = temporaryFolder.newFolder("earlywarning").toPath().toAbsolutePath().normalize();
        Path reference = temporaryFolder.newFolder("smart-cloud-risk").toPath().toAbsolutePath().normalize();
        Path refSrc = reference.resolve("src").resolve("RiskEngine.java");
        Path refIgnored = reference.resolve("node_modules").resolve("dep").resolve("Noise.java");
        Files.createDirectories(refSrc.getParent());
        Files.createDirectories(refIgnored.getParent());
        Files.write(refSrc, "public class RiskEngine { String key = \"METEOROLOGY_REF\"; }\n".getBytes(StandardCharsets.UTF_8));
        Files.write(refIgnored, "METEOROLOGY_REF noise\n".getBytes(StandardCharsets.UTF_8));

        WorkspaceContext context = WorkspaceContext.builder()
                .rootPath(primary.toString())
                .additionalFolders(Arrays.asList(
                        WorkspaceFolder.builder().path(reference.toString()).writable(false).build()
                ))
                .build();

        // Readable via LocalWorkspaceFileService
        LocalWorkspaceFileService fileService = new LocalWorkspaceFileService(context);
        assertTrue(fileService.readFile(refSrc.toString(), 1, 20, 4000).getContent().contains("RiskEngine"));

        // Excluded dirs inside reference folder are skipped
        assertTrue(context.isExcluded(refIgnored));
        assertFalse(context.isExcluded(refSrc));

        // Glob and Grep work against external reference folder and skip node_modules
        GlobToolExecutor glob = new GlobToolExecutor(context);
        String globOut = glob.execute(AgentToolCall.builder()
                .name("glob")
                .arguments("{\"pattern\":\"**/*.java\",\"path\":" + CodingJson.toJson(reference.toString()) + "}")
                .build());
        assertTrue(globOut.contains("RiskEngine.java"));
        assertFalse(globOut.contains("Noise.java"));

        GrepToolExecutor grep = new GrepToolExecutor(context);
        String grepOut = grep.execute(AgentToolCall.builder()
                .name("grep")
                .arguments("{\"pattern\":\"METEOROLOGY_REF\",\"path\":" + CodingJson.toJson(reference.toString()) + "}")
                .build());
        assertTrue(grepOut.contains("RiskEngine.java"));
        assertFalse(grepOut.contains("Noise.java"));

        // Writing into read-only reference folder is blocked with clear message
        try {
            WorkspacePathGuard.resolveForWrite(context, refSrc.toString());
            fail("Expected read-only reference folder write to be blocked");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("read-only reference folder"));
            assertTrue(expected.getMessage().contains("smart-cloud-risk"));
        }
    }

    @Test
    public void writableAdditionalFolderAllowsNormalWritesButProtectsSensitivePaths() throws Exception {
        Path primary = temporaryFolder.newFolder("earlywarning-rw").toPath().toAbsolutePath().normalize();
        Path algo = temporaryFolder.newFolder("pingdingshan-algo").toPath().toAbsolutePath().normalize();
        Path targetFile = algo.resolve("src").resolve("Model.py");
        Files.createDirectories(targetFile.getParent());

        WorkspaceContext context = WorkspaceContext.builder()
                .rootPath(primary.toString())
                .additionalFolders(Arrays.asList(
                        WorkspaceFolder.builder().path(algo.toString()).alias("平顶山-算法").writable(true).build()
                ))
                .build();

        assertEquals(targetFile, WorkspacePathGuard.resolveForWrite(context, targetFile.toString()));

        // Sensitive paths inside the writable additional folder remain blocked
        try {
            WorkspacePathGuard.resolveForWrite(context, algo.resolve(".git").resolve("hooks").resolve("pre-commit").toString());
            fail("Expected .git/hooks inside writable additional folder to be blocked");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains(".git/hooks") || expected.getMessage().contains("blocked"));
        }

        try {
            WorkspacePathGuard.resolveForWrite(context, algo.resolve(".ssh").resolve("id_rsa").toString());
            fail("Expected .ssh inside writable additional folder to be blocked");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("sensitive directory") || expected.getMessage().contains("blocked"));
        }

        // ApplyPatch inside writable additional folder works (both Update and Add) without ../ prefix
        Files.write(targetFile, "x = 1\n".getBytes(StandardCharsets.UTF_8));
        ApplyPatchToolExecutor patchExecutor = new ApplyPatchToolExecutor(context);
        String patchText = "*** Begin Patch\n*** Update File: " + targetFile.toString().replace('\\', '/')
                + "\n@@\n-x = 1\n+x = 2\n*** End Patch";
        String patchJson = "{\"patch\":\"" + patchText.replace("\\", "\\\\").replace("\n", "\\n") + "\"}";
        String patchResult = patchExecutor.execute(AgentToolCall.builder()
                .name("apply_patch")
                .arguments(patchJson)
                .build());
        assertFalse(patchResult.contains(".."));
        assertEquals("x = 2", new String(Files.readAllBytes(targetFile), StandardCharsets.UTF_8).trim());

        Path addedInAlgo = algo.resolve("src").resolve("Helper.py");
        String addPatch = "*** Begin Patch\n*** Add File: " + addedInAlgo.toString().replace('\\', '/')
                + "\n+def helper():\n+    return 1\n*** End Patch";
        String addJson = "{\"patch\":\"" + addPatch.replace("\\", "\\\\").replace("\n", "\\n") + "\"}";
        patchExecutor.execute(AgentToolCall.builder().name("apply_patch").arguments(addJson).build());
        assertTrue(Files.exists(addedInAlgo));

        // Leading-slash workspace-relative shorthand still targets primary workspace root
        String relSlashPatch = "*** Begin Patch\n*** Add File: /primary-note.txt\n+ok\n*** End Patch";
        String relSlashJson = "{\"patch\":\"" + relSlashPatch.replace("\n", "\\n") + "\"}";
        patchExecutor.execute(AgentToolCall.builder().name("apply_patch").arguments(relSlashJson).build());
        assertTrue(Files.exists(primary.resolve("primary-note.txt")));

        // System prompt lists additional folders with access badges
        String prompt = CodingContextPromptAssembler.mergeSystemPrompt("Base", context);
        assertTrue(prompt.contains("Additional workspace folders:"));
        assertTrue(prompt.contains("平顶山-算法"));
        assertTrue(prompt.contains("[read-write]"));
    }
}
