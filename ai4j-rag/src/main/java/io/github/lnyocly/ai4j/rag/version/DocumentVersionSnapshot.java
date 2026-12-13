package io.github.lnyocly.ai4j.rag.version;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Immutable version snapshot of a knowledge document, preserving historical content,
 * passages, SHA-256 digest, and unified 5-state indexing status so historical citations
 * remain resolvable and comparable after newer versions are published.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DocumentVersionSnapshot {

    private String datasetId;
    private String documentId;
    private int version;
    private String title;
    private String sourceName;
    private String content;

    @Builder.Default
    private List<DocumentVersionPassage> passages = Collections.emptyList();

    @Builder.Default
    private KnowledgeIndexStatus indexStatus = KnowledgeIndexStatus.READY;

    private String errorMessage;
    private String sha256;
    private long updatedAtEpochMs;
    private Map<String, Object> metadata;

    /**
     * Zero-leakage stub for unauthorized/revoked callers in document listings.
     * Deliberately strips title, sourceName, content, passages, errorMessage, and metadata.
     */
    public static DocumentVersionSnapshot redactedForAccessDenied(String datasetId,
                                                                  String documentId,
                                                                  int version) {
        return DocumentVersionSnapshot.builder()
                .datasetId(datasetId)
                .documentId(documentId)
                .version(version)
                .indexStatus(KnowledgeIndexStatus.ACCESS_DENIED)
                .passages(Collections.<DocumentVersionPassage>emptyList())
                .updatedAtEpochMs(0L)
                .build();
    }

    /**
     * Locates a passage by {@code passageId}, returning {@code null} if not found.
     */
    public DocumentVersionPassage findPassage(String passageId) {
        if (passageId == null || passageId.trim().isEmpty() || passages == null) {
            return null;
        }
        String target = passageId.trim();
        for (DocumentVersionPassage passage : passages) {
            if (passage != null && target.equals(passage.getPassageId())) {
                return passage;
            }
        }
        return null;
    }
}
