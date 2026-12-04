package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessSliceUsage;
import io.github.lnyocly.ai4j.harness.fleet.ClaimPullRequest;
import io.github.lnyocly.ai4j.harness.fleet.ClaimPullResponse;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinResponse;
import io.github.lnyocly.ai4j.harness.fleet.ExecutionOutcomeRequest;
import io.github.lnyocly.ai4j.harness.fleet.FleetEdgeMirror;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;
import io.github.lnyocly.ai4j.harness.fleet.FleetTransport;
import io.github.lnyocly.ai4j.harness.fleet.HttpFleetTransport;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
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

        boolean isCancelled() {
            return cancelled.get();
        }

        boolean isFenced() {
            return fenced.get();
        }

        String getCancellationReason() {
            return cancellationReason;
        }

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
                // Best-effort cancellation callback.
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

        int getClientProtocolVersion() {
            return clientProtocolVersion;
        }

        int getMinSupportedProtocolVersion() {
            return minSupportedProtocolVersion;
        }

        String getUpgradeGuidance() {
            return upgradeGuidance;
        }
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
        this.centerUrl = trimTrailingSlash(centerUrl);
        this.nodeId = (nodeId == null || nodeId.trim().isEmpty()) ? defaultNodeId() : nodeId.trim();
        this.displayName = (displayName == null || displayName.trim().isEmpty()) ? this.nodeId : displayName.trim();
        this.tags = tags == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<String>(tags));
        this.pollIntervalMs = Math.max(500L, pollIntervalMs);
        this.leaseDurationMs = DEFAULT_LEASE_DURATION_MS;
        this.heartbeatIntervalMs = DEFAULT_HEARTBEAT_INTERVAL_MS;
        this.protocolVersion = HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION;
        this.handler = adaptHandler(handler);
        this.ownedHttpClient = buildHttpClient(centerToken, this.protocolVersion);
        FleetTransport legacyTransport = new HttpFleetTransport(this.centerUrl, this.ownedHttpClient);
        this.centerClient = new LegacyFleetTransportEdgeClient(this.nodeId, this.displayName, this.tags, legacyTransport);
        this.ephemeralStateDir = null;
        this.outbox = new EdgeOutcomeOutbox(defaultStateDir(this.nodeId));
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
        this.nodeId = (nodeId == null || nodeId.trim().isEmpty()) ? defaultNodeId() : nodeId.trim();
        this.displayName = this.nodeId;
        this.tags = tags == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<String>(tags));
        this.pollIntervalMs = Math.max(100L, pollIntervalMs);
        this.leaseDurationMs = DEFAULT_LEASE_DURATION_MS;
        this.heartbeatIntervalMs = DEFAULT_HEARTBEAT_INTERVAL_MS;
        this.protocolVersion = HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION;
        this.ownedHttpClient = null;
        this.centerClient = new LegacyFleetTransportEdgeClient(this.nodeId, this.displayName, this.tags, transport);
        this.handler = adaptHandler(handler);
        this.ephemeralStateDir = createEphemeralStateDir();
        this.outbox = new EdgeOutcomeOutbox(this.ephemeralStateDir);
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
        this.centerUrl = trimTrailingSlash(centerUrl);
        this.nodeId = (nodeId == null || nodeId.trim().isEmpty()) ? defaultNodeId() : nodeId.trim();
        this.displayName = (displayName == null || displayName.trim().isEmpty()) ? this.nodeId : displayName.trim();
        this.tags = tags == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<String>(tags));
        this.pollIntervalMs = Math.max(20L, pollIntervalMs);
        this.leaseDurationMs = Math.max(500L, leaseDurationMs);
        this.heartbeatIntervalMs = Math.max(20L, heartbeatIntervalMs);
        this.protocolVersion = protocolVersion;
        this.ownedHttpClient = null;
        this.centerClient = centerClient;
        this.handler = handler;
        if (stateDir != null) {
            this.ephemeralStateDir = null;
            this.outbox = new EdgeOutcomeOutbox(stateDir, outboxInitialBackoffMs, outboxMaxBackoffMs);
        } else {
            this.ephemeralStateDir = null;
            this.outbox = new EdgeOutcomeOutbox(defaultStateDir(this.nodeId), outboxInitialBackoffMs, outboxMaxBackoffMs);
        }
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    /**
     * Factory wiring {@link HttpControlPlaneEdgeClient} against the Spring Boot center REST API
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
        HttpControlPlaneEdgeClient httpClient = new HttpControlPlaneEdgeClient(
                centerUrl, basePath, tenantId, nodeId, credentialToken, protocolVersion);
        return new FleetEdgeWorkerRunner(
                centerUrl,
                nodeId,
                nodeId,
                tags,
                pollIntervalMs,
                leaseDurationMs,
                heartbeatIntervalMs,
                protocolVersion,
                stateDir,
                EdgeOutcomeOutbox.DEFAULT_INITIAL_BACKOFF_MS,
                EdgeOutcomeOutbox.DEFAULT_MAX_BACKOFF_MS,
                httpClient,
                handler,
                System::currentTimeMillis);
    }

    EdgeOutcomeOutbox getOutbox() {
        return outbox;
    }

    boolean isProtocolUnsupported() {
        return protocolUnsupported.get();
    }

    String getProtocolUpgradeGuidance() {
        return protocolUpgradeGuidance;
    }

    void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        ensureHeartbeatExecutor();
        if (!protocolUnsupported.get()) {
            tryJoinIfNeeded();
        }
        this.scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ai4j-fleet-edge-" + nodeId);
                t.setDaemon(true);
                return t;
            }
        });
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
        List<EdgeOutcomeOutbox.OutboxEntry> due = outbox.listDue(clock.getAsLong());
        int delivered = 0;
        for (EdgeOutcomeOutbox.OutboxEntry entry : due) {
            if (protocolUnsupported.get()) {
                return new OutboxFlushResult(delivered, false);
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
        final ExecutionContext context = new ExecutionContext();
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
            Map<String, Object> stateMap = new LinkedHashMap<String, Object>();
            stateMap.put("executedOnNodeId", nodeId);
            if (output != null && output.metadata != null) {
                stateMap.putAll(output.metadata);
            }
            outcome = HarnessExecutionOutcome.builder()
                    .executionId(exec.getExecutionId())
                    .leaseId(exec.getLeaseId())
                    .fencingToken(exec.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText(output == null ? "(completed)" : output.outputText)
                    .checkpointSummary(output == null ? "Completed on edge " + nodeId : output.checkpointSummary)
                    .checkpointState(stateMap)
                    .sliceUsage(output == null ? null : output.sliceUsage)
                    .build();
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
            String errMsg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            outcome = HarnessExecutionOutcome.builder()
                    .executionId(exec.getExecutionId())
                    .leaseId(exec.getLeaseId())
                    .fencingToken(exec.getFencingToken())
                    .status(ExecutionStatus.FAILED)
                    .error(errMsg)
                    .checkpointSummary("Failed on edge " + nodeId + ": " + errMsg)
                    .build();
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
        lastError = "Execution " + exec.getExecutionId() + " fenced ("
                + (reason == null ? HarnessLeaseCoordinator.ERROR_EPOCH_FENCED : reason)
                + "); cancelled gracefully and preserved local workspace.";
    }

    private DeliveryOutcome deliverOutboxEntry(EdgeOutcomeOutbox.OutboxEntry entry) {
        if (entry == null || entry.getOutcome() == null) {
            return DeliveryOutcome.FENCED_DROPPED;
        }
        try {
            centerClient.reportOutcome(nodeId, entry.getIdempotencyKey(), entry.getOutcome(), protocolVersion);
            outbox.markDelivered(entry.getIdempotencyKey());
            deliveredOutboxCount.incrementAndGet();
            lastError = null;
            return DeliveryOutcome.DELIVERED;
        } catch (ProtocolVersionUnsupportedException ex) {
            recordProtocolUnsupported(ex);
            return DeliveryOutcome.PROTOCOL_UNSUPPORTED;
        } catch (Exception ex) {
            if (isProtocolUnsupportedException(ex)) {
                recordProtocolUnsupported(toProtocolException(ex, protocolVersion));
                return DeliveryOutcome.PROTOCOL_UNSUPPORTED;
            }
            if (isFencedException(ex)) {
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
            heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "ai4j-fleet-edge-hb-" + nodeId);
                    t.setDaemon(true);
                    return t;
                }
            });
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
            deleteQuietly(ephemeralStateDir);
        }
    }

    static boolean isFencedException(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof HarnessConflictException) {
                HarnessConflictException hce = (HarnessConflictException) cursor;
                if (HarnessLeaseCoordinator.ERROR_EPOCH_FENCED.equalsIgnoreCase(hce.getErrorCode())
                        || "LEASE_CONFLICT".equalsIgnoreCase(hce.getErrorCode())) {
                    return true;
                }
            }
            String msg = cursor.getMessage();
            if (msg != null) {
                String upper = msg.toUpperCase(Locale.ROOT);
                if (upper.contains(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED)
                        || upper.contains("FENCING TOKEN")
                        || upper.contains("HTTP 409")) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    static boolean isProtocolUnsupportedException(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof ProtocolVersionUnsupportedException) {
                return true;
            }
            String msg = cursor.getMessage();
            if (msg != null) {
                String upper = msg.toUpperCase(Locale.ROOT);
                if (upper.contains(HarnessControlPlaneProtocol.ERROR_PROTOCOL_VERSION_UNSUPPORTED)
                        || upper.contains("HTTP 426")) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static ProtocolVersionUnsupportedException toProtocolException(Throwable ex, int clientVersion) {
        if (ex instanceof ProtocolVersionUnsupportedException) {
            return (ProtocolVersionUnsupportedException) ex;
        }
        String msg = ex == null ? null : ex.getMessage();
        return new ProtocolVersionUnsupportedException(
                clientVersion,
                HarnessControlPlaneProtocol.DEFAULT_MIN_EDGE_PROTOCOL_VERSION,
                msg != null && !msg.trim().isEmpty()
                        ? msg
                        : HarnessControlPlaneProtocol.upgradeGuidance(
                                clientVersion, HarnessControlPlaneProtocol.DEFAULT_MIN_EDGE_PROTOCOL_VERSION));
    }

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

    private static OkHttpClient buildHttpClient(final String bearerToken, final int protocolVersion) {
        OkHttpClient.Builder b = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS);
        final String versionStr = String.valueOf(protocolVersion);
        final String authHeader = (bearerToken != null && !bearerToken.trim().isEmpty())
                ? "Bearer " + bearerToken.trim() : null;
        b.addInterceptor(new Interceptor() {
            @Override
            public Response intercept(Chain chain) throws IOException {
                Request.Builder next = chain.request().newBuilder()
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, versionStr);
                if (authHeader != null) {
                    next.header("Authorization", authHeader);
                }
                return chain.proceed(next.build());
            }
        });
        return b.build();
    }

    private static Path defaultStateDir(String nodeId) {
        String userHome = System.getProperty("user.home", ".");
        String safeNode = (nodeId == null || nodeId.trim().isEmpty())
                ? "edge-node"
                : nodeId.trim().replaceAll("[^a-zA-Z0-9._-]+", "_");
        return Paths.get(userHome, ".ai4j", "edge-state", safeNode).toAbsolutePath().normalize();
    }

    private static Path createEphemeralStateDir() {
        try {
            return Files.createTempDirectory("ai4j-edge-outbox-");
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to create temporary edge outbox directory", ex);
        }
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try {
            if (Files.isDirectory(dir)) {
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                    for (Path child : stream) {
                        deleteQuietly(child);
                    }
                }
            }
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
            // Best-effort cleanup of ephemeral test outbox directory.
        }
    }

    private static String trimTrailingSlash(String url) {
        if (url == null) {
            return "";
        }
        String t = url.trim();
        while (t.endsWith("/")) {
            t = t.substring(0, t.length() - 1);
        }
        return t;
    }

    private static String defaultNodeId() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            if (host != null && !host.trim().isEmpty()) {
                return "edge-" + host.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-");
            }
        } catch (Exception ignored) {
        }
        return "edge-node";
    }

    private enum DeliveryOutcome {
        DELIVERED,
        FENCED_DROPPED,
        PROTOCOL_UNSUPPORTED,
        TRANSIENT_FAILURE
    }

    private static final class OutboxFlushResult {
        final int deliveredCount;
        final boolean transientFailure;

        OutboxFlushResult(int deliveredCount, boolean transientFailure) {
            this.deliveredCount = deliveredCount;
            this.transientFailure = transientFailure;
        }
    }

    /**
     * Backward-compatible adapter wrapping legacy {@link FleetTransport} and {@link FleetEdgeMirror}.
     */
    private static final class LegacyFleetTransportEdgeClient implements EdgeCenterClient {
        private final String nodeId;
        private final String displayName;
        private final List<String> tags;
        private final FleetTransport transport;
        private final FleetEdgeMirror mirror;

        LegacyFleetTransportEdgeClient(String nodeId,
                                       String displayName,
                                       List<String> tags,
                                       FleetTransport transport) {
            this.nodeId = nodeId;
            this.displayName = displayName;
            this.tags = tags;
            this.transport = transport;
            this.mirror = new FleetEdgeMirror(nodeId, transport);
        }

        @Override
        public boolean ensureReady() {
            if (mirror.getCredentialToken() != null) {
                return true;
            }
            EdgeJoinResponse resp = mirror.join(EdgeJoinRequest.builder()
                    .nodeId(nodeId)
                    .topology(FleetTopology.FLEET_EDGE)
                    .displayName(displayName)
                    .maxConcurrentExecutions(2)
                    .tags(tags)
                    .build());
            return resp != null && resp.getCredentialToken() != null;
        }

        @Override
        public List<ExecutionRecord> claimExecutions(String nodeId,
                                                     String workerId,
                                                     List<String> tags,
                                                     int maxCount,
                                                     long leaseDurationMs,
                                                     int protocolVersion) {
            ClaimPullResponse pulled = transport.pullClaimableExecutions(ClaimPullRequest.builder()
                    .nodeId(nodeId)
                    .credentialToken(mirror.getCredentialToken())
                    .workerId(workerId)
                    .maxCount(maxCount)
                    .leaseDurationMillis(leaseDurationMs)
                    .claimImmediately(true)
                    .tags(tags)
                    .build());
            if (pulled == null || pulled.getExecutions() == null) {
                return Collections.emptyList();
            }
            return pulled.getExecutions();
        }

        @Override
        public void heartbeat(String nodeId,
                              String executionId,
                              String leaseId,
                              long fencingToken,
                              long leaseDurationMs,
                              int protocolVersion) {
            // Legacy FleetTransport has no per-execution lease heartbeat endpoint; keep no-op.
        }

        @Override
        public void reportOutcome(String nodeId,
                                  String idempotencyKey,
                                  HarnessExecutionOutcome outcome,
                                  int protocolVersion) {
            transport.persistOutcome(ExecutionOutcomeRequest.builder()
                    .nodeId(nodeId)
                    .credentialToken(mirror.getCredentialToken())
                    .outcome(outcome)
                    .build());
        }

        @Override
        public void close() {
            transport.close();
        }
    }

    /**
     * Production HTTP client speaking directly to the Center Control Plane REST endpoints:
     * {@code POST ${apiBase}/edge/claim}, {@code POST ${apiBase}/edge/heartbeat}, and
     * {@code POST ${apiBase}/edge/outcome}, enforcing {@code X-Ai4j-Protocol-Version},
     * {@code Idempotency-Key}, {@code 409 EPOCH_FENCED}, and {@code 426 PROTOCOL_VERSION_UNSUPPORTED}.
     */
    static final class HttpControlPlaneEdgeClient implements EdgeCenterClient {
        private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

        private final String apiBaseUrl;
        private final String tenantId;
        private final String nodeId;
        private final String credentialToken;
        private final OkHttpClient httpClient;
        private final boolean ownsClient;

        HttpControlPlaneEdgeClient(String centerUrl,
                                   String basePath,
                                   String tenantId,
                                   String nodeId,
                                   String credentialToken,
                                   int protocolVersion) {
            this(centerUrl, basePath, tenantId, nodeId, credentialToken,
                    buildHttpClient(credentialToken, protocolVersion), true);
        }

        HttpControlPlaneEdgeClient(String centerUrl,
                                   String basePath,
                                   String tenantId,
                                   String nodeId,
                                   String credentialToken,
                                   OkHttpClient httpClient,
                                   boolean ownsClient) {
            String trimmedUrl = trimTrailingSlash(centerUrl);
            String normBase = normalizeBasePath(basePath);
            this.apiBaseUrl = trimmedUrl.endsWith(normBase) ? trimmedUrl : trimmedUrl + normBase;
            this.tenantId = tenantId == null || tenantId.trim().isEmpty() ? null : tenantId.trim();
            this.nodeId = nodeId;
            this.credentialToken = credentialToken;
            this.httpClient = httpClient;
            this.ownsClient = ownsClient;
        }

        @Override
        public boolean ensureReady() {
            return true;
        }

        @Override
        public List<ExecutionRecord> claimExecutions(String nodeId,
                                                     String workerId,
                                                     List<String> tags,
                                                     int maxCount,
                                                     long leaseDurationMs,
                                                     int protocolVersion) throws Exception {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("nodeId", nodeId);
            body.put("workerId", workerId);
            body.put("leaseDurationMillis", Long.valueOf(leaseDurationMs));
            body.put("maxCount", Integer.valueOf(Math.max(1, maxCount)));
            if (tags != null && !tags.isEmpty()) {
                body.put("tags", tags);
            }
            JsonNode response = postJson("/edge/claim", body, null, protocolVersion);
            if (response == null) {
                return Collections.emptyList();
            }
            List<ExecutionRecord> out = new ArrayList<ExecutionRecord>();
            if (response.has("execution") && !response.get("execution").isNull()) {
                ExecutionRecord rec = HarnessJson.fromJson(response.get("execution").toString(), ExecutionRecord.class);
                if (rec != null) {
                    out.add(rec);
                }
            } else if (response.has("executions") && response.get("executions").isArray()) {
                for (JsonNode item : response.get("executions")) {
                    ExecutionRecord rec = HarnessJson.fromJson(item.toString(), ExecutionRecord.class);
                    if (rec != null) {
                        out.add(rec);
                    }
                }
            }
            return out;
        }

        @Override
        public void heartbeat(String nodeId,
                              String executionId,
                              String leaseId,
                              long fencingToken,
                              long leaseDurationMs,
                              int protocolVersion) throws Exception {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("nodeId", nodeId);
            body.put("executionId", executionId);
            body.put("leaseId", leaseId);
            body.put("fencingToken", Long.valueOf(fencingToken));
            body.put("leaseDurationMillis", Long.valueOf(leaseDurationMs));
            postJson("/edge/heartbeat", body, null, protocolVersion);
        }

        @Override
        public void reportOutcome(String nodeId,
                                  String idempotencyKey,
                                  HarnessExecutionOutcome outcome,
                                  int protocolVersion) throws Exception {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("idempotencyKey", idempotencyKey);
            body.put("nodeId", nodeId);
            body.put("outcome", outcome);
            postJson("/edge/outcome", body, idempotencyKey, protocolVersion);
        }

        private JsonNode postJson(String suffix,
                                  Map<String, Object> payload,
                                  String idempotencyKey,
                                  int protocolVersion) throws IOException {
            String json = HarnessJson.toJson(payload);
            Request.Builder req = new Request.Builder()
                    .url(apiBaseUrl + suffix)
                    .post(RequestBody.create(JSON, json))
                    .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, String.valueOf(protocolVersion));
            if (credentialToken != null && !credentialToken.trim().isEmpty()) {
                req.header("Authorization", "Bearer " + credentialToken.trim());
                req.header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, credentialToken.trim());
            }
            if (nodeId != null && !nodeId.trim().isEmpty()) {
                req.header(HarnessControlPlaneProtocol.HEADER_NODE_ID, nodeId.trim());
            }
            if (tenantId != null) {
                req.header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, tenantId);
            }
            if (idempotencyKey != null && !idempotencyKey.trim().isEmpty()) {
                req.header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, idempotencyKey.trim());
            }
            try (Response resp = httpClient.newCall(req.build()).execute()) {
                ResponseBody respBody = resp.body();
                String raw = respBody == null ? "" : respBody.string();
                JsonNode parsed = tryParseJson(raw);
                int status = resp.code();
                if (status == 426) {
                    int minSupported = HarnessControlPlaneProtocol.DEFAULT_MIN_EDGE_PROTOCOL_VERSION;
                    if (parsed != null && parsed.has("minEdgeProtocolVersion")) {
                        minSupported = parsed.get("minEdgeProtocolVersion").asInt(minSupported);
                    } else if (parsed != null && parsed.has("minSupportedProtocolVersion")) {
                        minSupported = parsed.get("minSupportedProtocolVersion").asInt(minSupported);
                    }
                    String guidance = parsed != null && parsed.has("upgradeGuidance")
                            ? parsed.get("upgradeGuidance").asText()
                            : HarnessControlPlaneProtocol.upgradeGuidance(protocolVersion, minSupported);
                    throw new ProtocolVersionUnsupportedException(protocolVersion, minSupported, guidance);
                }
                if (status == 409) {
                    String errCode = parsed != null && parsed.has("errorCode")
                            ? parsed.get("errorCode").asText(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED)
                            : HarnessLeaseCoordinator.ERROR_EPOCH_FENCED;
                    String msg = parsed != null && parsed.has("message")
                            ? parsed.get("message").asText("HTTP 409 " + errCode)
                            : "HTTP 409 " + errCode;
                    throw new HarnessConflictException(errCode, msg);
                }
                if (status < 200 || status >= 300) {
                    String msg = parsed != null && parsed.has("message")
                            ? parsed.get("message").asText()
                            : raw;
                    throw new IOException("Center HTTP " + status + " on " + suffix + ": " + msg);
                }
                return parsed;
            }
        }

        private static JsonNode tryParseJson(String raw) {
            return CliJson.parseObjectOrNull(raw);
        }

        private static String normalizeBasePath(String basePath) {
            if (basePath == null || basePath.trim().isEmpty()) {
                return "/api/harness";
            }
            String p = basePath.trim();
            if (!p.startsWith("/")) {
                p = "/" + p;
            }
            while (p.endsWith("/") && p.length() > 1) {
                p = p.substring(0, p.length() - 1);
            }
            return p;
        }

        @Override
        public void close() {
            if (ownsClient && httpClient != null) {
                try {
                    httpClient.dispatcher().executorService().shutdown();
                    httpClient.connectionPool().evictAll();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
