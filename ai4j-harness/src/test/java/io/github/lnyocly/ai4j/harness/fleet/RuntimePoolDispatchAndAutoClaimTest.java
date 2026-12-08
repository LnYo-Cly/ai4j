package io.github.lnyocly.ai4j.harness.fleet;

import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStateMutation;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.SupervisoryAgenda;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.dispatch.DispatchCandidateMatch;
import io.github.lnyocly.ai4j.harness.dispatch.DispatchCandidateQuery;
import io.github.lnyocly.ai4j.harness.dispatch.HarnessDispatchService;
import io.github.lnyocly.ai4j.harness.dispatch.WriteSurfaceConflictDetector;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic unit tests covering runtime account health state transitions,
 * multi-signal dynamic dispatch scoring, write-surface conflict detection,
 * priority + conflict-aware FleetCenterService pulls, and AutoClaimWorker activeCount release.
 */
public class RuntimePoolDispatchAndAutoClaimTest {

    private static final HarnessActor ADMIN = HarnessActor.human("admin-ops");

    private HarnessCommandGateway newGateway() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:runtime_pool_" + UUID.randomUUID().toString().replace("-", "")
                + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        JdbcHarnessStore store = new JdbcHarnessStore(ds, "runtime-pool-test");
        return new HarnessCommandGateway(store, HarnessContract.builder().build(), ADMIN);
    }

    @Test
    public void testRuntimeAccountHealthStateRoutabilityAndFromString() {
        long now = 10_000L;

        Assert.assertTrue(RuntimeAccountHealthState.HEALTHY.isRoutable(now, 0L));
        Assert.assertTrue(RuntimeAccountHealthState.HEALTHY.isRoutable(now, 20_000L));

        Assert.assertTrue(RuntimeAccountHealthState.COOLDOWN_429.isRoutable(now, 0L));
        Assert.assertFalse(RuntimeAccountHealthState.COOLDOWN_429.isRoutable(now, 15_000L));
        Assert.assertTrue(RuntimeAccountHealthState.COOLDOWN_429.isRoutable(now, 10_000L));
        Assert.assertTrue(RuntimeAccountHealthState.COOLDOWN_429.isRoutable(now, 9_000L));

        Assert.assertTrue(RuntimeAccountHealthState.CIRCUIT_OPEN.isRoutable(now, 0L));
        Assert.assertFalse(RuntimeAccountHealthState.CIRCUIT_OPEN.isRoutable(now, 15_000L));
        Assert.assertTrue(RuntimeAccountHealthState.CIRCUIT_OPEN.isRoutable(now, 10_000L));

        Assert.assertFalse(RuntimeAccountHealthState.QUOTA_EXHAUSTED.isRoutable(now, 0L));
        Assert.assertFalse(RuntimeAccountHealthState.QUOTA_EXHAUSTED.isRoutable(now, 15_000L));
        Assert.assertTrue(RuntimeAccountHealthState.QUOTA_EXHAUSTED.isRoutable(now, 10_000L));
        Assert.assertTrue(RuntimeAccountHealthState.QUOTA_EXHAUSTED.isRoutable(now, 5_000L));

        Assert.assertFalse(RuntimeAccountHealthState.AUTH_EXPIRED.isRoutable(now, 0L));
        Assert.assertFalse(RuntimeAccountHealthState.AUTH_EXPIRED.isRoutable(now, 5_000L));
        Assert.assertFalse(RuntimeAccountHealthState.AUTH_EXPIRED.isRoutable(now, 20_000L));

        Assert.assertEquals(RuntimeAccountHealthState.HEALTHY, RuntimeAccountHealthState.fromString(null));
        Assert.assertEquals(RuntimeAccountHealthState.HEALTHY, RuntimeAccountHealthState.fromString(""));
        Assert.assertEquals(RuntimeAccountHealthState.HEALTHY, RuntimeAccountHealthState.fromString("unknown_state"));
        Assert.assertEquals(RuntimeAccountHealthState.COOLDOWN_429, RuntimeAccountHealthState.fromString("cooldown_429"));
        Assert.assertEquals(RuntimeAccountHealthState.CIRCUIT_OPEN, RuntimeAccountHealthState.fromString("circuit-open"));
        Assert.assertEquals(RuntimeAccountHealthState.QUOTA_EXHAUSTED, RuntimeAccountHealthState.fromString("QUOTA_EXHAUSTED"));
        Assert.assertEquals(RuntimeAccountHealthState.AUTH_EXPIRED, RuntimeAccountHealthState.fromString("auth_expired"));

        // Verify FleetNodeRecord defaults & affinityKeys deep copy
        FleetNodeRecord original = FleetNodeRecord.builder()
                .nodeId("node-copy")
                .status(FleetNodeStatus.ACTIVE)
                .affinityKeys(new ArrayList<String>(Collections.singletonList("scope:alpha")))
                .build();
        Assert.assertEquals(100, original.getWeight());
        Assert.assertEquals(5, original.getTier());
        Assert.assertEquals("default", original.getPoolGroup());
        Assert.assertEquals(-1, original.getQuotaRemaining());
        Assert.assertEquals(RuntimeAccountHealthState.HEALTHY, original.getHealthState());
        Assert.assertTrue(original.isHealthRoutable(now));

        FleetNodeRecord copied = original.copy();
        original.getAffinityKeys().add("mutated-key");
        Assert.assertEquals(Collections.singletonList("scope:alpha"), copied.getAffinityKeys());

        // Legacy JSON without new fields deserializes with safe defaults
        FleetNodeRecord legacy = HarnessJson.fromJson(
                "{\"nodeId\":\"legacy-node\",\"status\":\"ACTIVE\"}", FleetNodeRecord.class);
        Assert.assertEquals(100, legacy.getWeight());
        Assert.assertEquals(5, legacy.getTier());
        Assert.assertEquals("default", legacy.getPoolGroup());
        Assert.assertEquals(-1, legacy.getQuotaRemaining());
        Assert.assertEquals(RuntimeAccountHealthState.HEALTHY, legacy.getHealthState());
        Assert.assertTrue(legacy.isHealthRoutable(now));
        Assert.assertTrue(legacy.getAffinityKeys().isEmpty());
    }

    @Test
    public void testDynamicScoringAndHealthStateExclusionsAndHalfOpenRecovery() {
        HarnessCommandGateway gw = newGateway();
        try {
            FleetCenterService fleet = new FleetCenterService(gw);
            HarnessDispatchService dispatch = new HarnessDispatchService(gw);

            fleet.edgeJoin(EdgeJoinRequest.builder().nodeId("node-fast").tags(Collections.singletonList("java")).maxConcurrentExecutions(4).build());
            fleet.edgeJoin(EdgeJoinRequest.builder().nodeId("node-slow").tags(Collections.singletonList("java")).maxConcurrentExecutions(4).build());
            fleet.edgeJoin(EdgeJoinRequest.builder().nodeId("node-429").tags(Collections.singletonList("java")).maxConcurrentExecutions(4).build());
            fleet.edgeJoin(EdgeJoinRequest.builder().nodeId("node-quota").tags(Collections.singletonList("java")).maxConcurrentExecutions(4).build());
            fleet.edgeJoin(EdgeJoinRequest.builder().nodeId("node-auth").tags(Collections.singletonList("java")).maxConcurrentExecutions(4).build());
            fleet.edgeJoin(EdgeJoinRequest.builder().nodeId("node-circuit").tags(Collections.singletonList("java")).maxConcurrentExecutions(4).build());

            final long now = 100_000L;
            gw.getStore().update(new HarnessStateMutation() {
                @Override
                public HarnessState apply(HarnessState state) {
                    FleetNodeRecord fast = state.getFleetNodes().get("node-fast");
                    fast.setWeight(120);
                    fast.setEmaLatencyMs(120L);
                    fast.setErrorRate(0.0);
                    fast.setConsecutiveFailures(0);
                    fast.setQuotaRemaining(80);
                    fast.setAffinityKeys(Arrays.asList("repo:core", "coder-a"));
                    fast.setLastHeartbeatEpochMs(now);

                    FleetNodeRecord slow = state.getFleetNodes().get("node-slow");
                    slow.setWeight(80);
                    slow.setEmaLatencyMs(4_000L);
                    slow.setErrorRate(0.35);
                    slow.setConsecutiveFailures(2);
                    slow.setQuotaRemaining(5);
                    slow.setLastHeartbeatEpochMs(now);

                    FleetNodeRecord cool429 = state.getFleetNodes().get("node-429");
                    cool429.setHealthState(RuntimeAccountHealthState.COOLDOWN_429);
                    cool429.setCooldownUntilEpochMs(now + 30_000L);
                    cool429.setLastHeartbeatEpochMs(now);

                    FleetNodeRecord quota = state.getFleetNodes().get("node-quota");
                    quota.setHealthState(RuntimeAccountHealthState.QUOTA_EXHAUSTED);
                    quota.setCooldownUntilEpochMs(0L);
                    quota.setLastHeartbeatEpochMs(now);

                    FleetNodeRecord auth = state.getFleetNodes().get("node-auth");
                    auth.setHealthState(RuntimeAccountHealthState.AUTH_EXPIRED);
                    auth.setLastHeartbeatEpochMs(now);

                    FleetNodeRecord circuit = state.getFleetNodes().get("node-circuit");
                    circuit.setHealthState(RuntimeAccountHealthState.CIRCUIT_OPEN);
                    circuit.setCooldownUntilEpochMs(now + 60_000L);
                    circuit.setLastHeartbeatEpochMs(now);
                    return state;
                }
            });

            DispatchCandidateQuery query = DispatchCandidateQuery.builder()
                    .scopeKey("repo:core")
                    .agentId("coder-a")
                    .requiredTags(Collections.singletonList("java"))
                    .nowEpochMs(now)
                    .build();

            List<DispatchCandidateMatch> matches = dispatch.matchCandidates(query);
            Assert.assertEquals(6, matches.size());

            // Top 2 are eligible, ordered by score DESC (node-fast beats node-slow despite equal remaining capacity)
            Assert.assertEquals("node-fast", matches.get(0).getNodeId());
            Assert.assertTrue(matches.get(0).isEligible());
            Assert.assertEquals("node-slow", matches.get(1).getNodeId());
            Assert.assertTrue(matches.get(1).isEligible());
            Assert.assertTrue(matches.get(0).getScore() > matches.get(1).getScore());

            // Deterministic score on identical inputs
            List<DispatchCandidateMatch> repeat = dispatch.matchCandidates(query);
            Assert.assertEquals(matches.get(0).getScore(), repeat.get(0).getScore(), 0.000001);

            Map<String, DispatchCandidateMatch> byId = new LinkedHashMap<String, DispatchCandidateMatch>();
            for (DispatchCandidateMatch match : matches) {
                byId.put(match.getNodeId(), match);
            }

            Assert.assertFalse(byId.get("node-429").isEligible());
            Assert.assertTrue(byId.get("node-429").getMismatchReasons().contains("NODE_COOLDOWN_429"));
            Assert.assertEquals(-1000.0, byId.get("node-429").getScore(), 0.0001);

            Assert.assertFalse(byId.get("node-quota").isEligible());
            Assert.assertTrue(byId.get("node-quota").getMismatchReasons().contains("NODE_QUOTA_EXHAUSTED"));

            Assert.assertFalse(byId.get("node-auth").isEligible());
            Assert.assertTrue(byId.get("node-auth").getMismatchReasons().contains("NODE_AUTH_EXPIRED"));

            Assert.assertFalse(byId.get("node-circuit").isEligible());
            Assert.assertTrue(byId.get("node-circuit").getMismatchReasons().contains("NODE_CIRCUIT_OPEN"));

            // After cooldown expiry, COOLDOWN_429 transitions to half-open eligible while AUTH_EXPIRED & QUOTA stay excluded
            List<DispatchCandidateMatch> afterCooldown = dispatch.matchCandidates(query.toBuilder()
                    .nowEpochMs(now + 35_000L)
                    .build());
            Map<String, DispatchCandidateMatch> afterById = new LinkedHashMap<String, DispatchCandidateMatch>();
            for (DispatchCandidateMatch match : afterCooldown) {
                afterById.put(match.getNodeId(), match);
            }
            Assert.assertTrue(afterById.get("node-429").isEligible());
            Assert.assertTrue(afterById.get("node-429").getScore() > 0.0);
            Assert.assertFalse(afterById.get("node-auth").isEligible());
            Assert.assertFalse(afterById.get("node-quota").isEligible());
            Assert.assertFalse(afterById.get("node-circuit").isEligible());
        } finally {
            gw.close();
        }
    }

    @Test
    public void testWriteSurfaceConflictDetectorNormalizationExtractionAndOverlap() {
        Map<String, Object> metaA = new LinkedHashMap<String, Object>();
        metaA.put("writeScopes", Arrays.asList("./ai4j-cli\\src\\a.java", "ai4j-harness/src/"));
        metaA.put("files", "pom.xml, docs/guide.md; https://example.com/ignored/file.java");

        TaskRecord taskA = TaskRecord.builder()
                .taskId("task-a")
                .title("Fix `ai4j-cli/src/extra.java` bug")
                .goal("See https://github.com/org/repo/blob/main/fake/path.java and file:///tmp/local.txt; update `module/dir/` and ignore `HEALTHY` or `TaskStatus.DONE` and read/write")
                .plan("Modify ./scripts/check.mjs and verify HTTP/1.1 handling")
                .metadata(metaA)
                .build();

        Set<String> scopesA = WriteSurfaceConflictDetector.extractWriteScopes(taskA);
        Assert.assertTrue(scopesA.contains("ai4j-cli/src/a.java"));
        Assert.assertTrue(scopesA.contains("ai4j-harness/src"));
        Assert.assertTrue(scopesA.contains("pom.xml"));
        Assert.assertTrue(scopesA.contains("docs/guide.md"));
        Assert.assertTrue(scopesA.contains("ai4j-cli/src/extra.java"));
        Assert.assertTrue(scopesA.contains("module/dir"));
        Assert.assertTrue(scopesA.contains("scripts/check.mjs"));

        // Ensure URLs and bare/prose tokens were NOT extracted
        for (String scope : scopesA) {
            Assert.assertFalse("URL leaked into scopes: " + scope, scope.contains("example.com"));
            Assert.assertFalse("URL leaked into scopes: " + scope, scope.contains("github.com"));
            Assert.assertFalse("file URL leaked into scopes: " + scope, scope.contains("/tmp/local.txt"));
            Assert.assertNotEquals("HEALTHY", scope);
            Assert.assertNotEquals("TaskStatus.DONE", scope);
            Assert.assertNotEquals("read/write", scope);
            Assert.assertNotEquals("HTTP/1.1", scope);
        }

        // Prefix & disjoint overlap checks
        Assert.assertTrue(WriteSurfaceConflictDetector.scopesOverlap("ai4j-cli/src/a.java", "ai4j-cli/src/"));
        Assert.assertTrue(WriteSurfaceConflictDetector.scopesOverlap("./ai4j-cli\\src\\", "ai4j-cli/src/sub/b.java"));
        Assert.assertFalse(WriteSurfaceConflictDetector.scopesOverlap("ai4j-cli/src-extra/a.java", "ai4j-cli/src"));
        Assert.assertFalse(WriteSurfaceConflictDetector.scopesOverlap("ai4j-cli/src/a.java", "ai4j-desktop/src/b.tsx"));

        TaskRecord taskB = TaskRecord.builder()
                .taskId("task-b")
                .goal("Refactor `ai4j-cli/src/` package")
                .build();
        TaskRecord taskC = TaskRecord.builder()
                .taskId("task-c")
                .goal("Update `ai4j-desktop/src/b.tsx` styling")
                .build();
        TaskRecord taskSameId = TaskRecord.builder()
                .taskId("task-a")
                .goal("Same task id `ai4j-cli/src/a.java`")
                .build();

        Assert.assertTrue(WriteSurfaceConflictDetector.tasksOverlap(taskA, taskB));
        Assert.assertFalse(WriteSurfaceConflictDetector.tasksOverlap(taskA, taskC));
        Assert.assertFalse(WriteSurfaceConflictDetector.tasksOverlap(taskA, taskSameId));

        List<String> overlapping = WriteSurfaceConflictDetector.findOverlappingTaskIds(
                taskB, Arrays.asList(taskC, taskA, taskB));
        Assert.assertEquals(Collections.singletonList("task-a"), overlapping);
        Assert.assertTrue(WriteSurfaceConflictDetector.hasWriteSurfaceConflict(taskB, Arrays.asList(taskC, taskA)));
        Assert.assertFalse(WriteSurfaceConflictDetector.hasWriteSurfaceConflict(taskC, Arrays.asList(taskA, taskB)));
    }

    @Test
    public void testFleetPullPriorityWriteSurfaceIsolationAndHealthRejection() {
        HarnessCommandGateway gw = newGateway();
        try {
            FleetCenterService fleet = new FleetCenterService(gw);
            EdgeJoinResponse node1 = fleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-1")
                    .maxConcurrentExecutions(4)
                    .build());
            EdgeJoinResponse node2 = fleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-2")
                    .maxConcurrentExecutions(4)
                    .build());
            EdgeJoinResponse sickNode = fleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("node-sick")
                    .maxConcurrentExecutions(4)
                    .build());

            // Mark node-sick as unexpired COOLDOWN_429 -> pull MUST be rejected
            gw.getStore().update(new HarnessStateMutation() {
                @Override
                public HarnessState apply(HarnessState state) {
                    FleetNodeRecord sick = state.getFleetNodes().get("node-sick");
                    sick.setHealthState(RuntimeAccountHealthState.COOLDOWN_429);
                    sick.setCooldownUntilEpochMs(System.currentTimeMillis() + 60_000L);
                    return state;
                }
            });
            try {
                fleet.pullClaimableExecutions(ClaimPullRequest.builder()
                        .nodeId("node-sick")
                        .credentialToken(sickNode.getCredentialToken())
                        .maxCount(1)
                        .claimImmediately(true)
                        .build());
                Assert.fail("Expected unhealthy COOLDOWN_429 node pull to be rejected");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals("NODE_COOLDOWN_429", ex.getErrorCode());
            }

            // Create low-priority task first (priority=1, scope ai4j-cli/src/)
            TaskRecord lowPrioConflict = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-cli-dir")
                    .title("Refactor ai4j-cli/src/")
                    .priority(1)
                    .build(), ADMIN);
            gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-cli-dir")
                    .taskId(lowPrioConflict.getTaskId())
                    .priority(1)
                    .build());

            // Create high-priority task second (priority=10, scope ai4j-cli/src/a.java) -> conflicts with task-cli-dir
            TaskRecord highPrioCli = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-cli-file")
                    .title("Fix ai4j-cli/src/a.java")
                    .priority(10)
                    .build(), ADMIN);
            gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-cli-file")
                    .taskId(highPrioCli.getTaskId())
                    .priority(10)
                    .build());

            // Create medium-priority disjoint task (priority=5, scope ai4j-desktop/src/b.tsx)
            TaskRecord disjointDesktop = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-desktop-file")
                    .title("Update ai4j-desktop/src/b.tsx")
                    .priority(5)
                    .build(), ADMIN);
            gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-desktop-file")
                    .taskId(disjointDesktop.getTaskId())
                    .priority(5)
                    .build());

            // Single batch pull with maxCount=3: must claim priority=10 FIRST and disjoint priority=5 SECOND,
            // skipping conflicting priority=1 in the same batch!
            ClaimPullResponse batch = fleet.pullClaimableExecutions(ClaimPullRequest.builder()
                    .nodeId("node-1")
                    .credentialToken(node1.getCredentialToken())
                    .workerId("fleet-worker:node-1")
                    .maxCount(3)
                    .claimImmediately(true)
                    .leaseDurationMillis(60_000L)
                    .build());

            Assert.assertEquals(2, batch.getExecutions().size());
            Assert.assertEquals("exec-cli-file", batch.getExecutions().get(0).getExecutionId());
            Assert.assertEquals("exec-desktop-file", batch.getExecutions().get(1).getExecutionId());

            // Second node pulling while exec-cli-file is RUNNING must ALSO skip conflicting exec-cli-dir!
            ClaimPullResponse secondNodePull = fleet.pullClaimableExecutions(ClaimPullRequest.builder()
                    .nodeId("node-2")
                    .credentialToken(node2.getCredentialToken())
                    .workerId("fleet-worker:node-2")
                    .maxCount(2)
                    .claimImmediately(true)
                    .leaseDurationMillis(60_000L)
                    .build());
            Assert.assertTrue("Conflicting task must not be claimed while overlapping task is RUNNING",
                    secondNodePull.getExecutions().isEmpty());

            // Complete exec-cli-file -> now exec-cli-dir has no running write-surface conflict and IS claimed!
            ExecutionRecord runningCli = batch.getExecutions().get(0);
            fleet.persistOutcome(ExecutionOutcomeRequest.builder()
                    .nodeId("node-1")
                    .credentialToken(node1.getCredentialToken())
                    .outcome(HarnessExecutionOutcome.builder()
                            .executionId(runningCli.getExecutionId())
                            .leaseId(runningCli.getLeaseId())
                            .fencingToken(runningCli.getFencingToken())
                            .status(ExecutionStatus.SUCCEEDED)
                            .outputText("done")
                            .build())
                    .build());

            ClaimPullResponse afterFinishPull = fleet.pullClaimableExecutions(ClaimPullRequest.builder()
                    .nodeId("node-2")
                    .credentialToken(node2.getCredentialToken())
                    .workerId("fleet-worker:node-2")
                    .maxCount(2)
                    .claimImmediately(true)
                    .leaseDurationMillis(60_000L)
                    .build());
            Assert.assertEquals(1, afterFinishPull.getExecutions().size());
            Assert.assertEquals("exec-cli-dir", afterFinishPull.getExecutions().get(0).getExecutionId());
        } finally {
            gw.close();
        }
    }

    @Test
    public void testAutoClaimWorkerReleasesActiveCountWhenPersistOutcomeThrowsMidBatch() {
        final List<ExecutionRecord> fakeBatch = Arrays.asList(
                ExecutionRecord.builder().executionId("exe-1").leaseId("l-1").fencingToken(1L).build(),
                ExecutionRecord.builder().executionId("exe-2").leaseId("l-2").fencingToken(2L).build(),
                ExecutionRecord.builder().executionId("exe-3").leaseId("l-3").fencingToken(3L).build()
        );
        final AtomicInteger persistCalls = new AtomicInteger(0);

        FleetTransport failingTransport = new FleetTransport() {
            @Override
            public EdgeJoinResponse edgeJoin(EdgeJoinRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public EdgeSyncResponse edgeSync(EdgeSyncRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public ClaimPullResponse pullClaimableExecutions(ClaimPullRequest request) {
                return ClaimPullResponse.builder().executions(fakeBatch).build();
            }

            @Override
            public ExecutionRecord claimExecution(ExecutionClaimRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public ExecutionRecord persistOutcome(ExecutionOutcomeRequest request) {
                if (persistCalls.incrementAndGet() == 2) {
                    throw new IllegalStateException("simulated transport outage mid-batch");
                }
                return ExecutionRecord.builder()
                        .executionId(request.getOutcome().getExecutionId())
                        .status(ExecutionStatus.SUCCEEDED)
                        .build();
            }

            @Override
            public SupervisoryAgenda fetchAgenda(String nodeId, String credentialToken, String actorId, String scopeKey) {
                throw new UnsupportedOperationException();
            }

            @Override
            public SteerRecord steer(String nodeId, String credentialToken, SteerRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public ContentPinnedConsentRecord reviewConsent(String nodeId, String credentialToken, ConsentRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public EscalationRecord answerEscalation(String nodeId, String credentialToken, EscalationAnswerRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public UnregisterNodeResult unregisterNode(UnregisterNodeRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<OrphanHandoffExport> listOrphanExports(String scopeKey) {
                throw new UnsupportedOperationException();
            }

            @Override
            public ExecutionRecord takeoverOrphan(TakeoverOrphanRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void close() {
            }
        };

        AutoClaimWorker worker = new AutoClaimWorker(
                "node-worker",
                "worker-1",
                "tok-1",
                AutoClaimPolicy.builder().maxConcurrentExecutions(3).batchSize(3).build(),
                failingTransport);

        try {
            worker.runOnce(new AutoClaimWorker.ExecutionHandler() {
                @Override
                public HarnessExecutionOutcome execute(ExecutionRecord execution) {
                    return HarnessExecutionOutcome.builder()
                            .status(ExecutionStatus.SUCCEEDED)
                            .outputText("ok")
                            .build();
                }
            });
            Assert.fail("Expected IllegalStateException from persistOutcome");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("mid-batch"));
        }

        Assert.assertEquals("activeCount must return to 0 with no leak when persistOutcome throws mid-batch",
                0, worker.getActiveCount());
    }
}
