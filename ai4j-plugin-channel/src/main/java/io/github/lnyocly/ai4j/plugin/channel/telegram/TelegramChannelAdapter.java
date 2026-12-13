package io.github.lnyocly.ai4j.plugin.channel.telegram;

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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Telegram {@link ChannelEndpointAdapter} supporting {@code sendMessage}, InlineKeyboard escalation cards
 * with {@code <= 64}-byte {@code callback_data}, {@code X-Telegram-Bot-Api-Secret-Token} webhook verification,
 * and monotonic {@code getUpdates} polling.
 */
public class TelegramChannelAdapter implements ChannelEndpointAdapter {

    private static final Logger log = LoggerFactory.getLogger(TelegramChannelAdapter.class);
    private static final String TELEGRAM_SECRET_HEADER = "X-Telegram-Bot-Api-Secret-Token";

    private final TelegramChannelConfig config;
    private final OkHttpClient httpClient;
    private final LongSupplier clockEpochMs;
    private final CardCallbackCodec callbackCodec;
    private final AtomicLong nextUpdateOffset = new AtomicLong(0L);

    public TelegramChannelAdapter(TelegramChannelConfig config) {
        this(config, ChannelHttpSupport.defaultClient(), System::currentTimeMillis, new CardCallbackCodec());
    }

    public TelegramChannelAdapter(TelegramChannelConfig config, OkHttpClient httpClient) {
        this(config, httpClient, System::currentTimeMillis, new CardCallbackCodec());
    }

    public TelegramChannelAdapter(TelegramChannelConfig config,
                                  OkHttpClient httpClient,
                                  LongSupplier clockEpochMs) {
        this(config, httpClient, clockEpochMs, new CardCallbackCodec());
    }

    public TelegramChannelAdapter(TelegramChannelConfig config,
                                  OkHttpClient httpClient,
                                  LongSupplier clockEpochMs,
                                  CardCallbackCodec callbackCodec) {
        if (config == null) {
            throw new IllegalArgumentException("telegram config must not be null");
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
        return ChannelType.TELEGRAM;
    }

    @Override
    public ChannelEndpoint toChannelEndpoint() {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("apiBaseUrl", config.getApiBaseUrl());
        if (config.getDefaultChatId() != null) {
            metadata.put("defaultChatId", config.getDefaultChatId());
        }
        return ChannelEndpoint.builder()
                .endpointId(endpointId())
                .channelType(ChannelType.TELEGRAM)
                .displayName(firstNonBlank(config.getDisplayName(), "Telegram"))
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
        Map<String, Object> meta = message.getMetadata();
        String chatId = ChannelHttpSupport.requireNonBlank(
                firstNonBlank(
                        message.getRecipientId(),
                        ChannelHttpSupport.stringMeta(meta, "chatId"),
                        message.getSessionId(),
                        config.getDefaultChatId()
                ),
                "chatId"
        );
        ObjectNode body = JsonCodec.createObjectNode();
        body.put("chat_id", chatId);
        body.put("text", message.getText() == null ? "" : message.getText());
        String parseMode = ChannelHttpSupport.stringMeta(meta, "parseMode");
        if (parseMode != null) {
            body.put("parse_mode", parseMode);
        }
        JsonNode response = ChannelHttpSupport.postJson(httpClient, botMethodUrl("sendMessage"), null, body);
        assertTelegramOk(response, "sendMessage");
    }

    @Override
    public void sendEscalationCard(EscalationOptionCard card) {
        if (card == null) {
            throw new IllegalArgumentException("escalation card must not be null");
        }
        callbackCodec.registerCard(card);
        String chatId = ChannelHttpSupport.requireNonBlank(
                firstNonBlank(config.getDefaultChatId(), looksLikeTelegramChatId(card.getScopeKey()) ? card.getScopeKey() : null),
                "chatId"
        );
        ObjectNode body = JsonCodec.createObjectNode();
        body.put("chat_id", chatId);
        body.put("text", buildCardText(card));

        List<EscalationOptionCard.EscalationOption> options = card.getOptions();
        if (options != null && !options.isEmpty()) {
            ObjectNode replyMarkup = body.putObject("reply_markup");
            ArrayNode keyboard = replyMarkup.putArray("inline_keyboard");
            for (EscalationOptionCard.EscalationOption option : options) {
                if (option == null || ChannelHttpSupport.trimToNull(option.getOptionId()) == null) {
                    continue;
                }
                ArrayNode row = keyboard.addArray();
                ObjectNode button = row.addObject();
                button.put("text", firstNonBlank(option.getLabel(), option.getOptionId()));
                button.put("callback_data", callbackCodec.encodeForCard(card, option));
            }
        }
        JsonNode response = ChannelHttpSupport.postJson(httpClient, botMethodUrl("sendMessage"), null, body);
        assertTelegramOk(response, "sendEscalationCard");
    }

    @Override
    public WebhookResponse handleWebhook(WebhookRequest request, ChannelGateway gateway) {
        if (request == null || ChannelHttpSupport.trimToNull(request.getRawBody()) == null) {
            return invalidRequest("Missing webhook request body");
        }
        String expectedSecret = ChannelHttpSupport.trimToNull(config.getWebhookSecretToken());
        if (expectedSecret != null) {
            String actualSecret = ChannelHttpSupport.trimToNull(request.header(TELEGRAM_SECRET_HEADER));
            if (!ChannelCryptoSupport.constantTimeEquals(expectedSecret, actualSecret)) {
                return unauthorized("Invalid Telegram webhook secret token");
            }
        }
        JsonNode update;
        try {
            update = JsonCodec.readTree(request.getRawBody());
        } catch (Exception ex) {
            return invalidRequest("Malformed Telegram update JSON");
        }
        long nowMs = request.getReceivedAtEpochMs() > 0L ? request.getReceivedAtEpochMs() : clockEpochMs.getAsLong();
        return processUpdate(update, gateway, nowMs);
    }

    /**
     * Fetches new updates using Bot API {@code getUpdates}, advances {@code nextUpdateOffset} monotonically,
     * and routes messages and callback queries into {@link ChannelGateway}.
     */
    public List<WebhookResponse> pollOnce(ChannelGateway gateway) {
        if (gateway == null) {
            throw new IllegalArgumentException("channelGateway must not be null");
        }
        long offset = nextUpdateOffset.get();
        StringBuilder url = new StringBuilder(botMethodUrl("getUpdates"));
        url.append("?limit=").append(Math.max(1, config.getPollLimit()));
        url.append("&timeout=").append(Math.max(0, config.getPollTimeoutSeconds()));
        if (offset > 0L) {
            url.append("&offset=").append(offset);
        }
        JsonNode response = ChannelHttpSupport.getJson(httpClient, url.toString(), null);
        assertTelegramOk(response, "getUpdates");
        JsonNode updates = response.path("result");
        if (!updates.isArray() || updates.size() == 0) {
            return Collections.emptyList();
        }
        long nowMs = clockEpochMs.getAsLong();
        List<WebhookResponse> dispatched = new ArrayList<WebhookResponse>();
        for (JsonNode update : updates) {
            long updateId = update.path("update_id").asLong(-1L);
            if (updateId >= 0L) {
                advanceOffset(updateId + 1L);
            }
            dispatched.add(processUpdate(update, gateway, nowMs));
        }
        return dispatched;
    }

    public long getNextUpdateOffset() {
        return nextUpdateOffset.get();
    }

    private WebhookResponse processUpdate(JsonNode update, ChannelGateway gateway, long nowMs) {
        if (update == null || update.isMissingNode()) {
            return invalidRequest("Missing Telegram update object");
        }
        if (update.has("callback_query")) {
            return dispatchCallbackQuery(update.path("callback_query"), gateway, nowMs);
        }
        JsonNode msgNode = update.has("message") ? update.path("message")
                : (update.has("edited_message") ? update.path("edited_message") : null);
        if (msgNode != null && !msgNode.isMissingNode()) {
            return dispatchInboundMessage(msgNode, gateway, nowMs);
        }
        return WebhookResponse.builder()
                .statusCode(200)
                .eventKind(WebhookResponse.EventKind.IGNORED)
                .body("{\"ok\":true}")
                .build();
    }

    private WebhookResponse dispatchInboundMessage(JsonNode msgNode, ChannelGateway gateway, long nowMs) {
        if (gateway == null) {
            throw new IllegalArgumentException("channelGateway must not be null");
        }
        String chatId = ChannelHttpSupport.trimToNull(msgNode.path("chat").path("id").asText(null));
        if (!isChatAllowed(chatId)) {
            return forbidden("Telegram chat_id is not in allowedChatIds");
        }
        String text = firstNonBlank(msgNode.path("text").asText(null), msgNode.path("caption").asText(null));
        if (text == null) {
            return WebhookResponse.builder()
                    .statusCode(200)
                    .eventKind(WebhookResponse.EventKind.IGNORED)
                    .body("{\"ok\":true}")
                    .build();
        }
        String senderId = firstNonBlank(msgNode.path("from").path("id").asText(null), chatId);
        String messageId = ChannelHttpSupport.trimToNull(msgNode.path("message_id").asText(null));

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (chatId != null) {
            metadata.put("chatId", chatId);
        }
        String username = ChannelHttpSupport.trimToNull(msgNode.path("from").path("username").asText(null));
        if (username != null) {
            metadata.put("username", username);
        }

        ChannelGateway.InboundDispatchResult result = gateway.receiveInbound(
                InboundChannelMessage.builder()
                        .messageId(messageId)
                        .endpointId(endpointId())
                        .senderId(senderId)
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

    private WebhookResponse dispatchCallbackQuery(JsonNode query, ChannelGateway gateway, long nowMs) {
        if (gateway == null) {
            throw new IllegalArgumentException("channelGateway must not be null");
        }
        String chatId = ChannelHttpSupport.trimToNull(query.path("message").path("chat").path("id").asText(null));
        if (!isChatAllowed(chatId)) {
            return forbidden("Telegram chat_id is not in allowedChatIds");
        }
        String callbackData = ChannelHttpSupport.trimToNull(query.path("data").asText(null));
        CardCallbackCodec.CardOptionBinding binding = callbackCodec.decode(callbackData);
        if (binding == null) {
            return invalidRequest("Unrecognized Telegram escalation callback_data");
        }
        String responderId = firstNonBlank(query.path("from").path("id").asText(null), chatId);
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
        boolean stale = CardCallbackCodec.isStaleOrConflict(result);
        String resolvedChannel = ChannelHttpSupport.trimToNull(result.getResolvedChannel());
        String feedbackText = stale
                ? CardCallbackCodec.resolveStaleFeedback(result, resolvedChannel, java.util.Locale.CHINA)
                : firstNonBlank(result.getReason(),
                result.getStatus() == ChannelGateway.EscalationCallbackResult.Status.APPLIED ? "Recorded" : "Rejected");
        if (config.isAnswerCallbackQueries()) {
            String queryId = ChannelHttpSupport.trimToNull(query.path("id").asText(null));
            if (queryId != null) {
                answerCallbackQueryBestEffort(queryId, feedbackText);
            }
        }
        ObjectNode resp = JsonCodec.createObjectNode();
        resp.put("ok", !stale);
        if (stale) {
            resp.put("errorCode", CardCallbackCodec.resolveConflictErrorCode(result));
            resp.put("cardInvalidated", true);
            if (resolvedChannel != null) {
                resp.put("resolvedChannel", resolvedChannel);
            }
            resp.put("message", feedbackText);
        }
        return WebhookResponse.builder()
                .statusCode(200)
                .eventKind(WebhookResponse.EventKind.ESCALATION_CALLBACK)
                .callbackResult(result)
                .body(JsonCodec.toJson(resp))
                .build();
    }

    private void answerCallbackQueryBestEffort(String callbackQueryId, String text) {
        try {
            ObjectNode body = JsonCodec.createObjectNode();
            body.put("callback_query_id", callbackQueryId);
            if (text != null) {
                body.put("text", text.length() > 180 ? text.substring(0, 180) : text);
            }
            ChannelHttpSupport.postJson(httpClient, botMethodUrl("answerCallbackQuery"), null, body);
        } catch (Exception ex) {
            log.warn("Failed to answer Telegram callback_query_id={}: {}", callbackQueryId, ex.getMessage());
        }
    }

    private boolean isChatAllowed(String chatId) {
        List<String> allowed = config.getAllowedChatIds();
        if (allowed == null || allowed.isEmpty()) {
            return true;
        }
        return chatId != null && allowed.contains(chatId);
    }

    private void advanceOffset(long candidateOffset) {
        long prev;
        do {
            prev = nextUpdateOffset.get();
            if (candidateOffset <= prev) {
                return;
            }
        } while (!nextUpdateOffset.compareAndSet(prev, candidateOffset));
    }

    private String botMethodUrl(String method) {
        String token = ChannelHttpSupport.requireNonBlank(config.getBotToken(), "telegram botToken");
        String base = ChannelHttpSupport.stripTrailingSlashes(config.getApiBaseUrl());
        return base + "/bot" + token + "/" + method;
    }

    private static void assertTelegramOk(JsonNode response, String method) {
        if (response == null) {
            return;
        }
        if (response.has("ok") && !response.get("ok").asBoolean(true)) {
            int code = response.path("error_code").asInt(0);
            String desc = response.path("description").asText("Telegram API error");
            throw new ChannelTransportException(
                    "Telegram " + method + " failed: " + desc + " (error_code=" + code + ")",
                    code,
                    String.valueOf(code)
            );
        }
    }

    private static String buildCardText(EscalationOptionCard card) {
        StringBuilder sb = new StringBuilder();
        if (card.getTitle() != null) {
            sb.append(card.getTitle()).append("\n\n");
        }
        if (card.getQuestion() != null) {
            sb.append(card.getQuestion());
        }
        if (card.getReason() != null && !card.getReason().trim().isEmpty()) {
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append(card.getReason());
        }
        return sb.length() == 0 ? "Please choose an escalation option." : sb.toString();
    }

    private static boolean looksLikeTelegramChatId(String scopeKey) {
        String trimmed = ChannelHttpSupport.trimToNull(scopeKey);
        if (trimmed == null) {
            return false;
        }
        if (trimmed.startsWith("@")) {
            return trimmed.length() > 1;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (i == 0 && c == '-') {
                continue;
            }
            if (!Character.isDigit(c)) {
                return false;
            }
        }
        return true;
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

    private static WebhookResponse forbidden(String error) {
        ObjectNode body = JsonCodec.createObjectNode();
        body.put("error", error);
        return WebhookResponse.builder()
                .statusCode(403)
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
