package io.github.lnyocly.ai4j.a2ui.catalog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Immutable metadata describing one registered A2UI component type inside a catalog.
 */
public final class A2uiComponentSpec {

    public enum Category {
        LAYOUT,
        CONTENT,
        INPUT,
        DOMAIN
    }

    private final String name;
    private final String catalogId;
    private final Category category;
    private final List<String> positionalArgs;
    private final Set<String> requiredProps;
    private final boolean supportsChild;
    private final boolean supportsChildren;
    private final String description;

    private A2uiComponentSpec(Builder builder) {
        this.name = builder.name;
        this.catalogId = builder.catalogId;
        this.category = builder.category;
        this.positionalArgs = Collections.unmodifiableList(new ArrayList<String>(builder.positionalArgs));
        this.requiredProps = Collections.unmodifiableSet(new LinkedHashSet<String>(builder.requiredProps));
        this.supportsChild = builder.supportsChild;
        this.supportsChildren = builder.supportsChildren;
        this.description = builder.description == null ? "" : builder.description;
    }

    public static Builder builder(String catalogId, String name, Category category) {
        return new Builder(catalogId, name, category);
    }

    public String getName() {
        return name;
    }

    public String getCatalogId() {
        return catalogId;
    }

    public Category getCategory() {
        return category;
    }

    public List<String> getPositionalArgs() {
        return positionalArgs;
    }

    public Set<String> getRequiredProps() {
        return requiredProps;
    }

    public boolean isSupportsChild() {
        return supportsChild;
    }

    public boolean isSupportsChildren() {
        return supportsChildren;
    }

    public String getDescription() {
        return description;
    }

    public static final class Builder {
        private final String catalogId;
        private final String name;
        private final Category category;
        private final List<String> positionalArgs = new ArrayList<String>();
        private final Set<String> requiredProps = new LinkedHashSet<String>();
        private boolean supportsChild;
        private boolean supportsChildren;
        private String description;

        private Builder(String catalogId, String name, Category category) {
            if (catalogId == null || catalogId.trim().isEmpty()) {
                throw new IllegalArgumentException("catalogId must not be blank");
            }
            if (name == null || name.trim().isEmpty()) {
                throw new IllegalArgumentException("component name must not be blank");
            }
            this.catalogId = catalogId.trim();
            this.name = name.trim();
            this.category = category == null ? Category.CONTENT : category;
        }

        public Builder positionalArgs(String... args) {
            if (args != null) {
                positionalArgs.addAll(Arrays.asList(args));
            }
            return this;
        }

        public Builder requiredProps(String... props) {
            if (props != null) {
                requiredProps.addAll(Arrays.asList(props));
            }
            return this;
        }

        public Builder supportsChild(boolean value) {
            this.supportsChild = value;
            return this;
        }

        public Builder supportsChildren(boolean value) {
            this.supportsChildren = value;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public A2uiComponentSpec build() {
            return new A2uiComponentSpec(this);
        }
    }
}
