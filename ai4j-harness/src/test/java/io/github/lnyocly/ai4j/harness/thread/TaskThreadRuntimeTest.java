package io.github.lnyocly.ai4j.harness.thread;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Regression coverage for the zero-idle persistent Commander {@link TaskThreadRuntime}:
 * zero LLM slots while {@code THREAD_WAITING} with parent lease intact, single-flight mailbox
 * pump under concurrent child completions, restart recovery, and dual TTL zombie convergence.
 */
public class TaskThreadRuntimeTest {

    private Path tempDir;
    private TaskThreadStore store;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-task-thread-");
        store = new TaskThreadStore(tempDir.resolve("threads"));
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir).sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                    // Best-effort cleanup.
                }
            });
        }
    }

    private static final class MutableClock implements TaskThreadRuntime.TimeSource {
        private long now = 1_000_000L;

        @Override
        public long nowMs() {
            return now;
        }

        void advance(long deltaMs) {
            now += deltaMs;
        }
    }

    private static final class RecordingReleaser implements TaskThreadRuntime.ParentLeaseReleaser {
        final List<String> released = Collections.synchronizedList(new ArrayList<String>());

        @Override
        public void releaseParentLease(String threadId, String parentTaskId,
                                       String parentExecutionId, String reason) {
            released.add(threadId + "|" + parentTaskId + "|" + parentExecutionId + "|" + reason);
        }
    }

    private static final class RecordingExecutor implements TaskThreadTurnExecutor {
        final List<TurnContext> contexts = Collections.synchronizedList(new ArrayList<TurnContext>());
        final List<Boolean> finalTurns = Collections.synchronizedList(new ArrayList<Boolean>());
        final AtomicInteger concurrentTurns = new AtomicInteger(0);
        final AtomicInteger maxConcurrentTurns = new AtomicInteger(0);
        volatile long turnDelayMs = 0L;
        volatile boolean closeOnNextTurn = false;

        @Override
        public TurnOutcome execute(TurnContext context) {
            int active = concurrentTurns.incrementAndGet();
            maxConcurrentTurns.accumulateAndGet(active, Math::max);
            try {
                contexts.add(context);
                finalTurns.add(Boolean.valueOf(context.isFinalTurn()));
                if (turnDelayMs > 0L) {
                    try {
                        Thread.sleep(turnDelayMs);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
                boolean close = closeOnNextTurn || context.isFinalTurn();
                return close
                        ? TurnOutcome.close("converged")
                        : TurnOutcome.keepWaiting("waiting");
            } finally {
                concurrentTurns.decrementAndGet();
            }
        }
    }

    private TaskThreadSpec spec(String threadId, long graceTtlMs, long maxIdleTtlMs, String... children) {
        List<String> childList = new ArrayList<String>();
        Collections.addAll(childList, children);
        return TaskThreadSpec.builder()
                .threadId(threadId)
                .scopeKey("repo-a")
                .parentTaskId("task-parent-" + threadId)
                .parentExecutionId("exec-parent-" + threadId)
                .commanderActorId("commander-" + threadId)
                .childExecutionIds(childList)
                .zeroActiveChildrenGraceTtlMs(graceTtlMs)
                .maxIdleTtlMs(maxIdleTtlMs)
                .build();
    }

    @Test
    public void sleepingThreadHoldsZeroLlmSlotsWhileKeepingParentLeaseIntact() {
        RecordingExecutor executor = new RecordingExecutor();
        RecordingReleaser releaser = new RecordingReleaser();
        TaskThreadRuntime runtime = new TaskThreadRuntime(store, executor, releaser);

        runtime.createThread(spec("t-sleep", 60_000L, 3_600_000L, "child-1", "child-2"));
        Assert.assertEquals(TaskThreadStatus.RUNNING, runtime.getThread("t-sleep").getStatus());
        Assert.assertEquals("RUNNING commander holds one LLM slot", 1, runtime.activeLlmSlots());

        TaskThreadRecord waiting = runtime.enterThreadWaiting("t-sleep");
        Assert.assertEquals(TaskThreadStatus.THREAD_WAITING, waiting.getStatus());
        Assert.assertEquals("THREAD_WAITING must hold zero LLM slots", 0, runtime.activeLlmSlots());
        Assert.assertFalse(runtime.isLlmSlotHeld("t-sleep"));
        Assert.assertEquals("task-parent-t-sleep", waiting.getParentTaskId());
        Assert.assertEquals("exec-parent-t-sleep", waiting.getParentExecutionId());
        Assert.assertEquals(2, waiting.getActiveChildExecutionIds().size());
        Assert.assertTrue("parent lease must not be released while sleeping", releaser.released.isEmpty());
        Assert.assertTrue(waiting.getZeroActiveChildrenDeadlineEpochMs() == 0L);
        Assert.assertTrue(waiting.getIdleDeadlineEpochMs() > waiting.getWaitingSinceEpochMs());
    }

    @Test
    public void concurrentChildCompletionsSerializeIntoNonOverlappingTurnsWithoutDroppingEvents()
            throws Exception {
        RecordingExecutor executor = new RecordingExecutor();
        executor.turnDelayMs = 40L;
        RecordingReleaser releaser = new RecordingReleaser();
        TaskThreadRuntime runtime = new TaskThreadRuntime(store, executor, releaser);

        String[] children = new String[]{"child-0", "child-1", "child-2", "child-3", "child-4"};
        runtime.createThread(spec("t-concurrent", 60_000L, 3_600_000L, children));
        runtime.enterThreadWaiting("t-concurrent");

        final CountDownLatch ready = new CountDownLatch(children.length);
        final CountDownLatch go = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(children.length);
        ExecutorService pool = Executors.newFixedThreadPool(children.length);
        try {
            for (final String child : children) {
                pool.submit(new Runnable() {
                    @Override
                    public void run() {
                        ready.countDown();
                        try {
                            go.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                        runtime.onChildCompleted("t-concurrent", child, "done " + child);
                        done.countDown();
                    }
                });
            }
            Assert.assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            Assert.assertTrue("all child completions must return", done.await(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        Assert.assertEquals("commander turns must never overlap", 1, executor.maxConcurrentTurns.get());
        TaskThreadRecord record = runtime.getThread("t-concurrent");
        Assert.assertTrue("mailbox must be fully acked", record.getMailbox().isEmpty());
        Assert.assertEquals("no child event may be dropped", 5, record.getProcessedEventCount());
        Assert.assertEquals(TaskThreadStatus.THREAD_WAITING, record.getStatus());
        Assert.assertEquals(0, runtime.activeLlmSlots());

        List<String> seenChildren = new ArrayList<String>();
        for (TaskThreadTurnExecutor.TurnContext ctx : executor.contexts) {
            for (TaskThreadEvent event : ctx.getBatch()) {
                Assert.assertEquals(TaskThreadEvent.Type.CHILD_COMPLETED, event.getType());
                if (!seenChildren.contains(event.getChildExecutionId())) {
                    seenChildren.add(event.getChildExecutionId());
                }
            }
        }
        Collections.sort(seenChildren);
        Assert.assertEquals(5, seenChildren.size());
        Assert.assertTrue("every child completion reached a turn", seenChildren.containsAll(
                java.util.Arrays.asList(children)));
    }

    @Test
    public void restartRecoveryResumesThreadWaitingAndProcessesDurableMailbox() {
        RecordingExecutor executor = new RecordingExecutor();
        RecordingReleaser releaser = new RecordingReleaser();
        TaskThreadRuntime first = new TaskThreadRuntime(store, executor, releaser);
        first.createThread(spec("t-restart", 60_000L, 3_600_000L, "child-r"));
        first.enterThreadWaiting("t-restart");

        // Simulate an event persisted right before the daemon crashed (mailbox never acked).
        TaskThreadRecord persisted = store.load("t-restart");
        persisted.getMailbox().add(TaskThreadEvent.runtimeReport(
                "evt-crash-1", "child-r", "worker:r", TaskThreadEvent.REPORT_BLOCKER,
                "blocked on missing fixture", null, null, persisted.getCreatedAtEpochMs() + 1L));
        store.save(persisted);

        // Restart: fresh store + runtime over the same directory.
        TaskThreadStore restartedStore = new TaskThreadStore(tempDir.resolve("threads"));
        RecordingExecutor restartedExecutor = new RecordingExecutor();
        RecordingReleaser restartedReleaser = new RecordingReleaser();
        TaskThreadRuntime restarted = new TaskThreadRuntime(restartedStore, restartedExecutor, restartedReleaser);
        int recovered = restarted.recover();
        Assert.assertEquals(1, recovered);

        Assert.assertEquals(1, restartedExecutor.contexts.size());
        TaskThreadEvent processed = restartedExecutor.contexts.get(0).getBatch().get(0);
        Assert.assertEquals("evt-crash-1", processed.getEventId());
        Assert.assertEquals(TaskThreadEvent.Type.RUNTIME_REPORT, processed.getType());
        Assert.assertEquals(TaskThreadEvent.REPORT_BLOCKER, processed.getReportKind());

        TaskThreadRecord after = restarted.getThread("t-restart");
        Assert.assertEquals(TaskThreadStatus.THREAD_WAITING, after.getStatus());
        Assert.assertTrue(after.getMailbox().isEmpty());
        Assert.assertEquals(1, after.getProcessedEventCount());
        Assert.assertEquals(0, restarted.activeLlmSlots());
        Assert.assertTrue(restartedReleaser.released.isEmpty());
    }

    @Test
    public void restartRecoveryRestoresDualTtlDeadlinesAndClosesZombieThread() {
        MutableClock clock = new MutableClock();
        RecordingExecutor executor = new RecordingExecutor();
        RecordingReleaser releaser = new RecordingReleaser();
        TaskThreadRuntime first = new TaskThreadRuntime(store, executor, releaser, clock);
        first.createThread(spec("t-ttl-restart", 5_000L, 10_000L, "child-z"));
        first.enterThreadWaiting("t-ttl-restart");
        long idleDeadline = first.getThread("t-ttl-restart").getIdleDeadlineEpochMs();
        Assert.assertEquals(clock.nowMs() + 10_000L, idleDeadline);

        // Restart at the same instant: deadlines survive because they are absolute epoch ms.
        TaskThreadRuntime restarted = new TaskThreadRuntime(store, new RecordingExecutor(), releaser, clock);
        restarted.recover();
        TaskThreadRecord restored = restarted.getThread("t-ttl-restart");
        Assert.assertEquals(TaskThreadStatus.THREAD_WAITING, restored.getStatus());
        Assert.assertEquals(idleDeadline, restored.getIdleDeadlineEpochMs());

        // Advance past maxIdleTtl: the restored timer fires without any new event.
        clock.advance(10_001L);
        List<String> expired = restarted.scanExpired(clock.nowMs());
        Assert.assertEquals(Collections.singletonList("t-ttl-restart"), expired);
        TaskThreadRecord closed = restarted.getThread("t-ttl-restart");
        Assert.assertEquals(TaskThreadStatus.CLOSED, closed.getStatus());
        Assert.assertEquals(TaskThreadRuntime.TTL_REASON_MAX_IDLE, closed.getClosedReason());
        Assert.assertTrue(closed.isParentLeaseReleased());
        Assert.assertEquals(1, releaser.released.size());
        Assert.assertEquals(0, restarted.activeLlmSlots());
    }

    @Test
    public void zeroActiveChildrenGraceTtlRunsFinalConvergingTurnAndReleasesParentLease() {
        MutableClock clock = new MutableClock();
        RecordingExecutor executor = new RecordingExecutor();
        RecordingReleaser releaser = new RecordingReleaser();
        TaskThreadRuntime runtime = new TaskThreadRuntime(store, executor, releaser, clock);

        runtime.createThread(spec("t-grace", 2_000L, 3_600_000L, "child-g"));
        runtime.enterThreadWaiting("t-grace");
        Assert.assertTrue(runtime.getThread("t-grace").getZeroActiveChildrenDeadlineEpochMs() == 0L);

        runtime.onChildCompleted("t-grace", "child-g", "child done");
        TaskThreadRecord afterChild = runtime.getThread("t-grace");
        Assert.assertFalse(afterChild.hasActiveChildren());
        Assert.assertEquals(clock.nowMs() + 2_000L, afterChild.getZeroActiveChildrenDeadlineEpochMs());
        Assert.assertEquals(TaskThreadStatus.THREAD_WAITING, afterChild.getStatus());

        // Not yet expired: scanning earlier must be a no-op.
        clock.advance(1_000L);
        Assert.assertTrue(runtime.scanExpired(clock.nowMs()).isEmpty());
        Assert.assertEquals(TaskThreadStatus.THREAD_WAITING, runtime.getThread("t-grace").getStatus());

        clock.advance(1_001L);
        List<String> expired = runtime.scanExpired(clock.nowMs());
        Assert.assertEquals(Collections.singletonList("t-grace"), expired);

        TaskThreadRecord closed = runtime.getThread("t-grace");
        Assert.assertEquals(TaskThreadStatus.CLOSED, closed.getStatus());
        Assert.assertEquals(TaskThreadRuntime.TTL_REASON_ZERO_ACTIVE_CHILDREN, closed.getClosedReason());
        Assert.assertTrue(closed.isParentLeaseReleased());
        Assert.assertEquals(0, runtime.activeLlmSlots());
        Assert.assertEquals(1, releaser.released.size());
        Assert.assertTrue(releaser.released.get(0).startsWith(
                "t-grace|task-parent-t-grace|exec-parent-t-grace|zeroActiveChildrenGraceTtl"));

        TaskThreadTurnExecutor.TurnContext finalContext =
                executor.contexts.get(executor.contexts.size() - 1);
        Assert.assertTrue("TTL expiration must run the final CONVERGING turn", finalContext.isFinalTurn());
        boolean sawTtlEvent = false;
        for (TaskThreadEvent event : finalContext.getBatch()) {
            if (event.getType() == TaskThreadEvent.Type.TTL_EXPIRED) {
                sawTtlEvent = true;
            }
        }
        Assert.assertTrue(sawTtlEvent);
    }

    @Test
    public void maxIdleTtlClosesThreadEvenWithActiveChildrenAndReleasesLeaseOnce() {
        MutableClock clock = new MutableClock();
        RecordingExecutor executor = new RecordingExecutor();
        RecordingReleaser releaser = new RecordingReleaser();
        TaskThreadRuntime runtime = new TaskThreadRuntime(store, executor, releaser, clock);

        runtime.createThread(spec("t-idle", 2_000L, 5_000L, "child-a"));
        runtime.enterThreadWaiting("t-idle");
        Assert.assertTrue(runtime.getThread("t-idle").hasActiveChildren());

        clock.advance(4_999L);
        Assert.assertTrue(runtime.scanExpired(clock.nowMs()).isEmpty());

        clock.advance(1L);
        Assert.assertEquals(Collections.singletonList("t-idle"), runtime.scanExpired(clock.nowMs()));
        TaskThreadRecord closed = runtime.getThread("t-idle");
        Assert.assertEquals(TaskThreadStatus.CLOSED, closed.getStatus());
        Assert.assertEquals(TaskThreadRuntime.TTL_REASON_MAX_IDLE, closed.getClosedReason());
        Assert.assertEquals(1, releaser.released.size());
        Assert.assertEquals(0, runtime.activeLlmSlots());

        // Repeated scans never re-trigger lease release.
        Assert.assertTrue(runtime.scanExpired(clock.nowMs() + 60_000L).isEmpty());
        Assert.assertEquals(1, releaser.released.size());
    }

    @Test
    public void failedTurnKeepsEventsDurableAndRetriesOnNextWake() {
        final AtomicInteger calls = new AtomicInteger(0);
        TaskThreadTurnExecutor flaky = new TaskThreadTurnExecutor() {
            @Override
            public TurnOutcome execute(TurnContext context) {
                if (calls.incrementAndGet() == 1) {
                    throw new IllegalStateException("transient llm outage");
                }
                return TurnOutcome.keepWaiting("ok");
            }
        };
        RecordingReleaser releaser = new RecordingReleaser();
        TaskThreadRuntime runtime = new TaskThreadRuntime(store, flaky, releaser);

        runtime.createThread(spec("t-retry", 60_000L, 3_600_000L, "child-f"));
        runtime.enterThreadWaiting("t-retry");
        runtime.onChildCompleted("t-retry", "child-f", "done");

        TaskThreadRecord afterFailure = runtime.getThread("t-retry");
        Assert.assertEquals(TaskThreadStatus.THREAD_WAITING, afterFailure.getStatus());
        Assert.assertEquals("event must not be acked on failed turn", 1, afterFailure.getMailbox().size());
        Assert.assertTrue(afterFailure.getLastError().contains("transient llm outage"));
        Assert.assertEquals(0, runtime.activeLlmSlots());

        // Next wake drains the retained event and succeeds.
        runtime.pump("t-retry");
        TaskThreadRecord afterRetry = runtime.getThread("t-retry");
        Assert.assertTrue(afterRetry.getMailbox().isEmpty());
        Assert.assertEquals(1, afterRetry.getProcessedEventCount());
        Assert.assertEquals(2, calls.get());
    }
}