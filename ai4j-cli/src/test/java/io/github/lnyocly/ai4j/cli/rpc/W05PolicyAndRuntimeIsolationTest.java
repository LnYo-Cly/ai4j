package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.fleet.RuntimeAccountHealthState;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Positive-control and negative-control verification suite for W05 (T09 backend + T10):
 * <ol>
 *   <li>Zero-Squad direct CEO execution lifecycle (create/reuse task, execute, record evidence, submit, complete).</li>
 *   <li>Similar-task candidate matching via {@code GET /harness/tasks/match?q=...} and RPC {@code harness.tasks.match}
 *       returning {@code reuse}, {@code confirm} (ambiguous), and {@code create_new}.</li>
 *   <li>Main chat model switch isolation (zero mutation to Worker policies or provider whitelist).</li>
 *   <li>In-flight {@link ExecutionRecord} runtime instance pinning (no drift on model switch or pool change).</li>
 *   <li>Structured {@code WAITING_RESOURCE} rejection and genuine FIFO queuing for direct execution,
 *       temporary subagents, and Squad members without silent fallback or D22 budget/ETA violations.</li>
 * </ol>
 */
public class W05PolicyAndRuntimeIsolationTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    /**
     * T09 Positive Control: With ZERO Squads installed (empty squadRuns), primary assistant
     * creates a governed task, runs direct execution, records evidence (REST + tool executor),
     * submits, and completes cleanly — AND reuses an active matched task through full lifecycle.
     */
    @Test
    @SuppressWarnings("unchecked")
    public void testZeroSquadDirectExecutionAndTaskReuseFullLifecycle() throws Exception {
        Path ws = tempFolder.newFolder("ws-w05-zero-squad").toPath();
        String token = "w05-zero-squad-token";
        Ai4jHttpDaemonServer server = newServer(ws, token);
        server.start();
        try {
            String baseUrl = server.getUrl();

            // Verify ZERO Squads installed in fresh workspace
            HttpResult initOverview = http(baseUrl + "/harness/overview", "GET", token, null);
            Assert.assertEquals(200, initOverview.code);
            ObjectNode ovJson = CliJson.parseObject(initOverview.body);
            Assert.assertEquals(0, ovJson.path("squadRuns").size());
            Assert.assertEquals(0, ovJson.path("stats").path("squadRuns").asInt(-1));
            Assert.assertTrue(UnifiedChatHarnessPolicy.isZeroSquadDirectExecutionSupported());

            // Policy check with 0 squads and create_new match -> direct execution allowed without squad
            Map<String, Object> noMatch = HarnessTaskMatchSupport.matchTasks(
                    Collections.<TaskRecord>emptyList(), "Implement token refresh backoff", 5, false);
            Map<String, Object> directPlan = UnifiedChatHarnessPolicy.evaluateDirectExecutionPlan(
                    0, noMatch, false, UnifiedChatHarnessPolicy.RiskLevel.MEDIUM, null);
            Assert.assertEquals(Boolean.TRUE, directPlan.get("zeroSquadSupported"));
            Assert.assertEquals(Boolean.FALSE, directPlan.get("squadRequired"));
            Assert.assertEquals(Boolean.TRUE, directPlan.get("directExecutionAllowed"));
            Assert.assertEquals(Boolean.FALSE, directPlan.get("pauseForConfirmation"));

            // 1. Create governed task directly (0 Squads)
            HttpResult createRes = http(baseUrl + "/harness/task/create", "POST", token,
                    "{\"title\":\"Implement OAuth token refresh backoff\",\"goal\":\"Add bounded retry with jitter\",\"verticalKind\":\"coding\"}");
            Assert.assertEquals(200, createRes.code);
            String taskId = CliJson.parseObject(createRes.body).path("task").path("taskId").asText();
            Assert.assertFalse(taskId.isEmpty());

            // 2. Start direct local execution (no Squad)
            HttpResult startRes = http(baseUrl + "/harness/task/start", "POST", token,
                    "{\"taskId\":\"" + taskId + "\",\"actor\":\"agent:ai4j-agent\"}");
            Assert.assertEquals(200, startRes.code);
            ObjectNode startJson = CliJson.parseObject(startRes.body);
            String execId = startJson.path("execution").path("executionId").asText();
            Assert.assertFalse(execId.isEmpty());
            Assert.assertTrue("Direct execution must have no squadId",
                    startJson.path("execution").path("squadId").isNull()
                            || startJson.path("execution").path("squadId").asText("").isEmpty());

            // 3. Record durable verification evidence via REST + RPC
            HttpResult evidRes = http(baseUrl + "/harness/evidence/record", "POST", token,
                    "{\"taskId\":\"" + taskId + "\",\"executionId\":\"" + execId
                            + "\",\"kind\":\"test-run\",\"location\":\"cmd://mvn-test\",\"summary\":\"All OAuth retry tests passed\"}");
            Assert.assertEquals(200, evidRes.code);
            String evidenceId = CliJson.parseObject(evidRes.body).path("evidence").path("evidenceId").asText();
            Assert.assertFalse(evidenceId.isEmpty());

            // 4. Submit & Complete in default standard profile without requiring any Squad
            HttpResult submitRes = http(baseUrl + "/harness/task/submit", "POST", token,
                    "{\"taskId\":\"" + taskId + "\",\"executionId\":\"" + execId
                            + "\",\"completionClaim\":\"OAuth refresh backoff implemented and verified\",\"evidenceIds\":[\"" + evidenceId + "\"]}");
            Assert.assertEquals(200, submitRes.code);
            String subId = CliJson.parseObject(submitRes.body).path("submission").path("submissionId").asText();

            HttpResult completeRes = http(baseUrl + "/harness/task/complete", "POST", token,
                    "{\"taskId\":\"" + taskId + "\",\"submissionId\":\"" + subId + "\",\"actor\":\"agent:ai4j-agent\"}");
            Assert.assertEquals(200, completeRes.code);
            ObjectNode doneJson = CliJson.parseObject(completeRes.body);
            Assert.assertEquals("DONE", doneJson.path("task").path("status").asText());
            Assert.assertTrue(doneJson.path("deliveryCertificate").path("verified").asBoolean());
            Assert.assertEquals(1, doneJson.path("deliveryCertificate").path("evidence").size());

            // 5. Task Reuse Flow with ZERO Squads via ControlPlane + ToolExecutor
            Path wsReuse = tempFolder.newFolder("ws-w05-reuse").toPath();
            HarnessControlPlaneService cp = new HarnessControlPlaneService(wsReuse, () -> "sess-direct", () -> "primary", null);
            try {
                ObjectNode planned = CliJson.newObject();
                planned.put("title", "Optimize HTTP connection pool reuse");
                planned.put("goal", "Keep-alive socket reuse for daemon client");
                Map<String, Object> createdMap = cp.createTask(planned);
                String reuseTaskId = String.valueOf(((Map<String, Object>) createdMap.get("task")).get("taskId"));

                // Match identifies exact active task to reuse
                ObjectNode matchQ = CliJson.newObject();
                matchQ.put("q", "Optimize HTTP connection pool reuse");
                Map<String, Object> match = cp.matchTasks(matchQ);
                Assert.assertEquals("reuse", match.get("recommendedAction"));
                Assert.assertEquals(reuseTaskId, match.get("matchedTaskId"));

                // Bind & run direct execution via ToolExecutor without any Squad
                cp.bindActiveTask(reuseTaskId, null);
                ToolExecutor toolExec = cp.getToolExecutor();
                String evOut = toolExec.execute(AgentToolCall.builder()
                        .callId("call-ev-1")
                        .name(HarnessToolNames.EVIDENCE_RECORD)
                        .arguments("{\"taskId\":\"" + reuseTaskId + "\",\"kind\":\"benchmark\",\"location\":\"bench://http\",\"summary\":\"Keep-alive reuse verified\"}")
                        .build());
                Assert.assertTrue(evOut != null && evOut.contains("Keep-alive reuse verified"));

                ObjectNode subP = CliJson.newObject();
                subP.put("taskId", reuseTaskId);
                subP.put("completionClaim", "Reused task completed directly");
                Map<String, Object> subMap = cp.submitTask(subP);
                String reuseSubId = String.valueOf(((Map<String, Object>) subMap.get("submission")).get("submissionId"));

                ObjectNode compP = CliJson.newObject();
                compP.put("taskId", reuseTaskId);
                compP.put("submissionId", reuseSubId);
                compP.put("actor", "agent:primary");
                Map<String, Object> compMap = cp.completeTask(compP);
                Assert.assertEquals("DONE", ((Map<String, Object>) compMap.get("task")).get("status"));
                Assert.assertEquals(0, ((List<?>) cp.overview("owner").get("squadRuns")).size());
            } finally {
                cp.close();
            }

            // Confirm server still has 0 Squads after entire direct lifecycle
            ObjectNode finalOv = CliJson.parseObject(http(baseUrl + "/harness/overview", "GET", token, null).body);
            Assert.assertEquals(0, finalOv.path("squadRuns").size());
        } finally {
            server.close();
        }
    }

    /**
     * T09 Similar-Task Match Positive & Negative Controls:
     * Live HTTP {@code GET /harness/tasks/match?q=...} and RPC {@code harness.tasks.match}
     * verifying {@code reuse}, {@code confirm} (ambiguous + moderate + closed), and {@code create_new},
     * plus bilingual English/CJK queries and policy confirmation integration.
     */
    @Test
    public void testSimilarTaskCandidateMatchHttpAndRpcContract() throws Exception {
        Path ws = tempFolder.newFolder("ws-w05-match").toPath();
        String token = "w05-match-token";
        Ai4jHttpDaemonServer server = newServer(ws, token);
        server.start();
        try {
            String baseUrl = server.getUrl();

            // Seed active tasks (English + Chinese) and one closed DONE task
            String idAuth = createTaskHttp(baseUrl, token, "Fix OAuth token refresh timeout",
                    "Prevent expired bearer token retries from deadlocking", true);
            String idPayRetry = createTaskHttp(baseUrl, token, "Fix payment webhook retry guard",
                    "Prevent duplicate callback billing charges", true);
            String idPaySig = createTaskHttp(baseUrl, token, "Fix payment webhook signature validation",
                    "Verify HMAC signature header before processing webhook", true);
            String idCnRetry = createTaskHttp(baseUrl, token, "\u4fee\u590d\u652f\u4ed8\u56de\u8c03\u91cd\u8bd5\u5e42\u7b49\u5b88\u536b",
                    "\u9632\u6b62\u91cd\u590d\u56de\u8c03\u5bfc\u81f4\u91cd\u590d\u5165\u8d26", true);
            String idCnSig = createTaskHttp(baseUrl, token, "\u4fee\u590d\u652f\u4ed8\u56de\u8c03\u7b7e\u540d\u6821\u9a8c\u903b\u8f91",
                    "\u6821\u9a8c\u56de\u8c03\u8bf7\u6c42\u5934\u7b7e\u540d", true);
            String idClosed = createTaskHttp(baseUrl, token, "Migrate legacy billing CSV importer",
                    "One-time migration script for CSV archive", true);
            // Complete idClosed -> DONE
            HttpResult closedSub = http(baseUrl + "/harness/task/submit", "POST", token,
                    "{\"taskId\":\"" + idClosed + "\",\"completionClaim\":\"Done\"}");
            String closedSubId = CliJson.parseObject(closedSub.body).path("submission").path("submissionId").asText();
            Assert.assertEquals(200, http(baseUrl + "/harness/task/complete", "POST", token,
                    "{\"taskId\":\"" + idClosed + "\",\"submissionId\":\"" + closedSubId + "\",\"actor\":\"agent:primary\"}").code);

            // 1. Positive Control: Exact / high-confidence unique active match -> "reuse"
            HttpResult exactRes = http(baseUrl + "/harness/tasks/match?q=" + encode("Fix OAuth token refresh timeout"),
                    "GET", token, null);
            Assert.assertEquals(200, exactRes.code);
            ObjectNode exactJson = CliJson.parseObject(exactRes.body);
            Assert.assertEquals("Fix OAuth token refresh timeout", exactJson.path("query").asText());
            Assert.assertFalse(exactJson.path("ambiguous").asBoolean());
            Assert.assertEquals("reuse", exactJson.path("recommendedAction").asText());
            Assert.assertEquals(idAuth, exactJson.path("matchedTaskId").asText());
            Assert.assertTrue(exactJson.path("candidates").size() >= 1);
            JsonNode topCand = exactJson.path("candidates").get(0);
            Assert.assertEquals(idAuth, topCand.path("taskId").asText());
            Assert.assertEquals("Fix OAuth token refresh timeout", topCand.path("title").asText());
            Assert.assertEquals("ACTIVE", topCand.path("status").asText());
            Assert.assertTrue(topCand.path("matchScore").asDouble() >= 0.90d);
            Assert.assertEquals("exact_title", topCand.path("matchReason").asText());
            Assert.assertFalse(topCand.path("summary").asText().isEmpty());
            Assert.assertTrue(topCand.path("updatedAt").asLong() > 0L);

            // Exact taskId lookup via RPC harness.tasks.match -> "reuse"
            HttpResult rpcExact = http(baseUrl + "/rpc", "POST", token,
                    "{\"method\":\"harness.tasks.match\",\"params\":{\"q\":\"" + idAuth + "\"}}");
            Assert.assertEquals(200, rpcExact.code);
            ObjectNode rpcExactJson = CliJson.parseObject(rpcExact.body);
            Assert.assertEquals("reuse", rpcExactJson.path("recommendedAction").asText());
            Assert.assertEquals(idAuth, rpcExactJson.path("matchedTaskId").asText());
            Assert.assertEquals("exact_task_id", rpcExactJson.path("candidates").get(0).path("matchReason").asText());

            // 2. Ambiguous Multiple Close Candidates (English) -> "confirm" + ambiguous=true
            HttpResult ambigRes = http(baseUrl + "/harness/tasks/match?q=" + encode("Fix payment webhook"),
                    "GET", token, null);
            Assert.assertEquals(200, ambigRes.code);
            ObjectNode ambigJson = CliJson.parseObject(ambigRes.body);
            Assert.assertTrue("Multiple close payment webhook tasks must be flagged ambiguous",
                    ambigJson.path("ambiguous").asBoolean());
            Assert.assertEquals("confirm", ambigJson.path("recommendedAction").asText());
            Assert.assertTrue("Must return both competing candidates", ambigJson.path("candidates").size() >= 2);
            String c0 = ambigJson.path("candidates").get(0).path("taskId").asText();
            String c1 = ambigJson.path("candidates").get(1).path("taskId").asText();
            Assert.assertTrue((idPayRetry.equals(c0) && idPaySig.equals(c1))
                    || (idPaySig.equals(c0) && idPayRetry.equals(c1)));

            // Policy integration: ambiguous match pauses in-stream with ask_user
            @SuppressWarnings("unchecked")
            Map<String, Object> ambigMap = CliJson.fromJson(ambigRes.body, Map.class);
            UnifiedChatHarnessPolicy.ExecutionPolicyDecision ambigPolicy =
                    UnifiedChatHarnessPolicy.evaluateTaskMatchEntry(ambigMap, false, UnifiedChatHarnessPolicy.RiskLevel.LOW, null);
            Assert.assertTrue(ambigPolicy.shouldPauseForConfirmation());
            Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.AMBIGUOUS_OR_MAJOR_TRADEOFF, ambigPolicy.getBoundary());
            Assert.assertEquals(TuiHostTools.TOOL_ASK_USER, ambigPolicy.getConfirmationTool());

            // 3. Bilingual CJK Ambiguous Query -> "confirm" with both Chinese candidates
            HttpResult cnAmbig = http(baseUrl + "/harness/tasks/match?q=" + encode("\u4fee\u590d\u652f\u4ed8\u56de\u8c03"),
                    "GET", token, null);
            Assert.assertEquals(200, cnAmbig.code);
            ObjectNode cnAmbigJson = CliJson.parseObject(cnAmbig.body);
            Assert.assertTrue(cnAmbigJson.path("ambiguous").asBoolean());
            Assert.assertEquals("confirm", cnAmbigJson.path("recommendedAction").asText());
            Assert.assertTrue(cnAmbigJson.path("candidates").size() >= 2);
            Assert.assertTrue(cnAmbig.body.contains(idCnRetry) && cnAmbig.body.contains(idCnSig));

            // 4. Negative Control: Unrelated query -> "create_new" & empty candidates
            HttpResult unrelatedRes = http(baseUrl + "/harness/tasks/match?q="
                    + encode("Build Kubernetes helm chart for telemetry"), "GET", token, null);
            Assert.assertEquals(200, unrelatedRes.code);
            ObjectNode unrelatedJson = CliJson.parseObject(unrelatedRes.body);
            Assert.assertFalse(unrelatedJson.path("ambiguous").asBoolean());
            Assert.assertEquals("create_new", unrelatedJson.path("recommendedAction").asText());
            Assert.assertEquals(0, unrelatedJson.path("candidates").size());

            // 5. Negative Control: Closed DONE task is NOT auto-reused
            HttpResult closedQueryRes = http(baseUrl + "/harness/tasks/match?q="
                    + encode("Migrate legacy billing CSV importer"), "GET", token, null);
            Assert.assertEquals(200, closedQueryRes.code);
            Assert.assertEquals("create_new", CliJson.parseObject(closedQueryRes.body).path("recommendedAction").asText());

            HttpResult closedIncludedRes = http(baseUrl + "/harness/tasks/match?q="
                    + encode("Migrate legacy billing CSV importer") + "&includeClosed=true", "GET", token, null);
            Assert.assertEquals(200, closedIncludedRes.code);
            ObjectNode closedIncludedJson = CliJson.parseObject(closedIncludedRes.body);
            Assert.assertEquals("Closed task must require confirmation, never blind reuse",
                    "confirm", closedIncludedJson.path("recommendedAction").asText());
            Assert.assertTrue(closedIncludedJson.path("ambiguous").asBoolean());

            // 6. Auth negative control: missing token returns 401
            HttpResult unauth = http(baseUrl + "/harness/tasks/match?q=oauth", "GET", null, null);
            Assert.assertEquals(401, unauth.code);
        } finally {
            server.close();
        }
    }

    /**
     * T10 Invariants A & B:
     * (A) Switching main chat model NEVER mutates Worker/Agent {@code allowedModels},
     *     provider whitelist, or policies; unauthorized chat model is blocked.
     * (B) In-flight {@link ExecutionRecord} pins {@code runtimeInstanceId}, {@code model},
     *     and {@code profileName} with zero drift across main model switches and runtime pool mutations.
     */
    @Test
    public void testMainModelSwitchIsolationAndInFlightInstancePinning() throws Exception {
        Path ws = tempFolder.newFolder("ws-w05-pin").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "sess-iso", () -> "agent", null);
        RuntimePoolRouter router = new RuntimePoolRouter();
        RuntimeDispatchGuard guard = cp.getDispatchGuard();
        router.setDispatchGuard(guard);
        try {
            // Register immutable Worker policy
            guard.registerAgentPolicy(RuntimeDispatchGuard.AgentModelPolicy.builder("code-worker")
                    .allowedModels(Arrays.asList("claude-sonnet-4", "qwen-coder-32b"))
                    .allowedProfiles(Collections.singletonList("worker-corp"))
                    .requiredIsolationMode("isolated")
                    .requiredPermissionMode("safe")
                    .build());

            Map<String, Object> sdkDefault = buildRuntime("sdk-default", "ai4j-sdk", "gpt-5-chat-unauth",
                    null, true, false, "unrestricted", "shared", "ready", 100, Collections.<String>emptyList());
            Map<String, Object> wlWorker = buildRuntime("wl-worker-corp--claude-sonnet-4", "ai4j-sdk", "claude-sonnet-4",
                    "worker-corp", false, true, "safe", "isolated", "ready", 100, Arrays.asList("coding", "git"));
            List<Map<String, Object>> pool = Arrays.asList(sdkDefault, wlWorker);

            // Snapshot policies & whitelist BEFORE main chat model switches
            List<Map<String, Object>> whitelistBefore = RuntimeDispatchGuard.snapshotWorkerWhitelist(pool);
            Map<String, Object> policyBefore = guard.getAgentPolicy("code-worker").toMap();

            // Switch main chat model twice to completely different unauthorized models/profiles
            Map<String, Object> sw1 = guard.switchMainChatModel("personal-openai", "gpt-5-chat-unauth");
            Map<String, Object> sw2 = guard.switchMainChatModel("personal-gemini", "gemini-2.5-pro");
            Assert.assertEquals(Boolean.FALSE, sw1.get("workerPoliciesMutated"));
            Assert.assertEquals(Boolean.FALSE, sw2.get("workerPoliciesMutated"));
            Assert.assertEquals("gemini-2.5-pro", guard.getMainChatModel());
            Assert.assertEquals(2, guard.getMainModelSwitchCount());

            // Assert Worker allowedModels, policy & whitelist are 100% unchanged!
            Assert.assertEquals(policyBefore, guard.getAgentPolicy("code-worker").toMap());
            Assert.assertEquals(whitelistBefore, RuntimeDispatchGuard.snapshotWorkerWhitelist(pool));

            // Negative control: trying to dispatch Worker with the newly switched main chat model MUST be rejected
            RuntimeDispatchGuard.DispatchDecision blockedChatModel = router.evaluateDispatch(
                    RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                            .agentId("code-worker")
                            .targetModel("gemini-2.5-pro")
                            .enqueueIfUnavailable(false)
                            .build(),
                    pool, null, "personal-gemini");
            Assert.assertTrue("Worker dispatch must never silently adopt switched main chat model",
                    blockedChatModel.isWaitingResource());
            Assert.assertFalse(blockedChatModel.isDispatched());
            Assert.assertEquals("WAITING_RESOURCE", blockedChatModel.getCode());

            // --- Invariant B: In-flight ExecutionRecord instance pinning ---
            ObjectNode createP = CliJson.newObject();
            createP.put("title", "Pinned In-Flight Worker Execution");
            Map<String, Object> created = cp.createTask(createP);
            @SuppressWarnings("unchecked")
            String taskId = String.valueOf(((Map<String, Object>) created.get("task")).get("taskId"));

            ObjectNode startP = CliJson.newObject();
            startP.put("taskId", taskId);
            startP.put("runtimeInstanceId", "wl-worker-corp--claude-sonnet-4");
            startP.put("model", "claude-sonnet-4");
            startP.put("profileName", "worker-corp");
            startP.put("providerId", "anthropic");
            startP.put("runtimeType", "ai4j-sdk");
            Map<String, Object> started = cp.startTask(startP);
            @SuppressWarnings("unchecked")
            String execId = String.valueOf(((Map<String, Object>) started.get("execution")).get("executionId"));
            ExecutionRecord execRec = cp.getGateway().getExecution(execId);
            Assert.assertNotNull(execRec);
            Assert.assertEquals("claude-sonnet-4", execRec.getTargetModel());
            Assert.assertTrue(guard.isExecutionPinned(execId));

            // Mid-flight: switch main chat model AND mutate pool (add higher-weight runtime, alter original entry)
            guard.switchMainChatModel("other-chat-prof", "gpt-5-turbo");
            Map<String, Object> higherWeightNew = buildRuntime("wl-worker-corp--qwen-coder-32b", "ai4j-sdk", "qwen-coder-32b",
                    "worker-corp", false, true, "safe", "isolated", "ready", 500, Arrays.asList("coding"));
            Map<String, Object> mutatedOriginal = new LinkedHashMap<String, Object>(wlWorker);
            mutatedOriginal.put("model", "drifted-model-should-be-ignored");
            mutatedOriginal.put("enabled", Boolean.FALSE);
            List<Map<String, Object>> mutatedPool = Arrays.asList(sdkDefault, higherWeightNew, mutatedOriginal);

            // Resolve in-flight binding: MUST stay locked to exact original runtimeInstanceId + model + profile!
            RuntimeDispatchGuard.InFlightPin pin = guard.resolveInFlightBinding(execRec);
            Assert.assertNotNull(pin);
            Assert.assertEquals("wl-worker-corp--claude-sonnet-4", pin.getRuntimeInstanceId());
            Assert.assertEquals("claude-sonnet-4", pin.getModel());
            Assert.assertEquals("worker-corp", pin.getProfileName());
            Assert.assertEquals("anthropic", pin.getProviderId());

            // Router dispatch evaluation for same executionId MUST return PINNED with zero drift
            RuntimeDispatchGuard.DispatchDecision pinnedDecision = router.evaluateDispatch(
                    RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                            .executionId(execId)
                            .taskId(taskId)
                            .agentId("code-worker")
                            .build(),
                    mutatedPool, null, "other-chat-prof");
            Assert.assertTrue(pinnedDecision.isDispatched());
            Assert.assertEquals("PINNED", pinnedDecision.getStatus());
            Assert.assertEquals("wl-worker-corp--claude-sonnet-4", pinnedDecision.getSelectedRuntime().get("id"));
            Assert.assertEquals("claude-sonnet-4", pinnedDecision.getSelectedRuntime().get("model"));

            // Router executePinned invokes with exact locked runtime & model despite mutated pool
            final AtomicReference<String> invokedRtId = new AtomicReference<String>();
            final AtomicReference<String> invokedModel = new AtomicReference<String>();
            String execOut = router.executePinned(execId, mutatedPool, null, hydrated -> {
                invokedRtId.set(String.valueOf(hydrated.get("id")));
                invokedModel.set(String.valueOf(hydrated.get("model")));
                return "pinned-ok";
            });
            Assert.assertEquals("pinned-ok", execOut);
            Assert.assertEquals("wl-worker-corp--claude-sonnet-4", invokedRtId.get());
            Assert.assertEquals("claude-sonnet-4", invokedModel.get());

            // Negative control: attempting to drift in-flight execution to another runtime or model MUST fail
            try {
                guard.assertNoInFlightDrift(execId, "wl-worker-corp--qwen-coder-32b", "qwen-coder-32b", "worker-corp");
                Assert.fail("In-flight runtime drift MUST be rejected");
            } catch (IllegalStateException expected) {
                Assert.assertTrue(expected.getMessage().contains("locked to runtime"));
            }
            try {
                router.evaluateDispatch(
                        RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                                .executionId(execId)
                                .requestedRuntimeId("sdk-default")
                                .build(),
                        mutatedPool, null, "other-chat-prof");
                Assert.fail("Dispatching in-flight execution onto a different runtime MUST fail");
            } catch (IllegalStateException expected) {
                Assert.assertTrue(expected.getMessage().contains("locked to runtime"));
            }

            // Submitting task finalizes execution and releases pin cleanly
            ObjectNode subP = CliJson.newObject();
            subP.put("taskId", taskId);
            subP.put("executionId", execId);
            subP.put("completionClaim", "Completed on pinned runtime");
            cp.submitTask(subP);
            Assert.assertFalse("Completed execution must release in-flight pin", guard.isExecutionPinned(execId));
        } finally {
            cp.close();
        }
    }

    /**
     * T10 Invariant C:
     * When dispatching a temporary subagent, a Squad member, or direct execution and NO eligible/ready
     * runtime satisfies permission, isolation, capability, quota, or concurrency constraints:
     * returns structured {@code WAITING_RESOURCE} with genuine FIFO queuing and available alternatives —
     * NEVER silently falls back to an unrestricted/unauthorized instance or fakes running state,
     * and strictly honors D22 (zero monetary budgets/prices/ETAs).
     */
    @Test
    @SuppressWarnings("unchecked")
    public void testWaitingResourceRejectionGenuineQueuingAndPromotion() throws Exception {
        MachineConcurrencyLimiter limiter = new MachineConcurrencyLimiter(1);
        RuntimePoolRouter router = new RuntimePoolRouter();
        router.setMachineLimiter(limiter);
        RuntimeDispatchGuard guard = router.getDispatchGuard();

        Map<String, Object> sdkUnrestricted = buildRuntime("sdk-default", "ai4j-sdk", "gpt-5-chat",
                null, true, false, "unrestricted", "shared", "ready", 100, Collections.<String>emptyList());
        Map<String, Object> acpReadOnlyBlocked = buildRuntime("acp-sandbox-ro", "acp", "claude-sonnet-4",
                null, false, false, "read-only", "isolated", "blocked", 100, Arrays.asList("sandbox", "review"));
        Map<String, Object> wlQuotaExhausted = buildRuntime("wl-sec--claude-sonnet-4", "ai4j-sdk", "claude-sonnet-4",
                "sec-prof", false, true, "safe", "isolated", "ready", 100, Arrays.asList("security-audit"));
        Map<String, Object> wlWrongCap = buildRuntime("wl-fast--gpt-4o-mini", "ai4j-sdk", "gpt-4o-mini",
                "fast-prof", false, true, "safe", "shared", "ready", 120, Arrays.asList("docs"));

        // Trip wl-sec--claude-sonnet-4 into QUOTA_EXHAUSTED circuit state
        try {
            router.executeWithFailover("wl-sec--claude-sonnet-4", null, null, null, 0, "t-trip", "local:test",
                    false, Collections.singletonList(wlQuotaExhausted), null, null, null,
                    hydrated -> { throw new IllegalStateException("insufficient_quota (HTTP 402)"); },
                    null, null, null);
        } catch (IllegalStateException ignored) {
        }
        Assert.assertEquals(RuntimeAccountHealthState.QUOTA_EXHAUSTED, router.getHealthState("wl-sec--claude-sonnet-4"));

        // --- Case 1: Temporary Subagent requires isolated + read-only + sandbox ---
        List<Map<String, Object>> subagentPool = Arrays.asList(sdkUnrestricted, acpReadOnlyBlocked);
        RuntimeDispatchGuard.DispatchDecision subDecision = router.evaluateDispatch(
                RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.TEMP_SUBAGENT)
                        .taskId("task-sub-1")
                        .agentId("temp-auditor")
                        .requiredPermissionMode("read-only")
                        .requiredIsolationMode("isolated")
                        .requiredCapabilities(Collections.singletonList("sandbox"))
                        .enqueueIfUnavailable(true)
                        .build(),
                subagentPool, null, null);

        Assert.assertTrue(subDecision.isWaitingResource());
        Assert.assertFalse("Must NEVER fake dispatched/running state", subDecision.isDispatched());
        Assert.assertNull("Must NEVER silently fall back to unrestricted sdk-default", subDecision.getSelectedRuntime());
        Map<String, Object> subMap = subDecision.toMap();
        Assert.assertEquals("WAITING_RESOURCE", subMap.get("status"));
        Assert.assertEquals("WAITING_RESOURCE", subMap.get("code"));
        Assert.assertEquals(Boolean.TRUE, subMap.get("queued"));
        Assert.assertEquals(Integer.valueOf(1), subMap.get("queuePosition"));
        Assert.assertNotNull(subMap.get("queueId"));
        Assert.assertNotNull(subMap.get("reason"));
        List<Map<String, Object>> subUnmet = (List<Map<String, Object>>) subMap.get("unmetConstraints");
        Assert.assertFalse(subUnmet.isEmpty());
        String subJson = CliJson.toJson(subMap);
        Assert.assertTrue(subJson.contains("PERMISSION_MISMATCH") || subJson.contains("ISOLATION_MISMATCH"));
        Assert.assertTrue(subJson.contains("INSTANCE_NOT_READY"));
        List<Map<String, Object>> subAlts = (List<Map<String, Object>>) subMap.get("availableAlternatives");
        Assert.assertEquals(2, subAlts.size());
        assertHonestD22Payload(subJson);

        // --- Case 2: Squad Member requires security-audit capability & claude-sonnet-4 (quota exhausted) ---
        List<Map<String, Object>> squadPool = Arrays.asList(sdkUnrestricted, wlQuotaExhausted, wlWrongCap);
        RuntimeDispatchGuard.DispatchDecision squadDecision = router.evaluateDispatch(
                RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.SQUAD_MEMBER)
                        .taskId("task-sq-1")
                        .squadId("squad-security")
                        .memberId("sec-reviewer")
                        .targetModel("claude-sonnet-4")
                        .requiredCapabilities(Collections.singletonList("security-audit"))
                        .enqueueIfUnavailable(true)
                        .build(),
                squadPool, null, null);

        Assert.assertTrue(squadDecision.isWaitingResource());
        Assert.assertFalse(squadDecision.isDispatched());
        Assert.assertNull(squadDecision.getSelectedRuntime());
        Map<String, Object> squadMap = squadDecision.toMap();
        Assert.assertEquals("WAITING_RESOURCE", squadMap.get("status"));
        Assert.assertEquals("WAITING_RESOURCE", squadMap.get("code"));
        Assert.assertEquals("SQUAD_MEMBER", squadMap.get("dispatchKind"));
        Assert.assertEquals(Boolean.TRUE, squadMap.get("queued"));
        Assert.assertEquals(Integer.valueOf(2), squadMap.get("queuePosition"));
        String squadJson = CliJson.toJson(squadMap);
        Assert.assertTrue("Must surface QUOTA_EXHAUSTED unmet constraint", squadJson.contains("QUOTA_EXHAUSTED"));
        Assert.assertTrue("Must surface CAPABILITY_MISSING for wrong-cap alternative", squadJson.contains("CAPABILITY_MISSING"));
        Assert.assertTrue("Must surface WHITELIST_REQUIRED blocking sdk-default", squadJson.contains("WHITELIST_REQUIRED"));
        assertHonestD22Payload(squadJson);
        Assert.assertEquals(2, limiter.getResourceQueuedCount());
        Assert.assertEquals(2, limiter.getQueuedCount());

        // --- Case 3: Direct Execution blocked by Global Machine Concurrency Saturation -> Queued -> Promoted ---
        MachineConcurrencyLimiter.Permit heldPermit = limiter.tryAcquire("local:busy", "task-busy");
        Assert.assertNotNull(heldPermit);
        try {
            RuntimeDispatchGuard.DispatchDecision concDecision = router.evaluateDispatch(
                    RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.DIRECT_EXECUTION)
                            .executionId("exec-direct-queued")
                            .taskId("task-direct-1")
                            .enqueueIfUnavailable(true)
                            .build(),
                    Collections.singletonList(sdkUnrestricted), null, null);
            Assert.assertTrue(concDecision.isWaitingResource());
            Assert.assertEquals(Boolean.TRUE, concDecision.toMap().get("queued"));
            Assert.assertEquals(Integer.valueOf(3), concDecision.toMap().get("queuePosition"));
            String concJson = CliJson.toJson(concDecision.toMap());
            Assert.assertTrue(concJson.contains("MACHINE_CONCURRENCY_FULL"));
            assertHonestD22Payload(concJson);

            // Re-trying promotion while machine slot is still held MUST remain WAITING_RESOURCE
            RuntimeDispatchGuard.DispatchDecision stillWaiting = guard.tryPromoteQueuedDispatch(
                    concDecision.getQueueId(), Collections.singletonList(sdkUnrestricted), router, null, null);
            Assert.assertTrue(stillWaiting.isWaitingResource());
            Assert.assertEquals(3, limiter.getResourceQueuedCount());

            // Release machine slot -> queued direct execution promotes cleanly and pins execution!
            heldPermit.release();
            RuntimeDispatchGuard.DispatchDecision promoted = guard.tryPromoteQueuedDispatch(
                    concDecision.getQueueId(), Collections.singletonList(sdkUnrestricted), router, null, null);
            Assert.assertTrue(promoted.isDispatched());
            Assert.assertEquals("PINNED", promoted.getStatus());
            Assert.assertEquals("sdk-default", promoted.getSelectedRuntime().get("id"));
            Assert.assertTrue(guard.isExecutionPinned("exec-direct-queued"));
            Assert.assertEquals(2, limiter.getResourceQueuedCount());

            // Restore acp-sandbox-ro health -> queued TEMP_SUBAGENT promotes cleanly onto isolated read-only runtime!
            Map<String, Object> acpReady = new LinkedHashMap<String, Object>(acpReadOnlyBlocked);
            acpReady.put("health", "ready");
            RuntimeDispatchGuard.DispatchDecision subPromoted = guard.tryPromoteQueuedDispatch(
                    subDecision.getQueueId(), Arrays.asList(sdkUnrestricted, acpReady), router, null, null);
            Assert.assertTrue(subPromoted.isDispatched());
            Assert.assertEquals("acp-sandbox-ro", subPromoted.getSelectedRuntime().get("id"));
            Assert.assertEquals(1, limiter.getResourceQueuedCount());
        } finally {
            heldPermit.release();
        }
    }

    /**
     * F-01 Regression: Recording evidence for Task B while Task A has the workspace's activeExecutionId
     * MUST NOT inject Task A's executionId or throw HarnessConflictException; recording with only
     * executionId MUST populate taskId from the created EvidenceRecord so task docs materialize.
     */
    @Test
    public void testRecordEvidenceCrossTaskAndExecutionOnlyNoConflict() throws Exception {
        Path ws = tempFolder.newFolder("ws-w05-f01").toPath();
        String token = "w05-f01-token";
        Ai4jHttpDaemonServer server = newServer(ws, token);
        server.start();
        try {
            String baseUrl = server.getUrl();

            // Create and start Task A (sets workspace-wide activeExecutionId = execA)
            String taskA = createTaskHttp(baseUrl, token, "Task A Active", "Primary active task", false);
            HttpResult startA = http(baseUrl + "/harness/task/start", "POST", token,
                    "{\"taskId\":\"" + taskA + "\",\"actor\":\"agent:sol\"}");
            Assert.assertEquals(200, startA.code);
            String execA = CliJson.parseObject(startA.body).path("execution").path("executionId").asText();
            Assert.assertFalse(execA.isEmpty());

            // Create Task B without starting it (activeExecutionId remains execA!)
            String taskB = createTaskHttp(baseUrl, token, "Task B Secondary", "Independent task", false);

            // 1. POST /harness/evidence/record for Task B with only taskId + summary MUST succeed (HTTP 200)
            HttpResult evB = http(baseUrl + "/harness/evidence/record", "POST", token,
                    "{\"taskId\":\"" + taskB + "\",\"summary\":\"Verified Task B independently\"}");
            Assert.assertEquals("Evidence for Task B must not conflict with active Task A execution: " + evB.body,
                    200, evB.code);
            ObjectNode evBJson = CliJson.parseObject(evB.body);
            Assert.assertEquals(taskB, evBJson.path("taskId").asText());
            Assert.assertEquals(taskB, evBJson.path("evidence").path("taskId").asText());
            Assert.assertTrue("ExecutionId for Task B must remain unset when omitted",
                    evBJson.path("evidence").path("executionId").isNull()
                            || evBJson.path("evidence").path("executionId").asText("").isEmpty());

            // 2. Recording with only executionId (omitting taskId) via RPC MUST resolve and return taskId
            HttpResult evExecOnly = http(baseUrl + "/rpc", "POST", token,
                    "{\"method\":\"harness.evidence.record\",\"params\":{\"executionId\":\"" + execA
                            + "\",\"summary\":\"Evidence via executionId only\"}}");
            Assert.assertEquals(200, evExecOnly.code);
            ObjectNode evExecJson = CliJson.parseObject(evExecOnly.body);
            Assert.assertEquals(taskA, evExecJson.path("taskId").asText());
            Assert.assertEquals(taskA, evExecJson.path("evidence").path("taskId").asText());
            Assert.assertEquals(execA, evExecJson.path("evidence").path("executionId").asText());

            // 3. Recording for Task A with taskId only MUST still inherit matching active execA
            HttpResult evA = http(baseUrl + "/harness/evidence/record", "POST", token,
                    "{\"taskId\":\"" + taskA + "\",\"summary\":\"Task A default execution match\"}");
            Assert.assertEquals(200, evA.code);
            Assert.assertEquals(execA, CliJson.parseObject(evA.body).path("evidence").path("executionId").asText());
        } finally {
            server.close();
        }
    }

    /**
     * F-02 Regression: Permission restrictiveness ordering ({@code read-only < safe < auto < unrestricted})
     * MUST reject widening (e.g. {@code auto} policy + {@code unrestricted} request) as {@code POLICY_CONFLICT}
     * while allowing equal or stricter narrowing (e.g. {@code auto} policy + {@code read-only} / {@code safe}).
     */
    @Test
    public void testPermissionPolicyMergeRejectsWideningAndAllowsNarrowing() {
        RuntimePoolRouter router = new RuntimePoolRouter();
        RuntimeDispatchGuard guard = router.getDispatchGuard();

        guard.registerAgentPolicy(RuntimeDispatchGuard.AgentModelPolicy.builder("auto-worker")
                .requiredPermissionMode("auto")
                .build());
        guard.registerAgentPolicy(RuntimeDispatchGuard.AgentModelPolicy.builder("safe-worker")
                .requiredPermissionMode("safe")
                .build());

        Map<String, Object> rtReadOnly = buildRuntime("rt-ro", "ai4j-sdk", "claude-sonnet-4",
                "corp", false, true, "read-only", "isolated", "ready", 100, Collections.<String>emptyList());
        Map<String, Object> rtSafe = buildRuntime("rt-safe", "ai4j-sdk", "claude-sonnet-4",
                "corp", false, true, "safe", "isolated", "ready", 100, Collections.<String>emptyList());
        Map<String, Object> rtAuto = buildRuntime("rt-auto", "ai4j-sdk", "claude-sonnet-4",
                "corp", false, true, "auto", "isolated", "ready", 100, Collections.<String>emptyList());
        Map<String, Object> rtUnrestricted = buildRuntime("rt-unrestricted", "ai4j-sdk", "claude-sonnet-4",
                "corp", false, true, "unrestricted", "isolated", "ready", 100, Collections.<String>emptyList());
        List<Map<String, Object>> pool = Arrays.asList(rtReadOnly, rtSafe, rtAuto, rtUnrestricted);

        // Negative control 1: "auto" policy + "unrestricted" request MUST be rejected as POLICY_CONFLICT
        RuntimeDispatchGuard.DispatchDecision widenUnrestricted = router.evaluateDispatch(
                RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                        .agentId("auto-worker")
                        .requiredPermissionMode("unrestricted")
                        .enqueueIfUnavailable(false)
                        .build(),
                pool, null, null);
        Assert.assertTrue("Widening 'auto' policy to 'unrestricted' must return WAITING_RESOURCE",
                widenUnrestricted.isWaitingResource());
        Assert.assertFalse(widenUnrestricted.isDispatched());
        Assert.assertTrue(CliJson.toJson(widenUnrestricted.toMap()).contains("POLICY_CONFLICT"));

        // Negative control 2: "safe" policy + "auto" request MUST be rejected as POLICY_CONFLICT
        RuntimeDispatchGuard.DispatchDecision widenAuto = router.evaluateDispatch(
                RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                        .agentId("safe-worker")
                        .requiredPermissionMode("auto")
                        .enqueueIfUnavailable(false)
                        .build(),
                pool, null, null);
        Assert.assertTrue(widenAuto.isWaitingResource());
        Assert.assertTrue(CliJson.toJson(widenAuto.toMap()).contains("POLICY_CONFLICT"));

        // Positive control 1: "auto" policy + stricter "read-only" request MUST succeed on rt-ro ONLY
        RuntimeDispatchGuard.DispatchDecision narrowReadOnly = router.evaluateDispatch(
                RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                        .agentId("auto-worker")
                        .requiredPermissionMode("read-only")
                        .build(),
                pool, null, null);
        Assert.assertTrue("Narrowing 'auto' policy to 'read-only' must be permitted", narrowReadOnly.isDispatched());
        Assert.assertEquals("rt-ro", narrowReadOnly.getSelectedRuntime().get("id"));

        // Positive control 2: "auto" policy + stricter "safe" request MUST succeed on rt-safe ONLY
        RuntimeDispatchGuard.DispatchDecision narrowSafe = router.evaluateDispatch(
                RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                        .agentId("auto-worker")
                        .requiredPermissionMode("safe")
                        .build(),
                pool, null, null);
        Assert.assertTrue("Narrowing 'auto' policy to 'safe' must be permitted", narrowSafe.isDispatched());
        Assert.assertEquals("rt-safe", narrowSafe.getSelectedRuntime().get("id"));
    }

    /**
     * F-03 & N-02 Regressions:
     * (1) Explicitly requested healthy lower-weight / lexicographically later runtime is selected & pinned
     *     under default {@code allowFailover=true}, while still failing over when unavailable.
     * (2) Re-evaluating a queued entry preserves its original {@code queuedAtEpochMs} and reports
     *     {@code queued=false} when removed from the limiter queue; submitting a remote READY execution
     *     during IN_REVIEW still releases its in-flight pin.
     */
    @Test
    public void testRequestedRuntimePreferenceFailoverAndQueuePinEdgeCases() throws Exception {
        MachineConcurrencyLimiter limiter = new MachineConcurrencyLimiter(1);
        RuntimePoolRouter router = new RuntimePoolRouter();
        router.setMachineLimiter(limiter);
        RuntimeDispatchGuard guard = router.getDispatchGuard();

        Map<String, Object> highWeightEarly = buildRuntime("wl-a-heavy", "ai4j-sdk", "claude-sonnet-4",
                "corp-a", false, true, "safe", "isolated", "ready", 500, Collections.<String>emptyList());
        Map<String, Object> lowWeightLate = buildRuntime("wl-z-light", "ai4j-sdk", "claude-sonnet-4",
                "corp-z", false, true, "safe", "isolated", "ready", 50, Collections.<String>emptyList());
        List<Map<String, Object>> pool = Arrays.asList(highWeightEarly, lowWeightLate);

        // F-03 Positive Control: requested lower-weight/later runtime MUST be selected & pinned under default allowFailover=true
        RuntimeDispatchGuard.DispatchDecision preferred = router.evaluateDispatch(
                RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                        .executionId("exec-pref-z")
                        .taskId("task-pref")
                        .requestedRuntimeId("wl-z-light")
                        .build(),
                pool, null, null);
        Assert.assertTrue(preferred.isDispatched());
        Assert.assertEquals("PINNED", preferred.getStatus());
        Assert.assertEquals("wl-z-light", preferred.getSelectedRuntime().get("id"));
        Assert.assertEquals("wl-z-light", guard.getInFlightPin("exec-pref-z").getRuntimeInstanceId());

        // F-03 Failover Control: when requested runtime is disabled, default allowFailover=true fails over cleanly to peer
        Map<String, Object> disabledLate = new LinkedHashMap<String, Object>(lowWeightLate);
        disabledLate.put("enabled", Boolean.FALSE);
        RuntimeDispatchGuard.DispatchDecision failedOver = router.evaluateDispatch(
                RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                        .executionId("exec-failover-a")
                        .taskId("task-pref")
                        .requestedRuntimeId("wl-z-light")
                        .build(),
                Arrays.asList(highWeightEarly, disabledLate), null, null);
        Assert.assertTrue(failedOver.isDispatched());
        Assert.assertEquals("wl-a-heavy", failedOver.getSelectedRuntime().get("id"));

        // N-02(2): Re-evaluating queued dispatch preserves original queuedAtEpochMs and handles external removal honestly
        MachineConcurrencyLimiter.Permit held = limiter.tryAcquire("local:sat", "task-sat");
        Assert.assertNotNull(held);
        try {
            RuntimeDispatchGuard.DispatchDecision queued = router.evaluateDispatch(
                    RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.DIRECT_EXECUTION)
                            .taskId("task-q-ts")
                            .enqueueIfUnavailable(true)
                            .build(),
                    pool, null, null);
            Assert.assertTrue(queued.isWaitingResource());
            long origQueuedAt = ((Number) queued.toMap().get("queuedAtEpochMs")).longValue();
            Thread.sleep(15L);

            RuntimeDispatchGuard.DispatchDecision rechecked = guard.tryPromoteQueuedDispatch(
                    queued.getQueueId(), pool, router, null, null);
            Assert.assertTrue(rechecked.isWaitingResource());
            Assert.assertEquals("Original queuedAtEpochMs must be preserved across re-evaluation",
                    Long.valueOf(origQueuedAt), rechecked.toMap().get("queuedAtEpochMs"));
            Assert.assertEquals(Boolean.TRUE, rechecked.toMap().get("queued"));
            Assert.assertEquals(1, rechecked.getQueuePosition());

            // Externally remove queue entry -> re-evaluation must NOT fake queued=true / pos=1
            Assert.assertTrue(limiter.removeResourceWait(queued.getQueueId()));
            RuntimeDispatchGuard.DispatchDecision orphaned = guard.tryPromoteQueuedDispatch(
                    queued.getQueueId(), pool, router, null, null);
            Assert.assertTrue(orphaned.isWaitingResource());
            Assert.assertFalse("Removed queue entry must report queued=false", orphaned.isQueued());
            Assert.assertNull(orphaned.getQueueId());
            Assert.assertEquals(0, orphaned.getQueuePosition());
        } finally {
            held.release();
        }

        // N-02(1): Submitting when execution is remote READY during IN_REVIEW still releases its in-flight pin
        Path wsPin = tempFolder.newFolder("ws-w05-n02-pin").toPath();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(wsPin, () -> "sess-n02", () -> "agent", null);
        try {
            ObjectNode tParams = CliJson.newObject();
            tParams.put("title", "Remote Edge Pin Release Check");
            Map<String, Object> created = cp.createTask(tParams);
            @SuppressWarnings("unchecked")
            String taskId = String.valueOf(((Map<String, Object>) created.get("task")).get("taskId"));

            ObjectNode sParams = CliJson.newObject();
            sParams.put("taskId", taskId);
            sParams.put("targetNodeId", "remote-edge-1");
            sParams.put("runtimeInstanceId", "wl-z-light");
            sParams.put("model", "claude-sonnet-4");
            Map<String, Object> started = cp.startTask(sParams);
            @SuppressWarnings("unchecked")
            String remoteExecId = String.valueOf(((Map<String, Object>) started.get("execution")).get("executionId"));
            Assert.assertTrue(cp.getDispatchGuard().isExecutionPinned(remoteExecId));

            // Move task to IN_REVIEW and submit -> finalizeExecutionAfterSubmission hits early return on READY+IN_REVIEW,
            // yet finally block MUST still release the in-flight pin!
            ObjectNode sub1 = CliJson.newObject();
            sub1.put("taskId", taskId);
            sub1.put("executionId", remoteExecId);
            sub1.put("completionClaim", "Remote edge submitted");
            cp.submitTask(sub1);
            Assert.assertFalse("Pin must be released on submission even for remote READY executions",
                    cp.getDispatchGuard().isExecutionPinned(remoteExecId));
        } finally {
            cp.close();
        }
    }

    private static void assertHonestD22Payload(String json) {
        String lower = json.toLowerCase(Locale.ROOT);
        Assert.assertFalse("D22 forbids monetary cost/price/budget/spending fields: " + json,
                lower.contains("\"cost\"") || lower.contains("\"price\"")
                        || lower.contains("\"budget\"") || lower.contains("\"spending\"")
                        || lower.contains("\"eta\"") || lower.contains("\"progresspercent\""));
    }

    private static Map<String, Object> buildRuntime(String id, String type, String model, String profileName,
                                                    boolean builtin, boolean whitelist, String permissionMode,
                                                    String isolationMode, String health, int weight, List<String> tags) {
        Map<String, Object> rt = new LinkedHashMap<String, Object>();
        rt.put("id", id);
        rt.put("name", id);
        rt.put("runtimeType", type);
        if (model != null) rt.put("model", model);
        if (profileName != null) rt.put("profileName", profileName);
        rt.put("builtin", Boolean.valueOf(builtin));
        if (whitelist) rt.put("workerWhitelist", Boolean.TRUE);
        if (permissionMode != null) rt.put("permissionMode", permissionMode);
        if (isolationMode != null) rt.put("isolationMode", isolationMode);
        if (health != null) rt.put("health", health);
        rt.put("enabled", Boolean.TRUE);
        rt.put("weight", Integer.valueOf(weight));
        rt.put("tier", Integer.valueOf(5));
        rt.put("maxConcurrent", Integer.valueOf(2));
        rt.put("tags", tags);
        return rt;
    }

    private static Ai4jHttpDaemonServer newServer(Path ws, String token) {
        return new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.AUTO, true, false, true, null);
    }

    private static String createTaskHttp(String baseUrl, String token, String title, String goal, boolean autoStart) throws Exception {
        ObjectNode body = CliJson.newObject();
        body.put("title", title);
        body.put("goal", goal);
        body.put("autoStart", autoStart);
        HttpResult res = http(baseUrl + "/harness/task/create", "POST", token, CliJson.toJson(body));
        Assert.assertEquals(200, res.code);
        return CliJson.parseObject(res.body).path("task").path("taskId").asText();
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static HttpResult http(String url, String method, String token, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        if (token != null) {
            conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_TOKEN, token);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = in == null ? "" : readAll(in);
        conn.disconnect();
        return new HttpResult(code, body);
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) out.write(buf, 0, n);
        }
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static final class HttpResult {
        final int code;
        final String body;

        HttpResult(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }
}
