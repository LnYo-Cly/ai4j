package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;

/**
 * Durable per-workspace session metadata store ({@code <workspace>/.ai4j/session-meta.json}).
 *
 * <p>Stores user or LLM-generated session titles, manual rename locks, pin state, archive flags
 * ({@code archived}, {@code archivedAt}), weak session-to-task reference indexes ({@code linkedTaskIds},
 * {@code lastTaskId}), and sanitizes legacy checkpoint summaries so system boilerplate
 * (e.g. "Constraints &amp; Preferences") never leaks into the sidebar session list.
 *
 * <p><strong>Non-cascading lifecycle invariant:</strong> archiving or deleting a session ONLY updates
 * or removes session-side metadata in {@code session-meta.json} and NEVER cascades to close, cancel,
 * or mutate any governed Harness task, execution, submission, or evidence in the project ledger.
 */
final class SessionMetadataStore {

    static final String SOURCE_USER = "user";
    static final String SOURCE_LLM = "llm";
    static final String SOURCE_FALLBACK = "fallback";

    private static final ConcurrentMap<String, WeakReference<SessionMetadataStore>> LIVE_STORES =
            new ConcurrentHashMap<String, WeakReference<SessionMetadataStore>>();

    private static final Pattern XML_BLOCK_PATTERN = Pattern.compile(
            "<(?:goal_activated|goal_round|plan_mode|attachments|system|context)[^>]*>[\\s\\S]*?</(?:goal_activated|goal_round|plan_mode|attachments|system|context)>",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern THINK_BLOCK_PATTERN = Pattern.compile(
            "<think>[\\s\\S]*?</think>",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TITLE_TAG_PATTERN = Pattern.compile(
            "<title>([\\s\\S]*?)</title>",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SPECIAL_TOKEN_OR_TOOL_ARTIFACT_PATTERN = Pattern.compile(
            "<\\s*[|\\uFF5C][^>\\r\\n]*[|\\uFF5C][^>\\r\\n]*>|<\\s*/?\\s*(?:dsml|function_calls?|tool_call|invoke|antml:function_calls)\\b[^>]*>",
            Pattern.CASE_INSENSITIVE
    );

    private final Object lock = new Object();
    private final Path metaFile;
    private final String scopeKey;
    private final Map<String, SessionMeta> entries = new LinkedHashMap<String, SessionMeta>();

    SessionMetadataStore(Path workspacePath) {
        Path normalized = workspacePath == null ? null : workspacePath.toAbsolutePath().normalize();
        this.metaFile = normalized == null ? null : normalized.resolve(".ai4j").resolve("session-meta.json");
        this.scopeKey = normalized == null ? null : normalizeScopeKey(normalized.toString());
        loadFromDisk();
        if (this.scopeKey != null) {
            LIVE_STORES.put(this.scopeKey, new WeakReference<SessionMetadataStore>(this));
        }
    }

    static SessionMetadataStore resolveForScope(String scopeKey) {
        String norm = normalizeScopeKey(scopeKey);
        if (norm == null) {
            return null;
        }
        WeakReference<SessionMetadataStore> ref = LIVE_STORES.get(norm);
        SessionMetadataStore live = ref == null ? null : ref.get();
        if (live != null) {
            return live;
        }
        try {
            Path ws = Paths.get(scopeKey.trim()).toAbsolutePath().normalize();
            Path diskMeta = ws.resolve(".ai4j").resolve("session-meta.json");
            if (Files.isRegularFile(diskMeta)) {
                return new SessionMetadataStore(ws);
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    static void linkTaskForScope(String scopeKey, String sessionId, String taskId) {
        String cleanSid = trimToNull(sessionId);
        String cleanTid = trimToNull(taskId);
        if (cleanSid == null || cleanTid == null) {
            return;
        }
        String norm = normalizeScopeKey(scopeKey);
        if (norm == null) {
            return;
        }
        WeakReference<SessionMetadataStore> ref = LIVE_STORES.get(norm);
        SessionMetadataStore store = ref == null ? null : ref.get();
        if (store == null) {
            try {
                Path ws = Paths.get(scopeKey.trim()).toAbsolutePath().normalize();
                if (Files.isDirectory(ws)) {
                    store = new SessionMetadataStore(ws);
                }
            } catch (RuntimeException ignored) {
                return;
            }
        }
        if (store != null) {
            store.linkTask(cleanSid, cleanTid);
        }
    }

    SessionMeta get(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) {
            return null;
        }
        synchronized (lock) {
            SessionMeta m = entries.get(sessionId.trim());
            return m == null ? null : m.copy();
        }
    }

    boolean needsAutoTitle(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) {
            return false;
        }
        synchronized (lock) {
            SessionMeta m = entries.get(sessionId.trim());
            if (m == null) {
                return true;
            }
            return !SOURCE_USER.equals(m.titleSource) && !SOURCE_LLM.equals(m.titleSource);
        }
    }

    void setFallbackTitleIfEmpty(String sessionId, String rawPrompt) {
        String id = trimToNull(sessionId);
        if (id == null) {
            return;
        }
        String fallback = sanitizeFallbackSummary(rawPrompt);
        if (fallback == null) {
            return;
        }
        synchronized (lock) {
            SessionMeta m = entries.get(id);
            if (m != null && (SOURCE_USER.equals(m.titleSource) || SOURCE_LLM.equals(m.titleSource))) {
                return;
            }
            if (m == null) {
                m = new SessionMeta();
                entries.put(id, m);
            }
            if (m.title == null || m.title.isEmpty()) {
                m.title = fallback;
                m.titleSource = SOURCE_FALLBACK;
                m.updatedAt = System.currentTimeMillis();
                saveToDiskLocked();
            }
        }
    }

    boolean setAutoTitle(String sessionId, String rawTitle) {
        return setAutoTitle(sessionId, rawTitle, false);
    }

    boolean setAutoTitle(String sessionId, String rawTitle, boolean force) {
        String id = trimToNull(sessionId);
        String cleaned = cleanLlmTitle(rawTitle);
        if (id == null || cleaned == null) {
            return false;
        }
        synchronized (lock) {
            SessionMeta m = entries.get(id);
            if (!force && m != null && SOURCE_USER.equals(m.titleSource)) {
                return false;
            }
            if (m == null) {
                m = new SessionMeta();
                entries.put(id, m);
            }
            m.title = cleaned;
            m.titleSource = SOURCE_LLM;
            m.updatedAt = System.currentTimeMillis();
            saveToDiskLocked();
            return true;
        }
    }

    SessionMeta rename(String sessionId, String newTitle) {
        String id = requireId(sessionId);
        String cleaned = trimToNull(newTitle);
        if (cleaned == null) {
            throw new IllegalArgumentException("title is required");
        }
        if (cleaned.length() > 80) {
            cleaned = cleaned.substring(0, 80).trim();
        }
        synchronized (lock) {
            SessionMeta m = entries.get(id);
            if (m == null) {
                m = new SessionMeta();
                entries.put(id, m);
            }
            m.title = cleaned;
            m.titleSource = SOURCE_USER;
            m.updatedAt = System.currentTimeMillis();
            saveToDiskLocked();
            return m.copy();
        }
    }

    SessionMeta setPinned(String sessionId, boolean pinned) {
        String id = requireId(sessionId);
        synchronized (lock) {
            SessionMeta m = entries.get(id);
            if (m == null) {
                m = new SessionMeta();
                entries.put(id, m);
            }
            m.pinned = pinned;
            m.updatedAt = System.currentTimeMillis();
            saveToDiskLocked();
            return m.copy();
        }
    }

    /**
     * Marks a session archived or active.
     *
     * <p><strong>Non-cascading guarantee:</strong> only updates session metadata ({@code archived},
     * {@code archivedAt}, {@code pinned}, {@code updatedAt}); weak task links ({@code linkedTaskIds},
     * {@code lastTaskId}) remain intact and no Harness task or execution is ever closed or mutated.
     */
    SessionMeta setArchived(String sessionId, boolean archived) {
        String id = requireId(sessionId);
        synchronized (lock) {
            SessionMeta m = entries.get(id);
            if (m == null) {
                m = new SessionMeta();
                entries.put(id, m);
            }
            long now = System.currentTimeMillis();
            m.archived = archived;
            if (archived) {
                m.pinned = false;
                if (m.archivedAt <= 0L) {
                    m.archivedAt = now;
                }
            } else {
                m.archivedAt = 0L;
            }
            m.updatedAt = now;
            saveToDiskLocked();
            return m.copy();
        }
    }

    /**
     * Records a weak reference from {@code sessionId} to governed {@code taskId}.
     */
    SessionMeta linkTask(String sessionId, String taskId) {
        String id = requireId(sessionId);
        String cleanTaskId = trimToNull(taskId);
        if (cleanTaskId == null) {
            return get(id);
        }
        synchronized (lock) {
            SessionMeta m = entries.get(id);
            if (m == null) {
                m = new SessionMeta();
                entries.put(id, m);
            }
            if (m.linkedTaskIds == null) {
                m.linkedTaskIds = new ArrayList<String>();
            }
            if (!m.linkedTaskIds.contains(cleanTaskId)) {
                m.linkedTaskIds.add(cleanTaskId);
            }
            m.lastTaskId = cleanTaskId;
            m.updatedAt = System.currentTimeMillis();
            saveToDiskLocked();
            return m.copy();
        }
    }

    /**
     * Removes a weak reference from {@code sessionId} to {@code taskId} without mutating the task itself.
     */
    SessionMeta unlinkTask(String sessionId, String taskId) {
        String id = requireId(sessionId);
        String cleanTaskId = trimToNull(taskId);
        if (cleanTaskId == null) {
            return get(id);
        }
        synchronized (lock) {
            SessionMeta m = entries.get(id);
            if (m == null) {
                return null;
            }
            boolean changed = m.linkedTaskIds != null && m.linkedTaskIds.remove(cleanTaskId);
            if (cleanTaskId.equals(m.lastTaskId)) {
                m.lastTaskId = (m.linkedTaskIds != null && !m.linkedTaskIds.isEmpty())
                        ? m.linkedTaskIds.get(m.linkedTaskIds.size() - 1)
                        : null;
                changed = true;
            }
            if (changed) {
                m.updatedAt = System.currentTimeMillis();
                saveToDiskLocked();
            }
            return m.copy();
        }
    }

    /**
     * Finds all session IDs (active and archived) weakly linked to {@code taskId}, newest first.
     */
    List<String> findSessionsForTask(String taskId) {
        List<SessionTaskRecoverySupport.SessionTaskLink> links = findSessionLinksForTask(taskId);
        List<String> out = new ArrayList<String>(links.size());
        for (SessionTaskRecoverySupport.SessionTaskLink link : links) {
            out.add(link.sessionId);
        }
        return out;
    }

    /**
     * Finds rich weak-link descriptors for all sessions linked to {@code taskId}, newest first.
     */
    List<SessionTaskRecoverySupport.SessionTaskLink> findSessionLinksForTask(String taskId) {
        return SessionTaskRecoverySupport.findSessionLinksForTask(snapshotEntries(), taskId);
    }

    /**
     * Lists distinct task IDs weakly referenced across workspace sessions (including archived ones),
     * ordered by most recent session activity first.
     */
    List<String> findResumableTaskIds() {
        List<Map<String, Object>> refs = findResumableTasks();
        List<String> out = new ArrayList<String>(refs.size());
        for (Map<String, Object> ref : refs) {
            Object tid = ref.get("taskId");
            if (tid instanceof String && !((String) tid).isEmpty()) {
                out.add((String) tid);
            }
        }
        return out;
    }

    /**
     * Lists workspace-level weak task references across all sessions (active and archived)
     * so a brand-new session can discover and recover governed tasks from archived sessions.
     */
    List<Map<String, Object>> findResumableTasks() {
        return SessionTaskRecoverySupport.findResumableTasks(snapshotEntries());
    }

    private Map<String, SessionMeta> snapshotEntries() {
        Map<String, SessionMeta> copy = new LinkedHashMap<String, SessionMeta>();
        synchronized (lock) {
            for (Map.Entry<String, SessionMeta> e : entries.entrySet()) {
                if (e.getValue() != null) {
                    copy.put(e.getKey(), e.getValue().copy());
                }
            }
        }
        return copy;
    }

    /**
     * Populates session list row metadata (pin, archive, archive timestamp, fork lineage, and weak task links).
     */
    static void applySessionListMeta(Map<String, Object> row, SessionMeta meta, String fallbackParentSessionId) {
        if (row == null) {
            return;
        }
        boolean pinned = meta != null && meta.pinned;
        boolean archived = meta != null && meta.archived;
        row.put("pinned", Boolean.valueOf(pinned));
        row.put("archived", Boolean.valueOf(archived));
        if (archived && meta.archivedAt > 0L) {
            row.put("archivedAt", Long.valueOf(meta.archivedAt));
        }
        String parentSid = meta != null && trimToNull(meta.parentSessionId) != null
                ? meta.parentSessionId
                : trimToNull(fallbackParentSessionId);
        if (parentSid != null) {
            row.put("parentSessionId", parentSid);
        }
        if (meta != null && trimToNull(meta.forkedFromTurnId) != null) {
            row.put("forkedFromTurnId", meta.forkedFromTurnId);
        }
        if (meta != null && trimToNull(meta.worktreePath) != null) {
            row.put("worktreePath", meta.worktreePath);
        }
        if (meta != null && trimToNull(meta.lastTaskId) != null) {
            row.put("lastTaskId", meta.lastTaskId);
        }
        if (meta != null && meta.linkedTaskIds != null && !meta.linkedTaskIds.isEmpty()) {
            row.put("linkedTaskIds", new ArrayList<String>(meta.linkedTaskIds));
        }
    }

    SessionMeta setForkLineage(String sessionId,
                               String parentSessionId,
                               String forkedFromTurnId,
                               String worktreePath,
                               String title) {
        String id = requireId(sessionId);
        synchronized (lock) {
            SessionMeta m = entries.get(id);
            if (m == null) {
                m = new SessionMeta();
                entries.put(id, m);
            }
            if (trimToNull(parentSessionId) != null) {
                m.parentSessionId = trimToNull(parentSessionId);
            }
            if (trimToNull(forkedFromTurnId) != null) {
                m.forkedFromTurnId = trimToNull(forkedFromTurnId);
            }
            if (trimToNull(worktreePath) != null) {
                m.worktreePath = trimToNull(worktreePath);
            }
            if (trimToNull(title) != null) {
                String cleaned = trimToNull(title);
                if (cleaned.length() > 80) {
                    cleaned = cleaned.substring(0, 80).trim();
                }
                m.title = cleaned;
                m.titleSource = SOURCE_USER;
            }
            m.updatedAt = System.currentTimeMillis();
            saveToDiskLocked();
            return m.copy();
        }
    }

    /**
     * Removes a session entry from {@code session-meta.json}.
     *
     * <p><strong>Non-cascading guarantee:</strong> strictly deletes session-side metadata only and
     * never closes, cancels, or mutates any linked Harness task or execution in the project ledger.
     */
    void remove(String sessionId) {
        String id = trimToNull(sessionId);
        if (id == null) {
            return;
        }
        synchronized (lock) {
            if (entries.remove(id) != null) {
                saveToDiskLocked();
            }
        }
    }

    /**
     * Strips system/checkpoint boilerplate so raw coding checkpoints like
     * {@code "## Constraints & Preferences..."} never masquerade as user session titles.
     */
    static String sanitizeFallbackSummary(String raw) {
        if (raw == null) {
            return null;
        }
        String text = XML_BLOCK_PATTERN.matcher(raw).replaceAll(" ");
        text = THINK_BLOCK_PATTERN.matcher(text).replaceAll(" ");
        text = SPECIAL_TOKEN_OR_TOOL_ARTIFACT_PATTERN.matcher(text).replaceAll(" ");
        // Guard against truncated event summaries that cut off mid-<context ...> tag
        if (text.trim().matches("(?is)^<(?:con|context|goal_activated|goal_round|plan_mode|attachments|system)\\b.*")) {
            return null;
        }
        text = text.replace('\r', '\n');

        String lowerWhole = text.toLowerCase(Locale.ROOT);
        boolean structuredCheckpoint = lowerWhole.contains("## constraints & preferences")
                || lowerWhole.contains("## critical context")
                || (lowerWhole.contains("## goal") && lowerWhole.contains("## progress"));
        if (structuredCheckpoint) {
            boolean inGoalSection = false;
            for (String line : text.split("\n")) {
                String rawTrimmed = line.trim();
                if (rawTrimmed.isEmpty()) continue;
                if (rawTrimmed.startsWith("#")) {
                    String h = rawTrimmed.replaceFirst("^#+\\s*", "").trim().toLowerCase(Locale.ROOT);
                    inGoalSection = h.equals("goal") || h.equals("task") || h.equals("user request");
                    continue;
                }
                if (!inGoalSection) continue;
                String t = rawTrimmed.replaceFirst("^[-*•]\\s*", "").trim();
                if (t.isEmpty() || isBoilerplateLine(t)) continue;
                t = t.replaceAll("\\s+", " ").trim();
                return t.length() > 38 ? t.substring(0, 38).trim() + "…" : t;
            }
            return null;
        }

        String candidate = null;
        boolean inBoilerplateSection = false;
        for (String line : text.split("\n")) {
            String rawTrimmed = line.trim();
            if (rawTrimmed.isEmpty()) continue;
            boolean isHeading = rawTrimmed.startsWith("#");
            String t = rawTrimmed.replaceFirst("^#+\\s*", "").replaceFirst("^[-*•]\\s*", "").trim();
            if (t.isEmpty()) continue;
            if (isHeading) {
                String lowerHeading = t.toLowerCase(Locale.ROOT);
                if (lowerHeading.equals("goal") || lowerHeading.equals("task") || lowerHeading.equals("user request")) {
                    inBoilerplateSection = false;
                    continue;
                }
                if (isBoilerplateLine(t)) {
                    inBoilerplateSection = true;
                    continue;
                }
                inBoilerplateSection = false;
            }
            if (inBoilerplateSection) continue;
            if (isBoilerplateLine(t)) continue;
            candidate = t;
            break;
        }
        if (candidate == null) {
            return null;
        }
        candidate = candidate.replaceAll("\\s+", " ").trim();
        if (candidate.startsWith("/") && candidate.length() <= 18) {
            return candidate;
        }
        if (candidate.length() > 38) {
            return candidate.substring(0, 38).trim() + "…";
        }
        return candidate;
    }

    private static boolean isBoilerplateLine(String line) {
        String lower = line.toLowerCase(Locale.ROOT);
        return lower.startsWith("constraints & preferences")
                || lower.startsWith("constraints and preferences")
                || lower.startsWith("goal continue the current coding session")
                || lower.startsWith("continue the current coding session")
                || lower.equals("goal")
                || lower.equals("progress")
                || lower.equals("done")
                || lower.equals("in progress")
                || lower.equals("blocked")
                || lower.equals("current state")
                || lower.equals("key decisions")
                || lower.equals("decisions")
                || lower.equals("files modified")
                || lower.equals("modified files")
                || lower.equals("key files")
                || lower.equals("risks")
                || lower.equals("open questions")
                || lower.equals("next steps")
                || lower.equals("(none)")
                || lower.equals("[x] (none)")
                || lower.equals("[ ] (none)")
                || lower.startsWith("[x] previous compacted context")
                || lower.startsWith("[ ] continue from the latest")
                || lower.startsWith("1. resume from the latest")
                || lower.startsWith("resume from the latest")
                || lower.startsWith("active goal set")
                || lower.startsWith("workspace:")
                || lower.startsWith("[compaction")
                || lower.startsWith("summary of previous");
    }

    static boolean isCorruptedArtifactTitle(String title) {
        String clean = trimToNull(title);
        if (clean == null) {
            return false;
        }
        if (SPECIAL_TOKEN_OR_TOOL_ARTIFACT_PATTERN.matcher(clean).find()) {
            return true;
        }
        String lower = clean.toLowerCase(Locale.ROOT);
        return lower.contains("dsml") && (clean.contains("|") || clean.contains("\uFF5C") || clean.contains("<"));
    }

    static String cleanLlmTitle(String raw) {
        if (raw == null) {
            return null;
        }
        String text = THINK_BLOCK_PATTERN.matcher(raw).replaceAll(" ").trim();
        if (text.isEmpty() || isCorruptedArtifactTitle(text)) {
            return null;
        }
        java.util.regex.Matcher tagged = TITLE_TAG_PATTERN.matcher(text);
        if (tagged.find()) {
            text = tagged.group(1).trim();
        }
        if (text.isEmpty() || isCorruptedArtifactTitle(text)) {
            return null;
        }
        // Take first non-empty line
        String first = "";
        for (String line : text.replace('\r', '\n').split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) {
                first = t;
                break;
            }
        }
        first = first
                .replaceFirst("^(?:标题|会话标题|Title)\\s*[:：]\\s*", "")
                .replaceFirst("^#+\\s*", "")
                .replaceFirst("^[\"'「『《`]+", "")
                .replaceFirst("[\"'」』》`。.!！?？]+$", "")
                .replaceAll("\\s+", " ")
                .trim();
        if (first.isEmpty() || isBoilerplateLine(first) || isLeakedReasoningLine(first) || isCorruptedArtifactTitle(first)) {
            return null;
        }
        if (first.length() > 32) {
            first = first.substring(0, 32).trim();
        }
        return first;
    }

    private static boolean isLeakedReasoningLine(String line) {
        String lower = line.toLowerCase(Locale.ROOT);
        return lower.startsWith("we need ")
                || lower.startsWith("i need to ")
                || lower.startsWith("let me ")
                || lower.startsWith("the user ")
                || lower.startsWith("okay, ")
                || lower.startsWith("alright, ")
                || lower.startsWith("thinking:")
                || lower.startsWith("reasoning:");
    }

    private void loadFromDisk() {
        if (metaFile == null || !Files.isRegularFile(metaFile)) {
            return;
        }
        synchronized (lock) {
            try {
                ObjectNode root = CliJson.parseObject(Files.readAllBytes(metaFile));
                if (root == null) {
                    return;
                }
                JsonNode mapNode = root.has("sessions") && root.get("sessions").isObject()
                        ? root.get("sessions")
                        : root;
                Iterator<Map.Entry<String, JsonNode>> it = mapNode.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> e = it.next();
                    if (!e.getValue().isObject()) continue;
                    ObjectNode obj = (ObjectNode) e.getValue();
                    SessionMeta m = new SessionMeta();
                    m.title = trimToNull(CliJson.getString(obj, "title"));
                    m.titleSource = trimToNull(CliJson.getString(obj, "titleSource"));
                    m.pinned = obj.has("pinned") && obj.get("pinned").asBoolean(false);
                    m.archived = obj.has("archived") && obj.get("archived").asBoolean(false);
                    m.archivedAt = obj.has("archivedAt") ? obj.get("archivedAt").asLong(0L) : 0L;
                    m.updatedAt = obj.has("updatedAt") ? obj.get("updatedAt").asLong(0L) : 0L;
                    m.parentSessionId = trimToNull(CliJson.getString(obj, "parentSessionId"));
                    m.forkedFromTurnId = trimToNull(CliJson.getString(obj, "forkedFromTurnId"));
                    m.worktreePath = trimToNull(CliJson.getString(obj, "worktreePath"));
                    m.lastTaskId = trimToNull(CliJson.getString(obj, "lastTaskId"));
                    if (obj.has("linkedTaskIds") && obj.get("linkedTaskIds").isArray()) {
                        for (JsonNode tidNode : obj.get("linkedTaskIds")) {
                            String tid = tidNode == null || tidNode.isNull() ? null : trimToNull(tidNode.asText());
                            if (tid != null && !m.linkedTaskIds.contains(tid)) {
                                m.linkedTaskIds.add(tid);
                            }
                        }
                    }
                    if (m.lastTaskId != null && !m.linkedTaskIds.contains(m.lastTaskId)) {
                        m.linkedTaskIds.add(m.lastTaskId);
                    }
                    entries.put(e.getKey(), m);
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }

    private void saveToDiskLocked() {
        if (metaFile == null) {
            return;
        }
        try {
            Path parent = metaFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> serialized = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, SessionMeta> e : entries.entrySet()) {
                SessionMeta m = e.getValue();
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                if (m.title != null) row.put("title", m.title);
                if (m.titleSource != null) row.put("titleSource", m.titleSource);
                if (m.pinned) row.put("pinned", Boolean.TRUE);
                if (m.archived) row.put("archived", Boolean.TRUE);
                if (m.archived && m.archivedAt > 0L) row.put("archivedAt", Long.valueOf(m.archivedAt));
                if (m.updatedAt > 0L) row.put("updatedAt", Long.valueOf(m.updatedAt));
                if (m.parentSessionId != null) row.put("parentSessionId", m.parentSessionId);
                if (m.forkedFromTurnId != null) row.put("forkedFromTurnId", m.forkedFromTurnId);
                if (m.worktreePath != null) row.put("worktreePath", m.worktreePath);
                if (m.lastTaskId != null) row.put("lastTaskId", m.lastTaskId);
                if (m.linkedTaskIds != null && !m.linkedTaskIds.isEmpty()) {
                    row.put("linkedTaskIds", new ArrayList<String>(m.linkedTaskIds));
                }
                serialized.put(e.getKey(), row);
            }
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("sessions", serialized);
            Files.write(metaFile, CliJson.toPrettyJsonBytes(root));
        } catch (IOException ignored) {
        }
    }

    static String normalizeScopeKey(String raw) {
        String clean = trimToNull(raw);
        if (clean == null) {
            return null;
        }
        String norm = clean.replace('\\', '/');
        while (norm.length() > 1 && norm.endsWith("/")) {
            norm = norm.substring(0, norm.length() - 1);
        }
        return File.separatorChar == '\\' ? norm.toLowerCase(Locale.ROOT) : norm;
    }

    private static String requireId(String sessionId) {
        String id = trimToNull(sessionId);
        if (id == null) {
            throw new IllegalArgumentException("sessionId is required");
        }
        return id;
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    static final class SessionMeta {
        String title;
        String titleSource;
        boolean pinned;
        boolean archived;
        long archivedAt;
        long updatedAt;
        String parentSessionId;
        String forkedFromTurnId;
        String worktreePath;
        String lastTaskId;
        List<String> linkedTaskIds = new ArrayList<String>();

        SessionMeta copy() {
            SessionMeta c = new SessionMeta();
            c.title = this.title;
            c.titleSource = this.titleSource;
            c.pinned = this.pinned;
            c.archived = this.archived;
            c.archivedAt = this.archivedAt;
            c.updatedAt = this.updatedAt;
            c.parentSessionId = this.parentSessionId;
            c.forkedFromTurnId = this.forkedFromTurnId;
            c.worktreePath = this.worktreePath;
            c.lastTaskId = this.lastTaskId;
            c.linkedTaskIds = this.linkedTaskIds == null
                    ? new ArrayList<String>()
                    : new ArrayList<String>(this.linkedTaskIds);
            return c;
        }
    }
}
