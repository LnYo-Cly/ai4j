package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.harness.CheckpointRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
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
        Path path = temp.newFolder().toPath();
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
        ctx.checkpoints.attachCheckpoint(CheckpointRecord.builder().executionId("exec").taskId("task")
                .checkpointId("checkpoint_saved").summary("Model summary survives the interrupted claim")
                .createdAtEpochMs(System.currentTimeMillis()).build());
        String resumed = attempt(reset, false);
        assertEquals(2, calls);
        assertTrue(resumed.contains("checkpoint_saved"));
        assertTrue(resumed.contains("Model summary survives the interrupted claim"));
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
