package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Binary media asset extracted during document parsing (e.g., MinerU / Docling figures and tables).
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class MediaAsset {

    private String assetId;

    private String dataset;

    private String documentId;

    private String fileName;

    @Builder.Default
    private String kind = "image";

    private String mimeType;

    private byte[] bytes;

    /** Original path inside parser archive (e.g. {@code images/fig1.png}). */
    private String originalRef;

    private String caption;

    private String visualDescription;

    /** 1-based page number. */
    private Integer pageNumber;

    private RagBoundingBox bbox;
}
