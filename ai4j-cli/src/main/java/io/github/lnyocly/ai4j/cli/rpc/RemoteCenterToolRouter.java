package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Routes chat management and dispatch tool calls from a remote-bound workspace
 * directly to the bound Harness Hub REST API using the in-memory session from
 * {@link RemoteCenterSessionStore}.
 *
 * <p>Fail-closed contract: never falls back to the local ledger, never uses
 * model-supplied scopeKey/tenantId to override the bound project, and never
 * leaks access tokens or remote URLs in error messages.</p>
 */
final class RemoteCenterToolRouter {

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    static final class BindingContext {
        final String centerId;
        final String centerUrl;
        final String tenantId;
        final String projectId;

        BindingContext(String centerId, String centerUrl, String tenantId, String projectId) {
            this.centerId = centerId;
            this.centerUrl = centerUrl;
            this.tenantId = tenantId;
            this.projectId = projectId;
        }
    }

    private final OkHttpClient httpClient;

    RemoteCenterToolRouter() {
        this(new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build());
    }

    RemoteCenterToolRouter(OkHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    String executeManagementTool(AgentToolCall call,
                                 BindingContext binding,
                                 RemoteCenterSessionStore.Session session,
                                 List<Map<String, Object>> localAcpRuntimes) throws IOException {
        if (call == null || call.getName() == null) {
            throw new IllegalArgumentException("tool call is required");
        }
        String name = call.getName();
        ObjectNode args = CliJson.parseObjectOrNull(call.getArguments());
        if (args == null) args = CliJson.newObject();

        if (RemoteKnowledgeTools.supports(name)) {
            return handleKnowledge(call, args, binding, session);
        }
        if (HarnessToolNames.TASK_MANAGE.equals(name)) {
            return handleTaskManage(call, args, binding, session);
        }
        if (HarnessToolNames.CONTEXT_GET.equals(name)) {
            return handleContextGet(binding, session, localAcpRuntimes);
        }
        if (HarnessToolNames.RELATION_MANAGE.equals(name)) {
            return handleRelationManage(call, args, binding, session);
        }
        if (HarnessToolNames.SUBMISSION_REQUEST.equals(name)) {
            return handleSubmissionRequest(call, args, binding, session);
        }
        throw new IllegalStateException(
                CenterBindingRegistryStore.AUTHORITY_REMOTE_REQUIRED
                        + " 远端中心模式暂不支持通过 `" + name + "` 写入本地账本；请使用任务管理（harness_task_manage）、"
                        + "关系管理（harness_relation_manage）、上下文读取（harness_context_get）或派发工具操作远端 Hub。");
    }

    Map<String, Object> dispatchWorker(ObjectNode params,
                                       BindingContext binding,
                                       RemoteCenterSessionStore.Session session) throws IOException {
        String taskId = optStr(params, "taskId");
        if (taskId == null) {
            throw new IllegalArgumentException("taskId is required for remote Hub dispatch");
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("taskId", taskId);
        payload.put("scopeKey", binding.projectId);
        putIfPresent(payload, "agentId", firstNonBlank(optStr(params, "agentId"), optStr(params, "workerId")));
        putIfPresent(payload, "squadId", optStr(params, "squadId"));
        String resolvedNodeId = firstNonBlank(optStr(params, "targetNodeId"), resolvePreferredOnlineNodeId(session));
        putIfPresent(payload, "targetNodeId", resolvedNodeId);
        putIfPresent(payload, "targetModel", firstNonBlank(optStr(params, "targetModel"), optStr(params, "model")));
        putIfPresent(payload, "inputSummary", firstNonBlank(optStr(params, "instructions"), optStr(params, "inputSummary")));
        List<String> tags = stringList(params, "requiredTags");
        if (!tags.isEmpty()) payload.put("requiredTags", tags);
        String idemKey = firstNonBlank(optStr(params, "idempotencyKey"), "chat-dispatch:" + taskId + ":" + UUID.randomUUID());
        try {
            JsonNode resp = postJson(session, "/dispatch", payload, idemKey);
            return toPlainMap(resp);
        } catch (IllegalStateException ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("HTTP 409")) {
                throw new IllegalStateException(ex.getMessage()
                        + "（提示：若该任务存在卡在离线旧节点的 READY/RUNNING 执行，请调用 harness_task_manage(operation=\"recover_execution\", executionId=..., mode=\"REQUEUE\", targetNodeId=\""
                        + (resolvedNodeId == null ? "" : resolvedNodeId)
                        + "\") 或 operation=\"recover_stale\" 后再重试）", ex);
            }
            throw ex;
        }
    }

    Map<String, Object> dispatchReviewer(ObjectNode params,
                                         BindingContext binding,
                                         RemoteCenterSessionStore.Session session) throws IOException {
        String taskId = optStr(params, "taskId");
        if (taskId == null) {
            throw new IllegalArgumentException("taskId is required for remote Hub review dispatch");
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        putIfPresent(payload, "submissionId", optStr(params, "submissionId"));
        putIfPresent(payload, "reviewerAgentId", firstNonBlank(optStr(params, "reviewerAgentId"), optStr(params, "agentId")));
        putIfPresent(payload, "targetNodeId", firstNonBlank(optStr(params, "targetNodeId"), resolvePreferredOnlineNodeId(session)));
        putIfPresent(payload, "targetModel", firstNonBlank(optStr(params, "targetModel"), optStr(params, "model")));
        putIfPresent(payload, "inputSummary", firstNonBlank(optStr(params, "instructions"), optStr(params, "inputSummary")));
        List<String> tags = stringList(params, "requiredTags");
        if (!tags.isEmpty()) payload.put("requiredTags", tags);
        if (params.has("strictNodeIsolation")) {
            payload.put("strictNodeIsolation", Boolean.valueOf(params.path("strictNodeIsolation").asBoolean(true)));
        }
        String idemKey = firstNonBlank(optStr(params, "idempotencyKey"), "chat-review:" + taskId + ":" + UUID.randomUUID());
        JsonNode resp = postJson(session, "/tasks/" + urlEncode(taskId) + "/dispatch-review", payload, idemKey);
        return toPlainMap(resp);
    }

    Map<String, Object> waitWorkers(ObjectNode params,
                                    BindingContext binding,
                                    RemoteCenterSessionStore.Session session) throws IOException {
        List<String> targetIds = new ArrayList<String>();
        targetIds.addAll(stringList(params, "activityIds"));
        targetIds.addAll(stringList(params, "executionIds"));
        String single = firstNonBlank(optStr(params, "activityId"), optStr(params, "executionId"));
        if (single != null && !targetIds.contains(single)) targetIds.add(single);
        String mode = firstNonBlank(optStr(params, "mode"), "all");
        boolean waitAny = "any".equalsIgnoreCase(mode);
        int timeoutSec = params != null && params.has("timeoutSeconds") ? params.get("timeoutSeconds").asInt(30) : 30;
        timeoutSec = Math.max(1, Math.min(timeoutSec, 300));
        long deadline = System.currentTimeMillis() + timeoutSec * 1000L;

        List<Map<String, Object>> completed = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> running = new ArrayList<Map<String, Object>>();
        boolean done = false;
        String path = "/executions?scope=" + urlEncode(binding.projectId) + "&limit=100";
        while (System.currentTimeMillis() < deadline && !Thread.currentThread().isInterrupted()) {
            JsonNode page;
            try {
                long budget = Math.min(timeoutSec * 500L, deadline - System.currentTimeMillis());
                if (budget <= 0) break;
                page = getJson(session, path, Math.min(10000L, budget));
            } catch (java.io.InterruptedIOException ex) {
                // OkHttp reports a whole-call timeout as InterruptedIOException.
                if (!(ex instanceof java.net.SocketTimeoutException) && !"timeout".equals(ex.getMessage())) throw ex;
                if (!pauseUntil(deadline, 250L)) break;
                continue;
            }
            completed.clear();
            running.clear();
            JsonNode items = page.path("items");
            Map<String, JsonNode> byId = new LinkedHashMap<String, JsonNode>();
            if (items.isArray()) {
                for (JsonNode it : items) {
                    String eid = trimToNull(it.path("executionId").asText(null));
                    if (eid != null) byId.put(eid, it);
                }
            }
            List<String> inspectIds = targetIds.isEmpty() ? new ArrayList<String>(byId.keySet()) : targetIds;
            for (String id : inspectIds) {
                JsonNode rec = byId.get(id);
                if (rec == null) {
                    Map<String, Object> m = new LinkedHashMap<String, Object>();
                    m.put("executionId", id);
                    m.put("status", "UNKNOWN");
                    running.add(m);
                    continue;
                }
                String st = rec.path("status").asText("").toUpperCase(Locale.ROOT);
                Map<String, Object> m = toPlainMap(rec);
                if ("SUCCEEDED".equals(st) || "COMPLETED".equals(st) || "FAILED".equals(st)
                        || "CANCELLED".equals(st) || "TIMED_OUT".equals(st) || "FENCED".equals(st) || "ABORTED".equals(st)) {
                    completed.add(withReviewPreview(m));
                } else {
                    running.add(m);
                }
            }
            done = inspectIds.isEmpty() || running.isEmpty() || (waitAny && !completed.isEmpty());
            if (done || !pauseUntil(deadline, 1000L)) break;
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("authority", CenterBindingRegistryStore.AUTHORITY_REMOTE_REQUIRED);
        out.put("allDone", done && running.isEmpty());
        out.put("timedOut", !done);
        out.put("completed", completed);
        out.put("running", running);
        return out;
    }

    private static boolean pauseUntil(long deadline, long delay) {
        long remaining = deadline - System.currentTimeMillis();
        if (remaining <= 0) return false;
        try {
            Thread.sleep(Math.min(remaining, delay));
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static Map<String, Object> withReviewPreview(Map<String, Object> record) {
        Object text = record.get("outputText");
        if (!(text instanceof String)) return record;
        String output = ((String) text).trim();
        String tail = output.substring(Math.max(0, output.length() - 1200));
        java.util.regex.Matcher matcher = VERDICT.matcher(tail);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        while (matcher.find()) result.put("verdict", matcher.group(1).toUpperCase(Locale.ROOT));
        if (output.length() > tail.length()) result.put("outputPreview", "…" + tail);
        result.putAll(record);
        return result;
    }

    private static final java.util.regex.Pattern VERDICT = java.util.regex.Pattern.compile(
            "(?im)^\\s*[*#_\\s]*(?:(?:verdict|裁决|结论)[：:]\\s*[* ]*)?(APPROVED|CHANGES_REQUESTED)\\b");

    Map<String, Object> manageAgentPackage(ObjectNode params,
                                           RemoteCenterSessionStore.Session session) throws IOException {
        String op = firstNonBlank(optStr(params, "operation"), "list").toLowerCase(Locale.ROOT);
        if ("list".equals(op)) {
            return toPlainMap(getJson(session, "/packages/agents"));
        }
        if (!"validate".equals(op) && !"install".equals(op)) {
            throw new IllegalArgumentException("Unsupported agent package operation: " + op);
        }
        String name = optStr(params, "name");
        if (name == null) throw new IllegalArgumentException("name is required for agent package " + op);
        Map<String, Object> manifest = new LinkedHashMap<String, Object>();
        manifest.put("schema", "agent-package/v1");
        manifest.put("name", name);
        manifest.put("displayName", firstNonBlank(optStr(params, "displayName"), name));
        String role = firstNonBlank(optStr(params, "role"), "worker");
        manifest.put("role", role);
        putIfPresent(manifest, "model", optStr(params, "model"));
        putIfPresent(manifest, "systemPrompt", optStr(params, "systemPrompt"));
        boolean reviewEligible = params.has("reviewEligible")
                ? params.path("reviewEligible").asBoolean(false)
                : role.toLowerCase(Locale.ROOT).contains("review");
        manifest.put("reviewEligible", Boolean.valueOf(reviewEligible));
        List<String> reqTags = stringList(params, "requiredTags");
        if (!reqTags.isEmpty()) manifest.put("requiredTags", reqTags);
        List<String> caps = stringList(params, "capabilities");
        if (!caps.isEmpty()) manifest.put("capabilities", caps);
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        String runtimeType = firstNonBlank(optStr(params, "runtimeType"), optStr(params, "acpCommand") != null ? "acp" : "sdk");
        meta.put("runtimeType", runtimeType);
        putIfPresent(meta, "acpCommand", optStr(params, "acpCommand"));
        List<String> acpArgs = stringList(params, "acpArgs");
        if (!acpArgs.isEmpty()) meta.put("acpArgs", acpArgs);
        if ("acp".equalsIgnoreCase(runtimeType)) {
            meta.put("isolationMode", firstNonBlank(optStr(params, "isolationMode"), "shared"));
            meta.put("permissionMode", firstNonBlank(optStr(params, "permissionMode"), reviewEligible ? "read-only" : "bypass"));
        }
        if (params.has("readOnly") || reviewEligible) {
            meta.put("readOnly", Boolean.valueOf(params.has("readOnly") ? params.path("readOnly").asBoolean(false) : reviewEligible));
        }
        manifest.put("metadata", meta);
        String idemKey = "install".equals(op)
                ? firstNonBlank(optStr(params, "idempotencyKey"), "chat-pkg:" + name + ":" + UUID.randomUUID())
                : null;
        return toPlainMap(postJson(session, "/packages/agents/" + op, manifest, idemKey));
    }

    private String handleKnowledge(AgentToolCall call, ObjectNode args, BindingContext binding,
                                   RemoteCenterSessionStore.Session session) throws IOException {
        String name = call.getName();
        boolean decision = RemoteKnowledgeTools.isDecision(name);
        boolean evidence = HarnessToolNames.EVIDENCE_RECORD.equals(name);
        String kind = decision ? "decision" : evidence ? "evidence" : "fact";
        String route = evidence ? "/evidence" : "/" + kind + "s";
        String write = decision ? "propose" : "record";
        String op = firstNonBlank(optStr(args, "operation"), write).toLowerCase(Locale.ROOT);
        String project = binding.projectId;
        if (project == null || !session.getTenantId().equals(firstNonBlank(binding.tenantId, "default"))) {
            throw new IllegalStateException("REMOTE_CENTER_REQUIRED: Hub binding does not match session");
        }
        String scope = "?scope=" + urlEncode(project);
        if ("list".equals(op)) {
            String task = optStr(args, "taskId");
            return CliJson.toJson(getJson(session, route + scope + (task == null ? "" : "&taskId=" + urlEncode(task))));
        }
        if ("get".equals(op) && !evidence) {
            String id = optStr(args, kind + "Id");
            if (id == null) throw new IllegalArgumentException(kind + "Id is required");
            JsonNode record = getJson(session, route + "/" + urlEncode(id) + scope);
            if (!project.equals(record.path(kind).path("scopeKey").asText())) {
                throw new IllegalStateException("REMOTE_CENTER_REQUIRED: record is outside the bound Hub project");
            }
            return CliJson.toJson(record);
        }
        if (!write.equals(op)) {
            if (decision) throw new IllegalStateException("REMOTE_OWNER_GATE_REQUIRED: 决策裁决须由项目业主完成");
            throw new IllegalArgumentException("Unsupported remote " + kind + " operation: " + op);
        }
        Map<String, Object> payload = toPlainMap(args);
        payload.remove("operation");
        payload.remove("tenantId");
        payload.remove("projectId");
        payload.remove("idempotencyKey");
        payload.put("scopeKey", project);
        return CliJson.toJson(postJson(session, route, payload, derivedKey(call, project + "." + kind + "." + op)));
    }

    private String handleTaskManage(AgentToolCall call,
                                    ObjectNode args,
                                    BindingContext binding,
                                    RemoteCenterSessionStore.Session session) throws IOException {
        String op = optStr(args, "operation");
        if (op == null) throw new IllegalArgumentException("operation is required");
        String normalized = op.toLowerCase(Locale.ROOT);
        if ("create".equals(normalized)) {
            JsonNode task = createSingleTask(args, binding, session, derivedKey(call, "task.create"));
            return CliJson.toJson(task);
        }
        if ("split".equals(normalized)) {
            String parentId = optStr(args, "taskId");
            if (parentId == null) throw new IllegalArgumentException("taskId is required for split");
            JsonNode childrenNode = args.get("children");
            if (childrenNode == null || !childrenNode.isArray() || childrenNode.size() == 0) {
                throw new IllegalArgumentException("children array is required for split");
            }
            List<Object> created = new ArrayList<Object>();
            String baseKey = derivedKey(call, "task.split." + parentId);
            for (int i = 0; i < childrenNode.size(); i++) {
                JsonNode child = childrenNode.get(i);
                if (child == null || !child.isObject()) continue;
                ObjectNode childObj = ((ObjectNode) child).deepCopy();
                childObj.put("parentTaskId", parentId);
                created.add(createSingleTask(childObj, binding, session, baseKey + ":" + i));
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("parentTaskId", parentId);
            out.put("scopeKey", binding.projectId);
            out.put("tasks", created);
            return CliJson.toJson(out);
        }
        if ("list".equals(normalized) || "runnable".equals(normalized) || "list_runnable".equals(normalized)) {
            String qs = "?scope=" + urlEncode(binding.projectId) + "&limit=100";
            String status = optStr(args, "status");
            if (status != null) qs += "&status=" + urlEncode(status);
            JsonNode page = getJson(session, "/tasks" + qs);
            JsonNode items = page.path("items");
            if ("runnable".equals(normalized) || "list_runnable".equals(normalized)) {
                ArrayNode runnable = MAPPER.createArrayNode();
                if (items.isArray()) {
                    for (JsonNode item : items) {
                        String st = item.path("status").asText("").toUpperCase(Locale.ROOT);
                        if ("PLANNED".equals(st) || "READY".equals(st) || "ACTIVE".equals(st)) {
                            runnable.add(item);
                        }
                    }
                }
                return CliJson.toJson(runnable);
            }
            return CliJson.toJson(items.isArray() ? items : page);
        }
        if ("get".equals(normalized)) {
            String taskId = optStr(args, "taskId");
            if (taskId == null) throw new IllegalArgumentException("taskId is required");
            JsonNode page = getJson(session, "/tasks?scope=" + urlEncode(binding.projectId) + "&limit=100");
            JsonNode items = page.path("items");
            if (items.isArray()) {
                for (JsonNode item : items) {
                    if (taskId.equals(item.path("taskId").asText(null))) {
                        Map<String, Object> detail = new LinkedHashMap<String, Object>(toPlainMap(item));
                        JsonNode execPage = getJsonQuietly(session, "/executions?scope=" + urlEncode(binding.projectId) + "&limit=100");
                        if (execPage != null && execPage.path("items").isArray()) {
                            List<Map<String, Object>> matching = new ArrayList<Map<String, Object>>();
                            for (JsonNode ex : execPage.path("items")) {
                                if (taskId.equals(ex.path("taskId").asText(null))) {
                                    matching.add(toPlainMap(ex));
                                }
                            }
                            detail.put("executions", matching);
                        }
                        return CliJson.toJson(detail);
                    }
                }
            }
            throw new IllegalStateException("Remote Hub task not found in bound project `" + binding.projectId + "`: " + taskId);
        }
        if ("complete".equals(normalized)) {
            throw new IllegalStateException("REMOTE_OWNER_GATE_REQUIRED: Agents cannot complete remote Hub tasks via chat tools; human owner approval and closeout must be performed through the Hub owner workflow.");
        }
        if ("update".equals(normalized)) {
            String taskId = optStr(args, "taskId");
            if (taskId == null) throw new IllegalArgumentException("taskId is required for update");
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            for (String key : new String[]{"title", "goal", "plan", "metadata"}) {
                if (args.hasNonNull(key)) body.put(key, args.get(key));
            }
            try {
                JsonNode response = postJson(session, "/tasks/" + urlEncode(taskId), body,
                        derivedKey(call, "task.update." + taskId));
                return CliJson.toJson(response.has("task") ? response.get("task") : response);
            } catch (IllegalStateException ex) {
                if (ex.getMessage().startsWith("HUB_REQUEST_FAILED (HTTP 404)")
                        || ex.getMessage().startsWith("HUB_REQUEST_FAILED (HTTP 405)")) {
                    throw new IllegalStateException("Remote Hub task update unavailable. Check taskId or upgrade Hub; "
                            + "pass revised instructions in harness_dispatch_worker. " + ex.getMessage(), ex);
                }
                throw ex;
            }
        }
        if ("transition".equals(normalized)) {
            String taskId = optStr(args, "taskId");
            String status = firstNonBlank(optStr(args, "targetStatus"), optStr(args, "status"));
            if (taskId == null || status == null) {
                throw new IllegalArgumentException("taskId and status are required for transition");
            }
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("targetStatus", status);
            putIfPresent(body, "reason", optStr(args, "reason"));
            JsonNode resp = postJson(session, "/tasks/" + urlEncode(taskId) + "/transition",
                    body, derivedKey(call, "task.transition." + taskId));
            return CliJson.toJson(resp.has("task") ? resp.get("task") : resp);
        }
        if ("add_dependency".equals(normalized) || "add-dependency".equals(normalized)) {
            String taskId = optStr(args, "taskId");
            String depId = optStr(args, "dependencyTaskId");
            if (taskId == null || depId == null) {
                throw new IllegalArgumentException("taskId and dependencyTaskId are required");
            }
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("scopeKey", binding.projectId);
            body.put("type", "DEPENDS_ON");
            body.put("fromId", taskId);
            body.put("toId", depId);
            JsonNode resp = postJson(session, "/relations", body, derivedKey(call, "task.dep." + taskId + "." + depId));
            return CliJson.toJson(resp);
        }
        if ("recover_execution".equals(normalized) || "recover-execution".equals(normalized) || "cancel_execution".equals(normalized)) {
            String executionId = firstNonBlank(optStr(args, "executionId"), optStr(args, "taskId"));
            if (executionId == null) throw new IllegalArgumentException("executionId is required for recover_execution");
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            String rawMode = firstNonBlank(optStr(args, "mode"), "cancel_execution".equals(normalized) ? "MARK_UNKNOWN" : "REQUEUE")
                    .toUpperCase(Locale.ROOT);
            String targetNode = firstNonBlank(optStr(args, "targetNodeId"),
                    ("REQUEUE".equals(rawMode) || "REASSIGN".equals(rawMode)) ? resolvePreferredOnlineNodeId(session) : null);
            String effectiveMode;
            if ("CANCEL".equals(rawMode) || "FAIL".equals(rawMode) || "MARK_UNKNOWN".equals(rawMode)) {
                effectiveMode = "MARK_UNKNOWN";
            } else if ("REASSIGN".equals(rawMode) || ("REQUEUE".equals(rawMode) && targetNode != null)) {
                effectiveMode = "REASSIGN";
            } else {
                effectiveMode = "REQUEUE";
            }
            body.put("mode", effectiveMode);
            body.put("force", Boolean.valueOf(!args.has("force") || args.path("force").asBoolean(true)));
            if (!"MARK_UNKNOWN".equals(effectiveMode)) {
                putIfPresent(body, "targetNodeId", targetNode);
            }
            putIfPresent(body, "reason", firstNonBlank(optStr(args, "reason"), "Recovered via chat control plane"));
            try {
                JsonNode resp = postJson(session, "/executions/" + urlEncode(executionId) + "/recover",
                        body, derivedKey(call, "exec.recover." + executionId));
                return CliJson.toJson(resp);
            } catch (IllegalStateException ex) {
                if (ex.getMessage() != null && ex.getMessage().contains("EXECUTION_NOT_RECOVERABLE")) {
                    throw new IllegalStateException(ex.getMessage()
                            + "（提示：当前已部署的远端 Hub 版本不允许直接恢复卡在离线旧节点的 READY 执行；"
                            + "请勿继续重试该执行，可基于对应父任务用 harness_task_manage(operation=\"create\") 新建替代子任务，并直接用 harness_dispatch_worker 派发给在线节点 "
                            + (targetNode == null ? "" : targetNode) + "）", ex);
                }
                throw ex;
            }
        }
        if ("recover_stale".equals(normalized) || "recover-stale".equals(normalized)) {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            String rawMode = firstNonBlank(optStr(args, "mode"), "REQUEUE").toUpperCase(Locale.ROOT);
            body.put("mode", ("CANCEL".equals(rawMode) || "FAIL".equals(rawMode) || "MARK_UNKNOWN".equals(rawMode))
                    ? "MARK_UNKNOWN" : "REQUEUE");
            body.put("staleNodeThresholdMs", Long.valueOf(args.has("staleNodeThresholdMs") ? args.path("staleNodeThresholdMs").asLong(60_000L) : 60_000L));
            putIfPresent(body, "reason", firstNonBlank(optStr(args, "reason"), "Recover stale dispatches pinned to offline nodes"));
            JsonNode resp = postJson(session, "/dispatch/recover", body, derivedKey(call, "dispatch.recover"));
            return CliJson.toJson(resp);
        }
        throw new IllegalStateException("Remote Hub does not support harness_task_manage operation `" + op
                + "` (supported: create, split, update, list, runnable, get, transition, add_dependency, recover_execution, recover_stale; pass updated task instructions in harness_dispatch_worker).");
    }

    private JsonNode createSingleTask(ObjectNode args,
                                      BindingContext binding,
                                      RemoteCenterSessionStore.Session session,
                                      String fallbackIdemKey) throws IOException {
        String title = optStr(args, "title");
        if (title == null) throw new IllegalArgumentException("title is required");
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        // Always pin scopeKey to the bound Hub projectId; ignore any model-supplied local path.
        body.put("scopeKey", binding.projectId);
        body.put("title", title);
        putIfPresent(body, "goal", optStr(args, "goal"));
        putIfPresent(body, "plan", optStr(args, "plan"));
        putIfPresent(body, "taskId", optStr(args, "taskId"));
        putIfPresent(body, "parentTaskId", optStr(args, "parentTaskId"));
        putIfPresent(body, "workId", optStr(args, "workId"));
        putIfPresent(body, "verticalKind", optStr(args, "verticalKind"));
        putIfPresent(body, "targetNodeId", optStr(args, "targetNodeId"));
        putIfPresent(body, "assignedAgentId", optStr(args, "assignedAgentId"));
        List<String> reqTags = stringList(args, "requiredTags");
        if (!reqTags.isEmpty()) body.put("requiredTags", reqTags);
        List<String> tags = stringList(args, "tags");
        if (!tags.isEmpty()) body.put("tags", tags);
        if (args.has("metadata") && args.get("metadata").isObject()) {
            body.put("metadata", toPlainMap(args.get("metadata")));
        }
        String idemKey = firstNonBlank(optStr(args, "idempotencyKey"), fallbackIdemKey);
        JsonNode resp = postJson(session, "/tasks", body, idemKey);
        JsonNode task = resp.has("task") ? resp.get("task") : resp;
        String returnedId = task.path("taskId").asText("").trim();
        String returnedScope = task.path("scopeKey").asText("").trim();
        if (returnedId.isEmpty() || !binding.projectId.equals(returnedScope)) {
            throw new IllegalStateException("HUB_TASK_UNCONFIRMED: remote Hub did not return a confirmed task in bound project `" + binding.projectId + "`");
        }
        return task;
    }

    private String handleContextGet(BindingContext binding,
                                    RemoteCenterSessionStore.Session session,
                                    List<Map<String, Object>> localAcpRuntimes) throws IOException {
        String qs = "?scope=" + urlEncode(binding.projectId) + "&limit=50";
        JsonNode tasks = getJson(session, "/tasks" + qs);
        JsonNode works = getJson(session, "/works" + qs);
        JsonNode agenda = getJson(session, "/agenda?scope=" + urlEncode(binding.projectId));
        JsonNode nodes = getJson(session, "/nodes");
        JsonNode executions = getJsonQuietly(session, "/executions?scope=" + urlEncode(binding.projectId) + "&limit=30");
        JsonNode agentPkgs = getJsonQuietly(session, "/packages/agents");
        JsonNode squadPkgs = getJsonQuietly(session, "/packages/squads");
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("authority", CenterBindingRegistryStore.AUTHORITY_REMOTE_REQUIRED);
        out.put("projectId", binding.projectId);
        out.put("tenantId", binding.tenantId);
        out.put("tasks", tasks.path("items"));
        out.put("works", works.path("items"));
        out.put("agenda", agenda);
        out.put("nodes", nodes);
        out.put("executions", executions == null ? Collections.emptyList() : executions.path("items"));
        out.put("agentPackages", agentPkgs == null ? Collections.emptyList() : agentPkgs.path("packages"));
        out.put("squadPackages", squadPkgs == null ? Collections.emptyList() : squadPkgs.path("packages"));
        if (localAcpRuntimes != null) out.put("localAcpRuntimes", localAcpRuntimes);
        return CliJson.toJson(out);
    }

    private JsonNode getJsonQuietly(RemoteCenterSessionStore.Session session, String relativePath) {
        try {
            return getJson(session, relativePath);
        } catch (Exception ignored) {
            return null;
        }
    }

    private String resolvePreferredOnlineNodeId(RemoteCenterSessionStore.Session session) {
        JsonNode nodesResp = getJsonQuietly(session, "/nodes");
        if (nodesResp == null) return null;
        JsonNode arr = nodesResp.isArray() ? nodesResp : nodesResp.path("nodes");
        if (!arr.isArray()) arr = nodesResp.path("items");
        if (!arr.isArray()) return null;
        String bestId = null;
        long bestHb = -1L;
        for (JsonNode n : arr) {
            if (n == null || !n.isObject()) continue;
            String status = n.path("status").asText("").toUpperCase(Locale.ROOT);
            if (!"ACTIVE".equals(status)) continue;
            String nid = trimToNull(n.path("nodeId").asText(null));
            if (nid == null) continue;
            long hb = n.path("lastHeartbeatEpochMs").asLong(0L);
            if (bestId == null || hb > bestHb) {
                bestId = nid;
                bestHb = hb;
            }
        }
        return bestId;
    }

    private String handleRelationManage(AgentToolCall call,
                                        ObjectNode args,
                                        BindingContext binding,
                                        RemoteCenterSessionStore.Session session) throws IOException {
        String op = firstNonBlank(optStr(args, "operation"), "add").toLowerCase(Locale.ROOT);
        if (!"add".equals(op) && !"create".equals(op)) {
            throw new IllegalStateException("Remote Hub relation tool only supports add/create");
        }
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("scopeKey", binding.projectId);
        body.put("type", firstNonBlank(optStr(args, "type"), "DEPENDS_ON"));
        body.put("fromId", firstNonBlank(optStr(args, "fromId"), optStr(args, "taskId")));
        body.put("toId", firstNonBlank(optStr(args, "toId"), optStr(args, "dependencyTaskId")));
        JsonNode resp = postJson(session, "/relations", body, derivedKey(call, "relation.add"));
        return CliJson.toJson(resp);
    }

    private String handleSubmissionRequest(AgentToolCall call,
                                           ObjectNode args,
                                           BindingContext binding,
                                           RemoteCenterSessionStore.Session session) throws IOException {
        String op = firstNonBlank(optStr(args, "operation"), "submit").toLowerCase(Locale.ROOT);
        if ("consent".equals(op) || "grant_consent".equals(op) || "review".equals(op)) {
            throw new IllegalStateException("REMOTE_OWNER_GATE_REQUIRED: Agents cannot self-review or sign owner consent via harness_submission_request; use harness_dispatch_reviewer for independent review and the Hub owner workflow for consent.");
        }
        String taskId = optStr(args, "taskId");
        if (taskId == null) throw new IllegalArgumentException("taskId is required for submission");
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        putIfPresent(body, "summary", optStr(args, "summary"));
        putIfPresent(body, "executionId", optStr(args, "executionId"));
        JsonNode resp = postJson(session, "/tasks/" + urlEncode(taskId) + "/submit",
                body, derivedKey(call, "task.submit." + taskId));
        return CliJson.toJson(resp);
    }

    private JsonNode getJson(RemoteCenterSessionStore.Session session, String relativePath) throws IOException {
        return getJson(session, relativePath, 0);
    }

    private JsonNode getJson(RemoteCenterSessionStore.Session session, String relativePath, long budgetMs) throws IOException {
        Request request = new Request.Builder()
                .url(session.getBaseUrl() + session.getBasePath() + relativePath)
                .header("Authorization", "Bearer " + session.getAccessToken())
                .header("X-Ai4j-Tenant-Id", session.getTenantId())
                .header("Accept", "application/json")
                .get()
                .build();
        return executeJson(request, budgetMs, session);
    }

    private JsonNode postJson(RemoteCenterSessionStore.Session session,
                              String relativePath,
                              Map<String, Object> payload,
                              String idempotencyKey) throws IOException {
        String json = CliJson.toJson(payload);
        Request.Builder builder = new Request.Builder()
                .url(session.getBaseUrl() + session.getBasePath() + relativePath)
                .header("Authorization", "Bearer " + session.getAccessToken())
                .header("X-Ai4j-Tenant-Id", session.getTenantId())
                .header("Accept", "application/json")
                .post(RequestBody.create(JSON_MEDIA, json));
        if (idempotencyKey != null && !idempotencyKey.trim().isEmpty()) {
            builder.header("Idempotency-Key", idempotencyKey.trim());
        }
        return executeJson(builder.build(), 0, session);
    }

    private JsonNode executeJson(Request request, long budgetMs, RemoteCenterSessionStore.Session session) throws IOException {
        okhttp3.Call call = httpClient.newCall(request);
        if (budgetMs > 0) call.timeout().timeout(budgetMs, TimeUnit.MILLISECONDS);
        try (Response response = call.execute()) {
            ResponseBody body = response.body();
            String raw = body == null ? "" : body.string();
            int code = response.code();
            if (code == 401) session.invalidate();
            if (code == 401 || code == 403) {
                throw new IllegalStateException("HUB_AUTH_REQUIRED: 远端中心拒绝访问（HTTP " + code + "），请在 Studio 中重新登录远端中心后重试。");
            }
            if ((code == 404 || code == 405) && request.url().encodedPath().endsWith("/evidence")) {
                throw new IllegalStateException("HUB_EVIDENCE_UNAVAILABLE (HTTP " + code + "): 请升级远端 Hub 后重试");
            }
            if (code < 200 || code >= 300) {
                String snippet = raw.length() > 240 ? raw.substring(0, 240) : raw;
                throw new IllegalStateException("HUB_REQUEST_FAILED (HTTP " + code + "): " + snippet);
            }
            if (raw.trim().isEmpty()) return CliJson.newObject();
            return MAPPER.readTree(raw);
        }
    }

    private static String derivedKey(AgentToolCall call, String prefix) {
        String callId = call == null ? null : trimToNull(call.getCallId());
        return callId != null ? "chat:" + prefix + ":" + callId : "chat:" + prefix + ":" + UUID.randomUUID();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> toPlainMap(JsonNode node) {
        if (node == null || !node.isObject()) return Collections.emptyMap();
        return MAPPER.convertValue(node, Map.class);
    }

    private static List<String> stringList(ObjectNode node, String field) {
        JsonNode arr = node == null ? null : node.get(field);
        if (arr == null || !arr.isArray()) return Collections.emptyList();
        List<String> out = new ArrayList<String>();
        for (JsonNode item : arr) {
            if (item != null && item.isTextual()) {
                String v = trimToNull(item.asText());
                if (v != null) out.add(v);
            }
        }
        return out;
    }

    private static void putIfPresent(Map<String, Object> map, String key, String value) {
        if (value != null) map.put(key, value);
    }

    private static String optStr(ObjectNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) return null;
        return trimToNull(node.get(field).asText(null));
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            String t = trimToNull(v);
            if (t != null) return t;
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static String urlEncode(String value) throws IOException {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8.name());
    }
}
