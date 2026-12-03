package io.github.lnyocly.ai4j.a2ui.protocol;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Factory and inspection helpers for A2UI v1.0 {@code @}-prefixed dynamic directives
 * ({@code @path} data-model bindings and {@code @call} function/action invocations).
 */
public final class A2uiDynamicValue {

    public static final String KEY_PATH = "@path";
    public static final String KEY_CALL = "@call";
    public static final String KEY_CATALOG_ID = "@catalogId";
    public static final String KEY_ACCESSIBILITY = "@accessibility";
    public static final String KEY_METADATA = "@metadata";
    public static final String KEY_CHECKS = "@checks";

    private A2uiDynamicValue() {
    }

    public static Map<String, Object> path(String jsonPointer) {
        String normalized = normalizePointer(jsonPointer);
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put(KEY_PATH, normalized);
        return Collections.unmodifiableMap(map);
    }

    public static Map<String, Object> call(String functionName) {
        return call(functionName, null, null);
    }

    public static Map<String, Object> call(String functionName, Map<String, Object> args) {
        return call(functionName, args, null);
    }

    public static Map<String, Object> call(String functionName,
                                           Map<String, Object> args,
                                           String catalogId) {
        if (functionName == null || functionName.trim().isEmpty()) {
            throw new IllegalArgumentException("functionName must not be blank");
        }
        Map<String, Object> descriptor = new LinkedHashMap<String, Object>();
        descriptor.put("name", functionName.trim());
        if (catalogId != null && !catalogId.trim().isEmpty()) {
            descriptor.put("catalogId", catalogId.trim());
        }
        if (args != null && !args.isEmpty()) {
            descriptor.put("args", new LinkedHashMap<String, Object>(args));
        }
        Map<String, Object> envelope = new LinkedHashMap<String, Object>();
        envelope.put(KEY_CALL, descriptor);
        return Collections.unmodifiableMap(envelope);
    }

    public static boolean isPathBinding(Object value) {
        if (!(value instanceof Map)) {
            return false;
        }
        Map<?, ?> map = (Map<?, ?>) value;
        return map.size() == 1 && map.get(KEY_PATH) instanceof String;
    }

    public static String extractPath(Object value) {
        if (!isPathBinding(value)) {
            return null;
        }
        return (String) ((Map<?, ?>) value).get(KEY_PATH);
    }

    public static boolean isCallDirective(Object value) {
        if (!(value instanceof Map)) {
            return false;
        }
        Map<?, ?> map = (Map<?, ?>) value;
        return map.containsKey(KEY_CALL);
    }

    public static String normalizePointer(String pointer) {
        if (pointer == null || pointer.trim().isEmpty()) {
            throw new IllegalArgumentException("JSON pointer must not be blank");
        }
        String trimmed = pointer.trim();
        if (trimmed.startsWith("$/")) {
            trimmed = trimmed.substring(1);
        } else if (trimmed.startsWith("$")) {
            trimmed = "/" + trimmed.substring(1);
        }
        if (!trimmed.startsWith("/")) {
            trimmed = "/" + trimmed;
        }
        return trimmed;
    }
}
