package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;

/**
 * Multi-center / multi-repository Fleet Edge manager for one daemon process.
 *
 * <p>Replaces the legacy single-runner field with a {@code centerId -> FleetEdgeWorkerRunner} map so
 * one Edge daemon can stay connected to multiple Hub centers concurrently without replacing each
 * other. Claimed executions are routed to their bound local repository strictly via
 * {@link CenterBindingRegistryStore} ({@code projectId}/{@code scopeKey}); there is no hardcoded
 * default workspace fallback. Write tasks run a local {@code git}/{@code gh} permission preflight
 * before any workspace mutation and are rejected on failure.</p>
 */
final class FleetEdgeMultiCenterManager implements AutoCloseable {

    static final String ERROR_AUTO_ACCEPT_DISABLED = "NODE_AUTO_ACCEPT_DISABLED";
    static final String ERROR_AGENT_NOT_ALLOWED = "AGENT_NOT_ALLOWED";
    static final String ERROR_WORKSPACE_ROUTING_FAILED = "EDGE_WORKSPACE_ROUTING_FAILED";
    static final String ERROR_GIT_PREFLIGHT_FAILED = EdgeWorkspaceGitSupport.ERROR_PREFLIGHT;

    interface WorkspaceHandlerResolver {
        FleetEdgeWorkerRunner.CancellableExecutionHandler handlerFor(String workspacePath, boolean useWorktree);
    }

    static final class DispatchException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String errorCode;

        DispatchException(String errorCode, String message) {
            super(message == null || message.trim().isEmpty() ? errorCode : (errorCode + ": " + message));
            this.errorCode = errorCode == null ? "EDGE_DISPATCH_FAILED" : errorCode;
        }

        String getErrorCode() {
            return errorCode;
        }
    }

    static final class AttachOptions {
        String centerId;
        String centerUrl;
        String centerToken;
        String tenantId;
        String basePath = "/api/harness";
        String identityId;
        String nodeId;
        String displayName;
        List<String> tags = Collections.emptyList();
        long pollIntervalMs = 3000L;
        long leaseDurationMs = FleetEdgeWorkerRunner.DEFAULT_LEASE_DURATION_MS;
        long heartbeatIntervalMs = FleetEdgeWorkerRunner.DEFAULT_HEARTBEAT_INTERVAL_MS;
        int protocolVersion = HarnessControlPlaneProtocol.CURRENT_EDGE_PROTOCOL_VERSION;
        boolean useWorktree = true;
        boolean autoStart = true;
        Boolean autoAccept;
        List<String> allowedAgents;
        Path tokenFile;
        String refreshUrl;
        Path stateRoot;
        FleetEdgeAuthSupport.TokenRefresher tokenRefresher;

        AttachOptions centerId(String v) { this.centerId = v; return this; }
        AttachOptions centerUrl(String v) { this.centerUrl = v; return this; }
        AttachOptions centerToken(String v) { this.centerToken = v; return this; }
        AttachOptions tenantId(String v) { this.tenantId = v; return this; }
        AttachOptions basePath(String v) { this.basePath = v; return this; }
        AttachOptions identityId(String v) { this.identityId = v; return this; }
        AttachOptions nodeId(String v) { this.nodeId = v; return this; }
        AttachOptions displayName(String v) { this.displayName = v; return this; }
        AttachOptions tags(List<String> v) { this.tags = v == null ? Collections.<String>emptyList() : v; return this; }
        AttachOptions pollIntervalMs(long v) { this.pollIntervalMs = v; return this; }
        AttachOptions leaseDurationMs(long v) { this.leaseDurationMs = v; return this; }
        AttachOptions heartbeatIntervalMs(long v) { this.heartbeatIntervalMs = v; return this; }
        AttachOptions protocolVersion(int v) { this.protocolVersion = v; return this; }
        AttachOptions useWorktree(boolean v) { this.useWorktree = v; return this; }
        AttachOptions autoStart(boolean v) { this.autoStart = v; return this; }
        AttachOptions autoAccept(Boolean v) { this.autoAccept = v; return this; }
        AttachOptions allowedAgents(List<String> v) { this.allowedAgents = v; return this; }
        AttachOptions tokenFile(Path v) { this.tokenFile = v; return this; }
        AttachOptions refreshUrl(String v) { this.refreshUrl = v; return this; }
        AttachOptions stateRoot(Path v) { this.stateRoot = v; return this; }
        AttachOptions tokenRefresher(FleetEdgeAuthSupport.TokenRefresher v) { this.tokenRefresher = v; return this; }
    }

    private static final class CenterEntry {
        final String centerId;
        final String centerUrl;
        final boolean useWorktree;
        final FleetEdgeWorkerRunner runner;

        CenterEntry(String centerId, String centerUrl, boolean useWorktree, FleetEdgeWorkerRunner runner) {
            this.centerId = centerId;
            this.centerUrl = centerUrl;
            this.useWorktree = useWorktree;
            this.runner = runner;
        }
    }

    private final CenterBindingRegistryStore bindingStore;
    private final FleetEdgeLinkStore linkStore;
    private final WorkspaceHandlerResolver handlerResolver;
    private final EdgeWorkspaceGitSupport gitSupport;
    private final LongSupplier clock;
    private final ConcurrentMap<String, CenterEntry> centers = new ConcurrentHashMap<String, CenterEntry>();
    private volatile boolean nodeAutoAccept = true;
    private volatile Set<String> allowedAgents = Collections.emptySet();

    FleetEdgeMultiCenterManager(CenterBindingRegistryStore bindingStore, WorkspaceHandlerResolver handlerResolver) {
        this(bindingStore, handlerResolver, new EdgeWorkspaceGitSupport(), System::currentTimeMillis);
    }

    FleetEdgeMultiCenterManager(CenterBindingRegistryStore bindingStore,
                                WorkspaceHandlerResolver handlerResolver,
                                EdgeWorkspaceGitSupport gitSupport,
                                LongSupplier clock) {
        this.bindingStore = bindingStore;
        Path stateDir = bindingStore == null || bindingStore.getRegistryFile() == null
                ? null : bindingStore.getRegistryFile().getParent();
        this.linkStore = stateDir == null ? null : new FleetEdgeLinkStore(stateDir);
        this.handlerResolver = handlerResolver;
        this.gitSupport = gitSupport == null ? new EdgeWorkspaceGitSupport() : gitSupport;
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    void setNodeAutoAccept(boolean enabled) {
        this.nodeAutoAccept = enabled;
    }

    boolean isNodeAutoAccept() {
        return nodeAutoAccept;
    }

    void setAllowedAgents(Collection<String> agents) {
        Set<String> normalized = new LinkedHashSet<String>();
        if (agents != null) {
            for (String a : agents) {
                if (a != null && !a.trim().isEmpty()) {
                    normalized.add(a.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        this.allowedAgents = Collections.unmodifiableSet(normalized);
    }

    List<String> getAllowedAgents() {
        return new ArrayList<String>(allowedAgents);
    }

    static String normalizeCenterId(String requestedCenterId, String centerUrl) {
        String explicit = trimToNull(requestedCenterId);
        if (explicit != null) {
            return explicit;
        }
        String url = trimToNull(centerUrl);
        if (url == null) {
            return "center-unknown";
        }
        try {
            URI uri = new URI(url);
            String host = uri.getHost() == null ? "local" : uri.getHost();
            int port = uri.getPort();
            String path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", "");
            StringBuilder sb = new StringBuilder(host);
            if (port > 0) sb.append(':').append(port);
            if (!path.isEmpty()) sb.append(path);
            return sb.toString().toLowerCase(Locale.ROOT);
        } catch (Exception ignored) {
            return "center-" + Integer.toHexString(url.toLowerCase(Locale.ROOT).hashCode());
        }
    }

    FleetEdgeWorkerRunner attachRunner(String centerId,
                                       String centerUrl,
                                       String centerToken,
                                       String nodeId,
                                       List<String> tags,
                                       long pollIntervalMs,
                                       boolean useWorktree) {
        return attachRunner(centerId, centerUrl, centerToken, nodeId, tags, pollIntervalMs, useWorktree,
                null, null);
    }

    FleetEdgeWorkerRunner attachRunner(String centerId,
                                       String centerUrl,
                                       String centerToken,
                                       String nodeId,
                                       List<String> tags,
                                       long pollIntervalMs,
                                       boolean useWorktree,
                                       Boolean autoAccept,
                                       List<String> allowedAgents) {
        return attach(new AttachOptions()
                .centerId(centerId)
                .centerUrl(centerUrl)
                .centerToken(centerToken)
                .nodeId(nodeId)
                .tags(tags)
                .pollIntervalMs(pollIntervalMs)
                .useWorktree(useWorktree)
                .autoAccept(autoAccept)
                .allowedAgents(allowedAgents));
    }

    FleetEdgeWorkerRunner attach(AttachOptions options) {
        if (options == null || trimToNull(options.centerUrl) == null) {
            throw new IllegalArgumentException("centerUrl is required to attach an Edge center runner");
        }
        if (options.autoAccept != null) {
            this.nodeAutoAccept = options.autoAccept.booleanValue();
        }
        if (options.allowedAgents != null) {
            setAllowedAgents(options.allowedAgents);
        }
        final String resolvedCenterId = normalizeCenterId(options.centerId, options.centerUrl);
        final String resolvedNodeId = trimToNull(options.nodeId) == null
                ? FleetEdgeCenterClients.defaultNodeId() : options.nodeId.trim();
        final String displayName = trimToNull(options.displayName) == null ? resolvedNodeId : options.displayName.trim();
        final boolean useWorktree = options.useWorktree;
        final FleetEdgeAuthSupport.TokenRefresher tokenRefresher = options.tokenRefresher != null
                ? options.tokenRefresher
                : FleetEdgeAuthSupport.defaultTokenRefresher(resolvedNodeId, options.tokenFile, options.refreshUrl);
        final FleetEdgeCenterClients.HttpControlPlaneEdgeClient client =
                new FleetEdgeCenterClients.HttpControlPlaneEdgeClient(
                        options.centerUrl, options.basePath, options.tenantId, resolvedNodeId,
                        options.centerToken, options.identityId, options.protocolVersion, tokenRefresher);
        Path stateDir = options.stateRoot != null
                ? options.stateRoot.toAbsolutePath().normalize().resolve(sanitizeSegment(resolvedCenterId))
                : FleetEdgeCenterClients.defaultStateDir(resolvedNodeId + "-" + sanitizeSegment(resolvedCenterId));
        FleetEdgeWorkerRunner.CancellableExecutionHandler handler =
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) throws Exception {
                        return executeForCenter(resolvedCenterId, useWorktree, execution, context);
                    }
                };
        FleetEdgeWorkerRunner runner = new FleetEdgeWorkerRunner(
                options.centerUrl, resolvedNodeId, displayName, options.tags,
                options.pollIntervalMs, options.leaseDurationMs, options.heartbeatIntervalMs,
                options.protocolVersion, stateDir,
                EdgeOutcomeOutbox.DEFAULT_INITIAL_BACKOFF_MS, EdgeOutcomeOutbox.DEFAULT_MAX_BACKOFF_MS,
                client, handler, clock);
        runner.setClaimGuard(new FleetEdgeWorkerRunner.ClaimGuard() {
            @Override
            public String claimBlockedReason() {
                return nodeAutoAccept ? null
                        : (ERROR_AUTO_ACCEPT_DISABLED + ": node auto-accept is disabled");
            }
        });
        CenterEntry next = new CenterEntry(resolvedCenterId, options.centerUrl, useWorktree, runner);
        CenterEntry previous = centers.put("center:" + resolvedCenterId.toLowerCase(Locale.ROOT), next);
        if (previous != null && previous.runner != runner) {
            previous.runner.close();
        }
        if (options.autoStart) {
            runner.start();
        }
        return runner;
    }

    void registerLegacyRunner(FleetEdgeWorkerRunner runner) {
        if (runner == null) {
            return;
        }
        CenterEntry previous = centers.put("legacy", new CenterEntry("legacy", runner.centerUrl, false, runner));
        if (previous != null && previous.runner != runner) {
            previous.runner.close();
        }
    }

    List<FleetEdgeWorkerRunner> listRunners() {
        List<FleetEdgeWorkerRunner> out = new ArrayList<FleetEdgeWorkerRunner>();
        for (CenterEntry entry : centers.values()) {
            if (entry != null && entry.runner != null && !out.contains(entry.runner)) {
                out.add(entry.runner);
            }
        }
        return out;
    }

    boolean hasRunners() {
        return !centers.isEmpty();
    }

    FleetEdgeWorkerRunner getRunner(String centerId) {
        String resolved = normalizeCenterId(centerId, null);
        CenterEntry entry = centers.get("center:" + resolved.toLowerCase(Locale.ROOT));
        if (entry != null) {
            return entry.runner;
        }
        if ("center-unknown".equals(resolved)) {
            CenterEntry legacy = centers.get("legacy");
            return legacy == null ? null : legacy.runner;
        }
        return null;
    }

    Map<String, Object> attachFromHttpPayload(com.fasterxml.jackson.databind.node.ObjectNode body) {
        if (body == null) throw new IllegalArgumentException("edge attach payload is required");
        String centerUrl = trimToNull(body.path("centerUrl").asText(null));
        String credentialToken = trimToNull(body.path("credentialToken").asText(null));
        if (centerUrl == null || credentialToken == null) {
            throw new IllegalArgumentException("centerUrl and credentialToken are required");
        }
        List<String> tags = new ArrayList<String>();
        com.fasterxml.jackson.databind.JsonNode tagsNode = body.get("tags");
        if (tagsNode != null && tagsNode.isArray()) {
            for (com.fasterxml.jackson.databind.JsonNode t : tagsNode) {
                String v = t == null ? null : trimToNull(t.asText(null));
                if (v != null) tags.add(v);
            }
        }
        AttachOptions options = new AttachOptions()
                .centerId(trimToNull(body.path("centerId").asText(null)))
                .centerUrl(centerUrl)
                .basePath(trimToNull(body.path("basePath").asText(null)))
                .tenantId(trimToNull(body.path("tenantId").asText(null)))
                .centerToken(credentialToken)
                .nodeId(trimToNull(body.path("nodeId").asText(null)))
                .displayName(trimToNull(body.path("displayName").asText(null)))
                .tags(tags)
                .pollIntervalMs(body.path("pollIntervalMs").asLong(3000L))
                .useWorktree(!body.has("useWorktree") || body.path("useWorktree").asBoolean(true))
                .autoAccept(!body.has("autoAccept") || body.path("autoAccept").asBoolean(true));
        attach(options);
        if (linkStore != null) {
            linkStore.save(options);
        }
        return statusSnapshot();
    }

    int restorePersistedLinks() {
        if (linkStore == null) {
            return 0;
        }
        int restored = 0;
        for (AttachOptions opt : linkStore.loadAll()) {
            try {
                String cid = normalizeCenterId(opt.centerId, opt.centerUrl);
                if (getRunner(cid) != null) {
                    continue;
                }
                attach(opt);
                restored++;
            } catch (RuntimeException ignored) {
            }
        }
        return restored;
    }

    boolean detach(String centerId) {
        String resolved = normalizeCenterId(centerId, null);
        if (linkStore != null) {
            linkStore.remove(resolved);
        }
        CenterEntry removed = centers.remove("center:" + resolved.toLowerCase(Locale.ROOT));
        if (removed != null && removed.runner != null) {
            removed.runner.close();
            return true;
        }
        return false;
    }

    boolean isHalted(String centerId) {
        FleetEdgeWorkerRunner runner = getRunner(centerId);
        return runner != null && runner.isHalted();
    }

    Map<String, Object> statusSnapshot() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("mode", "multi-center");
        out.put("autoAccept", Boolean.valueOf(nodeAutoAccept));
        out.put("allowedAgents", new ArrayList<String>(allowedAgents));
        Map<String, Object> byCenter = new LinkedHashMap<String, Object>();
        int count = 0;
        for (Map.Entry<String, CenterEntry> entry : centers.entrySet()) {
            CenterEntry ce = entry.getValue();
            if (ce == null || ce.runner == null) continue;
            Map<String, Object> snap = ce.runner.statusSnapshot();
            snap.put("centerId", ce.centerId);
            snap.put("centerUrl", ce.centerUrl);
            snap.put("useWorktree", Boolean.valueOf(ce.useWorktree));
            byCenter.put(ce.centerId, snap);
            count++;
        }
        out.put("centerCount", Integer.valueOf(count));
        out.put("centers", byCenter);
        return out;
    }

    FleetEdgeWorkerRunner.ExecutionOutput executeForCenter(String centerId,
                                                           boolean useWorktree,
                                                           ExecutionRecord exec,
                                                           FleetEdgeWorkerRunner.ExecutionContext context) throws Exception {
        if (!nodeAutoAccept) {
            throw new DispatchException(ERROR_AUTO_ACCEPT_DISABLED, "node auto-accept is disabled");
        }
        if (!EdgeAgentIdentityPackage.isAgentAllowed(allowedAgents, exec)) {
            throw new DispatchException(ERROR_AGENT_NOT_ALLOWED,
                    "agent/execution kind is not in node allowed-agent whitelist: "
                            + (exec == null ? "null" : firstText(exec.getAgentId(), exec.normalizedExecutionKind())));
        }
        CenterBindingRegistryStore.CenterBindingRecord binding = resolveBinding(centerId, exec);
        if (binding == null) {
            throw new DispatchException(ERROR_WORKSPACE_ROUTING_FAILED,
                    "no CenterBindingRegistryStore binding for center=`" + centerId + "` projectId/scopeKey=`"
                            + (exec == null ? null : exec.getScopeKey()) + "`; refusing default workspace fallback");
        }
        String rawWorkspace = firstText(binding.getWorkspacePath(), binding.getCanonicalWorkspacePath());
        if (rawWorkspace == null) {
            throw new DispatchException(ERROR_WORKSPACE_ROUTING_FAILED,
                    "binding `" + binding.getScopeKey() + "` has no local workspace path");
        }
        Path workspace = Paths.get(rawWorkspace).toAbsolutePath().normalize();
        if (!Files.isDirectory(workspace)) {
            throw new DispatchException(ERROR_WORKSPACE_ROUTING_FAILED,
                    "bound workspace does not exist: " + EdgeWorkspaceGitSupport.toPosixPath(workspace.toString()));
        }
        EdgeAgentIdentityPackage.AgentDispatchPlan plan = EdgeAgentIdentityPackage.resolve(exec, workspace);
        boolean readOnly = plan.readOnly || (context != null && context.isReviewExecution());
        if (!readOnly && useWorktree) {
            EdgeWorkspaceGitSupport.PreflightResult preflight = gitSupport.preflightWriteTask(workspace);
            if (!preflight.ok) {
                reportProgressQuietly(context, "blocker", "Git preflight rejected Edge write task: "
                        + preflight.errorMessage, preflight.toMap());
                throw new DispatchException(ERROR_GIT_PREFLIGHT_FAILED, preflight.errorMessage);
            }
        }
        if (context != null) {
            Map<String, Object> meta = new LinkedHashMap<String, Object>();
            meta.put("centerId", centerId);
            meta.put("projectId", binding.getProjectId());
            meta.put("scopeKey", binding.getScopeKey());
            meta.put("workspace", EdgeWorkspaceGitSupport.toPosixPath(workspace.toString()));
            meta.put("agentId", plan.agentId);
            meta.put("identitySource", plan.identitySource);
            meta.put("readOnly", Boolean.valueOf(readOnly));
            reportProgressQuietly(context, "milestone",
                    "Routed Edge execution to bound repository `" + EdgeWorkspaceGitSupport.toPosixPath(workspace.toString()) + "`",
                    meta);
        }
        FleetEdgeWorkerRunner.CancellableExecutionHandler handler =
                handlerResolver == null ? null : handlerResolver.handlerFor(workspace.toString(), useWorktree);
        if (handler == null) {
            throw new DispatchException(ERROR_WORKSPACE_ROUTING_FAILED,
                    "no workspace execution handler available for " + EdgeWorkspaceGitSupport.toPosixPath(workspace.toString()));
        }
        return handler.execute(exec, context);
    }

    CenterBindingRegistryStore.CenterBindingRecord resolveBinding(String centerId, ExecutionRecord exec) {
        if (bindingStore == null || exec == null) {
            return null;
        }
        String scopeKey = trimToNull(exec.getScopeKey());
        String normalizedCenter = trimToNull(centerId);
        boolean legacy = "legacy".equalsIgnoreCase(normalizedCenter);
        String projectId = extractProjectId(scopeKey);
        if (scopeKey != null) {
            CenterBindingRegistryStore.CenterBindingRecord exact = bindingStore.findByScopeKey(scopeKey);
            if (exact != null && (legacy || centerMatches(normalizedCenter, exact.getCenterId()))) {
                return exact;
            }
        }
        List<CenterBindingRegistryStore.CenterBindingRecord> scoped = bindingStore.listBindings(
                legacy ? null : normalizedCenter, null);
        if (!legacy) {
            List<CenterBindingRegistryStore.CenterBindingRecord> sameCenter =
                    new ArrayList<CenterBindingRegistryStore.CenterBindingRecord>();
            for (CenterBindingRegistryStore.CenterBindingRecord rec : scoped) {
                if (rec != null && centerMatches(normalizedCenter, rec.getCenterId())) {
                    sameCenter.add(rec);
                }
            }
            scoped = sameCenter;
        }
        return matchBindings(scoped, scopeKey, projectId);
    }

    private static boolean centerMatches(String claimingCenterId, String bindingCenterId) {
        if (claimingCenterId == null || bindingCenterId == null) {
            return false;
        }
        return claimingCenterId.equalsIgnoreCase(bindingCenterId.trim());
    }

    private static CenterBindingRegistryStore.CenterBindingRecord matchBindings(
            List<CenterBindingRegistryStore.CenterBindingRecord> bindings, String scopeKey, String projectId) {
        for (CenterBindingRegistryStore.CenterBindingRecord rec : bindings) {
            if (rec == null) continue;
            if (scopeKey != null && scopeKey.equals(rec.getScopeKey())) return rec;
            if (projectId != null && projectId.equals(rec.getProjectId())) return rec;
            if (scopeKey != null && scopeKey.equals(rec.getProjectId())) return rec;
            if (scopeKey != null && rec.getProjectId() != null
                    && (scopeKey.endsWith(":" + rec.getProjectId()) || scopeKey.endsWith("/" + rec.getProjectId()))) {
                return rec;
            }
        }
        return null;
    }

    static String extractProjectId(String scopeKey) {
        String key = trimToNull(scopeKey);
        if (key == null) return null;
        if (key.startsWith("remote::")) {
            String[] parts = key.split("::");
            if (parts.length >= 4 && !parts[3].trim().isEmpty()) {
                return parts[3].trim();
            }
        }
        if (key.regionMatches(true, 0, "project:", 0, 8) && key.length() > 8) {
            return key.substring(8).trim();
        }
        if (key.regionMatches(true, 0, "project/", 0, 8) && key.length() > 8) {
            return key.substring(8).trim();
        }
        return null;
    }

    Map<String, Object> gcWorktreeIfSafe(Path repoDir, Path worktreeDir, String taskStatus, boolean fenced) {
        return gitSupport.gcWorktreeIfSafe(repoDir, worktreeDir, taskStatus, fenced);
    }

    private static void reportProgressQuietly(FleetEdgeWorkerRunner.ExecutionContext context,
                                              String kind, String message, Map<String, Object> metadata) {
        if (context == null) return;
        try {
            context.reportProgress(kind, message, metadata);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void close() {
        List<CenterEntry> snapshot = new ArrayList<CenterEntry>(centers.values());
        centers.clear();
        for (CenterEntry entry : snapshot) {
            if (entry == null || entry.runner == null) continue;
            try {
                entry.runner.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String sanitizeSegment(String raw) {
        String cleaned = raw == null ? "center" : raw.trim().replaceAll("[^A-Za-z0-9._-]+", "_");
        return cleaned.isEmpty() ? "center" : cleaned;
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstText(String... values) {
        for (String v : values) {
            String t = trimToNull(v);
            if (t != null) return t;
        }
        return null;
    }
}
