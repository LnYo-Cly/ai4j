package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.memory.MemorySnapshot;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.session.CodingSessionManager;
import io.github.lnyocly.ai4j.cli.session.FileCodingSessionStore;
import io.github.lnyocly.ai4j.cli.session.FileSessionEventStore;
import io.github.lnyocly.ai4j.cli.session.StoredCodingSession;
import io.github.lnyocly.ai4j.coding.CodingSession;
import io.github.lnyocly.ai4j.coding.CodingSessionState;
import io.github.lnyocly.ai4j.coding.session.ManagedCodingSession;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Hybrid Shadow-Git + Persisted File-Backup checkpoint, rewind, redo, and session fork service.
 *
 * <p>Persists per-turn checkpoints under {@code ~/.ai4j/sessions/<sessionId>/checkpoints/}:
 * <ul>
 *   <li><b>Shadow Git engine</b>: uses an isolated bare git dir
 *       {@code ~/.ai4j/sessions/<sessionId>/shadow.git} with {@code --git-dir} and
 *       {@code --work-tree=<workspace>} and a private {@code GIT_INDEX_FILE}. Never touches
 *       {@code <workspace>/.git}.</li>
 *   <li><b>File-backup engine</b>: automatic fallback whenever {@code git} is unavailable,
 *       disabled, or times out. Snapshots non-excluded workspace files and supports persisted
 *       pre-edit file backups.</li>
 * </ul>
 */
final class TurnCheckpointService {

    static final String ENGINE_SHADOW_GIT = "shadow-git";
    static final String ENGINE_FILE_BACKUP = "file-backup";

    static final String MODE_BOTH = "both";
    static final String MODE_CONVERSATION_ONLY = "conversation_only";
    static final String MODE_CODE_ONLY = "code_only";

    private static final long GIT_TIMEOUT_SECONDS = 15L;
    private static final int MAX_FULL_BACKUP_FILES = 1000;
    private static final long MAX_SINGLE_BACKUP_FILE_BYTES = 10L * 1024L * 1024L;
    private static final long MAX_TOTAL_BACKUP_BYTES = 50L * 1024L * 1024L;
    private static final String EMPTY_TREE_SHA = "4b825dc642cb6eb9a060e54bf8d69288fbee4904";

    private static final Set<String> EXCLUDED_TOP_DIRS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(".git", "node_modules", "target", ".harness", ".worktrees")
    ));

    private final Path workspacePath;
    private final Path sessionsRoot;
    private final boolean shadowGitEnabled;
    private final String gitExecutable;
    private final Object lock = new Object();
    private final Map<String, Deque<RedoSnapshot>> redoStacks = new ConcurrentHashMap<String, Deque<RedoSnapshot>>();

    TurnCheckpointService(Path workspacePath) {
        this(workspacePath, defaultSessionsRoot(), true, "git");
    }

    TurnCheckpointService(Path workspacePath, Path sessionsRoot, boolean shadowGitEnabled) {
        this(workspacePath, sessionsRoot, shadowGitEnabled, "git");
    }

    TurnCheckpointService(Path workspacePath, Path sessionsRoot, boolean shadowGitEnabled, String gitExecutable) {
        this.workspacePath = workspacePath == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
        this.sessionsRoot = sessionsRoot == null
                ? defaultSessionsRoot()
                : sessionsRoot.toAbsolutePath().normalize();
        this.shadowGitEnabled = shadowGitEnabled;
        this.gitExecutable = isBlank(gitExecutable) ? "git" : gitExecutable.trim();
    }

    private static Path defaultSessionsRoot() {
        return Paths.get(System.getProperty("user.home", "."), ".ai4j", "sessions").toAbsolutePath().normalize();
    }

    Path getSessionDir(String sessionId) {
        return sessionsRoot.resolve(sanitizeSegment(sessionId));
    }

    Path getCheckpointsDir(String sessionId) {
        return getSessionDir(sessionId).resolve("checkpoints");
    }

    Path getShadowGitDir(String sessionId) {
        return getSessionDir(sessionId).resolve("shadow.git");
    }

    /**
     * Captures a persisted pre-turn checkpoint for the given session and turn.
     * Clears any stale redo stack for this session since a new turn is starting.
     */
    TurnCheckpoint captureBeforeTurn(String sessionId,
                                     String turnId,
                                     String userText,
                                     List<Map<String, Object>> attachments,
                                     int memoryMessageCount,
                                     int trajectorySeq) {
        if (isBlank(sessionId) || isBlank(turnId)) {
            throw new IllegalArgumentException("sessionId and turnId are required");
        }
        synchronized (lock) {
            clearRedoStack(sessionId);
            List<TurnCheckpoint> existing = loadCheckpointsLocked(sessionId);
            int nextIndex = existing.size();
            long now = System.currentTimeMillis();

            Path checkpointsDir = getCheckpointsDir(sessionId);
            Path backupDir = checkpointsDir.resolve("backups").resolve(sanitizeSegment(turnId));
            try {
                Files.createDirectories(backupDir);
            } catch (IOException ignored) {
            }

            String engine = ENGINE_FILE_BACKUP;
            String treeSha = null;
            int fileCount = 0;

            if (shadowGitEnabled) {
                ShadowGitCapture gitCapture = tryCaptureShadowGit(sessionId);
                if (gitCapture != null) {
                    engine = ENGINE_SHADOW_GIT;
                    treeSha = gitCapture.treeSha;
                    fileCount = gitCapture.fileCount;
                }
            }

            if (ENGINE_FILE_BACKUP.equals(engine)) {
                FileBackupCapture fbCapture = captureFileBackupSnapshot(backupDir);
                fileCount = fbCapture.fileCount;
            }

            TurnCheckpoint cp = new TurnCheckpoint();
            cp.turnId = turnId;
            cp.index = nextIndex;
            cp.userText = userText == null ? "" : userText;
            cp.attachments = copyAttachments(attachments);
            cp.memoryMessageCount = Math.max(0, memoryMessageCount);
            cp.trajectorySeq = Math.max(0, trajectorySeq);
            cp.treeSha = treeSha;
            cp.backupDir = backupDir.toString();
            cp.engine = engine;
            cp.timestampMs = now;
            cp.fileCount = fileCount;

            existing.add(cp);
            saveCheckpointsLocked(sessionId, existing);
            return cp.copy();
        }
    }

    private final java.util.concurrent.ExecutorService asyncSnapshotExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "ai4j-turn-checkpoint");
                    t.setDaemon(true);
                    return t;
                }
            });

    /**
     * Non-blocking variant used on the live turn-start hot path so Shadow-Git hashing on large
     * repositories never delays first-token latency. Registers the turn metadata synchronously
     * and computes the Shadow-Git tree snapshot asynchronously in the background.
     */
    public void captureBeforeTurnAsync(final String sessionId,
                                       final String turnId,
                                       final String userText,
                                       final List<Map<String, Object>> attachments,
                                       final int memoryMessageCount,
                                       final int trajectorySeq) {
        if (isBlank(sessionId) || isBlank(turnId)) {
            return;
        }
        final Path backupDir = getCheckpointsDir(sessionId).resolve("backups").resolve(sanitizeSegment(turnId));
        final long now = System.currentTimeMillis();
        synchronized (lock) {
            clearRedoStack(sessionId);
            List<TurnCheckpoint> existing = loadCheckpointsLocked(sessionId);
            TurnCheckpoint cp = new TurnCheckpoint();
            cp.turnId = turnId;
            cp.index = existing.size();
            cp.userText = userText == null ? "" : userText;
            cp.attachments = copyAttachments(attachments);
            cp.memoryMessageCount = Math.max(0, memoryMessageCount);
            cp.trajectorySeq = Math.max(0, trajectorySeq);
            cp.treeSha = null;
            cp.backupDir = backupDir.toString();
            cp.engine = ENGINE_FILE_BACKUP;
            cp.timestampMs = now;
            cp.fileCount = 0;
            existing.add(cp);
            saveCheckpointsLocked(sessionId, existing);
        }
        asyncSnapshotExecutor.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    Files.createDirectories(backupDir);
                    ShadowGitCapture gitCapture = shadowGitEnabled ? tryCaptureShadowGit(sessionId) : null;
                    synchronized (lock) {
                        List<TurnCheckpoint> list = loadCheckpointsLocked(sessionId);
                        for (TurnCheckpoint item : list) {
                            if (turnId.equals(item.turnId)) {
                                if (gitCapture != null) {
                                    item.engine = ENGINE_SHADOW_GIT;
                                    item.treeSha = gitCapture.treeSha;
                                    item.fileCount = gitCapture.fileCount;
                                    saveCheckpointsLocked(sessionId, list);
                                }
                                break;
                            }
                        }
                    }
                } catch (IOException | RuntimeException ignored) {
                }
            }
        });
    }

    /**
     * Records a persisted pre-edit backup of a workspace file before a mutating tool edits it.
     * Ensures deterministic reverse-apply restore even in incremental file-backup mode.
     */
    void recordPreEditBackup(String sessionId, String turnId, String relativePath) {
        if (isBlank(sessionId) || isBlank(turnId) || isBlank(relativePath)) {
            return;
        }
        synchronized (lock) {
            try {
                Path resolved = workspacePath.resolve(relativePath).toAbsolutePath().normalize();
                if (!resolved.startsWith(workspacePath)) {
                    return;
                }
                String relKey = workspacePath.relativize(resolved).toString().replace('\\', '/');
                if (isExcludedRelativePath(relKey)) {
                    return;
                }
                Path backupDir = getCheckpointsDir(sessionId).resolve("backups").resolve(sanitizeSegment(turnId));
                Path preEditDir = backupDir.resolve("pre-edit");
                Path manifestFile = backupDir.resolve("pre-edit-manifest.json");
                Files.createDirectories(preEditDir);

                Map<String, Object> manifest = readMapQuietly(manifestFile);
                @SuppressWarnings("unchecked")
                Map<String, Object> entries = manifest.get("files") instanceof Map
                        ? new LinkedHashMap<String, Object>((Map<String, Object>) manifest.get("files"))
                        : new LinkedHashMap<String, Object>();
                if (entries.containsKey(relKey)) {
                    return;
                }
                Map<String, Object> rec = new LinkedHashMap<String, Object>();
                if (Files.isRegularFile(resolved)) {
                    byte[] bytes = Files.readAllBytes(resolved);
                    String blobName = sha256Hex(relKey).substring(0, 16) + ".bak";
                    Files.write(preEditDir.resolve(blobName), bytes);
                    rec.put("existed", Boolean.TRUE);
                    rec.put("blob", blobName);
                } else {
                    rec.put("existed", Boolean.FALSE);
                }
                entries.put(relKey, rec);
                manifest.put("files", entries);
                Files.write(manifestFile, CliJson.toPrettyJsonBytes(manifest));
            } catch (IOException ignored) {
            }
        }
    }

    List<TurnCheckpoint> listCheckpoints(String sessionId) {
        if (isBlank(sessionId)) {
            return Collections.emptyList();
        }
        synchronized (lock) {
            List<TurnCheckpoint> list = loadCheckpointsLocked(sessionId);
            List<TurnCheckpoint> out = new ArrayList<TurnCheckpoint>(list.size());
            for (TurnCheckpoint cp : list) {
                out.add(cp.copy());
            }
            return out;
        }
    }

    boolean canRedo(String sessionId) {
        if (isBlank(sessionId)) {
            return false;
        }
        Deque<RedoSnapshot> stack = redoStacks.get(sessionId);
        return stack != null && !stack.isEmpty();
    }

    void clearRedoStack(String sessionId) {
        if (sessionId != null) {
            redoStacks.remove(sessionId);
        }
    }

    Map<String, Object> buildCheckpointsPayload(String sessionId) {
        List<TurnCheckpoint> cps = listCheckpoints(sessionId);
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>(cps.size());
        String lastEngine = shadowGitEnabled ? ENGINE_SHADOW_GIT : ENGINE_FILE_BACKUP;
        for (TurnCheckpoint cp : cps) {
            rows.add(cp.toMap());
            if (!isBlank(cp.engine)) {
                lastEngine = cp.engine;
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("sessionId", sessionId);
        out.put("checkpoints", rows);
        out.put("canRedo", Boolean.valueOf(canRedo(sessionId)));
        out.put("engine", lastEngine);
        return out;
    }

    /**
     * Rewinds workspace files and/or conversation state to the specified turn checkpoint,
     * pushing the pre-rewind snapshot onto {@code redoStack} so {@link #redo} can reverse it.
     */
    Map<String, Object> rewind(String sessionId,
                               String targetTurnId,
                               String rawMode,
                               ManagedCodingSession managedSession,
                               CodingSessionManager sessionManager,
                               TrajectoryLedger trajectoryLedger) throws IOException {
        if (isBlank(sessionId)) {
            throw new IllegalArgumentException("sessionId is required");
        }
        String mode = normalizeRewindMode(rawMode);
        synchronized (lock) {
            List<TurnCheckpoint> checkpoints = loadCheckpointsLocked(sessionId);
            if (checkpoints.isEmpty()) {
                throw new IllegalStateException("No checkpoints available for session: " + sessionId);
            }
            int targetIdx = -1;
            if (isBlank(targetTurnId)) {
                targetIdx = checkpoints.size() - 1;
            } else {
                for (int i = 0; i < checkpoints.size(); i++) {
                    if (targetTurnId.trim().equals(checkpoints.get(i).turnId)) {
                        targetIdx = i;
                        break;
                    }
                }
            }
            if (targetIdx < 0) {
                throw new IllegalArgumentException("Checkpoint not found for turnId: " + targetTurnId);
            }
            TurnCheckpoint target = checkpoints.get(targetIdx);

            // 1. Build pre-rewind RedoSnapshot before mutating anything
            RedoSnapshot redoSnap = new RedoSnapshot();
            redoSnap.mode = mode;
            redoSnap.timestampMs = System.currentTimeMillis();
            redoSnap.checkpointsSnapshot = copyCheckpoints(checkpoints);
            if (managedSession != null && managedSession.getSession() != null) {
                redoSnap.sessionState = managedSession.getSession().exportState();
            }
            if (trajectoryLedger != null) {
                redoSnap.trajectoryEntries = trajectoryLedger.snapshotEntries();
            }

            List<String> restoredFiles = new ArrayList<String>();
            if (!MODE_CONVERSATION_ONLY.equals(mode)) {
                // Capture current workspace into redo snapshot before restoring
                if (ENGINE_SHADOW_GIT.equals(target.engine) && !isBlank(target.treeSha) && shadowGitEnabled) {
                    ShadowGitCapture currentGit = tryCaptureShadowGit(sessionId);
                    if (currentGit != null) {
                        redoSnap.engine = ENGINE_SHADOW_GIT;
                        redoSnap.treeSha = currentGit.treeSha;
                        restoredFiles.addAll(restoreShadowGitTree(sessionId, currentGit.treeSha, target.treeSha));
                    } else {
                        Path redoBackupDir = getCheckpointsDir(sessionId).resolve("redo-" + redoSnap.timestampMs);
                        captureFileBackupSnapshot(redoBackupDir);
                        redoSnap.engine = ENGINE_FILE_BACKUP;
                        redoSnap.backupDir = redoBackupDir.toString();
                        restoredFiles.addAll(restoreFileBackupRange(checkpoints, targetIdx));
                    }
                } else {
                    Path redoBackupDir = getCheckpointsDir(sessionId).resolve("redo-" + redoSnap.timestampMs);
                    captureFileBackupSnapshot(redoBackupDir);
                    redoSnap.engine = ENGINE_FILE_BACKUP;
                    redoSnap.backupDir = redoBackupDir.toString();
                    restoredFiles.addAll(restoreFileBackupRange(checkpoints, targetIdx));
                }
            }

            // 2. Truncate conversation memory & trajectory when mode != code_only
            if (!MODE_CODE_ONLY.equals(mode)) {
                if (managedSession != null && managedSession.getSession() != null) {
                    truncateCodingSessionMemory(managedSession.getSession(), target.memoryMessageCount);
                    if (sessionManager != null) {
                        try {
                            sessionManager.save(managedSession);
                        } catch (IOException ignored) {
                        }
                    }
                }
                if (trajectoryLedger != null) {
                    trajectoryLedger.truncateToSeq(target.trajectorySeq);
                }
                List<TurnCheckpoint> remaining = new ArrayList<TurnCheckpoint>(checkpoints.subList(0, targetIdx));
                saveCheckpointsLocked(sessionId, remaining);
            }

            Deque<RedoSnapshot> stack = redoStacks.get(sessionId);
            if (stack == null) {
                stack = new ArrayDeque<RedoSnapshot>();
                redoStacks.put(sessionId, stack);
            }
            stack.push(redoSnap);

            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("rewound", Boolean.TRUE);
            result.put("targetTurnId", target.turnId);
            result.put("mode", mode);
            result.put("restoredUserText", target.userText);
            result.put("restoredAttachments", copyAttachments(target.attachments));
            result.put("restoredFiles", restoredFiles);
            result.put("canRedo", Boolean.TRUE);
            return result;
        }
    }

    /**
     * Reverses the most recent rewind by popping from {@code redoStack}.
     */
    Map<String, Object> redo(String sessionId,
                             ManagedCodingSession managedSession,
                             CodingSessionManager sessionManager,
                             TrajectoryLedger trajectoryLedger) throws IOException {
        if (isBlank(sessionId)) {
            throw new IllegalArgumentException("sessionId is required");
        }
        synchronized (lock) {
            Deque<RedoSnapshot> stack = redoStacks.get(sessionId);
            if (stack == null || stack.isEmpty()) {
                Map<String, Object> empty = new LinkedHashMap<String, Object>();
                empty.put("redone", Boolean.FALSE);
                empty.put("restoredFiles", Collections.emptyList());
                empty.put("canRedo", Boolean.FALSE);
                return empty;
            }
            RedoSnapshot snap = stack.pop();
            List<String> restoredFiles = new ArrayList<String>();

            if (!MODE_CONVERSATION_ONLY.equals(snap.mode)) {
                if (ENGINE_SHADOW_GIT.equals(snap.engine) && !isBlank(snap.treeSha) && shadowGitEnabled) {
                    ShadowGitCapture currentGit = tryCaptureShadowGit(sessionId);
                    String currentSha = currentGit == null ? null : currentGit.treeSha;
                    restoredFiles.addAll(restoreShadowGitTree(sessionId, currentSha, snap.treeSha));
                } else if (!isBlank(snap.backupDir)) {
                    restoredFiles.addAll(restoreFullFileBackupDir(Paths.get(snap.backupDir)));
                }
            }

            if (!MODE_CODE_ONLY.equals(snap.mode)) {
                if (managedSession != null && managedSession.getSession() != null && snap.sessionState != null) {
                    managedSession.getSession().restore(snap.sessionState);
                    if (sessionManager != null) {
                        try {
                            sessionManager.save(managedSession);
                        } catch (IOException ignored) {
                        }
                    }
                }
                if (trajectoryLedger != null && snap.trajectoryEntries != null) {
                    trajectoryLedger.restoreEntries(snap.trajectoryEntries);
                }
                if (snap.checkpointsSnapshot != null) {
                    saveCheckpointsLocked(sessionId, snap.checkpointsSnapshot);
                }
            }

            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("redone", Boolean.TRUE);
            result.put("mode", snap.mode);
            result.put("restoredFiles", restoredFiles);
            result.put("canRedo", Boolean.valueOf(!stack.isEmpty()));
            return result;
        }
    }

    /**
     * Forks the active session (or a prefix up to {@code fromTurnId}) into a brand-new sessionId,
     * persisting lineage in {@link SessionMetadataStore} and optionally creating an isolated git
     * worktree under {@code .worktrees/fork-<shortId>}.
     */
    Map<String, Object> fork(ManagedCodingSession sourceManaged,
                             String sourceSessionId,
                             String fromTurnId,
                             boolean createWorktree,
                             String title,
                             CodingSessionManager sessionManager,
                             SessionMetadataStore metadataStore,
                             TrajectoryLedger trajectoryLedger,
                             WorktreeToolsExecutor worktreeToolsExecutor,
                             CodeCommandOptions currentOptions) throws Exception {
        String parentId = trimToNull(sourceSessionId);
        if (parentId == null && sourceManaged != null) {
            parentId = trimToNull(sourceManaged.getSessionId());
        }
        String shortId = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toLowerCase(Locale.ROOT);
        String newSessionId = parentId == null
                ? ("fork-" + shortId)
                : (parentId + "-fork-" + shortId);

        String normalizedFromTurnId = trimToNull(fromTurnId);
        CodingSessionState clonedState = null;
        int memoryCutoff = -1;
        int trajectoryCutoff = -1;
        List<TurnCheckpoint> sourceCheckpoints = parentId == null
                ? Collections.<TurnCheckpoint>emptyList()
                : listCheckpoints(parentId);

        if (normalizedFromTurnId != null && !sourceCheckpoints.isEmpty()) {
            for (int i = 0; i < sourceCheckpoints.size(); i++) {
                if (normalizedFromTurnId.equals(sourceCheckpoints.get(i).turnId)) {
                    if (i + 1 < sourceCheckpoints.size()) {
                        TurnCheckpoint next = sourceCheckpoints.get(i + 1);
                        memoryCutoff = next.memoryMessageCount;
                        trajectoryCutoff = next.trajectorySeq;
                    }
                    break;
                }
            }
        }

        // Resolve source state (prefer live CodingSession, fallback to stored session on disk)
        StoredCodingSession storedSource = null;
        if (sessionManager != null && parentId != null) {
            try {
                storedSource = sessionManager.load(parentId);
            } catch (IOException ignored) {
            }
        }
        if (sourceManaged != null && sourceManaged.getSession() != null) {
            clonedState = sourceManaged.getSession().exportState();
        } else if (storedSource != null) {
            clonedState = storedSource.getState();
        }
        if (clonedState != null && memoryCutoff >= 0) {
            clonedState = truncateStateCopy(clonedState, memoryCutoff, newSessionId);
        } else if (clonedState != null) {
            clonedState = copyStateWithSessionId(clonedState, newSessionId);
        }

        // Gather prefix SessionEvents
        List<SessionEvent> sourceEvents = Collections.emptyList();
        if (sessionManager != null && parentId != null) {
            try {
                sourceEvents = sessionManager.listEvents(parentId, null, null);
            } catch (IOException ignored) {
            }
        }
        List<SessionEvent> prefixEvents = sliceEventsUpToTurn(sourceEvents, normalizedFromTurnId);

        // Optional isolated git worktree creation
        String worktreePath = null;
        if (createWorktree) {
            if (worktreeToolsExecutor == null) {
                throw new IllegalStateException("Worktree executor is unavailable");
            }
            Map<String, Object> wt = worktreeToolsExecutor.enterWorktree("fork-" + shortId, "fork/" + shortId);
            worktreePath = wt == null || wt.get("path") == null ? null : String.valueOf(wt.get("path"));
        }

        long now = System.currentTimeMillis();
        String provider = sourceManaged != null ? sourceManaged.getProvider()
                : (storedSource != null ? storedSource.getProvider()
                : (currentOptions != null && currentOptions.getProvider() != null ? currentOptions.getProvider().getPlatform() : "openai"));
        String protocol = sourceManaged != null ? sourceManaged.getProtocol()
                : (storedSource != null ? storedSource.getProtocol()
                : (currentOptions != null && currentOptions.getProtocol() != null ? currentOptions.getProtocol().getValue() : "chat"));
        String model = sourceManaged != null ? sourceManaged.getModel()
                : (storedSource != null ? storedSource.getModel()
                : (currentOptions != null ? currentOptions.getModel() : null));
        String rootSessionId = sourceManaged != null && !isBlank(sourceManaged.getRootSessionId())
                ? sourceManaged.getRootSessionId()
                : (storedSource != null && !isBlank(storedSource.getRootSessionId())
                ? storedSource.getRootSessionId()
                : (parentId == null ? newSessionId : parentId));

        int memCount = (clonedState != null && clonedState.getMemorySnapshot() != null
                && clonedState.getMemorySnapshot().getItems() != null)
                ? clonedState.getMemorySnapshot().getItems().size()
                : 0;
        String resolvedTitle = trimToNull(title);
        if (resolvedTitle == null) {
            SessionMetadataStore.SessionMeta parentMeta = (metadataStore != null && parentId != null)
                    ? metadataStore.get(parentId)
                    : null;
            String baseTitle = parentMeta != null && !isBlank(parentMeta.title) ? parentMeta.title : parentId;
            resolvedTitle = isBlank(baseTitle) ? ("Fork " + shortId) : (baseTitle + " (fork)");
        }

        // Persist forked session in current workspace store
        Path primarySessionsDir = sessionManager != null && sessionManager.getDirectory() != null
                ? sessionManager.getDirectory()
                : workspacePath.resolve(".ai4j").resolve("sessions");
        persistForkedSessionAt(
                primarySessionsDir,
                newSessionId,
                rootSessionId,
                parentId,
                provider,
                protocol,
                model,
                workspacePath.toString(),
                resolvedTitle,
                memCount,
                now,
                clonedState,
                prefixEvents,
                normalizedFromTurnId
        );
        if (metadataStore != null) {
            metadataStore.setForkLineage(newSessionId, parentId, normalizedFromTurnId, worktreePath, resolvedTitle);
        }

        // Also seed checkpoints prefix for the new session so rewind works immediately on the fork
        if (!sourceCheckpoints.isEmpty()) {
            List<TurnCheckpoint> forkedCheckpoints = new ArrayList<TurnCheckpoint>();
            for (TurnCheckpoint cp : sourceCheckpoints) {
                if (trajectoryCutoff >= 0 && cp.trajectorySeq >= trajectoryCutoff) {
                    break;
                }
                forkedCheckpoints.add(cp.copy());
            }
            synchronized (lock) {
                saveCheckpointsLocked(newSessionId, forkedCheckpoints);
            }
        }

        // If worktree was created, also mirror the forked session & lineage into the worktree workspace
        if (!isBlank(worktreePath)) {
            Path wtRoot = Paths.get(worktreePath).toAbsolutePath().normalize();
            Path wtSessionsDir = wtRoot.resolve(".ai4j").resolve("sessions");
            persistForkedSessionAt(
                    wtSessionsDir,
                    newSessionId,
                    rootSessionId,
                    parentId,
                    provider,
                    protocol,
                    model,
                    wtRoot.toString(),
                    resolvedTitle,
                    memCount,
                    now,
                    clonedState == null ? null : copyState(clonedState, newSessionId, wtRoot.toString(), clonedState.getMemorySnapshot()),
                    prefixEvents,
                    normalizedFromTurnId
            );
            SessionMetadataStore wtMeta = new SessionMetadataStore(wtRoot);
            wtMeta.setForkLineage(newSessionId, parentId, normalizedFromTurnId, worktreePath, resolvedTitle);
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("forked", Boolean.TRUE);
        out.put("sessionId", newSessionId);
        out.put("parentSessionId", parentId);
        out.put("forkedFromTurnId", normalizedFromTurnId);
        out.put("worktreePath", worktreePath);
        out.put("title", resolvedTitle);
        return out;
    }

    private void persistForkedSessionAt(Path sessionsDir,
                                        String newSessionId,
                                        String rootSessionId,
                                        String parentSessionId,
                                        String provider,
                                        String protocol,
                                        String model,
                                        String workspaceStr,
                                        String summary,
                                        int memCount,
                                        long now,
                                        CodingSessionState state,
                                        List<SessionEvent> prefixEvents,
                                        String forkedFromTurnId) throws IOException {
        Files.createDirectories(sessionsDir);
        FileCodingSessionStore store = new FileCodingSessionStore(sessionsDir);
        store.save(StoredCodingSession.builder()
                .sessionId(newSessionId)
                .rootSessionId(rootSessionId)
                .parentSessionId(parentSessionId)
                .provider(provider)
                .protocol(protocol)
                .model(model)
                .workspace(workspaceStr)
                .summary(summary)
                .memoryItemCount(memCount)
                .createdAtEpochMs(now)
                .updatedAtEpochMs(now)
                .state(state)
                .build());

        FileSessionEventStore eventStore = new FileSessionEventStore(sessionsDir.resolve("events"));
        for (SessionEvent ev : prefixEvents) {
            if (ev == null) {
                continue;
            }
            eventStore.append(ev.toBuilder()
                    .eventId(UUID.randomUUID().toString())
                    .sessionId(newSessionId)
                    .build());
        }
        Map<String, Object> forkPayload = new LinkedHashMap<String, Object>();
        if (parentSessionId != null) {
            forkPayload.put("sourceSessionId", parentSessionId);
        }
        if (forkedFromTurnId != null) {
            forkPayload.put("forkedFromTurnId", forkedFromTurnId);
        }
        eventStore.append(SessionEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .sessionId(newSessionId)
                .type(SessionEventType.SESSION_FORKED)
                .turnId("session")
                .timestamp(now)
                .summary("session forked from " + (parentSessionId == null ? "current" : parentSessionId))
                .payload(forkPayload)
                .build());
    }

    private static List<SessionEvent> sliceEventsUpToTurn(List<SessionEvent> events, String fromTurnId) {
        if (events == null || events.isEmpty()) {
            return Collections.emptyList();
        }
        if (isBlank(fromTurnId)) {
            return new ArrayList<SessionEvent>(events);
        }
        int lastMatchIdx = -1;
        for (int i = 0; i < events.size(); i++) {
            SessionEvent ev = events.get(i);
            if (ev != null && fromTurnId.equals(ev.getTurnId())) {
                lastMatchIdx = i;
            }
        }
        if (lastMatchIdx < 0) {
            return new ArrayList<SessionEvent>(events);
        }
        return new ArrayList<SessionEvent>(events.subList(0, lastMatchIdx + 1));
    }

    static void truncateCodingSessionMemory(CodingSession codingSession, int targetMessageCount) {
        if (codingSession == null) {
            return;
        }
        CodingSessionState current = codingSession.exportState();
        if (current == null) {
            return;
        }
        CodingSessionState truncated = truncateStateCopy(current, targetMessageCount, codingSession.getSessionId());
        codingSession.restore(truncated);
    }

    private static CodingSessionState truncateStateCopy(CodingSessionState source, int targetCount, String sessionId) {
        MemorySnapshot snap = source.getMemorySnapshot();
        List<Object> items = (snap == null || snap.getItems() == null)
                ? Collections.<Object>emptyList()
                : snap.getItems();
        int clamped = Math.max(0, Math.min(targetCount, items.size()));
        List<Object> prefix = new ArrayList<Object>(items.subList(0, clamped));
        MemorySnapshot truncatedSnap = MemorySnapshot.from(prefix, snap == null ? null : snap.getSummary());
        return copyState(source, sessionId, source.getWorkspaceRoot(), truncatedSnap);
    }

    private static CodingSessionState copyStateWithSessionId(CodingSessionState source, String sessionId) {
        MemorySnapshot snap = source.getMemorySnapshot();
        List<Object> items = (snap == null || snap.getItems() == null)
                ? Collections.<Object>emptyList()
                : new ArrayList<Object>(snap.getItems());
        MemorySnapshot copied = MemorySnapshot.from(items, snap == null ? null : snap.getSummary());
        return copyState(source, sessionId, source.getWorkspaceRoot(), copied);
    }

    private static CodingSessionState copyState(CodingSessionState source,
                                                String sessionId,
                                                String workspaceRoot,
                                                MemorySnapshot memorySnapshot) {
        return CodingSessionState.builder()
                .sessionId(sessionId)
                .runId(source.getRunId())
                .workspaceRoot(workspaceRoot)
                .memorySnapshot(memorySnapshot)
                .processCount(source.getProcessCount())
                .checkpoint(source.getCheckpoint())
                .latestCompactResult(source.getLatestCompactResult())
                .autoCompactFailureCount(source.getAutoCompactFailureCount())
                .autoCompactCircuitBreakerOpen(source.isAutoCompactCircuitBreakerOpen())
                .processSnapshots(source.getProcessSnapshots() == null
                        ? new ArrayList<io.github.lnyocly.ai4j.coding.process.StoredProcessSnapshot>()
                        : new ArrayList<io.github.lnyocly.ai4j.coding.process.StoredProcessSnapshot>(source.getProcessSnapshots()))
                .build();
    }

    // ---- Shadow Git Engine ----

    private ShadowGitCapture tryCaptureShadowGit(String sessionId) {
        try {
            Path shadowDir = getShadowGitDir(sessionId);
            if (!ensureShadowGitInitialized(shadowDir)) {
                return null;
            }
            Path indexFile = shadowDir.resolve("index");
            GitResult addRes = runShadowGit(shadowDir, indexFile, Arrays.asList("add", "-A"));
            if (!addRes.ok) {
                return null;
            }
            GitResult writeRes = runShadowGit(shadowDir, indexFile, Arrays.asList("write-tree"));
            if (!writeRes.ok || isBlank(writeRes.stdout)) {
                return null;
            }
            String treeSha = writeRes.stdout.trim().split("\\r?\\n")[0].trim();
            if (treeSha.length() < 7) {
                return null;
            }
            int fileCount = listShadowTreeFiles(shadowDir, indexFile, treeSha).size();
            return new ShadowGitCapture(treeSha, fileCount);
        } catch (IOException | InterruptedException | RuntimeException ignored) {
            if (ignored instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return null;
        }
    }

    private boolean ensureShadowGitInitialized(Path shadowDir) throws IOException, InterruptedException {
        if (!Files.isRegularFile(shadowDir.resolve("HEAD"))) {
            Files.createDirectories(shadowDir);
            GitResult init = runRawGit(Arrays.asList(gitExecutable, "init", "--bare", shadowDir.toString()), null);
            if (!init.ok) {
                return false;
            }
            runShadowGit(shadowDir, shadowDir.resolve("index"), Arrays.asList("config", "core.bare", "false"));
            runShadowGit(shadowDir, shadowDir.resolve("index"), Arrays.asList("config", "core.autocrlf", "false"));
            runShadowGit(shadowDir, shadowDir.resolve("index"), Arrays.asList("config", "core.quotepath", "false"));
        }
        Path infoDir = shadowDir.resolve("info");
        Files.createDirectories(infoDir);
        Path excludeFile = infoDir.resolve("exclude");
        String excludes = ""
                + ".git/\n"
                + ".git\n"
                + "node_modules/\n"
                + "target/\n"
                + "dist/\n"
                + "build/\n"
                + "out/\n"
                + ".next/\n"
                + "runtime/\n"
                + ".gradle/\n"
                + ".venv/\n"
                + "venv/\n"
                + "__pycache__/\n"
                + "harness/\n"
                + ".harness/\n"
                + ".worktrees/\n"
                + ".ai4j/cache/\n"
                + ".ai4j/sessions/\n"
                + "*.jar\n"
                + "*.war\n"
                + "*.exe\n"
                + "*.dll\n"
                + "*.so\n"
                + "*.dylib\n"
                + "*.zip\n"
                + "*.class\n"
                + "*.rlib\n"
                + "*.pdb\n";
        Files.write(excludeFile, excludes.getBytes(StandardCharsets.UTF_8));
        return true;
    }

    private List<String> restoreShadowGitTree(String sessionId, String currentTreeSha, String targetTreeSha) throws IOException {
        Path shadowDir = getShadowGitDir(sessionId);
        Path indexFile = shadowDir.resolve("index");
        Map<String, String> currentFiles = isBlank(currentTreeSha)
                ? Collections.<String, String>emptyMap()
                : listShadowTreeFiles(shadowDir, indexFile, currentTreeSha);
        Map<String, String> targetFiles = listShadowTreeFiles(shadowDir, indexFile, targetTreeSha);

        Set<String> changed = new LinkedHashSet<String>();
        for (Map.Entry<String, String> e : currentFiles.entrySet()) {
            String rel = e.getKey();
            String targetHash = targetFiles.get(rel);
            if (targetHash == null) {
                changed.add(rel);
                deleteWorkspaceRelativeFile(rel);
            } else if (!targetHash.equals(e.getValue())) {
                changed.add(rel);
            }
        }
        for (String rel : targetFiles.keySet()) {
            if (!currentFiles.containsKey(rel)) {
                changed.add(rel);
            }
        }

        try {
            GitResult readTree = runShadowGit(shadowDir, indexFile,
                    Arrays.asList("read-tree", "--reset", "-u", targetTreeSha));
            if (!readTree.ok) {
                throw new IOException("Shadow git read-tree failed: " + readTree.stderr);
            }
            if (!targetFiles.isEmpty()) {
                GitResult checkout = runShadowGit(shadowDir, indexFile,
                        Arrays.asList("checkout-index", "-a", "-f"));
                if (!checkout.ok) {
                    throw new IOException("Shadow git checkout-index failed: " + checkout.stderr);
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while restoring shadow git checkpoint", ex);
        }

        return new ArrayList<String>(changed);
    }

    private Map<String, String> listShadowTreeFiles(Path shadowDir, Path indexFile, String treeSha) {
        Map<String, String> files = new LinkedHashMap<String, String>();
        if (isBlank(treeSha) || EMPTY_TREE_SHA.equals(treeSha)) {
            return files;
        }
        try {
            GitResult res = runShadowGit(shadowDir, indexFile, Arrays.asList("ls-tree", "-r", treeSha));
            if (!res.ok || isBlank(res.stdout)) {
                return files;
            }
            for (String line : res.stdout.replace("\r", "").split("\n")) {
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                String metaPart = line.substring(0, tab).trim();
                String pathPart = line.substring(tab + 1).trim();
                String[] parts = metaPart.split("\\s+");
                String blobSha = parts.length >= 3 ? parts[2] : "";
                if (!pathPart.isEmpty() && !isExcludedRelativePath(pathPart)) {
                    files.put(pathPart, blobSha);
                }
            }
        } catch (IOException | InterruptedException | RuntimeException ignored) {
            if (ignored instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
        return files;
    }

    private GitResult runShadowGit(Path shadowDir, Path indexFile, List<String> args)
            throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<String>();
        cmd.add(gitExecutable);
        cmd.add("--git-dir=" + shadowDir.toString());
        cmd.add("--work-tree=" + workspacePath.toString());
        cmd.addAll(args);
        Map<String, String> env = new HashMap<String, String>();
        env.put("GIT_INDEX_FILE", indexFile.toString());
        return runRawGit(cmd, env);
    }

    private GitResult runRawGit(List<String> cmd, Map<String, String> extraEnv)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workspacePath.toFile());
        if (extraEnv != null) {
            pb.environment().putAll(extraEnv);
        }
        Process process = pb.start();
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        Thread tOut = new Thread(new StreamDrain(process.getInputStream(), outBuf), "ai4j-shadow-git-out");
        Thread tErr = new Thread(new StreamDrain(process.getErrorStream(), errBuf), "ai4j-shadow-git-err");
        tOut.setDaemon(true);
        tErr.setDaemon(true);
        tOut.start();
        tErr.start();

        boolean finished = process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            return new GitResult(false, "", "git timed out");
        }
        tOut.join(2000L);
        tErr.join(2000L);
        String stdout = new String(outBuf.toByteArray(), StandardCharsets.UTF_8);
        String stderr = new String(errBuf.toByteArray(), StandardCharsets.UTF_8);
        return new GitResult(process.exitValue() == 0, stdout, stderr);
    }

    // ---- File-Backup Engine (fallback + persisted pre-edit backups) ----

    private FileBackupCapture captureFileBackupSnapshot(Path backupDir) {
        int fileCount = 0;
        long totalBytes = 0L;
        boolean fullSnapshot = true;
        Map<String, Object> filesMap = new LinkedHashMap<String, Object>();
        Path blobsDir = backupDir.resolve("files");

        try {
            Files.createDirectories(blobsDir);
            List<Path> workspaceFiles = collectNonExcludedWorkspaceFiles();
            if (workspaceFiles.size() > MAX_FULL_BACKUP_FILES) {
                fullSnapshot = false;
                fileCount = workspaceFiles.size();
            } else {
                for (Path file : workspaceFiles) {
                    String rel = workspacePath.relativize(file).toString().replace('\\', '/');
                    long sz = Files.size(file);
                    if (sz > MAX_SINGLE_BACKUP_FILE_BYTES || (totalBytes + sz) > MAX_TOTAL_BACKUP_BYTES) {
                        continue;
                    }
                    byte[] bytes = Files.readAllBytes(file);
                    String hash = sha256Hex(rel).substring(0, 16) + "-" + fileCount + ".bak";
                    Files.write(blobsDir.resolve(hash), bytes);
                    Map<String, Object> rec = new LinkedHashMap<String, Object>();
                    rec.put("blob", hash);
                    rec.put("sha256", sha256BytesHex(bytes));
                    rec.put("size", Long.valueOf(sz));
                    filesMap.put(rel, rec);
                    totalBytes += sz;
                    fileCount++;
                }
            }

            Map<String, Object> manifest = new LinkedHashMap<String, Object>();
            manifest.put("fullSnapshot", Boolean.valueOf(fullSnapshot));
            manifest.put("fileCount", Integer.valueOf(fileCount));
            manifest.put("files", filesMap);
            Files.write(backupDir.resolve("manifest.json"), CliJson.toPrettyJsonBytes(manifest));
        } catch (IOException ignored) {
        }
        return new FileBackupCapture(fileCount, fullSnapshot);
    }

    private List<String> restoreFileBackupRange(List<TurnCheckpoint> checkpoints, int targetIdx) throws IOException {
        Set<String> restored = new LinkedHashSet<String>();
        TurnCheckpoint target = checkpoints.get(targetIdx);
        boolean didFullRestore = false;
        if (!isBlank(target.backupDir)) {
            Path targetDir = Paths.get(target.backupDir);
            Map<String, Object> manifest = readMapQuietly(targetDir.resolve("manifest.json"));
            if (Boolean.TRUE.equals(manifest.get("fullSnapshot"))) {
                restored.addAll(restoreFullFileBackupDir(targetDir));
                didFullRestore = true;
            }
        }
        if (!didFullRestore) {
            // Reverse-apply persisted pre-edit backups from newest checkpoint down to targetIdx
            for (int i = checkpoints.size() - 1; i >= targetIdx; i--) {
                TurnCheckpoint cp = checkpoints.get(i);
                if (isBlank(cp.backupDir)) {
                    continue;
                }
                restored.addAll(applyPreEditManifest(Paths.get(cp.backupDir)));
            }
        }
        return new ArrayList<String>(restored);
    }

    private List<String> restoreFullFileBackupDir(Path backupDir) throws IOException {
        Set<String> restored = new LinkedHashSet<String>();
        Map<String, Object> manifest = readMapQuietly(backupDir.resolve("manifest.json"));
        if (!Boolean.TRUE.equals(manifest.get("fullSnapshot"))) {
            return new ArrayList<String>(restored);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> savedFiles = manifest.get("files") instanceof Map
                ? (Map<String, Object>) manifest.get("files")
                : Collections.<String, Object>emptyMap();

        // 1. Delete non-excluded workspace files not present in snapshot
        List<Path> currentFiles = collectNonExcludedWorkspaceFiles();
        for (Path cur : currentFiles) {
            String rel = workspacePath.relativize(cur).toString().replace('\\', '/');
            if (!savedFiles.containsKey(rel)) {
                deleteWorkspaceRelativeFile(rel);
                restored.add(rel);
            }
        }

        // 2. Restore missing or changed files from snapshot blobs
        Path blobsDir = backupDir.resolve("files");
        for (Map.Entry<String, Object> entry : savedFiles.entrySet()) {
            String rel = entry.getKey();
            if (!(entry.getValue() instanceof Map)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> rec = (Map<String, Object>) entry.getValue();
            String blobName = rec.get("blob") == null ? null : String.valueOf(rec.get("blob"));
            String expectedSha = rec.get("sha256") == null ? null : String.valueOf(rec.get("sha256"));
            if (isBlank(blobName)) {
                continue;
            }
            Path blobPath = blobsDir.resolve(blobName);
            if (!Files.isRegularFile(blobPath)) {
                continue;
            }
            Path targetFile = workspacePath.resolve(rel).toAbsolutePath().normalize();
            if (!targetFile.startsWith(workspacePath)) {
                continue;
            }
            boolean needsWrite = !Files.isRegularFile(targetFile);
            if (!needsWrite && !isBlank(expectedSha)) {
                String currentSha = sha256BytesHex(Files.readAllBytes(targetFile));
                needsWrite = !expectedSha.equals(currentSha);
            }
            if (needsWrite) {
                Path parent = targetFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.write(targetFile, Files.readAllBytes(blobPath));
                restored.add(rel);
            }
        }
        return new ArrayList<String>(restored);
    }

    private List<String> applyPreEditManifest(Path backupDir) throws IOException {
        Set<String> restored = new LinkedHashSet<String>();
        Path manifestFile = backupDir.resolve("pre-edit-manifest.json");
        if (!Files.isRegularFile(manifestFile)) {
            return new ArrayList<String>(restored);
        }
        Map<String, Object> manifest = readMapQuietly(manifestFile);
        if (!(manifest.get("files") instanceof Map)) {
            return new ArrayList<String>(restored);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> entries = (Map<String, Object>) manifest.get("files");
        Path preEditDir = backupDir.resolve("pre-edit");
        for (Map.Entry<String, Object> e : entries.entrySet()) {
            String rel = e.getKey();
            if (!(e.getValue() instanceof Map)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> rec = (Map<String, Object>) e.getValue();
            Path target = workspacePath.resolve(rel).toAbsolutePath().normalize();
            if (!target.startsWith(workspacePath)) {
                continue;
            }
            boolean existed = Boolean.TRUE.equals(rec.get("existed"));
            if (existed) {
                String blobName = rec.get("blob") == null ? null : String.valueOf(rec.get("blob"));
                if (!isBlank(blobName)) {
                    Path blobPath = preEditDir.resolve(blobName);
                    if (Files.isRegularFile(blobPath)) {
                        Path parent = target.getParent();
                        if (parent != null) {
                            Files.createDirectories(parent);
                        }
                        Files.write(target, Files.readAllBytes(blobPath));
                        restored.add(rel);
                    }
                }
            } else {
                if (Files.deleteIfExists(target)) {
                    restored.add(rel);
                }
            }
        }
        return new ArrayList<String>(restored);
    }

    private List<Path> collectNonExcludedWorkspaceFiles() throws IOException {
        final List<Path> files = new ArrayList<Path>();
        if (!Files.isDirectory(workspacePath)) {
            return files;
        }
        Files.walkFileTree(workspacePath, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (dir.equals(workspacePath)) {
                    return FileVisitResult.CONTINUE;
                }
                String rel = workspacePath.relativize(dir).toString().replace('\\', '/');
                if (isExcludedRelativePath(rel)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    String rel = workspacePath.relativize(file).toString().replace('\\', '/');
                    if (!isExcludedRelativePath(rel)) {
                        files.add(file);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return files;
    }

    private void deleteWorkspaceRelativeFile(String rel) {
        try {
            Path target = workspacePath.resolve(rel).toAbsolutePath().normalize();
            if (!target.startsWith(workspacePath) || target.equals(workspacePath)) {
                return;
            }
            Files.deleteIfExists(target);
            // Clean up empty parent directories created after checkpoint
            Path cursor = target.getParent();
            while (cursor != null && cursor.startsWith(workspacePath) && !cursor.equals(workspacePath)) {
                try (java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(cursor)) {
                    if (ds.iterator().hasNext()) {
                        break;
                    }
                }
                Files.deleteIfExists(cursor);
                cursor = cursor.getParent();
            }
        } catch (IOException ignored) {
        }
    }

    static boolean isExcludedRelativePath(String relPath) {
        if (isBlank(relPath)) {
            return true;
        }
        String norm = relPath.replace('\\', '/');
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        int slash = norm.indexOf('/');
        String firstSegment = slash >= 0 ? norm.substring(0, slash) : norm;
        if (EXCLUDED_TOP_DIRS.contains(firstSegment)) {
            return true;
        }
        if (norm.equals(".ai4j/cache") || norm.startsWith(".ai4j/cache/")) {
            return true;
        }
        if (norm.equals(".ai4j/sessions") || norm.startsWith(".ai4j/sessions/")) {
            return true;
        }
        return false;
    }

    // ---- Persistence ----

    private List<TurnCheckpoint> loadCheckpointsLocked(String sessionId) {
        Path file = getCheckpointsDir(sessionId).resolve("checkpoints.json");
        List<TurnCheckpoint> out = new ArrayList<TurnCheckpoint>();
        if (!Files.isRegularFile(file)) {
            return out;
        }
        try {
            ObjectNode root = CliJson.parseObject(Files.readAllBytes(file));
            if (root == null || !root.has("checkpoints") || !root.get("checkpoints").isArray()) {
                return out;
            }
            ArrayNode arr = (ArrayNode) root.get("checkpoints");
            for (JsonNode n : arr) {
                if (n == null || !n.isObject()) {
                    continue;
                }
                ObjectNode obj = (ObjectNode) n;
                TurnCheckpoint cp = new TurnCheckpoint();
                cp.turnId = CliJson.getString(obj, "turnId");
                cp.index = obj.has("index") ? obj.get("index").asInt(out.size()) : out.size();
                cp.userText = CliJson.getString(obj, "userText");
                if (cp.userText == null) cp.userText = "";
                cp.attachments = parseAttachments(obj.get("attachments"));
                cp.memoryMessageCount = obj.has("memoryMessageCount") ? obj.get("memoryMessageCount").asInt(0) : 0;
                cp.trajectorySeq = obj.has("trajectorySeq") ? obj.get("trajectorySeq").asInt(0) : 0;
                cp.treeSha = trimToNull(CliJson.getString(obj, "treeSha"));
                cp.backupDir = trimToNull(CliJson.getString(obj, "backupDir"));
                cp.engine = firstNonBlank(CliJson.getString(obj, "engine"), ENGINE_FILE_BACKUP);
                cp.timestampMs = obj.has("timestampMs") ? obj.get("timestampMs").asLong(0L) : 0L;
                cp.fileCount = obj.has("fileCount") ? obj.get("fileCount").asInt(0) : 0;
                out.add(cp);
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return out;
    }

    private void saveCheckpointsLocked(String sessionId, List<TurnCheckpoint> checkpoints) {
        try {
            Path dir = getCheckpointsDir(sessionId);
            Files.createDirectories(dir);
            List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>(checkpoints.size());
            for (int i = 0; i < checkpoints.size(); i++) {
                TurnCheckpoint cp = checkpoints.get(i);
                cp.index = i;
                rows.add(cp.toMap());
            }
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("sessionId", sessionId);
            root.put("checkpoints", rows);
            Files.write(dir.resolve("checkpoints.json"), CliJson.toPrettyJsonBytes(root));
        } catch (IOException ignored) {
        }
    }

    private static List<Map<String, Object>> parseAttachments(JsonNode node) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode item : node) {
            if (item != null && item.isObject()) {
                Map<String, Object> m = CliJson.toPlainMap(item);
                if (m != null) {
                    out.add(m);
                }
            }
        }
        return out;
    }

    private static Map<String, Object> readMapQuietly(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return new LinkedHashMap<String, Object>();
        }
        try {
            ObjectNode obj = CliJson.parseObject(Files.readAllBytes(file));
            Map<String, Object> parsed = obj == null ? null : CliJson.toPlainMap(obj);
            return parsed == null ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(parsed);
        } catch (Exception ignored) {
            return new LinkedHashMap<String, Object>();
        }
    }

    private static String normalizeRewindMode(String raw) {
        if (isBlank(raw)) {
            return MODE_BOTH;
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (MODE_CONVERSATION_ONLY.equals(lower) || "conversation".equals(lower)) {
            return MODE_CONVERSATION_ONLY;
        }
        if (MODE_CODE_ONLY.equals(lower) || "code".equals(lower)) {
            return MODE_CODE_ONLY;
        }
        return MODE_BOTH;
    }

    private static List<Map<String, Object>> copyAttachments(List<Map<String, Object>> src) {
        if (src == null || src.isEmpty()) {
            return new ArrayList<Map<String, Object>>();
        }
        List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>(src.size());
        for (Map<String, Object> m : src) {
            if (m != null) {
                copy.add(new LinkedHashMap<String, Object>(m));
            }
        }
        return copy;
    }

    private static List<TurnCheckpoint> copyCheckpoints(List<TurnCheckpoint> src) {
        List<TurnCheckpoint> out = new ArrayList<TurnCheckpoint>(src.size());
        for (TurnCheckpoint cp : src) {
            out.add(cp.copy());
        }
        return out;
    }

    private static String sanitizeSegment(String raw) {
        if (isBlank(raw)) {
            return "default";
        }
        String cleaned = raw.trim().replaceAll("[^a-zA-Z0-9._-]+", "_");
        return cleaned.isEmpty() ? "default" : cleaned;
    }

    private static String sha256Hex(String input) {
        return sha256BytesHex((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256BytesHex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data == null ? new byte[0] : data);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                int v = b & 0xFF;
                if (v < 16) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(v));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String a, String b) {
        return !isBlank(a) ? a.trim() : (b == null ? null : b.trim());
    }

    // ---- Value Objects ----

    static final class TurnCheckpoint {
        String turnId;
        int index;
        String userText;
        List<Map<String, Object>> attachments = new ArrayList<Map<String, Object>>();
        int memoryMessageCount;
        int trajectorySeq;
        String treeSha;
        String backupDir;
        String engine;
        long timestampMs;
        int fileCount;

        TurnCheckpoint copy() {
            TurnCheckpoint c = new TurnCheckpoint();
            c.turnId = this.turnId;
            c.index = this.index;
            c.userText = this.userText;
            c.attachments = copyAttachments(this.attachments);
            c.memoryMessageCount = this.memoryMessageCount;
            c.trajectorySeq = this.trajectorySeq;
            c.treeSha = this.treeSha;
            c.backupDir = this.backupDir;
            c.engine = this.engine;
            c.timestampMs = this.timestampMs;
            c.fileCount = this.fileCount;
            return c;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("turnId", turnId);
            m.put("index", Integer.valueOf(index));
            m.put("userText", userText == null ? "" : userText);
            m.put("attachments", copyAttachments(attachments));
            m.put("memoryMessageCount", Integer.valueOf(memoryMessageCount));
            m.put("trajectorySeq", Integer.valueOf(trajectorySeq));
            m.put("treeSha", treeSha);
            m.put("backupDir", backupDir);
            m.put("engine", engine);
            m.put("timestampMs", Long.valueOf(timestampMs));
            m.put("fileCount", Integer.valueOf(fileCount));
            return m;
        }
    }

    private static final class RedoSnapshot {
        String mode;
        String targetTurnId;
        long timestampMs;
        String engine;
        String treeSha;
        String backupDir;
        CodingSessionState sessionState;
        List<Map<String, Object>> trajectoryEntries;
        List<TurnCheckpoint> checkpointsSnapshot;
    }

    private static final class ShadowGitCapture {
        final String treeSha;
        final int fileCount;

        ShadowGitCapture(String treeSha, int fileCount) {
            this.treeSha = treeSha;
            this.fileCount = fileCount;
        }
    }

    private static final class FileBackupCapture {
        final int fileCount;
        final boolean fullSnapshot;

        FileBackupCapture(int fileCount, boolean fullSnapshot) {
            this.fileCount = fileCount;
            this.fullSnapshot = fullSnapshot;
        }
    }

    private static final class GitResult {
        final boolean ok;
        final String stdout;
        final String stderr;

        GitResult(boolean ok, String stdout, String stderr) {
            this.ok = ok;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    private static final class StreamDrain implements Runnable {
        private final InputStream in;
        private final ByteArrayOutputStream out;

        StreamDrain(InputStream in, ByteArrayOutputStream out) {
            this.in = in;
            this.out = out;
        }

        @Override
        public void run() {
            byte[] buf = new byte[4096];
            try {
                int r;
                while ((r = in.read(buf)) != -1) {
                    out.write(buf, 0, r);
                }
            } catch (IOException ignored) {
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }
}
