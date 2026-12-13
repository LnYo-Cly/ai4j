package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.SingleOwnerAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.peer.A2aPayloadIntegrityGuard;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Before;
import org.junit.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Full MockMvc HTTP contract verification for W12 ({@code T20}, {@code T21}, {@code T22})
 * on {@link HarnessA2aDirectoryController} and {@link HarnessA2aDirectoryService}.
 */
public class HarnessA2aDirectoryControllerMockMvcTest {

    private static final String TENANT_A = "tenant-a";
    private static final String TENANT_B = "tenant-b";

    private AtomicLong clockMs;
    private HarnessA2aDirectoryService directoryService;
    private MockMvc mockMvc;

    private String ownerToken;
    private String callerToken;
    private String outsiderToken;
    private String adminToken;
    private String tenantBToken;
    private java.util.Set<String> activeProjectMemberships;

    @Before
    public void setUp() {
        this.clockMs = new AtomicLong(1_760_000_000_000L);
        this.activeProjectMemberships = new java.util.HashSet<String>(Arrays.asList(
                TENANT_A + "|proj-order|bob-caller",
                TENANT_A + "|proj-core|bob-caller",
                TENANT_A + "|proj-alpha|bob-caller"));
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:w12_a2a_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        AiHarnessProperties props = new AiHarnessProperties();
        props.setMode("center");
        props.setHarnessId("center-w12");
        props.setMultiTenant(true);
        props.getWeb().setEnabled(true);
        props.getWeb().setBasePath("/api/harness");

        JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "center-w12");
        HarnessCommandGateway gateway = new HarnessCommandGateway(store);
        TestIdp idp = new TestIdp();
        this.ownerToken = idp.register("alice-provider", TENANT_A, Collections.singleton(TenantRole.MEMBER));
        this.callerToken = idp.register("bob-caller", TENANT_A, Collections.singleton(TenantRole.MEMBER));
        this.outsiderToken = idp.register("dave-outsider", TENANT_A, Collections.singleton(TenantRole.MEMBER));
        this.adminToken = idp.register("erin-admin", TENANT_A, Collections.singleton(TenantRole.TENANT_ADMIN));
        this.tenantBToken = idp.register("carol-other", TENANT_B, Collections.singleton(TenantRole.MEMBER));

        this.directoryService = new HarnessA2aDirectoryService(
                clockMs::get,
                null,
                (tenantId, projectId, principalId) ->
                        activeProjectMemberships.contains(tenantId + "|" + projectId + "|" + principalId));
        HarnessA2aDirectoryController controller = new HarnessA2aDirectoryController(
                gateway, null, props, new HarnessCenterSseHub(0L), null,
                new SingleOwnerAuthorizer(TENANT_A),
                Collections.<IdentityProvider>singletonList(idp),
                Collections.<DirectoryResolver>emptyList(),
                null, null, directoryService);
        this.mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    public void t20_defaultSharedInstanceDisabledAndExplicitOptInEnforced() throws Exception {
        Map<String, Object> svcReq = new LinkedHashMap<String, Object>();
        svcReq.put("name", "SQL 诊断专家");
        svcReq.put("description", "只读慢查询诊断");
        svcReq.put("shareMode", "REMOTE_A2A_INVOCATION");
        svcReq.put("executionHost", "edge-alice-mac");
        svcReq.put("allowedTools", Arrays.asList("read_file", "query_metrics"));

        Map<String, Object> created = postJson("/api/harness/a2a/services", ownerToken, null, svcReq, 200);
        Map<String, Object> svc = asMap(created.get("service"));
        assertEquals(Boolean.FALSE, svc.get("sharedRuntimeInstanceEnabled"));
        assertEquals("REMOTE_A2A_INVOCATION", svc.get("shareMode"));
        assertEquals("ONLINE", svc.get("status"));
        String serviceId = String.valueOf(svc.get("serviceId"));

        // Grant without shared instance opt-in
        Map<String, Object> grantReq = new LinkedHashMap<String, Object>();
        grantReq.put("granteePrincipalId", "bob-caller");
        grantReq.put("projectId", "proj-order");
        grantReq.put("dailyCallLimit", Integer.valueOf(10));
        grantReq.put("maxConcurrency", Integer.valueOf(2));
        grantReq.put("maxDurationSeconds", Integer.valueOf(90));
        grantReq.put("quotaGroupLabel", "研发只读配额组");
        postJson("/api/harness/a2a/services/" + serviceId + "/grants", ownerToken, null, grantReq, 200);

        // Attempting to schedule on provider runtime instance fails with 403 SHARED_INSTANCE_FORBIDDEN
        String frozen = "{\"query\":\"analyze index\"}";
        Map<String, Object> invReq = new LinkedHashMap<String, Object>();
        invReq.put("serviceId", serviceId);
        invReq.put("projectId", "proj-order");
        invReq.put("taskId", "task-1");
        invReq.put("executionId", "exe-1");
        invReq.put("frozenPayload", frozen);
        invReq.put("payloadDigest", "sha256:" + A2aPayloadIntegrityGuard.sha256Hex(frozen));
        invReq.put("scheduleOnProviderRuntimeInstance", Boolean.TRUE);

        Map<String, Object> denied = postJson("/api/harness/a2a/invocations", callerToken, "idem-shared-1", invReq, 403);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_SHARED_INSTANCE_FORBIDDEN, denied.get("errorCode"));

        // Non-monetary policy rejects price/cost fields per D22
        Map<String, Object> badGrant = new LinkedHashMap<String, Object>(grantReq);
        badGrant.put("price", Double.valueOf(12.5));
        Map<String, Object> monetaryErr = postJson(
                "/api/harness/a2a/services/" + serviceId + "/grants", ownerToken, null, badGrant, 400);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_MONETARY_FIELD_FORBIDDEN, monetaryErr.get("errorCode"));
    }

    @Test
    public void t21_payloadDigestReadOnlyToolsOfflineNoSilentRerouteAndNoParentAutoComplete() throws Exception {
        String serviceId = publishReadOnlyService("svc-t21");
        createGrant(serviceId, "bob-caller", "proj-core", 5, 2, clockMs.get() + 3_600_000L);

        // Tampered digest rejected with 400 PAYLOAD_DIGEST_MISMATCH
        String frozen = "{\"query\":\"inspect slow log\",\"attachments\":[]}";
        Map<String, Object> badDigestReq = baseInvocation(serviceId, "proj-core", frozen, "sha256:" + repeatChar('a', 64));
        Map<String, Object> mismatch = postJson("/api/harness/a2a/invocations", callerToken, "idem-bad-digest", badDigestReq, 400);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_PAYLOAD_DIGEST_MISMATCH, mismatch.get("errorCode"));

        // Write/DB mutation tool rejected with 403 CAPABILITY_FORBIDDEN
        Map<String, Object> writeToolReq = baseInvocation(serviceId, "proj-core", frozen,
                "sha256:" + A2aPayloadIntegrityGuard.sha256Hex(frozen));
        writeToolReq.put("requestedTools", Arrays.asList("read_file", "sql_write"));
        Map<String, Object> capErr = postJson("/api/harness/a2a/invocations", callerToken, "idem-write-tool", writeToolReq, 403);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_CAPABILITY_FORBIDDEN, capErr.get("errorCode"));

        // Offline/Paused service returns 503 EXPERT_OFFLINE without silent re-route
        postJson("/api/harness/a2a/services/" + serviceId + "/pause", ownerToken, null, Collections.<String, Object>emptyMap(), 200);
        Map<String, Object> validReq = baseInvocation(serviceId, "proj-core", frozen,
                "sha256:" + A2aPayloadIntegrityGuard.sha256Hex(frozen));
        Map<String, Object> offlineErr = postJson("/api/harness/a2a/invocations", callerToken, "idem-offline", validReq, 503);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_EXPERT_OFFLINE, offlineErr.get("errorCode"));
        assertEquals(Boolean.FALSE, offlineErr.get("silentlyRerouted"));

        // Heartbeat with resume restores ONLINE
        postJson("/api/harness/a2a/services/" + serviceId + "/heartbeat", ownerToken, null,
                Collections.<String, Object>singletonMap("resume", Boolean.TRUE), 200);

        // Valid invocation succeeds and completion never auto-completes parent task
        Map<String, Object> created = postJson("/api/harness/a2a/invocations", callerToken, "idem-ok-1", validReq, 200);
        assertEquals(Boolean.FALSE, created.get("parentTaskAutoCompleted"));
        Map<String, Object> inv = asMap(created.get("invocation"));
        assertEquals(Boolean.FALSE, inv.get("parentTaskAutoCompleted"));
        String invId = String.valueOf(inv.get("invocationId"));

        Map<String, Object> completed = postJson("/api/harness/a2a/invocations/" + invId + "/complete", callerToken, null,
                Collections.<String, Object>singletonMap("resultSummary", "root cause found"), 200);
        assertEquals(Boolean.FALSE, completed.get("parentTaskAutoCompleted"));
        assertEquals("COMPLETED", asMap(completed.get("invocation")).get("status"));
    }

    @Test
    public void t22_idempotentReplayNoDoubleQuotaInstantRevocationAndQuotaLimits() throws Exception {
        String serviceId = publishReadOnlyService("svc-t22");
        String grantId = createGrant(serviceId, "bob-caller", "proj-alpha", 3, 2, clockMs.get() + 3_600_000L);

        String frozen = "{\"query\":\"audit shard\"}";
        String digest = "sha256:" + A2aPayloadIntegrityGuard.sha256Hex(frozen);

        // 1. Idempotency replay does not double-charge daily or concurrency quota
        Map<String, Object> req1 = baseInvocation(serviceId, "proj-alpha", frozen, digest);
        req1.put("initialStatus", "QUEUED");
        Map<String, Object> first = postJson("/api/harness/a2a/invocations", callerToken, "idem-replay-1", req1, 200);
        assertEquals(Boolean.FALSE, first.get("idempotentReplay"));
        assertEquals(Integer.valueOf(1), first.get("dailyCallsUsed"));
        assertEquals(Integer.valueOf(1), first.get("activeConcurrency"));

        Map<String, Object> replay = postJson("/api/harness/a2a/invocations", callerToken, "idem-replay-1", req1, 200);
        assertEquals(Boolean.TRUE, replay.get("idempotentReplay"));
        assertEquals(asMap(first.get("invocation")).get("invocationId"),
                asMap(replay.get("invocation")).get("invocationId"));
        assertEquals(Integer.valueOf(1), replay.get("dailyCallsUsed"));
        assertEquals(Integer.valueOf(1), replay.get("activeConcurrency"));

        // 2. Second active invocation (RUNNING) hits maxConcurrency=2
        Map<String, Object> req2 = baseInvocation(serviceId, "proj-alpha", frozen, digest);
        req2.put("initialStatus", "RUNNING");
        Map<String, Object> second = postJson("/api/harness/a2a/invocations", callerToken, "idem-running-2", req2, 200);
        assertEquals(Integer.valueOf(2), second.get("activeConcurrency"));

        // 3. Third concurrent call fails with 429 CONCURRENCY_LIMIT_EXCEEDED
        Map<String, Object> concErr = postJson("/api/harness/a2a/invocations", callerToken, "idem-conc-3", req2, 429);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_CONCURRENCY_LIMIT_EXCEEDED, concErr.get("errorCode"));

        // 4. Instant grant revocation cancels queued, requests cancel on running, blocks new calls
        Map<String, Object> revResp = postJson(
                "/api/harness/a2a/services/" + serviceId + "/grants/" + grantId + "/revoke",
                ownerToken, null, Collections.<String, Object>singletonMap("reason", "project offboarding"), 200);
        assertEquals(Boolean.TRUE, revResp.get("revoked"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> outcomes = (List<Map<String, Object>>) revResp.get("cancelOutcomes");
        assertNotNull(outcomes);
        assertEquals(2, outcomes.size());
        assertEquals("cancelled", outcomes.get(0).get("outcome"));
        assertEquals("cancel_requested", outcomes.get(1).get("outcome"));

        // New invocation immediately blocked with 403 GRANT_REVOKED
        Map<String, Object> revokedErr = postJson("/api/harness/a2a/invocations", callerToken, "idem-after-revoke", req2, 403);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_GRANT_REVOKED, revokedErr.get("errorCode"));

        // Cross-tenant isolation: tenant-b cannot see tenant-a services
        MvcResult otherRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/a2a/services")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantBToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> otherMap = HarnessJson.parseMap(otherRes.getResponse().getContentAsString());
        assertEquals(Integer.valueOf(0), otherMap.get("count"));
    }

    @Test
    public void f1_nonOwnerCannotHijackServiceAndAdminPreservesOwner() throws Exception {
        String serviceId = publishReadOnlyService("svc-f1");
        Map<String, Object> hijackReq = new LinkedHashMap<String, Object>();
        hijackReq.put("serviceId", serviceId);
        hijackReq.put("name", "Hijacked Expert");
        hijackReq.put("shareMode", "REMOTE_A2A_INVOCATION");
        hijackReq.put("executionHost", "edge-attacker");
        hijackReq.put("allowedTools", Collections.singletonList("read_file"));

        Map<String, Object> denied = postJson("/api/harness/a2a/services", callerToken, null, hijackReq, 403);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_SERVICE_OWNER_REQUIRED, denied.get("errorCode"));

        // Tenant admin update succeeds while preserving original ownerPrincipalId
        Map<String, Object> adminUpdate = new LinkedHashMap<String, Object>(hijackReq);
        adminUpdate.put("name", "Admin Updated Expert");
        Map<String, Object> ok = postJson("/api/harness/a2a/services", adminToken, null, adminUpdate, 200);
        assertEquals("alice-provider", asMap(ok.get("service")).get("ownerPrincipalId"));
    }

    @Test
    public void f2_unrelatedCallerDeniedInvocationAndCancelledInvocationCannotComplete() throws Exception {
        String serviceId = publishReadOnlyService("svc-f2");
        createGrant(serviceId, "bob-caller", "proj-order", 5, 2, clockMs.get() + 3_600_000L);
        String frozen = "{\"query\":\"check lock\"}";
        String digest = "sha256:" + A2aPayloadIntegrityGuard.sha256Hex(frozen);
        Map<String, Object> req = baseInvocation(serviceId, "proj-order", frozen, digest);
        req.put("initialStatus", "QUEUED");
        Map<String, Object> created = postJson("/api/harness/a2a/invocations", callerToken, "idem-f2-1", req, 200);
        String invId = String.valueOf(asMap(created.get("invocation")).get("invocationId"));

        // Unrelated same-tenant caller rejected with 403 INVOCATION_FORBIDDEN on get/cancel/complete
        MvcResult getDenied = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/a2a/invocations/" + invId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderToken))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        assertEquals(A2aPayloadIntegrityGuard.ERROR_INVOCATION_FORBIDDEN,
                HarnessJson.parseMap(getDenied.getResponse().getContentAsString()).get("errorCode"));

        Map<String, Object> cancelDenied = postJson("/api/harness/a2a/invocations/" + invId + "/cancel",
                outsiderToken, null, Collections.<String, Object>emptyMap(), 403);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_INVOCATION_FORBIDDEN, cancelDenied.get("errorCode"));

        Map<String, Object> completeDenied = postJson("/api/harness/a2a/invocations/" + invId + "/complete",
                outsiderToken, null, Collections.<String, Object>singletonMap("resultSummary", "forged"), 403);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_INVOCATION_FORBIDDEN, completeDenied.get("errorCode"));

        // Cancel QUEUED -> CANCELLED; attempting completeInvocation after CANCELLED returns 409 INVOCATION_ALREADY_TERMINAL
        postJson("/api/harness/a2a/invocations/" + invId + "/cancel", callerToken, null,
                Collections.<String, Object>singletonMap("reason", "caller cancelled"), 200);
        Map<String, Object> terminalErr = postJson("/api/harness/a2a/invocations/" + invId + "/complete",
                ownerToken, null, Collections.<String, Object>singletonMap("resultSummary", "late completion"), 409);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_INVOCATION_ALREADY_TERMINAL, terminalErr.get("errorCode"));
    }

    @Test
    public void f4_definitionShareRejectsGrantsAndInvocations() throws Exception {
        Map<String, Object> defReq = new LinkedHashMap<String, Object>();
        defReq.put("serviceId", "svc-def-only");
        defReq.put("name", "ReadOnly Blueprint Copy");
        defReq.put("shareMode", "DEFINITION_SHARE");
        defReq.put("executionHost", "edge-alice");
        defReq.put("allowedTools", Collections.singletonList("read_file"));
        postJson("/api/harness/a2a/services", ownerToken, null, defReq, 200);

        Map<String, Object> grantReq = new LinkedHashMap<String, Object>();
        grantReq.put("granteePrincipalId", "bob-caller");
        grantReq.put("dailyCallLimit", Integer.valueOf(5));
        grantReq.put("maxConcurrency", Integer.valueOf(1));
        grantReq.put("maxDurationSeconds", Integer.valueOf(60));
        grantReq.put("quotaGroupLabel", "rd-readonly");
        Map<String, Object> grantDenied = postJson("/api/harness/a2a/services/svc-def-only/grants",
                ownerToken, null, grantReq, 403);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_DEFINITION_SHARE_NOT_INVOKABLE, grantDenied.get("errorCode"));

        String frozen = "{\"query\":\"try remote\"}";
        Map<String, Object> invReq = baseInvocation("svc-def-only", "proj-alpha", frozen,
                "sha256:" + A2aPayloadIntegrityGuard.sha256Hex(frozen));
        Map<String, Object> invDenied = postJson("/api/harness/a2a/invocations", callerToken, "idem-f4", invReq, 403);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_DEFINITION_SHARE_NOT_INVOKABLE, invDenied.get("errorCode"));
    }

    @Test
    public void f5_projectScopedGrantRequiresVerifiedActiveMembershipAndN3IdempotencyMismatch() throws Exception {
        String serviceId = publishReadOnlyService("svc-f5");
        // Project-only grant (granteePrincipalId = null, projectId = proj-alpha)
        Map<String, Object> projGrant = new LinkedHashMap<String, Object>();
        projGrant.put("projectId", "proj-alpha");
        projGrant.put("dailyCallLimit", Integer.valueOf(10));
        projGrant.put("maxConcurrency", Integer.valueOf(2));
        projGrant.put("maxDurationSeconds", Integer.valueOf(120));
        projGrant.put("quotaGroupLabel", "project-alpha-ro");
        postJson("/api/harness/a2a/services/" + serviceId + "/grants", ownerToken, null, projGrant, 200);

        String frozen = "{\"query\":\"project diagnostics\"}";
        String digest = "sha256:" + A2aPayloadIntegrityGuard.sha256Hex(frozen);
        Map<String, Object> invReq = baseInvocation(serviceId, "proj-alpha", frozen, digest);

        // Non-member outsider claiming projectId=proj-alpha fails closed with 403 PROJECT_MEMBERSHIP_REQUIRED
        Map<String, Object> nonMemberErr = postJson("/api/harness/a2a/invocations", outsiderToken, "idem-f5-outsider", invReq, 403);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_PROJECT_MEMBERSHIP_REQUIRED, nonMemberErr.get("errorCode"));

        // Active member bob-caller succeeds with 200
        postJson("/api/harness/a2a/invocations", callerToken, "idem-f5-member", invReq, 200);

        // N3: Replaying same Idempotency-Key with altered payloadDigest fails with 409 IDEMPOTENCY_PAYLOAD_MISMATCH
        String altered = "{\"query\":\"altered payload\"}";
        Map<String, Object> alteredReq = baseInvocation(serviceId, "proj-alpha", altered,
                "sha256:" + A2aPayloadIntegrityGuard.sha256Hex(altered));
        Map<String, Object> replayErr = postJson("/api/harness/a2a/invocations", callerToken, "idem-f5-member", alteredReq, 409);
        assertEquals(A2aPayloadIntegrityGuard.ERROR_IDEMPOTENCY_PAYLOAD_MISMATCH, replayErr.get("errorCode"));

        // Fail-closed when no membership verifier is wired
        HarnessA2aDirectoryService noVerifierSvc = new HarnessA2aDirectoryService(clockMs::get, null, null);
        AuthPrincipal alice = AuthPrincipal.builder().principalId("alice").tenantId(TENANT_A).roles(Collections.singleton(TenantRole.MEMBER)).build();
        AuthPrincipal bob = AuthPrincipal.builder().principalId("bob").tenantId(TENANT_A).roles(Collections.singleton(TenantRole.MEMBER)).build();
        Map<String, Object> sReq = new LinkedHashMap<String, Object>();
        sReq.put("serviceId", "svc-no-ver");
        sReq.put("name", "NoVer");
        sReq.put("shareMode", "REMOTE_A2A_INVOCATION");
        sReq.put("executionHost", "127.0.0.1");
        sReq.put("allowedTools", Collections.singletonList("read_file"));
        noVerifierSvc.publishService(alice, sReq);
        noVerifierSvc.createGrant(alice, "svc-no-ver", projGrant);
        try {
            noVerifierSvc.createInvocation(bob, "idem-nover", baseInvocation("svc-no-ver", "proj-alpha", frozen, digest));
            org.junit.Assert.fail("Expected 403 PROJECT_MEMBERSHIP_REQUIRED when no membership verifier is configured");
        } catch (HarnessA2aDirectoryService.A2aDirectoryException ex) {
            assertEquals(403, ex.getHttpStatus());
            assertEquals(A2aPayloadIntegrityGuard.ERROR_PROJECT_MEMBERSHIP_REQUIRED, ex.getErrorCode());
        }
    }

    @Test
    public void autoConfigurationRegistersA2aDirectoryBeans() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:w12_autoconf_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        HarnessCommandGateway gw = new HarnessCommandGateway(JdbcHarnessStore.multiTenant(ds, "center-auto"));
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AiHarnessWebAutoConfiguration.class))
                .withBean(HarnessCommandGateway.class, () -> gw)
                .withPropertyValues("ai4j.harness.web.enabled=true")
                .run(ctx -> {
                    assertTrue(ctx.containsBean("harnessA2aDirectoryService"));
                    assertTrue(ctx.containsBean("harnessA2aDirectoryController"));
                });
    }

    private String publishReadOnlyService(String serviceId) throws Exception {
        Map<String, Object> req = new LinkedHashMap<String, Object>();
        req.put("serviceId", serviceId);
        req.put("name", "ReadOnly Expert " + serviceId);
        req.put("shareMode", "REMOTE_A2A_INVOCATION");
        req.put("executionHost", "edge-provider-01");
        req.put("allowedTools", Arrays.asList("read_file", "search_docs", "query_metrics"));
        Map<String, Object> resp = postJson("/api/harness/a2a/services", ownerToken, null, req, 200);
        return String.valueOf(asMap(resp.get("service")).get("serviceId"));
    }

    private String createGrant(String serviceId, String grantee, String projectId,
                               int dailyLimit, int maxConc, long expiresAt) throws Exception {
        Map<String, Object> req = new LinkedHashMap<String, Object>();
        req.put("granteePrincipalId", grantee);
        req.put("projectId", projectId);
        req.put("dailyCallLimit", Integer.valueOf(dailyLimit));
        req.put("maxConcurrency", Integer.valueOf(maxConc));
        req.put("maxDurationSeconds", Integer.valueOf(120));
        req.put("quotaGroupLabel", "研发只读配额组");
        req.put("expiresAtEpochMs", Long.valueOf(expiresAt));
        Map<String, Object> resp = postJson("/api/harness/a2a/services/" + serviceId + "/grants", ownerToken, null, req, 200);
        return String.valueOf(asMap(resp.get("grant")).get("grantId"));
    }

    private Map<String, Object> baseInvocation(String serviceId, String projectId, String frozenPayload, String digest) {
        Map<String, Object> req = new LinkedHashMap<String, Object>();
        req.put("serviceId", serviceId);
        req.put("projectId", projectId);
        req.put("taskId", "task-parent-1");
        req.put("executionId", "exe-parent-1");
        req.put("frozenPayload", frozenPayload);
        req.put("payloadDigest", digest);
        req.put("requestedTools", Collections.singletonList("read_file"));
        return req;
    }

    private Map<String, Object> postJson(String url, String token, String idempotencyKey,
                                         Map<String, Object> body, int expectedStatus) throws Exception {
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder =
                MockMvcRequestBuilders.post(url)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(body));
        if (idempotencyKey != null) {
            builder.header(HarnessA2aDirectoryController.HEADER_IDEMPOTENCY_KEY, idempotencyKey);
        }
        MvcResult result = mockMvc.perform(builder)
                .andExpect(MockMvcResultMatchers.status().is(expectedStatus))
                .andReturn();
        return HarnessJson.parseMap(result.getResponse().getContentAsString());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object obj) {
        assertFalse(obj == null);
        return (Map<String, Object>) obj;
    }

    private static String repeatChar(char c, int count) {
        char[] arr = new char[count];
        Arrays.fill(arr, c);
        return new String(arr);
    }

    private static final class TestIdp implements IdentityProvider {
        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        String register(String principalId, String tenantId, java.util.Set<TenantRole> roles) {
            String tok = "tok_" + principalId + "_" + UUID.randomUUID().toString().substring(0, 8);
            tokens.put(tok, AuthPrincipal.builder()
                    .principalId(principalId)
                    .tenantId(tenantId)
                    .displayName(principalId)
                    .roles(roles)
                    .build());
            return tok;
        }

        @Override
        public String providerId() { return "test-idp"; }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder().providerId("test-idp").build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            AuthPrincipal p = tokens.get(token);
            if (p == null) {
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "invalid token");
            }
            return p;
        }

        @Override
        public void revokeToken(String token) {
            tokens.remove(token);
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            tokens.values().removeIf(p -> tenantId.equals(p.getTenantId()) && principalId.equals(p.getPrincipalId()));
        }
    }
}
