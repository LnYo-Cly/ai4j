package io.github.lnyocly.ai4j.mcp.rag;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.mcp.entity.McpError;
import io.github.lnyocly.ai4j.mcp.entity.McpMessage;
import io.github.lnyocly.ai4j.mcp.entity.McpResponse;
import io.github.lnyocly.ai4j.mcp.entity.McpToolDefinition;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Content;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAssetStore;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * MCP Server adapter exposing Enterprise RAG capabilities as standard, KV-cache-friendly
 * fixed-schema MCP tools:
 * <ul>
 *   <li>{@code knowledge_search} (always enabled)</li>
 *   <li>{@code knowledge_read_more} (enabled when {@link DocumentChunkStore} is configured)</li>
 *   <li>{@code inspect_image} (enabled when VLM {@link IChatService} + {@code visionModel} +
 *       {@link MediaAssetStore} are configured)</li>
 *   <li>{@code tabular_query} (enabled when {@link TabularQueryHandler} is configured)</li>
 * </ul>
 *
 * <p><b>Server-side ACL enforcement:</b> {@link TenantFilterResolver} maps authenticated server-side
 * {@link McpRequestContext} (principal, tenant, roles, HTTP headers) to a {@link FilterExpression}.
 * {@code tenantId} and ACL filters are NEVER exposed in tool schemas and any LLM-supplied filter
 * arguments are ignored.</p>
 *
 * <p><b>Dual-channel response:</b> returns concise {@code [S1]} text (and {@code [IMG:assetId]} hints,
 * without dumping raw PDF coordinates or URLs) in MCP {@code content} for the LLM, AND returns the
 * full structured JSON payload ({@code citations}, {@code bboxes}, {@code mediaRefs},
 * {@code confidenceStatus}, {@code candidateEntities}) in {@code structuredContent} for MCP hosts
 * and frontends.</p>
 */
public class RagMcpServerAdapter {

    public static final String TOOL_KNOWLEDGE_SEARCH = "knowledge_search";
    public static final String TOOL_KNOWLEDGE_READ_MORE = "knowledge_read_more";
    public static final String TOOL_INSPECT_IMAGE = "inspect_image";
    public static final String TOOL_TABULAR_QUERY = "tabular_query";
    public static final int DEFAULT_MAX_READ_MORE_CHARS = 12000;
    public static final int DEFAULT_TABULAR_LIMIT = 50;
    public static final int MAX_TABULAR_LIMIT = 200;
    public static final String DEFAULT_VISION_SYSTEM_PROMPT =
            "You are a precise document figure analyst. Answer the user's question based strictly on what is "
                    + "visible in the provided image without inventing details.";

    /**
     * Resolves server-side tenant/role ACL {@link FilterExpression} from trusted MCP request metadata.
     * Never driven by LLM tool call arguments.
     */
    @FunctionalInterface
    public interface TenantFilterResolver {
        FilterExpression resolve(McpRequestContext context);
    }

    /**
     * SPI for executing structured queries over registered tabular data (CSV/TSV/Excel/Markdown/SQL)
     * with trusted server-side {@link McpRequestContext} propagation.
     */
    @FunctionalInterface
    public interface TabularQueryHandler {
        TabularQueryResponse query(String tableId,
                                   String queryOrFilter,
                                   int limit,
                                   McpRequestContext requestContext) throws Exception;
    }

    private final String serverName;
    private final String serverVersion;
    private final RagService ragService;
    private final String dataset;
    private final String embeddingModel;
    private final int topK;
    private final Float minRerankScore;
    private final Float confidenceThreshold;
    private final Map<String, Object> defaultFilter;
    private final FilterExpression defaultFilterExpression;
    private final TenantFilterResolver tenantFilterResolver;
    private final DocumentChunkStore documentChunkStore;
    private final int maxReadMoreChars;
    private final IChatService visionChatService;
    private final String visionModel;
    private final MediaAssetStore mediaAssetStore;
    private final String visionSystemPrompt;
    private final TabularQueryHandler tabularQueryHandler;
    private final int defaultTabularLimit;
    private final List<McpToolDefinition> toolDefinitions;

    private RagMcpServerAdapter(Builder builder) {
        if (builder.ragService == null) {
            throw new IllegalArgumentException("ragService is required");
        }
        if (isBlank(builder.dataset)) {
            throw new IllegalArgumentException("dataset is required");
        }
        if (isBlank(builder.embeddingModel)) {
            throw new IllegalArgumentException("embeddingModel is required");
        }
        this.serverName = isBlank(builder.serverName) ? "ai4j-rag-mcp" : builder.serverName.trim();
        this.serverVersion = isBlank(builder.serverVersion) ? "1.0.0" : builder.serverVersion.trim();
        this.ragService = builder.ragService;
        this.dataset = builder.dataset.trim();
        this.embeddingModel = builder.embeddingModel.trim();
        this.topK = builder.topK <= 0 ? 5 : builder.topK;
        this.minRerankScore = builder.minRerankScore;
        this.confidenceThreshold = builder.confidenceThreshold;
        this.defaultFilter = builder.defaultFilter == null || builder.defaultFilter.isEmpty()
                ? null
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(builder.defaultFilter));
        this.defaultFilterExpression = builder.defaultFilterExpression;
        this.tenantFilterResolver = builder.tenantFilterResolver;
        this.documentChunkStore = builder.documentChunkStore;
        this.maxReadMoreChars = builder.maxReadMoreChars <= 0 ? DEFAULT_MAX_READ_MORE_CHARS : builder.maxReadMoreChars;
        this.visionChatService = builder.visionChatService;
        this.visionModel = isBlank(builder.visionModel) ? null : builder.visionModel.trim();
        this.mediaAssetStore = builder.mediaAssetStore;
        this.visionSystemPrompt = isBlank(builder.visionSystemPrompt)
                ? DEFAULT_VISION_SYSTEM_PROMPT
                : builder.visionSystemPrompt.trim();
        this.tabularQueryHandler = builder.tabularQueryHandler;
        this.defaultTabularLimit = builder.defaultTabularLimit <= 0
                ? DEFAULT_TABULAR_LIMIT
                : Math.min(builder.defaultTabularLimit, MAX_TABULAR_LIMIT);
        this.toolDefinitions = buildSortedToolDefinitions();
    }

    public String getServerName() {
        return serverName;
    }

    public String getServerVersion() {
        return serverVersion;
    }

    /** Deterministically sorted fixed-schema MCP tool definitions (never exposing tenant/ACL filters). */
    public List<McpToolDefinition> listTools() {
        return toolDefinitions;
    }

    /** Calls an exposed RAG MCP tool with default (empty) server request context. */
    public McpRagToolCallResult callTool(String toolName, Map<String, Object> arguments) throws Exception {
        return callTool(toolName, arguments, McpRequestContext.empty());
    }

    /**
     * Calls an exposed RAG MCP tool using server-side {@code requestContext} to resolve tenant/ACL filters.
     */
    public McpRagToolCallResult callTool(String toolName,
                                         Map<String, Object> arguments,
                                         McpRequestContext requestContext) throws Exception {
        if (isBlank(toolName)) {
            return errorResult("Tool name is required");
        }
        String name = toolName.trim();
        Map<String, Object> args = arguments == null ? Collections.<String, Object>emptyMap() : arguments;
        McpRequestContext ctx = requestContext == null ? McpRequestContext.empty() : requestContext;

        if (TOOL_KNOWLEDGE_SEARCH.equals(name)) {
            return executeKnowledgeSearch(args, ctx);
        }
        if (TOOL_KNOWLEDGE_READ_MORE.equals(name)) {
            if (documentChunkStore == null) {
                return errorResult("Tool not enabled: " + TOOL_KNOWLEDGE_READ_MORE);
            }
            return executeKnowledgeReadMore(args, ctx);
        }
        if (TOOL_INSPECT_IMAGE.equals(name)) {
            if (!isVisionEnabled()) {
                return errorResult("Tool not enabled: " + TOOL_INSPECT_IMAGE);
            }
            return executeInspectImage(args);
        }
        if (TOOL_TABULAR_QUERY.equals(name)) {
            if (tabularQueryHandler == null) {
                return errorResult("Tool not enabled: " + TOOL_TABULAR_QUERY);
            }
            return executeTabularQuery(args, ctx);
        }
        return errorResult("Unknown RAG MCP tool: " + name);
    }

    /**
     * Handles standard JSON-RPC 2.0 MCP messages ({@code initialize}, {@code tools/list},
     * {@code tools/call}, {@code ping}) with dual-channel {@code content} + {@code structuredContent}.
     */
    public McpMessage handleMessage(McpMessage message, McpRequestContext requestContext) {
        if (message == null || !message.isRequest()) {
            return createErrorResponse(message == null ? null : message.getId(), -32600, "Invalid Request");
        }
        String method = message.getMethod();
        if ("initialize".equals(method)) {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("protocolVersion", "2025-06-18");
            Map<String, Object> caps = new LinkedHashMap<String, Object>();
            caps.put("tools", Collections.<String, Object>emptyMap());
            result.put("capabilities", caps);
            Map<String, Object> serverInfo = new LinkedHashMap<String, Object>();
            serverInfo.put("name", serverName);
            serverInfo.put("version", serverVersion);
            result.put("serverInfo", serverInfo);
            return new McpResponse(message.getId(), result);
        }
        if ("ping".equals(method)) {
            return new McpResponse(message.getId(), Collections.<String, Object>singletonMap("status", "pong"));
        }
        if ("tools/list".equals(method)) {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("tools", listTools());
            return new McpResponse(message.getId(), result);
        }
        if ("tools/call".equals(method)) {
            Map<String, Object> params = asStringKeyMap(message.getParams());
            if (params == null) {
                return createErrorResponse(message.getId(), -32602, "Invalid params: object is required");
            }
            String toolName = stringValue(params.get("name"));
            if (isBlank(toolName)) {
                return createErrorResponse(message.getId(), -32602, "Invalid params: name is required");
            }
            Map<String, Object> arguments = asStringKeyMap(params.get("arguments"));
            try {
                McpRagToolCallResult callResult = callTool(toolName, arguments, requestContext);
                return new McpResponse(message.getId(), callResult.toMcpPayload());
            } catch (Exception e) {
                return createErrorResponse(message.getId(), -32603, "Internal error: " + e.getMessage());
            }
        }
        return createErrorResponse(message.getId(), -32601, "Method not found: " + method);
    }

    private McpRagToolCallResult executeKnowledgeSearch(Map<String, Object> args,
                                                        McpRequestContext requestContext) throws Exception {
        String query = stringValue(args.get("query"));
        if (isBlank(query)) {
            return errorResult("query is required");
        }
        String entityHint = trimToNull(stringValue(args.get("entity_hint")));
        FilterExpression effectiveFilter = resolveEffectiveFilter(requestContext);

        RagQuery.RagQueryBuilder qb = RagQuery.builder()
                .query(query.trim())
                .dataset(dataset)
                .embeddingModel(embeddingModel)
                .topK(Integer.valueOf(topK))
                .filterExpression(effectiveFilter)
                .minRerankScore(minRerankScore)
                .confidenceThreshold(confidenceThreshold);
        if (entityHint != null) {
            qb.entityHints(Collections.singletonList(entityHint));
        }

        RagResult result = ragService.search(qb.build());
        String llmText = formatSearchText(result);
        Map<String, Object> structured = buildSearchStructuredContent(result);

        return McpRagToolCallResult.builder()
                .textContent(llmText)
                .content(Collections.singletonList(textBlock(llmText)))
                .structuredContent(structured)
                .error(false)
                .build();
    }

    private McpRagToolCallResult executeKnowledgeReadMore(Map<String, Object> args,
                                                          McpRequestContext requestContext) throws Exception {
        String documentId = trimToNull(stringValue(args.get("document_id")));
        if (documentId == null) {
            return errorResult("document_id is required");
        }
        Integer pageNumber = intValue(args.get("page_number"));
        Integer pageWindow = intValue(args.get("page_window"));
        String sectionTitle = trimToNull(stringValue(args.get("section_title")));
        FilterExpression effectiveFilter = resolveEffectiveFilter(requestContext);

        List<RagChunk> rawChunks = fetchDocumentChunks(documentId, pageNumber, pageWindow, sectionTitle);
        List<RagChunk> authorized = new ArrayList<RagChunk>();
        int filteredOut = 0;
        for (RagChunk chunk : rawChunks) {
            if (chunk == null) {
                continue;
            }
            if (effectiveFilter != null && !FilterEvaluator.matches(chunk.getMetadata(), effectiveFilter)) {
                filteredOut++;
                continue;
            }
            authorized.add(chunk);
        }

        List<RagBoundingBox> bboxes = new ArrayList<RagBoundingBox>();
        List<RagMediaRef> mediaRefs = new ArrayList<RagMediaRef>();
        Set<String> seenMediaIds = new LinkedHashSet<String>();
        for (RagChunk chunk : authorized) {
            if (chunk.getBboxes() != null) {
                bboxes.addAll(chunk.getBboxes());
            }
            collectUniqueMediaRefs(chunk.getMediaRefs(), mediaRefs, seenMediaIds);
        }

        String text;
        if (authorized.isEmpty()) {
            text = filteredOut > 0
                    ? ("Access denied or no authorized content available for document: " + documentId)
                    : ("No additional content found for document: " + documentId);
        } else {
            text = formatReadMoreText(documentId, authorized, maxReadMoreChars);
        }

        Map<String, Object> structured = new LinkedHashMap<String, Object>();
        structured.put("documentId", documentId);
        if (pageNumber != null) {
            structured.put("pageNumber", pageNumber);
        }
        if (sectionTitle != null) {
            structured.put("sectionTitle", sectionTitle);
        }
        structured.put("returnedChunkCount", Integer.valueOf(authorized.size()));
        structured.put("filteredOutCount", Integer.valueOf(filteredOut));
        structured.put("bboxes", bboxes);
        structured.put("mediaRefs", mediaRefs);
        structured.put("chunks", authorized);

        return McpRagToolCallResult.builder()
                .textContent(text)
                .content(Collections.singletonList(textBlock(text)))
                .structuredContent(structured)
                .error(false)
                .build();
    }

    private McpRagToolCallResult executeInspectImage(Map<String, Object> args) throws Exception {
        String assetId = trimToNull(stringValue(args.get("asset_id")));
        String question = trimToNull(stringValue(args.get("question")));
        if (assetId == null || question == null) {
            return errorResult("asset_id and question are required");
        }
        MediaAsset asset = mediaAssetStore.load(assetId);
        String mediaUrl = mediaAssetStore.resolveUrl(assetId);
        if (asset == null) {
            return errorResult("Media asset not found: " + assetId);
        }
        String imageInput = resolveImageInput(asset, mediaUrl);
        if (imageInput == null) {
            return errorResult("Media asset has no image bytes or URL: " + assetId);
        }

        String userPrompt = isBlank(asset.getCaption())
                ? question
                : (question + "\nImage caption hint: " + asset.getCaption().trim());
        List<ChatMessage> messages = new ArrayList<ChatMessage>(2);
        messages.add(ChatMessage.withSystem(visionSystemPrompt));
        messages.add(ChatMessage.withUser(userPrompt, imageInput));

        ChatCompletion completion = ChatCompletion.builder()
                .model(visionModel)
                .temperature(Float.valueOf(0.1f))
                .messages(messages)
                .build();
        ChatCompletionResponse response = visionChatService.chatCompletion(completion);
        String answer = extractResponseText(response);
        if (answer == null) {
            answer = "";
        }
        String trimmedAnswer = answer.trim();

        Map<String, Object> structured = new LinkedHashMap<String, Object>();
        structured.put("assetId", assetId);
        structured.put("question", question);
        structured.put("answer", trimmedAnswer);
        if (mediaUrl != null) {
            structured.put("mediaUrl", mediaUrl);
        }
        if (asset.getMimeType() != null) {
            structured.put("mimeType", asset.getMimeType());
        }
        if (asset.getBbox() != null) {
            structured.put("bbox", asset.getBbox());
        }

        return McpRagToolCallResult.builder()
                .textContent(trimmedAnswer)
                .content(Collections.singletonList(textBlock(trimmedAnswer)))
                .structuredContent(structured)
                .error(false)
                .build();
    }

    private McpRagToolCallResult executeTabularQuery(Map<String, Object> args,
                                                     McpRequestContext requestContext) throws Exception {
        String tableId = trimToNull(stringValue(args.get("table_id")));
        String query = trimToNull(stringValue(args.get("query")));
        if (tableId == null || query == null) {
            return errorResult("table_id and query are required");
        }
        Integer reqLimit = intValue(args.get("limit"));
        int effectiveLimit = reqLimit == null || reqLimit.intValue() <= 0
                ? defaultTabularLimit
                : Math.min(reqLimit.intValue(), MAX_TABULAR_LIMIT);

        TabularQueryResponse response = tabularQueryHandler.query(tableId, query, effectiveLimit, requestContext);
        String effectiveTableId = (response != null && !isBlank(response.getTableId()))
                ? response.getTableId().trim()
                : tableId;
        List<Map<String, Object>> rows = (response != null && response.getRows() != null)
                ? response.getRows()
                : Collections.<Map<String, Object>>emptyList();
        List<String> columns = resolveTabularColumns(response == null ? null : response.getColumns(), rows);
        int totalRowCount = (response != null && response.getTotalRowCount() > 0)
                ? response.getTotalRowCount()
                : rows.size();
        boolean truncated = response != null && response.isTruncated();
        String summary = response == null ? null : trimToNull(response.getSummary());

        String llmText = formatTabularText(effectiveTableId, columns, rows, totalRowCount, truncated, summary);

        Map<String, Object> structured = new LinkedHashMap<String, Object>();
        structured.put("tableId", effectiveTableId);
        structured.put("columns", columns);
        structured.put("rows", rows);
        structured.put("totalRowCount", Integer.valueOf(totalRowCount));
        structured.put("truncated", Boolean.valueOf(truncated));
        if (summary != null) {
            structured.put("summary", summary);
        }

        return McpRagToolCallResult.builder()
                .textContent(llmText)
                .content(Collections.singletonList(textBlock(llmText)))
                .structuredContent(structured)
                .error(false)
                .build();
    }

    private FilterExpression resolveEffectiveFilter(McpRequestContext requestContext) {
        FilterExpression base = FilterExpression.combine(defaultFilterExpression, defaultFilter);
        FilterExpression dynamic = tenantFilterResolver == null ? null : tenantFilterResolver.resolve(requestContext);
        if (base == null) {
            return dynamic;
        }
        if (dynamic == null) {
            return base;
        }
        return FilterExpression.and(base, dynamic);
    }

    private List<RagChunk> fetchDocumentChunks(String documentId,
                                               Integer pageNumber,
                                               Integer pageWindow,
                                               String sectionTitle) throws Exception {
        if (pageNumber != null && pageNumber.intValue() > 0) {
            int window = pageWindow == null ? 0 : Math.max(0, Math.min(3, pageWindow.intValue()));
            int startPage = Math.max(1, pageNumber.intValue() - window);
            int endPage = pageNumber.intValue() + window;
            Map<String, RagChunk> dedup = new LinkedHashMap<String, RagChunk>();
            int anon = 0;
            for (int p = startPage; p <= endPage; p++) {
                List<RagChunk> pageChunks = documentChunkStore.listByDocumentAndPage(dataset, documentId, p);
                if (pageChunks == null) {
                    continue;
                }
                for (RagChunk chunk : pageChunks) {
                    if (chunk == null) {
                        continue;
                    }
                    String key = isBlank(chunk.getChunkId()) ? ("anon-" + (anon++)) : chunk.getChunkId().trim();
                    if (!dedup.containsKey(key)) {
                        dedup.put(key, chunk);
                    }
                }
            }
            return new ArrayList<RagChunk>(dedup.values());
        }
        if (sectionTitle != null) {
            List<RagChunk> sectionChunks = documentChunkStore.listByDocumentAndSection(dataset, documentId, sectionTitle);
            return sectionChunks == null ? Collections.<RagChunk>emptyList() : sectionChunks;
        }
        List<RagChunk> allChunks = documentChunkStore.listByDocument(dataset, documentId);
        return allChunks == null ? Collections.<RagChunk>emptyList() : allChunks;
    }

    private List<McpToolDefinition> buildSortedToolDefinitions() {
        List<McpToolDefinition> defs = new ArrayList<McpToolDefinition>();
        defs.add(buildSearchDefinition());
        if (documentChunkStore != null) {
            defs.add(buildReadMoreDefinition());
        }
        if (isVisionEnabled()) {
            defs.add(buildInspectImageDefinition());
        }
        if (tabularQueryHandler != null) {
            defs.add(buildTabularQueryDefinition());
        }
        Collections.sort(defs, new Comparator<McpToolDefinition>() {
            @Override
            public int compare(McpToolDefinition a, McpToolDefinition b) {
                String na = a == null || a.getName() == null ? "" : a.getName();
                String nb = b == null || b.getName() == null ? "" : b.getName();
                return na.compareTo(nb);
            }
        });
        return Collections.unmodifiableList(defs);
    }

    private boolean isVisionEnabled() {
        return visionChatService != null && !isBlank(visionModel) && mediaAssetStore != null;
    }

    private static McpToolDefinition buildSearchDefinition() {
        Map<String, Object> properties = new LinkedHashMap<String, Object>();
        properties.put("entity_hint", schemaProp("string",
                "Optional product model, entity name, or version hint to narrow retrieval."));
        properties.put("query", schemaProp("string",
                "The user's question to search in the enterprise knowledge base."));

        Map<String, Object> schema = new LinkedHashMap<String, Object>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", Collections.singletonList("query"));

        return McpToolDefinition.builder()
                .name(TOOL_KNOWLEDGE_SEARCH)
                .description("Search the knowledge base for grounded context with [S1] citations and [IMG:assetId] visual hints.")
                .inputSchema(schema)
                .build();
    }

    private static McpToolDefinition buildReadMoreDefinition() {
        Map<String, Object> properties = new LinkedHashMap<String, Object>();
        properties.put("document_id", schemaProp("string",
                "Document ID from a previously retrieved citation."));
        properties.put("page_number", schemaProp("integer",
                "Optional 1-based page number to inspect."));
        properties.put("page_window", schemaProp("integer",
                "Optional number of adjacent pages before/after page_number (0-3)."));
        properties.put("section_title", schemaProp("string",
                "Optional section title to read in full."));

        Map<String, Object> schema = new LinkedHashMap<String, Object>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", Collections.singletonList("document_id"));

        return McpToolDefinition.builder()
                .name(TOOL_KNOWLEDGE_READ_MORE)
                .description("Read adjacent pages or a full section of an authorized document by document_id.")
                .inputSchema(schema)
                .build();
    }

    private static McpToolDefinition buildInspectImageDefinition() {
        Map<String, Object> properties = new LinkedHashMap<String, Object>();
        properties.put("asset_id", schemaProp("string",
                "Media asset ID from a [IMG:assetId] reference in retrieved context."));
        properties.put("question", schemaProp("string",
                "Specific visual question to answer from the original figure or diagram."));

        Map<String, Object> schema = new LinkedHashMap<String, Object>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", Arrays.asList("asset_id", "question"));

        return McpToolDefinition.builder()
                .name(TOOL_INSPECT_IMAGE)
                .description("Inspect an original document figure, chart, or diagram by asset_id via a vision model.")
                .inputSchema(schema)
                .build();
    }

    private McpToolDefinition buildTabularQueryDefinition() {
        Map<String, Object> properties = new LinkedHashMap<String, Object>();
        properties.put("limit", schemaProp("integer",
                "Optional maximum number of rows to return (default " + defaultTabularLimit
                        + ", max " + MAX_TABULAR_LIMIT + ")."));
        properties.put("query", schemaProp("string",
                "Structured query, filter, or aggregation expression to execute on the table."));
        properties.put("table_id", schemaProp("string",
                "Identifier of the registered table to query."));

        Map<String, Object> schema = new LinkedHashMap<String, Object>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", Arrays.asList("table_id", "query"));

        return McpToolDefinition.builder()
                .name(TOOL_TABULAR_QUERY)
                .description("Execute exact structured queries, filters, or aggregations on a registered table by table_id.")
                .inputSchema(schema)
                .build();
    }

    private static List<String> resolveTabularColumns(List<String> declaredColumns,
                                                      List<Map<String, Object>> rows) {
        if (declaredColumns != null && !declaredColumns.isEmpty()) {
            return declaredColumns;
        }
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> inferred = new LinkedHashSet<String>();
        for (Map<String, Object> row : rows) {
            if (row != null) {
                inferred.addAll(row.keySet());
            }
        }
        return new ArrayList<String>(inferred);
    }

    private static String formatTabularText(String tableId,
                                            List<String> columns,
                                            List<Map<String, Object>> rows,
                                            int totalRowCount,
                                            boolean truncated,
                                            String summary) {
        StringBuilder sb = new StringBuilder();
        sb.append("Table: ").append(tableId)
                .append(" (returned=").append(rows.size())
                .append('/').append(totalRowCount);
        if (truncated) {
            sb.append(", truncated=true");
        }
        sb.append(')');
        if (summary != null) {
            sb.append('\n').append(summary);
        }
        if (columns.isEmpty() || rows.isEmpty()) {
            sb.append("\n(0 rows)");
            return sb.toString();
        }
        sb.append("\n|");
        for (String col : columns) {
            sb.append(' ').append(escapeMarkdownCell(col == null ? "" : col)).append(" |");
        }
        sb.append("\n|");
        for (int i = 0; i < columns.size(); i++) {
            sb.append(" --- |");
        }
        for (Map<String, Object> row : rows) {
            sb.append("\n|");
            for (String col : columns) {
                Object value = row == null ? null : row.get(col);
                sb.append(' ').append(escapeMarkdownCell(value == null ? "" : String.valueOf(value))).append(" |");
            }
        }
        return sb.toString();
    }

    private static String escapeMarkdownCell(String text) {
        return text.replace("|", "\\|").replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
    }

    private static Map<String, Object> schemaProp(String type, String description) {
        Map<String, Object> prop = new LinkedHashMap<String, Object>();
        prop.put("type", type);
        prop.put("description", description);
        return prop;
    }

    private static String formatSearchText(RagResult result) {
        if (result == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        RagConfidenceStatus status = result.getConfidenceStatus();
        if (status == RagConfidenceStatus.LOW_CONFIDENCE) {
            out.append("[CONFIDENCE: LOW_CONFIDENCE]");
        } else if (status == RagConfidenceStatus.AMBIGUOUS_ENTITIES) {
            String candidates = joinNonBlank(result.getCandidateEntities());
            if (!candidates.isEmpty()) {
                out.append("[CONFIDENCE: AMBIGUOUS_ENTITIES | candidates: ").append(candidates).append(']');
            } else {
                out.append("[CONFIDENCE: AMBIGUOUS_ENTITIES]");
            }
        }

        String contextBody = result.getContext();
        if (isBlank(contextBody) && result.getCitations() != null && !result.getCitations().isEmpty()) {
            contextBody = synthesizeContextFromCitations(result.getCitations());
        }

        StringBuilder body = new StringBuilder();
        if (contextBody != null && !contextBody.isEmpty()) {
            body.append(contextBody);
        }

        Set<String> seenAssets = new LinkedHashSet<String>();
        String existing = body.toString();
        appendMissingMediaHints(body, existing, result.getMediaRefs(), seenAssets);
        if (result.getCitations() != null) {
            for (RagCitation citation : result.getCitations()) {
                if (citation != null) {
                    appendMissingMediaHints(body, existing, citation.getMediaRefs(), seenAssets);
                }
            }
        }

        if (body.length() > 0) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(body);
        }
        return out.toString();
    }

    private static Map<String, Object> buildSearchStructuredContent(RagResult result) {
        Map<String, Object> structured = new LinkedHashMap<String, Object>();
        if (result == null) {
            structured.put("confidenceStatus", RagConfidenceStatus.LOW_CONFIDENCE.name());
            structured.put("candidateEntities", Collections.emptyList());
            structured.put("citations", Collections.emptyList());
            structured.put("bboxes", Collections.emptyList());
            structured.put("mediaRefs", Collections.emptyList());
            return structured;
        }
        List<RagCitation> citations = result.getCitations() == null
                ? Collections.<RagCitation>emptyList()
                : result.getCitations();
        List<RagBoundingBox> bboxes = new ArrayList<RagBoundingBox>();
        List<RagMediaRef> mediaRefs = new ArrayList<RagMediaRef>();
        Set<String> seenMediaIds = new LinkedHashSet<String>();
        collectUniqueMediaRefs(result.getMediaRefs(), mediaRefs, seenMediaIds);
        for (RagCitation citation : citations) {
            if (citation == null) {
                continue;
            }
            if (citation.getBboxes() != null) {
                bboxes.addAll(citation.getBboxes());
            }
            collectUniqueMediaRefs(citation.getMediaRefs(), mediaRefs, seenMediaIds);
        }

        RagConfidenceStatus status = result.getConfidenceStatus() == null
                ? RagConfidenceStatus.SUFFICIENT
                : result.getConfidenceStatus();
        structured.put("query", result.getQuery());
        structured.put("confidenceStatus", status.name());
        structured.put("candidateEntities", result.getCandidateEntities() == null
                ? Collections.emptyList()
                : result.getCandidateEntities());
        structured.put("citations", citations);
        structured.put("bboxes", bboxes);
        structured.put("mediaRefs", mediaRefs);
        if (result.getUsedCitationIds() != null && !result.getUsedCitationIds().isEmpty()) {
            structured.put("usedCitationIds", result.getUsedCitationIds());
        }
        if (result.getTrace() != null) {
            structured.put("trace", result.getTrace());
        }
        return structured;
    }

    private static String formatReadMoreText(String documentId, List<RagChunk> chunks, int maxChars) {
        StringBuilder out = new StringBuilder();
        Set<String> seenMedia = new LinkedHashSet<String>();
        boolean truncated = false;
        for (RagChunk chunk : chunks) {
            String text = trimToNull(chunk.getDisplayContent());
            if (text == null) {
                text = trimToNull(chunk.getContent());
            }
            if (text == null) {
                continue;
            }
            StringBuilder segment = new StringBuilder();
            if (out.length() > 0) {
                segment.append("\n\n");
            }
            segment.append('[').append(documentId);
            if (chunk.getPageNumber() != null) {
                segment.append(" / p.").append(chunk.getPageNumber());
            }
            if (!isBlank(chunk.getSectionTitle())) {
                segment.append(" / ").append(chunk.getSectionTitle().trim());
            }
            segment.append("]\n").append(text);

            if (chunk.getMediaRefs() != null) {
                for (RagMediaRef ref : chunk.getMediaRefs()) {
                    if (ref == null || isBlank(ref.getAssetId())) {
                        continue;
                    }
                    String assetId = ref.getAssetId().trim();
                    if (seenMedia.add(assetId)) {
                        segment.append("\n[IMG:").append(assetId).append(']');
                        if (!isBlank(ref.getCaption())) {
                            segment.append(' ').append(ref.getCaption().trim());
                        }
                    }
                }
            }

            if (out.length() + segment.length() > maxChars) {
                int remaining = maxChars - out.length();
                if (remaining > 0) {
                    out.append(segment.substring(0, remaining));
                }
                truncated = true;
                break;
            }
            out.append(segment);
        }
        if (truncated) {
            out.append("\n...[truncated]");
        }
        return out.toString();
    }

    private static String synthesizeContextFromCitations(List<RagCitation> citations) {
        StringBuilder sb = new StringBuilder();
        int idx = 1;
        for (RagCitation citation : citations) {
            if (citation == null) {
                continue;
            }
            String snippet = trimToNull(citation.getSnippet());
            if (snippet == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            String cid = trimToNull(citation.getCitationId());
            sb.append('[').append(cid != null ? cid : ("S" + idx)).append("] ");
            String source = trimToNull(citation.getSourceName());
            if (source == null) {
                source = trimToNull(citation.getDocumentId());
            }
            sb.append(source != null ? source : "source");
            if (citation.getPageNumber() != null) {
                sb.append(" / p.").append(citation.getPageNumber());
            }
            if (!isBlank(citation.getSectionTitle())) {
                sb.append(" / ").append(citation.getSectionTitle().trim());
            }
            sb.append('\n').append(snippet);
            idx++;
        }
        return sb.toString();
    }

    private static void appendMissingMediaHints(StringBuilder body,
                                                String existing,
                                                List<RagMediaRef> refs,
                                                Set<String> seenAssetIds) {
        if (refs == null || refs.isEmpty()) {
            return;
        }
        for (RagMediaRef ref : refs) {
            if (ref == null) {
                continue;
            }
            String assetId = trimToNull(ref.getAssetId());
            if (assetId == null || !seenAssetIds.add(assetId)) {
                continue;
            }
            String token = "[IMG:" + assetId + "]";
            if (existing.contains(token)) {
                continue;
            }
            if (body.length() > 0) {
                body.append('\n');
            }
            body.append(token);
            String caption = trimToNull(ref.getCaption());
            if (caption != null) {
                body.append(' ').append(caption);
            }
        }
    }

    private static void collectUniqueMediaRefs(List<RagMediaRef> source,
                                               List<RagMediaRef> target,
                                               Set<String> seenIds) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (RagMediaRef ref : source) {
            if (ref == null) {
                continue;
            }
            String key = trimToNull(ref.getAssetId());
            if (key == null) {
                target.add(ref);
            } else if (seenIds.add(key)) {
                target.add(ref);
            }
        }
    }

    private static String resolveImageInput(MediaAsset asset, String resolvedUrl) {
        byte[] bytes = asset.getBytes();
        if (bytes != null && bytes.length > 0) {
            String mime = isBlank(asset.getMimeType()) ? "image/png" : asset.getMimeType().trim();
            return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
        }
        String originalRef = asset.getOriginalRef();
        if (!isBlank(originalRef)) {
            String trimmed = originalRef.trim();
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("data:")) {
                return trimmed;
            }
        }
        if (!isBlank(resolvedUrl)) {
            return resolvedUrl.trim();
        }
        return null;
    }

    private static String extractResponseText(ChatCompletionResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return null;
        }
        Choice choice = response.getChoices().get(0);
        if (choice == null || choice.getMessage() == null || choice.getMessage().getContent() == null) {
            return null;
        }
        Content content = choice.getMessage().getContent();
        if (!isBlank(content.getText())) {
            return content.getText();
        }
        if (content.getMultiModals() != null) {
            StringBuilder sb = new StringBuilder();
            for (Content.MultiModal part : content.getMultiModals()) {
                if (part != null && !isBlank(part.getText())) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(part.getText().trim());
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        }
        return null;
    }

    private static McpRagToolCallResult errorResult(String message) {
        return McpRagToolCallResult.builder()
                .textContent(message)
                .content(Collections.singletonList(textBlock(message)))
                .structuredContent(Collections.<String, Object>singletonMap("error", message))
                .error(true)
                .build();
    }

    private static Map<String, Object> textBlock(String text) {
        Map<String, Object> block = new LinkedHashMap<String, Object>();
        block.put("type", "text");
        block.put("text", text == null ? "" : text);
        return block;
    }

    private static McpResponse createErrorResponse(Object id, int code, String message) {
        McpError error = new McpError();
        error.setCode(code);
        error.setMessage(message);
        return new McpResponse(id, error);
    }

    private static Map<String, Object> asStringKeyMap(Object value) {
        if (!(value instanceof Map<?, ?>)) {
            return null;
        }
        Map<String, Object> map = new HashMap<String, Object>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (entry.getKey() != null) {
                map.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return map;
    }

    private static Integer intValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Integer.valueOf(((Number) value).intValue());
        }
        try {
            return Integer.valueOf(Integer.parseInt(String.valueOf(value).trim()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String joinNonBlank(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            String trimmed = trimToNull(v);
            if (trimmed == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(trimmed);
        }
        return sb.toString();
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /**
     * Server-side trusted MCP request context populated by transport auth/headers (never from LLM arguments).
     */
    @Data
    @lombok.Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class McpRequestContext {
        private String principal;
        private String tenantId;
        @lombok.Builder.Default
        private List<String> roles = Collections.emptyList();
        @lombok.Builder.Default
        private Map<String, String> headers = Collections.emptyMap();
        @lombok.Builder.Default
        private Map<String, Object> attributes = Collections.emptyMap();

        public static McpRequestContext empty() {
            return McpRequestContext.builder().build();
        }

        /**
         * Builds a server-side {@link McpRequestContext} from HTTP headers by extracting
         * {@code tenantId} from {@code tenantHeader} and comma-separated {@code roles} from {@code rolesHeader}.
         */
        public static McpRequestContext fromHeaders(Map<String, String> headers,
                                                    String tenantHeader,
                                                    String rolesHeader) {
            return fromHeaders(headers, tenantHeader, rolesHeader, null);
        }

        /**
         * Builds a server-side {@link McpRequestContext} from HTTP headers by extracting
         * {@code tenantId}, comma-separated {@code roles}, and {@code principal}.
         */
        public static McpRequestContext fromHeaders(Map<String, String> headers,
                                                    String tenantHeader,
                                                    String rolesHeader,
                                                    String principalHeader) {
            Map<String, String> normalizedHeaders;
            if (headers == null || headers.isEmpty()) {
                normalizedHeaders = Collections.emptyMap();
            } else {
                Map<String, String> copy = new LinkedHashMap<String, String>();
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        copy.put(entry.getKey(), entry.getValue());
                    }
                }
                normalizedHeaders = Collections.unmodifiableMap(copy);
            }
            McpRequestContext temp = McpRequestContext.builder()
                    .headers(normalizedHeaders)
                    .build();
            String tenantId = trimToNull(temp.getHeader(tenantHeader));
            String principal = trimToNull(temp.getHeader(principalHeader));
            String rolesRaw = temp.getHeader(rolesHeader);
            List<String> roles = parseRolesHeader(rolesRaw);
            return McpRequestContext.builder()
                    .principal(principal)
                    .tenantId(tenantId)
                    .roles(roles)
                    .headers(normalizedHeaders)
                    .build();
        }

        private static List<String> parseRolesHeader(String rolesRaw) {
            if (isBlank(rolesRaw)) {
                return Collections.emptyList();
            }
            Set<String> parsed = new LinkedHashSet<String>();
            String[] parts = rolesRaw.split(",");
            for (String part : parts) {
                String trimmed = trimToNull(part);
                if (trimmed != null) {
                    parsed.add(trimmed);
                }
            }
            return parsed.isEmpty()
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(parsed));
        }

        /** Case-insensitive header lookup. */
        public String getHeader(String headerName) {
            if (isBlank(headerName) || headers == null || headers.isEmpty()) {
                return null;
            }
            String exact = headers.get(headerName);
            if (exact != null) {
                return exact;
            }
            String lower = headerName.toLowerCase(Locale.ROOT);
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getKey().toLowerCase(Locale.ROOT).equals(lower)) {
                    return entry.getValue();
                }
            }
            return null;
        }
    }

    /**
     * Dual-channel MCP tool call response: clean text in {@code content} for the LLM plus
     * full structured metadata in {@code structuredContent} for MCP hosts and UIs.
     */
    @Data
    @lombok.Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class McpRagToolCallResult {
        private String textContent;
        @lombok.Builder.Default
        private List<Map<String, Object>> content = Collections.emptyList();
        @lombok.Builder.Default
        private Map<String, Object> structuredContent = Collections.emptyMap();
        private boolean error;

        public Map<String, Object> toMcpPayload() {
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("content", content);
            payload.put("structuredContent", structuredContent);
            payload.put("isError", Boolean.valueOf(error));
            return payload;
        }
    }

    /**
     * Structured response returned by {@link TabularQueryHandler}.
     */
    @Data
    @lombok.Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class TabularQueryResponse {
        private String tableId;
        @lombok.Builder.Default
        private List<String> columns = Collections.emptyList();
        @lombok.Builder.Default
        private List<Map<String, Object>> rows = Collections.emptyList();
        private int totalRowCount;
        private boolean truncated;
        private String summary;
    }

    public static Builder builder(RagService ragService) {
        return new Builder(ragService);
    }

    public static final class Builder {
        private final RagService ragService;
        private String serverName = "ai4j-rag-mcp";
        private String serverVersion = "1.0.0";
        private String dataset;
        private String embeddingModel;
        private int topK = 5;
        private Float minRerankScore;
        private Float confidenceThreshold;
        private Map<String, Object> defaultFilter;
        private FilterExpression defaultFilterExpression;
        private TenantFilterResolver tenantFilterResolver;
        private DocumentChunkStore documentChunkStore;
        private int maxReadMoreChars = DEFAULT_MAX_READ_MORE_CHARS;
        private IChatService visionChatService;
        private String visionModel;
        private MediaAssetStore mediaAssetStore;
        private String visionSystemPrompt = DEFAULT_VISION_SYSTEM_PROMPT;
        private TabularQueryHandler tabularQueryHandler;
        private int defaultTabularLimit = DEFAULT_TABULAR_LIMIT;

        public Builder(RagService ragService) {
            this.ragService = ragService;
        }

        public Builder serverName(String serverName) {
            this.serverName = serverName;
            return this;
        }

        public Builder serverVersion(String serverVersion) {
            this.serverVersion = serverVersion;
            return this;
        }

        public Builder dataset(String dataset) {
            this.dataset = dataset;
            return this;
        }

        public Builder embeddingModel(String embeddingModel) {
            this.embeddingModel = embeddingModel;
            return this;
        }

        public Builder topK(int topK) {
            this.topK = topK;
            return this;
        }

        public Builder minRerankScore(Float minRerankScore) {
            this.minRerankScore = minRerankScore;
            return this;
        }

        public Builder confidenceThreshold(Float confidenceThreshold) {
            this.confidenceThreshold = confidenceThreshold;
            return this;
        }

        public Builder defaultFilter(Map<String, Object> defaultFilter) {
            this.defaultFilter = defaultFilter;
            return this;
        }

        public Builder defaultFilterExpression(FilterExpression defaultFilterExpression) {
            this.defaultFilterExpression = defaultFilterExpression;
            return this;
        }

        public Builder tenantFilterResolver(TenantFilterResolver tenantFilterResolver) {
            this.tenantFilterResolver = tenantFilterResolver;
            return this;
        }

        public Builder documentChunkStore(DocumentChunkStore documentChunkStore) {
            this.documentChunkStore = documentChunkStore;
            return this;
        }

        public Builder maxReadMoreChars(int maxReadMoreChars) {
            this.maxReadMoreChars = maxReadMoreChars;
            return this;
        }

        public Builder visionChatService(IChatService visionChatService) {
            this.visionChatService = visionChatService;
            return this;
        }

        public Builder visionModel(String visionModel) {
            this.visionModel = visionModel;
            return this;
        }

        public Builder mediaAssetStore(MediaAssetStore mediaAssetStore) {
            this.mediaAssetStore = mediaAssetStore;
            return this;
        }

        public Builder visionSystemPrompt(String visionSystemPrompt) {
            this.visionSystemPrompt = visionSystemPrompt;
            return this;
        }

        public Builder tabularQueryHandler(TabularQueryHandler tabularQueryHandler) {
            this.tabularQueryHandler = tabularQueryHandler;
            return this;
        }

        public Builder defaultTabularLimit(int defaultTabularLimit) {
            this.defaultTabularLimit = defaultTabularLimit;
            return this;
        }

        public RagMcpServerAdapter build() {
            return new RagMcpServerAdapter(this);
        }
    }
}
