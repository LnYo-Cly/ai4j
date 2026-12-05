package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@link Chunker} decorator that prepends a deterministic contextual header
 * (e.g. {@code [文档: <title> | 型号: <entityLabel> | 章节: <sectionPath>]})
 * to {@code chunk.content} for stronger dense embedding and BM25 anti-confusion recall,
 * while preserving clean original text in {@code chunk.displayContent} for frontend display.
 */
public class ContextualPrefixChunker implements Chunker {

    /**
     * Strategy interface for formatting the contextual prefix prepended to each chunk.
     */
    public interface PrefixFormatter {
        String format(RagDocument document, RagChunk chunk);
    }

    private final Chunker delegate;
    private final PrefixFormatter prefixFormatter;

    public ContextualPrefixChunker(Chunker delegate) {
        this(delegate, defaultFormatter());
    }

    public ContextualPrefixChunker(Chunker delegate, PrefixFormatter prefixFormatter) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate chunker is required");
        }
        this.delegate = delegate;
        this.prefixFormatter = prefixFormatter == null ? defaultFormatter() : prefixFormatter;
    }

    @Override
    public List<RagChunk> chunk(RagDocument document, String content) throws Exception {
        List<RagChunk> rawChunks = delegate.chunk(document, content);
        if (rawChunks == null || rawChunks.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagChunk> decorated = new ArrayList<RagChunk>(rawChunks.size());
        for (RagChunk chunk : rawChunks) {
            if (chunk == null) {
                continue;
            }
            String originalContent = chunk.getContent();
            if (isBlank(originalContent)) {
                decorated.add(chunk);
                continue;
            }
            String cleanDisplay = isBlank(chunk.getDisplayContent()) ? originalContent : chunk.getDisplayContent();
            String prefix = prefixFormatter.format(document, chunk);
            if (isBlank(prefix) || originalContent.startsWith(prefix)) {
                decorated.add(chunk.toBuilder()
                        .displayContent(cleanDisplay)
                        .build());
                continue;
            }
            String prefixedContent = prefix.endsWith("\n")
                    ? prefix + originalContent
                    : prefix + "\n" + originalContent;
            decorated.add(chunk.toBuilder()
                    .content(prefixedContent)
                    .displayContent(cleanDisplay)
                    .build());
        }
        return decorated;
    }

    public static PrefixFormatter defaultFormatter() {
        return new PrefixFormatter() {
            @Override
            public String format(RagDocument document, RagChunk chunk) {
                List<String> parts = new ArrayList<String>(3);
                String title = document == null ? null : firstNonBlank(document.getTitle(), document.getSourceName());
                if (title != null) {
                    parts.add("文档: " + title);
                }
                String entityLabel = resolveEntityLabel(document, chunk);
                if (entityLabel != null) {
                    parts.add("型号: " + entityLabel);
                }
                String section = resolveSectionLabel(chunk);
                if (section != null) {
                    parts.add("章节: " + section);
                }
                if (parts.isEmpty()) {
                    return null;
                }
                StringBuilder sb = new StringBuilder();
                sb.append('[');
                for (int i = 0; i < parts.size(); i++) {
                    if (i > 0) {
                        sb.append(" | ");
                    }
                    sb.append(parts.get(i));
                }
                sb.append(']');
                return sb.toString();
            }
        };
    }

    private static String resolveEntityLabel(RagDocument document, RagChunk chunk) {
        if (document != null && !isBlank(document.getEntityLabel())) {
            return document.getEntityLabel().trim();
        }
        if (chunk != null && chunk.getEntityKeys() != null) {
            for (String key : chunk.getEntityKeys()) {
                if (!isBlank(key)) {
                    return key.trim();
                }
            }
        }
        if (document != null && document.getEntityKeys() != null) {
            for (String key : document.getEntityKeys()) {
                if (!isBlank(key)) {
                    return key.trim();
                }
            }
        }
        return null;
    }

    private static String resolveSectionLabel(RagChunk chunk) {
        if (chunk == null) {
            return null;
        }
        if (chunk.getSectionPath() != null && !chunk.getSectionPath().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (String segment : chunk.getSectionPath()) {
                if (isBlank(segment)) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(" > ");
                }
                sb.append(segment.trim());
            }
            if (sb.length() > 0) {
                return sb.toString();
            }
        }
        return isBlank(chunk.getSectionTitle()) ? null : chunk.getSectionTitle().trim();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
