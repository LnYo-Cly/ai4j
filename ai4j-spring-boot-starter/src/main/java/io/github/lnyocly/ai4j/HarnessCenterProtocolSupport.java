package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Shared protocol constants, header extraction, extension-entity encoding, and edge
 * idempotency helpers for the Hub downlink, runtime telemetry, and shared-ledger handlers.
 */
final class HarnessCenterProtocolSupport {

    static final String ENTITY_EDGE_CANCEL = "EDGE_CANCEL";
    static final String ENTITY_EDGE_REPORT = "EDGE_REPORT";
    static final String ENTITY_NODE_CAPABILITY = "NODE_CAPABILITY";
    static final String ENTITY_TASK_DOC = "TASK_DOC";
    static final String ENTITY_SUBMISSION_GIT_METADATA = "SUBMISSION_GIT_METADATA";

    static final String ERROR_EXECUTION_NOT_FOUND = "EXECUTION_NOT_FOUND";
    static final String ERROR_DIRECTIVE_NOT_FOUND = "DIRECTIVE_NOT_FOUND";
    static final String ERROR_ESCALATION_NOT_FOUND = "ESCALATION_NOT_FOUND";
    static final String ERROR_FACT_NOT_FOUND = "FACT_NOT_FOUND";
    static final String ERROR_DECISION_NOT_FOUND = "DECISION_NOT_FOUND";
    static final String ERROR_TASK_DOC_NOT_FOUND = "TASK_DOC_NOT_FOUND";
    static final String ERROR_TASK_DOC_CONFLICT = "TASK_DOC_CONFLICT";
    static final String ERROR_CONTROL_ACK_CONFLICT = "CONTROL_ACK_CONFLICT";
    static final String ERROR_EXECUTION_ALREADY_TERMINAL = "EXECUTION_ALREADY_TERMINAL";
    static final String ERROR_LIVENESS_SUBJECT_NOT_FOUND = "LIVENESS_SUBJECT_NOT_FOUND";

    static final String STATUS_PENDING = "PENDING";
    static final String STATUS_APPLIED = "APPLIED";
    static final String STATUS_REJECTED = "REJECTED";
    static final String STATUS_CANCELLED = "CANCELLED";

    private HarnessCenterProtocolSupport() {
    }

    static String header(HttpHeaders headers, String name) {
        return headers == null || name == null ? null : headers.getFirst(name);
    }

    static String authorization(HttpHeaders headers) {
        return header(headers, HttpHeaders.AUTHORIZATION);
    }

    static String idempotencyHeader(HttpHeaders headers) {
        return header(headers, HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY);
    }

    static String tenantHeader(HttpHeaders headers) {
        return header(headers, HarnessControlPlaneProtocol.HEADER_TENANT_ID);
    }

    static String nodeIdHeader(HttpHeaders headers) {
        return header(headers, HarnessControlPlaneProtocol.HEADER_NODE_ID);
    }

    static String nodeTokenHeader(HttpHeaders headers) {
        return header(headers, HarnessControlPlaneProtocol.HEADER_NODE_TOKEN);
    }

    static String protocolHeader(HttpHeaders headers) {
        return header(headers, HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION);
    }

    static String query(Map<String, String> query, String name) {
        if (query == null || name == null) {
            return null;
        }
        String direct = query.get(name);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : query.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    static Map<String, Object> safeBody(Map<String, Object> body) {
        return body == null ? Collections.<String, Object>emptyMap() : body;
    }

    static String firstString(Map<String, Object> body, String... keys) {
        if (body == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            String value = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get(key)));
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    static String normalizeReportKind(String raw) {
        String normalized = HarnessCenterSupport.trimToNull(raw);
        if (normalized == null) {
            throw new HarnessValidationException("report kind is required (milestone|blocker|question|converged)");
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        if (!"milestone".equals(lower) && !"blocker".equals(lower)
                && !"question".equals(lower) && !"converged".equals(lower)) {
            throw new HarnessValidationException(
                    "invalid report kind '" + normalized + "'; expected milestone|blocker|question|converged");
        }
        return lower;
    }

    static String normalizeDocName(String raw) {
        String normalized = HarnessCenterSupport.trimToNull(raw);
        if (normalized == null) {
            throw new HarnessValidationException("task document name is required");
        }
        if (!"task_plan.md".equals(normalized)
                && !"progress.md".equals(normalized)
                && !"closeout.md".equals(normalized)) {
            throw new HarnessValidationException(
                    "unsupported task document '" + normalized
                            + "'; allowed: task_plan.md, progress.md, closeout.md");
        }
        return normalized;
    }

    static boolean isNotFoundCode(String code) {
        if (code == null) {
            return false;
        }
        return "NODE_NOT_FOUND".equals(code)
                || "PEER_MESSAGE_NOT_FOUND".equals(code)
                || ERROR_EXECUTION_NOT_FOUND.equals(code)
                || ERROR_DIRECTIVE_NOT_FOUND.equals(code)
                || ERROR_ESCALATION_NOT_FOUND.equals(code)
                || ERROR_FACT_NOT_FOUND.equals(code)
                || ERROR_DECISION_NOT_FOUND.equals(code)
                || ERROR_TASK_DOC_NOT_FOUND.equals(code)
                || ERROR_LIVENESS_SUBJECT_NOT_FOUND.equals(code)
                || "TASK_NOT_FOUND".equals(code)
                || "PEER_REQUEST_NOT_FOUND".equals(code);
    }

    static HarnessEntityRecord extensionEntity(HarnessIncrementalStore.WriteContext ctx,
                                               String entityType,
                                               String entityId,
                                               long version,
                                               String scopeKey,
                                               String taskId,
                                               String executionId,
                                               String refId,
                                               String status,
                                               long updatedAtEpochMs,
                                               Object payload) {
        return HarnessEntityIndex.fromExtension(
                ctx.getTenantId(), ctx.getHarnessId(), entityType, entityId, version,
                scopeKey, taskId, executionId, refId, status, updatedAtEpochMs, payload);
    }

    static <T> T decode(HarnessEntityRecord row, Class<T> type) {
        if (row == null || row.getPayloadJson() == null) {
            return null;
        }
        return HarnessJson.fromJson(row.getPayloadJson(), type);
    }

    static Map<String, Object> emptyIdempotentBody() {
        return new LinkedHashMap<String, Object>();
    }

    static ResponseEntity<Map<String, Object>> maybeIdempotentWrite(HarnessCenterSupport support,
                                                                   AuthPrincipal principal,
                                                                   String operation,
                                                                   String idempotencyKey,
                                                                   String expectedTargetId,
                                                                   HarnessCenterSupport.IdempotentAction action) {
        String key = HarnessCenterSupport.trimToNull(idempotencyKey);
        if (key != null) {
            return idempotentWrite(support, principal, operation, key, expectedTargetId, action);
        }
        boolean needEvents = support.sseHub.hasEventConsumers(principal.getTenantId());
        long seqBefore = needEvents ? support.currentHeadSeq() : -1L;
        HarnessCenterSupport.MutationResult result = action.run(principal);
        Map<String, Object> response = new LinkedHashMap<String, Object>(result.body);
        response.put("idempotentReplay", Boolean.FALSE);
        if (needEvents) {
            support.publishNewTenantEvents(principal.getTenantId(), seqBefore);
        }
        return ResponseEntity.ok(response);
    }

    static ResponseEntity<Map<String, Object>> idempotentWrite(HarnessCenterSupport support,
                                                               AuthPrincipal principal,
                                                               String operation,
                                                               String idempotencyKey,
                                                               String expectedTargetId,
                                                               HarnessCenterSupport.IdempotentAction action) {
        boolean needEvents = support.sseHub.hasEventConsumers(principal.getTenantId());
        HarnessCenterIdempotencyStore.FindWithHeadSeqResult lookup =
                support.idempotencyStore.findWithHeadSeq(
                        principal.getTenantId(), operation, idempotencyKey, needEvents);
        if (lookup.receipt != null) {
            String boundTarget = lookup.receipt.getTargetId();
            if (expectedTargetId != null && boundTarget != null && !expectedTargetId.equals(boundTarget)) {
                throw new HarnessConflictException(
                        HarnessControlPlaneProtocol.ERROR_IDEMPOTENCY_KEY_CONFLICT,
                        "Idempotency-Key already bound to " + boundTarget);
            }
            Map<String, Object> replay = HarnessCenterIdempotencyStore.decodeMapResponse(lookup.receipt);
            replay.put("idempotentReplay", Boolean.TRUE);
            return ResponseEntity.status(lookup.receipt.getStatusCode()).body(replay);
        }
        HarnessCenterSupport.MutationResult result = action.run(principal);
        Map<String, Object> response = new LinkedHashMap<String, Object>(result.body);
        response.put("idempotentReplay", Boolean.FALSE);
        support.idempotencyStore.save(principal.getTenantId(), operation, idempotencyKey,
                result.targetId, 200, response);
        if (needEvents) {
            support.publishNewTenantEvents(principal.getTenantId(), lookup.headSeq);
        }
        return ResponseEntity.ok(response);
    }

    static String actorKey(HarnessCommandGateway gateway, AuthPrincipal principal) {
        return HarnessSupport.actorKey(
                principal == null ? null : principal.toHarnessActor(),
                gateway == null ? null : gateway.getDefaultActor());
    }

    static void copyIfPresent(Map<String, Object> source, Map<String, Object> target, String... keys) {
        if (source == null || target == null || keys == null) {
            return;
        }
        for (String key : keys) {
            if (source.containsKey(key) && source.get(key) != null) {
                target.put(key, source.get(key));
            }
        }
    }

    static boolean isBlankCollection(Collection<?> values) {
        return values == null || values.isEmpty();
    }
}

