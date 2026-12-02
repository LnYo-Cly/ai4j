package io.github.lnyocly.ai4j.a2ui.macro;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Server-side A2UI Macro expanding a coarse-grained template invocation into standard flat
 * A2UI v1.0 catalog primitives and optional initial data-model values.
 */
public interface A2uiMacro {

    String name();

    String description();

    ExpansionResult expand(Invocation invocation);

    final class Invocation {
        private final String rootId;
        private final List<Object> positionalArgs;
        private final Map<String, Object> namedArgs;

        public Invocation(String rootId, List<Object> positionalArgs, Map<String, Object> namedArgs) {
            this.rootId = rootId;
            this.positionalArgs = positionalArgs == null
                    ? Collections.<Object>emptyList()
                    : Collections.unmodifiableList(new ArrayList<Object>(positionalArgs));
            this.namedArgs = namedArgs == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(namedArgs));
        }

        public String getRootId() {
            return rootId;
        }

        public List<Object> getPositionalArgs() {
            return positionalArgs;
        }

        public Map<String, Object> getNamedArgs() {
            return namedArgs;
        }

        public Object arg(int index, String namedKey) {
            if (namedKey != null && namedArgs.containsKey(namedKey)) {
                return namedArgs.get(namedKey);
            }
            if (index >= 0 && index < positionalArgs.size()) {
                return positionalArgs.get(index);
            }
            return null;
        }

        public String stringArg(int index, String namedKey, String fallback) {
            Object val = arg(index, namedKey);
            if (val == null) {
                return fallback;
            }
            String s = String.valueOf(val).trim();
            return s.isEmpty() ? fallback : s;
        }
    }

    final class ExpansionResult {
        private final List<A2uiComponent> components;
        private final Map<String, Object> dataPatches;

        public ExpansionResult(List<A2uiComponent> components, Map<String, Object> dataPatches) {
            this.components = components == null
                    ? Collections.<A2uiComponent>emptyList()
                    : Collections.unmodifiableList(new ArrayList<A2uiComponent>(components));
            this.dataPatches = dataPatches == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(dataPatches));
        }

        public List<A2uiComponent> getComponents() {
            return components;
        }

        public Map<String, Object> getDataPatches() {
            return dataPatches;
        }
    }
}
