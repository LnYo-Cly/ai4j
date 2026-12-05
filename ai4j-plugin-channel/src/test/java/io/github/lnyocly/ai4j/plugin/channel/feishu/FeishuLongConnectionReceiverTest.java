package io.github.lnyocly.ai4j.plugin.channel.feishu;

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
import okio.ByteString;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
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

public class FeishuLongConnectionReceiverTest {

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
    public void encodesAndDecodesPbbp2ProtobufFramesFaithfully() throws Exception {
        FeishuPbbp2Frame original = new FeishuPbbp2Frame()
                .setSeqId(42L)
                .setLogId(9876543210L)
                .setService(33554433)
                .setMethod(FeishuPbbp2Frame.METHOD_DATA)
                .addHeader("type", "event")
                .addHeader("message_id", "msg_pb_1")
                .addHeader("sum", "1")
                .addHeader("seq", "0")
                .setPayloadEncoding("utf-8")
                .setPayloadType("application/json")
                .setPayload("{\"hello\":\"feishu\"}".getBytes(StandardCharsets.UTF_8))
                .setLogIdNew("log_new_1");

        byte[] encoded = original.toByteArray();
        FeishuPbbp2Frame decoded = FeishuPbbp2Frame.parseFrom(encoded);

        assertEquals(42L, decoded.getSeqId());
        assertEquals(9876543210L, decoded.getLogId());
        assertEquals(33554433, decoded.getService());
        assertEquals(FeishuPbbp2Frame.METHOD_DATA, decoded.getMethod());
        assertEquals("event", decoded.getHeader("type"));
        assertEquals("msg_pb_1", decoded.getHeader("message_id"));
        assertEquals("1", decoded.getHeader("sum"));
        assertEquals("utf-8", decoded.getPayloadEncoding());
        assertEquals("application/json", decoded.getPayloadType());
        assertEquals("{\"hello\":\"feishu\"}", decoded.getPayloadUtf8());
        assertEquals("log_new_1", decoded.getLogIdNew());
    }

    @Test
    public void negotiatesEndpointHandlesBinaryPbbp2AndJsonFramesSendsPingAndStopsCleanly() throws Exception {
        AtomicReference<String> negotiateBodyRef = new AtomicReference<String>();
        List<FeishuPbbp2Frame> binaryAckFrames = new CopyOnWriteArrayList<FeishuPbbp2Frame>();
        List<FeishuPbbp2Frame> binaryPingFrames = new CopyOnWriteArrayList<FeishuPbbp2Frame>();
        List<String> jsonAckFrames = new CopyOnWriteArrayList<String>();
        CountDownLatch binaryAckReceived = new CountDownLatch(1);
        CountDownLatch binaryPingReceived = new CountDownLatch(1);
        CountDownLatch jsonAckReceived = new CountDownLatch(2);
        CountDownLatch clientCloseReceived = new CountDownLatch(1);
        AtomicInteger closeCodeRef = new AtomicInteger(-1);

        final String wsUrl = server.url("/ws/v2?service_id=778899").toString().replaceFirst("^http", "ws");

        final String binaryEventJson = "{\"schema\":\"2.0\","
                + "\"header\":{\"event_id\":\"ev_pb_1\",\"event_type\":\"im.message.receive_v1\"},"
                + "\"event\":{\"sender\":{\"sender_id\":{\"open_id\":\"ou_alice\"}},"
                + "\"message\":{\"message_id\":\"om_pb_1\",\"chat_id\":\"oc_chat_1\",\"message_type\":\"text\","
                + "\"content\":\"{\\\"text\\\":\\\"hello from pbbp2\\\"}\"}}}";

        final String jsonCardEvent = "{\"schema\":\"2.0\","
                + "\"header\":{\"event_id\":\"ev_card_2\",\"event_type\":\"card.action.trigger\"},"
                + "\"event\":{\"token\":\"tok_card_2\",\"operator\":{\"open_id\":\"ou_bob\"},"
                + "\"context\":{\"open_chat_id\":\"oc_chat_2\",\"open_message_id\":\"om_card_2\"},"
                + "\"action\":{\"tag\":\"button\",\"value\":{\"cardId\":\"card_f1\",\"optionId\":\"confirm\"}}}}";

        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if ("/callback/ws/endpoint".equals(request.getPath())) {
                    negotiateBodyRef.set(request.getBody().readUtf8());
                    return new MockResponse()
                            .addHeader("Content-Type", "application/json")
                            .setBody("{\"code\":0,\"msg\":\"ok\",\"data\":{"
                                    + "\"URL\":\"" + wsUrl + "\","
                                    + "\"ClientConfig\":{\"PingInterval\":1,\"ReconnectInterval\":30}}}");
                }
                if (request.getPath() != null && request.getPath().startsWith("/ws/v2")) {
                    return new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                        @Override
                        public void onOpen(WebSocket webSocket, Response response) {
                            // 1. Send binary pbbp2 DATA frame carrying im.message.receive_v1
                            FeishuPbbp2Frame dataFrame = new FeishuPbbp2Frame()
                                    .setSeqId(101L)
                                    .setLogId(202L)
                                    .setService(778899)
                                    .setMethod(FeishuPbbp2Frame.METHOD_DATA)
                                    .addHeader("type", "event")
                                    .addHeader("message_id", "pb_msg_101")
                                    .addHeader("sum", "1")
                                    .addHeader("seq", "0")
                                    .setPayload(binaryEventJson.getBytes(StandardCharsets.UTF_8));
                            webSocket.send(ByteString.of(dataFrame.toByteArray()));

                            // 2. Send JSON ping control frame + JSON card.action.trigger event frame
                            webSocket.send("{\"type\":\"ping\",\"seq_id\":7}");
                            webSocket.send(jsonCardEvent);
                        }

                        @Override
                        public void onMessage(WebSocket webSocket, ByteString bytes) {
                            try {
                                FeishuPbbp2Frame frame = FeishuPbbp2Frame.parseFrom(bytes.toByteArray());
                                if (frame.getMethod() == FeishuPbbp2Frame.METHOD_CONTROL
                                        && "ping".equalsIgnoreCase(frame.getHeader("type"))) {
                                    binaryPingFrames.add(frame);
                                    binaryPingReceived.countDown();
                                } else if (frame.getMethod() == FeishuPbbp2Frame.METHOD_DATA) {
                                    binaryAckFrames.add(frame);
                                    binaryAckReceived.countDown();
                                }
                            } catch (Exception ex) {
                                throw new RuntimeException(ex);
                            }
                        }

                        @Override
                        public void onMessage(WebSocket webSocket, String text) {
                            jsonAckFrames.add(text);
                            jsonAckReceived.countDown();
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

        FeishuChannelConfig config = FeishuChannelConfig.builder()
                .endpointId("feishu-local")
                .wsEndpointBaseUrl(server.url("/").toString())
                .appId("cli_feishu_1")
                .appSecret("sec_feishu_1")
                .longConnectionEnabled(true)
                .build();

        FeishuLongConnectionReceiver receiver = new FeishuLongConnectionReceiver(
                config,
                httpClient,
                clock::get,
                ChannelReconnectBackoff.fixed(20L),
                null
        );

        List<ChannelInboundMessage> received = new CopyOnWriteArrayList<ChannelInboundMessage>();
        CountDownLatch twoEvents = new CountDownLatch(2);
        receiver.start(msg -> {
            received.add(msg);
            twoEvents.countDown();
        });

        try {
            assertTrue("Expected 2 Feishu events", twoEvents.await(5L, TimeUnit.SECONDS));
            assertTrue("Expected binary pbbp2 ACK frame", binaryAckReceived.await(5L, TimeUnit.SECONDS));
            assertTrue("Expected JSON pong + ACK frames", jsonAckReceived.await(5L, TimeUnit.SECONDS));
            assertTrue("Expected periodic pbbp2 ping frame", binaryPingReceived.await(5L, TimeUnit.SECONDS));

            // Verify endpoint negotiation request
            JsonNode reqJson = JsonCodec.readTree(negotiateBodyRef.get());
            assertEquals("cli_feishu_1", reqJson.path("AppID").asText());
            assertEquals("sec_feishu_1", reqJson.path("AppSecret").asText());

            // Verify binary pbbp2 ACK
            assertEquals(1, binaryAckFrames.size());
            FeishuPbbp2Frame ack = binaryAckFrames.get(0);
            assertEquals(101L, ack.getSeqId());
            assertEquals(202L, ack.getLogId());
            assertEquals(778899, ack.getService());
            assertNotNull(ack.getHeader("biz_rt"));
            JsonNode ackPayload = JsonCodec.readTree(ack.getPayloadUtf8());
            assertEquals(200, ackPayload.path("code").asInt());

            // Verify periodic binary ping
            assertFalse(binaryPingFrames.isEmpty());
            assertEquals(778899, binaryPingFrames.get(0).getService());
            assertEquals("ping", binaryPingFrames.get(0).getHeader("type"));

            // Verify JSON pong + card ACK
            JsonNode jsonPong = JsonCodec.readTree(jsonAckFrames.get(0));
            assertEquals("pong", jsonPong.path("type").asText());
            assertEquals(7, jsonPong.path("seq_id").asInt());

            JsonNode jsonCardAck = JsonCodec.readTree(jsonAckFrames.get(1));
            assertEquals(200, jsonCardAck.path("code").asInt());
            assertEquals("ev_card_2", jsonCardAck.path("event_id").asText());

            // Verify dispatched messages
            ChannelInboundMessage msg1 = received.get(0);
            assertEquals("feishu-local", msg1.getChannelId());
            assertEquals("ev_pb_1", msg1.getEventId());
            assertEquals("oc_chat_1", msg1.getConversationId());
            assertEquals("ou_alice", msg1.getSenderId());
            assertEquals("hello from pbbp2", msg1.getText());
            assertEquals("om_pb_1", msg1.getMessageId());
            assertFalse(msg1.isCardAction());

            ChannelInboundMessage msg2 = received.get(1);
            assertEquals("feishu-local", msg2.getChannelId());
            assertEquals("ev_card_2", msg2.getEventId());
            assertEquals("oc_chat_2", msg2.getConversationId());
            assertEquals("ou_bob", msg2.getSenderId());
            assertEquals("confirm", msg2.getText());
            assertEquals("tok_card_2", msg2.getReplyToken());
            assertTrue(msg2.isCardAction());
            assertEquals("card_f1", msg2.getCardAction().get("cardId"));
            assertEquals("confirm", msg2.getCardAction().get("optionId"));

            ChannelReceiverHealth health = receiver.health();
            assertEquals(ReceiverStatus.CONNECTED, health.getStatus());
            assertTrue(health.getLastConnectedAt() > 0L);
            assertTrue(health.getLastEventAt() > 0L);

            receiver.stop();
            assertTrue("Expected WebSocket close on stop()", clientCloseReceived.await(5L, TimeUnit.SECONDS));
            assertEquals(1000, closeCodeRef.get());
            assertEquals(ReceiverStatus.STOPPED, receiver.status());
            assertFalse(receiver.isRunning());
        } finally {
            receiver.stop();
        }
    }
}
