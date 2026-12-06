package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Package-private REST handler for workspace Git branch and Worktree lifecycle:
 * <ul>
 *   <li>{@code GET /workspaces/git/state}</li>
 *   <li>{@code POST /workspaces/git/checkout}</li>
 *   <li>{@code POST /workspaces/worktrees/create}</li>
 *   <li>{@code POST /workspaces/worktrees/remove}</li>
 *   <li>{@code POST /workspaces/worktrees/merge}</li>
 * </ul>
 */
final class WorkspaceGitHttpHandler {

    private static final Pattern SAFE_BRANCH_PATTERN = Pattern.compile("^[A-Za-z0-9._/-]{1,120}$");
    private static final long GIT_TIMEOUT_SEC = 20L;

    private WorkspaceGitHttpHandler() {
    }

    static boolean isGitWorkspaceRoute(String path) {
        return "/workspaces/git/state".equals(path)
                || "/workspaces/git/checkout".equals(path)
                || "/workspaces/worktrees/create".equals(path)
                || "/workspaces/worktrees/remove".equals(path)
                || "/workspaces/worktrees/merge".equals(path);
    }

    static Map<String, Object> handle(String method, String path, ObjectNode body, Path workspaceDir) throws IOException {
        Path normalizedWs = workspaceDir == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspaceDir.toAbsolutePath().normalize();
        if ("GET".equalsIgnoreCase(method) && "/workspaces/git/state".equals(path)) {
            return inspectGitState(normalizedWs);
        }
        if ("POST".equalsIgnoreCase(method) && "/workspaces/git/checkout".equals(path)) {
            String branch = body == null ? null : CliJson.getString(body, "branch");
            boolean create = readBool(body, "create");
            return checkoutBranch(normalizedWs, branch, create);
        }
        if ("POST".equalsIgnoreCase(method) && "/workspaces/worktrees/create".equals(path)) {
            String branch = body == null ? null : CliJson.getString(body, "branch");
            String baseBranch = body == null ? null : CliJson.getString(body, "baseBranch");
            return createWorktree(normalizedWs, branch, baseBranch);
        }
        if ("POST".equalsIgnoreCase(method) && "/workspaces/worktrees/remove".equals(path)) {
            String targetPath = body == null ? null : CliJson.getString(body, "path");
            boolean force = readBool(body, "force");
            return removeWorktree(normalizedWs, targetPath, force);
        }
        if ("POST".equalsIgnoreCase(method) && "/workspaces/worktrees/merge".equals(path)) {
            String branch = body == null ? null : CliJson.getString(body, "branch");
            String sourcePath = body == null ? null : CliJson.getString(body, "sourcePath");
            boolean removeAfter = readBool(body, "removeAfter");
            return mergeWorktree(normalizedWs, branch, sourcePath, removeAfter);
        }
        throw new IllegalArgumentException("Unsupported git workspace route: " + method + " " + path);
    }

    private static boolean readBool(ObjectNode body, String field) {
        return body != null && body.has(field) && !body.get(field).isNull() && body.get(field).asBoolean(false);
    }

    static Map<String, Object> inspectGitState(Path workspaceDir) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (workspaceDir == null || !Files.isDirectory(workspaceDir) || DaemonWorkspaceSupport.isNoProjectPath(workspaceDir)) {
            out.put("isGitRepo", Boolean.FALSE);
            out.put("branches", Collections.emptyList());
            out.put("worktrees", Collections.emptyList());
            return out;
        }
        ExecResult inside = runGit(workspaceDir, "rev-parse", "--is-inside-work-tree");
        if (inside.exitCode != 0 || !"true".equalsIgnoreCase(inside.stdout.trim())) {
            out.put("isGitRepo", Boolean.FALSE);
            out.put("branches", Collections.emptyList());
            out.put("worktrees", Collections.emptyList());
            return out;
        }
        ExecResult topRes = runGit(workspaceDir, "rev-parse", "--show-toplevel");
        String repoRoot = topRes.exitCode == 0 ? normalizePathString(topRes.stdout.trim()) : normalizePathString(workspaceDir.toString());

        ExecResult curBranchRes = runGit(workspaceDir, "branch", "--show-current");
        String currentBranch = curBranchRes.exitCode == 0 ? curBranchRes.stdout.trim() : "";
        boolean detached = currentBranch.isEmpty();
        if (detached) {
            ExecResult shaRes = runGit(workspaceDir, "rev-parse", "--short", "HEAD");
            currentBranch = shaRes.exitCode == 0 ? shaRes.stdout.trim() : "HEAD";
        }

        int dirtyCount = countDirtyFiles(workspaceDir);

        ExecResult branchesRes = runGit(workspaceDir, "branch", "--format=%(refname:short)");
        List<String> branches = new ArrayList<String>();
        if (branchesRes.exitCode == 0) {
            for (String line : splitLines(branchesRes.stdout)) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    branches.add(trimmed);
                }
            }
        }

        ExecResult wtRes = runGit(workspaceDir, "worktree", "list", "--porcelain");
        List<Map<String, Object>> worktrees = parseWorktreePorcelain(
                wtRes.exitCode == 0 ? wtRes.stdout : "",
                repoRoot,
                true
        );

        String mainRoot = worktrees.isEmpty() ? repoRoot : String.valueOf(worktrees.get(0).get("path"));
        boolean isCurrentSecondary = !samePathKey(repoRoot, mainRoot);

        out.put("isGitRepo", Boolean.TRUE);
        out.put("repoRoot", repoRoot);
        out.put("mainRepoRoot", mainRoot);
        out.put("currentBranch", currentBranch);
        out.put("detached", Boolean.valueOf(detached));
        out.put("dirtyCount", Integer.valueOf(dirtyCount));
        out.put("isSecondaryWorktree", Boolean.valueOf(isCurrentSecondary));
        out.put("branches", branches);
        out.put("worktrees", worktrees);
        return out;
    }

    static List<Map<String, Object>> parseWorktreePorcelain(String porcelain,
                                                            String currentRepoRoot,
                                                            boolean probeDirtyCounts) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        if (porcelain == null || porcelain.trim().isEmpty()) {
            return result;
        }
        String wtPath = null;
        String head = "";
        String branch = "";
        boolean detached = false;
        boolean bare = false;
        boolean prunable = false;

        List<String> lines = new ArrayList<String>(splitLines(porcelain));
        lines.add(""); // flush sentinel

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                if (wtPath != null) {
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    String normPath = normalizePathString(wtPath);
                    boolean isMain = result.isEmpty();
                    boolean isCurrent = samePathKey(normPath, currentRepoRoot);
                    item.put("path", normPath);
                    item.put("branch", branch.isEmpty() ? (head.length() > 7 ? head.substring(0, 7) : head) : branch);
                    item.put("head", head.length() > 7 ? head.substring(0, 7) : head);
                    item.put("isMain", Boolean.valueOf(isMain));
                    item.put("isCurrent", Boolean.valueOf(isCurrent));
                    item.put("detached", Boolean.valueOf(detached));
                    item.put("bare", Boolean.valueOf(bare));
                    item.put("prunable", Boolean.valueOf(prunable));
                    int dirty = 0;
                    if (probeDirtyCounts && !bare && !prunable) {
                        Path p = Paths.get(wtPath);
                        if (Files.isDirectory(p)) {
                            dirty = countDirtyFiles(p);
                        }
                    }
                    item.put("dirtyCount", Integer.valueOf(dirty));
                    result.add(item);
                }
                wtPath = null;
                head = "";
                branch = "";
                detached = false;
                bare = false;
                prunable = false;
                continue;
            }
            if (line.startsWith("worktree ")) {
                wtPath = line.substring("worktree ".length()).trim();
            } else if (line.startsWith("HEAD ")) {
                head = line.substring("HEAD ".length()).trim();
            } else if (line.startsWith("branch ")) {
                String ref = line.substring("branch ".length()).trim();
                branch = ref.startsWith("refs/heads/") ? ref.substring("refs/heads/".length()) : ref;
            } else if ("detached".equals(line)) {
                detached = true;
            } else if ("bare".equals(line)) {
                bare = true;
            } else if (line.startsWith("prunable")) {
                prunable = true;
            }
        }
        return result;
    }

    static String validateBranchName(String rawBranch) {
        if (rawBranch == null) {
            throw new IllegalArgumentException("Branch name is required");
        }
        String trimmed = rawBranch.trim();
        if (trimmed.isEmpty()
                || trimmed.startsWith("-")
                || trimmed.startsWith("/")
                || trimmed.endsWith("/")
                || trimmed.endsWith(".lock")
                || trimmed.contains("..")
                || trimmed.contains("//")
                || trimmed.contains("@{")
                || !SAFE_BRANCH_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid Git branch name: " + trimmed);
        }
        return trimmed;
    }

    static Map<String, Object> checkoutBranch(Path workspaceDir, String rawBranch, boolean create) {
        String branch = validateBranchName(rawBranch);
        ExecResult res = create
                ? runGit(workspaceDir, "checkout", "-b", branch)
                : runGit(workspaceDir, "checkout", branch);
        if (res.exitCode != 0) {
            throw new IllegalStateException("git checkout failed: " + bestError(res));
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("checkedOut", branch);
        out.put("gitState", inspectGitState(workspaceDir));
        return out;
    }

    static Map<String, Object> createWorktree(Path workspaceDir, String rawBranch, String rawBaseBranch) throws IOException {
        String branch = validateBranchName(rawBranch);
        Map<String, Object> currentState = inspectGitState(workspaceDir);
        if (!Boolean.TRUE.equals(currentState.get("isGitRepo"))) {
            throw new IllegalStateException("Workspace is not a Git repository");
        }
        Path mainRoot = Paths.get(String.valueOf(currentState.get("mainRepoRoot")));
        Path worktreesDir = mainRoot.resolve(".worktrees");
        Files.createDirectories(worktreesDir);

        String slug = branch.replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        if (slug.isEmpty()) {
            slug = "wt-" + System.currentTimeMillis();
        }
        Path targetDir = worktreesDir.resolve(slug).toAbsolutePath().normalize();
        if (Files.exists(targetDir)) {
            targetDir = worktreesDir.resolve(slug + "-" + (System.currentTimeMillis() % 10000)).toAbsolutePath().normalize();
        }

        // Check if local branch already exists
        ExecResult branchExists = runGit(mainRoot, "show-ref", "--verify", "--quiet", "refs/heads/" + branch);
        ExecResult addRes;
        if (branchExists.exitCode == 0) {
            addRes = runGit(mainRoot, "worktree", "add", targetDir.toString(), branch);
        } else if (rawBaseBranch != null && !rawBaseBranch.trim().isEmpty()) {
            String base = validateBranchName(rawBaseBranch);
            addRes = runGit(mainRoot, "worktree", "add", "-b", branch, targetDir.toString(), base);
        } else {
            addRes = runGit(mainRoot, "worktree", "add", "-b", branch, targetDir.toString());
        }
        if (addRes.exitCode != 0) {
            throw new IllegalStateException("git worktree add failed: " + bestError(addRes));
        }

        Map<String, Object> created = new LinkedHashMap<String, Object>();
        created.put("path", normalizePathString(targetDir.toString()));
        created.put("branch", branch);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("worktree", created);
        out.put("gitState", inspectGitState(targetDir));
        return out;
    }

    static Map<String, Object> removeWorktree(Path workspaceDir, String rawTargetPath, boolean force) {
        if (rawTargetPath == null || rawTargetPath.trim().isEmpty()) {
            throw new IllegalArgumentException("Worktree path is required");
        }
        Map<String, Object> state = inspectGitState(workspaceDir);
        if (!Boolean.TRUE.equals(state.get("isGitRepo"))) {
            throw new IllegalStateException("Workspace is not a Git repository");
        }
        String mainRootStr = String.valueOf(state.get("mainRepoRoot"));
        String currentRepoRoot = String.valueOf(state.get("repoRoot"));
        Path mainRoot = Paths.get(mainRootStr);
        Path target = Paths.get(rawTargetPath.trim()).toAbsolutePath().normalize();
        String targetNorm = normalizePathString(target.toString());
        if (samePathKey(targetNorm, mainRootStr)) {
            throw new IllegalArgumentException("Cannot remove the primary Git worktree");
        }
        boolean removingCurrent = samePathKey(targetNorm, currentRepoRoot)
                || samePathKey(targetNorm, normalizePathString(workspaceDir.toString()));
        ExecResult res = force
                ? runGit(mainRoot, "worktree", "remove", "--force", target.toString())
                : runGit(mainRoot, "worktree", "remove", target.toString());
        if (res.exitCode != 0) {
            throw new IllegalStateException("git worktree remove failed: " + bestError(res));
        }
        Path nextInspectDir = (!removingCurrent && Files.isDirectory(workspaceDir)) ? workspaceDir : mainRoot;
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("removed", Boolean.TRUE);
        out.put("path", targetNorm);
        out.put("mainRepoRoot", mainRootStr);
        out.put("gitState", inspectGitState(nextInspectDir));
        return out;
    }

    static Map<String, Object> mergeWorktree(Path workspaceDir, String rawBranch, String sourcePath, boolean removeAfter) {
        String branch = validateBranchName(rawBranch);
        Map<String, Object> state = inspectGitState(workspaceDir);
        if (!Boolean.TRUE.equals(state.get("isGitRepo"))) {
            throw new IllegalStateException("Workspace is not a Git repository");
        }
        String mainRootStr = String.valueOf(state.get("mainRepoRoot"));
        String currentRepoRoot = String.valueOf(state.get("repoRoot"));
        Path mainRoot = Paths.get(mainRootStr);
        String sourceNorm = (sourcePath == null || sourcePath.trim().isEmpty())
                ? ""
                : normalizePathString(sourcePath);
        ExecResult mergeRes = runGit(mainRoot, "merge", "--no-edit", branch);
        if (mergeRes.exitCode != 0) {
            runGit(mainRoot, "merge", "--abort");
            throw new IllegalStateException("Merge conflict or failure for " + branch + ": " + bestError(mergeRes));
        }
        boolean removed = false;
        if (removeAfter && !sourceNorm.isEmpty() && !samePathKey(sourceNorm, mainRootStr)) {
            ExecResult rmRes = runGit(mainRoot, "worktree", "remove", sourcePath.trim());
            removed = rmRes.exitCode == 0;
        }
        boolean removedCurrent = removed
                && (samePathKey(sourceNorm, currentRepoRoot)
                || samePathKey(sourceNorm, normalizePathString(workspaceDir.toString())));
        Path nextInspectDir = (!removedCurrent && Files.isDirectory(workspaceDir)) ? workspaceDir : mainRoot;
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("merged", Boolean.TRUE);
        out.put("branch", branch);
        out.put("removed", Boolean.valueOf(removed));
        out.put("message", mergeRes.stdout.trim());
        out.put("mainRepoRoot", normalizePathString(mainRoot.toString()));
        out.put("gitState", inspectGitState(nextInspectDir));
        return out;
    }

    private static int countDirtyFiles(Path dir) {
        ExecResult st = runGit(dir, "status", "--porcelain");
        if (st.exitCode != 0 || st.stdout.trim().isEmpty()) {
            return 0;
        }
        int count = 0;
        for (String line : splitLines(st.stdout)) {
            if (!line.trim().isEmpty()) {
                count++;
            }
        }
        return count;
    }

    private static List<String> splitLines(String text) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyList();
        }
        return Arrays.asList(text.split("\\r?\\n"));
    }

    private static String normalizePathString(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "";
        }
        try {
            return DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(Paths.get(raw.trim())).toString();
        } catch (Exception ignored) {
            return raw.trim();
        }
    }

    private static boolean samePathKey(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String na = a.replace('\\', '/').replaceAll("/+$", "");
        String nb = b.replace('\\', '/').replaceAll("/+$", "");
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("win") ? na.equalsIgnoreCase(nb) : na.equals(nb);
    }

    private static String bestError(ExecResult res) {
        String err = res.stderr == null ? "" : res.stderr.trim();
        if (!err.isEmpty()) {
            return err;
        }
        String out = res.stdout == null ? "" : res.stdout.trim();
        return out.isEmpty() ? ("exit code " + res.exitCode) : out;
    }

    private static ExecResult runGit(Path cwd, String... args) {
        return runGitWithTimeout(cwd, GIT_TIMEOUT_SEC, TimeUnit.SECONDS, args);
    }

    static ExecResult runGitWithTimeout(Path cwd, long timeout, TimeUnit unit, String... args) {
        List<String> cmd = new ArrayList<String>(args.length + 1);
        cmd.add("git");
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        if (cwd != null && Files.isDirectory(cwd)) {
            pb.directory(cwd.toFile());
        }
        try {
            final Process proc = pb.start();
            try {
                proc.getOutputStream().close();
            } catch (IOException ignored) {
            }
            final String[] stdoutHolder = new String[]{""};
            final String[] stderrHolder = new String[]{""};
            Thread stdoutThread = startStreamDrainer("ai4j-git-stdout", proc.getInputStream(), stdoutHolder);
            Thread stderrThread = startStreamDrainer("ai4j-git-stderr", proc.getErrorStream(), stderrHolder);

            boolean finished = proc.waitFor(timeout, unit);
            if (!finished) {
                proc.destroyForcibly();
                try {
                    proc.waitFor(2L, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                joinQuietly(stdoutThread, 1000L);
                joinQuietly(stderrThread, 1000L);
                return new ExecResult(-1, stdoutHolder[0], "git command timed out");
            }
            joinQuietly(stdoutThread, 2000L);
            joinQuietly(stderrThread, 2000L);
            return new ExecResult(proc.exitValue(), stdoutHolder[0], stderrHolder[0]);
        } catch (Exception ex) {
            return new ExecResult(-1, "", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
    }

    private static Thread startStreamDrainer(String name, final java.io.InputStream in, final String[] holder) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    holder[0] = readStream(in);
                } catch (IOException ignored) {
                }
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void joinQuietly(Thread thread, long millis) {
        if (thread == null) {
            return;
        }
        try {
            thread.join(millis);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static String readStream(java.io.InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(line);
            }
        } finally {
            reader.close();
        }
        return sb.toString();
    }

    static final class ExecResult {
        final int exitCode;
        final String stdout;
        final String stderr;

        ExecResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout == null ? "" : stdout;
            this.stderr = stderr == null ? "" : stderr;
        }
    }
}
