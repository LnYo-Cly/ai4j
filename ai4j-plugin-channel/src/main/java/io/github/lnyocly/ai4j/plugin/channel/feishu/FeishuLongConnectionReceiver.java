package io.github.lnyocly.ai4j.plugin.channel.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.constant.Constants;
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
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Outbound no-public-IP Feishu Long-Connection WebSocket receiver.
 *
 * <p>Negotiates a WebSocket URL via {@code POST /callback/ws/endpoint} with {@code AppID} and
 * {@code AppSecret}, connects via OkHttp WebSocket, sends periodic {@code pbbp2.Frame} pings
 * according to {@code ClientConfig.PingInterval}, handles both binary {@code pbbp2.Frame} protobuf
 * frames and JSON control/event frames (including {@code im.message.receive_v1} and
 * {@code card.action.trigger}) with automatic ACK responses, and reconnects with exponential backoff.</p>
 */
public class FeishuLongConnectionReceiver implements ChannelInboundReceiver {

    private static final Logger log = LoggerFactory.getLogger(FeishuLongConnectionReceiver.class);
    private static final MediaType JSON_MEDIA_TYPE = MediaType.get(Constants.APPLICATION_JSON);
    private static final String WS_ENDPOINT_PATH = "/callback/ws/endpoint";
    private static final long STOP_JOIN_TIMEOUT_MS = 3_000L;

    private final FeishuChannelConfig config;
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
    private final AtomicReference<ScheduledExecutorService> pingSchedulerRef =
            new AtomicReference<ScheduledExecutorService>(null);
    private final AtomicReference<ScheduledFuture<?>> pingFutureRef =
            new AtomicReference<ScheduledFuture<?>>(null);
    private final ConcurrentMap<String, FragmentBuffer> fragmentBuffers =
            new ConcurrentHashMap<String, FragmentBuffer>();
    private final Object lifecycleLock = new Object();

    private Thread supervisorThread;

    public FeishuLongConnectionReceiver(FeishuChannelConfig config) {
        this(config, null, System::currentTimeMillis, null, new CardCallbackCodec());
    }

    public FeishuLongConnectionReceiver(FeishuChannelConfig config,
                                        OkHttpClient httpClient,
                                        ChannelReconnectBackoff backoff) {
        this(config, httpClient, System::currentTimeMillis, backoff, new CardCallbackCodec());
    }

    public FeishuLongConnectionReceiver(FeishuChannelConfig config,
                                        OkHttpClient httpClient,
                                        LongSupplier clockEpochMs,
                                        ChannelReconnectBackoff backoff,
                                        CardCallbackCodec callbackCodec) {
        if (config == null) {
            throw new IllegalArgumentException("feishu config must not be null");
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
        return id == null ? "feishu" : id;
    }

    @Override
    public void start(ChannelInboundMessageHandler handler) {
        if (handler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        ChannelHttpSupport.requireNonBlank(config.getAppId(), "feishu appId");
        ChannelHttpSupport.requireNonBlank(config.getAppSecret(), "feishu appSecret");

        synchronized (lifecycleLock) {
            if (running.get()) {
                return;
            }
            running.set(true);
            lastError.set(null);
            reconnectAttempts.set(0);
            statusRef.set(ReceiverStatus.CONNECTING);
            Thread thread = new Thread(() -> connectionLoop(handler), "ai4j-feishu-ws-" + channelId());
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
            stopPingScheduler();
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
            fragmentBuffers.clear();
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
                NegotiatedEndpoint endpoint = negotiateEndpoint();
                if (!running.get()) {
                    break;
                }
                connectAndAwait(endpoint, handler);
                if (!running.get()) {
                    break;
                }
                int attempt = reconnectAttempts.incrementAndGet();
                statusRef.set(ReceiverStatus.RECONNECTING);
                long delayMs = backoff.nextDelayMs(attempt);
                log.info("Feishu WebSocket disconnected for channel={}, reconnecting in {}ms (attempt={})",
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
                log.warn("Feishu long-connection error for channel={} (attempt={}, retryInMs={}): {}",
                        channelId(), attempt, delayMs, ex.getMessage());
                if (!sleepInterruptibly(delayMs)) {
                    break;
                }
            }
        }
        stopPingScheduler();
        statusRef.set(ReceiverStatus.STOPPED);
    }

    private NegotiatedEndpoint negotiateEndpoint() throws IOException {
        String base = ChannelHttpSupport.stripTrailingSlashes(
                firstNonBlank(config.getWsEndpointBaseUrl(), config.getApiBaseUrl(), "https://open.feishu.cn")
        );
        String url = base + WS_ENDPOINT_PATH;
        ObjectNode body = JsonCodec.createObjectNode();
        body.put("AppID", ChannelHttpSupport.requireNonBlank(config.getAppId(), "feishu appId"));
        body.put("AppSecret", ChannelHttpSupport.requireNonBlank(config.getAppSecret(), "feishu appSecret"));

        Request request = new Request.Builder()
                .url(url)
                .header("locale", "zh")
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
                        "Feishu WS endpoint HTTP " + response.code() + ": " + raw
                );
            }
            JsonNode root = raw.trim().isEmpty() ? JsonCodec.createObjectNode() : JsonCodec.readTree(raw);
            if (root.has("code") && root.get("code").asInt() != 0) {
                int code = root.get("code").asInt();
                String msg = root.path("msg").asText("Feishu WS endpoint negotiation failed");
                throw new ChannelTransportException(msg + " (code=" + code + ")", 0, String.valueOf(code));
            }
            JsonNode data = root.path("data");
            String wsUrl = firstNonBlank(data.path("URL").asText(null), data.path("url").asText(null));
            if (wsUrl == null) {
                throw new ChannelTransportException("Missing data.URL in Feishu WS endpoint response");
            }
            JsonNode clientConfig = data.path("ClientConfig");
            int pingIntervalSec = clientConfig.path("PingInterval").asInt(
                    config.getWsPingIntervalSeconds() > 0 ? config.getWsPingIntervalSeconds() : 120
            );
            int serviceId = extractServiceId(wsUrl);
            return new NegotiatedEndpoint(wsUrl, pingIntervalSec, serviceId);
        } finally {
            inFlightCall.compareAndSet(call, null);
        }
    }

    private void connectAndAwait(NegotiatedEndpoint endpoint, ChannelInboundMessageHandler handler) {
        final CountDownLatch closedLatch = new CountDownLatch(1);
        Request request = new Request.Builder()
                .url(endpoint.wsUrl)
                .build();

        WebSocket socket = httpClient.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                statusRef.set(ReceiverStatus.CONNECTED);
                lastConnectedAt.set(clockEpochMs.getAsLong());
                reconnectAttempts.set(0);
                lastError.set(null);
                startPingScheduler(webSocket, endpoint.serviceId, endpoint.pingIntervalSeconds);
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                handleJsonFrame(webSocket, text, handler);
            }

            @Override
            public void onMessage(WebSocket webSocket, ByteString bytes) {
                handleBinaryFrame(webSocket, bytes.toByteArray(), endpoint.serviceId, handler);
            }

            @Override
            public void onClosing(WebSocket webSocket, int code, String reason) {
                stopPingScheduler();
                try {
                    webSocket.close(1000, "closing");
                } catch (Exception ignored) {
                    // Best effort close handshake.
                }
            }

            @Override
            public void onClosed(WebSocket webSocket, int code, String reason) {
                stopPingScheduler();
                activeWebSocket.compareAndSet(webSocket, null);
                closedLatch.countDown();
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                stopPingScheduler();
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
            stopPingScheduler();
            socket.close(1000, "shutdown");
            activeWebSocket.compareAndSet(socket, null);
            return;
        }

        try {
            closedLatch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            stopPingScheduler();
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

    private void startPingScheduler(WebSocket webSocket, int serviceId, int pingIntervalSeconds) {
        stopPingScheduler();
        if (!running.get() || pingIntervalSeconds <= 0) {
            return;
        }
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ai4j-feishu-ping-" + channelId());
            t.setDaemon(true);
            return t;
        });
        pingSchedulerRef.set(scheduler);
        long intervalSec = Math.max(1L, pingIntervalSeconds);
        ScheduledFuture<?> future = scheduler.scheduleAtFixedRate(() -> {
            if (!running.get()) {
                return;
            }
            try {
                byte[] pingBytes = FeishuPbbp2Frame.pingFrame(serviceId).toByteArray();
                webSocket.send(ByteString.of(pingBytes));
            } catch (Exception ex) {
                log.debug("Feishu ping send failed on channel={}: {}", channelId(), ex.getMessage());
            }
        }, intervalSec, intervalSec, TimeUnit.SECONDS);
        pingFutureRef.set(future);
    }

    private void stopPingScheduler() {
        ScheduledFuture<?> future = pingFutureRef.getAndSet(null);
        if (future != null) {
            future.cancel(false);
        }
        ScheduledExecutorService scheduler = pingSchedulerRef.getAndSet(null);
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    private void handleBinaryFrame(WebSocket webSocket,
                                   byte[] rawBytes,
                                   int defaultServiceId,
                                   ChannelInboundMessageHandler handler) {
        FeishuPbbp2Frame frame;
        try {
            frame = FeishuPbbp2Frame.parseFrom(rawBytes);
        } catch (IOException ex) {
            log.warn("Failed to decode Feishu pbbp2 frame on channel={}: {}", channelId(), ex.getMessage());
            return;
        }

        String frameType = frame.getHeader("type");
        if (frame.getMethod() == FeishuPbbp2Frame.METHOD_CONTROL) {
            if ("ping".equalsIgnoreCase(frameType)) {
                FeishuPbbp2Frame pong = frame.copyMetadata();
                if (pong.getService() == 0) {
                    pong.setService(defaultServiceId);
                }
                pong.setMethod(FeishuPbbp2Frame.METHOD_CONTROL);
                pong.addHeader("type", "pong");
                webSocket.send(ByteString.of(pong.toByteArray()));
            } else if ("pong".equalsIgnoreCase(frameType)) {
                lastConnectedAt.set(clockEpochMs.getAsLong());
                maybeUpdatePingIntervalFromPong(webSocket, frame, defaultServiceId);
            }
            return;
        }

        if (frame.getMethod() == FeishuPbbp2Frame.METHOD_DATA) {
            long startMs = clockEpochMs.getAsLong();
            byte[] fullPayload = assemblePayload(frame);
            if (fullPayload == null) {
                return;
            }
            String payloadJson = new String(fullPayload, StandardCharsets.UTF_8);
            int statusCode = 200;
            try {
                JsonNode root = JsonCodec.readTree(payloadJson);
                dispatchFeishuEvent(root, payloadJson, handler);
            } catch (Exception ex) {
                statusCode = 500;
                log.warn("Failed to process Feishu pbbp2 data frame on channel={}: {}", channelId(), ex.getMessage());
            }
            long elapsedMs = Math.max(0L, clockEpochMs.getAsLong() - startMs);
            ObjectNode ackPayload = JsonCodec.createObjectNode();
            ackPayload.put("code", statusCode);
            ackPayload.putObject("headers");
            ackPayload.put("data", "");
            FeishuPbbp2Frame ack = frame.copyMetadata()
                    .addHeader("biz_rt", String.valueOf(elapsedMs))
                    .setPayload(JsonCodec.toJson(ackPayload).getBytes(StandardCharsets.UTF_8));
            webSocket.send(ByteString.of(ack.toByteArray()));
        }
    }

    private void maybeUpdatePingIntervalFromPong(WebSocket webSocket, FeishuPbbp2Frame frame, int defaultServiceId) {
        String payload = frame.getPayloadUtf8().trim();
        if (!payload.startsWith("{")) {
            return;
        }
        try {
            JsonNode node = JsonCodec.readTree(payload);
            int nextInterval = node.path("PingInterval").asInt(0);
            if (nextInterval > 0) {
                int serviceId = frame.getService() != 0 ? frame.getService() : defaultServiceId;
                startPingScheduler(webSocket, serviceId, nextInterval);
            }
        } catch (Exception ignored) {
            // Ignore non-JSON pong payloads.
        }
    }

    private byte[] assemblePayload(FeishuPbbp2Frame frame) {
        int sum = parsePositiveInt(frame.getHeader("sum"), 1);
        if (sum <= 1) {
            byte[] p = frame.getPayload();
            return p == null ? new byte[0] : p;
        }
        String messageId = firstNonBlank(frame.getHeader("message_id"), String.valueOf(frame.getSeqId()));
        int seq = parseNonNegativeInt(frame.getHeader("seq"), 0);
        if (seq >= sum) {
            return null;
        }
        FragmentBuffer buffer = fragmentBuffers.computeIfAbsent(messageId, k -> new FragmentBuffer(sum));
        byte[] assembled = buffer.add(seq, frame.getPayload());
        if (assembled != null) {
            fragmentBuffers.remove(messageId);
        }
        return assembled;
    }

    private void handleJsonFrame(WebSocket webSocket, String rawFrame, ChannelInboundMessageHandler handler) {
        if (ChannelHttpSupport.trimToNull(rawFrame) == null) {
            return;
        }
        JsonNode root;
        try {
            root = JsonCodec.readTree(rawFrame);
        } catch (Exception ex) {
            log.warn("Ignoring malformed Feishu JSON WS frame on channel={}: {}", channelId(), ex.getMessage());
            return;
        }

        String frameType = root.path("type").asText("");
        if ("ping".equalsIgnoreCase(frameType)) {
            ObjectNode pong = JsonCodec.createObjectNode();
            pong.put("type", "pong");
            if (root.has("seq_id")) {
                pong.set("seq_id", root.get("seq_id"));
            }
            if (root.has("SeqID")) {
                pong.set("SeqID", root.get("SeqID"));
            }
            webSocket.send(JsonCodec.toJson(pong));
            return;
        }
        if ("pong".equalsIgnoreCase(frameType)) {
            lastConnectedAt.set(clockEpochMs.getAsLong());
            return;
        }

        JsonNode eventEnvelope = unwrapJsonEnvelope(root);
        String eventId = firstNonBlank(
                eventEnvelope.path("header").path("event_id").asText(null),
                root.path("event_id").asText(null),
                root.path("message_id").asText(null)
        );
        String msgId = firstNonBlank(
                eventEnvelope.path("event").path("message").path("message_id").asText(null),
                root.path("message_id").asText(null),
                eventId
        );

        boolean dispatched = dispatchFeishuEvent(eventEnvelope, rawFrame, handler);
        if (dispatched || eventEnvelope.has("header") || root.has("event")) {
            ObjectNode ack = JsonCodec.createObjectNode();
            ack.put("code", 200);
            ack.put("type", "ack");
            if (eventId != null) {
                ack.put("event_id", eventId);
            }
            if (msgId != null) {
                ack.put("message_id", msgId);
            }
            if (root.has("seq_id")) {
                ack.set("seq_id", root.get("seq_id"));
            }
            if (root.has("SeqID")) {
                ack.set("SeqID", root.get("SeqID"));
            }
            webSocket.send(JsonCodec.toJson(ack));
        }
    }

    private boolean dispatchFeishuEvent(JsonNode root, String rawPayload, ChannelInboundMessageHandler handler) {
        if (root == null || !root.isObject()) {
            return false;
        }
        String eventType = root.path("header").path("event_type").asText(null);
        ChannelInboundMessage message = null;
        if ("im.message.receive_v1".equals(eventType)) {
            message = parseMessageReceiveEvent(root, rawPayload);
        } else if ("card.action.trigger".equals(eventType) || root.has("action") || root.path("event").has("action")) {
            message = parseCardActionEvent(root, rawPayload);
        }
        if (message == null) {
            return false;
        }
        lastEventAt.set(message.getReceivedAtEpochMs());
        try {
            handler.onMessage(message);
        } catch (Exception ex) {
            log.warn("Feishu inbound handler threw exception for channel={} eventId={}: {}",
                    channelId(), message.getEventId(), ex.getMessage(), ex);
        }
        return true;
    }

    private ChannelInboundMessage parseMessageReceiveEvent(JsonNode root, String rawPayload) {
        JsonNode event = root.path("event");
        JsonNode senderNode = event.path("sender");
        JsonNode senderIds = senderNode.path("sender_id");
        String senderId = firstNonBlank(
                senderIds.path("open_id").asText(null),
                senderIds.path("user_id").asText(null),
                senderIds.path("union_id").asText(null)
        );
        String senderName = firstNonBlank(
                senderNode.path("name").asText(null),
                senderNode.path("sender_name").asText(null)
        );
        JsonNode msgNode = event.path("message");
        String chatId = ChannelHttpSupport.trimToNull(msgNode.path("chat_id").asText(null));
        String messageId = ChannelHttpSupport.trimToNull(msgNode.path("message_id").asText(null));
        String msgType = ChannelHttpSupport.trimToNull(msgNode.path("message_type").asText(null));
        String rawContent = msgNode.path("content").asText("");
        String text = extractFeishuText(msgType, rawContent);
        String eventId = firstNonBlank(root.path("header").path("event_id").asText(null), messageId);

        return ChannelInboundMessage.builder()
                .channelId(channelId())
                .eventId(eventId)
                .conversationId(chatId)
                .senderId(firstNonBlank(senderId, chatId))
                .senderName(senderName)
                .text(text)
                .replyToken(messageId)
                .messageId(messageId)
                .rawPayload(rawPayload)
                .receivedAtEpochMs(clockEpochMs.getAsLong())
                .build();
    }

    private ChannelInboundMessage parseCardActionEvent(JsonNode root, String rawPayload) {
        JsonNode event = root.path("event");
        JsonNode actionNode = event.has("action") ? event.path("action") : root.path("action");
        JsonNode valueNode = actionNode.path("value");

        Map<String, Object> cardAction = new LinkedHashMap<String, Object>();
        if (valueNode.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = valueNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                cardAction.put(entry.getKey(), jsonNodeToSimpleValue(entry.getValue()));
            }
        }
        String tag = ChannelHttpSupport.trimToNull(actionNode.path("tag").asText(null));
        if (tag != null) {
            cardAction.put("tag", tag);
        }
        String option = ChannelHttpSupport.trimToNull(actionNode.path("option").asText(null));
        if (option != null) {
            cardAction.put("option", option);
        }
        JsonNode formValue = actionNode.path("form_value");
        if (formValue.isObject() && formValue.size() > 0) {
            Map<String, Object> formMap = new LinkedHashMap<String, Object>();
            Iterator<Map.Entry<String, JsonNode>> fields = formValue.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                formMap.put(entry.getKey(), jsonNodeToSimpleValue(entry.getValue()));
            }
            cardAction.put("formValue", formMap);
        }

        String token = firstNonBlank(valueNode.path("token").asText(null), option);
        CardCallbackCodec.CardOptionBinding decoded = callbackCodec.decode(token);
        if (decoded != null) {
            cardAction.putIfAbsent("cardId", decoded.getCardId());
            cardAction.putIfAbsent("optionId", decoded.getOptionId());
        }

        String senderId = firstNonBlank(
                event.path("operator").path("open_id").asText(null),
                event.path("operator").path("user_id").asText(null),
                root.path("open_id").asText(null),
                root.path("user_id").asText(null)
        );
        String conversationId = firstNonBlank(
                event.path("context").path("open_chat_id").asText(null),
                root.path("open_chat_id").asText(null),
                senderId
        );
        String messageId = firstNonBlank(
                event.path("context").path("open_message_id").asText(null),
                root.path("open_message_id").asText(null),
                root.path("header").path("event_id").asText(null)
        );
        String eventId = firstNonBlank(
                root.path("header").path("event_id").asText(null),
                event.path("token").asText(null),
                messageId
        );
        String replyToken = firstNonBlank(
                event.path("token").asText(null),
                root.path("token").asText(null),
                messageId
        );
        String actionText = firstNonBlank(
                cardAction.get("optionId") == null ? null : String.valueOf(cardAction.get("optionId")),
                option,
                cardAction.get("action") == null ? null : String.valueOf(cardAction.get("action"))
        );

        return ChannelInboundMessage.builder()
                .channelId(channelId())
                .eventId(eventId)
                .conversationId(conversationId)
                .senderId(senderId)
                .text(actionText == null ? "" : actionText)
                .replyToken(replyToken)
                .messageId(messageId)
                .cardAction(cardAction)
                .rawPayload(rawPayload)
                .receivedAtEpochMs(clockEpochMs.getAsLong())
                .build();
    }

    private JsonNode unwrapJsonEnvelope(JsonNode root) {
        if (root.has("header") || root.has("event")) {
            return root;
        }
        JsonNode payload = root.path("payload");
        if (payload.isObject()) {
            return payload;
        }
        if (payload.isTextual()) {
            String text = payload.asText("").trim();
            if (text.startsWith("{")) {
                try {
                    return JsonCodec.readTree(text);
                } catch (Exception ignored) {
                    return root;
                }
            }
        }
        return root;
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

    private static int extractServiceId(String wsUrl) {
        if (wsUrl == null) {
            return 0;
        }
        String normalized = wsUrl;
        if (normalized.startsWith("wss://")) {
            normalized = "https://" + normalized.substring("wss://".length());
        } else if (normalized.startsWith("ws://")) {
            normalized = "http://" + normalized.substring("ws://".length());
        }
        HttpUrl parsed = HttpUrl.parse(normalized);
        if (parsed == null) {
            return 0;
        }
        String raw = parsed.queryParameter("service_id");
        return parseNonNegativeInt(raw, 0);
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

    private static int parsePositiveInt(String raw, int fallback) {
        if (raw == null || raw.trim().isEmpty()) {
            return fallback;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            return val > 0 ? val : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int parseNonNegativeInt(String raw, int fallback) {
        if (raw == null || raw.trim().isEmpty()) {
            return fallback;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            return val >= 0 ? val : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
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

    private static final class NegotiatedEndpoint {
        private final String wsUrl;
        private final int pingIntervalSeconds;
        private final int serviceId;

        private NegotiatedEndpoint(String wsUrl, int pingIntervalSeconds, int serviceId) {
            this.wsUrl = wsUrl;
            this.pingIntervalSeconds = pingIntervalSeconds;
            this.serviceId = serviceId;
        }
    }

    private static final class FragmentBuffer {
        private final byte[][] parts;
        private int receivedCount;

        private FragmentBuffer(int sum) {
            this.parts = new byte[sum][];
        }

        private synchronized byte[] add(int seq, byte[] chunk) {
            if (seq < 0 || seq >= parts.length) {
                return null;
            }
            if (parts[seq] == null) {
                receivedCount++;
            }
            parts[seq] = chunk == null ? new byte[0] : chunk;
            if (receivedCount < parts.length) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (byte[] part : parts) {
                if (part != null && part.length > 0) {
                    out.write(part, 0, part.length);
                }
            }
            return out.toByteArray();
        }
    }
}
