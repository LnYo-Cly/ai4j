package io.github.lnyocly.ai4j.plugin.redis;

import io.github.lnyocly.ai4j.harness.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Reusable tenant-isolated wake/poll coordinator for Harness scheduling loops.
 *
 * <p>Uses {@link RedisHarnessLeaseNotifier} strictly as a non-authoritative
 * wake-up acceleration layer ({@code <keyPrefix>tenant:<tenantId>:wake}).
 * Whenever Redis throws connection/timeout errors or goes down, this coordinator
 * seamlessly degrades to short-interval authoritative DB polling without losing
 * consistency or throwing uncaught Redis errors, and automatically returns to
 * wake-accelerated mode once Redis recovers.</p>
 */
public final class RedisWakeablePollCoordinator {

    private static final Logger log = LoggerFactory.getLogger(RedisWakeablePollCoordinator.class);

    public static final long DEFAULT_FALLBACK_POLL_INTERVAL_MS = 1_000L;
    public static final long DEFAULT_RECOVERY_PROBE_INTERVAL_MS = 5_000L;
    public static final int DEFAULT_MAX_WAKE_BATCH = 32;

    public enum Mode {
        WAKE_ACCELERATED,
        DB_POLL_DEGRADED
    }

    /** Callback executing the authoritative DB claim/poll step. */
    public interface DbPollAction<T> {
        T pollDb();
    }

    private final RedisHarnessLeaseNotifier notifier;
    private final String tenantId;
    private final long fallbackPollIntervalMs;
    private final long recoveryProbeIntervalMs;
    private final int maxWakeBatch;
    private final LongSupplier clock;

    private final AtomicBoolean degraded = new AtomicBoolean(false);
    private final AtomicLong degradedTransitions = new AtomicLong(0L);
    private final AtomicLong recoveredTransitions = new AtomicLong(0L);
    private final AtomicLong wakePollHits = new AtomicLong(0L);
    private final AtomicLong dbPollExecutions = new AtomicLong(0L);
    private final AtomicLong lastDbPollEpochMs = new AtomicLong(0L);
    private final AtomicLong lastProbeEpochMs = new AtomicLong(0L);
    private volatile String lastRedisError;

    public RedisWakeablePollCoordinator(RedisHarnessLeaseNotifier notifier, String tenantId) {
        this(notifier, tenantId, DEFAULT_FALLBACK_POLL_INTERVAL_MS, DEFAULT_RECOVERY_PROBE_INTERVAL_MS,
                DEFAULT_MAX_WAKE_BATCH, System::currentTimeMillis);
    }

    public RedisWakeablePollCoordinator(RedisHarnessLeaseNotifier notifier,
                                        String tenantId,
                                        long fallbackPollIntervalMs,
                                        long recoveryProbeIntervalMs) {
        this(notifier, tenantId, fallbackPollIntervalMs, recoveryProbeIntervalMs,
                DEFAULT_MAX_WAKE_BATCH, System::currentTimeMillis);
    }

    public RedisWakeablePollCoordinator(RedisHarnessLeaseNotifier notifier,
                                        String tenantId,
                                        long fallbackPollIntervalMs,
                                        long recoveryProbeIntervalMs,
                                        int maxWakeBatch,
                                        LongSupplier clock) {
        if (notifier == null) {
            throw new IllegalArgumentException("RedisHarnessLeaseNotifier must not be null");
        }
        this.notifier = notifier;
        this.tenantId = TenantContext.normalizeTenantId(tenantId);
        this.fallbackPollIntervalMs = Math.max(50L, fallbackPollIntervalMs);
        this.recoveryProbeIntervalMs = Math.max(100L, recoveryProbeIntervalMs);
        this.maxWakeBatch = Math.max(1, maxWakeBatch);
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getWakeChannel() {
        return notifier.getTenantWakeChannel(tenantId);
    }

    public Mode getMode() {
        return degraded.get() ? Mode.DB_POLL_DEGRADED : Mode.WAKE_ACCELERATED;
    }

    public boolean isDegraded() {
        return degraded.get();
    }

    public String getLastRedisError() {
        return lastRedisError;
    }

    public long getDegradedTransitions() {
        return degradedTransitions.get();
    }

    public long getRecoveredTransitions() {
        return recoveredTransitions.get();
    }

    public long getWakePollHits() {
        return wakePollHits.get();
    }

    public long getDbPollExecutions() {
        return dbPollExecutions.get();
    }

    /**
     * Best-effort tenant-scoped wake publish that never throws on Redis outage;
     * failures transition the coordinator into {@link Mode#DB_POLL_DEGRADED}.
     */
    public boolean tryPublishWake(String executionId, String scopeKey, String targetNodeId, String eventType) {
        try {
            notifier.publishWake(tenantId, executionId, scopeKey, targetNodeId, eventType);
            if (degraded.compareAndSet(true, false)) {
                lastRedisError = null;
                recoveredTransitions.incrementAndGet();
                log.info("Redis wake layer recovered for tenant '{}' during publishWake", tenantId);
            }
            return true;
        } catch (RuntimeException ex) {
            enterDegraded(ex, clock.getAsLong());
            return false;
        }
    }

    /**
     * Executes one coordination cycle:
     * <ul>
     *   <li>In {@link Mode#WAKE_ACCELERATED}, consumes tenant wake signals and triggers
     *       {@code dbPollAction} immediately when wakes arrive or when the safety fallback
     *       interval has elapsed.</li>
     *   <li>On any Redis failure, transitions into {@link Mode#DB_POLL_DEGRADED} without
     *       propagating the Redis exception and immediately polls the authoritative DB.</li>
     *   <li>In {@link Mode#DB_POLL_DEGRADED}, polls the DB on the short fallback cadence and
     *       periodically probes Redis health to automatically restore wake acceleration.</li>
     * </ul>
     */
    public synchronized <T> PollCycleResult<T> pollOnce(DbPollAction<T> dbPollAction) {
        if (dbPollAction == null) {
            throw new IllegalArgumentException("dbPollAction must not be null");
        }
        long now = clock.getAsLong();

        if (degraded.get()) {
            if (now - lastProbeEpochMs.get() >= recoveryProbeIntervalMs) {
                lastProbeEpochMs.set(now);
                if (notifier.isHealthy()) {
                    degraded.set(false);
                    lastRedisError = null;
                    recoveredTransitions.incrementAndGet();
                    log.info("Redis wake layer recovered for tenant '{}'; returning to WAKE_ACCELERATED mode", tenantId);
                    return runWakeAcceleratedCycle(dbPollAction, now);
                }
            }
            return runDegradedDbCycle(dbPollAction, now);
        }

        return runWakeAcceleratedCycle(dbPollAction, now);
    }

    public Map<String, Object> statusSnapshot() {
        Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("tenantId", tenantId);
        snapshot.put("wakeChannel", getWakeChannel());
        snapshot.put("mode", getMode().name());
        snapshot.put("degraded", Boolean.valueOf(degraded.get()));
        snapshot.put("fallbackPollIntervalMs", Long.valueOf(fallbackPollIntervalMs));
        snapshot.put("recoveryProbeIntervalMs", Long.valueOf(recoveryProbeIntervalMs));
        snapshot.put("degradedTransitions", Long.valueOf(degradedTransitions.get()));
        snapshot.put("recoveredTransitions", Long.valueOf(recoveredTransitions.get()));
        snapshot.put("wakePollHits", Long.valueOf(wakePollHits.get()));
        snapshot.put("dbPollExecutions", Long.valueOf(dbPollExecutions.get()));
        if (lastRedisError != null) {
            snapshot.put("lastRedisError", lastRedisError);
        }
        return snapshot;
    }

    private <T> PollCycleResult<T> runWakeAcceleratedCycle(DbPollAction<T> dbPollAction, long now) {
        List<RedisHarnessLeaseNotifier.WakeSignal> wakes;
        try {
            wakes = notifier.pollWakes(tenantId, maxWakeBatch);
        } catch (RuntimeException ex) {
            enterDegraded(ex, now);
            T dbResult = executeDbPoll(dbPollAction, now);
            return new PollCycleResult<T>(
                    Mode.DB_POLL_DEGRADED, true, false, true,
                    Collections.<RedisHarnessLeaseNotifier.WakeSignal>emptyList(), dbResult, lastRedisError);
        }

        if (wakes != null && !wakes.isEmpty()) {
            wakePollHits.incrementAndGet();
            T dbResult = executeDbPoll(dbPollAction, now);
            return new PollCycleResult<T>(
                    Mode.WAKE_ACCELERATED, false, true, true,
                    Collections.unmodifiableList(wakes), dbResult, null);
        }

        long prevDbPoll = lastDbPollEpochMs.get();
        if (prevDbPoll == 0L || now - prevDbPoll >= fallbackPollIntervalMs) {
            T dbResult = executeDbPoll(dbPollAction, now);
            return new PollCycleResult<T>(
                    Mode.WAKE_ACCELERATED, false, false, true,
                    Collections.<RedisHarnessLeaseNotifier.WakeSignal>emptyList(), dbResult, null);
        }

        return new PollCycleResult<T>(
                Mode.WAKE_ACCELERATED, false, false, false,
                Collections.<RedisHarnessLeaseNotifier.WakeSignal>emptyList(), null, null);
    }

    private <T> PollCycleResult<T> runDegradedDbCycle(DbPollAction<T> dbPollAction, long now) {
        long prevDbPoll = lastDbPollEpochMs.get();
        if (prevDbPoll == 0L || now - prevDbPoll >= fallbackPollIntervalMs) {
            T dbResult = executeDbPoll(dbPollAction, now);
            return new PollCycleResult<T>(
                    Mode.DB_POLL_DEGRADED, true, false, true,
                    Collections.<RedisHarnessLeaseNotifier.WakeSignal>emptyList(), dbResult, lastRedisError);
        }
        return new PollCycleResult<T>(
                Mode.DB_POLL_DEGRADED, true, false, false,
                Collections.<RedisHarnessLeaseNotifier.WakeSignal>emptyList(), null, lastRedisError);
    }

    private <T> T executeDbPoll(DbPollAction<T> dbPollAction, long now) {
        lastDbPollEpochMs.set(now);
        dbPollExecutions.incrementAndGet();
        return dbPollAction.pollDb();
    }

    private void enterDegraded(RuntimeException ex, long now) {
        String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        lastRedisError = message;
        lastProbeEpochMs.set(now);
        if (degraded.compareAndSet(false, true)) {
            degradedTransitions.incrementAndGet();
            log.warn("Redis wake layer degraded to DB short-polling for tenant '{}': {}", tenantId, message);
        }
    }

    public static final class PollCycleResult<T> {
        private final Mode mode;
        private final boolean degraded;
        private final boolean triggeredByWake;
        private final boolean dbPolled;
        private final List<RedisHarnessLeaseNotifier.WakeSignal> wakes;
        private final T result;
        private final String redisError;

        PollCycleResult(Mode mode,
                        boolean degraded,
                        boolean triggeredByWake,
                        boolean dbPolled,
                        List<RedisHarnessLeaseNotifier.WakeSignal> wakes,
                        T result,
                        String redisError) {
            this.mode = mode;
            this.degraded = degraded;
            this.triggeredByWake = triggeredByWake;
            this.dbPolled = dbPolled;
            this.wakes = wakes == null
                    ? Collections.<RedisHarnessLeaseNotifier.WakeSignal>emptyList() : wakes;
            this.result = result;
            this.redisError = redisError;
        }

        public Mode getMode() {
            return mode;
        }

        public boolean isDegraded() {
            return degraded;
        }

        public boolean isTriggeredByWake() {
            return triggeredByWake;
        }

        public boolean isDbPolled() {
            return dbPolled;
        }

        public int getWakesConsumed() {
            return wakes.size();
        }

        public List<RedisHarnessLeaseNotifier.WakeSignal> getWakes() {
            return wakes;
        }

        public T getResult() {
            return result;
        }

        public String getRedisError() {
            return redisError;
        }
    }
}
