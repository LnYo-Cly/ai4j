package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.ApprovalMode;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DailyUsageStatsStoreTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        Path isolatedHome = tempFolder.newFolder("home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void testPersistenceAggregationStreakAndHeatmap() throws Exception {
        Path statsFile = tempFolder.newFolder("stats").toPath().resolve("daily-usage.json");
        LocalDate today = LocalDate.of(2026, 5, 10);

        DailyUsageStatsStore store = new DailyUsageStatsStore(statsFile);
        store.recordTurn(today.minusDays(2), "gpt-4.1", 1000L, 500L, 200L, 0.0057d);
        store.recordTurn(today.minusDays(1), "claude-sonnet-4", 4000L, 1000L, 1000L, 0.0243d);
        store.recordTurn(today, "gpt-4.1", 2000L, 800L, 500L, 0.00965d);
        store.recordTurn(today, "claude-sonnet-4", 1000L, 400L, 0L, 0.009d);

        // Reload from disk in a fresh store instance
        DailyUsageStatsStore reloaded = new DailyUsageStatsStore(statsFile);
        Map<String, Object> heatmap = reloaded.buildHeatmap(today, 30);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> days = (List<Map<String, Object>>) heatmap.get("days");
        assertEquals(30, days.size());
        assertEquals(Integer.valueOf(3), heatmap.get("streakDays"));
        assertEquals("2026-05-09", heatmap.get("peakDate"));
        assertEquals(Long.valueOf(5000L), heatmap.get("peakTokens"));
        // 1500 + 5000 + 2800 + 1400 = 10700
        assertEquals(Long.valueOf(10700L), heatmap.get("totalTokens30d"));
        assertEquals(0.04865d, ((Number) heatmap.get("totalCost30dUsd")).doubleValue(), 0.0001d);

        Map<String, Object> todayRow = days.get(days.size() - 1);
        assertEquals("2026-05-10", todayRow.get("date"));
        assertEquals(Integer.valueOf(2), todayRow.get("turns"));
        @SuppressWarnings("unchecked")
        Map<String, Object> byModel = (Map<String, Object>) todayRow.get("byModel");
        assertEquals(2, byModel.size());
        assertTrue(byModel.containsKey("gpt-4.1"));
        assertTrue(byModel.containsKey("claude-sonnet-4"));
    }

    @Test
    public void testHeatmapHttpEndpoint() throws Exception {
        Path ws = tempFolder.newFolder("ws-heatmap").toPath();
        String token = "heatmap-token";
        Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, token, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                null, null, null, null, null, ApprovalMode.SAFE, true, false, false, null);
        server.start();
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(server.getUrl() + "/stats/heatmap?days=14").openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            assertEquals(200, conn.getResponseCode());
            String body;
            try (InputStream is = conn.getInputStream()) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) >= 0) {
                    baos.write(buf, 0, n);
                }
                body = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                conn.disconnect();
            }
            assertTrue(body.contains("\"days\""));
            assertTrue(body.contains("\"streakDays\""));
            assertTrue(body.contains("\"totalTokens30d\""));
            assertTrue(body.contains("\"totalCost30dUsd\""));
        } finally {
            server.close();
        }
    }
}
