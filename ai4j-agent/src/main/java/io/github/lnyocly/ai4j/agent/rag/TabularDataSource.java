package io.github.lnyocly.ai4j.agent.rag;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Clean SPI for structured tabular datasets (CSV/TSV/Excel/Markdown tables) exposed to
 * {@link TabularQueryTool} so Agents execute exact filtering, sorting, grouping, and
 * aggregations rather than hallucinating arithmetic over raw text chunks.
 */
public interface TabularDataSource {

    /** Returns deterministically ordered names of all registered tables. */
    List<String> listTables();

    /** Returns schema metadata for {@code tableName}, or {@code null} if not found. */
    TableSchema getSchema(String tableName);

    /** Executes an exact structured query against a registered table. */
    TabularQueryResult query(TabularQuery query);

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    class TableSchema {
        private String tableName;
        private String description;
        @Builder.Default
        private List<String> columns = Collections.emptyList();
        @Builder.Default
        private Map<String, String> columnTypes = Collections.emptyMap();
        private int rowCount;
        private Map<String, Object> metadata;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    class FilterCondition {
        private String column;
        /** Supported ops: eq, ne, gt, gte, lt, lte, contains. */
        private String op;
        private Object value;

        public static FilterCondition eq(String column, Object value) {
            return new FilterCondition(column, "eq", value);
        }

        public static FilterCondition ne(String column, Object value) {
            return new FilterCondition(column, "ne", value);
        }

        public static FilterCondition gt(String column, Object value) {
            return new FilterCondition(column, "gt", value);
        }

        public static FilterCondition gte(String column, Object value) {
            return new FilterCondition(column, "gte", value);
        }

        public static FilterCondition lt(String column, Object value) {
            return new FilterCondition(column, "lt", value);
        }

        public static FilterCondition lte(String column, Object value) {
            return new FilterCondition(column, "lte", value);
        }

        public static FilterCondition contains(String column, Object value) {
            return new FilterCondition(column, "contains", value);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    class AggregationSpec {
        /** Supported ops: count, sum, avg, min, max. */
        private String op;
        /** Target column (optional or "*" for count). */
        private String column;
        /** Optional output alias. */
        private String alias;

        public static AggregationSpec count() {
            return new AggregationSpec("count", "*", "count");
        }

        public static AggregationSpec count(String alias) {
            return new AggregationSpec("count", "*", alias);
        }

        public static AggregationSpec sum(String column, String alias) {
            return new AggregationSpec("sum", column, alias);
        }

        public static AggregationSpec avg(String column, String alias) {
            return new AggregationSpec("avg", column, alias);
        }

        public static AggregationSpec min(String column, String alias) {
            return new AggregationSpec("min", column, alias);
        }

        public static AggregationSpec max(String column, String alias) {
            return new AggregationSpec("max", column, alias);
        }
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    class TabularQuery {
        private String table;
        private List<String> select;
        private List<FilterCondition> filters;
        private List<String> groupBy;
        private List<AggregationSpec> aggregations;
        private String sortBy;
        private boolean descending;
        private Integer limit;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    class TabularQueryResult {
        private String table;
        @Builder.Default
        private List<String> columns = Collections.emptyList();
        @Builder.Default
        private List<Map<String, Object>> rows = Collections.emptyList();
        private int matchedRowCount;
        private int totalRowCount;
        private boolean truncated;
    }
}
