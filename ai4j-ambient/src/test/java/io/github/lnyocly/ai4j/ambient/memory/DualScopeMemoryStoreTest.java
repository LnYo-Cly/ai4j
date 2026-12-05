package io.github.lnyocly.ai4j.ambient.memory;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DualScopeMemoryStoreTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void crudAcrossGlobalAndProjectScopesMaintainsCanonicalFrontmatterAndSortedIndex() throws Exception {
        Path homeDir = temporaryFolder.newFolder("ai4j-home").toPath();
        Path workspaceDir = temporaryFolder.newFolder("my-workspace").toPath();
        DualScopeMemoryStore store = new DualScopeMemoryStore(homeDir, workspaceDir);

        String expectedHash = DualScopeMemoryStore.projectHash(workspaceDir);
        assertEquals(12, expectedHash.length());
        assertEquals(homeDir.resolve("memory"), store.getGlobalMemoryDir());
        assertEquals(homeDir.resolve("projects").resolve(expectedHash).resolve("memory"), store.getProjectMemoryDir());

        StructuredMemoryEntry globalSaved = store.save(StructuredMemoryEntry.builder()
                .name("User Preferences")
                .description("Prefers concise Java 8 answers")
                .type(StructuredMemoryType.USER)
                .scope(StructuredMemoryScope.GLOBAL)
                .originSessionId("sess-global-1")
                .modified("2026-12-01T10:00:00Z")
                .provenance("user")
                .body("Always target Java 8 compatibility and JUnit 4.")
                .build());

        StructuredMemoryEntry projectOlder = store.save(StructuredMemoryEntry.builder()
                .name("Build Baseline")
                .description("Maven 3.9.5 with JDK 17 targeting Java 8")
                .type(StructuredMemoryType.PROJECT)
                .scope(StructuredMemoryScope.PROJECT)
                .originSessionId("sess-proj-1")
                .modified("2026-12-01T11:00:00Z")
                .provenance("user")
                .body("Run targeted mvn -pl tests before install.")
                .build());

        StructuredMemoryEntry projectNewer = store.save(StructuredMemoryEntry.builder()
                .name("Release Checklist")
                .description("Link to deployment runbook")
                .type(StructuredMemoryType.REFERENCE)
                .scope(StructuredMemoryScope.PROJECT)
                .originSessionId("sess-proj-2")
                .modified("2026-12-01T12:30:00Z")
                .provenance("agent")
                .body("Check docs/05-TEST-QA/Regression-SSoT.md before tagging.")
                .build());

        assertNotNull(globalSaved.getFilePath());
        assertTrue(Files.isRegularFile(store.getGlobalMemoryDir().resolve(globalSaved.getId() + ".md")));
        assertTrue(Files.isRegularFile(store.getProjectMemoryDir().resolve(projectOlder.getId() + ".md")));

        // Verify canonical frontmatter on disk
        String rawProjectFile = new String(
                Files.readAllBytes(store.getProjectMemoryDir().resolve(projectOlder.getId() + ".md")),
                StandardCharsets.UTF_8
        );
        assertTrue(rawProjectFile.contains("name: Build Baseline"));
        assertTrue(rawProjectFile.contains("description: \"Maven 3.9.5 with JDK 17 targeting Java 8\""));
        assertTrue(rawProjectFile.contains("metadata:\n"));
        assertTrue(rawProjectFile.contains("  node_type: memory\n"));
        assertTrue(rawProjectFile.contains("  type: project\n"));
        assertTrue(rawProjectFile.contains("  scope: project\n"));
        assertTrue(rawProjectFile.contains("  originSessionId: sess-proj-1\n"));
        assertTrue(rawProjectFile.contains("  modified: 2026-12-01T11:00:00Z\n"));
        assertTrue(rawProjectFile.contains("  provenance: user\n"));
        assertTrue(rawProjectFile.contains("Run targeted mvn -pl tests before install."));

        // Read back & list
        StructuredMemoryEntry fetched = store.get(StructuredMemoryScope.PROJECT, projectOlder.getId());
        assertNotNull(fetched);
        assertEquals("Build Baseline", fetched.getName());
        assertEquals(StructuredMemoryType.PROJECT, fetched.getType());
        assertEquals(StructuredMemoryScope.PROJECT, fetched.getScope());
        assertEquals("sess-proj-1", fetched.getOriginSessionId());
        assertEquals("2026-12-01T11:00:00Z", fetched.getModified());
        assertEquals("user", fetched.getProvenance());

        List<StructuredMemoryEntry> projectList = store.list(StructuredMemoryScope.PROJECT);
        assertEquals(2, projectList.size());
        assertEquals(projectNewer.getId(), projectList.get(0).getId());
        assertEquals(projectOlder.getId(), projectList.get(1).getId());

        assertEquals(3, store.listAll().size());
        assertEquals(1, store.listByType(null, StructuredMemoryType.REFERENCE).size());
        assertEquals(1, store.search("runbook").size());

        // Verify MEMORY.md index format & modified desc ordering
        String projectIndex = store.readIndex(StructuredMemoryScope.PROJECT);
        String[] indexLines = projectIndex.trim().split("\n");
        assertEquals(2, indexLines.length);
        assertEquals("- [Release Checklist](" + projectNewer.getId() + ".md) \u2014 Link to deployment runbook", indexLines[0]);
        assertEquals("- [Build Baseline](" + projectOlder.getId() + ".md) \u2014 Maven 3.9.5 with JDK 17 targeting Java 8", indexLines[1]);

        // Update existing entry
        store.save(fetched.toBuilder()
                .description("Updated Maven guidance")
                .modified("2026-12-01T13:00:00Z")
                .body("Updated body text.")
                .build());
        StructuredMemoryEntry updated = store.get(StructuredMemoryScope.PROJECT, projectOlder.getId());
        assertEquals("Updated Maven guidance", updated.getDescription());
        assertEquals("Updated body text.", updated.getBody());

        String updatedIndex = store.readIndex(StructuredMemoryScope.PROJECT);
        assertTrue(updatedIndex.startsWith("- [Build Baseline]("));

        // Delete entry & verify index rebuilt
        assertTrue(store.delete(StructuredMemoryScope.PROJECT, projectOlder.getId()));
        assertFalse(store.delete(StructuredMemoryScope.PROJECT, projectOlder.getId()));
        assertNull(store.get(StructuredMemoryScope.PROJECT, projectOlder.getId()));
        assertEquals(1, store.list(StructuredMemoryScope.PROJECT).size());
        assertFalse(store.readIndex(StructuredMemoryScope.PROJECT).contains("Build Baseline"));
    }

    @Test
    public void parsesBothNestedMetadataAndFlatTopLevelFrontmatter() {
        String nestedMarkdown = "---\n"
                + "name: Nested Entry\n"
                + "description: \"Uses nested metadata block: v1\"\n"
                + "metadata:\n"
                + "  node_type: memory\n"
                + "  type: feedback\n"
                + "  scope: global\n"
                + "  originSessionId: sess-nested-9\n"
                + "  modified: 2026-12-01T12:00:00Z\n"
                + "  provenance: user\n"
                + "---\n"
                + "Do not mock databases in integration tests.\n";

        StructuredMemoryEntry nested = DualScopeMemoryStore.parseMarkdown(nestedMarkdown, StructuredMemoryScope.PROJECT, null);
        assertEquals("Nested Entry", nested.getName());
        assertEquals("Uses nested metadata block: v1", nested.getDescription());
        assertEquals(StructuredMemoryType.FEEDBACK, nested.getType());
        assertEquals(StructuredMemoryScope.GLOBAL, nested.getScope());
        assertEquals("sess-nested-9", nested.getOriginSessionId());
        assertEquals("2026-12-01T12:00:00Z", nested.getModified());
        assertEquals("user", nested.getProvenance());
        assertEquals("Do not mock databases in integration tests.", nested.getBody());

        String flatClaudeMarkdown = "\uFEFF---\r\n"
                + "name: Flat Claude Memory\r\n"
                + "description: 'Legacy flat frontmatter style'\r\n"
                + "type: reference\r\n"
                + "origin_session_id: claude-42\r\n"
                + "---\r\n"
                + "Linear project board URL: https://example.test/board\r\n";

        StructuredMemoryEntry flat = DualScopeMemoryStore.parseMarkdown(flatClaudeMarkdown, null, null);
        assertEquals("Flat Claude Memory", flat.getName());
        assertEquals("Legacy flat frontmatter style", flat.getDescription());
        assertEquals(StructuredMemoryType.REFERENCE, flat.getType());
        assertNull(flat.getScope());
        assertEquals("claude-42", flat.getOriginSessionId());
        assertEquals("Linear project board URL: https://example.test/board", flat.getBody());
    }

    @Test
    public void enforcesStrict200LineAnd25KbCapsOnMemoryIndex() throws Exception {
        Path homeDir = temporaryFolder.newFolder("ai4j-cap-lines-home").toPath();
        Path workspaceDir = temporaryFolder.newFolder("cap-lines-ws").toPath();
        DualScopeMemoryStore store = new DualScopeMemoryStore(homeDir, workspaceDir);

        // Create 215 short entries directly in project dir and rebuild index
        Path projectDir = store.getProjectMemoryDir();
        Files.createDirectories(projectDir);
        for (int i = 1; i <= 215; i++) {
            String ts = String.format("2026-12-01T%02d:%02d:%02dZ", (i / 3600) % 24, (i / 60) % 60, i % 60);
            StructuredMemoryEntry entry = StructuredMemoryEntry.builder()
                    .id(String.format("entry-%03d", i))
                    .name(String.format("Entry %03d", i))
                    .description("Short note " + i)
                    .type(StructuredMemoryType.PROJECT)
                    .scope(StructuredMemoryScope.PROJECT)
                    .modified(ts)
                    .body("Body " + i)
                    .build();
            Files.write(projectDir.resolve(entry.getId() + ".md"),
                    DualScopeMemoryStore.renderMarkdown(entry).getBytes(StandardCharsets.UTF_8));
        }

        String index = store.rebuildIndex(StructuredMemoryScope.PROJECT);
        List<String> lines = Files.readAllLines(store.getIndexFile(StructuredMemoryScope.PROJECT), StandardCharsets.UTF_8);
        assertEquals(DualScopeMemoryStore.MAX_INDEX_LINES, lines.size());
        assertTrue(index.getBytes(StandardCharsets.UTF_8).length <= DualScopeMemoryStore.MAX_INDEX_BYTES);
        // Most recent (entry-215) should be first; oldest (entry-001) should be capped out
        assertTrue(lines.get(0).contains("Entry 215"));
        assertFalse(index.contains("Entry 001"));

        // Verify 25 KB byte cap triggers before 200 lines when descriptions are large
        Path homeBytes = temporaryFolder.newFolder("ai4j-cap-bytes-home").toPath();
        DualScopeMemoryStore byteStore = new DualScopeMemoryStore(homeBytes, workspaceDir);
        Path byteProjectDir = byteStore.getProjectMemoryDir();
        Files.createDirectories(byteProjectDir);

        StringBuilder longDesc = new StringBuilder();
        for (int k = 0; k < 40; k++) {
            longDesc.append("0123456789");
        }
        String desc400 = longDesc.toString();

        for (int i = 1; i <= 100; i++) {
            String ts = String.format("2026-12-01T12:%02d:%02dZ", i / 60, i % 60);
            StructuredMemoryEntry entry = StructuredMemoryEntry.builder()
                    .id(String.format("big-%03d", i))
                    .name(String.format("Big %03d", i))
                    .description(desc400)
                    .type(StructuredMemoryType.PROJECT)
                    .scope(StructuredMemoryScope.PROJECT)
                    .modified(ts)
                    .body("Body")
                    .build();
            Files.write(byteProjectDir.resolve(entry.getId() + ".md"),
                    DualScopeMemoryStore.renderMarkdown(entry).getBytes(StandardCharsets.UTF_8));
        }

        String byteIndex = byteStore.rebuildIndex(StructuredMemoryScope.PROJECT);
        byte[] indexBytes = Files.readAllBytes(byteStore.getIndexFile(StructuredMemoryScope.PROJECT));
        List<String> byteLines = Files.readAllLines(byteStore.getIndexFile(StructuredMemoryScope.PROJECT), StandardCharsets.UTF_8);
        assertTrue("Index bytes should be <= 25KB but was " + indexBytes.length,
                indexBytes.length <= DualScopeMemoryStore.MAX_INDEX_BYTES);
        assertTrue("Byte cap should stop before 200 lines", byteLines.size() < 100);
        assertTrue(byteLines.size() > 50);
        assertTrue(byteIndex.startsWith("- [Big 100]"));
    }

    @Test
    public void importsFromClaudeCodeSkippingIndexAndDeduplicatingByName() throws Exception {
        Path homeDir = temporaryFolder.newFolder("ai4j-import-home").toPath();
        Path workspaceDir = temporaryFolder.newFolder("import-ws").toPath();
        DualScopeMemoryStore store = new DualScopeMemoryStore(homeDir, workspaceDir);

        // Pre-seed one existing entry to verify deduplication against existing store
        store.save(StructuredMemoryEntry.builder()
                .name("Existing Rule")
                .description("Already present in AI4J")
                .type(StructuredMemoryType.FEEDBACK)
                .scope(StructuredMemoryScope.GLOBAL)
                .modified("2026-12-01T09:00:00Z")
                .body("Keep existing.")
                .build());

        // Build mock ~/.claude/projects/*/memory/*.md tree
        Path claudeRoot = temporaryFolder.newFolder("mock-claude").toPath();
        Path projAMem = claudeRoot.resolve("projects").resolve("proj-alpha").resolve("memory");
        Path projBMem = claudeRoot.resolve("projects").resolve("proj-beta").resolve("memory");
        Files.createDirectories(projAMem);
        Files.createDirectories(projBMem);

        // MEMORY.md should be skipped
        Files.write(projAMem.resolve("MEMORY.md"),
                "- [Ignored Index](user_role.md) — index file\n".getBytes(StandardCharsets.UTF_8));

        // Flat user memory -> GLOBAL
        Files.write(projAMem.resolve("user_role.md"), ("---\n"
                + "name: Developer Profile\n"
                + "description: Senior Java backend engineer\n"
                + "type: user\n"
                + "---\n"
                + "Works primarily on ai4j-sdk.\n").getBytes(StandardCharsets.UTF_8));

        // Flat project memory -> PROJECT
        Files.write(projAMem.resolve("project_freeze.md"), ("---\n"
                + "name: Release Freeze\n"
                + "description: Merge freeze window\n"
                + "type: project\n"
                + "---\n"
                + "Freeze starts Thursday.\n").getBytes(StandardCharsets.UTF_8));

        // Duplicate of existing AI4J entry -> skipped
        Files.write(projBMem.resolve("dup_existing.md"), ("---\n"
                + "name: existing rule\n"
                + "description: Duplicate of pre-seeded entry\n"
                + "type: feedback\n"
                + "---\n"
                + "Should be skipped.\n").getBytes(StandardCharsets.UTF_8));

        // Duplicate of proj-alpha entry -> skipped
        Files.write(projBMem.resolve("dup_batch.md"), ("---\n"
                + "name: Release Freeze\n"
                + "description: Duplicate across projects\n"
                + "type: project\n"
                + "---\n"
                + "Duplicate.\n").getBytes(StandardCharsets.UTF_8));

        // Nested metadata format -> respects explicit scope
        Files.write(projBMem.resolve("nested_ref.md"), ("---\n"
                + "name: Issue Tracker\n"
                + "description: \"Primary Jira board\"\n"
                + "metadata:\n"
                + "  node_type: memory\n"
                + "  type: reference\n"
                + "  scope: project\n"
                + "  modified: 2026-12-01T14:00:00Z\n"
                + "---\n"
                + "Track bugs in AI4J board.\n").getBytes(StandardCharsets.UTF_8));

        // Dry run first: must NOT write imported files
        DualScopeMemoryStore.ImportReport dryReport = store.importFromClaudeCode(claudeRoot, true);
        assertTrue(dryReport.isDryRun());
        assertEquals(5, dryReport.getScannedCount());
        assertEquals(3, dryReport.getImportedCount());
        assertEquals(2, dryReport.getSkippedDuplicateCount());
        assertEquals(0, dryReport.getSkippedInvalidCount());
        assertEquals(1, store.list(StructuredMemoryScope.GLOBAL).size());
        assertEquals(0, store.list(StructuredMemoryScope.PROJECT).size());

        // Real import
        DualScopeMemoryStore.ImportReport realReport = store.importFromClaudeCode(claudeRoot, false);
        assertFalse(realReport.isDryRun());
        assertEquals(5, realReport.getScannedCount());
        assertEquals(3, realReport.getImportedCount());
        assertEquals(2, realReport.getSkippedDuplicateCount());
        assertEquals(0, realReport.getSkippedInvalidCount());

        // Verify persisted scopes & indexes
        List<StructuredMemoryEntry> globals = store.list(StructuredMemoryScope.GLOBAL);
        List<StructuredMemoryEntry> projects = store.list(StructuredMemoryScope.PROJECT);
        assertEquals(2, globals.size()); // Existing Rule + Developer Profile
        assertEquals(2, projects.size()); // Release Freeze + Issue Tracker

        assertTrue(store.readIndex(StructuredMemoryScope.GLOBAL).contains("Developer Profile"));
        assertTrue(store.readIndex(StructuredMemoryScope.PROJECT).contains("Release Freeze"));
        assertTrue(store.readIndex(StructuredMemoryScope.PROJECT).contains("Issue Tracker"));

        // Running import a second time should deduplicate everything
        DualScopeMemoryStore.ImportReport rerun = store.importFromClaudeCode(claudeRoot, false);
        assertEquals(0, rerun.getImportedCount());
        assertEquals(5, rerun.getSkippedDuplicateCount());
    }
}
