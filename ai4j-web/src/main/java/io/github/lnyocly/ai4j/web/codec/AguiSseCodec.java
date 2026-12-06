package io.github.lnyocly.ai4j.web.codec;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.web.sse.AiSseEvent;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AG-UI (Agent User Interaction) Server-Sent Events codec serializing protocol
 * payloads via Jackson into {@link AiSseEvent} frames.
 */
public class AguiSseCodec {

    public static final String TYPE_RUN_STARTED = "RUN_STARTED";
    public static final String TYPE_RUN_FINISHED = "RUN_FINISHED";
    public static final String TYPE_RUN_ERROR = "RUN_ERROR";
    public static final String TYPE_STEP_STARTED = "STEP_STARTED";
    public static final String TYPE_STEP_FINISHED = "STEP_FINISHED";
    public static final String TYPE_TEXT_MESSAGE_START = "TEXT_MESSAGE_START";
    public static final String TYPE_TEXT_MESSAGE_CONTENT = "TEXT_MESSAGE_CONTENT";
    public static final String TYPE_TEXT_MESSAGE_END = "TEXT_MESSAGE_END";
    public static final String TYPE_REASONING_MESSAGE_START = "REASONING_MESSAGE_START";
    public static final String TYPE_REASONING_MESSAGE_CONTENT = "REASONING_MESSAGE_CONTENT";
    public static final String TYPE_REASONING_MESSAGE_END = "REASONING_MESSAGE_END";
    public static final String TYPE_TOOL_CALL_START = "TOOL_CALL_START";
    public static final String TYPE_TOOL_CALL_ARGS = "TOOL_CALL_ARGS";
    public static final String TYPE_TOOL_CALL_END = "TOOL_CALL_END";
    public static final String TYPE_TOOL_CALL_RESULT = "TOOL_CALL_RESULT";
    public static final String TYPE_STATE_SNAPSHOT = "STATE_SNAPSHOT";
    public static final String TYPE_STATE_DELTA = "STATE_DELTA";
    public static final String TYPE_CUSTOM = "CUSTOM";
    public static final String TYPE_ACTIVITY_SNAPSHOT = "ACTIVITY_SNAPSHOT";
    public static final String TYPE_ACTIVITY_DELTA = "ACTIVITY_DELTA";

    private static final ObjectMapper DEFAULT_OBJECT_MAPPER = new ObjectMapper();

    private final ObjectMapper objectMapper;
    private final boolean includeEventName;

    public AguiSseCodec() {
        this(DEFAULT_OBJECT_MAPPER, false);
    }

    public AguiSseCodec(ObjectMapper objectMapper) {
        this(objectMapper, false);
    }

    public AguiSseCodec(ObjectMapper objectMapper, boolean includeEventName) {
        this.objectMapper = objectMapper != null ? objectMapper : DEFAULT_OBJECT_MAPPER;
        this.includeEventName = includeEventName;
    }

    public AiSseEvent runStarted(String threadId, String runId) {
        return runStarted(threadId, runId, null);
    }

    public AiSseEvent runStarted(String threadId, String runId, Object input) {
        ObjectNode node = baseNode(TYPE_RUN_STARTED);
        node.put("threadId", requireNonBlank(threadId, "threadId"));
        node.put("runId", requireNonBlank(runId, "runId"));
        if (input != null) {
            node.set("input", toTree(input));
        }
        return toFrame(TYPE_RUN_STARTED, node);
    }

    public AiSseEvent stepStarted(String stepName) {
        ObjectNode node = baseNode(TYPE_STEP_STARTED);
        node.put("stepName", requireNonBlank(stepName, "stepName"));
        return toFrame(TYPE_STEP_STARTED, node);
    }

    public AiSseEvent stepFinished(String stepName) {
        ObjectNode node = baseNode(TYPE_STEP_FINISHED);
        node.put("stepName", requireNonBlank(stepName, "stepName"));
        return toFrame(TYPE_STEP_FINISHED, node);
    }

    public AiSseEvent textMessageStart(String messageId) {
        return textMessageStart(messageId, "assistant");
    }

    public AiSseEvent textMessageStart(String messageId, String role) {
        ObjectNode node = baseNode(TYPE_TEXT_MESSAGE_START);
        node.put("messageId", requireNonBlank(messageId, "messageId"));
        node.put("role", isBlank(role) ? "assistant" : role);
        return toFrame(TYPE_TEXT_MESSAGE_START, node);
    }

    public AiSseEvent textMessageContent(String messageId, String delta) {
        ObjectNode node = baseNode(TYPE_TEXT_MESSAGE_CONTENT);
        node.put("messageId", requireNonBlank(messageId, "messageId"));
        node.put("delta", requireNonNull(delta, "delta"));
        return toFrame(TYPE_TEXT_MESSAGE_CONTENT, node);
    }

    public AiSseEvent textMessageEnd(String messageId) {
        ObjectNode node = baseNode(TYPE_TEXT_MESSAGE_END);
        node.put("messageId", requireNonBlank(messageId, "messageId"));
        return toFrame(TYPE_TEXT_MESSAGE_END, node);
    }

    public AiSseEvent reasoningMessageStart(String messageId) {
        ObjectNode node = baseNode(TYPE_REASONING_MESSAGE_START);
        node.put("messageId", requireNonBlank(messageId, "messageId"));
        return toFrame(TYPE_REASONING_MESSAGE_START, node);
    }

    public AiSseEvent reasoningMessageContent(String messageId, String delta) {
        ObjectNode node = baseNode(TYPE_REASONING_MESSAGE_CONTENT);
        node.put("messageId", requireNonBlank(messageId, "messageId"));
        node.put("delta", requireNonNull(delta, "delta"));
        return toFrame(TYPE_REASONING_MESSAGE_CONTENT, node);
    }

    public AiSseEvent reasoningMessageEnd(String messageId) {
        ObjectNode node = baseNode(TYPE_REASONING_MESSAGE_END);
        node.put("messageId", requireNonBlank(messageId, "messageId"));
        return toFrame(TYPE_REASONING_MESSAGE_END, node);
    }

    public AiSseEvent toolCallStart(String toolCallId, String toolCallName) {
        return toolCallStart(toolCallId, toolCallName, null);
    }

    public AiSseEvent toolCallStart(String toolCallId, String toolCallName, String parentMessageId) {
        ObjectNode node = baseNode(TYPE_TOOL_CALL_START);
        node.put("toolCallId", requireNonBlank(toolCallId, "toolCallId"));
        node.put("toolCallName", requireNonBlank(toolCallName, "toolCallName"));
        if (!isBlank(parentMessageId)) {
            node.put("parentMessageId", parentMessageId);
        }
        return toFrame(TYPE_TOOL_CALL_START, node);
    }

    public AiSseEvent toolCallArgs(String toolCallId, String delta) {
        ObjectNode node = baseNode(TYPE_TOOL_CALL_ARGS);
        node.put("toolCallId", requireNonBlank(toolCallId, "toolCallId"));
        node.put("delta", requireNonNull(delta, "delta"));
        return toFrame(TYPE_TOOL_CALL_ARGS, node);
    }

    public AiSseEvent toolCallEnd(String toolCallId) {
        ObjectNode node = baseNode(TYPE_TOOL_CALL_END);
        node.put("toolCallId", requireNonBlank(toolCallId, "toolCallId"));
        return toFrame(TYPE_TOOL_CALL_END, node);
    }

    public AiSseEvent toolCallResult(String toolCallId, String content) {
        return toolCallResult(null, toolCallId, content, "tool");
    }

    public AiSseEvent toolCallResult(String messageId, String toolCallId, String content) {
        return toolCallResult(messageId, toolCallId, content, "tool");
    }

    public AiSseEvent toolCallResult(String messageId, String toolCallId, String content, String role) {
        ObjectNode node = baseNode(TYPE_TOOL_CALL_RESULT);
        if (!isBlank(messageId)) {
            node.put("messageId", messageId);
        }
        node.put("toolCallId", requireNonBlank(toolCallId, "toolCallId"));
        node.put("content", requireNonNull(content, "content"));
        node.put("role", isBlank(role) ? "tool" : role);
        return toFrame(TYPE_TOOL_CALL_RESULT, node);
    }

    public AiSseEvent stateSnapshot(Object snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        ObjectNode node = baseNode(TYPE_STATE_SNAPSHOT);
        node.set("snapshot", toTree(snapshot));
        return toFrame(TYPE_STATE_SNAPSHOT, node);
    }

    public AiSseEvent stateDelta(List<Map<String, Object>> deltaOps) {
        if (deltaOps == null) {
            throw new IllegalArgumentException("deltaOps must not be null");
        }
        ArrayNode deltaArray = objectMapper.createArrayNode();
        for (Map<String, Object> op : deltaOps) {
            if (op == null) {
                throw new IllegalArgumentException("deltaOps must not contain null entries");
            }
            deltaArray.add(toTree(op));
        }
        ObjectNode node = baseNode(TYPE_STATE_DELTA);
        node.set("delta", deltaArray);
        return toFrame(TYPE_STATE_DELTA, node);
    }

    public AiSseEvent custom(String name, Object value) {
        ObjectNode node = baseNode(TYPE_CUSTOM);
        node.put("name", requireNonBlank(name, "name"));
        if (value != null) {
            node.set("value", toTree(value));
        } else {
            node.putNull("value");
        }
        return toFrame(TYPE_CUSTOM, node);
    }

    /**
     * Builds an official AG-UI {@code ACTIVITY_SNAPSHOT} event carrying structured activity content.
     */
    public AiSseEvent activitySnapshot(String messageId,
                                       String activityType,
                                       Object content,
                                       boolean replace) {
        ObjectNode node = baseNode(TYPE_ACTIVITY_SNAPSHOT);
        node.put("messageId", requireNonBlank(messageId, "messageId"));
        node.put("activityType", requireNonBlank(activityType, "activityType"));
        node.put("replace", replace);
        if (content != null) {
            node.set("content", toTree(content));
        } else {
            node.putObject("content");
        }
        return toFrame(TYPE_ACTIVITY_SNAPSHOT, node);
    }

    /**
     * Builds an official AG-UI {@code ACTIVITY_DELTA} event applying RFC 6902 JSON Patch updates.
     */
    public AiSseEvent activityDelta(String messageId,
                                    String activityType,
                                    List<Map<String, Object>> patchOps) {
        if (patchOps == null) {
            throw new IllegalArgumentException("patchOps must not be null");
        }
        ArrayNode patchArray = objectMapper.createArrayNode();
        for (Map<String, Object> op : patchOps) {
            if (op == null) {
                throw new IllegalArgumentException("patchOps must not contain null entries");
            }
            patchArray.add(toTree(op));
        }
        ObjectNode node = baseNode(TYPE_ACTIVITY_DELTA);
        node.put("messageId", requireNonBlank(messageId, "messageId"));
        node.put("activityType", requireNonBlank(activityType, "activityType"));
        node.set("patch", patchArray);
        return toFrame(TYPE_ACTIVITY_DELTA, node);
    }

    /**
     * Encodes A2UI v1.0 wire operations into the canonical AG-UI {@code ACTIVITY_SNAPSHOT}
     * ({@code activityType: "a2ui-surface"}, {@code content.a2ui_operations}) frame.
     */
    public AiSseEvent a2uiSurfaceSnapshot(String messageId, List<A2uiEnvelope> operations) {
        if (operations == null || operations.isEmpty()) {
            throw new IllegalArgumentException("operations must not be empty");
        }
        Map<String, Object> content = new LinkedHashMap<String, Object>();
        content.put("a2ui_operations", operations);
        return activitySnapshot(messageId, A2uiVersion.AGUI_ACTIVITY_TYPE, content, true);
    }

    /**
     * Emits an initial streaming anchor {@code ACTIVITY_SNAPSHOT} as soon as an {@code <a2ui>} open tag
     * arrives, preserving backward-compatible {@code a2ui_operations} structure while marking
     * {@code status: "streaming"} until the compiled {@link #a2uiSurfaceStreamingCompleteDelta} arrives.
     */
    public AiSseEvent a2uiSurfaceStreamingSnapshot(String messageId, String surfaceId, String title) {
        String resolvedSurfaceId = requireNonBlank(surfaceId, "surfaceId");
        A2uiOperations.CreateSurfaceOp placeholder = new A2uiOperations.CreateSurfaceOp(
                resolvedSurfaceId, A2uiVersion.BASIC_CATALOG_ID);
        if (!isBlank(title)) {
            placeholder.setTitle(title.trim());
        }
        placeholder.setComponents(Collections.<A2uiComponent>emptyList());
        Map<String, Object> content = new LinkedHashMap<String, Object>();
        content.put("status", "streaming");
        content.put("surfaceId", resolvedSurfaceId);
        if (!isBlank(title)) {
            content.put("title", title.trim());
        }
        content.put("a2ui_operations", Collections.singletonList(A2uiEnvelope.createSurface(placeholder)));
        return activitySnapshot(messageId, A2uiVersion.AGUI_ACTIVITY_TYPE, content, true);
    }

    /**
     * Transitions a previously announced streaming A2UI anchor to {@code status: "active"} and
     * replaces {@code a2ui_operations} with the validated v1.0 envelope list via AG-UI {@code ACTIVITY_DELTA}.
     */
    public AiSseEvent a2uiSurfaceStreamingCompleteDelta(String messageId, List<A2uiEnvelope> operations) {
        if (operations == null || operations.isEmpty()) {
            throw new IllegalArgumentException("operations must not be empty");
        }
        return a2uiSurfaceDelta(messageId, Arrays.asList(
                patchReplace("/status", "active"),
                patchReplace("/a2ui_operations", operations)
        ));
    }

    /**
     * Marks a previously announced streaming A2UI anchor as {@code status: "aborted"} via AG-UI
     * {@code ACTIVITY_DELTA} when Express parsing/validation fails or the stream truncates.
     */
    public AiSseEvent a2uiSurfaceStreamingAbortDelta(String messageId, String reason) {
        return a2uiSurfaceDelta(messageId, Arrays.asList(
                patchReplace("/status", "aborted"),
                patchAdd("/reason", isBlank(reason) ? "aborted" : reason.trim())
        ));
    }

    public AiSseEvent a2uiSurfaceDelta(String messageId, List<Map<String, Object>> patchOps) {
        return activityDelta(messageId, A2uiVersion.AGUI_ACTIVITY_TYPE, patchOps);
    }

    public static Map<String, Object> patchAdd(String path, Object value) {
        Map<String, Object> op = new LinkedHashMap<String, Object>();
        op.put("op", "add");
        op.put("path", requirePatchPath(path));
        op.put("value", value);
        return Collections.unmodifiableMap(op);
    }

    public static Map<String, Object> patchReplace(String path, Object value) {
        Map<String, Object> op = new LinkedHashMap<String, Object>();
        op.put("op", "replace");
        op.put("path", requirePatchPath(path));
        op.put("value", value);
        return Collections.unmodifiableMap(op);
    }

    public static Map<String, Object> patchRemove(String path) {
        Map<String, Object> op = new LinkedHashMap<String, Object>();
        op.put("op", "remove");
        op.put("path", requirePatchPath(path));
        return Collections.unmodifiableMap(op);
    }

    public AiSseEvent runFinished(String threadId, String runId) {
        return runFinished(threadId, runId, null);
    }

    public AiSseEvent runFinished(String threadId, String runId, Object result) {
        ObjectNode node = baseNode(TYPE_RUN_FINISHED);
        node.put("threadId", requireNonBlank(threadId, "threadId"));
        node.put("runId", requireNonBlank(runId, "runId"));
        if (result != null) {
            node.set("result", toTree(result));
        }
        return toFrame(TYPE_RUN_FINISHED, node);
    }

    public AiSseEvent runError(String message) {
        return runError(message, null);
    }

    public AiSseEvent runError(String message, String code) {
        ObjectNode node = baseNode(TYPE_RUN_ERROR);
        node.put("message", isBlank(message) ? "Unknown error" : message);
        if (!isBlank(code)) {
            node.put("code", code);
        }
        return toFrame(TYPE_RUN_ERROR, node);
    }

    private ObjectNode baseNode(String type) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", type);
        return node;
    }

    private JsonNode toTree(Object value) {
        if (value instanceof JsonNode) {
            return (JsonNode) value;
        }
        return objectMapper.valueToTree(value);
    }

    private AiSseEvent toFrame(String eventType, ObjectNode node) {
        String json;
        try {
            json = objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize AG-UI event " + eventType, ex);
        }
        return includeEventName ? AiSseEvent.ofEvent(eventType, json) : AiSseEvent.ofData(json);
    }

    private static String requireNonBlank(String value, String field) {
        if (isBlank(value)) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    private static String requireNonNull(String value, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + " must not be null");
        }
        return value;
    }

    private static String requirePatchPath(String path) {
        requireNonBlank(path, "path");
        if (!path.startsWith("/")) {
            throw new IllegalArgumentException("JSON Patch path must start with '/'");
        }
        return path;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
