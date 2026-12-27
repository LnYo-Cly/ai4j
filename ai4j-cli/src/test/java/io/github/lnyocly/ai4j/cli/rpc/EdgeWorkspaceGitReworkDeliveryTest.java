package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.rpc.EdgeWorkspaceGitSupport.CommandResult;
import io.github.lnyocly.ai4j.cli.rpc.EdgeWorkspaceGitSupport.DeliveryRequest;
import io.github.lnyocly.ai4j.cli.rpc.EdgeWorkspaceGitSupport.DeliveryResult;
import io.github.lnyocly.ai4j.cli.rpc.EdgeWorkspaceGitSupport.WorktreeResult;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class EdgeWorkspaceGitReworkDeliveryTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private final EdgeWorkspaceGitSupport.SystemCommandRunner real = new EdgeWorkspaceGitSupport.SystemCommandRunner();
    private Path repo;
    private int pushes;
    private int drafts;
    private String lease;
    private final EdgeWorkspaceGitSupport support = new EdgeWorkspaceGitSupport((dir, command, env, timeout) -> {
        if ("gh".equals(command.get(0))) {
            if (command.contains("create")) {
                drafts++;
                return new CommandResult(0, "https://github.com/example/test/pull/1");
            }
            if (drafts > 0 && command.contains("view")) {
                return new CommandResult(0, "{\"url\":\"https://github.com/example/test/pull/1\",\"state\":\"OPEN\"}");
            }
            return new CommandResult(1, "no pull request");
        }
        if (command.contains("push")) pushes++;
        for (String arg : command) {
            if (arg.startsWith("--force")) lease = arg;
        }
        return real.run(dir, command, env, timeout);
    });

    private String git(Path dir, String... args) {
        List<String> command = new java.util.ArrayList<>(Arrays.asList(args));
        command.add(0, "git");
        CommandResult result = real.run(dir, command, null, 30000L);
        assertEquals(command + ": " + result.output, 0, result.exitCode);
        return result.output.trim();
    }

    @Before public void init() throws Exception {
        repo = tmp.newFolder("workspace").toPath();
        Path bare = tmp.newFolder("origin.git").toPath();
        git(bare, "init", "--bare");
        git(repo, "init");
        git(repo, "config", "user.name", "Test");
        git(repo, "config", "user.email", "test@example.com");
        git(repo, "commit", "--allow-empty", "-m", "initial");
        git(repo, "branch", "-M", "main");
        git(repo, "remote", "add", "origin", bare.toString());
        git(repo, "push", "-u", "origin", "main");
    }

    private WorktreeResult checkout(String branch) {
        WorktreeResult wt = support.createWorktreeFromOriginMain(repo, "task_git", branch);
        assertTrue(wt.errorMessage, wt.ok);
        return wt;
    }

    private String workerCommit(WorktreeResult wt) throws Exception {
        Files.write(wt.path.resolve("worker.txt"), "content".getBytes(StandardCharsets.UTF_8));
        git(wt.path, "add", "worker.txt");
        git(wt.path, "commit", "-m", "fix(cli): 修复任务");
        return git(wt.path, "rev-parse", "HEAD");
    }

    private DeliveryResult deliver(WorktreeResult wt) {
        return support.deliverBranchAndDraftPr(wt.path, new DeliveryRequest()
                .branch(wt.branch).baseSha(wt.baseSha).rebaseLease(wt.rebaseLease));
    }

    @Test public void staleCheckoutReusesLocalCommitAndCleanWorkerOpensDraft() throws Exception {
        WorktreeResult first = checkout(null);
        String tip = workerCommit(first);
        Files.delete(first.path.resolve("worker.txt"));
        Files.delete(first.path.resolve(".git"));
        Files.delete(first.path);
        WorktreeResult second = checkout(null);
        assertEquals(tip, git(second.path, "rev-parse", "HEAD"));
        assertFalse(support.createWorktreeFromOriginMain(repo, "task_git", "other").ok);
        DeliveryResult result = deliver(second);
        assertTrue(result.errorMessage, result.ok());
        assertEquals(tip, result.headSha);
        assertFalse(result.hasChanges);
        assertFalse(result.committed);
        assertTrue(result.hasBranchCommits);
        assertEquals(1, drafts);
        assertEquals("fix(cli): 修复任务", git(second.path, "log", "-1", "--format=%s"));
    }

    @Test public void remoteOnlyBranchKeepsPreviousDelivery() throws Exception {
        WorktreeResult first = checkout(null);
        String tip = workerCommit(first);
        git(first.path, "push", "origin", first.branch);
        git(repo, "worktree", "remove", first.path.toString());
        git(repo, "branch", "-D", first.branch);
        assertEquals(tip, git(checkout(null).path, "rev-parse", "HEAD"));
    }

    private WorktreeResult rework(String branch) throws Exception {
        WorktreeResult first = checkout(branch);
        String previous = workerCommit(first);
        git(first.path, "push", "origin", first.branch);
        git(repo, "commit", "--allow-empty", "-m", "upstream");
        git(repo, "push", "origin", "main");
        WorktreeResult wt = checkout(branch);
        assertEquals(0, support.rebaseOntoOriginMain(wt).exitCode);
        assertNotEquals(previous, git(wt.path, "rev-parse", "HEAD"));
        return wt;
    }

    @Test public void rebasedTaskPushesWithPinnedLease() throws Exception {
        WorktreeResult wt = rework(null);
        String previous = git(repo, "rev-parse", "origin/" + wt.branch);
        DeliveryResult result = deliver(wt);
        assertTrue(result.errorMessage, result.ok());
        assertEquals(2, pushes);
        assertEquals("--force-with-lease=refs/heads/" + wt.branch + ":" + previous, lease);
        assertTrue(git(repo, "ls-remote", "origin", wt.branch).startsWith(result.headSha));
    }

    @Test public void concurrentPushSurvivesTrackingRefRefresh() throws Exception {
        WorktreeResult wt = rework(null);
        git(repo, "checkout", "-b", "peer", "origin/" + wt.branch);
        git(repo, "commit", "--allow-empty", "-m", "peer changes");
        git(repo, "push", "origin", "HEAD:refs/heads/" + wt.branch);
        String peer = git(repo, "rev-parse", "HEAD");
        assertEquals("GIT_PUSH_FAILED", deliver(wt).errorCode);
        assertTrue(git(repo, "ls-remote", "origin", wt.branch).startsWith(peer));
        assertEquals(0, drafts);
    }

    @Test public void nonTaskBranchDoesNotForcePush() throws Exception {
        WorktreeResult wt = rework("feature/test");
        assertEquals("GIT_PUSH_FAILED", deliver(wt).errorCode);
        assertEquals(1, pushes);
        assertNull(lease);
        assertFalse(support.createWorktreeFromOriginMain(repo, "task_git", "main").ok);
        assertFalse(support.deliverBranchAndDraftPr(repo, new DeliveryRequest().branch("main")).ok());
        assertEquals(1, pushes);
    }

    @Test public void noCommitSkipsDraftAndDirtyWorkUsesConfiguredSubject() throws Exception {
        WorktreeResult wt = checkout(null);
        assertFalse(deliver(wt).hasBranchCommits);
        assertEquals(0, drafts);
        String subject = FleetEdgeExecutionSupport.deliverySubject("task_git",
                Collections.<String, Object>singletonMap("commitMessage", "fix(ui): 修复标题"));
        Files.write(wt.path.resolve("text"), new byte[]{42});
        assertTrue(support.deliverBranchAndDraftPr(wt.path, new DeliveryRequest().branch(wt.branch)
                .baseSha(wt.baseSha).commitMessage(subject)).committed);
        assertEquals("fix(ui): 修复标题", git(wt.path, "log", "-1", "--format=%s"));
        assertEquals("feat(edge): 交付任务 task_git",
                FleetEdgeExecutionSupport.deliverySubject("task_git", Collections.emptyMap()));
    }
}
