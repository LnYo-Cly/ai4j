package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Fail-closed security and path-confinement negative matrix for Wave 3-B native Harness routes:
 * <ul>
 *   <li>Unauthenticated requests return HTTP 401 across all endpoints.</li>
 *   <li>Agent, Agent with delegation token, Worker, and Mobile credentials return HTTP 403 on all
 *       OWNER_ONLY and HUMAN_SOVEREIGN routes even when {@code actor="human:owner"} is spoofed.</li>
 *   <li>Path traversal ({@code ..}) and out-of-workspace absolute paths return HTTP 400 on
 *       {@code docsDir}, {@code publicDir}, {@code outputDir}, {@code manifestFile},
 *       {@code entriesFile}, and {@code certificateFile}.</li>
 * </ul>
 */
public class DaemonNativeHaSecurityMatrixTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        Path isolatedHome = tempFolder.newFolder("ai4j-native-ha-sec-home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void enforcesUnauth401Privileged403MatrixAndPathTraversal400Rejection() throws Exception {
        Path ws = tempFolder.newFolder("ws-native-sec").toPath();
        Path outsideDir = tempFolder.newFolder("outside-forbidden").toPath();
        Path daemonFile = tempFolder.newFolder("daemon-native-sec").toPath().resolve("daemon.json");
        String ownerToken = "owner-native-sec-001";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, ownerToken, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();
            DaemonAuthManager.IssuedScopedCredential agentCred =
                    daemon.issueAgentCredential("sec-agent-1", "sess-sec-a1", 60_000L);
            DaemonAuthManager.IssuedScopedCredential workerCred =
                    daemon.issueWorkerCredential("sec-worker-1", "sess-sec-w1", 60_000L);

            // Pair a mobile device credential to verify mobile is ALSO rejected with 403 on OWNER_ONLY / HUMAN_SOVEREIGN routes
            HttpRes pairCreate = request("POST", baseUrl + "/remote/pair/create", ownerToken, null,
                    "{\"label\":\"Mobile-Sec\"}");
            assertEquals(200, pairCreate.status);
            String pairTok = CliJson.parseObject(pairCreate.body).path("pairingToken").asText();
            HttpRes redeemed = request("POST", baseUrl + "/remote/pair/redeem", null, null,
                    "{\"pairingToken\":\"" + pairTok + "\",\"deviceName\":\"Mobile-Sec-Device\"}");
            assertEquals(200, redeemed.status);
            String mobileToken = CliJson.parseObject(redeemed.body).path("deviceToken").asText();

            // Issue a delegation token attempting to grant privileged native HA actions -> MUST STILL BE 403!
            HttpRes delIssue = request("POST", baseUrl + "/harness/delegations", ownerToken, null,
                    "{\"runtimeSessionId\":\"sess-sec-a1\",\"allowedActions\":["
                            + "\"harness.peer.takeover\",\"harness.audit.export\",\"harness.audit.certificate\","
                            + "\"harness.docsync.materialize\",\"harness.docsync.sync\","
                            + "\"harness.docsync.conflicts.resolve\",\"harness.public_ledger.export\","
                            + "\"harness.public_ledger.import\",\"harness.runtime_instances.register\","
                            + "\"harness.runtime_instances.deregister\"],\"ttlSeconds\":600}");
            assertEquals(200, delIssue.status);
            String delTokenId = CliJson.parseObject(delIssue.body).path("tokenId").asText();

            // Register a live runtime instance as owner so heartbeat DEREGISTERED bypass attempts can be verified
            HttpRes regActive = request("POST", baseUrl + "/harness/runtime-instances/register", ownerToken, null,
                    "{\"instanceId\":\"rti_active_guard\",\"runtimeKind\":\"local-cli\",\"maxConcurrentExecutions\":2}");
            assertEquals(200, regActive.status);
            assertEquals("READY", CliJson.parseObject(regActive.body).path("instance").path("status").asText());

            // 1. Unauthenticated -> HTTP 401 across read & write routes
            String[] unauthGetPaths = new String[]{
                    "/harness/projections/tasks",
                    "/harness/projections/works",
                    "/harness/projections/workers",
                    "/harness/projections/fleet",
                    "/harness/projections/evidence",
                    "/harness/attention",
                    "/harness/dossier",
                    "/harness/capabilities?taskId=t1",
                    "/harness/explain?ref=t1",
                    "/harness/runtime-instances",
                    "/harness/peer/packets",
                    "/harness/audit/certificates",
                    "/harness/docsync/status",
                    "/harness/docsync/conflicts"
            };
            for (String p : unauthGetPaths) {
                assertEquals("Expected 401 for GET " + p, 401, request("GET", baseUrl + p, null, null, null).status);
            }
            String[][] privilegedPosts = new String[][]{
                    {"/harness/peer/takeover", "{\"executionId\":\"exec_1\",\"humanConfirmed\":true,\"reason\":\"spoof\",\"actor\":\"human:owner\"}"},
                    {"/harness/audit/export", "{\"afterSeq\":0,\"limit\":50,\"actor\":\"human:owner\"}"},
                    {"/harness/audit/certificate", "{\"taskId\":\"task_1\",\"actor\":\"human:owner\"}"},
                    {"/harness/docsync/materialize", "{\"actor\":\"human:owner\"}"},
                    {"/harness/docsync/sync", "{\"dryRun\":false,\"actor\":\"human:owner\"}"},
                    {"/harness/docsync/conflicts/resolve", "{\"docId\":\"doc_1\",\"strategy\":\"discard_local\",\"actor\":\"human:owner\"}"},
                    {"/harness/public-ledger/export", "{\"actor\":\"human:owner\"}"},
                    {"/harness/public-ledger/import", "{\"actor\":\"human:owner\"}"},
                    {"/harness/runtime-instances/register", "{\"instanceId\":\"rti_rogue\",\"runtimeKind\":\"local-cli\",\"actor\":\"human:owner\"}"},
                    {"/harness/runtime-instances/deregister", "{\"instanceId\":\"rti_active_guard\",\"reason\":\"spoof\",\"actor\":\"human:owner\"}"},
                    {"/harness/runtime-instances/heartbeat", "{\"instanceId\":\"rti_active_guard\",\"status\":\"DEREGISTERED\",\"actor\":\"human:owner\"}"},
                    {"/harness/runtime-instances/heartbeat", "{\"instanceId\":\"rti_active_guard\",\"status\":\"deregistered\",\"actor\":\"human:owner\"}"},
                    {"/harness/runtime-instances/heartbeat", "{\"instanceId\":\"rti_active_guard\",\"statusOverride\":\"DEREGISTERED\",\"actor\":\"human:owner\"}"}
            };
            for (String[] route : privilegedPosts) {
                assertEquals("Expected 401 for unauth POST " + route[0],
                        401, request("POST", baseUrl + route[0], null, null, route[1]).status);
            }

            // 2. Agent, Agent+Delegation, Worker, Mobile -> HTTP 403 on ALL OWNER_ONLY, HUMAN_SOVEREIGN,
            //    audit export/certificate, and heartbeat status=DEREGISTERED bypass attempts
            String[][] forbiddenCallers = new String[][]{
                    {agentCred.getToken(), null},
                    {agentCred.getToken(), delTokenId},
                    {workerCred.getToken(), null},
                    {mobileToken, null}
            };
            for (String[] caller : forbiddenCallers) {
                for (String[] route : privilegedPosts) {
                    HttpRes res = request("POST", baseUrl + route[0], caller[0], caller[1], route[1]);
                    assertEquals("Expected 403 for POST " + route[0] + " payload=" + route[1] + " body=" + res.body, 403, res.status);
                }
            }

            // Even owner must use /deregister rather than heartbeat status=DEREGISTERED (HTTP 400),
            // and rti_active_guard MUST remain active (READY) after all rejected deregister attempts.
            HttpRes ownerHbDereg = request("POST", baseUrl + "/harness/runtime-instances/heartbeat", ownerToken, null,
                    "{\"instanceId\":\"rti_active_guard\",\"status\":\"DEREGISTERED\"}");
            assertEquals("Expected 400 for owner heartbeat status=DEREGISTERED", 400, ownerHbDereg.status);

            HttpRes stillActive = request("GET", baseUrl + "/harness/runtime-instances?status=READY", ownerToken, null, null);
            assertEquals(200, stillActive.status);
            ObjectNode activeJson = CliJson.parseObject(stillActive.body);
            assertEquals(1, activeJson.path("count").asInt());
            assertEquals("rti_active_guard", activeJson.path("instances").get(0).path("instanceId").asText());
            assertEquals("READY", activeJson.path("instances").get(0).path("status").asText());

            // Read-only audit endpoints (GET /harness/audit/certificates & POST /harness/audit/verify)
            // remain accessible to authenticated non-owner callers (e.g. worker / agent).
            HttpRes ownerExport = request("POST", baseUrl + "/harness/audit/export", ownerToken, null,
                    "{\"afterSeq\":0,\"limit\":100}");
            assertEquals(200, ownerExport.status);
            ObjectNode exportJson = CliJson.parseObject(ownerExport.body);
            String manifestFile = exportJson.path("manifestFile").asText();
            String entriesFile = exportJson.path("entriesFile").asText();

            HttpRes workerListCerts = request("GET", baseUrl + "/harness/audit/certificates", workerCred.getToken(), null, null);
            assertEquals("GET /harness/audit/certificates must stay accessible to authenticated callers", 200, workerListCerts.status);
            HttpRes workerVerify = request("POST", baseUrl + "/harness/audit/verify", workerCred.getToken(), null,
                    "{\"manifestFile\":" + CliJson.toJson(manifestFile) + ",\"entriesFile\":" + CliJson.toJson(entriesFile) + "}");
            assertEquals("POST /harness/audit/verify must stay accessible to authenticated callers", 200, workerVerify.status);
            assertTrue(CliJson.parseObject(workerVerify.body).path("verification").path("valid").asBoolean());

            // 3. Path traversal & out-of-workspace absolute path -> HTTP 400 (even for Owner!)
            String outsideStr = outsideDir.toAbsolutePath().normalize().toString();
            String outsideJson = CliJson.toJson(outsideStr);
            String outsideFileJson = CliJson.toJson(outsideDir.resolve("evil.json").toAbsolutePath().normalize().toString());

            // docsDir traversal
            assertEquals(400, request("GET", baseUrl + "/harness/docsync/status?docsDir=" + enc("../outside"), ownerToken, null, null).status);
            assertEquals(400, request("GET", baseUrl + "/harness/docsync/status?docsDir=" + enc(outsideStr), ownerToken, null, null).status);
            assertEquals(400, request("POST", baseUrl + "/harness/docsync/materialize", ownerToken, null, "{\"docsDir\":\"../outside\"}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/docsync/materialize", ownerToken, null, "{\"docsDir\":" + outsideJson + "}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/docsync/sync", ownerToken, null, "{\"docsDir\":\".ai4j/../../escape\"}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/docsync/conflicts/resolve", ownerToken, null,
                    "{\"docId\":\"doc_1\",\"strategy\":\"discard_local\",\"docsDir\":\"../escape\"}").status);

            // publicDir traversal
            assertEquals(400, request("POST", baseUrl + "/harness/public-ledger/export", ownerToken, null, "{\"publicDir\":\"../outside\"}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/public-ledger/export", ownerToken, null, "{\"publicDir\":" + outsideJson + "}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/public-ledger/import", ownerToken, null, "{\"publicDir\":\"../outside\"}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/public-ledger/import", ownerToken, null, "{\"publicDir\":" + outsideJson + "}").status);

            // outputDir, manifestFile, entriesFile, certificateFile traversal
            assertEquals(400, request("POST", baseUrl + "/harness/audit/export", ownerToken, null, "{\"outputDir\":\"../outside\"}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/audit/export", ownerToken, null, "{\"outputDir\":" + outsideJson + "}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/audit/certificate", ownerToken, null,
                    "{\"taskId\":\"task_1\",\"outputDir\":\"../outside\"}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/audit/certificate", ownerToken, null,
                    "{\"taskId\":\"task_1\",\"manifestFile\":\"../outside/m.json\"}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/audit/verify", ownerToken, null,
                    "{\"manifestFile\":\"../outside/m.json\",\"entriesFile\":\".ai4j/e.jsonl\"}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/audit/verify", ownerToken, null,
                    "{\"manifestFile\":\".ai4j/m.json\",\"entriesFile\":\"../outside/e.jsonl\"}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/audit/verify", ownerToken, null,
                    "{\"certificateFile\":\"../outside/c.json\"}").status);
            assertEquals(400, request("POST", baseUrl + "/harness/audit/verify", ownerToken, null,
                    "{\"certificateFile\":" + outsideFileJson + "}").status);
        } finally {
            daemon.close();
        }
    }

    private static String enc(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static HttpRes request(String method, String url, String bearerToken, String delegationToken, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (delegationToken != null) {
            conn.setRequestProperty("X-AI4J-Delegation-Token", delegationToken);
            conn.setRequestProperty("X-AI4J-Runtime-Session-Id", "sess-sec-a1");
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
        return new HttpRes(status, body);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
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
