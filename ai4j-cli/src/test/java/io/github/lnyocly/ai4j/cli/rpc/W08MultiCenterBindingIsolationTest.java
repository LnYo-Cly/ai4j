package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end unit and real-HTTP verification for W08 (T12, T13):
 * <ol>
 *   <li>Same directory basename ({@code app}) across Center A, Center B, and Personal local mode
 *       coexists with strict {@code (centerId, tenantId, projectId, workspacePath)} isolation
 *       and zero draft/cache/search/private-session bleed.</li>
 *   <li>Binding a workspace containing {@code .harness} or {@code .ai4j} returns HTTP
 *       {@code 409 LOCAL_LEDGER_CHOICE_REQUIRED} until an explicit choice
 *       ({@code KEEP_PERSONAL} | {@code PICK_ANOTHER_DIR} | {@code MIGRATE_PLANNED}) is supplied.</li>
 *   <li>Disconnecting Center A returns HTTP {@code 503 CENTER_UNREACHABLE} with
 *       {@code degradedToLocal == false} and {@code authority == REMOTE_CENTER_REQUIRED}
 *       while Center B and Personal local projects stay 100% operational.</li>
 *   <li>Revocation ({@code 401}/{@code 403}, {@code MEMBER_NOT_ACTIVE} / {@code AUTH_REVOKED})
 *       immediately purges cached remote bodies for that revoked project scope.</li>
 * </ol>
 */
public class W08MultiCenterBindingIsolationTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void sameBasenameIsolationDisconnectGuardAndRevocationPurgeOverHttp() throws Exception {
        Path root = tmp.newFolder("w08-workspaces").toPath();
        Path wsCenterA = Files.createDirectories(root.resolve("center-a").resolve("app"));
        Path wsCenterB = Files.createDirectories(root.resolve("center-b").resolve("app"));
        Path wsPersonal = Files.createDirectories(root.resolve("personal").resolve("app"));
        Path daemonHome = tmp.newFolder("w08-daemon-home").toPath();
        Path daemonInfo = daemonHome.resolve("daemon.json");
        String token = "w08-test-bearer";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, wsPersonal,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonInfo);
        daemon.start();
        try {
            String base = daemon.getUrl();

            // 1. Bind Center A and Center B workspaces that share the exact basename "app"
            HttpResult bindA = post(base + "/harness/center/bindings/bind", token, wsCenterA,
                    "{\"centerId\":\"center-a\",\"centerUrl\":\"https://a.center.test\",\"tenantId\":\"tenant-a\","
                            + "\"projectId\":\"proj-app\",\"workspacePath\":" + jsonStr(wsCenterA.toString()) + "}");
            assertEquals(200, bindA.status);
            ObjectNode bindAJson = CliJson.parseObject(bindA.body);
            assertTrue(bindAJson.path("bound").asBoolean());
            String scopeA = bindAJson.path("scopeKey").asText();

            HttpResult bindB = post(base + "/harness/center/bindings/bind", token, wsCenterB,
                    "{\"centerId\":\"center-b\",\"centerUrl\":\"https://b.center.test\",\"tenantId\":\"tenant-b\","
                            + "\"projectId\":\"proj-app\",\"workspacePath\":" + jsonStr(wsCenterB.toString()) + "}");
            assertEquals(200, bindB.status);
            ObjectNode bindBJson = CliJson.parseObject(bindB.body);
            assertTrue(bindBJson.path("bound").asBoolean());
            String scopeB = bindBJson.path("scopeKey").asText();
            String scopePersonal = CenterBindingRegistryStore.buildScopeKey(null, null, null, wsPersonal.toString());

            assertNotEquals(scopeA, scopeB);
            assertNotEquals(scopeA, scopePersonal);
            assertNotEquals(scopeB, scopePersonal);
            assertTrue(scopeA.startsWith("remote::center-a::tenant-a::proj-app::"));
            assertTrue(scopeB.startsWith("remote::center-b::tenant-b::proj-app::"));
            assertTrue(scopePersonal.startsWith("local::"));

            // Verify ProjectIsolationPolicyStore retains D23 fields alongside remoteCenterBinding
            ProjectIsolationPolicyStore policyA = new ProjectIsolationPolicyStore(wsCenterA);
            assertTrue(policyA.isRemoteCenterBound());
            assertEquals("center-a", policyA.getRemoteCenterBinding().getCenterId());
            policyA.setForbidGlobalMemory(true);
            policyA.setAllowedProfiles(Arrays.asList("corp-profile"));
            ProjectIsolationPolicyStore reloadedPolicyA = new ProjectIsolationPolicyStore(wsCenterA);
            assertTrue(reloadedPolicyA.isForbidGlobalMemory());
            assertEquals(Collections.singletonList("corp-profile"), reloadedPolicyA.getAllowedProfiles());
            assertEquals("proj-app", reloadedPolicyA.getRemoteCenterBinding().getProjectId());

            // 2. Save distinct drafts and caches per scope — zero collision, private session excluded from remote scope
            assertEquals(200, post(base + "/harness/center/bindings/draft", token, wsCenterA,
                    "{\"scopeKey\":" + jsonStr(scopeA) + ",\"draftKey\":\"composer\",\"content\":\"Alpha draft only\"}").status);
            assertEquals(200, post(base + "/harness/center/bindings/draft", token, wsCenterB,
                    "{\"scopeKey\":" + jsonStr(scopeB) + ",\"draftKey\":\"composer\",\"content\":\"Beta draft only\"}").status);
            assertEquals(200, post(base + "/harness/center/bindings/draft", token, wsPersonal,
                    "{\"scopeKey\":" + jsonStr(scopePersonal) + ",\"draftKey\":\"composer\",\"content\":\"Personal local draft\"}").status);

            assertEquals("Alpha draft only", CliJson.parseObject(
                    get(base + "/harness/center/bindings/draft?scopeKey=" + urlEnc(scopeA), token, wsCenterA).body)
                    .path("drafts").path("composer").asText());
            assertEquals("Beta draft only", CliJson.parseObject(
                    get(base + "/harness/center/bindings/draft?scopeKey=" + urlEnc(scopeB), token, wsCenterB).body)
                    .path("drafts").path("composer").asText());
            assertEquals("Personal local draft", CliJson.parseObject(
                    get(base + "/harness/center/bindings/draft?scopeKey=" + urlEnc(scopePersonal), token, wsPersonal).body)
                    .path("drafts").path("composer").asText());

            HttpResult cacheA = post(base + "/harness/center/bindings/cache", token, wsCenterA,
                    "{\"scopeKey\":" + jsonStr(scopeA) + ",\"records\":["
                            + "{\"taskId\":\"task-a-1\",\"title\":\"Alpha shared rollout\",\"scope\":\"team\"},"
                            + "{\"taskId\":\"task-a-priv\",\"title\":\"Alpha secret personal note\",\"private\":true,\"scope\":\"personal\"}"
                            + "]}");
            assertEquals(200, cacheA.status);
            assertEquals("Private session record must be filtered out of remote cache",
                    1, CliJson.parseObject(cacheA.body).path("storedCount").asInt());

            HttpResult cacheB = post(base + "/harness/center/bindings/cache", token, wsCenterB,
                    "{\"scopeKey\":" + jsonStr(scopeB) + ",\"records\":["
                            + "{\"taskId\":\"task-b-1\",\"title\":\"Beta shared rollout\",\"scope\":\"team\"},"
                            + "{\"taskId\":\"task-b-2\",\"title\":\"Beta billing check\",\"scope\":\"team\"}"
                            + "]}");
            assertEquals(200, cacheB.status);
            assertEquals(2, CliJson.parseObject(cacheB.body).path("storedCount").asInt());

            assertEquals(200, post(base + "/harness/center/bindings/cache", token, wsPersonal,
                    "{\"scopeKey\":" + jsonStr(scopePersonal) + ",\"records\":["
                            + "{\"taskId\":\"local-1\",\"title\":\"Personal rollout notes\"}"
                            + "]}").status);

            // Search for shared keyword "rollout" must return ONLY records from the queried 4-tuple scope
            ObjectNode searchA = CliJson.parseObject(
                    get(base + "/harness/center/bindings/search?scopeKey=" + urlEnc(scopeA) + "&q=rollout", token, wsCenterA).body);
            assertEquals(1, searchA.path("count").asInt());
            assertEquals("task-a-1", searchA.path("items").get(0).path("taskId").asText());

            ObjectNode searchB = CliJson.parseObject(
                    get(base + "/harness/center/bindings/search?scopeKey=" + urlEnc(scopeB) + "&q=rollout", token, wsCenterB).body);
            assertEquals(1, searchB.path("count").asInt());
            assertEquals("task-b-1", searchB.path("items").get(0).path("taskId").asText());

            ObjectNode searchPersonal = CliJson.parseObject(
                    get(base + "/harness/center/bindings/search?scopeKey=" + urlEnc(scopePersonal) + "&q=rollout", token, wsPersonal).body);
            assertEquals(1, searchPersonal.path("count").asInt());
            assertEquals("local-1", searchPersonal.path("items").get(0).path("taskId").asText());

            // 3. Disconnect Center A -> Center A operations MUST fail honestly with 503 CENTER_UNREACHABLE (no local fallback!)
            HttpResult markDown = post(base + "/harness/center/connectivity", token, wsCenterA,
                    "{\"centerId\":\"center-a\",\"reachable\":false,\"error\":\"connection refused\"}");
            assertEquals(200, markDown.status);

            HttpResult guardA = post(base + "/harness/center/bindings/guard", token, wsCenterA,
                    "{\"scopeKey\":" + jsonStr(scopeA) + ",\"workspacePath\":" + jsonStr(wsCenterA.toString()) + "}");
            assertEquals(503, guardA.status);
            ObjectNode guardAJson = CliJson.parseObject(guardA.body);
            assertEquals("CENTER_UNREACHABLE", guardAJson.path("code").asText());
            assertFalse(guardAJson.path("degradedToLocal").asBoolean(true));
            assertEquals("REMOTE_CENTER_REQUIRED", guardAJson.path("authority").asText());
            assertEquals("center-a", guardAJson.path("centerId").asText());

            // Search & draft write against Center A also fail 503 without falling back locally
            assertEquals(503, get(base + "/harness/center/bindings/search?scopeKey=" + urlEnc(scopeA) + "&q=rollout", token, wsCenterA).status);
            assertEquals(503, post(base + "/harness/center/bindings/draft", token, wsCenterA,
                    "{\"scopeKey\":" + jsonStr(scopeA) + ",\"draftKey\":\"composer\",\"content\":\"Should fail\"}").status);
            assertFalse("Center A disconnect must never materialize a fallback .harness directory",
                    Files.exists(wsCenterA.resolve(".harness")));

            // Meanwhile Center B and Personal remain 100% operational!
            HttpResult guardB = post(base + "/harness/center/bindings/guard", token, wsCenterB,
                    "{\"scopeKey\":" + jsonStr(scopeB) + ",\"workspacePath\":" + jsonStr(wsCenterB.toString()) + "}");
            assertEquals(200, guardB.status);
            assertEquals("REMOTE_CENTER_REQUIRED", CliJson.parseObject(guardB.body).path("authority").asText());

            HttpResult guardPersonal = post(base + "/harness/center/bindings/guard", token, wsPersonal,
                    "{\"scopeKey\":" + jsonStr(scopePersonal) + ",\"workspacePath\":" + jsonStr(wsPersonal.toString()) + "}");
            assertEquals(200, guardPersonal.status);
            assertEquals("LOCAL_PERSONAL", CliJson.parseObject(guardPersonal.body).path("authority").asText());

            // 4. Revocation (403 MEMBER_NOT_ACTIVE) immediately purges cached remote bodies for Center B's project
            HttpResult purgeB = post(base + "/harness/center/bindings/purge-cache", token, wsCenterB,
                    "{\"centerId\":\"center-b\",\"tenantId\":\"tenant-b\",\"projectId\":\"proj-app\","
                            + "\"httpStatus\":403,\"errorCode\":\"MEMBER_NOT_ACTIVE\",\"reason\":\"member revoked\"}");
            assertEquals(200, purgeB.status);
            ObjectNode purgeBJson = CliJson.parseObject(purgeB.body);
            assertTrue(purgeBJson.path("purged").asBoolean());
            assertEquals(2, purgeBJson.path("purgedEntries").asInt());

            ObjectNode afterPurgeB = CliJson.parseObject(
                    get(base + "/harness/center/bindings/cache?scopeKey=" + urlEnc(scopeB), token, wsCenterB).body);
            assertEquals(0, afterPurgeB.path("count").asInt());

            // Reconnect Center A -> its unaffected cache is still intact until its own scope is revoked
            assertEquals(200, post(base + "/harness/center/connectivity", token, wsCenterA,
                    "{\"centerId\":\"center-a\",\"reachable\":true}").status);
            ObjectNode stillInA = CliJson.parseObject(
                    get(base + "/harness/center/bindings/cache?scopeKey=" + urlEnc(scopeA), token, wsCenterA).body);
            assertEquals(1, stillInA.path("count").asInt());

            // Revoke Center A with 401 AUTH_REVOKED -> purges Center A cache immediately
            HttpResult purgeA = post(base + "/harness/center/bindings/purge-cache", token, wsCenterA,
                    "{\"centerId\":\"center-a\",\"tenantId\":\"tenant-a\",\"projectId\":\"proj-app\","
                            + "\"httpStatus\":401,\"errorCode\":\"AUTH_REVOKED\"}");
            assertEquals(200, purgeA.status);
            assertEquals(1, CliJson.parseObject(purgeA.body).path("purgedEntries").asInt());
            assertEquals(0, CliJson.parseObject(
                    get(base + "/harness/center/bindings/cache?scopeKey=" + urlEnc(scopeA), token, wsCenterA).body)
                    .path("count").asInt());
        } finally {
            daemon.close();
        }
    }

    @Test
    public void bindingExistingLocalLedgerRequiresExplicitChoiceAndPreservesFiles() throws Exception {
        Path wsLocal = tmp.newFolder("local-with-ledger").toPath();
        Path harnessMarker = Files.createDirectories(wsLocal.resolve(".harness"));
        Path personalTaskFile = harnessMarker.resolve("personal-ledger.json");
        Files.write(personalTaskFile, "{\"owner\":\"personal\"}".getBytes(StandardCharsets.UTF_8));
        Path altCleanWs = tmp.newFolder("clean-alt-dir").toPath();
        Path daemonHome = tmp.newFolder("w08-conflict-daemon").toPath();
        String token = "w08-conflict-token";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, wsLocal,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonHome.resolve("daemon.json"));
        daemon.start();
        try {
            String base = daemon.getUrl();

            // 1. Bind without localLedgerResolution -> HTTP 409 LOCAL_LEDGER_CHOICE_REQUIRED
            HttpResult conflict = post(base + "/harness/center/bindings/bind", token, wsLocal,
                    "{\"centerId\":\"center-a\",\"tenantId\":\"t1\",\"projectId\":\"proj-1\","
                            + "\"workspacePath\":" + jsonStr(wsLocal.toString()) + "}");
            assertEquals(409, conflict.status);
            ObjectNode cJson = CliJson.parseObject(conflict.body);
            assertEquals("LOCAL_LEDGER_CHOICE_REQUIRED", cJson.path("code").asText());
            assertTrue(cJson.path("hasLocalLedger").asBoolean());
            assertEquals(3, cJson.path("choices").size());
            assertEquals("KEEP_PERSONAL", cJson.path("choices").get(0).asText());
            assertEquals("PICK_ANOTHER_DIR", cJson.path("choices").get(1).asText());
            assertEquals("MIGRATE_PLANNED", cJson.path("choices").get(2).asText());

            // 2. Explicit KEEP_PERSONAL -> stays local, never bound or overwritten
            HttpResult keep = post(base + "/harness/center/bindings/bind", token, wsLocal,
                    "{\"centerId\":\"center-a\",\"tenantId\":\"t1\",\"projectId\":\"proj-1\","
                            + "\"workspacePath\":" + jsonStr(wsLocal.toString())
                            + ",\"localLedgerResolution\":\"KEEP_PERSONAL\"}");
            assertEquals(200, keep.status);
            ObjectNode keepJson = CliJson.parseObject(keep.body);
            assertFalse(keepJson.path("bound").asBoolean());
            assertTrue(keepJson.path("localLedgerPreserved").asBoolean());
            assertEquals("KEEP_PERSONAL", keepJson.path("resolution").asText());

            // 3. Explicit PICK_ANOTHER_DIR with clean alternate directory -> binds alternate, preserves original
            HttpResult pickAlt = post(base + "/harness/center/bindings/bind", token, wsLocal,
                    "{\"centerId\":\"center-a\",\"tenantId\":\"t1\",\"projectId\":\"proj-1\","
                            + "\"workspacePath\":" + jsonStr(wsLocal.toString())
                            + ",\"localLedgerResolution\":\"PICK_ANOTHER_DIR\","
                            + "\"alternateWorkspacePath\":" + jsonStr(altCleanWs.toString()) + "}");
            assertEquals(200, pickAlt.status);
            ObjectNode altJson = CliJson.parseObject(pickAlt.body);
            assertTrue(altJson.path("bound").asBoolean());
            assertEquals(CenterBindingRegistryStore.normalizeWorkspacePath(altCleanWs.toString()),
                    altJson.path("binding").path("canonicalWorkspacePath").asText());

            // 4. Explicit MIGRATE_PLANNED -> binds with migrationStatus=PLANNED while keeping personal file intact
            HttpResult migrate = post(base + "/harness/center/bindings/bind", token, wsLocal,
                    "{\"centerId\":\"center-a\",\"tenantId\":\"t1\",\"projectId\":\"proj-2\","
                            + "\"workspacePath\":" + jsonStr(wsLocal.toString())
                            + ",\"localLedgerResolution\":\"MIGRATE_PLANNED\"}");
            assertEquals(200, migrate.status);
            ObjectNode migJson = CliJson.parseObject(migrate.body);
            assertTrue(migJson.path("bound").asBoolean());
            assertTrue(migJson.path("migrationPlanned").asBoolean());
            assertTrue(migJson.path("localLedgerPreserved").asBoolean());
            assertEquals("PLANNED", migJson.path("binding").path("migrationStatus").asText());
            assertEquals("{\"owner\":\"personal\"}",
                    new String(Files.readAllBytes(personalTaskFile), StandardCharsets.UTF_8));
        } finally {
            daemon.close();
        }
    }

    @Test
    public void verifyRemoteBindingSpecHydratesRemotesAndFingerprint() throws Exception {
        HttpServer mockCenter = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockCenter.createContext("/api/harness/projects/proj-spec/binding-spec", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                byte[] bytes = ("{\"centerId\":\"center-live\",\"tenantId\":\"t-live\",\"projectId\":\"proj-spec\","
                        + "\"allowedRepoRemotes\":[\"https://git.corp.internal/proj-spec.git\"],"
                        + "\"repoFingerprint\":\"sha256:abc123\",\"privateSessionsIsolated\":true}")
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
            }
        });
        mockCenter.start();
        Path stateDir = tmp.newFolder("w08-spec-state").toPath();
        Path cleanWs = tmp.newFolder("w08-spec-ws").toPath();
        try {
            String centerUrl = "http://127.0.0.1:" + mockCenter.getAddress().getPort();
            JsonNode spec = FleetEdgeCenterClients.fetchProjectBindingSpec(
                    centerUrl, "/api/harness", "t-live", "proj-spec", "tok-1", null, 1);
            assertNotNull(spec);
            assertEquals("center-live", spec.path("centerId").asText());
            assertEquals("sha256:abc123", spec.path("repoFingerprint").asText());

            HarnessCenterBindingRoutes routes = new HarnessCenterBindingRoutes(new CenterBindingRegistryStore(stateDir));
            ObjectNode reqBody = CliJson.newObject();
            reqBody.put("centerUrl", centerUrl);
            reqBody.put("tenantId", "t-live");
            reqBody.put("projectId", "proj-spec");
            reqBody.put("workspacePath", cleanWs.toString());
            reqBody.put("verifyRemote", true);
            reqBody.put("bearerToken", "tok-1");
            HarnessCenterBindingRoutes.Response resp = routes.handleHttp(
                    "POST", "/harness/center/bindings/bind", Collections.<String, String>emptyMap(), reqBody, cleanWs);
            assertEquals(200, resp.status);
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> binding = (java.util.Map<String, Object>) resp.payload.get("binding");
            assertEquals("center-live", binding.get("centerId"));
            assertEquals("sha256:abc123", binding.get("repoFingerprint"));

            // N3: Binding persisted remoteCenterBinding in ProjectIsolationPolicyStore; unbinding MUST clear it on disk
            ProjectIsolationPolicyStore policyAfterBind = new ProjectIsolationPolicyStore(cleanWs);
            assertTrue(policyAfterBind.isRemoteCenterBound());
            assertEquals("center-live", policyAfterBind.getRemoteCenterBinding().getCenterId());

            ObjectNode unbindBody = CliJson.newObject();
            unbindBody.put("scopeKey", String.valueOf(resp.payload.get("scopeKey")));
            HarnessCenterBindingRoutes.Response unbindResp = routes.handleHttp(
                    "POST", "/harness/center/bindings/unbind", Collections.<String, String>emptyMap(), unbindBody, cleanWs);
            assertEquals(200, unbindResp.status);
            assertEquals(Boolean.TRUE, unbindResp.payload.get("removed"));
            ProjectIsolationPolicyStore policyAfterUnbind = new ProjectIsolationPolicyStore(cleanWs);
            assertFalse("Unbinding must clear stale remoteCenterBinding from ProjectIsolationPolicyStore",
                    policyAfterUnbind.isRemoteCenterBound());
            assertNull(policyAfterUnbind.getRemoteCenterBinding());
        } finally {
            mockCenter.stop(0);
        }
    }

    private static String jsonStr(String raw) {
        return CliJson.toJson(raw);
    }

    private static String urlEnc(String raw) throws IOException {
        return URLEncoder.encode(raw, "UTF-8");
    }

    private static HttpResult get(String urlStr, String bearerToken, Path workspace) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        if (bearerToken != null) conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        if (workspace != null) conn.setRequestProperty("X-Ai4j-Workspace", workspace.toString());
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        return new HttpResult(status, readStream(stream));
    }

    private static HttpResult post(String urlStr, String bearerToken, Path workspace, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (bearerToken != null) conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        if (workspace != null) conn.setRequestProperty("X-Ai4j-Workspace", workspace.toString());
        byte[] bytes = jsonBody == null ? new byte[0] : jsonBody.getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        return new HttpResult(status, readStream(stream));
    }

    private static String readStream(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}
