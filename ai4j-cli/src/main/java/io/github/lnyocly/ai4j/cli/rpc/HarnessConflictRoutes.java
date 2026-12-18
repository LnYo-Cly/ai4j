package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.fleet.LeaseEpochFencingSupport;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Authoritative HTTP route handler for {@code POST /harness/conflict/resolve}.
 * Validates conflict IDs and strategies ({@code keep-local}, {@code adopt-remote},
 * {@code merge-fields}), durably applies field/task resolutions to local harness state
 * and persisted {@code <stateDir>/conflicts/*.json} records, and returns structured
 * HTTP 200 / 400 / 404 / 409 / 500 JSON responses without ever swallowing errors.
 */
final class HarnessConflictRoutes {

    static final String STRATEGY_KEEP_LOCAL = "keep-local";
    static final String STRATEGY_ADOPT_REMOTE = "adopt-remote";
    static final String STRATEGY_MERGE_FIELDS = "merge-fields";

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

    private HarnessConflictRoutes() {
    }

    static Response handleResolve(ObjectNode body,
                                  HarnessControlPlaneService controlPlane,
                                  FleetEdgeMultiCenterManager edgeManager) {
        return handleResolveInternal(body, controlPlane,
                edgeManager == null ? java.util.Collections.<FleetEdgeWorkerRunner>emptyList() : edgeManager.listRunners());
    }

    static Response handleResolve(ObjectNode body,
                                  HarnessControlPlaneService controlPlane,
                                  FleetEdgeWorkerRunner edgeRunner) {
        return handleResolveInternal(body, controlPlane,
                edgeRunner == null ? java.util.Collections.<FleetEdgeWorkerRunner>emptyList()
                        : java.util.Collections.singletonList(edgeRunner));
    }

    private static Response handleResolveInternal(ObjectNode body,
                                                   HarnessControlPlaneService controlPlane,
                                                   List<FleetEdgeWorkerRunner> edgeRunners) {
        if (body == null) {
            return error(400, "Bad Request", "INVALID_CONFLICT_REQUEST", null, "Request body is required");
        }
        String conflictId = trimToNull(CliJson.getString(body, "conflictId"));
        if (conflictId == null) {
            return error(400, "Bad Request", "INVALID_CONFLICT_REQUEST", null, "conflictId is required");
        }
        String rawStrategy = firstNonBlank(CliJson.getString(body, "strategy"), CliJson.getString(body, "resolution"));
        String strategy = normalizeStrategy(rawStrategy);
        if (strategy == null) {
            return error(400, "Bad Request", "INVALID_CONFLICT_STRATEGY", conflictId,
                    "strategy must be one of keep-local, adopt-remote, merge-fields");
        }

        ConflictLookup lookup = findConflict(conflictId, controlPlane, edgeRunners);
        if (lookup == null) {
            return error(404, "Not Found", "CONFLICT_NOT_FOUND", conflictId,
                    "Sync conflict not found: " + conflictId);
        }
        if (EdgeFencingConflictSupport.STATUS_RESOLVED.equalsIgnoreCase(lookup.record.getStatus())) {
            return error(409, "Conflict", "CONFLICT_ALREADY_RESOLVED", conflictId,
                    "Sync conflict already resolved: " + conflictId);
        }

        Map<String, Object> appliedFields = new LinkedHashMap<String, Object>();
        String validationError = extractAppliedFields(strategy, body, lookup.record, appliedFields);
        if (validationError != null) {
            return error(400, "Bad Request", "FIELD_DECISIONS_INVALID", conflictId, validationError);
        }

        String taskId = firstNonBlank(CliJson.getString(body, "taskId"), lookup.record.getTaskId());
        String reason = firstNonBlank(CliJson.getString(body, "reason"),
                "Resolved conflict " + conflictId + " with strategy " + strategy);
        String branch = firstNonBlank(CliJson.getString(body, "branch"),
                STRATEGY_ADOPT_REMOTE.equals(strategy) ? lookup.record.getRemoteBranch() : lookup.record.getLocalBranch());
        long projectedEventSeq = readOptionalLong(body, "projectedEventSeq", -1L);
        long now = HarnessSupport.now();

        try {
            long durableEventSeq = applyToHarnessState(
                    controlPlane, conflictId, taskId, strategy, reason, branch, appliedFields, lookup.record, now);

            boolean projectionLags = LeaseEpochFencingSupport.SYNC_STATE_ACCEPTED_SYNCING.equals(
                    LeaseEpochFencingSupport.evaluateSyncState(durableEventSeq, projectedEventSeq))
                    || hasPendingAcceptedSyncingOutbox(edgeRunners, lookup.record);

            String targetStatus = projectionLags
                    ? EdgeFencingConflictSupport.STATUS_ACCEPTED_SYNCING
                    : EdgeFencingConflictSupport.STATUS_RESOLVED;

            EdgeFencingConflictSupport.EdgeSyncConflictRecord persisted = lookup.store.updateResolution(
                    conflictId, targetStatus, strategy, appliedFields, reason, durableEventSeq, now);
            if (persisted == null) {
                return error(404, "Not Found", "CONFLICT_NOT_FOUND", conflictId,
                        "Sync conflict vanished during resolution: " + conflictId);
            }

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("resolved", Boolean.valueOf(!projectionLags));
            out.put("status", projectionLags ? "accepted_syncing" : "resolved");
            out.put("acceptedSyncing", Boolean.valueOf(projectionLags));
            out.put("conflictId", conflictId);
            out.put("strategy", strategy);
            out.put("resolution", strategy);
            out.put("taskId", taskId);
            out.put("branch", branch);
            out.put("appliedFields", appliedFields);
            out.put("durableEventSeq", Long.valueOf(durableEventSeq));
            if (projectionLags) {
                out.put("acceptedEventSeq", Long.valueOf(durableEventSeq));
            }
            out.put("localWorkPreserved", Boolean.valueOf(persisted.isLocalWorkPreserved()));
            out.put("conflictStatus", persisted.getStatus());
            out.put("resolvedAtEpochMs", Long.valueOf(persisted.getResolvedAtEpochMs()));
            return new Response(200, "OK", out);
        } catch (HarnessConflictException ex) {
            return error(409, "Conflict",
                    firstNonBlank(ex.getErrorCode(), "CONFLICT_RESOLUTION_CONFLICT"), conflictId, safeMessage(ex));
        } catch (Exception ex) {
            return error(500, "Internal Server Error", "CONFLICT_RESOLUTION_FAILED", conflictId, safeMessage(ex));
        }
    }

    private static ConflictLookup findConflict(String conflictId,
                                               HarnessControlPlaneService controlPlane,
                                               List<FleetEdgeWorkerRunner> edgeRunners) {
        List<EdgeFencingConflictSupport.ConflictStore> stores = new ArrayList<EdgeFencingConflictSupport.ConflictStore>();
        if (edgeRunners != null) {
            for (FleetEdgeWorkerRunner edgeRunner : edgeRunners) {
                if (edgeRunner != null && edgeRunner.getConflictStore() != null && !stores.contains(edgeRunner.getConflictStore())) {
                    stores.add(edgeRunner.getConflictStore());
                }
            }
        }
        if (controlPlane != null && controlPlane.getWorkspacePath() != null) {
            Path wsHarnessDir = controlPlane.getWorkspacePath().toAbsolutePath().normalize()
                    .resolve(".ai4j").resolve("harness");
            stores.add(new EdgeFencingConflictSupport.ConflictStore(wsHarnessDir));
        }
        for (EdgeFencingConflictSupport.ConflictStore store : stores) {
            EdgeFencingConflictSupport.EdgeSyncConflictRecord found = store.find(conflictId);
            if (found != null) {
                return new ConflictLookup(store, found);
            }
        }
        return null;
    }

    private static String extractAppliedFields(String strategy,
                                               ObjectNode body,
                                               EdgeFencingConflictSupport.EdgeSyncConflictRecord record,
                                               Map<String, Object> appliedFields) {
        if (STRATEGY_MERGE_FIELDS.equals(strategy)) {
            JsonNode decisionsNode = body.get("fieldDecisions");
            if (decisionsNode == null || !decisionsNode.isObject() || decisionsNode.size() == 0) {
                return "fieldDecisions must be a non-empty object for merge-fields";
            }
            Iterator<Map.Entry<String, JsonNode>> it = decisionsNode.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                String fieldName = trimToNull(entry.getKey());
                JsonNode valNode = entry.getValue();
                if (fieldName == null || valNode == null || valNode.isNull()) {
                    return "Invalid fieldDecisions entry for field: " + entry.getKey();
                }
                if (valNode.isObject()) {
                    String choice = trimToNull(CliJson.getString((ObjectNode) valNode, "choice"));
                    if (choice != null && !isValidFieldChoice(choice)) {
                        return "Unsupported choice '" + choice + "' for field '" + fieldName + "'";
                    }
                    if (valNode.has("value") && !valNode.get("value").isNull()) {
                        appliedFields.put(fieldName, unwrapJsonValue(valNode.get("value")));
                    } else if ("local".equalsIgnoreCase(choice) || "remote".equalsIgnoreCase(choice)) {
                        Object resolved = lookupFieldConflictValue(record, fieldName, "local".equalsIgnoreCase(choice));
                        if (resolved == null) {
                            return "No value provided or recorded for field '" + fieldName + "' (" + choice + ")";
                        }
                        appliedFields.put(fieldName, resolved);
                    } else {
                        return "fieldDecisions." + fieldName + " requires a value or local/remote choice";
                    }
                } else if (valNode.isValueNode()) {
                    appliedFields.put(fieldName, unwrapJsonValue(valNode));
                } else {
                    return "Unsupported fieldDecisions payload for field: " + fieldName;
                }
            }
            return null;
        }
        boolean preferLocal = STRATEGY_KEEP_LOCAL.equals(strategy);
        if (record.getFieldConflicts() != null) {
            for (Map<String, Object> fc : record.getFieldConflicts()) {
                if (fc == null) {
                    continue;
                }
                String fieldName = firstNonBlank(asString(fc.get("field")), asString(fc.get("fieldPath")));
                if (fieldName == null) {
                    continue;
                }
                Object val = preferLocal ? fc.get("localValue")
                        : (fc.containsKey("remoteValue") ? fc.get("remoteValue") : fc.get("centerValue"));
                if (val != null) {
                    appliedFields.put(fieldName, val);
                }
            }
        }
        return null;
    }

    private static long applyToHarnessState(HarnessControlPlaneService controlPlane,
                                            final String conflictId,
                                            final String taskId,
                                            final String strategy,
                                            final String reason,
                                            final String branch,
                                            final Map<String, Object> appliedFields,
                                            final EdgeFencingConflictSupport.EdgeSyncConflictRecord record,
                                            final long now) {
        if (controlPlane == null || controlPlane.getGateway() == null) {
            return Math.max(0L, record.getAcceptedEventSeq());
        }
        if (EdgeFencingConflictSupport.STATUS_ACCEPTED_SYNCING.equals(record.getStatus())
                && record.getAcceptedEventSeq() > 0L) {
            return record.getAcceptedEventSeq();
        }
        HarnessCommandGateway gateway = controlPlane.getGateway();
        Long seq = gateway.incrementalStore().inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Long>() {
            @Override
            public Long execute(HarnessIncrementalStore.WriteContext ctx) {
                long entityVersion = 1L;
                if (taskId != null) {
                    TaskRecord task = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, taskId, TaskRecord.class);
                    if (task != null) {
                        if (task.getMetadata() == null) {
                            task.setMetadata(new LinkedHashMap<String, Object>());
                        }
                        for (Map.Entry<String, Object> entry : appliedFields.entrySet()) {
                            String field = entry.getKey();
                            Object val = entry.getValue();
                            if ("title".equals(field) && val != null) {
                                task.setTitle(String.valueOf(val));
                            } else if ("goal".equals(field) && val != null) {
                                task.setGoal(String.valueOf(val));
                            } else if ("plan".equals(field) && val != null) {
                                task.setPlan(String.valueOf(val));
                            } else {
                                task.getMetadata().put(field, val);
                            }
                        }
                        Map<String, Object> resolutionAudit = new LinkedHashMap<String, Object>();
                        resolutionAudit.put("conflictId", conflictId);
                        resolutionAudit.put("strategy", strategy);
                        resolutionAudit.put("reason", reason);
                        if (branch != null) {
                            resolutionAudit.put("branch", branch);
                        }
                        resolutionAudit.put("appliedFields", new LinkedHashMap<String, Object>(appliedFields));
                        resolutionAudit.put("resolvedAtEpochMs", Long.valueOf(now));
                        resolutionAudit.put("localWorkPreserved", Boolean.valueOf(record.isLocalWorkPreserved()));
                        task.getMetadata().put("lastConflictResolution", resolutionAudit);
                        if (TaskStatus.BLOCKED.equals(task.getStatus())) {
                            task.setStatus(TaskStatus.ACTIVE);
                            task.setBlockedReason(null);
                        }
                        task.setUpdatedAtEpochMs(now);
                        long nextVersion = Math.max(1L, task.getVersion()) + 1L;
                        task.setVersion(nextVersion);
                        entityVersion = nextVersion;
                        ctx.upsertEntity(HarnessEntityIndex.fromTask(ctx.getTenantId(), ctx.getHarnessId(), task));
                    }
                }
                Map<String, Object> eventPayload = new LinkedHashMap<String, Object>();
                eventPayload.put("conflictId", conflictId);
                eventPayload.put("taskId", taskId);
                eventPayload.put("strategy", strategy);
                eventPayload.put("reason", reason);
                if (branch != null) {
                    eventPayload.put("branch", branch);
                }
                eventPayload.put("appliedFields", new LinkedHashMap<String, Object>(appliedFields));
                eventPayload.put("localWorkPreserved", Boolean.valueOf(record.isLocalWorkPreserved()));
                io.github.lnyocly.ai4j.harness.HarnessActor fallbackOwner =
                        io.github.lnyocly.ai4j.harness.HarnessActor.owner("owner");
                String resolvedActor = HarnessSupport.actorKey(
                        DaemonAuthContext.resolveCurrentActor(fallbackOwner),
                        fallbackOwner);
                HarnessEventRecord appended = ctx.appendEvent(
                        "fleet.conflict_resolved",
                        taskId != null ? "TASK" : "CONFLICT",
                        taskId != null ? taskId : conflictId,
                        entityVersion,
                        resolvedActor,
                        eventPayload,
                        null,
                        "conflict-resolve:" + conflictId
                );
                return Long.valueOf(appended == null ? ctx.currentHeadSeq() : appended.getSeq());
            }
        });
        return seq == null ? 0L : seq.longValue();
    }

    private static boolean hasPendingAcceptedSyncingOutbox(List<FleetEdgeWorkerRunner> edgeRunners,
                                                           EdgeFencingConflictSupport.EdgeSyncConflictRecord record) {
        if (edgeRunners == null || record == null) {
            return false;
        }
        for (FleetEdgeWorkerRunner edgeRunner : edgeRunners) {
            if (edgeRunner == null) {
                continue;
            }
            for (EdgeOutcomeOutbox.OutboxEntry entry : edgeRunner.listAcceptedSyncingEntries()) {
                if (entry == null) {
                    continue;
                }
                if (record.getIdempotencyKey() != null && record.getIdempotencyKey().equals(entry.getIdempotencyKey())) {
                    return true;
                }
                if (record.getExecutionId() != null && record.getExecutionId().equals(entry.getExecutionId())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object lookupFieldConflictValue(EdgeFencingConflictSupport.EdgeSyncConflictRecord record,
                                                   String fieldName,
                                                   boolean local) {
        if (record == null || record.getFieldConflicts() == null) {
            return null;
        }
        for (Map<String, Object> fc : record.getFieldConflicts()) {
            if (fc == null) {
                continue;
            }
            String candidate = firstNonBlank(asString(fc.get("field")), asString(fc.get("fieldPath")));
            if (fieldName.equals(candidate)) {
                return local ? fc.get("localValue")
                        : (fc.containsKey("remoteValue") ? fc.get("remoteValue") : fc.get("centerValue"));
            }
        }
        return null;
    }

    private static Response error(int status, String statusText, String errorCode, String conflictId, String message) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("resolved", Boolean.FALSE);
        payload.put("status", "failed");
        payload.put("errorCode", errorCode);
        if (conflictId != null) {
            payload.put("conflictId", conflictId);
        }
        payload.put("error", message);
        payload.put("message", message);
        return new Response(status, statusText, payload);
    }

    private static String normalizeStrategy(String raw) {
        if (raw == null) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (STRATEGY_KEEP_LOCAL.equals(norm) || STRATEGY_ADOPT_REMOTE.equals(norm) || STRATEGY_MERGE_FIELDS.equals(norm)) {
            return norm;
        }
        return null;
    }

    private static boolean isValidFieldChoice(String choice) {
        String norm = choice.trim().toLowerCase(Locale.ROOT);
        return "local".equals(norm) || "remote".equals(norm) || "custom".equals(norm);
    }

    private static Object unwrapJsonValue(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isTextual()) return node.asText();
        if (node.isBoolean()) return Boolean.valueOf(node.booleanValue());
        if (node.isIntegralNumber()) return Long.valueOf(node.longValue());
        if (node.isFloatingPointNumber()) return Double.valueOf(node.doubleValue());
        return node.asText();
    }

    private static long readOptionalLong(ObjectNode body, String field, long fallback) {
        if (body == null || !body.has(field) || body.get(field).isNull()) {
            return fallback;
        }
        JsonNode node = body.get(field);
        if (node.isNumber()) {
            return node.longValue();
        }
        try {
            return Long.parseLong(node.asText().trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String a, String b) {
        String ta = trimToNull(a);
        return ta != null ? ta : trimToNull(b);
    }

    private static String asString(Object val) {
        return val == null ? null : String.valueOf(val);
    }

    private static String safeMessage(Throwable ex) {
        return ex == null || ex.getMessage() == null || ex.getMessage().trim().isEmpty()
                ? (ex == null ? "Conflict resolution failed" : ex.getClass().getSimpleName())
                : ex.getMessage().trim();
    }

    private static final class ConflictLookup {
        final EdgeFencingConflictSupport.ConflictStore store;
        final EdgeFencingConflictSupport.EdgeSyncConflictRecord record;

        ConflictLookup(EdgeFencingConflictSupport.ConflictStore store,
                       EdgeFencingConflictSupport.EdgeSyncConflictRecord record) {
            this.store = store;
            this.record = record;
        }
    }
}
