package io.github.lnyocly.ai4j.flowgram.springboot.node;

import io.github.lnyocly.ai4j.agent.flowgram.FlowGramNodeExecutionContext;
import io.github.lnyocly.ai4j.agent.flowgram.FlowGramNodeExecutionResult;
import io.github.lnyocly.ai4j.agent.flowgram.FlowGramNodeExecutor;
import io.github.lnyocly.ai4j.flowgram.springboot.support.FlowGramJsonSupport;
import io.github.lnyocly.ai4j.rag.DefaultRagService;
import io.github.lnyocly.ai4j.rag.DenseRetriever;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagContextAssembler;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagScoreDetail;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.RagTrace;
import io.github.lnyocly.ai4j.rag.Reranker;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.factory.AiServiceRegistry;
import io.github.lnyocly.ai4j.vector.store.VectorStore;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * FlowGram {@code KNOWLEDGE} node executor.
 *
 * <p>Prefers an auto-configured or injected {@link RagService} (supporting hybrid retrieval,
 * reranking, parent-child expansion, entity routing, and confidence assessment) while preserving
 * the backward-compatible {@link VectorStore} constructor when no {@link RagService} bean is
 * present. Malformed JSON {@code filter} inputs fail closed with {@link IllegalArgumentException}
 * instead of silently dropping metadata filters.</p>
 */
public class FlowGramKnowledgeRetrieveNodeExecutor implements FlowGramNodeExecutor {

    private final RagService ragService;
    private final AiServiceRegistry aiServiceRegistry;
    private final VectorStore vectorStore;
    private final Reranker reranker;
    private final RagContextAssembler contextAssembler;

    public FlowGramKnowledgeRetrieveNodeExecutor(RagService ragService) {
        this(ragService, null, null, null, null);
    }

    public FlowGramKnowledgeRetrieveNodeExecutor(RagService ragService,
                                                 AiServiceRegistry aiServiceRegistry,
                                                 VectorStore vectorStore,
                                                 Reranker reranker,
                                                 RagContextAssembler contextAssembler) {
        if (ragService == null && (aiServiceRegistry == null || vectorStore == null)) {
            throw new IllegalArgumentException("Either ragService or (aiServiceRegistry + vectorStore) is required");
        }
        this.ragService = ragService;
        this.aiServiceRegistry = aiServiceRegistry;
        this.vectorStore = vectorStore;
        this.reranker = reranker;
        this.contextAssembler = contextAssembler;
    }

    public FlowGramKnowledgeRetrieveNodeExecutor(AiServiceRegistry aiServiceRegistry,
                                                 VectorStore vectorStore,
                                                 Reranker reranker,
                                                 RagContextAssembler contextAssembler) {
        this(null, aiServiceRegistry, vectorStore, reranker, contextAssembler);
    }

    @Override
    public String getType() {
        return "KNOWLEDGE";
    }

    @Override
    public FlowGramNodeExecutionResult execute(FlowGramNodeExecutionContext context) throws Exception {
        Map<String, Object> inputs = context == null || context.getInputs() == null
                ? new LinkedHashMap<String, Object>()
                : context.getInputs();

        String query = requiredString(inputs, "query");
        String dataset = firstNonBlank(valueAsString(inputs.get("dataset")), valueAsString(inputs.get("namespace")));
        String retrievalMode = firstNonBlank(valueAsString(inputs.get("retrievalMode")), "hybrid");
        int topK = intValue(inputs.get("topK"), 5);
        int finalTopK = intValue(inputs.get("finalTopK"), topK);
        String delimiter = valueAsString(inputs.get("delimiter"));
        if (delimiter == null) {
            delimiter = "\n\n";
        }
        Map<String, Object> filter = parseFilterStrict(inputs.get("filter"));

        RagQuery.RagQueryBuilder queryBuilder = RagQuery.builder()
                .query(query)
                .dataset(dataset)
                .topK(Integer.valueOf(topK))
                .finalTopK(Integer.valueOf(finalTopK))
                .filter(filter)
                .delimiter(delimiter)
                .includeCitations(true)
                .includeTrace(true);

        String embeddingModel = firstNonBlank(valueAsString(inputs.get("embeddingModel")));
        if (embeddingModel != null) {
            queryBuilder.embeddingModel(embeddingModel);
        }
        List<String> entityHints = stringListValue(inputs.get("entityHints"));
        if (!entityHints.isEmpty()) {
            queryBuilder.entityHints(entityHints);
        }
        applyExpandParent(queryBuilder, inputs.get("expandParent"));
        Float minScore = floatValue(inputs.get("minScore"));
        if (minScore != null) {
            queryBuilder.minScore(minScore);
        }
        Float minRerankScore = floatValue(inputs.get("minRerankScore"));
        if (minRerankScore != null) {
            queryBuilder.minRerankScore(minRerankScore);
        }
        Float confidenceThreshold = floatValue(inputs.get("confidenceThreshold"));
        if (confidenceThreshold != null) {
            queryBuilder.confidenceThreshold(confidenceThreshold);
        }

        RagService activeService = resolveRagService(inputs, dataset, embeddingModel);
        RagResult ragResult = activeService.search(queryBuilder.build());

        List<Map<String, Object>> matches = mapHits(ragResult == null ? null : ragResult.getHits());
        List<Map<String, Object>> citations = mapCitations(ragResult == null ? null : ragResult.getCitations());
        List<Map<String, Object>> mediaRefs = mapMediaRefs(ragResult == null ? null : ragResult.getMediaRefs());
        Map<String, Object> trace = mapTrace(ragResult == null ? null : ragResult.getTrace(), retrievalMode);
        RagConfidenceStatus confidenceStatus = ragResult != null && ragResult.getConfidenceStatus() != null
                ? ragResult.getConfidenceStatus()
                : RagConfidenceStatus.SUFFICIENT;
        List<String> candidateEntities = ragResult == null || ragResult.getCandidateEntities() == null
                ? Collections.<String>emptyList()
                : new ArrayList<String>(ragResult.getCandidateEntities());

        Map<String, Object> outputs = new LinkedHashMap<String, Object>();
        outputs.put("matches", matches);
        outputs.put("hits", matches);
        outputs.put("context", ragResult == null || ragResult.getContext() == null ? "" : ragResult.getContext());
        outputs.put("citations", citations);
        outputs.put("sources", citations);
        outputs.put("confidenceStatus", confidenceStatus.name());
        outputs.put("candidateEntities", candidateEntities);
        outputs.put("mediaRefs", mediaRefs);
        outputs.put("retrievalMode", retrievalMode);
        outputs.put("trace", trace);
        outputs.put("retrievedHits", trace.get("retrievedHits"));
        outputs.put("rerankedHits", trace.get("rerankedHits"));
        outputs.put("count", Integer.valueOf(matches.size()));
        return FlowGramNodeExecutionResult.builder()
                .outputs(outputs)
                .build();
    }

    private RagService resolveRagService(Map<String, Object> inputs, String dataset, String embeddingModel) {
        if (ragService != null) {
            return ragService;
        }
        String serviceId = requiredString(inputs, "serviceId");
        if (embeddingModel == null) {
            throw new IllegalArgumentException("Knowledge node requires embeddingModel");
        }
        if (dataset == null) {
            throw new IllegalArgumentException("Knowledge node requires dataset or namespace");
        }
        IEmbeddingService embeddingService = aiServiceRegistry.getEmbeddingService(serviceId);
        return new DefaultRagService(
                new DenseRetriever(embeddingService, vectorStore),
                reranker,
                contextAssembler
        );
    }

    private String requiredString(Map<String, Object> inputs, String key) {
        String value = valueAsString(inputs.get(key));
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Knowledge node requires " + key);
        }
        return value.trim();
    }

    private String valueAsString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private int intValue(Object value, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (Exception ex) {
            return defaultValue;
        }
    }

    private Float floatValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Float.valueOf(((Number) value).floatValue());
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Float.valueOf(Float.parseFloat(text));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private void applyExpandParent(RagQuery.RagQueryBuilder queryBuilder, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof Boolean) {
            queryBuilder.expandParent(((Boolean) value).booleanValue());
            return;
        }
        String text = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(text)) {
            queryBuilder.expandParent(true);
        } else if ("false".equalsIgnoreCase(text)) {
            queryBuilder.expandParent(false);
        }
    }

    private List<String> stringListValue(Object value) {
        if (value == null) {
            return Collections.emptyList();
        }
        List<String> items = new ArrayList<String>();
        if (value instanceof Collection<?>) {
            for (Object elem : (Collection<?>) value) {
                String text = firstNonBlank(valueAsString(elem));
                if (text != null) {
                    items.add(text);
                }
            }
            return items;
        }
        String text = firstNonBlank(valueAsString(value));
        if (text != null) {
            for (String part : text.split(",")) {
                String trimmed = firstNonBlank(part);
                if (trimmed != null) {
                    items.add(trimmed);
                }
            }
        }
        return items;
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return null;
    }

    /**
     * Parses the {@code filter} input fail-closed: malformed JSON or non-object values raise
     * {@link IllegalArgumentException} instead of silently dropping metadata/tenant filters.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseFilterStrict(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map) {
            return new LinkedHashMap<String, Object>((Map<String, Object>) value);
        }
        if (!(value instanceof CharSequence)) {
            throw new IllegalArgumentException(
                    "Invalid knowledge node filter: expected a JSON object or map, got " + value.getClass().getSimpleName());
        }
        String text = value.toString().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return FlowGramJsonSupport.readMapOrNull(text);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid knowledge node filter JSON: " + ex.getMessage(), ex);
        }
    }

    private List<Map<String, Object>> mapHits(List<RagHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> results = new ArrayList<Map<String, Object>>(hits.size());
        for (RagHit hit : hits) {
            if (hit == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", hit.getId());
            item.put("score", hit.getScore());
            item.put("rank", hit.getRank());
            item.put("retrieverSource", hit.getRetrieverSource());
            item.put("retrievalScore", hit.getRetrievalScore());
            item.put("fusionScore", hit.getFusionScore());
            item.put("rerankScore", hit.getRerankScore());
            item.put("content", hit.getContent());
            if (hit.getDisplayContent() != null) {
                item.put("displayContent", hit.getDisplayContent());
            }
            item.put("metadata", hit.getMetadata());
            item.put("documentId", hit.getDocumentId());
            if (hit.getParentChunkId() != null) {
                item.put("parentChunkId", hit.getParentChunkId());
            }
            item.put("sourceName", hit.getSourceName());
            item.put("sourcePath", hit.getSourcePath());
            item.put("sourceUri", hit.getSourceUri());
            item.put("pageNumber", hit.getPageNumber());
            if (hit.getPageEnd() != null) {
                item.put("pageEnd", hit.getPageEnd());
            }
            item.put("sectionTitle", hit.getSectionTitle());
            if (hit.getSectionPath() != null && !hit.getSectionPath().isEmpty()) {
                item.put("sectionPath", new ArrayList<String>(hit.getSectionPath()));
            }
            if (hit.getCharStart() != null) {
                item.put("charStart", hit.getCharStart());
            }
            if (hit.getCharEnd() != null) {
                item.put("charEnd", hit.getCharEnd());
            }
            item.put("chunkIndex", hit.getChunkIndex());
            if (hit.getEntityLabel() != null) {
                item.put("entityLabel", hit.getEntityLabel());
            }
            if (hit.getVersion() != null) {
                item.put("version", hit.getVersion());
            }
            if (hit.getKnowledgeLayer() != null) {
                item.put("knowledgeLayer", hit.getKnowledgeLayer());
            }
            if (hit.getBboxes() != null && !hit.getBboxes().isEmpty()) {
                item.put("bboxes", mapBboxes(hit.getBboxes()));
            }
            if (hit.getMediaRefs() != null && !hit.getMediaRefs().isEmpty()) {
                item.put("mediaRefs", mapMediaRefs(hit.getMediaRefs()));
            }
            item.put("scoreDetails", mapScoreDetails(hit.getScoreDetails()));
            results.add(item);
        }
        return results;
    }

    private List<Map<String, Object>> mapCitations(List<RagCitation> citations) {
        if (citations == null || citations.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> results = new ArrayList<Map<String, Object>>(citations.size());
        for (RagCitation citation : citations) {
            if (citation == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("citationId", citation.getCitationId());
            item.put("documentId", citation.getDocumentId());
            item.put("chunkId", citation.getChunkId());
            item.put("sourceName", citation.getSourceName());
            item.put("sourcePath", citation.getSourcePath());
            item.put("sourceUri", citation.getSourceUri());
            item.put("previewUrl", citation.getPreviewUrl());
            item.put("pageNumber", citation.getPageNumber());
            item.put("pageEnd", citation.getPageEnd());
            item.put("sectionTitle", citation.getSectionTitle());
            if (citation.getSectionPath() != null && !citation.getSectionPath().isEmpty()) {
                item.put("sectionPath", new ArrayList<String>(citation.getSectionPath()));
            }
            item.put("charStart", citation.getCharStart());
            item.put("charEnd", citation.getCharEnd());
            item.put("score", citation.getScore());
            item.put("entityLabel", citation.getEntityLabel());
            item.put("version", citation.getVersion());
            item.put("knowledgeLayer", citation.getKnowledgeLayer());
            item.put("snippet", citation.getSnippet());
            if (citation.getBboxes() != null && !citation.getBboxes().isEmpty()) {
                item.put("bboxes", mapBboxes(citation.getBboxes()));
            }
            if (citation.getMediaRefs() != null && !citation.getMediaRefs().isEmpty()) {
                item.put("mediaRefs", mapMediaRefs(citation.getMediaRefs()));
            }
            results.add(item);
        }
        return results;
    }

    private List<Map<String, Object>> mapBboxes(List<RagBoundingBox> bboxes) {
        if (bboxes == null || bboxes.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(bboxes.size());
        for (RagBoundingBox bbox : bboxes) {
            if (bbox == null) {
                continue;
            }
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("page", bbox.getPage());
            map.put("x1", bbox.getX1());
            map.put("y1", bbox.getY1());
            map.put("x2", bbox.getX2());
            map.put("y2", bbox.getY2());
            map.put("coordSpace", bbox.getCoordSpace());
            list.add(map);
        }
        return list;
    }

    private List<Map<String, Object>> mapMediaRefs(List<RagMediaRef> refs) {
        if (refs == null || refs.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(refs.size());
        for (RagMediaRef ref : refs) {
            if (ref == null) {
                continue;
            }
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("assetId", ref.getAssetId());
            map.put("kind", ref.getKind());
            map.put("url", ref.getUrl());
            map.put("thumbnailUrl", ref.getThumbnailUrl());
            map.put("mimeType", ref.getMimeType());
            map.put("caption", ref.getCaption());
            map.put("visualDescription", ref.getVisualDescription());
            map.put("pageNumber", ref.getPageNumber());
            if (ref.getBbox() != null) {
                List<Map<String, Object>> single = mapBboxes(Collections.singletonList(ref.getBbox()));
                if (!single.isEmpty()) {
                    map.put("bbox", single.get(0));
                }
            }
            list.add(map);
        }
        return list;
    }

    private Map<String, Object> mapTrace(RagTrace trace, String retrievalMode) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("retrievalMode", retrievalMode);
        if (trace == null) {
            result.put("retrievedHits", Collections.emptyList());
            result.put("rerankedHits", Collections.emptyList());
            return result;
        }
        result.put("retrievedHits", mapHits(trace.getRetrievedHits()));
        result.put("rerankedHits", mapHits(trace.getRerankedHits()));
        result.put("planningDurationMs", Long.valueOf(trace.getPlanningDurationMs()));
        result.put("retrieveDurationMs", Long.valueOf(trace.getRetrieveDurationMs()));
        result.put("rerankDurationMs", Long.valueOf(trace.getRerankDurationMs()));
        result.put("assembleDurationMs", Long.valueOf(trace.getAssembleDurationMs()));
        result.put("expandDurationMs", Long.valueOf(trace.getExpandDurationMs()));
        result.put("totalDurationMs", Long.valueOf(trace.getTotalDurationMs()));
        if (trace.getDegradedSources() != null && !trace.getDegradedSources().isEmpty()) {
            result.put("degradedSources", new ArrayList<String>(trace.getDegradedSources()));
        }
        if (trace.getWarnings() != null && !trace.getWarnings().isEmpty()) {
            result.put("warnings", new ArrayList<String>(trace.getWarnings()));
        }
        if (trace.getDetectedEntities() != null && !trace.getDetectedEntities().isEmpty()) {
            result.put("detectedEntities", new ArrayList<String>(trace.getDetectedEntities()));
        }
        return result;
    }

    private List<Map<String, Object>> mapScoreDetails(List<RagScoreDetail> details) {
        if (details == null || details.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> results = new ArrayList<Map<String, Object>>(details.size());
        for (RagScoreDetail detail : details) {
            if (detail == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("source", detail.getSource());
            item.put("rank", detail.getRank());
            item.put("retrievalScore", detail.getRetrievalScore());
            item.put("fusionContribution", detail.getFusionContribution());
            results.add(item);
        }
        return results;
    }
}

