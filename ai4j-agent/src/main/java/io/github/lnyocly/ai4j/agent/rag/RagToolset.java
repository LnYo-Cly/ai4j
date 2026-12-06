package io.github.lnyocly.ai4j.agent.rag;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.StaticToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.agent.util.AgentJson;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAssetStore;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Unified, KV-Cache-Safe fixed-schema RAG toolset bundle returning deterministically sorted
 * {@link Tool} definitions and a composite {@link TraceableToolExecutor}:
 * <ul>
 *   <li>{@code knowledge_search} (via {@link RagTool})</li>
 *   <li>{@code knowledge_read_more} (when {@link DocumentChunkStore} is configured; enforces
 *       server-side {@link FilterExpression}/ACL via {@link FilterEvaluator#matches})</li>
 *   <li>{@code inspect_image} (when {@link VisionInspectTool} or VLM + {@link MediaAssetStore} is configured)</li>
 *   <li>{@code tabular_query} (when {@link TabularQueryTool} or {@link TabularDataSource} is configured)</li>
 * </ul>
 *
 * <p>Deterministic alphabetical sorting of {@link #tools()} and parameter properties guarantees
 * byte-identical tool schemas across turns, preventing KV-cache invalidation.</p>
 */
public class RagToolset {

    public static final String READ_MORE_TOOL_NAME = "knowledge_read_more";
    public static final String GREP_TOOL_NAME = KnowledgeGrepTool.DEFAULT_TOOL_NAME;
    public static final String READ_MORE_DESCRIPTION =
            "Read adjacent pages or a full section of a previously retrieved document by document_id. "
                    + "Provide page_number (with optional page_window) or section_title to expand context.";
    public static final int DEFAULT_MAX_READ_MORE_CHARS = 12000;

    private final List<Tool> sortedTools;
    private final Map<String, TraceableToolExecutor> executorsByName;
    private final RagTool ragTool;
    private final VisionInspectTool visionInspectTool;
    private final TabularQueryTool tabularQueryTool;
    private final KnowledgeGrepTool knowledgeGrepTool;

    private RagToolset(List<Tool> tools,
                       Map<String, TraceableToolExecutor> executorsByName,
                       RagTool ragTool,
                       VisionInspectTool visionInspectTool,
                       TabularQueryTool tabularQueryTool,
                       KnowledgeGrepTool knowledgeGrepTool) {
        List<Tool> copy = new ArrayList<Tool>(tools);
        Collections.sort(copy, new Comparator<Tool>() {
            @Override
            public int compare(Tool a, Tool b) {
                String na = a == null || a.getFunction() == null || a.getFunction().getName() == null
                        ? "" : a.getFunction().getName();
                String nb = b == null || b.getFunction() == null || b.getFunction().getName() == null
                        ? "" : b.getFunction().getName();
                return na.compareTo(nb);
            }
        });
        this.sortedTools = Collections.unmodifiableList(copy);
        this.executorsByName = Collections.unmodifiableMap(new LinkedHashMap<String, TraceableToolExecutor>(executorsByName));
        this.ragTool = ragTool;
        this.visionInspectTool = visionInspectTool;
        this.tabularQueryTool = tabularQueryTool;
        this.knowledgeGrepTool = knowledgeGrepTool;
    }

    /** Deterministically sorted (alphabetical by function name) fixed-schema tool definitions. */
    public List<Tool> tools() {
        return sortedTools;
    }

    /** Convenience {@link AgentToolRegistry} wrapping {@link #tools()}. */
    public AgentToolRegistry toolRegistry() {
        return new StaticToolRegistry(new ArrayList<Object>(sortedTools));
    }

    /** Composite {@link TraceableToolExecutor} routing to the configured sub-tools and propagating sub-traces. */
    public TraceableToolExecutor executor() {
        return new CompositeRagToolExecutor(executorsByName);
    }

    public RagTool getRagTool() {
        return ragTool;
    }

    public VisionInspectTool getVisionInspectTool() {
        return visionInspectTool;
    }

    public TabularQueryTool getTabularQueryTool() {
        return tabularQueryTool;
    }

    public KnowledgeGrepTool getKnowledgeGrepTool() {
        return knowledgeGrepTool;
    }

    private static Tool buildReadMoreTool(String toolName, String description) {
        Tool.Function fn = new Tool.Function();
        fn.setName(toolName);
        fn.setDescription(description);

        Tool.Function.Parameter param = new Tool.Function.Parameter();
        param.setType("object");
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();

        Tool.Function.Property docIdProp = new Tool.Function.Property();
        docIdProp.setType("string");
        docIdProp.setDescription("Document ID from a retrieved citation or search result.");
        props.put("document_id", docIdProp);

        Tool.Function.Property pageNumberProp = new Tool.Function.Property();
        pageNumberProp.setType("integer");
        pageNumberProp.setDescription("Optional 1-based page number to read.");
        props.put("page_number", pageNumberProp);

        Tool.Function.Property pageWindowProp = new Tool.Function.Property();
        pageWindowProp.setType("integer");
        pageWindowProp.setDescription("Optional number of adjacent pages before and after page_number (0-3, default 0).");
        props.put("page_window", pageWindowProp);

        Tool.Function.Property sectionProp = new Tool.Function.Property();
        sectionProp.setType("string");
        sectionProp.setDescription("Optional section title or heading to read in full.");
        props.put("section_title", sectionProp);

        param.setProperties(props);
        param.setRequired(Collections.singletonList("document_id"));
        fn.setParameters(param);
        return new Tool("function", fn);
    }

    private static final class CompositeRagToolExecutor implements TraceableToolExecutor {
        private final Map<String, TraceableToolExecutor> executorsByName;
        private final ThreadLocal<Object> lastTrace = new ThreadLocal<Object>();

        CompositeRagToolExecutor(Map<String, TraceableToolExecutor> executorsByName) {
            this.executorsByName = executorsByName;
        }

        @Override
        public String execute(AgentToolCall call) throws Exception {
            String toolName = call == null ? null : call.getName();
            TraceableToolExecutor delegate = toolName == null ? null : executorsByName.get(toolName);
            if (delegate == null) {
                lastTrace.remove();
                throw new IllegalArgumentException("No RAG tool executor found for tool: " + toolName);
            }
            try {
                String result = delegate.execute(call);
                lastTrace.set(delegate.lastTrace());
                return result;
            } catch (Exception e) {
                lastTrace.remove();
                throw e;
            }
        }

        @Override
        public Object lastTrace() {
            return lastTrace.get();
        }
    }

    private static final class ReadMoreToolExecutor implements TraceableToolExecutor {
        private final DocumentChunkStore chunkStore;
        private final String dataset;
        private final FilterExpression combinedFilter;
        private final Supplier<FilterExpression> filterExpressionSupplier;
        private final int maxChars;
        private final ThreadLocal<ReadMoreTrace> lastTrace = new ThreadLocal<ReadMoreTrace>();

        ReadMoreToolExecutor(DocumentChunkStore chunkStore,
                             String dataset,
                             FilterExpression combinedFilter,
                             Supplier<FilterExpression> filterExpressionSupplier,
                             int maxChars) {
            this.chunkStore = chunkStore;
            this.dataset = dataset;
            this.combinedFilter = combinedFilter;
            this.filterExpressionSupplier = filterExpressionSupplier;
            this.maxChars = maxChars <= 0 ? DEFAULT_MAX_READ_MORE_CHARS : maxChars;
        }

        @Override
        public String execute(AgentToolCall call) throws Exception {
            String arguments = call == null ? null : call.getArguments();
            ObjectNode args = isBlank(arguments) ? null : AgentJson.parseObjectStrictOrNull(arguments);
            String documentId = AgentJson.text(args, "document_id");
            if (isBlank(documentId)) {
                lastTrace.remove();
                return "TOOL_ERROR: document_id is required";
            }
            String trimmedDocId = documentId.trim();
            Integer pageNumber = AgentJson.integer(args, "page_number");
            Integer pageWindow = AgentJson.integer(args, "page_window");
            String sectionTitle = trimToNull(AgentJson.text(args, "section_title"));

            FilterExpression dynamicFilter = filterExpressionSupplier == null ? null : filterExpressionSupplier.get();
            FilterExpression effectiveFilter = FilterExpression.and(combinedFilter, dynamicFilter);

            List<RagChunk> rawChunks = fetchCandidates(trimmedDocId, pageNumber, pageWindow, sectionTitle);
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

            ReadMoreTrace trace = ReadMoreTrace.builder()
                    .documentId(trimmedDocId)
                    .pageNumber(pageNumber)
                    .sectionTitle(sectionTitle)
                    .returnedChunkCount(authorized.size())
                    .filteredOutCount(filteredOut)
                    .chunks(authorized)
                    .build();
            lastTrace.set(trace);

            if (authorized.isEmpty()) {
                if (filteredOut > 0) {
                    return "Access denied or no authorized content available for document: " + trimmedDocId;
                }
                return "No additional content found for document: " + trimmedDocId;
            }
            return formatChunks(trimmedDocId, authorized, maxChars);
        }

        @Override
        public Object lastTrace() {
            return lastTrace.get();
        }

        private List<RagChunk> fetchCandidates(String documentId,
                                               Integer pageNumber,
                                               Integer pageWindow,
                                               String sectionTitle) throws Exception {
            if (pageNumber != null && pageNumber.intValue() > 0) {
                int window = pageWindow == null ? 0 : Math.max(0, Math.min(3, pageWindow.intValue()));
                int startPage = Math.max(1, pageNumber.intValue() - window);
                int endPage = pageNumber.intValue() + window;
                Map<String, RagChunk> dedup = new LinkedHashMap<String, RagChunk>();
                int anonCounter = 0;
                for (int p = startPage; p <= endPage; p++) {
                    List<RagChunk> pageChunks = chunkStore.listByDocumentAndPage(dataset, documentId, p);
                    if (pageChunks == null) {
                        continue;
                    }
                    for (RagChunk chunk : pageChunks) {
                        if (chunk == null) {
                            continue;
                        }
                        String key = isBlank(chunk.getChunkId()) ? ("anon-" + (anonCounter++)) : chunk.getChunkId().trim();
                        if (!dedup.containsKey(key)) {
                            dedup.put(key, chunk);
                        }
                    }
                }
                return new ArrayList<RagChunk>(dedup.values());
            }
            if (sectionTitle != null) {
                List<RagChunk> sectionChunks = chunkStore.listByDocumentAndSection(dataset, documentId, sectionTitle);
                return sectionChunks == null ? Collections.<RagChunk>emptyList() : sectionChunks;
            }
            List<RagChunk> allChunks = chunkStore.listByDocument(dataset, documentId);
            return allChunks == null ? Collections.<RagChunk>emptyList() : allChunks;
        }

        private static String formatChunks(String documentId, List<RagChunk> chunks, int maxChars) {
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
    }

    @Data
    @lombok.Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ReadMoreTrace {
        private String documentId;
        private Integer pageNumber;
        private String sectionTitle;
        private int returnedChunkCount;
        private int filteredOutCount;
        private List<RagChunk> chunks;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static Builder builder(RagService ragService) {
        return new Builder().ragService(ragService);
    }

    public static final class Builder {
        private RagTool ragTool;
        private RagService ragService;
        private String dataset;
        private String embeddingModel;
        private int topK = 5;
        private Map<String, Object> filter;
        private FilterExpression filterExpression;
        private Supplier<FilterExpression> filterExpressionSupplier;
        private Float minRerankScore;
        private Float confidenceThreshold;
        private String searchToolName = RagTool.DEFAULT_TOOL_NAME;
        private String searchToolDescription = RagTool.DEFAULT_DESCRIPTION;

        private DocumentChunkStore documentChunkStore;
        private String readMoreToolName = READ_MORE_TOOL_NAME;
        private String readMoreDescription = READ_MORE_DESCRIPTION;
        private int maxReadMoreChars = DEFAULT_MAX_READ_MORE_CHARS;

        private VisionInspectTool visionInspectTool;
        private IChatService visionChatService;
        private String visionModel;
        private MediaAssetStore mediaAssetStore;

        private TabularQueryTool tabularQueryTool;
        private TabularDataSource tabularDataSource;

        private KnowledgeGrepTool knowledgeGrepTool;
        private KnowledgeGrepDataSource knowledgeGrepDataSource;

        public Builder ragTool(RagTool ragTool) {
            this.ragTool = ragTool;
            return this;
        }

        public Builder ragService(RagService ragService) {
            this.ragService = ragService;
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

        public Builder filter(Map<String, Object> filter) {
            this.filter = filter;
            return this;
        }

        public Builder filterExpression(FilterExpression filterExpression) {
            this.filterExpression = filterExpression;
            return this;
        }

        /**
         * Bind a dynamic per-request server-side ACL/metadata filter supplier propagated to both
         * {@code knowledge_search} ({@link RagTool}) and {@code knowledge_read_more} so a single
         * shared {@code RagToolset} instance safely isolates multiple tenants.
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

        public Builder searchToolName(String searchToolName) {
            this.searchToolName = searchToolName;
            return this;
        }

        public Builder searchToolDescription(String searchToolDescription) {
            this.searchToolDescription = searchToolDescription;
            return this;
        }

        public Builder documentChunkStore(DocumentChunkStore documentChunkStore) {
            this.documentChunkStore = documentChunkStore;
            return this;
        }

        public Builder readMoreToolName(String readMoreToolName) {
            this.readMoreToolName = readMoreToolName;
            return this;
        }

        public Builder readMoreDescription(String readMoreDescription) {
            this.readMoreDescription = readMoreDescription;
            return this;
        }

        public Builder maxReadMoreChars(int maxReadMoreChars) {
            this.maxReadMoreChars = maxReadMoreChars;
            return this;
        }

        public Builder visionInspectTool(VisionInspectTool visionInspectTool) {
            this.visionInspectTool = visionInspectTool;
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

        public Builder tabularQueryTool(TabularQueryTool tabularQueryTool) {
            this.tabularQueryTool = tabularQueryTool;
            return this;
        }

        public Builder tabularDataSource(TabularDataSource tabularDataSource) {
            this.tabularDataSource = tabularDataSource;
            return this;
        }

        public Builder knowledgeGrepTool(KnowledgeGrepTool knowledgeGrepTool) {
            this.knowledgeGrepTool = knowledgeGrepTool;
            return this;
        }

        public Builder knowledgeGrepDataSource(KnowledgeGrepDataSource knowledgeGrepDataSource) {
            this.knowledgeGrepDataSource = knowledgeGrepDataSource;
            return this;
        }

        public RagToolset build() {
            List<Tool> tools = new ArrayList<Tool>();
            Map<String, TraceableToolExecutor> executors = new LinkedHashMap<String, TraceableToolExecutor>();

            FilterExpression builderStaticFilter = FilterExpression.combine(this.filterExpression, this.filter);

            RagTool resolvedRagTool = this.ragTool;
            if (resolvedRagTool == null && this.ragService != null) {
                resolvedRagTool = RagTool.builder(this.ragService)
                        .dataset(this.dataset)
                        .embeddingModel(this.embeddingModel)
                        .topK(this.topK)
                        .filter(this.filter)
                        .filterExpression(this.filterExpression)
                        .filterExpressionSupplier(this.filterExpressionSupplier)
                        .minRerankScore(this.minRerankScore)
                        .confidenceThreshold(this.confidenceThreshold)
                        .name(this.searchToolName)
                        .description(this.searchToolDescription)
                        .build();
            } else if (resolvedRagTool != null
                    && (builderStaticFilter != null || this.filterExpressionSupplier != null)) {
                resolvedRagTool = resolvedRagTool.withAdditionalFilter(
                        builderStaticFilter, this.filterExpressionSupplier);
            }

            if (resolvedRagTool != null) {
                tools.add(resolvedRagTool.tool());
                executors.put(resolvedRagTool.getName(), resolvedRagTool.traceableExecutor());
            }

            FilterExpression ragToolStaticFilter = resolvedRagTool == null
                    ? null
                    : FilterExpression.combine(resolvedRagTool.getFilterExpression(), resolvedRagTool.getFilter());
            FilterExpression combinedStaticFilter = resolvedRagTool != null
                    ? ragToolStaticFilter
                    : builderStaticFilter;
            Supplier<FilterExpression> combinedSupplier = resolvedRagTool != null
                    ? resolvedRagTool.getFilterExpressionSupplier()
                    : this.filterExpressionSupplier;

            String effectiveDataset = !isBlank(this.dataset)
                    ? this.dataset.trim()
                    : (resolvedRagTool != null ? resolvedRagTool.getDataset() : null);

            if (this.documentChunkStore != null) {
                if (isBlank(effectiveDataset)) {
                    throw new IllegalArgumentException("dataset is required when documentChunkStore is configured");
                }
                String rmName = isBlank(this.readMoreToolName) ? READ_MORE_TOOL_NAME : this.readMoreToolName.trim();
                String rmDesc = isBlank(this.readMoreDescription) ? READ_MORE_DESCRIPTION : this.readMoreDescription;
                tools.add(buildReadMoreTool(rmName, rmDesc));
                executors.put(rmName, new ReadMoreToolExecutor(
                        this.documentChunkStore, effectiveDataset, combinedStaticFilter, combinedSupplier, this.maxReadMoreChars));
            }

            VisionInspectTool resolvedVisionTool = this.visionInspectTool;
            if (resolvedVisionTool == null
                    && this.visionChatService != null
                    && !isBlank(this.visionModel)
                    && this.mediaAssetStore != null) {
                resolvedVisionTool = VisionInspectTool.builder(this.visionChatService)
                        .visionModel(this.visionModel)
                        .mediaAssetStore(this.mediaAssetStore)
                        .documentChunkStore(this.documentChunkStore)
                        .dataset(effectiveDataset)
                        .filterExpression(combinedStaticFilter)
                        .filterExpressionSupplier(combinedSupplier)
                        .build();
            } else if (resolvedVisionTool != null
                    && (combinedStaticFilter != null || combinedSupplier != null || this.documentChunkStore != null)) {
                resolvedVisionTool = resolvedVisionTool.withAcl(
                        this.documentChunkStore, effectiveDataset, combinedStaticFilter, combinedSupplier);
            }
            if (resolvedVisionTool != null) {
                tools.add(resolvedVisionTool.tool());
                executors.put(resolvedVisionTool.getName(), resolvedVisionTool.executor());
            }

            TabularQueryTool resolvedTabularTool = this.tabularQueryTool;
            if (resolvedTabularTool == null && this.tabularDataSource != null) {
                resolvedTabularTool = TabularQueryTool.builder(this.tabularDataSource)
                        .filterExpression(combinedStaticFilter)
                        .filterExpressionSupplier(combinedSupplier)
                        .build();
            } else if (resolvedTabularTool != null && (combinedStaticFilter != null || combinedSupplier != null)) {
                resolvedTabularTool = resolvedTabularTool.withAdditionalFilter(combinedStaticFilter, combinedSupplier);
            }
            if (resolvedTabularTool != null) {
                tools.add(resolvedTabularTool.tool());
                executors.put(resolvedTabularTool.getName(), resolvedTabularTool.executor());
            }

            KnowledgeGrepTool resolvedGrepTool = this.knowledgeGrepTool;
            if (resolvedGrepTool == null && this.knowledgeGrepDataSource != null) {
                resolvedGrepTool = KnowledgeGrepTool.builder(this.knowledgeGrepDataSource)
                        .filterExpression(combinedStaticFilter)
                        .filterExpressionSupplier(combinedSupplier)
                        .build();
            } else if (resolvedGrepTool != null && (combinedStaticFilter != null || combinedSupplier != null)) {
                resolvedGrepTool = resolvedGrepTool.withAdditionalFilter(combinedStaticFilter, combinedSupplier);
            }
            if (resolvedGrepTool != null) {
                tools.add(resolvedGrepTool.tool());
                executors.put(resolvedGrepTool.getName(), resolvedGrepTool.executor());
            }

            if (tools.isEmpty()) {
                throw new IllegalArgumentException("At least one RAG tool must be configured in RagToolset");
            }
            return new RagToolset(tools, executors, resolvedRagTool, resolvedVisionTool, resolvedTabularTool, resolvedGrepTool);
        }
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
}
