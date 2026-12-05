package io.github.lnyocly.ai4j.coding.workspace;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Pluggable hook invoked by {@link LocalWorkspaceFileService} / {@code read_file} when reading
 * an image, PDF/Office document, audio, video, or generic binary file.
 *
 * <p>Return a non-null {@link WorkspaceFileReadResult} to provide extracted text, vision/media
 * metadata, or custom formatting. Return {@code null} to fall back to the built-in structured
 * metadata response.
 */
@FunctionalInterface
public interface WorkspaceBinaryFileHandler {

    WorkspaceFileReadResult handle(Path file,
                                   String relativePath,
                                   String kind,
                                   String mimeType,
                                   long sizeBytes,
                                   Integer startLine,
                                   Integer endLine,
                                   Integer maxChars) throws IOException;
}
