package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.plugin.PluginManagerService;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PluginRegistryIndexTest {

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
    public void testLocalFileRegistryAddParseInstalledMarkRefreshAndRemove() throws Exception {
        Path ai4jHome = tempFolder.newFolder("ai4j-plugins-home").toPath();
        Path registryFile = tempFolder.newFile("registry.json").toPath();

        String initialJson = "{\n"
                + "  \"name\": \"Enterprise Internal Registry\",\n"
                + "  \"plugins\": [\n"
                + "    {\n"
                + "      \"id\": \"java-architect-skill\",\n"
                + "      \"name\": \"Java Architect Skill\",\n"
                + "      \"version\": \"1.2.0\",\n"
                + "      \"description\": \"Architecture review skill\",\n"
                + "      \"author\": \"acme-team\",\n"
                + "      \"tags\": [\"java\", \"review\"],\n"
                + "      \"sourceType\": \"github\",\n"
                + "      \"installSource\": \"acme/java-architect-skill\"\n"
                + "    },\n"
                + "    {\n"
                + "      \"id\": \"k8s-ops-helper\",\n"
                + "      \"name\": \"K8s Ops Helper\",\n"
                + "      \"version\": \"0.9.0\",\n"
                + "      \"description\": \"Cluster diagnostics helper\",\n"
                + "      \"author\": \"sre-team\",\n"
                + "      \"tags\": [\"kubernetes\", \"ops\"],\n"
                + "      \"url\": \"https://github.com/acme/k8s-ops-helper\"\n"
                + "    }\n"
                + "  ]\n"
                + "}";
        Files.write(registryFile, initialJson.getBytes(StandardCharsets.UTF_8));
        String fileUrl = registryFile.toUri().toString();

        try (PluginManagerService manager = new PluginManagerService(ai4jHome)) {
            // Install java-architect-skill locally so installed=true can be verified
            manager.installFromMarketplace("java-architect-skill");

            // 1. Add local file:// registry source
            Map<String, Object> added = manager.handleRegistryAction("add", fileUrl, null, null);
            List<Map<String, Object>> sources = (List<Map<String, Object>>) added.get("sources");
            List<Map<String, Object>> catalog = (List<Map<String, Object>>) added.get("catalog");

            assertEquals(1, sources.size());
            Map<String, Object> src = sources.get(0);
            String sourceId = String.valueOf(src.get("id"));
            assertEquals("Enterprise Internal Registry", src.get("name"));
            assertEquals(fileUrl, src.get("url"));
            assertEquals(Boolean.TRUE, src.get("enabled"));
            assertNull(src.get("error"));
            assertEquals(Integer.valueOf(2), src.get("pluginCount"));
            assertTrue(((Number) src.get("lastFetchedAt")).longValue() > 0L);

            assertEquals(2, catalog.size());
            Map<String, Object> first = catalog.get(0);
            assertEquals("java-architect-skill", first.get("id"));
            assertEquals("1.2.0", first.get("version"));
            assertEquals("acme/java-architect-skill", first.get("installSource"));
            assertEquals("Enterprise Internal Registry", first.get("registryName"));
            assertEquals(Boolean.TRUE, first.get("installed"));

            Map<String, Object> second = catalog.get(1);
            assertEquals("k8s-ops-helper", second.get("id"));
            assertEquals("https://github.com/acme/k8s-ops-helper", second.get("installSource"));
            assertEquals("github", second.get("sourceType"));
            assertEquals(Boolean.FALSE, second.get("installed"));

            // 2. Update registry.json on disk (top-level array format) and refresh
            String updatedArrayJson = "[\n"
                    + "  {\n"
                    + "    \"id\": \"sql-tuning-skill\",\n"
                    + "    \"name\": \"SQL Tuning Skill\",\n"
                    + "    \"version\": \"2.0.0\",\n"
                    + "    \"description\": \"Explain plan optimizer\",\n"
                    + "    \"source\": \"acme/sql-tuning-skill\"\n"
                    + "  }\n"
                    + "]";
            Files.write(registryFile, updatedArrayJson.getBytes(StandardCharsets.UTF_8));

            Map<String, Object> refreshed = manager.handleRegistryAction("refresh", null, null, sourceId);
            List<Map<String, Object>> refreshedCatalog = (List<Map<String, Object>>) refreshed.get("catalog");
            assertEquals(1, refreshedCatalog.size());
            assertEquals("sql-tuning-skill", refreshedCatalog.get(0).get("id"));
            assertEquals("2.0.0", refreshedCatalog.get(0).get("version"));
            assertEquals("acme/sql-tuning-skill", refreshedCatalog.get(0).get("installSource"));

            // 3. Persistence across restart
            try (PluginManagerService reloaded = new PluginManagerService(ai4jHome)) {
                Map<String, Object> listed = reloaded.listPluginRegistries();
                List<Map<String, Object>> reloadedSources = (List<Map<String, Object>>) listed.get("sources");
                List<Map<String, Object>> reloadedCatalog = (List<Map<String, Object>>) listed.get("catalog");
                assertEquals(1, reloadedSources.size());
                assertEquals(1, reloadedCatalog.size());
                assertEquals("sql-tuning-skill", reloadedCatalog.get(0).get("id"));

                // 4. Remove registry source
                Map<String, Object> removed = reloaded.handleRegistryAction("remove", null, null, sourceId);
                assertEquals(0, ((List<?>) removed.get("sources")).size());
                assertEquals(0, ((List<?>) removed.get("catalog")).size());
            }
        }
    }

    @Test
    public void testHttpEndpointsForPluginRegistries() throws Exception {
        Path ws = tempFolder.newFolder("ws-reg").toPath();
        Path registryFile = tempFolder.newFile("http-registry.json").toPath();
        String json = "{\"name\":\"Team Feed\",\"plugins\":[{\"id\":\"demo-plugin\",\"name\":\"Demo Plugin\",\"version\":\"1.0.1\",\"description\":\"Demo\",\"installSource\":\"demo/repo\"}]}";
        Files.write(registryFile, json.getBytes(StandardCharsets.UTF_8));
        String fileUrl = registryFile.toUri().toString();
        String token = "reg-token-123";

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

            // Initially empty
            HttpRes getInitial = http("GET", daemon.getUrl() + "/plugins/registries", token, null);
            assertEquals(200, getInitial.status);
            assertEquals(0, CliJson.getArray(CliJson.parseObject(getInitial.body), "sources").size());

            // POST add
            ObjectNode addBody = CliJson.newObject();
            addBody.put("action", "add");
            addBody.put("url", fileUrl);
            addBody.put("name", "Custom Team Feed");
            HttpRes postAdd = http("POST", daemon.getUrl() + "/plugins/registries", token, CliJson.toJson(addBody));
            assertEquals(200, postAdd.status);
            ObjectNode addedObj = CliJson.parseObject(postAdd.body);
            ArrayNode sources = CliJson.getArray(addedObj, "sources");
            ArrayNode catalog = CliJson.getArray(addedObj, "catalog");
            assertEquals(1, sources.size());
            assertEquals(1, catalog.size());
            assertEquals("Custom Team Feed", CliJson.getString(CliJson.getObject(sources, 0), "name"));
            assertEquals("demo-plugin", CliJson.getString(CliJson.getObject(catalog, 0), "id"));

            String sourceId = CliJson.getString(CliJson.getObject(sources, 0), "id");
            assertNotNull(sourceId);

            // POST remove
            ObjectNode rmBody = CliJson.newObject();
            rmBody.put("action", "remove");
            rmBody.put("id", sourceId);
            HttpRes postRm = http("POST", daemon.getUrl() + "/plugins/registries", token, CliJson.toJson(rmBody));
            assertEquals(200, postRm.status);
            assertEquals(0, CliJson.getArray(CliJson.parseObject(postRm.body), "sources").size());
        } finally {
            daemon.close();
        }
    }

    @Test
    public void testHttpPromptExecutesExtensionSlashCommandWithoutLlmProvider() throws Exception {
        Path ws = tempFolder.newFolder("ws-ext-cmd").toPath();
        String token = "ext-cmd-token";

        // Install a Java extension plugin registering /da-ping into isolatedHome/.ai4j
        String javaSrc = ""
                + "import io.github.lnyocly.ai4j.extension.Ai4jExtension;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionCapability;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionContext;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionManifest;\n"
                + "import io.github.lnyocly.ai4j.extension.command.ExtensionCommandHandler;\n"
                + "import io.github.lnyocly.ai4j.extension.command.ExtensionCommandRequest;\n"
                + "import io.github.lnyocly.ai4j.extension.command.ExtensionCommandSpec;\n"
                + "import java.util.EnumSet;\n"
                + "public final class PingSlashExtension implements Ai4jExtension {\n"
                + "    @Override public ExtensionManifest manifest() {\n"
                + "        return ExtensionManifest.builder()\n"
                + "            .id(\"test.ping-slash\")\n"
                + "            .name(\"Ping Slash\")\n"
                + "            .version(\"1.0.0\")\n"
                + "            .capabilities(EnumSet.of(ExtensionCapability.COMMAND))\n"
                + "            .build();\n"
                + "    }\n"
                + "    @Override public void apply(ExtensionContext ctx) {\n"
                + "        ctx.commands().register(\n"
                + "            ExtensionCommandSpec.builder().name(\"da-ping\").description(\"Ping check\").usage(\"/da-ping <arg>\").build(),\n"
                + "            new ExtensionCommandHandler() {\n"
                + "                @Override public String handle(ExtensionCommandRequest req) {\n"
                + "                    return \"PING_OK:\" + req.getArguments();\n"
                + "                }\n"
                + "            }\n"
                + "        );\n"
                + "    }\n"
                + "}\n";
        try (PluginManagerService setup = new PluginManagerService(isolatedHome.resolve(".ai4j"))) {
            setup.initializeAndLoadEnabled();
            setup.createAndLoadPlugin(
                    "ping-slash", "Ping Slash", "Ping slash test", "test",
                    "creator:ping-slash", "creator",
                    javaSrc, "PingSlashExtension", null, null, null, null
            );
        }

        // Start daemon with NO provider / model configured (0-token direct execution)
        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
                ws,
                Collections.<String, String>emptyMap(),
                new Properties(),
                null,
                null,
                null,
                null,
                null,
                ApprovalMode.SAFE,
                true,
                false,
                true,
                null
        );

        try {
            daemon.start();

            // 1. /plugins lists /da-ping in active slash commands and do-anything in marketplace
            HttpRes pluginsRes = http("GET", daemon.getUrl() + "/plugins", token, null);
            assertEquals(200, pluginsRes.status);
            assertTrue("Expected /da-ping in /plugins commands: " + pluginsRes.body,
                    pluginsRes.body.contains("\"/da-ping\""));
            assertTrue("Expected do-anything in /plugins marketplace: " + pluginsRes.body,
                    pluginsRes.body.contains("\"do-anything\""));

            // 2. POST /session/prompt executes /da-ping directly with 0 LLM tokens
            ObjectNode promptBody = CliJson.newObject();
            promptBody.put("input", "/da-ping doctor");
            HttpRes promptRes = http("POST", daemon.getUrl() + "/session/prompt", token, CliJson.toJson(promptBody));
            assertEquals("Unexpected /session/prompt response: " + promptRes.body, 202, promptRes.status);
            ObjectNode promptObj = CliJson.parseObject(promptRes.body);
            assertEquals(Boolean.TRUE, Boolean.valueOf(promptObj.get("accepted").asBoolean(false)));
            assertEquals(Boolean.TRUE, Boolean.valueOf(promptObj.get("extensionCommand").asBoolean(false)));

            // 3. Wait briefly for async promptExecutor to finish and verify trajectory recorded PING_OK:doctor
            String trajBody = "";
            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline) {
                HttpRes trajRes = http("GET", daemon.getUrl() + "/session/trajectory", token, null);
                trajBody = trajRes.body;
                if (trajBody.contains("PING_OK:doctor")) {
                    break;
                }
                Thread.sleep(50L);
            }
            assertTrue("Expected PING_OK:doctor in trajectory: " + trajBody, trajBody.contains("PING_OK:doctor"));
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
