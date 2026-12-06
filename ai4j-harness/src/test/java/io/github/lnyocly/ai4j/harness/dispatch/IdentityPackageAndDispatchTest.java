package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.AgentBlueprintRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStateMutation;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.LeaseClaimRequest;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Comprehensive unit &amp; concurrency verification of M2 identity packages, capability-tag
 * dispatch, automatic independent review dispatch with self-review hard blocking, and
 * atomic disconnected/stale recovery across both JDBC H2 (incremental) and InMemory stores.
 */
public class IdentityPackageAndDispatchTest {

    private static final HarnessActor ADMIN = HarnessActor.human("admin-alice");
    private static final HarnessActor CODER = HarnessActor.agent("coder-agent");

    @Test
    public void testAgentAndSquadPackagesVersioningAndZeroCredentialGuard() {
        HarnessCommandGateway gw = newJdbcGateway();
        try (TenantContext.Scope ignored = TenantContext.open("tenant-pkg")) {
            IdentityPackageService pkgService = new IdentityPackageService(gw);

            // 1. Validate & reject invalid schema / bad name / Zero-Credential secret
            PackageValidationResult badSchema = pkgService.validateAgentPackage(AgentPackageManifest.builder()
                    .schema("unknown/v9")
                    .name("bad name!")
                    .build());
            Assert.assertFalse(badSchema.isValid());
            Assert.assertTrue(badSchema.getErrors().size() >= 2);

            AgentPackageManifest leakedManifest = AgentPackageManifest.builder()
                    .name("leaky-agent")
                    .role("coder")
                    .systemPrompt("Use key sk-live-secret1234567890 for API calls")
                    .build();
            PackageValidationResult secretValidation = pkgService.validateAgentPackage(leakedManifest);
            Assert.assertFalse(secretValidation.isValid());
            Assert.assertTrue(secretValidation.isZeroCredentialViolation());
            try {
                pkgService.installAgentPackage(leakedManifest, ADMIN);
                Assert.fail("Expected ZERO_CREDENTIAL_VIOLATION");
            } catch (HarnessValidationException ex) {
                Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION, ex.getErrorCode());
            }

            // 2. Install v1 & upgrade to v2 for Agent package
            AgentBlueprintRecord v1 = pkgService.installAgentPackage(AgentPackageManifest.builder()
                    .id("coder-agent")
                    .displayName("Java Coder")
                    .role("coder")
                    .model("gpt-5.4")
                    .systemPrompt("Implement Java 8 cleanly")
                    .capabilities(Arrays.asList("java", "maven"))
                    .requiredTags(Arrays.asList("jdk8", "maven"))
                    .allowedTools(Arrays.asList("read_file", "edit_file"))
                    .reviewEligible(false)
                    .build(), ADMIN);
            Assert.assertEquals("coder-agent@v1", v1.getBlueprintId());
            Assert.assertEquals(1L, v1.getVersion());
            Assert.assertTrue(v1.isActive());
            Assert.assertNotNull(v1.getMetadata().get(IdentityPackageService.META_PACKAGE_DIGEST));
            Assert.assertEquals("coder", v1.getMetadata().get(IdentityPackageService.META_ROLE));
            Assert.assertEquals(Boolean.FALSE, v1.getMetadata().get(IdentityPackageService.META_REVIEW_ELIGIBLE));

            AgentBlueprintRecord v2 = pkgService.installAgentPackage(AgentPackageManifest.builder()
                    .name("coder-agent")
                    .displayName("Java Coder v2")
                    .role("coder")
                    .model("gpt-5.4-pro")
                    .requiredTags(Arrays.asList("jdk8", "maven", "linux"))
                    .reviewEligible(false)
                    .build(), ADMIN);
            Assert.assertEquals(2L, v2.getVersion());
            Assert.assertTrue(v2.isActive());

            AgentPackageDetail agentDetail = pkgService.getAgentPackage("coder-agent");
            Assert.assertNotNull(agentDetail);
            Assert.assertEquals(2, agentDetail.getVersions().size());
            Assert.assertFalse(agentDetail.getVersions().get(0).isActive());
            Assert.assertTrue(agentDetail.getVersions().get(1).isActive());
            Assert.assertEquals("gpt-5.4-pro", agentDetail.getActive().getModel());

            // Install reviewer agent package
            pkgService.installAgentPackage(AgentPackageManifest.builder()
                    .name("strict-reviewer")
                    .role("reviewer")
                    .model("claude-4-sonnet")
                    .requiredTags(Arrays.asList("review", "jdk8"))
                    .reviewEligible(true)
                    .build(), ADMIN);
            Assert.assertEquals(2, pkgService.listActiveAgentPackages(null).size());

            // 3. Squad validation rejects missing agent reference & bad turn budget
            PackageValidationResult badSquad = pkgService.validateSquadPackage(SquadPackageManifest.builder()
                    .name("core-squad")
                    .leaderAgentId("missing-leader")
                    .memberAgentIds(Collections.singletonList("missing-member"))
                    .defaultLeaderTurnBudget(0)
                    .build());
            Assert.assertFalse(badSquad.isValid());
            Assert.assertTrue(badSquad.getErrors().size() >= 3);

            // Install Squad v1 & upgrade to v2
            SquadPackageRecord sq1 = pkgService.installSquadPackage(SquadPackageManifest.builder()
                    .name("core-squad")
                    .displayName("Core Delivery Squad")
                    .leaderAgentId("coder-agent")
                    .memberAgentIds(Collections.singletonList("strict-reviewer"))
                    .requiredTags(Collections.singletonList("gpu-none"))
                    .defaultLeaderTurnBudget(6)
                    .reviewPolicy("independent")
                    .build(), ADMIN);
            Assert.assertEquals("core-squad@v1", sq1.getSquadPackageId());
            Assert.assertEquals(1L, sq1.getVersion());
            Assert.assertTrue(sq1.isActive());
            Assert.assertNotNull(sq1.getPackageDigest());

            SquadPackageRecord sq2 = pkgService.installSquadPackage(SquadPackageManifest.builder()
                    .name("core-squad")
                    .displayName("Core Delivery Squad v2")
                    .leaderAgentId("coder-agent")
                    .memberAgentIds(Collections.singletonList("strict-reviewer"))
                    .requiredTags(Arrays.asList("jdk8", "ci"))
                    .defaultLeaderTurnBudget(8)
                    .reviewPolicy("strict-node-isolation")
                    .build(), ADMIN);
            Assert.assertEquals(2L, sq2.getVersion());

            SquadPackageDetail sqDetail = pkgService.getSquadPackage("core-squad");
            Assert.assertNotNull(sqDetail);
            Assert.assertEquals(2, sqDetail.getVersions().size());
            Assert.assertFalse(sqDetail.getVersions().get(0).isActive());
            Assert.assertEquals("core-squad@v2", sqDetail.getActive().getSquadPackageId());
            Assert.assertEquals(1, pkgService.listActiveSquadPackages(null).size());

            // Verify package.installed events were emitted
            int installedEventCount = 0;
            for (HarnessEventRecord ev : gw.eventsSince(0L, 100)) {
                if ("package.installed".equals(ev.getEventType())) {
                    installedEventCount++;
                }
            }
            Assert.assertEquals(5, installedEventCount);
        } finally {
            gw.close();
        }
    }

    @Test
    public void testCapabilityTagCandidateMatchingAndDispatch() {
        HarnessCommandGateway gw = newJdbcGateway();
        try (TenantContext.Scope ignored = TenantContext.open("tenant-dispatch")) {
            IdentityPackageService pkgService = new IdentityPackageService(gw);
            HarnessDispatchService dispatchService = new HarnessDispatchService(gw, pkgService);
            FleetCenterService fleet = new FleetCenterService(gw);

            pkgService.installAgentPackage(AgentPackageManifest.builder()
                    .name("gpu-coder")
                    .model("deepseek-coder")
                    .requiredTags(Arrays.asList("linux", "gpu"))
                    .build(), ADMIN);

            fleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-cpu")
                    .tags(Arrays.asList("linux", "cpu"))
                    .maxConcurrentExecutions(2)
                    .build());
            fleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-gpu")
                    .tags(Arrays.asList("linux", "gpu", "jdk8"))
                    .allowedAgents(Collections.singletonList("gpu-coder"))
                    .allowedScopeKeys(Collections.singletonList("repo:core"))
                    .maxConcurrentExecutions(2)
                    .build());
            fleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-revoked")
                    .tags(Arrays.asList("linux", "gpu"))
                    .maxConcurrentExecutions(4)
                    .build());
            fleet.revokeNode("node-revoked", "retired", ADMIN);

            List<DispatchCandidateMatch> matches = dispatchService.matchCandidates(DispatchCandidateQuery.builder()
                    .scopeKey("repo:core")
                    .agentId("gpu-coder")
                    .requiredTags(Collections.singletonList("jdk8"))
                    .build());
            Assert.assertEquals(3, matches.size());
            Assert.assertEquals("node-gpu", matches.get(0).getNodeId());
            Assert.assertTrue(matches.get(0).isEligible());
            Assert.assertEquals(2, matches.get(0).getRemainingCapacity());

            // Verify mismatch reasons on ineligible nodes
            Map<String, DispatchCandidateMatch> byId = new LinkedHashMap<String, DispatchCandidateMatch>();
            for (DispatchCandidateMatch m : matches) {
                byId.put(m.getNodeId(), m);
            }
            Assert.assertFalse(byId.get("node-cpu").isEligible());
            Assert.assertTrue(byId.get("node-cpu").getMismatchReasons().contains("MISSING_TAG:gpu"));
            Assert.assertFalse(byId.get("node-revoked").isEligible());
            Assert.assertTrue(byId.get("node-revoked").getMismatchReasons().contains("NODE_NOT_ACTIVE:REVOKED"));

            // Dispatch requiring eligible node succeeds with merged tags & model
            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-gpu-1")
                    .scopeKey("repo:core")
                    .title("Train adapter")
                    .build(), ADMIN);
            DispatchResult dispatched = dispatchService.dispatch(DispatchRequest.builder()
                    .taskId(task.getTaskId())
                    .agentId("gpu-coder")
                    .requiredTags(Collections.singletonList("jdk8"))
                    .requireEligibleNode(true)
                    .inputSummary("Run training step")
                    .build(), ADMIN);
            Assert.assertNotNull(dispatched.getExecution());
            Assert.assertEquals(ExecutionStatus.READY, dispatched.getExecution().getStatus());
            Assert.assertEquals("deepseek-coder", dispatched.getEffectiveTargetModel());
            Assert.assertEquals("gpu-coder", dispatched.getExecution().getAgentId());
            Assert.assertTrue(dispatched.getEffectiveRequiredTags().containsAll(Arrays.asList("linux", "gpu", "jdk8")));
            Assert.assertEquals(1, dispatched.getEligibleNodeCount());

            // Dispatch with unsatisfiable tag & requireEligibleNode=true throws NO_ELIGIBLE_NODE
            try {
                dispatchService.dispatch(DispatchRequest.builder()
                        .scopeKey("repo:core")
                        .requiredTags(Collections.singletonList("tpu-v5"))
                        .requireEligibleNode(true)
                        .build(), ADMIN);
                Assert.fail("Expected NO_ELIGIBLE_NODE");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessDispatchService.ERROR_NO_ELIGIBLE_NODE, ex.getErrorCode());
            }
        } finally {
            gw.close();
        }
    }

    @Test
    public void testDispatchReviewSelfReviewHardBlockAndClaimExclusion() {
        runReviewIsolationScenario(newJdbcGateway(), "tenant-review-jdbc");
        runReviewIsolationScenario(newInMemoryGateway(), null);
    }

    private void runReviewIsolationScenario(HarnessCommandGateway gw, String tenantId) {
        TenantContext.Scope scope = tenantId == null ? null : TenantContext.open(tenantId);
        try {
            IdentityPackageService pkgService = new IdentityPackageService(gw);
            HarnessDispatchService dispatchService = new HarnessDispatchService(gw, pkgService);
            FleetCenterService fleet = new FleetCenterService(gw);

            pkgService.installAgentPackage(AgentPackageManifest.builder()
                    .name("coder-agent")
                    .role("coder")
                    .requiredTags(Collections.singletonList("code"))
                    .reviewEligible(false)
                    .build(), ADMIN);
            pkgService.installAgentPackage(AgentPackageManifest.builder()
                    .name("independent-reviewer")
                    .role("reviewer")
                    .model("gpt-5.4-review")
                    .requiredTags(Collections.singletonList("review"))
                    .reviewEligible(true)
                    .build(), ADMIN);

            fleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-impl")
                    .tags(Arrays.asList("code", "review"))
                    .maxConcurrentExecutions(4)
                    .build());
            fleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-reviewer")
                    .tags(Arrays.asList("code", "review"))
                    .maxConcurrentExecutions(4)
                    .build());

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-rev-1")
                    .title("Implement dispatch review")
                    .build(), ADMIN);
            DispatchResult implDispatch = dispatchService.dispatch(DispatchRequest.builder()
                    .taskId(task.getTaskId())
                    .agentId("coder-agent")
                    .targetNodeId("node-impl")
                    .build(), ADMIN);

            ExecutionRecord claimedImpl = gw.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("edge-worker:node-impl")
                    .nodeId("node-impl")
                    .workerTags(Arrays.asList("code", "review"))
                    .leaseDurationMillis(60_000L)
                    .build());
            Assert.assertNotNull(claimedImpl);
            Assert.assertEquals(implDispatch.getExecution().getExecutionId(), claimedImpl.getExecutionId());

            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimedImpl.getExecutionId())
                    .leaseId(claimedImpl.getLeaseId())
                    .fencingToken(claimedImpl.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("Implemented feature")
                    .build());

            SubmissionRecord sub = gw.submitTask(task.getTaskId(), claimedImpl.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("Ready for independent review").build(), CODER);
            Assert.assertNotNull(sub.getSubmissionDigest());

            // 1. Explicit reviewerAgentId == submitter -> SELF_REVIEW_FORBIDDEN
            try {
                dispatchService.dispatchReview(ReviewDispatchRequest.builder()
                        .taskId(task.getTaskId())
                        .reviewerAgentId("coder-agent")
                        .build(), ADMIN);
                Assert.fail("Expected SELF_REVIEW_FORBIDDEN for same reviewerAgentId");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessDispatchService.ERROR_SELF_REVIEW_FORBIDDEN, ex.getErrorCode());
            }

            // 2. strictNodeIsolation=true with targetNodeId == implementationNodeId -> SELF_REVIEW_FORBIDDEN
            try {
                dispatchService.dispatchReview(ReviewDispatchRequest.builder()
                        .taskId(task.getTaskId())
                        .targetNodeId("node-impl")
                        .strictNodeIsolation(true)
                        .build(), ADMIN);
                Assert.fail("Expected SELF_REVIEW_FORBIDDEN for implementation node under strictNodeIsolation");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessDispatchService.ERROR_SELF_REVIEW_FORBIDDEN, ex.getErrorCode());
            }

            // 3. Valid independent review dispatch auto-picks reviewEligible package & excludes impl node + coder actor
            ReviewDispatchResult review1 = dispatchService.dispatchReview(ReviewDispatchRequest.builder()
                    .taskId(task.getTaskId())
                    .strictNodeIsolation(true)
                    .requireEligibleNode(true)
                    .build(), ADMIN);
            Assert.assertFalse(review1.isAlreadyDispatched());
            Assert.assertEquals("independent-reviewer", review1.getReviewerAgentId());
            Assert.assertEquals(ExecutionRecord.KIND_REVIEW, review1.getExecution().getExecutionKind());
            Assert.assertEquals(sub.getSubmissionId(), review1.getExecution().getReviewSubmissionId());
            Assert.assertEquals(sub.getSubmissionDigest(), review1.getExecution().getReviewSubmissionDigest());
            Assert.assertTrue(review1.getExcludedNodeIds().contains("node-impl"));
            Assert.assertTrue(review1.getExcludedActors().contains("coder-agent"));

            // 4. Second dispatchReview for same (taskId, submissionId, digest) is idempotent
            ReviewDispatchResult review2 = dispatchService.dispatchReview(ReviewDispatchRequest.builder()
                    .taskId(task.getTaskId())
                    .strictNodeIsolation(true)
                    .build(), ADMIN);
            Assert.assertTrue(review2.isAlreadyDispatched());
            Assert.assertEquals(review1.getExecution().getExecutionId(), review2.getExecution().getExecutionId());

            // 5. Implementation node AND submitter actor CANNOT claim the REVIEW execution (slot stays READY!)
            ExecutionRecord blockedByNode = gw.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("edge-worker:node-impl")
                    .nodeId("node-impl")
                    .workerTags(Arrays.asList("code", "review"))
                    .leaseDurationMillis(60_000L)
                    .build());
            Assert.assertNull("Implementation node must not claim its own review execution", blockedByNode);

            ExecutionRecord blockedByActor = gw.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("coder-agent")
                    .nodeId("node-reviewer")
                    .actorId("agent:coder-agent")
                    .workerTags(Arrays.asList("code", "review"))
                    .leaseDurationMillis(60_000L)
                    .build());
            Assert.assertNull("Original submitter actor must not claim its own review execution", blockedByActor);

            // Direct claimExecution by excluded actor throws SELF_REVIEW_FORBIDDEN
            try {
                gw.claimExecution(review1.getExecution().getExecutionId(), "agent:coder-agent", 60_000L);
                Assert.fail("Expected direct claimExecution to throw SELF_REVIEW_FORBIDDEN");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_SELF_REVIEW_FORBIDDEN, ex.getErrorCode());
            }

            // 6. Independent reviewer node + actor successfully claims & completes the REVIEW execution!
            ExecutionRecord claimedReview = gw.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("edge-worker:node-reviewer")
                    .nodeId("node-reviewer")
                    .actorId("agent:independent-reviewer")
                    .workerTags(Arrays.asList("code", "review"))
                    .leaseDurationMillis(60_000L)
                    .build());
            Assert.assertNotNull("Independent reviewer must be able to claim REVIEW execution on IN_REVIEW task", claimedReview);
            Assert.assertEquals(review1.getExecution().getExecutionId(), claimedReview.getExecutionId());

            ExecutionRecord completedReview = gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimedReview.getExecutionId())
                    .leaseId(claimedReview.getLeaseId())
                    .fencingToken(claimedReview.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("Independent review passed")
                    .build());
            Assert.assertEquals(ExecutionStatus.SUCCEEDED, completedReview.getStatus());
            // Implementation lastExecutionId must not be clobbered by review execution
            Assert.assertEquals(claimedImpl.getExecutionId(), gw.getTask(task.getTaskId()).getLastExecutionId());
        } finally {
            if (scope != null) {
                scope.close();
            }
            gw.close();
        }
    }

    @Test
    public void testAtomicRecoveryFencingAndConcurrentRecoverZeroDuplicates() throws Exception {
        final HarnessCommandGateway gw = newJdbcGateway();
        final String tenantId = "tenant-recover";
        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            final HarnessDispatchService dispatchService = new HarnessDispatchService(gw);
            FleetCenterService fleet = new FleetCenterService(gw);

            fleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-old")
                    .tags(Collections.singletonList("java"))
                    .maxConcurrentExecutions(2)
                    .build());
            fleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-new")
                    .tags(Arrays.asList("java", "fast"))
                    .maxConcurrentExecutions(2)
                    .build());

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-rec-1")
                    .title("Recover disconnected worker")
                    .build(), ADMIN);
            DispatchResult dispatched = dispatchService.dispatch(DispatchRequest.builder()
                    .taskId(task.getTaskId())
                    .requiredTags(Collections.singletonList("java"))
                    .build(), ADMIN);
            final ExecutionRecord claimedOld = gw.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("edge-worker:node-old")
                    .nodeId("node-old")
                    .workerTags(Collections.singletonList("java"))
                    .leaseDurationMillis(5_000L)
                    .build());
            Assert.assertNotNull(claimedOld);
            long oldToken = claimedOld.getFencingToken();
            String oldLeaseId = claimedOld.getLeaseId();

            // 1. Precondition mismatch fails cleanly
            try {
                dispatchService.recoverExecution(RecoverExecutionRequest.builder()
                        .executionId(claimedOld.getExecutionId())
                        .expectedFencingToken(Long.valueOf(oldToken + 99L))
                        .force(true)
                        .build(), ADMIN);
                Assert.fail("Expected RECOVERY_PRECONDITION_FAILED");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessDispatchService.ERROR_RECOVERY_PRECONDITION_FAILED, ex.getErrorCode());
            }

            // 2. Active lease on healthy node without force=true fails with EXECUTION_LEASE_STILL_ACTIVE
            try {
                dispatchService.recoverExecution(RecoverExecutionRequest.builder()
                        .executionId(claimedOld.getExecutionId())
                        .force(false)
                        .staleNodeThresholdMs(60_000L)
                        .build(), ADMIN);
                Assert.fail("Expected EXECUTION_LEASE_STILL_ACTIVE");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessDispatchService.ERROR_EXECUTION_LEASE_STILL_ACTIVE, ex.getErrorCode());
            }

            // 3. Simulate node disconnect (revoke node-old) + 8 concurrent recoverStaleDispatches races
            fleet.revokeNode("node-old", "heartbeat lost", ADMIN);

            int threads = 8;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            final CountDownLatch ready = new CountDownLatch(threads);
            final CountDownLatch start = new CountDownLatch(1);
            List<Future<RecoverDispatchReport>> futures = new ArrayList<Future<RecoverDispatchReport>>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(new Callable<RecoverDispatchReport>() {
                    @Override
                    public RecoverDispatchReport call() throws Exception {
                        try (TenantContext.Scope s = TenantContext.open(tenantId)) {
                            ready.countDown();
                            start.await(5L, TimeUnit.SECONDS);
                            return dispatchService.recoverStaleDispatches(RecoverStaleRequest.builder()
                                    .mode(RecoverMode.REQUEUE)
                                    .staleNodeThresholdMs(60_000L)
                                    .build(), ADMIN);
                        }
                    }
                }));
            }
            Assert.assertTrue(ready.await(5L, TimeUnit.SECONDS));
            start.countDown();

            int totalRecovered = 0;
            for (Future<RecoverDispatchReport> future : futures) {
                RecoverDispatchReport report = future.get(15L, TimeUnit.SECONDS);
                totalRecovered += report.getRecoveredCount();
            }
            pool.shutdownNow();
            Assert.assertEquals("Concurrent recovery must recover the execution strictly once", 1, totalRecovered);

            // 4. Only one healthy worker can claim the recovered execution and gets strictly higher fencingToken
            ExecutionRecord claimedNew = gw.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("edge-worker:node-new")
                    .nodeId("node-new")
                    .workerTags(Arrays.asList("java", "fast"))
                    .leaseDurationMillis(60_000L)
                    .build());
            Assert.assertNotNull(claimedNew);
            Assert.assertEquals(dispatched.getExecution().getExecutionId(), claimedNew.getExecutionId());
            Assert.assertTrue("New fencing token must strictly exceed old fencing token",
                    claimedNew.getFencingToken() > oldToken);
            Assert.assertNull("No duplicate READY lease slot may remain",
                    gw.claimNextExecution(LeaseClaimRequest.builder()
                            .workerId("edge-worker:node-extra")
                            .nodeId("node-new")
                            .workerTags(Arrays.asList("java", "fast"))
                            .leaseDurationMillis(60_000L)
                            .build()));

            // 5. Disconnected old worker's delayed outcome & heartbeat MUST fail with EPOCH_FENCED
            try {
                gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                        .executionId(claimedOld.getExecutionId())
                        .leaseId(oldLeaseId)
                        .fencingToken(oldToken)
                        .status(ExecutionStatus.SUCCEEDED)
                        .outputText("Late zombie output")
                        .build());
                Assert.fail("Expected EPOCH_FENCED for delayed outcome from fenced old worker");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, ex.getErrorCode());
            }

            // 6. Test REASSIGN mode & MARK_UNKNOWN mode via force=true
            RecoverExecutionResult reassigned = dispatchService.recoverExecution(RecoverExecutionRequest.builder()
                    .executionId(claimedNew.getExecutionId())
                    .mode(RecoverMode.REASSIGN)
                    .targetNodeId("node-new")
                    .requiredTags(Collections.singletonList("fast"))
                    .force(true)
                    .reason("Reassign to fast node")
                    .build(), ADMIN);
            Assert.assertTrue(reassigned.isRequeued());
            Assert.assertEquals("node-new", reassigned.getExecution().getTargetNodeId());
            Assert.assertEquals(Collections.singletonList("fast"), reassigned.getExecution().getRequiredTags());

            ExecutionRecord claimedAgain = gw.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("edge-worker:node-new")
                    .nodeId("node-new")
                    .workerTags(Arrays.asList("java", "fast"))
                    .leaseDurationMillis(60_000L)
                    .build());
            Assert.assertNotNull(claimedAgain);
            Assert.assertTrue(claimedAgain.getFencingToken() > claimedNew.getFencingToken());

            RecoverExecutionResult markedUnknown = dispatchService.recoverExecution(RecoverExecutionRequest.builder()
                    .executionId(claimedAgain.getExecutionId())
                    .mode(RecoverMode.MARK_UNKNOWN)
                    .force(true)
                    .reason("Side effects uncertain")
                    .build(), ADMIN);
            Assert.assertTrue(markedUnknown.isMarkedUnknown());
            Assert.assertEquals(ExecutionStatus.UNKNOWN, markedUnknown.getExecution().getStatus());
        } finally {
            gw.close();
        }
    }

    private static HarnessCommandGateway newJdbcGateway() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_dispatch_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(ds)
                .harnessId("dispatch-test")
                .requireTenantContext(true)
                .autoInitializeSchema(true)
                .build();
        return new HarnessCommandGateway(store, HarnessContract.builder().build(), ADMIN);
    }

    private static HarnessCommandGateway newInMemoryGateway() {
        return new HarnessCommandGateway(new MemoryTestStore("dispatch-mem"),
                HarnessContract.builder().build(), ADMIN);
    }

    private static final class MemoryTestStore implements HarnessStore {
        private HarnessState state;

        MemoryTestStore(String harnessId) {
            this.state = HarnessState.empty(harnessId);
        }

        @Override
        public synchronized HarnessState load() {
            return state.copy();
        }

        @Override
        public synchronized HarnessState update(HarnessStateMutation mutation) {
            HarnessState working = state.copy();
            HarnessState updated = mutation.apply(working);
            updated.setVersion(state.getVersion() + 1L);
            updated.setUpdatedAtEpochMs(System.currentTimeMillis());
            state = updated.copy();
            return state.copy();
        }
    }
}
