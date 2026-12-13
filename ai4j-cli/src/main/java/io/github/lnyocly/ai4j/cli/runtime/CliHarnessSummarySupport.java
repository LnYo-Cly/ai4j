package io.github.lnyocly.ai4j.cli.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.LocalSqliteStoreBootstrap;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.WorkRecord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lightweight, read-only, human-centric Harness summarizer for TUI & CLI surfaces.
 *
 * <p>Operates strictly against the native {@code ai4j-harness} workspace ledger under
 * {@code .ai4j/harness/} with zero external CLI subprocess invocation.</p>
 */
public final class CliHarnessSummarySupport {

    private static final long CACHE_TTL_MS = 15000L;
    private static final List<String> SECTION_ORDER = Arrays.asList("overview", "approvals", "progress", "works", "tasks");
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter MM_DD = DateTimeFormatter.ofPattern("MM-dd");
    private static final Comparator<TaskItem> PIN_RECENT_ORDER = new Comparator<TaskItem>() {
        @Override
        public int compare(TaskItem a, TaskItem b) {
            if (a.pinned != b.pinned) {
                return a.pinned ? -1 : 1;
            }
            return Long.compare(b.updatedAtMs, a.updatedAtMs);
        }
    };

    private final Path workspaceRoot;
    private final Object cacheLock = new Object();
    private Snapshot cachedSnapshot;
    private long cachedAtMs;

    public CliHarnessSummarySupport(Path workspaceRoot) {
        this.workspaceRoot = workspaceRoot == null
                ? null
                : workspaceRoot.toAbsolutePath().normalize();
    }

    public Snapshot loadSnapshot(boolean forceRefresh) {
        long now = System.currentTimeMillis();
        synchronized (cacheLock) {
            if (!forceRefresh && cachedSnapshot != null && (now - cachedAtMs) < CACHE_TTL_MS) {
                return cachedSnapshot;
            }
        }
        Snapshot next = computeSnapshot();
        synchronized (cacheLock) {
            cachedSnapshot = next;
            cachedAtMs = System.currentTimeMillis();
        }
        return next;
    }

    public Snapshot getCachedSnapshotIfFresh() {
        synchronized (cacheLock) {
            return cachedSnapshot;
        }
    }

    private Snapshot computeSnapshot() {
        if (workspaceRoot == null || !Files.isDirectory(workspaceRoot)) {
            return Snapshot.EMPTY;
        }
        return loadFromNativeState(workspaceRoot);
    }

    public static boolean hasNativeLedger(Path root) {
        if (root == null) {
            return false;
        }
        return LocalSqliteStoreBootstrap.hasSqliteLedger(root)
                || LocalSqliteStoreBootstrap.hasLegacyFileLedger(root.resolve(".ai4j").resolve("harness"));
    }

    public static String cycleSection(String currentSection, int delta) {
        String norm = currentSection == null ? "overview" : currentSection.trim().toLowerCase(Locale.ROOT);
        int idx = SECTION_ORDER.indexOf(norm);
        if (idx < 0) {
            idx = 0;
        }
        int next = ((idx + delta) % SECTION_ORDER.size() + SECTION_ORDER.size()) % SECTION_ORDER.size();
        return SECTION_ORDER.get(next);
    }

    public List<String> renderTaskDetailLines(String taskIdOrPrefix) {
        Snapshot snap = loadSnapshot(false);
        String query = taskIdOrPrefix == null ? "" : taskIdOrPrefix.trim();
        if (query.isEmpty()) {
            return Collections.singletonList("Usage: /harness show <taskId-or-shortId>");
        }
        String norm = query.toLowerCase(Locale.ROOT);
        if (norm.startsWith("#")) {
            norm = norm.substring(1);
        }
        TaskItem matched = null;
        for (TaskItem item : snap.allTasks) {
            String tid = item.taskId == null ? "" : item.taskId.toLowerCase(Locale.ROOT);
            String shortTid = shortId(item.taskId).toLowerCase(Locale.ROOT);
            if (tid.equals(norm) || shortTid.equals(norm) || tid.contains(norm) || shortTid.startsWith(norm)) {
                matched = item;
                break;
            }
        }
        List<String> lines = new ArrayList<String>();
        if (matched == null) {
            lines.add("No task matching '" + query + "' found.");
            return lines;
        }
        lines.add("[" + formatHumanStatus(matched.status) + "] " + matched.title + " (#" + shortId(matched.taskId) + ")");
        lines.add("Task ID: " + matched.taskId);
        Path pkgDir = resolveTaskPackageDir(workspaceRoot, matched.taskId);
        if (pkgDir == null) {
            lines.add("(No local workspace package directory found for this task.)");
            return lines;
        }
        lines.add("Package: " + workspaceRoot.relativize(pkgDir).toString().replace('\\', '/'));
        List<Path> artifacts = listReadablePackageFiles(pkgDir);
        if (!artifacts.isEmpty()) {
            List<String> names = new ArrayList<String>();
            for (int i = 0; i < Math.min(8, artifacts.size()); i++) {
                names.add(pkgDir.relativize(artifacts.get(i)).toString().replace('\\', '/'));
            }
            lines.add("Files: " + String.join(", ", names));
        }
        Path previewTarget = Files.isRegularFile(pkgDir.resolve("closeout.md"))
                ? pkgDir.resolve("closeout.md")
                : (Files.isRegularFile(pkgDir.resolve("task_plan.md")) ? pkgDir.resolve("task_plan.md") : null);
        if (previewTarget != null) {
            lines.add("");
            Path previewName = previewTarget.getFileName();
            lines.add("--- " + (previewName != null ? previewName.toString() : "preview") + " ---");
            try {
                List<String> fileLines = Files.readAllLines(previewTarget, StandardCharsets.UTF_8);
                int added = 0;
                for (String fl : fileLines) {
                    if (added >= 18) {
                        lines.add("... (more lines in " + previewTarget.getFileName() + ")");
                        break;
                    }
                    lines.add(clip(fl, 100));
                    added++;
                }
            } catch (Exception ignored) {
            }
        }
        return lines;
    }

    /**
     * Legacy compatibility entry point kept for callers that invoke {@code completeTaskViaHa};
     * executes strictly via the native {@code ai4j-harness} store with zero external CLI calls.
     */
    public String completeTaskViaHa(String taskIdOrPrefix) {
        return completeTask(taskIdOrPrefix);
    }

    public String completeTask(String taskIdOrPrefix) {
        if (workspaceRoot == null) {
            return "harness: no workspace configured.";
        }
        Path builtinDir = workspaceRoot.resolve(".ai4j").resolve("harness");
        if (!hasNativeLedger(workspaceRoot)) {
            return "harness: no active project ledger detected in this workspace.";
        }
        Snapshot snap = loadSnapshot(false);
        String norm = taskIdOrPrefix == null ? "" : taskIdOrPrefix.trim().toLowerCase(Locale.ROOT);
        if (norm.startsWith("#")) norm = norm.substring(1);
        if (norm.isEmpty()) {
            return "Usage: /harness complete <taskId-or-shortId>";
        }
        List<TaskItem> hits = new ArrayList<TaskItem>();
        for (TaskItem item : snap.allTasks) {
            String tid = item.taskId == null ? "" : item.taskId.toLowerCase(Locale.ROOT);
            String shortTid = shortId(item.taskId).toLowerCase(Locale.ROOT);
            if (tid.equals(norm) || shortTid.equals(norm)) {
                hits.clear();
                hits.add(item);
                break;
            }
            if (tid.contains(norm) || shortTid.startsWith(norm)) {
                hits.add(item);
            }
        }
        if (hits.isEmpty()) {
            return "harness: no task matching '" + taskIdOrPrefix + "'.";
        }
        if (hits.size() > 1) {
            return "harness: ambiguous prefix '" + taskIdOrPrefix + "' (" + hits.size() + " matches); pass full task ID.";
        }
        return completeTaskInBuiltinStore(builtinDir, hits.get(0));
    }

    private String completeTaskInBuiltinStore(Path storeDir, TaskItem target) {
        boolean strict = false;
        try {
            Path settingsFile = storeDir.resolve("settings.json");
            if (Files.isRegularFile(settingsFile)) {
                ObjectNode s = CliJson.parseObjectOrNull(new String(Files.readAllBytes(settingsFile), StandardCharsets.UTF_8));
                if (s != null) {
                    strict = "strict".equalsIgnoreCase(textOf(s, "profile"));
                    if (s.has("consentOverride") && !s.get("consentOverride").isNull()) {
                        strict = s.get("consentOverride").asBoolean(strict);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        final boolean requireStrict = strict;
        HarnessContract contract = new HarnessContract() {
            @Override
            public boolean requiresApprovedReview(TaskRecord task, SubmissionRecord submission) {
                return requireStrict;
            }

            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }

            @Override
            public boolean requiresContentPinnedConsent(TaskRecord task, SubmissionRecord submission) {
                return requireStrict;
            }

            @Override
            public boolean mayComplete(HarnessActor actor, SubmissionRecord submission) {
                if (actor == null) return false;
                if (!requireStrict) return true;
                return HarnessContract.super.mayComplete(actor, submission);
            }
        };
        try (LocalSqliteStoreBootstrap.BootstrapResult boot = LocalSqliteStoreBootstrap.openForWorkspace(workspaceRoot);
             HarnessCommandGateway gw = new HarnessCommandGateway(boot.harnessStore(), contract, HarnessActor.human("owner"))) {
            TaskRecord rec = gw.getTask(target.taskId);
            if (rec == null) {
                return "harness: task not found in builtin store: " + target.taskId;
            }
            if (rec.getSubmissionId() == null || rec.getSubmissionId().trim().isEmpty()) {
                return "harness: task #" + shortId(target.taskId) + " has no closeout submission yet.";
            }
            gw.completeTask(target.taskId, rec.getSubmissionId(), HarnessActor.human("owner"));
            synchronized (cacheLock) {
                cachedSnapshot = null;
                cachedAtMs = 0L;
            }
            return "Completed task #" + shortId(target.taskId) + " (" + clip(target.title, 60) + ").";
        } catch (Exception ex) {
            return "harness: task complete rejected for #" + shortId(target.taskId) + " — " + ex.getMessage();
        }
    }

    private static Path resolveTaskPackageDir(Path workspaceRoot, String taskId) {
        if (workspaceRoot == null || taskId == null || taskId.trim().isEmpty()) {
            return null;
        }
        Path nativeTasksRoot = workspaceRoot.resolve(".ai4j").resolve("harness").resolve("tasks");
        String safeId = taskId.replaceAll("[^a-zA-Z0-9._-]", "_");
        Path directDir = nativeTasksRoot.resolve(safeId);
        if (Files.isDirectory(directDir)) {
            return directDir;
        }
        if (Files.isDirectory(nativeTasksRoot)) {
            try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(nativeTasksRoot)) {
                for (Path entry : stream) {
                    if (!Files.isDirectory(entry)) continue;
                    Path fn = entry.getFileName();
                    if (fn == null) continue;
                    String name = fn.toString();
                    if (name.equals(taskId) || name.startsWith(taskId + "-") || name.startsWith(safeId + "-")) {
                        return entry;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static List<Path> listReadablePackageFiles(Path pkgDir) {
        List<Path> result = new ArrayList<Path>();
        try {
            Path artifacts = pkgDir.resolve("artifacts");
            if (Files.isDirectory(artifacts)) {
                try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(artifacts)) {
                    for (Path p : stream) {
                        Path fn = p.getFileName();
                        if (Files.isRegularFile(p) && fn != null && !fn.toString().startsWith(".")) {
                            result.add(p);
                        }
                    }
                }
            }
            try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(pkgDir)) {
                for (Path p : stream) {
                    if (Files.isRegularFile(p)) {
                        Path fnPath = p.getFileName();
                        if (fnPath == null) continue;
                        String fn = fnPath.toString();
                        if (!fn.startsWith(".") && !"task-contract.json".equalsIgnoreCase(fn) && !"INDEX.md".equalsIgnoreCase(fn)) {
                            result.add(p);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return result;
    }

    public List<String> renderBoardLines(String section) {
        Snapshot snap = loadSnapshot(false);
        return formatBoardLines(snap, section);
    }

    public static List<String> formatBoardLines(Snapshot snap, String section) {
        if (snap == null || !snap.isAvailable()) {
            return Collections.singletonList("harness: no project ledger detected in this workspace.");
        }
        String norm = section == null ? "" : section.trim().toLowerCase(Locale.ROOT);
        boolean onlyApprovals = "approvals".equals(norm) || "review".equals(norm) || "pending".equals(norm);
        boolean onlyProgress = "progress".equals(norm) || "timeline".equals(norm);
        boolean onlyWorks = "works".equals(norm) || "work".equals(norm);
        boolean onlyTasks = "tasks".equals(norm) || "open".equals(norm);
        boolean showAll = norm.isEmpty() || "overview".equals(norm) || "all".equals(norm);

        List<String> lines = new ArrayList<String>();
        int pct = snap.totalTasks > 0 ? Math.round((snap.doneTasks * 100.0f) / snap.totalTasks) : 0;
        StringBuilder header = new StringBuilder();
        header.append(snap.repoName).append("  ")
                .append(renderAsciiBar(snap.doneTasks, snap.totalTasks, 16)).append(" ")
                .append(snap.doneTasks).append("/").append(snap.totalTasks)
                .append(" Done (").append(pct).append("%)");
        if (snap.inReviewTasks > 0 || snap.openAttention > 0) {
            header.append("  |  ").append(Math.max(snap.inReviewTasks, snap.openAttention)).append(" Awaiting You");
        }
        if (snap.activeTasks > 0) {
            header.append("  |  ").append(snap.activeTasks).append(" Active");
        }
        lines.add(header.toString());

        if (showAll || onlyApprovals) {
            lines.add("");
            lines.add("Needs Your Attention (" + snap.attentionTasks.size() + "):");
            if (snap.attentionTasks.isEmpty()) {
                lines.add("  All caught up — no pending sign-offs or blocked tasks.");
            } else {
                int limit = onlyApprovals ? 16 : 6;
                for (int i = 0; i < Math.min(limit, snap.attentionTasks.size()); i++) {
                    TaskItem t = snap.attentionTasks.get(i);
                    lines.add("  [" + formatHumanStatus(t.status) + "] " + clip(t.title, 72) + " (#" + shortId(t.taskId) + ")");
                }
            }
        }

        if ((showAll || onlyTasks) && !snap.activeTaskItems.isEmpty()) {
            lines.add("");
            lines.add("Active & Open Tasks (" + snap.activeTaskItems.size() + "):");
            int limit = onlyTasks ? 16 : 6;
            for (int i = 0; i < Math.min(limit, snap.activeTaskItems.size()); i++) {
                TaskItem t = snap.activeTaskItems.get(i);
                String pin = t.pinned ? "* " : "";
                lines.add("  [" + formatHumanStatus(t.status) + "] " + pin + clip(t.title, 70) + " (#" + shortId(t.taskId) + ")");
            }
        }

        if ((showAll || onlyWorks) && !snap.works.isEmpty()) {
            lines.add("");
            lines.add("Works (" + snap.works.size() + "):");
            for (WorkItem w : snap.works) {
                int wpct = w.total > 0 ? Math.round((w.done * 100.0f) / w.total) : 0;
                lines.add("  " + renderAsciiBar(w.done, w.total, 12) + " "
                        + w.done + "/" + w.total + " (" + wpct + "%)  " + clip(w.title, 58));
            }
        }

        if ((showAll || onlyProgress) && !snap.dailyDigests.isEmpty()) {
            lines.add("");
            lines.add("Recent Daily Progress:");
            int dayLimit = onlyProgress ? 7 : 4;
            for (int i = 0; i < Math.min(dayLimit, snap.dailyDigests.size()); i++) {
                DayDigest day = snap.dailyDigests.get(i);
                lines.add("  " + day.heading + "  " + day.summary);
                int rowLimit = onlyProgress ? 6 : 3;
                for (int r = 0; r < Math.min(rowLimit, day.entries.size()); r++) {
                    lines.add("    " + day.entries.get(r));
                }
            }
        }
        return lines;
    }

    public static String renderOutputText(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return "harness: (none)";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    static Snapshot buildSnapshotFromJson(String repoName,
                                          ObjectNode tasksReceipt,
                                          ObjectNode worksReceipt,
                                          ObjectNode eventsReceipt) {
        List<TaskItem> allTasks = new ArrayList<TaskItem>();
        Map<String, String> titlesById = new LinkedHashMap<String, String>();
        JsonNode taskRows = extractRows(tasksReceipt);
        int done = 0;
        int active = 0;
        int inReview = 0;
        int blocked = 0;
        List<TaskItem> attention = new ArrayList<TaskItem>();
        List<TaskItem> activeList = new ArrayList<TaskItem>();

        if (taskRows != null && taskRows.isArray()) {
            for (JsonNode row : taskRows) {
                if (row == null || !row.isObject()) continue;
                String id = textOf(row, "taskId");
                String title = firstNonBlank(textOf(row, "title"), id);
                String status = normalizeStatus(textOf(row, "status"));
                boolean pinned = row.path("pinned").asBoolean(false);
                long updatedAt = parseEpochMs(textOf(row, "updatedAt"));
                if (id != null) {
                    titlesById.put(id, title);
                }
                TaskItem item = new TaskItem(id, title, status, pinned, updatedAt);
                allTasks.add(item);
                if ("DONE".equals(status)) {
                    done++;
                } else if ("IN_REVIEW".equals(status)) {
                    inReview++;
                    attention.add(item);
                } else if ("BLOCKED".equals(status)) {
                    blocked++;
                    attention.add(item);
                } else if ("ACTIVE".equals(status)) {
                    active++;
                    activeList.add(item);
                }
            }
        }

        Collections.sort(attention, PIN_RECENT_ORDER);
        Collections.sort(activeList, PIN_RECENT_ORDER);

        List<WorkItem> works = new ArrayList<WorkItem>();
        JsonNode workRows = extractRows(worksReceipt);
        if (workRows != null && workRows.isArray()) {
            for (JsonNode w : workRows) {
                if (w == null || !w.isObject()) continue;
                String title = firstNonBlank(textOf(w, "title"), textOf(w, "taskId"));
                int total = w.path("taskCount").asInt(0);
                int wDone = w.path("counts").path("done").asInt(0);
                works.add(new WorkItem(title, wDone, total));
            }
        }

        List<DayDigest> dailyDigests = buildDailyDigests(extractRows(eventsReceipt), titlesById);
        int openAttn = inReview + blocked;
        return new Snapshot(true, repoName, allTasks.size(), done, active, inReview, blocked, openAttn, allTasks, attention, activeList, works, dailyDigests);
    }

    private static Snapshot loadFromNativeState(Path root) {
        Path harnessDir = root.resolve(".ai4j").resolve("harness");
        if (!LocalSqliteStoreBootstrap.isLegacyFileModeRequested()
                && (LocalSqliteStoreBootstrap.hasSqliteLedger(root)
                || LocalSqliteStoreBootstrap.hasLegacyFileLedger(harnessDir))) {
            try {
                Snapshot sqliteSnap = loadFromSqliteStore(root);
                if (sqliteSnap != null && sqliteSnap.isAvailable()) {
                    return sqliteSnap;
                }
            } catch (Exception ignored) {
                // Fall back to lenient legacy JSON reader (e.g., lightweight synthetic state.json fixtures).
            }
        }
        try {
            Path stateFile = harnessDir.resolve("state.json");
            if (!Files.isRegularFile(stateFile)) {
                return Snapshot.EMPTY;
            }
            byte[] bytes = Files.readAllBytes(stateFile);
            ObjectNode rootObj = CliJson.parseObjectOrNull(new String(bytes, StandardCharsets.UTF_8));
            if (rootObj == null) {
                return Snapshot.EMPTY;
            }
            int total = 0;
            int done = 0;
            int active = 0;
            int inReview = 0;
            int blocked = 0;
            List<TaskItem> allTasks = new ArrayList<TaskItem>();
            List<TaskItem> attention = new ArrayList<TaskItem>();
            List<TaskItem> activeList = new ArrayList<TaskItem>();
            Map<String, String> titlesById = new LinkedHashMap<String, String>();
            Map<String, String> statusById = new LinkedHashMap<String, String>();
            Map<String, String> workByTaskId = new LinkedHashMap<String, String>();

            for (JsonNode row : iterateValues(rootObj.path("tasks"))) {
                if (row == null || !row.isObject()) continue;
                total++;
                String id = textOf(row, "taskId");
                String title = firstNonBlank(textOf(row, "title"), id);
                String status = normalizeStatus(textOf(row, "status"));
                boolean pinned = row.path("pinned").asBoolean(false);
                long updatedAt = row.path("updatedAtEpochMs").asLong(0L);
                String workId = textOf(row, "workId");
                if (id != null) {
                    titlesById.put(id, title);
                    statusById.put(id, status);
                    if (workId != null) {
                        workByTaskId.put(id, workId);
                    }
                }
                TaskItem item = new TaskItem(id, title, status, pinned, updatedAt);
                allTasks.add(item);
                if ("DONE".equals(status)) done++;
                else if ("IN_REVIEW".equals(status)) {
                    inReview++;
                    attention.add(item);
                } else if ("BLOCKED".equals(status)) {
                    blocked++;
                    attention.add(item);
                } else if ("ACTIVE".equals(status)) {
                    active++;
                    activeList.add(item);
                }
            }
            if (total == 0) {
                return Snapshot.EMPTY;
            }
            Collections.sort(attention, PIN_RECENT_ORDER);
            Collections.sort(activeList, PIN_RECENT_ORDER);

            List<WorkItem> works = new ArrayList<WorkItem>();
            for (JsonNode w : iterateValues(rootObj.path("works"))) {
                if (w == null || !w.isObject()) continue;
                String wid = textOf(w, "workId");
                String wTitle = firstNonBlank(textOf(w, "title"), wid);
                int wTotal = 0;
                int wDone = 0;
                java.util.Set<String> seen = new java.util.LinkedHashSet<String>();
                JsonNode tids = w.path("taskIds");
                if (tids.isArray()) {
                    for (JsonNode tidNode : tids) {
                        String tid = tidNode == null ? null : tidNode.asText(null);
                        if (tid != null && seen.add(tid)) {
                            wTotal++;
                            if ("DONE".equals(statusById.get(tid))) wDone++;
                        }
                    }
                }
                if (wid != null) {
                    for (Map.Entry<String, String> entry : workByTaskId.entrySet()) {
                        if (wid.equals(entry.getValue()) && seen.add(entry.getKey())) {
                            wTotal++;
                            if ("DONE".equals(statusById.get(entry.getKey()))) wDone++;
                        }
                    }
                }
                works.add(new WorkItem(wTitle, wDone, wTotal));
            }

            Map<String, String> entityToTask = new LinkedHashMap<String, String>();
            for (String tid : titlesById.keySet()) {
                entityToTask.put(tid, tid);
            }
            for (JsonNode ex : iterateValues(rootObj.path("executions"))) {
                String eid = textOf(ex, "executionId");
                String tid = textOf(ex, "taskId");
                if (eid != null && tid != null) entityToTask.put(eid, tid);
            }
            Map<String, String> subToTask = new LinkedHashMap<String, String>();
            for (JsonNode sub : iterateValues(rootObj.path("submissions"))) {
                String sid = textOf(sub, "submissionId");
                String tid = textOf(sub, "taskId");
                if (sid != null && tid != null) {
                    entityToTask.put(sid, tid);
                    subToTask.put(sid, tid);
                }
            }
            for (JsonNode rev : iterateValues(rootObj.path("executionReviews"))) {
                String rid = textOf(rev, "reviewId");
                String sid = textOf(rev, "submissionId");
                if (rid != null && sid != null && subToTask.containsKey(sid)) {
                    entityToTask.put(rid, subToTask.get(sid));
                }
            }
            for (JsonNode con : iterateValues(rootObj.path("consents"))) {
                String cid = textOf(con, "consentId");
                String sid = textOf(con, "submissionId");
                if (cid != null && sid != null && subToTask.containsKey(sid)) {
                    entityToTask.put(cid, subToTask.get(sid));
                }
            }

            List<DayDigest> dailyDigests = buildBuiltinDailyDigests(harnessDir.resolve("events.jsonl"), titlesById, entityToTask);
            Path rootName = root.getFileName();
            return new Snapshot(
                    true,
                    rootName != null ? rootName.toString() : "workspace",
                    total,
                    done,
                    active,
                    inReview,
                    blocked,
                    inReview + blocked,
                    allTasks,
                    attention,
                    activeList,
                    works,
                    dailyDigests
            );
        } catch (IOException | RuntimeException ignored) {
            return Snapshot.EMPTY;
        }
    }

    private static Snapshot loadFromSqliteStore(Path root) {
        try (LocalSqliteStoreBootstrap.BootstrapResult boot = LocalSqliteStoreBootstrap.openForWorkspace(root);
             HarnessCommandGateway gw = new HarnessCommandGateway(boot.harnessStore())) {
            HarnessState state = gw.getState();
            if (state == null || state.getTasks() == null || state.getTasks().isEmpty()) {
                return Snapshot.EMPTY;
            }
            int total = 0;
            int done = 0;
            int active = 0;
            int inReview = 0;
            int blocked = 0;
            List<TaskItem> allTasks = new ArrayList<TaskItem>();
            List<TaskItem> attention = new ArrayList<TaskItem>();
            List<TaskItem> activeList = new ArrayList<TaskItem>();
            Map<String, String> titlesById = new LinkedHashMap<String, String>();
            Map<String, String> statusById = new LinkedHashMap<String, String>();
            Map<String, String> workByTaskId = new LinkedHashMap<String, String>();

            for (TaskRecord row : state.getTasks().values()) {
                if (row == null) continue;
                total++;
                String id = row.getTaskId();
                String title = firstNonBlank(row.getTitle(), id);
                String status = normalizeStatus(row.getStatus() == null ? null : row.getStatus().name());
                boolean pinned = row.getMetadata() != null && Boolean.TRUE.equals(row.getMetadata().get("pinned"));
                long updatedAt = row.getUpdatedAtEpochMs();
                String workId = row.getWorkId();
                if (id != null) {
                    titlesById.put(id, title);
                    statusById.put(id, status);
                    if (workId != null) {
                        workByTaskId.put(id, workId);
                    }
                }
                TaskItem item = new TaskItem(id, title, status, pinned, updatedAt);
                allTasks.add(item);
                if ("DONE".equals(status)) done++;
                else if ("IN_REVIEW".equals(status)) {
                    inReview++;
                    attention.add(item);
                } else if ("BLOCKED".equals(status)) {
                    blocked++;
                    attention.add(item);
                } else if ("ACTIVE".equals(status)) {
                    active++;
                    activeList.add(item);
                }
            }
            if (total == 0) {
                return Snapshot.EMPTY;
            }
            Collections.sort(attention, PIN_RECENT_ORDER);
            Collections.sort(activeList, PIN_RECENT_ORDER);

            List<WorkItem> works = new ArrayList<WorkItem>();
            if (state.getWorks() != null) {
                for (WorkRecord w : state.getWorks().values()) {
                    if (w == null) continue;
                    String wid = w.getWorkId();
                    String wTitle = firstNonBlank(w.getTitle(), wid);
                    int wTotal = 0;
                    int wDone = 0;
                    java.util.Set<String> seen = new java.util.LinkedHashSet<String>();
                    if (w.getTaskIds() != null) {
                        for (String tid : w.getTaskIds()) {
                            if (tid != null && seen.add(tid)) {
                                wTotal++;
                                if ("DONE".equals(statusById.get(tid))) wDone++;
                            }
                        }
                    }
                    if (wid != null) {
                        for (Map.Entry<String, String> entry : workByTaskId.entrySet()) {
                            if (wid.equals(entry.getValue()) && seen.add(entry.getKey())) {
                                wTotal++;
                                if ("DONE".equals(statusById.get(entry.getKey()))) wDone++;
                            }
                        }
                    }
                    works.add(new WorkItem(wTitle, wDone, wTotal));
                }
            }

            Map<String, String> entityToTask = new LinkedHashMap<String, String>();
            for (String tid : titlesById.keySet()) {
                entityToTask.put(tid, tid);
            }
            if (state.getExecutions() != null) {
                for (ExecutionRecord ex : state.getExecutions().values()) {
                    if (ex != null && ex.getExecutionId() != null && ex.getTaskId() != null) {
                        entityToTask.put(ex.getExecutionId(), ex.getTaskId());
                    }
                }
            }
            Map<String, String> subToTask = new LinkedHashMap<String, String>();
            if (state.getSubmissions() != null) {
                for (SubmissionRecord sub : state.getSubmissions().values()) {
                    if (sub != null && sub.getSubmissionId() != null && sub.getTaskId() != null) {
                        entityToTask.put(sub.getSubmissionId(), sub.getTaskId());
                        subToTask.put(sub.getSubmissionId(), sub.getTaskId());
                    }
                }
            }
            if (state.getExecutionReviews() != null) {
                for (ExecutionReviewRecord rev : state.getExecutionReviews().values()) {
                    if (rev != null && rev.getReviewId() != null && rev.getSubmissionId() != null
                            && subToTask.containsKey(rev.getSubmissionId())) {
                        entityToTask.put(rev.getReviewId(), subToTask.get(rev.getSubmissionId()));
                    }
                }
            }
            if (state.getConsents() != null) {
                for (ContentPinnedConsentRecord con : state.getConsents().values()) {
                    if (con != null && con.getConsentId() != null && con.getSubmissionId() != null
                            && subToTask.containsKey(con.getSubmissionId())) {
                        entityToTask.put(con.getConsentId(), subToTask.get(con.getSubmissionId()));
                    }
                }
            }

            List<HarnessEventRecord> events = gw.eventsSince(0L, 400);
            com.fasterxml.jackson.databind.node.ArrayNode arr = CliJson.newArray();
            if (events != null) {
                int start = Math.max(0, events.size() - 300);
                for (int i = start; i < events.size(); i++) {
                    HarnessEventRecord ev = events.get(i);
                    if (ev == null || ev.getEventType() == null || ev.getTimestampEpochMs() <= 0L) continue;
                    String tid = ev.getEntityId() == null ? null : entityToTask.get(ev.getEntityId());
                    if (tid == null && ev.getPayload() != null) {
                        Object payloadTask = ev.getPayload().get("taskId");
                        if (payloadTask != null) {
                            tid = String.valueOf(payloadTask);
                        } else if (ev.getPayload().get("submissionId") != null) {
                            tid = entityToTask.get(String.valueOf(ev.getPayload().get("submissionId")));
                        }
                    }
                    if (tid == null) continue;
                    ObjectNode norm = CliJson.newObject();
                    norm.put("type", ev.getEventType());
                    norm.put("occurredAt", Instant.ofEpochMilli(ev.getTimestampEpochMs()).toString());
                    norm.putArray("entityRefs").add("task/" + tid);
                    arr.add(norm);
                }
            }
            List<DayDigest> dailyDigests = buildDailyDigests(arr, titlesById);
            Path fn = root.getFileName();
            return new Snapshot(
                    true,
                    fn != null ? fn.toString() : "workspace",
                    total,
                    done,
                    active,
                    inReview,
                    blocked,
                    inReview + blocked,
                    allTasks,
                    attention,
                    activeList,
                    works,
                    dailyDigests
            );
        }
    }

    private static List<JsonNode> iterateValues(JsonNode node) {
        List<JsonNode> out = new ArrayList<JsonNode>();
        if (node == null || node.isMissingNode() || node.isNull()) {
            return out;
        }
        if (node.isArray()) {
            for (JsonNode item : node) out.add(item);
        } else if (node.isObject()) {
            java.util.Iterator<JsonNode> it = node.elements();
            while (it.hasNext()) out.add(it.next());
        }
        return out;
    }

    private static List<DayDigest> buildBuiltinDailyDigests(Path eventsFile,
                                                            Map<String, String> titlesById,
                                                            Map<String, String> entityToTask) {
        if (eventsFile == null || !Files.isRegularFile(eventsFile)) {
            return Collections.emptyList();
        }
        try {
            List<String> lines = Files.readAllLines(eventsFile, StandardCharsets.UTF_8);
            int start = Math.max(0, lines.size() - 300);
            com.fasterxml.jackson.databind.node.ArrayNode arr = CliJson.newArray();
            for (int i = start; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line == null || line.trim().isEmpty()) continue;
                ObjectNode obj = CliJson.parseObjectOrNull(line);
                if (obj == null) continue;
                String evType = firstNonBlank(textOf(obj, "eventType"), textOf(obj, "type"));
                if (evType == null) continue;
                long ts = obj.path("timestampEpochMs").asLong(0L);
                if (ts <= 0L) ts = obj.path("recordedAtEpochMs").asLong(0L);
                if (ts <= 0L) ts = obj.path("createdAtEpochMs").asLong(0L);
                if (ts <= 0L) ts = parseEpochMs(textOf(obj, "occurredAt"));
                if (ts <= 0L) continue;
                String eid = textOf(obj, "entityId");
                String tid = eid == null ? null : entityToTask.get(eid);
                if (tid == null && obj.path("payload").isObject()) {
                    tid = textOf(obj.path("payload"), "taskId");
                    if (tid == null) {
                        String sid = textOf(obj.path("payload"), "submissionId");
                        if (sid != null) tid = entityToTask.get(sid);
                    }
                }
                if (tid == null) continue;
                ObjectNode norm = CliJson.newObject();
                norm.put("type", evType);
                norm.put("occurredAt", Instant.ofEpochMilli(ts).toString());
                norm.putArray("entityRefs").add("task/" + tid);
                arr.add(norm);
            }
            return buildDailyDigests(arr, titlesById);
        } catch (IOException | RuntimeException ignored) {
            return Collections.emptyList();
        }
    }

    private static List<DayDigest> buildDailyDigests(JsonNode rows, Map<String, String> titlesById) {
        if (rows == null || !rows.isArray()) {
            return Collections.emptyList();
        }
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        Map<LocalDate, Map<String, List<StepHit>>> byDay = new LinkedHashMap<LocalDate, Map<String, List<StepHit>>>();

        for (JsonNode row : rows) {
            if (row == null || !row.isObject()) continue;
            String type = textOf(row, "type");
            String label = stepLabelForEvent(type);
            if (label == null) continue;
            String taskId = extractTaskId(row);
            long ts = parseEpochMs(textOf(row, "occurredAt"));
            if (taskId == null || ts <= 0L) continue;
            LocalDate date = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate();
            Map<String, List<StepHit>> tasksMap = byDay.get(date);
            if (tasksMap == null) {
                tasksMap = new LinkedHashMap<String, List<StepHit>>();
                byDay.put(date, tasksMap);
            }
            List<StepHit> hits = tasksMap.get(taskId);
            if (hits == null) {
                hits = new ArrayList<StepHit>();
                tasksMap.put(taskId, hits);
            }
            hits.add(new StepHit(label, ts));
        }

        List<LocalDate> sortedDates = new ArrayList<LocalDate>(byDay.keySet());
        Collections.sort(sortedDates, Collections.reverseOrder());

        List<DayDigest> out = new ArrayList<DayDigest>();
        for (LocalDate date : sortedDates) {
            Map<String, List<StepHit>> tasksMap = byDay.get(date);
            int completed = 0;
            int submitted = 0;
            int returned = 0;
            List<TaskRowSort> rowsInDay = new ArrayList<TaskRowSort>();
            for (Map.Entry<String, List<StepHit>> entry : tasksMap.entrySet()) {
                List<StepHit> hits = new ArrayList<StepHit>(entry.getValue());
                Collections.sort(hits, new Comparator<StepHit>() {
                    @Override
                    public int compare(StepHit a, StepHit b) {
                        return Long.compare(a.ts, b.ts);
                    }
                });
                boolean hasReal = false;
                for (StepHit h : hits) {
                    if (!"Created".equals(h.label)) {
                        hasReal = true;
                        break;
                    }
                }
                List<String> chain = new ArrayList<String>();
                long firstTs = hits.get(0).ts;
                for (StepHit h : hits) {
                    if (hasReal && "Created".equals(h.label)) continue;
                    if ("Done".equals(h.label)) completed++;
                    if ("Submitted".equals(h.label)) submitted++;
                    if ("Returned".equals(h.label)) returned++;
                    if (chain.isEmpty() || !chain.get(chain.size() - 1).equals(h.label)) {
                        chain.add(h.label);
                    }
                }
                if (chain.isEmpty()) continue;
                String title = titlesById.containsKey(entry.getKey())
                        ? titlesById.get(entry.getKey())
                        : ("#" + shortId(entry.getKey()));
                String time = Instant.ofEpochMilli(firstTs).atZone(zone).format(HH_MM);
                String chainStr = String.join(" -> ", chain);
                rowsInDay.add(new TaskRowSort(firstTs, time + "  " + clip(title, 46) + "  [" + chainStr + "]"));
            }
            if (rowsInDay.isEmpty()) continue;
            Collections.sort(rowsInDay, new Comparator<TaskRowSort>() {
                @Override
                public int compare(TaskRowSort a, TaskRowSort b) {
                    return Long.compare(a.firstTs, b.firstTs);
                }
            });
            List<String> lines = new ArrayList<String>(rowsInDay.size());
            for (TaskRowSort r : rowsInDay) lines.add(r.line);

            String heading = date.equals(today)
                    ? "Today"
                    : date.equals(today.minusDays(1)) ? "Yesterday" : date.format(MM_DD);
            List<String> parts = new ArrayList<String>();
            if (completed > 0) parts.add(completed + " done");
            if (submitted > 0) parts.add(submitted + " submitted");
            if (returned > 0) parts.add(returned + " returned");
            if (parts.isEmpty()) parts.add(rowsInDay.size() + " active");
            out.add(new DayDigest(heading, String.join(" · ", parts), lines));
        }
        return out;
    }

    private static String stepLabelForEvent(String type) {
        if (type == null) return null;
        String t = type.trim().toLowerCase(Locale.ROOT).replace('.', '_');
        if ("execution_started".equals(t) || "execution_claimed".equals(t) || "execution_created".equals(t) || "task_started".equals(t)) return "Started";
        if ("execution_submitted".equals(t) || "task_submitted".equals(t) || "submission_created".equals(t)) return "Submitted";
        if ("submission_returned".equals(t) || "review_changes_requested".equals(t) || "task_completion_rejected".equals(t)) return "Returned";
        if ("review_recorded".equals(t) || "execution_reviewed".equals(t)) return "Reviewed";
        if ("review_consent_recorded".equals(t) || "consent_recorded".equals(t)) return "Signed";
        if ("task_completed".equals(t)) return "Done";
        if ("task_bootstrapped".equals(t) || "task_created".equals(t)) return "Created";
        return null;
    }

    private static String extractTaskId(JsonNode row) {
        JsonNode refs = row.path("entityRefs");
        if (refs.isArray()) {
            for (JsonNode r : refs) {
                String s = r == null ? null : r.asText(null);
                if (s != null && s.startsWith("task/")) {
                    return s.substring(5);
                }
            }
        }
        return null;
    }

    private static JsonNode extractRows(ObjectNode receipt) {
        if (receipt == null) return null;
        JsonNode rows = receipt.path("rows");
        if (rows.isArray()) return rows;
        JsonNode ev = receipt.get("evidence");
        if (ev != null && ev.isTextual()) {
            ObjectNode evObj = CliJson.parseObjectOrNull(ev.asText());
            return evObj == null ? null : evObj.path("rows");
        }
        return null;
    }

    private static String renderAsciiBar(int done, int total, int width) {
        if (total <= 0) return "[                ]".substring(0, Math.min(width + 2, 18));
        int filled = Math.max(0, Math.min(width, Math.round((done * 1.0f * width) / total)));
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < width; i++) {
            sb.append(i < filled ? '#' : '.');
        }
        sb.append(']');
        return sb.toString();
    }

    private static String formatHumanStatus(String status) {
        if ("IN_REVIEW".equals(status)) return "REVIEW";
        if ("BLOCKED".equals(status)) return "BLOCKED";
        if ("ACTIVE".equals(status)) return "ACTIVE";
        if ("DONE".equals(status)) return "DONE";
        return "PLANNED";
    }

    private static String normalizeStatus(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "PLANNED";
        String s = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        if ("IN_PROGRESS".equals(s) || "EXECUTING".equals(s) || "RUNNING".equals(s)) return "ACTIVE";
        if ("COMPLETED".equals(s)) return "DONE";
        return s;
    }

    private static long parseEpochMs(String iso) {
        if (iso == null || iso.trim().isEmpty()) return 0L;
        try {
            return Instant.parse(iso.trim()).toEpochMilli();
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private static String shortId(String id) {
        if (id == null) return "";
        String clean = id.startsWith("task_") ? id.substring(5) : id;
        return clean.length() > 8 ? clean.substring(0, 8) : clean;
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, Math.max(0, max - 3)) + "...";
    }

    private static String textOf(JsonNode n, String f) {
        if (n == null || !n.has(f) || n.get(f).isNull()) return null;
        String s = n.get(f).asText(null);
        return (s == null || s.trim().isEmpty()) ? null : s.trim();
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) return null;
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return null;
    }

    private static final class StepHit {
        final String label;
        final long ts;

        StepHit(String label, long ts) {
            this.label = label;
            this.ts = ts;
        }
    }

    private static final class TaskRowSort {
        final long firstTs;
        final String line;

        TaskRowSort(long firstTs, String line) {
            this.firstTs = firstTs;
            this.line = line;
        }
    }

    public static final class TaskItem {
        public final String taskId;
        public final String title;
        public final String status;
        public final boolean pinned;
        public final long updatedAtMs;

        public TaskItem(String taskId, String title, String status, boolean pinned, long updatedAtMs) {
            this.taskId = taskId;
            this.title = title;
            this.status = status;
            this.pinned = pinned;
            this.updatedAtMs = updatedAtMs;
        }
    }

    public static final class WorkItem {
        public final String title;
        public final int done;
        public final int total;

        public WorkItem(String title, int done, int total) {
            this.title = title;
            this.done = done;
            this.total = total;
        }
    }

    public static final class DayDigest {
        public final String heading;
        public final String summary;
        public final List<String> entries;

        public DayDigest(String heading, String summary, List<String> entries) {
            this.heading = heading;
            this.summary = summary;
            this.entries = entries == null ? Collections.<String>emptyList() : entries;
        }
    }

    public static final class Snapshot {
        public static final Snapshot EMPTY = new Snapshot(
                false, "", 0, 0, 0, 0, 0, 0,
                Collections.<TaskItem>emptyList(),
                Collections.<TaskItem>emptyList(),
                Collections.<TaskItem>emptyList(),
                Collections.<WorkItem>emptyList(),
                Collections.<DayDigest>emptyList()
        );

        private final boolean available;
        private final String repoName;
        private final int totalTasks;
        private final int doneTasks;
        private final int activeTasks;
        private final int inReviewTasks;
        private final int blockedTasks;
        private final int openAttention;
        private final List<TaskItem> allTasks;
        private final List<TaskItem> attentionTasks;
        private final List<TaskItem> activeTaskItems;
        private final List<WorkItem> works;
        private final List<DayDigest> dailyDigests;

        public Snapshot(boolean available,
                        String repoName,
                        int totalTasks,
                        int doneTasks,
                        int activeTasks,
                        int inReviewTasks,
                        int blockedTasks,
                        int openAttention,
                        List<TaskItem> allTasks,
                        List<TaskItem> attentionTasks,
                        List<TaskItem> activeTaskItems,
                        List<WorkItem> works,
                        List<DayDigest> dailyDigests) {
            this.available = available;
            this.repoName = repoName;
            this.totalTasks = totalTasks;
            this.doneTasks = doneTasks;
            this.activeTasks = activeTasks;
            this.inReviewTasks = inReviewTasks;
            this.blockedTasks = blockedTasks;
            this.openAttention = openAttention;
            this.allTasks = allTasks == null ? Collections.<TaskItem>emptyList() : allTasks;
            this.attentionTasks = attentionTasks;
            this.activeTaskItems = activeTaskItems;
            this.works = works;
            this.dailyDigests = dailyDigests;
        }

        public boolean isAvailable() {
            return available;
        }

        public String getFooterBadge() {
            if (!available || totalTasks == 0) {
                return null;
            }
            if (openAttention > 0) {
                return "Harness " + openAttention + " in review";
            }
            return "Harness " + doneTasks + "/" + totalTasks;
        }

        public boolean hasAttention() {
            return available && openAttention > 0;
        }

        public int getTotalTasks() {
            return totalTasks;
        }

        public int getDoneTasks() {
            return doneTasks;
        }

        public int getOpenAttention() {
            return openAttention;
        }
    }
}
