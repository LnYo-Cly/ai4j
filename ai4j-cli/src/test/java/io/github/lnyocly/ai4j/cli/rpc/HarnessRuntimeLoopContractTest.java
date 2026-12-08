package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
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
        } finally {
            cp.close();
        }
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
}
