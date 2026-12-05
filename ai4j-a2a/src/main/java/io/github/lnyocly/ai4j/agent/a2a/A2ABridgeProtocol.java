package io.github.lnyocly.ai4j.agent.a2a;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pure A2A 1.0 JSON-RPC 2.0 envelope encoder/decoder for cross-tenant peer bridge traffic.
 *
 * <p>Uses standard A2A {@code SendMessage} requests with {@code TextPart} + {@code DataPart}
 * and structured extension metadata ({@value #EXTENSION_URI}), keeping {@link A2AServer}
 * completely untouched.</p>
 */
public final class A2ABridgeProtocol {

    public static final String EXTENSION_URI = "urn:ai4j:a2a:cross-tenant-peer-bridge:v1";
    public static final String A2A_VERSION_HEADER = "A2A-Version";
    public static final String A2A_PROTOCOL_VERSION = "1.0";
    public static final String A2A_EXTENSIONS_HEADER = "A2A-Extensions";
    public static final String METHOD_SEND_MESSAGE = "SendMessage";

    private A2ABridgeProtocol() {
    }

    /** Builds a standard A2A 1.0 JSON-RPC 2.0 {@code SendMessage} payload carrying cross-tenant peer metadata. */
    public static Map<String, Object> buildSendMessageRequest(Envelope envelope) {
        if (envelope == null) {
            throw new IllegalArgumentException("bridge envelope is required");
        }
        String rpcId = "rpc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String msgId = "a2am_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        List<Map<String, Object>> parts = new ArrayList<Map<String, Object>>();
        if (envelope.body != null && !envelope.body.trim().isEmpty()) {
            Map<String, Object> textPart = new LinkedHashMap<String, Object>();
            textPart.put("text", envelope.body);
            parts.add(textPart);
        }
        Map<String, Object> dataMap = new LinkedHashMap<String, Object>();
        dataMap.put("sourceTenantId", envelope.sourceTenantId);
        dataMap.put("targetTenantId", envelope.targetTenantId);
        dataMap.put("sourceActorId", envelope.sourceActorId);
        dataMap.put("targetRecipientActorId", envelope.targetRecipientActorId);
        dataMap.put("scope", envelope.scope);
        if (envelope.topic != null) {
            dataMap.put("topic", envelope.topic);
        }
        if (envelope.messageType != null) {
            dataMap.put("messageType", envelope.messageType);
        }
        if (envelope.idempotencyKey != null) {
            dataMap.put("idempotencyKey", envelope.idempotencyKey);
        }
        if (envelope.correlationId != null) {
            dataMap.put("correlationId", envelope.correlationId);
        }
        if (envelope.ttlMillis != null) {
            dataMap.put("ttlMillis", envelope.ttlMillis);
        }
        if (envelope.payload != null && !envelope.payload.isEmpty()) {
            dataMap.put("payload", new LinkedHashMap<String, Object>(envelope.payload));
        }

        Map<String, Object> dataPart = new LinkedHashMap<String, Object>();
        dataPart.put("data", dataMap);
        parts.add(dataPart);

        Map<String, Object> message = new LinkedHashMap<String, Object>();
        message.put("messageId", msgId);
        message.put("role", "ROLE_USER");
        message.put("parts", parts);

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("extensionUri", EXTENSION_URI);
        metadata.put("sourceTenantId", envelope.sourceTenantId);
        metadata.put("targetTenantId", envelope.targetTenantId);
        metadata.put("scope", envelope.scope);

        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put("message", message);
        params.put("metadata", metadata);

        Map<String, Object> rpc = new LinkedHashMap<String, Object>();
        rpc.put("jsonrpc", "2.0");
        rpc.put("id", rpcId);
        rpc.put("method", METHOD_SEND_MESSAGE);
        rpc.put("params", params);
        return rpc;
    }

    /** Parses and validates an inbound A2A 1.0 JSON-RPC 2.0 {@code SendMessage} bridge request. */
    @SuppressWarnings("unchecked")
    public static ParsedRequest parseSendMessageRequest(Map<String, Object> jsonRpcRequest) {
        if (jsonRpcRequest == null) {
            throw new IllegalArgumentException("JSON-RPC request body is required");
        }
        Object version = jsonRpcRequest.get("jsonrpc");
        if (!"2.0".equals(asTrimmedString(version))) {
            throw new IllegalArgumentException("jsonrpc must be '2.0'");
        }
        String method = asTrimmedString(jsonRpcRequest.get("method"));
        if (!METHOD_SEND_MESSAGE.equals(method)) {
            throw new IllegalArgumentException("unsupported A2A bridge method: " + method);
        }
        Object requestId = jsonRpcRequest.get("id");
        Map<String, Object> params = asMap(jsonRpcRequest.get("params"));
        if (params == null) {
            throw new IllegalArgumentException("JSON-RPC params object is required");
        }
        Map<String, Object> message = asMap(params.get("message"));
        if (message == null) {
            throw new IllegalArgumentException("params.message object is required");
        }
        Object rawParts = message.get("parts");
        if (!(rawParts instanceof List)) {
            throw new IllegalArgumentException("params.message.parts array is required");
        }

        String textBody = null;
        Map<String, Object> dataMap = null;
        for (Object item : (List<?>) rawParts) {
            Map<String, Object> part = asMap(item);
            if (part == null) {
                continue;
            }
            if (textBody == null && part.get("text") != null) {
                textBody = asTrimmedString(part.get("text"));
            }
            if (dataMap == null && part.get("data") instanceof Map) {
                dataMap = (Map<String, Object>) part.get("data");
            }
        }
        if (dataMap == null) {
            throw new IllegalArgumentException("A2A bridge SendMessage requires a DataPart with routing fields");
        }

        Map<String, Object> nestedPayload = asMap(dataMap.get("payload"));
        Long ttlMillis = parseOptionalPositiveLong(dataMap.get("ttlMillis"), "ttlMillis");
        Envelope envelope = new Envelope(
                asTrimmedString(dataMap.get("sourceTenantId")),
                asTrimmedString(dataMap.get("targetTenantId")),
                asTrimmedString(dataMap.get("sourceActorId")),
                asTrimmedString(dataMap.get("targetRecipientActorId")),
                asTrimmedString(dataMap.get("scope")),
                asTrimmedString(dataMap.get("topic")),
                asTrimmedString(dataMap.get("messageType")),
                textBody,
                nestedPayload == null ? Collections.<String, Object>emptyMap() : nestedPayload,
                asTrimmedString(dataMap.get("idempotencyKey")),
                asTrimmedString(dataMap.get("correlationId")),
                ttlMillis);
        return new ParsedRequest(requestId, envelope);
    }

    /** Builds a standard A2A 1.0 JSON-RPC 2.0 success response carrying the delivered peer message receipt. */
    public static Map<String, Object> buildSuccessResponse(Object requestId,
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
        taskStatus.put("state", TaskState.COMPLETED.getValue());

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

    /** Extracts the peer receipt map from a JSON-RPC 2.0 {@code SendMessage} response. */
    public static Map<String, Object> extractReceipt(Map<String, Object> jsonRpcResponse) {
        if (jsonRpcResponse == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> result = asMap(jsonRpcResponse.get("result"));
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
        if (value == null) {
            return null;
        }
        String trimmed = String.valueOf(value).trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Long parseOptionalPositiveLong(Object raw, String field) {
        if (raw == null) {
            return null;
        }
        long val;
        if (raw instanceof Byte || raw instanceof Short || raw instanceof Integer || raw instanceof Long) {
            val = ((Number) raw).longValue();
        } else if (raw instanceof String) {
            String trimmed = ((String) raw).trim();
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException(field + " must be a positive integer");
            }
            try {
                val = Long.parseLong(trimmed);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException(field + " must be a positive integer");
            }
        } else {
            throw new IllegalArgumentException(field + " must be a positive integer");
        }
        if (val <= 0L) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return Long.valueOf(val);
    }

    /** Immutable cross-tenant bridge envelope carried inside A2A {@code SendMessage}. */
    public static final class Envelope {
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

        public Envelope(String sourceTenantId,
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
            this.sourceTenantId = sourceTenantId;
            this.targetTenantId = targetTenantId;
            this.sourceActorId = sourceActorId;
            this.targetRecipientActorId = targetRecipientActorId;
            this.scope = scope;
            this.topic = topic;
            this.messageType = messageType;
            this.body = body;
            this.payload = payload == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(payload));
            this.idempotencyKey = idempotencyKey;
            this.correlationId = correlationId;
            this.ttlMillis = ttlMillis;
        }

        public String getSourceTenantId() {
            return sourceTenantId;
        }

        public String getTargetTenantId() {
            return targetTenantId;
        }

        public String getSourceActorId() {
            return sourceActorId;
        }

        public String getTargetRecipientActorId() {
            return targetRecipientActorId;
        }

        public String getScope() {
            return scope;
        }

        public String getTopic() {
            return topic;
        }

        public String getMessageType() {
            return messageType;
        }

        public String getBody() {
            return body;
        }

        public Map<String, Object> getPayload() {
            return payload;
        }

        public String getIdempotencyKey() {
            return idempotencyKey;
        }

        public String getCorrelationId() {
            return correlationId;
        }

        public Long getTtlMillis() {
            return ttlMillis;
        }
    }

    /** Parsed JSON-RPC request id paired with its cross-tenant {@link Envelope}. */
    public static final class ParsedRequest {
        private final Object requestId;
        private final Envelope envelope;

        public ParsedRequest(Object requestId, Envelope envelope) {
            this.requestId = requestId;
            this.envelope = envelope;
        }

        public Object getRequestId() {
            return requestId;
        }

        public Envelope getEnvelope() {
            return envelope;
        }
    }
}
