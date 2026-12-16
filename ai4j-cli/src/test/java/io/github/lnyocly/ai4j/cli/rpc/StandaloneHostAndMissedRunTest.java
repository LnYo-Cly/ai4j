package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * W15 (T25 & T26) unit and live-HTTP daemon tests for:
 * - Fail-closed `--standalone-service` + `--no-auth` rejection
 * - Persistent owner-only token, atomic `daemon.lock.json`, constant-time HTTP 401 enforcement
 * - Distinct schedule/host/run states, heartbeat ONLINE -> UNKNOWN -> OFFLINE -> NOT_WATCHING
 * - Downtime missed-run ledger (read-only CATCH_UP_ONCE dedup vs write-capable MISSED_WRITE_SKIPPED)
 * - Atomic host migration with lease-epoch fencing & active run draining
 * - Pause history preservation, stop-run, delete-impact, and quit-impact summary
 */
public class StandaloneHostAndMissedRunTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-w15-cli-");
    }

    @After
    public void tearDown() throws Exception {
        deleteRecursively(tempDir);
    }

    @Test
    public void serveCommandForbidsNoAuthWithStandaloneService() {
        ServeCommand cmd = new ServeCommand(Collections.<String, String>emptyMap(), new Properties(), tempDir);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int exitCode = cmd.run(
                Arrays.asList("--standalone-service", "--no-auth", "--workspace", tempDir.toString()),
                out,
                err
        );

        Assert.assertNotEquals("standalone-service + no-auth must exit non-zero", 0, exitCode);
        Assert.assertEquals(2, exitCode);
        String stderr = new String(err.toByteArray(), StandardCharsets.UTF_8);
        Assert.assertTrue("Expected fail-closed error in stderr, got: " + stderr,
                stderr.contains("--no-auth is forbidden when --standalone-service"));
    }

    @Test
    public void persistentTokenAndAtomicLockFileAndConstantTimeHttp401() throws Exception {
        Path tokenFile = tempDir.resolve("daemon.token");
        Path lockFile = tempDir.resolve("daemon.lock.json");

        String token = StandaloneDaemonAuthSupport.resolveDaemonToken(true, false, null, null, tokenFile);
        Assert.assertNotNull(token);
        Assert.assertEquals(64, token.length());
        Assert.assertTrue(Files.isRegularFile(tokenFile));

        // Re-resolving reuses the same persistent token
        String reused = StandaloneDaemonAuthSupport.resolveDaemonToken(true, false, null, null, tokenFile);
        Assert.assertEquals(token, reused);

        // Constant-time equality
        Assert.assertTrue(StandaloneDaemonAuthSupport.constantTimeEquals(token, reused));
        char flippedLast = token.charAt(63) == '0' ? '1' : '0';
        Assert.assertFalse(StandaloneDaemonAuthSupport.constantTimeEquals(token, token.substring(0, 63) + flippedLast));
        Assert.assertFalse(StandaloneDaemonAuthSupport.constantTimeEquals(token, null));

        // Start real HTTP daemon with persistent token
        Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, tempDir,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null,
                ApprovalMode.SAFE, true, false, true, tempDir.resolve("daemon.json")
        );
        try {
            server.start();
            StandaloneDaemonAuthSupport.writeDaemonLockFileAtomic(
                    lockFile, server.getUrl(), server.getPort(),
                    StandaloneDaemonAuthSupport.MODE_STANDALONE_LOCAL_SERVICE, tokenFile, "0.1.1"
            );
            ObjectNode lockNode = StandaloneDaemonAuthSupport.readDaemonLockFile(lockFile);
            Assert.assertNotNull(lockNode);
            Assert.assertEquals(server.getUrl(), lockNode.path("url").asText());
            Assert.assertEquals(server.getPort(), lockNode.path("port").asInt());
            Assert.assertEquals("standalone_local_service", lockNode.path("mode").asText());
            Assert.assertEquals(tokenFile.toAbsolutePath().normalize().toString(), lockNode.path("tokenPath").asText());

            // Unauthenticated requests MUST fail closed with 401
            HttpResult noToken = httpRequest("GET", server.getUrl() + "/harness/host/health", null, null);
            Assert.assertEquals(401, noToken.status);

            HttpResult wrongToken = httpRequest("GET", server.getUrl() + "/harness/host/health", "wrong-token", null);
            Assert.assertEquals(401, wrongToken.status);

            // Authenticated request succeeds with 200
            HttpResult ok = httpRequest("GET", server.getUrl() + "/harness/host/health", token, null);
            Assert.assertEquals(200, ok.status);
            ObjectNode body = CliJson.parseObject(ok.body.getBytes(StandardCharsets.UTF_8));
            Assert.assertTrue(body.path("ok").asBoolean());
            Assert.assertEquals("NOT_WATCHING", body.path("watchState").asText());
            Assert.assertFalse(body.path("activeWatchPromised").asBoolean());
        } finally {
            StandaloneDaemonAuthSupport.deleteOwnLockFile(lockFile, server.getPort());
            server.close();
        }
        Assert.assertFalse("Own lockfile should be deleted on clean shutdown", Files.exists(lockFile));
    }

    @Test
    public void hostHealthTransitionsOnlineUnknownOfflineAndNotWatching() {
        ScheduleHostGovernanceService svc = new ScheduleHostGovernanceService(tempDir);
        long t0 = 1_760_000_000_000L;
        svc.registerHost("host-laptop", "本机工作站", "desktop_managed", true, t0, 30_000L, 90_000L);
        svc.upsertSchedule("sched-1", "每日巡检", 60_000L, "0 * * * *", "host-laptop",
                ScheduleHostGovernanceService.MissedRunPolicy.MARK_MISSED, false, t0);

        // Fresh heartbeat -> ONLINE & WATCHING
        Map<String, Object> atFresh = svc.getHostHealthOverview(t0 + 10_000L);
        Assert.assertEquals("WATCHING", atFresh.get("watchState"));
        Assert.assertEquals(Boolean.TRUE, atFresh.get("activeWatchPromised"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> schedFresh = (List<Map<String, Object>>) atFresh.get("schedules");
        Assert.assertEquals("ENABLED", schedFresh.get(0).get("scheduleEnabledStatus"));
        Assert.assertEquals("ONLINE", schedFresh.get(0).get("hostHealthStatus"));
        Assert.assertEquals("NEVER_RUN", schedFresh.get(0).get("lastRunStatus"));
        Assert.assertEquals("依赖此电脑和应用", schedFresh.get(0).get("hostLocationLabel"));

        // Past unknownAfterMs (30s) but < offlineAfterMs (90s) -> UNKNOWN first
        Map<String, Object> atStale = svc.getHostHealthOverview(t0 + 45_000L);
        Assert.assertEquals("NOT_WATCHING", atStale.get("watchState"));
        Assert.assertEquals(Boolean.FALSE, atStale.get("activeWatchPromised"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> schedStale = (List<Map<String, Object>>) atStale.get("schedules");
        Assert.assertEquals("ENABLED", schedStale.get(0).get("scheduleEnabledStatus"));
        Assert.assertEquals("UNKNOWN", schedStale.get(0).get("hostHealthStatus"));

        // Past offlineAfterMs (90s) -> OFFLINE & NOT_WATCHING (never promises active watch)
        Map<String, Object> atOffline = svc.getHostHealthOverview(t0 + 120_000L);
        Assert.assertEquals("NOT_WATCHING", atOffline.get("watchState"));
        Assert.assertEquals("未在值守", atOffline.get("watchLabel"));
        Assert.assertEquals(Boolean.FALSE, atOffline.get("activeWatchPromised"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> schedOffline = (List<Map<String, Object>>) atOffline.get("schedules");
        Assert.assertEquals("ENABLED", schedOffline.get(0).get("scheduleEnabledStatus"));
        Assert.assertEquals("OFFLINE", schedOffline.get(0).get("hostHealthStatus"));
        Assert.assertEquals("未在值守", schedOffline.get(0).get("hostLocationLabel"));
    }

    @Test
    public void downtimeRecoveryReadOnlyCatchUpOnceVsWriteCapableNeverReplays() {
        ScheduleHostGovernanceService svc = new ScheduleHostGovernanceService(tempDir);
        long t0 = 1_760_000_000_000L;
        svc.registerHost("host-standalone", "本机独立服务", "standalone_local_service", true, t0, 30_000L, 90_000L);

        // Read-only CATCH_UP_ONCE schedule misses 4 hourly ticks
        svc.upsertSchedule("sched-ro", "只读健康巡检", 3_600_000L, "0 * * * *", "host-standalone",
                ScheduleHostGovernanceService.MissedRunPolicy.CATCH_UP_ONCE, false, t0);
        // Write-capable schedule also misses 4 hourly ticks
        svc.upsertSchedule("sched-rw", "自动发布写操作", 3_600_000L, "0 * * * *", "host-standalone",
                ScheduleHostGovernanceService.MissedRunPolicy.CATCH_UP_ONCE, true, t0);

        long recoveryTime = t0 + 4L * 3_600_000L + 5_000L;

        // Reconcile read-only schedule twice -> strictly AT MOST ONE CATCH_UP_ONCE
        Map<String, Object> roRes1 = svc.reconcileDowntimeRecovery("sched-ro", recoveryTime);
        Assert.assertEquals(Integer.valueOf(4), roRes1.get("missedTickCount"));
        Assert.assertEquals(Boolean.TRUE, roRes1.get("catchUpTriggered"));

        Map<String, Object> roRes2 = svc.reconcileDowntimeRecovery("sched-ro", recoveryTime + 1_000L);
        Assert.assertEquals(Boolean.FALSE, roRes2.get("catchUpTriggered"));

        Map<String, Object> roRunsResp = svc.getScheduleRuns("sched-ro", recoveryTime + 1_000L);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> roRuns = (List<Map<String, Object>>) roRunsResp.get("runs");
        int catchUpCount = 0;
        int missedCount = 0;
        for (Map<String, Object> r : roRuns) {
            if ("CATCH_UP_ONCE".equals(r.get("status"))) { catchUpCount++; }
            if ("MISSED".equals(r.get("status"))) { missedCount++; }
        }
        Assert.assertEquals("Read-only CATCH_UP_ONCE must execute at most once", 1, catchUpCount);
        Assert.assertEquals("Earlier 3 missed ticks should be recorded in ledger", 3, missedCount);

        // Reconcile write-capable schedule -> NEVER blindly replays, records MISSED_WRITE_SKIPPED
        Map<String, Object> rwRes = svc.reconcileDowntimeRecovery("sched-rw", recoveryTime);
        Assert.assertEquals(Boolean.FALSE, rwRes.get("catchUpTriggered"));
        Assert.assertEquals(Boolean.TRUE, rwRes.get("writeReviewRequired"));
        Map<String, Object> rwRunsResp = svc.getScheduleRuns("sched-rw", recoveryTime);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rwRuns = (List<Map<String, Object>>) rwRunsResp.get("runs");
        Assert.assertEquals(1, rwRuns.size());
        Assert.assertEquals("MISSED_WRITE_SKIPPED", rwRuns.get(0).get("status"));
        Assert.assertEquals(Boolean.TRUE, rwRuns.get(0).get("requiresHumanReview"));
        Assert.assertEquals(Integer.valueOf(1), rwRunsResp.get("pendingHumanReviewCount"));
    }

    @Test
    public void atomicHostMigrationFencesOldEpochAndPausePreservesHistory() throws Exception {
        ScheduleHostGovernanceService svc = new ScheduleHostGovernanceService(tempDir);
        long t0 = 1_760_000_000_000L;
        svc.registerHost("host-a", "笔记本电脑", "desktop_managed", true, t0, 30_000L, 90_000L);
        svc.registerHost("host-b", "研发服务器", "remote_server", true, t0, 30_000L, 90_000L);
        svc.registerHost("host-unauth", "未授权节点", "remote_server", false, t0, 30_000L, 90_000L);
        svc.registerHost("host-offline", "离线节点", "remote_server", true, t0 - 200_000L, 30_000L, 90_000L);

        svc.upsertSchedule("sched-mig", "夜间构建", 60_000L, "0 2 * * *", "host-a",
                ScheduleHostGovernanceService.MissedRunPolicy.MARK_MISSED, false, t0);
        // Start an active run on host-a at epoch 1
        ScheduleHostGovernanceService.ScheduleRunRecord activeRun = svc.startActiveRun("sched-mig", "host-a", 1L, t0);
        Assert.assertTrue(svc.canHostExecute("sched-mig", "host-a", 1L));

        // Unauthorized target host -> rejected
        try {
            svc.migrateScheduleHost("sched-mig", "host-unauth", t0 + 1_000L);
            Assert.fail("Expected unauthorized migration failure");
        } catch (ScheduleHostGovernanceService.HostAuthorizationException ex) {
            Assert.assertEquals("TARGET_HOST_UNAUTHORIZED", ex.getCode());
        }

        // Offline target host -> rejected
        try {
            svc.migrateScheduleHost("sched-mig", "host-offline", t0 + 1_000L);
            Assert.fail("Expected offline migration failure");
        } catch (ScheduleHostGovernanceService.HostConflictException ex) {
            Assert.assertEquals("TARGET_HOST_NOT_ONLINE", ex.getCode());
        }

        // Atomic migration to online authorized host-b: drains active run and fences epoch 1 BEFORE activating epoch 2
        Map<String, Object> mig = svc.migrateScheduleHost("sched-mig", "host-b", t0 + 2_000L);
        Assert.assertEquals("host-a", mig.get("previousHostId"));
        Assert.assertEquals("host-b", mig.get("targetHostId"));
        Assert.assertEquals(Long.valueOf(1L), mig.get("fencedLeaseEpoch"));
        Assert.assertEquals(Long.valueOf(2L), mig.get("hostLeaseEpoch"));
        Assert.assertEquals(activeRun.runId, mig.get("drainedActiveRunId"));

        // Old host lease is strictly fenced (zero double-run possible)
        Assert.assertFalse(svc.canHostExecute("sched-mig", "host-a", 1L));
        Assert.assertTrue(svc.canHostExecute("sched-mig", "host-b", 2L));

        // Pause strictly preserves run history
        Map<String, Object> paused = svc.pauseSchedule("sched-mig", t0 + 3_000L);
        Assert.assertEquals(Integer.valueOf(1), paused.get("preservedRunHistoryCount"));
        Map<String, Object> runsAfterPause = svc.getScheduleRuns("sched-mig", t0 + 3_000L);
        Assert.assertEquals(Integer.valueOf(1), runsAfterPause.get("count"));

        // Verify delete-impact reports preserved history count accurately
        Map<String, Object> delImpact = svc.getDeleteImpact("sched-mig", t0 + 4_000L);
        Assert.assertEquals(Integer.valueOf(1), delImpact.get("preservedRunHistoryCount"));
        Assert.assertEquals(Boolean.FALSE, delImpact.get("activeRunRunning"));

        // Verify HTTP route surface end-to-end
        HarnessHostLifecycleRoutes routes = new HarnessHostLifecycleRoutes(svc);
        HarnessHostLifecycleRoutes.Response resumeResp = routes.handleHttp("POST", "/harness/schedules/sched-mig/resume", null, null);
        Assert.assertEquals(200, resumeResp.status);
        HarnessHostLifecycleRoutes.Response runsResp = routes.handleHttp("GET", "/harness/schedules/sched-mig/runs", null, null);
        Assert.assertEquals(200, runsResp.status);
        Assert.assertEquals(Integer.valueOf(1), runsResp.payload.get("count"));
    }

    @Test
    public void hostOfflineDiskReloadAndHeartbeatRecoveryPreservesRealLocationLabel() {
        long t0 = 1_760_000_000_000L;
        ScheduleHostGovernanceService svc1 = new ScheduleHostGovernanceService(tempDir);
        svc1.registerHost("host-srv", "研发服务器", "remote_server", true, t0, 30_000L, 90_000L);
        svc1.upsertSchedule("sched-persist", "持久化巡检", 60_000L, "0 * * * *", "host-srv",
                ScheduleHostGovernanceService.MissedRunPolicy.MARK_MISSED, false, t0);

        // Mark offline (persists to disk while offline)
        svc1.markHostOffline("host-srv");

        // Reload fresh instance from disk and recover host via heartbeat
        ScheduleHostGovernanceService svc2 = new ScheduleHostGovernanceService(tempDir);
        long tRecover = t0 + 120_000L;
        svc2.recordHeartbeat("host-srv", tRecover);

        Map<String, Object> overview = svc2.getHostHealthOverview(tRecover + 1_000L);
        Assert.assertEquals("WATCHING", overview.get("watchState"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hosts = (List<Map<String, Object>>) overview.get("hosts");
        Assert.assertEquals("ONLINE", hosts.get(0).get("hostHealthStatus"));
        Assert.assertEquals("由研发服务器运行", hosts.get(0).get("locationLabel"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> schedules = (List<Map<String, Object>>) overview.get("schedules");
        Assert.assertEquals("由研发服务器运行", schedules.get(0).get("hostLocationLabel"));
    }

    private static final class HttpResult {
        final int status;
        final String body;
        HttpResult(int status, String body) { this.status = status; this.body = body; }
    }

    private static HttpResult httpRequest(String method, String urlStr, String bearerToken, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = "";
        if (stream != null) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = stream.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            stream.close();
            body = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
        conn.disconnect();
        return new HttpResult(status, body);
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        Files.walk(root)
                .sorted(java.util.Comparator.reverseOrder())
                .forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
    }
}
