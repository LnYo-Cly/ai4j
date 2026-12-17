package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.TenantContext;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Verifies the pure Java 8 Auth SPI, {@link AuthContext}, {@link SingleOwnerAuthorizer},
 * {@link JdbcRbacAuthorizer} permission matrix, and unbypassable {@link KernelGovernanceGuard} iron laws.
 */
public class HarnessAuthAndGovernanceGuardTest {

    private JdbcDataSource h2;
    private JdbcRbacAuthorizer rbac;

    @Before
    public void setUp() {
        h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:auth_rbac_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1");
        h2.setUser("sa");
        h2.setPassword("");
        rbac = new JdbcRbacAuthorizer(h2);
        Assert.assertEquals(HarnessSqlDialect.H2, rbac.getDialect());
        Assert.assertTrue(rbac.isRlsEnforced());
    }

    @Test
    public void authContextSynchronizesAndRestoresTenantContext() {
        Assert.assertNull(AuthContext.currentPrincipal());
        Assert.assertNull(TenantContext.currentTenantId());
        assertAuthThrows(HarnessAuthorizationException.ERROR_UNAUTHENTICATED, new Runnable() {
            @Override
            public void run() {
                AuthContext.requirePrincipal();
            }
        });

        final AuthPrincipal alice = AuthPrincipal.builder()
                .principalId("alice")
                .tenantId("tenant-a")
                .displayName("Alice")
                .role(TenantRole.WORK_OWNER)
                .build();
        final AuthPrincipal bob = AuthPrincipal.builder()
                .principalId("bob")
                .tenantId("tenant-b")
                .displayName("Bob")
                .role(TenantRole.MEMBER)
                .build();

        String inner = AuthContext.callAs(alice, new AuthContext.AuthCallable<String>() {
            @Override
            public String run() {
                Assert.assertEquals("alice", AuthContext.requirePrincipal().getPrincipalId());
                Assert.assertEquals("tenant-a", TenantContext.requireTenantId());
                AuthContext.runAs(bob, new Runnable() {
                    @Override
                    public void run() {
                        Assert.assertEquals("bob", AuthContext.requirePrincipal().getPrincipalId());
                        Assert.assertEquals("tenant-b", TenantContext.requireTenantId());
                    }
                });
                Assert.assertEquals("alice", AuthContext.requirePrincipal().getPrincipalId());
                Assert.assertEquals("tenant-a", TenantContext.requireTenantId());
                return "ok";
            }
        });
        Assert.assertEquals("ok", inner);
        Assert.assertNull(AuthContext.currentPrincipal());
        Assert.assertNull(TenantContext.currentTenantId());
    }

    @Test
    public void kernelIronLawsCannotBeBypassedEvenByPermissivePluginAuthorizer() {
        // Malicious or overly permissive external plugin authorizer that always returns allow().
        HarnessAuthorizer allowAllPlugin = new HarnessAuthorizer() {
            @Override
            public AuthorizationDecision evaluate(AuthorizationRequest request) {
                return AuthorizationDecision.allow("permissive-plugin");
            }
        };
        HarnessAuthorizer guarded = KernelGovernanceGuard.wrap(allowAllPlugin);

        AuthPrincipal adminA = AuthPrincipal.builder()
                .principalId("alice")
                .tenantId("tenant-a")
                .role(TenantRole.TENANT_ADMIN)
                .build();

        // 1. Cross-tenant access MUST be denied even for TENANT_ADMIN + allowAllPlugin.
        AuthorizationDecision crossTenant = guarded.evaluate(AuthorizationRequest.builder()
                .principal(adminA)
                .targetTenantId("tenant-b")
                .action(AuthAction.READ_LEDGER)
                .build());
        Assert.assertFalse(crossTenant.isAllowed());
        Assert.assertTrue(crossTenant.isEnforcedByKernelGuard());
        Assert.assertEquals(HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED, crossTenant.getErrorCode());

        // 1b. Thread-bound TenantContext mismatch MUST also be denied.
        TenantContext.runWithTenant("tenant-b", new Runnable() {
            @Override
            public void run() {
                AuthorizationDecision mismatch = guarded.evaluate(AuthorizationRequest.builder()
                        .principal(adminA)
                        .targetTenantId("tenant-a")
                        .action(AuthAction.READ_LEDGER)
                        .build());
                Assert.assertFalse(mismatch.isAllowed());
                Assert.assertEquals(HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED, mismatch.getErrorCode());
            }
        });

        // 2. Submitter self-review MUST be denied even for TENANT_ADMIN.
        for (AuthAction selfAction : new AuthAction[]{AuthAction.REVIEW_SUBMISSION}) {
            AuthorizationDecision selfExact = guarded.evaluate(AuthorizationRequest.builder()
                    .principal(adminA)
                    .targetTenantId("tenant-a")
                    .action(selfAction)
                    .submitterPrincipalId("alice")
                    .build());
            Assert.assertFalse("Expected self denial for " + selfAction, selfExact.isAllowed());
            Assert.assertTrue(selfExact.isEnforcedByKernelGuard());
            Assert.assertEquals(HarnessAuthorizationException.ERROR_SELF_REVIEW_DENIED, selfExact.getErrorCode());

            // Actor-kind prefix disguise ("human:alice") MUST also be caught.
            AuthorizationDecision selfPrefixed = guarded.evaluate(AuthorizationRequest.builder()
                    .principal(adminA)
                    .targetTenantId("tenant-a")
                    .action(selfAction)
                    .submitterPrincipalId("human:alice")
                    .build());
            Assert.assertFalse(selfPrefixed.isAllowed());
            Assert.assertEquals(HarnessAuthorizationException.ERROR_SELF_REVIEW_DENIED, selfPrefixed.getErrorCode());
        }

        // 2b. Owner consent and completion are governed at the ledger layer (owner identity vs execution
        //     agent identity, gated on an independent APPROVED review), so the kernel review invariant
        //     must not falsely block the owner principal.
        for (AuthAction ownerSelfAction : new AuthAction[]{
                AuthAction.GRANT_REVIEW_CONSENT, AuthAction.COMPLETE_TASK}) {
            AuthorizationDecision ownerSelfAllowed = guarded.evaluate(AuthorizationRequest.builder()
                    .principal(adminA)
                    .targetTenantId("tenant-a")
                    .action(ownerSelfAction)
                    .submitterPrincipalId("alice")
                    .build());
            Assert.assertTrue("Owner " + ownerSelfAction + " must not be blocked by kernel self-review guard",
                    ownerSelfAllowed.isAllowed());
        }

        // Reviewing another submitter's work is permitted.
        AuthorizationDecision reviewOther = guarded.evaluate(AuthorizationRequest.builder()
                .principal(adminA)
                .targetTenantId("tenant-a")
                .action(AuthAction.REVIEW_SUBMISSION)
                .submitterPrincipalId("bob")
                .build());
        Assert.assertTrue(reviewOther.isAllowed());

        // 3. WORKER_NODE minimal privilege MUST block high-risk governance, node management, and role admin
        //    EVEN when TENANT_ADMIN is also attached to the node principal!
        AuthPrincipal escalatedWorker = AuthPrincipal.builder()
                .principalId("node:edge-1")
                .tenantId("tenant-a")
                .nodeId("edge-1")
                .role(TenantRole.WORKER_NODE)
                .role(TenantRole.TENANT_ADMIN)
                .build();

        AuthAction[] forbiddenWorkerActions = new AuthAction[]{
                AuthAction.UNREGISTER_NODE,
                AuthAction.REVOKE_NODE,
                AuthAction.APPROVE_NODE,
                AuthAction.DRAIN_NODE,
                AuthAction.ISSUE_NODE_INVITE,
                AuthAction.RESOLVE_DECISION,
                AuthAction.RESOLVE_ESCALATION,
                AuthAction.GRANT_REVIEW_CONSENT,
                AuthAction.COMPLETE_TASK,
                AuthAction.SEND_PEER_MESSAGE,
                AuthAction.MANAGE_TENANT_ROLES,
                AuthAction.MANAGE_AUTH_CONFIG
        };
        for (AuthAction action : forbiddenWorkerActions) {
            AuthorizationDecision decision = guarded.evaluate(AuthorizationRequest.builder()
                    .principal(escalatedWorker)
                    .targetTenantId("tenant-a")
                    .action(action)
                    .targetNodeId("edge-2")
                    .build());
            Assert.assertFalse("WORKER_NODE must be denied " + action, decision.isAllowed());
            Assert.assertTrue(decision.isEnforcedByKernelGuard());
            Assert.assertEquals(HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED, decision.getErrorCode());
        }

        // Edge read-only Reviewer Agent running on a WORKER_NODE may submit an independent review.
        AuthorizationDecision workerIndependentReview = guarded.evaluate(AuthorizationRequest.builder()
                .principal(escalatedWorker)
                .targetTenantId("tenant-a")
                .action(AuthAction.REVIEW_SUBMISSION)
                .submitterPrincipalId("fleet-node:impl-edge")
                .build());
        Assert.assertTrue("WORKER_NODE must be allowed REVIEW_SUBMISSION for a distinct submitter",
                workerIndependentReview.isAllowed());

        // Same WORKER_NODE self-review remains blocked by the kernel self-review iron law.
        AuthorizationDecision workerSelfReview = guarded.evaluate(AuthorizationRequest.builder()
                .principal(escalatedWorker)
                .targetTenantId("tenant-a")
                .action(AuthAction.REVIEW_SUBMISSION)
                .submitterPrincipalId("node:edge-1")
                .build());
        Assert.assertFalse("WORKER_NODE candidate must be denied self-review", workerSelfReview.isAllowed());
        Assert.assertEquals(HarnessAuthorizationException.ERROR_SELF_REVIEW_DENIED,
                workerSelfReview.getErrorCode());

        // Worker peer messaging on its own node is denied by the minimal privilege subset.
        AuthorizationDecision workerPeerSend = guarded.evaluate(AuthorizationRequest.builder()
                .principal(escalatedWorker)
                .targetTenantId("tenant-a")
                .action(AuthAction.SEND_PEER_MESSAGE)
                .targetNodeId("edge-1")
                .build());
        Assert.assertFalse("WORKER_NODE must be denied SEND_PEER_MESSAGE", workerPeerSend.isAllowed());
        Assert.assertEquals(HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                workerPeerSend.getErrorCode());

        // Worker operating on another node's resource is denied even for an allowed action.
        AuthorizationDecision otherNode = guarded.evaluate(AuthorizationRequest.builder()
                .principal(escalatedWorker)
                .targetTenantId("tenant-a")
                .action(AuthAction.CLAIM_EXECUTION)
                .targetNodeId("edge-2")
                .build());
        Assert.assertFalse(otherNode.isAllowed());
        Assert.assertEquals(HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED, otherNode.getErrorCode());

        // Worker performing minimal execution actions for itself is allowed.
        AuthorizationDecision ownClaim = guarded.evaluate(AuthorizationRequest.builder()
                .principal(escalatedWorker)
                .targetTenantId("tenant-a")
                .action(AuthAction.CLAIM_EXECUTION)
                .targetNodeId("edge-1")
                .build());
        Assert.assertTrue(ownClaim.isAllowed());

        // 4. Expired principal is denied by kernel guard.
        AuthPrincipal expired = AuthPrincipal.builder()
                .principalId("expired-user")
                .tenantId("tenant-a")
                .role(TenantRole.TENANT_ADMIN)
                .expiresAtEpochMs(1_000L)
                .build();
        AuthorizationDecision expiredDecision = guarded.evaluate(AuthorizationRequest.builder()
                .principal(expired)
                .targetTenantId("tenant-a")
                .action(AuthAction.READ_LEDGER)
                .build());
        Assert.assertFalse(expiredDecision.isAllowed());
        Assert.assertEquals(HarnessAuthorizationException.ERROR_TOKEN_EXPIRED, expiredDecision.getErrorCode());
    }

    @Test
    public void jdbcRbacPermissionMatrixAndRoleManagementEnforcedPerTenant() {
        rbac.grantRole("tenant-a", "admin-a", TenantRole.TENANT_ADMIN, "dept-ops", "bootstrap");
        rbac.grantRole("tenant-a", "owner-a", TenantRole.WORK_OWNER, "dept-eng", "admin-a");
        rbac.grantRole("tenant-a", "member-a", TenantRole.MEMBER, "dept-eng", "admin-a");
        rbac.grantRole("tenant-a", "observer-a", TenantRole.OBSERVER, "dept-audit", "admin-a");

        // Verify tenant isolation of bindings
        rbac.grantRole("tenant-b", "admin-b", TenantRole.TENANT_ADMIN, "dept-b", "bootstrap");
        List<TenantRoleBinding> bindingsA = rbac.listTenantBindings("tenant-a");
        Assert.assertEquals(4, bindingsA.size());
        Assert.assertEquals(1, rbac.listTenantBindings("tenant-b").size());

        AuthPrincipal admin = principal("admin-a", "tenant-a");
        AuthPrincipal owner = principal("owner-a", "tenant-a");
        AuthPrincipal member = principal("member-a", "tenant-a");
        AuthPrincipal observer = principal("observer-a", "tenant-a");
        AuthPrincipal unbound = principal("stranger", "tenant-a");
        AuthPrincipal worker = AuthPrincipal.builder()
                .principalId("node:w1").tenantId("tenant-a").nodeId("w1").role(TenantRole.WORKER_NODE).build();

        // TENANT_ADMIN: allowed role admin, node management, governance (except self-review)
        Assert.assertTrue(eval(admin, "tenant-a", AuthAction.MANAGE_TENANT_ROLES, null).isAllowed());
        Assert.assertTrue(eval(admin, "tenant-a", AuthAction.APPROVE_NODE, null).isAllowed());
        Assert.assertTrue(eval(admin, "tenant-a", AuthAction.RESOLVE_DECISION, null).isAllowed());
        Assert.assertFalse(eval(admin, "tenant-a", AuthAction.REVIEW_SUBMISSION, "admin-a").isAllowed());
        Assert.assertFalse(eval(admin, "tenant-b", AuthAction.READ_LEDGER, null).isAllowed());

        // WORK_OWNER: allowed governance & node management, denied tenant role admin
        Assert.assertTrue(eval(owner, "tenant-a", AuthAction.RESOLVE_DECISION, null).isAllowed());
        Assert.assertTrue(eval(owner, "tenant-a", AuthAction.RESOLVE_ESCALATION, null).isAllowed());
        Assert.assertTrue(eval(owner, "tenant-a", AuthAction.GRANT_REVIEW_CONSENT, "member-a").isAllowed());
        Assert.assertTrue(eval(owner, "tenant-a", AuthAction.APPROVE_NODE, null).isAllowed());
        Assert.assertFalse(eval(owner, "tenant-a", AuthAction.MANAGE_TENANT_ROLES, null).isAllowed());

        // MEMBER: allowed task/submit/review others, denied high-risk governance & node management
        Assert.assertTrue(eval(member, "tenant-a", AuthAction.CREATE_TASK, null).isAllowed());
        Assert.assertTrue(eval(member, "tenant-a", AuthAction.SUBMIT_TASK, null).isAllowed());
        Assert.assertTrue(eval(member, "tenant-a", AuthAction.REVIEW_SUBMISSION, "owner-a").isAllowed());
        Assert.assertFalse(eval(member, "tenant-a", AuthAction.REVIEW_SUBMISSION, "member-a").isAllowed());
        Assert.assertFalse(eval(member, "tenant-a", AuthAction.RESOLVE_DECISION, null).isAllowed());
        Assert.assertFalse(eval(member, "tenant-a", AuthAction.GRANT_REVIEW_CONSENT, "owner-a").isAllowed());
        Assert.assertFalse(eval(member, "tenant-a", AuthAction.REVOKE_NODE, null).isAllowed());

        // OBSERVER: read-only
        Assert.assertTrue(eval(observer, "tenant-a", AuthAction.READ_LEDGER, null).isAllowed());
        Assert.assertTrue(eval(observer, "tenant-a", AuthAction.READ_DIRECTORY, null).isAllowed());
        Assert.assertTrue(eval(observer, "tenant-a", AuthAction.READ_NODES, null).isAllowed());
        Assert.assertFalse(eval(observer, "tenant-a", AuthAction.CREATE_TASK, null).isAllowed());
        Assert.assertFalse(eval(observer, "tenant-a", AuthAction.SUBMIT_TASK, null).isAllowed());

        // WORKER_NODE: minimal execution + independent read-only reviewer subset only
        Assert.assertTrue(eval(worker, "tenant-a", AuthAction.CLAIM_EXECUTION, null).isAllowed());
        Assert.assertTrue(eval(worker, "tenant-a", AuthAction.REPORT_EXECUTION_OUTCOME, null).isAllowed());
        Assert.assertTrue(eval(worker, "tenant-a", AuthAction.REVIEW_SUBMISSION, "member-a").isAllowed());
        Assert.assertFalse(eval(worker, "tenant-a", AuthAction.REVIEW_SUBMISSION, "node:w1").isAllowed());
        Assert.assertFalse(eval(worker, "tenant-a", AuthAction.SEND_PEER_MESSAGE, null).isAllowed());
        Assert.assertFalse(eval(worker, "tenant-a", AuthAction.GRANT_REVIEW_CONSENT, null).isAllowed());
        Assert.assertFalse(eval(worker, "tenant-a", AuthAction.COMPLETE_TASK, null).isAllowed());
        Assert.assertFalse(eval(worker, "tenant-a", AuthAction.UNREGISTER_NODE, null).isAllowed());
        Assert.assertFalse(eval(worker, "tenant-a", AuthAction.RESOLVE_DECISION, null).isAllowed());

        // Unbound user: denied even read
        Assert.assertFalse(eval(unbound, "tenant-a", AuthAction.READ_LEDGER, null).isAllowed());

        // Operator-checked grant/revoke: WORK_OWNER rejected, TENANT_ADMIN succeeds
        assertAuthThrows(HarnessAuthorizationException.ERROR_FORBIDDEN, new Runnable() {
            @Override
            public void run() {
                rbac.grantRole(owner, "tenant-a", "new-user", TenantRole.MEMBER, "dept-eng");
            }
        });
        rbac.grantRole(admin, "tenant-a", "new-user", TenantRole.MEMBER, "dept-eng");
        Set<TenantRole> roles = rbac.listRoles("tenant-a", "new-user");
        Assert.assertTrue(roles.contains(TenantRole.MEMBER));
        Assert.assertTrue(rbac.revokeRole(admin, "tenant-a", "new-user", TenantRole.MEMBER));
        Assert.assertTrue(rbac.listRoles("tenant-a", "new-user").isEmpty());
    }

    @Test
    public void singleOwnerAuthorizerWorksZeroConfigWhileStillEnforcingIronLaws() {
        SingleOwnerAuthorizer single = new SingleOwnerAuthorizer("default");
        AuthPrincipal localOwner = AuthPrincipal.builder()
                .principalId("local-owner")
                .tenantId("default")
                .role(TenantRole.WORK_OWNER)
                .build();
        Assert.assertTrue(single.evaluate(AuthorizationRequest.builder()
                .principal(localOwner)
                .targetTenantId("default")
                .action(AuthAction.RESOLVE_DECISION)
                .build()).isAllowed());

        // Owner consent/complete pass kernel guard (ledger governance enforces independent review),
        // while self-review submission remains blocked.
        Assert.assertTrue(single.evaluate(AuthorizationRequest.builder()
                .principal(localOwner)
                .targetTenantId("default")
                .action(AuthAction.GRANT_REVIEW_CONSENT)
                .submitterPrincipalId("local-owner")
                .build()).isAllowed());
        Assert.assertTrue(single.evaluate(AuthorizationRequest.builder()
                .principal(localOwner)
                .targetTenantId("default")
                .action(AuthAction.COMPLETE_TASK)
                .submitterPrincipalId("local-owner")
                .build()).isAllowed());

        // Self-review still blocked even in SingleOwnerAuthorizer!
        AuthorizationDecision selfReview = single.evaluate(AuthorizationRequest.builder()
                .principal(localOwner)
                .targetTenantId("default")
                .action(AuthAction.REVIEW_SUBMISSION)
                .submitterPrincipalId("local-owner")
                .build());
        Assert.assertFalse(selfReview.isAllowed());
        Assert.assertEquals(HarnessAuthorizationException.ERROR_SELF_REVIEW_DENIED, selfReview.getErrorCode());

        // Observer in single-owner mode stays read-only
        AuthPrincipal observer = AuthPrincipal.builder()
                .principalId("viewer")
                .tenantId("default")
                .role(TenantRole.OBSERVER)
                .build();
        Assert.assertTrue(single.evaluate(AuthorizationRequest.builder()
                .principal(observer)
                .targetTenantId("default")
                .action(AuthAction.READ_LEDGER)
                .build()).isAllowed());
        Assert.assertFalse(single.evaluate(AuthorizationRequest.builder()
                .principal(observer)
                .targetTenantId("default")
                .action(AuthAction.CREATE_TASK)
                .build()).isAllowed());
    }

    private AuthorizationDecision eval(AuthPrincipal principal,
                                       String targetTenant,
                                       AuthAction action,
                                       String submitter) {
        return rbac.evaluate(AuthorizationRequest.builder()
                .principal(principal)
                .targetTenantId(targetTenant)
                .action(action)
                .submitterPrincipalId(submitter)
                .build());
    }

    private static AuthPrincipal principal(String id, String tenantId) {
        return AuthPrincipal.builder().principalId(id).tenantId(tenantId).build();
    }

    private static void assertAuthThrows(String expectedCode, Runnable runnable) {
        try {
            runnable.run();
            Assert.fail("Expected HarnessAuthorizationException with code " + expectedCode);
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(expectedCode, ex.getErrorCode());
        }
    }
}
