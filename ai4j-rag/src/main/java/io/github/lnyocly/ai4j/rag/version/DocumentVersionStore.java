package io.github.lnyocly.ai4j.rag.version;

import java.util.List;
import java.util.Map;

/**
 * Immutable version snapshot store and 5-state indexing tracker for knowledge documents.
 */
public interface DocumentVersionStore {

    /**
     * Records a new immutable document version (auto-incrementing {@code 1 -> 2 -> ...})
     * and returns the stored snapshot.
     */
    DocumentVersionSnapshot recordVersion(String datasetId,
                                          String documentId,
                                          String title,
                                          String sourceName,
                                          String content,
                                          List<DocumentVersionPassage> passages,
                                          KnowledgeIndexStatus indexStatus,
                                          String errorMessage,
                                          Map<String, Object> metadata);

    /**
     * Updates the current 5-state indexing status for a document without mutating prior
     * immutable version contents. If no version exists yet, records an initial status-only stub.
     */
    DocumentVersionSnapshot updateIndexStatus(String datasetId,
                                              String documentId,
                                              KnowledgeIndexStatus indexStatus,
                                              String errorMessage);

    /**
     * Returns the exact immutable snapshot for {@code version}, or {@code null} if absent.
     */
    DocumentVersionSnapshot getVersion(String datasetId, String documentId, int version);

    /**
     * Returns the latest version snapshot for the document, or {@code null} if absent.
     */
    DocumentVersionSnapshot getLatestVersion(String datasetId, String documentId);

    /**
     * Lists all versions of a document in ascending version order ({@code 1, 2, ...}).
     */
    List<DocumentVersionSnapshot> listVersions(String datasetId, String documentId);

    /**
     * Lists the latest snapshot for every tracked document in {@code datasetId}.
     */
    List<DocumentVersionSnapshot> listLatestDocuments(String datasetId);

    /**
     * Deletes all version history for a document.
     */
    boolean deleteDocument(String datasetId, String documentId);

    /**
     * Deletes all version history for an entire dataset.
     */
    boolean deleteDataset(String datasetId);
}
