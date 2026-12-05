package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.acp.AcpToolApprovalDecorator;
import io.github.lnyocly.ai4j.cli.session.CodingSessionManager;
import io.github.lnyocly.ai4j.cli.session.DefaultCodingSessionManager;
import io.github.lnyocly.ai4j.cli.session.FileSessionEventStore;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import org.junit.Assert;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class SessionTodoSupportTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    public void todoWriteSchemaContainsNestedPropertiesEnumAndStrictSupport() throws Exception {
        Tool tool = SessionTodoSupport.buildTodoWriteTool();
        Assert.assertNotNull(tool);
        Assert.assertEquals("todo_write", tool.getFunction().getName());
        Assert.assertTrue(tool.getFunction().getDescription().contains("When to use"));
        Assert.assertTrue(tool.getFunction().getDescription().contains("When NOT to use"));

        String json = MAPPER.writeValueAsString(tool);
        JsonNode root = MAPPER.readTree(json);
        JsonNode items = root.path("function").path("parameters").path("properties").path("todos").path("items");
        Assert.assertEquals("object", items.path("type").asText());
        Assert.assertEquals("string", items.path("properties").path("id").path("type").asText());
        Assert.assertEquals("string", items.path("properties").path("label").path("type").asText());
        Assert.assertEquals("string", items.path("properties").path("activeForm").path("type").asText());
        JsonNode statusEnum = items.path("properties").path("status").path("enum");
        Assert.assertTrue(statusEnum.isArray());
        Assert.assertEquals(3, statusEnum.size());
        Assert.assertEquals("pending", statusEnum.get(0).asText());
        Assert.assertEquals("active", statusEnum.get(1).asText());
        Assert.assertEquals("done", statusEnum.get(2).asText());
        Assert.assertEquals(3, items.path("required").size());

        // Strict schema recursive enforcement should also set additionalProperties=false and nullable optional fields
        tool.getFunction().getParameters().enforceStrictSchema();
        JsonNode strictRoot = MAPPER.readTree(MAPPER.writeValueAsString(tool));
        JsonNode strictItems = strictRoot.path("function").path("parameters").path("properties").path("todos").path("items");
        Assert.assertFalse(strictItems.path("additionalProperties").asBoolean(true));
        Assert.assertTrue(strictItems.path("properties").path("activeForm").path("type").isArray());
        Assert.assertEquals(4, strictItems.path("required").size());
    }

    @Test
    public void promptAddonGuidesStandardAndTeamWhileSkippingMinimal() {
        Assert.assertNull(SessionTodoSupport.buildModeTodoPromptAddon("minimal", false));
        String standard = SessionTodoSupport.buildModeTodoPromptAddon("standard", false);
        Assert.assertNotNull(standard);
        Assert.assertTrue(standard.contains("todo_write"));
        Assert.assertTrue(standard.contains("3+ steps"));
        String team = SessionTodoSupport.buildModeTodoPromptAddon("standard", true);
        Assert.assertTrue(team.contains("team_task_*"));
    }

    @Test
    public void normalizeEnforcesSingleActiveWhenNotParallelAndPreservesActiveForm() {
        String raw = "{\"todos\":["
                + "{\"id\":\"1\",\"label\":\"Inspect codebase\",\"status\":\"completed\"},"
                + "{\"id\":\"2\",\"content\":\"Fix auth filter\",\"activeForm\":\"Fixing auth filter\",\"status\":\"in_progress\"},"
                + "{\"id\":\"3\",\"title\":\"Run tests\",\"status\":\"active\"}"
                + "]}";
        ObjectNode args = CliJson.parseObjectOrNull(raw);
        SessionTodoSupport.NormalizedTodosResult single = SessionTodoSupport.parseAndNormalizeTodos(args, false);
        Assert.assertEquals(3, single.todos.size());
        Assert.assertEquals(1, single.doneCount);
        Assert.assertEquals(1, single.activeCount);
        Assert.assertEquals(1, single.pendingCount);
        Assert.assertTrue(single.coercedExtraActive);
        Assert.assertEquals("done", single.todos.get(0).get("status"));
        Assert.assertEquals("active", single.todos.get(1).get("status"));
        Assert.assertEquals("Fixing auth filter", single.todos.get(1).get("activeForm"));
        Assert.assertEquals("pending", single.todos.get(2).get("status"));

        Map<String, Object> payload = single.toToolResultPayload();
        Assert.assertEquals(Boolean.TRUE, payload.get("ok"));
        Assert.assertNotNull(payload.get("note"));
        Assert.assertTrue(payload.get("todos") instanceof List);

        SessionTodoSupport.NormalizedTodosResult parallel = SessionTodoSupport.parseAndNormalizeTodos(args, true);
        Assert.assertEquals(2, parallel.activeCount);
        Assert.assertFalse(parallel.coercedExtraActive);
    }

    @Test
    public void restoresLatestTodosFromSessionEventsAndIsolatesAcrossSessions() {
        List<Map<String, Object>> activeTodos = new ArrayList<Map<String, Object>>();
        Map<String, Object> stale = new LinkedHashMap<String, Object>();
        stale.put("id", "old");
        stale.put("label", "Stale from another session");
        stale.put("status", "active");
        activeTodos.add(stale);

        // Resuming an empty session clears previous session's todos
        SessionTodoSupport.restoreFromSessionEvents(activeTodos, Collections.<SessionEvent>emptyList());
        Assert.assertTrue(activeTodos.isEmpty());

        Map<String, Object> firstPayload = new LinkedHashMap<String, Object>();
        firstPayload.put("tool", "todo_write");
        firstPayload.put("output", "{\"ok\":true,\"todos\":[{\"id\":\"1\",\"label\":\"Step A\",\"status\":\"active\"}]}");
        SessionEvent ev1 = SessionEvent.builder()
                .type(SessionEventType.TOOL_RESULT)
                .payload(firstPayload)
                .build();

        Map<String, Object> secondPayload = new LinkedHashMap<String, Object>();
        secondPayload.put("tool", "todo_write");
        secondPayload.put("output", "{\"ok\":true,\"todos\":[{\"id\":\"1\",\"label\":\"Step A\",\"status\":\"done\"},{\"id\":\"2\",\"label\":\"Step B\",\"activeForm\":\"Running Step B\",\"status\":\"active\"}]}");
        SessionEvent ev2 = SessionEvent.builder()
                .type(SessionEventType.TOOL_RESULT)
                .payload(secondPayload)
                .build();

        SessionTodoSupport.restoreFromSessionEvents(activeTodos, Arrays.asList(ev1, ev2));
        Assert.assertEquals(2, activeTodos.size());
        Assert.assertEquals("done", activeTodos.get(0).get("status"));
        Assert.assertEquals("active", activeTodos.get(1).get("status"));
        Assert.assertEquals("Running Step B", activeTodos.get(1).get("activeForm"));
    }

    @Test
    public void clearsAllDoneTodosOnNewTurnAndFreezesActiveOnInterrupt() {
        List<Map<String, Object>> todos = new ArrayList<Map<String, Object>>();
        Map<String, Object> a = new LinkedHashMap<String, Object>();
        a.put("id", "1");
        a.put("label", "Build");
        a.put("status", "done");
        Map<String, Object> b = new LinkedHashMap<String, Object>();
        b.put("id", "2");
        b.put("label", "Verify");
        b.put("status", "active");
        todos.add(a);
        todos.add(b);

        Assert.assertFalse(SessionTodoSupport.clearCompletedTodosOnNewTurn(todos));
        Assert.assertTrue(SessionTodoSupport.freezeActiveTodosOnInterrupt(todos));
        Assert.assertEquals("pending", todos.get(1).get("status"));

        todos.get(1).put("status", "done");
        Assert.assertTrue(SessionTodoSupport.clearCompletedTodosOnNewTurn(todos));
        Assert.assertTrue(todos.isEmpty());
    }

    @Test
    public void trackerEmitsCompactionCarryoverAndStaleReminderWithoutFiringInMinimal() {
        SessionTodoSupport.TurnTodoTracker tracker = new SessionTodoSupport.TurnTodoTracker();
        List<Map<String, Object>> empty = new ArrayList<Map<String, Object>>();

        tracker.beginTurn();
        for (int i = 0; i < 6; i++) {
            tracker.recordToolCall("read_file");
        }
        tracker.finishTurn(false, empty);

        Assert.assertNull(SessionTodoSupport.buildTurnTodoContextDelta(empty, "minimal", false, 6, false));
        String reminder = tracker.consumeContextDelta(empty, "standard");
        Assert.assertNotNull(reminder);
        Assert.assertTrue(reminder.contains("todo_write"));
        // Consuming once resets counter so it does not spam
        Assert.assertNull(tracker.consumeContextDelta(empty, "standard"));

        List<Map<String, Object>> unfinished = new ArrayList<Map<String, Object>>();
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("id", "1");
        item.put("label", "Run integration suite");
        item.put("status", "pending");
        unfinished.add(item);
        tracker.markCarryoverIfNonEmpty(unfinished);
        String carryover = tracker.consumeContextDelta(unfinished, "standard");
        Assert.assertNotNull(carryover);
        Assert.assertTrue(carryover.contains("Run integration suite"));
    }

    @Test
    public void summarizesTodoArgsAndOutputsCleanly() {
        String args = "{\"todos\":[{\"id\":\"1\",\"label\":\"Read files\",\"status\":\"done\"},{\"id\":\"2\",\"label\":\"Fix bug\",\"activeForm\":\"Fixing auth bug\",\"status\":\"active\"},{\"id\":\"3\",\"label\":\"Test\",\"status\":\"pending\"}]}";
        Assert.assertEquals("1/3 · Fixing auth bug", SessionTodoSupport.summarizeTodoArgs(args));
        Assert.assertEquals("已清空任务清单", SessionTodoSupport.summarizeTodoArgs("{\"todos\":[]}"));
        Assert.assertEquals("2/2 已完成", SessionTodoSupport.summarizeTodoArgs("{\"todos\":[{\"id\":\"1\",\"label\":\"A\",\"status\":\"done\"},{\"id\":\"2\",\"label\":\"B\",\"status\":\"done\"}]}"));
    }

    @Test
    public void todoWriteIsExemptFromManualApprovalGate() throws Exception {
        final AtomicInteger approvalPrompts = new AtomicInteger(0);
        AcpToolApprovalDecorator decorator = new AcpToolApprovalDecorator(
                ApprovalMode.MANUAL,
                new AcpToolApprovalDecorator.PermissionGateway() {
                    @Override
                    public AcpToolApprovalDecorator.PermissionDecision requestApproval(String toolName,
                                                                                       AgentToolCall call,
                                                                                       Map<String, Object> rawInput) {
                        approvalPrompts.incrementAndGet();
                        return new AcpToolApprovalDecorator.PermissionDecision(false, "reject");
                    }
                }
        );
        ToolExecutor wrapped = decorator.decorate("todo_write", new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) {
                return "{\"ok\":true}";
            }
        });
        String out = wrapped.execute(AgentToolCall.builder().name("todo_write").arguments("{\"todos\":[]}").build());
        Assert.assertEquals("{\"ok\":true}", out);
        Assert.assertEquals(0, approvalPrompts.get());
    }

    @Test
    public void restoreIgnoresUnrelatedToolResultsContainingTodosField() {
        List<Map<String, Object>> active = new ArrayList<Map<String, Object>>();

        Map<String, Object> todoResultPayload = new LinkedHashMap<String, Object>();
        todoResultPayload.put("tool", "todo_write");
        todoResultPayload.put("output", "{\"ok\":true,\"todos\":[{\"id\":\"1\",\"label\":\"Real task\",\"status\":\"active\"}]}");
        SessionEvent realTodoEv = SessionEvent.builder()
                .sessionId("sess-b2")
                .turnId("turn-1")
                .type(SessionEventType.TOOL_RESULT)
                .payload(todoResultPayload)
                .build();

        Map<String, Object> bashPayload = new LinkedHashMap<String, Object>();
        bashPayload.put("tool", "bash");
        bashPayload.put("output", "{\"todos\":[{\"id\":\"99\",\"label\":\"Corrupted from bash\",\"status\":\"done\"}]}");
        SessionEvent bashEv = SessionEvent.builder()
                .sessionId("sess-b2")
                .turnId("turn-1")
                .type(SessionEventType.TOOL_RESULT)
                .payload(bashPayload)
                .build();

        Map<String, Object> readFilePayload = new LinkedHashMap<String, Object>();
        readFilePayload.put("tool", "read_file");
        readFilePayload.put("output", "{\"todos\":[]}");
        SessionEvent readFileEv = SessionEvent.builder()
                .sessionId("sess-b2")
                .turnId("turn-1")
                .type(SessionEventType.TOOL_RESULT)
                .payload(readFilePayload)
                .build();

        SessionTodoSupport.restoreFromSessionEvents(active, Arrays.asList(realTodoEv, bashEv, readFileEv));
        Assert.assertEquals(1, active.size());
        Assert.assertEquals("Real task", active.get(0).get("label"));
        Assert.assertEquals("active", active.get(0).get("status"));
    }

    @Test
    public void persistsAndReplaysLargeChecklistExceeding1200CharsLosslessly() throws Exception {
        Path tempDir = Files.createTempDirectory("ai4j-todo-large-replay");
        CodingSessionManager manager = new DefaultCodingSessionManager(null, new FileSessionEventStore(tempDir));
        String sid = "sess-large-todos";

        List<Map<String, Object>> largeTodos = new ArrayList<Map<String, Object>>();
        for (int i = 1; i <= 10; i++) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", String.valueOf(i));
            item.put("label", "Inspect and update module component number " + i + " with full schema validation and regression tests");
            item.put("activeForm", "Updating module component number " + i + " and running full regression verification");
            item.put("status", i <= 3 ? "done" : (i == 4 ? "active" : "pending"));
            largeTodos.add(item);
        }
        String fullJson = CliJson.toJson(Collections.singletonMap("todos", largeTodos));
        Assert.assertTrue("Expected serialized checklist to exceed 1200 chars", fullJson.length() > 1500);

        // Simulate runtime default 1200-char clipping on TOOL_CALL and TOOL_RESULT alongside unclipped TASK_UPDATED
        String truncatedJson = fullJson.substring(0, 1200);
        Map<String, Object> clippedCallPayload = new LinkedHashMap<String, Object>();
        clippedCallPayload.put("tool", "todo_write");
        clippedCallPayload.put("arguments", truncatedJson);
        manager.appendEvent(sid, SessionEvent.builder()
                .eventId("ev-call")
                .sessionId(sid)
                .turnId("turn-1")
                .type(SessionEventType.TOOL_CALL)
                .payload(clippedCallPayload)
                .build());

        SessionTodoSupport.persistTodosSnapshot(manager, sid, "run-1", "turn-1", largeTodos, TuiHostTools.TOOL_TODO_WRITE);

        Map<String, Object> clippedResultPayload = new LinkedHashMap<String, Object>();
        clippedResultPayload.put("tool", "todo_write");
        clippedResultPayload.put("output", truncatedJson);
        manager.appendEvent(sid, SessionEvent.builder()
                .eventId("ev-result")
                .sessionId(sid)
                .turnId("turn-1")
                .type(SessionEventType.TOOL_RESULT)
                .payload(clippedResultPayload)
                .build());

        List<SessionEvent> replayed = manager.listEvents(sid, null, null);
        List<Map<String, Object>> restored = new ArrayList<Map<String, Object>>();
        SessionTodoSupport.restoreFromSessionEvents(restored, replayed);
        Assert.assertEquals(10, restored.size());
        Assert.assertEquals("done", restored.get(2).get("status"));
        Assert.assertEquals("active", restored.get(3).get("status"));
        Assert.assertEquals("Updating module component number 4 and running full regression verification", restored.get(3).get("activeForm"));
        Assert.assertEquals("pending", restored.get(9).get("status"));
    }

    @Test
    public void rewindAndRedoFilterTodosByRemainingTrajectoryTurns() throws Exception {
        Path tempDir = Files.createTempDirectory("ai4j-todo-rewind-redo");
        CodingSessionManager manager = new DefaultCodingSessionManager(null, new FileSessionEventStore(tempDir));
        String sid = "sess-rewind";

        Map<String, Object> t1Item = new LinkedHashMap<String, Object>();
        t1Item.put("id", "1");
        t1Item.put("label", "Turn 1 task");
        t1Item.put("status", "active");
        SessionTodoSupport.persistTodosSnapshot(manager, sid, "run-1", "turn-1", Collections.singletonList(t1Item), TuiHostTools.TOOL_TODO_WRITE);

        Map<String, Object> t2ItemA = new LinkedHashMap<String, Object>();
        t2ItemA.put("id", "1");
        t2ItemA.put("label", "Turn 1 task");
        t2ItemA.put("status", "done");
        Map<String, Object> t2ItemB = new LinkedHashMap<String, Object>();
        t2ItemB.put("id", "2");
        t2ItemB.put("label", "Turn 2 future task");
        t2ItemB.put("status", "active");
        SessionTodoSupport.persistTodosSnapshot(manager, sid, "run-1", "turn-2", Arrays.asList(t2ItemA, t2ItemB), TuiHostTools.TOOL_TODO_WRITE);

        List<Map<String, Object>> active = new ArrayList<Map<String, Object>>(Arrays.asList(t2ItemA, t2ItemB));
        SessionTodoSupport.TurnTodoTracker tracker = new SessionTodoSupport.TurnTodoTracker();

        // 1. Rewind Turn 2 (conversation_only): only turn-1 remains in trajectory
        Map<String, Object> rewindTurn2Res = new LinkedHashMap<String, Object>();
        rewindTurn2Res.put("rewound", Boolean.TRUE);
        rewindTurn2Res.put("mode", TurnCheckpointService.MODE_CONVERSATION_ONLY);
        List<Map<String, Object>> trajTurn1Only = Collections.<Map<String, Object>>singletonList(
                Collections.<String, Object>singletonMap("turnId", "turn-1")
        );
        SessionTodoSupport.syncTodosAfterCheckpointTransition(active, tracker, manager, sid, rewindTurn2Res, trajTurn1Only);
        Assert.assertEquals(1, active.size());
        Assert.assertEquals("Turn 1 task", active.get(0).get("label"));
        Assert.assertEquals("active", active.get(0).get("status"));
        String carryoverTurn1 = tracker.consumeContextDelta(active, "standard");
        Assert.assertNotNull(carryoverTurn1);
        Assert.assertTrue(carryoverTurn1.contains("Turn 1 task"));
        Assert.assertFalse(carryoverTurn1.contains("Turn 2 future task"));

        // 2. Rewind Turn 1 (both): zero turns remain -> activeTodos empty, no stale carryover injected
        Map<String, Object> rewindTurn1Res = new LinkedHashMap<String, Object>();
        rewindTurn1Res.put("rewound", Boolean.TRUE);
        rewindTurn1Res.put("mode", TurnCheckpointService.MODE_BOTH);
        SessionTodoSupport.syncTodosAfterCheckpointTransition(active, tracker, manager, sid, rewindTurn1Res, Collections.<Map<String, Object>>emptyList());
        Assert.assertTrue(active.isEmpty());
        Assert.assertNull(tracker.consumeContextDelta(active, "standard"));

        // 3. Redo back to Turn 1 + Turn 2: activeTodos restored to Turn 2 checklist
        Map<String, Object> redoRes = new LinkedHashMap<String, Object>();
        redoRes.put("redone", Boolean.TRUE);
        redoRes.put("mode", TurnCheckpointService.MODE_BOTH);
        List<Map<String, Object>> trajBothTurns = Arrays.<Map<String, Object>>asList(
                Collections.<String, Object>singletonMap("turnId", "turn-1"),
                Collections.<String, Object>singletonMap("turnId", "turn-2")
        );
        SessionTodoSupport.syncTodosAfterCheckpointTransition(active, tracker, manager, sid, redoRes, trajBothTurns);
        Assert.assertEquals(2, active.size());
        Assert.assertEquals("Turn 2 future task", active.get(1).get("label"));

        // 4. code_only rewind must leave activeTodos untouched
        Map<String, Object> codeOnlyRes = new LinkedHashMap<String, Object>();
        codeOnlyRes.put("rewound", Boolean.TRUE);
        codeOnlyRes.put("mode", TurnCheckpointService.MODE_CODE_ONLY);
        SessionTodoSupport.syncTodosAfterCheckpointTransition(active, tracker, manager, sid, codeOnlyRes, Collections.<Map<String, Object>>emptyList());
        Assert.assertEquals(2, active.size());
    }

    @Test
    public void persistedClearCompletedEventPreventsStaleResurrectionOnResume() throws Exception {
        Path tempDir = Files.createTempDirectory("ai4j-todo-clear-persist");
        CodingSessionManager manager = new DefaultCodingSessionManager(null, new FileSessionEventStore(tempDir));
        String sid = "sess-clear";

        Map<String, Object> doneItem = new LinkedHashMap<String, Object>();
        doneItem.put("id", "1");
        doneItem.put("label", "Finished task");
        doneItem.put("status", "done");
        SessionTodoSupport.persistTodosSnapshot(manager, sid, "run-1", "turn-1", Collections.singletonList(doneItem), TuiHostTools.TOOL_TODO_WRITE);
        SessionTodoSupport.persistTodosSnapshot(manager, sid, "run-1", "turn-2", Collections.<Map<String, Object>>emptyList(), "new_turn_clear_completed");

        List<SessionEvent> events = manager.listEvents(sid, null, null);
        List<Map<String, Object>> resumed = new ArrayList<Map<String, Object>>();
        SessionTodoSupport.restoreFromSessionEvents(resumed, events);
        Assert.assertTrue("Explicit clear event on turn-2 should keep resumed todos empty", resumed.isEmpty());

        // Rewinding turn-2 restores turn-1's completed checklist
        SessionTodoSupport.restoreFromSessionEventsForRemainingTurns(
                resumed,
                events,
                Collections.<Map<String, Object>>singletonList(Collections.<String, Object>singletonMap("turnId", "turn-1"))
        );
        Assert.assertEquals(1, resumed.size());
        Assert.assertEquals("Finished task", resumed.get(0).get("label"));
    }
}
