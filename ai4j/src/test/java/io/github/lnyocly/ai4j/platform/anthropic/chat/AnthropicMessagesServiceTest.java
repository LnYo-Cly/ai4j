package io.github.lnyocly.ai4j.platform.anthropic.chat;

import io.github.lnyocly.ai4j.config.AnthropicConfig;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicChatCompletion;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicMessage;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicUsage;
import io.github.lnyocly.ai4j.platform.anthropic.errors.AnthropicApiException;
import io.github.lnyocly.ai4j.platform.anthropic.stream.AnthropicStreamHandler;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.service.PlatformType;
import io.github.lnyocly.ai4j.service.factory.AiService;
import okhttp3.Request;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.sse.EventSource;
import okhttp3.sse.EventSourceListener;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class AnthropicMessagesServiceTest {

    private static AnthropicMessagesService newService() {
        Configuration configuration = new Configuration();
        configuration.setAnthropicConfig(new AnthropicConfig());
        return new AnthropicMessagesService(configuration);
    }

    private static class Capture implements AnthropicStreamHandler {
        String startId;
        String startModel;
        final StringBuilder text = new StringBuilder();
        final StringBuilder thinking = new StringBuilder();
        final List<String> toolUseStart = new ArrayList<String>();
        final List<String> toolUseComplete = new ArrayList<String>();
        String stopReason;
        long stopOut;
        AnthropicUsage latestUsage;
        boolean completed;
        Throwable error;

        @Override
        public void onStart(String messageId, String model) {
            this.startId = messageId;
            this.startModel = model;
        }

        @Override
        public void onDeltaText(String t) {
            text.append(t);
        }

        @Override
        public void onThinkingDelta(String t) {
            thinking.append(t);
        }

        @Override
        public void onToolUseStart(int index, String toolUseId, String name) {
            toolUseStart.add(index + ":" + toolUseId + ":" + name);
        }

        @Override
        public void onToolUseComplete(int index, String toolUseId, String name, String inputJson) {
            toolUseComplete.add(index + ":" + toolUseId + ":" + name + ":" + inputJson);
        }

        @Override
        public void onStopReason(String stopReason, long inputTokens, long outputTokens) {
            this.stopReason = stopReason;
            this.stopOut = outputTokens;
        }

        @Override
        public void onUsage(AnthropicUsage usage) {
            this.latestUsage = usage;
        }

        @Override
        public void onComplete() {
            this.completed = true;
        }

        @Override
        public void onError(Throwable t) {
            this.error = t;
        }
    }

    private static void feed(EventSourceListener listener, String json) {
        listener.onEvent(null, null, null, json);
    }

    @Test
    public void shouldRouteTextAndThinkingAndToolEvents() {
        AnthropicMessagesService service = newService();
        Capture capture = new Capture();
        EventSourceListener listener = service.toEventListener(capture, null, null);

        feed(listener, "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"model\":\"glm-5.1\"}}");
        feed(listener, "{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\"}}");
        feed(listener, "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"let me think\"}}");
        feed(listener, "{\"type\":\"content_block_stop\",\"index\":0}");
        feed(listener, "{\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}");
        feed(listener, "{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hi\"}}");
        feed(listener, "{\"type\":\"content_block_stop\",\"index\":1}");
        feed(listener, "{\"type\":\"content_block_start\",\"index\":2,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"get_weather\"}}");
        feed(listener, "{\"type\":\"content_block_delta\",\"index\":2,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"city\\\":\\\"北京\\\"}\"}}");
        feed(listener, "{\"type\":\"content_block_stop\",\"index\":2}");
        feed(listener, "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},\"usage\":{\"output_tokens\":7}}");
        feed(listener, "{\"type\":\"message_stop\"}");

        Assert.assertEquals("msg_1", capture.startId);
        Assert.assertEquals("glm-5.1", capture.startModel);
        Assert.assertEquals("let me think", capture.thinking.toString());
        Assert.assertEquals("Hi", capture.text.toString());
        Assert.assertEquals("2:toolu_1:get_weather", capture.toolUseStart.get(0));
        Assert.assertEquals("2:toolu_1:get_weather:{\"city\":\"北京\"}", capture.toolUseComplete.get(0));
        Assert.assertEquals("tool_use", capture.stopReason);
        Assert.assertEquals(7L, capture.stopOut);
        Assert.assertTrue(capture.completed);
    }

    @Test
    public void shouldBeRegisteredUnderAnthropicAsMessagesService() {
        Configuration configuration = new Configuration();
        configuration.setAnthropicConfig(new AnthropicConfig());
        Object svc = new AiService(configuration).getMessagesService(PlatformType.ANTHROPIC);
        Assert.assertTrue(svc instanceof AnthropicMessagesService);
    }

    @Test
    public void shouldExposeAnthropicCacheUsageFromStreamEvents() {
        AnthropicMessagesService service = newService();
        Capture capture = new Capture();
        EventSourceListener listener = service.toEventListener(capture, null, null);

        feed(listener, "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"model\":\"claude-test\","
                + "\"usage\":{\"input_tokens\":10,\"output_tokens\":8,\"cache_read_input_tokens\":70,\"cache_creation_input_tokens\":30,"
                + "\"cache_creation\":{\"ephemeral_5m_input_tokens\":20,\"ephemeral_1h_input_tokens\":10},"
                + "\"output_tokens_details\":{\"thinking_tokens\":4},"
                + "\"server_tool_use\":{\"web_fetch_requests\":2,\"web_search_requests\":3},"
                + "\"inference_geo\":\"us\",\"service_tier\":\"priority\"}}}");

        Assert.assertNotNull(capture.latestUsage);
        Assert.assertEquals(10L, capture.latestUsage.getInputTokens());
        Assert.assertEquals(8L, capture.latestUsage.getOutputTokens());
        Assert.assertEquals(Long.valueOf(70L), capture.latestUsage.getCacheReadInputTokens());
        Assert.assertEquals(Long.valueOf(30L), capture.latestUsage.getCacheCreationInputTokens());
        Assert.assertEquals(Long.valueOf(20L), capture.latestUsage.getCacheCreation().getEphemeral5mInputTokens());
        Assert.assertEquals(Long.valueOf(10L), capture.latestUsage.getCacheCreation().getEphemeral1hInputTokens());
        Assert.assertEquals(Long.valueOf(4L), capture.latestUsage.getOutputTokensDetails().getThinkingTokens());
        Assert.assertEquals(Long.valueOf(2L), capture.latestUsage.getServerToolUse().getWebFetchRequests());
        Assert.assertEquals(Long.valueOf(3L), capture.latestUsage.getServerToolUse().getWebSearchRequests());
        Assert.assertEquals("us", capture.latestUsage.getInferenceGeo());
        Assert.assertEquals("priority", capture.latestUsage.getServiceTier());
    }

    @Test
    public void shouldRetainFourBucketUsageConstructor() {
        AnthropicUsage usage = new AnthropicUsage(10L, 8L, Long.valueOf(70L), Long.valueOf(30L));

        Assert.assertEquals(10L, usage.getInputTokens());
        Assert.assertEquals(8L, usage.getOutputTokens());
        Assert.assertEquals(Long.valueOf(70L), usage.getCacheReadInputTokens());
        Assert.assertEquals(Long.valueOf(30L), usage.getCacheCreationInputTokens());
    }

    @Test
    public void shouldHandleInBandSseErrorFrameCancelEventSourceAndReleaseCompleteSink() {
        AnthropicMessagesService service = newService();
        Capture capture = new Capture();
        final AtomicInteger completeCount = new AtomicInteger();
        final AtomicReference<Throwable> errorRef = new AtomicReference<Throwable>();
        final AtomicBoolean cancelled = new AtomicBoolean();
        EventSource stubSource = new EventSource() {
            @Override
            public Request request() {
                return new Request.Builder().url("https://unit.test/v1/messages").build();
            }

            @Override
            public void cancel() {
                cancelled.set(true);
            }
        };

        EventSourceListener listener = service.toEventListener(capture, new Runnable() {
            @Override
            public void run() {
                completeCount.incrementAndGet();
            }
        }, errorRef);

        listener.onEvent(stubSource, null, "error",
                "{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}");
        // Follow-up transport failure/close after cancel must not overwrite the in-band error
        listener.onFailure(stubSource, new RuntimeException("canceled"), null);
        listener.onClosed(stubSource);

        Assert.assertTrue("in-band error must cancel active EventSource", cancelled.get());
        Assert.assertEquals("completeSink must run once", 1, completeCount.get());
        Assert.assertTrue(errorRef.get() instanceof AnthropicApiException.AnthropicOverloadedException);
        Assert.assertEquals("Overloaded", errorRef.get().getMessage());
        Assert.assertSame(errorRef.get(), capture.error);
        Assert.assertFalse(capture.completed);
    }

    @Test(timeout = 5_000L)
    public void shouldFailMessagesStreamImmediatelyOnInBandErrorFrame() throws Exception {
        MockWebServer server = new MockWebServer();
        server.start();
        try {
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setHeader("request-id", "req_anthropic_err")
                    .setBody("event: message_start\n"
                            + "data: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_err\",\"model\":\"claude-test\"}}\n\n"
                            + "event: error\n"
                            + "data: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}\n\n"));

            AnthropicConfig config = new AnthropicConfig();
            config.setApiHost(server.url("/").toString());
            config.setApiKey("test-key");
            Configuration configuration = new Configuration();
            configuration.setAnthropicConfig(config);
            AnthropicMessagesService service = new AnthropicMessagesService(configuration);

            AnthropicChatCompletion request = new AnthropicChatCompletion();
            request.setModel("claude-test");
            request.setMaxTokens(64);
            AnthropicMessage user = new AnthropicMessage();
            user.setRole("user");
            user.setContent("hi");
            request.setMessages(Collections.singletonList(user));

            Capture capture = new Capture();
            try {
                service.messagesStream(request, capture);
                Assert.fail("Expected AnthropicOverloadedException");
            } catch (AnthropicApiException.AnthropicOverloadedException expected) {
                Assert.assertEquals("overloaded_error", expected.getType());
                Assert.assertEquals("Overloaded", expected.getMessage());
                Assert.assertEquals("req_anthropic_err", expected.getRequestId());
            }
            Assert.assertTrue(capture.error instanceof AnthropicApiException.AnthropicOverloadedException);
            Assert.assertFalse(capture.completed);
        } finally {
            server.shutdown();
        }
    }

    @Test(timeout = 5_000L)
    public void shouldFailMessagesStreamImmediatelyWhenClosedWithoutMessageStop() throws Exception {
        MockWebServer server = new MockWebServer();
        server.start();
        try {
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("event: message_start\n"
                            + "data: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_trunc\",\"model\":\"claude-test\"}}\n\n"
                            + "event: content_block_delta\n"
                            + "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"partial\"}}\n\n"));

            AnthropicConfig config = new AnthropicConfig();
            config.setApiHost(server.url("/").toString());
            config.setApiKey("test-key");
            Configuration configuration = new Configuration();
            configuration.setAnthropicConfig(config);
            AnthropicMessagesService service = new AnthropicMessagesService(configuration);

            AnthropicChatCompletion request = new AnthropicChatCompletion();
            request.setModel("claude-test");
            request.setMaxTokens(64);
            AnthropicMessage user = new AnthropicMessage();
            user.setRole("user");
            user.setContent("hi");
            request.setMessages(Collections.singletonList(user));

            Capture capture = new Capture();
            try {
                service.messagesStream(request, capture);
                Assert.fail("Expected incomplete_stream AnthropicApiException");
            } catch (AnthropicApiException expected) {
                Assert.assertEquals("incomplete_stream", expected.getType());
            }
            Assert.assertEquals("partial", capture.text.toString());
            Assert.assertNotNull(capture.error);
            Assert.assertFalse(capture.completed);
        } finally {
            server.shutdown();
        }
    }
}
