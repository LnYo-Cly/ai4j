package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.Closeable;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Authorized same-origin HTTP routes for controlled {@code da session} live viewing and
 * human takeover, mounted under {@code /harness/da-sessions} (also reachable via the
 * {@code /api} prefix because the daemon strips it before dispatch).
 *
 * <p>All routes run strictly after daemon Bearer authentication. Mutating POST routes
 * additionally require an owner or paired mobile (human) credential; Agent/Worker
 * credentials receive HTTP 403.</p>
 */
final class HarnessDaSessionRoutes implements Closeable {

    static final String PREFIX = "/harness/da-sessions";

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

    private final DaSessionProcessManager manager;

    HarnessDaSessionRoutes(DaSessionProcessManager manager) {
        if (manager == null) {
            throw new IllegalArgumentException("manager must not be null");
        }
        this.manager = manager;
    }

    DaSessionProcessManager getManager() {
        return manager;
    }

    Response handleHttp(String method,
                        String path,
                        Map<String, String> query,
                        ObjectNode body,
                        Path workspacePath,
                        DaemonAuthContext authCtx) {
        String m = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        if (path == null || !(PREFIX.equals(path) || path.startsWith(PREFIX + "/"))) {
            return error(404, "Not Found", "ROUTE_NOT_FOUND", "Unknown da session route: " + m + " " + path);
        }
        boolean mutating = !"GET".equals(m) && !"HEAD".equals(m) && !"OPTIONS".equals(m);
        if (mutating && authCtx != null && !authCtx.isHumanOrOwner()) {
            return error(403, "Forbidden", "HUMAN_CREDENTIAL_REQUIRED",
                    "DA session takeover actions require an owner or paired mobile credential");
        }
        try {
            String rest = path.length() <= PREFIX.length() ? "" : path.substring(PREFIX.length() + 1);
            if (rest.isEmpty() || "/".equals(rest)) {
                if (!"GET".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return ok(manager.listSessions(workspacePath));
            }
            String[] parts = rest.split("/");
            String sessionId = DaSessionBridgeSupport.validateSessionId(parts[0]);
            if (parts.length == 1) {
                if (!"GET".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return ok(manager.status(workspacePath, sessionId));
            }
            if (parts.length == 3 && "bridge".equals(parts[1])) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                if ("start".equals(parts[2])) {
                    return ok(manager.startBridge(workspacePath, sessionId,
                            booleanParam(body, false, "privacy_mode", "privacyMode"),
                            booleanParam(body, false, "suppress_recording", "suppressRecording")));
                }
                if ("stop".equals(parts[2])) {
                    return ok(manager.stopBridge(workspacePath, sessionId));
                }
                return error(404, "Not Found", "ROUTE_NOT_FOUND",
                        "Unknown da session bridge action: " + parts[2]);
            }
            if (parts.length != 2) {
                return error(404, "Not Found", "ROUTE_NOT_FOUND", "Unknown da session route: " + m + " " + path);
            }
            String action = parts[1];
            if ("status".equals(action)) {
                if (!"GET".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return ok(manager.status(workspacePath, sessionId));
            }
            if ("preview".equals(action)) {
                if (!"GET".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return ok(manager.preview(workspacePath, sessionId));
            }
            if ("frame".equals(action)) {
                if (!"GET".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return ok(manager.frame(workspacePath, sessionId));
            }
            if ("input".equals(action)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                ObjectNode event = extractInputEvent(body);
                return ok(manager.forwardInput(workspacePath, sessionId, event));
            }
            if ("pause".equals(action)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return ok(manager.pause(workspacePath, sessionId,
                        optionalBooleanParam(body, "privacy_mode", "privacyMode"),
                        optionalBooleanParam(body, "suppress_recording", "suppressRecording")));
            }
            if ("resume".equals(action)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                return ok(manager.resume(workspacePath, sessionId,
                        optionalBooleanParam(body, "privacy_mode", "privacyMode"),
                        optionalBooleanParam(body, "suppress_recording", "suppressRecording")));
            }
            if ("export".equals(action)) {
                if (!"POST".equals(m)) {
                    return methodNotAllowed(m, path);
                }
                String exportPath = firstString(body, "path", "output", "outPath", "out_path");
                boolean overwrite = booleanParam(body, false, "overwrite");
                return ok(manager.exportSession(workspacePath, sessionId, exportPath, overwrite));
            }
            return error(404, "Not Found", "ROUTE_NOT_FOUND", "Unknown da session action: " + action);
        } catch (DaSessionException ex) {
            return error(ex.status, reason(ex.status), ex.errorCode, ex.getMessage());
        } catch (IllegalArgumentException ex) {
            return error(400, "Bad Request", "INVALID_REQUEST",
                    DaSessionBridgeSupport.safeMessage(ex));
        } catch (RuntimeException ex) {
            return error(500, "Internal Server Error", "INTERNAL_ERROR",
                    DaSessionBridgeSupport.safeMessage(ex));
        }
    }

    private static ObjectNode extractInputEvent(ObjectNode body) {
        if (body == null) {
            throw new DaSessionException(400, "INVALID_INPUT_EVENT", "Input event body is required");
        }
        JsonNode wrapped = body.get("event");
        if (wrapped != null && wrapped.isObject()) {
            return (ObjectNode) wrapped;
        }
        return body;
    }

    private static String firstString(ObjectNode body, String... keys) {
        if (body == null) {
            return null;
        }
        for (String key : keys) {
            JsonNode node = body.get(key);
            if (node != null && !node.isNull() && node.isValueNode()) {
                String text = node.asText();
                if (text != null && !text.trim().isEmpty()) {
                    return text.trim();
                }
            }
        }
        return null;
    }

    private static Boolean optionalBooleanParam(ObjectNode body, String... keys) {
        if (body == null) {
            return null;
        }
        for (String key : keys) {
            JsonNode node = body.get(key);
            if (node == null || node.isNull()) {
                continue;
            }
            if (node.isBoolean()) {
                return Boolean.valueOf(node.asBoolean());
            }
            if (node.isTextual()) {
                String text = node.asText().trim().toLowerCase(Locale.ROOT);
                if ("true".equals(text) || "1".equals(text) || "yes".equals(text)) {
                    return Boolean.TRUE;
                }
                if ("false".equals(text) || "0".equals(text) || "no".equals(text)) {
                    return Boolean.FALSE;
                }
            }
            if (node.isNumber()) {
                return Boolean.valueOf(node.asInt() != 0);
            }
            throw new DaSessionException(400, "INVALID_REQUEST", "Invalid boolean for `" + key + "`");
        }
        return null;
    }

    private static boolean booleanParam(ObjectNode body, boolean defaultValue, String... keys) {
        Boolean value = optionalBooleanParam(body, keys);
        return value == null ? defaultValue : value.booleanValue();
    }

    private static Response ok(Map<String, Object> payload) {
        return new Response(200, "OK", payload);
    }

    private static Response methodNotAllowed(String method, String path) {
        return error(405, "Method Not Allowed", "METHOD_NOT_ALLOWED",
                "Method " + method + " not allowed for " + path);
    }

    private static Response error(int status, String statusText, String code, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("errorCode", code == null ? "ERROR" : code);
        out.put("error", message == null || message.trim().isEmpty() ? statusText : message);
        return new Response(status, statusText, out);
    }

    private static String reason(int status) {
        if (status == 400) {
            return "Bad Request";
        }
        if (status == 401) {
            return "Unauthorized";
        }
        if (status == 403) {
            return "Forbidden";
        }
        if (status == 404) {
            return "Not Found";
        }
        if (status == 405) {
            return "Method Not Allowed";
        }
        if (status == 409) {
            return "Conflict";
        }
        if (status == 413) {
            return "Payload Too Large";
        }
        if (status == 502) {
            return "Bad Gateway";
        }
        if (status == 503) {
            return "Service Unavailable";
        }
        if (status == 504) {
            return "Gateway Timeout";
        }
        return status >= 500 ? "Internal Server Error" : "Error";
    }

    @Override
    public void close() {
        manager.close();
    }
}
