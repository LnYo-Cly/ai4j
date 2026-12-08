package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Managed-region task package document materializer and non-destructive reader (DEF-RT-10).
 *
 * <p>Protects human- and agent-authored prose inside {@code task_plan.md}, {@code facts.md},
 * {@code review.md}, and {@code closeout.md} by confining machine-generated projections strictly
 * between {@link #MANAGED_START} and {@link #MANAGED_END} markers. Legacy or hand-authored files
 * without markers are preserved verbatim above the managed block rather than overwritten.</p>
 */
final class TaskPackageDocManager {

    static final String MANAGED_START = "<!-- ai4j:managed:start -->";
    static final String MANAGED_END = "<!-- ai4j:managed:end -->";

    private static final Logger LOG = Logger.getLogger(TaskPackageDocManager.class.getName());
    private static final DateTimeFormatter PROGRESS_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_BYTES_PER_FILE = 262144;

    private TaskPackageDocManager() {
    }

    /**
     * Merges machine-generated Markdown into an existing document without clobbering any prose
     * authored outside the managed markers.
     */
    static String mergeManagedDocument(String existingContent, String managedBody) {
        String normalizedBody = managedBody == null ? "" : managedBody.trim();
        String managedBlock = MANAGED_START + "\n" + normalizedBody + "\n" + MANAGED_END;
        if (existingContent == null || existingContent.trim().isEmpty()) {
            return managedBlock + "\n";
        }
        int startIdx = existingContent.indexOf(MANAGED_START);
        int endIdx = startIdx >= 0 ? existingContent.indexOf(MANAGED_END, startIdx + MANAGED_START.length()) : -1;
        if (startIdx >= 0 && endIdx > startIdx) {
            String prefix = existingContent.substring(0, startIdx);
            String suffix = existingContent.substring(endIdx + MANAGED_END.length());
            String merged = prefix + managedBlock + suffix;
            return merged.endsWith("\n") ? merged : (merged + "\n");
        }
        // Existing file has hand-authored content without managed markers: preserve it verbatim!
        String trimmedExisting = existingContent.replaceAll("\\s+$", "");
        return trimmedExisting + "\n\n" + managedBlock + "\n";
    }

    static void materializeTaskPackage(Path storeDir,
                                       HarnessCommandGateway gateway,
                                       String scopeKey,
                                       Path taskDir,
                                       String taskId,
                                       String progressEntry) {
        if (taskId == null || taskId.trim().isEmpty() || gateway == null) {
            return;
        }
        TaskRecord task = gateway.getTaskInScope(taskId, scopeKey);
        if (task == null) {
            return;
        }
        if (taskDir == null || !taskDir.startsWith(storeDir)) {
            return;
        }
        try {
            Files.createDirectories(taskDir);
            Files.createDirectories(taskDir.resolve("artifacts"));

            // 1. task_plan.md (managed region)
            StringBuilder planMd = new StringBuilder();
            planMd.append("# ").append(task.getTitle() == null ? task.getTaskId() : task.getTitle()).append("\n\n");
            planMd.append("- **Task ID**: `").append(task.getTaskId()).append("`\n");
            planMd.append("- **Status**: `").append(task.getStatus() == null ? "PLANNED" : task.getStatus().name()).append("`\n");
            if (task.getVerticalKind() != null) {
                planMd.append("- **Domain**: `").append(task.getVerticalKind()).append("`\n");
            }
            if (task.getWorkId() != null) {
                planMd.append("- **Workstream**: `").append(task.getWorkId()).append("`\n");
            }
            planMd.append("\n");
            if (task.getGoal() != null && !task.getGoal().trim().isEmpty()) {
                planMd.append("## Goal\n\n").append(task.getGoal().trim()).append("\n\n");
            }
            if (task.getPlan() != null && !task.getPlan().trim().isEmpty()) {
                planMd.append("## Plan\n\n").append(task.getPlan().trim()).append("\n");
            }
            writeManagedFile(taskDir.resolve("task_plan.md"), planMd.toString());

            // 2. progress.md (strictly append-only log)
            Path progressFile = taskDir.resolve("progress.md");
            if (progressEntry != null && !progressEntry.trim().isEmpty()) {
                String ts = Instant.now().atZone(ZoneId.systemDefault()).format(PROGRESS_TS);
                String header = Files.isRegularFile(progressFile) ? "" : ("# Progress Log\n\n");
                String line = header + "- **" + ts + "** — " + progressEntry.trim() + "\n";
                Files.write(progressFile, line.getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } else if (!Files.isRegularFile(progressFile)) {
                String ts = Instant.ofEpochMilli(Math.max(1L, task.getCreatedAtEpochMs()))
                        .atZone(ZoneId.systemDefault()).format(PROGRESS_TS);
                String initial = "# Progress Log\n\n- **" + ts + "** — Task initialized (`"
                        + (task.getStatus() == null ? "PLANNED" : task.getStatus().name()) + "`).\n";
                WorktreeBindingStore.writeAtomic(progressFile, initial);
            }

            // 3. facts.md (managed region)
            List<FactRecord> facts = gateway.listFactsInScope(scopeKey);
            StringBuilder factsMd = new StringBuilder();
            for (FactRecord f : facts) {
                if (task.getTaskId().equals(f.getTaskId())) {
                    factsMd.append("- ").append(f.getStatement());
                    if (f.getSource() != null && !f.getSource().trim().isEmpty()) {
                        factsMd.append(" *(source: `").append(f.getSource().trim()).append("`)*");
                    }
                    factsMd.append("\n");
                }
            }
            if (factsMd.length() > 0) {
                writeManagedFile(taskDir.resolve("facts.md"), "# Verified Facts\n\n" + factsMd.toString());
            }

            // 4. review.md & closeout.md (managed regions) when submission exists
            HarnessState state = gateway.getState();
            String subId = task.getSubmissionId();
            SubmissionRecord sub = subId == null ? null : state.getSubmissions().get(subId);
            if (sub != null) {
                List<ExecutionReviewRecord> reviews = gateway.listExecutionReviews(subId);
                List<ContentPinnedConsentRecord> consents = gateway.listConsents(subId);
                if (!reviews.isEmpty() || !consents.isEmpty()) {
                    StringBuilder revMd = new StringBuilder("# Review & Sign-off\n\n");
                    for (ExecutionReviewRecord r : reviews) {
                        revMd.append("## Verdict: `").append(r.getVerdict()).append("`\n\n");
                        if (r.getFindingsSummary() != null) {
                            revMd.append(r.getFindingsSummary()).append("\n\n");
                        }
                        if (r.getRationale() != null && !r.getRationale().equals(r.getFindingsSummary())) {
                            revMd.append("- Rationale: ").append(r.getRationale()).append("\n");
                        }
                        if (r.getFindings() != null && !r.getFindings().isEmpty()) {
                            for (ReviewFinding f : r.getFindings()) {
                                revMd.append("- [").append(f.getSeverity()).append("] ").append(f.getSummary()).append("\n");
                            }
                        }
                        revMd.append("\n");
                    }
                    for (ContentPinnedConsentRecord c : consents) {
                        revMd.append("## Owner Consent: `").append(c.isApproved() ? "APPROVED" : "REJECTED").append("`\n\n");
                        if (c.getRationale() != null) {
                            revMd.append(c.getRationale()).append("\n\n");
                        }
                        if (c.getSubmissionDigest() != null) {
                            revMd.append("- Pinned Digest: `").append(c.getSubmissionDigest()).append("`\n");
                        }
                    }
                    writeManagedFile(taskDir.resolve("review.md"), revMd.toString());
                }

                StringBuilder closeoutMd = new StringBuilder("# Closeout Summary\n\n");
                closeoutMd.append("- **Status**: `").append(task.getStatus()).append("`\n");
                closeoutMd.append("- **Submission**: `").append(sub.getSubmissionId()).append("`\n");
                if (sub.getSubmissionDigest() != null) {
                    closeoutMd.append("- **Digest**: `").append(sub.getSubmissionDigest()).append("`\n");
                }
                closeoutMd.append("\n## Completion Claim\n\n")
                        .append(sub.getCompletionClaim() == null ? "-" : sub.getCompletionClaim()).append("\n\n");
                if (sub.getVerificationNotes() != null && !sub.getVerificationNotes().trim().isEmpty()) {
                    closeoutMd.append("## Verification Notes\n\n").append(sub.getVerificationNotes().trim()).append("\n\n");
                }
                if (sub.getDeliverables() != null && !sub.getDeliverables().isEmpty()) {
                    closeoutMd.append("## Deliverables\n\n");
                    for (String d : sub.getDeliverables()) {
                        closeoutMd.append("- `").append(d).append("`\n");
                    }
                    closeoutMd.append("\n");
                }
                if (sub.getKnownGaps() != null && !sub.getKnownGaps().isEmpty()) {
                    closeoutMd.append("## Known Gaps\n\n");
                    for (String g : sub.getKnownGaps()) {
                        closeoutMd.append("- ").append(g).append("\n");
                    }
                    closeoutMd.append("\n");
                }
                writeManagedFile(taskDir.resolve("closeout.md"), closeoutMd.toString());
            }
        } catch (IOException ex) {
            LOG.log(Level.WARNING, "Failed to materialize task package for " + taskId + ": " + ex.getMessage(), ex);
            throw new IllegalStateException("Failed to materialize task package for " + taskId + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * Reads task package documents without mutating existing files on disk. Only bootstraps
     * missing initial package documents when {@code task_plan.md} has never been materialized.
     */
    static Map<String, Object> readTaskDocs(Path storeDir,
                                            Path workspacePath,
                                            HarnessCommandGateway gateway,
                                            String scopeKey,
                                            Path taskDir,
                                            String taskId) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("taskId", taskId);
        List<Map<String, Object>> docs = new ArrayList<Map<String, Object>>();
        out.put("docs", docs);
        if (taskId == null || taskId.trim().isEmpty() || gateway == null) {
            return out;
        }
        TaskRecord task = gateway.getTaskInScope(taskId, scopeKey);
        if (task == null || taskDir == null) {
            return out;
        }
        // Strictly non-destructive read: only bootstrap when task_plan.md does not yet exist.
        if (!Files.isDirectory(taskDir) || !Files.isRegularFile(taskDir.resolve("task_plan.md"))) {
            materializeTaskPackage(storeDir, gateway, scopeKey, taskDir, task.getTaskId(), null);
        }
        if (!Files.isDirectory(taskDir)) {
            return out;
        }
        out.put("packageDir", workspacePath.relativize(taskDir).toString().replace('\\', '/'));

        final List<Path> discovered = new ArrayList<Path>();
        try {
            Files.walkFileTree(taskDir, EnumSet.noneOf(FileVisitOption.class), 6, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(taskDir)) {
                        Path dn = dir.getFileName();
                        if (dn != null && dn.toString().startsWith(".")) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (discovered.size() >= 100) {
                        return FileVisitResult.TERMINATE;
                    }
                    Path fn = file.getFileName();
                    if (fn == null || fn.toString().startsWith(".")) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (HarnessControlPlaneStoreSupport.isSupportedDocFile(fn.toString())) {
                        discovered.add(file.toAbsolutePath().normalize());
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            LOG.log(Level.WARNING, "Failed to scan task docs for " + taskId + ": " + ex.getMessage(), ex);
            out.put("readError", ex.getMessage());
        }

        Collections.sort(discovered, new Comparator<Path>() {
            @Override
            public int compare(Path a, Path b) {
                String relA = taskDir.relativize(a).toString().replace('\\', '/');
                String relB = taskDir.relativize(b).toString().replace('\\', '/');
                int rankA = HarnessControlPlaneStoreSupport.docSortRank(relA);
                int rankB = HarnessControlPlaneStoreSupport.docSortRank(relB);
                if (rankA != rankB) {
                    return Integer.compare(rankA, rankB);
                }
                return relA.compareToIgnoreCase(relB);
            }
        });

        for (Path docFile : discovered) {
            if (!docFile.startsWith(taskDir) || !Files.isRegularFile(docFile)) {
                continue;
            }
            try {
                long totalSize = Files.size(docFile);
                byte[] bytes = HarnessControlPlaneStoreSupport.readPrefixBytes(docFile, MAX_BYTES_PER_FILE);
                boolean truncated = totalSize > MAX_BYTES_PER_FILE || bytes.length > MAX_BYTES_PER_FILE;
                String content = new String(bytes, 0, Math.min(bytes.length, MAX_BYTES_PER_FILE), StandardCharsets.UTF_8);
                String relInPkg = taskDir.relativize(docFile).toString().replace('\\', '/');
                int slashIdx = relInPkg.lastIndexOf('/');
                String dirPart = slashIdx >= 0 ? relInPkg.substring(0, slashIdx) : "";
                String baseName = slashIdx >= 0 ? relInPkg.substring(slashIdx + 1) : relInPkg;
                Map<String, Object> d = new LinkedHashMap<String, Object>();
                d.put("name", baseName);
                d.put("relativePath", relInPkg);
                d.put("dir", dirPart);
                d.put("kind", HarnessControlPlaneStoreSupport.detectDocKind(baseName));
                d.put("path", workspacePath.relativize(docFile).toString().replace('\\', '/'));
                d.put("content", content);
                d.put("truncated", Boolean.valueOf(truncated));
                d.put("sizeBytes", Long.valueOf(totalSize));
                docs.add(d);
            } catch (IOException ex) {
                LOG.log(Level.WARNING, "Failed to read task doc " + docFile + ": " + ex.getMessage(), ex);
            }
        }
        return out;
    }

    private static void writeManagedFile(Path file, String managedBody) throws IOException {
        String existing = null;
        if (Files.isRegularFile(file)) {
            existing = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        }
        String merged = mergeManagedDocument(existing, managedBody);
        WorktreeBindingStore.writeAtomic(file, merged);
    }
}
