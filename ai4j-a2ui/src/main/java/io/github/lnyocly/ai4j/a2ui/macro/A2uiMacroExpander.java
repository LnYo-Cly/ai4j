package io.github.lnyocly.ai4j.a2ui.macro;

import java.util.List;
import java.util.Map;

/**
 * Bounded server-side expander resolving registered {@link A2uiMacro} invocations into
 * standard A2UI v1.0 component primitives.
 */
public class A2uiMacroExpander {

    private final A2uiMacroRegistry registry;

    public A2uiMacroExpander(A2uiMacroRegistry registry) {
        this.registry = registry == null ? A2uiMacroRegistry.withDefaults() : registry;
    }

    public boolean isMacro(String name) {
        return registry.contains(name);
    }

    public A2uiMacro.ExpansionResult expand(String macroName,
                                            String rootId,
                                            List<Object> positionalArgs,
                                            Map<String, Object> namedArgs) {
        A2uiMacro macro = registry.get(macroName);
        if (macro == null) {
            throw new IllegalArgumentException("Unknown A2UI macro: " + macroName);
        }
        return macro.expand(new A2uiMacro.Invocation(rootId, positionalArgs, namedArgs));
    }
}
