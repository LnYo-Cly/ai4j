package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.harness.CheckpointRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.LeaseClaimRequest;
import io.github.lnyocly.ai4j.harness.dispatch.HarnessDispatchService;
import io.github.lnyocly.ai4j.harness.dispatch.RecoverExecutionRequest;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class FleetEdgeCheckpointResumeTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final ExecutionRecord exec = ExecutionRecord.builder().executionId("exec").taskId("task")
            .leaseId("lease").assignedNodeId("edge").fencingToken(7L).build();
    private final FleetEdgeWorkerRunner.ExecutionContext ctx = new FleetEdgeWorkerRunner.ExecutionContext(exec);
    private final IOException reset = new IOException("ACP RPC error: stream was reset: CANCEL");
    private final Map<String, String> binding = new HashMap<>();
    private EdgeWorkspaceGitSupport.WorktreeResult tree;
    private int calls;
    private int probes;

    @Before public void prepare() throws Exception {
        Path path = temp.newFolder(".worktrees", "task").toPath();
        tree = new EdgeWorkspaceGitSupport.WorktreeResult(true, null, null, path, "edge-task", null, null, 0, null);
        binding.put("path", path.toString());
        binding.put("branch", tree.branch);
        git("init", "-b", tree.branch);
        Files.write(path.resolve("tracked.txt"), "first\n".getBytes(StandardCharsets.UTF_8));
        git("add", "tracked.txt");
        git("-c", "user.name=Test", "-c", "user.email=test@example.invalid", "commit", "--no-gpg-sign", "-m", "initial");
        Files.write(path.resolve("tracked.txt"), "changed\n".getBytes(StandardCharsets.UTF_8));
        Files.createFile(path.resolve("untracked.txt"));
        long now = System.currentTimeMillis();
        ctx.recordLeaseHeartbeat(now, now + 60000);
        ctx.attachLeaseVerifier(c -> { probes++; return System.currentTimeMillis() + 60000; });
    }

    private void git(String... args) {
        ArrayList<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(Arrays.asList(args));
        EdgeWorkspaceGitSupport.CommandResult r = new EdgeWorkspaceGitSupport.SystemCommandRunner()
                .run(tree.path, cmd, null, 15000L);
        assertEquals(r.output, 0, r.exitCode);
    }

    private void tool(String id, String status) {
        Map<String, Object> activity = new HashMap<>();
        activity.put("taskId", "task");
        activity.put("refId", id);
        activity.put("steps", new ArrayList<>());
        FleetEdgeRuntimeHooks.RuntimeState previous = FleetEdgeRuntimeHooks.begin(ctx, null, null, "task", "scope", tree.path);
        try {
            WorkerPromptContextBuilder.applyAcpSessionUpdate(activity, new ObjectMapper().createObjectNode()
                    .put("sessionUpdate", "tool_call_update").put("toolCallId", "tool")
                    .put("title", "edit private details").put("kind", "edit").put("status", status), new StringBuilder());
        } finally {
            FleetEdgeRuntimeHooks.end(previous);
        }
    }

    private String attempt(Exception failure, boolean again) throws Exception {
        return ctx.checkpoints.run("finish", exec, ctx, tree, () -> false, () -> binding, prompt -> {
            if (++calls == 1 || again) throw failure;
            return prompt;
        });
    }

    private void stopped(Exception failure) {
        calls = 0;
        assertSame(failure, assertThrows(Exception.class, () -> attempt(failure, false)));
        assertEquals(1, calls);
    }

    @Test public void resumesWithOnlyCompletedStepsAndExistingGitState() throws Exception {
        tool("exec", "completed");
        String resumed = attempt(reset, false);
        assertEquals(2, calls);
        assertEquals(1, probes);
        assertTrue(resumed.startsWith("finish"));
        assertTrue(resumed.contains("edge-task"));
        assertTrue(resumed.contains("Completed tools: edit"));
        assertFalse(resumed.contains("private details"));
        assertTrue(resumed.contains("?? untracked.txt"));
        assertTrue(resumed.contains("git diff --stat HEAD"));
        assertTrue(resumed.contains("tracked.txt |"));
    }

    @Test public void resumesFromDurableCheckpointSummaryAfterClaimRecreation() throws Exception {
        Path hub = temp.newFolder("remote-hub").toPath();
        Path edge = temp.getRoot().toPath();
        LeaseClaimRequest request = LeaseClaimRequest.builder().workerId("edge-worker:edge").nodeId("edge").build();
        String taskId;
        String executionId;
        long token;
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(hub, () -> "hub", () -> "agent", null)) {
            HarnessCommandGateway gw = cp.getGateway();
            taskId = gw.createTask(HarnessTaskSpec.builder().scopeKey(cp.getScopeKey())
                    .title("Resume").goal("Finish work").build()).getTaskId();
            executionId = gw.createExecution(HarnessExecutionSpec.builder().scopeKey(cp.getScopeKey()).taskId(taskId)
                    .targetNodeId("edge").inputSummary("finish").build()).getExecutionId();
            request.setScopeKey(cp.getScopeKey());
            ExecutionRecord initial = gw.claimNextExecution(request);
            assertNotNull(initial);
            token = initial.getFencingToken();
            binding.put("executionId", executionId);
            binding.put("nodeId", "edge");
            new WorktreeBindingStore(edge).putBinding(taskId, binding);
            gw.recordCheckpoint(executionId, "first summary", null);
        }
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(hub, () -> "hub", () -> "agent", null)) {
            HarnessCommandGateway gw = cp.getGateway();
            HarnessDispatchService dispatch = new HarnessDispatchService(gw);
            RecoverExecutionRequest recover = RecoverExecutionRequest.builder().executionId(executionId).force(true).build();
            dispatch.recoverExecution(recover, HarnessActor.system("test"));
            ExecutionRecord middle = gw.claimNextExecution(request);
            assertTrue(middle.getFencingToken() > token);
            assertTrue(middle.getInputSummary().contains("first summary"));
            assertEquals("finish", gw.getExecution(executionId).getInputSummary());
            Map<String, Object> state = new HashMap<>();
            state.put("private", "never-forward-this");
            CheckpointRecord saved = gw.recordCheckpoint(executionId, "saved model progress", state);
            dispatch.recoverExecution(recover, HarnessActor.system("test"));
            ExecutionRecord fresh = HarnessJson.fromJson(HarnessJson.toJson(gw.claimNextExecution(request)), ExecutionRecord.class);
            assertEquals(saved.getCheckpointId(), fresh.getCheckpointId());
            assertTrue(fresh.getFencingToken() > middle.getFencingToken());
            WorktreeBindingStore reopened = new WorktreeBindingStore(edge);
            EdgeWorkspaceGitSupport.WorktreeResult original = FleetEdgeExecutionSupport.resumeWorktree(
                    edge, fresh, reopened.getBinding(taskId));
            FleetEdgeWorkerRunner.ExecutionContext next = new FleetEdgeWorkerRunner.ExecutionContext(fresh);
            next.recordLeaseHeartbeat(System.currentTimeMillis(), System.currentTimeMillis() + 60000);
            next.attachLeaseVerifier(c -> gw.heartbeatLease(executionId, fresh.getLeaseId(), fresh.getFencingToken(),
                    fresh.getWorkerId(), 60000L).getExpiresAtEpochMs());
            String resumed = next.checkpoints.run(fresh.getInputSummary(), fresh, next, original,
                    () -> false, () -> reopened.getBinding(taskId), input -> { calls++; return input; });
            assertEquals(1, calls);
            assertTrue(resumed.startsWith("finish"));
            assertTrue(resumed.contains(saved.getCheckpointId()));
            assertTrue(resumed.contains("saved model progress"));
            assertFalse(resumed.contains("first summary"));
            assertFalse(resumed.contains("never-forward-this"));
            assertTrue(resumed.contains("?? untracked.txt"));
            assertTrue(resumed.contains("tracked.txt |"));
        }
    }

    @Test public void readyOutcomeProjectsOnlyTheBoundSummaryOntoTheNextEdgeClaim() throws Exception {
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(
                temp.newFolder("ready-hub").toPath(), () -> "hub", () -> "agent", null)) {
            HarnessCommandGateway gw = cp.getGateway();
            String taskId = gw.createTask(HarnessTaskSpec.builder().scopeKey(cp.getScopeKey())
                    .title("Slice").goal("Complete the next slice").build()).getTaskId();
            String id = gw.createExecution(HarnessExecutionSpec.builder().scopeKey(cp.getScopeKey()).taskId(taskId)
                    .targetNodeId("edge").inputSummary("continue").build()).getExecutionId();
            LeaseClaimRequest request = LeaseClaimRequest.builder().scopeKey(cp.getScopeKey())
                    .workerId("edge-worker:edge").nodeId("edge").build();
            ExecutionRecord first = gw.claimNextExecution(request);
            assertEquals("continue", first.getInputSummary());
            Map<String, Object> state = new HashMap<>();
            state.put("internal", "private state");
            ExecutionRecord ready = gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(id).leaseId(first.getLeaseId()).fencingToken(first.getFencingToken())
                    .status(ExecutionStatus.READY).checkpointSummary("slice completed").checkpointState(state).build());
            assertNotNull(ready.getCheckpointId());
            ExecutionRecord fresh = gw.claimNextExecution(request);
            assertEquals(ready.getCheckpointId(), fresh.getCheckpointId());
            assertEquals("continue", gw.getExecution(id).getInputSummary());
            assertFalse(fresh.getInputSummary().contains("private state"));
            FleetEdgeWorkerRunner.ExecutionContext next = new FleetEdgeWorkerRunner.ExecutionContext(fresh);
            next.recordLeaseHeartbeat(System.currentTimeMillis(), System.currentTimeMillis() + 60000);
            next.attachLeaseVerifier(c -> gw.heartbeatLease(id, fresh.getLeaseId(), fresh.getFencingToken(),
                    fresh.getWorkerId(), 60000L).getExpiresAtEpochMs());
            String input = next.checkpoints.run(fresh.getInputSummary(), fresh, next, tree, () -> false,
                    () -> binding, prompt -> { calls++; return prompt; });
            assertEquals(1, calls);
            assertTrue(input.contains("slice completed"));
            assertTrue(input.contains("?? untracked.txt"));
        }
    }

    @Test public void rejectedReclaimsNeverInvokeTheModel() throws Exception {
        ExecutionRecord fresh = exec.toBuilder().checkpointId("saved").inputSummary("finish").build();
        assertBlocked(fresh, c -> Long.MAX_VALUE);
        fresh.setInputSummary("finish\n\nHub checkpoint for exec: wrong\nsaved progress");
        assertBlocked(fresh, c -> Long.MAX_VALUE);
        fresh.setInputSummary("finish\n\nHub checkpoint for exec: saved\nsaved progress");
        assertBlocked(fresh, c -> { c.cancel(false, "cancelled"); return Long.MAX_VALUE; });
        assertBlocked(fresh, c -> { throw new IOException("EPOCH_FENCED"); });
        assertBlocked(fresh, c -> 0L);
        Path root = temp.getRoot().toPath();
        binding.put("nodeId", "reassigned");
        assertThrows(IllegalStateException.class, () -> FleetEdgeExecutionSupport.resumeWorktree(root, fresh, binding));
        binding.remove("nodeId");
        binding.put("path", root.resolve(".worktrees/missing").toString());
        assertThrows(IllegalStateException.class, () -> FleetEdgeExecutionSupport.resumeWorktree(root, fresh, binding));
        assertFalse(Files.exists(root.resolve(".worktrees/missing")));
    }

    @Test public void interruptedReclaimDoesNotStartASecondAttempt() {
        ExecutionRecord fresh = exec.toBuilder().checkpointId("saved")
                .inputSummary("finish\n\nHub checkpoint for exec: saved\nsaved progress").build();
        FleetEdgeWorkerRunner.ExecutionContext next = new FleetEdgeWorkerRunner.ExecutionContext(fresh);
        next.recordLeaseHeartbeat(System.currentTimeMillis(), System.currentTimeMillis() + 60000);
        next.attachLeaseVerifier(c -> { probes++; return Long.MAX_VALUE; });
        assertSame(reset, assertThrows(IOException.class, () -> next.checkpoints.run(fresh.getInputSummary(), fresh,
                next, tree, () -> false, () -> binding, input -> { calls++; throw reset; })));
        assertEquals(1, probes);
        assertEquals(1, calls);
    }

    private void assertBlocked(ExecutionRecord fresh, FleetEdgeWorkerRunner.ExecutionContext.LeaseVerifier verifier) {
        FleetEdgeWorkerRunner.ExecutionContext next = new FleetEdgeWorkerRunner.ExecutionContext(fresh);
        next.recordLeaseHeartbeat(System.currentTimeMillis(), System.currentTimeMillis() + 60000);
        next.attachLeaseVerifier(verifier);
        assertThrows(Exception.class, () -> next.checkpoints.run("finish", fresh, next, tree, () -> false,
                () -> binding, input -> { calls++; return input; }));
        assertEquals(0, calls);
    }

    @Test public void recognizesAcpStdoutClosureAsTransportInterruption() throws Exception {
        tool("exec", "completed");
        String resumed = attempt(new IOException("ACP process closed stdout before responding to request #7"), false);
        assertEquals(2, calls);
        assertTrue(resumed.contains("Checkpoint"));
    }

    @Test public void secondFailureEscapesWithoutAnotherHeartbeat() {
        tool("exec", "completed");
        assertSame(reset, assertThrows(IOException.class, () -> attempt(reset, true)));
        assertEquals(2, calls);
        assertEquals(1, probes);
    }

    @Test public void rejectsMissingStaleAndIncompleteCheckpointsOrOrdinaryFailure() {
        stopped(reset);
        tool("another", "completed");
        tool("exec", "running");
        stopped(reset);
        tool("exec", "completed");
        stopped(new IOException("ACP RPC error: permission denied"));
        assertEquals(0, probes);
    }

    @Test public void cancellationDuringLeaseProbeAndFencingStopResume() {
        tool("exec", "completed");
        ctx.attachLeaseVerifier(c -> { c.cancel(false, "cancel"); return System.currentTimeMillis() + 60000; });
        stopped(reset);
        assertTrue(ctx.isCancelled());
    }

    @Test public void expiredOrReassignedLeaseCannotResume() {
        tool("exec", "completed");
        exec.setAssignedNodeId("other");
        stopped(reset);
        exec.setAssignedNodeId("edge");
        ctx.recordLeaseHeartbeat(1, 2);
        stopped(reset);
        assertEquals(0, probes);
    }

    @Test public void hubRejectionFencesBeforeInvocation() {
        tool("exec", "completed");
        ctx.attachLeaseVerifier(c -> { throw new IOException("EPOCH_FENCED"); });
        stopped(reset);
        assertTrue(ctx.isFenced());
    }

    @Test public void changedWorktreeOrBranchCannotResume() {
        tool("exec", "completed");
        binding.put("path", "another");
        stopped(reset);
        binding.put("path", tree.path.toString());
        git("checkout", "-b", "new-assignment");
        stopped(reset);
        assertEquals(0, probes);
    }
}
