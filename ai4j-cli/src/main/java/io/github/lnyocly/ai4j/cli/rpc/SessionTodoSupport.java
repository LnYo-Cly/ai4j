package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.session.CodingSessionManager;
import io.github.lnyocly.ai4j.coding.session.ManagedCodingSession;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * End-to-end session todo contract, schema, prompt guidance, event replay,
 * lifecycle hygiene, KV-cache-safe context reminders, and timeline summarization
 * for {@code todo_write}.
 */
final class SessionTodoSupport {

    static final int MAX_TODOS = 20;
    static final int MAX_LABEL_CHARS = 160;
    static final int STALE_REMINDER_MIN_TOOL_STEPS = 6;
    static final String EVENT_KIND_SESSION_TODOS = "session_todos";

    static final class TurnTodoTracker {
        private volatile boolean pendingCarryover;
        private volatile boolean pendingClearPersist;
        private volatile int lastTurnNonTodoSteps;
        private volatile boolean lastTurnUsedTodo;
        private final java.util.concurrent.atomic.AtomicInteger currentTurnNonTodoSteps =
                new java.util.concurrent.atomic.AtomicInteger(0);
        private final java.util.concurrent.atomic.AtomicBoolean currentTurnUsedTodo =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        void reset() {
            pendingCarryover = false;
            pendingClearPersist = false;
            lastTurnNonTodoSteps = 0;
            lastTurnUsedTodo = false;
            currentTurnNonTodoSteps.set(0);
            currentTurnUsedTodo.set(false);
        }

        void markCompletedClearedForPersistence() {
            pendingClearPersist = true;
        }

        boolean consumeCompletedClearedForPersistence() {
            boolean flag = pendingClearPersist;
            pendingClearPersist = false;
            return flag;
        }

        void markCarryoverIfNonEmpty(List<Map<String, Object>> activeTodos) {
            if (hasUnfinishedTodos(activeTodos)) {
                pendingCarryover = true;
            }
        }

        void beginTurn() {
            currentTurnNonTodoSteps.set(0);
            currentTurnUsedTodo.set(false);
        }

        void recordToolCall(String toolName) {
            if (TuiHostTools.TOOL_TODO_WRITE.equalsIgnoreCase(toolName)) {
                currentTurnUsedTodo.set(true);
            } else {
                currentTurnNonTodoSteps.incrementAndGet();
            }
        }

        boolean finishTurn(boolean interrupted, List<Map<String, Object>> activeTodos) {
            lastTurnNonTodoSteps = currentTurnNonTodoSteps.get();
            lastTurnUsedTodo = currentTurnUsedTodo.get();
            boolean froze = false;
            if (interrupted) {
                froze = freezeActiveTodosOnInterrupt(activeTodos);
                if (hasUnfinishedTodos(activeTodos)) {
                    pendingCarryover = true;
                }
            }
            return froze;
        }

        String consumeContextDelta(List<Map<String, Object>> activeTodos, String mode) {
            boolean carryover = pendingCarryover;
            int prevSteps = lastTurnNonTodoSteps;
            boolean prevUsed = lastTurnUsedTodo;
            pendingCarryover = false;
            lastTurnNonTodoSteps = 0;
            lastTurnUsedTodo = false;
            return buildTurnTodoContextDelta(activeTodos, mode, carryover, prevSteps, prevUsed);
        }
    }

    static final class NormalizedTodosResult {
        final List<Map<String, Object>> todos;
        final int doneCount;
        final int activeCount;
        final int pendingCount;
        final boolean coercedExtraActive;

        NormalizedTodosResult(List<Map<String, Object>> todos,
                              int doneCount,
                              int activeCount,
                              int pendingCount,
                              boolean coercedExtraActive) {
            this.todos = todos;
            this.doneCount = doneCount;
            this.activeCount = activeCount;
            this.pendingCount = pendingCount;
            this.coercedExtraActive = coercedExtraActive;
        }

        Map<String, Object> toToolResultPayload() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("count", Integer.valueOf(todos.size()));
            out.put("done", Integer.valueOf(doneCount));
            out.put("active", Integer.valueOf(activeCount));
            out.put("pending", Integer.valueOf(pendingCount));
            out.put("todos", todos);
            if (coercedExtraActive) {
                out.put("note", "Single-active discipline applied: kept the first active step and set extra active steps to pending.");
            }
            return out;
        }
    }

    private SessionTodoSupport() {
    }

    static Tool buildTodoWriteTool() {
        Map<String, Tool.Function.Property> itemProps = new LinkedHashMap<String, Tool.Function.Property>();

        Tool.Function.Property idProp = new Tool.Function.Property();
        idProp.setType("string");
        idProp.setDescription("Stable short task identifier such as '1', '2', '3'.");
        itemProps.put("id", idProp);

        Tool.Function.Property labelProp = new Tool.Function.Property();
        labelProp.setType("string");
        labelProp.setDescription("Concise imperative step title (2-10 words), e.g. 'Fix token refresh race'.");
        itemProps.put("label", labelProp);

        Tool.Function.Property activeFormProp = new Tool.Function.Property();
        activeFormProp.setType("string");
        activeFormProp.setDescription("Optional present-continuous wording shown in UI while this step is active, e.g. 'Fixing token refresh race'.");
        itemProps.put("activeForm", activeFormProp);

        Tool.Function.Property statusProp = new Tool.Function.Property();
        statusProp.setType("string");
        statusProp.setEnumValues(Arrays.asList("pending", "active", "done"));
        statusProp.setDescription("Step state: 'pending' (queued), 'active' (currently executing), or 'done' (completed).");
        itemProps.put("status", statusProp);

        Tool.Function.Property todoItemSchema = new Tool.Function.Property();
        todoItemSchema.setType("object");
        todoItemSchema.setDescription("One ordered checklist step.");
        todoItemSchema.setProperties(itemProps);
        todoItemSchema.setRequired(Arrays.asList("id", "label", "status"));

        Tool.Function.Property todosArray = new Tool.Function.Property();
        todosArray.setType("array");
        todosArray.setDescription("Complete ordered checklist replacing the current session todo list (typically 3-8 items; pass [] to clear).");
        todosArray.setItems(todoItemSchema);

        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("todos", todosArray);

        String description = "Create or replace the live session task checklist shown in the Studio GUI/TUI.\n"
                + "When to use: non-trivial multi-step work (3+ distinct steps), multi-file edits, or requests containing multiple deliverables. "
                + "Call in parallel with your first inspection tool (e.g. read_file/grep/bash) so creating the checklist adds zero extra turn latency.\n"
                + "When NOT to use: pure Q&A, explanations, or simple 1-2 step edits.\n"
                + "Rules: always send the COMPLETE ordered list; keep 1 step marked 'active' while working (multiple 'active' allowed only for parallel subagents/background jobs), "
                + "mark completed steps 'done' promptly, and mark all steps 'done' before finishing (or pass [] to clear obsolete steps).";

        Tool.Function.Parameter param = new Tool.Function.Parameter("object", props, Collections.singletonList("todos"));
        Tool.Function fn = new Tool.Function(TuiHostTools.TOOL_TODO_WRITE, description, param);
        return new Tool("function", fn);
    }

    static String buildModeTodoPromptAddon(String mode, boolean teamCollabEnabled) {
        if ("minimal".equalsIgnoreCase(mode)) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("For non-trivial multi-step tasks (3+ steps or multi-file changes), call `todo_write` alongside your first tool call ")
                .append("to publish and update a live checklist for the user (skip for pure Q&A or simple 1-2 step edits; keep statuses synchronized until done).");
        if (teamCollabEnabled) {
            sb.append(" When coordinating multiple teammates, track shared work on `team_task_*` and use `todo_write` only for your local lead checklist.");
        }
        return sb.toString();
    }

    static NormalizedTodosResult parseAndNormalizeTodos(ObjectNode args, boolean allowParallelActive) {
        ArrayNode arr = args == null ? null : CliJson.getArray(args, "todos");
        return normalizeTodoArray(arr, allowParallelActive);
    }

    static NormalizedTodosResult normalizeTodoArray(ArrayNode arr, boolean allowParallelActive) {
        List<Map<String, Object>> normalized = new ArrayList<Map<String, Object>>();
        int done = 0;
        int active = 0;
        int pending = 0;
        boolean coercedExtraActive = false;

        if (arr != null) {
            int limit = Math.min(arr.size(), MAX_TODOS);
            for (int i = 0; i < limit; i++) {
                ObjectNode item = CliJson.getObject(arr, i);
                if (item == null) {
                    continue;
                }
                String label = firstNonBlank(
                        CliJson.getString(item, "label"),
                        CliJson.getString(item, "content"),
                        CliJson.getString(item, "title"),
                        CliJson.getString(item, "step")
                );
                if (label == null) {
                    continue;
                }
                String id = firstNonBlank(CliJson.getString(item, "id"), String.valueOf(normalized.size() + 1));
                String activeForm = firstNonBlank(
                        CliJson.getString(item, "activeForm"),
                        CliJson.getString(item, "active_form"),
                        CliJson.getString(item, "inProgressLabel")
                );
                String status = normalizeTodoStatus(CliJson.getString(item, "status"));
                if ("active".equals(status) && !allowParallelActive && active >= 1) {
                    status = "pending";
                    coercedExtraActive = true;
                }
                if ("done".equals(status)) {
                    done++;
                } else if ("active".equals(status)) {
                    active++;
                } else {
                    pending++;
                }
                Map<String, Object> todo = new LinkedHashMap<String, Object>();
                todo.put("id", clip(id, 40));
                todo.put("label", clip(label, MAX_LABEL_CHARS));
                if (activeForm != null) {
                    todo.put("activeForm", clip(activeForm, MAX_LABEL_CHARS));
                }
                todo.put("status", status);
                normalized.add(todo);
            }
        }
        return new NormalizedTodosResult(normalized, done, active, pending, coercedExtraActive);
    }

    static String normalizeTodoStatus(String raw) {
        if (raw == null) {
            return "pending";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("done".equals(lower) || "completed".equals(lower) || "complete".equals(lower) || "finished".equals(lower)) {
            return "done";
        }
        if ("active".equals(lower) || "in_progress".equals(lower) || "in-progress".equals(lower)
                || "running".equals(lower) || "doing".equals(lower)) {
            return "active";
        }
        return "pending";
    }

    static List<Map<String, Object>> copyTodos(List<Map<String, Object>> todos) {
        if (todos == null || todos.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>(todos.size());
        for (Map<String, Object> item : todos) {
            if (item != null) {
                copy.add(new LinkedHashMap<String, Object>(item));
            }
        }
        return copy;
    }

    /**
     * Persists an unclipped structured todo snapshot into the session event log so large checklists
     * (&gt;1,200 chars), explicit clears on new turns, and interrupt freezes survive resume/rewind/redo
     * without truncation by default {@code TOOL_CALL}/{@code TOOL_RESULT} clipping.
     */
    static void persistTodosSnapshot(CodingSessionManager manager,
                                     ManagedCodingSession session,
                                     String turnId,
                                     List<Map<String, Object>> todos,
                                     String reason) {
        if (session == null) {
            return;
        }
        persistTodosSnapshot(manager, session.getSessionId(), session.getRunId(), turnId, todos, reason);
    }

    static void persistTodosSnapshot(CodingSessionManager manager,
                                     String sessionId,
                                     String runId,
                                     String turnId,
                                     List<Map<String, Object>> todos,
                                     String reason) {
        if (manager == null || isBlank(sessionId)) {
            return;
        }
        List<Map<String, Object>> copied = copyTodos(todos);
        NormalizedTodosResult normalized = normalizeTodoList(copied, true);
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("kind", EVENT_KIND_SESSION_TODOS);
        payload.put("reason", isBlank(reason) ? TuiHostTools.TOOL_TODO_WRITE : reason.trim());
        payload.put("todos", normalized.todos);
        payload.put("count", Integer.valueOf(normalized.todos.size()));
        try {
            manager.appendEvent(sessionId, SessionEvent.builder()
                    .eventId(UUID.randomUUID().toString())
                    .sessionId(sessionId)
                    .runId(isBlank(runId) ? null : runId.trim())
                    .turnId(isBlank(turnId) ? null : turnId.trim())
                    .type(SessionEventType.TASK_UPDATED)
                    .timestamp(System.currentTimeMillis())
                    .summary(formatTodoSummary(normalized))
                    .payload(payload)
                    .build());
        } catch (Exception ignored) {
        }
    }

    static NormalizedTodosResult normalizeTodoList(List<?> rawList, boolean allowParallelActive) {
        if (rawList == null || rawList.isEmpty()) {
            return new NormalizedTodosResult(Collections.<Map<String, Object>>emptyList(), 0, 0, 0, false);
        }
        List<Map<String, Object>> todos = new ArrayList<Map<String, Object>>();
        int done = 0;
        int active = 0;
        int pending = 0;
        boolean demotedExtraActive = false;
        int limit = Math.min(rawList.size(), MAX_TODOS);
        for (int i = 0; i < limit; i++) {
            Object rawItem = rawList.get(i);
            if (!(rawItem instanceof Map)) {
                continue;
            }
            Map<?, ?> node = (Map<?, ?>) rawItem;
            String label = firstNonBlank(asString(node.get("label")), asString(node.get("content")), asString(node.get("title")));
            if (label == null || label.isEmpty()) {
                continue;
            }
            label = clip(label, MAX_LABEL_CHARS);
            String id = firstNonBlank(asString(node.get("id")), String.valueOf(todos.size() + 1));
            String status = normalizeTodoStatus(asString(node.get("status")));
            if ("active".equals(status)) {
                if (!allowParallelActive && active >= 1) {
                    status = "pending";
                    demotedExtraActive = true;
                } else {
                    active++;
                }
            } else if ("done".equals(status)) {
                done++;
            } else {
                pending++;
            }
            String activeForm = firstNonBlank(asString(node.get("activeForm")), asString(node.get("active_form")));
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", id);
            item.put("label", label);
            if (activeForm != null && !activeForm.isEmpty()) {
                item.put("activeForm", clip(activeForm, MAX_LABEL_CHARS));
            }
            item.put("status", status);
            todos.add(item);
        }
        return new NormalizedTodosResult(todos, done, active, pending, demotedExtraActive);
    }

    /**
     * Rehydrates session-scoped todos from persisted SessionEvents using last-write-wins semantics
     * (mirroring DeepSeek Harness {@code todo/write} projections). Always clears existing list first
     * so sessions never leak todos across switches or rewinds.
     */
    static void restoreFromSessionEvents(List<Map<String, Object>> activeTodos, List<SessionEvent> events) {
        restoreFromSessionEventsInternal(activeTodos, events, null);
    }

    static void restoreAndTrackOnResume(List<Map<String, Object>> activeTodos,
                                        TurnTodoTracker tracker,
                                        CodingSessionManager manager,
                                        String sessionId) throws IOException {
        List<SessionEvent> events = manager == null || isBlank(sessionId)
                ? Collections.<SessionEvent>emptyList()
                : manager.listEvents(sessionId, null, null);
        restoreFromSessionEventsInternal(activeTodos, events, null);
        if (tracker != null) {
            tracker.reset();
            tracker.markCarryoverIfNonEmpty(activeTodos);
        }
    }

    /**
     * Rehydrates session-scoped todos restricted strictly to turn IDs still present in
     * {@code trajectoryEntries}, mirroring {@link SessionDeliverableSupport#pruneForRemainingTurnIds}.
     * Used after rewind/redo so discarded turns' todos never leak and redone turns are restored.
     */
    static void restoreFromSessionEventsForRemainingTurns(List<Map<String, Object>> activeTodos,
                                                          List<SessionEvent> events,
                                                          List<Map<String, Object>> trajectoryEntries) {
        Set<String> validTurnIds = new HashSet<String>();
        if (trajectoryEntries != null) {
            for (Map<String, Object> entry : trajectoryEntries) {
                if (entry == null) {
                    continue;
                }
                String turnId = asString(entry.get("turnId")).trim();
                if (!turnId.isEmpty()) {
                    validTurnIds.add(turnId);
                }
            }
        }
        restoreFromSessionEventsInternal(activeTodos, events, validTurnIds);
    }

    static void syncTodosAfterCheckpointTransition(List<Map<String, Object>> activeTodos,
                                                   TurnTodoTracker tracker,
                                                   CodingSessionManager manager,
                                                   String sessionId,
                                                   Map<String, Object> checkpointResult,
                                                   List<Map<String, Object>> trajectoryEntries) throws IOException {
        if (activeTodos == null || checkpointResult == null) {
            return;
        }
        boolean applied = Boolean.TRUE.equals(checkpointResult.get("rewound"))
                || Boolean.TRUE.equals(checkpointResult.get("redone"));
        if (!applied || TurnCheckpointService.MODE_CODE_ONLY.equals(asString(checkpointResult.get("mode")).trim())) {
            return;
        }
        List<SessionEvent> events = manager == null || isBlank(sessionId)
                ? Collections.<SessionEvent>emptyList()
                : manager.listEvents(sessionId, null, null);
        restoreFromSessionEventsForRemainingTurns(activeTodos, events, trajectoryEntries);
        if (tracker != null) {
            tracker.reset();
            tracker.markCarryoverIfNonEmpty(activeTodos);
        }
    }

    private static void restoreFromSessionEventsInternal(List<Map<String, Object>> activeTodos,
                                                         List<SessionEvent> events,
                                                         Set<String> validTurnIds) {
        if (activeTodos == null) {
            return;
        }
        activeTodos.clear();
        if (events == null || events.isEmpty()) {
            return;
        }
        List<Map<String, Object>> latest = null;
        for (SessionEvent ev : events) {
            if (ev == null) {
                continue;
            }
            if (validTurnIds != null) {
                String evTurnId = ev.getTurnId() == null ? "" : ev.getTurnId().trim();
                if (evTurnId.isEmpty() || !validTurnIds.contains(evTurnId)) {
                    continue;
                }
            }
            Map<String, Object> payload = ev.getPayload();
            if (payload == null) {
                continue;
            }
            if (ev.getType() == SessionEventType.TASK_UPDATED
                    && EVENT_KIND_SESSION_TODOS.equals(asString(payload.get("kind")).trim())) {
                Object rawTodos = payload.get("todos");
                if (rawTodos instanceof List) {
                    latest = normalizeTodoList((List<?>) rawTodos, true).todos;
                }
            } else if (ev.getType() == SessionEventType.TOOL_RESULT) {
                String toolName = firstNonBlank(asString(payload.get("tool")), asString(payload.get("name")));
                if (!TuiHostTools.TOOL_TODO_WRITE.equalsIgnoreCase(toolName)) {
                    continue;
                }
                String rawOutput = asString(payload.get("output")).trim();
                if (rawOutput.startsWith("{")) {
                    ObjectNode root = CliJson.parseObjectOrNull(rawOutput);
                    ArrayNode arr = root == null ? null : CliJson.getArray(root, "todos");
                    if (arr != null) {
                        latest = normalizeTodoArray(arr, true).todos;
                    }
                }
            } else if (ev.getType() == SessionEventType.TOOL_CALL) {
                String toolName = firstNonBlank(asString(payload.get("tool")), asString(payload.get("name")));
                if (TuiHostTools.TOOL_TODO_WRITE.equalsIgnoreCase(toolName)) {
                    Object rawArgs = payload.get("arguments");
                    ObjectNode argNode = rawArgs instanceof String ? CliJson.parseObjectOrNull((String) rawArgs) : null;
                    ArrayNode arr = argNode == null ? null : CliJson.getArray(argNode, "todos");
                    if (arr != null) {
                        latest = normalizeTodoArray(arr, true).todos;
                    }
                }
            }
        }
        if (latest != null && !latest.isEmpty()) {
            activeTodos.addAll(latest);
        }
    }

    /**
     * When a new user turn begins and every item in the previous checklist is already done,
     * retire the completed checklist so stale done items do not linger on unrelated follow-ups.
     */
    static boolean clearCompletedTodosOnNewTurn(List<Map<String, Object>> activeTodos) {
        if (activeTodos == null || activeTodos.isEmpty()) {
            return false;
        }
        for (Map<String, Object> item : activeTodos) {
            if (item == null || !"done".equals(normalizeTodoStatus(asString(item.get("status"))))) {
                return false;
            }
        }
        activeTodos.clear();
        return true;
    }

    /**
     * When a turn is cancelled or fails abnormally, transition any spinning 'active' item back to 'pending'
     * so the UI does not falsely show an item as actively running while idle.
     */
    static boolean freezeActiveTodosOnInterrupt(List<Map<String, Object>> activeTodos) {
        if (activeTodos == null || activeTodos.isEmpty()) {
            return false;
        }
        boolean changed = false;
        for (Map<String, Object> item : activeTodos) {
            if (item != null && "active".equals(normalizeTodoStatus(asString(item.get("status"))))) {
                item.put("status", "pending");
                changed = true;
            }
        }
        return changed;
    }

    static boolean hasUnfinishedTodos(List<Map<String, Object>> activeTodos) {
        if (activeTodos == null || activeTodos.isEmpty()) {
            return false;
        }
        for (Map<String, Object> item : activeTodos) {
            if (item != null && !"done".equals(normalizeTodoStatus(asString(item.get("status"))))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Builds a KV-cache-friendly append-only {@code <context source="Todo-state">} delta when:
     * 1) Compaction or session resume occurred while unfinished todos exist (prevents amnesia), OR
     * 2) The previous turn ended with unfinished todos (helps the model finish or clean them up), OR
     * 3) The previous turn executed >= 6 tool steps without ever touching {@code todo_write} (gentle reminder).
     * Never fires in {@code minimal} mode where {@code todo_write} is hidden.
     */
    static String buildTurnTodoContextDelta(List<Map<String, Object>> activeTodos,
                                            String mode,
                                            boolean forcePreserveUnfinished,
                                            int prevTurnNonTodoToolSteps,
                                            boolean prevTurnUsedTodo) {
        if ("minimal".equalsIgnoreCase(mode)) {
            return null;
        }
        boolean hasUnfinished = hasUnfinishedTodos(activeTodos);
        if (hasUnfinished && (forcePreserveUnfinished || prevTurnNonTodoToolSteps > 0 || !prevTurnUsedTodo)) {
            StringBuilder sb = new StringBuilder();
            sb.append("Active session checklist (update via `todo_write` as steps progress, or pass `[]` if the user switched to an unrelated topic):\n");
            int limit = Math.min(activeTodos.size(), 12);
            for (int i = 0; i < limit; i++) {
                Map<String, Object> item = activeTodos.get(i);
                if (item == null) {
                    continue;
                }
                String st = normalizeTodoStatus(asString(item.get("status")));
                String mark = "done".equals(st) ? "[x]" : ("active".equals(st) ? "[>]" : "[ ]");
                sb.append(mark).append(" ").append(asString(item.get("label"))).append("\n");
            }
            if (activeTodos.size() > limit) {
                sb.append("... (+").append(activeTodos.size() - limit).append(" more)\n");
            }
            return sb.toString().trim();
        }
        if (!hasUnfinished && !prevTurnUsedTodo && prevTurnNonTodoToolSteps >= STALE_REMINDER_MIN_TOOL_STEPS) {
            return "Gentle reminder: the previous turn ran " + prevTurnNonTodoToolSteps
                    + " tool steps without updating the live checklist. If the next request is multi-step (3+ steps), "
                    + "call `todo_write` alongside your first tool call so the user can track progress; ignore if not applicable.";
        }
        return null;
    }

    static String summarizeTodoArgs(String argsJson) {
        ObjectNode obj = CliJson.parseObjectOrNull(argsJson);
        if (obj == null) {
            return "任务清单";
        }
        ArrayNode arr = CliJson.getArray(obj, "todos");
        if (arr == null) {
            return "任务清单";
        }
        return formatTodoSummary(normalizeTodoArray(arr, true));
    }

    static String summarizeTodoOutput(String argsJson, String outputJson, boolean failed) {
        if (failed) {
            return "更新任务清单失败";
        }
        ObjectNode out = CliJson.parseObjectOrNull(outputJson);
        ArrayNode arr = out == null ? null : CliJson.getArray(out, "todos");
        if (arr != null) {
            return formatTodoSummary(normalizeTodoArray(arr, true));
        }
        return summarizeTodoArgs(argsJson);
    }

    private static String formatTodoSummary(NormalizedTodosResult res) {
        if (res == null || res.todos.isEmpty()) {
            return "已清空任务清单";
        }
        int total = res.todos.size();
        if (res.doneCount == total) {
            return total + "/" + total + " 已完成";
        }
        String focus = null;
        for (Map<String, Object> item : res.todos) {
            if ("active".equals(item.get("status"))) {
                focus = firstNonBlank(asString(item.get("activeForm")), asString(item.get("label")));
                break;
            }
        }
        if (focus == null) {
            for (Map<String, Object> item : res.todos) {
                if ("pending".equals(item.get("status"))) {
                    focus = asString(item.get("label"));
                    break;
                }
            }
        }
        String ratio = res.doneCount + "/" + total;
        if (focus == null || focus.isEmpty()) {
            return ratio + " 项任务";
        }
        return ratio + " · " + clip(focus, 56);
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        String flat = text.replace('\r', ' ').replace('\n', ' ').trim();
        if (flat.length() <= max) {
            return flat;
        }
        return flat.substring(0, Math.max(1, max - 1)) + "…";
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
