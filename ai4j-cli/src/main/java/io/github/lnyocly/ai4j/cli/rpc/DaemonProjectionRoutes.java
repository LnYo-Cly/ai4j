package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.BlockerExplanation;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.docsync.DocSyncGuard;
import io.github.lnyocly.ai4j.harness.docsync.DocSyncRecord;
import io.github.lnyocly.ai4j.harness.docsync.DocSyncService;
import io.github.lnyocly.ai4j.harness.projection.AttentionSummary;
import io.github.lnyocly.ai4j.harness.projection.CapabilityAvailability;
import io.github.lnyocly.ai4j.harness.projection.DossierSlotRecord;
import io.github.lnyocly.ai4j.harness.projection.DossierSynthesisService;
import io.github.lnyocly.ai4j.harness.projection.EvidenceViewModel;
import io.github.lnyocly.ai4j.harness.projection.FleetViewModel;
import io.github.lnyocly.ai4j.harness.projection.HarnessProjectionService;
import io.github.lnyocly.ai4j.harness.projection.NeedsYouItem;
import io.github.lnyocly.ai4j.harness.projection.TaskViewModel;
import io.github.lnyocly.ai4j.harness.projection.WorkViewModel;
import io.github.lnyocly.ai4j.harness.projection.WorkerViewModel;
import io.github.lnyocly.ai4j.harness.runtime.HostingCredentialRef;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeInstanceRecord;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeInstanceRegistryService;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeIsolationMode;
import io.github.lnyocly.ai4j.harness.runtime.RuntimePermissionMode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Native Harness HTTP routes for projections, attention, dossier synthesis, capability
 * evaluation, blocker explanation, and first-class runtime instance registry.
 */
final class DaemonProjectionRoutes {

    static final String PATH_PROJ_TASKS = "/harness/projections/tasks";
    static final String PATH_PROJ_WORKS = "/harness/projections/works";
    static final String PATH_PROJ_WORKERS = "/harness/projections/workers";
    static final String PATH_PROJ_FLEET = "/harness/projections/fleet";
    static final String PATH_PROJ_EVIDENCE = "/harness/projections/evidence";
    static final String PATH_ATTENTION = "/harness/attention";
    static final String PATH_DOSSIER = "/harness/dossier";
    static final String PATH_DOSSIER_SLOT = "/harness/dossier/slot";
    static final String PATH_CAPABILITIES = "/harness/capabilities";
    static final String PATH_EXPLAIN = "/harness/explain";
    static final String PATH_RUNTIME_INSTANCES = "/harness/runtime-instances";
    static final String PATH_RUNTIME_INSTANCES_REGISTER = "/harness/runtime-instances/register";
    static final String PATH_RUNTIME_INSTANCES_HEARTBEAT = "/harness/runtime-instances/heartbeat";
    static final String PATH_RUNTIME_INSTANCES_DEREGISTER = "/harness/runtime-instances/deregister";

    private DaemonProjectionRoutes() {
    }

    static boolean matches(String method, String path) {
        if (PATH_EXPLAIN.equals(path)) {
            // Preserve existing POST /harness/explain RPC route untouched; handle GET here.
            return "GET".equals(method);
        }
        return PATH_PROJ_TASKS.equals(path)
                || PATH_PROJ_WORKS.equals(path)
                || PATH_PROJ_WORKERS.equals(path)
                || PATH_PROJ_FLEET.equals(path)
                || PATH_PROJ_EVIDENCE.equals(path)
                || PATH_ATTENTION.equals(path)
                || PATH_DOSSIER.equals(path)
                || PATH_DOSSIER_SLOT.equals(path)
                || PATH_CAPABILITIES.equals(path)
                || PATH_RUNTIME_INSTANCES.equals(path)
                || PATH_RUNTIME_INSTANCES_REGISTER.equals(path)
                || PATH_RUNTIME_INSTANCES_HEARTBEAT.equals(path)
                || PATH_RUNTIME_INSTANCES_DEREGISTER.equals(path);
    }

    static DaemonNativeHaRoutes.Response handleHttp(String method,
                                                    String path,
                                                    Map<String, String> query,
                                                    ObjectNode body,
                                                    DaemonAuthContext authCtx,
                                                    HarnessControlPlaneService controlPlane,
                                                    LongSupplier clockEpochMs) {
        if (controlPlane == null || controlPlane.getGateway() == null) {
            return DaemonNativeHaRoutes.error(503, "Service Unavailable",
                    "CONTROL_PLANE_UNAVAILABLE", "Control plane not initialized");
        }
        HarnessCommandGateway gateway = controlPlane.getGateway();
        String scope = DaemonNativeHaRoutes.firstNonBlank(
                DaemonNativeHaRoutes.queryParam(query, "scope"),
                DaemonNativeHaRoutes.queryParam(query, "scopeKey"));

        if (PATH_PROJ_TASKS.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            List<TaskViewModel> tasks = new HarnessProjectionService(gateway).listTasks(scope, authCtx.getActor());
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("tasks", HarnessJson.convert(tasks, Object.class));
            out.put("count", Integer.valueOf(tasks.size()));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_PROJ_WORKS.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            List<WorkViewModel> works = new HarnessProjectionService(gateway).listWorks(scope, authCtx.getActor());
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("works", HarnessJson.convert(works, Object.class));
            out.put("count", Integer.valueOf(works.size()));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_PROJ_WORKERS.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            List<WorkerViewModel> workers = new HarnessProjectionService(gateway).listWorkers(scope);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("workers", HarnessJson.convert(workers, Object.class));
            out.put("count", Integer.valueOf(workers.size()));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_PROJ_FLEET.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            FleetViewModel fleet = new HarnessProjectionService(gateway).projectFleet(scope);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("fleet", HarnessJson.convert(fleet, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_PROJ_EVIDENCE.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            String taskId = DaemonNativeHaRoutes.queryParam(query, "taskId");
            List<EvidenceViewModel> evidence = new HarnessProjectionService(gateway).listEvidence(scope, taskId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("evidence", HarnessJson.convert(evidence, Object.class));
            out.put("count", Integer.valueOf(evidence.size()));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_ATTENTION.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            HarnessProjectionService proj = new HarnessProjectionService(gateway);
            AttentionSummary summary = proj.summarizeAttention(scope);
            List<NeedsYouItem> needsYou = proj.projectNeedsYou(scope);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("summary", HarnessJson.convert(summary, Object.class));
            out.put("needsYou", HarnessJson.convert(needsYou, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_DOSSIER.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            long cursor = DaemonNativeHaRoutes.queryParam(query, "cursor") != null
                    ? DaemonNativeHaRoutes.parseQueryLong(query, "cursor", 0L)
                    : DaemonNativeHaRoutes.parseQueryLong(query, "afterWatermark", 0L);
            int limit = DaemonNativeHaRoutes.parseQueryInt(query, "limit", DossierSynthesisService.DEFAULT_PAGE_LIMIT);
            boolean includeHistorical = Boolean.parseBoolean(
                    DaemonNativeHaRoutes.queryParam(query, "includeHistorical"));
            DossierSynthesisService dossier = new DossierSynthesisService(gateway);
            List<DossierSlotRecord> slots = dossier.listSlots(scope);
            DossierSynthesisService.DossierSourcePage sources =
                    dossier.pageSources(scope, cursor, limit, includeHistorical);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("slots", HarnessJson.convert(slots, Object.class));
            out.put("sources", HarnessJson.convert(sources, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_DOSSIER_SLOT.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            return handleUpsertDossierSlot(body, authCtx, controlPlane, gateway, clockEpochMs);
        }
        if (PATH_CAPABILITIES.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            String taskId = DaemonNativeHaRoutes.queryParam(query, "taskId");
            if (taskId == null) {
                throw new IllegalArgumentException("Query parameter 'taskId' is required");
            }
            DocSyncGuard guard = DaemonNativeHaRoutes.docSyncGuardForWorkspace(controlPlane.getWorkspacePath());
            boolean gitLocked = guard.isGitLocked(controlPlane.getWorkspacePath());
            boolean hasDocConflicts = hasOpenDocConflicts(new DocSyncService(gateway, guard));
            List<CapabilityAvailability> capabilities = new HarnessProjectionService(gateway)
                    .evaluateTaskCapabilities(taskId, authCtx.getActor(), gitLocked, hasDocConflicts);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("taskId", taskId);
            out.put("capabilities", HarnessJson.convert(capabilities, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_EXPLAIN.equals(path)) {
            String ref = DaemonNativeHaRoutes.firstNonBlank(
                    DaemonNativeHaRoutes.queryParam(query, "ref"),
                    DaemonNativeHaRoutes.queryParam(query, "entityRef"));
            if (ref == null) {
                throw new IllegalArgumentException("Query parameter 'ref' is required");
            }
            BlockerExplanation explanation = new HarnessProjectionService(gateway).explainBlocker(ref);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ref", ref);
            out.put("explanation", HarnessJson.convert(explanation, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_RUNTIME_INSTANCES.equals(path)) {
            if (!"GET".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            String rawStatus = DaemonNativeHaRoutes.queryParam(query, "status");
            RuntimeInstanceRecord.Status status = parseRuntimeStatus(rawStatus);
            List<RuntimeInstanceRecord> instances = new RuntimeInstanceRegistryService(gateway)
                    .listInstances(scope, status);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("instances", HarnessJson.convert(instances, Object.class));
            out.put("count", Integer.valueOf(instances.size()));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_RUNTIME_INSTANCES_REGISTER.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            DaemonNativeHaRoutes.requireOwner(authCtx, path);
            RuntimeInstanceRecord record = parseRuntimeInstanceBody(body, controlPlane.getScopeKey());
            RuntimeInstanceRecord registered = new RuntimeInstanceRegistryService(gateway)
                    .registerInstance(record, authCtx.getActor());
            controlPlane.notifyExternalStateChanged();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("instance", HarnessJson.convert(registered, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_RUNTIME_INSTANCES_HEARTBEAT.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            if (body == null) {
                throw new IllegalArgumentException("JSON body is required");
            }
            String instanceId = DaemonNativeHaRoutes.optStr(body, "instanceId");
            int activeExecutions = DaemonNativeHaRoutes.optInt(body, "activeExecutions", 0);
            String statusRaw = DaemonNativeHaRoutes.firstNonBlank(
                    DaemonNativeHaRoutes.optStr(body, "status"),
                    DaemonNativeHaRoutes.optStr(body, "statusOverride"));
            RuntimeInstanceRecord.Status statusOverride = parseRuntimeStatus(statusRaw);
            if (statusOverride == RuntimeInstanceRecord.Status.DEREGISTERED) {
                if (!authCtx.isOwner()) {
                    throw new HarnessAuthorizationException(
                            HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                            "Forbidden: deregistering a runtime instance requires local owner credential; use POST "
                                    + PATH_RUNTIME_INSTANCES_DEREGISTER);
                }
                throw new IllegalArgumentException(
                        "Cannot set status=DEREGISTERED via heartbeat; use POST "
                                + PATH_RUNTIME_INSTANCES_DEREGISTER);
            }
            RuntimeInstanceRecord updated = new RuntimeInstanceRegistryService(gateway)
                    .heartbeat(instanceId, activeExecutions, statusOverride, authCtx.getActor());
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("instance", HarnessJson.convert(updated, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        if (PATH_RUNTIME_INSTANCES_DEREGISTER.equals(path)) {
            if (!"POST".equals(method)) return DaemonNativeHaRoutes.methodNotAllowed(method, path);
            DaemonNativeHaRoutes.requireOwner(authCtx, path);
            if (body == null) {
                throw new IllegalArgumentException("JSON body is required");
            }
            String instanceId = DaemonNativeHaRoutes.optStr(body, "instanceId");
            String reason = DaemonNativeHaRoutes.optStr(body, "reason");
            RuntimeInstanceRecord deregistered = new RuntimeInstanceRegistryService(gateway)
                    .deregisterInstance(instanceId, reason, authCtx.getActor());
            controlPlane.notifyExternalStateChanged();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("instance", HarnessJson.convert(deregistered, Object.class));
            return DaemonNativeHaRoutes.ok(out);
        }
        return DaemonNativeHaRoutes.error(404, "Not Found", "ROUTE_NOT_FOUND",
                "Unknown projection route: " + method + " " + path);
    }

    private static DaemonNativeHaRoutes.Response handleUpsertDossierSlot(ObjectNode body,
                                                                         DaemonAuthContext authCtx,
                                                                         HarnessControlPlaneService controlPlane,
                                                                         HarnessCommandGateway gateway,
                                                                         LongSupplier clockEpochMs) {
        if (body == null) {
            throw new IllegalArgumentException("JSON body is required for dossier slot upsert");
        }
        String slotId = DaemonNativeHaRoutes.optStr(body, "slotId");
        String scopeKey = DaemonNativeHaRoutes.firstNonBlank(
                DaemonNativeHaRoutes.optStr(body, "scopeKey"),
                DaemonNativeHaRoutes.optStr(body, "scope"),
                controlPlane.getScopeKey());
        String workId = DaemonNativeHaRoutes.optStr(body, "workId");
        String taskId = DaemonNativeHaRoutes.optStr(body, "taskId");
        String title = DaemonNativeHaRoutes.optStr(body, "title");
        String slotKey = DaemonNativeHaRoutes.firstNonBlank(
                DaemonNativeHaRoutes.optStr(body, "slotKey"),
                title,
                slotId);
        if (slotKey == null) {
            throw new IllegalArgumentException("title or slotKey is required");
        }
        String contentMarkdown = DaemonNativeHaRoutes.optRawStr(body, "contentMarkdown");
        if (contentMarkdown == null) {
            contentMarkdown = DaemonNativeHaRoutes.optRawStr(body, "summary");
        }
        if (contentMarkdown == null) {
            throw new IllegalArgumentException("summary or contentMarkdown is required");
        }
        Set<String> mergedRefs = new LinkedHashSet<String>();
        mergedRefs.addAll(DaemonNativeHaRoutes.optStringList(body, "sourceRefs"));
        mergedRefs.addAll(DaemonNativeHaRoutes.optStringList(body, "sourceEntityRefs"));
        mergedRefs.addAll(DaemonNativeHaRoutes.optStringList(body, "citations"));

        DossierSynthesisService dossier = new DossierSynthesisService(gateway);
        Long explicitExpected = DaemonNativeHaRoutes.optLongObj(body, "expectedWatermark");
        long expectedWatermark;
        if (explicitExpected != null) {
            expectedWatermark = explicitExpected.longValue();
        } else if (slotId != null) {
            DossierSlotRecord existing = dossier.getSlot(slotId);
            expectedWatermark = existing == null ? 0L : existing.getWatermark();
        } else {
            expectedWatermark = 0L;
        }
        Long explicitNew = DaemonNativeHaRoutes.optLongObj(body, "newWatermark");
        if (explicitNew == null) {
            explicitNew = DaemonNativeHaRoutes.optLongObj(body, "watermark");
        }
        long nowMs = clockEpochMs == null ? System.currentTimeMillis() : clockEpochMs.getAsLong();
        long newWatermark = explicitNew != null ? explicitNew.longValue() : Math.max(expectedWatermark + 1L, nowMs);

        DossierSlotRecord slot = dossier.upsertSlot(
                slotId,
                scopeKey,
                workId,
                taskId,
                slotKey,
                title,
                expectedWatermark,
                newWatermark,
                contentMarkdown,
                new ArrayList<String>(mergedRefs),
                authCtx.getActor()
        );
        controlPlane.notifyExternalStateChanged();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("slot", HarnessJson.convert(slot, Object.class));
        return DaemonNativeHaRoutes.ok(out);
    }

    private static boolean hasOpenDocConflicts(DocSyncService docSyncService) {
        List<DocSyncRecord> records = docSyncService.listDocSyncRecords(null);
        for (DocSyncRecord rec : records) {
            if (rec != null && (rec.getStatus() == DocSyncRecord.Status.CONFLICT
                    || rec.getStatus() == DocSyncRecord.Status.FRONTMATTER_VIOLATION)) {
                return true;
            }
        }
        return false;
    }

    private static RuntimeInstanceRecord.Status parseRuntimeStatus(String raw) {
        String clean = DaemonNativeHaRoutes.trimToNull(raw);
        if (clean == null) {
            return null;
        }
        try {
            return RuntimeInstanceRecord.Status.valueOf(clean.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Unsupported runtime instance status: " + clean, ex);
        }
    }

    private static RuntimeInstanceRecord parseRuntimeInstanceBody(ObjectNode body, String defaultScopeKey) {
        if (body == null) {
            throw new IllegalArgumentException("JSON body is required to register a runtime instance");
        }
        RuntimePermissionMode permissionMode = null;
        String permRaw = DaemonNativeHaRoutes.optStr(body, "permissionMode");
        if (permRaw != null) {
            try {
                permissionMode = RuntimePermissionMode.valueOf(permRaw.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Unsupported permissionMode: " + permRaw, ex);
            }
        }
        RuntimeIsolationMode isolationMode = null;
        String isoRaw = DaemonNativeHaRoutes.optStr(body, "isolationMode");
        if (isoRaw != null) {
            try {
                isolationMode = RuntimeIsolationMode.valueOf(isoRaw.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Unsupported isolationMode: " + isoRaw, ex);
            }
        }
        HostingCredentialRef credentialRef = null;
        JsonNode credNode = body.get("hostingCredential");
        if (credNode != null && credNode.isObject()) {
            credentialRef = HarnessJson.fromJson(CliJson.toJson(credNode), HostingCredentialRef.class);
        }
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        JsonNode metaNode = body.get("metadata");
        if (metaNode != null && metaNode.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = metaNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                metadata.put(entry.getKey(), HarnessJson.parseAny(CliJson.toJson(entry.getValue())));
            }
        }
        return RuntimeInstanceRecord.builder()
                .instanceId(DaemonNativeHaRoutes.optStr(body, "instanceId"))
                .scopeKey(DaemonNativeHaRoutes.firstNonBlank(
                        DaemonNativeHaRoutes.optStr(body, "scopeKey"),
                        DaemonNativeHaRoutes.optStr(body, "scope"),
                        defaultScopeKey))
                .nodeId(DaemonNativeHaRoutes.optStr(body, "nodeId"))
                .displayName(DaemonNativeHaRoutes.optStr(body, "displayName"))
                .runtimeKind(DaemonNativeHaRoutes.optStr(body, "runtimeKind"))
                .model(DaemonNativeHaRoutes.optStr(body, "model"))
                .endpointUrl(DaemonNativeHaRoutes.optStr(body, "endpointUrl"))
                .status(parseRuntimeStatus(DaemonNativeHaRoutes.optStr(body, "status")))
                .permissionMode(permissionMode)
                .isolationMode(isolationMode)
                .hostingCredential(credentialRef)
                .maxConcurrentExecutions(DaemonNativeHaRoutes.optInt(body, "maxConcurrentExecutions", 1))
                .activeExecutions(DaemonNativeHaRoutes.optInt(body, "activeExecutions", 0))
                .tags(DaemonNativeHaRoutes.optStringList(body, "tags"))
                .allowedAgents(DaemonNativeHaRoutes.optStringList(body, "allowedAgents"))
                .metadata(metadata)
                .build();
    }
}
