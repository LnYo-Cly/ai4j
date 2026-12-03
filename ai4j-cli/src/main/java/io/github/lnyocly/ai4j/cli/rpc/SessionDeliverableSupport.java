package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Session-scoped deliverable registry helper for {@link TuiBridgeService}.
 * Ensures deliverables are stamped with {@code sessionId} + {@code turnId}, cleared on
 * session transitions, rehydrated strictly from the resumed session's events, and pruned
 * when turns are rewound.
 */
final class SessionDeliverableSupport {

    static final int MAX_DELIVERABLES = 30;

    private SessionDeliverableSupport() {
    }

    static void register(List<Map<String, Object>> deliverables,
                         Map<String, Object> deliverable,
                         String activeTurnId,
                         String activeSessionId) {
        if (deliverables == null || deliverable == null) {
            return;
        }
        if (isBlank(asString(deliverable.get("turnId"))) && !isBlank(activeTurnId)) {
            deliverable.put("turnId", activeTurnId);
        }
        if (isBlank(asString(deliverable.get("sessionId"))) && !isBlank(activeSessionId)) {
            deliverable.put("sessionId", activeSessionId);
        }
        String pathVal = asString(deliverable.get("path")).trim();
        String turnId = asString(deliverable.get("turnId")).trim();
        String idVal = asString(deliverable.get("id")).trim();
        for (int i = deliverables.size() - 1; i >= 0; i--) {
            Map<String, Object> existing = deliverables.get(i);
            String existingId = asString(existing.get("id")).trim();
            String existingPath = asString(existing.get("path")).trim();
            String existingTurn = asString(existing.get("turnId")).trim();
            boolean sameId = !idVal.isEmpty() && idVal.equals(existingId);
            boolean samePathAndTurn = !pathVal.isEmpty() && pathVal.equals(existingPath) && turnId.equals(existingTurn);
            if (sameId || samePathAndTurn) {
                deliverables.remove(i);
            }
        }
        deliverables.add(0, deliverable);
        while (deliverables.size() > MAX_DELIVERABLES) {
            deliverables.remove(deliverables.size() - 1);
        }
    }

    static void restoreFromSessionEvents(List<Map<String, Object>> deliverables,
                                         List<SessionEvent> events,
                                         String sessionId) {
        if (deliverables == null) {
            return;
        }
        deliverables.clear();
        if (events == null || events.isEmpty()) {
            return;
        }
        for (SessionEvent ev : events) {
            if (ev == null || ev.getType() != SessionEventType.TOOL_RESULT) {
                continue;
            }
            Map<String, Object> payload = ev.getPayload();
            if (payload == null) {
                continue;
            }
            Object rawOutput = payload.get("output");
            if (!(rawOutput instanceof String)) {
                continue;
            }
            String outputStr = ((String) rawOutput).trim();
            if (!outputStr.startsWith("{") || !outputStr.contains("\"deliverable\"")) {
                continue;
            }
            ObjectNode root = CliJson.parseObjectOrNull(outputStr);
            if (root == null) {
                continue;
            }
            JsonNode delivNode = root.get("deliverable");
            if (delivNode == null || !delivNode.isObject()) {
                continue;
            }
            Map<String, Object> item = objectNodeToMap((ObjectNode) delivNode);
            if (item.isEmpty()) {
                continue;
            }
            String evTurnId = ev.getTurnId();
            register(deliverables, item, evTurnId, sessionId);
        }
    }

    static void pruneForRemainingTurnIds(List<Map<String, Object>> deliverables,
                                         List<Map<String, Object>> trajectoryEntries) {
        if (deliverables == null || deliverables.isEmpty()) {
            return;
        }
        Set<String> validTurnIds = new HashSet<String>();
        if (trajectoryEntries != null) {
            for (Map<String, Object> entry : trajectoryEntries) {
                if (entry == null) {
                    continue;
                }
                String turnId = asString(entry.get("turnId")).trim();
                if (!turnId.isEmpty()) {
                    validTurnIds.add(turnId);
                }
            }
        }
        List<Map<String, Object>> retained = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> d : deliverables) {
            String turnId = asString(d.get("turnId")).trim();
            if (turnId.isEmpty() || validTurnIds.contains(turnId)) {
                retained.add(d);
            }
        }
        deliverables.clear();
        deliverables.addAll(retained);
    }

    private static Map<String, Object> objectNodeToMap(ObjectNode node) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            JsonNode val = entry.getValue();
            if (val == null || val.isNull()) {
                continue;
            }
            if (val.isTextual()) {
                out.put(entry.getKey(), val.asText());
            } else if (val.isIntegralNumber()) {
                out.put(entry.getKey(), Long.valueOf(val.asLong()));
            } else if (val.isFloatingPointNumber()) {
                out.put(entry.getKey(), Double.valueOf(val.asDouble()));
            } else if (val.isBoolean()) {
                out.put(entry.getKey(), Boolean.valueOf(val.asBoolean()));
            }
        }
        return out;
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
