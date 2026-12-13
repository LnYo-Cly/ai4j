package io.github.lnyocly.ai4j.plugin.channel.dingtalk;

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
 * DingTalk {@link ChannelEndpointAdapter} supporting Enterprise Robot OpenAPI OAuth/messages,
 * signed Custom Group Robot webhooks, {@code timestamp + "\n" + secret} HMAC verification, and ActionCards.
 */
public class DingTalkChannelAdapter implements ChannelEndpointAdapter {

    private final DingTalkChannelConfig config;
    private final OkHttpClient httpClient;
    private final LongSupplier clockEpochMs;
    private final CardCallbackCodec callbackCodec;

    private final Object tokenLock = new Object();
    private String cachedAccessToken;
    private long tokenExpiresAtEpochMs;

    public DingTalkChannelAdapter(DingTalkChannelConfig config) {
        this(config, ChannelHttpSupport.defaultClient(), System::currentTimeMillis, new CardCallbackCodec());
    }

    public DingTalkChannelAdapter(DingTalkChannelConfig config, OkHttpClient httpClient) {
        this(config, httpClient, System::currentTimeMillis, new CardCallbackCodec());
    }

    public DingTalkChannelAdapter(DingTalkChannelConfig config,
                                  OkHttpClient httpClient,
                                  LongSupplier clockEpochMs) {
        this(config, httpClient, clockEpochMs, new CardCallbackCodec());
    }

    public DingTalkChannelAdapter(DingTalkChannelConfig config,
                                  OkHttpClient httpClient,
                                  LongSupplier clockEpochMs,
                                  CardCallbackCodec callbackCodec) {
        if (config == null) {
            throw new IllegalArgumentException("dingtalk config must not be null");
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
        return ChannelType.DINGTALK;
    }

    @Override
    public ChannelEndpoint toChannelEndpoint() {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("apiBaseUrl", config.getApiBaseUrl());
        if (config.getDefaultOpenConversationId() != null) {
            metadata.put("defaultOpenConversationId", config.getDefaultOpenConversationId());
        }
        return ChannelEndpoint.builder()
                .endpointId(endpointId())
                .channelType(ChannelType.DINGTALK)
                .displayName(firstNonBlank(config.getDisplayName(), "DingTalk"))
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
            payload.put("msgtype", "text");
            payload.putObject("text").put("content", text);
            JsonNode response = ChannelHttpSupport.postJson(httpClient, signWebhookUrl(webhookUrl), null, payload);
            assertDingTalkSuccess(response, "send webhook text message");
            return;
        }
        ObjectNode msgParam = JsonCodec.createObjectNode();
        msgParam.put("content", text);
        String openConversationId = firstNonBlank(
                ChannelHttpSupport.stringMeta(meta, "openConversationId"),
                looksLikeGroupConversation(message.getRecipientId()) ? message.getRecipientId() : null,
                looksLikeGroupConversation(message.getSessionId()) ? message.getSessionId() : null,
                message.getRecipientId() == null ? config.getDefaultOpenConversationId() : null
        );
        String userId = firstNonBlank(
                ChannelHttpSupport.stringMeta(meta, "userId"),
                looksLikeGroupConversation(message.getRecipientId()) ? null : message.getRecipientId(),
                config.getDefaultUserId()
        );
        sendEnterpriseMessage(openConversationId, userId, "sampleText", msgParam);
    }

    @Override
    public void sendEscalationCard(EscalationOptionCard card) {
        if (card == null) {
            throw new IllegalArgumentException("escalation card must not be null");
        }
        callbackCodec.registerCard(card);
        String title = firstNonBlank(card.getTitle(), "Human Escalation");
        String markdownText = buildCardMarkdown(card);
        String webhookUrl = ChannelHttpSupport.trimToNull(config.getWebhookUrl());
        if (webhookUrl != null) {
            ObjectNode payload = JsonCodec.createObjectNode();
            payload.put("msgtype", "actionCard");
            ObjectNode actionCard = payload.putObject("actionCard");
            actionCard.put("title", title);
            actionCard.put("text", markdownText);
            actionCard.put("btnOrientation", "0");
            ArrayNode btns = actionCard.putArray("btns");
            List<EscalationOptionCard.EscalationOption> options = card.getOptions();
            if (options != null) {
                for (EscalationOptionCard.EscalationOption option : options) {
                    if (option == null || ChannelHttpSupport.trimToNull(option.getOptionId()) == null) {
                        continue;
                    }
                    String token = callbackCodec.encodeForCard(card, option);
                    ObjectNode btn = btns.addObject();
                    btn.put("title", firstNonBlank(option.getLabel(), option.getOptionId()));
                    btn.put("actionURL", "dtmd://dingtalkclient/sendMessage?content="
                            + ChannelCryptoSupport.urlEncodeUtf8(token));
                }
            }
            JsonNode response = ChannelHttpSupport.postJson(httpClient, signWebhookUrl(webhookUrl), null, payload);
            assertDingTalkSuccess(response, "send webhook escalation card");
            return;
        }

        ObjectNode msgParam = JsonCodec.createObjectNode();
        msgParam.put("title", title);
        msgParam.put("text", markdownText);
        List<EscalationOptionCard.EscalationOption> options = card.getOptions();
        if (options != null) {
            int idx = 1;
            for (EscalationOptionCard.EscalationOption option : options) {
                if (option == null || ChannelHttpSupport.trimToNull(option.getOptionId()) == null || idx > 5) {
                    continue;
                }
                String token = callbackCodec.encodeForCard(card, option);
                msgParam.put("actionTitle" + idx, firstNonBlank(option.getLabel(), option.getOptionId()));
                msgParam.put("actionURL" + idx, "dtmd://dingtalkclient/sendMessage?content="
                        + ChannelCryptoSupport.urlEncodeUtf8(token));
                idx++;
            }
        }
        sendEnterpriseMessage(
                firstNonBlank(config.getDefaultOpenConversationId(), card.getScopeKey()),
                config.getDefaultUserId(),
                "sampleActionCard6",
                msgParam
        );
    }

    @Override
    public WebhookResponse handleWebhook(WebhookRequest request, ChannelGateway gateway) {
        if (request == null || ChannelHttpSupport.trimToNull(request.getRawBody()) == null) {
            return invalidRequest("Missing webhook request body");
        }
        long nowMs = request.getReceivedAtEpochMs() > 0L ? request.getReceivedAtEpochMs() : clockEpochMs.getAsLong();

        String signingSecret = ChannelHttpSupport.trimToNull(config.getAppSecret());
        String sigHeader = ChannelHttpSupport.trimToNull(request.header("sign"));
        if (signingSecret != null && (sigHeader != null || config.isRequireWebhookSignature())) {
            String tsHeader = ChannelHttpSupport.trimToNull(request.header("timestamp"));
            if (sigHeader == null || tsHeader == null) {
                return unauthorized("Missing DingTalk timestamp or sign header");
            }
            long tsEpochMs;
            try {
                tsEpochMs = Long.parseLong(tsHeader);
            } catch (NumberFormatException ex) {
                return unauthorized("Invalid DingTalk timestamp header");
            }
            if (config.getReplayWindowMs() > 0L
                    && Math.abs(nowMs - tsEpochMs) > config.getReplayWindowMs()) {
                return unauthorized("DingTalk webhook timestamp outside replay window");
            }
            String expectedSign = ChannelCryptoSupport.dingTalkSign(tsEpochMs, signingSecret);
            if (!ChannelCryptoSupport.constantTimeEquals(expectedSign, sigHeader)) {
                return unauthorized("Invalid DingTalk HMAC signature");
            }
        }

        JsonNode root;
        try {
            root = JsonCodec.readTree(request.getRawBody());
        } catch (Exception ex) {
            return invalidRequest("Malformed DingTalk JSON payload");
        }

        if (isStructuredCardCallback(root)) {
            return dispatchStructuredCallback(root, gateway, nowMs);
        }

        String text = firstNonBlank(root.path("text").path("content").asText(null), root.path("content").asText(null));
        CardCallbackCodec.CardOptionBinding tokenBinding = callbackCodec.decode(text);
        if (tokenBinding != null) {
            return dispatchTokenCallback(root, tokenBinding, gateway, nowMs);
        }

        if (gateway == null) {
            throw new IllegalArgumentException("channelGateway must not be null");
        }
        String senderId = firstNonBlank(
                root.path("senderStaffId").asText(null),
                root.path("senderId").asText(null),
                root.path("senderNick").asText(null)
        );
        String conversationId = ChannelHttpSupport.trimToNull(root.path("conversationId").asText(null));
        String messageId = ChannelHttpSupport.trimToNull(root.path("msgId").asText(null));
        if (text == null && conversationId == null && senderId == null) {
            return WebhookResponse.builder()
                    .statusCode(200)
                    .eventKind(WebhookResponse.EventKind.IGNORED)
                    .body("{\"msgtype\":\"empty\"}")
                    .build();
        }
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (conversationId != null) {
            metadata.put("conversationId", conversationId);
        }
        String conversationType = ChannelHttpSupport.trimToNull(root.path("conversationType").asText(null));
        if (conversationType != null) {
            metadata.put("conversationType", conversationType);
        }

        ChannelGateway.InboundDispatchResult result = gateway.receiveInbound(
                InboundChannelMessage.builder()
                        .messageId(messageId)
                        .endpointId(endpointId())
                        .senderId(firstNonBlank(senderId, conversationId))
                        .sessionId(conversationId)
                        .scopeKey(conversationId)
                        .text(text == null ? "" : text)
                        .receivedAtEpochMs(nowMs)
                        .metadata(metadata)
                        .build()
        );
        return WebhookResponse.builder()
                .statusCode(200)
                .eventKind(WebhookResponse.EventKind.MESSAGE)
                .inboundResult(result)
                .body("{\"msgtype\":\"empty\"}")
                .build();
    }

    public String getOrRefreshAccessToken() {
        long now = clockEpochMs.getAsLong();
        synchronized (tokenLock) {
            if (cachedAccessToken != null && now + config.getTokenRefreshSkewMs() < tokenExpiresAtEpochMs) {
                return cachedAccessToken;
            }
            String appKey = ChannelHttpSupport.requireNonBlank(config.getAppKey(), "dingtalk appKey");
            String appSecret = ChannelHttpSupport.requireNonBlank(config.getAppSecret(), "dingtalk appSecret");
            ObjectNode body = JsonCodec.createObjectNode();
            body.put("appKey", appKey);
            body.put("appSecret", appSecret);
            String url = ChannelHttpSupport.stripTrailingSlashes(config.getApiBaseUrl()) + "/v1.0/oauth2/accessToken";
            JsonNode response = ChannelHttpSupport.postJson(httpClient, url, null, body);
            assertDingTalkSuccess(response, "obtain accessToken");
            String token = ChannelHttpSupport.requireNonBlank(response.path("accessToken").asText(null), "accessToken");
            long expireSeconds = response.path("expireIn").asLong(7200L);
            this.cachedAccessToken = token;
            this.tokenExpiresAtEpochMs = now + Math.max(1L, expireSeconds) * 1000L;
            return token;
        }
    }

    private void sendEnterpriseMessage(String openConversationId, String userId, String msgKey, ObjectNode msgParam) {
        String token = getOrRefreshAccessToken();
        String robotCode = ChannelHttpSupport.requireNonBlank(config.getRobotCode(), "dingtalk robotCode");
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("x-acs-dingtalk-access-token", token);

        String baseUrl = ChannelHttpSupport.stripTrailingSlashes(config.getApiBaseUrl());
        if (openConversationId != null) {
            ObjectNode body = JsonCodec.createObjectNode();
            body.put("robotCode", robotCode);
            body.put("openConversationId", openConversationId);
            body.put("msgKey", msgKey);
            body.put("msgParam", JsonCodec.toJson(msgParam));
            JsonNode res = ChannelHttpSupport.postJson(httpClient, baseUrl + "/v1.0/robot/groupMessages/send", headers, body);
            assertDingTalkSuccess(res, "send group robot message");
            return;
        }
        String resolvedUserId = ChannelHttpSupport.requireNonBlank(userId, "openConversationId or userId");
        ObjectNode body = JsonCodec.createObjectNode();
        body.put("robotCode", robotCode);
        body.putArray("userIds").add(resolvedUserId);
        body.put("msgKey", msgKey);
        body.put("msgParam", JsonCodec.toJson(msgParam));
        JsonNode res = ChannelHttpSupport.postJson(httpClient, baseUrl + "/v1.0/robot/oToMessages/batchSend", headers, body);
        assertDingTalkSuccess(res, "send batch robot message");
    }

    private String signWebhookUrl(String webhookUrl) {
        String base = ChannelHttpSupport.requireNonBlank(webhookUrl, "webhookUrl");
        String secret = ChannelHttpSupport.trimToNull(config.getWebhookSecret());
        if (secret == null) {
            return base;
        }
        long timestampMs = clockEpochMs.getAsLong();
        String sign = ChannelCryptoSupport.dingTalkSign(timestampMs, secret);
        String sep = base.indexOf('?') >= 0 ? "&" : "?";
        return base + sep + "timestamp=" + timestampMs + "&sign=" + ChannelCryptoSupport.urlEncodeUtf8(sign);
    }

    private WebhookResponse dispatchStructuredCallback(JsonNode root, ChannelGateway gateway, long nowMs) {
        if (gateway == null) {
            throw new IllegalArgumentException("channelGateway must not be null");
        }
        JsonNode contentNode = resolveCardContentNode(root);
        String cardId = firstNonBlank(
                contentNode.path("cardId").asText(null),
                root.path("cardId").asText(null),
                root.path("outTrackId").asText(null)
        );
        String optionId = firstNonBlank(
                contentNode.path("selectedOptionId").asText(null),
                contentNode.path("optionId").asText(null),
                root.path("selectedOptionId").asText(null),
                root.path("optionId").asText(null),
                firstArrayText(contentNode.path("cardPrivateData").path("actionIds"))
        );
        String escalationId = firstNonBlank(contentNode.path("escalationId").asText(null), root.path("escalationId").asText(null));
        long expectedVersion = contentNode.has("expectedVersion")
                ? contentNode.path("expectedVersion").asLong(0L)
                : root.path("expectedVersion").asLong(0L);
        String overrideScope = firstNonBlank(contentNode.path("overrideScope").asText(null), root.path("overrideScope").asText(null));
        String token = firstNonBlank(contentNode.path("token").asText(null), root.path("token").asText(null));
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
            return invalidRequest("Missing cardId or optionId in DingTalk callback");
        }
        String waitId = firstNonBlank(contentNode.path("waitId").asText(null), root.path("waitId").asText(null));
        String responderId = firstNonBlank(
                root.path("userId").asText(null),
                root.path("senderStaffId").asText(null),
                root.path("senderId").asText(null)
        );
        String comment = firstNonBlank(contentNode.path("comment").asText(null), root.path("comment").asText(null));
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
        return buildCallbackWebhookResponse(result);
    }

    private WebhookResponse dispatchTokenCallback(JsonNode root,
                                                  CardCallbackCodec.CardOptionBinding binding,
                                                  ChannelGateway gateway,
                                                  long nowMs) {
        if (gateway == null) {
            throw new IllegalArgumentException("channelGateway must not be null");
        }
        String responderId = firstNonBlank(
                root.path("senderStaffId").asText(null),
                root.path("userId").asText(null),
                root.path("senderId").asText(null)
        );
        ChannelGateway.EscalationCallbackResult result = gateway.handleEscalationCallback(
                EscalationCallback.builder()
                        .cardId(binding.getCardId())
                        .escalationId(binding.getEscalationId())
                        .expectedVersion(binding.getExpectedVersion())
                        .overrideScope(binding.getOverrideScope().name())
                        .endpointId(endpointId())
                        .responderId(responderId)
                        .responderActor(responderId == null ? null : HarnessActor.human(responderId))
                        .selectedOptionId(binding.getOptionId())
                        .respondedAtEpochMs(nowMs)
                        .build()
        );
        return buildCallbackWebhookResponse(result);
    }

    private static WebhookResponse buildCallbackWebhookResponse(ChannelGateway.EscalationCallbackResult result) {
        boolean stale = CardCallbackCodec.isStaleOrConflict(result);
        ObjectNode resp = JsonCodec.createObjectNode();
        resp.put("success", !stale);
        if (stale) {
            String resolvedChannel = result == null ? null : ChannelHttpSupport.trimToNull(result.getResolvedChannel());
            resp.put("errorCode", CardCallbackCodec.resolveConflictErrorCode(result));
            resp.put("cardInvalidated", true);
            if (resolvedChannel != null) {
                resp.put("resolvedChannel", resolvedChannel);
            }
            resp.put("message", CardCallbackCodec.resolveStaleFeedback(result, resolvedChannel, java.util.Locale.CHINA));
        }
        return WebhookResponse.builder()
                .statusCode(200)
                .eventKind(WebhookResponse.EventKind.ESCALATION_CALLBACK)
                .callbackResult(result)
                .body(JsonCodec.toJson(resp))
                .build();
    }

    private static boolean isStructuredCardCallback(JsonNode root) {
        return root.hasNonNull("outTrackId")
                || root.hasNonNull("cardId")
                || root.hasNonNull("selectedOptionId")
                || "cardCallback".equalsIgnoreCase(root.path("type").asText(""));
    }

    private static JsonNode resolveCardContentNode(JsonNode root) {
        JsonNode content = root.path("content");
        if (content.isTextual()) {
            String raw = content.asText("").trim();
            if (raw.startsWith("{")) {
                try {
                    return JsonCodec.readTree(raw);
                } catch (Exception ignored) {
                    return root;
                }
            }
        }
        return content.isObject() ? content : root;
    }

    private static String firstArrayText(JsonNode arrayNode) {
        if (arrayNode != null && arrayNode.isArray() && arrayNode.size() > 0) {
            return ChannelHttpSupport.trimToNull(arrayNode.get(0).asText(null));
        }
        return null;
    }

    private static String buildCardMarkdown(EscalationOptionCard card) {
        StringBuilder sb = new StringBuilder();
        if (card.getTitle() != null) {
            sb.append("### ").append(card.getTitle()).append("\n\n");
        }
        if (card.getQuestion() != null) {
            sb.append("**").append(card.getQuestion()).append("**\n\n");
        }
        if (card.getReason() != null) {
            sb.append(card.getReason()).append("\n\n");
        }
        List<EscalationOptionCard.EscalationOption> options = card.getOptions();
        if (options != null && !options.isEmpty()) {
            for (EscalationOptionCard.EscalationOption option : options) {
                if (option == null) {
                    continue;
                }
                sb.append("- **").append(firstNonBlank(option.getLabel(), option.getOptionId())).append("**");
                if (option.getDescription() != null) {
                    sb.append(": ").append(option.getDescription());
                }
                sb.append("\n");
            }
        }
        return sb.toString().trim();
    }

    private static boolean looksLikeGroupConversation(String id) {
        String trimmed = ChannelHttpSupport.trimToNull(id);
        return trimmed != null && trimmed.startsWith("cid");
    }

    private static void assertDingTalkSuccess(JsonNode response, String operation) {
        if (response == null) {
            return;
        }
        if (response.has("errcode") && response.get("errcode").asInt() != 0) {
            int code = response.get("errcode").asInt();
            String msg = response.path("errmsg").asText("DingTalk webhook error");
            throw new ChannelTransportException(
                    "DingTalk failed to " + operation + ": " + msg + " (errcode=" + code + ")",
                    0,
                    String.valueOf(code)
            );
        }
        if (response.has("code") && response.get("code").isTextual()) {
            String code = response.path("code").asText();
            String msg = response.path("message").asText("DingTalk API error");
            throw new ChannelTransportException(
                    "DingTalk failed to " + operation + ": " + msg + " (code=" + code + ")",
                    0,
                    code
            );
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
