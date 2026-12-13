package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ActorKind;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.docsync.DocSyncGuard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Unified dispatcher and shared security/confinement helpers for Wave 3-B native Harness
 * HTTP routes ({@link DaemonProjectionRoutes}, {@link DaemonPeerAndAuditRoutes}, and
 * {@link DaemonDocSyncRoutes}).
 */
final class DaemonNativeHaRoutes {

    private static final Map<String, DocSyncGuard> WORKSPACE_DOC_SYNC_GUARDS =
            new ConcurrentHashMap<String, DocSyncGuard>();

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

    private DaemonNativeHaRoutes() {
    }

    static DocSyncGuard docSyncGuardForWorkspace(Path workspaceRoot) {
        if (workspaceRoot == null) {
            return new DocSyncGuard();
        }
        String key = workspaceRoot.toAbsolutePath().normalize().toString();
        DocSyncGuard existing = WORKSPACE_DOC_SYNC_GUARDS.get(key);
        if (existing != null) {
            return existing;
        }
        DocSyncGuard created = new DocSyncGuard();
        DocSyncGuard race = WORKSPACE_DOC_SYNC_GUARDS.putIfAbsent(key, created);
        return race != null ? race : created;
    }

    /**
     * Maps Wave 3-B privileged / human-sovereign REST endpoints to canonical RBAC action names
     * enforced centrally by {@link DaemonDelegationRoutes#enforceRouteAuthorization}.
     */
    static String resolveCanonicalAction(String method, String path, ObjectNode body) {
        if (path == null || !"POST".equals(method)) {
            return null;
        }
        if (DaemonProjectionRoutes.PATH_RUNTIME_INSTANCES_REGISTER.equals(path)) {
            return "harness.runtime_instances.register";
        }
        if (DaemonProjectionRoutes.PATH_RUNTIME_INSTANCES_DEREGISTER.equals(path)) {
            return "harness.runtime_instances.deregister";
        }
        if (DaemonProjectionRoutes.PATH_RUNTIME_INSTANCES_HEARTBEAT.equals(path)) {
            String statusRaw = firstNonBlank(optStr(body, "status"), optStr(body, "statusOverride"));
            if ("DEREGISTERED".equalsIgnoreCase(statusRaw)) {
                return "harness.runtime_instances.deregister";
            }
            return null;
        }
        if (DaemonPeerAndAuditRoutes.PATH_PEER_TAKEOVER.equals(path)) {
            return "harness.peer.takeover";
        }
        if (DaemonPeerAndAuditRoutes.PATH_AUDIT_EXPORT.equals(path)) {
            return "harness.audit.export";
        }
        if (DaemonPeerAndAuditRoutes.PATH_AUDIT_CERTIFICATE.equals(path)) {
            return "harness.audit.certificate";
        }
        if (DaemonDocSyncRoutes.PATH_DOCSYNC_MATERIALIZE.equals(path)) {
            return "harness.docsync.materialize";
        }
        if (DaemonDocSyncRoutes.PATH_DOCSYNC_SYNC.equals(path)) {
            return "harness.docsync.sync";
        }
        if (DaemonDocSyncRoutes.PATH_DOCSYNC_CONFLICTS_RESOLVE.equals(path)) {
            return "harness.docsync.conflicts.resolve";
        }
        if (DaemonDocSyncRoutes.PATH_PUBLIC_LEDGER_EXPORT.equals(path)) {
            return "harness.public_ledger.export";
        }
        if (DaemonDocSyncRoutes.PATH_PUBLIC_LEDGER_IMPORT.equals(path)) {
            return "harness.public_ledger.import";
        }
        return null;
    }

    static Response tryHandleHttp(String method,
                                  String path,
                                  Map<String, String> query,
                                  ObjectNode body,
                                  DaemonAuthContext authCtx,
                                  HarnessControlPlaneService controlPlane,
                                  LongSupplier clockEpochMs) throws IOException {
        if (path == null || !path.startsWith("/harness/")) {
            return null;
        }
        String m = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        if (DaemonProjectionRoutes.matches(m, path)) {
            requireAuthenticated(authCtx);
            return DaemonProjectionRoutes.handleHttp(m, path, query, body, authCtx, controlPlane, clockEpochMs);
        }
        if (DaemonPeerAndAuditRoutes.matches(path)) {
            requireAuthenticated(authCtx);
            return DaemonPeerAndAuditRoutes.handleHttp(m, path, query, body, authCtx, controlPlane);
        }
        if (DaemonDocSyncRoutes.matches(path)) {
            requireAuthenticated(authCtx);
            return DaemonDocSyncRoutes.handleHttp(m, path, query, body, authCtx, controlPlane);
        }
        return null;
    }

    static void requireAuthenticated(DaemonAuthContext authCtx) {
        if (authCtx == null || authCtx.getActor() == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "Authentication required"
            );
        }
    }

    static void requireOwner(DaemonAuthContext authCtx, String routeLabel) {
        requireAuthenticated(authCtx);
        if (!authCtx.isOwner()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    "Forbidden: route '" + routeLabel + "' requires local owner credential (authenticated as "
                            + authCtx.getActor().resolveKind().wireValue() + ":" + authCtx.getActor().getId() + ")"
            );
        }
    }

    static void requireHumanSovereignOwner(DaemonAuthContext authCtx, String routeLabel) {
        requireOwner(authCtx, routeLabel);
        if (!authCtx.isHumanOrOwner()) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    "Forbidden: human-sovereign route '" + routeLabel + "' requires a verified human/owner principal"
            );
        }
    }

    /**
     * Resolves a user-supplied directory or file path strictly confined within {@code workspaceRoot}.
     * Rejects NUL bytes, {@code ..} traversal segments, out-of-workspace absolute paths, and symlink escapes
     * with {@link IllegalArgumentException} (mapped to HTTP 400 Bad Request).
     */
    static Path resolveConfinedPath(Path workspaceRoot, String rawPath, Path defaultPath, String fieldName) {
        if (workspaceRoot == null) {
            throw new IllegalArgumentException("Workspace root is unavailable for " + fieldName);
        }
        Path normRoot = workspaceRoot.toAbsolutePath().normalize();
        String trimmed = trimToNull(rawPath);
        if (trimmed == null) {
            return defaultPath == null ? null : defaultPath.toAbsolutePath().normalize();
        }
        if (trimmed.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid NUL byte in " + fieldName);
        }
        String slashNorm = trimmed.replace('\\', '/');
        String[] segments = slashNorm.split("/");
        for (String seg : segments) {
            if ("..".equals(seg)) {
                throw new IllegalArgumentException(
                        "Path traversal ('..') is forbidden for " + fieldName + ": " + trimmed);
            }
        }
        Path candidate;
        try {
            candidate = Paths.get(trimmed);
        } catch (InvalidPathException ex) {
            throw new IllegalArgumentException("Malformed path for " + fieldName + ": " + trimmed, ex);
        }
        Path resolved = candidate.isAbsolute()
                ? candidate.toAbsolutePath().normalize()
                : normRoot.resolve(candidate).normalize();
        if (!resolved.startsWith(normRoot)) {
            throw new IllegalArgumentException(
                    "Path escapes workspace root for " + fieldName + ": " + trimmed);
        }
        verifyNoSymlinkEscape(normRoot, resolved, fieldName, trimmed);
        return resolved;
    }

    private static void verifyNoSymlinkEscape(Path normRoot, Path resolved, String fieldName, String rawPath) {
        if (!Files.exists(normRoot)) {
            return;
        }
        try {
            Path realRoot = normRoot.toRealPath();
            Path probe = resolved;
            while (probe != null && !Files.exists(probe)) {
                probe = probe.getParent();
            }
            if (probe != null) {
                Path realProbe = probe.toRealPath();
                if (!realProbe.startsWith(realRoot)) {
                    throw new IllegalArgumentException(
                            "Symlink path escapes workspace root for " + fieldName + ": " + rawPath);
                }
            }
        } catch (IOException ex) {
            throw new IllegalArgumentException(
                    "Failed to verify path confinement for " + fieldName + ": " + rawPath, ex);
        }
    }

    static Response ok(Map<String, Object> payload) {
        payload.put("ok", Boolean.TRUE);
        return new Response(200, "OK", payload);
    }

    static Response methodNotAllowed(String method, String path) {
        return error(405, "Method Not Allowed", "METHOD_NOT_ALLOWED",
                "Method " + method + " not allowed for " + path);
    }

    static Response error(int status, String statusText, String code, String message) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.FALSE);
        out.put("errorCode", code);
        out.put("error", message == null ? statusText : message);
        return new Response(status, statusText, out);
    }

    static String queryParam(Map<String, String> query, String key) {
        return query == null ? null : trimToNull(query.get(key));
    }

    static String optStr(ObjectNode body, String key) {
        if (body == null || !body.has(key) || body.get(key).isNull()) {
            return null;
        }
        return trimToNull(CliJson.getString(body, key));
    }

    static String optRawStr(ObjectNode body, String key) {
        if (body == null || !body.has(key) || body.get(key).isNull()) {
            return null;
        }
        JsonNode node = body.get(key);
        return node.isTextual() ? node.asText() : node.asText(null);
    }

    static Long optLongObj(ObjectNode body, String key) {
        if (body == null || !body.has(key) || body.get(key).isNull()) {
            return null;
        }
        JsonNode node = body.get(key);
        if (node.isNumber()) {
            return Long.valueOf(node.asLong());
        }
        String text = trimToNull(node.asText());
        if (text == null) {
            return null;
        }
        try {
            return Long.valueOf(Long.parseLong(text));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid numeric value for " + key + ": " + text, ex);
        }
    }

    static int optInt(ObjectNode body, String key, int defaultValue) {
        Long val = optLongObj(body, key);
        return val == null ? defaultValue : val.intValue();
    }

    static long parseQueryLong(Map<String, String> query, String key, long defaultValue) {
        String raw = queryParam(query, key);
        if (raw == null) {
            return defaultValue;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid numeric query parameter '" + key + "': " + raw, ex);
        }
    }

    static int parseQueryInt(Map<String, String> query, String key, int defaultValue) {
        String raw = queryParam(query, key);
        if (raw == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid integer query parameter '" + key + "': " + raw, ex);
        }
    }

    static List<String> optStringList(ObjectNode body, String key) {
        List<String> result = new ArrayList<String>();
        if (body == null || !body.has(key) || body.get(key).isNull()) {
            return result;
        }
        JsonNode node = body.get(key);
        if (node.isArray()) {
            ArrayNode arr = (ArrayNode) node;
            for (int i = 0; i < arr.size(); i++) {
                JsonNode item = arr.get(i);
                if (item != null && !item.isNull()) {
                    String val = trimToNull(item.asText());
                    if (val != null) {
                        result.add(val);
                    }
                }
            }
        }
        return result;
    }

    static HarnessActor parseOptionalTargetActor(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            String raw = trimToNull(node.asText());
            if (raw == null) {
                return null;
            }
            int colon = raw.indexOf(':');
            if (colon > 0 && colon < raw.length() - 1) {
                ActorKind kind = ActorKind.fromString(raw.substring(0, colon).trim());
                String id = trimToNull(raw.substring(colon + 1));
                return id == null ? null : HarnessActor.of(kind, id);
            }
            return HarnessActor.agent(raw);
        }
        if (node.isObject()) {
            String id = node.has("id") && !node.get("id").isNull() ? trimToNull(node.get("id").asText()) : null;
            if (id == null) {
                return null;
            }
            String kindStr = node.has("kind") && !node.get("kind").isNull() ? trimToNull(node.get("kind").asText()) : null;
            String displayName = node.has("displayName") && !node.get("displayName").isNull()
                    ? trimToNull(node.get("displayName").asText()) : id;
            ActorKind kind = kindStr == null ? ActorKind.AGENT : ActorKind.fromString(kindStr);
            return HarnessActor.of(kind, id, displayName);
        }
        throw new IllegalArgumentException("Invalid target actor specification");
    }

    static String firstNonBlank(String a, String b) {
        String ca = trimToNull(a);
        return ca != null ? ca : trimToNull(b);
    }

    static String firstNonBlank(String a, String b, String c) {
        String first = firstNonBlank(a, b);
        return first != null ? first : trimToNull(c);
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
