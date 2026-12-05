package io.github.lnyocly.ai4j.tool;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared multi-pass hunk applier for {@code apply_patch} across core SDK and coding runtime.
 *
 * <p>Matching strategy (strictest wins):
 * <ol>
 *   <li>Exact full-hunk match (every {@code ' '} and {@code '-'} line)</li>
 *   <li>Trailing-whitespace-tolerant full-hunk match</li>
 *   <li>Leading/trailing-whitespace-tolerant match with automatic indentation preservation on added lines</li>
 *   <li>Unicode punctuation &amp; whitespace normalized match with indentation preservation</li>
 * </ol>
 * Supports optional {@code @@ <scope>} anchor hints, unified-diff range headers, out-of-order hunks,
 * and actionable diagnostics when a hunk cannot be located.
 */
public final class PatchHunkApplier {

    private static final Pattern UNIFIED_HUNK_HEADER = Pattern.compile(
            "^@@\\s*-\\d+(?:,\\d+)?\\s+\\+\\d+(?:,\\d+)?\\s*@@(.*)$"
    );

    private enum MatchMode {
        EXACT,
        TRIM_END,
        TRIM_BOTH,
        NORMALIZED
    }

    private PatchHunkApplier() {
    }

    public static String applyUpdateBody(String original, List<String> body, String path) {
        List<String> working = splitContentLines(original);
        List<ParsedHunk> hunks = parseHunks(body);

        int cursor = 0;
        for (ParsedHunk hunk : hunks) {
            if (hunk.expectedOldLines.isEmpty()) {
                int insertAt = resolvePureInsertionIndex(working, cursor, hunk.scopeHint);
                List<String> additions = new ArrayList<String>();
                for (HunkLine hl : hunk.lines) {
                    if (hl.prefix == '+') {
                        additions.add(hl.content);
                    }
                }
                working.addAll(insertAt, additions);
                cursor = insertAt + additions.size();
                continue;
            }

            MatchResult match = locateHunk(working, cursor, hunk);
            if (match == null) {
                throw new IllegalArgumentException(buildDiagnosticMessage(working, hunk, path));
            }

            IndentAdjustment indentAdj = (match.mode == MatchMode.TRIM_BOTH || match.mode == MatchMode.NORMALIZED)
                    ? computeIndentAdjustment(working, match.index, hunk.expectedOldLines)
                    : IndentAdjustment.NONE;

            List<String> replacement = new ArrayList<String>();
            int oldOffset = 0;
            for (HunkLine hl : hunk.lines) {
                if (hl.prefix == ' ') {
                    replacement.add(working.get(match.index + oldOffset));
                    oldOffset++;
                } else if (hl.prefix == '-') {
                    oldOffset++;
                } else if (hl.prefix == '+') {
                    replacement.add(indentAdj.apply(hl.content));
                }
            }

            working.subList(match.index, match.index + oldOffset).clear();
            working.addAll(match.index, replacement);
            cursor = match.index + replacement.size();
        }

        return joinLines(working);
    }

    public static List<String> splitContentLines(String content) {
        if (content == null || content.isEmpty()) {
            return new ArrayList<String>();
        }
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.isEmpty()) {
            return new ArrayList<String>();
        }
        String[] parts = normalized.split("\n", -1);
        List<String> lines = new ArrayList<String>();
        int length = parts.length;
        if (length > 0 && parts[length - 1].isEmpty()) {
            length--;
        }
        for (int i = 0; i < length; i++) {
            lines.add(parts[i]);
        }
        return lines;
    }

    public static String joinLines(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                builder.append('\n');
            }
            builder.append(lines.get(i));
        }
        return builder.toString();
    }

    private static List<ParsedHunk> parseHunks(List<String> body) {
        List<List<String>> rawHunks = new ArrayList<List<String>>();
        List<String> current = new ArrayList<String>();
        for (String line : body) {
            if (line == null) {
                continue;
            }
            if (line.startsWith("\\ No newline at end of file")) {
                continue;
            }
            if (line.startsWith("@@")) {
                if (!current.isEmpty()) {
                    rawHunks.add(current);
                    current = new ArrayList<String>();
                }
                current.add(line);
                continue;
            }
            if (line.startsWith(" ") || line.startsWith("+") || line.startsWith("-")) {
                current.add(line);
                continue;
            }
            if (line.trim().isEmpty()) {
                current.add(" ");
                continue;
            }
            throw new IllegalArgumentException("Unsupported update body line: " + line);
        }
        if (!current.isEmpty()) {
            rawHunks.add(current);
        }
        if (rawHunks.isEmpty()) {
            throw new IllegalArgumentException("Update file patch must contain at least one hunk");
        }

        List<ParsedHunk> parsed = new ArrayList<ParsedHunk>();
        for (int i = 0; i < rawHunks.size(); i++) {
            List<String> raw = rawHunks.get(i);
            String scopeHint = null;
            List<HunkLine> hunkLines = new ArrayList<HunkLine>();
            List<String> expectedOld = new ArrayList<String>();
            for (String line : raw) {
                if (line.startsWith("@@")) {
                    scopeHint = extractScopeHint(line);
                    continue;
                }
                if (line.isEmpty()) {
                    throw new IllegalArgumentException("Invalid empty patch line in update body");
                }
                char prefix = line.charAt(0);
                String content = line.substring(1);
                if (prefix != ' ' && prefix != '-' && prefix != '+') {
                    throw new IllegalArgumentException("Unsupported update line: " + line);
                }
                hunkLines.add(new HunkLine(prefix, content));
                if (prefix == ' ' || prefix == '-') {
                    expectedOld.add(content);
                }
            }
            parsed.add(new ParsedHunk(i + 1, scopeHint, hunkLines, expectedOld));
        }
        return parsed;
    }

    private static String extractScopeHint(String headerLine) {
        if (headerLine == null || !headerLine.startsWith("@@")) {
            return null;
        }
        Matcher unified = UNIFIED_HUNK_HEADER.matcher(headerLine);
        if (unified.matches()) {
            String trailing = unified.group(1) == null ? "" : unified.group(1).trim();
            return trailing.isEmpty() ? null : trailing;
        }
        String rest = headerLine.substring(2).trim();
        return rest.isEmpty() ? null : rest;
    }

    private static int resolvePureInsertionIndex(List<String> working, int cursor, String scopeHint) {
        if (scopeHint != null) {
            int scopeIdx = findScopeLine(working, cursor, scopeHint);
            if (scopeIdx < 0 && cursor > 0) {
                scopeIdx = findScopeLine(working, 0, scopeHint);
            }
            if (scopeIdx >= 0) {
                return Math.min(working.size(), scopeIdx + 1);
            }
        }
        return Math.max(0, Math.min(cursor, working.size()));
    }

    private static MatchResult locateHunk(List<String> working, int cursor, ParsedHunk hunk) {
        int clampedCursor = Math.max(0, Math.min(cursor, working.size()));
        int searchStart = clampedCursor;
        if (hunk.scopeHint != null) {
            int scopeIdx = findScopeLine(working, clampedCursor, hunk.scopeHint);
            if (scopeIdx < 0 && clampedCursor > 0) {
                scopeIdx = findScopeLine(working, 0, hunk.scopeHint);
            }
            if (scopeIdx >= 0) {
                searchStart = scopeIdx;
            }
        }

        MatchMode[] modes = new MatchMode[]{
                MatchMode.EXACT,
                MatchMode.TRIM_END,
                MatchMode.TRIM_BOTH,
                MatchMode.NORMALIZED
        };

        // Pass 1: try strictest-to-fuzziest from preferred start (scope hint or cursor) forward
        for (MatchMode mode : modes) {
            int idx = findSequence(working, searchStart, working.size(), hunk.expectedOldLines, mode);
            if (idx >= 0) {
                return new MatchResult(idx, mode);
            }
        }

        // Pass 2: allow out-of-order hunks or scope hints earlier in the file
        if (searchStart > 0) {
            int endBound = Math.min(working.size(), searchStart + hunk.expectedOldLines.size() - 1);
            for (MatchMode mode : modes) {
                int idx = findSequence(working, 0, endBound, hunk.expectedOldLines, mode);
                if (idx >= 0) {
                    return new MatchResult(idx, mode);
                }
            }
        }

        return null;
    }

    private static int findScopeLine(List<String> lines, int fromIndex, String scopeHint) {
        String trimmedHint = scopeHint.trim();
        String normHint = normalizePunctuation(trimmedHint);
        for (int i = Math.max(0, fromIndex); i < lines.size(); i++) {
            String candidate = lines.get(i);
            if (candidate.trim().equals(trimmedHint)) {
                return i;
            }
        }
        for (int i = Math.max(0, fromIndex); i < lines.size(); i++) {
            String candidate = normalizePunctuation(lines.get(i).trim());
            if (candidate.contains(normHint)) {
                return i;
            }
        }
        return -1;
    }

    private static int findSequence(List<String> lines,
                                    int fromIndex,
                                    int endExclusive,
                                    List<String> pattern,
                                    MatchMode mode) {
        int size = pattern.size();
        int maxStart = Math.min(endExclusive, lines.size()) - size;
        for (int i = Math.max(0, fromIndex); i <= maxStart; i++) {
            boolean matched = true;
            for (int j = 0; j < size; j++) {
                if (!linesMatch(lines.get(i + j), pattern.get(j), mode)) {
                    matched = false;
                    break;
                }
            }
            if (matched) {
                return i;
            }
        }
        return -1;
    }

    private static boolean linesMatch(String actual, String expected, MatchMode mode) {
        switch (mode) {
            case EXACT:
                return actual.equals(expected);
            case TRIM_END:
                return trimEnd(actual).equals(trimEnd(expected));
            case TRIM_BOTH:
                return actual.trim().equals(expected.trim());
            case NORMALIZED:
                return normalizePunctuation(actual.trim()).equals(normalizePunctuation(expected.trim()));
            default:
                return actual.equals(expected);
        }
    }

    private static IndentAdjustment computeIndentAdjustment(List<String> working,
                                                            int matchStart,
                                                            List<String> expectedOldLines) {
        String detectedFileIndent = null;
        String detectedPatchIndent = null;
        int minPatchIndentLen = Integer.MAX_VALUE;

        for (int i = 0; i < expectedOldLines.size(); i++) {
            String expected = expectedOldLines.get(i);
            String actual = working.get(matchStart + i);
            if (expected.trim().isEmpty() || actual.trim().isEmpty()) {
                continue;
            }
            String pIndent = leadingWhitespace(expected);
            String aIndent = leadingWhitespace(actual);
            if (pIndent.length() < minPatchIndentLen) {
                minPatchIndentLen = pIndent.length();
                detectedPatchIndent = pIndent;
                detectedFileIndent = aIndent;
            }
        }

        if (detectedFileIndent == null || detectedPatchIndent == null || detectedFileIndent.equals(detectedPatchIndent)) {
            return IndentAdjustment.NONE;
        }
        return new IndentAdjustment(detectedPatchIndent, detectedFileIndent);
    }

    private static String buildDiagnosticMessage(List<String> working, ParsedHunk hunk, String path) {
        StringBuilder sb = new StringBuilder();
        sb.append("Failed to locate patch hunk #").append(hunk.number).append(" in file: ").append(path);
        String anchorSample = null;
        for (String line : hunk.expectedOldLines) {
            if (!line.trim().isEmpty()) {
                anchorSample = line;
                break;
            }
        }
        if (anchorSample != null) {
            sb.append(" (expected line: '").append(clip(anchorSample.trim(), 100)).append("'");
            int bestLineIdx = findClosestLineIndex(working, anchorSample);
            if (bestLineIdx >= 0) {
                sb.append("; closest file line L").append(bestLineIdx + 1)
                        .append(": '").append(clip(working.get(bestLineIdx).trim(), 100)).append("'");
            }
            sb.append(")");
        }
        return sb.toString();
    }

    private static int findClosestLineIndex(List<String> lines, String target) {
        String normTarget = normalizePunctuation(target.trim());
        if (normTarget.isEmpty()) {
            return -1;
        }
        int bestIdx = -1;
        double bestScore = 0.45d;
        for (int i = 0; i < lines.size(); i++) {
            String candidate = normalizePunctuation(lines.get(i).trim());
            if (candidate.isEmpty()) {
                continue;
            }
            double score = similarityScore(normTarget, candidate);
            if (score > bestScore) {
                bestScore = score;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static double similarityScore(String a, String b) {
        if (a.equals(b)) {
            return 1.0d;
        }
        if (a.contains(b) || b.contains(a)) {
            return (double) Math.min(a.length(), b.length()) / (double) Math.max(a.length(), b.length());
        }
        String[] ta = a.split("\\W+");
        String[] tb = b.split("\\W+");
        int hits = 0;
        int total = 0;
        for (String token : ta) {
            if (token.isEmpty()) {
                continue;
            }
            total++;
            for (String other : tb) {
                if (token.equals(other)) {
                    hits++;
                    break;
                }
            }
        }
        return total == 0 ? 0.0d : (double) hits / (double) total;
    }

    private static String leadingWhitespace(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) {
            i++;
        }
        return s.substring(0, i);
    }

    private static String trimEnd(String s) {
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end);
    }

    private static String normalizePunctuation(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\u2018':
                case '\u2019':
                case '\u201A':
                case '\u201B':
                    out.append('\'');
                    break;
                case '\u201C':
                case '\u201D':
                case '\u201E':
                case '\u201F':
                    out.append('"');
                    break;
                case '\u2010':
                case '\u2011':
                case '\u2012':
                case '\u2013':
                case '\u2014':
                case '\u2015':
                case '\u2212':
                    out.append('-');
                    break;
                case '\u00A0':
                case '\u2002':
                case '\u2003':
                case '\u2009':
                case '\u3000':
                    out.append(' ');
                    break;
                default:
                    out.append(c);
                    break;
            }
        }
        return out.toString();
    }

    private static String clip(String s, int max) {
        if (s == null || s.length() <= max) {
            return s == null ? "" : s;
        }
        return s.substring(0, Math.max(1, max - 1)) + "…";
    }

    private static final class HunkLine {
        private final char prefix;
        private final String content;

        private HunkLine(char prefix, String content) {
            this.prefix = prefix;
            this.content = content;
        }
    }

    private static final class ParsedHunk {
        private final int number;
        private final String scopeHint;
        private final List<HunkLine> lines;
        private final List<String> expectedOldLines;

        private ParsedHunk(int number, String scopeHint, List<HunkLine> lines, List<String> expectedOldLines) {
            this.number = number;
            this.scopeHint = scopeHint;
            this.lines = lines;
            this.expectedOldLines = expectedOldLines;
        }
    }

    private static final class MatchResult {
        private final int index;
        private final MatchMode mode;

        private MatchResult(int index, MatchMode mode) {
            this.index = index;
            this.mode = mode;
        }
    }

    private static final class IndentAdjustment {
        private static final IndentAdjustment NONE = new IndentAdjustment("", "");

        private final String patchBase;
        private final String fileBase;

        private IndentAdjustment(String patchBase, String fileBase) {
            this.patchBase = patchBase;
            this.fileBase = fileBase;
        }

        private String apply(String addedLine) {
            if (this == NONE || addedLine == null || addedLine.trim().isEmpty()) {
                return addedLine;
            }
            if (patchBase.isEmpty()) {
                return fileBase + addedLine;
            }
            if (addedLine.startsWith(patchBase)) {
                return fileBase + addedLine.substring(patchBase.length());
            }
            return addedLine;
        }
    }
}
