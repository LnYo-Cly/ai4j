package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Hub collaboration protocol calls layered on {@link FleetEdgeCenterClients.HttpControlPlaneEdgeClient}:
 * downlink control pull/ack receipts, runtime reports, liveness, escalations and the
 * {@code /edge/report} fallback for outbox progress/evidence delivery.
 */
final class FleetEdgeHttpOperations {

    private FleetEdgeHttpOperations() {
    }

    static Map<String, Object> pullControl(FleetEdgeCenterClients.HttpControlPlaneEdgeClient client,
                                           String nodeId, String executionId, int protocolVersion) throws Exception {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("nodeId", nodeId);
        if (executionId != null && !executionId.trim().isEmpty()) {
            body.put("executionId", executionId.trim());
        }
        JsonNode parsed = client.postProtocolJson("/edge/control", body, null, protocolVersion);
        return toMap(parsed);
    }

    static Map<String, Object> heartbeatWithResponse(FleetEdgeCenterClients.HttpControlPlaneEdgeClient client,
                                                     String nodeId, String executionId, String leaseId,
                                                     long fencingToken, long leaseDurationMs,
                                                     int protocolVersion) throws Exception {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("nodeId", nodeId);
        body.put("executionId", executionId);
        body.put("leaseId", leaseId);
        body.put("fencingToken", Long.valueOf(fencingToken));
        body.put("leaseDurationMillis", Long.valueOf(leaseDurationMs));
        JsonNode parsed = client.postProtocolJson("/edge/heartbeat", body, null, protocolVersion);
        return toMap(parsed);
    }

    static void acknowledgeControl(FleetEdgeCenterClients.HttpControlPlaneEdgeClient client,
                                   String nodeId, String directiveId, String kind, String status,
                                   String reason, int step, String executionId, String idempotencyKey,
                                   int protocolVersion) throws Exception {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("nodeId", nodeId);
        body.put("directiveId", directiveId);
        body.put("kind", kind);
        body.put("status", status);
        if (reason != null) body.put("reason", reason);
        body.put("step", Integer.valueOf(step));
        if (executionId != null) body.put("executionId", executionId);
        if (idempotencyKey != null) body.put("idempotencyKey", idempotencyKey);
        client.postProtocolJson("/edge/control/ack", body, idempotencyKey, protocolVersion);
    }

    static Map<String, Object> reportRuntime(FleetEdgeCenterClients.HttpControlPlaneEdgeClient client,
                                             String nodeId, String idempotencyKey, String executionId,
                                             long leaseEpoch, String leaseId, String kind, String message,
                                             Map<String, Object> metadata, int protocolVersion) throws Exception {
        Map<String, Object> safeMeta = metadata == null
                ? new LinkedHashMap<String, Object>()
                : new LinkedHashMap<String, Object>(EdgeZeroCredentialGuard.sanitizeForUpload(metadata));
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("idempotencyKey", idempotencyKey);
        body.put("nodeId", nodeId);
        body.put("executionId", executionId);
        body.put("leaseEpoch", Long.valueOf(Math.max(0L, leaseEpoch)));
        body.put("fencingToken", Long.valueOf(Math.max(0L, leaseEpoch)));
        if (leaseId != null && !leaseId.trim().isEmpty()) body.put("leaseId", leaseId);
        body.put("kind", normalizeReportKind(kind));
        body.put("message", message == null || message.trim().isEmpty() ? String.valueOf(normalizeReportKind(kind)) : message);
        body.put("metadata", safeMeta);
        EdgeZeroCredentialGuard.validatePayload(body);
        JsonNode parsed = client.postProtocolJson("/edge/report", body, idempotencyKey, protocolVersion);
        Map<String, Object> out = toMap(parsed);
        if (out == null) out = new LinkedHashMap<String, Object>();
        out.put("reported", Boolean.TRUE);
        return out;
    }

    static Map<String, Object> reportLiveness(FleetEdgeCenterClients.HttpControlPlaneEdgeClient client,
                                              String nodeId, Map<String, Object> capabilities,
                                              boolean online, int protocolVersion) throws Exception {
        Map<String, Object> safeCaps = capabilities == null
                ? new LinkedHashMap<String, Object>()
                : new LinkedHashMap<String, Object>(EdgeZeroCredentialGuard.sanitizeForUpload(capabilities));
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("nodeId", nodeId);
        body.put("online", Boolean.valueOf(online));
        body.put("capabilities", safeCaps);
        EdgeZeroCredentialGuard.validatePayload(body);
        JsonNode parsed = client.postProtocolJson("/edge/liveness", body, null, protocolVersion);
        return toMap(parsed);
    }

    static String createEscalation(FleetEdgeCenterClients.HttpControlPlaneEdgeClient client,
                                   String nodeId, String idempotencyKey, Map<String, Object> payload,
                                   int protocolVersion) throws Exception {
        Map<String, Object> safe = payload == null
                ? new LinkedHashMap<String, Object>()
                : new LinkedHashMap<String, Object>(EdgeZeroCredentialGuard.sanitizeForUpload(payload));
        if (nodeId != null && !nodeId.trim().isEmpty() && !safe.containsKey("nodeId")) {
            safe.put("nodeId", nodeId);
        }
        if (idempotencyKey != null && !safe.containsKey("idempotencyKey")) {
            safe.put("idempotencyKey", idempotencyKey);
        }
        EdgeZeroCredentialGuard.validatePayload(safe);
        JsonNode parsed = client.postProtocolJson("/escalations", safe, idempotencyKey, protocolVersion);
        Map<String, Object> out = toMap(parsed);
        if (out == null) return null;
        Object id = out.get("escalationId");
        if (id == null && out.get("escalation") instanceof Map) {
            id = ((Map<?, ?>) out.get("escalation")).get("escalationId");
        }
        return id == null ? null : String.valueOf(id);
    }

    static Map<String, Object> reportProgressOrEvidence(FleetEdgeCenterClients.HttpControlPlaneEdgeClient client,
                                                        String nodeId, String idempotencyKey, String executionId,
                                                        long leaseEpoch, String sourceEventId, String entryKind,
                                                        Map<String, Object> eventPayload, int protocolVersion) throws Exception {
        Map<String, Object> safePayload = eventPayload == null
                ? new LinkedHashMap<String, Object>()
                : new LinkedHashMap<String, Object>(EdgeZeroCredentialGuard.sanitizeForUpload(eventPayload));
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("idempotencyKey", idempotencyKey);
        body.put("nodeId", nodeId);
        body.put("executionId", executionId);
        body.put("leaseEpoch", Long.valueOf(Math.max(0L, leaseEpoch)));
        body.put("fencingToken", Long.valueOf(Math.max(0L, leaseEpoch)));
        body.put("sourceEventId", sourceEventId);
        body.put("entryKind", entryKind);
        body.put("kind", entryKind);
        body.put("eventPayload", safePayload);
        body.put("payload", safePayload);
        EdgeZeroCredentialGuard.validatePayload(body);
        try {
            JsonNode parsed = client.postProtocolJson("/edge/events", body, idempotencyKey, protocolVersion);
            return toMap(parsed);
        } catch (java.io.IOException ex) {
            String msg = ex.getMessage() == null ? "" : ex.getMessage();
            if (!msg.contains("HTTP 404") && !msg.contains("HTTP 405")) {
                throw ex;
            }
            String kind = normalizeReportKind(entryKind);
            String message = firstText(safePayload.get("message"), safePayload.get("summary"),
                    safePayload.get("detail"), entryKind == null ? "progress" : entryKind);
            Map<String, Object> reportBody = new LinkedHashMap<String, Object>();
            reportBody.put("idempotencyKey", idempotencyKey);
            reportBody.put("nodeId", nodeId);
            reportBody.put("executionId", executionId);
            reportBody.put("leaseEpoch", Long.valueOf(Math.max(0L, leaseEpoch)));
            reportBody.put("fencingToken", Long.valueOf(Math.max(0L, leaseEpoch)));
            reportBody.put("sourceEventId", sourceEventId);
            reportBody.put("kind", kind);
            reportBody.put("message", message);
            reportBody.put("metadata", safePayload);
            JsonNode parsed = client.postProtocolJson("/edge/report", reportBody, idempotencyKey, protocolVersion);
            Map<String, Object> out = toMap(parsed);
            if (out == null) out = new LinkedHashMap<String, Object>();
            out.put("fallbackEndpoint", "/edge/report");
            return out;
        }
    }

    /**
     * Fetches a Hub-installed agent identity package ({@code GET {apiBase}/packages/agents/{name}})
     * so the Edge can select SDK vs local ACP runtime from Hub-dispatched {@code agent.json}
     * metadata. Returns null gracefully when the Hub does not expose the endpoint (404/405) or on
     * any non-auth transport failure; revocation statuses still surface to the caller.
     */
    static Map<String, Object> fetchAgentPackage(FleetEdgeCenterClients.HttpControlPlaneEdgeClient client,
                                                 String nodeId, String agentId, int protocolVersion) {
        if (client == null || agentId == null || agentId.trim().isEmpty()) return null;
        String encoded;
        try {
            encoded = java.net.URLEncoder.encode(agentId.trim(), "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException ex) {
            return null;
        }
        String url = client.getApiBaseUrl() + "/packages/agents/" + encoded;
        okhttp3.Request.Builder req = new okhttp3.Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json")
                .header(io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION,
                        String.valueOf(protocolVersion));
        String token = client.getCredentialToken();
        if (token != null && !token.trim().isEmpty()) {
            req.header("Authorization", "Bearer " + token.trim());
        }
        if (nodeId != null && !nodeId.trim().isEmpty()) {
            req.header(io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol.HEADER_NODE_ID, nodeId.trim());
        }
        try (okhttp3.Response resp = client.getHttpClient().newCall(req.build()).execute()) {
            okhttp3.ResponseBody body = resp.body();
            String raw = body == null ? "" : body.string();
            if (resp.code() == 404 || resp.code() == 405) {
                return null;
            }
            if (resp.code() == 401 || resp.code() == 403
                    || FleetEdgeAuthSupport.isRevocationCode(FleetEdgeAuthSupport.errorCodeOf(CliJson.parseObjectOrNull(raw)))) {
                throw new FleetEdgeAuthSupport.EdgeAuthRevokedException(
                        FleetEdgeAuthSupport.errorCodeOf(CliJson.parseObjectOrNull(raw)) == null
                                ? "AUTH_REVOKED" : FleetEdgeAuthSupport.errorCodeOf(CliJson.parseObjectOrNull(raw)),
                        "agent package lookup rejected with HTTP " + resp.code());
            }
            if (resp.code() < 200 || resp.code() >= 300) {
                return null;
            }
            JsonNode parsed = CliJson.parseObjectOrNull(raw);
            return toMap(parsed);
        } catch (FleetEdgeAuthSupport.EdgeAuthRevokedException ex) {
            throw ex;
        } catch (Exception ex) {
            return null;
        }
    }

    /** Extracts an embedded {@code agentPackage}/{@code agentManifest}/{@code runtimeKind}/{@code acpCommand} claim payload. */
    static Map<String, Object> extractEmbeddedAgentPackage(JsonNode executionNode) {
        if (executionNode == null || !executionNode.isObject()) return null;
        for (String key : new String[]{"agentPackage", "agentManifest", "identityPackage"}) {
            JsonNode pkg = executionNode.get(key);
            if (pkg != null && pkg.isObject()) {
                Map<String, Object> map = CliJson.toPlainMap(pkg);
                if (map != null && !map.isEmpty()) return map;
            } else if (pkg != null && pkg.isTextual() && !pkg.asText().trim().isEmpty()) {
                Map<String, Object> parsed = toMap(CliJson.parseObjectOrNull(pkg.asText()));
                if (!parsed.isEmpty()) return parsed;
            }
        }
        String runtimeKind = executionNode.path("runtimeKind").asText("");
        String acpCommand = executionNode.path("acpCommand").asText("");
        if (runtimeKind.trim().isEmpty() && acpCommand.trim().isEmpty()) return null;
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        if (!runtimeKind.trim().isEmpty()) meta.put("runtimeType", runtimeKind.trim());
        if (!acpCommand.trim().isEmpty()) meta.put("acpCommand", acpCommand.trim());
        Map<String, Object> wrapper = new LinkedHashMap<String, Object>();
        wrapper.put("metadata", meta);
        return wrapper;
    }

    static String normalizeReportKind(String raw) {
        if (raw != null) {
            String lower = raw.trim().toLowerCase(Locale.ROOT);
            if ("milestone".equals(lower) || "blocker".equals(lower)
                    || "question".equals(lower) || "converged".equals(lower)) {
                return lower;
            }
        }
        return "milestone";
    }

    static Map<String, Object> toMap(JsonNode parsed) {
        if (parsed == null || !parsed.isObject()) return new LinkedHashMap<String, Object>();
        Map<String, Object> map = CliJson.toPlainMap(parsed);
        return map == null ? new LinkedHashMap<String, Object>() : map;
    }

    static List<Map<String, Object>> asMapList(Object raw) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (!(raw instanceof List)) return out;
        for (Object item : (List<?>) raw) {
            if (item instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = (Map<String, Object>) item;
                out.add(m);
            }
        }
        return out;
    }

    private static String firstText(Object... values) {
        for (Object v : values) {
            if (v != null) {
                String s = String.valueOf(v).trim();
                if (!s.isEmpty()) return s;
            }
        }
        return null;
    }
}
