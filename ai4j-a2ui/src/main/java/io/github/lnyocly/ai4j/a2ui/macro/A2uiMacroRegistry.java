package io.github.lnyocly.ai4j.a2ui.macro;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiDynamicValue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of server-side {@link A2uiMacro} templates with built-in productivity macros.
 */
public class A2uiMacroRegistry {

    private final Map<String, A2uiMacro> macros = new ConcurrentHashMap<String, A2uiMacro>();

    public A2uiMacroRegistry() {
    }

    public static A2uiMacroRegistry withDefaults() {
        A2uiMacroRegistry registry = new A2uiMacroRegistry();
        registry.register(new MetricSummaryMacro());
        registry.register(new DisambiguationCardMacro());
        registry.register(new ConfirmActionCardMacro());
        return registry;
    }

    public A2uiMacroRegistry register(A2uiMacro macro) {
        if (macro == null || macro.name() == null || macro.name().trim().isEmpty()) {
            throw new IllegalArgumentException("macro and macro name must not be blank");
        }
        macros.put(macro.name().trim(), macro);
        return this;
    }

    public A2uiMacro get(String name) {
        return name == null ? null : macros.get(name.trim());
    }

    public boolean contains(String name) {
        return name != null && macros.containsKey(name.trim());
    }

    public Map<String, A2uiMacro> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<String, A2uiMacro>(macros));
    }

    /** Expands {@code MetricSummary(label, value, hint?)} into a Basic Catalog {@code Card}. */
    private static final class MetricSummaryMacro implements A2uiMacro {
        @Override
        public String name() {
            return "MetricSummary";
        }

        @Override
        public String description() {
            return "Compact metric summary card expanding to Basic Catalog Card/Column/Text nodes";
        }

        @Override
        public ExpansionResult expand(Invocation inv) {
            String root = inv.getRootId();
            String label = inv.stringArg(0, "label", "Metric");
            Object value = inv.arg(1, "value");
            String hint = inv.stringArg(2, "hint", null);

            String colId = root + "__col";
            String labelId = root + "__label";
            String valId = root + "__value";
            List<String> children = new ArrayList<String>(Arrays.asList(labelId, valId));
            List<A2uiComponent> comps = new ArrayList<A2uiComponent>();

            comps.add(A2uiComponent.of(root, "Card").withChild(colId));
            comps.add(A2uiComponent.of(labelId, "Text").prop("text", label).prop("variant", "caption"));
            comps.add(A2uiComponent.of(valId, "Text").prop("text", value == null ? "-" : value).prop("variant", "h2"));
            if (hint != null) {
                String hintId = root + "__hint";
                children.add(hintId);
                comps.add(A2uiComponent.of(hintId, "Text").prop("text", hint).prop("variant", "muted"));
            }
            comps.add(1, A2uiComponent.of(colId, "Column").withChildren(children).prop("gap", "xs"));
            return new ExpansionResult(comps, Collections.<String, Object>emptyMap());
        }
    }

    /** Expands {@code DisambiguationCard(prompt, options, actionName?)} into ChoicePicker + Button. */
    private static final class DisambiguationCardMacro implements A2uiMacro {
        @Override
        public String name() {
            return "DisambiguationCard";
        }

        @Override
        public String description() {
            return "Entity disambiguation selection card expanding to Basic Catalog primitives";
        }

        @Override
        public ExpansionResult expand(Invocation inv) {
            String root = inv.getRootId();
            String prompt = inv.stringArg(0, "prompt", "Please select the intended entity:");
            Object options = inv.arg(1, "options");
            String actionName = inv.stringArg(2, "action", "rag.selectEntity");
            String bindingPath = "/" + root + "/selected";

            String colId = root + "__col";
            String titleId = root + "__prompt";
            String pickerId = root + "__picker";
            String submitId = root + "__submit";

            List<A2uiComponent> comps = new ArrayList<A2uiComponent>();
            comps.add(A2uiComponent.of(root, "Card").withChild(colId));
            comps.add(A2uiComponent.of(colId, "Column")
                    .withChildren(Arrays.asList(titleId, pickerId, submitId))
                    .prop("gap", "sm"));
            comps.add(A2uiComponent.of(titleId, "Text").prop("text", prompt).prop("variant", "h3"));
            comps.add(A2uiComponent.of(pickerId, "ChoicePicker")
                    .prop("label", "Candidate")
                    .prop("options", options == null ? Collections.emptyList() : options)
                    .prop("value", A2uiDynamicValue.path(bindingPath))
                    .prop("multiple", Boolean.FALSE));
            comps.add(A2uiComponent.of(submitId, "Button")
                    .prop("label", "Confirm Selection")
                    .prop("variant", "primary")
                    .prop("action", A2uiDynamicValue.call(actionName)));

            Map<String, Object> dataPatches = new LinkedHashMap<String, Object>();
            dataPatches.put(bindingPath, "");
            return new ExpansionResult(comps, dataPatches);
        }
    }

    /** Expands {@code ConfirmActionCard(title, body, confirmLabel, actionName)} into Card + Row of Buttons. */
    private static final class ConfirmActionCardMacro implements A2uiMacro {
        @Override
        public String name() {
            return "ConfirmActionCard";
        }

        @Override
        public String description() {
            return "Structured confirmation card expanding to Basic Catalog Card/Column/Row/Button";
        }

        @Override
        public ExpansionResult expand(Invocation inv) {
            String root = inv.getRootId();
            String title = inv.stringArg(0, "title", "Confirm Action");
            String body = inv.stringArg(1, "body", "");
            String confirmLabel = inv.stringArg(2, "confirmLabel", "Confirm");
            String actionName = inv.stringArg(3, "action", "confirm");

            String colId = root + "__col";
            String titleId = root + "__title";
            String bodyId = root + "__body";
            String btnRowId = root + "__actions";
            String okBtnId = root + "__confirm";

            List<A2uiComponent> comps = new ArrayList<A2uiComponent>();
            comps.add(A2uiComponent.of(root, "Card").withChild(colId));
            comps.add(A2uiComponent.of(colId, "Column")
                    .withChildren(Arrays.asList(titleId, bodyId, btnRowId))
                    .prop("gap", "sm"));
            comps.add(A2uiComponent.of(titleId, "Text").prop("text", title).prop("variant", "h3"));
            comps.add(A2uiComponent.of(bodyId, "Text").prop("text", body).prop("variant", "body"));
            comps.add(A2uiComponent.of(btnRowId, "Row").withChildren(Collections.singletonList(okBtnId)).prop("gap", "sm"));
            comps.add(A2uiComponent.of(okBtnId, "Button")
                    .prop("label", confirmLabel)
                    .prop("variant", "primary")
                    .prop("action", A2uiDynamicValue.call(actionName)));
            return new ExpansionResult(comps, Collections.<String, Object>emptyMap());
        }
    }
}
