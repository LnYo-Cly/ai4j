package io.github.lnyocly.ai4j.a2ui.protocol;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Declarative predicate evaluator for A2UI {@code visibleWhen} and {@code disabledWhen} rules.
 *
 * <p>Supported forms:</p>
 * <ul>
 *   <li>{@code Boolean}: literal truth value</li>
 *   <li>{@code Map} with {@code path} (JSON Pointer {@code /a/b} or Express {@code $/a/b}) and operators:
 *       {@code eq}, {@code neq}, {@code in}, {@code notIn}, {@code truthy}, {@code falsy}</li>
 *   <li>Combinators: {@code all} (AND list), {@code any} (OR list), {@code not} (negated predicate)</li>
 * </ul>
 */
public final class A2uiConditionEvaluator {

    private static final int MAX_CONDITION_DEPTH = 8;

    private A2uiConditionEvaluator() {
    }

    /** Returns {@code true} when {@code visibleWhen} is absent or evaluates to {@code true}. */
    public static boolean isVisible(A2uiComponent component, Map<String, Object> dataModel) {
        if (component == null) {
            return false;
        }
        Object rule = component.getProperty("visibleWhen");
        return rule == null || evaluate(rule, dataModel);
    }

    /** Returns {@code true} when {@code disabledWhen} is present and evaluates to {@code true}. */
    public static boolean isDisabled(A2uiComponent component, Map<String, Object> dataModel) {
        if (component == null) {
            return false;
        }
        Object rule = component.getProperty("disabledWhen");
        return rule != null && evaluate(rule, dataModel);
    }

    /** Evaluates a condition predicate against {@code dataModel}. */
    public static boolean evaluate(Object predicate, Map<String, Object> dataModel) {
        return evaluateInternal(predicate, dataModel, 0);
    }

    /** Structural check used by {@code A2uiValidator} to reject malformed predicates. */
    public static boolean isValidPredicateShape(Object predicate) {
        return validateShape(predicate, 0);
    }

    private static boolean validateShape(Object predicate, int depth) {
        if (predicate == null || depth > MAX_CONDITION_DEPTH) {
            return false;
        }
        if (predicate instanceof Boolean) {
            return true;
        }
        if (!(predicate instanceof Map)) {
            return false;
        }
        Map<?, ?> map = (Map<?, ?>) predicate;
        if (map.isEmpty()) {
            return false;
        }
        boolean hasRule = false;
        if (map.containsKey("all")) {
            Object all = map.get("all");
            if (!(all instanceof List) || ((List<?>) all).isEmpty()) {
                return false;
            }
            for (Object child : (List<?>) all) {
                if (!validateShape(child, depth + 1)) {
                    return false;
                }
            }
            hasRule = true;
        }
        if (map.containsKey("any")) {
            Object any = map.get("any");
            if (!(any instanceof List) || ((List<?>) any).isEmpty()) {
                return false;
            }
            for (Object child : (List<?>) any) {
                if (!validateShape(child, depth + 1)) {
                    return false;
                }
            }
            hasRule = true;
        }
        if (map.containsKey("not")) {
            if (!validateShape(map.get("not"), depth + 1)) {
                return false;
            }
            hasRule = true;
        }
        Object pathObj = map.get("path");
        if (pathObj != null) {
            if (!(pathObj instanceof String) || ((String) pathObj).trim().isEmpty()) {
                return false;
            }
            if (map.containsKey("in") && !(map.get("in") instanceof List)) {
                return false;
            }
            if (map.containsKey("notIn") && !(map.get("notIn") instanceof List)) {
                return false;
            }
            hasRule = true;
        }
        return hasRule;
    }

    private static boolean evaluateInternal(Object predicate, Map<String, Object> dataModel, int depth) {
        if (predicate == null || depth > MAX_CONDITION_DEPTH) {
            return true;
        }
        if (predicate instanceof Boolean) {
            return ((Boolean) predicate).booleanValue();
        }
        if (!(predicate instanceof Map)) {
            return isTruthy(predicate);
        }
        Map<?, ?> map = (Map<?, ?>) predicate;
        if (map.containsKey("all")) {
            Object allObj = map.get("all");
            if (allObj instanceof List) {
                for (Object item : (List<?>) allObj) {
                    if (!evaluateInternal(item, dataModel, depth + 1)) {
                        return false;
                    }
                }
            }
        }
        if (map.containsKey("any")) {
            Object anyObj = map.get("any");
            if (anyObj instanceof List) {
                boolean matched = false;
                for (Object item : (List<?>) anyObj) {
                    if (evaluateInternal(item, dataModel, depth + 1)) {
                        matched = true;
                        break;
                    }
                }
                if (!matched) {
                    return false;
                }
            }
        }
        if (map.containsKey("not")) {
            if (evaluateInternal(map.get("not"), dataModel, depth + 1)) {
                return false;
            }
        }
        Object pathObj = map.get("path");
        if (pathObj instanceof String && !((String) pathObj).trim().isEmpty()) {
            Object actual = resolvePointer(dataModel, (String) pathObj);
            boolean hasExplicitOp = false;
            if (map.containsKey("eq")) {
                hasExplicitOp = true;
                if (!valuesEqual(actual, map.get("eq"))) {
                    return false;
                }
            }
            if (map.containsKey("neq")) {
                hasExplicitOp = true;
                if (valuesEqual(actual, map.get("neq"))) {
                    return false;
                }
            }
            if (map.containsKey("in")) {
                hasExplicitOp = true;
                if (!containsValue(map.get("in"), actual)) {
                    return false;
                }
            }
            if (map.containsKey("notIn")) {
                hasExplicitOp = true;
                if (containsValue(map.get("notIn"), actual)) {
                    return false;
                }
            }
            if (map.containsKey("truthy")) {
                hasExplicitOp = true;
                boolean expected = Boolean.TRUE.equals(map.get("truthy"));
                if (isTruthy(actual) != expected) {
                    return false;
                }
            }
            if (map.containsKey("falsy")) {
                hasExplicitOp = true;
                boolean expectedFalsy = Boolean.TRUE.equals(map.get("falsy"));
                if ((!isTruthy(actual)) != expectedFalsy) {
                    return false;
                }
            }
            if (!hasExplicitOp) {
                return isTruthy(actual);
            }
        }
        return true;
    }

    public static Object resolvePointer(Map<String, Object> dataModel, String rawPointer) {
        if (dataModel == null || rawPointer == null) {
            return null;
        }
        String p = rawPointer.trim();
        if (p.startsWith("$/")) {
            p = p.substring(1);
        } else if (p.startsWith("$")) {
            p = "/" + p.substring(1);
        }
        if (p.isEmpty() || "/".equals(p)) {
            return dataModel;
        }
        if (p.startsWith("/")) {
            p = p.substring(1);
        }
        String[] parts = p.split("/");
        Object cursor = dataModel;
        for (String rawSeg : parts) {
            String seg = rawSeg.replace("~1", "/").replace("~0", "~");
            if (cursor == null) {
                return null;
            }
            if (cursor instanceof Map) {
                cursor = ((Map<?, ?>) cursor).get(seg);
            } else if (cursor instanceof List) {
                try {
                    int idx = Integer.parseInt(seg);
                    List<?> list = (List<?>) cursor;
                    cursor = (idx >= 0 && idx < list.size()) ? list.get(idx) : null;
                } catch (NumberFormatException ignored) {
                    return null;
                }
            } else {
                return null;
            }
        }
        return cursor;
    }

    public static boolean isTruthy(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        if (value instanceof Number) {
            double d = ((Number) value).doubleValue();
            return !Double.isNaN(d) && Math.abs(d) > 0.0;
        }
        if (value instanceof String) {
            return !((String) value).trim().isEmpty();
        }
        if (value instanceof Collection) {
            return !((Collection<?>) value).isEmpty();
        }
        if (value instanceof Map) {
            return !((Map<?, ?>) value).isEmpty();
        }
        return true;
    }

    private static boolean containsValue(Object listObj, Object actual) {
        if (!(listObj instanceof List)) {
            return false;
        }
        for (Object item : (List<?>) listObj) {
            if (valuesEqual(actual, item)) {
                return true;
            }
        }
        return false;
    }

    private static boolean valuesEqual(Object a, Object b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        if (a instanceof Number && b instanceof Number) {
            return Math.abs(((Number) a).doubleValue() - ((Number) b).doubleValue()) < 1e-9;
        }
        return String.valueOf(a).equals(String.valueOf(b));
    }
}
