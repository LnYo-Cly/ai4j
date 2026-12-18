package io.github.lnyocly.ai4j.harness.thread;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Durable, zero-idle persistent Commander {@code TaskThread} runtime.
 *
 * <p>Lifecycle: {@code RUNNING -> THREAD_WAITING -> CONVERGING -> CLOSED}, persisted through
 * {@link TaskThreadStore} on every transition. While {@link TaskThreadStatus#THREAD_WAITING} the
 * thread holds zero LLM execution slots ({@link #activeLlmSlots()}), yet keeps the parent task
 * lease and tracked child set intact.</p>
 *
 * <p><strong>Single-flight mailbox pump</strong>: every wake-up source (child completion/failure,
 * {@code runtime_report}, parent steer, TTL expiration) is appended to the durable FIFO mailbox
 * first. {@link #pump(String)} runs one Commander turn at a time per thread; concurrent callers
 * observe the active pump and return because the running loop drains their event. Events are acked
 * only after a turn returns successfully, so a failed turn or daemon crash never loses an event and
 * never runs two parallel Commander turns.</p>
 *
 * <p><strong>Dual TTL zombie protection</strong>: {@code zeroActiveChildrenGraceTtlMs} and
 * {@code maxIdleTtlMs} are persisted as absolute deadlines. {@link #recover()} re-arms both timers
 * after a restart and {@link #scanExpired(long)} drives the final {@code CONVERGING} turn, releases
 * the parent lease through {@link ParentLeaseReleaser} and closes the thread.</p>
 */
public final class TaskThreadRuntime {

    /** Releases the parent task lease once a thread reaches {@link TaskThreadStatus#CLOSED}. */
    public interface ParentLeaseReleaser {
        void releaseParentLease(String threadId, String parentTaskId, String parentExecutionId, String reason);
    }

    /** Wall-clock source (millisecond epoch) so tests can drive TTL deadlines deterministically. */
    public interface TimeSource {
        long nowMs();
    }

    public static final String TTL_REASON_MAX_IDLE = "maxIdleTtl";
    public static final String TTL_REASON_ZERO_ACTIVE_CHILDREN = "zeroActiveChildrenGraceTtl";
    public static final String CLOSE_REASON_REQUESTED = "close_requested";

    private final TaskThreadStore store;
    private final TaskThreadTurnExecutor executor;
    private final ParentLeaseReleaser leaseReleaser;
    private final TimeSource timeSource;
    private final ConcurrentHashMap<String, ReentrantLock> recordLocks =
            new ConcurrentHashMap<String, ReentrantLock>();
    private final ConcurrentHashMap<String, PumpState> pumps = new ConcurrentHashMap<String, PumpState>();
    private final Set<String> llmSlotHolders =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    /** Single-flight marker for one thread's mailbox pump; guarded by its own monitor. */
    private static final class PumpState {
        boolean running;
    }

    public TaskThreadRuntime(TaskThreadStore store, TaskThreadTurnExecutor executor,
                             ParentLeaseReleaser leaseReleaser) {
        this(store, executor, leaseReleaser, null);
    }

    public TaskThreadRuntime(TaskThreadStore store, TaskThreadTurnExecutor executor,
                             ParentLeaseReleaser leaseReleaser, TimeSource timeSource) {
        if (store == null) {
            throw new IllegalArgumentException("task thread store is required");
        }
        if (executor == null) {
            throw new IllegalArgumentException("task thread turn executor is required");
        }
        this.store = store;
        this.executor = executor;
        this.leaseReleaser = leaseReleaser;
        this.timeSource = timeSource == null ? new TimeSource() {
            @Override
            public long nowMs() {
                return System.currentTimeMillis();
            }
        } : timeSource;
    }

    // ---- Lifecycle ----

    /** Creates a durable thread in {@link TaskThreadStatus#RUNNING}; the Commander holds one LLM slot. */
    public TaskThreadRecord createThread(TaskThreadSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("task thread spec is required");
        }
        String threadId = trim(spec.getThreadId());
        if (threadId == null) {
            throw new IllegalArgumentException("threadId is required");
        }
        long now = timeSource.nowMs();
        List<String> children = copyList(spec.getChildExecutionIds());
        TaskThreadRecord record = TaskThreadRecord.builder()
                .threadId(threadId).scopeKey(spec.getScopeKey())
                .parentTaskId(spec.getParentTaskId()).parentExecutionId(spec.getParentExecutionId())
                .commanderActorId(spec.getCommanderActorId())
                .status(TaskThreadStatus.RUNNING)
                .childExecutionIds(new ArrayList<String>(children))
                .activeChildExecutionIds(new ArrayList<String>(children))
                .mailbox(new ArrayList<TaskThreadEvent>())
                .zeroActiveChildrenGraceTtlMs(spec.getZeroActiveChildrenGraceTtlMs())
                .maxIdleTtlMs(spec.getMaxIdleTtlMs())
                .createdAtEpochMs(now).updatedAtEpochMs(now)
                .nextSequence(1L).version(1L)
                .build();
        ReentrantLock lock = recordLock(threadId);
        lock.lock();
        try {
            TaskThreadRecord existing = store.load(threadId);
            if (existing != null) {
                return existing;
            }
            store.save(record);
        } finally {
            lock.unlock();
        }
        acquireSlot(threadId);
        return record.copy();
    }

    /**
     * Parks the Commander in {@link TaskThreadStatus#THREAD_WAITING}: releases its LLM execution
     * slot, keeps the parent lease and tracked children, arms both TTL deadlines and drains any
     * mailbox events that arrived while the Commander was still {@code RUNNING}.
     */
    public TaskThreadRecord enterThreadWaiting(String threadId) {
        TaskThreadRecord record = loadRequired(threadId);
        if (record.getStatus() == TaskThreadStatus.CLOSED) {
            return record;
        }
        ReentrantLock lock = recordLock(threadId);
        lock.lock();
        try {
            record = loadRequired(threadId);
            if (record.getStatus() == TaskThreadStatus.CLOSED) {
                return record.copy();
            }
            long now = timeSource.nowMs();
            record.setStatus(TaskThreadStatus.THREAD_WAITING);
            record.setUpdatedAtEpochMs(now);
            armWaitingTimers(record, now);
            record.setVersion(record.getVersion() + 1L);
            store.save(record);
        } finally {
            lock.unlock();
        }
        releaseSlot(threadId);
        pump(threadId);
        return loadRequired(threadId);
    }

    /** Tracks a newly spawned child execution on this thread and clears the zero-children timer. */
    public TaskThreadRecord registerChild(String threadId, String childExecutionId) {
        final String child = trim(childExecutionId);
        if (child == null) {
            throw new IllegalArgumentException("childExecutionId is required");
        }
        ReentrantLock lock = recordLock(threadId);
        lock.lock();
        try {
            TaskThreadRecord record = loadRequired(threadId);
            if (record.getStatus() == TaskThreadStatus.CLOSED) {
                return record.copy();
            }
            if (record.getChildExecutionIds() == null) {
                record.setChildExecutionIds(new ArrayList<String>());
            }
            if (record.getActiveChildExecutionIds() == null) {
                record.setActiveChildExecutionIds(new ArrayList<String>());
            }
            if (!record.getChildExecutionIds().contains(child)) {
                record.getChildExecutionIds().add(child);
            }
            if (!record.getActiveChildExecutionIds().contains(child)) {
                record.getActiveChildExecutionIds().add(child);
            }
            record.setZeroActiveChildrenSinceEpochMs(0L);
            record.setZeroActiveChildrenDeadlineEpochMs(0L);
            record.setUpdatedAtEpochMs(timeSource.nowMs());
            record.setVersion(record.getVersion() + 1L);
            store.save(record);
            return record.copy();
        } finally {
            lock.unlock();
        }
    }

    public TaskThreadRecord onChildCompleted(String threadId, String childExecutionId, String summary) {
        return onChildFinished(threadId, childExecutionId, summary, false);
    }

    public TaskThreadRecord onChildFailed(String threadId, String childExecutionId, String summary) {
        return onChildFinished(threadId, childExecutionId, summary, true);
    }

    private TaskThreadRecord onChildFinished(String threadId, String childExecutionId,
                                             String summary, boolean failed) {
        final String child = trim(childExecutionId);
        long now = timeSource.nowMs();
        TaskThreadRecord snapshot;
        ReentrantLock lock = recordLock(threadId);
        lock.lock();
        try {
            TaskThreadRecord record = loadRequired(threadId);
            if (record.getStatus() == TaskThreadStatus.CLOSED) {
                return record.copy();
            }
            if (child != null && record.getActiveChildExecutionIds() != null) {
                record.getActiveChildExecutionIds().remove(child);
            }
            if (!record.hasActiveChildren()) {
                armZeroActiveChildrenDeadline(record, now);
            }
            TaskThreadEvent event = failed
                    ? TaskThreadEvent.childFailed(null, child, summary, now)
                    : TaskThreadEvent.childCompleted(null, child, summary, now);
            appendEventLocked(record, event, now);
            record.setVersion(record.getVersion() + 1L);
            store.save(record);
            snapshot = record.copy();
        } finally {
            lock.unlock();
        }
        pump(threadId);
        return snapshot;
    }

    /** Enqueues a child {@code runtime_report(question|blocker)} and wakes the owning Commander. */
    public TaskThreadRecord reportFromChild(String threadId, String childExecutionId, String childActorId,
                                            String reportKind, String summary, String requestedAction,
                                            Map<String, Object> payload) {
        long now = timeSource.nowMs();
        TaskThreadEvent event = TaskThreadEvent.runtimeReport(
                null, childExecutionId, childActorId, reportKind, summary, requestedAction, payload, now);
        return enqueue(threadId, event);
    }

    /** Enqueues a parent {@code steer} wake-up event. */
    public TaskThreadRecord enqueueParentSteer(String threadId, String summary) {
        return enqueue(threadId, TaskThreadEvent.parentSteer(null, summary, timeSource.nowMs()));
    }

    /** Durably appends one event to the FIFO mailbox and pumps if the thread is waiting. */
    public TaskThreadRecord enqueue(String threadId, TaskThreadEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("task thread event is required");
        }
        long now = timeSource.nowMs();
        TaskThreadRecord snapshot;
        ReentrantLock lock = recordLock(threadId);
        lock.lock();
        try {
            TaskThreadRecord record = loadRequired(threadId);
            if (record.getStatus() == TaskThreadStatus.CLOSED) {
                return record.copy();
            }
            appendEventLocked(record, event, now);
            record.setVersion(record.getVersion() + 1L);
            store.save(record);
            snapshot = record.copy();
        } finally {
            lock.unlock();
        }
        pump(threadId);
        return snapshot;
    }

    /** Requests a graceful close; a waiting thread runs one final turn and then releases its lease. */
    public TaskThreadRecord requestClose(String threadId, String reason) {
        TaskThreadRecord snapshot;
        ReentrantLock lock = recordLock(threadId);
        lock.lock();
        try {
            TaskThreadRecord record = loadRequired(threadId);
            if (record.getStatus() == TaskThreadStatus.CLOSED) {
                return record.copy();
            }
            record.setCloseRequested(true);
            record.setClosedReason(trim(reason) == null ? CLOSE_REASON_REQUESTED : reason.trim());
            record.setUpdatedAtEpochMs(timeSource.nowMs());
            record.setVersion(record.getVersion() + 1L);
            store.save(record);
            snapshot = record.copy();
        } finally {
            lock.unlock();
        }
        if (snapshot.getStatus() != TaskThreadStatus.RUNNING) {
            pump(threadId);
        }
        return snapshot;
    }
    // ---- Dual TTL zombie protection ----

    /**
     * Scans every persisted thread for an expired {@code maxIdleTtl} or
     * {@code zeroActiveChildrenGraceTtl} deadline. An expired thread receives a durable
     * {@code TTL_EXPIRED} event, runs its final {@code CONVERGING} turn, releases the parent
     * lease and moves to {@link TaskThreadStatus#CLOSED}.
     */
    public List<String> scanExpired(final long nowMs) {
        List<String> expired = new ArrayList<String>();
        for (TaskThreadRecord candidate : store.listAll()) {
            if (candidate == null || candidate.getThreadId() == null) {
                continue;
            }
            if (candidate.getStatus() == TaskThreadStatus.CLOSED
                    || candidate.getStatus() == TaskThreadStatus.RUNNING) {
                continue;
            }
            final String threadId = candidate.getThreadId();
            final boolean[] didExpire = new boolean[1];
            mutate(threadId, new Mutation() {
                @Override
                public boolean apply(TaskThreadRecord record, long now) {
                    if (record.isCloseRequested() || record.getStatus() == TaskThreadStatus.CLOSED
                            || record.getStatus() == TaskThreadStatus.RUNNING) {
                        return false;
                    }
                    String reason = expiredReason(record, nowMs);
                    if (reason == null) {
                        return false;
                    }
                    appendEventLocked(record, TaskThreadEvent.ttlExpired(null, reason, nowMs), nowMs);
                    record.setCloseRequested(true);
                    record.setClosedReason(reason);
                    didExpire[0] = true;
                    return true;
                }
            });
            if (didExpire[0]) {
                expired.add(threadId);
                pump(threadId);
            }
        }
        return expired;
    }

    private static String expiredReason(TaskThreadRecord record, long nowMs) {
        if (record.getIdleDeadlineEpochMs() > 0L && nowMs >= record.getIdleDeadlineEpochMs()) {
            return TTL_REASON_MAX_IDLE;
        }
        if (!record.hasActiveChildren() && record.getZeroActiveChildrenDeadlineEpochMs() > 0L
                && nowMs >= record.getZeroActiveChildrenDeadlineEpochMs()) {
            return TTL_REASON_ZERO_ACTIVE_CHILDREN;
        }
        return null;
    }

    // ---- Restart recovery ----

    public int recover() {
        return recover(timeSource.nowMs());
    }

    /**
     * Restores every persisted thread after a daemon restart: interrupted {@code CONVERGING}
     * turns return to {@code THREAD_WAITING} (their mailbox was never acked), missing dual TTL
     * deadlines are re-armed from persisted timestamps, expired threads run their final turn and
     * every pending mailbox is drained.
     */
    public int recover(final long nowMs) {
        int recovered = 0;
        for (TaskThreadRecord loaded : store.listAll()) {
            if (loaded == null || loaded.getThreadId() == null
                    || loaded.getStatus() == TaskThreadStatus.CLOSED) {
                continue;
            }
            mutate(loaded.getThreadId(), new Mutation() {
                @Override
                public boolean apply(TaskThreadRecord record, long now) {
                    boolean changed = false;
                    if (record.getStatus() == TaskThreadStatus.CONVERGING) {
                        record.setStatus(TaskThreadStatus.THREAD_WAITING);
                        changed = true;
                    }
                    if (record.getStatus() == TaskThreadStatus.THREAD_WAITING
                            && rearmMissingDeadlines(record, nowMs)) {
                        changed = true;
                    }
                    return changed;
                }
            });
            recovered++;
        }
        // TTL expirations first (final turn + lease release), then drain pending mailboxes.
        scanExpired(nowMs);
        for (TaskThreadRecord loaded : store.listAll()) {
            if (loaded == null || loaded.getThreadId() == null) {
                continue;
            }
            if (loaded.getStatus() == TaskThreadStatus.CLOSED
                    || loaded.getStatus() == TaskThreadStatus.RUNNING) {
                continue;
            }
            if (!loaded.getMailbox().isEmpty() || loaded.isCloseRequested()) {
                pump(loaded.getThreadId());
            }
        }
        return recovered;
    }

    // ---- Single-flight mailbox pump ----

    /**
     * Drains the thread's durable mailbox with one Commander turn per batch. Concurrent callers
     * for the same thread never start a second turn: the active pump loop drains their event.
     * Never polls: each invocation is driven by one enqueued event or TTL expiration.
     */
    public void pump(String threadId) {
        if (threadId == null) {
            return;
        }
        PumpState state = pumpState(threadId);
        synchronized (state) {
            if (state.running) {
                return;
            }
            state.running = true;
            try {
                pumpLoop(threadId);
            } finally {
                state.running = false;
            }
        }
    }

    private void pumpLoop(String threadId) {
        while (true) {
            TaskThreadRecord snapshot = store.load(threadId);
            if (snapshot == null || snapshot.getStatus() == TaskThreadStatus.CLOSED
                    || snapshot.getStatus() == TaskThreadStatus.RUNNING) {
                return;
            }
            if (snapshot.getMailbox().isEmpty() && !snapshot.isCloseRequested()
                    && snapshot.getStatus() != TaskThreadStatus.CONVERGING) {
                return;
            }
            final List<TaskThreadEvent> batch = new ArrayList<TaskThreadEvent>();
            final boolean[] finalTurn = new boolean[1];
            TaskThreadRecord converging = mutate(threadId, new Mutation() {
                @Override
                public boolean apply(TaskThreadRecord record, long now) {
                    if (record.getStatus() == TaskThreadStatus.RUNNING
                            || record.getStatus() == TaskThreadStatus.CLOSED) {
                        return false;
                    }
                    if (record.getMailbox().isEmpty() && !record.isCloseRequested()) {
                        if (record.getStatus() == TaskThreadStatus.CONVERGING) {
                            record.setStatus(TaskThreadStatus.THREAD_WAITING);
                            return true;
                        }
                        return false;
                    }
                    batch.addAll(record.getMailbox());
                    finalTurn[0] = record.isCloseRequested() || containsTtlExpired(batch);
                    record.setStatus(TaskThreadStatus.CONVERGING);
                    return true;
                }
            });
            if (batch.isEmpty() && !finalTurn[0]) {
                if (converging.getStatus() == TaskThreadStatus.RUNNING
                        || converging.getStatus() == TaskThreadStatus.CLOSED) {
                    return;
                }
                continue;
            }
            TaskThreadTurnExecutor.TurnContext context =
                    new TaskThreadTurnExecutor.TurnContext(converging, batch, finalTurn[0]);
            TaskThreadTurnExecutor.TurnOutcome outcome = null;
            RuntimeException failure = null;
            acquireSlot(threadId);
            try {
                outcome = executor.execute(context);
            } catch (RuntimeException ex) {
                failure = ex;
            } finally {
                releaseSlot(threadId);
            }
            if (failure != null) {
                failTurn(threadId, failure);
                return;
            }
            boolean shouldClose = finalTurn[0] || (outcome != null && outcome.isCloseThread());
            finishTurn(threadId, batch, outcome, shouldClose);
            if (shouldClose) {
                return;
            }
            // Loop again: new events may have arrived while this turn was executing.
        }
    }

    private void finishTurn(String threadId, final List<TaskThreadEvent> batch,
                            final TaskThreadTurnExecutor.TurnOutcome outcome, final boolean shouldClose) {
        final Set<String> acked = new LinkedHashSet<String>();
        for (TaskThreadEvent event : batch) {
            if (event != null && event.getEventId() != null) {
                acked.add(event.getEventId());
            }
        }
        final boolean[] releaseLease = new boolean[1];
        TaskThreadRecord updated = mutate(threadId, new Mutation() {
            @Override
            public boolean apply(TaskThreadRecord record, long now) {
                if (!acked.isEmpty() && record.getMailbox() != null) {
                    List<TaskThreadEvent> remaining = new ArrayList<TaskThreadEvent>();
                    for (TaskThreadEvent event : record.getMailbox()) {
                        if (event == null || !acked.contains(event.getEventId())) {
                            remaining.add(event);
                        }
                    }
                    record.setMailbox(remaining);
                }
                record.setProcessedEventCount(record.getProcessedEventCount() + batch.size());
                record.setTurnCount(record.getTurnCount() + 1);
                record.setLastTurnAtEpochMs(now);
                if (outcome != null && outcome.getSummary() != null) {
                    record.setLastTurnSummary(outcome.getSummary());
                }
                record.setLastError(null);
                if (shouldClose) {
                    String reason = record.getClosedReason();
                    if (reason == null && outcome != null) {
                        reason = outcome.getSummary();
                    }
                    releaseLease[0] = markClosed(record, now, reason);
                } else {
                    record.setStatus(TaskThreadStatus.THREAD_WAITING);
                    armWaitingTimers(record, now);
                }
                return true;
            }
        });
        if (shouldClose) {
            releaseSlot(threadId);
            if (releaseLease[0] && leaseReleaser != null) {
                leaseReleaser.releaseParentLease(threadId, updated.getParentTaskId(),
                        updated.getParentExecutionId(), updated.getClosedReason());
            }
        }
    }

    private void failTurn(String threadId, final RuntimeException failure) {
        mutate(threadId, new Mutation() {
            @Override
            public boolean apply(TaskThreadRecord record, long now) {
                if (record.getStatus() == TaskThreadStatus.CLOSED) {
                    return false;
                }
                record.setStatus(TaskThreadStatus.THREAD_WAITING);
                record.setLastError(failure.getClass().getSimpleName() + ": " + failure.getMessage());
                return true;
            }
        });
    }

    /** Closes a thread immediately (no final turn) and releases its parent lease once. */
    public TaskThreadRecord closeThread(String threadId, String reason) {
        closeThreadRecord(threadId, reason);
        return loadRequired(threadId);
    }

    private void closeThreadRecord(String threadId, final String reason) {
        final boolean[] releaseLease = new boolean[1];
        TaskThreadRecord updated = mutate(threadId, new Mutation() {
            @Override
            public boolean apply(TaskThreadRecord record, long now) {
                String effective = trim(reason) == null ? record.getClosedReason() : reason.trim();
                releaseLease[0] = markClosed(record, now, effective);
                return true;
            }
        });
        releaseSlot(threadId);
        if (releaseLease[0] && leaseReleaser != null) {
            leaseReleaser.releaseParentLease(threadId, updated.getParentTaskId(),
                    updated.getParentExecutionId(), updated.getClosedReason());
        }
    }

    // ---- Queries ----

    public TaskThreadRecord getThread(String threadId) {
        return store.load(threadId);
    }

    public List<TaskThreadRecord> listThreads() {
        return store.listAll();
    }

    /** Number of threads currently holding an LLM execution slot; 0 while every thread sleeps. */
    public int activeLlmSlots() {
        return llmSlotHolders.size();
    }

    public boolean isLlmSlotHeld(String threadId) {
        return threadId != null && llmSlotHolders.contains(threadId);
    }

    /** Finds the open owning thread that tracks {@code childExecutionId}, or {@code null}. */
    public TaskThreadRecord findThreadForChild(String childExecutionId) {
        String child = trim(childExecutionId);
        if (child == null) {
            return null;
        }
        for (TaskThreadRecord record : store.listAll()) {
            if (record == null || record.getStatus() == TaskThreadStatus.CLOSED) {
                continue;
            }
            if (record.getChildExecutionIds() != null && record.getChildExecutionIds().contains(child)) {
                return record;
            }
        }
        return null;
    }
    // ---- Internal helpers ----

    /** One atomic record mutation applied under the thread's record lock and persisted when it returns true. */
    private interface Mutation {
        boolean apply(TaskThreadRecord record, long now);
    }

    /** Loads, mutates, bumps version and persists a record atomically; returns the persisted copy. */
    private TaskThreadRecord mutate(String threadId, Mutation mutation) {
        ReentrantLock lock = recordLock(threadId);
        lock.lock();
        try {
            TaskThreadRecord record = loadRequired(threadId);
            long now = timeSource.nowMs();
            if (mutation.apply(record, now)) {
                record.setUpdatedAtEpochMs(now);
                record.setVersion(record.getVersion() + 1L);
                store.save(record);
            }
            return record.copy();
        } finally {
            lock.unlock();
        }
    }

    private void appendEventLocked(TaskThreadRecord record, TaskThreadEvent event, long now) {
        if (event == null) {
            return;
        }
        if (record.getMailbox() == null) {
            record.setMailbox(new ArrayList<TaskThreadEvent>());
        }
        if (trim(event.getEventId()) == null) {
            event.setEventId("evt-" + record.getThreadId() + "-" + record.getNextSequence());
        }
        for (TaskThreadEvent existing : record.getMailbox()) {
            if (existing != null && event.getEventId().equals(existing.getEventId())) {
                return;
            }
        }
        event.setSequence(record.getNextSequence());
        record.setNextSequence(record.getNextSequence() + 1L);
        if (event.getCreatedAtEpochMs() <= 0L) {
            event.setCreatedAtEpochMs(now);
        }
        record.getMailbox().add(event);
    }

    /** Arms (or preserves) the persisted maxIdle and zero-active-children deadlines for a waiting thread. */
    private static void armWaitingTimers(TaskThreadRecord record, long now) {
        if (record.getWaitingSinceEpochMs() <= 0L) {
            record.setWaitingSinceEpochMs(now);
        }
        if (record.getMaxIdleTtlMs() > 0L && record.getIdleDeadlineEpochMs() <= 0L) {
            record.setIdleDeadlineEpochMs(now + record.getMaxIdleTtlMs());
        }
        if (record.hasActiveChildren()) {
            record.setZeroActiveChildrenSinceEpochMs(0L);
            record.setZeroActiveChildrenDeadlineEpochMs(0L);
        } else {
            armZeroActiveChildrenDeadline(record, now);
        }
    }

    private static void armZeroActiveChildrenDeadline(TaskThreadRecord record, long now) {
        if (record.getZeroActiveChildrenSinceEpochMs() <= 0L) {
            record.setZeroActiveChildrenSinceEpochMs(now);
        }
        if (record.getZeroActiveChildrenGraceTtlMs() > 0L) {
            record.setZeroActiveChildrenDeadlineEpochMs(
                    record.getZeroActiveChildrenSinceEpochMs() + record.getZeroActiveChildrenGraceTtlMs());
        } else {
            record.setZeroActiveChildrenDeadlineEpochMs(0L);
        }
    }

    /** Re-arms any missing persisted deadlines after restart; returns true when any field changed. */
    private static boolean rearmMissingDeadlines(TaskThreadRecord record, long now) {
        long waitingSince = record.getWaitingSinceEpochMs();
        long idleDeadline = record.getIdleDeadlineEpochMs();
        long zeroSince = record.getZeroActiveChildrenSinceEpochMs();
        long zeroDeadline = record.getZeroActiveChildrenDeadlineEpochMs();
        armWaitingTimers(record, now);
        return waitingSince != record.getWaitingSinceEpochMs()
                || idleDeadline != record.getIdleDeadlineEpochMs()
                || zeroSince != record.getZeroActiveChildrenSinceEpochMs()
                || zeroDeadline != record.getZeroActiveChildrenDeadlineEpochMs();
    }

    /** Marks the record CLOSED; returns true when the parent lease still needs releasing. */
    private static boolean markClosed(TaskThreadRecord record, long now, String reason) {
        record.setStatus(TaskThreadStatus.CLOSED);
        record.setClosedAtEpochMs(now);
        record.setClosedReason(trim(reason) == null ? CLOSE_REASON_REQUESTED : reason.trim());
        if (record.isParentLeaseReleased()) {
            return false;
        }
        record.setParentLeaseReleased(true);
        return true;
    }

    private static boolean containsTtlExpired(List<TaskThreadEvent> batch) {
        if (batch == null) {
            return false;
        }
        for (TaskThreadEvent event : batch) {
            if (event != null && event.getType() == TaskThreadEvent.Type.TTL_EXPIRED) {
                return true;
            }
        }
        return false;
    }

    private TaskThreadRecord loadRequired(String threadId) {
        TaskThreadRecord record = store.load(threadId);
        if (record == null) {
            throw new IllegalArgumentException("task thread not found: " + threadId);
        }
        return record;
    }

    private ReentrantLock recordLock(String threadId) {
        ReentrantLock existing = recordLocks.get(threadId);
        if (existing != null) {
            return existing;
        }
        ReentrantLock created = new ReentrantLock();
        ReentrantLock raced = recordLocks.putIfAbsent(threadId, created);
        return raced == null ? created : raced;
    }

    private PumpState pumpState(String threadId) {
        PumpState existing = pumps.get(threadId);
        if (existing != null) {
            return existing;
        }
        PumpState created = new PumpState();
        PumpState raced = pumps.putIfAbsent(threadId, created);
        return raced == null ? created : raced;
    }

    private void acquireSlot(String threadId) {
        llmSlotHolders.add(threadId);
    }

    private void releaseSlot(String threadId) {
        llmSlotHolders.remove(threadId);
    }

    private static List<String> copyList(List<String> source) {
        List<String> out = new ArrayList<String>();
        if (source != null) {
            for (String item : source) {
                String trimmed = trim(item);
                if (trimmed != null && !out.contains(trimmed)) {
                    out.add(trimmed);
                }
            }
        }
        return out;
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}