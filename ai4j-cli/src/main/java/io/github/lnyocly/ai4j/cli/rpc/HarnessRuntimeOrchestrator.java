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
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessBudgetReportResult;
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
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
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
    static final String TOOL_AGENT_PACKAGE_MANAGE = "harness_agent_package_manage";
    static final String TOOL_RUNTIME_MANAGE = "harness_runtime_manage";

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

    final Path workspacePath;
    private final Path configDir;
    private final Path runtimeInstancesFile;
    private final RuntimeSecretVault secretVault;
    private final ProviderProfileRuntimeResolver profileResolver;
    final ProjectIsolationPolicyStore projectPolicy;
    private final RuntimeSdkClientFactory sdkClientFactory = new RuntimeSdkClientFactory();
    private final RuntimePoolRouter poolRouter = new RuntimePoolRouter();
    private final LocalAutoClaimScheduler autoClaimScheduler;
    final HarnessControlPlaneService controlPlane;
    private final Supplier<AgentModelClient> modelClientSupplier;
    private final Supplier<String> activeModelSupplier;
    private final Runnable onAgentsUpdated;
    private volatile Runnable onAcpDetectionUpdated;
    private final SubcallListener subcallListener;
    private volatile HarnessDreamEngine dreamEngine;
    private volatile io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder knowledgeSessionBinder;
    private volatile Supplier<String> knowledgeSessionIdSupplier;
    private volatile java.util.function.BiConsumer<String, Map<String, Object>> knowledgeEventEmitter;

    final List<Map<String, Object>> runtimeInstances = new CopyOnWriteArrayList<Map<String, Object>>();
    private final List<Map<String, Object>> activities = new CopyOnWriteArrayList<Map<String, Object>>();
    private final List<Object> ceoTools;
    private final ExecutorService workerPool;
    private final AcpClientDetector acpClientDetector;
    private final InboundA2aServerManager inboundA2aServer;
    private final ConcurrentHashMap<String, Future<Map<String, Object>>> asyncWorkerFutures =
            new ConcurrentHashMap<String, Future<Map<String, Object>>>();
    private final ConcurrentHashMap<String, Map<String, Object>> asyncWorkerResults =
            new ConcurrentHashMap<String, Map<String, Object>>();
    final WorktreeBindingStore worktreeBindingStore;
    final LocalWorkerRuntimeSupport workerRuntimeSupport;
    private final Map<String, Object> startupRecoveryReport;
    private final ConcurrentHashMap<String, String> taskVerifyCommands =
            new ConcurrentHashMap<String, String>();
    private final FleetEdgeExecutionSupport fleetExecutionSupport;

    HarnessRuntimeOrchestrator(Path workspacePath,
                               HarnessControlPlaneService controlPlane,
                               Supplier<AgentModelClient> modelClientSupplier,
                               Supplier<String> activeModelSupplier,
                               Runnable onAgentsUpdated,
                               SubcallListener subcallListener) {
        this(workspacePath, controlPlane, modelClientSupplier, activeModelSupplier, onAgentsUpdated, subcallListener,
                Paths.get(System.getProperty("user.home", "."), ".ai4j").toAbsolutePath().normalize());
    }

    HarnessRuntimeOrchestrator(Path workspacePath,
                               HarnessControlPlaneService controlPlane,
                               Supplier<AgentModelClient> modelClientSupplier,
                               Supplier<String> activeModelSupplier,
                               Runnable onAgentsUpdated,
                               SubcallListener subcallListener,
                               Path configDir) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
        this.controlPlane = controlPlane;
        this.modelClientSupplier = modelClientSupplier;
        this.activeModelSupplier = activeModelSupplier;
        this.onAgentsUpdated = onAgentsUpdated;
        this.subcallListener = subcallListener;

        this.workerPool = DaemonRuntimeExecutors.newIoExecutor("ai4j-harness-worker");
        this.acpClientDetector = new AcpClientDetector(() -> { Runnable cb = onAcpDetectionUpdated; if (cb != null) cb.run(); });
        this.inboundA2aServer = new InboundA2aServerManager(this.workspacePath,
                (input, listener) -> invokeDefaultSdkForInboundA2a(input),
                () -> { notifyUpdated(); Runnable cb = onAcpDetectionUpdated; if (cb != null) cb.run(); });

        Path effectiveConfigDir = configDir == null
                ? Paths.get(System.getProperty("user.home", "."), ".ai4j").toAbsolutePath().normalize()
                : configDir.toAbsolutePath().normalize();
        this.configDir = effectiveConfigDir;
        this.runtimeInstancesFile = effectiveConfigDir.resolve("runtime-instances.json").toAbsolutePath().normalize();
        this.secretVault = new RuntimeSecretVault(effectiveConfigDir);
        this.profileResolver = new ProviderProfileRuntimeResolver(effectiveConfigDir, this.workspacePath);
        this.projectPolicy = new ProjectIsolationPolicyStore(this.workspacePath);
        this.poolRouter.setMachineLimiter(MachineConcurrencyLimiter.forConfigDir(effectiveConfigDir));
        loadRuntimeInstances();
        this.worktreeBindingStore = new WorktreeBindingStore(this.workspacePath);
        this.workerRuntimeSupport = new LocalWorkerRuntimeSupport();
        this.autoClaimScheduler = new LocalAutoClaimScheduler(this.controlPlane, this, this.poolRouter);
        this.fleetExecutionSupport = new FleetEdgeExecutionSupport(this);
        this.startupRecoveryReport = this.worktreeBindingStore.recoverOrphansOnStartup(
                this.controlPlane == null ? null : this.controlPlane.getGateway());
        if (this.controlPlane != null) {
            this.controlPlane.setOnEscalationAnswered(this::onEscalationAnswered);
            this.controlPlane.setOnTaskCompleted(tid -> { this.worktreeBindingStore.cleanupTaskWorktree(tid); this.autoClaimScheduler.triggerNow(); });
            this.controlPlane.setLocalAcpRuntimesSupplier(() -> listDetectedInstallations(false));
        }
        this.ceoTools = WorkerPromptContextBuilder.buildCeoTools();
    }

    void shutdown() {
        autoClaimScheduler.close();
        sdkClientFactory.clear();
        workerRuntimeSupport.shutdown();
        inboundA2aServer.close();
        workerPool.shutdownNow();
        acpClientDetector.shutdown();
    }

    Map<String, Object> getStartupRecoveryReport() {
        return new LinkedHashMap<String, Object>(startupRecoveryReport);
    }

    WorktreeBindingStore getWorktreeBindingStore() {
        return worktreeBindingStore;
    }

    LocalWorkerRuntimeSupport getWorkerRuntimeSupport() {
        return workerRuntimeSupport;
    }

    Map<String, Object> cancelWorker(ObjectNode params) {
        return workerRuntimeSupport.cancelWorker(
                controlPlane == null ? null : controlPlane.getGateway(),
                worktreeBindingStore,
                asyncWorkerFutures,
                asyncWorkerResults,
                activities,
                params,
                this::notifyUpdated
        );
    }

    Map<String, Object> onEscalationAnswered(EscalationRecord esc) {
        if (esc == null || esc.getTaskId() == null || controlPlane == null) {
            return Collections.emptyMap();
        }
        String taskId = esc.getTaskId();
        if (workerRuntimeSupport.hasActiveWorkerForTask(taskId)) {
            return Collections.emptyMap();
        }
        HarnessCommandGateway gateway = controlPlane.getGateway();
        TaskRecord task = gateway.getTask(taskId);
        if (task == null || io.github.lnyocly.ai4j.harness.TaskStatus.DONE.equals(task.getStatus())
                || io.github.lnyocly.ai4j.harness.TaskStatus.CANCELLED.equals(task.getStatus())) {
            return Collections.emptyMap();
        }
        ExecutionRecord exec = esc.getExecutionId() == null ? null : gateway.getExecution(esc.getExecutionId());
        if (exec != null && (ExecutionStatus.SUCCEEDED.equals(exec.getStatus())
                || ExecutionStatus.FAILED.equals(exec.getStatus())
                || ExecutionStatus.CANCELLED.equals(exec.getStatus()))) {
            return Collections.emptyMap();
        }
        if (!ProviderProfileRuntimeResolver.hasWorkerWhitelist(runtimeInstances)
                && (modelClientSupplier == null || modelClientSupplier.get() == null)) {
            return Collections.emptyMap();
        }
        LocalWorkerRuntimeSupport.WorkerDispatchSpec spec = workerRuntimeSupport.getDispatchSpec(taskId);
        ObjectNode resumeParams = CliJson.newObject();
        resumeParams.put("taskId", taskId);
        resumeParams.put("agentId", spec != null ? spec.workerName : "general-governed-agent");
        resumeParams.put("runtimeInstanceId", spec != null ? spec.runtimeId : defaultWorkerRuntimeId());
        resumeParams.put("async", true);
        resumeParams.put("autoSubmit", spec == null || spec.autoSubmit);
        resumeParams.put("autoReview", spec != null ? spec.autoReview : controlPlane.isAutoReviewerEnabled());
        if (spec != null) {
            resumeParams.put("worktree", spec.useWorktree);
            if (spec.customBranch != null) {
                resumeParams.put("branch", spec.customBranch);
            }
            resumeParams.put("maxSteps", spec.maxSteps);
            if (spec.verifyCommand != null) {
                resumeParams.put("verifyCommand", spec.verifyCommand);
                resumeParams.put("verifyTimeoutSeconds", spec.verifyTimeoutSec);
            }
        } else {
            Map<String, String> persistedBinding = worktreeBindingStore.getBinding(taskId);
            if (persistedBinding != null && persistedBinding.get("path") != null) {
                resumeParams.put("worktree", true);
                if (persistedBinding.get("branch") != null) {
                    resumeParams.put("branch", persistedBinding.get("branch"));
                }
            }
        }
        StringBuilder resumeInstructions = new StringBuilder();
        if (spec != null && spec.instructions != null && !spec.instructions.trim().isEmpty()) {
            resumeInstructions.append(spec.instructions.trim()).append("\n\n");
        }
        resumeInstructions.append("Human escalation `").append(esc.getEscalationId())
                .append("` was answered. Continue execution honoring the resolved ruling: ")
                .append(firstNonBlank(esc.getAnswer(), firstNonBlank(esc.getSelectedOption(), "(approved)")));
        resumeParams.put("instructions", resumeInstructions.toString());
        return dispatchWorker(resumeParams);
    }

    Map<String, Object> getInboundA2aStatus() {
        return inboundA2aServer.status();
    }

    Map<String, Object> handleA2aRpc(String method, ObjectNode params) {
        if ("harness.a2a.server.status".equals(method)) {
            return inboundA2aServer.status();
        }
        if ("harness.a2a.server.start".equals(method)) {
            return inboundA2aServer.start(params);
        }
        if ("harness.a2a.server.stop".equals(method)) {
            return inboundA2aServer.stop();
        }
        throw new IllegalArgumentException("Unsupported A2A RPC method: " + method);
    }

    private String invokeDefaultSdkForInboundA2a(String prompt) throws Exception {
        Map<String, Object> sdkRuntime = resolveRuntime("sdk-default");
        Path wsFileName = workspacePath == null ? null : workspacePath.getFileName();
        String sysPrompt = "You are the AI4J Studio inbound A2A 1.0 agent for workspace `"
                + (wsFileName == null ? "workspace" : wsFileName.toString())
                + "`. Answer concretely using verified workspace observations.";
        return invokeRuntime(sdkRuntime, sysPrompt, prompt == null ? "" : prompt, null, true, true);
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
        return fleetExecutionSupport.execute(exec, useWorktree, null);
    }

    FleetEdgeWorkerRunner.ExecutionOutput executeFleetExecution(io.github.lnyocly.ai4j.harness.ExecutionRecord exec,
                                                                boolean useWorktree,
                                                                FleetEdgeWorkerRunner.ExecutionContext context) throws Exception {
        return fleetExecutionSupport.execute(exec, useWorktree, context);
    }
    static boolean isOrchestratorTool(String name) {
        return TOOL_GOAL_MANAGE.equals(name)
                || TOOL_SUBAGENT_RUN.equals(name)
                || TOOL_TEAM_RUN.equals(name)
                || TOOL_DISPATCH_WORKER.equals(name)
                || TOOL_WORKER_WAIT.equals(name)
                || TOOL_WORKTREE_MERGE.equals(name)
                || TOOL_DISPATCH_REVIEWER.equals(name)
                || TOOL_AGENT_PACKAGE_MANAGE.equals(name)
                || TOOL_RUNTIME_MANAGE.equals(name);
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
                if (TOOL_AGENT_PACKAGE_MANAGE.equals(call.getName())) {
                    return CliJson.toJson(controlPlane.executeRemoteDispatch("package", args));
                }
                if (TOOL_RUNTIME_MANAGE.equals(call.getName())) {
                    return CliJson.toJson(HarnessRuntimePoolRoutes.handleRuntimeManageTool(args, HarnessRuntimeOrchestrator.this));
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
            res.put("runtimeInstanceId", activity.get("runtimeInstanceId") == null ? runtimeId : activity.get("runtimeInstanceId"));
            res.put("runtimeType", activity.get("runtimeType") == null ? runtimeType : activity.get("runtimeType"));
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
            if (agentId != null && agentId.startsWith("exe_")) {
                throw new IllegalArgumentException("send_message cannot address remote execution " + agentId
                        + ". Use harness_worker_wait or harness_context_get to inspect it, or dispatch a new review.");
            }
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
        if (taskId != null) controlPlane.requireLocalTasks();
        List<String> members = HarnessTeamExecutor.deduplicateMembers(stringList(params, "memberIds"));
        if (members.isEmpty()) {
            members = Arrays.asList("analyst-agent", "critic-agent");
        }
        int plannedTurns = HarnessTeamExecutor.countPlannedTasks(params, members);
        int defaultBudget = Math.max(3, plannedTurns + 1);
        int budget = params.has("leaderTurnBudget")
                ? Math.max(1, params.get("leaderTurnBudget").asInt(defaultBudget))
                : defaultBudget;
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
            final Map<String, Object> teamRuntime = runtime;
            final Map<String, Object> teamActivity = activity;
            HarnessTeamExecutor.ExecutionResult teamResult = HarnessTeamExecutor.execute(
                    objective,
                    leaderId,
                    members,
                    budget,
                    params,
                    squadRun,
                    gateway,
                    new HarnessTeamExecutor.RuntimeInvoker() {
                        @Override
                        public String invoke(String role, String systemPrompt, String userPrompt) throws Exception {
                            return invokeRuntime(teamRuntime, systemPrompt, userPrompt);
                        }
                    },
                    new HarnessTeamExecutor.StepEmitter() {
                        @Override
                        public void emit(String title, String status, String detail) {
                            appendActivityStep(teamActivity, "team", title, status, detail);
                            notifyUpdated();
                        }
                    }
            );
            String synthesis = teamResult.synthesis;
            SquadRunRecord converged = gateway.convergeSquadRun(
                    squadRun.getSquadRunId(), synthesis, HarnessActor.agent(leaderId));
            long elapsed = System.currentTimeMillis() - started;

            activity.put("members", members);
            activity.put("transcripts", teamResult.transcripts);
            activity.put("teamId", teamResult.teamId);
            activity.put("taskStates", teamResult.taskStates);
            activity.put("messages", teamResult.messages);
            activity.put("parallel", Boolean.valueOf(teamResult.parallel));
            finishActivity(activity, "completed", elapsed, synthesis, null);
            controlPlane.notifyExternalStateChanged();

            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("activityId", activity.get("id"));
            res.put("category", CATEGORY_TEAM);
            res.put("teamId", teamResult.teamId);
            res.put("parallel", Boolean.valueOf(teamResult.parallel));
            res.put("rounds", Integer.valueOf(teamResult.rounds));
            res.put("squadRun", HarnessJson.convert(converged, Object.class));
            res.put("members", teamResult.transcripts);
            res.put("taskStates", teamResult.taskStates);
            res.put("messages", teamResult.messages);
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
        if (controlPlane.requiresRemoteCenter()) return controlPlane.executeRemoteDispatch("worker", params);
        controlPlane.markProgressiveHarnessEngaged();
        String taskId = optStr(params, "taskId");
        final String workerName = firstNonBlank(optStr(params, "agentId"), optStr(params, "workerId"), "general-governed-agent");
        final String instructions = requiredStr(params, "instructions");
        final String poolGroup = optStr(params, "poolGroup");
        final String targetModel = firstNonBlank(optStr(params, "targetModel"), optStr(params, "model"));
        final String ledgerKey = firstNonBlank(optStr(params, "ledgerKey"), "local:" + (controlPlane == null ? workspacePath.toString() : controlPlane.getScopeKey()));
        final String runtimeId = firstNonBlank(optStr(params, "runtimeInstanceId"),
                (poolGroup != null || targetModel != null) ? "auto" : defaultWorkerRuntimeId());
        final boolean autoSubmit = !params.has("autoSubmit") || params.get("autoSubmit").asBoolean(true);
        final boolean autoReview = params.has("autoReview")
                ? params.get("autoReview").asBoolean(false)
                : controlPlane.isAutoReviewerEnabled();
        final String customBranch = optStr(params, "branch");
        final boolean asyncMode = params.has("async") && params.get("async").asBoolean(false);
        final boolean useWorktree = params.has("worktree")
                ? params.get("worktree").asBoolean(false)
                : (asyncMode && isGitRepository(workspacePath));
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
        ExecutionRecord activeExec = workerRuntimeSupport.acquireClaimedExecution(
                gateway, controlPlane, resolvedTaskId, task, workerName + "@" + runtimeId);
        final String executionId = activeExec == null ? task.getLastExecutionId() : activeExec.getExecutionId();

        if (verifyCommand != null) {
            taskVerifyCommands.put(resolvedTaskId, verifyCommand);
        }

        // Provision isolated Git worktree if requested (or defaulted for async Git workers)
        Path effectiveWorkDir = workspacePath;
        String worktreePath = null;
        String worktreeBranch = null;
        if (useWorktree) {
            Map<String, String> wt = ensureTaskWorktree(resolvedTaskId, customBranch);
            if (wt != null && wt.get("path") != null) {
                effectiveWorkDir = Paths.get(wt.get("path")).toAbsolutePath().normalize();
                worktreePath = effectiveWorkDir.toString();
                worktreeBranch = wt.get("branch");
                worktreeBindingStore.putBinding(resolvedTaskId, wt);
            }
        }
        final Path finalWorkDir = effectiveWorkDir;
        final String finalWorktreePath = worktreePath;
        final String finalWorktreeBranch = worktreeBranch;

        workerRuntimeSupport.rememberDispatchSpec(new LocalWorkerRuntimeSupport.WorkerDispatchSpec(
                resolvedTaskId, workerName, instructions, runtimeId, autoSubmit, autoReview,
                useWorktree, customBranch, maxSteps, verifyCommand, verifyTimeoutSec));

        final Map<String, Object> runtime = resolveRuntimeForDispatch(runtimeId, poolGroup, targetModel);
        final String runtimeType = String.valueOf(runtime.get("runtimeType"));

        final Map<String, Object> activity = beginActivity(
                CATEGORY_WORKER, workerName + " [" + runtimeType + (finalWorktreeBranch != null ? " · wt" : "") + "]",
                String.valueOf(runtime.get("id")), runtimeType, resolvedTaskId, executionId,
                "Worker on " + task.getTitle() + ": " + clip(instructions, 76));
        activity.put("ledgerKey", ledgerKey);
        if (poolGroup != null) { activity.put("poolGroup", poolGroup); }
        if (targetModel != null) { activity.put("targetModel", targetModel); }
        if (finalWorktreePath != null) { activity.put("worktreePath", finalWorktreePath); activity.put("worktreeBranch", finalWorktreeBranch); }
        if (verifyCommand != null) { activity.put("verifyCommand", verifyCommand); }
        activity.put("maxSteps", maxSteps);
        final String activityId = String.valueOf(activity.get("id"));
        final LocalWorkerRuntimeSupport.ActiveWorkerHandle handle = workerRuntimeSupport.registerActiveWorker(
                activityId, resolvedTaskId, activeExec, runtimeId, finalWorktreePath, finalWorktreeBranch,
                worktreeBindingStore, gateway);

        Callable<Map<String, Object>> runner = () -> executeDispatchedWorkerBody(
                resolvedTaskId, task, executionId, workerName, instructions,
                runtimeId, runtime, runtimeType, finalWorkDir, finalWorktreePath, finalWorktreeBranch,
                maxSteps, verifyCommand, verifyTimeoutSec, autoSubmit, autoReview, activity, handle);

        if (asyncMode) {
            activity.put("async", Boolean.TRUE);
            notifyUpdated();
            Future<Map<String, Object>> future = workerPool.submit(runner);
            handle.futureRef.set(future);
            asyncWorkerFutures.put(activityId, future);
            Map<String, Object> accepted = new LinkedHashMap<String, Object>();
            accepted.put("activityId", activityId);
            accepted.put("category", CATEGORY_WORKER);
            accepted.put("taskId", resolvedTaskId);
            accepted.put("executionId", executionId);
            accepted.put("runtimeInstanceId", String.valueOf(runtime.get("id")));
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
                                                            Map<String, Object> activity,
                                                            LocalWorkerRuntimeSupport.ActiveWorkerHandle handle) {
        final HarnessCommandGateway gateway = controlPlane.getGateway();
        long started = System.currentTimeMillis();
        String activityId = String.valueOf(activity.get("id"));
        HarnessActor workerActor = HarnessActor.agent("worker:" + workerName);
        try {
            String workerSys = "You are an independent Dispatched Worker (`" + workerName + "`) executing Harness Task `"
                    + taskId + "` (" + task.getTitle() + ", vertical=" + task.getVerticalKind() + "). "
                    + (worktreePath != null
                    ? "You are operating inside an isolated Git worktree (`" + worktreePath + "`, branch `" + worktreeBranch + "`). "
                    : "")
                    + "Deliver concrete, verifiable results, honor active Decisions & red lines, address any prior review findings or verification failures, and state remaining gaps honestly.";
            String workerPrompt = HarnessOverlapBridgeSupport.appendCollisionContext(gateway, taskId,
                    workerRuntimeSupport.buildWorkerPrompt(
                            gateway, controlPlane.getScopeKey(), task, executionId, instructions,
                            worktreePath, worktreeBranch, verifyCommand, workerActor));
            String output = invokeRuntime(runtime, workerSys, workerPrompt, activity, true, false, workDir, maxSteps, handle);
            long elapsed = System.currentTimeMillis() - started;

            if (handle != null && handle.isCancelled()) {
                return buildCancelledWorkerResult(activityId, taskId, executionId, elapsed, activity);
            }

            List<String> recordedEvidenceIds = new ArrayList<String>();

            // 1. Record durable worker delivery evidence
            String finalRtId = activity.get("runtimeInstanceId") == null ? runtimeId : String.valueOf(activity.get("runtimeInstanceId"));
            String finalRtType = activity.get("runtimeType") == null ? runtimeType : String.valueOf(activity.get("runtimeType"));
            io.github.lnyocly.ai4j.harness.EvidenceRecord evid = gateway.recordEvidence(HarnessEvidenceSpec.builder()
                    .scopeKey(controlPlane.getScopeKey())
                    .taskId(taskId)
                    .executionId(executionId)
                    .kind("worker-delivery:" + finalRtType)
                    .location(worktreePath != null ? ("worktree://" + worktreeBranch + "@" + worktreePath) : ("runtime://" + finalRtId + "/" + executionId))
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
            boolean verifyPassed = true;
            String verifyFailureSummary = null;
            if (verifyCommand != null) {
                appendActivityStep(activity, "verify", verifyCommand, "running", "Running verification gate...");
                notifyUpdated();
                verifyResult = WorktreeBindingStore.runVerifyCommand(workDir, verifyCommand, verifyTimeoutSec, handle);
                if (handle != null && handle.isCancelled()) {
                    return buildCancelledWorkerResult(activityId, taskId, executionId, System.currentTimeMillis() - started, activity);
                }
                int exitCode = ((Number) verifyResult.get("exitCode")).intValue();
                verifyPassed = exitCode == 0;
                completeLastToolStep(activity, verifyCommand);
                activity.put("verifyResult", verifyResult);
                String verifyEvSummary = "[EXIT " + exitCode + "] " + verifyCommand + " (" + verifyResult.get("durationMs") + "ms) "
                        + clip(String.valueOf(verifyResult.get("outputTail")), 280);
                io.github.lnyocly.ai4j.harness.EvidenceRecord verifyEvid = gateway.recordEvidence(HarnessEvidenceSpec.builder()
                        .scopeKey(controlPlane.getScopeKey())
                        .taskId(taskId)
                        .executionId(executionId)
                        .kind("verify-command")
                        .location("cmd://" + verifyCommand)
                        .summary(verifyEvSummary)
                        .build(), HarnessActor.system("verification-gate"));
                recordedEvidenceIds.add(verifyEvid.getEvidenceId());
                if (!verifyPassed) {
                    verifyFailureSummary = verifyEvSummary;
                    activity.put("verifyFailed", Boolean.TRUE);
                    activity.put("needsRework", Boolean.TRUE);
                    workerRuntimeSupport.recordVerifyFailure(taskId, verifyEvSummary);
                } else {
                    workerRuntimeSupport.clearVerifyFailure(taskId);
                }
            }

            // 4. Report slice usage to HarnessBudgetCoordinator (DEF-RT-02)
            CodingAgentResult codingResult = handle == null ? null : handle.lastResultRef.get();
            int observedTools = handle == null ? 0 : handle.observedToolCalls.get();
            HarnessBudgetReportResult budgetReport = workerRuntimeSupport.reportWorkerSliceUsage(
                    gateway, taskId, executionId, codingResult, observedTools,
                    System.currentTimeMillis() - started, !verifyPassed, verifyFailureSummary, workerActor);
            boolean budgetBroken = budgetReport != null && budgetReport.isCircuitBroken();
            if (budgetReport != null) {
                Map<String, Object> budgetSummary = new LinkedHashMap<String, Object>();
                budgetSummary.put("circuitBroken", Boolean.valueOf(budgetBroken));
                if (budgetReport.getReason() != null) {
                    budgetSummary.put("reason", budgetReport.getReason());
                }
                if (budgetReport.getTaskUsage() != null) {
                    budgetSummary.put("taskUsage", HarnessJson.convert(budgetReport.getTaskUsage(), Object.class));
                }
                activity.put("budgetReport", budgetSummary);
            }

            // 5. Block auto-submit when verifyCommand failed or budget circuit tripped (DEF-RT-06, DEF-RT-02)
            Map<String, Object> submissionMap = null;
            Map<String, Object> reviewMap = null;
            boolean shouldSubmit = autoSubmit && verifyPassed && !budgetBroken
                    && (handle == null || !handle.isCancelled());
            if (shouldSubmit) {
                StringBuilder notes = new StringBuilder();
                notes.append("Executed by Dispatched Worker `").append(workerName)
                        .append("` via `").append(finalRtType).append("` runtime `").append(finalRtId)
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
                if (handle != null && handle.leaseId != null) {
                    subP.put("leaseId", handle.leaseId);
                }
                if (handle != null && handle.fencingToken > 0L) {
                    subP.put("fencingToken", handle.fencingToken);
                }
                if (worktreePath != null && workDir != null) {
                    String wtCommit = WorkspaceGitRefHelper.captureGitRef(workDir, "HEAD");
                    if (wtCommit != null) {
                        subP.put("commitSha", wtCommit);
                        String wtTree = WorkspaceGitRefHelper.captureGitRef(workDir, "HEAD^{tree}");
                        if (wtTree != null) {
                            subP.put("treeHash", wtTree);
                        }
                    }
                }
                subP.put("completionClaim", clip(output, 260));
                subP.put("verificationNotes", notes.toString());
                ArrayNode evArr = CliJson.newArray();
                for (String eid : recordedEvidenceIds) {
                    evArr.add(eid);
                }
                subP.set("evidenceIds", evArr); HarnessOverlapBridgeSupport.attachSubmissionDeliverables(subP, diffInfo);
                Map<String, Object> subRes;
                try (DaemonAuthContext.Scope ignored = DaemonAuthContext.enter(DaemonAuthContext.agent("worker:" + workerName))) { subRes = controlPlane.submitTask(subP); }
                @SuppressWarnings("unchecked")
                Map<String, Object> sm = (Map<String, Object>) subRes.get("submission");
                submissionMap = sm;
            } else {
                workerRuntimeSupport.releaseLeaseOnNonSubmitExit(gateway, handle);
            }

            finishActivity(activity, (!verifyPassed || budgetBroken) ? "rework_required" : "completed",
                    elapsed, output, verifyFailureSummary);

            if (shouldSubmit && autoReview && submissionMap != null) {
                ObjectNode revP = CliJson.newObject();
                revP.put("taskId", taskId);
                revP.put("submissionId", String.valueOf(submissionMap.get("submissionId")));
                revP.put("runtimeInstanceId", defaultWorkerRuntimeId());
                reviewMap = dispatchReviewer(revP);
            }

            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("activityId", activityId);
            res.put("category", CATEGORY_WORKER);
            res.put("taskId", taskId);
            res.put("executionId", executionId);
            res.put("runtimeInstanceId", finalRtId);
            res.put("runtimeType", activity.get("runtimeType") == null ? runtimeType : activity.get("runtimeType"));
            res.put("status", (!verifyPassed || budgetBroken) ? "rework_required" : "completed");
            res.put("submitted", Boolean.valueOf(submissionMap != null));
            res.put("verifyFailed", Boolean.valueOf(!verifyPassed));
            res.put("needsRework", Boolean.valueOf(!verifyPassed || budgetBroken));
            if (budgetBroken) {
                res.put("budgetCircuitBroken", Boolean.TRUE);
                res.put("budgetReason", budgetReport.getReason());
            }
            if (verifyFailureSummary != null) {
                res.put("reworkGuidance", "Verification gate failed; auto-submit blocked. Fix and re-dispatch: " + verifyFailureSummary);
            }
            if (handle != null) {
                res.put("steersConsumed", Integer.valueOf(handle.steersConsumed.get()));
                res.put("leaseHeartbeats", Integer.valueOf(handle.leaseHeartbeats.get()));
            }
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
        } catch (LocalWorkerRuntimeSupport.WorkerCancelledException cancelEx) {
            return buildCancelledWorkerResult(activityId, taskId, executionId, System.currentTimeMillis() - started, activity);
        } catch (Exception ex) {
            if (handle != null && handle.isCancelled()) {
                return buildCancelledWorkerResult(activityId, taskId, executionId, System.currentTimeMillis() - started, activity);
            }
            long elapsed = System.currentTimeMillis() - started;
            workerRuntimeSupport.failExecutionOnCrash(gateway, taskId, handle, elapsed, safeErr(ex), workerActor);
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
        } finally {
            workerRuntimeSupport.unregisterActiveWorker(handle, worktreeBindingStore);
        }
    }

    private Map<String, Object> buildCancelledWorkerResult(String activityId,
                                                           String taskId,
                                                           String executionId,
                                                           long elapsedMs,
                                                           Map<String, Object> activity) {
        finishActivity(activity, "cancelled", elapsedMs, null, "Cancelled");
        Map<String, Object> cancelled = new LinkedHashMap<String, Object>();
        cancelled.put("activityId", activityId);
        cancelled.put("taskId", taskId);
        cancelled.put("executionId", executionId);
        cancelled.put("status", "cancelled");
        cancelled.put("cancelled", Boolean.TRUE);
        cancelled.put("submitted", Boolean.FALSE);
        cancelled.put("durationMs", Long.valueOf(elapsedMs));
        asyncWorkerResults.put(activityId, cancelled);
        return cancelled;
    }

    /**
     * Wait for one or more async Dispatched Workers to complete and collect their results/worktree diffs.
     */
    Map<String, Object> waitWorkers(ObjectNode params) {
        if (controlPlane.requiresRemoteCenter()) return controlPlane.executeRemoteDispatch("wait", params);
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
        controlPlane.requireLocalTasks();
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

        Map<String, String> binding = worktreeBindingStore.getBinding(taskId);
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
                worktreeBindingStore.removeBinding(taskId);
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
        if (controlPlane.requiresRemoteCenter()) return controlPlane.executeRemoteDispatch("reviewer", params);
        String taskId = optStr(params, "taskId");
        String submissionId = optStr(params, "submissionId");
        String runtimeId = firstNonBlank(optStr(params, "runtimeInstanceId"), defaultWorkerRuntimeId());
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
        Map<String, Object> runtime = resolveRuntimeForDispatch(runtimeId, null, null);
        String runtimeType = String.valueOf(runtime.get("runtimeType"));

        // Resolve worktree if the worker ran in an isolated worktree
        Path reviewWorkDir = workspacePath;
        Map<String, String> wt = worktreeBindingStore.getBinding(resolvedTaskId);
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
        return worktreeBindingStore.ensureTaskWorktree(taskId, customBranch);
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
        return WorktreeBindingStore.captureGitDiff(dir);
    }

    static Map<String, Object> runVerifyCommand(Path dir, String command, int timeoutSec) {
        return WorktreeBindingStore.runVerifyCommand(dir, command, timeoutSec, null);
    }

    private static Map<String, Object> runProcess(Path dir, List<String> cmd, int timeoutSec) {
        return WorktreeBindingStore.runProcess(dir, cmd, timeoutSec, null);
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
        return invokeRuntime(runtime, systemPrompt, userPrompt, activity, enableTools, readOnly, workingDir, maxSteps, null);
    }

    String invokeRuntime(final Map<String, Object> runtime, final String systemPrompt, final String userPrompt,
                                 final Map<String, Object> activity, final boolean enableTools, final boolean readOnly,
                                 Path workingDir, final int maxSteps, final LocalWorkerRuntimeSupport.ActiveWorkerHandle handle) throws Exception {
        final Path effectiveDir = workingDir == null ? workspacePath : workingDir.toAbsolutePath().normalize();
        final String reqId = runtime == null || runtime.get("id") == null ? defaultWorkerRuntimeId() : String.valueOf(runtime.get("id"));
        final String poolGroup = activity != null && activity.get("poolGroup") != null ? String.valueOf(activity.get("poolGroup")) : null;
        final String targetModel = activity != null && activity.get("targetModel") != null ? String.valueOf(activity.get("targetModel")) : null;
        final String taskId = activity != null && activity.get("taskId") != null ? String.valueOf(activity.get("taskId")) : null;
        final String ledgerKey = activity != null && activity.get("ledgerKey") != null ? String.valueOf(activity.get("ledgerKey"))
                : ("local:" + (controlPlane == null ? workspacePath.toString() : controlPlane.getScopeKey()));
        return poolRouter.executeWithFailover(reqId, poolGroup, readOnly ? RUNTIME_SDK : null, targetModel, 0, taskId, ledgerKey, true, listRuntimeInstances(),
                projectPolicy, profileResolver.resolveWorkspaceActiveProfile(),
                entry -> { Map<String, Object> h = profileResolver.hydrateWithProfile(entry, secretVault, runtimeInstances); if (targetModel != null && HarnessRuntimePoolRoutes.matchesModel(entry, targetModel)) { h.put("model", targetModel); } else if (runtime != null && reqId.equals(entry.get("id")) && runtime.get("model") != null) { h.put("model", runtime.get("model")); } AcpProcessIsolationSupport.applyEffectiveWorkerPermissionMode(h, runtime, enableTools, readOnly); return h; },
                hydrated -> invokeSingleRuntimeAttempt(hydrated, systemPrompt, userPrompt, activity, enableTools, readOnly, effectiveDir, maxSteps, handle),
                selected -> { if (activity != null && selected.get("id") != null) { activity.put("runtimeInstanceId", selected.get("id")); activity.put("runtimeType", selected.get("runtimeType")); if (selected.get("command") != null) activity.put("command", selected.get("command")); if (selected.get("clientKind") != null) activity.put("clientKind", selected.get("clientKind")); notifyUpdated(); } },
                () -> { if (activity != null) { activity.put("status", "queued"); activity.put("queuedAtMs", Long.valueOf(System.currentTimeMillis())); notifyUpdated(); } },
                () -> { if (activity != null) { activity.put("status", "running"); notifyUpdated(); } });
    }

    private String invokeSingleRuntimeAttempt(Map<String, Object> hydrated, String systemPrompt, String userPrompt,
                                              Map<String, Object> activity, boolean enableTools, boolean readOnly,
                                              Path effectiveDir, int maxSteps, LocalWorkerRuntimeSupport.ActiveWorkerHandle handle) throws Exception {
        String type = String.valueOf(hydrated.get("runtimeType"));
        if (RUNTIME_ACP.equalsIgnoreCase(type)) return invokeAcpRuntime(hydrated, systemPrompt + "\n\n" + userPrompt, activity, effectiveDir, handle);
        if (RUNTIME_A2A.equalsIgnoreCase(type)) return invokeA2aRuntime(hydrated, systemPrompt + "\n\n" + userPrompt, activity);
        return enableTools ? invokeSdkCodingAgentRuntime(hydrated, systemPrompt, userPrompt, activity, readOnly, effectiveDir, maxSteps, handle)
                : invokeSdkRuntime(hydrated, systemPrompt, userPrompt);
    }

    /**
     * Real in-process {@code ai4j-sdk} CodingAgent worker equipped with workspace tools (read/glob/grep
     * for read-only reviewers &amp; subagents; full FS/edit/patch/bash tools for coding workers) running in
     * {@code effectiveDir} (main workspace or isolated Git worktree) with configurable deep step budget,
     * auto-compaction/auto-continuation for coding workers, live steer/cancel hooks, pre-edit lease guard,
     * and live step/file-change streaming.
     */
    private String invokeSdkCodingAgentRuntime(Map<String, Object> runtime,
                                               String systemPrompt,
                                               String userPrompt,
                                               final Map<String, Object> activity,
                                               boolean readOnly,
                                               Path effectiveDir,
                                               int maxSteps,
                                               LocalWorkerRuntimeSupport.ActiveWorkerHandle handle) throws Exception {
        AgentModelClient client = sdkClientFactory.resolveModelClient(
                profileResolver.hydrateWithProfile(runtime, secretVault, runtimeInstances), modelClientSupplier);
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
                .skillDirectories(WorkerPromptContextBuilder.defaultUserSkillDirectories())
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
        Set<String> readOnlyTools = new HashSet<String>(Arrays.asList("read", "glob", "grep"));
        HarnessCommandGateway gateway = controlPlane == null ? null : controlPlane.getGateway();

        io.github.lnyocly.ai4j.coding.CodingAgentBuilder workerBuilder = CodingAgents.builder()
                .modelClient(client)
                .model(effectiveModel)
                .workspaceContext(wsCtx)
                .codingOptions(codingOpts)
                .agentOptions(agentOpts)
                .instructions(systemPrompt)
                .permissionPolicy(readOnly
                        ? AgentPermissionPolicies.allowTools(readOnlyTools)
                        : AgentPermissionPolicies.allowAll());
        if (handle != null) {
            workerBuilder.modelRequestHook(workerRuntimeSupport.createSteerAndCancelHook(
                    gateway, handle, activity, this::notifyUpdated));
            workerBuilder.toolInterceptor(workerRuntimeSupport.createPreEditLeaseGuard(gateway, handle));
        }
        CodingAgent workerAgent = workerBuilder.build();

        final long[] lastEmitAt = new long[]{0L};
        final StringBuilder liveBuf = new StringBuilder();
        final FleetEdgeRuntimeHooks.RuntimeState edge = FleetEdgeRuntimeHooks.currentState();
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
                            FleetEdgeCheckpointResume.saveCompletedSteps(edge, activity);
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
        if (handle != null && result != null) {
            handle.lastResultRef.set(result);
        }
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
        if (!"write".equals(lower) && !"edit".equals(lower) && !"apply_patch".equals(lower)) {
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

    String invokeSdkRuntime(Map<String, Object> runtime, String systemPrompt, String userPrompt) throws Exception {
        AgentModelClient client = sdkClientFactory.resolveModelClient(
                profileResolver.hydrateWithProfile(runtime, secretVault, runtimeInstances), modelClientSupplier);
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
        return invokeAcpRuntime(runtime, promptText, activity, workingDir, null);
    }

    String invokeAcpRuntime(Map<String, Object> runtime,
                            String promptText,
                            Map<String, Object> activity,
                            Path workingDir,
                            LocalWorkerRuntimeSupport.ActiveWorkerHandle handle) throws Exception {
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
        AcpProcessIsolationSupport.AcpIsolationPlan isolationPlan = AcpProcessIsolationSupport.applyToProcessBuilder(
                pb, profileResolver.hydrateWithProfile(runtime, secretVault, runtimeInstances), configDir);
        Process proc = pb.start();
        final StringBuilder stderrTail = AcpProcessIoSupport.startProcessStderrDrain(proc.getErrorStream(), "ai4j-acp-worker-stderr");
        if (handle != null) {
            handle.registerProcess(proc);
        }
        try {
            BufferedWriter stdin = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));
            BufferedReader stdout = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));

            // 1. ACP initialize
            sendJsonRpc(stdin, 1, "initialize", mapOf("protocolVersion", 1, "clientInfo",
                    mapOf("name", "ai4j-harness-ceo", "version", "2.8.2")));
            readJsonRpcResponse(stdout, 1, null);

            // 2. ACP session/new (prefer local read-only knowledge MCP in TOOL_AUTO; fallback on RPC rejection)
            List<Map<String, Object>> mcpServers = isolationPlan.isInjectMcpServers()
                    ? buildExternalAcpKnowledgeMcpServers() : Collections.<Map<String, Object>>emptyList();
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
            nextRpcId = RuntimeConnectivityProbeSupport.applySessionModelSelection(stdin, stdout, sessionId, sessResp.path("result"), runtime.get("model") == null ? null : String.valueOf(runtime.get("model")), nextRpcId);
            nextRpcId = RuntimeConnectivityProbeSupport.applySessionModeSelection(stdin, stdout, sessionId, sessResp.path("result"), isolationPlan.getPermissionMode(), nextRpcId);
            // 3. ACP session/prompt (send asynchronously so large prompts never deadlock against stdout/stderr OS pipes)
            String effectivePromptText = knowledgeMcpAttached ? appendExternalAcpWikiDeltaForKnowledge(promptText) : enrichExternalAcpPromptForKnowledge(promptText);
            java.util.concurrent.atomic.AtomicReference<IOException> promptWriteErr = new java.util.concurrent.atomic.AtomicReference<IOException>();
            AcpProcessIoSupport.sendJsonRpcAsync(stdin, nextRpcId, "session/prompt", mapOf("sessionId", sessionId, "prompt", Collections.singletonList(mapOf("type", "text", "text", effectivePromptText))), promptWriteErr);
            StringBuilder collected = new StringBuilder();
            ObjectNode promptResp = readJsonRpcResponse(stdout, stdin, nextRpcId, collected, activity, isolationPlan.getPermissionMode());
            if (promptWriteErr.get() != null) throw promptWriteErr.get();
            String finalText = collected.toString().trim();
            if (finalText.isEmpty()) {
                String fallback = promptResp.path("result").path("output").asText("");
                if (fallback.isEmpty()) {
                    fallback = promptResp.path("result").toString();
                }
                finalText = fallback;
            }
            return finalText;
        } catch (IOException ex) {
            String errTail = AcpProcessIoSupport.readStderrTail(stderrTail);
            throw errTail.isEmpty() ? ex : new IOException(ex.getMessage() + " (stderr: " + errTail + ")", ex);
        } finally {
            if (handle != null) {
                handle.clearProcess(proc);
            }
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
        synchronized (stdin) {
            stdin.write(CliJson.toJson(frame));
            stdin.write("\n");
            stdin.flush();
        }
    }

    private ObjectNode readJsonRpcResponse(BufferedReader stdout, int expectedId, StringBuilder collectedChunks) throws IOException {
        return readJsonRpcResponse(stdout, null, expectedId, collectedChunks, null, "safe");
    }

    private ObjectNode readJsonRpcResponse(BufferedReader stdout,
                                           BufferedWriter stdin,
                                           int expectedId,
                                           StringBuilder collectedChunks,
                                           Map<String, Object> activity,
                                           String permissionMode) throws IOException {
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
            String rpcMethod = msg.path("method").asText("");
            if (("session/request_permission".equals(rpcMethod) || "request_permission".equals(rpcMethod)) && msg.has("id")) {
                boolean bypass = "bypass".equalsIgnoreCase(permissionMode);
                boolean readOnlyPerm = "read-only".equalsIgnoreCase(permissionMode);
                FleetEdgeRuntimeHooks.RuntimeState edgeState = FleetEdgeRuntimeHooks.currentState();
                if (!bypass && !readOnlyPerm && edgeState != null) {
                    String title = msg.path("params").path("toolCall").path("title").asText(rpcMethod);
                    edgeState.bridgeEscalation("ACP unattended permission request: " + title,
                            Arrays.asList("approve", "reject"), "reject",
                            "Unattended ACP Edge execution requested tool permission; escalated to Hub.");
                }
                if (stdin != null) {
                    Map<String, Object> outcome = RuntimeConnectivityProbeSupport.buildPermissionOutcome(msg.path("params"), permissionMode);
                    Map<String, Object> reply = new LinkedHashMap<String, Object>();
                    reply.put("jsonrpc", "2.0");
                    reply.put("id", msg.get("id"));
                    reply.put("result", mapOf("outcome", outcome));
                    synchronized (stdin) {
                        stdin.write(CliJson.toJson(reply));
                        stdin.write("\n");
                        stdin.flush();
                    }
                }
                continue;
            }
            if (collectedChunks != null && "session/update".equals(rpcMethod)) {
                JsonNode update = msg.path("params").path("update");
                if (WorkerPromptContextBuilder.applyAcpSessionUpdate(activity, update, collectedChunks) && activity != null) {
                    long now = System.currentTimeMillis();
                    if (update.path("sessionUpdate").asText("").contains("tool") || now - lastEmitAt >= 400L) {
                        lastEmitAt = now;
                        notifyUpdated();
                    }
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
     * Real A2A 1.0 JSON-RPC 2.0 Client delegated to {@link A2aRuntimeBridge} (backed by {@code ai4j-a2a}):
     * prefers A2A 1.0 {@code SendStreamingMessage} / {@code SendMessage} with transparent legacy fallback.
     */
    String invokeA2aRuntime(Map<String, Object> runtime, String promptText) throws IOException {
        return invokeA2aRuntime(runtime, promptText, null);
    }

    String invokeA2aRuntime(Map<String, Object> runtime, String promptText, final Map<String, Object> activity) throws IOException {
        boolean stream = activity != null && !Boolean.FALSE.equals(runtime.get("stream"));
        A2aRuntimeBridge.StepRecorder recorder = activity == null ? null : new A2aRuntimeBridge.StepRecorder() {
            @Override
            public void record(String kind, String title, String detail) {
                if ("stream".equals(title)) {
                    activity.put("liveOutput", clip(detail, 4000));
                } else {
                    String status = title != null && title.toLowerCase(Locale.ROOT).contains("completed") ? "done" : "running";
                    appendActivityStep(activity, kind, title, status, detail);
                }
                notifyUpdated();
            }
        };
        return A2aRuntimeBridge.invoke(profileResolver.hydrateWithProfile(runtime, secretVault, runtimeInstances), promptText, stream, recorder);
    }

    // ---- Runtime Instance Registry Management (SDK / ACP / A2A) ----

    List<Map<String, Object>> listRuntimeInstances() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Map<String, Object> sdkDefault = HarnessRuntimePoolRoutes.buildSdkDefaultEntry(
                activeModelSupplier == null ? "active" : activeModelSupplier.get(), countLiveForRuntime("sdk-default"));
        profileResolver.enrichSanitizedEntryWithProfile(sdkDefault, sdkDefault);
        poolRouter.enrichRuntimeEntry(sdkDefault);
        out.add(sdkDefault);

        for (Map<String, Object> r : runtimeInstances) {
            out.add(sanitizeRuntimeEntryForClient(r));
        }
        return out;
    }

    private Map<String, Object> sanitizeRuntimeEntryForClient(Map<String, Object> raw) {
        Map<String, Object> copy = RuntimeSecretVault.sanitizeForClient(raw);
        copy.put("source", "local");
        copy.put("liveSessions", countLiveForRuntime(String.valueOf(raw.get("id"))));
        profileResolver.enrichSanitizedEntryWithProfile(copy, raw);
        acpClientDetector.enrichRuntimeEntry(copy);
        poolRouter.enrichRuntimeEntry(copy);
        return copy;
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

    Map<String, Object> createRuntimeInstance(ObjectNode params) {
        RuntimeInstanceRegistration.Result reg = RuntimeInstanceRegistration.findOrBuild(
                params, runtimeInstances, secretVault, listAcpPresets(), entry -> {
                    sdkClientFactory.invalidate(String.valueOf(entry.get("id")));
                    probeRuntimeEntry(entry);
                });
        if (!reg.existed) {
            saveRuntimeInstances();
            notifyUpdated();
        }
        return RuntimeInstanceRegistration.result(sanitizeRuntimeEntryForClient(reg.entry), reg.existed);
    }

    Map<String, Object> updateRuntimeInstance(ObjectNode params) {
        String id = requiredStr(params, "id");
        for (Map<String, Object> r : runtimeInstances) {
            if (id.equals(r.get("id"))) {
                boolean credsChanged = HarnessRuntimePoolRoutes.applyRuntimeUpdate(r, params, secretVault);
                sdkClientFactory.invalidate(id);
                if (credsChanged) { poolRouter.resetCircuit(id); }
                probeRuntimeEntry(r);
                saveRuntimeInstances();
                notifyUpdated();
                return Collections.<String, Object>singletonMap("runtime", sanitizeRuntimeEntryForClient(r));
            }
        }
        throw new IllegalArgumentException("Runtime instance not found: " + id);
    }

    Map<String, Object> removeRuntimeInstance(ObjectNode params) {
        String id = requiredStr(params, "id");
        boolean removed = removeRuntimeById(id);
        sdkClientFactory.invalidate(id);
        poolRouter.removeRuntime(id);
        secretVault.removeRuntimeSecrets(id);
        saveRuntimeInstances();
        notifyUpdated();
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("id", id);
        res.put("removed", removed);
        return res;
    }

    Map<String, Object> resetRuntimeCircuit(ObjectNode params) {
        String id = requiredStr(params, "id");
        poolRouter.resetCircuit(id);
        notifyUpdated();
        return Collections.<String, Object>singletonMap("runtime", resolveRuntime(id));
    }

    Map<String, Object> getRuntimePoolStatus() {
        Map<String, Object> snap = poolRouter.poolSummarySnapshot(listRuntimeInstances(), autoClaimScheduler.statusSnapshot());
        snap.put("projectPolicy", projectPolicy.snapshot());
        return snap;
    }
    Map<String, Object> toggleWorkerWhitelist(ObjectNode params) { return HarnessRuntimePoolRoutes.toggleWorkerWhitelist(params, this); }
    Map<String, Object> configureRuntimePoolPolicy(ObjectNode params) { Map<String, Object> r = HarnessRuntimePoolRoutes.configureRuntimePoolPolicy(params, poolRouter, projectPolicy, this); notifyUpdated(); return r; }
    Map<String, Object> configureMemoryPolicy(ObjectNode params) { Map<String, Object> r = HarnessRuntimePoolRoutes.configureMemoryPolicy(params, projectPolicy, dreamEngine); notifyUpdated(); return r; }
    void setMachineMaxConcurrent(int maxConcurrent) { poolRouter.setMachineMaxConcurrent(maxConcurrent); notifyUpdated(); }
    int getMachineMaxConcurrent() { return poolRouter.getMachineMaxConcurrent(); }
    ProjectIsolationPolicyStore getProjectPolicyStore() { return projectPolicy; }
    ProviderProfileRuntimeResolver getProfileResolver() { return profileResolver; }
    Map<String, Object> configureAutoClaim(ObjectNode params) { Map<String, Object> s = autoClaimScheduler.configure(params); notifyUpdated(); return s; }
    Map<String, Object> triggerAutoClaim() { Map<String, Object> s = autoClaimScheduler.tickOnce(); notifyUpdated(); return s; }
    List<Map<String, Object>> getActivePoolAlerts() { return poolRouter.activePoolAlertsSnapshot(); }
    void setRuntimePoolEventSink(RuntimePoolRouter.RuntimeEventSink sink) { poolRouter.setEventSink(sink); }
    RuntimePoolRouter getPoolRouter() { return poolRouter; }
    LocalAutoClaimScheduler getAutoClaimScheduler() { return autoClaimScheduler; }
    RuntimeSdkClientFactory getSdkClientFactory() { return sdkClientFactory; }
    Map<String, Object> dispatchAutoClaimedTask(TaskRecord task, ExecutionRecord claimedExec, String poolGroup, boolean useWorktree) {
        return dispatchWorker(HarnessRuntimePoolRoutes.buildAutoClaimDispatchParams(task, poolGroup, useWorktree && isGitRepository(workspacePath)));
    }

    Map<String, Object> probeRuntimeInstance(ObjectNode params) {
        String id = requiredStr(params, "id");
        if ("sdk-default".equals(id)) return Collections.<String, Object>singletonMap("runtime", listRuntimeInstances().get(0));
        for (Map<String, Object> r : runtimeInstances) {
            if (id.equals(r.get("id"))) {
                Map<String, Object> out = RuntimeConnectivityProbeSupport.executeRuntimeProbeAction(
                        r, optStr(params, "mode"), optStr(params, "model"), sdkClientFactory, acpClientDetector,
                        secretVault, profileResolver, runtimeInstances, workspacePath, configDir, poolRouter);
                saveRuntimeInstances();
                notifyUpdated();
                out.put("runtime", sanitizeRuntimeEntryForClient(r));
                return out;
            }
        }
        throw new IllegalArgumentException("Runtime instance not found: " + id);
    }

    private void probeRuntimeEntry(Map<String, Object> entry) {
        HarnessRuntimePoolRoutes.probeRuntimeEntry(entry, sdkClientFactory, acpClientDetector, secretVault, profileResolver, runtimeInstances, poolRouter);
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
        out.put("runtimePool", getRuntimePoolStatus());
        out.put("acpPresets", listAcpPresets());
        out.put("a2aServer", inboundA2aServer.status());
        return out;
    }

    Map<String, Object> beginActivity(String category,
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

    void finishActivity(Map<String, Object> a, String status, long durationMs, String output, String error) {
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

    private String defaultWorkerRuntimeId() {
        return (ProviderProfileRuntimeResolver.hasWorkerWhitelist(runtimeInstances) || projectPolicy.isChannelRestricted())
                ? "auto" : "sdk-default";
    }

    Map<String, Object> resolveRuntimeForDispatch(String runtimeId, String poolGroup, String targetModel) {
        if ("auto".equalsIgnoreCase(runtimeId)) {
            List<Map<String, Object>> cands = poolRouter.selectCandidates("auto", poolGroup, null, targetModel, 0, null, null,
                    listRuntimeInstances(), true, projectPolicy, profileResolver.resolveWorkspaceActiveProfile());
            if (!cands.isEmpty()) return cands.get(0);
            Map<String, Object> sentinel = new LinkedHashMap<String, Object>();
            sentinel.put("id", "auto");
            sentinel.put("runtimeType", RUNTIME_SDK);
            if (poolGroup != null) sentinel.put("poolGroup", poolGroup);
            if (targetModel != null) sentinel.put("model", targetModel);
            return sentinel;
        }
        return resolveRuntime(runtimeId);
    }

    Map<String, Object> resolvePublicRuntimeById(String runtimeId) { Map<String, Object> r = HarnessRuntimePoolRoutes.findById(listRuntimeInstances(), runtimeId); return r == null ? null : new LinkedHashMap<String, Object>(r); }
    Map<String, Object> resolveHydratedRuntimeById(String runtimeId) { Map<String, Object> r = HarnessRuntimePoolRoutes.findById(runtimeInstances, runtimeId); return r == null ? null : profileResolver.hydrateWithProfile(r, secretVault, runtimeInstances); }
    Path getConfigDir() { return configDir; }
    private Map<String, Object> resolveRuntime(String runtimeId) {
        List<Map<String, Object>> all = listRuntimeInstances();
        Map<String, Object> found = HarnessRuntimePoolRoutes.findById(all, runtimeId);
        if (found != null) return found;
        if (ProviderProfileRuntimeResolver.hasWorkerWhitelist(runtimeInstances) || projectPolicy.isChannelRestricted()) { Map<String, Object> u = new LinkedHashMap<String, Object>(); u.put("id", runtimeId); u.put("runtimeType", RUNTIME_SDK); return u; }
        return all.get(0);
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

    private void loadRuntimeInstances() { secretVault.loadRuntimeInstancesFile(runtimeInstancesFile, runtimeInstances); }
    private void saveRuntimeInstances() { secretVault.saveRuntimeInstancesFile(runtimeInstancesFile, runtimeInstances); }
    private void notifyUpdated() { if (onAgentsUpdated != null) { try { onAgentsUpdated.run(); } catch (RuntimeException ignored) { } } }

    // ---- Utility Helpers ----

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) { m.put(String.valueOf(kv[i]), kv[i + 1]); }
        return m;
    }

    private static String requiredStr(ObjectNode p, String key) {
        String v = optStr(p, key);
        if (v == null) throw new IllegalArgumentException("Missing required parameter: " + key);
        return v;
    }

    private static String optStr(ObjectNode p, String key) {
        return (p == null || !p.has(key) || p.get(key).isNull()) ? null : safeTrim(p.get(key).asText());
    }

    private static List<String> stringList(ObjectNode p, String key) {
        List<String> list = new ArrayList<String>();
        if (p != null && p.has(key) && p.get(key).isArray()) {
            for (JsonNode n : p.get(key)) { String v = safeTrim(n == null ? null : n.asText()); if (v != null) list.add(v); }
        }
        return list;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) { String t = safeTrim(v); if (t != null) return t; }
        return null;
    }

    private static String safeTrim(String text) { if (text == null) return null; String t = text.trim(); return t.isEmpty() ? null : t; }
    private static String clip(String text, int max) { if (text == null) return ""; String clean = text.replace('\r', ' ').replace('\n', ' ').trim(); return clean.length() <= max ? clean : clean.substring(0, max) + "..."; }
    private static String safeErr(Throwable t) { return t == null ? "unknown error" : (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()); }
}
