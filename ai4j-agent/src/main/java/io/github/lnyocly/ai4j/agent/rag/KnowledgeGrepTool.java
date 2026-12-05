package io.github.lnyocly.ai4j.agent.rag;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.agent.util.AgentJson;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Exact/regex grep tool over normalized full text of mounted knowledge documents (including parsed
 * PDF, Word, Markdown, and plain text). Complements semantic {@link RagTool} ({@code knowledge_search})
 * for exact identifiers, error codes, config keys, clause numbers, and cross-document occurrences.
 */
public class KnowledgeGrepTool {

    public static final String DEFAULT_TOOL_NAME = "knowledge_grep";
    public static final String DEFAULT_DESCRIPTION =
            "Exact or regular-expression line search across full normalized text of mounted knowledge documents "
                    + "(including parsed PDF/Office/Markdown). Use alongside knowledge_search when semantic RAG "
                    + "might miss exact symbols, error codes, clause numbers, IDs, or literal occurrences.";

    public static final int DEFAULT_MAX_RESULTS = 30;
    public static final int MAX_ALLOWED_RESULTS = 100;
    public static final int DEFAULT_CONTEXT_LINES = 1;
    public static final int MAX_CONTEXT_LINES = 5;
    public static final int DEFAULT_MAX_LINE_LENGTH = 500;

    private final KnowledgeGrepDataSource dataSource;
    private final String name;
    private final String description;
    private final FilterExpression filterExpression;
    private final Supplier<FilterExpression> filterExpressionSupplier;
    private final Tool cachedTool;

    private KnowledgeGrepTool(Builder builder) {
        if (builder.dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        this.dataSource = builder.dataSource;
        this.name = isBlank(builder.name) ? DEFAULT_TOOL_NAME : builder.name.trim();
        this.description = isBlank(builder.description) ? DEFAULT_DESCRIPTION : builder.description;
        this.filterExpression = builder.filterExpression;
        this.filterExpressionSupplier = builder.filterExpressionSupplier;
        this.cachedTool = buildToolSchema(this.name, this.description);
    }

    public static Builder builder(KnowledgeGrepDataSource dataSource) {
        return new Builder(dataSource);
    }

    public String getName() {
        return name;
    }

    public Tool tool() {
        return cachedTool;
    }

    public KnowledgeGrepTool withAdditionalFilter(FilterExpression extraStaticFilter,
                                                  Supplier<FilterExpression> extraDynamicSupplier) {
        FilterExpression combinedStatic = FilterExpression.and(this.filterExpression, extraStaticFilter);
        Supplier<FilterExpression> combinedSupplier = combineSuppliers(this.filterExpressionSupplier, extraDynamicSupplier);
        return builder(this.dataSource)
                .name(this.name)
                .description(this.description)
                .filterExpression(combinedStatic)
                .filterExpressionSupplier(combinedSupplier)
                .build();
    }

    public TraceableToolExecutor executor() {
        return new KnowledgeGrepExecutor(dataSource, filterExpression, filterExpressionSupplier);
    }

    public static GrepOutcome grepDocuments(List<KnowledgeGrepDataSource.KnowledgeDocumentText> documents,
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
            for (KnowledgeGrepDataSource.KnowledgeDocumentText doc : documents) {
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
                    totalMatches++;
                    docMatchCount++;
                    matchedDocKeys.add(docKey);

                    if ("files_with_matches".equals(outputMode)) {
                        if (documentSummaries.size() >= maxResults) {
                            truncated = true;
                            break;
                        }
                        break;
                    }
                    if ("count".equals(outputMode)) {
                        continue;
                    }
                    // content mode
                    if (matches.size() >= maxResults) {
                        truncated = true;
                        break;
                    }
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
                    if (documentSummaries.size() >= maxResults) {
                        truncated = true;
                    } else {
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
                .append("/").append(outcome.documentsSearched)
                .append(", totalMatches=").append(outcome.totalMatches);
        if (outcome.truncated) {
            sb.append(", truncated=true");
        }
        sb.append("):\n");
        for (Map<String, Object> item : outcome.items) {
            sb.append("[").append(item.get("citationId")).append("] ")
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
                    sb.append("    ").append(b).append("\n");
                }
            }
            if (item.containsKey("content")) {
                sb.append("  > ").append(item.get("content")).append("\n");
            }
            Object afterObj = item.get("after");
            if (afterObj instanceof List) {
                for (Object a : (List<?>) afterObj) {
                    sb.append("    ").append(a).append("\n");
                }
            }
        }
        return sb.toString().trim();
    }

    private static Tool buildToolSchema(String toolName, String description) {
        Tool.Function fn = new Tool.Function();
        fn.setName(toolName);
        fn.setDescription(description);

        Tool.Function.Parameter param = new Tool.Function.Parameter();
        param.setType("object");
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();

        props.put("case_insensitive", prop("boolean", "Perform case-insensitive matching. Defaults to false."));
        props.put("context_lines", prop("integer", "Lines of context before and after each match (0-5, default 1)."));
        props.put("document_id", prop("string", "Optional document ID to restrict search to a single document."));
        props.put("fixed_strings", prop("boolean", "Treat pattern as a literal string instead of a regular expression. Defaults to false."));
        props.put("max_results", prop("integer", "Maximum matches (or documents) to return (default 30, max 100)."));
        props.put("output_mode", enumProp("string",
                "Output format: content (matching lines with context), files_with_matches (matching documents only), or count (match count per document). Defaults to content.",
                Arrays.asList("content", "files_with_matches", "count")));
        props.put("pattern", prop("string", "Regular expression or literal string (when fixed_strings=true) to search for."));

        param.setProperties(props);
        param.setRequired(Collections.singletonList("pattern"));
        fn.setParameters(param);
        return new Tool("function", fn);
    }

    private static Tool.Function.Property prop(String type, String description) {
        Tool.Function.Property p = new Tool.Function.Property();
        p.setType(type);
        p.setDescription(description);
        return p;
    }

    private static Tool.Function.Property enumProp(String type, String description, List<String> enumValues) {
        Tool.Function.Property p = prop(type, description);
        p.setEnumValues(enumValues);
        return p;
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

    private static Supplier<FilterExpression> combineSuppliers(final Supplier<FilterExpression> first,
                                                               final Supplier<FilterExpression> second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return new Supplier<FilterExpression>() {
            @Override
            public FilterExpression get() {
                return FilterExpression.and(first.get(), second.get());
            }
        };
    }

    private static final class KnowledgeGrepExecutor implements TraceableToolExecutor {
        private final KnowledgeGrepDataSource dataSource;
        private final FilterExpression staticFilter;
        private final Supplier<FilterExpression> filterSupplier;
        private final ThreadLocal<GrepTrace> lastTrace = new ThreadLocal<GrepTrace>();

        KnowledgeGrepExecutor(KnowledgeGrepDataSource dataSource,
                              FilterExpression staticFilter,
                              Supplier<FilterExpression> filterSupplier) {
            this.dataSource = dataSource;
            this.staticFilter = staticFilter;
            this.filterSupplier = filterSupplier;
        }

        @Override
        public String execute(AgentToolCall call) throws Exception {
            String rawArgs = call == null ? null : call.getArguments();
            ObjectNode args = isBlank(rawArgs) ? null : AgentJson.parseObjectStrictOrNull(rawArgs);
            String pattern = AgentJson.text(args, "pattern");
            if (isBlank(pattern)) {
                lastTrace.remove();
                return "TOOL_ERROR: pattern is required";
            }
            String documentId = AgentJson.text(args, "document_id");
            boolean caseInsensitive = Boolean.TRUE.equals(AgentJson.booleanObject(args, "case_insensitive"));
            boolean fixedStrings = Boolean.TRUE.equals(AgentJson.booleanObject(args, "fixed_strings"));
            Integer ctxObj = AgentJson.integer(args, "context_lines");
            int contextLines = ctxObj == null ? DEFAULT_CONTEXT_LINES : ctxObj.intValue();
            String outputMode = AgentJson.text(args, "output_mode");
            Integer maxResObj = AgentJson.integer(args, "max_results");
            int maxResults = maxResObj == null ? DEFAULT_MAX_RESULTS : maxResObj.intValue();

            FilterExpression dynamicFilter = filterSupplier == null ? null : filterSupplier.get();
            FilterExpression effectiveFilter = FilterExpression.and(staticFilter, dynamicFilter);

            List<KnowledgeGrepDataSource.KnowledgeDocumentText> docs = dataSource.listDocuments();
            GrepOutcome outcome = grepDocuments(
                    docs, pattern.trim(), documentId, caseInsensitive, fixedStrings,
                    contextLines, outputMode, maxResults, effectiveFilter
            );
            lastTrace.set(GrepTrace.builder()
                    .pattern(outcome.pattern)
                    .outputMode(outcome.outputMode)
                    .documentsSearched(outcome.documentsSearched)
                    .documentsMatched(outcome.documentsMatched)
                    .totalMatches(outcome.totalMatches)
                    .truncated(outcome.truncated)
                    .build());
            return formatOutcomeText(outcome);
        }

        @Override
        public Object lastTrace() {
            return lastTrace.get();
        }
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

    @Data
    @lombok.Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GrepTrace {
        private String pattern;
        private String outputMode;
        private int documentsSearched;
        private int documentsMatched;
        private int totalMatches;
        private boolean truncated;
    }

    public static final class Builder {
        private final KnowledgeGrepDataSource dataSource;
        private String name;
        private String description;
        private FilterExpression filterExpression;
        private Supplier<FilterExpression> filterExpressionSupplier;

        private Builder(KnowledgeGrepDataSource dataSource) {
            this.dataSource = dataSource;
        }

        public Builder name(String name) {
            this.name = name;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder filterExpression(FilterExpression filterExpression) {
            this.filterExpression = filterExpression;
            return this;
        }

        public Builder filterExpressionSupplier(Supplier<FilterExpression> filterExpressionSupplier) {
            this.filterExpressionSupplier = filterExpressionSupplier;
            return this;
        }

        public KnowledgeGrepTool build() {
            return new KnowledgeGrepTool(this);
        }
    }
}
