package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class TuiA2uiBridgeTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void shouldStreamInlineA2uiAndArchiveOnNextTurn() throws Exception {
        final List<String> events = new CopyOnWriteArrayList<String>();
        TuiA2uiBridge bridge = new TuiA2uiBridge(tmp.getRoot().toPath(), new TuiA2uiBridge.HostHooks() {
            @Override
            public void emitEvent(String type, Map<String, Object> data) {
                events.add(type + ":" + data.get("surfaceId") + ":" + data.get("state"));
            }

            @Override
            public void emitToolPhaseUpdate(String callId, String phase, String message) {
            }
        });

        bridge.onTurnStarted("turn-1");
        String stream = "Summary below.\n<a2ui surface=\"card_1\" title=\"Metrics\">\n$/v = \"99%\"\nroot = Card(Text($/v, \"h2\"))\n</a2ui>\nDone.";
        StringBuilder prose = new StringBuilder();
        for (int i = 0; i < stream.length(); i += 7) {
            prose.append(bridge.filterAssistantDelta("turn-1", stream.substring(i, Math.min(stream.length(), i + 7))));
        }
        TuiA2uiBridge.TurnFinishResult finish = bridge.finishTurn("turn-1", stream, false);
        prose.append(finish.trailingProse);

        Assert.assertTrue(prose.toString().contains("Summary below."));
        Assert.assertFalse("Raw <a2ui> tag must not leak into prose", prose.toString().contains("<a2ui"));
        Assert.assertTrue("Open tag must emit a2ui.streaming before close", events.contains("a2ui.streaming:card_1:streaming"));
        Assert.assertTrue(events.contains("a2ui.surface:card_1:active"));
        Assert.assertTrue("a2ui.streaming must precede a2ui.surface",
                events.indexOf("a2ui.streaming:card_1:streaming") < events.indexOf("a2ui.surface:card_1:active"));
        Assert.assertEquals(A2uiSurfaceLifecycleState.ACTIVE, bridge.getDispatcher().getSurface("card_1").getState());

        // Starting a new turn archives the previous active inline surface (D3)
        bridge.onTurnStarted("turn-2");
        Assert.assertTrue(events.contains("a2ui.state:card_1:archived"));
        Assert.assertEquals(A2uiSurfaceLifecycleState.ARCHIVED, bridge.getDispatcher().getSurface("card_1").getState());
    }

    @Test
    public void shouldAssignDistinctSurfaceIdsAcrossBareTurnsAndPreserveStreamingFallbacks() throws Exception {
        final List<String> emittedDeltas = new CopyOnWriteArrayList<String>();
        final List<String> emittedSurfaces = new CopyOnWriteArrayList<String>();
        TuiA2uiBridge bridge = new TuiA2uiBridge(tmp.getRoot().toPath(), new TuiA2uiBridge.HostHooks() {
            @Override
            public void emitEvent(String type, Map<String, Object> data) {
                if ("assistant.delta".equals(type) && data.get("delta") != null) {
                    emittedDeltas.add(String.valueOf(data.get("delta")));
                } else if ("a2ui.surface".equals(type) && data.get("surfaceId") != null) {
                    emittedSurfaces.add(String.valueOf(data.get("surfaceId")));
                }
            }

            @Override
            public void emitToolPhaseUpdate(String callId, String phase, String message) {
            }
        });

        // Turn 1: bare <a2ui> without explicit surface attribute
        bridge.onTurnStarted("turn-1");
        bridge.filterAssistantDelta("turn-1", "T1\n<a2ui>\nroot = Card(Text(\"Turn One\"))\n</a2ui>");
        bridge.finishTurn("turn-1", "T1", false);
        Assert.assertEquals(1, emittedSurfaces.size());
        String s1 = emittedSurfaces.get(0);

        // Turn 2: bare <a2ui> must get a distinct surfaceId, keep Turn 1 ARCHIVED, and stay ACTIVE
        bridge.onTurnStarted("turn-2");
        bridge.filterAssistantDelta("turn-2", "T2\n<a2ui>\nroot = Card(Text(\"Turn Two\"))\n</a2ui>");
        bridge.finishTurn("turn-2", "T2", false);
        Assert.assertEquals(2, emittedSurfaces.size());
        String s2 = emittedSurfaces.get(1);
        Assert.assertNotEquals("Consecutive bare <a2ui> turns must not collide on surfaceId", s1, s2);
        Assert.assertEquals(A2uiSurfaceLifecycleState.ARCHIVED, bridge.getDispatcher().getSurface(s1).getState());
        Assert.assertEquals(A2uiSurfaceLifecycleState.ACTIVE, bridge.getDispatcher().getSurface(s2).getState());

        // Turn 2 live surface accepts actions (200); Turn 1 archived surface returns 409 with `error` field
        ObjectNode actT2 = CliJson.parseObjectOrNull("{\"surfaceId\":\"" + s2 + "\",\"name\":\"refresh\"}");
        Assert.assertEquals(200, A2uiDaemonHandler.handle("POST", "/a2ui/action", actT2, bridge).status);
        ObjectNode actT1 = CliJson.parseObjectOrNull("{\"surfaceId\":\"" + s1 + "\",\"name\":\"refresh\"}");
        A2uiDaemonHandler.Response staleResp = A2uiDaemonHandler.handle("POST", "/a2ui/action", actT1, bridge);
        Assert.assertEquals(409, staleResp.status);
        Assert.assertNotNull("409 response must populate `error` for client.ts propagation", staleResp.payload.get("error"));

        // Rewind/fork archives Turn 2 surface
        bridge.archiveActiveSurfaces("session_rewound");
        Assert.assertEquals(A2uiSurfaceLifecycleState.ARCHIVED, bridge.getDispatcher().getSurface(s2).getState());

        // Turn 3: leading prose + unclosed <a2ui> flushes fallback via assistant.delta and cleanFinalOutput
        emittedDeltas.clear();
        bridge.onTurnStarted("turn-3");
        String t3Raw = "Leading text.\n<a2ui>\nroot = Text(\"cut off\"";
        bridge.filterAssistantDelta("turn-3", t3Raw);
        TuiA2uiBridge.TurnFinishResult t3Finish = bridge.finishTurn("turn-3", t3Raw, false);
        Assert.assertFalse("Expected unclosed <a2ui> fallback in trailingProse", t3Finish.trailingProse.isEmpty());
        Assert.assertFalse("Expected assistant.delta emission for trailingProse", emittedDeltas.isEmpty());
        Assert.assertTrue(t3Finish.cleanFinalOutput.contains("Leading text."));
        Assert.assertTrue(t3Finish.cleanFinalOutput.contains("cut off"));

        // Turn 4: mixed invalid + valid <a2ui> keeps fallback Markdown while stripping compiled tag
        bridge.onTurnStarted("turn-4");
        String t4Raw = "Intro.\n<a2ui>root = BadWidget(\"nope\")</a2ui>\n<a2ui surface=\"good_4\">root = Text(\"Good\")</a2ui>";
        bridge.filterAssistantDelta("turn-4", t4Raw);
        TuiA2uiBridge.TurnFinishResult t4Finish = bridge.finishTurn("turn-4", t4Raw, false);
        Assert.assertTrue(t4Finish.cleanFinalOutput.contains("BadWidget"));
        Assert.assertFalse(t4Finish.cleanFinalOutput.contains("good_4"));
    }

    @Test
    public void shouldBlockOnAskUserFormSubmitCompactValuesAndExpireOnCancel() throws Exception {
        final List<String> events = new CopyOnWriteArrayList<String>();
        final TuiA2uiBridge bridge = new TuiA2uiBridge(tmp.getRoot().toPath(), new TuiA2uiBridge.HostHooks() {
            @Override
            public void emitEvent(String type, Map<String, Object> data) {
                events.add(type + ":" + data.get("surfaceId") + ":" + data.get("state"));
            }

            @Override
            public void emitToolPhaseUpdate(String callId, String phase, String message) {
            }
        });

        String argsJson = "{"
                + "\"surfaceId\":\"release_form\","
                + "\"question\":\"Configure release\","
                + "\"fields\":["
                + "  {\"name\":\"env\",\"label\":\"Env\",\"type\":\"select\",\"options\":[\"staging\",\"prod\"],\"defaultValue\":\"staging\",\"required\":true},"
                + "  {\"name\":\"canary\",\"label\":\"Canary\",\"type\":\"boolean\",\"defaultValue\":true}"
                + "]"
                + "}";
        final A2uiEnvelope env = A2uiHostTools.tryCompileSurface(CliJson.parseObjectOrNull(argsJson), "Configure release");
        Assert.assertNotNull(env);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<String> future = pool.submit(() -> bridge.askUserA2uiForm("call-1", "turn-1", env, "Configure release"));
            long deadline = System.currentTimeMillis() + 3000L;
            while (!events.contains("a2ui.surface:release_form:active") && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            Assert.assertTrue(events.contains("a2ui.surface:release_form:active"));

            ObjectNode submitBody = CliJson.parseObjectOrNull(
                    "{\"surfaceId\":\"release_form\",\"name\":\"submitForm\",\"dataModel\":{\"env\":\"prod\",\"canary\":false}}");
            A2uiDaemonHandler.Response resp = A2uiDaemonHandler.handle("POST", "/a2ui/action", submitBody, bridge);
            Assert.assertEquals(200, resp.status);
            Assert.assertEquals("submitted", resp.payload.get("state"));

            String toolOutput = future.get(3, TimeUnit.SECONDS);
            Assert.assertTrue(toolOutput.contains("\"prod\""));
            Assert.assertFalse("Compact tool answer must not include raw wire components", toolOutput.contains("createSurface"));

            // Second submission on already-submitted form is rejected with 409 (D3)
            A2uiDaemonHandler.Response dup = A2uiDaemonHandler.handle("POST", "/a2ui/action", submitBody, bridge);
            Assert.assertEquals(409, dup.status);

            // Second blocking form expires cleanly when session cancels (D3)
            String args2 = "{\"surfaceId\":\"cancel_form\",\"question\":\"Cancel me\",\"fields\":[{\"name\":\"x\",\"type\":\"text\"}]}";
            final A2uiEnvelope env2 = A2uiHostTools.tryCompileSurface(CliJson.parseObjectOrNull(args2), "Cancel me");
            Future<String> future2 = pool.submit(() -> bridge.askUserA2uiForm("call-2", "turn-1", env2, "Cancel me"));
            deadline = System.currentTimeMillis() + 3000L;
            while (!events.contains("a2ui.surface:cancel_form:active") && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            bridge.expirePendingBlockingSurfaces("Turn cancelled");
            String expiredOut = future2.get(3, TimeUnit.SECONDS);
            Assert.assertTrue(expiredOut.contains("\"expired\":true"));
            Assert.assertEquals(A2uiSurfaceLifecycleState.EXPIRED, bridge.getDispatcher().getSurface("cancel_form").getState());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void shouldEnforceIsolatedRpcAllowlistAndWorkspacePathBoundary() throws Exception {
        Path ws = tmp.getRoot().toPath();
        Files.write(ws.resolve("README.md"), "hello".getBytes(StandardCharsets.UTF_8));
        TuiA2uiBridge bridge = new TuiA2uiBridge(ws, null);

        // 1. Valid in-workspace path passes
        ObjectNode okReq = CliJson.parseObjectOrNull(
                "{\"callId\":\"c1\",\"name\":\"studio.validatePath\",\"args\":{\"path\":\"README.md\"}}");
        A2uiDaemonHandler.Response okResp = A2uiDaemonHandler.handle("POST", "/a2ui/rpc", okReq, bridge);
        Assert.assertEquals(200, okResp.status);
        @SuppressWarnings("unchecked")
        Map<String, Object> okResult = (Map<String, Object>) okResp.payload.get("result");
        Assert.assertEquals(Boolean.TRUE, okResult.get("valid"));
        Assert.assertEquals(Boolean.TRUE, okResult.get("exists"));

        // 2. Traversal path rejected inside workspace boundary
        ObjectNode escReq = CliJson.parseObjectOrNull(
                "{\"callId\":\"c2\",\"name\":\"studio.validatePath\",\"args\":{\"path\":\"../../etc/passwd\"}}");
        A2uiDaemonHandler.Response escResp = A2uiDaemonHandler.handle("POST", "/a2ui/rpc", escReq, bridge);
        Assert.assertEquals(200, escResp.status);
        @SuppressWarnings("unchecked")
        Map<String, Object> escResult = (Map<String, Object>) escResp.payload.get("result");
        Assert.assertEquals(Boolean.FALSE, escResult.get("valid"));

        // 3. Coding Agent tool 'bash' MUST be denied with HTTP 403 (D2 physical isolation)
        ObjectNode bashReq = CliJson.parseObjectOrNull(
                "{\"callId\":\"c3\",\"name\":\"bash\",\"args\":{\"command\":\"whoami\"}}");
        A2uiDaemonHandler.Response bashResp = A2uiDaemonHandler.handle("POST", "/a2ui/rpc", bashReq, bridge);
        Assert.assertEquals(403, bashResp.status);
        Assert.assertEquals("FUNCTION_NOT_ALLOWED", bashResp.payload.get("errorCode"));

        // 4. File search finds README.md
        ObjectNode searchReq = CliJson.parseObjectOrNull(
                "{\"callId\":\"c4\",\"name\":\"studio.searchFiles\",\"args\":{\"query\":\"readme\"}}");
        A2uiDaemonHandler.Response searchResp = A2uiDaemonHandler.handle("POST", "/a2ui/rpc", searchReq, bridge);
        Assert.assertEquals(200, searchResp.status);
        @SuppressWarnings("unchecked")
        Map<String, Object> searchResult = (Map<String, Object>) searchResp.payload.get("result");
        Assert.assertTrue(String.valueOf(searchResult.get("matches")).contains("README.md"));
    }

    @Test
    public void shouldProtectDaemonA2uiEndpointsBehindAuthToken() throws Exception {
        Path ws = tmp.getRoot().toPath();
        String token = "test-secret-token-a2ui";
        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE, true, false, false, null);
        daemon.start();
        try {
            int port = daemon.getPort();
            // Unauthenticated request MUST fail with 401 (D2)
            HttpURLConnection unauth = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/a2ui/surfaces").openConnection();
            unauth.setRequestMethod("GET");
            Assert.assertEquals(401, unauth.getResponseCode());
            unauth.disconnect();

            // Authenticated GET /a2ui/surfaces succeeds
            HttpURLConnection authGet = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/a2ui/surfaces").openConnection();
            authGet.setRequestMethod("GET");
            authGet.setRequestProperty("Authorization", "Bearer " + token);
            Assert.assertEquals(200, authGet.getResponseCode());
            String body = readStream(authGet.getInputStream());
            Assert.assertTrue(body.contains("\"version\":\"1.0\""));
            authGet.disconnect();

            // Authenticated POST /a2ui/rpc for bash returns 403
            HttpURLConnection authRpc = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/a2ui/rpc").openConnection();
            authRpc.setRequestMethod("POST");
            authRpc.setRequestProperty("Authorization", "Bearer " + token);
            authRpc.setRequestProperty("Content-Type", "application/json");
            authRpc.setDoOutput(true);
            byte[] payload = "{\"callId\":\"x1\",\"name\":\"bash\",\"args\":{}}".getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = authRpc.getOutputStream()) {
                os.write(payload);
            }
            Assert.assertEquals(403, authRpc.getResponseCode());
            authRpc.disconnect();
        } finally {
            daemon.close();
        }
    }

    @Test
    public void shouldInjectStaticA2uiPromptWhenEnabledAndRespectSettingsToggle() throws Exception {
        Path settingsFile = tmp.newFile("settings-a2ui.json").toPath();
        Files.deleteIfExists(settingsFile);
        RuntimeSettingsStore store = new RuntimeSettingsStore(settingsFile);

        // 1. Default ON in RuntimeSettingsStore and exposed in agent Settings schema
        Assert.assertTrue(store.getBoolean("agent", "a2uiEnabled", false));
        Map<String, Object> snap = store.getSnapshot(null, null);
        Assert.assertTrue(CliJson.toJson(snap).contains("\"key\":\"a2uiEnabled\""));

        // 2. Static prompt includes XML sections + Studio RPC rules + deterministic output
        final List<String> events = new ArrayList<String>();
        TuiA2uiBridge bridge = new TuiA2uiBridge(tmp.getRoot().toPath(), new TuiA2uiBridge.HostHooks() {
            @Override
            public void emitEvent(String type, Map<String, Object> data) {
                events.add(type + ":" + data.get("state"));
            }

            @Override
            public void emitToolPhaseUpdate(String callId, String phase, String message) {
            }
        });
        String prompt = bridge.buildStaticExpressPrompt();
        Assert.assertEquals("Studio static Express prompt must stay byte-identical (D1 KV-cache)",
                prompt, bridge.buildStaticExpressPrompt());
        Assert.assertTrue(prompt.contains("<a2ui_interface>"));
        Assert.assertTrue(prompt.contains("<studio_a2ui_rules>"));
        Assert.assertTrue(prompt.contains("proactively emit"));
        Assert.assertTrue(prompt.contains("studio.validatePath"));
        Assert.assertTrue(prompt.contains("studio.validateForm"));
        Assert.assertTrue(prompt.contains("studio.searchFiles"));
        Assert.assertTrue(prompt.contains("Chart(chartType, labels, series, title)"));
        Assert.assertTrue(prompt.contains("DiffView(filePath, patch, before, after)"));
        Assert.assertTrue(prompt.contains("visibleWhen"));

        // Every concrete <a2ui>...</a2ui> example embedded in TuiA2uiBridge.buildStaticExpressPrompt() MUST compile cleanly
        java.util.regex.Matcher exampleMatcher = java.util.regex.Pattern
                .compile("(?is)<a2ui\\b[^>]*>.*?</a2ui>")
                .matcher(prompt);
        int compiledExampleCount = 0;
        while (exampleMatcher.find()) {
            String block = exampleMatcher.group();
            if (block.contains("...</a2ui>")) {
                continue;
            }
            compiledExampleCount++;
            final List<io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations.A2uiErrorReport> errs =
                    new ArrayList<io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations.A2uiErrorReport>();
            final List<A2uiEnvelope> envs = new ArrayList<A2uiEnvelope>();
            io.github.lnyocly.ai4j.a2ui.express.A2uiExpressStreamCompiler exCompiler =
                    new io.github.lnyocly.ai4j.a2ui.express.A2uiExpressStreamCompiler(
                            bridge.getCatalogRegistry(),
                            new io.github.lnyocly.ai4j.a2ui.express.A2uiExpressStreamCompiler.Sink() {
                                @Override
                                public void onTextDelta(String text) {
                                }

                                @Override
                                public void onA2uiEnvelope(A2uiEnvelope envelope,
                                                           io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot snapshot) {
                                    envs.add(envelope);
                                }

                                @Override
                                public void onValidationError(
                                        io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations.A2uiErrorReport error) {
                                    errs.add(error);
                                }

                                @Override
                                public void onFallbackText(String markdownFallback) {
                                    Assert.fail("Prompt example fell back: " + markdownFallback);
                                }
                            });
            exCompiler.feed(block);
            exCompiler.finish();
            Assert.assertTrue("Prompt example errors: " + errs, errs.isEmpty());
            Assert.assertEquals(1, envs.size());
        }
        Assert.assertTrue("Expected at least 2 compiled <a2ui> examples in Studio prompt", compiledExampleCount >= 2);

        A2uiDaemonHandler.Response promptOn = A2uiDaemonHandler.handle("GET", "/a2ui/prompt", null, bridge);
        Assert.assertEquals(200, promptOn.status);
        Assert.assertEquals(Boolean.TRUE, promptOn.payload.get("enabled"));
        Assert.assertEquals(prompt, promptOn.payload.get("prompt"));

        // 3. RpcAgentFactory injects A2UI prompt into instructions when enabled and omits when disabled
        final List<String> seenInstructions = new ArrayList<String>();
        io.github.lnyocly.ai4j.agent.model.AgentModelClient stubDelegate =
                new io.github.lnyocly.ai4j.agent.model.AgentModelClient() {
                    @Override
                    public io.github.lnyocly.ai4j.agent.model.AgentModelResult create(
                            io.github.lnyocly.ai4j.agent.model.AgentPrompt p) {
                        seenInstructions.add(p.getInstructions());
                        return io.github.lnyocly.ai4j.agent.model.AgentModelResult.builder().outputText("ok").build();
                    }

                    @Override
                    public io.github.lnyocly.ai4j.agent.model.AgentModelResult createStream(
                            io.github.lnyocly.ai4j.agent.model.AgentPrompt p,
                            io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener listener) {
                        return create(p);
                    }
                };
        RpcAgentFactory.ResilientReasoningModelClient modelClient =
                new RpcAgentFactory.ResilientReasoningModelClient(
                        stubDelegate,
                        io.github.lnyocly.ai4j.cli.CliProtocol.CHAT,
                        null,
                        1,
                        0L);
        modelClient.setA2uiPromptSupplier(() -> bridge.isEnabled() ? bridge.buildStaticExpressPrompt() : null);

        io.github.lnyocly.ai4j.agent.model.AgentPrompt basePrompt =
                io.github.lnyocly.ai4j.agent.model.AgentPrompt.builder()
                        .instructions("Base coding agent instructions")
                        .build();
        modelClient.create(basePrompt);
        Assert.assertTrue(seenInstructions.get(0).contains("<a2ui_interface>"));
        Assert.assertTrue(seenInstructions.get(0).contains("<studio_a2ui_rules>"));

        // 4. Emit an active surface, then toggle Settings OFF -> archives surface, bypasses compilation, 0 prompt tokens
        bridge.onTurnStarted("turn-on");
        bridge.filterAssistantDelta("turn-on",
                "Hi\n<a2ui title=\"Live\">\nroot = Card(Text(\"Hello\", \"body\"))\n</a2ui>\n");
        bridge.finishTurn("turn-on", "Hi", false);

        store.updateSection("agent", Collections.<String, Object>singletonMap("a2uiEnabled", Boolean.FALSE));
        Assert.assertFalse(store.getBoolean("agent", "a2uiEnabled", true));
        // Reload from disk to verify persistence
        RuntimeSettingsStore reloaded = new RuntimeSettingsStore(settingsFile);
        Assert.assertFalse(reloaded.getBoolean("agent", "a2uiEnabled", true));

        bridge.setEnabled(false);
        Assert.assertTrue("Disabling A2UI must archive active inline surfaces", events.contains("a2ui.state:archived"));

        A2uiDaemonHandler.Response promptOff = A2uiDaemonHandler.handle("GET", "/a2ui/prompt", null, bridge);
        Assert.assertEquals(Boolean.FALSE, promptOff.payload.get("enabled"));
        Assert.assertEquals("", promptOff.payload.get("prompt"));

        modelClient.create(basePrompt);
        Assert.assertFalse("Disabled A2UI must inject zero A2UI prompt tokens",
                seenInstructions.get(1).contains("<a2ui_interface>"));

        // Raw <a2ui> text passes straight through untouched when disabled
        String raw = "Raw <a2ui title=\"Skip\">\nroot = Card(Text(\"NoCompile\", \"body\"))\n</a2ui>";
        bridge.onTurnStarted("turn-off");
        Assert.assertEquals(raw, bridge.filterAssistantDelta("turn-off", raw));
        TuiA2uiBridge.TurnFinishResult offFinish = bridge.finishTurn("turn-off", raw, false);
        Assert.assertEquals(raw, offFinish.cleanFinalOutput);
        Assert.assertTrue(offFinish.surfaceIds.isEmpty());
    }

    @Test
    public void shouldEmitStreamingAnchorAbortEventOnInvalidOrUnclosedInlineA2ui() {
        final List<String> events = new CopyOnWriteArrayList<String>();
        TuiA2uiBridge bridge = new TuiA2uiBridge(tmp.getRoot().toPath(), new TuiA2uiBridge.HostHooks() {
            @Override
            public void emitEvent(String type, Map<String, Object> data) {
                events.add(type + ":" + data.get("surfaceId") + ":" + data.get("state"));
            }

            @Override
            public void emitToolPhaseUpdate(String callId, String phase, String message) {
            }
        });

        bridge.onTurnStarted("turn-err");
        bridge.filterAssistantDelta("turn-err", "Start <a2ui surface=\"bad_1\" title=\"Bad\">");
        Assert.assertTrue(events.contains("a2ui.streaming:bad_1:streaming"));
        bridge.filterAssistantDelta("turn-err", "root = UnknownWidget(\"x\")</a2ui>");
        Assert.assertTrue(events.contains("a2ui.streaming:bad_1:aborted"));

        bridge.filterAssistantDelta("turn-err", "<a2ui surface=\"cut_2\">root = Text(\"cut\"");
        Assert.assertTrue(events.contains("a2ui.streaming:cut_2:streaming"));
        bridge.finishTurn("turn-err", "Start", false);
        Assert.assertTrue(events.contains("a2ui.streaming:cut_2:aborted"));
    }

    private static String readStream(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
