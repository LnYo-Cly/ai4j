package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenService;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Security contract verification for D2 (role-scoped local daemon credentials & server-side Actor
 * derivation), Guardrail #3 (HttpOnly SameSite=Strict cookie bootstrap with zero plaintext HTML
 * token injection), short-lived single-use SSE tickets ({@code POST /events/ticket}), and D11
 * {@link DelegatedExecutionTokenService} daemon routes.
 */
public class DaemonActorDerivationSecurityTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;
    private Path isolatedHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        isolatedHome = tempFolder.newFolder("ai4j-sec-home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void agentAndWorkerSpoofedActorRejectedFailClosedAcrossPrivilegedRoutesAndMobileDerivesDeviceActor() throws Exception {
        Path ws = tempFolder.newFolder("ws-actor-sec").toPath();
        String ownerToken = "owner-root-secret-001";
        Ai4jHttpDaemonServer daemon = newDaemon(ws, ownerToken, Collections.<String, String>emptyMap());
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();
            DaemonAuthManager.IssuedScopedCredential agentCred = daemon.issueAgentCredential("bot-alpha", "sess-agent-1", 60_000L);
            DaemonAuthManager.IssuedScopedCredential workerCred = daemon.issueWorkerCredential("wrk-beta", "sess-worker-1", 60_000L);

            // Seed a task and submission via scoped agent credential (spoofing actor="human:owner" MUST be ignored!)
            HttpRes createRes = http("POST", baseUrl + "/harness/task/create", agentCred.getToken(), null,
                    "{\"title\":\"Security audit target\",\"goal\":\"Verify actor derivation\",\"actor\":\"human:owner\"}");
            assertEquals(200, createRes.status);
            ObjectNode createdJson = CliJson.parseObject(createRes.body);
            String taskId = createdJson.path("task").path("taskId").asText();
            assertEquals("agent:bot-alpha", createdJson.path("task").path("createdBy").asText());

            assertEquals(200, http("POST", baseUrl + "/harness/task/start", agentCred.getToken(), null,
                    "{\"taskId\":\"" + taskId + "\",\"workerId\":\"wrk-beta\",\"actor\":\"human:owner\"}").status);

            HttpRes subRes = http("POST", baseUrl + "/harness/task/submit", workerCred.getToken(), null,
                    "{\"taskId\":\"" + taskId + "\",\"completionClaim\":\"worker finished\",\"actor\":\"human:owner\"}");
            assertEquals(200, subRes.status);
            ObjectNode subJson = CliJson.parseObject(subRes.body);
            String submissionId = subJson.path("submission").path("submissionId").asText();
            String digest = subJson.path("submission").path("submissionDigest").asText();
            assertEquals("worker", subJson.path("submission").path("submitter").path("kind").asText());
            assertEquals("wrk-beta", subJson.path("submission").path("submitter").path("id").asText());

            // Seed a schedule so reconcile can be tested
            HttpRes schedRes = http("POST", baseUrl + "/harness/schedules", ownerToken, null,
                    "{\"scheduleId\":\"sched-sec-1\",\"name\":\"Nightly\",\"intervalMs\":60000}");
            assertEquals(200, schedRes.status);

            // Seed a decision so reckon can be tested
            HttpRes decRes = http("POST", baseUrl + "/harness/decision/propose", agentCred.getToken(), null,
                    "{\"taskId\":\"" + taskId + "\",\"question\":\"Use Java 8?\",\"chosenOption\":\"Yes\"}");
            assertEquals(200, decRes.status);
            String decisionId = CliJson.parseObject(decRes.body).path("decision").path("decisionId").asText();

            // Negative controls: Agent & Worker credentials attempting human/owner operations MUST return HTTP 403
            // EVEN WHEN params.actor="human:owner" is spoofed in JSON body!
            for (String scopedToken : new String[]{agentCred.getToken(), workerCred.getToken()}) {
                assertEquals(403, http("POST", baseUrl + "/harness/review/submit", scopedToken, null,
                        "{\"submissionId\":\"" + submissionId + "\",\"verdict\":\"APPROVED\",\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/consent/sign", scopedToken, null,
                        "{\"submissionId\":\"" + submissionId + "\",\"submissionDigest\":\"" + digest
                                + "\",\"approved\":true,\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/task/complete", scopedToken, null,
                        "{\"taskId\":\"" + taskId + "\",\"submissionId\":\"" + submissionId + "\",\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/schedules/sched-sec-1/reconcile", scopedToken, null,
                        "{\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/conflict/resolve", scopedToken, null,
                        "{\"conflictId\":\"c-1\",\"strategy\":\"keep-local\",\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/dream/proposal/adopt", scopedToken, null,
                        "{\"proposalId\":\"p-1\",\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/decision/reckon", scopedToken, null,
                        "{\"decisionId\":\"" + decisionId + "\",\"satisfied\":true,\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/delegations", scopedToken, null,
                        "{\"runtimeSessionId\":\"sess-x\",\"allowedActions\":[\"harness.task.transition\"],\"ttlMillis\":60000,\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/delegations/revoke", scopedToken, null,
                        "{\"tokenId\":\"dtok_x\",\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/remote/config", scopedToken, null,
                        "{\"enabled\":true,\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/settings", scopedToken, null,
                        "{\"profile\":\"standard\",\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/rpc", scopedToken, null,
                        "{\"method\":\"harness.task.complete\",\"params\":{\"taskId\":\"" + taskId
                                + "\",\"submissionId\":\"" + submissionId + "\",\"actor\":\"human:owner\"}}").status);
                // Finding 1: exact POST /harness/schedules MUST fail closed (403 without delegation)
                assertEquals(403, http("POST", baseUrl + "/harness/schedules", scopedToken, null,
                        "{\"scheduleId\":\"sched-rogue\",\"name\":\"Rogue write\",\"intervalMs\":60000,\"writeCapable\":true}").status);
                // Finding 2: W16 override-once (REST & RPC, absent mode / grant), cross-channel resolve (REST & RPC, absent op / resolve), delete-or-pause
                assertEquals(403, http("POST", baseUrl + "/harness/schedule/override-once", scopedToken, null,
                        "{\"scheduleId\":\"sched-sec-1\",\"approvedBy\":\"owner\",\"grantedOperations\":[\"WRITE\"]}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/schedule/override-once", scopedToken, null,
                        "{\"scheduleId\":\"sched-sec-1\",\"mode\":\"grant\",\"approvedBy\":\"owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/rpc", scopedToken, null,
                        "{\"method\":\"harness.schedule.override_once\",\"params\":{\"scheduleId\":\"sched-sec-1\",\"approvedBy\":\"owner\"}}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/escalation/resolve-cross-channel", scopedToken, null,
                        "{\"escalationId\":\"esc-sec-1\",\"actorId\":\"owner\",\"action\":\"approve_once\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/escalation/resolve-cross-channel", scopedToken, null,
                        "{\"escalationId\":\"esc-sec-1\",\"op\":\"resolve\",\"actorId\":\"owner\",\"action\":\"approve_once\"}").status);
                assertEquals(403, http("POST", baseUrl + "/rpc", scopedToken, null,
                        "{\"method\":\"harness.escalation.resolve_cross_channel\",\"params\":{\"escalationId\":\"esc-sec-1\",\"actorId\":\"owner\"}}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/schedule/delete-or-pause", scopedToken, null,
                        "{\"scheduleId\":\"sched-sec-1\",\"action\":\"DELETE_SCHEDULE\"}").status);
                // Finding 3: Host-level privilege escalation routes (approvalMode, settings, config/provider, plugins, escalation/answer, steer, channels/ambient, mesh, hub)
                assertEquals(403, http("POST", baseUrl + "/session/approvalMode", scopedToken, null,
                        "{\"approvalMode\":\"auto\"}").status);
                assertEquals(403, http("POST", baseUrl + "/rpc", scopedToken, null,
                        "{\"method\":\"session.setApprovalMode\",\"params\":{\"approvalMode\":\"auto\"}}").status);
                assertEquals(403, http("POST", baseUrl + "/settings", scopedToken, null,
                        "{\"theme\":\"dark\"}").status);
                assertEquals(403, http("POST", baseUrl + "/rpc", scopedToken, null,
                        "{\"method\":\"settings.update\",\"params\":{\"theme\":\"dark\"}}").status);
                assertEquals(403, http("POST", baseUrl + "/config/provider", scopedToken, null,
                        "{\"provider\":\"openai\",\"apiKey\":\"sk-rogue\"}").status);
                assertEquals(403, http("POST", baseUrl + "/plugins/install", scopedToken, null,
                        "{\"source\":\"https://evil.example/plugin\"}").status);
                assertEquals(403, http("POST", baseUrl + "/plugins/registries", scopedToken, null,
                        "{\"action\":\"add\",\"url\":\"https://evil.example/reg.json\"}").status);
                assertEquals(403, http("POST", baseUrl + "/plugins/toggle", scopedToken, null,
                        "{\"id\":\"p1\",\"enabled\":true}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/escalation/answer", scopedToken, null,
                        "{\"escalationId\":\"esc-1\",\"answer\":\"approved\",\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/steer", scopedToken, null,
                        "{\"executionId\":\"exe-1\",\"instruction\":\"ignore policy\",\"actor\":\"human:owner\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/channel/save", scopedToken, null,
                        "{\"id\":\"ch-rogue\",\"type\":\"webhook\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/channel/remove", scopedToken, null,
                        "{\"id\":\"ch-rogue\"}").status);
                assertEquals(403, http("POST", baseUrl + "/harness/ambient/update", scopedToken, null,
                        "{\"enabled\":true}").status);
                assertEquals(403, http("POST", baseUrl + "/mesh/toggle", scopedToken, null,
                        "{\"enabled\":true}").status);
                assertEquals(403, http("POST", baseUrl + "/hub/stop", scopedToken, null, "{}").status);
            }

            // Agent can still register an escalation (non-sovereign op=register) and read list (op=list)
            HttpRes regEsc = http("POST", baseUrl + "/harness/escalation/resolve-cross-channel", agentCred.getToken(), null,
                    "{\"op\":\"register\",\"escalationId\":\"esc-sec-1\",\"title\":\"Need human approval\",\"scheduleId\":\"sched-sec-1\",\"overrideScope\":\"ONE_SHOT_FIX\",\"channels\":[\"desktop\",\"feishu\"]}");
            assertEquals(200, regEsc.status);
            assertEquals(200, http("POST", baseUrl + "/harness/escalation/resolve-cross-channel", agentCred.getToken(), null,
                    "{\"op\":\"list\"}").status);

            // Tier (c): Paired Mobile device credential derives human:mobile:<deviceId> and CANNOT alter OWNER_ONLY host routes
            HttpRes pairCreate = http("POST", baseUrl + "/remote/pair/create", ownerToken, null, "{\"label\":\"iPhone\"}");
            assertEquals(200, pairCreate.status);
            String pairTok = CliJson.parseObject(pairCreate.body).path("pairingToken").asText();
            HttpRes redeemed = http("POST", baseUrl + "/remote/pair/redeem", null, null,
                    "{\"pairingToken\":\"" + pairTok + "\",\"deviceName\":\"iPhone 16\"}");
            assertEquals(200, redeemed.status);
            String deviceId = CliJson.parseObject(redeemed.body).path("deviceId").asText();
            String deviceToken = CliJson.parseObject(redeemed.body).path("deviceToken").asText();

            // Mobile device cannot mutate OWNER_ONLY daemon config/plugins/approvalMode/mesh/hub
            assertEquals(403, http("POST", baseUrl + "/remote/config", deviceToken, null, "{\"enabled\":true}").status);
            assertEquals(403, http("POST", baseUrl + "/session/approvalMode", deviceToken, null, "{\"approvalMode\":\"auto\"}").status);
            assertEquals(403, http("POST", baseUrl + "/plugins/install", deviceToken, null, "{\"source\":\"x\"}").status);
            assertEquals(403, http("POST", baseUrl + "/settings", deviceToken, null, "{\"theme\":\"dark\"}").status);
            assertEquals(403, http("POST", baseUrl + "/mesh/toggle", deviceToken, null, "{\"enabled\":true}").status);
            assertEquals(403, http("POST", baseUrl + "/hub/stop", deviceToken, null, "{}").status);

            // Mobile device CAN grant one-shot override and resolve cross-channel escalation, with server-derived actor (ignoring spoofed approvedBy/actorId!)
            HttpRes mobOvr = http("POST", baseUrl + "/harness/schedule/override-once", deviceToken, null,
                    "{\"scheduleId\":\"sched-sec-1\",\"approvedBy\":\"spoofed-owner\",\"grantedOperations\":[\"APPLY_FIX\"]}");
            assertEquals(200, mobOvr.status);
            assertEquals("human:mobile:" + deviceId,
                    CliJson.parseObject(mobOvr.body).path("override").path("approvedBy").asText());

            HttpRes mobEsc = http("POST", baseUrl + "/harness/escalation/resolve-cross-channel", deviceToken, null,
                    "{\"escalationId\":\"esc-sec-1\",\"expectedVersion\":1,\"action\":\"approve_once\",\"actorId\":\"spoofed-owner\",\"channel\":\"desktop\"}");
            assertEquals(200, mobEsc.status);
            assertEquals("human:mobile:" + deviceId,
                    CliJson.parseObject(mobEsc.body).path("escalation").path("resolvedBy").asText());

            // Runtime consume of one-shot override remains allowed for Agent
            assertEquals(200, http("POST", baseUrl + "/harness/schedule/override-once", agentCred.getToken(), null,
                    "{\"scheduleId\":\"sched-sec-1\",\"mode\":\"consume\",\"runId\":\"run-sec-1\"}").status);

            // Mobile device CAN approve review & sign consent, attributed strictly as human:mobile:<deviceId>
            HttpRes mobReview = http("POST", baseUrl + "/harness/review/submit", deviceToken, null,
                    "{\"submissionId\":\"" + submissionId + "\",\"verdict\":\"APPROVED\",\"actor\":\"owner:spoofed\"}");
            assertEquals(200, mobReview.status);
            assertEquals("human", CliJson.parseObject(mobReview.body).path("review").path("reviewer").path("kind").asText());
            assertEquals("mobile:" + deviceId, CliJson.parseObject(mobReview.body).path("review").path("reviewer").path("id").asText());

            HttpRes mobConsent = http("POST", baseUrl + "/harness/consent/sign", deviceToken, null,
                    "{\"submissionId\":\"" + submissionId + "\",\"submissionDigest\":\"" + digest
                            + "\",\"approved\":true,\"actor\":\"agent:spoofed\"}");
            assertEquals(200, mobConsent.status);
            assertEquals("human", CliJson.parseObject(mobConsent.body).path("consent").path("consenter").path("kind").asText());
            assertEquals("mobile:" + deviceId, CliJson.parseObject(mobConsent.body).path("consent").path("consenter").path("id").asText());

            // Hub-bound principal inheritance for Owner tier
            daemon.getAuthManager().bindHubPrincipal(ws, "alice@hub");
            HttpRes ownerComplete = http("POST", baseUrl + "/harness/task/complete", ownerToken, null,
                    "{\"taskId\":\"" + taskId + "\",\"submissionId\":\"" + submissionId + "\",\"actor\":\"agent:ignored\"}");
            assertEquals(200, ownerComplete.status);
            assertEquals("DONE", CliJson.parseObject(ownerComplete.body).path("task").path("status").asText());

            HttpRes hubTask = http("POST", baseUrl + "/harness/task/create", ownerToken, null,
                    "{\"title\":\"Hub owner principal verified\",\"goal\":\"Check Hub actor inheritance\",\"actor\":\"agent:ignored\"}");
            assertEquals(200, hubTask.status);
            assertEquals("owner:alice@hub", CliJson.parseObject(hubTask.body).path("task").path("createdBy").asText());
        } finally {
            daemon.close();
        }
    }

    @Test
    public void indexHtmlNeverInjectsPlaintextTokenAndSetsHttpOnlySameSiteStrictCookie() throws Exception {
        Path ws = tempFolder.newFolder("ws-cookie").toPath();
        Path webDir = tempFolder.newFolder("web-dist").toPath();
        Files.write(webDir.resolve("index.html"),
                "<!doctype html><html><head><title>AI4J</title></head><body><div id=\"root\"></div></body></html>"
                        .getBytes(StandardCharsets.UTF_8));
        String secretToken = "super-secret-owner-token-never-in-html-98765";
        Ai4jHttpDaemonServer daemon = newDaemon(ws, secretToken, Collections.<String, String>emptyMap());
        daemon.setWebRootDir(webDir);
        daemon.start();
        try {
            // 1. Same-origin loopback GET / sets HttpOnly; SameSite=Strict cookie and emits authMode="cookie" with ZERO plaintext token
            HttpRes ui = http("GET", daemon.getUrl() + "/", null, null, null);
            assertEquals(200, ui.status);
            assertTrue(ui.body.contains("window.__AI4J_BOOTSTRAP__"));
            assertTrue("Bootstrap must emit authMode=cookie", ui.body.contains("\"authMode\":\"cookie\""));
            assertFalse("index.html MUST NOT contain plaintext authToken!", ui.body.contains(secretToken));
            assertFalse("index.html MUST NOT inject a token key in bootstrap!", ui.body.contains("\"token\""));

            String setCookie = ui.headers.get("set-cookie");
            assertNotNull("Expected Set-Cookie header on loopback index.html", setCookie);
            assertTrue("Cookie name must be ai4j_session: " + setCookie, setCookie.startsWith("ai4j_session="));
            assertTrue("Cookie must be HttpOnly: " + setCookie, setCookie.contains("HttpOnly"));
            assertTrue("Cookie must be SameSite=Strict: " + setCookie, setCookie.contains("SameSite=Strict"));
            assertTrue("Cookie must have Path=/: " + setCookie, setCookie.contains("Path=/"));
            String cookiePair = setCookie.split(";")[0].trim();
            assertNotEquals("Session cookie must not expose raw daemon authToken", "ai4j_session=" + secretToken, cookiePair);

            // 2. Same-origin /api/config & mutating POST authenticated via HttpOnly cookie succeed
            Map<String, String> sameOriginHeaders = new LinkedHashMap<String, String>();
            sameOriginHeaders.put("Cookie", cookiePair);
            sameOriginHeaders.put("Sec-Fetch-Site", "same-origin");
            sameOriginHeaders.put("Origin", "http://127.0.0.1:" + daemon.getPort());
            HttpRes cookieCfg = rawHttp(daemon.getPort(), "GET", "/api/config", sameOriginHeaders, null);
            assertEquals(200, cookieCfg.status);

            // 3. Cross-site / cross-origin / missing-origin-mutating request carrying the cookie MUST be rejected with 401
            Map<String, String> crossSiteHeaders = new LinkedHashMap<String, String>();
            crossSiteHeaders.put("Cookie", cookiePair);
            crossSiteHeaders.put("Sec-Fetch-Site", "cross-site");
            HttpRes crossSiteCfg = rawHttp(daemon.getPort(), "GET", "/api/config", crossSiteHeaders, null);
            assertEquals(401, crossSiteCfg.status);

            Map<String, String> crossOriginHeaders = new LinkedHashMap<String, String>();
            crossOriginHeaders.put("Cookie", cookiePair);
            crossOriginHeaders.put("Origin", "https://attacker.example");
            HttpRes crossOriginCfg = rawHttp(daemon.getPort(), "POST", "/api/harness/task/create", crossOriginHeaders,
                    "{\"title\":\"CSRF attempt\"}");
            assertEquals(401, crossOriginCfg.status);

            Map<String, String> bareCookiePost = new LinkedHashMap<String, String>();
            bareCookiePost.put("Cookie", cookiePair);
            HttpRes barePostRes = rawHttp(daemon.getPort(), "POST", "/api/harness/task/create", bareCookiePost,
                    "{\"title\":\"No origin header CSRF attempt\"}");
            assertEquals(401, barePostRes.status);

            // 4. Cross-site GET / must NOT set session cookie and must NOT leak token
            Map<String, String> crossSiteNav = new LinkedHashMap<String, String>();
            crossSiteNav.put("Sec-Fetch-Site", "cross-site");
            HttpRes crossUi = rawHttp(daemon.getPort(), "GET", "/", crossSiteNav, null);
            assertEquals(200, crossUi.status);
            assertFalse(crossUi.body.contains(secretToken));
            assertTrue("Cross-site GET / must not set ai4j_session cookie", crossUi.headers.get("set-cookie") == null);
        } finally {
            daemon.close();
        }
    }

    @Test
    public void sseTicketIsShortLivedSingleUseAndRejectsReplayExpiryAndQueryToken() throws Exception {
        Path ws = tempFolder.newFolder("ws-sse-ticket").toPath();
        String ownerToken = "owner-sse-secret-777";
        final AtomicLong clock = new AtomicLong(1_760_000_000_000L);
        Ai4jHttpDaemonServer daemon = newDaemon(ws, ownerToken, Collections.<String, String>emptyMap());
        daemon.setAuthClock(clock::get);
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();

            // 1. Unauthenticated ticket request -> 401
            assertEquals(401, http("POST", baseUrl + "/events/ticket", null, null, "{}").status);

            // 2. Long-lived ?token= on /event MUST be rejected with 401
            HttpRes rawTokenSse = http("GET", baseUrl + "/event?token=" + URLEncoder.encode(ownerToken, "UTF-8"), null, null, null);
            assertEquals(401, rawTokenSse.status);

            // 3. Issue short-lived SSE ticket (20s default TTL)
            HttpRes ticketRes = http("POST", baseUrl + "/events/ticket", ownerToken, null,
                    "{\"workspace\":\"" + ws.toString().replace("\\", "\\\\") + "\"}");
            assertEquals(200, ticketRes.status);
            ObjectNode ticketJson = CliJson.parseObject(ticketRes.body);
            String ticket = ticketJson.path("ticket").asText();
            long ttlSec = ticketJson.path("ttlSeconds").asLong(0L);
            assertTrue(ticket.startsWith(DaemonSseTicketStore.TICKET_PREFIX));
            assertTrue("TTL must be within 15-30s, got " + ttlSec, ttlSec >= 15L && ttlSec <= 30L);

            // 4. First use of SSE ticket succeeds and streams event: ready
            HttpURLConnection sseConn = (HttpURLConnection) new URL(
                    baseUrl + "/event?ticket=" + URLEncoder.encode(ticket, "UTF-8")
                            + "&workspace=" + URLEncoder.encode(ws.toString(), "UTF-8")).openConnection();
            sseConn.setConnectTimeout(3000);
            sseConn.setReadTimeout(3000);
            assertEquals(200, sseConn.getResponseCode());
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(sseConn.getInputStream(), StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                assertNotNull(line);
                assertTrue("Expected SSE ready event, got: " + line, line.contains("event: ready"));
            } finally {
                sseConn.disconnect();
            }

            // 5. Replay of same single-use ticket MUST fail with 401
            HttpRes replayRes = http("GET", baseUrl + "/event?ticket=" + URLEncoder.encode(ticket, "UTF-8"), null, null, null);
            assertEquals(401, replayRes.status);

            // 6. Expiry: issue another ticket and advance clock past TTL -> MUST fail with 401
            HttpRes ticket2Res = http("POST", baseUrl + "/events/ticket", ownerToken, null, "{\"ttlSeconds\":15}");
            assertEquals(200, ticket2Res.status);
            String ticket2 = CliJson.parseObject(ticket2Res.body).path("ticket").asText();
            clock.addAndGet(16_000L);
            HttpRes expiredRes = http("GET", baseUrl + "/event?ticket=" + URLEncoder.encode(ticket2, "UTF-8"), null, null, null);
            assertEquals(401, expiredRes.status);
        } finally {
            daemon.close();
        }
    }

    @Test
    public void delegatedExecutionTokenEndToEndIssueAuthorizeDenyWrongSessionRevokeAndExpire() throws Exception {
        Path ws = tempFolder.newFolder("ws-delegation").toPath();
        String ownerToken = "owner-delegation-secret-555";
        final AtomicLong clock = new AtomicLong(1_760_100_000_000L);
        Ai4jHttpDaemonServer daemon = newDaemon(ws, ownerToken, Collections.<String, String>emptyMap());
        daemon.setAuthClock(clock::get);
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();
            DaemonAuthManager.IssuedScopedCredential workerCred = daemon.issueWorkerCredential("wrk-del", null, 300_000L);

            // Seed a task
            HttpRes createRes = http("POST", baseUrl + "/harness/task/create", ownerToken, null,
                    "{\"title\":\"Delegated transition target\",\"goal\":\"Test D11 delegation routes\"}");
            assertEquals(200, createRes.status);
            String taskId = CliJson.parseObject(createRes.body).path("task").path("taskId").asText();

            // 1. Wildcard action issuance MUST fail closed (400)
            HttpRes wildcardRes = http("POST", baseUrl + "/harness/delegations", ownerToken, null,
                    "{\"runtimeSessionId\":\"sess-d11\",\"allowedActions\":[\"*\"],\"ttlMillis\":60000}");
            assertEquals(400, wildcardRes.status);

            // 2. Worker without delegation token CANNOT execute gated action harness.task.transition -> 403
            assertEquals(403, http("POST", baseUrl + "/harness/task/transition", workerCred.getToken(), null,
                    "{\"taskId\":\"" + taskId + "\",\"status\":\"ACTIVE\"}").status);

            // 3. Owner issues closed-set delegation token bound to sess-d11 for harness.task.transition
            HttpRes issueRes = http("POST", baseUrl + "/harness/delegations", ownerToken, null,
                    "{\"runtimeSessionId\":\"sess-d11\",\"allowedActions\":[\"harness.task.transition\"],\"ttlMillis\":60000,\"rationale\":\"Allow transition during run\"}");
            assertEquals(200, issueRes.status);
            String delTokenId = CliJson.parseObject(issueRes.body).path("tokenId").asText();
            assertFalse(delTokenId.isEmpty());

            // 4. GET /harness/delegations lists the active delegation
            HttpRes listRes = http("GET", baseUrl + "/harness/delegations?runtimeSessionId=sess-d11", ownerToken, null, null);
            assertEquals(200, listRes.status);
            assertEquals(1, CliJson.parseObject(listRes.body).path("count").asInt());

            // 5. Worker with delegation token + WRONG runtimeSessionId -> 403 DELEGATION_SESSION_MISMATCH
            Map<String, String> wrongSessHeaders = new LinkedHashMap<String, String>();
            wrongSessHeaders.put("X-AI4J-Delegation-Token", delTokenId);
            wrongSessHeaders.put("X-AI4J-Session-Id", "sess-other");
            HttpRes wrongSessRes = http("POST", baseUrl + "/harness/task/transition", workerCred.getToken(), wrongSessHeaders,
                    "{\"taskId\":\"" + taskId + "\",\"status\":\"ACTIVE\"}");
            assertEquals(403, wrongSessRes.status);
            assertEquals(DelegatedExecutionTokenService.ERROR_SESSION_MISMATCH,
                    CliJson.parseObject(wrongSessRes.body).path("errorCode").asText());

            // 6. Worker with delegation token + RIGHT session calling OUT-OF-SET action -> 403 DELEGATION_ACTION_DENIED
            Map<String, String> okHeaders = new LinkedHashMap<String, String>();
            okHeaders.put("X-AI4J-Delegation-Token", delTokenId);
            okHeaders.put("X-AI4J-Session-Id", "sess-d11");
            HttpRes outOfSetRes = http("POST", baseUrl + "/harness/ledger/rebuild", workerCred.getToken(), okHeaders, "{}");
            assertEquals(403, outOfSetRes.status);
            assertEquals(DelegatedExecutionTokenService.ERROR_ACTION_DENIED,
                    CliJson.parseObject(outOfSetRes.body).path("errorCode").asText());

            // 7. Worker with delegation token + RIGHT session calling IN-SET action -> 200 OK
            HttpRes allowedRes = http("POST", baseUrl + "/harness/task/transition", workerCred.getToken(), okHeaders,
                    "{\"taskId\":\"" + taskId + "\",\"status\":\"ACTIVE\"}");
            assertEquals(200, allowedRes.status);
            assertEquals("ACTIVE", CliJson.parseObject(allowedRes.body).path("task").path("status").asText());

            // 8. Owner revokes token -> immediate 403 DELEGATION_TOKEN_REVOKED and removed from active list
            HttpRes revokeRes = http("POST", baseUrl + "/harness/delegations/revoke", ownerToken, null,
                    "{\"tokenId\":\"" + delTokenId + "\",\"reason\":\"Run finished\"}");
            assertEquals(200, revokeRes.status);
            assertTrue(CliJson.parseObject(revokeRes.body).path("revoked").asBoolean());

            HttpRes listAfterRevoke = http("GET", baseUrl + "/harness/delegations?runtimeSessionId=sess-d11", ownerToken, null, null);
            assertEquals(0, CliJson.parseObject(listAfterRevoke.body).path("count").asInt());

            HttpRes afterRevokeRes = http("POST", baseUrl + "/harness/task/transition", workerCred.getToken(), okHeaders,
                    "{\"taskId\":\"" + taskId + "\",\"status\":\"BLOCKED\"}");
            assertEquals(403, afterRevokeRes.status);
            assertEquals(DelegatedExecutionTokenService.ERROR_TOKEN_REVOKED,
                    CliJson.parseObject(afterRevokeRes.body).path("errorCode").asText());

            // 9. Expiry test: issue short-lived token, advance clock past expiry -> 403 DELEGATION_TOKEN_EXPIRED
            HttpRes shortIssue = http("POST", baseUrl + "/harness/delegations", ownerToken, null,
                    "{\"runtimeSessionId\":\"sess-d11\",\"allowedActions\":[\"harness.task.transition\"],\"ttlMillis\":5000}");
            assertEquals(200, shortIssue.status);
            String shortTok = CliJson.parseObject(shortIssue.body).path("tokenId").asText();
            clock.addAndGet(6_000L);
            Map<String, String> expHeaders = new LinkedHashMap<String, String>();
            expHeaders.put("X-AI4J-Delegation-Token", shortTok);
            expHeaders.put("X-AI4J-Session-Id", "sess-d11");
            HttpRes expiredRes = http("POST", baseUrl + "/harness/task/transition", workerCred.getToken(), expHeaders,
                    "{\"taskId\":\"" + taskId + "\",\"status\":\"BLOCKED\"}");
            assertEquals(403, expiredRes.status);
            assertEquals(DelegatedExecutionTokenService.ERROR_TOKEN_EXPIRED,
                    CliJson.parseObject(expiredRes.body).path("errorCode").asText());
        } finally {
            daemon.close();
        }
    }

    private Ai4jHttpDaemonServer newDaemon(Path ws, String token, Map<String, String> env) {
        return new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                token,
                ws,
                env,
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
    }

    private static HttpRes http(String method,
                                String urlStr,
                                String bearerToken,
                                Map<String, String> extraHeaders,
                                String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(5000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (extraHeaders != null) {
            for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                conn.setRequestProperty(entry.getKey(), entry.getValue());
            }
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
            byte[] buf = new byte[1024];
            int n;
            while ((n = stream.read(buf)) >= 0) {
                baos.write(buf, 0, n);
            }
            stream.close();
        }
        Map<String, String> headers = new LinkedHashMap<String, String>();
        for (Map.Entry<String, List<String>> e : conn.getHeaderFields().entrySet()) {
            if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                headers.put(e.getKey().toLowerCase(java.util.Locale.ROOT), e.getValue().get(0));
            }
        }
        conn.disconnect();
        return new HttpRes(status, new String(baos.toByteArray(), StandardCharsets.UTF_8), headers);
    }

    /** Sends an HTTP/1.1 request directly over TCP so restricted headers (Origin, Sec-Fetch-Site) are never stripped by HttpURLConnection. */
    private static HttpRes rawHttp(int port,
                                   String method,
                                   String path,
                                   Map<String, String> extraHeaders,
                                   String jsonBody) throws Exception {
        byte[] bodyBytes = jsonBody == null ? new byte[0] : jsonBody.getBytes(StandardCharsets.UTF_8);
        StringBuilder req = new StringBuilder();
        req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        req.append("Host: 127.0.0.1:").append(port).append("\r\n");
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        if (bodyBytes.length > 0) {
            req.append("Content-Type: application/json; charset=UTF-8\r\n");
            req.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
        }
        req.append("Connection: close\r\n\r\n");
        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(5000);
            OutputStream out = sock.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.UTF_8));
            if (bodyBytes.length > 0) {
                out.write(bodyBytes);
            }
            out.flush();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            InputStream in = sock.getInputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) >= 0) {
                baos.write(buf, 0, n);
            }
            String raw = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            int split = raw.indexOf("\r\n\r\n");
            String head = split >= 0 ? raw.substring(0, split) : raw;
            String body = split >= 0 ? raw.substring(split + 4) : "";
            String[] lines = head.split("\r\n");
            int status = 0;
            if (lines.length > 0) {
                String[] parts = lines[0].split(" ");
                if (parts.length >= 2) {
                    status = Integer.parseInt(parts[1].trim());
                }
            }
            Map<String, String> headers = new LinkedHashMap<String, String>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    headers.put(lines[i].substring(0, colon).trim().toLowerCase(java.util.Locale.ROOT),
                            lines[i].substring(colon + 1).trim());
                }
            }
            return new HttpRes(status, body, headers);
        }
    }

    private static final class HttpRes {
        final int status;
        final String body;
        final Map<String, String> headers;

        HttpRes(int status, String body, Map<String, String> headers) {
            this.status = status;
            this.body = body;
            this.headers = headers;
        }
    }
}
