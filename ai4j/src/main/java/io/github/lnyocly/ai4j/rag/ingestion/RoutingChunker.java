package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Rules-based {@link Chunker} router allowing a single {@link IngestionPipeline} to mix
 * different chunking strategies (e.g. FAQ, large tabular schema, Markdown hierarchy, parent-child)
 * based on document metadata, MIME type, or content characteristics.
 */
public class RoutingChunker implements Chunker {

    private final List<Rule> rules = new ArrayList<Rule>();
    private final Chunker defaultChunker;

    public RoutingChunker() {
        this(new RecursiveTextChunker(1000, 200));
    }

    public RoutingChunker(Chunker defaultChunker) {
        this.defaultChunker = defaultChunker == null ? new RecursiveTextChunker(1000, 200) : defaultChunker;
    }

    public RoutingChunker addRule(Predicate<RoutingContext> predicate, Chunker chunker) {
        if (predicate == null) {
            throw new IllegalArgumentException("predicate is required");
        }
        if (chunker == null) {
            throw new IllegalArgumentException("chunker is required");
        }
        rules.add(new Rule(predicate, chunker));
        return this;
    }

    public Chunker resolve(RagDocument document, String content) {
        RoutingContext context = new RoutingContext(document, content);
        for (Rule rule : rules) {
            if (rule.predicate.test(context)) {
                return rule.chunker;
            }
        }
        return defaultChunker;
    }

    @Override
    public List<RagChunk> chunk(RagDocument document, String content) throws Exception {
        return resolve(document, content).chunk(document, content);
    }

    /**
     * Matches when document metadata (or corresponding canonical field on {@link RagDocument})
     * equals {@code expectedValue}.
     */
    public static Predicate<RoutingContext> byMetadataEquals(final String key, final Object expectedValue) {
        if (key == null || key.trim().isEmpty()) {
            throw new IllegalArgumentException("key is required");
        }
        final String trimmedKey = key.trim();
        return new Predicate<RoutingContext>() {
            @Override
            public boolean test(RoutingContext ctx) {
                Object actual = ctx == null ? null : ctx.getMetadata(trimmedKey);
                if (expectedValue == null) {
                    return actual == null;
                }
                if (actual == null) {
                    return false;
                }
                if (expectedValue instanceof String) {
                    return String.valueOf(expectedValue).equalsIgnoreCase(String.valueOf(actual).trim());
                }
                return expectedValue.equals(actual);
            }
        };
    }

    /**
     * Matches when document MIME type (from {@code metadata["mimeType"]} or inferred from file extension)
     * matches any of the provided MIME types (exact match or trailing {@code /} prefix such as {@code "text/"}).
     */
    public static Predicate<RoutingContext> byMimeType(final String... mimeTypes) {
        final List<String> targets = new ArrayList<String>();
        if (mimeTypes != null) {
            for (String mime : mimeTypes) {
                if (mime != null && !mime.trim().isEmpty()) {
                    targets.add(mime.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return new Predicate<RoutingContext>() {
            @Override
            public boolean test(RoutingContext ctx) {
                if (ctx == null || targets.isEmpty()) {
                    return false;
                }
                String actual = ctx.getMimeType();
                if (actual == null) {
                    return false;
                }
                String lower = actual.toLowerCase(Locale.ROOT);
                for (String target : targets) {
                    if (target.endsWith("/")) {
                        if (lower.startsWith(target)) {
                            return true;
                        }
                    } else if (lower.equals(target) || lower.startsWith(target + ";")) {
                        return true;
                    }
                }
                return false;
            }
        };
    }

    /**
     * Matches when content contains at least one Markdown ATX heading ({@code #}..{@code ######}) outside code fences.
     */
    public static Predicate<RoutingContext> byMarkdownHeadings() {
        return byMarkdownHeadings(1);
    }

    /**
     * Matches when content contains at least {@code minHeadings} Markdown ATX headings outside code fences.
     */
    public static Predicate<RoutingContext> byMarkdownHeadings(final int minHeadings) {
        return new Predicate<RoutingContext>() {
            @Override
            public boolean test(RoutingContext ctx) {
                return ctx != null && MarkdownStructureChunker.hasMarkdownHeadings(ctx.getContent(), minHeadings);
            }
        };
    }

    /**
     * Matches when content is a CSV, TSV, or Markdown table with more than {@link TabularSchemaChunker#DEFAULT_ROW_THRESHOLD} rows.
     */
    public static Predicate<RoutingContext> byLargeTable() {
        return byLargeTable(TabularSchemaChunker.DEFAULT_ROW_THRESHOLD);
    }

    /**
     * Matches when content is a CSV, TSV, or Markdown table with more than {@code rowThreshold} rows.
     */
    public static Predicate<RoutingContext> byLargeTable(final int rowThreshold) {
        return new Predicate<RoutingContext>() {
            @Override
            public boolean test(RoutingContext ctx) {
                return ctx != null && TabularSchemaChunker.isLargeTable(ctx.getContent(), rowThreshold);
            }
        };
    }

    /**
     * Matches when {@code sourceName} or {@code sourcePath} ends with any of the given extensions (case-insensitive).
     */
    public static Predicate<RoutingContext> byFileExtension(final String... extensions) {
        final List<String> normalized = new ArrayList<String>();
        if (extensions != null) {
            for (String ext : extensions) {
                if (ext != null && !ext.trim().isEmpty()) {
                    String lower = ext.trim().toLowerCase(Locale.ROOT);
                    normalized.add(lower.startsWith(".") ? lower : "." + lower);
                }
            }
        }
        return new Predicate<RoutingContext>() {
            @Override
            public boolean test(RoutingContext ctx) {
                if (ctx == null || normalized.isEmpty()) {
                    return false;
                }
                String name = ctx.getSourceName();
                if (name == null) {
                    return false;
                }
                String lower = name.toLowerCase(Locale.ROOT);
                for (String ext : normalized) {
                    if (lower.endsWith(ext)) {
                        return true;
                    }
                }
                return false;
            }
        };
    }

    /**
     * Immutable routing context passed to rule predicates.
     */
    public static final class RoutingContext {
        private final RagDocument document;
        private final String content;

        public RoutingContext(RagDocument document, String content) {
            this.document = document;
            this.content = content;
        }

        public RagDocument getDocument() {
            return document;
        }

        public String getContent() {
            return content;
        }

        public Object getMetadata(String key) {
            if (document == null || key == null) {
                return null;
            }
            Map<String, Object> metadata = document.getMetadata();
            if (metadata != null && metadata.containsKey(key)) {
                return metadata.get(key);
            }
            if (RagMetadataKeys.TENANT.equals(key)) {
                return document.getTenant();
            }
            if (RagMetadataKeys.BIZ.equals(key)) {
                return document.getBiz();
            }
            if (RagMetadataKeys.VERSION.equals(key)) {
                return document.getVersion();
            }
            if (RagMetadataKeys.DOC_STATUS.equals(key)) {
                return document.getStatus();
            }
            if (RagMetadataKeys.KNOWLEDGE_LAYER.equals(key)) {
                return document.getKnowledgeLayer();
            }
            if (RagMetadataKeys.ENTITY_LABEL.equals(key)) {
                return document.getEntityLabel();
            }
            if (RagMetadataKeys.SOURCE_NAME.equals(key)) {
                return document.getSourceName();
            }
            return null;
        }

        public String getMimeType() {
            Object metaMime = getMetadata("mimeType");
            if (metaMime != null && !String.valueOf(metaMime).trim().isEmpty()) {
                return String.valueOf(metaMime).trim();
            }
            String name = getSourceName();
            if (name == null) {
                return null;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".md") || lower.endsWith(".markdown")) {
                return "text/markdown";
            }
            if (lower.endsWith(".csv")) {
                return "text/csv";
            }
            if (lower.endsWith(".tsv")) {
                return "text/tab-separated-values";
            }
            if (lower.endsWith(".pdf")) {
                return "application/pdf";
            }
            if (lower.endsWith(".txt")) {
                return "text/plain";
            }
            if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                return "text/html";
            }
            return null;
        }

        public String getSourceName() {
            if (document == null) {
                return null;
            }
            if (document.getSourceName() != null && !document.getSourceName().trim().isEmpty()) {
                return document.getSourceName().trim();
            }
            if (document.getSourcePath() != null && !document.getSourcePath().trim().isEmpty()) {
                return document.getSourcePath().trim();
            }
            return null;
        }
    }

    private static final class Rule {
        final Predicate<RoutingContext> predicate;
        final Chunker chunker;

        Rule(Predicate<RoutingContext> predicate, Chunker chunker) {
            this.predicate = predicate;
            this.chunker = chunker;
        }
    }
}
