package io.github.lnyocly.ai4j.a2ui.protocol;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Flat A2UI v1.0 component entry inside {@code createSurface.components} or
 * {@code updateComponents.components}.
 *
 * <p>Component-specific properties serialize directly at the component object level alongside
 * {@code id}, {@code component}, {@code child}/{@code children}, and {@code @}-prefixed
 * envelope directives ({@code @catalogId}, {@code @accessibility}, {@code @metadata}, {@code @checks}).</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class A2uiComponent {

    private String id;
    private String component;
    private String child;
    private List<String> children;

    @JsonProperty("@catalogId")
    private String catalogId;

    @JsonProperty("@accessibility")
    private Map<String, Object> accessibility;

    @JsonProperty("@metadata")
    private Map<String, Object> metadata;

    @JsonProperty("@checks")
    private List<Map<String, Object>> checks;

    private final Map<String, Object> properties = new LinkedHashMap<String, Object>();

    public A2uiComponent() {
    }

    public A2uiComponent(String id, String component) {
        this.id = id;
        this.component = component;
    }

    public static A2uiComponent of(String id, String component) {
        return new A2uiComponent(id, component);
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getComponent() {
        return component;
    }

    public void setComponent(String component) {
        this.component = component;
    }

    public String getChild() {
        return child;
    }

    public void setChild(String child) {
        this.child = child;
    }

    public A2uiComponent withChild(String childId) {
        this.child = childId;
        return this;
    }

    public List<String> getChildren() {
        return children == null ? null : Collections.unmodifiableList(children);
    }

    public void setChildren(List<String> children) {
        this.children = children == null ? null : new ArrayList<String>(children);
    }

    public A2uiComponent withChildren(List<String> childIds) {
        setChildren(childIds);
        return this;
    }

    public A2uiComponent addChild(String childId) {
        if (this.children == null) {
            this.children = new ArrayList<String>();
        }
        if (childId != null && !childId.trim().isEmpty()) {
            this.children.add(childId.trim());
        }
        return this;
    }

    @JsonProperty("@catalogId")
    public String getCatalogId() {
        return catalogId;
    }

    @JsonProperty("@catalogId")
    public void setCatalogId(String catalogId) {
        this.catalogId = catalogId;
    }

    public A2uiComponent withCatalogId(String catalogId) {
        this.catalogId = catalogId;
        return this;
    }

    @JsonProperty("@accessibility")
    public Map<String, Object> getAccessibility() {
        return accessibility == null ? null : Collections.unmodifiableMap(accessibility);
    }

    @JsonProperty("@accessibility")
    public void setAccessibility(Map<String, Object> accessibility) {
        this.accessibility = accessibility == null ? null : new LinkedHashMap<String, Object>(accessibility);
    }

    public A2uiComponent withAccessibility(String key, Object value) {
        if (this.accessibility == null) {
            this.accessibility = new LinkedHashMap<String, Object>();
        }
        this.accessibility.put(key, value);
        return this;
    }

    @JsonProperty("@metadata")
    public Map<String, Object> getMetadata() {
        return metadata == null ? null : Collections.unmodifiableMap(metadata);
    }

    @JsonProperty("@metadata")
    public void setMetadata(Map<String, Object> metadata) {
        this.metadata = metadata == null ? null : new LinkedHashMap<String, Object>(metadata);
    }

    public A2uiComponent withMetadata(String key, Object value) {
        if (this.metadata == null) {
            this.metadata = new LinkedHashMap<String, Object>();
        }
        this.metadata.put(key, value);
        return this;
    }

    @JsonProperty("@checks")
    public List<Map<String, Object>> getChecks() {
        return checks == null ? null : Collections.unmodifiableList(checks);
    }

    @JsonProperty("@checks")
    public void setChecks(List<Map<String, Object>> checks) {
        if (checks == null) {
            this.checks = null;
            return;
        }
        List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>(checks.size());
        for (Map<String, Object> entry : checks) {
            copy.add(entry == null ? Collections.<String, Object>emptyMap() : new LinkedHashMap<String, Object>(entry));
        }
        this.checks = copy;
    }

    public A2uiComponent addCheck(Map<String, Object> check) {
        if (this.checks == null) {
            this.checks = new ArrayList<Map<String, Object>>();
        }
        if (check != null) {
            this.checks.add(new LinkedHashMap<String, Object>(check));
        }
        return this;
    }

    @JsonAnyGetter
    public Map<String, Object> getProperties() {
        return Collections.unmodifiableMap(properties);
    }

    @JsonAnySetter
    public void setProperty(String name, Object value) {
        if (name == null || name.trim().isEmpty()) {
            return;
        }
        if (value == null) {
            this.properties.remove(name);
        } else {
            this.properties.put(name, value);
        }
    }

    public A2uiComponent prop(String name, Object value) {
        setProperty(name, value);
        return this;
    }

    @JsonIgnore
    public Object getProperty(String name) {
        return properties.get(name);
    }

    @JsonIgnore
    public List<String> referencedChildIds() {
        List<String> refs = new ArrayList<String>();
        if (child != null && !child.trim().isEmpty()) {
            refs.add(child.trim());
        }
        if (children != null) {
            for (String item : children) {
                if (item != null && !item.trim().isEmpty()) {
                    refs.add(item.trim());
                }
            }
        }
        return refs;
    }
}
