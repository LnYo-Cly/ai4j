package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.agent.Agent;
import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.AgentOptions;
import io.github.lnyocly.ai4j.agent.memory.InMemoryAgentMemory;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.runtime.ReActRuntime;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.StaticToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Comprehensive verification for T2 Pillar 1 (concurrent lease scheduling,
 * monotonic fencing tokens, zero-event lightweight heartbeats, EPOCH_FENCED,
 * orphan lease reclamation) and Pillar 2 (dual-layer Task/Work budget &
 * consecutive-failure circuit breaker + Escalation generation).
 */
public class HarnessLeaseSchedulingAndBudgetTest {

    private static JdbcDataSource newH2DataSource(String prefix) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + prefix + "_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        return ds;
    }

    @Test
    public void concurrentClaimNextExecutionHasZeroDoubleClaimsAndHonorsPriorityTagsAndNode() throws Exception {
        JdbcDataSource ds = newH2DataSource("lease_conc");
        final JdbcHarnessStore store = JdbcHarnessStore.forTenant(ds, "tenant-sched", "h-sched");
        try {
            final HarnessCommandGateway gateway = new HarnessCommandGateway(store);
            HarnessActor human = HarnessActor.human("ops-sched");

            // Create 12 GPU-tagged tasks with ascending priorities 1..12
            for (int i = 1; i <= 12; i++) {
                String tid = "task-gpu-" + i;
                gateway.createTask(HarnessTaskSpec.builder()
                        .taskId(tid)
                        .scopeKey("scope-a")
                        .title("GPU task " + i)
                        .priority(i * 10)
                        .requiredTags(Arrays.asList("gpu", "linux"))
                        .build(), human);
                gateway.createExecution(HarnessExecutionSpec.builder()
                        .executionId("exe-gpu-" + i)
                        .taskId(tid)
                        .build(), human);
            }
            // Also create 1 node-pinned task for a different node & 1 task in another scope
            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-other-node")
                    .scopeKey("scope-a")
                    .title("Pinned to node-z")
                    .priority(999)
                    .targetNodeId("node-z")
                    .requiredTags(Collections.singletonList("gpu"))
                    .build(), human);
            gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-other-node")
                    .taskId("task-other-node")
                    .build(), human);

            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-scope-b")
                    .scopeKey("scope-b")
                    .title("Scope B task")
                    .priority(999)
                    .requiredTags(Collections.singletonList("gpu"))
                    .build(), human);
            gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-scope-b")
                    .taskId("task-scope-b")
                    .build(), human);

            // Worker lacking "gpu" tag must claim nothing in scope-a
            ExecutionRecord noMatch = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-cpu-only")
                    .nodeId("node-a")
                    .scopeKey("scope-a")
                    .workerTags(Collections.singletonList("linux"))
                    .leaseDurationMillis(30_000L)
                    .build());
            Assert.assertNull("worker missing required tag must not claim gpu task", noMatch);

            // First single claim must pick highest priority (exe-gpu-12, priority 120)
            ExecutionRecord highest = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-first")
                    .nodeId("node-a")
                    .scopeKey("scope-a")
                    .workerTags(Arrays.asList("gpu", "linux", "cuda"))
                    .leaseDurationMillis(30_000L)
                    .build());
            Assert.assertNotNull(highest);
            Assert.assertEquals("exe-gpu-12", highest.getExecutionId());
            Assert.assertEquals(1L, highest.getFencingToken());

            // Launch 16 concurrent threads racing for the remaining 11 GPU tasks in scope-a
            int threads = 16;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            final CountDownLatch ready = new CountDownLatch(threads);
            final CountDownLatch start = new CountDownLatch(1);
            List<Future<ExecutionRecord>> futures = new ArrayList<Future<ExecutionRecord>>();
            for (int t = 0; t < threads; t++) {
                final String workerId = "worker-race-" + t;
                futures.add(pool.submit(new Callable<ExecutionRecord>() {
                    @Override
                    public ExecutionRecord call() throws Exception {
                        ready.countDown();
                        start.await(10, TimeUnit.SECONDS);
                        return gateway.claimNextExecution(LeaseClaimRequest.builder()
                                .workerId(workerId)
                                .nodeId("node-a")
                                .scopeKey("scope-a")
                                .workerTags(Arrays.asList("gpu", "linux"))
                                .leaseDurationMillis(30_000L)
                                .build());
                    }
                }));
            }
            Assert.assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();

            Set<String> claimedIds = new HashSet<String>();
            claimedIds.add(highest.getExecutionId());
            int nonNullClaims = 0;
            for (Future<ExecutionRecord> future : futures) {
                ExecutionRecord rec = future.get(20, TimeUnit.SECONDS);
                if (rec != null) {
                    nonNullClaims++;
                    Assert.assertTrue("DOUBLE CLAIM detected for " + rec.getExecutionId(),
                            claimedIds.add(rec.getExecutionId()));
                    Assert.assertEquals(ExecutionStatus.RUNNING, rec.getStatus());
                    Assert.assertTrue(rec.getFencingToken() >= 1L);
                }
            }
            pool.shutdownNow();

            Assert.assertEquals("exactly 11 remaining GPU tasks should be claimed", 11, nonNullClaims);
            Assert.assertEquals(12, claimedIds.size());
            Assert.assertFalse(claimedIds.contains("exe-other-node"));
            Assert.assertFalse(claimedIds.contains("exe-scope-b"));

            // Now node-z claims its pinned task
            ExecutionRecord pinned = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-z")
                    .nodeId("node-z")
                    .scopeKey("scope-a")
                    .workerTags(Collections.singletonList("gpu"))
                    .leaseDurationMillis(30_000L)
                    .build());
            Assert.assertNotNull(pinned);
            Assert.assertEquals("exe-other-node", pinned.getExecutionId());
        } finally {
            store.close();
        }
    }

    @Test
    public void lightweightHeartbeatWritesZeroEventsAndEnforcesEpochFenced() throws Exception {
        JdbcDataSource ds = newH2DataSource("lease_hb");
        JdbcHarnessStore backing = JdbcHarnessStore.forTenant(ds, "tenant-hb", "h-hb");
        JdbcHarnessIncrementalStoreTest.NoFullStateStoreSpy spy =
                new JdbcHarnessIncrementalStoreTest.NoFullStateStoreSpy(backing);
        try {
            HarnessCommandGateway gateway = new HarnessCommandGateway(spy);
            HarnessActor human = HarnessActor.human("ops-hb");

            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-hb-1").title("Heartbeat test").build(), human);
            gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-hb-1").taskId("task-hb-1").build(), human);

            ExecutionRecord claimed = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-hb-1")
                    .leaseDurationMillis(5_000L)
                    .build());
            Assert.assertNotNull(claimed);
            Assert.assertEquals(1L, claimed.getFencingToken());

            // Snapshot event count & head version/seq before heartbeats
            long eventsBefore = backing.listEventsSince(0L, 1000).size();
            long[] headBefore = backing.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<long[]>() {
                @Override
                public long[] execute(HarnessIncrementalStore.ReadContext ctx) {
                    return new long[]{ctx.currentStateVersion(), ctx.currentHeadSeq()};
                }
            });
            LeaseRecord leaseBefore = backing.getLease(claimed.getLeaseId());
            Assert.assertNotNull(leaseBefore);

            Thread.sleep(25L);
            LeaseHeartbeatResult hb1 = gateway.heartbeatLease(
                    claimed.getExecutionId(), claimed.getLeaseId(),
                    claimed.getFencingToken(), "worker-hb-1", 60_000L);
            Assert.assertTrue("heartbeat must extend lease expiry",
                    hb1.getExpiresAtEpochMs() > leaseBefore.getExpiresAtEpochMs());

            LeaseHeartbeatResult hb2 = gateway.heartbeatLease(
                    claimed.getExecutionId(), claimed.getLeaseId(),
                    claimed.getFencingToken(), "worker-hb-1", 90_000L);
            Assert.assertTrue(hb2.getExpiresAtEpochMs() >= hb1.getExpiresAtEpochMs());

            // Verify ZERO new events and ZERO head version/seq changes
            Assert.assertEquals("heartbeat MUST NOT write ai4j_harness_events",
                    eventsBefore, backing.listEventsSince(0L, 1000).size());
            long[] headAfter = backing.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<long[]>() {
                @Override
                public long[] execute(HarnessIncrementalStore.ReadContext ctx) {
                    return new long[]{ctx.currentStateVersion(), ctx.currentHeadSeq()};
                }
            });
            Assert.assertEquals("heartbeat MUST NOT bump head state_version", headBefore[0], headAfter[0]);
            Assert.assertEquals("heartbeat MUST NOT bump head_seq", headBefore[1], headAfter[1]);

            // Negative checks: wrong fencing token -> EPOCH_FENCED
            try {
                gateway.heartbeatLease(claimed.getExecutionId(), claimed.getLeaseId(),
                        claimed.getFencingToken() + 1L, "worker-hb-1", 30_000L);
                Assert.fail("expected EPOCH_FENCED for wrong fencing token");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, expected.getErrorCode());
            }

            // Negative checks: wrong worker -> EPOCH_FENCED
            try {
                gateway.heartbeatLease(claimed.getExecutionId(), claimed.getLeaseId(),
                        claimed.getFencingToken(), "worker-impostor", 30_000L);
                Assert.fail("expected EPOCH_FENCED for wrong worker");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, expected.getErrorCode());
            }

            // Verify ZERO full-state load/update calls across the entire scheduling & heartbeat flow
            Assert.assertEquals(0, spy.getLoadCalls());
            Assert.assertEquals(0, spy.getUpdateCalls());
        } finally {
            backing.close();
        }
    }

    @Test
    public void orphanLeaseReclaimFencesOldWorkerAndRedispatchesWithHigherFencingToken() throws Exception {
        JdbcDataSource ds = newH2DataSource("lease_reclaim");
        JdbcHarnessStore backing = JdbcHarnessStore.forTenant(ds, "tenant-reclaim", "h-reclaim");
        JdbcHarnessIncrementalStoreTest.NoFullStateStoreSpy spy =
                new JdbcHarnessIncrementalStoreTest.NoFullStateStoreSpy(backing);
        try {
            HarnessCommandGateway gateway = new HarnessCommandGateway(spy);
            HarnessActor human = HarnessActor.human("ops-reclaim");

            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-orphan").title("Orphan task").build(), human);
            gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-orphan").taskId("task-orphan").build(), human);

            // Worker A claims with short lease and simulates crash
            ExecutionRecord claimA = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-A")
                    .leaseDurationMillis(80L)
                    .build());
            Assert.assertNotNull(claimA);
            Assert.assertEquals(1L, claimA.getFencingToken());

            Thread.sleep(130L);

            // Expired lease heartbeat must immediately fail with EPOCH_FENCED
            try {
                gateway.heartbeatLease(claimA.getExecutionId(), claimA.getLeaseId(),
                        claimA.getFencingToken(), "worker-A", 10_000L);
                Assert.fail("expired lease heartbeat must throw EPOCH_FENCED");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, expected.getErrorCode());
            }

            // Reclaim expired orphan lease with requeueReady=true
            LeaseReclaimResult reclaimed = gateway.reclaimExpiredLeases(true, 10);
            Assert.assertEquals(1, reclaimed.getReclaimedCount());
            Assert.assertEquals(1, reclaimed.getRequeuedCount());
            Assert.assertEquals(0, reclaimed.getMarkedUnknownCount());
            Assert.assertTrue(reclaimed.getFencedWorkerIds().contains("worker-A"));

            // Worker B claims the re-dispatched execution and receives strictly higher fencing token
            ExecutionRecord claimB = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-B")
                    .leaseDurationMillis(30_000L)
                    .build());
            Assert.assertNotNull(claimB);
            Assert.assertEquals("exe-orphan", claimB.getExecutionId());
            Assert.assertEquals("worker-B", claimB.getWorkerId());
            Assert.assertTrue("new fencing_token must be strictly greater than old token",
                    claimB.getFencingToken() > claimA.getFencingToken());

            // Late zombie Worker A attempt to persist outcome must fail with EPOCH_FENCED
            try {
                gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                        .executionId("exe-orphan")
                        .leaseId(claimA.getLeaseId())
                        .fencingToken(claimA.getFencingToken())
                        .status(ExecutionStatus.SUCCEEDED)
                        .outputText("stale write from zombie worker")
                        .build());
                Assert.fail("stale worker outcome must be fenced");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, expected.getErrorCode());
            }

            // Worker B persists outcome cleanly
            ExecutionRecord done = gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId("exe-orphan")
                    .leaseId(claimB.getLeaseId())
                    .fencingToken(claimB.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("completed by worker-B")
                    .build());
            Assert.assertEquals(ExecutionStatus.SUCCEEDED, done.getStatus());
            Assert.assertEquals("completed by worker-B", done.getOutputText());

            Assert.assertEquals(0, spy.getLoadCalls());
            Assert.assertEquals(0, spy.getUpdateCalls());
        } finally {
            backing.close();
        }
    }

    @Test
    public void taskAndWorkDualLayerBudgetAndConsecutiveFailureCircuitBreaker() {
        JdbcDataSource ds = newH2DataSource("budget_cb");
        JdbcHarnessStore backing = JdbcHarnessStore.forTenant(ds, "tenant-budget", "h-budget");
        JdbcHarnessIncrementalStoreTest.NoFullStateStoreSpy spy =
                new JdbcHarnessIncrementalStoreTest.NoFullStateStoreSpy(backing);
        try {
            HarnessCommandGateway gateway = new HarnessCommandGateway(spy);
            HarnessActor human = HarnessActor.human("supervisor-1");

            // 1) Task-level consecutive failure circuit breaker (with streak reset on success)
            TaskRecord failTask = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-fail-cb")
                    .title("Consecutive failure task")
                    .budgetPolicy(HarnessBudgetPolicy.builder()
                            .maxConsecutiveFailures(3)
                            .escalationTargetActorId("human:supervisor-1")
                            .build())
                    .build(), human);
            Assert.assertNotNull(failTask.getBudgetPolicy());

            // 2 failures -> still active
            Assert.assertFalse(gateway.reportSliceUsage("task-fail-cb", null,
                    HarnessSliceUsage.builder().failed(true).tokens(50).build()).isCircuitBroken());
            Assert.assertFalse(gateway.reportSliceUsage("task-fail-cb", null,
                    HarnessSliceUsage.builder().failed(true).tokens(50).build()).isCircuitBroken());
            // 1 success -> resets consecutive failure streak to 0
            HarnessBudgetReportResult afterSuccess = gateway.reportSliceUsage("task-fail-cb", null,
                    HarnessSliceUsage.builder().failed(false).tokens(50).build());
            Assert.assertFalse(afterSuccess.isCircuitBroken());
            Assert.assertEquals(0, afterSuccess.getTaskUsage().getConsecutiveFailures());
            // Now 3 consecutive failures -> trips circuit breaker
            gateway.reportSliceUsage("task-fail-cb", null, HarnessSliceUsage.builder().failed(true).build());
            gateway.reportSliceUsage("task-fail-cb", null, HarnessSliceUsage.builder().failed(true).build());
            HarnessBudgetReportResult tripped = gateway.reportSliceUsage("task-fail-cb", null,
                    HarnessSliceUsage.builder().failed(true).build());

            Assert.assertTrue(tripped.isCircuitBroken());
            Assert.assertEquals("TASK", tripped.getTrippedScope());
            Assert.assertEquals("consecutiveFailures", tripped.getTrippedDimension());
            Assert.assertEquals("3", tripped.getCurrentValue());
            Assert.assertEquals("3", tripped.getLimitValue());
            Assert.assertEquals(TaskStatus.BLOCKED, tripped.getTask().getStatus());
            Assert.assertNotNull("Escalation must be auto-created on circuit break", tripped.getEscalation());
            Assert.assertEquals(EscalationStatus.OPEN, tripped.getEscalation().getStatus());
            Assert.assertEquals("human:supervisor-1", tripped.getEscalation().getTargetActorId());
            Assert.assertEquals(Boolean.TRUE, tripped.getEscalation().getMetadata().get("circuitBreaker"));

            // New execution creation on circuit-broken task is rejected with BUDGET_EXCEEDED
            try {
                gateway.createExecution(HarnessExecutionSpec.builder().taskId("task-fail-cb").build());
                Assert.fail("blocked circuit-broken task must reject new executions");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_BUDGET_EXCEEDED, expected.getErrorCode());
            }

            // 2) Work-level dual-layer token/cost budget across two sibling tasks
            WorkRecord work = gateway.createWork("work-budget-1", "scope-b", "Shared Work",
                    "Enforce aggregate work budget",
                    HarnessBudgetPolicy.builder()
                            .maxTokens(1000L)
                            .maxCostUsd(1.50d)
                            .maxToolCalls(10)
                            .maxWallTimeMs(60_000L)
                            .build(),
                    null, human);
            TaskRecord tA = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-w-a").scopeKey("scope-b").title("Sibling A")
                    .budgetPolicy(HarnessBudgetPolicy.builder().maxTokens(5000L).build())
                    .build(), human);
            TaskRecord tB = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-w-b").scopeKey("scope-b").title("Sibling B")
                    .budgetPolicy(HarnessBudgetPolicy.builder().maxTokens(5000L).build())
                    .build(), human);
            gateway.attachTaskToWork(work.getWorkId(), tA.getTaskId(), human);
            gateway.attachTaskToWork(work.getWorkId(), tB.getTaskId(), human);

            // Create READY executions for both sibling tasks
            ExecutionRecord eA = gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-w-a").taskId("task-w-a").build(), human);
            gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-w-b").taskId("task-w-b").build(), human);

            // Sibling A consumes 600 tokens & $0.70 (within both Task & Work budgets)
            ExecutionRecord claimA = gateway.claimExecution(eA.getExecutionId(), "worker-1", 30_000L);
            gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(eA.getExecutionId())
                    .leaseId(claimA.getLeaseId())
                    .fencingToken(claimA.getFencingToken())
                    .status(ExecutionStatus.READY)
                    .sliceUsage(HarnessSliceUsage.builder()
                            .tokens(600L).costUsd(0.70d).toolCalls(2).wallTimeMs(500L).build())
                    .build());

            // Sibling B consumes 500 tokens & $0.40 -> Work cumulative tokens = 1100 > 1000 -> WORK trips!
            ExecutionRecord claimB = gateway.claimExecution("exe-w-b", "worker-2", 30_000L);
            gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId("exe-w-b")
                    .leaseId(claimB.getLeaseId())
                    .fencingToken(claimB.getFencingToken())
                    .status(ExecutionStatus.READY)
                    .sliceUsage(HarnessSliceUsage.builder()
                            .tokens(500L).costUsd(0.40d).toolCalls(2).wallTimeMs(600L).build())
                    .build());

            TaskRecord updatedB = gateway.getTask("task-w-b");
            WorkRecord updatedWork = gateway.getWork("work-budget-1");
            Assert.assertEquals(TaskStatus.BLOCKED, updatedB.getStatus());
            Assert.assertTrue(updatedWork.getBudgetUsage().isCircuitBroken());
            Assert.assertEquals("WORK", updatedWork.getBudgetUsage().getTrippedScope());
            Assert.assertEquals("tokens", updatedWork.getBudgetUsage().getTrippedDimension());
            Assert.assertEquals(1100L, updatedWork.getBudgetUsage().getTotalTokens());
            Assert.assertNotNull(updatedWork.getBudgetUsage().getEscalationId());

            // Sibling A's open READY slot must be cancelled and direct claim must fail with BUDGET_EXCEEDED
            Assert.assertNull(gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-3").scopeKey("scope-b").leaseDurationMillis(30_000L).build()));
            try {
                gateway.claimExecution(eA.getExecutionId(), "worker-3", 30_000L);
                Assert.fail("sibling task under circuit-broken Work must reject claimExecution");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_BUDGET_EXCEEDED, expected.getErrorCode());
            }

            // Zero full-state load/update calls across all budget operations
            Assert.assertEquals(0, spy.getLoadCalls());
            Assert.assertEquals(0, spy.getUpdateCalls());

            // Recovery (raise_budget_and_resume): raising Work budget clears BOTH Work & tripped-Task
            // circuitBroken flags and immediately re-enqueues sibling task's READY execution.
            WorkRecord raisedWork = gateway.setWorkBudgetPolicy("work-budget-1",
                    HarnessBudgetPolicy.builder().maxTokens(5000L).maxCostUsd(20.0d).build(), human);
            Assert.assertFalse(raisedWork.getBudgetUsage().isCircuitBroken());
            TaskRecord afterWorkRaiseB = gateway.getTask("task-w-b");
            Assert.assertFalse("raising Work budget must clear Work-tripped circuitBroken on member task",
                    afterWorkRaiseB.getBudgetUsage().isCircuitBroken());
            Assert.assertEquals("tripped task stays BLOCKED until explicitly resumed",
                    TaskStatus.BLOCKED, afterWorkRaiseB.getStatus());

            // Sibling A's existing READY execution is immediately claimable again
            ExecutionRecord reclaimedA = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-recover-a").scopeKey("scope-b").leaseDurationMillis(30_000L).build());
            Assert.assertNotNull("sibling READY execution must be re-enqueued after Work budget raise", reclaimedA);
            Assert.assertEquals(eA.getExecutionId(), reclaimedA.getExecutionId());

            // Resuming tripped task B -> ACTIVE immediately re-enqueues its existing READY execution
            TaskRecord resumedB = gateway.transitionTask("task-w-b", TaskStatus.ACTIVE, "work budget raised", human);
            Assert.assertEquals(TaskStatus.ACTIVE, resumedB.getStatus());
            ExecutionRecord reclaimedB = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-recover-b").scopeKey("scope-b").leaseDurationMillis(30_000L).build());
            Assert.assertNotNull("tripped task READY execution must be claimable after resume", reclaimedB);
            Assert.assertEquals("exe-w-b", reclaimedB.getExecutionId());

            // Zero full-state load/update calls across recovery as well
            Assert.assertEquals(0, spy.getLoadCalls());
            Assert.assertEquals(0, spy.getUpdateCalls());
        } finally {
            backing.close();
        }
    }

    @Test
    public void claimNextExecutionRequeuesSlotOnRecoverablePhase2SessionConflict() {
        JdbcDataSource ds = newH2DataSource("phase2_requeue");
        JdbcHarnessStore store = JdbcHarnessStore.forTenant(ds, "tenant-requeue", "h-requeue");
        try {
            HarnessCommandGateway gateway = new HarnessCommandGateway(store);
            HarnessActor human = HarnessActor.human("op-req");
            TaskRecord task1 = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-shared-sess-1")
                    .title("Shared session mutex task 1")
                    .scopeKey("scope-s")
                    .build(), human);
            TaskRecord task2 = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-shared-sess-2")
                    .title("Shared session mutex task 2")
                    .scopeKey("scope-s")
                    .build(), human);

            // Two unpinned READY executions across two tasks sharing the exact same sessionId
            ExecutionRecord e1 = gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-sess-1")
                    .taskId(task1.getTaskId())
                    .sessionId("shared-session-42")
                    .priority(10)
                    .build(), human);
            ExecutionRecord e2 = gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-sess-2")
                    .taskId(task2.getTaskId())
                    .sessionId("shared-session-42")
                    .priority(5)
                    .build(), human);

            // Worker 1 claims e1 and holds shared-session-42 mutex
            ExecutionRecord claimed1 = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-1").nodeId("node-1").scopeKey("scope-s").leaseDurationMillis(30_000L).build());
            Assert.assertNotNull(claimed1);
            Assert.assertEquals(e1.getExecutionId(), claimed1.getExecutionId());

            // Worker 2 attempts to claim next READY slot (e2) while shared-session-42 is still held ->
            // Phase 2 throws HarnessConflictException, but e2 MUST be re-enqueued (not stranded)
            // without pinning e2 to node-2!
            try {
                gateway.claimNextExecution(LeaseClaimRequest.builder()
                        .workerId("worker-2").nodeId("node-2").scopeKey("scope-s").leaseDurationMillis(30_000L).build());
                Assert.fail("Expected session mutex conflict while e1 holds shared-session-42");
            } catch (HarnessConflictException expected) {
                Assert.assertTrue(expected.getMessage().contains("session is already leased"));
            }

            // Verify e2 remained READY in entity store
            Assert.assertEquals(ExecutionStatus.READY, gateway.getExecution(e2.getExecutionId()).getStatus());

            // Worker 1 completes e1, releasing shared-session-42
            gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed1.getExecutionId())
                    .leaseId(claimed1.getLeaseId())
                    .fencingToken(claimed1.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("e1 done")
                    .build());

            // Worker 3 on a DIFFERENT node (node-3) can now claim e2 cleanly with monotonic fencing_token >= 2
            ExecutionRecord claimed2 = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-3").nodeId("node-3").scopeKey("scope-s").leaseDurationMillis(30_000L).build());
            Assert.assertNotNull("e2 must NOT be stranded after recoverable Phase 2 conflict", claimed2);
            Assert.assertEquals(e2.getExecutionId(), claimed2.getExecutionId());
            Assert.assertEquals(ExecutionStatus.RUNNING, claimed2.getStatus());
            Assert.assertTrue("fencing token must advance monotonically past the aborted claim",
                    claimed2.getFencingToken() >= 2L);
        } finally {
            store.close();
        }
    }

    @Test
    public void agentHarnessEdgeSliceReportingTripsCentralBudgetBreaker() {
        JdbcDataSource ds = newH2DataSource("agent_budget");
        JdbcHarnessStore store = JdbcHarnessStore.forTenant(ds, "tenant-agent-b", "h-agent-b");
        final AtomicInteger callCount = new AtomicInteger();
        AgentModelClient tokenHeavyModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                int n = callCount.incrementAndGet();
                return AgentModelResult.builder()
                        .outputText("slice-" + n + "-done")
                        .totalTokens(Long.valueOf(600L))
                        .toolCalls(new ArrayList<AgentToolCall>())
                        .memoryItems(new ArrayList<Object>())
                        .build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };

        AgentContext ctx = AgentContext.builder()
                .modelClient(tokenHeavyModel)
                .toolRegistry(StaticToolRegistry.empty())
                .toolExecutor(new ToolExecutor() {
                    @Override
                    public String execute(AgentToolCall call) {
                        return "ok";
                    }
                })
                .memory(new InMemoryAgentMemory())
                .options(AgentOptions.builder().maxSteps(2).build())
                .model("test-model")
                .build();
        Agent agent = new Agent(new ReActRuntime(), ctx, InMemoryAgentMemory::new);
        AgentHarness harness = AgentHarness.builder()
                .agent(agent)
                .store(store)
                .autoResume(false)
                .build();
        try {
            TaskRecord task = harness.getGateway().createTask(HarnessTaskSpec.builder()
                    .taskId("task-edge-budget")
                    .title("Edge reported budget task")
                    .budgetPolicy(HarnessBudgetPolicy.builder()
                            .maxTokens(1000L)
                            .build())
                    .build());

            // Slice 1: 600 tokens -> COMPLETED
            HarnessRunResult r1 = harness.runTask(task.getTaskId(), "first slice");
            Assert.assertEquals(HarnessRunStatus.COMPLETED, r1.getStatus());
            Assert.assertEquals(600L, harness.getGateway().getTask(task.getTaskId()).getBudgetUsage().getTotalTokens());

            // Slice 2: +600 = 1200 tokens > 1000 -> BLOCKED + Escalation
            HarnessRunResult r2 = harness.run(HarnessRunRequest.builder()
                    .taskId(task.getTaskId())
                    .parentExecutionId(r1.getExecution().getExecutionId())
                    .input("second slice")
                    .build());
            Assert.assertEquals(HarnessRunStatus.BLOCKED, r2.getStatus());
            TaskRecord blockedTask = harness.getGateway().getTask(task.getTaskId());
            Assert.assertEquals(TaskStatus.BLOCKED, blockedTask.getStatus());
            Assert.assertTrue(blockedTask.getBudgetUsage().isCircuitBroken());
            Assert.assertNotNull(blockedTask.getBudgetUsage().getEscalationId());
        } finally {
            harness.close();
        }
    }
}
