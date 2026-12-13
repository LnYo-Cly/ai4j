package io.github.lnyocly.ai4j.cli.runtime;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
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
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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

        CliHarnessSummarySupport.Snapshot snap = CliHarnessSummarySupport.buildSnapshotFromJson(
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

        // Native .ai4j/harness state check
        Path ws = tempFolder.newFolder("ws-native").toPath();
        assertFalse(CliHarnessSummarySupport.hasNativeLedger(ws));
        Path stateDir = ws.resolve(".ai4j").resolve("harness");
        Files.createDirectories(stateDir);
        Files.write(stateDir.resolve("state.json"),
                ("{\"tasks\":[{\"taskId\":\"t1\",\"title\":\"Builtin check\",\"status\":\"IN_REVIEW\"}]}")
                        .getBytes(StandardCharsets.UTF_8));
        assertTrue(CliHarnessSummarySupport.hasNativeLedger(ws));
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

        assertEquals("approvals", CliHarnessSummarySupport.cycleSection("overview", 1));
        assertEquals("tasks", CliHarnessSummarySupport.cycleSection("overview", -1));

        // Native task package dir under .ai4j/harness/tasks/
        Path taskPkg = ws.resolve(".ai4j").resolve("harness").resolve("tasks").resolve("t1");
        Files.createDirectories(taskPkg.resolve("artifacts"));
        Files.write(taskPkg.resolve("artifacts/report.html"), "<html></html>".getBytes(StandardCharsets.UTF_8));
        Files.write(taskPkg.resolve("closeout.md"), "# Closeout\nVerified end-to-end.".getBytes(StandardCharsets.UTF_8));
        List<String> detailLines = support.renderTaskDetailLines("t1");
        String detailText = CliHarnessSummarySupport.renderOutputText(detailLines);
        assertTrue(detailText.contains("Builtin check"));
        assertTrue(detailText.contains("artifacts/report.html"));
        assertTrue(detailText.contains("Verified end-to-end."));
    }

    @Test
    public void testNativeOnlyDecouplingIgnoresExternalHaLedgerAndCompletesNatively() throws Exception {
        Path ws = tempFolder.newFolder("ws-decoupled").toPath();

        // Create an external ha directory ONLY — must NOT invoke external ha CLI and must report unavailable
        Path externalHaDir = ws.resolve("harness");
        Files.createDirectories(externalHaDir.resolve("tasks"));
        Files.write(externalHaDir.resolve("harness.yaml"), "repoId: external-ha-ignored\n".getBytes(StandardCharsets.UTF_8));

        CliHarnessSummarySupport support = new CliHarnessSummarySupport(ws);
        assertFalse(CliHarnessSummarySupport.hasNativeLedger(ws));
        assertFalse(support.loadSnapshot(true).isAvailable());
        assertTrue(support.completeTask("task_missing").contains("no active project ledger"));

        // Now initialize a real native ai4j-harness store alongside the external harness/ directory
        Path nativeDir = ws.resolve(".ai4j").resolve("harness");
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(nativeDir)
                .harnessId("ws-decoupled")
                .build());
        HarnessContract standardContract = new HarnessContract() {
            @Override
            public boolean requiresApprovedReview(TaskRecord task, SubmissionRecord submission) {
                return false;
            }

            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }

            @Override
            public boolean requiresContentPinnedConsent(TaskRecord task, SubmissionRecord submission) {
                return false;
            }
        };
        String taskId;
        try (HarnessCommandGateway gw = new HarnessCommandGateway(store, standardContract, HarnessActor.human("owner"))) {
            TaskRecord created = gw.createTask(HarnessTaskSpec.builder()
                    .title("Native decoupled task")
                    .goal("Verify zero external ha CLI")
                    .build(), HarnessActor.human("owner"));
            taskId = created.getTaskId();
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .taskId(taskId)
                    .inputSummary("Execute natively")
                    .build(), HarnessActor.agent("worker-1"));
            ExecutionRecord claimed = gw.claimExecution(exec.getExecutionId(), "worker-1", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("Native execution succeeded")
                    .build());
            gw.submitTask(taskId, claimed.getExecutionId(), HarnessSubmissionSpec.builder()
                    .completionClaim("Completed natively")
                    .deliverables(Collections.<String>emptyList())
                    .build(), HarnessActor.agent("worker-1"));
        }

        assertTrue(CliHarnessSummarySupport.hasNativeLedger(ws));
        CliHarnessSummarySupport.Snapshot beforeComplete = support.loadSnapshot(true);
        assertTrue(beforeComplete.isAvailable());
        assertEquals(1, beforeComplete.getTotalTasks());
        assertEquals(0, beforeComplete.getDoneTasks());
        assertEquals(1, beforeComplete.getOpenAttention());

        String msg = support.completeTask(taskId);
        assertTrue("Expected native completion message, got: " + msg, msg.contains("Completed task"));

        CliHarnessSummarySupport.Snapshot afterComplete = support.loadSnapshot(true);
        assertEquals(1, afterComplete.getDoneTasks());
        assertEquals(0, afterComplete.getOpenAttention());
    }
}
