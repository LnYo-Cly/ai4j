package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.interceptor.ToolCallDecision;
import io.github.lnyocly.ai4j.agent.interceptor.ToolInterceptor;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessBudgetPolicy;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEscalateSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import io.github.lnyocly.ai4j.harness.ReadSetEntry;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * End-to-end contract tests for P1-B unified chat + autonomous local runtime loop:
 * DEF-RT-01..06, DEF-RT-08..10, and DEF-OPS-01..03.
 */
public class HarnessRuntimeLoopContractTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static Tool fakeTool(String name) {
        return new Tool("function", new Tool.Function(name, "test", null));
    }

    private static boolean containsTool(List<Object> tools, String name) {
        for (Object o : tools) {
            if (name.equals(UnifiedChatHarnessPolicy.extractToolName(o))) {
                return true;
            }
        }
        return false;
    }

    private static void initGitRepo(Path dir) throws Exception {
        WorktreeBindingStore.runProcess(dir, Arrays.asList("git", "init"), 15, null);
        WorktreeBindingStore.runProcess(dir, Arrays.asList("git", "config", "user.name", "AI4J Test"), 10, null);
        WorktreeBindingStore.runProcess(dir, Arrays.asList("git", "config", "user.email", "test@ai4j.local"), 10, null);
        Files.write(dir.resolve("README.md"), "# demo\n".getBytes(StandardCharsets.UTF_8));
        WorktreeBindingStore.runProcess(dir, Arrays.asList("git", "add", "-A"), 15, null);
        WorktreeBindingStore.runProcess(dir, Arrays.asList("git", "commit", "-m", "initial"), 15, null);
    }

    /** DEF-RT-08: Progressive tool disclosure in default chat without requiring "harness" mode. */
    @Test
    public void testUnifiedDefaultChatProgressiveHarnessExposure() throws Exception {
        Path ws = tempFolder.newFolder("ws-progressive").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s1", () -> "agent", null);
        try {
            Assert.assertFalse(cp.isProgressiveHarnessExpanded());

            List<Object> allTools = new ArrayList<Object>();
            allTools.add(fakeTool("bash"));
            allTools.add(fakeTool("read"));
            allTools.add(fakeTool(TuiHostTools.TOOL_RUN_CODE));
            for (String n : HarnessToolNames.all()) {
                allTools.add(fakeTool(n));
            }
            allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_GOAL_MANAGE));
            allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_DISPATCH_WORKER));
            allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_WORKER_WAIT));
            allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_WORKTREE_MERGE));
            allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_DISPATCH_REVIEWER));
            allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_TEAM_RUN));

            List<Object> idleStd = UnifiedChatHarnessPolicy.filterToolsForMode(
                    allTools, "standard", CliProtocol.CHAT, "client", cp.isProgressiveHarnessExpanded());
            Assert.assertTrue(containsTool(idleStd, HarnessToolNames.CONTEXT_GET));
            Assert.assertTrue(containsTool(idleStd, HarnessToolNames.TASK_MANAGE));
            Assert.assertTrue(containsTool(idleStd, HarnessToolNames.FACT_RECORD));
            Assert.assertTrue(containsTool(idleStd, HarnessToolNames.DECISION_PROPOSE));
            Assert.assertTrue(containsTool(idleStd, HarnessRuntimeOrchestrator.TOOL_GOAL_MANAGE));
            Assert.assertFalse(containsTool(idleStd, HarnessRuntimeOrchestrator.TOOL_DISPATCH_WORKER));
            Assert.assertFalse(containsTool(idleStd, HarnessToolNames.SUBMISSION_REQUEST));

            // Calling a lightweight harness tool in default chat flips progressive expansion on
            cp.getToolExecutor().execute(AgentToolCall.builder()
                    .callId("c1")
                    .name(HarnessToolNames.TASK_MANAGE)
                    .arguments("{\"operation\":\"create\",\"title\":\"Unified task\"}")
                    .type("function")
                    .build());
            Assert.assertTrue(cp.isProgressiveHarnessExpanded());

            List<Object> expandedStd = UnifiedChatHarnessPolicy.filterToolsForMode(
                    allTools, "standard", CliProtocol.CHAT, "client", cp.isProgressiveHarnessExpanded());
            Assert.assertTrue(containsTool(expandedStd, HarnessRuntimeOrchestrator.TOOL_DISPATCH_WORKER));
            Assert.assertTrue(containsTool(expandedStd, HarnessRuntimeOrchestrator.TOOL_WORKER_WAIT));
            Assert.assertTrue(containsTool(expandedStd, HarnessRuntimeOrchestrator.TOOL_WORKTREE_MERGE));
            Assert.assertTrue(containsTool(expandedStd, HarnessRuntimeOrchestrator.TOOL_DISPATCH_REVIEWER));
            Assert.assertTrue(containsTool(expandedStd, HarnessToolNames.SUBMISSION_REQUEST));

            String promptExpanded = UnifiedChatHarnessPolicy.buildModeSystemPromptAddon("standard", false, true);
            Assert.assertTrue(promptExpanded.contains("harness_dispatch_worker"));
            Assert.assertTrue(promptExpanded.contains("<execution_boundary_policy>"));
            Assert.assertTrue(promptExpanded.contains("Default Direct Execution"));
            Assert.assertFalse(promptExpanded.contains("<plan_mode_overlay>"));
        } finally {
            cp.close();
        }
    }

    /** D19: Direct execution on ordinary low/medium tasks; pause in-stream only on the 3 explicit boundaries. */
    @Test
    public void testD19DirectExecutionAndThreeExplicitPauseBoundaries() {
        UnifiedChatHarnessPolicy.ExecutionPolicyDecision ordinaryLow =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                        "standard", false, UnifiedChatHarnessPolicy.RiskLevel.LOW, false, null);
        Assert.assertTrue(ordinaryLow.isDirectExecution());
        Assert.assertFalse(ordinaryLow.shouldPauseForConfirmation());

        UnifiedChatHarnessPolicy.ExecutionPolicyDecision ordinaryMedium =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                        "standard", false, UnifiedChatHarnessPolicy.RiskLevel.MEDIUM, false, null);
        Assert.assertTrue(ordinaryMedium.isDirectExecution());
        Assert.assertFalse(ordinaryMedium.shouldPauseForConfirmation());

        UnifiedChatHarnessPolicy.ExecutionPolicyDecision ambiguous =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                        "standard", false, UnifiedChatHarnessPolicy.RiskLevel.LOW, true, null);
        Assert.assertTrue(ambiguous.shouldPauseForConfirmation());
        Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.AMBIGUOUS_OR_MAJOR_TRADEOFF,
                ambiguous.getBoundary());

        UnifiedChatHarnessPolicy.ExecutionPolicyDecision highRisk =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                        "standard", false, UnifiedChatHarnessPolicy.RiskLevel.HIGH, false,
                        UnifiedChatHarnessPolicy.HighRiskCategory.DESTRUCTIVE_DATA_OPERATION);
        Assert.assertTrue(highRisk.shouldPauseForConfirmation());
        Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.HIGH_RISK_BOUNDARY,
                highRisk.getBoundary());
        Assert.assertEquals(UnifiedChatHarnessPolicy.HighRiskCategory.DESTRUCTIVE_DATA_OPERATION,
                highRisk.getHighRiskCategory());

        UnifiedChatHarnessPolicy.ExecutionPolicyDecision planMode =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                        "standard", true, UnifiedChatHarnessPolicy.RiskLevel.LOW, false, null);
        Assert.assertTrue(planMode.shouldPauseForConfirmation());
        Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.PLAN_MODE, planMode.getBoundary());
        Assert.assertEquals(TuiHostTools.TOOL_EXIT_PLAN_MODE, planMode.getConfirmationTool());

        String harnessAddon = RpcAgentFactory.ResilientReasoningModelClient.buildModeSystemPromptAddon("harness");
        Assert.assertTrue(harnessAddon.contains("<execution_boundary_policy>"));
        Assert.assertFalse(harnessAddon.contains("CEO"));
        Assert.assertFalse(harnessAddon.contains("\u8d3e\u7ef4\u65af"));
        Assert.assertFalse(harnessAddon.contains("\u53f0\u8d26"));
        Assert.assertFalse(harnessAddon.toLowerCase(java.util.Locale.ROOT).contains("budget"));
    }

    /** DEF-RT-01 + DEF-RT-02 + DEF-RT-03: Live steer, budget usage reporting & ReadSet tracking in local worker. */
    @Test
    public void testLocalWorkerSteerBudgetAndReadSet() throws Exception {
        Path ws = tempFolder.newFolder("ws-steer-budget-readset").toPath();
        Files.write(ws.resolve("hello.txt"), "hello world\n".getBytes(StandardCharsets.UTF_8));
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-loop", () -> "agent", null);
        HarnessCommandGateway gw = cp.getGateway();

        TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                .scopeKey(cp.getScopeKey())
                .title("Steer Budget ReadSet Task")
                .goal("Verify steer, budget, and readset")
                .build());
        FactRecord fact = gw.recordFact(HarnessFactSpec.builder()
                .scopeKey(cp.getScopeKey())
                .taskId(task.getTaskId())
                .statement("Must keep Java 8 baseline")
                .source("AGENTS.md")
                .build());
        DecisionRecord dec = gw.proposeDecision(HarnessDecisionSpec.builder()
                .scopeKey(cp.getScopeKey())
                .taskId(task.getTaskId())
                .question("Which queue?")
                .chosenOption("Local bounded queue")
                .rejected(Collections.singletonList("Do not use unbounded cachedThreadPool"))
                .rationale("Prevents OOM")
                .build());
        gw.resolveDecision(dec.getDecisionId(), DecisionStatus.ACCEPTED, "Approved", HarnessActor.human("owner"));

        final AtomicInteger callCount = new AtomicInteger(0);
        final List<AgentPrompt> seenPrompts = Collections.synchronizedList(new ArrayList<AgentPrompt>());
        final AtomicReference<String> runningExecId = new AtomicReference<String>();

        AgentModelClient steerModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return handle(prompt);
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                AgentModelResult res = handle(prompt);
                if (listener != null && res.getOutputText() != null) {
                    listener.onDeltaText(res.getOutputText());
                }
                return res;
            }

            private AgentModelResult handle(AgentPrompt prompt) {
                seenPrompts.add(prompt);
                int idx = callCount.incrementAndGet();
                if (idx == 1) {
                    // Enqueue a live steer before step 2 executes!
                    String eid = runningExecId.get();
                    if (eid != null) {
                        ObjectNode steerP = CliJson.newObject();
                        steerP.put("executionId", eid);
                        steerP.put("instructions", "Prioritize atomic temp-file writes");
                        cp.steerExecution(steerP);
                    }
                    return AgentModelResult.builder()
                            .toolCalls(Collections.singletonList(AgentToolCall.builder()
                                    .callId("read-1")
                                    .name("read")
                                    .arguments("{\"path\":\"hello.txt\"}")
                                    .type("function")
                                    .build()))
                            .memoryItems(Collections.<Object>emptyList())
                            .build();
                }
                return AgentModelResult.builder()
                        .outputText("Completed with steer applied")
                        .toolCalls(Collections.<AgentToolCall>emptyList())
                        .memoryItems(Collections.<Object>emptyList())
                        .build();
            }
        };

        // Pre-start task so we know executionId before dispatch
        ObjectNode startP = CliJson.newObject();
        startP.put("taskId", task.getTaskId());
        Map<String, Object> started = cp.startTask(startP);
        @SuppressWarnings("unchecked")
        String execId = String.valueOf(((Map<String, Object>) started.get("execution")).get("executionId"));
        runningExecId.set(execId);

        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(
                ws, cp, () -> steerModel, () -> "stub-model", null, null);
        try {
            ObjectNode dispatch = CliJson.newObject();
            dispatch.put("taskId", task.getTaskId());
            dispatch.put("instructions", "Read hello.txt and summarize");
            dispatch.put("autoSubmit", true);
            dispatch.put("autoReview", false);

            Map<String, Object> res = orchestrator.dispatchWorker(dispatch);
            Assert.assertEquals("completed", res.get("status"));
            Assert.assertEquals(Boolean.TRUE, res.get("submitted"));
            Assert.assertEquals(Integer.valueOf(1), res.get("steersConsumed"));
            Assert.assertTrue(seenPrompts.size() >= 2);
            // Step 1 prompt includes Decision whyNot + Fact
            String step1Text = String.valueOf(seenPrompts.get(0).getItems());
            Assert.assertTrue(step1Text.contains("Do not use unbounded cachedThreadPool"));
            Assert.assertTrue(step1Text.contains("Must keep Java 8 baseline"));
            // Step 2 prompt instructions contain consumed [HARNESS_STEER]
            Assert.assertTrue(seenPrompts.get(1).getInstructions().contains("[HARNESS_STEER]: Prioritize atomic temp-file writes"));

            // DEF-RT-03: ReadSet recorded both Fact and Decision automatically
            List<ReadSetEntry> readSet = gw.listReadSet(execId);
            boolean sawFact = false;
            boolean sawDec = false;
            for (ReadSetEntry entry : readSet) {
                if (fact.getFactId().equals(entry.getEntityId())) sawFact = true;
                if (dec.getDecisionId().equals(entry.getEntityId())) sawDec = true;
            }
            Assert.assertTrue("Expected fact in ReadSet", sawFact);
            Assert.assertTrue("Expected decision in ReadSet", sawDec);

            // DEF-RT-02: Budget usage was reported via reportSliceUsage
            TaskRecord updatedTask = gw.getTask(task.getTaskId());
            Assert.assertNotNull(updatedTask.getBudgetUsage());
            Assert.assertTrue(updatedTask.getBudgetUsage().getTotalToolCalls() >= 1);
            Assert.assertTrue(updatedTask.getBudgetUsage().getTotalWallTimeMs() >= 1L);

            // DEF-RT-03: HarnessManagementToolExecutor.contextView also populates ReadSet
            String ctxOut = cp.getToolExecutor().execute(AgentToolCall.builder()
                    .callId("ctx-1")
                    .name(HarnessToolNames.CONTEXT_GET)
                    .arguments("{}")
                    .type("function")
                    .build());
            Assert.assertNotNull(ctxOut);
            ExecutionRecord chatExec = gw.getExecution(cp.ensureActiveExecutionContext().getExecutionId());
            Assert.assertFalse(gw.listReadSet(chatExec.getExecutionId()).isEmpty());
        } finally {
            orchestrator.shutdown();
            cp.close();
        }
    }

    /** DEF-RT-02: Budget circuit breaker blocks autoSubmit when task budget limit is exceeded. */
    @Test
    public void testBudgetCircuitBreakerBlocksAutoSubmit() throws Exception {
        Path ws = tempFolder.newFolder("ws-budget-breaker").toPath();
        Files.write(ws.resolve("a.txt"), "content\n".getBytes(StandardCharsets.UTF_8));
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-b", () -> "agent", null);
        HarnessCommandGateway gw = cp.getGateway();
        TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                .scopeKey(cp.getScopeKey())
                .title("Tight Budget Task")
                .goal("Trigger tool call limit")
                .budgetPolicy(HarnessBudgetPolicy.builder().maxToolCalls(1).build())
                .build());

        final AtomicInteger calls = new AtomicInteger(0);
        AgentModelClient twoToolModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return next();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return next();
            }

            private AgentModelResult next() {
                int n = calls.incrementAndGet();
                if (n <= 2) {
                    return AgentModelResult.builder()
                            .toolCalls(Collections.singletonList(AgentToolCall.builder()
                                    .callId("r-" + n)
                                    .name("read")
                                    .arguments("{\"path\":\"a.txt\"}")
                                    .type("function")
                                    .build()))
                            .memoryItems(Collections.<Object>emptyList())
                            .build();
                }
                return AgentModelResult.builder()
                        .outputText("done after 2 tool calls")
                        .toolCalls(Collections.<AgentToolCall>emptyList())
                        .memoryItems(Collections.<Object>emptyList())
                        .build();
            }
        };

        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(
                ws, cp, () -> twoToolModel, () -> "stub-model", null, null);
        try {
            ObjectNode dispatch = CliJson.newObject();
            dispatch.put("taskId", task.getTaskId());
            dispatch.put("instructions", "Read file twice");
            dispatch.put("autoSubmit", true);
            dispatch.put("autoReview", false);
            Map<String, Object> res = orchestrator.dispatchWorker(dispatch);
            Assert.assertEquals(Boolean.TRUE, res.get("budgetCircuitBroken"));
            Assert.assertEquals(Boolean.FALSE, res.get("submitted"));
        } finally {
            orchestrator.shutdown();
            cp.close();
        }
    }

    /** DEF-RT-09: Pre-edit lease guard blocks mutating tools when worker lease is released/fenced. */
    @Test
    public void testPreEditLeaseGuardBlocksMutatingToolWhenLeaseLost() throws Exception {
        Path ws = tempFolder.newFolder("ws-lease-guard").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-lg", () -> "agent", null);
        HarnessCommandGateway gw = cp.getGateway();
        TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                .scopeKey(cp.getScopeKey())
                .title("Lease Guard Task")
                .goal("Block write after lease release")
                .build());
        ObjectNode startP = CliJson.newObject();
        startP.put("taskId", task.getTaskId());
        Map<String, Object> started = cp.startTask(startP);
        @SuppressWarnings("unchecked")
        String execId = String.valueOf(((Map<String, Object>) started.get("execution")).get("executionId"));
        ExecutionRecord exec = gw.getExecution(execId);

        final AtomicInteger step = new AtomicInteger(0);
        final AtomicReference<String> toolResultSeenByModel = new AtomicReference<String>();
        AgentModelClient writeAfterReleaseModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return handle(prompt);
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return handle(prompt);
            }

            private AgentModelResult handle(AgentPrompt prompt) {
                int s = step.incrementAndGet();
                if (s == 1) {
                    // Release lease right before the worker tries to invoke write tool!
                    gw.releaseExecution(execId, exec.getLeaseId(), exec.getFencingToken(), exec.getWorkerId());
                    return AgentModelResult.builder()
                            .toolCalls(Collections.singletonList(AgentToolCall.builder()
                                    .callId("w-1")
                                    .name("write")
                                    .arguments("{\"path\":\"forbidden.txt\",\"content\":\"should not be written\"}")
                                    .type("function")
                                    .build()))
                            .memoryItems(Collections.<Object>emptyList())
                            .build();
                }
                toolResultSeenByModel.set(String.valueOf(prompt.getItems()));
                return AgentModelResult.builder()
                        .outputText("acknowledged lease fencing")
                        .toolCalls(Collections.<AgentToolCall>emptyList())
                        .memoryItems(Collections.<Object>emptyList())
                        .build();
            }
        };

        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(
                ws, cp, () -> writeAfterReleaseModel, () -> "stub-model", null, null);
        try {
            ObjectNode dispatch = CliJson.newObject();
            dispatch.put("taskId", task.getTaskId());
            dispatch.put("instructions", "Attempt to write forbidden.txt");
            dispatch.put("autoSubmit", false);
            dispatch.put("autoReview", false);
            orchestrator.dispatchWorker(dispatch);

            Assert.assertFalse("File MUST NOT be created when lease guard blocked write",
                    Files.exists(ws.resolve("forbidden.txt")));
            Assert.assertNotNull(toolResultSeenByModel.get());
            Assert.assertTrue("Expected HARNESS_LEASE_FENCED feedback, got: " + toolResultSeenByModel.get(),
                    toolResultSeenByModel.get().contains("HARNESS_LEASE_FENCED"));
        } finally {
            orchestrator.shutdown();
            cp.close();
        }
    }

    /** DEF-RT-05: harness.runtime.cancel stops async worker, releases lease, and marks execution CANCELLED. */
    @Test
    public void testRuntimeCancelStopsAsyncWorkerAndReleasesLease() throws Exception {
        Path ws = tempFolder.newFolder("ws-cancel").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-c", () -> "agent", null);
        final CountDownLatch enteredModel = new CountDownLatch(1);
        final CountDownLatch allowReturn = new CountDownLatch(1);

        AgentModelClient slowModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return block();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return block();
            }

            private AgentModelResult block() {
                enteredModel.countDown();
                try {
                    allowReturn.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return AgentModelResult.builder().outputText("late output").build();
            }
        };

        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(
                ws, cp, () -> slowModel, () -> "stub-model", null, null);
        try {
            ObjectNode dispatch = CliJson.newObject();
            dispatch.put("title", "Cancellable Worker Task");
            dispatch.put("instructions", "Run long work");
            dispatch.put("async", true);
            dispatch.put("worktree", false);
            dispatch.put("autoSubmit", true);
            Map<String, Object> accepted = orchestrator.dispatchWorker(dispatch);
            String activityId = String.valueOf(accepted.get("activityId"));
            String executionId = String.valueOf(accepted.get("executionId"));
            String taskId = String.valueOf(accepted.get("taskId"));

            Assert.assertTrue(enteredModel.await(5, TimeUnit.SECONDS));

            ObjectNode cancelP = CliJson.newObject();
            cancelP.put("activityId", activityId);
            cancelP.put("reason", "User clicked Stop");
            Map<String, Object> cancelRes = orchestrator.cancelWorker(cancelP);
            allowReturn.countDown();

            Assert.assertEquals(Boolean.TRUE, cancelRes.get("cancelled"));
            Assert.assertEquals(Boolean.TRUE, cancelRes.get("executionCancelled"));
            Assert.assertEquals(ExecutionStatus.CANCELLED, cp.getGateway().getExecution(executionId).getStatus());
            Assert.assertNotEquals(TaskStatus.IN_REVIEW, cp.getGateway().getTask(taskId).getStatus());
        } finally {
            allowReturn.countDown();
            orchestrator.shutdown();
            cp.close();
        }
    }

    /** DEF-RT-04 + DEF-OPS-03: answerEscalation wakes local worker with ruling + prior review findings in prompt. */
    @Test
    public void testAnswerEscalationAutoWakesWorkerWithReworkContext() throws Exception {
        Path ws = tempFolder.newFolder("ws-wakeup").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-wake", () -> "agent", null);
        HarnessCommandGateway gw = cp.getGateway();

        TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                .scopeKey(cp.getScopeKey())
                .title("Wakeup Rework Task")
                .goal("Honor escalation and review findings")
                .build());
        ExecutionRecord exec1 = gw.createExecution(HarnessExecutionSpec.builder()
                .scopeKey(cp.getScopeKey())
                .taskId(task.getTaskId())
                .inputSummary("first attempt")
                .build());
        ExecutionRecord claimed1 = gw.claimExecution(exec1.getExecutionId(), "local-worker", 60_000L);
        SubmissionRecord sub1 = gw.submitTask(task.getTaskId(), exec1.getExecutionId(),
                HarnessSubmissionSpec.builder().completionClaim("draft 1").build());
        gw.persistExecutionOutcome(io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome.builder()
                .executionId(claimed1.getExecutionId())
                .leaseId(claimed1.getLeaseId())
                .fencingToken(claimed1.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("draft 1")
                .build());
        gw.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(sub1.getSubmissionId())
                .submissionDigest(sub1.getSubmissionDigest())
                .verdict(ReviewVerdict.CHANGES_REQUESTED)
                .findingsSummary("Missing null guard in handler")
                .findings(Collections.singletonList(ReviewFinding.builder()
                        .findingId("F1")
                        .severity(ReviewFinding.Severity.ERROR)
                        .blocking(true)
                        .location("Handler.java:42")
                        .summary("Add null check before dereferencing payload")
                        .build()))
                .build(), HarnessActor.system("closeout-reviewer"));

        // Create a waiting execution blocked on a human escalation
        ExecutionRecord exec2 = gw.createExecution(HarnessExecutionSpec.builder()
                .scopeKey(cp.getScopeKey())
                .taskId(task.getTaskId())
                .inputSummary("second attempt waiting for human")
                .build());
        ExecutionRecord claimed2 = gw.claimExecution(exec2.getExecutionId(), "local-worker", 60_000L);
        EscalationRecord esc = gw.escalate(HarnessEscalateSpec.builder()
                .scopeKey(cp.getScopeKey())
                .taskId(task.getTaskId())
                .executionId(exec2.getExecutionId())
                .question("Keep backwards-compatible RPC alias?")
                .options(Arrays.asList("yes-alias", "breaking-rename"))
                .recommend("yes-alias")
                .build(), HarnessActor.agent("worker-1"));
        gw.persistExecutionOutcome(io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome.builder()
                .executionId(claimed2.getExecutionId())
                .leaseId(claimed2.getLeaseId())
                .fencingToken(claimed2.getFencingToken())
                .status(ExecutionStatus.WAITING)
                .waitId(esc.getWaitId())
                .build());
        Assert.assertEquals(ExecutionStatus.WAITING, gw.getExecution(exec2.getExecutionId()).getStatus());

        final CountDownLatch resumedRan = new CountDownLatch(1);
        final AtomicReference<String> resumedPromptRef = new AtomicReference<String>();
        AgentModelClient captureModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return capture(prompt);
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return capture(prompt);
            }

            private AgentModelResult capture(AgentPrompt prompt) {
                resumedPromptRef.set(String.valueOf(prompt.getItems()));
                resumedRan.countDown();
                return AgentModelResult.builder().outputText("resumed and fixed").build();
            }
        };

        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(
                ws, cp, () -> captureModel, () -> "stub-model", null, null);
        try {
            ObjectNode answerP = CliJson.newObject();
            answerP.put("escalationId", esc.getEscalationId());
            answerP.put("selectedOption", "yes-alias");
            answerP.put("answer", "Yes, preserve both RPC aliases");
            answerP.put("rationale", "Zero desktop breakage");
            Map<String, Object> answerRes = cp.answerEscalation(answerP);

            Assert.assertNotNull("Expected answerEscalation to trigger resumedWorker", answerRes.get("resumedWorker"));
            Assert.assertTrue("Expected resumed async worker to execute", resumedRan.await(10, TimeUnit.SECONDS));
            String promptText = resumedPromptRef.get();
            Assert.assertNotNull(promptText);
            Assert.assertTrue(promptText.contains("Yes, preserve both RPC aliases"));
            Assert.assertTrue(promptText.contains("Add null check before dereferencing payload"));
            Assert.assertTrue(promptText.contains("Handler.java:42"));
        } finally {
            orchestrator.shutdown();
            cp.close();
        }
    }

    /** DEF-OPS-01 + DEF-OPS-02 + DEF-RT-06: Default async worktree, persistence across restart, cleanup on complete, heartbeat & orphan recovery. */
    @Test
    public void testWorktreeDefaultPersistenceCleanupHeartbeatAndOrphanRecovery() throws Exception {
        Path ws = tempFolder.newFolder("ws-git-ops").toPath();
        initGitRepo(ws);
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-ops", () -> "agent", null);

        AgentModelClient slowHeartbeatModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return run();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return run();
            }

            private AgentModelResult run() {
                try {
                    Thread.sleep(220L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return AgentModelResult.builder().outputText("VERDICT: APPROVED\nDone in worktree").build();
            }
        };

        HarnessRuntimeOrchestrator orchestrator1 = new HarnessRuntimeOrchestrator(
                ws, cp, () -> slowHeartbeatModel, () -> "stub-model", null, null);
        orchestrator1.getWorkerRuntimeSupport().configureLeaseHeartbeat(60L, 5_000L);
        String taskId;
        String worktreePath;
        try {
            // Omit `worktree` param on async=true Git dispatch -> MUST default to true (DEF-OPS-02)
            ObjectNode dispatch = CliJson.newObject();
            dispatch.put("title", "Async Worktree Task");
            dispatch.put("instructions", "Do isolated work");
            dispatch.put("async", true);
            dispatch.put("autoSubmit", true);
            dispatch.put("autoReview", false);

            Map<String, Object> accepted = orchestrator1.dispatchWorker(dispatch);
            taskId = String.valueOf(accepted.get("taskId"));
            worktreePath = (String) accepted.get("worktreePath");
            Assert.assertNotNull("Expected async Git worker to default useWorktree=true", worktreePath);
            Assert.assertTrue(Files.isDirectory(java.nio.file.Paths.get(worktreePath)));
            Assert.assertTrue(Files.isRegularFile(orchestrator1.getWorktreeBindingStore().getBindingsFile()));

            ObjectNode waitP = CliJson.newObject();
            waitP.put("activityId", String.valueOf(accepted.get("activityId")));
            waitP.put("timeoutSeconds", 30);
            Map<String, Object> waited = orchestrator1.waitWorkers(waitP);
            Assert.assertEquals(Boolean.TRUE, waited.get("allDone"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> done = (List<Map<String, Object>>) waited.get("completed");
            Assert.assertTrue("Expected lease heartbeat renewals >= 1 during worker run",
                    ((Number) done.get(0).get("leaseHeartbeats")).intValue() >= 1);
        } finally {
            orchestrator1.shutdown();
        }

        // Simulate crashed previous daemon leaving an orphaned RUNNING execution in active-workers.json
        TaskRecord orphanTask = cp.getGateway().createTask(HarnessTaskSpec.builder()
                .scopeKey(cp.getScopeKey())
                .title("Orphan Task")
                .goal("Recover on startup")
                .build());
        ExecutionRecord orphanExec = cp.getGateway().createExecution(HarnessExecutionSpec.builder()
                .scopeKey(cp.getScopeKey())
                .taskId(orphanTask.getTaskId())
                .inputSummary("crashed worker")
                .build());
        ExecutionRecord claimedOrphan = cp.getGateway().claimExecution(orphanExec.getExecutionId(), "dead-worker", 60_000L);
        WorktreeBindingStore preRestartStore = new WorktreeBindingStore(ws);
        preRestartStore.recordActiveWorker("act_dead_1", orphanTask.getTaskId(), claimedOrphan.getExecutionId(),
                claimedOrphan.getLeaseId(), claimedOrphan.getFencingToken(), claimedOrphan.getWorkerId(),
                "sdk-default", null, null);

        // Fresh orchestrator restart MUST reload worktree binding AND recover the orphaned RUNNING execution!
        HarnessRuntimeOrchestrator orchestrator2 = new HarnessRuntimeOrchestrator(
                ws, cp, () -> slowHeartbeatModel, () -> "stub-model", null, null);
        try {
            Map<String, String> reloadedBinding = orchestrator2.getWorktreeBindingStore().getBinding(taskId);
            Assert.assertNotNull("Worktree binding must survive daemon restart", reloadedBinding);
            Assert.assertEquals(worktreePath, reloadedBinding.get("path"));

            Assert.assertEquals("Orphaned RUNNING execution must be recovered to READY on startup",
                    ExecutionStatus.READY, cp.getGateway().getExecution(claimedOrphan.getExecutionId()).getStatus());
            Assert.assertTrue(((Number) orchestrator2.getStartupRecoveryReport().get("recoveredOrphans")).intValue() >= 1);

            // Review + complete task -> MUST auto-cleanup worktree directory and remove binding
            cp.getGateway().reviewSubmission(cp.getGateway().getTask(taskId).getSubmissionId(),
                    ReviewVerdict.APPROVED, "ok", "ok", HarnessActor.system("closeout-reviewer"));
            ObjectNode completeP = CliJson.newObject();
            completeP.put("taskId", taskId);
            cp.completeTask(completeP);

            Assert.assertFalse("Worktree should be cleaned up on task completion",
                    Files.isDirectory(java.nio.file.Paths.get(worktreePath)));
            Assert.assertNull(orchestrator2.getWorktreeBindingStore().getBinding(taskId));
        } finally {
            orchestrator2.shutdown();
            cp.close();
        }
    }

    /** DEF-RT-10: Managed-region materializeTaskPackage preserves manual prose & readTaskDocs is non-destructive. */
    @Test
    public void testManagedRegionTaskDocsPreserveManualProseAndNonDestructiveRead() throws Exception {
        Path ws = tempFolder.newFolder("ws-managed-docs").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-doc", () -> "agent", null);
        try {
            ObjectNode createP = CliJson.newObject();
            createP.put("title", "Managed Docs Task");
            createP.put("goal", "Initial goal");
            Map<String, Object> created = cp.createTask(createP);
            @SuppressWarnings("unchecked")
            String taskId = String.valueOf(((Map<String, Object>) created.get("task")).get("taskId"));

            Path taskDir = ws.resolve(".ai4j").resolve("harness").resolve("tasks").resolve(taskId);
            Path planFile = taskDir.resolve("task_plan.md");
            Assert.assertTrue(Files.isRegularFile(planFile));
            String initialPlan = new String(Files.readAllBytes(planFile), StandardCharsets.UTF_8);
            Assert.assertTrue(initialPlan.contains(TaskPackageDocManager.MANAGED_START));
            Assert.assertTrue(initialPlan.contains(TaskPackageDocManager.MANAGED_END));

            // Human adds custom notes both before and after the managed block
            String customPlan = "## Human Architecture Notes\nKeep this manual section untouched!\n\n"
                    + initialPlan
                    + "\n## Custom Rollout Checklist\n- Check canary metrics\n";
            Files.write(planFile, customPlan.getBytes(StandardCharsets.UTF_8));

            // Legacy hand-authored facts.md WITHOUT managed markers must also be preserved verbatim
            Path factsFile = taskDir.resolve("facts.md");
            Files.write(factsFile, "# Hand-Authored Notes\n- Legacy human observation\n".getBytes(StandardCharsets.UTF_8));

            // Trigger re-materialization after recording a fact and updating status
            cp.getGateway().recordFact(HarnessFactSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .taskId(taskId)
                    .statement("Machine verified fact")
                    .source("test")
                    .build());
            cp.materializeTaskPackage(taskId, "Updated state");

            String updatedPlan = new String(Files.readAllBytes(planFile), StandardCharsets.UTF_8);
            Assert.assertTrue(updatedPlan.contains("Keep this manual section untouched!"));
            Assert.assertTrue(updatedPlan.contains("Check canary metrics"));
            Assert.assertTrue(updatedPlan.contains("Managed Docs Task"));

            String updatedFacts = new String(Files.readAllBytes(factsFile), StandardCharsets.UTF_8);
            Assert.assertTrue(updatedFacts.contains("Legacy human observation"));
            Assert.assertTrue(updatedFacts.contains("Machine verified fact"));

            // readTaskDocs MUST NOT modify existing file timestamps or overwrite disk content
            long mtimeBefore = Files.getLastModifiedTime(planFile).toMillis();
            Thread.sleep(50L);
            Map<String, Object> docsRes = cp.readTaskDocs(taskId);
            long mtimeAfter = Files.getLastModifiedTime(planFile).toMillis();
            Assert.assertEquals("readTaskDocs must be read-only for existing task_plan.md", mtimeBefore, mtimeAfter);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> docs = (List<Map<String, Object>>) docsRes.get("docs");
            Assert.assertFalse(docs.isEmpty());
        } finally {
            cp.close();
        }
    }

    /** Review F1: Lease-fenced autoSubmit rejects zombie/superseded workers, and worktree workers pin worktree HEAD/tree. */
    @Test
    public void testFencedWorkerAutoSubmitRejectedAndWorktreeCommitPinned() throws Exception {
        // Part A: Superseded worker MUST be rejected by lease/fencingToken check on autoSubmit and NOT clobber active winner
        Path wsFenced = tempFolder.newFolder("ws-f1-fenced").toPath();
        HarnessControlPlaneService cp1 = new HarnessControlPlaneService(wsFenced, () -> "s-f1a", () -> "agent", null);
        HarnessCommandGateway gw1 = cp1.getGateway();
        final AtomicReference<String> taskIdRef = new AtomicReference<String>();
        final AtomicReference<String> execIdRef = new AtomicReference<String>();
        final AtomicReference<String> newLeaseIdRef = new AtomicReference<String>();

        AgentModelClient supersedeMidRunModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return run();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return run();
            }

            private AgentModelResult run() {
                ExecutionRecord cur = gw1.getExecution(execIdRef.get());
                gw1.releaseExecution(cur.getExecutionId(), cur.getLeaseId(), cur.getFencingToken(), cur.getWorkerId());
                ExecutionRecord takeover = gw1.claimExecution(cur.getExecutionId(), "superseding-worker@sdk-default", 60_000L);
                newLeaseIdRef.set(takeover.getLeaseId());
                return AgentModelResult.builder().outputText("zombie worker finished late").build();
            }
        };

        HarnessRuntimeOrchestrator orch1 = new HarnessRuntimeOrchestrator(
                wsFenced, cp1, () -> supersedeMidRunModel, () -> "stub-model", null, null);
        try {
            TaskRecord task = gw1.createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp1.getScopeKey()).title("Fenced AutoSubmit Task").goal("Reject zombie submit").build());
            taskIdRef.set(task.getTaskId());
            ExecutionRecord exec = gw1.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(cp1.getScopeKey()).taskId(task.getTaskId()).inputSummary("run 1").build());
            ExecutionRecord claimed = gw1.claimExecution(exec.getExecutionId(), "zombie@sdk-default", 60_000L);
            execIdRef.set(claimed.getExecutionId());

            ObjectNode dispatch = CliJson.newObject();
            dispatch.put("taskId", task.getTaskId());
            dispatch.put("agentId", "zombie");
            dispatch.put("instructions", "Finish task");
            dispatch.put("autoSubmit", true);
            dispatch.put("autoReview", false);

            boolean rejected = false;
            try {
                orch1.dispatchWorker(dispatch);
            } catch (IllegalStateException ex) {
                rejected = true;
            }
            Assert.assertTrue("Superseded/fenced worker autoSubmit MUST fail", rejected);
            TaskRecord afterTask = gw1.getTask(task.getTaskId());
            Assert.assertEquals("Task must stay ACTIVE, not IN_REVIEW", TaskStatus.ACTIVE, afterTask.getStatus());
            Assert.assertNull("Zombie worker must NOT create task submission", afterTask.getSubmissionId());
            ExecutionRecord afterExec = gw1.getExecution(exec.getExecutionId());
            Assert.assertEquals("Superseding worker execution must stay RUNNING", ExecutionStatus.RUNNING, afterExec.getStatus());
            Assert.assertEquals("Superseding lease must remain intact", newLeaseIdRef.get(), afterExec.getLeaseId());
        } finally {
            orch1.shutdown();
            cp1.close();
        }

        // Part B: Worktree-isolated worker MUST pin worktree HEAD commitSha + treeHash (not main workspace HEAD)
        Path wsGit = tempFolder.newFolder("ws-f1-wt-pin").toPath();
        initGitRepo(wsGit);
        String mainHead = WorkspaceGitRefHelper.captureGitRef(wsGit, "HEAD");
        Assert.assertNotNull(mainHead);

        HarnessControlPlaneService cp2 = new HarnessControlPlaneService(wsGit, () -> "s-f1b", () -> "agent", null);
        final AtomicReference<Path> committedWorktreeRef = new AtomicReference<Path>();
        AgentModelClient commitInWorktreeModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return run(prompt);
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return run(prompt);
            }

            private AgentModelResult run(AgentPrompt prompt) {
                Path wtRoot = wsGit.resolve(".worktrees");
                if (Files.isDirectory(wtRoot)) {
                    try (java.util.stream.Stream<Path> dirs = Files.list(wtRoot)) {
                        Path wtDir = dirs.filter(Files::isDirectory).findFirst().orElse(null);
                        if (wtDir != null) {
                            committedWorktreeRef.set(wtDir);
                            Files.write(wtDir.resolve("wt-feature.txt"), "worktree commit\n".getBytes(StandardCharsets.UTF_8));
                            WorktreeBindingStore.runProcess(wtDir, Arrays.asList("git", "add", "wt-feature.txt"), 15, null);
                            WorktreeBindingStore.runProcess(wtDir, Arrays.asList("git", "commit", "-m", "worktree isolated change"), 15, null);
                        }
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
                return AgentModelResult.builder().outputText("Committed isolated worktree change").build();
            }
        };

        HarnessRuntimeOrchestrator orch2 = new HarnessRuntimeOrchestrator(
                wsGit, cp2, () -> commitInWorktreeModel, () -> "stub-model", null, null);
        try {
            ObjectNode dispatch = CliJson.newObject();
            dispatch.put("title", "Worktree Pin Task");
            dispatch.put("instructions", "Commit inside worktree");
            dispatch.put("worktree", true);
            dispatch.put("autoSubmit", true);
            dispatch.put("autoReview", false);
            Map<String, Object> res = orch2.dispatchWorker(dispatch);

            Path wtDir = committedWorktreeRef.get();
            Assert.assertNotNull("Expected worktree directory to be observed", wtDir);
            String wtHead = WorkspaceGitRefHelper.captureGitRef(wtDir, "HEAD");
            String wtTree = WorkspaceGitRefHelper.captureGitRef(wtDir, "HEAD^{tree}");
            Assert.assertNotNull(wtHead);
            Assert.assertNotEquals("Worktree HEAD must differ from main checkout HEAD", mainHead, wtHead);

            String taskId = String.valueOf(res.get("taskId"));
            String subId = cp2.getGateway().getTask(taskId).getSubmissionId();
            SubmissionRecord sub = cp2.getGateway().getState().getSubmissions().get(subId);
            Assert.assertNotNull(sub);
            Assert.assertEquals("Submission commitSha must pin isolated worktree HEAD", wtHead, sub.getCommitSha());
            Assert.assertEquals("Submission treeHash must pin isolated worktree HEAD^{tree}", wtTree, sub.getTreeHash());
        } finally {
            orch2.shutdown();
            cp2.close();
        }
    }

    /** Review F2 + N2: Non-submit releases lease -> READY; crash persists FAILED; expired RUNNING lease re-claimed; guard fails closed. */
    @Test
    public void testNonSubmitExitReleasesLeaseCrashPersistsFailedAndExpiredLeaseReclaimed() throws Exception {
        Path ws = tempFolder.newFolder("ws-f2-leases").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-f2", () -> "agent", null);
        HarnessCommandGateway gw = cp.getGateway();
        final AtomicReference<Boolean> throwCrash = new AtomicReference<Boolean>(Boolean.FALSE);
        final AtomicInteger writeStep = new AtomicInteger(0);
        final AtomicReference<Boolean> doMutatingTool = new AtomicReference<Boolean>(Boolean.FALSE);

        AgentModelClient model = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return run();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return run();
            }

            private AgentModelResult run() {
                if (Boolean.TRUE.equals(throwCrash.get())) {
                    throw new RuntimeException("simulated worker crash");
                }
                if (Boolean.TRUE.equals(doMutatingTool.get()) && writeStep.incrementAndGet() == 1) {
                    return AgentModelResult.builder()
                            .toolCalls(Collections.singletonList(AgentToolCall.builder()
                                    .callId("call_f2_write")
                                    .name("write")
                                    .type("function")
                                    .arguments("{\"path\":\"reclaimed.txt\",\"content\":\"reclaimed ok\"}")
                                    .build()))
                            .memoryItems(Collections.<Object>emptyList())
                            .build();
                }
                return AgentModelResult.builder()
                        .outputText("done cleanly")
                        .toolCalls(Collections.<AgentToolCall>emptyList())
                        .memoryItems(Collections.<Object>emptyList())
                        .build();
            }
        };

        HarnessRuntimeOrchestrator orch = new HarnessRuntimeOrchestrator(
                ws, cp, () -> model, () -> "stub-model", null, null);
        try {
            // 1. Non-submitting exit (autoSubmit=false) releases lease back to READY, rework re-claims with higher token
            ObjectNode d1 = CliJson.newObject();
            d1.put("title", "Non-Submit Lease Release Task");
            d1.put("instructions", "Draft only");
            d1.put("autoSubmit", false);
            d1.put("autoReview", false);
            Map<String, Object> r1 = orch.dispatchWorker(d1);
            String taskId1 = String.valueOf(r1.get("taskId"));
            String execId1 = String.valueOf(r1.get("executionId"));
            ExecutionRecord afterNonSubmit = gw.getExecution(execId1);
            Assert.assertEquals("Non-submitting exit must release execution to READY", ExecutionStatus.READY, afterNonSubmit.getStatus());
            Assert.assertNull("Non-submitting exit must clear leaseId", afterNonSubmit.getLeaseId());

            ObjectNode d1Rework = CliJson.newObject();
            d1Rework.put("taskId", taskId1);
            d1Rework.put("instructions", "Submit now");
            d1Rework.put("autoSubmit", true);
            d1Rework.put("autoReview", false);
            Map<String, Object> r1Rework = orch.dispatchWorker(d1Rework);
            Assert.assertEquals(Boolean.TRUE, r1Rework.get("submitted"));
            Assert.assertEquals(TaskStatus.IN_REVIEW, gw.getTask(taskId1).getStatus());

            // 2. Uncaught worker crash persists ExecutionStatus.FAILED & releases lease
            TaskRecord crashTask = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp.getScopeKey()).title("Crash Task").goal("Fail cleanly").build());
            throwCrash.set(Boolean.TRUE);
            ObjectNode dCrash = CliJson.newObject();
            dCrash.put("taskId", crashTask.getTaskId());
            dCrash.put("instructions", "Crash now");
            dCrash.put("autoSubmit", true);
            dCrash.put("autoReview", false);
            boolean crashed = false;
            try {
                orch.dispatchWorker(dCrash);
            } catch (IllegalStateException ex) {
                crashed = true;
            }
            Assert.assertTrue(crashed);
            String crashExecId = gw.getTask(crashTask.getTaskId()).getLastExecutionId();
            ExecutionRecord failedExec = gw.getExecution(crashExecId);
            Assert.assertEquals("Crashed worker must transition execution to FAILED", ExecutionStatus.FAILED, failedExec.getStatus());
            Assert.assertNull("Crashed worker must release leaseId", failedExec.getLeaseId());

            // 3. Expired RUNNING lease is reclaimed & re-claimed cleanly by dispatchWorker so mutating tools succeed
            throwCrash.set(Boolean.FALSE);
            doMutatingTool.set(Boolean.TRUE);
            TaskRecord expiredTask = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp.getScopeKey()).title("Expired Lease Reclaim Task").goal("Reclaim and write").build());
            ExecutionRecord expExec = gw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(cp.getScopeKey()).taskId(expiredTask.getTaskId()).inputSummary("abandoned").build());
            ExecutionRecord shortClaim = gw.claimExecution(expExec.getExecutionId(), "old-worker@sdk-default", 20L);
            long oldToken = shortClaim.getFencingToken();
            Thread.sleep(50L);

            ObjectNode dReclaim = CliJson.newObject();
            dReclaim.put("taskId", expiredTask.getTaskId());
            dReclaim.put("instructions", "Write reclaimed.txt");
            dReclaim.put("autoSubmit", true);
            dReclaim.put("autoReview", false);
            Map<String, Object> rReclaim = orch.dispatchWorker(dReclaim);
            Assert.assertEquals(Boolean.TRUE, rReclaim.get("submitted"));
            Assert.assertTrue("Expected mutating write_file to succeed after lease reclaim",
                    Files.isRegularFile(ws.resolve("reclaimed.txt")));
            Assert.assertTrue(gw.getExecution(expExec.getExecutionId()).getFencingToken() > oldToken
                    || ExecutionStatus.SUCCEEDED.equals(gw.getExecution(expExec.getExecutionId()).getStatus()));

            // 4. N2 fail-closed: pre-edit guard MUST block mutating tools when handle lacks leaseId/fencingToken
            TaskRecord guardTask = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp.getScopeKey()).title("Fail Closed Guard Task").goal("Block unleased handle").build());
            ExecutionRecord guardExec = gw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(cp.getScopeKey()).taskId(guardTask.getTaskId()).inputSummary("leased").build());
            gw.claimExecution(guardExec.getExecutionId(), "real-worker", 60_000L);
            LocalWorkerRuntimeSupport.ActiveWorkerHandle unleasedHandle =
                    new LocalWorkerRuntimeSupport.ActiveWorkerHandle("act_no_lease", guardTask.getTaskId(),
                            guardExec.getExecutionId(), null, 0L, "real-worker", "sdk-default", null, null);
            ToolInterceptor guard = orch.getWorkerRuntimeSupport().createPreEditLeaseGuard(gw, unleasedHandle);
            ToolCallDecision dec = guard.beforeToolCall(
                    AgentToolCall.builder().callId("c1").name("write_file").arguments("{}").build(), null);
            Assert.assertEquals("Pre-edit guard must fail closed when handle.leaseId is null",
                    ToolCallDecision.Type.BLOCK, dec.getType());
            Assert.assertTrue(dec.getReason().contains("HARNESS_LEASE_FENCED"));
        } finally {
            orch.shutdown();
            cp.close();
        }
    }

    /** Review F3 + N3: Post-restart escalation wakeup preserves persisted worktree or async Git default; CANCELLED cleans worktree. */
    @Test
    public void testPostRestartEscalationWakeupPreservesPersistedWorktreeAndCancelledCleansWorktree() throws Exception {
        Path ws = tempFolder.newFolder("ws-f3-wt-restart").toPath();
        initGitRepo(ws);
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "s-f3", () -> "agent", null);
        HarnessCommandGateway gw = cp.getGateway();

        // Task 1: persisted worktree binding BEFORE restart
        TaskRecord task1 = gw.createTask(HarnessTaskSpec.builder()
                .scopeKey(cp.getScopeKey()).title("Persisted Worktree Escalation").goal("Resume in same worktree").build());
        WorktreeBindingStore preStore = new WorktreeBindingStore(ws);
        Map<String, String> persistedWt = preStore.ensureTaskWorktree(task1.getTaskId(), "harness/persisted-f3");
        Assert.assertNotNull(persistedWt);
        preStore.putBinding(task1.getTaskId(), persistedWt);
        Path persistedDir = Paths.get(persistedWt.get("path"));
        Files.write(persistedDir.resolve("prior-edit.txt"), "keep me\n".getBytes(StandardCharsets.UTF_8));

        ExecutionRecord e1 = gw.createExecution(HarnessExecutionSpec.builder()
                .scopeKey(cp.getScopeKey()).taskId(task1.getTaskId()).inputSummary("waiting").build());
        ExecutionRecord c1 = gw.claimExecution(e1.getExecutionId(), "w1", 60_000L);
        EscalationRecord esc1 = gw.escalate(HarnessEscalateSpec.builder()
                .scopeKey(cp.getScopeKey()).taskId(task1.getTaskId()).executionId(e1.getExecutionId())
                .question("Proceed in persisted worktree?").options(Arrays.asList("yes", "no")).build(),
                HarnessActor.agent("w1"));
        gw.persistExecutionOutcome(io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome.builder()
                .executionId(c1.getExecutionId()).leaseId(c1.getLeaseId()).fencingToken(c1.getFencingToken())
                .status(ExecutionStatus.WAITING).waitId(esc1.getWaitId()).build());

        // Task 2: NO persisted binding, NO in-memory spec -> should default to async Git worktree on wakeup
        TaskRecord task2 = gw.createTask(HarnessTaskSpec.builder()
                .scopeKey(cp.getScopeKey()).title("Fresh Async Worktree Escalation").goal("Default to async worktree").build());
        ExecutionRecord e2 = gw.createExecution(HarnessExecutionSpec.builder()
                .scopeKey(cp.getScopeKey()).taskId(task2.getTaskId()).inputSummary("waiting 2").build());
        ExecutionRecord c2 = gw.claimExecution(e2.getExecutionId(), "w2", 60_000L);
        EscalationRecord esc2 = gw.escalate(HarnessEscalateSpec.builder()
                .scopeKey(cp.getScopeKey()).taskId(task2.getTaskId()).executionId(e2.getExecutionId())
                .question("Proceed with default worktree?").options(Arrays.asList("yes", "no")).build(),
                HarnessActor.agent("w2"));
        gw.persistExecutionOutcome(io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome.builder()
                .executionId(c2.getExecutionId()).leaseId(c2.getLeaseId()).fencingToken(c2.getFencingToken())
                .status(ExecutionStatus.WAITING).waitId(esc2.getWaitId()).build());

        final CountDownLatch bothRan = new CountDownLatch(2);
        AgentModelClient stubModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                bothRan.countDown();
                return AgentModelResult.builder().outputText("resumed ok").build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                bothRan.countDown();
                return AgentModelResult.builder().outputText("resumed ok").build();
            }
        };

        // Fresh orchestrator simulating daemon restart (empty in-memory dispatchSpecsByTask)
        HarnessRuntimeOrchestrator restartedOrch = new HarnessRuntimeOrchestrator(
                ws, cp, () -> stubModel, () -> "stub-model", null, null);
        try {
            ObjectNode ans1 = CliJson.newObject();
            ans1.put("escalationId", esc1.getEscalationId());
            ans1.put("answer", "Proceed in persisted worktree");
            Map<String, Object> res1 = cp.answerEscalation(ans1);
            @SuppressWarnings("unchecked")
            Map<String, Object> resumed1 = (Map<String, Object>) res1.get("resumedWorker");
            Assert.assertNotNull(resumed1);
            Assert.assertEquals("Post-restart escalation wakeup must reuse persisted worktree path",
                    persistedDir.toAbsolutePath().normalize().toString(),
                    Paths.get(String.valueOf(resumed1.get("worktreePath"))).toAbsolutePath().normalize().toString());
            Assert.assertEquals("harness/persisted-f3", resumed1.get("worktreeBranch"));
            Assert.assertTrue(Files.isRegularFile(persistedDir.resolve("prior-edit.txt")));

            ObjectNode ans2 = CliJson.newObject();
            ans2.put("escalationId", esc2.getEscalationId());
            ans2.put("answer", "Proceed with async default");
            Map<String, Object> res2 = cp.answerEscalation(ans2);
            @SuppressWarnings("unchecked")
            Map<String, Object> resumed2 = (Map<String, Object>) res2.get("resumedWorker");
            Assert.assertNotNull(resumed2);
            String wt2 = (String) resumed2.get("worktreePath");
            Assert.assertNotNull("Post-restart escalation wakeup without binding must default to async Git worktree", wt2);
            Assert.assertTrue(Files.isDirectory(Paths.get(wt2)));

            Assert.assertTrue(bothRan.await(15, TimeUnit.SECONDS));

            // Wait briefly for both async workers to finish before CANCELLED cleanup test (N3)
            ObjectNode w1 = CliJson.newObject();
            w1.put("activityId", String.valueOf(resumed1.get("activityId")));
            w1.put("timeoutSeconds", 15);
            restartedOrch.waitWorkers(w1);
            ObjectNode w2 = CliJson.newObject();
            w2.put("activityId", String.valueOf(resumed2.get("activityId")));
            w2.put("timeoutSeconds", 15);
            restartedOrch.waitWorkers(w2);

            ObjectNode cancelTaskP = CliJson.newObject();
            cancelTaskP.put("taskId", task2.getTaskId());
            cancelTaskP.put("status", "CANCELLED");
            cancelTaskP.put("reason", "No longer needed");
            cp.transitionTask(cancelTaskP);
            Assert.assertFalse("CANCELLED transition must clean up task worktree (N3)", Files.isDirectory(Paths.get(wt2)));
            Assert.assertNull(restartedOrch.getWorktreeBindingStore().getBinding(task2.getTaskId()));
        } finally {
            restartedOrch.shutdown();
            cp.close();
        }
    }

    /** Review F4: Ai4jHttpDaemonServer maps & serves POST /harness/runtime/cancel and /harness/worker/cancel. */
    @Test
    public void testHttpDaemonCancelRoutesMappedAndServed() throws Exception {
        Assert.assertEquals("harness.runtime.cancel",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/runtime/cancel"));
        Assert.assertEquals("harness.worker.cancel",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/worker/cancel"));

        Path ws = tempFolder.newFolder("ws-f4-http").toPath();
        Path daemonFile = tempFolder.newFolder("daemon-f4").toPath().resolve("daemon.json");
        String token = "p1b-cancel-route-token";
        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        try {
            daemon.start();
            for (String route : Arrays.asList("/harness/runtime/cancel", "/harness/worker/cancel")) {
                HttpURLConnection conn = (HttpURLConnection) new URL(daemon.getUrl() + route).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("Authorization", "Bearer " + token);
                conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_WORKSPACE, ws.toString());
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setDoOutput(true);
                byte[] payload = "{\"taskId\":\"task_missing_f4\"}".getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload);
                }
                int status = conn.getResponseCode();
                InputStream is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                if (is != null) {
                    byte[] buf = new byte[512];
                    int n;
                    while ((n = is.read(buf)) >= 0) {
                        baos.write(buf, 0, n);
                    }
                    is.close();
                }
                String body = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                Assert.assertEquals("Expected HTTP 200 (not 404) for POST " + route + ", body=" + body, 200, status);
                ObjectNode json = CliJson.parseObject(body);
                Assert.assertTrue("Expected cancelled field in response for " + route, json.has("cancelled"));
            }
        } finally {
            daemon.close();
        }
    }

    /** TP-M1-04 (D21): tool-created and worker-dispatched tasks automatically record primarySessionId in metadata. */
    @Test
    @SuppressWarnings("unchecked")
    public void testWorkerDispatchAndTaskManageBindPrimarySessionId() throws Exception {
        Path ws = tempFolder.newFolder("ws-primary-sess-loop").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "sess-chat-42", () -> "agent", null);
        AgentModelClient instantModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return AgentModelResult.builder()
                        .outputText("Completed cleanly")
                        .toolCalls(Collections.<AgentToolCall>emptyList())
                        .memoryItems(Collections.<Object>emptyList())
                        .build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };
        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(
                ws, cp, () -> instantModel, () -> "stub-model", null, null);
        try {
            // 1. harness_task_manage(create) binds active session into TaskRecord.metadata["primarySessionId"]
            String toolOut = cp.getToolExecutor().execute(AgentToolCall.builder()
                    .callId("c-prim-1")
                    .name(HarnessToolNames.TASK_MANAGE)
                    .arguments("{\"operation\":\"create\",\"title\":\"Tool Created Task\"}")
                    .type("function")
                    .build());
            String toolTaskId = CliJson.parseObject(toolOut).path("taskId").asText();
            Assert.assertEquals("sess-chat-42",
                    HarnessPrimarySessionSupport.extractPrimarySessionId(cp.getGateway().getTask(toolTaskId)));

            // 2. dispatchWorker auto-creating two tasks from the same active chat session succeeds with ZERO lease conflict
            ObjectNode dispatch1 = CliJson.newObject();
            dispatch1.put("title", "Dispatched Origin Worker 1");
            dispatch1.put("instructions", "Produce a concise summary");
            dispatch1.put("autoSubmit", true);
            dispatch1.put("autoReview", false);
            Map<String, Object> res1 = orchestrator.dispatchWorker(dispatch1);
            String workerTaskId1 = String.valueOf(res1.get("taskId"));
            String workerExecId1 = String.valueOf(res1.get("executionId"));
            Assert.assertEquals("sess-chat-42",
                    HarnessPrimarySessionSupport.extractPrimarySessionId(cp.getGateway().getTask(workerTaskId1)));
            Assert.assertNotEquals("sess-chat-42", cp.getGateway().getExecution(workerExecId1).getSessionId());

            ObjectNode dispatch2 = CliJson.newObject();
            dispatch2.put("title", "Dispatched Origin Worker 2");
            dispatch2.put("instructions", "Produce a second summary");
            dispatch2.put("autoSubmit", false);
            dispatch2.put("autoReview", false);
            Map<String, Object> res2 = orchestrator.dispatchWorker(dispatch2);
            String workerTaskId2 = String.valueOf(res2.get("taskId"));
            Assert.assertEquals("sess-chat-42",
                    HarnessPrimarySessionSupport.extractPrimarySessionId(cp.getGateway().getTask(workerTaskId2)));

            Map<String, Object> ov = cp.overview("owner");
            List<Map<String, Object>> tasks = (List<Map<String, Object>>) ov.get("tasks");
            String seenToolTaskSession = null;
            String seenWorkerTaskSession1 = null;
            String seenWorkerTaskSession2 = null;
            for (Map<String, Object> t : tasks) {
                if (toolTaskId.equals(t.get("taskId"))) seenToolTaskSession = (String) t.get("primarySessionId");
                if (workerTaskId1.equals(t.get("taskId"))) seenWorkerTaskSession1 = (String) t.get("primarySessionId");
                if (workerTaskId2.equals(t.get("taskId"))) seenWorkerTaskSession2 = (String) t.get("primarySessionId");
            }
            Assert.assertEquals("sess-chat-42", seenToolTaskSession);
            Assert.assertEquals("sess-chat-42", seenWorkerTaskSession1);
            Assert.assertEquals("sess-chat-42", seenWorkerTaskSession2);
        } finally {
            orchestrator.shutdown();
            cp.close();
        }
    }
}
