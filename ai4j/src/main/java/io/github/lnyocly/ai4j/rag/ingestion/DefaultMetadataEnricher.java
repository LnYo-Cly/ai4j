package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes the canonical RAG metadata keys used by retrieval, ACL filtering, anti-confusion routing,
 * and frontend citation/location layers.
 */
public class DefaultMetadataEnricher implements MetadataEnricher {

    @Override
    public void enrich(RagDocument document, RagChunk chunk, Map<String, Object> metadata) {
        if (document == null || chunk == null || metadata == null) {
            return;
        }
        putIfNotBlank(metadata, RagMetadataKeys.CONTENT, chunk.getContent());
        putIfNotBlank(metadata, RagMetadataKeys.DISPLAY_CONTENT, chunk.getDisplayContent());
        putIfNotBlank(metadata, RagMetadataKeys.DOCUMENT_ID, document.getDocumentId());
        putIfNotBlank(metadata, RagMetadataKeys.CHUNK_ID, chunk.getChunkId());
        putIfNotBlank(metadata, RagMetadataKeys.PARENT_CHUNK_ID, chunk.getParentChunkId());
        if (chunk.getChunkRole() != null) {
            metadata.put(RagMetadataKeys.CHUNK_ROLE, chunk.getChunkRole().name());
        }
        putIfNotBlank(metadata, RagMetadataKeys.CHUNK_STRATEGY, chunk.getChunkStrategy());
        putIfNotBlank(metadata, RagMetadataKeys.SOURCE_NAME, document.getSourceName());
        putIfNotBlank(metadata, RagMetadataKeys.SOURCE_PATH, document.getSourcePath());
        putIfNotBlank(metadata, RagMetadataKeys.SOURCE_URI, document.getSourceUri());
        putIfNotBlank(metadata, RagMetadataKeys.SECTION_TITLE, chunk.getSectionTitle());
        putIfNotBlank(metadata, RagMetadataKeys.TENANT, document.getTenant());
        putIfNotBlank(metadata, RagMetadataKeys.BIZ, document.getBiz());
        putIfNotBlank(metadata, RagMetadataKeys.VERSION, document.getVersion());
        putIfNotBlank(metadata, RagMetadataKeys.ENTITY_LABEL, document.getEntityLabel());
        putIfNotBlank(metadata, RagMetadataKeys.DOC_STATUS, document.getStatus());
        putIfNotBlank(metadata, RagMetadataKeys.KNOWLEDGE_LAYER, document.getKnowledgeLayer());
        if (chunk.getChunkIndex() != null) {
            metadata.put(RagMetadataKeys.CHUNK_INDEX, chunk.getChunkIndex());
        }
        if (chunk.getPageNumber() != null) {
            metadata.put(RagMetadataKeys.PAGE_NUMBER, chunk.getPageNumber());
        }
        if (chunk.getPageEnd() != null) {
            metadata.put(RagMetadataKeys.PAGE_END, chunk.getPageEnd());
        }
        if (chunk.getCharStart() != null) {
            metadata.put(RagMetadataKeys.CHAR_START, chunk.getCharStart());
            metadata.put(RagMetadataKeys.START_OFFSET, chunk.getCharStart());
        }
        if (chunk.getCharEnd() != null) {
            metadata.put(RagMetadataKeys.CHAR_END, chunk.getCharEnd());
            metadata.put(RagMetadataKeys.END_OFFSET, chunk.getCharEnd());
        }
        if (chunk.getSectionPath() != null && !chunk.getSectionPath().isEmpty()) {
            metadata.put(RagMetadataKeys.SECTION_PATH, new ArrayList<String>(chunk.getSectionPath()));
        }
        if (chunk.getBboxes() != null && !chunk.getBboxes().isEmpty()) {
            metadata.put(RagMetadataKeys.BBOXES, new ArrayList<Object>(chunk.getBboxes()));
        }
        if (chunk.getMediaRefs() != null && !chunk.getMediaRefs().isEmpty()) {
            metadata.put(RagMetadataKeys.MEDIA_REFS, new ArrayList<Object>(chunk.getMediaRefs()));
        }
        List<String> mergedEntities = mergeStrings(document.getEntityKeys(), chunk.getEntityKeys());
        if (!mergedEntities.isEmpty()) {
            metadata.put(RagMetadataKeys.ENTITY_KEYS, mergedEntities);
            if (!metadata.containsKey(RagMetadataKeys.ENTITY_LABEL)) {
                metadata.put(RagMetadataKeys.ENTITY_LABEL, mergedEntities.get(0));
            }
        }
        if (document.getAllowedRoles() != null && !document.getAllowedRoles().isEmpty()) {
            metadata.put(RagMetadataKeys.ALLOWED_ROLES, new ArrayList<String>(document.getAllowedRoles()));
        }
        if (document.getEffectiveFrom() != null) {
            metadata.put(RagMetadataKeys.EFFECTIVE_FROM, document.getEffectiveFrom());
        }
        if (document.getExpiresAt() != null) {
            metadata.put(RagMetadataKeys.EXPIRES_AT, document.getExpiresAt());
        }
    }

    private List<String> mergeStrings(List<String> first, List<String> second) {
        Set<String> merged = new LinkedHashSet<String>();
        if (first != null) {
            for (String item : first) {
                if (item != null && !item.trim().isEmpty()) {
                    merged.add(item.trim());
                }
            }
        }
        if (second != null) {
            for (String item : second) {
                if (item != null && !item.trim().isEmpty()) {
                    merged.add(item.trim());
                }
            }
        }
        return new ArrayList<String>(merged);
    }

    private void putIfNotBlank(Map<String, Object> metadata, String key, String value) {
        if (key == null || value == null || value.trim().isEmpty()) {
            return;
        }
        metadata.put(key, value.trim());
    }
}
