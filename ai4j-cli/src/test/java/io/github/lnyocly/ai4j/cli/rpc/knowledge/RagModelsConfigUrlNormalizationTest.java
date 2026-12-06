package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.cli.provider.CliProvidersConfig;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.rerank.entity.RerankDocument;
import io.github.lnyocly.ai4j.rerank.entity.RerankRequest;
import io.github.lnyocly.ai4j.rerank.entity.RerankResponse;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IRerankService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Positive-control regression suite for {@code CLI-P0-2}: verifies Embedding &amp; Reranker URL
 * normalization across OpenRouter, Gemini, Zhipu, DashScope, Ollama, Jina, SiliconFlow, and
 * version-suffixed custom gateways, plus {@link RagModelsConfig.ClientCache} invalidation on
 * effective {@code (baseUrl, apiKey)} drift when reusing Chat provider profiles.
 */
public class RagModelsConfigUrlNormalizationTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testBuiltinAndVersionSuffixedEmbeddingUrlsNeverDuplicateVersionSegments() {
        assertEmbeddingUrl("openrouter", "", "https://openrouter.ai/api/v1/embeddings");
        assertEmbeddingUrl("openrouter", "https://openrouter.ai/api/v1", "https://openrouter.ai/api/v1/embeddings");
        assertEmbeddingUrl("gemini", "", "https://generativelanguage.googleapis.com/v1beta/openai/embeddings");
        assertEmbeddingUrl("gemini", "https://generativelanguage.googleapis.com/v1beta/openai",
                "https://generativelanguage.googleapis.com/v1beta/openai/embeddings");
        assertEmbeddingUrl("zhipu", "", "https://open.bigmodel.cn/api/paas/v4/embeddings");
        assertEmbeddingUrl("zhipu", "https://open.bigmodel.cn/api/paas/v4/",
                "https://open.bigmodel.cn/api/paas/v4/embeddings");
        assertEmbeddingUrl("zhipu", "https://open.bigmodel.cn/api/paas/",
                "https://open.bigmodel.cn/api/paas/v4/embeddings");
        assertEmbeddingUrl("openai", "", "https://api.openai.com/v1/embeddings");
        assertEmbeddingUrl("openai", "https://api.openai.com/v1", "https://api.openai.com/v1/embeddings");
        assertEmbeddingUrl("openai", "https://api.openai.com/v1/", "https://api.openai.com/v1/embeddings");
        assertEmbeddingUrl("openai", "https://proxy.example.com/api/v2/", "https://proxy.example.com/api/v2/embeddings");
        assertEmbeddingUrl("openai", "https://proxy.example.com/v1/embeddings",
                "https://proxy.example.com/v1/embeddings");
        assertEmbeddingUrl("openai", "https://v1.proxy.example.com/", "https://v1.proxy.example.com/v1/embeddings");
        assertEmbeddingUrl("dashscope", "", "https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");
        assertEmbeddingUrl("dashscope", "https://dashscope.aliyuncs.com/compatible-mode/v1/",
                "https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");
        assertEmbeddingUrl("ollama", "", "http://127.0.0.1:11434/api/embed");
        assertEmbeddingUrl("ollama", "http://127.0.0.1:11434/v1", "http://127.0.0.1:11434/api/embed");
        assertEmbeddingUrl("ollama", "http://127.0.0.1:11434/api/embed", "http://127.0.0.1:11434/api/embed");
    }

    @Test
    public void testRerankerUrlNormalizationNeverDuplicatesVersionOrProducesBlankPath() {
        assertRerankUrl("jina", "", "https://api.jina.ai/v1/rerank");
        assertRerankUrl("jina", "https://api.jina.ai/v1", "https://api.jina.ai/v1/rerank");
        assertRerankUrl("jina", "https://api.jina.ai/v1/rerank", "https://api.jina.ai/v1/rerank");
        assertRerankUrl("siliconflow", "https://api.siliconflow.cn/v1/", "https://api.siliconflow.cn/v1/rerank");
        assertRerankUrl("cohere", "https://api.cohere.com/v2", "https://api.cohere.com/v2/rerank");
        assertRerankUrl("zhipu", "https://open.bigmodel.cn/api/paas/v4/", "https://open.bigmodel.cn/api/paas/v4/rerank");
        assertRerankUrl("ollama", "", "http://127.0.0.1:11434/api/rerank");

        RagModelEndpointResolver.ResolvedEndpoint fullRerank =
                RagModelEndpointResolver.resolveRerankEndpoint("jina", "https://api.jina.ai/v1/rerank", "k");
        assertFalse("StandardRerankService requires non-blank rerank path", fullRerank.path.trim().isEmpty());
        assertEquals("rerank", fullRerank.path);
    }

    @Test
    public void testLiveHttpRequestsHitNormalizedEmbeddingAndRerankPaths() throws Exception {
        final AtomicReference<String> lastRequestLine = new AtomicReference<String>();
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            final int port = server.getLocalPort();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (!server.isClosed()) {
                        try (Socket client = server.accept()) {
                            client.setSoTimeout(3000);
                            BufferedReader in = new BufferedReader(
                                    new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                            String reqLine = in.readLine();
                            lastRequestLine.set(reqLine);
                            int contentLength = 0;
                            String header;
                            while ((header = in.readLine()) != null && !header.isEmpty()) {
                                if (header.toLowerCase().startsWith("content-length:")) {
                                    contentLength = Integer.parseInt(header.substring("content-length:".length()).trim());
                                }
                            }
                            if (contentLength > 0) {
                                char[] buf = new char[contentLength];
                                int read = 0;
                                while (read < contentLength) {
                                    int n = in.read(buf, read, contentLength - read);
                                    if (n < 0) break;
                                    read += n;
                                }
                            }
                            String json = (reqLine != null && reqLine.contains("rerank"))
                                    ? "{\"id\":\"r1\",\"model\":\"jina-reranker-v2\",\"results\":[{\"index\":0,\"relevance_score\":0.91}]}"
                                    : "{\"object\":\"list\",\"model\":\"text-embedding-3-small\",\"data\":[{\"index\":0,\"embedding\":[0.1,0.2,0.3]}]}";
                            byte[] body = json.getBytes(StandardCharsets.UTF_8);
                            OutputStream out = client.getOutputStream();
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                                    + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                            out.write(body);
                            out.flush();
                        } catch (IOException ignored) {
                            if (server.isClosed()) {
                                break;
                            }
                        }
                    }
                }
            }, "mock-rag-model-endpoint");
            t.setDaemon(true);
            t.start();

            RagModelsConfig cfg = new RagModelsConfig(
                    new RagModelsConfig.EmbeddingConfig("openrouter", "openai/text-embedding-3-small",
                            "http://127.0.0.1:" + port + "/api/v1/", "", "test-key", Integer.valueOf(3)),
                    new RagModelsConfig.RerankerConfig(true, "jina", "jina-reranker-v2",
                            "http://127.0.0.1:" + port + "/v1/rerank", "", "test-key")
            );

            try (RagModelsConfig.ManagedService<IEmbeddingService> emb =
                         cfg.createManagedEmbeddingService(Collections.<String, String>emptyMap(), null)) {
                EmbeddingResponse resp = emb.service.embedding(
                        Embedding.builder().model("openai/text-embedding-3-small").input("hello").build());
                assertNotNull(resp);
                assertTrue("Expected POST /api/v1/embeddings, got: " + lastRequestLine.get(),
                        lastRequestLine.get().startsWith("POST /api/v1/embeddings "));
            }

            try (RagModelsConfig.ManagedService<IRerankService> rr =
                         cfg.createManagedRerankService(Collections.<String, String>emptyMap())) {
                RerankResponse resp = rr.service.rerank(RerankRequest.builder()
                        .model("jina-reranker-v2")
                        .query("hello")
                        .documents(Collections.singletonList(RerankDocument.builder().text("world").build()))
                        .build());
                assertNotNull(resp);
                assertEquals(1, resp.getResults().size());
                assertTrue("Expected POST /v1/rerank, got: " + lastRequestLine.get(),
                        lastRequestLine.get().startsWith("POST /v1/rerank "));
            }
        }
    }

    @Test
    public void testClientCacheInvalidatesWhenReusedProviderProfileBaseUrlOrApiKeyChanges() throws Exception {
        Path ws = temp.newFolder("ws-cache").toPath();
        MutableProfileManager mgr = new MutableProfileManager(ws, "https://api.openai.com/v1", "key-v1");

        try (RagModelsConfig.ClientCache cache = new RagModelsConfig.ClientCache(Collections.<String, String>emptyMap())) {
            cache.setProviderConfigManager(mgr);
            RagModelsConfig cfg = new RagModelsConfig(
                    new RagModelsConfig.EmbeddingConfig("openai", "text-embedding-3-small", "", "", "",
                            Integer.valueOf(1536), "main-chat"),
                    RagModelsConfig.RerankerConfig.empty()
            );
            cache.updateConfig(cfg);

            IEmbeddingService first = cache.getEmbeddingService();
            assertNotNull(first);
            assertSame("Identical effective target must reuse cached client", first, cache.getEmbeddingService());

            // Rotate API key in reused provider profile without changing RagModelsConfig fields
            mgr.update("https://api.openai.com/v1", "key-v2");
            IEmbeddingService afterKeyRotate = cache.getEmbeddingService();
            assertNotNull(afterKeyRotate);
            assertNotSame("Rotating reused profile apiKey must invalidate cached embedding client",
                    first, afterKeyRotate);

            // Change baseUrl in reused provider profile without changing RagModelsConfig fields
            mgr.update("https://openrouter.ai/api/v1/", "key-v2");
            IEmbeddingService afterUrlChange = cache.getEmbeddingService();
            assertNotNull(afterUrlChange);
            assertNotSame("Changing reused profile baseUrl must invalidate cached embedding client",
                    afterKeyRotate, afterUrlChange);
        }
    }

    private static void assertEmbeddingUrl(String provider, String configuredBaseUrl, String expectedFullUrl) {
        RagModelsConfig cfg = new RagModelsConfig(
                new RagModelsConfig.EmbeddingConfig(provider, "test-embed-model", configuredBaseUrl, "", "k", null),
                RagModelsConfig.RerankerConfig.empty()
        );
        RagModelEndpointResolver.ResolvedEndpoint ep =
                cfg.resolveEffectiveEmbeddingEndpoint(Collections.<String, String>emptyMap(), null);
        assertNotNull(ep);
        assertEquals("Unexpected embedding URL for provider=" + provider + ", baseUrl=" + configuredBaseUrl,
                expectedFullUrl, ep.fullUrl());
        assertFalse("Must never contain /v1/v1/: " + ep.fullUrl(), ep.fullUrl().contains("/v1/v1/"));
        assertFalse("Must never contain /v4/v1/: " + ep.fullUrl(), ep.fullUrl().contains("/v4/v1/"));
    }

    private static void assertRerankUrl(String provider, String configuredBaseUrl, String expectedFullUrl) {
        RagModelsConfig cfg = new RagModelsConfig(
                RagModelsConfig.EmbeddingConfig.empty(),
                new RagModelsConfig.RerankerConfig(true, provider, "test-rerank-model", configuredBaseUrl, "", "k")
        );
        RagModelEndpointResolver.ResolvedEndpoint ep =
                cfg.resolveEffectiveRerankEndpoint(Collections.<String, String>emptyMap());
        assertNotNull(ep);
        assertEquals("Unexpected rerank URL for provider=" + provider + ", baseUrl=" + configuredBaseUrl,
                expectedFullUrl, ep.fullUrl());
        assertFalse("Must never contain /v1/v1/: " + ep.fullUrl(), ep.fullUrl().contains("/v1/v1/"));
    }

    private static final class MutableProfileManager extends CliProviderConfigManager {
        private volatile String baseUrl;
        private volatile String apiKey;

        MutableProfileManager(Path workspaceRoot, String baseUrl, String apiKey) {
            super(workspaceRoot);
            this.baseUrl = baseUrl;
            this.apiKey = apiKey;
        }

        void update(String nextBaseUrl, String nextApiKey) {
            this.baseUrl = nextBaseUrl;
            this.apiKey = nextApiKey;
        }

        @Override
        public CliProvidersConfig loadProvidersConfig() {
            CliProvidersConfig cfg = new CliProvidersConfig();
            Map<String, CliProviderProfile> map = new LinkedHashMap<String, CliProviderProfile>();
            map.put("main-chat", getProfile("main-chat"));
            cfg.setProfiles(map);
            return cfg;
        }

        @Override
        public CliProviderProfile getProfile(String name) {
            if (!"main-chat".equals(name)) {
                return null;
            }
            return CliProviderProfile.builder()
                    .provider("openai")
                    .model("gpt-4o")
                    .baseUrl(baseUrl)
                    .apiKey(apiKey)
                    .build();
        }
    }
}
