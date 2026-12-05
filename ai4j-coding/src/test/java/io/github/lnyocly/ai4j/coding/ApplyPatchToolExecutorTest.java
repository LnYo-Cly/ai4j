package io.github.lnyocly.ai4j.coding;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.coding.tool.ApplyPatchToolExecutor;
import io.github.lnyocly.ai4j.coding.tool.CodingToolNames;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ApplyPatchToolExecutorTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void shouldAddUpdateAndDeleteFiles() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-patch").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .build();
        ApplyPatchToolExecutor executor = new ApplyPatchToolExecutor(workspaceContext);

        String addResult = executor.execute(call(patch(
                "*** Begin Patch",
                "*** Add File: notes/todo.txt",
                "+alpha",
                "+beta",
                "*** End Patch"
        )));
        ObjectNode add = CodingJson.parseObject(addResult);
        assertEquals(1, CodingJson.getIntValue(add, "filesChanged"));
        assertEquals("notes/todo.txt", CodingJson.getString(CodingJson.getObject(CodingJson.getArray(add, "fileChanges"), 0), "path"));
        assertEquals("add", CodingJson.getString(CodingJson.getObject(CodingJson.getArray(add, "fileChanges"), 0), "operation"));
        assertEquals(2, CodingJson.getIntValue(CodingJson.getObject(CodingJson.getArray(add, "fileChanges"), 0), "linesAdded"));
        assertTrue(Files.exists(workspaceRoot.resolve("notes/todo.txt")));
        assertEquals("alpha\nbeta", new String(Files.readAllBytes(workspaceRoot.resolve("notes/todo.txt")), StandardCharsets.UTF_8));

        Files.write(workspaceRoot.resolve("demo.txt"), "first\nsecond\nthird".getBytes(StandardCharsets.UTF_8));
        String updateResult = executor.execute(call(patch(
                "*** Begin Patch",
                "*** Update File: demo.txt",
                "@@",
                " first",
                "-second",
                "+updated-second",
                " third",
                "*** End Patch"
        )));
        ObjectNode update = CodingJson.parseObject(updateResult);
        assertEquals(1, CodingJson.getIntValue(update, "operationsApplied"));
        assertEquals("demo.txt", CodingJson.getString(CodingJson.getObject(CodingJson.getArray(update, "fileChanges"), 0), "path"));
        assertEquals("update", CodingJson.getString(CodingJson.getObject(CodingJson.getArray(update, "fileChanges"), 0), "operation"));
        assertEquals(1, CodingJson.getIntValue(CodingJson.getObject(CodingJson.getArray(update, "fileChanges"), 0), "linesAdded"));
        assertEquals(1, CodingJson.getIntValue(CodingJson.getObject(CodingJson.getArray(update, "fileChanges"), 0), "linesRemoved"));
        assertEquals("first\nupdated-second\nthird",
                new String(Files.readAllBytes(workspaceRoot.resolve("demo.txt")), StandardCharsets.UTF_8));

        String deleteResult = executor.execute(call(patch(
                "*** Begin Patch",
                "*** Delete File: demo.txt",
                "*** End Patch"
        )));
        ObjectNode delete = CodingJson.parseObject(deleteResult);
        assertEquals(1, CodingJson.getIntValue(delete, "filesChanged"));
        assertEquals("demo.txt", CodingJson.getString(CodingJson.getObject(CodingJson.getArray(delete, "fileChanges"), 0), "path"));
        assertEquals("delete", CodingJson.getString(CodingJson.getObject(CodingJson.getArray(delete, "fileChanges"), 0), "operation"));
        assertEquals(3, CodingJson.getIntValue(CodingJson.getObject(CodingJson.getArray(delete, "fileChanges"), 0), "linesRemoved"));
        assertFalse(Files.exists(workspaceRoot.resolve("demo.txt")));
    }

    @Test
    public void shouldAcceptShortDirectiveAliases() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-patch-short-directives").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .build();
        ApplyPatchToolExecutor executor = new ApplyPatchToolExecutor(workspaceContext);

        String addResult = executor.execute(call(patch(
                "*** Begin Patch",
                "*** Add: calculator.py",
                "+print('ok')",
                "*** End Patch"
        )));
        ObjectNode add = CodingJson.parseObject(addResult);
        assertEquals(1, CodingJson.getIntValue(add, "filesChanged"));
        assertEquals("calculator.py", CodingJson.getString(CodingJson.getObject(CodingJson.getArray(add, "fileChanges"), 0), "path"));
        assertTrue(Files.exists(workspaceRoot.resolve("calculator.py")));
        assertEquals("print('ok')", new String(Files.readAllBytes(workspaceRoot.resolve("calculator.py")), StandardCharsets.UTF_8));
    }

    @Test
    public void shouldAcceptDirectiveWithoutSpaceAfterColonAndWorkspaceRootPath() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-patch-relaxed-directive").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .build();
        ApplyPatchToolExecutor executor = new ApplyPatchToolExecutor(workspaceContext);

        Files.write(workspaceRoot.resolve("sample.txt"), "value=1".getBytes(StandardCharsets.UTF_8));

        String updateResult = executor.execute(call(patch(
                "*** Begin Patch",
                "*** Update File:/sample.txt",
                "@@",
                "-value=1",
                "+value=2",
                "*** End Patch"
        )));
        ObjectNode update = CodingJson.parseObject(updateResult);
        assertEquals(1, CodingJson.getIntValue(update, "operationsApplied"));
        assertEquals("sample.txt", CodingJson.getString(CodingJson.getObject(CodingJson.getArray(update, "fileChanges"), 0), "path"));
        assertEquals("value=2", new String(Files.readAllBytes(workspaceRoot.resolve("sample.txt")), StandardCharsets.UTF_8));
    }

    @Test
    public void shouldAcceptUnifiedDiffMetadataBeforePatchHunk() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-patch-unified-diff").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .build();
        ApplyPatchToolExecutor executor = new ApplyPatchToolExecutor(workspaceContext);

        Files.write(workspaceRoot.resolve("sample.txt"), "value=1".getBytes(StandardCharsets.UTF_8));

        String updateResult = executor.execute(call(patch(
                "*** Begin Patch",
                "*** Update File:/sample.txt",
                "--- a/sample.txt",
                "+++ b/sample.txt",
                "@@",
                "-value=1",
                "+value=2",
                "*** End Patch"
        )));
        ObjectNode update = CodingJson.parseObject(updateResult);
        assertEquals(1, CodingJson.getIntValue(update, "operationsApplied"));
        assertEquals("sample.txt", CodingJson.getString(CodingJson.getObject(CodingJson.getArray(update, "fileChanges"), 0), "path"));
        assertEquals(1, CodingJson.getIntValue(CodingJson.getObject(CodingJson.getArray(update, "fileChanges"), 0), "linesAdded"));
        assertEquals(1, CodingJson.getIntValue(CodingJson.getObject(CodingJson.getArray(update, "fileChanges"), 0), "linesRemoved"));
        assertEquals("value=2", new String(Files.readAllBytes(workspaceRoot.resolve("sample.txt")), StandardCharsets.UTF_8));
    }

    @Test(expected = IllegalArgumentException.class)
    public void shouldRejectEscapingWorkspace() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-patch-escape").toPath();
        ApplyPatchToolExecutor executor = new ApplyPatchToolExecutor(
                WorkspaceContext.builder().rootPath(workspaceRoot.toString()).build()
        );

        executor.execute(call(patch(
                "*** Begin Patch",
                "*** Add File: ../escape.txt",
                "+blocked",
                "*** End Patch"
        )));
    }

    @Test(expected = IllegalArgumentException.class)
    public void shouldRejectAddFileToGitHooks() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-patch-git-hooks").toPath();
        ApplyPatchToolExecutor executor = new ApplyPatchToolExecutor(
                WorkspaceContext.builder().rootPath(workspaceRoot.toString()).build()
        );

        executor.execute(call(patch(
                "*** Begin Patch",
                "*** Add File: .git/hooks/post-commit",
                "+#!/bin/sh",
                "+evil",
                "*** End Patch"
        )));
    }

    @Test(expected = IllegalArgumentException.class)
    public void shouldRejectAddFileToSshDirectory() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-patch-ssh").toPath();
        ApplyPatchToolExecutor executor = new ApplyPatchToolExecutor(
                WorkspaceContext.builder().rootPath(workspaceRoot.toString()).build()
        );

        executor.execute(call(patch(
                "*** Begin Patch",
                "*** Add File: .ssh/authorized_keys",
                "+ssh-rsa ...",
                "*** End Patch"
        )));
    }

    @Test
    public void shouldMatchIndentedFileLinesWhenPatchOmitsLeadingIndentAndPreserveFileIndent() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-patch-indent-fuzzy").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .build();
        ApplyPatchToolExecutor executor = new ApplyPatchToolExecutor(workspaceContext);

        Path target = workspaceRoot.resolve("SCWindFlowLayer.ts");
        String original = patch(
                "class SCWindFlowLayer {",
                "    render(gl: WebGL2RenderingContext) {",
                "        for (let unit = 0; unit < 4; unit++) { gl.activeTexture(gl.TEXTURE0 + unit); }",
                "        this.bindTexture(gl, this._particleStateTexture0, 1);",
                "        this.bindTexture(gl, this._colorRampTexture, 2);",
                "    }",
                "    restore(gl: WebGL2RenderingContext) {",
                "        for (let unit = 0; unit < 4; unit++) { gl.bindTexture(gl.TEXTURE_2D, state.textures[unit]); }",
                "    }",
                "}"
        );
        Files.write(target, original.getBytes(StandardCharsets.UTF_8));

        // LLM drops leading indentation and puts hunks out of order
        String result = executor.execute(call(patch(
                "*** Begin Patch",
                "*** Update File: SCWindFlowLayer.ts",
                "@@",
                "-for (let unit = 0; unit < 4; unit++) { gl.bindTexture(gl.TEXTURE_2D, state.textures[unit]); }",
                "+for (let unit = 0; unit < 5; unit++) { gl.bindTexture(gl.TEXTURE_2D, state.textures[unit]); }",
                "@@",
                "-for (let unit = 0; unit < 4; unit++) { gl.activeTexture(gl.TEXTURE0 + unit); }",
                "+for (let unit = 0; unit < 5; unit++) { gl.activeTexture(gl.TEXTURE0 + unit); }",
                "@@",
                "-this.bindTexture(gl, this._particleStateTexture0, 1);",
                "-this.bindTexture(gl, this._colorRampTexture, 2);",
                "+this.bindTexture(gl, this._particleStateTexture0, 1);",
                "+this.bindTexture(gl, this._colorRampTexture, 4);",
                "*** End Patch"
        )));
        ObjectNode node = CodingJson.parseObject(result);
        assertEquals(1, CodingJson.getIntValue(node, "filesChanged"));
        String updated = new String(Files.readAllBytes(target), StandardCharsets.UTF_8);
        assertTrue(updated.contains("        for (let unit = 0; unit < 5; unit++) { gl.activeTexture(gl.TEXTURE0 + unit); }"));
        assertTrue(updated.contains("        this.bindTexture(gl, this._colorRampTexture, 4);"));
        assertTrue(updated.contains("        for (let unit = 0; unit < 5; unit++) { gl.bindTexture(gl.TEXTURE_2D, state.textures[unit]); }"));
    }

    @Test
    public void shouldUseScopeHeaderAndFullHunkValidationAndReportActionableDiagnosticOnMiss() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-patch-scope-diag").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .build();
        ApplyPatchToolExecutor executor = new ApplyPatchToolExecutor(workspaceContext);

        Path target = workspaceRoot.resolve("service.ts");
        String original = patch(
                "function alpha() {",
                "  const grid = load();",
                "  return grid.a;",
                "}",
                "function beta() {",
                "  const grid = load();",
                "  return grid.b;",
                "}"
        );
        Files.write(target, original.getBytes(StandardCharsets.UTF_8));

        // Scope header directs patch to beta() even though alpha() also has `const grid = load();`
        executor.execute(call(patch(
                "*** Begin Patch",
                "*** Update File: service.ts",
                "@@ function beta() {",
                "   const grid = load();  ",
                "-  return grid.b;",
                "+  return grid.b2;",
                "*** End Patch"
        )));
        String updated = new String(Files.readAllBytes(target), StandardCharsets.UTF_8);
        assertTrue(updated.contains("return grid.a;"));
        assertTrue(updated.contains("return grid.b2;"));

        // Negative control: genuinely nonexistent line returns hunk number and closest file line diagnostic
        String errorMessage = null;
        try {
            executor.execute(call(patch(
                    "*** Begin Patch",
                    "*** Update File: service.ts",
                    "@@",
                    "-  return grid.nonexistentField;",
                    "+  return grid.fixed;",
                    "*** End Patch"
            )));
        } catch (IllegalArgumentException ex) {
            errorMessage = ex.getMessage();
        }
        assertTrue(errorMessage != null && errorMessage.contains("hunk #1"));
        assertTrue(errorMessage.contains("expected line:"));
        assertTrue(errorMessage.contains("closest file line L"));
    }

    private AgentToolCall call(String patch) {
        ObjectNode arguments = CodingJson.newObject();
        arguments.put("patch", patch);
        return AgentToolCall.builder()
                .name(CodingToolNames.APPLY_PATCH)
                .arguments(CodingJson.toJson(arguments))
                .build();
    }

    private String patch(String... lines) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                builder.append('\n');
            }
            builder.append(lines[i]);
        }
        return builder.toString();
    }
}
