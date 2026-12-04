package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    private static final Pattern CODE_FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,}).*$");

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
        List<MarkdownStructureChunker.LineSpan> lines = MarkdownStructureChunker.splitLines(content);
        int nonBlankLines = countNonBlankLines(lines);

        // 1. Check Markdown pipe tables outside code fences
        List<ParsedTable> markdownTables = findMarkdownTables(lines);
        if (!markdownTables.isEmpty()) {
            if (markdownTables.size() == 1) {
                ParsedTable single = markdownTables.get(0);
                if (single.rows.size() > rowThreshold && isPredominantTable(single, nonBlankLines)) {
                    return Collections.singletonList(buildSchemaChunk(
                            document, single, 0, 0, content.length()));
                }
            }
            List<ParsedTable> largeTables = new ArrayList<ParsedTable>();
            for (ParsedTable table : markdownTables) {
                if (table.rows.size() > rowThreshold) {
                    largeTables.add(table);
                }
            }
            if (!largeTables.isEmpty()) {
                return chunkMixedMarkdownWithLargeTables(document, content, largeTables);
            }
            return fallbackChunker.chunk(document, content);
        }

        // 2. Check predominantly tabular TSV / CSV documents
        ParsedTable delimited = parseDelimited(lines, '\t', "TSV");
        if (delimited == null) {
            delimited = parseDelimited(lines, ',', "CSV");
        }
        if (delimited == null || delimited.rows.size() <= rowThreshold) {
            return fallbackChunker.chunk(document, content);
        }
        return Collections.singletonList(buildSchemaChunk(document, delimited, 0, 0, content.length()));
    }

    /**
     * Returns true when {@code content} is a predominantly tabular CSV, TSV, or Markdown table
     * document with more than {@code rowThreshold} data rows (ignoring fenced code blocks so mixed
     * prose + table documents are never misrouted as pure tables).
     */
    public static boolean isLargeTable(String content, int rowThreshold) {
        if (content == null || content.trim().isEmpty()) {
            return false;
        }
        List<MarkdownStructureChunker.LineSpan> lines = MarkdownStructureChunker.splitLines(content);
        int nonBlankLines = countNonBlankLines(lines);
        List<ParsedTable> markdownTables = findMarkdownTables(lines);
        if (!markdownTables.isEmpty()) {
            if (markdownTables.size() == 1) {
                ParsedTable single = markdownTables.get(0);
                return single.rows.size() > rowThreshold && isPredominantTable(single, nonBlankLines);
            }
            return false;
        }
        ParsedTable tsv = parseDelimited(lines, '\t', "TSV");
        if (tsv != null) {
            return tsv.rows.size() > rowThreshold;
        }
        ParsedTable csv = parseDelimited(lines, ',', "CSV");
        return csv != null && csv.rows.size() > rowThreshold;
    }

    private List<RagChunk> chunkMixedMarkdownWithLargeTables(RagDocument document,
                                                             String content,
                                                             List<ParsedTable> largeTables) throws Exception {
        List<RagChunk> output = new ArrayList<RagChunk>();
        int cursor = 0;
        int nextIndex = 0;
        for (ParsedTable table : largeTables) {
            if (table.charStart > cursor) {
                String before = content.substring(cursor, table.charStart);
                nextIndex = appendFallbackChunks(document, before, cursor, output, nextIndex);
            }
            output.add(buildSchemaChunk(document, table, nextIndex++, table.charStart, table.charEnd));
            cursor = Math.max(cursor, table.charEnd);
        }
        if (cursor < content.length()) {
            String tail = content.substring(cursor);
            appendFallbackChunks(document, tail, cursor, output, nextIndex);
        }
        return output;
    }

    private int appendFallbackChunks(RagDocument document,
                                     String segment,
                                     int baseOffset,
                                     List<RagChunk> output,
                                     int nextIndex) throws Exception {
        if (segment == null || segment.trim().isEmpty()) {
            return nextIndex;
        }
        List<RagChunk> subChunks = fallbackChunker.chunk(document, segment);
        if (subChunks == null || subChunks.isEmpty()) {
            return nextIndex;
        }
        for (RagChunk sub : subChunks) {
            if (sub == null) {
                continue;
            }
            RagChunk.RagChunkBuilder rb = sub.toBuilder()
                    .chunkIndex(Integer.valueOf(nextIndex++));
            if (sub.getCharStart() != null) {
                rb.charStart(Integer.valueOf(baseOffset + sub.getCharStart().intValue()));
            }
            if (sub.getCharEnd() != null) {
                rb.charEnd(Integer.valueOf(baseOffset + sub.getCharEnd().intValue()));
            }
            output.add(rb.build());
        }
        return nextIndex;
    }

    private RagChunk buildSchemaChunk(RagDocument document,
                                      ParsedTable parsed,
                                      int chunkIndex,
                                      int charStart,
                                      int charEnd) {
        String sourceName = resolveSourceName(document);
        String summary = formatSchemaSummary(sourceName, parsed, sampleRowCount);
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("tabularFormat", parsed.format);
        metadata.put("tabularSourceName", sourceName);
        metadata.put("tabularColumns", new ArrayList<String>(parsed.headers));
        metadata.put("tabularRowCount", Integer.valueOf(parsed.rows.size()));

        return RagChunk.builder()
                .documentId(document == null ? null : document.getDocumentId())
                .content(summary)
                .chunkIndex(Integer.valueOf(chunkIndex))
                .chunkRole(ChunkRole.SCHEMA)
                .chunkStrategy(STRATEGY)
                .sectionTitle(sourceName)
                .charStart(Integer.valueOf(charStart))
                .charEnd(Integer.valueOf(charEnd))
                .metadata(metadata)
                .build();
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

    private static int countNonBlankLines(List<MarkdownStructureChunker.LineSpan> lines) {
        int count = 0;
        for (MarkdownStructureChunker.LineSpan line : lines) {
            if (!line.text.trim().isEmpty()) {
                count++;
            }
        }
        return count;
    }

    private static boolean isPredominantTable(ParsedTable table, int totalNonBlankLines) {
        return table != null && totalNonBlankLines > 0 && table.lineCount == totalNonBlankLines;
    }

    private static List<ParsedTable> findMarkdownTables(List<MarkdownStructureChunker.LineSpan> lines) {
        List<ParsedTable> tables = new ArrayList<ParsedTable>();
        int i = 0;
        int n = lines.size();
        boolean inFence = false;
        char fenceChar = 0;
        int fenceLength = 0;
        while (i < n) {
            String text = lines.get(i).text;
            Matcher fenceMatcher = CODE_FENCE.matcher(text);
            if (fenceMatcher.matches()) {
                String marker = fenceMatcher.group(1);
                if (!inFence) {
                    inFence = true;
                    fenceChar = marker.charAt(0);
                    fenceLength = marker.length();
                } else if (marker.charAt(0) == fenceChar && marker.length() >= fenceLength
                        && text.trim().length() == marker.length()) {
                    inFence = false;
                }
                i++;
                continue;
            }
            if (!inFence && MarkdownStructureChunker.isTableStart(lines, i)) {
                int startChar = lines.get(i).start;
                int startLine = i;
                List<String> headers = parsePipeCells(text);
                List<List<String>> rows = new ArrayList<List<String>>();
                i += 2;
                while (i < n && !CODE_FENCE.matcher(lines.get(i).text).matches()
                        && MarkdownStructureChunker.isTableRow(lines.get(i).text)) {
                    rows.add(parsePipeCells(lines.get(i).text));
                    i++;
                }
                int endChar = lines.get(i - 1).end;
                int lineCount = i - startLine;
                if (!headers.isEmpty()) {
                    tables.add(new ParsedTable("Markdown Table", headers, rows, startChar, endChar, lineCount));
                }
            } else {
                i++;
            }
        }
        return tables;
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
        return new ParsedTable(format, headers, rows, 0, 0, rows.size() + 1);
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
        final int charStart;
        final int charEnd;
        final int lineCount;

        ParsedTable(String format, List<String> headers, List<List<String>> rows,
                    int charStart, int charEnd, int lineCount) {
            this.format = format;
            this.headers = headers;
            this.rows = rows;
            this.charStart = charStart;
            this.charEnd = charEnd;
            this.lineCount = lineCount;
        }
    }
}
