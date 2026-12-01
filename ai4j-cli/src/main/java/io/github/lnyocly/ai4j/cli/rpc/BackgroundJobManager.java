package io.github.lnyocly.ai4j.cli.rpc;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Manages asynchronous background shell jobs ({@code bash(run_in_background=true)},
 * {@code job_start}, {@code job_list}, {@code job_output}, {@code job_kill}) with
 * incremental log reading and automatic completion notifications for the next agent turn.
 */
final class BackgroundJobManager implements Closeable {

    private static final int MAX_BUFFER_CHARS = 256 * 1024;
    private static final int MAX_JOBS_RETAINED = 64;

    interface JobEventListener {
        void onJobsChanged(Map<String, Object> snapshot);

        void onJobCompleted(Map<String, Object> jobSummary, String completionNotice);
    }

    private static final class JobEntry {
        final String jobId;
        final String command;
        final String cwd;
        final long startedAtMs;
        final Process process;
        final StringBuilder output = new StringBuilder();
        final Object outputLock = new Object();
        volatile String status = "running"; // running | completed | failed | killed
        volatile Integer exitCode;
        volatile long finishedAtMs;
        volatile int lastReadOffset;

        JobEntry(String jobId, String command, String cwd, Process process) {
            this.jobId = jobId;
            this.command = command;
            this.cwd = cwd;
            this.startedAtMs = System.currentTimeMillis();
            this.process = process;
        }

        void appendOutput(String line) {
            if (line == null) {
                return;
            }
            synchronized (outputLock) {
                if (output.length() > 0) {
                    output.append('\n');
                }
                output.append(line);
                if (output.length() > MAX_BUFFER_CHARS) {
                    int drop = output.length() - MAX_BUFFER_CHARS;
                    output.delete(0, drop);
                    lastReadOffset = Math.max(0, lastReadOffset - drop);
                }
            }
        }

        String readOutput(Integer offset, Integer limit, boolean incremental) {
            synchronized (outputLock) {
                int len = output.length();
                int start;
                if (offset != null && offset.intValue() >= 0) {
                    start = Math.min(offset.intValue(), len);
                } else if (incremental) {
                    start = Math.min(lastReadOffset, len);
                } else {
                    int cap = limit != null && limit.intValue() > 0 ? limit.intValue() : 8192;
                    start = Math.max(0, len - cap);
                }
                int maxLen = limit != null && limit.intValue() > 0 ? limit.intValue() : 16384;
                int end = Math.min(len, start + maxLen);
                String chunk = output.substring(start, end);
                if (incremental || offset == null) {
                    lastReadOffset = end;
                }
                return chunk;
            }
        }

        String tailPreview(int maxChars) {
            synchronized (outputLock) {
                int len = output.length();
                if (len <= maxChars) {
                    return output.toString().trim();
                }
                return output.substring(len - maxChars).trim();
            }
        }

        int totalChars() {
            synchronized (outputLock) {
                return output.length();
            }
        }

        Map<String, Object> toSummaryMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("jobId", jobId);
            m.put("command", command);
            m.put("cwd", cwd);
            m.put("status", status);
            m.put("exitCode", exitCode);
            m.put("startedAtMs", Long.valueOf(startedAtMs));
            m.put("finishedAtMs", finishedAtMs > 0 ? Long.valueOf(finishedAtMs) : null);
            long elapsed = (finishedAtMs > 0 ? finishedAtMs : System.currentTimeMillis()) - startedAtMs;
            m.put("durationMs", Long.valueOf(Math.max(0L, elapsed)));
            m.put("outputChars", Integer.valueOf(totalChars()));
            m.put("preview", tailPreview(320));
            return m;
        }
    }

    private final Path workspacePath;
    private final JobEventListener listener;
    private final Map<String, JobEntry> jobs = new ConcurrentHashMap<String, JobEntry>();
    private final List<String> jobOrder = new CopyOnWriteArrayList<String>();
    private final ConcurrentLinkedQueue<String> pendingCompletionNotices = new ConcurrentLinkedQueue<String>();

    BackgroundJobManager(Path workspacePath, JobEventListener listener) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
        this.listener = listener;
    }

    Map<String, Object> startJob(String command, String cwd) throws IOException {
        if (command == null || command.trim().isEmpty()) {
            throw new IllegalArgumentException("command is required");
        }
        Path workDir = resolveWorkDir(cwd);
        String jobId = "job-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

        ProcessBuilder pb = buildShellProcess(command.trim(), workDir);
        pb.redirectErrorStream(true);
        Process process = pb.start();

        final JobEntry entry = new JobEntry(jobId, command.trim(), workDir.toString(), process);
        jobs.put(jobId, entry);
        jobOrder.add(jobId);
        trimOldCompletedJobs();

        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(entry.process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        entry.appendOutput(line);
                    }
                } catch (IOException ignored) {
                }
            }
        }, "ai4j-job-reader-" + jobId);
        reader.setDaemon(true);
        reader.start();

        Thread waiter = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    int code = entry.process.waitFor();
                    try {
                        reader.join(1500L);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    entry.exitCode = Integer.valueOf(code);
                    entry.finishedAtMs = System.currentTimeMillis();
                    if (!"killed".equals(entry.status)) {
                        entry.status = code == 0 ? "completed" : "failed";
                    }
                    String preview = entry.tailPreview(400);
                    String notice = "Background job " + entry.jobId + " (" + clip(entry.command, 80) + ") finished "
                            + "(status: " + entry.status + ", exitCode: " + code + ")."
                            + (preview.isEmpty() ? "" : " Tail output: " + preview);
                    pendingCompletionNotices.add(notice);
                    if (listener != null) {
                        listener.onJobCompleted(entry.toSummaryMap(), notice);
                        listener.onJobsChanged(snapshot());
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "ai4j-job-waiter-" + jobId);
        waiter.setDaemon(true);
        waiter.start();

        if (listener != null) {
            listener.onJobsChanged(snapshot());
        }

        Map<String, Object> out = entry.toSummaryMap();
        out.put("background", Boolean.TRUE);
        out.put("message", "Started background job " + jobId + ". Use job_output(jobId=\"" + jobId + "\") to inspect output or job_kill to stop.");
        return out;
    }

    Map<String, Object> listJobs() {
        return snapshot();
    }

    Map<String, Object> readJobOutput(String jobId, Integer offset, Integer limit, boolean waitForCompletion, int waitSeconds) {
        JobEntry entry = requireJob(jobId);
        if (waitForCompletion && "running".equals(entry.status)) {
            long deadline = System.currentTimeMillis() + Math.max(1, Math.min(60, waitSeconds)) * 1000L;
            while ("running".equals(entry.status) && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(200L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        String chunk = entry.readOutput(offset, limit, offset == null);
        Map<String, Object> out = entry.toSummaryMap();
        out.put("output", chunk.isEmpty() ? "(no new output)" : chunk);
        out.put("nextOffset", Integer.valueOf(entry.lastReadOffset));
        return out;
    }

    Map<String, Object> killJob(String jobId) {
        JobEntry entry = requireJob(jobId);
        if ("running".equals(entry.status)) {
            entry.status = "killed";
            try {
                entry.process.destroy();
                if (!entry.process.waitFor(2L, TimeUnit.SECONDS)) {
                    entry.process.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                entry.process.destroyForcibly();
            }
            entry.finishedAtMs = System.currentTimeMillis();
            if (listener != null) {
                listener.onJobsChanged(snapshot());
            }
        }
        Map<String, Object> out = entry.toSummaryMap();
        out.put("killed", Boolean.TRUE);
        return out;
    }

    List<String> drainCompletionNotices() {
        List<String> notices = new ArrayList<String>();
        String next;
        while ((next = pendingCompletionNotices.poll()) != null) {
            notices.add(next);
        }
        return notices;
    }

    Map<String, Object> snapshot() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        int runningCount = 0;
        for (int i = jobOrder.size() - 1; i >= 0; i--) {
            String id = jobOrder.get(i);
            JobEntry entry = jobs.get(id);
            if (entry == null) {
                continue;
            }
            if ("running".equals(entry.status)) {
                runningCount++;
            }
            list.add(entry.toSummaryMap());
        }
        Map<String, Object> snap = new LinkedHashMap<String, Object>();
        snap.put("jobs", list);
        snap.put("runningCount", Integer.valueOf(runningCount));
        snap.put("totalCount", Integer.valueOf(list.size()));
        return snap;
    }

    @Override
    public void close() {
        for (JobEntry entry : jobs.values()) {
            if ("running".equals(entry.status)) {
                entry.status = "killed";
                try {
                    entry.process.destroyForcibly();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private JobEntry requireJob(String jobId) {
        if (jobId == null || jobId.trim().isEmpty()) {
            throw new IllegalArgumentException("jobId is required");
        }
        JobEntry entry = jobs.get(jobId.trim());
        if (entry == null) {
            throw new IllegalArgumentException("Unknown background job: " + jobId);
        }
        return entry;
    }

    private Path resolveWorkDir(String cwd) {
        if (cwd == null || cwd.trim().isEmpty()) {
            return workspacePath;
        }
        Path candidate = Paths.get(cwd.trim());
        Path resolved = candidate.isAbsolute() ? candidate.normalize() : workspacePath.resolve(candidate).normalize();
        if (!Files.isDirectory(resolved)) {
            throw new IllegalArgumentException("Working directory does not exist: " + resolved);
        }
        return resolved;
    }

    private static ProcessBuilder buildShellProcess(String command, Path workDir) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        ProcessBuilder pb;
        if (os.contains("win")) {
            pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", command);
        } else {
            pb = new ProcessBuilder("/bin/bash", "-lc", command);
        }
        pb.directory(workDir.toFile());
        return pb;
    }

    private void trimOldCompletedJobs() {
        while (jobOrder.size() > MAX_JOBS_RETAINED) {
            String removedId = null;
            for (String id : jobOrder) {
                JobEntry e = jobs.get(id);
                if (e != null && !"running".equals(e.status)) {
                    removedId = id;
                    break;
                }
            }
            if (removedId == null) {
                break;
            }
            jobOrder.remove(removedId);
            jobs.remove(removedId);
        }
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        String single = s.replace('\r', ' ').replace('\n', ' ').trim();
        return single.length() <= max ? single : single.substring(0, max - 1) + "…";
    }
}
