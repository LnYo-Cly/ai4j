package io.github.lnyocly.ai4j.rag.multihop;

import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagScoreDetail;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Package-private hit copying, media collection, and key/score helpers for {@link MultiHopRagService}.
 */
final class MultiHopHitSupport {

    private MultiHopHitSupport() {
    }

    static List<RagMediaRef> collectMediaRefs(List<RagCitation> citations) {
        if (citations == null || citations.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, RagMediaRef> unique = new LinkedHashMap<String, RagMediaRef>();
        for (RagCitation c : citations) {
            if (c == null || c.getMediaRefs() == null) {
                continue;
            }
            for (RagMediaRef ref : c.getMediaRefs()) {
                if (ref == null) {
                    continue;
                }
                String key = ref.getAssetId() != null ? ref.getAssetId() : ref.getUrl();
                if (key != null && !unique.containsKey(key)) {
                    unique.put(key, ref);
                }
            }
        }
        return new ArrayList<RagMediaRef>(unique.values());
    }

    static String stableHitKey(RagHit hit) {
        if (hit.getId() != null && !hit.getId().trim().isEmpty()) {
            return "id:" + hit.getId().trim();
        }
        String doc = hit.getDocumentId() == null ? "" : hit.getDocumentId().trim();
        String idx = hit.getChunkIndex() == null ? "" : String.valueOf(hit.getChunkIndex());
        String content = hit.getContent() == null ? "" : hit.getContent().trim();
        return "doc:" + doc + "#" + idx + "#" + content.toLowerCase(Locale.ROOT).hashCode();
    }

    static float effectiveScore(RagHit hit) {
        if (hit == null) {
            return Float.NEGATIVE_INFINITY;
        }
        if (hit.getRerankScore() != null) {
            return hit.getRerankScore().floatValue();
        }
        if (hit.getScore() != null) {
            return hit.getScore().floatValue();
        }
        if (hit.getFusionScore() != null) {
            return hit.getFusionScore().floatValue();
        }
        if (hit.getRetrievalScore() != null) {
            return hit.getRetrievalScore().floatValue();
        }
        return 0.0f;
    }

    static RagHit copyHit(RagHit hit) {
        Map<String, Object> meta = hit.getMetadata() == null
                ? new LinkedHashMap<String, Object>()
                : new LinkedHashMap<String, Object>(hit.getMetadata());
        return RagHit.builder()
                .id(hit.getId())
                .score(hit.getScore())
                .rank(hit.getRank())
                .retrieverSource(hit.getRetrieverSource())
                .retrievalScore(hit.getRetrievalScore())
                .fusionScore(hit.getFusionScore())
                .rerankScore(hit.getRerankScore())
                .content(hit.getContent())
                .displayContent(hit.getDisplayContent())
                .metadata(meta)
                .documentId(hit.getDocumentId())
                .parentChunkId(hit.getParentChunkId())
                .chunkRole(hit.getChunkRole())
                .sourceName(hit.getSourceName())
                .sourcePath(hit.getSourcePath())
                .sourceUri(hit.getSourceUri())
                .pageNumber(hit.getPageNumber())
                .pageEnd(hit.getPageEnd())
                .sectionTitle(hit.getSectionTitle())
                .sectionPath(hit.getSectionPath() == null ? null : new ArrayList<String>(hit.getSectionPath()))
                .charStart(hit.getCharStart())
                .charEnd(hit.getCharEnd())
                .chunkIndex(hit.getChunkIndex())
                .bboxes(hit.getBboxes() == null ? null : new ArrayList<RagBoundingBox>(hit.getBboxes()))
                .mediaRefs(hit.getMediaRefs() == null ? null : new ArrayList<RagMediaRef>(hit.getMediaRefs()))
                .entityKeys(hit.getEntityKeys() == null ? null : new ArrayList<String>(hit.getEntityKeys()))
                .entityLabel(hit.getEntityLabel())
                .version(hit.getVersion())
                .knowledgeLayer(hit.getKnowledgeLayer())
                .scoreDetails(hit.getScoreDetails() == null ? null : new ArrayList<RagScoreDetail>(hit.getScoreDetails()))
                .build();
    }
}
