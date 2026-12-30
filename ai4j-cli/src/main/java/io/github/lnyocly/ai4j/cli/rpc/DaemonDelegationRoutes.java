package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenRecord;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenService;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenSpec;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Daemon HTTP routes for {@link DelegatedExecutionTokenService} ({@code /harness/delegations*})
 * and centralized fail-closed route authorization enforcement for {@link Ai4jHttpDaemonServer}.
 */
final class DaemonDelegationRoutes {

    static final String PATH_DELEGATIONS = "/harness/delegations";
    static final String PATH_DELEGATIONS_REVOKE = "/harness/delegations/revoke";

    /**
     * Actions that require a verified local OWNER principal (never Agent/Worker or paired mobile device).
     */
    private static final Set<String> OWNER_ONLY_ACTIONS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "harness.center.session",
            "remote.config",
            "remote.pair.create",
            "remote.devices.revoke",
            "daemon.shutdown",
            "harness.settings.update",
            "session.setApprovalMode",
            "settings.update",
            "config.saveProvider",
            "plugins.registries",
            "plugins.install",
            "plugins.toggle",
            "plugins.reload",
            "plugins.update",
            "plugins.remove",
            "mcp.save",
            "mcp.delete",
            "mcp.toggle",
            "mcp.mode",
            "mcp.gateway.reset",
            "harness.channel.save",
            "harness.channel.remove",
            "harness.channel.test",
            "harness.ambient.update",
            "harness.ambient.tick",
            "harness.runtime.create",
            "harness.runtime.remove",
            "harness.runtime.update",
            "harness.runtime.whitelist.toggle",
            "harness.runtime.pool.policy",
            "harness.runtime.circuit.reset",
            "harness.autoclaim.configure",
            "harness.autoclaim.trigger",
            "harness.memory.policy",
            "harness.center.connectivity",
            "harness.center.purge_cache",
            "a2a.server.start",
            "a2a.server.stop",
            "fs.mkdir",
            "doctor.export",
            "files.openInApp",
            "knowledge.models.apply",
            "memory.importClaude",
            "network.proxy.update",
            "mesh.toggle",
            "mesh.a2a.route_policy",
            "mesh.mutate",
            "hub.start",
            "hub.stop",
            "hub.mutate",
            "workspaces.mutate",
            "harness.duty.status",
            "harness.duty.pause_all",
            "harness.duty.resume_all",
            "harness.duty.policy",
            "harness.duty.circuit.reset",
            "harness.runtime_instances.register",
            "harness.runtime_instances.deregister",
            "harness.peer.takeover",
            "harness.audit.export",
            "harness.audit.certificate",
            "harness.docsync.materialize",
            "harness.docsync.sync",
            "harness.docsync.conflicts.resolve",
            "harness.public_ledger.export",
            "harness.public_ledger.import"
    )));

    /**
     * Human-sovereign governance actions that NEVER permit Agent/Worker credentials even with a delegation token.
     */
    private static final Set<String> HUMAN_SOVEREIGN_ACTIONS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "harness.consent.sign",
            "harness.task.complete",
            "harness.review.submit",
            "harness.dream.proposal.adopt",
            "harness.dream.proposal.dismiss",
            "harness.lesson.promote",
            "harness.decision.reckon",
            "harness.delegation.issue",
            "harness.delegation.revoke",
            "harness.decisions.settings.update",
            "harness.decisions.providers.save",
            "harness.decisions.providers.delete",
            "harness.schedule.override_once",
            "harness.escalation.resolve_cross_channel",
            "harness.escalation.answer",
            "harness.steer",
            "session.approve",
            "plugins.asset.ticket",
            "harness.peer.takeover",
            "harness.docsync.conflicts.resolve"
    )));

    /**
     * Privileged operational actions that deny Agent/Worker by default (HTTP 403), unless the
     * request presents a valid, active, session-bound {@code X-AI4J-Delegation-Token} whose
     * closed {@code allowedActions} set explicitly contains the exact action name.
     */
    private static final Set<String> DELEGATION_GATED_ACTIONS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "harness.schedule.reconcile",
            "harness.conflict.resolve",
            "harness.ledger.rebuild",
            "harness.worktree.merge",
            "harness.task.transition",
            "harness.decision.resolve",
            "harness.schedule.create",
            "harness.schedule.toggle",
            "harness.schedule.trigger",
            "harness.schedule.pause",
            "harness.schedule.resume",
            "harness.schedule.migrate",
            "harness.schedule.stop_run",
            "harness.schedule.delete_or_pause",
            "harness.blueprint.register",
            "harness.blueprint.rollback",
            "harness.node.add",
            "harness.node.remove",
            "harness.fleet.join",
            "harness.fleet.unregister",
            "harness.host.register",
            "harness.host.heartbeat",
            "harness.host.offline",
            "harness.center.bind",
            "harness.center.unbind"
    )));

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

    private DaemonDelegationRoutes() {
    }

    static boolean isDelegationPath(String path) {
        return PATH_DELEGATIONS.equals(path) || PATH_DELEGATIONS_REVOKE.equals(path);
    }

    static Response handleHttp(String method,
                               String path,
                               Map<String, String> query,
                               ObjectNode body,
                               DaemonAuthContext authCtx,
                               HarnessControlPlaneService controlPlane,
                               LongSupplier clockEpochMs) {
        if (authCtx == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "Authentication required");
        }
        if (controlPlane == null) {
            return error(503, "Service Unavailable", "CONTROL_PLANE_UNAVAILABLE", "Control plane not initialized");
        }
        String m = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        long now = clockEpochMs == null ? System.currentTimeMillis() : clockEpochMs.getAsLong();
        DelegatedExecutionTokenService svc = controlPlane.getDelegationService();

        if (PATH_DELEGATIONS.equals(path)) {
            if ("GET".equals(m)) {
                String sessionFilter = query == null ? null : firstNonBlank(
                        query.get("runtimeSessionId"), query.get("sessionId"));
                boolean includeAll = query != null && "true".equalsIgnoreCase(query.get("includeAll"));
                List<DelegatedExecutionTokenRecord> list = includeAll
                        ? svc.listAllDelegations(sessionFilter)
                        : svc.listActiveDelegationsForSession(sessionFilter, now);
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("ok", Boolean.TRUE);
                out.put("count", Integer.valueOf(list.size()));
                out.put("delegations", HarnessJson.convert(list, Object.class));
                return new Response(200, "OK", out);
            }
            if ("POST".equals(m)) {
                if (!authCtx.isHumanOrOwner()) {
                    throw new HarnessAuthorizationException(
                            DelegatedExecutionTokenService.ERROR_ISSUER_FORBIDDEN,
                            "Only a verified human or owner credential may issue a DelegatedExecutionToken"
                    );
                }
                DelegatedExecutionTokenSpec spec = parseSpec(body, controlPlane.getScopeKey());
                DelegatedExecutionTokenRecord issued = svc.issue(spec, authCtx.getActor(), now);
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("ok", Boolean.TRUE);
                out.put("tokenId", issued.getTokenId());
                out.put("delegation", HarnessJson.convert(issued, Object.class));
                return new Response(200, "OK", out);
            }
            return error(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Method " + m + " not allowed for " + path);
        }

        if (PATH_DELEGATIONS_REVOKE.equals(path)) {
            if (!"POST".equals(m)) {
                return error(405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Method " + m + " not allowed for " + path);
            }
            if (!authCtx.isHumanOrOwner()) {
                throw new HarnessAuthorizationException(
                        DelegatedExecutionTokenService.ERROR_REVOKER_FORBIDDEN,
                        "Only a verified human or owner credential may revoke a DelegatedExecutionToken"
                );
            }
            String tokenId = optStr(body, "tokenId");
            String reason = optStr(body, "reason");
            DelegatedExecutionTokenRecord revoked = svc.revoke(tokenId, authCtx.getActor(), reason, now);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("revoked", Boolean.valueOf(revoked.isRevoked()));
            out.put("tokenId", revoked.getTokenId());
            out.put("delegation", HarnessJson.convert(revoked, Object.class));
            return new Response(200, "OK", out);
        }

        return error(404, "Not Found", "ROUTE_NOT_FOUND", "Unknown delegation route: " + m + " " + path);
    }

    /**
     * Central fail-closed RBAC &amp; {@link DelegatedExecutionTokenService} gate executed for every
     * authenticated daemon route before handler invocation.
     */
    static void enforceRouteAuthorization(DaemonAuthContext authCtx,
                                          String method,
                                          String path,
                                          ObjectNode body,
                                          HarnessControlPlaneService controlPlane,
                                          LongSupplier clockEpochMs) {
        if (authCtx == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "Authentication required");
        }
        String action = resolveCanonicalAction(method, path, body);
        if (action == null) {
            return;
        }
        if (authCtx.isOwner()) {
            return;
        }
        if (OWNER_ONLY_ACTIONS.contains(action)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    "Forbidden: action '" + action + "' requires local owner credential (authenticated as "
                            + authCtx.getActor().resolveKind().wireValue() + ":" + authCtx.getActor().getId() + ")"
            );
        }
        if (authCtx.isMobileDevice()) {
            return;
        }
        // Scoped Agent / Worker credential
        if (HUMAN_SOVEREIGN_ACTIONS.contains(action)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    "Forbidden: human/owner-only action '" + action + "' cannot be executed by "
                            + authCtx.getActor().resolveKind().wireValue() + ":" + authCtx.getActor().getId()
            );
        }
        boolean requiresDelegation = DELEGATION_GATED_ACTIONS.contains(action);
        boolean hasDelegationHeader = authCtx.hasDelegationToken();
        if (!requiresDelegation && !hasDelegationHeader) {
            return;
        }
        if (!hasDelegationHeader) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    "Forbidden: privileged action '" + action
                            + "' requires a human/owner credential or an active X-AI4J-Delegation-Token"
            );
        }
        if (controlPlane == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "Cannot verify delegation token without control plane"
            );
        }
        ObjectNode actionParams = extractActionParams(path, body);
        String bodySessionId = firstNonBlank(optStr(actionParams, "runtimeSessionId"), optStr(actionParams, "sessionId"));
        if (bodySessionId == null && actionParams != body) {
            bodySessionId = firstNonBlank(optStr(body, "runtimeSessionId"), optStr(body, "sessionId"));
        }
        String runtimeSessionId = authCtx.resolveRuntimeSessionId(bodySessionId);
        if (runtimeSessionId == null) {
            throw new HarnessAuthorizationException(
                    DelegatedExecutionTokenService.ERROR_SESSION_MISMATCH,
                    "runtimeSessionId is missing or conflicts with credential-bound session"
            );
        }
        long now = clockEpochMs == null ? System.currentTimeMillis() : clockEpochMs.getAsLong();
        controlPlane.getDelegationService().assertAuthorized(
                authCtx.getDelegationTokenId(), runtimeSessionId, action, now);
    }

    static String resolveCanonicalAction(String method, String path, ObjectNode body) {
        if (path == null) {
            return null;
        }
        String m = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        boolean mutating = !"GET".equals(m) && !"HEAD".equals(m) && !"OPTIONS".equals(m);
        String rawAction = null;
        if ("POST".equals(m) && "/rpc".equals(path)) {
            rawAction = optStr(body, "method");
        } else if ("POST".equals(m) && "/remote/config".equals(path)) {
            rawAction = "remote.config";
        } else if ("POST".equals(m) && "/remote/pair/create".equals(path)) {
            rawAction = "remote.pair.create";
        } else if ("POST".equals(m) && "/remote/devices/revoke".equals(path)) {
            rawAction = "remote.devices.revoke";
        } else if ("POST".equals(m) && "/shutdown".equals(path)) {
            rawAction = "daemon.shutdown";
        } else if ("POST".equals(m) && "/fs/mkdir".equals(path)) {
            rawAction = "fs.mkdir";
        } else if ("POST".equals(m) && "/doctor/export".equals(path)) {
            rawAction = "doctor.export";
        } else if ("POST".equals(m) && "/files/open-in-app".equals(path)) {
            rawAction = "files.openInApp";
        } else if ("POST".equals(m) && "/memory/import-claude".equals(path)) {
            rawAction = "memory.importClaude";
        } else if ("POST".equals(m) && "/knowledge/models/apply".equals(path)) {
            rawAction = "knowledge.models.apply";
        } else if ("POST".equals(m) && "/session/approve".equals(path)) {
            rawAction = "session.approve";
        } else if ("POST".equals(m) && "/session/approvalMode".equals(path)) {
            rawAction = "session.setApprovalMode";
        } else if ("POST".equals(m) && "/settings".equals(path)) {
            rawAction = "settings.update";
        } else if ("POST".equals(m) && "/config/provider".equals(path)) {
            rawAction = "config.saveProvider";
        } else if ("POST".equals(m) && "/config/provider/delete".equals(path)) {
            rawAction = "config.deleteProvider";
        } else if ("POST".equals(m) && "/plugins/registries".equals(path)) {
            rawAction = "plugins.registries";
        } else if ("POST".equals(m) && "/plugins/install".equals(path)) {
            rawAction = "plugins.install";
        } else if ("POST".equals(m) && "/plugins/toggle".equals(path)) {
            rawAction = "plugins.toggle";
        } else if ("POST".equals(m) && "/plugins/reload".equals(path)) {
            rawAction = "plugins.reload";
        } else if ("POST".equals(m) && "/plugins/update".equals(path)) {
            rawAction = "plugins.update";
        } else if ("POST".equals(m) && "/plugins/remove".equals(path)) {
            rawAction = "plugins.remove";
        } else if ("POST".equals(m) && DaemonPluginAssetTicketStore.extractAssetTicketIssuePluginId(path) != null) {
            rawAction = "plugins.asset.ticket";
        } else if ("POST".equals(m) && "/mcp/save".equals(path)) {
            rawAction = "mcp.save";
        } else if ("POST".equals(m) && "/mcp/delete".equals(path)) {
            rawAction = "mcp.delete";
        } else if ("POST".equals(m) && "/mcp/toggle".equals(path)) {
            rawAction = "mcp.toggle";
        } else if ("POST".equals(m) && "/mcp/mode".equals(path)) {
            rawAction = "mcp.mode";
        } else if ("POST".equals(m) && "/mcp/gateway/reset".equals(path)) {
            rawAction = "mcp.gateway.reset";
        } else if ("POST".equals(m) && ("/a2a/server/start".equals(path) || "/harness/a2a/server/start".equals(path))) {
            rawAction = "a2a.server.start";
        } else if ("POST".equals(m) && ("/a2a/server/stop".equals(path) || "/harness/a2a/server/stop".equals(path))) {
            rawAction = "a2a.server.stop";
        } else if (mutating && path.startsWith("/network/proxy/")) {
            rawAction = "network.proxy.update";
        } else if (mutating && path.startsWith("/mesh/")) {
            if ("/mesh/toggle".equals(path)) rawAction = "mesh.toggle";
            else if ("/mesh/install".equals(path)) rawAction = "mesh.install";
            else if ("/mesh/a2a/route-policy".equals(path)) rawAction = "mesh.a2a.route_policy";
            else rawAction = "mesh.mutate";
        } else if (mutating && path.startsWith("/hub/")) {
            if ("/hub/start".equals(path)) rawAction = "hub.start";
            else if ("/hub/stop".equals(path)) rawAction = "hub.stop";
            else rawAction = "hub.mutate";
        } else if (mutating && path.startsWith("/workspaces/")) {
            rawAction = "workspaces.mutate";
        } else if ("POST".equals(m) && PATH_DELEGATIONS.equals(path)) {
            rawAction = "harness.delegation.issue";
        } else if ("POST".equals(m) && PATH_DELEGATIONS_REVOKE.equals(path)) {
            rawAction = "harness.delegation.revoke";
        } else if ("GET".equals(m) && DaemonDutyRoutes.PATH_DUTY_STATUS.equals(path)) {
            rawAction = "harness.duty.status";
        } else if ("POST".equals(m) && DaemonDutyRoutes.PATH_DUTY_PAUSE_ALL.equals(path)) {
            rawAction = "harness.duty.pause_all";
        } else if ("POST".equals(m) && DaemonDutyRoutes.PATH_DUTY_RESUME_ALL.equals(path)) {
            rawAction = "harness.duty.resume_all";
        } else if ("POST".equals(m) && DaemonDutyRoutes.PATH_DUTY_POLICY.equals(path)) {
            rawAction = "harness.duty.policy";
        } else if ("POST".equals(m) && DaemonDutyRoutes.PATH_DUTY_CIRCUIT_RESET.equals(path)) {
            rawAction = "harness.duty.circuit.reset";
        } else if ("POST".equals(m) && "/harness/conflict/resolve".equals(path)) {
            rawAction = "harness.conflict.resolve";
        } else if ("POST".equals(m) && "/harness/evidence/record".equals(path)) {
            rawAction = "harness.evidence.record";
        } else if ("POST".equals(m) && "/harness/decisions/settings/update".equals(path)) {
            rawAction = "harness.decisions.settings.update";
        } else if ("POST".equals(m) && "/harness/decisions/providers/save".equals(path)) {
            rawAction = "harness.decisions.providers.save";
        } else if ("POST".equals(m) && "/harness/decisions/providers/delete".equals(path)) {
            rawAction = "harness.decisions.providers.delete";
        } else if ("POST".equals(m) && "/harness/host/register".equals(path)) {
            rawAction = "harness.host.register";
        } else if ("POST".equals(m) && "/harness/host/heartbeat".equals(path)) {
            rawAction = "harness.host.heartbeat";
        } else if ("POST".equals(m) && "/harness/host/offline".equals(path)) {
            rawAction = "harness.host.offline";
        } else if ("POST".equals(m) && "/harness/center/connectivity".equals(path)) {
            rawAction = "harness.center.connectivity";
        } else if ("/harness/center/session".equals(path) || "/harness/center/session/request".equals(path)) {
            rawAction = "harness.center.session";
        } else if ("POST".equals(m) && ("/harness/center/edge/attach".equals(path) || "/harness/center/edge/detach".equals(path))) {
            rawAction = "harness.center.edge";
        } else if ("POST".equals(m) && "/harness/center/bindings/bind".equals(path)) {
            rawAction = "harness.center.bind";
        } else if ("POST".equals(m) && "/harness/center/bindings/unbind".equals(path)) {
            rawAction = "harness.center.unbind";
        } else if ("POST".equals(m) && "/harness/center/bindings/purge-cache".equals(path)) {
            rawAction = "harness.center.purge_cache";
        } else if ("POST".equals(m) && "/harness/center/sso/start".equals(path)) {
            rawAction = "harness.center.sso.start";
        } else if ("POST".equals(m) && "/harness/schedules".equals(path)) {
            rawAction = "harness.schedule.create";
        } else if ("POST".equals(m) && path.startsWith("/harness/schedules/")) {
            if (path.endsWith("/reconcile")) rawAction = "harness.schedule.reconcile";
            else if (path.endsWith("/migrate")) rawAction = "harness.schedule.migrate";
            else if (path.endsWith("/pause")) rawAction = "harness.schedule.pause";
            else if (path.endsWith("/resume")) rawAction = "harness.schedule.resume";
            else if (path.endsWith("/stop-run")) rawAction = "harness.schedule.stop_run";
        } else if (path.startsWith("/harness/")) {
            rawAction = DaemonNativeHaRoutes.resolveCanonicalAction(m, path, body);
            if (rawAction == null && "POST".equals(m)) {
                rawAction = Ai4jHttpDaemonServer.mapHarnessPostPathToRpc(path);
            }
        }
        return refineSubOperationAction(canonicalizeActionAlias(rawAction), path, body);
    }

    private static String canonicalizeActionAlias(String rawAction) {
        if (rawAction == null) {
            return null;
        }
        if ("shutdown".equals(rawAction)) {
            return "daemon.shutdown";
        }
        if ("harness.a2a.server.start".equals(rawAction)) {
            return "a2a.server.start";
        }
        if ("harness.a2a.server.stop".equals(rawAction)) {
            return "a2a.server.stop";
        }
        return rawAction;
    }

    private static String refineSubOperationAction(String rawAction, String path, ObjectNode body) {
        if (rawAction == null) {
            return null;
        }
        if ("harness.schedule.override_once".equals(rawAction)) {
            ObjectNode params = extractActionParams(path, body);
            String mode = optStr(params, "mode");
            // Only runtime-invoked single-use consumption is allowed for Agent/Worker;
            // absent mode, "grant", or any other value fails closed as human-sovereign.
            if ("consume".equalsIgnoreCase(mode)) {
                return "harness.schedule.override_consume";
            }
            return "harness.schedule.override_once";
        }
        if ("harness.escalation.resolve_cross_channel".equals(rawAction)) {
            ObjectNode params = extractActionParams(path, body);
            String op = optStr(params, "op");
            // Only read-only list or agent-initiated register/seed are non-sovereign;
            // absent op, "resolve", or any other value fails closed as human-sovereign.
            if ("list".equalsIgnoreCase(op) || "register".equalsIgnoreCase(op) || "seed".equalsIgnoreCase(op)) {
                return "harness.escalation.read_or_register";
            }
            return "harness.escalation.resolve_cross_channel";
        }
        return rawAction;
    }

    private static ObjectNode extractActionParams(String path, ObjectNode body) {
        if ("/rpc".equals(path)) {
            return body == null ? null : CliJson.getObject(body, "params");
        }
        return body;
    }

    static int mapAuthErrorStatus(Throwable ex) {
        if (ex instanceof HarnessAuthorizationException) {
            String code = ((HarnessAuthorizationException) ex).getErrorCode();
            if (HarnessAuthorizationException.ERROR_UNAUTHENTICATED.equals(code)
                    || HarnessAuthorizationException.ERROR_INVALID_CREDENTIALS.equals(code)
                    || HarnessAuthorizationException.ERROR_INVALID_TOKEN.equals(code)) {
                return 401;
            }
            return 403;
        }
        if (ex instanceof io.github.lnyocly.ai4j.harness.HarnessValidationException) {
            String code = ((io.github.lnyocly.ai4j.harness.HarnessValidationException) ex).getErrorCode();
            if (io.github.lnyocly.ai4j.harness.fleet.FleetCenterService.ERROR_UNAUTHORIZED.equals(code)) {
                return 401;
            }
            if (io.github.lnyocly.ai4j.harness.GovernanceReviewService.ERROR_CONSENT_AGENT_FORBIDDEN.equals(code)
                    || DelegatedExecutionTokenService.ERROR_ISSUER_FORBIDDEN.equals(code)
                    || DelegatedExecutionTokenService.ERROR_REVOKER_FORBIDDEN.equals(code)
                    || DelegatedExecutionTokenService.ERROR_ACTION_DENIED.equals(code)
                    || DelegatedExecutionTokenService.ERROR_SESSION_MISMATCH.equals(code)
                    || DelegatedExecutionTokenService.ERROR_TOKEN_EXPIRED.equals(code)
                    || DelegatedExecutionTokenService.ERROR_TOKEN_REVOKED.equals(code)) {
                return 403;
            }
        }
        return 400;
    }

    private static DelegatedExecutionTokenSpec parseSpec(ObjectNode body, String defaultScopeKey) {
        if (body == null) {
            throw new IllegalArgumentException("JSON body is required to issue a DelegatedExecutionToken");
        }
        Set<String> actions = new LinkedHashSet<String>();
        JsonNode actionsNode = body.get("allowedActions");
        if (actionsNode != null && actionsNode.isArray()) {
            ArrayNode arr = (ArrayNode) actionsNode;
            for (int i = 0; i < arr.size(); i++) {
                String a = trimToNull(arr.get(i) == null || arr.get(i).isNull() ? null : arr.get(i).asText());
                if (a != null) {
                    actions.add(a);
                }
            }
        }
        long expiresAt = body.has("expiresAtEpochMs") && body.get("expiresAtEpochMs").isNumber()
                ? body.get("expiresAtEpochMs").asLong(0L) : 0L;
        long ttlMillis = body.has("ttlMillis") && body.get("ttlMillis").isNumber()
                ? body.get("ttlMillis").asLong(0L) : 0L;
        if (ttlMillis <= 0L && body.has("ttlSeconds") && body.get("ttlSeconds").isNumber()) {
            ttlMillis = body.get("ttlSeconds").asLong(0L) * 1000L;
        }
        return DelegatedExecutionTokenSpec.builder()
                .tokenId(optStr(body, "tokenId"))
                .scopeKey(firstNonBlank(optStr(body, "scopeKey"), defaultScopeKey))
                .taskId(optStr(body, "taskId"))
                .executionId(optStr(body, "executionId"))
                .runtimeSessionId(firstNonBlank(optStr(body, "runtimeSessionId"), optStr(body, "sessionId")))
                .allowedActions(actions)
                .expiresAtEpochMs(expiresAt)
                .ttlMillis(ttlMillis)
                .idempotencyKey(optStr(body, "idempotencyKey"))
                .rationale(optStr(body, "rationale"))
                .build();
    }

    private static Response error(int status, String statusText, String code, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("errorCode", code);
        out.put("error", message == null ? statusText : message);
        return new Response(status, statusText, out);
    }

    private static String optStr(ObjectNode body, String key) {
        if (body == null || !body.has(key) || body.get(key).isNull()) {
            return null;
        }
        return trimToNull(CliJson.getString(body, key));
    }

    private static String firstNonBlank(String a, String b) {
        String ca = trimToNull(a);
        return ca != null ? ca : trimToNull(b);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
