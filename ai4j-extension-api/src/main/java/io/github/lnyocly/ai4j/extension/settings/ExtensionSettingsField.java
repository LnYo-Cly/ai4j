package io.github.lnyocly.ai4j.extension.settings;

import io.github.lnyocly.ai4j.extension.ExtensionManifest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Declarative metadata for a single extension settings field rendered by host UIs.
 */
public final class ExtensionSettingsField {

    public static final String TYPE_TEXT = "text";
    public static final String TYPE_PASSWORD = "password";
    public static final String TYPE_BOOLEAN = "boolean";
    public static final String TYPE_SELECT = "select";
    public static final String TYPE_NUMBER = "number";

    private static final Set<String> SUPPORTED_TYPES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    TYPE_TEXT,
                    TYPE_PASSWORD,
                    TYPE_BOOLEAN,
                    TYPE_SELECT,
                    TYPE_NUMBER
            ))
    );

    private final String key;
    private final String label;
    private final String type;
    private final boolean secret;
    private final Object defaultValue;
    private final String description;
    private final List<String> options;

    private ExtensionSettingsField(Builder builder) {
        this.key = requireNonBlank(builder.key, "settings field key");
        String trimmedLabel = ExtensionManifest.emptyToNull(builder.label);
        this.label = trimmedLabel == null ? this.key : trimmedLabel;
        this.type = normalizeType(builder.type);
        this.secret = builder.secretExplicit ? builder.secret : TYPE_PASSWORD.equals(this.type);
        this.defaultValue = builder.defaultValue;
        this.description = ExtensionManifest.emptyToNull(builder.description);
        if (builder.options == null || builder.options.isEmpty()) {
            this.options = Collections.emptyList();
        } else {
            List<String> copy = new ArrayList<String>(builder.options.size());
            for (String option : builder.options) {
                String normalized = ExtensionManifest.emptyToNull(option);
                if (normalized != null) {
                    copy.add(normalized);
                }
            }
            this.options = Collections.unmodifiableList(copy);
        }
    }

    public String getKey() {
        return key;
    }

    public String getLabel() {
        return label;
    }

    public String getType() {
        return type;
    }

    public boolean isSecret() {
        return secret;
    }

    public Object getDefaultValue() {
        return defaultValue;
    }

    public String getDescription() {
        return description;
    }

    public List<String> getOptions() {
        return options;
    }

    public static Builder builder() {
        return new Builder();
    }

    private static String normalizeType(String rawType) {
        if (rawType == null || rawType.trim().isEmpty()) {
            return TYPE_TEXT;
        }
        String normalized = rawType.trim().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_TYPES.contains(normalized)) {
            throw new IllegalArgumentException("unsupported settings field type: " + rawType);
        }
        return normalized;
    }

    private static String requireNonBlank(String value, String label) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value.trim();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ExtensionSettingsField)) {
            return false;
        }
        ExtensionSettingsField that = (ExtensionSettingsField) other;
        return secret == that.secret
                && Objects.equals(key, that.key)
                && Objects.equals(label, that.label)
                && Objects.equals(type, that.type)
                && Objects.equals(defaultValue, that.defaultValue)
                && Objects.equals(description, that.description)
                && Objects.equals(options, that.options);
    }

    @Override
    public int hashCode() {
        return Objects.hash(key, label, type, Boolean.valueOf(secret), defaultValue, description, options);
    }

    @Override
    public String toString() {
        return "ExtensionSettingsField{"
                + "key='" + key + '\''
                + ", label='" + label + '\''
                + ", type='" + type + '\''
                + ", secret=" + secret
                + ", defaultValue=" + (secret && defaultValue != null ? "[REDACTED]" : defaultValue)
                + ", description='" + description + '\''
                + ", options=" + options
                + '}';
    }

    public static final class Builder {
        private String key;
        private String label;
        private String type = TYPE_TEXT;
        private boolean secret;
        private boolean secretExplicit;
        private Object defaultValue;
        private String description;
        private List<String> options;

        private Builder() {
        }

        public Builder key(String key) {
            this.key = key;
            return this;
        }

        public Builder label(String label) {
            this.label = label;
            return this;
        }

        public Builder type(String type) {
            this.type = type;
            return this;
        }

        public Builder secret(boolean secret) {
            this.secret = secret;
            this.secretExplicit = true;
            return this;
        }

        public Builder defaultValue(Object defaultValue) {
            this.defaultValue = defaultValue;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder options(List<String> options) {
            if (options == null) {
                this.options = null;
            } else {
                this.options = new ArrayList<String>(options);
            }
            return this;
        }

        public Builder option(String option) {
            if (this.options == null) {
                this.options = new ArrayList<String>();
            }
            if (option != null) {
                this.options.add(option);
            }
            return this;
        }

        public ExtensionSettingsField build() {
            return new ExtensionSettingsField(this);
        }
    }
}
