package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Safe worktree cleanup regression coverage: dirty, fenced-marker and Edge conflict-store drafts
 * must never be deleted by {@link WorktreeBindingStore#cleanupTaskWorktree(String)}.
 */
public class WorktreeBindingStoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void fencedMarkerPreservesWorktreeOnCleanup() throws Exception {
        Path workspace = tmp.newFolder("wt-fenced-ws").toPath();
        Path wt = workspace.resolve(".worktrees").resolve("task-fenced");
        Files.createDirectories(wt.resolve(".git"));
        Assert.assertTrue(EdgeFencingConflictSupport.writeFencedWorktreeMarker(wt, "task-fenced",
                "exec-fenced", HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, System.currentTimeMillis()));
        WorktreeBindingStore store = new WorktreeBindingStore(workspace);
        Map<String, String> binding = new LinkedHashMap<String, String>();
        binding.put("path", wt.toString());
        binding.put("branch", "harness/task-fenced");
        store.putBinding("task-fenced", binding);

        Map<String, Object> result = store.cleanupTaskWorktree("task-fenced");
        Assert.assertEquals(Boolean.FALSE, result.get("cleaned"));
        Assert.assertEquals("FENCED_DRAFT_PRESERVED", result.get("reason"));
        Assert.assertEquals(Boolean.TRUE, result.get("preservedDraft"));
        Assert.assertTrue("fenced worktree must be preserved", Files.isDirectory(wt));
        Assert.assertNotNull("binding must be retained for fenced draft", store.getBinding("task-fenced"));
    }

    @Test
    public void dirtyWorktreePreservesUncommittedChangesOnCleanup() throws Exception {
        Path workspace = tmp.newFolder("wt-dirty-ws").toPath();
        Path wt = workspace.resolve(".worktrees").resolve("task-dirty");
        Files.createDirectories(wt);
        git(wt, "init");
        Files.write(wt.resolve("draft.txt"), "uncommitted\n".getBytes(StandardCharsets.UTF_8));
        WorktreeBindingStore store = new WorktreeBindingStore(workspace);
        Map<String, String> binding = new LinkedHashMap<String, String>();
        binding.put("path", wt.toString());
        store.putBinding("task-dirty", binding);

        Map<String, Object> result = store.cleanupTaskWorktree("task-dirty");
        Assert.assertEquals(Boolean.FALSE, result.get("cleaned"));
        Assert.assertEquals("UNCOMMITTED_CHANGES_PRESERVED", result.get("reason"));
        Assert.assertEquals(Boolean.TRUE, result.get("preservedDraft"));
        Assert.assertTrue(Files.isRegularFile(wt.resolve("draft.txt")));
    }

    @Test
    public void externalEdgeConflictStorePreservesWorktreeOnCleanup() throws Exception {
        Path workspace = tmp.newFolder("wt-ext-ws").toPath();
        Path wt = workspace.resolve(".worktrees").resolve("task-edge-fenced");
        Files.createDirectories(wt);
        git(wt, "init");
        Path edgeStateDir = tmp.newFolder("edge-state").toPath();
        EdgeFencingConflictSupport.ConflictStore edgeConflicts =
                new EdgeFencingConflictSupport.ConflictStore(edgeStateDir);
        edgeConflicts.record(EdgeFencingConflictSupport.EdgeSyncConflictRecord.builder()
                .conflictId("conflict_edge_1")
                .code(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED)
                .executionId("exec-1")
                .taskId("task-edge-fenced")
                .nodeId("edge-node-1")
                .reason("EPOCH_FENCED")
                .status(EdgeFencingConflictSupport.STATUS_PENDING)
                .occurredAtEpochMs(1000L)
                .build());
        WorktreeBindingStore store = new WorktreeBindingStore(workspace);
        store.registerExternalConflictStoreDir(edgeStateDir);
        Map<String, String> binding = new LinkedHashMap<String, String>();
        binding.put("path", wt.toString());
        store.putBinding("task-edge-fenced", binding);

        Map<String, Object> result = store.cleanupTaskWorktree("task-edge-fenced");
        Assert.assertEquals(Boolean.FALSE, result.get("cleaned"));
        Assert.assertEquals("FENCED_DRAFT_PRESERVED", result.get("reason"));
        Assert.assertTrue(Files.isDirectory(wt));
    }

    private static void git(Path dir, String... args) throws Exception {
        java.util.List<String> cmd = new java.util.ArrayList<String>();
        cmd.add("git");
        for (String a : args) {
            cmd.add(a);
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        byte[] buf = new byte[4096];
        while (p.getInputStream().read(buf) != -1) {
            // drain
        }
        Assert.assertEquals("git command failed", 0, p.waitFor());
    }
}
