package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Optional additive AG-UI (Agent User Interaction) SSE Protocol Adapter for {@link Ai4jHttpDaemonServer}
 * exposing {@code POST /ag-ui/run} (D5).
 *
 * <p>Translates native {@link TuiBridgeService} agent execution events into standard AG-UI SSE frames
 * ({@code RUN_STARTED}, {@code TEXT_MESSAGE_START}, {@code TEXT_MESSAGE_CONTENT}, {@code TEXT_MESSAGE_END},
 * {@code TOOL_CALL_START}, {@code TOOL_CALL_ARGS}, {@code TOOL_CALL_END}, {@code STATE_SNAPSHOT},
 * {@code RUN_FINISHED}, {@code RUN_ERROR}) without altering existing Desktop/TUI SSE or A2UI endpoints.</p>
 */
final class AgUiProtocolAdapter {

    static final String PATH_AG_UI_RUN = "/ag-ui/run";

    static final String EVENT_RUN_STARTED = "RUN_STARTED";
    static final String EVENT_TEXT_MESSAGE_START = "TEXT_MESSAGE_START";
    static final String EVENT_TEXT_MESSAGE_CONTENT = "TEXT_MESSAGE_CONTENT";
    static final String EVENT_TEXT_MESSAGE_END = "TEXT_MESSAGE_END";
    static final String EVENT_TOOL_CALL_START = "TOOL_CALL_START";
    static final String EVENT_TOOL_CALL_ARGS = "TOOL_CALL_ARGS";
    static final String EVENT_TOOL_CALL_END = "TOOL_CALL_END";
    static final String EVENT_STATE_SNAPSHOT = "STATE_SNAPSHOT";
    static final String EVENT_RUN_FINISHED = "RUN_FINISHED";
    static final String EVENT_RUN_ERROR = "RUN_ERROR";

    private static final long DEFAULT_RUN_TIMEOUT_MS = 120_000L;

    interface SseHeaderOpener {
        OutputStream openSse() throws IOException;
    }

    interface ErrorResponder {
        void writeError(int status, String statusText, String message) throws IOException;
    }

    static final class AgUiFrame {
        private final String type;
        private final Map<String, Object> payload;

        AgUiFrame(String type, Map<String, Object> payload) {
            this.type = type;
            this.payload = Collections.unmodifiableMap(new LinkedHashMap<String, Object>(payload));
        }

        String getType() { return type; }
        Map<String, Object> getPayload() { return payload; }
        String toSseChunk() { return "event: " + type + "\ndata: " + CliJson.toJson(payload) + "\n\n"; }
    }

    /**
     * Stateful translator mapping native {@link TuiBridgeService} bridge events for a single run
     * into well-ordered standard AG-UI SSE frames.
     */
    static final class Translator {
        private final String threadId;
        private final String runId;
        private final Set<String> openToolCallIds = new LinkedHashSet<String>();
        private boolean runStarted;
        private boolean terminalEmitted;
        private String activeMessageId;
        private String boundTurnId;

        Translator(String threadId, String runId) {
            this.threadId = isBlank(threadId) ? ("thread_" + shortUuid()) : threadId.trim();
            this.runId = isBlank(runId) ? ("run_" + shortUuid()) : runId.trim();
        }

        String getThreadId() { return threadId; }
        String getRunId() { return runId; }
        boolean isTerminal() { return terminalEmitted; }

        List<AgUiFrame> startRun(Object inputPayload, Map<String, Object> initialSnapshot) {
            if (terminalEmitted) {
                return Collections.emptyList();
            }
            List<AgUiFrame> frames = new ArrayList<AgUiFrame>();
            if (!runStarted) {
                runStarted = true;
                Map<String, Object> started = basePayload(EVENT_RUN_STARTED);
                started.put("threadId", threadId);
                started.put("runId", runId);
                if (inputPayload != null) {
                    started.put("input", inputPayload);
                }
                frames.add(new AgUiFrame(EVENT_RUN_STARTED, started));
            }
            if (initialSnapshot != null) {
                frames.add(stateSnapshotFrame(initialSnapshot));
            }
            return frames;
        }

        List<AgUiFrame> translate(String eventName, Map<String, Object> data) {
            if (terminalEmitted || isBlank(eventName)) {
                return Collections.emptyList();
            }
            Map<String, Object> payload = data == null ? Collections.<String, Object>emptyMap() : data;
            String turnId = strVal(payload.get("turnId"));
            if (boundTurnId != null && turnId != null && !boundTurnId.equals(turnId)) {
                return Collections.emptyList();
            }
            List<AgUiFrame> frames = new ArrayList<AgUiFrame>();

            if ("turn.started".equals(eventName)) {
                if (boundTurnId == null && turnId != null) {
                    boundTurnId = turnId;
                }
                if (!runStarted) {
                    frames.addAll(startRun(payload.get("input"), null));
                }
                Map<String, Object> snap = new LinkedHashMap<String, Object>();
                snap.put("status", "running");
                if (turnId != null) snap.put("turnId", turnId);
                if (payload.get("sessionId") != null) snap.put("sessionId", payload.get("sessionId"));
                frames.add(stateSnapshotFrame(snap));
                return frames;
            }

            if ("assistant.delta".equals(eventName)) {
                String delta = payload.get("delta") == null ? null : String.valueOf(payload.get("delta"));
                if (delta == null || delta.isEmpty()) {
                    return Collections.emptyList();
                }
                ensureRunStarted(frames);
                if (activeMessageId == null) {
                    activeMessageId = "msg_" + shortUuid();
                    Map<String, Object> start = basePayload(EVENT_TEXT_MESSAGE_START);
                    start.put("messageId", activeMessageId);
                    start.put("role", "assistant");
                    frames.add(new AgUiFrame(EVENT_TEXT_MESSAGE_START, start));
                }
                Map<String, Object> content = basePayload(EVENT_TEXT_MESSAGE_CONTENT);
                content.put("messageId", activeMessageId);
                content.put("delta", delta);
                frames.add(new AgUiFrame(EVENT_TEXT_MESSAGE_CONTENT, content));
                return frames;
            }

            if ("tool.started".equals(eventName)) {
                ensureRunStarted(frames);
                closeOpenTextMessage(frames);
                String toolCallId = firstNonBlank(strVal(payload.get("callId")), "tool_" + shortUuid());
                String toolCallName = firstNonBlank(strVal(payload.get("tool")), strVal(payload.get("name")), "tool");
                openToolCallIds.add(toolCallId);

                Map<String, Object> start = basePayload(EVENT_TOOL_CALL_START);
                start.put("toolCallId", toolCallId);
                start.put("toolCallName", toolCallName);
                if (activeMessageId != null) {
                    start.put("parentMessageId", activeMessageId);
                }
                frames.add(new AgUiFrame(EVENT_TOOL_CALL_START, start));

                String argsDelta = strVal(payload.get("arguments"));
                if (argsDelta != null) {
                    Map<String, Object> args = basePayload(EVENT_TOOL_CALL_ARGS);
                    args.put("toolCallId", toolCallId);
                    args.put("delta", argsDelta);
                    frames.add(new AgUiFrame(EVENT_TOOL_CALL_ARGS, args));
                }
                return frames;
            }

            if ("tool.finished".equals(eventName)) {
                String toolCallId = strVal(payload.get("callId"));
                if (toolCallId == null) {
                    return Collections.emptyList();
                }
                ensureRunStarted(frames);
                if (!openToolCallIds.contains(toolCallId)) {
                    Map<String, Object> start = basePayload(EVENT_TOOL_CALL_START);
                    start.put("toolCallId", toolCallId);
                    start.put("toolCallName", firstNonBlank(strVal(payload.get("tool")), "tool"));
                    frames.add(new AgUiFrame(EVENT_TOOL_CALL_START, start));
                }
                openToolCallIds.remove(toolCallId);
                Map<String, Object> end = basePayload(EVENT_TOOL_CALL_END);
                end.put("toolCallId", toolCallId);
                frames.add(new AgUiFrame(EVENT_TOOL_CALL_END, end));
                return frames;
            }

            if ("session.status".equals(eventName) || "harness.updated".equals(eventName)) {
                ensureRunStarted(frames);
                Map<String, Object> snap = new LinkedHashMap<String, Object>(payload);
                snap.put("eventSource", eventName);
                frames.add(stateSnapshotFrame(snap));
                return frames;
            }

            if ("turn.completed".equals(eventName)) {
                ensureRunStarted(frames);
                closeAllOpenToolCalls(frames);
                // If turn completed with final output text without prior deltas, emit message start/content/end
                String finalOutput = strVal(payload.get("output"));
                if (activeMessageId == null && finalOutput != null) {
                    activeMessageId = "msg_" + shortUuid();
                    Map<String, Object> start = basePayload(EVENT_TEXT_MESSAGE_START);
                    start.put("messageId", activeMessageId);
                    start.put("role", "assistant");
                    frames.add(new AgUiFrame(EVENT_TEXT_MESSAGE_START, start));
                    Map<String, Object> content = basePayload(EVENT_TEXT_MESSAGE_CONTENT);
                    content.put("messageId", activeMessageId);
                    content.put("delta", finalOutput);
                    frames.add(new AgUiFrame(EVENT_TEXT_MESSAGE_CONTENT, content));
                }
                closeOpenTextMessage(frames);
                Map<String, Object> finished = basePayload(EVENT_RUN_FINISHED);
                finished.put("threadId", threadId);
                finished.put("runId", runId);
                if (payload.get("usage") != null) {
                    finished.put("result", payload.get("usage"));
                }
                frames.add(new AgUiFrame(EVENT_RUN_FINISHED, finished));
                terminalEmitted = true;
                return frames;
            }

            if ("turn.failed".equals(eventName) || "error".equals(eventName)) {
                return failRun(
                        firstNonBlank(strVal(payload.get("error")), strVal(payload.get("message")), "Agent run failed"),
                        firstNonBlank(strVal(payload.get("errorCode")), strVal(payload.get("code")), "AGENT_RUN_ERROR")
                );
            }

            return Collections.emptyList();
        }

        List<AgUiFrame> failRun(String message, String code) {
            if (terminalEmitted) {
                return Collections.emptyList();
            }
            List<AgUiFrame> frames = new ArrayList<AgUiFrame>();
            ensureRunStarted(frames);
            closeAllOpenToolCalls(frames);
            closeOpenTextMessage(frames);
            Map<String, Object> err = basePayload(EVENT_RUN_ERROR);
            err.put("threadId", threadId);
            err.put("runId", runId);
            err.put("message", isBlank(message) ? "Agent run error" : message.trim());
            if (!isBlank(code)) {
                err.put("code", code.trim());
            }
            frames.add(new AgUiFrame(EVENT_RUN_ERROR, err));
            terminalEmitted = true;
            return frames;
        }

        private void ensureRunStarted(List<AgUiFrame> frames) {
            if (!runStarted) {
                runStarted = true;
                Map<String, Object> started = basePayload(EVENT_RUN_STARTED);
                started.put("threadId", threadId);
                started.put("runId", runId);
                frames.add(new AgUiFrame(EVENT_RUN_STARTED, started));
            }
        }

        private void closeOpenTextMessage(List<AgUiFrame> frames) {
            if (activeMessageId != null) {
                Map<String, Object> end = basePayload(EVENT_TEXT_MESSAGE_END);
                end.put("messageId", activeMessageId);
                frames.add(new AgUiFrame(EVENT_TEXT_MESSAGE_END, end));
                activeMessageId = null;
            }
        }

        private void closeAllOpenToolCalls(List<AgUiFrame> frames) {
            if (openToolCallIds.isEmpty()) {
                return;
            }
            for (String callId : openToolCallIds) {
                Map<String, Object> end = basePayload(EVENT_TOOL_CALL_END);
                end.put("toolCallId", callId);
                frames.add(new AgUiFrame(EVENT_TOOL_CALL_END, end));
            }
            openToolCallIds.clear();
        }

        private static AgUiFrame stateSnapshotFrame(Map<String, Object> snapshot) {
            Map<String, Object> payload = basePayload(EVENT_STATE_SNAPSHOT);
            payload.put("snapshot", new LinkedHashMap<String, Object>(snapshot));
            return new AgUiFrame(EVENT_STATE_SNAPSHOT, payload);
        }

        private static Map<String, Object> basePayload(String type) {
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("type", type);
            payload.put("timestamp", Long.valueOf(System.currentTimeMillis()));
            return payload;
        }
    }

    private AgUiProtocolAdapter() {
    }

    static boolean isAgUiRunPath(String path) {
        return PATH_AG_UI_RUN.equals(path);
    }

    static void handleHttp(String method,
                           ObjectNode body,
                           TuiBridgeService service,
                           SseHeaderOpener sseOpener,
                           ErrorResponder errorResponder) throws IOException {
        if (!"POST".equalsIgnoreCase(method)) {
            errorResponder.writeError(405, "Method Not Allowed", "POST is required for " + PATH_AG_UI_RUN);
            return;
        }
        String promptInput = extractPromptInput(body);
        if (isBlank(promptInput)) {
            errorResponder.writeError(400, "Bad Request",
                    "AG-UI request requires non-empty `input`, `prompt`, or `messages` user message");
            return;
        }
        String threadId = body == null ? null : strVal(body.path("threadId").asText(null));
        String runId = body == null ? null : strVal(body.path("runId").asText(null));
        long timeoutMs = body != null && body.has("timeoutMs") && body.get("timeoutMs").isNumber()
                ? Math.max(500L, Math.min(600_000L, body.get("timeoutMs").asLong(DEFAULT_RUN_TIMEOUT_MS)))
                : DEFAULT_RUN_TIMEOUT_MS;

        final Translator translator = new Translator(threadId, runId);
        final BlockingQueue<TuiBridgeService.BridgeEvent> queue =
                new LinkedBlockingQueue<TuiBridgeService.BridgeEvent>();

        OutputStream sseOut = sseOpener.openSse();
        AutoCloseable subscription = null;
        try {
            subscription = service.subscribeEvents(new Consumer<TuiBridgeService.BridgeEvent>() {
                @Override
                public void accept(TuiBridgeService.BridgeEvent event) {
                    if (event != null) {
                        queue.add(event);
                    }
                }
            });

            Map<String, Object> initialState = new LinkedHashMap<String, Object>();
            initialState.put("threadId", translator.getThreadId());
            initialState.put("runId", translator.getRunId());
            if (body != null && body.has("state") && body.get("state").isObject()) {
                Map<String, Object> reqState = io.github.lnyocly.ai4j.harness.HarnessJson.parseMap(body.get("state").toString());
                if (reqState != null) {
                    initialState.put("clientState", reqState);
                }
            }
            Map<String, Object> inputEcho = new LinkedHashMap<String, Object>();
            inputEcho.put("prompt", promptInput);
            writeFrames(sseOut, translator.startRun(inputEcho, initialState));

            ObjectNode promptParams = CliJson.newObject();
            promptParams.put("input", promptInput);
            promptParams.put("behavior", "queue");
            service.handleRequest("session.prompt", promptParams);

            long deadline = System.currentTimeMillis() + timeoutMs;
            while (!translator.isTerminal()) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0L) {
                    writeFrames(sseOut, translator.failRun("AG-UI run timed out after " + timeoutMs + "ms", "RUN_TIMEOUT"));
                    break;
                }
                TuiBridgeService.BridgeEvent ev;
                try {
                    ev = queue.poll(Math.min(remaining, 250L), TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    writeFrames(sseOut, translator.failRun("AG-UI stream interrupted", "STREAM_INTERRUPTED"));
                    break;
                }
                if (ev == null) {
                    continue;
                }
                writeFrames(sseOut, translator.translate(ev.getEvent(), ev.getData()));
            }
        } catch (Exception ex) {
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            try {
                writeFrames(sseOut, translator.failRun(msg, "AG_UI_RUN_ERROR"));
            } catch (IOException ignored) {
                // Client closed connection.
            }
        } finally {
            if (subscription != null) {
                try {
                    subscription.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    static String extractPromptInput(ObjectNode body) {
        if (body == null) {
            return null;
        }
        String direct = firstNonBlank(
                CliJson.getString(body, "input"),
                CliJson.getString(body, "prompt"),
                CliJson.getString(body, "message"));
        if (direct != null) {
            return direct;
        }
        JsonNode messages = body.get("messages");
        if (messages != null && messages.isArray()) {
            String lastAny = null;
            String lastUser = null;
            for (JsonNode msg : messages) {
                if (msg == null || !msg.isObject()) {
                    continue;
                }
                String role = msg.path("role").asText("");
                String content = extractMessageContent(msg.get("content"));
                if (content != null) {
                    lastAny = content;
                    if ("user".equalsIgnoreCase(role) || role.isEmpty()) {
                        lastUser = content;
                    }
                }
            }
            return lastUser != null ? lastUser : lastAny;
        }
        return null;
    }

    private static String extractMessageContent(JsonNode contentNode) {
        if (contentNode == null || contentNode.isNull()) {
            return null;
        }
        if (contentNode.isTextual()) {
            return strVal(contentNode.asText());
        }
        if (contentNode.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : contentNode) {
                if (part == null) continue;
                String text = part.isTextual() ? part.asText() : part.path("text").asText(null);
                if (!isBlank(text)) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(text.trim());
                }
            }
            return strVal(sb.toString());
        }
        return null;
    }

    private static void writeFrames(OutputStream out, List<AgUiFrame> frames) throws IOException {
        if (frames == null || frames.isEmpty()) return;
        synchronized (out) {
            for (AgUiFrame frame : frames) { out.write(frame.toSseChunk().getBytes(StandardCharsets.UTF_8)); }
            out.flush();
        }
    }

    private static String shortUuid() { return UUID.randomUUID().toString().replace("-", "").substring(0, 12); }
    private static boolean isBlank(String s) { return s == null || s.trim().isEmpty(); }
    private static String strVal(Object o) { if (o == null) return null; String s = String.valueOf(o).trim(); return s.isEmpty() ? null : s; }
    private static String firstNonBlank(String... values) { for (String v : values) { if (!isBlank(v)) return v.trim(); } return null; }
}
