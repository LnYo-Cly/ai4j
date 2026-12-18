package io.github.lnyocly.ai4j.cli.rpc;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.fleet.ClaimPullRequest;
import io.github.lnyocly.ai4j.harness.fleet.ClaimPullResponse;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinResponse;
import io.github.lnyocly.ai4j.harness.fleet.EdgeSyncRequest;
import io.github.lnyocly.ai4j.harness.fleet.EdgeSyncResponse;
import io.github.lnyocly.ai4j.harness.fleet.ExecutionOutcomeRequest;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.FleetEdgeMirror;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;
import io.github.lnyocly.ai4j.harness.fleet.FleetTransport;
import io.github.lnyocly.ai4j.harness.fleet.LeaseEpochFencingSupport;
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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
/**
 * Edge-to-Center client adapters and filesystem/HTTP support utilities extracted from
 * {@link FleetEdgeWorkerRunner} to keep each class focused and under the code-health ceiling.
 */
final class FleetEdgeCenterClients {
    private FleetEdgeCenterClients() {
    }
    static ScheduledExecutorService newDaemonScheduler(final String threadName) {
        return Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, threadName);
                t.setDaemon(true);
                return t;
            }
        });
    }
    static HarnessExecutionOutcome buildSuccessOutcome(String nodeId,
                                                       ExecutionRecord exec,
                                                       FleetEdgeWorkerRunner.ExecutionOutput output) {
        Map<String, Object> stateMap = new LinkedHashMap<String, Object>();
        stateMap.put("executedOnNodeId", nodeId);
        stateMap.putAll(EdgeReviewExecutionContext.from(exec).toCheckpointMetadata());
        if (output != null && output.metadata != null) {
            stateMap.putAll(output.metadata);
        }
        return HarnessExecutionOutcome.builder()
                .executionId(exec.getExecutionId())
                .leaseId(exec.getLeaseId())
                .fencingToken(exec.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText(output == null ? "(completed)" : output.outputText)
                .checkpointSummary(output == null ? "Completed on edge " + nodeId : output.checkpointSummary)
                .checkpointState(stateMap)
                .sliceUsage(output == null ? null : output.sliceUsage)
                .build();
    }
    static HarnessExecutionOutcome buildFailureOutcome(String nodeId, ExecutionRecord exec, Exception ex) {
        String errMsg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        Map<String, Object> stateMap = new LinkedHashMap<String, Object>();
        stateMap.put("executedOnNodeId", nodeId);
        stateMap.putAll(EdgeReviewExecutionContext.from(exec).toCheckpointMetadata());
        return HarnessExecutionOutcome.builder()
                .executionId(exec.getExecutionId())
                .leaseId(exec.getLeaseId())
                .fencingToken(exec.getFencingToken())
                .status(ExecutionStatus.FAILED)
                .error(errMsg)
                .checkpointSummary("Failed on edge " + nodeId + ": " + errMsg)
                .checkpointState(stateMap)
                .build();
    }
    static List<String> normalizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> normalized = new ArrayList<String>(tags.size());
        for (String tag : tags) {
            if (tag == null) {
                continue;
            }
            String trimmed = tag.trim();
            if (!trimmed.isEmpty() && !normalized.contains(trimmed)) {
                normalized.add(trimmed);
            }
        }
        return normalized;
    }
    static OkHttpClient buildHttpClient(final String bearerToken, final int protocolVersion) {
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
                if (authHeader != null && chain.request().header("Authorization") == null) {
                    next.header("Authorization", authHeader);
                }
                return chain.proceed(next.build());
            }
        });
        return b.build();
    }
    static Path defaultStateDir(String nodeId) {
        String userHome = System.getProperty("user.home", ".");
        String safeNode = (nodeId == null || nodeId.trim().isEmpty())
                ? "edge-node"
                : nodeId.trim().replaceAll("[^a-zA-Z0-9._-]+", "_");
        return Paths.get(userHome, ".ai4j", "edge-state", safeNode).toAbsolutePath().normalize();
    }
    static Path createEphemeralStateDir() {
        try {
            return Files.createTempDirectory("ai4j-edge-outbox-");
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to create temporary edge outbox directory", ex);
        }
    }
    static void deleteQuietly(Path dir) {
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
    static String trimTrailingSlash(String url) {
        if (url == null) {
            return "";
        }
        String t = url.trim();
        while (t.endsWith("/")) {
            t = t.substring(0, t.length() - 1);
        }
        return t;
    }
    static String resolveCenterApiBaseUrl(String centerUrl, String basePath) {
        String trimmedUrl = trimTrailingSlash(centerUrl);
        String p = (basePath == null || basePath.trim().isEmpty()) ? "/api/harness" : basePath.trim();
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        while (p.endsWith("/") && p.length() > 1) {
            p = p.substring(0, p.length() - 1);
        }
        return trimmedUrl.endsWith(p) ? trimmedUrl : trimmedUrl + p;
    }
    static JsonNode fetchProjectBindingSpec(String centerUrl,
                                            String basePath,
                                            String tenantId,
                                            String projectId,
                                            String bearerToken,
                                            String nodeId,
                                            int protocolVersion) throws IOException {
        if (centerUrl == null || centerUrl.trim().isEmpty() || projectId == null || projectId.trim().isEmpty()) {
            throw new IllegalArgumentException("centerUrl and projectId are required");
        }
        String apiBase = resolveCenterApiBaseUrl(centerUrl, basePath);
        String encodedProject = java.net.URLEncoder.encode(projectId.trim(), "UTF-8").replace("+", "%20");
        String url = apiBase + "/projects/" + encodedProject + "/binding-spec";
        if (tenantId != null && !tenantId.trim().isEmpty()) {
            url = url + "?tenantId=" + java.net.URLEncoder.encode(tenantId.trim(), "UTF-8");
        }
        OkHttpClient client = buildHttpClient(bearerToken, Math.max(1, protocolVersion));
        Request.Builder req = new Request.Builder().url(url).get().header("Accept", "application/json");
        if (tenantId != null && !tenantId.trim().isEmpty()) {
            req.header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, tenantId.trim());
        }
        if (nodeId != null && !nodeId.trim().isEmpty()) {
            req.header(HarnessControlPlaneProtocol.HEADER_NODE_ID, nodeId.trim());
        }
        try (Response resp = client.newCall(req.build()).execute()) {
            ResponseBody respBody = resp.body();
            String raw = respBody == null ? "" : respBody.string();
            JsonNode parsed = CliJson.parseObjectOrNull(raw);
            if (resp.code() < 200 || resp.code() >= 300) {
                String msg = parsed != null && parsed.has("message") ? parsed.get("message").asText() : raw;
                throw new IOException("Center HTTP " + resp.code() + " on binding-spec: " + msg);
            }
            return parsed;
        } finally {
            try {
                client.dispatcher().executorService().shutdown();
                client.connectionPool().evictAll();
            } catch (Exception ignored) {
            }
        }
    }
    static String defaultNodeId() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            if (host != null && !host.trim().isEmpty()) {
                return "edge-" + host.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-");
            }
        } catch (Exception ignored) {
        }
        return "edge-node";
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
            if (cursor instanceof FleetEdgeWorkerRunner.ProtocolVersionUnsupportedException) {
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
    static FleetEdgeWorkerRunner.ProtocolVersionUnsupportedException toProtocolException(Throwable ex,
                                                                                         int clientVersion) {
        if (ex instanceof FleetEdgeWorkerRunner.ProtocolVersionUnsupportedException) {
            return (FleetEdgeWorkerRunner.ProtocolVersionUnsupportedException) ex;
        }
        String msg = ex == null ? null : ex.getMessage();
        return new FleetEdgeWorkerRunner.ProtocolVersionUnsupportedException(
                clientVersion,
                HarnessControlPlaneProtocol.DEFAULT_MIN_EDGE_PROTOCOL_VERSION,
                msg != null && !msg.trim().isEmpty()
                        ? msg
                        : HarnessControlPlaneProtocol.upgradeGuidance(
                                clientVersion, HarnessControlPlaneProtocol.DEFAULT_MIN_EDGE_PROTOCOL_VERSION));
    }
    /**
     * Backward-compatible adapter wrapping legacy {@link FleetTransport} and {@link FleetEdgeMirror}.
     */
    static final class LegacyFleetTransportEdgeClient implements FleetEdgeWorkerRunner.EdgeCenterClient {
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
            long leaseEpoch = outcome == null ? 0L : Math.max(0L, outcome.getFencingToken());
            String sourceEventId = EdgeOutcomeOutbox.resolveSourceEventId(outcome, null);
            String effectiveKey = (idempotencyKey != null && !idempotencyKey.trim().isEmpty())
                    ? idempotencyKey.trim()
                    : EdgeOutcomeOutbox.compositeIdempotencyKey(
                            outcome == null ? "unknown" : outcome.getExecutionId(), leaseEpoch, sourceEventId);
            transport.persistOutcome(ExecutionOutcomeRequest.builder()
                    .nodeId(nodeId)
                    .credentialToken(mirror.getCredentialToken())
                    .leaseEpoch(leaseEpoch)
                    .sourceEventId(sourceEventId)
                    .idempotencyKey(effectiveKey)
                    .outcome(outcome)
                    .build());
        }
        @Override
        public void reportProgressOrEvidence(String nodeId,
                                             String idempotencyKey,
                                             String executionId,
                                             long leaseEpoch,
                                             String sourceEventId,
                                             String entryKind,
                                             Map<String, Object> eventPayload,
                                             int protocolVersion) {
            if (mirror.getCredentialToken() == null) {
                ensureReady();
            }
            Map<String, Object> payload = eventPayload == null
                    ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(eventPayload);
            payload.put("executionId", executionId);
            payload.put("leaseEpoch", Long.valueOf(Math.max(0L, leaseEpoch)));
            payload.put("sourceEventId", sourceEventId);
            payload.put("kind", entryKind == null ? EdgeOutcomeOutbox.KIND_PROGRESS : entryKind);
            String eventType = EdgeOutcomeOutbox.KIND_EVIDENCE.equalsIgnoreCase(entryKind)
                    ? "execution.evidence" : "execution.progress";
            HarnessEventRecord evt = HarnessEventRecord.builder()
                    .eventId(sourceEventId)
                    .entityType("EXECUTION")
                    .entityId(executionId)
                    .eventType(eventType)
                    .writerEpoch(Math.max(0L, leaseEpoch))
                    .idempotencyKey(idempotencyKey)
                    .timestampEpochMs(HarnessSupport.now())
                    .payload(payload)
                    .build();
            EdgeSyncResponse resp = transport.edgeSync(EdgeSyncRequest.builder()
                    .nodeId(nodeId)
                    .credentialToken(mirror.getCredentialToken())
                    .writerEpoch(mirror.getWriterEpoch())
                    .baseSyncSeq(mirror.getBaseSyncSeq())
                    .localEvents(Collections.singletonList(evt))
                    .build());
            if (resp != null && resp.getFencedWrites() != null && !resp.getFencedWrites().isEmpty()) {
                throw new LeaseEpochFencingSupport.LeaseEpochFencedException(
                        resp.getFencedWrites().get(0),
                        "Offline " + entryKind + " event fenced by center");
            }
            if (resp != null && LeaseEpochFencingSupport.SYNC_STATE_ACCEPTED_SYNCING.equalsIgnoreCase(resp.getSyncState())) {
                throw new EdgeFencingConflictSupport.AcceptedSyncingException(
                        resp.getNewBaseSeq(),
                        "Offline " + entryKind + " accepted by center, awaiting projection sync");
            }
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
    static final class HttpControlPlaneEdgeClient implements FleetEdgeWorkerRunner.EdgeCenterClient {
        private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
        private final String apiBaseUrl;
        private final String tenantId;
        private final String nodeId;
        private volatile String credentialToken;
        private final String identityId;
        private final OkHttpClient httpClient;
        private final boolean ownsClient;
        private final FleetEdgeAuthSupport.TokenRefresher tokenRefresher;
        HttpControlPlaneEdgeClient(String centerUrl,
                                   String basePath,
                                   String tenantId,
                                   String nodeId,
                                   String credentialToken,
                                   int protocolVersion) {
            this(centerUrl, basePath, tenantId, nodeId, credentialToken, null,
                    buildHttpClient(credentialToken, protocolVersion), true, null);
        }
        HttpControlPlaneEdgeClient(String centerUrl,
                                   String basePath,
                                   String tenantId,
                                   String nodeId,
                                   String credentialToken,
                                   String identityId,
                                   int protocolVersion,
                                   FleetEdgeAuthSupport.TokenRefresher tokenRefresher) {
            this(centerUrl, basePath, tenantId, nodeId, credentialToken, identityId,
                    buildHttpClient(credentialToken, protocolVersion), true, tokenRefresher);
        }
        HttpControlPlaneEdgeClient(String centerUrl,
                                   String basePath,
                                   String tenantId,
                                   String nodeId,
                                   String credentialToken,
                                   int protocolVersion,
                                   FleetEdgeAuthSupport.TokenRefresher tokenRefresher) {
            this(centerUrl, basePath, tenantId, nodeId, credentialToken, null,
                    buildHttpClient(credentialToken, protocolVersion), true, tokenRefresher);
        }
        HttpControlPlaneEdgeClient(String centerUrl,
                                   String basePath,
                                   String tenantId,
                                   String nodeId,
                                   String credentialToken,
                                   String identityId,
                                   int protocolVersion) {
            this(centerUrl, basePath, tenantId, nodeId, credentialToken, identityId,
                    buildHttpClient(credentialToken, protocolVersion), true, null);
        }
        HttpControlPlaneEdgeClient(String centerUrl,
                                   String basePath,
                                   String tenantId,
                                   String nodeId,
                                   String credentialToken,
                                   OkHttpClient httpClient,
                                   boolean ownsClient) {
            this(centerUrl, basePath, tenantId, nodeId, credentialToken, null, httpClient, ownsClient, null);
        }
        HttpControlPlaneEdgeClient(String centerUrl,
                                   String basePath,
                                   String tenantId,
                                   String nodeId,
                                   String credentialToken,
                                   String identityId,
                                   OkHttpClient httpClient,
                                   boolean ownsClient) {
            this(centerUrl, basePath, tenantId, nodeId, credentialToken, identityId, httpClient, ownsClient, null);
        }
        HttpControlPlaneEdgeClient(String centerUrl,
                                   String basePath,
                                   String tenantId,
                                   String nodeId,
                                   String credentialToken,
                                   String identityId,
                                   OkHttpClient httpClient,
                                   boolean ownsClient,
                                   FleetEdgeAuthSupport.TokenRefresher tokenRefresher) {
            String trimmedUrl = trimTrailingSlash(centerUrl);
            String normBase = normalizeBasePath(basePath);
            this.apiBaseUrl = trimmedUrl.endsWith(normBase) ? trimmedUrl : trimmedUrl + normBase;
            this.tenantId = tenantId == null || tenantId.trim().isEmpty() ? null : tenantId.trim();
            this.nodeId = nodeId;
            this.credentialToken = credentialToken;
            this.identityId = identityId == null || identityId.trim().isEmpty() ? null : identityId.trim();
            this.httpClient = httpClient;
            this.ownsClient = ownsClient;
            this.tokenRefresher = tokenRefresher;
        }
        String getIdentityId() { return identityId; }
        String getCredentialToken() { return credentialToken; }
        OkHttpClient getHttpClient() { return httpClient; }
        String getApiBaseUrl() { return apiBaseUrl; }
        private final Map<String, Map<String, Object>> embeddedAgentPackages = new java.util.concurrent.ConcurrentHashMap<String, Map<String, Object>>();
        Map<String, Object> getClaimEmbeddedAgentPackage(String executionId) { return executionId == null ? null : embeddedAgentPackages.get(executionId); }
        private void captureEmbeddedAgentPackage(JsonNode item, ExecutionRecord rec) {
            if (rec == null || rec.getExecutionId() == null) return;
            Map<String, Object> pkg = FleetEdgeHttpOperations.extractEmbeddedAgentPackage(item);
            if (pkg == null) return;
            while (embeddedAgentPackages.size() > 256) embeddedAgentPackages.remove(embeddedAgentPackages.keySet().iterator().next());
            embeddedAgentPackages.put(rec.getExecutionId(), pkg);
        }
        @Override public Map<String, Object> getAgentPackage(String nodeId, String agentId, int protocolVersion) throws Exception { return FleetEdgeHttpOperations.fetchAgentPackage(this, nodeId, agentId, protocolVersion); }
        @Override public boolean ensureReady() { return true; }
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
            List<String> normalizedTags = normalizeTags(tags);
            if (!normalizedTags.isEmpty()) {
                body.put("tags", normalizedTags);
                body.put("workerTags", normalizedTags);
            }
            if (identityId != null) {
                body.put("agentId", identityId);
                body.put("identity", identityId);
            }
            JsonNode response = postJson("/edge/claim", body, null, protocolVersion);
            if (response == null) {
                return Collections.emptyList();
            }
            List<ExecutionRecord> out = new ArrayList<ExecutionRecord>();
            if (response.has("execution") && !response.get("execution").isNull()) {
                JsonNode item = response.get("execution");
                ExecutionRecord rec = HarnessJson.fromJson(item.toString(), ExecutionRecord.class);
                if (rec != null) {
                    captureEmbeddedAgentPackage(item, rec);
                    out.add(rec);
                }
            } else if (response.has("executions") && response.get("executions").isArray()) {
                for (JsonNode item : response.get("executions")) {
                    ExecutionRecord rec = HarnessJson.fromJson(item.toString(), ExecutionRecord.class);
                    if (rec != null) {
                        captureEmbeddedAgentPackage(item, rec);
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
            heartbeatWithResponse(nodeId, executionId, leaseId, fencingToken, leaseDurationMs, protocolVersion);
        }
        @Override
        public Map<String, Object> heartbeatWithResponse(String nodeId, String executionId, String leaseId,
                                                         long fencingToken, long leaseDurationMs,
                                                         int protocolVersion) throws Exception {
            return FleetEdgeHttpOperations.heartbeatWithResponse(this, nodeId, executionId, leaseId,
                    fencingToken, leaseDurationMs, protocolVersion);
        }
        @Override
        public Map<String, Object> pullControl(String nodeId, String executionId, int protocolVersion) throws Exception {
            return FleetEdgeHttpOperations.pullControl(this, nodeId, executionId, protocolVersion);
        }
        @Override
        public void acknowledgeControl(String nodeId, String directiveId, String kind, String status, String reason,
                                       int step, String executionId, String idempotencyKey,
                                       int protocolVersion) throws Exception {
            FleetEdgeHttpOperations.acknowledgeControl(this, nodeId, directiveId, kind, status, reason, step,
                    executionId, idempotencyKey, protocolVersion);
        }
        @Override
        public Map<String, Object> reportRuntime(String nodeId, String idempotencyKey, String executionId,
                                                 long leaseEpoch, String leaseId, String kind, String message,
                                                 Map<String, Object> metadata, int protocolVersion) throws Exception {
            return FleetEdgeHttpOperations.reportRuntime(this, nodeId, idempotencyKey, executionId, leaseEpoch,
                    leaseId, kind, message, metadata, protocolVersion);
        }
        @Override
        public String raiseEscalation(String nodeId, String idempotencyKey, Map<String, Object> payload,
                                      int protocolVersion) throws Exception {
            return FleetEdgeHttpOperations.createEscalation(this, nodeId, idempotencyKey, payload, protocolVersion);
        }
        @Override
        public void reportOutcome(String nodeId,
                                  String idempotencyKey,
                                  HarnessExecutionOutcome outcome,
                                  int protocolVersion) throws Exception {
            long leaseEpoch = outcome == null ? 0L : Math.max(0L, outcome.getFencingToken());
            String sourceEventId = EdgeOutcomeOutbox.resolveSourceEventId(outcome, null);
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("idempotencyKey", idempotencyKey);
            body.put("nodeId", nodeId);
            body.put("leaseEpoch", Long.valueOf(leaseEpoch));
            body.put("sourceEventId", sourceEventId);
            body.put("outcome", outcome);
            JsonNode parsed = postJson("/edge/outcome", body, idempotencyKey, protocolVersion);
            throwIfAcceptedSyncing(parsed);
        }
        @Override
        public void reportProgressOrEvidence(String nodeId,
                                             String idempotencyKey,
                                             String executionId,
                                             long leaseEpoch,
                                             String sourceEventId,
                                             String entryKind,
                                             Map<String, Object> eventPayload,
                                             int protocolVersion) throws Exception {
            FleetEdgeHttpOperations.reportProgressOrEvidence(this, nodeId, idempotencyKey, executionId,
                    leaseEpoch, sourceEventId, entryKind, eventPayload, protocolVersion);
        }
        JsonNode postProtocolJson(String suffix, Map<String, Object> payload, String idempotencyKey,
                                  int protocolVersion) throws IOException {
            return postJson(suffix, payload, idempotencyKey, protocolVersion);
        }
        private static void throwIfAcceptedSyncing(JsonNode parsed) {
            if (parsed == null || !parsed.isObject()) {
                return;
            }
            String syncState = parsed.path("syncState").asText("");
            String status = parsed.path("status").asText("");
            String state = parsed.path("state").asText("");
            boolean syncing = LeaseEpochFencingSupport.SYNC_STATE_ACCEPTED_SYNCING.equalsIgnoreCase(syncState)
                    || LeaseEpochFencingSupport.SYNC_STATE_ACCEPTED_SYNCING.equalsIgnoreCase(status)
                    || LeaseEpochFencingSupport.SYNC_STATE_ACCEPTED_SYNCING.equalsIgnoreCase(state)
                    || parsed.path("acceptedSyncing").asBoolean(false)
                    || parsed.path("pendingProjection").asBoolean(false)
                    || (parsed.has("projectionCaughtUp") && !parsed.get("projectionCaughtUp").asBoolean(true))
                    || (parsed.has("projectionSynced") && !parsed.get("projectionSynced").asBoolean(true));
            if (syncing) {
                long seq = parsed.path("acceptedEventSeq").asLong(
                        parsed.path("durableEventSeq").asLong(
                                parsed.path("eventSeq").asLong(parsed.path("seq").asLong(0L))));
                String msg = parsed.path("message").asText("Accepted by center, awaiting projection sync");
                throw new EdgeFencingConflictSupport.AcceptedSyncingException(seq, msg);
            }
        }
        private JsonNode postJson(String suffix,
                                  Map<String, Object> payload,
                                  String idempotencyKey,
                                  int protocolVersion) throws IOException {
            return postJson(suffix, payload, idempotencyKey, protocolVersion, false);
        }
        private JsonNode postJson(String suffix,
                                  Map<String, Object> payload,
                                  String idempotencyKey,
                                  int protocolVersion,
                                  boolean authRetried) throws IOException {
            String json = HarnessJson.toJson(payload);
            Request.Builder req = new Request.Builder()
                    .url(apiBaseUrl + suffix)
                    .post(RequestBody.create(JSON, json))
                    .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, String.valueOf(protocolVersion));
            if (credentialToken != null && !credentialToken.trim().isEmpty()) {
                // Send Authorization: Bearer so the Center accepts both onboarded JDBC node tokens
                // and IdentityProvider Bearer tokens (Sa-Token / OIDC / Local) without forcing X-Fleet-Token-only auth.
                req.header("Authorization", "Bearer " + credentialToken.trim());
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
                JsonNode parsed = CliJson.parseObjectOrNull(raw);
                int status = resp.code();
                if (status == 401 || status == 403 || FleetEdgeAuthSupport.isRevocationCode(FleetEdgeAuthSupport.errorCodeOf(parsed))) {
                    String errorCode = FleetEdgeAuthSupport.errorCodeOf(parsed);
                    if (status == 401 && !authRetried && tokenRefresher != null) {
                        String fresh = null;
                        try {
                            fresh = tokenRefresher.refresh(credentialToken);
                        } catch (Exception ignored) {
                        }
                        if (fresh != null && !fresh.trim().isEmpty() && !fresh.trim().equals(credentialToken)) {
                            credentialToken = fresh.trim();
                            return postJson(suffix, payload, idempotencyKey, protocolVersion, true);
                        }
                    }
                    String msg = parsed != null && parsed.has("message") ? parsed.get("message").asText() : raw;
                    throw new FleetEdgeAuthSupport.EdgeAuthRevokedException(
                            errorCode == null ? (status == 403 ? "AUTH_FORBIDDEN" : "AUTH_REVOKED") : errorCode, msg);
                }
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
                    throw new FleetEdgeWorkerRunner.ProtocolVersionUnsupportedException(
                            protocolVersion, minSupported, guidance);
                }
                if (status == 409) {
                    String errCode = parsed != null && parsed.has("errorCode")
                            ? parsed.get("errorCode").asText(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED)
                            : HarnessLeaseCoordinator.ERROR_EPOCH_FENCED;
                    String msg = parsed != null && parsed.has("message")
                            ? parsed.get("message").asText("HTTP 409 " + errCode)
                            : "HTTP 409 " + errCode;
                    if (FleetCenterService.ERROR_EPOCH_FENCED.equalsIgnoreCase(errCode) && parsed != null) {
                        Map<String, Object> rawMap = HarnessJson.parseMap(raw);
                        if (rawMap != null) {
                            throw LeaseEpochFencingSupport.parseFencedException(rawMap, msg);
                        }
                    }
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
