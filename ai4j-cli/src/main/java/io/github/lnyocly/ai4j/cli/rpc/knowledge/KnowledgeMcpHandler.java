package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.rag.KnowledgeGrepDataSource;
import io.github.lnyocly.ai4j.agent.rag.KnowledgeGrepTool;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Local read-only Streamable HTTP JSON-RPC 2.0 MCP handler for AI4J Studio Knowledge Base.
 *
 * <p>Mounted on {@code POST /api/knowledge/mcp} and {@code GET /api/knowledge/mcp/config} inside
 * {@code Ai4jHttpDaemonServer} (zero extra ports, zero extra third-party dependencies, inheriting
 * existing Daemon Token 401 authentication).</p>
 *
 * <p>Strictly exposes 4 read-only retrieval tools ({@code kb_list_datasets}, {@code kb_search},
 * {@code kb_get_document}, {@code kb_get_chunk}) and rejects any unknown or mutating tool call
 * with standard JSON-RPC {@code -32601} errors.</p>
 */
public final class KnowledgeMcpHandler {

    public static final String SERVER_NAME = "ai4j-knowledge";
    public static final String SERVER_VERSION = "2.8.2";
    public static final String DEFAULT_PROTOCOL_VERSION = "2025-03-26";
    public static final String HEADER_SESSION_ID = "x-ai4j-session-id";
    public static final String TOKEN_ENV_VAR = "AI4J_DAEMON_TOKEN";
    public static final String URL_ENV_VAR = "AI4J_DAEMON_URL";

    public static final String TOOL_LIST_DATASETS = "kb_list_datasets";
    public static final String TOOL_SEARCH = "kb_search";
    public static final String TOOL_GREP = "kb_grep";
    public static final String TOOL_GET_DOCUMENT = "kb_get_document";
    public static final String TOOL_GET_CHUNK = "kb_get_chunk";

    private static final int JSONRPC_PARSE_ERROR = -32700;
    private static final int JSONRPC_INVALID_REQUEST = -32600;
    private static final int JSONRPC_METHOD_NOT_FOUND = -32601;
    private static final int JSONRPC_INVALID_PARAMS = -32602;
    private static final int JSONRPC_INTERNAL_ERROR = -32603;

    private static final int DEFAULT_TOP_K = 6;
    private static final int MAX_TOP_K = 30;
    private static final int DEFAULT_MAX_CHARS = 12000;
    private static final int MIN_MAX_CHARS = 200;
    private static final int MAX_MAX_CHARS = 100000;
    private static final int DEFAULT_NEIGHBOR_RADIUS = 1;
    private static final int MAX_NEIGHBOR_RADIUS = 5;

    private KnowledgeMcpHandler() {
    }

    public static String normalizeLoopbackUrl(String host, int port) {
        if (port <= 0) {
            return null;
        }
        String h = host == null ? "" : host.trim();
        if (h.isEmpty() || "0.0.0.0".equals(h) || "::".equals(h) || "[::]".equals(h) || "::0".equals(h)) {
            h = "127.0.0.1";
        }
        return "http://" + h + ":" + port;
    }

    /**
     * RFC 3986 UTF-8 percent-encoding compatible with both URL query decoding and
     * {@code DaemonWorkspaceSupport.decodePercentHeader} ({@code X-AI4J-Workspace-Utf8}),
     * encoding spaces as {@code %20} so {@code +} preservation in header decoding never
     * corrupts paths containing spaces or non-ASCII characters.
     */
    public static String encodePercentUtf8(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException ignored) {
            return value;
        }
    }

    public static void handleJsonRpc(ObjectNode request,
                                     Map<String, String> query,
                                     Map<String, String> headers,
                                     KnowledgeBaseService knowledgeService,
                                     KnowledgeSessionBinder sessionBinder,
                                     KnowledgeHttpRoutes.HttpResponder responder) throws IOException {
        if (request == null) {
            responder.writeJson(200, "OK", jsonRpcError(null, JSONRPC_PARSE_ERROR,
                    "Parse error: request body must be a valid JSON-RPC 2.0 object"));
            return;
        }
        JsonNode idNode = request.has("id") && !request.get("id").isNull() ? request.get("id") : null;
        String method = CliJson.getString(request, "method");
        if (isBlank(method)) {
            responder.writeJson(200, "OK", jsonRpcError(idNode, JSONRPC_INVALID_REQUEST,
                    "Invalid Request: 'method' is required"));
            return;
        }
        String m = method.trim();
        ObjectNode params = request.has("params") && request.get("params").isObject()
                ? (ObjectNode) request.get("params") : null;

        if ("initialize".equals(m)) {
            responder.writeJson(200, "OK", jsonRpcResult(idNode, buildInitializeResult(params)));
            return;
        }
        if ("notifications/initialized".equals(m) || m.startsWith("notifications/")) {
            if (idNode == null) {
                responder.writeBinary(202, "Accepted", "application/json; charset=UTF-8", new byte[0]);
            } else {
                responder.writeJson(200, "OK", jsonRpcResult(idNode, Collections.<String, Object>emptyMap()));
            }
            return;
        }
        if ("ping".equals(m)) {
            responder.writeJson(200, "OK", jsonRpcResult(idNode, Collections.<String, Object>emptyMap()));
            return;
        }
        if ("tools/list".equals(m)) {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("tools", KnowledgeMcpConfigSupport.buildToolSchemas());
            responder.writeJson(200, "OK", jsonRpcResult(idNode, result));
            return;
        }
        if ("tools/call".equals(m)) {
            handleToolCall(idNode, params, query, headers, knowledgeService, sessionBinder, responder);
            return;
        }

        responder.writeJson(200, "OK", jsonRpcError(idNode, JSONRPC_METHOD_NOT_FOUND,
                "Method not found: " + m));
    }

    public static Map<String, Object> buildClientConfigPayload(Map<String, String> query,
                                                               Map<String, String> headers,
                                                               KnowledgeSessionBinder sessionBinder) {
        return buildClientConfigPayload(query, headers, null, sessionBinder);
    }

    public static Map<String, Object> buildClientConfigPayload(Map<String, String> query,
                                                               Map<String, String> headers,
                                                               KnowledgeBaseService knowledgeService,
                                                               KnowledgeSessionBinder sessionBinder) {
        String daemonUrl = sessionBinder == null ? null : sessionBinder.resolveLocalDaemonUrl();
        if (isBlank(daemonUrl)) {
            String hostHeader = headers == null ? null : headers.get("host");
            daemonUrl = !isBlank(hostHeader) ? ("http://" + hostHeader.trim()) : "http://127.0.0.1:41234";
        }
        String sessionId = resolveSessionId(query, headers);
        String workspacePath = resolveOwningWorkspacePath(knowledgeService, sessionBinder);
        boolean authRequired = sessionBinder != null && sessionBinder.isLocalDaemonAuthRequired();
        return KnowledgeMcpConfigSupport.buildClientConfigPayload(daemonUrl, sessionId, workspacePath, authRequired);
    }

    private static String resolveOwningWorkspacePath(KnowledgeBaseService knowledgeService,
                                                     KnowledgeSessionBinder sessionBinder) {
        if (knowledgeService != null && knowledgeService.getStorage() != null) {
            Path wsPath = knowledgeService.getStorage().getWorkspacePath();
            if (wsPath != null) {
                return wsPath.toString();
            }
        }
        return sessionBinder == null ? null : sessionBinder.resolveWorkspacePath();
    }

    private static void handleToolCall(JsonNode idNode,
                                       ObjectNode params,
                                       Map<String, String> query,
                                       Map<String, String> headers,
                                       KnowledgeBaseService knowledgeService,
                                       KnowledgeSessionBinder sessionBinder,
                                       KnowledgeHttpRoutes.HttpResponder responder) throws IOException {
        if (params == null) {
            responder.writeJson(200, "OK", jsonRpcError(idNode, JSONRPC_INVALID_PARAMS,
                    "Invalid params: tools/call requires an object params payload"));
            return;
        }
        String toolName = CliJson.getString(params, "name");
        if (isBlank(toolName)) {
            responder.writeJson(200, "OK", jsonRpcError(idNode, JSONRPC_INVALID_PARAMS,
                    "Invalid params: 'name' is required"));
            return;
        }
        ObjectNode args = params.has("arguments") && params.get("arguments").isObject()
                ? (ObjectNode) params.get("arguments") : CliJson.newObject();
        String sessionId = resolveSessionId(query, headers);

        try {
            Map<String, Object> toolResult;
            if (TOOL_LIST_DATASETS.equals(toolName)) {
                toolResult = executeListDatasets(args, sessionId, knowledgeService, sessionBinder);
            } else if (TOOL_SEARCH.equals(toolName)) {
                toolResult = executeSearch(args, sessionId, knowledgeService, sessionBinder);
            } else if (TOOL_GREP.equals(toolName)) {
                toolResult = executeGrep(args, sessionId, knowledgeService, sessionBinder);
            } else if (TOOL_GET_DOCUMENT.equals(toolName)) {
                toolResult = executeGetDocument(args, knowledgeService);
            } else if (TOOL_GET_CHUNK.equals(toolName)) {
                toolResult = executeGetChunk(args, knowledgeService);
            } else {
                responder.writeJson(200, "OK", jsonRpcError(idNode, JSONRPC_METHOD_NOT_FOUND,
                        "Method not found: tool '" + toolName
                                + "' is not exposed on this read-only knowledge MCP server"));
                return;
            }
            responder.writeJson(200, "OK", jsonRpcResult(idNode, toolResult));
        } catch (InvalidParamsException ex) {
            responder.writeJson(200, "OK", jsonRpcError(idNode, JSONRPC_INVALID_PARAMS, ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            responder.writeJson(200, "OK", jsonRpcError(idNode, JSONRPC_INVALID_PARAMS, ex.getMessage()));
        } catch (Exception ex) {
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            responder.writeJson(200, "OK", jsonRpcError(idNode, JSONRPC_INTERNAL_ERROR,
                    "Tool execution failed: " + msg));
        }
    }

    private static Map<String, Object> executeListDatasets(ObjectNode args,
                                                           String sessionId,
                                                           KnowledgeBaseService knowledgeService,
                                                           KnowledgeSessionBinder sessionBinder) {
        String scopeRaw = CliJson.getString(args, "scope");
        KnowledgeDatasetModels.DatasetScope scopeFilter = null;
        if (!isBlank(scopeRaw)) {
            try {
                scopeFilter = KnowledgeDatasetModels.DatasetScope.fromValue(scopeRaw);
            } catch (IllegalArgumentException ex) {
                throw new InvalidParamsException("Invalid scope: " + scopeRaw);
            }
        }
        Set<String> mountedIds = new LinkedHashSet<String>();
        KnowledgeDatasetModels.SessionRetrievalMode sessionMode = null;
        if (sessionBinder != null && !isBlank(sessionId)) {
            KnowledgeDatasetModels.SessionMountConfig mount = sessionBinder.getMount(sessionId);
            if (mount != null) {
                sessionMode = mount.retrievalMode;
                if (mount.mountedDatasetIds != null) {
                    mountedIds.addAll(mount.mountedDatasetIds);
                }
            }
        }

        List<KnowledgeDatasetModels.DatasetView> views = knowledgeService.listDatasets(scopeFilter);
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>(views.size());
        StringBuilder text = new StringBuilder();
        text.append("Available knowledge datasets (").append(views.size()).append("):\n");
        for (KnowledgeDatasetModels.DatasetView ds : views) {
            boolean mounted = mountedIds.contains(ds.id);
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("id", ds.id);
            row.put("name", ds.name);
            row.put("description", ds.description);
            row.put("scope", ds.scope == null ? null : ds.scope.name());
            row.put("sourceType", ds.sourceType == null ? null : ds.sourceType.name());
            row.put("documentCount", Integer.valueOf(ds.documentCount));
            row.put("chunkCount", Integer.valueOf(ds.chunkCount));
            row.put("readOnly", Boolean.valueOf(ds.readOnly));
            row.put("mcpReadOnly", Boolean.TRUE);
            row.put("retrievalMode", ds.effectiveRetrievalMode);
            row.put("mounted", Boolean.valueOf(mounted));
            rows.add(row);

            text.append("- ").append(ds.id).append(" (").append(ds.name).append(")")
                    .append(" [scope=").append(ds.scope)
                    .append(", source=").append(ds.sourceType)
                    .append(", docs=").append(ds.documentCount)
                    .append(", retrieval=").append(ds.effectiveRetrievalMode)
                    .append(", readOnly=").append(ds.readOnly);
            if (mounted) {
                text.append(", mounted=true");
            }
            text.append("]\n");
        }
        if (views.isEmpty()) {
            text.append("(No knowledge datasets found.)");
        }

        Map<String, Object> structured = new LinkedHashMap<String, Object>();
        structured.put("count", Integer.valueOf(rows.size()));
        structured.put("readOnly", Boolean.TRUE);
        if (!isBlank(sessionId)) {
            structured.put("sessionId", sessionId);
            structured.put("sessionRetrievalMode", sessionMode == null ? null : sessionMode.name());
        }
        structured.put("datasets", rows);
        return buildToolResult(text.toString().trim(), structured, false);
    }

    private static Map<String, Object> executeSearch(ObjectNode args,
                                                     String sessionId,
                                                     KnowledgeBaseService knowledgeService,
                                                     KnowledgeSessionBinder sessionBinder) {
        String queryText = CliJson.getString(args, "query");
        if (isBlank(queryText)) {
            throw new InvalidParamsException("Invalid params: 'query' is required");
        }
        List<String> datasetIds = parseStringList(args.get("datasetIds"));
        if (datasetIds.isEmpty()) {
            String singleId = CliJson.getString(args, "datasetId");
            if (!isBlank(singleId)) {
                datasetIds = Collections.singletonList(singleId.trim());
            }
        }
        if (datasetIds.isEmpty() && sessionBinder != null && !isBlank(sessionId)) {
            KnowledgeDatasetModels.SessionMountConfig mount = sessionBinder.getMount(sessionId);
            if (mount != null && mount.mountedDatasetIds != null && !mount.mountedDatasetIds.isEmpty()) {
                datasetIds = new ArrayList<String>(mount.mountedDatasetIds);
            }
        }
        int topK = DEFAULT_TOP_K;
        if (args.has("topK") && args.get("topK").isNumber()) {
            topK = clamp(args.get("topK").asInt(DEFAULT_TOP_K), 1, MAX_TOP_K);
        }

        KnowledgeDatasetModels.SearchRequest req = new KnowledgeDatasetModels.SearchRequest();
        req.query = queryText.trim();
        req.datasetIds = datasetIds.isEmpty() ? null : datasetIds;
        req.topK = Integer.valueOf(topK);
        req.includeTrace = Boolean.TRUE;

        KnowledgeDatasetModels.SearchResponse res = knowledgeService.search(req);
        if (sessionBinder != null && !isBlank(sessionId)) {
            sessionBinder.emitMcpSearchCitations(sessionId, req.query, res);
        }

        List<Map<String, Object>> hitRows = new ArrayList<Map<String, Object>>();
        StringBuilder text = new StringBuilder();
        if (res == null || res.hits == null || res.hits.isEmpty()) {
            text.append("No matching knowledge snippets found for query: ").append(req.query);
        } else {
            text.append("Found ").append(res.hits.size()).append(" knowledge hit(s). ")
                    .append("Cite facts inline with [S1], [S2], etc.\n\n");
            for (KnowledgeDatasetModels.SearchHitView hit : res.hits) {
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("citationId", hit.citationId);
                row.put("datasetId", hit.datasetId);
                row.put("datasetName", hit.datasetName);
                row.put("scope", hit.scope == null ? null : hit.scope.name());
                row.put("documentId", hit.documentId);
                row.put("chunkId", hit.chunkId);
                row.put("sourceName", hit.sourceName);
                row.put("sourcePath", hit.sourcePath);
                row.put("sectionTitle", hit.sectionTitle);
                row.put("pageNumber", hit.pageNumber);
                row.put("startOffset", hit.startOffset);
                row.put("endOffset", hit.endOffset);
                row.put("score", hit.score);
                String bodyText = isBlank(hit.displayContent) ? hit.content : hit.displayContent;
                row.put("content", bodyText);
                hitRows.add(row);

                text.append('[').append(hit.citationId).append("] ")
                        .append(firstNonBlank(hit.sourceName, hit.documentId, hit.datasetName))
                        .append(" (datasetId=").append(hit.datasetId)
                        .append(", documentId=").append(hit.documentId)
                        .append(", chunkId=").append(hit.chunkId);
                if (hit.pageNumber != null) {
                    text.append(", p.").append(hit.pageNumber);
                }
                text.append(")");
                if (!isBlank(hit.sectionTitle)) {
                    text.append(" — ").append(hit.sectionTitle);
                }
                text.append('\n').append(bodyText == null ? "" : bodyText).append("\n\n");
            }
        }

        Map<String, Object> structured = new LinkedHashMap<String, Object>();
        structured.put("query", req.query);
        structured.put("searchedDatasetIds", res == null ? Collections.<String>emptyList() : res.searchedDatasetIds);
        structured.put("confidenceStatus", res == null || res.confidenceStatus == null ? null : res.confidenceStatus.name());
        structured.put("degradedToLexical", Boolean.valueOf(res != null && res.degradedToLexical));
        structured.put("elapsedMs", Long.valueOf(res == null ? 0L : res.elapsedMs));
        structured.put("hits", hitRows);
        structured.put("citations", res == null ? Collections.emptyList() : res.citations);
        if (!isBlank(sessionId)) {
            structured.put("sessionId", sessionId);
        }
        return buildToolResult(text.toString().trim(), structured, false);
    }

    private static Map<String, Object> executeGrep(ObjectNode args,
                                                   String sessionId,
                                                   KnowledgeBaseService knowledgeService,
                                                   KnowledgeSessionBinder sessionBinder) {
        String pattern = CliJson.getString(args, "pattern");
        if (isBlank(pattern)) {
            throw new InvalidParamsException("Invalid params: 'pattern' is required");
        }
        List<String> datasetIds = parseStringList(args.get("datasetIds"));
        if (datasetIds.isEmpty()) {
            String singleId = CliJson.getString(args, "datasetId");
            if (!isBlank(singleId)) {
                datasetIds = Collections.singletonList(singleId.trim());
            }
        }
        if (datasetIds.isEmpty() && sessionBinder != null && !isBlank(sessionId)) {
            KnowledgeDatasetModels.SessionMountConfig mount = sessionBinder.getMount(sessionId);
            if (mount != null && mount.mountedDatasetIds != null && !mount.mountedDatasetIds.isEmpty()) {
                datasetIds = new ArrayList<String>(mount.mountedDatasetIds);
            }
        }
        if (datasetIds.isEmpty()) {
            List<KnowledgeDatasetModels.DatasetView> all = knowledgeService.listDatasets(null);
            for (KnowledgeDatasetModels.DatasetView ds : all) {
                if (ds != null && ds.scope != KnowledgeDatasetModels.DatasetScope.REMOTE && !isBlank(ds.id)) {
                    datasetIds.add(ds.id);
                }
            }
        }

        String documentId = CliJson.getString(args, "documentId");
        boolean caseInsensitive = args.has("caseInsensitive") && args.get("caseInsensitive").asBoolean(false);
        boolean fixedStrings = args.has("fixedStrings") && args.get("fixedStrings").asBoolean(false);
        int contextLines = args.has("contextLines") && args.get("contextLines").isNumber()
                ? clamp(args.get("contextLines").asInt(1), 0, KnowledgeGrepTool.MAX_CONTEXT_LINES)
                : KnowledgeGrepTool.DEFAULT_CONTEXT_LINES;
        String outputMode = CliJson.getString(args, "outputMode");
        int maxResults = args.has("maxResults") && args.get("maxResults").isNumber()
                ? clamp(args.get("maxResults").asInt(KnowledgeGrepTool.DEFAULT_MAX_RESULTS), 1, KnowledgeGrepTool.MAX_ALLOWED_RESULTS)
                : KnowledgeGrepTool.DEFAULT_MAX_RESULTS;

        List<LocalFileDocumentChunkStore.StoredDocument> stored = knowledgeService.loadAllStoredDocuments(datasetIds);
        List<KnowledgeGrepDataSource.KnowledgeDocumentText> docs = new ArrayList<KnowledgeGrepDataSource.KnowledgeDocumentText>();
        if (stored != null) {
            for (LocalFileDocumentChunkStore.StoredDocument doc : stored) {
                if (doc == null || isBlank(doc.getNormalizedContent())) {
                    continue;
                }
                docs.add(KnowledgeGrepDataSource.KnowledgeDocumentText.builder()
                        .datasetId(doc.getDataset())
                        .documentId(doc.getDocumentId())
                        .sourceName(firstNonBlank(doc.getSourceName(), doc.getTitle(), doc.getDocumentId()))
                        .title(doc.getTitle())
                        .content(doc.getNormalizedContent())
                        .metadata(doc.getMetadata())
                        .build());
            }
        }

        KnowledgeGrepTool.GrepOutcome outcome = KnowledgeGrepTool.grepDocuments(
                docs, pattern.trim(), documentId, caseInsensitive, fixedStrings,
                contextLines, outputMode, maxResults, null);
        Map<String, Object> structured = outcome.toStructuredMap();
        structured.put("searchedDatasetIds", datasetIds);
        if (!isBlank(sessionId)) {
            structured.put("sessionId", sessionId);
        }
        return buildToolResult(KnowledgeGrepTool.formatOutcomeText(outcome), structured, false);
    }

    private static Map<String, Object> executeGetDocument(ObjectNode args,
                                                          KnowledgeBaseService knowledgeService) throws IOException {
        String datasetId = CliJson.getString(args, "datasetId");
        String documentId = CliJson.getString(args, "documentId");
        if (isBlank(datasetId) || isBlank(documentId)) {
            throw new InvalidParamsException("Invalid params: 'datasetId' and 'documentId' are required");
        }
        int offset = args.has("offset") && args.get("offset").isNumber()
                ? Math.max(0, args.get("offset").asInt(0)) : 0;
        int maxChars = args.has("maxChars") && args.get("maxChars").isNumber()
                ? clamp(args.get("maxChars").asInt(DEFAULT_MAX_CHARS), MIN_MAX_CHARS, MAX_MAX_CHARS)
                : DEFAULT_MAX_CHARS;

        KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(datasetId.trim());
        if (rec == null) {
            return buildToolResult("Dataset not found: " + datasetId.trim(), null, true);
        }
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return buildToolResult(
                    "Full document reading is unavailable for REMOTE dataset '" + rec.id + "'; use kb_search instead.",
                    null, true);
        }
        Map<String, Object> detail = knowledgeService.getDocumentDetail(rec.id, documentId.trim());
        if (detail == null) {
            return buildToolResult("Document not found: " + documentId.trim() + " in dataset " + rec.id, null, true);
        }

        String fullText = detail.get("normalizedContent") == null ? "" : String.valueOf(detail.get("normalizedContent"));
        int totalChars = fullText.length();
        int safeOffset = Math.min(offset, totalChars);
        int endIndex = Math.min(totalChars, safeOffset + maxChars);
        String slice = fullText.substring(safeOffset, endIndex);
        boolean truncated = endIndex < totalChars;

        List<Map<String, Object>> chunkIndex = summarizeChunks(detail.get("chunks"));
        Map<String, Object> structured = new LinkedHashMap<String, Object>();
        structured.put("datasetId", rec.id);
        structured.put("documentId", detail.get("documentId"));
        structured.put("title", detail.get("title"));
        structured.put("sourceName", detail.get("sourceName"));
        structured.put("sourcePath", detail.get("sourcePath"));
        structured.put("metadata", detail.get("metadata"));
        structured.put("updatedAt", detail.get("updatedAt"));
        structured.put("totalChars", Integer.valueOf(totalChars));
        structured.put("offset", Integer.valueOf(safeOffset));
        structured.put("returnedChars", Integer.valueOf(slice.length()));
        structured.put("truncated", Boolean.valueOf(truncated));
        if (truncated) {
            structured.put("nextOffset", Integer.valueOf(endIndex));
        }
        structured.put("content", slice);
        structured.put("chunkCount", Integer.valueOf(chunkIndex.size()));
        structured.put("chunks", chunkIndex);

        StringBuilder text = new StringBuilder();
        text.append("Document: ").append(firstNonBlank(asString(detail.get("title")), asString(detail.get("sourceName")), documentId.trim()))
                .append(" (datasetId=").append(rec.id)
                .append(", documentId=").append(detail.get("documentId"))
                .append(", chars=").append(safeOffset).append("..").append(endIndex).append('/').append(totalChars)
                .append(", chunks=").append(chunkIndex.size()).append(")\n\n")
                .append(slice);
        if (truncated) {
            text.append("\n\n[Truncated. Call kb_get_document with offset=").append(endIndex).append(" to continue.]");
        }
        return buildToolResult(text.toString(), structured, false);
    }

    private static Map<String, Object> executeGetChunk(ObjectNode args,
                                                       KnowledgeBaseService knowledgeService) throws IOException {
        String datasetId = CliJson.getString(args, "datasetId");
        String documentId = CliJson.getString(args, "documentId");
        String chunkId = CliJson.getString(args, "chunkId");
        if (isBlank(datasetId) || isBlank(documentId) || isBlank(chunkId)) {
            throw new InvalidParamsException("Invalid params: 'datasetId', 'documentId', and 'chunkId' are required");
        }
        int radius = args.has("neighborRadius") && args.get("neighborRadius").isNumber()
                ? clamp(args.get("neighborRadius").asInt(DEFAULT_NEIGHBOR_RADIUS), 0, MAX_NEIGHBOR_RADIUS)
                : DEFAULT_NEIGHBOR_RADIUS;

        KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(datasetId.trim());
        if (rec == null) {
            return buildToolResult("Dataset not found: " + datasetId.trim(), null, true);
        }
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return buildToolResult(
                    "Chunk inspection is unavailable for REMOTE dataset '" + rec.id + "'; use kb_search instead.",
                    null, true);
        }
        LocalFileDocumentChunkStore.StoredDocument doc = knowledgeService.getStorage()
                .storesFor(rec.scope).chunkStore.getDocument(rec.id, documentId.trim());
        if (doc == null) {
            return buildToolResult("Document not found: " + documentId.trim() + " in dataset " + rec.id, null, true);
        }
        List<RagChunk> chunks = doc.getChunks() == null ? Collections.<RagChunk>emptyList() : doc.getChunks();
        int targetIdx = -1;
        String wantedChunkId = chunkId.trim();
        for (int i = 0; i < chunks.size(); i++) {
            RagChunk c = chunks.get(i);
            if (c != null && wantedChunkId.equals(c.getChunkId())) {
                targetIdx = i;
                break;
            }
        }
        if (targetIdx < 0) {
            return buildToolResult("Chunk not found: " + wantedChunkId + " in document " + documentId.trim(), null, true);
        }

        RagChunk target = chunks.get(targetIdx);
        Map<String, Object> targetMap = KnowledgeSearchCoordinator.toChunkMap(rec.id, target);
        List<Map<String, Object>> prevNeighbors = new ArrayList<Map<String, Object>>();
        for (int i = Math.max(0, targetIdx - radius); i < targetIdx; i++) {
            if (chunks.get(i) != null) {
                prevNeighbors.add(KnowledgeSearchCoordinator.toChunkMap(rec.id, chunks.get(i)));
            }
        }
        List<Map<String, Object>> nextNeighbors = new ArrayList<Map<String, Object>>();
        for (int i = targetIdx + 1; i <= Math.min(chunks.size() - 1, targetIdx + radius); i++) {
            if (chunks.get(i) != null) {
                nextNeighbors.add(KnowledgeSearchCoordinator.toChunkMap(rec.id, chunks.get(i)));
            }
        }
        Map<String, Object> parentMap = null;
        if (!isBlank(target.getParentChunkId())) {
            for (RagChunk c : chunks) {
                if (c != null && target.getParentChunkId().equals(c.getChunkId())) {
                    parentMap = KnowledgeSearchCoordinator.toChunkMap(rec.id, c);
                    break;
                }
            }
        }

        Map<String, Object> structured = new LinkedHashMap<String, Object>();
        structured.put("datasetId", rec.id);
        structured.put("documentId", doc.getDocumentId());
        structured.put("title", doc.getTitle());
        structured.put("sourceName", doc.getSourceName());
        structured.put("chunk", targetMap);
        structured.put("startOffset", target.getCharStart());
        structured.put("endOffset", target.getCharEnd());
        structured.put("previousNeighbors", prevNeighbors);
        structured.put("nextNeighbors", nextNeighbors);
        if (parentMap != null) {
            structured.put("parentChunk", parentMap);
        }

        StringBuilder text = new StringBuilder();
        text.append("Chunk ").append(target.getChunkId())
                .append(" (datasetId=").append(rec.id)
                .append(", documentId=").append(doc.getDocumentId());
        if (target.getCharStart() != null && target.getCharEnd() != null) {
            text.append(", offsets=").append(target.getCharStart()).append("..").append(target.getCharEnd());
        }
        if (target.getPageNumber() != null) {
            text.append(", page=").append(target.getPageNumber());
        }
        text.append(")\n");
        if (!isBlank(target.getSectionTitle())) {
            text.append("Section: ").append(target.getSectionTitle()).append('\n');
        }
        text.append('\n').append(isBlank(target.getDisplayContent()) ? target.getContent() : target.getDisplayContent());
        if (!prevNeighbors.isEmpty()) {
            text.append("\n\n--- Previous Neighbor(s) ---");
            for (Map<String, Object> n : prevNeighbors) {
                text.append("\n[").append(n.get("chunkId")).append("]\n").append(n.get("displayContent"));
            }
        }
        if (!nextNeighbors.isEmpty()) {
            text.append("\n\n--- Next Neighbor(s) ---");
            for (Map<String, Object> n : nextNeighbors) {
                text.append("\n[").append(n.get("chunkId")).append("]\n").append(n.get("displayContent"));
            }
        }
        return buildToolResult(text.toString(), structured, false);
    }

    private static Map<String, Object> buildInitializeResult(ObjectNode params) {
        String requestedVersion = params == null ? null : CliJson.getString(params, "protocolVersion");
        String protocolVersion = isBlank(requestedVersion) ? DEFAULT_PROTOCOL_VERSION : requestedVersion.trim();

        Map<String, Object> toolsCap = new LinkedHashMap<String, Object>();
        toolsCap.put("listChanged", Boolean.FALSE);
        Map<String, Object> capabilities = new LinkedHashMap<String, Object>();
        capabilities.put("tools", toolsCap);

        Map<String, Object> serverInfo = new LinkedHashMap<String, Object>();
        serverInfo.put("name", SERVER_NAME);
        serverInfo.put("version", SERVER_VERSION);

        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("protocolVersion", protocolVersion);
        res.put("capabilities", capabilities);
        res.put("serverInfo", serverInfo);
        res.put("instructions",
                "Read-only local AI4J Studio Knowledge Base MCP server. Use kb_list_datasets, kb_search (semantic/BM25), "
                        + "kb_grep (exact/regex full-text search), kb_get_document, and kb_get_chunk to search and inspect datasets. "
                        + "Cite retrieved facts inline using [S1], [S2], etc.");
        return res;
    }

    private static Map<String, Object> buildToolResult(String text, Object structuredContent, boolean isError) {
        Map<String, Object> textItem = new LinkedHashMap<String, Object>();
        textItem.put("type", "text");
        textItem.put("text", text == null ? "" : text);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("content", Collections.singletonList(textItem));
        if (structuredContent != null) {
            result.put("structuredContent", structuredContent);
        }
        result.put("isError", Boolean.valueOf(isError));
        return result;
    }

    private static Map<String, Object> jsonRpcResult(JsonNode idNode, Object result) {
        Map<String, Object> resp = new LinkedHashMap<String, Object>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", idNode);
        resp.put("result", result);
        return resp;
    }

    private static Map<String, Object> jsonRpcError(JsonNode idNode, int code, String message) {
        Map<String, Object> err = new LinkedHashMap<String, Object>();
        err.put("code", Integer.valueOf(code));
        err.put("message", message);
        Map<String, Object> resp = new LinkedHashMap<String, Object>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", idNode);
        resp.put("error", err);
        return resp;
    }

    private static List<Map<String, Object>> summarizeChunks(Object rawChunks) {
        if (!(rawChunks instanceof List)) {
            return Collections.emptyList();
        }
        List<?> list = (List<?>) rawChunks;
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map)) {
                continue;
            }
            Map<?, ?> m = (Map<?, ?>) item;
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("chunkId", m.get("chunkId"));
            row.put("chunkIndex", m.get("chunkIndex"));
            row.put("sectionTitle", m.get("sectionTitle"));
            row.put("pageNumber", m.get("pageNumber"));
            row.put("startOffset", m.get("startOffset"));
            row.put("endOffset", m.get("endOffset"));
            out.add(row);
        }
        return out;
    }

    private static String resolveSessionId(Map<String, String> query, Map<String, String> headers) {
        String headerVal = findHeaderIgnoreCase(headers, HEADER_SESSION_ID);
        if (!isBlank(headerVal)) {
            return headerVal.trim();
        }
        if (query != null) {
            String qVal = query.get("sessionId");
            if (!isBlank(qVal)) {
                return qVal.trim();
            }
        }
        return null;
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String lowerName) {
        if (headers == null || headers.isEmpty()) {
            return null;
        }
        String direct = headers.get(lowerName);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().toLowerCase(Locale.ROOT).equals(lowerName)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static List<String> parseStringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        ArrayNode arr = (ArrayNode) node;
        for (int i = 0; i < arr.size(); i++) {
            String item = CliJson.getString(arr, i);
            if (!isBlank(item) && !out.contains(item.trim())) {
                out.add(item.trim());
            }
        }
        return out;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String asString(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) {
            return null;
        }
        for (String v : vals) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }

    private static final class InvalidParamsException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        InvalidParamsException(String message) {
            super(message);
        }
    }
}
