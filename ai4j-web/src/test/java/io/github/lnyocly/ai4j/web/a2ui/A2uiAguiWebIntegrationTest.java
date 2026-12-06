package io.github.lnyocly.ai4j.web.a2ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionHandler;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiSessionDispatcher;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.web.codec.AguiSseCodec;
import io.github.lnyocly.ai4j.web.sse.AiSseEvent;
import io.github.lnyocly.ai4j.web.sse.AiSseSink;
import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class A2uiAguiWebIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    public void shouldStreamExpressBlockOverAguiActivitySnapshotAndHandleRpc() throws Exception {
        RecordingSink sink = new RecordingSink();
        AguiSseCodec codec = new AguiSseCodec(MAPPER, true);

        A2uiFunctionRegistry fnRegistry = new A2uiFunctionRegistry();
        fnRegistry.register(
                A2uiVersion.STUDIO_CATALOG_ID,
                "studio.validatePath",
                new A2uiFunctionHandler() {
                    @Override
                    public ExecutionResult execute(InvocationContext ctx) {
                        Object p = ctx.getArgs().get("path");
                        Map<String, Object> res = Collections.<String, Object>singletonMap("exists", "README.md".equals(p));
                        A2uiOperations.UpdateDataModelOp patch = new A2uiOperations.UpdateDataModelOp(
                                ctx.getSurfaceId(), "/status", "verified");
                        return ExecutionResult.of(res, Collections.singletonList(patch));
                    }
                },
                A2uiFunctionRegistry.CALLER_RENDERER
        );

        A2uiInboundHandler inbound = new A2uiInboundHandler(fnRegistry);
        A2uiSessionDispatcher session = inbound.getOrCreateSession("sess-1");
        A2uiAguiStreamBridge bridge = new A2uiAguiStreamBridge(
                sink, codec, A2uiCatalogRegistry.withStudioDefaults(), session);

        bridge.onDelta("Before ");
        bridge.onDelta("<a2ui surface=\"s1\" title=\"Check\">root = Card(Text(\"Hi\", \"h3\"))</a2ui>");
        bridge.onDelta(" After");
        bridge.finish();

        boolean sawActivitySnapshot = false;
        boolean sawActivityDelta = false;
        String snapshotMessageId = null;
        for (AiSseEvent ev : sink.events) {
            JsonNode json = MAPPER.readTree(ev.getData());
            if ("ACTIVITY_SNAPSHOT".equals(json.path("type").asText())) {
                sawActivitySnapshot = true;
                snapshotMessageId = json.path("messageId").asText();
                Assert.assertEquals("a2ui-surface", json.path("activityType").asText());
                Assert.assertTrue(json.path("replace").asBoolean());
                Assert.assertEquals("streaming", json.path("content").path("status").asText());
                Assert.assertEquals("1.0", json.path("content").path("a2ui_operations").get(0).path("version").asText());
                Assert.assertEquals("s1", json.path("content").path("a2ui_operations").get(0)
                        .path("createSurface").path("surfaceId").asText());
            } else if ("ACTIVITY_DELTA".equals(json.path("type").asText())) {
                sawActivityDelta = true;
                Assert.assertEquals(snapshotMessageId, json.path("messageId").asText());
                Assert.assertEquals("a2ui-surface", json.path("activityType").asText());
                Assert.assertEquals("/status", json.path("patch").get(0).path("path").asText());
                Assert.assertEquals("active", json.path("patch").get(0).path("value").asText());
                Assert.assertEquals("/a2ui_operations", json.path("patch").get(1).path("path").asText());
                Assert.assertEquals("s1", json.path("patch").get(1).path("value").get(0)
                        .path("createSurface").path("surfaceId").asText());
            }
        }
        Assert.assertTrue("Expected ACTIVITY_SNAPSHOT for a2ui-surface", sawActivitySnapshot);
        Assert.assertTrue("Expected ACTIVITY_DELTA completing streaming anchor", sawActivityDelta);
        Assert.assertTrue(bridge.getCompactHistoryText().contains("[A2UI surface=s1"));

        // Invoke allowlisted callAgentFunction over inbound handler
        A2uiOperations.CallAgentFunctionOp rpcOp = new A2uiOperations.CallAgentFunctionOp();
        rpcOp.setCallId("rpc-1");
        rpcOp.setSurfaceId("s1");
        rpcOp.setCatalogId(A2uiVersion.STUDIO_CATALOG_ID);
        rpcOp.setName("studio.validatePath");
        rpcOp.setArgs(Collections.<String, Object>singletonMap("path", "README.md"));

        A2uiInboundHandler.InboundResponse ok = inbound.handleJson(
                "sess-1", A2uiFunctionRegistry.CALLER_RENDERER, A2uiJson.toJson(A2uiEnvelope.callAgentFunction(rpcOp)));
        Assert.assertEquals(200, ok.getHttpStatus());
        Assert.assertTrue(ok.isAccepted());
        Assert.assertTrue(ok.getEnvelope().getAgentFunctionResponse().isOk());

        // Unregistered function denied with HTTP 403
        rpcOp.setName("bash");
        A2uiInboundHandler.InboundResponse denied = inbound.handleJson(
                "sess-1", A2uiFunctionRegistry.CALLER_RENDERER, A2uiJson.toJson(A2uiEnvelope.callAgentFunction(rpcOp)));
        Assert.assertEquals(403, denied.getHttpStatus());
        Assert.assertFalse(denied.isAccepted());
    }

    @Test
    public void shouldBuildRagDisambiguationAndCitationA2uiSurfaces() throws Exception {
        RecordingSink sink = new RecordingSink();
        AguiSseCodec codec = new AguiSseCodec(MAPPER, true);

        RagA2uiSurfaceBuilder.emitDisambiguation(
                sink, codec, "msg-disambig", "rag-d1", "ai4j", Arrays.asList("ai4j-web", "ai4j-a2a"), null);

        RagResult ragResult = RagResult.builder()
                .query("How does AG-UI work?")
                .citations(Collections.singletonList(RagCitation.builder()
                        .citationId("S1")
                        .sourceName("ag-ui.md")
                        .pageNumber(3)
                        .snippet("AG-UI carries ACTIVITY_SNAPSHOT events.")
                        .build()))
                .build();
        RagA2uiSurfaceBuilder.emitCitations(sink, codec, "msg-cite-studio", "rag-c1", ragResult, true);
        RagA2uiSurfaceBuilder.emitCitations(sink, codec, "msg-cite-basic", "rag-c2", ragResult, false);

        Assert.assertEquals(3, sink.events.size());
        JsonNode disambig = MAPPER.readTree(sink.events.get(0).getData());
        Assert.assertEquals("ACTIVITY_SNAPSHOT", disambig.path("type").asText());
        Assert.assertEquals("rag-d1", disambig.path("content").path("a2ui_operations").get(0)
                .path("createSurface").path("surfaceId").asText());

        String studioJson = sink.events.get(1).getData();
        Assert.assertTrue(studioJson.contains("RagCitationCard"));
        Assert.assertTrue(studioJson.contains(A2uiVersion.STUDIO_CATALOG_ID));

        String basicJson = sink.events.get(2).getData();
        Assert.assertFalse(basicJson.contains("RagCitationCard"));
        Assert.assertTrue(basicJson.contains("ag-ui.md (p.3)"));
    }

    @Test
    public void shouldEmitStreamingAnchorBeforeCloseAndAbortDeltaOnMalformedOrUnclosedBlock() throws Exception {
        RecordingSink sink = new RecordingSink();
        AguiSseCodec codec = new AguiSseCodec(MAPPER, true);
        A2uiAguiStreamBridge bridge = new A2uiAguiStreamBridge(
                sink, codec, A2uiCatalogRegistry.withStudioDefaults(), null);

        // 1) Open tag immediately emits ACTIVITY_SNAPSHOT(status=streaming) BEFORE </a2ui>
        bridge.onDelta("Intro <a2ui surface=\"bad_s1\" title=\"Broken\">");
        boolean sawOpenStreaming = false;
        String badMsgId = null;
        for (AiSseEvent ev : sink.events) {
            JsonNode json = MAPPER.readTree(ev.getData());
            if ("ACTIVITY_SNAPSHOT".equals(json.path("type").asText())) {
                sawOpenStreaming = true;
                badMsgId = json.path("messageId").asText();
                Assert.assertEquals("streaming", json.path("content").path("status").asText());
                Assert.assertEquals("Broken", json.path("content").path("title").asText());
            }
        }
        Assert.assertTrue("Open tag must emit ACTIVITY_SNAPSHOT(streaming) immediately", sawOpenStreaming);

        // 2) Invalid body emits ACTIVITY_DELTA(status=aborted) followed by fallback TEXT_MESSAGE_CONTENT
        bridge.onDelta("root = UnknownWidget(\"x\")</a2ui>");
        boolean sawBadAbort = false;
        boolean sawFallbackText = false;
        for (AiSseEvent ev : sink.events) {
            JsonNode json = MAPPER.readTree(ev.getData());
            if ("ACTIVITY_DELTA".equals(json.path("type").asText())
                    && badMsgId.equals(json.path("messageId").asText())) {
                sawBadAbort = true;
                Assert.assertEquals("aborted", json.path("patch").get(0).path("value").asText());
            } else if ("TEXT_MESSAGE_CONTENT".equals(json.path("type").asText())
                    && json.path("delta").asText().contains("UnknownWidget")) {
                sawFallbackText = true;
            }
        }
        Assert.assertTrue("Invalid A2UI must abort streaming anchor via ACTIVITY_DELTA", sawBadAbort);
        Assert.assertTrue("Invalid A2UI must emit fallback text", sawFallbackText);

        // 3) Unclosed block aborts on finish()
        int beforeUnclosed = sink.events.size();
        bridge.onDelta("<a2ui surface=\"cut_s2\">root = Text(\"cut\"");
        bridge.finish();
        boolean sawCutStart = false;
        boolean sawCutAbort = false;
        for (int i = beforeUnclosed; i < sink.events.size(); i++) {
            JsonNode json = MAPPER.readTree(sink.events.get(i).getData());
            if ("ACTIVITY_SNAPSHOT".equals(json.path("type").asText())) {
                sawCutStart = "streaming".equals(json.path("content").path("status").asText());
            } else if ("ACTIVITY_DELTA".equals(json.path("type").asText())) {
                sawCutAbort = "aborted".equals(json.path("patch").get(0).path("value").asText());
            }
        }
        Assert.assertTrue(sawCutStart);
        Assert.assertTrue(sawCutAbort);
    }

    private static final class RecordingSink implements AiSseSink {
        private final List<AiSseEvent> events = new ArrayList<AiSseEvent>();
        private boolean closed;

        @Override
        public void send(AiSseEvent event) throws IOException {
            events.add(event);
        }

        @Override
        public void sendComment(String comment) throws IOException {
        }

        @Override
        public void complete() {
            closed = true;
        }

        @Override
        public void completeWithError(Throwable error) {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }

        @Override
        public void onCancel(Runnable callback) {
        }
    }
}
