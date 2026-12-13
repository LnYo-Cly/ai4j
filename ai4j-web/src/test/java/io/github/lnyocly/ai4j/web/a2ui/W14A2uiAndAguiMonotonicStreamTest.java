package io.github.lnyocly.ai4j.web.a2ui;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiSessionDispatcher;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.web.agent.AguiAgentStreamListener;
import io.github.lnyocly.ai4j.web.codec.AguiSseCodec;
import io.github.lnyocly.ai4j.web.sse.AiSseEvent;
import io.github.lnyocly.ai4j.web.sse.AiSseSink;
import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class W14A2uiAndAguiMonotonicStreamTest {

    @Test
    public void a2uiStreamBridgeEnforcesMonotonicSeqAndDropsStaleSurfaceVersions() throws Exception {
        RecordingSink sink = new RecordingSink();
        A2uiSessionDispatcher dispatcher = new A2uiSessionDispatcher(new A2uiFunctionRegistry());
        A2uiAguiStreamBridge bridge = new A2uiAguiStreamBridge(
                sink, new AguiSseCodec(), A2uiCatalogRegistry.withStudioDefaults(), dispatcher);

        A2uiOperations.CreateSurfaceOp op = new A2uiOperations.CreateSurfaceOp("s_mono", A2uiVersion.BASIC_CATALOG_ID);
        op.setComponents(Collections.singletonList(new A2uiComponent("root", "Text")));
        A2uiEnvelope env = A2uiEnvelope.createSurface(op);

        Assert.assertTrue(bridge.emitSurfaceIfNewer("m1", env, 2L));
        Assert.assertFalse("Stale version 1 must be ignored", bridge.emitSurfaceIfNewer("m2", env, 1L));
        Assert.assertFalse("Duplicate version 2 must be ignored", bridge.emitSurfaceIfNewer("m3", env, 2L));
        Assert.assertTrue("Newer version 3 must be emitted", bridge.emitSurfaceIfNewer("m4", env, 3L));

        Assert.assertEquals(2, sink.events.size());
        Assert.assertEquals(2L, bridge.getLastEmittedSeq());
        Assert.assertEquals("1", sink.events.get(0).getId());
        Assert.assertEquals("2", sink.events.get(1).getId());
    }

    @Test
    public void a2uiStreamBridgeHandlesNullDispatcherConsecutiveVersionsDeleteRecreateAndClosedSink() throws Exception {
        RecordingSink sink = new RecordingSink();
        A2uiAguiStreamBridge bridge = new A2uiAguiStreamBridge(
                sink, new AguiSseCodec(), A2uiCatalogRegistry.withStudioDefaults(), null);

        A2uiOperations.CreateSurfaceOp createOp = new A2uiOperations.CreateSurfaceOp("s_null_disp", A2uiVersion.BASIC_CATALOG_ID);
        createOp.setComponents(Collections.singletonList(new A2uiComponent("root", "Text")));
        A2uiEnvelope createEnv = A2uiEnvelope.createSurface(createOp);
        A2uiEnvelope updateEnv = A2uiEnvelope.updateDataModel("s_null_disp", "/status", "v2");
        A2uiEnvelope deleteEnv = A2uiEnvelope.deleteSurface("s_null_disp");

        // Consecutive versions 1 -> 2 -> 3 must ALL emit when sessionDispatcher == null (no double-bump!)
        Assert.assertTrue(bridge.emitSurfaceIfNewer("m1", createEnv, 1L));
        Assert.assertEquals(1L, bridge.getSurfaceVersion("s_null_disp"));
        Assert.assertTrue(bridge.emitSurfaceIfNewer("m2", updateEnv, 2L));
        Assert.assertEquals(2L, bridge.getSurfaceVersion("s_null_disp"));
        Assert.assertTrue(bridge.emitSurfaceIfNewer("m3", updateEnv, 3L));
        Assert.assertEquals(3L, bridge.getSurfaceVersion("s_null_disp"));
        Assert.assertFalse("Stale version 2 after 3 must be dropped", bridge.emitSurfaceIfNewer("m3-stale", updateEnv, 2L));

        // deleteSurface followed by re-creation at version 1 must succeed cleanly
        Assert.assertTrue(bridge.emitSurfaceIfNewer("m4-del", deleteEnv, 4L));
        Assert.assertEquals(0L, bridge.getSurfaceVersion("s_null_disp"));
        Assert.assertTrue(bridge.emitSurfaceIfNewer("m5-recreate", createEnv, 1L));
        Assert.assertEquals(1L, bridge.getSurfaceVersion("s_null_disp"));

        // Closed sink must NOT mutate surfaceVersions
        sink.complete();
        Assert.assertFalse(bridge.emitSurfaceIfNewer("m6-closed", updateEnv, 2L));
        Assert.assertEquals("Closed sink must not advance version", 1L, bridge.getSurfaceVersion("s_null_disp"));
        Assert.assertEquals(5, sink.events.size());
    }

    @Test
    public void aguiAgentStreamListenerStampsMonotonicIdsAndGuardsEntityVersions() {
        RecordingSink sink = new RecordingSink();
        AguiAgentStreamListener listener = new AguiAgentStreamListener(sink, "thread-w14", "run-w14");

        listener.startRun("Check monotonic sequence");
        listener.onEvent(AgentEvent.builder().type(AgentEventType.MODEL_RESPONSE).step(Integer.valueOf(1)).message("Hello").build());
        listener.onEvent(AgentEvent.builder().type(AgentEventType.FINAL_OUTPUT).step(Integer.valueOf(1)).message("Hello").build());

        Assert.assertTrue(sink.events.size() >= 4);
        long prev = 0L;
        for (AiSseEvent ev : sink.events) {
            Assert.assertNotNull("Every emitted SSE frame must carry a monotonic id", ev.getId());
            long seq = Long.parseLong(ev.getId());
            Assert.assertTrue("SSE id must strictly increase: " + prev + " -> " + seq, seq > prev);
            prev = seq;
        }
        Assert.assertEquals(prev, listener.getLastEmittedSeq());

        Assert.assertTrue(listener.acceptEntityVersion("task:t1", 3L));
        Assert.assertFalse("Older entity version must be rejected", listener.acceptEntityVersion("task:t1", 2L));
        Assert.assertTrue("Equal or higher entity version allowed without regression", listener.acceptEntityVersion("task:t1", 4L));
    }

    @Test
    public void inboundHandlerMapsVersionConflictTo409AndReplaysIdempotentActions() {
        A2uiInboundHandler inbound = new A2uiInboundHandler(new A2uiFunctionRegistry());
        final AtomicInteger handlerCalls = new AtomicInteger(0);
        A2uiSessionDispatcher session = inbound.getOrCreateSession("sess-w14");
        session.onAction(new A2uiSessionDispatcher.ActionHandler() {
            @Override
            public A2uiSessionDispatcher.DispatchOutcome onAction(A2uiOperations.A2uiActionEvent action,
                                                                  io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot snapshot) {
                handlerCalls.incrementAndGet();
                return A2uiSessionDispatcher.DispatchOutcome.accepted(
                        action.getSurfaceId(), snapshot.getState(), Long.valueOf(snapshot.getVersion()));
            }
        });

        A2uiOperations.CreateSurfaceOp create = new A2uiOperations.CreateSurfaceOp("s_inb", A2uiVersion.BASIC_CATALOG_ID);
        session.trackOutbound(A2uiEnvelope.createSurface(create));

        A2uiOperations.A2uiActionEvent stale = new A2uiOperations.A2uiActionEvent();
        stale.setSurfaceId("s_inb");
        stale.setName("approve");
        stale.setIdempotencyKey("k-stale");
        stale.setExpectedVersion(Long.valueOf(5L));

        A2uiInboundHandler.InboundResponse conflict = inbound.handleJson(
                "sess-w14", A2uiFunctionRegistry.CALLER_RENDERER, A2uiJson.toJson(A2uiEnvelope.action(stale)));
        Assert.assertEquals(409, conflict.getHttpStatus());
        Assert.assertEquals(A2uiSessionDispatcher.ERROR_VERSION_CONFLICT, conflict.getErrorCode());
        Assert.assertEquals(Long.valueOf(1L), conflict.getCurrentVersion());
        Assert.assertFalse(conflict.isAutoApproved());
        Assert.assertEquals(0, handlerCalls.get());

        A2uiOperations.A2uiActionEvent valid = new A2uiOperations.A2uiActionEvent();
        valid.setSurfaceId("s_inb");
        valid.setName("approve");
        valid.setIdempotencyKey("k-ok-1");
        valid.setExpectedVersion(Long.valueOf(1L));
        String validJson = A2uiJson.toJson(A2uiEnvelope.action(valid));

        A2uiInboundHandler.InboundResponse first = inbound.handleJson("sess-w14", A2uiFunctionRegistry.CALLER_RENDERER, validJson);
        Assert.assertEquals(200, first.getHttpStatus());
        Assert.assertTrue(first.isAccepted());
        Assert.assertFalse(first.isIdempotentReplay());
        Assert.assertFalse(first.isAutoApproved());

        A2uiInboundHandler.InboundResponse dup = inbound.handleJson("sess-w14", A2uiFunctionRegistry.CALLER_RENDERER, validJson);
        Assert.assertEquals(200, dup.getHttpStatus());
        Assert.assertTrue(dup.isAccepted());
        Assert.assertTrue(dup.isIdempotentReplay());
        Assert.assertFalse(dup.isAutoApproved());
        Assert.assertEquals("Duplicate action must execute strictly once", 1, handlerCalls.get());
    }

    private static final class RecordingSink implements AiSseSink {
        private final List<AiSseEvent> events = new ArrayList<AiSseEvent>();
        private boolean closed;

        @Override
        public void send(AiSseEvent event) throws IOException {
            events.add(event);
        }

        @Override
        public void sendComment(String comment) {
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
