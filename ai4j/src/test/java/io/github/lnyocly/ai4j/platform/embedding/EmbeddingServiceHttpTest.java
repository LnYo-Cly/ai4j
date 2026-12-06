package io.github.lnyocly.ai4j.platform.embedding;

import io.github.lnyocly.ai4j.config.OllamaConfig;
import io.github.lnyocly.ai4j.config.OpenAiConfig;
import io.github.lnyocly.ai4j.exception.AiAuthException;
import io.github.lnyocly.ai4j.exception.AiHttpException;
import io.github.lnyocly.ai4j.exception.AiServerErrorException;
import io.github.lnyocly.ai4j.platform.ollama.embedding.OllamaEmbeddingService;
import io.github.lnyocly.ai4j.platform.openai.embedding.OpenAiEmbeddingService;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.service.Configuration;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.BufferedSource;
import okio.ForwardingSource;
import okio.Okio;
import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

public class EmbeddingServiceHttpTest {

    @Test
    public void openAiEmbeddingShouldThrowWithStatusAndBodyAndCloseResponseOnErrors() throws Exception {
        final AtomicInteger openBodies = new AtomicInteger(0);
        final AtomicInteger closedBodies = new AtomicInteger(0);
        OkHttpClient client = trackingClient(openBodies, closedBodies);

        MockWebServer server = new MockWebServer();
        server.enqueue(new MockResponse().setResponseCode(401)
                .setBody("{\"error\":{\"message\":\"invalid openai key\"}}"));
        server.enqueue(new MockResponse().setResponseCode(500)
                .setBody("upstream embedding backend crashed"));
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody(""));
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"object\":\"list\",\"model\":\"text-embedding-3-small\","
                        + "\"data\":[{\"object\":\"embedding\",\"index\":0,\"embedding\":[0.1,0.2]}]}"));
        server.start();
        try {
            Configuration config = new Configuration();
            config.setOkHttpClient(client);
            OpenAiConfig openAiConfig = new OpenAiConfig();
            openAiConfig.setApiHost(server.url("/").toString());
            openAiConfig.setApiKey("test-key");
            config.setOpenAiConfig(openAiConfig);

            OpenAiEmbeddingService service = new OpenAiEmbeddingService(config);
            Embedding req = Embedding.builder().model("text-embedding-3-small").input("hello").build();

            try {
                service.embedding(req);
                Assert.fail("Expected AiAuthException on 401");
            } catch (AiAuthException expected) {
                Assert.assertEquals(401, expected.getStatusCode());
                Assert.assertTrue(expected.getMessage().contains("401"));
                Assert.assertTrue(expected.getMessage().contains("invalid openai key"));
            }

            try {
                service.embedding(req);
                Assert.fail("Expected AiServerErrorException on 500");
            } catch (AiServerErrorException expected) {
                Assert.assertEquals(500, expected.getStatusCode());
                Assert.assertTrue(expected.getMessage().contains("500"));
                Assert.assertTrue(expected.getMessage().contains("upstream embedding backend crashed"));
            }

            try {
                service.embedding(req);
                Assert.fail("Expected IOException on empty 200 body");
            } catch (IOException expected) {
                Assert.assertTrue(expected.getMessage().contains("empty"));
            }

            EmbeddingResponse ok = service.embedding(req);
            Assert.assertNotNull(ok);
            Assert.assertEquals(1, ok.getData().size());
            Assert.assertEquals("All OkHttp response bodies must be closed", openBodies.get(), closedBodies.get());
        } finally {
            server.shutdown();
        }
    }

    @Test
    public void ollamaEmbeddingShouldThrowWithStatusAndBodyAndCloseResponseOnErrors() throws Exception {
        final AtomicInteger openBodies = new AtomicInteger(0);
        final AtomicInteger closedBodies = new AtomicInteger(0);
        OkHttpClient client = trackingClient(openBodies, closedBodies);

        MockWebServer server = new MockWebServer();
        server.enqueue(new MockResponse().setResponseCode(404)
                .setBody("{\"error\":\"model 'nomic-embed-text' not found\"}"));
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"model\":\"nomic-embed-text\",\"embeddings\":[[0.3,0.4]],\"prompt_eval_count\":5}"));
        server.start();
        try {
            Configuration config = new Configuration();
            config.setOkHttpClient(client);
            OllamaConfig ollamaConfig = new OllamaConfig();
            ollamaConfig.setApiHost(server.url("/").toString());
            ollamaConfig.setEmbeddingUrl("api/embed");
            config.setOllamaConfig(ollamaConfig);

            OllamaEmbeddingService service = new OllamaEmbeddingService(config);
            Embedding req = Embedding.builder()
                    .model("nomic-embed-text")
                    .input(Collections.singletonList("hello"))
                    .build();

            try {
                service.embedding(req);
                Assert.fail("Expected AiHttpException on Ollama 404");
            } catch (AiHttpException expected) {
                Assert.assertEquals(404, expected.getStatusCode());
                Assert.assertTrue(expected.getMessage().contains("404"));
                Assert.assertTrue(expected.getMessage().contains("nomic-embed-text"));
            }

            EmbeddingResponse ok = service.embedding(req);
            Assert.assertNotNull(ok);
            Assert.assertEquals(1, ok.getData().size());
            Assert.assertEquals("All OkHttp response bodies must be closed", openBodies.get(), closedBodies.get());
        } finally {
            server.shutdown();
        }
    }

    private static OkHttpClient trackingClient(final AtomicInteger opened, final AtomicInteger closed) {
        return new OkHttpClient.Builder()
                .addNetworkInterceptor(new Interceptor() {
                    @Override
                    public Response intercept(Chain chain) throws IOException {
                        Response response = chain.proceed(chain.request());
                        final ResponseBody delegate = response.body();
                        if (delegate == null) {
                            return response;
                        }
                        opened.incrementAndGet();
                        ResponseBody wrapped = new ResponseBody() {
                            private boolean isClosed = false;

                            @Override
                            public MediaType contentType() {
                                return delegate.contentType();
                            }

                            @Override
                            public long contentLength() {
                                return delegate.contentLength();
                            }

                            @Override
                            public BufferedSource source() {
                                return Okio.buffer(new ForwardingSource(delegate.source()) {
                                    @Override
                                    public void close() throws IOException {
                                        markClosed();
                                        super.close();
                                    }
                                });
                            }

                            @Override
                            public void close() {
                                markClosed();
                                delegate.close();
                            }

                            private synchronized void markClosed() {
                                if (!isClosed) {
                                    isClosed = true;
                                    closed.incrementAndGet();
                                }
                            }
                        };
                        return response.newBuilder().body(wrapped).build();
                    }
                })
                .build();
    }
}
