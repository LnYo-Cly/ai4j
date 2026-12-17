package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic tests for {@link AcpChatSessionBridge}, multi-model runtime instance routing,
 * and expanded {@link AcpClientCatalog} entries.
 */
public class AcpChatSessionBridgeTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    /**
     * Minimal mock ACP JSON-RPC 2.0 stdio server launched as a real child JVM in tests.
     */
    public static final class MockAcpStdioAgent {
        public static void main(String[] args) throws Exception {
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String currentModel = "default-model";
            int turnCount = 0;
            String line;
            while ((line = in.readLine()) != null) {
                ObjectNode msg = CliJson.parseObjectOrNull(line.trim());
                if (msg == null) continue;
                String method = msg.path("method").asText("");
                JsonNode idNode = msg.get("id");
                if ("initialize".equals(method)) {
                    writeResult(idNode, mapOf("protocolVersion", 1, "agentInfo", mapOf("name", "mock-acp")));
                } else if ("session/new".equals(method)) {
                    writeResult(idNode, mapOf("sessionId", "mock-sess-42"));
                } else if ("session/set_model".equals(method)) {
                    String m = msg.path("params").path("modelId").asText("");
                    if (!m.isEmpty()) currentModel = m;
                    writeResult(idNode, mapOf("modelId", currentModel));
                } else if ("session/prompt".equals(method)) {
                    turnCount++;
                    String prompt = msg.path("params").path("prompt").path(0).path("text").asText("");
                    writeUpdate(mapOf("sessionUpdate", "agent_thought_chunk", "content", mapOf("type", "text", "text", "thinking-" + turnCount)));
                    writeUpdate(mapOf("sessionUpdate", "tool_call", "toolCallId", "tc-" + turnCount, "kind", "read", "title", "Inspect README", "status", "in_progress"));
                    writeUpdate(mapOf("sessionUpdate", "tool_call_update", "toolCallId", "tc-" + turnCount, "kind", "read", "title", "Inspect README", "status", "completed", "content", mapOf("type", "text", "text", "ok")));
                    writeUpdate(mapOf("sessionUpdate", "agent_message_chunk", "content", mapOf("type", "text", "text", "reply[" + turnCount + ":" + currentModel + "]:" + prompt)));
                    writeResult(idNode, mapOf("stopReason", "end_turn"));
                }
            }
        }

        private static void writeUpdate(Map<String, Object> update) {
            Map<String, Object> frame = new LinkedHashMap<String, Object>();
            frame.put("jsonrpc", "2.0");
            frame.put("method", "session/update");
            frame.put("params", Collections.singletonMap("update", update));
            System.out.println(CliJson.toJson(frame));
            System.out.flush();
        }

        private static void writeResult(JsonNode idNode, Map<String, Object> result) {
            Map<String, Object> frame = new LinkedHashMap<String, Object>();
            frame.put("jsonrpc", "2.0");
            frame.put("id", idNode != null && idNode.isIntegralNumber() ? Long.valueOf(idNode.asLong()) : (idNode == null ? null : idNode.asText()));
            frame.put("result", result);
            System.out.println(CliJson.toJson(frame));
            System.out.flush();
        }

        private static Map<String, Object> mapOf(Object... kv) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            for (int i = 0; i + 1 < kv.length; i += 2) {
                m.put(String.valueOf(kv[i]), kv[i + 1]);
            }
            return m;
        }
    }

    @Test
    public void streamsMultipleTurnsOverPersistentAcpSubprocessAndSwitchesModels() throws Exception {
        String javaBin = Paths.get(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java").toString();
        String classpath = System.getProperty("java.class.path");

        Map<String, Object> runtime = new LinkedHashMap<String, Object>();
        runtime.put("id", "rt-mock-acp");
        runtime.put("name", "Mock Codex");
        runtime.put("runtimeType", "acp");
        runtime.put("command", javaBin);
        runtime.put("args", Arrays.asList("-cp", classpath, MockAcpStdioAgent.class.getName()));
        runtime.put("isolationMode", "shared");
        runtime.put("permissionMode", "safe");
        runtime.put("model", "o3");

        Path workspace = temporaryFolder.newFolder("ws").toPath();
        Path cfgDir = temporaryFolder.newFolder("cfg").toPath();

        final List<String> thinking = new ArrayList<String>();
        final List<String> deltas = new ArrayList<String>();
        final List<String> toolEvents = new ArrayList<String>();

        AcpChatSessionBridge.StreamListener listener = new AcpChatSessionBridge.StreamListener() {
            @Override public void onThinkingDelta(String delta) { thinking.add(delta); }
            @Override public void onTextDelta(String delta) { deltas.add(delta); }
            @Override public void onToolStart(String callId, String verb, String target, String arguments) { toolEvents.add("start:" + callId + ":" + target); }
            @Override public void onToolFinish(String callId, String summary, String rawOutput, boolean failed) { toolEvents.add("finish:" + callId + ":" + failed); }
        };

        AcpChatSessionBridge bridge = new AcpChatSessionBridge();
        try {
            AcpChatSessionBridge.PromptTurnResult turn1 = bridge.executePrompt(runtime, workspace, cfgDir, "hello", "o3", listener);
            assertEquals("reply[1:o3]:hello", turn1.output);
            assertEquals("thinking-1", turn1.thinking);
            assertEquals("end_turn", turn1.stopReason);
            assertTrue(bridge.isAlive());
            assertTrue(toolEvents.contains("start:tc-1:Inspect README"));
            assertTrue(toolEvents.contains("finish:tc-1:false"));

            // Turn 2 reuses the same persistent subprocess and switches model via session/set_model
            AcpChatSessionBridge.PromptTurnResult turn2 = bridge.executePrompt(runtime, workspace, cfgDir, "second", "gpt-5.3-codex", listener);
            assertEquals("reply[2:gpt-5.3-codex]:second", turn2.output);
            assertEquals("thinking-2", turn2.thinking);
            assertTrue(deltas.size() >= 2);
            assertTrue(thinking.size() >= 2);
        } finally {
            bridge.close();
        }
        assertFalse(bridge.isAlive());
    }

    @Test
    public void supportsMultiModelRuntimeInstanceCreationUpdateAndRouting() throws Exception {
        File cfgDir = temporaryFolder.newFolder("vault-cfg");
        RuntimeSecretVault vault = new RuntimeSecretVault(cfgDir.toPath());

        ObjectNode createParams = CliJson.newObject();
        createParams.put("id", "rt-codex-multi");
        createParams.put("name", "Codex Multi-Model");
        createParams.put("runtimeType", "acp");
        createParams.put("command", "codex-acp");
        ArrayNode modelsArr = createParams.putArray("models");
        modelsArr.add("o3");
        modelsArr.add("gpt-5.3-codex");
        modelsArr.add("gpt-5.4");

        Map<String, Object> entry = HarnessRuntimePoolRoutes.buildCreatedRuntimeEntry(createParams, vault);
        assertEquals("o3", entry.get("model"));
        assertEquals(Arrays.asList("o3", "gpt-5.3-codex", "gpt-5.4"), entry.get("models"));

        RuntimePoolRouter router = new RuntimePoolRouter();
        List<Map<String, Object>> candidates = router.selectCandidates(
                "auto", "default", "acp", "gpt-5.4", 0, null, null,
                Collections.singletonList(entry), true, null, null);
        assertEquals(1, candidates.size());
        assertEquals("rt-codex-multi", candidates.get(0).get("id"));

        List<Map<String, Object>> nonMatch = router.selectCandidates(
                "auto", "default", "acp", "claude-opus-4-6", 0, null, null,
                Collections.singletonList(entry), true, null, null);
        assertTrue(nonMatch.isEmpty());

        ObjectNode updateParams = CliJson.newObject();
        ArrayNode nextModels = updateParams.putArray("models");
        nextModels.add("gpt-5.4");
        HarnessRuntimePoolRoutes.applyRuntimeUpdate(entry, updateParams, vault);
        assertEquals("gpt-5.4", entry.get("model"));
        assertEquals(Collections.singletonList("gpt-5.4"), entry.get("models"));

        // Discovered availableModels MUST NOT widen allowed Worker dispatch models!
        entry.put("availableModels", Arrays.asList("gpt-5.4", "unapproved-expensive-model"));
        assertTrue(HarnessRuntimePoolRoutes.matchesModel(entry, "gpt-5.4"));
        assertFalse(HarnessRuntimePoolRoutes.matchesModel(entry, "unapproved-expensive-model"));
        RuntimeDispatchGuard guard = new RuntimeDispatchGuard();
        RuntimeDispatchGuard.DispatchDecision allowed = guard.evaluateDispatch(
                RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                        .runtimeType("acp").targetModel("gpt-5.4").build(),
                Collections.singletonList(entry), router, null, null);
        assertTrue(allowed.isDispatched());
        RuntimeDispatchGuard.DispatchDecision blocked = guard.evaluateDispatch(
                RuntimeDispatchGuard.DispatchRequest.builder(RuntimeDispatchGuard.DispatchKind.WORKER)
                        .runtimeType("acp").targetModel("unapproved-expensive-model").build(),
                Collections.singletonList(entry), router, null, null);
        assertFalse(blocked.isDispatched());
    }

    @Test
    public void catalogIncludesPiAgyQwenAsAlwaysVisibleCoreSpecs() {
        List<AcpClientCatalog.PresetSpec> specs = AcpClientCatalog.defaultSpecs();
        Map<String, AcpClientCatalog.PresetSpec> byId = new LinkedHashMap<String, AcpClientCatalog.PresetSpec>();
        for (AcpClientCatalog.PresetSpec s : specs) {
            byId.put(s.id, s);
        }
        assertNotNull(byId.get("pi-acp"));
        assertTrue(byId.get("pi-acp").alwaysInclude);
        assertTrue(byId.get("agy-acp").alwaysInclude);
        assertTrue(byId.get("qwen-acp").alwaysInclude);
        assertEquals("pi", AcpClientCatalog.inferClientKind("pi", "acp", null, null, "Pi"));
    }
}
