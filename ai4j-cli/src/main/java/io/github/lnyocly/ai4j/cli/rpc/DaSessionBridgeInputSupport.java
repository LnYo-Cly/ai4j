package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Translates the product-level human takeover event accepted by
 * {@code POST /harness/da-sessions/<id>/input} into the frozen
 * {@code da session preview-bridge} WebSocket protocol (version 1).
 *
 * <p>The bridge requires an explicit {@code event_type} on every {@code mouse} and {@code key}
 * message and answers anything else with an {@code error} message. The Studio pane sends a
 * product event such as {@code {"type":"mouse","x":100,"y":120}} or
 * {@code {"type":"key","key":"a"}}, so this class supplies the missing protocol detail:</p>
 * <ul>
 *   <li>{@code mouse} without {@code event_type} becomes a click: {@code mousePressed} followed
 *       by {@code mouseReleased} with {@code button=left} and {@code click_count=1};</li>
 *   <li>{@code key} without {@code event_type} becomes {@code keyDown} (carrying {@code text}
 *       for single characters) followed by {@code keyUp};</li>
 *   <li>{@code insert_text} is forwarded verbatim.</li>
 * </ul>
 *
 * <p>Only protocol fields are forwarded; unknown fields are dropped, and state-control message
 * types ({@code pause}, {@code resume}, {@code privacy}) are rejected here because pause state
 * is owned by the HTTP routes and by the {@code paused_for_human} gate.</p>
 */
final class DaSessionBridgeInputSupport {

    static final class InputMessage {
        /** {@code ack.for} value the bridge must answer with. */
        final String ackFor;
        final String json;

        InputMessage(String ackFor, String json) {
            this.ackFor = ackFor;
            this.json = json;
        }
    }

    private static final Set<String> MOUSE_EVENT_TYPES = new HashSet<String>(Arrays.asList(
            "mousePressed", "mouseReleased", "mouseMoved", "mouseWheel"));
    private static final Set<String> KEY_EVENT_TYPES = new HashSet<String>(Arrays.asList(
            "keyDown", "keyUp", "rawKeyDown", "char"));
    private static final Set<String> REJECTED_STATE_TYPES = new HashSet<String>(Arrays.asList(
            "pause", "resume", "privacy"));

    private DaSessionBridgeInputSupport() {
    }

    static List<InputMessage> translate(ObjectNode event) {
        if (event == null || event.size() == 0) {
            throw invalid("Input event body is required");
        }
        String type = text(event, "type");
        if (type == null) {
            throw invalid("Input event requires a non-empty string `type`");
        }
        if (REJECTED_STATE_TYPES.contains(type)) {
            throw invalid("Input event `type` `" + type + "` is a state-control message; use the pause, "
                    + "resume or bridge routes instead");
        }
        if ("mouse".equals(type)) {
            return translateMouse(event);
        }
        if ("key".equals(type)) {
            return translateKey(event);
        }
        if ("insert_text".equals(type)) {
            String text = text(event, "text");
            if (text == null) {
                throw invalid("insert_text input requires a non-empty string `text`");
            }
            ObjectNode message = CliJson.newObject();
            message.put("type", "insert_text");
            message.put("text", text);
            return single("insert_text", message);
        }
        throw invalid("Unsupported input event `type` `" + type
                + "`; supported: mouse, key, insert_text");
    }

    private static List<InputMessage> translateMouse(ObjectNode event) {
        Double x = finiteNumber(event, "x");
        Double y = finiteNumber(event, "y");
        if (x == null || y == null) {
            throw invalid("mouse input requires finite numeric `x` and `y`");
        }
        String button = text(event, "button");
        Integer clickCount = integer(event, "click_count");
        Integer modifiers = integer(event, "modifiers");
        Double deltaX = finiteNumber(event, "delta_x");
        Double deltaY = finiteNumber(event, "delta_y");
        String explicitEventType = text(event, "event_type");
        List<String> eventTypes = new ArrayList<String>();
        if (explicitEventType != null) {
            if (!MOUSE_EVENT_TYPES.contains(explicitEventType)) {
                throw invalid("Unsupported mouse `event_type` `" + explicitEventType
                        + "`; supported: mousePressed, mouseReleased, mouseMoved, mouseWheel");
            }
            eventTypes.add(explicitEventType);
        } else {
            eventTypes.add("mousePressed");
            eventTypes.add("mouseReleased");
        }
        List<InputMessage> messages = new ArrayList<InputMessage>();
        for (String eventType : eventTypes) {
            ObjectNode message = CliJson.newObject();
            message.put("type", "mouse");
            message.put("event_type", eventType);
            message.put("x", x.doubleValue());
            message.put("y", y.doubleValue());
            message.put("button", button == null ? "left" : button);
            message.put("click_count", clickCount == null ? Integer.valueOf(1) : clickCount);
            if (modifiers != null) {
                message.put("modifiers", modifiers.intValue());
            }
            if (deltaX != null) {
                message.put("delta_x", deltaX.doubleValue());
            }
            if (deltaY != null) {
                message.put("delta_y", deltaY.doubleValue());
            }
            messages.add(new InputMessage("mouse", CliJson.toJson(message)));
        }
        return messages;
    }

    private static List<InputMessage> translateKey(ObjectNode event) {
        String key = text(event, "key");
        if (key == null) {
            throw invalid("key input requires a non-empty string `key`");
        }
        String code = text(event, "code");
        String text = text(event, "text");
        String unmodifiedText = text(event, "unmodified_text");
        Integer modifiers = integer(event, "modifiers");
        Integer virtualKeyCode = integer(event, "windows_virtual_key_code");
        String explicitEventType = text(event, "event_type");
        List<String> eventTypes = new ArrayList<String>();
        if (explicitEventType != null) {
            if (!KEY_EVENT_TYPES.contains(explicitEventType)) {
                throw invalid("Unsupported key `event_type` `" + explicitEventType
                        + "`; supported: keyDown, keyUp, rawKeyDown, char");
            }
            eventTypes.add(explicitEventType);
        } else {
            eventTypes.add("keyDown");
            eventTypes.add("keyUp");
        }
        List<InputMessage> messages = new ArrayList<InputMessage>();
        for (String eventType : eventTypes) {
            ObjectNode message = CliJson.newObject();
            message.put("type", "key");
            message.put("event_type", eventType);
            message.put("key", key);
            if (code != null) {
                message.put("code", code);
            }
            boolean keyDownLike = "keyDown".equals(eventType) || "char".equals(eventType);
            if (keyDownLike) {
                String produced = text != null ? text : (key.length() == 1 ? key : null);
                if (produced != null) {
                    message.put("text", produced);
                }
                if (unmodifiedText != null) {
                    message.put("unmodified_text", unmodifiedText);
                }
            }
            if (modifiers != null) {
                message.put("modifiers", modifiers.intValue());
            }
            if (virtualKeyCode != null) {
                message.put("windows_virtual_key_code", virtualKeyCode.intValue());
            }
            messages.add(new InputMessage("key", CliJson.toJson(message)));
        }
        return messages;
    }

    private static List<InputMessage> single(String ackFor, ObjectNode message) {
        List<InputMessage> messages = new ArrayList<InputMessage>();
        messages.add(new InputMessage(ackFor, CliJson.toJson(message)));
        return messages;
    }

    private static String text(ObjectNode event, String field) {
        JsonNode node = event.get(field);
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }

    private static Double finiteNumber(ObjectNode event, String field) {
        JsonNode node = event.get(field);
        if (node == null || node.isNull() || !node.isNumber()) {
            return null;
        }
        double value = node.asDouble();
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return null;
        }
        return Double.valueOf(value);
    }

    private static Integer integer(ObjectNode event, String field) {
        JsonNode node = event.get(field);
        if (node == null || node.isNull() || !node.isIntegralNumber()) {
            return null;
        }
        return Integer.valueOf(node.asInt());
    }

    private static DaSessionException invalid(String message) {
        return new DaSessionException(400, "INVALID_INPUT_EVENT", message);
    }
}