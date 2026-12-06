package io.github.lnyocly.ai4j.agent.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.agent.util.AgentJson;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Fixed-schema Agent tool ({@code tabular_query}) exposing exact structured queries
 * (filtering, grouping, aggregations {@code count/sum/avg/min/max}, sorting, and limits)
 * over registered CSV/TSV/Excel/Markdown tables so Agents never hallucinate arithmetic.
 */
public class TabularQueryTool {

    public static final String DEFAULT_TOOL_NAME = "tabular_query";
    public static final String DEFAULT_DESCRIPTION =
            "Inspect schemas and execute exact structured queries (filters, group_by, aggregations count/sum/avg/min/max, "
                    + "sort_by, limit) on registered CSV/TSV/Excel/Markdown tables. Always use this tool for table math.";
    public static final int DEFAULT_MAX_ROWS = 50;

    private final TabularDataSource dataSource;
    private final int defaultLimit;
    private final int maxLimit;
    private final String name;
    private final String description;
    private final FilterExpression filterExpression;
    private final Supplier<FilterExpression> filterExpressionSupplier;

    public TabularQueryTool(TabularDataSource dataSource) {
        this(dataSource, DEFAULT_MAX_ROWS, 200, DEFAULT_TOOL_NAME, DEFAULT_DESCRIPTION, null, null);
    }

    public TabularQueryTool(TabularDataSource dataSource,
                            int defaultLimit,
                            int maxLimit,
                            String name,
                            String description) {
        this(dataSource, defaultLimit, maxLimit, name, description, null, null);
    }

    public TabularQueryTool(TabularDataSource dataSource,
                            int defaultLimit,
                            int maxLimit,
                            String name,
                            String description,
                            FilterExpression filterExpression,
                            Supplier<FilterExpression> filterExpressionSupplier) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        this.dataSource = dataSource;
        this.defaultLimit = defaultLimit <= 0 ? DEFAULT_MAX_ROWS : defaultLimit;
        this.maxLimit = maxLimit <= 0 ? Math.max(this.defaultLimit, 200) : Math.max(this.defaultLimit, maxLimit);
        this.name = isBlank(name) ? DEFAULT_TOOL_NAME : name.trim();
        this.description = isBlank(description) ? DEFAULT_DESCRIPTION : description;
        this.filterExpression = filterExpression;
        this.filterExpressionSupplier = filterExpressionSupplier;
    }

    /**
     * Returns a copy of this tool whose effective table ACL filter is AND-combined with the
     * supplied static filter expression and/or dynamic filter supplier.
     */
    public TabularQueryTool withAdditionalFilter(FilterExpression extraStaticFilter,
                                                 final Supplier<FilterExpression> extraDynamicSupplier) {
        if (extraStaticFilter == null && extraDynamicSupplier == null) {
            return this;
        }
        FilterExpression mergedStatic = FilterExpression.and(this.filterExpression, extraStaticFilter);
        final Supplier<FilterExpression> baseSupplier = this.filterExpressionSupplier;
        Supplier<FilterExpression> mergedSupplier;
        if (baseSupplier == null) {
            mergedSupplier = extraDynamicSupplier;
        } else if (extraDynamicSupplier == null) {
            mergedSupplier = baseSupplier;
        } else {
            mergedSupplier = new Supplier<FilterExpression>() {
                @Override
                public FilterExpression get() {
                    return FilterExpression.and(baseSupplier.get(), extraDynamicSupplier.get());
                }
            };
        }
        return new TabularQueryTool(
                dataSource, defaultLimit, maxLimit, name, description, mergedStatic, mergedSupplier);
    }

    public String getName() {
        return name;
    }

    public TabularDataSource getDataSource() {
        return dataSource;
    }

    /**
     * Fixed-schema tool definition with deterministically ordered properties for KV-cache stability.
     */
    public Tool tool() {
        Tool.Function fn = new Tool.Function();
        fn.setName(name);
        fn.setDescription(description);

        Tool.Function.Parameter param = new Tool.Function.Parameter();
        param.setType("object");
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();

        Tool.Function.Property actionProp = new Tool.Function.Property();
        actionProp.setType("string");
        actionProp.setEnumValues(Arrays.asList("list_tables", "get_schema", "query"));
        actionProp.setDescription("Operation to perform: 'list_tables', 'get_schema', or 'query' (default when table is specified).");
        props.put("action", actionProp);

        Tool.Function.Property aggProp = new Tool.Function.Property();
        aggProp.setType("array");
        Tool.Function.Property aggItem = new Tool.Function.Property();
        aggItem.setType("object");
        aggProp.setItems(aggItem);
        aggProp.setDescription("Optional aggregations: [{\"op\":\"count|sum|avg|min|max\",\"column\":\"col_name\",\"alias\":\"out_name\"}].");
        props.put("aggregations", aggProp);

        Tool.Function.Property descProp = new Tool.Function.Property();
        descProp.setType("boolean");
        descProp.setDescription("Sort descending when sort_by is provided (default false).");
        props.put("descending", descProp);

        Tool.Function.Property filtersProp = new Tool.Function.Property();
        filtersProp.setType("array");
        Tool.Function.Property filterItem = new Tool.Function.Property();
        filterItem.setType("object");
        filtersProp.setItems(filterItem);
        filtersProp.setDescription("Optional filter predicates: [{\"column\":\"col\",\"op\":\"eq|ne|gt|gte|lt|lte|contains\",\"value\":...}].");
        props.put("filters", filtersProp);

        Tool.Function.Property groupByProp = new Tool.Function.Property();
        groupByProp.setType("array");
        Tool.Function.Property strItem1 = new Tool.Function.Property();
        strItem1.setType("string");
        groupByProp.setItems(strItem1);
        groupByProp.setDescription("Optional column names to group by.");
        props.put("group_by", groupByProp);

        Tool.Function.Property limitProp = new Tool.Function.Property();
        limitProp.setType("integer");
        limitProp.setDescription("Maximum number of result rows to return (default " + defaultLimit + ", max " + maxLimit + ").");
        props.put("limit", limitProp);

        Tool.Function.Property selectProp = new Tool.Function.Property();
        selectProp.setType("array");
        Tool.Function.Property strItem2 = new Tool.Function.Property();
        strItem2.setType("string");
        selectProp.setItems(strItem2);
        selectProp.setDescription("Optional list of columns to project when not aggregating.");
        props.put("select", selectProp);

        Tool.Function.Property sortByProp = new Tool.Function.Property();
        sortByProp.setType("string");
        sortByProp.setDescription("Optional column or aggregation alias to sort rows by.");
        props.put("sort_by", sortByProp);

        Tool.Function.Property tableProp = new Tool.Function.Property();
        tableProp.setType("string");
        tableProp.setDescription("Target table name for 'get_schema' or 'query'.");
        props.put("table", tableProp);

        param.setProperties(props);
        param.setRequired(Collections.<String>emptyList());
        fn.setParameters(param);
        return new Tool("function", fn);
    }

    public TraceableToolExecutor executor() {
        return new TabularQueryToolExecutor();
    }

    private class TabularQueryToolExecutor implements TraceableToolExecutor {
        private final ThreadLocal<Object> lastTrace = new ThreadLocal<Object>();

        @Override
        public String execute(AgentToolCall call) {
            String arguments = call == null ? null : call.getArguments();
            ObjectNode args = isBlank(arguments) ? AgentJson.createObjectNode() : AgentJson.parseObjectStrictOrNull(arguments);
            if (args == null) {
                args = AgentJson.createObjectNode();
            }

            String table = AgentJson.text(args, "table");
            String action = AgentJson.text(args, "action");
            if (isBlank(action)) {
                action = isBlank(table) ? "list_tables" : "query";
            } else {
                action = action.trim().toLowerCase(Locale.ROOT);
            }

            FilterExpression effectiveFilter = resolveEffectiveFilter();

            if ("list_tables".equals(action)) {
                List<String> rawNames = dataSource.listTables();
                List<String> names = new ArrayList<String>();
                for (String nameItem : rawNames) {
                    TabularDataSource.TableSchema schema = dataSource.getSchema(nameItem);
                    if (isTableAuthorized(schema, nameItem, effectiveFilter)) {
                        names.add(nameItem);
                    }
                }
                lastTrace.set(Collections.singletonMap("tables", names));
                if (names.isEmpty()) {
                    return "No tables are registered.";
                }
                StringBuilder sb = new StringBuilder("Registered tables (").append(names.size()).append("):\n");
                for (String nameItem : names) {
                    TabularDataSource.TableSchema schema = dataSource.getSchema(nameItem);
                    sb.append("- ").append(nameItem);
                    if (schema != null) {
                        sb.append(" (rows=").append(schema.getRowCount())
                                .append(", columns=").append(schema.getColumns()).append(")");
                    }
                    sb.append('\n');
                }
                return sb.toString().trim();
            }

            if ("get_schema".equals(action)) {
                if (isBlank(table)) {
                    lastTrace.remove();
                    return "TOOL_ERROR: table is required for get_schema";
                }
                String trimmedTable = table.trim();
                TabularDataSource.TableSchema schema = dataSource.getSchema(trimmedTable);
                if (schema == null) {
                    lastTrace.remove();
                    return "TOOL_ERROR: Table not found: " + trimmedTable;
                }
                if (!isTableAuthorized(schema, trimmedTable, effectiveFilter)) {
                    lastTrace.remove();
                    return "TOOL_ERROR: Access denied for table: " + trimmedTable;
                }
                lastTrace.set(schema);
                return formatSchema(schema);
            }

            if ("query".equals(action)) {
                if (isBlank(table)) {
                    lastTrace.remove();
                    return "TOOL_ERROR: table is required for query";
                }
                String trimmedTable = table.trim();
                if (effectiveFilter != null) {
                    TabularDataSource.TableSchema schema = dataSource.getSchema(trimmedTable);
                    if (schema == null) {
                        lastTrace.remove();
                        return "TOOL_ERROR: Table not found: " + trimmedTable;
                    }
                    if (!isTableAuthorized(schema, trimmedTable, effectiveFilter)) {
                        lastTrace.remove();
                        return "TOOL_ERROR: Access denied for table: " + trimmedTable;
                    }
                }
                try {
                    TabularDataSource.TabularQuery query = parseQuery(args, trimmedTable);
                    TabularDataSource.TabularQueryResult result = dataSource.query(query);
                    lastTrace.set(result);
                    return formatResult(result);
                } catch (IllegalArgumentException e) {
                    lastTrace.remove();
                    return "TOOL_ERROR: " + e.getMessage();
                }
            }

            lastTrace.remove();
            return "TOOL_ERROR: Unsupported action: " + action;
        }

        @Override
        public Object lastTrace() {
            return lastTrace.get();
        }
    }

    private TabularDataSource.TabularQuery parseQuery(ObjectNode args, String table) {
        Integer reqLimit = AgentJson.integer(args, "limit");
        int effectiveLimit = reqLimit == null || reqLimit.intValue() <= 0
                ? defaultLimit
                : Math.min(reqLimit.intValue(), maxLimit);

        Boolean descending = AgentJson.booleanObject(args, "descending");

        return TabularDataSource.TabularQuery.builder()
                .table(table)
                .select(parseStringArray(AgentJson.arrayField(args, "select")))
                .filters(parseFilters(AgentJson.arrayField(args, "filters")))
                .groupBy(parseStringArray(AgentJson.arrayField(args, "group_by")))
                .aggregations(parseAggregations(AgentJson.arrayField(args, "aggregations")))
                .sortBy(AgentJson.text(args, "sort_by"))
                .descending(Boolean.TRUE.equals(descending))
                .limit(Integer.valueOf(effectiveLimit))
                .build();
    }

    private static List<String> parseStringArray(ArrayNode array) {
        if (array == null || array.isEmpty()) {
            return null;
        }
        List<String> list = new ArrayList<String>(array.size());
        for (JsonNode item : array) {
            if (item != null && !item.isNull()) {
                String text = item.asText();
                if (!isBlank(text)) {
                    list.add(text.trim());
                }
            }
        }
        return list.isEmpty() ? null : list;
    }

    private static List<TabularDataSource.FilterCondition> parseFilters(ArrayNode array) {
        if (array == null || array.isEmpty()) {
            return null;
        }
        List<TabularDataSource.FilterCondition> list = new ArrayList<TabularDataSource.FilterCondition>(array.size());
        for (JsonNode item : array) {
            if (item == null || !item.isObject()) {
                continue;
            }
            ObjectNode obj = (ObjectNode) item;
            String col = AgentJson.text(obj, "column");
            String op = AgentJson.text(obj, "op");
            Object val = AgentJson.extractValue(obj.get("value"));
            if (!isBlank(col)) {
                list.add(TabularDataSource.FilterCondition.builder()
                        .column(col.trim())
                        .op(isBlank(op) ? "eq" : op.trim())
                        .value(val)
                        .build());
            }
        }
        return list.isEmpty() ? null : list;
    }

    private static List<TabularDataSource.AggregationSpec> parseAggregations(ArrayNode array) {
        if (array == null || array.isEmpty()) {
            return null;
        }
        List<TabularDataSource.AggregationSpec> list = new ArrayList<TabularDataSource.AggregationSpec>(array.size());
        for (JsonNode item : array) {
            if (item == null || !item.isObject()) {
                continue;
            }
            ObjectNode obj = (ObjectNode) item;
            String op = AgentJson.text(obj, "op");
            String col = AgentJson.text(obj, "column");
            String alias = AgentJson.text(obj, "alias");
            if (!isBlank(op)) {
                list.add(TabularDataSource.AggregationSpec.builder()
                        .op(op.trim())
                        .column(isBlank(col) ? "*" : col.trim())
                        .alias(isBlank(alias) ? null : alias.trim())
                        .build());
            }
        }
        return list.isEmpty() ? null : list;
    }

    private static String formatSchema(TabularDataSource.TableSchema schema) {
        StringBuilder sb = new StringBuilder();
        sb.append("Table: ").append(schema.getTableName())
                .append(" (rows=").append(schema.getRowCount()).append(")");
        if (!isBlank(schema.getDescription())) {
            sb.append("\nDescription: ").append(schema.getDescription());
        }
        sb.append("\nColumns:");
        for (String col : schema.getColumns()) {
            String type = schema.getColumnTypes() == null ? "string" : schema.getColumnTypes().get(col);
            sb.append("\n- ").append(col).append(" (").append(type == null ? "string" : type).append(")");
        }
        return sb.toString();
    }

    private static String formatResult(TabularDataSource.TabularQueryResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("Table: ").append(result.getTable())
                .append(" (matched=").append(result.getMatchedRowCount())
                .append("/").append(result.getTotalRowCount())
                .append(", returned=").append(result.getRows().size());
        if (result.isTruncated()) {
            sb.append(", truncated=true");
        }
        sb.append(")");
        List<String> cols = result.getColumns();
        if (cols == null || cols.isEmpty() || result.getRows().isEmpty()) {
            sb.append("\n(0 rows)");
            return sb.toString();
        }
        sb.append("\n|");
        for (String col : cols) {
            sb.append(' ').append(escapeCell(col)).append(" |");
        }
        sb.append("\n|");
        for (int i = 0; i < cols.size(); i++) {
            sb.append(" --- |");
        }
        for (Map<String, Object> row : result.getRows()) {
            sb.append("\n|");
            for (String col : cols) {
                Object val = row.get(col);
                sb.append(' ').append(escapeCell(val == null ? "" : String.valueOf(val))).append(" |");
            }
        }
        return sb.toString();
    }

    private static String escapeCell(String text) {
        return text.replace("|", "\\|").replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private FilterExpression resolveEffectiveFilter() {
        FilterExpression dynamicFilter = filterExpressionSupplier == null ? null : filterExpressionSupplier.get();
        return FilterExpression.and(filterExpression, dynamicFilter);
    }

    private static boolean isTableAuthorized(TabularDataSource.TableSchema schema,
                                             String tableName,
                                             FilterExpression effectiveFilter) {
        if (effectiveFilter == null) {
            return true;
        }
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (schema != null && schema.getMetadata() != null && !schema.getMetadata().isEmpty()) {
            metadata.putAll(schema.getMetadata());
        }
        if (!isBlank(tableName) && !metadata.containsKey("tableName")) {
            metadata.put("tableName", tableName.trim());
        }
        return FilterEvaluator.matches(metadata, effectiveFilter);
    }

    public static Builder builder(TabularDataSource dataSource) {
        return new Builder(dataSource);
    }

    public static final class Builder {
        private final TabularDataSource dataSource;
        private int defaultLimit = DEFAULT_MAX_ROWS;
        private int maxLimit = 200;
        private String name = DEFAULT_TOOL_NAME;
        private String description = DEFAULT_DESCRIPTION;
        private FilterExpression filterExpression;
        private Supplier<FilterExpression> filterExpressionSupplier;

        public Builder(TabularDataSource dataSource) {
            this.dataSource = dataSource;
        }

        public Builder defaultLimit(int defaultLimit) {
            this.defaultLimit = defaultLimit;
            return this;
        }

        public Builder maxLimit(int maxLimit) {
            this.maxLimit = maxLimit;
            return this;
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

        public TabularQueryTool build() {
            return new TabularQueryTool(
                    dataSource, defaultLimit, maxLimit, name, description, filterExpression, filterExpressionSupplier);
        }
    }
}
