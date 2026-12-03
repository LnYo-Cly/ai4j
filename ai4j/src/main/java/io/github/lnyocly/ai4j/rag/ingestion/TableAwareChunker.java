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
 * Table-aware chunker that detects Markdown pipe tables, keeps small tables intact as
 * {@link ChunkRole#TABLE}, splits large tables by row groups while automatically prepending
 * the table header and alignment separator row to every split chunk, and delegates surrounding
 * prose to a configurable fallback {@link Chunker} (default {@link RecursiveTextChunker}).
 */
public class TableAwareChunker implements Chunker {

    public static final String STRATEGY = "table-aware";
    public static final int DEFAULT_MAX_TABLE_CHUNK_SIZE = 1000;
    public static final int DEFAULT_MAX_ROWS_PER_CHUNK = 20;

    private static final Pattern CODE_FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,}).*$");

    private final int maxTableChunkSize;
    private final int maxRowsPerChunk;
    private final Chunker fallbackChunker;

    public TableAwareChunker() {
        this(DEFAULT_MAX_TABLE_CHUNK_SIZE, DEFAULT_MAX_ROWS_PER_CHUNK, new RecursiveTextChunker(1000, 200));
    }

    public TableAwareChunker(int maxTableChunkSize) {
        this(maxTableChunkSize, 0, new RecursiveTextChunker(Math.max(200, maxTableChunkSize), Math.min(200, maxTableChunkSize / 5)));
    }

    public TableAwareChunker(int maxTableChunkSize, Chunker fallbackChunker) {
        this(maxTableChunkSize, 0, fallbackChunker);
    }

    public TableAwareChunker(int maxTableChunkSize, int maxRowsPerChunk, Chunker fallbackChunker) {
        if (maxTableChunkSize <= 0) {
            throw new IllegalArgumentException("maxTableChunkSize must be positive");
        }
        if (maxRowsPerChunk < 0) {
            throw new IllegalArgumentException("maxRowsPerChunk must be >= 0");
        }
        this.maxTableChunkSize = maxTableChunkSize;
        this.maxRowsPerChunk = maxRowsPerChunk;
        this.fallbackChunker = fallbackChunker == null ? new RecursiveTextChunker(1000, 200) : fallbackChunker;
    }

    @Override
    public List<RagChunk> chunk(RagDocument document, String content) throws Exception {
        if (content == null || content.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<MarkdownStructureChunker.LineSpan> lines = MarkdownStructureChunker.splitLines(content);
        List<Segment> segments = segmentLines(lines);

        String docId = document == null ? null : document.getDocumentId();
        List<RagChunk> result = new ArrayList<RagChunk>();
        int chunkIndex = 0;

        for (Segment segment : segments) {
            if (segment.isTable) {
                List<RagChunk> tableChunks = splitTableSegment(docId, segment);
                for (RagChunk tc : tableChunks) {
                    tc.setChunkIndex(Integer.valueOf(chunkIndex++));
                    result.add(tc);
                }
            } else {
                String prose = segment.text();
                if (prose.trim().isEmpty()) {
                    continue;
                }
                List<RagChunk> proseChunks = fallbackChunker.chunk(document, prose);
                if (proseChunks == null || proseChunks.isEmpty()) {
                    continue;
                }
                int searchCursor = 0;
                for (RagChunk pc : proseChunks) {
                    if (pc == null || pc.getContent() == null || pc.getContent().trim().isEmpty()) {
                        continue;
                    }
                    Integer charStart = pc.getCharStart();
                    Integer charEnd = pc.getCharEnd();
                    if (charStart != null && charEnd != null) {
                        charStart = Integer.valueOf(segment.startOffset() + charStart.intValue());
                        charEnd = Integer.valueOf(segment.startOffset() + charEnd.intValue());
                    } else {
                        int found = prose.indexOf(pc.getContent().trim(), searchCursor);
                        if (found < 0) {
                            found = prose.indexOf(pc.getContent().trim());
                        }
                        if (found >= 0) {
                            charStart = Integer.valueOf(segment.startOffset() + found);
                            charEnd = Integer.valueOf(segment.startOffset() + found + pc.getContent().trim().length());
                            searchCursor = found + 1;
                        } else {
                            charStart = Integer.valueOf(segment.startOffset());
                            charEnd = Integer.valueOf(segment.endOffset());
                        }
                    }
                    RagChunk adjusted = pc.toBuilder()
                            .documentId(pc.getDocumentId() == null ? docId : pc.getDocumentId())
                            .chunkIndex(Integer.valueOf(chunkIndex++))
                            .chunkRole(pc.getChunkRole() == null ? ChunkRole.STANDALONE : pc.getChunkRole())
                            .chunkStrategy(isBlank(pc.getChunkStrategy()) ? STRATEGY : pc.getChunkStrategy())
                            .charStart(charStart)
                            .charEnd(charEnd)
                            .build();
                    result.add(adjusted);
                }
            }
        }
        return result;
    }

    private List<Segment> segmentLines(List<MarkdownStructureChunker.LineSpan> lines) {
        List<Segment> segments = new ArrayList<Segment>();
        List<MarkdownStructureChunker.LineSpan> proseBuffer = new ArrayList<MarkdownStructureChunker.LineSpan>();

        boolean inFence = false;
        char fenceChar = 0;
        int fenceLen = 0;

        int i = 0;
        int n = lines.size();
        while (i < n) {
            MarkdownStructureChunker.LineSpan line = lines.get(i);
            Matcher fenceMatcher = CODE_FENCE.matcher(line.text);
            if (fenceMatcher.matches()) {
                String marker = fenceMatcher.group(1);
                if (!inFence) {
                    inFence = true;
                    fenceChar = marker.charAt(0);
                    fenceLen = marker.length();
                } else if (marker.charAt(0) == fenceChar && marker.length() >= fenceLen
                        && line.text.trim().length() == marker.length()) {
                    inFence = false;
                }
                proseBuffer.add(line);
                i++;
                continue;
            }

            if (!inFence && MarkdownStructureChunker.isTableStart(lines, i)) {
                if (!proseBuffer.isEmpty()) {
                    segments.add(new Segment(false, new ArrayList<MarkdownStructureChunker.LineSpan>(proseBuffer)));
                    proseBuffer.clear();
                }
                List<MarkdownStructureChunker.LineSpan> tableLines = new ArrayList<MarkdownStructureChunker.LineSpan>();
                tableLines.add(lines.get(i));
                tableLines.add(lines.get(i + 1));
                i += 2;
                while (i < n && MarkdownStructureChunker.isTableRow(lines.get(i).text)) {
                    tableLines.add(lines.get(i));
                    i++;
                }
                segments.add(new Segment(true, tableLines));
                continue;
            }

            proseBuffer.add(line);
            i++;
        }

        if (!proseBuffer.isEmpty()) {
            segments.add(new Segment(false, proseBuffer));
        }
        return segments;
    }

    private List<RagChunk> splitTableSegment(String docId, Segment segment) {
        List<MarkdownStructureChunker.LineSpan> lines = segment.lines;
        String headerLine = lines.get(0).text;
        String separatorLine = lines.get(1).text;
        String headerBlock = headerLine + "\n" + separatorLine;
        List<MarkdownStructureChunker.LineSpan> dataRows = lines.size() > 2
                ? lines.subList(2, lines.size())
                : Collections.<MarkdownStructureChunker.LineSpan>emptyList();

        String fullTableText = segment.text();
        boolean fitsSize = fullTableText.length() <= maxTableChunkSize;
        boolean fitsRows = maxRowsPerChunk <= 0 || dataRows.size() <= maxRowsPerChunk;

        if (fitsSize && fitsRows) {
            return Collections.singletonList(RagChunk.builder()
                    .documentId(docId)
                    .content(fullTableText.trim())
                    .chunkRole(ChunkRole.TABLE)
                    .chunkStrategy(STRATEGY)
                    .charStart(Integer.valueOf(segment.startOffset()))
                    .charEnd(Integer.valueOf(segment.endOffset()))
                    .build());
        }

        List<TablePart> parts = new ArrayList<TablePart>();
        StringBuilder current = new StringBuilder(headerBlock);
        int rowsInCurrent = 0;
        int partStart = lines.get(0).start;
        int partEnd = lines.get(1).end;

        for (MarkdownStructureChunker.LineSpan row : dataRows) {
            boolean exceedsSize = rowsInCurrent > 0
                    && current.length() + 1 + row.text.length() > maxTableChunkSize;
            boolean exceedsRows = maxRowsPerChunk > 0 && rowsInCurrent >= maxRowsPerChunk;
            if (exceedsSize || exceedsRows) {
                parts.add(new TablePart(current.toString(), partStart, partEnd));
                current = new StringBuilder(headerBlock);
                rowsInCurrent = 0;
                partStart = row.start;
            }
            current.append('\n').append(row.text);
            rowsInCurrent++;
            partEnd = row.end;
        }
        if (rowsInCurrent > 0 || parts.isEmpty()) {
            parts.add(new TablePart(current.toString(), partStart, partEnd));
        }

        List<RagChunk> chunks = new ArrayList<RagChunk>(parts.size());
        int totalParts = parts.size();
        for (int i = 0; i < totalParts; i++) {
            TablePart part = parts.get(i);
            Map<String, Object> meta = new LinkedHashMap<String, Object>();
            meta.put("tablePartIndex", Integer.valueOf(i));
            meta.put("tablePartTotal", Integer.valueOf(totalParts));
            chunks.add(RagChunk.builder()
                    .documentId(docId)
                    .content(part.text.trim())
                    .chunkRole(ChunkRole.TABLE)
                    .chunkStrategy(STRATEGY)
                    .charStart(Integer.valueOf(part.start))
                    .charEnd(Integer.valueOf(part.end))
                    .metadata(meta)
                    .build());
        }
        return chunks;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class Segment {
        final boolean isTable;
        final List<MarkdownStructureChunker.LineSpan> lines;

        Segment(boolean isTable, List<MarkdownStructureChunker.LineSpan> lines) {
            this.isTable = isTable;
            this.lines = lines;
        }

        int startOffset() {
            return lines.get(0).start;
        }

        int endOffset() {
            return lines.get(lines.size() - 1).end;
        }

        String text() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lines.size(); i++) {
                if (i > 0) {
                    sb.append('\n');
                }
                sb.append(lines.get(i).text);
            }
            return sb.toString();
        }
    }

    private static final class TablePart {
        final String text;
        final int start;
        final int end;

        TablePart(String text, int start, int end) {
            this.text = text;
            this.start = start;
            this.end = end;
        }
    }
}
