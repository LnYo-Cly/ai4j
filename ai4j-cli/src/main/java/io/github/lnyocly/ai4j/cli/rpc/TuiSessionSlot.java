package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.acp.AcpToolApprovalDecorator;
import io.github.lnyocly.ai4j.cli.runtime.HeadlessCodingSessionRuntime;
import io.github.lnyocly.ai4j.coding.session.ManagedCodingSession;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Isolated per-session runtime state owned by {@link TuiBridgeService}.
 *
 * <p>Allows multiple conversations inside the same workspace to execute concurrently:
 * switching to another session or creating a new session parks any busy slot in the
 * background instead of rejecting with HTTP 409, and switching back re-attaches the
 * live slot (including in-progress streaming text, thinking, tools, approvals, and stats).
 */
final class TuiSessionSlot {

    final TrajectoryLedger trajectoryLedger = new TrajectoryLedger();
    final Map<String, FileChangeStats> modifiedFiles = new LinkedHashMap<String, FileChangeStats>();
    final List<Map<String, Object>> activeTodos = new ArrayList<Map<String, Object>>();
    final SessionTodoSupport.TurnTodoTracker todoTracker = new SessionTodoSupport.TurnTodoTracker();
    final List<Map<String, Object>> deliverables = new CopyOnWriteArrayList<Map<String, Object>>();
    final List<Map<String, Object>> queuedPrompts = new CopyOnWriteArrayList<Map<String, Object>>();
    final List<String> pendingSteerNotes = new CopyOnWriteArrayList<String>();
    final List<UndoTurnSnapshot> undoStack = new ArrayList<UndoTurnSnapshot>();
    final Map<String, Long> toolStartTimes = new ConcurrentHashMap<String, Long>();
    final Set<String> earlyFinishedCallIds = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    final Map<String, PendingApproval> pendingApprovals = new ConcurrentHashMap<String, PendingApproval>();
    final Map<String, PendingQuestion> pendingQuestions = new ConcurrentHashMap<String, PendingQuestion>();
    final AtomicBoolean compacting = new AtomicBoolean(false);

    ManagedCodingSession activeSession;
    String pendingWorkspaceResumeSessionId;
    String activeRuntimeId;
    String activeRuntimeModel;
    AcpChatSessionBridge acpChatBridge;
    HeadlessCodingSessionRuntime.PromptControl activePromptControl;
    volatile boolean busy;
    int lastContextTokens;

    volatile String activeTurnId;
    volatile UndoTurnSnapshot currentTurnUndo;
    volatile List<Map<String, Object>> activeTurnImageParts = Collections.emptyList();
    volatile Runnable onBeforeA2uiSurface;
    volatile boolean a2uiFlushedStepText;

    private final Object liveLock = new Object();
    private String liveTurnId;
    private String liveUserInput;
    private String liveTimestamp;
    private final StringBuilder liveThinking = new StringBuilder();
    private final StringBuilder liveText = new StringBuilder();
    private final List<Map<String, Object>> liveTools = new ArrayList<Map<String, Object>>();

    String sessionId() {
        return activeSession != null ? activeSession.getSessionId() : pendingWorkspaceResumeSessionId;
    }

    boolean hasLiveWork() {
        return busy
                || compacting.get()
                || !pendingApprovals.isEmpty()
                || !pendingQuestions.isEmpty();
    }

    String liveStatus() {
        if (!pendingApprovals.isEmpty()) {
            return "awaiting_approval";
        }
        if (!pendingQuestions.isEmpty()) {
            return "awaiting_question";
        }
        if (busy || compacting.get()) {
            return "running";
        }
        return "idle";
    }

    void closeAcpBridgeQuietly() {
        if (acpChatBridge != null) {
            try {
                acpChatBridge.close();
            } catch (Exception ignored) {
            }
            acpChatBridge = null;
        }
    }

    void closeManagedSessionQuietly() {
        pendingWorkspaceResumeSessionId = null;
        closeAcpBridgeQuietly();
        if (activeSession != null) {
            try {
                activeSession.close();
            } catch (Exception ignored) {
            }
            activeSession = null;
        }
    }

    void clearStateForReset() {
        modifiedFiles.clear();
        activeTodos.clear();
        todoTracker.reset();
        undoStack.clear();
        deliverables.clear();
        queuedPrompts.clear();
        pendingSteerNotes.clear();
        trajectoryLedger.reset();
        lastContextTokens = 0;
        clearLiveTurn();
    }

    void beginLiveTurn(String turnId, String userInput, String timestamp) {
        synchronized (liveLock) {
            this.liveTurnId = turnId;
            this.liveUserInput = userInput == null ? "" : userInput;
            this.liveTimestamp = timestamp == null ? "" : timestamp;
            this.liveThinking.setLength(0);
            this.liveText.setLength(0);
            this.liveTools.clear();
        }
    }

    void appendLiveThinking(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        synchronized (liveLock) {
            this.liveThinking.append(delta);
        }
    }

    void appendLiveText(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        synchronized (liveLock) {
            this.liveText.append(delta);
        }
    }

    void recordLiveToolStart(String callId, String verb, String target, String arguments) {
        if (callId == null || callId.trim().isEmpty()) {
            return;
        }
        synchronized (liveLock) {
            for (Map<String, Object> existing : liveTools) {
                if (callId.equals(existing.get("id"))) {
                    return;
                }
            }
            Map<String, Object> tool = new LinkedHashMap<String, Object>();
            tool.put("id", callId);
            tool.put("verb", verb == null ? "Tool" : verb);
            tool.put("target", target == null ? "" : target);
            tool.put("status", "running");
            tool.put("summary", "Running...");
            tool.put("durationMs", Long.valueOf(0L));
            if (arguments != null && !arguments.isEmpty()) {
                tool.put("arguments", arguments.length() > 2000 ? arguments.substring(0, 2000) : arguments);
            }
            liveTools.add(tool);
        }
    }

    void recordLiveToolPhase(String callId, String status, String summary) {
        if (callId == null || callId.trim().isEmpty()) {
            return;
        }
        synchronized (liveLock) {
            for (Map<String, Object> tool : liveTools) {
                if (callId.equals(tool.get("id"))) {
                    if (status != null) {
                        tool.put("status", status);
                    }
                    if (summary != null) {
                        tool.put("summary", summary);
                    }
                    return;
                }
            }
        }
    }

    void recordLiveToolFinish(String callId, String summary, String rawOutput, boolean failed, long durationMs) {
        if (callId == null || callId.trim().isEmpty()) {
            return;
        }
        synchronized (liveLock) {
            for (Map<String, Object> tool : liveTools) {
                if (callId.equals(tool.get("id"))) {
                    tool.put("status", failed ? "error" : "success");
                    tool.put("summary", summary == null ? (failed ? "Failed" : "Done") : summary);
                    tool.put("durationMs", Long.valueOf(Math.max(0L, durationMs)));
                    if (rawOutput != null && !rawOutput.isEmpty()) {
                        tool.put("rawOutput", rawOutput.length() > 4000 ? rawOutput.substring(0, 4000) : rawOutput);
                    }
                    return;
                }
            }
        }
    }

    void clearLiveTurn() {
        synchronized (liveLock) {
            this.liveTurnId = null;
            this.liveUserInput = null;
            this.liveTimestamp = null;
            this.liveThinking.setLength(0);
            this.liveText.setLength(0);
            this.liveTools.clear();
        }
    }

    /**
     * Merges the currently streaming turn (if any) onto persisted turn records so switching
     * back to a running session restores its exact in-progress output and tool list.
     */
    List<Map<String, Object>> mergeLiveTurnInto(List<Map<String, Object>> persistedTurns) {
        List<Map<String, Object>> out = persistedTurns == null
                ? new ArrayList<Map<String, Object>>()
                : new ArrayList<Map<String, Object>>(persistedTurns);
        synchronized (liveLock) {
            if (liveTurnId == null || liveTurnId.trim().isEmpty()) {
                return out;
            }
            String tid = liveTurnId;
            String userPrefix = "u-" + tid;
            boolean hasUser = false;
            int existingAssistantIdx = -1;
            for (int i = 0; i < out.size(); i++) {
                Map<String, Object> item = out.get(i);
                if (item == null) {
                    continue;
                }
                String id = item.get("id") == null ? "" : String.valueOf(item.get("id"));
                String role = item.get("role") == null ? "" : String.valueOf(item.get("role"));
                if ("user".equals(role) && (id.startsWith(userPrefix) || id.equals(tid + "-u"))) {
                    hasUser = true;
                }
                if ("assistant".equals(role) && (id.equals("a-" + tid) || id.equals(tid + "-a"))) {
                    existingAssistantIdx = i;
                }
            }
            if (!hasUser) {
                Map<String, Object> u = new LinkedHashMap<String, Object>();
                u.put("id", tid + "-u");
                u.put("role", "user");
                u.put("timestamp", liveTimestamp == null ? "" : liveTimestamp);
                u.put("text", liveUserInput == null ? "" : liveUserInput);
                out.add(u);
            }
            Map<String, Object> a = new LinkedHashMap<String, Object>();
            a.put("id", tid + "-a");
            a.put("role", "assistant");
            a.put("timestamp", liveTimestamp == null ? "" : liveTimestamp);
            a.put("text", liveText.toString());
            if (liveThinking.length() > 0) {
                a.put("thinking", liveThinking.toString());
            }
            List<Map<String, Object>> copiedTools = new ArrayList<Map<String, Object>>(liveTools.size());
            for (Map<String, Object> t : liveTools) {
                copiedTools.add(new LinkedHashMap<String, Object>(t));
            }
            a.put("tools", copiedTools);
            a.put("streaming", Boolean.TRUE);
            if (existingAssistantIdx >= 0) {
                out.set(existingAssistantIdx, a);
            } else {
                out.add(a);
            }
        }
        return out;
    }

    static final class FileChangeStats {
        final String path;
        int added;
        int removed;

        FileChangeStats(String path, int added, int removed) {
            this.path = path;
            this.added = added;
            this.removed = removed;
        }
    }

    static final class PendingApproval {
        final String approvalId;
        final String callId;
        final String toolName;
        final String command;
        final CompletableFuture<AcpToolApprovalDecorator.PermissionDecision> future;

        PendingApproval(String approvalId,
                        String callId,
                        String toolName,
                        String command,
                        CompletableFuture<AcpToolApprovalDecorator.PermissionDecision> future) {
            this.approvalId = approvalId;
            this.callId = callId;
            this.toolName = toolName;
            this.command = command;
            this.future = future;
        }
    }

    static final class PendingQuestion {
        final String questionId;
        final String callId;
        final String question;
        final List<String> options;
        final boolean allowFreeform;
        final CompletableFuture<String> future;

        PendingQuestion(String questionId,
                        String callId,
                        String question,
                        List<String> options,
                        boolean allowFreeform,
                        CompletableFuture<String> future) {
            this.questionId = questionId;
            this.callId = callId;
            this.question = question;
            this.options = options == null ? Collections.<String>emptyList() : new ArrayList<String>(options);
            this.allowFreeform = allowFreeform;
            this.future = future;
        }
    }

    static final class UndoTurnSnapshot {
        final String turnId;
        final Map<String, FileBackup> backups = new LinkedHashMap<String, FileBackup>();

        UndoTurnSnapshot(String turnId) {
            this.turnId = turnId;
        }
    }

    static final class FileBackup {
        final boolean existed;
        final byte[] bytes;

        FileBackup(boolean existed, byte[] bytes) {
            this.existed = existed;
            this.bytes = bytes;
        }
    }
}
