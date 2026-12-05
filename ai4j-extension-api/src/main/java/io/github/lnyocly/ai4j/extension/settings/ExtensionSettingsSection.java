package io.github.lnyocly.ai4j.extension.settings;

import io.github.lnyocly.ai4j.extension.ExtensionManifest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Declarative settings section contributed by an extension.
 */
public final class ExtensionSettingsSection {

    private final String id;
    private final String title;
    private final String description;
    private final List<ExtensionSettingsField> fields;

    private ExtensionSettingsSection(Builder builder) {
        this.id = requireNonBlank(builder.id, "settings section id");
        String trimmedTitle = ExtensionManifest.emptyToNull(builder.title);
        this.title = trimmedTitle == null ? this.id : trimmedTitle;
        this.description = ExtensionManifest.emptyToNull(builder.description);
        if (builder.fields == null || builder.fields.isEmpty()) {
            this.fields = Collections.emptyList();
        } else {
            List<ExtensionSettingsField> copy = new ArrayList<ExtensionSettingsField>(builder.fields.size());
            Set<String> seenKeys = new LinkedHashSet<String>();
            for (ExtensionSettingsField field : builder.fields) {
                if (field == null) {
                    throw new IllegalArgumentException("settings field must not be null in section: " + this.id);
                }
                if (!seenKeys.add(field.getKey())) {
                    throw new IllegalArgumentException("duplicate settings field key '" + field.getKey()
                            + "' in section: " + this.id);
                }
                copy.add(field);
            }
            this.fields = Collections.unmodifiableList(copy);
        }
    }

    public String getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getDescription() {
        return description;
    }

    public List<ExtensionSettingsField> getFields() {
        return fields;
    }

    public static Builder builder() {
        return new Builder();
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
        if (!(other instanceof ExtensionSettingsSection)) {
            return false;
        }
        ExtensionSettingsSection that = (ExtensionSettingsSection) other;
        return Objects.equals(id, that.id)
                && Objects.equals(title, that.title)
                && Objects.equals(description, that.description)
                && Objects.equals(fields, that.fields);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, title, description, fields);
    }

    @Override
    public String toString() {
        return "ExtensionSettingsSection{"
                + "id='" + id + '\''
                + ", title='" + title + '\''
                + ", description='" + description + '\''
                + ", fields=" + fields
                + '}';
    }

    public static final class Builder {
        private String id;
        private String title;
        private String description;
        private List<ExtensionSettingsField> fields;

        private Builder() {
        }

        public Builder id(String id) {
            this.id = id;
            return this;
        }

        public Builder title(String title) {
            this.title = title;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder fields(List<ExtensionSettingsField> fields) {
            if (fields == null) {
                this.fields = null;
            } else {
                this.fields = new ArrayList<ExtensionSettingsField>(fields);
            }
            return this;
        }

        public Builder field(ExtensionSettingsField field) {
            if (this.fields == null) {
                this.fields = new ArrayList<ExtensionSettingsField>();
            }
            this.fields.add(field);
            return this;
        }

        public ExtensionSettingsSection build() {
            return new ExtensionSettingsSection(this);
        }
    }
}
