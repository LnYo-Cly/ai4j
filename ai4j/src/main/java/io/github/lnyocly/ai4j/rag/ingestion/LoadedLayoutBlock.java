package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Structured layout block emitted by MinerU ({@code content_list.json}) or Docling,
 * bridging parser output to frontend PDF highlight boxes and original media references.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LoadedLayoutBlock {

    /** Block type: text, title, table, image, equation, list. */
    private String type;

    private String text;

    /** 1-based page number. */
    private Integer pageNumber;

    private RagBoundingBox bbox;

    /** Optional reference to an extracted image (e.g. {@code images/xxx.png} or stored assetId). */
    private String imageRef;

    private String caption;

    /** Optional character offsets inside {@link LoadedDocument#getContent()}. */
    private Integer charStart;

    private Integer charEnd;
}
