package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.client.ModelCallException;
import io.github.lnyocly.ai4j.client.ModelClient;
import io.github.lnyocly.ai4j.client.ModelClients;
import io.github.lnyocly.ai4j.exception.AiRateLimitException;
import io.github.lnyocly.ai4j.interceptor.ErrorInterceptor;
import io.github.lnyocly.ai4j.model.Message;
import io.github.lnyocly.ai4j.model.ModelRequest;
import io.github.lnyocly.ai4j.model.Protocol;
import io.github.lnyocly.ai4j.platform.openai.chat.OpenAiChatService;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.video.OpenAiVideoService;
import io.github.lnyocly.ai4j.protocol.Credentials;
import io.github.lnyocly.ai4j.protocol.Endpoint;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IVideoService;
import io.github.lnyocly.ai4j.service.PlatformType;
import io.github.lnyocly.ai4j.service.factory.AiService;
import io.github.lnyocly.ai4j.service.factory.AiServiceRegistry;
import okhttp3.Interceptor;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

public class AiServiceFirstChatAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(AiConfigAutoConfiguration.class);

    @Test
    public void starterFirstChatPathShouldExposeAiServiceAndOpenAiChatService() {
        contextRunner
                .withPropertyValues(
                        "ai.openai.api-key=unit-test-key",
                        "ai.openai.api-host=https://unit.test/",
                        "ai.openai.video-url=v1/custom-videos"
                )
                .run(context -> {
                    Assert.assertTrue(context.containsBean("aiService"));

                    AiService aiService = context.getBean(AiService.class);
                    Assert.assertNotNull(aiService.getConfiguration().getOkHttpClient());
                    Assert.assertEquals("unit-test-key", aiService.getConfiguration().getOpenAiConfig().getApiKey());
                    Assert.assertEquals("https://unit.test/", aiService.getConfiguration().getOpenAiConfig().getApiHost());
                    Assert.assertEquals("v1/custom-videos", aiService.getConfiguration().getOpenAiConfig().getVideoUrl());

                    IChatService chatService = aiService.getChatService(PlatformType.OPENAI);
                    Assert.assertTrue(chatService instanceof OpenAiChatService);
                    IVideoService videoService = aiService.getVideoService(PlatformType.OPENAI);
                    Assert.assertTrue(videoService instanceof OpenAiVideoService);
                });
    }

    @Test
    public void starterMultiInstanceShouldBindOpenAiMediaUrls() {
        contextRunner
                .withPropertyValues(
                        "ai.platforms[0].id=chatfire",
                        "ai.platforms[0].platform=openai",
                        "ai.platforms[0].api-key=chatfire-key",
                        "ai.platforms[0].api-host=https://api.chatfire.cn/",
                        "ai.platforms[0].image-generation-url=v1/images/generations",
                        "ai.platforms[0].responses-url=v1/responses",
                        "ai.platforms[0].video-url=v1/videos"
                )
                .run(context -> {
                    AiServiceRegistry registry = context.getBean(AiServiceRegistry.class);
                    AiService aiService = registry.getAiService("chatfire");

                    Assert.assertEquals("chatfire-key", aiService.getConfiguration().getOpenAiConfig().getApiKey());
                    Assert.assertEquals("https://api.chatfire.cn/", aiService.getConfiguration().getOpenAiConfig().getApiHost());
                    Assert.assertEquals("v1/images/generations", aiService.getConfiguration().getOpenAiConfig().getImageGenerationUrl());
                    Assert.assertEquals("v1/responses", aiService.getConfiguration().getOpenAiConfig().getResponsesUrl());
                    Assert.assertEquals("v1/videos", aiService.getConfiguration().getOpenAiConfig().getVideoUrl());
                    Assert.assertTrue(registry.getVideoService("chatfire") instanceof OpenAiVideoService);
                });
    }

    @Test
    public void starterShouldBindVectorLookupEndpoints() {
        contextRunner
                .withPropertyValues(
                        "ai.vector.qdrant.scroll=/custom/%s/scroll",
                        "ai.vector.milvus.query=/custom/milvus/query"
                )
                .run(context -> {
                    AiService aiService = context.getBean(AiService.class);
                    Assert.assertEquals("/custom/%s/scroll",
                            aiService.getConfiguration().getQdrantConfig().getScroll());
                    Assert.assertEquals("/custom/milvus/query",
                            aiService.getConfiguration().getMilvusConfig().getQuery());
                    Assert.assertTrue(aiService.getConfiguration().getRedisVectorConfig().getTagFields().contains("contentHash"));
                });
    }

    @Test
    public void starterOkHttpClientShouldPreserveTypedHttpExceptionsAndRetryAfter() throws Exception {
        MockWebServer server = new MockWebServer();
        server.start();
        try {
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Retry-After", "7")
                    .setBody("{\"error\":{\"message\":\"rate limited\"}}"));
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Retry-After", "7")
                    .setBody("{\"error\":{\"message\":\"rate limited\"}}"));

            contextRunner
                    .withPropertyValues(
                            "ai.openai.api-key=unit-test-key",
                            "ai.openai.api-host=" + server.url("/")
                    )
                    .run(context -> {
                        AiService aiService = context.getBean(AiService.class);
                        for (Interceptor interceptor : aiService.getConfiguration().getOkHttpClient().interceptors()) {
                            Assert.assertFalse("Starter OkHttpClient must not install ErrorInterceptor",
                                    interceptor instanceof ErrorInterceptor);
                        }

                        IChatService chatService = aiService.getChatService(PlatformType.OPENAI);
                        ChatCompletion chatReq = ChatCompletion.builder()
                                .model("gpt-4o-mini")
                                .message(ChatMessage.withUser("hello"))
                                .build();
                        try {
                            chatService.chatCompletion(chatReq);
                            Assert.fail("Expected AiRateLimitException");
                        } catch (AiRateLimitException expected) {
                            Assert.assertEquals(429, expected.getStatusCode());
                            Assert.assertEquals("rate limited", expected.getMessage());
                        }

                        Endpoint endpoint = Endpoint.builder(Protocol.CHAT_COMPLETIONS)
                                .name("starter-test")
                                .baseUrl(server.url("/").toString())
                                .credentials(Credentials.bearer("unit-test-key"))
                                .build();
                        ModelClient client = ModelClients.of(endpoint, aiService.getConfiguration());
                        ModelRequest modelRequest = ModelRequest.builder()
                                .protocol(Protocol.CHAT_COMPLETIONS)
                                .model("gpt-4o-mini")
                                .message(Message.user().text("hello").build())
                                .build();
                        try {
                            client.create(modelRequest);
                            Assert.fail("Expected ModelCallException");
                        } catch (ModelCallException expected) {
                            Assert.assertEquals(429, expected.getHttpStatus());
                            Assert.assertTrue(expected.isRetryable());
                            Assert.assertEquals(Long.valueOf(7000L), expected.getRetryAfterMillis());
                        }
                    });
        } finally {
            server.shutdown();
        }
    }
}
