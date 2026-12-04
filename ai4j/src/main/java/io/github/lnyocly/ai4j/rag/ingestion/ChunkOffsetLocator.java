package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.ChunkRole;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic character-offset locator that aligns chunks (standalone, Markdown, Parent-Child,
 * contextual-prefixed, and split table blocks) against the normalized source document text and
 * writes canonical {@code charStart}/{@code charEnd} and {@code startOffset}/{@code endOffset}
 * bounds onto each chunk and its metadata.
 */
public final class ChunkOffsetLocator {

    private static final int ANCHOR_LEN = 48;

    private ChunkOffsetLocator() {
    }

    /**
     * Resolves and attaches deterministic character offsets for all {@code chunks} against
     * {@code normalizedContent}.
     */
    public static void locateAll(List<RagChunk> chunks, String normalizedContent) {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        if (normalizedContent == null || normalizedContent.isEmpty()) {
            for (RagChunk chunk : chunks) {
                mirrorOffsetsToMetadata(chunk);
            }
            return;
        }

        int contentLen = normalizedContent.length();
        NormalizedTextIndex normalizedIndex = null;
        Map<String, int[]> parentRanges = new HashMap<String, int[]>();

        // Pass 1: resolve all non-CHILD chunks (PARENT, STANDALONE, TABLE, SCHEMA, null)
        int cursor = 0;
        for (RagChunk chunk : chunks) {
            if (chunk == null || chunk.getChunkRole() == ChunkRole.CHILD) {
                continue;
            }
            String probe = resolveProbeText(chunk);
            int[] range = extractValidRange(chunk, contentLen);
            if (range == null && !probe.isEmpty()) {
                range = findInWindow(normalizedContent, probe, 0, contentLen, cursor);
                if (range == null) {
                    if (normalizedIndex == null) {
                        normalizedIndex = NormalizedTextIndex.build(normalizedContent);
                    }
                    range = normalizedIndex.findInWindow(probe, 0, contentLen, cursor);
                }
                if (range == null) {
                    range = findByAnchors(normalizedContent, probe, 0, contentLen, cursor);
                }
            }
            if (range != null) {
                applyRange(chunk, range[0], range[1], contentLen);
                cursor = Math.max(cursor, Math.min(contentLen, range[0] + 1));
                if (chunk.getChunkRole() == ChunkRole.PARENT && !isBlank(chunk.getChunkId())) {
                    parentRanges.put(chunk.getChunkId().trim(), new int[]{chunk.getCharStart(), chunk.getCharEnd()});
                }
            } else {
                mirrorOffsetsToMetadata(chunk);
            }
        }

        // Pass 2: resolve CHILD chunks strictly inside their parent window first
        Map<String, Integer> childCursors = new HashMap<String, Integer>();
        int orphanCursor = 0;
        for (RagChunk chunk : chunks) {
            if (chunk == null || chunk.getChunkRole() != ChunkRole.CHILD) {
                continue;
            }
            String parentId = isBlank(chunk.getParentChunkId()) ? null : chunk.getParentChunkId().trim();
            int[] parentRange = parentId == null ? null : parentRanges.get(parentId);
            int winStart = parentRange != null ? parentRange[0] : 0;
            int winEnd = parentRange != null ? parentRange[1] : contentLen;
            int childCursor = parentId != null && childCursors.containsKey(parentId)
                    ? childCursors.get(parentId).intValue()
                    : (parentRange != null ? winStart : orphanCursor);

            String probe = resolveProbeText(chunk);
            int[] range = extractValidRange(chunk, contentLen);
            if (range != null && parentRange != null) {
                // Clamp defensively if parent bounds are valid and child fell slightly outside
                if (range[0] < winStart || range[1] > winEnd) {
                    int[] relocated = findInWindow(normalizedContent, probe, winStart, winEnd, childCursor);
                    if (relocated != null) {
                        range = relocated;
                    }
                }
            }
            if (range == null && !probe.isEmpty()) {
                range = findInWindow(normalizedContent, probe, winStart, winEnd, childCursor);
                if (range == null) {
                    if (normalizedIndex == null) {
                        normalizedIndex = NormalizedTextIndex.build(normalizedContent);
                    }
                    range = normalizedIndex.findInWindow(probe, winStart, winEnd, childCursor);
                }
                if (range == null) {
                    range = findByAnchors(normalizedContent, probe, winStart, winEnd, childCursor);
                }
                if (range == null && parentRange != null) {
                    // Fallback to full document if parent window didn't match directly
                    range = findInWindow(normalizedContent, probe, 0, contentLen, winStart);
                    if (range == null) {
                        range = normalizedIndex.findInWindow(probe, 0, contentLen, winStart);
                    }
                }
                if (range == null && parentRange != null) {
                    range = new int[]{winStart, winEnd};
                }
            }
            if (range != null) {
                applyRange(chunk, range[0], range[1], contentLen);
                int nextCursor = Math.min(winEnd, range[0] + 1);
                if (parentId != null) {
                    childCursors.put(parentId, Integer.valueOf(Math.max(childCursor, nextCursor)));
                } else {
                    orphanCursor = Math.max(orphanCursor, nextCursor);
                }
            } else {
                mirrorOffsetsToMetadata(chunk);
            }
        }
    }

    private static int[] extractValidRange(RagChunk chunk, int contentLen) {
        Integer start = chunk.getCharStart();
        Integer end = chunk.getCharEnd();
        if (start == null || end == null) {
            return null;
        }
        int s = Math.max(0, Math.min(start.intValue(), contentLen));
        int e = Math.max(s, Math.min(end.intValue(), contentLen));
        if (s == 0 && e == 0 && !isBlank(resolveProbeText(chunk))) {
            return null;
        }
        return new int[]{s, e};
    }

    private static int[] findInWindow(String content, String probe, int winStart, int winEnd, int cursor) {
        if (probe.isEmpty() || winStart >= winEnd) {
            return null;
        }
        int searchFrom = Math.max(winStart, Math.min(cursor, winEnd));
        int found = content.indexOf(probe, searchFrom);
        if (found >= 0 && found + probe.length() <= winEnd) {
            return new int[]{found, found + probe.length()};
        }
        if (searchFrom > winStart) {
            found = content.indexOf(probe, winStart);
            if (found >= 0 && found + probe.length() <= winEnd) {
                return new int[]{found, found + probe.length()};
            }
        }
        return null;
    }

    private static int[] findByAnchors(String content, String probe, int winStart, int winEnd, int cursor) {
        List<String> lines = nonBlankLines(probe);
        if (lines.isEmpty()) {
            return null;
        }
        // For split Markdown tables with repeated headers, skip header + separator if data rows exist
        int firstLineIdx = 0;
        if (lines.size() >= 3 && lines.get(0).indexOf('|') >= 0 && isTableSeparator(lines.get(1))) {
            firstLineIdx = 2;
        }
        String startAnchor = trimAnchor(lines.get(firstLineIdx), true);
        String endAnchor = trimAnchor(lines.get(lines.size() - 1), false);

        int[] startMatch = findInWindow(content, startAnchor, winStart, winEnd, cursor);
        if (startMatch == null && firstLineIdx > 0) {
            startAnchor = trimAnchor(lines.get(0), true);
            startMatch = findInWindow(content, startAnchor, winStart, winEnd, cursor);
        }
        if (startMatch == null) {
            return null;
        }
        int startPos = startMatch[0];
        int endPos = startMatch[1];
        if (!endAnchor.isEmpty()) {
            int[] endMatch = findInWindow(content, endAnchor, startPos, winEnd, startPos);
            if (endMatch != null && endMatch[1] >= endPos) {
                endPos = endMatch[1];
            }
        }
        return new int[]{startPos, endPos};
    }

    private static void applyRange(RagChunk chunk, int start, int end, int contentLen) {
        int clampedStart = Math.max(0, Math.min(start, contentLen));
        int clampedEnd = Math.max(clampedStart, Math.min(end, contentLen));
        chunk.setCharStart(Integer.valueOf(clampedStart));
        chunk.setCharEnd(Integer.valueOf(clampedEnd));
        mirrorOffsetsToMetadata(chunk);
    }

    private static void mirrorOffsetsToMetadata(RagChunk chunk) {
        if (chunk == null) {
            return;
        }
        Integer start = chunk.getCharStart();
        Integer end = chunk.getCharEnd();
        if (start == null && end == null) {
            return;
        }
        Map<String, Object> metadata = chunk.getMetadata();
        if (metadata == null) {
            metadata = new LinkedHashMap<String, Object>();
            chunk.setMetadata(metadata);
        }
        if (start != null) {
            metadata.put(RagMetadataKeys.CHAR_START, start);
            metadata.put(RagMetadataKeys.START_OFFSET, start);
        }
        if (end != null) {
            metadata.put(RagMetadataKeys.CHAR_END, end);
            metadata.put(RagMetadataKeys.END_OFFSET, end);
        }
    }

    private static String resolveProbeText(RagChunk chunk) {
        if (chunk == null) {
            return "";
        }
        if (!isBlank(chunk.getDisplayContent())) {
            return chunk.getDisplayContent().trim();
        }
        return isBlank(chunk.getContent()) ? "" : chunk.getContent().trim();
    }

    private static List<String> nonBlankLines(String text) {
        String[] parts = text.split("\\r?\\n");
        List<String> lines = new ArrayList<String>(parts.length);
        for (String part : parts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                lines.add(trimmed);
            }
        }
        return lines;
    }

    private static boolean isTableSeparator(String line) {
        if (line == null || line.isEmpty() || line.indexOf('-') < 0) {
            return false;
        }
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c != '|' && c != '-' && c != ':' && !Character.isWhitespace(c)) {
                return false;
            }
        }
        return true;
    }

    private static String trimAnchor(String line, boolean fromStart) {
        if (line.length() <= ANCHOR_LEN) {
            return line;
        }
        return fromStart ? line.substring(0, ANCHOR_LEN) : line.substring(line.length() - ANCHOR_LEN);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /**
     * Whitespace-collapsed view of {@code normalizedContent} with exact index back-mapping.
     */
    private static final class NormalizedTextIndex {
        private final String collapsed;
        private final int[] normToRawStart;
        private final int[] normToRawEnd;

        private NormalizedTextIndex(String collapsed, int[] normToRawStart, int[] normToRawEnd) {
            this.collapsed = collapsed;
            this.normToRawStart = normToRawStart;
            this.normToRawEnd = normToRawEnd;
        }

        private static NormalizedTextIndex build(String raw) {
            int len = raw.length();
            StringBuilder sb = new StringBuilder(len);
            int[] starts = new int[len];
            int[] ends = new int[len];
            int outLen = 0;
            int i = 0;
            while (i < len) {
                char c = raw.charAt(i);
                if (Character.isWhitespace(c)) {
                    int wsStart = i;
                    while (i < len && Character.isWhitespace(raw.charAt(i))) {
                        i++;
                    }
                    if (outLen > 0) {
                        sb.append(' ');
                        starts[outLen] = wsStart;
                        ends[outLen] = i;
                        outLen++;
                    }
                } else {
                    sb.append(c);
                    starts[outLen] = i;
                    ends[outLen] = i + 1;
                    outLen++;
                    i++;
                }
            }
            if (outLen > 0 && sb.charAt(outLen - 1) == ' ') {
                outLen--;
                sb.setLength(outLen);
            }
            int[] trimmedStarts = new int[outLen];
            int[] trimmedEnds = new int[outLen];
            System.arraycopy(starts, 0, trimmedStarts, 0, outLen);
            System.arraycopy(ends, 0, trimmedEnds, 0, outLen);
            return new NormalizedTextIndex(sb.toString(), trimmedStarts, trimmedEnds);
        }

        private int[] findInWindow(String probe, int winStart, int winEnd, int rawCursor) {
            String normProbe = collapseWhitespace(probe);
            if (normProbe.isEmpty() || collapsed.isEmpty()) {
                return null;
            }
            int normWinStart = firstNormIndexAtOrAfter(winStart);
            int normCursor = firstNormIndexAtOrAfter(Math.max(winStart, rawCursor));
            if (normWinStart < 0) {
                return null;
            }
            int found = findNorm(normProbe, normCursor < 0 ? normWinStart : normCursor, winEnd);
            if (found < 0 && normCursor > normWinStart) {
                found = findNorm(normProbe, normWinStart, winEnd);
            }
            if (found < 0) {
                return null;
            }
            int lastCharIdx = found + normProbe.length() - 1;
            return new int[]{normToRawStart[found], normToRawEnd[lastCharIdx]};
        }

        private int findNorm(String normProbe, int normFrom, int rawWinEnd) {
            int pos = collapsed.indexOf(normProbe, normFrom);
            while (pos >= 0) {
                int lastIdx = pos + normProbe.length() - 1;
                if (lastIdx < normToRawEnd.length && normToRawEnd[lastIdx] <= rawWinEnd) {
                    return pos;
                }
                if (pos < normToRawStart.length && normToRawStart[pos] >= rawWinEnd) {
                    return -1;
                }
                pos = collapsed.indexOf(normProbe, pos + 1);
            }
            return -1;
        }

        private int firstNormIndexAtOrAfter(int rawOffset) {
            int lo = 0;
            int hi = normToRawStart.length - 1;
            int ans = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (normToRawStart[mid] >= rawOffset) {
                    ans = mid;
                    hi = mid - 1;
                } else {
                    lo = mid + 1;
                }
            }
            return ans;
        }

        private static String collapseWhitespace(String input) {
            StringBuilder sb = new StringBuilder(input.length());
            boolean inWs = false;
            for (int i = 0; i < input.length(); i++) {
                char c = input.charAt(i);
                if (Character.isWhitespace(c)) {
                    if (sb.length() > 0) {
                        inWs = true;
                    }
                } else {
                    if (inWs) {
                        sb.append(' ');
                        inWs = false;
                    }
                    sb.append(c);
                }
            }
            return sb.toString();
        }
    }
}
