package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MockMvc contract tests for Hub shared knowledge ledger endpoints ({@code POST /escalations},
 * {@code Facts}, {@code Decisions}, {@code ReadSet}) and task-package document synchronization
 * over the tenant-isolated Harness ledger.
 */
public class HarnessCenterSharedLedgerMockMvcTest {

    private HarnessCollaborationTestFixture fixture;
    private String adminAToken;
    private String adminBToken;

    @Before
    public void setUp() throws Exception {
        fixture = new HarnessCollaborationTestFixture();
        adminAToken = fixture.registerUser("tenant-a", "alice", "user-alice", TenantRole.TENANT_ADMIN);
        adminBToken = fixture.registerUser("tenant-b", "carol", "user-carol", TenantRole.TENANT_ADMIN);
        fixture.createWorkAndTask("tenant-a", "work-ledger-1", "task-ledger-1", "repo/ledger");
        fixture.createWorkAndTask("tenant-a", "work-ledger-2", "task-ledger-2", "repo/ledger");
        fixture.createWorkAndTask("tenant-a", "work-esc-1", "task-esc-1", "repo/ledger");
        fixture.createExecution("tenant-a", "exe-ledger-1", "task-ledger-1", "repo/ledger");
    }

    @After
    public void tearDown() throws Exception {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void escalationFactDecisionReadSetRoundTripAndTenantIsolation() throws Exception {
        // ---- POST /escalations ----
        Map<String, Object> escalationReq = new LinkedHashMap<String, Object>();
        escalationReq.put("taskId", "task-esc-1");
        escalationReq.put("question", "Which rollout strategy should we choose?");
        escalationReq.put("options", new ArrayList<String>(Arrays.asList("canary", "full")));
        escalationReq.put("recommend", "canary");
        escalationReq.put("reason", "Lower blast radius");
        MvcResult escRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/escalations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-esc-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(escalationReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> escBody = fixture.json(escRes);
        Assert.assertEquals(Boolean.FALSE, escBody.get("idempotentReplay"));
        String escalationId = String.valueOf(escBody.get("escalationId"));
        Assert.assertNotNull(escalationId);
        Assert.assertEquals("OPEN", escBody.get("status"));

        MvcResult escReplay = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/escalations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-esc-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(escalationReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> escReplayBody = fixture.json(escReplay);
        Assert.assertEquals(Boolean.TRUE, escReplayBody.get("idempotentReplay"));
        Assert.assertEquals(escalationId, escReplayBody.get("escalationId"));

        MvcResult escGet = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/escalations/" + escalationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(escalationId, fixture.json(escGet).get("escalationId"));

        MvcResult escList = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/escalations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("scope", "repo/ledger"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(1, ((List<Object>) fixture.json(escList).get("items")).size());

        // Tenant B cannot read Tenant A escalation.
        fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/escalations/" + escalationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound());
        MvcResult escListB = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/escalations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken)
                        .param("scope", "repo/ledger"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(0, ((List<Object>) fixture.json(escListB).get("items")).size());

        // Zero-Credential negative control on escalation payload.
        String syntheticKey = "sk-" + "test-" + "abcdef1234567890";
        Map<String, Object> secretEsc = new LinkedHashMap<String, Object>(escalationReq);
        secretEsc.put("question", "Use token " + syntheticKey + "?");
        MvcResult secretEscRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/escalations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-esc-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(secretEsc)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION,
                fixture.json(secretEscRes).get("errorCode"));

        // ---- Facts write/read ----
        Map<String, Object> factReq = new LinkedHashMap<String, Object>();
        factReq.put("factId", "fact-ledger-1");
        factReq.put("taskId", "task-ledger-1");
        factReq.put("scopeKey", "repo/ledger");
        factReq.put("statement", "PostgreSQL enforces tenant isolation via FORCE RLS");
        factReq.put("source", "integration-test");
        factReq.put("confidence", "high");
        MvcResult factRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/facts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-fact-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(factReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> factBody = fixture.json(factRes);
        Assert.assertEquals(Boolean.FALSE, factBody.get("idempotentReplay"));
        Assert.assertEquals("fact-ledger-1", factBody.get("factId"));

        MvcResult factReplay = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/facts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-fact-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(factReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, fixture.json(factReplay).get("idempotentReplay"));

        MvcResult factGet = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/facts/fact-ledger-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("fact-ledger-1", fixture.json(factGet).get("factId"));

        MvcResult factList = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/facts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("scope", "repo/ledger"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(1, ((List<Object>) fixture.json(factList).get("items")).size());

        // Tenant B isolation for facts.
        fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/facts/fact-ledger-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound());
        MvcResult factListB = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/facts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken)
                        .param("scope", "repo/ledger"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(0, ((List<Object>) fixture.json(factListB).get("items")).size());

        Map<String, Object> secretFact = new LinkedHashMap<String, Object>(factReq);
        secretFact.put("factId", "fact-secret");
        secretFact.put("statement", "Leaked credential " + syntheticKey);
        MvcResult secretFactRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/facts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-fact-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(secretFact)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION,
                fixture.json(secretFactRes).get("errorCode"));

        // ---- Decisions write/read/resolve ----
        Map<String, Object> decisionReq = new LinkedHashMap<String, Object>();
        decisionReq.put("decisionId", "decision-ledger-1");
        decisionReq.put("taskId", "task-ledger-1");
        decisionReq.put("scopeKey", "repo/ledger");
        decisionReq.put("question", "Should facts be stored in the Hub ledger?");
        decisionReq.put("chosen", "central-hub-ledger");
        decisionReq.put("rejected", new ArrayList<String>(Arrays.asList("git-commits", "local-only")));
        decisionReq.put("rationale", "Single source of truth for multi-machine collaboration");
        decisionReq.put("factIds", new ArrayList<String>(Arrays.asList("fact-ledger-1")));
        MvcResult decisionRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/decisions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-decision-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(decisionReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> decisionBody = fixture.json(decisionRes);
        Assert.assertEquals(Boolean.FALSE, decisionBody.get("idempotentReplay"));
        Assert.assertEquals("decision-ledger-1", decisionBody.get("decisionId"));

        MvcResult decisionGet = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/decisions/decision-ledger-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("decision-ledger-1", fixture.json(decisionGet).get("decisionId"));

        MvcResult decisionList = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/decisions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("scope", "repo/ledger"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(1, ((List<Object>) fixture.json(decisionList).get("items")).size());

        fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/decisions/decision-ledger-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound());

        MvcResult resolveRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/decisions/decision-ledger-1/resolve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-decision-resolve-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\",\"rationale\":\"Verified by team\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("ACCEPTED", fixture.json(resolveRes).get("status"));

        // ---- ReadSet record / list / reconfirm ----
        Map<String, Object> factReadReq = new LinkedHashMap<String, Object>();
        factReadReq.put("entityKind", "FACT");
        factReadReq.put("entityId", "fact-ledger-1");
        MvcResult factReadRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions/exe-ledger-1/read-set")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-readset-fact-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(factReadReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("FACT", fixture.json(factReadRes).get("entityKind"));

        Map<String, Object> decisionReadReq = new LinkedHashMap<String, Object>();
        decisionReadReq.put("executionId", "exe-ledger-1");
        decisionReadReq.put("kind", "DECISION");
        decisionReadReq.put("entityId", "decision-ledger-1");
        fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/read-set")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-readset-decision-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(decisionReadReq)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        MvcResult readSetRes = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/executions/exe-ledger-1/read-set")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Integer.valueOf(2), Integer.valueOf(((Number) fixture.json(readSetRes).get("count")).intValue()));

        fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/facts/fact-ledger-1/invalidate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-fact-invalidate-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"superseded by newer benchmark\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Map<String, Object> reconfirmReq = new LinkedHashMap<String, Object>();
        reconfirmReq.put("entityIds", new ArrayList<String>(Arrays.asList("fact-ledger-1")));
        reconfirmReq.put("note", "observed invalidation and confirmed");
        MvcResult reconfirmRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/executions/exe-ledger-1/read-set/reconfirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-readset-reconfirm-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(reconfirmReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> reconfirmBody = fixture.json(reconfirmRes);
        Assert.assertEquals(Integer.valueOf(1), Integer.valueOf(((Number) reconfirmBody.get("count")).intValue()));
        List<Map<String, Object>> entries = (List<Map<String, Object>>) reconfirmBody.get("entries");
        Assert.assertEquals(Boolean.FALSE, entries.get(0).get("observedValid"));
        Assert.assertTrue(((Number) entries.get(0).get("reconfirmedAtEpochMs")).longValue() > 0L);

        fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/executions/exe-ledger-1/read-set")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void taskPackageDocsSupportBidirectionalSyncOptimisticConcurrencyAndCredentialGuard() throws Exception {
        String planContent = "# Task Plan\n\n- step one\n- step two\n";
        Map<String, Object> putPlan = new LinkedHashMap<String, Object>();
        putPlan.put("content", planContent);
        putPlan.put("comment", "initial plan");
        MvcResult putRes = fixture.mockMvc.perform(MockMvcRequestBuilders.put("/api/harness/tasks/task-ledger-1/docs/task_plan.md")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-doc-plan-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(putPlan)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> putBody = fixture.json(putRes);
        Assert.assertEquals(Boolean.FALSE, putBody.get("idempotentReplay"));
        Assert.assertEquals(Boolean.TRUE, putBody.get("changed"));
        Assert.assertEquals(Long.valueOf(1L), Long.valueOf(((Number) putBody.get("revision")).longValue()));
        String planSha = String.valueOf(putBody.get("sha256"));
        Assert.assertEquals(64, planSha.length());

        MvcResult putReplay = fixture.mockMvc.perform(MockMvcRequestBuilders.put("/api/harness/tasks/task-ledger-1/docs/task_plan.md")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-doc-plan-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(putPlan)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, fixture.json(putReplay).get("idempotentReplay"));

        // GET round trip returns exact content + revision + sha256.
        MvcResult getRes = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks/task-ledger-1/docs/task_plan.md")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> getBody = fixture.json(getRes);
        Assert.assertEquals(planContent, getBody.get("content"));
        Assert.assertEquals(planSha, getBody.get("sha256"));
        Assert.assertEquals(Long.valueOf(1L), Long.valueOf(((Number) getBody.get("revision")).longValue()));

        MvcResult listRes = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks/task-ledger-1/docs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        List<Map<String, Object>> docs = (List<Map<String, Object>>) fixture.json(listRes).get("documents");
        Assert.assertEquals(1, docs.size());
        Assert.assertEquals("task_plan.md", docs.get(0).get("docName"));

        // Optimistic concurrency: matching base advances revision, stale base conflicts 409.
        Map<String, Object> updatePlan = new LinkedHashMap<String, Object>();
        updatePlan.put("content", planContent + "- step three\n");
        updatePlan.put("expectedSha256", planSha);
        MvcResult updateRes = fixture.mockMvc.perform(MockMvcRequestBuilders.put("/api/harness/tasks/task-ledger-1/docs/task_plan.md")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-doc-plan-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(updatePlan)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Long.valueOf(2L),
                Long.valueOf(((Number) fixture.json(updateRes).get("revision")).longValue()));

        Map<String, Object> stalePlan = new LinkedHashMap<String, Object>();
        stalePlan.put("content", "# Stale overwrite\n");
        stalePlan.put("expectedSha256", planSha);
        MvcResult staleRes = fixture.mockMvc.perform(MockMvcRequestBuilders.put("/api/harness/tasks/task-ledger-1/docs/task_plan.md")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-doc-plan-3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(stalePlan)))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals(HarnessCenterProtocolSupport.ERROR_TASK_DOC_CONFLICT,
                fixture.json(staleRes).get("errorCode"));

        // Bidirectional sync: PUSH progress.md, NO_OP duplicate, PULL readback, stale PUSH conflict.
        Map<String, Object> pushProgress = new LinkedHashMap<String, Object>();
        pushProgress.put("direction", "PUSH");
        pushProgress.put("content", "## Progress\n- completed item one\n");
        MvcResult pushRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-ledger-1/docs/progress.md/sync")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-doc-progress-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(pushProgress)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> pushBody = fixture.json(pushRes);
        Assert.assertEquals("PUSHED", pushBody.get("direction"));
        Assert.assertEquals(Boolean.TRUE, pushBody.get("changed"));
        String progressSha = String.valueOf(pushBody.get("sha256"));

        Map<String, Object> noOpProgress = new LinkedHashMap<String, Object>(pushProgress);
        noOpProgress.put("baseSha256", progressSha);
        MvcResult noOpRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-ledger-1/docs/progress.md/sync")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-doc-progress-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(noOpProgress)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> noOpBody = fixture.json(noOpRes);
        Assert.assertEquals("NO_OP", noOpBody.get("direction"));
        Assert.assertEquals(Boolean.FALSE, noOpBody.get("changed"));

        Map<String, Object> pullProgress = new LinkedHashMap<String, Object>();
        pullProgress.put("direction", "PULL");
        MvcResult pullRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-ledger-1/docs/progress.md/sync")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-doc-progress-3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(pullProgress)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> pullBody = fixture.json(pullRes);
        Assert.assertEquals("PULLED", pullBody.get("direction"));
        Assert.assertEquals("## Progress\n- completed item one\n", pullBody.get("content"));

        Map<String, Object> stalePush = new LinkedHashMap<String, Object>();
        stalePush.put("content", "## Progress\n- conflicting local edit\n");
        stalePush.put("baseSha256", "0000000000000000000000000000000000000000000000000000000000000000");
        fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-ledger-1/docs/progress.md/sync")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-doc-progress-4")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(stalePush)))
                .andExpect(MockMvcResultMatchers.status().isConflict());

        // Invalid doc name rejected; Zero-Credential guard rejects secret in doc body.
        fixture.mockMvc.perform(MockMvcRequestBuilders.put("/api/harness/tasks/task-ledger-1/docs/README.md")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-doc-bad-name")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"nope\"}"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());

        String syntheticKey = "ghp_" + "abcdefghijklmnopqrstuvwxyz0123456789";
        Map<String, Object> secretDoc = new LinkedHashMap<String, Object>();
        secretDoc.put("content", "closeout with leaked token " + syntheticKey);
        MvcResult secretDocRes = fixture.mockMvc.perform(MockMvcRequestBuilders.put("/api/harness/tasks/task-ledger-1/docs/closeout.md")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-doc-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(secretDoc)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION,
                fixture.json(secretDocRes).get("errorCode"));

        // Missing doc -> 404; tenant-b cannot read tenant-a docs.
        fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks/task-ledger-1/docs/closeout.md")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound());
        fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks/task-ledger-1/docs/task_plan.md")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken))
                .andExpect(MockMvcResultMatchers.status().isNotFound());
    }
}
