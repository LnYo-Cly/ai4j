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
                                                        boolean authRequired) {
        String endpointUrl = daemonUrl + "/api/knowledge/mcp";
        List<String> stdioArgs = Arrays.asList(
                "kb-mcp", "--url", daemonUrl, "--token-env", KnowledgeMcpHandler.TOKEN_ENV_VAR);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("serverName", KnowledgeMcpHandler.SERVER_NAME);
        out.put("serverVersion", KnowledgeMcpHandler.SERVER_VERSION);
        out.put("protocolVersion", KnowledgeMcpHandler.DEFAULT_PROTOCOL_VERSION);
        out.put("daemonUrl", daemonUrl);
        out.put("endpointUrl", endpointUrl);
        if (sessionId != null && !sessionId.trim().isEmpty()) {
            out.put("sessionId", sessionId.trim());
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
        out.put("clients", buildClientTemplates(daemonUrl, endpointUrl, stdioArgs));
        return out;
    }

    static List<Map<String, Object>> buildToolSchemas() {
        List<Map<String, Object>> tools = new ArrayList<Map<String, Object>>(4);

        Map<String, Object> listProps = new LinkedHashMap<String, Object>();
        listProps.put("scope", prop("string", "Optional dataset scope filter: PERSONAL, WORKSPACE, or REMOTE."));
        tools.add(toolSchema(KnowledgeMcpHandler.TOOL_LIST_DATASETS,
                "List readable knowledge datasets with id, name, scope, sourceType, documentCount, readOnly, and retrievalMode.",
                listProps, Collections.<String>emptyList()));

        Map<String, Object> searchProps = new LinkedHashMap<String, Object>();
        searchProps.put("query", prop("string", "Search query in natural language or keywords."));
        searchProps.put("datasetIds", arrayProp("string",
                "Optional list of dataset IDs to search. Defaults to mounted session datasets or all readable datasets."));
        searchProps.put("topK", prop("integer", "Maximum number of hits to return (default 6, max 30)."));
        tools.add(toolSchema(KnowledgeMcpHandler.TOOL_SEARCH,
                "Search knowledge datasets and return ranked snippets with [S1] citation IDs and source coordinates.",
                searchProps, Collections.singletonList("query")));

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

        return tools;
    }

    private static List<Map<String, Object>> buildToolSummaryList() {
        List<Map<String, Object>> summaries = new ArrayList<Map<String, Object>>(4);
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
                                                            List<String> stdioArgs) {
        String tokenVar = KnowledgeMcpHandler.TOKEN_ENV_VAR;
        String urlVar = KnowledgeMcpHandler.URL_ENV_VAR;
        String serverName = KnowledgeMcpHandler.SERVER_NAME;

        Map<String, String> httpHeaders = new LinkedHashMap<String, String>();
        httpHeaders.put("X-AI4J-Token", "${" + tokenVar + "}");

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

        Map<String, Object> claudeHttp = new LinkedHashMap<String, Object>();
        claudeHttp.put("cliCommand", "claude mcp add --transport http " + serverName + " " + endpointUrl
                + " --header \"X-AI4J-Token: ${" + tokenVar + "}\"");
        claudeHttp.put("config", httpMcpServers);

        Map<String, Object> claudeStdio = new LinkedHashMap<String, Object>();
        claudeStdio.put("cliCommand", "claude mcp add --transport stdio " + serverName
                + " -- ai4j-cli kb-mcp --url " + daemonUrl + " --token-env " + tokenVar);
        claudeStdio.put("config", stdioMcpServers);

        Map<String, Object> claudeCode = new LinkedHashMap<String, Object>();
        claudeCode.put("http", claudeHttp);
        claudeCode.put("stdio", claudeStdio);

        String codexHttpToml = "[mcp_servers." + serverName + "]\n"
                + "url = \"" + endpointUrl + "\"\n"
                + "http_headers = { \"X-AI4J-Token\" = \"${" + tokenVar + "}\" }\n";
        String codexStdioToml = "[mcp_servers." + serverName + "]\n"
                + "command = \"ai4j-cli\"\n"
                + "args = [\"kb-mcp\", \"--url\", \"" + daemonUrl + "\", \"--token-env\", \"" + tokenVar + "\"]\n"
                + "env = { \"" + urlVar + "\" = \"" + daemonUrl + "\", \"" + tokenVar + "\" = \"${" + tokenVar + "}\" }\n";

        Map<String, Object> codexHttp = new LinkedHashMap<String, Object>();
        codexHttp.put("toml", codexHttpToml);
        codexHttp.put("config", httpMcpServers);
        Map<String, Object> codexStdio = new LinkedHashMap<String, Object>();
        codexStdio.put("toml", codexStdioToml);
        codexStdio.put("config", stdioMcpServers);
        Map<String, Object> codex = new LinkedHashMap<String, Object>();
        codex.put("http", codexHttp);
        codex.put("stdio", codexStdio);

        Map<String, Object> cursor = new LinkedHashMap<String, Object>();
        cursor.put("http", Collections.singletonMap("config", httpMcpServers));
        cursor.put("stdio", Collections.singletonMap("config", stdioMcpServers));

        Map<String, Object> clients = new LinkedHashMap<String, Object>();
        clients.put("claudeCode", claudeCode);
        clients.put("codex", codex);
        clients.put("cursor", cursor);
        return clients;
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
