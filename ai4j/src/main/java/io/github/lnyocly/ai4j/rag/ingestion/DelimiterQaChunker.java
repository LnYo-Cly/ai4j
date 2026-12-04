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
 * Splits FAQ, curated knowledge-base entries, or policy clauses by a custom regex delimiter
 * or Q:/A: headings into atomic {@link ChunkRole#QA} chunks.
 */
public class DelimiterQaChunker implements Chunker {

    public static final String STRATEGY = "delimiter-qa";

    private static final Pattern DEFAULT_QA_HEADING_PATTERN = Pattern.compile(
            "(?im)^[ \\t]*(?:#{1,6}[ \\t]*)?(?:\\*{1,2})?(?:Q\\d*|Question[ \\t]*\\d*|问\\d*|问题[ \\t]*\\d*)[ \\t]*[:：]"
    );
    private static final Pattern FALLBACK_RULE_DELIMITER = Pattern.compile("(?m)^[ \\t]*(?:---+|_{3,}|={3,})[ \\t]*$");

    private final Pattern delimiterPattern;
    private final boolean keepDelimiterWithFollowing;
    private final boolean qaHeadingMode;

    /**
     * Default constructor: splits by Q:/A: headings (English & Chinese variants) with fallback to
     * horizontal rule separators ({@code ---} / {@code ===}) when no Q: headings are present.
     */
    public DelimiterQaChunker() {
        this.delimiterPattern = DEFAULT_QA_HEADING_PATTERN;
        this.keepDelimiterWithFollowing = true;
        this.qaHeadingMode = true;
    }

    /**
     * Custom delimiter regex constructor (delimiter text is discarded between chunks).
     */
    public DelimiterQaChunker(String delimiterRegex) {
        this(Pattern.compile(requireNonBlank(delimiterRegex)), false);
    }

    /**
     * Advanced constructor allowing custom compiled pattern and whether matches remain attached to the following chunk.
     */
    public DelimiterQaChunker(Pattern delimiterPattern, boolean keepDelimiterWithFollowing) {
        if (delimiterPattern == null) {
            throw new IllegalArgumentException("delimiterPattern is required");
        }
        this.delimiterPattern = delimiterPattern;
        this.keepDelimiterWithFollowing = keepDelimiterWithFollowing;
        this.qaHeadingMode = false;
    }

    public static DelimiterQaChunker byQaHeadings() {
        return new DelimiterQaChunker();
    }

    public static DelimiterQaChunker byDelimiter(String delimiterRegex) {
        return new DelimiterQaChunker(delimiterRegex);
    }

    @Override
    public List<RagChunk> chunk(RagDocument document, String content) {
        if (content == null || content.trim().isEmpty()) {
            return Collections.emptyList();
        }
        Pattern activePattern = delimiterPattern;
        boolean keepWithFollowing = keepDelimiterWithFollowing;

        if (qaHeadingMode && !DEFAULT_QA_HEADING_PATTERN.matcher(content).find()) {
            if (FALLBACK_RULE_DELIMITER.matcher(content).find()) {
                activePattern = FALLBACK_RULE_DELIMITER;
                keepWithFollowing = false;
            }
        }

        List<Span> spans = splitSpans(content, activePattern, keepWithFollowing);
        String docId = document == null ? null : document.getDocumentId();
        List<RagChunk> chunks = new ArrayList<RagChunk>(spans.size());
        int chunkIndex = 0;

        for (Span span : spans) {
            String raw = content.substring(span.start, span.end);
            int leadingTrim = countLeadingWhitespace(raw);
            int trailingTrim = countTrailingWhitespace(raw);
            if (leadingTrim >= raw.length()) {
                continue;
            }
            int trimmedStart = span.start + leadingTrim;
            int trimmedEnd = span.end - trailingTrim;
            String trimmedText = content.substring(trimmedStart, trimmedEnd);
            if (trimmedText.isEmpty()) {
                continue;
            }
            chunks.add(RagChunk.builder()
                    .documentId(docId)
                    .content(trimmedText)
                    .chunkIndex(Integer.valueOf(chunkIndex++))
                    .chunkRole(ChunkRole.QA)
                    .chunkStrategy(STRATEGY)
                    .sectionTitle(extractHeadline(trimmedText))
                    .charStart(Integer.valueOf(trimmedStart))
                    .charEnd(Integer.valueOf(trimmedEnd))
                    .build());
        }
        return chunks;
    }

    private static List<Span> splitSpans(String content, Pattern pattern, boolean keepWithFollowing) {
        List<Span> spans = new ArrayList<Span>();
        Matcher matcher = pattern.matcher(content);
        int cursor = 0;
        boolean foundAny = false;
        while (matcher.find()) {
            foundAny = true;
            int matchStart = matcher.start();
            int matchEnd = matcher.end();
            if (keepWithFollowing) {
                if (matchStart > cursor) {
                    spans.add(new Span(cursor, matchStart));
                }
                cursor = matchStart;
            } else {
                if (matchStart > cursor) {
                    spans.add(new Span(cursor, matchStart));
                }
                cursor = matchEnd;
            }
        }
        if (!foundAny) {
            spans.add(new Span(0, content.length()));
        } else if (cursor < content.length()) {
            spans.add(new Span(cursor, content.length()));
        }
        return spans;
    }

    private static String extractHeadline(String text) {
        int nl = text.indexOf('\n');
        String firstLine = (nl >= 0 ? text.substring(0, nl) : text).trim();
        firstLine = firstLine.replaceAll("^#{1,6}\\s*", "");
        firstLine = firstLine.replaceAll("^\\*{1,2}(.*?)\\*{1,2}$", "$1").trim();
        if (firstLine.length() > 120) {
            return firstLine.substring(0, 120).trim();
        }
        return firstLine.isEmpty() ? null : firstLine;
    }

    private static int countLeadingWhitespace(String text) {
        int i = 0;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int countTrailingWhitespace(String text) {
        int count = 0;
        int i = text.length() - 1;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) {
            count++;
            i--;
        }
        return count;
    }

    private static String requireNonBlank(String regex) {
        if (regex == null || regex.trim().isEmpty()) {
            throw new IllegalArgumentException("delimiterRegex is required");
        }
        return regex;
    }

    private static final class Span {
        final int start;
        final int end;

        Span(int start, int end) {
            this.start = start;
            this.end = end;
        }
    }
}
