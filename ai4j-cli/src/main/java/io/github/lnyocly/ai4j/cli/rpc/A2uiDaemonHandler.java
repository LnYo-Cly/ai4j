package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiSessionDispatcher;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Authorized HTTP route handler for {@code /a2ui/*} endpoints inside {@link Ai4jHttpDaemonServer}.
 *
 * <p>Always invoked strictly after {@code Ai4jHttpDaemonServer.isAuthorized(...)} (D2).
 * Enforces {@code idempotencyKey} deduplication, {@code expectedVersion} optimistic concurrency
 * ({@code 409 A2UI_VERSION_CONFLICT}), and fail-closed unknown/error handling
 * ({@code autoApproved: false}).</p>
 */
final class A2uiDaemonHandler {

    static final class Response {
        final int status;
        final String statusText;
        final Map<String, Object> payload;

        Response(int status, String statusText, Map<String, Object> payload) {
            this.status = status;
            this.statusText = statusText;
            this.payload = payload;
        }
    }

    private A2uiDaemonHandler() {
    }

    static Response handle(String method, String path, ObjectNode body, TuiA2uiBridge bridge) {
        if (bridge == null) {
            return error(503, "Service Unavailable", "A2UI_UNAVAILABLE", "A2UI bridge is not initialized");
        }
        if ("GET".equals(method) && "/a2ui/surfaces".equals(path)) {
            return new Response(200, "OK", enrichSurfacesWithVersion(bridge.listSurfacesPayload(), bridge.getDispatcher()));
        }
        if ("GET".equals(method) && "/a2ui/prompt".equals(path)) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("enabled", Boolean.valueOf(bridge.isEnabled()));
            out.put("prompt", bridge.isEnabled() ? bridge.buildStaticExpressPrompt() : "");
            return new Response(200, "OK", out);
        }
        if ("POST".equals(method) && "/a2ui/action".equals(path)) {
            return handleAction(body, bridge);
        }
        if ("POST".equals(method) && "/a2ui/rpc".equals(path)) {
            try {
                Map<String, Object> res = bridge.handleRpc(body);
                boolean ok = Boolean.TRUE.equals(res.get("ok"));
                if (ok) {
                    return new Response(200, "OK", res);
                }
                if (res.get("error") == null && res.get("errorMessage") != null) {
                    res.put("error", res.get("errorMessage"));
                }
                String code = res.get("errorCode") == null ? "" : String.valueOf(res.get("errorCode"));
                int status = ("FUNCTION_NOT_ALLOWED".equals(code) || "CALLER_DENIED".equals(code)) ? 403 : 400;
                return new Response(status, status == 403 ? "Forbidden" : "Bad Request", res);
            } catch (IllegalArgumentException ex) {
                return error(400, "Bad Request", "INVALID_A2UI_RPC", ex.getMessage());
            }
        }
        return error(404, "Not Found", "A2UI_NOT_FOUND", "Unknown A2UI endpoint: " + path);
    }

    private static Response handleAction(ObjectNode body, TuiA2uiBridge bridge) {
        if (body == null) {
            return error(400, "Bad Request", "INVALID_A2UI_ACTION", "JSON body is required");
        }
        JsonNode actionNode = body.has("action") && body.get("action").isObject() ? body.get("action") : body;
        String surfaceId = extractText(actionNode, body, "surfaceId");
        String actionName = extractText(actionNode, body, "name");
        String sourceComponentId = extractText(actionNode, body, "sourceComponentId");

        if (hasField(actionNode, body, "idempotencyKey")) {
            String rawKey = extractText(actionNode, body, "idempotencyKey");
            if (rawKey == null) {
                return error(400, "Bad Request", "INVALID_IDEMPOTENCY_KEY", "idempotencyKey must be a non-blank string");
            }
        }
        String idempotencyKey = resolveIdempotencyKey(actionNode, body);
        if (body.path("requireIdempotencyKey").asBoolean(false) && idempotencyKey == null) {
            return error(400, "Bad Request", "A2UI_IDEMPOTENCY_KEY_REQUIRED", "idempotencyKey is required for A2UI actions");
        }

        Long expectedVersion = null;
        if (hasField(actionNode, body, "expectedVersion")) {
            expectedVersion = extractPositiveLong(actionNode, body, "expectedVersion");
            if (expectedVersion == null) {
                return error(400, "Bad Request", "INVALID_EXPECTED_VERSION", "expectedVersion must be a positive integer");
            }
        } else {
            expectedVersion = extractContextPositiveLong(actionNode, "expectedVersion");
        }

        if (actionName == null) {
            return error(400, "Bad Request", "INVALID_A2UI_ACTION", "Action name is required");
        }

        A2uiSessionDispatcher dispatcher = bridge.getDispatcher();
        A2uiSurfaceSnapshot snap = surfaceId == null ? null : dispatcher.getSurface(surfaceId);

        // 1. Concurrent-safe idempotency coordination (strictly once per surfaceId + idempotencyKey)
        A2uiSessionDispatcher.IdempotencyReservation reservation = null;
        if (idempotencyKey != null) {
            reservation = dispatcher.acquireIdempotencySlot(surfaceId, idempotencyKey, actionName);
            if (reservation.getStatus() == A2uiSessionDispatcher.ReservationStatus.CONFLICT) {
                Map<String, Object> conflict = errorPayload(
                        A2uiSessionDispatcher.ERROR_IDEMPOTENCY_KEY_CONFLICT,
                        "Idempotency key '" + idempotencyKey + "' was already used for action '"
                                + reservation.getConflictingActionName() + "'");
                conflict.put("surfaceId", surfaceId);
                conflict.put("idempotencyKey", idempotencyKey);
                if (snap != null) {
                    conflict.put("currentVersion", Long.valueOf(snap.getVersion()));
                }
                return new Response(409, "Conflict", conflict);
            }
            if (reservation.getStatus() == A2uiSessionDispatcher.ReservationStatus.REPLAY) {
                A2uiSessionDispatcher.CachedActionRecord cached = reservation.getCached();
                Map<String, Object> replay = new LinkedHashMap<String, Object>();
                if (cached != null && cached.getResponsePayload() != null) {
                    replay.putAll(cached.getResponsePayload());
                }
                replay.put("ok", Boolean.TRUE);
                replay.put("handled", Boolean.TRUE);
                replay.put("idempotentReplay", Boolean.TRUE);
                replay.put("autoApproved", Boolean.FALSE);
                replay.put("idempotencyKey", idempotencyKey);
                if (surfaceId != null) {
                    replay.put("surfaceId", surfaceId);
                }
                A2uiSurfaceSnapshot latestSnap = surfaceId == null ? null : dispatcher.getSurface(surfaceId);
                if (latestSnap != null) {
                    replay.put("currentVersion", Long.valueOf(latestSnap.getVersion()));
                    replay.put("surfaceVersion", Long.valueOf(latestSnap.getVersion()));
                }
                return new Response(200, "OK", replay);
            }
        }

        boolean slotCompleted = false;
        try {
            // Re-read snapshot after acquiring slot so version/component checks see latest state
            snap = surfaceId == null ? null : dispatcher.getSurface(surfaceId);

            // 2. Reject actions originating from unknown/unsupported component types (never auto-approve)
            if (sourceComponentId != null && snap != null) {
                A2uiComponent sourceComp = findComponent(snap, sourceComponentId);
                if (sourceComp != null && !isKnownComponent(bridge, snap, sourceComp)) {
                    Map<String, Object> unknownPayload = errorPayload(
                            A2uiSessionDispatcher.ERROR_UNKNOWN_COMPONENT_ACTION,
                            "Action from unsupported component type '" + sourceComp.getComponent() + "' is rejected");
                    unknownPayload.put("surfaceId", surfaceId);
                    unknownPayload.put("sourceComponentId", sourceComponentId);
                    unknownPayload.put("componentType", sourceComp.getComponent());
                    unknownPayload.put("currentVersion", Long.valueOf(snap.getVersion()));
                    return new Response(400, "Bad Request", unknownPayload);
                }
            }

            // 3. Optimistic version check (409 A2UI_VERSION_CONFLICT on stale/mismatched version)
            if (expectedVersion != null && snap != null && expectedVersion.longValue() != snap.getVersion()) {
                Map<String, Object> conflict = errorPayload(
                        A2uiSessionDispatcher.ERROR_VERSION_CONFLICT,
                        "Surface '" + surfaceId + "' expected version " + expectedVersion + " but current version is " + snap.getVersion());
                conflict.put("surfaceId", surfaceId);
                conflict.put("expectedVersion", expectedVersion);
                conflict.put("currentVersion", Long.valueOf(snap.getVersion()));
                return new Response(409, "Conflict", conflict);
            }

            Map<String, Object> res = bridge.handleAction(body);
            boolean ok = Boolean.TRUE.equals(res.get("ok"));
            res.put("handled", Boolean.valueOf(ok));
            res.put("idempotentReplay", Boolean.FALSE);
            res.put("autoApproved", Boolean.FALSE);
            if (idempotencyKey != null) {
                res.put("idempotencyKey", idempotencyKey);
            }
            A2uiSurfaceSnapshot updatedSnap = surfaceId == null ? null : dispatcher.getSurface(surfaceId);
            if (updatedSnap != null) {
                res.put("currentVersion", Long.valueOf(updatedSnap.getVersion()));
                res.put("surfaceVersion", Long.valueOf(updatedSnap.getVersion()));
            }
            if (!ok) {
                if (res.get("error") == null && res.get("errorMessage") != null) {
                    res.put("error", res.get("errorMessage"));
                }
                return new Response(409, "Conflict", res);
            }
            if (idempotencyKey != null) {
                dispatcher.completeIdempotencySlotWithPayload(reservation, surfaceId, idempotencyKey, actionName, res);
                slotCompleted = true;
            }
            return new Response(200, "OK", res);
        } catch (IllegalArgumentException ex) {
            return error(400, "Bad Request", "INVALID_A2UI_ACTION", ex.getMessage());
        } finally {
            if (reservation != null && !slotCompleted) {
                dispatcher.releaseIdempotencySlotOnFailure(reservation);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> enrichSurfacesWithVersion(Map<String, Object> payload,
                                                                 A2uiSessionDispatcher dispatcher) {
        if (payload == null || dispatcher == null) {
            return payload;
        }
        Object rawSurfaces = payload.get("surfaces");
        if (rawSurfaces instanceof List) {
            for (Object entry : (List<?>) rawSurfaces) {
                if (entry instanceof Map) {
                    Map<String, Object> item = (Map<String, Object>) entry;
                    Object sid = item.get("surfaceId");
                    if (sid instanceof String) {
                        Long version = dispatcher.getSurfaceVersion((String) sid);
                        if (version != null) {
                            item.put("version", version);
                        }
                    }
                }
            }
        }
        return payload;
    }

    private static boolean isKnownComponent(TuiA2uiBridge bridge, A2uiSurfaceSnapshot snap, A2uiComponent comp) {
        if (bridge == null || comp == null || comp.getComponent() == null) {
            return false;
        }
        if (bridge.getCatalogRegistry().resolveComponent(snap.getCatalogId(), comp.getCatalogId(), comp.getComponent()) != null) {
            return true;
        }
        for (String catalogId : bridge.getCatalogRegistry().registeredCatalogIds()) {
            if (bridge.getCatalogRegistry().resolveComponent(catalogId, null, comp.getComponent()) != null) {
                return true;
            }
        }
        return false;
    }

    private static A2uiComponent findComponent(A2uiSurfaceSnapshot snap, String componentId) {
        for (A2uiComponent comp : snap.getComponents()) {
            if (comp != null && componentId.equals(comp.getId())) {
                return comp;
            }
        }
        return null;
    }

    private static String resolveIdempotencyKey(JsonNode primary, ObjectNode root) {
        String direct = extractText(primary, root, "idempotencyKey");
        if (direct != null) {
            return direct;
        }
        JsonNode ctx = primary != null && primary.has("context") ? primary.get("context") : root.get("context");
        if (ctx != null && ctx.isObject() && ctx.has("idempotencyKey") && ctx.get("idempotencyKey").isTextual()) {
            return trimToNull(ctx.get("idempotencyKey").asText());
        }
        return null;
    }

    private static boolean hasField(JsonNode primary, ObjectNode root, String field) {
        return (primary != null && primary.has(field)) || (root != null && root.has(field));
    }

    private static String extractText(JsonNode primary, ObjectNode root, String field) {
        JsonNode node = primary != null && primary.has(field) ? primary.get(field)
                : (root != null && root.has(field) ? root.get(field) : null);
        if (node == null || !node.isTextual()) {
            return null;
        }
        return trimToNull(node.asText());
    }

    private static Long extractPositiveLong(JsonNode primary, ObjectNode root, String field) {
        JsonNode node = primary != null && primary.has(field) ? primary.get(field)
                : (root != null && root.has(field) ? root.get(field) : null);
        if (node == null || !node.isIntegralNumber()) {
            return null;
        }
        long val = node.asLong(-1L);
        return val > 0L ? Long.valueOf(val) : null;
    }

    private static Long extractContextPositiveLong(JsonNode primary, String field) {
        if (primary == null || !primary.has("context") || !primary.get("context").isObject()) {
            return null;
        }
        JsonNode node = primary.get("context").get(field);
        if (node == null || !node.isIntegralNumber()) {
            return null;
        }
        long val = node.asLong(-1L);
        return val > 0L ? Long.valueOf(val) : null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Map<String, Object> errorPayload(String errorCode, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("handled", Boolean.FALSE);
        out.put("idempotentReplay", Boolean.FALSE);
        out.put("autoApproved", Boolean.FALSE);
        if (errorCode != null) {
            out.put("errorCode", errorCode);
        }
        out.put("error", message == null ? errorCode : message);
        out.put("errorMessage", message == null ? errorCode : message);
        return out;
    }

    private static Response error(int status, String statusText, String errorCode, String message) {
        return new Response(status, statusText, errorPayload(errorCode, message == null ? statusText : message));
    }
}
