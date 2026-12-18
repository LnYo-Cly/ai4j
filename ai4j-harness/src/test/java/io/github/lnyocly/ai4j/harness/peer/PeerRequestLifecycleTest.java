package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessStateMutation;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.RelationRecord;
import io.github.lnyocly.ai4j.harness.RelationType;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Verifies structured {@code PeerRequest} lifecycle state transitions, anti-spoofing,
 * concurrent {@code CLAIMED} preemption, atomic promotion to a formal task, and the hybrid
 * high-confidence write-surface overlap guardrail.
 */
public class PeerRequestLifecycleTest {

    private static HarnessCommandGateway newMemoryGateway() {
        final HarnessState[] holder = new HarnessState[]{
                HarnessState.builder().harnessId("peer-request-mem").build()
        };
        HarnessStore store = new HarnessStore() {
            @Override
            public synchronized HarnessState load() {
                return holder[0].copy();
            }

            @Override
            public synchronized HarnessState update(HarnessStateMutation mutation) {
                HarnessState next = holder[0].copy();
                mutation.apply(next);
                next.setVersion(next.getVersion() + 1L);
                holder[0] = next;
                return next.copy();
            }
        };
        return new HarnessCommandGateway(store);
    }

    private static PeerRequestDraft delegateDraft(String sender, String recipient) {
        return PeerRequestDraft.builder()
                .scopeKey("ai4j-sdk")
                .kind(PeerRequestKind.DELEGATE)
                .senderActorId(sender)
                .recipientActorId(recipient)
                .title("Implement retry guard")
                .body("please delegate")
                .requestedAction("delegate")
                .build();
    }

    @Test
    public void antiSpoofingRejectsSenderMismatchAndWorkerDirectRequests() {
        PeerRequestService service = new PeerRequestService();
        try {
            service.open(delegateDraft("ceo:alice", "ceo:bob"), "ceo:mallory");
            Assert.fail("Expected actor mismatch");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(PeerRequestService.ERROR_ACTOR_MISMATCH, ex.getErrorCode());
        }
        try {
            service.open(delegateDraft("worker:impl-1", "worker:impl-2"), "worker:impl-1");
            Assert.fail("Expected worker direct request rejection");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(PeerMessageRoutingGuard.ERROR_WORKER_PEER_FORBIDDEN, ex.getErrorCode());
        }
    }

    @Test
    public void strictStateTransitionsFromOpenToClaimedToTerminal() {
        PeerRequestService service = new PeerRequestService();
        PeerRequestRecord opened = service.open(delegateDraft("ceo:alice", "ceo:bob"), "ceo:alice");
        Assert.assertEquals(PeerRequestStatus.OPEN, opened.getStatus());

        // Cannot answer before claim.
        try {
            service.answer(opened.getRequestId(), "ceo:bob", "done");
            Assert.fail("Expected invalid state");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(PeerRequestService.ERROR_INVALID_STATE, ex.getErrorCode());
        }
        // Invalid epoch rejected.
        try {
            service.claim(opened.getRequestId(), "ceo:bob", 0L);
            Assert.fail("Expected invalid epoch");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(PeerRequestService.ERROR_INVALID_EPOCH, ex.getErrorCode());
        }

        PeerRequestRecord claimed = service.claim(opened.getRequestId(), "ceo:bob", 7L);
        Assert.assertEquals(PeerRequestStatus.CLAIMED, claimed.getStatus());
        Assert.assertEquals("ceo:bob", claimed.getClaimerActorId());

        // Non-claimer cannot answer.
        try {
            service.answer(opened.getRequestId(), "ceo:alice", "nope");
            Assert.fail("Expected actor mismatch on answer");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(PeerRequestService.ERROR_ACTOR_MISMATCH, ex.getErrorCode());
        }

        PeerRequestRecord answered = service.answer(opened.getRequestId(), "ceo:bob", "it is done");
        Assert.assertEquals(PeerRequestStatus.ANSWERED, answered.getStatus());
        Assert.assertTrue(answered.isTerminal());

        // Terminal state never reopens.
        try {
            service.complete(opened.getRequestId(), "ceo:bob", "late");
            Assert.fail("Expected invalid state after terminal");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(PeerRequestService.ERROR_INVALID_STATE, ex.getErrorCode());
        }
    }

    @Test
    public void rejectAllowedFromOpenAndClaimedAndTerminalProtects() {
        PeerRequestService service = new PeerRequestService();
        PeerRequestRecord opened = service.open(delegateDraft("ceo:alice", "ceo:bob"), "ceo:alice");
        PeerRequestRecord rejected = service.reject(opened.getRequestId(), "ceo:bob", "out of scope");
        Assert.assertEquals(PeerRequestStatus.REJECTED, rejected.getStatus());
        try {
            service.claim(opened.getRequestId(), "ceo:bob", 1L);
            Assert.fail("Cannot claim rejected request");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(PeerRequestService.ERROR_INVALID_STATE, ex.getErrorCode());
        }
    }

    @Test
    public void concurrentClaimHasSingleWinnerAndConflictsFailCleanly() throws Exception {
        final PeerRequestService service = new PeerRequestService();
        final PeerRequestRecord opened = service.open(delegateDraft("ceo:alice", "ceo:bob"), "ceo:alice");
        int threads = 8;
        final CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        final AtomicInteger winners = new AtomicInteger(0);
        final AtomicInteger conflicts = new AtomicInteger(0);
        List<Future<?>> futures = new ArrayList<Future<?>>();
        for (int i = 0; i < threads; i++) {
            final long epoch = i + 1L;
            futures.add(pool.submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        startGate.await(5, TimeUnit.SECONDS);
                        service.claim(opened.getRequestId(), "ceo:bob", epoch);
                        winners.incrementAndGet();
                    } catch (HarnessConflictException conflict) {
                        if (PeerRequestService.ERROR_ALREADY_CLAIMED.equals(conflict.getErrorCode())
                                || PeerRequestService.ERROR_EPOCH_FENCED.equals(conflict.getErrorCode())) {
                            conflicts.incrementAndGet();
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
            }));
        }
        startGate.countDown();
        for (Future<?> future : futures) {
            future.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        Assert.assertEquals("Exactly one claimer must win", 1, winners.get());
        Assert.assertEquals(threads - 1, conflicts.get());
    }

    @Test
    public void atomicPromotionCreatesTaskAndMarksPromoted() {
        HarnessCommandGateway gateway = newMemoryGateway();
        PeerRequestService service = new PeerRequestService(gateway);
        PeerRequestRecord opened = service.open(delegateDraft("ceo:alice", "ceo:bob"), "ceo:alice");
        service.claim(opened.getRequestId(), "ceo:bob", 5L);

        PeerRequestPromotionResult result = service.promoteToTask(
                opened.getRequestId(), "ceo:bob",
                HarnessTaskSpec.builder()
                        .scopeKey("ai4j-sdk")
                        .title("Implement retry guard")
                        .goal("Update payment retry guard")
                        .plan("## Execution Surface\n- payment/src/main/java/RetryGuard.java\n")
                        .build(),
                true);
        Assert.assertTrue(result.isPromoted());
        Assert.assertNotNull(result.getPromotedTaskId());
        Assert.assertTrue(result.getDependsOnTaskIds().isEmpty());

        TaskRecord created = gateway.getTask(result.getPromotedTaskId());
        Assert.assertNotNull(created);
        Assert.assertEquals(opened.getRequestId(), created.getMetadata().get("peerRequestId"));

        PeerRequestRecord promoted = service.get(opened.getRequestId());
        Assert.assertEquals(PeerRequestStatus.PROMOTED, promoted.getStatus());
        Assert.assertEquals(result.getPromotedTaskId(), promoted.getPromotedTaskId());

        // Non-delegate kinds are not promotable.
        PeerRequestRecord question = service.open(PeerRequestDraft.builder()
                .scopeKey("ai4j-sdk")
                .kind(PeerRequestKind.QUESTION)
                .senderActorId("ceo:alice")
                .recipientActorId("ceo:bob")
                .requestedAction("question")
                .build(), "ceo:alice");
        service.claim(question.getRequestId(), "ceo:bob", 1L);
        try {
            service.promoteToTask(question.getRequestId(), "ceo:bob",
                    HarnessTaskSpec.builder().scopeKey("ai4j-sdk").title("q").build(), false);
            Assert.fail("QUESTION must not be promotable");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(PeerRequestService.ERROR_KIND_NOT_PROMOTABLE, ex.getErrorCode());
        }
    }

    @Test
    public void highConfidenceOverlapBlocksBlindAutoDispatch() {
        HarnessCommandGateway gateway = newMemoryGateway();
        HarnessActor owner = HarnessActor.human("owner");
        gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task_active_1")
                .scopeKey("ai4j-sdk")
                .title("Fix retry guard")
                .plan("## Execution Surface\n- payment/src/main/java/RetryGuard.java\n")
                .build(), owner);

        PeerRequestService service = new PeerRequestService(gateway);
        PeerRequestRecord opened = service.open(delegateDraft("ceo:alice", "ceo:bob"), "ceo:alice");
        service.claim(opened.getRequestId(), "ceo:bob", 3L);

        PeerRequestPromotionResult result = service.promoteToTask(
                opened.getRequestId(), "ceo:bob",
                HarnessTaskSpec.builder()
                        .scopeKey("ai4j-sdk")
                        .title("Second retry guard change")
                        .goal("Update payment retry guard")
                        .plan("## Execution Surface\n- payment/src/main/java/RetryGuard.java\n")
                        .build(),
                false);
        Assert.assertTrue("High-confidence overlap must block blind auto-dispatch",
                result.isPendingApproval());
        Assert.assertNull(result.getPromotedTaskId());
        Assert.assertFalse(result.getHighConfidenceOverlaps().isEmpty());
        Assert.assertEquals("task_active_1",
                result.getHighConfidenceOverlaps().get(0).getTargetTaskId());
        Assert.assertEquals(PeerRequestStatus.CLAIMED, service.get(opened.getRequestId()).getStatus());
        Assert.assertTrue("No task must be created when blocked", gateway.listTasks().size() == 1);
    }

    @Test
    public void highConfidenceOverlapAutoAddsDependsOnWhenConfigured() {
        HarnessCommandGateway gateway = newMemoryGateway();
        HarnessActor owner = HarnessActor.human("owner");
        gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task_active_2")
                .scopeKey("ai4j-sdk")
                .title("Fix retry guard")
                .plan("## Execution Surface\n- payment/src/main/java/RetryGuard.java\n")
                .build(), owner);

        PeerRequestService service = new PeerRequestService(gateway);
        PeerRequestRecord opened = service.open(delegateDraft("ceo:alice", "ceo:bob"), "ceo:alice");
        service.claim(opened.getRequestId(), "ceo:bob", 3L);

        PeerRequestPromotionResult result = service.promoteToTask(
                opened.getRequestId(), "ceo:bob",
                HarnessTaskSpec.builder()
                        .scopeKey("ai4j-sdk")
                        .title("Second retry guard change")
                        .goal("Update payment retry guard")
                        .plan("## Execution Surface\n- payment/src/main/java/RetryGuard.java\n")
                        .build(),
                true);
        Assert.assertTrue(result.isPromoted());
        Assert.assertEquals(1, result.getDependsOnTaskIds().size());
        Assert.assertEquals("task_active_2", result.getDependsOnTaskIds().get(0));

        boolean found = false;
        for (RelationRecord relation : gateway.listRelations()) {
            if (relation.getType() == RelationType.DEPENDS_ON
                    && result.getPromotedTaskId().equals(relation.getFromId())
                    && "task_active_2".equals(relation.getToId())) {
                found = true;
            }
        }
        Assert.assertTrue("DEPENDS_ON relation must be auto-added", found);
    }

    @Test
    public void idempotencyKeyReturnsSameRequest() {
        PeerRequestService service = new PeerRequestService();
        PeerRequestDraft draft = delegateDraft("ceo:alice", "ceo:bob");
        draft.setIdempotencyKey("idem-1");
        PeerRequestRecord first = service.open(draft, "ceo:alice");
        PeerRequestRecord second = service.open(draft, "ceo:alice");
        Assert.assertEquals(first.getRequestId(), second.getRequestId());
        Assert.assertEquals(1, service.list().size());
    }
}

