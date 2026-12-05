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
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import org.junit.Assert;
import org.junit.Test;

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
}
