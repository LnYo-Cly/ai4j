package io.github.lnyocly.ai4j.cli.doctor;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.Ai4jCli;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.Ai4jHttpDaemonServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class Ai4jDoctorServiceTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path isolatedHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        isolatedHome = tempFolder.newFolder("home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testRunChecksReturnsAllStructuredChecksWithoutLeakingSecrets() throws Exception {
        Path ai4jHome = isolatedHome.resolve(".ai4j");
        Files.createDirectories(ai4jHome.resolve("memory"));
        Files.write(ai4jHome.resolve("memory").resolve("user-pref.md"),
                "---\nname: pref\n---\nAlways use Java 8\n".getBytes(StandardCharsets.UTF_8));

        Path workspace = tempFolder.newFolder("ws-doctor").toPath();
        Files.createDirectories(workspace.resolve(".git"));

        String secretApiKey = "sk-proj-UltraSecretApiKeyValue987654321";
        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("AI4J_PROVIDER", "openai");
        env.put("AI4J_MODEL", "gpt-4.1");
        env.put("OPENAI_API_KEY", secretApiKey);

        Ai4jDoctorService doctor = new Ai4jDoctorService(ai4jHome);
        Map<String, Object> report = doctor.runChecks(workspace, env, new Properties(), "127.0.0.1", 8080);

        assertNotNull(report.get("overallStatus"));
        List<Map<String, Object>> checks = (List<Map<String, Object>>) report.get("checks");
        assertNotNull(checks);
        assertEquals(14, checks.size());

        Set<String> ids = new HashSet<String>();
        for (Map<String, Object> c : checks) {
            ids.add(String.valueOf(c.get("id")));
            assertNotNull(c.get("status"));
            assertNotNull(c.get("summary"));
        }
        assertTrue(ids.contains("jvm"));
        assertTrue(ids.contains("workspace"));
        assertTrue(ids.contains("shell"));
        assertTrue(ids.contains("ripgrep"));
        assertTrue(ids.contains("provider"));
        assertTrue(ids.contains("memory"));
        assertTrue(ids.contains("mcp"));
        assertTrue(ids.contains("remote"));
        assertTrue(ids.contains("models_registry"));
        assertTrue(ids.contains("kb_storage"));
        assertTrue(ids.contains("kb_manifest"));
        assertTrue(ids.contains("kb_rag_models"));
        assertTrue(ids.contains("kb_ollama"));
        assertTrue(ids.contains("kb_mineru"));

        // Raw secret must NEVER appear anywhere in the check report JSON
        String reportJson = CliJson.toPrettyJson(report);
        assertFalse("Provider secret leaked into doctor report!", reportJson.contains(secretApiKey));

        // Human summary renders [OK]/[WARN]/[FAIL] lines
        String summary = Ai4jDoctorService.formatHumanReport(report);
        assertTrue(summary.contains("[OK  ]"));
        assertTrue(summary.contains("jvm"));
        assertTrue(summary.contains("workspace"));
    }

    @Test
    public void testExportRedactedBundleMasksAllInjectedSecretsInEveryZipEntry() throws Exception {
        Path ai4jHome = isolatedHome.resolve(".ai4j");
        Files.createDirectories(ai4jHome.resolve("logs"));
        Path workspace = tempFolder.newFolder("ws-export").toPath();

        String fakeSkKey = "sk-1234567890abcdefghijklmnopQWER";
        String fakeJwtBearer = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.secretSignatureWXYZ";
        String fakePlainBearer = "plainSecretBearerToken9988776655";
        String fakeGithubToken = "ghp_0123456789abcdefghijklMNOPQRST";
        String fakeDeviceToken = "ai4j_dev_SuperSecretMobileToken123456789";

        // Seed providers.json, settings.json, and logs/daemon.log with injected secrets
        String providersJson = "{\n"
                + "  \"defaultProfile\": \"prod\",\n"
                + "  \"profiles\": {\n"
                + "    \"prod\": {\n"
                + "      \"provider\": \"openai\",\n"
                + "      \"model\": \"gpt-4.1\",\n"
                + "      \"apiKey\": \"" + fakeSkKey + "\"\n"
                + "    }\n"
                + "  }\n"
                + "}";
        Files.write(ai4jHome.resolve("providers.json"), providersJson.getBytes(StandardCharsets.UTF_8));

        String settingsJson = "{\n"
                + "  \"revision\": 2,\n"
                + "  \"values\": {\n"
                + "    \"web\": {\n"
                + "      \"tavilyApiKey\": \"" + fakeGithubToken + "\",\n"
                + "      \"customHeader\": \"Bearer " + fakePlainBearer + "\"\n"
                + "    }\n"
                + "  }\n"
                + "}";
        Files.write(ai4jHome.resolve("settings.json"), settingsJson.getBytes(StandardCharsets.UTF_8));

        String logContent = "INFO daemon started\n"
                + "DEBUG Authorization: Bearer " + fakeJwtBearer + "\n"
                + "DEBUG Authorization: Bearer " + fakePlainBearer + "\n"
                + "WARN provider key=" + fakeSkKey + "\n"
                + "WARN github=" + fakeGithubToken + "\n"
                + "WARN mobile=" + fakeDeviceToken + "\n";
        Files.write(ai4jHome.resolve("logs").resolve("daemon.log"), logContent.getBytes(StandardCharsets.UTF_8));

        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("OPENAI_API_KEY", fakeSkKey);
        env.put("GITHUB_TOKEN", fakeGithubToken);
        env.put("CUSTOM_NOTE", "using Bearer " + fakePlainBearer + " and " + fakeSkKey);

        Path outputZip = tempFolder.getRoot().toPath().resolve("doctor-bundle.zip");
        Ai4jDoctorService doctor = new Ai4jDoctorService(ai4jHome);
        Map<String, Object> exported = doctor.exportRedactedBundle(outputZip, workspace, env, new Properties());

        assertTrue(Files.isRegularFile(outputZip));
        assertEquals(Boolean.TRUE, exported.get("redacted"));
        assertTrue(((Number) exported.get("sizeBytes")).longValue() > 0L);

        // Read every single entry in the ZIP archive and assert ZERO raw secrets survive
        Map<String, String> zipEntries = new HashMap<String, String>();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(outputZip), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = zis.read(buf)) >= 0) {
                    baos.write(buf, 0, n);
                }
                zipEntries.put(entry.getName(), new String(baos.toByteArray(), StandardCharsets.UTF_8));
                zis.closeEntry();
            }
        }

        assertTrue(zipEntries.containsKey("doctor-report.json"));
        assertTrue(zipEntries.containsKey("environment.json"));
        assertTrue(zipEntries.containsKey("settings-redacted.json"));
        assertTrue(zipEntries.containsKey("recent-log-tail.txt"));

        for (Map.Entry<String, String> e : zipEntries.entrySet()) {
            String name = e.getKey();
            String content = e.getValue();
            assertFalse("Raw sk- key leaked in " + name, content.contains(fakeSkKey));
            assertFalse("Raw sk- substring leaked in " + name, content.contains("1234567890abcdefghijklmnop"));
            assertFalse("Raw JWT Bearer leaked in " + name, content.contains(fakeJwtBearer));
            assertFalse("Raw plain Bearer leaked in " + name, content.contains(fakePlainBearer));
            assertFalse("Raw ghp_ token leaked in " + name, content.contains(fakeGithubToken));
            assertFalse("Raw device token leaked in " + name, content.contains(fakeDeviceToken));
        }

        // Confirm recent-log-tail.txt retained non-secret log lines and masked markers
        String logTail = zipEntries.get("recent-log-tail.txt");
        assertTrue(logTail.contains("INFO daemon started"));
        assertTrue(logTail.contains("****"));
    }

    @Test
    public void testCliDoctorSubcommandAndHttpDoctorEndpoints() throws Exception {
        Path ws = tempFolder.newFolder("ws-cli-doctor").toPath();
        Path exportPath = tempFolder.getRoot().toPath().resolve("cli-doctor.zip");

        // 1. CLI: ai4j doctor --json
        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        ByteArrayOutputStream jsonErr = new ByteArrayOutputStream();
        int codeJson = new Ai4jCli().run(
                new String[]{"doctor", "--workspace", ws.toString(), "--json"},
                new ByteArrayInputStream(new byte[0]),
                jsonOut,
                jsonErr
        );
        assertEquals(0, codeJson);
        ObjectNode jsonReport = CliJson.parseObject(new String(jsonOut.toByteArray(), StandardCharsets.UTF_8));
        assertNotNull(jsonReport);
        assertEquals(14, CliJson.getArray(jsonReport, "checks").size());

        // 2. CLI: ai4j doctor --export <path>
        ByteArrayOutputStream expOut = new ByteArrayOutputStream();
        ByteArrayOutputStream expErr = new ByteArrayOutputStream();
        int codeExp = new Ai4jCli().run(
                new String[]{"doctor", "--workspace", ws.toString(), "--export", exportPath.toString()},
                new ByteArrayInputStream(new byte[0]),
                expOut,
                expErr
        );
        assertEquals(0, codeExp);
        assertTrue(Files.isRegularFile(exportPath));
        assertTrue(new String(expOut.toByteArray(), StandardCharsets.UTF_8).contains(exportPath.toString()));

        // 3. HTTP: GET /doctor and POST /doctor/export
        String token = "doctor-http-token";
        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                "ollama",
                "chat",
                "qwen3.5:4b",
                null,
                "http://127.0.0.1:11434/",
                ApprovalMode.SAFE,
                true,
                false,
                true,
                null
        );
        try {
            daemon.start();

            HttpRes getDoc = http("GET", daemon.getUrl() + "/doctor", token, null);
            assertEquals(200, getDoc.status);
            ObjectNode docObj = CliJson.parseObject(getDoc.body);
            assertEquals(14, CliJson.getArray(docObj, "checks").size());
            assertTrue("GET /doctor must include Knowledge Base checks", getDoc.body.contains("\"kb_manifest\""));
            assertTrue("GET /doctor must include kb_storage", getDoc.body.contains("\"kb_storage\""));
            assertTrue("GET /doctor must include kb_rag_models", getDoc.body.contains("\"kb_rag_models\""));
            assertTrue("GET /doctor must include kb_ollama", getDoc.body.contains("\"kb_ollama\""));
            assertTrue("GET /doctor must include kb_mineru", getDoc.body.contains("\"kb_mineru\""));

            HttpRes postExport = http("POST", daemon.getUrl() + "/doctor/export", token, "{}");
            assertEquals(200, postExport.status);
            ObjectNode expObj = CliJson.parseObject(postExport.body);
            assertTrue(expObj.get("redacted").asBoolean(false));
            String savedPath = CliJson.getString(expObj, "path");
            assertNotNull(savedPath);
            assertTrue(Files.isRegularFile(Paths.get(savedPath)));
        } finally {
            daemon.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDoctorKnowledgeChecksPositiveControlsForMalformedManifestUnwritableStorageRagModelsOllamaAndMinerU() throws Exception {
        Path ai4jHome = isolatedHome.resolve(".ai4j");
        Files.createDirectories(ai4jHome);
        Path workspace = tempFolder.newFolder("ws-kb-doctor-bad").toPath();
        Files.createDirectories(workspace.resolve(".ai4j"));

        // 1. Positive control: malformed .ai4j/knowledge.json MUST trigger non-OK kb_manifest check
        Files.write(workspace.resolve(".ai4j").resolve("knowledge.json"),
                "{ broken-json !!!".getBytes(StandardCharsets.UTF_8));
        // 2. Positive control: unwritable workspace .ai4j/knowledge (regular file blocks dir) MUST trigger non-OK kb_storage
        Files.write(workspace.resolve(".ai4j").resolve("knowledge"),
                "blocking file".getBytes(StandardCharsets.UTF_8));
        // 3. Positive control: malformed ragModels URL & invalid MinerU endpoint MUST trigger WARN
        String badSettings = "{\n"
                + "  \"values\": {\n"
                + "    \"ragModels\": {\n"
                + "      \"embedding\": { \"provider\": \"openai\", \"model\": \"text-embedding-3-small\", \"baseUrl\": \"not-a-valid-url\" },\n"
                + "      \"reranker\": { \"enabled\": true, \"provider\": \"jina\", \"model\": \"jina-reranker-v2\", \"baseUrl\": \"https://api.jina.ai/\" }\n"
                + "    },\n"
                + "    \"docParser\": {\n"
                + "      \"mineruEnabled\": true,\n"
                + "      \"mineruEndpoint\": \"ftp://invalid-endpoint\",\n"
                + "      \"mineruApiKey\": \"sk-mineru-secret-must-not-leak-999\"\n"
                + "    }\n"
                + "  }\n"
                + "}";
        Files.write(ai4jHome.resolve("settings.json"), badSettings.getBytes(StandardCharsets.UTF_8));

        // 4. Local mock Ollama server to verify loopback probe parses embedding models cleanly
        try (java.net.ServerSocket mockOllama = new java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))) {
            final int ollamaPort = mockOllama.getLocalPort();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (java.net.Socket s = mockOllama.accept()) {
                        java.io.BufferedReader r = new java.io.BufferedReader(
                                new java.io.InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                        while (true) {
                            String line = r.readLine();
                            if (line == null || line.isEmpty()) break;
                        }
                        byte[] body = "{\"models\":[{\"name\":\"nomic-embed-text:latest\"},{\"name\":\"llama3:8b\"}]}"
                                .getBytes(StandardCharsets.UTF_8);
                        OutputStream out = s.getOutputStream();
                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                                + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                        out.write(body);
                        out.flush();
                    } catch (Exception ignored) {
                    }
                }
            }, "mock-doctor-ollama");
            t.setDaemon(true);
            t.start();

            Properties props = new Properties();
            props.setProperty("ai4j.doctor.ollama.url", "http://127.0.0.1:" + ollamaPort);
            props.setProperty("ai4j.doctor.ollama.timeoutMs", "400");

            Ai4jDoctorService doctor = new Ai4jDoctorService(ai4jHome);
            Map<String, Object> report = doctor.runChecks(workspace, Collections.<String, String>emptyMap(), props);
            Map<String, Map<String, Object>> byId = indexChecksById((List<Map<String, Object>>) report.get("checks"));

            assertNotNull("kb_storage check missing", byId.get("kb_storage"));
            assertFalse("Unwritable storage must NOT be OK",
                    Ai4jDoctorService.STATUS_OK.equals(byId.get("kb_storage").get("status")));
            assertEquals(Ai4jDoctorService.STATUS_FAIL, byId.get("kb_storage").get("status"));

            assertNotNull("kb_manifest check missing", byId.get("kb_manifest"));
            assertFalse("Malformed .ai4j/knowledge.json must NOT be OK",
                    Ai4jDoctorService.STATUS_OK.equals(byId.get("kb_manifest").get("status")));

            assertNotNull("kb_rag_models check missing", byId.get("kb_rag_models"));
            assertEquals(Ai4jDoctorService.STATUS_WARN, byId.get("kb_rag_models").get("status"));

            assertNotNull("kb_mineru check missing", byId.get("kb_mineru"));
            assertEquals(Ai4jDoctorService.STATUS_WARN, byId.get("kb_mineru").get("status"));

            assertNotNull("kb_ollama check missing", byId.get("kb_ollama"));
            assertEquals(Ai4jDoctorService.STATUS_OK, byId.get("kb_ollama").get("status"));
            Map<String, Object> ollamaDetails = (Map<String, Object>) byId.get("kb_ollama").get("details");
            assertEquals(Boolean.TRUE, ollamaDetails.get("reachable"));
            assertTrue(((List<?>) ollamaDetails.get("installedEmbeddingModels")).contains("nomic-embed-text:latest"));

            // Ensure raw MinerU secret never leaks into doctor report
            String reportJson = CliJson.toPrettyJson(report);
            assertFalse("MinerU secret leaked into doctor report", reportJson.contains("sk-mineru-secret-must-not-leak-999"));
        }

        // 5. Positive control: valid manifest + valid ragModels (OpenRouter URL normalization) + valid MinerU -> OK
        Files.deleteIfExists(workspace.resolve(".ai4j").resolve("knowledge"));
        Files.write(workspace.resolve(".ai4j").resolve("knowledge.json"),
                "{\"schemaVersion\":1,\"datasets\":[{\"id\":\"docs\",\"name\":\"Q: FAQ\",\"relativePath\":\"docs\"}]}"
                        .getBytes(StandardCharsets.UTF_8));
        String goodSettings = "{\n"
                + "  \"values\": {\n"
                + "    \"ragModels\": {\n"
                + "      \"embedding\": { \"provider\": \"openrouter\", \"model\": \"openai/text-embedding-3-small\", \"baseUrl\": \"https://openrouter.ai/api/v1/\", \"apiKeyRef\": \"${OPENROUTER_API_KEY}\" }\n"
                + "    },\n"
                + "    \"docParser\": {\n"
                + "      \"mineruEnabled\": true,\n"
                + "      \"mineruEndpoint\": \"http://127.0.0.1:8000/parse\",\n"
                + "      \"mineruApiKey\": \"sk-mineru-valid-secret-123\"\n"
                + "    }\n"
                + "  }\n"
                + "}";
        Files.write(ai4jHome.resolve("settings.json"), goodSettings.getBytes(StandardCharsets.UTF_8));
        Map<String, String> env = Collections.singletonMap("OPENROUTER_API_KEY", "sk-or-test-key-secret-value-777");
        Map<String, Object> okReport = new Ai4jDoctorService(ai4jHome).runChecks(workspace, env, new Properties());
        Map<String, Map<String, Object>> okById = indexChecksById((List<Map<String, Object>>) okReport.get("checks"));
        assertEquals(Ai4jDoctorService.STATUS_OK, okById.get("kb_storage").get("status"));
        assertEquals(Ai4jDoctorService.STATUS_OK, okById.get("kb_manifest").get("status"));
        assertEquals(Ai4jDoctorService.STATUS_OK, okById.get("kb_rag_models").get("status"));
        assertEquals(Ai4jDoctorService.STATUS_OK, okById.get("kb_mineru").get("status"));
        Map<String, Object> ragDetails = (Map<String, Object>) okById.get("kb_rag_models").get("details");
        Map<String, Object> embDetails = (Map<String, Object>) ragDetails.get("embedding");
        assertEquals("https://openrouter.ai/api/v1/embeddings", embDetails.get("normalizedUrl"));
        String okJson = CliJson.toPrettyJson(okReport);
        assertFalse(okJson.contains("sk-or-test-key-secret-value-777"));
        assertFalse(okJson.contains("sk-mineru-valid-secret-123"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testOllamaDoctorNormalizesV1AndApiSuffixes() throws Exception {
        assertEquals("http://127.0.0.1:11434", Ai4jDoctorKnowledgeChecks.normalizeOllamaRootUrl("http://127.0.0.1:11434/v1"));
        assertEquals("http://127.0.0.1:11434", Ai4jDoctorKnowledgeChecks.normalizeOllamaRootUrl("http://127.0.0.1:11434/v1/"));
        assertEquals("http://127.0.0.1:11434", Ai4jDoctorKnowledgeChecks.normalizeOllamaRootUrl("http://127.0.0.1:11434/v1/embeddings"));
        assertEquals("http://127.0.0.1:11434", Ai4jDoctorKnowledgeChecks.normalizeOllamaRootUrl("http://127.0.0.1:11434/api"));
        assertEquals("http://127.0.0.1:11434", Ai4jDoctorKnowledgeChecks.normalizeOllamaRootUrl("http://127.0.0.1:11434/api/embed"));
        assertEquals("http://127.0.0.1:11434", Ai4jDoctorKnowledgeChecks.normalizeOllamaRootUrl("http://127.0.0.1:11434/api/embeddings"));
        assertEquals("http://127.0.0.1:11434", Ai4jDoctorKnowledgeChecks.normalizeOllamaRootUrl("http://127.0.0.1:11434/api/tags"));

        Path workspace = tempFolder.newFolder("ws-doctor-ollama-v1").toPath();
        Path ai4jHome = tempFolder.newFolder("ai4j-home-ollama-v1").toPath();
        final java.util.concurrent.CopyOnWriteArrayList<String> observedPaths = new java.util.concurrent.CopyOnWriteArrayList<String>();

        try (java.net.ServerSocket mockOllama = new java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))) {
            final int ollamaPort = mockOllama.getLocalPort();
            Thread serverThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (java.net.Socket s = mockOllama.accept()) {
                        java.io.BufferedReader r = new java.io.BufferedReader(
                                new java.io.InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                        String requestLine = r.readLine();
                        String path = "";
                        if (requestLine != null) {
                            String[] parts = requestLine.split(" ");
                            if (parts.length >= 2) {
                                path = parts[1];
                            }
                        }
                        observedPaths.add(path);
                        while (true) {
                            String line = r.readLine();
                            if (line == null || line.isEmpty()) break;
                        }
                        OutputStream out = s.getOutputStream();
                        if ("/api/tags".equals(path)) {
                            byte[] body = "{\"models\":[{\"name\":\"nomic-embed-text:latest\"}]}"
                                    .getBytes(StandardCharsets.UTF_8);
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                                    + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                            out.write(body);
                        } else {
                            byte[] body = "{\"error\":\"not found\"}".getBytes(StandardCharsets.UTF_8);
                            out.write(("HTTP/1.1 404 Not Found\r\nContent-Type: application/json\r\nContent-Length: "
                                    + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                            out.write(body);
                        }
                        out.flush();
                    } catch (Exception ignored) {
                    }
                }
            }, "mock-doctor-ollama-v1");
            serverThread.setDaemon(true);
            serverThread.start();

            String settings = "{\n"
                    + "  \"values\": {\n"
                    + "    \"ragModels\": {\n"
                    + "      \"embedding\": { \"provider\": \"ollama\", \"model\": \"nomic-embed-text\", \"baseUrl\": \"http://127.0.0.1:" + ollamaPort + "/v1\" }\n"
                    + "    }\n"
                    + "  }\n"
                    + "}";
            Files.write(ai4jHome.resolve("settings.json"), settings.getBytes(StandardCharsets.UTF_8));

            Properties props = new Properties();
            props.setProperty("ai4j.doctor.ollama.timeoutMs", "1000");

            Map<String, Object> report = new Ai4jDoctorService(ai4jHome)
                    .runChecks(workspace, Collections.<String, String>emptyMap(), props);
            Map<String, Map<String, Object>> byId = indexChecksById((List<Map<String, Object>>) report.get("checks"));
            Map<String, Object> ollamaCheck = byId.get("kb_ollama");
            assertNotNull("kb_ollama check missing", ollamaCheck);
            assertEquals("kb_ollama must return OK when baseUrl has /v1 suffix",
                    Ai4jDoctorService.STATUS_OK, ollamaCheck.get("status"));
            Map<String, Object> details = (Map<String, Object>) ollamaCheck.get("details");
            assertEquals(Boolean.TRUE, details.get("reachable"));
            assertEquals("http://127.0.0.1:" + ollamaPort, details.get("baseUrl"));
            assertEquals(Collections.singletonList("/api/tags"), observedPaths);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDoctorMinerUDualCloudPathsAndSelfHostedModes() throws Exception {
        Path workspace = tempFolder.newFolder("ws-doctor-mineru-dual").toPath();
        Path ai4jHome = tempFolder.newFolder("ai4j-home-mineru-dual").toPath();

        // 1. Enabled + blank endpoint + no key -> cloud-lite OK
        String cloudDefaultSettings = "{\n"
                + "  \"values\": {\n"
                + "    \"docParser\": {\n"
                + "      \"mineruEnabled\": true,\n"
                + "      \"mineruMode\": \"auto\",\n"
                + "      \"mineruEndpoint\": \"\",\n"
                + "      \"mineruApiKey\": \"\"\n"
                + "    }\n"
                + "  }\n"
                + "}";
        Files.write(ai4jHome.resolve("settings.json"), cloudDefaultSettings.getBytes(StandardCharsets.UTF_8));

        Map<String, Object> liteReport = new Ai4jDoctorService(ai4jHome)
                .runChecks(workspace, Collections.<String, String>emptyMap(), new Properties());
        Map<String, Object> liteCheck = indexChecksById((List<Map<String, Object>>) liteReport.get("checks")).get("kb_mineru");
        assertEquals(Ai4jDoctorService.STATUS_OK, liteCheck.get("status"));
        Map<String, Object> liteDetails = (Map<String, Object>) liteCheck.get("details");
        assertEquals("cloud-lite", liteDetails.get("effectiveMode"));
        assertEquals("https://mineru.net/api/v1/agent", liteDetails.get("endpoint"));
        assertEquals(Boolean.FALSE, liteDetails.get("apiKeyConfigured"));
        assertEquals("none", liteDetails.get("apiKeySource"));

        // 2. Same settings + MINERU_API_KEY env var -> cloud-v4 OK without leaking secret
        String envSecret = "sk-mineru-env-secret-must-never-leak-888";
        Map<String, Object> v4Report = new Ai4jDoctorService(ai4jHome)
                .runChecks(workspace, Collections.singletonMap("MINERU_API_KEY", envSecret), new Properties());
        Map<String, Object> v4Check = indexChecksById((List<Map<String, Object>>) v4Report.get("checks")).get("kb_mineru");
        assertEquals(Ai4jDoctorService.STATUS_OK, v4Check.get("status"));
        Map<String, Object> v4Details = (Map<String, Object>) v4Check.get("details");
        assertEquals("cloud-v4", v4Details.get("effectiveMode"));
        assertEquals("https://mineru.net/api/v4", v4Details.get("endpoint"));
        assertEquals(Boolean.TRUE, v4Details.get("apiKeyConfigured"));
        assertEquals("env:MINERU_API_KEY", v4Details.get("apiKeySource"));
        assertFalse("Raw MINERU_API_KEY leaked into doctor report!", CliJson.toPrettyJson(v4Report).contains(envSecret));

        // 3. Explicit self-hosted mode with blank endpoint -> WARN
        String selfHostedMissing = "{\n"
                + "  \"values\": {\n"
                + "    \"docParser\": {\n"
                + "      \"mineruEnabled\": true,\n"
                + "      \"mineruMode\": \"self-hosted\",\n"
                + "      \"mineruEndpoint\": \"\"\n"
                + "    }\n"
                + "  }\n"
                + "}";
        Files.write(ai4jHome.resolve("settings.json"), selfHostedMissing.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> warnReport = new Ai4jDoctorService(ai4jHome)
                .runChecks(workspace, Collections.<String, String>emptyMap(), new Properties());
        Map<String, Object> warnCheck = indexChecksById((List<Map<String, Object>>) warnReport.get("checks")).get("kb_mineru");
        assertEquals(Ai4jDoctorService.STATUS_WARN, warnCheck.get("status"));

        // 4. Explicit self-hosted mode with base URL -> normalized /file_parse OK
        String selfHostedValid = "{\n"
                + "  \"values\": {\n"
                + "    \"docParser\": {\n"
                + "      \"mineruEnabled\": true,\n"
                + "      \"mineruMode\": \"self-hosted\",\n"
                + "      \"mineruEndpoint\": \"http://127.0.0.1:8000\"\n"
                + "    }\n"
                + "  }\n"
                + "}";
        Files.write(ai4jHome.resolve("settings.json"), selfHostedValid.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> selfOkReport = new Ai4jDoctorService(ai4jHome)
                .runChecks(workspace, Collections.<String, String>emptyMap(), new Properties());
        Map<String, Object> selfOkCheck = indexChecksById((List<Map<String, Object>>) selfOkReport.get("checks")).get("kb_mineru");
        assertEquals(Ai4jDoctorService.STATUS_OK, selfOkCheck.get("status"));
        Map<String, Object> selfDetails = (Map<String, Object>) selfOkCheck.get("details");
        assertEquals("self-hosted", selfDetails.get("effectiveMode"));
        assertEquals("http://127.0.0.1:8000/file_parse", selfDetails.get("endpoint"));
    }

    private static Map<String, Map<String, Object>> indexChecksById(List<Map<String, Object>> checks) {
        Map<String, Map<String, Object>> map = new LinkedHashMap<String, Map<String, Object>>();
        if (checks != null) {
            for (Map<String, Object> c : checks) {
                map.put(String.valueOf(c.get("id")), c);
            }
        }
        return map;
    }

    private static HttpRes http(String method, String urlStr, String token, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(5000);
        if (token != null) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        if (stream != null) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = stream.read(buf)) >= 0) {
                baos.write(buf, 0, n);
            }
        }
        conn.disconnect();
        return new HttpRes(status, new String(baos.toByteArray(), StandardCharsets.UTF_8));
    }

    private static final class HttpRes {
        final int status;
        final String body;

        HttpRes(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}
