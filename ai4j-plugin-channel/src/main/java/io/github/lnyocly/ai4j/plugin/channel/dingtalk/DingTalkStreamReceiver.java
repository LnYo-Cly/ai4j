package io.github.lnyocly.ai4j.plugin.channel.dingtalk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.constant.Constants;
import io.github.lnyocly.ai4j.plugin.channel.CardCallbackCodec;
import io.github.lnyocly.ai4j.plugin.channel.ChannelCryptoSupport;
import io.github.lnyocly.ai4j.plugin.channel.ChannelHttpSupport;
import io.github.lnyocly.ai4j.plugin.channel.ChannelInboundMessage;
import io.github.lnyocly.ai4j.plugin.channel.ChannelInboundMessageHandler;
import io.github.lnyocly.ai4j.plugin.channel.ChannelInboundReceiver;
import io.github.lnyocly.ai4j.plugin.channel.ChannelReceiverHealth;
import io.github.lnyocly.ai4j.plugin.channel.ChannelReconnectBackoff;
import io.github.lnyocly.ai4j.plugin.channel.ChannelTransportException;
import io.github.lnyocly.ai4j.plugin.channel.ReceiverStatus;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Outbound no-public-IP DingTalk Stream Mode receiver.
 *
 * <p>Negotiates a WebSocket endpoint and ticket via {@code POST /v1.0/gateway/connections/open},
 * maintains the outbound WebSocket connection, responds to {@code SYSTEM/ping} keep-alive frames,
 * acknowledges {@code CALLBACK} frames with HTTP-style JSON 200 ACKs, and dispatches normalized
 * {@link ChannelInboundMessage} events to the registered handler.</p>
 */
public class DingTalkStreamReceiver implements ChannelInboundReceiver {

    public static final String TOPIC_BOT_MESSAGES = "/v1.0/im/bot/messages/get";
    public static final String TOPIC_CARD_CALLBACK = "/v1.0/card/instances/callback";

    private static final Logger log = LoggerFactory.getLogger(DingTalkStreamReceiver.class);
    private static final MediaType JSON_MEDIA_TYPE = MediaType.get(Constants.APPLICATION_JSON);
    private static final String STREAM_OPEN_PATH = "/v1.0/gateway/connections/open";
    private static final String USER_AGENT = "ai4j-plugin-channel/1.0";
    private static final long STOP_JOIN_TIMEOUT_MS = 3_000L;

    private final DingTalkChannelConfig config;
    private final OkHttpClient httpClient;
    private final LongSupplier clockEpochMs;
    private final ChannelReconnectBackoff backoff;
    private final CardCallbackCodec callbackCodec;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<ReceiverStatus> statusRef = new AtomicReference<ReceiverStatus>(ReceiverStatus.STOPPED);
    private final AtomicLong lastConnectedAt = new AtomicLong(0L);
    private final AtomicLong lastEventAt = new AtomicLong(0L);
    private final AtomicReference<String> lastError = new AtomicReference<String>(null);
    private final AtomicInteger reconnectAttempts = new AtomicInteger(0);
    private final AtomicReference<Call> inFlightCall = new AtomicReference<Call>(null);
    private final AtomicReference<WebSocket> activeWebSocket = new AtomicReference<WebSocket>(null);
    private final Object lifecycleLock = new Object();

    private Thread supervisorThread;

    public DingTalkStreamReceiver(DingTalkChannelConfig config) {
        this(config, null, System::currentTimeMillis, null, new CardCallbackCodec());
    }

    public DingTalkStreamReceiver(DingTalkChannelConfig config,
                                  OkHttpClient httpClient,
                                  ChannelReconnectBackoff backoff) {
        this(config, httpClient, System::currentTimeMillis, backoff, new CardCallbackCodec());
    }

    public DingTalkStreamReceiver(DingTalkChannelConfig config,
                                  OkHttpClient httpClient,
                                  LongSupplier clockEpochMs,
                                  ChannelReconnectBackoff backoff,
                                  CardCallbackCodec callbackCodec) {
        if (config == null) {
            throw new IllegalArgumentException("dingtalk config must not be null");
        }
        this.config = config.toBuilder().build();
        this.httpClient = httpClient == null ? ChannelHttpSupport.defaultClient() : httpClient;
        this.clockEpochMs = clockEpochMs == null ? System::currentTimeMillis : clockEpochMs;
        this.backoff = backoff == null ? new ChannelReconnectBackoff() : backoff;
        this.callbackCodec = callbackCodec == null ? new CardCallbackCodec() : callbackCodec;
    }

    @Override
    public String channelId() {
        String id = ChannelHttpSupport.trimToNull(config.getEndpointId());
        return id == null ? "dingtalk" : id;
    }

    @Override
    public void start(ChannelInboundMessageHandler handler) {
        if (handler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        ChannelHttpSupport.requireNonBlank(config.getAppKey(), "dingtalk appKey");
        ChannelHttpSupport.requireNonBlank(config.getAppSecret(), "dingtalk appSecret");

        synchronized (lifecycleLock) {
            if (running.get()) {
                return;
            }
            running.set(true);
            lastError.set(null);
            reconnectAttempts.set(0);
            statusRef.set(ReceiverStatus.CONNECTING);
            Thread thread = new Thread(() -> connectionLoop(handler), "ai4j-dingtalk-stream-" + channelId());
            thread.setDaemon(true);
            this.supervisorThread = thread;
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
            WebSocket ws = activeWebSocket.getAndSet(null);
            if (ws != null) {
                try {
                    ws.close(1000, "shutdown");
                } catch (Exception ignored) {
                    ws.cancel();
                }
            }
            threadToJoin = this.supervisorThread;
            this.supervisorThread = null;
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

    private void connectionLoop(ChannelInboundMessageHandler handler) {
        while (running.get()) {
            try {
                if (reconnectAttempts.get() == 0) {
                    statusRef.set(ReceiverStatus.CONNECTING);
                }
                StreamTicket ticket = openStreamGateway();
                if (!running.get()) {
                    break;
                }
                connectAndAwait(ticket, handler);
                if (!running.get()) {
                    break;
                }
                // WebSocket closed unexpectedly while running; schedule reconnect with backoff.
                int attempt = reconnectAttempts.incrementAndGet();
                statusRef.set(ReceiverStatus.RECONNECTING);
                long delayMs = backoff.nextDelayMs(attempt);
                log.info("DingTalk Stream disconnected for channel={}, reconnecting in {}ms (attempt={})",
                        channelId(), delayMs, attempt);
                if (!sleepInterruptibly(delayMs)) {
                    break;
                }
            } catch (Exception ex) {
                if (!running.get()) {
                    break;
                }
                int attempt = reconnectAttempts.incrementAndGet();
                lastError.set(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
                statusRef.set(ReceiverStatus.RECONNECTING);
                long delayMs = backoff.nextDelayMs(attempt);
                log.warn("DingTalk Stream error for channel={} (attempt={}, retryInMs={}): {}",
                        channelId(), attempt, delayMs, ex.getMessage());
                if (!sleepInterruptibly(delayMs)) {
                    break;
                }
            }
        }
        statusRef.set(ReceiverStatus.STOPPED);
    }

    private StreamTicket openStreamGateway() throws IOException {
        String base = ChannelHttpSupport.stripTrailingSlashes(
                firstNonBlank(config.getStreamBaseUrl(), config.getApiBaseUrl(), "https://api.dingtalk.com")
        );
        String url = base + STREAM_OPEN_PATH;
        ObjectNode body = JsonCodec.createObjectNode();
        body.put("clientId", ChannelHttpSupport.requireNonBlank(config.getAppKey(), "dingtalk appKey"));
        body.put("clientSecret", ChannelHttpSupport.requireNonBlank(config.getAppSecret(), "dingtalk appSecret"));
        body.put("ua", USER_AGENT);
        ArrayNode subscriptions = body.putArray("subscriptions");
        List<String> topics = resolveSubscriptions();
        for (String topic : topics) {
            ObjectNode sub = subscriptions.addObject();
            sub.put("type", "CALLBACK");
            sub.put("topic", topic);
        }

        Request request = new Request.Builder()
                .url(url)
                .post(RequestBody.create(JsonCodec.toJson(body), JSON_MEDIA_TYPE))
                .build();
        Call call = httpClient.newCall(request);
        inFlightCall.set(call);
        try (Response response = call.execute()) {
            ResponseBody respBody = response.body();
            String raw = respBody == null ? "" : respBody.string();
            if (!response.isSuccessful()) {
                throw new ChannelTransportException(
                        response.code(),
                        "DingTalk Stream open HTTP " + response.code() + ": " + raw
                );
            }
            JsonNode root = raw.trim().isEmpty() ? JsonCodec.createObjectNode() : JsonCodec.readTree(raw);
            JsonNode dataNode = root.has("endpoint") ? root : root.path("data");
            String endpoint = ChannelHttpSupport.trimToNull(dataNode.path("endpoint").asText(null));
            String ticket = ChannelHttpSupport.trimToNull(dataNode.path("ticket").asText(null));
            if (endpoint == null || ticket == null) {
                String code = root.path("code").asText("unknown");
                String msg = root.path("message").asText("Missing endpoint or ticket in DingTalk Stream open response");
                throw new ChannelTransportException(msg + " (code=" + code + ")", 0, code);
            }
            return new StreamTicket(endpoint, ticket);
        } finally {
            inFlightCall.compareAndSet(call, null);
        }
    }

    private void connectAndAwait(StreamTicket ticket, ChannelInboundMessageHandler handler) {
        final CountDownLatch closedLatch = new CountDownLatch(1);
        String wsUrl = appendTicketParam(ticket.endpoint, ticket.ticket);
        Request request = new Request.Builder()
                .url(wsUrl)
                .build();

        WebSocket socket = httpClient.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                statusRef.set(ReceiverStatus.CONNECTED);
                lastConnectedAt.set(clockEpochMs.getAsLong());
                reconnectAttempts.set(0);
                lastError.set(null);
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                handleTextFrame(webSocket, text, handler);
            }

            @Override
            public void onClosing(WebSocket webSocket, int code, String reason) {
                try {
                    webSocket.close(1000, "closing");
                } catch (Exception ignored) {
                    // Best effort close handshake.
                }
            }

            @Override
            public void onClosed(WebSocket webSocket, int code, String reason) {
                activeWebSocket.compareAndSet(webSocket, null);
                closedLatch.countDown();
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                activeWebSocket.compareAndSet(webSocket, null);
                if (running.get()) {
                    String err = t != null && t.getMessage() != null
                            ? t.getMessage()
                            : (t != null ? t.getClass().getSimpleName() : "WebSocket failure");
                    lastError.set(err);
                }
                closedLatch.countDown();
            }
        });
        activeWebSocket.set(socket);

        if (!running.get()) {
            socket.close(1000, "shutdown");
            activeWebSocket.compareAndSet(socket, null);
            return;
        }

        try {
            closedLatch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            WebSocket ws = activeWebSocket.getAndSet(null);
            if (ws != null) {
                try {
                    ws.close(1000, "shutdown");
                } catch (Exception ignored) {
                    ws.cancel();
                }
            }
        }
    }

    private void handleTextFrame(WebSocket webSocket, String rawFrame, ChannelInboundMessageHandler handler) {
        if (ChannelHttpSupport.trimToNull(rawFrame) == null) {
            return;
        }
        JsonNode frame;
        try {
            frame = JsonCodec.readTree(rawFrame);
        } catch (Exception ex) {
            log.warn("Ignoring malformed DingTalk Stream frame on channel={}: {}", channelId(), ex.getMessage());
            return;
        }

        String type = frame.path("type").asText("");
        JsonNode headers = frame.path("headers");
        String topic = headers.path("topic").asText("");
        String headerMessageId = ChannelHttpSupport.trimToNull(headers.path("messageId").asText(null));

        if ("SYSTEM".equalsIgnoreCase(type)) {
            if ("ping".equalsIgnoreCase(topic)) {
                String opaqueData = extractRawDataString(frame.path("data"));
                sendAckFrame(webSocket, headerMessageId, opaqueData);
                return;
            }
            if ("disconnect".equalsIgnoreCase(topic)) {
                log.info("DingTalk Stream received SYSTEM/disconnect on channel={}, closing to reconnect", channelId());
                webSocket.close(1000, "server-disconnect");
                return;
            }
            return;
        }

        if ("CALLBACK".equalsIgnoreCase(type) || "EVENT".equalsIgnoreCase(type)) {
            sendAckFrame(webSocket, headerMessageId, "{}");
            ChannelInboundMessage inbound = parseCallbackFrame(topic, headerMessageId, frame.path("data"), rawFrame);
            if (inbound == null) {
                return;
            }
            lastEventAt.set(inbound.getReceivedAtEpochMs());
            try {
                handler.onMessage(inbound);
            } catch (Exception ex) {
                log.warn("DingTalk inbound handler threw exception for channel={} eventId={}: {}",
                        channelId(), inbound.getEventId(), ex.getMessage(), ex);
            }
        }
    }

    private void sendAckFrame(WebSocket webSocket, String messageId, String dataJson) {
        ObjectNode ack = JsonCodec.createObjectNode();
        ack.put("code", 200);
        ObjectNode ackHeaders = ack.putObject("headers");
        ackHeaders.put("contentType", Constants.APPLICATION_JSON);
        if (messageId != null) {
            ackHeaders.put("messageId", messageId);
        }
        ack.put("message", "OK");
        ack.put("data", dataJson == null ? "{}" : dataJson);
        webSocket.send(JsonCodec.toJson(ack));
    }

    private ChannelInboundMessage parseCallbackFrame(String topic,
                                                     String headerMessageId,
                                                     JsonNode dataField,
                                                     String rawFrame) {
        JsonNode payload = parseDataNode(dataField);
        long nowMs = clockEpochMs.getAsLong();

        boolean isCardCallback = TOPIC_CARD_CALLBACK.equalsIgnoreCase(topic)
                || payload.hasNonNull("outTrackId")
                || payload.hasNonNull("cardId")
                || payload.hasNonNull("cardPrivateData");

        if (isCardCallback) {
            return parseCardCallback(payload, headerMessageId, rawFrame, nowMs);
        }
        return parseBotMessage(payload, headerMessageId, rawFrame, nowMs);
    }

    private ChannelInboundMessage parseBotMessage(JsonNode payload,
                                                  String headerMessageId,
                                                  String rawFrame,
                                                  long nowMs) {
        String text = firstNonBlank(
                payload.path("text").path("content").asText(null),
                payload.path("content").path("text").asText(null),
                payload.path("content").isTextual() ? payload.path("content").asText(null) : null
        );
        String conversationId = firstNonBlank(
                payload.path("conversationId").asText(null),
                payload.path("openConversationId").asText(null)
        );
        String senderId = firstNonBlank(
                payload.path("senderStaffId").asText(null),
                payload.path("senderId").asText(null),
                payload.path("senderNick").asText(null)
        );
        String senderName = ChannelHttpSupport.trimToNull(payload.path("senderNick").asText(null));
        String msgId = firstNonBlank(payload.path("msgId").asText(null), headerMessageId);
        String eventId = firstNonBlank(headerMessageId, msgId);
        String replyToken = firstNonBlank(
                payload.path("sessionWebhook").asText(null),
                msgId,
                headerMessageId
        );

        if (text == null && conversationId == null && senderId == null) {
            return null;
        }

        Map<String, Object> cardAction = null;
        CardCallbackCodec.CardOptionBinding tokenBinding = callbackCodec.decode(text);
        if (tokenBinding != null) {
            cardAction = new LinkedHashMap<String, Object>();
            cardAction.put("cardId", tokenBinding.getCardId());
            cardAction.put("optionId", tokenBinding.getOptionId());
            cardAction.put("token", text);
        }

        return ChannelInboundMessage.builder()
                .channelId(channelId())
                .eventId(eventId)
                .conversationId(conversationId)
                .senderId(firstNonBlank(senderId, conversationId))
                .senderName(senderName)
                .text(text == null ? "" : text)
                .replyToken(replyToken)
                .messageId(msgId)
                .cardAction(cardAction)
                .rawPayload(rawFrame)
                .receivedAtEpochMs(nowMs)
                .build();
    }

    private ChannelInboundMessage parseCardCallback(JsonNode payload,
                                                    String headerMessageId,
                                                    String rawFrame,
                                                    long nowMs) {
        JsonNode contentNode = parseDataNode(payload.path("content"));
        JsonNode privateData = contentNode.has("cardPrivateData")
                ? contentNode.path("cardPrivateData")
                : payload.path("cardPrivateData");

        Map<String, Object> cardAction = new LinkedHashMap<String, Object>();
        String cardId = firstNonBlank(
                contentNode.path("cardId").asText(null),
                payload.path("cardId").asText(null),
                payload.path("outTrackId").asText(null)
        );
        String optionId = firstNonBlank(
                contentNode.path("selectedOptionId").asText(null),
                contentNode.path("optionId").asText(null),
                payload.path("selectedOptionId").asText(null),
                payload.path("optionId").asText(null),
                firstArrayText(privateData.path("actionIds"))
        );
        if (cardId != null) {
            cardAction.put("cardId", cardId);
        }
        if (optionId != null) {
            cardAction.put("optionId", optionId);
        }
        String outTrackId = ChannelHttpSupport.trimToNull(payload.path("outTrackId").asText(null));
        if (outTrackId != null) {
            cardAction.put("outTrackId", outTrackId);
        }
        JsonNode paramsNode = privateData.path("params");
        if (paramsNode.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = paramsNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                cardAction.put(entry.getKey(), jsonNodeToSimpleValue(entry.getValue()));
            }
        }

        String conversationId = firstNonBlank(
                payload.path("openSpaceId").asText(null),
                payload.path("conversationId").asText(null),
                payload.path("spaceId").asText(null)
        );
        String senderId = firstNonBlank(
                payload.path("userId").asText(null),
                payload.path("senderStaffId").asText(null),
                payload.path("senderId").asText(null)
        );
        String senderName = firstNonBlank(
                payload.path("senderNick").asText(null),
                payload.path("userName").asText(null)
        );
        String msgId = firstNonBlank(payload.path("msgId").asText(null), outTrackId, headerMessageId);
        String eventId = firstNonBlank(headerMessageId, msgId);

        return ChannelInboundMessage.builder()
                .channelId(channelId())
                .eventId(eventId)
                .conversationId(firstNonBlank(conversationId, senderId))
                .senderId(senderId)
                .senderName(senderName)
                .text(optionId == null ? "" : optionId)
                .replyToken(firstNonBlank(payload.path("sessionWebhook").asText(null), headerMessageId, msgId))
                .messageId(msgId)
                .cardAction(cardAction)
                .rawPayload(rawFrame)
                .receivedAtEpochMs(nowMs)
                .build();
    }

    private List<String> resolveSubscriptions() {
        List<String> configured = config.getStreamSubscriptions();
        if (configured != null && !configured.isEmpty()) {
            return configured;
        }
        return Arrays.asList(TOPIC_BOT_MESSAGES, TOPIC_CARD_CALLBACK);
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

    private static String appendTicketParam(String endpoint, String ticket) {
        String sep = endpoint.indexOf('?') >= 0 ? "&" : "?";
        return endpoint + sep + "ticket=" + ChannelCryptoSupport.urlEncodeUtf8(ticket);
    }

    private static String extractRawDataString(JsonNode dataNode) {
        if (dataNode == null || dataNode.isMissingNode() || dataNode.isNull()) {
            return "{}";
        }
        if (dataNode.isTextual()) {
            String trimmed = dataNode.asText();
            return trimmed.isEmpty() ? "{}" : trimmed;
        }
        return JsonCodec.toJson(dataNode);
    }

    private static JsonNode parseDataNode(JsonNode dataNode) {
        if (dataNode == null || dataNode.isMissingNode() || dataNode.isNull()) {
            return JsonCodec.createObjectNode();
        }
        if (dataNode.isObject()) {
            return dataNode;
        }
        if (dataNode.isTextual()) {
            String raw = dataNode.asText("").trim();
            if (raw.startsWith("{") || raw.startsWith("[")) {
                try {
                    return JsonCodec.readTree(raw);
                } catch (Exception ignored) {
                    return JsonCodec.createObjectNode();
                }
            }
        }
        return JsonCodec.createObjectNode();
    }

    private static String firstArrayText(JsonNode arrayNode) {
        if (arrayNode != null && arrayNode.isArray() && arrayNode.size() > 0) {
            return ChannelHttpSupport.trimToNull(arrayNode.get(0).asText(null));
        }
        return null;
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

    private static final class StreamTicket {
        private final String endpoint;
        private final String ticket;

        private StreamTicket(String endpoint, String ticket) {
            this.endpoint = endpoint;
            this.ticket = ticket;
        }
    }
}
