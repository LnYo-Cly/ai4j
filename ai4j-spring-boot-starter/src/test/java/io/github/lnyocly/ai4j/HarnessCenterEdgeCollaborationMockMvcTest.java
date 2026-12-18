package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MockMvc protocol contract tests for Hub downlink {@code steer}/{@code cancel} delivery,
 * anti-starvation priority cancel channel, idempotent ACK receipts, runtime {@code /edge/report},
 * server-clock relative liveness, and node capability heartbeat.
 */
public class HarnessCenterEdgeCollaborationMockMvcTest {

    private HarnessCollaborationTestFixture fixture;
    private String adminAToken;
    private String adminBToken;
    private String nodeToken;

    @Before
    public void setUp() throws Exception {
        fixture = new HarnessCollaborationTestFixture();
        adminAToken = fixture.registerUser("tenant-a", "alice", "user-alice", TenantRole.TENANT_ADMIN);
        adminBToken = fixture.registerUser("tenant-b", "carol", "user-carol", TenantRole.TENANT_ADMIN);
        nodeToken = fixture.issueActiveNodeToken("tenant-a", "edge-collab-1", "gpu", "java");
        fixture.createWorkAndTask("tenant-a", "work-collab-1", "task-collab-1", "repo/collab");
    }

    @After
    public void tearDown() throws Exception {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void cancelPreemptsSteerBacklogAndAckReceiptsAreIdempotent() throws Exception {
        fixture.createExecution("tenant-a", "exe-collab-1", "task-collab-1", "repo/collab");

        // Claim execution through the real Edge endpoint so node/lease/fencing are realistic.
        MvcResult claimRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workerTags\":[\"gpu\",\"java\"],\"leaseDurationMillis\":60000}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> claimBody = fixture.json(claimRes);
        Assert.assertEquals(Boolean.TRUE, claimBody.get("claimed"));
        Map<String, Object> claimedExec = (Map<String, Object>) claimBody.get("execution");
        String leaseId = String.valueOf(claimedExec.get("leaseId"));
        long fencingToken = ((Number) claimedExec.get("fencingToken")).longValue();

        // One steer via REST + 24 through the ledger command API to build a 25-deep PENDING backlog.
        long version;
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            version = fixture.gateway.getExecution("exe-collab-1").getVersion();
        }
        Map<String, Object> firstSteer = new LinkedHashMap<String, Object>();
        firstSteer.put("expectedTaskId", "task-collab-1");
        firstSteer.put("expectedVersion", Long.valueOf(version));
        firstSteer.put("instructions", "steer-0");
        fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions/exe-collab-1/steer")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-steer-0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(firstSteer)))
                .andExpect(MockMvcResultMatchers.status().isOk());
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            for (int i = 1; i < 25; i++) {
                ExecutionRecord current = fixture.gateway.getExecution("exe-collab-1");
                fixture.gateway.steer("exe-collab-1", "task-collab-1", current.getVersion(),
                        "steer-" + i, HarnessActor.owner("user-alice"));
            }
        }

        // Cancel via REST: PENDING directive on independent priority channel + idempotent replay.
        Map<String, Object> cancelReq = new LinkedHashMap<String, Object>();
        cancelReq.put("reason", "stop work now");
        MvcResult cancelRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions/exe-collab-1/cancel")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-cancel-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"stop work now\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> cancelBody = fixture.json(cancelRes);
        Assert.assertEquals(Boolean.FALSE, cancelBody.get("idempotentReplay"));
        Assert.assertEquals(Boolean.FALSE, cancelBody.get("direct"));
        Map<String, Object> cancelRecord = (Map<String, Object>) cancelBody.get("cancel");
        String cancelId = String.valueOf(cancelRecord.get("cancelId"));
        Assert.assertEquals("PENDING", cancelRecord.get("status"));

        MvcResult cancelReplay = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions/exe-collab-1/cancel")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-cancel-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"stop work now\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> cancelReplayBody = fixture.json(cancelReplay);
        Assert.assertEquals(Boolean.TRUE, cancelReplayBody.get("idempotentReplay"));
        Assert.assertEquals(cancelId, cancelReplayBody.get("cancelId"));

        // Negative control: with steerLimit=1 and 25 backlogged PENDING steers, cancel is still emitted first.
        Map<String, Object> pullReq = new LinkedHashMap<String, Object>();
        pullReq.put("executionId", "exe-collab-1");
        pullReq.put("steerLimit", Integer.valueOf(1));
        pullReq.put("limit", Integer.valueOf(1));
        MvcResult pullRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/control")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(pullReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> pullBody = fixture.json(pullRes);
        List<Map<String, Object>> cancellations = (List<Map<String, Object>>) pullBody.get("cancellations");
        List<Map<String, Object>> steers = (List<Map<String, Object>>) pullBody.get("steers");
        List<Map<String, Object>> directives = (List<Map<String, Object>>) pullBody.get("directives");
        Assert.assertEquals(1, cancellations.size());
        Assert.assertEquals(cancelId, cancellations.get(0).get("cancelId"));
        Assert.assertEquals(1, steers.size());
        Assert.assertEquals(Integer.valueOf(25), Integer.valueOf(((Number) pullBody.get("steerCount")).intValue()));
        Assert.assertEquals(2, directives.size());
        Assert.assertEquals("CANCEL", directives.get(0).get("kind"));
        Assert.assertEquals(cancelId, directives.get(0).get("directiveId"));
        Assert.assertEquals("STEER", directives.get(1).get("kind"));
        Assert.assertEquals(Boolean.FALSE, pullBody.get("cancelStarved"));
        String steerId = String.valueOf(directives.get(1).get("directiveId"));

        // Heartbeat also carries pending directives first plus server-relative durations.
        Map<String, Object> heartbeatBody = new LinkedHashMap<String, Object>();
        heartbeatBody.put("executionId", "exe-collab-1");
        heartbeatBody.put("leaseId", leaseId);
        heartbeatBody.put("fencingToken", Long.valueOf(fencingToken));
        heartbeatBody.put("leaseDurationMillis", Long.valueOf(60000));
        MvcResult hbRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/heartbeat")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(heartbeatBody)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> hbMap = fixture.json(hbRes);
        Assert.assertEquals("HUB_SERVER_CLOCK", hbMap.get("serverClockSource"));
        Assert.assertTrue(((Number) hbMap.get("runningForMs")).longValue() >= 0L);
        Assert.assertTrue(((Number) hbMap.get("idleForMs")).longValue() >= 0L);
        Assert.assertTrue(((Number) hbMap.get("remainingMs")).longValue() >= 0L);
        Assert.assertTrue(((Number) hbMap.get("remainingMs")).longValue() <= 60000L);
        Assert.assertEquals(cancelId, hbMap.get("pendingCancel") == null ? null
                : ((Map<String, Object>) hbMap.get("pendingCancel")).get("cancelId"));
        Assert.assertEquals(1, ((List<Object>) hbMap.get("pendingCancels")).size());
        Assert.assertEquals(25, ((List<Object>) hbMap.get("pendingSteers")).size());

        // ACK steer APPLIED: first call idempotentReplay=false, replay true, conflicting status 409.
        Map<String, Object> ackSteer = new LinkedHashMap<String, Object>();
        ackSteer.put("directiveId", steerId);
        ackSteer.put("status", "APPLIED");
        ackSteer.put("step", Integer.valueOf(3));
        ackSteer.put("reason", "injected at safe point");
        MvcResult ackSteerRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/control/ack")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-ack-steer-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(ackSteer)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> ackSteerMap = fixture.json(ackSteerRes);
        Assert.assertEquals(Boolean.FALSE, ackSteerMap.get("idempotentReplay"));
        Assert.assertEquals("APPLIED", ackSteerMap.get("status"));
        Assert.assertEquals("STEER", ackSteerMap.get("kind"));
        Assert.assertEquals(Boolean.TRUE, ackSteerMap.get("applied"));

        MvcResult ackSteerReplay = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/control/ack")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-ack-steer-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(ackSteer)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, fixture.json(ackSteerReplay).get("idempotentReplay"));

        Map<String, Object> conflictingSteerAck = new LinkedHashMap<String, Object>(ackSteer);
        conflictingSteerAck.put("status", "REJECTED");
        fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/control/ack")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-ack-steer-2")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(conflictingSteerAck)))
                .andExpect(MockMvcResultMatchers.status().isConflict());

        // ACK cancel APPLIED terminates pending steers and is idempotent per key and per directive.
        Map<String, Object> ackCancel = new LinkedHashMap<String, Object>();
        ackCancel.put("directiveId", cancelId);
        ackCancel.put("status", "APPLIED");
        ackCancel.put("reason", "execution interrupted");
        MvcResult ackCancelRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/control/ack")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-ack-cancel-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(ackCancel)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> ackCancelMap = fixture.json(ackCancelRes);
        Assert.assertEquals(Boolean.FALSE, ackCancelMap.get("idempotentReplay"));
        Assert.assertEquals("CANCEL", ackCancelMap.get("kind"));
        Assert.assertEquals("APPLIED", ackCancelMap.get("status"));

        MvcResult ackCancelReplay = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/control/ack")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-ack-cancel-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(ackCancel)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, fixture.json(ackCancelReplay).get("idempotentReplay"));

        MvcResult ackCancelSecondKey = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/control/ack")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-ack-cancel-2")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(ackCancel)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> secondKeyMap = fixture.json(ackCancelSecondKey);
        Assert.assertEquals(Boolean.TRUE, secondKeyMap.get("alreadyAcknowledged"));
        Assert.assertEquals(Boolean.FALSE, secondKeyMap.get("idempotentReplay"));

        Map<String, Object> conflictingCancelAck = new LinkedHashMap<String, Object>(ackCancel);
        conflictingCancelAck.put("status", "REJECTED");
        fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/control/ack")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-ack-cancel-3")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(conflictingCancelAck)))
                .andExpect(MockMvcResultMatchers.status().isConflict());

        // Cancel applied cancels remaining PENDING steers so stale steering cannot execute after abort.
        Map<String, Object> pullAfterCancel = new LinkedHashMap<String, Object>();
        pullAfterCancel.put("executionId", "exe-collab-1");
        pullAfterCancel.put("steerLimit", Integer.valueOf(100));
        MvcResult afterCancelRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/control")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(pullAfterCancel)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> afterCancelBody = fixture.json(afterCancelRes);
        Assert.assertEquals(0, ((List<Object>) afterCancelBody.get("cancellations")).size());
        Assert.assertEquals(0, ((List<Object>) afterCancelBody.get("steers")).size());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void edgeReportSupportsKindsFencingIdempotencyAndZeroCredentialGuard() throws Exception {
        fixture.createExecution("tenant-a", "exe-report-1", "task-collab-1", "repo/collab");
        MvcResult claimRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workerTags\":[\"gpu\",\"java\"],\"leaseDurationMillis\":60000}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> claimedExec = (Map<String, Object>) fixture.json(claimRes).get("execution");
        String leaseId = String.valueOf(claimedExec.get("leaseId"));
        long fencingToken = ((Number) claimedExec.get("fencingToken")).longValue();

        Map<String, Object> reportReq = new LinkedHashMap<String, Object>();
        reportReq.put("executionId", "exe-report-1");
        reportReq.put("leaseId", leaseId);
        reportReq.put("fencingToken", Long.valueOf(fencingToken));
        reportReq.put("kind", "milestone");
        reportReq.put("message", "Compiled module and running downstream tests");
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("progressPercent", Integer.valueOf(60));
        reportReq.put("metadata", metadata);

        MvcResult reportRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/report")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-report-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(reportReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> reportBody = fixture.json(reportRes);
        Assert.assertEquals(Boolean.FALSE, reportBody.get("idempotentReplay"));
        Assert.assertEquals("milestone", reportBody.get("kind"));
        String reportId = String.valueOf(reportBody.get("reportId"));

        MvcResult reportReplay = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/report")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-report-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(reportReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> reportReplayBody = fixture.json(reportReplay);
        Assert.assertEquals(Boolean.TRUE, reportReplayBody.get("idempotentReplay"));
        Assert.assertEquals(reportId, reportReplayBody.get("reportId"));

        for (String kind : new String[]{"blocker", "question", "converged"}) {
            Map<String, Object> next = new LinkedHashMap<String, Object>(reportReq);
            next.put("kind", kind);
            next.put("message", "report " + kind);
            fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/report")
                            .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                            .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-report-" + kind)
                            .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                            .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                            .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(next)))
                    .andExpect(MockMvcResultMatchers.status().isOk());
        }

        MvcResult listRes = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/executions/exe-report-1/reports")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> listBody = fixture.json(listRes);
        Assert.assertEquals(Integer.valueOf(4), Integer.valueOf(((Number) listBody.get("count")).intValue()));
        Map<String, Object> liveness = (Map<String, Object>) listBody.get("liveness");
        Assert.assertTrue(((Number) liveness.get("runningForMs")).longValue() >= 0L);
        Assert.assertTrue(((Number) liveness.get("idleForMs")).longValue() >= 0L);
        Assert.assertTrue(((Number) liveness.get("remainingMs")).longValue() >= 0L);
        Assert.assertTrue(((Number) liveness.get("serverTimeEpochMs")).longValue() > 0L);

        // Invalid kind rejected 400; stale fencing rejected 409 EPOCH_FENCED.
        Map<String, Object> invalidKind = new LinkedHashMap<String, Object>(reportReq);
        invalidKind.put("kind", "not-a-kind");
        fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/report")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-report-bad-kind")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(invalidKind)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());

        Map<String, Object> staleFence = new LinkedHashMap<String, Object>(reportReq);
        staleFence.put("fencingToken", Long.valueOf(fencingToken + 7L));
        MvcResult fencedRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/report")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-report-fenced")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(staleFence)))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                fixture.json(fencedRes).get("errorCode"));

        // Zero-Credential negative control: plaintext provider key in report payload -> 400.
        String syntheticKey = "sk-" + "test-" + "1234567890abcdef";
        Map<String, Object> secretReport = new LinkedHashMap<String, Object>(reportReq);
        secretReport.put("message", "accidentally pasted " + syntheticKey);
        MvcResult secretRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/report")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-report-secret")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(secretReport)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION,
                fixture.json(secretRes).get("errorCode"));
        Assert.assertFalse(secretRes.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)
                .contains(syntheticKey));

        // Tenant isolation: tenant-b cannot read tenant-a execution reports.
        fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/executions/exe-report-1/reports")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void nodeCapabilityHeartbeatReturnsServerRelativeDurationsIgnoringClientSkew() throws Exception {
        fixture.createExecution("tenant-a", "exe-live-1", "task-collab-1", "repo/collab");
        MvcResult claimRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workerTags\":[\"gpu\",\"java\"],\"leaseDurationMillis\":60000}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, fixture.json(claimRes).get("claimed"));

        Map<String, Object> capabilities = new LinkedHashMap<String, Object>();
        capabilities.put("os", "linux");
        capabilities.put("arch", "x86_64");
        capabilities.put("toolchains", new ArrayList<String>(java.util.Arrays.asList("java-17", "node-22")));
        capabilities.put("runtimes", new ArrayList<String>(java.util.Arrays.asList("sdk", "acp")));
        capabilities.put("tags", new ArrayList<String>(java.util.Arrays.asList("gpu", "java")));
        Map<String, Object> livenessReq = new LinkedHashMap<String, Object>();
        livenessReq.put("nodeId", "edge-collab-1");
        livenessReq.put("clientReportedAtEpochMs", Long.valueOf(System.currentTimeMillis() + 3_600_000L));
        livenessReq.put("capabilities", capabilities);
        livenessReq.put("executions", new ArrayList<Object>(Collections.singletonList(
                new LinkedHashMap<String, Object>(Collections.singletonMap("executionId", "exe-live-1")))));

        long before = System.currentTimeMillis();
        MvcResult liveRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/liveness")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(livenessReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        long after = System.currentTimeMillis();
        Map<String, Object> liveBody = fixture.json(liveRes);
        Assert.assertEquals("HUB_SERVER_CLOCK", liveBody.get("serverClockSource"));
        long serverTime = ((Number) liveBody.get("serverTimeEpochMs")).longValue();
        Assert.assertTrue(serverTime >= before && serverTime <= after + 5L);
        Assert.assertTrue(((Number) liveBody.get("idleForMs")).longValue() >= 0L);
        Assert.assertTrue("client future timestamp must not inflate server idleForMs",
                ((Number) liveBody.get("idleForMs")).longValue() < 60_000L);
        Map<String, Object> storedCaps = (Map<String, Object>) liveBody.get("capabilities");
        Assert.assertEquals("linux", storedCaps.get("os"));
        Assert.assertTrue(((List<String>) storedCaps.get("toolchains")).contains("java-17"));
        Assert.assertTrue(((List<String>) storedCaps.get("runtimes")).contains("acp"));
        List<Map<String, Object>> execLiveness = (List<Map<String, Object>>) liveBody.get("executions");
        Assert.assertEquals(1, execLiveness.size());
        Assert.assertEquals("exe-live-1", execLiveness.get(0).get("executionId"));
        Assert.assertTrue(((Number) execLiveness.get(0).get("runningForMs")).longValue() >= 0L);
        Assert.assertTrue(((Number) execLiveness.get(0).get("idleForMs")).longValue() >= 0L);
        Assert.assertTrue(((Number) execLiveness.get(0).get("remainingMs")).longValue() >= 0L);
        Assert.assertTrue(((Number) execLiveness.get(0).get("remainingMs")).longValue() <= 60_000L);

        Thread.sleep(30L);
        MvcResult liveAgain = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/liveness")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-collab-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(io.github.lnyocly.ai4j.harness.HarnessJson.toJson(livenessReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> againBody = fixture.json(liveAgain);
        Assert.assertTrue("second heartbeat idleForMs must be measured by Hub clock",
                ((Number) againBody.get("idleForMs")).longValue() >= 20L);

        MvcResult readRes = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/nodes/edge-collab-1/liveness")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> readBody = fixture.json(readRes);
        Assert.assertEquals("edge-collab-1", readBody.get("nodeId"));
        Map<String, Object> readCaps = (Map<String, Object>) readBody.get("capabilities");
        Assert.assertEquals("x86_64", readCaps.get("arch"));
        Assert.assertEquals(1, ((List<Object>) readBody.get("executions")).size());

        fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/nodes/edge-collab-1/liveness")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound());
    }
}

