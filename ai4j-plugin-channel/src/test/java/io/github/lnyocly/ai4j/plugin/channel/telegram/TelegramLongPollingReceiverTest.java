package io.github.lnyocly.ai4j.plugin.channel.telegram;

import io.github.lnyocly.ai4j.plugin.channel.CardCallbackCodec;
import io.github.lnyocly.ai4j.plugin.channel.ChannelInboundMessage;
import io.github.lnyocly.ai4j.plugin.channel.ChannelReceiverHealth;
import io.github.lnyocly.ai4j.plugin.channel.ChannelReconnectBackoff;
import io.github.lnyocly.ai4j.plugin.channel.ReceiverStatus;
import okhttp3.OkHttpClient;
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TelegramLongPollingReceiverTest {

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
    public void pollsMessagesAndCallbackQueriesAdvancesOffsetAndStopsCleanly() throws Exception {
        CardCallbackCodec codec = new CardCallbackCodec();
        String callbackToken = codec.encode("card_deploy_1", "approve");

        AtomicInteger pollCount = new AtomicInteger(0);
        List<String> observedPaths = new CopyOnWriteArrayList<String>();
        CountDownLatch secondPollSeen = new CountDownLatch(1);

        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                observedPaths.add(request.getPath());
                int n = pollCount.incrementAndGet();
                if (n == 1) {
                    return jsonResponse("{\"ok\":true,\"result\":["
                            + "{\"update_id\":100,\"message\":{\"message_id\":55,\"chat\":{\"id\":8801},"
                            + "\"from\":{\"id\":42,\"username\":\"alice\"},\"text\":\"hello bot\"}},"
                            + "{\"update_id\":101,\"callback_query\":{\"id\":\"cq_99\","
                            + "\"from\":{\"id\":42,\"first_name\":\"Alice\",\"last_name\":\"Lin\"},"
                            + "\"message\":{\"message_id\":56,\"chat\":{\"id\":8801}},"
                            + "\"data\":\"" + callbackToken + "\"}}"
                            + "]}");
                }
                secondPollSeen.countDown();
                return jsonResponse("{\"ok\":true,\"result\":[]}")
                        .setBodyDelay(50L, TimeUnit.MILLISECONDS);
            }
        });

        AtomicLong persistedOffset = new AtomicLong(50L);
        TelegramChannelConfig config = TelegramChannelConfig.builder()
                .endpointId("tg-local")
                .apiBaseUrl(server.url("/").toString())
                .botToken("123:TOKEN")
                .longConnectionEnabled(true)
                .longPollTimeoutSeconds(1)
                .build();

        TelegramLongPollingReceiver receiver = new TelegramLongPollingReceiver(
                config,
                httpClient,
                clock::get,
                ChannelReconnectBackoff.fixed(20L),
                codec,
                persistedOffset::get,
                persistedOffset::set
        );

        List<ChannelInboundMessage> received = new CopyOnWriteArrayList<ChannelInboundMessage>();
        CountDownLatch twoMessages = new CountDownLatch(2);
        receiver.start(msg -> {
            received.add(msg);
            twoMessages.countDown();
        });

        try {
            assertTrue("Expected 2 Telegram inbound messages", twoMessages.await(5L, TimeUnit.SECONDS));
            assertTrue("Expected second poll acknowledging offset", secondPollSeen.await(5L, TimeUnit.SECONDS));

            assertEquals(2, received.size());
            ChannelInboundMessage textMsg = received.get(0);
            assertEquals("tg-local", textMsg.getChannelId());
            assertEquals("100", textMsg.getEventId());
            assertEquals("8801", textMsg.getConversationId());
            assertEquals("42", textMsg.getSenderId());
            assertEquals("alice", textMsg.getSenderName());
            assertEquals("hello bot", textMsg.getText());
            assertEquals("55", textMsg.getMessageId());
            assertFalse(textMsg.isCardAction());

            ChannelInboundMessage cbMsg = received.get(1);
            assertEquals("tg-local", cbMsg.getChannelId());
            assertEquals("101", cbMsg.getEventId());
            assertEquals("8801", cbMsg.getConversationId());
            assertEquals("42", cbMsg.getSenderId());
            assertEquals("Alice Lin", cbMsg.getSenderName());
            assertEquals("cq_99", cbMsg.getReplyToken());
            assertTrue(cbMsg.isCardAction());
            assertEquals("card_deploy_1", cbMsg.getCardAction().get("cardId"));
            assertEquals("approve", cbMsg.getCardAction().get("optionId"));
            assertEquals("cq_99", cbMsg.getCardAction().get("callbackQueryId"));

            assertEquals(102L, receiver.getNextOffset());
            assertEquals(102L, persistedOffset.get());

            assertTrue("Initial poll should include offset=50 and allowed_updates",
                    observedPaths.get(0).contains("offset=50")
                            && observedPaths.get(0).contains("timeout=1")
                            && observedPaths.get(0).contains("allowed_updates="));
            assertTrue("Second poll should advance offset to 102, got: " + observedPaths.get(1),
                    observedPaths.get(1).contains("offset=102"));

            ChannelReceiverHealth health = receiver.health();
            assertEquals(ReceiverStatus.CONNECTED, health.getStatus());
            assertTrue(health.getLastConnectedAt() > 0L);
            assertTrue(health.getLastEventAt() > 0L);
            assertEquals(0, health.getReconnectAttempts());
        } finally {
            receiver.stop();
        }

        assertFalse(receiver.isRunning());
        assertEquals(ReceiverStatus.STOPPED, receiver.status());
    }

    @Test
    public void recoversAfterTransientErrorAndCancelsInFlightPollOnStop() throws Exception {
        AtomicInteger calls = new AtomicInteger(0);
        CountDownLatch slowPollStarted = new CountDownLatch(1);
        CountDownLatch releaseSlowPoll = new CountDownLatch(1);
        CountDownLatch recoveredMsg = new CountDownLatch(1);

        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                int n = calls.incrementAndGet();
                if (n == 1) {
                    return new MockResponse().setResponseCode(502).setBody("bad gateway");
                }
                if (n == 2) {
                    return jsonResponse("{\"ok\":true,\"result\":["
                            + "{\"update_id\":200,\"message\":{\"message_id\":77,\"chat\":{\"id\":100},"
                            + "\"from\":{\"id\":100,\"username\":\"bob\"},\"text\":\"after recovery\"}}"
                            + "]}");
                }
                slowPollStarted.countDown();
                releaseSlowPoll.await(5L, TimeUnit.SECONDS);
                return jsonResponse("{\"ok\":true,\"result\":[]}");
            }
        });

        TelegramLongPollingReceiver receiver = new TelegramLongPollingReceiver(
                TelegramChannelConfig.builder()
                        .endpointId("tg-retry")
                        .apiBaseUrl(server.url("/").toString())
                        .botToken("999:RETRY")
                        .longConnectionEnabled(true)
                        .longPollTimeoutSeconds(0)
                        .build(),
                httpClient,
                ChannelReconnectBackoff.fixed(30L)
        );

        List<ChannelInboundMessage> received = new CopyOnWriteArrayList<ChannelInboundMessage>();
        receiver.start(msg -> {
            received.add(msg);
            recoveredMsg.countDown();
        });

        try {
            assertTrue("Expected message after backoff recovery", recoveredMsg.await(5L, TimeUnit.SECONDS));
            assertEquals(1, received.size());
            assertEquals("after recovery", received.get(0).getText());
            assertTrue("Expected slow in-flight poll to begin", slowPollStarted.await(5L, TimeUnit.SECONDS));

            long stopStart = System.currentTimeMillis();
            receiver.stop();
            long stopElapsed = System.currentTimeMillis() - stopStart;
            assertTrue("stop() should cancel in-flight call promptly, took " + stopElapsed + "ms", stopElapsed < 2500L);
            assertNotNull(receiver.health());
            assertEquals(ReceiverStatus.STOPPED, receiver.status());
        } finally {
            releaseSlowPoll.countDown();
            receiver.stop();
        }
    }

    private static MockResponse jsonResponse(String json) {
        return new MockResponse()
                .addHeader("Content-Type", "application/json")
                .setBody(json);
    }
}
