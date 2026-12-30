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
 * ({@code /api/harness/edge/*} or legacy {@code /fleet/*}) to local execution with disk-persisted
 * idempotent outbox, periodic lease heartbeat, EPOCH_FENCED stop-loss, and protocol version gate.
 */
final class FleetEdgeWorkerRunner implements AutoCloseable {

    static final long DEFAULT_LEASE_DURATION_MS = 180_000L;
    static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 15_000L;

    interface ClaimGuard {
        /** Returns null when claiming is allowed, or a human-readable blocked reason. */
        String claimBlockedReason();
    }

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
        /** Synchronous lease verification probe (heartbeat) supplied by the claimed runner. */
        interface LeaseVerifier {
            /** Returns the new lease expiry epoch millis, or throws a fencing/transport exception. */
            long verifyLease(ExecutionContext context) throws Exception;
        }

        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean fenced = new AtomicBoolean(false);
        private volatile String cancellationReason;
        private final List<Runnable> cancelCallbacks = new CopyOnWriteArrayList<Runnable>();
        private final java.util.Queue<String> pendingSteers = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        private volatile FleetEdgeControlChannel controlChannel;
        private final EdgeReviewExecutionContext reviewContext;
        private final String executionId;
        final FleetEdgeCheckpointResume checkpoints;
        private volatile String runtimeMode;
        private volatile boolean steerDeliverySupported = true;
        private volatile LeaseVerifier leaseVerifier;
        private volatile EdgeAgentIdentityPackage.AgentPackageLookup agentPackageLookup;
        private volatile long leaseExpiresAtEpochMs;
        private volatile long lastLeaseVerifiedAtEpochMs;

        ExecutionContext() { this(null); }
        ExecutionContext(ExecutionRecord exec) {
            this.reviewContext = EdgeReviewExecutionContext.from(exec);
            this.checkpoints = new FleetEdgeCheckpointResume(exec);
            this.executionId = exec == null ? null : exec.getExecutionId();
        }

        String getExecutionId() { return executionId; }
        void attachControlChannel(FleetEdgeControlChannel channel) { this.controlChannel = channel; }
        FleetEdgeControlChannel getControlChannel() { return controlChannel; }
        void enqueueSteer(String instructions) {
            if (instructions != null && !instructions.trim().isEmpty()) pendingSteers.add(instructions.trim());
        }
        /** Atomically drains all queued steers so concurrent deliveries are never lost. */
        List<String> drainPendingSteers() {
            List<String> drained = new ArrayList<String>();
            for (String next = pendingSteers.poll(); next != null; next = pendingSteers.poll()) drained.add(next);
            return drained;
        }
        int pendingSteerCount() { return pendingSteers.size(); }
        void setRuntimeMode(String mode) { this.runtimeMode = mode; this.steerDeliverySupported = !"acp".equalsIgnoreCase(mode); }
        String getRuntimeMode() { return runtimeMode; }
        boolean isSteerDeliverySupported() { return steerDeliverySupported; }
        void attachLeaseVerifier(LeaseVerifier verifier) { this.leaseVerifier = verifier; }
        LeaseVerifier getLeaseVerifier() { return leaseVerifier; }
        void attachAgentPackageLookup(EdgeAgentIdentityPackage.AgentPackageLookup lookup) { this.agentPackageLookup = lookup; }
        EdgeAgentIdentityPackage.AgentPackageLookup getAgentPackageLookup() { return agentPackageLookup; }
        void recordLeaseHeartbeat(long nowEpochMs, long expiresAtEpochMs) {
            this.lastLeaseVerifiedAtEpochMs = nowEpochMs;
            if (expiresAtEpochMs > 0L) this.leaseExpiresAtEpochMs = expiresAtEpochMs;
        }
        long getLeaseExpiresAtEpochMs() { return leaseExpiresAtEpochMs; }
        long getLastLeaseVerifiedAtEpochMs() { return lastLeaseVerifiedAtEpochMs; }
        Map<String, Object> reportProgress(String kind, String message, Map<String, Object> metadata) {
            FleetEdgeControlChannel ch = controlChannel;
            return ch == null ? Collections.<String, Object>emptyMap() : ch.reportProgress(kind, message, metadata);
        }
        Map<String, Object> reportEvidence(String sourceEventId, Map<String, Object> payload) {
            FleetEdgeControlChannel ch = controlChannel;
            return ch == null ? Collections.<String, Object>emptyMap() : ch.reportEvidence(sourceEventId, payload);
        }
        String raiseEscalation(String question, List<String> options, String recommend, String reason) {
            FleetEdgeControlChannel ch = controlChannel;
            return ch == null ? null : ch.raiseEscalation(question, options, recommend, reason);
        }
        boolean isAuthRevoked() {
            FleetEdgeControlChannel ch = controlChannel;
            return ch != null && ch.isAuthRevoked();
        }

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

        default Map<String, Object> heartbeatWithResponse(String nodeId, String executionId, String leaseId,
                                                          long fencingToken, long leaseDurationMs,
                                                          int protocolVersion) throws Exception {
            heartbeat(nodeId, executionId, leaseId, fencingToken, leaseDurationMs, protocolVersion);
            return Collections.emptyMap();
        }

        default Map<String, Object> pullControl(String nodeId, String executionId, int protocolVersion) throws Exception {
            return Collections.emptyMap();
        }

        default void acknowledgeControl(String nodeId, String directiveId, String kind, String status, String reason,
                                        int step, String executionId, String idempotencyKey,
                                        int protocolVersion) throws Exception {
        }

        default Map<String, Object> reportRuntime(String nodeId, String idempotencyKey, String executionId,
                                                  long leaseEpoch, String leaseId, String kind, String message,
                                                  Map<String, Object> metadata, int protocolVersion) throws Exception {
            return Collections.emptyMap();
        }

        default String raiseEscalation(String nodeId, String idempotencyKey, Map<String, Object> payload,
                                       int protocolVersion) throws Exception {
            return null;
        }

        /**
         * Optional Hub agent identity package lookup ({@code agent.json}) for an agentId. Returns
         * null when the Hub does not expose agent packages (404/405/unsupported).
         */
        default Map<String, Object> getAgentPackage(String nodeId, String agentId, int protocolVersion)
                throws Exception {
            return null;
        }

        default void reportProgressOrEvidence(String nodeId, String idempotencyKey, String executionId,
                                              long leaseEpoch, String sourceEventId, String entryKind,
                                              Map<String, Object> eventPayload, int protocolVersion) throws Exception {
            Map<String, Object> payload = eventPayload == null ? new LinkedHashMap<String, Object>()
                    : new LinkedHashMap<String, Object>(eventPayload);
            String message = payload.get("message") != null ? String.valueOf(payload.get("message"))
                    : (payload.get("summary") != null ? String.valueOf(payload.get("summary")) : entryKind);
            reportRuntime(nodeId, idempotencyKey, executionId, leaseEpoch, null,
                    entryKind, message, payload, protocolVersion);
        }

        @Override
        void close();
    }

    final String centerUrl;
    final String nodeId;
    final String displayName;
    final List<String> tags;
    final long pollIntervalMs;
    final long leaseDurationMs;
    final long heartbeatIntervalMs;
    final int protocolVersion;
    final EdgeCenterClient centerClient;
    final CancellableExecutionHandler handler;
    final OkHttpClient ownedHttpClient;
    final EdgeOutcomeOutbox outbox;
    final EdgeFencingConflictSupport.ConflictStore conflictStore;
    final Path ephemeralStateDir;
    final LongSupplier clock;
    private final FleetEdgeOutboxDelivery outboxDelivery = new FleetEdgeOutboxDelivery(this);

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean halted = new AtomicBoolean(false);
    private volatile String haltedReason = null;
    private volatile ClaimGuard claimGuard = null;
    void setClaimGuard(ClaimGuard guard) { this.claimGuard = guard; }
    boolean isHalted() { return halted.get(); }
    String getHaltedReason() { return haltedReason; }
    void halt(String reason) {
        halted.set(true);
        haltedReason = reason;
        running.set(false);
    }
    private final AtomicBoolean polling = new AtomicBoolean(false);
    final AtomicBoolean protocolUnsupported = new AtomicBoolean(false);
    final AtomicLong claimedCount = new AtomicLong(0L);
    final AtomicLong completedCount = new AtomicLong(0L);
    final AtomicLong failedCount = new AtomicLong(0L);
    final AtomicLong fencedCount = new AtomicLong(0L);
    final AtomicLong deliveredOutboxCount = new AtomicLong(0L);
    private volatile long lastPollEpochMs = 0L;
    volatile String lastError = null;
    volatile String lastExecutionError = null;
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
        return outboxDelivery.flush().deliveredCount;
    }

    /** Executes one outbox-flush + join + claim + heartbeat-monitored execution cycle. Safe for direct tests. */
    int pollOnce() {
        if (protocolUnsupported.get() || halted.get()) {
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
            FleetEdgeOutboxDelivery.OutboxFlushResult flushResult = outboxDelivery.flush();
            if (protocolUnsupported.get() || halted.get() || flushResult.transientFailure) {
                return 0;
            }
            ClaimGuard guard = claimGuard;
            if (guard != null) {
                String blocked = guard.claimBlockedReason();
                if (blocked != null && !blocked.trim().isEmpty()) {
                    lastError = blocked;
                    return 0;
                }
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
            if (FleetEdgeAuthSupport.isRevocationFailure(ex)) {
                String reason = "AUTH_REVOKED: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                halt(reason);
                lastError = reason;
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
            } else if (FleetEdgeAuthSupport.isRevocationFailure(ex)) {
                lastError = "Edge join revoked: " + ex.getMessage();
                halt(lastError);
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
        final FleetEdgeControlChannel controlChannel = new FleetEdgeControlChannel(
                centerClient, nodeId, protocolVersion, exec, context, clock);
        context.attachControlChannel(controlChannel);
        context.attachAgentPackageLookup(new EdgeAgentIdentityPackage.AgentPackageLookup() {
            @Override
            public Map<String, Object> lookup(String agentId) {
                if (centerClient instanceof FleetEdgeCenterClients.HttpControlPlaneEdgeClient) {
                    Map<String, Object> embedded = ((FleetEdgeCenterClients.HttpControlPlaneEdgeClient) centerClient)
                            .getClaimEmbeddedAgentPackage(exec.getExecutionId());
                    if (embedded != null && !embedded.isEmpty()) return embedded;
                }
                try { return centerClient.getAgentPackage(nodeId, agentId, protocolVersion); }
                catch (Exception ignored) { return null; }
            }
        });
        final long claimNow = clock.getAsLong();
        if (exec.getLeaseId() != null && !exec.getLeaseId().trim().isEmpty()) {
            context.recordLeaseHeartbeat(claimNow, claimNow + leaseDurationMs);
            context.attachLeaseVerifier(new ExecutionContext.LeaseVerifier() {
                @Override
                public long verifyLease(ExecutionContext ctx) throws Exception {
                    Map<String, Object> hb = centerClient.heartbeatWithResponse(
                            nodeId, exec.getExecutionId(), exec.getLeaseId(),
                            exec.getFencingToken(), leaseDurationMs, protocolVersion);
                    long now = clock.getAsLong();
                    long expiry = now + leaseDurationMs;
                    ctx.recordLeaseHeartbeat(now, expiry);
                    FleetEdgeControlChannel ch = ctx.getControlChannel();
                    if (ch != null && hb != null && !hb.isEmpty()) {
                        ch.processHeartbeatResponse(hb);
                    }
                    return expiry;
                }
            });
        }
        final Thread executionThread = Thread.currentThread();
        final AtomicReference<ScheduledFuture<?>> heartbeatRef = new AtomicReference<ScheduledFuture<?>>();
        ScheduledFuture<?> heartbeatFuture = startExecutionHeartbeat(exec, context, executionThread, heartbeatRef);
        heartbeatRef.set(heartbeatFuture);

        HarnessExecutionOutcome outcome = null;
        boolean executionSucceeded = false;
        try {
            ExecutionOutput output = handler.execute(exec, context);
            if (context.isAuthRevoked()) {
                handleRevokedStopLoss(exec, controlChannel);
                return;
            }
            if (context.isFenced()) {
                handleFencedStopLoss(exec, context.getCancellationReason());
                return;
            }
            outcome = FleetEdgeOutcomeGuard.guardOutcome(
                    FleetEdgeCenterClients.buildSuccessOutcome(nodeId, exec, output));
            executionSucceeded = true;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                // Clear interrupt flag after fencing stop-loss or cancellation.
                Thread.interrupted();
            }
            if (context.isAuthRevoked()) {
                handleRevokedStopLoss(exec, controlChannel);
                return;
            }
            if (context.isFenced()) {
                handleFencedStopLoss(exec, context.getCancellationReason());
                return;
            }
            outcome = FleetEdgeOutcomeGuard.guardOutcome(
                    FleetEdgeCenterClients.buildFailureOutcome(nodeId, exec, ex));
            lastExecutionError = exec.getExecutionId() + ": "
                    + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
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
        FleetEdgeOutboxDelivery.DeliveryOutcome delivery = outboxDelivery.deliver(entry);
        if (delivery == FleetEdgeOutboxDelivery.DeliveryOutcome.DELIVERED) {
            if (executionSucceeded) {
                completedCount.incrementAndGet();
            } else {
                failedCount.incrementAndGet();
            }
        } else if (delivery == FleetEdgeOutboxDelivery.DeliveryOutcome.TRANSIENT_FAILURE && !executionSucceeded) {
            failedCount.incrementAndGet();
        }
    }

    private ScheduledFuture<?> startExecutionHeartbeat(final ExecutionRecord exec,
                                                       final ExecutionContext context,
                                                       final Thread executionThread,
                                                       final AtomicReference<ScheduledFuture<?>> selfRef) {
        return FleetEdgeHeartbeatSupport.start(this, exec, context, executionThread, selfRef);
    }

    private void handleFencedStopLoss(ExecutionRecord exec, String reason) {
        fencedCount.incrementAndGet();
        outbox.dropByExecution(exec.getExecutionId(), exec.getFencingToken());
        conflictStore.record(EdgeFencingConflictSupport.buildFromExecution(nodeId, exec, reason, clock.getAsLong()));
        lastError = "Execution " + exec.getExecutionId() + " fenced ("
                + (reason == null ? HarnessLeaseCoordinator.ERROR_EPOCH_FENCED : reason)
                + "); cancelled gracefully and preserved local workspace.";
    }

    private void handleRevokedStopLoss(ExecutionRecord exec, FleetEdgeControlChannel channel) {
        String reason = channel == null || channel.getAuthRevokedReason() == null ? "AUTH_REVOKED" : channel.getAuthRevokedReason();
        halt("AUTH_REVOKED: " + reason);
        conflictStore.record(EdgeFencingConflictSupport.buildFromExecution(nodeId, exec, reason, clock.getAsLong()));
        lastError = "Execution " + exec.getExecutionId() + " stopped immediately (" + reason + "); credentials revoked and local workspace preserved.";
    }

    void recordProtocolUnsupported(ProtocolVersionUnsupportedException ex) {
        protocolUnsupported.set(true);
        protocolUpgradeGuidance = ex.getUpgradeGuidance();
        lastError = HarnessControlPlaneProtocol.ERROR_PROTOCOL_VERSION_UNSUPPORTED + ": " + ex.getUpgradeGuidance();
        System.err.println("[ai4j-edge] " + lastError);
    }

    synchronized ScheduledExecutorService ensureHeartbeatExecutor() {
        if (heartbeatExecutor == null || heartbeatExecutor.isShutdown()) heartbeatExecutor = FleetEdgeCenterClients.newDaemonScheduler("ai4j-fleet-edge-hb-" + nodeId);
        return heartbeatExecutor;
    }

    Map<String, Object> statusSnapshot() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("running", Boolean.valueOf(running.get())); m.put("joined", Boolean.valueOf(joined));
        m.put("centerUrl", centerUrl); m.put("nodeId", nodeId); m.put("displayName", displayName); m.put("tags", tags);
        m.put("pollIntervalMs", Long.valueOf(pollIntervalMs)); m.put("heartbeatIntervalMs", Long.valueOf(heartbeatIntervalMs));
        m.put("protocolVersion", Integer.valueOf(protocolVersion)); m.put("protocolUnsupported", Boolean.valueOf(protocolUnsupported.get()));
        if (protocolUpgradeGuidance != null) m.put("protocolUpgradeGuidance", protocolUpgradeGuidance);
        m.put("claimedCount", Long.valueOf(claimedCount.get())); m.put("completedCount", Long.valueOf(completedCount.get()));
        m.put("failedCount", Long.valueOf(failedCount.get())); m.put("fencedCount", Long.valueOf(fencedCount.get()));
        m.put("deliveredOutboxCount", Long.valueOf(deliveredOutboxCount.get()));
        m.put("outboxPendingCount", Integer.valueOf(outbox.size())); m.put("acceptedSyncingCount", Integer.valueOf(outbox.acceptedSyncingCount()));
        m.put("pendingConflictCount", Integer.valueOf(conflictStore.pendingCount()));
        m.put("outboxDir", outbox.getOutboxDir().toString()); m.put("lastPollEpochMs", Long.valueOf(lastPollEpochMs));
        if (lastError != null) m.put("lastError", lastError);
        if (lastExecutionError != null) m.put("lastExecutionError", lastExecutionError);
        return m;
    }

    @Override
    public void close() {
        running.set(false);
        if (scheduler != null) scheduler.shutdownNow();
        if (heartbeatExecutor != null) heartbeatExecutor.shutdownNow();
        try { centerClient.close(); } catch (Exception ignored) { }
        if (ownedHttpClient != null) {
            try { ownedHttpClient.dispatcher().executorService().shutdown(); ownedHttpClient.connectionPool().evictAll(); }
            catch (Exception ignored) { }
        }
        if (ephemeralStateDir != null) FleetEdgeCenterClients.deleteQuietly(ephemeralStateDir);
    }

    static boolean isFencedException(Throwable ex) { return FleetEdgeCenterClients.isFencedException(ex); }
    static boolean isProtocolUnsupportedException(Throwable ex) { return FleetEdgeCenterClients.isProtocolUnsupportedException(ex); }
    static ProtocolVersionUnsupportedException toProtocolException(Throwable ex, int clientVersion) { return FleetEdgeCenterClients.toProtocolException(ex, clientVersion); }

    private static CancellableExecutionHandler adaptHandler(final ExecutionHandler legacyHandler) {
        if (legacyHandler == null) throw new IllegalArgumentException("handler must not be null");
        return new CancellableExecutionHandler() {
            @Override public ExecutionOutput execute(ExecutionRecord execution, ExecutionContext context) throws Exception { return legacyHandler.execute(execution); }
        };
    }
}
