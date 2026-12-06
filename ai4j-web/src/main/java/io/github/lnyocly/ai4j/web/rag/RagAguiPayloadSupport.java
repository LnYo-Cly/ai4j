package io.github.lnyocly.ai4j.web.rag;

import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagTrace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-private payload serialization helpers shared by {@link RagAguiAdapter}.
 */
final class RagAguiPayloadSupport {

    private RagAguiPayloadSupport() {
    }

    static List<Map<String, Object>> toCitationMaps(List<RagCitation> citations) {
        if (citations == null || citations.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(citations.size());
        for (RagCitation citation : citations) {
            if (citation == null) {
                continue;
            }
            list.add(toCitationMap(citation));
        }
        return list;
    }

    static Map<String, Object> toCitationMap(RagCitation citation) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        putIfNotNull(map, "citationId", citation.getCitationId());
        putIfNotNull(map, "documentId", citation.getDocumentId());
        putIfNotNull(map, "chunkId", citation.getChunkId());
        putIfNotNull(map, "sourceName", citation.getSourceName());
        putIfNotNull(map, "sourcePath", citation.getSourcePath());
        putIfNotNull(map, "sourceUri", citation.getSourceUri());
        putIfNotNull(map, "previewUrl", citation.getPreviewUrl());
        putIfNotNull(map, "pageNumber", citation.getPageNumber());
        putIfNotNull(map, "pageEnd", citation.getPageEnd());
        putIfNotNull(map, "sectionTitle", citation.getSectionTitle());
        if (citation.getSectionPath() != null && !citation.getSectionPath().isEmpty()) {
            map.put("sectionPath", copyStringList(citation.getSectionPath()));
        }
        putIfNotNull(map, "charStart", citation.getCharStart());
        putIfNotNull(map, "charEnd", citation.getCharEnd());
        if (citation.getBboxes() != null && !citation.getBboxes().isEmpty()) {
            map.put("bboxes", toBoundingBoxMaps(citation.getBboxes()));
        }
        if (citation.getMediaRefs() != null && !citation.getMediaRefs().isEmpty()) {
            map.put("mediaRefs", toMediaRefMaps(citation.getMediaRefs()));
        }
        putIfNotNull(map, "score", citation.getScore());
        putIfNotNull(map, "entityLabel", citation.getEntityLabel());
        putIfNotNull(map, "version", citation.getVersion());
        putIfNotNull(map, "knowledgeLayer", citation.getKnowledgeLayer());
        putIfNotNull(map, "snippet", citation.getSnippet());
        return map;
    }

    static List<Map<String, Object>> toBoundingBoxMaps(List<RagBoundingBox> bboxes) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(bboxes.size());
        for (RagBoundingBox bbox : bboxes) {
            if (bbox == null) {
                continue;
            }
            list.add(toBoundingBoxMap(bbox));
        }
        return list;
    }

    static Map<String, Object> toBoundingBoxMap(RagBoundingBox bbox) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        putIfNotNull(map, "page", bbox.getPage());
        putIfNotNull(map, "x1", bbox.getX1());
        putIfNotNull(map, "y1", bbox.getY1());
        putIfNotNull(map, "x2", bbox.getX2());
        putIfNotNull(map, "y2", bbox.getY2());
        putIfNotNull(map, "coordSpace", bbox.getCoordSpace());
        return map;
    }

    static List<Map<String, Object>> toMediaRefMaps(List<RagMediaRef> mediaRefs) {
        if (mediaRefs == null || mediaRefs.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(mediaRefs.size());
        for (RagMediaRef ref : mediaRefs) {
            if (ref == null) {
                continue;
            }
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            putIfNotNull(map, "assetId", ref.getAssetId());
            putIfNotNull(map, "kind", ref.getKind());
            putIfNotNull(map, "url", ref.getUrl());
            putIfNotNull(map, "thumbnailUrl", ref.getThumbnailUrl());
            putIfNotNull(map, "mimeType", ref.getMimeType());
            putIfNotNull(map, "caption", ref.getCaption());
            putIfNotNull(map, "visualDescription", ref.getVisualDescription());
            putIfNotNull(map, "pageNumber", ref.getPageNumber());
            if (ref.getBbox() != null) {
                map.put("bbox", toBoundingBoxMap(ref.getBbox()));
            }
            list.add(map);
        }
        return list;
    }

    static Map<String, Object> buildTraceSummary(RagResult result,
                                                 List<RagCitation> citations,
                                                 Integer hitCountOverride) {
        Map<String, Object> summary = new LinkedHashMap<String, Object>();
        int hitCount;
        if (result.getHits() != null && !result.getHits().isEmpty()) {
            hitCount = result.getHits().size();
        } else if (hitCountOverride != null && hitCountOverride.intValue() >= 0) {
            hitCount = hitCountOverride.intValue();
        } else if (result.getTrace() != null
                && result.getTrace().getRerankedHits() != null
                && !result.getTrace().getRerankedHits().isEmpty()) {
            hitCount = result.getTrace().getRerankedHits().size();
        } else if (result.getTrace() != null
                && result.getTrace().getRetrievedHits() != null
                && !result.getTrace().getRetrievedHits().isEmpty()) {
            hitCount = result.getTrace().getRetrievedHits().size();
        } else {
            hitCount = citations.size();
        }
        summary.put("hitCount", Integer.valueOf(hitCount));
        summary.put("citationCount", Integer.valueOf(citations.size()));

        RagTrace trace = result.getTrace();
        if (trace == null) {
            return summary;
        }
        summary.put("planningDurationMs", Long.valueOf(trace.getPlanningDurationMs()));
        summary.put("retrieveDurationMs", Long.valueOf(trace.getRetrieveDurationMs()));
        summary.put("rerankDurationMs", Long.valueOf(trace.getRerankDurationMs()));
        summary.put("assembleDurationMs", Long.valueOf(trace.getAssembleDurationMs()));
        summary.put("expandDurationMs", Long.valueOf(trace.getExpandDurationMs()));
        summary.put("totalDurationMs", Long.valueOf(trace.getTotalDurationMs()));
        summary.put("retrievedHitCount", Integer.valueOf(trace.getRetrievedHits() == null ? 0 : trace.getRetrievedHits().size()));
        summary.put("rerankedHitCount", Integer.valueOf(trace.getRerankedHits() == null ? 0 : trace.getRerankedHits().size()));
        summary.put("degradedSources", copyStringList(trace.getDegradedSources()));
        summary.put("warnings", copyStringList(trace.getWarnings()));
        summary.put("detectedEntities", copyStringList(trace.getDetectedEntities()));
        if (trace.getQueryPlan() != null) {
            int variantCount = trace.getQueryPlan().getVariants() == null ? 0 : trace.getQueryPlan().getVariants().size();
            summary.put("queryVariantCount", Integer.valueOf(variantCount));
            summary.put("queryPlanFallback", Boolean.valueOf(trace.getQueryPlan().isFallback()));
        }
        if (trace.getGenerationUsage() != null) {
            summary.put("generationUsage", trace.getGenerationUsage());
        }
        if (trace.getJudgeEvaluation() != null) {
            summary.put("judgeEvaluation", trace.getJudgeEvaluation());
        }
        return summary;
    }

    static List<String> copyStringList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> copy = new ArrayList<String>(values.size());
        for (String value : values) {
            if (value != null) {
                copy.add(value);
            }
        }
        return copy;
    }

    private static void putIfNotNull(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }
}
