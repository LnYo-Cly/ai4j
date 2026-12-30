package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.CheckpointRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;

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
    private volatile HarnessCommandGateway gateway;
    private boolean resumed;

    FleetEdgeCheckpointResume(ExecutionRecord exec) {
        claim = exec == null ? null : exec.toBuilder().build();
    }

    void attachGateway(HarnessCommandGateway gateway) {
        this.gateway = gateway;
        loadDurableCheckpoint(claim);
    }

    void attachCheckpoint(CheckpointRecord checkpoint) {
        if (checkpoint == null || claim == null || !Objects.equals(claim.getExecutionId(), checkpoint.getExecutionId())) return;
        latest = checkpoint.copy();
    }

    private void loadDurableCheckpoint(ExecutionRecord exec) {
        HarnessCommandGateway current = gateway;
        String checkpointId = exec == null ? null : exec.getCheckpointId();
        if (current == null || checkpointId == null || checkpointId.trim().isEmpty()) return;
        CheckpointRecord checkpoint = current.getCheckpoint(checkpointId);
        if (checkpoint != null) attachCheckpoint(checkpoint);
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
        if (summary.length() == 0 || owner.latest != null) return;
        owner.latest = CheckpointRecord.builder().executionId(exec.getExecutionId()).taskId(exec.getTaskId())
                .checkpointId("edge:" + exec.getExecutionId() + ":" + exec.getFencingToken())
                .createdAtEpochMs(System.currentTimeMillis()).summary("Completed tools: " + summary).build();
    }

    String run(String prompt, ExecutionRecord exec, FleetEdgeWorkerRunner.ExecutionContext context,
               EdgeWorkspaceGitSupport.WorktreeResult tree, BooleanSupplier stopped,
               Supplier<Map<String, String>> binding, Attempt invoke) throws Exception {
        try {
            loadDurableCheckpoint(exec);
            return invoke.run(prompt);
        } catch (Exception failure) {
            CheckpointRecord checkpoint = latest;
            if (resumed || checkpoint == null || !transportInterrupted(failure)
                    || !eligible(exec, context, stopped) || !tree.ok || tree.path == null || tree.branch == null
                    || !Files.isDirectory(tree.path) || !Files.exists(tree.path.resolve(".git"))
                    || EdgeFencingConflictSupport.hasFencedWorktreeMarker(tree.path)) throw failure;
            Map<String, String> saved = binding.get();
            if (saved == null || !tree.path.toString().equals(saved.get("path")) || !tree.branch.equals(saved.get("branch"))
                    || !tree.branch.equals(git(tree.path, "symbolic-ref", "--short", "HEAD"))) throw failure;
            String status = git(tree.path, "status", "--short");
            String diff = git(tree.path, "diff", "--stat", "HEAD");
            if (status == null || diff == null) throw failure;
            long expiry;
            try {
                // Always ask the Hub, even when a recent periodic heartbeat is still cached.
                expiry = context.getLeaseVerifier().verifyLease(context);
            } catch (Exception probe) {
                if (FleetEdgeWorkerRunner.isFencedException(probe)) context.cancel(true, "EPOCH_FENCED on resume");
                failure.addSuppressed(probe);
                throw failure;
            }
            if (expiry <= System.currentTimeMillis() || !eligible(exec, context, stopped)) throw failure;
            resumed = true;
            String continuation = prompt + "\n\nResume the interrupted execution in the existing worktree on "
                    + tree.branch + ". Preserve completed changes and verify the remaining work."
                    + "\nCheckpoint " + checkpoint.getCheckpointId() + "\n" + checkpoint.getSummary()
                    + "\ngit status --short\n" + status + "\ngit diff --stat HEAD\n" + diff;
            return invoke.run(continuation);
        }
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
