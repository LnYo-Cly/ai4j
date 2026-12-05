package io.github.lnyocly.ai4j.rag.ingestion;

/**
 * Callback listener receiving phased ingestion progress updates.
 */
public interface IngestionProgressListener {

    void onProgress(IngestionProgressEvent event);

    static IngestionProgressListener noop() {
        return new IngestionProgressListener() {
            @Override
            public void onProgress(IngestionProgressEvent event) {
            }
        };
    }
}
