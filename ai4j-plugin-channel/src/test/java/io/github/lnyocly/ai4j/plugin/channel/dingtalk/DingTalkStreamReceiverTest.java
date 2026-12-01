package io.github.lnyocly.ai4j.plugin.channel.dingtalk;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.plugin.channel.ChannelInboundMessage;
import io.github.lnyocly.ai4j.plugin.channel.ChannelReceiverHealth;
import io.github.lnyocly.ai4j.plugin.channel.ChannelReconnectBackoff;
import io.github.lnyocly.ai4j.plugin.channel.ReceiverStatus;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class DingTalkStreamReceiverTest {

    private MockWebServer server;
    private OkHttpClient httpClient;
    private AtomicLong clock;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        httpClient = new OkHttpClient.Builder()
                .connectTimeout(5L, TimeUnit.SECONDS)
                .readTimeout(5L, TimeUnit.SECONDS)
                .build();
        clock = new AtomicLong(1_700_000_000_000L);
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
        httpClient.dispatcher().executorService().shutdown();
        httpClient.connectionPool().evictAll();
    }

    @Test
    public void performsHandshakeRepliesToPingAcksCallbacksAndShutsDownWithCode1000() throws Exception {
        AtomicReference<String> handshakeBodyRef = new AtomicReference<String>();
        AtomicReference<String> wsPathRef = new AtomicReference<String>();
        List<String> clientFrames = new CopyOnWriteArrayList<String>();
        CountDownLatch threeClientAcks = new CountDownLatch(3);
        CountDownLatch clientCloseReceived = new CountDownLatch(1);
        AtomicInteger closeCodeRef = new AtomicInteger(-1);

        final String wsEndpoint = server.url("/stream/ws").toString().replaceFirst("^http", "ws");

        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if ("/v1.0/gateway/connections/open".equals(request.getPath())) {
                    handshakeBodyRef.set(request.getBody().readUtf8());
                    return new MockResponse()
                            .addHeader("Content-Type", "application/json")
                            .setBody("{\"endpoint\":\"" + wsEndpoint + "\",\"ticket\":\"tkt_abc_123\"}");
                }
                if (request.getPath() != null && request.getPath().startsWith("/stream/ws")) {
                    wsPathRef.set(request.getPath());
                    return new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                        @Override
                        public void onOpen(WebSocket webSocket, Response response) {
                            // 1. Send SYSTEM/ping
                            webSocket.send("{\"specVersion\":\"1.0\",\"type\":\"SYSTEM\","
                                    + "\"headers\":{\"topic\":\"ping\",\"messageId\":\"ping-1\",\"contentType\":\"application/json\"},"
                                    + "\"data\":\"{\\\"opaque\\\":\\\"hb-42\\\"}\"}");
                            // 2. Send CALLBACK bot text message
                            String botData = "{\\\"msgId\\\":\\\"dt_msg_1\\\",\\\"conversationId\\\":\\\"cid_room_7\\\","
                                    + "\\\"senderStaffId\\\":\\\"staff_101\\\",\\\"senderNick\\\":\\\"Zhang San\\\","
                                    + "\\\"sessionWebhook\\\":\\\"https://oapi.dingtalk.com/robot/sendBySession?session=s1\\\","
                                    + "\\\"text\\\":{\\\"content\\\":\\\"status report\\\"}}";
                            webSocket.send("{\"specVersion\":\"1.0\",\"type\":\"CALLBACK\","
                                    + "\"headers\":{\"topic\":\"/v1.0/im/bot/messages/get\",\"messageId\":\"cb-msg-1\",\"contentType\":\"application/json\"},"
                                    + "\"data\":\"" + botData + "\"}");
                            // 3. Send CALLBACK card action
                            String cardData = "{\\\"outTrackId\\\":\\\"card_dt_9\\\",\\\"openSpaceId\\\":\\\"cid_room_7\\\","
                                    + "\\\"userId\\\":\\\"staff_101\\\","
                                    + "\\\"content\\\":\\\"{\\\\\\\"cardPrivateData\\\\\\\":{\\\\\\\"actionIds\\\\\\\":[\\\\\\\"approve\\\\\\\"],\\\\\\\"params\\\\\\\":{\\\\\\\"env\\\\\\\":\\\\\\\"prod\\\\\\\"}}}\\\"}";
                            webSocket.send("{\"specVersion\":\"1.0\",\"type\":\"CALLBACK\","
                                    + "\"headers\":{\"topic\":\"/v1.0/card/instances/callback\",\"messageId\":\"cb-card-2\",\"contentType\":\"application/json\"},"
                                    + "\"data\":\"" + cardData + "\"}");
                        }

                        @Override
                        public void onMessage(WebSocket webSocket, String text) {
                            clientFrames.add(text);
                            threeClientAcks.countDown();
                        }

                        @Override
                        public void onClosing(WebSocket webSocket, int code, String reason) {
                            closeCodeRef.set(code);
                            webSocket.close(1000, "bye");
                            clientCloseReceived.countDown();
                        }
                    });
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        DingTalkChannelConfig config = DingTalkChannelConfig.builder()
                .endpointId("ding-local")
                .streamBaseUrl(server.url("/").toString())
                .appKey("ding_key_1")
                .appSecret("ding_sec_1")
                .longConnectionEnabled(true)
                .build();

        DingTalkStreamReceiver receiver = new DingTalkStreamReceiver(
                config,
                httpClient,
                clock::get,
                ChannelReconnectBackoff.fixed(20L),
                null
        );

        List<ChannelInboundMessage> inbound = new CopyOnWriteArrayList<ChannelInboundMessage>();
        CountDownLatch twoInbound = new CountDownLatch(2);
        receiver.start(msg -> {
            inbound.add(msg);
            twoInbound.countDown();
        });

        try {
            assertTrue("Expected 2 inbound callbacks", twoInbound.await(5L, TimeUnit.SECONDS));
            assertTrue("Expected 3 client ACK/pong frames", threeClientAcks.await(5L, TimeUnit.SECONDS));

            // Verify handshake payload
            JsonNode openBody = JsonCodec.readTree(handshakeBodyRef.get());
            assertEquals("ding_key_1", openBody.path("clientId").asText());
            assertEquals("ding_sec_1", openBody.path("clientSecret").asText());
            assertEquals(2, openBody.path("subscriptions").size());
            assertEquals("/v1.0/im/bot/messages/get", openBody.path("subscriptions").get(0).path("topic").asText());
            assertEquals("/v1.0/card/instances/callback", openBody.path("subscriptions").get(1).path("topic").asText());

            // Verify WS URL contained ticket
            assertNotNull(wsPathRef.get());
            assertTrue(wsPathRef.get().contains("ticket=tkt_abc_123"));

            // Verify pong + callback ACK frames
            JsonNode pingPong = JsonCodec.readTree(clientFrames.get(0));
            assertEquals(200, pingPong.path("code").asInt());
            assertEquals("ping-1", pingPong.path("headers").path("messageId").asText());
            assertEquals("{\"opaque\":\"hb-42\"}", pingPong.path("data").asText());

            JsonNode msgAck = JsonCodec.readTree(clientFrames.get(1));
            assertEquals(200, msgAck.path("code").asInt());
            assertEquals("OK", msgAck.path("message").asText());
            assertEquals("cb-msg-1", msgAck.path("headers").path("messageId").asText());
            assertEquals("application/json", msgAck.path("headers").path("contentType").asText());
            assertEquals("{}", msgAck.path("data").asText());

            JsonNode cardAck = JsonCodec.readTree(clientFrames.get(2));
            assertEquals(200, cardAck.path("code").asInt());
            assertEquals("cb-card-2", cardAck.path("headers").path("messageId").asText());

            // Verify normalized inbound messages
            ChannelInboundMessage botMsg = inbound.get(0);
            assertEquals("ding-local", botMsg.getChannelId());
            assertEquals("cb-msg-1", botMsg.getEventId());
            assertEquals("cid_room_7", botMsg.getConversationId());
            assertEquals("staff_101", botMsg.getSenderId());
            assertEquals("Zhang San", botMsg.getSenderName());
            assertEquals("status report", botMsg.getText());
            assertEquals("dt_msg_1", botMsg.getMessageId());
            assertEquals("https://oapi.dingtalk.com/robot/sendBySession?session=s1", botMsg.getReplyToken());
            assertFalse(botMsg.isCardAction());

            ChannelInboundMessage cardMsg = inbound.get(1);
            assertEquals("ding-local", cardMsg.getChannelId());
            assertEquals("cb-card-2", cardMsg.getEventId());
            assertEquals("cid_room_7", cardMsg.getConversationId());
            assertEquals("staff_101", cardMsg.getSenderId());
            assertEquals("approve", cardMsg.getText());
            assertTrue(cardMsg.isCardAction());
            assertEquals("card_dt_9", cardMsg.getCardAction().get("cardId"));
            assertEquals("approve", cardMsg.getCardAction().get("optionId"));
            assertEquals("prod", cardMsg.getCardAction().get("env"));

            ChannelReceiverHealth health = receiver.health();
            assertEquals(ReceiverStatus.CONNECTED, health.getStatus());
            assertTrue(health.getLastConnectedAt() > 0L);
            assertTrue(health.getLastEventAt() > 0L);

            receiver.stop();
            assertTrue("Expected WebSocket close frame on stop()", clientCloseReceived.await(5L, TimeUnit.SECONDS));
            assertEquals(1000, closeCodeRef.get());
            assertEquals(ReceiverStatus.STOPPED, receiver.status());
            assertFalse(receiver.isRunning());
        } finally {
            receiver.stop();
        }
    }
}
