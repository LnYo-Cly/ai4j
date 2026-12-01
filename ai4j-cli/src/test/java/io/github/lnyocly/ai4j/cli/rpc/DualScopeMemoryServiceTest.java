package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class DualScopeMemoryServiceTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testDualScopeCrudCanonicalFrontmatterAndMemoryIndex() throws Exception {
        Path home = tempFolder.newFolder("home").toPath();
        Path workspace = tempFolder.newFolder("my-workspace").toPath();
        DualScopeMemoryService service = new DualScopeMemoryService(workspace, home);

        assertEquals(home.resolve(".ai4j").resolve("memory").normalize(), service.getGlobalMemoryDir());
        String expectedHash = DualScopeMemoryService.computeWorkspaceHash12(workspace);
        assertEquals(12, expectedHash.length());
        assertEquals(home.resolve(".ai4j").resolve("projects").resolve(expectedHash).resolve("memory").normalize(),
                service.getProjectMemoryDir());

        // Save global user memory
        ObjectNode userMem = CliJson.newObject();
        userMem.put("name", "Owner Coding Style");
        userMem.put("description", "Prefer concise Java 8 code");
        userMem.put("type", "user");
        userMem.put("content", "Always keep ai4j modules strictly Java 8 compatible.");
        Map<String, Object> savedUser = service.saveMemory(userMem, "sess-001");
        assertEquals(Boolean.TRUE, savedUser.get("saved"));

        @SuppressWarnings("unchecked")
        Map<String, Object> userObj = (Map<String, Object>) savedUser.get("memory");
        assertEquals("global", userObj.get("scope"));
        assertEquals("user", userObj.get("type"));

        Path savedUserFile = service.getGlobalMemoryDir().resolve(String.valueOf(userObj.get("filename")));
        assertTrue(Files.isRegularFile(savedUserFile));
        String rawMarkdown = new String(Files.readAllBytes(savedUserFile), StandardCharsets.UTF_8);
        assertTrue(rawMarkdown.contains("metadata:"));
        assertTrue(rawMarkdown.contains("node_type: memory"));
        assertTrue(rawMarkdown.contains("type: user"));
        assertTrue(rawMarkdown.contains("scope: global"));
        assertTrue(rawMarkdown.contains("originSessionId: sess-001"));
        assertTrue(rawMarkdown.contains("provenance: user"));

        // Save project reference memory
        ObjectNode projMem = CliJson.newObject();
        projMem.put("name", "Build Command");
        projMem.put("description", "Maven verify command");
        projMem.put("type", "reference");
        projMem.put("content", "Run mvn -pl ai4j-cli test with JDK 17.");
        Map<String, Object> savedProj = service.saveMemory(projMem, "sess-001");
        assertEquals(Boolean.TRUE, savedProj.get("saved"));

        // Verify MEMORY.md generated in both dirs and session context excerpt contains both
        assertTrue(Files.isRegularFile(service.getGlobalIndexFile()));
        assertTrue(Files.isRegularFile(service.getProjectIndexFile()));
        String excerpt = service.buildSessionContextExcerpt(8000);
        assertNotNull(excerpt);
        assertTrue(excerpt.contains("Owner Coding Style"));
        assertTrue(excerpt.contains("Build Command"));

        // Filter listing by scope & type
        Map<String, Object> allList = service.listMemories("all", "all");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> allMemories = (List<Map<String, Object>>) allList.get("memories");
        assertEquals(2, allMemories.size());
        assertTrue(((Number) allList.get("indexLines")).intValue() >= 4);

        Map<String, Object> onlyGlobal = service.listMemories("global", "user");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> globalMemories = (List<Map<String, Object>>) onlyGlobal.get("memories");
        assertEquals(1, globalMemories.size());
        assertEquals("Owner Coding Style", globalMemories.get(0).get("name"));

        // Delete global memory
        Map<String, Object> delRes = service.deleteMemory(String.valueOf(userObj.get("id")), "global");
        assertEquals(Boolean.TRUE, delRes.get("deleted"));
        Map<String, Object> afterDel = service.listMemories("global", "all");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> afterGlobal = (List<Map<String, Object>>) afterDel.get("memories");
        assertTrue(afterGlobal.isEmpty());
    }

    @Test
    public void testReadsBothNestedAndFlatClaudeCodeFrontmatterAndImportsDeduplicated() throws Exception {
        Path home = tempFolder.newFolder("home-claude").toPath();
        Path workspace = tempFolder.newFolder("ws-claude").toPath();

        // Create Claude Code flat frontmatter memories under ~/.claude/projects/<slug>/memory/
        Path claudeMemDir = home.resolve(".claude").resolve("projects").resolve("demo-proj").resolve("memory");
        Files.createDirectories(claudeMemDir);

        String flatUserMd = "---\n"
                + "name: User Preferences\n"
                + "description: Flat Claude Code user memory\n"
                + "type: user\n"
                + "---\n\n"
                + "User prefers concise bullet points and no emojis.\n";
        Files.write(claudeMemDir.resolve("user_prefs.md"), flatUserMd.getBytes(StandardCharsets.UTF_8));

        String flatFeedbackMd = "---\n"
                + "name: Never Skip Tests\n"
                + "description: Always verify with mvn test\n"
                + "type: feedback\n"
                + "---\n\n"
                + "Always run targeted JUnit tests before reporting completion.\n";
        Files.write(claudeMemDir.resolve("feedback_tests.md"), flatFeedbackMd.getBytes(StandardCharsets.UTF_8));

        // Also write a MEMORY.md in claude dir which must be skipped
        Files.write(claudeMemDir.resolve("MEMORY.md"), "# Index\n- user_prefs.md\n".getBytes(StandardCharsets.UTF_8));

        DualScopeMemoryService service = new DualScopeMemoryService(workspace, home);

        // Dry run should report 2 candidates without writing files
        Map<String, Object> dryRes = service.importFromClaudeCode(true);
        assertEquals(Integer.valueOf(2), dryRes.get("importedCount"));
        assertEquals(Integer.valueOf(0), dryRes.get("skippedCount"));
        assertFalse(Files.exists(service.getGlobalIndexFile()));

        // Real import writes canonical frontmatter and rebuilds MEMORY.md
        Map<String, Object> importRes = service.importFromClaudeCode(false);
        assertEquals(Integer.valueOf(2), importRes.get("importedCount"));
        assertEquals(Integer.valueOf(0), importRes.get("skippedCount"));

        // Second import skips both as duplicates
        Map<String, Object> secondImport = service.importFromClaudeCode(false);
        assertEquals(Integer.valueOf(0), secondImport.get("importedCount"));
        assertEquals(Integer.valueOf(2), secondImport.get("skippedCount"));

        // Verify imported user memory landed in global, feedback landed in project
        Map<String, Object> globals = service.listMemories("global", "user");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> gList = (List<Map<String, Object>>) globals.get("memories");
        assertEquals(1, gList.size());
        assertEquals("User Preferences", gList.get(0).get("name"));
        assertEquals("claude-import", gList.get(0).get("provenance"));

        Map<String, Object> projects = service.listMemories("project", "feedback");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pList = (List<Map<String, Object>>) projects.get("memories");
        assertEquals(1, pList.size());
        assertEquals("Never Skip Tests", pList.get(0).get("name"));
    }

    @Test
    public void testMemoryIndexRespects200LineAnd25KbCapAndDreamConsolidationDeduplicates() throws Exception {
        Path home = tempFolder.newFolder("home-cap").toPath();
        Path workspace = tempFolder.newFolder("ws-cap").toPath();
        DualScopeMemoryService service = new DualScopeMemoryService(workspace, home);

        // Create 230 project memories to exceed 200-line budget
        Path projDir = service.getProjectMemoryDir();
        Files.createDirectories(projDir);
        for (int i = 0; i < 230; i++) {
            String md = "---\n"
                    + "name: Entry " + i + "\n"
                    + "description: Description for entry number " + i + " with extra details\n"
                    + "metadata:\n"
                    + "  node_type: memory\n"
                    + "  type: project\n"
                    + "  scope: project\n"
                    + "  modified: 2026-01-01T00:00:00Z\n"
                    + "  provenance: user\n"
                    + "---\n\nBody content " + i + "\n";
            Files.write(projDir.resolve("entry-" + i + ".md"), md.getBytes(StandardCharsets.UTF_8));
        }

        // Write a duplicate file with same content/name in global dir to test Dream deduplication
        Path globalDir = service.getGlobalMemoryDir();
        Files.createDirectories(globalDir);
        String dup1 = "---\nname: Same Pref\ndescription: older\ntype: user\nmodified: 2026-01-01T00:00:00Z\n---\n\nAlways use UTF-8.\n";
        String dup2 = "---\nname: Same Pref\ndescription: newer\ntype: user\nmodified: 2026-06-01T00:00:00Z\n---\n\nAlways use UTF-8.\n";
        Files.write(globalDir.resolve("pref-old.md"), dup1.getBytes(StandardCharsets.UTF_8));
        Files.write(globalDir.resolve("pref-new.md"), dup2.getBytes(StandardCharsets.UTF_8));

        // Run Dream consolidation via HarnessDreamEngine
        HarnessControlPlaneService cp = new HarnessControlPlaneService(workspace, null, null, null);
        HarnessDreamEngine dream = new HarnessDreamEngine(workspace, cp, null);
        dream.setDualScopeMemoryService(service);
        Map<String, Object> dreamRes = dream.runDreamCycle(true, Instant.now(), null);
        assertEquals(Boolean.TRUE, dreamRes.get("ok"));

        @SuppressWarnings("unchecked")
        Map<String, Object> dualReport = (Map<String, Object>) dreamRes.get("dualScopeMemory");
        assertNotNull(dualReport);
        assertEquals(Integer.valueOf(1), dualReport.get("deduplicatedGlobal"));
        assertEquals(Integer.valueOf(1), dualReport.get("globalCount"));

        // Verify MEMORY.md cap (<= 200 lines AND <= 25KB)
        byte[] indexBytes = Files.readAllBytes(service.getProjectIndexFile());
        assertTrue("MEMORY.md exceeded 25KB: " + indexBytes.length, indexBytes.length <= DualScopeMemoryService.MAX_INDEX_BYTES);
        String indexText = new String(indexBytes, StandardCharsets.UTF_8).trim();
        int lineCount = indexText.split("\n", -1).length;
        assertTrue("MEMORY.md exceeded 200 lines: " + lineCount, lineCount <= DualScopeMemoryService.MAX_INDEX_LINES);
    }
}
