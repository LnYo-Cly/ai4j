package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.TaskRecord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Real executable replacements for the previously hollow {@code MIGRATE_PLANNED} state:
 *
 * <ol>
 *   <li>{@link #importIdempotent} imports the local {@code .ai4j/harness} file ledger
 *       (Tasks / Facts / Decisions) into a target gateway preserving original ids so a
 *       second run yields {@code migratedCount = 0} and {@code skippedCount = N}.</li>
 *   <li>{@link #archiveReadOnly} snapshots the local ledger into
 *       {@code .ai4j/harness-archive-<timestamp>} with a {@code READONLY_ARCHIVE.json}
 *       manifest and never deletes user files, while activating the remote-center binding.</li>
 * </ol>
 */
public final class LocalLedgerMigrationService {

    public static final String STATUS_MIGRATED = "MIGRATED";
    public static final String STATUS_ARCHIVED_READONLY = "ARCHIVED_READONLY";
    public static final String RECEIPT_RELATIVE_PATH = ".ai4j/harness-migration-receipt.json";
    public static final String ARCHIVE_MANIFEST_FILENAME = "READONLY_ARCHIVE.json";
    public static final String LOCAL_LEDGER_RELATIVE_DIR = ".ai4j/harness";

    public static final class MigrationResult {
        public final String status;
        public final int migratedTasks;
        public final int migratedFacts;
        public final int migratedDecisions;
        public final int skippedCount;
        public final boolean sourcePreserved;
        public final String sourcePath;
        public final String receiptPath;
        public final String archivePath;
        public final int archivedFileCount;

        MigrationResult(String status, int migratedTasks, int migratedFacts, int migratedDecisions,
                        int skippedCount, boolean sourcePreserved, String sourcePath,
                        String receiptPath, String archivePath, int archivedFileCount) {
            this.status = status;
            this.migratedTasks = migratedTasks;
            this.migratedFacts = migratedFacts;
            this.migratedDecisions = migratedDecisions;
            this.skippedCount = skippedCount;
            this.sourcePreserved = sourcePreserved;
            this.sourcePath = sourcePath;
            this.receiptPath = receiptPath;
            this.archivePath = archivePath;
            this.archivedFileCount = archivedFileCount;
        }

        public int migratedCount() {
            return migratedTasks + migratedFacts + migratedDecisions;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("status", status);
            m.put("migratedTasks", Integer.valueOf(migratedTasks));
            m.put("migratedFacts", Integer.valueOf(migratedFacts));
            m.put("migratedDecisions", Integer.valueOf(migratedDecisions));
            m.put("migratedCount", Integer.valueOf(migratedCount()));
            m.put("skippedCount", Integer.valueOf(skippedCount));
            m.put("sourcePreserved", Boolean.valueOf(sourcePreserved));
            if (sourcePath != null) m.put("sourcePath", sourcePath);
            if (receiptPath != null) m.put("receiptPath", receiptPath);
            if (archivePath != null) m.put("archivePath", archivePath);
            if (archivePath != null) m.put("archivedFileCount", Integer.valueOf(archivedFileCount));
            return m;
        }
    }

    /**
     * Imports local {@code .ai4j/harness} Tasks / Facts / Decisions into {@code targetGateway}
     * under {@code targetScopeKey}, preserving original record ids. Already-present ids are
     * skipped so re-running is idempotent.
     */
    public MigrationResult importIdempotent(Path workspacePath,
                                            HarnessCommandGateway targetGateway,
                                            String targetScopeKey,
                                            HarnessActor actor) {
        if (workspacePath == null) {
            throw new IllegalArgumentException("workspacePath is required");
        }
        if (targetGateway == null) {
            throw new IllegalArgumentException("targetGateway is required");
        }
        Path workspace = workspacePath.toAbsolutePath().normalize();
        Path sourceDir = workspace.resolve(LOCAL_LEDGER_RELATIVE_DIR);
        HarnessActor effectiveActor = actor == null
                ? HarnessActor.owner("local-ledger-migration") : actor;
        String scopeKey = targetScopeKey == null || targetScopeKey.trim().isEmpty()
                ? null : targetScopeKey.trim();

        int migratedTasks = 0;
        int migratedFacts = 0;
        int migratedDecisions = 0;
        int skipped = 0;
        boolean sourceExists = LocalSqliteStoreBootstrap.hasLegacyFileLedger(sourceDir);

        if (sourceExists) {
            FileHarnessStore sourceStore = new FileHarnessStore(FileHarnessConfig.builder()
                    .directory(sourceDir)
                    .harnessId("default")
                    .build());
            HarnessState state = sourceStore.load();
            Set<String> existingTaskIds = new LinkedHashSet<String>();
            for (TaskRecord task : targetGateway.listTasks()) {
                if (task != null && task.getTaskId() != null) existingTaskIds.add(task.getTaskId());
            }
            Set<String> existingFactIds = new LinkedHashSet<String>();
            for (FactRecord fact : targetGateway.listFactsInScope(null)) {
                if (fact != null && fact.getFactId() != null) existingFactIds.add(fact.getFactId());
            }
            Set<String> existingDecisionIds = new LinkedHashSet<String>();
            for (DecisionRecord decision : targetGateway.listDecisionsInScope(null)) {
                if (decision != null && decision.getDecisionId() != null) existingDecisionIds.add(decision.getDecisionId());
            }

            if (state.getTasks() != null) {
                for (TaskRecord task : state.getTasks().values()) {
                    if (task == null || task.getTaskId() == null) continue;
                    if (existingTaskIds.contains(task.getTaskId())) { skipped++; continue; }
                    targetGateway.createTask(toTaskSpec(task, scopeKey, null), effectiveActor);
                    existingTaskIds.add(task.getTaskId());
                    migratedTasks++;
                }
            }
            if (state.getFacts() != null) {
                for (FactRecord fact : state.getFacts().values()) {
                    if (fact == null || fact.getFactId() == null) continue;
                    if (existingFactIds.contains(fact.getFactId())) { skipped++; continue; }
                    String factTaskId = existingTaskIds.contains(fact.getTaskId()) ? fact.getTaskId() : null;
                    targetGateway.recordFact(toFactSpec(fact, scopeKey, factTaskId), effectiveActor);
                    existingFactIds.add(fact.getFactId());
                    migratedFacts++;
                }
            }
            if (state.getDecisions() != null) {
                for (DecisionRecord decision : state.getDecisions().values()) {
                    if (decision == null || decision.getDecisionId() == null) continue;
                    if (existingDecisionIds.contains(decision.getDecisionId())) { skipped++; continue; }
                    String decisionTaskId = existingTaskIds.contains(decision.getTaskId()) ? decision.getTaskId() : null;
                    targetGateway.proposeDecision(toDecisionSpec(decision, scopeKey, decisionTaskId), effectiveActor);
                    if (decision.getStatus() != null && decision.getStatus() != DecisionStatus.PROPOSED) {
                        try {
                            targetGateway.resolveDecision(decision.getDecisionId(), decision.getStatus(),
                                    decision.getRationale(), effectiveActor);
                        } catch (RuntimeException ignored) {
                            // Record is already imported as PROPOSED; resolution replay is best-effort.
                        }
                    }
                    existingDecisionIds.add(decision.getDecisionId());
                    migratedDecisions++;
                }
            }
        }

        MigrationResult result = new MigrationResult(STATUS_MIGRATED, migratedTasks, migratedFacts,
                migratedDecisions, skipped, true, sourceDir.toString(), null, null, 0);
        String receiptPath = writeReceipt(workspace, result, scopeKey, sourceExists);
        return new MigrationResult(STATUS_MIGRATED, migratedTasks, migratedFacts, migratedDecisions,
                skipped, true, sourceDir.toString(), receiptPath, null, 0);
    }

    /**
     * Archives {@code .ai4j/harness} into {@code .ai4j/harness-archive-<timestamp>} with a
     * {@code READONLY_ARCHIVE.json} manifest, sets the binding to {@code ARCHIVED_READONLY}
     * and activates the remote-center policy binding. Never deletes user files.
     */
    public MigrationResult archiveReadOnly(Path workspacePath,
                                           CenterBindingRegistryStore store,
                                           String scopeKey) {
        if (workspacePath == null) {
            throw new IllegalArgumentException("workspacePath is required");
        }
        Path workspace = workspacePath.toAbsolutePath().normalize();
        Path sourceDir = workspace.resolve(LOCAL_LEDGER_RELATIVE_DIR);
        if (!Files.isDirectory(sourceDir)) {
            throw new IllegalArgumentException("local harness ledger directory not found: " + sourceDir);
        }
        Path archiveDir = resolveArchiveDir(workspace);
        boolean moved = false;
        try {
            Files.move(sourceDir, archiveDir, StandardCopyOption.ATOMIC_MOVE);
            moved = true;
        } catch (IOException atomicFailure) {
            try {
                Files.move(sourceDir, archiveDir);
                moved = true;
            } catch (IOException moveFailure) {
                try {
                    copyRecursively(sourceDir, archiveDir);
                } catch (IOException copyFailure) {
                    throw new IllegalStateException("failed to archive local harness ledger: "
                            + copyFailure.getMessage(), copyFailure);
                }
            }
        }
        int fileCount = countFiles(archiveDir);
        Map<String, Object> manifest = new LinkedHashMap<String, Object>();
        manifest.put("manifestVersion", Integer.valueOf(1));
        manifest.put("readOnly", Boolean.TRUE);
        manifest.put("status", STATUS_ARCHIVED_READONLY);
        manifest.put("originalPath", sourceDir.toString());
        manifest.put("archivePath", archiveDir.toString());
        manifest.put("sourceMoved", Boolean.valueOf(moved));
        manifest.put("fileCount", Integer.valueOf(fileCount));
        if (scopeKey != null) manifest.put("scopeKey", scopeKey);
        manifest.put("archivedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        manifest.put("note", "Read-only archive of the local .ai4j/harness ledger. No user files are deleted.");
        try {
            Files.write(archiveDir.resolve(ARCHIVE_MANIFEST_FILENAME),
                    CliJson.toPrettyJson(manifest).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IllegalStateException("failed to write " + ARCHIVE_MANIFEST_FILENAME + ": " + ex.getMessage(), ex);
        }
        if (store != null && scopeKey != null && !scopeKey.trim().isEmpty()) {
            store.updateMigrationStatus(scopeKey, STATUS_ARCHIVED_READONLY);
            applyBindingPolicy(workspace, store, scopeKey);
        }
        return new MigrationResult(STATUS_ARCHIVED_READONLY, 0, 0, 0, 0, true,
                sourceDir.toString(), null, archiveDir.toString(), fileCount);
    }

    /** Activates the workspace's remote-center isolation policy from the stored binding. */
    public static void applyBindingPolicy(Path workspacePath,
                                          CenterBindingRegistryStore store,
                                          String scopeKey) {
        if (store == null || scopeKey == null || scopeKey.trim().isEmpty()) return;
        CenterBindingRegistryStore.CenterBindingRecord record = store.findByScopeKey(scopeKey.trim());
        if (record == null) return;
        Path ws = workspacePath;
        if (record.getWorkspacePath() != null && !record.getWorkspacePath().trim().isEmpty()) {
            ws = Paths.get(record.getWorkspacePath());
        }
        if (ws == null) return;
        Path normalized = ws.toAbsolutePath().normalize();
        if (!Files.isDirectory(normalized)) return;
        new ProjectIsolationPolicyStore(normalized).setRemoteCenterBinding(
                new ProjectIsolationPolicyStore.RemoteCenterBindingRef(
                        record.getCenterId(), record.getTenantId(), record.getProjectId(),
                        record.getCenterUrl(), record.getAuthority()));
    }

    private String writeReceipt(Path workspace, MigrationResult result, String scopeKey, boolean sourceExists) {
        Path receipt = workspace.resolve(RECEIPT_RELATIVE_PATH);
        Map<String, Object> doc = new LinkedHashMap<String, Object>();
        doc.put("receiptVersion", Integer.valueOf(1));
        doc.put("mode", "IMPORT_IDEMPOTENT");
        doc.put("status", result.status);
        doc.put("readOnlyBackup", Boolean.TRUE);
        doc.put("sourceExists", Boolean.valueOf(sourceExists));
        doc.put("sourcePath", result.sourcePath);
        if (scopeKey != null) doc.put("targetScopeKey", scopeKey);
        doc.put("migratedTasks", Integer.valueOf(result.migratedTasks));
        doc.put("migratedFacts", Integer.valueOf(result.migratedFacts));
        doc.put("migratedDecisions", Integer.valueOf(result.migratedDecisions));
        doc.put("skippedCount", Integer.valueOf(result.skippedCount));
        doc.put("createdAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        try {
            Path parent = receipt.getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.write(receipt, CliJson.toPrettyJson(doc).getBytes(StandardCharsets.UTF_8));
            return receipt.toString();
        } catch (IOException ex) {
            throw new IllegalStateException("failed to write migration receipt: " + ex.getMessage(), ex);
        }
    }

    private static Path resolveArchiveDir(Path workspace) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date());
        Path base = workspace.resolve(".ai4j").resolve("harness-archive-" + stamp);
        Path candidate = base;
        int suffix = 1;
        while (Files.exists(candidate)) {
            candidate = workspace.resolve(".ai4j").resolve("harness-archive-" + stamp + "-" + suffix);
            suffix++;
        }
        return candidate;
    }

    private static void copyRecursively(Path source, Path target) throws IOException {
        Files.createDirectories(target);
        List<Path> entries = new ArrayList<Path>();
        java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(source);
        try {
            for (Path entry : stream) entries.add(entry);
        } finally {
            stream.close();
        }
        for (Path entry : entries) {
            Path dest = target.resolve(entry.getFileName().toString());
            if (Files.isDirectory(entry)) {
                copyRecursively(entry, dest);
            } else {
                Files.copy(entry, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static int countFiles(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return 0;
        final int[] count = new int[]{0};
        try {
            Files.walkFileTree(dir, new java.nio.file.SimpleFileVisitor<Path>() {
                @Override
                public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) {
                    count[0]++;
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
        return count[0];
    }

    private static HarnessTaskSpec toTaskSpec(TaskRecord task, String scopeKey, String parentTaskId) {
        String title = task.getTitle() == null || task.getTitle().trim().isEmpty()
                ? task.getTaskId() : task.getTitle();
        return HarnessTaskSpec.builder()
                .taskId(task.getTaskId())
                .scopeKey(scopeKey)
                .title(title)
                .goal(task.getGoal())
                .plan(task.getPlan())
                .parentTaskId(parentTaskId)
                .workId(task.getWorkId())                .verticalKind(task.getVerticalKind())
                .targetNodeId(task.getTargetNodeId())
                .requiredTags(task.getRequiredTags() == null ? new ArrayList<String>()
                        : new ArrayList<String>(task.getRequiredTags()))
                .assignedAgentId(task.getAssignedAgentId())
                .priority(task.getPriority())
                .tags(task.getTags() == null ? new ArrayList<String>() : new ArrayList<String>(task.getTags()))
                .metadata(task.getMetadata() == null ? new LinkedHashMap<String, Object>()
                        : new LinkedHashMap<String, Object>(task.getMetadata()))
                .build();
    }

    private static HarnessFactSpec toFactSpec(FactRecord fact, String scopeKey, String taskId) {
        String statement = fact.getStatement() == null || fact.getStatement().trim().isEmpty()
                ? ("Migrated fact " + fact.getFactId()) : fact.getStatement();
        return HarnessFactSpec.builder()
                .factId(fact.getFactId())
                .scopeKey(scopeKey)
                .taskId(taskId)
                .statement(statement)
                .source(fact.getSource())
                .confidence(fact.getConfidence())
                .factTypeId(fact.getFactTypeId())
                .factTypeVersion(fact.getFactTypeVersion())
                .typedPayloadJson(fact.getTypedPayloadJson())
                .observedCommit(fact.getObservedCommit())
                .evidenceIds(fact.getEvidenceIds() == null ? new ArrayList<String>()
                        : new ArrayList<String>(fact.getEvidenceIds()))
                .metadata(fact.getMetadata() == null ? new LinkedHashMap<String, Object>()
                        : new LinkedHashMap<String, Object>(fact.getMetadata()))
                .build();
    }

    private static HarnessDecisionSpec toDecisionSpec(DecisionRecord decision, String scopeKey, String taskId) {
        String question = decision.getQuestion() == null || decision.getQuestion().trim().isEmpty()
                ? ("Migrated decision " + decision.getDecisionId()) : decision.getQuestion();
        return HarnessDecisionSpec.builder()
                .decisionId(decision.getDecisionId())
                .scopeKey(scopeKey)
                .taskId(taskId)
                .question(question)
                .chosenOption(decision.getChosenOption())
                .rejected(decision.getRejected() == null ? new ArrayList<String>()
                        : new ArrayList<String>(decision.getRejected()))
                .claims(decision.getClaims() == null ? new ArrayList<io.github.lnyocly.ai4j.harness.DecisionClaim>()
                        : new ArrayList<io.github.lnyocly.ai4j.harness.DecisionClaim>(decision.getClaims()))
                .rationale(decision.getRationale())
                .factIds(decision.getFactIds() == null ? new ArrayList<String>()
                        : new ArrayList<String>(decision.getFactIds()))
                .evidenceIds(decision.getEvidenceIds() == null ? new ArrayList<String>()
                        : new ArrayList<String>(decision.getEvidenceIds()))
                .build();
    }
}
