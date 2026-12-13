package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionContext;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Zero-migration {@code primarySessionId} metadata helpers for {@link HarnessControlPlaneService}
 * and {@link MultiWorkspaceInboxAggregator}. Stores the optional originating session ID inside
 * {@link TaskRecord#getMetadata()} under key {@value #METADATA_KEY} without DB schema changes.
 */
final class HarnessPrimarySessionSupport {

    static final String METADATA_KEY = "primarySessionId";

    private HarnessPrimarySessionSupport() {
    }

    static Map<String, Object> buildTaskMetadata(ObjectNode params,
                                                 Supplier<String> sessionIdSupplier,
                                                 boolean allowFallback) {
        Map<String, Object> meta = extractMetadataObject(params);
        if (params != null && params.has(METADATA_KEY)) {
            String explicit = optStr(params, METADATA_KEY);
            if (explicit != null) {
                meta.put(METADATA_KEY, explicit);
            } else {
                meta.remove(METADATA_KEY);
            }
            return meta;
        }
        if (meta.containsKey(METADATA_KEY)) {
            String nested = extractPrimarySessionId(meta);
            if (nested != null) {
                meta.put(METADATA_KEY, nested);
            } else {
                meta.remove(METADATA_KEY);
            }
            return meta;
        }
        if (allowFallback && sessionIdSupplier != null) {
            String fallback = trimToNull(sessionIdSupplier.get());
            if (fallback != null) {
                meta.put(METADATA_KEY, fallback);
            }
        }
        return meta;
    }

    static String resolveExplicitPrimarySessionId(ObjectNode params) {
        if (params == null) {
            return null;
        }
        if (params.has(METADATA_KEY)) {
            return optStr(params, METADATA_KEY);
        }
        JsonNode metaNode = params.get("metadata");
        if (metaNode != null && metaNode.isObject() && metaNode.has(METADATA_KEY)) {
            return optStr((ObjectNode) metaNode, METADATA_KEY);
        }
        return null;
    }

    static boolean hasExplicitPrimarySessionField(ObjectNode params) {
        if (params == null) {
            return false;
        }
        if (params.has(METADATA_KEY)) {
            return true;
        }
        JsonNode metaNode = params.get("metadata");
        return metaNode != null && metaNode.isObject() && metaNode.has(METADATA_KEY);
    }

    static TaskRecord bindPrimarySessionIfRequested(HarnessCommandGateway gateway,
                                                    String taskId,
                                                    ObjectNode params,
                                                    HarnessActor actor) {
        String cleanTaskId = trimToNull(taskId);
        String requested = resolveExplicitPrimarySessionId(params);
        if (gateway == null || cleanTaskId == null || requested == null) {
            return null;
        }
        TaskRecord existing = gateway.getTask(cleanTaskId);
        if (existing == null) {
            return null;
        }
        if (requested.equals(extractPrimarySessionId(existing))) {
            SessionMetadataStore.linkTaskForScope(existing.getScopeKey(), requested, cleanTaskId);
            return existing;
        }
        Map<String, Object> merged = copyMetadata(existing.getMetadata());
        merged.put(METADATA_KEY, requested);
        TaskRecord updated = gateway.updateTask(cleanTaskId, null, null, null, merged, actor);
        SessionMetadataStore.linkTaskForScope(existing.getScopeKey(), requested, cleanTaskId);
        return updated;
    }

    static void bindToolCreatedTaskSession(HarnessCommandGateway gateway,
                                           AgentToolCall call,
                                           String output,
                                           HarnessExecutionContext ctx) {
        if (gateway == null || call == null || ctx == null || !HarnessToolNames.TASK_MANAGE.equals(call.getName())) {
            return;
        }
        String sessionId = trimToNull(ctx.getSessionId());
        if (sessionId == null) {
            return;
        }
        ObjectNode args = CliJson.parseObjectOrNull(call.getArguments());
        if (args == null || !"create".equalsIgnoreCase(optStr(args, "operation"))) {
            return;
        }
        if (hasExplicitPrimarySessionField(args)) {
            return;
        }
        ObjectNode outObj = CliJson.parseObjectOrNull(output);
        String taskId = optStr(outObj, "taskId");
        if (taskId == null) {
            return;
        }
        TaskRecord task = gateway.getTask(taskId);
        if (task == null) {
            return;
        }
        String existingPrimary = extractPrimarySessionId(task);
        if (existingPrimary != null) {
            SessionMetadataStore.linkTaskForScope(task.getScopeKey(), existingPrimary, taskId);
            return;
        }
        Map<String, Object> merged = copyMetadata(task.getMetadata());
        merged.put(METADATA_KEY, sessionId);
        gateway.updateTask(taskId, null, null, null, merged, ctx.getActor());
        SessionMetadataStore.linkTaskForScope(task.getScopeKey(), sessionId, taskId);
    }

    static Map<String, Object> updateTask(HarnessCommandGateway gateway,
                                          ObjectNode params,
                                          HarnessActor actor,
                                          Runnable onChanged,
                                          Consumer<String> materializer) {
        String taskId = optStr(params, "taskId");
        if (taskId == null) {
            throw new IllegalArgumentException("Missing required parameter: taskId");
        }
        TaskRecord existing = gateway.getTask(taskId);
        if (existing == null) {
            throw new IllegalArgumentException("Task not found: " + taskId);
        }
        String title = optStr(params, "title");
        String goal = params != null && params.has("goal") && !params.get("goal").isNull()
                ? params.get("goal").asText() : null;
        String plan = params != null && params.has("plan") && !params.get("plan").isNull()
                ? params.get("plan").asText() : null;
        boolean hasMetaObj = params != null && params.has("metadata") && params.get("metadata").isObject();
        boolean hasPrimary = hasExplicitPrimarySessionField(params);
        Map<String, Object> mergedMeta = null;
        if (hasMetaObj || hasPrimary) {
            mergedMeta = copyMetadata(existing.getMetadata());
            if (hasMetaObj) {
                mergedMeta.putAll(extractMetadataObject(params));
            }
            if (hasPrimary) {
                String requested = resolveExplicitPrimarySessionId(params);
                if (requested != null) {
                    mergedMeta.put(METADATA_KEY, requested);
                } else {
                    mergedMeta.remove(METADATA_KEY);
                }
            }
        }
        TaskRecord updated = gateway.updateTask(taskId, title, goal, plan, mergedMeta, actor);
        String linkedPrimary = extractPrimarySessionId(updated);
        if (linkedPrimary != null) {
            SessionMetadataStore.linkTaskForScope(updated.getScopeKey(), linkedPrimary, taskId);
        }
        if (materializer != null) {
            materializer.accept(taskId);
        }
        if (onChanged != null) {
            onChanged.run();
        }
        Collection<ExecutionRecord> execs;
        if (extractPrimarySessionId(updated) != null) {
            execs = Collections.emptyList();
        } else {
            List<ExecutionRecord> taskExecs = new ArrayList<ExecutionRecord>();
            for (HarnessEntityRecord row : gateway.incrementalStore().listEntitiesByTask(
                    HarnessEntityIndex.TYPE_EXECUTION, taskId)) {
                ExecutionRecord rec = row == null ? null : row.decode(ExecutionRecord.class);
                if (rec != null) {
                    taskExecs.add(rec);
                }
            }
            execs = taskExecs;
        }
        return Collections.<String, Object>singletonMap("task", toTaskMap(updated, execs));
    }

    static String extractPrimarySessionId(TaskRecord task) {
        return task == null ? null : extractPrimarySessionId(task.getMetadata());
    }

    static String extractPrimarySessionId(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        Object raw = metadata.get(METADATA_KEY);
        if (!(raw instanceof String)) {
            return null;
        }
        return trimToNull((String) raw);
    }

    static String resolveForTask(TaskRecord task,
                                 ExecutionRecord preferredExec,
                                 Collection<ExecutionRecord> allExecutions) {
        if (task == null) {
            return preferredExec == null ? null : normalizeExecutionSessionId(preferredExec.getSessionId());
        }
        String fromMeta = extractPrimarySessionId(task);
        if (fromMeta != null) {
            return fromMeta;
        }
        return resolveSessionFromExecutions(task.getTaskId(), task.getLastExecutionId(), preferredExec, allExecutions);
    }

    static String resolveForEscalation(EscalationRecord esc,
                                       Map<String, TaskRecord> tasksById,
                                       Map<String, ExecutionRecord> execsById,
                                       Collection<ExecutionRecord> allExecutions) {
        if (esc == null) {
            return null;
        }
        TaskRecord task = (tasksById == null || esc.getTaskId() == null) ? null : tasksById.get(esc.getTaskId());
        String fromTask = extractPrimarySessionId(task);
        if (fromTask != null) {
            return fromTask;
        }
        String fromEscMeta = extractPrimarySessionId(esc.getMetadata());
        if (fromEscMeta != null) {
            return fromEscMeta;
        }
        ExecutionRecord linkedExec = (execsById == null || esc.getExecutionId() == null)
                ? null : execsById.get(esc.getExecutionId());
        String preferredExecId = esc.getExecutionId() != null
                ? esc.getExecutionId() : (task == null ? null : task.getLastExecutionId());
        return resolveSessionFromExecutions(esc.getTaskId(), preferredExecId, linkedExec, allExecutions);
    }

    static String resolveForDecision(DecisionRecord dec,
                                     Map<String, TaskRecord> tasksById,
                                     Collection<ExecutionRecord> allExecutions) {
        if (dec == null) {
            return null;
        }
        TaskRecord task = (tasksById == null || dec.getTaskId() == null) ? null : tasksById.get(dec.getTaskId());
        String fromTask = extractPrimarySessionId(task);
        if (fromTask != null) {
            return fromTask;
        }
        return resolveSessionFromExecutions(dec.getTaskId(), task == null ? null : task.getLastExecutionId(), null, allExecutions);
    }

    static void applyPrimarySessionField(Map<String, Object> target, String primarySessionId) {
        String clean = trimToNull(primarySessionId);
        if (target != null && clean != null) {
            target.put(METADATA_KEY, clean);
        }
    }

    static Map<String, Object> toTaskMap(TaskRecord task, Collection<ExecutionRecord> executions) {
        SessionMetadataStore store = task == null ? null : SessionMetadataStore.resolveForScope(task.getScopeKey());
        return toTaskMap(task, executions, store);
    }

    static Map<String, Object> toTaskMap(TaskRecord task,
                                         Collection<ExecutionRecord> executions,
                                         SessionMetadataStore metadataStore) {
        if (task == null) {
            return null;
        }
        Map<String, Object> map = toPlainMap(task);
        String primarySessionId = resolveForTask(task, null, executions);
        applyPrimarySessionField(map, primarySessionId);
        String status = task.getStatus() == null ? null : task.getStatus().name();
        SessionTaskRecoverySupport.applySessionLinkRecoveryFields(
                map, task.getTaskId(), primarySessionId, status, metadataStore);
        return map;
    }

    static Map<String, Object> buildTaskRecoverySnapshot(TaskRecord task,
                                                         Collection<ExecutionRecord> executions,
                                                         Collection<SubmissionRecord> submissions,
                                                         Collection<EvidenceRecord> evidence,
                                                         Collection<DecisionRecord> decisions,
                                                         Collection<FactRecord> facts,
                                                         Collection<ExecutionReviewRecord> reviews,
                                                         SessionMetadataStore metadataStore) {
        return SessionTaskRecoverySupport.buildTaskRecoverySnapshot(
                task, executions, submissions, evidence, decisions, facts, reviews, metadataStore);
    }

    static String resolveForTaskIndexed(TaskRecord task,
                                        ExecutionRecord preferredExec,
                                        Map<String, ExecutionRecord> execsById,
                                        Map<String, List<ExecutionRecord>> execsByTask) {
        if (task == null) {
            return preferredExec == null ? null : normalizeExecutionSessionId(preferredExec.getSessionId());
        }
        String fromMeta = extractPrimarySessionId(task);
        if (fromMeta != null) {
            return fromMeta;
        }
        ExecutionRecord boundExec = preferredExec;
        if (boundExec == null && task.getLastExecutionId() != null && execsById != null) {
            boundExec = execsById.get(task.getLastExecutionId());
        }
        List<ExecutionRecord> taskExecs = (execsByTask == null || task.getTaskId() == null)
                ? Collections.<ExecutionRecord>emptyList()
                : execsByTask.get(task.getTaskId());
        return resolveSessionFromExecutions(task.getTaskId(), task.getLastExecutionId(), boundExec, taskExecs);
    }

    static List<Map<String, Object>> enrichEscalationsIndexed(List<EscalationRecord> escalations,
                                                              Map<String, TaskRecord> tasksById,
                                                              Map<String, ExecutionRecord> execsById,
                                                              Map<String, List<ExecutionRecord>> execsByTask) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(escalations == null ? 0 : escalations.size());
        if (escalations == null) {
            return out;
        }
        for (EscalationRecord esc : escalations) {
            if (esc == null) {
                continue;
            }
            Map<String, Object> row = toPlainMap(esc);
            List<ExecutionRecord> taskExecs = (execsByTask == null || esc.getTaskId() == null)
                    ? Collections.<ExecutionRecord>emptyList()
                    : execsByTask.get(esc.getTaskId());
            applyPrimarySessionField(row, resolveForEscalation(esc, tasksById, execsById, taskExecs));
            out.add(row);
        }
        return out;
    }

    static List<Map<String, Object>> enrichDecisionsIndexed(List<DecisionRecord> decisions,
                                                            Map<String, TaskRecord> tasksById,
                                                            Map<String, ExecutionRecord> execsById,
                                                            Map<String, List<ExecutionRecord>> execsByTask) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(decisions == null ? 0 : decisions.size());
        if (decisions == null) {
            return out;
        }
        for (DecisionRecord dec : decisions) {
            if (dec == null) {
                continue;
            }
            Map<String, Object> row = toPlainMap(dec);
            TaskRecord task = (tasksById == null || dec.getTaskId() == null) ? null : tasksById.get(dec.getTaskId());
            String fromTask = extractPrimarySessionId(task);
            if (fromTask != null) {
                applyPrimarySessionField(row, fromTask);
            } else {
                String lastExecId = task == null ? null : task.getLastExecutionId();
                ExecutionRecord bound = (execsById == null || lastExecId == null) ? null : execsById.get(lastExecId);
                List<ExecutionRecord> taskExecs = (execsByTask == null || dec.getTaskId() == null)
                        ? Collections.<ExecutionRecord>emptyList()
                        : execsByTask.get(dec.getTaskId());
                applyPrimarySessionField(row, resolveSessionFromExecutions(dec.getTaskId(), lastExecId, bound, taskExecs));
            }
            out.add(row);
        }
        return out;
    }

    static List<Map<String, Object>> enrichEscalations(List<EscalationRecord> escalations,
                                                       List<TaskRecord> tasks,
                                                       List<ExecutionRecord> executions) {
        Map<String, TaskRecord> tasksById = indexTasks(tasks);
        Map<String, ExecutionRecord> execsById = indexExecutions(executions);
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(escalations == null ? 0 : escalations.size());
        if (escalations == null) {
            return out;
        }
        for (EscalationRecord esc : escalations) {
            if (esc == null) {
                continue;
            }
            Map<String, Object> row = toPlainMap(esc);
            applyPrimarySessionField(row, resolveForEscalation(esc, tasksById, execsById, executions));
            out.add(row);
        }
        return out;
    }

    static List<Map<String, Object>> enrichDecisions(List<DecisionRecord> decisions,
                                                     List<TaskRecord> tasks,
                                                     List<ExecutionRecord> executions) {
        Map<String, TaskRecord> tasksById = indexTasks(tasks);
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(decisions == null ? 0 : decisions.size());
        if (decisions == null) {
            return out;
        }
        for (DecisionRecord dec : decisions) {
            if (dec == null) {
                continue;
            }
            Map<String, Object> row = toPlainMap(dec);
            applyPrimarySessionField(row, resolveForDecision(dec, tasksById, executions));
            out.add(row);
        }
        return out;
    }

    private static Map<String, TaskRecord> indexTasks(List<TaskRecord> tasks) {
        Map<String, TaskRecord> map = new LinkedHashMap<String, TaskRecord>();
        if (tasks != null) {
            for (TaskRecord t : tasks) {
                if (t != null && t.getTaskId() != null) {
                    map.put(t.getTaskId(), t);
                }
            }
        }
        return map;
    }

    private static Map<String, ExecutionRecord> indexExecutions(List<ExecutionRecord> executions) {
        Map<String, ExecutionRecord> map = new LinkedHashMap<String, ExecutionRecord>();
        if (executions != null) {
            for (ExecutionRecord e : executions) {
                if (e != null && e.getExecutionId() != null) {
                    map.put(e.getExecutionId(), e);
                }
            }
        }
        return map;
    }

    private static String resolveSessionFromExecutions(String taskId,
                                                       String preferredExecutionId,
                                                       ExecutionRecord preferredExec,
                                                       Collection<ExecutionRecord> allExecutions) {
        if (preferredExec != null) {
            String s = normalizeExecutionSessionId(preferredExec.getSessionId());
            if (s != null) {
                return s;
            }
        }
        if (allExecutions == null || allExecutions.isEmpty()) {
            return null;
        }
        String boundId = trimToNull(preferredExecutionId);
        if (boundId != null) {
            for (ExecutionRecord e : allExecutions) {
                if (e != null && boundId.equals(e.getExecutionId())) {
                    String s = normalizeExecutionSessionId(e.getSessionId());
                    if (s != null) {
                        return s;
                    }
                    break;
                }
            }
        }
        String cleanTaskId = trimToNull(taskId);
        if (cleanTaskId == null) {
            return null;
        }
        ExecutionRecord latestWithSession = null;
        long latestTs = -1L;
        for (ExecutionRecord e : allExecutions) {
            if (e == null || !cleanTaskId.equals(e.getTaskId())) {
                continue;
            }
            String s = normalizeExecutionSessionId(e.getSessionId());
            if (s == null) {
                continue;
            }
            long ts = Math.max(e.getUpdatedAtEpochMs(), Math.max(e.getFinishedAtEpochMs(), e.getCreatedAtEpochMs()));
            if (latestWithSession == null || ts >= latestTs) {
                latestWithSession = e;
                latestTs = ts;
            }
        }
        return latestWithSession == null ? null : normalizeExecutionSessionId(latestWithSession.getSessionId());
    }

    private static String normalizeExecutionSessionId(String value) {
        String clean = trimToNull(value);
        return (clean == null || isSyntheticLeaseSessionId(clean)) ? null : clean;
    }

    private static boolean isSyntheticLeaseSessionId(String value) {
        if (value == null || value.length() != 40 || !value.startsWith("session_")) {
            return false;
        }
        for (int i = 8; i < 40; i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Object> extractMetadataObject(ObjectNode params) {
        if (params == null || !params.has("metadata")) {
            return new LinkedHashMap<String, Object>();
        }
        JsonNode node = params.get("metadata");
        if (node == null || !node.isObject()) {
            return new LinkedHashMap<String, Object>();
        }
        Map<String, Object> parsed = HarnessJson.parseMap(CliJson.toJson(node));
        return parsed == null ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(parsed);
    }

    private static Map<String, Object> copyMetadata(Map<String, Object> existing) {
        return existing == null
                ? new LinkedHashMap<String, Object>()
                : new LinkedHashMap<String, Object>(existing);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> toPlainMap(Object value) {
        Object plain = HarnessJson.convert(value, Object.class);
        return plain instanceof Map
                ? new LinkedHashMap<String, Object>((Map<String, Object>) plain)
                : new LinkedHashMap<String, Object>();
    }

    private static String optStr(ObjectNode params, String key) {
        if (params == null || !params.has(key)) {
            return null;
        }
        JsonNode node = params.get(key);
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        return trimToNull(node.asText());
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
