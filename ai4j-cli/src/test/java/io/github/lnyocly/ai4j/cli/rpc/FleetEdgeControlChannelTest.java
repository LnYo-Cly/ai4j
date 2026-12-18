package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.agent.interceptor.ToolCallDecision;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Downlink control channel tests: priority cancel, steer consumption, deterministic idempotent ACK
 * receipts, runtime progress/evidence reporting, and unattended ask_user / high-risk escalation bridge.
 */
public class FleetEdgeControlChannelTest {

    @Test
    public void steerAndCancelApplyAndReturnIdempotentAckReceipts() {
        RecordingClient client = new RecordingClient();
        ExecutionRecord exec = ExecutionRecord.builder()
                .executionId("exec-ctrl-1")
                .taskId("task-ctrl-1")
                .scopeKey("project:proj-ctrl")
                .leaseId("lease-1")
                .fencingToken(9L)
                .build();
        FleetEdgeWorkerRunner.ExecutionContext ctx = new FleetEdgeWorkerRunner.ExecutionContext(exec);
        FleetEdgeControlChannel channel = new FleetEdgeControlChannel(client, "edge-node-1", 1, exec, ctx, System::currentTimeMillis);
        ctx.attachControlChannel(channel);

        Map<String, Object> heartbeat = new LinkedHashMap<String, Object>();
        Map<String, Object> steer = new LinkedHashMap<String, Object>();
        steer.put("steerId", "steer-1");
        steer.put("executionId", "exec-ctrl-1");
        steer.put("instructions", "please add regression tests");
        heartbeat.put("pendingSteers", Collections.singletonList(steer));
        Map<String, Object> steerResult = channel.processHeartbeatResponse(heartbeat);
        Assert.assertEquals(Integer.valueOf(1), steerResult.get("processed"));
        Assert.assertEquals(1, ctx.pendingSteerCount());
        Assert.assertEquals(Collections.singletonList("please add regression tests"), ctx.drainPendingSteers());
        Assert.assertEquals(1, client.acks.size());
        AckRecord firstAck = client.acks.get(0);
        Assert.assertEquals("STEER", firstAck.kind);
        Assert.assertEquals("APPLIED", firstAck.status);
        Assert.assertEquals("steer-1", firstAck.directiveId);
        Assert.assertEquals("edge:ack:steer:steer-1:APPLIED", firstAck.idempotencyKey);

        // Replaying the same directive must not re-apply or re-send the ACK
        channel.processHeartbeatResponse(heartbeat);
        Assert.assertEquals(1, client.acks.size());
        Assert.assertEquals(0, ctx.pendingSteerCount());

        Map<String, Object> cancelResponse = new LinkedHashMap<String, Object>();
        Map<String, Object> cancel = new LinkedHashMap<String, Object>();
        cancel.put("cancelId", "cancel-1");
        cancel.put("executionId", "exec-ctrl-1");
        cancel.put("reason", "owner cancelled");
        cancelResponse.put("cancellations", Collections.singletonList(cancel));
        channel.processHeartbeatResponse(cancelResponse);
        Assert.assertTrue(ctx.isCancelled());
        Assert.assertEquals("owner cancelled", ctx.getCancellationReason());
        Assert.assertEquals(2, client.acks.size());
        AckRecord cancelAck = client.acks.get(1);
        Assert.assertEquals("CANCEL", cancelAck.kind);
        Assert.assertEquals("APPLIED", cancelAck.status);
        Assert.assertEquals("edge:ack:cancel:cancel-1:APPLIED", cancelAck.idempotencyKey);

        // Replay cancel -> still two ACKs; new steer after cancel -> REJECTED receipt
        channel.processHeartbeatResponse(cancelResponse);
        Assert.assertEquals(2, client.acks.size());
        Map<String, Object> lateSteer = new LinkedHashMap<String, Object>();
        lateSteer.put("steerId", "steer-2");
        lateSteer.put("executionId", "exec-ctrl-1");
        lateSteer.put("instructions", "too late");
        Map<String, Object> lateResponse = new LinkedHashMap<String, Object>();
        lateResponse.put("pendingSteers", Collections.singletonList(lateSteer));
        channel.processHeartbeatResponse(lateResponse);
        Assert.assertEquals(3, client.acks.size());
        Assert.assertEquals("REJECTED", client.acks.get(2).status);
        Assert.assertEquals("steer-2", client.acks.get(2).directiveId);
        Assert.assertEquals(0, ctx.pendingSteerCount());
    }

    @Test
    public void evidenceReportUploadsStructuredDiffAndBlocksSecretsLocally() {
        RecordingClient client = new RecordingClient();
        ExecutionRecord exec = ExecutionRecord.builder()
                .executionId("exec-ev-1").taskId("task-ev-1").scopeKey("project:proj-ev")
                .leaseId("lease-ev").fencingToken(4L).build();
        FleetEdgeWorkerRunner.ExecutionContext ctx = new FleetEdgeWorkerRunner.ExecutionContext(exec);
        FleetEdgeControlChannel channel = new FleetEdgeControlChannel(client, "edge-node-1", 1, exec, ctx, System::currentTimeMillis);
        ctx.attachControlChannel(channel);

        Map<String, Object> diffEvidence = new LinkedHashMap<String, Object>();
        diffEvidence.put("branch", "harness/task-ev-1");
        diffEvidence.put("prUrl", "https://github.com/org/repo/pull/11");
        diffEvidence.put("truncated", Boolean.TRUE);
        Map<String, Object> diff = new LinkedHashMap<String, Object>();
        diff.put("patch", "diff --git a/A.java b/A.java\n+hello");
        diff.put("lineCount", Integer.valueOf(2));
        diff.put("maxLines", Integer.valueOf(2000));
        diff.put("maxBytes", Long.valueOf(2L * 1024L * 1024L));
        diffEvidence.put("diff", diff);
        Map<String, Object> result = channel.reportEvidence("edge-git-delivery:exec-ev-1", diffEvidence);
        Assert.assertEquals(Boolean.TRUE, result.get("reported"));
        Assert.assertEquals("edge-git-delivery:exec-ev-1", result.get("sourceEventId"));
        Assert.assertEquals(1, client.evidenceCalls.size());
        Assert.assertEquals(EdgeOutcomeOutbox.KIND_EVIDENCE, client.evidenceKinds.get(0));
        Assert.assertEquals("https://github.com/org/repo/pull/11", client.evidencePayloads.get(0).get("prUrl"));

        Map<String, Object> progressMeta = new LinkedHashMap<String, Object>();
        progressMeta.put("headCommitSha", "abc123");
        Map<String, Object> progressResult = channel.reportProgress("milestone", "delivered", progressMeta);
        Assert.assertEquals(Boolean.TRUE, progressResult.get("reported"));
        Assert.assertEquals(1, client.runtimeReports.size());
        Assert.assertEquals("milestone", client.runtimeKinds.get(0));

        Map<String, Object> secretPayload = new LinkedHashMap<String, Object>();
        secretPayload.put("message", "token=ghp_" + "abcdefghijkl1234567890");
        Map<String, Object> blocked = channel.reportEvidence("evt-secret", secretPayload);
        Assert.assertEquals(Boolean.FALSE, blocked.get("reported"));
        Assert.assertEquals(Boolean.TRUE, blocked.get("blocked"));
        Assert.assertEquals(EdgeZeroCredentialGuard.ERROR_CODE, blocked.get("errorCode"));
        Assert.assertEquals(1, client.evidenceCalls.size());
        Assert.assertTrue(channel.getLastError().contains(EdgeZeroCredentialGuard.ERROR_CODE));
    }

    @Test
    public void unattendedAskUserAndHighRiskApprovalBridgeToHubEscalation() {
        RecordingClient client = new RecordingClient();
        ExecutionRecord exec = ExecutionRecord.builder()
                .executionId("exec-ask-1").taskId("task-ask-1").scopeKey("project:proj-ask")
                .leaseId("lease-ask").fencingToken(2L).build();
        FleetEdgeWorkerRunner.ExecutionContext ctx = new FleetEdgeWorkerRunner.ExecutionContext(exec);
        FleetEdgeControlChannel channel = new FleetEdgeControlChannel(client, "edge-node-1", 1, exec, ctx, System::currentTimeMillis);
        ctx.attachControlChannel(channel);
        EdgeAgentIdentityPackage.AgentDispatchPlan plan = EdgeAgentIdentityPackage.resolve(exec, null);
        FleetEdgeRuntimeHooks.RuntimeState previous = FleetEdgeRuntimeHooks.begin(ctx, plan, null, "task-ask-1", exec.getScopeKey());
        try {
            AgentToolCall ask = new AgentToolCall("ask_user",
                    "{\"question\":\"Which database should I migrate to?\",\"options\":[\"postgres\",\"mysql\"]}",
                    "call-ask", "function");
            ToolCallDecision decision = FleetEdgeRuntimeHooks.beforeToolCall(ask, null);
            Assert.assertNotNull(decision);
            Assert.assertEquals(ToolCallDecision.Type.BLOCK, decision.getType());
            Assert.assertTrue(decision.getReason().contains("HARNESS_ESCALATION_RAISED"));
            Assert.assertTrue(decision.getReason().contains("esc-77"));
            Assert.assertNotNull(client.lastEscalationPayload);
            Assert.assertEquals("Which database should I migrate to?",
                    client.lastEscalationPayload.get("question"));
            Assert.assertEquals("proj-ask", client.lastEscalationPayload.get("projectId"));
            Assert.assertEquals("task-ask-1", client.lastEscalationPayload.get("taskId"));
            Assert.assertEquals(Arrays.asList("postgres", "mysql"), client.lastEscalationPayload.get("options"));

            AgentToolCall danger = new AgentToolCall("bash",
                    "{\"command\":\"rm -rf /\",\"requiresApproval\":true}", "call-danger", "function");
            ToolCallDecision dangerDecision = FleetEdgeRuntimeHooks.beforeToolCall(danger, null);
            Assert.assertNotNull(dangerDecision);
            Assert.assertEquals(ToolCallDecision.Type.BLOCK, dangerDecision.getType());
            Assert.assertTrue(dangerDecision.getReason().contains("high-risk tool"));
            Assert.assertTrue(String.valueOf(client.lastEscalationPayload.get("question")).contains("rm -rf /"));
            Assert.assertEquals("reject", client.lastEscalationPayload.get("recommend"));
        } finally {
            FleetEdgeRuntimeHooks.end(previous);
        }
    }

    private static final class AckRecord {
        final String kind, directiveId, status, reason, idempotencyKey;
        AckRecord(String kind, String directiveId, String status, String reason, String idempotencyKey) {
            this.kind = kind; this.directiveId = directiveId; this.status = status;
            this.reason = reason; this.idempotencyKey = idempotencyKey;
        }
    }

    static final class RecordingClient implements FleetEdgeWorkerRunner.EdgeCenterClient {
        final List<AckRecord> acks = new ArrayList<AckRecord>();
        final List<Map<String, Object>> runtimeReports = new ArrayList<Map<String, Object>>();
        final List<String> runtimeKinds = new ArrayList<String>();
        final List<Map<String, Object>> evidencePayloads = new ArrayList<Map<String, Object>>();
        final List<String> evidenceKinds = new ArrayList<String>();
        final List<String> evidenceCalls = new ArrayList<String>();
        Map<String, Object> lastEscalationPayload;
        final AtomicInteger escalationCalls = new AtomicInteger(0);

        @Override public boolean ensureReady() { return true; }
        @Override public List<ExecutionRecord> claimExecutions(String n, String w, List<String> t, int m, long l, int p) { return Collections.emptyList(); }
        @Override public void heartbeat(String n, String e, String l, long f, long d, int p) { }
        @Override public void reportOutcome(String n, String k, HarnessExecutionOutcome o, int p) { }
        @Override public Map<String, Object> heartbeatWithResponse(String n, String e, String l, long f, long d, int p) {
            return Collections.emptyMap();
        }
        @Override public void acknowledgeControl(String n, String directiveId, String kind, String status, String reason,
                                                 int step, String executionId, String idempotencyKey, int p) {
            acks.add(new AckRecord(kind, directiveId, status, reason, idempotencyKey));
        }
        @Override public Map<String, Object> reportRuntime(String n, String idempotencyKey, String e, long epoch,
                                                          String leaseId, String kind, String message,
                                                          Map<String, Object> metadata, int p) {
            runtimeKinds.add(kind);
            Map<String, Object> rec = new LinkedHashMap<String, Object>();
            if (metadata != null) rec.putAll(metadata);
            rec.put("message", message);
            runtimeReports.add(rec);
            return Collections.<String, Object>singletonMap("accepted", Boolean.TRUE);
        }
        @Override public void reportProgressOrEvidence(String n, String idempotencyKey, String e, long epoch,
                                                       String sourceEventId, String kind,
                                                       Map<String, Object> payload, int p) {
            evidenceCalls.add(sourceEventId);
            evidenceKinds.add(kind);
            evidencePayloads.add(payload == null ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(payload));
        }
        @Override public String raiseEscalation(String n, String idempotencyKey, Map<String, Object> payload, int p) {
            escalationCalls.incrementAndGet();
            lastEscalationPayload = payload == null ? null : new LinkedHashMap<String, Object>(payload);
            return "esc-77";
        }
        @Override public void close() { }
    }
}
