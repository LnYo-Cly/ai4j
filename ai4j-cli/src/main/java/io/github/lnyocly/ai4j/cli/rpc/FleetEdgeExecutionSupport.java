package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessSliceUsage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fleet Edge execution runtime collaborator extracted from {@link HarnessRuntimeOrchestrator}:
 * resolves the Hub-dispatched {@code agent.json} identity package (SDK / ACP), enforces a read-only
 * tool whitelist for Reviewer executions, provisions an isolated {@code origin/main} Git worktree
 * with per-worktree port isolation, attaches live steer/cancel + pre-edit lease fencing +
 * unattended escalation hooks, and delivers the branch as a Draft PR with truncated Diff evidence.
 */
final class FleetEdgeExecutionSupport {

    static final String ERROR_GIT_PREFLIGHT_FAILED = EdgeWorkspaceGitSupport.ERROR_PREFLIGHT;
    static final String ERROR_GIT_WORKTREE_FAILED = "GIT_WORKTREE_FAILED";
    static final String ERROR_GIT_REBASE_FAILED = "GIT_REBASE_FAILED";
    static final String ERROR_GIT_DELIVERY_FAILED = "GIT_DELIVERY_FAILED";

    private final HarnessRuntimeOrchestrator owner;
    private EdgeWorkspaceGitSupport gitSupport;

    FleetEdgeExecutionSupport(HarnessRuntimeOrchestrator owner) {
        this(owner, new EdgeWorkspaceGitSupport());
    }

    FleetEdgeExecutionSupport(HarnessRuntimeOrchestrator owner, EdgeWorkspaceGitSupport gitSupport) {
        if (owner == null) {
            throw new IllegalArgumentException("owner orchestrator is required");
        }
        this.owner = owner;
        this.gitSupport = gitSupport == null ? new EdgeWorkspaceGitSupport() : gitSupport;
    }

    void setGitSupport(EdgeWorkspaceGitSupport gitSupport) {
        if (gitSupport != null) {
            this.gitSupport = gitSupport;
        }
    }

    FleetEdgeWorkerRunner.ExecutionOutput execute(ExecutionRecord exec,
                                                   boolean useWorktree,
                                                   FleetEdgeWorkerRunner.ExecutionContext context) throws Exception {
        if (exec == null) {
            throw new IllegalArgumentException("execution record is required");
        }
        String taskId = firstText(exec.getTaskId(), exec.getExecutionId(), "fleet-task");
        String prompt = exec.getInputSummary() != null && !exec.getInputSummary().trim().isEmpty()
                ? exec.getInputSummary()
                : ("Execute claimed fleet task " + taskId + " (execution " + exec.getExecutionId() + ")");
        Path rootDir = owner.workspacePath;
        EdgeAgentIdentityPackage.AgentDispatchPlan plan = EdgeAgentIdentityPackage.resolve(
                exec, rootDir, context == null ? null : context.getAgentPackageLookup());
        boolean readOnly = plan.readOnly || (context != null && context.isReviewExecution());
        boolean useWorktreeEffective = useWorktree && !readOnly;

        Path effectiveDir = rootDir;
        EdgeWorkspaceGitSupport.WorktreeResult worktree = null;
        boolean recover = !readOnly && firstText(exec.getCheckpointId()) != null;
        if (recover && (!useWorktreeEffective || context == null)) {
            throw new IllegalStateException("Checkpoint recovery requires the original worktree and a live claim");
        }
        if (useWorktreeEffective) {
            if (!HarnessRuntimeOrchestrator.isGitRepository(rootDir)) {
                throw new IllegalStateException(ERROR_GIT_PREFLIGHT_FAILED
                        + ": workspace is not a git repository for isolated worktree delivery: "
                        + EdgeWorkspaceGitSupport.toPosixPath(rootDir.toString()));
            }
            EdgeWorkspaceGitSupport.PreflightResult preflight = gitSupport.preflightWriteTask(rootDir);
            if (!preflight.ok) {
                throw new IllegalStateException((preflight.errorCode == null ? ERROR_GIT_PREFLIGHT_FAILED : preflight.errorCode)
                        + ": " + preflight.errorMessage);
            }
            // Rework (CHANGES_REQUESTED / child execution) MUST reuse the task's existing branch
            // so it never opens a duplicate branch or duplicate PR.
            Map<String, String> existingBinding = owner.worktreeBindingStore.getBinding(taskId);
            String existingBranch = existingBinding == null ? null : firstText(existingBinding.get("branch"));
            if (recover) {
                // A recovered claim must not create a replacement tree or rebase unfinished changes.
                worktree = resumeWorktree(rootDir, exec, existingBinding);
                effectiveDir = worktree.path;
            } else {
                boolean rework = existingBranch != null || exec.getParentExecutionId() != null;
                worktree = gitSupport.createWorktreeFromOriginMain(rootDir, taskId, existingBranch);
                if (!worktree.ok) {
                    throw new IllegalStateException((worktree.errorCode == null ? ERROR_GIT_WORKTREE_FAILED : worktree.errorCode)
                            + ": " + worktree.errorMessage);
                }
                if (rework) {
                    EdgeWorkspaceGitSupport.CommandResult rebase = gitSupport.rebaseOntoOriginMain(worktree);
                    if (rebase.exitCode != 0) {
                        throw new IllegalStateException(ERROR_GIT_REBASE_FAILED + ": " + clip(rebase.output, 240));
                    }
                }
                effectiveDir = worktree.path;
                Map<String, String> binding = new LinkedHashMap<String, String>();
                binding.put("name", taskId);
                binding.put("path", effectiveDir.toString());
                binding.put("branch", worktree.branch);
                binding.put("baseSha", worktree.baseSha);
                binding.put("executionId", exec.getExecutionId());
                if (exec.getAssignedNodeId() != null) binding.put("nodeId", exec.getAssignedNodeId());
                owner.worktreeBindingStore.putBinding(taskId, binding);
            }
        } else if (readOnly) {
            Map<String, String> existing = owner.worktreeBindingStore.getBinding(taskId);
            if (existing != null && existing.get("path") != null) {
                Path wtPath = Paths.get(existing.get("path")).toAbsolutePath().normalize();
                if (Files.isDirectory(wtPath)) {
                    effectiveDir = wtPath;
                }
            }
        }

        String targetModel = firstText(exec.getTargetModel(), plan.model);
        boolean useAcp = plan.isAcp() && plan.acpCommand != null;
        if (context != null) {
            context.setRuntimeMode(useAcp ? "acp" : "sdk");
        }
        Map<String, Object> runtime = resolveRuntime(useAcp, plan, targetModel, readOnly);
        String runtimeType = String.valueOf(runtime.get("runtimeType"));
        String runtimeId = String.valueOf(runtime.get("id"));

        Map<String, Object> activity = owner.beginActivity(
                HarnessRuntimeOrchestrator.CATEGORY_WORKER,
                "fleet-edge [" + runtimeType + (worktree != null ? " · wt" : (readOnly ? " · ro" : "")) + "]",
                runtimeId, runtimeType, taskId, exec.getExecutionId(),
                "Fleet Edge Execution: " + clip(prompt, 76));
        activity.put("ledgerKey", "remote:" + firstText(exec.getScopeKey(), "fleet"));
        if (targetModel != null) {
            activity.put("targetModel", targetModel);
        }
        if (plan.agentId != null) {
            activity.put("agentId", plan.agentId);
        }
        Object cmdObj = runtime.get("command") != null ? runtime.get("command") : plan.acpCommand;
        if (cmdObj != null && !String.valueOf(cmdObj).trim().isEmpty()) {
            activity.put("command", String.valueOf(cmdObj).trim());
        }
        if (runtime.get("clientKind") != null) {
            activity.put("clientKind", runtime.get("clientKind"));
        }
        activity.put("identityPlan", plan.toMap());

        final HarnessCommandGateway gateway = owner.controlPlane == null ? null : owner.controlPlane.getGateway();
        final String activityId = String.valueOf(activity.get("id"));
        final LocalWorkerRuntimeSupport.ActiveWorkerHandle handle = owner.workerRuntimeSupport.registerActiveWorker(
                activityId, taskId, exec, runtimeId,
                effectiveDir.toString(), worktree == null ? null : worktree.branch,
                owner.worktreeBindingStore, gateway);
        if (context != null) {
            context.registerCancelCallback(new Runnable() {
                @Override
                public void run() {
                    handle.markCancelled();
                }
            });
        }
        if (context != null && (context.isAuthRevoked() || context.isFenced() || context.isCancelled())) {
            owner.workerRuntimeSupport.unregisterActiveWorker(handle, owner.worktreeBindingStore);
            owner.finishActivity(activity, "cancelled", 0L, null,
                    context.getCancellationReason() == null ? "cancelled before start" : context.getCancellationReason());
            throw new IllegalStateException("Execution cancelled before start: " + context.getCancellationReason());
        }

        FleetEdgeRuntimeHooks.RuntimeState previousHooks = FleetEdgeRuntimeHooks.begin(
                context, plan, gateway, taskId, exec.getScopeKey(), effectiveDir);
        Map<String, String> previousEnv = EdgeExecutionEnvironment.begin(worktree == null ? null : worktree.env);
        long started = System.currentTimeMillis();
        try {
            String sys = buildSystemPrompt(taskId, exec, plan, readOnly, worktree);
            final Path workingDir = effectiveDir;
            FleetEdgeCheckpointResume.Attempt invoke = input -> useAcp
                    ? owner.invokeAcpRuntime(runtime, sys + "\n\n" + input, activity, workingDir, handle)
                    : owner.invokeRuntime(runtime, sys, input, activity, true, readOnly, workingDir,
                            readOnly ? HarnessRuntimeOrchestrator.DEFAULT_REVIEW_MAX_STEPS
                                    : HarnessRuntimeOrchestrator.DEFAULT_CODING_MAX_STEPS, handle);
            String output = context == null || worktree == null ? invoke.run(prompt)
                    : context.checkpoints.run(prompt, exec, context, worktree, handle::isCancelled,
                            () -> owner.worktreeBindingStore.getBinding(taskId), invoke);
            long elapsed = System.currentTimeMillis() - started;

            if ((context != null && context.isFenced()) || handle.isCancelled()) {
                owner.finishActivity(activity, "cancelled", elapsed, null, "Fenced/cancelled; local workspace preserved");
                throw new IllegalStateException("Execution fenced or cancelled before delivery; local worktree preserved");
            }

            Map<String, Object> meta = new LinkedHashMap<String, Object>();
            meta.put("durationMs", elapsed);
            meta.put("executionKind", exec.normalizedExecutionKind());
            meta.put("agentId", plan.agentId);
            meta.put("identityPlan", plan.toMap());
            meta.put("readOnly", Boolean.valueOf(readOnly));
            if (worktree != null) {
                meta.put("worktreeBranch", worktree.branch);
                meta.put("worktreePath", EdgeWorkspaceGitSupport.toPosixPath(effectiveDir.toString()));
                meta.put("baseSha", worktree.baseSha);
                meta.put("execPortBase", Integer.valueOf(worktree.portBase));
                meta.put("execEnv", new LinkedHashMap<String, String>(worktree.env));
            }
            Map<String, Object> diffInfo = HarnessRuntimeOrchestrator.captureGitDiff(effectiveDir);
            if (diffInfo != null && Boolean.TRUE.equals(diffInfo.get("hasChanges"))) {
                meta.put("gitDiffStat", diffInfo.get("stat"));
                meta.put("changedFiles", diffInfo.get("files"));
                activity.put("gitDiffStat", diffInfo.get("stat"));
            }

            if (worktree != null) {
                String subject = deliverySubject(taskId, plan.metadata);
                EdgeWorkspaceGitSupport.DeliveryRequest request = new EdgeWorkspaceGitSupport.DeliveryRequest()
                        .branch(worktree.branch)
                        .baseRef("origin/main")
                        .baseSha(worktree.baseSha)
                        .rebaseLease(worktree.rebaseLease)
                        .title(subject)
                        .body(normalizeBody(output, exec, taskId))
                        .commitMessage(subject)
                        .createPr("true");
                EdgeWorkspaceGitSupport.DeliveryResult delivery = gitSupport.deliverBranchAndDraftPr(effectiveDir, request);
                Map<String, Object> deliveryMap = new LinkedHashMap<String, Object>(delivery.toMap());
                // N4: Keep raw diff text solely in evidence/artifact upload, not in outcome metadata,
                // so test fixtures inside diffs do not trigger false-positive ZERO_CREDENTIAL_VIOLATION.
                deliveryMap.remove("diff");
                if (delivery.diff != null) {
                    Map<String, Object> diffSummary = new LinkedHashMap<String, Object>();
                    diffSummary.put("truncated", Boolean.valueOf(delivery.diff.truncated));
                    if (delivery.diff.truncatedReason != null) diffSummary.put("truncatedReason", delivery.diff.truncatedReason);
                    diffSummary.put("lineCount", Integer.valueOf(delivery.diff.lineCount));
                    diffSummary.put("byteLength", Long.valueOf(delivery.diff.byteLength));
                    diffSummary.put("textFileCount", Integer.valueOf(delivery.diff.textFileCount));
                    diffSummary.put("binaryFileCount", Integer.valueOf(delivery.diff.binaryFileCount));
                    deliveryMap.put("diffSummary", diffSummary);
                }
                meta.put("gitDelivery", deliveryMap);
                if (delivery.headSha != null) meta.put("headCommitSha", delivery.headSha);
                if (delivery.prUrl != null) meta.put("prUrl", delivery.prUrl);
                if (delivery.mergeStateStatus != null) meta.put("mergeStateStatus", delivery.mergeStateStatus);
                meta.put("ciStatus", delivery.ciStatus);
                Map<String, Object> evidence = new LinkedHashMap<String, Object>();
                evidence.put("branch", delivery.branch);
                evidence.put("baseRef", delivery.baseRef);
                evidence.put("baseSha", delivery.baseSha);
                if (delivery.headSha != null) evidence.put("headCommitSha", delivery.headSha);
                if (delivery.prUrl != null) evidence.put("prUrl", delivery.prUrl);
                if (delivery.mergeStateStatus != null) evidence.put("mergeStateStatus", delivery.mergeStateStatus);
                evidence.put("ciStatus", delivery.ciStatus);
                evidence.put("checks", delivery.checks);
                evidence.put("truncated", Boolean.valueOf(delivery.diff != null && delivery.diff.truncated));
                if (delivery.diff != null) {
                    evidence.put("diff", delivery.diff.toMap());
                }
                if (context != null) {
                    context.reportEvidence("edge-git-delivery:" + exec.getExecutionId(), evidence);
                    Map<String, Object> progressMeta = new LinkedHashMap<String, Object>();
                    progressMeta.put("branch", delivery.branch);
                    if (delivery.prUrl != null) progressMeta.put("prUrl", delivery.prUrl);
                    if (delivery.headSha != null) progressMeta.put("headCommitSha", delivery.headSha);
                    if (delivery.mergeStateStatus != null) progressMeta.put("mergeStateStatus", delivery.mergeStateStatus);
                    progressMeta.put("ciStatus", delivery.ciStatus);
                    context.reportProgress("milestone",
                            delivery.prUrl != null ? "Draft PR delivered: " + delivery.prUrl
                                    : "Branch pushed: " + delivery.branch, progressMeta);
                }
                if (!delivery.ok()) {
                    owner.finishActivity(activity, "failed", elapsed, output,
                            delivery.errorCode + ": " + delivery.errorMessage);
                    throw new IllegalStateException((delivery.errorCode == null ? ERROR_GIT_DELIVERY_FAILED
                            : delivery.errorCode) + ": " + delivery.errorMessage);
                }
                Map<String, Object> worktreeGc = gitSupport.gcWorktreeIfSafe(rootDir, effectiveDir, "DONE",
                        context != null && (context.isFenced() || context.isAuthRevoked()));
                meta.put("worktreeGc", worktreeGc);
            } else if (diffInfo != null && Boolean.TRUE.equals(diffInfo.get("hasChanges")) && context != null) {
                Map<String, Object> diffEvidence = new LinkedHashMap<String, Object>();
                diffEvidence.put("diffStat", diffInfo.get("stat"));
                diffEvidence.put("changedFiles", diffInfo.get("files"));
                diffEvidence.put("preview", diffInfo.get("preview"));
                context.reportEvidence("edge-diff:" + exec.getExecutionId(), diffEvidence);
            }

            owner.finishActivity(activity, "completed", elapsed, output, null);
            HarnessSliceUsage usage = null;
            return new FleetEdgeWorkerRunner.ExecutionOutput(output, clip(output, 240), meta, usage);
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - started;
            String status = activity.get("status") != null && "failed".equals(activity.get("status"))
                    ? "failed" : (context != null && (context.isFenced() || context.isCancelled())
                    ? "cancelled" : "failed");
            if (!"failed".equals(activity.get("status")) && !"completed".equals(activity.get("status"))) {
                owner.finishActivity(activity, status, elapsed, null, safeErr(ex));
            }
            if (worktree != null && context != null
                    && (context.isFenced() || context.isAuthRevoked() || context.isCancelled())) {
                boolean fenced = context.isFenced() || context.isAuthRevoked();
                gitSupport.gcWorktreeIfSafe(rootDir, effectiveDir, "CANCELLED", fenced);
            }
            throw ex;
        } finally {
            if (worktree != null && context != null && (context.isFenced() || context.isAuthRevoked())) {
                EdgeFencingConflictSupport.writeFencedWorktreeMarker(effectiveDir, taskId,
                        exec.getExecutionId(), context.getCancellationReason(), System.currentTimeMillis());
            }
            EdgeExecutionEnvironment.end(previousEnv);
            FleetEdgeRuntimeHooks.end(previousHooks);
            owner.workerRuntimeSupport.unregisterActiveWorker(handle, owner.worktreeBindingStore);
        }
    }

    static EdgeWorkspaceGitSupport.WorktreeResult resumeWorktree(Path root, ExecutionRecord exec,
                                                                  Map<String, String> binding) {
        if (binding == null || firstText(binding.get("path")) == null || firstText(binding.get("branch")) == null
                || (binding.containsKey("executionId") && !exec.getExecutionId().equals(binding.get("executionId")))
                || (binding.containsKey("nodeId") && !binding.get("nodeId").equals(exec.getAssignedNodeId()))) {
            throw new IllegalStateException("Missing or reassigned checkpoint worktree binding");
        }
        Path path = Paths.get(binding.get("path")).toAbsolutePath().normalize();
        String branch = binding.get("branch");
        if (!root.resolve(".worktrees").toAbsolutePath().normalize().equals(path.getParent())
                || "main".equals(branch) || "master".equals(branch)
                || !Files.exists(path.resolve(".git")) || EdgeFencingConflictSupport.hasFencedWorktreeMarker(path)) {
            throw new IllegalStateException("Checkpoint worktree unavailable or fenced");
        }
        int portBase = EdgeWorkspaceGitSupport.resolvePortBase(null, path.getFileName().toString());
        return new EdgeWorkspaceGitSupport.WorktreeResult(true, null, null, path, branch, "origin/main",
                binding.get("baseSha"), portBase, EdgeWorkspaceGitSupport.withPortEnv(null, portBase));
    }

    private Map<String, Object> resolveRuntime(boolean useAcp,
                                               EdgeAgentIdentityPackage.AgentDispatchPlan plan,
                                               String targetModel,
                                               boolean readOnly) {
        if (useAcp) {
            Map<String, Object> rt = new LinkedHashMap<String, Object>();
            rt.put("id", "edge-acp:" + firstText(plan.agentId, "acp"));
            rt.put("runtimeType", HarnessRuntimeOrchestrator.RUNTIME_ACP);
            rt.put("command", plan.acpCommand);
            rt.put("args", new ArrayList<String>(plan.acpArgs));
            if (plan.model != null) rt.put("model", plan.model);
            Object isolation = plan.metadata.get("isolationMode");
            // Local subscription/OAuth ACP CLIs (kimi, claude, codex, gemini) store auth under host HOME;
            // default Hub-dispatched ACP packages to shared unless explicitly overridden.
            rt.put("isolationMode", isolation != null ? isolation : AcpProcessIsolationSupport.MODE_SHARED);
            Object permMode = plan.metadata.get("permissionMode");
            // Read-only reviewers must stay read-only regardless of metadata; unattended isolated-worktree
            // coding executions default to bypass so git/test/da commands are not auto-cancelled.
            rt.put("permissionMode", readOnly ? "read-only" : (permMode != null ? permMode : "bypass"));
            return rt;
        }
        String runtimeId = (targetModel != null
                || ProviderProfileRuntimeResolver.hasWorkerWhitelist(owner.runtimeInstances)
                || owner.projectPolicy.isChannelRestricted()) ? "auto" : "sdk-default";
        Map<String, Object> rt = new LinkedHashMap<String, Object>(
                owner.resolveRuntimeForDispatch(runtimeId, null, targetModel));
        if (readOnly && HarnessRuntimeOrchestrator.RUNTIME_ACP.equalsIgnoreCase(String.valueOf(rt.get("runtimeType")))) {
            rt = new LinkedHashMap<String, Object>(owner.resolveRuntimeForDispatch("sdk-default", null, targetModel));
        }
        if (HarnessRuntimeOrchestrator.RUNTIME_ACP.equalsIgnoreCase(String.valueOf(rt.get("runtimeType")))) {
            Object permMode = plan.metadata.get("permissionMode");
            if (readOnly) {
                rt.put("permissionMode", "read-only");
            } else if (permMode != null && !String.valueOf(permMode).trim().isEmpty()) {
                rt.put("permissionMode", permMode);
            } else if (rt.get("permissionMode") == null || String.valueOf(rt.get("permissionMode")).trim().isEmpty()) {
                rt.put("permissionMode", "bypass");
            }
        }
        if (targetModel != null && RuntimePoolFailureClassifier.isBuiltin(rt)) {
            rt.put("model", targetModel);
        }
        return rt;
    }

    private static String buildSystemPrompt(String taskId,
                                            ExecutionRecord exec,
                                            EdgeAgentIdentityPackage.AgentDispatchPlan plan,
                                            boolean readOnly,
                                            EdgeWorkspaceGitSupport.WorktreeResult worktree) {
        StringBuilder sb = new StringBuilder();
        if (plan.systemPrompt != null && !plan.systemPrompt.trim().isEmpty()) {
            sb.append(plan.systemPrompt.trim()).append("\n\n");
        }
        sb.append("You are a Fleet Edge ").append(readOnly ? "read-only Reviewer" : "CodingAgent")
                .append(" executing claimed Execution `").append(exec.getExecutionId())
                .append("` for Task `").append(taskId).append("`")
                .append(plan.agentId == null ? "" : (" as agent `" + plan.agentId + "`"))
                .append(". ");
        if (readOnly) {
            sb.append("Read-only mode: you may only use read-only tools and must never modify files. ");
        }
        if (worktree != null && worktree.path != null) {
            sb.append("Work in isolated worktree `").append(EdgeWorkspaceGitSupport.toPosixPath(worktree.path.toString()))
                    .append("` on branch `").append(worktree.branch).append("` (base origin/main). ");
        }
        sb.append("Execution discipline: (1) inspect with glob/grep/read in parallel batches instead of serial bash cat/sed/grep; ")
                .append("(2) when a relevant skill (e.g. do-anything) is listed in available skills, read its SKILL.md on demand instead of dumping large CLI schemas; ")
                .append("(3) once the current code state and root cause are confirmed, stop repetitive git-history exploration and move directly to verification, minimal edits, and a concise evidence-backed report.");
        return sb.toString();
    }

    private static String normalizeBody(String output, ExecutionRecord exec, String taskId) {
        StringBuilder sb = new StringBuilder();
        sb.append("Automated Edge delivery for task `").append(taskId).append("`");
        if (exec.getScopeKey() != null) {
            sb.append(" (scope `").append(exec.getScopeKey()).append("`)");
        }
        sb.append(".\n\n");
        if (output != null && !output.trim().isEmpty()) {
            String clean = EdgeWorkspaceGitSupport.normalizeLineEndings(output.trim());
            sb.append(clean.length() > 4000 ? clean.substring(0, 4000) + "..." : clean);
        }
        return sb.toString();
    }

    static String deliverySubject(String taskId, Map<String, Object> metadata) {
        Object message = metadata.get("commitMessage");
        if (message instanceof String && !((String) message).trim().isEmpty()) {
            return ((String) message).trim().split("\r?\n", 2)[0];
        }
        Object title = metadata.get("taskTitle");
        String summary = title instanceof String ? ((String) title).trim().split("\r?\n", 2)[0] : "";
        return "feat(edge): " + (summary.isEmpty() ? "交付任务 " + taskId : summary);
    }

    private static String firstText(String... values) {
        for (String v : values) {
            if (v != null) {
                String t = v.trim();
                if (!t.isEmpty()) return t;
            }
        }
        return null;
    }

    private static String clip(String text, int max) {
        if (text == null) return "";
        String clean = text.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "...";
    }

    private static String safeErr(Throwable ex) {
        return ex == null ? "unknown error"
                : (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
    }
}
