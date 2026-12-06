package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import io.github.lnyocly.ai4j.coding.CodingAgentOptions;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.model.BlockType;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TuiBridgeModelMetaAndBreakdownTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path isolatedHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        isolatedHome = tempFolder.newFolder("home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void unconfiguredStartupOmitsActiveModelMetaAndKeepsContextLimit() throws Exception {
        try (TuiBridgeService service = new TuiBridgeService(
                tempFolder.newFolder("unconfigured").toPath(), Collections.<String, String>emptyMap(),
                new Properties(), null, null, null, null, null, ApprovalMode.SAFE, true, false)) {
            Map<?, ?> session = (Map<?, ?>) service.handleRequest("initialize", null).get("session");
            assertEquals(Boolean.FALSE, session.get("configured"));
            assertFalse(session.containsKey("activeModelMeta"));
            assertTrue(((Number) session.get("contextLimit")).intValue() > 0);
        }
    }

    @Test
    public void testParseOpenAiModelDescriptorMagpieAndNestedSchemas() throws Exception {
        Path ws = tempFolder.newFolder("ws-parse").toPath();
        try (TuiBridgeService service = new TuiBridgeService(
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE,
                true,
                false)) {

            // 1. Magpie-style descriptor with supported_reasoning_levels object array + descriptions + default_reasoning_level
            ObjectNode magpie = CliJson.parseObject("{"
                    + "\"id\":\"gpt-5.4-codex\","
                    + "\"display_name\":\"GPT-5.4 Codex\","
                    + "\"context_window\":262144,"
                    + "\"max_output_tokens\":32768,"
                    + "\"default_reasoning_level\":\"medium\","
                    + "\"supported_reasoning_levels\":["
                    + "{\"effort\":\"low\",\"description\":\"Fast responses\"},"
                    + "{\"id\":\"medium\",\"description\":\"Balanced depth\"},"
                    + "{\"level\":\"high\",\"description\":\"Deep reasoning\"},"
                    + "{\"value\":\"xhigh\",\"description\":\"Maximum reasoning\"}"
                    + "],"
                    + "\"tool_call\":true"
                    + "}");
            Map<String, Object> parsedMagpie = service.parseOpenAiModelDescriptor(magpie);
            assertNotNull(parsedMagpie);
            assertEquals("gpt-5.4-codex", parsedMagpie.get("id"));
            assertEquals("GPT-5.4 Codex", parsedMagpie.get("displayName"));
            assertEquals(Integer.valueOf(262144), parsedMagpie.get("contextWindow"));
            assertEquals(Integer.valueOf(32768), parsedMagpie.get("maxOutputTokens"));
            assertEquals(Boolean.TRUE, parsedMagpie.get("reasoning"));
            assertEquals("medium", parsedMagpie.get("defaultReasoningLevel"));
            assertEquals(Arrays.asList("low", "medium", "high", "xhigh"), parsedMagpie.get("reasoningLevels"));
            @SuppressWarnings("unchecked")
            Map<String, String> descs = (Map<String, String>) parsedMagpie.get("reasoningLevelDescriptions");
            assertNotNull(descs);
            assertEquals("Fast responses", descs.get("low"));
            assertEquals("Balanced depth", descs.get("medium"));
            assertEquals("Deep reasoning", descs.get("high"));
            assertEquals("Maximum reasoning", descs.get("xhigh"));

            // 2. Nested limits.* + nested reasoning object
            ObjectNode nestedLimits = CliJson.parseObject("{"
                    + "\"id\":\"deepseek-r2\","
                    + "\"limits\":{\"context\":196608,\"output\":16384},"
                    + "\"reasoning\":{\"enabled\":true,\"default\":\"high\",\"supported_efforts\":[\"low\",\"high\"]}"
                    + "}");
            Map<String, Object> parsedLimits = service.parseOpenAiModelDescriptor(nestedLimits);
            assertNotNull(parsedLimits);
            assertEquals(Integer.valueOf(196608), parsedLimits.get("contextWindow"));
            assertEquals(Integer.valueOf(16384), parsedLimits.get("maxOutputTokens"));
            assertEquals(Boolean.TRUE, parsedLimits.get("reasoning"));
            assertEquals("high", parsedLimits.get("defaultReasoningLevel"));
            assertEquals(Arrays.asList("low", "high"), parsedLimits.get("reasoningLevels"));

            // 3. top_provider.* + max_model_len + reasoning_effort_levels + default_reasoning_effort
            ObjectNode topProvider = CliJson.parseObject("{"
                    + "\"id\":\"qwen3-coder\","
                    + "\"top_provider\":{\"context_length\":131072,\"max_completion_tokens\":8192},"
                    + "\"reasoning_effort_levels\":[\"minimal\",\"medium\"],"
                    + "\"default_reasoning_effort\":\"minimal\""
                    + "}");
            Map<String, Object> parsedTop = service.parseOpenAiModelDescriptor(topProvider);
            assertNotNull(parsedTop);
            assertEquals(Integer.valueOf(131072), parsedTop.get("contextWindow"));
            assertEquals(Integer.valueOf(8192), parsedTop.get("maxOutputTokens"));
            assertEquals(Boolean.TRUE, parsedTop.get("reasoning"));
            assertEquals("minimal", parsedTop.get("defaultReasoningLevel"));
            assertEquals(Arrays.asList("minimal", "medium"), parsedTop.get("reasoningLevels"));

            // 4. max_context_tokens / max_model_len + limits.input + reasoning_levels object array
            ObjectNode vllm = CliJson.parseObject("{"
                    + "\"id\":\"local-vllm-model\","
                    + "\"max_model_len\":65536,"
                    + "\"max_tokens\":4096,"
                    + "\"reasoning_levels\":[{\"level\":\"low\",\"description\":\"Quick\"}]"
                    + "}");
            Map<String, Object> parsedVllm = service.parseOpenAiModelDescriptor(vllm);
            assertNotNull(parsedVllm);
            assertEquals(Integer.valueOf(65536), parsedVllm.get("contextWindow"));
            assertEquals(Integer.valueOf(4096), parsedVllm.get("maxOutputTokens"));
            assertEquals(Arrays.asList("low"), parsedVllm.get("reasoningLevels"));
            @SuppressWarnings("unchecked")
            Map<String, String> vllmDescs = (Map<String, String>) parsedVllm.get("reasoningLevelDescriptions");
            assertEquals("Quick", vllmDescs.get("low"));
        }
    }

    @Test
    public void testRecordAssistantToolStepSeparatesThinkingAndAssistantEntries() {
        TrajectoryLedger ledger = new TrajectoryLedger();
        long now = System.currentTimeMillis();

        List<Map<String, Object>> entries = ledger.recordAssistantStepEntries(
                1,
                2,
                1,
                "turn-1",
                "gpt-5.4",
                "Let me inspect the pom.xml file first.",
                "I'll read `pom.xml` to verify the Maven dependencies.",
                now - 500L,
                120L,
                500L
        );

        assertEquals(2, entries.size());
        Map<String, Object> thinkingEntry = entries.get(0);
        Map<String, Object> assistantEntry = entries.get(1);

        assertEquals("thinking", thinkingEntry.get("kind"));
        assertEquals("REASONING", thinkingEntry.get("role"));
        assertEquals("思考 · 请求 #1", thinkingEntry.get("source"));
        assertEquals("Let me inspect the pom.xml file first.", thinkingEntry.get("thinkingPreview"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> thinkingBlocks = (List<Map<String, Object>>) thinkingEntry.get("blocks");
        assertNotNull(thinkingBlocks);
        assertEquals(1, thinkingBlocks.size());
        assertEquals(BlockType.REASONING.name(), thinkingBlocks.get(0).get("type"));
        assertEquals("Let me inspect the pom.xml file first.", thinkingBlocks.get(0).get("text"));

        assertEquals("assistant", assistantEntry.get("kind"));
        assertEquals("ASSISTANT", assistantEntry.get("role"));
        assertEquals("回复 · 请求 #1", assistantEntry.get("source"));
        assertEquals(Boolean.FALSE, assistantEntry.get("toolCallOnly"));
        assertTrue(String.valueOf(assistantEntry.get("summary")).contains("pom.xml"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> assistantBlocks = (List<Map<String, Object>>) assistantEntry.get("blocks");
        assertNotNull(assistantBlocks);
        assertEquals(1, assistantBlocks.size());
        assertEquals(BlockType.TEXT.name(), assistantBlocks.get(0).get("type"));
        assertEquals("I'll read `pom.xml` to verify the Maven dependencies.", assistantBlocks.get(0).get("text"));

        // Thinking-only tool step must emit ONLY the thinking entry (no misleading assistant reply)
        List<Map<String, Object>> thinkingOnly = ledger.recordAssistantStepEntries(
                1,
                3,
                2,
                "turn-1",
                "gpt-5.4",
                "Checking repository layout before running grep.",
                null,
                now - 200L,
                40L,
                200L
        );
        assertEquals(1, thinkingOnly.size());
        assertEquals("thinking", thinkingOnly.get(0).get("kind"));
        assertEquals("REASONING", thinkingOnly.get(0).get("role"));

        // Backward-compatible 9-arg overload with neither thinking nor text still marks toolCallOnly
        Map<String, Object> legacyEntry = ledger.recordAssistantToolStep(
                1,
                4,
                3,
                "turn-1",
                "gpt-5.4",
                null,
                now,
                50L,
                100L
        );
        assertEquals("assistant", legacyEntry.get("kind"));
        assertEquals(Boolean.TRUE, legacyEntry.get("toolCallOnly"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> legacyBlocks = (List<Map<String, Object>>) legacyEntry.get("blocks");
        assertTrue(legacyBlocks.isEmpty());
    }

    @Test
    public void testReplaySessionEventsSeparatesThinkingAssistantAndCompactAndSuppressesCompactionReasoning() throws Exception {
        TrajectoryLedger ledger = new TrajectoryLedger();
        Map<String, Object> userPayload = new LinkedHashMap<String, Object>();
        userPayload.put("input", "Compact this conversation");

        Map<String, Object> reasoningPayload = new LinkedHashMap<String, Object>();
        reasoningPayload.put("kind", "reasoning");
        reasoningPayload.put("output", "Thinking step 1");

        Map<String, Object> assistantPayload = new LinkedHashMap<String, Object>();
        assistantPayload.put("thinking", "Inline thinking");
        assistantPayload.put("output", "Final assistant answer");

        Map<String, Object> compactPayload = new LinkedHashMap<String, Object>();
        compactPayload.put("compactionId", "cmp-99");
        compactPayload.put("beforeTokens", Integer.valueOf(12000));
        compactPayload.put("afterTokens", Integer.valueOf(2400));
        compactPayload.put("beforeItemCount", Integer.valueOf(18));
        compactPayload.put("afterItemCount", Integer.valueOf(4));
        compactPayload.put("strategy", "checkpoint");
        compactPayload.put("fallbackSummary", Boolean.FALSE);
        compactPayload.put("automatic", Boolean.TRUE);
        compactPayload.put("forkedPrefix", Boolean.TRUE);
        compactPayload.put("summary", "## Goal\nKeep tests green");

        List<SessionEvent> events = Arrays.asList(
                SessionEvent.builder().eventId("e1").type(SessionEventType.USER_MESSAGE).turnId("t1").payload(userPayload).build(),
                SessionEvent.builder().eventId("e2").type(SessionEventType.ASSISTANT_MESSAGE).turnId("t1").payload(reasoningPayload).build(),
                SessionEvent.builder().eventId("e3").type(SessionEventType.ASSISTANT_MESSAGE).turnId("t1").payload(assistantPayload).build(),
                SessionEvent.builder().eventId("e4").type(SessionEventType.COMPACT).turnId("t1").payload(compactPayload).build()
        );
        ledger.replaySessionEvents(events);

        Map<String, Object> traj = ledger.buildTrajectoryPayload(2400, 128000);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries = (List<Map<String, Object>>) traj.get("entries");
        assertEquals(5, entries.size());
        assertEquals("user", entries.get(0).get("kind"));
        assertEquals("thinking", entries.get(1).get("kind"));
        assertEquals("Thinking step 1", entries.get(1).get("thinkingPreview"));
        assertEquals("thinking", entries.get(2).get("kind"));
        assertEquals("Inline thinking", entries.get(2).get("thinkingPreview"));
        assertEquals("assistant", entries.get(3).get("kind"));
        assertEquals("Final assistant answer", entries.get(3).get("preview"));
        assertEquals("compact", entries.get(4).get("kind"));
        @SuppressWarnings("unchecked")
        Map<String, Object> compactMeta = (Map<String, Object>) entries.get(4).get("sourceMeta");
        assertEquals(Integer.valueOf(12000), compactMeta.get("beforeTokens"));
        assertEquals(Integer.valueOf(2400), compactMeta.get("afterTokens"));
        assertEquals(Integer.valueOf(18), compactMeta.get("beforeItemCount"));
        assertEquals(Integer.valueOf(4), compactMeta.get("afterItemCount"));
        assertEquals("checkpoint", compactMeta.get("strategy"));
        assertEquals(Boolean.FALSE, compactMeta.get("fallbackSummary"));
        assertEquals(Boolean.TRUE, compactMeta.get("automatic"));
        assertEquals(Boolean.TRUE, compactMeta.get("forkedPrefix"));

        // Verify CodingAgentOptions default compactSummaryMaxOutputTokens raised to 8192
        assertEquals(8192, CodingAgentOptions.builder().build().getCompactSummaryMaxOutputTokens());

        // Verify ResilientReasoningModelClient does not inject reasoning effort on legacy OR forked-prefix compaction prompts
        final AgentPrompt[] capturedPrompt = new AgentPrompt[1];
        AgentModelClient delegate = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                capturedPrompt[0] = prompt;
                return AgentModelResult.builder().outputText("{\"goal\":\"ok\"}").build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                throw new UnsupportedOperationException();
            }
        };
        RpcAgentFactory.ResilientReasoningModelClient client = new RpcAgentFactory.ResilientReasoningModelClient(
                delegate,
                CliProtocol.CHAT,
                new java.util.function.Supplier<String>() {
                    @Override
                    public String get() {
                        return "high";
                    }
                },
                1,
                0L
        );
        AgentPrompt compactPrompt = AgentPrompt.builder()
                .model("gpt-5.4")
                .systemPrompt("You create context checkpoint summaries for coding sessions. Return only JSON.")
                .maxOutputTokens(Integer.valueOf(8192))
                .store(Boolean.FALSE)
                .build();
        client.create(compactPrompt);
        assertNotNull(capturedPrompt[0]);
        assertEquals(null, capturedPrompt[0].getReasoning());
        assertEquals(Integer.valueOf(8192), capturedPrompt[0].getMaxOutputTokens());

        capturedPrompt[0] = null;
        AgentPrompt forkedCompactPrompt = AgentPrompt.builder()
                .model("gpt-5.4")
                .systemPrompt("You are a coding agent operating inside a local workspace.")
                .items(Arrays.<Object>asList(
                        io.github.lnyocly.ai4j.agent.util.AgentInputItem.userMessage("Work on task A"),
                        io.github.lnyocly.ai4j.agent.util.AgentInputItem.userMessage(
                                "CRITICAL: " + io.github.lnyocly.ai4j.coding.compact.CodingSessionCompactor.FORKED_COMPACT_MARKER
                        )
                ))
                .maxOutputTokens(Integer.valueOf(8192))
                .store(Boolean.FALSE)
                .build();
        client.create(forkedCompactPrompt);
        assertNotNull(capturedPrompt[0]);
        assertEquals(null, capturedPrompt[0].getReasoning());
        assertEquals("You are a coding agent operating inside a local workspace.", capturedPrompt[0].getSystemPrompt());
        assertEquals(Integer.valueOf(8192), capturedPrompt[0].getMaxOutputTokens());
    }

    @Test
    public void testContextBreakdownCalculationsAndNoHardcoded1600() {
        TrajectoryLedger ledger = new TrajectoryLedger();

        // Without measured prompt tokens or fallback, systemPromptTokens must be 0 (never hardcoded 1600)
        Map<String, Object> emptyStats = ledger.buildStatsSnapshot(10000, 128000);
        assertEquals(Integer.valueOf(0), emptyStats.get("systemPromptTokens"));
        assertEquals(Integer.valueOf(0), emptyStats.get("toolDefTokens"));
        assertEquals(Integer.valueOf(10000), emptyStats.get("contextTokens"));
        assertEquals(Integer.valueOf(128000), emptyStats.get("contextLimit"));
        assertNotNull(emptyStats.get("contextBreakdown"));

        // With full multi-dimensional breakdown + measured prompt budget + loaded skill
        ledger.recordPromptTokenBreakdown(950, 2600);
        ledger.recordLoadedSkillTokens(300);

        TrajectoryLedger.ContextBreakdownInput input = new TrajectoryLedger.ContextBreakdownInput();
        input.mcpToolsTokens = 400;
        input.mcpDeferredTokens = 1320;
        input.mcpToolCount = 8;
        Map<String, Object> srv = new LinkedHashMap<String, Object>();
        srv.put("name", "filesystem");
        srv.put("tokens", Integer.valueOf(1320));
        srv.put("toolCount", Integer.valueOf(6));
        srv.put("deferred", Boolean.TRUE);
        input.mcpServers = Collections.singletonList(srv);
        input.skillsTokens = 150;
        input.memoryFilesTokens = 500;
        Map<String, Object> mem = new LinkedHashMap<String, Object>();
        mem.put("name", "AGENTS.md");
        mem.put("tokens", Integer.valueOf(500));
        input.memoryFiles = Collections.singletonList(mem);
        input.autoCompactEnabled = true;
        input.autoCompactThresholdPercent = 80;

        Map<String, Object> stats = ledger.buildStatsSnapshot(20000, 100000, input);
        assertEquals(Integer.valueOf(20000), stats.get("contextTokens"));
        assertEquals(Integer.valueOf(100000), stats.get("contextLimit"));
        assertEquals(Integer.valueOf(950), stats.get("systemPromptTokens"));
        assertEquals(Integer.valueOf(2600), stats.get("toolDefTokens"));

        @SuppressWarnings("unchecked")
        Map<String, Object> bd = (Map<String, Object>) stats.get("contextBreakdown");
        assertNotNull(bd);
        assertEquals(Integer.valueOf(950), bd.get("systemPromptTokens"));
        assertEquals(Integer.valueOf(2200), bd.get("systemToolsTokens"));
        assertEquals(Integer.valueOf(400), bd.get("mcpToolsTokens"));
        assertEquals(Integer.valueOf(1320), bd.get("mcpDeferredTokens"));
        assertEquals(Integer.valueOf(8), bd.get("mcpToolCount"));
        assertEquals(Integer.valueOf(450), bd.get("skillsTokens"));
        assertEquals(Integer.valueOf(500), bd.get("memoryFilesTokens"));
        // 20000 - 950 - 2200 - 400 - 450 - 500 = 15500
        assertEquals(Integer.valueOf(15500), bd.get("messagesTokens"));
        assertEquals(Boolean.TRUE, bd.get("autoCompactEnabled"));
        assertEquals(Integer.valueOf(80), bd.get("autoCompactThresholdPercent"));
        // 100000 - 80000 = 20000
        assertEquals(Integer.valueOf(20000), bd.get("autoCompactBufferTokens"));
        // 80000 - 20000 = 60000
        assertEquals(Integer.valueOf(60000), bd.get("freeSpaceTokens"));
        assertEquals(Integer.valueOf(60000), bd.get("untilAutoCompactTokens"));
    }

    @Test
    public void testBackgroundWarmupSingleSourceOfTruthSettingsOverrideAndWorkspaceMemoryFiles() throws Exception {
        HttpServer mockGateway = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final String modelsPayload = "{"
                + "\"data\":[{"
                + "\"id\":\"magpie-pro\","
                + "\"display_name\":\"Magpie Pro\","
                + "\"context_window\":262144,"
                + "\"max_output_tokens\":32768,"
                + "\"default_reasoning_level\":\"medium\","
                + "\"supported_reasoning_levels\":["
                + "{\"effort\":\"low\",\"description\":\"Quick\"},"
                + "{\"effort\":\"medium\",\"description\":\"Standard\"},"
                + "{\"effort\":\"high\",\"description\":\"Thorough\"}"
                + "],"
                + "\"tool_call\":true"
                + "}]}";
        mockGateway.createContext("/v1/models", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                byte[] bytes = modelsPayload.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            }
        });
        mockGateway.start();

        Path ws = tempFolder.newFolder("ws-warmup").toPath();
        Files.write(ws.resolve("AGENTS.md"), "# Repository Rules\nAlways preserve Java 8 compatibility.\n".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("CLAUDE.md"), "# Claude Instructions\nKeep changes focused.\n".getBytes(StandardCharsets.UTF_8));

        try (TuiBridgeService service = new TuiBridgeService(
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                "openai",
                "chat",
                "magpie-pro",
                "sk-local-test",
                "http://127.0.0.1:" + mockGateway.getAddress().getPort() + "/",
                ApprovalMode.SAFE,
                true,
                false)) {

            final CountDownLatch statusLatch = new CountDownLatch(1);
            try (AutoCloseable sub = service.subscribeEvents(new Consumer<TuiBridgeService.BridgeEvent>() {
                @Override
                public void accept(TuiBridgeService.BridgeEvent ev) {
                    if ("session.status".equals(ev.getEvent())
                            && Integer.valueOf(262144).equals(ev.getData().get("contextLimit"))) {
                        statusLatch.countDown();
                    }
                }
            })) {
                service.handleRequest("initialize", null);
                assertTrue("Expected background model catalog warmup to emit updated session.status",
                        statusLatch.await(5, TimeUnit.SECONDS));
            }

            Map<String, Object> snap = service.handleRequest("session.get", null);
            assertEquals(Integer.valueOf(262144), snap.get("contextLimit"));
            assertEquals(Integer.valueOf(32768), snap.get("maxOutputTokens"));
            assertEquals("medium", snap.get("reasoningEffort"));
            assertEquals(Boolean.TRUE, snap.get("autoCompactEnabled"));
            assertEquals(Integer.valueOf(85), snap.get("autoCompactThresholdPercent"));

            @SuppressWarnings("unchecked")
            Map<String, Object> activeMeta = (Map<String, Object>) snap.get("activeModelMeta");
            assertNotNull(activeMeta);
            assertEquals("magpie-pro", activeMeta.get("id"));
            assertEquals("Magpie Pro", activeMeta.get("displayName"));
            assertEquals(Integer.valueOf(262144), activeMeta.get("contextWindow"));
            assertEquals(Integer.valueOf(32768), activeMeta.get("maxOutputTokens"));
            assertEquals("auto", activeMeta.get("contextWindowSource"));
            assertEquals("medium", activeMeta.get("defaultReasoningLevel"));
            assertEquals(Arrays.asList("low", "medium", "high"), activeMeta.get("reasoningLevels"));

            // Consistency between SessionSnapshot.stats and session.trajectory.stats + memoryFiles breakdown
            @SuppressWarnings("unchecked")
            Map<String, Object> snapStats = (Map<String, Object>) snap.get("stats");
            Map<String, Object> trajectory = service.handleRequest("session.trajectory", null);
            @SuppressWarnings("unchecked")
            Map<String, Object> trajStats = (Map<String, Object>) trajectory.get("stats");
            assertEquals(snap.get("contextLimit"), snapStats.get("contextLimit"));
            assertEquals(snap.get("contextLimit"), trajStats.get("contextLimit"));
            assertEquals(snap.get("contextTokens"), snapStats.get("contextTokens"));
            assertEquals(snap.get("contextTokens"), trajStats.get("contextTokens"));

            @SuppressWarnings("unchecked")
            Map<String, Object> bd = (Map<String, Object>) snapStats.get("contextBreakdown");
            assertNotNull(bd);
            assertTrue(((Number) bd.get("memoryFilesTokens")).intValue() > 0);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> memFiles = (List<Map<String, Object>>) bd.get("memoryFiles");
            assertEquals(2, memFiles.size());

            // Manual contextWindow override + autoCompact settings via settings.update (agent namespace)
            ObjectNode overrideParams = CliJson.newObject();
            overrideParams.put("namespace", "agent");
            ObjectNode patch = CliJson.newObject();
            patch.put("contextWindow", 100000);
            patch.put("autoCompactEnabled", false);
            patch.put("autoCompactThresholdPercent", 75);
            overrideParams.set("patch", patch);
            service.handleRequest("settings.update", overrideParams);

            Map<String, Object> afterOverride = service.handleRequest("session.get", null);
            assertEquals(Integer.valueOf(100000), afterOverride.get("contextLimit"));
            assertEquals(Boolean.FALSE, afterOverride.get("autoCompactEnabled"));
            assertEquals(Integer.valueOf(75), afterOverride.get("autoCompactThresholdPercent"));
            @SuppressWarnings("unchecked")
            Map<String, Object> overrideMeta = (Map<String, Object>) afterOverride.get("activeModelMeta");
            assertEquals("manual", overrideMeta.get("contextWindowSource"));
            assertEquals(Integer.valueOf(100000), overrideMeta.get("contextWindow"));

            @SuppressWarnings("unchecked")
            Map<String, Object> overrideStats = (Map<String, Object>) afterOverride.get("stats");
            @SuppressWarnings("unchecked")
            Map<String, Object> overrideBd = (Map<String, Object>) overrideStats.get("contextBreakdown");
            int usedWhenDisabled = ((Number) overrideStats.get("contextTokens")).intValue();
            assertEquals(Integer.valueOf(0), overrideBd.get("autoCompactBufferTokens"));
            assertEquals(Integer.valueOf(Math.max(0, 100000 - usedWhenDisabled)), overrideBd.get("freeSpaceTokens"));
            assertEquals(Boolean.FALSE, overrideBd.get("autoCompactEnabled"));

            // Re-enable autoCompact at 75% and verify buffer + free space + used add up exactly to 100000
            ObjectNode enableCompactParams = CliJson.newObject();
            enableCompactParams.put("namespace", "agent");
            ObjectNode enableCompactPatch = CliJson.newObject();
            enableCompactPatch.put("autoCompactEnabled", true);
            enableCompactPatch.put("autoCompactThresholdPercent", 75);
            enableCompactParams.set("patch", enableCompactPatch);
            service.handleRequest("settings.update", enableCompactParams);

            Map<String, Object> afterCompactOn = service.handleRequest("session.get", null);
            @SuppressWarnings("unchecked")
            Map<String, Object> compactOnStats = (Map<String, Object>) afterCompactOn.get("stats");
            @SuppressWarnings("unchecked")
            Map<String, Object> compactOnBd = (Map<String, Object>) compactOnStats.get("contextBreakdown");
            int usedWhenEnabled = ((Number) compactOnStats.get("contextTokens")).intValue();
            assertEquals(Integer.valueOf(25000), compactOnBd.get("autoCompactBufferTokens"));
            assertEquals(Integer.valueOf(Math.max(0, 75000 - usedWhenEnabled)), compactOnBd.get("freeSpaceTokens"));
            assertEquals(Boolean.TRUE, compactOnBd.get("autoCompactEnabled"));

            // Reset contextWindow back to "auto"
            ObjectNode resetParams = CliJson.newObject();
            resetParams.put("namespace", "agent");
            ObjectNode resetPatch = CliJson.newObject();
            resetPatch.put("contextWindow", "auto");
            resetParams.set("patch", resetPatch);
            service.handleRequest("settings.update", resetParams);

            Map<String, Object> afterReset = service.handleRequest("session.get", null);
            assertEquals(Integer.valueOf(262144), afterReset.get("contextLimit"));
            @SuppressWarnings("unchecked")
            Map<String, Object> resetMeta = (Map<String, Object>) afterReset.get("activeModelMeta");
            assertEquals("auto", resetMeta.get("contextWindowSource"));
        } finally {
            mockGateway.stop(0);
        }
    }

    @Test
    public void testPerItemQueueRemoveSteerClearAndPerTurnUsageHelper() throws Exception {
        Path ws = tempFolder.newFolder("ws-queue").toPath();
        try (TuiBridgeService service = new TuiBridgeService(
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE,
                true,
                false)) {

            java.lang.reflect.Field slotField = TuiBridgeService.class.getDeclaredField("activeSlot");
            slotField.setAccessible(true);
            TuiSessionSlot slot = (TuiSessionSlot) slotField.get(service);
            List<Map<String, Object>> queue = slot.queuedPrompts;
            Map<String, Object> q1 = new LinkedHashMap<String, Object>();
            q1.put("id", "q-1");
            q1.put("input", "First queued message");
            Map<String, Object> q2 = new LinkedHashMap<String, Object>();
            q2.put("id", "q-2");
            q2.put("input", "Second queued message");
            Map<String, Object> q3 = new LinkedHashMap<String, Object>();
            q3.put("id", "q-3");
            q3.put("input", "Third queued message");
            queue.add(q1);
            queue.add(q2);
            queue.add(q3);

            // 1. session.queue.remove removes q-2 only
            ObjectNode remParams = CliJson.newObject();
            remParams.put("id", "q-2");
            Map<String, Object> remRes = service.handleRequest("session.queue.remove", remParams);
            assertEquals(Boolean.TRUE, remRes.get("removed"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> afterRem = (List<Map<String, Object>>) remRes.get("queuedPrompts");
            assertEquals(2, afterRem.size());
            assertEquals("q-1", afterRem.get(0).get("id"));
            assertEquals("q-3", afterRem.get(1).get("id"));

            // 2. session.queue.steer removes q-1 and emits session.steered
            final CountDownLatch steeredLatch = new CountDownLatch(1);
            try (AutoCloseable sub = service.subscribeEvents(new Consumer<TuiBridgeService.BridgeEvent>() {
                @Override
                public void accept(TuiBridgeService.BridgeEvent ev) {
                    if ("session.steered".equals(ev.getEvent())
                            && "First queued message".equals(ev.getData().get("input"))) {
                        steeredLatch.countDown();
                    }
                }
            })) {
                ObjectNode steerParams = CliJson.newObject();
                steerParams.put("id", "q-1");
                Map<String, Object> steerRes = service.handleRequest("session.queue.steer", steerParams);
                assertEquals(Boolean.TRUE, steerRes.get("steered"));
                assertEquals("First queued message", steerRes.get("input"));
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> afterSteer = (List<Map<String, Object>>) steerRes.get("queuedPrompts");
                assertEquals(1, afterSteer.size());
                assertEquals("q-3", afterSteer.get(0).get("id"));
                assertTrue(steeredLatch.await(2, TimeUnit.SECONDS));
            }

            // 3. session.queue.clear with optional id removes only q-3
            ObjectNode clearIdParams = CliJson.newObject();
            clearIdParams.put("id", "q-3");
            Map<String, Object> clearRes = service.handleRequest("session.queue.clear", clearIdParams);
            assertEquals(Boolean.TRUE, clearRes.get("cleared"));
            assertEquals(Boolean.TRUE, clearRes.get("removed"));
            assertTrue(queue.isEmpty());
        }

        // 4. Verify per-turn usage map computation
        Map<String, Object> fallbackUsage = TuiBridgeService.buildPerTurnUsageMap(null, 1200, "thinking", "final answer");
        assertEquals(Long.valueOf(1200L), fallbackUsage.get("inputTokens"));
        assertEquals(Long.valueOf(1200L), fallbackUsage.get("uncachedInputTokens"));
        assertEquals(Long.valueOf(0L), fallbackUsage.get("cacheReadTokens"));
        assertTrue(((Long) fallbackUsage.get("outputTokens")).longValue() > 0L);
        assertEquals(
                Long.valueOf(((Long) fallbackUsage.get("inputTokens")).longValue() + ((Long) fallbackUsage.get("outputTokens")).longValue()),
                fallbackUsage.get("totalTokens")
        );
    }

    @Test
    public void testPromptContextBreakdownStripsEmbeddedSectionsAndTotalsStayConsistent() {
        String rawSystemPrompt = "Core system instructions.\n\n"
                + "<available_skills>\n"
                + "skill-a: huge catalog text\n"
                + "</available_skills>\n\n"
                + "<agents_md path=\"AGENTS.md\">\n"
                + "Repo rules text\n"
                + "</agents_md>\n\n"
                + "<claude_md path=\"CLAUDE.md\">\n"
                + "Claude rules text\n"
                + "</claude_md>\n\n"
                + "Tail guidance.";
        String stripped = PromptContextBreakdownMath.stripEmbeddedBreakdownSections(rawSystemPrompt);
        assertTrue(stripped.contains("Core system instructions."));
        assertTrue(stripped.contains("Tail guidance."));
        assertFalse(stripped.contains("<available_skills>"));
        assertFalse(stripped.contains("huge catalog text"));
        assertFalse(stripped.contains("<agents_md"));
        assertFalse(stripped.contains("<claude_md"));

        TrajectoryLedger.ContextBreakdownInput input = new TrajectoryLedger.ContextBreakdownInput();
        input.messagesTokens = 7600;
        input.fallbackSystemPromptTokens = 3400;
        input.fallbackSystemToolsTokens = 6300;
        input.skillsTokens = 9100;
        input.memoryFilesTokens = 5500;
        input.autoCompactEnabled = true;
        input.autoCompactThresholdPercent = 85;

        PromptContextBreakdownMath.Result r = PromptContextBreakdownMath.compute(0, 1_000_000, -1, -1, 0, input);
        int sumUsed = r.messagesTokens + r.systemToolsTokens + r.mcpToolsTokens
                + r.skillsTokens + r.systemPromptTokens + r.memoryFilesTokens;
        assertEquals(7600, r.messagesTokens);
        assertEquals(sumUsed, r.effectiveContextTokens);
        assertEquals(150000, r.autoCompactBufferTokens);
        assertEquals(1_000_000, r.effectiveContextTokens + r.autoCompactBufferTokens + r.freeSpaceTokens);

        input.autoCompactEnabled = false;
        PromptContextBreakdownMath.Result rOff = PromptContextBreakdownMath.compute(0, 1_000_000, -1, -1, 0, input);
        assertEquals(0, rOff.autoCompactBufferTokens);
        assertEquals(1_000_000, rOff.effectiveContextTokens + rOff.freeSpaceTokens);
    }

    @Test
    public void testMultiStepToolCallingTelemetryResetsLiveStreamAndExcludesToolDuration() {
        TrajectoryLedger ledger = new TrajectoryLedger();
        int turn = ledger.nextTurnNumber();
        ledger.recordUserInput(turn, "t-1", "Run 10 tool steps", null);

        // Simulate 10 steps: each step streams 400 chars (~100 tok) over 2000ms (TTFT=400ms, model=2400ms -> ~50 tok/s)
        // followed by 3000ms of tool execution time.
        String stepText = new String(new char[400]).replace('\0', 'a');
        for (int step = 1; step <= 10; step++) {
            ledger.updateLiveStreamProgress(200, 1000L, 1400L);
            ledger.updateLiveStreamProgress(200, 2000L, 2400L);
            ledger.recordAssistantStepEntries(turn, step, ledger.nextRequestNumber(), "t-1", "mock-model", "", stepText, 1000L, 400L, 2400L);
            ledger.recordToolDuration(3000L);
        }

        // Also add a pure tool-call step with zero text/reasoning deltas (ttft = -1, model = 1500ms)
        ledger.recordAssistantStepEntries(turn, 11, ledger.nextRequestNumber(), "t-1", "mock-model", "", "", 1000L, -1L, 1500L);
        ledger.recordToolDuration(2000L);

        // Mid-turn streaming step 12: 100 chars over 500ms -> ~50 tok/s (must NOT carry over chars from steps 1..11!)
        ledger.updateLiveStreamProgress(100, 500L, 900L);

        Map<String, Object> midStats = ledger.buildStatsSnapshot(0, 128000);
        int midTps = ((Number) midStats.get("tokensPerSec")).intValue();
        long midTtft = ((Number) midStats.get("avgTtftMs")).longValue();
        long midModelMs = ((Number) midStats.get("modelDurationMs")).longValue();
        long midToolMs = ((Number) midStats.get("toolDurationMs")).longValue();

        assertEquals("avgTtftMs must be populated mid-turn from tool steps (ignoring -1 pure-tool steps)", 400L, midTtft);
        assertEquals("modelDurationMs must sum model step durations + live step only (excluding 32000ms tool time)",
                10 * 2400L + 1500L + 900L, midModelMs);
        assertEquals("toolDurationMs must track tool execution separately", 32000L, midToolMs);
        assertTrue("tokensPerSec must stay realistic (~50 tok/s), never inflated to 700+, got: " + midTps,
                midTps >= 40 && midTps <= 60);
    }
}
