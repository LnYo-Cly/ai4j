package io.github.lnyocly.ai4j.coding;

import io.github.lnyocly.ai4j.agent.AgentSession;
import io.github.lnyocly.ai4j.agent.sandbox.SandboxStatus;
import io.github.lnyocly.ai4j.agent.session.AgentSessionSandboxBinding;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.StaticToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.memory.MemorySnapshot;
import io.github.lnyocly.ai4j.agent.util.AgentInputItem;
import io.github.lnyocly.ai4j.coding.compact.CodingSessionCompactor;
import io.github.lnyocly.ai4j.coding.process.BashProcessLogChunk;
import io.github.lnyocly.ai4j.coding.process.BashProcessStatus;
import io.github.lnyocly.ai4j.coding.process.StoredProcessSnapshot;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CodingSessionTest {

    private static final String STUB_TOOL = "stub_tool";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void shouldSnapshotAndCompactSessionMemory() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session workspace")
                .build();

        CodingAgent agent = CodingAgents.builder()
                .modelClient(new CompactionAwareModelClient())
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        CodingSession session = agent.newSession();
        try {
            session.run("Inspect the repository layout.");
            session.run("Now summarize the current progress.");

            CodingSessionSnapshot before = session.snapshot();
            CodingSessionCompactResult compactResult = session.compact();
            CodingSessionSnapshot after = session.snapshot();

            assertTrue(before.getMemoryItemCount() >= 2);
            assertNotNull(compactResult.getSummary());
            assertNotNull(compactResult.getCheckpoint());
            assertTrue(compactResult.getSummary().contains("## Goal"));
            assertEquals(before.getMemoryItemCount(), compactResult.getBeforeItemCount());
            assertEquals(after.getMemoryItemCount(), compactResult.getAfterItemCount());
            assertTrue(after.getMemoryItemCount() <= before.getMemoryItemCount());
            assertTrue(compactResult.getEstimatedTokensBefore() > 0);
            assertEquals(workspaceRoot.toString(), after.getWorkspaceRoot());
            assertEquals("Continue the coding task.", after.getCheckpointGoal());
            assertEquals("manual", after.getLastCompactMode());
            assertTrue(compactResult.getStrategy().contains("checkpoint"));
            assertEquals(compactResult.getEstimatedTokensBefore(), after.getLastCompactTokensBefore());
            assertEquals(compactResult.getEstimatedTokensAfter(), after.getLastCompactTokensAfter());
        } finally {
            session.close();
        }
    }

    @Test
    public void shouldExportAndRestoreSessionState() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-restore").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session restore workspace")
                .build();

        CodingAgent agent = CodingAgents.builder()
                .modelClient(new CompactionAwareModelClient())
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        CodingSession first = agent.newSession("resume-session", null);
        CodingSessionState state;
        try {
            CodingAgentResult firstResult = first.run("Inspect the repository layout.");
            assertEquals("resume-session", firstResult.getSessionId());
            first.run("Now summarize the current progress.");
            state = first.exportState();
            assertNotNull(state.getRunId());
            assertEquals(first.getRunId(), state.getRunId());
        } finally {
            first.close();
        }

        CodingSession resumed = agent.newSession(state);
        try {
            CodingSessionSnapshot snapshot = resumed.snapshot();
            assertEquals("resume-session", resumed.getSessionId());
            assertEquals(state.getRunId(), resumed.getRunId());
            assertEquals(workspaceRoot.toString(), snapshot.getWorkspaceRoot());
            assertTrue(snapshot.getMemoryItemCount() >= 2);
            CodingAgentResult resumedResult = resumed.run("Continue from previous context.");
            assertEquals("resume-session", resumedResult.getSessionId());
            assertEquals(state.getRunId(), resumedResult.getRunId());
            assertTrue(resumed.snapshot().getMemoryItemCount() > snapshot.getMemoryItemCount());
        } finally {
            resumed.close();
        }
    }

    @Test
    public void shouldRestoreProcessMetadataAsReadOnlySnapshots() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-process-restore").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session process restore workspace")
                .build();

        CodingAgent agent = CodingAgents.builder()
                .modelClient(new CompactionAwareModelClient())
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        CodingSessionState seededState = CodingSessionState.builder()
                .sessionId("process-seeded")
                .workspaceRoot(workspaceRoot.toString())
                .memorySnapshot(firstMemorySnapshot())
                .processCount(1)
                .processSnapshots(Collections.singletonList(StoredProcessSnapshot.builder()
                        .processId("proc_demo")
                        .command("echo ready && sleep 10")
                        .workingDirectory(workspaceRoot.toString())
                        .status(BashProcessStatus.STOPPED)
                        .startedAt(System.currentTimeMillis())
                        .endedAt(System.currentTimeMillis())
                        .lastLogOffset(42L)
                        .lastLogPreview("[stdout] ready")
                        .restored(false)
                        .controlAvailable(true)
                        .build()))
                .build();

        try (CodingSession resumed = agent.newSession(seededState)) {
            CodingSessionSnapshot snapshot = resumed.snapshot();
            assertEquals(1, snapshot.getProcessCount());
            assertEquals(0, snapshot.getActiveProcessCount());
            assertEquals(1, snapshot.getRestoredProcessCount());
            assertTrue(snapshot.getProcesses().get(0).isRestored());
            assertFalse(snapshot.getProcesses().get(0).isControlAvailable());
        }
    }

    @Test
    public void shouldReadPreviewLogsFromRestoredProcessSnapshots() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-process-logs").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session restored process logs workspace")
                .build();

        CodingAgent agent = CodingAgents.builder()
                .modelClient(new CompactionAwareModelClient())
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        CodingSessionState seededState = CodingSessionState.builder()
                .sessionId("process-log-seeded")
                .workspaceRoot(workspaceRoot.toString())
                .memorySnapshot(firstMemorySnapshot())
                .processCount(1)
                .processSnapshots(Collections.singletonList(StoredProcessSnapshot.builder()
                        .processId("proc_demo")
                        .command("npm run dev")
                        .workingDirectory(workspaceRoot.toString())
                        .status(BashProcessStatus.STOPPED)
                        .startedAt(System.currentTimeMillis())
                        .endedAt(System.currentTimeMillis())
                        .lastLogOffset(30L)
                        .lastLogPreview("[stdout] server ready\n")
                        .restored(false)
                        .controlAvailable(true)
                        .build()))
                .build();

        try (CodingSession resumed = agent.newSession(seededState)) {
            BashProcessLogChunk logs = resumed.processLogs("proc_demo", null, 200);
            assertNotNull(logs);
            assertEquals("proc_demo", logs.getProcessId());
            assertTrue(logs.getContent().contains("server ready"));
            assertEquals(BashProcessStatus.STOPPED, logs.getStatus());
        }
    }

    @Test
    public void shouldAutoCompactWhenTokenBudgetExceeded() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-auto").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session auto compact workspace")
                .build();

        CodingAgent agent = CodingAgents.builder()
                .modelClient(new CompactionAwareModelClient())
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .codingOptions(CodingAgentOptions.builder()
                        .autoCompactEnabled(true)
                        .compactContextWindowTokens(120)
                        .compactReserveTokens(20)
                        .compactKeepRecentTokens(40)
                        .compactSummaryMaxOutputTokens(120)
                        .build())
                .build();

        CodingSession session = agent.newSession();
        try {
            session.run("Please write a very long analysis about the workspace state and repeat details many times.");
            CodingSessionCompactResult autoResult = session.drainLastAutoCompactResult();
            CodingSessionSnapshot snapshot = session.snapshot();

            assertNotNull(autoResult);
            assertTrue(autoResult.isAutomatic());
            assertTrue(autoResult.getSummary().contains("## Goal"));
            assertTrue(snapshot.getEstimatedContextTokens() <= autoResult.getEstimatedTokensBefore());
            assertNull(session.drainLastAutoCompactError());
            assertEquals("auto", snapshot.getLastCompactMode());
            assertTrue(autoResult.getStrategy().contains("checkpoint"));
            assertEquals("Continue the coding task.", snapshot.getCheckpointGoal());
        } finally {
            session.close();
        }
    }

    @Test
    public void shouldMicroCompactOversizedToolResultsBeforeFullCheckpointCompaction() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-micro").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session micro compact workspace")
                .build();

        QueueModelClient modelClient = new QueueModelClient();
        modelClient.enqueue(toolCallResult(STUB_TOOL, "call-1"));
        modelClient.enqueue(assistantResult("Tool work finished for this step."));

        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .toolRegistry(singleToolRegistry(STUB_TOOL))
                .toolExecutor(largeToolExecutor())
                .codingOptions(CodingAgentOptions.builder()
                        .autoCompactEnabled(true)
                        .compactContextWindowTokens(700)
                        .compactReserveTokens(120)
                        .compactKeepRecentTokens(200)
                        .toolResultMicroCompactEnabled(true)
                        .toolResultMicroCompactKeepRecent(0)
                        .toolResultMicroCompactMaxTokens(120)
                        .build())
                .build();

        try (CodingSession session = agent.newSession()) {
            session.run("Run the stub tool and continue.");
            assertTrue(modelClient.lastPrompt.contains("[tool result compacted to save context]"));

            CodingSessionCompactResult autoResult = session.drainLastAutoCompactResult();
            MemorySnapshot memorySnapshot = session.exportState().getMemorySnapshot();

            assertNotNull(autoResult);
            assertEquals("tool-result-micro", autoResult.getStrategy());
            assertTrue(autoResult.getCompactedToolResultCount() > 0);
            assertTrue(autoResult.getEstimatedTokensAfter() < autoResult.getEstimatedTokensBefore());
            assertTrue(String.valueOf(memorySnapshot.getItems()).contains("tool result compacted to save context"));
            assertEquals(0, modelClient.getSummaryPromptCount());
        }
    }

    @Test
    public void shouldOpenAutoCompactCircuitBreakerAfterRepeatedFailures() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-breaker").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session auto compact breaker workspace")
                .build();

        FailingCompactionModelClient modelClient = new FailingCompactionModelClient();
        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .codingOptions(CodingAgentOptions.builder()
                        .autoCompactEnabled(true)
                        .compactContextWindowTokens(160)
                        .compactReserveTokens(40)
                        .compactKeepRecentTokens(40)
                        .compactSummaryMaxOutputTokens(80)
                        .autoCompactMaxConsecutiveFailures(3)
                        .build())
                .build();

        try (CodingSession session = agent.newSession()) {
            session.run("First prompt.");
            assertNotNull(session.drainLastAutoCompactError());
            session.run("Second prompt.");
            assertNotNull(session.drainLastAutoCompactError());
            session.run("Third prompt.");
            Exception thirdError = session.drainLastAutoCompactError();

            CodingSessionSnapshot afterFailures = session.snapshot();
            assertNotNull(thirdError);
            assertTrue(thirdError.getMessage().contains("circuit breaker opened"));
            assertEquals(3, afterFailures.getAutoCompactFailureCount());
            assertTrue(afterFailures.isAutoCompactCircuitBreakerOpen());
            assertEquals(3, modelClient.getSummaryPromptCount());

            session.run("Fourth prompt.");
            Exception pausedError = session.drainLastAutoCompactError();

            assertNotNull(pausedError);
            assertTrue(pausedError.getMessage().contains("paused after 3 consecutive failures"));
            assertEquals(3, modelClient.getSummaryPromptCount());
        }
    }

    @Test
    public void shouldReturnTurnResultWhenAutoCompactTimesOut() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-timeout").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session auto compact timeout workspace")
                .build();

        BlockingCompactionModelClient modelClient = new BlockingCompactionModelClient(5_000L);
        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .codingOptions(CodingAgentOptions.builder()
                        .autoCompactEnabled(true)
                        .compactContextWindowTokens(160)
                        .compactReserveTokens(40)
                        .compactKeepRecentTokens(40)
                        .compactSummaryMaxOutputTokens(80)
                        .autoCompactTimeoutMs(200L)
                        .build())
                .build();

        try (CodingSession session = agent.newSession()) {
            long startedAt = System.currentTimeMillis();
            CodingAgentResult result = session.runSingleTurn(
                    CodingAgentRequest.builder()
                            .input("Please write a very long analysis about the workspace state and repeat details many times.")
                            .build(),
                    null);
            long elapsedMs = System.currentTimeMillis() - startedAt;

            assertNotNull(result);
            assertNotNull(result.getOutputText());
            assertTrue(result.getOutputText().contains("long-output-"));
            assertTrue("expected bounded turn completion, elapsed=" + elapsedMs, elapsedMs < 3_000L);
            Exception error = session.drainLastAutoCompactError();
            assertNotNull(error);
            assertTrue(String.valueOf(error.getMessage()).contains("timed out"));
            assertTrue(modelClient.getSummaryPromptCount() > 0);
        }
    }

    private final class BlockingCompactionModelClient implements AgentModelClient {

        private final long blockMillis;
        private int summaryPromptCount;

        private BlockingCompactionModelClient(long blockMillis) {
            this.blockMillis = blockMillis;
        }

        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            if (isCompactionPrompt(prompt)) {
                summaryPromptCount += 1;
                long deadline = System.currentTimeMillis() + blockMillis;
                while (System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(50L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                return AgentModelResult.builder()
                        .outputText("## Goal\nTimed out summary.\n")
                        .build();
            }
            String output = repeat("long-output-", 40);
            return AgentModelResult.builder()
                    .outputText(output)
                    .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", output)))
                    .build();
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            AgentModelResult result = create(prompt);
            if (listener != null && result != null && result.getOutputText() != null) {
                listener.onDeltaText(result.getOutputText());
                listener.onComplete(result);
            }
            return result;
        }

        private int getSummaryPromptCount() {
            return summaryPromptCount;
        }
    }

    @Test
    public void shouldRetryCompactSummaryAfterPromptTooLong() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-ptl-retry").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session prompt-too-long retry workspace")
                .build();

        PromptTooLongOnceCompactionModelClient modelClient = new PromptTooLongOnceCompactionModelClient(3200);
        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        try (CodingSession session = agent.newSession()) {
            session.run("Turn one.");
            session.run("Turn two.");
            session.run("Turn three.");

            CodingSessionCompactResult compactResult = session.compact();

            assertNotNull(compactResult);
            assertEquals(2, modelClient.getSummaryPromptCount());
            assertEquals(1, modelClient.getPromptTooLongFailures());
            assertTrue(compactResult.getSummary().contains("Compaction retry"));
            assertFalse(compactResult.getSummary().contains("Compaction fallback"));
        }
    }

    @Test
    public void shouldFallbackWhenPromptTooLongRetriesAreExhausted() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-ptl-fallback").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session prompt-too-long fallback workspace")
                .build();

        AlwaysPromptTooLongCompactionModelClient modelClient = new AlwaysPromptTooLongCompactionModelClient();
        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        try (CodingSession session = agent.newSession()) {
            session.run("Turn one.");
            session.run("Turn two.");
            session.run("Turn three.");

            CodingSessionCompactResult compactResult = session.compact();

            assertNotNull(compactResult);
            assertEquals(4, modelClient.getSummaryPromptCount());
            assertTrue(compactResult.isFallbackSummary());
            assertTrue(compactResult.getSummary().contains("Compaction fallback"));
            assertTrue(compactResult.getSummary().contains("Compaction retry"));
        }
    }

    @Test
    public void shouldUseSessionMemoryFallbackWhenCheckpointAlreadyExists() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-memory-fallback").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session memory fallback workspace")
                .build();

        FirstSummaryThenFailingCompactionModelClient modelClient = new FirstSummaryThenFailingCompactionModelClient();
        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        try (CodingSession session = agent.newSession()) {
            session.run("Create the initial checkpoint.");
            CodingSessionCompactResult first = session.compact();

            session.run("Follow-up change after the checkpoint already exists.");
            CodingSessionCompactResult second = session.compact();

            assertNotNull(first);
            assertNotNull(second);
            assertFalse(first.isFallbackSummary());
            assertTrue(second.isFallbackSummary());
            assertEquals("checkpoint-delta", second.getStrategy());
            assertTrue(second.isCheckpointReused());
            assertTrue(second.getSummary().contains("Session-memory fallback"));
            assertTrue(second.getSummary().contains("Previous compacted context retained."));
            assertTrue(second.getSummary().contains("Latest user delta: Follow-up change after the checkpoint already exists."));
        }
    }

    @Test
    public void shouldReuseExistingCheckpointForAggressiveFallback() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-aggressive-memory-fallback").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session aggressive memory fallback workspace")
                .build();

        FirstSummaryThenAggressiveFailingCompactionModelClient modelClient = new FirstSummaryThenAggressiveFailingCompactionModelClient();
        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .codingOptions(CodingAgentOptions.builder()
                        .autoCompactEnabled(false)
                        .compactContextWindowTokens(260)
                        .compactReserveTokens(80)
                        .compactKeepRecentTokens(800)
                        .compactSummaryMaxOutputTokens(120)
                        .build())
                .build();

        try (CodingSession session = agent.newSession()) {
            session.run("Create the initial checkpoint.");
            CodingSessionCompactResult first = session.compact();

            session.run("Make a very large follow-up change that should trigger aggressive compaction.");
            CodingSessionCompactResult second = session.compact();

            assertNotNull(first);
            assertNotNull(second);
            assertTrue(second.isFallbackSummary());
            assertEquals("aggressive-checkpoint-delta", second.getStrategy());
            assertTrue(second.isCheckpointReused());
            assertTrue(second.getSummary().contains("Session-memory fallback"));
            assertTrue(second.getSummary().contains("Created the initial checkpoint."));
            assertTrue(second.getSummary().contains("Latest user delta: Make a very large follow-up change that should trigger aggressive compaction."));
            assertEquals(3, modelClient.getSummaryPromptCount());
        }
    }

    @Test
    public void shouldExposeCheckpointDeltaStrategyWhenReusingPreviousCheckpoint() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-delta").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session delta compact workspace")
                .build();

        CompactionAwareModelClient modelClient = new CompactionAwareModelClient();
        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        try (CodingSession session = agent.newSession()) {
            session.run("Initial workspace analysis.");
            CodingSessionCompactResult first = session.compact();

            session.run("Apply another change after the first compact.");
            CodingSessionCompactResult second = session.compact();

            assertNotNull(first);
            assertNotNull(second);
            assertEquals("checkpoint", first.getStrategy());
            assertEquals("checkpoint-delta", second.getStrategy());
            assertFalse(first.isCheckpointReused());
            assertTrue(second.isCheckpointReused());
            assertTrue(second.getDeltaItemCount() > 0);
        }
    }

    @Test
    public void shouldPreserveLatestCompactMetadataAcrossExportAndRestore() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-compact-restore").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session compact restore workspace")
                .build();

        CompactionAwareModelClient modelClient = new CompactionAwareModelClient();
        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        CodingSessionState exportedState;
        CodingSessionCompactResult compactResult;
        try (CodingSession session = agent.newSession()) {
            session.run("Inspect the repository layout.");
            session.run("Summarize the current progress.");
            compactResult = session.compact();
            exportedState = session.exportState();
        }

        assertNotNull(exportedState);
        assertNotNull(exportedState.getLatestCompactResult());
        assertEquals(compactResult.getStrategy(), exportedState.getLatestCompactResult().getStrategy());

        try (CodingSession resumed = agent.newSession(exportedState)) {
            CodingSessionSnapshot snapshot = resumed.snapshot();

            assertEquals("manual", snapshot.getLastCompactMode());
            assertEquals(compactResult.getStrategy(), snapshot.getLastCompactStrategy());
            assertEquals(compactResult.getEstimatedTokensBefore(), snapshot.getLastCompactTokensBefore());
            assertEquals(compactResult.getEstimatedTokensAfter(), snapshot.getLastCompactTokensAfter());
            assertTrue(snapshot.getLastCompactSummary().contains("## Goal"));
        }
    }

    @Test
    public void shouldPreserveAutoCompactBreakerAcrossExportAndRestore() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-breaker-restore").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session breaker restore workspace")
                .build();

        FailingCompactionModelClient modelClient = new FailingCompactionModelClient();
        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .codingOptions(CodingAgentOptions.builder()
                        .autoCompactEnabled(true)
                        .compactContextWindowTokens(160)
                        .compactReserveTokens(40)
                        .compactKeepRecentTokens(40)
                        .compactSummaryMaxOutputTokens(80)
                        .autoCompactMaxConsecutiveFailures(3)
                        .build())
                .build();

        CodingSessionState exportedState;
        try (CodingSession session = agent.newSession()) {
            session.run("First prompt.");
            assertNotNull(session.drainLastAutoCompactError());
            session.run("Second prompt.");
            assertNotNull(session.drainLastAutoCompactError());
            session.run("Third prompt.");
            assertNotNull(session.drainLastAutoCompactError());

            exportedState = session.exportState();
            assertEquals(3, exportedState.getAutoCompactFailureCount());
            assertTrue(exportedState.isAutoCompactCircuitBreakerOpen());
        }

        try (CodingSession resumed = agent.newSession(exportedState)) {
            CodingSessionSnapshot snapshot = resumed.snapshot();

            assertEquals(3, snapshot.getAutoCompactFailureCount());
            assertTrue(snapshot.isAutoCompactCircuitBreakerOpen());

            resumed.run("Fourth prompt.");
            Exception pausedError = resumed.drainLastAutoCompactError();

            assertNotNull(pausedError);
            assertTrue(pausedError.getMessage().contains("paused after 3 consecutive failures"));
            assertEquals(3, modelClient.getSummaryPromptCount());
        }
    }

    @Test
    public void shouldPreserveSessionEventCorrelationFields() {
        SessionEvent event = SessionEvent.builder()
                .eventId("event-1")
                .runId("run-1")
                .sessionId("session-1")
                .turnId("turn-1")
                .traceId("trace-1")
                .type(io.github.lnyocly.ai4j.coding.session.SessionEventType.USER_MESSAGE)
                .summary("hello")
                .payload(Collections.<String, Object>singletonMap("input", "hello"))
                .build();

        String json = CodingJson.toJson(event);
        Map<?, ?> parsed = CodingJson.parseMap(json);
        assertEquals("event-1", parsed.get("eventId"));
        assertEquals("run-1", parsed.get("runId"));
        assertEquals("session-1", parsed.get("sessionId"));
        assertEquals("turn-1", parsed.get("turnId"));
        assertEquals("trace-1", parsed.get("traceId"));
    }

    @Test
    public void shouldClearPendingLoopArtifactsAfterManualCompact() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-manual-compact-cleanup").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session manual compact cleanup workspace")
                .build();

        CodingAgent agent = CodingAgents.builder()
                .modelClient(new CompactionAwareModelClient())
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        try (CodingSession session = agent.newSession()) {
            session.run("Inspect the repository layout.");
            session.recordLoopDecision(io.github.lnyocly.ai4j.coding.loop.CodingLoopDecision.builder()
                    .turnNumber(1)
                    .continueLoop(false)
                    .summary("stale loop state")
                    .build());

            session.compact();

            assertTrue(session.drainLoopDecisions().isEmpty());
            assertTrue(session.drainAutoCompactResults().isEmpty());
            assertTrue(session.drainAutoCompactErrors().isEmpty());
        }
    }

    @Test
    public void sandboxFacadeShouldDelegateToUnderlyingSessionAndStayIdempotent() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-sandbox-facade").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("JUnit coding session sandbox facade workspace")
                .build();

        CodingAgent agent = CodingAgents.builder()
                .modelClient(new CompactionAwareModelClient())
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .build();

        try (CodingSession session = agent.newSession()) {
            AgentSession delegate = session.getDelegate();
            assertNotNull(delegate.getRunId());
            assertEquals(delegate.getRunId(), session.getRunId());

            // No sandbox bound: facade methods are no-ops.
            session.updateSandboxStatus(SandboxStatus.CLOSED);
            session.clearSandbox();
            assertNull(delegate.getSandboxBinding());

            // Bind directly on the delegate, then exercise the facade.
            delegate.bindSandbox(AgentSessionSandboxBinding.builder()
                    .providerId("fake")
                    .sandboxSessionId("sbx-1")
                    .status(SandboxStatus.RUNNING)
                    .build());
            session.updateSandboxStatus(SandboxStatus.CLOSED);
            assertEquals(SandboxStatus.CLOSED, delegate.getSandboxBinding().getStatus());

            session.clearSandbox();
            assertNull(delegate.getSandboxBinding());

            // Idempotent second clear: still null, no exception.
            session.clearSandbox();
            assertNull(delegate.getSandboxBinding());
        }
    }

    @Test
    public void shouldUseForkedPrefixAndPreserveNineSectionMarkdownAndActiveFiles() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-forked-prefix").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .description("Forked-prefix compaction test workspace")
                .build();

        final java.util.List<AgentPrompt> capturedPrompts = new java.util.ArrayList<AgentPrompt>();
        AgentModelClient modelClient = new AgentModelClient() {
            private int normalCalls = 0;

            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                capturedPrompts.add(prompt == null ? null : prompt.toBuilder().build());
                if (isCompactionPrompt(prompt)) {
                    return AgentModelResult.builder()
                            .outputText("<analysis>\nDraft scratchpad: reviewed tool call and messages.\n</analysis>\n"
                                    + "<summary>\n"
                                    + "## 1. Primary Request and Intent\n"
                                    + "Refactor the compaction pipeline for KV cache reuse.\n\n"
                                    + "## 2. Key Technical Concepts\n"
                                    + "- Forked-Prefix compaction\n\n"
                                    + "## 3. Files and Code Sections\n"
                                    + "- `CodingSessionCompactor.java`\n\n"
                                    + "## 4. Errors and Fixes\n"
                                    + "- None\n\n"
                                    + "## 5. Problem Solving\n"
                                    + "- Verified tool call continuity\n\n"
                                    + "## 6. All User Messages\n"
                                    + "- \"Inspect src/App.java and prepare compaction.\"\n\n"
                                    + "## 7. Pending Tasks\n"
                                    + "- Verify desktop UI badge\n\n"
                                    + "## 8. Current Work\n"
                                    + "- Writing compaction tests\n\n"
                                    + "## 9. Optional Next Step\n"
                                    + "- Run full Maven test suite\n"
                                    + "</summary>")
                            .build();
                }
                normalCalls++;
                if (normalCalls == 1) {
                    java.util.List<AgentToolCall> calls = Collections.singletonList(AgentToolCall.builder()
                            .name(STUB_TOOL)
                            .arguments("{\"path\":\"src/UntrackedFile.java\"}")
                            .callId("call-file-1")
                            .type("function")
                            .build());
                    return AgentModelResult.builder()
                            .toolCalls(calls)
                            .memoryItems(Collections.<Object>singletonList(
                                    AgentInputItem.assistantToolCallsMessage(null, calls)))
                            .build();
                }
                return assistantResult("Inspected src/UntrackedFile.java successfully.");
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };

        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .systemPrompt("CUSTOM_STATIC_SYSTEM_PROMPT")
                .workspaceContext(workspaceContext)
                .toolRegistry(singleToolRegistry(STUB_TOOL))
                .toolExecutor(new ToolExecutor() {
                    @Override
                    public String execute(AgentToolCall call) {
                        return "file contents ok";
                    }
                })
                .build();

        try (CodingSession session = agent.newSession()) {
            session.run("Inspect src/App.java and prepare compaction.");
            CodingSessionCompactResult compactResult = session.compact("Focus on KV cache behavior");

            assertNotNull(compactResult);
            assertTrue(compactResult.isForkedPrefix());
            assertFalse(compactResult.isFallbackSummary());
            assertNotNull(compactResult.getCheckpoint());
            assertNotNull(compactResult.getCheckpoint().getMarkdownSummary());
            assertFalse(compactResult.getSummary().contains("Draft scratchpad"));
            assertTrue(compactResult.getSummary().contains("## 6. All User Messages"));
            assertTrue(compactResult.getSummary().contains("Inspect src/App.java and prepare compaction."));
            assertTrue(compactResult.getSummary().contains("### Active Files Snapshot"));
            assertTrue(compactResult.getSummary().contains("src/UntrackedFile.java"));

            AgentPrompt compactPrompt = capturedPrompts.get(capturedPrompts.size() - 1);
            String expectedSystemPrompt = session.getDelegate().getContext().getSystemPrompt();
            assertEquals(expectedSystemPrompt, compactPrompt.getSystemPrompt());
            assertNotNull(compactPrompt.getTools());
            assertFalse(compactPrompt.getTools().isEmpty());
            assertTrue(compactPrompt.getItems().size() >= 3);
            String lastItem = String.valueOf(compactPrompt.getItems().get(compactPrompt.getItems().size() - 1));
            assertTrue(lastItem.contains(CodingSessionCompactor.FORKED_COMPACT_MARKER));
            assertTrue(lastItem.contains("Additional focus: Focus on KV cache behavior"));
        }
    }

    @Test
    public void shouldFallbackToNonForkedSummarizationPromptWhenSystemPromptIsBlank() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-session-non-forked").toPath();
        WorkspaceContext workspaceContext = WorkspaceContext.builder()
                .rootPath(workspaceRoot.toString())
                .build();

        final AgentPrompt[] capturedCompactPrompt = new AgentPrompt[1];
        AgentModelClient modelClient = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                if (isCompactionPrompt(prompt)) {
                    capturedCompactPrompt[0] = prompt;
                    return AgentModelResult.builder()
                            .outputText("## Goal\nContinue legacy session.\n## Next Steps\n1. Finish check.")
                            .build();
                }
                return assistantResult("done");
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };

        CodingAgent agent = CodingAgents.builder()
                .modelClient(modelClient)
                .model("glm-4.5-flash")
                .workspaceContext(workspaceContext)
                .codingOptions(CodingAgentOptions.builder()
                        .prependWorkspaceInstructions(false)
                        .build())
                .build();

        try (CodingSession session = agent.newSession()) {
            session.run("Run without system prompt.");
            CodingSessionCompactResult compactResult = session.compact();

            assertNotNull(compactResult);
            assertFalse(compactResult.isForkedPrefix());
            assertNotNull(capturedCompactPrompt[0]);
            assertTrue(capturedCompactPrompt[0].getSystemPrompt().contains("context checkpoint summaries"));
            assertTrue(compactResult.getSummary().contains("## Goal"));
        }
    }

    private static boolean isCompactionPrompt(AgentPrompt prompt) {
        if (prompt == null) {
            return false;
        }
        if (prompt.getSystemPrompt() != null
                && prompt.getSystemPrompt().contains("context checkpoint summaries")) {
            return true;
        }
        if (prompt.getItems() != null && !prompt.getItems().isEmpty()) {
            Object last = prompt.getItems().get(prompt.getItems().size() - 1);
            return last != null && String.valueOf(last).contains(CodingSessionCompactor.FORKED_COMPACT_MARKER);
        }
        return false;
    }

    private static final class CompactionAwareModelClient implements AgentModelClient {

        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            if (isCompactionPrompt(prompt)) {
                return AgentModelResult.builder()
                        .outputText("{\n"
                                + "  \"goal\": \"Continue the coding task.\",\n"
                                + "  \"constraints\": [\"Preserve exact file paths.\"],\n"
                                + "  \"progress\": {\n"
                                + "    \"done\": [\"Compacted old messages.\"],\n"
                                + "    \"inProgress\": [\"Continue with the latest kept context.\"],\n"
                                + "    \"blocked\": []\n"
                                + "  },\n"
                                + "  \"keyDecisions\": [\"**Compaction**: Summarized older messages into a checkpoint.\"],\n"
                                + "  \"nextSteps\": [\"Continue the coding task from the latest workspace state.\"],\n"
                                + "  \"criticalContext\": [\"Keep using the same workspace and session.\"]\n"
                                + "}")
                        .build();
            }
            String text = findLastUserText(prompt);
            if (text.contains("very long analysis")) {
                String output = repeat("long-output-", 80);
                return AgentModelResult.builder()
                        .outputText(output)
                        .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", output)))
                        .build();
            }
            return AgentModelResult.builder()
                    .outputText("echo")
                    .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", "echo")))
                    .build();
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            AgentModelResult result = create(prompt);
            if (listener != null) {
                listener.onDeltaText(result.getOutputText());
                listener.onComplete(result);
            }
            return result;
        }

        private String findLastUserText(AgentPrompt prompt) {
            if (prompt == null || prompt.getItems() == null || prompt.getItems().isEmpty()) {
                return "";
            }
            Object last = prompt.getItems().get(prompt.getItems().size() - 1);
            return last == null ? "" : String.valueOf(last);
        }

        private String repeat(String text, int times) {
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < times; i++) {
                builder.append(text);
            }
            return builder.toString();
        }
    }

    private MemorySnapshot firstMemorySnapshot() {
        return MemorySnapshot.from(Collections.<Object>singletonList(AgentInputItem.userMessage("hello")), null);
    }

    private AgentToolRegistry singleToolRegistry(String toolName) {
        Tool.Function function = new Tool.Function();
        function.setName(toolName);
        function.setDescription("Stub tool for testing");
        return new StaticToolRegistry(Collections.<Object>singletonList(new Tool("function", function)));
    }

    private ToolExecutor largeToolExecutor() {
        return new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) {
                return repeat("tool-output-", 260);
            }
        };
    }

    private AgentModelResult toolCallResult(String toolName, String callId) {
        return AgentModelResult.builder()
                .toolCalls(Collections.singletonList(AgentToolCall.builder()
                        .name(toolName)
                        .arguments("{}")
                        .callId(callId)
                        .type("function")
                        .build()))
                .memoryItems(Collections.<Object>emptyList())
                .build();
    }

    private AgentModelResult assistantResult(String text) {
        return AgentModelResult.builder()
                .outputText(text)
                .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", text)))
                .build();
    }

    private String repeat(String text, int times) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < times; i++) {
            builder.append(text);
        }
        return builder.toString();
    }

    private String findLastUserText(AgentPrompt prompt) {
        if (prompt == null || prompt.getItems() == null || prompt.getItems().isEmpty()) {
            return "";
        }
        Object last = prompt.getItems().get(prompt.getItems().size() - 1);
        return last == null ? "" : String.valueOf(last);
    }

    @Test
    public void shouldCompactRejectedHistoryBeforeStreamingContinuation() throws Exception {
        QueueModelClient client = new QueueModelClient();
        client.enqueue(assistantResult("## Goal\nContinue the prior task."));
        client.enqueue(assistantResult("done"));
        CodingAgent agent = CodingAgents.builder().modelClient(client).model("test")
                .workspaceContext(WorkspaceContext.builder().rootPath(temporaryFolder.newFolder().getPath()).build())
                .codingOptions(CodingAgentOptions.builder().autoCompactEnabled(false).compactKeepRecentTokens(128).build())
                .build();
        try (CodingSession session = agent.newSession()) {
            session.getDelegate().getContext().getMemory().addUserInput(repeat("old-history-", 2500));
            session.updateCompactionOptions(true, 8192, 4096);
            session.runSingleTurnStream(CodingAgentRequest.builder().input("resume my task").build(), null, null);
            assertTrue(client.lastPrompt.contains("resume my task"));
            assertFalse(client.lastPrompt.contains("old-history-"));
            assertEquals(1, client.summaryPromptCount);
            assertEquals(1, session.drainAutoCompactResults().size());
        }
    }

    @Test
    public void shouldTriggerAtExactBudgetOnlyWhenEnabled() {
        CodingSessionCompactor compactor = new CodingSessionCompactor();
        MemorySnapshot memory = MemorySnapshot.from(Collections.<Object>singletonList(
                AgentInputItem.userMessage(repeat("old-history-", 300))), null);
        int tokens = compactor.estimateContextTokens(memory.getItems(), null);
        CodingAgentOptions options = CodingAgentOptions.builder().compactContextWindowTokens(tokens * 2)
                .compactReserveTokens(tokens).autoCompactEnabled(true).build();
        assertNull(compactor.prepare(memory, options.toBuilder().autoCompactEnabled(false).build(), false));
        assertNull(compactor.prepare(memory, options.toBuilder().compactReserveTokens(tokens - 1).build(), false));
        assertNotNull(compactor.prepare(memory, options, false));
    }

    @Test
    public void retriesOnlyRejectedRequestWithSmallerHistory() throws Exception {
        for (boolean stream : new boolean[]{true, false}) {
            QueueModelClient client = new QueueModelClient();
            client.refusals = 1;
            client.enqueue(assistantResult("## Goal\nPreserve recent work."));
            client.enqueue(assistantResult("done"));
            CodingAgent agent = CodingAgents.builder().modelClient(client).model("test")
                    .workspaceContext(WorkspaceContext.builder().rootPath(temporaryFolder.newFolder().getPath()).build())
                    .codingOptions(CodingAgentOptions.builder().autoCompactEnabled(true).compactKeepRecentTokens(128).build())
                    .build();
            try (CodingSession session = agent.newSession()) {
                session.getDelegate().getContext().getMemory().addUserInput(repeat("oversized-history-", 2500));
                session.getDelegate().getContext().getOptions().setStream(stream);
                if (stream) session.runSingleTurnStream(CodingAgentRequest.builder().input("continue now").build(), e -> {}, null);
                else session.run("continue now");
                assertEquals(2, client.calls);
                assertEquals(1, client.summaryPromptCount);
                assertTrue(client.lastPrompt.contains("continue now"));
                assertFalse(client.lastPrompt.contains("oversized-history-"));
                assertEquals(client.lastPrompt.indexOf("continue now"), client.lastPrompt.lastIndexOf("continue now"));
            }
        }
    }

    @Test
    public void shrinksRejectedToolOutputWithoutRepeatingTool() throws Exception {
        QueueModelClient client = new QueueModelClient();
        client.rejectAt = 2;
        client.enqueue(toolCallResult(STUB_TOOL, "one"));
        client.enqueue(assistantResult("finished"));
        int[] toolCalls = {0};
        CodingAgent agent = CodingAgents.builder().modelClient(client).model("test")
                .workspaceContext(WorkspaceContext.builder().rootPath(temporaryFolder.newFolder().getPath()).build())
                .toolRegistry(singleToolRegistry(STUB_TOOL))
                .toolExecutor(call -> { toolCalls[0]++; return repeat("large-tool-output-", 500); })
                .codingOptions(CodingAgentOptions.builder().autoCompactEnabled(true).toolResultMicroCompactMaxTokens(120).build())
                .build();
        try (CodingSession session = agent.newSession()) {
            session.run("please run once");
            assertEquals(1, toolCalls[0]);
            assertEquals(3, client.calls);
            assertEquals(0, client.summaryPromptCount);
            assertTrue(client.lastPrompt.contains("tool result compacted to save context"));
        }
    }

    @Test
    public void rejectsUnrelatedOrIneligibleErrors() {
        assertTrue(CodingOverflowRecovery.overflow(new IllegalStateException("HTTP 413")));
        assertFalse(CodingOverflowRecovery.overflow(new IllegalStateException("401 context_length_exceeded")));
        assertFalse(CodingOverflowRecovery.overflow(new IllegalStateException("403 prompt is too long")));
        assertFalse(CodingOverflowRecovery.overflow(new IllegalStateException("upstream rejected this request")));
    }

    @Test
    public void stopsAfterOneRetryAndDoesNotRetryPartialStreamsOrEmptyHistory() throws Exception {
        for (String scenario : new String[]{"again", "partial", "empty", "disabled"}) {
            QueueModelClient client = new QueueModelClient();
            client.refusals = 2;
            client.partial = "partial".equals(scenario);
            client.enqueue(assistantResult("## Goal\nPreserve recent work."));
            CodingAgent agent = CodingAgents.builder().modelClient(client).model("test")
                    .workspaceContext(WorkspaceContext.builder().rootPath(temporaryFolder.newFolder().getPath()).build())
                    .codingOptions(CodingAgentOptions.builder().autoCompactEnabled(!"disabled".equals(scenario)).compactKeepRecentTokens(128).build())
                    .build();
            try (CodingSession session = agent.newSession()) {
                if (!"empty".equals(scenario)) session.getDelegate().getContext().getMemory().addUserInput(repeat("history-", 2800));
                try {
                    session.getDelegate().getContext().getOptions().setStream(true);
                    session.runSingleTurnStream(CodingAgentRequest.builder().input("continue here").build(), e -> {}, null);
                    org.junit.Assert.fail("rejection must propagate");
                } catch (IllegalStateException expected) {
                    assertEquals("context_length_exceeded", expected.getMessage());
                }
                assertEquals(scenario, "again".equals(scenario) ? 2 : 1, client.calls);
                assertEquals(scenario, "again".equals(scenario) ? 1 : 0, client.summaryPromptCount);
            }
        }
    }

    private static final class QueueModelClient implements AgentModelClient {
        private boolean partial;
        private int refusals;
        private int rejectAt;
        private int calls;

        private final Deque<AgentModelResult> results = new ArrayDeque<AgentModelResult>();
        private int summaryPromptCount;
        private String lastPrompt;

        private void enqueue(AgentModelResult result) {
            results.addLast(result);
        }

        private int getSummaryPromptCount() {
            return summaryPromptCount;
        }

        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            if (isCompactionPrompt(prompt)) {
                summaryPromptCount += 1;
            } else {
                calls++;
                if (calls <= refusals || calls == rejectAt) throw new IllegalStateException("context_length_exceeded");
                lastPrompt = String.valueOf(prompt.getItems());
            }
            AgentModelResult result = results.removeFirst();
            return result == null ? AgentModelResult.builder().build() : result;
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            if (partial && listener != null) listener.onDeltaText("partial output");
            AgentModelResult result = create(prompt);
            if (listener != null && result != null && result.getOutputText() != null) {
                listener.onDeltaText(result.getOutputText());
                listener.onComplete(result);
            }
            return result;
        }
    }

    private final class FailingCompactionModelClient implements AgentModelClient {

        private int summaryPromptCount;

        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            if (isCompactionPrompt(prompt)) {
                summaryPromptCount += 1;
                throw new IllegalStateException("summary model unavailable");
            }
            String output = repeat("long-output-", 40);
            return AgentModelResult.builder()
                    .outputText(output)
                    .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", output)))
                    .build();
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            AgentModelResult result = create(prompt);
            if (listener != null && result != null && result.getOutputText() != null) {
                listener.onDeltaText(result.getOutputText());
                listener.onComplete(result);
            }
            return result;
        }

        private int getSummaryPromptCount() {
            return summaryPromptCount;
        }
    }

    private final class PromptTooLongOnceCompactionModelClient implements AgentModelClient {

        private final int promptTooLongThreshold;
        private int summaryPromptCount;
        private int promptTooLongFailures;

        private PromptTooLongOnceCompactionModelClient(int promptTooLongThreshold) {
            this.promptTooLongThreshold = promptTooLongThreshold;
        }

        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            if (isCompactionPrompt(prompt)) {
                summaryPromptCount += 1;
                int totalLength = prompt.getItems() == null ? 0 : String.valueOf(prompt.getItems()).length();
                if (promptTooLongFailures == 0 && totalLength >= promptTooLongThreshold) {
                    promptTooLongFailures += 1;
                    throw new IllegalStateException("Prompt too long for compact summary.");
                }
                return AgentModelResult.builder()
                        .outputText("{\n"
                                + "  \"goal\": \"Continue the coding task.\",\n"
                                + "  \"constraints\": [\"Retry summary when needed.\"],\n"
                                + "  \"progress\": {\n"
                                + "    \"done\": [\"Recovered compaction after a prompt-too-long retry.\"],\n"
                                + "    \"inProgress\": [\"Continue from compacted context.\"],\n"
                                + "    \"blocked\": []\n"
                                + "  },\n"
                                + "  \"keyDecisions\": [\"Use retry slicing when the summary prompt exceeds context.\"],\n"
                                + "  \"nextSteps\": [\"Continue from the compacted checkpoint.\"],\n"
                                + "  \"criticalContext\": [\"Retry path succeeded.\"]\n"
                                + "}")
                        .build();
            }
            String output = repeat("session-output-", 90);
            return AgentModelResult.builder()
                    .outputText(output)
                    .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", output)))
                    .build();
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            AgentModelResult result = create(prompt);
            if (listener != null && result != null && result.getOutputText() != null) {
                listener.onDeltaText(result.getOutputText());
                listener.onComplete(result);
            }
            return result;
        }

        private int getSummaryPromptCount() {
            return summaryPromptCount;
        }

        private int getPromptTooLongFailures() {
            return promptTooLongFailures;
        }
    }

    private final class AlwaysPromptTooLongCompactionModelClient implements AgentModelClient {

        private int summaryPromptCount;

        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            if (isCompactionPrompt(prompt)) {
                summaryPromptCount += 1;
                throw new IllegalStateException("Maximum context length exceeded for compact summary.");
            }
            String output = repeat("session-output-", 90);
            return AgentModelResult.builder()
                    .outputText(output)
                    .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", output)))
                    .build();
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            AgentModelResult result = create(prompt);
            if (listener != null && result != null && result.getOutputText() != null) {
                listener.onDeltaText(result.getOutputText());
                listener.onComplete(result);
            }
            return result;
        }

        private int getSummaryPromptCount() {
            return summaryPromptCount;
        }
    }

    private final class FirstSummaryThenFailingCompactionModelClient implements AgentModelClient {

        private int summaryPromptCount;

        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            if (isCompactionPrompt(prompt)) {
                summaryPromptCount += 1;
                if (summaryPromptCount == 1) {
                    return AgentModelResult.builder()
                            .outputText("{\n"
                                    + "  \"goal\": \"Continue the coding task.\",\n"
                                    + "  \"constraints\": [\"Preserve exact file paths.\"],\n"
                                    + "  \"progress\": {\n"
                                    + "    \"done\": [\"Created the initial checkpoint.\"],\n"
                                    + "    \"inProgress\": [\"Wait for the next delta.\"],\n"
                                    + "    \"blocked\": []\n"
                                    + "  },\n"
                                    + "  \"keyDecisions\": [\"Use checkpoint + delta updates.\"],\n"
                                    + "  \"nextSteps\": [\"Continue from the next user change.\"],\n"
                                    + "  \"criticalContext\": [\"Checkpoint already exists before the next compact.\"]\n"
                                    + "}")
                            .build();
                }
                throw new IllegalStateException("summary model unavailable");
            }
            return AgentModelResult.builder()
                    .outputText("echo")
                    .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", "echo")))
                    .build();
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            AgentModelResult result = create(prompt);
            if (listener != null && result != null && result.getOutputText() != null) {
                listener.onDeltaText(result.getOutputText());
                listener.onComplete(result);
            }
            return result;
        }
    }

    private final class FirstSummaryThenAggressiveFailingCompactionModelClient implements AgentModelClient {

        private int summaryPromptCount;

        @Override
        public AgentModelResult create(AgentPrompt prompt) {
            if (isCompactionPrompt(prompt)) {
                summaryPromptCount += 1;
                if (summaryPromptCount == 1 || summaryPromptCount == 2) {
                    return AgentModelResult.builder()
                            .outputText("{\n"
                                    + "  \"goal\": \"Continue the coding task.\",\n"
                                    + "  \"constraints\": [\"Preserve exact file paths.\"],\n"
                                    + "  \"progress\": {\n"
                                    + "    \"done\": [\"Created the initial checkpoint.\"],\n"
                                    + "    \"inProgress\": [\"Handle the recent large delta.\"],\n"
                                    + "    \"blocked\": []\n"
                                    + "  },\n"
                                    + "  \"keyDecisions\": [\"Use checkpoint + delta updates.\"],\n"
                                    + "  \"nextSteps\": [\"Continue from the next user change.\"],\n"
                                    + "  \"criticalContext\": [\"Checkpoint already exists before aggressive compact.\"]\n"
                                    + "}")
                            .build();
                }
                throw new IllegalStateException("summary model unavailable");
            }
            String text = findLastUserText(prompt);
            if (text.contains("very large follow-up change")) {
                String output = repeat("large-follow-up-output-", 240);
                return AgentModelResult.builder()
                        .outputText(output)
                        .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", output)))
                        .build();
            }
            return AgentModelResult.builder()
                    .outputText("echo")
                    .memoryItems(Collections.<Object>singletonList(AgentInputItem.message("assistant", "echo")))
                    .build();
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
            AgentModelResult result = create(prompt);
            if (listener != null && result != null && result.getOutputText() != null) {
                listener.onDeltaText(result.getOutputText());
                listener.onComplete(result);
            }
            return result;
        }

        private int getSummaryPromptCount() {
            return summaryPromptCount;
        }
    }
}
