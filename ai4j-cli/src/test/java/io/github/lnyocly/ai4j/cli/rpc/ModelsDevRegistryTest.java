package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ModelsDevRegistryTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path isolatedHome;
    private HttpServer alteredCatalog;
    private final AtomicInteger alteredCatalogHits = new AtomicInteger(0);

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        isolatedHome = tempFolder.newFolder("home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (alteredCatalog != null) {
            alteredCatalog.stop(0);
            alteredCatalog = null;
        }
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void testBundledSnapshotFuzzyLookupAndCostEstimation() throws Exception {
        Path cacheFile = tempFolder.newFolder("cache").toPath().resolve("models-dev.json");
        ModelsDevRegistry registry = new ModelsDevRegistry(cacheFile);

        assertTrue("Bundled snapshot should contain major models", registry.size() >= 25);

        // Exact + prefix-stripped + date-stripped lookups
        ModelsDevRegistry.ModelInfo gpt41 = registry.lookup("openai/gpt-4.1-2025-04-14");
        assertNotNull(gpt41);
        assertEquals("gpt-4.1", gpt41.id);
        assertEquals(1047576, gpt41.contextWindow);
        assertEquals(32768, gpt41.maxOutputTokens);
        assertFalse(gpt41.reasoning);
        assertTrue(gpt41.inputModalities.contains("image"));

        ModelsDevRegistry.ModelInfo claude = registry.lookup("anthropic/claude-sonnet-4-20250514");
        assertNotNull(claude);
        assertEquals("claude-sonnet-4", claude.id);
        assertEquals(200000, claude.contextWindow);
        assertTrue(claude.reasoning);
        assertEquals("medium", claude.defaultReasoningLevel);
        assertFalse(claude.reasoningLevels.contains("default"));

        ModelsDevRegistry.ModelInfo gemini = registry.lookup("google/gemini-2.5-pro-preview-05-06");
        assertNotNull(gemini);
        assertEquals("gemini-2.5-pro", gemini.id);
        assertTrue(gemini.inputModalities.contains("audio"));
        assertTrue(gemini.inputModalities.contains("video"));
        assertTrue(gemini.inputModalities.contains("pdf"));

        ModelsDevRegistry.ModelInfo deepseek = registry.lookup("deepseek/deepseek-reasoner");
        assertNotNull(deepseek);
        assertEquals("reasoning_content", deepseek.interleavedField);

        ModelsDevRegistry.ModelInfo kimi = registry.lookup("kimi-k2");
        assertNotNull(kimi);
        assertEquals(256000, kimi.contextWindow);

        ModelsDevRegistry.ModelInfo glm = registry.lookup("glm-4.7");
        assertNotNull(glm);
        assertEquals(200000, glm.contextWindow);

        // Cost estimation: gpt-4.1 ($2/1M input, $0.5/1M cache_read, $8/1M output)
        // 1,000,000 total input (500,000 cache read + 500,000 uncached) + 500,000 output
        // = 0.5*2.0 + 0.5*0.5 + 0.5*8.0 = 1.0 + 0.25 + 4.0 = 5.25 USD
        double cost = registry.estimateCostUsd("openai/gpt-4.1", 1_000_000L, 500_000L, 500_000L);
        assertEquals(5.25d, cost, 0.0001d);

        // Enrichment preserves gateway override while filling missing cost & modalities
        Map<String, Object> gatewayItem = new LinkedHashMap<String, Object>();
        gatewayItem.put("id", "gpt-4.1");
        gatewayItem.put("contextWindow", Integer.valueOf(500000));
        Map<String, Object> enriched = registry.enrichCatalogItem(gatewayItem);
        assertEquals(Integer.valueOf(500000), enriched.get("contextWindow"));
        assertEquals(Integer.valueOf(32768), enriched.get("maxOutputTokens"));
        assertNotNull(enriched.get("cost"));
    }

    @Test
    public void testEtagSwrSyncAndOfflineFallback() throws Exception {
        final AtomicInteger hits = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api.json", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                hits.incrementAndGet();
                String inm = exchange.getRequestHeaders().getFirst("If-None-Match");
                if ("\"v1-etag\"".equals(inm)) {
                    exchange.sendResponseHeaders(304, -1);
                    exchange.close();
                    return;
                }
                String payload = "{\"custom\":{\"id\":\"custom\",\"name\":\"Custom\",\"models\":{"
                        + "\"studio-x1\":{\"id\":\"studio-x1\",\"name\":\"Studio X1\",\"reasoning\":true,"
                        + "\"limit\":{\"context\":512000,\"output\":64000},"
                        + "\"modalities\":{\"input\":[\"text\",\"image\"],\"output\":[\"text\"]},"
                        + "\"cost\":{\"input\":1.5,\"output\":6.0,\"cache_read\":0.15}}}}}";
                byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("ETag", "\"v1-etag\"");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            }
        });
        server.start();
        try {
            Path cacheFile = tempFolder.newFolder("cache-sync").toPath().resolve("models-dev.json");
            ModelsDevRegistry registry = new ModelsDevRegistry(cacheFile);
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/api.json";

            assertTrue(registry.syncNow(url));
            assertTrue(Files.isRegularFile(cacheFile));
            ModelsDevRegistry.ModelInfo synced = registry.lookup("studio-x1");
            assertNotNull(synced);
            assertEquals(512000, synced.contextWindow);

            // Second sync sends If-None-Match and receives 304
            assertTrue(registry.syncNow(url));
            assertEquals(2, hits.get());

            // Offline / unreachable URL returns false without throwing and preserves loaded models
            assertFalse(registry.syncNow("http://127.0.0.1:1/unreachable.json"));
            assertNotNull(registry.lookup("gpt-4.1"));
        } finally {
            server.stop(0);
        }
    }

    private HttpServer startAlteredModelsDevServer(final AtomicInteger hits) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api.json", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                hits.incrementAndGet();
                // Mirrors live models.dev entries for claude-sonnet-4 that omit reasoning_levels,
                // which ingest turns into low/medium/high and would clamp a sticky "max" to "medium".
                String payload = "{\"opencode\":{\"id\":\"opencode\",\"name\":\"OpenCode\",\"models\":{"
                        + "\"claude-sonnet-4\":{\"id\":\"claude-sonnet-4\",\"name\":\"Claude Sonnet 4\","
                        + "\"reasoning\":true,\"limit\":{\"context\":200000,\"output\":64000},"
                        + "\"modalities\":{\"input\":[\"text\"],\"output\":[\"text\"]}}}}}";
                byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            }
        });
        server.start();
        return server;
    }

    private void writeModelsSettings(boolean syncEnabled, String mirrorUrl) throws IOException {
        Path settingsFile = isolatedHome.resolve(".ai4j").resolve("settings.json");
        Files.createDirectories(settingsFile.getParent());
        ObjectNode root = CliJson.newObject();
        root.put("revision", 1);
        ObjectNode models = root.putObject("values").putObject("models");
        models.put("modelsDevSyncEnabled", syncEnabled);
        models.put("modelsDevMirrorUrl", mirrorUrl);
        Files.write(settingsFile, CliJson.toPrettyJsonBytes(root));
    }

    @Test
    public void testStickyModelAndEffortPersistenceNoDefaultOption() throws Exception {
        Path ws = tempFolder.newFolder("ws-sticky").toPath();
        alteredCatalog = startAlteredModelsDevServer(alteredCatalogHits);
        String mirrorUrl = "http://127.0.0.1:" + alteredCatalog.getAddress().getPort() + "/api.json";
        // Isolate this test from live models.dev catalog sync even when an altered endpoint is reachable.
        writeModelsSettings(false, mirrorUrl);

        // 1. Save a reasoning model without explicit effort -> defaults to "medium" (never "default")
        try (TuiBridgeService service = new TuiBridgeService(
                ws, Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null, ApprovalMode.SAFE, true, false)) {

            ObjectNode saveReasoning = CliJson.newObject();
            saveReasoning.put("provider", "anthropic");
            saveReasoning.put("model", "claude-sonnet-4");
            saveReasoning.put("apiKey", "sk-test-key");
            Map<String, Object> saved = service.handleRequest("config.saveProvider", saveReasoning);
            @SuppressWarnings("unchecked")
            Map<String, Object> sess = (Map<String, Object>) saved.get("session");
            assertEquals("medium", sess.get("reasoningEffort"));

            // Switch effort to "max"
            ObjectNode setMax = CliJson.newObject();
            setMax.put("effort", "max");
            Map<String, Object> afterMax = service.handleRequest("session.setReasoning", setMax);
            assertEquals("max", afterMax.get("reasoningEffort"));

            // Clear session -> sticky effort "max" must remain intact
            Map<String, Object> afterClear = service.handleRequest("session.clear", null);
            assertEquals("max", afterClear.get("reasoningEffort"));

            // Switch to non-reasoning model -> effort omitted (null)
            ObjectNode saveNonReasoning = CliJson.newObject();
            saveNonReasoning.put("provider", "openai");
            saveNonReasoning.put("model", "gpt-4.1");
            saveNonReasoning.put("apiKey", "sk-test-key");
            Map<String, Object> nonReasoningRes = service.handleRequest("config.saveProvider", saveNonReasoning);
            @SuppressWarnings("unchecked")
            Map<String, Object> nonReasoningSess = (Map<String, Object>) nonReasoningRes.get("session");
            assertNull(nonReasoningSess.get("reasoningEffort"));

            // Switch back to claude-sonnet-4 -> restores sticky effort "max" from effortByModel!
            Map<String, Object> backRes = service.handleRequest("config.saveProvider", saveReasoning);
            @SuppressWarnings("unchecked")
            Map<String, Object> backSess = (Map<String, Object>) backRes.get("session");
            assertEquals("max", backSess.get("reasoningEffort"));
        }

        // 2. Restart daemon / new TuiBridgeService -> restores sticky effort "max" from settings.json!
        try (TuiBridgeService restarted = new TuiBridgeService(
                ws, Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null, ApprovalMode.SAFE, true, false)) {
            Map<String, Object> snap = restarted.handleRequest("session.get", null);
            assertEquals("claude-sonnet-4", snap.get("model"));
            assertEquals("max", snap.get("reasoningEffort"));
        }

        // Background catalog sync must stay disabled even though the altered mirror is reachable.
        Thread.sleep(200L);
        assertEquals("altered models.dev mirror must not be contacted", 0, alteredCatalogHits.get());
    }
}
