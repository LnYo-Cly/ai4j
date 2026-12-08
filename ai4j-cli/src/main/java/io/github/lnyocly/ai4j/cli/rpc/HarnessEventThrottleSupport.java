package io.github.lnyocly.ai4j.cli.rpc;

import java.io.Closeable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Leading+trailing coalescing throttle for high-frequency Harness control-plane events
 * ({@code harness.updated} and {@code agents.updated}), preventing O(N^2) full-overview
 * serialization storms during worker streaming ticks (DEF-OPS-04).
 */
final class HarnessEventThrottleSupport implements Closeable {

    static final long DEFAULT_OVERVIEW_MIN_INTERVAL_MS = 350L;
    static final long DEFAULT_AGENTS_MIN_INTERVAL_MS = 450L;

    private final long overviewMinIntervalMs;
    private final long agentsMinIntervalMs;
    private final Runnable overviewEmitter;
    private final Runnable agentsEmitter;

    private final ScheduledExecutorService scheduler;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private final Object overviewLock = new Object();
    private final AtomicLong lastOverviewEmitMs = new AtomicLong(0L);
    private final AtomicBoolean overviewPending = new AtomicBoolean(false);
    private ScheduledFuture<?> overviewTrailingTask;

    private final Object agentsLock = new Object();
    private final AtomicLong lastAgentsEmitMs = new AtomicLong(0L);
    private final AtomicBoolean agentsPending = new AtomicBoolean(false);
    private ScheduledFuture<?> agentsTrailingTask;

    HarnessEventThrottleSupport(Runnable overviewEmitter, Runnable agentsEmitter) {
        this(DEFAULT_OVERVIEW_MIN_INTERVAL_MS, DEFAULT_AGENTS_MIN_INTERVAL_MS, overviewEmitter, agentsEmitter);
    }

    HarnessEventThrottleSupport(long overviewMinIntervalMs,
                                long agentsMinIntervalMs,
                                Runnable overviewEmitter,
                                Runnable agentsEmitter) {
        this.overviewMinIntervalMs = Math.max(0L, overviewMinIntervalMs);
        this.agentsMinIntervalMs = Math.max(0L, agentsMinIntervalMs);
        this.overviewEmitter = overviewEmitter;
        this.agentsEmitter = agentsEmitter;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ai4j-harness-evt-coalescer");
                t.setDaemon(true);
                return t;
            }
        });
    }

    void requestOverviewEmit() {
        if (closed.get() || overviewEmitter == null) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean runNow = false;
        synchronized (overviewLock) {
            if (closed.get()) {
                return;
            }
            long elapsed = now - lastOverviewEmitMs.get();
            if (overviewMinIntervalMs <= 0L || elapsed >= overviewMinIntervalMs) {
                lastOverviewEmitMs.set(now);
                overviewPending.set(false);
                if (overviewTrailingTask != null) {
                    overviewTrailingTask.cancel(false);
                    overviewTrailingTask = null;
                }
                runNow = true;
            } else {
                overviewPending.set(true);
                if (overviewTrailingTask == null || overviewTrailingTask.isDone()) {
                    long delay = Math.max(10L, overviewMinIntervalMs - elapsed);
                    overviewTrailingTask = scheduler.schedule(new Runnable() {
                        @Override
                        public void run() {
                            flushOverviewTrailing();
                        }
                    }, delay, TimeUnit.MILLISECONDS);
                }
            }
        }
        if (runNow) {
            safeRun(overviewEmitter);
        }
    }

    void requestAgentsEmit() {
        if (closed.get() || agentsEmitter == null) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean runNow = false;
        synchronized (agentsLock) {
            if (closed.get()) {
                return;
            }
            long elapsed = now - lastAgentsEmitMs.get();
            if (agentsMinIntervalMs <= 0L || elapsed >= agentsMinIntervalMs) {
                lastAgentsEmitMs.set(now);
                agentsPending.set(false);
                if (agentsTrailingTask != null) {
                    agentsTrailingTask.cancel(false);
                    agentsTrailingTask = null;
                }
                runNow = true;
            } else {
                agentsPending.set(true);
                if (agentsTrailingTask == null || agentsTrailingTask.isDone()) {
                    long delay = Math.max(10L, agentsMinIntervalMs - elapsed);
                    agentsTrailingTask = scheduler.schedule(new Runnable() {
                        @Override
                        public void run() {
                            flushAgentsTrailing();
                        }
                    }, delay, TimeUnit.MILLISECONDS);
                }
            }
        }
        if (runNow) {
            safeRun(agentsEmitter);
        }
    }

    private void flushOverviewTrailing() {
        if (closed.get()) {
            return;
        }
        boolean shouldRun;
        synchronized (overviewLock) {
            overviewTrailingTask = null;
            shouldRun = !closed.get() && overviewPending.getAndSet(false);
            if (shouldRun) {
                lastOverviewEmitMs.set(System.currentTimeMillis());
            }
        }
        if (shouldRun) {
            safeRun(overviewEmitter);
        }
    }

    private void flushAgentsTrailing() {
        if (closed.get()) {
            return;
        }
        boolean shouldRun;
        synchronized (agentsLock) {
            agentsTrailingTask = null;
            shouldRun = !closed.get() && agentsPending.getAndSet(false);
            if (shouldRun) {
                lastAgentsEmitMs.set(System.currentTimeMillis());
            }
        }
        if (shouldRun) {
            safeRun(agentsEmitter);
        }
    }

    private static void safeRun(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void close() {
        closed.set(true);
        synchronized (overviewLock) {
            overviewPending.set(false);
            if (overviewTrailingTask != null) {
                overviewTrailingTask.cancel(false);
                overviewTrailingTask = null;
            }
        }
        synchronized (agentsLock) {
            agentsPending.set(false);
            if (agentsTrailingTask != null) {
                agentsTrailingTask.cancel(false);
                agentsTrailingTask = null;
            }
        }
        scheduler.shutdownNow();
    }
}
