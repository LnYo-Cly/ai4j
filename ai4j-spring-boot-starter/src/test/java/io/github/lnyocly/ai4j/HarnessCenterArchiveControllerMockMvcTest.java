package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessColdArchiveService;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessDistillationService;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.LocalHarnessBlobStore;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Boot 2/3/4-compatible MockMvc tests for {@link HarnessCenterController} distillation and
 * cold-archive endpoints ({@code /api/v1/harness/distill}, {@code /api/v1/harness/archive},
 * {@code /api/v1/harness/archive/restore}, {@code /api/v1/harness/archives}) and strict RBAC
 * enforcement (zero {@code javax.servlet}/{@code jakarta.servlet}/{@code javax.annotation} imports).
 */
public class HarnessCenterArchiveControllerMockMvcTest {

    private JdbcHarnessStore store;
    private LocalHarnessBlobStore blobStore;
    private HarnessCommandGateway gateway;
    private HarnessCenterSseHub sseHub;
    private MockMvc mockMvc;

    private String adminAToken;
    private String ownerAToken;
    private String memberAToken;
    private String observerAToken;
    private String workerAToken;
    private String adminBToken;

    @Before
    public void setUp() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_arch_mvc_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        Path blobDir = Files.createTempDirectory("ai4j-mvc-archive-blobs-");
        this.blobStore = new LocalHarnessBlobStore(blobDir);
        this.store = JdbcHarnessStore.multiTenant(ds, "center-arch");
        this.gateway = new HarnessCommandGateway(store, new HarnessContract() {
            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }
        }, HarnessActor.agent("center-agent"));
        this.gateway.setBlobStore(blobStore);

        JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
        HarnessDistillationService distillationService = new HarnessDistillationService(store, wmStore);
        HarnessColdArchiveService coldArchiveService = new HarnessColdArchiveService(store, wmStore, blobStore, null);

        HarnessAuthorizer authorizer = KernelGovernanceGuard.wrap(
                new JdbcRbacAuthorizer(ds, HarnessSqlDialect.detect(ds), true, true));
        AiHarnessProperties props = new AiHarnessProperties();
        props.setMode("center");
        props.setHarnessId("center-arch");
        props.setMultiTenant(true);
        props.getWeb().setEnabled(true);
        this.sseHub = new HarnessCenterSseHub(0L);

        SimpleTokenIdp idp = new SimpleTokenIdp();
        this.adminAToken = idp.issue("tenant-a", "user-admin", Collections.singleton(TenantRole.TENANT_ADMIN), null);
        this.ownerAToken = idp.issue("tenant-a", "user-owner", Collections.singleton(TenantRole.WORK_OWNER), null);
        this.memberAToken = idp.issue("tenant-a", "user-member", Collections.singleton(TenantRole.MEMBER), null);
        this.observerAToken = idp.issue("tenant-a", "user-observer", Collections.singleton(TenantRole.OBSERVER), null);
        this.workerAToken = idp.issue("tenant-a", "node-worker-1", Collections.singleton(TenantRole.WORKER_NODE), "node-worker-1");
        this.adminBToken = idp.issue("tenant-b", "user-admin-b", Collections.singleton(TenantRole.TENANT_ADMIN), null);

        HarnessCenterController controller = new HarnessCenterController(
                gateway,
                new FleetCenterService(gateway),
                props,
                sseHub,
                null,
                authorizer,
                Collections.<IdentityProvider>singletonList(idp),
                null,
                null,
                null,
                wmStore,
                distillationService,
                coldArchiveService);
        this.mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();
    }

    @After
    public void tearDown() {
        sseHub.destroy();
        gateway.close();
        blobStore.close();
        Assert.assertNull(AuthContext.currentPrincipal());
        Assert.assertNull(TenantContext.currentTenantId());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void distillArchiveListRestoreAndHotCursorSkipEndToEnd() throws Exception {
        // Seed one terminal task and one active task in tenant-a.
        TenantContext.runWithTenant("tenant-a", new Runnable() {
            @Override
            public void run() {
                HarnessActor human = HarnessActor.human("user-admin");
                gateway.createTask(HarnessTaskSpec.builder()
                        .taskId("t-done").scopeKey("s1").title("Finished task").build(), human);
                ExecutionRecord exe = gateway.createExecution(HarnessExecutionSpec.builder()
                        .executionId("exe-done").taskId("t-done").build(), human);
                ExecutionRecord claimed = gateway.claimExecution(exe.getExecutionId(), "center-worker", 60_000L);
                gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                        .executionId(claimed.getExecutionId())
                        .leaseId(claimed.getLeaseId())
                        .fencingToken(claimed.getFencingToken())
                        .status(ExecutionStatus.SUCCEEDED)
                        .outputText("done")
                        .build());
                if (gateway.getTask("t-done").getStatus() == TaskStatus.PLANNED) {
                    gateway.transitionTask("t-done", TaskStatus.ACTIVE, "run", human);
                }
                SubmissionRecord sub = gateway.submitTask("t-done", exe.getExecutionId(),
                        HarnessSubmissionSpec.builder().completionClaim("done").build(),
                        HarnessActor.agent("center-worker"));
                gateway.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.APPROVED, "ok", "ok",
                        HarnessActor.human("center-reviewer"));
                gateway.completeTask("t-done", sub.getSubmissionId(), human);

                gateway.createTask(HarnessTaskSpec.builder()
                        .taskId("t-active").scopeKey("s1").title("Active task").build(), human);
                gateway.transitionTask("t-active", TaskStatus.ACTIVE, "run", human);
            }
        });

        // 1. WORK_OWNER can trigger POST /api/v1/harness/distill
        MvcResult distRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/distill")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> distBody = readJsonMap(distRes);
        Assert.assertEquals(Integer.valueOf(1), Integer.valueOf(((Number) distBody.get("distilledTasks")).intValue()));

        // 2. TENANT_ADMIN soft-archives via POST /api/v1/harness/archive
        Map<String, Object> softReq = new LinkedHashMap<String, Object>();
        softReq.put("olderThanDays", Integer.valueOf(0));
        softReq.put("purge", Boolean.FALSE);
        MvcResult softRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/archive")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(softReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> softBody = readJsonMap(softRes);
        String manifestSha = String.valueOf(softBody.get("manifestSha256"));
        Assert.assertNotNull(manifestSha);
        Assert.assertEquals(Boolean.FALSE, softBody.get("purged"));
        Assert.assertEquals(Integer.valueOf(2), Integer.valueOf(((Number) softBody.get("archivedEntities")).intValue()));

        // Hot cursor GET /api/harness/tasks skips archived t-done; includeArchived=true shows both!
        MvcResult hotTasks = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("scope", "s1"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(1, ((List<?>) readJsonMap(hotTasks).get("items")).size());

        MvcResult allTasks = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .param("scope", "s1")
                        .param("includeArchived", "true"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(2, ((List<?>) readJsonMap(allTasks).get("items")).size());

        // 3. GET /api/v1/harness/archives lists ARCHIVED entries & watermarks
        MvcResult listRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/archives")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> listBody = readJsonMap(listRes);
        Assert.assertEquals(Integer.valueOf(2), Integer.valueOf(((Number) listBody.get("count")).intValue()));
        Assert.assertFalse(((List<?>) listBody.get("watermarks")).isEmpty());

        // 4. Explicit purge via POST /api/v1/harness/archive
        Map<String, Object> purgeReq = new LinkedHashMap<String, Object>();
        purgeReq.put("manifestSha256", manifestSha);
        purgeReq.put("purge", Boolean.TRUE);
        MvcResult purgeRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/archive")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(purgeReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(Boolean.TRUE, readJsonMap(purgeRes).get("purged"));

        // 5. Restore via POST /api/v1/harness/archive/restore
        Map<String, Object> restoreReq = new LinkedHashMap<String, Object>();
        restoreReq.put("manifestSha256", manifestSha);
        MvcResult restoreRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/archive/restore")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(restoreReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> restoreBody = readJsonMap(restoreRes);
        Assert.assertEquals(Integer.valueOf(2), Integer.valueOf(((Number) restoreBody.get("restoredEntities")).intValue()));

        // Active entity archive attempt returns 409 Conflict (ARCHIVE_ACTIVE_ENTITY_DENIED).
        Map<String, Object> activeReq = new LinkedHashMap<String, Object>();
        activeReq.put("entityIds", Collections.singletonList("t-active"));
        MvcResult activeRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/archive")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(activeReq)))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals(HarnessColdArchiveService.ERROR_ARCHIVE_ACTIVE_ENTITY_DENIED,
                readJsonMap(activeRes).get("errorCode"));
    }

    @Test
    public void rbacRejectsWorkerNodeObserverMemberAndCrossTenant() throws Exception {
        String fakeSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String restoreJson = "{\"manifestSha256\":\"" + fakeSha + "\"}";

        // WORKER_NODE denied with AUTH_WORKER_PRIVILEGE_DENIED on all 4 endpoints.
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/distill")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerAToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn(),
                HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED);
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/archive")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerAToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn(),
                HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED);
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/archive/restore")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerAToken)
                        .contentType(MediaType.APPLICATION_JSON).content(restoreJson)).andReturn(),
                HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED);
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/archives")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + workerAToken)).andReturn(),
                HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED);

        // OBSERVER denied on all 4 endpoints.
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/distill")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn(),
                HarnessAuthorizationException.ERROR_FORBIDDEN);
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/archive")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn(),
                HarnessAuthorizationException.ERROR_FORBIDDEN);
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/archive/restore")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken)
                        .contentType(MediaType.APPLICATION_JSON).content(restoreJson)).andReturn(),
                HarnessAuthorizationException.ERROR_FORBIDDEN);
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/archives")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerAToken)).andReturn(),
                HarnessAuthorizationException.ERROR_FORBIDDEN);

        // MEMBER denied on all 4 endpoints (restricted strictly to TENANT_ADMIN / WORK_OWNER).
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/distill")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberAToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn(),
                HarnessAuthorizationException.ERROR_FORBIDDEN);
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/archives")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberAToken)).andReturn(),
                HarnessAuthorizationException.ERROR_FORBIDDEN);

        // Cross-tenant admin-b targeting tenant-a denied with AUTH_CROSS_TENANT_DENIED.
        assertForbiddenCode(mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/distill")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminBToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, "tenant-a")
                        .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn(),
                HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED);

        // Unauthenticated returns 401.
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/harness/archives"))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());
    }

    @Test
    public void rejectsMalformedNumericCutoffsAndMaxItemsWithBadRequest() throws Exception {
        TenantContext.runWithTenant("tenant-a", new Runnable() {
            @Override
            public void run() {
                HarnessActor human = HarnessActor.human("user-admin");
                gateway.createTask(HarnessTaskSpec.builder()
                        .taskId("t-guard").scopeKey("s1").title("Guard task").build(), human);
                gateway.transitionTask("t-guard", TaskStatus.CANCELLED, "done", human);
            }
        });

        String[] badArchivePayloads = new String[]{
                "{\"olderThanDays\":\"30d\",\"purge\":true}",
                "{\"olderThanMs\":\"not-a-number\"}",
                "{\"archivedBeforeEpochMs\":\"-100\"}",
                "{\"olderThanDays\":1.5}",
                "{\"olderThanDays\":-1}"
        };
        for (String badPayload : badArchivePayloads) {
            MvcResult res = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/archive")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminAToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(badPayload))
                    .andExpect(MockMvcResultMatchers.status().isBadRequest())
                    .andReturn();
            Assert.assertEquals("VALIDATION_ERROR", readJsonMap(res).get("errorCode"));
        }

        // Verify zero side effects: task was neither archived nor purged.
        TenantContext.runWithTenant("tenant-a", new Runnable() {
            @Override
            public void run() {
                Assert.assertNotNull("malformed cutoff must not purge t-guard",
                        gateway.getTask("t-guard"));
                Assert.assertEquals(1, gateway.listTasksPage("s1", null, null, 20).size());
            }
        });

        // Malformed maxItems on /distill returns 400.
        MvcResult badDistill = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/harness/distill")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxItems\":\"ten\"}"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        Assert.assertEquals("VALIDATION_ERROR", readJsonMap(badDistill).get("errorCode"));
    }

    private static void assertForbiddenCode(MvcResult res, String expectedCode) throws Exception {
        Assert.assertEquals(403, res.getResponse().getStatus());
        Assert.assertEquals(expectedCode, readJsonMap(res).get("errorCode"));
    }

    private static Map<String, Object> readJsonMap(MvcResult result) throws Exception {
        return HarnessJson.parseMap(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    private static final class SimpleTokenIdp implements IdentityProvider {

        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        String issue(String tenantId, String principalId, Set<TenantRole> roles, String nodeId) {
            String token = "tok-" + UUID.randomUUID().toString().replace("-", "");
            tokens.put(token, AuthPrincipal.builder()
                    .principalId(principalId)
                    .tenantId(tenantId)
                    .displayName(principalId)
                    .roles(roles)
                    .nodeId(nodeId)
                    .authProvider(providerId())
                    .build());
            return token;
        }

        @Override
        public String providerId() {
            return "test-archive-idp";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder()
                    .providerId(providerId())
                    .displayName("Test Archive IDP")
                    .multiTenantSupported(true)
                    .build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            return token == null ? null : tokens.get(token);
        }

        @Override
        public void revokeToken(String token) {
            if (token != null) {
                tokens.remove(token);
            }
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            // No-op in unit test stub.
        }
    }
}
