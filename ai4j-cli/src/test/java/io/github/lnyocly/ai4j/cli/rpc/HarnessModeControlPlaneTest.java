package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies the integrated Harness 2.0 Control Plane across {@link TuiBridgeService},
 * {@link RpcAgentFactory}, and {@link Ai4jHttpDaemonServer}:
 * <ul>
 *   <li>Mode-aware exposure of the 8 {@code harness_*} governance tools only in {@code harness} mode</li>
 *   <li>Non-coding vertical task lifecycle (Workstream, Todo promotion, Execution lease, Facts, Decisions)</li>
 *   <li>Strict Human/Owner {@code ContentPinnedConsent} enforcement and Delivery Certificate issuance</li>
 *   <li>Multi-node Fleet Center ({@code /fleet/edge/join}) and remote daemon node registration/probe</li>
 * </ul>
 */
public class HarnessModeControlPlaneTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void harnessModeFiltersGovernanceToolsAndInjectsPrompt() {
        List<Object> allTools = new ArrayList<Object>();
        allTools.add(fakeTool("bash"));
        allTools.add(fakeTool("apply_patch"));
        allTools.add(fakeTool(TuiHostTools.TOOL_RUN_CODE));
        allTools.add(fakeTool(TuiHostTools.TOOL_PLUGIN_CREATE));
        for (String name : HarnessToolNames.all()) {
            allTools.add(fakeTool(name));
        }
        allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_GOAL_MANAGE));
        allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_SUBAGENT_RUN));
        allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_TEAM_RUN));
        allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_DISPATCH_WORKER));
        allTools.add(fakeTool(HarnessRuntimeOrchestrator.TOOL_DISPATCH_REVIEWER));

        List<Object> harnessTools = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(allTools, "harness");
        assertTrue(containsTool(harnessTools, HarnessToolNames.TASK_MANAGE));
        assertTrue(containsTool(harnessTools, HarnessToolNames.SUBMISSION_REQUEST));
        assertTrue(containsTool(harnessTools, HarnessRuntimeOrchestrator.TOOL_SUBAGENT_RUN));
        assertTrue(containsTool(harnessTools, HarnessRuntimeOrchestrator.TOOL_TEAM_RUN));
        assertTrue(containsTool(harnessTools, HarnessRuntimeOrchestrator.TOOL_DISPATCH_WORKER));
        assertTrue(containsTool(harnessTools, HarnessRuntimeOrchestrator.TOOL_DISPATCH_REVIEWER));
        assertTrue(containsTool(harnessTools, TuiHostTools.TOOL_RUN_CODE));
        assertTrue(containsTool(harnessTools, TuiHostTools.TOOL_PLUGIN_CREATE));

        List<Object> buildTools = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(allTools, "build");
        // DEF-RT-08: Default chat progressively exposes lightweight bootstrap tools, keeping heavy orchestrator tools hidden until expanded
        assertTrue(containsTool(buildTools, HarnessToolNames.CONTEXT_GET));
        assertTrue(containsTool(buildTools, HarnessToolNames.TASK_MANAGE));
        assertTrue(containsTool(buildTools, HarnessToolNames.FACT_RECORD));
        assertTrue(containsTool(buildTools, HarnessToolNames.DECISION_PROPOSE));
        assertTrue(containsTool(buildTools, TuiHostTools.TOOL_PLUGIN_CREATE));
        assertFalse(containsTool(buildTools, HarnessRuntimeOrchestrator.TOOL_DISPATCH_WORKER));
        assertFalse(containsTool(buildTools, HarnessToolNames.SUBMISSION_REQUEST));
        assertFalse(containsTool(buildTools, TuiHostTools.TOOL_RUN_CODE));
        assertTrue(containsTool(buildTools, "bash"));

        List<Object> expandedStandardTools = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(
                allTools, "standard", io.github.lnyocly.ai4j.cli.CliProtocol.CHAT, "client", true);
        assertTrue(containsTool(expandedStandardTools, HarnessRuntimeOrchestrator.TOOL_DISPATCH_WORKER));
        assertTrue(containsTool(expandedStandardTools, HarnessToolNames.SUBMISSION_REQUEST));
        assertFalse(containsTool(expandedStandardTools, TuiHostTools.TOOL_RUN_CODE));

        String prompt = RpcAgentFactory.ResilientReasoningModelClient.buildModeSystemPromptAddon("harness");
        assertNotNull(prompt);
        assertTrue(prompt.contains("HARNESS"));
        assertTrue(prompt.contains("harness_dispatch_worker"));
        assertTrue(prompt.contains("standard"));
    }

    @Test
    public void endToEndDomainAgnosticGovernanceGateAndMultiNodeFleet() throws Exception {
        Path ws = temporaryFolder.newFolder("ws-harness").toPath();
        String token = "test-harness-token";
        Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                null, null, null, null, null,
                ApprovalMode.AUTO,
                true,
                false,
                true,
                null
        );
        server.start();
        try {
            String baseUrl = server.getUrl();

            // 1. Switch to harness mode & verify default closeout profile is `standard` (NO mandatory human signature!)
            HttpResult modeRes = http(baseUrl + "/session/mode", "POST", token, "{\"mode\":\"harness\"}");
            assertEquals(200, modeRes.code);
            assertTrue(modeRes.body.contains("\"mode\":\"harness\""));

            HttpResult settingsRes = http(baseUrl + "/harness/settings", "GET", token, null);
            assertEquals(200, settingsRes.code);
            assertEquals("standard", CliJson.parseObject(settingsRes.body).path("profile").asText());
            assertFalse(CliJson.parseObject(settingsRes.body).path("effectiveConsent").asBoolean());

            // 1b. Active Goal CRUD (CEO Goal bar)
            HttpResult setGoal = http(baseUrl + "/harness/goal", "POST", token,
                    "{\"action\":\"set\",\"title\":\"作为 Harness CEO 推进 Q4 运维治理\"}");
            assertEquals(200, setGoal.code);
            assertEquals("active", CliJson.parseObject(setGoal.body).path("goal").path("status").asText());
            HttpResult pauseGoal = http(baseUrl + "/harness/goal", "POST", token, "{\"action\":\"pause\"}");
            assertEquals(200, pauseGoal.code);
            assertEquals("paused", CliJson.parseObject(pauseGoal.body).path("goal").path("status").asText());

            // 1c. Standard profile allows clean closeout without manual human consent signing!
            HttpResult stdTaskRes = http(baseUrl + "/harness/task/create", "POST", token,
                    "{\"title\":\"Quick standard closeout check\",\"verticalKind\":\"ops\"}");
            assertEquals(200, stdTaskRes.code);
            String stdTaskId = CliJson.parseObject(stdTaskRes.body).path("task").path("taskId").asText();
            assertEquals(200, http(baseUrl + "/harness/task/start", "POST", token, "{\"taskId\":\"" + stdTaskId + "\"}").code);
            HttpResult stdSub = http(baseUrl + "/harness/task/submit", "POST", token,
                    "{\"taskId\":\"" + stdTaskId + "\",\"completionClaim\":\"Verified in standard profile\"}");
            assertEquals(200, stdSub.code);
            String stdSubId = CliJson.parseObject(stdSub.body).path("submission").path("submissionId").asText();
            HttpResult stdDone = http(baseUrl + "/harness/task/complete", "POST", token,
                    "{\"taskId\":\"" + stdTaskId + "\",\"submissionId\":\"" + stdSubId + "\",\"actor\":\"agent:ceo\"}");
            assertEquals("Standard profile must close cleanly without manual human consent", 200, stdDone.code);
            assertEquals("DONE", CliJson.parseObject(stdDone.body).path("task").path("status").asText());

            // 1d. Now switch to `strict` closeout profile to verify Governance Gate enforcement
            HttpResult strictRes = http(baseUrl + "/harness/settings", "POST", token, "{\"profile\":\"strict\"}");
            assertEquals(200, strictRes.code);
            assertEquals("strict", CliJson.parseObject(strictRes.body).path("profile").asText());
            assertTrue(CliJson.parseObject(strictRes.body).path("effectiveConsent").asBoolean());

            // 1e. Pluggable Runtime Instances (built-in ai4j-sdk + ACP + A2A) & 3-category agents snapshot
            HttpResult rtList = http(baseUrl + "/harness/runtimes", "GET", token, null);
            assertEquals(200, rtList.code);
            assertTrue(rtList.body.contains("sdk-default"));
            assertTrue(rtList.body.contains("ai4j-acp"));

            HttpResult createAcp = http(baseUrl + "/harness/runtime/create", "POST", token,
                    "{\"id\":\"test-acp-rt\",\"name\":\"Test ACP\",\"type\":\"acp\",\"command\":\"echo\"}");
            assertEquals(200, createAcp.code);
            HttpResult probeAcp = http(baseUrl + "/harness/runtime/probe", "POST", token, "{\"id\":\"test-acp-rt\"}");
            assertEquals(200, probeAcp.code);
            http(baseUrl + "/harness/runtime/remove", "POST", token, "{\"id\":\"test-acp-rt\"}");

            HttpResult agentsRes = http(baseUrl + "/harness/agents", "GET", token, null);
            assertEquals(200, agentsRes.code);
            ObjectNode agentsJson = CliJson.parseObject(agentsRes.body);
            assertTrue(agentsJson.has("subagentTotal"));
            assertTrue(agentsJson.has("teamTotal"));
            assertTrue(agentsJson.has("workerTotal"));

            // 2. Create non-coding workstream & todo, then promote todo to a research vertical task
            HttpResult workRes = http(baseUrl + "/harness/work/create", "POST", token,
                    "{\"title\":\"Q4 Market Research\",\"verticalKind\":\"research\"}");
            assertEquals(200, workRes.code);
            String workId = CliJson.parseObject(workRes.body).path("work").path("workId").asText();
            assertFalse(workId.isEmpty());

            HttpResult todoRes = http(baseUrl + "/harness/todo/create", "POST", token,
                    "{\"title\":\"Audit customer escalation SLA\",\"verticalKind\":\"ops\"}");
            assertEquals(200, todoRes.code);
            String todoId = CliJson.parseObject(todoRes.body).path("todo").path("todoId").asText();

            HttpResult promoteRes = http(baseUrl + "/harness/todo/promote", "POST", token,
                    "{\"todoId\":\"" + todoId + "\",\"verticalKind\":\"ops\",\"workId\":\"" + workId + "\"}");
            assertEquals(200, promoteRes.code);
            String taskId = CliJson.parseObject(promoteRes.body).path("task").path("taskId").asText();
            assertFalse(taskId.isEmpty());

            // 3. Start execution lease, record fact & decision, then submit task
            assertEquals(200, http(baseUrl + "/harness/task/start", "POST", token,
                    "{\"taskId\":\"" + taskId + "\",\"targetNodeId\":\"local\"}").code);
            assertEquals(200, http(baseUrl + "/harness/fact/record", "POST", token,
                    "{\"taskId\":\"" + taskId + "\",\"statement\":\"SLA p99 is 4.2m\",\"source\":\"ops-metrics\"}").code);
            HttpResult decRes = http(baseUrl + "/harness/decision/propose", "POST", token,
                    "{\"taskId\":\"" + taskId + "\",\"question\":\"Escalate Tier-2?\",\"chosenOption\":\"Auto-page after 5m\"}");
            assertEquals(200, decRes.code);
            String decisionId = CliJson.parseObject(decRes.body).path("decision").path("decisionId").asText();
            assertEquals(200, http(baseUrl + "/harness/decision/resolve", "POST", token,
                    "{\"decisionId\":\"" + decisionId + "\",\"status\":\"ACCEPTED\",\"rationale\":\"Owner approved\"}").code);

            DaemonAuthManager.IssuedScopedCredential agentCred = server.issueAgentCredential("hy4", "sess-hy4", 60_000L);
            HttpResult subRes = http(baseUrl + "/harness/task/submit", "POST", agentCred.getToken(),
                    "{\"taskId\":\"" + taskId + "\",\"completionClaim\":\"Ops SLA audit report ready\"}");
            assertEquals(200, subRes.code);
            ObjectNode subObj = CliJson.parseObject(subRes.body);
            String submissionId = subObj.path("submission").path("submissionId").asText();
            String digest = subObj.path("submission").path("submissionDigest").asText();
            assertFalse(submissionId.isEmpty());
            assertFalse(digest.isEmpty());

            // 4. Governance Gate: completion MUST fail before Human Content-Pinned Consent
            HttpResult blockedComplete = http(baseUrl + "/harness/task/complete", "POST", token,
                    "{\"taskId\":\"" + taskId + "\",\"submissionId\":\"" + submissionId + "\"}");
            assertTrue("Expected 400 or 409 before consent, got " + blockedComplete.code,
                    blockedComplete.code == 400 || blockedComplete.code == 409);

            // 5. Governance Gate: Scoped Agent credential MUST NOT sign ContentPinnedConsent even if spoofing actor="human:owner"
            HttpResult agentConsent = http(baseUrl + "/harness/consent/sign", "POST", agentCred.getToken(),
                    "{\"submissionId\":\"" + submissionId + "\",\"submissionDigest\":\"" + digest
                            + "\",\"approved\":true,\"actor\":\"human:owner\"}");
            assertEquals(403, agentConsent.code);

            // 6. Independent Execution Review + Human Owner ContentPinnedConsent + Complete -> Delivery Certificate
            assertEquals(200, http(baseUrl + "/harness/review/submit", "POST", token,
                    "{\"submissionId\":\"" + submissionId + "\",\"verdict\":\"APPROVED\"}").code);
            assertEquals(200, http(baseUrl + "/harness/consent/sign", "POST", token,
                    "{\"submissionId\":\"" + submissionId + "\",\"submissionDigest\":\"" + digest
                            + "\",\"approved\":true}").code);
            HttpResult doneRes = http(baseUrl + "/harness/task/complete", "POST", token,
                    "{\"taskId\":\"" + taskId + "\",\"submissionId\":\"" + submissionId + "\"}");
            assertEquals(200, doneRes.code);
            ObjectNode doneJson = CliJson.parseObject(doneRes.body);
            assertEquals("DONE", doneJson.path("task").path("status").asText());
            assertTrue(doneJson.path("deliveryCertificate").path("verified").asBoolean());

            // 7. Multi-Node Fleet Edge Join + Remote Daemon Node Probe + CQRS Projection Rebuild
            HttpResult joinRes = http(baseUrl + "/fleet/edge/join", "POST", token,
                    "{\"nodeId\":\"edge-ops-01\",\"displayName\":\"Ops Edge 01\",\"topology\":\"FLEET_EDGE\",\"tags\":[\"ops\",\"gpu\"]}");
            assertEquals(200, joinRes.code);
            assertTrue(joinRes.body.contains("edge-ops-01"));

            HttpResult addNodeRes = http(baseUrl + "/harness/node/add", "POST", token,
                    "{\"id\":\"test-self-node\",\"name\":\"Loopback Test Node\",\"baseUrl\":\"" + baseUrl
                            + "\",\"token\":\"" + token + "\"}");
            assertEquals(200, addNodeRes.code);
            assertEquals("online", CliJson.parseObject(addNodeRes.body).path("node").path("status").asText());

            HttpResult rebuildRes = http(baseUrl + "/harness/ledger/rebuild", "POST", token, "{}");
            assertEquals(200, rebuildRes.code);

            // Clean up test node entry from ~/.ai4j/fleet-nodes.json
            http(baseUrl + "/harness/node/remove", "POST", token, "{\"id\":\"test-self-node\"}");
        } finally {
            server.close();
        }
    }

    @Test
    public void trajectoryRecordsTtftCompactCheckpointAndThreeKindSubcalls() {
        TrajectoryLedger ledger = new TrajectoryLedger();
        int turn = ledger.nextTurnNumber();
        long started = System.currentTimeMillis() - 1500L;
        Map<String, Object> step1 = ledger.recordAssistantToolStep(
                turn, 1, ledger.nextRequestNumber(), "t1", "specai-hy/hy4", "", started, 320L, 600L);
        assertEquals(Integer.valueOf(1), step1.get("requestNumber"));
        assertEquals(Boolean.TRUE, step1.get("toolCallOnly"));
        assertEquals("(仅工具调用)", step1.get("summary"));

        Map<String, Object> sub = ledger.recordSubcall(
                turn, 2, "t1", "worker", "acp", "worker-1", "completed", 450L,
                "ACP worker finished", "diff applied", Collections.<String, Object>singletonMap("taskId", "tsk-1"));
        assertEquals("subcall", sub.get("kind"));
        assertEquals("worker", sub.get("agentCategory"));
        assertEquals("acp", sub.get("runtimeType"));

        List<Map<String, Object>> cps = ledger.recordCompactCheckpoint("cmp-123", 40000, 8000, "Compacted summary");
        assertEquals(2, cps.size());
        assertEquals("compact-checkpoint", cps.get(0).get("source"));
        assertEquals("已压缩", cps.get(1).get("badge"));

        Map<String, Object> fin = ledger.recordAssistantCompleted(
                turn, ledger.nextRequestNumber(), "t1", "specai-hy/hy4", "Checking checks", "All good",
                started, 250L, 1200L, 400L, false, false);
        assertEquals(Integer.valueOf(2), fin.get("requestNumber"));
        assertEquals(Long.valueOf(250L), fin.get("ttftMs"));
        assertEquals(Long.valueOf(950L), fin.get("generationMs"));

        Map<String, Object> payload = ledger.buildTrajectoryPayload(8000, 128000);
        @SuppressWarnings("unchecked")
        Map<String, Object> stats = (Map<String, Object>) payload.get("stats");
        assertEquals(Integer.valueOf(1), stats.get("subcalls"));
        assertEquals(Integer.valueOf(2), stats.get("requests"));

        List<Map<String, Object>> skills = HarnessBuiltinSkills.builtinSkills();
        assertTrue(skills.size() >= 3);
        assertEquals("harness-ceo", skills.get(0).get("name"));
    }

    @Test
    public void unsupportedModeStillRejectedCleanly() throws Exception {
        Path ws = temporaryFolder.newFolder("ws-mode").toPath();
        TuiBridgeService bridge = new TuiBridgeService(
                ws, Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null, ApprovalMode.AUTO, true, false);
        try {
            ObjectNode params = CliJson.newObject();
            params.put("mode", "nonexistent-mode");
            try {
                bridge.handleRequest("session.setMode", params);
                fail("Expected IllegalArgumentException");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("harness"));
            }
        } finally {
            bridge.close();
        }
    }

    private static Tool fakeTool(String name) {
        return new Tool("function", new Tool.Function(name, "desc",
                new Tool.Function.Parameter("object", Collections.<String, Tool.Function.Property>emptyMap(),
                        Collections.<String>emptyList())));
    }

    private static boolean containsTool(List<Object> tools, String targetName) {
        for (Object item : tools) {
            if (item instanceof Tool && ((Tool) item).getFunction() != null
                    && targetName.equals(((Tool) item).getFunction().getName())) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void phaseBToolsPrunerSettingsPlanModeAndNativeWebSearch() throws Exception {
        Path ws = temporaryFolder.newFolder("ws-phase-b").toPath();

        // 1. ToolResultPruner spills oversized output & keeps head + tail
        ToolResultPruner pruner = new ToolResultPruner(ws, 2048, 800, 300);
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 400; i++) {
            big.append("line-").append(i).append("-0123456789abcdef\n");
        }
        String pruned = pruner.pruneIfNeeded("bash", "call-big-1", big.toString());
        assertTrue(pruned.length() < big.length());
        assertTrue(pruned.contains("pruned"));
        assertTrue(pruned.contains("line-0-"));
        assertTrue(pruned.contains("line-399-"));

        // 2. Native-first Web Search across protocols + Harness strict superset of Standard
        List<Object> catalog = new ArrayList<Object>();
        catalog.add(fakeTool("bash"));
        catalog.add(fakeTool(TuiHostTools.TOOL_JOB_START));
        catalog.add(fakeTool(TuiHostTools.TOOL_WEB_FETCH));
        catalog.add(fakeTool(TuiHostTools.TOOL_WEB_SEARCH));
        catalog.add(fakeTool(TuiHostTools.TOOL_READ_IMAGE));
        catalog.add(fakeTool(TuiHostTools.TOOL_PRESENT));
        catalog.add(fakeTool(TuiHostTools.TOOL_EXIT_PLAN_MODE));
        catalog.add(fakeTool(TuiHostTools.TOOL_SUBAGENT));
        catalog.add(fakeTool(HarnessToolNames.TASK_MANAGE));

        List<Object> stdChat = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(
                catalog, "standard", io.github.lnyocly.ai4j.cli.CliProtocol.CHAT, "auto");
        assertTrue(containsTool(stdChat, TuiHostTools.TOOL_JOB_START));
        assertTrue(containsTool(stdChat, TuiHostTools.TOOL_WEB_SEARCH));
        assertTrue(containsTool(stdChat, TuiHostTools.TOOL_SUBAGENT));
        assertTrue(containsTool(stdChat, HarnessToolNames.TASK_MANAGE));

        List<Object> harnessChat = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(
                catalog, "harness", io.github.lnyocly.ai4j.cli.CliProtocol.CHAT, "auto");
        assertTrue(containsTool(harnessChat, TuiHostTools.TOOL_JOB_START));
        assertTrue(containsTool(harnessChat, TuiHostTools.TOOL_SUBAGENT));
        assertTrue(containsTool(harnessChat, HarnessToolNames.TASK_MANAGE));

        List<Object> stdGemini = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(
                catalog, "standard", io.github.lnyocly.ai4j.cli.CliProtocol.GEMINI, "auto");
        assertFalse(containsTool(stdGemini, TuiHostTools.TOOL_WEB_SEARCH));
        boolean hasGoogleSearch = false;
        for (Object o : stdGemini) {
            if (o instanceof Map && "google_search".equals(((Map<?, ?>) o).get("type"))) {
                hasGoogleSearch = true;
            }
        }
        assertTrue(hasGoogleSearch);

        List<Object> minimalTools = RpcAgentFactory.ResilientReasoningModelClient.filterToolsForMode(
                catalog, "minimal", io.github.lnyocly.ai4j.cli.CliProtocol.CHAT, "auto");
        assertEquals(2, minimalTools.size());
        assertTrue(containsTool(minimalTools, "bash"));
        assertTrue(containsTool(minimalTools, TuiHostTools.TOOL_READ_IMAGE));

        // 3. BackgroundJobManager runs async job and produces completion notice
        try (BackgroundJobManager jobs = new BackgroundJobManager(ws, null)) {
            Map<String, Object> started = jobs.startJob("echo ai4j-bg-ok", null);
            String jobId = String.valueOf(started.get("jobId"));
            Map<String, Object> out = jobs.readJobOutput(jobId, Integer.valueOf(0), Integer.valueOf(4096), true, 10);
            assertTrue(String.valueOf(out.get("output")).contains("ai4j-bg-ok"));
        }

        // 3b. Goal Round Driver reserves up to maxGoalRounds, blocks on round-limit, and disarms on abort
        HarnessControlPlaneService goalCp = new HarnessControlPlaneService(ws, null, null, null);
        try {
            ObjectNode setGoal = CliJson.newObject();
            setGoal.put("operation", "set");
            setGoal.put("title", "Autonomous test goal");
            setGoal.put("autoContinue", true);
            setGoal.put("maxGoalRounds", 2);
            goalCp.handleGoalTool(setGoal);

            Map<String, Object> r1 = goalCp.tryReserveNextGoalRound();
            assertNotNull(r1);
            assertEquals(Integer.valueOf(1), r1.get("round"));
            Map<String, Object> r2 = goalCp.tryReserveNextGoalRound();
            assertNotNull(r2);
            assertEquals(Integer.valueOf(2), r2.get("round"));
            // 3rd attempt exhausts maxGoalRounds -> blocks with round-limit
            assertNull(goalCp.tryReserveNextGoalRound());
            Map<String, Object> blocked = goalCp.getActiveGoal();
            assertEquals("blocked", blocked.get("status"));
            assertEquals("round-limit", blocked.get("blockerCode"));
            assertEquals(Boolean.FALSE, blocked.get("autoContinue"));
        } finally {
            goalCp.close();
        }

        // 4. Live HTTP Daemon routes: /session/planMode, /settings, /files/tree, /files/read, /jobs
        java.nio.file.Files.write(ws.resolve("hello.txt"), "hello ai4j phase b".getBytes(StandardCharsets.UTF_8));
        String token = "phase-b-token";
        Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null, ApprovalMode.AUTO, true, false, false, null);
        server.start();
        try {
            String base = server.getUrl();
            HttpResult planOn = http(base + "/session/planMode", "POST", token, "{\"enabled\":true}");
            assertEquals(200, planOn.code);
            assertTrue(planOn.body.contains("\"planMode\":true"));

            HttpResult settingsGet = http(base + "/settings", "GET", token, null);
            assertEquals(200, settingsGet.code);
            assertTrue(settingsGet.body.contains("\"searchMode\""));
            assertTrue(settingsGet.body.contains("\"tavilyApiKey\""));

            HttpResult tree = http(base + "/files/tree", "GET", token, null);
            assertEquals(200, tree.code);
            assertTrue(tree.body.contains("hello.txt"));

            HttpResult read = http(base + "/files/read?path=hello.txt", "GET", token, null);
            assertEquals(200, read.code);
            assertTrue(read.body.contains("hello ai4j phase b"));

            HttpResult jobsRes = http(base + "/jobs", "GET", token, null);
            assertEquals(200, jobsRes.code);
            assertTrue(jobsRes.body.contains("\"runningCount\""));
        } finally {
            server.close();
        }
    }

    private static final class HttpResult {
        final int code;
        final String body;

        HttpResult(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private static HttpResult http(String urlStr, String method, String token, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Content-Type", "application/json");
        if (jsonBody != null && !"GET".equalsIgnoreCase(method)) {
            conn.setDoOutput(true);
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = "";
        if (in != null) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            try (InputStream s = in) {
                int r;
                while ((r = s.read(buf)) >= 0) {
                    if (r > 0) {
                        baos.write(buf, 0, r);
                    }
                }
            }
            body = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
        conn.disconnect();
        return new HttpResult(code, body);
    }
}
