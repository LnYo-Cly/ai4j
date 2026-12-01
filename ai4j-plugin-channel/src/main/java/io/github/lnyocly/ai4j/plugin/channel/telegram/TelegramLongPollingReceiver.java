package io.github.lnyocly.ai4j.plugin.channel.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.plugin.channel.CardCallbackCodec;
import io.github.lnyocly.ai4j.plugin.channel.ChannelHttpSupport;
import io.github.lnyocly.ai4j.plugin.channel.ChannelInboundMessage;
import io.github.lnyocly.ai4j.plugin.channel.ChannelInboundMessageHandler;
import io.github.lnyocly.ai4j.plugin.channel.ChannelInboundReceiver;
import io.github.lnyocly.ai4j.plugin.channel.ChannelReceiverHealth;
import io.github.lnyocly.ai4j.plugin.channel.ChannelReconnectBackoff;
import io.github.lnyocly.ai4j.plugin.channel.ChannelTransportException;
import io.github.lnyocly.ai4j.plugin.channel.ReceiverStatus;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * Outbound no-public-IP Telegram Bot API {@code getUpdates} long-polling receiver.
 *
 * <p>Polls {@code getUpdates?offset=...&timeout=...&allowed_updates=["message","callback_query"]}
 * on a dedicated daemon thread, monotonically tracks {@code update_id + 1} offsets, normalizes
 * text messages and interactive {@code callback_query} events into {@link ChannelInboundMessage},
 * and applies exponential backoff on transient failures.</p>
 */
public class TelegramLongPollingReceiver implements ChannelInboundReceiver {

    private static final Logger log = LoggerFactory.getLogger(TelegramLongPollingReceiver.class);
    private static final String ALLOWED_UPDATES_JSON = "[\"message\",\"callback_query\"]";
    private static final long STOP_JOIN_TIMEOUT_MS = 3_000L;

    private final TelegramChannelConfig config;
    private final OkHttpClient pollClient;
    private final LongSupplier clockEpochMs;
    private final ChannelReconnectBackoff backoff;
    private final CardCallbackCodec callbackCodec;
    private final LongSupplier initialOffsetSupplier;
    private final LongConsumer offsetConsumer;

    private final AtomicLong nextOffset = new AtomicLong(0L);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<ReceiverStatus> statusRef = new AtomicReference<ReceiverStatus>(ReceiverStatus.STOPPED);
    private final AtomicLong lastConnectedAt = new AtomicLong(0L);
    private final AtomicLong lastEventAt = new AtomicLong(0L);
    private final AtomicReference<String> lastError = new AtomicReference<String>(null);
    private final AtomicInteger reconnectAttempts = new AtomicInteger(0);
    private final AtomicReference<Call> inFlightCall = new AtomicReference<Call>(null);
    private final Object lifecycleLock = new Object();

    private Thread workerThread;

    public TelegramLongPollingReceiver(TelegramChannelConfig config) {
        this(config, null, null, null, null, null, null);
    }

    public TelegramLongPollingReceiver(TelegramChannelConfig config,
                                       OkHttpClient httpClient,
                                       ChannelReconnectBackoff backoff) {
        this(config, httpClient, System::currentTimeMillis, backoff, new CardCallbackCodec(), null, null);
    }

    public TelegramLongPollingReceiver(TelegramChannelConfig config,
                                       OkHttpClient httpClient,
                                       LongSupplier clockEpochMs,
                                       ChannelReconnectBackoff backoff,
                                       CardCallbackCodec callbackCodec,
                                       LongSupplier initialOffsetSupplier,
                                       LongConsumer offsetConsumer) {
        if (config == null) {
            throw new IllegalArgumentException("telegram config must not be null");
        }
        this.config = config.toBuilder().build();
        this.clockEpochMs = clockEpochMs == null ? System::currentTimeMillis : clockEpochMs;
        this.backoff = backoff == null ? new ChannelReconnectBackoff() : backoff;
        this.callbackCodec = callbackCodec == null ? new CardCallbackCodec() : callbackCodec;
        this.initialOffsetSupplier = initialOffsetSupplier;
        this.offsetConsumer = offsetConsumer;
        int pollSeconds = resolvePollTimeoutSeconds(this.config);
        OkHttpClient baseClient = httpClient == null ? ChannelHttpSupport.defaultClient() : httpClient;
        long effectiveReadTimeoutSec = Math.max(45L, pollSeconds + 15L);
        this.pollClient = baseClient.newBuilder()
                .readTimeout(effectiveReadTimeoutSec, TimeUnit.SECONDS)
                .build();
        if (this.initialOffsetSupplier != null) {
            long loaded = this.initialOffsetSupplier.getAsLong();
            if (loaded > 0L) {
                this.nextOffset.set(loaded);
            }
        }
    }

    @Override
    public String channelId() {
        String id = ChannelHttpSupport.trimToNull(config.getEndpointId());
        return id == null ? "telegram" : id;
    }

    @Override
    public void start(ChannelInboundMessageHandler handler) {
        if (handler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        ChannelHttpSupport.requireNonBlank(config.getBotToken(), "telegram botToken");
        ChannelHttpSupport.requireNonBlank(config.getApiBaseUrl(), "telegram apiBaseUrl");

        synchronized (lifecycleLock) {
            if (running.get()) {
                return;
            }
            if (initialOffsetSupplier != null && nextOffset.get() == 0L) {
                long loaded = initialOffsetSupplier.getAsLong();
                if (loaded > 0L) {
                    nextOffset.set(loaded);
                }
            }
            running.set(true);
            lastError.set(null);
            reconnectAttempts.set(0);
            statusRef.set(ReceiverStatus.CONNECTING);
            Thread thread = new Thread(() -> pollLoop(handler), "ai4j-telegram-poll-" + channelId());
            thread.setDaemon(true);
            this.workerThread = thread;
            thread.start();
        }
    }

    @Override
    public void stop() {
        Thread threadToJoin;
        synchronized (lifecycleLock) {
            running.set(false);
            statusRef.set(ReceiverStatus.STOPPED);
            Call call = inFlightCall.getAndSet(null);
            if (call != null) {
                call.cancel();
            }
            threadToJoin = this.workerThread;
            this.workerThread = null;
            if (threadToJoin != null) {
                threadToJoin.interrupt();
            }
        }
        if (threadToJoin != null && threadToJoin != Thread.currentThread()) {
            try {
                threadToJoin.join(STOP_JOIN_TIMEOUT_MS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public ReceiverStatus status() {
        return statusRef.get();
    }

    @Override
    public ChannelReceiverHealth health() {
        return ChannelReceiverHealth.builder()
                .channelId(channelId())
                .status(statusRef.get())
                .lastConnectedAt(lastConnectedAt.get())
                .lastEventAt(lastEventAt.get())
                .lastError(lastError.get())
                .reconnectAttempts(reconnectAttempts.get())
                .build();
    }

    public long getNextOffset() {
        return nextOffset.get();
    }

    public void setNextOffset(long offset) {
        if (offset >= 0L) {
            nextOffset.set(offset);
        }
    }

    private void pollLoop(ChannelInboundMessageHandler handler) {
        while (running.get()) {
            try {
                JsonNode response = fetchUpdates();
                if (!running.get()) {
                    break;
                }
                assertTelegramOk(response);
                statusRef.set(ReceiverStatus.CONNECTED);
                lastConnectedAt.set(clockEpochMs.getAsLong());
                reconnectAttempts.set(0);
                lastError.set(null);

                JsonNode updates = response.path("result");
                if (updates.isArray() && updates.size() > 0) {
                    for (JsonNode update : updates) {
                        if (!running.get()) {
                            break;
                        }
                        handleSingleUpdate(update, handler);
                    }
                }
            } catch (Exception ex) {
                if (!running.get()) {
                    break;
                }
                int attempt = reconnectAttempts.incrementAndGet();
                lastError.set(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
                statusRef.set(ReceiverStatus.RECONNECTING);
                long delayMs = backoff.nextDelayMs(attempt);
                log.warn("Telegram long-polling error for channel={} (attempt={}, retryInMs={}): {}",
                        channelId(), attempt, delayMs, ex.getMessage());
                if (!sleepInterruptibly(delayMs)) {
                    break;
                }
            }
        }
        statusRef.set(ReceiverStatus.STOPPED);
    }

    private JsonNode fetchUpdates() throws IOException {
        HttpUrl url = buildGetUpdatesUrl(nextOffset.get());
        Request request = new Request.Builder()
                .url(url)
                .get()
                .build();
        Call call = pollClient.newCall(request);
        inFlightCall.set(call);
        try (Response response = call.execute()) {
            ResponseBody body = response.body();
            String raw = body == null ? "" : body.string();
            if (!response.isSuccessful()) {
                throw new ChannelTransportException(
                        response.code(),
                        "Telegram getUpdates HTTP " + response.code() + ": " + raw
                );
            }
            if (raw.trim().isEmpty()) {
                return JsonCodec.createObjectNode();
            }
            return JsonCodec.readTree(raw);
        } finally {
            inFlightCall.compareAndSet(call, null);
        }
    }

    private HttpUrl buildGetUpdatesUrl(long offset) {
        String base = ChannelHttpSupport.stripTrailingSlashes(config.getApiBaseUrl());
        String token = ChannelHttpSupport.requireNonBlank(config.getBotToken(), "telegram botToken");
        HttpUrl parsed = HttpUrl.parse(base + "/bot" + token + "/getUpdates");
        if (parsed == null) {
            throw new IllegalArgumentException("Invalid Telegram API base URL: " + base);
        }
        HttpUrl.Builder builder = parsed.newBuilder()
                .addQueryParameter("offset", String.valueOf(Math.max(0L, offset)))
                .addQueryParameter("timeout", String.valueOf(resolvePollTimeoutSeconds(config)))
                .addQueryParameter("allowed_updates", ALLOWED_UPDATES_JSON);
        if (config.getPollLimit() > 0) {
            builder.addQueryParameter("limit", String.valueOf(config.getPollLimit()));
        }
        return builder.build();
    }

    private void handleSingleUpdate(JsonNode update, ChannelInboundMessageHandler handler) {
        if (update == null || update.isMissingNode()) {
            return;
        }
        long updateId = update.path("update_id").asLong(-1L);
        if (updateId >= 0L) {
            advanceOffset(updateId + 1L);
        }
        ChannelInboundMessage message = parseUpdate(update, updateId);
        if (message == null) {
            return;
        }
        lastEventAt.set(message.getReceivedAtEpochMs());
        try {
            handler.onMessage(message);
        } catch (Exception ex) {
            log.warn("Telegram inbound handler threw exception for channel={} eventId={}: {}",
                    channelId(), message.getEventId(), ex.getMessage(), ex);
        }
    }

    private ChannelInboundMessage parseUpdate(JsonNode update, long updateId) {
        long nowMs = clockEpochMs.getAsLong();
        String rawPayload = JsonCodec.toJson(update);
        if (update.has("callback_query") && update.path("callback_query").isObject()) {
            return parseCallbackQuery(update.path("callback_query"), updateId, rawPayload, nowMs);
        }
        JsonNode msgNode = update.has("message") ? update.path("message")
                : (update.has("edited_message") ? update.path("edited_message") : null);
        if (msgNode != null && msgNode.isObject()) {
            return parseMessage(msgNode, updateId, rawPayload, nowMs);
        }
        return null;
    }

    private ChannelInboundMessage parseMessage(JsonNode msgNode, long updateId, String rawPayload, long nowMs) {
        String chatId = ChannelHttpSupport.trimToNull(msgNode.path("chat").path("id").asText(null));
        if (!isChatAllowed(chatId)) {
            return null;
        }
        String text = firstNonBlank(msgNode.path("text").asText(null), msgNode.path("caption").asText(null));
        if (text == null) {
            return null;
        }
        JsonNode fromNode = msgNode.path("from");
        String senderId = firstNonBlank(fromNode.path("id").asText(null), chatId);
        String senderName = resolveSenderName(fromNode);
        String messageId = ChannelHttpSupport.trimToNull(msgNode.path("message_id").asText(null));
        String eventId = updateId >= 0L ? String.valueOf(updateId) : messageId;

        return ChannelInboundMessage.builder()
                .channelId(channelId())
                .eventId(eventId)
                .conversationId(chatId)
                .senderId(senderId)
                .senderName(senderName)
                .text(text)
                .replyToken(messageId)
                .messageId(messageId)
                .rawPayload(rawPayload)
                .receivedAtEpochMs(nowMs)
                .build();
    }

    private ChannelInboundMessage parseCallbackQuery(JsonNode query, long updateId, String rawPayload, long nowMs) {
        String chatId = ChannelHttpSupport.trimToNull(query.path("message").path("chat").path("id").asText(null));
        if (!isChatAllowed(chatId)) {
            return null;
        }
        String queryId = ChannelHttpSupport.trimToNull(query.path("id").asText(null));
        String data = ChannelHttpSupport.trimToNull(query.path("data").asText(null));
        JsonNode fromNode = query.path("from");
        String senderId = firstNonBlank(fromNode.path("id").asText(null), chatId);
        String senderName = resolveSenderName(fromNode);
        String messageId = firstNonBlank(query.path("message").path("message_id").asText(null), queryId);
        String eventId = updateId >= 0L ? String.valueOf(updateId) : queryId;

        Map<String, Object> cardAction = new LinkedHashMap<String, Object>();
        if (queryId != null) {
            cardAction.put("callbackQueryId", queryId);
        }
        if (data != null) {
            cardAction.put("data", data);
            CardCallbackCodec.CardOptionBinding binding = callbackCodec.decode(data);
            if (binding != null) {
                cardAction.put("cardId", binding.getCardId());
                cardAction.put("optionId", binding.getOptionId());
            } else if (data.startsWith("{") && data.endsWith("}")) {
                try {
                    JsonNode parsed = JsonCodec.readTree(data);
                    if (parsed.isObject()) {
                        Iterator<Map.Entry<String, JsonNode>> fields = parsed.fields();
                        while (fields.hasNext()) {
                            Map.Entry<String, JsonNode> entry = fields.next();
                            cardAction.put(entry.getKey(), jsonNodeToSimpleValue(entry.getValue()));
                        }
                    }
                } catch (Exception ignored) {
                    // Keep raw callback data string when not structured JSON.
                }
            }
        }

        return ChannelInboundMessage.builder()
                .channelId(channelId())
                .eventId(eventId)
                .conversationId(firstNonBlank(chatId, senderId))
                .senderId(senderId)
                .senderName(senderName)
                .text(data == null ? "" : data)
                .replyToken(queryId)
                .messageId(messageId)
                .cardAction(cardAction)
                .rawPayload(rawPayload)
                .receivedAtEpochMs(nowMs)
                .build();
    }

    private void advanceOffset(long candidateOffset) {
        long prev;
        do {
            prev = nextOffset.get();
            if (candidateOffset <= prev) {
                return;
            }
        } while (!nextOffset.compareAndSet(prev, candidateOffset));
        if (offsetConsumer != null) {
            try {
                offsetConsumer.accept(candidateOffset);
            } catch (Exception ex) {
                log.warn("Failed to persist Telegram offset={} for channel={}: {}",
                        candidateOffset, channelId(), ex.getMessage());
            }
        }
    }

    private boolean isChatAllowed(String chatId) {
        List<String> allowed = config.getAllowedChatIds();
        if (allowed == null || allowed.isEmpty()) {
            return true;
        }
        return chatId != null && allowed.contains(chatId);
    }

    private boolean sleepInterruptibly(long delayMs) {
        if (delayMs <= 0L) {
            return running.get();
        }
        try {
            Thread.sleep(delayMs);
            return running.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static int resolvePollTimeoutSeconds(TelegramChannelConfig cfg) {
        if (cfg.getPollTimeoutSeconds() > 0) {
            return cfg.getPollTimeoutSeconds();
        }
        return Math.max(0, cfg.getLongPollTimeoutSeconds());
    }

    private static void assertTelegramOk(JsonNode response) {
        if (response != null && response.has("ok") && !response.get("ok").asBoolean(true)) {
            int code = response.path("error_code").asInt(0);
            String desc = response.path("description").asText("Telegram API error");
            throw new ChannelTransportException(
                    "Telegram getUpdates failed: " + desc + " (error_code=" + code + ")",
                    code,
                    String.valueOf(code)
            );
        }
    }

    private static String resolveSenderName(JsonNode fromNode) {
        if (fromNode == null || fromNode.isMissingNode()) {
            return null;
        }
        String username = ChannelHttpSupport.trimToNull(fromNode.path("username").asText(null));
        if (username != null) {
            return username;
        }
        String first = ChannelHttpSupport.trimToNull(fromNode.path("first_name").asText(null));
        String last = ChannelHttpSupport.trimToNull(fromNode.path("last_name").asText(null));
        if (first != null && last != null) {
            return first + " " + last;
        }
        return first != null ? first : last;
    }

    private static Object jsonNodeToSimpleValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isBoolean()) {
            return Boolean.valueOf(node.asBoolean());
        }
        if (node.isIntegralNumber()) {
            return Long.valueOf(node.asLong());
        }
        if (node.isFloatingPointNumber()) {
            return Double.valueOf(node.asDouble());
        }
        return JsonCodec.toJson(node);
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
