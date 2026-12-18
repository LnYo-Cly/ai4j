package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MockMvc contract tests for {@link HarnessCenterContinuationAndAuditController}:
 * cross-machine checkpoint/handoff/accept lease transfer and epoch fencing, offline
 * 15-minute L1 takeover gates (offline threshold, humanConfirmed, stale epoch),
 * pure-offline delivery certificate export + verification without database access,
 * and same-branch/same-PR rework dispatch with a three-round convergence circuit breaker.
 */
public class HarnessCenterContinuationAndAuditControllerTest {

    private static final String TENANT_A = "tenant-a";
    private static final long OFFLINE_THRESHOLD_MS = 15L * 60L * 1000L;

    private Path tempDir;
    private DataSource dataSource;
    private JdbcHarnessStore store;
    private HarnessCommandGateway gateway;
    private HarnessAuthorizer authorizer;
    private HarnessCenterSseHub sseHub;
    private TestIdp idp;
    private MockMvc mockMvc;
    private String ownerAToken;
    private String ownerBToken;
    private boolean gatewayClosed;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-cont-audit-");
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:ai4j_cont_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        this.dataSource = ds;
        AiHarnessProperties properties = new AiHarnessProperties();
        properties.setMode("center");
        properties.setHarnessId("center-cont");
        properties.setMultiTenant(true);
        properties.getWeb().setEnabled(true);
        properties.getWeb().setBasePath("/api/harness");
        this.store = JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .harnessId("center-cont")
                .requireTenantContext(true)
                .autoInitializeSchema(true)
                .build();
        this.gateway = new HarnessCommandGateway(
                store, HarnessContract.builder().build(), HarnessActor.agent("center-cont"));
        this.authorizer = KernelGovernanceGuard.wrap(
                new JdbcRbacAuthorizer(dataSource, HarnessSqlDialect.detect(dataSource), true, true));
        this.sseHub = new HarnessCenterSseHub(0L);
        this.idp = new TestIdp();
        HarnessCenterContinuationAndAuditController controller = new HarnessCenterContinuationAndAuditController(
                gateway, null, properties, sseHub, null, authorizer,
                Collections.<IdentityProvider>singletonList(idp),
                Collections.<DirectoryResolver>emptyList(), null, null);
        this.mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();
        this.ownerAToken = idp.registerAndLogin(TENANT_A, "owner-a", "user-owner-a", TenantRole.WORK_OWNER);
        this.ownerBToken = idp.registerAndLogin(TENANT_A, "owner-b", "user-owner-b", TenantRole.WORK_OWNER);
    }

    @After
    public void tearDown() throws Exception {
        TenantContext.clear();
        AuthContext.clear();
        if (!gatewayClosed && gateway != null) {
            try {
                gateway.close();
            } catch (Exception ignored) {
                // best-effort close
            }
        }
        if (sseHub != null) {
            sseHub.destroy();
        }
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir).sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best-effort cleanup
                }
            });
        }
    }

    @Test
    public void checkpointHandoffAcceptAtomicallyTransfersLeaseAndIncrementsEpoch() throws Exception {
        createTaskAndExecution("repo/a", "task-handoff-1", "exe-handoff-1", "user-owner-a");

        Map<String, Object> checkpoint = new LinkedHashMap<String, Object>();
        checkpoint.put("executionId", "exe-handoff-1");
        checkpoint.put("expectedStewardshipEpoch", Long.valueOf(0L));
        checkpoint.put("branchName", "task/handoff-1");
        checkpoint.put("baseCommitSha", "base111");
        checkpoint.put("wipCommitSha", "wip111");
        checkpoint.put("summary", "Checkpointed WIP");
        MvcResult cpRes = postJson("/api/harness/peers/checkpoint", ownerAToken, checkpoint);
        Assert.assertEquals(200, cpRes.getResponse().getStatus());
        Map<String, Object> cpPacket = asMap(json(cpRes).get("packet"));
        Assert.assertEquals("CHECKPOINTED", cpPacket.get("status"));
        Assert.assertEquals(1L, asLong(cpPacket.get("stewardshipEpoch")));
        Assert.assertEquals("task/handoff-1", cpPacket.get("branchName"));

        Map<String, Object> handoff = new LinkedHashMap<String, Object>();
        handoff.put("executionId", "exe-handoff-1");
        handoff.put("expectedStewardshipEpoch", Long.valueOf(1L));
        handoff.put("toActor", "owner:user-owner-b");
        handoff.put("toNodeId", "node-b");
        handoff.put("branchName", "task/handoff-1");
        handoff.put("wipCommitSha", "wip222");
        handoff.put("summary", "Handing over to machine B");
        MvcResult hoRes = postJson("/api/harness/peers/handoff", ownerAToken, handoff);
        Assert.assertEquals(200, hoRes.getResponse().getStatus());
        Map<String, Object> hoPacket = asMap(json(hoRes).get("packet"));
        Assert.assertEquals("HANDOFF_PENDING", hoPacket.get("status"));
        Assert.assertEquals(2L, asLong(hoPacket.get("stewardshipEpoch")));
        String packetId = String.valueOf(hoPacket.get("packetId"));
        Assert.assertNotNull(packetId);

        // Stale stewardshipEpoch write is fenced (409 STEWARDSHIP_EPOCH_FENCED).
        Map<String, Object> staleHandoff = new LinkedHashMap<String, Object>(handoff);
        staleHandoff.put("expectedStewardshipEpoch", Long.valueOf(0L));
        MvcResult staleRes = postJson("/api/harness/peers/handoff", ownerAToken, staleHandoff);
        Assert.assertEquals(409, staleRes.getResponse().getStatus());
        Assert.assertEquals("STEWARDSHIP_EPOCH_FENCED", json(staleRes).get("errorCode"));

        Map<String, Object> accept = new LinkedHashMap<String, Object>();
        accept.put("packetId", packetId);
        accept.put("expectedStewardshipEpoch", Long.valueOf(2L));
        accept.put("workerId", "worker-b");
        accept.put("targetNodeId", "node-b");
        MvcResult accRes = postJson("/api/harness/peers/accept", ownerBToken, accept);
        Assert.assertEquals(200, accRes.getResponse().getStatus());
        Map<String, Object> accPacket = asMap(json(accRes).get("packet"));
        Assert.assertEquals("ACCEPTED", accPacket.get("status"));
        Assert.assertEquals(3L, asLong(accPacket.get("stewardshipEpoch")));
        Assert.assertEquals("worker-b", accPacket.get("workerId"));
        Assert.assertNotNull(accPacket.get("leaseId"));
        Assert.assertTrue(asLong(accPacket.get("fencingToken")) >= 1L);

        try (TenantContext.Scope ignored = TenantContext.open(TENANT_A)) {
            ExecutionRecord exec = gateway.getExecution("exe-handoff-1");
            Assert.assertNotNull(exec);
            Assert.assertEquals("worker-b", exec.getWorkerId());
            Assert.assertEquals(accPacket.get("leaseId"), exec.getLeaseId());
            Assert.assertEquals("node-b", exec.getAssignedNodeId());
        }

        MvcResult listRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/peers/packets")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAToken)
                        .param("executionId", "exe-handoff-1"))
                .andReturn();
        Assert.assertEquals(200, listRes.getResponse().getStatus());
        Map<String, Object> listBody = json(listRes);
        Assert.assertEquals(2, ((Number) listBody.get("count")).intValue());
    }

    @Test
    public void takeoverRejectsOfflineBelowThresholdUnconfirmedAndStaleEpoch() throws Exception {
        createTaskAndExecution("repo/a", "task-takeover-1", "exe-takeover-1", "user-owner-a");
        Map<String, Object> checkpoint = new LinkedHashMap<String, Object>();
        checkpoint.put("executionId", "exe-takeover-1");
        checkpoint.put("expectedStewardshipEpoch", Long.valueOf(0L));
        checkpoint.put("wipCommitSha", "wip-t1");
        checkpoint.put("summary", "Checkpoint before offline");
        MvcResult cpRes = postJson("/api/harness/peers/checkpoint", ownerAToken, checkpoint);
        Assert.assertEquals(200, cpRes.getResponse().getStatus());

        // Negative control 1: fresh (online) execution cannot be force-taken over.
        Map<String, Object> freshTakeover = new LinkedHashMap<String, Object>();
        freshTakeover.put("executionId", "exe-takeover-1");
        freshTakeover.put("expectedStewardshipEpoch", Long.valueOf(1L));
        freshTakeover.put("humanConfirmed", Boolean.TRUE);
        freshTakeover.put("reason", "Too early");
        MvcResult freshRes = postJson("/api/harness/peers/takeover", ownerAToken, freshTakeover);
        Assert.assertEquals(409, freshRes.getResponse().getStatus());
        Assert.assertEquals("OFFLINE_THRESHOLD_NOT_MET", json(freshRes).get("errorCode"));

        // Age the execution beyond the 15-minute offline threshold.
        ageExecution("exe-takeover-1", OFFLINE_THRESHOLD_MS + 60_000L);

        // Negative control 2: missing humanConfirmed=true L1 confirmation.
        Map<String, Object> unconfirmed = new LinkedHashMap<String, Object>(freshTakeover);
        unconfirmed.put("humanConfirmed", Boolean.FALSE);
        MvcResult unconfirmedRes = postJson("/api/harness/peers/takeover", ownerAToken, unconfirmed);
        Assert.assertEquals(400, unconfirmedRes.getResponse().getStatus());
        Assert.assertEquals("HUMAN_CONFIRMATION_REQUIRED", json(unconfirmedRes).get("errorCode"));

        // Negative control 3: stale stewardshipEpoch is fenced.
        Map<String, Object> staleEpoch = new LinkedHashMap<String, Object>(freshTakeover);
        staleEpoch.put("expectedStewardshipEpoch", Long.valueOf(0L));
        MvcResult staleRes = postJson("/api/harness/peers/takeover", ownerBToken, staleEpoch);
        Assert.assertEquals(409, staleRes.getResponse().getStatus());
        Assert.assertEquals("STEWARDSHIP_EPOCH_FENCED", json(staleRes).get("errorCode"));

        // Positive control: offline >= 15m + humanConfirmed + valid epoch succeeds and increments epoch.
        Map<String, Object> takeover = new LinkedHashMap<String, Object>();
        takeover.put("executionId", "exe-takeover-1");
        takeover.put("expectedStewardshipEpoch", Long.valueOf(1L));
        takeover.put("humanConfirmed", Boolean.TRUE);
        takeover.put("reason", "Operator takeover after disconnect");
        takeover.put("newWorkerId", "rescue-worker");
        MvcResult okRes = postJson("/api/harness/peers/takeover", ownerBToken, takeover);
        Assert.assertEquals(200, okRes.getResponse().getStatus());
        Map<String, Object> okBody = json(okRes);
        Map<String, Object> packet = asMap(okBody.get("packet"));
        Assert.assertEquals("TAKEN_OVER", packet.get("status"));
        Assert.assertEquals(2L, asLong(packet.get("stewardshipEpoch")));
        Assert.assertNotNull(packet.get("leaseId"));
        Map<String, Object> confirmedBy = asMap(packet.get("confirmedByHuman"));
        Assert.assertEquals("owner", confirmedBy.get("kind"));
        Assert.assertEquals("user-owner-b", confirmedBy.get("id"));

        // Old steward is fenced out: non-steward checkpoint rejected (403).
        Map<String, Object> oldStewardWrite = new LinkedHashMap<String, Object>();
        oldStewardWrite.put("executionId", "exe-takeover-1");
        oldStewardWrite.put("expectedStewardshipEpoch", Long.valueOf(2L));
        oldStewardWrite.put("wipCommitSha", "wip-old");
        oldStewardWrite.put("summary", "Stale steward write");
        MvcResult oldStewardRes = postJson("/api/harness/peers/checkpoint", ownerAToken, oldStewardWrite);
        Assert.assertEquals(403, oldStewardRes.getResponse().getStatus());
        Assert.assertEquals("STEWARD_OWNERSHIP_REQUIRED", json(oldStewardRes).get("errorCode"));

        // New steward writing with a stale stewardshipEpoch is fenced (409).
        Map<String, Object> staleStewardWrite = new LinkedHashMap<String, Object>(oldStewardWrite);
        staleStewardWrite.put("expectedStewardshipEpoch", Long.valueOf(1L));
        MvcResult staleStewardRes = postJson("/api/harness/peers/checkpoint", ownerBToken, staleStewardWrite);
        Assert.assertEquals(409, staleStewardRes.getResponse().getStatus());
        Assert.assertEquals("STEWARDSHIP_EPOCH_FENCED", json(staleStewardRes).get("errorCode"));
    }

    @Test
    public void issuesAndVerifiesDeliveryCertificateOfflineWithoutDatabaseAccess() throws Exception {
        createTaskAndExecution("repo/a", "task-cert-1", "exe-cert-1", "user-owner-a");
        try (TenantContext.Scope ignored = TenantContext.open(TENANT_A)) {
            HarnessActor ownerA = HarnessActor.owner("user-owner-a");
            ExecutionRecord exec = gateway.getExecution("exe-cert-1");
            gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId("exe-cert-1")
                    .leaseId(exec.getLeaseId())
                    .fencingToken(exec.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("Delivered")
                    .build());
            io.github.lnyocly.ai4j.harness.EvidenceRecord ev = gateway.recordEvidence(
                    io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec.builder()
                            .scopeKey("repo/a")
                            .taskId("task-cert-1")
                            .executionId("exe-cert-1")
                            .kind("test")
                            .summary("unit tests green")
                            .build(), ownerA);
            SubmissionRecord submission = gateway.submitTask("task-cert-1", "exe-cert-1",
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Ready for audit certificate")
                            .evidenceIds(Collections.singletonList(ev.getEvidenceId()))
                            .build(), ownerA);
            Assert.assertNotNull(submission);
            HarnessActor ownerB = HarnessActor.owner("user-owner-b");
            gateway.recordAcceptance(
                    io.github.lnyocly.ai4j.harness.AcceptanceRecord.builder()
                            .acceptanceId("acc-cert-1")
                            .taskId("task-cert-1")
                            .executionId("exe-cert-1")
                            .submissionId(submission.getSubmissionId())
                            .checkId("unit-test")
                            .status(io.github.lnyocly.ai4j.harness.HarnessAcceptanceStatus.PASS)
                            .summary("all checks passed")
                            .evaluatedAtEpochMs(System.currentTimeMillis())
                            .build(), ownerB);
            gateway.reviewSubmission(submission.getSubmissionId(),
                    io.github.lnyocly.ai4j.harness.ReviewVerdict.APPROVED, "LGTM", "Independent review approved", ownerB);
            gateway.completeTask("task-cert-1", submission.getSubmissionId(), ownerB);
        }

        Map<String, Object> exportReq = new LinkedHashMap<String, Object>();
        exportReq.put("afterSeq", Long.valueOf(0L));
        exportReq.put("limit", Integer.valueOf(500));
        MvcResult exportRes = postJson("/api/harness/audit/export", ownerAToken, exportReq);
        Assert.assertEquals(200, exportRes.getResponse().getStatus());
        Map<String, Object> exportBody = json(exportRes);
        Object manifestObj = exportBody.get("manifest");
        Assert.assertNotNull(manifestObj);

        Map<String, Object> issueReq = new LinkedHashMap<String, Object>();
        issueReq.put("taskId", "task-cert-1");
        issueReq.put("manifest", manifestObj);
        MvcResult issueRes = postJson("/api/harness/audit/certificate", ownerAToken, issueReq);
        Assert.assertEquals(200, issueRes.getResponse().getStatus());
        Map<String, Object> issueBody = json(issueRes);
        Map<String, Object> cert = asMap(issueBody.get("certificate"));
        Assert.assertNotNull(cert);
        Assert.assertEquals("task-cert-1", cert.get("taskId"));

        // Close the gateway/DB completely before invoking /audit/verify to prove pure-offline verification.
        gateway.close();
        gatewayClosed = true;

        Map<String, Object> verifyReq = new LinkedHashMap<String, Object>();
        verifyReq.put("certificate", cert);
        verifyReq.put("manifest", manifestObj);
        MvcResult verifyRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/audit/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(verifyReq)))
                .andReturn();
        Assert.assertEquals(200, verifyRes.getResponse().getStatus());
        Map<String, Object> verifyBody = json(verifyRes);
        Assert.assertEquals(Boolean.TRUE, verifyBody.get("valid"));
        Assert.assertEquals(Boolean.TRUE, verifyBody.get("certificateVerified"));
    }

    @Test
    public void dispatchesReworkOnSameBranchAndTripsCircuitBreakerAfterThreeNonConvergentRounds() throws Exception {
        createTaskAndExecution("repo/a", "task-rw-1", "exe-rw-1", "user-owner-a");

        Map<String, Object> finding = new LinkedHashMap<String, Object>();
        finding.put("findingId", "f-1");
        finding.put("severity", "ERROR");
        finding.put("summary", "Fix edge-case null dereference");
        finding.put("location", "Handler.java:42");
        finding.put("blocking", Boolean.TRUE);

        Map<String, Object> req = new LinkedHashMap<String, Object>();
        req.put("verdict", "CHANGES_REQUESTED");
        req.put("branchName", "task/rw-1");
        req.put("prUrl", "https://github.com/org/repo/pull/55");
        req.put("headCommitSha", "sha-stuck");
        req.put("baseCommitSha", "base-1");
        req.put("originMainHeadSha", "main-2");
        req.put("findings", Collections.singletonList(finding));

        MvcResult r1 = postJson("/api/harness/tasks/task-rw-1/rework", ownerAToken, req);
        Assert.assertEquals(200, r1.getResponse().getStatus());
        Map<String, Object> b1 = json(r1);
        Assert.assertEquals(Boolean.TRUE, b1.get("dispatchAllowed"));
        Assert.assertEquals(Boolean.TRUE, b1.get("rebaseRequired"));
        Assert.assertEquals("task/rw-1", b1.get("branchName"));

        // Duplicate branch attempt rejected with 409 REWORK_BRANCH_REUSE_REQUIRED.
        Map<String, Object> dupBranch = new LinkedHashMap<String, Object>(req);
        dupBranch.put("branchName", "task/rw-new");
        MvcResult dupRes = postJson("/api/harness/tasks/task-rw-1/rework", ownerAToken, dupBranch);
        Assert.assertEquals(409, dupRes.getResponse().getStatus());
        Assert.assertEquals("REWORK_BRANCH_REUSE_REQUIRED", json(dupRes).get("errorCode"));

        // Exhaust return budget (default 3 rounds) -> 409 circuitOpen=true + humanEscalationRequired=true.
        Assert.assertEquals(200, postJson("/api/harness/tasks/task-rw-1/rework", ownerAToken, req).getResponse().getStatus());
        Assert.assertEquals(200, postJson("/api/harness/tasks/task-rw-1/rework", ownerAToken, req).getResponse().getStatus());
        MvcResult tripped = postJson("/api/harness/tasks/task-rw-1/rework", ownerAToken, req);
        Assert.assertEquals(409, tripped.getResponse().getStatus());
        Map<String, Object> trippedBody = json(tripped);
        Assert.assertEquals(Boolean.TRUE, trippedBody.get("circuitOpen"));
        Assert.assertEquals(Boolean.TRUE, trippedBody.get("humanEscalationRequired"));
        Assert.assertNotNull(trippedBody.get("escalationId"));
    }

    // ---- Helpers ----

    private void createTaskAndExecution(String scopeKey, String taskId, String executionId, String ownerId) {
        try (TenantContext.Scope ignored = TenantContext.open(TENANT_A)) {
            HarnessActor owner = HarnessActor.owner(ownerId);
            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId(taskId)
                    .scopeKey(scopeKey)
                    .title("Task " + taskId)
                    .goal("Deliver " + taskId)
                    .build(), owner);
            gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId(executionId)
                    .taskId(taskId)
                    .scopeKey(scopeKey)
                    .agentId(ownerId)
                    .targetNodeId("node-a")
                    .build(), owner);
            ExecutionRecord execution = gateway.claimExecution(executionId, ownerId, 60_000L);
            Assert.assertEquals(ExecutionStatus.RUNNING, execution.getStatus());
        }
    }

    private void ageExecution(String executionId, long ageMillis) {
        final long past = System.currentTimeMillis() - ageMillis;
        try (TenantContext.Scope ignored = TenantContext.open(TENANT_A)) {
            gateway.incrementalStore().inWriteTransaction(ctx -> {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_EXECUTION, executionId);
                Assert.assertNotNull(row);
                ExecutionRecord rec = row.decode(ExecutionRecord.class);
                rec.setUpdatedAtEpochMs(past);
                HarnessEntityRecord updated = HarnessEntityIndex.fromExecution(
                        ctx.getTenantId(), ctx.getHarnessId(), rec);
                updated.setEntityVersion(row.getEntityVersion() + 1L);
                ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                return null;
            });
        }
    }

    private MvcResult postJson(String uri, String token, Map<String, Object> body) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.post(uri)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT_A)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(body)))
                .andReturn();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(MvcResult res) throws Exception {
        return HarnessJson.parseMap(new String(res.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    private static long asLong(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : Long.parseLong(String.valueOf(value));
    }

    private static final class TestIdp implements IdentityProvider {
        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        String registerAndLogin(String tenantId, String displayName, String principalId, TenantRole role) {
            String token = "tok-" + UUID.randomUUID().toString().replace("-", "");
            tokens.put(token, AuthPrincipal.builder()
                    .tenantId(tenantId)
                    .principalId(principalId)
                    .displayName(displayName)
                    .authProvider("test")
                    .roles(Collections.singleton(role))
                    .build());
            return token;
        }

        @Override public String providerId() { return "test"; }
        @Override public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder().providerId("test").displayName("Test").build();
        }
        @Override public AuthSession authenticate(AuthCredentials c) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS, "unsupported");
        }
        @Override public AuthPrincipal verifyToken(String token) { return tokens.get(token); }
        @Override public void revokeToken(String token) { tokens.remove(token); }
        @Override public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) { }
    }
}
