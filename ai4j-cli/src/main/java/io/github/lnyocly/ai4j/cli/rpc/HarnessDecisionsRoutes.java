package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.harness.HarnessActor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Authorized HTTP and RPC route router for {@code /harness/decisions/*} and
 * {@code harness.decisions.*} endpoints.
 *
 * <p>Always invoked strictly after {@code Ai4jHttpDaemonServer.isAuthorized(...)} so
 * every Decisions endpoint enforces Daemon Bearer Token authentication.</p>
 */
final class HarnessDecisionsRoutes {

    static final String PATH_PROVIDERS = "/harness/decisions/providers";
    static final String PATH_PROVIDERS_SAVE = "/harness/decisions/providers/save";
    static final String PATH_PROVIDERS_DELETE = "/harness/decisions/providers/delete";
    static final String PATH_PROVIDERS_PROBE = "/harness/decisions/providers/probe";
    static final String PATH_SETTINGS = "/harness/decisions/settings";
    static final String PATH_SETTINGS_UPDATE = "/harness/decisions/settings/update";
    static final String PATH_POINTS = "/harness/decisions/points";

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

    private HarnessDecisionsRoutes() {
    }

    static Response handleHttp(String method,
                               String path,
                               ObjectNode body,
                               HarnessDecisionsRuntimeService runtime) {
        if (runtime == null) {
            return error(503, "Service Unavailable", "Harness decisions runtime is not initialized");
        }
        String rpcMethod = mapHttpToRpc(method, path);
        if (rpcMethod == null) {
            if (isKnownPath(path)) {
                return error(405, "Method Not Allowed", "Method " + method + " not allowed for " + path);
            }
            return error(404, "Not Found", "Unknown harness decisions route: " + method + " " + path);
        }
        return new Response(200, "OK", handleRpc(rpcMethod, body, runtime));
    }

    static Map<String, Object> handleRpc(String method,
                                         ObjectNode params,
                                         HarnessDecisionsRuntimeService runtime) {
        if (runtime == null) {
            throw new IllegalStateException("Harness decisions runtime is not initialized");
        }
        HarnessActor actor = DaemonAuthContext.resolveCurrentActor(HarnessActor.owner("owner"));
        if ("harness.decisions.providers.list".equals(method)) {
            return runtime.listProvidersPayload();
        }
        if ("harness.decisions.providers.save".equals(method)) {
            return runtime.saveProvider(params, actor);
        }
        if ("harness.decisions.providers.delete".equals(method)) {
            return runtime.deleteProvider(params, actor);
        }
        if ("harness.decisions.providers.probe".equals(method)) {
            return runtime.probeProvider(params, actor);
        }
        if ("harness.decisions.settings.get".equals(method)) {
            return runtime.getSettingsPayload();
        }
        if ("harness.decisions.settings.update".equals(method)) {
            return runtime.updateSettings(params, actor);
        }
        if ("harness.decisions.points.list".equals(method)) {
            return runtime.listPointsPayload();
        }
        throw new IllegalArgumentException("Unsupported harness decisions method: " + method);
    }

    private static String mapHttpToRpc(String method, String path) {
        if ("GET".equals(method)) {
            if (PATH_PROVIDERS.equals(path)) {
                return "harness.decisions.providers.list";
            }
            if (PATH_SETTINGS.equals(path)) {
                return "harness.decisions.settings.get";
            }
            if (PATH_POINTS.equals(path)) {
                return "harness.decisions.points.list";
            }
            return null;
        }
        if ("POST".equals(method)) {
            if (PATH_PROVIDERS_SAVE.equals(path)) {
                return "harness.decisions.providers.save";
            }
            if (PATH_PROVIDERS_DELETE.equals(path)) {
                return "harness.decisions.providers.delete";
            }
            if (PATH_PROVIDERS_PROBE.equals(path)) {
                return "harness.decisions.providers.probe";
            }
            if (PATH_SETTINGS_UPDATE.equals(path)) {
                return "harness.decisions.settings.update";
            }
            return null;
        }
        return null;
    }

    private static boolean isKnownPath(String path) {
        return PATH_PROVIDERS.equals(path)
                || PATH_PROVIDERS_SAVE.equals(path)
                || PATH_PROVIDERS_DELETE.equals(path)
                || PATH_PROVIDERS_PROBE.equals(path)
                || PATH_SETTINGS.equals(path)
                || PATH_SETTINGS_UPDATE.equals(path)
                || PATH_POINTS.equals(path);
    }

    private static Response error(int status, String statusText, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("error", message == null ? statusText : message);
        return new Response(status, statusText, out);
    }
}
