package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.interceptor.ToolCallDecision;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Edge-side zero-credential pre-upload guard, private-memory isolation, agent.json identity
 * package resolution, read-only reviewer whitelist and EPOCH_FENCED pre-edit interception tests.
 */
public class FleetEdgeSecurityGuardTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void plaintextSecretsAreBlockedBeforeLeavingEdge() {
        String skKey = "sk-" + "proj-" + "abcdef123456";
        String ghPat = "ghp_" + "abcdefghijkl1234567890";
        Map<String, Object> keyField = new LinkedHashMap<String, Object>();
        keyField.put("apiKey", "value");
        assertViolation(keyField);
        assertViolation(Collections.<String, Object>singletonMap("message", "model returned " + skKey));
        assertViolation(Collections.<String, Object>singletonMap("output", "token=" + ghPat));
        assertViolation(Collections.<String, Object>singletonMap("pem", "-----BEGIN " + "OPENSSH PRIVATE KEY-----"));
        assertViolation(Collections.<String, Object>singletonMap("url", "https://user:pass@github.com/org/repo.git"));
    }

    @Test
    public void privateMemoryRecordsAreSanitizedBeforeRemoteUpload() {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> memories = new ArrayList<Map<String, Object>>();
        Map<String, Object> priv = new LinkedHashMap<String, Object>();
        priv.put("text", "private note");
        priv.put("private", Boolean.TRUE);
        memories.add(priv);
        Map<String, Object> scoped = new LinkedHashMap<String, Object>();
        scoped.put("text", "personal scope");
        scoped.put("scopeKey", "private:me");
        memories.add(scoped);
        Map<String, Object> shared = new LinkedHashMap<String, Object>();
        shared.put("text", "shared fact");
        memories.add(shared);
        payload.put("memories", memories);
        payload.put("privateMemory", Collections.singletonMap("text", "never upload"));
        Map<String, Object> safe = EdgeZeroCredentialGuard.sanitizeForUpload(payload);
        Assert.assertFalse(safe.containsKey("privateMemory"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> filtered = (List<Map<String, Object>>) safe.get("memories");
        Assert.assertEquals(1, filtered.size());
        Assert.assertEquals("shared fact", filtered.get(0).get("text"));
    }

    @Test
    public void outcomeGuardBlocksCredentialMaterialAndMarksFailedOutcome() {
        Map<String, Object> state = new LinkedHashMap<String, Object>();
        state.put("executedOnNodeId", "edge-1");
        state.put("apiKey", "should-never-leave");
        HarnessExecutionOutcome outcome = HarnessExecutionOutcome.builder()
                .executionId("exec-sec-1")
                .leaseId("lease-1")
                .fencingToken(3L)
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("ok")
                .checkpointState(state)
                .build();
        HarnessExecutionOutcome guarded = FleetEdgeOutcomeGuard.guardOutcome(outcome);
        Assert.assertEquals(ExecutionStatus.FAILED, guarded.getStatus());
        Assert.assertTrue(guarded.getError().startsWith(FleetEdgeOutcomeGuard.BLOCKED_ERROR_PREFIX));
        Assert.assertEquals("edge-1", guarded.getCheckpointState().get("executedOnNodeId"));
        Assert.assertEquals(Boolean.TRUE, guarded.getCheckpointState().get("blockedUpload"));
        Assert.assertFalse(guarded.getCheckpointState().containsKey("apiKey"));
    }

    @Test
    public void outboxDeliveryDropsSecretEventPayloadBeforeNetworkCall() throws Exception {
        Path stateDir = tmp.newFolder("outbox-secret-state").toPath();
        final AtomicInteger progressCalls = new AtomicInteger(0);
        FleetEdgeWorkerRunner.EdgeCenterClient client = new FleetEdgeWorkerRunner.EdgeCenterClient() {
            @Override public boolean ensureReady() { return true; }
            @Override public List<ExecutionRecord> claimExecutions(String n, String w, List<String> t, int m, long l, int p) { return Collections.emptyList(); }
            @Override public void heartbeat(String n, String e, String l, long f, long d, int p) { }
            @Override public void reportOutcome(String n, String k, HarnessExecutionOutcome o, int p) { }
            @Override public void reportProgressOrEvidence(String n, String k, String e, long l, String s, String kind, Map<String, Object> payload, int p) { progressCalls.incrementAndGet(); }
            @Override public void close() { }
        };
        try (FleetEdgeWorkerRunner runner = new FleetEdgeWorkerRunner(
                "http://center.test", "edge-outbox-node", "Edge Outbox", Collections.<String>emptyList(),
                1000L, 60_000L, 1000L, 1, stateDir, 10L, 100L, client,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord execution,
                                                                          FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                    }
                }, System::currentTimeMillis)) {
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("message", "leak sk-" + "proj-" + "abcdef123456");
            runner.getOutbox().enqueueProgressOrEvidence("edge-outbox-node", "exec-sec", 5L,
                    "evt-secret-1", EdgeOutcomeOutbox.KIND_PROGRESS, payload, System.currentTimeMillis());
            runner.flushOutboxOnce();
            Assert.assertEquals("blocked payload must never be sent", 0, progressCalls.get());
            Assert.assertTrue(runner.getOutbox().listPending().isEmpty());
            Assert.assertNotNull(runner.lastError);
            Assert.assertTrue(runner.lastError.contains(EdgeZeroCredentialGuard.ERROR_CODE));
        }
    }

    @Test
    public void agentJsonIdentityPackageSelectsAcpOrSdkAndForcesReviewerReadOnly() throws Exception {
        Path ws = tmp.newFolder("identity-workspace").toPath();
        Path reviewerDir = Files.createDirectories(ws.resolve(".harness").resolve("agents").resolve("reviewer-bot"));
        Files.write(reviewerDir.resolve("agent.json"), ("{"
                + "\"schema\":\"agent-package/v1\","
                + "\"name\":\"reviewer-bot\","
                + "\"role\":\"independent-reviewer\","
                + "\"allowedTools\":[\"read\",\"write\",\"edit\",\"bash\"],"
                + "\"metadata\":{\"runtimeType\":\"sdk\"}"
                + "}").getBytes(StandardCharsets.UTF_8));
        Path acpDir = Files.createDirectories(ws.resolve(".harness").resolve("agents").resolve("acp-worker"));
        Files.write(acpDir.resolve("agent.json"), ("{"
                + "\"schema\":\"agent-package/v1\","
                + "\"name\":\"acp-worker\","
                + "\"role\":\"worker\","
                + "\"metadata\":{\"runtimeType\":\"acp\",\"acpCommand\":\"claude\",\"acpArgs\":[\"--acp\"]}"
                + "}").getBytes(StandardCharsets.UTF_8));

        ExecutionRecord reviewExec = ExecutionRecord.builder()
                .executionId("exec-review-1").taskId("task-review-1")
                .agentId("reviewer-bot").executionKind(ExecutionRecord.KIND_REVIEW).build();
        EdgeAgentIdentityPackage.AgentDispatchPlan reviewPlan = EdgeAgentIdentityPackage.resolve(reviewExec, ws);
        Assert.assertTrue(reviewPlan.readOnly);
        Assert.assertTrue(reviewPlan.manifestFound);
        Assert.assertTrue(reviewPlan.isToolAllowed("read"));
        Assert.assertFalse(reviewPlan.isToolAllowed("write"));
        Assert.assertFalse(reviewPlan.isToolAllowed("edit"));
        Assert.assertFalse(reviewPlan.isToolAllowed("bash"));
        Assert.assertEquals(Collections.singletonList("read"), new ArrayList<String>(reviewPlan.allowedTools));

        ExecutionRecord acpExec = ExecutionRecord.builder()
                .executionId("exec-acp-1").taskId("task-acp-1").agentId("acp-worker").build();
        EdgeAgentIdentityPackage.AgentDispatchPlan acpPlan = EdgeAgentIdentityPackage.resolve(acpExec, ws);
        Assert.assertTrue(acpPlan.isAcp());
        Assert.assertFalse(acpPlan.readOnly);
        Assert.assertEquals("claude", acpPlan.acpCommand);
        Assert.assertEquals(Collections.singletonList("--acp"), acpPlan.acpArgs);
        Assert.assertTrue(acpPlan.isToolAllowed("edit"));

        // Read-only reviewer tool call is blocked by the fleet pre-edit interceptor
        FleetEdgeRuntimeHooks.RuntimeState previous = FleetEdgeRuntimeHooks.begin(null, reviewPlan, null, "task-review-1", "project:p1");
        try {
            ToolCallDecision writeDecision = FleetEdgeRuntimeHooks.beforeToolCall(
                    new AgentToolCall("write", "{\"path\":\"a.txt\",\"content\":\"x\"}", "c1", "function"), null);
            Assert.assertNotNull(writeDecision);
            Assert.assertEquals(ToolCallDecision.Type.BLOCK, writeDecision.getType());
            Assert.assertTrue(writeDecision.getReason().contains("HARNESS_TOOL_NOT_ALLOWED"));
            ToolCallDecision readDecision = FleetEdgeRuntimeHooks.beforeToolCall(
                    new AgentToolCall("read", "{\"path\":\"a.txt\"}", "c2", "function"), null);
            Assert.assertNotNull(readDecision);
            Assert.assertEquals(ToolCallDecision.Type.ALLOW, readDecision.getType());
        } finally {
            FleetEdgeRuntimeHooks.end(previous);
        }
    }

    @Test
    public void epochFencedBlocksMutatingToolBeforeAnyWrite() {
        ExecutionRecord exec = ExecutionRecord.builder()
                .executionId("exec-fence-1").taskId("task-fence-1").agentId("worker-a").build();
        FleetEdgeWorkerRunner.ExecutionContext context = new FleetEdgeWorkerRunner.ExecutionContext(exec);
        context.cancel(true, "EPOCH_FENCED: lease superseded by newer epoch");
        Assert.assertTrue(context.isFenced());

        EdgeAgentIdentityPackage.AgentDispatchPlan plan = EdgeAgentIdentityPackage.resolve(exec, null);
        FleetEdgeRuntimeHooks.RuntimeState previous = FleetEdgeRuntimeHooks.begin(context, plan, null, "task-fence-1", null);
        try {
            ToolCallDecision decision = FleetEdgeRuntimeHooks.beforeToolCall(
                    new AgentToolCall("write", "{\"path\":\"Main.java\",\"content\":\"bad\"}", "c1", "function"), null);
            Assert.assertNotNull(decision);
            Assert.assertEquals(ToolCallDecision.Type.BLOCK, decision.getType());
            Assert.assertTrue(decision.getReason().contains("EPOCH_FENCED"));
            Assert.assertTrue(decision.getReason().contains("local workspace preserved"));
        } finally {
            FleetEdgeRuntimeHooks.end(previous);
        }
    }

    private static void assertViolation(Map<String, Object> payload) {
        try {
            EdgeZeroCredentialGuard.validatePayload(payload);
            Assert.fail("credential payload must be blocked: " + payload);
        } catch (EdgeZeroCredentialGuard.CredentialViolationException ex) {
            Assert.assertEquals(EdgeZeroCredentialGuard.ERROR_CODE, ex.getErrorCode());
        }
    }
}
