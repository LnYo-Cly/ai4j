package io.github.lnyocly.ai4j.cli.runtime;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.tui.TuiConfig;
import io.github.lnyocly.ai4j.tui.TuiInteractionState;
import io.github.lnyocly.ai4j.tui.TuiRenderContext;
import io.github.lnyocly.ai4j.tui.TuiScreenModel;
import io.github.lnyocly.ai4j.tui.TuiSessionView;
import io.github.lnyocly.ai4j.tui.TuiTheme;
import io.github.lnyocly.ai4j.tui.ui.ModernTuiSessionRenderer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class CliHarnessSummarySupportTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testHumanFocusedSnapshotFormattingAndTuiRender() throws Exception {
        ObjectNode tasks = CliJson.parseObjectOrNull("{\"ok\":true,\"rows\":["
                + "{\"taskId\":\"task_a1\",\"title\":\"Review Desktop HTML preview\",\"status\":\"in_review\",\"pinned\":true,\"updatedAt\":\"2026-11-24T01:03:00Z\"},"
                + "{\"taskId\":\"task_a2\",\"title\":\"Build TUI Harness panel\",\"status\":\"active\",\"updatedAt\":\"2026-11-24T01:01:00Z\"},"
                + "{\"taskId\":\"task_a3\",\"title\":\"Done historical item\",\"status\":\"done\",\"updatedAt\":\"2026-11-23T10:00:00Z\"}"
                + "]}");
        ObjectNode works = CliJson.parseObjectOrNull("{\"ok\":true,\"rows\":["
                + "{\"taskId\":\"work_1\",\"title\":\"Human UX Refresh\",\"taskCount\":4,\"counts\":{\"done\":3}}"
                + "]}");
        ObjectNode events = CliJson.parseObjectOrNull("{\"ok\":true,\"rows\":["
                + "{\"type\":\"execution_started\",\"occurredAt\":\"2026-11-24T01:00:00Z\",\"entityRefs\":[\"task/task_a2\"]},"
                + "{\"type\":\"execution_submitted\",\"occurredAt\":\"2026-11-24T01:02:00Z\",\"entityRefs\":[\"task/task_a1\"]}"
                + "]}");

        CliHarnessSummarySupport.Snapshot snap = CliHarnessSummarySupport.buildSnapshotFromHaJson(
                "ai4j-sdk", tasks, works, events);
        assertTrue(snap.isAvailable());
        assertEquals("Harness 1 in review", snap.getFooterBadge());
        assertTrue(snap.hasAttention());
        assertEquals(3, snap.getTotalTasks());
        assertEquals(1, snap.getDoneTasks());

        List<String> lines = CliHarnessSummarySupport.formatBoardLines(snap, "overview");
        String text = CliHarnessSummarySupport.renderOutputText(lines);
        assertTrue(text.contains("Needs Your Attention (1):"));
        assertTrue(text.contains("[REVIEW] Review Desktop HTML preview"));
        assertTrue(text.contains("Human UX Refresh"));
        assertTrue(text.contains("Recent Daily Progress:"));

        // Builtin state fallback test
        Path ws = tempFolder.getRoot().toPath();
        Path stateDir = ws.resolve(".ai4j").resolve("harness");
        Files.createDirectories(stateDir);
        Files.write(stateDir.resolve("state.json"),
                ("{\"tasks\":[{\"taskId\":\"t1\",\"title\":\"Builtin check\",\"status\":\"IN_REVIEW\"}]}")
                        .getBytes(StandardCharsets.UTF_8));
        CliHarnessSummarySupport support = new CliHarnessSummarySupport(ws);
        CliHarnessSummarySupport.Snapshot builtinSnap = support.loadSnapshot(true);
        assertTrue(builtinSnap.isAvailable());
        assertEquals("Harness 1 in review", builtinSnap.getFooterBadge());

        // TUI Modern renderer footer badge + Harness Overview modal check
        TuiInteractionState interaction = new TuiInteractionState();
        interaction.openHarnessBoard();
        TuiScreenModel model = TuiScreenModel.builder()
                .config(new TuiConfig())
                .theme(new TuiTheme())
                .interactionState(interaction)
                .cachedHarnessBoard(lines)
                .renderContext(TuiRenderContext.builder()
                        .provider("openai")
                        .protocol("chat")
                        .model("gpt-4o")
                        .workspace(ws.toString())
                        .harnessBadge(snap.getFooterBadge())
                        .harnessAttention(snap.hasAttention())
                        .terminalColumns(110)
                        .terminalRows(32)
                        .build())
                .build();

        String rendered = new ModernTuiSessionRenderer(new TuiConfig(), new TuiTheme(), false).render(model);
        assertNotNull(rendered);
        assertTrue(rendered.contains("Harness Overview"));
        assertTrue(rendered.contains("Harness 1 in review"));
        assertTrue(rendered.contains("Review Desktop HTML preview"));

        String legacyRendered = new TuiSessionView(new TuiConfig(), new TuiTheme(), false).render(model);
        assertNotNull(legacyRendered);
        assertTrue(legacyRendered.contains("Harness Overview"));
        assertTrue(legacyRendered.contains("Review Desktop HTML preview"));

        // Direct node cmd resolution, section cycling, and task detail rendering
        Path fakeShimDir = tempFolder.newFolder("ha-bin").toPath();
        Path fakeNode = Files.write(fakeShimDir.resolve("node.exe"), new byte[0]);
        Path fakeEntry = fakeShimDir.resolve("node_modules/@harness-anything/cli/dist/cli/src/index.js");
        Files.createDirectories(fakeEntry.getParent());
        Files.write(fakeEntry, "console.log('ok');".getBytes(StandardCharsets.UTF_8));
        List<String> parsedCmd = CliHarnessSummarySupport.parseDirectNodeCommandFromCmd(
                fakeShimDir,
                "\"%_prog%\"  \"%dp0%\\node_modules\\@harness-anything\\cli\\dist\\cli\\src\\index.js\" %*"
        );
        assertNotNull(parsedCmd);
        assertEquals(2, parsedCmd.size());
        assertEquals(fakeNode.toAbsolutePath().toString(), parsedCmd.get(0));
        assertEquals(fakeEntry.toAbsolutePath().toString(), parsedCmd.get(1));

        assertEquals("approvals", CliHarnessSummarySupport.cycleSection("overview", 1));
        assertEquals("tasks", CliHarnessSummarySupport.cycleSection("overview", -1));

        Path taskPkg = ws.resolve("harness").resolve("tasks").resolve("t1-demo");
        Files.createDirectories(taskPkg.resolve("artifacts"));
        Files.write(taskPkg.resolve("artifacts/report.html"), "<html></html>".getBytes(StandardCharsets.UTF_8));
        Files.write(taskPkg.resolve("closeout.md"), "# Closeout\nVerified end-to-end.".getBytes(StandardCharsets.UTF_8));
        List<String> detailLines = support.renderTaskDetailLines("t1");
        String detailText = CliHarnessSummarySupport.renderOutputText(detailLines);
        assertTrue(detailText.contains("Builtin check"));
        assertTrue(detailText.contains("artifacts/report.html"));
        assertTrue(detailText.contains("Verified end-to-end."));
    }
}
