package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.model.BlockType;
import io.github.lnyocly.ai4j.model.MessageRole;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Strongly-typed session trajectory ledger and cache-preserving Context-Delta engine for
 * {@link TuiBridgeService}.
 *
 * <p>Aligns directly with {@code ai4j/model} ({@link MessageRole}, {@link BlockType}) and
 * {@code ai4j-coding} ({@code SessionEventType.CONTEXT_INJECTION}) so desktop/web/TUI clients
 * can render a DeepSeek Harness-style {@code Chat | Trajectory | Stats} workbench with:
 * <ul>
 *   <li>Swimlane minimap ({@code user} / {@code context} / {@code assistant} / {@code tool})</li>
 *   <li>Typed multimodal blocks ({@code TEXT}, {@code IMAGE}, {@code AUDIO}, {@code DOCUMENT}, {@code REASONING})</li>
 *   <li>Runtime {@code CONTEXT_INJECTION} entries ({@code Time-context}, {@code Plugin-delta},
 *       {@code Skill-delta}, {@code Mode-delta}) that inform the model of dynamic changes
 *       without invalidating the static system prompt KV prefix cache</li>
 *   <li>Live telemetry stats (turns, steps, tok/s, cache hit %, tool breakdown)</li>
 * </ul></p>
 */
final class TrajectoryLedger {

    static final class PreparedContextDeltas {
        final List<Map<String, Object>> entries;
        final String modelContextPrefix;

        PreparedContextDeltas(List<Map<String, Object>> entries, String modelContextPrefix) {
            this.entries = entries;
            this.modelContextPrefix = modelContextPrefix;
        }
    }

    static final class ContextBreakdownInput {
        int fallbackSystemPromptTokens;
        int fallbackSystemToolsTokens;
        int mcpToolsTokens;
        int mcpDeferredTokens;
        int mcpToolCount;
        List<Map<String, Object>> mcpServers = Collections.emptyList();
        int skillsTokens;
        int memoryFilesTokens;
        List<Map<String, Object>> memoryFiles = Collections.emptyList();
        boolean autoCompactEnabled = true;
        int autoCompactThresholdPercent = 85;
    }

    private static final int MAX_ENTRIES = 1000;
    private static final int MAX_PREVIEW_CHARS = 8000;
    private static final int MAX_INLINE_URI_CHARS = 1024;
    private static final int MAX_SKILL_DESC_CHARS = 120;
    private static final DateTimeFormatter COMPACT_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm XXX");

    private final Object lock = new Object();
    private final List<Map<String, Object>> entries = new ArrayList<Map<String, Object>>();
    private final Map<String, Map<String, Object>> toolEntriesByCallId = new LinkedHashMap<String, Map<String, Object>>();
    private final AtomicInteger seqGen = new AtomicInteger(0);

    private int turnCounter = 0;
    private int stepCounter = 0;
    private int requestCounter = 0;
    private long lastModelVisibleMs = 0L;
    private String lastMode = null;
    private String lastBaseMode = null;
    private boolean lastPlanActive = false;
    private Set<String> lastPluginTools = new LinkedHashSet<String>();
    private Set<String> lastSkillNames = new LinkedHashSet<String>();
    private Map<String, String> lastMcpServerStates = new LinkedHashMap<String, String>();
    private String lastMemoryExcerpt = "";
    private String lastHarnessWarmup = "";
    private long totalOutputChars = 0L;
    private long totalGenerationMs = 0L;
    private long totalModelDurationMs = 0L;
    private long totalToolDurationMs = 0L;
    private long totalPrepMs = 0L;
    private long lastPrepMs = 0L;
    private int prepSampleCount = 0;
    private long totalApprovalWaitMs = 0L;
    private long totalTtftMs = 0L;
    private int ttftSampleCount = 0;
    private long liveStreamOutputChars = 0L;
    private long liveStreamElapsedMs = 0L;
    private long realInputTokens = 0L;
    private long realOutputTokens = 0L;
    private long realTotalTokens = 0L;
    private long realCacheReadTokens = 0L;
    private long realCacheWriteTokens = 0L;
    private long realReasoningTokens = 0L;
    private int measuredSystemPromptTokens = -1;
    private int measuredToolDefTokens = -1;
    private int loadedSkillsTokens = 0;
    private int totalToolCalls = 0;
    private int totalSubcalls = 0;
    private int totalErrors = 0;

    int nextTurnNumber() {
        synchronized (lock) {
            return ++turnCounter;
        }
    }

    int nextRequestNumber() {
        synchronized (lock) {
            return ++requestCounter;
        }
    }

    int currentTurnNumber() {
        synchronized (lock) {
            return Math.max(1, turnCounter);
        }
    }

    int currentStepNumber() {
        synchronized (lock) {
            return Math.max(1, stepCounter);
        }
    }

    int currentSeq() {
        return seqGen.get();
    }

    void bindTurnIdForTurnNumber(int turnNumber, String turnId) {
        if (turnId == null || turnId.trim().isEmpty()) {
            return;
        }
        synchronized (lock) {
            for (Map<String, Object> entry : entries) {
                Object tn = entry.get("turn");
                if (tn instanceof Number && ((Number) tn).intValue() == turnNumber) {
                    Object existing = entry.get("turnId");
                    if (existing == null || String.valueOf(existing).trim().isEmpty()) {
                        entry.put("turnId", turnId);
                    }
                }
            }
        }
    }

    List<Map<String, Object>> snapshotEntries() {
        synchronized (lock) {
            List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>(entries.size());
            for (Map<String, Object> e : entries) {
                copy.add(new LinkedHashMap<String, Object>(e));
            }
            return copy;
        }
    }

    void truncateToSeq(int maxSeq) {
        synchronized (lock) {
            List<Map<String, Object>> kept = new ArrayList<Map<String, Object>>();
            for (Map<String, Object> e : entries) {
                Object seqObj = e.get("seq");
                int seq = seqObj instanceof Number ? ((Number) seqObj).intValue() : 0;
                if (seq <= maxSeq) {
                    kept.add(e);
                }
            }
            replaceEntriesLocked(kept);
        }
    }

    void restoreEntries(List<Map<String, Object>> snapshot) {
        synchronized (lock) {
            List<Map<String, Object>> restored = new ArrayList<Map<String, Object>>();
            if (snapshot != null) {
                for (Map<String, Object> e : snapshot) {
                    if (e != null) {
                        restored.add(new LinkedHashMap<String, Object>(e));
                    }
                }
            }
            replaceEntriesLocked(restored);
        }
    }

    private void replaceEntriesLocked(List<Map<String, Object>> replacement) {
        entries.clear();
        toolEntriesByCallId.clear();
        int maxSeq = 0;
        int maxTurn = 0;
        int maxStep = 0;
        for (Map<String, Object> e : replacement) {
            entries.add(e);
            Object seqObj = e.get("seq");
            if (seqObj instanceof Number) {
                maxSeq = Math.max(maxSeq, ((Number) seqObj).intValue());
            }
            Object turnObj = e.get("turn");
            if (turnObj instanceof Number) {
                maxTurn = Math.max(maxTurn, ((Number) turnObj).intValue());
            }
            Object stepObj = e.get("step");
            if (stepObj instanceof Number) {
                maxStep = Math.max(maxStep, ((Number) stepObj).intValue());
            }
            if ("tool".equals(e.get("kind")) && e.get("callId") != null) {
                toolEntriesByCallId.put(String.valueOf(e.get("callId")), e);
            }
        }
        seqGen.set(maxSeq);
        turnCounter = maxTurn;
        stepCounter = maxStep;
    }

    void reset() {
        synchronized (lock) {
            entries.clear();
            toolEntriesByCallId.clear();
            seqGen.set(0);
            turnCounter = 0;
            stepCounter = 0;
            requestCounter = 0;
            lastModelVisibleMs = 0L;
            lastMode = null;
            lastBaseMode = null;
            lastPlanActive = false;
            lastPluginTools = new LinkedHashSet<String>();
            lastSkillNames = new LinkedHashSet<String>();
            lastMcpServerStates = new LinkedHashMap<String, String>();
            lastMemoryExcerpt = "";
            lastHarnessWarmup = "";
            totalOutputChars = 0L;
            totalGenerationMs = 0L;
            totalModelDurationMs = 0L;
            totalToolDurationMs = 0L;
            totalPrepMs = 0L;
            lastPrepMs = 0L;
            prepSampleCount = 0;
            totalApprovalWaitMs = 0L;
            totalTtftMs = 0L;
            ttftSampleCount = 0;
            liveStreamOutputChars = 0L;
            liveStreamElapsedMs = 0L;
            realInputTokens = 0L;
            realOutputTokens = 0L;
            realTotalTokens = 0L;
            realCacheReadTokens = 0L;
            realCacheWriteTokens = 0L;
            realReasoningTokens = 0L;
            measuredSystemPromptTokens = -1;
            measuredToolDefTokens = -1;
            loadedSkillsTokens = 0;
            totalToolCalls = 0;
            totalSubcalls = 0;
            totalErrors = 0;
        }
    }

    Map<String, Object> recordUserInput(int turnNumber,
                                        String turnId,
                                        String text,
                                        List<Map<String, Object>> attachments) {
        List<Map<String, Object>> blocks = new ArrayList<Map<String, Object>>();
        if (text != null && !text.isEmpty()) {
            Map<String, Object> tb = new LinkedHashMap<String, Object>();
            tb.put("type", BlockType.TEXT.name());
            tb.put("text", text);
            blocks.add(tb);
        }
        if (attachments != null) {
            for (Map<String, Object> att : attachments) {
                if (att != null) {
                    blocks.add(sanitizeAttachmentBlock(att));
                }
            }
        }
        Map<String, Object> entry = newEntry(
                "user",
                MessageRole.USER.name(),
                "user-input",
                turnNumber,
                0,
                turnId,
                "completed",
                0L,
                clipOneLine(text, 120),
                clipPreview(text),
                blocks
        );
        entry.put("rawContent", Collections.singletonMap("blocks", blocks));
        synchronized (lock) {
            appendEntryLocked(entry);
        }
        return entry;
    }

    void replaySessionEvents(List<SessionEvent> events) {
        synchronized (lock) {
            entries.clear();
            toolEntriesByCallId.clear();
            seqGen.set(0);
            turnCounter = 0;
            stepCounter = 0;
            requestCounter = 0;
            lastModelVisibleMs = 0L;
            lastMode = null;
            lastBaseMode = null;
            lastPlanActive = false;
            lastPluginTools = new LinkedHashSet<String>();
            lastSkillNames = new LinkedHashSet<String>();
            lastMcpServerStates = new LinkedHashMap<String, String>();
            lastMemoryExcerpt = "";
            lastHarnessWarmup = "";
            totalOutputChars = 0L;
            totalGenerationMs = 0L;
            totalModelDurationMs = 0L;
            totalToolDurationMs = 0L;
            totalPrepMs = 0L;
            lastPrepMs = 0L;
            prepSampleCount = 0;
            totalApprovalWaitMs = 0L;
            totalTtftMs = 0L;
            ttftSampleCount = 0;
            liveStreamOutputChars = 0L;
            liveStreamElapsedMs = 0L;
            realInputTokens = 0L;
            realOutputTokens = 0L;
            realTotalTokens = 0L;
            realCacheReadTokens = 0L;
            realCacheWriteTokens = 0L;
            realReasoningTokens = 0L;
            measuredSystemPromptTokens = -1;
            measuredToolDefTokens = -1;
            loadedSkillsTokens = 0;
            totalToolCalls = 0;
            totalSubcalls = 0;
            totalErrors = 0;
            if (events == null || events.isEmpty()) {
                return;
            }
            for (SessionEvent ev : events) {
                if (ev == null || ev.getType() == null) {
                    continue;
                }
                Map<String, Object> payload = ev.getPayload();
                String turnId = ev.getTurnId();
                long ts = ev.getTimestamp() > 0L ? ev.getTimestamp() : System.currentTimeMillis();
                if (ev.getType() == SessionEventType.USER_MESSAGE) {
                    turnCounter++;
                    String rawText = payload != null && payload.get("input") != null
                            ? String.valueOf(payload.get("input")) : (ev.getSummary() == null ? "" : ev.getSummary());
                    AttachmentReplayHelper.ParsedUserMessage parsed = AttachmentReplayHelper.extractFromEventPayload(
                            rawText, payload == null ? null : payload.get("attachments"));
                    Map<String, Object> entry = newEntry("user", MessageRole.USER.name(), "user-input", turnCounter, 0,
                            turnId, "completed", 0L, clipOneLine(parsed.cleanText, 120), clipPreview(parsed.cleanText),
                            AttachmentReplayHelper.buildUserReplayBlocks(parsed));
                    entry.put("timestampMs", Long.valueOf(ts));
                    appendEntryLocked(entry);
                } else if (ev.getType() == SessionEventType.TOOL_CALL) {
                    stepCounter++;
                    totalToolCalls++;
                    String toolName = payload != null && payload.get("tool") != null ? String.valueOf(payload.get("tool")) : "tool";
                    String args = payload != null && payload.get("arguments") != null ? String.valueOf(payload.get("arguments")) : "";
                    String callId = payload != null && payload.get("callId") != null ? String.valueOf(payload.get("callId")) : null;
                    Map<String, Object> block = new LinkedHashMap<String, Object>();
                    block.put("type", BlockType.TOOL_CALL.name());
                    block.put("name", toolName);
                    if (callId != null) {
                        block.put("callId", callId);
                    }
                    block.put("arguments", clipPreview(args));
                    Map<String, Object> entry = newEntry(
                            "tool", MessageRole.TOOL.name(), "tool:" + toolName,
                            Math.max(1, turnCounter), stepCounter, turnId, "completed", 0L,
                            toolName + (args.isEmpty() ? "" : " " + clipOneLine(args, 96)),
                            clipPreview(args), Collections.singletonList(block));
                    entry.put("toolName", toolName);
                    entry.put("timestampMs", Long.valueOf(ts));
                    if (callId != null) {
                        entry.put("callId", callId);
                        toolEntriesByCallId.put(callId, entry);
                    }
                    appendEntryLocked(entry);
                } else if (ev.getType() == SessionEventType.TOOL_RESULT) {
                    String callId = payload != null && payload.get("callId") != null ? String.valueOf(payload.get("callId")) : null;
                    String output = payload != null && payload.get("output") != null ? String.valueOf(payload.get("output")) : ev.getSummary();
                    boolean failed = payload != null && Boolean.TRUE.equals(payload.get("failed"));
                    if (failed) {
                        totalErrors++;
                    }
                    Map<String, Object> existing = callId == null ? null : toolEntriesByCallId.get(callId);
                    if (existing != null) {
                        existing.put("status", failed ? "error" : "completed");
                        existing.put("failed", Boolean.valueOf(failed));
                        if (ev.getSummary() != null) {
                            existing.put("summary", ev.getSummary());
                        }
                        if (output != null && !output.isEmpty()) {
                            existing.put("preview", clipPreview(output));
                        }
                    }
                } else if (ev.getType() == SessionEventType.ASSISTANT_MESSAGE) {
                    String payloadKind = payload != null && payload.get("kind") != null
                            ? String.valueOf(payload.get("kind")).trim()
                            : null;
                    String output = payload != null && payload.get("output") != null
                            ? String.valueOf(payload.get("output"))
                            : (ev.getSummary() == null ? "" : ev.getSummary());
                    String payloadThinking = extractPayloadThinking(payload);
                    if ("reasoning".equalsIgnoreCase(payloadKind) || "thinking".equalsIgnoreCase(payloadKind)) {
                        String thinkingText = payloadThinking != null ? payloadThinking : output;
                        if (thinkingText != null && !thinkingText.trim().isEmpty()) {
                            stepCounter++;
                            totalOutputChars += thinkingText.length();
                            appendEntryLocked(buildHistoryThinkingEntry(Math.max(1, turnCounter), stepCounter, turnId, thinkingText, ts));
                        }
                    } else {
                        if (payloadThinking != null) {
                            stepCounter++;
                            totalOutputChars += payloadThinking.length();
                            appendEntryLocked(buildHistoryThinkingEntry(Math.max(1, turnCounter), stepCounter, turnId, payloadThinking, ts));
                        }
                        if (output != null && !output.trim().isEmpty()) {
                            stepCounter++;
                            totalOutputChars += output.length();
                            Map<String, Object> tb = new LinkedHashMap<String, Object>();
                            tb.put("type", BlockType.TEXT.name());
                            tb.put("text", clipPreview(output));
                            Map<String, Object> entry = newEntry(
                                    "assistant", MessageRole.ASSISTANT.name(), "model:history",
                                    Math.max(1, turnCounter), stepCounter, turnId, "completed", 0L,
                                    clipOneLine(output, 120), clipPreview(output), Collections.singletonList(tb));
                            entry.put("timestampMs", Long.valueOf(ts));
                            appendEntryLocked(entry);
                        }
                    }
                } else if (ev.getType() == SessionEventType.COMPACT) {
                    stepCounter++;
                    String cid = payload != null && payload.get("compactionId") != null
                            ? String.valueOf(payload.get("compactionId"))
                            : (ev.getEventId() != null ? ev.getEventId() : java.util.UUID.randomUUID().toString());
                    int beforeTokens = intFromPayload(payload, "beforeTokens", intFromPayload(payload, "estimatedTokensBefore", 0));
                    int afterTokens = intFromPayload(payload, "afterTokens", intFromPayload(payload, "estimatedTokensAfter", 0));
                    int beforeItems = intFromPayload(payload, "beforeItemCount", 0);
                    int afterItems = intFromPayload(payload, "afterItemCount", 0);
                    String strategy = payload != null && payload.get("strategy") != null ? String.valueOf(payload.get("strategy")) : null;
                    boolean fallbackSummary = payload != null && Boolean.TRUE.equals(payload.get("fallbackSummary"));
                    boolean automatic = payload != null && Boolean.TRUE.equals(payload.get("automatic"));
                    boolean forkedPrefix = payload != null && Boolean.TRUE.equals(payload.get("forkedPrefix"));
                    String summaryText = payload != null && payload.get("summary") != null
                            ? String.valueOf(payload.get("summary"))
                            : (ev.getSummary() == null ? "" : ev.getSummary());
                    String body = (summaryText == null || summaryText.trim().isEmpty())
                            ? "Conversation compacted (" + beforeTokens + " -> " + afterTokens + " tokens)."
                            : summaryText.trim();
                    Map<String, Object> meta = buildCompactMeta(
                            cid, beforeTokens, afterTokens, beforeItems, afterItems, strategy, fallbackSummary, automatic, forkedPrefix, body);
                    Map<String, Object> tb = new LinkedHashMap<String, Object>();
                    tb.put("type", BlockType.TEXT.name());
                    tb.put("text", body);
                    Map<String, Object> compactEntry = newEntry(
                            "compact",
                            "COMPACT_CHECKPOINT",
                            "compact-checkpoint",
                            Math.max(1, turnCounter),
                            stepCounter,
                            turnId,
                            "completed",
                            0L,
                            clipOneLine(body, 120),
                            clipPreview(body),
                            Collections.singletonList(tb)
                    );
                    compactEntry.put("badge", "已压缩");
                    compactEntry.put("compactionId", cid);
                    compactEntry.put("timestampMs", Long.valueOf(ts));
                    compactEntry.put("sourceMeta", new LinkedHashMap<String, Object>(meta));
                    compactEntry.put("rawContent", new LinkedHashMap<String, Object>(meta));
                    appendEntryLocked(compactEntry);
                } else if (ev.getType() == SessionEventType.CONTEXT_INJECTION) {
                    String src = payload != null && payload.get("source") != null ? String.valueOf(payload.get("source")) : "context";
                    String text = ev.getSummary() == null ? "" : ev.getSummary();
                    Map<String, Object> entry = recordContextInjectionLocked(
                            Math.max(1, turnCounter), Math.max(1, stepCounter), turnId, src, text, payload);
                    entry.put("timestampMs", Long.valueOf(ts));
                } else if (ev.getType() == SessionEventType.ERROR) {
                    totalErrors++;
                    String msg = ev.getSummary() == null ? "Error" : ev.getSummary();
                    Map<String, Object> entry = newEntry(
                            "system", MessageRole.SYSTEM.name(), "error",
                            Math.max(1, turnCounter), Math.max(1, stepCounter), turnId, "error", 0L,
                            clipOneLine(msg, 120), clipPreview(msg), Collections.<Map<String, Object>>emptyList());
                    entry.put("timestampMs", Long.valueOf(ts));
                    appendEntryLocked(entry);
                }
            }
        }
    }

    /**
     * Seeds skills already embedded in the immutable static System Prompt so Turn 1
     * {@code Skill-delta} never duplicates them.
     */
    void seedBaselineSkills(Set<String> baselineSkillNames) {
        if (baselineSkillNames == null || baselineSkillNames.isEmpty()) {
            return;
        }
        synchronized (lock) {
            if (turnCounter == 0 && lastSkillNames.isEmpty()) {
                for (String name : baselineSkillNames) {
                    if (name != null && !name.trim().isEmpty()) {
                        lastSkillNames.add(name.trim());
                    }
                }
            }
        }
    }

    PreparedContextDeltas prepareTurnContextDeltas(int turnNumber,
                                                   String turnId,
                                                   String activeMode,
                                                   List<String> activePluginTools,
                                                   List<Map<String, Object>> availableSkills) {
        return prepareTurnContextDeltas(turnNumber, turnId, activeMode, activePluginTools, availableSkills, null, "gateway", null, null);
    }

    PreparedContextDeltas prepareTurnContextDeltas(int turnNumber,
                                                   String turnId,
                                                   String activeMode,
                                                   List<String> activePluginTools,
                                                   List<Map<String, Object>> availableSkills,
                                                   List<Map<String, Object>> mcpServers,
                                                   String mcpToolMode) {
        return prepareTurnContextDeltas(turnNumber, turnId, activeMode, activePluginTools, availableSkills, mcpServers, mcpToolMode, null, null);
    }

    PreparedContextDeltas prepareTurnContextDeltas(int turnNumber,
                                                   String turnId,
                                                   String activeMode,
                                                   List<String> activePluginTools,
                                                   List<Map<String, Object>> availableSkills,
                                                   List<Map<String, Object>> mcpServers,
                                                   String mcpToolMode,
                                                   String memoryExcerpt,
                                                   String harnessWarmup) {
        List<Map<String, Object>> created = new ArrayList<Map<String, Object>>();
        StringBuilder modelPrefix = new StringBuilder();
        long now = System.currentTimeMillis();

        synchronized (lock) {
            // 1. Time-context (minute-precision append-only timestamp; keeps static System Prompt 100% KV-cacheable)
            ZonedDateTime zdt = ZonedDateTime.now(ZoneId.systemDefault());
            String isoTime = zdt.format(COMPACT_TIME_FMT) + " [" + zdt.getZone().getId() + "]";
            String elapsedNote = lastModelVisibleMs > 0L && (now - lastModelVisibleMs) >= 60_000L
                    ? " (+" + formatElapsed(now - lastModelVisibleMs) + " since last turn)"
                    : "";
            String timeText = "Current local time: " + isoTime + elapsedNote + ".";
            Map<String, Object> timeEntry = recordContextInjectionLocked(
                    turnNumber, 1, turnId, "Time-context", timeText, Collections.<String, Object>singletonMap("isoTime", isoTime)
            );
            created.add(timeEntry);
            modelPrefix.append("<context source=\"Time-context\">").append(timeText).append("</context>\n");

            // 2. Mode-delta (parses composite "<baseMode>+plan" accurately without mutating static System Prompt!)
            String rawMode = activeMode == null ? "standard" : activeMode.trim().toLowerCase(java.util.Locale.ROOT);
            boolean planActive = "plan".equals(rawMode) || rawMode.endsWith("+plan");
            String baseMode = "plan".equals(rawMode)
                    ? "standard"
                    : (rawMode.endsWith("+plan") ? rawMode.substring(0, rawMode.length() - 5) : rawMode);
            if ("build".equals(baseMode) || baseMode.isEmpty()) {
                baseMode = "standard";
            }
            String canonicalModeKey = baseMode + (planActive ? "+plan" : "");
            if (!canonicalModeKey.equals(lastMode)) {
                boolean baseChanged = !baseMode.equals(lastBaseMode);
                boolean planChanged = planActive != lastPlanActive;
                StringBuilder modeDeltaMsg = new StringBuilder();

                if (baseChanged) {
                    if ("minimal".equals(baseMode)) {
                        modeDeltaMsg.append("Mode switched to MINIMAL (2 atomic core tools only: bash & read_image; low-overhead execution).");
                    } else if ("ptc".equals(baseMode)) {
                        modeDeltaMsg.append("Mode switched to PTC (Programmatic Tool Calling): use `run_code` (Python/JS) with pre-imported `tools.call(name, args)` and `tools.call_many(...)` to batch-orchestrate tools in one turn and print only concise summaries.");
                    } else if ("harness".equals(baseMode)) {
                        modeDeltaMsg.append("Mode switched to HARNESS CEO (Durable Control Plane): 8 Harness 2.0 ledger tools + CEO orchestration tools (`harness_team_run`, `harness_dispatch_worker`, `harness_worker_wait`, `harness_worktree_merge`, `harness_dispatch_reviewer`) enabled alongside workspace & PTC tools. Closeout profile defaults to `standard` (switchable to `strict`). Load `/harness-ceo` via `skill({\"name\":\"harness-ceo\"})` when orchestrating multi-step work.");
                    } else if ("creator".equals(baseMode)) {
                        modeDeltaMsg.append("Mode switched to CREATOR (Self-Extending Cordis Plugin Authoring): use `plugin_create_and_load` to write, live-compile Java 8 `Ai4jExtension` (`manifest()` + `apply(ExtensionContext)`), TUI/GUI slots, Skills, or slash commands into `~/.ai4j/plugins/<id>/`.");
                    } else if (turnNumber > 1 && lastBaseMode != null) {
                        modeDeltaMsg.append("Mode switched to STANDARD (full daily engineering & research toolkit enabled).");
                    }
                }
                if (planChanged) {
                    if (modeDeltaMsg.length() > 0) {
                        modeDeltaMsg.append("\n");
                    }
                    if (planActive) {
                        modeDeltaMsg.append("Plan Mode ENABLED (read-only analysis, KV prefix cache preserved): do NOT perform mutating file edits or shell writes while Plan Mode is active. Inspect files, search, and synthesize a clear implementation plan, then call `exit_plan_mode(summary=..., plan=...)` to request user approval before executing.");
                    } else if (turnNumber > 1) {
                        modeDeltaMsg.append("Plan Mode EXITED: full file editing and tool execution enabled.");
                    }
                }

                lastMode = canonicalModeKey;
                lastBaseMode = baseMode;
                lastPlanActive = planActive;

                if (modeDeltaMsg.length() > 0) {
                    Map<String, Object> modeMeta = new LinkedHashMap<String, Object>();
                    modeMeta.put("mode", canonicalModeKey);
                    modeMeta.put("baseMode", baseMode);
                    modeMeta.put("planActive", Boolean.valueOf(planActive));
                    created.add(recordContextInjectionLocked(turnNumber, 1, turnId, "Mode-delta", modeDeltaMsg.toString(), modeMeta));
                    modelPrefix.append("<context source=\"Mode-delta\">").append(modeDeltaMsg).append("</context>\n");
                }
            }

            // 3. Plugin / Tool-delta (notifies model live whenever user enables/disables/installs plugins!)
            Set<String> currentTools = new LinkedHashSet<String>();
            if (activePluginTools != null) {
                currentTools.addAll(activePluginTools);
            }
            List<String> addedTools = diff(currentTools, lastPluginTools);
            List<String> removedTools = diff(lastPluginTools, currentTools);
            if (!addedTools.isEmpty() || !removedTools.isEmpty()) {
                lastPluginTools = currentTools;
                StringBuilder deltaText = new StringBuilder("Runtime Cordis plugin tools changed:");
                if (!addedTools.isEmpty()) {
                    deltaText.append(" added=").append(addedTools);
                }
                if (!removedTools.isEmpty()) {
                    deltaText.append(" removed=").append(removedTools);
                }
                Map<String, Object> raw = new LinkedHashMap<String, Object>();
                raw.put("addedTools", addedTools);
                raw.put("removedTools", removedTools);
                created.add(recordContextInjectionLocked(turnNumber, 1, turnId, "Plugin-delta", deltaText.toString(), raw));
                modelPrefix.append("<context source=\"Plugin-delta\">").append(deltaText).append("</context>\n");
            }

            // 4. Skill-delta (compact 1-line index only; deduplicated against static System Prompt skills)
            Set<String> currentSkillNames = new LinkedHashSet<String>();
            Map<String, String> skillDescs = new LinkedHashMap<String, String>();
            if (availableSkills != null) {
                for (Map<String, Object> s : availableSkills) {
                    Object n = s.get("name");
                    if (n != null && !String.valueOf(n).trim().isEmpty()) {
                        String key = String.valueOf(n).trim();
                        currentSkillNames.add(key);
                        skillDescs.put(key, String.valueOf(s.get("description") == null ? "" : s.get("description")));
                    }
                }
            }
            List<String> addedSkills = diff(currentSkillNames, lastSkillNames);
            List<String> removedSkills = diff(lastSkillNames, currentSkillNames);
            if (!addedSkills.isEmpty() || !removedSkills.isEmpty()) {
                lastSkillNames = currentSkillNames;
                StringBuilder sb = new StringBuilder("Available skills updated (call `skill({\"name\": \"...\"})` on demand to load full instructions):");
                for (String s : addedSkills) {
                    sb.append("\n+ ").append(s);
                    String d = skillDescs.get(s);
                    if (d != null && !d.trim().isEmpty()) {
                        sb.append(": ").append(clipOneLine(d, MAX_SKILL_DESC_CHARS));
                    }
                }
                for (String s : removedSkills) {
                    sb.append("\n- ").append(s).append(" (disabled/removed)");
                }
                Map<String, Object> raw = new LinkedHashMap<String, Object>();
                raw.put("addedSkills", addedSkills);
                raw.put("removedSkills", removedSkills);
                created.add(recordContextInjectionLocked(turnNumber, 1, turnId, "Skill-delta", sb.toString(), raw));
                modelPrefix.append("<context source=\"Skill-delta\">\n").append(sb).append("\n</context>\n");
            }

            // 5. Mcp-delta (cache-preserving MCP Gateway availability update — never mutates top-level tools!)
            if (mcpServers != null) {
                Map<String, String> currentMcpStates = new LinkedHashMap<String, String>();
                List<String> connectedSummary = new ArrayList<String>();
                List<String> disabledSummary = new ArrayList<String>();
                List<String> unavailableSummary = new ArrayList<String>();
                for (Map<String, Object> srv : mcpServers) {
                    if (srv == null || srv.get("name") == null) {
                        continue;
                    }
                    String name = String.valueOf(srv.get("name")).trim();
                    if (name.isEmpty()) {
                        continue;
                    }
                    boolean enabled = Boolean.TRUE.equals(srv.get("enabled"));
                    boolean connected = Boolean.TRUE.equals(srv.get("connected"));
                    int tc = srv.get("toolCount") instanceof Number ? ((Number) srv.get("toolCount")).intValue() : 0;
                    String stateKey = !enabled ? "disabled" : (connected ? ("connected:" + tc) : "unavailable");
                    currentMcpStates.put(name, stateKey);
                    if (!enabled) {
                        disabledSummary.add(name);
                    } else if (connected) {
                        connectedSummary.add(name + " (" + tc + " tools)");
                    } else {
                        unavailableSummary.add(name);
                    }
                }
                boolean hasAnyVisibleMcp = !connectedSummary.isEmpty() || !lastMcpServerStates.isEmpty();
                if (hasAnyVisibleMcp && !currentMcpStates.equals(lastMcpServerStates)) {
                    lastMcpServerStates = currentMcpStates;
                    String modeLabel = "eager".equalsIgnoreCase(mcpToolMode) ? "eager" : "gateway";
                    StringBuilder sb = new StringBuilder("MCP Gateway servers updated (mode=");
                    sb.append(modeLabel).append("):");
                    if (!connectedSummary.isEmpty()) {
                        sb.append("\n+ connected: ").append(connectedSummary);
                    }
                    if (!unavailableSummary.isEmpty()) {
                        sb.append("\n! unavailable: ").append(unavailableSummary);
                    }
                    if (!disabledSummary.isEmpty()) {
                        sb.append("\n- disabled: ").append(disabledSummary);
                    }
                    if ("gateway".equals(modeLabel)) {
                        sb.append("\nUse `mcp_list_tools` to inspect schemas on demand and `mcp_call` to invoke tools on connected servers without breaking KV cache.");
                    }
                    Map<String, Object> raw = new LinkedHashMap<String, Object>();
                    raw.put("mode", modeLabel);
                    raw.put("connected", connectedSummary);
                    raw.put("unavailable", unavailableSummary);
                    raw.put("disabled", disabledSummary);
                    created.add(recordContextInjectionLocked(turnNumber, 1, turnId, "Mcp-delta", sb.toString(), raw));
                    modelPrefix.append("<context source=\"Mcp-delta\">\n").append(sb).append("\n</context>\n");
                }
            }

            // 6. Memory-context (Dual-Scope MEMORY.md injected across ALL modes as append-only delta!)
            String normalizedMemory = memoryExcerpt == null ? "" : memoryExcerpt.trim();
            if (!normalizedMemory.isEmpty() && !normalizedMemory.equals(lastMemoryExcerpt)) {
                lastMemoryExcerpt = normalizedMemory;
                Map<String, Object> memMeta = new LinkedHashMap<String, Object>();
                memMeta.put("chars", Integer.valueOf(normalizedMemory.length()));
                created.add(recordContextInjectionLocked(turnNumber, 1, turnId, "Memory-context", normalizedMemory, memMeta));
                modelPrefix.append("<context source=\"Memory-context\">\n").append(normalizedMemory).append("\n</context>\n");
            }

            // 7. Harness-context (Active tasks/runtime warmup injected as append-only delta instead of mutating System Prompt!)
            String normalizedHarness = harnessWarmup == null ? "" : harnessWarmup.trim();
            if (!normalizedHarness.isEmpty() && !normalizedHarness.equals(lastHarnessWarmup)) {
                lastHarnessWarmup = normalizedHarness;
                Map<String, Object> hMeta = new LinkedHashMap<String, Object>();
                hMeta.put("chars", Integer.valueOf(normalizedHarness.length()));
                created.add(recordContextInjectionLocked(turnNumber, 1, turnId, "Harness-context", normalizedHarness, hMeta));
                modelPrefix.append("<context source=\"Harness-context\">\n").append(normalizedHarness).append("\n</context>\n");
            }

            lastModelVisibleMs = now;
        }
        return new PreparedContextDeltas(created, modelPrefix.toString());
    }

    Map<String, Object> recordContextEvent(String source, String summary, Map<String, Object> raw) {
        synchronized (lock) {
            return recordContextInjectionLocked(Math.max(1, turnCounter), Math.max(1, stepCounter), null, source, summary, raw);
        }
    }

    Map<String, Object> recordToolStarted(int turnNumber,
                                          Integer step,
                                          String turnId,
                                          String callId,
                                          String toolName,
                                          String verb,
                                          String target,
                                          String arguments) {
        int resolvedStep = step != null && step.intValue() > 0 ? step.intValue() : 1;
        Map<String, Object> block = new LinkedHashMap<String, Object>();
        block.put("type", BlockType.TOOL_CALL.name());
        block.put("name", toolName);
        block.put("callId", callId);
        block.put("arguments", arguments == null ? "" : arguments);

        Map<String, Object> raw = new LinkedHashMap<String, Object>();
        raw.put("tool", toolName);
        raw.put("callId", callId);
        raw.put("arguments", arguments);

        String title = toolName + (arguments == null || arguments.isEmpty() ? "" : " " + clipOneLine(arguments, 96));
        Map<String, Object> entry = newEntry(
                "tool",
                MessageRole.TOOL.name(),
                "tool:" + toolName,
                turnNumber,
                resolvedStep,
                turnId,
                "running",
                0L,
                title,
                arguments == null ? target : arguments,
                Collections.singletonList(block)
        );
        entry.put("toolName", toolName);
        entry.put("verb", verb);
        entry.put("target", target);
        entry.put("callId", callId);
        entry.put("rawContent", raw);
        synchronized (lock) {
            stepCounter = Math.max(stepCounter, resolvedStep);
            totalToolCalls++;
            appendEntryLocked(entry);
            if (callId != null && !callId.isEmpty()) {
                toolEntriesByCallId.put(callId, entry);
            }
        }
        return entry;
    }

    Map<String, Object> updateToolPhase(String callId, String status, String summary) {
        synchronized (lock) {
            Map<String, Object> entry = callId == null ? null : toolEntriesByCallId.get(callId);
            if (entry == null) {
                return null;
            }
            if (status != null) {
                entry.put("status", status);
            }
            if (summary != null) {
                entry.put("phaseNote", summary);
            }
            return new LinkedHashMap<String, Object>(entry);
        }
    }

    Map<String, Object> recordToolFinished(String callId,
                                           String summary,
                                           String rawOutput,
                                           boolean failed,
                                           long durationMs,
                                           Map<String, Object> diff) {
        synchronized (lock) {
            Map<String, Object> entry = callId == null ? null : toolEntriesByCallId.get(callId);
            if (entry == null) {
                return null;
            }
            entry.put("status", failed ? "error" : "completed");
            entry.put("durationMs", Long.valueOf(durationMs));
            entry.put("failed", Boolean.valueOf(failed));
            entry.put("summary", summary == null ? (failed ? "Failed" : "Done") : summary);
            String clippedOut = rawOutput != null && !rawOutput.isEmpty() ? clipPreview(rawOutput) : clipPreview(summary);
            entry.put("preview", clippedOut);
            if (diff != null) {
                entry.put("diff", diff);
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> raw = (Map<String, Object>) entry.get("rawContent");
            if (raw != null) {
                raw.put("output", clippedOut);
                raw.put("summary", summary);
                raw.put("failed", Boolean.valueOf(failed));
                raw.put("durationMs", Long.valueOf(durationMs));
            }
            if (failed) {
                totalErrors++;
            }
            lastModelVisibleMs = System.currentTimeMillis();
            return new LinkedHashMap<String, Object>(entry);
        }
    }

    Map<String, Object> recordThinkingEntry(int turnNumber,
                                            int stepNumber,
                                            int requestNumber,
                                            String turnId,
                                            String model,
                                            String thinking,
                                            long startedAtMs,
                                            long ttftMs,
                                            long durationMs,
                                            boolean cancelled) {
        if (thinking == null || thinking.trim().isEmpty()) {
            return null;
        }
        Map<String, Object> entry = buildThinkingEntry(
                turnNumber, stepNumber, requestNumber, turnId, model, thinking, startedAtMs, ttftMs, durationMs, cancelled);
        synchronized (lock) {
            stepCounter = Math.max(stepCounter, stepNumber);
            appendEntryLocked(entry);
        }
        return entry;
    }

    private Map<String, Object> buildThinkingEntry(int turnNumber,
                                                   int stepNumber,
                                                   int requestNumber,
                                                   String turnId,
                                                   String model,
                                                   String thinking,
                                                   long startedAtMs,
                                                   long ttftMs,
                                                   long durationMs,
                                                   boolean cancelled) {
        Map<String, Object> rb = new LinkedHashMap<String, Object>();
        rb.put("type", BlockType.REASONING.name());
        rb.put("text", thinking);
        List<Map<String, Object>> blocks = Collections.singletonList(rb);

        long genMs = ttftMs >= 0L ? Math.max(0L, durationMs - ttftMs) : durationMs;
        long estTokens = Math.max(1L, thinking.length() / 4L);
        double tps = genMs > 0L && estTokens > 0L
                ? Math.round((estTokens * 10000.0) / Math.max(50L, genMs)) / 10.0
                : 0.0;

        Map<String, Object> sourceMeta = new LinkedHashMap<String, Object>();
        sourceMeta.put("kind", "model-thinking");
        if (requestNumber > 0) {
            sourceMeta.put("requestNumber", Integer.valueOf(requestNumber));
        }
        sourceMeta.put("model", model == null ? "unknown" : model);
        sourceMeta.put("startedAtMs", Long.valueOf(startedAtMs));
        sourceMeta.put("durationMs", Long.valueOf(durationMs));
        if (ttftMs >= 0L) {
            sourceMeta.put("ttftMs", Long.valueOf(ttftMs));
            sourceMeta.put("generationMs", Long.valueOf(genMs));
        }

        Map<String, Object> raw = new LinkedHashMap<String, Object>();
        if (requestNumber > 0) {
            raw.put("requestNumber", Integer.valueOf(requestNumber));
        }
        raw.put("model", model);
        raw.put("thinking", thinking);
        raw.put("cancelled", Boolean.valueOf(cancelled));
        raw.put("startedAtMs", Long.valueOf(startedAtMs));
        raw.put("ttftMs", Long.valueOf(ttftMs));
        raw.put("generationMs", Long.valueOf(genMs));
        raw.put("durationMs", Long.valueOf(durationMs));

        String source = requestNumber > 0 ? ("思考 · 请求 #" + requestNumber) : "model:thinking";
        Map<String, Object> entry = newEntry(
                "thinking",
                "REASONING",
                source,
                turnNumber,
                Math.max(1, stepNumber),
                turnId,
                cancelled ? "aborted" : "completed",
                durationMs,
                clipOneLine(thinking, 120),
                clipPreview(thinking),
                blocks
        );
        if (requestNumber > 0) {
            entry.put("requestNumber", Integer.valueOf(requestNumber));
        }
        entry.put("startedAtMs", Long.valueOf(startedAtMs));
        if (ttftMs >= 0L) {
            entry.put("ttftMs", Long.valueOf(ttftMs));
            entry.put("generationMs", Long.valueOf(genMs));
        }
        entry.put("tokensPerSec", Double.valueOf(tps));
        entry.put("tokenCount", Long.valueOf(estTokens));
        entry.put("thinkingPreview", clipPreview(thinking));
        entry.put("sourceMeta", sourceMeta);
        entry.put("rawContent", raw);
        return entry;
    }

    private Map<String, Object> buildHistoryThinkingEntry(int turnNumber,
                                                          int stepNumber,
                                                          String turnId,
                                                          String thinking,
                                                          long ts) {
        Map<String, Object> rb = new LinkedHashMap<String, Object>();
        rb.put("type", BlockType.REASONING.name());
        rb.put("text", clipPreview(thinking));
        Map<String, Object> entry = newEntry(
                "thinking",
                "REASONING",
                "model:thinking",
                Math.max(1, turnNumber),
                Math.max(1, stepNumber),
                turnId,
                "completed",
                0L,
                clipOneLine(thinking, 120),
                clipPreview(thinking),
                Collections.singletonList(rb)
        );
        entry.put("thinkingPreview", clipPreview(thinking));
        entry.put("timestampMs", Long.valueOf(ts));
        return entry;
    }

    List<Map<String, Object>> recordAssistantStepEntries(int turnNumber,
                                                         int stepNumber,
                                                         int requestNumber,
                                                         String turnId,
                                                         String model,
                                                         String thinking,
                                                         String stepText,
                                                         long startedAtMs,
                                                         long ttftMs,
                                                         long durationMs) {
        boolean hasThinking = thinking != null && !thinking.trim().isEmpty();
        boolean hasStepText = stepText != null && !stepText.trim().isEmpty();
        List<Map<String, Object>> created = new ArrayList<Map<String, Object>>(2);

        if (hasThinking) {
            created.add(buildThinkingEntry(
                    turnNumber, stepNumber, requestNumber, turnId, model, thinking, startedAtMs, ttftMs, durationMs, false));
        }

        if (hasStepText || !hasThinking) {
            List<Map<String, Object>> blocks = new ArrayList<Map<String, Object>>();
            if (hasStepText) {
                Map<String, Object> tb = new LinkedHashMap<String, Object>();
                tb.put("type", BlockType.TEXT.name());
                tb.put("text", stepText);
                blocks.add(tb);
            }
            boolean toolCallOnly = !hasStepText;
            String summaryText = hasStepText ? clipOneLine(stepText, 120) : "(仅工具调用)";
            String previewText = hasStepText ? clipPreview(stepText) : "(仅工具调用)";
            long genMs = Math.max(0L, durationMs - Math.max(0L, ttftMs));
            long totalChars = hasStepText ? stepText.length() : 0L;
            long estTokens = totalChars > 0L ? Math.max(1L, totalChars / 4L) : 0L;
            double tps = genMs > 0L && estTokens > 0L
                    ? Math.round((estTokens * 10000.0) / Math.max(50L, genMs)) / 10.0
                    : 0.0;

            Map<String, Object> sourceMeta = new LinkedHashMap<String, Object>();
            sourceMeta.put("kind", "model-request");
            sourceMeta.put("requestNumber", Integer.valueOf(requestNumber));
            sourceMeta.put("model", model == null ? "unknown" : model);
            sourceMeta.put("toolCallOnly", Boolean.valueOf(toolCallOnly));
            sourceMeta.put("startedAtMs", Long.valueOf(startedAtMs));
            sourceMeta.put("durationMs", Long.valueOf(durationMs));
            if (ttftMs >= 0L) {
                sourceMeta.put("ttftMs", Long.valueOf(ttftMs));
                sourceMeta.put("generationMs", Long.valueOf(genMs));
            }

            Map<String, Object> raw = new LinkedHashMap<String, Object>();
            raw.put("requestNumber", Integer.valueOf(requestNumber));
            raw.put("model", model);
            if (hasStepText) {
                raw.put("output", stepText);
            }
            raw.put("toolCallOnly", Boolean.valueOf(toolCallOnly));
            raw.put("startedAtMs", Long.valueOf(startedAtMs));
            raw.put("ttftMs", Long.valueOf(ttftMs));
            raw.put("generationMs", Long.valueOf(genMs));
            raw.put("durationMs", Long.valueOf(durationMs));

            String source = hasStepText ? ("回复 · 请求 #" + requestNumber) : ("请求 #" + requestNumber);
            Map<String, Object> entry = newEntry(
                    "assistant",
                    MessageRole.ASSISTANT.name(),
                    source,
                    turnNumber,
                    Math.max(1, stepNumber),
                    turnId,
                    "completed",
                    durationMs,
                    summaryText,
                    previewText,
                    blocks
            );
            entry.put("requestNumber", Integer.valueOf(requestNumber));
            entry.put("startedAtMs", Long.valueOf(startedAtMs));
            if (ttftMs >= 0L) {
                entry.put("ttftMs", Long.valueOf(ttftMs));
                entry.put("generationMs", Long.valueOf(genMs));
            }
            entry.put("tokensPerSec", Double.valueOf(tps));
            entry.put("tokenCount", Long.valueOf(estTokens));
            entry.put("toolCallOnly", Boolean.valueOf(toolCallOnly));
            entry.put("sourceMeta", sourceMeta);
            entry.put("rawContent", raw);
            created.add(entry);
        }

        synchronized (lock) {
            stepCounter = Math.max(stepCounter, stepNumber);
            for (Map<String, Object> entry : created) {
                appendEntryLocked(entry);
            }
        }
        return created;
    }

    Map<String, Object> recordAssistantToolStep(int turnNumber,
                                                int stepNumber,
                                                int requestNumber,
                                                String turnId,
                                                String model,
                                                String thinking,
                                                long startedAtMs,
                                                long ttftMs,
                                                long durationMs) {
        return recordAssistantToolStep(
                turnNumber,
                stepNumber,
                requestNumber,
                turnId,
                model,
                thinking,
                null,
                startedAtMs,
                ttftMs,
                durationMs
        );
    }

    Map<String, Object> recordAssistantToolStep(int turnNumber,
                                                int stepNumber,
                                                int requestNumber,
                                                String turnId,
                                                String model,
                                                String thinking,
                                                String stepText,
                                                long startedAtMs,
                                                long ttftMs,
                                                long durationMs) {
        List<Map<String, Object>> created = recordAssistantStepEntries(
                turnNumber,
                stepNumber,
                requestNumber,
                turnId,
                model,
                thinking,
                stepText,
                startedAtMs,
                ttftMs,
                durationMs
        );
        return created.isEmpty() ? null : created.get(created.size() - 1);
    }

    Map<String, Object> recordAssistantCompleted(int turnNumber,
                                                 String turnId,
                                                 String model,
                                                 String thinking,
                                                 String output,
                                                 long durationMs,
                                                 boolean cancelled) {
        long now = System.currentTimeMillis();
        return recordAssistantCompleted(
                turnNumber,
                nextRequestNumber(),
                turnId,
                model,
                thinking,
                output,
                Math.max(0L, now - durationMs),
                -1L,
                durationMs,
                0L,
                cancelled,
                false
        );
    }

    List<Map<String, Object>> recordAssistantCompletedEntries(int turnNumber,
                                                              int requestNumber,
                                                              String turnId,
                                                              String model,
                                                              String thinking,
                                                              String output,
                                                              long startedAtMs,
                                                              long ttftMs,
                                                              long durationMs,
                                                              long exactTokens,
                                                              boolean cancelled,
                                                              boolean toolCallOnly) {
        boolean hasThinking = thinking != null && !thinking.trim().isEmpty();
        boolean hasOutput = output != null && !output.trim().isEmpty();
        long genMs = ttftMs >= 0L ? Math.max(0L, durationMs - ttftMs) : durationMs;
        List<Map<String, Object>> created = new ArrayList<Map<String, Object>>(2);

        int resolvedStep;
        synchronized (lock) {
            resolvedStep = Math.max(1, stepCounter);
        }

        if (hasThinking) {
            created.add(buildThinkingEntry(
                    turnNumber, resolvedStep, requestNumber, turnId, model, thinking, startedAtMs, ttftMs, durationMs, cancelled));
        }

        if (hasOutput || !hasThinking) {
            List<Map<String, Object>> blocks = new ArrayList<Map<String, Object>>();
            if (hasOutput) {
                Map<String, Object> tb = new LinkedHashMap<String, Object>();
                tb.put("type", BlockType.TEXT.name());
                tb.put("text", output);
                blocks.add(tb);
            }
            boolean effectiveToolCallOnly = toolCallOnly && !hasOutput;
            String display = hasOutput
                    ? output
                    : (effectiveToolCallOnly
                    ? "(仅工具调用)"
                    : (cancelled ? "(aborted)" : "(empty)"));
            long estTokens = ((output == null ? 0L : output.length()) + (thinking == null ? 0L : thinking.length())) / 4L;
            long tokenCount = exactTokens > 0L ? exactTokens : estTokens;
            double tps = genMs > 0L && tokenCount > 0L
                    ? Math.round((tokenCount * 10000.0) / Math.max(50L, genMs)) / 10.0
                    : 0.0;

            Map<String, Object> sourceMeta = new LinkedHashMap<String, Object>();
            sourceMeta.put("kind", "model-request");
            sourceMeta.put("requestNumber", Integer.valueOf(requestNumber));
            sourceMeta.put("model", model == null ? "unknown" : model);
            sourceMeta.put("startedAtMs", Long.valueOf(startedAtMs));
            sourceMeta.put("durationMs", Long.valueOf(durationMs));
            if (ttftMs >= 0L) {
                sourceMeta.put("ttftMs", Long.valueOf(ttftMs));
                sourceMeta.put("generationMs", Long.valueOf(genMs));
            }
            sourceMeta.put("tokenCount", Long.valueOf(tokenCount));
            sourceMeta.put("tokensPerSec", Double.valueOf(tps));

            Map<String, Object> raw = new LinkedHashMap<String, Object>();
            raw.put("requestNumber", Integer.valueOf(requestNumber));
            raw.put("model", model);
            raw.put("output", output);
            raw.put("cancelled", Boolean.valueOf(cancelled));
            raw.put("startedAtMs", Long.valueOf(startedAtMs));
            raw.put("ttftMs", Long.valueOf(ttftMs));
            raw.put("generationMs", Long.valueOf(genMs));
            raw.put("durationMs", Long.valueOf(durationMs));
            raw.put("tokenCount", Long.valueOf(tokenCount));
            raw.put("tokensPerSec", Double.valueOf(tps));

            String source = hasOutput ? ("回复 · 请求 #" + requestNumber) : ("请求 #" + requestNumber);
            Map<String, Object> entry = newEntry(
                    "assistant",
                    MessageRole.ASSISTANT.name(),
                    source,
                    turnNumber,
                    resolvedStep,
                    turnId,
                    cancelled ? "aborted" : "completed",
                    durationMs,
                    clipOneLine(display, 120),
                    display,
                    blocks
            );
            entry.put("requestNumber", Integer.valueOf(requestNumber));
            entry.put("startedAtMs", Long.valueOf(startedAtMs));
            if (ttftMs >= 0L) {
                entry.put("ttftMs", Long.valueOf(ttftMs));
                entry.put("generationMs", Long.valueOf(genMs));
            }
            entry.put("tokensPerSec", Double.valueOf(tps));
            entry.put("tokenCount", Long.valueOf(tokenCount));
            entry.put("toolCallOnly", Boolean.valueOf(effectiveToolCallOnly));
            entry.put("sourceMeta", sourceMeta);
            entry.put("rawContent", raw);
            created.add(entry);
        }

        synchronized (lock) {
            stepCounter++;
            totalOutputChars += (output == null ? 0 : output.length()) + (thinking == null ? 0 : thinking.length());
            totalGenerationMs += Math.max(1L, genMs > 0L ? genMs : durationMs);
            totalModelDurationMs += Math.max(0L, durationMs);
            if (ttftMs >= 0L) {
                totalTtftMs += ttftMs;
                ttftSampleCount++;
            }
            liveStreamOutputChars = 0L;
            liveStreamElapsedMs = 0L;
            lastModelVisibleMs = System.currentTimeMillis();
            for (Map<String, Object> entry : created) {
                appendEntryLocked(entry);
            }
        }
        return created;
    }

    Map<String, Object> recordAssistantCompleted(int turnNumber,
                                                 int requestNumber,
                                                 String turnId,
                                                 String model,
                                                 String thinking,
                                                 String output,
                                                 long startedAtMs,
                                                 long ttftMs,
                                                 long durationMs,
                                                 long exactTokens,
                                                 boolean cancelled,
                                                 boolean toolCallOnly) {
        List<Map<String, Object>> created = recordAssistantCompletedEntries(
                turnNumber,
                requestNumber,
                turnId,
                model,
                thinking,
                output,
                startedAtMs,
                ttftMs,
                durationMs,
                exactTokens,
                cancelled,
                toolCallOnly
        );
        return created.isEmpty() ? null : created.get(created.size() - 1);
    }

    List<Map<String, Object>> recordCompactCheckpoint(String compactionId,
                                                      int beforeTokens,
                                                      int afterTokens,
                                                      String summary) {
        return recordCompactCheckpoint(compactionId, beforeTokens, afterTokens, 0, 0, null, false, false, false, summary);
    }

    List<Map<String, Object>> recordCompactCheckpoint(String compactionId,
                                                      int beforeTokens,
                                                      int afterTokens,
                                                      int beforeItemCount,
                                                      int afterItemCount,
                                                      String strategy,
                                                      boolean fallbackSummary,
                                                      boolean automatic,
                                                      String summary) {
        return recordCompactCheckpoint(
                compactionId, beforeTokens, afterTokens, beforeItemCount, afterItemCount,
                strategy, fallbackSummary, automatic, false, summary
        );
    }

    List<Map<String, Object>> recordCompactCheckpoint(String compactionId,
                                                      int beforeTokens,
                                                      int afterTokens,
                                                      int beforeItemCount,
                                                      int afterItemCount,
                                                      String strategy,
                                                      boolean fallbackSummary,
                                                      boolean automatic,
                                                      boolean forkedPrefix,
                                                      String summary) {
        String cid = (compactionId == null || compactionId.trim().isEmpty())
                ? java.util.UUID.randomUUID().toString()
                : compactionId.trim();
        String body = (summary == null || summary.trim().isEmpty())
                ? "Conversation compacted (" + beforeTokens + " -> " + afterTokens + " tokens)."
                : summary.trim();
        Map<String, Object> sourceMeta = buildCompactMeta(
                cid, beforeTokens, afterTokens, beforeItemCount, afterItemCount, strategy, fallbackSummary, automatic, forkedPrefix, body);

        String notice = (automatic ? "This is an automatically generated checkpoint" : "This is a manually triggered checkpoint")
                + " condensing an earlier span of the conversation to free up context ("
                + beforeTokens + " -> " + afterTokens + " tokens).";

        List<Map<String, Object>> created = new ArrayList<Map<String, Object>>(2);
        synchronized (lock) {
            int tn = Math.max(1, turnCounter);
            int sn = Math.max(1, ++stepCounter);
            Map<String, Object> noticeEntry = recordContextInjectionLocked(
                    tn, sn, null, "compact-checkpoint", notice, sourceMeta);
            noticeEntry.put("sourceMeta", new LinkedHashMap<String, Object>(sourceMeta));
            created.add(noticeEntry);

            Map<String, Object> tb = new LinkedHashMap<String, Object>();
            tb.put("type", BlockType.TEXT.name());
            tb.put("text", body);
            Map<String, Object> compactEntry = newEntry(
                    "compact",
                    "COMPACT_CHECKPOINT",
                    "compact-checkpoint",
                    tn,
                    sn,
                    null,
                    "completed",
                    0L,
                    clipOneLine(body, 120),
                    clipPreview(body),
                    Collections.singletonList(tb)
            );
            compactEntry.put("badge", "已压缩");
            compactEntry.put("compactionId", cid);
            compactEntry.put("sourceMeta", new LinkedHashMap<String, Object>(sourceMeta));
            compactEntry.put("rawContent", new LinkedHashMap<String, Object>(sourceMeta));
            appendEntryLocked(compactEntry);
            created.add(compactEntry);
        }
        return created;
    }

    private static Map<String, Object> buildCompactMeta(String compactionId,
                                                        int beforeTokens,
                                                        int afterTokens,
                                                        int beforeItemCount,
                                                        int afterItemCount,
                                                        String strategy,
                                                        boolean fallbackSummary,
                                                        boolean automatic,
                                                        boolean forkedPrefix,
                                                        String summary) {
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        meta.put("kind", "compact-checkpoint");
        meta.put("compactionId", compactionId);
        meta.put("beforeTokens", Integer.valueOf(beforeTokens));
        meta.put("afterTokens", Integer.valueOf(afterTokens));
        meta.put("beforeItemCount", Integer.valueOf(beforeItemCount));
        meta.put("afterItemCount", Integer.valueOf(afterItemCount));
        if (strategy != null && !strategy.trim().isEmpty()) {
            meta.put("strategy", strategy);
        }
        meta.put("fallbackSummary", Boolean.valueOf(fallbackSummary));
        meta.put("automatic", Boolean.valueOf(automatic));
        meta.put("forkedPrefix", Boolean.valueOf(forkedPrefix));
        meta.put("summary", summary);
        return meta;
    }

    private static String extractPayloadThinking(Map<String, Object> payload) {
        if (payload == null) {
            return null;
        }
        Object thinking = payload.get("thinking");
        if (thinking != null && !String.valueOf(thinking).trim().isEmpty()) {
            return String.valueOf(thinking);
        }
        Object reasoning = payload.get("reasoning");
        if (reasoning != null && !String.valueOf(reasoning).trim().isEmpty()) {
            return String.valueOf(reasoning);
        }
        return null;
    }

    private static int intFromPayload(Map<String, Object> payload, String key, int fallback) {
        if (payload == null || key == null) {
            return fallback;
        }
        Object v = payload.get(key);
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        if (v != null) {
            try {
                return Integer.parseInt(String.valueOf(v).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    Map<String, Object> recordSubcall(int turnNumber,
                                      int stepNumber,
                                      String turnId,
                                      String agentCategory,
                                      String runtimeType,
                                      String label,
                                      String status,
                                      long durationMs,
                                      String summary,
                                      String outputPreview,
                                      Map<String, Object> metadata) {
        String cat = agentCategory == null ? "subagent" : agentCategory;
        String rt = runtimeType == null ? "ai4j-sdk" : runtimeType;
        Map<String, Object> sourceMeta = new LinkedHashMap<String, Object>();
        sourceMeta.put("kind", "agent-subcall");
        sourceMeta.put("agentCategory", cat);
        sourceMeta.put("runtimeType", rt);
        sourceMeta.put("label", label == null ? cat : label);
        if (metadata != null) {
            sourceMeta.putAll(metadata);
        }

        Map<String, Object> tb = new LinkedHashMap<String, Object>();
        tb.put("type", BlockType.TEXT.name());
        tb.put("text", outputPreview == null ? (summary == null ? "" : summary) : outputPreview);

        String catTag = "team".equals(cat) ? "Team" : ("worker".equals(cat) ? "Worker" : "SubAgent");
        String displayTitle = "[" + catTag + " · " + rt + "] " + (label == null ? "" : label)
                + (summary == null || summary.isEmpty() ? "" : " — " + clipOneLine(summary, 90));

        Map<String, Object> entry = newEntry(
                "subcall",
                "SUBCALL",
                catTag + ":" + rt,
                Math.max(1, turnNumber),
                Math.max(1, stepNumber),
                turnId,
                status == null ? "completed" : status,
                durationMs,
                displayTitle,
                clipPreview(outputPreview == null ? summary : outputPreview),
                Collections.singletonList(tb)
        );
        entry.put("isSubcall", Boolean.TRUE);
        entry.put("agentCategory", cat);
        entry.put("runtimeType", rt);
        entry.put("label", label);
        entry.put("sourceMeta", sourceMeta);
        entry.put("rawContent", sourceMeta);
        synchronized (lock) {
            totalSubcalls++;
            stepCounter = Math.max(stepCounter, stepNumber);
            appendEntryLocked(entry);
        }
        return entry;
    }

    Map<String, Object> recordError(int turnNumber, String turnId, String message) {
        Map<String, Object> entry = newEntry(
                "system",
                MessageRole.SYSTEM.name(),
                "error",
                turnNumber,
                Math.max(1, stepCounter),
                turnId,
                "error",
                0L,
                clipOneLine(message, 120),
                clipPreview(message),
                Collections.<Map<String, Object>>emptyList()
        );
        entry.put("rawContent", Collections.singletonMap("error", message));
        synchronized (lock) {
            totalErrors++;
            appendEntryLocked(entry);
        }
        return entry;
    }

    void updateLiveStreamProgress(int deltaChars, long elapsedMs) {
        synchronized (lock) {
            if (deltaChars > 0) {
                liveStreamOutputChars += deltaChars;
            }
            if (elapsedMs > 0L) {
                liveStreamElapsedMs = elapsedMs;
            }
        }
    }

    void recordToolDuration(long durationMs) {
        if (durationMs <= 0L) {
            return;
        }
        synchronized (lock) {
            totalToolDurationMs += durationMs;
        }
    }

    void recordPrepDuration(long prepMs) {
        if (prepMs < 0L) {
            return;
        }
        synchronized (lock) {
            lastPrepMs = prepMs;
            totalPrepMs += prepMs;
            prepSampleCount++;
        }
    }

    void recordApprovalWaitDuration(long waitMs) {
        if (waitMs <= 0L) {
            return;
        }
        synchronized (lock) {
            totalApprovalWaitMs += waitMs;
        }
    }

    void recordPromptTokenBreakdown(int systemPromptTokens, int toolDefTokens) {
        synchronized (lock) {
            if (systemPromptTokens >= 0) {
                measuredSystemPromptTokens = systemPromptTokens;
            }
            if (toolDefTokens >= 0) {
                measuredToolDefTokens = toolDefTokens;
            }
        }
    }

    void recordLoadedSkillTokens(int tokens) {
        if (tokens <= 0) {
            return;
        }
        synchronized (lock) {
            loadedSkillsTokens += tokens;
        }
    }

    void recordTurnUsage(Long inputTokens,
                         Long outputTokens,
                         Long totalTokens,
                         Long cacheReadInputTokens,
                         Long reasoningTokens) {
        recordTurnUsage(inputTokens, outputTokens, totalTokens, cacheReadInputTokens, null, reasoningTokens);
    }

    void recordTurnUsage(Long inputTokens,
                         Long outputTokens,
                         Long totalTokens,
                         Long cacheReadInputTokens,
                         Long cacheWriteInputTokens,
                         Long reasoningTokens) {
        synchronized (lock) {
            if (inputTokens != null && inputTokens.longValue() > 0L) {
                realInputTokens += inputTokens.longValue();
            }
            if (outputTokens != null && outputTokens.longValue() > 0L) {
                realOutputTokens += outputTokens.longValue();
            }
            if (totalTokens != null && totalTokens.longValue() > 0L) {
                realTotalTokens += totalTokens.longValue();
            } else if ((inputTokens != null && inputTokens.longValue() > 0L)
                    || (outputTokens != null && outputTokens.longValue() > 0L)) {
                realTotalTokens += (inputTokens == null ? 0L : Math.max(0L, inputTokens.longValue()))
                        + (outputTokens == null ? 0L : Math.max(0L, outputTokens.longValue()));
            }
            if (cacheReadInputTokens != null && cacheReadInputTokens.longValue() > 0L) {
                realCacheReadTokens += cacheReadInputTokens.longValue();
            }
            if (cacheWriteInputTokens != null && cacheWriteInputTokens.longValue() > 0L) {
                realCacheWriteTokens += cacheWriteInputTokens.longValue();
            }
            if (reasoningTokens != null && reasoningTokens.longValue() > 0L) {
                realReasoningTokens += reasoningTokens.longValue();
            }
        }
    }

    Map<String, Object> buildTrajectoryPayload(int contextTokens, int contextLimit) {
        return buildTrajectoryPayload(contextTokens, contextLimit, null);
    }

    Map<String, Object> buildTrajectoryPayload(int contextTokens, int contextLimit, ContextBreakdownInput breakdownInput) {
        synchronized (lock) {
            List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>(entries.size());
            for (Map<String, Object> e : entries) {
                copy.add(new LinkedHashMap<String, Object>(e));
            }
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("entries", copy);
            payload.put("stats", buildStatsLocked(contextTokens, contextLimit, breakdownInput));
            return payload;
        }
    }

    Map<String, Object> buildStatsSnapshot(int contextTokens, int contextLimit) {
        return buildStatsSnapshot(contextTokens, contextLimit, null);
    }

    Map<String, Object> buildStatsSnapshot(int contextTokens, int contextLimit, ContextBreakdownInput breakdownInput) {
        synchronized (lock) {
            return buildStatsLocked(contextTokens, contextLimit, breakdownInput);
        }
    }

    private Map<String, Object> buildStatsLocked(int contextTokens, int contextLimit, ContextBreakdownInput breakdownInput) {
        int userCount = 0;
        int contextCount = 0;
        int compactCount = 0;
        int thinkingCount = 0;
        int assistantCount = 0;
        int toolCount = 0;
        int subcallCount = 0;
        int systemCount = 0;
        Map<String, Integer> toolFreq = new LinkedHashMap<String, Integer>();
        for (Map<String, Object> e : entries) {
            String kind = String.valueOf(e.get("kind"));
            if ("user".equals(kind)) {
                userCount++;
            } else if ("context".equals(kind)) {
                contextCount++;
            } else if ("compact".equals(kind)) {
                compactCount++;
            } else if ("thinking".equals(kind)) {
                thinkingCount++;
            } else if ("assistant".equals(kind)) {
                assistantCount++;
            } else if ("tool".equals(kind)) {
                toolCount++;
                String tn = String.valueOf(e.get("toolName"));
                Integer prev = toolFreq.get(tn);
                toolFreq.put(tn, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
            } else if ("subcall".equals(kind)) {
                subcallCount++;
            } else {
                systemCount++;
            }
        }
        int effectiveContextTokens = Math.max(0, contextTokens);
        int effectiveContextLimit = Math.max(1024, contextLimit);
        long estOutTokens = Math.max(0L, (totalOutputChars + liveStreamOutputChars) / 4L);
        long effectiveOutTokens = realOutputTokens > 0L ? (realOutputTokens + liveStreamOutputChars / 4L) : estOutTokens;
        long effectiveGenMs = totalGenerationMs + liveStreamElapsedMs;
        int tokPerSec = effectiveGenMs > 0L
                ? (int) Math.round((effectiveOutTokens * 1000.0) / Math.max(100L, effectiveGenMs))
                : 0;
        int cacheHitPct;
        if (realInputTokens > 0L) {
            cacheHitPct = (int) Math.min(100L, Math.round((realCacheReadTokens * 100.0) / realInputTokens));
        } else {
            cacheHitPct = turnCounter <= 1 ? 0 : Math.min(96, Math.max(60, 92 - Math.min(20, contextCount / 4)));
        }
        long reportedTotalTokens = realTotalTokens > 0L
                ? (realTotalTokens + liveStreamOutputChars / 4L)
                : Math.max(effectiveContextTokens, estOutTokens);
        long uncachedInput = Math.max(0L, realInputTokens - realCacheReadTokens);
        long avgTtftMs = ttftSampleCount > 0 ? Math.round((double) totalTtftMs / ttftSampleCount) : 0L;
        long avgPrepMs = prepSampleCount > 0 ? Math.round((double) totalPrepMs / prepSampleCount) : 0L;

        int sysTokens = measuredSystemPromptTokens >= 0
                ? measuredSystemPromptTokens
                : (breakdownInput != null ? Math.max(0, breakdownInput.fallbackSystemPromptTokens) : 0);
        int mcpToolsTokens = breakdownInput != null ? Math.max(0, breakdownInput.mcpToolsTokens) : 0;
        int systemToolsTokens;
        if (measuredToolDefTokens >= 0) {
            systemToolsTokens = Math.max(0, measuredToolDefTokens - mcpToolsTokens);
        } else if (breakdownInput != null) {
            systemToolsTokens = Math.max(0, breakdownInput.fallbackSystemToolsTokens);
        } else {
            systemToolsTokens = 0;
        }
        int toolDefToks = systemToolsTokens + mcpToolsTokens;
        int mcpDeferredTokens = breakdownInput != null ? Math.max(0, breakdownInput.mcpDeferredTokens) : 0;
        int mcpToolCount = breakdownInput != null ? Math.max(0, breakdownInput.mcpToolCount) : 0;
        List<Map<String, Object>> mcpServers = (breakdownInput != null && breakdownInput.mcpServers != null)
                ? breakdownInput.mcpServers
                : Collections.<Map<String, Object>>emptyList();
        int skillsTokens = (breakdownInput != null ? Math.max(0, breakdownInput.skillsTokens) : 0) + loadedSkillsTokens;
        int memoryFilesTokens = breakdownInput != null ? Math.max(0, breakdownInput.memoryFilesTokens) : 0;
        List<Map<String, Object>> memoryFiles = (breakdownInput != null && breakdownInput.memoryFiles != null)
                ? breakdownInput.memoryFiles
                : Collections.<Map<String, Object>>emptyList();
        int messagesTokens = Math.max(
                0,
                effectiveContextTokens - sysTokens - systemToolsTokens - mcpToolsTokens - skillsTokens - memoryFilesTokens
        );
        boolean autoCompactEnabled = breakdownInput == null || breakdownInput.autoCompactEnabled;
        int autoCompactThresholdPercent = breakdownInput == null
                ? 85
                : Math.max(50, Math.min(95, breakdownInput.autoCompactThresholdPercent));
        long compactTriggerTokens = Math.round(effectiveContextLimit * autoCompactThresholdPercent / 100.0);
        int autoCompactBufferTokens = (int) Math.max(0L, effectiveContextLimit - compactTriggerTokens);
        int freeSpaceTokens = (int) Math.max(0L, compactTriggerTokens - effectiveContextTokens);
        int untilAutoCompactTokens = freeSpaceTokens;

        Map<String, Object> contextBreakdown = new LinkedHashMap<String, Object>();
        contextBreakdown.put("systemPromptTokens", Integer.valueOf(sysTokens));
        contextBreakdown.put("systemToolsTokens", Integer.valueOf(systemToolsTokens));
        contextBreakdown.put("mcpToolsTokens", Integer.valueOf(mcpToolsTokens));
        contextBreakdown.put("mcpDeferredTokens", Integer.valueOf(mcpDeferredTokens));
        contextBreakdown.put("mcpToolCount", Integer.valueOf(mcpToolCount));
        contextBreakdown.put("mcpServers", mcpServers);
        contextBreakdown.put("skillsTokens", Integer.valueOf(skillsTokens));
        contextBreakdown.put("memoryFilesTokens", Integer.valueOf(memoryFilesTokens));
        contextBreakdown.put("memoryFiles", memoryFiles);
        contextBreakdown.put("messagesTokens", Integer.valueOf(messagesTokens));
        contextBreakdown.put("autoCompactEnabled", Boolean.valueOf(autoCompactEnabled));
        contextBreakdown.put("autoCompactThresholdPercent", Integer.valueOf(autoCompactThresholdPercent));
        contextBreakdown.put("autoCompactBufferTokens", Integer.valueOf(autoCompactBufferTokens));
        contextBreakdown.put("freeSpaceTokens", Integer.valueOf(freeSpaceTokens));
        contextBreakdown.put("untilAutoCompactTokens", Integer.valueOf(untilAutoCompactTokens));

        Map<String, Object> byKind = new LinkedHashMap<String, Object>();
        byKind.put("user", Integer.valueOf(userCount));
        byKind.put("context", Integer.valueOf(contextCount));
        byKind.put("compact", Integer.valueOf(compactCount));
        byKind.put("thinking", Integer.valueOf(thinkingCount));
        byKind.put("assistant", Integer.valueOf(assistantCount));
        byKind.put("tool", Integer.valueOf(toolCount));
        byKind.put("subcall", Integer.valueOf(subcallCount));
        byKind.put("system", Integer.valueOf(systemCount));

        Map<String, Object> stats = new LinkedHashMap<String, Object>();
        stats.put("turns", Integer.valueOf(turnCounter));
        stats.put("steps", Integer.valueOf(Math.max(stepCounter, entries.size())));
        stats.put("requests", Integer.valueOf(requestCounter));
        stats.put("totalTokens", Long.valueOf(reportedTotalTokens));
        stats.put("inputTokens", Long.valueOf(realInputTokens));
        stats.put("uncachedInputTokens", Long.valueOf(uncachedInput));
        stats.put("outputTokens", Long.valueOf(effectiveOutTokens));
        stats.put("cacheReadTokens", Long.valueOf(realCacheReadTokens));
        stats.put("cacheWriteTokens", Long.valueOf(realCacheWriteTokens));
        stats.put("reasoningTokens", Long.valueOf(realReasoningTokens));
        stats.put("usageExact", Boolean.valueOf(realTotalTokens > 0L));
        stats.put("tokensPerSec", Integer.valueOf(tokPerSec));
        stats.put("cacheHitPercent", Integer.valueOf(cacheHitPct));
        stats.put("modelDurationMs", Long.valueOf(totalModelDurationMs + liveStreamElapsedMs));
        stats.put("toolDurationMs", Long.valueOf(totalToolDurationMs));
        stats.put("approvalWaitMs", Long.valueOf(totalApprovalWaitMs));
        stats.put("lastPrepMs", Long.valueOf(lastPrepMs));
        stats.put("avgPrepMs", Long.valueOf(avgPrepMs));
        stats.put("avgTtftMs", Long.valueOf(avgTtftMs));
        stats.put("contextTokens", Integer.valueOf(effectiveContextTokens));
        stats.put("contextLimit", Integer.valueOf(effectiveContextLimit));
        stats.put("systemPromptTokens", Integer.valueOf(sysTokens));
        stats.put("toolDefTokens", Integer.valueOf(toolDefToks));
        stats.put("conversationTokens", Integer.valueOf(messagesTokens));
        stats.put("contextBreakdown", contextBreakdown);
        stats.put("toolCalls", Integer.valueOf(totalToolCalls));
        stats.put("subcalls", Integer.valueOf(Math.max(totalSubcalls, subcallCount)));
        stats.put("errorCount", Integer.valueOf(totalErrors));
        stats.put("byKind", byKind);
        stats.put("toolBreakdown", toolFreq);
        return stats;
    }

    private Map<String, Object> recordContextInjectionLocked(int turnNumber,
                                                             int stepNumber,
                                                             String turnId,
                                                             String source,
                                                             String text,
                                                             Map<String, Object> raw) {
        Map<String, Object> tb = new LinkedHashMap<String, Object>();
        tb.put("type", BlockType.TEXT.name());
        tb.put("text", text);
        Map<String, Object> entry = newEntry(
                "context",
                "CONTEXT_INJECTION",
                source,
                turnNumber,
                stepNumber,
                turnId,
                "completed",
                0L,
                clipOneLine(text, 120),
                text,
                Collections.singletonList(tb)
        );
        Map<String, Object> sourceMeta = new LinkedHashMap<String, Object>();
        sourceMeta.put("kind", source == null ? "context-injection" : source);
        if (raw != null) {
            sourceMeta.putAll(raw);
        }
        Map<String, Object> rawMap = new LinkedHashMap<String, Object>();
        rawMap.put("source", source);
        rawMap.put("text", text);
        if (raw != null) {
            rawMap.putAll(raw);
        }
        entry.put("sourceMeta", sourceMeta);
        entry.put("rawContent", rawMap);
        appendEntryLocked(entry);
        return entry;
    }

    private void appendEntryLocked(Map<String, Object> entry) {
        entries.add(entry);
        while (entries.size() > MAX_ENTRIES) {
            Map<String, Object> evicted = entries.remove(0);
            Object cid = evicted == null ? null : evicted.get("callId");
            if (cid != null) {
                toolEntriesByCallId.remove(String.valueOf(cid));
            }
        }
    }

    private static Map<String, Object> sanitizeAttachmentBlock(Map<String, Object> att) {
        Map<String, Object> clean = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> kv : att.entrySet()) {
            String k = kv.getKey();
            Object v = kv.getValue();
            if (("url".equals(k) || "dataUrl".equals(k)) && v instanceof String) {
                String s = (String) v;
                if (s.length() > MAX_INLINE_URI_CHARS) {
                    clean.put(k, "[inline data omitted: " + s.length() + " chars]");
                    continue;
                }
            }
            clean.put(k, v);
        }
        return clean;
    }

    private static String clipPreview(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= MAX_PREVIEW_CHARS
                ? text
                : text.substring(0, MAX_PREVIEW_CHARS) + "\n...[truncated " + (text.length() - MAX_PREVIEW_CHARS) + " chars]";
    }

    private Map<String, Object> newEntry(String kind,
                                         String role,
                                         String source,
                                         int turnNumber,
                                         int stepNumber,
                                         String turnId,
                                         String status,
                                         long durationMs,
                                         String summary,
                                         String preview,
                                         List<Map<String, Object>> blocks) {
        int seq = seqGen.incrementAndGet();
        Map<String, Object> entry = new LinkedHashMap<String, Object>();
        entry.put("id", "tr-" + seq);
        entry.put("seq", Integer.valueOf(seq));
        entry.put("kind", kind);
        entry.put("role", role);
        entry.put("source", source);
        entry.put("turnNumber", Integer.valueOf(turnNumber));
        entry.put("stepNumber", Integer.valueOf(stepNumber));
        if (turnId != null) {
            entry.put("turnId", turnId);
        }
        entry.put("status", status);
        entry.put("durationMs", Long.valueOf(durationMs));
        entry.put("timestampMs", Long.valueOf(System.currentTimeMillis()));
        entry.put("summary", summary == null ? "" : summary);
        entry.put("preview", preview == null ? "" : preview);
        entry.put("blocks", blocks == null ? Collections.emptyList() : blocks);
        return entry;
    }

    private static List<String> diff(Set<String> target, Set<String> baseline) {
        List<String> out = new ArrayList<String>();
        for (String item : target) {
            if (!baseline.contains(item)) {
                out.add(item);
            }
        }
        return out;
    }

    private static String formatElapsed(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0) {
            return h + "h " + m + "m " + s + "s";
        }
        if (m > 0) {
            return m + "m " + s + "s";
        }
        return s + "s";
    }

    private static String clipOneLine(String text, int max) {
        if (text == null) {
            return "";
        }
        String flat = text.replace("\r", "").replace("\n", " ").trim();
        return flat.length() <= max ? flat : flat.substring(0, Math.max(0, max - 3)) + "...";
    }
}
