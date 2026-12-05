package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ABridgeRequest;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ABridgeResult;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerInboxQuery;
import io.github.lnyocly.ai4j.harness.peer.PeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerMessageRecord;
import io.github.lnyocly.ai4j.harness.peer.PeerMessageStatus;
import io.github.lnyocly.ai4j.harness.peer.PeerSendRequest;
import io.github.lnyocly.ai4j.harness.peer.PeerSendResult;
import org.springframework.http.ResponseEntity;

import java.math.BigInteger;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Handles same-center {@code PeerInbox} REST &amp; SSE endpoints and cross-tenant
 * {@code ai4j-a2a} bridge routes on behalf of {@link HarnessCenterController}.
 *
 * <p>Enforces strict RBAC, same-tenant recipient/sender ownership, Zero-Credential Center
 * payload hygiene, strict parameter validation (HTTP 400 on malformed inputs), and
 * {@code ai4j.harness.auto-initialize-schema=false} with zero DDL.</p>
 */
final class HarnessCenterPeerHandler {

    private static final Pattern SAFE_MESSAGE_ID = Pattern.compile("^[A-Za-z0-9._:@/-]{1,255}$");

    private final HarnessCenterSupport support;
    private final PeerInboxStore injectedPeerInboxStore;
    private final CrossTenantA2ABridgeService injectedBridgeService;
    private volatile PeerInboxStore fallbackPeerInboxStore;

    HarnessCenterPeerHandler(HarnessCenterSupport support,
                             PeerInboxStore peerInboxStore,
                             CrossTenantA2ABridgeService bridgeService) {
        this.support = support;
        this.injectedPeerInboxStore = peerInboxStore;
        this.injectedBridgeService = bridgeService;
    }

    ResponseEntity<Map<String, Object>> sendMessage(String authorization,
                                                    String idemHeader,
                                                    String tenantHeader,
                                                    final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("peer message payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        final String idempotencyKey = resolveOptionalIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String recipientActorId = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("recipientActorId")),
                HarnessCenterSupport.asString(body.get("recipient")));
        if (recipientActorId == null) {
            throw new HarnessValidationException("recipientActorId is required");
        }
        final String requestedSender = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("senderActorId")),
                HarnessCenterSupport.asString(body.get("sender")));
        final Long ttlMillis = parseOptionalStrictPositiveLong(body.get("ttlMillis"), "ttlMillis");
        final Long expiresAtEpochMs = parseOptionalStrictPositiveLong(body.get("expiresAtEpochMs"), "expiresAtEpochMs");
        final String messageBody = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("body")));
        final Map<String, Object> payloadMap = HarnessCenterSupport.asObjectMap(body.get("payload"));
        if (messageBody == null && payloadMap.isEmpty()) {
            throw new HarnessValidationException("body or non-empty payload is required");
        }

        return support.executeAsUser(authorization, requestedTenant, AuthAction.SEND_PEER_MESSAGE,
                "peer_message", recipientActorId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        String effectiveSender = requestedSender != null
                                ? requestedSender : defaultActorId(principal);
                        requireActorAccess(principal, effectiveSender, "send peer message as");

                        PeerInboxStore store = requirePeerInboxStore();
                        PeerSendResult result = store.send(PeerSendRequest.builder()
                                .senderActorId(effectiveSender)
                                .recipientActorId(recipientActorId)
                                .topic(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("topic"))))
                                .messageType(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("messageType"))))
                                .body(messageBody)
                                .payload(payloadMap)
                                .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                                .idempotencyKey(idempotencyKey)
                                .correlationId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("correlationId"))))
                                .replyToMessageId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("replyToMessageId"))))
                                .ttlMillis(ttlMillis)
                                .expiresAtEpochMs(expiresAtEpochMs)
                                .build());

                        PeerMessageRecord saved = result.getMessage();
                        if (!result.isIdempotentReplay()) {
                            support.sseHub.publishEvent(
                                    principal.getTenantId(),
                                    CrossTenantA2ABridgeService.EVENT_PEER_MESSAGE_RECEIVED,
                                    CrossTenantA2ABridgeService.ENTITY_TYPE_PEER_MESSAGE,
                                    saved.getMessageId(),
                                    0L,
                                    CrossTenantA2ABridgeService.buildPeerSsePayload(saved));
                        }
                        Map<String, Object> response = new LinkedHashMap<String, Object>();
                        response.put("message", saved);
                        response.put("messageId", saved.getMessageId());
                        response.put("tenantId", saved.getTenantId());
                        response.put("correlationId", saved.getCorrelationId());
                        response.put("status", saved.getStatus().name());
                        response.put("idempotentReplay", Boolean.valueOf(result.isIdempotentReplay()));
                        return ResponseEntity.ok(response);
                    }
                });
    }

    CursorPage<PeerMessageRecord> queryInbox(String authorization,
                                             String tenantHeader,
                                             String tenantParam,
                                             String recipient,
                                             String recipientActorId,
                                             String status,
                                             String correlationId,
                                             String includeExpiredRaw,
                                             String cursor,
                                             String limitRaw) {
        final PeerMessageStatus parsedStatus = HarnessCenterSupport.parseEnum(
                PeerMessageStatus.class, status, "peer message status");
        final boolean includeExpired = parseStrictBoolean(includeExpiredRaw, "includeExpired", false);
        final int effectiveLimit = parseStrictPageLimit(limitRaw);
        final String explicitRecipient = HarnessCenterSupport.firstNonBlank(recipient, recipientActorId);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
        final String normalizedCorrelation = HarnessCenterSupport.trimToNull(correlationId);
        final String normalizedCursor = HarnessCenterSupport.trimToNull(cursor);

        return support.executeAsUser(authorization, requestedTenant, AuthAction.READ_PEER_INBOX,
                "peer_inbox", explicitRecipient, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<CursorPage<PeerMessageRecord>>() {
                    @Override
                    public CursorPage<PeerMessageRecord> execute(AuthPrincipal principal) {
                        String targetRecipient = explicitRecipient != null
                                ? explicitRecipient : defaultActorId(principal);
                        requireActorAccess(principal, targetRecipient, "read peer inbox of");

                        PeerInboxStore store = requirePeerInboxStore();
                        return store.queryInbox(PeerInboxQuery.builder()
                                .recipientActorId(targetRecipient)
                                .status(parsedStatus)
                                .correlationId(normalizedCorrelation)
                                .includeExpired(includeExpired)
                                .cursor(normalizedCursor)
                                .limit(effectiveLimit)
                                .build());
                    }
                });
    }

    ResponseEntity<Map<String, Object>> acknowledgeMessage(String authorization,
                                                           String tenantHeader,
                                                           final String messageId,
                                                           final Map<String, Object> body) {
        final String safeMessageId = requireSafeMessageId(messageId);
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader);

        return support.executeAsUser(authorization, requestedTenant, AuthAction.ACK_PEER_MESSAGE,
                "peer_message", safeMessageId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        PeerInboxStore store = requirePeerInboxStore();
                        PeerMessageRecord existing = store.getMessage(safeMessageId);
                        if (existing == null) {
                            throw new HarnessValidationException(JdbcPeerInboxStore.ERROR_MESSAGE_NOT_FOUND,
                                    "peer message not found: " + safeMessageId);
                        }
                        requireActorAccess(principal, existing.getRecipientActorId(), "acknowledge peer message for");

                        PeerMessageRecord updated = store.acknowledge(safeMessageId, defaultActorId(principal));
                        Map<String, Object> response = new LinkedHashMap<String, Object>();
                        response.put("message", updated);
                        response.put("messageId", updated.getMessageId());
                        response.put("tenantId", updated.getTenantId());
                        response.put("status", updated.getStatus().name());
                        response.put("acknowledgedBy", updated.getAcknowledgedBy());
                        response.put("acknowledgedAtEpochMs", updated.getAcknowledgedAtEpochMs());
                        return ResponseEntity.ok(response);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> replyMessage(String authorization,
                                                     String idemHeader,
                                                     String tenantHeader,
                                                     final String replyToMessageId,
                                                     final Map<String, Object> body) {
        final String safeParentId = requireSafeMessageId(replyToMessageId);
        if (body == null) {
            throw new HarnessValidationException("peer reply payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader);
        final String idempotencyKey = resolveOptionalIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String requestedSender = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("senderActorId")),
                HarnessCenterSupport.asString(body.get("sender")));
        final Long ttlMillis = parseOptionalStrictPositiveLong(body.get("ttlMillis"), "ttlMillis");
        final Long expiresAtEpochMs = parseOptionalStrictPositiveLong(body.get("expiresAtEpochMs"), "expiresAtEpochMs");
        final String replyBody = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("body")));
        final Map<String, Object> payloadMap = HarnessCenterSupport.asObjectMap(body.get("payload"));
        if (replyBody == null && payloadMap.isEmpty()) {
            throw new HarnessValidationException("reply body or non-empty payload is required");
        }

        return support.executeAsUser(authorization, requestedTenant, AuthAction.SEND_PEER_MESSAGE,
                "peer_message", safeParentId, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        PeerInboxStore store = requirePeerInboxStore();
                        PeerMessageRecord parent = store.getMessage(safeParentId);
                        if (parent == null) {
                            throw new HarnessValidationException(JdbcPeerInboxStore.ERROR_MESSAGE_NOT_FOUND,
                                    "peer message not found: " + safeParentId);
                        }
                        requireActorAccess(principal, parent.getRecipientActorId(), "reply to peer message for");

                        String effectiveSender = requestedSender != null
                                ? requestedSender : defaultActorId(principal);
                        requireActorAccess(principal, effectiveSender, "reply as");

                        PeerSendResult result = store.reply(safeParentId, PeerSendRequest.builder()
                                .senderActorId(effectiveSender)
                                .recipientActorId(HarnessCenterSupport.firstNonBlank(
                                        HarnessCenterSupport.asString(body.get("recipientActorId")),
                                        HarnessCenterSupport.asString(body.get("recipient"))))
                                .topic(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("topic"))))
                                .messageType(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("messageType"))))
                                .body(replyBody)
                                .payload(payloadMap)
                                .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                                .idempotencyKey(idempotencyKey)
                                .correlationId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("correlationId"))))
                                .ttlMillis(ttlMillis)
                                .expiresAtEpochMs(expiresAtEpochMs)
                                .build());

                        PeerMessageRecord replyMsg = result.getMessage();
                        if (!result.isIdempotentReplay()) {
                            support.sseHub.publishEvent(
                                    principal.getTenantId(),
                                    CrossTenantA2ABridgeService.EVENT_PEER_MESSAGE_RECEIVED,
                                    CrossTenantA2ABridgeService.ENTITY_TYPE_PEER_MESSAGE,
                                    replyMsg.getMessageId(),
                                    0L,
                                    CrossTenantA2ABridgeService.buildPeerSsePayload(replyMsg));
                        }
                        Map<String, Object> response = new LinkedHashMap<String, Object>();
                        response.put("message", replyMsg);
                        response.put("messageId", replyMsg.getMessageId());
                        response.put("replyToMessageId", safeParentId);
                        response.put("correlationId", replyMsg.getCorrelationId());
                        response.put("status", replyMsg.getStatus().name());
                        response.put("idempotentReplay", Boolean.valueOf(result.isIdempotentReplay()));
                        return ResponseEntity.ok(response);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> sendCrossTenantA2A(String authorization,
                                                           String idemHeader,
                                                           String tenantHeader,
                                                           final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("cross-tenant A2A bridge payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String requestedTenant = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("sourceTenantId")), tenantHeader);
        final String idempotencyKey = resolveOptionalIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final Long ttlMillis = parseOptionalStrictPositiveLong(body.get("ttlMillis"), "ttlMillis");

        return support.executeAsUser(authorization, requestedTenant, AuthAction.BRIDGE_CROSS_TENANT_A2A,
                "a2a_bridge", HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("targetTenantId"))),
                null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<ResponseEntity<Map<String, Object>>>() {
                    @Override
                    public ResponseEntity<Map<String, Object>> execute(AuthPrincipal principal) {
                        CrossTenantA2ABridgeService bridge = requireBridgeService();
                        String requestedSender = HarnessCenterSupport.trimToNull(
                                HarnessCenterSupport.asString(body.get("sourceActorId")));
                        String effectiveSender = requestedSender != null
                                ? requestedSender : defaultActorId(principal);
                        requireActorAccess(principal, effectiveSender, "send cross-tenant A2A message as");

                        CrossTenantA2ABridgeResult result = bridge.sendOutbound(CrossTenantA2ABridgeRequest.builder()
                                .sourceTenantId(principal.getTenantId())
                                .targetTenantId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("targetTenantId"))))
                                .targetAgentEndpoint(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("targetAgentEndpoint"))))
                                .scope(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scope"))))
                                .sourceActorId(effectiveSender)
                                .targetRecipientActorId(HarnessCenterSupport.firstNonBlank(
                                        HarnessCenterSupport.asString(body.get("targetRecipientActorId")),
                                        HarnessCenterSupport.asString(body.get("recipientActorId"))))
                                .topic(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("topic"))))
                                .messageType(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("messageType"))))
                                .body(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("body"))))
                                .payload(HarnessCenterSupport.asObjectMap(body.get("payload")))
                                .idempotencyKey(idempotencyKey)
                                .correlationId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("correlationId"))))
                                .ttlMillis(ttlMillis)
                                .build());

                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("bridgeResult", result);
                        out.put("remoteMessageId", result.getRemoteMessageId());
                        out.put("correlationId", result.getCorrelationId());
                        out.put("status", result.getStatus());
                        out.put("idempotentReplay", Boolean.valueOf(result.isIdempotentReplay()));
                        return ResponseEntity.ok(out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> receiveCrossTenantA2A(String authorization,
                                                              Map<String, Object> jsonRpcBody) {
        CrossTenantA2ABridgeService bridge = requireBridgeService();
        return ResponseEntity.ok(bridge.receiveInbound(authorization, jsonRpcBody));
    }

    private void requireActorAccess(AuthPrincipal principal, String targetActorId, String verb) {
        if (isOwnActor(principal, targetActorId) || isSameTenantAdmin(principal, targetActorId)) {
            return;
        }
        throw new HarnessAuthorizationException(
                HarnessAuthorizationException.ERROR_FORBIDDEN,
                "principal '" + principal.getPrincipalId() + "' is not authorized to " + verb
                        + " '" + targetActorId + "'");
    }

    private boolean isSameTenantAdmin(AuthPrincipal principal, String targetActorId) {
        if (principal == null || principal.isWorkerNode() || support == null || support.authorizer == null) {
            return false;
        }
        AuthorizationDecision decision = support.authorizer.evaluate(AuthorizationRequest.builder()
                .principal(principal)
                .targetTenantId(principal.getTenantId())
                .action(AuthAction.MANAGE_TENANT_ROLES)
                .resourceType("peer_inbox")
                .resourceId(targetActorId)
                .build());
        return decision != null && decision.isAllowed();
    }

    private static boolean isOwnActor(AuthPrincipal principal, String actorId) {
        if (principal == null || actorId == null) {
            return false;
        }
        String candidate = actorId.trim();
        if (candidate.isEmpty()) {
            return false;
        }
        if (candidate.equals(principal.getPrincipalId())) {
            return true;
        }
        String harnessActorId = defaultActorId(principal);
        if (candidate.equals(harnessActorId)) {
            return true;
        }
        String nodeId = principal.getNodeId();
        return nodeId != null && (candidate.equals(nodeId) || candidate.equals("fleet-node:" + nodeId));
    }

    private static String defaultActorId(AuthPrincipal principal) {
        return principal.toHarnessActor().getId();
    }

    private PeerInboxStore requirePeerInboxStore() {
        if (injectedPeerInboxStore != null) {
            return injectedPeerInboxStore;
        }
        if (fallbackPeerInboxStore != null) {
            return fallbackPeerInboxStore;
        }
        if (!(support.gateway.getStore() instanceof JdbcHarnessStore)) {
            throw new HarnessValidationException(
                    "JdbcHarnessStore (DataSource) or explicit PeerInboxStore is required for PeerInbox operations");
        }
        JdbcHarnessStore jdbcStore = (JdbcHarnessStore) support.gateway.getStore();
        synchronized (this) {
            if (fallbackPeerInboxStore == null) {
                fallbackPeerInboxStore = new JdbcPeerInboxStore(
                        jdbcStore, support.properties.isAutoInitializeSchema());
            }
            return fallbackPeerInboxStore;
        }
    }

    private CrossTenantA2ABridgeService requireBridgeService() {
        if (injectedBridgeService != null) {
            return injectedBridgeService;
        }
        throw new HarnessValidationException(
                "CrossTenantA2ABridgeService is not configured (configure ai4j.harness.peer-bridge or register bean)");
    }

    private String resolveOptionalIdempotencyKey(String headerKey, String bodyKey) {
        String h = HarnessCenterSupport.trimToNull(headerKey);
        String b = HarnessCenterSupport.trimToNull(bodyKey);
        if (h == null && b == null) {
            return null;
        }
        return support.requireIdempotencyKey(h, b);
    }

    private static String requireSafeMessageId(String raw) {
        String trimmed = HarnessCenterSupport.trimToNull(raw);
        if (trimmed == null || !SAFE_MESSAGE_ID.matcher(trimmed).matches()) {
            throw new HarnessValidationException("invalid peer message id");
        }
        return trimmed;
    }

    private int parseStrictPageLimit(String raw) {
        String trimmed = HarnessCenterSupport.trimToNull(raw);
        if (trimmed == null) {
            return support.clampLimit(null);
        }
        long parsed;
        try {
            parsed = Long.parseLong(trimmed);
        } catch (NumberFormatException ex) {
            throw new HarnessValidationException("limit must be a positive integer: " + raw);
        }
        if (parsed <= 0L || parsed > Integer.MAX_VALUE) {
            throw new HarnessValidationException("limit must be a positive integer: " + raw);
        }
        return support.clampLimit(Integer.valueOf((int) parsed));
    }

    private static boolean parseStrictBoolean(String raw, String fieldName, boolean defaultValue) {
        String trimmed = HarnessCenterSupport.trimToNull(raw);
        if (trimmed == null) {
            return defaultValue;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if ("true".equals(lower)) {
            return true;
        }
        if ("false".equals(lower)) {
            return false;
        }
        throw new HarnessValidationException(fieldName + " must be 'true' or 'false': " + raw);
    }

    private static Long parseOptionalStrictPositiveLong(Object raw, String fieldName) {
        if (raw == null) {
            return null;
        }
        long parsed;
        if (raw instanceof Byte || raw instanceof Short || raw instanceof Integer || raw instanceof Long) {
            parsed = ((Number) raw).longValue();
        } else if (raw instanceof BigInteger) {
            try {
                parsed = ((BigInteger) raw).longValueExact();
            } catch (ArithmeticException ex) {
                throw new HarnessValidationException(fieldName + " is out of range");
            }
        } else if (raw instanceof String) {
            String trimmed = ((String) raw).trim();
            if (trimmed.isEmpty()) {
                throw new HarnessValidationException(fieldName + " must be a positive integer");
            }
            try {
                parsed = Long.parseLong(trimmed);
            } catch (NumberFormatException ex) {
                throw new HarnessValidationException(fieldName + " must be a positive integer: " + raw);
            }
        } else {
            throw new HarnessValidationException(fieldName + " must be a positive integer");
        }
        if (parsed <= 0L) {
            throw new HarnessValidationException(fieldName + " must be positive: " + parsed);
        }
        return Long.valueOf(parsed);
    }
}
