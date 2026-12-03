package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Authorized HTTP route handler for {@code /a2ui/*} endpoints inside {@link Ai4jHttpDaemonServer}.
 *
 * <p>Always invoked strictly after {@code Ai4jHttpDaemonServer.isAuthorized(...)} (D2).</p>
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
            return error(503, "Service Unavailable", "A2UI bridge is not initialized");
        }
        if ("GET".equals(method) && "/a2ui/surfaces".equals(path)) {
            return new Response(200, "OK", bridge.listSurfacesPayload());
        }
        if ("GET".equals(method) && "/a2ui/prompt".equals(path)) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("enabled", Boolean.valueOf(bridge.isEnabled()));
            out.put("prompt", bridge.isEnabled() ? bridge.buildStaticExpressPrompt() : "");
            return new Response(200, "OK", out);
        }
        if ("POST".equals(method) && "/a2ui/action".equals(path)) {
            try {
                Map<String, Object> res = bridge.handleAction(body);
                boolean ok = Boolean.TRUE.equals(res.get("ok"));
                if (!ok && res.get("error") == null && res.get("errorMessage") != null) {
                    res.put("error", res.get("errorMessage"));
                }
                return new Response(ok ? 200 : 409, ok ? "OK" : "Conflict", res);
            } catch (IllegalArgumentException ex) {
                return error(400, "Bad Request", ex.getMessage());
            }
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
                return error(400, "Bad Request", ex.getMessage());
            }
        }
        return error(404, "Not Found", "Unknown A2UI endpoint: " + path);
    }

    private static Response error(int status, String statusText, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("error", message == null ? statusText : message);
        return new Response(status, statusText, out);
    }
}
