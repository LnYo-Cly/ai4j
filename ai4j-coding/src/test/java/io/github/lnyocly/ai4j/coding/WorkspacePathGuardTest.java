package io.github.lnyocly.ai4j.coding;

import io.github.lnyocly.ai4j.coding.tool.WorkspacePathGuard;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class WorkspacePathGuardTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void shouldResolveNormalRelativePath() throws Exception {
        Path root = newWorkspace("normal");
        Path resolved = WorkspacePathGuard.resolveForWrite(
                WorkspaceContext.builder().rootPath(root.toString()).build(), "src/main/Foo.java");
        assertEquals(root.resolve("src/main/Foo.java"), resolved);
    }

    @Test
    public void shouldRejectAbsolutePathOutsideWorkspace() throws Exception {
        Path root = newWorkspace("abs-outside");
        Path outside = temporaryFolder.newFolder("abs-outside-target").toPath().resolve("evil.txt");
        try {
            WorkspacePathGuard.resolveForWrite(
                    WorkspaceContext.builder().rootPath(root.toString()).build(), outside.toString());
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("escapes") || expected.getMessage().contains("outside"));
        }
    }

    @Test
    public void shouldRejectParentDirectoryTraversal() throws Exception {
        Path root = newWorkspace("traversal");
        try {
            WorkspacePathGuard.resolveForWrite(
                    WorkspaceContext.builder().rootPath(root.toString()).build(), "../../../etc/passwd");
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("escapes") || expected.getMessage().contains("outside"));
        }
    }

    @Test
    public void shouldRejectGitHooksPath() throws Exception {
        Path root = newWorkspace("git-hooks");
        try {
            WorkspacePathGuard.resolveForWrite(
                    WorkspaceContext.builder().rootPath(root.toString()).build(), ".git/hooks/post-commit");
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("blocked") || expected.getMessage().contains(".git"));
        }
    }

    @Test
    public void shouldRejectSshPath() throws Exception {
        Path root = newWorkspace("ssh");
        try {
            WorkspacePathGuard.resolveForWrite(
                    WorkspaceContext.builder().rootPath(root.toString()).build(), ".ssh/authorized_keys");
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("blocked") || expected.getMessage().contains(".ssh"));
        }
    }

    @Test
    public void shouldRejectAwsPath() throws Exception {
        Path root = newWorkspace("aws");
        try {
            WorkspacePathGuard.resolveForWrite(
                    WorkspaceContext.builder().rootPath(root.toString()).build(), ".aws/credentials");
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("blocked") || expected.getMessage().contains(".aws"));
        }
    }

    @Test
    public void shouldRejectWriteToExcludedPathGit() throws Exception {
        Path root = newWorkspace("excluded-git");
        try {
            WorkspacePathGuard.resolveForWrite(
                    WorkspaceContext.builder().rootPath(root.toString()).build(), ".git/config");
            fail("Expected IllegalArgumentException for excluded path");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("blocked") || expected.getMessage().contains("excluded"));
        }
    }

    @Test
    public void shouldAllowWriteToBuildArtifactDirectoriesByDefault() throws Exception {
        Path root = newWorkspace("build-artifacts-writable");
        WorkspaceContext context = WorkspaceContext.builder().rootPath(root.toString()).build();

        Path distFile = WorkspacePathGuard.resolveForWrite(context, "dist/@xyzh/pkg/package.json");
        Path buildFile = WorkspacePathGuard.resolveForWrite(context, "build/vite.config.ts");
        Path targetFile = WorkspacePathGuard.resolveForWrite(context, "target/generated/Output.java");

        assertEquals(root.resolve("dist/@xyzh/pkg/package.json"), distFile);
        assertEquals(root.resolve("build/vite.config.ts"), buildFile);
        assertEquals(root.resolve("target/generated/Output.java"), targetFile);
        assertTrue("dist stays excluded from default search scanning", context.isExcluded(distFile));
        assertTrue("build stays excluded from default search scanning", context.isExcluded(buildFile));
        assertTrue("target stays excluded from default search scanning", context.isExcluded(targetFile));
    }

    @Test
    public void shouldRejectWriteToProtectedControlPlaneDirectories() throws Exception {
        Path root = newWorkspace("control-plane");
        WorkspaceContext context = WorkspaceContext.builder().rootPath(root.toString()).build();
        for (String path : java.util.Arrays.asList(".ai4j/settings.json", ".harness/state.json", ".worktrees/t1/a.txt")) {
            try {
                WorkspacePathGuard.resolveForWrite(context, path);
                fail("Expected IllegalArgumentException for control-plane path: " + path);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("control path") || expected.getMessage().contains("blocked"));
            }
        }
    }

    @Test
    public void shouldRejectWriteToExplicitProtectedWritePaths() throws Exception {
        Path root = newWorkspace("explicit-protected");
        WorkspaceContext context = WorkspaceContext.builder()
                .rootPath(root.toString())
                .protectedWritePaths(java.util.Arrays.asList(".git", "dist/**"))
                .build();
        try {
            WorkspacePathGuard.resolveForWrite(context, "dist/@xyzh/pkg/package.json");
            fail("Expected IllegalArgumentException for explicitly protected dist/**");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("workspace write policy"));
        }
        assertEquals(root.resolve("build/script.js"), WorkspacePathGuard.resolveForWrite(context, "build/script.js"));
    }

    @Test
    public void shouldRejectSymlinkEscape() throws Exception {
        Assume.assumeTrue("Symlinks require admin on Windows", canCreateSymlinks());
        Path root = newWorkspace("symlink");
        Path outsideTarget = temporaryFolder.newFolder("symlink-outside").toPath();
        Path linkDir = root.resolve("linkdir");
        Files.createDirectories(linkDir);
        Path symlink = linkDir.resolve("escape");
        Files.createSymbolicLink(symlink, outsideTarget);

        try {
            WorkspacePathGuard.resolveForWrite(
                    WorkspaceContext.builder().rootPath(root.toString()).build(), "linkdir/escape/stolen.txt");
            fail("Expected IllegalArgumentException for symlink escape");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("escapes") || expected.getMessage().contains("symlink"));
        }
    }

    @Test
    public void shouldRejectSymlinkLoop() throws Exception {
        Assume.assumeTrue("Symlinks require admin on Windows", canCreateSymlinks());
        Path root = newWorkspace("symlink-loop");
        Files.createDirectories(root);
        Path linkA = root.resolve("loop-a");
        Path linkB = root.resolve("loop-b");
        Files.createSymbolicLink(linkA, linkB);
        Files.createSymbolicLink(linkB, linkA);

        try {
            WorkspacePathGuard.resolveForWrite(
                    WorkspaceContext.builder().rootPath(root.toString()).build(), "loop-a/deep.txt");
            fail("Expected IOException or IllegalArgumentException for symlink loop");
        } catch (Exception expected) {
            String msg = expected.getMessage() == null ? "" : expected.getMessage();
            String cls = expected.getClass().getSimpleName();
            assertTrue(
                    "Got " + cls + ": " + msg,
                    expected instanceof IOException
                            || msg.contains("loop") || msg.contains("depth") || msg.contains("cycle"));
        }
    }

    @Test
    public void shouldAllowNormalPathInsideExcludedLookingDirectory() throws Exception {
        Path root = newWorkspace("normal-inside");
        Path resolved = WorkspacePathGuard.resolveForWrite(
                WorkspaceContext.builder().rootPath(root.toString()).build(), "src/utils/Helper.java");
        assertEquals(root.resolve("src/utils/Helper.java"), resolved);
    }

    @Test
    public void shouldRespectAllowOutsideWorkspaceFlag() throws Exception {
        Path root = newWorkspace("allow-outside");
        Path outside = temporaryFolder.newFolder("allow-outside-target").toPath().resolve("outside.txt");
        Path resolved = WorkspacePathGuard.resolveForWrite(
                WorkspaceContext.builder().rootPath(root.toString()).allowOutsideWorkspace(true).build(),
                outside.toString());
        assertEquals(outside.toAbsolutePath().normalize(), resolved);
    }

    @Test
    public void shouldExcludePlainSegmentAnywhereInTree() throws Exception {
        Path root = newWorkspace("plain-segment");
        WorkspaceContext context = WorkspaceContext.builder()
                .rootPath(root.toString())
                .excludedPaths(java.util.Arrays.asList("in"))
                .build();
        assertTrue(context.isExcluded(root.resolve("in").resolve("data.json")));
        assertTrue(context.isExcluded(root.resolve("nested").resolve("in").resolve("x.txt")));
        assertTrue(context.isExcluded(root.resolve("in")));
        assertTrue("plain segment must not leak into non-matching paths",
                !context.isExcluded(root.resolve("out").resolve("result.json")));
    }

    @Test
    public void shouldExcludeGlobPatternAtAnyDepth() throws Exception {
        Path root = newWorkspace("glob-tests");
        WorkspaceContext context = WorkspaceContext.builder()
                .rootPath(root.toString())
                .excludedPaths(java.util.Arrays.asList("**/test_*.py"))
                .build();
        assertTrue(context.isExcluded(root.resolve("in/app/test_config.py")));
        assertTrue(context.isExcluded(root.resolve("tests/test_user.py")));
        assertTrue(context.isExcluded(root.resolve("test_config.py")));
        assertTrue("source files must stay writable",
                !context.isExcluded(root.resolve("in/app/config_manager.py")));
    }

    @Test
    public void shouldExcludeDirectoryContentsGlob() throws Exception {
        Path root = newWorkspace("glob-dir");
        WorkspaceContext context = WorkspaceContext.builder()
                .rootPath(root.toString())
                .excludedPaths(java.util.Arrays.asList("in/**"))
                .build();
        assertTrue(context.isExcluded(root.resolve("in").resolve("data.json")));
        assertTrue(context.isExcluded(root.resolve("in").resolve("nested").resolve("x.txt")));
        assertTrue("the directory entry itself stays writable-irrelevant but unmatched",
                !context.isExcluded(root.resolve("in")));
        assertTrue(!context.isExcluded(root.resolve("out").resolve("r.json")));
    }

    @Test
    public void shouldRejectWriteIntoGlobProtectedInput() throws Exception {
        Path root = newWorkspace("glob-reject");
        WorkspaceContext context = WorkspaceContext.builder()
                .rootPath(root.toString())
                .excludedPaths(java.util.Arrays.asList("**/test_*.py"))
                .build();
        try {
            WorkspacePathGuard.resolveForWrite(context, "in/app/test_config.py");
            fail("Expected IllegalArgumentException for glob-protected path");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("workspace write policy"));
            assertTrue(expected.getMessage().contains("do not modify"));
        }
    }

    private Path newWorkspace(String name) throws Exception {
        return temporaryFolder.newFolder("workspace-" + name).toPath();
    }

    private boolean canCreateSymlinks() {
        try {
            Path root = newWorkspace("symlink-probe");
            Path link = root.resolve("probe-link");
            Files.createSymbolicLink(link, root);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
