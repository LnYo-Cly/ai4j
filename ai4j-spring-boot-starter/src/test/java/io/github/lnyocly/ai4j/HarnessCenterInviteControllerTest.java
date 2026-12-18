package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Verifies 72h one-time Hub invite links: issuance (plaintext token never persisted), probe,
 * atomic single consume, revoke, expiry, fingerprint mismatch and loopback reachability warning.
 */
public class HarnessCenterInviteControllerTest {

    private static final long HOUR_MS = 60L * 60L * 1000L;

    private JdbcHarnessStore store;
    private HarnessCommandGateway gateway;
    private HarnessCenterSseHub sseHub;
    private AiHarnessProperties props;
    private HarnessAuthorizer authorizer;
    private SimpleTokenIdp idp;
    private AtomicLong clock;
    private HarnessCenterInviteController controller;
    private MockMvc mockMvc;
    private String adminToken;
    private String memberToken;

    @Before
    public void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_invite_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        this.store = JdbcHarnessStore.multiTenant(ds, "center-invite");
        this.gateway = new HarnessCommandGateway(store, new HarnessContract() {
            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }
        }, HarnessActor.agent("center-agent"));
        this.sseHub = new HarnessCenterSseHub(0L);

        this.authorizer = KernelGovernanceGuard.wrap(
                new JdbcRbacAuthorizer(ds, HarnessSqlDialect.detect(ds), true, true));
        this.props = new AiHarnessProperties();
        props.setMode("center");
        props.setHarnessId("center-invite");
        props.setMultiTenant(true);
        props.getWeb().setEnabled(true);

        this.idp = new SimpleTokenIdp();
        this.adminToken = idp.issue("tenant-a", "admin-a", Collections.singleton(TenantRole.TENANT_ADMIN), null);
        this.memberToken = idp.issue("tenant-a", "member-a", Collections.singleton(TenantRole.MEMBER), null);

        this.clock = new AtomicLong(1_800_000_000_000L);
        this.controller = new HarnessCenterInviteController(
                gateway, new FleetCenterService(gateway), props, sseHub, null, authorizer,
                Collections.<IdentityProvider>singletonList(idp), null, null, null,
                "", "", "fp-center-1", "http://127.0.0.1:8080", clock::get);
        this.mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();
    }

    @After
    public void tearDown() {
        sseHub.destroy();
        gateway.close();
        Assert.assertNull(AuthContext.currentPrincipal());
    }

    @Test
    public void issueTeammateInviteCarriesProjectsAndNeverPersistsPlaintext() throws Exception {
        Map<String, Object> issued = issueInvite("TEAMMATE", "proj-1", "https://example.com/acme/repo.git");
        Assert.assertEquals(Boolean.TRUE, issued.get("ok"));
        String inviteId = String.valueOf(issued.get("inviteId"));
        String inviteToken = String.valueOf(issued.get("inviteToken"));
        Assert.assertNotNull(inviteId);
        Assert.assertTrue(inviteToken.length() >= 32);
        Assert.assertEquals("TEAMMATE", issued.get("inviteKind"));
        Assert.assertEquals("http://127.0.0.1:8080", issued.get("centerUrl"));
        Assert.assertEquals(Boolean.TRUE, issued.get("loopbackWarning"));
        Assert.assertEquals("fp-center-1", issued.get("fingerprint"));
        Assert.assertEquals("ACTIVE", issued.get("status"));
        Assert.assertEquals("admin-a", issued.get("createdBy"));
        long expiresAt = ((Number) issued.get("expiresAtEpochMs")).longValue();
        Assert.assertEquals(clock.get() + 72L * HOUR_MS, expiresAt);

        List<?> projects = (List<?>) issued.get("authorizedProjects");
        Assert.assertEquals(1, projects.size());
        Map<?, ?> project = (Map<?, ?>) projects.get(0);
        Assert.assertEquals("proj-1", project.get("projectId"));
        Assert.assertEquals("main", project.get("defaultBranch"));
        Assert.assertEquals(Collections.singletonList("https://example.com/acme/repo.git"), project.get("gitRemotes"));

        Map<String, Object> stored = controller.describeInviteForTest(inviteId);
        Assert.assertNotNull(stored);
        Assert.assertFalse("plaintext token must never be stored", String.valueOf(stored).contains(inviteToken));
        String tokenHash = String.valueOf(stored.get("tokenHash"));
        Assert.assertEquals(64, tokenHash.length());
    }

    @Test
    public void probeAndConsumeSucceedOnceThenRejectSecondConsume() throws Exception {
        Map<String, Object> issued = issueInvite("SECOND_DEVICE", "proj-1", "git@example.com:acme/repo.git");
        String inviteId = String.valueOf(issued.get("inviteId"));
        String inviteToken = String.valueOf(issued.get("inviteToken"));
        Assert.assertEquals("SECOND_DEVICE", issued.get("inviteKind"));

        Map<String, Object> probe = probeInvite(inviteToken, "fp-center-1", memberToken);
        Assert.assertEquals(Boolean.TRUE, probe.get("ok"));
        Assert.assertEquals(inviteId, probe.get("inviteId"));
        Assert.assertEquals("SECOND_DEVICE", probe.get("inviteKind"));
        Assert.assertEquals(Boolean.TRUE, probe.get("loopbackWarning"));

        Map<String, Object> consumed = postJson("/api/harness/invites/consume",
                body("inviteToken", inviteToken), memberToken, 200);
        Assert.assertEquals(Boolean.TRUE, consumed.get("ok"));
        Assert.assertEquals(Boolean.TRUE, consumed.get("consumed"));
        Assert.assertEquals(inviteId, consumed.get("inviteId"));
        Assert.assertEquals("SECOND_DEVICE", consumed.get("inviteKind"));

        Map<String, Object> second = postJson("/api/harness/invites/consume",
                body("inviteToken", inviteToken), memberToken, 409);
        Assert.assertEquals(Boolean.FALSE, second.get("ok"));
        Assert.assertEquals("INVITE_ALREADY_CONSUMED", second.get("errorCode"));
        Assert.assertNotNull(second.get("nextStep"));

        Map<String, Object> probeAfter = probeInvite(inviteToken, null, memberToken);
        Assert.assertEquals(Boolean.FALSE, probeAfter.get("ok"));
        Assert.assertEquals("INVITE_ALREADY_CONSUMED", probeAfter.get("errorCode"));
    }

    @Test
    public void revokedInviteIsRejectedOnProbeAndConsume() throws Exception {
        Map<String, Object> issued = issueInvite("TEAMMATE", "proj-1", "https://example.com/acme/repo.git");
        String inviteId = String.valueOf(issued.get("inviteId"));
        String inviteToken = String.valueOf(issued.get("inviteToken"));

        Map<String, Object> revoked = postJson("/api/harness/invites/" + inviteId + "/revoke",
                new LinkedHashMap<String, Object>(), adminToken, 200);
        Assert.assertEquals(Boolean.TRUE, revoked.get("revoked"));
        Assert.assertEquals("REVOKED", revoked.get("status"));

        Map<String, Object> probe = probeInvite(inviteToken, null, memberToken);
        Assert.assertEquals(Boolean.FALSE, probe.get("ok"));
        Assert.assertEquals("INVITE_REVOKED", probe.get("errorCode"));
        Assert.assertNotNull(probe.get("nextStep"));

        Map<String, Object> consume = postJson("/api/harness/invites/consume",
                body("inviteToken", inviteToken), memberToken, 410);
        Assert.assertEquals("INVITE_REVOKED", consume.get("errorCode"));
    }

    @Test
    public void expiredInviteIsRejectedAfter72Hours() throws Exception {
        Map<String, Object> issued = issueInvite("TEAMMATE", "proj-1", "https://example.com/acme/repo.git");
        String inviteToken = String.valueOf(issued.get("inviteToken"));
        clock.addAndGet(72L * HOUR_MS + 1L);

        Map<String, Object> probe = probeInvite(inviteToken, null, memberToken);
        Assert.assertEquals(Boolean.FALSE, probe.get("ok"));
        Assert.assertEquals("INVITE_EXPIRED", probe.get("errorCode"));
        Assert.assertNotNull(probe.get("nextStep"));

        Map<String, Object> consume = postJson("/api/harness/invites/consume",
                body("inviteToken", inviteToken), memberToken, 410);
        Assert.assertEquals("INVITE_EXPIRED", consume.get("errorCode"));
    }

    @Test
    public void fingerprintMismatchAndUnknownTokenAreRejected() throws Exception {
        Map<String, Object> issued = issueInvite("TEAMMATE", "proj-1", "https://example.com/acme/repo.git");
        String inviteToken = String.valueOf(issued.get("inviteToken"));

        Map<String, Object> mismatch = probeInvite(inviteToken, "fp-wrong", memberToken);
        Assert.assertEquals(Boolean.FALSE, mismatch.get("ok"));
        Assert.assertEquals("INVITE_FINGERPRINT_MISMATCH", mismatch.get("errorCode"));

        Map<String, Object> unknown = probeInvite("not-a-real-token", null, memberToken);
        Assert.assertEquals(Boolean.FALSE, unknown.get("ok"));
        Assert.assertEquals("INVITE_NOT_FOUND", unknown.get("errorCode"));
    }

    @Test
    public void meshVirtualIpProducesReachableCenterUrlWithoutLoopbackWarning() throws Exception {
        HarnessCenterInviteController meshController = new HarnessCenterInviteController(
                gateway, new FleetCenterService(gateway), props, sseHub, null, authorizer,
                Collections.<IdentityProvider>singletonList(idp), null, null, null,
                "", "10.126.0.5", "fp-mesh", "http://127.0.0.1:8080", clock::get);
        MockMvc meshMvc = MockMvcBuilders.standaloneSetup(meshController)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("inviteKind", "TEAMMATE");
        payload.put("authorizedProjects", Collections.singletonList(project("proj-1", "https://example.com/acme/repo.git")));
        MvcResult result = meshMvc.perform(MockMvcRequestBuilders.post("/api/harness/invites")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .content(HarnessJson.toJson(payload)))
                .andReturn();
        Assert.assertEquals(200, result.getResponse().getStatus());
        Map<String, Object> issued = HarnessJson.parseMap(
                new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
        Assert.assertEquals("http://10.126.0.5:8080", issued.get("centerUrl"));
        Assert.assertEquals(Boolean.FALSE, issued.get("loopbackWarning"));
        Assert.assertEquals("fp-mesh", issued.get("fingerprint"));
    }

    // ---- Helpers ----

    private Map<String, Object> issueInvite(String kind, String projectId, String gitRemote) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("inviteKind", kind);
        payload.put("authorizedProjects", Collections.singletonList(project(projectId, gitRemote)));
        return postJson("/api/harness/invites", payload, adminToken, 200);
    }

    private static Map<String, Object> project(String projectId, String gitRemote) {
        Map<String, Object> project = new LinkedHashMap<String, Object>();
        project.put("projectId", projectId);
        project.put("gitRemotes", Collections.singletonList(gitRemote));
        project.put("defaultBranch", "main");
        return project;
    }

    private Map<String, Object> probeInvite(String token, String expectedFingerprint, String bearer) throws Exception {
        Map<String, Object> payload = body("inviteToken", token);
        if (expectedFingerprint != null) {
            payload.put("expectedFingerprint", expectedFingerprint);
        }
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/invites/probe")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer)
                        .content(HarnessJson.toJson(payload)))
                .andReturn();
        return HarnessJson.parseMap(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    private Map<String, Object> postJson(String path, Map<String, Object> payload, String bearer, int expectedStatus)
            throws Exception {
        MockHttpServletRequestBuilder builder = MockMvcRequestBuilders.post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer)
                .content(HarnessJson.toJson(payload));
        MvcResult result = mockMvc.perform(builder).andReturn();
        String raw = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        Assert.assertEquals(raw, expectedStatus, result.getResponse().getStatus());
        return HarnessJson.parseMap(raw);
    }

    private static Map<String, Object> body(String key, Object value) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put(key, value);
        return map;
    }

    private static final class SimpleTokenIdp implements IdentityProvider {
        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        String issue(String tenantId, String principalId, Set<TenantRole> roles, String nodeId) {
            String token = "tok-" + UUID.randomUUID().toString().replace("-", "");
            tokens.put(token, AuthPrincipal.builder()
                    .tenantId(tenantId)
                    .principalId(principalId)
                    .displayName(principalId)
                    .authProvider("simple")
                    .roles(roles)
                    .nodeId(nodeId)
                    .build());
            return token;
        }

        @Override public String providerId() { return "simple"; }
        @Override public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder().providerId("simple").displayName("Simple").build();
        }
        @Override public AuthSession authenticate(AuthCredentials c) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS, "unsupported");
        }
        @Override public AuthPrincipal verifyToken(String token) { return tokens.get(token); }
        @Override public void revokeToken(String token) { tokens.remove(token); }
        @Override public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) { }
    }
}
