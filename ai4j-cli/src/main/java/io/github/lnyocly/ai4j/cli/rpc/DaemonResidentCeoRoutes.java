package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoAction;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoAuthorizationDecision;
import io.github.lnyocly.ai4j.ambient.ceo.ResidentCeoProposal;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Owner-only HTTP routes for a project-isolated Resident CEO
 * ({@code /harness/resident-ceo/*}): profile read/update, manual session reset with deterministic
 * cold-start summary, pending Tier 1 proposal listing, and approve/reject decisions.
 *
 * <p>Wired into {@link Ai4jHttpDaemonServer} via a single {@link #tryHandleHttp} dispatch hook.
 * All routes require a local owner credential; Tier 2 actions are rejected fail-closed.</p>
 */
final class DaemonResidentCeoRoutes {

    static final String PREFIX = "/harness/resident-ceo/";
    static final String PATH_PROFILE = "/harness/resident-ceo/profile";
    static final String PATH_RESET = "/harness/resident-ceo/reset";
    static final String PATH_PROPOSALS = "/harness/resident-ceo/proposals";

    private static final String ACTION_PROMOTE = "promote_and_dispatch";

    private DaemonResidentCeoRoutes() {
    }

    static boolean matches(String path) {
        return path != null && (PATH_PROFILE.equals(path)
                || PATH_RESET.equals(path)
                || PATH_PROPOSALS.equals(path)
                || path.startsWith(PATH_PROPOSALS + "/"));
    }

    static DaemonDutyRoutes.Response tryHandleHttp(String method,
                                                   String path,
                                                   Map<String, String> query,
                                                   ObjectNode body,
                                                   DaemonAuthContext authCtx,
                                                   ProjectResidentCeoService service) {
        if (!matches(path)) {
            return null;
        }
        if (authCtx == null || authCtx.getActor() == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "Authentication required");
        }
        if (!authCtx.isOwner()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    "Forbidden: Resident CEO route '" + path
                            + "' requires local owner credential (authenticated as "
                            + authCtx.getActor().resolveKind().wireValue() + ":"
                            + authCtx.getActor().getId() + ")");
        }
        if (service == null) {
            return error(503, "Service Unavailable", "RESIDENT_CEO_UNAVAILABLE",
                    "Resident CEO service unavailable");
        }
        String m = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        String ownerId = authCtx.getActor().getId();

        if (PATH_PROFILE.equals(path)) {
            if ("GET".equals(m)) {
                String projectId = queryParam(query, "projectId");
                if (projectId == null) {
                    return error(400, "Bad Request", ProjectResidentCeoService.ERROR_PROJECT_REQUIRED,
                            "projectId query parameter is required");
                }
                return ok(service.profileView(projectId, ownerId));
            }
            if ("POST".equals(m)) {
                String projectId = firstNonBlank(optStr(body, "projectId"), queryParam(query, "projectId"));
                if (projectId == null) {
                    return error(400, "Bad Request", ProjectResidentCeoService.ERROR_PROJECT_REQUIRED,
                            "projectId is required");
                }
                String policy = optStr(body, "policy");
                List<Map<String, Object>> trustedSenders = parseTrustedSenders(body);
                try {
                    return ok(service.updateProfile(projectId, ownerId, policy, trustedSenders));
                } catch (IllegalArgumentException ex) {
                    return error(400, "Bad Request", ProjectResidentCeoService.ERROR_INVALID_POLICY, ex.getMessage());
                }
            }
            return methodNotAllowed(m, path);
        }

        if (PATH_RESET.equals(path)) {
            if (!"POST".equals(m)) {
                return methodNotAllowed(m, path);
            }
            String projectId = firstNonBlank(optStr(body, "projectId"), queryParam(query, "projectId"));
            if (projectId == null) {
                return error(400, "Bad Request", ProjectResidentCeoService.ERROR_PROJECT_REQUIRED,
                        "projectId is required");
            }
            String reason = optStr(body, "reason");
            return ok(service.resetSession(projectId, ownerId, reason));
        }

        if (PATH_PROPOSALS.equals(path)) {
            if (!"GET".equals(m)) {
                return methodNotAllowed(m, path);
            }
            String projectId = firstNonBlank(queryParam(query, "projectId"), optStr(body, "projectId"));
            if (projectId == null) {
                return error(400, "Bad Request", ProjectResidentCeoService.ERROR_PROJECT_REQUIRED,
                        "projectId query parameter is required");
            }
            List<ResidentCeoProposal> proposals = service.proposals(projectId, ownerId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("proposals", proposals);
            out.put("count", Integer.valueOf(proposals.size()));
            return ok(out);
        }

        // /harness/resident-ceo/proposals/{proposalId}/approve | reject
        if (path.startsWith(PATH_PROPOSALS + "/")) {
            String rest = path.substring((PATH_PROPOSALS + "/").length());
            int slash = rest.lastIndexOf('/');
            if (slash <= 0 || slash == rest.length() - 1) {
                return error(404, "Not Found", "RESIDENT_CEO_ROUTE_NOT_FOUND", "Unknown route: " + path);
            }
            String proposalId = rest.substring(0, slash);
            String action = rest.substring(slash + 1).toLowerCase(Locale.ROOT);
            if (!"approve".equals(action) && !"reject".equals(action)) {
                return error(404, "Not Found", "RESIDENT_CEO_ROUTE_NOT_FOUND", "Unknown route: " + path);
            }
            if (!"POST".equals(m)) {
                return methodNotAllowed(m, path);
            }
            String projectId = firstNonBlank(optStr(body, "projectId"), queryParam(query, "projectId"));
            if (projectId == null) {
                return error(400, "Bad Request", ProjectResidentCeoService.ERROR_PROJECT_REQUIRED,
                        "projectId is required");
            }
            if ("approve".equals(action)) {
                String actionWire = firstNonBlank(optStr(body, "action"), ACTION_PROMOTE);
                ResidentCeoAction targetAction = ResidentCeoAction.fromWire(actionWire);
                if (targetAction != null && targetAction.isTier2()) {
                    return error(403, "Forbidden", ProjectResidentCeoService.ERROR_TIER2_FORBIDDEN,
                            "Tier 2 action '" + targetAction.wireValue()
                                    + "' is permanently denied for Resident CEO");
                }
                String targetNodeId = optStr(body, "targetNodeId");
                String agentId = optStr(body, "agentId");
                boolean trustSender = body != null && body.path("trustSender").asBoolean(false);
                try {
                    return ok(service.approveProposal(projectId, ownerId, proposalId,
                            ownerId, targetNodeId, agentId, trustSender));
                } catch (SecurityException sec) {
                    return error(403, "Forbidden", ProjectResidentCeoService.ERROR_TIER2_FORBIDDEN, sec.getMessage());
                } catch (IllegalArgumentException ex) {
                    return error(400, "Bad Request", ProjectResidentCeoService.ERROR_PROPOSAL_NOT_FOUND, ex.getMessage());
                } catch (IllegalStateException ex) {
                    return error(409, "Conflict", ProjectResidentCeoService.ERROR_PROPOSAL_DECIDED, ex.getMessage());
                }
            }
            String reason = optStr(body, "reason");
            try {
                return ok(service.rejectProposal(projectId, ownerId, proposalId, ownerId, reason));
            } catch (IllegalArgumentException ex) {
                return error(400, "Bad Request", ProjectResidentCeoService.ERROR_REASON_REQUIRED, ex.getMessage());
            } catch (IllegalStateException ex) {
                return error(409, "Conflict", ProjectResidentCeoService.ERROR_PROPOSAL_DECIDED, ex.getMessage());
            }
        }
        return error(404, "Not Found", "RESIDENT_CEO_ROUTE_NOT_FOUND", "Unknown route: " + path);
    }

    private static List<Map<String, Object>> parseTrustedSenders(ObjectNode body) {
        if (body == null || !body.has("trustedSenders") || body.get("trustedSenders").isNull()) {
            return null;
        }
        JsonNode node = body.get("trustedSenders");
        if (!node.isArray()) {
            throw new IllegalArgumentException(ProjectResidentCeoService.ERROR_INVALID_POLICY
                    + ": trustedSenders must be an array");
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < node.size(); i++) {
            JsonNode item = node.get(i);
            if (item == null || !item.isObject()) {
                continue;
            }
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("actorId", item.has("actorId") ? item.get("actorId").asText(null) : null);
            map.put("displayName", item.has("displayName") ? item.get("displayName").asText(null) : null);
            map.put("trustLevel", item.has("trustLevel") ? item.get("trustLevel").asText(null) : null);
            out.add(map);
        }
        return out;
    }

    private static DaemonDutyRoutes.Response ok(Map<String, Object> payload) {
        Map<String, Object> out = new LinkedHashMap<String, Object>(payload);
        out.put("ok", Boolean.TRUE);
        return new DaemonDutyRoutes.Response(200, "OK", out);
    }

    private static DaemonDutyRoutes.Response error(int status, String statusText, String code, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("errorCode", code);
        out.put("error", message == null ? statusText : message);
        return new DaemonDutyRoutes.Response(status, statusText, out);
    }

    private static DaemonDutyRoutes.Response methodNotAllowed(String method, String path) {
        return error(405, "Method Not Allowed", "METHOD_NOT_ALLOWED",
                "Method " + method + " not allowed for " + path);
    }

    private static String queryParam(Map<String, String> query, String key) {
        if (query == null || key == null) {
            return null;
        }
        String value = query.get(key);
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    private static String optStr(ObjectNode body, String key) {
        if (body == null || !body.has(key) || body.get(key).isNull()) {
            return null;
        }
        String raw = body.get(key).asText(null);
        return raw == null || raw.trim().isEmpty() ? null : raw.trim();
    }

    private static String firstNonBlank(String first, String second) {
        String a = first == null || first.trim().isEmpty() ? null : first.trim();
        return a != null ? a : (second == null || second.trim().isEmpty() ? null : second.trim());
    }
}
