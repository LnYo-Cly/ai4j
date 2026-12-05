package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagDocument;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Structure-aware Markdown chunker that tracks {@code #}..{@code ######} heading hierarchies into
 * {@code sectionTitle} and {@code sectionPath}, keeps fenced code blocks ({@code ```}) and small
 * Markdown tables atomic without mid-block splits, splits oversized sections cleanly with overlap,
 * and records character offsets ({@code charStart}, {@code charEnd}), {@code chunkStrategy = "markdown-structure"},
 * and {@code chunkRole} ({@link ChunkRole#TABLE} for pure table blocks, {@link ChunkRole#STANDALONE} otherwise).
 */
public class MarkdownStructureChunker implements Chunker {

    public static final String STRATEGY = "markdown-structure";
    public static final int DEFAULT_MAX_CHUNK_SIZE = 1000;
    public static final int DEFAULT_CHUNK_OVERLAP = 150;

    private static final Pattern ATX_HEADING = Pattern.compile("^(#{1,6})[ \\t]+(.+?)(?:[ \\t]+#+)?[ \\t]*$");
    private static final Pattern CODE_FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,}).*$");
    private static final Pattern TABLE_SEPARATOR =
            Pattern.compile("^\\|?[ \\t]*:?-{2,}:?[ \\t]*(?:\\|[ \\t]*:?-{2,}:?[ \\t]*)+\\|?[ \\t]*$|^\\|[ \\t]*:?-{2,}:?[ \\t]*\\|[ \\t]*$");

    private final int maxChunkSize;
    private final int chunkOverlap;

    public MarkdownStructureChunker() {
        this(DEFAULT_MAX_CHUNK_SIZE, DEFAULT_CHUNK_OVERLAP);
    }

    public MarkdownStructureChunker(int maxChunkSize, int chunkOverlap) {
        if (maxChunkSize <= 0) {
            throw new IllegalArgumentException("maxChunkSize must be positive");
        }
        if (chunkOverlap < 0 || chunkOverlap >= maxChunkSize) {
            throw new IllegalArgumentException("chunkOverlap must be >= 0 and < maxChunkSize");
        }
        this.maxChunkSize = maxChunkSize;
        this.chunkOverlap = chunkOverlap;
    }

    @Override
    public List<RagChunk> chunk(RagDocument document, String content) {
        if (content == null || content.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<LineSpan> lines = splitLines(content);
        List<Section> sections = parseSections(lines);

        String docId = document == null ? null : document.getDocumentId();
        List<RagChunk> chunks = new ArrayList<RagChunk>();
        int chunkIndex = 0;

        for (Section section : sections) {
            List<Block> blocks = parseBlocks(section.lines);
            if (blocks.isEmpty()) {
                continue;
            }
            List<EmittedPiece> pieces = packSectionBlocks(blocks, content);
            for (EmittedPiece piece : pieces) {
                if (piece.text == null || piece.text.trim().isEmpty()) {
                    continue;
                }
                ChunkRole role = piece.pureTable ? ChunkRole.TABLE : ChunkRole.STANDALONE;
                chunks.add(RagChunk.builder()
                        .documentId(docId)
                        .content(piece.text.trim())
                        .chunkIndex(Integer.valueOf(chunkIndex++))
                        .chunkRole(role)
                        .chunkStrategy(STRATEGY)
                        .sectionTitle(section.sectionTitle)
                        .sectionPath(section.sectionPath.isEmpty() ? null : new ArrayList<String>(section.sectionPath))
                        .charStart(Integer.valueOf(piece.charStart))
                        .charEnd(Integer.valueOf(piece.charEnd))
                        .build());
            }
        }
        return chunks;
    }

    private List<Section> parseSections(List<LineSpan> lines) {
        List<Section> sections = new ArrayList<Section>();
        String[] headingStack = new String[6];
        Section current = new Section(null, Collections.<String>emptyList());

        boolean inFence = false;
        char fenceChar = 0;
        int fenceLength = 0;

        for (LineSpan line : lines) {
            String text = line.text;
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
                current.lines.add(line);
                continue;
            }

            if (!inFence) {
                Matcher headingMatcher = ATX_HEADING.matcher(text);
                if (headingMatcher.matches()) {
                    if (hasNonBlankLines(current.lines)) {
                        sections.add(current);
                    }
                    int level = headingMatcher.group(1).length();
                    String title = headingMatcher.group(2).trim();
                    headingStack[level - 1] = title;
                    for (int i = level; i < 6; i++) {
                        headingStack[i] = null;
                    }
                    List<String> path = new ArrayList<String>();
                    for (int i = 0; i < level; i++) {
                        if (headingStack[i] != null && !headingStack[i].isEmpty()) {
                            path.add(headingStack[i]);
                        }
                    }
                    current = new Section(title, path);
                    current.lines.add(line);
                    continue;
                }
            }
            current.lines.add(line);
        }
        if (hasNonBlankLines(current.lines)) {
            sections.add(current);
        }
        return sections;
    }

    private List<Block> parseBlocks(List<LineSpan> lines) {
        List<Block> blocks = new ArrayList<Block>();
        int i = 0;
        int n = lines.size();
        while (i < n) {
            LineSpan line = lines.get(i);
            if (line.text.trim().isEmpty()) {
                i++;
                continue;
            }
            // Heading line
            if (ATX_HEADING.matcher(line.text).matches()) {
                blocks.add(new Block(BlockType.HEADING, Collections.singletonList(line)));
                i++;
                continue;
            }
            // Fenced code block (kept atomic)
            Matcher fenceMatcher = CODE_FENCE.matcher(line.text);
            if (fenceMatcher.matches()) {
                String marker = fenceMatcher.group(1);
                char fenceChar = marker.charAt(0);
                int fenceLen = marker.length();
                List<LineSpan> codeLines = new ArrayList<LineSpan>();
                codeLines.add(line);
                i++;
                while (i < n) {
                    LineSpan next = lines.get(i);
                    codeLines.add(next);
                    i++;
                    Matcher closeMatcher = CODE_FENCE.matcher(next.text);
                    if (closeMatcher.matches()) {
                        String closeMarker = closeMatcher.group(1);
                        if (closeMarker.charAt(0) == fenceChar
                                && closeMarker.length() >= fenceLen
                                && next.text.trim().length() == closeMarker.length()) {
                            break;
                        }
                    }
                }
                blocks.add(new Block(BlockType.CODE_FENCE, codeLines));
                continue;
            }
            // Markdown pipe table block
            if (isTableStart(lines, i)) {
                List<LineSpan> tableLines = new ArrayList<LineSpan>();
                tableLines.add(lines.get(i));
                tableLines.add(lines.get(i + 1));
                i += 2;
                while (i < n && isTableRow(lines.get(i).text)) {
                    tableLines.add(lines.get(i));
                    i++;
                }
                blocks.add(new Block(BlockType.TABLE, tableLines));
                continue;
            }
            // Regular prose paragraph (lines until blank line, heading, fence, or table)
            List<LineSpan> proseLines = new ArrayList<LineSpan>();
            while (i < n) {
                LineSpan cur = lines.get(i);
                if (cur.text.trim().isEmpty()) {
                    break;
                }
                if (!proseLines.isEmpty()
                        && (ATX_HEADING.matcher(cur.text).matches()
                        || CODE_FENCE.matcher(cur.text).matches()
                        || isTableStart(lines, i))) {
                    break;
                }
                proseLines.add(cur);
                i++;
            }
            blocks.add(new Block(BlockType.PROSE, proseLines));
        }
        return blocks;
    }

    private List<EmittedPiece> packSectionBlocks(List<Block> blocks, String fullContent) {
        List<EmittedPiece> pieces = new ArrayList<EmittedPiece>();

        // Special case: a section consisting solely of optional heading + single small table
        if (isHeadingPlusSingleTable(blocks)) {
            Block tableBlock = blocks.get(blocks.size() - 1);
            String fullText = joinBlocksText(blocks);
            if (fullText.length() <= maxChunkSize) {
                pieces.add(new EmittedPiece(fullText, blocks.get(0).startOffset(), tableBlock.endOffset(), true));
                return pieces;
            }
            // If heading + table exceeds maxChunkSize, emit heading (if any) + split table rows cleanly
            if (blocks.size() == 2) {
                String heading = blocks.get(0).text();
                emitTableBlock(tableBlock, heading, pieces);
                return pieces;
            }
            emitTableBlock(tableBlock, null, pieces);
            return pieces;
        }

        StringBuilder buffer = new StringBuilder();
        int bufferStart = -1;
        int bufferEnd = -1;
        boolean bufferOnlyTables = true;

        for (Block block : blocks) {
            String blockText = block.text();
            int bStart = block.startOffset();
            int bEnd = block.endOffset();

            if (block.type == BlockType.CODE_FENCE) {
                if (buffer.length() > 0 && buffer.length() + 2 + blockText.length() > maxChunkSize) {
                    pieces.add(new EmittedPiece(buffer.toString(), bufferStart, bufferEnd, bufferOnlyTables && hasOnlyTableLines(buffer.toString())));
                    buffer.setLength(0);
                    bufferStart = -1;
                    bufferEnd = -1;
                    bufferOnlyTables = true;
                }
                if (buffer.length() > 0) {
                    buffer.append("\n\n");
                } else {
                    bufferStart = bStart;
                }
                buffer.append(blockText);
                bufferEnd = bEnd;
                bufferOnlyTables = false;
                // Keep oversized atomic fence by itself
                if (buffer.length() >= maxChunkSize) {
                    pieces.add(new EmittedPiece(buffer.toString(), bufferStart, bufferEnd, false));
                    buffer.setLength(0);
                    bufferStart = -1;
                    bufferEnd = -1;
                    bufferOnlyTables = true;
                }
                continue;
            }

            if (block.type == BlockType.TABLE) {
                if (blockText.length() > maxChunkSize) {
                    if (buffer.length() > 0) {
                        pieces.add(new EmittedPiece(buffer.toString(), bufferStart, bufferEnd, bufferOnlyTables && hasOnlyTableLines(buffer.toString())));
                        buffer.setLength(0);
                        bufferStart = -1;
                        bufferEnd = -1;
                        bufferOnlyTables = true;
                    }
                    emitTableBlock(block, null, pieces);
                    continue;
                }
                if (buffer.length() > 0 && buffer.length() + 2 + blockText.length() > maxChunkSize) {
                    pieces.add(new EmittedPiece(buffer.toString(), bufferStart, bufferEnd, bufferOnlyTables && hasOnlyTableLines(buffer.toString())));
                    buffer.setLength(0);
                    bufferStart = -1;
                    bufferEnd = -1;
                    bufferOnlyTables = true;
                }
                if (buffer.length() > 0) {
                    buffer.append("\n\n");
                    bufferOnlyTables = false;
                } else {
                    bufferStart = bStart;
                    bufferOnlyTables = true;
                }
                buffer.append(blockText);
                bufferEnd = bEnd;
                continue;
            }

            // HEADING or PROSE
            if (blockText.length() > maxChunkSize) {
                if (buffer.length() > 0) {
                    pieces.add(new EmittedPiece(buffer.toString(), bufferStart, bufferEnd, bufferOnlyTables && hasOnlyTableLines(buffer.toString())));
                    buffer.setLength(0);
                    bufferStart = -1;
                    bufferEnd = -1;
                    bufferOnlyTables = true;
                }
                emitOversizedProse(blockText, bStart, pieces);
                continue;
            }

            if (buffer.length() > 0 && buffer.length() + 2 + blockText.length() > maxChunkSize) {
                String flushed = buffer.toString();
                pieces.add(new EmittedPiece(flushed, bufferStart, bufferEnd, bufferOnlyTables && hasOnlyTableLines(flushed)));
                String overlap = computeOverlapTail(flushed);
                buffer.setLength(0);
                if (!overlap.isEmpty() && overlap.length() + 2 + blockText.length() <= maxChunkSize) {
                    buffer.append(overlap).append("\n\n").append(blockText);
                    bufferStart = Math.max(0, bufferEnd - overlap.length());
                    bufferEnd = bEnd;
                    bufferOnlyTables = false;
                } else {
                    buffer.append(blockText);
                    bufferStart = bStart;
                    bufferEnd = bEnd;
                    bufferOnlyTables = false;
                }
                continue;
            }

            if (buffer.length() > 0) {
                buffer.append("\n\n");
            } else {
                bufferStart = bStart;
            }
            buffer.append(blockText);
            bufferEnd = bEnd;
            bufferOnlyTables = false;
        }

        if (buffer.length() > 0) {
            String flushed = buffer.toString();
            pieces.add(new EmittedPiece(flushed, bufferStart, bufferEnd, bufferOnlyTables && hasOnlyTableLines(flushed)));
        }

        // Clamp offsets defensively against fullContent length
        int contentLen = fullContent.length();
        for (EmittedPiece piece : pieces) {
            piece.charStart = Math.max(0, Math.min(piece.charStart, contentLen));
            piece.charEnd = Math.max(piece.charStart, Math.min(piece.charEnd, contentLen));
        }
        return pieces;
    }

    private void emitTableBlock(Block tableBlock, String optionalHeading, List<EmittedPiece> pieces) {
        List<LineSpan> lines = tableBlock.lines;
        String headerPrefix = (optionalHeading == null ? "" : optionalHeading + "\n\n")
                + lines.get(0).text + "\n" + lines.get(1).text;
        if (lines.size() <= 2) {
            pieces.add(new EmittedPiece(headerPrefix, tableBlock.startOffset(), tableBlock.endOffset(), true));
            return;
        }
        StringBuilder current = new StringBuilder(headerPrefix);
        int groupStart = lines.get(0).start;
        int groupEnd = lines.get(1).end;
        boolean hasDataRow = false;

        for (int i = 2; i < lines.size(); i++) {
            LineSpan row = lines.get(i);
            if (hasDataRow && current.length() + 1 + row.text.length() > maxChunkSize) {
                pieces.add(new EmittedPiece(current.toString(), groupStart, groupEnd, true));
                current = new StringBuilder(headerPrefix);
                groupStart = row.start;
                hasDataRow = false;
            }
            current.append('\n').append(row.text);
            groupEnd = row.end;
            hasDataRow = true;
        }
        if (hasDataRow) {
            pieces.add(new EmittedPiece(current.toString(), groupStart, groupEnd, true));
        }
    }

    private void emitOversizedProse(String text, int baseOffset, List<EmittedPiece> pieces) {
        int len = text.length();
        int start = 0;
        while (start < len) {
            int maxEnd = Math.min(len, start + maxChunkSize);
            int end = maxEnd;
            if (maxEnd < len) {
                end = findCleanSplitPoint(text, start, maxEnd);
            }
            String segment = text.substring(start, end);
            if (!segment.trim().isEmpty()) {
                pieces.add(new EmittedPiece(segment, baseOffset + start, baseOffset + end, false));
            }
            if (end >= len) {
                break;
            }
            int nextStart = Math.max(start + 1, end - chunkOverlap);
            // Avoid landing mid-word if possible when backing up for overlap
            start = nextStart;
        }
    }

    private int findCleanSplitPoint(String text, int start, int maxEnd) {
        int minAcceptable = start + Math.max(1, (maxEnd - start) / 2);
        for (int i = maxEnd; i > minAcceptable; i--) {
            char c = text.charAt(i - 1);
            if (c == '\n' || c == '。' || c == '！' || c == '？' || c == '；'
                    || c == '.' || c == '!' || c == '?' || c == ';') {
                return i;
            }
        }
        for (int i = maxEnd; i > minAcceptable; i--) {
            if (Character.isWhitespace(text.charAt(i - 1))) {
                return i;
            }
        }
        return maxEnd;
    }

    private String computeOverlapTail(String text) {
        if (chunkOverlap <= 0 || text == null || text.isEmpty()) {
            return "";
        }
        if (text.length() <= chunkOverlap) {
            return text.trim();
        }
        int start = text.length() - chunkOverlap;
        // Prefer starting at a clean whitespace boundary if nearby
        int newline = text.indexOf('\n', start);
        if (newline > start && newline < text.length() - 1) {
            return text.substring(newline + 1).trim();
        }
        return text.substring(start).trim();
    }

    private static boolean isHeadingPlusSingleTable(List<Block> blocks) {
        if (blocks.size() == 1 && blocks.get(0).type == BlockType.TABLE) {
            return true;
        }
        return blocks.size() == 2
                && blocks.get(0).type == BlockType.HEADING
                && blocks.get(1).type == BlockType.TABLE;
    }

    private static boolean hasOnlyTableLines(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        String[] lines = text.split("\\r?\\n");
        List<String> nonEmpty = new ArrayList<String>();
        for (String line : lines) {
            if (!line.trim().isEmpty()) {
                nonEmpty.add(line.trim());
            }
        }
        if (nonEmpty.size() < 2) {
            return false;
        }
        return nonEmpty.get(0).indexOf('|') >= 0 && TABLE_SEPARATOR.matcher(nonEmpty.get(1)).matches();
    }

    private static String joinBlocksText(List<Block> blocks) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < blocks.size(); i++) {
            if (i > 0) {
                sb.append("\n\n");
            }
            sb.append(blocks.get(i).text());
        }
        return sb.toString();
    }

    static boolean isTableStart(List<LineSpan> lines, int index) {
        if (index + 1 >= lines.size()) {
            return false;
        }
        String header = lines.get(index).text;
        String separator = lines.get(index + 1).text;
        return header.indexOf('|') >= 0 && TABLE_SEPARATOR.matcher(separator.trim()).matches();
    }

    static boolean isTableRow(String line) {
        if (line == null) {
            return false;
        }
        String trimmed = line.trim();
        return !trimmed.isEmpty() && trimmed.indexOf('|') >= 0;
    }

    static boolean hasMarkdownHeadings(String content, int minHeadings) {
        if (content == null || content.trim().isEmpty()) {
            return false;
        }
        int required = Math.max(1, minHeadings);
        List<LineSpan> lines = splitLines(content);
        boolean inFence = false;
        char fenceChar = 0;
        int fenceLen = 0;
        int count = 0;
        for (LineSpan line : lines) {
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
                continue;
            }
            if (!inFence && ATX_HEADING.matcher(line.text).matches()) {
                count++;
                if (count >= required) {
                    return true;
                }
            }
        }
        return false;
    }

    static List<LineSpan> splitLines(String content) {
        List<LineSpan> lines = new ArrayList<LineSpan>();
        int len = content.length();
        int lineStart = 0;
        int i = 0;
        while (i < len) {
            char c = content.charAt(i);
            if (c == '\n' || c == '\r') {
                lines.add(new LineSpan(content.substring(lineStart, i), lineStart, i));
                if (c == '\r' && i + 1 < len && content.charAt(i + 1) == '\n') {
                    i += 2;
                } else {
                    i++;
                }
                lineStart = i;
            } else {
                i++;
            }
        }
        if (lineStart <= len) {
            lines.add(new LineSpan(content.substring(lineStart, len), lineStart, len));
        }
        return lines;
    }

    private static boolean hasNonBlankLines(List<LineSpan> lines) {
        for (LineSpan line : lines) {
            if (!line.text.trim().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private enum BlockType {
        HEADING,
        CODE_FENCE,
        TABLE,
        PROSE
    }

    static final class LineSpan {
        final String text;
        final int start;
        final int end;

        LineSpan(String text, int start, int end) {
            this.text = text;
            this.start = start;
            this.end = end;
        }
    }

    private static final class Section {
        final String sectionTitle;
        final List<String> sectionPath;
        final List<LineSpan> lines = new ArrayList<LineSpan>();

        Section(String sectionTitle, List<String> sectionPath) {
            this.sectionTitle = sectionTitle;
            this.sectionPath = sectionPath;
        }
    }

    private static final class Block {
        final BlockType type;
        final List<LineSpan> lines;

        Block(BlockType type, List<LineSpan> lines) {
            this.type = type;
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

    private static final class EmittedPiece {
        final String text;
        int charStart;
        int charEnd;
        final boolean pureTable;

        EmittedPiece(String text, int charStart, int charEnd, boolean pureTable) {
            this.text = text;
            this.charStart = charStart;
            this.charEnd = charEnd;
            this.pureTable = pureTable;
        }
    }
}
