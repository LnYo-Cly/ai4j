package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessStore;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Authorized HTTP route handler for {@code /harness/center/**} (W08 / T12, T13):
 * multi-center project binding registry, explicit local-ledger binding conflict checks
 * ({@code 409 LOCAL_LEDGER_CHOICE_REQUIRED}), strict no-local-fallback guard
 * ({@code 503 CENTER_UNREACHABLE}), scoped draft/cache/search isolation, and immediate
 * cache purge on {@code 401}/{@code 403} revocation failures.
 */
final class HarnessCenterBindingRoutes {

    static final class Response {
        final int status;
        final String statusText;
        final Map<String, Object> payload;

        Response(int status, String statusText, Map<String, Object> payload) {
            this.status = status;
            this.statusText = statusText;
            this.payload = payload;
        }
    }

    interface EdgeRunnerController {
        Map<String, Object> snapshot();
        Map<String, Object> attach(ObjectNode body);
        boolean detach(String centerId);
    }

    private final CenterBindingRegistryStore store;
    private final CenterSsoLoopbackService ssoLoopbackService;
    private final RemoteCenterSessionStore sessionStore;
    private volatile EdgeRunnerController edgeController;

    HarnessCenterBindingRoutes(CenterBindingRegistryStore store) {
        this(store, new CenterSsoLoopbackService(), new RemoteCenterSessionStore(store.getRegistryFile().getParent()));
    }

    HarnessCenterBindingRoutes(CenterBindingRegistryStore store, CenterSsoLoopbackService ssoLoopbackService) {
        this(store, ssoLoopbackService, new RemoteCenterSessionStore(store.getRegistryFile().getParent()));
    }

    HarnessCenterBindingRoutes(CenterBindingRegistryStore store,
                               CenterSsoLoopbackService ssoLoopbackService,
                               RemoteCenterSessionStore sessionStore) {
        if (store == null) {
            throw new IllegalArgumentException("CenterBindingRegistryStore is required");
        }
        this.store = store;
        this.ssoLoopbackService = ssoLoopbackService == null ? new CenterSsoLoopbackService() : ssoLoopbackService;
        this.sessionStore = sessionStore == null ? new RemoteCenterSessionStore(store.getRegistryFile().getParent()) : sessionStore;
    }

    static HarnessCenterBindingRoutes createDefault(Path daemonInfoFile, Path ai4jHome) {
        Path stateDir = (daemonInfoFile != null && daemonInfoFile.getParent() != null)
                ? daemonInfoFile.getParent()
                : ai4jHome;
        return new HarnessCenterBindingRoutes(new CenterBindingRegistryStore(stateDir));
    }

    CenterBindingRegistryStore getStore() {
        return store;
    }

    CenterBindingRegistryStore bindingRegistryStore() {
        return store;
    }

    RemoteCenterSessionStore remoteSessionStore() {
        return sessionStore;
    }

    void setEdgeRunnerController(EdgeRunnerController controller) {
        this.edgeController = controller;
    }

    boolean isWorkspaceBoundToCenter(Path workspace) {
        return workspace != null && store.findByWorkspacePath(workspace.toString()) != null;
    }

    Response handleHttp(String method,
                        String path,
                        Map<String, String> query,
                        ObjectNode body,
                        Path activeWorkspace) {
        String m = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        Map<String, String> q = query == null ? Collections.<String, String>emptyMap() : query;
        try {
            if ("/harness/center/bindings".equals(path)) {
                if (!"GET".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return handleListBindings(q);
            }
            if ("/harness/center/bindings/bind".equals(path)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return handleBind(body, activeWorkspace);
            }
            if ("/harness/center/bindings/unbind".equals(path)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return handleUnbind(body);
            }
            if ("/harness/center/connectivity".equals(path)) {
                if ("GET".equals(m)) {
                    return handleListConnectivity();
                }
                if ("POST".equals(m)) {
                    return handleSetConnectivity(body);
                }
                return methodNotAllowed(m, path);
            }
            if ("/harness/center/bindings/guard".equals(path) || "/harness/center/bindings/operation".equals(path)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return handleGuardOperation(body, activeWorkspace);
            }
            if ("/harness/center/bindings/draft".equals(path)) {
                if ("GET".equals(m)) {
                    return handleGetDrafts(q, activeWorkspace);
                }
                if ("POST".equals(m)) {
                    return handleSaveDraft(body, activeWorkspace);
                }
                return methodNotAllowed(m, path);
            }
            if ("/harness/center/bindings/cache".equals(path)) {
                if ("GET".equals(m)) {
                    return handleGetCache(q, activeWorkspace);
                }
                if ("POST".equals(m)) {
                    return handlePutCache(body, activeWorkspace);
                }
                return methodNotAllowed(m, path);
            }
            if ("/harness/center/bindings/search".equals(path)) {
                if ("GET".equals(m)) {
                    return handleSearch(q.get("scopeKey"), q.get("centerId"), q.get("tenantId"),
                            q.get("projectId"), q.get("workspacePath"), q.get("q"), activeWorkspace);
                }
                if ("POST".equals(m)) {
                    return handleSearch(optStr(body, "scopeKey"), optStr(body, "centerId"), optStr(body, "tenantId"),
                            optStr(body, "projectId"), optStr(body, "workspacePath"),
                            firstNonBlank(optStr(body, "query"), optStr(body, "q")), activeWorkspace);
                }
                return methodNotAllowed(m, path);
            }
            if ("/harness/center/bindings/purge-cache".equals(path)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return handlePurgeCache(body);
            }
            if ("/harness/center/bindings/migrate".equals(path)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return handleMigrate(body, activeWorkspace);
            }
            if ("/harness/center/edge".equals(path) && "GET".equals(m)) {
                EdgeRunnerController ctrl = edgeController;
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("ok", Boolean.TRUE);
                out.put("fleetEdge", ctrl == null ? Collections.emptyMap() : ctrl.snapshot());
                return new Response(200, "OK", out);
            }
            if ("/harness/center/edge/attach".equals(path) && "POST".equals(m)) {
                EdgeRunnerController ctrl = edgeController;
                if (ctrl == null) {
                    return error(503, "Service Unavailable", "EDGE_UNAVAILABLE", "Local edge runner manager is unavailable");
                }
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("ok", Boolean.TRUE);
                out.put("fleetEdge", ctrl.attach(body));
                return new Response(200, "OK", out);
            }
            if ("/harness/center/edge/detach".equals(path) && "POST".equals(m)) {
                EdgeRunnerController ctrl = edgeController;
                String centerId = optStr(body, "centerId");
                boolean detached = ctrl != null && centerId != null && ctrl.detach(centerId);
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("ok", Boolean.TRUE);
                out.put("detached", Boolean.valueOf(detached));
                out.put("fleetEdge", ctrl == null ? Collections.emptyMap() : ctrl.snapshot());
                return new Response(200, "OK", out);
            }
            if ("/harness/center/session/request".equals(path)) {
                if (!"POST".equals(m)) return methodNotAllowed(m, path);
                return RemoteCenterSessionProxy.forward(remoteSessionStore(), body);
            }
            if ("/harness/center/session".equals(path)) {
                if ("GET".equals(m)) {
                    Map<String, Object> out = new LinkedHashMap<String, Object>();
                    out.put("ok", Boolean.TRUE);
                    out.put("sessions", sessionStore.listRedactedStatus());
                    return new Response(200, "OK", out);
                }
                if ("POST".equals(m)) {
                    String centerId = optStr(body, "centerId");
                    if (centerId == null) {
                        return error(400, "Bad Request", "INVALID_SESSION", "centerId is required");
                    }
                    String accessToken = optStr(body, "accessToken");
                    if (accessToken == null) {
                        boolean removed = sessionStore.remove(centerId);
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("ok", Boolean.TRUE);
                        out.put("centerId", centerId);
                        out.put("authenticated", Boolean.FALSE);
                        out.put("cleared", Boolean.valueOf(removed));
                        return new Response(200, "OK", out);
                    }
                    RemoteCenterSessionStore.Session saved = sessionStore.put(
                            centerId,
                            optStr(body, "baseUrl"),
                            optStr(body, "basePath"),
                            optStr(body, "tenantId"),
                            accessToken,
                            optStr(body, "principalId"), body.path("expiresAtEpochMs").asLong());
                    if (saved == null) {
                        return error(400, "Bad Request", "INVALID_SESSION", "Valid centerId, http(s) baseUrl, and accessToken are required");
                    }
                    Map<String, Object> out = new LinkedHashMap<String, Object>();
                    out.put("ok", Boolean.TRUE);
                    out.put("session", saved.toRedactedMap());
                    return new Response(200, "OK", out);
                }
                if ("DELETE".equals(m)) {
                    String centerId = firstNonBlank(optStr(body, "centerId"), q.get("centerId"));
                    if (centerId == null) {
                        sessionStore.clear();
                    } else {
                        sessionStore.remove(centerId);
                    }
                    Map<String, Object> out = new LinkedHashMap<String, Object>();
                    out.put("ok", Boolean.TRUE);
                    out.put("cleared", Boolean.TRUE);
                    return new Response(200, "OK", out);
                }
                return methodNotAllowed(m, path);
            }
            if ("/harness/center/sso/start".equals(path)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return handleSsoStart(body);
            }
            if ("/harness/center/sso/poll".equals(path)) {
                if (!"GET".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return handleSsoPoll(q);
            }
            return error(404, "Not Found", "ROUTE_NOT_FOUND", "Unknown center binding route: " + m + " " + path);
        } catch (CenterBindingRegistryStore.LocalLedgerChoiceRequiredException ex) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.FALSE);
            out.put("code", CenterBindingRegistryStore.ERROR_LOCAL_LEDGER_CHOICE_REQUIRED);
            out.put("errorCode", CenterBindingRegistryStore.ERROR_LOCAL_LEDGER_CHOICE_REQUIRED);
            out.put("hasLocalLedger", Boolean.TRUE);
            out.put("workspacePath", ex.getWorkspacePath());
            out.put("detectedMarkers", ex.getDetectedMarkers());
            out.put("choices", new ArrayList<String>(CenterBindingRegistryStore.LOCAL_LEDGER_CHOICES));
            out.put("message", ex.getMessage());
            return new Response(409, "Conflict", out);
        } catch (CenterBindingRegistryStore.CenterUnreachableException ex) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.FALSE);
            out.put("code", CenterBindingRegistryStore.ERROR_CENTER_UNREACHABLE);
            out.put("errorCode", CenterBindingRegistryStore.ERROR_CENTER_UNREACHABLE);
            out.put("centerId", ex.getCenterId());
            if (ex.getTenantId() != null) {
                out.put("tenantId", ex.getTenantId());
            }
            if (ex.getProjectId() != null) {
                out.put("projectId", ex.getProjectId());
            }
            if (ex.getWorkspacePath() != null) {
                out.put("workspacePath", ex.getWorkspacePath());
            }
            out.put("degradedToLocal", Boolean.FALSE);
            out.put("authority", CenterBindingRegistryStore.AUTHORITY_REMOTE_REQUIRED);
            out.put("message", ex.getMessage());
            return new Response(503, "Service Unavailable", out);
        } catch (IllegalArgumentException ex) {
            return error(400, "Bad Request", "INVALID_BINDING_REQUEST", ex.getMessage());
        } catch (Exception ex) {
            return error(500, "Internal Server Error", "CENTER_BINDING_ERROR",
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
    }

    private Response handleListBindings(Map<String, String> query) {
        List<CenterBindingRegistryStore.CenterBindingRecord> list = store.listBindings(
                query.get("centerId"), query.get("workspacePath"));
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>(list.size());
        for (CenterBindingRegistryStore.CenterBindingRecord rec : list) {
            Map<String, Object> m = rec.toMap();
            m.put("centerReachable", Boolean.valueOf(store.isCenterReachable(rec.getCenterId())));
            items.add(m);
        }
        Map<String, Object> connectivity = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, CenterBindingRegistryStore.CenterConnectivityState> entry : store.listConnectivity().entrySet()) {
            connectivity.put(entry.getKey(), entry.getValue().toMap());
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("count", Integer.valueOf(items.size()));
        out.put("bindings", items);
        out.put("connectivity", connectivity);
        return new Response(200, "OK", out);
    }

    private Response handleBind(ObjectNode body, Path activeWorkspace) {
        if (body == null) {
            return error(400, "Bad Request", "INVALID_BINDING_REQUEST", "Request body is required");
        }
        String centerId = optStr(body, "centerId");
        String centerUrl = optStr(body, "centerUrl");
        String basePath = optStr(body, "basePath");
        String tenantId = firstNonBlank(optStr(body, "tenantId"), "default");
        String projectId = optStr(body, "projectId");
        String workspacePath = firstNonBlank(optStr(body, "workspacePath"),
                activeWorkspace == null ? null : activeWorkspace.toString());
        String displayName = optStr(body, "displayName");
        String resolution = optStr(body, "localLedgerResolution");
        String alternateWs = optStr(body, "alternateWorkspacePath");
        List<String> allowedRemotes = readStringList(body.get("allowedRepoRemotes"));
        String repoFingerprint = optStr(body, "repoFingerprint");

        boolean verifyRemote = body.path("verifyRemote").asBoolean(false);
        if (verifyRemote && centerUrl != null && projectId != null) {
            String token = optStr(body, "bearerToken");
            String nodeId = optStr(body, "nodeId");
            try {
                JsonNode spec = FleetEdgeCenterClients.fetchProjectBindingSpec(
                        centerUrl, basePath, tenantId, projectId, token, nodeId, 1);
                if (spec != null && spec.isObject()) {
                    if (centerId == null) {
                        centerId = trimToNull(spec.path("centerId").asText(null));
                    }
                    if (allowedRemotes.isEmpty() && spec.has("allowedRepoRemotes")) {
                        allowedRemotes = readStringList(spec.get("allowedRepoRemotes"));
                    }
                    if (repoFingerprint == null) {
                        repoFingerprint = trimToNull(spec.path("repoFingerprint").asText(null));
                    }
                }
                if (centerId != null) {
                    store.setCenterReachable(centerId, true, null);
                }
            } catch (IOException ex) {
                if (centerId != null) {
                    store.setCenterReachable(centerId, false, ex.getMessage());
                }
                throw new CenterBindingRegistryStore.CenterUnreachableException(
                        centerId == null ? centerUrl : centerId, tenantId, projectId, workspacePath, ex.getMessage());
            }
        }

        CenterBindingRegistryStore.BindOutcome outcome = store.bindProject(
                centerId, centerUrl, tenantId, projectId, workspacePath, displayName,
                resolution, alternateWs, allowedRemotes, repoFingerprint);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("bound", Boolean.valueOf(outcome.bound));
        out.put("localLedgerPreserved", Boolean.valueOf(outcome.localLedgerPreserved));
        out.put("migrationPlanned", Boolean.valueOf(outcome.migrationPlanned));
        if (outcome.requiresAlternatePath) {
            out.put("requiresAlternatePath", Boolean.TRUE);
        }
        if (outcome.resolution != null) {
            out.put("resolution", outcome.resolution);
        }
        if (outcome.binding != null) {
            out.put("scopeKey", outcome.binding.getScopeKey());
            out.put("binding", outcome.binding.toMap());
        }
        return new Response(200, "OK", out);
    }

    private Response handleUnbind(ObjectNode body) {
        String scopeKey = resolveScopeKey(
                optStr(body, "scopeKey"), optStr(body, "centerId"), optStr(body, "tenantId"),
                optStr(body, "projectId"), optStr(body, "workspacePath"), null);
        boolean removed = store.unbindScope(scopeKey);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("removed", Boolean.valueOf(removed));
        out.put("scopeKey", scopeKey);
        return new Response(200, "OK", out);
    }

    private Response handleListConnectivity() {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, CenterBindingRegistryStore.CenterConnectivityState> entry : store.listConnectivity().entrySet()) {
            map.put(entry.getKey(), entry.getValue().toMap());
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("connectivity", map);
        return new Response(200, "OK", out);
    }

    private Response handleSetConnectivity(ObjectNode body) {
        if (body == null) {
            return error(400, "Bad Request", "INVALID_CONNECTIVITY_REQUEST", "Request body is required");
        }
        String centerId = optStr(body, "centerId");
        boolean reachable = body.path("reachable").asBoolean(true);
        String err = firstNonBlank(optStr(body, "error"), optStr(body, "lastError"));
        CenterBindingRegistryStore.CenterConnectivityState state = store.setCenterReachable(centerId, reachable, err);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("connectivity", state.toMap());
        return new Response(200, "OK", out);
    }

    private Response handleGuardOperation(ObjectNode body, Path activeWorkspace) {
        String scopeKey = resolveScopeKey(
                optStr(body, "scopeKey"), optStr(body, "centerId"), optStr(body, "tenantId"),
                optStr(body, "projectId"), optStr(body, "workspacePath"), activeWorkspace);
        String ws = firstNonBlank(optStr(body, "workspacePath"),
                activeWorkspace == null ? null : activeWorkspace.toString());
        String authority = store.assertAuthority(scopeKey, ws);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("allowed", Boolean.TRUE);
        out.put("degradedToLocal", Boolean.FALSE);
        out.put("authority", authority);
        out.put("scopeKey", scopeKey);
        return new Response(200, "OK", out);
    }

    private Response handleSaveDraft(ObjectNode body, Path activeWorkspace) {
        String scopeKey = resolveScopeKey(
                optStr(body, "scopeKey"), optStr(body, "centerId"), optStr(body, "tenantId"),
                optStr(body, "projectId"), optStr(body, "workspacePath"), activeWorkspace);
        String draftKey = firstNonBlank(optStr(body, "draftKey"), "default");
        String content = body == null ? "" : body.path("content").asText("");
        store.putDraft(scopeKey, draftKey, content);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("scopeKey", scopeKey);
        out.put("draftKey", draftKey);
        out.put("saved", Boolean.TRUE);
        return new Response(200, "OK", out);
    }

    private Response handleGetDrafts(Map<String, String> query, Path activeWorkspace) {
        String scopeKey = resolveScopeKey(
                query.get("scopeKey"), query.get("centerId"), query.get("tenantId"),
                query.get("projectId"), query.get("workspacePath"), activeWorkspace);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("scopeKey", scopeKey);
        out.put("drafts", store.getDrafts(scopeKey));
        return new Response(200, "OK", out);
    }

    private Response handlePutCache(ObjectNode body, Path activeWorkspace) {
        String scopeKey = resolveScopeKey(
                optStr(body, "scopeKey"), optStr(body, "centerId"), optStr(body, "tenantId"),
                optStr(body, "projectId"), optStr(body, "workspacePath"), activeWorkspace);
        List<Map<String, Object>> records = parseRecordList(body == null ? null : body.get("records"));
        int stored = store.putCachedBodies(scopeKey, records);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("scopeKey", scopeKey);
        out.put("storedCount", Integer.valueOf(stored));
        return new Response(200, "OK", out);
    }

    private Response handleGetCache(Map<String, String> query, Path activeWorkspace) {
        String scopeKey = resolveScopeKey(
                query.get("scopeKey"), query.get("centerId"), query.get("tenantId"),
                query.get("projectId"), query.get("workspacePath"), activeWorkspace);
        List<Map<String, Object>> records = store.getCachedBodies(scopeKey);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("scopeKey", scopeKey);
        out.put("count", Integer.valueOf(records.size()));
        out.put("records", records);
        return new Response(200, "OK", out);
    }

    private Response handleSearch(String scopeKeyParam,
                                  String centerId,
                                  String tenantId,
                                  String projectId,
                                  String workspacePath,
                                  String q,
                                  Path activeWorkspace) {
        String scopeKey = resolveScopeKey(scopeKeyParam, centerId, tenantId, projectId, workspacePath, activeWorkspace);
        List<Map<String, Object>> hits = store.searchScoped(scopeKey, q);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("scopeKey", scopeKey);
        out.put("query", q == null ? "" : q);
        out.put("count", Integer.valueOf(hits.size()));
        out.put("items", hits);
        return new Response(200, "OK", out);
    }

    private Response handlePurgeCache(ObjectNode body) {
        int httpStatus = body == null ? 0 : body.path("httpStatus").asInt(body.path("status").asInt(0));
        String errorCode = optStr(body, "errorCode");
        boolean force = body != null && body.path("force").asBoolean(false);
        if (!force && (httpStatus > 0 || errorCode != null)
                && !CenterBindingRegistryStore.isAuthRevocationFailure(httpStatus, errorCode)) {
            Map<String, Object> skipped = new LinkedHashMap<String, Object>();
            skipped.put("ok", Boolean.TRUE);
            skipped.put("purged", Boolean.FALSE);
            skipped.put("purgedEntries", Integer.valueOf(0));
            skipped.put("reason", "Not an auth revocation failure");
            return new Response(200, "OK", skipped);
        }
        Map<String, Object> res = store.purgeCacheForProject(
                optStr(body, "centerId"),
                optStr(body, "tenantId"),
                optStr(body, "projectId"),
                optStr(body, "scopeKey"),
                httpStatus,
                errorCode,
                optStr(body, "reason"));
        res.put("ok", Boolean.TRUE);
        return new Response(200, "OK", res);
    }

    private Response handleMigrate(ObjectNode body, Path activeWorkspace) {
        if (body == null) {
            return error(400, "Bad Request", "INVALID_MIGRATION_REQUEST", "Request body is required");
        }
        String rawMode = optStr(body, "mode");
        String mode = normalizeMigrationMode(rawMode);
        if (mode == null) {
            return error(400, "Bad Request", "INVALID_MIGRATION_MODE",
                    "mode must be 'import' or 'archive_readonly'");
        }
        String wsText = firstNonBlank(optStr(body, "workspacePath"),
                activeWorkspace == null ? null : activeWorkspace.toString());
        if (wsText == null) {
            return error(400, "Bad Request", "INVALID_MIGRATION_REQUEST", "workspacePath is required");
        }
        Path ws = Paths.get(wsText).toAbsolutePath().normalize();
        String scopeKey = resolveScopeKey(optStr(body, "scopeKey"), optStr(body, "centerId"),
                optStr(body, "tenantId"), optStr(body, "projectId"), wsText, activeWorkspace);
        LocalLedgerMigrationService service = new LocalLedgerMigrationService();
        LocalLedgerMigrationService.MigrationResult result;
        if ("archive_readonly".equals(mode)) {
            result = service.archiveReadOnly(ws, store, scopeKey);
        } else {
            HarnessActor actor = HarnessActor.owner(firstNonBlank(optStr(body, "actorId"), "local-ledger-migration"));
            String targetDirectory = optStr(body, "targetDirectory");
            if (targetDirectory != null) {
                HarnessStore targetStore = new FileHarnessStore(FileHarnessConfig.builder()
                        .directory(Paths.get(targetDirectory))
                        .harnessId("migrated")
                        .build());
                result = service.importIdempotent(ws, new HarnessCommandGateway(targetStore), scopeKey, actor);
            } else {
                LocalSqliteStoreBootstrap.BootstrapResult boot = LocalSqliteStoreBootstrap.openForWorkspace(ws);
                try {
                    result = service.importIdempotent(ws, new HarnessCommandGateway(boot.harnessStore()), scopeKey, actor);
                } finally {
                    boot.close();
                }
            }
            store.updateMigrationStatus(scopeKey, LocalLedgerMigrationService.STATUS_MIGRATED);
            LocalLedgerMigrationService.applyBindingPolicy(ws, store, scopeKey);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("scopeKey", scopeKey);
        out.putAll(result.toMap());
        return new Response(200, "OK", out);
    }

    private static String normalizeMigrationMode(String raw) {
        String t = trimToNull(raw);
        if (t == null) return null;
        String lower = t.toLowerCase(Locale.ROOT).replace('-', '_');
        if ("import".equals(lower) || "migrate".equals(lower) || "import_idempotent".equals(lower)) return "import";
        if ("archive".equals(lower) || "archive_readonly".equals(lower) || "archived_readonly".equals(lower)) {
            return "archive_readonly";
        }
        return null;
    }

    private Response handleSsoStart(ObjectNode body) throws IOException {
        if (body == null) {
            return error(400, "Bad Request", "INVALID_SSO_REQUEST", "Request body is required");
        }
        Map<String, Object> result = ssoLoopbackService.startFlow(
                optStr(body, "centerUrl"),
                optStr(body, "basePath"),
                optStr(body, "tenantId"),
                optStr(body, "providerId"));
        return new Response(200, "OK", result);
    }

    private Response handleSsoPoll(Map<String, String> query) {
        Map<String, Object> result = ssoLoopbackService.pollFlow(query.get("flowId"));
        return new Response(200, "OK", result);
    }

    private String resolveScopeKey(String explicitScopeKey,
                                   String centerId,
                                   String tenantId,
                                   String projectId,
                                   String workspacePath,
                                   Path activeWorkspace) {
        String explicit = trimToNull(explicitScopeKey);
        if (explicit != null) {
            return explicit;
        }
        String ws = firstNonBlank(trimToNull(workspacePath),
                activeWorkspace == null ? null : activeWorkspace.toString());
        if (trimToNull(centerId) != null && trimToNull(projectId) != null && ws != null) {
            return CenterBindingRegistryStore.buildScopeKey(centerId, tenantId, projectId, ws);
        }
        if (ws != null) {
            CenterBindingRegistryStore.CenterBindingRecord rec = store.findByWorkspacePath(ws);
            if (rec != null) {
                return rec.getScopeKey();
            }
            return CenterBindingRegistryStore.buildScopeKey(null, null, null, ws);
        }
        throw new IllegalArgumentException("scopeKey or workspacePath is required");
    }

    private static List<Map<String, Object>> parseRecordList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (JsonNode item : node) {
            if (item != null && item.isObject()) {
                out.add(toPlainMap(item));
            }
        }
        return out;
    }

    private static Map<String, Object> toPlainMap(JsonNode obj) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        Iterator<Map.Entry<String, JsonNode>> it = obj.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            JsonNode v = e.getValue();
            if (v == null || v.isNull()) {
                m.put(e.getKey(), null);
            } else if (v.isTextual()) {
                m.put(e.getKey(), v.asText());
            } else if (v.isBoolean()) {
                m.put(e.getKey(), Boolean.valueOf(v.booleanValue()));
            } else if (v.isIntegralNumber()) {
                m.put(e.getKey(), Long.valueOf(v.longValue()));
            } else if (v.isFloatingPointNumber()) {
                m.put(e.getKey(), Double.valueOf(v.doubleValue()));
            } else if (v.isObject()) {
                m.put(e.getKey(), toPlainMap(v));
            } else if (v.isArray()) {
                m.put(e.getKey(), readStringList(v));
            }
        }
        return m;
    }

    private static List<String> readStringList(JsonNode node) {
        List<String> out = new ArrayList<String>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode item : node) {
            String v = item == null || item.isNull() ? null : trimToNull(item.asText());
            if (v != null) {
                out.add(v);
            }
        }
        return out;
    }

    private static Response methodNotAllowed(String method, String path) {
        return error(405, "Method Not Allowed", "METHOD_NOT_ALLOWED",
                "Method " + method + " not allowed for " + path);
    }

    private static Response error(int status, String statusText, String code, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("code", code);
        out.put("errorCode", code);
        out.put("error", message == null ? statusText : message);
        out.put("message", message == null ? statusText : message);
        return new Response(status, statusText, out);
    }

    private static String optStr(ObjectNode node, String key) {
        if (node == null || !node.has(key) || node.get(key).isNull()) {
            return null;
        }
        return trimToNull(CliJson.getString(node, key));
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String a, String b) {
        String ta = trimToNull(a);
        return ta != null ? ta : trimToNull(b);
    }
}
