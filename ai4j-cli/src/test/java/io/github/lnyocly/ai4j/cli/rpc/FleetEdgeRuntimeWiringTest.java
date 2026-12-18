package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.agent.interceptor.ToolCallDecision;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.coding.process.CodingProcessEnvironment;
import io.github.lnyocly.ai4j.coding.shell.ShellCommandSupport;
import io.github.lnyocly.ai4j.coding.shell.ShellProfile;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * Focused regression tests for Fleet Edge runtime wiring:
 * built-in SDK shell port-env propagation, Hub agent.json package consumption,
 * high-risk built-in tool escalation with createWait=false, ACP steer rejection,
 * atomic ConcurrentLinkedQueue steer draining, and remote pre-write lease fencing.
 */
public class FleetEdgeRuntimeWiringTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void builtInSdkShellInheritsEdgePortBaseAndCleansUpAfterEnd() {
        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("AI4J_EXEC_PORT_BASE", "44100");
        env.put("AI4J_EXEC_WORKTREE_DIR", "/tmp/wt-test");
        Map<String, String> prev = EdgeExecutionEnvironment.begin(env);
        try {
            assertEquals("44100", CodingProcessEnvironment.current().get("AI4J_EXEC_PORT_BASE"));
            ProcessBuilder pb = new ProcessBuilder("echo", "ok");
            ShellCommandSupport.applyHardenedEnvironment(pb, ShellCommandSupport.resolveProfile(null));
            assertEquals("44100", pb.environment().get("AI4J_EXEC_PORT_BASE"));
            assertEquals("/tmp/wt-test", pb.environment().get("AI4J_EXEC_WORKTREE_DIR"));
        } finally {
            EdgeExecutionEnvironment.end(prev);
        }
        assertNull(CodingProcessEnvironment.current().get("AI4J_EXEC_PORT_BASE"));
    }

    @Test
    public void hubDispatchedAgentPackageSelectsAcpRuntimeOverDefaultSdk() throws Exception {
        Path ws = tmp.newFolder("hub-agent-ws").toPath();
        ExecutionRecord exec = ExecutionRecord.builder()
                .executionId("exec-hub-pkg")
                .taskId("task-hub-pkg")
                .agentId("claude-coder")
                .executionKind("TASK")
                .build();
        EdgeAgentIdentityPackage.AgentDispatchPlan plan = EdgeAgentIdentityPackage.resolve(exec, ws,
                new EdgeAgentIdentityPackage.AgentPackageLookup() {
                    @Override
                    public Map<String, Object> lookup(String agentId) {
                        Map<String, Object> meta = new LinkedHashMap<String, Object>();
                        meta.put("runtimeKind", "acp");
                        meta.put("acpCommand", "claude");
                        meta.put("acpArgs", Collections.singletonList("--acp"));
                        Map<String, Object> active = new LinkedHashMap<String, Object>();
                        active.put("name", agentId);
                        active.put("model", "deepseek-v4.1-flash");
                        active.put("systemPrompt", "Hub system prompt");
                        active.put("metadata", meta);
                        Map<String, Object> envelope = new LinkedHashMap<String, Object>();
                        envelope.put("name", agentId);
                        envelope.put("active", active);
                        return envelope;
                    }
                });
        assertTrue(plan.isAcp());
        assertEquals("hub", plan.identitySource);
        assertEquals("claude", plan.acpCommand);
        assertEquals("deepseek-v4.1-flash", plan.model);
        assertEquals("Hub system prompt", plan.systemPrompt);
    }

    @Test
    public void builtInHighRiskBashAndOutsideWorkspaceWriteRaiseEscalationWithCreateWaitFalse() throws Exception {
        Path ws = tmp.newFolder("edge-hooks-ws").toPath();
        final AtomicReference<Map<String, Object>> capturedPayload = new AtomicReference<Map<String, Object>>();
        ExecutionRecord exec = ExecutionRecord.builder()
                .executionId("exec-esc-1")
                .taskId("task-esc-1")
                .scopeKey("proj/main")
                .leaseId("lease-1")
                .fencingToken(3L)
                .build();
        FleetEdgeWorkerRunner.ExecutionContext ctx = new FleetEdgeWorkerRunner.ExecutionContext(exec);
        ctx.recordLeaseHeartbeat(System.currentTimeMillis(), System.currentTimeMillis() + 60_000L);
        FleetEdgeWorkerRunner.EdgeCenterClient stub = new StubEdgeClient() {
            @Override
            public String raiseEscalation(String nodeId, String idempotencyKey, Map<String, Object> payload, int protocolVersion) {
                capturedPayload.set(new LinkedHashMap<String, Object>(payload));
                return "esc-hub-99";
            }
        };
        FleetEdgeControlChannel channel = new FleetEdgeControlChannel(stub, "node-1", 1, exec, ctx, System::currentTimeMillis);
        ctx.attachControlChannel(channel);
        EdgeAgentIdentityPackage.AgentDispatchPlan plan = EdgeAgentIdentityPackage.resolve(exec, ws);
        FleetEdgeRuntimeHooks.RuntimeState prev = FleetEdgeRuntimeHooks.begin(ctx, plan, null, "task-esc-1", "proj/main", ws);
        try {
            ToolCallDecision bashDecision = FleetEdgeRuntimeHooks.beforeToolCall(
                    AgentToolCall.builder().name("bash").arguments("{\"command\":\"git push --force origin main\"}").build(), null);
            assertNotNull(bashDecision);
            assertEquals(ToolCallDecision.Type.BLOCK, bashDecision.getType());
            assertTrue(bashDecision.getReason().contains("esc-hub-99"));
            assertNotNull(capturedPayload.get());
            assertEquals(Boolean.FALSE, capturedPayload.get().get("createWait"));

            capturedPayload.set(null);
            ToolCallDecision escapeWrite = FleetEdgeRuntimeHooks.beforeToolCall(
                    AgentToolCall.builder().name("write").arguments("{\"path\":\"../outside-secret.txt\"}").build(), null);
            assertNotNull(escapeWrite);
            assertEquals(ToolCallDecision.Type.BLOCK, escapeWrite.getType());
            assertNotNull(capturedPayload.get());
            assertEquals(Boolean.FALSE, capturedPayload.get().get("createWait"));
        } finally {
            FleetEdgeRuntimeHooks.end(prev);
        }
    }

    @Test
    public void acpSteerIsRejectedNotAppliedAndQueueDrainsAtomically() {
        final List<String> ackStatuses = new ArrayList<String>();
        final List<String> ackReasons = new ArrayList<String>();
        ExecutionRecord exec = ExecutionRecord.builder()
                .executionId("exec-acp-1")
                .taskId("task-acp-1")
                .leaseId("lease-acp")
                .fencingToken(2L)
                .build();
        FleetEdgeWorkerRunner.ExecutionContext ctx = new FleetEdgeWorkerRunner.ExecutionContext(exec);
        ctx.setRuntimeMode("acp");
        FleetEdgeWorkerRunner.EdgeCenterClient stub = new StubEdgeClient() {
            @Override
            public void acknowledgeControl(String nodeId, String directiveId, String kind, String status, String reason,
                                           int step, String executionId, String idempotencyKey, int protocolVersion) {
                ackStatuses.add(status);
                ackReasons.add(reason);
            }
        };
        FleetEdgeControlChannel channel = new FleetEdgeControlChannel(stub, "node-1", 1, exec, ctx, System::currentTimeMillis);
        Map<String, Object> steer = new LinkedHashMap<String, Object>();
        steer.put("steerId", "steer-acp-1");
        steer.put("instructions", "Switch approach");
        channel.processDirectives(Collections.<String, Object>singletonMap("pendingSteers", Collections.singletonList(steer)));
        assertEquals(Collections.singletonList("REJECTED"), ackStatuses);
        assertEquals(Collections.singletonList("ACP_MID_TURN_STEER_UNSUPPORTED"), ackReasons);
        assertEquals(0, ctx.pendingSteerCount());

        ctx.setRuntimeMode("sdk");
        for (int i = 0; i < 50; i++) {
            ctx.enqueueSteer("step-" + i);
        }
        List<String> drained = ctx.drainPendingSteers();
        assertEquals(50, drained.size());
        assertEquals(0, ctx.pendingSteerCount());
    }

    @Test
    public void remotePreWriteLeaseGuardProbesSynchronouslyAndWritesFencedMarker() throws Exception {
        Path ws = tmp.newFolder("edge-lease-ws").toPath();
        Files.createDirectories(ws.resolve(".git"));
        ExecutionRecord exec = ExecutionRecord.builder()
                .executionId("exec-lease-1")
                .taskId("task-lease-1")
                .leaseId("lease-remote")
                .fencingToken(5L)
                .build();
        FleetEdgeWorkerRunner.ExecutionContext ctx = new FleetEdgeWorkerRunner.ExecutionContext(exec);
        // Simulate a stale heartbeat (> 2000ms ago) whose synchronous verification encounters EPOCH_FENCED
        ctx.recordLeaseHeartbeat(System.currentTimeMillis() - 10_000L, System.currentTimeMillis() + 30_000L);
        final AtomicInteger probeCalls = new AtomicInteger(0);
        ctx.attachLeaseVerifier(new FleetEdgeWorkerRunner.ExecutionContext.LeaseVerifier() {
            @Override
            public long verifyLease(FleetEdgeWorkerRunner.ExecutionContext context) {
                probeCalls.incrementAndGet();
                throw new IllegalStateException("HTTP 409 EPOCH_FENCED: lease taken over");
            }
        });
        EdgeAgentIdentityPackage.AgentDispatchPlan plan = EdgeAgentIdentityPackage.resolve(exec, ws);
        FleetEdgeRuntimeHooks.RuntimeState prev = FleetEdgeRuntimeHooks.begin(ctx, plan, null, "task-lease-1", "proj/main", ws);
        try {
            ToolCallDecision writeDecision = FleetEdgeRuntimeHooks.beforeToolCall(
                    AgentToolCall.builder().name("write").arguments("{\"path\":\"README.md\"}").build(), null);
            assertNotNull(writeDecision);
            assertEquals(ToolCallDecision.Type.BLOCK, writeDecision.getType());
            assertTrue(writeDecision.getReason().contains("EPOCH_FENCED"));
            assertEquals(1, probeCalls.get());
            assertTrue(ctx.isFenced());
            assertTrue(EdgeFencingConflictSupport.hasFencedWorktreeMarker(ws));
        } finally {
            FleetEdgeRuntimeHooks.end(prev);
        }
    }

    @Test
    public void outcomeMetadataWithoutRawDiffPassesZeroCredentialGuard() {
        Map<String, Object> gitDelivery = new LinkedHashMap<String, Object>();
        gitDelivery.put("branch", "edge/task-1");
        gitDelivery.put("prUrl", "https://github.com/org/repo/pull/99");
        Map<String, Object> diffSummary = new LinkedHashMap<String, Object>();
        diffSummary.put("truncated", Boolean.FALSE);
        diffSummary.put("originalLines", Integer.valueOf(12));
        gitDelivery.put("diffSummary", diffSummary);
        Map<String, Object> state = new LinkedHashMap<String, Object>();
        state.put("gitDelivery", gitDelivery);
        HarnessExecutionOutcome outcome = HarnessExecutionOutcome.builder()
                .executionId("exec-n4")
                .leaseId("lease-n4")
                .fencingToken(1L)
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("Delivered draft PR cleanly.")
                .checkpointSummary("Done")
                .checkpointState(state)
                .build();
        HarnessExecutionOutcome guarded = FleetEdgeOutcomeGuard.guardOutcome(outcome);
        assertEquals(ExecutionStatus.SUCCEEDED, guarded.getStatus());
    }

    private static class StubEdgeClient implements FleetEdgeWorkerRunner.EdgeCenterClient {
        @Override public boolean ensureReady() { return true; }
        @Override public List<ExecutionRecord> claimExecutions(String n, String w, List<String> t, int m, long l, int p) { return Collections.emptyList(); }
        @Override public void heartbeat(String n, String e, String l, long f, long d, int p) { }
        @Override public void reportOutcome(String n, String k, HarnessExecutionOutcome o, int p) { }
        @Override public void close() { }
    }
}
