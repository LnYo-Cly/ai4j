package io.github.lnyocly.ai4j.agent.rag;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Thread-safe in-memory {@link TabularDataSource} supporting CSV, TSV, Markdown pipe tables,
 * and raw row maps with exact filtering, grouping, aggregations ({@code count/sum/avg/min/max}),
 * sorting, and limits.
 */
public class InMemoryTabularDataSource implements TabularDataSource {

    private static final Pattern MD_SEPARATOR_CELL = Pattern.compile("^:?-{3,}:?$");
    private static final Pattern NUMERIC_WITH_COMMAS = Pattern.compile("^[+-]?\\d{1,3}(,\\d{3})+(\\.\\d+)?$");
    private static final Pattern PLAIN_INTEGER = Pattern.compile("^[+-]?(0|[1-9]\\d*)$");
    private static final Pattern PLAIN_DECIMAL = Pattern.compile("^[+-]?(\\d+\\.\\d+|\\.\\d+)$");

    private final ConcurrentHashMap<String, TableEntry> tables = new ConcurrentHashMap<String, TableEntry>();

    public InMemoryTabularDataSource registerCsv(String tableName, String csvContent) {
        return registerDelimited(tableName, csvContent, ',', null);
    }

    public InMemoryTabularDataSource registerCsv(String tableName, String csvContent, String description) {
        return registerDelimited(tableName, csvContent, ',', description);
    }

    public InMemoryTabularDataSource registerTsv(String tableName, String tsvContent) {
        return registerDelimited(tableName, tsvContent, '\t', null);
    }

    public InMemoryTabularDataSource registerTsv(String tableName, String tsvContent, String description) {
        return registerDelimited(tableName, tsvContent, '\t', description);
    }

    public InMemoryTabularDataSource registerDelimited(String tableName,
                                                       String content,
                                                       char delimiter,
                                                       String description) {
        String key = requireTableName(tableName);
        if (content == null || content.trim().isEmpty()) {
            return registerRows(key, Collections.<String>emptyList(), Collections.<Map<String, Object>>emptyList(), description);
        }
        List<List<String>> parsed = parseDelimited(content, delimiter);
        if (parsed.isEmpty()) {
            return registerRows(key, Collections.<String>emptyList(), Collections.<Map<String, Object>>emptyList(), description);
        }
        List<String> header = normalizeHeaders(parsed.get(0));
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>(Math.max(0, parsed.size() - 1));
        for (int i = 1; i < parsed.size(); i++) {
            List<String> cells = parsed.get(i);
            if (isAllBlank(cells)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            for (int c = 0; c < header.size(); c++) {
                String raw = c < cells.size() ? cells.get(c) : "";
                row.put(header.get(c), parseCellValue(raw));
            }
            rows.add(row);
        }
        return registerRows(key, header, rows, description);
    }

    public InMemoryTabularDataSource registerMarkdownTable(String tableName, String markdownTable) {
        return registerMarkdownTable(tableName, markdownTable, null);
    }

    public InMemoryTabularDataSource registerMarkdownTable(String tableName, String markdownTable, String description) {
        String key = requireTableName(tableName);
        if (markdownTable == null || markdownTable.trim().isEmpty()) {
            return registerRows(key, Collections.<String>emptyList(), Collections.<Map<String, Object>>emptyList(), description);
        }
        String normalized = markdownTable.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n");
        List<List<String>> tableLines = new ArrayList<List<String>>();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || !trimmed.contains("|")) {
                continue;
            }
            List<String> cells = splitMarkdownRow(trimmed);
            if (!cells.isEmpty()) {
                tableLines.add(cells);
            }
        }
        if (tableLines.isEmpty()) {
            return registerRows(key, Collections.<String>emptyList(), Collections.<Map<String, Object>>emptyList(), description);
        }
        List<String> header = normalizeHeaders(tableLines.get(0));
        int startIndex = 1;
        if (tableLines.size() > 1 && isMarkdownSeparatorRow(tableLines.get(1))) {
            startIndex = 2;
        }
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        for (int i = startIndex; i < tableLines.size(); i++) {
            List<String> cells = tableLines.get(i);
            if (isAllBlank(cells) || isMarkdownSeparatorRow(cells)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            for (int c = 0; c < header.size(); c++) {
                String raw = c < cells.size() ? cells.get(c) : "";
                row.put(header.get(c), parseCellValue(raw));
            }
            rows.add(row);
        }
        return registerRows(key, header, rows, description);
    }

    public InMemoryTabularDataSource registerRows(String tableName, List<Map<String, Object>> rows) {
        return registerRows(tableName, null, rows, null);
    }

    public InMemoryTabularDataSource registerRows(String tableName,
                                                  List<String> columns,
                                                  List<Map<String, Object>> rows) {
        return registerRows(tableName, columns, rows, null);
    }

    public InMemoryTabularDataSource registerRows(String tableName,
                                                  List<String> columns,
                                                  List<Map<String, Object>> rows,
                                                  String description) {
        String key = requireTableName(tableName);
        List<Map<String, Object>> safeRows = new ArrayList<Map<String, Object>>();
        Set<String> columnSet = new LinkedHashSet<String>();
        if (columns != null) {
            for (String col : columns) {
                if (!isBlank(col)) {
                    columnSet.add(col.trim());
                }
            }
        }
        if (rows != null) {
            for (Map<String, Object> row : rows) {
                if (row == null) {
                    continue;
                }
                Map<String, Object> copy = new LinkedHashMap<String, Object>();
                for (Map.Entry<String, Object> entry : row.entrySet()) {
                    if (entry != null && !isBlank(entry.getKey())) {
                        String colName = entry.getKey().trim();
                        columnSet.add(colName);
                        copy.put(colName, entry.getValue());
                    }
                }
                safeRows.add(Collections.unmodifiableMap(copy));
            }
        }
        List<String> finalColumns = Collections.unmodifiableList(new ArrayList<String>(columnSet));
        Map<String, String> types = inferColumnTypes(finalColumns, safeRows);
        TableSchema schema = TableSchema.builder()
                .tableName(key)
                .description(isBlank(description) ? null : description.trim())
                .columns(finalColumns)
                .columnTypes(Collections.unmodifiableMap(types))
                .rowCount(safeRows.size())
                .build();
        tables.put(key, new TableEntry(schema, Collections.unmodifiableList(safeRows)));
        return this;
    }

    /**
     * Attaches tenant/ACL or domain metadata to an already registered table for fail-closed
     * {@link TabularQueryTool} access filtering.
     */
    public InMemoryTabularDataSource setTableMetadata(String tableName, Map<String, Object> metadata) {
        String key = requireTableName(tableName);
        TableEntry existing = tables.get(key);
        if (existing == null) {
            throw new IllegalArgumentException("Unknown table: " + key);
        }
        Map<String, Object> copied = metadata == null || metadata.isEmpty()
                ? null
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(metadata));
        tables.put(key, new TableEntry(existing.schema.toBuilder().metadata(copied).build(), existing.rows));
        return this;
    }

    @Override
    public List<String> listTables() {
        List<String> names = new ArrayList<String>(tables.keySet());
        Collections.sort(names);
        return Collections.unmodifiableList(names);
    }

    @Override
    public TableSchema getSchema(String tableName) {
        if (isBlank(tableName)) {
            return null;
        }
        TableEntry entry = tables.get(tableName.trim());
        return entry == null ? null : entry.schema;
    }

    @Override
    public TabularQueryResult query(TabularQuery query) {
        if (query == null || isBlank(query.getTable())) {
            throw new IllegalArgumentException("table is required");
        }
        String tableName = query.getTable().trim();
        TableEntry entry = tables.get(tableName);
        if (entry == null) {
            throw new IllegalArgumentException("Unknown table: " + tableName);
        }

        List<Map<String, Object>> filtered = applyFilters(entry.rows, query.getFilters());
        int matchedCount = filtered.size();

        List<String> outputColumns;
        List<Map<String, Object>> outputRows;

        boolean hasGroupBy = query.getGroupBy() != null && !query.getGroupBy().isEmpty();
        boolean hasAggregations = query.getAggregations() != null && !query.getAggregations().isEmpty();

        if (hasGroupBy || hasAggregations) {
            List<String> groupCols = cleanStringList(query.getGroupBy());
            List<AggregationSpec> aggSpecs = hasAggregations
                    ? query.getAggregations()
                    : Collections.singletonList(AggregationSpec.count());
            outputColumns = buildAggregateColumns(groupCols, aggSpecs);
            outputRows = executeGroupingAndAggregation(filtered, groupCols, aggSpecs);
        } else {
            List<String> selected = cleanStringList(query.getSelect());
            outputColumns = selected.isEmpty() ? new ArrayList<String>(entry.schema.getColumns()) : selected;
            outputRows = projectRows(filtered, outputColumns);
        }

        if (!isBlank(query.getSortBy())) {
            final String sortCol = query.getSortBy().trim();
            final boolean desc = query.isDescending();
            Collections.sort(outputRows, new Comparator<Map<String, Object>>() {
                @Override
                public int compare(Map<String, Object> a, Map<String, Object> b) {
                    Object va = a == null ? null : a.get(sortCol);
                    Object vb = b == null ? null : b.get(sortCol);
                    if (va == null && vb == null) {
                        return 0;
                    }
                    if (va == null) {
                        return 1;
                    }
                    if (vb == null) {
                        return -1;
                    }
                    int cmp = compareNonNull(va, vb);
                    return desc ? -cmp : cmp;
                }
            });
        }

        boolean truncated = false;
        Integer limit = query.getLimit();
        if (limit != null && limit.intValue() > 0 && outputRows.size() > limit.intValue()) {
            outputRows = new ArrayList<Map<String, Object>>(outputRows.subList(0, limit.intValue()));
            truncated = true;
        }

        return TabularQueryResult.builder()
                .table(tableName)
                .columns(outputColumns)
                .rows(outputRows)
                .matchedRowCount(matchedCount)
                .totalRowCount(entry.rows.size())
                .truncated(truncated)
                .build();
    }

    private static List<Map<String, Object>> applyFilters(List<Map<String, Object>> rows,
                                                          List<FilterCondition> filters) {
        if (filters == null || filters.isEmpty()) {
            return new ArrayList<Map<String, Object>>(rows);
        }
        List<Map<String, Object>> matched = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> row : rows) {
            if (matchesAll(row, filters)) {
                matched.add(row);
            }
        }
        return matched;
    }

    private static boolean matchesAll(Map<String, Object> row, List<FilterCondition> filters) {
        for (FilterCondition filter : filters) {
            if (filter == null || isBlank(filter.getColumn())) {
                continue;
            }
            if (!matchesCondition(row.get(filter.getColumn().trim()), filter)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesCondition(Object actual, FilterCondition filter) {
        String op = isBlank(filter.getOp()) ? "eq" : filter.getOp().trim().toLowerCase(Locale.ROOT);
        Object expected = filter.getValue();

        if ("eq".equals(op) || "=".equals(op) || "==".equals(op)) {
            return valuesEqual(actual, expected);
        }
        if ("ne".equals(op) || "!=".equals(op) || "<>".equals(op)) {
            return !valuesEqual(actual, expected);
        }
        if ("contains".equals(op)) {
            if (actual == null || expected == null) {
                return false;
            }
            return String.valueOf(actual).toLowerCase(Locale.ROOT)
                    .contains(String.valueOf(expected).toLowerCase(Locale.ROOT));
        }
        if ("gt".equals(op) || ">".equals(op)
                || "gte".equals(op) || ">=".equals(op)
                || "lt".equals(op) || "<".equals(op)
                || "lte".equals(op) || "<=".equals(op)) {
            if (actual == null || expected == null) {
                return false;
            }
            BigDecimal actualNum = toBigDecimalOrNull(actual);
            BigDecimal expectedNum = toBigDecimalOrNull(expected);
            if ((actualNum == null) != (expectedNum == null)) {
                return false;
            }
            int cmp = actualNum != null
                    ? actualNum.compareTo(expectedNum)
                    : String.valueOf(actual).compareTo(String.valueOf(expected));
            if ("gt".equals(op) || ">".equals(op)) {
                return cmp > 0;
            }
            if ("gte".equals(op) || ">=".equals(op)) {
                return cmp >= 0;
            }
            if ("lt".equals(op) || "<".equals(op)) {
                return cmp < 0;
            }
            return cmp <= 0;
        }
        throw new IllegalArgumentException("Unsupported tabular filter operator: " + filter.getOp());
    }

    private static List<String> buildAggregateColumns(List<String> groupCols, List<AggregationSpec> aggSpecs) {
        List<String> cols = new ArrayList<String>(groupCols);
        for (AggregationSpec spec : aggSpecs) {
            if (spec != null) {
                cols.add(resolveAlias(spec));
            }
        }
        return cols;
    }

    private static List<Map<String, Object>> executeGroupingAndAggregation(List<Map<String, Object>> rows,
                                                                           List<String> groupCols,
                                                                           List<AggregationSpec> aggSpecs) {
        Map<List<String>, List<Map<String, Object>>> groups = new LinkedHashMap<List<String>, List<Map<String, Object>>>();
        Map<List<String>, Map<String, Object>> groupKeys = new LinkedHashMap<List<String>, Map<String, Object>>();

        if (groupCols.isEmpty()) {
            List<String> singleKey = Collections.emptyList();
            groups.put(singleKey, rows);
            groupKeys.put(singleKey, Collections.<String, Object>emptyMap());
        } else {
            for (Map<String, Object> row : rows) {
                List<String> keyTuple = new ArrayList<String>(groupCols.size());
                Map<String, Object> keyValues = new LinkedHashMap<String, Object>();
                for (String col : groupCols) {
                    Object v = row.get(col);
                    keyTuple.add(v == null ? "<NULL>" : String.valueOf(v));
                    keyValues.put(col, v);
                }
                List<Map<String, Object>> bucket = groups.get(keyTuple);
                if (bucket == null) {
                    bucket = new ArrayList<Map<String, Object>>();
                    groups.put(keyTuple, bucket);
                    groupKeys.put(keyTuple, keyValues);
                }
                bucket.add(row);
            }
        }

        List<Map<String, Object>> resultRows = new ArrayList<Map<String, Object>>(groups.size());
        for (Map.Entry<List<String>, List<Map<String, Object>>> entry : groups.entrySet()) {
            Map<String, Object> outRow = new LinkedHashMap<String, Object>();
            Map<String, Object> keys = groupKeys.get(entry.getKey());
            if (keys != null) {
                outRow.putAll(keys);
            }
            List<Map<String, Object>> bucket = entry.getValue();
            for (AggregationSpec spec : aggSpecs) {
                if (spec == null) {
                    continue;
                }
                outRow.put(resolveAlias(spec), computeAggregation(bucket, spec));
            }
            resultRows.add(outRow);
        }
        return resultRows;
    }

    private static Object computeAggregation(List<Map<String, Object>> bucket, AggregationSpec spec) {
        String op = isBlank(spec.getOp()) ? "count" : spec.getOp().trim().toLowerCase(Locale.ROOT);
        String col = isBlank(spec.getColumn()) ? "*" : spec.getColumn().trim();

        if ("count".equals(op)) {
            if ("*".equals(col)) {
                return Long.valueOf(bucket.size());
            }
            long count = 0L;
            for (Map<String, Object> row : bucket) {
                Object val = row.get(col);
                if (val != null && !String.valueOf(val).trim().isEmpty()) {
                    count++;
                }
            }
            return Long.valueOf(count);
        }

        if ("sum".equals(op) || "avg".equals(op)) {
            BigDecimal sum = BigDecimal.ZERO;
            int numericCount = 0;
            for (Map<String, Object> row : bucket) {
                BigDecimal num = toBigDecimalOrNull(row.get(col));
                if (num != null) {
                    sum = sum.add(num);
                    numericCount++;
                }
            }
            if (numericCount == 0) {
                return null;
            }
            if ("sum".equals(op)) {
                return normalizeDecimalResult(sum);
            }
            BigDecimal avg = sum.divide(BigDecimal.valueOf(numericCount), new MathContext(12, RoundingMode.HALF_UP));
            return normalizeDecimalResult(avg);
        }

        if ("min".equals(op) || "max".equals(op)) {
            Object best = null;
            for (Map<String, Object> row : bucket) {
                Object val = row.get(col);
                if (val == null || (val instanceof String && ((String) val).trim().isEmpty())) {
                    continue;
                }
                if (best == null) {
                    best = val;
                } else {
                    int cmp = compareNonNull(val, best);
                    if (("min".equals(op) && cmp < 0) || ("max".equals(op) && cmp > 0)) {
                        best = val;
                    }
                }
            }
            return best;
        }

        throw new IllegalArgumentException("Unsupported tabular aggregation operator: " + spec.getOp());
    }

    private static Number normalizeDecimalResult(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        if (stripped.scale() <= 0) {
            try {
                return Long.valueOf(stripped.longValueExact());
            } catch (ArithmeticException ignored) {
                return Double.valueOf(value.doubleValue());
            }
        }
        return Double.valueOf(stripped.doubleValue());
    }

    private static String resolveAlias(AggregationSpec spec) {
        if (!isBlank(spec.getAlias())) {
            return spec.getAlias().trim();
        }
        String op = isBlank(spec.getOp()) ? "count" : spec.getOp().trim().toLowerCase(Locale.ROOT);
        String col = isBlank(spec.getColumn()) || "*".equals(spec.getColumn().trim()) ? null : spec.getColumn().trim();
        return col == null ? op : (op + "_" + col);
    }

    private static List<Map<String, Object>> projectRows(List<Map<String, Object>> rows, List<String> columns) {
        List<Map<String, Object>> projected = new ArrayList<Map<String, Object>>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> copy = new LinkedHashMap<String, Object>();
            for (String col : columns) {
                copy.put(col, row.get(col));
            }
            projected.add(copy);
        }
        return projected;
    }

    private static boolean valuesEqual(Object left, Object right) {
        if (left == right) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        BigDecimal leftNum = toBigDecimalOrNull(left);
        BigDecimal rightNum = toBigDecimalOrNull(right);
        if (leftNum != null && rightNum != null) {
            return leftNum.compareTo(rightNum) == 0;
        }
        return String.valueOf(left).equals(String.valueOf(right));
    }

    private static int compareNonNull(Object left, Object right) {
        BigDecimal leftNum = toBigDecimalOrNull(left);
        BigDecimal rightNum = toBigDecimalOrNull(right);
        if (leftNum != null && rightNum != null) {
            return leftNum.compareTo(rightNum);
        }
        if (leftNum != null) {
            return -1;
        }
        if (rightNum != null) {
            return 1;
        }
        return String.valueOf(left).compareTo(String.valueOf(right));
    }

    private static BigDecimal toBigDecimalOrNull(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal) {
            return (BigDecimal) value;
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return BigDecimal.valueOf(((Number) value).longValue());
        }
        if (value instanceof Number) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return null;
            }
            return BigDecimal.valueOf(d);
        }
        if (value instanceof String) {
            String trimmed = ((String) value).trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            if (NUMERIC_WITH_COMMAS.matcher(trimmed).matches()) {
                trimmed = trimmed.replace(",", "");
            }
            if (!PLAIN_INTEGER.matcher(trimmed).matches() && !PLAIN_DECIMAL.matcher(trimmed).matches()) {
                return null;
            }
            try {
                return new BigDecimal(trimmed);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Object parseCellValue(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if ("true".equalsIgnoreCase(trimmed)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return Boolean.FALSE;
        }
        String candidate = NUMERIC_WITH_COMMAS.matcher(trimmed).matches() ? trimmed.replace(",", "") : trimmed;
        if (PLAIN_INTEGER.matcher(candidate).matches()) {
            try {
                return Long.valueOf(Long.parseLong(candidate));
            } catch (NumberFormatException ignored) {
                return trimmed;
            }
        }
        if (PLAIN_DECIMAL.matcher(candidate).matches()) {
            try {
                return Double.valueOf(Double.parseDouble(candidate));
            } catch (NumberFormatException ignored) {
                return trimmed;
            }
        }
        return trimmed;
    }

    private static Map<String, String> inferColumnTypes(List<String> columns, List<Map<String, Object>> rows) {
        Map<String, String> types = new LinkedHashMap<String, String>();
        for (String col : columns) {
            boolean seenValue = false;
            boolean allNumeric = true;
            boolean allBoolean = true;
            for (Map<String, Object> row : rows) {
                Object val = row.get(col);
                if (val == null || (val instanceof String && ((String) val).trim().isEmpty())) {
                    continue;
                }
                seenValue = true;
                if (toBigDecimalOrNull(val) == null) {
                    allNumeric = false;
                }
                if (!(val instanceof Boolean)) {
                    allBoolean = false;
                }
            }
            if (!seenValue) {
                types.put(col, "string");
            } else if (allNumeric) {
                types.put(col, "number");
            } else if (allBoolean) {
                types.put(col, "boolean");
            } else {
                types.put(col, "string");
            }
        }
        return types;
    }

    /** RFC-4180 style delimited parser handling quoted fields, escaped quotes, and embedded newlines. */
    private static List<List<String>> parseDelimited(String content, char delimiter) {
        List<List<String>> rows = new ArrayList<List<String>>();
        List<String> currentRow = new ArrayList<String>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        int len = content.length();

        for (int i = 0; i < len; i++) {
            char ch = content.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && content.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(ch);
                }
            } else {
                if (ch == '"' && field.length() == 0) {
                    inQuotes = true;
                } else if (ch == delimiter) {
                    currentRow.add(field.toString());
                    field.setLength(0);
                } else if (ch == '\r' || ch == '\n') {
                    if (ch == '\r' && i + 1 < len && content.charAt(i + 1) == '\n') {
                        i++;
                    }
                    currentRow.add(field.toString());
                    field.setLength(0);
                    rows.add(currentRow);
                    currentRow = new ArrayList<String>();
                } else {
                    field.append(ch);
                }
            }
        }
        if (field.length() > 0 || !currentRow.isEmpty()) {
            currentRow.add(field.toString());
            rows.add(currentRow);
        }
        return rows;
    }

    private static List<String> splitMarkdownRow(String line) {
        String s = line.trim();
        if (s.startsWith("|")) {
            s = s.substring(1);
        }
        if (s.endsWith("|") && !s.endsWith("\\|")) {
            s = s.substring(0, s.length() - 1);
        }
        List<String> cells = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < s.length() && s.charAt(i + 1) == '|') {
                current.append('|');
                i++;
            } else if (ch == '|') {
                cells.add(current.toString().trim());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        cells.add(current.toString().trim());
        return cells;
    }

    private static boolean isMarkdownSeparatorRow(List<String> cells) {
        if (cells == null || cells.isEmpty()) {
            return false;
        }
        for (String cell : cells) {
            String trimmed = cell == null ? "" : cell.trim();
            if (!MD_SEPARATOR_CELL.matcher(trimmed).matches()) {
                return false;
            }
        }
        return true;
    }

    private static List<String> normalizeHeaders(List<String> rawHeaders) {
        List<String> headers = new ArrayList<String>(rawHeaders.size());
        Set<String> used = new LinkedHashSet<String>();
        for (int i = 0; i < rawHeaders.size(); i++) {
            String h = rawHeaders.get(i);
            String cleaned = isBlank(h) ? ("col_" + (i + 1)) : h.trim();
            if (cleaned.startsWith("\uFEFF")) {
                cleaned = cleaned.substring(1).trim();
            }
            String unique = cleaned;
            int suffix = 2;
            while (!used.add(unique)) {
                unique = cleaned + "_" + suffix;
                suffix++;
            }
            headers.add(unique);
        }
        return headers;
    }

    private static boolean isAllBlank(List<String> cells) {
        if (cells == null || cells.isEmpty()) {
            return true;
        }
        for (String cell : cells) {
            if (!isBlank(cell)) {
                return false;
            }
        }
        return true;
    }

    private static List<String> cleanStringList(List<String> input) {
        if (input == null || input.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>(input.size());
        for (String item : input) {
            if (!isBlank(item)) {
                out.add(item.trim());
            }
        }
        return out;
    }

    private static String requireTableName(String tableName) {
        if (isBlank(tableName)) {
            throw new IllegalArgumentException("tableName is required");
        }
        return tableName.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class TableEntry {
        final TableSchema schema;
        final List<Map<String, Object>> rows;

        TableEntry(TableSchema schema, List<Map<String, Object>> rows) {
            this.schema = schema;
            this.rows = rows;
        }
    }
}
