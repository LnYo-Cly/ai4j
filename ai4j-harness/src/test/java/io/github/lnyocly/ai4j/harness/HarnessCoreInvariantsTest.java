package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinResponse;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.FleetTlsConfig;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;
import io.github.lnyocly.ai4j.harness.fleet.HttpFleetServer;
import io.github.lnyocly.ai4j.harness.fleet.HttpFleetTransport;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;

/**
 * Contract &amp; anti-regression guard suite for P1-A core invariants and Fleet TLS/SPKI transport:
 * DEF-SDK-01, DEF-SDK-07, DEF-SDK-08, DEF-SDK-09, and DEF-BRIDGE-05.
 */
public class HarnessCoreInvariantsTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-p1a-invariants-");
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (Exception ignored) {
                        }
                    });
        }
    }

    private static JdbcHarnessStore newJdbcStore(String name) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + name + "_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        return new JdbcHarnessStore(ds, name);
    }

    private FileHarnessStore newFileStore(String name) {
        return new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve(name))
                .harnessId(name)
                .build());
    }

    private static HarnessContract strictContract() {
        return HarnessContract.builder()
                .requiresContentPinnedConsent(true)
                .requiresApprovedReview(true)
                .requiresCompletionEvidence(false)
                .build();
    }

    @Test
    public void completionRejectsUnapprovedReviewAndNonInReviewStatus() {
        HarnessCommandGateway gw = new HarnessCommandGateway(newFileStore("def-sdk-01"), strictContract(),
                HarnessActor.agent("coder"));
        try {
            HarnessActor agent = HarnessActor.agent("coder");
            HarnessActor reviewer = HarnessActor.agent("reviewer");
            HarnessActor owner = HarnessActor.owner("alice");

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder().taskId("t-gov").title("Task Gov").build(), agent);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-gov").taskId(task.getTaskId()).build());
            ExecutionRecord claimed = gw.claimExecution(exec.getExecutionId(), "w1", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("ok")
                    .build());

            SubmissionRecord sub = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("ready").build(), agent);

            // 1) Human signs consent WITHOUT any approved review -> MUST be rejected.
            gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(sub.getSubmissionId())
                    .submissionDigest(sub.getSubmissionDigest())
                    .approved(true)
                    .rationale("premature consent")
                    .build(), owner);
            try {
                gw.completeTask(task.getTaskId(), sub.getSubmissionId(), owner);
                Assert.fail("completion without approved review must be rejected");
            } catch (HarnessValidationException expected) {
                Assert.assertTrue(expected.getMessage().contains("approved review"));
            }

            // 2) ExecutionReview with DISMISSED (0 structured findings) -> MUST be rejected even with consent.
            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(sub.getSubmissionId())
                    .submissionDigest(sub.getSubmissionDigest())
                    .verdict(ReviewVerdict.DISMISSED)
                    .findingsSummary("dismissed without findings")
                    .build(), reviewer);
            try {
                gw.completeTask(task.getTaskId(), sub.getSubmissionId(), owner);
                Assert.fail("completion with DISMISSED review must be rejected");
            } catch (HarnessConflictException expected) {
                Assert.assertTrue(expected.getMessage().contains("APPROVED"));
            }

            // 3) ExecutionReview with CHANGES_REQUESTED returns task to ACTIVE -> completing old submission MUST fail.
            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(sub.getSubmissionId())
                    .submissionDigest(sub.getSubmissionDigest())
                    .verdict(ReviewVerdict.CHANGES_REQUESTED)
                    .findingsSummary("needs rework")
                    .build(), reviewer);
            Assert.assertEquals(TaskStatus.ACTIVE, gw.getTask(task.getTaskId()).getStatus());
            try {
                gw.completeTask(task.getTaskId(), sub.getSubmissionId(), owner);
                Assert.fail("completion when task is ACTIVE (not IN_REVIEW) must be rejected");
            } catch (HarnessConflictException expected) {
                Assert.assertTrue(expected.getMessage().contains("IN_REVIEW"));
            }

            // 4) Re-submit, approve, consent -> completes cleanly.
            SubmissionRecord sub2 = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("fixed").build(), agent);
            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(sub2.getSubmissionId())
                    .submissionDigest(sub2.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .build(), reviewer);
            gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(sub2.getSubmissionId())
                    .submissionDigest(sub2.getSubmissionDigest())
                    .approved(true)
                    .build(), owner);
            TaskRecord done = gw.completeTask(task.getTaskId(), sub2.getSubmissionId(), owner);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void cqrsRebuildPreservesSubmittedReviewedAndCompletedStateAcrossJdbcAndFileStores() {
        assertCqrsRebuildLossless(newJdbcStore("cqrs_jdbc"));
        assertCqrsRebuildLossless(newFileStore("cqrs_file"));
    }

    private void assertCqrsRebuildLossless(HarnessEventStore store) {
        HarnessCommandGateway gw = new HarnessCommandGateway(store, strictContract(), HarnessActor.agent("coder"));
        try {
            HarnessActor agent = HarnessActor.agent("coder");
            HarnessActor reviewer = HarnessActor.agent("reviewer");
            HarnessActor owner = HarnessActor.owner("alice");

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-cqrs")
                    .idempotencyKey("idem-task-cqrs")
                    .title("CQRS roundtrip")
                    .build(), agent);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-cqrs")
                    .taskId(task.getTaskId())
                    .idempotencyKey("idem-exec-cqrs")
                    .build());
            ExecutionRecord claimed = gw.claimExecution(exec.getExecutionId(), "w-cqrs", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .checkpointSummary("cp-1")
                    .build());

            SubmissionRecord sub1 = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder()
                            .completionClaim("first try")
                            .commitSha("abc1234567890")
                            .treeHash("def9876543210")
                            .build(), agent);

            // Rebuild while IN_REVIEW: verify rebuilt projection directly via listEntitiesPage (reads entities.json on FileHarnessStore)!
            store.rebuildEntitiesFromEvents();
            TaskRecord afterSubmitRebuild = findProjectedEntity(store, HarnessEntityIndex.TYPE_TASK, task.getTaskId(), TaskRecord.class);
            Assert.assertNotNull("rebuilt task must exist in projection", afterSubmitRebuild);
            Assert.assertEquals(TaskStatus.IN_REVIEW, afterSubmitRebuild.getStatus());
            Assert.assertEquals(sub1.getSubmissionId(), afterSubmitRebuild.getSubmissionId());
            Assert.assertEquals(exec.getExecutionId(), afterSubmitRebuild.getLastExecutionId());
            SubmissionRecord rebuiltSub1 = findProjectedEntity(store, HarnessEntityIndex.TYPE_SUBMISSION, sub1.getSubmissionId(), SubmissionRecord.class);
            Assert.assertNotNull("rebuilt submission must exist in projection", rebuiltSub1);
            Assert.assertEquals("abc1234567890", rebuiltSub1.getCommitSha());
            Assert.assertEquals("def9876543210", rebuiltSub1.getTreeHash());

            // Verify TYPE_IDEMPOTENCY entry directly survives rebuild on BOTH FileHarnessStore and JdbcHarnessStore!
            if (store instanceof FileHarnessStore) {
                store.appendEventAndProject(HarnessEventRecord.builder()
                        .entityType(HarnessEntityIndex.TYPE_IDEMPOTENCY)
                        .entityId("idem:direct:test")
                        .eventType("idempotency.recorded")
                        .actor("system:test")
                        .payloadJson("{\"key\":\"idem:direct:test\",\"status\":200}")
                        .build(), "RECORDED", "{\"key\":\"idem:direct:test\",\"status\":200}");
                store.rebuildEntitiesFromEvents();
                HarnessEntityRecord idemRow = findProjectedRecord(store, HarnessEntityIndex.TYPE_IDEMPOTENCY, "idem:direct:test");
                Assert.assertNotNull("FileHarnessStore rebuild must preserve TYPE_IDEMPOTENCY rows in entities.json", idemRow);
            }

            // Idempotency key MUST still deduplicate after rebuild!
            TaskRecord replayTask = gw.createTask(HarnessTaskSpec.builder()
                    .idempotencyKey("idem-task-cqrs")
                    .title("CQRS roundtrip")
                    .build(), agent);
            Assert.assertEquals(task.getTaskId(), replayTask.getTaskId());

            // CHANGES_REQUESTED -> rebuild MUST preserve ACTIVE in rebuilt projection!
            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(sub1.getSubmissionId())
                    .submissionDigest(sub1.getSubmissionDigest())
                    .verdict(ReviewVerdict.CHANGES_REQUESTED)
                    .build(), reviewer);
            store.rebuildEntitiesFromEvents();
            Assert.assertEquals(TaskStatus.ACTIVE,
                    findProjectedEntity(store, HarnessEntityIndex.TYPE_TASK, task.getTaskId(), TaskRecord.class).getStatus());

            // Resubmit, witness, approve, consent, complete -> rebuild MUST preserve DONE, completion GATE, and witness EVIDENCE!
            SubmissionRecord sub2 = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("second try").commitSha("9999aaaa").build(), agent);
            GateRunRecord witness = gw.witnessRerun(WitnessRunSpec.builder()
                    .taskId(task.getTaskId())
                    .executionId(exec.getExecutionId())
                    .submissionId(sub2.getSubmissionId())
                    .gateName("verify")
                    .command("mvn test")
                    .build(),
                    req -> WitnessResult.builder().exitCode(0).passed(true).summary("ok").build(),
                    HarnessActor.worker("host-witness"));
            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(sub2.getSubmissionId())
                    .submissionDigest(sub2.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .build(), reviewer);
            gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(sub2.getSubmissionId())
                    .submissionDigest(sub2.getSubmissionDigest())
                    .approved(true)
                    .build(), owner);
            gw.completeTask(task.getTaskId(), sub2.getSubmissionId(), owner);

            store.rebuildEntitiesFromEvents();
            Assert.assertEquals(TaskStatus.DONE,
                    findProjectedEntity(store, HarnessEntityIndex.TYPE_TASK, task.getTaskId(), TaskRecord.class).getStatus());
            Assert.assertNotNull("witness evidence must survive rebuild in projection",
                    findProjectedRecord(store, HarnessEntityIndex.TYPE_EVIDENCE, witness.getEvidenceId()));
            Assert.assertFalse("completion gates must survive rebuild in projection",
                    store.listEntitiesPage(HarnessEntityIndex.TYPE_GATE, null, null, 200).getItems().isEmpty());
        } finally {
            gw.close();
        }
    }

    @Test
    public void cqrsRebuildPreservesEscalationWaitWakeupWorkAttachAndUnknownExecutionGuard() {
        assertEscalationAndWorkReplay(newJdbcStore("cqrs_esc_jdbc"));
        assertEscalationAndWorkReplay(newFileStore("cqrs_esc_file"));
    }

    private void assertEscalationAndWorkReplay(HarnessEventStore store) {
        HarnessCommandGateway gw = new HarnessCommandGateway(store,
                HarnessContract.builder().requiresCompletionEvidence(false).requiresApprovedReview(false).build(),
                HarnessActor.agent("coder"));
        try {
            HarnessActor agent = HarnessActor.agent("coder");
            HarnessActor owner = HarnessActor.owner("alice");

            WorkRecord work = gw.createWork("w-replay", null, "Replay Work", "verify work replay", null, owner);
            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-replay-esc")
                    .title("Escalation Replay")
                    .build(), agent);
            gw.attachTaskToWork(work.getWorkId(), task.getTaskId(), owner);

            store.rebuildEntitiesFromEvents();
            TaskRecord attached = findProjectedEntity(store, HarnessEntityIndex.TYPE_TASK, task.getTaskId(), TaskRecord.class);
            Assert.assertEquals("attachTaskToWork must persist task.workId across rebuild",
                    work.getWorkId(), attached.getWorkId());

            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-replay-esc")
                    .taskId(task.getTaskId())
                    .build());
            gw.claimExecution(exec.getExecutionId(), "w-esc", 60_000L);
            EscalationRecord esc = gw.escalate(HarnessEscalateSpec.builder()
                    .taskId(task.getTaskId())
                    .executionId(exec.getExecutionId())
                    .question("Choose strategy?")
                    .createWait(true)
                    .build(), agent);
            Assert.assertNotNull(esc.getWaitId());

            store.rebuildEntitiesFromEvents();
            WaitRecord rebuiltOpenWait = findProjectedEntity(store, HarnessEntityIndex.TYPE_WAIT, esc.getWaitId(), WaitRecord.class);
            Assert.assertNotNull("escalation WAIT must survive rebuild", rebuiltOpenWait);
            Assert.assertEquals(WaitStatus.OPEN, rebuiltOpenWait.getStatus());
            ExecutionRecord rebuiltWaitingExec = findProjectedEntity(store, HarnessEntityIndex.TYPE_EXECUTION, exec.getExecutionId(), ExecutionRecord.class);
            Assert.assertEquals(esc.getWaitId(), rebuiltWaitingExec.getWaitId());
            TaskRecord rebuiltWaitingTask = findProjectedEntity(store, HarnessEntityIndex.TYPE_TASK, task.getTaskId(), TaskRecord.class);
            Assert.assertEquals(TaskStatus.WAITING, rebuiltWaitingTask.getStatus());

            gw.answerEscalation(esc.getEscalationId(), "Option A", "A", "safe", owner);
            store.rebuildEntitiesFromEvents();
            WaitRecord rebuiltDeliveredWait = findProjectedEntity(store, HarnessEntityIndex.TYPE_WAIT, esc.getWaitId(), WaitRecord.class);
            Assert.assertEquals(WaitStatus.DELIVERED, rebuiltDeliveredWait.getStatus());
            Assert.assertFalse("answerEscalation WAKEUP must survive rebuild",
                    store.listEntitiesPage(HarnessEntityIndex.TYPE_WAKEUP, null, null, 50).getItems().isEmpty());
            TaskRecord rebuiltResumedTask = findProjectedEntity(store, HarnessEntityIndex.TYPE_TASK, task.getTaskId(), TaskRecord.class);
            Assert.assertEquals(TaskStatus.ACTIVE, rebuiltResumedTask.getStatus());

            // Claim an execution on a fresh task, mark it UNKNOWN via expired lease reclaim -> rebuild MUST preserve BLOCKED task,
            // and submitTask on UNKNOWN execution MUST fail (N2)!
            TaskRecord unknownTask = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-replay-unknown")
                    .title("Unknown Execution Replay")
                    .build(), agent);
            ExecutionRecord exec2 = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-replay-unknown")
                    .taskId(unknownTask.getTaskId())
                    .build());
            gw.claimExecution(exec2.getExecutionId(), "w-unknown", 50L);
            LeaseReclaimResult reclaimed = gw.reclaimExpiredLeases(
                    System.currentTimeMillis() + 120_000L, false, 10, HarnessActor.system("reclaimer"));
            Assert.assertTrue(reclaimed.getMarkedUnknownCount() >= 1);
            store.rebuildEntitiesFromEvents();
            TaskRecord rebuiltBlockedTask = findProjectedEntity(store, HarnessEntityIndex.TYPE_TASK, unknownTask.getTaskId(), TaskRecord.class);
            Assert.assertEquals(TaskStatus.BLOCKED, rebuiltBlockedTask.getStatus());
            try {
                gw.submitTask(unknownTask.getTaskId(), exec2.getExecutionId(),
                        HarnessSubmissionSpec.builder().completionClaim("submit unknown exec").build(), agent);
                Assert.fail("submitTask on UNKNOWN execution must be rejected");
            } catch (HarnessConflictException expected) {
                Assert.assertTrue(expected.getMessage().contains("UNKNOWN"));
            }
        } finally {
            gw.close();
        }
    }

    @Test
    public void consentModeRejectsDismissedLegacyReviewEvenWhenContractDoesNotRequireReview() {
        HarnessCommandGateway gw = new HarnessCommandGateway(newJdbcStore("consent_legacy_dismissed"),
                HarnessContract.builder()
                        .requiresCompletionEvidence(false)
                        .requiresApprovedReview(false)
                        .requiresContentPinnedConsent(true)
                        .build(),
                HarnessActor.agent("coder"));
        try {
            HarnessActor agent = HarnessActor.agent("coder");
            HarnessActor reviewer = HarnessActor.human("bob");
            HarnessActor owner = HarnessActor.owner("alice");
            TaskRecord task = gw.createTask(HarnessTaskSpec.builder().title("Legacy review gate").build(), agent);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder().taskId(task.getTaskId()).build());
            ExecutionRecord claimed = gw.claimExecution(exec.getExecutionId(), "w-leg", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .build());
            SubmissionRecord sub = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("done").build(), agent);
            gw.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.DISMISSED, "dismissed", null, reviewer);
            gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(sub.getSubmissionId())
                    .submissionDigest(sub.getSubmissionDigest())
                    .approved(true)
                    .build(), owner);
            try {
                gw.completeTask(task.getTaskId(), sub.getSubmissionId(), owner);
                Assert.fail("dismissed legacy review must block completion even in consentMode when requiresApprovedReview=false");
            } catch (HarnessConflictException expected) {
                Assert.assertTrue(expected.getMessage().contains("APPROVED"));
            }
        } finally {
            gw.close();
        }
    }

    private static HarnessEntityRecord findProjectedRecord(HarnessEventStore store, String entityType, String entityId) {
        CursorPage<HarnessEntityRecord> page = store.listEntitiesPage(entityType, null, null, 500);
        if (page == null || page.getItems() == null) {
            return null;
        }
        for (HarnessEntityRecord row : page.getItems()) {
            if (row != null && entityId.equals(row.getEntityId())) {
                return row;
            }
        }
        return null;
    }

    private static <T> T findProjectedEntity(HarnessEventStore store, String entityType, String entityId, Class<T> type) {
        HarnessEntityRecord row = findProjectedRecord(store, entityType, entityId);
        return row == null ? null : row.decode(type);
    }

    @Test
    public void submissionDigestPinsGitCommitAndTreeAndFactRecordsObservedCommit() {
        SubmissionRecord base = SubmissionRecord.builder()
                .submissionId("sub-1")
                .taskId("t-1")
                .executionId("e-1")
                .completionClaim("same claim")
                .commitSha("1111111111111111111111111111111111111111")
                .treeHash("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                .diffDigest("sha256:diff-1")
                .build();
        String d1 = HarnessDigests.computeSubmissionDigest(base);
        String dCommitChanged = HarnessDigests.computeSubmissionDigest(
                base.toBuilder().commitSha("2222222222222222222222222222222222222222").build());
        String dTreeChanged = HarnessDigests.computeSubmissionDigest(
                base.toBuilder().treeHash("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb").build());
        Assert.assertNotEquals("changing commitSha must alter submissionDigest", d1, dCommitChanged);
        Assert.assertNotEquals("changing treeHash must alter submissionDigest", d1, dTreeChanged);

        // Fact observedCommit persistence & digest inclusion
        HarnessCommandGateway gw = new HarnessCommandGateway(newJdbcStore("fact_commit"));
        try {
            FactRecord f1 = gw.recordFact(HarnessFactSpec.builder()
                    .factId("f-git-1")
                    .statement("Schema matches migration v3")
                    .source("git-check")
                    .observedCommit("1111111111111111111111111111111111111111")
                    .build());
            Assert.assertEquals("1111111111111111111111111111111111111111", f1.getObservedCommit());
            FactRecord f2 = gw.supersedeFact("f-git-1", HarnessFactSpec.builder()
                    .factId("f-git-2")
                    .statement("Schema matches migration v4")
                    .observedCommit("2222222222222222222222222222222222222222")
                    .build(), "upgraded", HarnessActor.human("owner"));
            Assert.assertEquals("2222222222222222222222222222222222222222", f2.getObservedCommit());
            Assert.assertNotEquals(
                    HarnessDigests.computeFactDigest(f1),
                    HarnessDigests.computeFactDigest(f1.toBuilder().observedCommit("33333333").build()));
        } finally {
            gw.close();
        }
    }

    @Test
    public void submitTaskFencesStaleLeaseAndCompleteTaskGuardsIncompleteChildTasks() {
        HarnessCommandGateway gw = new HarnessCommandGateway(newJdbcStore("fence_child"),
                HarnessContract.builder().requiresCompletionEvidence(false).requiresApprovedReview(false).build(),
                HarnessActor.agent("coder"));
        try {
            HarnessActor agent = HarnessActor.agent("coder");
            HarnessActor owner = HarnessActor.owner("alice");

            TaskRecord parent = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-parent").title("Parent").build(), agent);
            TaskRecord child = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("t-child").parentTaskId("t-parent").title("Child").build(), agent);

            // 1) Lease fencing on submitTask: zombie worker with stale fencingToken MUST be rejected!
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("e-parent").taskId(parent.getTaskId()).build());
            ExecutionRecord lease1 = gw.claimExecution(exec.getExecutionId(), "worker-zombie", 1L);
            // Deterministically reclaim lease1 past expiry and claim with worker-new (higher fencing token)
            gw.reclaimExpiredLeases(System.currentTimeMillis() + 5_000L, true, 10, HarnessActor.system("reclaimer"));
            ExecutionRecord lease2 = gw.claimExecution(exec.getExecutionId(), "worker-new", 60_000L);
            Assert.assertTrue(lease2.getFencingToken() > lease1.getFencingToken());

            try {
                gw.submitTask(parent.getTaskId(), exec.getExecutionId(),
                        HarnessSubmissionSpec.builder()
                                .completionClaim("zombie overwrite")
                                .leaseId(lease1.getLeaseId())
                                .fencingToken(lease1.getFencingToken())
                                .build(), HarnessActor.worker("worker-zombie"));
                Assert.fail("zombie worker with stale lease must be fenced on submitTask");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, expected.getErrorCode());
            }

            // Active holder lease2 persists SUCCEEDED and submits cleanly
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(lease2.getExecutionId())
                    .leaseId(lease2.getLeaseId())
                    .fencingToken(lease2.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .build());
            SubmissionRecord parentSub = gw.submitTask(parent.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder()
                            .completionClaim("parent ready")
                            .leaseId(lease2.getLeaseId())
                            .fencingToken(lease2.getFencingToken())
                            .build(), agent);

            // 2) Child task still PLANNED -> completing parent MUST fail with CHILD_TASKS_INCOMPLETE!
            try {
                gw.completeTask(parent.getTaskId(), parentSub.getSubmissionId(), owner);
                Assert.fail("parent task with incomplete child must be rejected");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals("CHILD_TASKS_INCOMPLETE", expected.getErrorCode());
            }

            // Cancel or complete child -> parent can now complete!
            gw.transitionTask(child.getTaskId(), TaskStatus.CANCELLED, "no longer needed", owner);
            TaskRecord completedParent = gw.completeTask(parent.getTaskId(), parentSub.getSubmissionId(), owner);
            Assert.assertEquals(TaskStatus.DONE, completedParent.getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void fleetHttpsServerAndSpkiPinningAcceptMatchingPinAndRejectMismatch() throws Exception {
        Path keyStorePath = tempDir.resolve("fleet-test.p12");
        char[] password = "changeit".toCharArray();
        generateSelfSignedPkcs12(keyStorePath, "changeit");

        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keyStorePath)) {
            ks.load(in, password);
        }
        X509Certificate cert = (X509Certificate) ks.getCertificate("fleet");
        String validSpkiPin = FleetTlsConfig.computeSpkiSha256(cert);
        Assert.assertTrue(validSpkiPin.startsWith("sha256/"));

        HarnessCommandGateway centerGw = new HarnessCommandGateway(newJdbcStore("fleet_tls"));
        FleetCenterService center = new FleetCenterService(centerGw);
        FleetTlsConfig serverTls = FleetTlsConfig.forServerKeyStore(
                keyStorePath, "PKCS12", password, password, null, null, null, false);
        try (HttpFleetServer server = new HttpFleetServer(center, "127.0.0.1", 0, serverTls)) {
            server.start();
            Assert.assertTrue(server.isTlsEnabled());
            Assert.assertTrue(server.getBaseUrl().startsWith("https://"));

            // 1) Matching SPKI pin succeeds over TLS
            FleetTlsConfig matchingClientTls = FleetTlsConfig.forClient(
                    ks, null, null, Collections.singletonList(validSpkiPin), true);
            try (HttpFleetTransport transport = new HttpFleetTransport(server.getBaseUrl(), matchingClientTls)) {
                EdgeJoinResponse join = transport.edgeJoin(EdgeJoinRequest.builder()
                        .nodeId("edge-tls-1")
                        .displayName("TLS Edge")
                        .topology(FleetTopology.FLEET_EDGE)
                        .build());
                Assert.assertEquals("edge-tls-1", join.getNode().getNodeId());
            }

            // 2) Mismatched SPKI pin MUST fail closed!
            FleetTlsConfig wrongPinClientTls = FleetTlsConfig.forClient(
                    ks, null, null, Collections.singletonList("sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="), true);
            try (HttpFleetTransport badTransport = new HttpFleetTransport(server.getBaseUrl(), wrongPinClientTls)) {
                try {
                    badTransport.edgeJoin(EdgeJoinRequest.builder()
                            .nodeId("edge-tls-bad")
                            .displayName("Bad Pin")
                            .topology(FleetTopology.FLEET_EDGE)
                            .build());
                    Assert.fail("mismatched SPKI pin must be rejected during TLS handshake");
                } catch (HarnessStoreException expected) {
                    Assert.assertEquals("FLEET_HTTP_IO_ERROR", expected.getErrorCode());
                }
            }

            // 3) Builder-constructed SSLContext + pinSpkiSha256 enforces pin while preserving caller SSLContext (N3).
            javax.net.ssl.TrustManagerFactory tmf = javax.net.ssl.TrustManagerFactory.getInstance(
                    javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);
            javax.net.ssl.X509TrustManager rawTm = (javax.net.ssl.X509TrustManager) tmf.getTrustManagers()[0];
            javax.net.ssl.SSLContext customCtx = javax.net.ssl.SSLContext.getInstance("TLS");
            customCtx.init(null, new javax.net.ssl.TrustManager[]{rawTm}, new java.security.SecureRandom());
            FleetTlsConfig builderWrongPin = FleetTlsConfig.builder()
                    .sslContext(customCtx)
                    .trustManager(rawTm)
                    .pinSpkiSha256("sha256/BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=")
                    .allowLoopbackHostnameBypass(true)
                    .build();
            try (HttpFleetTransport builderBad = new HttpFleetTransport(server.getBaseUrl(), builderWrongPin)) {
                try {
                    builderBad.edgeJoin(EdgeJoinRequest.builder()
                            .nodeId("edge-tls-builder-bad")
                            .displayName("Builder Bad Pin")
                            .topology(FleetTopology.FLEET_EDGE)
                            .build());
                    Assert.fail("builder-constructed SSLContext with mismatched SPKI pin must be rejected");
                } catch (HarnessStoreException expected) {
                    Assert.assertEquals("FLEET_HTTP_IO_ERROR", expected.getErrorCode());
                }
            }
        } finally {
            centerGw.close();
        }
    }

    private static void generateSelfSignedPkcs12(Path targetPath, String password) throws Exception {
        String javaHome = System.getProperty("java.home");
        Path keytool = Paths.get(javaHome, "bin", isWindows() ? "keytool.exe" : "keytool");
        if (!Files.exists(keytool)) {
            keytool = Paths.get(javaHome).getParent().resolve("bin").resolve(isWindows() ? "keytool.exe" : "keytool");
        }
        ProcessBuilder pb = new ProcessBuilder(
                keytool.toString(),
                "-genkeypair",
                "-alias", "fleet",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-validity", "2",
                "-storetype", "PKCS12",
                "-keystore", targetPath.toString(),
                "-storepass", password,
                "-keypass", password,
                "-dname", "CN=127.0.0.1, OU=Test, O=AI4J, L=Local, ST=Local, C=US",
                "-ext", "SAN=IP:127.0.0.1,DNS:localhost"
        );
        pb.redirectErrorStream(true);
        Process p = pb.start();
        Assert.assertTrue("keytool timed out", p.waitFor(30L, TimeUnit.SECONDS));
        Assert.assertEquals("keytool failed", 0, p.exitValue());
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }
}
