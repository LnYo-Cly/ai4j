package io.github.lnyocly.ai4j.coding.workspace;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class WorkspaceFileReadResult {

    private String path;

    private String content;

    private int startLine;

    private int endLine;

    private boolean truncated;

    /**
     * Content category: {@code text}, {@code image}, {@code document}, {@code audio},
     * {@code video}, or {@code binary}.
     */
    private String kind;

    /**
     * Detected MIME type (for example {@code text/plain}, {@code image/png},
     * {@code application/pdf}, {@code audio/mpeg}, {@code video/mp4},
     * {@code application/octet-stream}).
     */
    private String mimeType;

    /**
     * File size in bytes.
     */
    private Long sizeBytes;

    /**
     * True when the file was handled as a non-text binary/media asset.
     */
    private boolean binary;

    /**
     * Actionable guidance when binary/media content was not expanded by a handler.
     */
    private String note;
}
