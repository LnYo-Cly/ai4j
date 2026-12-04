package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolExecution;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public class HarnessManagementToolExecutorTest {

    private Path directory;

    @Before
    public void setUp() throws Exception {
        directory = Files.createTempDirectory("ai4j-harness-management-test-");
    }

    @After
    public void tearDown() throws Exception {
        if (directory != null && Files.exists(directory)) {
            Files.walk(directory)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (Exception ignored) {
                            // Best effort cleanup of the test directory.
                        }
                    });
        }
    }

    @Test
    public void managementCommandsInheritScopeAndCannotReadAnotherScope() throws Exception {
        HarnessCommandGateway gateway = gateway("scope-management");
        ExecutionRecord execution = gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("execution-shop-a")
                .scopeKey("shop-a")
                .sessionId("customer-session-a")
                .build());
        HarnessExecutionContext context = new HarnessExecutionContext(
                gateway, execution.getExecutionId(), null, execution.getSessionId(),
                execution.getScopeKey(), execution.getRunId(), HarnessActor.agent("support-agent"), null);
        HarnessManagementToolExecutor tools = new HarnessManagementToolExecutor(context);

        TaskRecord first = HarnessJson.fromJson(result(tools, "task-create-shop-a-1",
                HarnessToolNames.TASK_MANAGE,
                "{\"operation\":\"create\",\"taskId\":\"task-shop-a-1\"," 
                        + "\"title\":\"Investigate refund\"}"), TaskRecord.class);
        Assert.assertEquals("shop-a", first.getScopeKey());
        Assert.assertEquals(first.getTaskId(), context.getTaskId());

        TaskRecord second = HarnessJson.fromJson(result(tools, "task-create-shop-a-2",
                HarnessToolNames.TASK_MANAGE,
                "{\"operation\":\"create\",\"taskId\":\"task-shop-a-2\"," 
                        + "\"title\":\"Check replacement\"}"), TaskRecord.class);
        Assert.assertEquals("shop-a", second.getScopeKey());

        TaskRecord foreign = gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-shop-b")
                .scopeKey("shop-b")
                .title("Foreign task")
                .build());
        Assert.assertNotNull(foreign);

        String view = result(tools, HarnessToolNames.CONTEXT_GET, "{}");
        Assert.assertTrue(view.contains("task-shop-a-1"));
        Assert.assertTrue(view.contains("task-shop-a-2"));
        Assert.assertFalse(view.contains("task-shop-b"));

        try {
            result(tools, HarnessToolNames.TASK_MANAGE,
                    "{\"operation\":\"get\",\"taskId\":\"task-shop-b\"}");
            Assert.fail("a scoped Agent must not read another scope");
        } catch (HarnessConflictException expected) {
            Assert.assertTrue(expected.getMessage().contains("outside"));
        }

        try {
            result(tools, HarnessToolNames.TASK_MANAGE,
                    "{\"operation\":\"create\",\"scopeKey\":\"shop-b\","
                            + "\"title\":\"Cross-scope task\"}");
            Assert.fail("a scoped Agent must not choose another write scope");
        } catch (HarnessConflictException expected) {
            Assert.assertTrue(expected.getMessage().contains("outside"));
        }
        gateway.close();
    }

    @Test
    public void relationManagementUsesGatewayValidationAndScopeProjection() throws Exception {
        HarnessCommandGateway gateway = gateway("relation-management");
        ExecutionRecord execution = gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("execution-relation")
                .scopeKey("project-a")
                .build());
        HarnessExecutionContext context = new HarnessExecutionContext(
                gateway, execution.getExecutionId(), null, null,
                execution.getScopeKey(), execution.getRunId(), HarnessActor.agent("coding-agent"), null);
        HarnessManagementToolExecutor tools = new HarnessManagementToolExecutor(context);
        TaskRecord from = gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-from")
                .scopeKey("project-a")
                .title("Source")
                .build());
        TaskRecord to = gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-to")
                .scopeKey("project-a")
                .title("Target")
                .build());

        RelationRecord relation = HarnessJson.fromJson(result(tools, HarnessToolNames.RELATION_MANAGE,
                "{\"operation\":\"create\",\"type\":\"SUPPORTS\","
                        + "\"fromKind\":\"TASK\",\"fromId\":\"task-from\","
                        + "\"toKind\":\"TASK\",\"toId\":\"task-to\"}"), RelationRecord.class);
        Assert.assertEquals(RelationType.SUPPORTS, relation.getType());
        Assert.assertEquals("project-a", relation.getScopeKey());
        Assert.assertEquals(1, gateway.listRelationsInScope("project-a").size());
        Assert.assertEquals(0, gateway.listRelationsInScope("project-b").size());

        String listed = result(tools, HarnessToolNames.RELATION_MANAGE,
                "{\"operation\":\"list\"}");
        Assert.assertTrue(listed.contains(relation.getRelationId()));
        String fetched = result(tools, HarnessToolNames.RELATION_MANAGE,
                "{\"operation\":\"get\",\"relationId\":\""
                        + relation.getRelationId() + "\"}");
        Assert.assertTrue(fetched.contains(relation.getRelationId()));

        TaskRecord foreign = gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-foreign")
                .scopeKey("project-b")
                .title("Foreign")
                .build());
        try {
            result(tools, HarnessToolNames.RELATION_MANAGE,
                    "{\"operation\":\"add\",\"type\":\"SUPPORTS\","
                            + "\"fromKind\":\"TASK\",\"fromId\":\""
                            + from.getTaskId() + "\",\"toKind\":\"TASK\",\"toId\":\""
                            + foreign.getTaskId() + "\"}");
            Assert.fail("relation endpoints from different scopes must be rejected");
        } catch (HarnessConflictException expected) {
            Assert.assertTrue(expected.getMessage().contains("scope"));
        }
        gateway.close();
    }

    @Test
    public void repeatedTaskCreateCallIsIdempotentWithoutExplicitKey() throws Exception {
        HarnessCommandGateway gateway = gateway("task-create-idempotency");
        gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("execution-1")
                .scopeKey("project-a")
                .sessionId("session-1")
                .runId("run-1")
                .build());
        HarnessExecutionContext context = new HarnessExecutionContext(
                gateway, "execution-1", null, "session-1", "project-a", "run-1",
                HarnessActor.agent("test-agent"), null);
        HarnessManagementToolExecutor tools = new HarnessManagementToolExecutor(context);
        AgentToolCall call = AgentToolCall.builder()
                .name(HarnessToolNames.TASK_MANAGE)
                .callId("task-create-call")
                .arguments("{\"operation\":\"create\",\"taskId\":\"first-task\","
                        + "\"title\":\"Discovered work\"}")
                .type("function_call")
                .build();

        TaskRecord first = HarnessJson.fromJson(result(tools, call), TaskRecord.class);
        TaskRecord repeated = HarnessJson.fromJson(result(tools, call), TaskRecord.class);

        Assert.assertEquals(first.getTaskId(), repeated.getTaskId());
        Assert.assertEquals(1, gateway.listTasks("project-a").size());
        gateway.close();
    }

    @Test
    public void taskManageSchemaExposesOptionalRoutingFields() {
        List<Object> tools = new HarnessToolRegistry(null).getTools();
        Tool taskTool = null;
        for (Object candidate : tools) {
            if (candidate instanceof Tool
                    && HarnessToolNames.TASK_MANAGE.equals(((Tool) candidate).getFunction().getName())) {
                taskTool = (Tool) candidate;
                break;
            }
        }
        Assert.assertNotNull(taskTool);
        Tool.Function.Parameter parameters = taskTool.getFunction().getParameters();
        Assert.assertNotNull(parameters);
        Assert.assertEquals(Collections.singletonList("operation"), parameters.getRequired());

        Map<String, Tool.Function.Property> properties = parameters.getProperties();
        assertPropertyType(properties, "workId", "string");
        assertPropertyType(properties, "verticalKind", "string");
        assertPropertyType(properties, "targetNodeId", "string");
        assertPropertyType(properties, "requiredTags", "array");
        assertPropertyType(properties, "assignedAgentId", "string");
    }

    @Test
    public void taskManageCreateForwardsOptionalRoutingFields() throws Exception {
        HarnessCommandGateway gateway = gateway("task-create-routing");
        ExecutionRecord execution = gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("execution-routing")
                .scopeKey("project-routing")
                .sessionId("session-routing")
                .build());
        HarnessExecutionContext context = new HarnessExecutionContext(
                gateway, execution.getExecutionId(), null, execution.getSessionId(),
                execution.getScopeKey(), execution.getRunId(), HarnessActor.agent("ceo-agent"), null);
        HarnessManagementToolExecutor tools = new HarnessManagementToolExecutor(context);

        TaskRecord created = HarnessJson.fromJson(result(tools, "task-create-routing-call",
                HarnessToolNames.TASK_MANAGE,
                "{\"operation\":\"create\","
                        + "\"taskId\":\"task-routed-1\","
                        + "\"title\":\"Run GPU benchmark\","
                        + "\"goal\":\"Verify throughput on target node\","
                        + "\"workId\":\"work-perf-q4\","
                        + "\"verticalKind\":\"research\","
                        + "\"targetNodeId\":\"node-gpu-01\","
                        + "\"requiredTags\":[\"gpu\",\"linux\",\" \"],"
                        + "\"assignedAgentId\":\"agent-bench-worker\"}"), TaskRecord.class);

        Assert.assertEquals("task-routed-1", created.getTaskId());
        Assert.assertEquals("work-perf-q4", created.getWorkId());
        Assert.assertEquals("research", created.getVerticalKind());
        Assert.assertEquals("node-gpu-01", created.getTargetNodeId());
        Assert.assertEquals(Arrays.asList("gpu", "linux"), created.getRequiredTags());
        Assert.assertEquals("agent-bench-worker", created.getAssignedAgentId());

        TaskRecord persisted = gateway.getTask("task-routed-1");
        Assert.assertNotNull(persisted);
        Assert.assertEquals("work-perf-q4", persisted.getWorkId());
        Assert.assertEquals("research", persisted.getVerticalKind());
        Assert.assertEquals("node-gpu-01", persisted.getTargetNodeId());
        Assert.assertEquals(Arrays.asList("gpu", "linux"), persisted.getRequiredTags());
        Assert.assertEquals("agent-bench-worker", persisted.getAssignedAgentId());
        gateway.close();
    }

    @Test
    public void taskManageCreateHandlesMissingAndEmptyRoutingFieldsSafely() throws Exception {
        HarnessCommandGateway gateway = gateway("task-create-routing-defaults");
        ExecutionRecord execution = gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("execution-defaults")
                .scopeKey("project-defaults")
                .sessionId("session-defaults")
                .build());
        HarnessExecutionContext context = new HarnessExecutionContext(
                gateway, execution.getExecutionId(), null, execution.getSessionId(),
                execution.getScopeKey(), execution.getRunId(), HarnessActor.agent("ceo-agent"), null);
        HarnessManagementToolExecutor tools = new HarnessManagementToolExecutor(context);

        TaskRecord omitted = HarnessJson.fromJson(result(tools, "task-create-omitted",
                HarnessToolNames.TASK_MANAGE,
                "{\"operation\":\"create\",\"taskId\":\"task-omitted\",\"title\":\"Minimal task\"}"),
                TaskRecord.class);
        Assert.assertNull(omitted.getWorkId());
        Assert.assertNull(omitted.getVerticalKind());
        Assert.assertNull(omitted.getTargetNodeId());
        Assert.assertNotNull(omitted.getRequiredTags());
        Assert.assertTrue(omitted.getRequiredTags().isEmpty());
        Assert.assertNull(omitted.getAssignedAgentId());

        TaskRecord emptyValues = HarnessJson.fromJson(result(tools, "task-create-empty",
                HarnessToolNames.TASK_MANAGE,
                "{\"operation\":\"create\",\"taskId\":\"task-empty\",\"title\":\"Blank routing fields\","
                        + "\"workId\":\"   \",\"verticalKind\":null,\"targetNodeId\":\"\","
                        + "\"requiredTags\":[],\"assignedAgentId\":\" \"}"),
                TaskRecord.class);
        Assert.assertNull(emptyValues.getWorkId());
        Assert.assertNull(emptyValues.getVerticalKind());
        Assert.assertNull(emptyValues.getTargetNodeId());
        Assert.assertNotNull(emptyValues.getRequiredTags());
        Assert.assertTrue(emptyValues.getRequiredTags().isEmpty());
        Assert.assertNull(emptyValues.getAssignedAgentId());
        gateway.close();
    }

    @Test
    public void contextViewIncludesScopedEscalationsAndExcludesForeignScope() throws Exception {
        HarnessCommandGateway gateway = gateway("context-escalations");
        TaskRecord taskA = gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-esc-a")
                .scopeKey("scope-a")
                .title("Scope A task")
                .build());
        TaskRecord taskB = gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-esc-b")
                .scopeKey("scope-b")
                .title("Scope B task")
                .build());
        ExecutionRecord execution = gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("execution-esc-a")
                .taskId(taskA.getTaskId())
                .scopeKey("scope-a")
                .sessionId("session-esc-a")
                .build());
        HarnessExecutionContext context = new HarnessExecutionContext(
                gateway, execution.getExecutionId(), taskA.getTaskId(), execution.getSessionId(),
                execution.getScopeKey(), execution.getRunId(), HarnessActor.agent("worker-a"), null);
        HarnessManagementToolExecutor tools = new HarnessManagementToolExecutor(context);

        Map<String, Object> emptySnapshot = HarnessJson.parseMap(
                result(tools, HarnessToolNames.CONTEXT_GET, "{}"));
        Assert.assertTrue(emptySnapshot.containsKey("escalations"));
        Assert.assertTrue(emptySnapshot.get("escalations") instanceof List);
        Assert.assertTrue(((List<?>) emptySnapshot.get("escalations")).isEmpty());

        String escalateOutput = result(tools, "escalate-a-call",
                HarnessToolNames.CONTROL_REQUEST,
                "{\"operation\":\"escalate\","
                        + "\"taskId\":\"task-esc-a\","
                        + "\"question\":\"Approve production migration?\","
                        + "\"options\":[\"Approve\",\"Defer\"],"
                        + "\"recommend\":\"Approve\","
                        + "\"reason\":\"Schema migration requires owner ruling\"}");
        Assert.assertTrue(escalateOutput.startsWith("HARNESS_ESCALATED: "));

        EscalationRecord foreignEscalation = gateway.escalate(HarnessEscalateSpec.builder()
                .scopeKey("scope-b")
                .taskId(taskB.getTaskId())
                .question("Foreign scope question?")
                .options(Arrays.asList("Yes", "No"))
                .recommend("No")
                .reason("Belongs to scope-b")
                .build(), HarnessActor.agent("worker-b"));
        Assert.assertNotNull(foreignEscalation);

        String snapshotJson = result(tools, HarnessToolNames.CONTEXT_GET, "{}");
        Map<String, Object> snapshot = HarnessJson.parseMap(snapshotJson);
        Assert.assertTrue(snapshot.get("escalations") instanceof List);
        List<?> escalations = (List<?>) snapshot.get("escalations");
        Assert.assertEquals(1, escalations.size());
        EscalationRecord exposed = HarnessJson.convert(escalations.get(0), EscalationRecord.class);
        Assert.assertEquals("scope-a", exposed.getScopeKey());
        Assert.assertEquals("task-esc-a", exposed.getTaskId());
        Assert.assertEquals("Approve production migration?", exposed.getQuestion());
        Assert.assertFalse(snapshotJson.contains("Foreign scope question?"));
        gateway.close();
    }

    private void assertPropertyType(Map<String, Tool.Function.Property> properties,
                                    String name,
                                    String expectedType) {
        Tool.Function.Property property = properties.get(name);
        Assert.assertNotNull("Missing TASK_MANAGE schema property: " + name, property);
        Assert.assertEquals(expectedType, property.getType());
        Assert.assertNotNull(property.getDescription());
        Assert.assertFalse(property.getDescription().trim().isEmpty());
    }

    private HarnessCommandGateway gateway(String harnessId) {
        return new HarnessCommandGateway(
                HarnessPersistence.file(FileHarnessConfig.builder()
                        .directory(directory.resolve(harnessId))
                        .harnessId(harnessId)
                        .build()).getStore(),
                HarnessContract.builder().build(), HarnessActor.agent("test-agent"));
    }

    private String result(HarnessManagementToolExecutor tools,
                          String name,
                          String arguments) throws Exception {
        return result(tools, AgentToolCall.builder()
                .name(name)
                .callId(name + "-call")
                .arguments(arguments)
                .type("function_call")
                .build());
    }

    private String result(HarnessManagementToolExecutor tools,
                          String callId,
                          String name,
                          String arguments) throws Exception {
        return result(tools, AgentToolCall.builder()
                .name(name)
                .callId(callId)
                .arguments(arguments)
                .type("function_call")
                .build());
    }

    private String result(HarnessManagementToolExecutor tools,
                          AgentToolCall call) throws Exception {
        AgentToolExecution execution = tools.start(call);
        AgentToolResult result = execution == null ? null : execution.await();
        return result == null ? null : result.getOutput();
    }
}
