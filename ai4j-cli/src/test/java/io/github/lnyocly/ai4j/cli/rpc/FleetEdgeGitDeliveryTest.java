package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import org.junit.Assert;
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
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Git delivery, preflight rejection, truncation, port isolation, cross-OS normalization and safe
 * worktree GC regression coverage for Fleet Edge CH3.
 */
public class FleetEdgeGitDeliveryTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void localBareRepoAutoCommitsPushesBranchAndReportsTruncatedDiff() throws Exception {
        Path root = tmp.newFolder("git-delivery").toPath();
        Path bare = root.resolve("bare.git");
        Path work = root.resolve("work");
        EdgeWorkspaceGitSupport.SystemCommandRunner real = new EdgeWorkspaceGitSupport.SystemCommandRunner();
        assertZero(run(real, root, "git", "init", "--bare", bare.toString()));
        Files.createDirectories(work);
        assertZero(run(real, work, "git", "init"));
        assertZero(run(real, work, "git", "config", "user.email", "test@example.com"));
        assertZero(run(real, work, "git", "config", "user.name", "Test User"));
        Files.write(work.resolve("README.md"), "# initial\n".getBytes(StandardCharsets.UTF_8));
        assertZero(run(real, work, "git", "add", "."));
        assertZero(run(real, work, "git", "commit", "-m", "init"));
        assertZero(run(real, work, "git", "branch", "-M", "main"));
        assertZero(run(real, work, "git", "remote", "add", "origin", bare.toString()));
        assertZero(run(real, work, "git", "push", "-u", "origin", "main"));
        String baseSha = run(real, work, "git", "rev-parse", "HEAD").output.trim();

        EdgeWorkspaceGitSupport.CommandRunner wrapper = new EdgeWorkspaceGitSupport.CommandRunner() {
            @Override
            public EdgeWorkspaceGitSupport.CommandResult run(Path dir, List<String> command, Map<String, String> env, long timeoutMs) {
                if (command != null && !command.isEmpty() && "gh".equals(command.get(0))) {
                    if (command.contains("auth")) {
                        return new EdgeWorkspaceGitSupport.CommandResult(0, "Logged in to github.com");
                    }
                    boolean isView = command.contains("view");
                    boolean hasPrUrl = false;
                    for (String a : command) {
                        if (a != null && a.contains("/pull/")) hasPrUrl = true;
                    }
                    if (isView && !hasPrUrl) {
                        return new EdgeWorkspaceGitSupport.CommandResult(1, "no pull requests found for branch");
                    }
                    if (isView && hasPrUrl) {
                        return new EdgeWorkspaceGitSupport.CommandResult(0,
                                "{\"url\":\"https://github.com/org/repo/pull/7\",\"mergeStateStatus\":\"CLEAN\","
                                        + "\"headRefOid\":\"abc123\",\"statusCheckRollup\":["
                                        + "{\"name\":\"build\",\"conclusion\":\"SUCCESS\"},"
                                        + "{\"name\":\"code-health\",\"conclusion\":\"SUCCESS\"}]}");
                    }
                    if (command.contains("create")) {
                        return new EdgeWorkspaceGitSupport.CommandResult(0, "https://github.com/org/repo/pull/7");
                    }
                    return new EdgeWorkspaceGitSupport.CommandResult(0, "ok");
                }
                return real.run(dir, command, env, timeoutMs);
            }
        };
        EdgeWorkspaceGitSupport git = new EdgeWorkspaceGitSupport(wrapper);

        EdgeWorkspaceGitSupport.PreflightResult preflight = git.preflightWriteTask(work);
        Assert.assertTrue("preflight should pass with real git and fake gh auth: " + preflight.errorMessage, preflight.ok);
        Assert.assertEquals("origin/main", preflight.baseRef);

        Files.write(work.resolve("README.md"), "# initial\n\n- delivered by edge\n".getBytes(StandardCharsets.UTF_8));
        EdgeWorkspaceGitSupport.DeliveryRequest request = new EdgeWorkspaceGitSupport.DeliveryRequest()
                .branch("harness/task-edge-delivery")
                .baseRef("origin/main")
                .baseSha(baseSha)
                .title("Edge delivery test")
                .body("Task body line 1\r\nTask body line 2")
                .commitMessage("feat(edge): deliver tested change");
        EdgeWorkspaceGitSupport.DeliveryResult delivery = git.deliverBranchAndDraftPr(work, request);
        Assert.assertTrue("delivery must succeed: " + delivery.errorCode + " " + delivery.errorMessage, delivery.ok());
        Assert.assertTrue(delivery.committed);
        Assert.assertTrue(delivery.pushed);
        Assert.assertTrue(delivery.prCreated);
        Assert.assertEquals("https://github.com/org/repo/pull/7", delivery.prUrl);
        Assert.assertEquals("CLEAN", delivery.mergeStateStatus);
        Assert.assertEquals("SUCCESS", delivery.ciStatus);
        Assert.assertNotNull(delivery.headSha);
        Assert.assertNotNull(delivery.diff);
        Assert.assertTrue("diff should include README change", delivery.diff.lineCount > 0);
        Assert.assertEquals(1, delivery.diff.textFileCount);
        Assert.assertEquals(0, delivery.diff.binaryFileCount);
        Assert.assertFalse(delivery.diff.truncated);
        Assert.assertTrue(delivery.diff.patch.toString().contains("delivered by edge"));
        Assert.assertEquals(EdgeWorkspaceGitSupport.DEFAULT_MAX_DIFF_LINES, delivery.diff.maxLines);
        Assert.assertEquals(EdgeWorkspaceGitSupport.DEFAULT_MAX_DIFF_BYTES, delivery.diff.maxBytes);

        EdgeWorkspaceGitSupport.CommandResult branchRef = run(real, root,
                "git", "--git-dir", bare.toString(), "rev-parse", "refs/heads/harness/task-edge-delivery");
        Assert.assertEquals(0, branchRef.exitCode);
        Assert.assertEquals(delivery.headSha, branchRef.output.trim());

        Map<String, Object> map = delivery.toMap();
        Assert.assertEquals(Boolean.TRUE, map.get("ok"));
        Assert.assertEquals("https://github.com/org/repo/pull/7", map.get("prUrl"));
        Assert.assertEquals("SUCCESS", map.get("ciStatus"));
        Map<?, ?> diffMap = (Map<?, ?>) map.get("diff");
        Assert.assertNotNull(diffMap);
        Assert.assertEquals(Boolean.FALSE, diffMap.get("truncated"));
    }

    @Test
    public void diffCaptureRespectsLineAndByteBoundsAndSkipsBinary() throws Exception {
        Path repo = tmp.newFolder("diff-bounds").toPath();
        EdgeWorkspaceGitSupport.SystemCommandRunner real = new EdgeWorkspaceGitSupport.SystemCommandRunner();
        run(real, repo, "git", "init");
        run(real, repo, "git", "config", "user.email", "t@example.com");
        run(real, repo, "git", "config", "user.name", "T");
        Files.write(repo.resolve("a.txt"), "line1\n".getBytes(StandardCharsets.UTF_8));
        run(real, repo, "git", "add", ".");
        run(real, repo, "git", "commit", "-m", "init");
        String baseSha = run(real, repo, "git", "rev-parse", "HEAD").output.trim();
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 50; i++) big.append("line-").append(i).append('\n');
        Files.write(repo.resolve("a.txt"), big.toString().getBytes(StandardCharsets.UTF_8));
        Files.write(repo.resolve("bin.dat"), new byte[]{0, 1, 2, 3, 0, 0});
        run(real, repo, "git", "add", ".");
        run(real, repo, "git", "commit", "-m", "change");
        String headSha = run(real, repo, "git", "rev-parse", "HEAD").output.trim();

        EdgeWorkspaceGitSupport git = new EdgeWorkspaceGitSupport();
        EdgeWorkspaceGitSupport.StructuredDiff lineLimited = git.captureRangeDiff(repo, baseSha, headSha, 5, 10_000_000L);
        Assert.assertTrue(lineLimited.truncated);
        Assert.assertEquals("LINE_LIMIT", lineLimited.truncatedReason);
        Assert.assertEquals(5, lineLimited.lineCount);
        Assert.assertEquals(2, lineLimited.files.size());
        Assert.assertEquals(1, lineLimited.binaryFileCount);
        Assert.assertFalse(lineLimited.patch.toString().contains("Binary files"));

        EdgeWorkspaceGitSupport.StructuredDiff byteLimited = git.captureRangeDiff(repo, baseSha, headSha, 5000, 40L);
        Assert.assertTrue(byteLimited.truncated);
        Assert.assertEquals("BYTE_LIMIT", byteLimited.truncatedReason);
        Assert.assertTrue(byteLimited.byteLength <= 40L);
    }

    @Test
    public void missingGitCredentialsRejectWriteTaskBeforeAnyWorkspaceMutation() throws Exception {
        Path root = tmp.newFolder("preflight-reject").toPath();
        Path ws = Files.createDirectories(root.resolve("repo-a"));
        Path stateDir = tmp.newFolder("preflight-state").toPath();
        CenterBindingRegistryStore bindings = new CenterBindingRegistryStore(stateDir);
        bindings.bindProject("center-a", "https://a.center.test", "t1", "proj-a", ws.toString(),
                "repo-a", null, null, Collections.<String>emptyList(), null);
        String scopeKey = CenterBindingRegistryStore.buildScopeKey("center-a", "t1", "proj-a", ws.toString());

        final List<String> commands = new ArrayList<String>();
        EdgeWorkspaceGitSupport.CommandRunner fakeNoGhAuth = new EdgeWorkspaceGitSupport.CommandRunner() {
            @Override
            public EdgeWorkspaceGitSupport.CommandResult run(Path dir, List<String> command, Map<String, String> env, long timeoutMs) {
                commands.add(String.join(" ", command));
                if (command.contains("--version")) return new EdgeWorkspaceGitSupport.CommandResult(0, "git version 2.40.0");
                if (command.contains("rev-parse")) {
                    if (command.contains("--is-inside-work-tree")) return new EdgeWorkspaceGitSupport.CommandResult(0, "true");
                    return new EdgeWorkspaceGitSupport.CommandResult(0, "abcdef1234567890");
                }
                if (command.contains("get-url")) return new EdgeWorkspaceGitSupport.CommandResult(0, "git@github.com:org/repo-a.git");
                if (command.contains("ls-remote")) return new EdgeWorkspaceGitSupport.CommandResult(0, "abcdef\trefs/heads/main");
                if (command.contains("--dry-run")) return new EdgeWorkspaceGitSupport.CommandResult(0, "Everything up-to-date");
                if ("gh".equals(command.get(0))) {
                    return new EdgeWorkspaceGitSupport.CommandResult(1, "You are not logged into any GitHub hosts");
                }
                return new EdgeWorkspaceGitSupport.CommandResult(0, "");
            }
        };
        final AtomicInteger handlerCalls = new AtomicInteger(0);
        FleetEdgeMultiCenterManager manager = new FleetEdgeMultiCenterManager(bindings,
                new FleetEdgeMultiCenterManager.WorkspaceHandlerResolver() {
                    @Override
                    public FleetEdgeWorkerRunner.CancellableExecutionHandler handlerFor(String workspacePath, boolean useWorktree) {
                        return new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                            @Override
                            public FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord execution,
                                                                                  FleetEdgeWorkerRunner.ExecutionContext context) {
                                handlerCalls.incrementAndGet();
                                return new FleetEdgeWorkerRunner.ExecutionOutput("unexpected", "unexpected", null);
                            }
                        };
                    }
                },
                new EdgeWorkspaceGitSupport(fakeNoGhAuth), System::currentTimeMillis);
        try {
            ExecutionRecord exec = ExecutionRecord.builder()
                    .executionId("exec-preflight")
                    .taskId("task-preflight")
                    .scopeKey(scopeKey)
                    .agentId("worker-a")
                    .build();
            try {
                manager.executeForCenter("center-a", true, exec, null);
                Assert.fail("write task must be rejected when gh credentials are missing");
            } catch (FleetEdgeMultiCenterManager.DispatchException ex) {
                Assert.assertEquals(FleetEdgeMultiCenterManager.ERROR_GIT_PREFLIGHT_FAILED, ex.getErrorCode());
                Assert.assertTrue(ex.getMessage().contains("gh CLI authentication preflight failed"));
            }
            Assert.assertEquals("handler must never run after preflight rejection", 0, handlerCalls.get());
            Assert.assertTrue("preflight should have invoked gh auth status",
                    commands.stream().anyMatch(c -> c.startsWith("gh auth status")));
        } finally {
            manager.close();
        }
    }

    @Test
    public void worktreeGcDeletesOnlyCleanTerminalWorktreesAndPreservesDrafts() throws Exception {
        Path repo = tmp.newFolder("gc-repo").toPath();
        Path wt = repo.resolve(".worktrees").resolve("task-gc-demo");
        Files.createDirectories(wt);

        final List<String> invoked = new ArrayList<String>();
        EdgeWorkspaceGitSupport.CommandRunner cleanRunner = new EdgeWorkspaceGitSupport.CommandRunner() {
            @Override
            public EdgeWorkspaceGitSupport.CommandResult run(Path dir, List<String> command, Map<String, String> env, long timeoutMs) {
                invoked.add(String.join(" ", command));
                return new EdgeWorkspaceGitSupport.CommandResult(0, "");
            }
        };
        EdgeWorkspaceGitSupport gitClean = new EdgeWorkspaceGitSupport(cleanRunner);
        Map<String, Object> cleaned = gitClean.gcWorktreeIfSafe(repo, wt, "DONE", false);
        Assert.assertEquals(Boolean.TRUE, cleaned.get("cleaned"));
        Assert.assertTrue(invoked.contains("git worktree remove " + wt.toAbsolutePath().normalize().toString()));
        Assert.assertTrue(invoked.contains("git worktree prune"));

        final AtomicInteger removeCalls = new AtomicInteger(0);
        EdgeWorkspaceGitSupport.CommandRunner dirtyRunner = new EdgeWorkspaceGitSupport.CommandRunner() {
            @Override
            public EdgeWorkspaceGitSupport.CommandResult run(Path dir, List<String> command, Map<String, String> env, long timeoutMs) {
                if (command.size() >= 2 && "worktree".equals(command.get(1)) && command.contains("remove")) {
                    removeCalls.incrementAndGet();
                }
                if (command.contains("status")) {
                    return new EdgeWorkspaceGitSupport.CommandResult(0, " M src/Main.java\n?? draft.txt");
                }
                return new EdgeWorkspaceGitSupport.CommandResult(0, "");
            }
        };
        Map<String, Object> dirtyResult = new EdgeWorkspaceGitSupport(dirtyRunner)
                .gcWorktreeIfSafe(repo, wt, "DONE", false);
        Assert.assertEquals(Boolean.FALSE, dirtyResult.get("cleaned"));
        Assert.assertEquals("UNCOMMITTED_CHANGES_PRESERVED", dirtyResult.get("reason"));
        Assert.assertEquals(Boolean.TRUE, dirtyResult.get("preservedDraft"));
        Assert.assertEquals(0, removeCalls.get());

        Map<String, Object> fencedResult = new EdgeWorkspaceGitSupport(dirtyRunner)
                .gcWorktreeIfSafe(repo, wt, "DONE", true);
        Assert.assertEquals(Boolean.FALSE, fencedResult.get("cleaned"));
        Assert.assertEquals("FENCED_DRAFT_PRESERVED", fencedResult.get("reason"));
        Assert.assertEquals(0, removeCalls.get());

        Map<String, Object> activeResult = new EdgeWorkspaceGitSupport(cleanRunner)
                .gcWorktreeIfSafe(repo, wt, "ACTIVE", false);
        Assert.assertEquals(Boolean.FALSE, activeResult.get("cleaned"));
        Assert.assertEquals("TASK_NOT_TERMINAL", activeResult.get("reason"));

        Map<String, Object> cancelled = new EdgeWorkspaceGitSupport(cleanRunner)
                .gcWorktreeIfSafe(repo, wt, "CANCELLED", false);
        Assert.assertEquals(Boolean.TRUE, cancelled.get("cleaned"));
    }

    @Test
    public void worktreeGcPreservesWorktreeWithFencedConflictMarkerEvenWhenClean() throws Exception {
        Path repo = tmp.newFolder("gc-marker-repo").toPath();
        Path wt = repo.resolve(".worktrees").resolve("task-gc-marker");
        Path gitDir = Files.createDirectories(wt.resolve(".git"));
        Assert.assertTrue(EdgeFencingConflictSupport.writeFencedWorktreeMarker(wt, "task-gc-marker",
                "exec-1", "EPOCH_FENCED", 1234L));
        Assert.assertTrue(Files.isRegularFile(gitDir.resolve(EdgeFencingConflictSupport.FENCED_WORKTREE_MARKER)));
        Assert.assertTrue(EdgeFencingConflictSupport.hasFencedWorktreeMarker(wt));

        final AtomicInteger removeCalls = new AtomicInteger(0);
        EdgeWorkspaceGitSupport.CommandRunner cleanRunner = new EdgeWorkspaceGitSupport.CommandRunner() {
            @Override
            public EdgeWorkspaceGitSupport.CommandResult run(Path dir, List<String> command, Map<String, String> env, long timeoutMs) {
                if (command.size() >= 2 && "worktree".equals(command.get(1)) && command.contains("remove")) {
                    removeCalls.incrementAndGet();
                }
                return new EdgeWorkspaceGitSupport.CommandResult(0, "");
            }
        };
        Map<String, Object> result = new EdgeWorkspaceGitSupport(cleanRunner)
                .gcWorktreeIfSafe(repo, wt, "DONE", false);
        Assert.assertEquals(Boolean.FALSE, result.get("cleaned"));
        Assert.assertEquals("FENCED_DRAFT_PRESERVED", result.get("reason"));
        Assert.assertEquals(Boolean.TRUE, result.get("preservedDraft"));
        Assert.assertEquals(0, removeCalls.get());
    }

    @Test
    public void portIsolationPosixAndCrlfNormalizationWorkAcrossWorktrees() throws Exception {
        int portA = EdgeWorkspaceGitSupport.resolvePortBase(null, "worktree/alpha");
        int portB = EdgeWorkspaceGitSupport.resolvePortBase(null, "worktree/beta");
        Assert.assertEquals(portA, EdgeWorkspaceGitSupport.resolvePortBase(null, "worktree/alpha"));
        Assert.assertNotEquals(portA, portB);
        Map<String, String> env = EdgeWorkspaceGitSupport.withPortEnv(Collections.singletonMap("BASE", "1"), portA);
        Assert.assertEquals(String.valueOf(portA), env.get(EdgeWorkspaceGitSupport.ENV_EXEC_PORT_BASE));
        Assert.assertEquals("1", env.get("BASE"));

        Assert.assertEquals("C:/repo/src/A.java", EdgeWorkspaceGitSupport.toPosixPath("C:\\repo\\src\\A.java"));
        Assert.assertEquals("a\nb\nc", EdgeWorkspaceGitSupport.normalizeLineEndings("a\r\nb\rc"));
        Path f = tmp.newFile("crlf.txt").toPath();
        Files.write(f, "x\r\ny\r\n".getBytes(StandardCharsets.UTF_8));
        EdgeWorkspaceGitSupport.normalizeFileLineEndings(f);
        Assert.assertEquals("x\ny\n", new String(Files.readAllBytes(f), StandardCharsets.UTF_8));

        Path configDir = tmp.newFolder("acp-config").toPath();
        Map<String, String> previous = EdgeExecutionEnvironment.begin(env);
        try {
            ProcessBuilder pb = new ProcessBuilder("echo", "hi");
            Map<String, Object> runtime = new LinkedHashMap<String, Object>();
            runtime.put("id", "acp-test");
            runtime.put("runtimeType", "acp");
            runtime.put("isolationMode", "isolated");
            AcpProcessIsolationSupport.applyToProcessBuilder(pb, runtime, configDir);
            Assert.assertEquals(String.valueOf(portA), pb.environment().get(EdgeWorkspaceGitSupport.ENV_EXEC_PORT_BASE));
        } finally {
            EdgeExecutionEnvironment.end(previous);
        }
    }

    private static EdgeWorkspaceGitSupport.CommandResult run(EdgeWorkspaceGitSupport.CommandRunner runner,
                                                             Path dir, String... command) {
        return runner.run(dir, Arrays.asList(command), null, 120_000L);
    }

    private static void assertZero(EdgeWorkspaceGitSupport.CommandResult result) {
        Assert.assertEquals("command failed: " + result.output, 0, result.exitCode);
    }
}
