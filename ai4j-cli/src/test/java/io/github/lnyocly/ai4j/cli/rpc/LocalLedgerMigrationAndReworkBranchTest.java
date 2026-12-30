package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.TaskRecord;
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Regression coverage for the W2-B Batch 2 CLI slice: real executable {@code MIGRATE_PLANNED}
 * semantics (idempotent import + read-only archive) and same-branch rework reuse.
 */
public class LocalLedgerMigrationAndReworkBranchTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void importIdempotentImportsLocalLedgerAndSecondRunSkipsAll() throws Exception {
        Path workspace = tmp.newFolder("migrate-ws").toPath();
        Path sourceDir = workspace.resolve(".ai4j").resolve("harness");
        HarnessActor owner = HarnessActor.owner("migration-test");

        FileHarnessStore sourceStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(sourceDir).harnessId("default").build());
        HarnessCommandGateway sourceGateway = new HarnessCommandGateway(sourceStore);
        sourceGateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-mig-1").title("Local task one").goal("Migrate me").build(), owner);
        sourceGateway.recordFact(HarnessFactSpec.builder()
                .factId("fact-mig-1").taskId("task-mig-1").statement("Local fact one")
                .source("local").confidence("high").build(), owner);
        sourceGateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId("dec-mig-1").taskId("task-mig-1").question("Keep local?")
                .chosenOption("Archive read-only").rationale("explicit").build(), owner);
        sourceGateway.close();

        Path targetDir = tmp.newFolder("migrate-target").toPath().resolve("harness");
        FileHarnessStore targetStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(targetDir).harnessId("migrated").build());
        HarnessCommandGateway targetGateway = new HarnessCommandGateway(targetStore);
        String scopeKey = "remote::center-a::t1::proj-a::" + workspace.toString().replace('\\', '/');

        LocalLedgerMigrationService service = new LocalLedgerMigrationService();
        LocalLedgerMigrationService.MigrationResult first =
                service.importIdempotent(workspace, targetGateway, scopeKey, owner);
        assertEquals(LocalLedgerMigrationService.STATUS_MIGRATED, first.status);
        assertEquals(1, first.migratedTasks);
        assertEquals(1, first.migratedFacts);
        assertEquals(1, first.migratedDecisions);
        assertEquals(0, first.skippedCount);
        assertNotNull("receipt path must be reported", first.receiptPath);
        Path receipt = workspace.resolve(LocalLedgerMigrationService.RECEIPT_RELATIVE_PATH);
        assertTrue("migration receipt must exist", Files.isRegularFile(receipt));
        ObjectNode receiptJson = CliJson.parseObject(new String(Files.readAllBytes(receipt), StandardCharsets.UTF_8));
        assertEquals("MIGRATED", receiptJson.path("status").asText());
        assertTrue(receiptJson.path("readOnlyBackup").asBoolean());

        TaskRecord migratedTask = targetGateway.getTask("task-mig-1");
        assertNotNull("task must be imported with original id", migratedTask);
        assertEquals(scopeKey, migratedTask.getScopeKey());
        List<FactRecord> facts = targetGateway.listFactsInScope(scopeKey);
        assertEquals(1, facts.size());
        assertEquals("fact-mig-1", facts.get(0).getFactId());
        List<DecisionRecord> decisions = targetGateway.listDecisionsInScope(scopeKey);
        assertEquals(1, decisions.size());
        assertEquals("dec-mig-1", decisions.get(0).getDecisionId());

        LocalLedgerMigrationService.MigrationResult second =
                service.importIdempotent(workspace, targetGateway, scopeKey, owner);
        assertEquals(0, second.migratedTasks);
        assertEquals(0, second.migratedFacts);
        assertEquals(0, second.migratedDecisions);
        assertEquals("re-run must skip every already-present record", 3, second.skippedCount);
        assertEquals(1, targetGateway.listTasks().size());
        assertEquals(1, targetGateway.listFactsInScope(scopeKey).size());
        assertEquals(1, targetGateway.listDecisionsInScope(scopeKey).size());
        targetGateway.close();
    }

    @Test
    public void archiveReadOnlyMovesLedgerWithManifestAndUpdatesBindingStatus() throws Exception {
        Path workspace = tmp.newFolder("archive-ws").toPath();
        Path sourceDir = workspace.resolve(".ai4j").resolve("harness");
        HarnessActor owner = HarnessActor.owner("archive-test");
        FileHarnessStore sourceStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(sourceDir).harnessId("default").build());
        HarnessCommandGateway sourceGateway = new HarnessCommandGateway(sourceStore);
        sourceGateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-arch-1").title("Archive me").build(), owner);
        sourceGateway.close();
        Files.write(sourceDir.resolve("user-notes.txt"), "keep me\n".getBytes(StandardCharsets.UTF_8));

        Path stateDir = tmp.newFolder("archive-state").toPath();
        CenterBindingRegistryStore store = new CenterBindingRegistryStore(stateDir);
        CenterBindingRegistryStore.BindOutcome bound = store.bindProject(
                "center-a", "https://a.center.test", "t1", "proj-a", workspace.toString(),
                "archive-ws", CenterBindingRegistryStore.RESOLUTION_MIGRATE_PLANNED,
                null, Collections.<String>emptyList(), null);
        assertTrue(bound.bound);
        String scopeKey = bound.binding.getScopeKey();
        assertEquals("PLANNED", store.findByScopeKey(scopeKey).getMigrationStatus());
        assertFalse("MIGRATE_PLANNED must not activate remote policy before real migration",
                new ProjectIsolationPolicyStore(workspace).isRemoteCenterBound());

        LocalLedgerMigrationService service = new LocalLedgerMigrationService();
        LocalLedgerMigrationService.MigrationResult result =
                service.archiveReadOnly(workspace, store, scopeKey);
        assertEquals(LocalLedgerMigrationService.STATUS_ARCHIVED_READONLY, result.status);
        assertNotNull(result.archivePath);
        Path archiveDir = java.nio.file.Paths.get(result.archivePath);
        assertTrue("archive directory must exist", Files.isDirectory(archiveDir));
        assertTrue("archive path must be under .ai4j/harness-archive-*",
                archiveDir.getFileName().toString().startsWith("harness-archive-"));
        assertFalse("source ledger dir should be moved, not left as active ledger",
                Files.exists(sourceDir));
        assertTrue("user files must be preserved in archive",
                Files.isRegularFile(archiveDir.resolve("user-notes.txt")));
        Path manifest = archiveDir.resolve(LocalLedgerMigrationService.ARCHIVE_MANIFEST_FILENAME);
        assertTrue("READONLY_ARCHIVE.json manifest must exist", Files.isRegularFile(manifest));
        ObjectNode manifestJson = CliJson.parseObject(new String(Files.readAllBytes(manifest), StandardCharsets.UTF_8));
        assertTrue(manifestJson.path("readOnly").asBoolean());
        assertEquals("ARCHIVED_READONLY", manifestJson.path("status").asText());
        assertEquals(workspace.resolve(".ai4j").resolve("harness").toString(),
                manifestJson.path("originalPath").asText());

        assertEquals("ARCHIVED_READONLY", store.findByScopeKey(scopeKey).getMigrationStatus());
        assertTrue("remote center policy binding must be activated after archive",
                new ProjectIsolationPolicyStore(workspace).isRemoteCenterBound());
    }

    @Test
    public void reworkExecutionReusesExistingTaskBranchAndRebasesWhenBehind() throws Exception {
        Path root = tmp.newFolder("rework-branch").toPath();
        Path bare = root.resolve("bare.git");
        Path work = root.resolve("work");
        EdgeWorkspaceGitSupport.SystemCommandRunner real = new EdgeWorkspaceGitSupport.SystemCommandRunner();
        assertZero(real.run(root, Arrays.asList("git", "init", "--bare", bare.toString()), null, 60_000L));
        Files.createDirectories(work);
        assertZero(real.run(work, Arrays.asList("git", "init"), null, 60_000L));
        assertZero(real.run(work, Arrays.asList("git", "config", "user.email", "test@example.com"), null, 60_000L));
        assertZero(real.run(work, Arrays.asList("git", "config", "user.name", "Test User"), null, 60_000L));
        Files.write(work.resolve("README.md"), "# initial\n".getBytes(StandardCharsets.UTF_8));
        assertZero(real.run(work, Arrays.asList("git", "add", "."), null, 60_000L));
        assertZero(real.run(work, Arrays.asList("git", "commit", "-m", "init"), null, 60_000L));
        assertZero(real.run(work, Arrays.asList("git", "branch", "-M", "main"), null, 60_000L));
        assertZero(real.run(work, Arrays.asList("git", "remote", "add", "origin", bare.toString()), null, 60_000L));
        assertZero(real.run(work, Arrays.asList("git", "push", "-u", "origin", "main"), null, 60_000L));

        final List<List<String>> commands = new ArrayList<List<String>>();
        EdgeWorkspaceGitSupport.CommandRunner wrapper = new EdgeWorkspaceGitSupport.CommandRunner() {
            @Override
            public EdgeWorkspaceGitSupport.CommandResult run(Path dir, List<String> command,
                                                             Map<String, String> env, long timeoutMs) {
                commands.add(new ArrayList<String>(command));
                if (command != null && !command.isEmpty() && "gh".equals(command.get(0))) {
                    return new EdgeWorkspaceGitSupport.CommandResult(0, "Logged in to github.com");
                }
                if (command != null && command.size() >= 3 && "git".equals(command.get(0))
                        && "worktree".equals(command.get(1)) && "add".equals(command.get(2))) {
                    return new EdgeWorkspaceGitSupport.CommandResult(1, "simulated worktree add stop");
                }
                return real.run(dir, command, env, timeoutMs);
            }
        };
        EdgeWorkspaceGitSupport gitSupport = new EdgeWorkspaceGitSupport(wrapper);

        HarnessControlPlaneService cp = new HarnessControlPlaneService(
                work, () -> "sess-rework", () -> "agent:ceo", null);
        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(
                work, cp, () -> null, () -> "mock-model", null, null);
        try {
            String taskId = "task-rework-1";
            String existingBranch = "harness/rework-existing-branch";
            Map<String, String> binding = new LinkedHashMap<String, String>();
            binding.put("name", taskId);
            binding.put("branch", existingBranch);
            binding.put("path", work.resolve(".worktrees").resolve(taskId).toString());
            binding.put("baseSha", "deadbeef");
            orchestrator.worktreeBindingStore.putBinding(taskId, binding);

            FleetEdgeExecutionSupport support = new FleetEdgeExecutionSupport(orchestrator, gitSupport);
            ExecutionRecord exec = ExecutionRecord.builder()
                    .executionId("exec-rework-1")
                    .taskId(taskId)
                    .scopeKey("remote::scope")
                    .inputSummary("Address CHANGES_REQUESTED findings")
                    .parentExecutionId("exec-original-1")
                    .build();
            try {
                support.execute(exec, true, null);
                fail("expected simulated worktree failure to abort execution");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("GIT_WORKTREE_FAILED"));
            }

            boolean sawWorktreeAdd = false;
            for (List<String> cmd : commands) {
                if (cmd.size() >= 4 && "git".equals(cmd.get(0)) && "worktree".equals(cmd.get(1))
                        && "add".equals(cmd.get(2))) {
                    sawWorktreeAdd = true;
                    assertTrue("rework must reuse the existing branch, command was: " + cmd,
                            cmd.contains(existingBranch));
                    assertFalse("rework must never open a new branch name: " + cmd,
                            cmd.contains("harness/" + taskId));
                }
            }
            assertTrue("expected a git worktree add invocation", sawWorktreeAdd);

            // Recovery cannot take the rework path: that would silently replace the missing checkout.
            commands.clear();
            ExecutionRecord recovered = exec.toBuilder().parentExecutionId(null).checkpointId("saved").build();
            try {
                support.execute(recovered, true, new FleetEdgeWorkerRunner.ExecutionContext(recovered));
                fail("expected recovery to stop before creating a replacement worktree");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("Checkpoint worktree unavailable"));
            }
            for (List<String> cmd : commands) {
                assertFalse(cmd.toString(), cmd.contains("add") || cmd.contains("rebase"));
            }
            assertEquals(binding, orchestrator.worktreeBindingStore.getBinding(taskId));

            // Rebase pre-step: create a real worktree behind origin/main and rebase it forward.
            String rebaseBranch = "harness/rebase-check";
            Path wtPath = work.resolve(".worktrees").resolve("rebase-check");
            assertZero(real.run(work, Arrays.asList("git", "worktree", "add", "-b", rebaseBranch,
                    wtPath.toString(), "origin/main"), null, 60_000L));
            Files.write(work.resolve("main-only.txt"), "advanced main\n".getBytes(StandardCharsets.UTF_8));
            assertZero(real.run(work, Arrays.asList("git", "add", "main-only.txt"), null, 60_000L));
            assertZero(real.run(work, Arrays.asList("git", "commit", "-m", "advance main"), null, 60_000L));
            assertZero(real.run(work, Arrays.asList("git", "push", "origin", "main"), null, 60_000L));

            EdgeWorkspaceGitSupport.CommandResult rebase = gitSupport.rebaseOntoOriginMain(wtPath);
            assertEquals("rebase onto origin/main should succeed: " + rebase.output, 0, rebase.exitCode);
            assertTrue("rework worktree must contain the latest origin/main commit after rebase",
                    Files.isRegularFile(wtPath.resolve("main-only.txt")));
        } finally {
            cp.close();
        }
    }

    private static void assertZero(EdgeWorkspaceGitSupport.CommandResult result) {
        assertEquals("command failed: " + result.output, 0, result.exitCode);
    }
}
