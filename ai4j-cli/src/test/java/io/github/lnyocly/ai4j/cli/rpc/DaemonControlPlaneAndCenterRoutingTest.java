package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.duty.DutyCircuitBreakerService;
import io.github.lnyocly.ai4j.ambient.duty.DutyGuardrailPolicy;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies CLI daemon control-plane and operational fixes:
 * non-ASCII workspace routing on {@code /harness/center/*}, {@code POST /harness/settings}
 * {@code reviewOverride}/{@code consentOverride} aliases, {@code overview()} live 400-event
 * tail, ambient quiet-hours sync and schedule token/cost budget accounting, and shutdown lock cleanup.
 */
public class DaemonControlPlaneAndCenterRoutingTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        Path isolatedHome = tempFolder.newFolder("ai4j-cp-routing-home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void centerRoutesHonorUtf8NonAsciiWorkspaceHeaderInsteadOfDefaultWorkspace() throws Exception {
        Path defaultWs = tempFolder.newFolder("default-ws").toPath().toAbsolutePath().normalize();
        Path chineseWs = tempFolder.newFolder("测试项目-中文工作区").toPath().toAbsolutePath().normalize();
        Path daemonFile = tempFolder.newFolder("daemon-cn").toPath().resolve("daemon.json");
        String token = "owner-cn-center-secret";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, defaultWs,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        daemon.start();
        try {
            String encodedWs = URLEncoder.encode(chineseWs.toString(), "UTF-8").replace("+", "%20");
            // Mimic Desktop workspaceTransport.ts: omit X-AI4J-Workspace for non-ASCII paths,
            // send X-AI4J-Workspace-Utf8 + ?workspace=...
            HttpRes bindRes = request(
                    "POST",
                    daemon.getUrl() + "/harness/center/bindings/bind?workspace=" + encodedWs,
                    token,
                    encodedWs,
                    "{\"centerId\":\"center-cn\",\"centerUrl\":\"https://center.example.invalid\",\"projectId\":\"proj-cn\"}");
            assertEquals("Expected 200 OK binding non-ASCII workspace: " + bindRes.body, 200, bindRes.status);
            ObjectNode json = CliJson.parseObject(bindRes.body);
            String boundPath = json.path("binding").path("workspacePath").asText();
            assertEquals(chineseWs.toString().replace('\\', '/'), boundPath.replace('\\', '/'));
            assertFalse("Must NOT bind defaultWorkspace when non-ASCII UTF-8 header is sent",
                    defaultWs.toString().replace('\\', '/').equals(boundPath.replace('\\', '/')));
        } finally {
            daemon.close();
        }
    }

    @Test
    public void harnessSettingsAcceptsReviewOverrideAndConsentOverrideAliases() throws Exception {
        Path ws = tempFolder.newFolder("settings-ws").toPath();
        Path daemonFile = tempFolder.newFolder("daemon-settings").toPath().resolve("daemon.json");
        String token = "owner-settings-secret";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        daemon.start();
        try {
            HttpRes res1 = request("POST", daemon.getUrl() + "/harness/settings", token, null,
                    "{\"profile\":\"standard\",\"reviewOverride\":true,\"consentOverride\":true}");
            assertEquals(200, res1.status);
            ObjectNode s1 = CliJson.parseObject(res1.body);
            assertTrue(s1.path("review").asBoolean());
            assertTrue(s1.path("consent").asBoolean());
            assertTrue(s1.path("reviewOverride").asBoolean());
            assertTrue(s1.path("consentOverride").asBoolean());

            HttpRes res2 = request("POST", daemon.getUrl() + "/harness/settings", token, null,
                    "{\"reviewOverride\":null,\"consentOverride\":false}");
            assertEquals(200, res2.status);
            ObjectNode s2 = CliJson.parseObject(res2.body);
            assertFalse(s2.path("review").asBoolean());
            assertFalse(s2.path("consent").asBoolean());
            assertFalse(s2.hasNonNull("reviewOverride"));
            assertTrue(s2.path("overrides").path("review").isMissingNode());
            assertFalse(s2.path("consentOverride").asBoolean());
            assertFalse(s2.path("overrides").path("consent").asBoolean());
        } finally {
            daemon.close();
        }
    }

    @Test
    public void overviewReturnsNewestFourHundredEventsWhenLedgerExceedsFourHundred() throws Exception {
        Path ws = tempFolder.newFolder("overview-tail-ws").toPath();
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "sess-ov", () -> "agent:ceo", null)) {
            HarnessActor actor = HarnessActor.human("owner");
            for (int i = 1; i <= 425; i++) {
                cp.getGateway().recordEvent("heartbeat.sample", "item_" + i,
                        HarnessSupport.mapOf("step", Integer.valueOf(i)), actor);
            }

            Map<String, Object> ov = cp.overview("owner");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> events = (List<Map<String, Object>>) ov.get("events");
            assertNotNull(events);
            assertEquals(400, events.size());
            long newestSeq = ((Number) events.get(0).get("sequence")).longValue();
            long oldestReturnedSeq = ((Number) events.get(events.size() - 1).get("sequence")).longValue();
            assertTrue("Overview events must include seq >= 425, got " + newestSeq, newestSeq >= 425L);
            assertEquals("item_425", events.get(0).get("entityId"));
            assertTrue("Events must be ordered newest-first", newestSeq > oldestReturnedSeq);
            assertEquals(399L, newestSeq - oldestReturnedSeq);
        }
    }

    @Test
    public void ambientQuietHoursSyncsOnUpdateAndReloadAndTracksRealScheduleUsageBudget() throws Exception {
        Path ws = tempFolder.newFolder("ambient-sync-ws").toPath();
        Path cfgFile = ws.resolve("ambient-config.json");
        try (HarnessControlPlaneService cp = new HarnessControlPlaneService(ws, () -> "sess-amb-sync", () -> "agent:ceo", null)) {
            try (HarnessAmbientDaemon ambient = new HarnessAmbientDaemon(ws, cfgFile, cp, null, null)) {
                ObjectNode cfg = CliJson.newObject();
                ObjectNode qh = cfg.putObject("quietHours");
                qh.put("enabled", true);
                qh.put("startHour", 21);
                qh.put("endHour", 6);
                qh.put("zoneId", "UTC");
                qh.put("bypassForCritical", true);
                ambient.updateConfig(cfg);

                // Quiet hours must immediately sync into DutyCircuitBreakerService
                DutyGuardrailPolicy synced = ambient.getDutyCircuitBreaker().getPolicy();
                assertTrue(synced.getQuietHours().isEnabled());
                assertEquals(21, synced.getQuietHours().getStartHour());
                assertEquals(6, synced.getQuietHours().getEndHour());
                assertEquals("UTC", synced.getQuietHours().getZoneId());

                // Configure tight token & cost budget ceilings
                synced.setDefaultScheduleMaxTokensPerDay(1000L);
                synced.setDefaultScheduleMaxCostUsdPerDay(0.50d);
                synced.setDefaultScheduleMaxRunsPerDay(10);
                synced.setGlobalMaxRunsPerDay(20);
                ambient.getDutyCircuitBreaker().updatePolicy(synced, "owner", Instant.parse("2026-12-14T10:00:00Z"));

                ambient.setDoAnythingScheduleRunner(new DoAnythingScheduleRunner(
                        ws,
                        cp.getDecisionsRuntime().getCredentialStore(),
                        (command, workDir, extraEnv, timeoutSeconds) ->
                                new DoAnythingScheduleRunner.CommandOutcome(
                                        0,
                                        "{\"ok\":true,\"summary\":{\"cases\":1,\"passed\":1,\"steps\":2,\"total_tokens\":1200,\"cost_usd\":0.15}}",
                                        false),
                        "da"));

                ObjectNode sched = CliJson.newObject();
                sched.put("name", "Usage Tracked RPA");
                sched.put("actionType", "do-anything");
                sched.put("daTarget", "cases/usage.yaml");
                sched.put("daGenerateReport", false);
                @SuppressWarnings("unchecked")
                String schedId = String.valueOf(((Map<String, Object>) cp.createSchedule(sched).get("schedule")).get("scheduleId"));

                Instant dayTime = ZonedDateTime.of(2026, 12, 14, 12, 0, 0, 0, ZoneOffset.UTC).toInstant();
                ObjectNode trigger = CliJson.newObject();
                trigger.put("scheduleId", schedId);
                ScheduleRunRecord run = (ScheduleRunRecord) ambient.triggerScheduleAt(trigger, dayTime).get("run");
                assertEquals(1200L, run.getTokensUsed());
                assertEquals(0.15d, run.getCostUsd(), 0.0001d);
                assertEquals(1200L, ambient.getDutyCircuitBreaker().getLedger().getScheduleUsage("2026-12-14", schedId).getTokens());
                assertEquals(0.15d, ambient.getDutyCircuitBreaker().getLedger().getScheduleUsage("2026-12-14", schedId).getCostUsd(), 0.0001d);

                // Second trigger MUST fail closed with BUDGET_EXCEEDED because 1200 >= 1000 daily token cap!
                try {
                    ambient.triggerScheduleAt(trigger, dayTime.plusSeconds(30));
                    fail("Expected second trigger to trip token BUDGET_EXCEEDED");
                } catch (DutyCircuitBreakerService.DutyBlockedException blocked) {
                    assertEquals(DutyCircuitBreakerService.CODE_BUDGET_EXCEEDED, blocked.getErrorCode());
                }

                // Trigger during synced quiet hours (22:00 UTC) MUST fail closed with QUIET_HOURS_BLOCKED
                Instant quietTime = ZonedDateTime.of(2026, 12, 14, 22, 0, 0, 0, ZoneOffset.UTC).toInstant();
                try {
                    ambient.triggerScheduleAt(trigger, quietTime);
                    fail("Expected trigger during synced quiet hours to fail closed");
                } catch (DutyCircuitBreakerService.DutyBlockedException blocked) {
                    assertEquals(DutyCircuitBreakerService.CODE_QUIET_HOURS_BLOCKED, blocked.getErrorCode());
                }
            }

            // Restarting ambient daemon with persisted ambient-config.json MUST reload & sync quiet hours
            Path freshDutyWs = tempFolder.newFolder("ambient-reload-ws").toPath();
            try (HarnessControlPlaneService cp2 = new HarnessControlPlaneService(freshDutyWs, () -> "sess-amb-2", () -> "agent:ceo", null);
                 HarnessAmbientDaemon reloaded = new HarnessAmbientDaemon(freshDutyWs, cfgFile, cp2, null, null)) {
                DutyGuardrailPolicy reloadedPolicy = reloaded.getDutyCircuitBreaker().getPolicy();
                assertTrue(reloadedPolicy.getQuietHours().isEnabled());
                assertEquals(21, reloadedPolicy.getQuietHours().getStartHour());
                assertEquals(6, reloadedPolicy.getQuietHours().getEndHour());
                assertEquals("UTC", reloadedPolicy.getQuietHours().getZoneId());
            }
        }
    }

    @Test
    public void serveShutdownCleanupDeletesOwnLockFileAndClosesServer() throws Exception {
        Path ws = tempFolder.newFolder("serve-lock-ws").toPath();
        Path daemonDir = tempFolder.newFolder("serve-lock-home").toPath();
        Path lockFile = daemonDir.resolve("daemon.lock.json");
        Path tokenFile = daemonDir.resolve("daemon.token");
        Path daemonFile = daemonDir.resolve("daemon.json");

        Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, "lock-cleanup-token", ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
        server.start();
        StandaloneDaemonAuthSupport.writeDaemonLockFileAtomic(
                lockFile, server.getUrl(), server.getPort(),
                StandaloneDaemonAuthSupport.MODE_STANDALONE_LOCAL_SERVICE, tokenFile, "0.1.1");
        assertTrue("Lock file should exist after write", Files.isRegularFile(lockFile));

        ServeCommand.cleanupLockAndClose(lockFile, server);
        assertFalse("Shutdown cleanup must delete own daemon.lock.json", Files.exists(lockFile));
    }

    private static HttpRes request(String method, String url, String bearerToken, String utf8WorkspaceHeader, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (utf8WorkspaceHeader != null) {
            conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_WORKSPACE_UTF8, utf8WorkspaceHeader);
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
