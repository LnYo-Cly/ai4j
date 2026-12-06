package io.github.lnyocly.ai4j.vector.store;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Lightweight, backend-agnostic filter expression AST for enterprise metadata filtering:
 * multi-role ACLs ({@code in} / {@code containsAny}), document validity windows ({@code range}),
 * boolean logic ({@code and} / {@code or} / {@code not}), and legacy exact equality maps.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class FilterExpression {

    public enum Operator {
        EQ,
        NE,
        IN,
        CONTAINS_ANY,
        GT,
        GTE,
        LT,
        LTE,
        AND,
        OR,
        NOT
    }

    private final Operator operator;
    private final String field;
    private final Object value;
    private final List<Object> values;
    private final List<FilterExpression> children;

    private FilterExpression(Operator operator,
                             String field,
                             Object value,
                             List<Object> values,
                             List<FilterExpression> children) {
        this.operator = operator;
        this.field = field;
        this.value = value;
        this.values = values == null ? Collections.<Object>emptyList() : Collections.unmodifiableList(new ArrayList<Object>(values));
        this.children = children == null ? Collections.<FilterExpression>emptyList() : Collections.unmodifiableList(new ArrayList<FilterExpression>(children));
    }

    @JsonCreator
    public static FilterExpression of(@JsonProperty("operator") Operator operator,
                                      @JsonProperty("field") String field,
                                      @JsonProperty("value") Object value,
                                      @JsonProperty("values") List<Object> values,
                                      @JsonProperty("children") List<FilterExpression> children) {
        if (operator == null) {
            throw new IllegalArgumentException("filter operator is required");
        }
        if (operator == Operator.AND || operator == Operator.OR || operator == Operator.NOT) {
            List<FilterExpression> nonNullChildren = filterNonNull(children);
            if (operator == Operator.NOT && nonNullChildren.size() != 1) {
                throw new IllegalArgumentException("NOT filter requires exactly one child expression");
            }
            return new FilterExpression(operator, null, null, null, nonNullChildren);
        }
        String safeField = requireField(field);
        if (operator == Operator.IN || operator == Operator.CONTAINS_ANY) {
            return new FilterExpression(operator, safeField, null, values, null);
        }
        return new FilterExpression(operator, safeField, value, null, null);
    }

    public static FilterExpression eq(String field, Object value) {
        return new FilterExpression(Operator.EQ, requireField(field), value, null, null);
    }

    public static FilterExpression ne(String field, Object value) {
        return new FilterExpression(Operator.NE, requireField(field), value, null, null);
    }

    public static FilterExpression in(String field, Collection<?> values) {
        List<Object> copied = new ArrayList<Object>();
        if (values != null) {
            copied.addAll(values);
        }
        return new FilterExpression(Operator.IN, requireField(field), null, copied, null);
    }

    public static FilterExpression in(String field, Object... values) {
        return in(field, values == null ? Collections.emptyList() : Arrays.asList(values));
    }

    /**
     * Matches when a collection-valued (or scalar) metadata field shares at least one value
     * with {@code values}. Primary primitive for multi-role ACL checks such as
     * {@code containsAny("allowedRoles", userRoles)}.
     */
    public static FilterExpression containsAny(String field, Collection<?> values) {
        List<Object> copied = new ArrayList<Object>();
        if (values != null) {
            copied.addAll(values);
        }
        return new FilterExpression(Operator.CONTAINS_ANY, requireField(field), null, copied, null);
    }

    public static FilterExpression containsAny(String field, Object... values) {
        return containsAny(field, values == null ? Collections.emptyList() : Arrays.asList(values));
    }

    public static FilterExpression gt(String field, Object value) {
        return new FilterExpression(Operator.GT, requireField(field), value, null, null);
    }

    public static FilterExpression gte(String field, Object value) {
        return new FilterExpression(Operator.GTE, requireField(field), value, null, null);
    }

    public static FilterExpression lt(String field, Object value) {
        return new FilterExpression(Operator.LT, requireField(field), value, null, null);
    }

    public static FilterExpression lte(String field, Object value) {
        return new FilterExpression(Operator.LTE, requireField(field), value, null, null);
    }

    public static FilterExpression range(String field, Object minInclusive, Object maxInclusive) {
        requireField(field);
        List<FilterExpression> bounds = new ArrayList<FilterExpression>(2);
        if (minInclusive != null) {
            bounds.add(gte(field, minInclusive));
        }
        if (maxInclusive != null) {
            bounds.add(lte(field, maxInclusive));
        }
        if (bounds.isEmpty()) {
            throw new IllegalArgumentException("At least one bound must be non-null for range filter");
        }
        return bounds.size() == 1 ? bounds.get(0) : and(bounds);
    }

    public static FilterExpression and(FilterExpression... expressions) {
        return and(expressions == null ? Collections.<FilterExpression>emptyList() : Arrays.asList(expressions));
    }

    public static FilterExpression and(List<FilterExpression> expressions) {
        List<FilterExpression> nonNull = filterNonNull(expressions);
        if (nonNull.isEmpty()) {
            return null;
        }
        if (nonNull.size() == 1) {
            return nonNull.get(0);
        }
        return new FilterExpression(Operator.AND, null, null, null, nonNull);
    }

    public static FilterExpression or(FilterExpression... expressions) {
        return or(expressions == null ? Collections.<FilterExpression>emptyList() : Arrays.asList(expressions));
    }

    public static FilterExpression or(List<FilterExpression> expressions) {
        List<FilterExpression> nonNull = filterNonNull(expressions);
        if (nonNull.isEmpty()) {
            return null;
        }
        if (nonNull.size() == 1) {
            return nonNull.get(0);
        }
        return new FilterExpression(Operator.OR, null, null, null, nonNull);
    }

    public static FilterExpression not(FilterExpression expression) {
        if (expression == null) {
            throw new IllegalArgumentException("expression is required for NOT");
        }
        return new FilterExpression(Operator.NOT, null, null, null, Collections.singletonList(expression));
    }

    public static FilterExpression fromMap(Map<String, Object> exactFilters) {
        if (exactFilters == null || exactFilters.isEmpty()) {
            return null;
        }
        List<FilterExpression> clauses = new ArrayList<FilterExpression>(exactFilters.size());
        for (Map.Entry<String, Object> entry : exactFilters.entrySet()) {
            if (entry.getKey() == null || entry.getKey().trim().isEmpty() || entry.getValue() == null) {
                continue;
            }
            Object val = entry.getValue();
            if (val instanceof Collection) {
                clauses.add(containsAny(entry.getKey().trim(), (Collection<?>) val));
            } else if (val instanceof Object[]) {
                clauses.add(containsAny(entry.getKey().trim(), (Object[]) val));
            } else {
                clauses.add(eq(entry.getKey().trim(), val));
            }
        }
        return and(clauses);
    }

    public static FilterExpression combine(FilterExpression expression, Map<String, Object> exactFilters) {
        FilterExpression fromMap = fromMap(exactFilters);
        if (expression == null) {
            return fromMap;
        }
        if (fromMap == null) {
            return expression;
        }
        return and(expression, fromMap);
    }

    public Operator getOperator() {
        return operator;
    }

    public String getField() {
        return field;
    }

    public Object getValue() {
        return value;
    }

    public List<Object> getValues() {
        return values;
    }

    public List<FilterExpression> getChildren() {
        return children;
    }

    private static String requireField(String field) {
        if (field == null || field.trim().isEmpty()) {
            throw new IllegalArgumentException("filter field is required");
        }
        return field.trim();
    }

    private static List<FilterExpression> filterNonNull(List<FilterExpression> expressions) {
        if (expressions == null || expressions.isEmpty()) {
            return Collections.emptyList();
        }
        List<FilterExpression> list = new ArrayList<FilterExpression>(expressions.size());
        for (FilterExpression expr : expressions) {
            if (expr != null) {
                list.add(expr);
            }
        }
        return list;
    }
}
