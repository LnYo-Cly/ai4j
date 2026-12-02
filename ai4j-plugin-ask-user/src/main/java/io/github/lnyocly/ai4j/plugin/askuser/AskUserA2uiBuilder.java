package io.github.lnyocly.ai4j.plugin.askuser;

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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Compiles structured {@code ask_user} arguments ({@code fields} array or {@code a2ui} Express/JSON)
 * into a validated A2UI v1.0 {@code createSurface} envelope while preserving legacy compatibility.
 */
public final class AskUserA2uiBuilder {

    private static final A2uiCatalogRegistry CATALOGS = A2uiCatalogRegistry.withStudioDefaults();
    private static final A2uiValidator VALIDATOR = new A2uiValidator(CATALOGS);
    private static final A2uiExpressParser EXPRESS_PARSER =
            new A2uiExpressParser(CATALOGS, A2uiMacroRegistry.withDefaults());

    private AskUserA2uiBuilder() {
    }

    /**
     * Returns an A2UI v1.0 {@code createSurface} envelope if the arguments request rich A2UI UI
     * ({@code fields} or {@code a2ui}), or {@code null} for plain legacy single-question calls.
     */
    public static A2uiEnvelope tryBuildFromArgumentsJson(String argumentsJson) {
        if (argumentsJson == null || argumentsJson.trim().isEmpty()) {
            return null;
        }
        JsonNode root;
        try {
            root = A2uiJson.mapper().readTree(argumentsJson);
        } catch (IOException ignored) {
            return null;
        }
        if (root == null || !root.isObject()) {
            return null;
        }
        return tryBuildFromObject((ObjectNode) root);
    }

    public static A2uiEnvelope tryBuildFromObject(ObjectNode obj) {
        if (obj == null) {
            return null;
        }
        boolean hasFields = obj.has("fields") && obj.get("fields").isArray() && obj.get("fields").size() > 0;
        boolean hasA2ui = obj.has("a2ui") && obj.get("a2ui").isTextual()
                && !obj.get("a2ui").asText().trim().isEmpty();
        if (!hasFields && !hasA2ui) {
            return null;
        }
        String surfaceId = textOrNull(obj, "surfaceId");
        if (surfaceId == null) {
            surfaceId = "ask_" + UUID.randomUUID().toString().substring(0, 8);
        }
        String question = textOrNull(obj, "question");
        String reason = textOrNull(obj, "reason");
        boolean blocking = !obj.has("blocking") || obj.get("blocking").asBoolean(true);

        if (hasA2ui) {
            A2uiEnvelope parsed = parseExplicitA2ui(surfaceId, question, obj.get("a2ui").asText(), blocking);
            if (parsed != null) {
                return parsed;
            }
        }
        if (hasFields) {
            return buildFromFields(surfaceId, question, reason, (ArrayNode) obj.get("fields"), blocking);
        }
        return buildFallbackQuestionSurface(surfaceId, question, reason, blocking);
    }

    private static A2uiEnvelope parseExplicitA2ui(String surfaceId,
                                                  String title,
                                                  String rawA2ui,
                                                  boolean blocking) {
        String trimmed = rawA2ui.trim();
        A2uiEnvelope envelope = null;
        if (trimmed.startsWith("{")) {
            try {
                envelope = A2uiJson.parseEnvelope(trimmed);
            } catch (IllegalArgumentException ignored) {
                envelope = null;
            }
        } else {
            try {
                A2uiExpressParser.ParseOutput parsed =
                        EXPRESS_PARSER.parse(surfaceId, A2uiVersion.BASIC_CATALOG_ID, trimmed);
                envelope = parsed == null ? null : parsed.getCreateSurfaceEnvelope();
            } catch (RuntimeException ignored) {
                envelope = null;
            }
        }
        if (envelope == null || envelope.getCreateSurface() == null) {
            return null;
        }
        A2uiOperations.CreateSurfaceOp op = envelope.getCreateSurface();
        if (op.getSurfaceId() == null || op.getSurfaceId().trim().isEmpty()) {
            op.setSurfaceId(surfaceId);
        }
        op.setBlocking(Boolean.valueOf(blocking));
        op.setSendDataModel(Boolean.TRUE);
        if (op.getTitle() == null && title != null) {
            op.setTitle(title);
        }
        A2uiValidator.ValidationResult vr = VALIDATOR.validate(envelope);
        return vr.isValid() ? envelope : null;
    }

    private static A2uiEnvelope buildFromFields(String surfaceId,
                                                String question,
                                                String reason,
                                                ArrayNode fields,
                                                boolean blocking) {
        List<A2uiComponent> components = new ArrayList<A2uiComponent>();
        List<String> colChildren = new ArrayList<String>();
        Map<String, Object> dataModel = new LinkedHashMap<String, Object>();

        if (question != null) {
            components.add(A2uiComponent.of("title_text", "Text")
                    .prop("text", question)
                    .prop("variant", "h3"));
            colChildren.add("title_text");
        }
        if (reason != null) {
            components.add(A2uiComponent.of("reason_text", "Text")
                    .prop("text", reason)
                    .prop("variant", "caption"));
            colChildren.add("reason_text");
        }

        for (int i = 0; i < fields.size(); i++) {
            JsonNode node = fields.get(i);
            if (node == null || !node.isObject()) {
                continue;
            }
            ObjectNode field = (ObjectNode) node;
            String name = textOrNull(field, "name");
            if (name == null) {
                name = "field_" + (i + 1);
            }
            String safeName = sanitizeKey(name);
            String label = textOrNull(field, "label");
            if (label == null) {
                label = name;
            }
            String type = textOrNull(field, "type");
            String normalizedType = type == null ? "text" : type.toLowerCase(Locale.ROOT);
            boolean required = field.has("required") && field.get("required").asBoolean(false);
            String compId = "field_" + safeName;
            String path = "/" + safeName;

            A2uiComponent comp = buildFieldComponent(compId, path, label, normalizedType, field, dataModel, safeName);
            if (required) {
                Map<String, Object> check = new LinkedHashMap<String, Object>();
                check.put("call", "required");
                check.put("path", path);
                check.put("message", label + " is required");
                comp.addCheck(check);
            }
            components.add(comp);
            colChildren.add(compId);
        }

        Map<String, Object> actionCall = A2uiDynamicValue.call(
                "submitForm", Collections.<String, Object>singletonMap("surfaceId", surfaceId));
        components.add(A2uiComponent.of("submit_btn", "Button")
                .prop("label", "Submit")
                .prop("variant", "primary")
                .prop("action", actionCall));
        colChildren.add("submit_btn");

        components.add(A2uiComponent.of("form_col", "Column")
                .withChildren(colChildren)
                .prop("gap", "md"));
        components.add(A2uiComponent.of("root", "Card")
                .withChild("form_col"));

        A2uiOperations.CreateSurfaceOp op = new A2uiOperations.CreateSurfaceOp(surfaceId, A2uiVersion.BASIC_CATALOG_ID);
        op.setRootId("root");
        op.setBlocking(Boolean.valueOf(blocking));
        op.setSendDataModel(Boolean.TRUE);
        if (question != null) {
            op.setTitle(question);
        }
        op.setComponents(components);
        op.setDataModel(dataModel);
        A2uiEnvelope env = A2uiEnvelope.createSurface(op);
        A2uiValidator.ValidationResult vr = VALIDATOR.validate(env);
        if (!vr.isValid()) {
            return buildFallbackQuestionSurface(surfaceId, question, reason, blocking);
        }
        return env;
    }

    private static A2uiComponent buildFieldComponent(String compId,
                                                     String path,
                                                     String label,
                                                     String type,
                                                     ObjectNode field,
                                                     Map<String, Object> dataModel,
                                                     String key) {
        if ("boolean".equals(type) || "checkbox".equals(type)) {
            boolean def = field.has("defaultValue") && field.get("defaultValue").asBoolean(false);
            dataModel.put(key, Boolean.valueOf(def));
            return A2uiComponent.of(compId, "CheckBox")
                    .prop("label", label)
                    .prop("value", A2uiDynamicValue.path(path));
        }
        if ("select".equals(type) || "choice".equals(type) || "radio".equals(type)) {
            List<Map<String, Object>> opts = new ArrayList<Map<String, Object>>();
            JsonNode optsNode = field.get("options");
            String firstVal = "";
            if (optsNode != null && optsNode.isArray()) {
                for (int i = 0; i < optsNode.size(); i++) {
                    JsonNode item = optsNode.get(i);
                    String val = item.isObject() ? textOrNull((ObjectNode) item, "value") : item.asText();
                    String lbl = item.isObject() ? textOrNull((ObjectNode) item, "label") : val;
                    if (val != null && !val.trim().isEmpty()) {
                        if (firstVal.isEmpty()) {
                            firstVal = val;
                        }
                        Map<String, Object> opt = new LinkedHashMap<String, Object>();
                        opt.put("value", val);
                        opt.put("label", lbl == null ? val : lbl);
                        opts.add(opt);
                    }
                }
            }
            String def = textOrNull(field, "defaultValue");
            dataModel.put(key, def != null ? def : firstVal);
            return A2uiComponent.of(compId, "ChoicePicker")
                    .prop("label", label)
                    .prop("value", A2uiDynamicValue.path(path))
                    .prop("options", opts);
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
            String def = textOrNull(field, "defaultValue");
            dataModel.put(key, def == null ? "" : def);
            return A2uiComponent.of(compId, "DateTimeInput")
                    .prop("label", label)
                    .prop("value", A2uiDynamicValue.path(path))
                    .prop("enableDate", Boolean.valueOf(!"time".equals(type)))
                    .prop("enableTime", Boolean.valueOf(!"date".equals(type)));
        }
        String def = textOrNull(field, "defaultValue");
        String placeholder = textOrNull(field, "placeholder");
        dataModel.put(key, def == null ? "" : def);
        A2uiComponent tf = A2uiComponent.of(compId, "TextField")
                .prop("label", label)
                .prop("value", A2uiDynamicValue.path(path));
        if (placeholder != null) {
            tf.prop("placeholder", placeholder);
        }
        return tf;
    }

    private static A2uiEnvelope buildFallbackQuestionSurface(String surfaceId,
                                                             String question,
                                                             String reason,
                                                             boolean blocking) {
        List<A2uiComponent> components = new ArrayList<A2uiComponent>();
        List<String> children = new ArrayList<String>();
        components.add(A2uiComponent.of("q_text", "Text")
                .prop("text", question == null ? "Please provide your answer" : question)
                .prop("variant", "h3"));
        children.add("q_text");
        if (reason != null) {
            components.add(A2uiComponent.of("q_reason", "Text")
                    .prop("text", reason)
                    .prop("variant", "caption"));
            children.add("q_reason");
        }
        components.add(A2uiComponent.of("q_input", "TextField")
                .prop("label", "Answer")
                .prop("value", A2uiDynamicValue.path("/answer")));
        children.add("q_input");
        components.add(A2uiComponent.of("q_submit_btn", "Button")
                .prop("label", "Submit")
                .prop("variant", "primary")
                .prop("action", A2uiDynamicValue.call(
                        "submitForm", Collections.<String, Object>singletonMap("surfaceId", surfaceId))));
        children.add("q_submit_btn");
        components.add(A2uiComponent.of("q_col", "Column").withChildren(children));
        components.add(A2uiComponent.of("root", "Card").withChild("q_col"));

        A2uiOperations.CreateSurfaceOp op = new A2uiOperations.CreateSurfaceOp(surfaceId, A2uiVersion.BASIC_CATALOG_ID);
        op.setRootId("root");
        op.setBlocking(Boolean.valueOf(blocking));
        op.setSendDataModel(Boolean.TRUE);
        op.setTitle(question == null ? "Question" : question);
        op.setComponents(components);
        Map<String, Object> model = new LinkedHashMap<String, Object>();
        model.put("answer", "");
        op.setDataModel(model);
        return A2uiEnvelope.createSurface(op);
    }

    private static String textOrNull(ObjectNode obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isNull()) {
            return null;
        }
        String text = obj.get(key).asText();
        return text == null || text.trim().isEmpty() ? null : text.trim();
    }

    private static String sanitizeKey(String raw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.length() == 0 ? "field" : sb.toString();
    }
}
