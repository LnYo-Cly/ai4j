package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ABridgePolicy;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ABridgeRequest;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ABridgeResult;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ATransport;
import io.github.lnyocly.ai4j.harness.peer.PeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerMessageRecord;
import io.github.lnyocly.ai4j.harness.peer.PeerSendRequest;
import io.github.lnyocly.ai4j.harness.peer.PeerSendResult;
import io.github.lnyocly.ai4j.harness.peer.ScopedA2ABridgeToken;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Explicit-allowlist cross-tenant {@code ai4j-a2a} security bridge service.
 *
 * <p>Outbound requests validate the explicit {@link CrossTenantA2ABridgePolicy} allowlist and
 * scope, mint a short-lived HMAC-SHA256 {@link ScopedA2ABridgeToken}, map the outbound actor
 * identity, and dispatch a standard A2A 1.0 JSON-RPC 2.0 {@code SendMessage} over the injected
 * {@link CrossTenantA2ATransport}. Inbound requests independently verify the token signature,
 * scope, and allowlist, apply bidirectional principal mapping, and persist into the target
 * tenant's {@link PeerInboxStore} strictly inside an isolated {@link TenantContext#callWithTenant}
 * transaction so PostgreSQL {@code FORCE ROW LEVEL SECURITY} is never bypassed.</p>
 */
public class CrossTenantA2ABridgeService {

    public static final String A2A_EXTENSION_URI = "urn:ai4j:a2a:cross-tenant-peer-bridge:v1";
    public static final String METHOD_SEND_MESSAGE = "SendMessage";
    public static final String EVENT_PEER_MESSAGE_RECEIVED = "peer.message_received";
    public static final String ENTITY_TYPE_PEER_MESSAGE = "peer_message";
    public static final String ERROR_BRIDGE_TRANSPORT_FAILED = "A2A_BRIDGE_TRANSPORT_FAILED";

    private final CrossTenantA2ABridgePolicy policy;
    private final PeerInboxStore peerInboxStore;
    private final HarnessCenterSseHub sseHub;
    private final CrossTenantA2ATransport transport;
    private final Function<String, String> secretResolver;
    private final LongSupplier clock;

    public CrossTenantA2ABridgeService(CrossTenantA2ABridgePolicy policy,
                                       PeerInboxStore peerInboxStore,
                                       HarnessCenterSseHub sseHub,
                                       CrossTenantA2ATransport transport) {
        this(policy, peerInboxStore, sseHub, transport, System::getenv, System::currentTimeMillis);
    }

    public CrossTenantA2ABridgeService(CrossTenantA2ABridgePolicy policy,
                                       PeerInboxStore peerInboxStore,
                                       HarnessCenterSseHub sseHub,
                                       CrossTenantA2ATransport transport,
                                       Function<String, String> secretResolver,
                                       LongSupplier clock) {
        this.policy = policy == null ? CrossTenantA2ABridgePolicy.denyAll() : policy;
        this.peerInboxStore = peerInboxStore;
        this.sseHub = sseHub;
        this.transport = transport;
        this.secretResolver = secretResolver == null ? System::getenv : secretResolver;
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    public CrossTenantA2ABridgePolicy getPolicy() {
        return policy;
    }

    /**
     * Authorizes and dispatches a cross-tenant collaboration message via the allowlisted
     * {@code ai4j-a2a} JSON-RPC endpoint using a freshly minted scoped token.
     */
    public CrossTenantA2ABridgeResult sendOutbound(CrossTenantA2ABridgeRequest request) {
        if (request == null) {
            throw new HarnessValidationException("cross-tenant A2A bridge request is required");
        }
        String sourceTenant = TenantContext.normalizeTenantId(request.getSourceTenantId());
        String targetTenant = TenantContext.normalizeTenantId(request.getTargetTenantId());
        if (sourceTenant.equals(targetTenant)) {
            throw new HarnessValidationException(
                    "same-tenant traffic must use PeerInbox directly instead of cross-tenant A2A bridge");
        }
        String boundTenant = TenantContext.currentTenantId();
        if (boundTenant != null && !boundTenant.trim().isEmpty()
                && !sourceTenant.equals(TenantContext.normalizeTenantId(boundTenant))) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "active TenantContext does not match bridge sourceTenantId");
        }

        String sourceActor = HarnessSupport.requireText(request.getSourceActorId(), "sourceActorId");
        String targetRecipient = HarnessSupport.requireText(request.getTargetRecipientActorId(), "targetRecipientActorId");
        String body = HarnessSupport.trimToNull(request.getBody());
        Map<String, Object> payload = request.getPayload() == null
                ? Collections.<String, Object>emptyMap()
                : new LinkedHashMap<String, Object>(request.getPayload());
        if (body == null && payload.isEmpty()) {
            throw new HarnessValidationException("body or non-empty payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        ZeroCredentialGuard.validatePayload(payload);

        CrossTenantA2ABridgePolicy.RouteRule rule = policy.authorizeOutbound(
                sourceTenant, targetTenant, request.getTargetAgentEndpoint(), request.getScope());
        String secret = resolveSecret(rule.getTokenEnvRef());
        String mappedSourceActor = policy.mapOutboundActor(rule, sourceActor);
        long now = clock.getAsLong();
        String scopedToken = ScopedA2ABridgeToken.issue(
                secret, sourceTenant, targetTenant, request.getScope().trim(),
                mappedSourceActor, now, rule.getTokenTtlMillis());

        if (transport == null) {
            throw new HarnessValidationException(
                    "CrossTenantA2ATransport is not configured (add ai4j-a2a to classpath or inject a transport)");
        }

        Map<String, Object> rpcRequest = buildA2ASendMessageRequest(
                sourceTenant, targetTenant, mappedSourceActor, targetRecipient,
                request.getScope().trim(), HarnessSupport.trimToNull(request.getTopic()),
                HarnessSupport.trimToNull(request.getMessageType()),
                body, payload,
                HarnessSupport.trimToNull(request.getIdempotencyKey()),
                HarnessSupport.trimToNull(request.getCorrelationId()),
                request.getTtlMillis());

        Map<String, Object> rpcResponse;
        try {
            rpcResponse = transport.sendJsonRpc(rule.getTargetAgentEndpoint(), scopedToken, rpcRequest);
        } catch (IOException ex) {
            throw new HarnessValidationException(ERROR_BRIDGE_TRANSPORT_FAILED,
                    "cross-tenant A2A bridge transport error: " + ex.getMessage());
        }

        Map<String, Object> receipt = extractReceipt(rpcResponse);
        return CrossTenantA2ABridgeResult.builder()
                .ruleId(rule.getRuleId())
                .sourceTenantId(sourceTenant)
                .targetTenantId(targetTenant)
                .targetAgentEndpoint(rule.getTargetAgentEndpoint())
                .scope(request.getScope().trim())
                .mappedSourceActorId(mappedSourceActor)
                .targetRecipientActorId(targetRecipient)
                .remoteMessageId(asTrimmedString(receipt.get("messageId")))
                .correlationId(asTrimmedString(receipt.get("correlationId")))
                .status(asTrimmedString(receipt.get("status")))
                .idempotentReplay(Boolean.TRUE.equals(receipt.get("idempotentReplay")))
                .build();
    }

    /**
     * Authenticates an inbound A2A 1.0 JSON-RPC 2.0 {@code SendMessage} bridge request using its
     * scoped Bearer token and explicit allowlist, then writes into the target tenant's
     * {@link PeerInboxStore} strictly inside an isolated target {@link TenantContext}.
     */
    public Map<String, Object> receiveInbound(String authorizationHeader, Map<String, Object> jsonRpcBody) {
        if (peerInboxStore == null) {
            throw new HarnessValidationException("PeerInboxStore is required for inbound A2A bridge delivery");
        }
        String bearerToken = HarnessCenterSupport.extractBearerTokenOrNull(authorizationHeader);
        if (bearerToken == null) {
            throw new HarnessAuthorizationException(ScopedA2ABridgeToken.ERROR_TOKEN_INVALID,
                    "Authorization: Bearer <scoped-a2a-token> is required");
        }
        if (jsonRpcBody == null) {
            throw new HarnessValidationException("JSON-RPC request body is required");
        }
        ZeroCredentialGuard.validatePayload(jsonRpcBody);

        ParsedInbound inbound = parseInboundJsonRpc(jsonRpcBody);
        final String sourceTenant = TenantContext.normalizeTenantId(inbound.sourceTenantId);
        final String targetTenant = TenantContext.normalizeTenantId(inbound.targetTenantId);
        if (sourceTenant.equals(targetTenant)) {
            throw new HarnessValidationException(
                    "inbound cross-tenant A2A bridge requires distinct sourceTenantId and targetTenantId");
        }
        final String scope = CrossTenantA2ABridgePolicy.requireValidScope(inbound.scope);

        final CrossTenantA2ABridgePolicy.RouteRule rule = policy.authorizeInbound(sourceTenant, targetTenant, scope);
        String secret = resolveSecret(rule.getTokenEnvRef());
        final ScopedA2ABridgeToken.Claims claims = ScopedA2ABridgeToken.verify(
                bearerToken, secret, sourceTenant, targetTenant, scope, clock.getAsLong());

        String remoteSourceActor = HarnessSupport.requireText(inbound.sourceActorId, "sourceActorId");
        if (!claims.getSubjectActorId().equals(remoteSourceActor)) {
            throw new HarnessAuthorizationException(ScopedA2ABridgeToken.ERROR_TOKEN_INVALID,
                    "A2A bridge token subject does not match envelope sourceActorId");
        }

        final String localSenderActor = policy.mapInboundActor(rule, remoteSourceActor);
        final String localRecipientActor = policy.resolveInboundRecipient(rule, inbound.targetRecipientActorId);

        final Map<String, Object> auditMetadata = new LinkedHashMap<String, Object>();
        auditMetadata.put("bridgeProtocol", "a2a/1.0");
        auditMetadata.put("bridgeExtensionUri", A2A_EXTENSION_URI);
        auditMetadata.put("bridgeRuleId", rule.getRuleId());
        auditMetadata.put("bridgeSourceTenantId", sourceTenant);
        auditMetadata.put("bridgeSourceActorId", remoteSourceActor);
        auditMetadata.put("bridgeScope", scope);
        auditMetadata.put("bridgeTokenId", claims.getTokenId());

        final PeerSendRequest sendReq = PeerSendRequest.builder()
                .senderActorId(localSenderActor)
                .recipientActorId(localRecipientActor)
                .topic(inbound.topic)
                .messageType(inbound.messageType == null ? "CROSS_TENANT_A2A" : inbound.messageType)
                .body(inbound.body)
                .payload(inbound.payload)
                .metadata(auditMetadata)
                .idempotencyKey(inbound.idempotencyKey)
                .correlationId(inbound.correlationId)
                .ttlMillis(inbound.ttlMillis)
                .build();

        // Strictly enter target tenant's own TenantContext so every SQL runs under target tenant PG FORCE RLS.
        PeerSendResult sendResult = TenantContext.callWithTenant(targetTenant, new TenantContext.TenantAction<PeerSendResult>() {
            @Override
            public PeerSendResult run() {
                return peerInboxStore.send(sendReq);
            }
        });

        PeerMessageRecord saved = sendResult.getMessage();
        if (!sendResult.isIdempotentReplay() && sseHub != null) {
            sseHub.publishEvent(targetTenant, EVENT_PEER_MESSAGE_RECEIVED, ENTITY_TYPE_PEER_MESSAGE,
                    saved.getMessageId(), 0L, buildPeerSsePayload(saved));
        }

        return buildSuccessJsonRpcResponse(
                inbound.requestId,
                saved.getMessageId(),
                saved.getCorrelationId(),
                saved.getStatus().name(),
                sendResult.isIdempotentReplay());
    }

    static Map<String, Object> buildPeerSsePayload(PeerMessageRecord message) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("messageId", message.getMessageId());
        payload.put("tenantId", message.getTenantId());
        payload.put("harnessId", message.getHarnessId());
        payload.put("senderActorId", message.getSenderActorId());
        payload.put("recipientActorId", message.getRecipientActorId());
        payload.put("topic", message.getTopic());
        payload.put("messageType", message.getMessageType());
        payload.put("status", message.getStatus() == null ? null : message.getStatus().name());
        payload.put("correlationId", message.getCorrelationId());
        payload.put("replyToMessageId", message.getReplyToMessageId());
        payload.put("createdAtEpochMs", Long.valueOf(message.getCreatedAtEpochMs()));
        if (message.getExpiresAtEpochMs() != null) {
            payload.put("expiresAtEpochMs", message.getExpiresAtEpochMs());
        }
        return payload;
    }

    private String resolveSecret(String tokenEnvRef) {
        String secret = HarnessSupport.trimToNull(secretResolver.apply(tokenEnvRef));
        if (secret == null) {
            throw new HarnessAuthorizationException(
                    CrossTenantA2ABridgePolicy.ERROR_BRIDGE_SECRET_UNAVAILABLE,
                    "A2A bridge token secret env ref is not populated: " + tokenEnvRef);
        }
        return secret;
    }

    private static Map<String, Object> buildA2ASendMessageRequest(String sourceTenant,
                                                                  String targetTenant,
                                                                  String mappedSourceActor,
                                                                  String targetRecipient,
                                                                  String scope,
                                                                  String topic,
                                                                  String messageType,
                                                                  String body,
                                                                  Map<String, Object> payload,
                                                                  String idempotencyKey,
                                                                  String correlationId,
                                                                  Long ttlMillis) {
        List<Map<String, Object>> parts = new ArrayList<Map<String, Object>>();
        if (body != null) {
            Map<String, Object> textPart = new LinkedHashMap<String, Object>();
            textPart.put("text", body);
            parts.add(textPart);
        }
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("sourceTenantId", sourceTenant);
        data.put("targetTenantId", targetTenant);
        data.put("sourceActorId", mappedSourceActor);
        data.put("targetRecipientActorId", targetRecipient);
        data.put("scope", scope);
        if (topic != null) {
            data.put("topic", topic);
        }
        if (messageType != null) {
            data.put("messageType", messageType);
        }
        if (idempotencyKey != null) {
            data.put("idempotencyKey", idempotencyKey);
        }
        if (correlationId != null) {
            data.put("correlationId", correlationId);
        }
        if (ttlMillis != null) {
            data.put("ttlMillis", ttlMillis);
        }
        if (payload != null && !payload.isEmpty()) {
            data.put("payload", payload);
        }
        Map<String, Object> dataPart = new LinkedHashMap<String, Object>();
        dataPart.put("data", data);
        parts.add(dataPart);

        Map<String, Object> message = new LinkedHashMap<String, Object>();
        message.put("messageId", "a2am_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        message.put("role", "ROLE_USER");
        message.put("parts", parts);

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("extensionUri", A2A_EXTENSION_URI);
        metadata.put("sourceTenantId", sourceTenant);
        metadata.put("targetTenantId", targetTenant);
        metadata.put("scope", scope);

        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put("message", message);
        params.put("metadata", metadata);

        Map<String, Object> rpc = new LinkedHashMap<String, Object>();
        rpc.put("jsonrpc", "2.0");
        rpc.put("id", "rpc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        rpc.put("method", METHOD_SEND_MESSAGE);
        rpc.put("params", params);
        return rpc;
    }

    @SuppressWarnings("unchecked")
    private static ParsedInbound parseInboundJsonRpc(Map<String, Object> jsonRpc) {
        if (!"2.0".equals(asTrimmedString(jsonRpc.get("jsonrpc")))) {
            throw new HarnessValidationException("jsonrpc must be '2.0'");
        }
        String method = asTrimmedString(jsonRpc.get("method"));
        if (!METHOD_SEND_MESSAGE.equals(method)) {
            throw new HarnessValidationException("unsupported A2A bridge JSON-RPC method: " + method);
        }
        Map<String, Object> params = asMap(jsonRpc.get("params"));
        if (params == null) {
            throw new HarnessValidationException("JSON-RPC params object is required");
        }
        Map<String, Object> message = asMap(params.get("message"));
        if (message == null || !(message.get("parts") instanceof List)) {
            throw new HarnessValidationException("params.message.parts array is required");
        }
        String textBody = null;
        Map<String, Object> data = null;
        for (Object item : (List<?>) message.get("parts")) {
            Map<String, Object> part = asMap(item);
            if (part == null) {
                continue;
            }
            if (textBody == null && part.get("text") != null) {
                textBody = asTrimmedString(part.get("text"));
            }
            if (data == null && part.get("data") instanceof Map) {
                data = (Map<String, Object>) part.get("data");
            }
        }
        if (data == null) {
            throw new HarnessValidationException("A2A bridge SendMessage requires a DataPart with routing metadata");
        }
        Map<String, Object> nestedPayload = asMap(data.get("payload"));
        Long ttlMillis = parseOptionalStrictPositiveLong(data.get("ttlMillis"), "ttlMillis");
        return new ParsedInbound(
                jsonRpc.get("id"),
                asTrimmedString(data.get("sourceTenantId")),
                asTrimmedString(data.get("targetTenantId")),
                asTrimmedString(data.get("sourceActorId")),
                asTrimmedString(data.get("targetRecipientActorId")),
                asTrimmedString(data.get("scope")),
                asTrimmedString(data.get("topic")),
                asTrimmedString(data.get("messageType")),
                textBody,
                nestedPayload == null ? Collections.<String, Object>emptyMap() : nestedPayload,
                asTrimmedString(data.get("idempotencyKey")),
                asTrimmedString(data.get("correlationId")),
                ttlMillis);
    }

    private static Map<String, Object> buildSuccessJsonRpcResponse(Object requestId,
                                                                   String messageId,
                                                                   String correlationId,
                                                                   String status,
                                                                   boolean idempotentReplay) {
        Map<String, Object> receipt = new LinkedHashMap<String, Object>();
        receipt.put("messageId", messageId);
        receipt.put("correlationId", correlationId);
        receipt.put("status", status);
        receipt.put("idempotentReplay", Boolean.valueOf(idempotentReplay));

        Map<String, Object> part = new LinkedHashMap<String, Object>();
        part.put("data", receipt);

        Map<String, Object> artifact = new LinkedHashMap<String, Object>();
        artifact.put("artifactId", "peer-receipt-" + messageId);
        artifact.put("name", "peer_inbox_receipt");
        artifact.put("parts", Collections.singletonList(part));

        Map<String, Object> taskStatus = new LinkedHashMap<String, Object>();
        taskStatus.put("state", "TASK_STATE_COMPLETED");

        Map<String, Object> task = new LinkedHashMap<String, Object>();
        task.put("id", "task-" + messageId);
        task.put("status", taskStatus);
        task.put("artifacts", Collections.singletonList(artifact));

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("task", task);
        result.put("receipt", receipt);

        Map<String, Object> response = new LinkedHashMap<String, Object>();
        response.put("jsonrpc", "2.0");
        response.put("id", requestId);
        response.put("result", result);
        return response;
    }

    private static Map<String, Object> extractReceipt(Map<String, Object> rpcResponse) {
        if (rpcResponse == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> result = asMap(rpcResponse.get("result"));
        if (result == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> direct = asMap(result.get("receipt"));
        if (direct != null) {
            return direct;
        }
        Map<String, Object> task = asMap(result.get("task"));
        if (task != null && task.get("artifacts") instanceof List) {
            List<?> artifacts = (List<?>) task.get("artifacts");
            if (!artifacts.isEmpty()) {
                Map<String, Object> artifact = asMap(artifacts.get(0));
                if (artifact != null && artifact.get("parts") instanceof List) {
                    for (Object partObj : (List<?>) artifact.get("parts")) {
                        Map<String, Object> part = asMap(partObj);
                        if (part != null) {
                            Map<String, Object> data = asMap(part.get("data"));
                            if (data != null) {
                                return data;
                            }
                        }
                    }
                }
            }
        }
        return Collections.emptyMap();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    private static String asTrimmedString(Object value) {
        return value == null ? null : HarnessSupport.trimToNull(String.valueOf(value));
    }

    private static Long parseOptionalStrictPositiveLong(Object raw, String field) {
        if (raw == null) {
            return null;
        }
        long val;
        if (raw instanceof Byte || raw instanceof Short || raw instanceof Integer || raw instanceof Long) {
            val = ((Number) raw).longValue();
        } else if (raw instanceof String) {
            String trimmed = ((String) raw).trim();
            if (trimmed.isEmpty()) {
                throw new HarnessValidationException(field + " must be a positive integer");
            }
            try {
                val = Long.parseLong(trimmed);
            } catch (NumberFormatException ex) {
                throw new HarnessValidationException(field + " must be a positive integer");
            }
        } else {
            throw new HarnessValidationException(field + " must be a positive integer");
        }
        if (val <= 0L) {
            throw new HarnessValidationException(field + " must be positive");
        }
        return Long.valueOf(val);
    }

    private static final class ParsedInbound {
        private final Object requestId;
        private final String sourceTenantId;
        private final String targetTenantId;
        private final String sourceActorId;
        private final String targetRecipientActorId;
        private final String scope;
        private final String topic;
        private final String messageType;
        private final String body;
        private final Map<String, Object> payload;
        private final String idempotencyKey;
        private final String correlationId;
        private final Long ttlMillis;

        private ParsedInbound(Object requestId,
                              String sourceTenantId,
                              String targetTenantId,
                              String sourceActorId,
                              String targetRecipientActorId,
                              String scope,
                              String topic,
                              String messageType,
                              String body,
                              Map<String, Object> payload,
                              String idempotencyKey,
                              String correlationId,
                              Long ttlMillis) {
            this.requestId = requestId;
            this.sourceTenantId = sourceTenantId;
            this.targetTenantId = targetTenantId;
            this.sourceActorId = sourceActorId;
            this.targetRecipientActorId = targetRecipientActorId;
            this.scope = scope;
            this.topic = topic;
            this.messageType = messageType;
            this.body = body;
            this.payload = payload;
            this.idempotencyKey = idempotencyKey;
            this.correlationId = correlationId;
            this.ttlMillis = ttlMillis;
        }
    }
}
