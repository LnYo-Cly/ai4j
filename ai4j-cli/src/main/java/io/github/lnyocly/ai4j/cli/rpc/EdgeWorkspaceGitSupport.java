package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Edge Git delivery collaborator (CH3): preflight, origin/main worktree, Draft PR, diff & GC. */
final class EdgeWorkspaceGitSupport {

    static final String ERROR_PREFLIGHT = "GIT_PREFLIGHT_FAILED";
    static final String ENV_EXEC_PORT_BASE = "AI4J_EXEC_PORT_BASE";
    static final int DEFAULT_MAX_DIFF_LINES = 2000;
    static final long DEFAULT_MAX_DIFF_BYTES = 2L * 1024L * 1024L;
    private static final long COMMAND_TIMEOUT_MS = 120_000L;
    private static final Pattern PR_URL_PATTERN = Pattern.compile("https?://[^\\s]+/pull/\\d+");

    interface CommandRunner {
        CommandResult run(Path dir, List<String> command, Map<String, String> env, long timeoutMs);
    }

    static final class CommandResult {
        final int exitCode;
        final String output;
        CommandResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
        }
    }

    static final class PreflightResult {
        final boolean ok;
        final String errorCode;
        final String errorMessage;
        final String originUrl;
        final String baseRef;
        final String headSha;
        PreflightResult(boolean ok, String errorCode, String errorMessage, String originUrl, String baseRef, String headSha) {
            this.ok = ok; this.errorCode = errorCode; this.errorMessage = errorMessage;
            this.originUrl = originUrl; this.baseRef = baseRef; this.headSha = headSha;
        }
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("ok", Boolean.valueOf(ok));
            if (errorCode != null) m.put("errorCode", errorCode);
            if (errorMessage != null) m.put("errorMessage", errorMessage);
            if (originUrl != null) m.put("originUrl", originUrl);
            if (baseRef != null) m.put("baseRef", baseRef);
            if (headSha != null) m.put("headSha", headSha);
            return m;
        }
    }

    static final class WorktreeResult {
        final boolean ok;
        final String errorCode;
        final String errorMessage;
        final Path path;
        final String branch;
        final String baseRef;
        final String baseSha;
        String rebaseLease;
        final int portBase;
        final Map<String, String> env;
        WorktreeResult(boolean ok, String errorCode, String errorMessage, Path path, String branch,
                       String baseRef, String baseSha, int portBase, Map<String, String> env) {
            this.ok = ok; this.errorCode = errorCode; this.errorMessage = errorMessage;
            this.path = path; this.branch = branch; this.baseRef = baseRef; this.baseSha = baseSha;
            this.portBase = portBase;
            this.env = env == null ? Collections.<String, String>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, String>(env));
        }
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("ok", Boolean.valueOf(ok));
            if (errorCode != null) m.put("errorCode", errorCode);
            if (errorMessage != null) m.put("errorMessage", errorMessage);
            if (path != null) m.put("path", toPosixPath(path.toString()));
            if (branch != null) m.put("branch", branch);
            if (baseRef != null) m.put("baseRef", baseRef);
            if (baseSha != null) m.put("baseSha", baseSha);
            m.put("portBase", Integer.valueOf(portBase));
            m.put("env", new LinkedHashMap<String, String>(env));
            return m;
        }
    }

    static final class StructuredDiff {
        final List<Map<String, Object>> files = new ArrayList<Map<String, Object>>();
        final StringBuilder patch = new StringBuilder();
        boolean truncated;
        String truncatedReason;
        int lineCount;
        long byteLength;
        int binaryFileCount;
        int textFileCount;
        int maxLines;
        long maxBytes;
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("files", files);
            m.put("patch", patch.toString());
            m.put("truncated", Boolean.valueOf(truncated));
            if (truncatedReason != null) m.put("truncatedReason", truncatedReason);
            m.put("lineCount", Integer.valueOf(lineCount));
            m.put("byteLength", Long.valueOf(byteLength));
            m.put("maxLines", Integer.valueOf(maxLines));
            m.put("maxBytes", Long.valueOf(maxBytes));
            m.put("textFileCount", Integer.valueOf(textFileCount));
            m.put("binaryFileCount", Integer.valueOf(binaryFileCount));
            return m;
        }
    }

    static final class DeliveryRequest {
        String branch;
        String baseRef = "origin/main";
        String baseSha;
        String title;
        String body;
        String rebaseLease;
        String commitMessage;
        int maxDiffLines = DEFAULT_MAX_DIFF_LINES;
        long maxDiffBytes = DEFAULT_MAX_DIFF_BYTES;
        String createPr = "true";
        DeliveryRequest rebaseLease(String v) { this.rebaseLease = v; return this; }
        DeliveryRequest branch(String v) { this.branch = v; return this; }
        DeliveryRequest baseRef(String v) { this.baseRef = v; return this; }
        DeliveryRequest baseSha(String v) { this.baseSha = v; return this; }
        DeliveryRequest title(String v) { this.title = v; return this; }
        DeliveryRequest body(String v) { this.body = v; return this; }
        DeliveryRequest commitMessage(String v) { this.commitMessage = v; return this; }
        DeliveryRequest createPr(String v) { this.createPr = v; return this; }
    }

    static final class DeliveryResult {
        boolean hasChanges;
        boolean hasBranchCommits;
        boolean committed;
        boolean pushed;
        boolean prCreated;
        String branch;
        String baseRef;
        String baseSha;
        String headSha;
        String prUrl;
        String mergeStateStatus;
        String ciStatus = "UNKNOWN";
        List<Map<String, Object>> checks = new ArrayList<Map<String, Object>>();
        StructuredDiff diff;
        String errorCode;
        String errorMessage;
        String pushOutput;
        boolean ok() { return errorCode == null; }
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("ok", Boolean.valueOf(ok()));
            m.put("hasBranchCommits", hasBranchCommits);
            m.put("hasChanges", Boolean.valueOf(hasChanges));
            m.put("committed", Boolean.valueOf(committed));
            m.put("pushed", Boolean.valueOf(pushed));
            m.put("prCreated", Boolean.valueOf(prCreated));
            if (branch != null) m.put("branch", branch);
            if (baseRef != null) m.put("baseRef", baseRef);
            if (baseSha != null) m.put("baseSha", baseSha);
            if (headSha != null) m.put("headCommitSha", headSha);
            if (prUrl != null) m.put("prUrl", prUrl);
            if (mergeStateStatus != null) m.put("mergeStateStatus", mergeStateStatus);
            m.put("ciStatus", ciStatus);
            m.put("checks", checks);
            if (diff != null) m.put("diff", diff.toMap());
            if (errorCode != null) m.put("errorCode", errorCode);
            if (errorMessage != null) m.put("errorMessage", errorMessage);
            if (pushOutput != null) m.put("pushOutput", pushOutput);
            return m;
        }
    }

    private final CommandRunner runner;
    private final Map<String, String> baseEnv;

    EdgeWorkspaceGitSupport() { this(new SystemCommandRunner(), Collections.<String, String>emptyMap()); }
    EdgeWorkspaceGitSupport(CommandRunner runner) { this(runner, Collections.<String, String>emptyMap()); }
    EdgeWorkspaceGitSupport(CommandRunner runner, Map<String, String> baseEnv) {
        this.runner = runner == null ? new SystemCommandRunner() : runner;
        this.baseEnv = baseEnv == null ? Collections.<String, String>emptyMap() : new LinkedHashMap<String, String>(baseEnv);
    }

    static final class SystemCommandRunner implements CommandRunner {
        @Override
        public CommandResult run(Path dir, List<String> command, Map<String, String> env, long timeoutMs) {
            Process proc = null;
            try {
                ProcessBuilder pb = new ProcessBuilder(command);
                if (dir != null && Files.isDirectory(dir)) pb.directory(dir.toFile());
                if (env != null) {
                    for (Map.Entry<String, String> e : env.entrySet()) {
                        if (e.getKey() != null && e.getValue() != null) pb.environment().put(e.getKey(), e.getValue());
                    }
                }
                PosixPathSupport.enrichProcessBuilderPath(pb, null);
                pb.redirectErrorStream(true);
                proc = pb.start();
                final Process started = proc;
                final StringBuilder buf = new StringBuilder();
                Thread reader = new Thread(new Runnable() {
                    @Override public void run() {
                        try (BufferedReader br = new BufferedReader(new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = br.readLine()) != null) {
                                if (buf.length() < 128000) {
                                    if (buf.length() > 0) buf.append('\n');
                                    buf.append(line);
                                }
                            }
                        } catch (IOException ignored) {}
                    }
                }, "ai4j-edge-cmd-reader");
                reader.setDaemon(true);
                reader.start();
                long effectiveTimeout = timeoutMs <= 0L ? COMMAND_TIMEOUT_MS : timeoutMs;
                boolean finished = started.waitFor(effectiveTimeout, TimeUnit.MILLISECONDS);
                if (!finished) {
                    started.destroyForcibly();
                    reader.join(500L);
                    return new CommandResult(-1, buf.toString() + "\n[timed out after " + effectiveTimeout + "ms]");
                }
                reader.join(500L);
                return new CommandResult(started.exitValue(), buf.toString());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                if (proc != null && proc.isAlive()) proc.destroyForcibly();
                return new CommandResult(-1, "Interrupted");
            } catch (Exception ex) {
                return new CommandResult(-1, ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            }
        }
    }

    static String toPosixPath(String raw) {
        if (raw == null) return "";
        String p = raw.trim().replace('\\', '/');
        while (p.contains("//") && !p.startsWith("//")) p = p.replace("//", "/");
        return p;
    }

    static String normalizeLineEndings(String text) {
        if (text == null) return "";
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    static void normalizeFileLineEndings(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) return;
        byte[] raw = Files.readAllBytes(file);
        String text = new String(raw, StandardCharsets.UTF_8);
        String normalized = normalizeLineEndings(text);
        if (!normalized.equals(text)) Files.write(file, normalized.getBytes(StandardCharsets.UTF_8));
    }

    static int resolvePortBase(String configuredBase, String worktreeKey) {
        int base = 41000;
        if (configuredBase != null && !configuredBase.trim().isEmpty()) {
            try { base = Integer.parseInt(configuredBase.trim()); } catch (NumberFormatException ignored) {}
        }
        int hash = worktreeKey == null ? 0 : Math.abs(worktreeKey.replace('\\', '/').toLowerCase(Locale.ROOT).hashCode());
        int slot = hash % 200;
        if (base < 1024 || base > 60000) base = 41000;
        return base + slot * 10;
    }

    static Map<String, String> withPortEnv(Map<String, String> baseEnv, int portBase) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (baseEnv != null) out.putAll(baseEnv);
        out.put(ENV_EXEC_PORT_BASE, String.valueOf(portBase));
        return out;
    }

    PreflightResult preflightWriteTask(Path repoDir) {
        if (repoDir == null || !Files.isDirectory(repoDir)) {
            return preflightFail("workspace directory does not exist: " + repoDir, null);
        }
        CommandResult gitVersion = run(repoDir, Arrays.asList("git", "--version"));
        if (gitVersion.exitCode != 0) return preflightFail("git CLI is not available: " + clip(gitVersion.output), null);
        CommandResult inside = run(repoDir, Arrays.asList("git", "rev-parse", "--is-inside-work-tree"));
        if (inside.exitCode != 0 || !"true".equalsIgnoreCase(inside.output.trim())) {
            return preflightFail("workspace is not a git repository: " + toPosixPath(repoDir.toString()), null);
        }
        CommandResult origin = run(repoDir, Arrays.asList("git", "remote", "get-url", "origin"));
        String originUrl = origin.output.trim();
        if (origin.exitCode != 0 || originUrl.isEmpty()) return preflightFail("git remote 'origin' is not configured", null);
        CommandResult lsRemote = run(repoDir, Arrays.asList("git", "ls-remote", "--heads", "origin", "main"));
        if (lsRemote.exitCode != 0) return preflightFail("git pull permission preflight failed (ls-remote origin): " + clip(lsRemote.output), originUrl);
        if (!lsRemote.output.contains("refs/heads/main")) return preflightFail("remote origin does not expose refs/heads/main", originUrl);
        CommandResult dryPush = run(repoDir, Arrays.asList("git", "push", "--dry-run", "origin", "HEAD:refs/heads/ai4j-edge-preflight"));
        if (dryPush.exitCode != 0) return preflightFail("git push permission preflight failed: " + clip(dryPush.output), originUrl);
        CommandResult ghAuth = run(repoDir, Arrays.asList("gh", "auth", "status"));
        if (ghAuth.exitCode != 0) return preflightFail("gh CLI authentication preflight failed: " + clip(ghAuth.output), originUrl);
        CommandResult head = run(repoDir, Arrays.asList("git", "rev-parse", "HEAD"));
        String headSha = head.exitCode == 0 ? head.output.trim() : null;
        return new PreflightResult(true, null, null, originUrl, "origin/main", headSha);
    }

    private static PreflightResult preflightFail(String detail, String originUrl) {
        return new PreflightResult(false, ERROR_PREFLIGHT, ERROR_PREFLIGHT + ": " + detail, originUrl, null, null);
    }

    WorktreeResult createWorktreeFromOriginMain(Path repoDir, String taskId, String requestedBranch) {
        if (repoDir == null || !Files.isDirectory(repoDir)) {
            return new WorktreeResult(false, "GIT_WORKTREE_FAILED", "workspace directory missing", null, null, null, null, 0, null);
        }
        String safe = sanitizeSegment(taskId == null || taskId.trim().isEmpty() ? ("wt-" + System.currentTimeMillis()) : taskId);
        String branch = requestedBranch == null || requestedBranch.trim().isEmpty() ? ("harness/" + safe) : requestedBranch.trim();
        Path worktreesRoot = repoDir.resolve(".worktrees").toAbsolutePath().normalize();
        Path target = worktreesRoot.resolve(safe).toAbsolutePath().normalize();
        if (!target.startsWith(worktreesRoot)) {
            return new WorktreeResult(false, "GIT_WORKTREE_FAILED", "invalid worktree path", null, branch, null, null, 0, null);
        }
        if ("main".equals(branch) || "master".equals(branch)) {
            return new WorktreeResult(false, "GIT_WORKTREE_FAILED", "protected branch", null, branch, null, null, 0, null);
        }
        CommandResult fetch = run(repoDir, Arrays.asList("git", "fetch", "origin", "--prune"));
        if (fetch.exitCode != 0) {
            return new WorktreeResult(false, "GIT_FETCH_FAILED", "git fetch origin failed: " + clip(fetch.output), null, branch, null, null, 0, null);
        }
        CommandResult baseVerify = run(repoDir, Arrays.asList("git", "rev-parse", "--verify", "origin/main"));
        if (baseVerify.exitCode != 0) {
            return new WorktreeResult(false, "GIT_BASE_REF_MISSING", "origin/main is not available after fetch", null, branch, null, null, 0, null);
        }
        String baseSha = baseVerify.output.trim();
        int portBase = resolvePortBase(baseEnv.get(ENV_EXEC_PORT_BASE), safe);
        Map<String, String> wtEnv = withPortEnv(baseEnv, portBase);
        if (Files.isDirectory(target) && Files.exists(target.resolve(".git"))) {
            CommandResult current = run(target, Arrays.asList("git", "symbolic-ref", "--short", "HEAD"));
            if (current.exitCode != 0 || !branch.equals(current.output.trim())) {
                return new WorktreeResult(false, "GIT_WORKTREE_FAILED", "existing worktree branch mismatch", null, branch, null, baseSha, portBase, wtEnv);
            }
            return new WorktreeResult(true, null, null, target, branch, "origin/main", baseSha, portBase, wtEnv);
        }
        try {
            Files.createDirectories(worktreesRoot);
        } catch (IOException ex) {
            return new WorktreeResult(false, "GIT_WORKTREE_FAILED", "cannot create .worktrees: " + ex.getMessage(), null, branch, null, baseSha, portBase, wtEnv);
        }
        boolean local = hasRef(repoDir, "refs/heads/" + branch);
        String start = !local && hasRef(repoDir, "refs/remotes/origin/" + branch) ? "origin/" + branch : "origin/main";
        List<String> command = local ? Arrays.asList("git", "worktree", "add", target.toString(), branch)
                : Arrays.asList("git", "worktree", "add", "-b", branch, target.toString(), start);
        CommandResult add = run(repoDir, command);
        if (add.exitCode != 0 && local) {
            // Only prune when a deleted checkout still holds the local branch.
            run(repoDir, Arrays.asList("git", "worktree", "prune", "--expire", "now"));
            add = run(repoDir, command);
        }
        if (add.exitCode != 0) {
            return new WorktreeResult(false, "GIT_WORKTREE_FAILED", "git worktree add failed: " + clip(add.output), null, branch, null, baseSha, portBase, wtEnv);
        }
        return new WorktreeResult(true, null, null, target, branch, "origin/main", baseSha, portBase, wtEnv);
    }

    private boolean hasRef(Path repo, String ref) {
        return run(repo, Arrays.asList("git", "show-ref", "--verify", "--quiet", ref)).exitCode == 0;
    }

    CommandResult rebaseOntoOriginMain(WorktreeResult wt) {
        wt.rebaseLease = null;
        String remote = "refs/remotes/origin/" + wt.branch;
        CommandResult tip = run(wt.path, Arrays.asList("git", "rev-parse", "--verify", remote));
        String expected = tip.output.trim();
        // Pin the observed remote OID before rewriting. Never overwrite unrelated remote commits.
        boolean eligible = wt.branch.matches("harness/task_[A-Za-z0-9._-]+") && tip.exitCode == 0
                && run(wt.path, Arrays.asList("git", "merge-base", "--is-ancestor", expected, "HEAD")).exitCode == 0;
        CommandResult result = rebaseOntoOriginMain(wt.path);
        if (eligible && result.exitCode == 0
                && run(wt.path, Arrays.asList("git", "merge-base", "--is-ancestor", expected, "HEAD")).exitCode == 1) {
            wt.rebaseLease = expected;
        }
        return result;
    }

    /**
     * Rework pre-step: rebase an existing task worktree onto {@code origin/main} only when it is
     * behind, keeping the branch and PR identity intact.
     */
    CommandResult rebaseOntoOriginMain(Path worktreeDir) {
        if (worktreeDir == null || !Files.isDirectory(worktreeDir)) {
            return new CommandResult(1, "worktree directory missing: " + worktreeDir);
        }
        CommandResult behind = run(worktreeDir, Arrays.asList("git", "rev-list", "--count", "HEAD..origin/main"));
        if (behind.exitCode == 0 && "0".equals(behind.output.trim())) {
            return new CommandResult(0, "up-to-date");
        }
        return run(worktreeDir, Arrays.asList("git", "rebase", "origin/main"));
    }

    StructuredDiff captureRangeDiff(Path repoDir, String baseSha, String headSha) {
        return captureRangeDiff(repoDir, baseSha, headSha, DEFAULT_MAX_DIFF_LINES, DEFAULT_MAX_DIFF_BYTES);
    }

    StructuredDiff captureRangeDiff(Path repoDir, String baseSha, String headSha, int maxLines, long maxBytes) {
        StructuredDiff diff = new StructuredDiff();
        int safeMaxLines = maxLines <= 0 ? DEFAULT_MAX_DIFF_LINES : maxLines;
        long safeMaxBytes = maxBytes <= 0L ? DEFAULT_MAX_DIFF_BYTES : maxBytes;
        diff.maxLines = safeMaxLines;
        diff.maxBytes = safeMaxBytes;
        String range = (baseSha == null || baseSha.trim().isEmpty() ? "HEAD" : baseSha.trim())
                + (headSha == null || headSha.trim().isEmpty() ? "" : (".." + headSha.trim()));
        CommandResult numstat = run(repoDir, Arrays.asList("git", "diff", "--numstat", range));
        for (String line : normalizeLineEndings(numstat.output).split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] parts = line.split("\t");
            if (parts.length < 3) continue;
            Map<String, Object> file = new LinkedHashMap<String, Object>();
            boolean binary = "-".equals(parts[0].trim()) && "-".equals(parts[1].trim());
            file.put("path", toPosixPath(parts[2].trim()));
            file.put("additions", binary ? Integer.valueOf(0) : Integer.valueOf(parseIntSafe(parts[0])));
            file.put("deletions", binary ? Integer.valueOf(0) : Integer.valueOf(parseIntSafe(parts[1])));
            file.put("binary", Boolean.valueOf(binary));
            diff.files.add(file);
            if (binary) diff.binaryFileCount++; else diff.textFileCount++;
        }
        CommandResult raw = run(repoDir, Arrays.asList("git", "diff", "--no-color", "--no-ext-diff", "--unified=3", range));
        String normalized = normalizeLineEndings(raw.output);
        List<String> sections = new ArrayList<String>();
        StringBuilder section = new StringBuilder();
        for (String line : normalized.split("\n", -1)) {
            if (line.startsWith("diff --git ") && section.length() > 0) {
                sections.add(section.toString());
                section.setLength(0);
            }
            section.append(line).append('\n');
        }
        if (section.length() > 0) sections.add(section.toString());
        int linesAppended = 0;
        long bytesAppended = 0L;
        outer:
        for (String sec : sections) {
            if (sec.contains("Binary files ") || sec.contains("GIT binary patch")) {
                continue;
            }
            for (String line : sec.split("\n", -1)) {
                int lineBytes = line.getBytes(StandardCharsets.UTF_8).length + 1;
                if (linesAppended >= safeMaxLines) {
                    diff.truncated = true;
                    diff.truncatedReason = "LINE_LIMIT";
                    break outer;
                }
                if (bytesAppended + lineBytes > safeMaxBytes) {
                    diff.truncated = true;
                    diff.truncatedReason = "BYTE_LIMIT";
                    break outer;
                }
                String clean = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
                diff.patch.append(clean).append('\n');
                linesAppended++;
                bytesAppended += lineBytes;
            }
        }
        diff.lineCount = linesAppended;
        diff.byteLength = bytesAppended;
        return diff;
    }

    static Map<String, Object> captureWorkingTreeDiff(Path repoDir, int maxLines, long maxBytes) {
        StructuredDiff diff = new StructuredDiff();
        diff.maxLines = maxLines;
        diff.maxBytes = maxBytes;
        CommandRunner runner = new SystemCommandRunner();
        CommandResult status = runner.run(repoDir, Arrays.asList("git", "status", "--porcelain"), null, 30_000L);
        for (String line : normalizeLineEndings(status.output).split("\n")) {
            String t = line.trim();
            if (t.length() < 3) continue;
            Map<String, Object> file = new LinkedHashMap<String, Object>();
            file.put("path", toPosixPath(t.substring(2).trim()));
            file.put("status", t.substring(0, 2).trim());
            diff.files.add(file);
        }
        CommandResult raw = runner.run(repoDir, Arrays.asList("git", "diff", "--no-color", "HEAD"), null, 30_000L);
        String patch = normalizeLineEndings(raw.output);
        String[] lines = patch.isEmpty() ? new String[0] : patch.split("\n", -1);
        int count = 0;
        long bytes = 0L;
        for (String line : lines) {
            if (count >= maxLines) { diff.truncated = true; diff.truncatedReason = "LINE_LIMIT"; break; }
            long b = line.getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes + b > maxBytes) { diff.truncated = true; diff.truncatedReason = "BYTE_LIMIT"; break; }
            diff.patch.append(line).append('\n');
            count++;
            bytes += b;
        }
        diff.lineCount = count;
        diff.byteLength = bytes;
        return diff.toMap();
    }

    DeliveryResult deliverBranchAndDraftPr(Path worktreeDir, DeliveryRequest request) {
        DeliveryResult res = new DeliveryResult();
        DeliveryRequest req = request == null ? new DeliveryRequest() : request;
        res.branch = req.branch;
        res.baseRef = req.baseRef;
        if (worktreeDir == null || !Files.isDirectory(worktreeDir)) {
            res.errorCode = "GIT_DELIVERY_FAILED";
            res.errorMessage = "worktree directory missing";
            return res;
        }
        if (res.branch == null || res.branch.trim().isEmpty()) {
            CommandResult cur = run(worktreeDir, Arrays.asList("git", "rev-parse", "--abbrev-ref", "HEAD"));
            res.branch = cur.exitCode == 0 ? cur.output.trim() : null;
        }
        if (req.baseSha == null || req.baseSha.trim().isEmpty()) {
            CommandResult mb = run(worktreeDir, Arrays.asList("git", "merge-base", req.baseRef == null ? "origin/main" : req.baseRef, "HEAD"));
            if (mb.exitCode == 0) req.baseSha = mb.output.trim();
        }
        res.baseSha = req.baseSha;
        if ("main".equals(res.branch) || "master".equals(res.branch)) {
            res.errorCode = "GIT_PUSH_FAILED";
            res.errorMessage = "protected branch";
            return res;
        }
        run(worktreeDir, Arrays.asList("git", "add", "-A"));
        CommandResult status = run(worktreeDir, Arrays.asList("git", "status", "--porcelain"));
        res.hasChanges = !status.output.trim().isEmpty();
        if (res.hasChanges) {
            String msg = req.commitMessage == null || req.commitMessage.trim().isEmpty()
                    ? "chore(edge): 交付任务变更" : req.commitMessage.trim();
            CommandResult commit = run(worktreeDir, Arrays.asList(
                    "git", "-c", "user.name=ai4j-edge", "-c", "user.email=edge@ai4j.local",
                    "commit", "-m", msg));
            if (commit.exitCode != 0) {
                res.errorCode = "GIT_COMMIT_FAILED";
                res.errorMessage = clip(commit.output);
                return res;
            }
            res.committed = true;
        }
        CommandResult head = run(worktreeDir, Arrays.asList("git", "rev-parse", "HEAD"));
        res.headSha = head.exitCode == 0 ? head.output.trim() : null;
        if (req.baseSha != null && res.headSha != null) {
            CommandResult commits = run(worktreeDir, Arrays.asList("git", "rev-list", "-1", req.baseSha + "..HEAD"));
            if (commits.exitCode != 0) {
                res.errorCode = "GIT_DELIVERY_FAILED";
                res.errorMessage = clip(commits.output);
                return res;
            }
            res.hasBranchCommits = !commits.output.trim().isEmpty();
            res.diff = captureRangeDiff(worktreeDir, req.baseSha, res.headSha, req.maxDiffLines, req.maxDiffBytes);
        } else {
            res.diff = new StructuredDiff();
            res.diff.maxLines = req.maxDiffLines;
            res.diff.maxBytes = req.maxDiffBytes;
        }
        if (res.branch != null && !res.branch.trim().isEmpty()) {
            String ref = "refs/heads/" + res.branch;
            CommandResult push = run(worktreeDir, Arrays.asList("git", "push", "--porcelain", "-u", "origin", "HEAD:" + ref));
            if (push.exitCode != 0 && req.rebaseLease != null && res.branch.matches("harness/task_[A-Za-z0-9._-]+")
                    && (push.output.contains("[rejected] (non-fast-forward)") || push.output.contains("[rejected] (fetch first)"))) {
                push = run(worktreeDir, Arrays.asList("git", "push", "--force-with-lease=" + ref + ":" + req.rebaseLease,
                        "-u", "origin", "HEAD:" + ref));
            }
            res.pushOutput = clip(push.output);
            if (push.exitCode != 0) {
                res.errorCode = "GIT_PUSH_FAILED";
                res.errorMessage = "git push failed: " + clip(push.output);
                return res;
            }
            res.pushed = true;
        }
        if ("true".equalsIgnoreCase(String.valueOf(req.createPr)) && (res.hasBranchCommits || res.committed) && res.branch != null) {
            DeliveryResult pr = createOrUpdateDraftPr(worktreeDir, res.branch, req, res);
            if (!pr.ok() && res.prUrl == null) {
                res.errorCode = pr.errorCode;
                res.errorMessage = pr.errorMessage;
            }
        }
        if (res.prUrl != null) {
            syncPullRequestStatus(worktreeDir, res.prUrl, res);
        }
        return res;
    }

    private DeliveryResult createOrUpdateDraftPr(Path dir, String branch, DeliveryRequest req, DeliveryResult res) {
        DeliveryResult err = new DeliveryResult();
        CommandResult existing = run(dir, Arrays.asList("gh", "pr", "view", branch,
                "--json", "url,state,isDraft,headRefOid,mergeStateStatus,statusCheckRollup"));
        if (existing.exitCode == 0 && applyPrJson(existing.output, res) && res.prUrl != null) {
            return res;
        }
        String title = req.title == null || req.title.trim().isEmpty() ? "chore(edge): 交付 " + branch : req.title.trim();
        String body = normalizeLineEndings(req.body == null ? "" : req.body);
        CommandResult created = run(dir, Arrays.asList("gh", "pr", "create", "--draft", "--base", "main",
                "--head", branch, "--title", title, "--body", body));
        if (created.exitCode != 0) {
            CommandResult retry = run(dir, Arrays.asList("gh", "pr", "view", branch,
                    "--json", "url,state,isDraft,headRefOid,mergeStateStatus,statusCheckRollup"));
            if (retry.exitCode == 0 && applyPrJson(retry.output, res) && res.prUrl != null) {
                return res;
            }
            err.errorCode = "GIT_DRAFT_PR_FAILED";
            err.errorMessage = "gh pr create failed: " + clip(created.output);
            return err;
        }
        Matcher m = PR_URL_PATTERN.matcher(created.output);
        if (m.find()) {
            res.prUrl = m.group();
            res.prCreated = true;
        }
        return res;
    }

    Map<String, Object> syncPullRequestStatus(Path dir, String prUrlOrBranch) {
        DeliveryResult res = new DeliveryResult();
        syncPullRequestStatus(dir, prUrlOrBranch, res);
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("ok", Boolean.valueOf(res.prUrl != null));
        if (res.prUrl != null) m.put("prUrl", res.prUrl);
        if (res.mergeStateStatus != null) m.put("mergeStateStatus", res.mergeStateStatus);
        m.put("ciStatus", res.ciStatus);
        m.put("checks", res.checks);
        if (res.errorCode != null) m.put("errorCode", res.errorCode);
        if (res.errorMessage != null) m.put("errorMessage", res.errorMessage);
        return m;
    }

    private void syncPullRequestStatus(Path dir, String prUrlOrBranch, DeliveryResult res) {
        CommandResult view = run(dir, Arrays.asList("gh", "pr", "view", prUrlOrBranch,
                "--json", "url,state,isDraft,headRefOid,mergeStateStatus,statusCheckRollup"));
        if (view.exitCode != 0) {
            if (res.errorCode == null) {
                res.errorCode = "GIT_PR_STATUS_FAILED";
                res.errorMessage = "gh pr view failed: " + clip(view.output);
            }
            return;
        }
        applyPrJson(view.output, res);
    }

    private static boolean applyPrJson(String raw, DeliveryResult res) {
        ObjectNode node = CliJson.parseObjectOrNull(raw);
        if (node == null) return false;
        String url = text(node, "url");
        if (url != null) res.prUrl = url;
        String mergeState = text(node, "mergeStateStatus");
        if (mergeState != null) res.mergeStateStatus = mergeState;
        String headOid = text(node, "headRefOid");
        if (headOid != null && res.headSha == null) res.headSha = headOid;
        JsonNode rollup = node.get("statusCheckRollup");
        List<Map<String, Object>> checks = new ArrayList<Map<String, Object>>();
        boolean anyFail = false, anyPending = false, anySuccess = false;
        if (rollup != null && rollup.isArray()) {
            for (JsonNode c : rollup) {
                Map<String, Object> chk = new LinkedHashMap<String, Object>();
                String name = firstNonBlank(text(c, "name"), text(c, "context"));
                String conclusion = firstNonBlank(text(c, "conclusion"),
                        firstNonBlank(text(c, "state"), text(c, "status")));
                if (name != null) chk.put("name", name);
                if (conclusion != null) chk.put("conclusion", conclusion);
                checks.add(chk);
                String upper = conclusion == null ? "" : conclusion.toUpperCase(Locale.ROOT);
                if (upper.contains("FAIL") || upper.contains("ERROR") || upper.contains("ACTION_REQUIRED") || upper.contains("TIMED_OUT")) anyFail = true;
                else if (upper.contains("PENDING") || upper.contains("QUEUED") || upper.contains("IN_PROGRESS") || upper.isEmpty()) anyPending = true;
                else if (upper.contains("SUCCESS") || upper.contains("COMPLETED") || upper.contains("SKIPPED") || upper.contains("NEUTRAL")) anySuccess = true;
            }
        }
        res.checks = checks;
        res.ciStatus = anyFail ? "FAILURE" : (anyPending ? "PENDING" : (anySuccess ? "SUCCESS" : "UNKNOWN"));
        return url != null;
    }

    Map<String, Object> gcWorktreeIfSafe(Path repoDir, Path worktreeDir, String taskStatus, boolean fenced) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("cleaned", Boolean.FALSE);
        out.put("taskStatus", taskStatus);
        if (fenced || EdgeFencingConflictSupport.hasFencedWorktreeMarker(worktreeDir)) {
            out.put("reason", "FENCED_DRAFT_PRESERVED");
            out.put("preservedDraft", Boolean.TRUE);
            return out;
        }
        String status = taskStatus == null ? "" : taskStatus.trim().toUpperCase(Locale.ROOT);
        if (!"DONE".equals(status) && !"COMPLETED".equals(status) && !"CANCELLED".equals(status)) {
            out.put("reason", "TASK_NOT_TERMINAL");
            return out;
        }
        if (repoDir == null || worktreeDir == null) {
            out.put("reason", "WORKTREE_MISSING");
            return out;
        }
        Path repo = repoDir.toAbsolutePath().normalize();
        Path wt = worktreeDir.toAbsolutePath().normalize();
        Path root = repo.resolve(".worktrees").toAbsolutePath().normalize();
        if (!wt.startsWith(root) || wt.equals(root) || wt.equals(repo)) {
            out.put("reason", "WORKTREE_OUTSIDE_ROOT");
            return out;
        }
        if (!Files.isDirectory(wt)) {
            out.put("reason", "WORKTREE_MISSING");
            return out;
        }
        CommandResult dirty = run(wt, Arrays.asList("git", "status", "--porcelain"));
        if (dirty.exitCode != 0) {
            out.put("reason", "GIT_STATUS_FAILED");
            out.put("detail", clip(dirty.output));
            return out;
        }
        if (!dirty.output.trim().isEmpty()) {
            out.put("reason", "UNCOMMITTED_CHANGES_PRESERVED");
            out.put("preservedDraft", Boolean.TRUE);
            out.put("dirtyFiles", Arrays.asList(dirty.output.trim().split("\\r?\\n")));
            return out;
        }
        CommandResult remove = run(repo, Arrays.asList("git", "worktree", "remove", wt.toString()));
        if (remove.exitCode != 0) {
            out.put("reason", "REMOVE_FAILED");
            out.put("detail", clip(remove.output));
            return out;
        }
        run(repo, Arrays.asList("git", "worktree", "prune"));
        out.put("cleaned", Boolean.TRUE);
        out.put("worktreePath", toPosixPath(wt.toString()));
        return out;
    }

    private CommandResult run(Path dir, List<String> command) {
        return runner.run(dir, command, baseEnv, COMMAND_TIMEOUT_MS);
    }

    private static String sanitizeSegment(String raw) {
        String cleaned = raw == null ? "" : raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-");
        cleaned = cleaned.replaceAll("^-+|-+$", "");
        if (cleaned.isEmpty()) cleaned = "worktree";
        return cleaned.length() > 48 ? cleaned.substring(0, 48) : cleaned;
    }

    private static int parseIntSafe(String raw) {
        try { return Integer.parseInt(raw.trim()); } catch (Exception ignored) { return 0; }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        if (v == null || v.isNull()) return null;
        String s = v.asText(null);
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.trim().isEmpty()) return a.trim();
        if (b != null && !b.trim().isEmpty()) return b.trim();
        return null;
    }

    private static String clip(String s) {
        if (s == null) return "";
        String clean = normalizeLineEndings(s).replace('\n', ' ').trim();
        return clean.length() <= 500 ? clean : clean.substring(0, 500) + "...";
    }
}
