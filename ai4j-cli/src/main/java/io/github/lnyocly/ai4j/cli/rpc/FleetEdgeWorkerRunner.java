package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessSliceUsage;
import io.github.lnyocly.ai4j.harness.fleet.FleetTransport;
import io.github.lnyocly.ai4j.harness.fleet.HttpFleetTransport;
import okhttp3.OkHttpClient;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Production-hardened Fleet Edge Worker daemon runner bridging a remote control plane
 * (either the new {@code /api/harness/edge/*} REST control plane or legacy {@code /fleet/*})
 * to local execution.
 *
 * <p>Key durability and safety guarantees:</p>
 * <ul>
 *   <li><b>Disk-persisted idempotent outbox</b> ({@code <stateDir>/outbox/*.json}): outcomes are
 *       written ahead with deterministic {@code Idempotency-Key} before network transmission and
 *       retried in FIFO order across center restarts or transient disconnects.</li>
 *   <li><b>Periodic lease heartbeat &amp; graceful EPOCH_FENCED stop-loss</b>: while an execution is
 *       in flight, periodic heartbeats detect lease takeover ({@code 409 EPOCH_FENCED}), immediately
 *       signal cancellation to the local execution, drop fenced outbox entries, and preserve the
 *       local workspace untouched.</li>
 *   <li><b>Protocol version handshake gate</b>: sends {@code X-Ai4j-Protocol-Version} on every
 *       request; on {@code 426 PROTOCOL_VERSION_UNSUPPORTED}, records actionable upgrade guidance
 *       and halts futile retries.</li>
 * </ul>
 */
final class FleetEdgeWorkerRunner implements AutoCloseable {

    static final long DEFAULT_LEASE_DURATION_MS = 180_000L;
    static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 15_000L;

    interface ExecutionHandler {
        ExecutionOutput execute(ExecutionRecord execution) throws Exception;
    }

    /**
     * Cancellable execution handler notified immediately when the center fences the active lease.
     */
    interface CancellableExecutionHandler {
        ExecutionOutput execute(ExecutionRecord execution, ExecutionContext context) throws Exception;
    }

    /**
     * Execution cancellation context passed to in-flight edge executions so they can stop
     * gracefully on {@code EPOCH_FENCED} while preserving local workspace files.
     */
    static final class ExecutionContext {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean fenced = new AtomicBoolean(false);
        private volatile String cancellationReason;
        private final List<Runnable> cancelCallbacks = new CopyOnWriteArrayList<Runnable>();
        private final EdgeReviewExecutionContext reviewContext;

        ExecutionContext() { this(null); }
        ExecutionContext(ExecutionRecord exec) { this.reviewContext = EdgeReviewExecutionContext.from(exec); }

        boolean isCancelled() { return cancelled.get(); }
        boolean isFenced() { return fenced.get(); }
        String getCancellationReason() { return cancellationReason; }
        EdgeReviewExecutionContext getReviewContext() { return reviewContext; }
        boolean isReviewExecution() { return reviewContext.isReviewExecution(); }
        String getExecutionKind() { return reviewContext.getExecutionKind(); }
        String getReviewSubmissionId() { return reviewContext.getReviewSubmissionId(); }
        String getReviewSubmissionDigest() { return reviewContext.getReviewSubmissionDigest(); }
        String getAgentId() { return reviewContext.getAgentId(); }
        String getSquadId() { return reviewContext.getSquadId(); }

        void registerCancelCallback(Runnable callback) {
            if (callback == null) {
                return;
            }
            cancelCallbacks.add(callback);
            if (cancelled.get()) {
                invokeCallbackSafely(callback);
            }
        }

        void cancel(boolean fencedFlag, String reason) {
            if (fencedFlag) {
                fenced.set(true);
            }
            if (reason != null && cancellationReason == null) {
                cancellationReason = reason;
            }
            if (cancelled.compareAndSet(false, true)) {
                for (Runnable callback : cancelCallbacks) {
                    invokeCallbackSafely(callback);
                }
            }
        }

        private static void invokeCallbackSafely(Runnable callback) {
            try {
                callback.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    static final class ExecutionOutput {
        final String outputText;
        final String checkpointSummary;
        final Map<String, Object> metadata;
        final HarnessSliceUsage sliceUsage;

        ExecutionOutput(String outputText, String checkpointSummary, Map<String, Object> metadata) {
            this(outputText, checkpointSummary, metadata, null);
        }

        ExecutionOutput(String outputText,
                        String checkpointSummary,
                        Map<String, Object> metadata,
                        HarnessSliceUsage sliceUsage) {
            this.outputText = outputText;
            this.checkpointSummary = checkpointSummary;
            this.metadata = metadata == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(metadata));
            this.sliceUsage = sliceUsage == null ? null : HarnessJson.copy(sliceUsage, HarnessSliceUsage.class);
        }
    }

    /**
     * Raised when the center returns {@code 426 Upgrade Required} with
     * {@code PROTOCOL_VERSION_UNSUPPORTED}.
     */
    static final class ProtocolVersionUnsupportedException extends RuntimeException {
        private final int clientProtocolVersion;
        private final int minSupportedProtocolVersion;
        private final String upgradeGuidance;

        ProtocolVersionUnsupportedException(int clientProtocolVersion,
                                            int minSupportedProtocolVersion,
                                            String upgradeGuidance) {
            super(upgradeGuidance != null && !upgradeGuidance.trim().isEmpty()
                    ? upgradeGuidance
                    : HarnessControlPlaneProtocol.upgradeGuidance(clientProtocolVersion, minSupportedProtocolVersion));
            this.clientProtocolVersion = clientProtocolVersion;
            this.minSupportedProtocolVersion = minSupportedProtocolVersion;
            this.upgradeGuidance = getMessage();
        }

        int getClientProtocolVersion() { return clientProtocolVersion; }
        int getMinSupportedProtocolVersion() { return minSupportedProtocolVersion; }
        String getUpgradeGuidance() { return upgradeGuidance; }
    }

    /**
     * Transport abstraction supporting both the v1 REST control plane ({@code /api/harness/edge/*})
     * and the legacy {@link FleetTransport} ({@code /fleet/*}).
     */
    interface EdgeCenterClient extends AutoCloseable {
        boolean ensureReady();

        List<ExecutionRecord> claimExecutions(String nodeId,
                                              String workerId,
                                              List<String> tags,
                                              int maxCount,
                                              long leaseDurationMs,
                                              int protocolVersion) throws Exception;

        void heartbeat(String nodeId,
                       String executionId,
                       String leaseId,
                       long fencingToken,
                       long leaseDurationMs,
                       int protocolVersion) throws Exception;

        void reportOutcome(String nodeId,
                           String idempotencyKey,
                           HarnessExecutionOutcome outcome,
                           int protocolVersion) throws Exception;

        default void reportProgressOrEvidence(String nodeId, String idempotencyKey, String executionId,
                                              long leaseEpoch, String sourceEventId, String entryKind,
                                              Map<String, Object> eventPayload, int protocolVersion) throws Exception {
            throw new UnsupportedOperationException("Offline " + entryKind + " delivery is not implemented");
        }

        @Override
        void close();
    }

    private final String centerUrl;
    private final String nodeId;
    private final String displayName;
    private final List<String> tags;
    private final long pollIntervalMs;
    private final long leaseDurationMs;
    private final long heartbeatIntervalMs;
    private final int protocolVersion;
    private final EdgeCenterClient centerClient;
    private final CancellableExecutionHandler handler;
    private final OkHttpClient ownedHttpClient;
    private final EdgeOutcomeOutbox outbox;
    private final EdgeFencingConflictSupport.ConflictStore conflictStore;
    private final Path ephemeralStateDir;
    private final LongSupplier clock;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean polling = new AtomicBoolean(false);
    private final AtomicBoolean protocolUnsupported = new AtomicBoolean(false);
    private final AtomicLong claimedCount = new AtomicLong(0L);
    private final AtomicLong completedCount = new AtomicLong(0L);
    private final AtomicLong failedCount = new AtomicLong(0L);
    private final AtomicLong fencedCount = new AtomicLong(0L);
    private final AtomicLong deliveredOutboxCount = new AtomicLong(0L);
    private volatile long lastPollEpochMs = 0L;
    private volatile String lastError = null;
    private volatile String protocolUpgradeGuidance = null;
    private volatile boolean joined = false;
    private ScheduledExecutorService scheduler;
    private ScheduledExecutorService heartbeatExecutor;

    FleetEdgeWorkerRunner(String centerUrl,
                          String centerToken,
                          String nodeId,
                          String displayName,
                          List<String> tags,
                          long pollIntervalMs,
                          ExecutionHandler handler) {
        this.centerUrl = FleetEdgeCenterClients.trimTrailingSlash(centerUrl);
        this.nodeId = (nodeId == null || nodeId.trim().isEmpty()) ? FleetEdgeCenterClients.defaultNodeId() : nodeId.trim();
        this.displayName = (displayName == null || displayName.trim().isEmpty()) ? this.nodeId : displayName.trim();
        this.tags = tags == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<String>(tags));
        this.pollIntervalMs = Math.max(500L, pollIntervalMs);
        this.leaseDurationMs = DEFAULT_LEASE_DURATION_MS;
        this.heartbeatIntervalMs = DEFAULT_HEARTBEAT_INTERVAL_MS;
        this.protocolVersion = HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION;
        this.handler = adaptHandler(handler);
        this.ownedHttpClient = FleetEdgeCenterClients.buildHttpClient(centerToken, this.protocolVersion);
        FleetTransport legacyTransport = new HttpFleetTransport(this.centerUrl, this.ownedHttpClient);
        this.centerClient = new FleetEdgeCenterClients.LegacyFleetTransportEdgeClient(
                this.nodeId, this.displayName, this.tags, legacyTransport);
        this.ephemeralStateDir = null;
        Path resolvedDir = FleetEdgeCenterClients.defaultStateDir(this.nodeId);
        this.outbox = new EdgeOutcomeOutbox(resolvedDir);
        this.conflictStore = new EdgeFencingConflictSupport.ConflictStore(resolvedDir);
        this.clock = System::currentTimeMillis;
    }

    /** Package-private constructor for deterministic in-memory FleetTransport testing. */
    FleetEdgeWorkerRunner(String centerUrl,
                          String nodeId,
                          List<String> tags,
                          long pollIntervalMs,
                          FleetTransport transport,
                          ExecutionHandler handler) {
        this.centerUrl = centerUrl == null ? "in-memory://fleet" : centerUrl;
        this.nodeId = (nodeId == null || nodeId.trim().isEmpty()) ? FleetEdgeCenterClients.defaultNodeId() : nodeId.trim();
        this.displayName = this.nodeId;
        this.tags = tags == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<String>(tags));
        this.pollIntervalMs = Math.max(100L, pollIntervalMs);
        this.leaseDurationMs = DEFAULT_LEASE_DURATION_MS;
        this.heartbeatIntervalMs = DEFAULT_HEARTBEAT_INTERVAL_MS;
        this.protocolVersion = HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION;
        this.ownedHttpClient = null;
        this.centerClient = new FleetEdgeCenterClients.LegacyFleetTransportEdgeClient(
                this.nodeId, this.displayName, this.tags, transport);
        this.handler = adaptHandler(handler);
        this.ephemeralStateDir = FleetEdgeCenterClients.createEphemeralStateDir();
        this.outbox = new EdgeOutcomeOutbox(this.ephemeralStateDir);
        this.conflictStore = new EdgeFencingConflictSupport.ConflictStore(this.ephemeralStateDir);
        this.clock = System::currentTimeMillis;
    }

    /**
     * Hardened control-plane constructor accepting an explicit {@link EdgeCenterClient},
     * disk-persisted {@code stateDir} for {@link EdgeOutcomeOutbox}, heartbeat/lease cadence,
     * protocol version, and {@link CancellableExecutionHandler}.
     */
    FleetEdgeWorkerRunner(String centerUrl,
                          String nodeId,
                          String displayName,
                          List<String> tags,
                          long pollIntervalMs,
                          long leaseDurationMs,
                          long heartbeatIntervalMs,
                          int protocolVersion,
                          Path stateDir,
                          long outboxInitialBackoffMs,
                          long outboxMaxBackoffMs,
                          EdgeCenterClient centerClient,
                          CancellableExecutionHandler handler,
                          LongSupplier clock) {
        if (centerClient == null) {
            throw new IllegalArgumentException("centerClient must not be null");
        }
        if (handler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        this.centerUrl = FleetEdgeCenterClients.trimTrailingSlash(centerUrl);
        this.nodeId = (nodeId == null || nodeId.trim().isEmpty()) ? FleetEdgeCenterClients.defaultNodeId() : nodeId.trim();
        this.displayName = (displayName == null || displayName.trim().isEmpty()) ? this.nodeId : displayName.trim();
        this.tags = tags == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<String>(tags));
        this.pollIntervalMs = Math.max(20L, pollIntervalMs);
        this.leaseDurationMs = Math.max(500L, leaseDurationMs);
        this.heartbeatIntervalMs = Math.max(20L, heartbeatIntervalMs);
        this.protocolVersion = protocolVersion;
        this.ownedHttpClient = null;
        this.centerClient = centerClient;
        this.handler = handler;
        this.ephemeralStateDir = null;
        Path resolvedStateDir = stateDir != null ? stateDir : FleetEdgeCenterClients.defaultStateDir(this.nodeId);
        this.outbox = new EdgeOutcomeOutbox(resolvedStateDir, outboxInitialBackoffMs, outboxMaxBackoffMs);
        this.conflictStore = new EdgeFencingConflictSupport.ConflictStore(resolvedStateDir);
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    /**
     * Factory wiring {@link FleetEdgeCenterClients.HttpControlPlaneEdgeClient} against the Spring Boot center REST API
     * ({@code ${centerUrl}${basePath}/edge/*}).
     */
    static FleetEdgeWorkerRunner forControlPlaneHttp(String centerUrl,
                                                     String basePath,
                                                     String tenantId,
                                                     String nodeId,
                                                     String credentialToken,
                                                     List<String> tags,
                                                     long pollIntervalMs,
                                                     long leaseDurationMs,
                                                     long heartbeatIntervalMs,
                                                     int protocolVersion,
                                                     Path stateDir,
                                                     CancellableExecutionHandler handler) {
        return forControlPlaneHttp(centerUrl, basePath, tenantId, nodeId, credentialToken, null,
                tags, pollIntervalMs, leaseDurationMs, heartbeatIntervalMs, protocolVersion, stateDir, handler);
    }

    static FleetEdgeWorkerRunner forControlPlaneHttp(String centerUrl, String basePath, String tenantId,
                                                     String nodeId, String credentialToken, String identityId,
                                                     List<String> tags, long pollIntervalMs, long leaseDurationMs,
                                                     long heartbeatIntervalMs, int protocolVersion,
                                                     Path stateDir, CancellableExecutionHandler handler) {
        FleetEdgeCenterClients.HttpControlPlaneEdgeClient httpClient =
                new FleetEdgeCenterClients.HttpControlPlaneEdgeClient(
                        centerUrl, basePath, tenantId, nodeId, credentialToken, identityId, protocolVersion);
        return new FleetEdgeWorkerRunner(centerUrl, nodeId, nodeId, tags, pollIntervalMs, leaseDurationMs,
                heartbeatIntervalMs, protocolVersion, stateDir, EdgeOutcomeOutbox.DEFAULT_INITIAL_BACKOFF_MS,
                EdgeOutcomeOutbox.DEFAULT_MAX_BACKOFF_MS, httpClient, handler, System::currentTimeMillis);
    }

    EdgeOutcomeOutbox getOutbox() { return outbox; }
    EdgeFencingConflictSupport.ConflictStore getConflictStore() { return conflictStore; }
    List<EdgeFencingConflictSupport.EdgeSyncConflictRecord> listConflicts() { return conflictStore.listAll(); }
    List<EdgeOutcomeOutbox.OutboxEntry> listAcceptedSyncingEntries() { return outbox.listAcceptedSyncing(); }
    int confirmProjectionSynced(long projectedEventSeq) { return outbox.confirmProjectionSynced(projectedEventSeq); }
    boolean isProtocolUnsupported() { return protocolUnsupported.get(); }
    String getProtocolUpgradeGuidance() { return protocolUpgradeGuidance; }

    void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        ensureHeartbeatExecutor();
        if (!protocolUnsupported.get()) {
            tryJoinIfNeeded();
        }
        this.scheduler = FleetEdgeCenterClients.newDaemonScheduler("ai4j-fleet-edge-" + nodeId);
        this.scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                if (running.get() && !protocolUnsupported.get()) {
                    pollOnce();
                }
            }
        }, Math.min(250L, pollIntervalMs), pollIntervalMs, TimeUnit.MILLISECONDS);
    }

    /**
     * Flushes due disk-persisted outbox entries in strict FIFO order.
     *
     * @return number of entries delivered (excluding fenced/dropped entries)
     */
    int flushOutboxOnce() {
        if (protocolUnsupported.get()) {
            return 0;
        }
        return flushOutboxInternal().deliveredCount;
    }

    /** Executes one outbox-flush + join + claim + heartbeat-monitored execution cycle. Safe for direct tests. */
    int pollOnce() {
        if (protocolUnsupported.get()) {
            return 0;
        }
        if (!polling.compareAndSet(false, true)) {
            return 0;
        }
        try {
            lastPollEpochMs = clock.getAsLong();
            if (!tryJoinIfNeeded()) {
                return 0;
            }
            OutboxFlushResult flushResult = flushOutboxInternal();
            if (protocolUnsupported.get() || flushResult.transientFailure) {
                return 0;
            }
            List<ExecutionRecord> executions = centerClient.claimExecutions(
                    nodeId,
                    "edge-worker:" + nodeId,
                    tags,
                    1,
                    leaseDurationMs,
                    protocolVersion);
            lastError = null;
            if (executions == null || executions.isEmpty()) {
                return 0;
            }
            int processed = 0;
            for (ExecutionRecord exec : executions) {
                if (exec == null || exec.getExecutionId() == null) {
                    continue;
                }
                if (protocolUnsupported.get()) {
                    break;
                }
                claimedCount.incrementAndGet();
                processClaimedExecution(exec);
                processed++;
            }
            return processed;
        } catch (ProtocolVersionUnsupportedException ex) {
            recordProtocolUnsupported(ex);
            return 0;
        } catch (Exception ex) {
            if (isProtocolUnsupportedException(ex)) {
                recordProtocolUnsupported(toProtocolException(ex, protocolVersion));
                return 0;
            }
            lastError = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            if (lastError.contains("401") || lastError.toLowerCase(Locale.ROOT).contains("unauthorized")) {
                joined = false;
            }
            return 0;
        } finally {
            polling.set(false);
        }
    }

    private OutboxFlushResult flushOutboxInternal() {
        long now = clock.getAsLong();
        List<EdgeOutcomeOutbox.OutboxEntry> pending = outbox.listPending();
        int delivered = 0;
        for (EdgeOutcomeOutbox.OutboxEntry entry : pending) {
            if (protocolUnsupported.get()) {
                return new OutboxFlushResult(delivered, false);
            }
            if (EdgeOutcomeOutbox.STATE_ACCEPTED_SYNCING.equals(entry.getDeliveryState())) {
                // Already durably accepted by center; block duplicate resubmission until projection catches up.
                continue;
            }
            if (entry.getNextRetryAtEpochMs() > now) {
                // Head-of-line entry is still in retry backoff; hold later entries and
                // avoid claiming new executions so strict FIFO delivery ordering is preserved.
                return new OutboxFlushResult(delivered, true);
            }
            DeliveryOutcome delivery = deliverOutboxEntry(entry);
            if (delivery == DeliveryOutcome.DELIVERED) {
                delivered++;
            } else if (delivery == DeliveryOutcome.PROTOCOL_UNSUPPORTED) {
                return new OutboxFlushResult(delivered, false);
            } else if (delivery == DeliveryOutcome.TRANSIENT_FAILURE) {
                // Stop flushing further entries so strict FIFO ordering is preserved across outage.
                return new OutboxFlushResult(delivered, true);
            }
        }
        return new OutboxFlushResult(delivered, false);
    }

    private boolean tryJoinIfNeeded() {
        if (protocolUnsupported.get()) {
            return false;
        }
        if (joined) {
            return true;
        }
        try {
            joined = centerClient.ensureReady();
            if (joined) {
                lastError = null;
            }
            return joined;
        } catch (ProtocolVersionUnsupportedException ex) {
            recordProtocolUnsupported(ex);
            joined = false;
            return false;
        } catch (Exception ex) {
            if (isProtocolUnsupportedException(ex)) {
                recordProtocolUnsupported(toProtocolException(ex, protocolVersion));
            } else {
                lastError = "Edge join failed: "
                        + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            }
            joined = false;
            return false;
        }
    }

    private void processClaimedExecution(final ExecutionRecord exec) {
        final ExecutionContext context = new ExecutionContext(exec);
        final Thread executionThread = Thread.currentThread();
        final AtomicReference<ScheduledFuture<?>> heartbeatRef = new AtomicReference<ScheduledFuture<?>>();
        ScheduledFuture<?> heartbeatFuture = startExecutionHeartbeat(exec, context, executionThread, heartbeatRef);
        heartbeatRef.set(heartbeatFuture);

        HarnessExecutionOutcome outcome = null;
        boolean executionSucceeded = false;
        try {
            ExecutionOutput output = handler.execute(exec, context);
            if (context.isFenced()) {
                handleFencedStopLoss(exec, context.getCancellationReason());
                return;
            }
            outcome = FleetEdgeCenterClients.buildSuccessOutcome(nodeId, exec, output);
            executionSucceeded = true;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                // Clear interrupt flag after fencing stop-loss or cancellation.
                Thread.interrupted();
            }
            if (context.isFenced()) {
                handleFencedStopLoss(exec, context.getCancellationReason());
                return;
            }
            outcome = FleetEdgeCenterClients.buildFailureOutcome(nodeId, exec, ex);
        } finally {
            if (heartbeatFuture != null) {
                heartbeatFuture.cancel(false);
            }
            // Clear any late interrupt fired by a concurrent heartbeat right as execution exited.
            if (context.isFenced()) {
                Thread.interrupted();
            }
        }

        // Write-ahead to durable disk outbox BEFORE network submission.
        EdgeOutcomeOutbox.OutboxEntry entry = outbox.enqueue(nodeId, outcome, clock.getAsLong());
        DeliveryOutcome delivery = deliverOutboxEntry(entry);
        if (delivery == DeliveryOutcome.DELIVERED) {
            if (executionSucceeded) {
                completedCount.incrementAndGet();
            } else {
                failedCount.incrementAndGet();
            }
        } else if (delivery == DeliveryOutcome.TRANSIENT_FAILURE && !executionSucceeded) {
            failedCount.incrementAndGet();
        }
    }

    private ScheduledFuture<?> startExecutionHeartbeat(final ExecutionRecord exec,
                                                       final ExecutionContext context,
                                                       final Thread executionThread,
                                                       final AtomicReference<ScheduledFuture<?>> selfRef) {
        if (exec.getLeaseId() == null || exec.getLeaseId().trim().isEmpty()) {
            return null;
        }
        ScheduledExecutorService hbExec = ensureHeartbeatExecutor();
        return hbExec.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                if (context.isCancelled() || protocolUnsupported.get()) {
                    ScheduledFuture<?> f = selfRef.get();
                    if (f != null) {
                        f.cancel(false);
                    }
                    return;
                }
                try {
                    centerClient.heartbeat(
                            nodeId,
                            exec.getExecutionId(),
                            exec.getLeaseId(),
                            exec.getFencingToken(),
                            leaseDurationMs,
                            protocolVersion);
                } catch (ProtocolVersionUnsupportedException ex) {
                    recordProtocolUnsupported(ex);
                    ScheduledFuture<?> f = selfRef.get();
                    if (f != null) {
                        f.cancel(false);
                    }
                } catch (Exception ex) {
                    if (isProtocolUnsupportedException(ex)) {
                        recordProtocolUnsupported(toProtocolException(ex, protocolVersion));
                        ScheduledFuture<?> f = selfRef.get();
                        if (f != null) {
                            f.cancel(false);
                        }
                        return;
                    }
                    if (isFencedException(ex)) {
                        String reason = ex.getMessage() == null ? HarnessLeaseCoordinator.ERROR_EPOCH_FENCED : ex.getMessage();
                        context.cancel(true, reason);
                        executionThread.interrupt();
                        ScheduledFuture<?> f = selfRef.get();
                        if (f != null) {
                            f.cancel(false);
                        }
                    } else {
                        // Transient network failure during heartbeat: keep local work alive until center returns or fences.
                        lastError = "Heartbeat transient error: "
                                + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                    }
                }
            }
        }, heartbeatIntervalMs, heartbeatIntervalMs, TimeUnit.MILLISECONDS);
    }

    private void handleFencedStopLoss(ExecutionRecord exec, String reason) {
        fencedCount.incrementAndGet();
        outbox.dropByExecution(exec.getExecutionId(), exec.getFencingToken());
        conflictStore.record(EdgeFencingConflictSupport.buildFromExecution(nodeId, exec, reason, clock.getAsLong()));
        lastError = "Execution " + exec.getExecutionId() + " fenced ("
                + (reason == null ? HarnessLeaseCoordinator.ERROR_EPOCH_FENCED : reason)
                + "); cancelled gracefully and preserved local workspace.";
    }

    private DeliveryOutcome deliverOutboxEntry(EdgeOutcomeOutbox.OutboxEntry entry) {
        if (entry == null) { return DeliveryOutcome.FENCED_DROPPED; }
        boolean isEvent = EdgeOutcomeOutbox.KIND_PROGRESS.equalsIgnoreCase(entry.getEntryKind())
                || EdgeOutcomeOutbox.KIND_EVIDENCE.equalsIgnoreCase(entry.getEntryKind());
        if (!isEvent && entry.getOutcome() == null) {
            outbox.markFencedAndDrop(entry.getIdempotencyKey());
            return DeliveryOutcome.FENCED_DROPPED;
        }
        try {
            if (isEvent) {
                long leaseEpoch = entry.getLeaseEpoch() > 0L ? entry.getLeaseEpoch() : entry.getFencingToken();
                centerClient.reportProgressOrEvidence(nodeId, entry.getIdempotencyKey(), entry.getExecutionId(),
                        leaseEpoch, entry.getSourceEventId(), entry.getEntryKind(), entry.getEventPayload(), protocolVersion);
            } else {
                centerClient.reportOutcome(nodeId, entry.getIdempotencyKey(), entry.getOutcome(), protocolVersion);
            }
            outbox.markDelivered(entry.getIdempotencyKey());
            deliveredOutboxCount.incrementAndGet();
            lastError = null;
            return DeliveryOutcome.DELIVERED;
        } catch (ProtocolVersionUnsupportedException ex) {
            recordProtocolUnsupported(ex);
            return DeliveryOutcome.PROTOCOL_UNSUPPORTED;
        } catch (Exception ex) {
            EdgeFencingConflictSupport.AcceptedSyncingException syncing = EdgeFencingConflictSupport.findAcceptedSyncing(ex);
            if (syncing != null) {
                outbox.markAcceptedSyncing(entry.getIdempotencyKey(), syncing.getAcceptedEventSeq(), clock.getAsLong());
                lastError = null;
                return DeliveryOutcome.ACCEPTED_SYNCING;
            }
            if (isProtocolUnsupportedException(ex)) {
                recordProtocolUnsupported(toProtocolException(ex, protocolVersion));
                return DeliveryOutcome.PROTOCOL_UNSUPPORTED;
            }
            if (isFencedException(ex)) {
                conflictStore.record(EdgeFencingConflictSupport.buildFromOutboxEntry(nodeId, entry, ex, clock.getAsLong()));
                outbox.markFencedAndDrop(entry.getIdempotencyKey());
                fencedCount.incrementAndGet();
                lastError = "Dropped fenced outbox entry " + entry.getIdempotencyKey()
                        + " (" + HarnessLeaseCoordinator.ERROR_EPOCH_FENCED + "); local workspace preserved.";
                return DeliveryOutcome.FENCED_DROPPED;
            }
            String errMsg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            outbox.recordRetryFailure(entry.getIdempotencyKey(), errMsg, clock.getAsLong());
            lastError = "Deferred outcome delivery for " + entry.getExecutionId() + ": " + errMsg;
            return DeliveryOutcome.TRANSIENT_FAILURE;
        }
    }

    private void recordProtocolUnsupported(ProtocolVersionUnsupportedException ex) {
        protocolUnsupported.set(true);
        protocolUpgradeGuidance = ex.getUpgradeGuidance();
        lastError = HarnessControlPlaneProtocol.ERROR_PROTOCOL_VERSION_UNSUPPORTED + ": " + ex.getUpgradeGuidance();
        System.err.println("[ai4j-edge] " + lastError);
    }

    private synchronized ScheduledExecutorService ensureHeartbeatExecutor() {
        if (heartbeatExecutor == null || heartbeatExecutor.isShutdown()) {
            heartbeatExecutor = FleetEdgeCenterClients.newDaemonScheduler("ai4j-fleet-edge-hb-" + nodeId);
        }
        return heartbeatExecutor;
    }

    Map<String, Object> statusSnapshot() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("running", Boolean.valueOf(running.get()));
        m.put("joined", Boolean.valueOf(joined));
        m.put("centerUrl", centerUrl);
        m.put("nodeId", nodeId);
        m.put("displayName", displayName);
        m.put("tags", tags);
        m.put("pollIntervalMs", Long.valueOf(pollIntervalMs));
        m.put("heartbeatIntervalMs", Long.valueOf(heartbeatIntervalMs));
        m.put("protocolVersion", Integer.valueOf(protocolVersion));
        m.put("protocolUnsupported", Boolean.valueOf(protocolUnsupported.get()));
        if (protocolUpgradeGuidance != null) {
            m.put("protocolUpgradeGuidance", protocolUpgradeGuidance);
        }
        m.put("claimedCount", Long.valueOf(claimedCount.get()));
        m.put("completedCount", Long.valueOf(completedCount.get()));
        m.put("failedCount", Long.valueOf(failedCount.get()));
        m.put("fencedCount", Long.valueOf(fencedCount.get()));
        m.put("deliveredOutboxCount", Long.valueOf(deliveredOutboxCount.get()));
        m.put("outboxPendingCount", Integer.valueOf(outbox.size()));
        m.put("acceptedSyncingCount", Integer.valueOf(outbox.acceptedSyncingCount()));
        m.put("pendingConflictCount", Integer.valueOf(conflictStore.pendingCount()));
        m.put("outboxDir", outbox.getOutboxDir().toString());
        m.put("lastPollEpochMs", Long.valueOf(lastPollEpochMs));
        if (lastError != null) {
            m.put("lastError", lastError);
        }
        return m;
    }

    @Override
    public void close() {
        running.set(false);
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        if (heartbeatExecutor != null) {
            heartbeatExecutor.shutdownNow();
        }
        try {
            centerClient.close();
        } catch (Exception ignored) {
        }
        if (ownedHttpClient != null) {
            try {
                ownedHttpClient.dispatcher().executorService().shutdown();
                ownedHttpClient.connectionPool().evictAll();
            } catch (Exception ignored) {
            }
        }
        if (ephemeralStateDir != null) {
            FleetEdgeCenterClients.deleteQuietly(ephemeralStateDir);
        }
    }

    static boolean isFencedException(Throwable ex) { return FleetEdgeCenterClients.isFencedException(ex); }
    static boolean isProtocolUnsupportedException(Throwable ex) { return FleetEdgeCenterClients.isProtocolUnsupportedException(ex); }
    private static ProtocolVersionUnsupportedException toProtocolException(Throwable ex, int clientVersion) { return FleetEdgeCenterClients.toProtocolException(ex, clientVersion); }

    private static CancellableExecutionHandler adaptHandler(final ExecutionHandler legacyHandler) {
        if (legacyHandler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        return new CancellableExecutionHandler() {
            @Override
            public ExecutionOutput execute(ExecutionRecord execution, ExecutionContext context) throws Exception {
                return legacyHandler.execute(execution);
            }
        };
    }

    private enum DeliveryOutcome { DELIVERED, ACCEPTED_SYNCING, FENCED_DROPPED, PROTOCOL_UNSUPPORTED, TRANSIENT_FAILURE }

    private static final class OutboxFlushResult {
        final int deliveredCount;
        final boolean transientFailure;

        OutboxFlushResult(int deliveredCount, boolean transientFailure) {
            this.deliveredCount = deliveredCount;
            this.transientFailure = transientFailure;
        }
    }
}
