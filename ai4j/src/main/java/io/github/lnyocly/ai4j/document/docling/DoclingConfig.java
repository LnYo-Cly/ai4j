package io.github.lnyocly.ai4j.document.docling;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Arrays;
import java.util.List;

/**
 * Configuration for self-hosted Docling Serve document conversion endpoints
 * ({@code /v1/convert/file} and {@code /v1/convert/source}).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DoclingConfig {

    /** Base URL of the self-hosted Docling Serve instance. */
    @Builder.Default
    private String baseUrl = "http://localhost:5001";

    /** Optional API key sent via {@link #apiKeyHeader}. */
    private String apiKey;

    /** Header name used to send {@link #apiKey} (default {@code X-Api-Key}). */
    @Builder.Default
    private String apiKeyHeader = "X-Api-Key";

    /** Enable OCR for scanned PDFs / images. */
    @Builder.Default
    private Boolean doOcr = Boolean.TRUE;

    /** Enable table structure recognition. */
    @Builder.Default
    private Boolean doTableStructure = Boolean.TRUE;

    /** Include extracted images in Docling output. */
    @Builder.Default
    private Boolean includeImages = Boolean.TRUE;

    /** Image export mode: {@code embedded} (base64 data URIs), {@code referenced}, or {@code placeholder}. */
    @Builder.Default
    private String imageExportMode = "embedded";

    /** Output formats requested from Docling Serve (default Markdown + structured JSON). */
    @Builder.Default
    private List<String> toFormats = Arrays.asList("md", "json");

    /** HTTP connect timeout in seconds when building a default OkHttpClient. */
    @Builder.Default
    private int connectTimeoutSeconds = 30;

    /** HTTP read timeout in seconds when building a default OkHttpClient. */
    @Builder.Default
    private int readTimeoutSeconds = 300;
}
