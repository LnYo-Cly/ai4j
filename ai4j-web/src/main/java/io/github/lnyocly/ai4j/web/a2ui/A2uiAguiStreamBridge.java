package io.github.lnyocly.ai4j.web.a2ui;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.express.A2uiExpressStreamCompiler;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiSessionDispatcher;
import io.github.lnyocly.ai4j.web.codec.AguiSseCodec;
import io.github.lnyocly.ai4j.web.sse.AiSseEvent;
import io.github.lnyocly.ai4j.web.sse.AiSseSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Streaming bridge feeding incremental model output through {@link A2uiExpressStreamCompiler}
 * into an AG-UI {@link AiSseSink}.
 *
 * <p>Plain text streams via {@code TEXT_MESSAGE_*}; {@code <a2ui>...</a2ui>} Express blocks
 * compile into validated A2UI v1.0 operations emitted as {@code ACTIVITY_SNAPSHOT}
 * ({@code activityType: "a2ui-surface"}) frames while preserving D1 compact history text and
 * strictly monotonic SSE sequence IDs / per-surface entity versions.</p>
 */
public class A2uiAguiStreamBridge {

    private static final Logger log = LoggerFactory.getLogger(A2uiAguiStreamBridge.class);

    private final AiSseSink sink;
    private final AguiSseCodec codec;
    private final A2uiSessionDispatcher sessionDispatcher;
    private final A2uiExpressStreamCompiler compiler;

    private int messageSeq;
    private int surfaceMsgSeq;
    private long streamSeq;
    private final Map<String, Long> surfaceVersions = new LinkedHashMap<String, Long>();
    private String activeMessageId;
    private String pendingSurfaceMessageId;
    private IOException ioFailure;

    public A2uiAguiStreamBridge(AiSseSink sink,
                                AguiSseCodec codec,
                                A2uiCatalogRegistry catalogRegistry,
                                A2uiSessionDispatcher sessionDispatcher) {
        this(sink, codec, catalogRegistry, A2uiMacroRegistry.withDefaults(),
                A2uiVersion.BASIC_CATALOG_ID, null, sessionDispatcher);
    }

    public A2uiAguiStreamBridge(AiSseSink sink,
                                AguiSseCodec codec,
                                A2uiCatalogRegistry catalogRegistry,
                                A2uiMacroRegistry macroRegistry,
                                String defaultCatalogId,
                                Set<String> negotiatedCatalogIds,
                                A2uiSessionDispatcher sessionDispatcher) {
        if (sink == null) {
            throw new IllegalArgumentException("sink must not be null");
        }
        this.sink = sink;
        this.codec = codec == null ? new AguiSseCodec() : codec;
        this.sessionDispatcher = sessionDispatcher;
        this.compiler = new A2uiExpressStreamCompiler(
                catalogRegistry,
                macroRegistry,
                defaultCatalogId,
                negotiatedCatalogIds,
                new A2uiExpressStreamCompiler.Sink() {
                    @Override
                    public void onTextDelta(String text) {
                        sendTextDelta(text);
                    }

                    @Override
                    public void onA2uiStreamingStart(String surfaceId, String title) {
                        closeActiveTextIfOpen();
                        String msgId = "a2ui-msg-" + (++surfaceMsgSeq);
                        pendingSurfaceMessageId = msgId;
                        sendA2uiStreamingStart(msgId, surfaceId, title);
                    }

                    @Override
                    public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                        closeActiveTextIfOpen();
                        String msgId = pendingSurfaceMessageId;
                        pendingSurfaceMessageId = null;
                        if (msgId != null) {
                            sendA2uiStreamingComplete(msgId, Collections.singletonList(envelope));
                        } else {
                            sendA2uiOperations("a2ui-msg-" + (++surfaceMsgSeq), Collections.singletonList(envelope));
                        }
                    }

                    @Override
                    public void onA2uiStreamingAbort(String surfaceId, String reason) {
                        String msgId = pendingSurfaceMessageId;
                        pendingSurfaceMessageId = null;
                        if (msgId != null) {
                            sendA2uiStreamingAbort(msgId, reason);
                        }
                    }

                    @Override
                    public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                        log.debug("A2UI Express validation error on surface {}: {} - {}",
                                error.getSurfaceId(), error.getCode(), error.getMessage());
                    }

                    @Override
                    public void onFallbackText(String markdownFallback) {
                        sendTextDelta(markdownFallback);
                    }
                });
    }

    public void onDelta(String textDelta) throws IOException {
        if (ioFailure != null) {
            throw ioFailure;
        }
        compiler.feed(textDelta);
        if (ioFailure != null) {
            throw ioFailure;
        }
    }

    public void emitSurface(A2uiEnvelope envelope) throws IOException {
        if (envelope == null) {
            return;
        }
        emitSurfaces("a2ui-msg-" + (++surfaceMsgSeq), Collections.singletonList(envelope));
    }

    /**
     * Emits a surface envelope only when {@code entityVersion} strictly advances the last emitted
     * version for that surface, preventing stale or out-of-order regressions.
     */
    public boolean emitSurfaceIfNewer(String messageId, A2uiEnvelope envelope, long entityVersion) throws IOException {
        if (ioFailure != null) {
            throw ioFailure;
        }
        if (envelope == null || sink.isClosed()) {
            return false;
        }
        String surfaceId = envelope.resolvedSurfaceId();
        if (surfaceId != null && !surfaceId.trim().isEmpty()) {
            Long prev = surfaceVersions.get(surfaceId);
            if (prev != null && entityVersion <= prev.longValue()) {
                return false;
            }
        }
        String resolvedMsgId = (messageId == null || messageId.trim().isEmpty())
                ? ("a2ui-msg-" + (++surfaceMsgSeq))
                : messageId.trim();
        closeActiveTextIfOpen();
        if (ioFailure != null) {
            throw ioFailure;
        }
        if (sink.isClosed()) {
            return false;
        }
        sendA2uiOperations(resolvedMsgId, Collections.singletonList(envelope), Long.valueOf(entityVersion));
        if (ioFailure != null) {
            throw ioFailure;
        }
        return true;
    }

    public long getLastEmittedSeq() {
        return streamSeq;
    }

    public long getSurfaceVersion(String surfaceId) {
        if (surfaceId == null) {
            return 0L;
        }
        Long v = surfaceVersions.get(surfaceId);
        return v == null ? 0L : v.longValue();
    }

    public void emitSurfaces(String messageId, List<A2uiEnvelope> operations) throws IOException {
        if (ioFailure != null) {
            throw ioFailure;
        }
        closeActiveTextIfOpen();
        sendA2uiOperations(messageId, operations);
        if (ioFailure != null) {
            throw ioFailure;
        }
    }

    public void finish() throws IOException {
        compiler.finish();
        closeActiveTextIfOpen();
        if (ioFailure != null) {
            throw ioFailure;
        }
    }

    public String getCompactHistoryText() {
        return compiler.getCompactHistoryText();
    }

    public List<A2uiSurfaceSnapshot> getEmittedSnapshots() {
        return compiler.getEmittedSnapshots();
    }

    private void sendMonotonic(AiSseEvent event) throws IOException {
        if (event == null) {
            return;
        }
        long nextSeq = ++streamSeq;
        AiSseEvent stamped = event.getId() != null ? event : event.toBuilder().id(String.valueOf(nextSeq)).build();
        sink.send(stamped);
    }

    private void trackSurfaceVersions(List<A2uiEnvelope> operations, Long explicitVersion) {
        if (operations == null) {
            return;
        }
        for (A2uiEnvelope op : operations) {
            if (op == null) {
                continue;
            }
            String sid = op.resolvedSurfaceId();
            if (sid == null || sid.trim().isEmpty()) {
                continue;
            }
            if (sessionDispatcher != null) {
                sessionDispatcher.trackOutbound(op);
            }
            if (op.getDeleteSurface() != null) {
                surfaceVersions.remove(sid);
                continue;
            }
            if (explicitVersion != null) {
                Long prev = surfaceVersions.get(sid);
                if (prev == null || explicitVersion.longValue() > prev.longValue()) {
                    surfaceVersions.put(sid, explicitVersion);
                }
                continue;
            }
            if (sessionDispatcher != null) {
                Long ver = sessionDispatcher.getSurfaceVersion(sid);
                if (ver != null) {
                    Long prev = surfaceVersions.get(sid);
                    if (prev == null || ver.longValue() > prev.longValue()) {
                        surfaceVersions.put(sid, ver);
                    }
                    continue;
                }
            }
            Long prev = surfaceVersions.get(sid);
            surfaceVersions.put(sid, Long.valueOf(prev == null ? 1L : prev.longValue() + 1L));
        }
    }

    private void sendTextDelta(String text) {
        if (text == null || text.isEmpty() || ioFailure != null || sink.isClosed()) {
            return;
        }
        try {
            if (activeMessageId == null) {
                activeMessageId = "msg-" + (++messageSeq);
                sendMonotonic(codec.textMessageStart(activeMessageId));
            }
            sendMonotonic(codec.textMessageContent(activeMessageId, text));
        } catch (IOException ex) {
            ioFailure = ex;
        }
    }

    private void closeActiveTextIfOpen() {
        if (activeMessageId == null || ioFailure != null || sink.isClosed()) {
            return;
        }
        String id = activeMessageId;
        activeMessageId = null;
        try {
            sendMonotonic(codec.textMessageEnd(id));
        } catch (IOException ex) {
            ioFailure = ex;
        }
    }

    private void sendA2uiOperations(String messageId, List<A2uiEnvelope> operations) {
        sendA2uiOperations(messageId, operations, null);
    }

    private void sendA2uiOperations(String messageId, List<A2uiEnvelope> operations, Long explicitVersion) {
        if (operations == null || operations.isEmpty() || ioFailure != null || sink.isClosed()) {
            return;
        }
        try {
            sendMonotonic(codec.a2uiSurfaceSnapshot(messageId, operations));
            trackSurfaceVersions(operations, explicitVersion);
        } catch (IOException ex) {
            ioFailure = ex;
        }
    }

    private void sendA2uiStreamingStart(String messageId, String surfaceId, String title) {
        if (ioFailure != null || sink.isClosed()) {
            return;
        }
        try {
            sendMonotonic(codec.a2uiSurfaceStreamingSnapshot(messageId, surfaceId, title));
        } catch (IOException ex) {
            ioFailure = ex;
        }
    }

    private void sendA2uiStreamingComplete(String messageId, List<A2uiEnvelope> operations) {
        if (operations == null || operations.isEmpty() || ioFailure != null || sink.isClosed()) {
            return;
        }
        try {
            sendMonotonic(codec.a2uiSurfaceStreamingCompleteDelta(messageId, operations));
            trackSurfaceVersions(operations, null);
        } catch (IOException ex) {
            ioFailure = ex;
        }
    }

    private void sendA2uiStreamingAbort(String messageId, String reason) {
        if (ioFailure != null || sink.isClosed()) {
            return;
        }
        try {
            sendMonotonic(codec.a2uiSurfaceStreamingAbortDelta(messageId, reason));
        } catch (IOException ex) {
            ioFailure = ex;
        }
    }
}
