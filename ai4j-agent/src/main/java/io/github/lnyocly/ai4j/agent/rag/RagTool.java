package io.github.lnyocly.ai4j.agent.rag;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.agent.util.AgentJson;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 把 {@link RagService} 包成一个 agent tool：agent 调用此 tool 时检索知识库，
 * 返回组装好的上下文（带 [S1]/[S2] 引用与 [IMG:assetId] 提示）给模型。
 *
 * <p>关键价值：一旦 RAG 作为 agent tool，检索/重排就是 agent 的一个 TOOL 节点，
 * 会被 {@code IoCaptureAgentListener} 自动捕获 → 进入 agent 的统一可观测链路
 * （重放/恢复/审计），不再与 agent 可观测割裂。
 *
 * <p>服务端绑定安全过滤：多租户/ACL 过滤条件（{@link Builder#filter(Map)}、
 * {@link Builder#filterExpression(FilterExpression)} 与
 * {@link Builder#filterExpressionSupplier(Supplier)}）严格绑定在服务端，永不暴露在
 * tool JSON schema 中；模型侧仅允许传入 {@code query} 与可选的 {@code entity_hint}。
 * 原始 PDF 坐标（bboxes）与媒体预览 URL 仅保留在 {@link TraceableToolExecutor#lastTrace()}
 * 暴露的完整 {@link RagResult} 中，避免污染 LLM 上下文 token。
 */
public class RagTool {

    public static final String DEFAULT_TOOL_NAME = "knowledge_search";
    public static final String DEFAULT_DESCRIPTION =
            "Search the knowledge base for relevant context to answer the user's question. "
                    + "Input: {\"query\": \"the question\", \"entity_hint\": \"optional product model or entity\"}. "
                    + "Returns assembled context with [S1] citations and optional [IMG:assetId] visual hints.";

    private final RagService ragService;
    private final String dataset;
    private final String embeddingModel;
    private final int topK;
    private final Map<String, Object> filter;
    private final FilterExpression filterExpression;
    private final Supplier<FilterExpression> filterExpressionSupplier;
    private final Float minRerankScore;
    private final Float confidenceThreshold;
    private final String name;
    private final String description;

    public RagTool(RagService ragService, String dataset, String embeddingModel, int topK) {
        this(ragService, dataset, embeddingModel, topK,
                DEFAULT_TOOL_NAME,
                "Search the knowledge base for relevant context to answer the user's question. "
                        + "Input: {\"query\": \"the question\"}. Returns assembled context with citations.");
    }

    public RagTool(RagService ragService, String dataset, String embeddingModel, int topK,
                   Map<String, Object> filter) {
        this(ragService, dataset, embeddingModel, topK,
                DEFAULT_TOOL_NAME,
                "Search the knowledge base for relevant context to answer the user's question. "
                        + "Input: {\"query\": \"the question\"}. Returns assembled context with citations.",
                filter);
    }

    public RagTool(RagService ragService, String dataset, String embeddingModel, int topK,
                   String name, String description) {
        this(ragService, dataset, embeddingModel, topK, name, description, null);
    }

    public RagTool(RagService ragService, String dataset, String embeddingModel, int topK,
                   String name, String description, Map<String, Object> filter) {
        this(ragService, dataset, embeddingModel, topK, name, description, filter, null, null, null);
    }

    public RagTool(RagService ragService,
                   String dataset,
                   String embeddingModel,
                   int topK,
                   String name,
                   String description,
                   Map<String, Object> filter,
                   FilterExpression filterExpression,
                   Float minRerankScore,
                   Float confidenceThreshold) {
        this(ragService, dataset, embeddingModel, topK, name, description,
                filter, filterExpression, null, minRerankScore, confidenceThreshold);
    }

    public RagTool(RagService ragService,
                   String dataset,
                   String embeddingModel,
                   int topK,
                   String name,
                   String description,
                   Map<String, Object> filter,
                   FilterExpression filterExpression,
                   Supplier<FilterExpression> filterExpressionSupplier,
                   Float minRerankScore,
                   Float confidenceThreshold) {
        if (ragService == null) {
            throw new IllegalArgumentException("ragService is required");
        }
        if (dataset == null || dataset.trim().isEmpty()) {
            throw new IllegalArgumentException("dataset is required");
        }
        if (embeddingModel == null || embeddingModel.trim().isEmpty()) {
            throw new IllegalArgumentException("embeddingModel is required");
        }
        this.ragService = ragService;
        this.dataset = dataset;
        this.embeddingModel = embeddingModel;
        this.topK = topK <= 0 ? 5 : topK;
        this.filter = filter == null || filter.isEmpty()
                ? null
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(filter));
        this.filterExpression = filterExpression;
        this.filterExpressionSupplier = filterExpressionSupplier;
        this.minRerankScore = minRerankScore;
        this.confidenceThreshold = confidenceThreshold;
        this.name = name == null || name.trim().isEmpty() ? DEFAULT_TOOL_NAME : name.trim();
        this.description = description == null || description.trim().isEmpty() ? DEFAULT_DESCRIPTION : description;
    }

    public String getName() {
        return name;
    }

    public String getDataset() {
        return dataset;
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public int getTopK() {
        return topK;
    }

    public Map<String, Object> getFilter() {
        return filter;
    }

    public FilterExpression getFilterExpression() {
        return filterExpression;
    }

    public Supplier<FilterExpression> getFilterExpressionSupplier() {
        return filterExpressionSupplier;
    }

    public Float getMinRerankScore() {
        return minRerankScore;
    }

    public Float getConfidenceThreshold() {
        return confidenceThreshold;
    }

    /**
     * OpenAI function schema（agent 调用契约）。
     * 采用固定字母序属性（{@code entity_hint}, {@code query}）保证 KV-Cache 前缀稳定，
     * 绝不暴露服务端固定的 {@code filter} / {@code filterExpression}。
     */
    public Tool tool() {
        Tool.Function fn = new Tool.Function();
        fn.setName(name);
        fn.setDescription(description);
        Tool.Function.Parameter param = new Tool.Function.Parameter();
        param.setType("object");
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();

        Tool.Function.Property entityHintProp = new Tool.Function.Property();
        entityHintProp.setType("string");
        entityHintProp.setDescription(
                "Optional product model, entity name, or version hint to narrow retrieval (e.g. 'XR-3000 Pro').");
        props.put("entity_hint", entityHintProp);

        Tool.Function.Property queryProp = new Tool.Function.Property();
        queryProp.setType("string");
        queryProp.setDescription("The user's question to search in the knowledge base");
        props.put("query", queryProp);

        param.setProperties(props);
        param.setRequired(Collections.singletonList("query"));
        fn.setParameters(param);
        return new Tool("function", fn);
    }

    /**
     * ToolExecutor：从 arguments 取 query 与可选 entity_hint → {@code RagService.search} → 返回精简上下文。
     * 完整检索结果（hits/citations/bboxes/mediaRefs/trace）通过 {@link TraceableToolExecutor#lastTrace()} 暴露给
     * IoCapture，TOOL 节点不再只是 context 字符串黑盒。
     */
    public ToolExecutor executor() {
        return new RagToolExecutor();
    }

    /** Typed accessor returning the same {@link TraceableToolExecutor} implementation. */
    public TraceableToolExecutor traceableExecutor() {
        return new RagToolExecutor();
    }

    /**
     * Returns a copy of this {@code RagTool} whose effective filter is AND-combined with the
     * supplied additional static filter expression and/or dynamic filter supplier.
     */
    public RagTool withAdditionalFilter(FilterExpression extraFilterExpression,
                                        final Supplier<FilterExpression> extraFilterSupplier) {
        if (extraFilterExpression == null && extraFilterSupplier == null) {
            return this;
        }
        FilterExpression mergedExpr = FilterExpression.and(this.filterExpression, extraFilterExpression);
        final Supplier<FilterExpression> baseSupplier = this.filterExpressionSupplier;
        Supplier<FilterExpression> mergedSupplier;
        if (baseSupplier == null) {
            mergedSupplier = extraFilterSupplier;
        } else if (extraFilterSupplier == null) {
            mergedSupplier = baseSupplier;
        } else {
            mergedSupplier = new Supplier<FilterExpression>() {
                @Override
                public FilterExpression get() {
                    return FilterExpression.and(baseSupplier.get(), extraFilterSupplier.get());
                }
            };
        }
        return new RagTool(
                ragService,
                dataset,
                embeddingModel,
                topK,
                name,
                description,
                filter,
                mergedExpr,
                mergedSupplier,
                minRerankScore,
                confidenceThreshold);
    }

    /**
     * 格式化面向 LLM 的精简工具文本输出：
     * <ul>
     *   <li>{@code LOW_CONFIDENCE} 前置 {@code [CONFIDENCE: LOW_CONFIDENCE]}</li>
     *   <li>{@code AMBIGUOUS_ENTITIES} 前置 {@code [CONFIDENCE: AMBIGUOUS_ENTITIES | candidates: ...]}</li>
     *   <li>保留 {@code [S1]} 上下文与 {@code [IMG:assetId]} 视觉资产提示</li>
     *   <li>绝不向 LLM token 中倾倒 PDF {@code bboxes} 或完整媒体 URL</li>
     * </ul>
     */
    public static String formatLlmContext(RagResult result) {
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
                out.append("[CONFIDENCE: AMBIGUOUS_ENTITIES | candidates: ").append(candidates).append("]");
            } else {
                out.append("[CONFIDENCE: AMBIGUOUS_ENTITIES]");
            }
        }

        String contextBody = result.getContext();
        if ((contextBody == null || contextBody.trim().isEmpty())
                && result.getCitations() != null && !result.getCitations().isEmpty()) {
            contextBody = synthesizeContextFromCitations(result.getCitations());
        }

        StringBuilder body = new StringBuilder();
        if (contextBody != null && !contextBody.isEmpty()) {
            body.append(contextBody);
        }

        appendMissingMediaHints(body, result);

        if (body.length() > 0) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(body);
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
            String section = trimToNull(citation.getSectionTitle());
            if (section != null) {
                sb.append(" / ").append(section);
            }
            String entity = trimToNull(citation.getEntityLabel());
            if (entity != null) {
                sb.append(" / ").append(entity);
            }
            sb.append('\n').append(snippet);
            idx++;
        }
        return sb.toString();
    }

    private static void appendMissingMediaHints(StringBuilder body, RagResult result) {
        Set<String> seenAssetIds = new LinkedHashSet<String>();
        String existing = body.toString();
        collectMissingMediaHints(body, existing, result.getMediaRefs(), seenAssetIds);
        if (result.getCitations() != null) {
            for (RagCitation citation : result.getCitations()) {
                if (citation != null) {
                    collectMissingMediaHints(body, existing, citation.getMediaRefs(), seenAssetIds);
                }
            }
        }
    }

    private static void collectMissingMediaHints(StringBuilder body,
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

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 具名 executor：执行检索并把 {@link RagResult}（含 hits/citations/bboxes/mediaRefs/RagTrace）作为 sub-trace
     * 暴露给 IoCapture，使「RAG 检索内部步骤」在 agent trace 里可见。ThreadLocal 保证并行 tool
     * 调用时每线程的 lastTrace 独立（{@link TraceableToolExecutor} 文档要求）。
     */
    private class RagToolExecutor implements TraceableToolExecutor {
        private final ThreadLocal<RagResult> lastResult = new ThreadLocal<RagResult>();

        @Override
        public String execute(AgentToolCall call) throws Exception {
            String arguments = call == null ? null : call.getArguments();
            ObjectNode argsObj = arguments == null || arguments.trim().isEmpty()
                    ? null
                    : AgentJson.parseObjectStrictOrNull(arguments);
            String query = AgentJson.text(argsObj, "query");
            if (query == null || query.trim().isEmpty()) {
                lastResult.remove();
                return "";
            }
            String entityHint = trimToNull(AgentJson.text(argsObj, "entity_hint"));

            FilterExpression dynamicFilter = filterExpressionSupplier == null ? null : filterExpressionSupplier.get();
            FilterExpression effectiveFilter = FilterExpression.and(filterExpression, dynamicFilter);

            RagQuery.RagQueryBuilder queryBuilder = RagQuery.builder()
                    .query(query)
                    .dataset(dataset)
                    .embeddingModel(embeddingModel)
                    .topK(Integer.valueOf(topK))
                    .filter(filter == null ? null : new HashMap<String, Object>(filter))
                    .filterExpression(effectiveFilter)
                    .minRerankScore(minRerankScore)
                    .confidenceThreshold(confidenceThreshold);
            if (entityHint != null) {
                queryBuilder.entityHints(Collections.singletonList(entityHint));
            }

            RagResult result = ragService.search(queryBuilder.build());
            lastResult.set(result);
            return formatLlmContext(result);
        }

        @Override
        public Object lastTrace() {
            return lastResult.get();
        }
    }

    public static Builder builder(RagService ragService) {
        return new Builder(ragService);
    }

    public static class Builder {
        private final RagService ragService;
        private String dataset;
        private String embeddingModel;
        private int topK = 5;
        private Map<String, Object> filter;
        private FilterExpression filterExpression;
        private Supplier<FilterExpression> filterExpressionSupplier;
        private Float minRerankScore;
        private Float confidenceThreshold;
        private String name = DEFAULT_TOOL_NAME;
        private String description = DEFAULT_DESCRIPTION;

        public Builder(RagService ragService) {
            this.ragService = ragService;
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

        /**
         * Bind a fixed server-side exact equality retrieval filter. This filter is not exposed in
         * the tool input schema and cannot be changed by model-provided arguments.
         */
        public Builder filter(Map<String, Object> filter) {
            this.filter = filter;
            return this;
        }

        /**
         * Bind a fixed server-side expressive metadata/ACL filter AST (multi-role ACLs, validity
         * windows, boolean logic). Never exposed in the tool schema.
         */
        public Builder filterExpression(FilterExpression filterExpression) {
            this.filterExpression = filterExpression;
            return this;
        }

        /**
         * Bind a dynamic per-request server-side ACL/metadata filter supplier (e.g. reading from
         * {@link ThreadLocal} or security context on each invocation). Intersected via logical
         * {@code AND} with any static {@link #filterExpression(FilterExpression)} on every search
         * so a singleton {@code RagTool} safely serves multiple tenants. Never exposed in the tool
         * schema.
         */
        public Builder filterExpressionSupplier(Supplier<FilterExpression> filterExpressionSupplier) {
            this.filterExpressionSupplier = filterExpressionSupplier;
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

        public Builder name(String name) {
            this.name = name;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public RagTool build() {
            return new RagTool(
                    ragService,
                    dataset,
                    embeddingModel,
                    topK,
                    name,
                    description,
                    filter,
                    filterExpression,
                    filterExpressionSupplier,
                    minRerankScore,
                    confidenceThreshold);
        }
    }
}
