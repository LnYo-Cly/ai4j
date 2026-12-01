package io.github.lnyocly.ai4j.plugin.channel;

import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelConfig;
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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ChannelLongConnectionManagerTest {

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
    public void backoffComputesDeterministicExponentialCappedAndJitteredDelays() {
        ChannelReconnectBackoff deterministic = new ChannelReconnectBackoff(100L, 1_000L, 2.0d, 0.2d, () -> 0.5d);
        assertEquals(100L, deterministic.nextDelayMs(1));
        assertEquals(200L, deterministic.nextDelayMs(2));
        assertEquals(400L, deterministic.nextDelayMs(3));
        assertEquals(800L, deterministic.nextDelayMs(4));
        assertEquals(1_000L, deterministic.nextDelayMs(5));
        assertEquals(1_000L, deterministic.nextDelayMs(10));

        ChannelReconnectBackoff minJitter = new ChannelReconnectBackoff(100L, 1_000L, 2.0d, 0.2d, () -> 0.0d);
        assertEquals(80L, minJitter.nextDelayMs(1));
        assertEquals(800L, minJitter.nextDelayMs(5));

        ChannelReconnectBackoff maxJitter = new ChannelReconnectBackoff(100L, 1_000L, 2.0d, 0.2d, () -> 1.0d);
        assertEquals(120L, maxJitter.nextDelayMs(1));
        assertEquals(1_000L, maxJitter.nextDelayMs(5));
    }

    @Test
    public void managesMultiChannelLifecycleHealthSnapshotsAndReload() throws Exception {
        AtomicBoolean tgSentOnce = new AtomicBoolean(false);
        final String dingWsUrl = server.url("/ding/ws").toString().replaceFirst("^http", "ws");
        final String feishuWsUrl = server.url("/feishu/ws?service_id=1001").toString().replaceFirst("^http", "ws");

        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if (path != null && path.startsWith("/bot123:TG/getUpdates")) {
                    if (tgSentOnce.compareAndSet(false, true)) {
                        return jsonResponse("{\"ok\":true,\"result\":[{\"update_id\":1,"
                                + "\"message\":{\"message_id\":10,\"chat\":{\"id\":500},"
                                + "\"from\":{\"id\":500,\"username\":\"tguser\"},\"text\":\"from-tg\"}}]}");
                    }
                    return jsonResponse("{\"ok\":true,\"result\":[]}").setBodyDelay(50L, TimeUnit.MILLISECONDS);
                }
                if ("/v1.0/gateway/connections/open".equals(path)) {
                    return jsonResponse("{\"endpoint\":\"" + dingWsUrl + "\",\"ticket\":\"t-1\"}");
                }
                if (path != null && path.startsWith("/ding/ws")) {
                    return new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                        @Override
                        public void onOpen(WebSocket webSocket, Response response) {
                            webSocket.send("{\"type\":\"CALLBACK\","
                                    + "\"headers\":{\"topic\":\"/v1.0/im/bot/messages/get\",\"messageId\":\"d-1\"},"
                                    + "\"data\":\"{\\\"msgId\\\":\\\"dm1\\\",\\\"conversationId\\\":\\\"cid1\\\","
                                    + "\\\"senderStaffId\\\":\\\"u1\\\",\\\"text\\\":{\\\"content\\\":\\\"from-ding\\\"}}\"}");
                        }

                        @Override
                        public void onClosing(WebSocket webSocket, int code, String reason) {
                            webSocket.close(1000, "bye");
                        }
                    });
                }
                if ("/callback/ws/endpoint".equals(path)) {
                    return jsonResponse("{\"code\":0,\"msg\":\"ok\",\"data\":{\"URL\":\"" + feishuWsUrl
                            + "\",\"ClientConfig\":{\"PingInterval\":60}}}");
                }
                if (path != null && path.startsWith("/feishu/ws")) {
                    return new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                        @Override
                        public void onOpen(WebSocket webSocket, Response response) {
                            webSocket.send("{\"schema\":\"2.0\","
                                    + "\"header\":{\"event_id\":\"f-1\",\"event_type\":\"im.message.receive_v1\"},"
                                    + "\"event\":{\"sender\":{\"sender_id\":{\"open_id\":\"ou_1\"}},"
                                    + "\"message\":{\"message_id\":\"om_1\",\"chat_id\":\"oc_1\",\"message_type\":\"text\","
                                    + "\"content\":\"{\\\"text\\\":\\\"from-feishu\\\"}\"}}}");
                        }

                        @Override
                        public void onClosing(WebSocket webSocket, int code, String reason) {
                            webSocket.close(1000, "bye");
                        }
                    });
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        // Initial config: Telegram + DingTalk enabled for long-connection; Feishu has longConnectionEnabled=false
        ChannelPluginConfig initialConfig = ChannelPluginConfig.builder()
                .telegram(TelegramChannelConfig.builder()
                        .endpointId("tg-mgr")
                        .apiBaseUrl(server.url("/").toString())
                        .botToken("123:TG")
                        .longConnectionEnabled(true)
                        .longPollTimeoutSeconds(0)
                        .build())
                .dingTalk(DingTalkChannelConfig.builder()
                        .endpointId("ding-mgr")
                        .streamBaseUrl(server.url("/").toString())
                        .appKey("dk")
                        .appSecret("ds")
                        .longConnectionEnabled(true)
                        .build())
                .feishu(FeishuChannelConfig.builder()
                        .endpointId("feishu-mgr")
                        .wsEndpointBaseUrl(server.url("/").toString())
                        .appId("fa")
                        .appSecret("fs")
                        .longConnectionEnabled(false)
                        .build())
                .build();

        ChannelLongConnectionManager manager = new ChannelLongConnectionManager(
                initialConfig,
                httpClient,
                clock::get,
                ChannelReconnectBackoff.fixed(20L)
        );

        assertEquals(2, manager.receivers().size());
        assertTrue(manager.receiver("tg-mgr").isPresent());
        assertTrue(manager.receiver("ding-mgr").isPresent());
        assertFalse(manager.receiver("feishu-mgr").isPresent());

        List<ChannelInboundMessage> messages = new CopyOnWriteArrayList<ChannelInboundMessage>();
        CountDownLatch twoInitial = new CountDownLatch(2);
        CountDownLatch feishuAfterReload = new CountDownLatch(1);

        try {
            manager.startAll(msg -> {
                messages.add(msg);
                if ("tg-mgr".equals(msg.getChannelId()) || "ding-mgr".equals(msg.getChannelId())) {
                    twoInitial.countDown();
                } else if ("feishu-mgr".equals(msg.getChannelId())) {
                    feishuAfterReload.countDown();
                }
            });

            assertTrue("Expected messages from Telegram and DingTalk", twoInitial.await(5L, TimeUnit.SECONDS));
            assertTrue(manager.isRunning());

            List<ChannelReceiverHealth> snapshots = manager.healthSnapshots();
            assertEquals(2, snapshots.size());
            Map<String, ChannelReceiverHealth> byId = new LinkedHashMap<String, ChannelReceiverHealth>();
            for (ChannelReceiverHealth h : snapshots) {
                byId.put(h.getChannelId(), h);
            }
            assertEquals(ReceiverStatus.CONNECTED, byId.get("tg-mgr").getStatus());
            assertEquals(ReceiverStatus.CONNECTED, byId.get("ding-mgr").getStatus());
            assertTrue(byId.get("tg-mgr").getLastEventAt() > 0L);
            assertTrue(byId.get("ding-mgr").getLastEventAt() > 0L);

            // Reload config: switch to Feishu-only (missing credentials on DingTalk should be skipped)
            ChannelPluginConfig reloadedConfig = ChannelPluginConfig.builder()
                    .feishu(FeishuChannelConfig.builder()
                            .endpointId("feishu-mgr")
                            .wsEndpointBaseUrl(server.url("/").toString())
                            .appId("fa")
                            .appSecret("fs")
                            .longConnectionEnabled(true)
                            .build())
                    .dingTalk(DingTalkChannelConfig.builder()
                            .endpointId("ding-incomplete")
                            .appKey("only-key-no-secret")
                            .longConnectionEnabled(true)
                            .build())
                    .build();

            manager.reload(reloadedConfig);
            assertEquals(1, manager.receivers().size());
            assertTrue(manager.receiver("feishu-mgr").isPresent());
            assertFalse(manager.receiver("ding-incomplete").isPresent());
            assertTrue("Expected Feishu message after reload", feishuAfterReload.await(5L, TimeUnit.SECONDS));

            List<ChannelReceiverHealth> reloadedSnapshots = manager.healthSnapshots();
            assertEquals(1, reloadedSnapshots.size());
            assertEquals("feishu-mgr", reloadedSnapshots.get(0).getChannelId());
            assertEquals(ReceiverStatus.CONNECTED, reloadedSnapshots.get(0).getStatus());
        } finally {
            manager.stopAll();
        }

        assertFalse(manager.isRunning());
        for (ChannelReceiverHealth h : manager.healthSnapshots()) {
            assertEquals(ReceiverStatus.STOPPED, h.getStatus());
        }
    }

    private static MockResponse jsonResponse(String json) {
        return new MockResponse()
                .addHeader("Content-Type", "application/json")
                .setBody(json);
    }
}
