package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiValidator;
import io.github.lnyocly.ai4j.a2ui.express.A2uiExpressParser;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiDynamicValue;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Upgraded {@code ask_user} host tool schema and execution helper supporting both legacy
 * single-question prompts and structured A2UI v1.0 multi-field/Express forms.
 */
final class A2uiHostTools {

    private static final A2uiCatalogRegistry CATALOGS = A2uiCatalogRegistry.withStudioDefaults();
    private static final A2uiValidator VALIDATOR = new A2uiValidator(CATALOGS);
    private static final A2uiExpressParser EXPRESS_PARSER =
            new A2uiExpressParser(CATALOGS, A2uiMacroRegistry.withDefaults());

    private A2uiHostTools() {
    }

    static Tool buildAskUserTool() {
        Tool.Function.Property optionsArr = new Tool.Function.Property();
        optionsArr.setType("array");
        optionsArr.setDescription("Optional list of 2-5 concise multiple-choice answers for the user to pick from");
        optionsArr.setItems(stringProp("Choice label"));

        Tool.Function.Property fieldItem = new Tool.Function.Property();
        fieldItem.setType("object");
        fieldItem.setDescription("Form field descriptor {name, label, type: 'text'|'boolean'|'select'|'date'|'datetime'|'slider', required, options, defaultValue, placeholder, min, max}");

        Tool.Function.Property fieldsArr = new Tool.Function.Property();
        fieldsArr.setType("array");
        fieldsArr.setDescription("Optional multi-field form descriptors compiled into an interactive A2UI 1.0 blocking form");
        fieldsArr.setItems(fieldItem);

        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("question", stringProp("Clear, concise question or form title to show the user"));
        props.put("options", optionsArr);
        props.put("allowFreeform", boolProp("Whether the user can also type a custom answer (default true)"));
        props.put("fields", fieldsArr);
        props.put("a2ui", stringProp("Optional A2UI 1.0 Express DSL or v1.0 createSurface JSON for custom structured forms"));

        Tool.Function.Parameter param = new Tool.Function.Parameter("object", props, Collections.singletonList("question"));
        Tool.Function fn = new Tool.Function(
                TuiHostTools.TOOL_ASK_USER,
                "Ask the user a clarifying question or structured multi-field A2UI form in the inline prompt dock and wait for their answer.",
                param
        );
        return new Tool("function", fn);
    }

    static String executeAskUser(AgentToolCall call, TuiHostTools.HostCallbacks callbacks) throws Exception {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String question = args == null ? null : CliJson.getString(args, "question");
        if (question == null || question.trim().isEmpty()) {
            throw new IllegalArgumentException("ask_user requires a non-empty 'question'");
        }
        String callId = call == null ? null : call.getCallId();

        A2uiEnvelope a2uiSurface = tryCompileSurface(args, question.trim());
        if (a2uiSurface != null && callbacks != null) {
            return callbacks.askUserA2uiForm(callId, a2uiSurface, question.trim());
        }

        List<String> options = new ArrayList<String>();
        ArrayNode optArr = args == null ? null : CliJson.getArray(args, "options");
        if (optArr != null) {
            for (int i = 0; i < optArr.size(); i++) {
                JsonNode n = optArr.get(i);
                if (n != null && n.isTextual() && !n.asText().trim().isEmpty()) {
                    options.add(n.asText().trim());
                }
            }
        }
        JsonNode freeformNode = args == null ? null : args.get("allowFreeform");
        boolean allowFreeform = freeformNode == null || freeformNode.asBoolean(true);
        String answer = callbacks == null
                ? ""
                : callbacks.askUserQuestion(callId, question.trim(), options, allowFreeform);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("question", question.trim());
        out.put("answer", answer == null ? "" : answer);
        return CliJson.toJson(out);
    }

    static A2uiEnvelope tryCompileSurface(ObjectNode args, String title) {
        if (args == null) {
            return null;
        }
        boolean hasFields = args.has("fields") && args.get("fields").isArray() && args.get("fields").size() > 0;
        String rawA2ui = CliJson.getString(args, "a2ui");
        boolean hasA2ui = rawA2ui != null && !rawA2ui.trim().isEmpty();
        if (!hasFields && !hasA2ui) {
            return null;
        }
        String surfaceId = CliJson.getString(args, "surfaceId");
        if (surfaceId == null || surfaceId.trim().isEmpty()) {
            surfaceId = "ask_" + UUID.randomUUID().toString().substring(0, 8);
        }
        if (hasA2ui) {
            A2uiEnvelope parsed = parseExplicitA2ui(surfaceId, title, rawA2ui);
            if (parsed != null) {
                return parsed;
            }
        }
        if (hasFields) {
            return buildFromFields(surfaceId, title, (ArrayNode) args.get("fields"));
        }
        return null;
    }

    private static A2uiEnvelope parseExplicitA2ui(String surfaceId, String title, String rawA2ui) {
        String trimmed = rawA2ui.trim();
        A2uiEnvelope env = null;
        if (trimmed.startsWith("{")) {
            try {
                env = A2uiJson.parseEnvelope(trimmed);
            } catch (IllegalArgumentException ignored) {
                env = null;
            }
        } else {
            try {
                A2uiExpressParser.ParseOutput parsed =
                        EXPRESS_PARSER.parse(surfaceId, A2uiVersion.BASIC_CATALOG_ID, trimmed);
                env = parsed == null ? null : parsed.getCreateSurfaceEnvelope();
            } catch (RuntimeException ignored) {
                env = null;
            }
        }
        if (env == null || env.getCreateSurface() == null) {
            return null;
        }
        A2uiOperations.CreateSurfaceOp op = env.getCreateSurface();
        op.setBlocking(Boolean.TRUE);
        op.setSendDataModel(Boolean.TRUE);
        if (op.getTitle() == null && title != null) {
            op.setTitle(title);
        }
        return VALIDATOR.validate(env).isValid() ? env : null;
    }

    private static A2uiEnvelope buildFromFields(String surfaceId, String title, ArrayNode fields) {
        List<A2uiComponent> components = new ArrayList<A2uiComponent>();
        List<String> children = new ArrayList<String>();
        Map<String, Object> dataModel = new LinkedHashMap<String, Object>();

        if (title != null && !title.isEmpty()) {
            components.add(A2uiComponent.of("title_text", "Text").prop("text", title).prop("variant", "h3"));
            children.add("title_text");
        }
        for (int i = 0; i < fields.size(); i++) {
            JsonNode node = fields.get(i);
            if (node == null || !node.isObject()) {
                continue;
            }
            ObjectNode field = (ObjectNode) node;
            String rawName = CliJson.getString(field, "name");
            String name = (rawName == null || rawName.trim().isEmpty()) ? ("field_" + (i + 1)) : rawName.trim();
            String safeKey = name.replaceAll("[^a-zA-Z0-9_-]", "_");
            String label = CliJson.getString(field, "label");
            if (label == null || label.trim().isEmpty()) {
                label = name;
            }
            String type = CliJson.getString(field, "type");
            String normType = type == null ? "text" : type.trim().toLowerCase(Locale.ROOT);
            String path = "/" + safeKey;
            String compId = "field_" + safeKey;
            A2uiComponent comp = createFieldComponent(compId, path, label, normType, field, dataModel, safeKey);
            if (field.has("required") && field.get("required").asBoolean(false)) {
                Map<String, Object> check = new LinkedHashMap<String, Object>();
                check.put("call", "required");
                check.put("path", path);
                check.put("message", label + " is required");
                comp.addCheck(check);
            }
            components.add(comp);
            children.add(compId);
        }

        components.add(A2uiComponent.of("submit_btn", "Button")
                .prop("label", "Submit")
                .prop("variant", "primary")
                .prop("action", A2uiDynamicValue.call("submitForm", Collections.<String, Object>singletonMap("surfaceId", surfaceId))));
        children.add("submit_btn");
        components.add(A2uiComponent.of("form_col", "Column").withChildren(children).prop("gap", "md"));
        components.add(A2uiComponent.of("root", "Card").withChild("form_col"));

        A2uiOperations.CreateSurfaceOp op = new A2uiOperations.CreateSurfaceOp(surfaceId, A2uiVersion.BASIC_CATALOG_ID);
        op.setRootId("root");
        op.setTitle(title);
        op.setBlocking(Boolean.TRUE);
        op.setSendDataModel(Boolean.TRUE);
        op.setComponents(components);
        op.setDataModel(dataModel);
        A2uiEnvelope env = A2uiEnvelope.createSurface(op);
        return VALIDATOR.validate(env).isValid() ? env : null;
    }

    private static A2uiComponent createFieldComponent(String compId,
                                                      String path,
                                                      String label,
                                                      String type,
                                                      ObjectNode field,
                                                      Map<String, Object> dataModel,
                                                      String key) {
        if ("boolean".equals(type) || "checkbox".equals(type)) {
            boolean def = field.has("defaultValue") && field.get("defaultValue").asBoolean(false);
            dataModel.put(key, Boolean.valueOf(def));
            return A2uiComponent.of(compId, "CheckBox").prop("label", label).prop("value", A2uiDynamicValue.path(path));
        }
        if ("select".equals(type) || "choice".equals(type) || "radio".equals(type)) {
            List<Map<String, Object>> opts = new ArrayList<Map<String, Object>>();
            String first = "";
            JsonNode optsNode = field.get("options");
            if (optsNode != null && optsNode.isArray()) {
                for (int i = 0; i < optsNode.size(); i++) {
                    JsonNode item = optsNode.get(i);
                    String val = item.isObject() ? CliJson.getString((ObjectNode) item, "value") : item.asText();
                    String lbl = item.isObject() ? CliJson.getString((ObjectNode) item, "label") : val;
                    if (val != null && !val.trim().isEmpty()) {
                        if (first.isEmpty()) {
                            first = val.trim();
                        }
                        Map<String, Object> opt = new LinkedHashMap<String, Object>();
                        opt.put("value", val.trim());
                        opt.put("label", lbl == null || lbl.trim().isEmpty() ? val.trim() : lbl.trim());
                        opts.add(opt);
                    }
                }
            }
            String def = CliJson.getString(field, "defaultValue");
            dataModel.put(key, def != null ? def : first);
            return A2uiComponent.of(compId, "ChoicePicker")
                    .prop("label", label)
                    .prop("options", opts)
                    .prop("value", A2uiDynamicValue.path(path));
        }
        if ("slider".equals(type) || "number".equals(type) || "range".equals(type)) {
            double min = field.has("min") ? field.get("min").asDouble(0) : 0;
            double max = field.has("max") ? field.get("max").asDouble(100) : 100;
            double def = field.has("defaultValue") ? field.get("defaultValue").asDouble(min) : min;
            dataModel.put(key, Double.valueOf(def));
            return A2uiComponent.of(compId, "Slider")
                    .prop("label", label)
                    .prop("value", A2uiDynamicValue.path(path))
                    .prop("min", Double.valueOf(min))
                    .prop("max", Double.valueOf(max));
        }
        if ("date".equals(type) || "datetime".equals(type) || "time".equals(type)) {
            String def = CliJson.getString(field, "defaultValue");
            dataModel.put(key, def == null ? "" : def);
            return A2uiComponent.of(compId, "DateTimeInput")
                    .prop("label", label)
                    .prop("value", A2uiDynamicValue.path(path))
                    .prop("mode", type);
        }
        String def = CliJson.getString(field, "defaultValue");
        String placeholder = CliJson.getString(field, "placeholder");
        dataModel.put(key, def == null ? "" : def);
        A2uiComponent tf = A2uiComponent.of(compId, "TextField")
                .prop("label", label)
                .prop("value", A2uiDynamicValue.path(path));
        if (placeholder != null && !placeholder.trim().isEmpty()) {
            tf.prop("placeholder", placeholder.trim());
        }
        return tf;
    }

    private static Tool.Function.Property stringProp(String description) {
        Tool.Function.Property p = new Tool.Function.Property();
        p.setType("string");
        p.setDescription(description);
        return p;
    }

    private static Tool.Function.Property boolProp(String description) {
        Tool.Function.Property p = new Tool.Function.Property();
        p.setType("boolean");
        p.setDescription(description);
        return p;
    }
}
