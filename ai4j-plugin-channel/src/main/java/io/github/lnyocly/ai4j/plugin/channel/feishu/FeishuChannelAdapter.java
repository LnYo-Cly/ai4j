package io.github.lnyocly.ai4j.plugin.channel.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.channel.ChannelEndpoint;
import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import io.github.lnyocly.ai4j.ambient.channel.ChannelType;
import io.github.lnyocly.ai4j.ambient.channel.EscalationCallback;
import io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard;
import io.github.lnyocly.ai4j.ambient.channel.InboundChannelMessage;
import io.github.lnyocly.ai4j.ambient.channel.OutboundChannelMessage;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.plugin.channel.CardCallbackCodec;
import io.github.lnyocly.ai4j.plugin.channel.ChannelCryptoSupport;
import io.github.lnyocly.ai4j.plugin.channel.ChannelEndpointAdapter;
import io.github.lnyocly.ai4j.plugin.channel.ChannelHttpSupport;
import io.github.lnyocly.ai4j.plugin.channel.ChannelTransportException;
import io.github.lnyocly.ai4j.plugin.channel.WebhookRequest;
import io.github.lnyocly.ai4j.plugin.channel.WebhookResponse;
import okhttp3.OkHttpClient;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Feishu {@link ChannelEndpointAdapter} supporting OpenAPI tenant tokens, custom bot webhooks,
 * AES-256-CBC webhook decryption, {@code X-Lark-Signature} verification, and interactive escalation cards.
 */
public class FeishuChannelAdapter implements ChannelEndpointAdapter {

    private final FeishuChannelConfig config;
    private final OkHttpClient httpClient;
    private final LongSupplier clockEpochMs;
    private final CardCallbackCodec callbackCodec;

    private final Object tokenLock = new Object();
    private String cachedTenantToken;
    private long tokenExpiresAtEpochMs;

    public FeishuChannelAdapter(FeishuChannelConfig config) {
        this(config, ChannelHttpSupport.defaultClient(), System::currentTimeMillis, new CardCallbackCodec());
    }

    public FeishuChannelAdapter(FeishuChannelConfig config, OkHttpClient httpClient) {
        this(config, httpClient, System::currentTimeMillis, new CardCallbackCodec());
    }

    public FeishuChannelAdapter(FeishuChannelConfig config,
                                OkHttpClient httpClient,
                                LongSupplier clockEpochMs) {
        this(config, httpClient, clockEpochMs, new CardCallbackCodec());
    }

    public FeishuChannelAdapter(FeishuChannelConfig config,
                                OkHttpClient httpClient,
                                LongSupplier clockEpochMs,
                                CardCallbackCodec callbackCodec) {
        if (config == null) {
            throw new IllegalArgumentException("feishu config must not be null");
        }
        this.config = config.toBuilder().build();
        this.httpClient = httpClient == null ? ChannelHttpSupport.defaultClient() : httpClient;
        this.clockEpochMs = clockEpochMs == null ? System::currentTimeMillis : clockEpochMs;
        this.callbackCodec = callbackCodec == null ? new CardCallbackCodec() : callbackCodec;
    }

    @Override
    public String endpointId() {
        return ChannelHttpSupport.requireNonBlank(config.getEndpointId(), "endpointId");
    }

    @Override
    public ChannelType channelType() {
        return ChannelType.FEISHU;
    }

    @Override
    public ChannelEndpoint toChannelEndpoint() {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("apiBaseUrl", config.getApiBaseUrl());
        if (config.getDefaultReceiveId() != null) {
            metadata.put("defaultReceiveId", config.getDefaultReceiveId());
        }
        if (config.getDefaultReceiveIdType() != null) {
            metadata.put("defaultReceiveIdType", config.getDefaultReceiveIdType());
        }
        return ChannelEndpoint.builder()
                .endpointId(endpointId())
                .channelType(ChannelType.FEISHU)
                .displayName(firstNonBlank(config.getDisplayName(), "Feishu"))
                .defaultTrustLevel(config.getDefaultTrustLevel())
                .trustedOwnerIds(config.getTrustedOwnerIds() == null
                        ? Collections.<String>emptySet()
                        : new LinkedHashSet<String>(config.getTrustedOwnerIds()))
                .enabled(config.isEnabled())
                .transport(this)
                .metadata(metadata)
                .build();
    }

    @Override
    public void sendMessage(OutboundChannelMessage message) {
        if (message == null) {
            throw new IllegalArgumentException("outbound message must not be null");
        }
        String text = message.getText() == null ? "" : message.getText();
        Map<String, Object> meta = message.getMetadata();
        String webhookUrl = firstNonBlank(ChannelHttpSupport.stringMeta(meta, "webhookUrl"), config.getWebhookUrl());
        if (webhookUrl != null) {
            ObjectNode payload = JsonCodec.createObjectNode();
            applyWebhookSignature(payload);
            payload.put("msg_type", "text");
            payload.putObject("content").put("text", text);
            JsonNode response = ChannelHttpSupport.postJson(httpClient, webhookUrl, null, payload);
            assertFeishuSuccess(response, "send webhook text message");
            return;
        }
        String receiveId = firstNonBlank(
                message.getRecipientId(),
                ChannelHttpSupport.stringMeta(meta, "receiveId"),
                ChannelHttpSupport.stringMeta(meta, "chatId"),
                message.getSessionId(),
                config.getDefaultReceiveId()
        );
        String resolvedReceiveId = ChannelHttpSupport.requireNonBlank(receiveId, "receiveId");
        String receiveIdType = firstNonBlank(
                ChannelHttpSupport.stringMeta(meta, "receiveIdType"),
                config.getDefaultReceiveIdType(),
                "chat_id"
        );
        ObjectNode content = JsonCodec.createObjectNode();
        content.put("text", text);
        sendOpenApiMessage(resolvedReceiveId, receiveIdType, "text", JsonCodec.toJson(content));
    }

    @Override
    public void sendEscalationCard(EscalationOptionCard card) {
        if (card == null) {
            throw new IllegalArgumentException("escalation card must not be null");
        }
        callbackCodec.registerCard(card);
        ObjectNode cardNode = buildInteractiveCard(card);
        String webhookUrl = ChannelHttpSupport.trimToNull(config.getWebhookUrl());
        if (webhookUrl != null) {
            ObjectNode payload = JsonCodec.createObjectNode();
            applyWebhookSignature(payload);
            payload.put("msg_type", "interactive");
            payload.set("card", cardNode);
            JsonNode response = ChannelHttpSupport.postJson(httpClient, webhookUrl, null, payload);
            assertFeishuSuccess(response, "send webhook escalation card");
            return;
        }
        String receiveId = ChannelHttpSupport.requireNonBlank(
                firstNonBlank(config.getDefaultReceiveId(), card.getScopeKey()),
                "receiveId"
        );
        String receiveIdType = firstNonBlank(config.getDefaultReceiveIdType(), "chat_id");
        sendOpenApiMessage(receiveId, receiveIdType, "interactive", JsonCodec.toJson(cardNode));
    }

    @Override
    public WebhookResponse handleWebhook(WebhookRequest request, ChannelGateway gateway) {
        if (request == null || ChannelHttpSupport.trimToNull(request.getRawBody()) == null) {
            return invalidRequest("Missing webhook request body");
        }
        long nowMs = request.getReceivedAtEpochMs() > 0L ? request.getReceivedAtEpochMs() : clockEpochMs.getAsLong();
        String rawBody = request.getRawBody();

        String encryptKey = ChannelHttpSupport.trimToNull(config.getEncryptKey());
        String sigHeader = ChannelHttpSupport.trimToNull(request.header("X-Lark-Signature"));
        if (encryptKey != null && (sigHeader != null || config.isRequireEventSignature())) {
            String tsHeader = ChannelHttpSupport.trimToNull(request.header("X-Lark-Request-Timestamp"));
            String nonce = request.header("X-Lark-Request-Nonce");
            if (sigHeader == null || tsHeader == null) {
                return unauthorized("Missing Feishu signature headers");
            }
            long tsEpochMs = parseTimestampEpochMs(tsHeader);
            if (tsEpochMs < 0L || (config.getReplayWindowMs() > 0L
                    && Math.abs(nowMs - tsEpochMs) > config.getReplayWindowMs())) {
                return unauthorized("Feishu webhook timestamp outside replay window");
            }
            String expectedSig = ChannelCryptoSupport.feishuEventSignature(tsHeader, nonce, encryptKey, rawBody);
            if (!ChannelCryptoSupport.constantTimeEquals(expectedSig, sigHeader)) {
                return unauthorized("Invalid Feishu event signature");
            }
        }

        JsonNode root;
        try {
            root = JsonCodec.readTree(rawBody);
        } catch (Exception ex) {
            return invalidRequest("Malformed Feishu JSON payload");
        }

        if (root.hasNonNull("encrypt")) {
            if (encryptKey == null) {
                return unauthorized("Received encrypted Feishu payload without encryptKey configured");
            }
            try {
                String decrypted = ChannelCryptoSupport.decryptFeishuAesCbc(encryptKey, root.get("encrypt").asText());
                root = JsonCodec.readTree(decrypted);
            } catch (Exception ex) {
                return unauthorized("Failed to decrypt Feishu webhook payload");
            }
        }

        String expectedToken = ChannelHttpSupport.trimToNull(config.getVerificationToken());
        if (expectedToken != null) {
            String payloadToken = firstNonBlank(
                    root.path("token").asText(null),
                    root.path("header").path("token").asText(null)
            );
            if (!ChannelCryptoSupport.constantTimeEquals(expectedToken, payloadToken)) {
                return unauthorized("Invalid Feishu verification token");
            }
        }

        if ("url_verification".equals(root.path("type").asText())) {
            ObjectNode challengeResp = JsonCodec.createObjectNode();
            challengeResp.put("challenge", root.path("challenge").asText(""));
            return WebhookResponse.builder()
                    .statusCode(200)
                    .eventKind(WebhookResponse.EventKind.CHALLENGE)
                    .body(JsonCodec.toJson(challengeResp))
                    .build();
        }

        String eventType = root.path("header").path("event_type").asText(null);
        if ("im.message.receive_v1".equals(eventType)) {
            return dispatchInboundEvent(root, gateway, nowMs);
        }
        if ("card.action.trigger".equals(eventType) || root.has("action") || root.path("event").has("action")) {
            return dispatchCardCallback(root, gateway, nowMs);
        }

        return WebhookResponse.builder()
                .statusCode(200)
                .eventKind(WebhookResponse.EventKind.IGNORED)
                .body("{\"ok\":true}")
                .build();
    }

    public String getOrRefreshTenantAccessToken() {
        long now = clockEpochMs.getAsLong();
        synchronized (tokenLock) {
            if (cachedTenantToken != null && now + config.getTokenRefreshSkewMs() < tokenExpiresAtEpochMs) {
                return cachedTenantToken;
            }
            String appId = ChannelHttpSupport.requireNonBlank(config.getAppId(), "feishu appId");
            String appSecret = ChannelHttpSupport.requireNonBlank(config.getAppSecret(), "feishu appSecret");
            ObjectNode body = JsonCodec.createObjectNode();
            body.put("app_id", appId);
            body.put("app_secret", appSecret);
            String url = ChannelHttpSupport.stripTrailingSlashes(config.getApiBaseUrl())
                    + "/open-apis/auth/v3/tenant_access_token/internal";
            JsonNode response = ChannelHttpSupport.postJson(httpClient, url, null, body);
            assertFeishuSuccess(response, "obtain tenant_access_token");
            String token = ChannelHttpSupport.requireNonBlank(
                    response.path("tenant_access_token").asText(null),
                    "tenant_access_token"
            );
            long expireSeconds = response.path("expire").asLong(7200L);
            this.cachedTenantToken = token;
            this.tokenExpiresAtEpochMs = now + Math.max(1L, expireSeconds) * 1000L;
            return token;
        }
    }

    private void sendOpenApiMessage(String receiveId, String receiveIdType, String msgType, String contentJson) {
        String token = getOrRefreshTenantAccessToken();
        String url = ChannelHttpSupport.stripTrailingSlashes(config.getApiBaseUrl())
                + "/open-apis/im/v1/messages?receive_id_type="
                + ChannelCryptoSupport.urlEncodeUtf8(receiveIdType);
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Authorization", "Bearer " + token);

        ObjectNode body = JsonCodec.createObjectNode();
        body.put("receive_id", receiveId);
        body.put("msg_type", msgType);
        body.put("content", contentJson);

        JsonNode response = ChannelHttpSupport.postJson(httpClient, url, headers, body);
        assertFeishuSuccess(response, "send OpenAPI message");
    }

    private WebhookResponse dispatchInboundEvent(JsonNode root, ChannelGateway gateway, long nowMs) {
        if (gateway == null) {
            throw new IllegalArgumentException("channelGateway must not be null");
        }
        JsonNode event = root.path("event");
        JsonNode senderIds = event.path("sender").path("sender_id");
        String senderId = firstNonBlank(
                senderIds.path("open_id").asText(null),
                senderIds.path("user_id").asText(null),
                senderIds.path("union_id").asText(null)
        );
        JsonNode msgNode = event.path("message");
        String chatId = ChannelHttpSupport.trimToNull(msgNode.path("chat_id").asText(null));
        String messageId = ChannelHttpSupport.trimToNull(msgNode.path("message_id").asText(null));
        String msgType = ChannelHttpSupport.trimToNull(msgNode.path("message_type").asText(null));
        String rawContent = msgNode.path("content").asText("");
        String text = extractFeishuText(msgType, rawContent);

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (chatId != null) {
            metadata.put("chatId", chatId);
        }
        if (msgType != null) {
            metadata.put("messageType", msgType);
        }
        metadata.put("eventId", root.path("header").path("event_id").asText(""));

        ChannelGateway.InboundDispatchResult result = gateway.receiveInbound(
                InboundChannelMessage.builder()
                        .messageId(messageId)
                        .endpointId(endpointId())
                        .senderId(firstNonBlank(senderId, chatId))
                        .sessionId(chatId)
                        .scopeKey(chatId)
                        .text(text)
                        .receivedAtEpochMs(nowMs)
                        .metadata(metadata)
                        .build()
        );
        return WebhookResponse.builder()
                .statusCode(200)
                .eventKind(WebhookResponse.EventKind.MESSAGE)
                .inboundResult(result)
                .body("{\"ok\":true}")
                .build();
    }

    private WebhookResponse dispatchCardCallback(JsonNode root, ChannelGateway gateway, long nowMs) {
        if (gateway == null) {
            throw new IllegalArgumentException("channelGateway must not be null");
        }
        JsonNode event = root.path("event");
        JsonNode actionNode = event.has("action") ? event.path("action") : root.path("action");
        JsonNode valueNode = actionNode.path("value");

        String cardId = ChannelHttpSupport.trimToNull(valueNode.path("cardId").asText(null));
        String optionId = firstNonBlank(
                valueNode.path("optionId").asText(null),
                valueNode.path("selectedOptionId").asText(null)
        );
        String escalationId = ChannelHttpSupport.trimToNull(valueNode.path("escalationId").asText(null));
        long expectedVersion = valueNode.path("expectedVersion").asLong(0L);
        String overrideScope = ChannelHttpSupport.trimToNull(valueNode.path("overrideScope").asText(null));
        String token = firstNonBlank(
                valueNode.path("token").asText(null),
                actionNode.path("option").asText(null)
        );
        CardCallbackCodec.CardOptionBinding decoded = callbackCodec.decode(token);
        if (decoded != null) {
            if (cardId == null) {
                cardId = decoded.getCardId();
            }
            if (optionId == null) {
                optionId = decoded.getOptionId();
            }
            if (escalationId == null) {
                escalationId = decoded.getEscalationId();
            }
            if (expectedVersion <= 0L) {
                expectedVersion = decoded.getExpectedVersion();
            }
            if (overrideScope == null) {
                overrideScope = decoded.getOverrideScope().name();
            }
        }
        if (cardId == null || optionId == null) {
            return invalidRequest("Missing cardId or optionId in Feishu card action");
        }
        String responderId = firstNonBlank(
                event.path("operator").path("open_id").asText(null),
                event.path("operator").path("user_id").asText(null),
                root.path("open_id").asText(null),
                root.path("user_id").asText(null)
        );
        String waitId = ChannelHttpSupport.trimToNull(valueNode.path("waitId").asText(null));
        String comment = ChannelHttpSupport.trimToNull(actionNode.path("form_value").path("comment").asText(null));

        ChannelGateway.EscalationCallbackResult result = gateway.handleEscalationCallback(
                EscalationCallback.builder()
                        .cardId(cardId)
                        .escalationId(escalationId)
                        .expectedVersion(expectedVersion)
                        .overrideScope(overrideScope)
                        .waitId(waitId)
                        .endpointId(endpointId())
                        .responderId(responderId)
                        .responderActor(responderId == null ? null : HarnessActor.human(responderId))
                        .selectedOptionId(optionId)
                        .comment(comment)
                        .respondedAtEpochMs(nowMs)
                        .build()
        );

        boolean accepted = result.getStatus() == ChannelGateway.EscalationCallbackResult.Status.APPLIED;
        boolean stale = CardCallbackCodec.isStaleOrConflict(result);
        String resolvedChannel = firstNonBlank(result.getResolvedChannel(), valueNode.path("resolvedChannel").asText(null));
        ObjectNode toastBody = JsonCodec.createObjectNode();
        ObjectNode toast = toastBody.putObject("toast");
        toast.put("type", accepted ? "success" : "warning");
        if (stale) {
            String staleMsg = CardCallbackCodec.resolveStaleFeedback(result, resolvedChannel, java.util.Locale.CHINA);
            toast.put("content", staleMsg);
            toastBody.put("errorCode", CardCallbackCodec.resolveConflictErrorCode(result));
            toastBody.put("cardInvalidated", true);
            if (resolvedChannel != null) {
                toastBody.put("resolvedChannel", resolvedChannel);
            }
        } else {
            toast.put("content", firstNonBlank(result.getReason(), accepted ? "Recorded" : "Rejected"));
        }

        return WebhookResponse.builder()
                .statusCode(200)
                .eventKind(WebhookResponse.EventKind.ESCALATION_CALLBACK)
                .callbackResult(result)
                .body(JsonCodec.toJson(toastBody))
                .build();
    }

    private void applyWebhookSignature(ObjectNode payload) {
        String secret = ChannelHttpSupport.trimToNull(config.getWebhookSecret());
        if (secret != null) {
            long tsSec = clockEpochMs.getAsLong() / 1000L;
            payload.put("timestamp", String.valueOf(tsSec));
            payload.put("sign", ChannelCryptoSupport.feishuWebhookSign(tsSec, secret));
        }
    }

    private ObjectNode buildInteractiveCard(EscalationOptionCard card) {
        ObjectNode cardNode = JsonCodec.createObjectNode();
        cardNode.putObject("config").put("wide_screen_mode", true);
        ObjectNode header = cardNode.putObject("header");
        header.put("template", "orange");
        ObjectNode title = header.putObject("title");
        title.put("tag", "plain_text");
        title.put("content", firstNonBlank(card.getTitle(), "Human Escalation"));

        ArrayNode elements = cardNode.putArray("elements");
        StringBuilder bodyText = new StringBuilder();
        if (card.getQuestion() != null) {
            bodyText.append("**").append(card.getQuestion()).append("**");
        }
        if (card.getReason() != null && !card.getReason().trim().isEmpty()) {
            if (bodyText.length() > 0) {
                bodyText.append("\n");
            }
            bodyText.append(card.getReason());
        }
        ObjectNode markdownDiv = elements.addObject();
        markdownDiv.put("tag", "div");
        ObjectNode textNode = markdownDiv.putObject("text");
        textNode.put("tag", "lark_md");
        textNode.put("content", bodyText.length() > 0 ? bodyText.toString() : "Please choose an escalation option.");

        List<EscalationOptionCard.EscalationOption> options = card.getOptions();
        if (options != null && !options.isEmpty()) {
            ObjectNode actionBlock = elements.addObject();
            actionBlock.put("tag", "action");
            ArrayNode actions = actionBlock.putArray("actions");
            for (EscalationOptionCard.EscalationOption option : options) {
                if (option == null || ChannelHttpSupport.trimToNull(option.getOptionId()) == null) {
                    continue;
                }
                ObjectNode button = actions.addObject();
                button.put("tag", "button");
                button.put("type", option.isRecommended() ? "primary" : "default");
                ObjectNode btnText = button.putObject("text");
                btnText.put("tag", "plain_text");
                btnText.put("content", firstNonBlank(option.getLabel(), option.getOptionId()));
                ObjectNode value = button.putObject("value");
                value.put("cardId", card.getCardId());
                if (card.getEscalationId() != null) {
                    value.put("escalationId", card.getEscalationId());
                }
                if (card.getExpectedVersion() > 0L) {
                    value.put("expectedVersion", card.getExpectedVersion());
                }
                String optScope = firstNonBlank(option.getOverrideScope(), card.getOverrideScope());
                if (optScope != null) {
                    value.put("overrideScope", optScope);
                }
                if (card.getWaitId() != null) {
                    value.put("waitId", card.getWaitId());
                }
                if (card.getTaskId() != null) {
                    value.put("taskId", card.getTaskId());
                }
                if (card.getExecutionId() != null) {
                    value.put("executionId", card.getExecutionId());
                }
                value.put("optionId", option.getOptionId());
                value.put("token", callbackCodec.encodeForCard(card, option));
            }
        }
        return cardNode;
    }

    private static String extractFeishuText(String msgType, String rawContent) {
        if ("text".equals(msgType) && rawContent != null && rawContent.trim().startsWith("{")) {
            try {
                JsonNode parsed = JsonCodec.readTree(rawContent);
                String text = parsed.path("text").asText(null);
                if (text != null) {
                    return text;
                }
            } catch (Exception ignored) {
                return rawContent;
            }
        }
        return rawContent == null ? "" : rawContent;
    }

    private static void assertFeishuSuccess(JsonNode response, String operation) {
        if (response == null) {
            return;
        }
        if (response.has("code") && response.get("code").asInt() != 0) {
            int code = response.get("code").asInt();
            String msg = response.path("msg").asText("Feishu API error");
            throw new ChannelTransportException(
                    "Feishu failed to " + operation + ": " + msg + " (code=" + code + ")",
                    0,
                    String.valueOf(code)
            );
        }
        if (response.has("StatusCode") && response.get("StatusCode").asInt() != 0) {
            int code = response.get("StatusCode").asInt();
            String msg = response.path("StatusMessage").asText("Feishu webhook error");
            throw new ChannelTransportException(
                    "Feishu webhook failed to " + operation + ": " + msg + " (StatusCode=" + code + ")",
                    0,
                    String.valueOf(code)
            );
        }
    }

    private static long parseTimestampEpochMs(String raw) {
        try {
            long value = Long.parseLong(raw.trim());
            return value < 10_000_000_000L ? value * 1000L : value;
        } catch (NumberFormatException ex) {
            return -1L;
        }
    }

    private static WebhookResponse unauthorized(String error) {
        ObjectNode body = JsonCodec.createObjectNode();
        body.put("error", error);
        return WebhookResponse.builder()
                .statusCode(401)
                .eventKind(WebhookResponse.EventKind.UNAUTHORIZED)
                .body(JsonCodec.toJson(body))
                .build();
    }

    private static WebhookResponse invalidRequest(String error) {
        ObjectNode body = JsonCodec.createObjectNode();
        body.put("error", error);
        return WebhookResponse.builder()
                .statusCode(400)
                .eventKind(WebhookResponse.EventKind.INVALID_REQUEST)
                .body(JsonCodec.toJson(body))
                .build();
    }

    private static String firstNonBlank(String... candidates) {
        if (candidates == null) {
            return null;
        }
        for (String candidate : candidates) {
            String trimmed = ChannelHttpSupport.trimToNull(candidate);
            if (trimmed != null) {
                return trimmed;
            }
        }
        return null;
    }
}
