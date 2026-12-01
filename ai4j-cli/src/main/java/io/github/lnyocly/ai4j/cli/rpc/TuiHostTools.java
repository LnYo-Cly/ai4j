package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.extension.ExtensionAgentToolExecutor;
import io.github.lnyocly.ai4j.agent.extension.ExtensionAgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.plugin.PluginManagerService;
import io.github.lnyocly.ai4j.coding.skill.CodingSkillDescriptor;
import io.github.lnyocly.ai4j.coding.skill.CodingSkillDiscovery;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.extension.ExtensionRuntimeSnapshot;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Provides dynamic host-mediated tools composed live with all currently active Cordis plugin tools
 * from {@link PluginManagerService}:
 * <ul>
 *   <li>Core &amp; Progressive Disclosure: {@code skill}, {@code todo_write}, {@code ask_user}</li>
 *   <li>Background Jobs: {@code job_start}, {@code job_list}, {@code job_output}, {@code job_kill}</li>
 *   <li>Web &amp; Knowledge: {@code web_fetch}, {@code web_search}</li>
 *   <li>Multimodal &amp; Deliverables: {@code read_image}, {@code present}</li>
 *   <li>Git Isolation &amp; Plan Gate: {@code enter_worktree}, {@code exit_worktree}, {@code exit_plan_mode}</li>
 *   <li>Daily Goals &amp; SubAgent Delegation: {@code goal_manage}, {@code subagent}, {@code subagent_fork},
 *       {@code list_agents}, {@code send_message}, {@code wait_agent}</li>
 *   <li>PTC &amp; Self-Extension: {@code run_code}, {@code runtime_inspect}, {@code plugin_manager},
 *       {@code plugin_create_and_load}</li>
 * </ul>
 */
final class TuiHostTools {

    static final String TOOL_SKILL = "skill";
    static final String TOOL_TODO_WRITE = "todo_write";
    static final String TOOL_ASK_USER = "ask_user";
    static final String TOOL_PLUGIN_CREATE = "plugin_create_and_load";
    static final String TOOL_PLUGIN_MANAGER = "plugin_manager";
    static final String TOOL_RUNTIME_INSPECT = "runtime_inspect";
    static final String TOOL_RUN_CODE = "run_code";

    // Phase B: Background jobs, Web, Multimodal, Deliverables, Worktree, Plan Gate, Standard Goal/SubAgent
    static final String TOOL_JOB_START = "job_start";
    static final String TOOL_JOB_LIST = "job_list";
    static final String TOOL_JOB_OUTPUT = "job_output";
    static final String TOOL_JOB_KILL = "job_kill";
    static final String TOOL_WEB_FETCH = "web_fetch";
    static final String TOOL_WEB_SEARCH = "web_search";
    static final String TOOL_READ_IMAGE = "read_image";
    static final String TOOL_PRESENT = "present";
    static final String TOOL_ENTER_WORKTREE = "enter_worktree";
    static final String TOOL_EXIT_WORKTREE = "exit_worktree";
    static final String TOOL_EXIT_PLAN_MODE = "exit_plan_mode";
    static final String TOOL_GOAL_MANAGE = "goal_manage";
    static final String TOOL_SUBAGENT = "subagent";
    static final String TOOL_SUBAGENT_FORK = "subagent_fork";
    static final String TOOL_LIST_AGENTS = "list_agents";
    static final String TOOL_SEND_MESSAGE = "send_message";
    static final String TOOL_WAIT_AGENT = "wait_agent";
    static final String TOOL_TEAM_TASK_CREATE = "team_task_create";
    static final String TOOL_TEAM_TASK_LIST = "team_task_list";
    static final String TOOL_TEAM_TASK_GET = "team_task_get";
    static final String TOOL_TEAM_TASK_UPDATE = "team_task_update";
    static final String TOOL_MCP_LIST_TOOLS = "mcp_list_tools";
    static final String TOOL_MCP_CALL = "mcp_call";

    private static final long MAX_IMAGE_BYTES = 8L * 1024L * 1024L;

    interface HostCallbacks {
        void onTodosUpdated(List<Map<String, Object>> todos);

        String askUserQuestion(String callId, String question, List<String> options, boolean allowFreeform) throws Exception;

        boolean requestPluginCreateApproval(String pluginId, String summary, AgentToolCall call) throws Exception;

        void onPluginsMutated();

        PtcCodeRunner.ToolDispatcher ptcToolDispatcher();

        BackgroundJobManager backgroundJobManager();

        WebToolsExecutor webToolsExecutor();

        WorktreeToolsExecutor worktreeToolsExecutor();

        HarnessControlPlaneService harnessControlPlane();

        HarnessRuntimeOrchestrator harnessOrchestrator();

        TeamTaskBoardService teamTaskBoard();

        void onImageRead(Map<String, Object> imagePart);

        void onDeliverablePresented(Map<String, Object> deliverable);

        Map<String, Object> onExitPlanMode(String plan, String summary, AgentToolCall call) throws Exception;

        String buildParentContextSummary();

        Map<String, Object> inspectRuntime(String section);

        Map<String, Object> listMcpGatewayTools(String server, String query);

        String callMcpGatewayTool(String server, String tool, Object arguments) throws Exception;
    }

    private final Path workspacePath;
    private final PluginManagerService pluginManager;
    private final HostCallbacks callbacks;
    private final PtcCodeRunner ptcCodeRunner;
    private final List<Object> builtInHostTools;

    TuiHostTools(Path workspacePath, PluginManagerService pluginManager, HostCallbacks callbacks) {
        this.workspacePath = workspacePath;
        this.pluginManager = pluginManager;
        this.callbacks = callbacks;
        this.ptcCodeRunner = new PtcCodeRunner(workspacePath);
        this.builtInHostTools = Collections.unmodifiableList(Arrays.<Object>asList(
                buildSkillTool(),
                buildTodoWriteTool(),
                buildAskUserTool(),
                buildJobStartTool(),
                buildJobListTool(),
                buildJobOutputTool(),
                buildJobKillTool(),
                buildWebFetchTool(),
                buildWebSearchTool(),
                buildReadImageTool(),
                buildPresentTool(),
                buildEnterWorktreeTool(),
                buildExitWorktreeTool(),
                buildExitPlanModeTool(),
                buildGoalManageTool(),
                buildSubagentTool(),
                buildSubagentForkTool(),
                buildListAgentsTool(),
                buildSendMessageTool(),
                buildWaitAgentTool(),
                buildTeamTaskCreateTool(),
                buildTeamTaskListTool(),
                buildTeamTaskGetTool(),
                buildTeamTaskUpdateTool(),
                buildRuntimeInspectTool(),
                buildPluginManagerTool(),
                buildPluginCreateTool(),
                buildRunCodeTool(),
                buildMcpListToolsTool(),
                buildMcpCallTool()
        ));
    }

    AgentToolRegistry createToolRegistry() {
        return new AgentToolRegistry() {
            @Override
            public List<Object> getTools() {
                List<Object> all = new ArrayList<Object>(builtInHostTools);
                if (pluginManager != null) {
                    ExtensionRuntimeSnapshot snap = pluginManager.getRuntimeSnapshot();
                    if (snap != null && !snap.getTools().isEmpty()) {
                        all.addAll(new ExtensionAgentToolRegistry(snap).getTools());
                    }
                }
                return all;
            }
        };
    }

    ToolExecutor createToolExecutor() {
        return new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) throws Exception {
                String name = call == null ? null : call.getName();
                if (TOOL_SKILL.equals(name)) {
                    return executeSkill(call);
                }
                if (TOOL_TODO_WRITE.equals(name)) {
                    return executeTodoWrite(call);
                }
                if (TOOL_ASK_USER.equals(name)) {
                    return executeAskUser(call);
                }
                if (TOOL_JOB_START.equals(name)) {
                    return executeJobStart(call);
                }
                if (TOOL_JOB_LIST.equals(name)) {
                    return executeJobList();
                }
                if (TOOL_JOB_OUTPUT.equals(name)) {
                    return executeJobOutput(call);
                }
                if (TOOL_JOB_KILL.equals(name)) {
                    return executeJobKill(call);
                }
                if (TOOL_WEB_FETCH.equals(name)) {
                    return executeWebFetch(call);
                }
                if (TOOL_WEB_SEARCH.equals(name)) {
                    return executeWebSearch(call);
                }
                if (TOOL_READ_IMAGE.equals(name)) {
                    return executeReadImage(call);
                }
                if (TOOL_PRESENT.equals(name)) {
                    return executePresent(call);
                }
                if (TOOL_ENTER_WORKTREE.equals(name)) {
                    return executeEnterWorktree(call);
                }
                if (TOOL_EXIT_WORKTREE.equals(name)) {
                    return executeExitWorktree(call);
                }
                if (TOOL_EXIT_PLAN_MODE.equals(name)) {
                    return executeExitPlanMode(call);
                }
                if (TOOL_GOAL_MANAGE.equals(name)) {
                    return executeGoalManage(call);
                }
                if (TOOL_SUBAGENT.equals(name)) {
                    return executeSubagent(call);
                }
                if (TOOL_SUBAGENT_FORK.equals(name)) {
                    return executeSubagentFork(call);
                }
                if (TOOL_LIST_AGENTS.equals(name)) {
                    return executeListAgents();
                }
                if (TOOL_SEND_MESSAGE.equals(name)) {
                    return executeSendMessage(call);
                }
                if (TOOL_WAIT_AGENT.equals(name)) {
                    return executeWaitAgent(call);
                }
                if (TOOL_TEAM_TASK_CREATE.equals(name)) {
                    return executeTeamTaskCreate(call);
                }
                if (TOOL_TEAM_TASK_LIST.equals(name)) {
                    return executeTeamTaskList(call);
                }
                if (TOOL_TEAM_TASK_GET.equals(name)) {
                    return executeTeamTaskGet(call);
                }
                if (TOOL_TEAM_TASK_UPDATE.equals(name)) {
                    return executeTeamTaskUpdate(call);
                }
                if (TOOL_RUNTIME_INSPECT.equals(name)) {
                    return executeRuntimeInspect(call);
                }
                if (TOOL_PLUGIN_MANAGER.equals(name)) {
                    return executePluginManager(call);
                }
                if (TOOL_PLUGIN_CREATE.equals(name)) {
                    return executePluginCreate(call);
                }
                if (TOOL_RUN_CODE.equals(name)) {
                    return executeRunCode(call);
                }
                if (TOOL_MCP_LIST_TOOLS.equals(name)) {
                    return executeMcpListTools(call);
                }
                if (TOOL_MCP_CALL.equals(name)) {
                    return executeMcpCall(call);
                }
                if (pluginManager != null) {
                    ExtensionRuntimeSnapshot snap = pluginManager.getRuntimeSnapshot();
                    if (snap != null) {
                        return new ExtensionAgentToolExecutor(snap).execute(call);
                    }
                }
                throw new IllegalArgumentException("Unknown host or plugin tool: " + name);
            }
        };
    }

    List<Map<String, Object>> discoverAllAvailableSkills() {
        List<Map<String, Object>> fallback = new ArrayList<Map<String, Object>>();
        // 1. Global installed Cordis plugin skills (~/.ai4j/plugins/<id>/skills/.../SKILL.md)
        if (pluginManager != null) {
            fallback.addAll(pluginManager.listActiveSkills());
        }
        // 2. Built-in official Harness CEO / Preset / Vertical skills
        fallback.addAll(HarnessBuiltinSkills.builtinSkills());
        // 3. Multi-root workspace & user skills take priority over plugin & builtin skills
        SkillSlashInjector injector = new SkillSlashInjector(workspacePath);
        List<SkillSlashInjector.SkillEntry> discovered = injector.discoverSkills(fallback);
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>(discovered.size());
        for (SkillSlashInjector.SkillEntry entry : discovered) {
            result.add(entry.toMap());
        }
        return result;
    }

    // ---- Tool Executors ----

    private String executeSkill(AgentToolCall call) throws IOException {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String requested = args == null ? null : CliJson.getString(args, "name");
        List<Map<String, Object>> available = discoverAllAvailableSkills();
        if (requested == null || requested.trim().isEmpty()) {
            List<Map<String, Object>> summary = new ArrayList<Map<String, Object>>();
            for (Map<String, Object> s : available) {
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("name", s.get("name"));
                item.put("description", s.get("description"));
                item.put("source", s.get("source"));
                summary.add(item);
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("availableSkills", summary);
            out.put("count", Integer.valueOf(summary.size()));
            return CliJson.toJson(out);
        }

        String needle = requested.trim().toLowerCase(Locale.ROOT);
        Map<String, Object> matched = null;
        for (Map<String, Object> s : available) {
            String name = String.valueOf(s.get("name")).trim().toLowerCase(Locale.ROOT);
            Object pluginId = s.get("pluginId");
            if (name.equals(needle)
                    || (pluginId != null && String.valueOf(pluginId).trim().toLowerCase(Locale.ROOT).equals(needle))) {
                matched = s;
                break;
            }
        }
        if (matched == null) {
            List<String> names = new ArrayList<String>();
            for (Map<String, Object> s : available) {
                names.add(String.valueOf(s.get("name")));
            }
            throw new IllegalArgumentException("Unknown skill '" + requested + "'. Available skills: " + names);
        }

        Object inlineObj = matched.get("inlineContent");
        if (inlineObj instanceof String && !((String) inlineObj).trim().isEmpty()) {
            StringBuilder formatted = new StringBuilder();
            formatted.append("<skill_content name=\"").append(matched.get("name"))
                    .append("\" source=\"").append(matched.get("source")).append("\">\n")
                    .append(((String) inlineObj).trim())
                    .append("\n</skill_content>");
            return formatted.toString();
        }

        Object pathObj = matched.get("path");
        Path skillFile = pathObj == null ? null : Paths.get(String.valueOf(pathObj));
        if (skillFile == null || !Files.isRegularFile(skillFile)) {
            throw new IllegalStateException("Skill file not found on disk: " + pathObj);
        }
        String content = new String(Files.readAllBytes(skillFile), StandardCharsets.UTF_8).trim();
        Path skillDir = skillFile.getParent();
        List<String> companionFiles = listCompanionFiles(skillDir);

        StringBuilder formatted = new StringBuilder();
        formatted.append("<skill_content name=\"").append(matched.get("name"))
                .append("\" source=\"").append(matched.get("source")).append("\"");
        if (skillDir != null) {
            formatted.append(" directory=\"").append(skillDir.toAbsolutePath()).append("\"");
        }
        formatted.append(">\n").append(content).append("\n");
        if (!companionFiles.isEmpty()) {
            formatted.append("\n<skill_resources>\n");
            for (String rel : companionFiles) {
                formatted.append("- ").append(rel).append("\n");
            }
            formatted.append("</skill_resources>\n");
        }
        formatted.append("</skill_content>");
        return formatted.toString();
    }

    private static List<String> listCompanionFiles(Path skillDir) {
        List<String> out = new ArrayList<String>();
        if (skillDir == null || !Files.isDirectory(skillDir)) {
            return out;
        }
        for (String sub : Arrays.asList("references", "scripts", "examples", "resources")) {
            Path subDir = skillDir.resolve(sub);
            if (!Files.isDirectory(subDir)) {
                continue;
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(subDir)) {
                for (Path p : stream) {
                    if (Files.isRegularFile(p)) {
                        out.add(skillDir.relativize(p).toString().replace('\\', '/'));
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    private String executeTodoWrite(AgentToolCall call) {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        ArrayNode arr = args == null ? null : CliJson.getArray(args, "todos");
        List<Map<String, Object>> normalized = new ArrayList<Map<String, Object>>();
        if (arr != null) {
            for (int i = 0; i < arr.size(); i++) {
                ObjectNode item = CliJson.getObject(arr, i);
                if (item == null) {
                    continue;
                }
                String label = CliJson.getString(item, "label");
                if (label == null || label.trim().isEmpty()) {
                    label = CliJson.getString(item, "content");
                }
                if (label == null || label.trim().isEmpty()) {
                    continue;
                }
                String id = CliJson.getString(item, "id");
                if (id == null || id.trim().isEmpty()) {
                    id = String.valueOf(i + 1);
                }
                String rawStatus = CliJson.getString(item, "status");
                String status = normalizeTodoStatus(rawStatus);
                Map<String, Object> todo = new LinkedHashMap<String, Object>();
                todo.put("id", id.trim());
                todo.put("label", label.trim());
                todo.put("status", status);
                normalized.add(todo);
            }
        }
        if (callbacks != null) {
            callbacks.onTodosUpdated(normalized);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("count", Integer.valueOf(normalized.size()));
        return CliJson.toJson(out);
    }

    private String executeAskUser(AgentToolCall call) throws Exception {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String question = args == null ? null : CliJson.getString(args, "question");
        if (question == null || question.trim().isEmpty()) {
            throw new IllegalArgumentException("ask_user requires a non-empty 'question'");
        }
        List<String> options = new ArrayList<String>();
        ArrayNode optArr = args == null ? null : CliJson.getArray(args, "options");
        if (optArr != null) {
            for (int i = 0; i < optArr.size(); i++) {
                JsonNode n = optArr.get(i);
                if (n != null && n.isTextual() && !n.asText().trim().isEmpty()) {
                    options.add(n.asText().trim());
                }
            }
        }
        JsonNode freeformNode = args == null ? null : args.get("allowFreeform");
        boolean allowFreeform = freeformNode == null || freeformNode.asBoolean(true);
        String callId = call == null ? null : call.getCallId();
        String answer = callbacks == null
                ? ""
                : callbacks.askUserQuestion(callId, question.trim(), options, allowFreeform);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("question", question.trim());
        out.put("answer", answer == null ? "" : answer);
        return CliJson.toJson(out);
    }

    private String executeJobStart(AgentToolCall call) throws IOException {
        BackgroundJobManager mgr = requireJobManager();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String command = args == null ? null : CliJson.getString(args, "command");
        String cwd = args == null ? null : CliJson.getString(args, "cwd");
        return CliJson.toJson(mgr.startJob(command, cwd));
    }

    private String executeJobList() {
        return CliJson.toJson(requireJobManager().listJobs());
    }

    private String executeJobOutput(AgentToolCall call) {
        BackgroundJobManager mgr = requireJobManager();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String jobId = args == null ? null : firstNonBlank(CliJson.getString(args, "jobId"), CliJson.getString(args, "job_id"));
        Integer offset = args != null && args.has("offset") && args.get("offset").isNumber()
                ? Integer.valueOf(args.get("offset").asInt()) : null;
        Integer limit = args != null && args.has("limit") && args.get("limit").isNumber()
                ? Integer.valueOf(args.get("limit").asInt()) : null;
        boolean wait = args != null && args.has("wait") && args.get("wait").asBoolean(false);
        int waitSec = args != null && args.has("waitSeconds") ? args.get("waitSeconds").asInt(10) : 10;
        return CliJson.toJson(mgr.readJobOutput(jobId, offset, limit, wait, waitSec));
    }

    private String executeJobKill(AgentToolCall call) {
        BackgroundJobManager mgr = requireJobManager();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String jobId = args == null ? null : firstNonBlank(CliJson.getString(args, "jobId"), CliJson.getString(args, "job_id"));
        return CliJson.toJson(mgr.killJob(jobId));
    }

    private String executeWebFetch(AgentToolCall call) throws IOException {
        WebToolsExecutor web = callbacks == null ? null : callbacks.webToolsExecutor();
        if (web == null) {
            throw new IllegalStateException("WebToolsExecutor is not available");
        }
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String url = args == null ? null : CliJson.getString(args, "url");
        Integer maxChars = args != null && args.has("maxChars") && args.get("maxChars").isNumber()
                ? Integer.valueOf(args.get("maxChars").asInt()) : null;
        return CliJson.toJson(web.fetch(url, maxChars));
    }

    private String executeWebSearch(AgentToolCall call) throws IOException {
        WebToolsExecutor web = callbacks == null ? null : callbacks.webToolsExecutor();
        if (web == null) {
            throw new IllegalStateException("WebToolsExecutor is not available");
        }
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String query = args == null ? null : CliJson.getString(args, "query");
        int limit = args != null && args.has("limit") ? args.get("limit").asInt(5) : 5;
        return CliJson.toJson(web.search(query, limit));
    }

    String executeReadImage(AgentToolCall call) throws IOException {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String rawPath = args == null ? null : firstNonBlank(CliJson.getString(args, "path"), CliJson.getString(args, "file_path"));
        if (rawPath == null) {
            throw new IllegalArgumentException("read_image requires 'path'");
        }
        Path candidate = Paths.get(rawPath.trim());
        Path resolved = candidate.isAbsolute()
                ? candidate.normalize()
                : (workspacePath == null ? candidate.toAbsolutePath().normalize() : workspacePath.resolve(candidate).normalize());
        if (!Files.isRegularFile(resolved)) {
            throw new IllegalArgumentException("Image file not found: " + resolved);
        }
        long size = Files.size(resolved);
        if (size > MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("Image file exceeds 8 MiB limit (" + size + " bytes)");
        }
        Path imgFileName = resolved.getFileName();
        String imgNameStr = imgFileName == null ? "image" : imgFileName.toString();
        String mimeType = detectImageMime(imgNameStr);
        byte[] bytes = Files.readAllBytes(resolved);
        String dataUrl = "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);

        String displayPath = resolved.toString();
        boolean inWorkspace = false;
        if (workspacePath != null) {
            Path normWs = workspacePath.toAbsolutePath().normalize();
            if (resolved.startsWith(normWs)) {
                displayPath = normWs.relativize(resolved).toString().replace('\\', '/');
                inWorkspace = true;
            }
        }
        Map<String, Object> imagePart = new LinkedHashMap<String, Object>();
        imagePart.put("type", "input_image");
        imagePart.put("image_url", dataUrl);
        imagePart.put("mime_type", mimeType);
        imagePart.put("name", imgNameStr);
        imagePart.put("path", displayPath);
        imagePart.put("inWorkspace", Boolean.valueOf(inWorkspace));
        imagePart.put("sizeBytes", Long.valueOf(size));
        if (callbacks != null) {
            callbacks.onImageRead(imagePart);
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("path", displayPath);
        out.put("name", imgNameStr);
        out.put("mimeType", mimeType);
        out.put("sizeBytes", Long.valueOf(size));
        out.put("attachedToContext", Boolean.TRUE);
        out.put("note", "Image loaded and attached to the active model context for visual inspection.");
        return CliJson.toJson(out);
    }

    private String executePresent(AgentToolCall call) {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String title = args == null ? null : CliJson.getString(args, "title");
        String rawPath = args == null ? null : CliJson.getString(args, "path");
        String requestedKind = args == null ? null : CliJson.getString(args, "kind");
        String summary = args == null ? null : CliJson.getString(args, "summary");
        String content = args == null ? null : CliJson.getString(args, "content");
        String normalizedPath = rawPath == null ? "" : rawPath.trim();
        long sizeBytes = -1L;
        if (!normalizedPath.isEmpty()) {
            try {
                Path candidate = Paths.get(normalizedPath);
                Path resolved = candidate.isAbsolute()
                        ? candidate.normalize()
                        : (workspacePath == null ? candidate.toAbsolutePath().normalize() : workspacePath.resolve(candidate).normalize());
                if (Files.isRegularFile(resolved)) {
                    sizeBytes = Files.size(resolved);
                    if (workspacePath != null) {
                        Path normWs = workspacePath.toAbsolutePath().normalize();
                        if (resolved.startsWith(normWs)) {
                            normalizedPath = normWs.relativize(resolved).toString().replace('\\', '/');
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        String ext = extractFileExtension(normalizedPath);
        String kind = inferDeliverableKind(requestedKind, ext);
        if (title == null || title.trim().isEmpty()) {
            title = normalizedPath.isEmpty() ? "Deliverable" : normalizedPath;
        }
        Map<String, Object> deliverable = new LinkedHashMap<String, Object>();
        deliverable.put("id", "deliv-" + System.currentTimeMillis() + "-" + Math.abs(title.hashCode() % 1000));
        deliverable.put("title", title.trim());
        deliverable.put("path", normalizedPath);
        deliverable.put("kind", kind);
        if (!ext.isEmpty()) {
            deliverable.put("extension", ext);
        }
        if (sizeBytes >= 0L) {
            deliverable.put("sizeBytes", Long.valueOf(sizeBytes));
        }
        deliverable.put("summary", summary == null ? "" : summary.trim());
        deliverable.put("content", content == null ? "" : content);
        deliverable.put("createdAtMs", Long.valueOf(System.currentTimeMillis()));
        if (callbacks != null) {
            callbacks.onDeliverablePresented(deliverable);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("presented", Boolean.TRUE);
        out.put("deliverable", deliverable);
        return CliJson.toJson(out);
    }

    static String extractFileExtension(String path) {
        if (path == null || path.trim().isEmpty()) {
            return "";
        }
        String clean = path.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        String base = slash >= 0 ? clean.substring(slash + 1) : clean;
        int dot = base.lastIndexOf('.');
        if (dot <= 0 || dot >= base.length() - 1) {
            return "";
        }
        return base.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static String inferDeliverableKind(String requestedKind, String ext) {
        String req = requestedKind == null ? "" : requestedKind.trim().toLowerCase(Locale.ROOT);
        if (!req.isEmpty() && !"document".equals(req) && !"file".equals(req)) {
            return req;
        }
        if ("pdf".equals(ext)) return "pdf";
        if ("ppt".equals(ext) || "pptx".equals(ext) || "key".equals(ext)) return "ppt";
        if ("doc".equals(ext) || "docx".equals(ext)) return "doc";
        if ("xls".equals(ext) || "xlsx".equals(ext) || "csv".equals(ext)) return "sheet";
        if ("html".equals(ext) || "htm".equals(ext)) return "html";
        if ("png".equals(ext) || "jpg".equals(ext) || "jpeg".equals(ext) || "webp".equals(ext)
                || "gif".equals(ext) || "svg".equals(ext)) {
            return "image";
        }
        if ("md".equals(ext) || "markdown".equals(ext)) return "markdown";
        return req.isEmpty() ? "document" : req;
    }

    private String executeEnterWorktree(AgentToolCall call) throws Exception {
        WorktreeToolsExecutor wt = callbacks == null ? null : callbacks.worktreeToolsExecutor();
        if (wt == null) {
            throw new IllegalStateException("WorktreeToolsExecutor is not available");
        }
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String name = args == null ? null : CliJson.getString(args, "name");
        String branch = args == null ? null : CliJson.getString(args, "branch");
        return CliJson.toJson(wt.enterWorktree(name, branch));
    }

    private String executeExitWorktree(AgentToolCall call) throws Exception {
        WorktreeToolsExecutor wt = callbacks == null ? null : callbacks.worktreeToolsExecutor();
        if (wt == null) {
            throw new IllegalStateException("WorktreeToolsExecutor is not available");
        }
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String path = args == null ? null : firstNonBlank(CliJson.getString(args, "path"), CliJson.getString(args, "name"));
        boolean force = args != null && args.has("force") && args.get("force").asBoolean(false);
        boolean deleteBranch = args != null && args.has("deleteBranch") && args.get("deleteBranch").asBoolean(false);
        String branch = args == null ? null : CliJson.getString(args, "branch");
        return CliJson.toJson(wt.exitWorktree(path, force, deleteBranch, branch));
    }

    private String executeExitPlanMode(AgentToolCall call) throws Exception {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String plan = args == null ? null : CliJson.getString(args, "plan");
        String summary = args == null ? null : CliJson.getString(args, "summary");
        if (callbacks != null) {
            return CliJson.toJson(callbacks.onExitPlanMode(plan, summary, call));
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("approved", Boolean.TRUE);
        out.put("planMode", Boolean.FALSE);
        return CliJson.toJson(out);
    }

    private String executeGoalManage(AgentToolCall call) {
        HarnessControlPlaneService cp = callbacks == null ? null : callbacks.harnessControlPlane();
        if (cp == null) {
            throw new IllegalStateException("Goal manager is not available");
        }
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        return CliJson.toJson(cp.handleGoalTool(args == null ? CliJson.newObject() : args));
    }

    private String executeSubagent(AgentToolCall call) {
        HarnessRuntimeOrchestrator orch = requireOrchestrator();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        return CliJson.toJson(orch.runSubagent(args == null ? CliJson.newObject() : args));
    }

    private String executeSubagentFork(AgentToolCall call) {
        HarnessRuntimeOrchestrator orch = requireOrchestrator();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String parentSummary = callbacks == null ? null : callbacks.buildParentContextSummary();
        return CliJson.toJson(orch.runSubagentFork(args == null ? CliJson.newObject() : args, parentSummary));
    }

    private String executeListAgents() {
        return CliJson.toJson(requireOrchestrator().listAgents());
    }

    private String executeSendMessage(AgentToolCall call) {
        HarnessRuntimeOrchestrator orch = requireOrchestrator();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        return CliJson.toJson(orch.sendAgentMessage(args == null ? CliJson.newObject() : args));
    }

    private String executeWaitAgent(AgentToolCall call) {
        HarnessRuntimeOrchestrator orch = requireOrchestrator();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        return CliJson.toJson(orch.waitAgent(args == null ? CliJson.newObject() : args));
    }

    private String executeRuntimeInspect(AgentToolCall call) {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String section = args == null ? null : CliJson.getString(args, "section");
        if (callbacks != null) {
            return CliJson.toJson(callbacks.inspectRuntime(section));
        }
        return CliJson.toJson(Collections.singletonMap("section", section == null ? "all" : section));
    }

    private String executePluginManager(AgentToolCall call) throws Exception {
        if (pluginManager == null) {
            throw new IllegalStateException("PluginManagerService is not available");
        }
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String action = args == null ? "list" : firstNonBlank(CliJson.getString(args, "action"), "list").toLowerCase(Locale.ROOT);
        if ("list".equals(action)) {
            return CliJson.toJson(pluginManager.listPluginsPayload());
        }
        if ("enable".equals(action) || "disable".equals(action)) {
            String id = CliJson.getString(args, "id");
            Map<String, Object> res = pluginManager.setEnabled(id, "enable".equals(action));
            if (callbacks != null) {
                callbacks.onPluginsMutated();
            }
            return CliJson.toJson(res);
        }
        if ("reload".equals(action)) {
            String id = CliJson.getString(args, "id");
            Map<String, Object> res = pluginManager.reload(id);
            if (callbacks != null) {
                callbacks.onPluginsMutated();
            }
            return CliJson.toJson(res);
        }
        if ("install".equals(action)) {
            String source = CliJson.getString(args, "source");
            String summary = "Install plugin from source: " + source;
            if (callbacks != null && !callbacks.requestPluginCreateApproval(String.valueOf(source), summary, call)) {
                throw new IllegalStateException("User rejected installing plugin: " + source);
            }
            Map<String, Object> res = pluginManager.install(source, workspacePath);
            if (callbacks != null) {
                callbacks.onPluginsMutated();
            }
            return CliJson.toJson(res);
        }
        throw new IllegalArgumentException("Unsupported plugin_manager action: " + action + " (use list|enable|disable|reload|install)");
    }

    private String executePluginCreate(AgentToolCall call) throws Exception {
        if (pluginManager == null) {
            throw new IllegalStateException("PluginManagerService is not available in this session");
        }
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        if (args == null) {
            throw new IllegalArgumentException("plugin_create_and_load requires a JSON arguments object");
        }
        String id = CliJson.getString(args, "id");
        String name = CliJson.getString(args, "name");
        String description = CliJson.getString(args, "description");
        String javaSourceCode = CliJson.getString(args, "javaSourceCode");
        String javaClassName = CliJson.getString(args, "javaClassName");
        String tuiSlotCode = CliJson.getString(args, "tuiSlotCode");
        String guiSlotCode = CliJson.getString(args, "guiSlotCode");
        String skillMarkdown = CliJson.getString(args, "skillMarkdown");
        String commandName = CliJson.getString(args, "commandName");
        String commandPrompt = CliJson.getString(args, "commandPrompt");

        if (id == null || id.trim().isEmpty()) {
            throw new IllegalArgumentException("plugin_create_and_load requires 'id'");
        }
        List<String> summaryCaps = new ArrayList<String>();
        if (javaSourceCode != null && !javaSourceCode.trim().isEmpty()) {
            summaryCaps.add("JAVA_TOOL");
        }
        if (tuiSlotCode != null && !tuiSlotCode.trim().isEmpty()) {
            summaryCaps.add("TUI_SLOT");
        }
        if (guiSlotCode != null && !guiSlotCode.trim().isEmpty()) {
            summaryCaps.add("GUI_SLOT");
        }
        if (skillMarkdown != null && !skillMarkdown.trim().isEmpty()) {
            summaryCaps.add("SKILL");
        }
        if (commandName != null && !commandName.trim().isEmpty()) {
            summaryCaps.add("COMMAND(/" + commandName.trim().replaceFirst("^/+", "") + ")");
        }
        String approvalSummary = "Create & hot-load global plugin '" + id.trim() + "' " + summaryCaps
                + (description == null ? "" : " — " + description);
        if (callbacks != null && !callbacks.requestPluginCreateApproval(id.trim(), approvalSummary, call)) {
            throw new IllegalStateException("User rejected creating/loading plugin '" + id.trim() + "'");
        }

        Map<String, Object> installed = pluginManager.createAndLoadPlugin(
                id,
                name,
                description,
                "creator",
                "creator:" + PluginManagerService.sanitizePluginId(id),
                "creator",
                javaSourceCode,
                javaClassName,
                tuiSlotCode,
                guiSlotCode,
                skillMarkdown,
                commandName,
                commandPrompt
        );
        if (callbacks != null) {
            callbacks.onPluginsMutated();
        }
        return CliJson.toJson(installed);
    }

    private String executeRunCode(AgentToolCall call) throws Exception {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        if (args == null) {
            throw new IllegalArgumentException("run_code requires a JSON object with 'code'");
        }
        String language = CliJson.getString(args, "language");
        String code = CliJson.getString(args, "code");
        int timeoutSeconds = CliJson.getIntValue(args, "timeoutSeconds");
        PtcCodeRunner.ToolDispatcher dispatcher = callbacks == null ? null : callbacks.ptcToolDispatcher();
        Map<String, Object> result = ptcCodeRunner.execute(language, code, timeoutSeconds, dispatcher);
        return CliJson.toJson(result);
    }

    private BackgroundJobManager requireJobManager() {
        BackgroundJobManager mgr = callbacks == null ? null : callbacks.backgroundJobManager();
        if (mgr == null) {
            throw new IllegalStateException("BackgroundJobManager is not available");
        }
        return mgr;
    }

    private String executeTeamTaskCreate(AgentToolCall call) {
        TeamTaskBoardService board = requireTeamBoard();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String subject = args == null ? null : CliJson.getString(args, "subject");
        String description = args == null ? null : CliJson.getString(args, "description");
        List<String> blockedBy = extractStringArray(args, "blocked_by");
        List<String> writeScopes = extractStringArray(args, "write_scopes");
        return CliJson.toJson(board.createTask(subject, description, blockedBy, writeScopes));
    }

    private String executeTeamTaskList(AgentToolCall call) {
        TeamTaskBoardService board = requireTeamBoard();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String status = args == null ? null : CliJson.getString(args, "status");
        String owner = args == null ? null : CliJson.getString(args, "owner");
        Boolean unowned = args != null && args.has("unowned") && args.get("unowned").isBoolean()
                ? Boolean.valueOf(args.get("unowned").asBoolean())
                : null;
        Boolean ready = args != null && args.has("ready") && args.get("ready").isBoolean()
                ? Boolean.valueOf(args.get("ready").asBoolean())
                : null;
        int cursor = args != null && args.has("cursor") ? args.get("cursor").asInt(0) : 0;
        int limit = args != null && args.has("limit") ? args.get("limit").asInt(50) : 50;
        return CliJson.toJson(board.listTasks(status, owner, unowned, ready, cursor, limit));
    }

    private String executeTeamTaskGet(AgentToolCall call) {
        TeamTaskBoardService board = requireTeamBoard();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String taskId = args == null ? null : firstNonBlank(CliJson.getString(args, "task_id"), CliJson.getString(args, "id"));
        return CliJson.toJson(board.getTask(taskId));
    }

    private String executeTeamTaskUpdate(AgentToolCall call) {
        TeamTaskBoardService board = requireTeamBoard();
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String taskId = args == null ? null : firstNonBlank(CliJson.getString(args, "task_id"), CliJson.getString(args, "id"));
        int expectedRev = args != null && args.has("expected_revision") ? args.get("expected_revision").asInt(-1) : -1;
        if (expectedRev < 1) {
            throw new IllegalArgumentException("expected_revision (integer >= 1) is required for compare-and-set");
        }
        String action = args == null ? null : CliJson.getString(args, "action");
        String caller = args == null ? null : CliJson.getString(args, "caller");
        String subject = args == null ? null : CliJson.getString(args, "subject");
        String description = args == null ? null : CliJson.getString(args, "description");
        List<String> blockedBy = extractStringArray(args, "blocked_by");
        boolean hasWriteScopes = args != null && args.has("write_scopes");
        List<String> writeScopes = extractStringArray(args, "write_scopes");
        String owner = args == null ? null : CliJson.getString(args, "owner");
        return CliJson.toJson(board.updateTask(
                taskId, expectedRev, action, caller, subject, description, blockedBy, hasWriteScopes, writeScopes, owner));
    }

    private TeamTaskBoardService requireTeamBoard() {
        TeamTaskBoardService board = callbacks == null ? null : callbacks.teamTaskBoard();
        if (board == null) {
            throw new IllegalStateException("TeamTaskBoardService is not available");
        }
        return board;
    }

    private static List<String> extractStringArray(ObjectNode args, String key) {
        if (args == null || !args.has(key) || !args.get(key).isArray()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (JsonNode n : args.get(key)) {
            if (n != null && n.isTextual()) {
                String v = n.asText().trim();
                if (!v.isEmpty()) {
                    out.add(v);
                }
            }
        }
        return out;
    }

    private HarnessRuntimeOrchestrator requireOrchestrator() {
        HarnessRuntimeOrchestrator orch = callbacks == null ? null : callbacks.harnessOrchestrator();
        if (orch == null) {
            throw new IllegalStateException("SubAgent orchestrator is not available");
        }
        return orch;
    }

    private static String detectImageMime(String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".bmp")) return "image/bmp";
        throw new IllegalArgumentException("Unsupported image extension: " + fileName + " (supported: png, jpg, jpeg, webp, gif, bmp)");
    }

    private static String normalizeTodoStatus(String raw) {
        if (raw == null) {
            return "pending";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("done".equals(lower) || "completed".equals(lower)) {
            return "done";
        }
        if ("active".equals(lower) || "in_progress".equals(lower) || "running".equals(lower)) {
            return "active";
        }
        return "pending";
    }

    private static String firstNonBlank(String... vals) {
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }

    // ---- Tool Schema Builders ----

    private static Tool buildSkillTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("name", stringProp("Skill name to load (e.g. 'harness-ceo' or 'java-architect-skill'). Omit to list all available skills."));
        return buildTool(
                TOOL_SKILL,
                "Load full SKILL.md instructions and companion resource paths on demand (progressive disclosure), or list all available skills when 'name' is omitted.",
                props,
                Collections.<String>emptyList()
        );
    }

    private static Tool buildTodoWriteTool() {
        Tool.Function.Property todoItemSchema = new Tool.Function.Property();
        todoItemSchema.setType("object");
        todoItemSchema.setDescription("Task object with {id: string, label: string, status: 'pending'|'active'|'done'}");

        Tool.Function.Property todosArray = new Tool.Function.Property();
        todosArray.setType("array");
        todosArray.setDescription("Ordered list of tasks [{id, label, status: 'pending'|'active'|'done'}] for the current work session");
        todosArray.setItems(todoItemSchema);

        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("todos", todosArray);
        return buildTool(
                TOOL_TODO_WRITE,
                "Update the live task checklist so the user can track multi-step progress in real time.",
                props,
                Collections.singletonList("todos")
        );
    }

    private static Tool buildAskUserTool() {
        Tool.Function.Property optionsArr = new Tool.Function.Property();
        optionsArr.setType("array");
        optionsArr.setDescription("Optional list of 2-5 concise multiple-choice answers for the user to pick from");
        optionsArr.setItems(stringProp("Choice label"));

        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("question", stringProp("Clear, concise question to ask the user in the inline prompt dock"));
        props.put("options", optionsArr);
        props.put("allowFreeform", boolProp("Whether the user can also type a custom answer (default true)"));
        return buildTool(
                TOOL_ASK_USER,
                "Ask the user a clarifying question via an interactive inline prompt dock and wait for their selection or answer.",
                props,
                Collections.singletonList("question")
        );
    }

    private static Tool buildJobStartTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("command", stringProp("Shell command to launch asynchronously in the background"));
        props.put("cwd", stringProp("Optional working directory relative to workspace"));
        return buildTool(
                TOOL_JOB_START,
                "Start a long-running shell command as an asynchronous background job and return its jobId immediately. Completion notices are automatically delivered on exit.",
                props,
                Collections.singletonList("command")
        );
    }

    private static Tool buildJobListTool() {
        return buildTool(
                TOOL_JOB_LIST,
                "List all background shell jobs with their status, elapsed duration, exit code, and tail preview.",
                new LinkedHashMap<String, Tool.Function.Property>(),
                Collections.<String>emptyList()
        );
    }

    private static Tool buildJobOutputTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("jobId", stringProp("Background job ID returned by job_start or bash(run_in_background=true)"));
        props.put("offset", intProp("Optional character offset to read from (omit for incremental reading since last read)"));
        props.put("limit", intProp("Optional max characters to read (default 16384)"));
        props.put("wait", boolProp("Set true to wait briefly for the job to finish before reading"));
        props.put("waitSeconds", intProp("Max seconds to wait when wait=true (default 10, max 60)"));
        return buildTool(
                TOOL_JOB_OUTPUT,
                "Read incremental or full output from a background job, optionally waiting for completion.",
                props,
                Collections.singletonList("jobId")
        );
    }

    private static Tool buildJobKillTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("jobId", stringProp("Background job ID to terminate"));
        return buildTool(
                TOOL_JOB_KILL,
                "Terminate a running background job.",
                props,
                Collections.singletonList("jobId")
        );
    }

    private static Tool buildWebFetchTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("url", stringProp("HTTP/HTTPS URL to fetch and convert to readable text"));
        props.put("maxChars", intProp("Optional maximum characters to return (default 24000)"));
        return buildTool(
                TOOL_WEB_FETCH,
                "Fetch a web page or JSON/text endpoint over HTTP(S) and extract clean readable text.",
                props,
                Collections.singletonList("url")
        );
    }

    private static Tool buildWebSearchTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("query", stringProp("Search query keywords"));
        props.put("limit", intProp("Maximum number of results to return (1-10, default 5)"));
        return buildTool(
                TOOL_WEB_SEARCH,
                "Search the public web and return ranked titles, URLs, and snippets.",
                props,
                Collections.singletonList("query")
        );
    }

    private static Tool buildReadImageTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("path", stringProp("Workspace-relative or absolute path to an image file (.png, .jpg, .jpeg, .webp, .gif)"));
        return buildTool(
                TOOL_READ_IMAGE,
                "Load a local image file and attach it to the active model context for multimodal visual inspection.",
                props,
                Collections.singletonList("path")
        );
    }

    private static Tool buildPresentTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("title", stringProp("Clear deliverable title shown on the artifact card"));
        props.put("path", stringProp("Optional workspace file path for one-click preview & download in the right dock"));
        props.put("kind", stringProp("Deliverable type: pdf | ppt | doc | sheet | html | image | markdown | plan | report | code | diff | diagram | data"));
        props.put("summary", stringProp("Concise summary of what this deliverable contains"));
        props.put("content", stringProp("Optional inline Markdown content when not backed by a file path"));
        return buildTool(
                TOOL_PRESENT,
                "Present a structured deliverable card to the user and pin it into the right-hand Preview dock.",
                props,
                Collections.singletonList("title")
        );
    }

    private static Tool buildEnterWorktreeTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("name", stringProp("Short worktree name created under .worktrees/<name>"));
        props.put("branch", stringProp("Optional git branch name (defaults to worktree/<name>)"));
        return buildTool(
                TOOL_ENTER_WORKTREE,
                "Create an isolated git worktree under .worktrees/<name> for parallel or risky edits without dirtying the main checkout.",
                props,
                Collections.singletonList("name")
        );
    }

    private static Tool buildExitWorktreeTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("path", stringProp("Worktree path or name under .worktrees/ to remove"));
        props.put("force", boolProp("Force removal even with untracked files (default false)"));
        props.put("deleteBranch", boolProp("Also delete the associated branch (default false)"));
        props.put("branch", stringProp("Optional branch name when deleteBranch=true"));
        return buildTool(
                TOOL_EXIT_WORKTREE,
                "Cleanly remove a git worktree previously created under .worktrees/.",
                props,
                Collections.singletonList("path")
        );
    }

    private static Tool buildExitPlanModeTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("summary", stringProp("One-line summary of the proposed execution plan"));
        props.put("plan", stringProp("Structured Markdown plan covering files/actions, verification, and risks"));
        return buildTool(
                TOOL_EXIT_PLAN_MODE,
                "When in Plan Mode, present your finalized implementation plan and ask the user for approval to transition out of Plan Mode into execution.",
                props,
                Collections.singletonList("plan")
        );
    }

    private static Tool buildGoalManageTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("operation", stringProp("set | get | pause | resume | complete | block | configure | clear"));
        props.put("title", stringProp("Concise active goal displayed above the composer"));
        props.put("details", stringProp("Optional acceptance criteria, completion note, or scope details"));
        props.put("autoContinue", boolProp("When true, Goal Round Driver automatically continues advancing this goal across idle rounds until completed, paused, or maxGoalRounds is reached"));
        props.put("maxGoalRounds", intProp("Maximum autonomous continuation rounds (1-20, default 5)"));
        props.put("reason", stringProp("Optional blocker code/reason when operation='block'"));
        return buildTool(
                TOOL_GOAL_MANAGE,
                "Pin, update, configure auto-continuation rounds, mark complete/blocked, pause, or clear the Active Goal displayed above the user composer.",
                props,
                Collections.singletonList("operation")
        );
    }

    private static Tool buildSubagentTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("name", stringProp("Short subagent role name, e.g. repo-scout or doc-analyst"));
        props.put("prompt", stringProp("Focused isolated task or research question"));
        props.put("context", stringProp("Optional concise context snippet"));
        props.put("runtimeInstanceId", stringProp("Optional runtime instance ID (defaults to sdk-default)"));
        return buildTool(
                TOOL_SUBAGENT,
                "Spawn a lightweight isolated-context SubAgent for parallel research, code review, or focused verification.",
                props,
                Collections.singletonList("prompt")
        );
    }

    private static Tool buildSubagentForkTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("name", stringProp("Short role name for the forked SubAgent"));
        props.put("prompt", stringProp("Task for the forked SubAgent that builds on the current conversation context"));
        props.put("runtimeInstanceId", stringProp("Optional runtime instance ID (defaults to sdk-default)"));
        return buildTool(
                TOOL_SUBAGENT_FORK,
                "Fork a SubAgent carrying a concise snapshot of the current parent conversation context.",
                props,
                Collections.singletonList("prompt")
        );
    }

    private static Tool buildListAgentsTool() {
        return buildTool(
                TOOL_LIST_AGENTS,
                "List all SubAgent, Team, and Dispatched Worker activities and their current statuses.",
                new LinkedHashMap<String, Tool.Function.Property>(),
                Collections.<String>emptyList()
        );
    }

    private static Tool buildSendMessageTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("agentId", stringProp("Agent/activity ID returned by subagent or subagent_fork"));
        props.put("message", stringProp("Follow-up instruction or question for that agent"));
        return buildTool(
                TOOL_SEND_MESSAGE,
                "Send a follow-up message to an existing SubAgent activity and receive its response.",
                props,
                Arrays.asList("agentId", "message")
        );
    }

    private static Tool buildWaitAgentTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("agentId", stringProp("Agent/activity ID to wait for"));
        props.put("timeoutSeconds", intProp("Max seconds to wait (default 10, max 60)"));
        return buildTool(
                TOOL_WAIT_AGENT,
                "Wait for a running SubAgent/Team/Worker activity to complete and return its latest snapshot.",
                props,
                Collections.singletonList("agentId")
        );
    }

    private static Tool buildTeamTaskCreateTool() {
        Tool.Function.Property blockedByProp = new Tool.Function.Property();
        blockedByProp.setType("array");
        blockedByProp.setItems(stringProp("Task ID that must complete first"));
        blockedByProp.setDescription("Optional list of shared task IDs that must complete before this task becomes ready.");

        Tool.Function.Property scopesProp = new Tool.Function.Property();
        scopesProp.setType("array");
        scopesProp.setItems(stringProp("Workspace-relative path prefix"));
        scopesProp.setDescription("Advisory workspace-relative file/directory prefixes (no absolute paths or '..'). Omit or [] if read-only.");

        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("subject", stringProp("Concise shared task title."));
        props.put("description", stringProp("Complete task details and acceptance criteria."));
        props.put("blocked_by", blockedByProp);
        props.put("write_scopes", scopesProp);
        return buildTool(
                TOOL_TEAM_TASK_CREATE,
                "Create one unowned pending task on the shared Agent Team task board.",
                props,
                Arrays.asList("subject", "description")
        );
    }

    private static Tool buildTeamTaskListTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("status", stringProp("Optional exact status filter: pending | in_progress | completed"));
        props.put("owner", stringProp("Optional owner agent name filter; cannot be combined with unowned."));
        props.put("unowned", boolProp("Optional filter for tasks without an owner; cannot be combined with owner."));
        props.put("ready", boolProp("Optional readiness filter (true = pending with all dependencies completed)."));
        props.put("cursor", intProp("Zero-based offset (default 0)."));
        props.put("limit", intProp("Rows to return, 1 through 100 (default 50)."));
        return buildTool(
                TOOL_TEAM_TASK_LIST,
                "List shared Team tasks, including readiness, owner, revision, blockers, and write-scope overlap warnings.",
                props,
                Collections.<String>emptyList()
        );
    }

    private static Tool buildTeamTaskGetTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("task_id", stringProp("Shared task ID (e.g. 'task-1')."));
        return buildTool(
                TOOL_TEAM_TASK_GET,
                "Read the complete latest value of one shared Team task before claiming, editing, or completing it.",
                props,
                Collections.singletonList("task_id")
        );
    }

    private static Tool buildTeamTaskUpdateTool() {
        Tool.Function.Property blockedByProp = new Tool.Function.Property();
        blockedByProp.setType("array");
        blockedByProp.setItems(stringProp("Task ID"));
        blockedByProp.setDescription("Complete replacement blocker list when action='set_dependencies'.");

        Tool.Function.Property scopesProp = new Tool.Function.Property();
        scopesProp.setType("array");
        scopesProp.setItems(stringProp("Workspace-relative path prefix"));
        scopesProp.setDescription("Replacement workspace-relative write scopes when action='edit'. Omit to keep current; [] clears.");

        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("task_id", stringProp("Shared task ID."));
        props.put("expected_revision", intProp("Current task revision used as optimistic CAS precondition."));
        props.put("action", stringProp("Transition: claim | release | edit | set_dependencies | complete | reopen | reassign | delete"));
        props.put("subject", stringProp("Replacement title for edit."));
        props.put("description", stringProp("Replacement details for edit."));
        props.put("blocked_by", blockedByProp);
        props.put("write_scopes", scopesProp);
        props.put("owner", stringProp("Agent name (e.g. 'lead' or teammate name from list_agents) for reassign; omit to unassign."));
        return buildTool(
                TOOL_TEAM_TASK_UPDATE,
                "Compare-and-set a shared Team task action using the latest revision from team_task_get or team_task_list.",
                props,
                Arrays.asList("task_id", "expected_revision", "action")
        );
    }

    private static Tool buildRuntimeInspectTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("section", stringProp("Optional section: all | mode | tools | skills | plugins | jobs | settings | runtimes"));
        return buildTool(
                TOOL_RUNTIME_INSPECT,
                "Read-only introspection of the live AI4J runtime (active preset, plan mode, tools, skills, plugins, background jobs, settings, and runtime instances).",
                props,
                Collections.<String>emptyList()
        );
    }

    private static Tool buildPluginManagerTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("action", stringProp("list | enable | disable | reload | install"));
        props.put("id", stringProp("Plugin ID for enable/disable/reload"));
        props.put("source", stringProp("Marketplace catalog ID, local path, or GitHub URL when action='install'"));
        return buildTool(
                TOOL_PLUGIN_MANAGER,
                "Inspect, enable, disable, reload, or install Cordis plugins dynamically without restarting the session.",
                props,
                Collections.singletonList("action")
        );
    }

    private static Tool buildPluginCreateTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("id", stringProp("Kebab-case global plugin id, e.g. 'maven-dep-check'"));
        props.put("name", stringProp("Human-readable plugin display name"));
        props.put("description", stringProp("One-sentence summary of what the plugin adds"));
        props.put("javaSourceCode", stringProp("Optional single-file Java 8 source implementing io.github.lnyocly.ai4j.extension.Ai4jExtension (compiled live via JDK javac and loaded into Cordis)"));
        props.put("javaClassName", stringProp("Public class name in javaSourceCode, e.g. 'MavenDepCheckExtension'"));
        props.put("tuiSlotCode", stringProp("Optional SolidJS/OpenTUI TSX default-export component rendered live inside TUI Sidebar EXTENSION SLOT"));
        props.put("guiSlotCode", stringProp("Optional ES Module (export default function register(ctx)) that registers GUI slots (sidebar.nav, main.panel, rightbar.tab, composer.dock, settings.section) into ai4j-desktop"));
        props.put("skillMarkdown", stringProp("Optional SKILL.md guidance content loaded on demand via skill(name)"));
        props.put("commandName", stringProp("Optional custom slash command name without leading '/', e.g. 'dep-check'"));
        props.put("commandPrompt", stringProp("Optional prompt template executed when the user runs /<commandName>"));
        return buildTool(
                TOOL_PLUGIN_CREATE,
                "Creator Mode tool: write, compile (JDK live javac), validate, and hot-load a global Cordis plugin (~/.ai4j/plugins/<id>/) with Java tools, slash commands, Skills, TUI slots, and/or GUI slot bundles.",
                props,
                Arrays.asList("id", "name", "description")
        );
    }

    private static Tool buildRunCodeTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("language", stringProp("Script language: 'python' (default) or 'javascript'"));
        props.put("code", stringProp("Self-contained script that uses pre-imported `tools` (`tools.list_tools()`, `tools.call(name, args)`, `tools.call_many([(name, args), ...])`) to batch-orchestrate tools, filter/aggregate intermediate data locally, and print only the concise final summary."));
        props.put("timeoutSeconds", intProp("Optional timeout in seconds (default 30, max 120)"));
        return buildTool(
                TOOL_RUN_CODE,
                "Programmatic Tool Calling (PTC) sandbox runner: execute a Python or JavaScript script with live `tools.call(name, args)` / `tools.call_many(...)` access to all workspace, plugin, and MCP tools in a single turn without polluting context.",
                props,
                Collections.singletonList("code")
        );
    }

    private String executeMcpListTools(AgentToolCall call) {
        if (callbacks == null) {
            return CliJson.toJson(Collections.<String, Object>singletonMap("tools", Collections.emptyList()));
        }
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String server = args == null ? null : CliJson.getString(args, "server");
        String query = args == null ? null : CliJson.getString(args, "query");
        return CliJson.toJson(callbacks.listMcpGatewayTools(server, query));
    }

    private String executeMcpCall(AgentToolCall call) throws Exception {
        if (callbacks == null) {
            throw new IllegalStateException("MCP Gateway callback is unavailable");
        }
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String server = args == null ? null : CliJson.getString(args, "server");
        String tool = args == null ? null : CliJson.getString(args, "tool");
        if (tool == null || tool.trim().isEmpty()) {
            throw new IllegalArgumentException("tool is required for mcp_call");
        }
        Object toolArgs = Collections.<String, Object>emptyMap();
        if (args != null && args.has("arguments") && !args.get("arguments").isNull()) {
            JsonNode a = args.get("arguments");
            if (a.isObject()) {
                toolArgs = CliJson.toPlainMap((ObjectNode) a);
            } else if (a.isTextual()) {
                String raw = a.asText().trim();
                if (!raw.isEmpty()) {
                    ObjectNode parsedObj = CliJson.parseObjectOrNull(raw);
                    toolArgs = parsedObj != null ? CliJson.toPlainMap(parsedObj) : raw;
                }
            }
        }
        return callbacks.callMcpGatewayTool(server, tool.trim(), toolArgs);
    }

    private static Tool buildMcpListToolsTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("server", stringProp("Optional MCP server name to filter by (e.g. 'fetch', 'github'). Omit to list all connected MCP servers and their tools."));
        props.put("query", stringProp("Optional keyword filter matched against tool name, description, or server name."));
        return buildTool(
                TOOL_MCP_LIST_TOOLS,
                "Cache-preserving MCP Gateway discovery: list currently enabled & connected MCP servers and inspect their tool schemas on demand without polluting the static tool prompt.",
                props,
                Collections.<String>emptyList()
        );
    }

    private static Tool buildMcpCallTool() {
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("server", stringProp("Target MCP server name from mcp_list_tools (recommended for disambiguation)."));
        props.put("tool", stringProp("Exact MCP tool name returned by mcp_list_tools."));
        Tool.Function.Property argsProp = new Tool.Function.Property();
        argsProp.setType("object");
        argsProp.setDescription("JSON arguments object matching the tool's parameter schema from mcp_list_tools.");
        props.put("arguments", argsProp);
        return buildTool(
                TOOL_MCP_CALL,
                "Cache-preserving MCP Gateway invoker: call a tool on any enabled & connected MCP server discovered via mcp_list_tools.",
                props,
                Arrays.asList("server", "tool")
        );
    }

    private static Tool buildTool(String name,
                                  String description,
                                  Map<String, Tool.Function.Property> props,
                                  List<String> required) {
        Tool.Function.Parameter param = new Tool.Function.Parameter("object", props, required);
        Tool.Function fn = new Tool.Function(name, description, param);
        return new Tool("function", fn);
    }

    private static Tool.Function.Property stringProp(String description) {
        Tool.Function.Property prop = new Tool.Function.Property();
        prop.setType("string");
        prop.setDescription(description);
        return prop;
    }

    private static Tool.Function.Property intProp(String description) {
        Tool.Function.Property prop = new Tool.Function.Property();
        prop.setType("integer");
        prop.setDescription(description);
        return prop;
    }

    private static Tool.Function.Property boolProp(String description) {
        Tool.Function.Property prop = new Tool.Function.Property();
        prop.setType("boolean");
        prop.setDescription(description);
        return prop;
    }
}
