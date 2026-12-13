package io.github.lnyocly.ai4j.harness.docsync;

import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessDigests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Guardrail #6 protection for bidirectional Markdown sync and public ledger Git sync:
 * <ul>
 *   <li>{@code contentSha256} echo-loop suppression so materialized writes do not re-trigger sync loops.</li>
 *   <li>Configurable debounce window (default 400ms) coalescing rapid editor saves.</li>
 *   <li>{@code .git/index.lock} pause detection supporting both normal repositories and linked git worktrees.</li>
 * </ul>
 */
public class DocSyncGuard {

    public static final long DEFAULT_DEBOUNCE_WINDOW_MS = 400L;
    public static final long DEFAULT_ECHO_SUPPRESSION_WINDOW_MS = 5_000L;

    private final long debounceWindowMs;
    private final long echoSuppressionWindowMs;
    private final Map<String, MaterializedEntry> materializedDigests =
            new ConcurrentHashMap<String, MaterializedEntry>();
    private final Map<String, Long> lastEventTimestamps =
            new ConcurrentHashMap<String, Long>();

    public DocSyncGuard() {
        this(DEFAULT_DEBOUNCE_WINDOW_MS, DEFAULT_ECHO_SUPPRESSION_WINDOW_MS);
    }

    public DocSyncGuard(long debounceWindowMs, long echoSuppressionWindowMs) {
        this.debounceWindowMs = Math.max(0L, debounceWindowMs);
        this.echoSuppressionWindowMs = Math.max(0L, echoSuppressionWindowMs);
    }

    public long getDebounceWindowMs() {
        return debounceWindowMs;
    }

    public long getEchoSuppressionWindowMs() {
        return echoSuppressionWindowMs;
    }

    /** Records a Harness-initiated materialized write so subsequent watcher events with the same SHA-256 are suppressed. */
    public String recordMaterializedWrite(Path filePath, String content) {
        return recordMaterializedWrite(filePath, content, System.currentTimeMillis());
    }

    public String recordMaterializedWrite(Path filePath, String content, long nowEpochMs) {
        String key = normalizeKey(filePath);
        String normalized = DocSyncModels.RefreshRegionPolicy.normalizeLineEndings(content == null ? "" : content);
        String sha = HarnessDigests.sha256Hex(normalized);
        materializedDigests.put(key, new MaterializedEntry(sha, nowEpochMs));
        return sha;
    }

    /**
     * Returns {@code true} if the observed file content matches the exact {@code contentSha256}
     * recently written by Harness within the echo-suppression window.
     */
    public boolean shouldSuppressEcho(Path filePath, String observedContent) {
        return shouldSuppressEcho(filePath, observedContent, System.currentTimeMillis());
    }

    public boolean shouldSuppressEcho(Path filePath, String observedContent, long nowEpochMs) {
        if (filePath == null) {
            return false;
        }
        String key = normalizeKey(filePath);
        MaterializedEntry entry = materializedDigests.get(key);
        if (entry == null) {
            return false;
        }
        if (echoSuppressionWindowMs > 0L && (nowEpochMs - entry.writtenAtEpochMs) > echoSuppressionWindowMs) {
            materializedDigests.remove(key, entry);
            return false;
        }
        String normalized = DocSyncModels.RefreshRegionPolicy.normalizeLineEndings(
                observedContent == null ? "" : observedContent);
        String observedSha = HarnessDigests.sha256Hex(normalized);
        return entry.contentSha256.equals(observedSha);
    }

    /**
     * Evaluates the debounce window for an incoming local editor event.
     * Returns {@code true} when the event arrived too quickly after the previous event
     * and should be coalesced/deferred; returns {@code false} when ready to process.
     */
    public boolean shouldDebounce(Path filePath, long nowEpochMs) {
        if (filePath == null || debounceWindowMs <= 0L) {
            return false;
        }
        String key = normalizeKey(filePath);
        Long previous = lastEventTimestamps.put(key, Long.valueOf(nowEpochMs));
        if (previous == null) {
            return false;
        }
        return (nowEpochMs - previous.longValue()) < debounceWindowMs;
    }

    /** Returns {@code true} if the debounce window has elapsed since the last event on {@code filePath}. */
    public boolean isDebounceElapsed(Path filePath, long nowEpochMs) {
        if (filePath == null || debounceWindowMs <= 0L) {
            return true;
        }
        Long previous = lastEventTimestamps.get(normalizeKey(filePath));
        if (previous == null) {
            return true;
        }
        return (nowEpochMs - previous.longValue()) >= debounceWindowMs;
    }

    public void clearState() {
        materializedDigests.clear();
        lastEventTimestamps.clear();
    }

    /**
     * Detects whether a Git index lock ({@code .git/index.lock}) is active in {@code path}
     * or any of its ancestor directories (handling both standard {@code .git/} folders and
     * linked worktree {@code .git} pointer files).
     */
    public boolean isGitLocked(Path path) {
        if (path == null) {
            return false;
        }
        Path current = path.toAbsolutePath().normalize();
        if (Files.isRegularFile(current)) {
            current = current.getParent();
        }
        while (current != null) {
            Path dotGit = current.resolve(".git");
            if (Files.isDirectory(dotGit)) {
                return Files.exists(dotGit.resolve("index.lock"));
            }
            if (Files.isRegularFile(dotGit)) {
                Path resolvedGitDir = resolveWorktreeGitDir(dotGit);
                if (resolvedGitDir != null) {
                    return Files.exists(resolvedGitDir.resolve("index.lock"));
                }
                return false;
            }
            current = current.getParent();
        }
        return false;
    }

    public void assertNotGitLocked(Path path) {
        if (isGitLocked(path)) {
            throw new HarnessConflictException("GIT_INDEX_LOCKED",
                    "Sync paused because .git/index.lock is present for path: " + path);
        }
    }

    private Path resolveWorktreeGitDir(Path dotGitFile) {
        try {
            String raw = new String(Files.readAllBytes(dotGitFile), StandardCharsets.UTF_8).trim();
            if (raw.startsWith("gitdir:")) {
                String target = raw.substring("gitdir:".length()).trim();
                Path parent = dotGitFile.getParent();
                return parent == null ? dotGitFile.getFileSystem().getPath(target) : parent.resolve(target).normalize();
            }
        } catch (IOException ignored) {
            // Fall through and report unlocked if unreadable.
        }
        return null;
    }

    private static String normalizeKey(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }

    private static final class MaterializedEntry {
        private final String contentSha256;
        private final long writtenAtEpochMs;

        private MaterializedEntry(String contentSha256, long writtenAtEpochMs) {
            this.contentSha256 = contentSha256;
            this.writtenAtEpochMs = writtenAtEpochMs;
        }
    }
}
