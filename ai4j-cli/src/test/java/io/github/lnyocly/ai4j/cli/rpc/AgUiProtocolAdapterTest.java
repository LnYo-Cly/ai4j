package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies the optional additive AG-UI SSE Protocol Adapter ({@link AgUiProtocolAdapter}
 * and {@code POST /ag-ui/run}) including complete AG-UI event framing and daemon auth enforcement.
 */
public class AgUiProtocolAdapterTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        Path isolatedHome = tempFolder.newFolder("ai4j-agui-home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void translatesNativeTurnTextToolAndStateEventsIntoStandardAgUiFrames() {
        AgUiProtocolAdapter.Translator translator = new AgUiProtocolAdapter.Translator("thread-42", "run-99");
        List<AgUiProtocolAdapter.AgUiFrame> all = new ArrayList<AgUiProtocolAdapter.AgUiFrame>();

        Map<String, Object> turnStart = new LinkedHashMap<String, Object>();
        turnStart.put("turnId", "turn-1");
        turnStart.put("sessionId", "sess-1");
        turnStart.put("input", "Inspect build status");
        all.addAll(translator.translate("turn.started", turnStart));

        Map<String, Object> d1 = new LinkedHashMap<String, Object>();
        d1.put("turnId", "turn-1");
        d1.put("delta", "Checking ");
        all.addAll(translator.translate("assistant.delta", d1));

        Map<String, Object> d2 = new LinkedHashMap<String, Object>();
        d2.put("turnId", "turn-1");
        d2.put("delta", "workspace...");
        all.addAll(translator.translate("assistant.delta", d2));

        Map<String, Object> toolStart = new LinkedHashMap<String, Object>();
        toolStart.put("turnId", "turn-1");
        toolStart.put("callId", "call-read-1");
        toolStart.put("tool", "read_file");
        toolStart.put("arguments", "{\"path\":\"pom.xml\"}");
        all.addAll(translator.translate("tool.started", toolStart));

        Map<String, Object> toolFinish = new LinkedHashMap<String, Object>();
        toolFinish.put("turnId", "turn-1");
        toolFinish.put("callId", "call-read-1");
        toolFinish.put("tool", "read_file");
        toolFinish.put("summary", "Read pom.xml");
        all.addAll(translator.translate("tool.finished", toolFinish));

        Map<String, Object> d3 = new LinkedHashMap<String, Object>();
        d3.put("turnId", "turn-1");
        d3.put("delta", "All good.");
        all.addAll(translator.translate("assistant.delta", d3));

        Map<String, Object> completed = new LinkedHashMap<String, Object>();
        completed.put("turnId", "turn-1");
        completed.put("output", "All good.");
        all.addAll(translator.translate("turn.completed", completed));

        List<String> types = new ArrayList<String>();
        for (AgUiProtocolAdapter.AgUiFrame f : all) {
            types.add(f.getType());
            String chunk = f.toSseChunk();
            assertTrue(chunk.startsWith("event: " + f.getType() + "\ndata: "));
            assertTrue(chunk.endsWith("\n\n"));
        }

        assertEquals(Arrays.asList(
                "RUN_STARTED",
                "STATE_SNAPSHOT",
                "TEXT_MESSAGE_START",
                "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_END",
                "TOOL_CALL_START",
                "TOOL_CALL_ARGS",
                "TOOL_CALL_END",
                "TEXT_MESSAGE_START",
                "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_END",
                "RUN_FINISHED"
        ), types);
        assertTrue(translator.isTerminal());

        // Error translator emits RUN_ERROR cleanly
        AgUiProtocolAdapter.Translator errTranslator = new AgUiProtocolAdapter.Translator("t-err", "r-err");
        Map<String, Object> failMap = new LinkedHashMap<String, Object>();
        failMap.put("error", "Model timeout");
        failMap.put("code", "MODEL_TIMEOUT");
        List<AgUiProtocolAdapter.AgUiFrame> errFrames = errTranslator.translate("turn.failed", failMap);
        assertEquals(2, errFrames.size());
        assertEquals("RUN_STARTED", errFrames.get(0).getType());
        assertEquals("RUN_ERROR", errFrames.get(1).getType());
        assertEquals("Model timeout", errFrames.get(1).getPayload().get("message"));
        assertEquals("MODEL_TIMEOUT", errFrames.get(1).getPayload().get("code"));
        assertTrue(errTranslator.isTerminal());
    }

    @Test
    public void postAgUiRunEnforcesAuthenticationValidatesInputAndStreamsSse() throws Exception {
        Path ws = tempFolder.newFolder("ws-agui-http").toPath();
        Path daemonFile = tempFolder.newFolder("daemon-agui-home").toPath().resolve("daemon.json");
        String ownerToken = "agui-owner-token-1";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, ownerToken, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        daemon.start();
        try {
            String url = daemon.getUrl() + "/ag-ui/run";

            // 1. Unauthenticated request MUST fail closed with HTTP 401
            HttpRes unauth = post(url, null, "{\"input\":\"hello\"}");
            assertEquals(401, unauth.status);

            // 2. Missing prompt/messages MUST fail with HTTP 400
            HttpRes badReq = post(url, ownerToken, "{\"threadId\":\"thr-1\"}");
            assertEquals(400, badReq.status);

            // 3. Authenticated request with standard AG-UI messages array returns text/event-stream
            //    with RUN_STARTED + STATE_SNAPSHOT + terminal RUN_ERROR/RUN_FINISHED frame
            HttpRes sse = post(url, ownerToken,
                    "{\"threadId\":\"thr-agui-1\",\"runId\":\"run-agui-1\",\"timeoutMs\":1500,"
                            + "\"messages\":[{\"role\":\"user\",\"content\":\"Say hi\"}],\"state\":{\"panel\":\"ops\"}}");
            assertEquals(200, sse.status);
            assertNotNull(sse.contentType);
            assertTrue("Expected text/event-stream, got: " + sse.contentType,
                    sse.contentType.toLowerCase(java.util.Locale.ROOT).contains("text/event-stream"));
            assertTrue("SSE body must contain RUN_STARTED:\n" + sse.body,
                    sse.body.contains("event: RUN_STARTED") && sse.body.contains("\"threadId\":\"thr-agui-1\""));
            assertTrue("SSE body must contain STATE_SNAPSHOT:\n" + sse.body,
                    sse.body.contains("event: STATE_SNAPSHOT"));
            assertTrue("SSE body must reach terminal RUN_FINISHED or RUN_ERROR:\n" + sse.body,
                    sse.body.contains("event: RUN_FINISHED") || sse.body.contains("event: RUN_ERROR"));

            // Extract prompt input from messages array works for structured content parts too
            ObjectNode parsed = CliJson.parseObject(
                    "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"part 1\"},{\"type\":\"text\",\"text\":\"part 2\"}]}]}");
            assertEquals("part 1\npart 2", AgUiProtocolAdapter.extractPromptInput(parsed));
            assertFalse(AgUiProtocolAdapter.isAgUiRunPath("/event"));
            assertTrue(AgUiProtocolAdapter.isAgUiRunPath("/ag-ui/run"));
        } finally {
            daemon.close();
        }
    }

    private static HttpRes post(String url, String token, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        if (token != null) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        try (OutputStream out = conn.getOutputStream()) {
            out.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
        return new HttpRes(status, conn.getContentType(), body);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static final class HttpRes {
        final int status;
        final String contentType;
        final String body;

        HttpRes(int status, String contentType, String body) {
            this.status = status;
            this.contentType = contentType;
            this.body = body;
        }
    }
}
