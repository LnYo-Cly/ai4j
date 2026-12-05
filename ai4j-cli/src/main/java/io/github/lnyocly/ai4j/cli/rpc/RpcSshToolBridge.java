package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.CliJson;

/**
 * Bridges local coding tool invocations ({@code bash}, {@code read}, {@code write},
 * {@code apply_patch}, {@code grep}) onto a remote SSH workspace target.
 */
final class RpcSshToolBridge {

    private RpcSshToolBridge() {
    }

    static boolean isSupportedTool(String toolName) {
        return "bash".equals(toolName)
                || "read".equals(toolName)
                || "write".equals(toolName)
                || "apply_patch".equals(toolName)
                || "grep".equals(toolName);
    }

    static ToolExecutor maybeCreate(final WorkspaceProvisioningService.SshConfig sshTarget, String toolName) {
        if (sshTarget == null || toolName == null) {
            return null;
        }
        if ("bash".equals(toolName)) {
            return new ToolExecutor() {
                @Override
                public String execute(AgentToolCall call) throws Exception {
                    ObjectNode args = call == null ? null : CliJson.parseObjectOrNull(call.getArguments());
                    String command = args == null ? null : CliJson.getString(args, "command");
                    String cwd = args == null ? null : CliJson.getString(args, "cwd");
                    return WorkspaceProvisioningService.executeRemoteBashCommand(sshTarget, command, cwd);
                }
            };
        }
        if ("read".equals(toolName)) {
            return new ToolExecutor() {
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
        }
        if ("write".equals(toolName)) {
            return new ToolExecutor() {
                @Override
                public String execute(AgentToolCall call) throws Exception {
                    ObjectNode args = call == null ? null : CliJson.parseObjectOrNull(call.getArguments());
                    String path = args == null ? null : CliJson.getString(args, "path");
                    String content = args == null ? "" : CliJson.getString(args, "content");
                    return WorkspaceProvisioningService.writeRemoteFile(sshTarget, path, content);
                }
            };
        }
        if ("apply_patch".equals(toolName)) {
            return new ToolExecutor() {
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
        if ("grep".equals(toolName)) {
            return new ToolExecutor() {
                @Override
                public String execute(AgentToolCall call) throws Exception {
                    ObjectNode args = call == null ? null : CliJson.parseObjectOrNull(call.getArguments());
                    String pattern = args == null ? null : CliJson.getString(args, "pattern");
                    String path = args == null ? null : CliJson.getString(args, "path");
                    String glob = args == null ? null : CliJson.getString(args, "glob");
                    if ((glob == null || glob.trim().isEmpty()) && args != null) {
                        glob = CliJson.getString(args, "include");
                    }
                    String type = args == null ? null : CliJson.getString(args, "type");
                    String outputMode = args == null ? null : CliJson.getString(args, "outputMode");
                    boolean caseInsensitive = args != null && args.has("caseInsensitive") && args.get("caseInsensitive").asBoolean(false);
                    boolean fixedStrings = args != null && args.has("fixedStrings") && args.get("fixedStrings").asBoolean(false);
                    int maxResults = args != null && args.has("maxResults") && args.get("maxResults").isNumber()
                            ? args.get("maxResults").asInt(100) : 100;
                    return RemoteWorkspaceGrepSupport.grepRemoteWorkspace(
                            sshTarget, pattern, path, glob, type, outputMode, caseInsensitive, fixedStrings, maxResults);
                }
            };
        }
        return null;
    }
}
