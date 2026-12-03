package io.github.lnyocly.ai4j.a2ui.catalog;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Immutable A2UI v1.0 catalog declaring approved native component types and callable function names.
 */
public final class A2uiCatalog {

    private final String catalogId;
    private final String name;
    private final String version;
    private final Map<String, A2uiComponentSpec> components;
    private final Set<String> functions;

    private A2uiCatalog(Builder builder) {
        this.catalogId = builder.catalogId;
        this.name = builder.name;
        this.version = builder.version;
        this.components = Collections.unmodifiableMap(new LinkedHashMap<String, A2uiComponentSpec>(builder.components));
        this.functions = Collections.unmodifiableSet(new LinkedHashSet<String>(builder.functions));
    }

    public static Builder builder(String catalogId, String name) {
        return new Builder(catalogId, name);
    }

    public String getCatalogId() {
        return catalogId;
    }

    public String getName() {
        return name;
    }

    public String getVersion() {
        return version;
    }

    public Map<String, A2uiComponentSpec> getComponents() {
        return components;
    }

    public A2uiComponentSpec getComponent(String name) {
        return name == null ? null : components.get(name);
    }

    public boolean hasComponent(String name) {
        return name != null && components.containsKey(name);
    }

    public Set<String> getFunctions() {
        return functions;
    }

    public static final class Builder {
        private final String catalogId;
        private final String name;
        private String version = "1.0";
        private final Map<String, A2uiComponentSpec> components = new LinkedHashMap<String, A2uiComponentSpec>();
        private final Set<String> functions = new LinkedHashSet<String>();

        private Builder(String catalogId, String name) {
            if (catalogId == null || catalogId.trim().isEmpty()) {
                throw new IllegalArgumentException("catalogId must not be blank");
            }
            if (name == null || name.trim().isEmpty()) {
                throw new IllegalArgumentException("catalog name must not be blank");
            }
            this.catalogId = catalogId.trim();
            this.name = name.trim();
        }

        public Builder version(String version) {
            if (version != null && !version.trim().isEmpty()) {
                this.version = version.trim();
            }
            return this;
        }

        public Builder component(A2uiComponentSpec spec) {
            if (spec == null) {
                throw new IllegalArgumentException("component spec must not be null");
            }
            if (!catalogId.equals(spec.getCatalogId())) {
                throw new IllegalArgumentException("component catalogId mismatch: expected "
                        + catalogId + " but got " + spec.getCatalogId());
            }
            this.components.put(spec.getName(), spec);
            return this;
        }

        public Builder function(String functionName) {
            if (functionName != null && !functionName.trim().isEmpty()) {
                this.functions.add(functionName.trim());
            }
            return this;
        }

        public A2uiCatalog build() {
            return new A2uiCatalog(this);
        }
    }
}
