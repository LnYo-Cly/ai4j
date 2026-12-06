package io.github.lnyocly.ai4j.rag;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class RagHitSupport {

    private static final TypeReference<List<RagBoundingBox>> BBOX_LIST_TYPE =
            new TypeReference<List<RagBoundingBox>>() {
            };
    private static final TypeReference<List<RagMediaRef>> MEDIA_LIST_TYPE =
            new TypeReference<List<RagMediaRef>>() {
            };

    private RagHitSupport() {
    }

    static List<RagHit> copyList(List<RagHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagHit> copies = new ArrayList<RagHit>(hits.size());
        for (RagHit hit : hits) {
            if (hit == null) {
                continue;
            }
            copies.add(copy(hit));
        }
        return copies;
    }

    static RagHit copy(RagHit hit) {
        if (hit == null) {
            return null;
        }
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
                .metadata(copyMetadata(hit.getMetadata()))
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
                .scoreDetails(copyScoreDetails(hit.getScoreDetails()))
                .build();
    }

    static List<RagHit> prepareRetrievedHits(List<RagHit> hits, String retrieverSource) {
        List<RagHit> prepared = copyList(hits);
        assignRanks(prepared);
        for (RagHit hit : prepared) {
            if (hit == null) {
                continue;
            }
            if (isBlank(hit.getRetrieverSource())) {
                hit.setRetrieverSource(retrieverSource);
            }
            if (hit.getRetrievalScore() == null && hit.getScore() != null) {
                hit.setRetrievalScore(hit.getScore());
            }
            normalizeEffectiveScore(hit);
            if ((hit.getScoreDetails() == null || hit.getScoreDetails().isEmpty())
                    && hit.getRetrievalScore() != null
                    && !isBlank(hit.getRetrieverSource())
                    && !"hybrid".equalsIgnoreCase(hit.getRetrieverSource())) {
                hit.setScoreDetails(Collections.singletonList(RagScoreDetail.builder()
                        .source(hit.getRetrieverSource())
                        .rank(hit.getRank())
                        .retrievalScore(hit.getRetrievalScore())
                        .build()));
            }
        }
        return prepared;
    }

    static List<RagHit> prepareRerankedHits(List<RagHit> retrievedHits, List<RagHit> rerankedHits, boolean rerankApplied) {
        List<RagHit> safeReranked = rerankedHits == null ? Collections.<RagHit>emptyList() : rerankedHits;
        Map<String, RagHit> retrievedIndex = new LinkedHashMap<String, RagHit>();
        for (int i = 0; i < retrievedHits.size(); i++) {
            RagHit hit = retrievedHits.get(i);
            if (hit == null) {
                continue;
            }
            retrievedIndex.put(stableKey(hit, i), hit);
        }
        List<RagHit> merged = new ArrayList<RagHit>(safeReranked.size());
        for (int i = 0; i < safeReranked.size(); i++) {
            RagHit current = safeReranked.get(i);
            if (current == null) {
                continue;
            }
            RagHit original = retrievedIndex.get(stableKey(current, i));
            RagHit mergedHit = merge(original, current);
            if (rerankApplied) {
                Float resolvedRerankScore = RagScoreSupport.resolveRerankScore(original, current);
                if (resolvedRerankScore != null) {
                    mergedHit.setRerankScore(resolvedRerankScore);
                }
            }
            merged.add(mergedHit);
        }
        assignRanks(merged);
        for (RagHit hit : merged) {
            normalizeEffectiveScore(hit);
        }
        return merged;
    }

    static void assignRanks(List<RagHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return;
        }
        for (int i = 0; i < hits.size(); i++) {
            RagHit hit = hits.get(i);
            if (hit != null) {
                hit.setRank(i + 1);
            }
        }
    }

    static String stableKey(RagHit hit, int fallbackIndex) {
        String key = stableKey(hit);
        return key == null ? String.valueOf(fallbackIndex) : key;
    }

    static String stableKey(RagHit hit) {
        if (hit == null) {
            return null;
        }
        if (!isBlank(hit.getId())) {
            return hit.getId().trim();
        }
        if (!isBlank(hit.getDocumentId())) {
            return hit.getDocumentId().trim() + "#" + normalizeIndex(hit.getChunkIndex());
        }
        if (!isBlank(hit.getSourcePath())) {
            return hit.getSourcePath().trim() + "#" + normalizeIndex(hit.getChunkIndex());
        }
        if (!isBlank(hit.getSourceUri())) {
            return hit.getSourceUri().trim() + "#" + normalizeIndex(hit.getChunkIndex());
        }
        if (!isBlank(hit.getSourceName()) && !isBlank(hit.getSectionTitle())) {
            return hit.getSourceName().trim() + "#" + hit.getSectionTitle().trim() + "#" + normalizeIndex(hit.getChunkIndex());
        }
        if (!isBlank(hit.getContent())) {
            return hit.getContent().trim();
        }
        return null;
    }

    static void normalizeEffectiveScore(RagHit hit) {
        if (hit == null) {
            return;
        }
        Float effectiveScore = hit.getRerankScore();
        if (effectiveScore == null) {
            effectiveScore = hit.getFusionScore();
        }
        if (effectiveScore == null) {
            effectiveScore = hit.getRetrievalScore();
        }
        if (effectiveScore == null) {
            effectiveScore = hit.getScore();
        }
        hit.setScore(effectiveScore);
    }

    private static RagHit merge(RagHit original, RagHit current) {
        RagHit base = original == null ? copy(current) : copy(original);
        if (base == null) {
            return null;
        }
        if (current == null) {
            return base;
        }
        if (!isBlank(current.getId())) {
            base.setId(current.getId());
        }
        if (current.getScore() != null) {
            base.setScore(current.getScore());
        }
        if (current.getRank() != null) {
            base.setRank(current.getRank());
        }
        if (!isBlank(current.getRetrieverSource())) {
            base.setRetrieverSource(current.getRetrieverSource());
        }
        if (current.getRetrievalScore() != null) {
            base.setRetrievalScore(current.getRetrievalScore());
        }
        if (current.getFusionScore() != null) {
            base.setFusionScore(current.getFusionScore());
        }
        if (current.getRerankScore() != null) {
            base.setRerankScore(current.getRerankScore());
        }
        if (!isBlank(current.getContent())) {
            base.setContent(current.getContent());
        }
        if (!isBlank(current.getDisplayContent())) {
            base.setDisplayContent(current.getDisplayContent());
        }
        if (current.getMetadata() != null && !current.getMetadata().isEmpty()) {
            base.setMetadata(copyMetadata(current.getMetadata()));
        }
        if (!isBlank(current.getDocumentId())) {
            base.setDocumentId(current.getDocumentId());
        }
        if (!isBlank(current.getParentChunkId())) {
            base.setParentChunkId(current.getParentChunkId());
        }
        if (current.getChunkRole() != null) {
            base.setChunkRole(current.getChunkRole());
        }
        if (!isBlank(current.getSourceName())) {
            base.setSourceName(current.getSourceName());
        }
        if (!isBlank(current.getSourcePath())) {
            base.setSourcePath(current.getSourcePath());
        }
        if (!isBlank(current.getSourceUri())) {
            base.setSourceUri(current.getSourceUri());
        }
        if (current.getPageNumber() != null) {
            base.setPageNumber(current.getPageNumber());
        }
        if (current.getPageEnd() != null) {
            base.setPageEnd(current.getPageEnd());
        }
        if (!isBlank(current.getSectionTitle())) {
            base.setSectionTitle(current.getSectionTitle());
        }
        if (current.getSectionPath() != null && !current.getSectionPath().isEmpty()) {
            base.setSectionPath(new ArrayList<String>(current.getSectionPath()));
        }
        if (current.getCharStart() != null) {
            base.setCharStart(current.getCharStart());
        }
        if (current.getCharEnd() != null) {
            base.setCharEnd(current.getCharEnd());
        }
        if (current.getChunkIndex() != null) {
            base.setChunkIndex(current.getChunkIndex());
        }
        if (current.getBboxes() != null && !current.getBboxes().isEmpty()) {
            base.setBboxes(new ArrayList<RagBoundingBox>(current.getBboxes()));
        }
        if (current.getMediaRefs() != null && !current.getMediaRefs().isEmpty()) {
            base.setMediaRefs(new ArrayList<RagMediaRef>(current.getMediaRefs()));
        }
        if (current.getEntityKeys() != null && !current.getEntityKeys().isEmpty()) {
            base.setEntityKeys(new ArrayList<String>(current.getEntityKeys()));
        }
        if (!isBlank(current.getEntityLabel())) {
            base.setEntityLabel(current.getEntityLabel());
        }
        if (!isBlank(current.getVersion())) {
            base.setVersion(current.getVersion());
        }
        if (!isBlank(current.getKnowledgeLayer())) {
            base.setKnowledgeLayer(current.getKnowledgeLayer());
        }
        if (current.getScoreDetails() != null && !current.getScoreDetails().isEmpty()) {
            base.setScoreDetails(copyScoreDetails(current.getScoreDetails()));
        }
        return base;
    }

    private static Map<String, Object> copyMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return metadata;
        }
        return new LinkedHashMap<String, Object>(metadata);
    }

    private static List<RagScoreDetail> copyScoreDetails(List<RagScoreDetail> details) {
        if (details == null || details.isEmpty()) {
            return details;
        }
        List<RagScoreDetail> copies = new ArrayList<RagScoreDetail>(details.size());
        for (RagScoreDetail detail : details) {
            if (detail == null) {
                continue;
            }
            copies.add(RagScoreDetail.builder()
                    .source(detail.getSource())
                    .rank(detail.getRank())
                    .retrievalScore(detail.getRetrievalScore())
                    .fusionContribution(detail.getFusionContribution())
                    .build());
        }
        return copies;
    }

    static RagHit fromChunk(RagChunk chunk, Float score) {
        if (chunk == null) {
            return null;
        }
        Map<String, Object> metadata = chunk.getMetadata();
        List<String> sectionPath = chunk.getSectionPath() != null && !chunk.getSectionPath().isEmpty()
                ? new ArrayList<String>(chunk.getSectionPath())
                : parseStringList(metadata == null ? null : metadata.get(RagMetadataKeys.SECTION_PATH));
        List<RagBoundingBox> bboxes = chunk.getBboxes() != null && !chunk.getBboxes().isEmpty()
                ? new ArrayList<RagBoundingBox>(chunk.getBboxes())
                : parseBoundingBoxes(metadata == null ? null : metadata.get(RagMetadataKeys.BBOXES));
        List<RagMediaRef> mediaRefs = chunk.getMediaRefs() != null && !chunk.getMediaRefs().isEmpty()
                ? new ArrayList<RagMediaRef>(chunk.getMediaRefs())
                : parseMediaRefs(metadata == null ? null : metadata.get(RagMetadataKeys.MEDIA_REFS));
        List<String> entityKeys = chunk.getEntityKeys() != null && !chunk.getEntityKeys().isEmpty()
                ? new ArrayList<String>(chunk.getEntityKeys())
                : parseStringList(metadata == null ? null : metadata.get(RagMetadataKeys.ENTITY_KEYS));
        ChunkRole role = chunk.getChunkRole() != null
                ? chunk.getChunkRole()
                : parseChunkRole(metadata == null ? null : metadata.get(RagMetadataKeys.CHUNK_ROLE));
        return RagHit.builder()
                .id(firstNonBlank(chunk.getChunkId(), metadataString(metadata, RagMetadataKeys.CHUNK_ID)))
                .score(score)
                .retrievalScore(score)
                .content(firstNonBlank(chunk.getContent(), metadataString(metadata, RagMetadataKeys.CONTENT)))
                .displayContent(firstNonBlank(chunk.getDisplayContent(), metadataString(metadata, RagMetadataKeys.DISPLAY_CONTENT)))
                .metadata(copyMetadata(metadata))
                .documentId(firstNonBlank(chunk.getDocumentId(), metadataString(metadata, RagMetadataKeys.DOCUMENT_ID)))
                .parentChunkId(firstNonBlank(chunk.getParentChunkId(), metadataString(metadata, RagMetadataKeys.PARENT_CHUNK_ID)))
                .chunkRole(role)
                .sourceName(firstNonBlank(
                        metadataString(metadata, RagMetadataKeys.SOURCE_NAME),
                        metadataString(metadata, "source"),
                        metadataString(metadata, "fileName")))
                .sourcePath(metadataString(metadata, RagMetadataKeys.SOURCE_PATH))
                .sourceUri(metadataString(metadata, RagMetadataKeys.SOURCE_URI))
                .pageNumber(chunk.getPageNumber() != null ? chunk.getPageNumber() : parseInteger(metadata == null ? null : metadata.get(RagMetadataKeys.PAGE_NUMBER)))
                .pageEnd(chunk.getPageEnd() != null ? chunk.getPageEnd() : parseInteger(metadata == null ? null : metadata.get(RagMetadataKeys.PAGE_END)))
                .sectionTitle(firstNonBlank(chunk.getSectionTitle(), metadataString(metadata, RagMetadataKeys.SECTION_TITLE)))
                .sectionPath(sectionPath)
                .charStart(chunk.getCharStart() != null
                        ? chunk.getCharStart()
                        : firstInteger(metadata, RagMetadataKeys.CHAR_START, RagMetadataKeys.START_OFFSET))
                .charEnd(chunk.getCharEnd() != null
                        ? chunk.getCharEnd()
                        : firstInteger(metadata, RagMetadataKeys.CHAR_END, RagMetadataKeys.END_OFFSET))
                .chunkIndex(chunk.getChunkIndex() != null ? chunk.getChunkIndex() : parseInteger(metadata == null ? null : metadata.get(RagMetadataKeys.CHUNK_INDEX)))
                .bboxes(bboxes)
                .mediaRefs(mediaRefs)
                .entityKeys(entityKeys)
                .entityLabel(metadataString(metadata, RagMetadataKeys.ENTITY_LABEL))
                .version(metadataString(metadata, RagMetadataKeys.VERSION))
                .knowledgeLayer(metadataString(metadata, RagMetadataKeys.KNOWLEDGE_LAYER))
                .build();
    }

    static RagHit fromVectorSearchResult(VectorSearchResult result) {
        if (result == null) {
            return null;
        }
        Map<String, Object> metadata = result.getMetadata();
        return RagHit.builder()
                .id(result.getId())
                .score(result.getScore())
                .retrievalScore(result.getScore())
                .content(firstNonBlank(result.getContent(), metadataString(metadata, RagMetadataKeys.CONTENT)))
                .displayContent(metadataString(metadata, RagMetadataKeys.DISPLAY_CONTENT))
                .metadata(copyMetadata(metadata))
                .documentId(metadataString(metadata, RagMetadataKeys.DOCUMENT_ID))
                .parentChunkId(metadataString(metadata, RagMetadataKeys.PARENT_CHUNK_ID))
                .chunkRole(parseChunkRole(metadata == null ? null : metadata.get(RagMetadataKeys.CHUNK_ROLE)))
                .sourceName(firstNonBlank(
                        metadataString(metadata, RagMetadataKeys.SOURCE_NAME),
                        metadataString(metadata, "source"),
                        metadataString(metadata, "fileName")))
                .sourcePath(metadataString(metadata, RagMetadataKeys.SOURCE_PATH))
                .sourceUri(metadataString(metadata, RagMetadataKeys.SOURCE_URI))
                .pageNumber(parseInteger(metadata == null ? null : metadata.get(RagMetadataKeys.PAGE_NUMBER)))
                .pageEnd(parseInteger(metadata == null ? null : metadata.get(RagMetadataKeys.PAGE_END)))
                .sectionTitle(metadataString(metadata, RagMetadataKeys.SECTION_TITLE))
                .sectionPath(parseStringList(metadata == null ? null : metadata.get(RagMetadataKeys.SECTION_PATH)))
                .charStart(firstInteger(metadata, RagMetadataKeys.CHAR_START, RagMetadataKeys.START_OFFSET))
                .charEnd(firstInteger(metadata, RagMetadataKeys.CHAR_END, RagMetadataKeys.END_OFFSET))
                .chunkIndex(parseInteger(metadata == null ? null : metadata.get(RagMetadataKeys.CHUNK_INDEX)))
                .bboxes(parseBoundingBoxes(metadata == null ? null : metadata.get(RagMetadataKeys.BBOXES)))
                .mediaRefs(parseMediaRefs(metadata == null ? null : metadata.get(RagMetadataKeys.MEDIA_REFS)))
                .entityKeys(parseStringList(metadata == null ? null : metadata.get(RagMetadataKeys.ENTITY_KEYS)))
                .entityLabel(metadataString(metadata, RagMetadataKeys.ENTITY_LABEL))
                .version(metadataString(metadata, RagMetadataKeys.VERSION))
                .knowledgeLayer(metadataString(metadata, RagMetadataKeys.KNOWLEDGE_LAYER))
                .build();
    }

    static Map<String, Object> effectiveMetadata(RagHit hit) {
        if (hit == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> merged = new LinkedHashMap<String, Object>();
        if (hit.getMetadata() != null && !hit.getMetadata().isEmpty()) {
            merged.putAll(hit.getMetadata());
        }
        putIfAbsentNonBlank(merged, RagMetadataKeys.CHUNK_ID, hit.getId());
        putIfAbsentNonBlank(merged, RagMetadataKeys.DOCUMENT_ID, hit.getDocumentId());
        putIfAbsentNonBlank(merged, RagMetadataKeys.PARENT_CHUNK_ID, hit.getParentChunkId());
        if (hit.getChunkRole() != null && !merged.containsKey(RagMetadataKeys.CHUNK_ROLE)) {
            merged.put(RagMetadataKeys.CHUNK_ROLE, hit.getChunkRole().name());
        }
        putIfAbsentNonBlank(merged, RagMetadataKeys.SOURCE_NAME, hit.getSourceName());
        putIfAbsentNonBlank(merged, RagMetadataKeys.SOURCE_PATH, hit.getSourcePath());
        putIfAbsentNonBlank(merged, RagMetadataKeys.SOURCE_URI, hit.getSourceUri());
        if (hit.getPageNumber() != null && !merged.containsKey(RagMetadataKeys.PAGE_NUMBER)) {
            merged.put(RagMetadataKeys.PAGE_NUMBER, hit.getPageNumber());
        }
        if (hit.getPageEnd() != null && !merged.containsKey(RagMetadataKeys.PAGE_END)) {
            merged.put(RagMetadataKeys.PAGE_END, hit.getPageEnd());
        }
        putIfAbsentNonBlank(merged, RagMetadataKeys.SECTION_TITLE, hit.getSectionTitle());
        if (hit.getChunkIndex() != null && !merged.containsKey(RagMetadataKeys.CHUNK_INDEX)) {
            merged.put(RagMetadataKeys.CHUNK_INDEX, hit.getChunkIndex());
        }
        if (hit.getEntityKeys() != null && !hit.getEntityKeys().isEmpty() && !merged.containsKey(RagMetadataKeys.ENTITY_KEYS)) {
            merged.put(RagMetadataKeys.ENTITY_KEYS, new ArrayList<String>(hit.getEntityKeys()));
        }
        putIfAbsentNonBlank(merged, RagMetadataKeys.ENTITY_LABEL, hit.getEntityLabel());
        putIfAbsentNonBlank(merged, RagMetadataKeys.VERSION, hit.getVersion());
        putIfAbsentNonBlank(merged, RagMetadataKeys.KNOWLEDGE_LAYER, hit.getKnowledgeLayer());
        return merged;
    }

    static Map<String, Object> effectiveMetadata(RagChunk chunk, String dataset) {
        Map<String, Object> merged = new LinkedHashMap<String, Object>();
        if (chunk != null && chunk.getMetadata() != null && !chunk.getMetadata().isEmpty()) {
            merged.putAll(chunk.getMetadata());
        }
        if (!isBlank(dataset)) {
            merged.put(RagMetadataKeys.DATASET, dataset.trim());
        }
        if (chunk != null) {
            putIfAbsentNonBlank(merged, RagMetadataKeys.CHUNK_ID, chunk.getChunkId());
            putIfAbsentNonBlank(merged, RagMetadataKeys.DOCUMENT_ID, chunk.getDocumentId());
            putIfAbsentNonBlank(merged, RagMetadataKeys.PARENT_CHUNK_ID, chunk.getParentChunkId());
            if (chunk.getChunkRole() != null && !merged.containsKey(RagMetadataKeys.CHUNK_ROLE)) {
                merged.put(RagMetadataKeys.CHUNK_ROLE, chunk.getChunkRole().name());
            }
            putIfAbsentNonBlank(merged, RagMetadataKeys.CHUNK_STRATEGY, chunk.getChunkStrategy());
            putIfAbsentNonBlank(merged, RagMetadataKeys.DISPLAY_CONTENT, chunk.getDisplayContent());
            if (chunk.getChunkIndex() != null && !merged.containsKey(RagMetadataKeys.CHUNK_INDEX)) {
                merged.put(RagMetadataKeys.CHUNK_INDEX, chunk.getChunkIndex());
            }
            if (chunk.getPageNumber() != null && !merged.containsKey(RagMetadataKeys.PAGE_NUMBER)) {
                merged.put(RagMetadataKeys.PAGE_NUMBER, chunk.getPageNumber());
            }
            if (chunk.getPageEnd() != null && !merged.containsKey(RagMetadataKeys.PAGE_END)) {
                merged.put(RagMetadataKeys.PAGE_END, chunk.getPageEnd());
            }
            putIfAbsentNonBlank(merged, RagMetadataKeys.SECTION_TITLE, chunk.getSectionTitle());
            if (chunk.getSectionPath() != null && !chunk.getSectionPath().isEmpty() && !merged.containsKey(RagMetadataKeys.SECTION_PATH)) {
                merged.put(RagMetadataKeys.SECTION_PATH, new ArrayList<String>(chunk.getSectionPath()));
            }
            if (chunk.getCharStart() != null) {
                if (!merged.containsKey(RagMetadataKeys.CHAR_START)) {
                    merged.put(RagMetadataKeys.CHAR_START, chunk.getCharStart());
                }
                if (!merged.containsKey(RagMetadataKeys.START_OFFSET)) {
                    merged.put(RagMetadataKeys.START_OFFSET, chunk.getCharStart());
                }
            }
            if (chunk.getCharEnd() != null) {
                if (!merged.containsKey(RagMetadataKeys.CHAR_END)) {
                    merged.put(RagMetadataKeys.CHAR_END, chunk.getCharEnd());
                }
                if (!merged.containsKey(RagMetadataKeys.END_OFFSET)) {
                    merged.put(RagMetadataKeys.END_OFFSET, chunk.getCharEnd());
                }
            }
            if (chunk.getEntityKeys() != null && !chunk.getEntityKeys().isEmpty() && !merged.containsKey(RagMetadataKeys.ENTITY_KEYS)) {
                merged.put(RagMetadataKeys.ENTITY_KEYS, new ArrayList<String>(chunk.getEntityKeys()));
            }
        }
        return merged;
    }

    static String metadataString(Map<String, Object> metadata, String key) {
        if (metadata == null || key == null) {
            return null;
        }
        Object value = metadata.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    static Integer firstInteger(Map<String, Object> metadata, String primaryKey, String fallbackKey) {
        if (metadata == null) {
            return null;
        }
        Integer primary = parseInteger(metadata.get(primaryKey));
        if (primary != null) {
            return primary;
        }
        return parseInteger(metadata.get(fallbackKey));
    }

    static Integer parseInteger(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Integer.valueOf(((Number) value).intValue());
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(Integer.parseInt(text));
        } catch (NumberFormatException ignore) {
            return null;
        }
    }

    static ChunkRole parseChunkRole(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof ChunkRole) {
            return (ChunkRole) value;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return ChunkRole.valueOf(text.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignore) {
            return null;
        }
    }

    static List<String> parseStringList(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Collection) {
            Collection<?> collection = (Collection<?>) value;
            List<String> result = new ArrayList<String>(collection.size());
            for (Object item : collection) {
                if (item != null) {
                    String text = String.valueOf(item).trim();
                    if (!text.isEmpty()) {
                        result.add(text);
                    }
                }
            }
            return result.isEmpty() ? null : result;
        }
        if (value instanceof Object[]) {
            Object[] array = (Object[]) value;
            List<String> result = new ArrayList<String>(array.length);
            for (Object item : array) {
                if (item != null) {
                    String text = String.valueOf(item).trim();
                    if (!text.isEmpty()) {
                        result.add(text);
                    }
                }
            }
            return result.isEmpty() ? null : result;
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (text.isEmpty()) {
                return null;
            }
            if (text.startsWith("[") && text.endsWith("]")) {
                try {
                    JsonNode node = JsonCodec.readTree(text);
                    if (node != null && node.isArray()) {
                        List<String> parsed = new ArrayList<String>(node.size());
                        for (int i = 0; i < node.size(); i++) {
                            JsonNode item = node.get(i);
                            if (item != null && !item.isNull()) {
                                String itemText = item.asText().trim();
                                if (!itemText.isEmpty()) {
                                    parsed.add(itemText);
                                }
                            }
                        }
                        return parsed.isEmpty() ? null : parsed;
                    }
                } catch (Exception ignore) {
                    // fall through to single value
                }
            }
            return new ArrayList<String>(Collections.singletonList(text));
        }
        return null;
    }

    static List<RagBoundingBox> parseBoundingBoxes(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Collection) {
            Collection<?> collection = (Collection<?>) value;
            if (collection.isEmpty()) {
                return null;
            }
            List<RagBoundingBox> boxes = new ArrayList<RagBoundingBox>(collection.size());
            for (Object item : collection) {
                if (item instanceof RagBoundingBox) {
                    boxes.add((RagBoundingBox) item);
                } else if (item != null) {
                    try {
                        RagBoundingBox converted = JsonCodec.mapper().convertValue(item, RagBoundingBox.class);
                        if (converted != null) {
                            boxes.add(converted);
                        }
                    } catch (IllegalArgumentException ignore) {
                        // skip malformed item
                    }
                }
            }
            return boxes.isEmpty() ? null : boxes;
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (text.startsWith("[") && text.endsWith("]")) {
                try {
                    List<RagBoundingBox> parsed = JsonCodec.fromJson(text, BBOX_LIST_TYPE);
                    return parsed == null || parsed.isEmpty() ? null : parsed;
                } catch (Exception ignore) {
                    return null;
                }
            }
        }
        return null;
    }

    static List<RagMediaRef> parseMediaRefs(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Collection) {
            Collection<?> collection = (Collection<?>) value;
            if (collection.isEmpty()) {
                return null;
            }
            List<RagMediaRef> refs = new ArrayList<RagMediaRef>(collection.size());
            for (Object item : collection) {
                if (item instanceof RagMediaRef) {
                    refs.add((RagMediaRef) item);
                } else if (item != null) {
                    try {
                        RagMediaRef converted = JsonCodec.mapper().convertValue(item, RagMediaRef.class);
                        if (converted != null) {
                            refs.add(converted);
                        }
                    } catch (IllegalArgumentException ignore) {
                        // skip malformed item
                    }
                }
            }
            return refs.isEmpty() ? null : refs;
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (text.startsWith("[") && text.endsWith("]")) {
                try {
                    List<RagMediaRef> parsed = JsonCodec.fromJson(text, MEDIA_LIST_TYPE);
                    return parsed == null || parsed.isEmpty() ? null : parsed;
                } catch (Exception ignore) {
                    return null;
                }
            }
        }
        return null;
    }

    static String firstNonBlank(String... values) {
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

    private static void putIfAbsentNonBlank(Map<String, Object> target, String key, String value) {
        if (value != null && !value.trim().isEmpty() && !target.containsKey(key)) {
            target.put(key, value.trim());
        }
    }

    private static String normalizeIndex(Integer chunkIndex) {
        return chunkIndex == null ? "-" : String.valueOf(chunkIndex);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
