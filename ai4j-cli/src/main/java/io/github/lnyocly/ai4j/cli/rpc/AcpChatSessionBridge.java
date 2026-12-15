package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Persistent per-session JSON-RPC 2.0 ACP stdio bridge used when a main chat
 * conversation is driven by a connected external ACP runtime instance.
 */
final class AcpChatSessionBridge implements AutoCloseable {

    interface StreamListener {
        void onThinkingDelta(String delta);
        void onTextDelta(String delta);
        void onToolStart(String callId, String verb, String target, String arguments);
        void onToolFinish(String callId, String summary, String rawOutput, boolean failed);
    }

    static final class PromptTurnResult {
        final String output;
        final String thinking;
        final String stopReason;
        final boolean cancelled;

        PromptTurnResult(String output, String thinking, String stopReason, boolean cancelled) {
            this.output = output == null ? "" : output;
            this.thinking = thinking == null ? "" : thinking;
            this.stopReason = stopReason;
            this.cancelled = cancelled;
        }
    }

    private final Object lifecycleLock = new Object();
    private final AtomicInteger rpcIdGen = new AtomicInteger(1);
    private final AtomicBoolean turnCancelled = new AtomicBoolean(false);
    private final AcpClientDetector.SystemPathResolver pathResolver = new AcpClientDetector.SystemPathResolver();

    private Process process;
    private BufferedWriter stdin;
    private BufferedReader stdout;
    private String acpSessionId;
    private String runtimeId;
    private String runtimeFingerprint;
    private String appliedModel;
    private String permissionMode = "safe";
    private String lastAgentVersion;
    private String lastCurrentModelId;
    private String lastModelConfigOptionId;
    private List<String> lastAvailableModels = Collections.emptyList();
    private final StringBuilder stderrTail = new StringBuilder();

    synchronized void initializeSessionOnly(Map<String, Object> hydratedRuntime,
                                            Path workspaceDir,
                                            Path configDir) throws IOException {
        ensureStarted(hydratedRuntime, workspaceDir, configDir, null);
    }

    String getLastAgentVersion() { return lastAgentVersion; }
    String getLastCurrentModelId() { return lastCurrentModelId; }
    List<String> getLastAvailableModels() { return lastAvailableModels; }

    synchronized PromptTurnResult executePrompt(Map<String, Object> hydratedRuntime,
                                                Path workspaceDir,
                                                Path configDir,
                                                String promptText,
                                                String requestedModel,
                                                StreamListener listener) throws IOException {
        if (hydratedRuntime == null) {
            throw new IllegalArgumentException("ACP runtime configuration is required");
        }
        turnCancelled.set(false);
        ensureStarted(hydratedRuntime, workspaceDir, configDir, requestedModel);

        String targetModel = trimToNull(requestedModel);
        if (targetModel != null && !targetModel.equals(appliedModel)) {
            trySetModel(targetModel);
        }

        int promptReqId = rpcIdGen.getAndIncrement();
        Map<String, Object> promptParams = new LinkedHashMap<String, Object>();
        promptParams.put("sessionId", acpSessionId);
        Map<String, Object> textPart = new LinkedHashMap<String, Object>();
        textPart.put("type", "text");
        textPart.put("text", promptText == null ? "" : promptText);
        promptParams.put("prompt", Collections.singletonList(textPart));
        if (targetModel != null) {
            promptParams.put("model", targetModel);
        }

        sendJsonRpc(promptReqId, "session/prompt", promptParams);
        StringBuilder collectedText = new StringBuilder();
        StringBuilder collectedThinking = new StringBuilder();
        Map<String, String> activeToolIds = new LinkedHashMap<String, String>();

        ObjectNode response;
        try {
            response = readUntilResponse(promptReqId, collectedText, collectedThinking, activeToolIds, listener);
        } catch (IOException ex) {
            if (turnCancelled.get()) {
                return new PromptTurnResult(collectedText.toString(), collectedThinking.toString(), "cancelled", true);
            }
            close();
            throw decorateError(ex);
        }

        String finalText = collectedText.toString();
        if (finalText.trim().isEmpty() && response != null) {
            JsonNode result = response.path("result");
            String fallback = result.path("output").asText("");
            if (fallback.isEmpty()) {
                fallback = result.path("text").asText("");
            }
            if (!fallback.isEmpty()) {
                finalText = fallback;
                if (listener != null) {
                    listener.onTextDelta(fallback);
                }
            }
        }
        String stopReason = response == null ? null : trimToNull(response.path("result").path("stopReason").asText(null));
        return new PromptTurnResult(finalText, collectedThinking.toString(), stopReason, turnCancelled.get());
    }

    void abortCurrentTurn() {
        turnCancelled.set(true);
        Process proc;
        BufferedWriter writer;
        String sid;
        synchronized (lifecycleLock) {
            proc = this.process;
            writer = this.stdin;
            sid = this.acpSessionId;
        }
        if (writer != null && sid != null) {
            try {
                Map<String, Object> cancelFrame = new LinkedHashMap<String, Object>();
                cancelFrame.put("jsonrpc", "2.0");
                cancelFrame.put("method", "session/cancel");
                cancelFrame.put("params", Collections.singletonMap("sessionId", sid));
                writer.write(CliJson.toJson(cancelFrame));
                writer.write("\n");
                writer.flush();
            } catch (IOException ignored) {
            }
        }
        if (proc != null && proc.isAlive()) {
            try {
                if (!proc.waitFor(350L, TimeUnit.MILLISECONDS)) {
                    close();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                close();
            }
        }
    }

    boolean isAlive() {
        synchronized (lifecycleLock) {
            return process != null && process.isAlive() && acpSessionId != null;
        }
    }

    String getRuntimeId() {
        synchronized (lifecycleLock) {
            return runtimeId;
        }
    }

    @Override
    public void close() {
        Process proc;
        BufferedWriter writer;
        BufferedReader reader;
        synchronized (lifecycleLock) {
            proc = this.process;
            writer = this.stdin;
            reader = this.stdout;
            this.process = null;
            this.stdin = null;
            this.stdout = null;
            this.acpSessionId = null;
            this.runtimeId = null;
            this.runtimeFingerprint = null;
            this.appliedModel = null;
        }
        if (writer != null) {
            try { writer.close(); } catch (IOException ignored) {}
        }
        if (reader != null) {
            try { reader.close(); } catch (IOException ignored) {}
        }
        if (proc != null) {
            proc.destroy();
            try {
                if (!proc.waitFor(1200L, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                proc.destroyForcibly();
            }
        }
    }

    private void ensureStarted(Map<String, Object> hydratedRuntime,
                               Path workspaceDir,
                               Path configDir,
                               String requestedModel) throws IOException {
        String fingerprint = buildFingerprint(hydratedRuntime, workspaceDir);
        synchronized (lifecycleLock) {
            if (process != null && process.isAlive() && acpSessionId != null && fingerprint.equals(runtimeFingerprint)) {
                return;
            }
        }
        close();

        String command = trimToNull(str(hydratedRuntime.get("command")));
        if (command == null) {
            throw new IOException("ACP runtime is missing executable command");
        }
        List<String> args = extractStringList(hydratedRuntime.get("args"));
        List<String> cmdLine = buildProcessCommandLine(command, args);

        ProcessBuilder pb = new ProcessBuilder(cmdLine);
        if (workspaceDir != null) {
            pb.directory(workspaceDir.toFile());
        }
        pb.redirectErrorStream(false);
        AcpProcessIsolationSupport.AcpIsolationPlan plan =
                AcpProcessIsolationSupport.applyToProcessBuilder(pb, hydratedRuntime, configDir);

        Process started = pb.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(started.getOutputStream(), StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8));
        startStderrDrain(started.getErrorStream());

        synchronized (lifecycleLock) {
            this.process = started;
            this.stdin = writer;
            this.stdout = reader;
            this.runtimeId = trimToNull(str(hydratedRuntime.get("id")));
            this.runtimeFingerprint = fingerprint;
            this.permissionMode = plan.getPermissionMode();
            this.appliedModel = null;
            this.stderrTail.setLength(0);
        }

        try {
            int initId = rpcIdGen.getAndIncrement();
            Map<String, Object> clientInfo = new LinkedHashMap<String, Object>();
            clientInfo.put("name", "ai4j-studio");
            clientInfo.put("version", AcpClientCatalog.resolveAi4jVersion());
            Map<String, Object> initParams = new LinkedHashMap<String, Object>();
            initParams.put("protocolVersion", Integer.valueOf(1));
            initParams.put("clientInfo", clientInfo);
            sendJsonRpc(initId, "initialize", initParams);
            ObjectNode initResp = readUntilResponse(initId, null, null, null, null);
            JsonNode agentInfo = initResp.path("result").path("agentInfo");
            if (agentInfo.isObject()) {
                this.lastAgentVersion = trimToNull(agentInfo.path("version").asText(null));
            }

            int sessReqId = rpcIdGen.getAndIncrement();
            Map<String, Object> sessParams = new LinkedHashMap<String, Object>();
            if (workspaceDir != null) {
                sessParams.put("cwd", workspaceDir.toAbsolutePath().normalize().toString());
            }
            sessParams.put("mcpServers", Collections.emptyList());
            sendJsonRpc(sessReqId, "session/new", sessParams);
            ObjectNode sessResp = readUntilResponse(sessReqId, null, null, null, null);
            JsonNode sessResult = sessResp.path("result");
            String sid = trimToNull(sessResult.path("sessionId").asText(null));
            RuntimeConnectivityProbeSupport.SessionModelMetadata meta =
                    RuntimeConnectivityProbeSupport.extractSessionModelsMetadata(sessResult);
            this.lastCurrentModelId = meta.currentModelId;
            this.lastModelConfigOptionId = meta.modelConfigOptionId;
            this.lastAvailableModels = meta.availableModels;
            synchronized (lifecycleLock) {
                this.acpSessionId = sid != null ? sid : ("acp-chat-" + UUID.randomUUID().toString().substring(0, 8));
            }
            String initialModel = trimToNull(requestedModel);
            if (initialModel == null) {
                initialModel = trimToNull(str(hydratedRuntime.get("model")));
            }
            if (initialModel != null && !initialModel.equals(this.lastCurrentModelId)) {
                trySetModel(initialModel);
            } else if (initialModel != null) {
                this.appliedModel = initialModel;
            }
        } catch (IOException ex) {
            close();
            throw decorateError(ex);
        }
    }

    private void trySetModel(String modelId) {
        if (modelId == null || acpSessionId == null) {
            return;
        }
        try {
            int reqId = rpcIdGen.getAndIncrement();
            Map<String, Object> params = new LinkedHashMap<String, Object>();
            params.put("sessionId", acpSessionId);
            params.put("modelId", modelId);
            params.put("model", modelId);
            sendJsonRpc(reqId, "session/set_model", params);
            readUntilResponse(reqId, null, null, null, null);
            appliedModel = modelId;
            return;
        } catch (IOException ignored) {
            // Fall through to session/set_config_option for newer ACP bridges
        }
        String cfgId = this.lastModelConfigOptionId != null ? this.lastModelConfigOptionId : "model";
        try {
            int reqId = rpcIdGen.getAndIncrement();
            Map<String, Object> params = new LinkedHashMap<String, Object>();
            params.put("sessionId", acpSessionId);
            params.put("configId", cfgId);
            params.put("value", modelId);
            sendJsonRpc(reqId, "session/set_config_option", params);
            readUntilResponse(reqId, null, null, null, null);
            appliedModel = modelId;
        } catch (IOException ignored) {
            appliedModel = modelId;
        }
    }

    private void sendJsonRpc(int id, String method, Map<String, Object> params) throws IOException {
        BufferedWriter writer;
        synchronized (lifecycleLock) {
            writer = this.stdin;
        }
        if (writer == null) {
            throw new IOException("ACP process stdin is closed");
        }
        Map<String, Object> frame = new LinkedHashMap<String, Object>();
        frame.put("jsonrpc", "2.0");
        frame.put("id", Integer.valueOf(id));
        frame.put("method", method);
        frame.put("params", params);
        writer.write(CliJson.toJson(frame));
        writer.write("\n");
        writer.flush();
    }

    private void sendJsonRpcResult(JsonNode reqIdNode, Map<String, Object> result) throws IOException {
        BufferedWriter writer;
        synchronized (lifecycleLock) {
            writer = this.stdin;
        }
        if (writer == null) {
            return;
        }
        Map<String, Object> frame = new LinkedHashMap<String, Object>();
        frame.put("jsonrpc", "2.0");
        if (reqIdNode.isIntegralNumber()) {
            frame.put("id", Long.valueOf(reqIdNode.asLong()));
        } else {
            frame.put("id", reqIdNode.asText());
        }
        frame.put("result", result);
        writer.write(CliJson.toJson(frame));
        writer.write("\n");
        writer.flush();
    }

    private ObjectNode readUntilResponse(int expectedId,
                                         StringBuilder collectedText,
                                         StringBuilder collectedThinking,
                                         Map<String, String> activeToolIds,
                                         StreamListener listener) throws IOException {
        BufferedReader reader;
        synchronized (lifecycleLock) {
            reader = this.stdout;
        }
        if (reader == null) {
            throw new IOException("ACP process stdout is closed");
        }
        String line;
        while ((line = reader.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) {
                continue;
            }
            ObjectNode msg = CliJson.parseObjectOrNull(trimmed);
            if (msg == null) {
                continue;
            }
            String method = msg.path("method").asText("");
            if ("session/update".equals(method)) {
                handleSessionUpdate(msg.path("params").path("update"), collectedText, collectedThinking, activeToolIds, listener);
                continue;
            }
            if ("session/request_permission".equals(method) && msg.has("id")) {
                handlePermissionRequest(msg);
                continue;
            }
            if (msg.has("id") && msg.get("id").asInt(-1) == expectedId) {
                if (msg.has("error") && !msg.get("error").isNull()) {
                    String errMsg = msg.path("error").path("message").asText(msg.path("error").toString());
                    throw new IOException("ACP RPC error: " + errMsg);
                }
                return msg;
            }
        }
        throw new IOException("ACP process exited before responding to request #" + expectedId);
    }

    private void handleSessionUpdate(JsonNode update,
                                     StringBuilder collectedText,
                                     StringBuilder collectedThinking,
                                     Map<String, String> activeToolIds,
                                     StreamListener listener) {
        if (update == null || update.isMissingNode() || update.isNull()) {
            return;
        }
        String updateType = update.path("sessionUpdate").asText("").toLowerCase(Locale.ROOT);
        if (updateType.contains("thought") || updateType.contains("reasoning")) {
            String thought = extractContentText(update);
            if (!thought.isEmpty()) {
                if (collectedThinking != null) collectedThinking.append(thought);
                if (listener != null) listener.onThinkingDelta(thought);
            }
            return;
        }
        if (updateType.contains("tool")) {
            String rawCallId = trimToNull(update.path("toolCallId").asText(null));
            String title = trimToNull(update.path("title").asText(null));
            String kind = trimToNull(update.path("kind").asText(null));
            String status = update.path("status").asText("").toLowerCase(Locale.ROOT);
            String callId = rawCallId != null ? rawCallId : ("acp-tool-" + (title != null ? Math.abs(title.hashCode()) : 1));
            boolean isFinished = "completed".equals(status) || "done".equals(status) || "failed".equals(status) || "error".equals(status);
            if (!isFinished) {
                if (activeToolIds != null && !activeToolIds.containsKey(callId)) {
                    activeToolIds.put(callId, title != null ? title : (kind != null ? kind : "tool"));
                    if (listener != null) {
                        listener.onToolStart(callId, kind != null ? kind : "Tool", title != null ? title : callId, null);
                    }
                }
            } else {
                String outText = extractContentText(update);
                if (outText.isEmpty()) {
                    outText = update.path("rawOutput").asText("");
                }
                if (activeToolIds != null) {
                    activeToolIds.remove(callId);
                }
                boolean failed = "failed".equals(status) || "error".equals(status);
                if (listener != null) {
                    listener.onToolFinish(callId, title != null ? title : (failed ? "Failed" : "Done"), outText, failed);
                }
            }
            return;
        }
        String text = extractContentText(update);
        if (!text.isEmpty()) {
            if (collectedText != null) collectedText.append(text);
            if (listener != null) listener.onTextDelta(text);
        }
    }

    private void handlePermissionRequest(ObjectNode req) throws IOException {
        JsonNode options = req.path("params").path("options");
        String chosenOptionId = null;
        boolean reject = "read-only".equalsIgnoreCase(permissionMode);
        if (options.isArray()) {
            for (JsonNode opt : options) {
                String kind = opt.path("kind").asText("").toLowerCase(Locale.ROOT);
                String optId = trimToNull(opt.path("optionId").asText(null));
                if (optId == null) continue;
                if (reject && kind.contains("reject")) {
                    chosenOptionId = optId;
                    break;
                }
                if (!reject && (kind.contains("allow_once") || kind.contains("allow_always") || kind.contains("allow"))) {
                    chosenOptionId = optId;
                    break;
                }
            }
            if (chosenOptionId == null && options.size() > 0) {
                chosenOptionId = trimToNull(options.get(0).path("optionId").asText(null));
            }
        }
        Map<String, Object> outcome = new LinkedHashMap<String, Object>();
        if (chosenOptionId != null) {
            outcome.put("outcome", "selected");
            outcome.put("optionId", chosenOptionId);
        } else {
            outcome.put("outcome", "cancelled");
        }
        sendJsonRpcResult(req.get("id"), Collections.<String, Object>singletonMap("outcome", outcome));
    }

    private List<String> buildProcessCommandLine(String command, List<String> args) {
        Path resolved = pathResolver.resolve(command);
        String executable = resolved != null ? resolved.toAbsolutePath().normalize().toString() : command;
        String lower = executable.toLowerCase(Locale.ROOT);
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> cmd = new ArrayList<String>();
        if (windows && (lower.endsWith(".cmd") || lower.endsWith(".bat"))) {
            cmd.add("cmd.exe");
            cmd.add("/d");
            cmd.add("/c");
            cmd.add("call");
            cmd.add(executable);
        } else if (windows && lower.endsWith(".ps1")) {
            cmd.add("powershell.exe");
            cmd.add("-NoProfile");
            cmd.add("-NonInteractive");
            cmd.add("-ExecutionPolicy");
            cmd.add("Bypass");
            cmd.add("-File");
            cmd.add(executable);
        } else {
            cmd.add(executable);
        }
        if (args != null) {
            cmd.addAll(args);
        }
        return cmd;
    }

    private void startStderrDrain(final InputStream errStream) {
        if (errStream == null) return;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(errStream, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        synchronized (lifecycleLock) {
                            if (stderrTail.length() > 1500) {
                                stderrTail.delete(0, stderrTail.length() - 1000);
                            }
                            stderrTail.append(line).append('\n');
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        }, "ai4j-acp-chat-stderr");
        t.setDaemon(true);
        t.start();
    }

    private IOException decorateError(IOException ex) {
        String tail;
        synchronized (lifecycleLock) {
            tail = stderrTail.toString().trim();
        }
        if (tail.isEmpty()) {
            return ex;
        }
        return new IOException(ex.getMessage() + " (stderr: " + (tail.length() > 300 ? tail.substring(tail.length() - 300) : tail) + ")", ex);
    }

    private static String extractContentText(JsonNode update) {
        JsonNode content = update.path("content");
        if (content.isObject()) {
            String t = content.path("text").asText("");
            if (!t.isEmpty()) return t;
        } else if (content.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode item : content) {
                String t = item.path("text").asText("");
                if (t.isEmpty()) t = item.path("content").path("text").asText("");
                if (!t.isEmpty()) sb.append(t);
            }
            if (sb.length() > 0) return sb.toString();
        }
        return update.path("text").asText("");
    }

    private static String buildFingerprint(Map<String, Object> rt, Path workspaceDir) {
        StringBuilder sb = new StringBuilder();
        sb.append(str(rt.get("id"))).append('|')
                .append(str(rt.get("command"))).append('|')
                .append(extractStringList(rt.get("args"))).append('|')
                .append(str(rt.get("isolationMode"))).append('|')
                .append(str(rt.get("authMode"))).append('|')
                .append(str(rt.get("permissionMode"))).append('|')
                .append(workspaceDir == null ? "" : workspaceDir.toAbsolutePath().normalize().toString());
        return sb.toString();
    }

    private static List<String> extractStringList(Object raw) {
        if (!(raw instanceof List)) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (Object item : (List<?>) raw) {
            String s = trimToNull(str(item));
            if (s != null) {
                out.add(s);
            }
        }
        return out;
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
