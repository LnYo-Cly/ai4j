package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceFolder;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class MultiFolderWorkspaceTest {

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
    public void testAddUpdatePersistAndMultiRootFileEndpoints() throws Exception {
        Path primary = tempFolder.newFolder("earlywarning").toPath().toAbsolutePath().normalize();
        Path refLib = tempFolder.newFolder("smart-cloud-risk").toPath().toAbsolutePath().normalize();
        Path algoDir = tempFolder.newFolder("algo-pkg").toPath().toAbsolutePath().normalize();
        Path outside = tempFolder.newFolder("outside-secret").toPath().toAbsolutePath().normalize();

        Files.write(primary.resolve("Main.java"), "class Main {}".getBytes(StandardCharsets.UTF_8));
        Files.write(refLib.resolve("RiskEngine.java"), "class RiskEngine {}".getBytes(StandardCharsets.UTF_8));
        Files.write(algoDir.resolve("Solver.py"), "def solve(): return 42\n".getBytes(StandardCharsets.UTF_8));
        Files.write(outside.resolve("secret.txt"), "top-secret".getBytes(StandardCharsets.UTF_8));

        Path daemonFile = tempFolder.newFile("daemon-multi.json").toPath();
        String token = "multi-folder-token";
        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
                primary,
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
                daemonFile
        );
        try {
            daemon.start();
            String base = "http://127.0.0.1:" + daemon.getPort();

            // 1. Add workspace with 2 additional folders (default read-only + explicit writable)
            ObjectNode addBody = CliJson.newObject();
            addBody.put("path", primary.toString());
            addBody.put("name", "Early Warning Project");
            ArrayNode extra = CliJson.newArray();
            extra.add(CliJson.newObject().put("path", refLib.toString()));
            extra.add(CliJson.newObject().put("path", algoDir.toString()).put("writable", true));
            // Duplicate & primary entry should be deduplicated automatically
            extra.add(CliJson.newObject().put("path", primary.toString()));
            extra.add(CliJson.newObject().put("path", refLib.toString()).put("writable", true));
            addBody.set("additionalFolders", extra);

            HttpRes addRes = request("POST", base + "/workspaces/add", token, null, CliJson.toJson(addBody));
            assertEquals(200, addRes.status);
            JsonNode addJson = CliJson.parseObject(addRes.body);
            JsonNode addedWs = addJson.get("workspace");
            assertEquals("Early Warning Project", addedWs.get("name").asText());
            assertEquals(2, addedWs.get("additionalFolders").size());
            assertFalse(addedWs.get("additionalFolders").get(0).get("writable").asBoolean());
            assertTrue(addedWs.get("additionalFolders").get(1).get("writable").asBoolean());

            // 2. Verify persistence across WorkspaceProvisioningService reload
            WorkspaceProvisioningService reloaded = new WorkspaceProvisioningService();
            WorkspaceProvisioningService.WorkspaceRecord rec = reloaded.getRecord(primary.toString());
            assertNotNull(rec);
            assertEquals("Early Warning Project", rec.name);
            assertEquals(2, rec.additionalFolders.size());
            assertFalse(rec.additionalFolders.get(0).writable);
            assertTrue(rec.additionalFolders.get(1).writable);

            // 3. Verify GET /initialize reports workspaceName & additionalFolders on session snapshot
            HttpRes sessRes = request("GET", base + "/initialize", token, primary.toString(), null);
            assertEquals(200, sessRes.status);
            JsonNode sessJson = CliJson.parseObject(sessRes.body).get("session");
            assertEquals("Early Warning Project", sessJson.get("workspaceName").asText());
            assertEquals(2, sessJson.get("additionalFolders").size());

            // 4. Verify multi-root /files/search returns primary + reference files with displayPath/rootName
            HttpRes searchRes = request("GET", base + "/files/search?q=RiskEngine", token, primary.toString(), null);
            assertEquals(200, searchRes.status);
            JsonNode searchFiles = CliJson.parseObject(searchRes.body).get("files");
            assertEquals(1, searchFiles.size());
            assertEquals("smart-cloud-risk/RiskEngine.java", searchFiles.get(0).get("displayPath").asText());
            assertEquals("smart-cloud-risk", searchFiles.get(0).get("rootName").asText());
            assertFalse(searchFiles.get(0).get("writable").asBoolean());
            String refFilePath = searchFiles.get(0).get("path").asText();

            // 5. Verify /files/tree?root=... lists attached folder & rejects unattached outside folder
            HttpRes treeRes = request("GET",
                    base + "/files/tree?root=" + URLEncoder.encode(refLib.toString(), "UTF-8"),
                    token, primary.toString(), null);
            assertEquals(200, treeRes.status);
            JsonNode treeEntries = CliJson.parseObject(treeRes.body).get("entries");
            assertEquals(1, treeEntries.size());
            assertEquals("RiskEngine.java", treeEntries.get(0).get("name").asText());

            HttpRes badTree = request("GET",
                    base + "/files/tree?root=" + URLEncoder.encode(outside.toString(), "UTF-8"),
                    token, primary.toString(), null);
            assertEquals(400, badTree.status);

            // 6. Verify /files/read & /files/raw read attached folder files and block outside files
            HttpRes readRes = request("GET",
                    base + "/files/read?path=" + URLEncoder.encode(refFilePath, "UTF-8"),
                    token, primary.toString(), null);
            assertEquals(200, readRes.status);
            assertTrue(CliJson.parseObject(readRes.body).get("content").asText().contains("class RiskEngine"));

            HttpRes rawRes = request("GET",
                    base + "/files/raw?path=" + URLEncoder.encode(refLib.resolve("RiskEngine.java").toString(), "UTF-8"),
                    token, primary.toString(), null);
            assertEquals(200, rawRes.status);
            assertTrue(rawRes.body.contains("class RiskEngine"));

            HttpRes badRead = request("GET",
                    base + "/files/read?path=" + URLEncoder.encode(outside.resolve("secret.txt").toString(), "UTF-8"),
                    token, primary.toString(), null);
            assertEquals(400, badRead.status);

            // 7. Reject nonexistent additional folder with 400
            ObjectNode badUpdate = CliJson.newObject();
            badUpdate.put("path", primary.toString());
            badUpdate.set("additionalFolders", CliJson.newArray().add(
                    CliJson.newObject().put("path", primary.resolve("missing-dir-xyz").toString())));
            HttpRes badUpdRes = request("POST", base + "/workspaces/update", token, null, CliJson.toJson(badUpdate));
            assertEquals(400, badUpdRes.status);

            // 8. Promote refLib to primary while keeping old primary + algoDir in additionalFolders
            ObjectNode promoteBody = CliJson.newObject();
            promoteBody.put("path", primary.toString());
            promoteBody.put("primaryPath", refLib.toString());
            promoteBody.put("name", "Risk Core Workspace");
            ArrayNode nextFolders = CliJson.newArray();
            nextFolders.add(CliJson.newObject().put("path", primary.toString()).put("writable", true));
            nextFolders.add(CliJson.newObject().put("path", algoDir.toString()).put("writable", false));
            promoteBody.set("additionalFolders", nextFolders);

            HttpRes promRes = request("POST", base + "/workspaces/update", token, null, CliJson.toJson(promoteBody));
            assertEquals(200, promRes.status);
            JsonNode promWs = CliJson.parseObject(promRes.body).get("workspace");
            assertEquals(refLib.toString(), promWs.get("path").asText());
            assertEquals("Risk Core Workspace", promWs.get("name").asText());
            assertEquals(2, promWs.get("additionalFolders").size());
            assertEquals(primary.toString(), promWs.get("additionalFolders").get(0).get("path").asText());
            assertTrue(promWs.get("additionalFolders").get(0).get("writable").asBoolean());

            // 9. Built-in default workspace rejects primaryPath change (both as source and as target) with 409
            Path builtin = Ai4jHttpDaemonServer.resolveBuiltinDefaultWorkspace();
            Files.createDirectories(builtin);
            ObjectNode badDefault = CliJson.newObject();
            badDefault.put("path", builtin.toString());
            badDefault.put("primaryPath", algoDir.toString());
            HttpRes badDefRes = request("POST", base + "/workspaces/update", token, null, CliJson.toJson(badDefault));
            assertEquals(409, badDefRes.status);

            ObjectNode badTargetDefault = CliJson.newObject();
            badTargetDefault.put("path", refLib.toString());
            badTargetDefault.put("primaryPath", builtin.toString());
            HttpRes badTargetDefRes = request("POST", base + "/workspaces/update", token, null, CliJson.toJson(badTargetDefault));
            assertEquals(409, badTargetDefRes.status);

            // 10. Promoting an already-registered separate workspace as primary returns 409 and preserves both records
            Path separateWs = tempFolder.newFolder("separate-registered").toPath().toAbsolutePath().normalize();
            ObjectNode regSep = CliJson.newObject();
            regSep.put("path", separateWs.toString());
            regSep.put("name", "Separate Registered Repo");
            assertEquals(200, request("POST", base + "/workspaces/add", token, null, CliJson.toJson(regSep)).status);

            ObjectNode collidePromote = CliJson.newObject();
            collidePromote.put("path", refLib.toString());
            collidePromote.put("primaryPath", separateWs.toString());
            collidePromote.put("name", "Would Overwrite");
            HttpRes collideRes = request("POST", base + "/workspaces/update", token, null, CliJson.toJson(collidePromote));
            assertEquals(409, collideRes.status);

            WorkspaceProvisioningService afterCollide = new WorkspaceProvisioningService();
            assertEquals("Separate Registered Repo", afterCollide.getRecord(separateWs.toString()).name);
            assertEquals("Risk Core Workspace", afterCollide.getRecord(refLib.toString()).name);
        } finally {
            daemon.close();
        }
    }

    @Test
    public void testPrimaryPromotionRejectedWith409WhenWorkspaceIsBusy() throws Exception {
        Path wsBusy = tempFolder.newFolder("busy-primary").toPath().toAbsolutePath().normalize();
        Path altDir = tempFolder.newFolder("busy-alt").toPath().toAbsolutePath().normalize();
        WorkspaceProvisioningService provisioner = new WorkspaceProvisioningService();
        provisioner.registerLocal(wsBusy, "Busy WS", Collections.singletonList(
                new WorkspaceFolderSupport.FolderEntry(altDir.toString(), null, false)));

        try (TuiBridgeService svc = new TuiBridgeService(
                wsBusy, Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null, ApprovalMode.SAFE, true, false)) {
            java.lang.reflect.Field slotField = TuiBridgeService.class.getDeclaredField("activeSlot");
            slotField.setAccessible(true);
            TuiSessionSlot slot = (TuiSessionSlot) slotField.get(svc);
            slot.busy = true;

            java.util.Map<String, TuiBridgeService> liveMap = new java.util.HashMap<String, TuiBridgeService>();
            liveMap.put(DaemonWorkspaceSupport.canonicalWorkspaceKey(wsBusy), svc);

            ObjectNode body = CliJson.newObject();
            body.put("path", wsBusy.toString());
            body.put("primaryPath", altDir.toString());
            WorkspaceFolderSupport.UpdateOutcome outcome = WorkspaceFolderSupport.updateWorkspace(
                    body, provisioner, liveMap, wsBusy, Ai4jHttpDaemonServer.resolveBuiltinDefaultWorkspace());
            assertTrue(outcome.hasError());
            assertEquals(409, outcome.errorStatus);
            assertTrue(outcome.errorMessage.contains("running"));
            assertTrue(svc.isBusy());
            assertNotNull(provisioner.getRecord(wsBusy.toString()));
        }
    }

    @Test
    public void testRpcAgentFactoryBuildsMultiFolderWorkspaceContext() throws Exception {
        Path primary = tempFolder.newFolder("agent-primary").toPath().toAbsolutePath().normalize();
        Path roRef = tempFolder.newFolder("agent-ro").toPath().toAbsolutePath().normalize();
        Path rwRef = tempFolder.newFolder("agent-rw").toPath().toAbsolutePath().normalize();

        RpcAgentFactory factory = new RpcAgentFactory(null, null, null, null, null);
        factory.setAttachedFoldersSupplier(new Supplier<List<WorkspaceFolder>>() {
            @Override
            public List<WorkspaceFolder> get() {
                return Arrays.asList(
                        WorkspaceFolder.builder().path(roRef.toString()).writable(false).build(),
                        WorkspaceFolder.builder().path(rwRef.toString()).writable(true).build()
                );
            }
        });

        CodeCommandOptions options = new CodeCommandOptions(
                false, null, null, null, null, null, null,
                primary.toString(), null, null, null, null,
                10, null, null, null, null, false, false
        );
        WorkspaceContext ctx = factory.buildWorkspaceContext(options, null);
        assertEquals(2, ctx.getAdditionalFolders().size());
        assertEquals(2, ctx.getAllowedReadRootPaths().size());
        assertEquals(1, ctx.getAdditionalWritableRootPaths().size());
        assertEquals(rwRef, ctx.getAdditionalWritableRootPaths().get(0));
        assertNotNull(ctx.findContainingWritableRoot(rwRef.resolve("a.txt")));
        assertEquals(null, ctx.findContainingWritableRoot(roRef.resolve("b.txt")));
    }

    private static HttpRes request(String method, String urlStr, String token, String workspace, String body) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        if (workspace != null) {
            conn.setRequestProperty("X-AI4J-Workspace", workspace);
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String responseBody = stream == null ? "" : readAll(stream);
        conn.disconnect();
        return new HttpRes(status, responseBody);
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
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
