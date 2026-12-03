package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Emits a compact {@link ChunkRole#SCHEMA} summary chunk for large CSV, TSV, or Markdown tables
 * exceeding a configurable row threshold (default 50 data rows). The summary captures source/sheet name,
 * column headers, total row count, and sample rows so RAG retrieval can discover the dataset while
 * delegating exact aggregation/lookups to tabular query tools.
 *
 * <p>Content below the threshold gracefully delegates to a fallback {@link Chunker} (default {@link TableAwareChunker}).</p>
 */
public class TabularSchemaChunker implements Chunker {

    public static final String STRATEGY = "tabular-schema";
    public static final int DEFAULT_ROW_THRESHOLD = 50;
    public static final int DEFAULT_SAMPLE_ROW_COUNT = 5;

    private final int rowThreshold;
    private final int sampleRowCount;
    private final Chunker fallbackChunker;

    public TabularSchemaChunker() {
        this(DEFAULT_ROW_THRESHOLD, DEFAULT_SAMPLE_ROW_COUNT, new TableAwareChunker());
    }

    public TabularSchemaChunker(int rowThreshold, int sampleRowCount) {
        this(rowThreshold, sampleRowCount, new TableAwareChunker());
    }

    public TabularSchemaChunker(int rowThreshold, int sampleRowCount, Chunker fallbackChunker) {
        if (rowThreshold < 0) {
            throw new IllegalArgumentException("rowThreshold must be >= 0");
        }
        if (sampleRowCount < 0) {
            throw new IllegalArgumentException("sampleRowCount must be >= 0");
        }
        this.rowThreshold = rowThreshold;
        this.sampleRowCount = sampleRowCount;
        this.fallbackChunker = fallbackChunker == null ? new TableAwareChunker() : fallbackChunker;
    }

    @Override
    public List<RagChunk> chunk(RagDocument document, String content) throws Exception {
        if (content == null || content.trim().isEmpty()) {
            return Collections.emptyList();
        }
        ParsedTable parsed = parseTabular(content);
        if (parsed == null || parsed.rows.size() <= rowThreshold) {
            return fallbackChunker.chunk(document, content);
        }

        String sourceName = resolveSourceName(document);
        String summary = formatSchemaSummary(sourceName, parsed, sampleRowCount);
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("tabularFormat", parsed.format);
        metadata.put("tabularSourceName", sourceName);
        metadata.put("tabularColumns", new ArrayList<String>(parsed.headers));
        metadata.put("tabularRowCount", Integer.valueOf(parsed.rows.size()));

        return Collections.singletonList(RagChunk.builder()
                .documentId(document == null ? null : document.getDocumentId())
                .content(summary)
                .chunkIndex(Integer.valueOf(0))
                .chunkRole(ChunkRole.SCHEMA)
                .chunkStrategy(STRATEGY)
                .sectionTitle(sourceName)
                .charStart(Integer.valueOf(0))
                .charEnd(Integer.valueOf(content.length()))
                .metadata(metadata)
                .build());
    }

    /**
     * Returns true when {@code content} contains a CSV, TSV, or Markdown table with more than
     * {@code rowThreshold} data rows.
     */
    public static boolean isLargeTable(String content, int rowThreshold) {
        if (content == null || content.trim().isEmpty()) {
            return false;
        }
        ParsedTable parsed = parseTabular(content);
        return parsed != null && parsed.rows.size() > rowThreshold;
    }

    private static String formatSchemaSummary(String sourceName, ParsedTable table, int maxSamples) {
        StringBuilder sb = new StringBuilder();
        sb.append("[Tabular Schema]\n");
        sb.append("Source: ").append(sourceName).append('\n');
        sb.append("Format: ").append(table.format).append('\n');
        sb.append("Total Rows: ").append(table.rows.size()).append('\n');
        sb.append("Columns (").append(table.headers.size()).append("): ");
        for (int i = 0; i < table.headers.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(table.headers.get(i));
        }

        int sampleLimit = Math.min(maxSamples, table.rows.size());
        if (sampleLimit > 0) {
            sb.append("\nSample Rows (first ").append(sampleLimit).append("):\n");
            appendMarkdownRow(sb, table.headers, table.headers.size());
            sb.append('\n');
            sb.append('|');
            for (int i = 0; i < table.headers.size(); i++) {
                sb.append(" --- |");
            }
            for (int r = 0; r < sampleLimit; r++) {
                sb.append('\n');
                appendMarkdownRow(sb, table.rows.get(r), table.headers.size());
            }
        }
        return sb.toString();
    }

    private static void appendMarkdownRow(StringBuilder sb, List<String> cells, int colCount) {
        sb.append('|');
        for (int c = 0; c < colCount; c++) {
            String cell = c < cells.size() ? cells.get(c) : "";
            String safe = cell == null ? "" : cell.replace("|", "\\|").replace("\n", " ").trim();
            sb.append(' ').append(safe).append(" |");
        }
    }

    private static ParsedTable parseTabular(String content) {
        List<MarkdownStructureChunker.LineSpan> lines = MarkdownStructureChunker.splitLines(content);
        // 1. Try Markdown pipe table first (picks the largest Markdown table in content)
        ParsedTable largestMarkdown = findLargestMarkdownTable(lines);
        if (largestMarkdown != null) {
            return largestMarkdown;
        }
        // 2. Try TSV (tab-separated)
        ParsedTable tsv = parseDelimited(lines, '\t', "TSV");
        if (tsv != null) {
            return tsv;
        }
        // 3. Try CSV (comma-separated)
        return parseDelimited(lines, ',', "CSV");
    }

    private static ParsedTable findLargestMarkdownTable(List<MarkdownStructureChunker.LineSpan> lines) {
        ParsedTable best = null;
        int i = 0;
        int n = lines.size();
        while (i < n) {
            if (MarkdownStructureChunker.isTableStart(lines, i)) {
                List<String> headers = parsePipeCells(lines.get(i).text);
                List<List<String>> rows = new ArrayList<List<String>>();
                i += 2;
                while (i < n && MarkdownStructureChunker.isTableRow(lines.get(i).text)) {
                    rows.add(parsePipeCells(lines.get(i).text));
                    i++;
                }
                if (!headers.isEmpty() && (best == null || rows.size() > best.rows.size())) {
                    best = new ParsedTable("Markdown Table", headers, rows);
                }
            } else {
                i++;
            }
        }
        return best;
    }

    private static List<String> parsePipeCells(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("|")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.endsWith("|")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        String[] parts = trimmed.split("\\|", -1);
        List<String> cells = new ArrayList<String>(parts.length);
        for (String part : parts) {
            cells.add(part.trim());
        }
        return cells;
    }

    private static ParsedTable parseDelimited(List<MarkdownStructureChunker.LineSpan> lines, char delimiter, String format) {
        List<String> nonBlank = new ArrayList<String>();
        for (MarkdownStructureChunker.LineSpan span : lines) {
            if (!span.text.trim().isEmpty()) {
                nonBlank.add(span.text);
            }
        }
        if (nonBlank.size() < 2) {
            return null;
        }
        List<String> headers = parseDelimitedLine(nonBlank.get(0), delimiter);
        if (headers.size() < 2) {
            return null;
        }
        int expectedCols = headers.size();
        List<List<String>> rows = new ArrayList<List<String>>(nonBlank.size() - 1);
        int matchingCols = 0;
        for (int i = 1; i < nonBlank.size(); i++) {
            List<String> row = parseDelimitedLine(nonBlank.get(i), delimiter);
            if (row.size() >= 2) {
                rows.add(row);
                if (row.size() == expectedCols) {
                    matchingCols++;
                }
            }
        }
        if (rows.isEmpty()) {
            return null;
        }
        // Require at least 80% of rows to match the header column count so prose with commas is never misclassified
        if ((double) matchingCols / (double) rows.size() < 0.8d) {
            return null;
        }
        return new ParsedTable(format, headers, rows);
    }

    private static List<String> parseDelimitedLine(String line, char delimiter) {
        List<String> fields = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        int len = line.length();
        for (int i = 0; i < len; i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < len && line.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    current.append(c);
                }
            } else {
                if (c == '"' && current.length() == 0) {
                    inQuotes = true;
                } else if (c == delimiter) {
                    fields.add(current.toString().trim());
                    current.setLength(0);
                } else {
                    current.append(c);
                }
            }
        }
        fields.add(current.toString().trim());
        return fields;
    }

    private static String resolveSourceName(RagDocument document) {
        if (document != null) {
            if (!isBlank(document.getTitle())) {
                return document.getTitle().trim();
            }
            if (!isBlank(document.getSourceName())) {
                return document.getSourceName().trim();
            }
            if (!isBlank(document.getDocumentId())) {
                return document.getDocumentId().trim();
            }
        }
        return "table";
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class ParsedTable {
        final String format;
        final List<String> headers;
        final List<List<String>> rows;

        ParsedTable(String format, List<String> headers, List<List<String>> rows) {
            this.format = format;
            this.headers = headers;
            this.rows = rows;
        }
    }
}
