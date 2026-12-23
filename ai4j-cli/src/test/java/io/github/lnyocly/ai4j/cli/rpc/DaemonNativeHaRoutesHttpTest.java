package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.DecisionClaim;
import io.github.lnyocly.ai4j.harness.DecisionFulfillment;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessRuleSpec;
import io.github.lnyocly.ai4j.harness.RuleKind;
import io.github.lnyocly.ai4j.harness.projection.DossierSynthesisService;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end HTTP integration tests for all Wave 3-B native Harness daemon routes:
 * projections, attention, dossier, capabilities, explain, runtime instances,
 * peer continuation, hash-chained audit export + delivery certificates + pure-offline
 * tamper detection, bidirectional DocSync, and public ledger export/import.
 */
public class DaemonNativeHaRoutesHttpTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        Path isolatedHome = tempFolder.newFolder("ai4j-native-ha-home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void dossierRouteSeparatesActiveAndAuditSourcePages() throws Exception {
        Path ws = tempFolder.newFolder("ws-dossier-route-filter").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, null, null, null);
        HarnessCommandGateway gateway = cp.getGateway();
        try {
            HarnessActor owner = HarnessActor.human("owner");
            String scope = "dossier-route-scope";
            gateway.recordFact(HarnessFactSpec.builder()
                    .factId("fact-r-cur").scopeKey(scope).statement("Current route fact").source("test").build(), owner);
            gateway.recordFact(HarnessFactSpec.builder()
                    .factId("fact-r-old").scopeKey(scope).statement("Old route fact").source("test").build(), owner);
            gateway.supersedeFact("fact-r-old", HarnessFactSpec.builder()
                    .factId("fact-r-new").scopeKey(scope).statement("Replacement route fact").source("test").build(),
                    "supersede", owner);
            gateway.recordFact(HarnessFactSpec.builder()
                    .factId("fact-r-inv").scopeKey(scope).statement("Invalidated route fact").source("test").build(), owner);
            gateway.invalidateFact("fact-r-inv", "stale", owner);

            gateway.proposeDecision(HarnessDecisionSpec.builder()
                    .decisionId("dec-r-active").scopeKey(scope).question("Active route question?").chosenOption("keep").build(), owner);
            gateway.resolveDecision("dec-r-active", DecisionStatus.ACCEPTED, "yes", owner);
            gateway.promoteLesson("dec-r-active", HarnessRuleSpec.builder()
                    .ruleId("rule-r-active").kind(RuleKind.REQUIRE_APPROVAL_FOR_TOOL).payload("active-cmd").build(), owner);

            gateway.proposeDecision(HarnessDecisionSpec.builder()
                    .decisionId("dec-r-fal").scopeKey(scope).question("Falsified route question?").chosenOption("drop")
                    .claims(Collections.singletonList(DecisionClaim.builder()
                            .claimId("c1").statement("still valid").build()))
                    .build(), owner);
            gateway.resolveDecision("dec-r-fal", DecisionStatus.ACCEPTED, "yes", owner);
            gateway.promoteLesson("dec-r-fal", HarnessRuleSpec.builder()
                    .ruleId("rule-r-fal").kind(RuleKind.REQUIRE_APPROVAL_FOR_TOOL).payload("legacy-cmd").build(), owner);
            gateway.reckonDecision("dec-r-fal",
                    Collections.singletonList(DecisionFulfillment.builder()
                            .claimId("c1").satisfied(false).notes("incident").observer(owner).build()),
                    false, "falsified", owner);

            new DossierSynthesisService(gateway).upsertSlot("slot-route-1", scope, null, null,
                    "summary", "Summary", 0L, 100L, "# Summary", null, owner);

            DaemonAuthContext auth = DaemonAuthContext.owner();
            DossierSynthesisService.DossierSourcePage active = routeSources(cp, scope, "100", null, auth);
            Set<String> activeIds = sourceIds(active);
            assertTrue(activeIds.containsAll(Arrays.asList(
                    "fact-r-cur", "fact-r-new", "dec-r-active", "rule-r-active")));
            assertFalse(activeIds.contains("fact-r-old"));
            assertFalse(activeIds.contains("fact-r-inv"));
            assertFalse(activeIds.contains("dec-r-fal"));
            assertFalse(activeIds.contains("rule-r-fal"));

            DossierSynthesisService.DossierSourcePage audit = routeSources(cp, scope, "100", "true", auth);
            Set<String> auditIds = sourceIds(audit);
            assertTrue(auditIds.containsAll(Arrays.asList(
                    "fact-r-cur", "fact-r-new", "fact-r-old", "fact-r-inv",
                    "dec-r-active", "dec-r-fal", "rule-r-active", "rule-r-fal")));
            assertTrue(audit.getTotalMatching() > active.getTotalMatching());

            // Paged active route excludes stale items from page slots and keeps slots unchanged for both views.
            DossierSynthesisService.DossierSourcePage activeFirst =
                    routeSources(cp, scope, "1", null, auth);
            assertEquals(1, activeFirst.getItems().size());
            assertTrue(activeFirst.isHasMore());
            assertEquals(active.getTotalMatching(), activeFirst.getTotalMatching());
            assertTrue(activeIds.contains(activeFirst.getItems().get(0).getEntityId()));

            Map<String, String> qActive = new LinkedHashMap<String, String>();
            qActive.put("scope", scope);
            qActive.put("limit", "100");
            Map<String, String> qAudit = new LinkedHashMap<String, String>(qActive);
            qAudit.put("includeHistorical", "true");
            DaemonNativeHaRoutes.Response rActive = DaemonProjectionRoutes.handleHttp(
                    "GET", "/harness/dossier", qActive, null, auth, cp, null);
            DaemonNativeHaRoutes.Response rAudit = DaemonProjectionRoutes.handleHttp(
                    "GET", "/harness/dossier", qAudit, null, auth, cp, null);
            assertEquals(200, rActive.status);
            assertEquals(200, rAudit.status);
            assertEquals(rActive.payload.get("slots"), rAudit.payload.get("slots"));
        } finally {
            gateway.close();
        }
    }

    private static DossierSynthesisService.DossierSourcePage routeSources(
            HarnessControlPlaneService cp, String scope, String limit,
            String includeHistorical, DaemonAuthContext auth) {
        Map<String, String> query = new LinkedHashMap<String, String>();
        query.put("scope", scope);
        query.put("cursor", "0");
        query.put("limit", limit);
        if (includeHistorical != null) {
            query.put("includeHistorical", includeHistorical);
        }
        DaemonNativeHaRoutes.Response resp = DaemonProjectionRoutes.handleHttp(
                "GET", "/harness/dossier", query, null, auth, cp, null);
        assertEquals(200, resp.status);
        return HarnessJson.convert(resp.payload.get("sources"), DossierSynthesisService.DossierSourcePage.class);
    }

    private static Set<String> sourceIds(DossierSynthesisService.DossierSourcePage page) {
        Set<String> ids = new LinkedHashSet<String>();
        for (DossierSynthesisService.DossierSourceItem item : page.getItems()) {
            ids.add(item.getEntityId());
        }
        return ids;
    }

    @Test
    public void projectionsAttentionDossierCapabilitiesExplainAndRuntimeInstancesEndToEnd() throws Exception {
        Path ws = tempFolder.newFolder("ws-native-proj").toPath();
        String ownerToken = "owner-native-proj-001";
        Ai4jHttpDaemonServer daemon = newDaemon(ws, ownerToken);
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();
            DaemonAuthManager.IssuedScopedCredential workerCred =
                    daemon.issueWorkerCredential("wrk-proj-1", "sess-proj-1", 60_000L);

            HttpRes workRes = request("POST", baseUrl + "/harness/work/create", ownerToken,
                    "{\"title\":\"Wave 3-B Release\",\"goal\":\"Expose native HA routes\"}");
            assertEquals(200, workRes.status);
            String workId = CliJson.parseObject(workRes.body).path("work").path("workId").asText();
            assertFalse(workId.isEmpty());

            HttpRes taskRes = request("POST", baseUrl + "/harness/task/create", ownerToken,
                    "{\"workId\":\"" + workId + "\",\"title\":\"Wire Projections\",\"goal\":\"Serve read models\"}");
            assertEquals(200, taskRes.status);
            String taskId = CliJson.parseObject(taskRes.body).path("task").path("taskId").asText();

            assertEquals(200, request("POST", baseUrl + "/harness/task/start", workerCred.getToken(),
                    "{\"taskId\":\"" + taskId + "\",\"workerId\":\"wrk-proj-1\"}").status);

            assertEquals(200, request("POST", baseUrl + "/harness/evidence/record", workerCred.getToken(),
                    "{\"taskId\":\"" + taskId + "\",\"kind\":\"TEST_RUN\",\"summary\":\"Projection suite green\"}").status);

            assertEquals(200, request("POST", baseUrl + "/harness/fact/record", ownerToken,
                    "{\"taskId\":\"" + taskId + "\",\"statement\":\"Embedded SQLite is active\"}").status);

            // Projections GET endpoints
            ObjectNode tasksJson = CliJson.parseObject(assertOk(request("GET", baseUrl + "/harness/projections/tasks", ownerToken, null)));
            assertTrue(tasksJson.path("count").asInt() >= 1);
            assertEquals(taskId, tasksJson.path("tasks").get(0).path("taskId").asText());

            ObjectNode worksJson = CliJson.parseObject(assertOk(request("GET", baseUrl + "/harness/projections/works", ownerToken, null)));
            assertTrue(worksJson.path("count").asInt() >= 1);
            assertEquals(workId, worksJson.path("works").get(0).path("workId").asText());

            ObjectNode workersJson = CliJson.parseObject(assertOk(request("GET", baseUrl + "/harness/projections/workers", ownerToken, null)));
            assertTrue(workersJson.has("workers"));
            assertTrue(workersJson.has("count"));

            ObjectNode fleetJson = CliJson.parseObject(assertOk(request("GET", baseUrl + "/harness/projections/fleet", ownerToken, null)));
            assertTrue(fleetJson.path("fleet").isObject());

            ObjectNode evidenceJson = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/projections/evidence?taskId=" + enc(taskId), ownerToken, null)));
            assertEquals(1, evidenceJson.path("count").asInt());
            assertEquals(taskId, evidenceJson.path("evidence").get(0).path("taskId").asText());

            // Attention
            ObjectNode attentionJson = CliJson.parseObject(assertOk(request("GET", baseUrl + "/harness/attention", ownerToken, null)));
            assertTrue(attentionJson.path("summary").isObject());
            assertTrue(attentionJson.path("needsYou").isArray());

            // Dossier GET + POST upsert + actor derivation + watermark CAS conflict (409)
            ObjectNode dossierBefore = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/dossier?cursor=0&limit=10", ownerToken, null)));
            assertTrue(dossierBefore.path("slots").isArray());
            assertTrue(dossierBefore.path("sources").path("items").size() >= 1);

            ObjectNode dossierAuditHttp = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/dossier?cursor=0&limit=10&includeHistorical=true", ownerToken, null)));
            assertTrue(dossierAuditHttp.path("sources").path("items").size() >= 1);
            assertTrue(dossierAuditHttp.path("sources").path("totalMatching").asInt()
                    >= dossierBefore.path("sources").path("totalMatching").asInt());

            HttpRes slotCreate = request("POST", baseUrl + "/harness/dossier/slot", workerCred.getToken(),
                    "{\"slotId\":\"slot_arch\",\"title\":\"Architecture Summary\",\"summary\":\"All routes wired\",\"citations\":[\"" + taskId + "\"],\"actor\":\"human:owner\"}");
            assertEquals(200, slotCreate.status);
            ObjectNode slotJson = CliJson.parseObject(slotCreate.body).path("slot").isObject()
                    ? (ObjectNode) CliJson.parseObject(slotCreate.body).path("slot") : null;
            assertNotNull(slotJson);
            assertEquals("slot_arch", slotJson.path("slotId").asText());
            assertEquals("worker", slotJson.path("updatedBy").path("kind").asText());
            assertEquals("wrk-proj-1", slotJson.path("updatedBy").path("id").asText());
            long wm1 = slotJson.path("watermark").asLong();
            assertTrue(wm1 > 0L);

            // Stale watermark CAS fails with 409 Conflict
            HttpRes staleSlot = request("POST", baseUrl + "/harness/dossier/slot", workerCred.getToken(),
                    "{\"slotId\":\"slot_arch\",\"title\":\"Architecture Summary\",\"summary\":\"Stale\",\"expectedWatermark\":0,\"newWatermark\":" + (wm1 + 10L) + "}");
            assertEquals(409, staleSlot.status);

            ObjectNode dossierAfter = CliJson.parseObject(assertOk(request("GET", baseUrl + "/harness/dossier", ownerToken, null)));
            assertEquals(1, dossierAfter.path("slots").size());

            // Capabilities + Explain (GET new + POST legacy regression check)
            ObjectNode capsJson = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/capabilities?taskId=" + enc(taskId), ownerToken, null)));
            assertEquals(taskId, capsJson.path("taskId").asText());
            assertTrue(capsJson.path("capabilities").size() >= 1);

            ObjectNode explainTask = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/explain?ref=" + enc(taskId), ownerToken, null)));
            assertEquals(taskId, explainTask.path("ref").asText());
            assertTrue(explainTask.path("explanation").isObject());

            ObjectNode explainWork = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/explain?ref=" + enc(workId), ownerToken, null)));
            assertEquals(workId, explainWork.path("ref").asText());
            assertTrue(explainWork.path("explanation").path("blocked").asBoolean());

            // Existing POST /harness/explain remains intact
            HttpRes legacyExplain = request("POST", baseUrl + "/harness/explain", ownerToken,
                    "{\"entityRef\":\"" + taskId + "\"}");
            assertEquals(200, legacyExplain.status);

            // Runtime instances register / list / heartbeat / deregister
            ObjectNode regJson = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/runtime-instances/register", ownerToken,
                    "{\"instanceId\":\"rti-local-1\",\"runtimeKind\":\"local-cli\",\"displayName\":\"Local Runner\",\"maxConcurrentExecutions\":2,\"tags\":[\"java8\"]}")));
            assertEquals("rti-local-1", regJson.path("instance").path("instanceId").asText());
            assertEquals("READY", regJson.path("instance").path("status").asText());

            // Wire-JSON key contract assertions for /harness/projections/workers, /harness/projections/fleet, and /harness/attention
            ObjectNode workersPopulated = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/projections/workers", ownerToken, null)));
            assertTrue(workersPopulated.path("count").asInt() >= 1);
            ObjectNode workerWire = null;
            for (JsonNode candidate : workersPopulated.path("workers")) {
                if ("rti-local-1".equals(candidate.path("workerId").asText()) && candidate.isObject()) {
                    workerWire = (ObjectNode) candidate;
                    break;
                }
            }
            assertNotNull("Expected registered runtime instance rti-local-1 in /harness/projections/workers", workerWire);
            assertWireContractKeys("WorkerViewModel", workerWire,
                    setOf("workerId", "instanceId", "scopeKey", "displayName", "runtimeKind", "status",
                            "permissionMode", "isolationMode", "activeExecutions", "maxConcurrentExecutions",
                            "lastHeartbeatEpochMs", "stale", "activeExecutionIds", "tags"),
                    setOf("workerId", "instanceId", "nodeId", "scopeKey", "displayName", "runtimeKind", "model",
                            "status", "permissionMode", "isolationMode", "activeExecutions", "maxConcurrentExecutions",
                            "lastHeartbeatEpochMs", "stale", "activeExecutionIds", "tags"),
                    setOf("activeExecutionId", "activeTaskId"));

            ObjectNode fleetPopulated = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/projections/fleet", ownerToken, null)));
            ObjectNode fleetWire = (ObjectNode) fleetPopulated.path("fleet");
            assertWireContractKeys("FleetViewModel", fleetWire,
                    setOf("totalNodes", "activeNodes", "pendingApprovalNodes", "drainingNodes", "revokedNodes",
                            "totalRuntimeInstances", "readyRuntimeInstances", "busyRuntimeInstances",
                            "totalCapacitySlots", "usedCapacitySlots", "projectedAtEpochMs", "workers"),
                    setOf("scopeKey", "totalNodes", "activeNodes", "pendingApprovalNodes", "drainingNodes",
                            "revokedNodes", "totalRuntimeInstances", "readyRuntimeInstances", "busyRuntimeInstances",
                            "totalCapacitySlots", "usedCapacitySlots", "projectedAtEpochMs", "workers"),
                    setOf("onlineNodes", "offlineNodes", "activeExecutions"));
            assertEquals(1, fleetWire.path("totalRuntimeInstances").asInt());
            assertEquals(1, fleetWire.path("readyRuntimeInstances").asInt());
            assertTrue(fleetWire.path("totalCapacitySlots").asInt() >= 2);
            assertTrue(fleetWire.path("workers").size() >= 1);

            ObjectNode attentionSummaryWire = (ObjectNode) attentionJson.path("summary");
            assertWireContractKeys("AttentionSummary", attentionSummaryWire,
                    setOf("totalNeedsYouCount", "openEscalationCount", "openHumanWaitCount",
                            "pendingConsentCount", "pendingReviewCount", "pendingHandoffCount",
                            "blockedTaskCount", "oldestOpenWaitAgeMs", "answeredEscalationCount",
                            "averageResponseLatencyMs", "p95ResponseLatencyMs", "computedAtEpochMs",
                            "topUrgentItems"),
                    setOf("scopeKey", "totalNeedsYouCount", "openEscalationCount", "openHumanWaitCount",
                            "pendingConsentCount", "pendingReviewCount", "pendingHandoffCount",
                            "blockedTaskCount", "oldestOpenWaitAgeMs", "answeredEscalationCount",
                            "averageResponseLatencyMs", "p95ResponseLatencyMs", "computedAtEpochMs",
                            "topUrgentItems"),
                    setOf("totalNeedsYou", "openEscalations", "pendingReviews", "pendingConsents", "blockedTasks"));

            ObjectNode listInst = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/runtime-instances?status=READY", ownerToken, null)));
            assertEquals(1, listInst.path("count").asInt());

            ObjectNode hbJson = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/runtime-instances/heartbeat", workerCred.getToken(),
                    "{\"instanceId\":\"rti-local-1\",\"activeExecutions\":2}")));
            assertEquals("BUSY", hbJson.path("instance").path("status").asText());
            assertEquals(2, hbJson.path("instance").path("activeExecutions").asInt());

            ObjectNode deregJson = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/runtime-instances/deregister", ownerToken,
                    "{\"instanceId\":\"rti-local-1\",\"reason\":\"drained\"}")));
            assertEquals("DEREGISTERED", deregJson.path("instance").path("status").asText());
        } finally {
            daemon.close();
        }
    }

    @Test
    public void peerContinuationAuditExportCertificateAndOfflineTamperDetectionEndToEnd() throws Exception {
        Path ws = tempFolder.newFolder("ws-native-peer-audit").toPath();
        String ownerToken = "owner-native-peer-001";
        Ai4jHttpDaemonServer daemon = newDaemon(ws, ownerToken);
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();
            DaemonAuthManager.IssuedScopedCredential worker1 =
                    daemon.issueWorkerCredential("peer-w1", "sess-peer-1", 60_000L);
            DaemonAuthManager.IssuedScopedCredential worker2 =
                    daemon.issueWorkerCredential("peer-w2", "sess-peer-2", 60_000L);

            // Create and start task to obtain active executionId
            ObjectNode taskCreated = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/task/create", ownerToken,
                    "{\"title\":\"Peer Continuation Task\",\"goal\":\"Verify handoff and audit\"}")));
            String taskId = taskCreated.path("task").path("taskId").asText();

            ObjectNode started = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/task/start", worker1.getToken(),
                    "{\"taskId\":\"" + taskId + "\",\"workerId\":\"peer-w1\"}")));
            String executionId = started.path("execution").path("executionId").asText();
            assertFalse(executionId.isEmpty());

            // 1. Peer checkpoint (spoofed actor MUST be ignored -> worker:peer-w1)
            ObjectNode cpJson = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/peer/checkpoint", worker1.getToken(),
                    "{\"executionId\":\"" + executionId + "\",\"wipCommitSha\":\"deadbeef01\",\"summary\":\"Initial WIP\",\"actor\":\"human:owner\"}")));
            assertEquals("CHECKPOINTED", cpJson.path("packet").path("status").asText());
            assertEquals(1L, cpJson.path("packet").path("stewardshipEpoch").asLong());
            assertEquals("worker", cpJson.path("packet").path("fromActor").path("kind").asText());
            assertEquals("peer-w1", cpJson.path("packet").path("fromActor").path("id").asText());

            // 2. Peer handoff (epoch 1 -> 2)
            ObjectNode hoJson = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/peer/handoff", worker1.getToken(),
                    "{\"executionId\":\"" + executionId + "\",\"expectedStewardshipEpoch\":1,\"toActor\":\"worker:peer-w2\",\"wipCommitSha\":\"deadbeef02\",\"summary\":\"Handing over\"}")));
            assertEquals("HANDOFF_PENDING", hoJson.path("packet").path("status").asText());
            assertEquals(2L, hoJson.path("packet").path("stewardshipEpoch").asLong());
            String handoffPacketId = hoJson.path("packet").path("packetId").asText();

            // Verify /harness/attention emits exact AttentionSummary & NeedsYouItem wire keys for a live pending handoff
            ObjectNode attentionPending = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/attention", ownerToken, null)));
            assertEquals(1, attentionPending.path("summary").path("totalNeedsYouCount").asInt());
            assertEquals(1, attentionPending.path("summary").path("pendingHandoffCount").asInt());
            assertEquals(1, attentionPending.path("needsYou").size());
            ObjectNode needsYouWire = (ObjectNode) attentionPending.path("needsYou").get(0);
            assertWireContractKeys("NeedsYouItem", needsYouWire,
                    setOf("itemId", "kind", "urgency", "scopeKey", "taskId", "executionId",
                            "entityRef", "title", "reason", "recommendedAction",
                            "waitingSinceEpochMs", "waitAgeMs"),
                    setOf("itemId", "kind", "urgency", "scopeKey", "workId", "taskId", "executionId",
                            "entityRef", "title", "reason", "recommendedAction",
                            "waitingSinceEpochMs", "waitAgeMs"),
                    setOf("severity", "summary", "entityType", "entityId", "actionHint"));
            assertEquals("PENDING_HANDOFF", needsYouWire.path("kind").asText());
            assertEquals("HIGH", needsYouWire.path("urgency").asText());
            assertEquals(handoffPacketId, needsYouWire.path("entityRef").asText());

            // 3. Peer accept by worker2 (epoch 2 -> 3)
            ObjectNode accJson = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/peer/accept", worker2.getToken(),
                    "{\"packetId\":\"" + handoffPacketId + "\",\"expectedStewardshipEpoch\":2,\"workerId\":\"peer-w2\"}")));
            assertEquals("ACCEPTED", accJson.path("packet").path("status").asText());
            assertEquals(3L, accJson.path("packet").path("stewardshipEpoch").asLong());
            assertEquals("peer-w2", accJson.path("packet").path("workerId").asText());

            // 4. Force takeover without humanConfirmed=true MUST fail with HTTP 400 even for owner
            HttpRes unconfirmedTakeover = request("POST", baseUrl + "/harness/peer/takeover", ownerToken,
                    "{\"executionId\":\"" + executionId + "\",\"humanConfirmed\":false,\"reason\":\"missing confirmation\"}");
            assertEquals(400, unconfirmedTakeover.status);
            assertEquals("HUMAN_CONFIRMATION_REQUIRED", CliJson.parseObject(unconfirmedTakeover.body).path("errorCode").asText());

            // 5. Force takeover with humanConfirmed=true as owner succeeds (epoch 3 -> 4)
            ObjectNode toJson = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/peer/takeover", ownerToken,
                    "{\"executionId\":\"" + executionId + "\",\"expectedStewardshipEpoch\":3,\"humanConfirmed\":true,\"reason\":\"Operator override\",\"newWorkerId\":\"owner-rescue\"}")));
            assertEquals("TAKEN_OVER", toJson.path("packet").path("status").asText());
            assertEquals(4L, toJson.path("packet").path("stewardshipEpoch").asLong());
            assertEquals("owner", toJson.path("packet").path("confirmedByHuman").path("kind").asText());

            // 6. List packets by executionId and by scope
            ObjectNode byExec = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/peer/packets?executionId=" + enc(executionId), ownerToken, null)));
            assertEquals(3, byExec.path("count").asInt()); // checkpoint + accepted handoff + takeover
            ObjectNode allPackets = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/peer/packets", ownerToken, null)));
            assertEquals(3, allPackets.path("count").asInt());

            // 7. Old worker2 is now fenced out (409); new leaseholder owner-rescue submits and owner completes task
            assertEquals(409, request("POST", baseUrl + "/harness/task/submit", worker2.getToken(),
                    "{\"taskId\":\"" + taskId + "\",\"completionClaim\":\"Stale worker attempt\"}").status);
            DaemonAuthManager.IssuedScopedCredential rescueWorker =
                    daemon.issueWorkerCredential("owner-rescue", "sess-rescue-1", 60_000L);
            ObjectNode sub = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/task/submit", rescueWorker.getToken(),
                    "{\"taskId\":\"" + taskId + "\",\"completionClaim\":\"Peer flow complete\"}")));
            String submissionId = sub.path("submission").path("submissionId").asText();
            assertEquals(200, request("POST", baseUrl + "/harness/task/complete", ownerToken,
                    "{\"taskId\":\"" + taskId + "\",\"submissionId\":\"" + submissionId + "\"}").status);

            // 8. Export hash-chained audit slice
            ObjectNode exportJson = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/audit/export", ownerToken,
                    "{\"afterSeq\":0,\"limit\":500}")));
            assertTrue(exportJson.path("entryCount").asInt() > 0);
            String manifestFile = exportJson.path("manifestFile").asText();
            String entriesFile = exportJson.path("entriesFile").asText();
            assertTrue(Files.isRegularFile(Paths.get(manifestFile)));
            assertTrue(Files.isRegularFile(Paths.get(entriesFile)));

            // 9. Verify clean exported slice offline
            ObjectNode verifyClean = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/audit/verify", ownerToken,
                    "{\"manifestFile\":" + CliJson.toJson(manifestFile) + ",\"entriesFile\":" + CliJson.toJson(entriesFile) + "}")));
            assertTrue(verifyClean.path("verification").path("valid").asBoolean());
            assertEquals(1, verifyClean.path("verification").path("verifiedSliceCount").asInt());
            assertEquals(exportJson.path("entryCount").asInt(),
                    verifyClean.path("verification").path("verifiedEntryCount").asInt());

            // 10. Issue delivery certificate bound to manifest and verify bundle
            ObjectNode certJson = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/audit/certificate", ownerToken,
                    "{\"taskId\":\"" + taskId + "\",\"manifestFile\":" + CliJson.toJson(manifestFile)
                            + ",\"outputDir\":\".ai4j/audit-exports\"}")));
            assertEquals(taskId, certJson.path("certificate").path("taskId").asText());
            assertTrue(certJson.path("verification").path("valid").asBoolean());
            assertTrue(certJson.path("verification").path("certificateVerified").asBoolean());
            String certFile = certJson.path("certificateFile").asText();
            assertTrue(Files.isRegularFile(Paths.get(certFile)));

            ObjectNode certsList = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/audit/certificates", ownerToken, null)));
            assertEquals(1, certsList.path("count").asInt());

            ObjectNode verifyBundle = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/audit/verify", ownerToken,
                    "{\"manifestFile\":" + CliJson.toJson(manifestFile)
                            + ",\"entriesFile\":" + CliJson.toJson(entriesFile)
                            + ",\"certificateFile\":" + CliJson.toJson(certFile) + "}")));
            assertTrue(verifyBundle.path("verification").path("valid").asBoolean());
            assertTrue(verifyBundle.path("verification").path("certificateVerified").asBoolean());

            // 11. Tamper-detection: mutate exported audit JSONL by 1 byte -> verify returns valid=false
            Path entriesPath = Paths.get(entriesFile);
            byte[] originalBytes = Files.readAllBytes(entriesPath);
            byte[] tampered = originalBytes.clone();
            tampered[tampered.length - 2] = (byte) (tampered[tampered.length - 2] == 'x' ? 'y' : 'x');
            Files.write(entriesPath, tampered);

            ObjectNode verifyTampered = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/audit/verify", ownerToken,
                    "{\"manifestFile\":" + CliJson.toJson(manifestFile) + ",\"entriesFile\":" + CliJson.toJson(entriesFile) + "}")));
            assertFalse(verifyTampered.path("verification").path("valid").asBoolean());
            assertTrue(verifyTampered.path("verification").path("failures").size() > 0);
        } finally {
            daemon.close();
        }
    }

    @Test
    public void docSyncMaterializeSyncConflictResolveAndPublicLedgerRoundTripEndToEnd() throws Exception {
        Path ws = tempFolder.newFolder("ws-native-docsync").toPath();
        String ownerToken = "owner-native-docsync-001";
        Ai4jHttpDaemonServer daemon = newDaemon(ws, ownerToken);
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();

            // Seed canonical entities (Work, Task, Fact, Decision)
            assertEquals(200, request("POST", baseUrl + "/harness/work/create", ownerToken,
                    "{\"title\":\"DocSync Campaign\",\"goal\":\"Initial work goal\"}").status);
            ObjectNode taskRes = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/task/create", ownerToken,
                    "{\"title\":\"DocSync Target\",\"goal\":\"Original canonical prose\"}")));
            String taskId = taskRes.path("task").path("taskId").asText();
            assertEquals(200, request("POST", baseUrl + "/harness/fact/record", ownerToken,
                    "{\"taskId\":\"" + taskId + "\",\"statement\":\"Public-safe verified fact\"}").status);
            assertEquals(200, request("POST", baseUrl + "/harness/decision/propose", ownerToken,
                    "{\"taskId\":\"" + taskId + "\",\"question\":\"Keep Java 8?\",\"chosenOption\":\"Yes\",\"rationale\":\"Monorepo policy\"}").status);

            // 1. Initial docsync status
            ObjectNode statusBefore = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/docsync/status", ownerToken, null)));
            assertTrue(statusBefore.path("enabled").asBoolean());
            assertFalse(statusBefore.path("pausedByGitLock").asBoolean());
            assertTrue(statusBefore.path("report").path("missingLocalCount").asInt() >= 1);

            // 2. Materialize derived markdown files
            ObjectNode matRes = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/docsync/materialize", ownerToken, "{}")));
            assertTrue(matRes.path("result").path("materializedCount").asInt() >= 1);
            String docsDir = matRes.path("docsDir").asText();
            String firstRelPath = matRes.path("result").path("writtenPaths").get(0).asText();
            Path docFile = Paths.get(docsDir).resolve(firstRelPath);
            assertTrue(Files.isRegularFile(docFile));

            // 3. Edit prose body locally -> dryRun shows push -> sync pushes to center
            String rendered = new String(Files.readAllBytes(docFile), StandardCharsets.UTF_8);
            String edited = rendered + "\nEdited authored prose paragraph.\n";
            Files.write(docFile, edited.getBytes(StandardCharsets.UTF_8));

            ObjectNode dryRunRes = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/docsync/sync", ownerToken, "{\"dryRun\":true}")));
            assertTrue(dryRunRes.path("dryRun").asBoolean());
            assertTrue(dryRunRes.path("plan").path("pushCount").asInt() >= 1);

            ObjectNode syncRes = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/docsync/sync", ownerToken, "{\"dryRun\":false}")));
            assertFalse(syncRes.path("dryRun").asBoolean());
            assertTrue(syncRes.path("result").path("clean").asBoolean());
            assertTrue(syncRes.path("result").path("pushedToCenterCount").asInt() >= 1);

            // 4. Alter protected frontmatter -> triggers FRONTMATTER_VIOLATION conflict -> list -> resolve
            String currentContent = new String(Files.readAllBytes(docFile), StandardCharsets.UTF_8);
            String corruptedFm = currentContent.replaceFirst("---\\n", "---\nrogue_key: injected\n");
            Files.write(docFile, corruptedFm.getBytes(StandardCharsets.UTF_8));

            ObjectNode conflictSync = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/docsync/sync", ownerToken, "{\"dryRun\":false}")));
            assertFalse(conflictSync.path("result").path("clean").asBoolean());
            assertTrue(conflictSync.path("result").path("frontmatterViolationCount").asInt() >= 1);

            ObjectNode conflictsList = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/docsync/conflicts", ownerToken, null)));
            assertTrue(conflictsList.path("count").asInt() >= 1);
            JsonNode firstConflict = conflictsList.path("conflicts").get(0);
            String conflictDocId = firstConflict.path("docId").asText();

            // Resolve with discard_local
            ObjectNode resolveDiscard = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/docsync/conflicts/resolve", ownerToken,
                    "{\"docId\":" + CliJson.toJson(conflictDocId) + ",\"strategy\":\"discard_local\"}")));
            assertEquals("CLEAN", resolveDiscard.path("result").path("resultingStatus").asText());

            ObjectNode conflictsAfter = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/docsync/conflicts", ownerToken, null)));
            assertEquals(0, conflictsAfter.path("count").asInt());

            // Also verify strategy="resolve" with merged body
            ObjectNode resolveMerged = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/docsync/conflicts/resolve", ownerToken,
                    "{\"docId\":" + CliJson.toJson(conflictDocId) + ",\"strategy\":\"resolve\",\"resolvedBody\":\"Merged final prose\"}")));
            assertEquals("CLEAN", resolveMerged.path("result").path("resultingStatus").asText());

            // 5. Public ledger export + idempotent import
            ObjectNode pubExport = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/public-ledger/export", ownerToken, "{}")));
            assertTrue(pubExport.path("result").path("exportedCount").asInt() >= 1);
            assertTrue(Files.isDirectory(Paths.get(pubExport.path("publicDir").asText())));

            ObjectNode pubImport = CliJson.parseObject(assertOk(request(
                    "POST", baseUrl + "/harness/public-ledger/import", ownerToken, "{}")));
            assertFalse(pubImport.path("result").path("pausedByGitLock").asBoolean());
            assertTrue(pubImport.path("result").path("unchangedCount").asInt() >= 1);
        } finally {
            daemon.close();
        }
    }

    private Ai4jHttpDaemonServer newDaemon(Path ws, String ownerToken) throws Exception {
        Path daemonFile = tempFolder.newFolder("daemon-" + System.nanoTime()).toPath().resolve("daemon.json");
        return new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, ownerToken, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
    }

    private static Set<String> setOf(String... items) {
        return new LinkedHashSet<String>(Arrays.asList(items));
    }

    private static void assertWireContractKeys(String modelName,
                                               ObjectNode actualNode,
                                               Set<String> requiredKeys,
                                               Set<String> allowedKeys,
                                               Set<String> forbiddenKeys) {
        assertNotNull(modelName + " JSON object must not be null", actualNode);
        Set<String> actualKeys = new LinkedHashSet<String>();
        Iterator<String> it = actualNode.fieldNames();
        while (it.hasNext()) {
            actualKeys.add(it.next());
        }
        for (String req : requiredKeys) {
            assertTrue(modelName + " missing expected wire key '" + req + "' (actual=" + actualKeys + ")",
                    actualKeys.contains(req));
        }
        for (String key : actualKeys) {
            assertTrue(modelName + " emitted unexpected wire key '" + key + "' not in TS contract " + allowedKeys,
                    allowedKeys.contains(key));
        }
        for (String bad : forbiddenKeys) {
            assertFalse(modelName + " must not emit drifted legacy key '" + bad + "'",
                    actualKeys.contains(bad));
        }
    }

    private static String assertOk(HttpRes res) {
        assertEquals("Expected HTTP 200 but got " + res.status + ": " + res.body, 200, res.status);
        return res.body;
    }

    private static String enc(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static HttpRes request(String method, String url, String bearerToken, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
        return new HttpRes(status, body);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static final class HttpRes {
        final int status;
        final String body;

        HttpRes(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}
