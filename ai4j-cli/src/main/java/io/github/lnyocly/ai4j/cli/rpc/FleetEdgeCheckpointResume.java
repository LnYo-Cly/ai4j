package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.CheckpointRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Resumes once from the durable execution checkpoint while fencing the active claim. */
final class FleetEdgeCheckpointResume {
    interface Attempt {
        String run(String input) throws Exception;
    }

    private final ExecutionRecord claim;
    private volatile CheckpointRecord latest;
    private boolean resumed;

    FleetEdgeCheckpointResume(ExecutionRecord exec) {
        claim = exec == null ? null : exec.toBuilder().build();
    }

    // Capture only completed tool steps. Exclude model thoughts, command arguments and output.
    static void saveCompletedSteps(FleetEdgeRuntimeHooks.RuntimeState state, Map<String, Object> activity) {
        if (state == null || state.context == null || state.context.isReviewExecution()) return;
        FleetEdgeCheckpointResume owner = state.context.checkpoints;
        ExecutionRecord exec = owner.claim;
        if (exec == null || exec.getExecutionId() == null || !exec.getExecutionId().equals(activity.get("refId"))
                || !Objects.equals(exec.getTaskId(), activity.get("taskId"))) return;
        Object steps = activity.get("steps");
        if (!(steps instanceof List)) return;
        StringBuilder summary = new StringBuilder();
        for (Object raw : (List<?>) steps) {
            if (!(raw instanceof Map)) continue;
            Map<?, ?> step = (Map<?, ?>) raw;
            if (!"tool".equals(step.get("kind")) || !"completed".equals(step.get("status"))) continue;
            String name = String.valueOf(step.get("name"));
            if (!name.matches("[a-zA-Z0-9_.-]{1,64}")) {
                String kind = String.valueOf(step.get("summary"));
                name = kind.matches("read|edit|delete|move|search|execute|fetch|other") ? kind : "tool";
            }
            if (summary.length() > 0) summary.append(", ");
            summary.append(name);
        }
        if (summary.length() == 0) return;
        owner.latest = CheckpointRecord.builder().executionId(exec.getExecutionId()).taskId(exec.getTaskId())
                .checkpointId("edge:" + exec.getExecutionId() + ":" + exec.getFencingToken())
                .createdAtEpochMs(System.currentTimeMillis()).summary("Completed tools: " + summary).build();
    }

    String run(String prompt, ExecutionRecord exec, FleetEdgeWorkerRunner.ExecutionContext context,
               EdgeWorkspaceGitSupport.WorktreeResult tree, BooleanSupplier stopped,
               Supplier<Map<String, String>> binding, Attempt invoke) throws Exception {
        if (claim != null && claim.getCheckpointId() != null && !claim.getCheckpointId().trim().isEmpty()) {
            String marker = "\n\nHub checkpoint for " + claim.getExecutionId() + ": " + claim.getCheckpointId() + "\n";
            String input = claim.getInputSummary();
            int at = input == null ? -1 : input.indexOf(marker);
            if (at < 0 || !claim.getCheckpointId().equals(exec.getCheckpointId())
                    || input.substring(at + marker.length()).trim().isEmpty()) {
                throw new IllegalStateException("Missing or mismatched Hub checkpoint summary");
            }
            // A reclaimed execution is already the continuation. Never call the model cold or retry it again.
            return invoke.run(continuation(input, exec, context, tree, stopped, binding));
        }
        try {
            return invoke.run(prompt);
        } catch (Exception failure) {
            CheckpointRecord checkpoint = latest;
            if (resumed || checkpoint == null || !transportInterrupted(failure)) throw failure;
            String next;
            try {
                next = continuation(prompt + "\n\nCheckpoint " + checkpoint.getCheckpointId() + "\n"
                        + checkpoint.getSummary(), exec, context, tree, stopped, binding);
            } catch (Exception blocked) {
                failure.addSuppressed(blocked);
                throw failure;
            }
            return invoke.run(next);
        }
    }

    private String continuation(String prompt, ExecutionRecord exec, FleetEdgeWorkerRunner.ExecutionContext context,
                                EdgeWorkspaceGitSupport.WorktreeResult tree, BooleanSupplier stopped,
                                Supplier<Map<String, String>> binding) throws Exception {
        if (resumed || !eligible(exec, context, stopped) || tree == null || !tree.ok || tree.path == null
                || tree.branch == null || !Files.exists(tree.path.resolve(".git"))
                || EdgeFencingConflictSupport.hasFencedWorktreeMarker(tree.path)) {
            throw new IllegalStateException("Checkpoint worktree or execution is no longer active");
        }
        Map<String, String> saved = binding.get();
        if (saved == null || !tree.path.toString().equals(saved.get("path")) || !tree.branch.equals(saved.get("branch"))
                || !tree.branch.equals(git(tree.path, "symbolic-ref", "--short", "HEAD"))) {
            throw new IllegalStateException("Checkpoint worktree binding changed");
        }
        String status = git(tree.path, "status", "--short");
        String diff = git(tree.path, "diff", "--stat", "HEAD");
        if (status == null || diff == null) throw new IllegalStateException("Cannot read checkpoint worktree");
        long expiry;
        try {
            expiry = context.getLeaseVerifier().verifyLease(context);
        } catch (Exception probe) {
            if (FleetEdgeWorkerRunner.isFencedException(probe)) context.cancel(true, "EPOCH_FENCED on resume");
            throw probe;
        }
        if (expiry <= System.currentTimeMillis() || !eligible(exec, context, stopped)) {
            throw new IllegalStateException("Checkpoint lease no longer active");
        }
        resumed = true;
        return prompt + "\n\nResume the interrupted execution in the existing worktree on "
                + tree.branch + ". Preserve completed changes and verify the remaining work."
                + "\ngit status --short\n" + status + "\ngit diff --stat HEAD\n" + diff;
    }

    private boolean eligible(ExecutionRecord exec, FleetEdgeWorkerRunner.ExecutionContext ctx, BooleanSupplier stopped) {
        return ctx.checkpoints == this && !ctx.isReviewExecution() && !ctx.isCancelled() && !ctx.isFenced()
                && !ctx.isAuthRevoked() && !stopped.getAsBoolean() && !Thread.currentThread().isInterrupted()
                && ctx.getLeaseVerifier() != null && ctx.getLeaseExpiresAtEpochMs() > System.currentTimeMillis()
                && claim.getLeaseId() != null && !claim.getLeaseId().trim().isEmpty()
                && claim.getLeaseId().equals(exec.getLeaseId()) && claim.getFencingToken() == exec.getFencingToken()
                && claim.getExecutionId().equals(exec.getExecutionId()) && Objects.equals(claim.getTaskId(), exec.getTaskId())
                && Objects.equals(claim.getAssignedNodeId(), exec.getAssignedNodeId());
    }

    private static boolean transportInterrupted(Throwable failure) {
        if (FleetEdgeWorkerRunner.isFencedException(failure) || FleetEdgeAuthSupport.isRevocationFailure(failure)) return false;
        for (Throwable e = failure; e != null; e = e.getCause()) {
            if (e instanceof SocketTimeoutException) return true;
            if (!(e instanceof IOException) || e.getMessage() == null) continue;
            String message = e.getMessage().toLowerCase(Locale.ROOT);
            if (message.contains("stream was reset: cancel") || message.contains("connection reset")
                    || message.contains("unexpected end of stream") || message.contains("broken pipe")
                    || message.contains("closed stdout") || message.contains("process closed")
                    || message.contains("end of file") || message.contains("eof")) return true;
        }
        return false;
    }

    private static String git(Path path, String... args) {
        String[] command = new String[args.length + 1];
        command[0] = "git";
        System.arraycopy(args, 0, command, 1, args.length);
        EdgeWorkspaceGitSupport.CommandResult result = new EdgeWorkspaceGitSupport.SystemCommandRunner()
                .run(path, Arrays.asList(command), null, 15000L);
        if (result.exitCode != 0) return null;
        String output = result.output;
        return output.length() > 4096 ? output.substring(0, 4096) + "\n[truncated]" : output;
    }
}
