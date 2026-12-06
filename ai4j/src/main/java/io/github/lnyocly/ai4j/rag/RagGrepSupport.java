package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Shared exact/regex knowledge-base grep engine and LLM/structured formatter reused by both
 * {@code ai4j-agent} ({@code KnowledgeGrepTool}) and {@code ai4j-mcp} ({@code RagMcpServerAdapter}).
 *
 * <p>Guarantees exact truncation accounting across {@code content}, {@code files_with_matches},
 * and {@code count} modes (never over-counting discarded matches or unreturned documents when
 * {@code maxResults} is reached).</p>
 */
public final class RagGrepSupport {

    public static final int DEFAULT_MAX_RESULTS = 30;
    public static final int MAX_ALLOWED_RESULTS = 100;
    public static final int DEFAULT_CONTEXT_LINES = 1;
    public static final int MAX_CONTEXT_LINES = 5;
    public static final int DEFAULT_MAX_LINE_LENGTH = 500;

    private RagGrepSupport() {
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GrepDocument {
        private String datasetId;
        private String documentId;
        private String sourceName;
        private String title;
        private String content;
        private Map<String, Object> metadata;
    }

    public static final class GrepOutcome {
        public final String pattern;
        public final String outputMode;
        public final List<Map<String, Object>> items;
        public final int documentsSearched;
        public final int documentsMatched;
        public final int totalMatches;
        public final boolean truncated;

        public GrepOutcome(String pattern,
                           String outputMode,
                           List<Map<String, Object>> items,
                           int documentsSearched,
                           int documentsMatched,
                           int totalMatches,
                           boolean truncated) {
            this.pattern = pattern;
            this.outputMode = outputMode;
            this.items = items == null ? Collections.<Map<String, Object>>emptyList() : items;
            this.documentsSearched = documentsSearched;
            this.documentsMatched = documentsMatched;
            this.totalMatches = totalMatches;
            this.truncated = truncated;
        }

        public Map<String, Object> toStructuredMap() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("pattern", pattern);
            map.put("outputMode", outputMode);
            map.put("documentsSearched", Integer.valueOf(documentsSearched));
            map.put("documentsMatched", Integer.valueOf(documentsMatched));
            map.put("totalMatches", Integer.valueOf(totalMatches));
            map.put("truncated", Boolean.valueOf(truncated));
            map.put("matches", items);
            return map;
        }
    }

    public static GrepOutcome grepDocuments(List<GrepDocument> documents,
                                            String patternStr,
                                            String documentIdFilter,
                                            boolean caseInsensitive,
                                            boolean fixedStrings,
                                            int contextLines,
                                            String outputModeRaw,
                                            int maxResultsRaw,
                                            FilterExpression effectiveFilter) {
        if (isBlank(patternStr)) {
            throw new IllegalArgumentException("pattern is required");
        }
        String outputMode = normalizeOutputMode(outputModeRaw);
        int maxResults = maxResultsRaw <= 0 ? DEFAULT_MAX_RESULTS : Math.min(maxResultsRaw, MAX_ALLOWED_RESULTS);
        int ctx = Math.max(0, Math.min(contextLines, MAX_CONTEXT_LINES));

        String effectivePattern = fixedStrings ? Pattern.quote(patternStr) : patternStr;
        int flags = caseInsensitive ? (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE) : 0;
        Pattern regex;
        try {
            regex = Pattern.compile(effectivePattern, flags);
        } catch (PatternSyntaxException ex) {
            throw new IllegalArgumentException("Invalid regular expression pattern: " + ex.getMessage(), ex);
        }

        List<Map<String, Object>> matches = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> documentSummaries = new ArrayList<Map<String, Object>>();
        Set<String> matchedDocKeys = new LinkedHashSet<String>();
        int docsSearched = 0;
        int totalMatches = 0;
        boolean truncated = false;

        if (documents != null) {
            for (GrepDocument doc : documents) {
                if (doc == null || isBlank(doc.getContent())) {
                    continue;
                }
                if (!isBlank(documentIdFilter) && !documentIdFilter.trim().equals(doc.getDocumentId())) {
                    continue;
                }
                if (effectiveFilter != null && !FilterEvaluator.matches(doc.getMetadata(), effectiveFilter)) {
                    continue;
                }
                docsSearched++;

                String normalized = doc.getContent().replace("\r\n", "\n").replace('\r', '\n');
                String[] lines = normalized.split("\n", -1);
                String docKey = safeKey(doc.getDatasetId(), doc.getDocumentId());
                int docMatchCount = 0;

                for (int i = 0; i < lines.length; i++) {
                    Matcher m = regex.matcher(lines[i]);
                    if (!m.find()) {
                        continue;
                    }
                    if ("files_with_matches".equals(outputMode)) {
                        if (documentSummaries.size() >= maxResults) {
                            truncated = true;
                            break;
                        }
                        totalMatches++;
                        docMatchCount++;
                        matchedDocKeys.add(docKey);
                        break;
                    }
                    if ("count".equals(outputMode)) {
                        if (docMatchCount == 0 && documentSummaries.size() >= maxResults) {
                            truncated = true;
                            break;
                        }
                        totalMatches++;
                        docMatchCount++;
                        matchedDocKeys.add(docKey);
                        continue;
                    }
                    // content mode: enforce maxResults BEFORE counting so truncated totals are exact
                    if (matches.size() >= maxResults) {
                        truncated = true;
                        break;
                    }
                    totalMatches++;
                    docMatchCount++;
                    matchedDocKeys.add(docKey);

                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("citationId", "S" + (matches.size() + 1));
                    row.put("datasetId", doc.getDatasetId());
                    row.put("documentId", doc.getDocumentId());
                    row.put("sourceName", firstNonBlank(doc.getSourceName(), doc.getTitle(), doc.getDocumentId()));
                    row.put("line", Integer.valueOf(i + 1));
                    row.put("content", truncateLine(lines[i], DEFAULT_MAX_LINE_LENGTH));
                    if (ctx > 0) {
                        List<String> before = new ArrayList<String>();
                        for (int b = Math.max(0, i - ctx); b < i; b++) {
                            before.add(truncateLine(lines[b], DEFAULT_MAX_LINE_LENGTH));
                        }
                        if (!before.isEmpty()) {
                            row.put("before", before);
                        }
                        List<String> after = new ArrayList<String>();
                        for (int a = i + 1; a <= Math.min(lines.length - 1, i + ctx); a++) {
                            after.add(truncateLine(lines[a], DEFAULT_MAX_LINE_LENGTH));
                        }
                        if (!after.isEmpty()) {
                            row.put("after", after);
                        }
                    }
                    matches.add(row);
                }

                if (docMatchCount > 0 && ("files_with_matches".equals(outputMode) || "count".equals(outputMode))) {
                    Map<String, Object> docRow = new LinkedHashMap<String, Object>();
                    docRow.put("citationId", "S" + (documentSummaries.size() + 1));
                    docRow.put("datasetId", doc.getDatasetId());
                    docRow.put("documentId", doc.getDocumentId());
                    docRow.put("sourceName", firstNonBlank(doc.getSourceName(), doc.getTitle(), doc.getDocumentId()));
                    if ("count".equals(outputMode)) {
                        docRow.put("count", Integer.valueOf(docMatchCount));
                    }
                    documentSummaries.add(docRow);
                }
                if (truncated) {
                    break;
                }
            }
        }

        List<Map<String, Object>> effectiveItems = "content".equals(outputMode) ? matches : documentSummaries;
        return new GrepOutcome(patternStr, outputMode, effectiveItems, docsSearched, matchedDocKeys.size(), totalMatches, truncated);
    }

    public static String formatOutcomeText(GrepOutcome outcome) {
        if (outcome == null || outcome.items.isEmpty()) {
            return "No matches found in mounted knowledge documents for pattern: "
                    + (outcome == null ? "" : outcome.pattern)
                    + " (searched " + (outcome == null ? 0 : outcome.documentsSearched) + " documents).";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Knowledge grep matches (pattern=").append(outcome.pattern)
                .append(", mode=").append(outcome.outputMode)
                .append(", documentsMatched=").append(outcome.documentsMatched)
                .append('/').append(outcome.documentsSearched)
                .append(", totalMatches=").append(outcome.totalMatches);
        if (outcome.truncated) {
            sb.append(", truncated=true");
        }
        sb.append("):\n");
        for (Map<String, Object> item : outcome.items) {
            sb.append('[').append(item.get("citationId")).append("] ")
                    .append(item.get("sourceName"))
                    .append(" (doc=").append(item.get("documentId"));
            if (item.get("datasetId") != null) {
                sb.append(", dataset=").append(item.get("datasetId"));
            }
            if (item.containsKey("line")) {
                sb.append(", line=").append(item.get("line"));
            }
            if (item.containsKey("count")) {
                sb.append(", count=").append(item.get("count"));
            }
            sb.append(")\n");
            Object beforeObj = item.get("before");
            if (beforeObj instanceof List) {
                for (Object b : (List<?>) beforeObj) {
                    sb.append("    ").append(b).append('\n');
                }
            }
            if (item.containsKey("content")) {
                sb.append("  > ").append(item.get("content")).append('\n');
            }
            Object afterObj = item.get("after");
            if (afterObj instanceof List) {
                for (Object a : (List<?>) afterObj) {
                    sb.append("    ").append(a).append('\n');
                }
            }
        }
        return sb.toString().trim();
    }

    private static String normalizeOutputMode(String raw) {
        if (isBlank(raw)) {
            return "content";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("content".equals(lower) || "files_with_matches".equals(lower) || "count".equals(lower)) {
            return lower;
        }
        throw new IllegalArgumentException("Unsupported output_mode: " + raw);
    }

    private static String truncateLine(String line, int maxLen) {
        if (line == null) {
            return "";
        }
        return line.length() > maxLen ? line.substring(0, maxLen) + "..." : line;
    }

    private static String safeKey(String datasetId, String documentId) {
        return (datasetId == null ? "" : datasetId) + "::" + (documentId == null ? "" : documentId);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}
