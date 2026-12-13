package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService;
import io.github.lnyocly.ai4j.ambient.duty.DutyGuardrailPolicy;
import io.github.lnyocly.ai4j.ambient.duty.DutyUsageLedger;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunStatus;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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

    @Test
    public void f01FailedDoAnythingTickRunsRecordOnceAndTripCircuitOpen() throws Exception {
        Path ws = tempFolder.newFolder("ws-duty-f01").toPath();
        Path ambientCfg = tempFolder.newFile("ambient-f01.json").toPath();
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "sess-f01", () -> "agent:ceo", null);
             HarnessAmbientDaemon ambient = new HarnessAmbientDaemon(ws, ambientCfg, cp, null, null)) {
            DutyCircuitBreakerService duty = ambient.getDutyCircuitBreaker();
            DutyGuardrailPolicy policy = duty.getPolicy();
            policy.setMaxConsecutiveFailures(3);
            policy.setDefaultScheduleMaxRunsPerDay(10);
            policy.setGlobalMaxRunsPerDay(20);
            policy.setZoneId("UTC");
            duty.updatePolicy(policy, "owner:f01", Instant.parse("2026-12-13T09:00:00Z"));

            final AtomicInteger calls = new AtomicInteger(0);
            ambient.setDoAnythingScheduleRunner(new DoAnythingScheduleRunner(
                    ws,
                    cp.getDecisionsRuntime().getCredentialStore(),
                    new DoAnythingScheduleRunner.CommandExecutor() {
                        @Override
                        public DoAnythingScheduleRunner.CommandOutcome execute(List<String> command,
                                                                               Path workDir,
                                                                               Map<String, String> extraEnv,
                                                                               int timeoutSeconds) {
                            calls.incrementAndGet();
                            return new DoAnythingScheduleRunner.CommandOutcome(2, "da assertion failed", false);
                        }
                    },
                    "da"
            ));

            ObjectNode sched = CliJson.newObject();
            sched.put("name", "Order Check RPA");
            sched.put("cronExpression", "* * * * *");
            sched.put("actionType", "do-anything");
            sched.put("daTarget", "cases/order.yaml");
            sched.put("daGenerateReport", false);
            @SuppressWarnings("unchecked")
            String schedId = String.valueOf(((Map<String, Object>) cp.createSchedule(sched).get("schedule")).get("scheduleId"));

            Instant t0 = ZonedDateTime.of(2026, 12, 13, 14, 0, 0, 0, ZoneOffset.UTC).toInstant();
            String day = "2026-12-13";
            for (int i = 1; i <= 3; i++) {
                ambient.runTickAt(t0.plusSeconds(60L * (i - 1)), false);
                assertEquals("Executor count on tick " + i, i, calls.get());
                assertEquals("Daily runs must not double-count on tick " + i,
                        i, duty.getLedger().getScheduleUsage(day, schedId).getRuns());
                DutyUsageLedger.ScheduleCircuitState cs = duty.getLedger().getCircuitState(schedId);
                assertEquals("consecutiveFailures must increment monotonically on tick " + i,
                        i, cs.getConsecutiveFailures());
                assertEquals("Failed RPA run must never record spurious success", 0L, cs.getTotalSuccesses());
                assertEquals(i < 3 ? DutyUsageLedger.ScheduleCircuitStatus.HEALTHY
                        : DutyUsageLedger.ScheduleCircuitStatus.PAUSED_CIRCUIT_OPEN, cs.getStatus());
            }

            // 4th tick is blocked fail-closed by PAUSED_CIRCUIT_OPEN
            Map<String, Object> blockedTick = ambient.runTickAt(t0.plusSeconds(180), false);
            assertEquals(3, calls.get());
            assertEquals(Integer.valueOf(0), blockedTick.get("schedulesTriggered"));
            assertTrue(String.valueOf(blockedTick.get("summary")).contains(DutyCircuitBreakerService.CODE_PAUSED_CIRCUIT_OPEN));
            assertEquals(3, duty.getLedger().getScheduleUsage(day, schedId).getRuns());
        }
    }

    @Test
    public void f02TriggerScheduleNowCountsDailyRunsBlocksAtCapAndTripsCircuitBreaker() throws Exception {
        // Part A: HTTP /harness/schedule/trigger increments dailyRuns and blocks at cap (409 BUDGET_EXCEEDED)
        Path ws = tempFolder.newFolder("ws-duty-f02-http").toPath();
        Path daemonFile = tempFolder.newFolder("daemon-duty-f02").toPath().resolve("daemon.json");
        String ownerToken = "owner-duty-f02-secret";
        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, ownerToken, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();
            assertEquals(200, request("POST", baseUrl + "/harness/duty/policy", ownerToken, null,
                    "{\"globalMaxRunsPerDay\":10,\"defaultScheduleMaxRunsPerDay\":2,\"maxConsecutiveFailures\":2}").status);
            HttpRes createRes = request("POST", baseUrl + "/harness/schedule/create", ownerToken, null,
                    "{\"name\":\"Manual Cap Watch\",\"cronExpression\":\"interval:3600\",\"mode\":\"DETECT\",\"enabled\":true}");
            assertEquals(200, createRes.status);
            String schedId = CliJson.parseObject(createRes.body).path("schedule").path("scheduleId").asText();

            assertEquals(200, request("POST", baseUrl + "/harness/schedule/trigger", ownerToken, null,
                    "{\"scheduleId\":\"" + schedId + "\"}").status);
            assertEquals(1, CliJson.parseObject(request("GET", baseUrl + "/harness/duty/status", ownerToken, null, null).body)
                    .path("globalUsageToday").path("runs").asInt());

            assertEquals(200, request("POST", baseUrl + "/harness/schedule/trigger", ownerToken, null,
                    "{\"scheduleId\":\"" + schedId + "\"}").status);
            assertEquals(2, CliJson.parseObject(request("GET", baseUrl + "/harness/duty/status", ownerToken, null, null).body)
                    .path("globalUsageToday").path("runs").asInt());

            // 3rd manual trigger MUST be hard-blocked by BUDGET_EXCEEDED (409)
            HttpRes capBlocked = request("POST", baseUrl + "/harness/schedule/trigger", ownerToken, null,
                    "{\"scheduleId\":\"" + schedId + "\"}");
            assertEquals(409, capBlocked.status);
            assertEquals(DutyCircuitBreakerService.CODE_BUDGET_EXCEEDED,
                    CliJson.parseObject(capBlocked.body).path("errorCode").asText());
            assertEquals(2, CliJson.parseObject(request("GET", baseUrl + "/harness/duty/status", ownerToken, null, null).body)
                    .path("globalUsageToday").path("runs").asInt());
        } finally {
            daemon.close();
        }

        // Part B: triggerScheduleNow on failing do-anything schedule records failures 1x and trips PAUSED_CIRCUIT_OPEN
        Path wsCb = tempFolder.newFolder("ws-duty-f02-cb").toPath();
        Path ambientCfg = tempFolder.newFile("ambient-f02-cb.json").toPath();
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(wsCb, () -> "sess-f02-cb", () -> "agent:ceo", null);
             HarnessAmbientDaemon ambient = new HarnessAmbientDaemon(wsCb, ambientCfg, cp, null, null)) {
            DutyCircuitBreakerService duty = ambient.getDutyCircuitBreaker();
            DutyGuardrailPolicy policy = duty.getPolicy();
            policy.setMaxConsecutiveFailures(2);
            policy.setDefaultScheduleMaxRunsPerDay(10);
            policy.setGlobalMaxRunsPerDay(20);
            policy.setZoneId("UTC");
            duty.updatePolicy(policy, "owner:f02", Instant.parse("2026-12-13T09:00:00Z"));

            final AtomicInteger failCalls = new AtomicInteger(0);
            ambient.setDoAnythingScheduleRunner(new DoAnythingScheduleRunner(
                    wsCb,
                    cp.getDecisionsRuntime().getCredentialStore(),
                    new DoAnythingScheduleRunner.CommandExecutor() {
                        @Override
                        public DoAnythingScheduleRunner.CommandOutcome execute(List<String> command,
                                                                               Path workDir,
                                                                               Map<String, String> extraEnv,
                                                                               int timeoutSeconds) {
                            failCalls.incrementAndGet();
                            return new DoAnythingScheduleRunner.CommandOutcome(1, "manual trigger fail", false);
                        }
                    },
                    "da"
            ));

            ObjectNode sched = CliJson.newObject();
            sched.put("name", "Manual Fail RPA");
            sched.put("actionType", "do-anything");
            sched.put("daTarget", "cases/manual-fail.yaml");
            sched.put("daGenerateReport", false);
            @SuppressWarnings("unchecked")
            String schedId = String.valueOf(((Map<String, Object>) cp.createSchedule(sched).get("schedule")).get("scheduleId"));

            Instant t0 = ZonedDateTime.of(2026, 12, 13, 15, 0, 0, 0, ZoneOffset.UTC).toInstant();
            ObjectNode trig = CliJson.newObject();
            trig.put("scheduleId", schedId);

            ScheduleRunRecord run1 = (ScheduleRunRecord) ambient.triggerScheduleAt(trig, t0).get("run");
            assertEquals(ScheduleRunStatus.FAILED, run1.getStatus());
            assertEquals(1, failCalls.get());
            assertEquals(1, duty.getLedger().getScheduleUsage("2026-12-13", schedId).getRuns());
            assertEquals(1, duty.getLedger().getCircuitState(schedId).getConsecutiveFailures());
            assertEquals(DutyUsageLedger.ScheduleCircuitStatus.HEALTHY, duty.getLedger().getCircuitState(schedId).getStatus());

            ScheduleRunRecord run2 = (ScheduleRunRecord) ambient.triggerScheduleAt(trig, t0.plusSeconds(5)).get("run");
            assertEquals(ScheduleRunStatus.FAILED, run2.getStatus());
            assertEquals(2, failCalls.get());
            assertEquals(2, duty.getLedger().getScheduleUsage("2026-12-13", schedId).getRuns());
            assertEquals(2, duty.getLedger().getCircuitState(schedId).getConsecutiveFailures());
            assertEquals(DutyUsageLedger.ScheduleCircuitStatus.PAUSED_CIRCUIT_OPEN,
                    duty.getLedger().getCircuitState(schedId).getStatus());

            try {
                ambient.triggerScheduleAt(trig, t0.plusSeconds(10));
                fail("Expected 3rd manual trigger to fail closed with PAUSED_CIRCUIT_OPEN");
            } catch (DutyCircuitBreakerService.DutyBlockedException ex) {
                assertEquals(DutyCircuitBreakerService.CODE_PAUSED_CIRCUIT_OPEN, ex.getErrorCode());
            }
            assertEquals("Blocked trigger must not invoke executor", 2, failCalls.get());
            assertEquals(2, duty.getLedger().getScheduleUsage("2026-12-13", schedId).getRuns());
        }
    }

    @Test
    public void f03HostLifecycleReconcileAndStartActiveRunEnforceWorkspaceKillSwitch() throws Exception {
        Path wsA = tempFolder.newFolder("ws-duty-f03-a").toPath();
        Path wsB = tempFolder.newFolder("ws-duty-f03-b").toPath();
        Path daemonFile = tempFolder.newFolder("daemon-duty-f03").toPath().resolve("daemon.json");
        String ownerToken = "owner-duty-f03-secret";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, ownerToken, wsA,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();
            ScheduleHostGovernanceService gov = daemon.getHostLifecycleRoutes().getGovernance();
            assertNotNull("Production Ai4jHttpDaemonServer must wire DutyCircuitBreakerService into ScheduleHostGovernanceService",
                    gov.getDutyCircuitBreaker());

            long t0 = 1_760_000_000_000L;
            long recoveryTime = t0 + 3L * 3_600_000L + 5_000L;

            assertEquals(200, request("POST", baseUrl + "/harness/host/register", ownerToken, null,
                    "{\"hostId\":\"host-prod\",\"displayName\":\"Standalone Host\",\"hostKind\":\"standalone_local_service\",\"authorized\":true,\"lastHeartbeatAt\":" + t0 + "}", null).status);
            assertEquals(200, request("POST", baseUrl + "/harness/schedules", ownerToken, null,
                    "{\"scheduleId\":\"sched-gov-a\",\"name\":\"Gov Catchup A\",\"intervalMs\":3600000,\"cronExpr\":\"0 * * * *\",\"assignedHostId\":\"host-prod\",\"missedRunPolicy\":\"CATCH_UP_ONCE\",\"writeCapable\":false,\"lastScheduledTickAt\":" + t0 + "}", null).status);
            assertEquals(200, request("POST", baseUrl + "/harness/schedules", ownerToken, null,
                    "{\"scheduleId\":\"sched-gov-b\",\"name\":\"Gov Catchup B\",\"intervalMs\":3600000,\"cronExpr\":\"0 * * * *\",\"assignedHostId\":\"host-prod\",\"missedRunPolicy\":\"CATCH_UP_ONCE\",\"writeCapable\":false,\"lastScheduledTickAt\":" + t0 + "}", null).status);

            // Pause default workspace (wsA) via owner kill-switch
            assertEquals(200, request("POST", baseUrl + "/harness/duty/pause-all", ownerToken, null,
                    "{\"reason\":\"Freeze workspace A\"}", null).status);

            // 1. /harness/schedules/{id}/reconcile MUST fail closed with 409 GLOBAL_DUTY_PAUSED (and zero half-written runs)
            HttpRes blockedReconcile = request("POST", baseUrl + "/harness/schedules/sched-gov-a/reconcile", ownerToken, null,
                    "{\"nowMs\":" + recoveryTime + "}", null);
            assertEquals(409, blockedReconcile.status);
            assertEquals(DutyCircuitBreakerService.CODE_GLOBAL_DUTY_PAUSED,
                    CliJson.parseObject(blockedReconcile.body).path("errorCode").asText());
            HttpRes runsWhilePaused = request("GET", baseUrl + "/harness/schedules/sched-gov-a/runs", ownerToken, null, null, null);
            assertEquals(200, runsWhilePaused.status);
            assertEquals(0, CliJson.parseObject(runsWhilePaused.body).path("count").asInt());

            // 2. startActiveRun on production-wired governance MUST also fail closed with GLOBAL_DUTY_PAUSED
            try {
                gov.startActiveRun("sched-gov-a", "host-prod", 1L, t0 + 1_000L);
                fail("Expected startActiveRun to fail closed when workspace duty kill-switch is paused");
            } catch (DutyCircuitBreakerService.DutyBlockedException ex) {
                assertEquals(DutyCircuitBreakerService.CODE_GLOBAL_DUTY_PAUSED, ex.getErrorCode());
            }

            // 3. Resume wsA -> reconcile and startActiveRun succeed cleanly
            assertEquals(200, request("POST", baseUrl + "/harness/duty/resume-all", ownerToken, null,
                    "{\"reason\":\"Resume A\"}", null).status);
            HttpRes resumedReconcile = request("POST", baseUrl + "/harness/schedules/sched-gov-a/reconcile", ownerToken, null,
                    "{\"nowMs\":" + recoveryTime + "}", null);
            assertEquals(200, resumedReconcile.status);
            ObjectNode recJson = CliJson.parseObject(resumedReconcile.body);
            assertTrue(recJson.path("catchUpTriggered").asBoolean());
            assertEquals(3, recJson.path("missedTickCount").asInt());

            ScheduleHostGovernanceService.ScheduleRunRecord active =
                    gov.startActiveRun("sched-gov-a", "host-prod", 1L, recoveryTime + 1_000L);
            assertEquals(ScheduleHostGovernanceService.LastRunStatus.RUNNING, active.status);

            // 4. Multi-workspace header isolation: pause wsB -> reconcile with X-AI4J-Workspace: wsB is blocked 409!
            assertEquals(200, request("POST", baseUrl + "/harness/duty/pause-all", ownerToken, null,
                    "{\"reason\":\"Freeze workspace B\"}", wsB.toString()).status);
            HttpRes blockedWsB = request("POST", baseUrl + "/harness/schedules/sched-gov-b/reconcile", ownerToken, null,
                    "{\"nowMs\":" + recoveryTime + "}", wsB.toString());
            assertEquals(409, blockedWsB.status);
            assertEquals(DutyCircuitBreakerService.CODE_GLOBAL_DUTY_PAUSED,
                    CliJson.parseObject(blockedWsB.body).path("errorCode").asText());
        } finally {
            daemon.close();
        }
    }

    private static HttpRes request(String method, String url, String bearerToken, String delegationToken, String jsonBody) throws Exception {
        return request(method, url, bearerToken, delegationToken, jsonBody, null);
    }

    private static HttpRes request(String method, String url, String bearerToken, String delegationToken, String jsonBody, String workspaceHeader) throws Exception {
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
        if (workspaceHeader != null) {
            conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_WORKSPACE, workspaceHeader);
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
