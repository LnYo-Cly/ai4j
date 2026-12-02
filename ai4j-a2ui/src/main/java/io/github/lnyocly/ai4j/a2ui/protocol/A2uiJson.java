package io.github.lnyocly.ai4j.a2ui.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Jackson codec and RFC 6901 JSON Pointer data-model helpers for A2UI v1.0.
 */
public final class A2uiJson {

    private static final ObjectMapper MAPPER = createMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE =
            new TypeReference<Map<String, Object>>() {
            };

    private A2uiJson() {
    }

    public static ObjectMapper mapper() {
        return MAPPER.copy();
    }

    private static ObjectMapper createMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return mapper;
    }

    public static String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize A2UI payload", ex);
        }
    }

    public static A2uiEnvelope parseEnvelope(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalArgumentException("A2UI JSON must not be blank");
        }
        try {
            A2uiEnvelope envelope = MAPPER.readValue(json, A2uiEnvelope.class);
            if (envelope == null || envelope.payloadCount() != 1) {
                throw new IllegalArgumentException("A2UI envelope must contain exactly one operation");
            }
            return envelope;
        } catch (IOException ex) {
            throw new IllegalArgumentException("Invalid A2UI envelope JSON: " + ex.getMessage(), ex);
        }
    }

    public static A2uiEnvelope fromTree(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("A2UI node must be a JSON object");
        }
        try {
            A2uiEnvelope envelope = MAPPER.treeToValue(node, A2uiEnvelope.class);
            if (envelope == null || envelope.payloadCount() != 1) {
                throw new IllegalArgumentException("A2UI envelope must contain exactly one operation");
            }
            return envelope;
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Invalid A2UI envelope node: " + ex.getMessage(), ex);
        }
    }

    public static JsonNode toTree(Object value) {
        return MAPPER.valueToTree(value);
    }

    public static Map<String, Object> toMap(Object value) {
        if (value == null) {
            return Collections.emptyMap();
        }
        return MAPPER.convertValue(value, MAP_TYPE);
    }

    /**
     * Resolves an RFC 6901 JSON Pointer against a nested map/list data model.
     */
    @SuppressWarnings("unchecked")
    public static Object resolvePointer(Map<String, Object> root, String pointer) {
        if (root == null) {
            return null;
        }
        if (pointer == null || pointer.trim().isEmpty() || "/".equals(pointer.trim())) {
            return root;
        }
        String normalized = A2uiDynamicValue.normalizePointer(pointer);
        String[] segments = splitPointer(normalized);
        Object current = root;
        for (String segment : segments) {
            if (current instanceof Map) {
                current = ((Map<String, Object>) current).get(segment);
            } else if (current instanceof List) {
                int idx = parseArrayIndex(segment);
                List<?> list = (List<?>) current;
                if (idx < 0 || idx >= list.size()) {
                    return null;
                }
                current = list.get(idx);
            } else {
                return null;
            }
        }
        return current;
    }

    /**
     * Sets a value at an RFC 6901 JSON Pointer inside a mutable data-model map, creating
     * intermediate objects as needed.
     */
    @SuppressWarnings("unchecked")
    public static void setPointer(Map<String, Object> root, String pointer, Object value) {
        if (root == null) {
            throw new IllegalArgumentException("root dataModel must not be null");
        }
        if (pointer == null || pointer.trim().isEmpty() || "/".equals(pointer.trim())) {
            root.clear();
            if (value instanceof Map) {
                root.putAll((Map<String, Object>) value);
            }
            return;
        }
        String normalized = A2uiDynamicValue.normalizePointer(pointer);
        String[] segments = splitPointer(normalized);
        Map<String, Object> current = root;
        for (int i = 0; i < segments.length - 1; i++) {
            String seg = segments[i];
            Object existing = current.get(seg);
            if (!(existing instanceof Map)) {
                Map<String, Object> next = new LinkedHashMap<String, Object>();
                current.put(seg, next);
                current = next;
            } else {
                current = (Map<String, Object>) existing;
            }
        }
        current.put(segments[segments.length - 1], value);
    }

    public static List<String> splitPointerSegments(String pointer) {
        if (pointer == null || pointer.trim().isEmpty() || "/".equals(pointer.trim())) {
            return Collections.emptyList();
        }
        String[] parts = splitPointer(A2uiDynamicValue.normalizePointer(pointer));
        List<String> out = new ArrayList<String>(parts.length);
        Collections.addAll(out, parts);
        return out;
    }

    private static String[] splitPointer(String normalized) {
        String trimmed = normalized.startsWith("/") ? normalized.substring(1) : normalized;
        if (trimmed.isEmpty()) {
            return new String[0];
        }
        String[] raw = trimmed.split("/", -1);
        String[] decoded = new String[raw.length];
        for (int i = 0; i < raw.length; i++) {
            decoded[i] = raw[i].replace("~1", "/").replace("~0", "~");
        }
        return decoded;
    }

    private static int parseArrayIndex(String segment) {
        try {
            return Integer.parseInt(segment);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }
}
