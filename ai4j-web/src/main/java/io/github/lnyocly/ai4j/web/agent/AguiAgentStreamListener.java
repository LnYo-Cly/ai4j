package io.github.lnyocly.ai4j.web.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.agent.event.AgentListener;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.rag.CitationResolver;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.web.codec.AguiSseCodec;
import io.github.lnyocly.ai4j.web.rag.RagAguiAdapter;
import io.github.lnyocly.ai4j.web.sse.AiSseSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Out-of-the-box Agentic RAG to AG-UI bridge implementing {@link AgentListener}.
 *
 * <p>Streams standard AG-UI Server-Sent Events into any {@link AiSseSink}, translating
 * {@code ReActAgent} / {@code BaseAgentRuntime} lifecycle events ({@code STEP_START}/{@code STEP_END},
 * {@code TOOL_CALL}/{@code TOOL_RESULT}, {@code MODEL_REASONING}, {@code MODEL_RESPONSE},
 * {@code FINAL_OUTPUT}, {@code ERROR}) into {@code RUN_STARTED}, an initial RFC 6902-safe empty
 * {@code STATE_SNAPSHOT}, {@code STEP_STARTED}/{@code STEP_FINISHED}, {@code TOOL_CALL_*},
 * side-channel {@code STATE_DELTA} patches (citations, PDF bboxes, mediaRefs, confidenceStatus,
 * candidateEntities), {@code CUSTOM("rag.disambiguation")}, {@code TEXT_MESSAGE_*},
 * {@code STATE_DELTA(/rag/usedCitationIds)}, and {@code RUN_FINISHED}/{@code RUN_ERROR}.</p>
 *
 * <p>When wiring with {@code RagToolset}, capture {@code TraceableToolExecutor ragExecutor = ragToolset.executor();}
 * once and pass that same instance to both {@code Agents.react().toolExecutor(ragExecutor)} and this listener so
 * side-channel {@link RagResult} traces are still captured even when the runtime wraps tool execution with a
 * permission policy.</p>
 */
public class AguiAgentStreamListener implements AgentListener {

    private static final Logger log = LoggerFactory.getLogger(AguiAgentStreamListener.class);
    private static final ObjectMapper ARG_MAPPER = new ObjectMapper();

    private final MonotonicAiSseSink sink;
    private final String threadId;
    private final String runId;
    private final RagAguiAdapter adapter;
    private final AguiSseCodec codec;
    private final TraceableToolExecutor traceableToolExecutor;

    private final Object lock = new Object();
    private final Map<String, Long> entityVersionWatermark = new LinkedHashMap<String, Long>();

    private boolean runStarted;
    private boolean runFinished;
    private boolean usedCitationsEmitted;
    private boolean hadCandidateEntities;

    private int messageSequence;
    private int reasoningSequence;
    private int syntheticCallSequence;

    private String activeMessageId;
    private final StringBuilder activeMessageText = new StringBuilder();
    private final StringBuilder fullAnswerText = new StringBuilder();
    private String activeReasoningId;

    private final Map<String, PendingToolCall> pendingToolCalls = new LinkedHashMap<String, PendingToolCall>();
    private final Set<String> emittedToolCallIds = new LinkedHashSet<String>();

    private final List<RagCitation> accumulatedCitations = new ArrayList<RagCitation>();
    private final Map<String, Integer> citationIndexByKey = new LinkedHashMap<String, Integer>();
    private final List<RagMediaRef> accumulatedMediaRefs = new ArrayList<RagMediaRef>();
    private final Set<String> seenMediaRefKeys = new LinkedHashSet<String>();
    private RagConfidenceStatus latestConfidenceStatus = RagConfidenceStatus.SUFFICIENT;
    private final List<String> latestCandidateEntities = new ArrayList<String>();
    private String latestRagQuery;
    private RagResult lastConsumedExecutorTrace;

    public AguiAgentStreamListener(AiSseSink sink, String threadId, String runId) {
        this(sink, threadId, runId, null, null);
    }

    public AguiAgentStreamListener(AiSseSink sink,
                                   String threadId,
                                   String runId,
                                   TraceableToolExecutor traceableToolExecutor) {
        this(sink, threadId, runId, null, traceableToolExecutor);
    }

    public AguiAgentStreamListener(AiSseSink sink,
                                   String threadId,
                                   String runId,
                                   RagAguiAdapter adapter) {
        this(sink, threadId, runId, adapter, null);
    }

    public AguiAgentStreamListener(AiSseSink sink,
                                   String threadId,
                                   String runId,
                                   RagAguiAdapter adapter,
                                   TraceableToolExecutor traceableToolExecutor) {
        if (sink == null) {
            throw new IllegalArgumentException("sink must not be null");
        }
        if (isBlank(threadId)) {
            throw new IllegalArgumentException("threadId must not be blank");
        }
        if (isBlank(runId)) {
            throw new IllegalArgumentException("runId must not be blank");
        }
        this.sink = new MonotonicAiSseSink(sink);
        this.threadId = threadId;
        this.runId = runId;
        this.adapter = adapter != null ? adapter : new RagAguiAdapter();
        this.codec = this.adapter.getCodec();
        this.traceableToolExecutor = traceableToolExecutor;
    }

    /** Returns the highest strictly monotonic SSE event sequence emitted on this stream. */
    public long getLastEmittedSeq() {
        return sink.getLastEmittedSeq();
    }

    /**
     * Checks and advances the per-entity monotonic version watermark; returns {@code false} for
     * stale/regressing updates ({@code entityVersion < seenVersion}) so state never regresses.
     */
    public boolean acceptEntityVersion(String entityKey, long entityVersion) {
        if (isBlank(entityKey)) {
            return true;
        }
        synchronized (lock) {
            String key = entityKey.trim();
            Long prev = entityVersionWatermark.get(key);
            if (prev != null && entityVersion < prev.longValue()) {
                return false;
            }
            if (prev == null || entityVersion > prev.longValue()) {
                entityVersionWatermark.put(key, Long.valueOf(entityVersion));
            }
            return true;
        }
    }

    /**
     * Starts the AG-UI run (idempotent), emitting {@code RUN_STARTED} and an initial empty
     * {@code STATE_SNAPSHOT} for {@code /rag/*}.
     */
    public void startRun() {
        startRun(null);
    }

    /**
     * Starts the AG-UI run (idempotent) with an optional query input payload, emitting
     * {@code RUN_STARTED} and an initial empty {@code STATE_SNAPSHOT} for {@code /rag/*}.
     */
    public void startRun(String query) {
        synchronized (lock) {
            if (runStarted || runFinished || sink.isClosed()) {
                return;
            }
            try {
                ensureStartedLocked(query);
            } catch (IOException ex) {
                handleSinkIoErrorLocked(ex);
            }
        }
    }

    /**
     * Completes the AG-UI run (idempotent), closing any open text/reasoning message, emitting
     * {@code STATE_DELTA(/rag/usedCitationIds)} when needed, and emitting {@code RUN_FINISHED}.
     */
    public void finishRun() {
        finishRun(null);
    }

    /**
     * Completes the AG-UI run (idempotent) with an optional final result payload.
     */
    public void finishRun(Object result) {
        synchronized (lock) {
            if (runFinished || sink.isClosed()) {
                return;
            }
            try {
                if (!runStarted) {
                    ensureStartedLocked(null);
                }
                closeReasoningIfOpenLocked();
                if (activeMessageId != null) {
                    closeTextMessageAndEmitUsedCitationsLocked(null);
                } else if (!usedCitationsEmitted && (!accumulatedCitations.isEmpty() || fullAnswerText.length() > 0)) {
                    emitUsedCitationsLocked(null);
                }
                runFinished = true;
                adapter.emitRunFinished(sink, threadId, runId, result);
            } catch (IOException ex) {
                handleSinkIoErrorLocked(ex);
            }
        }
    }

    /**
     * Returns whether this listener has already emitted a terminal {@code RUN_FINISHED} or
     * {@code RUN_ERROR} event.
     */
    public boolean isFinished() {
        synchronized (lock) {
            return runFinished;
        }
    }

    /**
     * Returns a defensive snapshot of the accumulated RAG citations, media references, confidence
     * status, and candidate entities observed across all tool calls in this run.
     */
    public RagResult getAccumulatedRagResult() {
        synchronized (lock) {
            return buildAccumulatedRagResultLocked();
        }
    }

    @Override
    public void onEvent(AgentEvent event) {
        if (event == null || event.getType() == null) {
            return;
        }
        synchronized (lock) {
            if (runFinished || sink.isClosed()) {
                return;
            }
            try {
                handleEventLocked(event);
            } catch (IOException ex) {
                handleSinkIoErrorLocked(ex);
            }
        }
    }

    private void handleEventLocked(AgentEvent event) throws IOException {
        AgentEventType type = event.getType();
        if (type == AgentEventType.ERROR) {
            handleErrorLocked(event);
            return;
        }
        if (type == AgentEventType.USER_INPUT) {
            String query = extractQueryFromUserInput(event);
            ensureStartedLocked(query);
            return;
        }

        ensureStartedLocked(null);

        switch (type) {
            case STEP_START:
                closeReasoningIfOpenLocked();
                sink.send(codec.stepStarted(formatStepName(event)));
                break;
            case STEP_END:
                closeReasoningIfOpenLocked();
                sink.send(codec.stepFinished(formatStepName(event)));
                break;
            case MODEL_REASONING:
                handleReasoningDeltaLocked(event.getMessage());
                break;
            case MODEL_RESPONSE:
                handleModelResponseLocked(event);
                break;
            case TOOL_CALL:
                handleToolCallLocked(event);
                break;
            case TOOL_RESULT:
                handleToolResultLocked(event);
                break;
            case FINAL_OUTPUT:
                handleFinalOutputLocked(event);
                break;
            default:
                break;
        }
    }

    private void ensureStartedLocked(String query) throws IOException {
        if (runStarted) {
            return;
        }
        runStarted = true;
        adapter.emitRunStarted(sink, threadId, runId, query);
        adapter.emitEmptyRagStateSnapshot(sink);
    }

    private void handleReasoningDeltaLocked(String delta) throws IOException {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        if (activeReasoningId == null) {
            activeReasoningId = "reasoning-" + (++reasoningSequence);
            sink.send(codec.reasoningMessageStart(activeReasoningId));
        }
        sink.send(codec.reasoningMessageContent(activeReasoningId, delta));
    }

    private void closeReasoningIfOpenLocked() throws IOException {
        if (activeReasoningId != null) {
            String id = activeReasoningId;
            activeReasoningId = null;
            sink.send(codec.reasoningMessageEnd(id));
        }
    }

    private void handleModelResponseLocked(AgentEvent event) throws IOException {
        String delta = event.getMessage();
        if (delta == null || delta.isEmpty()) {
            return;
        }
        closeReasoningIfOpenLocked();
        if (activeMessageId == null) {
            activeMessageId = "msg-" + (++messageSequence);
            activeMessageText.setLength(0);
            adapter.emitAnswerStart(sink, activeMessageId);
        }
        activeMessageText.append(delta);
        fullAnswerText.append(delta);
        adapter.emitAnswerDelta(sink, activeMessageId, delta);
    }

    private void closeTextMessageIfOpenLocked() throws IOException {
        if (activeMessageId != null) {
            String id = activeMessageId;
            activeMessageId = null;
            activeMessageText.setLength(0);
            sink.send(codec.textMessageEnd(id));
        }
    }

    private void handleToolCallLocked(AgentEvent event) throws IOException {
        closeReasoningIfOpenLocked();
        closeTextMessageIfOpenLocked();

        String callId = null;
        String name = null;
        String arguments = null;
        Object payload = event.getPayload();

        if (payload instanceof AgentToolCall) {
            AgentToolCall call = (AgentToolCall) payload;
            callId = call.getCallId();
            name = call.getName();
            arguments = call.getArguments();
        } else if (payload instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) payload;
            callId = firstNonBlank(
                    stringValue(map.get("callId")),
                    stringValue(map.get("call_id")),
                    stringValue(map.get("id"))
            );
            name = firstNonBlank(
                    stringValue(map.get("name")),
                    stringValue(map.get("toolName")),
                    event.getMessage()
            );
            Object rawArgs = map.containsKey("arguments") ? map.get("arguments") : map.get("input");
            arguments = stringifyArguments(rawArgs);
        } else if (payload instanceof String) {
            arguments = (String) payload;
        }

        if (isBlank(name)) {
            name = firstNonBlank(event.getMessage(), "tool");
        }
        if (isBlank(callId)) {
            callId = "call-" + (++syntheticCallSequence);
        }
        if (arguments == null) {
            arguments = "{}";
        }

        if (!emittedToolCallIds.add(callId)) {
            if (!pendingToolCalls.containsKey(callId)) {
                pendingToolCalls.put(callId, new PendingToolCall(callId, name, arguments));
            }
            return;
        }

        pendingToolCalls.put(callId, new PendingToolCall(callId, name, arguments));
        sink.send(codec.toolCallStart(callId, name, null));
        sink.send(codec.toolCallArgs(callId, arguments));
        sink.send(codec.toolCallEnd(callId));
    }

    private void handleToolResultLocked(AgentEvent event) throws IOException {
        closeReasoningIfOpenLocked();

        String callId = null;
        String name = null;
        String output = null;
        RagResult sideChannel = null;
        Object payload = event.getPayload();

        if (payload instanceof AgentToolResult) {
            AgentToolResult toolResult = (AgentToolResult) payload;
            callId = toolResult.getCallId();
            name = toolResult.getName();
            output = toolResult.getOutput();
            sideChannel = extractRagResult(toolResult.getTrace());
        } else if (payload instanceof RagResult) {
            sideChannel = (RagResult) payload;
            output = firstNonBlank(event.getMessage(), sideChannel.getContext());
        } else if (payload instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) payload;
            callId = firstNonBlank(
                    stringValue(map.get("callId")),
                    stringValue(map.get("call_id")),
                    stringValue(map.get("id"))
            );
            name = firstNonBlank(
                    stringValue(map.get("name")),
                    stringValue(map.get("toolName"))
            );
            output = firstNonBlank(
                    stringValue(map.get("output")),
                    stringValue(map.get("content")),
                    stringValue(map.get("result")),
                    event.getMessage()
            );
            sideChannel = extractRagResult(map.get("ragResult"));
            if (sideChannel == null) {
                sideChannel = extractRagResult(map.get("trace"));
            }
            if (sideChannel == null) {
                sideChannel = extractRagResult(map.get("sideChannel"));
            }
        } else {
            output = firstNonBlank(event.getMessage(), payload instanceof String ? (String) payload : null);
        }

        PendingToolCall pending = null;
        if (!isBlank(callId)) {
            pending = pendingToolCalls.remove(callId);
        } else if (!pendingToolCalls.isEmpty()) {
            Iterator<Map.Entry<String, PendingToolCall>> it = pendingToolCalls.entrySet().iterator();
            Map.Entry<String, PendingToolCall> oldest = it.next();
            it.remove();
            pending = oldest.getValue();
            callId = pending.callId;
        } else {
            callId = "call-" + (++syntheticCallSequence);
        }
        if (pending != null) {
            if (isBlank(name)) {
                name = pending.name;
            }
            if (log.isDebugEnabled()) {
                log.debug("Tool call {} ({}) completed with arguments={}", callId, name, pending.arguments);
            }
        }

        if (sideChannel == null && traceableToolExecutor != null) {
            Object trace = traceableToolExecutor.lastTrace();
            RagResult executorRagResult = extractRagResult(trace);
            if (executorRagResult != null && executorRagResult != lastConsumedExecutorTrace) {
                sideChannel = executorRagResult;
                lastConsumedExecutorTrace = executorRagResult;
            }
        }

        if (output == null) {
            output = sideChannel != null && sideChannel.getContext() != null ? sideChannel.getContext() : "";
        }

        sink.send(codec.toolCallResult(callId, output));

        if (sideChannel != null) {
            mergeRagResultLocked(sideChannel);
            RagResult merged = buildAccumulatedRagResultLocked();
            boolean clearCandidates = hadCandidateEntities && latestCandidateEntities.isEmpty();
            if (!latestCandidateEntities.isEmpty()) {
                hadCandidateEntities = true;
            } else if (clearCandidates) {
                hadCandidateEntities = false;
            }
            adapter.emitRagStateDelta(sink, merged, clearCandidates);
        }
    }

    private void handleFinalOutputLocked(AgentEvent event) throws IOException {
        closeReasoningIfOpenLocked();

        String finalText = event.getMessage();
        if (activeMessageId == null) {
            if (finalText != null && !finalText.isEmpty()) {
                activeMessageId = "msg-" + (++messageSequence);
                activeMessageText.setLength(0);
                activeMessageText.append(finalText);
                fullAnswerText.append(finalText);
                adapter.emitAnswerStart(sink, activeMessageId);
                adapter.emitAnswerDelta(sink, activeMessageId, finalText);
                closeTextMessageAndEmitUsedCitationsLocked(finalText);
            } else {
                emitUsedCitationsLocked(finalText);
            }
        } else {
            closeTextMessageAndEmitUsedCitationsLocked(finalText);
        }

        runFinished = true;
        adapter.emitRunFinished(sink, threadId, runId);
    }

    private void closeTextMessageAndEmitUsedCitationsLocked(String fallbackFinalText) throws IOException {
        String id = activeMessageId;
        activeMessageId = null;
        activeMessageText.setLength(0);
        String answerForCitations = resolveAnswerForCitationsLocked(fallbackFinalText);
        usedCitationsEmitted = true;
        adapter.emitAnswerEnd(sink, id, answerForCitations, buildAccumulatedRagResultLocked());
    }

    private void emitUsedCitationsLocked(String fallbackFinalText) throws IOException {
        String answerForCitations = resolveAnswerForCitationsLocked(fallbackFinalText);
        usedCitationsEmitted = true;
        adapter.emitUsedCitationIdsDelta(sink, answerForCitations, buildAccumulatedRagResultLocked());
    }

    private String resolveAnswerForCitationsLocked(String fallbackFinalText) {
        if (fullAnswerText.length() > 0) {
            return fullAnswerText.toString();
        }
        return fallbackFinalText != null ? fallbackFinalText : "";
    }

    private void handleErrorLocked(AgentEvent event) throws IOException {
        String message = event.getMessage();
        String code = null;
        Object payload = event.getPayload();
        if (payload instanceof Throwable) {
            Throwable error = (Throwable) payload;
            if (isBlank(message)) {
                message = error.getMessage();
            }
            if (isBlank(message)) {
                message = error.getClass().getSimpleName();
            }
            code = error.getClass().getSimpleName();
        }
        if (isBlank(message)) {
            message = "Agent execution failed";
        }
        runFinished = true;
        adapter.emitRunError(sink, message, code);
    }

    private void mergeRagResultLocked(RagResult incoming) {
        if (!isBlank(incoming.getQuery())) {
            latestRagQuery = incoming.getQuery();
        }
        List<RagCitation> incomingCitations = resolveCitations(incoming);
        for (RagCitation citation : incomingCitations) {
            if (citation == null) {
                continue;
            }
            String key = citationKey(citation);
            if (key != null) {
                Integer existingIdx = citationIndexByKey.get(key);
                if (existingIdx != null) {
                    accumulatedCitations.set(existingIdx.intValue(), citation);
                } else {
                    citationIndexByKey.put(key, Integer.valueOf(accumulatedCitations.size()));
                    accumulatedCitations.add(citation);
                }
            } else {
                accumulatedCitations.add(citation);
            }
        }

        addUniqueMediaRefsLocked(incoming.getMediaRefs());
        addUniqueMediaRefsLocked(CitationResolver.collectMediaRefs(incomingCitations));

        if (incoming.getConfidenceStatus() != null) {
            latestConfidenceStatus = incoming.getConfidenceStatus();
        }
        latestCandidateEntities.clear();
        if (incoming.getCandidateEntities() != null) {
            for (String entity : incoming.getCandidateEntities()) {
                if (entity != null) {
                    latestCandidateEntities.add(entity);
                }
            }
        }
    }

    private void addUniqueMediaRefsLocked(List<RagMediaRef> refs) {
        if (refs == null || refs.isEmpty()) {
            return;
        }
        for (RagMediaRef ref : refs) {
            if (ref == null) {
                continue;
            }
            String key = ref.getAssetId() != null ? ref.getAssetId() : ref.getUrl();
            if (key == null || seenMediaRefKeys.add(key)) {
                accumulatedMediaRefs.add(ref);
            }
        }
    }

    private RagResult buildAccumulatedRagResultLocked() {
        return RagResult.builder()
                .query(latestRagQuery)
                .citations(new ArrayList<RagCitation>(accumulatedCitations))
                .mediaRefs(new ArrayList<RagMediaRef>(accumulatedMediaRefs))
                .confidenceStatus(latestConfidenceStatus != null ? latestConfidenceStatus : RagConfidenceStatus.SUFFICIENT)
                .candidateEntities(new ArrayList<String>(latestCandidateEntities))
                .build();
    }

    private void handleSinkIoErrorLocked(IOException ex) {
        log.debug("Failed to emit AG-UI agent event to SSE sink", ex);
        runFinished = true;
        sink.completeWithError(ex);
    }

    private static RagResult extractRagResult(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof RagResult) {
            return (RagResult) value;
        }
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            Object candidate = map.get("ragResult");
            if (candidate instanceof RagResult) {
                return (RagResult) candidate;
            }
            candidate = map.get("trace");
            if (candidate instanceof RagResult) {
                return (RagResult) candidate;
            }
        }
        return null;
    }

    private static List<RagCitation> resolveCitations(RagResult result) {
        if (result == null) {
            return Collections.emptyList();
        }
        if (result.getCitations() != null && !result.getCitations().isEmpty()) {
            return result.getCitations();
        }
        if (result.getSources() != null && !result.getSources().isEmpty()) {
            return result.getSources();
        }
        return Collections.emptyList();
    }

    private static String citationKey(RagCitation citation) {
        String docId = isBlank(citation.getDocumentId()) ? "" : citation.getDocumentId().trim();
        if (!isBlank(citation.getChunkId())) {
            return "chunk:" + docId + "|" + citation.getChunkId().trim();
        }
        if (!docId.isEmpty()) {
            String page = citation.getPageNumber() == null ? "" : String.valueOf(citation.getPageNumber());
            String snippet = isBlank(citation.getSnippet()) ? "" : citation.getSnippet().trim();
            if (!page.isEmpty() || !snippet.isEmpty()) {
                return "doc:" + docId + "|" + page + "|" + snippet;
            }
        }
        if (!isBlank(citation.getCitationId())) {
            return "cid:" + citation.getCitationId().trim();
        }
        return null;
    }

    private static String formatStepName(AgentEvent event) {
        int step = event.getStep() != null ? event.getStep().intValue() : 0;
        return "step-" + step;
    }

    private static String extractQueryFromUserInput(AgentEvent event) {
        if (event.getPayload() instanceof String) {
            return (String) event.getPayload();
        }
        if (!isBlank(event.getMessage())) {
            return event.getMessage();
        }
        return null;
    }

    private static String stringifyArguments(Object rawArgs) {
        if (rawArgs == null) {
            return null;
        }
        if (rawArgs instanceof String) {
            return (String) rawArgs;
        }
        try {
            return ARG_MAPPER.writeValueAsString(rawArgs);
        } catch (JsonProcessingException ex) {
            return String.valueOf(rawArgs);
        }
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String firstNonBlank(String... candidates) {
        if (candidates == null) {
            return null;
        }
        for (String candidate : candidates) {
            if (!isBlank(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class PendingToolCall {
        private final String callId;
        private final String name;
        private final String arguments;

        private PendingToolCall(String callId, String name, String arguments) {
            this.callId = callId;
            this.name = name;
            this.arguments = arguments;
        }
    }
}
