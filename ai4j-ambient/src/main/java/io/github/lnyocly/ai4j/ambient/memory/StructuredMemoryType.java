package io.github.lnyocly.ai4j.ambient.memory;

import java.util.Locale;

/**
 * Categorized memory types persisted by {@link DualScopeMemoryStore}.
 */
public enum StructuredMemoryType {

    USER("user"),
    FEEDBACK("feedback"),
    PROJECT("project"),
    REFERENCE("reference");

    private final String key;

    StructuredMemoryType(String key) {
        this.key = key;
    }

    public String getKey() {
        return key;
    }

    public static StructuredMemoryType fromString(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return null;
        }
        for (StructuredMemoryType type : values()) {
            if (type.key.equals(normalized) || type.name().equalsIgnoreCase(normalized)) {
                return type;
            }
        }
        return null;
    }

    public static StructuredMemoryType fromStringOrDefault(String value, StructuredMemoryType defaultType) {
        StructuredMemoryType parsed = fromString(value);
        return parsed == null ? defaultType : parsed;
    }
}
