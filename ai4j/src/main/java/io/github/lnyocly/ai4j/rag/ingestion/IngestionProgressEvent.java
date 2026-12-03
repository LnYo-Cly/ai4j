package io.github.lnyocly.ai4j.rag.ingestion;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Progress event emitted during multi-stage document ingestion for frontend upload progress bars and AG-UI streams.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IngestionProgressEvent {

    public enum Stage {
        LOADING,
        EXTRACTING_MEDIA,
        DESCRIBING_IMAGES,
        CHUNKING,
        EMBEDDING,
        INDEXING,
        COMPLETED,
        FAILED
    }

    private Stage stage;

    private String documentId;

    private int current;

    private int total;

    private String message;

    public double getProgressRatio() {
        if (total <= 0) {
            return stage == Stage.COMPLETED ? 1.0d : 0.0d;
        }
        double ratio = (double) current / (double) total;
        return Math.max(0.0d, Math.min(1.0d, ratio));
    }
}
