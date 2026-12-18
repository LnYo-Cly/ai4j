package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.LeaseReclaimResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Durable persistence store for task-to-worktree bindings and active local worker leases
 * (DEF-RT-06, DEF-OPS-01, DEF-OPS-02).
 *
 * <p>Survives daemon restarts so {@code harness_worktree_merge}, {@code completeTask}, and
 * startup orphan recovery never lose track of worktrees or in-flight local worker leases.</p>
 */
final class WorktreeBindingStore {

    private static final Logger LOG = Logger.getLogger(WorktreeBindingStore.class.getName());

    private final Path workspacePath;
    private final Path storeDir;
    private final Path bindingsFile;
    private final Path activeWorkersFile;
    private final String currentProcessId;
    private final Object ioLock = new Object();

    private final ConcurrentHashMap<String, Map<String, String>> taskWorktreeBindings =
            new ConcurrentHashMap<String, Map<String, String>>();
    private final ConcurrentHashMap<String, Map<String, Object>> persistedActiveWorkers =
            new ConcurrentHashMap<String, Map<String, Object>>();
    private final java.util.Set<Path> externalConflictStoreDirs =
            Collections.newSetFromMap(new ConcurrentHashMap<Path, Boolean>());

    WorktreeBindingStore(Path workspacePath) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
        this.storeDir = this.workspacePath.resolve(".ai4j").resolve("harness");
        this.bindingsFile = this.storeDir.resolve("worktree-bindings.json");
        this.activeWorkersFile = this.storeDir.resolve("active-workers.json");
        this.currentProcessId = resolveCurrentProcessId();
        loadBindings();
        loadActiveWorkers();
    }

    String getCurrentProcessId() {
        return currentProcessId;
    }

    /**
     * Registers an Edge runner state directory whose {@code conflicts/} sub-store must be consulted
     * before cleaning up a task worktree (Edge state dirs live outside the workspace).
     */
    void registerExternalConflictStoreDir(Path stateDir) {
        if (stateDir != null) {
            externalConflictStoreDirs.add(stateDir.toAbsolutePath().normalize());
        }
    }

    Path getBindingsFile() {
        return bindingsFile;
    }

    Path getActiveWorkersFile() {
        return activeWorkersFile;
    }

    Map<String, String> getBinding(String taskId) {
        if (taskId == null) {
            return null;
        }
        Map<String, String> existing = taskWorktreeBindings.get(taskId);
        return existing == null ? null : new LinkedHashMap<String, String>(existing);
    }

    Map<String, Map<String, String>> listBindings() {
        Map<String, Map<String, String>> copy = new LinkedHashMap<String, Map<String, String>>();
        for (Map.Entry<String, Map<String, String>> entry : taskWorktreeBindings.entrySet()) {
            copy.put(entry.getKey(), new LinkedHashMap<String, String>(entry.getValue()));
        }
        return copy;
    }

    void putBinding(String taskId, Map<String, String> binding) {
        if (taskId == null || taskId.trim().isEmpty() || binding == null || binding.isEmpty()) {
            return;
        }
        taskWorktreeBindings.put(taskId.trim(), new LinkedHashMap<String, String>(binding));
        saveBindings();
    }

    void removeBinding(String taskId) {
        if (taskId == null) {
            return;
        }
        if (taskWorktreeBindings.remove(taskId) != null) {
            saveBindings();
        }
    }

    void recordActiveWorker(String activityId,
                            String taskId,
                            String executionId,
                            String leaseId,
                            long fencingToken,
                            String workerId,
                            String runtimeId,
                            String worktreePath,
                            String worktreeBranch) {
        if (activityId == null || activityId.trim().isEmpty()) {
            return;
        }
        Map<String, Object> record = new LinkedHashMap<String, Object>();
        record.put("activityId", activityId);
        record.put("taskId", taskId);
        record.put("executionId", executionId);
        record.put("leaseId", leaseId);
        record.put("fencingToken", Long.valueOf(fencingToken));
        record.put("workerId", workerId);
        record.put("runtimeId", runtimeId);
        if (worktreePath != null) {
            record.put("worktreePath", worktreePath);
        }
        if (worktreeBranch != null) {
            record.put("worktreeBranch", worktreeBranch);
        }
        record.put("processId", currentProcessId);
        record.put("startedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        persistedActiveWorkers.put(activityId, record);
        saveActiveWorkers();
    }

    void clearActiveWorker(String activityId) {
        if (activityId == null) {
            return;
        }
        if (persistedActiveWorkers.remove(activityId) != null) {
            saveActiveWorkers();
        }
    }

    Map<String, Map<String, Object>> listPersistedActiveWorkers() {
        Map<String, Map<String, Object>> copy = new LinkedHashMap<String, Map<String, Object>>();
        for (Map.Entry<String, Map<String, Object>> entry : persistedActiveWorkers.entrySet()) {
            copy.put(entry.getKey(), new LinkedHashMap<String, Object>(entry.getValue()));
        }
        return copy;
    }

    /**
     * Reclaims expired Harness leases and recovers any orphaned {@code RUNNING} local worker
     * executions left behind by a previous crashed daemon process (DEF-OPS-01).
     */
    Map<String, Object> recoverOrphansOnStartup(HarnessCommandGateway gateway) {
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        int reclaimedExpired = 0;
        List<String> recoveredExecutionIds = new ArrayList<String>();
        if (gateway == null) {
            report.put("reclaimedExpired", Integer.valueOf(0));
            report.put("recoveredOrphans", Integer.valueOf(0));
            report.put("recoveredExecutionIds", recoveredExecutionIds);
            return report;
        }

        try {
            LeaseReclaimResult reclaimResult = gateway.reclaimExpiredLeases(true, 100);
            if (reclaimResult != null) {
                reclaimedExpired = reclaimResult.getReclaimedCount();
                if (reclaimResult.getReclaimedExecutionIds() != null) {
                    recoveredExecutionIds.addAll(reclaimResult.getReclaimedExecutionIds());
                }
            }
        } catch (RuntimeException ex) {
            LOG.log(Level.WARNING, "Failed to reclaim expired leases during startup recovery", ex);
        }

        List<String> staleActivityIds = new ArrayList<String>();
        for (Map.Entry<String, Map<String, Object>> entry : persistedActiveWorkers.entrySet()) {
            String activityId = entry.getKey();
            Map<String, Object> rec = entry.getValue();
            if (rec == null) {
                staleActivityIds.add(activityId);
                continue;
            }
            String recordedPid = stringVal(rec.get("processId"));
            // On startup, any persisted active worker from an earlier process (or dead slot with no
            // in-memory runner in this fresh orchestrator) is orphaned and must be recovered.
            String executionId = stringVal(rec.get("executionId"));
            String leaseId = stringVal(rec.get("leaseId"));
            String workerId = stringVal(rec.get("workerId"));
            long fencingToken = longVal(rec.get("fencingToken"), 0L);

            if (executionId != null) {
                ExecutionRecord exec = gateway.getExecution(executionId);
                if (exec != null && ExecutionStatus.RUNNING.equals(exec.getStatus())) {
                    boolean recovered = false;
                    if (leaseId != null && workerId != null && fencingToken > 0L) {
                        try {
                            gateway.releaseExecution(executionId, leaseId, fencingToken, workerId);
                            recovered = true;
                        } catch (RuntimeException ex) {
                            LOG.log(Level.FINE, "releaseExecution fell back to reconcile for orphan " + executionId, ex);
                        }
                    }
                    if (!recovered) {
                        try {
                            gateway.reconcileExecution(
                                    executionId,
                                    ExecutionStatus.READY,
                                    "Recovered orphaned local worker execution on daemon startup (previous pid="
                                            + (recordedPid == null ? "unknown" : recordedPid) + ")",
                                    HarnessActor.system("orphan-recovery")
                            );
                            recovered = true;
                        } catch (RuntimeException ex) {
                            LOG.log(Level.WARNING, "Failed to reconcile orphaned execution " + executionId, ex);
                        }
                    }
                    if (recovered && !recoveredExecutionIds.contains(executionId)) {
                        recoveredExecutionIds.add(executionId);
                    }
                }
            }
            staleActivityIds.add(activityId);
        }

        if (!staleActivityIds.isEmpty()) {
            for (String staleId : staleActivityIds) {
                persistedActiveWorkers.remove(staleId);
            }
            saveActiveWorkers();
        }

        report.put("reclaimedExpired", Integer.valueOf(reclaimedExpired));
        report.put("recoveredOrphans", Integer.valueOf(recoveredExecutionIds.size()));
        report.put("recoveredExecutionIds", recoveredExecutionIds);
        return report;
    }

    /**
     * Cleans up a task's bound Git worktree and removes its persisted binding (DEF-RT-06).
     */
    Map<String, Object> cleanupTaskWorktree(String taskId) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("taskId", taskId);
        result.put("cleaned", Boolean.FALSE);
        if (taskId == null || taskId.trim().isEmpty()) {
            return result;
        }
        Map<String, String> binding = taskWorktreeBindings.get(taskId);
        Path wtDir = null;
        String branch = null;
        if (binding != null) {
            if (binding.get("path") != null) {
                wtDir = Paths.get(binding.get("path")).toAbsolutePath().normalize();
            }
            branch = binding.get("branch");
        }
        if (wtDir == null) {
            String sanitized = taskId.replaceAll("[^a-zA-Z0-9._-]+", "-");
            String shortId = sanitized.length() > 36 ? sanitized.substring(0, 36) : sanitized;
            String wtName = shortId.startsWith("task-") ? shortId : ("task-" + shortId);
            Path candidate = workspacePath.resolve(".worktrees").resolve(wtName.toLowerCase(Locale.ROOT))
                    .toAbsolutePath().normalize();
            if (Files.isDirectory(candidate)) {
                wtDir = candidate;
            }
        }
        if (wtDir == null || !Files.isDirectory(wtDir)) {
            removeBinding(taskId);
            return result;
        }
        try {
            if (EdgeFencingConflictSupport.hasFencedWorktreeMarker(wtDir)) {
                result.put("reason", "FENCED_DRAFT_PRESERVED");
                result.put("preservedDraft", Boolean.TRUE);
                return result;
            }
            Map<String, Object> gitStatus = runProcess(wtDir, Arrays.asList("git", "status", "--porcelain"), 10, null);
            String dirty = gitStatus == null ? "" : String.valueOf(gitStatus.get("output")).trim();
            if (!dirty.isEmpty()) {
                result.put("reason", "UNCOMMITTED_CHANGES_PRESERVED");
                result.put("preservedDraft", Boolean.TRUE);
                return result;
            }
            try {
                if (hasUnresolvedFencedConflict(taskId)) {
                    result.put("reason", "FENCED_DRAFT_PRESERVED");
                    result.put("preservedDraft", Boolean.TRUE);
                    return result;
                }
            } catch (RuntimeException ignored) { }
            WorktreeToolsExecutor wtExec = new WorktreeToolsExecutor(workspacePath);
            wtExec.exitWorktree(wtDir.toString(), true, true, branch);
            removeBinding(taskId);
            result.put("cleaned", Boolean.TRUE);
            result.put("worktreePath", wtDir.toString());
            if (branch != null) {
                result.put("branch", branch);
            }
        } catch (Exception ex) {
            LOG.log(Level.WARNING, "Best-effort worktree cleanup failed for task " + taskId + ": " + ex.getMessage(), ex);
            result.put("warning", ex.getMessage());
        }
        return result;
    }

    private boolean hasUnresolvedFencedConflict(String taskId) {
        List<Path> dirs = new ArrayList<Path>();
        dirs.add(storeDir);
        dirs.addAll(externalConflictStoreDirs);
        for (Path dir : dirs) {
            try {
                EdgeFencingConflictSupport.ConflictStore cs = new EdgeFencingConflictSupport.ConflictStore(dir);
                for (EdgeFencingConflictSupport.EdgeSyncConflictRecord rec : cs.listAll()) {
                    if (rec != null && taskId.equals(rec.getTaskId())
                            && !EdgeFencingConflictSupport.STATUS_RESOLVED.equalsIgnoreCase(rec.getStatus())) {
                        return true;
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        return false;
    }

    private void loadBindings() {
        if (!Files.isRegularFile(bindingsFile)) {
            return;
        }
        try {
            String raw = new String(Files.readAllBytes(bindingsFile), StandardCharsets.UTF_8);
            JsonNode root = CliJson.parseObjectOrNull(raw);
            if (root == null || !root.isObject()) {
                return;
            }
            Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                JsonNode val = entry.getValue();
                if (val == null || !val.isObject()) {
                    continue;
                }
                Map<String, String> binding = new LinkedHashMap<String, String>();
                Iterator<Map.Entry<String, JsonNode>> sub = val.fields();
                while (sub.hasNext()) {
                    Map.Entry<String, JsonNode> sf = sub.next();
                    if (sf.getValue() != null && !sf.getValue().isNull()) {
                        binding.put(sf.getKey(), sf.getValue().asText());
                    }
                }
                if (!binding.isEmpty()) {
                    taskWorktreeBindings.put(entry.getKey(), binding);
                }
            }
        } catch (IOException ex) {
            LOG.log(Level.WARNING, "Failed to read worktree-bindings.json: " + ex.getMessage(), ex);
        }
    }

    private void saveBindings() {
        synchronized (ioLock) {
            try {
                writeAtomic(bindingsFile, CliJson.toPrettyJson(taskWorktreeBindings));
            } catch (IOException ex) {
                LOG.log(Level.WARNING, "Failed to persist worktree-bindings.json: " + ex.getMessage(), ex);
            }
        }
    }

    private void loadActiveWorkers() {
        if (!Files.isRegularFile(activeWorkersFile)) {
            return;
        }
        try {
            String raw = new String(Files.readAllBytes(activeWorkersFile), StandardCharsets.UTF_8);
            JsonNode root = CliJson.parseObjectOrNull(raw);
            if (root == null || !root.isObject()) {
                return;
            }
            Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                JsonNode val = entry.getValue();
                if (val == null || !val.isObject()) {
                    continue;
                }
                Map<String, Object> map = new LinkedHashMap<String, Object>();
                Iterator<Map.Entry<String, JsonNode>> sub = val.fields();
                while (sub.hasNext()) {
                    Map.Entry<String, JsonNode> sf = sub.next();
                    JsonNode v = sf.getValue();
                    if (v == null || v.isNull()) {
                        continue;
                    }
                    if (v.isIntegralNumber()) {
                        map.put(sf.getKey(), Long.valueOf(v.asLong()));
                    } else if (v.isBoolean()) {
                        map.put(sf.getKey(), Boolean.valueOf(v.asBoolean()));
                    } else {
                        map.put(sf.getKey(), v.asText());
                    }
                }
                if (!map.isEmpty()) {
                    persistedActiveWorkers.put(entry.getKey(), map);
                }
            }
        } catch (IOException ex) {
            LOG.log(Level.WARNING, "Failed to read active-workers.json: " + ex.getMessage(), ex);
        }
    }

    private void saveActiveWorkers() {
        synchronized (ioLock) {
            boolean wasInterrupted = Thread.interrupted();
            try {
                writeAtomic(activeWorkersFile, CliJson.toPrettyJson(persistedActiveWorkers));
            } catch (IOException ex) {
                LOG.log(Level.WARNING, "Failed to persist active-workers.json: " + ex.getMessage(), ex);
            } finally {
                if (wasInterrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    Map<String, String> ensureTaskWorktree(String taskId, String customBranch) {
        try {
            if (!HarnessRuntimeOrchestrator.isGitRepository(workspacePath)) {
                return null;
            }
            if (taskId != null) {
                Map<String, String> persisted = taskWorktreeBindings.get(taskId);
                if (persisted != null && persisted.get("path") != null
                        && Files.isDirectory(Paths.get(persisted.get("path")))) {
                    return new LinkedHashMap<String, String>(persisted);
                }
            }
            String shortId = taskId == null ? ("wt-" + System.currentTimeMillis())
                    : taskId.replaceAll("[^a-zA-Z0-9._-]+", "-");
            if (shortId.length() > 36) {
                shortId = shortId.substring(0, 36);
            }
            String wtName = shortId.startsWith("task-") ? shortId : ("task-" + shortId);
            String branch = customBranch != null ? customBranch : ("harness/" + wtName);
            Path expectedDir = workspacePath.resolve(".worktrees").resolve(wtName.toLowerCase(Locale.ROOT))
                    .toAbsolutePath().normalize();
            if (Files.isDirectory(expectedDir)) {
                Map<String, String> existing = new LinkedHashMap<String, String>();
                existing.put("name", wtName);
                existing.put("path", expectedDir.toString());
                existing.put("branch", branch);
                return existing;
            }
            WorktreeToolsExecutor wtExec = new WorktreeToolsExecutor(workspacePath);
            Map<String, Object> created = wtExec.enterWorktree(wtName, branch);
            Map<String, String> out = new LinkedHashMap<String, String>();
            out.put("name", String.valueOf(created.get("name")));
            out.put("path", String.valueOf(created.get("path")));
            out.put("branch", String.valueOf(created.get("branch")));
            return out;
        } catch (IOException | InterruptedException | RuntimeException ex) {
            LOG.log(Level.WARNING, "Could not provision worktree for task " + taskId + ": " + ex.getMessage(), ex);
            return null;
        }
    }

    static Map<String, Object> captureGitDiff(Path dir) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("hasChanges", Boolean.FALSE);
        if (!HarnessRuntimeOrchestrator.isGitRepository(dir)) {
            return result;
        }
        try {
            Map<String, Object> statusOut = runProcess(dir, Arrays.asList("git", "status", "--short"), 15, null);
            String statusText = statusOut == null ? "" : String.valueOf(statusOut.get("output")).trim();
            if (statusText.isEmpty()) {
                return result;
            }
            List<String> changedFiles = new ArrayList<String>();
            for (String line : statusText.split("\\r?\\n")) {
                String t = line.trim();
                if (t.length() >= 3) {
                    String pathPart = t.substring(2).trim();
                    int arrow = pathPart.indexOf(" -> ");
                    if (arrow >= 0) {
                        pathPart = pathPart.substring(arrow + 4).trim();
                    }
                    if (!pathPart.isEmpty()) {
                        changedFiles.add(pathPart);
                    }
                }
            }
            Map<String, Object> statOut = runProcess(dir, Arrays.asList("git", "diff", "--stat"), 15, null);
            String statText = statOut == null ? "" : String.valueOf(statOut.get("output")).trim();
            if (statText.isEmpty()) {
                statText = statusText;
            }
            Map<String, Object> diffOut = runProcess(dir, Arrays.asList("git", "diff", "--no-color"), 15, null);
            String diffText = diffOut == null ? "" : String.valueOf(diffOut.get("output"));
            if (diffText.length() > 2400) {
                diffText = diffText.substring(0, 2400) + "\n... (diff truncated)";
            }
            result.put("hasChanges", Boolean.TRUE);
            result.put("files", changedFiles);
            result.put("stat", statText);
            result.put("preview", diffText.trim().isEmpty() ? statusText : diffText);
            return result;
        } catch (RuntimeException ignored) {
            return result;
        }
    }

    static Map<String, Object> runVerifyCommand(Path dir,
                                                String command,
                                                int timeoutSec,
                                                LocalWorkerRuntimeSupport.ActiveWorkerHandle handle) {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> cmd = isWindows
                ? Arrays.asList("cmd.exe", "/c", command)
                : Arrays.asList("sh", "-c", command);
        long start = System.currentTimeMillis();
        Map<String, Object> procRes = runProcess(dir, cmd, timeoutSec, handle);
        long dur = System.currentTimeMillis() - start;
        int exitCode = procRes == null ? -1 : ((Number) procRes.get("exitCode")).intValue();
        String output = procRes == null ? "Failed to launch verification command" : String.valueOf(procRes.get("output"));
        String tail = output.length() > 2000 ? output.substring(output.length() - 2000) : output;
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("command", command);
        out.put("exitCode", Integer.valueOf(exitCode));
        out.put("passed", Boolean.valueOf(exitCode == 0));
        out.put("durationMs", Long.valueOf(dur));
        out.put("outputTail", tail.trim());
        return out;
    }

    static Map<String, Object> runProcess(Path dir,
                                          List<String> cmd,
                                          int timeoutSec,
                                          LocalWorkerRuntimeSupport.ActiveWorkerHandle handle) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            if (dir != null && Files.isDirectory(dir)) {
                pb.directory(dir.toFile());
            }
            pb.redirectErrorStream(true);
            proc = pb.start();
            final Process startedProc = proc;
            if (handle != null) {
                handle.registerProcess(startedProc);
            }
            final StringBuilder buf = new StringBuilder();
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(startedProc.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (buf.length() < 64000) {
                                if (buf.length() > 0) {
                                    buf.append('\n');
                                }
                                buf.append(line);
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
            }, "ai4j-verify-reader");
            reader.setDaemon(true);
            reader.start();
            boolean finished = startedProc.waitFor(timeoutSec, TimeUnit.SECONDS);
            int code;
            if (!finished) {
                startedProc.destroyForcibly();
                code = -1;
                buf.append("\n[Command timed out after ").append(timeoutSec).append("s]");
            } else {
                code = startedProc.exitValue();
            }
            reader.join(1000L);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("exitCode", Integer.valueOf(code));
            out.put("output", buf.toString());
            return out;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (proc != null && proc.isAlive()) {
                proc.destroyForcibly();
            }
            Map<String, Object> err = new LinkedHashMap<String, Object>();
            err.put("exitCode", Integer.valueOf(-1));
            err.put("output", "Interrupted");
            return err;
        } catch (Exception ex) {
            Map<String, Object> err = new LinkedHashMap<String, Object>();
            err.put("exitCode", Integer.valueOf(-1));
            err.put("output", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            return err;
        } finally {
            if (handle != null && proc != null) {
                handle.clearProcess(proc);
            }
        }
    }

    static void writeAtomic(Path target, String content) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path fileNamePath = normalized.getFileName();
        String prefix = (fileNamePath == null ? "ai4j" : fileNamePath.toString()) + ".";
        Path tmp = Files.createTempFile(parent == null ? Paths.get(".") : parent, prefix, ".tmp");
        try {
            Files.write(tmp, (content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, normalized, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, normalized, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // Best-effort cleanup of temp file if move failed.
            }
        }
    }

    private static String resolveCurrentProcessId() {
        try {
            String runtimeName = ManagementFactory.getRuntimeMXBean().getName();
            if (runtimeName != null && !runtimeName.trim().isEmpty()) {
                return runtimeName.trim();
            }
        } catch (RuntimeException ignored) {
        }
        return "jvm-" + System.identityHashCode(WorktreeBindingStore.class);
    }

    private static String stringVal(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    private static long longVal(Object raw, long fallback) {
        if (raw instanceof Number) {
            return ((Number) raw).longValue();
        }
        if (raw != null) {
            try {
                return Long.parseLong(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }
}
