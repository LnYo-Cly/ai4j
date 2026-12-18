package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ArtifactStoreService;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.LocalHarnessBlobStore;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.WorkRecord;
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
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.fleet.NodeApprovalResult;
import io.github.lnyocly.ai4j.harness.fleet.NodeEnrollmentRequest;
import io.github.lnyocly.ai4j.harness.fleet.NodeInviteIssueResult;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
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
 * Shared H2 multi-tenant MockMvc fixture for Hub downlink control, runtime telemetry,
 * shared ledger, task document sync, and submission diff/metadata contract tests.
 */
final class HarnessCollaborationTestFixture {

    final DataSource dataSource;
    final JdbcHarnessStore store;
    final HarnessCommandGateway gateway;
    final FleetCenterService fleetCenter;
    final JdbcRbacAuthorizer rbac;
    final HarnessAuthorizer authorizer;
    final JdbcNodeOnboardingStore onboardingStore;
    final HarnessCenterSseHub sseHub;
    final AiHarnessProperties properties;
    final ArtifactStoreService artifactStoreService;
    final Path tempDir;
    final HarnessCenterController centerController;
    final HarnessArtifactReviewController artifactReviewController;
    final MockMvc mockMvc;
    final TestIdentityProvider identityProvider;
    final List<String> publishedWakes = new ArrayList<String>();

    HarnessCollaborationTestFixture() throws Exception {
        this.tempDir = Files.createTempDirectory("ai4j-collab-");
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:ai4j_collab_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        this.dataSource = ds;
        this.properties = new AiHarnessProperties();
        this.properties.setMode("center");
        this.properties.setHarnessId("center-collab");
        this.properties.setMultiTenant(true);
        this.properties.setMinEdgeProtocolVersion(1);
        this.properties.getWeb().setEnabled(true);
        this.properties.getWeb().setBasePath("/api/harness");
        this.store = JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .harnessId("center-collab")
                .requireTenantContext(true)
                .autoInitializeSchema(true)
                .build();
        HarnessContract contract = HarnessContract.builder()
                .requiresIndependentReview(true)
                .requiresApprovedReview(true)
                .requiresContentPinnedConsent(true)
                .requiresCompletionEvidence(false)
                .requiredWitnessGate("mvn-verify")
                .build();
        this.gateway = new HarnessCommandGateway(store, contract, HarnessActor.agent("center-collab"));
        this.gateway.setBlobStore(new LocalHarnessBlobStore(tempDir.resolve("blobs")));
        this.artifactStoreService = new ArtifactStoreService(gateway);
        this.fleetCenter = new FleetCenterService(gateway);
        this.rbac = new JdbcRbacAuthorizer(dataSource, HarnessSqlDialect.detect(dataSource), true, true);
        this.authorizer = KernelGovernanceGuard.wrap(rbac);
        this.onboardingStore = new JdbcNodeOnboardingStore(
                dataSource, HarnessSqlDialect.detect(dataSource), "center-collab", authorizer);
        this.sseHub = new HarnessCenterSseHub(0L);
        this.identityProvider = new TestIdentityProvider();
        this.centerController = new HarnessCenterController(
                gateway, fleetCenter, properties, sseHub, onboardingStore, authorizer,
                Collections.<IdentityProvider>singletonList(identityProvider),
                Collections.<DirectoryResolver>emptyList(), null,
                new HarnessTenantWakePublisher() {
                    @Override
                    public void publishWake(String tenantId, String executionId, String scopeKey,
                                            String targetNodeId, String eventType) {
                        publishedWakes.add(tenantId + ":" + executionId + ":" + eventType);
                    }
                });
        this.artifactReviewController = new HarnessArtifactReviewController(
                gateway, fleetCenter, properties, sseHub, onboardingStore, authorizer,
                Collections.<IdentityProvider>singletonList(identityProvider),
                Collections.<DirectoryResolver>emptyList(), null, null, artifactStoreService);
        this.mockMvc = MockMvcBuilders.standaloneSetup(centerController, artifactReviewController)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();
    }

    void close() throws Exception {
        sseHub.destroy();
        gateway.close();
        TenantContext.clear();
        AuthContext.clear();
        if (tempDir != null && Files.exists(tempDir)) {
            try {
                Files.walk(tempDir)
                        .sorted(Comparator.reverseOrder())
                        .forEach(path -> {
                            try {
                                Files.deleteIfExists(path);
                            } catch (IOException ignored) {
                                // best-effort cleanup
                            }
                        });
            } catch (IOException ignored) {
                // best-effort cleanup
            }
        }
    }

    String registerUser(String tenantId, String username, String principalId, TenantRole... roles) {
        Set<TenantRole> roleSet = Collections.unmodifiableSet(
                new java.util.LinkedHashSet<TenantRole>(Arrays.asList(roles)));
        return identityProvider.registerAndLogin(tenantId, username, "secret-" + username, principalId, roleSet);
    }

    String issueActiveNodeToken(String tenantId, String nodeId, String... tags) {
        AuthPrincipal operator = AuthPrincipal.builder()
                .principalId("user-alice")
                .tenantId(tenantId)
                .displayName("Alice Admin")
                .authProvider("test-local")
                .role(TenantRole.TENANT_ADMIN)
                .roles(Collections.singleton(TenantRole.TENANT_ADMIN))
                .authenticatedAtEpochMs(System.currentTimeMillis())
                .expiresAtEpochMs(System.currentTimeMillis() + 3_600_000L)
                .build();
        NodeInviteIssueResult invite = onboardingStore.issueInvite(
                tenantId, nodeId, JdbcNodeOnboardingStore.DEFAULT_INVITE_TTL_MILLIS, operator);
        NodeEnrollmentRequest request = NodeEnrollmentRequest.builder()
                .inviteCode(invite.getInviteCode())
                .nodeId(nodeId)
                .displayName(nodeId)
                .tags(Arrays.asList(tags))
                .maxConcurrentExecutions(4)
                .build();
        onboardingStore.applyWithInvite(tenantId, request);
        NodeApprovalResult approved = onboardingStore.approveNode(tenantId, nodeId, operator);
        return approved.getCredentialToken();
    }

    void createWorkAndTask(String tenantId, String workId, String taskId, String scopeKey) {
        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            WorkRecord work = gateway.createWork(workId, scopeKey, "Work " + workId,
                    "Goal " + workId, new LinkedHashMap<String, Object>(), HarnessActor.owner("user-alice"));
            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId(taskId)
                    .workId(work.getWorkId())
                    .scopeKey(scopeKey)
                    .title("Task " + taskId)
                    .goal("Goal " + taskId)
                    .build(), HarnessActor.owner("user-alice"));
        }
    }

    void createExecution(String tenantId, String executionId, String taskId, String scopeKey) {
        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            ExecutionRecord created = gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId(executionId)
                    .taskId(taskId)
                    .scopeKey(scopeKey)
                    .inputSummary("fixture execution " + executionId)
                    .build(), HarnessActor.owner("user-alice"));
            if (created == null) {
                throw new IllegalStateException("failed to create execution " + executionId);
            }
        }
    }

    Map<String, Object> json(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        Map<String, Object> parsed = HarnessJson.parseMap(body);
        return parsed == null ? new LinkedHashMap<String, Object>() : parsed;
    }

    static MediaType jsonMediaType() {
        return MediaType.APPLICATION_JSON;
    }

    private static final class TestIdentityProvider implements IdentityProvider {

        private final Map<String, AuthPrincipal> sessions = new ConcurrentHashMap<String, AuthPrincipal>();

        String registerAndLogin(String tenantId, String username, String password,
                                String principalId, Set<TenantRole> roles) {
            AuthPrincipal principal = AuthPrincipal.builder()
                    .principalId(principalId)
                    .tenantId(TenantContext.normalizeTenantId(tenantId))
                    .displayName(username)
                    .authProvider(providerId())
                    .roles(roles)
                    .role(roles.isEmpty() ? null : roles.iterator().next())
                    .authenticatedAtEpochMs(System.currentTimeMillis())
                    .expiresAtEpochMs(System.currentTimeMillis() + 3_600_000L)
                    .build();
            String token = "tok_" + UUID.randomUUID().toString().replace("-", "");
            sessions.put(token, principal);
            return token;
        }

        @Override
        public String providerId() {
            return "test-local";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder()
                    .providerId(providerId())
                    .displayName("Test Local")
                    .authMode(AuthCapabilityManifest.AuthMode.PASSWORD_TOKEN)
                    .loginSupported(true)
                    .logoutSupported(true)
                    .tokenRevocationSupported(true)
                    .multiTenantSupported(true)
                    .build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "use registerAndLogin in tests");
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            AuthPrincipal principal = token == null ? null : sessions.get(token);
            if (principal == null) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_TOKEN_REVOKED, "Token missing or revoked");
            }
            return principal;
        }

        @Override
        public void revokeToken(String token) {
            if (token != null) {
                sessions.remove(token);
            }
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            List<String> keys = new ArrayList<String>();
            String normTenant = TenantContext.normalizeTenantId(tenantId);
            for (Map.Entry<String, AuthPrincipal> entry : sessions.entrySet()) {
                if (normTenant.equals(entry.getValue().getTenantId())
                        && principalId.equals(entry.getValue().getPrincipalId())) {
                    keys.add(entry.getKey());
                }
            }
            for (String key : keys) {
                sessions.remove(key);
            }
        }
    }
}
