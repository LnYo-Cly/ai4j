package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.fleet.NodeApprovalResult;
import io.github.lnyocly.ai4j.harness.fleet.NodeEnrollmentRequest;
import io.github.lnyocly.ai4j.harness.fleet.NodeInviteIssueResult;
import io.github.lnyocly.ai4j.harness.fleet.OrphanHandoffExport;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * W07 verification covering separate human project membership vs device enrollment,
 * invite lifecycle (410 expired, 409 used, 403 principal mismatch, atomic concurrent accept),
 * approval, role changes with RBAC sync, revocation (session invalidation, device claim blocking,
 * real {@link OrphanHandoffExport} without private session leakage, no grant reuse on rejoin),
 * binding-spec read-back, and PG/H2 SQL dialect compatibility.
 */
public class W07ProjectMemberAndDeviceAuthTest {

    private static final String TENANT = "tenant-w07";
    private static final String PROJECT = "proj-alpha";

    private JdbcDataSource h2;
    private JdbcHarnessStore harnessStore;
    private HarnessCommandGateway gateway;
    private JdbcRbacAuthorizer rbac;
    private JdbcNodeOnboardingStore onboardingStore;
    private JdbcProjectMemberStore jdbcMemberStore;
    private StubIdentityProvider identityProvider;
    private AtomicLong fakeClock;
    private ProjectMemberService service;

    private AuthPrincipal admin;
    private AuthPrincipal lead;
    private AuthPrincipal bob;
    private AuthPrincipal charlie;

    @Before
    public void setUp() {
        h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:w07_members_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        h2.setUser("sa");
        h2.setPassword("");

        harnessStore = JdbcHarnessStore.multiTenant(h2, "hub-w07");
        gateway = new HarnessCommandGateway(harnessStore, HarnessContract.builder().build(), HarnessActor.agent("hub"));
        rbac = new JdbcRbacAuthorizer(h2, HarnessSqlDialect.H2, true, true);
        onboardingStore = new JdbcNodeOnboardingStore(h2, HarnessSqlDialect.H2, "hub-w07", rbac);
        jdbcMemberStore = new JdbcProjectMemberStore(h2, HarnessSqlDialect.H2, true);
        // Verify schema initialization is strictly idempotent on H2.
        jdbcMemberStore.initializeSchema();

        identityProvider = new StubIdentityProvider();
        fakeClock = new AtomicLong(1_700_000_000_000L);
        service = new ProjectMemberService(
                jdbcMemberStore,
                rbac,
                new Supplier<List<IdentityProvider>>() {
                    @Override
                    public List<IdentityProvider> get() {
                        return Collections.<IdentityProvider>singletonList(identityProvider);
                    }
                },
                gateway,
                "center-pilot-01",
                fakeClock::get);

        admin = AuthPrincipal.builder()
                .principalId("user-admin")
                .tenantId(TENANT)
                .displayName("Alice Admin")
                .email("alice@example.com")
                .role(TenantRole.TENANT_ADMIN)
                .build();
        lead = AuthPrincipal.builder()
                .principalId("user-lead")
                .tenantId(TENANT)
                .displayName("Liam Lead")
                .email("liam@example.com")
                .build();
        bob = AuthPrincipal.builder()
                .principalId("user-bob")
                .tenantId(TENANT)
                .displayName("Bob Builder")
                .email("bob@example.com")
                .build();
        charlie = AuthPrincipal.builder()
                .principalId("user-charlie")
                .tenantId(TENANT)
                .displayName("Charlie Reviewer")
                .email("charlie@example.com")
                .build();

        service.seedActiveMember(TENANT, PROJECT, "user-admin", "Alice Admin", "alice@example.com",
                ProjectMemberRole.ADMIN, "bootstrap");
        service.seedActiveMember(TENANT, PROJECT, "user-lead", "Liam Lead", "liam@example.com",
                ProjectMemberRole.PROJECT_LEAD, "user-admin");
    }

    @After
    public void tearDown() {
        gateway.close();
        AuthContext.clear();
        TenantContext.clear();
    }

    @Test
    public void inviteLifecycleExpiredUsedMismatchAndAuthorizationBoundaries() {
        // Unauthenticated caller cannot create invite
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                new Runnable() {
                    @Override
                    public void run() {
                        service.createInvite(null, PROJECT, ProjectInviteCreateRequest.builder()
                                .role(ProjectMemberRole.MEMBER).build());
                    }
                });

        // Targeted invite with 60s TTL, no approval required -> Bob accepts immediately -> ACTIVE + RBAC MEMBER
        ProjectInviteIssueResult bobInvite = service.createInvite(lead, PROJECT, ProjectInviteCreateRequest.builder()
                .role(ProjectMemberRole.MEMBER)
                .targetPrincipalId("user-bob")
                .ttlSeconds(60L)
                .requiresApproval(false)
                .build());
        Assert.assertNotNull(bobInvite.getToken());
        Assert.assertTrue(bobInvite.getToken().startsWith("pinv_"));
        Assert.assertEquals(fakeClock.get() + 60_000L, bobInvite.getExpiresAtEpochMs());

        // Charlie trying to accept Bob's targeted invite -> 403 INVITE_PRINCIPAL_MISMATCH (and does NOT burn invite)
        assertThrowsCode(HarnessAuthorizationException.class, ProjectMemberService.ERROR_INVITE_PRINCIPAL_MISMATCH,
                new Runnable() {
                    @Override
                    public void run() {
                        service.acceptInvite(charlie, bobInvite.getToken());
                    }
                });

        // Bob accepts his invite -> ACTIVE & synced to RBAC
        ProjectMemberRecord bobMember = service.acceptInvite(bob, bobInvite.getToken());
        Assert.assertEquals(ProjectMemberStatus.ACTIVE, bobMember.getStatus());
        Assert.assertEquals(ProjectMemberRole.MEMBER, bobMember.getRole());
        Assert.assertEquals(1L, bobMember.getGrantGeneration());
        Assert.assertTrue(rbac.listRoles(TENANT, "user-bob").contains(TenantRole.MEMBER));

        // Replaying the same invite token -> 409 INVITE_USED
        assertThrowsCode(HarnessConflictException.class, ProjectMemberService.ERROR_INVITE_USED, new Runnable() {
            @Override
            public void run() {
                service.acceptInvite(bob, bobInvite.getToken());
            }
        });

        // Ordinary MEMBER (Bob) MUST NEVER be allowed to create invites, approve, change roles, or revoke!
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.createInvite(bob, PROJECT, ProjectInviteCreateRequest.builder()
                                .role(ProjectMemberRole.MEMBER).build());
                    }
                });
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.changeRole(bob, PROJECT, "user-lead", ProjectMemberRole.MEMBER);
                    }
                });
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.revokeMember(bob, PROJECT, "user-lead", "unauthorized");
                    }
                });

        // Expired invite -> 410 INVITE_EXPIRED with re-invite hint
        final ProjectInviteIssueResult shortInvite = service.createInvite(admin, PROJECT,
                ProjectInviteCreateRequest.builder()
                        .role(ProjectMemberRole.REVIEWER)
                        .targetPrincipalId("user-charlie")
                        .ttlSeconds(10L)
                        .build());
        fakeClock.addAndGet(15_000L);
        try {
            service.acceptInvite(charlie, shortInvite.getToken());
            Assert.fail("Expected INVITE_EXPIRED");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(ProjectMemberService.ERROR_INVITE_EXPIRED, ex.getErrorCode());
            Assert.assertTrue(ex.getMessage().contains("brand-new single-use invite"));
        }

        // Approval-required invite -> PENDING_APPROVAL (no RBAC yet) -> approveMember -> ACTIVE + RBAC synced
        ProjectInviteIssueResult approvalInvite = service.createInvite(admin, PROJECT,
                ProjectInviteCreateRequest.builder()
                        .role(ProjectMemberRole.REVIEWER)
                        .targetPrincipalId("user-charlie")
                        .ttlSeconds(300L)
                        .requiresApproval(true)
                        .build());
        ProjectMemberRecord pendingCharlie = service.acceptInvite(charlie, approvalInvite.getToken());
        Assert.assertEquals(ProjectMemberStatus.PENDING_APPROVAL, pendingCharlie.getStatus());
        Assert.assertFalse("Pending member must not receive RBAC grant before approval",
                rbac.listRoles(TENANT, "user-charlie").contains(TenantRole.MEMBER));

        // Bob (ordinary MEMBER) cannot approve Charlie
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.approveMember(bob, PROJECT, "user-charlie");
                    }
                });

        ProjectMemberRecord activeCharlie = service.approveMember(lead, PROJECT, "user-charlie");
        Assert.assertEquals(ProjectMemberStatus.ACTIVE, activeCharlie.getStatus());
        Assert.assertEquals("user-lead", activeCharlie.getApprovedBy());
        Assert.assertTrue(rbac.listRoles(TENANT, "user-charlie").contains(TenantRole.MEMBER));

        // Change role REVIEWER -> PROJECT_LEAD -> ADMIN -> MEMBER and confirm RBAC sync each step
        ProjectMemberRecord promotedLead = service.changeRole(admin, PROJECT, "user-charlie",
                ProjectMemberRole.PROJECT_LEAD);
        Assert.assertEquals(ProjectMemberRole.PROJECT_LEAD, promotedLead.getRole());
        Set<TenantRole> leadRoles = rbac.listRoles(TENANT, "user-charlie");
        Assert.assertTrue(leadRoles.contains(TenantRole.WORK_OWNER));
        Assert.assertFalse(leadRoles.contains(TenantRole.MEMBER));

        ProjectMemberRecord promotedAdmin = service.changeRole(admin, PROJECT, "user-charlie", ProjectMemberRole.ADMIN);
        Assert.assertEquals(ProjectMemberRole.ADMIN, promotedAdmin.getRole());
        Set<TenantRole> adminRoles = rbac.listRoles(TENANT, "user-charlie");
        Assert.assertTrue("Project ADMIN maps to WORK_OWNER in project-scoped RBAC",
                adminRoles.contains(TenantRole.WORK_OWNER));
        Assert.assertFalse("Project ADMIN must NEVER write tenant-wide TENANT_ADMIN into ai4j_harness_tenant_roles",
                adminRoles.contains(TenantRole.TENANT_ADMIN));
    }

    @Test
    public void f1RoleHierarchyBlocksProjectLeadEscalationAndPreservesTenantAdminGrants() {
        // Persist a genuine tenant-level TENANT_ADMIN grant for user-admin and a second tenant admin user-root.
        rbac.grantRole(TENANT, "user-admin", TenantRole.TENANT_ADMIN, "tenant-ops", "bootstrap");
        rbac.grantRole(TENANT, "user-root", TenantRole.TENANT_ADMIN, "tenant-ops", "bootstrap");
        AuthPrincipal rootAdmin = AuthPrincipal.builder()
                .principalId("user-root").tenantId(TENANT).role(TenantRole.TENANT_ADMIN).build();

        // Seed a project-level ADMIN (non-TENANT_ADMIN) user-proj-admin.
        service.seedActiveMember(TENANT, PROJECT, "user-proj-admin", "Proj Admin", "pa@example.com",
                ProjectMemberRole.ADMIN, "user-admin");
        Assert.assertFalse("Seeding project ADMIN must not grant TENANT_ADMIN",
                rbac.listRoles(TENANT, "user-proj-admin").contains(TenantRole.TENANT_ADMIN));

        // 1. PROJECT_LEAD cannot invite an ADMIN
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.createInvite(lead, PROJECT, ProjectInviteCreateRequest.builder()
                                .role(ProjectMemberRole.ADMIN)
                                .targetPrincipalId("user-bob")
                                .ttlSeconds(300L)
                                .build());
                    }
                });

        // 2. PROJECT_LEAD cannot self-promote to ADMIN
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.changeRole(lead, PROJECT, "user-lead", ProjectMemberRole.ADMIN);
                    }
                });

        // 3. PROJECT_LEAD cannot demote or revoke project ADMIN or TENANT_ADMIN
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.changeRole(lead, PROJECT, "user-proj-admin", ProjectMemberRole.MEMBER);
                    }
                });
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.revokeMember(lead, PROJECT, "user-proj-admin", "unauthorized");
                    }
                });
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.changeRole(lead, PROJECT, "user-admin", ProjectMemberRole.MEMBER);
                    }
                });
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.revokeMember(lead, PROJECT, "user-admin", "unauthorized");
                    }
                });

        // 4. Even a project-only ADMIN cannot revoke a genuine TENANT_ADMIN
        final AuthPrincipal projAdminPrincipal = AuthPrincipal.builder()
                .principalId("user-proj-admin").tenantId(TENANT).build();
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_FORBIDDEN,
                new Runnable() {
                    @Override
                    public void run() {
                        service.revokeMember(projAdminPrincipal, PROJECT, "user-admin", "unauthorized");
                    }
                });

        // 5. Genuine TENANT_ADMIN revoking user-admin from one project MUST NEVER wipe pre-existing TENANT_ADMIN grant!
        service.revokeMember(rootAdmin, PROJECT, "user-admin", "rotated-off-project");
        Assert.assertTrue("Pre-existing TENANT_ADMIN role must survive single-project revocation",
                rbac.listRoles(TENANT, "user-admin").contains(TenantRole.TENANT_ADMIN));
    }

    @Test
    public void f2CrossProjectRbacIsolationPreventsNonMemberBypassAndRoleBleed() {
        final String projectBeta = "proj-beta";
        rbac.grantRole(TENANT, "user-admin", TenantRole.TENANT_ADMIN, "tenant-ops", "bootstrap");

        // Bob is ACTIVE MEMBER in proj-alpha, NOT a member of proj-beta.
        service.seedActiveMember(TENANT, PROJECT, "user-bob", "Bob", "bob@example.com",
                ProjectMemberRole.MEMBER, "user-admin");
        // Liam (user-lead) is ACTIVE PROJECT_LEAD (WORK_OWNER) in proj-alpha, and ONLY MEMBER in proj-beta.
        service.seedActiveMember(TENANT, projectBeta, "user-lead", "Liam", "liam@example.com",
                ProjectMemberRole.MEMBER, "user-admin");

        // (a) Bob has MEMBER in ai4j_harness_tenant_roles from proj-alpha, yet MUST be denied on proj-beta!
        Assert.assertTrue(rbac.listRoles(TENANT, "user-bob").contains(TenantRole.MEMBER));
        AuthorizationDecision bobAlphaRead = rbac.evaluate(AuthorizationRequest.builder()
                .principal(bob)
                .targetTenantId(TENANT)
                .action(AuthAction.READ_LEDGER)
                .resourceType("project")
                .resourceId(PROJECT)
                .attribute("projectId", PROJECT)
                .build());
        Assert.assertTrue(bobAlphaRead.isAllowed());

        AuthorizationDecision bobBetaRead = rbac.evaluate(AuthorizationRequest.builder()
                .principal(bob)
                .targetTenantId(TENANT)
                .action(AuthAction.READ_LEDGER)
                .resourceType("project")
                .resourceId(projectBeta)
                .attribute("projectId", projectBeta)
                .build());
        Assert.assertFalse("Non-member of proj-beta must be denied even if active in proj-alpha",
                bobBetaRead.isAllowed());
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE, bobBetaRead.getErrorCode());

        // (b) Liam has WORK_OWNER in ai4j_harness_tenant_roles from proj-alpha, yet MUST NOT get WORK_OWNER actions on proj-beta!
        Assert.assertTrue(rbac.listRoles(TENANT, "user-lead").contains(TenantRole.WORK_OWNER));
        AuthorizationDecision leadAlphaResolve = rbac.evaluate(AuthorizationRequest.builder()
                .principal(lead)
                .targetTenantId(TENANT)
                .action(AuthAction.RESOLVE_DECISION)
                .resourceType("project")
                .resourceId(PROJECT)
                .attribute("projectId", PROJECT)
                .build());
        Assert.assertTrue("PROJECT_LEAD in proj-alpha should be allowed WORK_OWNER action in proj-alpha",
                leadAlphaResolve.isAllowed());

        AuthorizationDecision leadBetaRead = rbac.evaluate(AuthorizationRequest.builder()
                .principal(lead)
                .targetTenantId(TENANT)
                .action(AuthAction.READ_LEDGER)
                .resourceType("project")
                .resourceId(projectBeta)
                .attribute("projectId", projectBeta)
                .build());
        Assert.assertTrue("MEMBER in proj-beta should be allowed READ_LEDGER in proj-beta", leadBetaRead.isAllowed());

        AuthorizationDecision leadBetaResolve = rbac.evaluate(AuthorizationRequest.builder()
                .principal(lead)
                .targetTenantId(TENANT)
                .action(AuthAction.RESOLVE_DECISION)
                .resourceType("project")
                .resourceId(projectBeta)
                .attribute("projectId", projectBeta)
                .build());
        Assert.assertFalse("PROJECT_LEAD from proj-alpha must NOT bleed WORK_OWNER privileges into proj-beta",
                leadBetaResolve.isAllowed());
        Assert.assertEquals(HarnessAuthorizationException.ERROR_FORBIDDEN, leadBetaResolve.getErrorCode());

        // (c) Genuine TENANT_ADMIN is still permitted on proj-beta.
        AuthorizationDecision adminBeta = rbac.evaluate(AuthorizationRequest.builder()
                .principal(admin)
                .targetTenantId(TENANT)
                .action(AuthAction.RESOLVE_DECISION)
                .resourceType("project")
                .resourceId(projectBeta)
                .attribute("projectId", projectBeta)
                .build());
        Assert.assertTrue("Genuine TENANT_ADMIN must remain permitted on proj-beta", adminBeta.isAllowed());
    }

    @Test
    public void f3PrivateTaskWithProjectScopeAndClaimedExecutionNeverLeaksIntoHandoffExport() {
        service.seedActiveMember(TENANT, PROJECT, "user-bob", "Bob", "bob@example.com",
                ProjectMemberRole.MEMBER, "user-admin");
        service.bindDeviceToMember(bob, PROJECT, "dev-bob-priv", "user-bob");

        final String privateTaskId;
        final String privateExecId;
        try (TenantContext.Scope ignored = TenantContext.open(TENANT)) {
            Map<String, Object> privMeta = new LinkedHashMap<String, Object>();
            privMeta.put("visibility", "PRIVATE");
            privMeta.put("privateSession", Boolean.TRUE);
            TaskRecord privateTask = gateway.createTask(HarnessTaskSpec.builder()
                    .scopeKey(PROJECT)
                    .title("Private draft inside project scope")
                    .targetNodeId("dev-bob-priv")
                    .metadata(privMeta)
                    .build(), HarnessActor.human("user-bob"));
            privateTaskId = privateTask.getTaskId();
            gateway.transitionTask(privateTaskId, TaskStatus.ACTIVE, null, HarnessActor.human("user-bob"));

            ExecutionRecord privExec = gateway.createExecution(HarnessExecutionSpec.builder()
                    .taskId(privateTaskId)
                    .scopeKey(PROJECT)
                    .targetNodeId("dev-bob-priv")
                    .build(), HarnessActor.human("user-bob"));
            ExecutionRecord claimedPriv = gateway.claimExecution(
                    privExec.getExecutionId(), "edge-worker:dev-bob-priv", 60_000L);
            privateExecId = claimedPriv.getExecutionId();
        }
        Assert.assertNotNull(privateTaskId);
        Assert.assertNotNull(privateExecId);

        ProjectMemberRevokeResult revokeResult = service.revokeMember(admin, PROJECT, "user-bob", "offboarded");
        Assert.assertEquals("Private task execution with scopeKey=PROJECT must produce ZERO handoff exports",
                0, revokeResult.getHandoffExports().size());
        Assert.assertEquals(0, revokeResult.getActiveTaskCount());
    }

    @Test
    public void f4AcceptingInviteAsAlreadyActiveMemberRejectedWithoutConsumingInviteOrDriftingRbac() {
        verifyAlreadyActiveInviteRejection(service, jdbcMemberStore, rbac, admin, lead, bob, PROJECT);

        InMemoryProjectMemberStore memStore = new InMemoryProjectMemberStore();
        ProjectMemberService memService = new ProjectMemberService(
                memStore, null, null, null, "center-mem", fakeClock::get);
        memService.seedActiveMember(TENANT, "proj-f4-mem", "user-admin", "Alice", "alice@example.com",
                ProjectMemberRole.ADMIN, "bootstrap");
        memService.seedActiveMember(TENANT, "proj-f4-mem", "user-lead", "Liam", "liam@example.com",
                ProjectMemberRole.PROJECT_LEAD, "user-admin");
        verifyAlreadyActiveInviteRejection(memService, memStore, null, admin, lead, bob, "proj-f4-mem");
    }

    private void verifyAlreadyActiveInviteRejection(final ProjectMemberService targetService,
                                                    ProjectMemberStore targetStore,
                                                    JdbcRbacAuthorizer targetRbac,
                                                    AuthPrincipal issuer,
                                                    final AuthPrincipal alreadyActiveLead,
                                                    AuthPrincipal newcomer,
                                                    String projectId) {
        final ProjectInviteIssueResult openDowngradeInvite = targetService.createInvite(issuer, projectId,
                ProjectInviteCreateRequest.builder()
                        .role(ProjectMemberRole.MEMBER)
                        .requiresApproval(true)
                        .ttlSeconds(300L)
                        .build());

        assertThrowsCode(HarnessConflictException.class, ProjectMemberService.ERROR_MEMBER_ALREADY_ACTIVE,
                new Runnable() {
                    @Override
                    public void run() {
                        targetService.acceptInvite(alreadyActiveLead, openDowngradeInvite.getToken());
                    }
                });

        // Membership and RBAC grant for already-active PROJECT_LEAD MUST remain completely unchanged.
        ProjectMemberRecord intact = targetStore.findMember(TENANT, projectId, alreadyActiveLead.getPrincipalId());
        Assert.assertNotNull(intact);
        Assert.assertEquals(ProjectMemberStatus.ACTIVE, intact.getStatus());
        Assert.assertEquals(ProjectMemberRole.PROJECT_LEAD, intact.getRole());
        if (targetRbac != null) {
            Assert.assertTrue(targetRbac.listRoles(TENANT, alreadyActiveLead.getPrincipalId())
                    .contains(TenantRole.WORK_OWNER));
        }

        // The invite MUST remain unconsumed (PENDING) so a genuine newcomer can still accept it.
        ProjectInviteRecord unconsumed = targetStore.findInviteById(TENANT, openDowngradeInvite.getInvite().getInviteId());
        Assert.assertNotNull(unconsumed);
        Assert.assertEquals(ProjectInviteStatus.PENDING, unconsumed.getStatus());

        ProjectMemberRecord newcomerJoined = targetService.acceptInvite(newcomer, openDowngradeInvite.getToken());
        Assert.assertEquals(ProjectMemberStatus.PENDING_APPROVAL, newcomerJoined.getStatus());
    }

    @Test
    public void atomicDuplicateAcceptRaceAllowsExactlyOneWinnerOnBothStores() throws Exception {
        verifyConcurrentAcceptRace(service, admin, "proj-race-jdbc");

        InMemoryProjectMemberStore memStore = new InMemoryProjectMemberStore();
        ProjectMemberService memService = new ProjectMemberService(
                memStore, null, null, null, "center-mem", fakeClock::get);
        memService.seedActiveMember(TENANT, "proj-race-mem", "user-admin", "Alice Admin", "alice@example.com",
                ProjectMemberRole.ADMIN, "bootstrap");
        verifyConcurrentAcceptRace(memService, admin, "proj-race-mem");
    }

    private void verifyConcurrentAcceptRace(final ProjectMemberService targetService,
                                            AuthPrincipal issuer,
                                            String projectId) throws Exception {
        final ProjectInviteIssueResult openInvite = targetService.createInvite(issuer, projectId,
                ProjectInviteCreateRequest.builder()
                        .role(ProjectMemberRole.MEMBER)
                        .ttlSeconds(300L)
                        .requiresApproval(false)
                        .build());

        final int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch go = new CountDownLatch(1);
        final AtomicInteger successes = new AtomicInteger(0);
        final AtomicInteger usedConflicts = new AtomicInteger(0);
        List<Future<Throwable>> futures = new ArrayList<Future<Throwable>>();

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit(new Callable<Throwable>() {
                @Override
                public Throwable call() {
                    AuthPrincipal racer = AuthPrincipal.builder()
                            .principalId("racer-" + idx)
                            .tenantId(TENANT)
                            .displayName("Racer " + idx)
                            .build();
                    ready.countDown();
                    try {
                        go.await();
                        targetService.acceptInvite(racer, openInvite.getToken());
                        successes.incrementAndGet();
                        return null;
                    } catch (HarnessConflictException conflict) {
                        if (ProjectMemberService.ERROR_INVITE_USED.equals(conflict.getErrorCode())) {
                            usedConflicts.incrementAndGet();
                            return null;
                        }
                        return conflict;
                    } catch (Throwable unexpected) {
                        return unexpected;
                    }
                }
            }));
        }

        ready.await();
        go.countDown();
        for (Future<Throwable> future : futures) {
            Throwable err = future.get();
            Assert.assertNull("Unexpected race error: " + err, err);
        }
        pool.shutdownNow();

        Assert.assertEquals("Exactly one concurrent accept must succeed", 1, successes.get());
        Assert.assertEquals("All other concurrent accepts must fail with INVITE_USED",
                threads - 1, usedConflicts.get());
    }

    @Test
    public void separateDeviceVsHumanCheckRevocationHandoffExportAndNoGrantReuse() {
        // 1. Enroll and approve a valid Fleet device via JdbcNodeOnboardingStore (device layer ONLY)
        NodeInviteIssueResult nodeInvite = onboardingStore.issueInvite(TENANT, "dev-bob-laptop", 60_000L, admin);
        FleetNodeRecord enrolled = onboardingStore.applyWithInvite(TENANT, NodeEnrollmentRequest.builder()
                .inviteCode(nodeInvite.getInviteCode())
                .nodeId("dev-bob-laptop")
                .displayName("Bob Laptop")
                .protocolVersion("1")
                .build());
        Assert.assertNotNull(enrolled);
        NodeApprovalResult approvedNode = onboardingStore.approveNode(TENANT, "dev-bob-laptop", admin);
        final AuthPrincipal devicePrincipal = onboardingStore.authenticateNodeToken(
                TENANT, "dev-bob-laptop", approvedNode.getCredentialToken());
        Assert.assertTrue(devicePrincipal.isWorkerNode());

        // 2. Valid enrolled device credential ALONE without active human project membership MUST be rejected (403 MEMBER_NOT_ACTIVE)
        assertThrowsCode(HarnessAuthorizationException.class, ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                new Runnable() {
                    @Override
                    public void run() {
                        service.verifyDeviceProjectAccess(devicePrincipal, PROJECT);
                    }
                });
        assertThrowsCode(HarnessAuthorizationException.class, ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                new Runnable() {
                    @Override
                    public void run() {
                        service.getBindingSpec(devicePrincipal, PROJECT);
                    }
                });
        assertThrowsCode(HarnessAuthorizationException.class, ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                new Runnable() {
                    @Override
                    public void run() {
                        service.listMembers(devicePrincipal, PROJECT);
                    }
                });
        AuthorizationDecision deviceOnlyRbac = rbac.evaluate(AuthorizationRequest.builder()
                .principal(devicePrincipal)
                .targetTenantId(TENANT)
                .action(AuthAction.CLAIM_EXECUTION)
                .resourceType("project")
                .resourceId(PROJECT)
                .targetNodeId("dev-bob-laptop")
                .attribute("projectId", PROJECT)
                .build());
        Assert.assertFalse(deviceOnlyRbac.isAllowed());
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE, deviceOnlyRbac.getErrorCode());

        // 3. Invite & activate Bob as a human member, issue Bob a session token, bind his device, configure binding-spec
        ProjectInviteIssueResult bobInvite = service.createInvite(admin, PROJECT, ProjectInviteCreateRequest.builder()
                .role(ProjectMemberRole.MEMBER)
                .targetPrincipalId("user-bob")
                .ttlSeconds(300L)
                .build());
        ProjectMemberRecord activeBob = service.acceptInvite(bob, bobInvite.getToken());
        Assert.assertEquals(ProjectMemberStatus.ACTIVE, activeBob.getStatus());

        String bobSessionToken = identityProvider.issueSession(TENANT, "user-bob",
                Collections.singleton(TenantRole.MEMBER));
        Assert.assertNotNull(identityProvider.verifyToken(bobSessionToken));

        service.bindDeviceToMember(bob, PROJECT, "dev-bob-laptop", "user-bob");
        service.configureBindingSpec(
                TENANT,
                PROJECT,
                "center-pilot-01",
                Arrays.asList("https://git.example.com/org/ai4j-sdk.git", "git@git.example.com:org/ai4j-sdk.git"),
                "sha256:repo-fp-abc123",
                true);

        // Device access & binding-spec now succeed cleanly for active human + bound device
        ProjectMemberRecord owner = service.verifyDeviceProjectAccess(devicePrincipal, PROJECT);
        Assert.assertEquals("user-bob", owner.getPrincipalId());

        ProjectBindingSpec specForBob = service.getBindingSpec(bob, PROJECT);
        Assert.assertEquals("center-pilot-01", specForBob.getCenterId());
        Assert.assertEquals(TENANT, specForBob.getTenantId());
        Assert.assertEquals(PROJECT, specForBob.getProjectId());
        Assert.assertEquals(2, specForBob.getAllowedRepoRemotes().size());
        Assert.assertEquals("sha256:repo-fp-abc123", specForBob.getRepoFingerprint());
        Assert.assertEquals(ProjectMemberStatus.ACTIVE, specForBob.getMemberStatus());
        Assert.assertEquals(ProjectMemberRole.MEMBER, specForBob.getMemberRole());
        Assert.assertTrue(specForBob.isApprovalRequired());
        Assert.assertTrue(specForBob.isDeviceBound());
        Assert.assertEquals(Collections.singletonList("dev-bob-laptop"), specForBob.getBoundDeviceIds());
        Assert.assertTrue(specForBob.isPrivateSessionsIsolated());

        // Seed active team task + running execution AND a private session task owned by Bob
        final String activeTaskId;
        final String activeExecId;
        final String privateTaskId;
        try (TenantContext.Scope ignored = TenantContext.open(TENANT)) {
            TaskRecord teamTask = gateway.createTask(HarnessTaskSpec.builder()
                    .scopeKey(PROJECT)
                    .title("Implement payment adapter")
                    .targetNodeId("dev-bob-laptop")
                    .requiredTags(Collections.singletonList("java8"))
                    .build(), HarnessActor.human("user-bob"));
            activeTaskId = teamTask.getTaskId();
            gateway.transitionTask(activeTaskId, TaskStatus.ACTIVE, null, HarnessActor.human("user-bob"));

            ExecutionRecord exec = gateway.createExecution(HarnessExecutionSpec.builder()
                    .taskId(activeTaskId)
                    .scopeKey(PROJECT)
                    .targetNodeId("dev-bob-laptop")
                    .requiredTags(Collections.singletonList("java8"))
                    .build(), HarnessActor.human("user-bob"));
            ExecutionRecord claimed = gateway.claimExecution(exec.getExecutionId(), "edge-worker:dev-bob-laptop", 60_000L);
            activeExecId = claimed.getExecutionId();

            // Private session task MUST NEVER leak into handoff exports!
            Map<String, Object> privMeta = new LinkedHashMap<String, Object>();
            privMeta.put("projectId", PROJECT);
            privMeta.put("visibility", "PRIVATE");
            privMeta.put("privateSession", Boolean.TRUE);
            TaskRecord privateTask = gateway.createTask(HarnessTaskSpec.builder()
                    .scopeKey("private:user-bob")
                    .title("Personal scratchpad notes")
                    .metadata(privMeta)
                    .build(), HarnessActor.human("user-bob"));
            privateTaskId = privateTask.getTaskId();
            gateway.transitionTask(privateTaskId, TaskStatus.ACTIVE, null, HarnessActor.human("user-bob"));
        }

        // Also create an unconsumed pending invite targeting Bob before revocation (must be invalidated on revoke!)
        final ProjectInviteIssueResult pendingInviteBeforeRevoke = service.createInvite(admin, PROJECT,
                ProjectInviteCreateRequest.builder()
                        .role(ProjectMemberRole.REVIEWER)
                        .targetPrincipalId("user-bob")
                        .ttlSeconds(300L)
                        .build());

        // 4. Revoke Bob -> immediate session invalidation, RBAC grant revocation, device claim block, handoff export!
        ProjectMemberRevokeResult revokeResult = service.revokeMember(admin, PROJECT, "user-bob", "offboarded");
        Assert.assertEquals(ProjectMemberStatus.REVOKED, revokeResult.getMember().getStatus());
        Assert.assertTrue(revokeResult.isSessionsRevoked());
        Assert.assertTrue(revokeResult.isRbacGrantsRevoked());
        Assert.assertEquals(Collections.singletonList("dev-bob-laptop"), revokeResult.getBlockedDeviceIds());
        Assert.assertEquals(1, revokeResult.getActiveTaskCount());
        Assert.assertEquals(1, revokeResult.getHandoffExports().size());

        OrphanHandoffExport export = revokeResult.getHandoffExports().get(0);
        Assert.assertEquals(activeTaskId, export.getTaskId());
        Assert.assertEquals(activeExecId, export.getExecutionId());
        Assert.assertEquals(OrphanHandoffExport.Status.PENDING_TAKEOVER, export.getStatus());
        Assert.assertNotEquals(privateTaskId, export.getTaskId());

        // Old session token is IMMEDIATELY invalidated
        assertThrowsCode(HarnessAuthorizationException.class, HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                new Runnable() {
                    @Override
                    public void run() {
                        identityProvider.verifyToken(bobSessionToken);
                    }
                });

        // Old RBAC roles are gone AND even a stale AuthPrincipal with embedded MEMBER role is rejected!
        Assert.assertTrue(rbac.listRoles(TENANT, "user-bob").isEmpty());
        AuthPrincipal staleBobPrincipal = bob.toBuilder().role(TenantRole.MEMBER).build();
        AuthorizationDecision staleDecision = rbac.evaluate(AuthorizationRequest.builder()
                .principal(staleBobPrincipal)
                .targetTenantId(TENANT)
                .action(AuthAction.READ_LEDGER)
                .build());
        Assert.assertFalse("Stale revoked principal must not reuse merged token roles", staleDecision.isAllowed());
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE, staleDecision.getErrorCode());

        // Owned device is IMMEDIATELY blocked from claiming new work (both with and without projectId attribute!)
        Assert.assertTrue(jdbcMemberStore.isDeviceBlockedForClaims(TENANT, "dev-bob-laptop", PROJECT));
        Assert.assertTrue(jdbcMemberStore.isDeviceBlockedForClaims(TENANT, "dev-bob-laptop", null));
        AuthorizationDecision blockedClaim = rbac.evaluate(AuthorizationRequest.builder()
                .principal(devicePrincipal)
                .targetTenantId(TENANT)
                .action(AuthAction.CLAIM_EXECUTION)
                .resourceType("execution")
                .targetNodeId("dev-bob-laptop")
                .build());
        Assert.assertFalse("Revoked member's device must be blocked from claiming new work", blockedClaim.isAllowed());
        Assert.assertEquals(ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE, blockedClaim.getErrorCode());

        // 5. Re-join CANNOT reuse old invites or resurrect via approve/role change!
        assertThrowsCode(HarnessConflictException.class, ProjectMemberService.ERROR_INVITE_USED, new Runnable() {
            @Override
            public void run() {
                service.acceptInvite(bob, bobInvite.getToken());
            }
        });
        assertThrowsCode(HarnessConflictException.class, ProjectMemberService.ERROR_INVITE_USED, new Runnable() {
            @Override
            public void run() {
                service.acceptInvite(bob, pendingInviteBeforeRevoke.getToken());
            }
        });
        assertThrowsCode(HarnessConflictException.class,
                ProjectMemberService.ERROR_MEMBER_REVOKED_REINVITE_REQUIRED, new Runnable() {
                    @Override
                    public void run() {
                        service.approveMember(admin, PROJECT, "user-bob");
                    }
                });
        assertThrowsCode(HarnessConflictException.class,
                ProjectMemberService.ERROR_MEMBER_REVOKED_REINVITE_REQUIRED, new Runnable() {
                    @Override
                    public void run() {
                        service.changeRole(admin, PROJECT, "user-bob", ProjectMemberRole.MEMBER);
                    }
                });

        // Brand-new invite grants fresh generation=2 membership, while old revoked device binding stays blocked!
        ProjectInviteIssueResult freshInvite = service.createInvite(admin, PROJECT, ProjectInviteCreateRequest.builder()
                .role(ProjectMemberRole.MEMBER)
                .targetPrincipalId("user-bob")
                .ttlSeconds(300L)
                .build());
        ProjectMemberRecord rejoined = service.acceptInvite(bob, freshInvite.getToken());
        Assert.assertEquals(ProjectMemberStatus.ACTIVE, rejoined.getStatus());
        Assert.assertEquals(2L, rejoined.getGrantGeneration());
        Assert.assertEquals(freshInvite.getInvite().getInviteId(), rejoined.getInviteId());
        Assert.assertNotEquals(bobInvite.getInvite().getInviteId(), rejoined.getInviteId());
        Assert.assertTrue("Prior revoked device binding must stay blocked until explicitly re-bound",
                jdbcMemberStore.isDeviceBlockedForClaims(TENANT, "dev-bob-laptop", PROJECT));
    }

    @Test
    public void postgresAndH2SchemaDdlCompatibilityAndRlsPolicies() {
        List<String> pgDdl = JdbcProjectMemberStore.schemaDdlStatements(HarnessSqlDialect.POSTGRESQL);
        List<String> h2Ddl = JdbcProjectMemberStore.schemaDdlStatements(HarnessSqlDialect.H2);

        Assert.assertTrue(pgDdl.size() > h2Ddl.size());
        String joinedPg = join(pgDdl);
        String joinedH2 = join(h2Ddl);

        for (String table : Arrays.asList(
                JdbcProjectMemberStore.TABLE_MEMBERS,
                JdbcProjectMemberStore.TABLE_INVITES,
                JdbcProjectMemberStore.TABLE_DEVICE_BINDINGS,
                JdbcProjectMemberStore.TABLE_BINDING_SPECS)) {
            Assert.assertTrue("PG DDL missing table " + table,
                    joinedPg.contains("CREATE TABLE IF NOT EXISTS " + table));
            Assert.assertTrue("H2 DDL missing table " + table,
                    joinedH2.contains("CREATE TABLE IF NOT EXISTS " + table));
            Assert.assertTrue("PG DDL missing FORCE RLS on " + table,
                    joinedPg.contains("ALTER TABLE " + table + " FORCE ROW LEVEL SECURITY"));
            Assert.assertTrue("PG DDL missing tenant isolation policy on " + table,
                    joinedPg.contains("p_" + table + "_tenant_isolation"));
        }
        Assert.assertTrue("PG binding_specs must use JSONB", joinedPg.contains("allowed_repo_remotes_json JSONB"));
        Assert.assertTrue("H2 binding_specs must use TEXT", joinedH2.contains("allowed_repo_remotes_json TEXT"));
        Assert.assertTrue("PG RLS must use fail-closed app.tenant_id setting",
                joinedPg.contains("NULLIF(current_setting('app.tenant_id', true), '')"));
        Assert.assertFalse("H2 DDL must not emit PG RLS policies", joinedH2.contains("ROW LEVEL SECURITY"));
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String item : items) {
            sb.append(item).append('\n');
        }
        return sb.toString();
    }

    private static <T extends Throwable> void assertThrowsCode(Class<T> exType, String expectedCode, Runnable action) {
        try {
            action.run();
            Assert.fail("Expected " + exType.getSimpleName() + " with code " + expectedCode);
        } catch (Throwable ex) {
            Assert.assertTrue("Expected " + exType.getSimpleName() + " but got " + ex.getClass().getName()
                    + ": " + ex.getMessage(), exType.isInstance(ex));
            if (ex instanceof io.github.lnyocly.ai4j.harness.HarnessStoreException) {
                Assert.assertEquals(expectedCode,
                        ((io.github.lnyocly.ai4j.harness.HarnessStoreException) ex).getErrorCode());
            }
        }
    }

    private static final class StubIdentityProvider implements IdentityProvider {

        private final Map<String, AuthPrincipal> activeTokens = new ConcurrentHashMap<String, AuthPrincipal>();
        private final Set<String> revokedTokens = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

        String issueSession(String tenantId, String principalId, Set<TenantRole> roles) {
            String token = "tok_" + UUID.randomUUID().toString().replace("-", "");
            activeTokens.put(token, AuthPrincipal.builder()
                    .principalId(principalId)
                    .tenantId(tenantId)
                    .roles(roles)
                    .build());
            return token;
        }

        @Override
        public String providerId() {
            return "stub-idp";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder().providerId("stub-idp").build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            if (revokedTokens.contains(token)) {
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                        "token revoked");
            }
            AuthPrincipal p = activeTokens.get(token);
            if (p == null) {
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                        "invalid token");
            }
            return p;
        }

        @Override
        public void revokeToken(String token) {
            if (token != null) {
                activeTokens.remove(token);
                revokedTokens.add(token);
            }
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
            List<String> toRevoke = new ArrayList<String>();
            for (Map.Entry<String, AuthPrincipal> entry : activeTokens.entrySet()) {
                AuthPrincipal p = entry.getValue();
                if (tenantId.equals(p.getTenantId()) && principalId.equals(p.getPrincipalId())) {
                    toRevoke.add(entry.getKey());
                }
            }
            for (String tok : toRevoke) {
                activeTokens.remove(tok);
                revokedTokens.add(tok);
            }
        }
    }
}
