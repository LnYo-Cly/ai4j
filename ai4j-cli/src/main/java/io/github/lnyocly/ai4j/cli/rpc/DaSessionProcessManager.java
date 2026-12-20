package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Controlled lifecycle and loopback proxy manager for {@code do-anything} ({@code da})
 * interactive sessions and {@code da session preview-bridge} children.
 *
 * <p>Security invariants:</p>
 * <ul>
 *   <li>Every preview-bridge endpoint is validated loopback-only ({@code 127.0.0.1} /
 *       {@code ::1} / {@code localhost}); redirects and non-loopback hosts are rejected.</li>
 *   <li>The preview-bridge Bearer token lives strictly in process memory inside
 *       {@link ManagedBridge} and is scrubbed from every response, error message, and
 *       upstream payload before it reaches HTTP callers.</li>
 *   <li>Human mouse/keyboard forwarding is rejected unless the session explicitly reports
 *       {@code paused_for_human == true}.</li>
 *   <li>Exports are confined to the workspace root with traversal, absolute-path, and
 *       symlink-escape rejection.</li>
 *   <li>Managed child processes are destroyed on stop, idle timeout, failed handshake, and
 *       {@link #close()}.</li>
 * </ul>
 *
 * <p>When {@code LnYo-Cly/do-anything#191} ships {@code da session daemon}, a
 * {@link SessionDaemonAdapter} can be injected via {@link #setSessionDaemonAdapter} to attach
 * bridges without spawning a per-session child process.</p>
 */
final class DaSessionProcessManager implements Closeable {

    static final String BACKEND_MANAGED_PROCESS = "managed-process";
    static final String BACKEND_SESSION_DAEMON = "session-daemon";

    private static final int MAX_HANDSHAKE_BYTES = 64 * 1024;
    private static final int MAX_INPUT_EVENT_CHARS = 64 * 1024;
    private static final int MAX_QUEUED_PROCESS_LINES = 512;
    private static final int LIST_TIMEOUT_SECONDS = 15;
    private static final int EXPORT_TIMEOUT_SECONDS = 60;
    private static final int DEFAULT_HANDSHAKE_TIMEOUT_MS = 10000;
    private static final long DEFAULT_IDLE_TIMEOUT_MS = 30L * 60L * 1000L;

    /** Testable abstraction over a long-lived preview-bridge child process. */
    interface BridgeProcessHandle {
        boolean isAlive();

        void destroy();

        List<String> drainLines();

        Integer exitCode();
    }

    interface BridgeProcessLauncher {
        BridgeProcessHandle launch(List<String> command, Path workDir, Map<String, String> env) throws IOException;
    }

    /**
     * Adapter seam for {@code LnYo-Cly/do-anything#191} ({@code da session daemon}).
     * Implementations own bridge lifecycle and must return loopback-only handshakes.
     */
    interface SessionDaemonAdapter {
        boolean isAvailable();

        DaSessionBridgeSupport.BridgeHandshake attach(Path workspace, String sessionId,
                                                      boolean privacyMode, boolean suppressRecording)
                throws IOException;

        void detach(Path workspace, String sessionId);
    }

    private static final class ManagedBridge {
        final Path workspace;
        final String sessionId;
        final String backend;
        final String baseUrl;
        final String token;
        final BridgeProcessHandle process;
        final AtomicLong lastAccessedAtMs = new AtomicLong();
        volatile boolean privacyMode;
        volatile boolean suppressRecording;
        volatile Boolean pausedForHuman;

        ManagedBridge(Path workspace, String sessionId, String backend,
                      DaSessionBridgeSupport.BridgeHandshake handshake, BridgeProcessHandle process,
                      boolean privacyMode, boolean suppressRecording) {
            this.workspace = workspace;
            this.sessionId = sessionId;
            this.backend = backend;
            this.baseUrl = handshake.baseUrl;
            this.token = handshake.token;
            this.process = process;
            this.lastAccessedAtMs.set(System.currentTimeMillis());
            this.privacyMode = privacyMode;
            this.suppressRecording = suppressRecording;
        }

        void touch() {
            lastAccessedAtMs.set(System.currentTimeMillis());
        }
    }

    private final String binaryOverride;
    private final String sessionDaemonEndpoint;
    private final DoAnythingRunner.CommandExecutor commandExecutor;
    private final BridgeProcessLauncher processLauncher;
    private final long handshakeTimeoutMs;
    private final long idleTimeoutMs;
    private final ScheduledExecutorService idleSweeper;
    private final ConcurrentMap<String, ManagedBridge> bridges = new ConcurrentHashMap<String, ManagedBridge>();
    private final ConcurrentMap<String, Object> bridgeLocks = new ConcurrentHashMap<String, Object>();
    private volatile SessionDaemonAdapter sessionDaemonAdapter;

    DaSessionProcessManager(Map<String, String> env, String binaryOverride) {
        this(env, binaryOverride, DoAnythingRunner.defaultProcessExecutor(), defaultProcessLauncher(),
                DEFAULT_HANDSHAKE_TIMEOUT_MS, DEFAULT_IDLE_TIMEOUT_MS);
    }

    DaSessionProcessManager(Map<String, String> env,
                            String binaryOverride,
                            DoAnythingRunner.CommandExecutor commandExecutor,
                            BridgeProcessLauncher processLauncher,
                            long handshakeTimeoutMs,
                            long idleTimeoutMs) {
        this.binaryOverride = DaSessionBridgeSupport.trimToNull(binaryOverride);
        this.sessionDaemonEndpoint = env == null ? null
                : DaSessionBridgeSupport.trimToNull(env.get("DA_SESSION_DAEMON"));
        this.commandExecutor = commandExecutor == null ? DoAnythingRunner.defaultProcessExecutor() : commandExecutor;
        this.processLauncher = processLauncher == null ? defaultProcessLauncher() : processLauncher;
        this.handshakeTimeoutMs = handshakeTimeoutMs > 0L ? handshakeTimeoutMs : DEFAULT_HANDSHAKE_TIMEOUT_MS;
        this.idleTimeoutMs = idleTimeoutMs > 0L ? idleTimeoutMs : DEFAULT_IDLE_TIMEOUT_MS;
        if (this.idleTimeoutMs < Long.MAX_VALUE) {
            final long interval = Math.max(1000L, Math.min(60000L, this.idleTimeoutMs / 2L));
            this.idleSweeper = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable runnable) {
                    Thread t = new Thread(runnable, "ai4j-da-session-idle-sweeper");
                    t.setDaemon(true);
                    return t;
                }
            });
            this.idleSweeper.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    try {
                        sweepIdleBridges(System.currentTimeMillis());
                    } catch (RuntimeException ignored) {
                    }
                }
            }, interval, interval, TimeUnit.MILLISECONDS);
        } else {
            this.idleSweeper = null;
        }
    }

    void setSessionDaemonAdapter(SessionDaemonAdapter adapter) {
        this.sessionDaemonAdapter = adapter;
    }

    String getBackendMode() {
        SessionDaemonAdapter adapter = this.sessionDaemonAdapter;
        return adapter != null && adapter.isAvailable() ? BACKEND_SESSION_DAEMON : BACKEND_MANAGED_PROCESS;
    }

    /** Configured future {@code DA_SESSION_DAEMON} endpoint, exposed for adapter implementations. */
    String getSessionDaemonEndpoint() {
        return sessionDaemonEndpoint;
    }

    Map<String, Object> listSessions(Path workspacePath) {
        Path ws = DaSessionBridgeSupport.normalizeWorkspace(workspacePath);
        List<Map<String, Object>> sessions = loadSessions(ws);
        Map<String, Map<String, Object>> byId = new LinkedHashMap<String, Map<String, Object>>();
        for (Map<String, Object> rec : sessions) {
            Object id = rec.get("session_id");
            if (id != null) {
                byId.put(String.valueOf(id), rec);
            }
        }
        String wsPrefix = ws.toString() + "\u0000";
        for (Map.Entry<String, ManagedBridge> entry : bridges.entrySet()) {
            if (!entry.getKey().startsWith(wsPrefix)) {
                continue;
            }
            ManagedBridge bridge = entry.getValue();
            if (!isBridgeAlive(bridge)) {
                if (bridges.remove(entry.getKey(), bridge)) {
                    destroyBridge(bridge);
                }
                continue;
            }
            Map<String, Object> rec = byId.get(bridge.sessionId);
            if (rec == null) {
                rec = new LinkedHashMap<String, Object>();
                rec.put("session_id", bridge.sessionId);
                rec.put("url", null);
                rec.put("paused_for_human", Boolean.valueOf(Boolean.TRUE.equals(bridge.pausedForHuman)));
                rec.put("preview_available", Boolean.valueOf(
                        DaSessionPreviewStore.hasPreviewPng(ws, bridge.sessionId)));
                byId.put(bridge.sessionId, rec);
            }
            applyManagedBridge(rec, ws, bridge);
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("ok", Boolean.TRUE);
        payload.put("workspace", ws.toString());
        payload.put("backend", getBackendMode());
        payload.put("sessions", new ArrayList<Map<String, Object>>(byId.values()));
        return payload;
    }

    Map<String, Object> startBridge(Path workspacePath, String sessionId,
                                    boolean privacyMode, boolean suppressRecording) {
        Path ws = DaSessionBridgeSupport.normalizeWorkspace(workspacePath);
        String id = DaSessionBridgeSupport.validateSessionId(sessionId);
        String key = bridgeKey(ws, id);
        synchronized (lockFor(key)) {
            ManagedBridge existing = bridges.get(key);
            if (existing != null) {
                if (isBridgeAlive(existing)) {
                    existing.touch();
                    return buildStatusPayload(ws, id, existing);
                }
                bridges.remove(key, existing);
                destroyBridge(existing);
            }
            SessionDaemonAdapter adapter = this.sessionDaemonAdapter;
            DaSessionBridgeSupport.BridgeHandshake handshake;
            BridgeProcessHandle handle = null;
            String backend;
            if (adapter != null && adapter.isAvailable()) {
                try {
                    handshake = adapter.attach(ws, id, privacyMode, suppressRecording);
                } catch (IOException ex) {
                    throw new DaSessionException(502, "BRIDGE_START_FAILED",
                            "Failed to attach da session daemon bridge: "
                                    + DaSessionBridgeSupport.safeMessage(ex));
                }
                if (handshake == null || DaSessionBridgeSupport.trimToNull(handshake.token) == null) {
                    throw new DaSessionException(502, "BRIDGE_HANDSHAKE_INVALID",
                            "da session daemon did not return a valid bridge handshake");
                }
                handshake = new DaSessionBridgeSupport.BridgeHandshake(
                        DaSessionBridgeSupport.validateLoopbackBaseUrl(handshake.baseUrl), handshake.token);
                backend = BACKEND_SESSION_DAEMON;
            } else {
                handle = launchPreviewBridge(ws, id, privacyMode, suppressRecording);
                try {
                    handshake = awaitHandshake(ws, id, handle);
                } catch (RuntimeException ex) {
                    destroyQuietly(handle);
                    throw ex;
                }
                backend = BACKEND_MANAGED_PROCESS;
            }
            ManagedBridge bridge = new ManagedBridge(ws, id, backend, handshake, handle,
                    privacyMode, suppressRecording);
            bridges.put(key, bridge);
            return buildStatusPayload(ws, id, bridge);
        }
    }

    Map<String, Object> stopBridge(Path workspacePath, String sessionId) {
        Path ws = DaSessionBridgeSupport.normalizeWorkspace(workspacePath);
        String id = DaSessionBridgeSupport.validateSessionId(sessionId);
        String key = bridgeKey(ws, id);
        synchronized (lockFor(key)) {
            ManagedBridge bridge = bridges.remove(key);
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("ok", Boolean.TRUE);
            payload.put("session_id", id);
            payload.put("stopped", Boolean.valueOf(bridge != null));
            payload.put("bridge_attached", Boolean.FALSE);
            if (bridge != null) {
                destroyBridge(bridge);
            }
            return payload;
        }
    }

    Map<String, Object> status(Path workspacePath, String sessionId) {
        Path ws = DaSessionBridgeSupport.normalizeWorkspace(workspacePath);
        String id = DaSessionBridgeSupport.validateSessionId(sessionId);
        String key = bridgeKey(ws, id);
        ManagedBridge bridge = bridges.get(key);
        if (bridge != null && !isBridgeAlive(bridge)) {
            if (bridges.remove(key, bridge)) {
                destroyBridge(bridge);
            }
            bridge = null;
        }
        return buildStatusPayload(ws, id, bridge);
    }

    Map<String, Object> pause(Path workspacePath, String sessionId,
                              Boolean privacyMode, Boolean suppressRecording) {
        return pauseOrResume(workspacePath, sessionId, true, privacyMode, suppressRecording);
    }

    Map<String, Object> resume(Path workspacePath, String sessionId,
                               Boolean privacyMode, Boolean suppressRecording) {
        return pauseOrResume(workspacePath, sessionId, false, privacyMode, suppressRecording);
    }

    private Map<String, Object> pauseOrResume(Path workspacePath, String sessionId, boolean pause,
                                              Boolean privacyMode, Boolean suppressRecording) {
        Path ws = DaSessionBridgeSupport.normalizeWorkspace(workspacePath);
        String id = DaSessionBridgeSupport.validateSessionId(sessionId);
        String key = bridgeKey(ws, id);
        synchronized (lockFor(key)) {
            ManagedBridge bridge = bridges.get(key);
            if (bridge == null || !isBridgeAlive(bridge)) {
                throw new DaSessionException(409, "BRIDGE_NOT_ATTACHED",
                        "preview-bridge is not attached for session " + id);
            }
            bridge.touch();
            Map<String, Object> requestBody = new LinkedHashMap<String, Object>();
            if (privacyMode != null) {
                requestBody.put("privacy_mode", privacyMode);
            }
            if (suppressRecording != null) {
                requestBody.put("suppress_recording", suppressRecording);
            }
            Map<String, Object> upstream = DaSessionBridgeHttpClient.post(
                    bridge.baseUrl, bridge.token, pause ? "/pause" : "/resume", requestBody);
            bridge.pausedForHuman = Boolean.valueOf(pause);
            Boolean upstreamPrivacy = DaSessionBridgeSupport.booleanField(upstream,
                    "privacy_mode", "privacyMode");
            Boolean upstreamSuppress = DaSessionBridgeSupport.booleanField(upstream,
                    "suppress_recording", "suppressRecording");
            if (upstreamPrivacy != null) {
                bridge.privacyMode = upstreamPrivacy.booleanValue();
            } else if (privacyMode != null) {
                bridge.privacyMode = privacyMode.booleanValue();
            }
            if (upstreamSuppress != null) {
                bridge.suppressRecording = upstreamSuppress.booleanValue();
            } else if (suppressRecording != null) {
                bridge.suppressRecording = suppressRecording.booleanValue();
            }
            return buildStatusPayload(ws, id, bridge);
        }
    }

    Map<String, Object> forwardInput(Path workspacePath, String sessionId, ObjectNode eventBody) {
        Path ws = DaSessionBridgeSupport.normalizeWorkspace(workspacePath);
        String id = DaSessionBridgeSupport.validateSessionId(sessionId);
        if (eventBody == null || eventBody.size() == 0) {
            throw new DaSessionException(400, "INVALID_INPUT_EVENT", "Input event body is required");
        }
        JsonNode typeNode = eventBody.get("type");
        if (typeNode == null || !typeNode.isTextual()) {
            throw new DaSessionException(400, "INVALID_INPUT_EVENT",
                    "Input event requires a non-empty string `type`");
        }
        String eventType = typeNode.asText() == null ? "" : typeNode.asText().trim();
        if (!java.util.regex.Pattern.matches("^[A-Za-z][A-Za-z0-9._-]{0,63}$", eventType)) {
            throw new DaSessionException(400, "INVALID_INPUT_EVENT",
                    "Input event `type` must match [A-Za-z][A-Za-z0-9._-]{0,63}");
        }
        String key = bridgeKey(ws, id);
        synchronized (lockFor(key)) {
            ManagedBridge bridge = bridges.get(key);
            if (bridge == null || !isBridgeAlive(bridge)) {
                throw new DaSessionException(409, "BRIDGE_NOT_ATTACHED",
                        "preview-bridge is not attached for session " + id);
            }
            bridge.touch();
            Boolean paused = bridge.pausedForHuman;
            Map<String, Object> upstreamStatus;
            try {
                upstreamStatus = DaSessionBridgeSupport.sanitizeMap(
                        DaSessionBridgeHttpClient.status(bridge.baseUrl, bridge.token), bridge.token);
            } catch (DaSessionException ex) {
                throw new DaSessionException(502, "BRIDGE_STATUS_UNAVAILABLE",
                        "Unable to confirm paused_for_human before forwarding input: "
                                + DaSessionBridgeSupport.scrubSecret(
                                DaSessionBridgeSupport.safeMessage(ex), bridge.token));
            }
            Boolean reported = DaSessionBridgeSupport.booleanField(upstreamStatus,
                    "paused_for_human", "pausedForHuman", "paused");
            if (reported != null) {
                paused = reported;
                bridge.pausedForHuman = reported;
            }
            if (!Boolean.TRUE.equals(paused)) {
                throw new DaSessionException(409, "SESSION_NOT_PAUSED_FOR_HUMAN",
                        "Human input forwarding is only allowed while paused_for_human is true");
            }
            Map<String, Object> event = CliJson.toPlainMap(eventBody);
            if (CliJson.toJson(event).length() > MAX_INPUT_EVENT_CHARS) {
                throw new DaSessionException(413, "INPUT_EVENT_TOO_LARGE",
                        "Input event payload exceeds " + MAX_INPUT_EVENT_CHARS + " characters");
            }
            Map<String, Object> upstream = DaSessionBridgeHttpClient.post(
                    bridge.baseUrl, bridge.token, "/input", event);
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("ok", Boolean.TRUE);
            payload.put("session_id", id);
            payload.put("forwarded", Boolean.TRUE);
            payload.put("paused_for_human", Boolean.TRUE);
            payload.put("upstream", upstream);
            return payload;
        }
    }

    Map<String, Object> preview(Path workspacePath, String sessionId) {
        Path ws = DaSessionBridgeSupport.normalizeWorkspace(workspacePath);
        String id = DaSessionBridgeSupport.validateSessionId(sessionId);
        DaSessionPreviewStore.PreviewFiles files = DaSessionPreviewStore.resolvePreviewFiles(
                ws, id, activeToken(ws, id));
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("ok", Boolean.TRUE);
        payload.put("session_id", id);
        payload.put("frame_available", Boolean.valueOf(files.pngPath != null));
        payload.put("meta_available", Boolean.valueOf(files.meta != null));
        payload.put("available", Boolean.valueOf(files.pngPath != null || files.meta != null));
        payload.put("meta", files.meta);
        return payload;
    }

    Map<String, Object> frame(Path workspacePath, String sessionId) {
        Path ws = DaSessionBridgeSupport.normalizeWorkspace(workspacePath);
        String id = DaSessionBridgeSupport.validateSessionId(sessionId);
        DaSessionPreviewStore.PreviewFiles files = DaSessionPreviewStore.resolvePreviewFiles(
                ws, id, activeToken(ws, id));
        if (files.pngPath == null) {
            throw new DaSessionException(404, "PREVIEW_FRAME_UNAVAILABLE",
                    "No sanitized preview.png is available for session " + id);
        }
        byte[] bytes = DaSessionPreviewStore.readFrameBytes(files.pngPath);
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("ok", Boolean.TRUE);
        payload.put("session_id", id);
        payload.put("content_type", "image/png");
        payload.put("png_base64", Base64.getEncoder().encodeToString(bytes));
        payload.put("meta", files.meta);
        return payload;
    }

    Map<String, Object> exportSession(Path workspacePath, String sessionId, String rawPath, boolean overwrite) {
        Path ws = DaSessionBridgeSupport.normalizeWorkspace(workspacePath);
        String id = DaSessionBridgeSupport.validateSessionId(sessionId);
        Path target = DaSessionPreviewStore.resolveExportPath(ws, id, rawPath);
        if (Files.exists(target) && !overwrite) {
            throw new DaSessionException(409, "EXPORT_TARGET_EXISTS",
                    "Export target already exists; pass overwrite=true to replace it");
        }
        if (Files.isSymbolicLink(target)) {
            throw new DaSessionException(400, "INVALID_EXPORT_PATH",
                    "Export target must not be a symbolic link");
        }
        Path parent = target.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException ex) {
            throw new DaSessionException(500, "EXPORT_FAILED",
                    "Failed to create export directory: " + DaSessionBridgeSupport.safeMessage(ex));
        }
        DaSessionPreviewStore.verifyContainedRealPath(ws, parent);
        if (Files.isSymbolicLink(target)) {
            throw new DaSessionException(400, "INVALID_EXPORT_PATH",
                    "Export target must not be a symbolic link");
        }
        String relative = ws.relativize(target).toString().replace('\\', '/');
        String bin = DoAnythingRunner.resolveBinary(binaryOverride);
        List<String> command = new ArrayList<String>();
        command.add(bin);
        command.add("--output");
        command.add("json");
        command.add("session");
        command.add("export");
        command.add(id);
        command.add("-o");
        command.add(relative);
        DoAnythingRunner.CommandOutcome outcome = commandExecutor.execute(
                command, ws, Collections.<String, String>emptyMap(), EXPORT_TIMEOUT_SECONDS);
        String token = activeToken(ws, id);
        if (outcome == null || outcome.timedOut || outcome.exitCode != 0) {
            String detail = outcome == null ? "no result"
                    : (outcome.timedOut ? "timed out" : "exit=" + outcome.exitCode);
            String scrubbed = outcome == null ? ""
                    : DaSessionBridgeSupport.scrubSecret(
                    DaSessionBridgeSupport.truncate(outcome.output, 240), token);
            throw new DaSessionException(502, "EXPORT_FAILED",
                    "da session export failed (" + detail + ")" + (scrubbed.isEmpty() ? "" : ": " + scrubbed));
        }
        if (!Files.isRegularFile(target)) {
            throw new DaSessionException(502, "EXPORT_OUTPUT_MISSING",
                    "da session export reported success but did not write the target file");
        }
        long bytes;
        try {
            bytes = Files.size(target);
        } catch (IOException ex) {
            bytes = 0L;
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("ok", Boolean.TRUE);
        payload.put("session_id", id);
        payload.put("path", relative);
        payload.put("exported", Boolean.TRUE);
        payload.put("bytes", Long.valueOf(bytes));
        payload.put("tokens_used", Integer.valueOf(0));
        return payload;
    }

    void sweepIdleBridges(long nowMs) {
        for (Map.Entry<String, ManagedBridge> entry : bridges.entrySet()) {
            ManagedBridge bridge = entry.getValue();
            if (nowMs - bridge.lastAccessedAtMs.get() >= idleTimeoutMs) {
                if (bridges.remove(entry.getKey(), bridge)) {
                    destroyBridge(bridge);
                }
            }
        }
    }

    @Override
    public void close() {
        if (idleSweeper != null) {
            idleSweeper.shutdownNow();
        }
        List<ManagedBridge> remaining = new ArrayList<ManagedBridge>(bridges.values());
        bridges.clear();
        for (ManagedBridge bridge : remaining) {
            destroyBridge(bridge);
        }
        bridgeLocks.clear();
    }

    private List<Map<String, Object>> loadSessions(Path ws) {
        return DaSessionCatalog.loadSessions(ws, commandExecutor, binaryOverride);
    }

    private Map<String, Object> buildStatusPayload(Path ws, String sessionId, ManagedBridge bridge) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("ok", Boolean.TRUE);
        payload.put("session_id", sessionId);
        if (bridge == null) {
            Map<String, Object> rec = findSession(ws, sessionId);
            payload.put("bridge_attached", rec == null ? Boolean.FALSE : rec.get("bridge_attached"));
            payload.put("bridge_ready", Boolean.FALSE);
            payload.put("managed", Boolean.FALSE);
            payload.put("known", Boolean.valueOf(rec != null));
            payload.put("url", rec == null ? null : rec.get("url"));
            payload.put("paused_for_human", rec == null ? Boolean.FALSE : rec.get("paused_for_human"));
            payload.put("privacy_mode", Boolean.FALSE);
            payload.put("suppress_recording", Boolean.FALSE);
            payload.put("backend", getBackendMode());
            return payload;
        }
        bridge.touch();
        Map<String, Object> upstream = null;
        String statusError = null;
        try {
            upstream = DaSessionBridgeSupport.sanitizeMap(
                    DaSessionBridgeHttpClient.status(bridge.baseUrl, bridge.token), bridge.token);
        } catch (DaSessionException ex) {
            statusError = DaSessionBridgeSupport.scrubSecret(
                    DaSessionBridgeSupport.safeMessage(ex), bridge.token);
        }
        Boolean paused = bridge.pausedForHuman;
        String url = null;
        if (upstream != null) {
            Boolean reported = DaSessionBridgeSupport.booleanField(upstream,
                    "paused_for_human", "pausedForHuman", "paused");
            if (reported != null) {
                paused = reported;
                bridge.pausedForHuman = reported;
            }
            url = DaSessionBridgeSupport.textField(upstream,
                    "url", "current_url", "currentUrl", "page_url", "pageUrl");
            Boolean upstreamPrivacy = DaSessionBridgeSupport.booleanField(upstream,
                    "privacy_mode", "privacyMode");
            if (upstreamPrivacy != null) {
                bridge.privacyMode = upstreamPrivacy.booleanValue();
            }
            Boolean upstreamSuppress = DaSessionBridgeSupport.booleanField(upstream,
                    "suppress_recording", "suppressRecording");
            if (upstreamSuppress != null) {
                bridge.suppressRecording = upstreamSuppress.booleanValue();
            }
        }
        payload.put("bridge_attached", Boolean.TRUE);
        payload.put("bridge_ready", Boolean.valueOf(isBridgeAlive(bridge)));
        payload.put("managed", Boolean.valueOf(BACKEND_MANAGED_PROCESS.equals(bridge.backend)));
        payload.put("known", Boolean.TRUE);
        payload.put("url", url);
        payload.put("paused_for_human", paused == null ? Boolean.FALSE : paused);
        payload.put("privacy_mode", Boolean.valueOf(bridge.privacyMode));
        payload.put("suppress_recording", Boolean.valueOf(bridge.suppressRecording));
        payload.put("backend", bridge.backend);
        if (upstream != null) {
            payload.put("status", upstream);
        }
        if (statusError != null) {
            payload.put("status_error", statusError);
        }
        return payload;
    }

    private void applyManagedBridge(Map<String, Object> rec, Path ws, ManagedBridge bridge) {
        bridge.touch();
        rec.put("bridge_attached", Boolean.TRUE);
        rec.put("bridge_ready", Boolean.valueOf(isBridgeAlive(bridge)));
        rec.put("managed", Boolean.valueOf(BACKEND_MANAGED_PROCESS.equals(bridge.backend)));
        rec.put("privacy_mode", Boolean.valueOf(bridge.privacyMode));
        rec.put("suppress_recording", Boolean.valueOf(bridge.suppressRecording));
        Boolean paused = bridge.pausedForHuman;
        try {
            Map<String, Object> upstream = DaSessionBridgeSupport.sanitizeMap(
                    DaSessionBridgeHttpClient.status(bridge.baseUrl, bridge.token), bridge.token);
            Boolean reported = DaSessionBridgeSupport.booleanField(upstream,
                    "paused_for_human", "pausedForHuman", "paused");
            if (reported != null) {
                paused = reported;
                bridge.pausedForHuman = reported;
            }
            String url = DaSessionBridgeSupport.textField(upstream,
                    "url", "current_url", "currentUrl", "page_url", "pageUrl");
            if (url != null) {
                rec.put("url", url);
            }
        } catch (DaSessionException ignored) {
        }
        if (paused != null) {
            rec.put("paused_for_human", paused);
        }
        rec.put("preview_available", Boolean.valueOf(
                DaSessionPreviewStore.hasPreviewPng(ws, bridge.sessionId)));
    }

    private Map<String, Object> findSession(Path ws, String sessionId) {
        for (Map<String, Object> rec : loadSessions(ws)) {
            if (sessionId.equals(rec.get("session_id"))) {
                return rec;
            }
        }
        return null;
    }

    private BridgeProcessHandle launchPreviewBridge(Path ws, String sessionId,
                                                    boolean privacyMode, boolean suppressRecording) {
        List<String> command = new ArrayList<String>();
        command.add(DoAnythingRunner.resolveBinary(binaryOverride));
        command.add("--output");
        command.add("json");
        command.add("session");
        command.add("preview-bridge");
        command.add(sessionId);
        if (privacyMode) {
            command.add("--privacy-mode");
        }
        if (suppressRecording) {
            command.add("--suppress-recording");
        }
        try {
            return processLauncher.launch(command, ws, Collections.<String, String>emptyMap());
        } catch (IOException ex) {
            throw new DaSessionException(503, "DA_BINARY_UNAVAILABLE",
                    "Unable to start `da session preview-bridge`: "
                            + DaSessionBridgeSupport.safeMessage(ex));
        }
    }

    private DaSessionBridgeSupport.BridgeHandshake awaitHandshake(Path ws, String sessionId,
                                                                  BridgeProcessHandle handle) {
        return DaSessionBridgeProcessSupport.awaitHandshake(ws, sessionId, handle, handshakeTimeoutMs);
    }

    private boolean isBridgeAlive(ManagedBridge bridge) {
        if (bridge == null) {
            return false;
        }
        if (bridge.process != null) {
            return bridge.process.isAlive();
        }
        SessionDaemonAdapter adapter = this.sessionDaemonAdapter;
        return adapter != null && adapter.isAvailable();
    }

    private void destroyBridge(ManagedBridge bridge) {
        if (bridge == null) {
            return;
        }
        if (bridge.process != null) {
            destroyQuietly(bridge.process);
            return;
        }
        SessionDaemonAdapter adapter = this.sessionDaemonAdapter;
        if (adapter != null) {
            try {
                adapter.detach(bridge.workspace, bridge.sessionId);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static void destroyQuietly(BridgeProcessHandle handle) {
        DaSessionBridgeProcessSupport.destroyQuietly(handle);
    }

    private static BridgeProcessLauncher defaultProcessLauncher() {
        return DaSessionBridgeProcessSupport.defaultLauncher();
    }

    private Object lockFor(String key) {
        Object existing = bridgeLocks.get(key);
        if (existing != null) {
            return existing;
        }
        Object created = new Object();
        Object race = bridgeLocks.putIfAbsent(key, created);
        return race != null ? race : created;
    }

    private String activeToken(Path ws, String sessionId) {
        ManagedBridge bridge = bridges.get(bridgeKey(ws, sessionId));
        return bridge == null ? null : bridge.token;
    }

    private static String bridgeKey(Path ws, String sessionId) {
        return ws.toString() + "\u0000" + sessionId;
    }
}
