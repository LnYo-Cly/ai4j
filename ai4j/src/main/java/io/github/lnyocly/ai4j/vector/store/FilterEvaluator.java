package io.github.lnyocly.ai4j.vector.store;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic, fail-closed evaluator for {@link FilterExpression} against record metadata.
 * Also extracts top-level exact equality predicates so vector stores that only support flat
 * {@code key == value} push-down can still filter natively and post-filter the remainder safely.
 */
public final class FilterEvaluator {

    private FilterEvaluator() {
    }

    public static boolean matches(Map<String, Object> metadata,
                                  FilterExpression expression,
                                  Map<String, Object> exactFilters) {
        FilterExpression combined = FilterExpression.combine(expression, exactFilters);
        return matches(metadata, combined);
    }

    public static boolean matches(Map<String, Object> metadata, FilterExpression expression) {
        if (expression == null) {
            return true;
        }
        FilterExpression.Operator op = expression.getOperator();
        if (op == FilterExpression.Operator.AND) {
            for (FilterExpression child : expression.getChildren()) {
                if (!matches(metadata, child)) {
                    return false;
                }
            }
            return true;
        }
        if (op == FilterExpression.Operator.OR) {
            List<FilterExpression> children = expression.getChildren();
            if (children.isEmpty()) {
                return false;
            }
            for (FilterExpression child : children) {
                if (matches(metadata, child)) {
                    return true;
                }
            }
            return false;
        }
        if (op == FilterExpression.Operator.NOT) {
            List<FilterExpression> children = expression.getChildren();
            return !children.isEmpty() && !matches(metadata, children.get(0));
        }

        Object actual = metadata == null ? null : metadata.get(expression.getField());
        if (op == FilterExpression.Operator.EQ) {
            return scalarOrMemberEquals(actual, expression.getValue());
        }
        if (op == FilterExpression.Operator.NE) {
            return actual != null && !scalarOrMemberEquals(actual, expression.getValue());
        }
        if (op == FilterExpression.Operator.IN) {
            if (actual == null) {
                return false;
            }
            for (Object candidate : expression.getValues()) {
                if (scalarOrMemberEquals(actual, candidate)) {
                    return true;
                }
            }
            return false;
        }
        if (op == FilterExpression.Operator.CONTAINS_ANY) {
            return containsAny(actual, expression.getValues());
        }
        if (op == FilterExpression.Operator.GT
                || op == FilterExpression.Operator.GTE
                || op == FilterExpression.Operator.LT
                || op == FilterExpression.Operator.LTE) {
            Integer cmp = compareValues(actual, expression.getValue());
            if (cmp == null) {
                return false;
            }
            if (op == FilterExpression.Operator.GT) {
                return cmp > 0;
            }
            if (op == FilterExpression.Operator.GTE) {
                return cmp >= 0;
            }
            if (op == FilterExpression.Operator.LT) {
                return cmp < 0;
            }
            return cmp <= 0;
        }
        return false;
    }

    /**
     * Extracts top-level conjunctive {@code EQ} predicates suitable for flat push-down filters.
     */
    public static Map<String, Object> extractPushdownEqualityFilters(FilterExpression expression) {
        if (expression == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        collectPushdownEq(expression, map);
        return map;
    }

    /**
     * Returns true if {@code expression} contains any operator beyond top-level conjunctive EQ
     * (meaning flat key-value vector stores must apply {@link #matches} as a fail-closed post-filter).
     */
    public static boolean requiresPostFilter(FilterExpression expression) {
        if (expression == null) {
            return false;
        }
        return requiresPostFilter(expression, null);
    }

    /**
     * Returns true if combining {@code expression} and {@code exactFilters} cannot be fully
     * represented by a single flat push-down equality map (because of non-EQ operators,
     * null-valued EQ predicates, collection/array filter values, or conflicting duplicate keys).
     */
    public static boolean requiresPostFilter(FilterExpression expression, Map<String, Object> exactFilters) {
        Map<String, Object> seen = new LinkedHashMap<String, Object>();
        if (expression != null) {
            if (hasNonEqOperator(expression)) {
                return true;
            }
            if (hasConflictingEq(expression, seen)) {
                return true;
            }
        }
        if (exactFilters != null && !exactFilters.isEmpty()) {
            for (Map.Entry<String, Object> entry : exactFilters.entrySet()) {
                if (entry == null || entry.getKey() == null || entry.getKey().trim().isEmpty()) {
                    continue;
                }
                Object incoming = entry.getValue();
                if (incoming == null) {
                    continue;
                }
                if (incoming instanceof Collection || incoming instanceof Object[]) {
                    return true;
                }
                String key = entry.getKey().trim();
                if (seen.containsKey(key)) {
                    Object existing = seen.get(key);
                    if (!valuesEqual(existing, incoming)) {
                        return true;
                    }
                } else {
                    seen.put(key, incoming);
                }
            }
        }
        return false;
    }

    /**
     * Merges top-level conjunctive equality predicates from {@code expression} with legacy
     * {@code exactFilters} for native vector-store push-down. Returns {@code null} when empty.
     */
    public static Map<String, Object> mergePushdownFilters(FilterExpression expression,
                                                           Map<String, Object> exactFilters) {
        Map<String, Object> pushdown = extractPushdownEqualityFilters(expression);
        boolean hasPushdown = !pushdown.isEmpty();
        boolean hasExact = exactFilters != null && !exactFilters.isEmpty();
        if (!hasPushdown && !hasExact) {
            return null;
        }
        Map<String, Object> merged = new LinkedHashMap<String, Object>();
        if (hasPushdown) {
            merged.putAll(pushdown);
        }
        if (hasExact) {
            for (Map.Entry<String, Object> entry : exactFilters.entrySet()) {
                if (entry == null || entry.getKey() == null || entry.getKey().trim().isEmpty()) {
                    continue;
                }
                Object val = entry.getValue();
                if (val == null || val instanceof Collection || val instanceof Object[]) {
                    continue;
                }
                merged.put(entry.getKey().trim(), val);
            }
        }
        return merged.isEmpty() ? null : merged;
    }

    /**
     * Computes an oversampled fetch limit when post-filtering is required on a remote vector store.
     */
    public static int oversampledTopK(int topK) {
        int effectiveTopK = topK <= 0 ? 10 : topK;
        return Math.max(effectiveTopK * 4, 50);
    }

    /**
     * Applies fail-closed post-filtering on candidate search results and trims to {@code topK}.
     */
    public static List<VectorSearchResult> postFilter(List<VectorSearchResult> results,
                                                      FilterExpression expression,
                                                      Map<String, Object> exactFilters,
                                                      int topK) {
        if (results == null || results.isEmpty()) {
            return Collections.emptyList();
        }
        FilterExpression combined = FilterExpression.combine(expression, exactFilters);
        int limit = topK <= 0 ? results.size() : topK;
        List<VectorSearchResult> filtered = new ArrayList<VectorSearchResult>(Math.min(results.size(), limit));
        for (VectorSearchResult result : results) {
            if (result == null) {
                continue;
            }
            if (matches(result.getMetadata(), combined)) {
                filtered.add(result);
                if (filtered.size() >= limit) {
                    break;
                }
            }
        }
        return filtered;
    }

    /**
     * Fails closed for remote vector stores whose native {@code delete()} endpoint only supports
     * flat equality push-down filters, preventing partial push-down from executing a broadened delete.
     */
    public static void requireFlatDeleteSupported(String storeName, VectorDeleteRequest request) {
        if (request == null || request.isDeleteAll()) {
            return;
        }
        if (requiresPostFilter(request.getFilterExpression(), request.getFilter())) {
            throw new UnsupportedOperationException(storeName
                    + ".delete() does not support non-equality, null-valued, collection, or conflicting filter predicates");
        }
    }

    private static boolean hasNonEqOperator(FilterExpression expression) {
        if (expression == null) {
            return false;
        }
        if (expression.getOperator() == FilterExpression.Operator.EQ) {
            Object val = expression.getValue();
            return val == null || val instanceof Collection || val instanceof Object[];
        }
        if (expression.getOperator() == FilterExpression.Operator.AND) {
            for (FilterExpression child : expression.getChildren()) {
                if (hasNonEqOperator(child)) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    private static boolean hasConflictingEq(FilterExpression expr, Map<String, Object> seen) {
        if (expr == null) {
            return false;
        }
        if (expr.getOperator() == FilterExpression.Operator.EQ) {
            String key = expr.getField();
            Object value = expr.getValue();
            if (seen.containsKey(key) && !valuesEqual(seen.get(key), value)) {
                return true;
            }
            seen.put(key, value);
            return false;
        }
        if (expr.getOperator() == FilterExpression.Operator.AND) {
            for (FilterExpression child : expr.getChildren()) {
                if (hasConflictingEq(child, seen)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void collectPushdownEq(FilterExpression expr, Map<String, Object> target) {
        if (expr == null) {
            return;
        }
        if (expr.getOperator() == FilterExpression.Operator.EQ) {
            Object val = expr.getValue();
            if (val != null && !(val instanceof Collection) && !(val instanceof Object[])) {
                target.put(expr.getField(), val);
            }
        } else if (expr.getOperator() == FilterExpression.Operator.AND) {
            for (FilterExpression child : expr.getChildren()) {
                collectPushdownEq(child, target);
            }
        }
    }

    private static boolean containsAny(Object actual, List<Object> candidates) {
        if (actual == null || candidates == null || candidates.isEmpty()) {
            return false;
        }
        if (actual instanceof Collection) {
            Collection<?> actualCollection = (Collection<?>) actual;
            for (Object item : actualCollection) {
                for (Object candidate : candidates) {
                    if (valuesEqual(item, candidate)) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (actual instanceof Object[]) {
            for (Object item : (Object[]) actual) {
                for (Object candidate : candidates) {
                    if (valuesEqual(item, candidate)) {
                        return true;
                    }
                }
            }
            return false;
        }
        for (Object candidate : candidates) {
            if (valuesEqual(actual, candidate)) {
                return true;
            }
        }
        return false;
    }

    private static boolean scalarOrMemberEquals(Object actual, Object expected) {
        if (actual == null || expected == null) {
            return false;
        }
        if (actual instanceof Collection) {
            for (Object item : (Collection<?>) actual) {
                if (valuesEqual(item, expected)) {
                    return true;
                }
            }
            return false;
        }
        if (actual instanceof Object[]) {
            for (Object item : (Object[]) actual) {
                if (valuesEqual(item, expected)) {
                    return true;
                }
            }
            return false;
        }
        return valuesEqual(actual, expected);
    }

    private static boolean valuesEqual(Object left, Object right) {
        if (left == right) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        if (left instanceof String && right instanceof String) {
            return left.equals(right);
        }
        if (left instanceof Number || right instanceof Number) {
            BigDecimal leftNum = toBigDecimalOrNull(left);
            BigDecimal rightNum = toBigDecimalOrNull(right);
            if (leftNum != null && rightNum != null) {
                return leftNum.compareTo(rightNum) == 0;
            }
        }
        return String.valueOf(left).equals(String.valueOf(right));
    }

    private static Integer compareValues(Object actual, Object target) {
        if (actual == null || target == null) {
            return null;
        }
        BigDecimal leftNum = toBigDecimalOrNull(actual);
        BigDecimal rightNum = toBigDecimalOrNull(target);
        if (leftNum != null && rightNum != null) {
            return Integer.valueOf(leftNum.compareTo(rightNum));
        }
        return Integer.valueOf(String.valueOf(actual).compareTo(String.valueOf(target)));
    }

    private static BigDecimal toBigDecimalOrNull(Object value) {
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
            try {
                return new BigDecimal(trimmed);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
