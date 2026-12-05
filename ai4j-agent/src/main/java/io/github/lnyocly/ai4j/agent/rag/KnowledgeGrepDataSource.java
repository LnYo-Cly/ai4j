package io.github.lnyocly.ai4j.agent.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * SPI providing normalized full-text documents from mounted knowledge datasets for exact/regex
 * {@link KnowledgeGrepTool} searches (complementing semantic/BM25 RAG retrieval).
 */
public interface KnowledgeGrepDataSource {

    List<KnowledgeDocumentText> listDocuments() throws Exception;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    class KnowledgeDocumentText {
        private String datasetId;
        private String documentId;
        private String sourceName;
        private String title;
        private String content;
        private Map<String, Object> metadata;
    }
}
