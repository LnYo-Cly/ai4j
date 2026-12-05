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
        assertEquals(9, checks.size());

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
        assertEquals(9, CliJson.getArray(jsonReport, "checks").size());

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
            assertEquals(9, CliJson.getArray(docObj, "checks").size());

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
