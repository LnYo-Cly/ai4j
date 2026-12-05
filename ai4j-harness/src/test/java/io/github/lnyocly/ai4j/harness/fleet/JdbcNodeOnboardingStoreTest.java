package io.github.lnyocly.ai4j.harness.fleet;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Verifies the one-time short-lived invite code, {@code PENDING_APPROVAL -> ACTIVE -> DRAINING -> REVOKED}
 * node lifecycle, SHA-256 hash-only storage, and negative security cases on {@code ai4j_harness_nodes}.
 */
public class JdbcNodeOnboardingStoreTest {

    private JdbcDataSource h2;
    private JdbcRbacAuthorizer rbac;
    private AtomicLong clock;
    private JdbcNodeOnboardingStore onboarding;
    private AuthPrincipal adminA;
    private AuthPrincipal workerA;

    @Before
    public void setUp() {
        h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:node_onboard_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1");
        h2.setUser("sa");
        h2.setPassword("");

        // Initialize the 7 incremental tables (including ai4j_harness_nodes) via JdbcHarnessStore
        JdbcHarnessStore.multiTenant(h2, "harness-main");
        rbac = new JdbcRbacAuthorizer(h2);
        rbac.grantRole("tenant-a", "admin-a", TenantRole.TENANT_ADMIN, "ops", "bootstrap");
        rbac.grantRole("tenant-b", "admin-b", TenantRole.TENANT_ADMIN, "ops", "bootstrap");

        clock = new AtomicLong(1_700_000_000_000L);
        onboarding = new JdbcNodeOnboardingStore(h2, HarnessSqlDialect.H2, "harness-main", rbac, clock::get);
        adminA = AuthPrincipal.builder().principalId("admin-a").tenantId("tenant-a").role(TenantRole.TENANT_ADMIN).build();
        workerA = AuthPrincipal.builder().principalId("node:rogue").tenantId("tenant-a").nodeId("rogue").role(TenantRole.WORKER_NODE).build();
    }

    @Test
    public void fullOnboardingLifecycleHashesSecretsAndEnforcesDrainingAndRevocation() throws Exception {
        NodeInviteIssueResult invite = onboarding.issueInvite("tenant-a", null, 60_000L, adminA);
        Assert.assertNotNull(invite.getInviteCode());
        Assert.assertEquals(HarnessDigests.sha256Hex(invite.getInviteCode()), invite.getInviteCodeHash());
        Assert.assertFalse("raw invite must not appear in toString", invite.toString().contains(invite.getInviteCode()));

        // Verify raw invite code is NOT persisted anywhere in ai4j_harness_nodes
        assertRawSecretNotStoredInNodesTable(invite.getInviteCode());

        // Device enrolls using one-time invite -> PENDING_APPROVAL
        FleetNodeRecord pending = onboarding.applyWithInvite("tenant-a", NodeEnrollmentRequest.builder()
                .inviteCode(invite.getInviteCode())
                .nodeId("edge-gpu-01")
                .displayName("GPU Worker 01")
                .protocolVersion("1.2.0")
                .maxConcurrentExecutions(8)
                .tags(Collections.singletonList("gpu"))
                .build());
        Assert.assertEquals("edge-gpu-01", pending.getNodeId());
        Assert.assertEquals(FleetNodeStatus.PENDING_APPROVAL, pending.getStatus());
        Assert.assertEquals("1.2.0", pending.getProtocolVersion());

        // Replay of the same invite code MUST be rejected immediately
        try {
            onboarding.applyWithInvite("tenant-a", NodeEnrollmentRequest.builder()
                    .inviteCode(invite.getInviteCode())
                    .nodeId("edge-gpu-02")
                    .build());
            Assert.fail("Expected INVITE_ALREADY_USED on replay");
        } catch (HarnessConflictException ex) {
            Assert.assertEquals(JdbcNodeOnboardingStore.ERROR_INVITE_ALREADY_USED, ex.getErrorCode());
        }

        // Unapproved node cannot authenticate
        try {
            onboarding.authenticateNodeToken("tenant-a", "edge-gpu-01", "any-token");
            Assert.fail("Expected NODE_PENDING_APPROVAL");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(JdbcNodeOnboardingStore.ERROR_NODE_PENDING_APPROVAL, ex.getErrorCode());
        }

        // WORKER_NODE cannot approve nodes (kernel iron law)
        try {
            onboarding.approveNode("tenant-a", "edge-gpu-01", workerA);
            Assert.fail("Expected AUTH_WORKER_PRIVILEGE_DENIED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED, ex.getErrorCode());
        }

        // Admin approves node -> ACTIVE + one-time node token (only hash stored)
        NodeApprovalResult approved = onboarding.approveNode("tenant-a", "edge-gpu-01", adminA);
        Assert.assertEquals(FleetNodeStatus.ACTIVE, approved.getNode().getStatus());
        Assert.assertNull(approved.getNode().getCredentialToken());
        Assert.assertEquals(HarnessDigests.sha256Hex(approved.getCredentialToken()), approved.getCredentialTokenHash());
        Assert.assertFalse("raw token must not appear in toString",
                approved.toString().contains(approved.getCredentialToken()));
        assertRawSecretNotStoredInNodesTable(approved.getCredentialToken());

        // Active node token authenticates as WORKER_NODE principal
        AuthPrincipal nodePrincipal = onboarding.authenticateNodeToken(
                "tenant-a", "edge-gpu-01", approved.getCredentialToken());
        Assert.assertTrue(nodePrincipal.isWorkerNode());
        Assert.assertEquals("edge-gpu-01", nodePrincipal.getNodeId());
        Assert.assertEquals("tenant-a", nodePrincipal.getTenantId());

        // Wrong token rejected
        try {
            onboarding.authenticateNodeToken("tenant-a", "edge-gpu-01", "ntok_forged");
            Assert.fail("Expected AUTH_INVALID_TOKEN");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_INVALID_TOKEN, ex.getErrorCode());
        }

        // Cross-tenant token rejected
        try {
            onboarding.authenticateNodeToken("tenant-b", "edge-gpu-01", approved.getCredentialToken());
            Assert.fail("Expected cross-tenant token failure");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_INVALID_TOKEN, ex.getErrorCode());
        }

        // Transition to DRAINING: blocks new claims (allowDraining=false), permits outcome reporting (allowDraining=true)
        FleetNodeRecord draining = onboarding.drainNode("tenant-a", "edge-gpu-01", "maintenance", adminA);
        Assert.assertEquals(FleetNodeStatus.DRAINING, draining.getStatus());
        Assert.assertFalse(draining.isAcceptingNewClaims());
        try {
            onboarding.authenticateNodeToken("tenant-a", "edge-gpu-01", approved.getCredentialToken(), false);
            Assert.fail("Expected NODE_DRAINING");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(JdbcNodeOnboardingStore.ERROR_NODE_DRAINING, ex.getErrorCode());
        }
        AuthPrincipal drainingAuth = onboarding.authenticateNodeToken(
                "tenant-a", "edge-gpu-01", approved.getCredentialToken(), true);
        Assert.assertEquals("edge-gpu-01", drainingAuth.getNodeId());

        // Cannot re-issue invite overwriting a DRAINING node
        try {
            onboarding.issueInvite("tenant-a", "edge-gpu-01", 60_000L, adminA);
            Assert.fail("Expected NODE_ALREADY_EXISTS for DRAINING node");
        } catch (HarnessConflictException ex) {
            Assert.assertEquals(JdbcNodeOnboardingStore.ERROR_NODE_ALREADY_EXISTS, ex.getErrorCode());
        }

        // WORKER_NODE cannot revoke other nodes
        try {
            onboarding.revokeNode("tenant-a", "edge-gpu-01", "hijack", workerA);
            Assert.fail("Expected AUTH_WORKER_PRIVILEGE_DENIED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED, ex.getErrorCode());
        }

        // Admin revokes node -> REVOKED; token immediately rejected even with allowDraining=true
        FleetNodeRecord revoked = onboarding.revokeNode("tenant-a", "edge-gpu-01", "compromised", adminA);
        Assert.assertEquals(FleetNodeStatus.REVOKED, revoked.getStatus());
        Assert.assertNull(revoked.getCredentialTokenHash());
        try {
            onboarding.authenticateNodeToken("tenant-a", "edge-gpu-01", approved.getCredentialToken(), true);
            Assert.fail("Expected AUTH_TOKEN_REVOKED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_TOKEN_REVOKED, ex.getErrorCode());
        }

        List<FleetNodeRecord> revokedList = onboarding.listNodes("tenant-a", FleetNodeStatus.REVOKED);
        Assert.assertEquals(1, revokedList.size());
        Assert.assertEquals("edge-gpu-01", revokedList.get(0).getNodeId());
    }

    @Test
    public void expiredInviteAndPreboundNodeMismatchRejected() {
        NodeInviteIssueResult invite = onboarding.issueInvite("tenant-a", "bound-node-1", 5_000L, adminA);

        // Wrong nodeId against prebound invite fails
        try {
            onboarding.applyWithInvite("tenant-a", NodeEnrollmentRequest.builder()
                    .inviteCode(invite.getInviteCode())
                    .nodeId("other-node")
                    .build());
            Assert.fail("Expected INVITE_NODE_MISMATCH");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(JdbcNodeOnboardingStore.ERROR_INVITE_NODE_MISMATCH, ex.getErrorCode());
        }

        // Advance clock past expiration
        clock.addAndGet(10_000L);
        try {
            onboarding.applyWithInvite("tenant-a", NodeEnrollmentRequest.builder()
                    .inviteCode(invite.getInviteCode())
                    .nodeId("bound-node-1")
                    .build());
            Assert.fail("Expected INVITE_EXPIRED");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(JdbcNodeOnboardingStore.ERROR_INVITE_EXPIRED, ex.getErrorCode());
        }
    }

    @Test
    public void fleetCenterServiceRespectsDrainingAndRevokedStates() {
        HarnessCommandGateway gateway = new HarnessCommandGateway(new JdbcHarnessStore(h2, "fc-test"));
        FleetCenterService center = new FleetCenterService(gateway);

        EdgeJoinResponse joined = center.edgeJoin(EdgeJoinRequest.builder()
                .nodeId("node-fc-1")
                .displayName("FC Node 1")
                .build());
        String token = joined.getCredentialToken();

        // Drain node -> pullClaimableExecutions rejected with NODE_DRAINING
        FleetNodeRecord drained = center.drainNode("node-fc-1", "upgrade", HarnessActor.owner("owner-1"));
        Assert.assertEquals(FleetNodeStatus.DRAINING, drained.getStatus());
        try {
            center.pullClaimableExecutions(ClaimPullRequest.builder()
                    .nodeId("node-fc-1")
                    .credentialToken(token)
                    .build());
            Assert.fail("Expected NODE_DRAINING");
        } catch (HarnessConflictException ex) {
            Assert.assertEquals(FleetCenterService.ERROR_NODE_DRAINING, ex.getErrorCode());
        }

        // Revoke node -> rejected with NODE_REVOKED
        FleetNodeRecord revoked = center.revokeNode("node-fc-1", "decommissioned", HarnessActor.owner("owner-1"));
        Assert.assertEquals(FleetNodeStatus.REVOKED, revoked.getStatus());
        try {
            center.pullClaimableExecutions(ClaimPullRequest.builder()
                    .nodeId("node-fc-1")
                    .credentialToken(token)
                    .build());
            Assert.fail("Expected NODE_REVOKED");
        } catch (HarnessConflictException ex) {
            Assert.assertEquals(FleetCenterService.ERROR_NODE_REVOKED, ex.getErrorCode());
        }
    }

    private void assertRawSecretNotStoredInNodesTable(String rawSecret) throws Exception {
        try (Connection conn = h2.getConnection();
             PreparedStatement st = conn.prepareStatement(
                     "SELECT credential_token_hash, invite_code_hash, payload_json FROM ai4j_harness_nodes");
             ResultSet rs = st.executeQuery()) {
            while (rs.next()) {
                String tok = rs.getString(1);
                String inv = rs.getString(2);
                String payload = rs.getString(3);
                Assert.assertFalse("raw secret leaked in credential_token_hash",
                        tok != null && tok.contains(rawSecret));
                Assert.assertFalse("raw secret leaked in invite_code_hash",
                        inv != null && inv.contains(rawSecret));
                Assert.assertFalse("raw secret leaked in payload_json",
                        payload != null && payload.contains(rawSecret));
            }
        }
    }
}
