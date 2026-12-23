package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.DecisionClaim;
import io.github.lnyocly.ai4j.harness.DecisionFulfillment;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.InMemoryFleetTransport;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public class HarnessFullCapabilityTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testStrictReviewVerdictParser() {
        Assert.assertEquals(ReviewVerdict.APPROVED,
                HarnessRuntimeOrchestrator.parseStrictReviewVerdict("VERDICT: APPROVED\nAll checks passed."));
        Assert.assertEquals(ReviewVerdict.CHANGES_REQUESTED,
                HarnessRuntimeOrchestrator.parseStrictReviewVerdict("VERDICT: CHANGES_REQUESTED\nTests failed."));
        Assert.assertEquals(ReviewVerdict.CHANGES_REQUESTED,
                HarnessRuntimeOrchestrator.parseStrictReviewVerdict("Looks okay I guess without header"));
        Assert.assertEquals(ReviewVerdict.CHANGES_REQUESTED,
                HarnessRuntimeOrchestrator.parseStrictReviewVerdict(""));
    }

    @Test
    public void testVerifyCommandPassAndFail() throws Exception {
        Path dir = tempFolder.newFolder("verify-cmd").toPath();
        Map<String, Object> ok = HarnessRuntimeOrchestrator.runVerifyCommand(dir, "echo ai4j-ok", 15);
        Assert.assertEquals(0, ((Number) ok.get("exitCode")).intValue());
        Assert.assertEquals(Boolean.TRUE, ok.get("passed"));
        Assert.assertTrue(String.valueOf(ok.get("outputTail")).contains("ai4j-ok"));

        Map<String, Object> fail = HarnessRuntimeOrchestrator.runVerifyCommand(dir, "exit 7", 15);
        Assert.assertNotEquals(0, ((Number) fail.get("exitCode")).intValue());
        Assert.assertEquals(Boolean.FALSE, fail.get("passed"));
    }

    @Test
    public void testAsyncWorkerWaitAndHardVerificationGateInReviewer() throws Exception {
        Path ws = tempFolder.newFolder("async-hard-gate").toPath();
        HarnessControlPlaneService controlPlane = new HarnessControlPlaneService(ws, null, null, null);
        final AgentModelClient fakeModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return AgentModelResult.builder().outputText("VERDICT: APPROVED\nImplemented feature.").build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                String text = "VERDICT: APPROVED\nImplemented feature.";
                if (listener != null) {
                    listener.onDeltaText(text);
                }
                return AgentModelResult.builder().outputText(text).build();
            }
        };
        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(
                ws,
                controlPlane,
                new Supplier<AgentModelClient>() {
                    @Override
                    public AgentModelClient get() {
                        return fakeModel;
                    }
                },
                new Supplier<String>() {
                    @Override
                    public String get() {
                        return "fake-model";
                    }
                },
                null,
                null
        );
        try {
            ObjectNode dispatchArgs = CliJson.newObject();
            dispatchArgs.put("title", "Hard Gate Coding Task");
            dispatchArgs.put("verticalKind", "coding");
            dispatchArgs.put("instructions", "Implement module and run verify");
            dispatchArgs.put("async", true);
            dispatchArgs.put("autoSubmit", true);
            dispatchArgs.put("autoReview", false);
            dispatchArgs.put("verifyCommand", "exit 3");

            Map<String, Object> accepted = orchestrator.dispatchWorker(dispatchArgs);
            Assert.assertEquals(Boolean.TRUE, accepted.get("async"));
            Assert.assertEquals("running", accepted.get("status"));
            String activityId = String.valueOf(accepted.get("activityId"));
            String taskId = String.valueOf(accepted.get("taskId"));

            ObjectNode waitArgs = CliJson.newObject();
            waitArgs.put("activityId", activityId);
            waitArgs.put("timeoutSeconds", 30);
            Map<String, Object> waited = orchestrator.waitWorkers(waitArgs);
            Assert.assertEquals(Boolean.TRUE, waited.get("allDone"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> completed = (List<Map<String, Object>>) waited.get("completed");
            Assert.assertEquals(1, completed.size());
            // DEF-RT-06: non-zero verifyCommand MUST block autoSubmit and request rework
            Assert.assertEquals(Boolean.TRUE, completed.get(0).get("verifyFailed"));
            Assert.assertEquals(Boolean.FALSE, completed.get(0).get("submitted"));
            Assert.assertEquals(Boolean.TRUE, completed.get(0).get("needsRework"));
            Assert.assertEquals("ACTIVE", String.valueOf(controlPlane.getGateway().getTask(taskId).getStatus()));

            // Even if submitted manually carrying the failed verifyCommand evidence, independent reviewer
            // MUST still deterministically enforce hardGateFailed=true and CHANGES_REQUESTED!
            ObjectNode manualSubmit = CliJson.newObject();
            manualSubmit.put("taskId", taskId);
            manualSubmit.put("completionClaim", "manual submit with failing verify evidence");
            com.fasterxml.jackson.databind.node.ArrayNode evIds = CliJson.newArray();
            @SuppressWarnings("unchecked")
            List<String> recordedEv = (List<String>) completed.get(0).get("evidenceIds");
            if (recordedEv != null) {
                for (String eid : recordedEv) {
                    evIds.add(eid);
                }
            }
            manualSubmit.set("evidenceIds", evIds);
            controlPlane.submitTask(manualSubmit);

            ObjectNode revArgs = CliJson.newObject();
            revArgs.put("taskId", taskId);
            Map<String, Object> reviewed = orchestrator.dispatchReviewer(revArgs);
            Assert.assertEquals(Boolean.TRUE, reviewed.get("hardGateFailed"));
            Assert.assertEquals(ReviewVerdict.CHANGES_REQUESTED.name(), reviewed.get("verdict"));
        } finally {
            orchestrator.shutdown();
        }
    }

    @Test
    public void testA2aSseStreamingAndFallback() throws Exception {
        Path ws = tempFolder.newFolder("a2a-sse").toPath();
        HarnessControlPlaneService controlPlane = new HarnessControlPlaneService(ws, null, null, null);
        HarnessRuntimeOrchestrator orchestrator = new HarnessRuntimeOrchestrator(ws, controlPlane, null, null, null, null);
        final ServerSocket server = new ServerSocket(0);
        final AtomicInteger hits = new AtomicInteger(0);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (!server.isClosed()) {
                        Socket s = server.accept();
                        try {
                            hits.incrementAndGet();
                            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                            int contentLen = 0;
                            String line;
                            while ((line = br.readLine()) != null && !line.isEmpty()) {
                                if (line.toLowerCase().startsWith("content-length:")) {
                                    contentLen = Integer.parseInt(line.substring("content-length:".length()).trim());
                                }
                            }
                            char[] bodyChars = new char[contentLen];
                            int off = 0;
                            while (off < contentLen) {
                                int r = br.read(bodyChars, off, contentLen - off);
                                if (r < 0) break;
                                off += r;
                            }
                            String body = new String(bodyChars, 0, off);
                            OutputStream out = s.getOutputStream();
                            if (body.contains("tasks/sendSubscribe")) {
                                String sse = "data: {\"jsonrpc\":\"2.0\",\"result\":{\"status\":{\"state\":\"working\",\"message\":{\"parts\":[{\"type\":\"text\",\"text\":\"step-1\"}]}}}}\n\n"
                                        + "data: {\"jsonrpc\":\"2.0\",\"result\":{\"artifact\":{\"parts\":[{\"type\":\"text\",\"text\":\"step-2-done\"}]},\"final\":true}}\n\n";
                                byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                                String hdr = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=UTF-8\r\nContent-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n";
                                out.write(hdr.getBytes(StandardCharsets.UTF_8));
                                out.write(bytes);
                                out.flush();
                            }
                        } finally {
                            s.close();
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        });
        t.setDaemon(true);
        t.start();
        try {
            Map<String, Object> rt = new LinkedHashMap<String, Object>();
            rt.put("runtimeType", "a2a");
            rt.put("baseUrl", "http://127.0.0.1:" + server.getLocalPort() + "/a2a");
            Map<String, Object> activity = new LinkedHashMap<String, Object>();
            String out = orchestrator.invokeA2aRuntime(rt, "hello-a2a", activity);
            Assert.assertTrue(out.contains("step-1"));
            Assert.assertTrue(out.contains("step-2-done"));
            Assert.assertTrue(String.valueOf(activity.get("liveOutput")).contains("step-2-done"));
            // A2A 1.0 discovery probes /.well-known/agent-card.json before falling back to legacy tasks/sendSubscribe
            Assert.assertTrue(hits.get() >= 1);
        } finally {
            server.close();
            orchestrator.shutdown();
        }
    }

    @Test
    public void testFleetEdgeWorkerRunnerClaimsAndCompletesExecution() throws Exception {
        Path ws = tempFolder.newFolder("fleet-edge-e2e").toPath();
        HarnessControlPlaneService centerPlane = new HarnessControlPlaneService(ws, null, null, null);
        FleetCenterService center = centerPlane.getFleetCenter();
        InMemoryFleetTransport transport = new InMemoryFleetTransport(center);

        // Create and enqueue a task targeting edge-gpu-1
        ObjectNode create = CliJson.newObject();
        create.put("title", "Remote GPU Benchmark");
        create.put("goal", "Run remote verification on edge-gpu-1");
        create.put("targetNodeId", "edge-gpu-1");
        create.put("autoStart", true);
        Map<String, Object> created = centerPlane.createTask(create);
        @SuppressWarnings("unchecked")
        Map<String, Object> execMap = (Map<String, Object>) created.get("execution");
        String execId = String.valueOf(execMap.get("executionId"));

        FleetEdgeWorkerRunner runner = new FleetEdgeWorkerRunner(
                "in-memory://center",
                "edge-gpu-1",
                Collections.singletonList("gpu"),
                500L,
                transport,
                new FleetEdgeWorkerRunner.ExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord execution) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput(
                                "Executed remotely on edge-gpu-1: " + execution.getTaskId(),
                                "Remote benchmark complete",
                                Collections.<String, Object>singletonMap("worktreeBranch", "harness/remote-1")
                        );
                    }
                }
        );
        try {
            int processed = runner.pollOnce();
            Assert.assertEquals(1, processed);
            Map<String, Object> snap = runner.statusSnapshot();
            Assert.assertEquals(Boolean.TRUE, snap.get("joined"));
            Assert.assertEquals(1L, ((Number) snap.get("completedCount")).longValue());

            HarnessCommandGateway gw = centerPlane.getGateway();
            ExecutionRecord updated = gw.getState().getExecutions().get(execId);
            Assert.assertNotNull(updated);
            Assert.assertEquals(ExecutionStatus.SUCCEEDED, updated.getStatus());
            Assert.assertTrue(String.valueOf(updated.getOutputText()).contains("Executed remotely on edge-gpu-1"));
        } finally {
            runner.close();
        }
    }

    @Test
    public void testAutoHarnessContextWarmupContainsGoalTaskFactDecision() throws Exception {
        Path ws = tempFolder.newFolder("warmup-ctx").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, null, null, null);

        ObjectNode goal = CliJson.newObject();
        goal.put("operation", "set");
        goal.put("title", "Ship Autonomous Coding Harness");
        goal.put("details", "Worktree + Verify Gate + Fleet Edge");
        cp.handleGoalTool(goal);

        ObjectNode task = CliJson.newObject();
        task.put("title", "Implement parallel worker wait");
        task.put("autoStart", true);
        cp.createTask(task);

        ObjectNode fact = CliJson.newObject();
        fact.put("statement", "Java 8 baseline must be preserved across all modules");
        cp.recordFact(fact);

        ObjectNode dec = CliJson.newObject();
        dec.put("question", "Use Git Worktree per coding worker");
        dec.put("chosenOption", "Isolate parallel edits cleanly");
        cp.proposeDecision(dec);

        String warmup = cp.buildCompactContextWarmup(Collections.<Map<String, Object>>emptyList());
        Assert.assertNotNull(warmup);
        Assert.assertTrue(warmup.contains("Ship Autonomous Coding Harness"));
        Assert.assertTrue(warmup.contains("Implement parallel worker wait"));
        Assert.assertTrue(warmup.contains("Java 8 baseline must be preserved"));
        Assert.assertTrue(warmup.contains("Use Git Worktree per coding worker"));
        Assert.assertTrue(warmup.length() <= 1300);
    }

    @Test
    public void testCompactContextWarmupExcludesHistoricalKnowledge() throws Exception {
        Path ws = tempFolder.newFolder("warmup-history-filter").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, null, null, null);
        HarnessCommandGateway gateway = cp.getGateway();
        HarnessActor owner = HarnessActor.human("owner");
        HarnessActor agent = HarnessActor.agent("worker");
        String scope = "warmup-scope";

        FactRecord supersededFact = gateway.recordFact(HarnessFactSpec.builder()
                .factId("fact-warmup-superseded").scopeKey(scope)
                .statement("STALE_SUPERSEDED_FACT_RETRY_LOOP").source("test").build(), owner);
        DecisionRecord supersededDec = gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId("dec-warmup-superseded").scopeKey(scope)
                .question("STALE_SUPERSEDED_DECISION_FLOW").chosenOption("old-flow").build(), agent);
        gateway.resolveDecision(supersededDec.getDecisionId(), DecisionStatus.ACCEPTED, "old", owner);

        String initialWarmup = cp.buildCompactContextWarmup(Collections.<Map<String, Object>>emptyList());
        Assert.assertNotNull(initialWarmup);
        Assert.assertTrue("fact must be active before supersession", initialWarmup.contains("STALE_SUPERSEDED_FACT_RETRY_LOOP"));
        Assert.assertTrue("decision must be active before supersession", initialWarmup.contains("STALE_SUPERSEDED_DECISION_FLOW"));

        FactRecord replacement = gateway.supersedeFact(supersededFact.getFactId(), HarnessFactSpec.builder()
                .factId("fact-warmup-replacement").scopeKey(scope)
                .statement("ACTIVE_FACT_CAPPED_BACKOFF").source("test").build(), "replace", owner);
        markDecisionStatus(gateway, supersededDec.getDecisionId(), DecisionStatus.SUPERSEDED);

        FactRecord invalidatedFact = gateway.recordFact(HarnessFactSpec.builder()
                .factId("fact-warmup-invalidated").scopeKey(scope)
                .statement("STALE_INVALIDATED_FACT_ENV").source("test").build(), owner);
        gateway.invalidateFact(invalidatedFact.getFactId(), "env retired", owner);

        FactRecord pointedFact = gateway.recordFact(HarnessFactSpec.builder()
                .factId("fact-warmup-pointer-only").scopeKey(scope)
                .statement("STALE_POINTER_FACT_RULE").source("test").build(), owner);
        markFactSupersededBy(gateway, pointedFact.getFactId(), replacement.getFactId());

        gateway.recordFact(HarnessFactSpec.builder()
                .factId("fact-warmup-audit-only").scopeKey(scope)
                .statement("STALE_AUDIT_MODE_FACT_ONLY").source("test")
                .metadata(Collections.<String, Object>singletonMap("auditMode", Boolean.TRUE)).build(), owner);
        gateway.recordFact(HarnessFactSpec.builder()
                .factId("fact-warmup-current").scopeKey(scope)
                .statement("ACTIVE_FACT_USE_JAVA8").source("test").build(), owner);

        DecisionRecord falsifiedDec = gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId("dec-warmup-falsified").scopeKey(scope)
                .question("STALE_FALSIFIED_DECISION_FLOW").chosenOption("bad-refund")
                .claims(Collections.singletonList(DecisionClaim.builder()
                        .claimId("c1").statement("bad refund works").build()))
                .build(), agent);
        gateway.resolveDecision(falsifiedDec.getDecisionId(), DecisionStatus.ACCEPTED, "ok", owner);
        gateway.reckonDecision(falsifiedDec.getDecisionId(),
                Collections.singletonList(DecisionFulfillment.builder()
                        .claimId("c1").satisfied(false).notes("incident").observer(owner).build()),
                false, "falsified", owner);

        DecisionRecord rejectedDec = gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId("dec-warmup-rejected").scopeKey(scope)
                .question("STALE_REJECTED_DECISION_FLOW").chosenOption("rejected-flow").build(), agent);
        gateway.resolveDecision(rejectedDec.getDecisionId(), DecisionStatus.REJECTED, "no", owner);

        DecisionRecord currentDec = gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId("dec-warmup-current").scopeKey(scope)
                .question("ACTIVE_ACCEPTED_DECISION_FLOW").chosenOption("java8-flow").build(), agent);
        gateway.resolveDecision(currentDec.getDecisionId(), DecisionStatus.ACCEPTED, "yes", owner);

        Assert.assertEquals(6, gateway.listFactsInScope(scope).size());
        Assert.assertEquals(4, gateway.listDecisionsInScope(scope).size());

        String warmup = cp.buildCompactContextWarmup(Collections.<Map<String, Object>>emptyList());
        Assert.assertNotNull(warmup);
        Assert.assertTrue(warmup.contains("ACTIVE_FACT_CAPPED_BACKOFF"));
        Assert.assertTrue(warmup.contains("ACTIVE_FACT_USE_JAVA8"));
        Assert.assertTrue(warmup.contains("ACTIVE_ACCEPTED_DECISION_FLOW"));
        Assert.assertFalse(warmup.contains("STALE_SUPERSEDED_FACT_RETRY_LOOP"));
        Assert.assertFalse(warmup.contains("STALE_INVALIDATED_FACT_ENV"));
        Assert.assertFalse(warmup.contains("STALE_POINTER_FACT_RULE"));
        Assert.assertFalse(warmup.contains("STALE_AUDIT_MODE_FACT_ONLY"));
        Assert.assertFalse(warmup.contains("STALE_SUPERSEDED_DECISION_FLOW"));
        Assert.assertFalse(warmup.contains("STALE_FALSIFIED_DECISION_FLOW"));
        Assert.assertFalse(warmup.contains("STALE_REJECTED_DECISION_FLOW"));
        Assert.assertTrue("warmup format/length bound preserved", warmup.length() <= 1300);
        gateway.close();
    }

    private static void markDecisionStatus(final HarnessCommandGateway gateway,
                                           final String decisionId,
                                           final DecisionStatus status) {
        gateway.incrementalStore().inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
            @Override
            public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_DECISION, decisionId);
                DecisionRecord decision = row.decode(DecisionRecord.class);
                decision.setStatus(status);
                decision.setVersion(Math.max(1L, decision.getVersion()) + 1L);
                HarnessEntityRecord updated = HarnessEntityIndex.fromDecision(
                        ctx.getTenantId(), ctx.getHarnessId(), decision);
                updated.setEntityVersion(row.getEntityVersion() + 1L);
                ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                ctx.appendEvent("decision.superseded", HarnessEntityIndex.TYPE_DECISION, decisionId,
                        updated.getEntityVersion(), "human:owner",
                        Collections.<String, Object>singletonMap("status", status.name()),
                        updated.getPayloadJson(), null);
                return null;
            }
        });
    }

    private static void markFactSupersededBy(final HarnessCommandGateway gateway,
                                            final String factId,
                                            final String supersededById) {
        gateway.incrementalStore().inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
            @Override
            public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_FACT, factId);
                FactRecord fact = row.decode(FactRecord.class);
                fact.setSupersededByFactId(supersededById);
                fact.setVersion(Math.max(1L, fact.getVersion()) + 1L);
                HarnessEntityRecord updated = HarnessEntityIndex.fromFact(
                        ctx.getTenantId(), ctx.getHarnessId(), fact);
                updated.setEntityVersion(row.getEntityVersion() + 1L);
                ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                return null;
            }
        });
    }
}
