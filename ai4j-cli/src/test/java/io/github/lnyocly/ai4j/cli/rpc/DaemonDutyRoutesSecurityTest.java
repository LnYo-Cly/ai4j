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
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies OWNER_ONLY fail-closed security enforcement (401/403) and owner operational behavior
 * for all 24/7 Duty Agent routes ({@code GET /harness/duty/status}, {@code POST /harness/duty/pause-all},
 * {@code POST /harness/duty/resume-all}, {@code POST /harness/duty/policy},
 * {@code POST /harness/duty/circuit/reset}) and {@code GET /harness/storage/status}.
 */
public class DaemonDutyRoutesSecurityTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path isolatedHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        isolatedHome = tempFolder.newFolder("ai4j-duty-sec-home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void rejectsAgentWorkerAndMobileFailClosed403WhileOwnerControlsKillSwitchPolicyAndCircuitReset() throws Exception {
        Path ws = tempFolder.newFolder("ws-duty-sec").toPath();
        Path daemonFile = tempFolder.newFolder("daemon-duty-home").toPath().resolve("daemon.json");
        String ownerToken = "owner-duty-secret-001";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, ownerToken, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();
            DaemonAuthManager.IssuedScopedCredential agentCred = daemon.issueAgentCredential("agent-1", "sess-a1", 60_000L);
            DaemonAuthManager.IssuedScopedCredential workerCred = daemon.issueWorkerCredential("worker-1", "sess-w1", 60_000L);

            // Pair a mobile device credential via HTTP to prove mobile is ALSO denied OWNER_ONLY duty endpoints
            HttpRes pairCreate = request("POST", baseUrl + "/remote/pair/create", ownerToken, null, "{\"label\":\"iPhone-Duty\"}");
            assertEquals(200, pairCreate.status);
            String pairTok = CliJson.parseObject(pairCreate.body).path("pairingToken").asText();
            HttpRes redeemed = request("POST", baseUrl + "/remote/pair/redeem", null, null,
                    "{\"pairingToken\":\"" + pairTok + "\",\"deviceName\":\"iPhone-Duty-Test\"}");
            assertEquals(200, redeemed.status);
            String mobileToken = CliJson.parseObject(redeemed.body).path("deviceToken").asText();

            // Issue a delegation token to agent-1 attempting to include duty actions -> MUST STILL BE 403!
            HttpRes delIssue = request("POST", baseUrl + "/harness/delegations", ownerToken, null,
                    "{\"runtimeSessionId\":\"sess-a1\",\"allowedActions\":[\"harness.duty.pause_all\",\"harness.duty.policy\",\"harness.schedule.reconcile\"],\"ttlSeconds\":600}");
            assertEquals(200, delIssue.status);
            String delTokenId = CliJson.parseObject(delIssue.body).path("tokenId").asText();

            // 1. Unauthenticated -> 401
            assertEquals(401, request("GET", baseUrl + "/harness/duty/status", null, null, null).status);
            assertEquals(401, request("POST", baseUrl + "/harness/duty/pause-all", null, null, "{}").status);
            assertEquals(401, request("POST", baseUrl + "/harness/duty/policy", null, null, "{}").status);

            // 2. Agent, Worker, Mobile (and Agent WITH delegation token) -> 403 on ALL 5 duty routes!
            String[][] forbiddenCallers = new String[][]{
                    {agentCred.getToken(), null},
                    {agentCred.getToken(), delTokenId},
                    {workerCred.getToken(), null},
                    {mobileToken, null}
            };
            for (String[] caller : forbiddenCallers) {
                String tok = caller[0];
                String del = caller[1];
                assertEquals(403, request("GET", baseUrl + "/harness/duty/status", tok, del, null).status);
                assertEquals(403, request("POST", baseUrl + "/harness/duty/pause-all", tok, del, "{\"reason\":\"spoof\"}").status);
                assertEquals(403, request("POST", baseUrl + "/harness/duty/resume-all", tok, del, "{\"reason\":\"spoof\"}").status);
                assertEquals(403, request("POST", baseUrl + "/harness/duty/policy", tok, del, "{\"globalMaxRunsPerDay\":9999}").status);
                assertEquals(403, request("POST", baseUrl + "/harness/duty/circuit/reset", tok, del, "{\"scheduleId\":\"sched-1\"}").status);
            }

            // 3. Owner -> 200 across all 5 duty routes + storage status
            HttpRes statusRes = request("GET", baseUrl + "/harness/duty/status", ownerToken, null, null);
            assertEquals(200, statusRes.status);
            ObjectNode statusJson = CliJson.parseObject(statusRes.body);
            assertTrue(statusJson.path("ok").asBoolean());
            assertFalse(statusJson.path("globalPaused").asBoolean());

            // Owner updates policy
            HttpRes policyRes = request("POST", baseUrl + "/harness/duty/policy", ownerToken, null,
                    "{\"globalMaxRunsPerDay\":12,\"defaultScheduleMaxRunsPerDay\":4,\"maxConsecutiveFailures\":2}");
            assertEquals(200, policyRes.status);
            ObjectNode policyJson = CliJson.parseObject(policyRes.body);
            assertEquals(12, policyJson.path("policy").path("globalMaxRunsPerDay").asInt());
            assertEquals(4, policyJson.path("policy").path("defaultScheduleMaxRunsPerDay").asInt());
            assertEquals(2, policyJson.path("policy").path("maxConsecutiveFailures").asInt());

            // Create a schedule and activate global kill-switch -> schedule trigger fails closed with GLOBAL_DUTY_PAUSED (409)
            HttpRes createSched = request("POST", baseUrl + "/harness/schedule/create", ownerToken, null,
                    "{\"name\":\"Duty Check\",\"cronExpression\":\"* * * * *\",\"mode\":\"DETECT\",\"enabled\":true}");
            assertEquals(200, createSched.status);
            String schedId = CliJson.parseObject(createSched.body).path("schedule").path("scheduleId").asText();

            HttpRes pauseRes = request("POST", baseUrl + "/harness/duty/pause-all", ownerToken, null,
                    "{\"reason\":\"Emergency freeze\"}");
            assertEquals(200, pauseRes.status);
            assertTrue(CliJson.parseObject(pauseRes.body).path("globalPaused").asBoolean());

            HttpRes blockedTrigger = request("POST", baseUrl + "/harness/schedule/trigger", ownerToken, null,
                    "{\"scheduleId\":\"" + schedId + "\"}");
            assertEquals(409, blockedTrigger.status);
            assertEquals("GLOBAL_DUTY_PAUSED", CliJson.parseObject(blockedTrigger.body).path("errorCode").asText());

            // Resume all -> schedule trigger succeeds again
            HttpRes resumeRes = request("POST", baseUrl + "/harness/duty/resume-all", ownerToken, null,
                    "{\"reason\":\"Clear\"}");
            assertEquals(200, resumeRes.status);
            assertFalse(CliJson.parseObject(resumeRes.body).path("globalPaused").asBoolean());

            HttpRes resumedTrigger = request("POST", baseUrl + "/harness/schedule/trigger", ownerToken, null,
                    "{\"scheduleId\":\"" + schedId + "\"}");
            assertEquals(200, resumedTrigger.status);

            // Reset circuit endpoint returns 200 HEALTHY for owner
            HttpRes resetRes = request("POST", baseUrl + "/harness/duty/circuit/reset", ownerToken, null,
                    "{\"scheduleId\":\"" + schedId + "\",\"reason\":\"Operator verified\"}");
            assertEquals(200, resetRes.status);
            assertEquals("HEALTHY", CliJson.parseObject(resetRes.body).path("circuitStatus").asText());

            // Storage status returns SQLite WAL telemetry
            HttpRes storageRes = request("GET", baseUrl + "/harness/storage/status", ownerToken, null, null);
            assertEquals(200, storageRes.status);
            ObjectNode storageJson = CliJson.parseObject(storageRes.body);
            assertTrue(storageJson.path("sqlite").asBoolean());
            assertEquals("SQLITE", storageJson.path("dialect").asText());
        } finally {
            daemon.close();
        }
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
            conn.setRequestProperty("X-AI4J-Runtime-Session-Id", "sess-a1");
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
