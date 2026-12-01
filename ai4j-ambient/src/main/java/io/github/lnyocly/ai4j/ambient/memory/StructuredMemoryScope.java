package io.github.lnyocly.ai4j.ambient.memory;

import java.util.Locale;

/**
 * Persistence scope for structured memory entries managed by {@link DualScopeMemoryStore}.
 */
public enum StructuredMemoryScope {

    GLOBAL("global"),
    PROJECT("project");

    private final String key;

    StructuredMemoryScope(String key) {
        this.key = key;
    }

    public String getKey() {
        return key;
    }

    public static StructuredMemoryScope fromString(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return null;
        }
        for (StructuredMemoryScope scope : values()) {
            if (scope.key.equals(normalized) || scope.name().equalsIgnoreCase(normalized)) {
                return scope;
            }
        }
        return null;
    }

    public static StructuredMemoryScope fromStringOrDefault(String value, StructuredMemoryScope defaultScope) {
        StructuredMemoryScope parsed = fromString(value);
        return parsed == null ? defaultScope : parsed;
    }
}
