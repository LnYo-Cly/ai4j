package io.github.lnyocly.ai4j.rag;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Structured media reference attached to chunks, hits, and citations so frontends can render
 * original figures/tables directly and text-only agents can call {@code inspect_image(assetId, question)}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class RagMediaRef {

    private String assetId;

    @Builder.Default
    private String kind = "image";

    /** Safe frontend-resolvable URL (never an internal local file path). */
    private String url;

    private String thumbnailUrl;

    private String mimeType;

    private String caption;

    /** Optional VLM-generated structured visual description used for text-only search. */
    private String visualDescription;

    /** 1-based page number where this asset appears. */
    private Integer pageNumber;

    private RagBoundingBox bbox;
}
