package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tool schema definitions and external MCP client configuration templates (Claude Code, Codex,
 * Cursor — both Streamable HTTP and Stdio bridge modes) for {@link KnowledgeMcpHandler}.
 */
final class KnowledgeMcpConfigSupport {

    private KnowledgeMcpConfigSupport() {
    }

    static Map<String, Object> buildClientConfigPayload(String daemonUrl,
                                                        String sessionId,
                                                        String workspacePath,
                                                        boolean authRequired) {
        String cleanSessionId = trimToNull(sessionId);
        String cleanWorkspace = trimToNull(workspacePath);
        String encodedWorkspace = cleanWorkspace == null ? null : KnowledgeMcpHandler.encodePercentUtf8(cleanWorkspace);

        StringBuilder ep = new StringBuilder(daemonUrl).append("/api/knowledge/mcp");
        boolean hasQuery = false;
        if (encodedWorkspace != null) {
            ep.append("?workspace=").append(encodedWorkspace);
            hasQuery = true;
        }
        if (cleanSessionId != null) {
            ep.append(hasQuery ? "&sessionId=" : "?sessionId=")
                    .append(KnowledgeMcpHandler.encodePercentUtf8(cleanSessionId));
        }
        String endpointUrl = ep.toString();

        List<String> stdioArgs = new ArrayList<String>();
        stdioArgs.add("kb-mcp");
        stdioArgs.add("--url");
        stdioArgs.add(daemonUrl);
        stdioArgs.add("--token-env");
        stdioArgs.add(KnowledgeMcpHandler.TOKEN_ENV_VAR);
        if (cleanWorkspace != null) {
            stdioArgs.add("--workspace");
            stdioArgs.add(cleanWorkspace);
        }
        if (cleanSessionId != null) {
            stdioArgs.add("--session-id");
            stdioArgs.add(cleanSessionId);
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("serverName", KnowledgeMcpHandler.SERVER_NAME);
        out.put("serverVersion", KnowledgeMcpHandler.SERVER_VERSION);
        out.put("protocolVersion", KnowledgeMcpHandler.DEFAULT_PROTOCOL_VERSION);
        out.put("daemonUrl", daemonUrl);
        out.put("endpointUrl", endpointUrl);
        if (cleanWorkspace != null) {
            out.put("workspace", cleanWorkspace);
        }
        if (cleanSessionId != null) {
            out.put("sessionId", cleanSessionId);
        }
        out.put("transport", Arrays.asList("http", "stdio"));
        out.put("readOnly", Boolean.TRUE);
        out.put("authRequired", Boolean.valueOf(authRequired));
        out.put("tokenHeader", "X-AI4J-Token");
        out.put("tokenEnvVar", KnowledgeMcpHandler.TOKEN_ENV_VAR);
        out.put("urlEnvVar", KnowledgeMcpHandler.URL_ENV_VAR);
        out.put("stdioCommand", "ai4j-cli");
        out.put("stdioArgs", stdioArgs);
        out.put("tools", buildToolSummaryList());
        out.put("clients", buildClientTemplates(
                daemonUrl, endpointUrl, cleanWorkspace, encodedWorkspace, cleanSessionId, stdioArgs));
        return out;
    }

    static List<Map<String, Object>> buildToolSchemas() {
        List<Map<String, Object>> tools = new ArrayList<Map<String, Object>>(7);

        Map<String, Object> listProps = new LinkedHashMap<String, Object>();
        listProps.put("scope", prop("string", "Optional dataset scope filter: PERSONAL, WORKSPACE, or REMOTE."));
        tools.add(toolSchema(KnowledgeMcpHandler.TOOL_LIST_DATASETS,
                "List readable knowledge datasets with id, name, scope, sourceType, documentCount, readOnly, and retrievalMode.",
                listProps, Collections.<String>emptyList()));

        Map<String, Object> searchProps = new LinkedHashMap<String, Object>();
        searchProps.put("query", prop("string", "Search query in natural language or keywords."));
        searchProps.put("datasetIds", arrayProp("string",
                "Optional list of dataset IDs to search. Defaults to mounted session datasets or all readable datasets."));
        searchProps.put("datasetId", prop("string",
                "Optional single dataset ID shorthand when searching one dataset (alternative to datasetIds)."));
        searchProps.put("topK", prop("integer", "Maximum number of hits to return (default 6, max 30)."));
        tools.add(toolSchema(KnowledgeMcpHandler.TOOL_SEARCH,
                "Search knowledge datasets and return ranked snippets with [S1] citation IDs and source coordinates.",
                searchProps, Collections.singletonList("query")));

        Map<String, Object> grepProps = new LinkedHashMap<String, Object>();
        grepProps.put("pattern", prop("string", "Regular expression or literal string (when fixedStrings=true) to match across normalized document lines."));
        grepProps.put("datasetIds", arrayProp("string",
                "Optional list of dataset IDs to search. Defaults to mounted session datasets or all readable local datasets."));
        grepProps.put("datasetId", prop("string",
                "Optional single dataset ID shorthand when grepping one dataset (alternative to datasetIds)."));
        grepProps.put("documentId", prop("string", "Optional document ID to restrict search to one document."));
        grepProps.put("caseInsensitive", prop("boolean", "Perform case-insensitive matching (default false)."));
        grepProps.put("fixedStrings", prop("boolean", "Treat pattern as a literal string rather than regex (default false)."));
        grepProps.put("contextLines", prop("integer", "Context lines before and after each match (0-5, default 1)."));
        Map<String, Object> outputModeProp = prop("string", "Output mode: content, files_with_matches, or count (default content).");
        outputModeProp.put("enum", Arrays.asList("content", "files_with_matches", "count"));
        grepProps.put("outputMode", outputModeProp);
        grepProps.put("maxResults", prop("integer", "Maximum matches to return (default 30, max 100)."));
        tools.add(toolSchema(KnowledgeMcpHandler.TOOL_GREP,
                "Exact or regex grep across full normalized text of knowledge documents (complements kb_search for exact symbols, error codes, and IDs).",
                grepProps, Collections.singletonList("pattern")));

        Map<String, Object> docProps = new LinkedHashMap<String, Object>();
        docProps.put("datasetId", prop("string", "Dataset ID containing the document."));
        docProps.put("documentId", prop("string", "Document ID to read."));
        docProps.put("offset", prop("integer", "Character offset to start reading from (default 0)."));
        docProps.put("maxChars", prop("integer", "Maximum characters to return per call (default 12000, max 100000)."));
        tools.add(toolSchema(KnowledgeMcpHandler.TOOL_GET_DOCUMENT,
                "Read normalized metadata and text of a local/workspace knowledge document with pagination truncation safety.",
                docProps, Arrays.asList("datasetId", "documentId")));

        Map<String, Object> chunkProps = new LinkedHashMap<String, Object>();
        chunkProps.put("datasetId", prop("string", "Dataset ID containing the chunk."));
        chunkProps.put("documentId", prop("string", "Document ID containing the chunk."));
        chunkProps.put("chunkId", prop("string", "Target chunk ID returned by kb_search or kb_get_document."));
        chunkProps.put("neighborRadius", prop("integer", "Adjacent chunk count before and after target chunk (default 1, max 5)."));
        tools.add(toolSchema(KnowledgeMcpHandler.TOOL_GET_CHUNK,
                "Read a specific chunk with startOffset/endOffset coordinates, metadata, and adjacent neighbor chunks.",
                chunkProps, Arrays.asList("datasetId", "documentId", "chunkId")));

        tools.addAll(KnowledgeMcpWikiTools.buildWikiToolSchemas());
        return tools;
    }

    private static List<Map<String, Object>> buildToolSummaryList() {
        List<Map<String, Object>> summaries = new ArrayList<Map<String, Object>>(7);
        for (Map<String, Object> schema : buildToolSchemas()) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("name", schema.get("name"));
            item.put("description", schema.get("description"));
            item.put("readOnly", Boolean.TRUE);
            summaries.add(item);
        }
        return summaries;
    }

    private static Map<String, Object> buildClientTemplates(String daemonUrl,
                                                            String endpointUrl,
                                                            String workspacePath,
                                                            String encodedWorkspace,
                                                            String sessionId,
                                                            List<String> stdioArgs) {
        String tokenVar = KnowledgeMcpHandler.TOKEN_ENV_VAR;
        String urlVar = KnowledgeMcpHandler.URL_ENV_VAR;
        String serverName = KnowledgeMcpHandler.SERVER_NAME;

        Map<String, String> httpHeaders = new LinkedHashMap<String, String>();
        httpHeaders.put("X-AI4J-Token", "${" + tokenVar + "}");
        if (encodedWorkspace != null) {
            httpHeaders.put("X-AI4J-Workspace-Utf8", encodedWorkspace);
        }
        if (sessionId != null) {
            httpHeaders.put("X-AI4J-Session-Id", sessionId);
        }

        Map<String, Object> httpEntry = new LinkedHashMap<String, Object>();
        httpEntry.put("type", "http");
        httpEntry.put("url", endpointUrl);
        httpEntry.put("headers", httpHeaders);

        Map<String, String> stdioEnv = new LinkedHashMap<String, String>();
        stdioEnv.put(urlVar, daemonUrl);
        stdioEnv.put(tokenVar, "${" + tokenVar + "}");

        Map<String, Object> stdioEntry = new LinkedHashMap<String, Object>();
        stdioEntry.put("command", "ai4j-cli");
        stdioEntry.put("args", stdioArgs);
        stdioEntry.put("env", stdioEnv);

        Map<String, Object> httpMcpServers = new LinkedHashMap<String, Object>();
        httpMcpServers.put("mcpServers", Collections.singletonMap(serverName, httpEntry));

        Map<String, Object> stdioMcpServers = new LinkedHashMap<String, Object>();
        stdioMcpServers.put("mcpServers", Collections.singletonMap(serverName, stdioEntry));

        StringBuilder claudeHttpCmd = new StringBuilder();
        claudeHttpCmd.append("claude mcp add --transport http ").append(serverName)
                .append(" \"").append(escapeDoubleQuoted(endpointUrl)).append("\"")
                .append(" --header \"X-AI4J-Token: ${").append(tokenVar).append("}\"");
        if (encodedWorkspace != null) {
            claudeHttpCmd.append(" --header \"X-AI4J-Workspace-Utf8: ").append(encodedWorkspace).append("\"");
        }
        if (sessionId != null) {
            claudeHttpCmd.append(" --header \"X-AI4J-Session-Id: ")
                    .append(escapeDoubleQuoted(sessionId)).append("\"");
        }
        Map<String, Object> claudeHttp = new LinkedHashMap<String, Object>();
        claudeHttp.put("cliCommand", claudeHttpCmd.toString());
        claudeHttp.put("config", httpMcpServers);

        StringBuilder claudeStdioCmd = new StringBuilder();
        claudeStdioCmd.append("claude mcp add --transport stdio ").append(serverName)
                .append(" -- ai4j-cli kb-mcp --url ").append(daemonUrl)
                .append(" --token-env ").append(tokenVar);
        if (workspacePath != null) {
            claudeStdioCmd.append(" --workspace \"").append(escapeDoubleQuoted(workspacePath)).append("\"");
        }
        if (sessionId != null) {
            claudeStdioCmd.append(" --session-id \"").append(escapeDoubleQuoted(sessionId)).append("\"");
        }
        Map<String, Object> claudeStdio = new LinkedHashMap<String, Object>();
        claudeStdio.put("cliCommand", claudeStdioCmd.toString());
        claudeStdio.put("config", stdioMcpServers);

        Map<String, Object> claudeCode = new LinkedHashMap<String, Object>();
        claudeCode.put("http", claudeHttp);
        claudeCode.put("stdio", claudeStdio);

        Map<String, String> codexStaticHeaders = new LinkedHashMap<String, String>();
        StringBuilder codexHttpHeaders = new StringBuilder();
        if (encodedWorkspace != null) {
            codexStaticHeaders.put("X-AI4J-Workspace-Utf8", encodedWorkspace);
            codexHttpHeaders.append("\"X-AI4J-Workspace-Utf8\" = \"").append(encodedWorkspace).append("\"");
        }
        if (sessionId != null) {
            codexStaticHeaders.put("X-AI4J-Session-Id", sessionId);
            if (codexHttpHeaders.length() > 0) {
                codexHttpHeaders.append(", ");
            }
            codexHttpHeaders.append("\"X-AI4J-Session-Id\" = \"").append(escapeTomlString(sessionId)).append("\"");
        }
        StringBuilder codexHttpTomlBuilder = new StringBuilder();
        codexHttpTomlBuilder.append("[mcp_servers.").append(serverName).append("]\n")
                .append("url = \"").append(escapeTomlString(endpointUrl)).append("\"\n")
                .append("bearer_token_env_var = \"").append(tokenVar).append("\"\n");
        if (codexHttpHeaders.length() > 0) {
            codexHttpTomlBuilder.append("http_headers = { ").append(codexHttpHeaders.toString()).append(" }\n");
        }
        String codexHttpToml = codexHttpTomlBuilder.toString();

        Map<String, Object> codexHttpEntry = new LinkedHashMap<String, Object>();
        codexHttpEntry.put("url", endpointUrl);
        codexHttpEntry.put("bearer_token_env_var", tokenVar);
        if (!codexStaticHeaders.isEmpty()) {
            codexHttpEntry.put("http_headers", codexStaticHeaders);
        }
        Map<String, Object> codexHttpConfig = Collections.<String, Object>singletonMap(
                "mcp_servers", Collections.singletonMap(serverName, codexHttpEntry));

        StringBuilder codexArgs = new StringBuilder();
        for (int i = 0; i < stdioArgs.size(); i++) {
            if (i > 0) {
                codexArgs.append(", ");
            }
            codexArgs.append('"').append(escapeTomlString(stdioArgs.get(i))).append('"');
        }
        String codexStdioToml = "[mcp_servers." + serverName + "]\n"
                + "command = \"ai4j-cli\"\n"
                + "args = [" + codexArgs.toString() + "]\n"
                + "env = { \"" + urlVar + "\" = \"" + escapeTomlString(daemonUrl) + "\" }\n"
                + "env_vars = [\"" + tokenVar + "\"]\n";

        Map<String, Object> codexStdioEntry = new LinkedHashMap<String, Object>();
        codexStdioEntry.put("command", "ai4j-cli");
        codexStdioEntry.put("args", stdioArgs);
        codexStdioEntry.put("env", Collections.singletonMap(urlVar, daemonUrl));
        codexStdioEntry.put("env_vars", Collections.singletonList(tokenVar));
        Map<String, Object> codexStdioConfig = Collections.<String, Object>singletonMap(
                "mcp_servers", Collections.singletonMap(serverName, codexStdioEntry));

        Map<String, Object> codexHttp = new LinkedHashMap<String, Object>();
        codexHttp.put("toml", codexHttpToml);
        codexHttp.put("config", codexHttpConfig);
        Map<String, Object> codexStdio = new LinkedHashMap<String, Object>();
        codexStdio.put("toml", codexStdioToml);
        codexStdio.put("config", codexStdioConfig);
        Map<String, Object> codex = new LinkedHashMap<String, Object>();
        codex.put("http", codexHttp);
        codex.put("stdio", codexStdio);

        Map<String, String> cursorHttpHeaders = new LinkedHashMap<String, String>();
        cursorHttpHeaders.put("X-AI4J-Token", "${env:" + tokenVar + "}");
        if (encodedWorkspace != null) {
            cursorHttpHeaders.put("X-AI4J-Workspace-Utf8", encodedWorkspace);
        }
        if (sessionId != null) {
            cursorHttpHeaders.put("X-AI4J-Session-Id", sessionId);
        }
        Map<String, Object> cursorHttpEntry = new LinkedHashMap<String, Object>();
        cursorHttpEntry.put("type", "http");
        cursorHttpEntry.put("url", endpointUrl);
        cursorHttpEntry.put("headers", cursorHttpHeaders);
        Map<String, Object> cursorHttpMcpServers = Collections.<String, Object>singletonMap(
                "mcpServers", Collections.singletonMap(serverName, cursorHttpEntry));

        Map<String, String> cursorStdioEnv = new LinkedHashMap<String, String>();
        cursorStdioEnv.put(urlVar, daemonUrl);
        cursorStdioEnv.put(tokenVar, "${env:" + tokenVar + "}");
        Map<String, Object> cursorStdioEntry = new LinkedHashMap<String, Object>();
        cursorStdioEntry.put("command", "ai4j-cli");
        cursorStdioEntry.put("args", stdioArgs);
        cursorStdioEntry.put("env", cursorStdioEnv);
        Map<String, Object> cursorStdioMcpServers = Collections.<String, Object>singletonMap(
                "mcpServers", Collections.singletonMap(serverName, cursorStdioEntry));

        Map<String, Object> cursor = new LinkedHashMap<String, Object>();
        cursor.put("http", Collections.singletonMap("config", cursorHttpMcpServers));
        cursor.put("stdio", Collections.singletonMap("config", cursorStdioMcpServers));

        Map<String, Object> clients = new LinkedHashMap<String, Object>();
        clients.put("claudeCode", claudeCode);
        clients.put("codex", codex);
        clients.put("cursor", cursor);
        return clients;
    }

    private static String trimToNull(String v) {
        if (v == null) {
            return null;
        }
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private static String escapeTomlString(String v) {
        if (v == null) {
            return "";
        }
        return v.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String escapeDoubleQuoted(String v) {
        if (v == null) {
            return "";
        }
        return v.replace("\"", "\\\"");
    }

    private static Map<String, Object> toolSchema(String name,
                                                  String description,
                                                  Map<String, Object> properties,
                                                  List<String> required) {
        Map<String, Object> inputSchema = new LinkedHashMap<String, Object>();
        inputSchema.put("type", "object");
        inputSchema.put("properties", properties);
        inputSchema.put("required", required);
        inputSchema.put("additionalProperties", Boolean.FALSE);

        Map<String, Object> annotations = new LinkedHashMap<String, Object>();
        annotations.put("readOnlyHint", Boolean.TRUE);
        annotations.put("destructiveHint", Boolean.FALSE);
        annotations.put("idempotentHint", Boolean.TRUE);
        annotations.put("openWorldHint", Boolean.FALSE);

        Map<String, Object> tool = new LinkedHashMap<String, Object>();
        tool.put("name", name);
        tool.put("description", description);
        tool.put("inputSchema", inputSchema);
        tool.put("annotations", annotations);
        return tool;
    }

    private static Map<String, Object> prop(String type, String description) {
        Map<String, Object> p = new LinkedHashMap<String, Object>();
        p.put("type", type);
        p.put("description", description);
        return p;
    }

    private static Map<String, Object> arrayProp(String itemType, String description) {
        Map<String, Object> p = new LinkedHashMap<String, Object>();
        p.put("type", "array");
        p.put("items", Collections.singletonMap("type", itemType));
        p.put("description", description);
        return p;
    }
}
