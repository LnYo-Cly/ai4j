package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.RagDocument;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IngestionRequest {

    private String dataset;

    private String embeddingModel;

    private RagDocument document;

    private IngestionSource source;

    private Chunker chunker;

    @Builder.Default
    private List<LoadedDocumentProcessor> documentProcessors = Collections.emptyList();

    @Builder.Default
    private List<MetadataEnricher> metadataEnrichers = Collections.emptyList();

    @Builder.Default
    private Integer batchSize = 32;

    @Builder.Default
    private Boolean upsert = Boolean.TRUE;

    @Builder.Default
    private Boolean skipExistingContentHash = Boolean.FALSE;

    /**
     * When true, deletes existing chunks for the resolved {@code documentId} before writing new chunks
     * so shrinking/updated documents never leave orphan chunks behind.
     */
    @Builder.Default
    private Boolean replaceExisting = Boolean.FALSE;

    /** Optional progress listener for frontend upload progress / AG-UI streaming. */
    private IngestionProgressListener progressListener;

    /** Max retry attempts for transient embedding / VLM failures (1 = no retry). */
    @Builder.Default
    private Integer maxRetryAttempts = Integer.valueOf(3);

    /** Initial exponential backoff delay in milliseconds between retries. */
    @Builder.Default
    private Long retryBackoffMs = Long.valueOf(250L);

    public IngestionRequest(String dataset,
                            String embeddingModel,
                            RagDocument document,
                            IngestionSource source,
                            Chunker chunker,
                            List<LoadedDocumentProcessor> documentProcessors,
                            List<MetadataEnricher> metadataEnrichers,
                            Integer batchSize,
                            Boolean upsert) {
        this(dataset, embeddingModel, document, source, chunker, documentProcessors, metadataEnrichers,
                batchSize, upsert, Boolean.FALSE, Boolean.FALSE, null, Integer.valueOf(3), Long.valueOf(250L));
    }

    public IngestionRequest(String dataset,
                            String embeddingModel,
                            RagDocument document,
                            IngestionSource source,
                            Chunker chunker,
                            List<LoadedDocumentProcessor> documentProcessors,
                            List<MetadataEnricher> metadataEnrichers,
                            Integer batchSize,
                            Boolean upsert,
                            Boolean skipExistingContentHash) {
        this(dataset, embeddingModel, document, source, chunker, documentProcessors, metadataEnrichers,
                batchSize, upsert, skipExistingContentHash, Boolean.FALSE, null, Integer.valueOf(3), Long.valueOf(250L));
    }
}
