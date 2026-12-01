package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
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
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Real Fleet Edge Worker daemon runner bridging a remote {@code FLEET_CENTER}
 * ({@code /fleet/*}) to local CodingAgent execution:
 * {@code join -> pullClaimableExecutions -> local execution (with optional worktree) -> persistOutcome}.
 */
final class FleetEdgeWorkerRunner implements AutoCloseable {

    interface ExecutionHandler {
        ExecutionOutput execute(ExecutionRecord execution) throws Exception;
    }

    static final class ExecutionOutput {
        final String outputText;
        final String checkpointSummary;
        final Map<String, Object> metadata;

        ExecutionOutput(String outputText, String checkpointSummary, Map<String, Object> metadata) {
            this.outputText = outputText;
            this.checkpointSummary = checkpointSummary;
            this.metadata = metadata == null ? Collections.<String, Object>emptyMap() : metadata;
        }
    }

    private final String centerUrl;
    private final String nodeId;
    private final String displayName;
    private final List<String> tags;
    private final long pollIntervalMs;
    private final FleetTransport transport;
    private final FleetEdgeMirror mirror;
    private final ExecutionHandler handler;
    private final OkHttpClient ownedHttpClient;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean polling = new AtomicBoolean(false);
    private final AtomicLong claimedCount = new AtomicLong(0L);
    private final AtomicLong completedCount = new AtomicLong(0L);
    private final AtomicLong failedCount = new AtomicLong(0L);
    private volatile long lastPollEpochMs = 0L;
    private volatile String lastError = null;
    private volatile boolean joined = false;
    private ScheduledExecutorService scheduler;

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
        this.tags = tags == null ? Collections.<String>emptyList() : new ArrayList<String>(tags);
        this.pollIntervalMs = Math.max(500L, pollIntervalMs);
        this.handler = handler;
        this.ownedHttpClient = buildHttpClient(centerToken);
        this.transport = new HttpFleetTransport(this.centerUrl, this.ownedHttpClient);
        this.mirror = new FleetEdgeMirror(this.nodeId, this.transport);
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
        this.tags = tags == null ? Collections.<String>emptyList() : new ArrayList<String>(tags);
        this.pollIntervalMs = Math.max(100L, pollIntervalMs);
        this.ownedHttpClient = null;
        this.transport = transport;
        this.mirror = new FleetEdgeMirror(this.nodeId, this.transport);
        this.handler = handler;
    }

    void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        tryJoinIfNeeded();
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
                if (running.get()) {
                    pollOnce();
                }
            }
        }, 250L, pollIntervalMs, TimeUnit.MILLISECONDS);
    }

    /** Executes a single join + pull + execute + persistOutcome cycle. Safe for direct tests. */
    int pollOnce() {
        if (!polling.compareAndSet(false, true)) {
            return 0;
        }
        try {
            lastPollEpochMs = System.currentTimeMillis();
            if (!tryJoinIfNeeded()) {
                return 0;
            }
            ClaimPullResponse pulled = transport.pullClaimableExecutions(ClaimPullRequest.builder()
                    .nodeId(nodeId)
                    .credentialToken(mirror.getCredentialToken())
                    .workerId("edge-worker:" + nodeId)
                    .maxCount(1)
                    .leaseDurationMillis(180_000L)
                    .claimImmediately(true)
                    .tags(tags)
                    .build());
            lastError = null;
            if (pulled == null || pulled.getExecutions() == null || pulled.getExecutions().isEmpty()) {
                return 0;
            }
            int processed = 0;
            for (ExecutionRecord exec : pulled.getExecutions()) {
                if (exec == null || exec.getExecutionId() == null) {
                    continue;
                }
                claimedCount.incrementAndGet();
                processClaimedExecution(exec);
                processed++;
            }
            return processed;
        } catch (Exception ex) {
            lastError = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            if (lastError.contains("401") || lastError.toLowerCase().contains("unauthorized")) {
                joined = false;
            }
            return 0;
        } finally {
            polling.set(false);
        }
    }

    private boolean tryJoinIfNeeded() {
        if (joined && mirror.getCredentialToken() != null) {
            return true;
        }
        try {
            EdgeJoinResponse resp = mirror.join(EdgeJoinRequest.builder()
                    .nodeId(nodeId)
                    .topology(FleetTopology.FLEET_EDGE)
                    .displayName(displayName)
                    .maxConcurrentExecutions(2)
                    .tags(tags)
                    .build());
            joined = resp != null && resp.getCredentialToken() != null;
            if (joined) {
                lastError = null;
            }
            return joined;
        } catch (Exception ex) {
            lastError = "Edge join failed: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            joined = false;
            return false;
        }
    }

    private void processClaimedExecution(ExecutionRecord exec) {
        try {
            ExecutionOutput output = handler.execute(exec);
            Map<String, Object> stateMap = new LinkedHashMap<String, Object>();
            stateMap.put("executedOnNodeId", nodeId);
            if (output != null && output.metadata != null) {
                stateMap.putAll(output.metadata);
            }
            HarnessExecutionOutcome outcome = HarnessExecutionOutcome.builder()
                    .executionId(exec.getExecutionId())
                    .leaseId(exec.getLeaseId())
                    .fencingToken(exec.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText(output == null ? "(completed)" : output.outputText)
                    .checkpointSummary(output == null ? "Completed on edge " + nodeId : output.checkpointSummary)
                    .checkpointState(stateMap)
                    .build();
            transport.persistOutcome(ExecutionOutcomeRequest.builder()
                    .nodeId(nodeId)
                    .credentialToken(mirror.getCredentialToken())
                    .outcome(outcome)
                    .build());
            completedCount.incrementAndGet();
        } catch (Exception ex) {
            failedCount.incrementAndGet();
            String errMsg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            try {
                HarnessExecutionOutcome failed = HarnessExecutionOutcome.builder()
                        .executionId(exec.getExecutionId())
                        .leaseId(exec.getLeaseId())
                        .fencingToken(exec.getFencingToken())
                        .status(ExecutionStatus.FAILED)
                        .error(errMsg)
                        .checkpointSummary("Failed on edge " + nodeId + ": " + errMsg)
                        .build();
                transport.persistOutcome(ExecutionOutcomeRequest.builder()
                        .nodeId(nodeId)
                        .credentialToken(mirror.getCredentialToken())
                        .outcome(failed)
                        .build());
            } catch (Exception persistEx) {
                lastError = "Failed to report outcome: " + persistEx.getMessage();
            }
        }
    }

    Map<String, Object> statusSnapshot() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("running", running.get());
        m.put("joined", joined);
        m.put("centerUrl", centerUrl);
        m.put("nodeId", nodeId);
        m.put("displayName", displayName);
        m.put("tags", tags);
        m.put("pollIntervalMs", pollIntervalMs);
        m.put("claimedCount", claimedCount.get());
        m.put("completedCount", completedCount.get());
        m.put("failedCount", failedCount.get());
        m.put("lastPollEpochMs", lastPollEpochMs);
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
        try {
            transport.close();
        } catch (Exception ignored) {
        }
        if (ownedHttpClient != null) {
            try {
                ownedHttpClient.dispatcher().executorService().shutdown();
                ownedHttpClient.connectionPool().evictAll();
            } catch (Exception ignored) {
            }
        }
    }

    private static OkHttpClient buildHttpClient(final String bearerToken) {
        OkHttpClient.Builder b = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS);
        if (bearerToken != null && !bearerToken.trim().isEmpty()) {
            final String authHeader = "Bearer " + bearerToken.trim();
            b.addInterceptor(new Interceptor() {
                @Override
                public Response intercept(Chain chain) throws IOException {
                    Request orig = chain.request();
                    Request next = orig.newBuilder()
                            .header("Authorization", authHeader)
                            .build();
                    return chain.proceed(next);
                }
            });
        }
        return b.build();
    }

    private static String trimTrailingSlash(String url) {
        if (url == null) return "";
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
                return "edge-" + host.trim().toLowerCase().replaceAll("[^a-z0-9._-]+", "-");
            }
        } catch (Exception ignored) {
        }
        return "edge-node";
    }
}
