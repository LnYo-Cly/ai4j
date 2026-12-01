package io.github.lnyocly.ai4j.cli.rpc;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Git worktree isolation tools ({@code enter_worktree}, {@code exit_worktree}) enabling
 * isolated branch/worktree execution under {@code <workspace>/.worktrees/<name>}.
 */
final class WorktreeToolsExecutor {

    private final Path workspacePath;

    WorktreeToolsExecutor(Path workspacePath) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
    }

    Map<String, Object> enterWorktree(String rawName, String branchName) throws IOException, InterruptedException {
        String safeName = sanitizeSegment(rawName == null || rawName.trim().isEmpty()
                ? "wt-" + System.currentTimeMillis()
                : rawName.trim());
        Path worktreesRoot = workspacePath.resolve(".worktrees");
        Files.createDirectories(worktreesRoot);
        Path targetDir = worktreesRoot.resolve(safeName).toAbsolutePath().normalize();
        if (!targetDir.startsWith(worktreesRoot)) {
            throw new IllegalArgumentException("Invalid worktree name: " + rawName);
        }
        String branch = (branchName == null || branchName.trim().isEmpty())
                ? "worktree/" + safeName
                : branchName.trim();

        List<String> cmd = new ArrayList<String>();
        cmd.add("git");
        cmd.add("worktree");
        cmd.add("add");
        cmd.add("-b");
        cmd.add(branch);
        cmd.add(targetDir.toString());
        CommandOut out = runGit(cmd);
        if (out.exitCode != 0) {
            // Retry attaching to existing branch if branch already exists
            List<String> fallback = new ArrayList<String>();
            fallback.add("git");
            fallback.add("worktree");
            fallback.add("add");
            fallback.add(targetDir.toString());
            fallback.add(branch);
            out = runGit(fallback);
            if (out.exitCode != 0) {
                throw new IllegalStateException("git worktree add failed: " + out.output);
            }
        }
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("ok", Boolean.TRUE);
        res.put("name", safeName);
        res.put("branch", branch);
        res.put("path", targetDir.toString());
        res.put("output", out.output);
        return res;
    }

    Map<String, Object> exitWorktree(String rawPathOrName, boolean force, boolean deleteBranch, String branchName)
            throws IOException, InterruptedException {
        if (rawPathOrName == null || rawPathOrName.trim().isEmpty()) {
            throw new IllegalArgumentException("path or name is required");
        }
        Path worktreesRoot = workspacePath.resolve(".worktrees").toAbsolutePath().normalize();
        Path candidate = Paths.get(rawPathOrName.trim());
        Path target = candidate.isAbsolute()
                ? candidate.normalize()
                : worktreesRoot.resolve(sanitizeSegment(rawPathOrName.trim())).normalize();
        if (!target.startsWith(worktreesRoot)) {
            throw new IllegalArgumentException("Refusing to remove worktree outside .worktrees/: " + target);
        }

        List<String> cmd = new ArrayList<String>();
        cmd.add("git");
        cmd.add("worktree");
        cmd.add("remove");
        if (force) {
            cmd.add("--force");
        }
        cmd.add(target.toString());
        CommandOut out = runGit(cmd);
        if (out.exitCode != 0) {
            throw new IllegalStateException("git worktree remove failed: " + out.output);
        }

        String branchOutput = null;
        if (deleteBranch && branchName != null && !branchName.trim().isEmpty()) {
            List<String> delCmd = new ArrayList<String>();
            delCmd.add("git");
            delCmd.add("branch");
            delCmd.add(force ? "-D" : "-d");
            delCmd.add(branchName.trim());
            branchOutput = runGit(delCmd).output;
        }

        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("ok", Boolean.TRUE);
        res.put("removedPath", target.toString());
        res.put("output", out.output);
        if (branchOutput != null) {
            res.put("branchOutput", branchOutput);
        }
        return res;
    }

    private CommandOut runGit(List<String> command) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workspacePath.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(line);
            }
        }
        boolean finished = p.waitFor(30L, TimeUnit.SECONDS);
        if (!finished) {
            p.destroyForcibly();
            return new CommandOut(-1, "git command timed out");
        }
        return new CommandOut(p.exitValue(), sb.toString().trim());
    }

    private static String sanitizeSegment(String raw) {
        String cleaned = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-");
        cleaned = cleaned.replaceAll("^-+|-+$", "");
        return cleaned.isEmpty() ? "worktree" : cleaned;
    }

    private static final class CommandOut {
        final int exitCode;
        final String output;

        CommandOut(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }
}
