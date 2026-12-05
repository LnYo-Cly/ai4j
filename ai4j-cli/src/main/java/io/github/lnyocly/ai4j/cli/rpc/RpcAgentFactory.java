package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolExecution;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.agent.tool.AsyncToolExecutor;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.CliProtocol;
import io.github.lnyocly.ai4j.cli.acp.AcpToolApprovalDecorator;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.config.CliWorkspaceConfig;
import io.github.lnyocly.ai4j.cli.factory.DefaultCodingCliAgentFactory;
import io.github.lnyocly.ai4j.coding.CodingAgentOptions;
import io.github.lnyocly.ai4j.coding.compact.CodingSessionCompactor;
import io.github.lnyocly.ai4j.coding.shell.DefaultShellProfileProvider;
import io.github.lnyocly.ai4j.coding.shell.LocalShellCommandExecutor;
import io.github.lnyocly.ai4j.coding.shell.ShellProfile;
import io.github.lnyocly.ai4j.coding.shell.ShellProfileProvider;
import io.github.lnyocly.ai4j.coding.tool.ToolExecutorDecorator;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceFolder;
import io.github.lnyocly.ai4j.harness.HarnessPrompts;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import io.github.lnyocly.ai4j.tui.TerminalIO;
import io.github.lnyocly.ai4j.tui.TuiInteractionState;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;

/**
 * CodingCliAgentFactory variant for {@link TuiBridgeService} that:
 * <ol>
 *   <li>Delegates tool approval decisions to an asynchronous {@link AcpToolApprovalDecorator.PermissionGateway}.</li>
 *   <li>Emits per-tool live execution lifecycle callbacks ({@link ToolLifecycleListener}) immediately when each
 *       individual tool completes — even if a sibling tool in the same step is still awaiting user approval.</li>
 *   <li>Dynamically forwards the active {@code reasoningEffort} across all 4 protocols (Chat, Responses, Messages,
 *       and Gemini) and automatically retries transient HTTP 429 / 5xx / timeout failures with exponential backoff.</li>
 *   <li>Composes dynamic host + Cordis plugin tools alongside MCP tools without requiring session restarts.</li>
 * </ol>
 */
final class RpcAgentFactory extends DefaultCodingCliAgentFactory {

    interface ToolLifecycleListener {
        void onToolCompletedEarly(String toolName, AgentToolCall call, String output, boolean failed);
    }

    interface PromptBudgetListener {
        void onPromptBudgetMeasured(int systemPromptTokens, int toolDefTokens);
    }

    static final class RetryPolicy {
        final boolean enabled;
        final int maxRetries;
        final long initialDelayMs;
        final long maxDelayMs;
        final boolean retryMidStream;

        RetryPolicy(boolean enabled, int maxRetries, long initialDelayMs, long maxDelayMs, boolean retryMidStream) {
            this.enabled = enabled;
            this.maxRetries = Math.max(0, Math.min(10, maxRetries));
            this.initialDelayMs = Math.max(0L, Math.min(30000L, initialDelayMs));
            this.maxDelayMs = Math.max(this.initialDelayMs, Math.min(120000L, maxDelayMs));
            this.retryMidStream = retryMidStream;
        }

        static RetryPolicy defaults() {
            return new RetryPolicy(true, 4, 1000L, 15000L, true);
        }
    }

    private final AcpToolApprovalDecorator.PermissionGateway permissionGateway;
    private final Supplier<String> reasoningEffortSupplier;
    private final ToolLifecycleListener lifecycleListener;
    private final AgentToolRegistry additionalToolRegistry;
    private final ToolExecutor additionalToolExecutor;
    private volatile Supplier<String> modeSupplier;
    private volatile Supplier<Boolean> planModeSupplier;
    private volatile Supplier<ApprovalMode> approvalModeSupplier;
    private volatile Supplier<String> webSearchModeSupplier;
    private volatile Supplier<List<Map<String, Object>>> turnImagePartsSupplier;
    private volatile Supplier<RetryPolicy> retryPolicySupplier;
    private volatile Supplier<Boolean> teamCollaborationSupplier;
    private volatile Supplier<String> mcpToolModeSupplier;
    private volatile PromptBudgetListener promptBudgetListener;
    private volatile Supplier<String> harnessContextSupplier;
    private volatile Supplier<String> a2uiPromptSupplier;
    private volatile Supplier<String> outputStyleSupplier;
    private volatile Supplier<Boolean> knowledgeToolsActiveSupplier;
    private volatile ToolResultPruner toolResultPruner;
    private volatile BackgroundJobManager backgroundJobManager;
    private volatile DocumentParserService documentParserService;
    private volatile SecretMaskingService secretMaskingService;
    private volatile TuiHostTools hostToolsBridge;
    private volatile Supplier<Collection<Path>> extraReadableRootsSupplier;
    private volatile Supplier<List<WorkspaceFolder>> attachedFoldersSupplier;
    private volatile Supplier<List<String>> activeModelModalitiesSupplier;
    private volatile Supplier<String> shellProfileSupplier;
    private final ShellProfileProvider shellProfileProvider = new DefaultShellProfileProvider();

    void setModeSupplier(Supplier<String> modeSupplier) { this.modeSupplier = modeSupplier; }
    void setPlanModeSupplier(Supplier<Boolean> planModeSupplier) { this.planModeSupplier = planModeSupplier; }
    void setApprovalModeSupplier(Supplier<ApprovalMode> approvalModeSupplier) { this.approvalModeSupplier = approvalModeSupplier; }
    void setWebSearchModeSupplier(Supplier<String> webSearchModeSupplier) { this.webSearchModeSupplier = webSearchModeSupplier; }
    void setTurnImagePartsSupplier(Supplier<List<Map<String, Object>>> turnImagePartsSupplier) { this.turnImagePartsSupplier = turnImagePartsSupplier; }
    void setRetryPolicySupplier(Supplier<RetryPolicy> retryPolicySupplier) { this.retryPolicySupplier = retryPolicySupplier; }
    void setTeamCollaborationSupplier(Supplier<Boolean> teamCollaborationSupplier) { this.teamCollaborationSupplier = teamCollaborationSupplier; }
    void setMcpToolModeSupplier(Supplier<String> mcpToolModeSupplier) { this.mcpToolModeSupplier = mcpToolModeSupplier; }
    void setPromptBudgetListener(PromptBudgetListener promptBudgetListener) { this.promptBudgetListener = promptBudgetListener; }
    void setHarnessContextSupplier(Supplier<String> harnessContextSupplier) { this.harnessContextSupplier = harnessContextSupplier; }
    void setA2uiPromptSupplier(Supplier<String> a2uiPromptSupplier) { this.a2uiPromptSupplier = a2uiPromptSupplier; }
    void setOutputStyleSupplier(Supplier<String> outputStyleSupplier) { this.outputStyleSupplier = outputStyleSupplier; }
    void setKnowledgeToolsActiveSupplier(Supplier<Boolean> knowledgeToolsActiveSupplier) { this.knowledgeToolsActiveSupplier = knowledgeToolsActiveSupplier; }

    @Override
    protected boolean flattenMcpToolsIntoTopLevelRegistry() {
        String mode = mcpToolModeSupplier == null ? "gateway" : mcpToolModeSupplier.get();
        return "eager".equalsIgnoreCase(mode);
    }

    void setToolResultPruner(ToolResultPruner toolResultPruner) { this.toolResultPruner = toolResultPruner; }
    void setBackgroundJobManager(BackgroundJobManager backgroundJobManager) { this.backgroundJobManager = backgroundJobManager; }
    void setDocumentParserService(DocumentParserService documentParserService) { this.documentParserService = documentParserService; }
    void setSecretMaskingService(SecretMaskingService secretMaskingService) { this.secretMaskingService = secretMaskingService; }
    void setHostToolsBridge(TuiHostTools hostToolsBridge) { this.hostToolsBridge = hostToolsBridge; }
    void setExtraReadableRootsSupplier(Supplier<Collection<Path>> extraReadableRootsSupplier) { this.extraReadableRootsSupplier = extraReadableRootsSupplier; }
    void setAttachedFoldersSupplier(Supplier<List<WorkspaceFolder>> attachedFoldersSupplier) { this.attachedFoldersSupplier = attachedFoldersSupplier; }
    void setActiveModelModalitiesSupplier(Supplier<List<String>> activeModelModalitiesSupplier) { this.activeModelModalitiesSupplier = activeModelModalitiesSupplier; }

    @Override
    protected WorkspaceContext buildWorkspaceContext(CodeCommandOptions options, CliWorkspaceConfig workspaceConfig) {
        WorkspaceContext base = super.buildWorkspaceContext(options, workspaceConfig);
        Supplier<List<WorkspaceFolder>> sup = attachedFoldersSupplier;
        return WorkspaceFolderSupport.applyFoldersToContext(base, sup == null ? null : sup.get());
    }
    void setShellProfileSupplier(Supplier<String> shellProfileSupplier) { this.shellProfileSupplier = shellProfileSupplier; }

    ShellProfileProvider getShellProfileProvider() {
        return shellProfileProvider;
    }

    List<ShellProfile> listAvailableShellProfiles() {
        return shellProfileProvider.listProfiles();
    }

    ShellProfile resolveActiveShellProfile() {
        Supplier<String> sup = shellProfileSupplier;
        String configured = sup == null ? DefaultShellProfileProvider.PROFILE_AUTO : sup.get();
        return shellProfileProvider.resolveProfile(configured);
    }

    LocalShellCommandExecutor createLocalShellCommandExecutor(WorkspaceContext workspaceContext, long defaultTimeoutMs) {
        ShellProfile active = resolveActiveShellProfile();
        return new LocalShellCommandExecutor(
                workspaceContext,
                defaultTimeoutMs,
                shellProfileProvider,
                active == null ? DefaultShellProfileProvider.PROFILE_AUTO : active.getId()
        );
    }

    @Override
    protected CodingAgentOptions buildCodingOptions(CodeCommandOptions options,
                                                    TerminalIO terminal,
                                                    TuiInteractionState interactionState) {
        CodingAgentOptions base = super.buildCodingOptions(options, terminal, interactionState);
        ShellProfile active = resolveActiveShellProfile();
        String profileId = active != null && active.getId() != null && !active.getId().trim().isEmpty()
                ? active.getId().trim()
                : DefaultShellProfileProvider.PROFILE_AUTO;
        return base.toBuilder()
                .shellProfile(profileId)
                .build();
    }

    RpcAgentFactory(AcpToolApprovalDecorator.PermissionGateway permissionGateway) {
        this(permissionGateway, null, null, null, null);
    }

    RpcAgentFactory(AcpToolApprovalDecorator.PermissionGateway permissionGateway,
                    Supplier<String> reasoningEffortSupplier) {
        this(permissionGateway, reasoningEffortSupplier, null, null, null);
    }

    RpcAgentFactory(AcpToolApprovalDecorator.PermissionGateway permissionGateway,
                    Supplier<String> reasoningEffortSupplier,
                    ToolLifecycleListener lifecycleListener) {
        this(permissionGateway, reasoningEffortSupplier, lifecycleListener, null, null);
    }

    RpcAgentFactory(AcpToolApprovalDecorator.PermissionGateway permissionGateway,
                    Supplier<String> reasoningEffortSupplier,
                    ToolLifecycleListener lifecycleListener,
                    AgentToolRegistry additionalToolRegistry,
                    ToolExecutor additionalToolExecutor) {
        this.permissionGateway = permissionGateway;
        this.reasoningEffortSupplier = reasoningEffortSupplier;
        this.lifecycleListener = lifecycleListener;
        this.additionalToolRegistry = additionalToolRegistry;
        this.additionalToolExecutor = additionalToolExecutor;
    }

    @Override
    protected AgentToolRegistry createAdditionalToolRegistry(CodeCommandOptions options) {
        return additionalToolRegistry;
    }

    @Override
    protected ToolExecutor createAdditionalToolExecutor(CodeCommandOptions options) {
        return additionalToolExecutor;
    }

    private static WorkspaceProvisioningService.SshConfig resolveSshTarget(CodeCommandOptions options) {
        if (options == null || options.getWorkspace() == null || options.getWorkspace().trim().isEmpty()) {
            return null;
        }
        return WorkspaceProvisioningService.loadWorkspaceSshTarget(java.nio.file.Paths.get(options.getWorkspace().trim()));
    }

    private static String buildSshGuidance(WorkspaceProvisioningService.SshConfig ssh) {
        if (ssh == null) {
            return null;
        }
        return "<ssh_workspace>\n"
                + "You are connected to remote host ssh://" + ssh.username + "@" + ssh.host + ":" + ssh.port + ssh.remotePath + ".\n"
                + "All `bash`, `read_file`, `write_file`, and `apply_patch` calls execute directly on this remote SSH host in `" + ssh.remotePath + "` (NOT on the local Windows machine). "
                + "Use POSIX/Linux commands and POSIX paths rather than Windows `dir`/`cmd`.\n"
                + "</ssh_workspace>";
    }

    @Override
    protected AgentModelClient createModelClient(CodeCommandOptions options, CliProtocol protocol) {
        AgentModelClient delegate = super.createModelClient(options, protocol);
        if (delegate == null) {
            return null;
        }
        String sshGuidance = buildSshGuidance(resolveSshTarget(options));
        ResilientReasoningModelClient client = new ResilientReasoningModelClient(
                delegate,
                protocol,
                reasoningEffortSupplier,
                modeSupplier,
                planModeSupplier,
                webSearchModeSupplier,
                turnImagePartsSupplier,
                retryPolicySupplier,
                teamCollaborationSupplier,
                sshGuidance,
                5,
                1000L
        );
        client.setMcpToolModeSupplier(mcpToolModeSupplier);
        client.setPromptBudgetListener(promptBudgetListener);
        client.setHarnessContextSupplier(harnessContextSupplier);
        client.setA2uiPromptSupplier(a2uiPromptSupplier);
        client.setOutputStyleSupplier(outputStyleSupplier);
        client.setKnowledgeToolsActiveSupplier(knowledgeToolsActiveSupplier);
        return client;
    }

    private static final Set<String> PLAN_MODE_BLOCKED_TOOLS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    "write_file", "edit", "edit_file", "apply_patch", "bash", "bash_process",
                    TuiHostTools.TOOL_JOB_START, TuiHostTools.TOOL_ENTER_WORKTREE,
                    TuiHostTools.TOOL_EXIT_WORKTREE, TuiHostTools.TOOL_PLUGIN_CREATE
            )
    ));

    private boolean isPlanModeActive() {
        Supplier<Boolean> sup = planModeSupplier;
        return sup != null && Boolean.TRUE.equals(sup.get());
    }

    private String maskAndPruneOutput(String toolName, AgentToolCall call, String output) {
        String masked = output;
        SecretMaskingService masker = secretMaskingService;
        if (masker != null && masked != null) {
            masked = masker.mask(masked);
        }
        return pruneOutput(toolName, call, masked);
    }

    private String maybeInterceptReadFileMedia(CodeCommandOptions options, AgentToolCall call) throws Exception {
        if (call == null) {
            return null;
        }
        ObjectNode args = CliJson.parseObjectOrNull(call.getArguments());
        if (args == null) {
            return null;
        }
        String rawPath = CliJson.getString(args, "path");
        if (rawPath == null || rawPath.trim().isEmpty()) {
            rawPath = CliJson.getString(args, "file_path");
        }
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return null;
        }
        Path wsPath = (options == null || options.getWorkspace() == null || options.getWorkspace().trim().isEmpty())
                ? Paths.get(".").toAbsolutePath().normalize()
                : Paths.get(options.getWorkspace().trim()).toAbsolutePath().normalize();
        Path candidate = Paths.get(rawPath.trim());
        Path resolved = candidate.isAbsolute()
                ? candidate.toAbsolutePath().normalize()
                : wsPath.resolve(candidate).normalize();
        if (!Files.isRegularFile(resolved)) {
            return null;
        }
        Path fileNameObj = resolved.getFileName();
        String fileName = fileNameObj == null ? "" : fileNameObj.toString();
        String ext = TuiHostTools.extractFileExtension(fileName);

        // 1. Images -> delegate to TuiHostTools.executeReadImage (attaches vision part + emits turn.media)
        if (DocumentParserService.isImageExtension(ext) && hostToolsBridge != null) {
            return hostToolsBridge.executeReadImage(call);
        }
        // 2. PDF / Office docs -> delegate to DocumentParserService (MinerU + SHA-256 cache + fallback)
        if (DocumentParserService.isDocumentExtension(ext) && documentParserService != null) {
            return CliJson.toJson(documentParserService.parseDocument(resolved));
        }
        // 3. Audio / Video -> structured metadata + model modality hint (prevents MalformedInputException)
        if ((DocumentParserService.isAudioExtension(ext) || DocumentParserService.isVideoExtension(ext))
                && documentParserService != null) {
            String displayPath = resolved.startsWith(wsPath)
                    ? wsPath.relativize(resolved).toString().replace('\\', '/')
                    : resolved.toString();
            List<String> modalities = activeModelModalitiesSupplier == null
                    ? Collections.singletonList("text")
                    : activeModelModalitiesSupplier.get();
            return CliJson.toJson(documentParserService.buildMediaMetadataResponse(resolved, displayPath, modalities));
        }
        // 4. Extra readable skill roots outside workspace (Level 3 skill resource access)
        if (!resolved.startsWith(wsPath) && isUnderExtraReadableRoots(resolved)) {
            return readTextFileWithLineRange(resolved, args);
        }
        return null;
    }

    private boolean isUnderExtraReadableRoots(Path resolved) {
        Supplier<Collection<Path>> sup = extraReadableRootsSupplier;
        if (sup == null || resolved == null) {
            return false;
        }
        Collection<Path> roots = sup.get();
        if (roots == null || roots.isEmpty()) {
            return false;
        }
        Path norm = resolved.toAbsolutePath().normalize();
        for (Path root : roots) {
            if (root != null && norm.startsWith(root.toAbsolutePath().normalize())) {
                return true;
            }
        }
        return false;
    }

    private static String readTextFileWithLineRange(Path file, ObjectNode args) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        int total = lines.size();
        int start = 1;
        int end = total;
        if (args != null) {
            if (args.has("startLine") && args.get("startLine").isNumber()) {
                start = Math.max(1, args.get("startLine").asInt(1));
            } else if (args.has("start_line") && args.get("start_line").isNumber()) {
                start = Math.max(1, args.get("start_line").asInt(1));
            } else if (args.has("offset") && args.get("offset").isNumber()) {
                start = Math.max(1, args.get("offset").asInt(1));
            }
            if (args.has("endLine") && args.get("endLine").isNumber()) {
                end = Math.min(total, args.get("endLine").asInt(total));
            } else if (args.has("end_line") && args.get("end_line").isNumber()) {
                end = Math.min(total, args.get("end_line").asInt(total));
            } else if (args.has("limit") && args.get("limit").isNumber()) {
                int lim = args.get("limit").asInt(total);
                if (lim > 0) {
                    end = Math.min(total, start + lim - 1);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = start; i <= end && i <= total; i++) {
            sb.append(i).append(": ").append(lines.get(i - 1)).append("\n");
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("path", file.toAbsolutePath().normalize().toString());
        out.put("startLine", Integer.valueOf(start));
        out.put("endLine", Integer.valueOf(Math.max(start, end)));
        out.put("totalLines", Integer.valueOf(total));
        out.put("content", sb.toString());
        return CliJson.toJson(out);
    }

    private String pruneOutput(String toolName, AgentToolCall call, String output) {
        ToolResultPruner pruner = toolResultPruner;
        if (pruner == null || output == null) {
            return output;
        }
        return pruner.pruneIfNeeded(toolName, call == null ? null : call.getCallId(), output);
    }

    private String maybeRunBashInBackground(String toolName, AgentToolCall call) throws IOException {
        if (!"bash".equals(toolName) || call == null || backgroundJobManager == null) {
            return null;
        }
        ObjectNode args = CliJson.parseObjectOrNull(call.getArguments());
        if (args == null) {
            return null;
        }
        JsonNode bg = args.has("run_in_background") ? args.get("run_in_background") : args.get("background");
        if (bg == null || !bg.asBoolean(false)) {
            return null;
        }
        String command = CliJson.getString(args, "command");
        String cwd = CliJson.getString(args, "cwd");
        return CliJson.toJson(backgroundJobManager.startJob(command, cwd));
    }

    @Override
    protected ToolExecutorDecorator createToolExecutorDecorator(CodeCommandOptions options,
                                                                TerminalIO terminal,
                                                                TuiInteractionState interactionState) {
        final ApprovalMode fallbackMode = options == null ? ApprovalMode.SAFE : options.getApprovalMode();
        final WorkspaceProvisioningService.SshConfig sshTarget = resolveSshTarget(options);
        final AcpToolApprovalDecorator approvalDecorator = new AcpToolApprovalDecorator(
                new Supplier<ApprovalMode>() {
                    @Override
                    public ApprovalMode get() {
                        Supplier<ApprovalMode> sup = approvalModeSupplier;
                        ApprovalMode live = sup == null ? null : sup.get();
                        return live == null ? fallbackMode : live;
                    }
                },
                permissionGateway
        );
        return new ToolExecutorDecorator() {
            @Override
            public ToolExecutor decorate(final String toolName, final ToolExecutor delegate) {
                ToolExecutor effectiveDelegate = delegate;
                if (sshTarget != null && "bash".equals(toolName)) {
                    effectiveDelegate = new ToolExecutor() {
                        @Override
                        public String execute(AgentToolCall call) throws Exception {
                            ObjectNode args = call == null ? null : CliJson.parseObjectOrNull(call.getArguments());
                            String command = args == null ? null : CliJson.getString(args, "command");
                            String cwd = args == null ? null : CliJson.getString(args, "cwd");
                            return WorkspaceProvisioningService.executeRemoteBashCommand(sshTarget, command, cwd);
                        }
                    };
                } else if (sshTarget != null && "read_file".equals(toolName)) {
                    effectiveDelegate = new ToolExecutor() {
                        @Override
                        public String execute(AgentToolCall call) throws Exception {
                            ObjectNode args = call == null ? null : CliJson.parseObjectOrNull(call.getArguments());
                            String path = args == null ? null : CliJson.getString(args, "path");
                            Integer startLine = (args != null && args.has("startLine")) ? Integer.valueOf(args.get("startLine").asInt(0))
                                    : ((args != null && args.has("start_line")) ? Integer.valueOf(args.get("start_line").asInt(0)) : null);
                            Integer endLine = (args != null && args.has("endLine")) ? Integer.valueOf(args.get("endLine").asInt(0))
                                    : ((args != null && args.has("end_line")) ? Integer.valueOf(args.get("end_line").asInt(0)) : null);
                            return CliJson.toJson(WorkspaceProvisioningService.readRemoteFile(sshTarget, path, startLine, endLine));
                        }
                    };
                } else if (sshTarget != null && "write_file".equals(toolName)) {
                    effectiveDelegate = new ToolExecutor() {
                        @Override
                        public String execute(AgentToolCall call) throws Exception {
                            ObjectNode args = call == null ? null : CliJson.parseObjectOrNull(call.getArguments());
                            String path = args == null ? null : CliJson.getString(args, "path");
                            String content = args == null ? "" : CliJson.getString(args, "content");
                            return WorkspaceProvisioningService.writeRemoteFile(sshTarget, path, content);
                        }
                    };
                } else if (sshTarget != null && "apply_patch".equals(toolName)) {
                    effectiveDelegate = new ToolExecutor() {
                        @Override
                        public String execute(AgentToolCall call) throws Exception {
                            ObjectNode args = call == null ? null : CliJson.parseObjectOrNull(call.getArguments());
                            String patch = args == null ? null : CliJson.getString(args, "patch");
                            if (patch == null && args != null) {
                                patch = CliJson.getString(args, "input");
                            }
                            return WorkspaceProvisioningService.applyRemotePatch(sshTarget, patch);
                        }
                    };
                }
                final ToolExecutor approved = approvalDecorator.decorate(toolName, effectiveDelegate);
                if (approved == null) {
                    return null;
                }
                return new ToolExecutor() {
                    @Override
                    public String execute(AgentToolCall call) throws Exception {
                        if (isPlanModeActive() && PLAN_MODE_BLOCKED_TOOLS.contains(toolName)) {
                            String msg = "Blocked in Plan Mode: '" + toolName + "' mutates workspace or runs shell commands. "
                                    + "Finish read-only inspection and call `exit_plan_mode(plan=...)` to request approval before executing.";
                            if (lifecycleListener != null) {
                                lifecycleListener.onToolCompletedEarly(toolName, call, msg, true);
                            }
                            throw new IllegalStateException(msg);
                        }
                        try {
                            String intercepted = null;
                            if (sshTarget == null && "read_file".equals(toolName)) {
                                intercepted = maybeInterceptReadFileMedia(options, call);
                            }
                            String bgOut = intercepted != null ? null : maybeRunBashInBackground(toolName, call);
                            String raw = intercepted != null
                                    ? intercepted
                                    : (bgOut != null ? bgOut : approved.execute(call));
                            String output = maskAndPruneOutput(toolName, call, raw);
                            if (lifecycleListener != null) {
                                lifecycleListener.onToolCompletedEarly(toolName, call, output, false);
                            }
                            return output;
                        } catch (Exception ex) {
                            if (lifecycleListener != null) {
                                lifecycleListener.onToolCompletedEarly(toolName, call,
                                        ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(), true);
                            }
                            throw ex;
                        }
                    }
                };
            }

            @Override
            public ToolExecutor decorateAsync(final String toolName, final AsyncToolExecutor delegate) {
                if (sshTarget != null && ("bash".equals(toolName) || "read_file".equals(toolName)
                        || "write_file".equals(toolName) || "apply_patch".equals(toolName))) {
                    return decorate(toolName, delegate);
                }
                final ToolExecutor approved = approvalDecorator.decorateAsync(toolName, delegate);
                if (approved == null) {
                    return null;
                }
                if (!(approved instanceof AsyncToolExecutor)) {
                    return decorate(toolName, approved);
                }
                final AsyncToolExecutor asyncApproved = (AsyncToolExecutor) approved;
                return new AsyncToolExecutor() {
                    @Override
                    public AgentToolExecution start(final AgentToolCall call) throws Exception {
                        if (isPlanModeActive() && PLAN_MODE_BLOCKED_TOOLS.contains(toolName)) {
                            String msg = "Blocked in Plan Mode: '" + toolName + "' mutates workspace or runs shell commands. "
                                    + "Call `exit_plan_mode(plan=...)` to request user approval first.";
                            if (lifecycleListener != null) {
                                lifecycleListener.onToolCompletedEarly(toolName, call, msg, true);
                            }
                            throw new IllegalStateException(msg);
                        }
                        try {
                            if (sshTarget == null && "read_file".equals(toolName)) {
                                String intercepted = maybeInterceptReadFileMedia(options, call);
                                if (intercepted != null) {
                                    String masked = maskAndPruneOutput(toolName, call, intercepted);
                                    if (lifecycleListener != null) {
                                        lifecycleListener.onToolCompletedEarly(toolName, call, masked, false);
                                    }
                                    return AgentToolExecution.completed(AgentToolResult.builder()
                                            .callId(call == null ? null : call.getCallId())
                                            .name(toolName)
                                            .output(masked)
                                            .ok(Boolean.TRUE)
                                            .build());
                                }
                            }
                            String bgOut = maybeRunBashInBackground(toolName, call);
                            if (bgOut != null) {
                                if (lifecycleListener != null) {
                                    lifecycleListener.onToolCompletedEarly(toolName, call, bgOut, false);
                                }
                                return AgentToolExecution.completed(AgentToolResult.builder()
                                        .callId(call == null ? null : call.getCallId())
                                        .name(toolName)
                                        .output(bgOut)
                                        .ok(Boolean.TRUE)
                                        .build());
                            }
                            AgentToolExecution execution = asyncApproved.start(call);
                            if (execution == null) {
                                if (lifecycleListener != null) {
                                    lifecycleListener.onToolCompletedEarly(toolName, call, "", false);
                                }
                                return null;
                            }
                            if (!execution.isPending()) {
                                AgentToolResult initial = execution.getInitialResult();
                                boolean failed = initial != null && Boolean.FALSE.equals(initial.getOk());
                                String out = maskAndPruneOutput(toolName, call, initial == null ? "" : initial.getOutput());
                                if (lifecycleListener != null) {
                                    lifecycleListener.onToolCompletedEarly(toolName, call, out, failed);
                                }
                            } else if (execution.getCompletion() != null) {
                                execution.getCompletion().whenComplete((result, error) -> {
                                    if (lifecycleListener == null) {
                                        return;
                                    }
                                    if (error != null) {
                                        String msg = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
                                        lifecycleListener.onToolCompletedEarly(toolName, call, msg, true);
                                    } else {
                                        boolean failed = result != null && Boolean.FALSE.equals(result.getOk());
                                        String out = maskAndPruneOutput(toolName, call, result == null ? "" : result.getOutput());
                                        lifecycleListener.onToolCompletedEarly(toolName, call, out, failed);
                                    }
                                });
                            }
                            return execution;
                        } catch (Exception ex) {
                            if (lifecycleListener != null) {
                                lifecycleListener.onToolCompletedEarly(toolName, call,
                                        ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(), true);
                            }
                            throw ex;
                        }
                    }
                };
            }
        };
    }

    static Object buildProtocolReasoningPayload(CliProtocol protocol, String effort) {
        if (effort == null || effort.trim().isEmpty()) {
            return null;
        }
        String normalized = effort.trim().toLowerCase(Locale.ROOT);
        if ("off".equals(normalized) || "none".equals(normalized)) {
            return null;
        }
        if (protocol == CliProtocol.RESPONSES) {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("effort", normalized);
            return map;
        }
        if (protocol == CliProtocol.MESSAGES) {
            int budgetTokens;
            if ("low".equals(normalized) || "minimal".equals(normalized)) {
                budgetTokens = 4096;
            } else if ("medium".equals(normalized)) {
                budgetTokens = 10000;
            } else if ("high".equals(normalized)) {
                budgetTokens = 16000;
            } else {
                budgetTokens = 32000;
            }
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("type", "enabled");
            map.put("budget_tokens", Integer.valueOf(budgetTokens));
            return map;
        }
        if (protocol == CliProtocol.GEMINI) {
            int budgetTokens;
            if ("low".equals(normalized) || "minimal".equals(normalized)) {
                budgetTokens = 2048;
            } else if ("medium".equals(normalized)) {
                budgetTokens = 8192;
            } else if ("high".equals(normalized)) {
                budgetTokens = 16384;
            } else {
                budgetTokens = 24576;
            }
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("includeThoughts", Boolean.TRUE);
            map.put("thinkingBudget", Integer.valueOf(budgetTokens));
            return map;
        }
        // OpenAI Chat Completions & compatible gateways take string reasoning_effort directly
        return normalized;
    }

    private static final Pattern RETRY_AFTER_SECONDS_PATTERN = Pattern.compile(
            "(?:retry[-_\\s]*after|try again in|retry in)\\s*[:=]?\\s*(\\d+(?:\\.\\d+)?)\\s*(ms|s|sec|seconds)?",
            Pattern.CASE_INSENSITIVE
    );

    static long extractRetryAfterMs(Throwable error) {
        Throwable cursor = error;
        int depth = 0;
        while (cursor != null && depth < 6) {
            String msg = cursor.getMessage();
            if (msg != null && !msg.isEmpty()) {
                Matcher m = RETRY_AFTER_SECONDS_PATTERN.matcher(msg);
                if (m.find()) {
                    try {
                        double val = Double.parseDouble(m.group(1));
                        String unit = m.group(2);
                        if (unit != null && "ms".equalsIgnoreCase(unit)) {
                            return Math.max(0L, Math.round(val));
                        }
                        return Math.max(0L, Math.round(val * 1000.0d));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            cursor = cursor.getCause();
            depth++;
        }
        return -1L;
    }

    static boolean isRetryableModelFailure(Throwable error) {
        Throwable cursor = error;
        int depth = 0;
        boolean sawRetryable = false;
        while (cursor != null && depth < 8) {
            if (cursor instanceof InterruptedException) {
                return false;
            }
            String msg = cursor.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                // Hard non-retryable client / auth / context errors
                if (lower.contains("invalid_api_key")
                        || lower.contains("invalid api key")
                        || lower.contains("unauthorized")
                        || lower.contains("authentication")
                        || lower.contains("forbidden")
                        || lower.contains("context_length_exceeded")
                        || lower.contains("maximum context length")
                        || lower.contains("insufficient_quota")
                        || lower.contains("billing")
                        || lower.contains("http 400")
                        || lower.contains("http 401")
                        || lower.contains("http 403")
                        || lower.contains("http 404")
                        || lower.contains("http 422")
                        || lower.contains("status 400")
                        || lower.contains("status 401")
                        || lower.contains("status 403")
                        || lower.contains("status 404")
                        || lower.contains("status=400")
                        || lower.contains("status=401")
                        || lower.contains("status=403")
                        || lower.contains("status=404")) {
                    return false;
                }
                if (lower.contains("408")
                        || lower.contains("429")
                        || lower.contains("500")
                        || lower.contains("502")
                        || lower.contains("503")
                        || lower.contains("504")
                        || lower.contains("520")
                        || lower.contains("522")
                        || lower.contains("524")
                        || lower.contains("529")
                        || lower.contains("rate limit")
                        || lower.contains("too many requests")
                        || lower.contains("overloaded")
                        || lower.contains("server_error")
                        || lower.contains("internal server error")
                        || lower.contains("service unavailable")
                        || lower.contains("bad gateway")
                        || lower.contains("gateway timeout")
                        || lower.contains("temporarily unavailable")
                        || lower.contains("connection reset")
                        || lower.contains("broken pipe")
                        || lower.contains("unexpected end of stream")
                        || lower.contains("stream closed")
                        || lower.contains("premature eof")
                        || lower.contains("read timed out")
                        || lower.contains("connect timed out")
                        || lower.contains("socket closed")
                        || lower.contains("connection refused")
                        || lower.contains("try again")) {
                    sawRetryable = true;
                }
            }
            if (cursor instanceof SocketTimeoutException
                    || cursor instanceof ConnectException
                    || cursor instanceof EOFException
                    || cursor instanceof UnknownHostException
                    || cursor instanceof SocketException) {
                sawRetryable = true;
            } else if (cursor instanceof SSLException) {
                String lower = msg == null ? "" : msg.toLowerCase(Locale.ROOT);
                if (!lower.contains("certificate") && !lower.contains("pkix")) {
                    sawRetryable = true;
                }
            } else if (cursor instanceof IOException) {
                String cls = cursor.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                if (cls.contains("timeout") || cls.contains("eof") || cls.contains("connect")
                        || cls.contains("streamreset") || cls.contains("protocol")) {
                    sawRetryable = true;
                }
            }
            cursor = cursor.getCause();
            depth++;
        }
        return sawRetryable;
    }

    static long computeRetryDelayMs(RetryPolicy policy, int retryAttempt, Throwable cause) {
        if (policy == null || policy.initialDelayMs <= 0L) {
            return 0L;
        }
        long retryAfter = extractRetryAfterMs(cause);
        if (retryAfter > 0L) {
            return Math.min(retryAfter, policy.maxDelayMs);
        }
        int exponent = Math.min(Math.max(0, retryAttempt - 1), 10);
        long exp = Math.min(policy.maxDelayMs, policy.initialDelayMs * (1L << exponent));
        // +/- 25% jitter (aligned with dsh-llm-retry)
        double jitter = 0.75d + 0.50d * ThreadLocalRandom.current().nextDouble();
        return Math.min(policy.maxDelayMs, Math.max(100L, Math.round(exp * jitter)));
    }

    static final class ResilientReasoningModelClient implements AgentModelClient {

        private static final Set<String> MINIMAL_ALLOWED_TOOLS = Collections.unmodifiableSet(new HashSet<String>(
                Arrays.asList("bash", TuiHostTools.TOOL_READ_IMAGE)
        ));
        private static final Set<String> PTC_EXPOSED_TOOLS = Collections.unmodifiableSet(new HashSet<String>(
                Arrays.asList(
                        TuiHostTools.TOOL_RUN_CODE,
                        TuiHostTools.TOOL_SKILL,
                        TuiHostTools.TOOL_ASK_USER,
                        TuiHostTools.TOOL_TODO_WRITE,
                        TuiHostTools.TOOL_EXIT_PLAN_MODE,
                        TuiHostTools.TOOL_PRESENT
                )
        ));

        private static final Set<String> TEAM_BOARD_TOOLS = Collections.unmodifiableSet(new HashSet<String>(
                Arrays.asList(
                        TuiHostTools.TOOL_TEAM_TASK_CREATE,
                        TuiHostTools.TOOL_TEAM_TASK_LIST,
                        TuiHostTools.TOOL_TEAM_TASK_GET,
                        TuiHostTools.TOOL_TEAM_TASK_UPDATE
                )
        ));

        static final String TEAM_POLICY_GUIDANCE =
                "<team_collaboration>\n"
                        + "Agent Teams Shared Task Board is active in this session.\n"
                        + "The Team Lead and all teammates share the same working directory and filesystem. Edits are immediately visible to every member. "
                        + "Split write work into disjoint scopes, record expected `write_scopes` on shared tasks, and use `blocked_by` task dependencies when work must be ordered. "
                        + "Write-scope overlap warnings are advisory, not a lock.\n"
                        + "Use names returned by `subagent`, `subagent_fork`, or `list_agents` as `owner` when assigning or filtering shared tasks. "
                        + "Shared-task workflow: `team_task_list` -> `team_task_get` -> `team_task_update(action=\"claim\", expected_revision=...)` -> execute -> `complete`. "
                        + "Task changes never wake idle agents or end `wait_agent` calls; use `send_message` when another teammate needs to act.\n"
                        + "</team_collaboration>";

        private final AgentModelClient delegate;
        private final CliProtocol protocol;
        private final Supplier<String> effortSupplier;
        private final Supplier<String> modeSupplier;
        private final Supplier<Boolean> planModeSupplier;
        private final Supplier<String> webSearchModeSupplier;
        private final Supplier<List<Map<String, Object>>> turnImagePartsSupplier;
        private final Supplier<RetryPolicy> retryPolicySupplier;
        private final Supplier<Boolean> teamCollaborationSupplier;
        private final int maxAttempts;
        private final String sshGuidance;
        private final long baseBackoffMs;

        ResilientReasoningModelClient(AgentModelClient delegate,
                                      CliProtocol protocol,
                                      Supplier<String> effortSupplier,
                                      int maxAttempts,
                                      long baseBackoffMs) {
            this(delegate, protocol, effortSupplier, null, null, null, null, null, null, null, maxAttempts, baseBackoffMs);
        }

        ResilientReasoningModelClient(AgentModelClient delegate,
                                      CliProtocol protocol,
                                      Supplier<String> effortSupplier,
                                      Supplier<String> modeSupplier,
                                      Supplier<Boolean> planModeSupplier,
                                      Supplier<String> webSearchModeSupplier,
                                      Supplier<List<Map<String, Object>>> turnImagePartsSupplier,
                                      Supplier<RetryPolicy> retryPolicySupplier,
                                      int maxAttempts,
                                      long baseBackoffMs) {
            this(delegate, protocol, effortSupplier, modeSupplier, planModeSupplier, webSearchModeSupplier,
                    turnImagePartsSupplier, retryPolicySupplier, null, null, maxAttempts, baseBackoffMs);
        }

        ResilientReasoningModelClient(AgentModelClient delegate,
                                      CliProtocol protocol,
                                      Supplier<String> effortSupplier,
                                      Supplier<String> modeSupplier,
                                      Supplier<Boolean> planModeSupplier,
                                      Supplier<String> webSearchModeSupplier,
                                      Supplier<List<Map<String, Object>>> turnImagePartsSupplier,
                                      Supplier<RetryPolicy> retryPolicySupplier,
                                      Supplier<Boolean> teamCollaborationSupplier,
                                      int maxAttempts,
                                      long baseBackoffMs) {
            this(delegate, protocol, effortSupplier, modeSupplier, planModeSupplier, webSearchModeSupplier,
                    turnImagePartsSupplier, retryPolicySupplier, teamCollaborationSupplier, null, maxAttempts, baseBackoffMs);
        }

        ResilientReasoningModelClient(AgentModelClient delegate,
                                      CliProtocol protocol,
                                      Supplier<String> effortSupplier,
                                      Supplier<String> modeSupplier,
                                      Supplier<Boolean> planModeSupplier,
                                      Supplier<String> webSearchModeSupplier,
                                      Supplier<List<Map<String, Object>>> turnImagePartsSupplier,
                                      Supplier<RetryPolicy> retryPolicySupplier,
                                      Supplier<Boolean> teamCollaborationSupplier,
                                      String sshGuidance,
                                      int maxAttempts,
                                      long baseBackoffMs) {
            this.delegate = delegate;
            this.protocol = protocol;
            this.effortSupplier = effortSupplier;
            this.modeSupplier = modeSupplier;
            this.planModeSupplier = planModeSupplier;
            this.webSearchModeSupplier = webSearchModeSupplier;
            this.turnImagePartsSupplier = turnImagePartsSupplier;
            this.retryPolicySupplier = retryPolicySupplier;
            this.teamCollaborationSupplier = teamCollaborationSupplier;
            this.sshGuidance = sshGuidance;
            this.maxAttempts = Math.max(1, maxAttempts);
            this.baseBackoffMs = Math.max(0L, baseBackoffMs);
        }

        private volatile Supplier<String> mcpToolModeSupplier;
        private volatile PromptBudgetListener promptBudgetListener;
        private volatile Supplier<String> harnessContextSupplier;
        private volatile Supplier<String> a2uiPromptSupplier;
        private volatile Supplier<String> outputStyleSupplier;
        private volatile Supplier<Boolean> knowledgeToolsActiveSupplier;

        void setMcpToolModeSupplier(Supplier<String> mcpToolModeSupplier) { this.mcpToolModeSupplier = mcpToolModeSupplier; }
        void setPromptBudgetListener(PromptBudgetListener promptBudgetListener) { this.promptBudgetListener = promptBudgetListener; }
        void setHarnessContextSupplier(Supplier<String> harnessContextSupplier) { this.harnessContextSupplier = harnessContextSupplier; }
        void setA2uiPromptSupplier(Supplier<String> a2uiPromptSupplier) { this.a2uiPromptSupplier = a2uiPromptSupplier; }
        void setOutputStyleSupplier(Supplier<String> outputStyleSupplier) { this.outputStyleSupplier = outputStyleSupplier; }
        void setKnowledgeToolsActiveSupplier(Supplier<Boolean> s) { this.knowledgeToolsActiveSupplier = s; }

        private RetryPolicy resolveRetryPolicy() {
            Supplier<RetryPolicy> sup = retryPolicySupplier;
            if (sup != null) {
                RetryPolicy dynamic = sup.get();
                if (dynamic != null) {
                    return dynamic;
                }
            }
            return new RetryPolicy(maxAttempts > 1, Math.max(0, maxAttempts - 1), baseBackoffMs,
                    Math.max(baseBackoffMs, 15000L), true);
        }

        @Override
        public AgentModelResult create(AgentPrompt prompt) throws Exception {
            AgentPrompt enriched = enrichPrompt(prompt);
            for (int attempt = 1; ; attempt++) {
                try {
                    return delegate.create(enriched);
                } catch (Exception ex) {
                    RetryPolicy policy = resolveRetryPolicy();
                    if (!policy.enabled || attempt > policy.maxRetries || Thread.currentThread().isInterrupted()
                            || !isRetryableModelFailure(ex)) {
                        throw ex;
                    }
                    io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance().refreshNetworkEnvironment();
                    sleepInterruptibly(computeRetryDelayMs(policy, attempt, ex));
                }
            }
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, final AgentModelStreamListener listener) throws Exception {
            AgentPrompt enriched = enrichPrompt(prompt);
            for (int attempt = 1; ; attempt++) {
                final int currentAttempt = attempt;
                final AtomicBoolean emittedAnyOutput = new AtomicBoolean(false);
                final AtomicBoolean emittedToolCall = new AtomicBoolean(false);
                AgentModelStreamListener trackingListener = listener == null ? null : new AgentModelStreamListener() {
                    @Override
                    public void onDeltaText(String delta) {
                        if (delta != null && !delta.isEmpty()) {
                            emittedAnyOutput.set(true);
                        }
                        listener.onDeltaText(delta);
                    }

                    @Override
                    public void onReasoningDelta(String delta) {
                        if (delta != null && !delta.isEmpty()) {
                            emittedAnyOutput.set(true);
                        }
                        listener.onReasoningDelta(delta);
                    }

                    @Override
                    public void onToolCall(AgentToolCall call) {
                        emittedAnyOutput.set(true);
                        emittedToolCall.set(true);
                        listener.onToolCall(call);
                    }

                    @Override
                    public void onEvent(Object event) {
                        listener.onEvent(event);
                    }

                    @Override
                    public void onRetry(String message, int retryAttempt, int maxRetries, Throwable cause) {
                        listener.onRetry(message, retryAttempt, maxRetries, cause);
                    }

                    @Override
                    public void onComplete(AgentModelResult result) {
                        listener.onComplete(result);
                    }

                    @Override
                    public void onError(Throwable t) {
                        RetryPolicy policy = resolveRetryPolicy();
                        boolean canRetryMid = !emittedToolCall.get() && (!emittedAnyOutput.get() || policy.retryMidStream);
                        if (policy.enabled && currentAttempt <= policy.maxRetries && canRetryMid
                                && !Thread.currentThread().isInterrupted() && isRetryableModelFailure(t)) {
                            return;
                        }
                        listener.onError(t);
                    }
                };
                try {
                    return delegate.createStream(enriched, trackingListener);
                } catch (Exception ex) {
                    RetryPolicy policy = resolveRetryPolicy();
                    boolean resetPartial = emittedAnyOutput.get();
                    boolean canRetryStream = !emittedToolCall.get() && (!resetPartial || policy.retryMidStream);
                    if (!policy.enabled || attempt > policy.maxRetries || !canRetryStream
                            || Thread.currentThread().isInterrupted() || !isRetryableModelFailure(ex)) {
                        throw ex;
                    }
                    io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance().refreshNetworkEnvironment();
                    long delayMs = computeRetryDelayMs(policy, attempt, ex);
                    if (listener != null) { listener.onRetry(formatRetryMessage(delayMs, resetPartial, ex), attempt, policy.maxRetries, ex); }
                    sleepInterruptibly(delayMs);
                }
            }
        }

        private static String formatRetryMessage(long delayMs, boolean resetPartial, Throwable ex) {
            String reason = ex == null || ex.getMessage() == null ? "transient error" : ex.getMessage().trim();
            if (reason.length() > 160) {
                reason = reason.substring(0, 160) + "...";
            }
            return "[delayMs=" + delayMs + "][resetPartial=" + resetPartial + "] "
                    + (resetPartial ? "Stream interrupted; reconnecting: " : "Retrying transient model error: ")
                    + reason;
        }

        private void sleepInterruptibly(long delayMs) throws InterruptedException {
            if (delayMs <= 0L) {
                return;
            }
            Thread.sleep(delayMs);
        }

        private static boolean isCompactionSummarizationPrompt(AgentPrompt prompt) {
            if (prompt == null) {
                return false;
            }
            String sys = prompt.getSystemPrompt();
            if (sys != null && sys.contains("context checkpoint summaries")) {
                return true;
            }
            List<Object> items = prompt.getItems();
            if (items != null && !items.isEmpty()) {
                Object last = items.get(items.size() - 1);
                if (last != null && String.valueOf(last).contains(CodingSessionCompactor.FORKED_COMPACT_MARKER)) {
                    return true;
                }
            }
            return false;
        }

        private AgentPrompt enrichPrompt(AgentPrompt prompt) {
            if (prompt == null) {
                return null;
            }
            if (isCompactionSummarizationPrompt(prompt)) {
                return prompt;
            }
            AgentPrompt.AgentPromptBuilder builder = prompt.toBuilder();
            boolean modified = false;

            // 1. Forward active reasoning effort across Chat / Responses / Messages / Gemini
            if (prompt.getReasoning() == null && effortSupplier != null) {
                Object reasoning = buildProtocolReasoningPayload(protocol, effortSupplier.get());
                if (reasoning != null) {
                    builder.reasoning(reasoning);
                    modified = true;
                }
            }

            // 2. Mode-aware tool filtering + native-first web search + KV-stable Plan overlay
            String mode = modeSupplier == null ? "standard" : modeSupplier.get();
            boolean planActive = planModeSupplier != null && Boolean.TRUE.equals(planModeSupplier.get());
            if ("plan".equalsIgnoreCase(mode)) {
                mode = "standard";
                planActive = true;
            } else if ("build".equalsIgnoreCase(mode)) {
                mode = "standard";
            }
            String normalizedMode = mode == null ? "standard" : mode.trim().toLowerCase(Locale.ROOT);
            String searchMode = webSearchModeSupplier == null ? "auto" : webSearchModeSupplier.get();
            boolean teamCollabEnabled = teamCollaborationSupplier != null && Boolean.TRUE.equals(teamCollaborationSupplier.get());

            List<Object> filteredTools = filterToolsForMode(prompt.getTools(), normalizedMode, protocol, searchMode);
            String mcpMode = mcpToolModeSupplier == null ? "gateway" : mcpToolModeSupplier.get();
            boolean hideGatewayMetaTools = "eager".equalsIgnoreCase(mcpMode);
            boolean kbToolsActive = knowledgeToolsActiveSupplier != null && Boolean.TRUE.equals(knowledgeToolsActiveSupplier.get());
            if (filteredTools != null && !filteredTools.isEmpty()) {
                List<Object> adjusted = new ArrayList<Object>(filteredTools.size());
                for (Object item : filteredTools) {
                    String name = extractToolName(item);
                    if (!teamCollabEnabled && name != null && TEAM_BOARD_TOOLS.contains(name)) {
                        continue;
                    }
                    if (!kbToolsActive && name != null && io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeSessionBinder.KNOWLEDGE_TOOL_NAMES.contains(name)) {
                        continue;
                    }
                    if (hideGatewayMetaTools && (TuiHostTools.TOOL_MCP_LIST_TOOLS.equals(name)
                            || TuiHostTools.TOOL_MCP_CALL.equals(name))) {
                        continue;
                    }
                    adjusted.add(item);
                }
                filteredTools = sortToolsDeterministically(adjusted);
            }
            if (filteredTools != null && !filteredTools.equals(prompt.getTools())) {
                builder.tools(filteredTools);
                modified = true;
            }
            // Keep static System Prompt 100% KV-prefix-immutable:
            // Plan Mode overlay, Dual-Scope MEMORY.md, and dynamic Harness warmup are injected
            // as append-only <context> deltas in TrajectoryLedger instead of mutating instructions mid-session!
            String presetGuidance = buildModeSystemPromptAddon(normalizedMode, false);
            if (teamCollabEnabled) {
                presetGuidance = appendGuidance(presetGuidance, TEAM_POLICY_GUIDANCE);
            }
            presetGuidance = appendGuidance(presetGuidance, sshGuidance);
            presetGuidance = appendGuidance(presetGuidance, buildOutputStyleAddon(outputStyleSupplier == null ? null : outputStyleSupplier.get()));
            presetGuidance = appendGuidance(presetGuidance, a2uiPromptSupplier == null ? null : a2uiPromptSupplier.get());
            String finalInstructions = prompt.getInstructions();
            if (presetGuidance != null) {
                finalInstructions = appendGuidance(finalInstructions, presetGuidance);
                builder.instructions(finalInstructions);
                modified = true;
            }

            // 2.5 Explicit Anthropic/DeepSeek Messages 3-breakpoint prompt cache_control
            if (protocol == CliProtocol.MESSAGES) {
                Map<String, Object> existingExtra = prompt.getExtraBody();
                if (existingExtra == null || !existingExtra.containsKey("cache_control")) {
                    Map<String, Object> nextExtra = existingExtra == null
                            ? new LinkedHashMap<String, Object>()
                            : new LinkedHashMap<String, Object>(existingExtra);
                    nextExtra.put("cache_control", Collections.<String, Object>singletonMap("type", "ephemeral"));
                    builder.extraBody(nextExtra);
                    modified = true;
                }
            }

            // 2.6 Measure exact systemPromptTokens (Layer 1 systemPrompt + Layer 2 instructions) & toolDefTokens
            PromptBudgetListener budgetListener = this.promptBudgetListener;
            if (budgetListener != null) {
                int sysTok = estimateTokens(appendGuidance(prompt.getSystemPrompt(), finalInstructions));
                int toolTok = (filteredTools == null || filteredTools.isEmpty())
                        ? 0
                        : estimateTokens(CliJson.toJson(filteredTools));
                budgetListener.onPromptBudgetMeasured(sysTok, toolTok);
            }

            // 3. Multimodal vision pass-through: attach current turn's `input_image` blocks to latest user message
            if (turnImagePartsSupplier != null && prompt.getItems() != null && !prompt.getItems().isEmpty()) {
                List<Map<String, Object>> imageParts = turnImagePartsSupplier.get();
                if (imageParts != null && !imageParts.isEmpty()) {
                    List<Object> patchedItems = attachImagesToLatestUserMessage(prompt.getItems(), imageParts);
                    if (patchedItems != null) {
                        builder.items(patchedItems);
                        modified = true;
                    }
                }
            }

            return modified ? builder.build() : prompt;
        }

        static int estimateTokens(String text) {
            if (text == null || text.isEmpty()) {
                return 0;
            }
            int cjk = 0;
            int other = 0;
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch >= 0x4E00 && ch <= 0x9FFF) {
                    cjk++;
                } else {
                    other++;
                }
            }
            return Math.max(1, (int) Math.round(cjk / 1.5 + other / 3.8));
        }

        static List<Object> sortToolsDeterministically(List<Object> tools) {
            if (tools == null || tools.size() <= 1) {
                return tools;
            }
            List<Object> sorted = new ArrayList<Object>(tools);
            Collections.sort(sorted, new java.util.Comparator<Object>() {
                @Override
                public int compare(Object a, Object b) {
                    String na = extractToolName(a);
                    String nb = extractToolName(b);
                    if (na == null) {
                        na = "";
                    }
                    if (nb == null) {
                        nb = "";
                    }
                    return na.compareTo(nb);
                }
            });
            return sorted;
        }

        static List<Object> filterToolsForMode(List<Object> rawTools, String mode) {
            return filterToolsForMode(rawTools, mode, CliProtocol.CHAT, "client");
        }

        static List<Object> filterToolsForMode(List<Object> rawTools,
                                               String mode,
                                               CliProtocol protocol,
                                               String webSearchMode) {
            if (rawTools == null || rawTools.isEmpty()) {
                return rawTools;
            }
            String normalizedMode = ("build".equals(mode) || "plan".equals(mode)) ? "standard" : mode;
            if ("minimal".equals(normalizedMode)) {
                List<Object> minimal = new ArrayList<Object>();
                // Strictly bash + read_image (DeepSeek Harness Minimal 2-tool discipline)
                for (Object item : rawTools) {
                    String name = extractToolName(item);
                    if (name != null && MINIMAL_ALLOWED_TOOLS.contains(name)) {
                        minimal.add(item);
                    }
                }
                if (minimal.isEmpty()) {
                    for (Object item : rawTools) {
                        String name = extractToolName(item);
                        if ("bash".equals(name) || "apply_patch".equals(name)) {
                            minimal.add(item);
                        }
                    }
                }
                return minimal.isEmpty() ? rawTools : minimal;
            }
            if ("ptc".equals(normalizedMode)) {
                List<Object> ptc = new ArrayList<Object>();
                for (Object item : rawTools) {
                    String name = extractToolName(item);
                    if (name != null && PTC_EXPOSED_TOOLS.contains(name)) {
                        ptc.add(item);
                    }
                }
                return ptc.isEmpty() ? rawTools : ptc;
            }

            // Determine native vs client web_search handling (prefer native provider search when supported)
            String wsMode = webSearchMode == null ? "auto" : webSearchMode.trim().toLowerCase(Locale.ROOT);
            boolean useNativeWebSearch = ("auto".equals(wsMode) || "native".equals(wsMode))
                    && (protocol == CliProtocol.RESPONSES || protocol == CliProtocol.MESSAGES || protocol == CliProtocol.GEMINI);
            boolean hideClientWebSearch = "off".equals(wsMode) || useNativeWebSearch;

            if ("harness".equals(normalizedMode)) {
                // HARNESS is a strict superset of STANDARD + HA CEO governance tools
                List<Object> harness = new ArrayList<Object>(rawTools.size());
                boolean changed = false;
                for (Object item : rawTools) {
                    String name = extractToolName(item);
                    if (TuiHostTools.TOOL_PLUGIN_CREATE.equals(name)
                            || (hideClientWebSearch && TuiHostTools.TOOL_WEB_SEARCH.equals(name))) {
                        changed = true;
                        continue;
                    }
                    harness.add(item);
                }
                if (useNativeWebSearch) {
                    addNativeWebSearchTool(harness, protocol);
                    changed = true;
                }
                return changed ? harness : rawTools;
            }

            // STANDARD and CREATOR: full daily toolset (including job_*, web_*, read_image, present,
            // worktree, exit_plan_mode, goal_manage, subagent/fork/wait, runtime_inspect, plugin_manager).
            // Hide run_code (PTC-only), harness_* CQRS governance tools, and plugin_create_and_load outside creator.
            List<Object> filtered = new ArrayList<Object>(rawTools.size());
            boolean changed = false;
            for (Object item : rawTools) {
                String name = extractToolName(item);
                if (TuiHostTools.TOOL_RUN_CODE.equals(name)
                        || HarnessToolNames.isManagementTool(name)
                        || HarnessRuntimeOrchestrator.isOrchestratorTool(name)
                        || (hideClientWebSearch && TuiHostTools.TOOL_WEB_SEARCH.equals(name))) {
                    changed = true;
                    continue;
                }
                if (TuiHostTools.TOOL_PLUGIN_CREATE.equals(name) && !"creator".equals(normalizedMode)) {
                    changed = true;
                    continue;
                }
                filtered.add(item);
            }
            if (useNativeWebSearch) {
                addNativeWebSearchTool(filtered, protocol);
                changed = true;
            }
            return changed ? filtered : rawTools;
        }

        private static void addNativeWebSearchTool(List<Object> tools, CliProtocol protocol) {
            if (protocol == CliProtocol.RESPONSES) {
                Map<String, Object> nativeSearch = new LinkedHashMap<String, Object>();
                nativeSearch.put("type", "web_search_preview");
                tools.add(nativeSearch);
            } else if (protocol == CliProtocol.MESSAGES) {
                Map<String, Object> nativeSearch = new LinkedHashMap<String, Object>();
                nativeSearch.put("type", "web_search_20250305");
                nativeSearch.put("name", "web_search");
                tools.add(nativeSearch);
            } else if (protocol == CliProtocol.GEMINI) {
                Map<String, Object> nativeSearch = new LinkedHashMap<String, Object>();
                nativeSearch.put("type", "google_search");
                tools.add(nativeSearch);
            }
        }

        private static String appendGuidance(String base, String addon) {
            if (addon == null || addon.trim().isEmpty()) return base;
            return (base == null || base.trim().isEmpty()) ? addon : (base + "\n\n" + addon);
        }

        static String normalizeOutputStyle(String outputStyle) {
            if (outputStyle == null) return "auto";
            String normalized = outputStyle.trim().toLowerCase(Locale.ROOT);
            return ("concise".equals(normalized) || "explanatory".equals(normalized)) ? normalized : "auto";
        }

        static String buildOutputStyleAddon(String outputStyle) {
            String normalized = normalizeOutputStyle(outputStyle);
            if ("concise".equals(normalized)) {
                return "<output_style name=\"concise\">\n"
                        + "Prefer minimal prose: lead with the outcome, changed paths, and verification results; skip background narrative unless requested.\n"
                        + "</output_style>";
            }
            if ("explanatory".equals(normalized)) {
                return "<output_style name=\"explanatory\">\n"
                        + "Alongside completing the task, briefly explain key design trade-offs, invariants, and why the chosen approach fits the codebase; keep explanatory prose in the reply rather than cluttering code comments.\n"
                        + "</output_style>";
            }
            return null;
        }

        static String buildModeSystemPromptAddon(String mode) {
            return buildModeSystemPromptAddon(mode, "plan".equalsIgnoreCase(mode));
        }

        static String buildModeSystemPromptAddon(String mode, boolean planModeActive) {
            StringBuilder sb = new StringBuilder();
            String normalized = ("build".equals(mode) || "plan".equals(mode)) ? "standard" : mode;
            if ("harness".equals(normalized)) {
                sb.append("<preset name=\"HARNESS\">\n")
                        .append("HARNESS CEO — Built on STANDARD + Durable HA Governance Control Plane.\n")
                        .append(HarnessPrompts.instructions()).append("\n")
                        .append(HarnessPrompts.fidelity()).append("\n")
                        .append("You inherit 100% of STANDARD daily tools (FS, shell/background jobs, web, read_image, present, worktree, `goal_manage`, `subagent`/`subagent_fork`) PLUS Harness governance & dispatch:\n")
                        .append("1. Use universal `goal_manage` to anchor long-running objectives and `subagent`/`subagent_fork` for lightweight isolated exploration.\n")
                        .append("2. For durable governed execution, use:\n")
                        .append("   - `harness_team_run`: multi-role Squad collaboration with Leader turn budget & synthesis.\n")
                        .append("   - `harness_dispatch_worker`: Task-bound CodingAgent Worker (default 40 steps + auto-compact) on `ai4j-sdk`, `acp`, or `a2a`. Supports `worktree: true` (isolated `.worktrees/task-<id>`), `async: true` (parallel background fan-out), and `verifyCommand` (hard shell verification gate + automatic git diff Evidence).\n")
                        .append("   - `harness_worker_wait`: await one or more async workers (`activityIds`, `mode=all|any`) and gather outputs, worktree branches, git diff stats, and verification exit codes.\n")
                        .append("   - `harness_worktree_merge`: inspect diff (`dryRun: true`), auto-commit isolated worktree edits, merge back into main branch (safe `--abort` on conflict), remove temporary worktree/branch, and record durable `git-merge` Evidence.\n")
                        .append("   - `harness_dispatch_reviewer`: independent read-only closeout reviewer evaluating real git diff and machine verification command evidence (non-zero verify exit deterministically enforces `CHANGES_REQUESTED`).\n")
                        .append("3. When the workspace uses an external `ha` CLI ledger (`harness/` directory + local `ha` command), follow `ha capabilities --json` as the CLI authority; otherwise manage tasks, facts, decisions, evidence, and submissions via `harness_*` tools.\n")
                        .append("4. Closeout gates follow the active profile (`standard` default; `strict` requires Human/Owner `ContentPinnedConsent`).\n")
                        .append("</preset>");
            } else if ("minimal".equals(normalized)) {
                sb.append("<preset name=\"MINIMAL\">\n")
                        .append("Only atomic bash and read_image tools are enabled. Solve the task directly and concisely without boilerplate.\n")
                        .append("</preset>");
            } else if ("ptc".equals(normalized)) {
                sb.append("<preset name=\"PTC\">\n")
                        .append("Programmatic Tool Calling: prefer calling `run_code` (Python or JavaScript) to orchestrate workspace, background job, web, subagent, plugin, and MCP tools in ONE turn.\n")
                        .append("Inside `run_code`, `tools` is pre-imported: `tools.list_tools()`, `tools.call(name, args_dict)`, `tools.call_many([(name, args), ...])`.\n")
                        .append("Filter and aggregate large outputs inside your script, and `print()` only the concise synthesized result.\n")
                        .append("</preset>");
            } else if ("creator".equals(normalized)) {
                sb.append("<preset name=\"CREATOR\">\n")
                        .append("Cordis Self-Extending Meta-Agent on STANDARD: you have all STANDARD tools plus `runtime_inspect`, `plugin_manager`, and `plugin_create_and_load`.\n")
                        .append("You can author, live-compile (Java 8 `Ai4jExtension`), and hot-load global plugins into `~/.ai4j/plugins/<id>/` with Java tools, TUI TSX slots, Desktop GUI ESM slot bundles (`guiSlotCode`), Skills, and slash commands.\n")
                        .append("</preset>");
            } else {
                sb.append("<preset name=\"STANDARD\">\n")
                        .append("Full daily engineering & research toolkit is active: FS/Shell, async background jobs (`job_start`/`job_list`/`job_output`/`job_kill` or `bash(run_in_background=true)`), ")
                        .append("web tools (`web_fetch`/`web_search`), multimodal `read_image`, deliverable cards (`present`), git worktrees (`enter_worktree`/`exit_worktree`), ")
                        .append("active `goal_manage`, and lightweight `subagent`/`subagent_fork`/`list_agents`/`send_message`/`wait_agent`.\n")
                        .append("</preset>");
            }

            if (planModeActive) {
                sb.append("\n\n<plan_mode_overlay>\n")
                        .append("Plan Mode is active (read-only analysis, KV prefix cache preserved). ")
                        .append("Do not perform mutating edits or shell writes while Plan Mode is active. ")
                        .append("Inspect files, search, and synthesize a clear implementation plan, then call `exit_plan_mode(summary=..., plan=...)` to obtain user approval before executing.\n")
                        .append("</plan_mode_overlay>");
            }
            return sb.toString();
        }

        private static String extractToolName(Object toolObj) {
            if (toolObj instanceof Tool) {
                Tool t = (Tool) toolObj;
                return t.getFunction() == null ? null : t.getFunction().getName();
            }
            if (toolObj instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = (Map<String, Object>) toolObj;
                Object direct = m.get("name");
                if (direct instanceof String) {
                    return (String) direct;
                }
                Object fn = m.get("function");
                if (fn instanceof Map) {
                    Object fnName = ((Map<?, ?>) fn).get("name");
                    if (fnName instanceof String) {
                        return (String) fnName;
                    }
                }
            }
            return null;
        }

        private static List<Object> attachImagesToLatestUserMessage(List<Object> items,
                                                                    List<Map<String, Object>> imageParts) {
            int lastUserIdx = -1;
            for (int i = items.size() - 1; i >= 0; i--) {
                Object item = items.get(i);
                if (item instanceof Map) {
                    Map<?, ?> map = (Map<?, ?>) item;
                    if ("message".equals(map.get("type")) && "user".equals(map.get("role"))) {
                        lastUserIdx = i;
                        break;
                    }
                }
            }
            if (lastUserIdx < 0) {
                return null;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> userMap = new LinkedHashMap<String, Object>((Map<String, Object>) items.get(lastUserIdx));
            Object content = userMap.get("content");
            List<Object> parts = new ArrayList<Object>();
            if (content instanceof String) {
                Map<String, Object> textPart = new LinkedHashMap<String, Object>();
                textPart.put("type", "input_text");
                textPart.put("text", content);
                parts.add(textPart);
            } else if (content instanceof List) {
                @SuppressWarnings("unchecked")
                List<Object> existing = (List<Object>) content;
                parts.addAll(existing);
            }
            for (Map<String, Object> img : imageParts) {
                parts.add(new LinkedHashMap<String, Object>(img));
            }
            userMap.put("content", parts);
            List<Object> copy = new ArrayList<Object>(items);
            copy.set(lastUserIdx, userMap);
            return copy;
        }
    }
}
