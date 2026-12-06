package io.github.lnyocly.ai4j.cli.rpc;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class WorkspaceGitHttpHandlerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void parseWorktreePorcelainExtractsMainSecondaryAndDetachedEntries() {
        String sample = "worktree /repo/ai4j-sdk\n"
                + "HEAD 1111111222222233333334444444\n"
                + "branch refs/heads/main\n\n"
                + "worktree /repo/ai4j-sdk/.worktrees/feat-ui\n"
                + "HEAD aaaaaaa999999988888887777777\n"
                + "branch refs/heads/feature/ui-modern\n\n"
                + "worktree /repo/ai4j-sdk/.worktrees/detached-exp\n"
                + "HEAD deadbeef00000011111122222233\n"
                + "detached\n";

        List<Map<String, Object>> parsed = WorkspaceGitHttpHandler.parseWorktreePorcelain(
                sample, "/repo/ai4j-sdk/.worktrees/feat-ui", false
        );

        assertEquals(3, parsed.size());
        assertEquals(Boolean.TRUE, parsed.get(0).get("isMain"));
        assertEquals("main", parsed.get(0).get("branch"));
        assertEquals("1111111", parsed.get(0).get("head"));

        assertEquals(Boolean.FALSE, parsed.get(1).get("isMain"));
        assertEquals("feature/ui-modern", parsed.get(1).get("branch"));

        assertEquals(Boolean.TRUE, parsed.get(2).get("detached"));
        assertEquals("deadbee", parsed.get(2).get("branch"));
    }

    @Test
    public void validateBranchNameAcceptsValidAndRejectsFlagsOrTraversal() {
        assertEquals("feature/ui-audit", WorkspaceGitHttpHandler.validateBranchName("feature/ui-audit"));
        assertEquals("fix_123.v2", WorkspaceGitHttpHandler.validateBranchName("  fix_123.v2  "));

        String[] bad = new String[]{"", "   ", "--exec=evil", "a..b", "foo bar", "/leading", "trailing/", "x.lock"};
        for (String candidate : bad) {
            boolean threw = false;
            try {
                WorkspaceGitHttpHandler.validateBranchName(candidate);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            assertTrue("Should reject invalid branch: " + candidate, threw);
        }
    }

    @Test
    public void resolveWorkspaceParamMapsNoProjectSentinelToGeneralChatDir() {
        String resolved = DaemonWorkspaceSupport.resolveWorkspaceParam(
                Collections.singletonMap("workspace", DaemonWorkspaceSupport.NO_PROJECT_WORKSPACE_ID),
                null,
                tmp.getRoot().toPath()
        );
        assertNotNull(resolved);
        assertTrue(DaemonWorkspaceSupport.isNoProjectPath(new File(resolved).toPath()));
        assertTrue(Files.isDirectory(new File(resolved).toPath()));
    }

    @Test
    public void nonGitDirectoryReturnsIsGitRepoFalseWithoutThrowing() throws Exception {
        File plainDir = tmp.newFolder("plain-folder");
        Map<String, Object> state = WorkspaceGitHttpHandler.inspectGitState(plainDir.toPath());
        assertEquals(Boolean.FALSE, state.get("isGitRepo"));
        assertTrue(((List<?>) state.get("worktrees")).isEmpty());
    }

    @Test
    public void realGitRepoSupportsInspectCreateAndRemoveWorktree() throws Exception {
        File repo = tmp.newFolder("mini-repo");
        Path repoPath = repo.toPath();
        assertEquals(0, exec(repoPath, "git", "init", "-b", "main"));
        assertEquals(0, exec(repoPath, "git", "config", "user.email", "test@example.com"));
        assertEquals(0, exec(repoPath, "git", "config", "user.name", "Test User"));
        Files.write(repoPath.resolve("README.md"), "# Mini\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(0, exec(repoPath, "git", "add", "README.md"));
        assertEquals(0, exec(repoPath, "git", "commit", "-m", "init"));

        Map<String, Object> initial = WorkspaceGitHttpHandler.inspectGitState(repoPath);
        assertEquals(Boolean.TRUE, initial.get("isGitRepo"));
        assertEquals("main", initial.get("currentBranch"));
        assertEquals(1, ((List<?>) initial.get("worktrees")).size());

        Map<String, Object> created = WorkspaceGitHttpHandler.createWorktree(repoPath, "feat/wt-test", null);
        @SuppressWarnings("unchecked")
        Map<String, Object> wt = (Map<String, Object>) created.get("worktree");
        assertNotNull(wt);
        String wtPath = String.valueOf(wt.get("path"));
        assertTrue(Files.isDirectory(new File(wtPath).toPath()));

        @SuppressWarnings("unchecked")
        Map<String, Object> afterCreate = (Map<String, Object>) created.get("gitState");
        assertEquals("feat/wt-test", afterCreate.get("currentBranch"));
        assertEquals(2, ((List<?>) afterCreate.get("worktrees")).size());

        // Refuses to remove primary worktree
        boolean blockedMainRemove = false;
        try {
            WorkspaceGitHttpHandler.removeWorktree(repoPath, String.valueOf(initial.get("mainRepoRoot")), false);
        } catch (IllegalArgumentException expected) {
            blockedMainRemove = true;
        }
        assertTrue(blockedMainRemove);

        // Removes secondary worktree cleanly
        Map<String, Object> removed = WorkspaceGitHttpHandler.removeWorktree(repoPath, wtPath, false);
        assertEquals(Boolean.TRUE, removed.get("removed"));
        assertFalse(Files.exists(new File(wtPath).toPath()));
    }

    private static int exec(Path cwd, String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).directory(cwd.toFile()).redirectErrorStream(true).start();
        return p.waitFor();
    }
}
