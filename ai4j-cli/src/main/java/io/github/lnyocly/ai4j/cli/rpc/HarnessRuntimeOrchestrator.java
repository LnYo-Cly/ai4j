package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.AgentOptions;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.agent.event.AgentListener;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.permission.AgentPermissionPolicies;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.coding.CodingAgent;
import io.github.lnyocly.ai4j.coding.CodingAgentOptions;
import io.github.lnyocly.ai4j.coding.CodingAgentRequest;
import io.github.lnyocly.ai4j.coding.CodingAgentResult;
import io.github.lnyocly.ai4j.coding.CodingAgents;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.ReviewRecord;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SquadRunRecord;
import io.github.lnyocly.ai4j.harness.SquadRunSpec;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Multi-agent orchestrator and pluggable Runtime Instance manager for Harness 2.0 CEO mode.
 *
 * <p>Explicitly separates the three distinct agent execution primitives:</p>
 * <ol>
 *   <li>{@code subagent} — lightweight isolated-context inline subagent (no durable Task lease)</li>
 *   <li>{@code team} — multi-role Team / Squad collaboration with Leader turn budget &amp; shared message log</li>
 *   <li>{@code worker} — Harness Task-bound Dispatched Worker &amp; independent Reviewer running on any
 *       pluggable Runtime Instance: {@code ai4j-sdk} (default built-in), {@code acp} (external Agent Client
 *       Protocol CLI over JSON-RPC STDIO), or {@code a2a} (remote Agent2Agent HTTP/JSON-RPC service)</li>
 * </ol>
 */
final class HarnessRuntimeOrchestrator {

    static final String TOOL_GOAL_MANAGE = "harness_goal_manage";
    static final String TOOL_SUBAGENT_RUN = "harness_subagent_run";
    static final String TOOL_TEAM_RUN = "harness_team_run";
    static final String TOOL_DISPATCH_WORKER = "harness_dispatch_worker";
    static final String TOOL_WORKER_WAIT = "harness_worker_wait";
    static final String TOOL_WORKTREE_MERGE = "harness_worktree_merge";
    static final String TOOL_DISPATCH_REVIEWER = "harness_dispatch_reviewer";

    static final int DEFAULT_CODING_MAX_STEPS = 40;
    static final int DEFAULT_REVIEW_MAX_STEPS = 12;

    static final String CATEGORY_SUBAGENT = "subagent";
    static final String CATEGORY_TEAM = "team";
    static final String CATEGORY_WORKER = "worker";

    static final String RUNTIME_SDK = "ai4j-sdk";
    static final String RUNTIME_ACP = "acp";
    static final String RUNTIME_A2A = "a2a";

    private static final int MAX_ACTIVITIES = 200;

    interface SubcallListener {
        void onSubcallRecorded(String category,
                               String runtimeType,
                               String label,
                               String status,
                               long durationMs,
                               String summary,
                               String outputPreview,
                               Map<String, Object> metadata);
    }

    private final Path workspacePath;
    private final Path runtimeInstancesFile;
    private final HarnessControlPlaneService controlPlane;
    private final Supplier<AgentModelClient> modelClientSupplier;
    private final Supplier<String> activeModelSupplier;
    private final Runnable onAgentsUpdated;
    private volatile Runnable onAcpDetectionUpdated;
    private final SubcallListener subcallListener;
    private volatile HarnessDreamEngine dreamEngine;
    private volatile io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder knowledgeSessionBinder;
    private volatile Supplier<String> knowledgeSessionIdSupplier;
    private volatile java.util.function.BiConsumer<String, Map<String, Object>> knowledgeEventEmitter;

    private final List<Map<String, Object>> runtimeInstances = new CopyOnWriteArrayList<Map<String, Object>>();
    private final List<Map<String, Object>> activities = new CopyOnWriteArrayList<Map<String, Object>>();
    private final List<Object> ceoTools;
    private final ExecutorService workerPool;
    private final AcpClientDetector acpClientDetector;
    private final ConcurrentHashMap<String, Future<Map<String, Object>>> asyncWorkerFutures =
            new ConcurrentHashMap<String, Future<Map<String, Object>>>();
    private final ConcurrentHashMap<String, Map<String, Object>> asyncWorkerResults =
            new ConcurrentHashMap<String, Map<String, Object>>();
    private final ConcurrentHashMap<String, Map<String, String>> taskWorktreeBindings =
            new ConcurrentHashMap<String, Map<String, String>>();
    private final ConcurrentHashMap<String, String> taskVerifyCommands =
            new ConcurrentHashMap<String, String>();

    HarnessRuntimeOrchestrator(Path workspacePath,
                               HarnessControlPlaneService controlPlane,
                               Supplier<AgentModelClient> modelClientSupplier,
                               Supplier<String> activeModelSupplier,
                               Runnable onAgentsUpdated,
                               SubcallListener subcallListener) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
        this.controlPlane = controlPlane;
        this.modelClientSupplier = modelClientSupplier;
        this.activeModelSupplier = activeModelSupplier;
        this.onAgentsUpdated = onAgentsUpdated;
        this.subcallListener = subcallListener;

        this.workerPool = DaemonRuntimeExecutors.newBoundedFallbackIoExecutor(4, "ai4j-harness-worker");
        this.acpClientDetector = new AcpClientDetector(new Runnable() {
            @Override
            public void run() {
                Runnable cb = onAcpDetectionUpdated;
                if (cb != null) {
                    cb.run();
                }
            }
        });

        String userHome = System.getProperty("user.home", ".");
        this.runtimeInstancesFile = Paths.get(userHome, ".ai4j", "runtime-instances.json").toAbsolutePath().normalize();
        loadRuntimeInstances();
        this.ceoTools = Collections.unmodifiableList(Arrays.<Object>asList(
                buildTeamRunTool(),
                buildDispatchWorkerTool(),
                buildWorkerWaitTool(),
                buildWorktreeMergeTool(),
                buildDispatchReviewerTool()
        ));
    }

    void shutdown() {
        workerPool.shutdownNow();
        acpClientDetector.shutdown();
    }

    void setOnAcpDetectionUpdated(Runnable callback) { this.onAcpDetectionUpdated = callback; }
    void setKnowledgeSessionBinder(io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder b, Supplier<String> s, java.util.function.BiConsumer<String, Map<String, Object>> e) { this.knowledgeSessionBinder = b; this.knowledgeSessionIdSupplier = s; this.knowledgeEventEmitter = e; if (b != null && e != null) { b.setEventEmitter(e); } }
    String enrichExternalAcpPromptForKnowledge(String promptText) { io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder b = this.knowledgeSessionBinder; Supplier<String> s = this.knowledgeSessionIdSupplier; return b == null ? promptText : b.enrichExternalAcpPrompt(s == null ? null : s.get(), promptText, this.knowledgeEventEmitter); }
    String appendExternalAcpWikiDeltaForKnowledge(String promptText) { io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder b = this.knowledgeSessionBinder; Supplier<String> s = this.knowledgeSessionIdSupplier; return b == null ? promptText : b.appendExternalAcpWikiDelta(s == null ? null : s.get(), promptText); }
    List<Map<String, Object>> buildExternalAcpKnowledgeMcpServers() { io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder b = this.knowledgeSessionBinder; Supplier<String> s = this.knowledgeSessionIdSupplier; return b == null ? Collections.<Map<String, Object>>emptyList() : b.buildExternalAcpMcpServers(s == null ? null : s.get()); }

    /**
     * Executes a Fleet Edge claimed {@link io.github.lnyocly.ai4j.harness.ExecutionRecord} locally using
     * the real {@code ai4j-sdk} CodingAgent (with optional Git worktree isolation and git diff capture).
     */
    FleetEdgeWorkerRunner.ExecutionOutput executeFleetExecution(io.github.lnyocly.ai4j.harness.ExecutionRecord exec,
                                                                boolean useWorktree) throws Exception {
        String taskId = exec.getTaskId() != null ? exec.getTaskId() : exec.getExecutionId();
        String prompt = exec.getInputSummary() != null && !exec.getInputSummary().trim().isEmpty()
                ? exec.getInputSummary()
                : ("Execute claimed fleet task " + taskId + " (execution " + exec.getExecutionId() + ")");
        Path effectiveDir = workspacePath;
        String wtBranch = null;
        if (useWorktree) {
            Map<String, String> wt = ensureTaskWorktree(taskId, null);
            if (wt != null && wt.get("path") != null) {
                effectiveDir = Paths.get(wt.get("path")).toAbsolutePath().normalize();
                wtBranch = wt.get("branch");
            }
        }
        Map<String, Object> runtime = new LinkedHashMap<String, Object>(resolveRuntime("sdk-default"));
        if (exec.getTargetModel() != null && !exec.getTargetModel().trim().isEmpty()) {
            runtime.put("model", exec.getTargetModel().trim());
        }
        Map<String, Object> activity = beginActivity(
                CATEGORY_WORKER,
                "fleet-edge [" + RUNTIME_SDK + (wtBranch != null ? " · wt" : "") + "]",
                "sdk-default", RUNTIME_SDK, taskId, exec.getExecutionId(),
                "Fleet Edge Execution: " + clip(prompt, 76));
        long started = System.currentTimeMillis();
        try {
            String sys = "You are a Fleet Edge CodingAgent executing claimed Execution `" + exec.getExecutionId()
                    + "` for Task `" + taskId + "`. Deliver concrete, verified changes and report concisely.";
            String output = invokeRuntime(runtime, sys, prompt, activity, true, false, effectiveDir, DEFAULT_CODING_MAX_STEPS);
            long elapsed = System.currentTimeMillis() - started;
            Map<String, Object> diffInfo = captureGitDiff(effectiveDir);
            Map<String, Object> meta = new LinkedHashMap<String, Object>();
            meta.put("durationMs", elapsed);
            if (wtBranch != null) {
                meta.put("worktreeBranch", wtBranch);
                meta.put("worktreePath", effectiveDir.toString());
            }
            if (diffInfo != null && Boolean.TRUE.equals(diffInfo.get("hasChanges"))) {
                meta.put("gitDiffStat", diffInfo.get("stat"));
                meta.put("changedFiles", diffInfo.get("files"));
                activity.put("gitDiffStat", diffInfo.get("stat"));
            }
            finishActivity(activity, "completed", elapsed, output, null);
            return new FleetEdgeWorkerRunner.ExecutionOutput(output, clip(output, 240), meta);
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - started;
            finishActivity(activity, "failed", elapsed, null, safeErr(ex));
            throw ex;
        }
    }

    static boolean isOrchestratorTool(String name) {
        return TOOL_GOAL_MANAGE.equals(name)
                || TOOL_SUBAGENT_RUN.equals(name)
                || TOOL_TEAM_RUN.equals(name)
                || TOOL_DISPATCH_WORKER.equals(name)
                || TOOL_WORKER_WAIT.equals(name)
                || TOOL_WORKTREE_MERGE.equals(name)
                || TOOL_DISPATCH_REVIEWER.equals(name);
    }

    AgentToolRegistry createToolRegistry() {
        return new AgentToolRegistry() {
            @Override
            public List<Object> getTools() {
                return ceoTools;
            }
        };
    }

    ToolExecutor createToolExecutor() {
        return new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) throws Exception {
                if (call == null || !isOrchestratorTool(call.getName())) {
                    return null;
                }
                ObjectNode args = CliJson.parseObjectOrNull(call.getArguments());
                if (args == null) {
                    args = CliJson.newObject();
                }
                if (TOOL_GOAL_MANAGE.equals(call.getName())) {
                    return CliJson.toJson(controlPlane.handleGoalTool(args));
                }
                if (TOOL_SUBAGENT_RUN.equals(call.getName())) {
                    return CliJson.toJson(runSubagent(args));
                }
                if (TOOL_TEAM_RUN.equals(call.getName())) {
                    return CliJson.toJson(runTeam(args));
                }
                if (TOOL_DISPATCH_WORKER.equals(call.getName())) {
                    return CliJson.toJson(dispatchWorker(args));
                }
                if (TOOL_WORKER_WAIT.equals(call.getName())) {
                    return CliJson.toJson(waitWorkers(args));
                }
                if (TOOL_WORKTREE_MERGE.equals(call.getName())) {
                    return CliJson.toJson(mergeTaskWorktree(args));
                }
                if (TOOL_DISPATCH_REVIEWER.equals(call.getName())) {
                    return CliJson.toJson(dispatchReviewer(args));
                }
                return null;
            }
        };
    }

    // ---- 1. SubAgent (Lightweight Isolated Context & Forked Context) ----

    Map<String, Object> runSubagent(ObjectNode params) {
        return executeSubagentInternal(params, null);
    }

    Map<String, Object> runSubagentFork(ObjectNode params, String parentContextSummary) {
        return executeSubagentInternal(params, parentContextSummary);
    }

    private Map<String, Object> executeSubagentInternal(ObjectNode params, String parentContextSummary) {
        String name = firstNonBlank(optStr(params, "name"), optStr(params, "role"),
                parentContextSummary != null ? "forked-subagent" : "research-subagent");
        String task = requiredStr(params, "prompt");
        String explicitContext = optStr(params, "context");
        String runtimeId = firstNonBlank(optStr(params, "runtimeInstanceId"), "sdk-default");
        Map<String, Object> runtime = resolveRuntime(runtimeId);
        String runtimeType = String.valueOf(runtime.get("runtimeType"));

        Map<String, Object> activity = beginActivity(
                CATEGORY_SUBAGENT, name, runtimeId, runtimeType,
                null, null, (parentContextSummary != null ? "SubAgent Fork: " : "SubAgent: ") + clip(task, 90));
        long started = System.currentTimeMillis();
        try {
            String systemPrompt = "You are a focused isolated-context SubAgent (" + name + ") assisting the main agent. "
                    + "Do not invent facts. Answer concisely and concretely with verified observations only.";
            StringBuilder userPrompt = new StringBuilder();
            if (parentContextSummary != null && !parentContextSummary.trim().isEmpty()) {
                userPrompt.append("<forked_parent_context>\n").append(parentContextSummary.trim()).append("\n</forked_parent_context>\n\n");
            }
            if (explicitContext != null && !explicitContext.trim().isEmpty()) {
                userPrompt.append("<additional_context>\n").append(explicitContext.trim()).append("\n</additional_context>\n\n");
            }
            userPrompt.append(task);

            String output = invokeRuntime(runtime, systemPrompt, userPrompt.toString(), activity, true, true);
            long elapsed = System.currentTimeMillis() - started;
            finishActivity(activity, "completed", elapsed, output, null);

            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("activityId", activity.get("id"));
            res.put("agentId", activity.get("id"));
            res.put("category", CATEGORY_SUBAGENT);
            res.put("forked", Boolean.valueOf(parentContextSummary != null));
            res.put("name", name);
            res.put("runtimeInstanceId", runtimeId);
            res.put("runtimeType", runtimeType);
            res.put("durationMs", Long.valueOf(elapsed));
            res.put("output", output);
            return res;
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - started;
            finishActivity(activity, "failed", elapsed, null, safeErr(ex));
            throw new IllegalStateException("SubAgent execution failed: " + safeErr(ex), ex);
        }
    }

    Map<String, Object> listAgents() {
        return agentsSnapshot();
    }

    Map<String, Object> sendAgentMessage(ObjectNode params) {
        String agentId = firstNonBlank(optStr(params, "agentId"), optStr(params, "activityId"));
        String message = requiredStr(params, "message");
        Map<String, Object> target = findActivityById(agentId);
        if (target == null) {
            throw new IllegalArgumentException("Unknown agent/activity id: " + agentId);
        }
        String runtimeId = firstNonBlank(
                target.get("runtimeInstanceId") == null ? null : String.valueOf(target.get("runtimeInstanceId")),
                "sdk-default");
        Map<String, Object> runtime = resolveRuntime(runtimeId);
        String prevOutput = target.get("outputPreview") == null ? "" : String.valueOf(target.get("outputPreview"));
        String label = target.get("label") == null ? "agent" : String.valueOf(target.get("label"));
        long started = System.currentTimeMillis();
        String systemPrompt = "You are continuing your previous SubAgent session (" + label + "). "
                + "Build upon your prior output and answer the follow-up concisely.";
        String prompt = (prevOutput.isEmpty() ? "" : "<previous_output>\n" + prevOutput + "\n</previous_output>\n\n")
                + "Follow-up message: " + message;
        String reply;
        try {
            reply = invokeRuntime(runtime, systemPrompt, prompt);
        } catch (Exception ex) {
            throw new IllegalStateException("SubAgent follow-up failed: " + safeErr(ex), ex);
        }
        long elapsed = System.currentTimeMillis() - started;
        target.put("outputPreview", clip(reply, 2000));
        target.put("updatedAtMs", Long.valueOf(System.currentTimeMillis()));
        notifyUpdated();
        if (subcallListener != null) {
            subcallListener.onSubcallRecorded(CATEGORY_SUBAGENT, String.valueOf(runtime.get("runtimeType")),
                    label + " (follow-up)", "completed", elapsed, clip(message, 120), clip(reply, 1200),
                    mapOf("agentId", agentId));
        }
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("agentId", agentId);
        res.put("label", label);
        res.put("durationMs", Long.valueOf(elapsed));
        res.put("reply", reply);
        return res;
    }

    Map<String, Object> waitAgent(ObjectNode params) {
        String agentId = firstNonBlank(optStr(params, "agentId"), optStr(params, "activityId"));
        int timeoutSec = params != null && params.has("timeoutSeconds")
                ? Math.max(1, Math.min(60, params.get("timeoutSeconds").asInt(10)))
                : 10;
        long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
        Map<String, Object> target = findActivityById(agentId);
        if (target == null) {
            throw new IllegalArgumentException("Unknown agent/activity id: " + agentId);
        }
        while ("running".equals(target.get("status")) && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(150L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return new LinkedHashMap<String, Object>(target);
    }

    private Map<String, Object> findActivityById(String agentId) {
        if (agentId == null || agentId.trim().isEmpty()) {
            return null;
        }
        for (Map<String, Object> act : activities) {
            if (agentId.trim().equals(act.get("id"))) {
                return act;
            }
        }
        return null;
    }

    // ---- 2. Team Agent / Squad (Multi-Role Collaboration) ----

    Map<String, Object> runTeam(ObjectNode params) {
        String objective = requiredStr(params, "objective");
        String leaderId = firstNonBlank(optStr(params, "leaderId"), "ceo-commander");
        String taskId = optStr(params, "taskId");
        int budget = params.has("leaderTurnBudget") ? Math.max(1, params.get("leaderTurnBudget").asInt(3)) : 3;
        List<String> members = stringList(params, "memberIds");
        if (members.isEmpty()) {
            members = Arrays.asList("analyst-agent", "critic-agent");
        }
        String runtimeId = firstNonBlank(optStr(params, "runtimeInstanceId"), "sdk-default");
        Map<String, Object> runtime = resolveRuntime(runtimeId);
        String runtimeType = String.valueOf(runtime.get("runtimeType"));

        HarnessCommandGateway gateway = controlPlane.getGateway();
        SquadRunRecord squadRun = gateway.startSquadRun(SquadRunSpec.builder()
                .scopeKey(controlPlane.getScopeKey())
                .taskId(taskId)
                .leaderId(leaderId)
                .objective(objective)
                .leaderTurnBudget(budget)
                .memberIds(members)
                .build(), HarnessActor.agent("ceo"));

        Map<String, Object> activity = beginActivity(
                CATEGORY_TEAM, "Team: " + leaderId + " (" + members.size() + ")",
                runtimeId, runtimeType, taskId, squadRun.getSquadRunId(),
                "Team objective: " + clip(objective, 88));
        long started = System.currentTimeMillis();
        try {
            List<Map<String, Object>> transcripts = new ArrayList<Map<String, Object>>();
            StringBuilder sharedBoard = new StringBuilder();
            sharedBoard.append("Team Objective: ").append(objective).append("\n\n");

            int memberLimit = Math.min(members.size(), 3);
            for (int i = 0; i < memberLimit; i++) {
                String member = members.get(i);
                String memberSys = "You are Team Member `" + member + "` inside a Harness Squad led by `" + leaderId + "`. "
                        + "Provide your focused domain perspective and concrete findings in 4-6 bullet points.";
                String memberPrompt = sharedBoard.toString() + "Contribute your role perspective as `" + member + "`:";
                String memberOut = invokeRuntime(runtime, memberSys, memberPrompt);
                Map<String, Object> entry = new LinkedHashMap<String, Object>();
                entry.put("member", member);
                entry.put("output", memberOut);
                transcripts.add(entry);
                sharedBoard.append("### Member `").append(member).append("`:\n").append(memberOut).append("\n\n");
                gateway.recordSquadLeaderTurn(squadRun.getSquadRunId(),
                        "ASK_MEMBER", member,
                        "Collected perspective from " + member,
                        clip(memberOut, 600),
                        HarnessActor.agent(leaderId));
            }

            String synthSys = "You are Squad Leader `" + leaderId + "`. Synthesize all member findings into a single "
                    + "clear, actionable synthesis with key agreements, risks, and next steps.";
            String synthesis = invokeRuntime(runtime, synthSys, sharedBoard.toString());
            SquadRunRecord converged = gateway.convergeSquadRun(
                    squadRun.getSquadRunId(), synthesis, HarnessActor.agent(leaderId));
            long elapsed = System.currentTimeMillis() - started;

            activity.put("members", members);
            activity.put("transcripts", transcripts);
            finishActivity(activity, "completed", elapsed, synthesis, null);
            controlPlane.notifyExternalStateChanged();

            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("activityId", activity.get("id"));
            res.put("category", CATEGORY_TEAM);
            res.put("squadRun", HarnessJson.convert(converged, Object.class));
            res.put("members", transcripts);
            res.put("synthesis", synthesis);
            res.put("durationMs", elapsed);
            return res;
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - started;
            finishActivity(activity, "failed", elapsed, null, safeErr(ex));
            throw new IllegalStateException("Team execution failed: " + safeErr(ex), ex);
        }
    }

    // ---- 3. Dispatched Worker (Task-Bound Independent Execution on SDK / ACP / A2A) ----

    Map<String, Object> dispatchWorker(ObjectNode params) {
        String taskId = optStr(params, "taskId");
        final String workerName = firstNonBlank(optStr(params, "agentId"), optStr(params, "workerId"), "general-governed-agent");
        final String instructions = requiredStr(params, "instructions");
        final String runtimeId = firstNonBlank(optStr(params, "runtimeInstanceId"), "sdk-default");
        final boolean autoSubmit = !params.has("autoSubmit") || params.get("autoSubmit").asBoolean(true);
        final boolean autoReview = params.has("autoReview")
                ? params.get("autoReview").asBoolean(false)
                : controlPlane.isAutoReviewerEnabled();
        final boolean useWorktree = params.has("worktree") && params.get("worktree").asBoolean(false);
        final String customBranch = optStr(params, "branch");
        final boolean asyncMode = params.has("async") && params.get("async").asBoolean(false);
        final int maxSteps = clampInt(params.has("maxSteps") ? params.get("maxSteps").asInt(DEFAULT_CODING_MAX_STEPS) : DEFAULT_CODING_MAX_STEPS, 4, 120);
        final String verifyCommand = optStr(params, "verifyCommand");
        final int verifyTimeoutSec = clampInt(params.has("verifyTimeoutSeconds") ? params.get("verifyTimeoutSeconds").asInt(120) : 120, 5, 600);

        // Create a task automatically if caller provided title/goal instead of taskId
        if (taskId == null) {
            String title = firstNonBlank(optStr(params, "title"), "Worker: " + clip(instructions, 48));
            ObjectNode createParams = CliJson.newObject();
            createParams.put("title", title);
            createParams.put("goal", instructions);
            createParams.put("verticalKind", firstNonBlank(optStr(params, "verticalKind"), "general"));
            createParams.put("assignedAgentId", workerName);
            createParams.put("autoStart", true);
            Map<String, Object> created = controlPlane.createTask(createParams);
            @SuppressWarnings("unchecked")
            Map<String, Object> createdTask = (Map<String, Object>) created.get("task");
            taskId = String.valueOf(createdTask.get("taskId"));
        }

        final String resolvedTaskId = taskId;
        final HarnessCommandGateway gateway = controlPlane.getGateway();
        final TaskRecord task = gateway.getTask(resolvedTaskId);
        if (task == null) {
            throw new IllegalArgumentException("Task not found: " + resolvedTaskId);
        }
        String execIdTmp = task.getLastExecutionId();
        if (execIdTmp == null || !"ACTIVE".equals(String.valueOf(task.getStatus()))) {
            ObjectNode startP = CliJson.newObject();
            startP.put("taskId", resolvedTaskId);
            startP.put("workerId", workerName + "@" + runtimeId);
            Map<String, Object> startedRes = controlPlane.startTask(startP);
            @SuppressWarnings("unchecked")
            Map<String, Object> execMap = (Map<String, Object>) startedRes.get("execution");
            execIdTmp = execMap == null ? task.getLastExecutionId() : String.valueOf(execMap.get("executionId"));
        }
        final String executionId = execIdTmp;

        if (verifyCommand != null) {
            taskVerifyCommands.put(resolvedTaskId, verifyCommand);
        }

        // Provision isolated Git worktree if requested and workspace is a git repo
        Path effectiveWorkDir = workspacePath;
        String worktreePath = null;
        String worktreeBranch = null;
        if (useWorktree) {
            Map<String, String> wt = ensureTaskWorktree(resolvedTaskId, customBranch);
            if (wt != null && wt.get("path") != null) {
                effectiveWorkDir = Paths.get(wt.get("path")).toAbsolutePath().normalize();
                worktreePath = effectiveWorkDir.toString();
                worktreeBranch = wt.get("branch");
                taskWorktreeBindings.put(resolvedTaskId, wt);
            }
        }
        final Path finalWorkDir = effectiveWorkDir;
        final String finalWorktreePath = worktreePath;
        final String finalWorktreeBranch = worktreeBranch;

        final Map<String, Object> runtime = resolveRuntime(runtimeId);
        final String runtimeType = String.valueOf(runtime.get("runtimeType"));

        final Map<String, Object> activity = beginActivity(
                CATEGORY_WORKER, workerName + " [" + runtimeType + (finalWorktreeBranch != null ? " · wt" : "") + "]",
                runtimeId, runtimeType, resolvedTaskId, executionId,
                "Worker on " + task.getTitle() + ": " + clip(instructions, 76));
        if (finalWorktreePath != null) {
            activity.put("worktreePath", finalWorktreePath);
            activity.put("worktreeBranch", finalWorktreeBranch);
        }
        if (verifyCommand != null) {
            activity.put("verifyCommand", verifyCommand);
        }
        activity.put("maxSteps", maxSteps);
        final String activityId = String.valueOf(activity.get("id"));

        Callable<Map<String, Object>> runner = new Callable<Map<String, Object>>() {
            @Override
            public Map<String, Object> call() {
                return executeDispatchedWorkerBody(
                        resolvedTaskId, task, executionId, workerName, instructions,
                        runtimeId, runtime, runtimeType, finalWorkDir, finalWorktreePath, finalWorktreeBranch,
                        maxSteps, verifyCommand, verifyTimeoutSec, autoSubmit, autoReview, activity);
            }
        };

        if (asyncMode) {
            activity.put("async", Boolean.TRUE);
            notifyUpdated();
            Future<Map<String, Object>> future = workerPool.submit(runner);
            asyncWorkerFutures.put(activityId, future);
            Map<String, Object> accepted = new LinkedHashMap<String, Object>();
            accepted.put("activityId", activityId);
            accepted.put("category", CATEGORY_WORKER);
            accepted.put("taskId", resolvedTaskId);
            accepted.put("executionId", executionId);
            accepted.put("runtimeInstanceId", runtimeId);
            accepted.put("runtimeType", runtimeType);
            accepted.put("status", "running");
            accepted.put("async", Boolean.TRUE);
            accepted.put("maxSteps", maxSteps);
            if (finalWorktreePath != null) {
                accepted.put("worktreePath", finalWorktreePath);
                accepted.put("worktreeBranch", finalWorktreeBranch);
            }
            if (verifyCommand != null) {
                accepted.put("verifyCommand", verifyCommand);
            }
            return accepted;
        }
        try {
            return runner.call();
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Dispatched Worker failed: " + safeErr(ex), ex);
        }
    }

    private Map<String, Object> executeDispatchedWorkerBody(String taskId,
                                                            TaskRecord task,
                                                            String executionId,
                                                            String workerName,
                                                            String instructions,
                                                            String runtimeId,
                                                            Map<String, Object> runtime,
                                                            String runtimeType,
                                                            Path workDir,
                                                            String worktreePath,
                                                            String worktreeBranch,
                                                            int maxSteps,
                                                            String verifyCommand,
                                                            int verifyTimeoutSec,
                                                            boolean autoSubmit,
                                                            boolean autoReview,
                                                            Map<String, Object> activity) {
        final HarnessCommandGateway gateway = controlPlane.getGateway();
        long started = System.currentTimeMillis();
        String activityId = String.valueOf(activity.get("id"));
        try {
            String workerSys = "You are an independent Dispatched Worker (`" + workerName + "`) executing Harness Task `"
                    + taskId + "` (" + task.getTitle() + ", vertical=" + task.getVerticalKind() + "). "
                    + (worktreePath != null
                    ? "You are operating inside an isolated Git worktree (`" + worktreePath + "`, branch `" + worktreeBranch + "`). "
                    : "")
                    + "Deliver concrete, verifiable results, run targeted checks when applicable, list what you verified, and state any remaining gaps honestly.";
            String workerPrompt = "Task Title: " + task.getTitle()
                    + "\nTask Goal: " + (task.getGoal() == null ? "" : task.getGoal())
                    + (worktreePath != null ? "\nIsolated Worktree: " + worktreePath + " (branch: " + worktreeBranch + ")" : "")
                    + (verifyCommand != null ? "\nPost-Delivery Verification Command: " + verifyCommand : "")
                    + "\nDelegation Packet:\n" + instructions;
            String output = invokeRuntime(runtime, workerSys, workerPrompt, activity, true, false, workDir, maxSteps);
            long elapsed = System.currentTimeMillis() - started;

            HarnessActor workerActor = HarnessActor.agent("worker:" + workerName);
            List<String> recordedEvidenceIds = new ArrayList<String>();

            // 1. Record durable worker delivery evidence
            io.github.lnyocly.ai4j.harness.EvidenceRecord evid = gateway.recordEvidence(HarnessEvidenceSpec.builder()
                    .scopeKey(controlPlane.getScopeKey())
                    .taskId(taskId)
                    .executionId(executionId)
                    .kind("worker-delivery:" + runtimeType)
                    .location(worktreePath != null ? ("worktree://" + worktreeBranch + "@" + worktreePath) : ("runtime://" + runtimeId + "/" + executionId))
                    .summary(clip(output, 400))
                    .build(), workerActor);
            recordedEvidenceIds.add(evid.getEvidenceId());

            // 2. Capture real Git diff evidence in workDir
            Map<String, Object> diffInfo = captureGitDiff(workDir);
            String diffStat = diffInfo == null ? null : (String) diffInfo.get("stat");
            if (diffInfo != null && Boolean.TRUE.equals(diffInfo.get("hasChanges"))) {
                activity.put("gitDiffStat", diffStat);
                activity.put("gitDiffPreview", diffInfo.get("preview"));
                @SuppressWarnings("unchecked")
                List<String> gitFiles = (List<String>) diffInfo.get("files");
                if (gitFiles != null && !gitFiles.isEmpty()) {
                    activity.put("changedFiles", new ArrayList<String>(gitFiles));
                }
                io.github.lnyocly.ai4j.harness.EvidenceRecord diffEvid = gateway.recordEvidence(HarnessEvidenceSpec.builder()
                        .scopeKey(controlPlane.getScopeKey())
                        .taskId(taskId)
                        .executionId(executionId)
                        .kind("git-diff")
                        .location("git://" + (worktreeBranch != null ? worktreeBranch : "workspace"))
                        .summary(clip(diffStat, 400))
                        .build(), workerActor);
                recordedEvidenceIds.add(diffEvid.getEvidenceId());
            }

            // 3. Execute real verification command gate if configured
            Map<String, Object> verifyResult = null;
            if (verifyCommand != null) {
                appendActivityStep(activity, "verify", verifyCommand, "running", "Running verification gate...");
                notifyUpdated();
                verifyResult = runVerifyCommand(workDir, verifyCommand, verifyTimeoutSec);
                int exitCode = ((Number) verifyResult.get("exitCode")).intValue();
                boolean passed = exitCode == 0;
                completeLastToolStep(activity, verifyCommand);
                activity.put("verifyResult", verifyResult);
                io.github.lnyocly.ai4j.harness.EvidenceRecord verifyEvid = gateway.recordEvidence(HarnessEvidenceSpec.builder()
                        .scopeKey(controlPlane.getScopeKey())
                        .taskId(taskId)
                        .executionId(executionId)
                        .kind("verify-command")
                        .location("cmd://" + verifyCommand)
                        .summary("[EXIT " + exitCode + "] " + verifyCommand + " (" + verifyResult.get("durationMs") + "ms) "
                                + clip(String.valueOf(verifyResult.get("outputTail")), 280))
                        .build(), HarnessActor.system("verification-gate"));
                recordedEvidenceIds.add(verifyEvid.getEvidenceId());
                if (!passed) {
                    activity.put("verifyFailed", Boolean.TRUE);
                }
            }

            Map<String, Object> submissionMap = null;
            Map<String, Object> reviewMap = null;
            if (autoSubmit) {
                StringBuilder notes = new StringBuilder();
                notes.append("Executed by Dispatched Worker `").append(workerName)
                        .append("` via `").append(runtimeType).append("` runtime `").append(runtimeId)
                        .append("` in ").append(elapsed).append("ms.");
                if (worktreeBranch != null) {
                    notes.append(" Worktree branch: `").append(worktreeBranch).append("` (`").append(worktreePath).append("`).");
                }
                if (diffStat != null && !diffStat.isEmpty()) {
                    notes.append(" Git diff: ").append(clip(diffStat, 220));
                }
                if (verifyResult != null) {
                    notes.append(" Verify `").append(verifyCommand).append("` exited with code ")
                            .append(verifyResult.get("exitCode")).append(".");
                }

                ObjectNode subP = CliJson.newObject();
                subP.put("taskId", taskId);
                subP.put("executionId", executionId);
                subP.put("actor", "agent:worker:" + workerName);
                subP.put("completionClaim", clip(output, 260));
                subP.put("verificationNotes", notes.toString());
                ArrayNode evArr = CliJson.newArray();
                for (String eid : recordedEvidenceIds) {
                    evArr.add(eid);
                }
                subP.set("evidenceIds", evArr);
                Map<String, Object> subRes = controlPlane.submitTask(subP);
                @SuppressWarnings("unchecked")
                Map<String, Object> sm = (Map<String, Object>) subRes.get("submission");
                submissionMap = sm;
            }

            finishActivity(activity, "completed", elapsed, output, null);

            if (autoSubmit && autoReview && submissionMap != null) {
                ObjectNode revP = CliJson.newObject();
                revP.put("taskId", taskId);
                revP.put("submissionId", String.valueOf(submissionMap.get("submissionId")));
                revP.put("runtimeInstanceId", "sdk-default");
                if (verifyCommand != null) {
                    revP.put("skipRerunVerify", true);
                }
                reviewMap = dispatchReviewer(revP);
            }

            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("activityId", activityId);
            res.put("category", CATEGORY_WORKER);
            res.put("taskId", taskId);
            res.put("executionId", executionId);
            res.put("runtimeInstanceId", runtimeId);
            res.put("runtimeType", runtimeType);
            res.put("status", "completed");
            res.put("evidenceId", evid.getEvidenceId());
            res.put("evidenceIds", recordedEvidenceIds);
            res.put("durationMs", elapsed);
            res.put("output", output);
            if (worktreePath != null) {
                res.put("worktreePath", worktreePath);
                res.put("worktreeBranch", worktreeBranch);
            }
            if (diffInfo != null && Boolean.TRUE.equals(diffInfo.get("hasChanges"))) {
                res.put("gitDiffStat", diffStat);
                res.put("changedFiles", diffInfo.get("files"));
            }
            if (verifyResult != null) {
                res.put("verifyResult", verifyResult);
            }
            if (submissionMap != null) {
                res.put("submission", submissionMap);
            }
            if (reviewMap != null) {
                res.put("autoReview", reviewMap);
            }
            asyncWorkerResults.put(activityId, res);
            return res;
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - started;
            finishActivity(activity, "failed", elapsed, null, safeErr(ex));
            Map<String, Object> errRes = new LinkedHashMap<String, Object>();
            errRes.put("activityId", activityId);
            errRes.put("taskId", taskId);
            errRes.put("executionId", executionId);
            errRes.put("status", "failed");
            errRes.put("error", safeErr(ex));
            errRes.put("durationMs", elapsed);
            asyncWorkerResults.put(activityId, errRes);
            throw new IllegalStateException("Dispatched Worker failed: " + safeErr(ex), ex);
        }
    }

    /**
     * Wait for one or more async Dispatched Workers to complete and collect their results/worktree diffs.
     */
    Map<String, Object> waitWorkers(ObjectNode params) {
        List<String> targetIds = stringList(params, "activityIds");
        String singleId = optStr(params, "activityId");
        if (singleId != null && !targetIds.contains(singleId)) {
            targetIds.add(singleId);
        }
        if (targetIds.isEmpty()) {
            targetIds.addAll(asyncWorkerFutures.keySet());
        }
        String mode = firstNonBlank(optStr(params, "mode"), "all");
        boolean waitAny = "any".equalsIgnoreCase(mode);
        int timeoutSec = clampInt(params != null && params.has("timeoutSeconds") ? params.get("timeoutSeconds").asInt(120) : 120, 1, 600);
        long deadline = System.currentTimeMillis() + timeoutSec * 1000L;

        while (true) {
            int doneCount = 0;
            for (String id : targetIds) {
                Future<Map<String, Object>> f = asyncWorkerFutures.get(id);
                if (asyncWorkerResults.containsKey(id) || f == null || f.isDone()) {
                    doneCount++;
                }
            }
            if (targetIds.isEmpty() || doneCount == targetIds.size() || (waitAny && doneCount > 0)) {
                break;
            }
            if (System.currentTimeMillis() >= deadline) {
                break;
            }
            try {
                Thread.sleep(150L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        List<Map<String, Object>> completed = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> running = new ArrayList<Map<String, Object>>();
        for (String id : targetIds) {
            Future<Map<String, Object>> f = asyncWorkerFutures.get(id);
            Map<String, Object> cached = asyncWorkerResults.get(id);
            if (cached != null) {
                completed.add(cached);
                continue;
            }
            if (f != null && f.isDone()) {
                try {
                    Map<String, Object> r = f.get();
                    if (r != null) {
                        asyncWorkerResults.put(id, r);
                        completed.add(r);
                    }
                } catch (Exception ex) {
                    Map<String, Object> err = new LinkedHashMap<String, Object>();
                    err.put("activityId", id);
                    err.put("status", "failed");
                    err.put("error", safeErr(ex.getCause() != null ? ex.getCause() : ex));
                    completed.add(err);
                }
            } else {
                Map<String, Object> r = new LinkedHashMap<String, Object>();
                r.put("activityId", id);
                r.put("status", "running");
                for (Map<String, Object> act : activities) {
                    if (id.equals(act.get("id"))) {
                        r.put("taskId", act.get("taskId"));
                        r.put("label", act.get("label"));
                        r.put("liveOutput", act.get("liveOutput"));
                        break;
                    }
                }
                running.add(r);
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("completed", completed);
        out.put("running", running);
        out.put("allDone", running.isEmpty());
        out.put("timedOut", !running.isEmpty() && (!waitAny || completed.isEmpty()));
        return out;
    }

    /**
     * Merges a task's isolated Git worktree branch back into the main workspace branch cleanly
     * (auto-committing dirty worktree edits, aborting safely on conflict, optionally cleaning up
     * the worktree &amp; temporary branch, and recording durable {@code git-merge} Evidence).
     */
    Map<String, Object> mergeTaskWorktree(ObjectNode params) {
        String taskId = requiredStr(params, "taskId");
        String strategy = firstNonBlank(optStr(params, "strategy"), "merge");
        boolean squash = "squash".equalsIgnoreCase(strategy);
        boolean cleanup = !params.has("cleanup") || params.get("cleanup").asBoolean(true);
        boolean dryRun = params.has("dryRun") && params.get("dryRun").asBoolean(false);
        String explicitBranch = optStr(params, "branch");
        String customMsg = optStr(params, "commitMessage");

        if (!isGitRepository(workspacePath)) {
            throw new IllegalStateException("Workspace is not a Git repository: " + workspacePath);
        }

        Map<String, String> binding = taskWorktreeBindings.get(taskId);
        Path wtDir = null;
        String branch = explicitBranch;
        if (binding != null) {
            if (binding.get("path") != null) {
                wtDir = Paths.get(binding.get("path")).toAbsolutePath().normalize();
            }
            if (branch == null) {
                branch = binding.get("branch");
            }
        }
        if (wtDir == null) {
            String fullSanitized = taskId.replaceAll("[^a-zA-Z0-9._-]+", "-");
            String shortId = fullSanitized.length() > 36 ? fullSanitized.substring(0, 36) : fullSanitized;
            List<String> candidateNames = Arrays.asList(
                    fullSanitized.startsWith("task-") ? fullSanitized : ("task-" + fullSanitized),
                    shortId.startsWith("task-") ? shortId : ("task-" + shortId));
            for (String wtName : candidateNames) {
                Path candidate = workspacePath.resolve(".worktrees").resolve(wtName.toLowerCase(Locale.ROOT)).toAbsolutePath().normalize();
                if (Files.isDirectory(candidate)) {
                    wtDir = candidate;
                    if (branch == null) {
                        Map<String, Object> brOut = runProcess(wtDir, Arrays.asList("git", "rev-parse", "--abbrev-ref", "HEAD"), 10);
                        String detected = brOut == null ? null : safeTrim(String.valueOf(brOut.get("output")));
                        branch = (detected != null && !"HEAD".equals(detected)) ? detected : ("harness/" + wtName);
                    }
                    break;
                }
            }
            // Fallback: resolve worktree directory directly from `git worktree list --porcelain` by branch name
            if (wtDir == null && branch != null) {
                Map<String, Object> wtList = runProcess(workspacePath, Arrays.asList("git", "worktree", "list", "--porcelain"), 10);
                if (wtList != null && wtList.get("output") != null) {
                    String currentPath = null;
                    String targetRef = "refs/heads/" + branch;
                    for (String line : String.valueOf(wtList.get("output")).split("\\r?\\n")) {
                        String trimmed = line.trim();
                        if (trimmed.startsWith("worktree ")) {
                            currentPath = trimmed.substring("worktree ".length()).trim();
                        } else if (trimmed.startsWith("branch ") && currentPath != null) {
                            String brRef = trimmed.substring("branch ".length()).trim();
                            if (targetRef.equals(brRef) || branch.equals(brRef)) {
                                Path p = Paths.get(currentPath).toAbsolutePath().normalize();
                                if (Files.isDirectory(p)) {
                                    wtDir = p;
                                    break;
                                }
                            }
                        } else if (trimmed.isEmpty()) {
                            currentPath = null;
                        }
                    }
                }
            }
        }
        if (wtDir == null || !Files.isDirectory(wtDir)) {
            throw new IllegalArgumentException("No active Git worktree found for task: " + taskId);
        }
        if (branch == null) {
            throw new IllegalArgumentException("Could not determine Git branch for worktree: " + wtDir);
        }

        TaskRecord task = controlPlane.getGateway().getTask(taskId);
        String commitMsg = customMsg != null
                ? customMsg
                : ("harness(" + taskId + "): " + (task != null && task.getTitle() != null ? clip(task.getTitle(), 64) : "merge worktree changes"));

        // 1. Check worktree dirty status and auto-commit isolated edits (unless dryRun)
        Map<String, Object> wtStatus = runProcess(wtDir, Arrays.asList("git", "status", "--short"), 15);
        String dirtyText = wtStatus == null ? "" : String.valueOf(wtStatus.get("output")).trim();
        boolean autoCommitted = false;
        if (!dirtyText.isEmpty() && !dryRun) {
            runProcess(wtDir, Arrays.asList("git", "add", "-A"), 20);
            Map<String, Object> commitOut = runProcess(wtDir, Arrays.asList(
                    "git", "-c", "user.name=AI4J Harness", "-c", "user.email=harness@ai4j.local",
                    "commit", "-m", commitMsg), 20);
            if (commitOut == null || ((Number) commitOut.get("exitCode")).intValue() != 0) {
                throw new IllegalStateException("Failed to commit changes inside worktree: "
                        + (commitOut == null ? "unknown" : commitOut.get("output")));
            }
            autoCommitted = true;
        }

        // 2. Compute diff stat against current HEAD
        Map<String, Object> diffStatRes = runProcess(workspacePath, Arrays.asList("git", "diff", "--stat", "HEAD..." + branch), 15);
        String diffStat = diffStatRes == null ? "" : String.valueOf(diffStatRes.get("output")).trim();
        if (dryRun && !dirtyText.isEmpty()) {
            diffStat = diffStat.isEmpty() ? dirtyText : (diffStat + "\n" + dirtyText);
        }
        if (dryRun) {
            Map<String, Object> preview = new LinkedHashMap<String, Object>();
            preview.put("ok", Boolean.TRUE);
            preview.put("dryRun", Boolean.TRUE);
            preview.put("taskId", taskId);
            preview.put("branch", branch);
            preview.put("worktreePath", wtDir.toString());
            preview.put("hasUncommittedWorktreeEdits", !dirtyText.isEmpty());
            preview.put("diffStat", diffStat.isEmpty() ? dirtyText : diffStat);
            return preview;
        }

        // 3. Merge into main workspace branch cleanly with automatic conflict rollback
        List<String> mergeCmd = squash
                ? Arrays.asList("git", "merge", "--squash", branch)
                : Arrays.asList("git", "-c", "user.name=AI4J Harness", "-c", "user.email=harness@ai4j.local",
                        "merge", "--no-ff", branch, "-m", commitMsg);
        Map<String, Object> mergeOut = runProcess(workspacePath, mergeCmd, 30);
        int mergeExit = mergeOut == null ? -1 : ((Number) mergeOut.get("exitCode")).intValue();
        if (mergeExit != 0) {
            // Roll back safely so main working tree stays clean
            runProcess(workspacePath, Arrays.asList("git", "merge", "--abort"), 15);
            Map<String, Object> conflictRes = new LinkedHashMap<String, Object>();
            conflictRes.put("ok", Boolean.FALSE);
            conflictRes.put("conflicted", Boolean.TRUE);
            conflictRes.put("taskId", taskId);
            conflictRes.put("branch", branch);
            conflictRes.put("worktreePath", wtDir.toString());
            conflictRes.put("error", mergeOut == null ? "git merge failed" : clip(String.valueOf(mergeOut.get("output")), 400));
            return conflictRes;
        }
        if (squash) {
            Map<String, Object> sqCommit = runProcess(workspacePath, Arrays.asList(
                    "git", "-c", "user.name=AI4J Harness", "-c", "user.email=harness@ai4j.local",
                    "commit", "-m", commitMsg), 20);
            if (sqCommit == null || ((Number) sqCommit.get("exitCode")).intValue() != 0) {
                throw new IllegalStateException("Squash commit failed: "
                        + (sqCommit == null ? "unknown" : sqCommit.get("output")));
            }
        }

        // 4. Optional worktree + branch cleanup
        boolean cleaned = false;
        String cleanupWarning = null;
        if (cleanup) {
            try {
                WorktreeToolsExecutor wtExec = new WorktreeToolsExecutor(workspacePath);
                wtExec.exitWorktree(wtDir.toString(), true, true, branch);
                taskWorktreeBindings.remove(taskId);
                cleaned = true;
            } catch (Exception ex) {
                cleanupWarning = safeErr(ex);
            }
        }

        // 5. Record durable git-merge Evidence
        String execId = task == null ? null : task.getLastExecutionId();
        io.github.lnyocly.ai4j.harness.EvidenceRecord ev = controlPlane.getGateway().recordEvidence(
                HarnessEvidenceSpec.builder()
                        .scopeKey(controlPlane.getScopeKey())
                        .taskId(taskId)
                        .executionId(execId)
                        .kind("git-merge")
                        .location("git://merged/" + branch)
                        .summary("Merged `" + branch + "` (" + strategy + ", cleaned=" + cleaned + ") " + clip(diffStat, 240))
                        .build(),
                HarnessActor.system("worktree-merger"));
        controlPlane.notifyExternalStateChanged();

        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("ok", Boolean.TRUE);
        res.put("taskId", taskId);
        res.put("branch", branch);
        res.put("strategy", strategy);
        res.put("autoCommitted", autoCommitted);
        res.put("cleaned", Boolean.valueOf(cleaned));
        res.put("cleanedUp", Boolean.valueOf(cleaned));
        if (cleanupWarning != null) {
            res.put("cleanupWarning", cleanupWarning);
        }
        res.put("diffStat", diffStat);
        res.put("evidenceId", ev.getEvidenceId());
        return res;
    }

    // ---- 4. Independent Closeout Reviewer (Task-Bound Worker with Hard Verification Gate) ----

    Map<String, Object> dispatchReviewer(ObjectNode params) {
        String taskId = optStr(params, "taskId");
        String submissionId = optStr(params, "submissionId");
        String runtimeId = firstNonBlank(optStr(params, "runtimeInstanceId"), "sdk-default");
        String explicitVerifyCmd = optStr(params, "verifyCommand");
        boolean skipRerunVerify = params != null && params.has("skipRerunVerify") && params.get("skipRerunVerify").asBoolean(false);
        int verifyTimeoutSec = clampInt(params != null && params.has("verifyTimeoutSeconds") ? params.get("verifyTimeoutSeconds").asInt(120) : 120, 5, 600);

        HarnessCommandGateway gateway = controlPlane.getGateway();
        HarnessState state = gateway.getState();

        SubmissionRecord submission = null;
        if (submissionId != null) {
            submission = state.getSubmissions().get(submissionId);
        } else if (taskId != null) {
            TaskRecord t = gateway.getTask(taskId);
            if (t != null && t.getSubmissionId() != null) {
                submission = state.getSubmissions().get(t.getSubmissionId());
            }
        }
        if (submission == null) {
            throw new IllegalArgumentException("No submitted execution found to review");
        }
        String resolvedTaskId = submission.getTaskId();
        TaskRecord task = gateway.getTask(resolvedTaskId);
        Map<String, Object> runtime = resolveRuntime(runtimeId);
        String runtimeType = String.valueOf(runtime.get("runtimeType"));

        // Resolve worktree if the worker ran in an isolated worktree
        Path reviewWorkDir = workspacePath;
        Map<String, String> wt = taskWorktreeBindings.get(resolvedTaskId);
        if (wt != null && wt.get("path") != null && Files.isDirectory(Paths.get(wt.get("path")))) {
            reviewWorkDir = Paths.get(wt.get("path")).toAbsolutePath().normalize();
        }

        // Gather real Evidence records & detect any failed machine verify-command evidence
        StringBuilder evidenceContext = new StringBuilder();
        boolean hardGateFailed = false;
        String hardGateReason = null;
        boolean hasVerifyEvidence = false;
        if (submission.getEvidenceIds() != null) {
            for (String eid : submission.getEvidenceIds()) {
                io.github.lnyocly.ai4j.harness.EvidenceRecord ev = state.getEvidence().get(eid);
                if (ev != null) {
                    evidenceContext.append("- [").append(ev.getKind()).append("] ").append(ev.getLocation())
                            .append(": ").append(ev.getSummary()).append("\n");
                    if ("verify-command".equals(ev.getKind())) {
                        hasVerifyEvidence = true;
                        String s = ev.getSummary() == null ? "" : ev.getSummary();
                        if (s.startsWith("[EXIT ") && !s.startsWith("[EXIT 0]")) {
                            hardGateFailed = true;
                            hardGateReason = s;
                        }
                    }
                }
            }
        }

        // Run explicit verification command if requested (or stored for this task and not yet run)
        String verifyCmdToRun = explicitVerifyCmd != null ? explicitVerifyCmd
                : (!skipRerunVerify && !hasVerifyEvidence ? taskVerifyCommands.get(resolvedTaskId) : null);
        Map<String, Object> verifyResult = null;
        if (verifyCmdToRun != null) {
            verifyResult = runVerifyCommand(reviewWorkDir, verifyCmdToRun, verifyTimeoutSec);
            int exitCode = ((Number) verifyResult.get("exitCode")).intValue();
            String summary = "[EXIT " + exitCode + "] " + verifyCmdToRun + " (" + verifyResult.get("durationMs") + "ms) "
                    + clip(String.valueOf(verifyResult.get("outputTail")), 280);
            gateway.recordEvidence(HarnessEvidenceSpec.builder()
                    .scopeKey(controlPlane.getScopeKey())
                    .taskId(resolvedTaskId)
                    .executionId(submission.getExecutionId())
                    .kind("verify-command")
                    .location("cmd://" + verifyCmdToRun)
                    .summary(summary)
                    .build(), HarnessActor.system("closeout-reviewer"));
            evidenceContext.append("- [verify-command (reviewer)] ").append(summary).append("\n");
            if (exitCode != 0) {
                hardGateFailed = true;
                hardGateReason = summary;
            }
        }

        // Capture real live git diff stat + bounded preview
        Map<String, Object> diffInfo = captureGitDiff(reviewWorkDir);

        Map<String, Object> activity = beginActivity(
                CATEGORY_WORKER, "closeout-reviewer [" + runtimeType + "]",
                runtimeId, runtimeType, resolvedTaskId, submission.getExecutionId(),
                "Independent Review of " + (task == null ? resolvedTaskId : task.getTitle()));
        if (wt != null && wt.get("path") != null) {
            activity.put("worktreePath", wt.get("path"));
            activity.put("worktreeBranch", wt.get("branch"));
        }
        long started = System.currentTimeMillis();
        try {
            String reviewSys = "You are an independent read-only `closeout-reviewer` Agent (separate from the executor). "
                    + "Evaluate whether the submitted delivery genuinely satisfies the task goal based on real git diff, "
                    + "machine verification command exit codes, and workspace files. Never trust unverified claims. "
                    + "Start your reply with EXACTLY `VERDICT: APPROVED` or `VERDICT: CHANGES_REQUESTED` on the first line, "
                    + "followed by a concise objective rationale.";
            StringBuilder reviewPrompt = new StringBuilder();
            reviewPrompt.append("Task: ").append(task == null ? resolvedTaskId : task.getTitle())
                    .append("\nGoal: ").append(task == null ? "" : task.getGoal())
                    .append("\nSubmission ID: ").append(submission.getSubmissionId())
                    .append("\nSubmission Digest: ").append(submission.getSubmissionDigest())
                    .append("\nCompletion Claim: ").append(submission.getCompletionClaim())
                    .append("\nVerification Notes: ").append(submission.getVerificationNotes());
            if (evidenceContext.length() > 0) {
                reviewPrompt.append("\n\nRecorded Evidence:\n").append(evidenceContext);
            }
            if (diffInfo != null && Boolean.TRUE.equals(diffInfo.get("hasChanges"))) {
                reviewPrompt.append("\n\nReal Git Diff Stat:\n").append(diffInfo.get("stat"));
                if (diffInfo.get("preview") != null) {
                    reviewPrompt.append("\n\nGit Diff Preview:\n").append(diffInfo.get("preview"));
                }
            }
            if (hardGateFailed) {
                reviewPrompt.append("\n\n[HARD VERIFICATION GATE FAILED]: ").append(hardGateReason);
            }

            String output = invokeRuntime(runtime, reviewSys, reviewPrompt.toString(), activity, true, true, reviewWorkDir, DEFAULT_REVIEW_MAX_STEPS);
            long elapsed = System.currentTimeMillis() - started;

            ReviewVerdict verdict = hardGateFailed ? ReviewVerdict.CHANGES_REQUESTED : parseStrictReviewVerdict(output);
            String finalOutput = hardGateFailed
                    ? ("[HARD GATE FAILED: " + clip(hardGateReason, 180) + "]\n" + output)
                    : output;

            // In `strict` / consent-required mode, record an ExecutionReviewRecord;
            // in `standard` mode, record a standard ReviewRecord so task can close cleanly without forcing manual human consent!
            HarnessActor reviewerActor = HarnessActor.system("closeout-reviewer");
            Object recorded;
            if (controlPlane.isConsentRequired()) {
                ExecutionReviewRecord er = gateway.submitExecutionReview(ExecutionReviewSpec.builder()
                        .submissionId(submission.getSubmissionId())
                        .submissionDigest(submission.getSubmissionDigest())
                        .verdict(verdict)
                        .findingsSummary(clip(finalOutput, 320))
                        .rationale(clip(finalOutput, 600))
                        .build(), reviewerActor);
                recorded = HarnessJson.convert(er, Object.class);
            } else {
                ReviewRecord rr = gateway.reviewSubmission(
                        submission.getSubmissionId(), verdict, clip(finalOutput, 320), clip(finalOutput, 500), reviewerActor);
                recorded = HarnessJson.convert(rr, Object.class);
            }

            finishActivity(activity, "completed", elapsed, finalOutput, null);
            controlPlane.notifyExternalStateChanged();

            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("activityId", activity.get("id"));
            res.put("category", CATEGORY_WORKER);
            res.put("role", "reviewer");
            res.put("taskId", resolvedTaskId);
            res.put("submissionId", submission.getSubmissionId());
            res.put("verdict", verdict.name());
            res.put("hardGateFailed", hardGateFailed);
            if (verifyResult != null) {
                res.put("verifyResult", verifyResult);
            }
            if (diffInfo != null && Boolean.TRUE.equals(diffInfo.get("hasChanges"))) {
                res.put("gitDiffStat", diffInfo.get("stat"));
            }
            res.put("review", recorded);
            res.put("output", finalOutput);
            res.put("durationMs", elapsed);
            return res;
        } catch (Exception ex) {
            long elapsed = System.currentTimeMillis() - started;
            finishActivity(activity, "failed", elapsed, null, safeErr(ex));
            throw new IllegalStateException("Independent Reviewer failed: " + safeErr(ex), ex);
        }
    }

    static ReviewVerdict parseStrictReviewVerdict(String output) {
        if (output == null || output.trim().isEmpty()) {
            return ReviewVerdict.CHANGES_REQUESTED;
        }
        String[] lines = output.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String upper = trimmed.toUpperCase(Locale.ROOT);
            if (upper.contains("CHANGES_REQUESTED") || upper.contains("REJECTED") || upper.contains("FAIL")) {
                return ReviewVerdict.CHANGES_REQUESTED;
            }
            if (upper.startsWith("VERDICT:") && upper.contains("APPROVED")) {
                return ReviewVerdict.APPROVED;
            }
            if (upper.equals("APPROVED")) {
                return ReviewVerdict.APPROVED;
            }
            break;
        }
        String fullUpper = output.toUpperCase(Locale.ROOT);
        if (fullUpper.contains("VERDICT: CHANGES_REQUESTED") || fullUpper.contains("VERDICT: REJECTED")) {
            return ReviewVerdict.CHANGES_REQUESTED;
        }
        if (fullUpper.contains("VERDICT: APPROVED")) {
            return ReviewVerdict.APPROVED;
        }
        return ReviewVerdict.CHANGES_REQUESTED;
    }

    Map<String, String> ensureTaskWorktree(String taskId, String customBranch) {
        try {
            if (!isGitRepository(workspacePath)) {
                return null;
            }
            String shortId = taskId == null ? ("wt-" + System.currentTimeMillis())
                    : taskId.replaceAll("[^a-zA-Z0-9._-]+", "-");
            if (shortId.length() > 36) {
                shortId = shortId.substring(0, 36);
            }
            String wtName = shortId.startsWith("task-") ? shortId : ("task-" + shortId);
            String branch = customBranch != null ? customBranch : ("harness/" + wtName);
            Path expectedDir = workspacePath.resolve(".worktrees").resolve(wtName.toLowerCase(Locale.ROOT)).toAbsolutePath().normalize();
            if (Files.isDirectory(expectedDir)) {
                Map<String, String> existing = new LinkedHashMap<String, String>();
                existing.put("name", wtName);
                existing.put("path", expectedDir.toString());
                existing.put("branch", branch);
                return existing;
            }
            WorktreeToolsExecutor wtExec = new WorktreeToolsExecutor(workspacePath);
            Map<String, Object> created = wtExec.enterWorktree(wtName, branch);
            Map<String, String> out = new LinkedHashMap<String, String>();
            out.put("name", String.valueOf(created.get("name")));
            out.put("path", String.valueOf(created.get("path")));
            out.put("branch", String.valueOf(created.get("branch")));
            return out;
        } catch (IOException | InterruptedException | RuntimeException ignored) {
            return null;
        }
    }

    static boolean isGitRepository(Path dir) {
        if (dir == null) return false;
        Path cur = dir.toAbsolutePath().normalize();
        for (int i = 0; i < 6 && cur != null; i++) {
            if (Files.exists(cur.resolve(".git"))) {
                return true;
            }
            cur = cur.getParent();
        }
        return false;
    }

    static Map<String, Object> captureGitDiff(Path dir) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("hasChanges", Boolean.FALSE);
        if (!isGitRepository(dir)) {
            return result;
        }
        try {
            Map<String, Object> statusOut = runProcess(dir, Arrays.asList("git", "status", "--short"), 15);
            String statusText = statusOut == null ? "" : String.valueOf(statusOut.get("output")).trim();
            if (statusText.isEmpty()) {
                return result;
            }
            List<String> changedFiles = new ArrayList<String>();
            for (String line : statusText.split("\\r?\\n")) {
                String t = line.trim();
                if (t.length() >= 3) {
                    String pathPart = t.substring(2).trim();
                    int arrow = pathPart.indexOf(" -> ");
                    if (arrow >= 0) {
                        pathPart = pathPart.substring(arrow + 4).trim();
                    }
                    if (!pathPart.isEmpty()) {
                        changedFiles.add(pathPart);
                    }
                }
            }
            Map<String, Object> statOut = runProcess(dir, Arrays.asList("git", "diff", "--stat"), 15);
            String statText = statOut == null ? "" : String.valueOf(statOut.get("output")).trim();
            if (statText.isEmpty()) {
                statText = statusText;
            }
            Map<String, Object> diffOut = runProcess(dir, Arrays.asList("git", "diff", "--no-color"), 15);
            String diffText = diffOut == null ? "" : String.valueOf(diffOut.get("output"));
            if (diffText.length() > 2400) {
                diffText = diffText.substring(0, 2400) + "\n... (diff truncated)";
            }
            result.put("hasChanges", Boolean.TRUE);
            result.put("files", changedFiles);
            result.put("stat", statText);
            result.put("preview", diffText.trim().isEmpty() ? statusText : diffText);
            return result;
        } catch (RuntimeException ignored) {
            return result;
        }
    }

    static Map<String, Object> runVerifyCommand(Path dir, String command, int timeoutSec) {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> cmd = isWindows
                ? Arrays.asList("cmd.exe", "/c", command)
                : Arrays.asList("sh", "-c", command);
        long start = System.currentTimeMillis();
        Map<String, Object> procRes = runProcess(dir, cmd, timeoutSec);
        long dur = System.currentTimeMillis() - start;
        int exitCode = procRes == null ? -1 : ((Number) procRes.get("exitCode")).intValue();
        String output = procRes == null ? "Failed to launch verification command" : String.valueOf(procRes.get("output"));
        String tail = output.length() > 2000 ? output.substring(output.length() - 2000) : output;
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("command", command);
        out.put("exitCode", exitCode);
        out.put("passed", exitCode == 0);
        out.put("durationMs", dur);
        out.put("outputTail", tail.trim());
        return out;
    }

    private static Map<String, Object> runProcess(Path dir, List<String> cmd, int timeoutSec) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            if (dir != null && Files.isDirectory(dir)) {
                pb.directory(dir.toFile());
            }
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            final StringBuilder buf = new StringBuilder();
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (buf.length() < 64000) {
                                if (buf.length() > 0) buf.append('\n');
                                buf.append(line);
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
            }, "ai4j-verify-reader");
            reader.setDaemon(true);
            reader.start();
            boolean finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS);
            int code;
            if (!finished) {
                proc.destroyForcibly();
                code = -1;
                buf.append("\n[Command timed out after ").append(timeoutSec).append("s]");
            } else {
                code = proc.exitValue();
            }
            reader.join(1000L);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("exitCode", code);
            out.put("output", buf.toString());
            return out;
        } catch (Exception ex) {
            Map<String, Object> err = new LinkedHashMap<String, Object>();
            err.put("exitCode", -1);
            err.put("output", safeErr(ex));
            return err;
        }
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    // ---- Pluggable Runtime Transport Invocation (ai4j-sdk / ACP STDIO / A2A HTTP+SSE) ----

    private String invokeRuntime(Map<String, Object> runtime, String systemPrompt, String userPrompt) throws Exception {
        return invokeRuntime(runtime, systemPrompt, userPrompt, null, false, false, workspacePath, DEFAULT_CODING_MAX_STEPS);
    }

    private String invokeRuntime(Map<String, Object> runtime,
                                 String systemPrompt,
                                 String userPrompt,
                                 Map<String, Object> activity,
                                 boolean enableTools,
                                 boolean readOnly) throws Exception {
        return invokeRuntime(runtime, systemPrompt, userPrompt, activity, enableTools, readOnly, workspacePath,
                readOnly ? DEFAULT_REVIEW_MAX_STEPS : DEFAULT_CODING_MAX_STEPS);
    }

    private String invokeRuntime(Map<String, Object> runtime,
                                 String systemPrompt,
                                 String userPrompt,
                                 Map<String, Object> activity,
                                 boolean enableTools,
                                 boolean readOnly,
                                 Path workingDir,
                                 int maxSteps) throws Exception {
        Path effectiveDir = workingDir == null ? workspacePath : workingDir.toAbsolutePath().normalize();
        String type = String.valueOf(runtime.get("runtimeType"));
        if (RUNTIME_ACP.equalsIgnoreCase(type)) {
            return invokeAcpRuntime(runtime, systemPrompt + "\n\n" + userPrompt, activity, effectiveDir);
        }
        if (RUNTIME_A2A.equalsIgnoreCase(type)) {
            return invokeA2aRuntime(runtime, systemPrompt + "\n\n" + userPrompt, activity);
        }
        if (enableTools) {
            return invokeSdkCodingAgentRuntime(runtime, systemPrompt, userPrompt, activity, readOnly, effectiveDir, maxSteps);
        }
        return invokeSdkRuntime(runtime, systemPrompt, userPrompt);
    }

    /**
     * Real in-process {@code ai4j-sdk} CodingAgent worker equipped with workspace tools (read/glob/grep
     * for read-only reviewers &amp; subagents; full FS/edit/patch/bash tools for coding workers) running in
     * {@code effectiveDir} (main workspace or isolated Git worktree) with configurable deep step budget,
     * auto-compaction/auto-continuation for coding workers, and live step/file-change streaming.
     */
    private String invokeSdkCodingAgentRuntime(Map<String, Object> runtime,
                                               String systemPrompt,
                                               String userPrompt,
                                               final Map<String, Object> activity,
                                               boolean readOnly,
                                               Path effectiveDir,
                                               int maxSteps) throws Exception {
        AgentModelClient client = modelClientSupplier == null ? null : modelClientSupplier.get();
        if (client == null) {
            throw new IllegalStateException("Active ai4j-sdk model client is not configured yet");
        }
        String overrideModel = runtime.get("model") == null ? null : safeTrim(String.valueOf(runtime.get("model")));
        String effectiveModel = firstNonBlank(overrideModel, activeModelSupplier == null ? null : activeModelSupplier.get());
        if (effectiveModel == null) {
            throw new IllegalStateException("Active ai4j-sdk model is not configured yet");
        }

        WorkspaceContext wsCtx = WorkspaceContext.builder()
                .rootPath((effectiveDir == null ? workspacePath : effectiveDir).toString())
                .build();
        CodingAgentOptions codingOpts = CodingAgentOptions.builder()
                .includeBuiltInTools(true)
                .autoCompactEnabled(!readOnly)
                .autoContinueEnabled(!readOnly)
                .build();
        int effectiveSteps = clampInt(maxSteps, 4, 120);
        AgentOptions agentOpts = AgentOptions.builder()
                .maxSteps(effectiveSteps)
                .stream(true)
                .build();
        Set<String> readOnlyTools = new HashSet<String>(Arrays.asList("read_file", "glob", "grep"));

        CodingAgent workerAgent = CodingAgents.builder()
                .modelClient(client)
                .model(effectiveModel)
                .workspaceContext(wsCtx)
                .codingOptions(codingOpts)
                .agentOptions(agentOpts)
                .instructions(systemPrompt)
                .permissionPolicy(readOnly
                        ? AgentPermissionPolicies.allowTools(readOnlyTools)
                        : AgentPermissionPolicies.allowAll())
                .build();

        final long[] lastEmitAt = new long[]{0L};
        final StringBuilder liveBuf = new StringBuilder();
        CodingAgentResult result = workerAgent.runStream(
                CodingAgentRequest.builder().input(userPrompt).build(),
                new AgentListener() {
                    @Override
                    public void onEvent(AgentEvent event) {
                        if (event == null || activity == null) {
                            return;
                        }
                        AgentEventType et = event.getType();
                        if (et == AgentEventType.TOOL_CALL) {
                            String toolName = extractEventToolName(event);
                            String argSummary = extractEventSummary(event);
                            appendActivityStep(activity, "tool", toolName, "running", argSummary);
                            trackChangedFileFromEvent(activity, toolName, event);
                            notifyUpdated();
                        } else if (et == AgentEventType.TOOL_RESULT) {
                            String toolName = extractEventToolName(event);
                            completeLastToolStep(activity, toolName);
                            notifyUpdated();
                        } else if (et == AgentEventType.MODEL_RESPONSE) {
                            String msg = event.getMessage();
                            if (msg != null && !msg.isEmpty()) {
                                liveBuf.append(msg);
                                activity.put("liveOutput", clip(liveBuf.toString(), 4000));
                                long now = System.currentTimeMillis();
                                if (now - lastEmitAt[0] >= 400L) {
                                    lastEmitAt[0] = now;
                                    notifyUpdated();
                                }
                            }
                        }
                    }
                }
        );
        String text = result == null ? null : result.getOutputText();
        if ((text == null || text.trim().isEmpty()) && liveBuf.length() > 0) {
            text = liveBuf.toString();
        }
        return text == null || text.trim().isEmpty() ? "(empty response)" : text.trim();
    }

    private static String extractEventToolName(AgentEvent event) {
        Object payload = event.getPayload();
        if (payload instanceof AgentToolCall) {
            return ((AgentToolCall) payload).getName();
        }
        if (payload instanceof Map) {
            Object n = ((Map<?, ?>) payload).get("name");
            if (n != null) return String.valueOf(n);
        }
        return firstNonBlank(event.getMessage(), "tool");
    }

    private static String extractEventSummary(AgentEvent event) {
        Object payload = event.getPayload();
        if (payload instanceof AgentToolCall) {
            return clip(((AgentToolCall) payload).getArguments(), 120);
        }
        return clip(event.getMessage(), 120);
    }

    @SuppressWarnings("unchecked")
    private static void trackChangedFileFromEvent(Map<String, Object> activity, String toolName, AgentEvent event) {
        if (toolName == null || activity == null) return;
        String lower = toolName.toLowerCase(Locale.ROOT);
        if (!"write_file".equals(lower) && !"edit".equals(lower) && !"apply_patch".equals(lower)) {
            return;
        }
        Object payload = event.getPayload();
        if (payload instanceof AgentToolCall) {
            ObjectNode args = CliJson.parseObjectOrNull(((AgentToolCall) payload).getArguments());
            String path = args == null ? null : firstNonBlank(CliJson.getString(args, "path"), CliJson.getString(args, "file_path"));
            if (path != null) {
                Object raw = activity.get("changedFiles");
                if (raw instanceof List) {
                    List<String> files = (List<String>) raw;
                    if (!files.contains(path)) {
                        files.add(path);
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void appendActivityStep(Map<String, Object> activity,
                                           String kind,
                                           String name,
                                           String status,
                                           String summary) {
        if (activity == null) return;
        Object raw = activity.get("steps");
        if (!(raw instanceof List)) return;
        List<Map<String, Object>> steps = (List<Map<String, Object>>) raw;
        Map<String, Object> step = new LinkedHashMap<String, Object>();
        step.put("kind", kind);
        step.put("name", name);
        step.put("status", status);
        step.put("summary", summary);
        step.put("ts", Long.valueOf(System.currentTimeMillis()));
        steps.add(step);
        while (steps.size() > 60) {
            steps.remove(0);
        }
    }

    @SuppressWarnings("unchecked")
    private static void completeLastToolStep(Map<String, Object> activity, String toolName) {
        if (activity == null) return;
        Object raw = activity.get("steps");
        if (!(raw instanceof List)) return;
        List<Map<String, Object>> steps = (List<Map<String, Object>>) raw;
        for (int i = steps.size() - 1; i >= 0; i--) {
            Map<String, Object> st = steps.get(i);
            if ("running".equals(st.get("status"))
                    && (toolName == null || toolName.equals(st.get("name")))) {
                st.put("status", "completed");
                break;
            }
        }
    }

    private String invokeSdkRuntime(Map<String, Object> runtime, String systemPrompt, String userPrompt) throws Exception {
        AgentModelClient client = modelClientSupplier == null ? null : modelClientSupplier.get();
        if (client == null) {
            throw new IllegalStateException("Active ai4j-sdk model client is not configured yet");
        }
        Map<String, Object> userMsg = new LinkedHashMap<String, Object>();
        userMsg.put("type", "message");
        userMsg.put("role", "user");
        userMsg.put("content", userPrompt);

        AgentPrompt.AgentPromptBuilder builder = AgentPrompt.builder()
                .instructions(systemPrompt)
                .items(Collections.<Object>singletonList(userMsg));
        String overrideModel = runtime.get("model") == null ? null : safeTrim(String.valueOf(runtime.get("model")));
        if (overrideModel != null) {
            builder.model(overrideModel);
        }
        AgentModelResult result = client.create(builder.build());
        String text = result == null ? null : result.getOutputText();
        return text == null || text.trim().isEmpty() ? "(empty response)" : text.trim();
    }

    /**
     * Real ACP (Agent Client Protocol) JSON-RPC 2.0 over STDIO Client:
     * spawns the configured external CLI (e.g. {@code ai4j-cli acp}, {@code opencode acp},
     * {@code claude}, {@code codex}, {@code gemini}), performs {@code initialize} ->
     * {@code session/new} -> {@code session/prompt}, and collects streamed {@code session/update}
     * text chunks cleanly.
     */
    String invokeAcpRuntime(Map<String, Object> runtime, String promptText) throws Exception {
        return invokeAcpRuntime(runtime, promptText, null, workspacePath);
    }

    String invokeAcpRuntime(Map<String, Object> runtime, String promptText, Map<String, Object> activity) throws Exception {
        return invokeAcpRuntime(runtime, promptText, activity, workspacePath);
    }

    String invokeAcpRuntime(Map<String, Object> runtime, String promptText, Map<String, Object> activity, Path workingDir) throws Exception {
        Path effectiveDir = workingDir == null ? workspacePath : workingDir.toAbsolutePath().normalize();
        String command = safeTrim(runtime.get("command") == null ? null : String.valueOf(runtime.get("command")));
        if (command == null) {
            throw new IllegalArgumentException("ACP runtime requires a `command`");
        }
        List<String> cmdLine = new ArrayList<String>();
        cmdLine.add(command);
        Object rawArgs = runtime.get("args");
        if (rawArgs instanceof List) {
            for (Object a : (List<?>) rawArgs) {
                if (a != null && !String.valueOf(a).trim().isEmpty()) {
                    cmdLine.add(String.valueOf(a).trim());
                }
            }
        }
        ProcessBuilder pb = new ProcessBuilder(cmdLine);
        pb.directory(effectiveDir.toFile());
        pb.redirectErrorStream(false);
        Process proc = pb.start();
        try {
            BufferedWriter stdin = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));
            BufferedReader stdout = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));

            // 1. ACP initialize
            sendJsonRpc(stdin, 1, "initialize", mapOf("protocolVersion", 1, "clientInfo",
                    mapOf("name", "ai4j-harness-ceo", "version", "2.8.2")));
            readJsonRpcResponse(stdout, 1, null);

            // 2. ACP session/new (prefer local read-only knowledge MCP in TOOL_AUTO; fallback on RPC rejection)
            List<Map<String, Object>> mcpServers = buildExternalAcpKnowledgeMcpServers();
            boolean knowledgeMcpAttached = !mcpServers.isEmpty();
            int nextRpcId = 3;
            ObjectNode sessResp;
            sendJsonRpc(stdin, 2, "session/new", mapOf("cwd", effectiveDir.toString(), "mcpServers", mcpServers));
            try { sessResp = readJsonRpcResponse(stdout, 2, null); } catch (IOException mcpEx) {
                if (!knowledgeMcpAttached || mcpEx.getMessage() == null || !mcpEx.getMessage().startsWith("ACP RPC error:")) { throw mcpEx; }
                knowledgeMcpAttached = false;
                sendJsonRpc(stdin, nextRpcId, "session/new", mapOf("cwd", effectiveDir.toString(), "mcpServers", Collections.emptyList()));
                sessResp = readJsonRpcResponse(stdout, nextRpcId++, null);
            }
            String sessionId = sessResp.path("result").path("sessionId").asText("acp-session-1");
            // 3. ACP session/prompt (skip redundant V1 pre-retrieval when knowledge MCP is attached; append KV-safe Wiki delta if changed)
            String effectivePromptText = knowledgeMcpAttached ? appendExternalAcpWikiDeltaForKnowledge(promptText) : enrichExternalAcpPromptForKnowledge(promptText);
            sendJsonRpc(stdin, nextRpcId, "session/prompt", mapOf("sessionId", sessionId, "prompt", Collections.singletonList(mapOf("type", "text", "text", effectivePromptText))));
            StringBuilder collected = new StringBuilder();
            ObjectNode promptResp = readJsonRpcResponse(stdout, nextRpcId, collected, activity);
            String finalText = collected.toString().trim();
            if (finalText.isEmpty()) {
                String fallback = promptResp.path("result").path("output").asText("");
                if (fallback.isEmpty()) {
                    fallback = promptResp.path("result").toString();
                }
                finalText = fallback;
            }
            return finalText;
        } finally {
            proc.destroy();
            try {
                if (!proc.waitFor(2, TimeUnit.SECONDS)) {
                    proc.destroyForcibly();
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                proc.destroyForcibly();
            }
        }
    }

    private static void sendJsonRpc(BufferedWriter stdin, int id, String method, Map<String, Object> params) throws IOException {
        Map<String, Object> frame = new LinkedHashMap<String, Object>();
        frame.put("jsonrpc", "2.0");
        frame.put("id", id);
        frame.put("method", method);
        frame.put("params", params);
        stdin.write(CliJson.toJson(frame));
        stdin.write("\n");
        stdin.flush();
    }

    private ObjectNode readJsonRpcResponse(BufferedReader stdout, int expectedId, StringBuilder collectedChunks) throws IOException {
        return readJsonRpcResponse(stdout, expectedId, collectedChunks, null);
    }

    private ObjectNode readJsonRpcResponse(BufferedReader stdout,
                                           int expectedId,
                                           StringBuilder collectedChunks,
                                           Map<String, Object> activity) throws IOException {
        String line;
        long lastEmitAt = 0L;
        while ((line = stdout.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) {
                continue;
            }
            ObjectNode msg = CliJson.parseObjectOrNull(trimmed);
            if (msg == null) {
                continue;
            }
            if (collectedChunks != null && "session/update".equals(msg.path("method").asText())) {
                JsonNode update = msg.path("params").path("update");
                String delta = update.path("content").path("text").asText("");
                if (!delta.isEmpty()) {
                    collectedChunks.append(delta);
                    if (activity != null) {
                        activity.put("liveOutput", clip(collectedChunks.toString(), 4000));
                        long now = System.currentTimeMillis();
                        if (now - lastEmitAt >= 400L) {
                            lastEmitAt = now;
                            notifyUpdated();
                        }
                    }
                }
                String toolTitle = update.path("title").asText("");
                String sessionUpdateType = update.path("sessionUpdate").asText("");
                if (activity != null && !toolTitle.isEmpty() && sessionUpdateType.contains("tool")) {
                    appendActivityStep(activity, "tool", toolTitle,
                            "completed".equalsIgnoreCase(update.path("status").asText("")) ? "completed" : "running",
                            clip(update.path("kind").asText(""), 80));
                    notifyUpdated();
                }
            }
            if (msg.has("id") && msg.get("id").asInt(-1) == expectedId) {
                if (msg.has("error") && !msg.get("error").isNull()) {
                    throw new IOException("ACP RPC error: " + msg.get("error").toString());
                }
                return msg;
            }
        }
        throw new IOException("ACP process closed stdout before responding to request #" + expectedId);
    }

    /**
     * Real A2A (Agent2Agent Protocol) JSON-RPC 2.0 Client with SSE streaming:
     * tries {@code tasks/sendSubscribe} (streaming {@code text/event-stream} updates into {@code activity})
     * when {@code activity != null}, and transparently falls back to synchronous {@code tasks/send}.
     */
    String invokeA2aRuntime(Map<String, Object> runtime, String promptText) throws IOException {
        return invokeA2aRuntime(runtime, promptText, null);
    }

    String invokeA2aRuntime(Map<String, Object> runtime, String promptText, Map<String, Object> activity) throws IOException {
        String baseUrl = safeTrim(runtime.get("baseUrl") == null ? null : String.valueOf(runtime.get("baseUrl")));
        if (baseUrl == null) {
            throw new IllegalArgumentException("A2A runtime requires a `baseUrl`");
        }
        String token = runtime.get("token") == null ? "" : String.valueOf(runtime.get("token"));
        String taskId = "a2a_" + UUID.randomUUID().toString().substring(0, 12);

        Map<String, Object> part = new LinkedHashMap<String, Object>();
        part.put("type", "text");
        part.put("text", promptText);

        Map<String, Object> message = new LinkedHashMap<String, Object>();
        message.put("role", "user");
        message.put("parts", Collections.singletonList(part));

        boolean tryStream = activity != null && !Boolean.FALSE.equals(runtime.get("stream"));
        if (tryStream) {
            String streamed = tryInvokeA2aSse(baseUrl, token, taskId, message, activity);
            if (streamed != null) {
                return streamed;
            }
        }

        Map<String, Object> rpc = new LinkedHashMap<String, Object>();
        rpc.put("jsonrpc", "2.0");
        rpc.put("id", taskId);
        rpc.put("method", "tasks/send");
        rpc.put("params", mapOf("id", taskId, "message", message));

        String raw = httpRequest("POST", baseUrl, token, CliJson.toJson(rpc));
        return extractA2aResponseText(raw);
    }

    private String tryInvokeA2aSse(String baseUrl,
                                   String token,
                                   String taskId,
                                   Map<String, Object> message,
                                   Map<String, Object> activity) {
        HttpURLConnection conn = null;
        try {
            Map<String, Object> rpc = new LinkedHashMap<String, Object>();
            rpc.put("jsonrpc", "2.0");
            rpc.put("id", taskId);
            rpc.put("method", "tasks/sendSubscribe");
            rpc.put("params", mapOf("id", taskId, "message", message));

            conn = (HttpURLConnection) new URL(baseUrl).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("Accept", "text/event-stream, application/json");
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            conn.setDoOutput(true);
            byte[] bytes = CliJson.toJson(rpc).getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }

            int code = conn.getResponseCode();
            if (code == 404 || code == 405 || code == 501) {
                return null;
            }
            String contentType = conn.getContentType();
            boolean isSse = contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/event-stream");
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) {
                return null;
            }
            if (!isSse) {
                String body = readStreamUtf8(in);
                if (code >= 400 || body.contains("Method not found") || body.contains("-32601")) {
                    return null;
                }
                return extractA2aResponseText(body);
            }

            StringBuilder collected = new StringBuilder();
            long lastEmitAt = 0L;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (!line.startsWith("data:")) {
                        continue;
                    }
                    String data = line.substring(5).trim();
                    if (data.isEmpty() || "[DONE]".equals(data)) {
                        continue;
                    }
                    ObjectNode frame = CliJson.parseObjectOrNull(data);
                    if (frame == null) {
                        continue;
                    }
                    if (frame.has("error") && !frame.get("error").isNull()) {
                        String errText = frame.get("error").toString();
                        if (collected.length() == 0 && (errText.contains("-32601") || errText.contains("Method not found"))) {
                            return null;
                        }
                        throw new IOException("A2A SSE error: " + errText);
                    }
                    JsonNode result = frame.path("result");
                    String chunk = extractA2aChunkText(result);
                    if (chunk != null && !chunk.isEmpty()) {
                        if (collected.length() > 0) {
                            collected.append("\n");
                        }
                        collected.append(chunk);
                        if (activity != null) {
                            activity.put("liveOutput", clip(collected.toString(), 4000));
                            long now = System.currentTimeMillis();
                            if (now - lastEmitAt >= 250L) {
                                lastEmitAt = now;
                                notifyUpdated();
                            }
                        }
                    }
                    String state = result.path("status").path("state").asText("");
                    if (!state.isEmpty() && activity != null) {
                        appendActivityStep(activity, "a2a", "status:" + state,
                                "completed".equalsIgnoreCase(state) ? "done" : "running",
                                clip(chunk == null ? state : chunk, 120));
                        notifyUpdated();
                    }
                    if (result.path("final").asBoolean(false)) {
                        break;
                    }
                }
            }
            return collected.length() > 0 ? collected.toString().trim() : null;
        } catch (IOException ex) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String extractA2aChunkText(JsonNode result) {
        if (result == null || result.isMissingNode()) return "";
        StringBuilder out = new StringBuilder();
        JsonNode artifactParts = result.path("artifact").path("parts");
        appendPartsText(artifactParts, out);
        JsonNode artifacts = result.path("artifacts");
        if (artifacts.isArray()) {
            for (JsonNode art : artifacts) {
                appendPartsText(art.path("parts"), out);
            }
        }
        if (out.length() == 0) {
            appendPartsText(result.path("status").path("message").path("parts"), out);
        }
        return out.toString();
    }

    private static void appendPartsText(JsonNode parts, StringBuilder out) {
        if (parts == null || !parts.isArray()) return;
        for (JsonNode p : parts) {
            String t = p.path("text").asText("");
            if (!t.isEmpty()) {
                if (out.length() > 0) out.append("\n");
                out.append(t);
            }
        }
    }

    private static String extractA2aResponseText(String raw) throws IOException {
        ObjectNode resp = CliJson.parseObjectOrNull(raw);
        if (resp == null) {
            return raw;
        }
        if (resp.has("error") && !resp.get("error").isNull()) {
            throw new IOException("A2A RPC error: " + resp.get("error").toString());
        }
        JsonNode result = resp.path("result");
        String text = extractA2aChunkText(result);
        return text.length() > 0 ? text : result.toString();
    }

    private static String readStreamUtf8(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try (InputStream s = in) {
            int r;
            while ((r = s.read(buf)) >= 0) {
                if (r > 0) baos.write(buf, 0, r);
            }
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    // ---- Runtime Instance Registry Management (SDK / ACP / A2A) ----

    List<Map<String, Object>> listRuntimeInstances() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Map<String, Object> sdkDefault = new LinkedHashMap<String, Object>();
        sdkDefault.put("id", "sdk-default");
        sdkDefault.put("name", "AI4J SDK Built-in Runtime");
        sdkDefault.put("runtimeType", RUNTIME_SDK);
        sdkDefault.put("builtin", Boolean.TRUE);
        sdkDefault.put("source", "local");
        sdkDefault.put("model", activeModelSupplier == null ? "active" : activeModelSupplier.get());
        sdkDefault.put("health", "ready");
        sdkDefault.put("clientKind", "ai4j");
        sdkDefault.put("icon", "ai4j");
        sdkDefault.put("version", AcpClientCatalog.resolveAi4jVersion());
        sdkDefault.put("liveSessions", countLiveForRuntime("sdk-default"));
        sdkDefault.put("description", "Default in-process ai4j-sdk CodingAgent runtime (zero setup, full TTFT/Trajectory telemetry)");
        out.add(sdkDefault);

        for (Map<String, Object> r : runtimeInstances) {
            Map<String, Object> copy = new LinkedHashMap<String, Object>(r);
            Object rawTok = copy.remove("token");
            Object rawKey = copy.remove("apiKey");
            boolean hasSecret = (rawTok != null && !String.valueOf(rawTok).trim().isEmpty())
                    || (rawKey != null && !String.valueOf(rawKey).trim().isEmpty());
            if (hasSecret) {
                copy.put("apiKeyConfigured", Boolean.TRUE);
            }
            copy.put("source", "local");
            copy.put("liveSessions", countLiveForRuntime(String.valueOf(r.get("id"))));
            acpClientDetector.enrichRuntimeEntry(copy);
            out.add(copy);
        }
        return out;
    }

    List<Map<String, Object>> listAcpPresets() {
        return acpClientDetector.listAcpPresets(false);
    }

    List<Map<String, Object>> listAcpPresets(boolean forceRefresh) {
        return acpClientDetector.listAcpPresets(forceRefresh);
    }

    List<Map<String, Object>> listDetectedInstallations(boolean forceRefresh) {
        return acpClientDetector.listDetectedInstallations(forceRefresh);
    }

    void enrichOverviewRuntimesAndInstallations(Map<String, Object> overview, List<Map<String, Object>> localInstalls) {
        acpClientDetector.enrichOverview(overview, localInstalls);
    }

    Map<String, Object> createRuntimeInstance(ObjectNode params) {
        String name = requiredStr(params, "name");
        String runtimeType = firstNonBlank(optStr(params, "runtimeType"), optStr(params, "type"), RUNTIME_SDK).toLowerCase(Locale.ROOT);
        if (!RUNTIME_SDK.equals(runtimeType) && !RUNTIME_ACP.equals(runtimeType) && !RUNTIME_A2A.equals(runtimeType)) {
            throw new IllegalArgumentException("Unsupported runtimeType: " + runtimeType + " (expected ai4j-sdk, acp, or a2a)");
        }
        String id = firstNonBlank(optStr(params, "id"), "rt-" + UUID.randomUUID().toString().substring(0, 8));
        Map<String, Object> entry = new LinkedHashMap<String, Object>();
        entry.put("id", id);
        entry.put("name", name);
        entry.put("runtimeType", runtimeType);
        entry.put("builtin", Boolean.FALSE);
        entry.put("providerId", optStr(params, "providerId"));
        entry.put("model", optStr(params, "model"));
        entry.put("command", optStr(params, "command"));
        entry.put("args", stringList(params, "args"));
        entry.put("baseUrl", optStr(params, "baseUrl"));
        entry.put("token", optStr(params, "token"));
        entry.put("apiKey", optStr(params, "apiKey"));
        entry.put("description", firstNonBlank(optStr(params, "description"), runtimeType.toUpperCase(Locale.ROOT) + " runtime instance"));
        entry.put("health", "partial");
        entry.put("lastProbeAt", 0L);

        removeRuntimeById(id);
        runtimeInstances.add(entry);
        probeRuntimeEntry(entry);
        saveRuntimeInstances();
        notifyUpdated();
        Map<String, Object> safeCopy = new LinkedHashMap<String, Object>(entry);
        Object rawTok = safeCopy.remove("token");
        Object rawKey = safeCopy.remove("apiKey");
        if ((rawTok != null && !String.valueOf(rawTok).trim().isEmpty())
                || (rawKey != null && !String.valueOf(rawKey).trim().isEmpty())) {
            safeCopy.put("apiKeyConfigured", Boolean.TRUE);
        }
        return Collections.<String, Object>singletonMap("runtime", safeCopy);
    }

    Map<String, Object> removeRuntimeInstance(ObjectNode params) {
        String id = requiredStr(params, "id");
        boolean removed = removeRuntimeById(id);
        saveRuntimeInstances();
        notifyUpdated();
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("id", id);
        res.put("removed", removed);
        return res;
    }

    Map<String, Object> probeRuntimeInstance(ObjectNode params) {
        String id = requiredStr(params, "id");
        if ("sdk-default".equals(id)) {
            return Collections.<String, Object>singletonMap("runtime", listRuntimeInstances().get(0));
        }
        for (Map<String, Object> r : runtimeInstances) {
            if (id.equals(r.get("id"))) {
                probeRuntimeEntry(r);
                saveRuntimeInstances();
                notifyUpdated();
                return Collections.<String, Object>singletonMap("runtime", new LinkedHashMap<String, Object>(r));
            }
        }
        throw new IllegalArgumentException("Runtime instance not found: " + id);
    }

    private void probeRuntimeEntry(Map<String, Object> entry) {
        String type = String.valueOf(entry.get("runtimeType"));
        long now = System.currentTimeMillis();
        entry.put("lastProbeAt", now);
        if (RUNTIME_SDK.equals(type)) {
            entry.put("health", "ready");
            entry.put("probeMessage", "Built-in ai4j-sdk runtime ready");
            return;
        }
        if (RUNTIME_ACP.equals(type)) {
            String cmd = safeTrim(entry.get("command") == null ? null : String.valueOf(entry.get("command")));
            String nameHint = safeTrim(entry.get("name") == null ? null : String.valueOf(entry.get("name")));
            if (cmd == null) {
                entry.put("health", "blocked");
                entry.put("probeMessage", "Missing ACP executable command");
                return;
            }
            AcpClientDetector.CommandProbeResult probe = acpClientDetector.probeCommand(cmd, nameHint);
            if (probe.clientKind != null) {
                entry.put("clientKind", probe.clientKind);
            }
            if (probe.icon != null) {
                entry.put("icon", probe.icon);
            }
            if (!probe.exists) {
                entry.remove("version");
                entry.remove("rawVersion");
                entry.remove("executablePath");
                entry.put("health", "blocked");
                entry.put("probeMessage", "Executable not found in PATH: " + cmd);
                return;
            }
            entry.put("executablePath", probe.executablePath);
            if (probe.version != null) {
                entry.put("version", probe.version);
            } else {
                entry.remove("version");
            }
            if (probe.rawVersion != null) {
                entry.put("rawVersion", probe.rawVersion);
            }
            entry.put("health", "ready");
            entry.put("probeMessage", probe.version != null
                    ? ("Executable found: " + cmd + " v" + probe.version + " (" + probe.executablePath + ")")
                    : ("Executable found: " + cmd + " (" + probe.executablePath + ")"));
            return;
        }
        if (RUNTIME_A2A.equals(type)) {
            entry.put("icon", "a2a");
            String baseUrl = safeTrim(entry.get("baseUrl") == null ? null : String.valueOf(entry.get("baseUrl")));
            if (baseUrl == null) {
                entry.put("health", "blocked");
                entry.put("probeMessage", "Missing A2A baseUrl");
                return;
            }
            String token = entry.get("token") == null ? "" : String.valueOf(entry.get("token"));
            String cardUrl = baseUrl.replaceAll("/+$", "") + "/.well-known/agent.json";
            try {
                String body = httpRequest("GET", cardUrl, token, null);
                ObjectNode card = CliJson.parseObjectOrNull(body);
                String agentName = card == null ? null : safeTrim(card.path("name").asText(null));
                entry.put("health", "ready");
                entry.put("agentCardName", agentName);
                entry.put("probeMessage", "A2A AgentCard discovered" + (agentName == null ? "" : (": " + agentName)));
            } catch (IOException ex) {
                entry.put("health", "blocked");
                entry.put("probeMessage", "A2A probe failed: " + ex.getMessage());
            }
        }
    }

    // ---- Activity Tracking (Strictly Separated: subagent / team / worker) ----

    Map<String, Object> agentsSnapshot() {
        return buildAgentsSnapshot();
    }

    Map<String, Object> buildAgentsSnapshot() {
        int subagents = 0;
        int subagentsRunning = 0;
        int teams = 0;
        int teamsRunning = 0;
        int workers = 0;
        int workersRunning = 0;
        for (Map<String, Object> a : activities) {
            String cat = String.valueOf(a.get("category"));
            boolean running = "running".equals(a.get("status"));
            if (CATEGORY_SUBAGENT.equals(cat)) {
                subagents++;
                if (running) subagentsRunning++;
            } else if (CATEGORY_TEAM.equals(cat)) {
                teams++;
                if (running) teamsRunning++;
            } else {
                workers++;
                if (running) workersRunning++;
            }
        }
        Map<String, Object> counts = new LinkedHashMap<String, Object>();
        counts.put("subagentTotal", subagents);
        counts.put("subagentRunning", subagentsRunning);
        counts.put("teamTotal", teams);
        counts.put("teamRunning", teamsRunning);
        counts.put("workerTotal", workers);
        counts.put("workerRunning", workersRunning);

        List<Map<String, Object>> reversed = new ArrayList<Map<String, Object>>(activities);
        Collections.reverse(reversed);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.putAll(counts);
        out.put("counts", counts);
        out.put("activities", reversed);
        out.put("runtimes", listRuntimeInstances());
        out.put("acpPresets", listAcpPresets());
        return out;
    }

    private Map<String, Object> beginActivity(String category,
                                              String label,
                                              String runtimeInstanceId,
                                              String runtimeType,
                                              String taskId,
                                              String executionOrSquadId,
                                              String summary) {
        Map<String, Object> a = new LinkedHashMap<String, Object>();
        a.put("id", category + "_" + UUID.randomUUID().toString().substring(0, 8));
        a.put("category", category);
        a.put("label", label);
        a.put("runtimeInstanceId", runtimeInstanceId);
        a.put("runtimeType", runtimeType);
        a.put("taskId", taskId);
        a.put("refId", executionOrSquadId);
        a.put("summary", summary);
        a.put("status", "running");
        a.put("startedAtMs", System.currentTimeMillis());
        a.put("durationMs", 0L);
        a.put("steps", new CopyOnWriteArrayList<Map<String, Object>>());
        a.put("changedFiles", new CopyOnWriteArrayList<String>());
        activities.add(a);
        while (activities.size() > MAX_ACTIVITIES) {
            activities.remove(0);
        }
        notifyUpdated();
        return a;
    }

    void setDreamEngine(HarnessDreamEngine dreamEngine) {
        this.dreamEngine = dreamEngine;
    }

    private void recordActivityTrajectory(Map<String, Object> a, String status, long durationMs, String error) {
        HarnessDreamEngine engine = this.dreamEngine;
        if (engine == null || a == null) {
            return;
        }
        try {
            List<io.github.lnyocly.ai4j.ambient.evolve.TrajectoryRecord.ToolStep> toolSteps =
                    new ArrayList<io.github.lnyocly.ai4j.ambient.evolve.TrajectoryRecord.ToolStep>();
            Object rawSteps = a.get("steps");
            if (rawSteps instanceof List) {
                for (Object item : (List<?>) rawSteps) {
                    if (!(item instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> sm = (Map<String, Object>) item;
                    String kind = sm.get("kind") == null ? "" : String.valueOf(sm.get("kind"));
                    String name = sm.get("name") == null ? null : String.valueOf(sm.get("name"));
                    if (name == null || (!"tool".equals(kind) && !"verify".equals(kind))) {
                        continue;
                    }
                    String stepStatus = sm.get("status") == null ? "" : String.valueOf(sm.get("status"));
                    toolSteps.add(io.github.lnyocly.ai4j.ambient.evolve.TrajectoryRecord.ToolStep.builder()
                            .toolName(name)
                            .argumentsJson("{}")
                            .outputSummary(sm.get("summary") == null ? null : String.valueOf(sm.get("summary")))
                            .success(!"failed".equalsIgnoreCase(stepStatus))
                            .build());
                }
            }
            String taskType = a.get("category") == null ? "worker" : String.valueOf(a.get("category"));
            String trajId = a.get("id") == null ? ("traj_" + System.currentTimeMillis()) : String.valueOf(a.get("id"));
            engine.captureTrajectory(io.github.lnyocly.ai4j.ambient.evolve.TrajectoryRecord.builder()
                    .trajectoryId(trajId)
                    .taskType(taskType)
                    .success("completed".equalsIgnoreCase(status) && !Boolean.TRUE.equals(a.get("verifyFailed")))
                    .steps(Math.max(1, toolSteps.size()))
                    .durationMillis(durationMs)
                    .errorMessage(error)
                    .toolSteps(toolSteps)
                    .build());
        } catch (RuntimeException ignored) {
        }
    }

    private void finishActivity(Map<String, Object> a, String status, long durationMs, String output, String error) {
        a.put("status", status);
        a.put("durationMs", durationMs);
        a.put("finishedAtMs", System.currentTimeMillis());
        if (output != null) {
            a.put("outputPreview", clip(output, 1200));
        }
        if (error != null) {
            a.put("error", error);
        }
        notifyUpdated();
        if (subcallListener != null) {
            Map<String, Object> meta = new LinkedHashMap<String, Object>();
            meta.put("activityId", a.get("id"));
            meta.put("agentCategory", a.get("category"));
            meta.put("runtimeInstanceId", a.get("runtimeInstanceId"));
            meta.put("runtimeType", a.get("runtimeType"));
            if (a.get("taskId") != null) {
                meta.put("taskId", a.get("taskId"));
            }
            subcallListener.onSubcallRecorded(
                    String.valueOf(a.get("category")),
                    String.valueOf(a.get("runtimeType")),
                    String.valueOf(a.get("label")),
                    status,
                    durationMs,
                    String.valueOf(a.get("summary")),
                    output != null ? output : (error == null ? "" : error),
                    meta
            );
        }
        recordActivityTrajectory(a, status, durationMs, error);
    }

    private int countLiveForRuntime(String runtimeId) {
        int count = 0;
        for (Map<String, Object> a : activities) {
            if ("running".equals(a.get("status")) && runtimeId.equals(a.get("runtimeInstanceId"))) {
                count++;
            }
        }
        return count;
    }

    private Map<String, Object> resolveRuntime(String runtimeId) {
        for (Map<String, Object> r : listRuntimeInstances()) {
            if (runtimeId.equals(r.get("id"))) {
                return r;
            }
        }
        return listRuntimeInstances().get(0);
    }

    private boolean removeRuntimeById(String id) {
        for (int i = 0; i < runtimeInstances.size(); i++) {
            if (id.equals(runtimeInstances.get(i).get("id"))) {
                runtimeInstances.remove(i);
                return true;
            }
        }
        return false;
    }

    private void loadRuntimeInstances() {
        runtimeInstances.clear();
        if (!Files.exists(runtimeInstancesFile)) {
            return;
        }
        try {
            String json = new String(Files.readAllBytes(runtimeInstancesFile), StandardCharsets.UTF_8);
            List<Object> parsed = HarnessJson.parseList(json);
            if (parsed != null) {
                for (Object item : parsed) {
                    if (item instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> m = new LinkedHashMap<String, Object>((Map<String, Object>) item);
                        if (m.get("id") != null && !"sdk-default".equals(m.get("id"))) {
                            runtimeInstances.add(m);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void saveRuntimeInstances() {
        try {
            Path parent = runtimeInstancesFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(runtimeInstancesFile, HarnessJson.toJson(runtimeInstances).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private void notifyUpdated() {
        if (onAgentsUpdated != null) {
            try {
                onAgentsUpdated.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    // ---- Tool Schema Definitions ----

    private static Tool buildGoalManageTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("operation", new Tool.Function.Property("string", "set, get, pause, resume, or clear", null, null));
        props.put("title", new Tool.Function.Property("string", "Concise active CEO goal displayed above the composer", null, null));
        props.put("details", new Tool.Function.Property("string", "Optional acceptance criteria or constraints", null, null));
        return new Tool("function", new Tool.Function(
                TOOL_GOAL_MANAGE,
                "Anchor, inspect, pause, or clear the long-running CEO Active Goal pinned above the user composer.",
                new Tool.Function.Parameter("object", props, Collections.singletonList("operation"))
        ));
    }

    private static Tool buildSubagentRunTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("name", new Tool.Function.Property("string", "Short subagent role name, e.g. repo-scout or doc-analyst", null, null));
        props.put("prompt", new Tool.Function.Property("string", "Focused isolated task/question for the SubAgent", null, null));
        props.put("runtimeInstanceId", new Tool.Function.Property("string", "Optional Runtime Instance id (defaults to sdk-default)", null, null));
        return new Tool("function", new Tool.Function(
                TOOL_SUBAGENT_RUN,
                "Run a lightweight isolated-context SubAgent for fast research/verification without creating a durable Harness Task lease.",
                new Tool.Function.Parameter("object", props, Collections.singletonList("prompt"))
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
                TOOL_TEAM_RUN,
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
        props.put("instructions", new Tool.Function.Property("string", "Complete 5-part delegation packet (background, request, output, constraints, checkpoints)", null, null));
        props.put("runtimeInstanceId", new Tool.Function.Property("string", "Runtime Instance id: sdk-default (built-in), or an ACP / A2A instance id", null, null));
        props.put("worktree", new Tool.Function.Property("boolean", "Isolate this worker in its own Git worktree under .worktrees/task-<id> (recommended for parallel coding)", null, null));
        props.put("branch", new Tool.Function.Property("string", "Optional Git branch name when worktree=true", null, null));
        props.put("async", new Tool.Function.Property("boolean", "Run worker asynchronously in background pool and return activityId immediately (pair with harness_worker_wait)", null, null));
        props.put("maxSteps", new Tool.Function.Property("integer", "Maximum tool/reasoning steps for the coding worker (default 40, range 4..120)", null, null));
        props.put("verifyCommand", new Tool.Function.Property("string", "Optional shell verification command (e.g. mvn test / bun run build) executed after delivery as hard Evidence", null, null));
        props.put("autoSubmit", new Tool.Function.Property("boolean", "Automatically submit delivery after worker completes (default true)", null, null));
        props.put("autoReview", new Tool.Function.Property("boolean", "Automatically dispatch independent closeout-reviewer after submission", null, null));
        return new Tool("function", new Tool.Function(
                TOOL_DISPATCH_WORKER,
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
                TOOL_WORKER_WAIT,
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
                TOOL_WORKTREE_MERGE,
                "Merge a task's isolated Git worktree branch back into the main branch (auto-commits worktree edits, safely aborts on conflict, optionally cleans up worktree, and records git-merge Evidence).",
                new Tool.Function.Parameter("object", props, Collections.singletonList("taskId"))
        ));
    }

    private static Tool buildDispatchReviewerTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("taskId", new Tool.Function.Property("string", "Task id whose current submission should be independently reviewed", null, null));
        props.put("submissionId", new Tool.Function.Property("string", "Optional explicit Submission id", null, null));
        props.put("runtimeInstanceId", new Tool.Function.Property("string", "Runtime Instance id for the independent reviewer (default sdk-default)", null, null));
        props.put("verifyCommand", new Tool.Function.Property("string", "Optional hard verification shell command to run in the task worktree/workspace before rendering verdict", null, null));
        return new Tool("function", new Tool.Function(
                TOOL_DISPATCH_REVIEWER,
                "Dispatch an independent read-only `closeout-reviewer` Agent with real git diff and hard command verification gate to objectively evaluate a submitted Task and record APPROVED or CHANGES_REQUESTED.",
                new Tool.Function.Parameter("object", props, Collections.<String>emptyList())
        ));
    }

    // ---- HTTP & Utility Helpers ----

    private static String httpRequest(String method, String urlStr, String token, String body) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("Accept", "application/json");
        if (token != null && !token.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String resp = "";
        if (in != null) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            try (InputStream s = in) {
                int r;
                while ((r = s.read(buf)) >= 0) {
                    if (r > 0) baos.write(buf, 0, r);
                }
            }
            resp = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
        conn.disconnect();
        if (code >= 400) {
            throw new IOException("HTTP " + code + ": " + clip(resp, 160));
        }
        return resp;
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    private static String requiredStr(ObjectNode p, String key) {
        String v = optStr(p, key);
        if (v == null) {
            throw new IllegalArgumentException("Missing required parameter: " + key);
        }
        return v;
    }

    private static String optStr(ObjectNode p, String key) {
        if (p == null || !p.has(key) || p.get(key).isNull()) {
            return null;
        }
        return safeTrim(p.get(key).asText());
    }

    private static List<String> stringList(ObjectNode p, String key) {
        List<String> list = new ArrayList<String>();
        if (p != null && p.has(key) && p.get(key).isArray()) {
            for (JsonNode n : p.get(key)) {
                String v = safeTrim(n == null ? null : n.asText());
                if (v != null) list.add(v);
            }
        }
        return list;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            String t = safeTrim(v);
            if (t != null) return t;
        }
        return null;
    }

    private static String safeTrim(String text) {
        if (text == null) return null;
        String t = text.trim();
        return t.isEmpty() ? null : t;
    }

    private static String clip(String text, int max) {
        if (text == null) return "";
        String clean = text.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "...";
    }

    private static String safeErr(Throwable t) {
        return t == null ? "unknown error" : (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
    }
}
