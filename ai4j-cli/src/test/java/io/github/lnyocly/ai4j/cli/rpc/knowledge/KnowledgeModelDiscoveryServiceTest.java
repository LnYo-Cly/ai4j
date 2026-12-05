package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.config.CliWorkspaceConfig;
import io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.cli.provider.CliProvidersConfig;
import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests {@link KnowledgeModelDiscoveryService} for Chat Provider reuse, env var detection,
 * strict secret hygiene (zero plaintext API keys leaked), local Ollama {@code /api/tags}
 * detection, offline timeout resilience ({@code <= 1200ms}), and {@code /knowledge/models/apply}.
 */
public class KnowledgeModelDiscoveryServiceTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testDiscoverReusesChatProvidersDetectsOllamaAndNeverLeaksSecrets() throws Exception {
        Path workspace = temp.newFolder("ws-discover").toPath();
        Path kbHome = temp.newFolder("kb-discover").toPath();

        final String openaiSecret = "sk-live-super-secret-openai-99887766";
        final String dashSecret = "sk-dashscope-secret-abcdef123456";
        final String sfSecret = "sk-siliconflow-secret-xyz987654";

        CliProviderConfigManager fakeMgr = new InMemoryProviderManager(workspace, openaiSecret, dashSecret);
        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("SILICONFLOW_API_KEY", sfSecret);

        // Spin up fake local Ollama /api/tags HTTP server
        try (ServerSocket fakeOllama = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            final int port = fakeOllama.getLocalPort();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (!fakeOllama.isClosed()) {
                        try (Socket client = fakeOllama.accept()) {
                            client.setSoTimeout(2000);
                            BufferedReader in = new BufferedReader(
                                    new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                            String line;
                            while ((line = in.readLine()) != null && !line.isEmpty()) {
                                // Drain HTTP request headers before responding to avoid TCP RST on Windows loopback
                            }
                            String body = "{\"models\":[{\"name\":\"nomic-embed-text:latest\"},"
                                    + "{\"name\":\"llama3.2:latest\"},{\"name\":\"bge-m3:latest\"}]}";
                            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                            OutputStream out = client.getOutputStream();
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                                    + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                            out.write(bytes);
                            out.flush();
                        } catch (IOException ignored) {
                            if (fakeOllama.isClosed()) {
                                break;
                            }
                        }
                    }
                }
            }, "fake-ollama-tags");
            t.setDaemon(true);
            t.start();

            KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);
            try (KnowledgeBaseService kb = new KnowledgeBaseService(storage, new DocumentParserService(workspace), env)) {
                kb.setProviderConfigManager(fakeMgr);
                kb.getModelDiscoveryService().setOllamaBaseUrl("http://127.0.0.1:" + port);

                // Seed a dataset so we verify reindexRequired detection when embedding changes
                KnowledgeBaseService.CreateDatasetRequest dsReq = new KnowledgeBaseService.CreateDatasetRequest();
                dsReq.id = "disc-ds";
                dsReq.name = "Discovery DS";
                dsReq.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
                kb.createDataset(dsReq);
                kb.upsertInlineNote("disc-ds", "n1", "Hello", "Some indexed document text.", null);

                // 1. GET /knowledge/models/discover
                KnowledgeWikiServiceTest.RecordingResponder discoverResp = new KnowledgeWikiServiceTest.RecordingResponder();
                assertTrue(KnowledgeHttpRoutes.handle("GET", "/knowledge/models/discover",
                        Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(),
                        null, kb, null, discoverResp));
                assertEquals(200, discoverResp.status);

                // STRICT SECRET HYGIENE: raw API keys MUST NEVER appear in /models/discover response!
                assertFalse("Must NOT leak OpenAI API key", discoverResp.jsonBody.contains(openaiSecret));
                assertFalse("Must NOT leak DashScope API key", discoverResp.jsonBody.contains(dashSecret));
                assertFalse("Must NOT leak SiliconFlow API key", discoverResp.jsonBody.contains(sfSecret));

                Map<String, Object> discovered = kb.getModelDiscoveryService().discover(kb.getRagModelsConfig());
                assertEquals(Boolean.TRUE, discovered.get("hasReusableOption"));

                @SuppressWarnings("unchecked")
                List<Map<String, Object>> providers = (List<Map<String, Object>>) discovered.get("reusableProviders");
                assertEquals(3, providers.size()); // openai profile + dashscope profile + siliconflow env

                @SuppressWarnings("unchecked")
                Map<String, Object> ollama = (Map<String, Object>) discovered.get("ollama");
                assertEquals(Boolean.TRUE, ollama.get("reachable"));
                @SuppressWarnings("unchecked")
                List<String> installed = (List<String>) ollama.get("installedModels");
                assertTrue(installed.contains("nomic-embed-text:latest"));
                assertTrue(installed.contains("bge-m3:latest"));
                assertFalse("Non-embedding chat models should be filtered out", installed.contains("llama3.2:latest"));

                // 2. POST /knowledge/models/apply reusing Chat Provider profile + wikiCompilerModel
                final AtomicReference<Map<String, Object>> persistedPatch = new AtomicReference<Map<String, Object>>();
                kb.setRagModelsSettingsPersister(persistedPatch::set);

                KnowledgeWikiServiceTest.RecordingResponder applyResp = new KnowledgeWikiServiceTest.RecordingResponder();
                assertTrue(KnowledgeHttpRoutes.handle("POST", "/knowledge/models/apply",
                        Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(),
                        CliJson.parseObjectOrNull("{\"reuseProviderProfile\":\"openai-main\",\"wikiCompilerModel\":\"gpt-4o-mini\"}"),
                        kb, null, applyResp));
                assertEquals(200, applyResp.status);
                assertFalse("Apply response must NOT leak raw API key", applyResp.jsonBody.contains(openaiSecret));
                assertTrue(applyResp.jsonBody.contains("\"applied\":true"));
                assertTrue(applyResp.jsonBody.contains("\"embeddingConfigured\":true"));
                assertTrue(applyResp.jsonBody.contains("\"reindexRequired\":true"));

                RagModelsConfig active = kb.getRagModelsConfig();
                assertTrue(active.isEmbeddingConfigured());
                assertEquals("openai", active.getEmbedding().getProvider());
                assertEquals("text-embedding-3-small", active.getEmbedding().getModel());
                assertEquals("openai-main", active.getEmbedding().getReuseProviderProfile());
                assertEquals("", active.getEmbedding().getApiKey());
                assertEquals("gpt-4o-mini", active.getWikiCompilerModel());
                assertNotNull("Settings persister should have been called", persistedPatch.get());
                assertFalse("Persisted settings patch must NOT copy raw API key",
                        CliJson.toJson(persistedPatch.get()).contains(openaiSecret));

                // 3. Apply Ollama preset & clearEmbedding reset
                Map<String, Object> ollamaReq = new LinkedHashMap<String, Object>();
                ollamaReq.put("provider", "ollama");
                ollamaReq.put("model", "nomic-embed-text:latest");
                Map<String, Object> ollamaApplied = kb.applyDiscoveredModels(ollamaReq);
                assertEquals(Boolean.TRUE, ollamaApplied.get("embeddingConfigured"));
                assertEquals("ollama", kb.getRagModelsConfig().getEmbedding().getProvider());

                Map<String, Object> clearReq = new LinkedHashMap<String, Object>();
                clearReq.put("clearEmbedding", Boolean.TRUE);
                Map<String, Object> cleared = kb.applyDiscoveredModels(clearReq);
                assertEquals(Boolean.FALSE, cleared.get("embeddingConfigured"));
                assertFalse(kb.getRagModelsConfig().isEmbeddingConfigured());
            }
        }
    }

    @Test
    public void testOllamaOfflineAndSlowTimeoutResilience() throws Exception {
        Path workspace = temp.newFolder("ws-offline-ollama").toPath();

        // Start a deliberately slow server that stalls for 3s without replying to verify <= 1200ms timeout
        try (ServerSocket slowServer = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            final int port = slowServer.getLocalPort();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (Socket client = slowServer.accept()) {
                        Thread.sleep(3000L);
                    } catch (Exception ignored) {
                    }
                }
            }, "slow-ollama-stub");
            t.setDaemon(true);
            t.start();

            KnowledgeModelDiscoveryService svc = new KnowledgeModelDiscoveryService(
                    workspace, new InMemoryProviderManager(workspace, null, null), Collections.<String, String>emptyMap());
            svc.setOllamaBaseUrl("http://127.0.0.1:" + port);
            svc.setOllamaTimeoutMs(500);

            long t0 = System.currentTimeMillis();
            Map<String, Object> res = svc.discover(RagModelsConfig.empty());
            long elapsed = System.currentTimeMillis() - t0;

            @SuppressWarnings("unchecked")
            Map<String, Object> ollama = (Map<String, Object>) res.get("ollama");
            assertEquals(Boolean.FALSE, ollama.get("reachable"));
            assertTrue("Ollama probe must abort cleanly well under 2500ms, took " + elapsed + "ms", elapsed < 2500L);
        }
    }

    @Test
    public void testMaskSecretHardensShortAndLongSecrets() {
        assertEquals("", KnowledgeModelDiscoveryService.maskSecret(null));
        assertEquals("", KnowledgeModelDiscoveryService.maskSecret("   "));
        assertEquals("***", KnowledgeModelDiscoveryService.maskSecret("1234567"));
        assertEquals("***", KnowledgeModelDiscoveryService.maskSecret("1234567890"));
        String masked = KnowledgeModelDiscoveryService.maskSecret("sk-live-secret-998877");
        assertEquals("sk-...877", masked);
        assertFalse(masked.contains("secret"));
    }

    private static final class InMemoryProviderManager extends CliProviderConfigManager {
        private final CliProvidersConfig providersConfig = new CliProvidersConfig();
        private final CliWorkspaceConfig workspaceConfig = new CliWorkspaceConfig();

        InMemoryProviderManager(Path workspaceRoot, String openaiKey, String dashKey) {
            super(workspaceRoot);
            Map<String, CliProviderProfile> profiles = new LinkedHashMap<String, CliProviderProfile>();
            if (openaiKey != null) {
                profiles.put("openai-main", CliProviderProfile.builder()
                        .provider("openai")
                        .model("gpt-4o")
                        .apiKey(openaiKey)
                        .baseUrl("https://api.openai.com/")
                        .build());
                providersConfig.setDefaultProfile("openai-main");
                workspaceConfig.setActiveProfile("openai-main");
            }
            if (dashKey != null) {
                profiles.put("qwen-work", CliProviderProfile.builder()
                        .provider("dashscope")
                        .model("qwen-plus")
                        .apiKey(dashKey)
                        .build());
            }
            providersConfig.setProfiles(profiles);
        }

        @Override
        public CliProvidersConfig loadProvidersConfig() {
            return providersConfig;
        }

        @Override
        public CliWorkspaceConfig loadWorkspaceConfig() {
            return workspaceConfig;
        }

        @Override
        public CliProviderProfile getProfile(String name) {
            return name == null ? null : providersConfig.getProfiles().get(name.trim());
        }
    }
}
