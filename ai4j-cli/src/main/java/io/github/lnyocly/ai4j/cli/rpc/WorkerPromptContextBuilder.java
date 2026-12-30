package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.EscalationStatus;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.ReviewRecord;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Assembles rich Worker / Rework prompts and registers read Facts &amp; Decisions into the
 * execution's {@code ReadSet} (DEF-RT-03, DEF-RT-04, DEF-RT-06, DEF-OPS-03).
 */
final class WorkerPromptContextBuilder {

    private static final Logger LOG = Logger.getLogger(WorkerPromptContextBuilder.class.getName());

    private WorkerPromptContextBuilder() {
    }

    static String buildWorkerPrompt(HarnessCommandGateway gateway,
                                    String scopeKey,
                                    TaskRecord task,
                                    String executionId,
                                    String instructions,
                                    String worktreePath,
                                    String worktreeBranch,
                                    String verifyCommand,
                                    Map<String, String> lastVerifyFailuresByTask,
                                    HarnessActor workerActor) {
        StringBuilder sb = new StringBuilder();
        sb.append("Task Title: ").append(task == null ? "" : nullToEmpty(task.getTitle()))
                .append("\nTask Goal: ").append(task == null ? "" : nullToEmpty(task.getGoal()));
        if (worktreePath != null) {
            sb.append("\nIsolated Worktree: ").append(worktreePath).append(" (branch: ").append(worktreeBranch).append(")");
        }
        if (verifyCommand != null) {
            sb.append("\nPost-Delivery Verification Command: ").append(verifyCommand);
        }
        sb.append("\nDelegation Packet:\n").append(nullToEmpty(instructions));

        if (gateway == null || task == null) {
            return sb.toString();
        }
        String taskId = task.getTaskId();
        boolean canRecordReadSet = isActiveForReadSet(gateway, executionId);

        appendActiveDecisions(sb, gateway, scopeKey, executionId, canRecordReadSet, workerActor);
        appendVerifiedFacts(sb, gateway, scopeKey, taskId, executionId, canRecordReadSet, workerActor);
        appendAnsweredEscalations(sb, gateway, scopeKey, taskId);
        appendPriorReviewFindings(sb, gateway, taskId);
        appendPriorVerifyFailure(sb, gateway, scopeKey, taskId, lastVerifyFailuresByTask);

        return sb.toString();
    }

    private static void appendActiveDecisions(StringBuilder sb,
                                              HarnessCommandGateway gateway,
                                              String scopeKey,
                                              String executionId,
                                              boolean canRecordReadSet,
                                              HarnessActor workerActor) {
        List<DecisionRecord> decisions = gateway.listDecisionsInScope(scopeKey);
        StringBuilder decSection = new StringBuilder();
        int decCount = 0;
        for (DecisionRecord d : decisions) {
            if (d == null || d.getStatus() != DecisionStatus.ACCEPTED) {
                continue;
            }
            if (decCount >= 10) {
                break;
            }
            decSection.append("- [").append(d.getDecisionId()).append("] ")
                    .append(nullToEmpty(d.getQuestion())).append(" => Chosen: `")
                    .append(nullToEmpty(d.getChosenOption())).append("`");
            if (d.getRationale() != null && !d.getRationale().trim().isEmpty()) {
                decSection.append(" (Rationale: ").append(clip(d.getRationale(), 180)).append(")");
            }
            if (d.getRejected() != null && !d.getRejected().isEmpty()) {
                decSection.append(" | Red Lines / Why-Not: ").append(joinList(d.getRejected(), "; "));
            }
            decSection.append("\n");
            if (canRecordReadSet && d.getDecisionId() != null) {
                try {
                    gateway.recordDecisionRead(executionId, d.getDecisionId(), workerActor);
                } catch (RuntimeException ex) {
                    LOG.log(Level.FINE, "Could not record decision read " + d.getDecisionId(), ex);
                }
            }
            decCount++;
        }
        if (decSection.length() > 0) {
            sb.append("\n\n## Active Decisions & Red Lines (whyNot)\n").append(decSection);
        }
    }

    private static void appendVerifiedFacts(StringBuilder sb,
                                            HarnessCommandGateway gateway,
                                            String scopeKey,
                                            String taskId,
                                            String executionId,
                                            boolean canRecordReadSet,
                                            HarnessActor workerActor) {
        List<FactRecord> facts = gateway.listFactsInScope(scopeKey);
        StringBuilder factSection = new StringBuilder();
        int factCount = 0;
        for (FactRecord f : facts) {
            if (f == null || !f.isValid()) {
                continue;
            }
            boolean sameTask = taskId != null && taskId.equals(f.getTaskId());
            if (!sameTask && factCount >= 8) {
                continue;
            }
            if (factCount >= 14) {
                break;
            }
            factSection.append("- [").append(f.getFactId()).append("] ").append(nullToEmpty(f.getStatement()));
            if (f.getSource() != null && !f.getSource().trim().isEmpty()) {
                factSection.append(" (source: `").append(f.getSource().trim()).append("`)");
            }
            factSection.append("\n");
            if (canRecordReadSet && f.getFactId() != null) {
                try {
                    gateway.recordFactRead(executionId, f.getFactId(), workerActor);
                } catch (RuntimeException ex) {
                    LOG.log(Level.FINE, "Could not record fact read " + f.getFactId(), ex);
                }
            }
            factCount++;
        }
        if (factSection.length() > 0) {
            sb.append("\n\n## Verified Facts\n").append(factSection);
        }
    }

    private static void appendAnsweredEscalations(StringBuilder sb,
                                                  HarnessCommandGateway gateway,
                                                  String scopeKey,
                                                  String taskId) {
        List<EscalationRecord> escalations = gateway.listEscalations(scopeKey);
        StringBuilder escSection = new StringBuilder();
        for (EscalationRecord e : escalations) {
            if (e == null || taskId == null || !taskId.equals(e.getTaskId())) {
                continue;
            }
            if (e.getStatus() != EscalationStatus.ANSWERED && e.getStatus() != EscalationStatus.RESOLVED) {
                continue;
            }
            escSection.append("- Question: ").append(nullToEmpty(e.getQuestion()));
            if (e.getSelectedOption() != null && !e.getSelectedOption().trim().isEmpty()) {
                escSection.append(" | Selected Option: `").append(e.getSelectedOption().trim()).append("`");
            }
            if (e.getAnswer() != null && !e.getAnswer().trim().isEmpty()) {
                escSection.append(" | Ruling: ").append(clip(e.getAnswer(), 300));
            }
            if (e.getRulingRationale() != null && !e.getRulingRationale().trim().isEmpty()) {
                escSection.append(" | Rationale: ").append(clip(e.getRulingRationale(), 200));
            }
            escSection.append("\n");
        }
        if (escSection.length() > 0) {
            sb.append("\n\n## Resolved Human Escalations\n").append(escSection);
        }
    }

    private static void appendPriorReviewFindings(StringBuilder sb,
                                                  HarnessCommandGateway gateway,
                                                  String taskId) {
        HarnessState state = gateway.getState();
        StringBuilder reviewSection = new StringBuilder();
        if (state != null && state.getSubmissions() != null && taskId != null) {
            for (SubmissionRecord sub : state.getSubmissions().values()) {
                if (sub == null || !taskId.equals(sub.getTaskId())) {
                    continue;
                }
                List<ExecutionReviewRecord> execReviews = gateway.listExecutionReviews(sub.getSubmissionId());
                for (ExecutionReviewRecord er : execReviews) {
                    if (er == null) {
                        continue;
                    }
                    reviewSection.append("- ExecutionReview [").append(er.getVerdict()).append("]: ")
                            .append(clip(er.getFindingsSummary(), 320));
                    if (er.getRationale() != null && !er.getRationale().equals(er.getFindingsSummary())) {
                        reviewSection.append(" | Rationale: ").append(clip(er.getRationale(), 240));
                    }
                    reviewSection.append("\n");
                    if (er.getFindings() != null) {
                        for (ReviewFinding rf : er.getFindings()) {
                            if (rf == null) {
                                continue;
                            }
                            reviewSection.append("  * [").append(rf.getSeverity())
                                    .append(rf.isBlocking() ? "/BLOCKING" : "/NOTE").append("] ")
                                    .append(nullToEmpty(rf.getSummary()));
                            if (rf.getLocation() != null && !rf.getLocation().trim().isEmpty()) {
                                reviewSection.append(" @ `").append(rf.getLocation().trim()).append("`");
                            }
                            reviewSection.append("\n");
                        }
                    }
                }
            }
            if (state.getReviews() != null) {
                for (ReviewRecord rr : state.getReviews().values()) {
                    if (rr == null || !taskId.equals(rr.getTaskId())) {
                        continue;
                    }
                    reviewSection.append("- Review [").append(rr.getVerdict()).append("]: ")
                            .append(clip(rr.getFindings(), 320));
                    if (rr.getRationale() != null && !rr.getRationale().equals(rr.getFindings())) {
                        reviewSection.append(" | Rationale: ").append(clip(rr.getRationale(), 240));
                    }
                    reviewSection.append("\n");
                }
            }
        }
        if (reviewSection.length() > 0) {
            sb.append("\n\n## Prior Review Blocking Findings (MUST FIX)\n").append(reviewSection);
        }
    }

    private static void appendPriorVerifyFailure(StringBuilder sb,
                                                 HarnessCommandGateway gateway,
                                                 String scopeKey,
                                                 String taskId,
                                                 Map<String, String> lastVerifyFailuresByTask) {
        String verifyFailure = (taskId == null || lastVerifyFailuresByTask == null)
                ? null : lastVerifyFailuresByTask.get(taskId);
        if (verifyFailure == null && taskId != null) {
            List<EvidenceRecord> evs = gateway.listEvidenceInScope(scopeKey);
            for (int i = evs.size() - 1; i >= 0; i--) {
                EvidenceRecord ev = evs.get(i);
                if (ev != null && taskId.equals(ev.getTaskId()) && "verify-command".equals(ev.getKind())
                        && ev.getSummary() != null && ev.getSummary().startsWith("[EXIT ")
                        && !ev.getSummary().startsWith("[EXIT 0]")) {
                    verifyFailure = ev.getSummary();
                    break;
                }
            }
        }
        if (verifyFailure != null && !verifyFailure.trim().isEmpty()) {
            sb.append("\n\n## Prior Verification Failure Output (FIX BEFORE RE-SUBMIT)\n")
                    .append(verifyFailure.trim()).append("\n");
        }
    }

    static List<String> defaultUserSkillDirectories() {
        List<String> dirs = new java.util.ArrayList<String>();
        String home = System.getProperty("user.home");
        if (home != null && !home.trim().isEmpty()) {
            java.nio.file.Path homePath = java.nio.file.Paths.get(home);
            for (String rel : new String[]{".agents/skills", ".ai4j/skills", ".claude/skills"}) {
                java.nio.file.Path p = homePath.resolve(rel).toAbsolutePath().normalize();
                if (java.nio.file.Files.isDirectory(p)) dirs.add(p.toString());
            }
        }
        return dirs;
    }

    static List<Object> buildCeoTools() {
        return Collections.unmodifiableList(Arrays.<Object>asList(
                buildTeamRunTool(),
                buildDispatchWorkerTool(),
                buildWorkerWaitTool(),
                buildWorktreeMergeTool(),
                buildDispatchReviewerTool(),
                buildAgentPackageManageTool(),
                buildRuntimeManageTool()
        ));
    }

    private static Tool buildRuntimeManageTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("operation", new Tool.Function.Property("string", "Operation: list, create, update, remove, probe, or reset_circuit. create is idempotent: repeating the same id, or the same ACP preset kind + isolation mode + name + Base URL, returns the existing instance with existed=true instead of a duplicate; use update to change an existing instance.", null, null));
        props.put("id", new Tool.Function.Property("string", "Runtime instance id (e.g. kimi-acp, claude-acp, codex-acp)", null, null));
        props.put("name", new Tool.Function.Property("string", "Display name for the runtime instance", null, null));
        props.put("runtimeType", new Tool.Function.Property("string", "Runtime type: acp, ai4j-sdk, or a2a", null, null));
        props.put("command", new Tool.Function.Property("string", "Optional ACP CLI command (e.g. kimi, claude-agent-acp, codex-acp, opencode, gemini); omit it when name/clientKind identifies a detected preset and command + args are filled automatically", null, null));
        props.put("args", new Tool.Function.Property("array", "Optional ACP CLI arguments array (e.g. [\"acp\"]); filled from the detected preset when omitted for a known command", null, null));
        props.put("model", new Tool.Function.Property("string", "Optional default model id", null, null));
        props.put("isolationMode", new Tool.Function.Property("string", "shared (reuses host CLI login; default when no custom Base URL) or isolated (default when baseUrl is set)", null, null));
        props.put("permissionMode", new Tool.Function.Property("string", "bypass (default for coding ACP), read-only, auto, or safe", null, null));
        props.put("tags", new Tool.Function.Property("array", "Optional tags array (e.g. [\"acp\",\"coding\",\"review\"])", null, null));
        props.put("mode", new Tool.Function.Property("string", "For probe: discover, test, or omit for quick executable probe", null, null));
        return new Tool("function", new Tool.Function(
                HarnessRuntimeOrchestrator.TOOL_RUNTIME_MANAGE,
                "Manage local AI4J Studio runtime instances (list, create, update, remove, probe, reset_circuit) without writing ad-hoc scripts or editing runtime-instances.json. Never pass plaintext API keys or tokens; use shared host CLI login or Studio Settings.",
                new Tool.Function.Parameter("object", props, Collections.singletonList("operation"))
        ));
    }

    private static Tool buildAgentPackageManageTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("operation", new Tool.Function.Property("string", "Operation: list, validate, or install", null, null));
        props.put("name", new Tool.Function.Property("string", "Agent package name (e.g. acp-coder, acp-reviewer, sdk-coder)", null, null));
        props.put("displayName", new Tool.Function.Property("string", "Human-readable display name", null, null));
        props.put("role", new Tool.Function.Property("string", "worker (default) or reviewer", null, null));
        props.put("model", new Tool.Function.Property("string", "Optional default model id", null, null));
        props.put("systemPrompt", new Tool.Function.Property("string", "Optional concise role instructions", null, null));
        props.put("reviewEligible", new Tool.Function.Property("boolean", "Set true for independent reviewer packages", null, null));
        props.put("readOnly", new Tool.Function.Property("boolean", "Set true for read-only reviewers", null, null));
        props.put("runtimeType", new Tool.Function.Property("string", "sdk (built-in ai4j-sdk) or acp (external ACP CLI)", null, null));
        props.put("acpCommand", new Tool.Function.Property("string", "ACP CLI command when runtimeType=acp (e.g. kimi, dsh, opencode, agy, gemini, codex-acp, claude-agent-acp)", null, null));
        props.put("acpArgs", new Tool.Function.Property("array", "ACP CLI args array (e.g. [\"acp\"] or [\"--experimental-acp\"])", null, null));
        props.put("requiredTags", new Tool.Function.Property("array", "Optional edge node tags (e.g. [\"acp\",\"coding\"] or [\"review\"])", null, null));
        props.put("capabilities", new Tool.Function.Property("array", "Optional capabilities list", null, null));
        return new Tool("function", new Tool.Function(
                HarnessRuntimeOrchestrator.TOOL_AGENT_PACKAGE_MANAGE,
                "List, validate, or install declarative agent-package/v1 identity packages (AI4J SDK or ACP CLI workers/reviewers) on the bound remote Harness Hub. Installing an ACP package with runtimeType=acp + acpCommand + acpArgs lets Edge nodes launch that ACP CLI directly without creating any local runtime-instances.json entry or calling external CLIs.",
                new Tool.Function.Parameter("object", props, Collections.singletonList("operation"))
        ));
    }

    private static Tool buildTeamRunTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("objective", new Tool.Function.Property("string", "Shared objective for the Team / Squad collaboration", null, null));
        props.put("leaderId", new Tool.Function.Property("string", "Commander / Leader identity (default ceo-commander)", null, null));
        props.put("memberIds", new Tool.Function.Property("array", "List of member roles (e.g. [\"architect\",\"reviewer\"])", null, null));
        props.put("taskId", new Tool.Function.Property("string", "Optional Harness Task id to associate with the SquadRun", null, null));
        props.put("leaderTurnBudget", new Tool.Function.Property("integer", "Maximum leader turns before convergence (default 3)", null, null));
        props.put("runtimeInstanceId", new Tool.Function.Property("string", "Optional Runtime Instance id (defaults to sdk-default)", null, null));
        return new Tool("function", new Tool.Function(
                HarnessRuntimeOrchestrator.TOOL_TEAM_RUN,
                "Launch a multi-role Team / Squad collaboration with Leader turn budget and shared findings synthesis.",
                new Tool.Function.Parameter("object", props, Collections.singletonList("objective"))
        ));
    }

    private static Tool buildDispatchWorkerTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("taskId", new Tool.Function.Property("string", "Existing Harness Task id (or omit and pass title/verticalKind to auto-create)", null, null));
        props.put("title", new Tool.Function.Property("string", "Task title when auto-creating a task", null, null));
        props.put("verticalKind", new Tool.Function.Property("string", "Domain vertical: coding, research, ops, governance, data, writing, general", null, null));
        props.put("agentId", new Tool.Function.Property("string", "Worker identity name (e.g. coding-worker, research-worker, ops-worker)", null, null));
        props.put("targetNodeId", new Tool.Function.Property("string", "Optional target online Fleet Edge nodeId (e.g. edge-desktop-08); when omitted, routes to the freshest online node", null, null));
        props.put("instructions", new Tool.Function.Property("string", "Complete 5-part delegation packet (background, request, output, constraints, checkpoints)", null, null));
        props.put("runtimeInstanceId", new Tool.Function.Property("string", "Runtime Instance id: sdk-default (built-in), or an ACP / A2A instance id", null, null));
        props.put("worktree", new Tool.Function.Property("boolean", "Isolate this worker in its own Git worktree under .worktrees/task-<id> (defaults to true for async Git workers)", null, null));
        props.put("branch", new Tool.Function.Property("string", "Optional Git branch name when worktree=true", null, null));
        props.put("async", new Tool.Function.Property("boolean", "Run worker asynchronously in background pool and return activityId immediately (pair with harness_worker_wait)", null, null));
        props.put("maxSteps", new Tool.Function.Property("integer", "Maximum tool/reasoning steps for the coding worker (default 40, range 4..120)", null, null));
        props.put("verifyCommand", new Tool.Function.Property("string", "Optional shell verification command (e.g. mvn test / bun run build) executed after delivery as hard Evidence", null, null));
        props.put("autoSubmit", new Tool.Function.Property("boolean", "Automatically submit delivery after worker completes and verification passes (default true)", null, null));
        props.put("autoReview", new Tool.Function.Property("boolean", "Automatically dispatch independent closeout-reviewer after submission", null, null));
        return new Tool("function", new Tool.Function(
                HarnessRuntimeOrchestrator.TOOL_DISPATCH_WORKER,
                "Dispatch an independent Task-bound CodingAgent Worker on a pluggable Runtime Instance (ai4j-sdk, ACP CLI, or A2A remote service) with optional Git worktree isolation, async parallel execution, real git diff & command verification gate, Execution Lease, and Submission.",
                new Tool.Function.Parameter("object", props, Collections.singletonList("instructions"))
        ));
    }

    private static Tool buildWorkerWaitTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("activityIds", new Tool.Function.Property("array", "List of async worker activityIds returned by harness_dispatch_worker(async=true)", null, null));
        props.put("activityId", new Tool.Function.Property("string", "Single async worker activityId to wait on", null, null));
        props.put("mode", new Tool.Function.Property("string", "all (default) to wait for every listed worker, or any to return as soon as one finishes", null, null));
        props.put("timeoutSeconds", new Tool.Function.Property("integer", "Maximum seconds to wait (default 120, range 1..600)", null, null));
        return new Tool("function", new Tool.Function(
                HarnessRuntimeOrchestrator.TOOL_WORKER_WAIT,
                "Await completion of one or more async Dispatched Workers and collect their outputs, worktree paths, git diff summaries, and verification gate results.",
                new Tool.Function.Parameter("object", props, Collections.<String>emptyList())
        ));
    }

    private static Tool buildWorktreeMergeTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("taskId", new Tool.Function.Property("string", "Task id whose isolated Git worktree branch should be merged back into the main branch", null, null));
        props.put("strategy", new Tool.Function.Property("string", "merge (default --no-ff) or squash", null, null));
        props.put("commitMessage", new Tool.Function.Property("string", "Optional commit message for auto-committing worktree edits & merge", null, null));
        props.put("cleanup", new Tool.Function.Property("boolean", "Remove the .worktrees/task-<id> directory and temporary branch after merge (default true)", null, null));
        props.put("dryRun", new Tool.Function.Property("boolean", "Preview diff stat without modifying the repository (default false)", null, null));
        return new Tool("function", new Tool.Function(
                HarnessRuntimeOrchestrator.TOOL_WORKTREE_MERGE,
                "Merge a task's isolated Git worktree branch back into the main branch (auto-commits worktree edits, safely aborts on conflict, optionally cleans up worktree, and records git-merge Evidence).",
                new Tool.Function.Parameter("object", props, Collections.singletonList("taskId"))
        ));
    }

    private static Tool buildDispatchReviewerTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("taskId", new Tool.Function.Property("string", "Task id whose current submission should be independently reviewed", null, null));
        props.put("submissionId", new Tool.Function.Property("string", "Optional explicit Submission id", null, null));
        props.put("targetNodeId", new Tool.Function.Property("string", "Optional target online Fleet Edge nodeId; when omitted, routes to the freshest online node", null, null));
        props.put("runtimeInstanceId", new Tool.Function.Property("string", "Runtime Instance id for the independent reviewer (default sdk-default)", null, null));
        props.put("verifyCommand", new Tool.Function.Property("string", "Optional hard verification shell command to run in the task worktree/workspace before rendering verdict", null, null));
        return new Tool("function", new Tool.Function(
                HarnessRuntimeOrchestrator.TOOL_DISPATCH_REVIEWER,
                "Dispatch an independent read-only `closeout-reviewer` Agent with real git diff and hard command verification gate to objectively evaluate a submitted Task and record APPROVED or CHANGES_REQUESTED.",
                new Tool.Function.Parameter("object", props, Collections.<String>emptyList())
        ));
    }

    @SuppressWarnings("unchecked")
    static boolean applyAcpSessionUpdate(Map<String, Object> activity,
                                         com.fasterxml.jackson.databind.JsonNode update,
                                         StringBuilder collectedChunks) {
        if (update == null || update.isMissingNode() || update.isNull()) return false;
        String type = update.path("sessionUpdate").asText("").toLowerCase(java.util.Locale.ROOT);
        String delta = update.path("content").path("text").asText("");
        List<Map<String, Object>> steps = (activity != null && activity.get("steps") instanceof List)
                ? (List<Map<String, Object>>) activity.get("steps") : null;
        boolean changed = false;

        if (!delta.isEmpty()) {
            if (type.contains("thought")) {
                if (steps != null) {
                    Map<String, Object> last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
                    if (last != null && "thinking".equals(last.get("kind")) && "running".equals(last.get("status"))) {
                        String prev = String.valueOf(last.get("summary") == null ? "" : last.get("summary"));
                        String next = prev + delta;
                        last.put("summary", next.length() > 4000 ? next.substring(next.length() - 4000) : next);
                    } else {
                        Map<String, Object> st = new LinkedHashMap<String, Object>();
                        st.put("kind", "thinking");
                        st.put("name", "Thinking");
                        st.put("status", "running");
                        st.put("summary", delta.length() > 4000 ? delta.substring(0, 4000) : delta);
                        st.put("ts", Long.valueOf(System.currentTimeMillis()));
                        steps.add(st);
                        while (steps.size() > 60) steps.remove(0);
                    }
                    changed = true;
                }
            } else {
                completeRunningThinking(steps);
                if (collectedChunks != null) {
                    collectedChunks.append(delta);
                    if (activity != null) {
                        String full = collectedChunks.toString();
                        activity.put("liveOutput", full.length() > 4000 ? full.substring(full.length() - 4000) : full);
                    }
                }
                changed = true;
            }
        }

        if (steps != null && type.contains("tool")) {
            completeRunningThinking(steps);
            String callId = update.path("toolCallId").asText("").trim();
            String toolTitle = update.path("title").asText("").trim();
            String rawStatus = update.path("status").asText("").trim().toLowerCase(java.util.Locale.ROOT);
            String normStatus = ("completed".equals(rawStatus) || "succeeded".equals(rawStatus) || "done".equals(rawStatus)) ? "completed"
                    : ("failed".equals(rawStatus) || "error".equals(rawStatus) || "cancelled".equals(rawStatus)) ? "failed" : "running";
            String detail = clip(update.path("kind").asText(""), 80);
            Map<String, Object> matched = null;
            for (int i = steps.size() - 1; i >= 0; i--) {
                Map<String, Object> st = steps.get(i);
                if (!"tool".equals(st.get("kind"))) continue;
                if (!callId.isEmpty() && callId.equals(st.get("callId"))) { matched = st; break; }
                if (callId.isEmpty() && !toolTitle.isEmpty() && "running".equals(st.get("status")) && toolTitle.equals(st.get("name"))) { matched = st; break; }
            }
            if (matched != null) {
                matched.put("status", normStatus);
                if (!toolTitle.isEmpty()) matched.put("name", toolTitle);
                if (!detail.isEmpty()) matched.put("summary", detail);
                changed = true;
            } else if (!toolTitle.isEmpty()) {
                Map<String, Object> st = new LinkedHashMap<String, Object>();
                st.put("kind", "tool");
                if (!callId.isEmpty()) st.put("callId", callId);
                st.put("name", toolTitle);
                st.put("status", normStatus);
                st.put("summary", detail);
                st.put("ts", Long.valueOf(System.currentTimeMillis()));
                steps.add(st);
                while (steps.size() > 60) steps.remove(0);
                changed = true;
            }
            if (changed && "completed".equals(normStatus)) {
                FleetEdgeCheckpointResume.saveCompletedSteps(FleetEdgeRuntimeHooks.currentState(), activity);
            }
        }
        return changed;
    }

    private static void completeRunningThinking(List<Map<String, Object>> steps) {
        if (steps == null) return;
        for (int i = steps.size() - 1; i >= 0; i--) {
            Map<String, Object> st = steps.get(i);
            if ("thinking".equals(st.get("kind")) && "running".equals(st.get("status"))) {
                st.put("status", "completed");
            }
        }
    }

    private static boolean isActiveForReadSet(HarnessCommandGateway gateway, String executionId) {
        if (gateway == null || executionId == null || executionId.trim().isEmpty()) {
            return false;
        }
        ExecutionRecord exec = gateway.getExecution(executionId);
        return exec != null && (exec.getStatus() == ExecutionStatus.READY
                || exec.getStatus() == ExecutionStatus.RUNNING
                || exec.getStatus() == ExecutionStatus.WAITING);
    }

    private static String joinList(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String item : items) {
            if (item == null || item.trim().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(sep);
            }
            sb.append(item.trim());
        }
        return sb.toString();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        String clean = text.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() <= max ? clean : (clean.substring(0, max) + "...");
    }
}
