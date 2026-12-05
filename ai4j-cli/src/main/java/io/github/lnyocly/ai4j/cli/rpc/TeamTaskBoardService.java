package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Shared Agent Team Task Board anchored to the root session (aligned with
 * DeepSeek Harness {@code @deepseek-ai/dsh-agent-team}).
 *
 * <p>Provides:
 * <ul>
 *   <li>DAG task dependencies ({@code blockedBy}) with cycle detection and derived {@code ready} state.</li>
 *   <li>Strict compare-and-set ({@code expectedRevision}) optimistic locking across concurrent teammates.</li>
 *   <li>Advisory workspace-relative {@code writeScopes} with live overlap warnings.</li>
 *   <li>Durable JSON persistence per workspace/session without deleting tasks when Team mode is toggled off.</li>
 * </ul>
 */
final class TeamTaskBoardService {

    interface ChangeListener {
        void onBoardChanged(Map<String, Object> snapshot);
    }

    static final String STATUS_PENDING = "pending";
    static final String STATUS_IN_PROGRESS = "in_progress";
    static final String STATUS_COMPLETED = "completed";
    static final String STATUS_DELETED = "deleted";

    private final Object lock = new Object();
    private final Path storageDir;
    private final ChangeListener changeListener;
    private final Map<String, TaskRecord> tasks = new LinkedHashMap<String, TaskRecord>();
    private String sessionId = "default";
    private boolean enabled;
    private int nextTaskSeq = 1;
    private long boardRevision = 1L;

    TeamTaskBoardService(Path workspacePath, boolean defaultEnabled, ChangeListener changeListener) {
        this.storageDir = workspacePath == null
                ? null
                : workspacePath.toAbsolutePath().normalize().resolve(".ai4j").resolve("team-board");
        this.enabled = defaultEnabled;
        this.changeListener = changeListener;
    }

    void bindSession(String newSessionId, boolean defaultEnabled) {
        String normalized = (newSessionId == null || newSessionId.trim().isEmpty()) ? "default" : newSessionId.trim();
        Map<String, Object> snap;
        synchronized (lock) {
            if (normalized.equals(this.sessionId) && !tasks.isEmpty()) {
                return;
            }
            this.sessionId = normalized;
            this.tasks.clear();
            this.nextTaskSeq = 1;
            this.boardRevision = 1L;
            this.enabled = defaultEnabled;
            loadFromDiskLocked();
            snap = buildSnapshotLocked();
        }
        notifyChanged(snap);
    }

    boolean isEnabled() {
        synchronized (lock) {
            return enabled;
        }
    }

    Map<String, Object> setEnabled(boolean nextEnabled) {
        Map<String, Object> snap;
        synchronized (lock) {
            if (this.enabled != nextEnabled) {
                this.enabled = nextEnabled;
                this.boardRevision++;
                saveToDiskLocked();
            }
            snap = buildSnapshotLocked();
        }
        notifyChanged(snap);
        return snap;
    }

    Map<String, Object> buildSnapshot() {
        synchronized (lock) {
            return buildSnapshotLocked();
        }
    }

    Map<String, Object> createTask(String subject,
                                   String description,
                                   List<String> blockedBy,
                                   List<String> writeScopes) {
        String cleanSubject = requireNonBlank(subject, "subject");
        String cleanDescription = requireNonBlank(description, "description");
        List<String> cleanScopes = validateWriteScopes(writeScopes);

        Map<String, Object> view;
        Map<String, Object> snap;
        synchronized (lock) {
            ensureEnabledLocked("team_task_create");
            List<String> cleanDeps = validateDependenciesLocked(null, blockedBy);
            String id = "task-" + (nextTaskSeq++);
            long now = System.currentTimeMillis();
            TaskRecord rec = new TaskRecord(
                    id,
                    1,
                    cleanSubject,
                    cleanDescription,
                    STATUS_PENDING,
                    null,
                    cleanDeps,
                    cleanScopes,
                    now,
                    now
            );
            tasks.put(id, rec);
            boardRevision++;
            saveToDiskLocked();
            view = toTaskViewLocked(rec);
            snap = buildSnapshotLocked();
        }
        notifyChanged(snap);
        return view;
    }

    Map<String, Object> listTasks(String statusFilter,
                                  String ownerFilter,
                                  Boolean unownedFilter,
                                  Boolean readyFilter,
                                  int cursor,
                                  int limit) {
        if (cursor < 0) {
            throw new IllegalArgumentException("cursor must be a non-negative integer");
        }
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be an integer from 1 through 100");
        }
        String normOwner = trimToNull(ownerFilter);
        if (normOwner != null && unownedFilter != null) {
            throw new IllegalArgumentException("owner and unowned filters cannot be combined");
        }
        String normStatus = trimToNull(statusFilter);
        if (normStatus != null) {
            normStatus = normStatus.toLowerCase(Locale.ROOT);
            if (!STATUS_PENDING.equals(normStatus) && !STATUS_IN_PROGRESS.equals(normStatus)
                    && !STATUS_COMPLETED.equals(normStatus)) {
                throw new IllegalArgumentException("Invalid status filter: " + statusFilter);
            }
        }

        synchronized (lock) {
            ensureEnabledLocked("team_task_list");
            List<Map<String, Object>> filtered = new ArrayList<Map<String, Object>>();
            for (TaskRecord rec : tasks.values()) {
                if (STATUS_DELETED.equals(rec.status)) {
                    continue;
                }
                if (normStatus != null && !normStatus.equals(rec.status)) {
                    continue;
                }
                if (normOwner != null && (rec.owner == null || !normOwner.equalsIgnoreCase(rec.owner))) {
                    continue;
                }
                if (unownedFilter != null) {
                    boolean isUnowned = rec.owner == null || rec.owner.isEmpty();
                    if (unownedFilter.booleanValue() != isUnowned) {
                        continue;
                    }
                }
                boolean isReady = isTaskReadyLocked(rec);
                if (readyFilter != null && readyFilter.booleanValue() != isReady) {
                    continue;
                }
                filtered.add(toTaskViewLocked(rec));
            }
            int from = Math.min(cursor, filtered.size());
            int to = Math.min(filtered.size(), from + limit);
            List<Map<String, Object>> page = new ArrayList<Map<String, Object>>(filtered.subList(from, to));

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("tasks", page);
            if (to < filtered.size()) {
                out.put("nextCursor", Integer.valueOf(to));
            }
            return out;
        }
    }

    Map<String, Object> getTask(String taskId) {
        String id = requireNonBlank(taskId, "task_id");
        synchronized (lock) {
            ensureEnabledLocked("team_task_get");
            TaskRecord rec = tasks.get(id);
            if (rec == null) {
                throw new IllegalArgumentException("Shared task not found: " + id);
            }
            return toTaskViewLocked(rec);
        }
    }

    Map<String, Object> updateTask(String taskId,
                                   int expectedRevision,
                                   String action,
                                   String callerName,
                                   String subject,
                                   String description,
                                   List<String> blockedBy,
                                   boolean hasWriteScopes,
                                   List<String> writeScopes,
                                   String owner) {
        String id = requireNonBlank(taskId, "task_id");
        String normAction = requireNonBlank(action, "action").toLowerCase(Locale.ROOT);
        String actor = trimToNull(callerName);
        if (actor == null) {
            actor = "lead";
        }

        Map<String, Object> view;
        Map<String, Object> snap;
        synchronized (lock) {
            ensureEnabledLocked("team_task_update");
            TaskRecord rec = tasks.get(id);
            if (rec == null) {
                throw new IllegalArgumentException("Shared task not found: " + id);
            }
            if (STATUS_DELETED.equals(rec.status)) {
                throw new IllegalStateException("Task '" + id + "' is deleted and cannot be modified");
            }
            if (rec.revision != expectedRevision) {
                throw new IllegalStateException("Revision mismatch for '" + id + "': expected "
                        + expectedRevision + " but current revision is " + rec.revision
                        + ". Read latest task via team_task_get or team_task_list first.");
            }

            if ("claim".equals(normAction)) {
                if (!STATUS_PENDING.equals(rec.status)) {
                    throw new IllegalStateException("Cannot claim task '" + id + "' with status '" + rec.status + "'");
                }
                if (!isTaskReadyLocked(rec)) {
                    throw new IllegalStateException("Task '" + id + "' is blocked by unfinished dependencies: " + rec.blockedBy);
                }
                if (rec.owner != null && !rec.owner.isEmpty() && !rec.owner.equalsIgnoreCase(actor)
                        && !"lead".equalsIgnoreCase(actor)) {
                    throw new IllegalStateException("Task '" + id + "' is already assigned to '" + rec.owner + "'");
                }
                rec.status = STATUS_IN_PROGRESS;
                rec.owner = actor;
            } else if ("release".equals(normAction)) {
                if (!STATUS_IN_PROGRESS.equals(rec.status) && !STATUS_PENDING.equals(rec.status)) {
                    throw new IllegalStateException("Cannot release task '" + id + "' with status '" + rec.status + "'");
                }
                rec.status = STATUS_PENDING;
                rec.owner = null;
            } else if ("edit".equals(normAction)) {
                String nextSubj = trimToNull(subject);
                String nextDesc = trimToNull(description);
                if (nextSubj != null) {
                    rec.subject = nextSubj;
                }
                if (nextDesc != null) {
                    rec.description = nextDesc;
                }
                if (hasWriteScopes) {
                    rec.writeScopes = validateWriteScopes(writeScopes);
                }
            } else if ("set_dependencies".equals(normAction)) {
                rec.blockedBy = validateDependenciesLocked(rec.id, blockedBy);
            } else if ("complete".equals(normAction)) {
                if (!STATUS_IN_PROGRESS.equals(rec.status) && !STATUS_PENDING.equals(rec.status)) {
                    throw new IllegalStateException("Task '" + id + "' is already " + rec.status);
                }
                rec.status = STATUS_COMPLETED;
                if (rec.owner == null || rec.owner.isEmpty()) {
                    rec.owner = actor;
                }
            } else if ("reopen".equals(normAction)) {
                if (!STATUS_COMPLETED.equals(rec.status)) {
                    throw new IllegalStateException("Only completed tasks can be reopened (current: " + rec.status + ")");
                }
                rec.status = STATUS_PENDING;
            } else if ("reassign".equals(normAction)) {
                String nextOwner = trimToNull(owner);
                rec.owner = nextOwner;
                if (nextOwner == null && STATUS_IN_PROGRESS.equals(rec.status)) {
                    rec.status = STATUS_PENDING;
                }
            } else if ("delete".equals(normAction)) {
                rec.status = STATUS_DELETED;
                rec.owner = null;
            } else {
                throw new IllegalArgumentException("Unsupported team_task_update action: " + action);
            }

            rec.revision++;
            rec.updatedAtMs = System.currentTimeMillis();
            boardRevision++;
            saveToDiskLocked();
            view = toTaskViewLocked(rec);
            snap = buildSnapshotLocked();
        }
        notifyChanged(snap);
        return view;
    }

    private void ensureEnabledLocked(String toolName) {
        if (!enabled) {
            throw new IllegalStateException(toolName + " is unavailable while Agent Teams is disabled for this session.");
        }
    }

    private List<String> validateDependenciesLocked(String selfId, List<String> blockedBy) {
        if (blockedBy == null || blockedBy.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> dedup = new LinkedHashSet<String>();
        for (String dep : blockedBy) {
            String d = trimToNull(dep);
            if (d == null) {
                continue;
            }
            if (selfId != null && selfId.equals(d)) {
                throw new IllegalArgumentException("Task cannot depend on itself: " + selfId);
            }
            TaskRecord target = tasks.get(d);
            if (target == null || STATUS_DELETED.equals(target.status)) {
                throw new IllegalArgumentException("Dependency task not found: " + d);
            }
            if (selfId != null && hasPathLocked(d, selfId, new HashSet<String>())) {
                throw new IllegalArgumentException("Circular dependency detected between '" + selfId + "' and '" + d + "'");
            }
            dedup.add(d);
        }
        return new ArrayList<String>(dedup);
    }

    private boolean hasPathLocked(String fromId, String targetId, Set<String> visited) {
        if (!visited.add(fromId)) {
            return false;
        }
        TaskRecord rec = tasks.get(fromId);
        if (rec == null || STATUS_DELETED.equals(rec.status)) {
            return false;
        }
        for (String next : rec.blockedBy) {
            if (targetId.equals(next) || hasPathLocked(next, targetId, visited)) {
                return true;
            }
        }
        return false;
    }

    private boolean isTaskReadyLocked(TaskRecord rec) {
        if (!STATUS_PENDING.equals(rec.status)) {
            return false;
        }
        for (String depId : rec.blockedBy) {
            TaskRecord dep = tasks.get(depId);
            if (dep != null && !STATUS_DELETED.equals(dep.status) && !STATUS_COMPLETED.equals(dep.status)) {
                return false;
            }
        }
        return true;
    }

    private List<String> computeWriteScopeWarningsLocked(TaskRecord rec) {
        if (rec.writeScopes == null || rec.writeScopes.isEmpty()
                || STATUS_COMPLETED.equals(rec.status) || STATUS_DELETED.equals(rec.status)) {
            return Collections.emptyList();
        }
        List<String> warnings = new ArrayList<String>();
        for (TaskRecord other : tasks.values()) {
            if (other.id.equals(rec.id) || STATUS_COMPLETED.equals(other.status)
                    || STATUS_DELETED.equals(other.status) || other.writeScopes.isEmpty()) {
                continue;
            }
            for (String s1 : rec.writeScopes) {
                for (String s2 : other.writeScopes) {
                    if (scopesOverlap(s1, s2)) {
                        warnings.add("Overlaps write scope '" + s1 + "' with " + other.id + " ('" + s2 + "')");
                        break;
                    }
                }
            }
        }
        return warnings;
    }

    private static boolean scopesOverlap(String a, String b) {
        String p1 = normalizeScope(a);
        String p2 = normalizeScope(b);
        if (p1.equals(p2)) {
            return true;
        }
        return p1.startsWith(p2 + "/") || p2.startsWith(p1 + "/");
    }

    private static String normalizeScope(String raw) {
        String s = raw.replace('\\', '/').trim();
        while (s.startsWith("./")) {
            s = s.substring(2);
        }
        while (s.endsWith("/") && s.length() > 1) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static List<String> validateWriteScopes(List<String> writeScopes) {
        if (writeScopes == null || writeScopes.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> clean = new LinkedHashSet<String>();
        for (String raw : writeScopes) {
            String s = trimToNull(raw);
            if (s == null) {
                continue;
            }
            String norm = normalizeScope(s);
            if (norm.startsWith("/") || norm.matches("^[A-Za-z]:.*")) {
                throw new IllegalArgumentException("write_scopes must be workspace-relative (no absolute paths): " + raw);
            }
            for (String seg : norm.split("/")) {
                if ("..".equals(seg)) {
                    throw new IllegalArgumentException("write_scopes must not contain '..' segments: " + raw);
                }
            }
            clean.add(norm);
        }
        return new ArrayList<String>(clean);
    }

    private Map<String, Object> toTaskViewLocked(TaskRecord rec) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", rec.id);
        m.put("revision", Integer.valueOf(rec.revision));
        m.put("subject", rec.subject);
        m.put("description", rec.description);
        m.put("status", rec.status);
        if (rec.owner != null && !rec.owner.isEmpty()) {
            m.put("owner", rec.owner);
        }
        m.put("blockedBy", new ArrayList<String>(rec.blockedBy));
        m.put("writeScopes", new ArrayList<String>(rec.writeScopes));
        m.put("ready", Boolean.valueOf(isTaskReadyLocked(rec)));
        m.put("writeScopeWarnings", computeWriteScopeWarningsLocked(rec));
        return m;
    }

    private Map<String, Object> buildSnapshotLocked() {
        List<Map<String, Object>> inProgress = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> pending = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> completed = new ArrayList<Map<String, Object>>();
        int blockedCount = 0;

        for (TaskRecord rec : tasks.values()) {
            if (STATUS_DELETED.equals(rec.status)) {
                continue;
            }
            Map<String, Object> view = toTaskViewLocked(rec);
            if (STATUS_IN_PROGRESS.equals(rec.status)) {
                inProgress.add(view);
            } else if (STATUS_PENDING.equals(rec.status)) {
                if (!Boolean.TRUE.equals(view.get("ready"))) {
                    blockedCount++;
                }
                pending.add(view);
            } else if (STATUS_COMPLETED.equals(rec.status)) {
                completed.add(view);
            }
        }
        // DSH UI ordering: in_progress (creation order), pending (creation order), completed (reverse creation order)
        Collections.reverse(completed);
        List<Map<String, Object>> ordered = new ArrayList<Map<String, Object>>(
                inProgress.size() + pending.size() + completed.size());
        ordered.addAll(inProgress);
        ordered.addAll(pending);
        ordered.addAll(completed);

        Map<String, Object> counts = new LinkedHashMap<String, Object>();
        counts.put("inProgress", Integer.valueOf(inProgress.size()));
        counts.put("pending", Integer.valueOf(pending.size()));
        counts.put("blocked", Integer.valueOf(blockedCount));
        counts.put("completed", Integer.valueOf(completed.size()));
        counts.put("total", Integer.valueOf(ordered.size()));

        Map<String, Object> snap = new LinkedHashMap<String, Object>();
        snap.put("enabled", Boolean.valueOf(enabled));
        snap.put("sessionId", sessionId);
        snap.put("revision", Long.valueOf(boardRevision));
        snap.put("counts", counts);
        snap.put("tasks", ordered);
        return snap;
    }

    private Path sessionFileLocked() {
        if (storageDir == null) {
            return null;
        }
        String safe = sessionId.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (safe.isEmpty()) {
            safe = "default";
        }
        return storageDir.resolve(safe + ".json");
    }

    private void loadFromDiskLocked() {
        Path file = sessionFileLocked();
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            ObjectNode root = CliJson.parseObject(Files.readAllBytes(file));
            if (root == null) {
                return;
            }
            if (root.has("enabled") && root.get("enabled").isBoolean()) {
                this.enabled = root.get("enabled").asBoolean(this.enabled);
            }
            if (root.has("nextTaskSeq") && root.get("nextTaskSeq").isNumber()) {
                this.nextTaskSeq = Math.max(1, root.get("nextTaskSeq").asInt(1));
            }
            if (root.has("boardRevision") && root.get("boardRevision").isNumber()) {
                this.boardRevision = Math.max(1L, root.get("boardRevision").asLong(1L));
            }
            JsonNode arr = root.get("tasks");
            if (arr instanceof ArrayNode) {
                for (JsonNode n : arr) {
                    if (!n.isObject()) continue;
                    String id = CliJson.getString((ObjectNode) n, "id");
                    if (id == null || id.trim().isEmpty()) continue;
                    TaskRecord rec = new TaskRecord(
                            id,
                            n.has("revision") ? Math.max(1, n.get("revision").asInt(1)) : 1,
                            firstNonBlank(CliJson.getString((ObjectNode) n, "subject"), id),
                            firstNonBlank(CliJson.getString((ObjectNode) n, "description"), ""),
                            firstNonBlank(CliJson.getString((ObjectNode) n, "status"), STATUS_PENDING),
                            trimToNull(CliJson.getString((ObjectNode) n, "owner")),
                            readStringList(n.get("blockedBy")),
                            readStringList(n.get("writeScopes")),
                            n.has("createdAtMs") ? n.get("createdAtMs").asLong(0L) : 0L,
                            n.has("updatedAtMs") ? n.get("updatedAtMs").asLong(0L) : 0L
                    );
                    tasks.put(id, rec);
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void saveToDiskLocked() {
        Path file = sessionFileLocked();
        if (file == null) {
            return;
        }
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            List<Map<String, Object>> serialized = new ArrayList<Map<String, Object>>();
            for (TaskRecord rec : tasks.values()) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("id", rec.id);
                m.put("revision", Integer.valueOf(rec.revision));
                m.put("subject", rec.subject);
                m.put("description", rec.description);
                m.put("status", rec.status);
                if (rec.owner != null) {
                    m.put("owner", rec.owner);
                }
                m.put("blockedBy", rec.blockedBy);
                m.put("writeScopes", rec.writeScopes);
                m.put("createdAtMs", Long.valueOf(rec.createdAtMs));
                m.put("updatedAtMs", Long.valueOf(rec.updatedAtMs));
                serialized.add(m);
            }
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("sessionId", sessionId);
            root.put("enabled", Boolean.valueOf(enabled));
            root.put("nextTaskSeq", Integer.valueOf(nextTaskSeq));
            root.put("boardRevision", Long.valueOf(boardRevision));
            root.put("tasks", serialized);
            Files.write(file, CliJson.toPrettyJsonBytes(root));
        } catch (IOException ignored) {
        }
    }

    private void notifyChanged(Map<String, Object> snapshot) {
        if (changeListener != null && snapshot != null) {
            try {
                changeListener.onBoardChanged(snapshot);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static List<String> readStringList(JsonNode node) {
        if (!(node instanceof ArrayNode)) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (JsonNode item : node) {
            if (item != null && item.isTextual()) {
                String s = item.asText().trim();
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    private static String requireNonBlank(String value, String field) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String a, String b) {
        String t = trimToNull(a);
        return t != null ? t : b;
    }

    private static final class TaskRecord {
        final String id;
        int revision;
        String subject;
        String description;
        String status;
        String owner;
        List<String> blockedBy;
        List<String> writeScopes;
        final long createdAtMs;
        long updatedAtMs;

        TaskRecord(String id,
                   int revision,
                   String subject,
                   String description,
                   String status,
                   String owner,
                   List<String> blockedBy,
                   List<String> writeScopes,
                   long createdAtMs,
                   long updatedAtMs) {
            this.id = id;
            this.revision = revision;
            this.subject = subject;
            this.description = description;
            this.status = status;
            this.owner = owner;
            this.blockedBy = blockedBy == null ? Collections.<String>emptyList() : new ArrayList<String>(blockedBy);
            this.writeScopes = writeScopes == null ? Collections.<String>emptyList() : new ArrayList<String>(writeScopes);
            this.createdAtMs = createdAtMs;
            this.updatedAtMs = updatedAtMs;
        }
    }
}
