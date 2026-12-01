package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class MobileRemoteAccessServiceTest {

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
    public void testDefaultDisabledConfigAndHostAllowlistEnforcement() throws Exception {
        Path ai4jHome = tempFolder.newFolder("ai4j-home").toPath();
        MobileRemoteAccessService service = new MobileRemoteAccessService(ai4jHome);

        // Security by default: disabled, loopback only
        Map<String, Object> status = service.getStatus("127.0.0.1", 8080);
        assertEquals(Boolean.FALSE, status.get("enabled"));
        assertEquals("127.0.0.1", status.get("bindHost"));
        assertEquals(Integer.valueOf(8080), status.get("port"));
        assertEquals(Boolean.FALSE, status.get("pairingActive"));
        assertEquals(Integer.valueOf(0), status.get("pairedDeviceCount"));

        assertTrue(service.isHostAllowed("127.0.0.1", "127.0.0.1"));
        assertTrue(service.isHostAllowed("localhost", "127.0.0.1"));
        assertFalse(service.isHostAllowed("my-box.tailnet.ts.net", "127.0.0.1"));
        assertFalse(service.isOriginAllowed("https://my-box.tailnet.ts.net", "127.0.0.1"));

        // Enable with publicUrl + allowedHosts and verify persistence
        Map<String, Object> updated = service.updateConfig(
                Boolean.TRUE,
                "https://my-box.tailnet.ts.net/",
                Arrays.asList("studio.example.com", "192.168.10.20:8080"),
                "0.0.0.0",
                8080
        );
        assertEquals(Boolean.TRUE, updated.get("enabled"));
        assertEquals("https://my-box.tailnet.ts.net", updated.get("publicUrl"));
        assertTrue(service.isHostAllowed("my-box.tailnet.ts.net", "0.0.0.0"));
        assertTrue(service.isHostAllowed("studio.example.com", "0.0.0.0"));
        assertTrue(service.isHostAllowed("192.168.10.20", "0.0.0.0"));
        assertTrue(service.isOriginAllowed("https://studio.example.com", "0.0.0.0"));
        assertFalse(service.isHostAllowed("evil.attacker.tld", "0.0.0.0"));
        assertFalse(service.isOriginAllowed("https://evil.attacker.tld", "0.0.0.0"));

        // Reload from disk and verify config persisted cleanly
        MobileRemoteAccessService reloaded = new MobileRemoteAccessService(ai4jHome);
        assertTrue(reloaded.isEnabled());
        assertEquals("https://my-box.tailnet.ts.net", reloaded.getPublicUrl());
        assertEquals(2, reloaded.getAllowedHosts().size());
    }

    @Test
    public void testOneTimePairingRedemptionReplayRejectionExpiryAndRevocation() throws Exception {
        Path ai4jHome = tempFolder.newFolder("ai4j-pair").toPath();
        final AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        MobileRemoteAccessService service = new MobileRemoteAccessService(ai4jHome, new LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        });

        service.updateConfig(Boolean.TRUE, "https://phone.tailnet.ts.net", null, "127.0.0.1", 4096);

        // Create pairing token (clamped to min 30s when < 30s requested)
        Map<String, Object> created = service.createPairingToken(10, "iPhone 16", 4096);
        String pairingToken = String.valueOf(created.get("pairingToken"));
        String pairUrl = String.valueOf(created.get("pairUrl"));
        String qrPayload = String.valueOf(created.get("qrPayload"));
        assertNotNull(pairingToken);
        assertTrue(pairingToken.length() >= 20);
        assertEquals("https://phone.tailnet.ts.net/?pair=" + pairingToken, pairUrl);
        assertEquals(pairUrl, qrPayload);
        assertEquals(Integer.valueOf(30), created.get("ttlSeconds"));
        assertEquals(Boolean.TRUE, service.getStatus("127.0.0.1", 4096).get("pairingActive"));

        // Successful redemption
        Map<String, Object> redeemed = service.redeemPairingToken(pairingToken, "My Phone", "192.168.1.50", "MobileSafari");
        String deviceId = String.valueOf(redeemed.get("deviceId"));
        String deviceToken = String.valueOf(redeemed.get("deviceToken"));
        assertNotNull(deviceId);
        assertNotNull(deviceToken);
        assertEquals("My Phone", redeemed.get("deviceName"));

        // Plaintext deviceToken must NEVER appear in paired-devices.json on disk
        String persistedJson = new String(Files.readAllBytes(service.getDevicesFile()), StandardCharsets.UTF_8);
        assertFalse("Plaintext deviceToken leaked to disk!", persistedJson.contains(deviceToken));
        assertTrue(persistedJson.contains(MobileRemoteAccessService.sha256Hex(deviceToken)));

        // listDevices must NEVER expose tokenHash or deviceToken
        List<Map<String, Object>> devices = service.listDevices();
        assertEquals(1, devices.size());
        assertEquals(deviceId, devices.get(0).get("deviceId"));
        assertFalse(devices.get(0).containsKey("tokenHash"));
        assertFalse(devices.get(0).containsKey("deviceToken"));

        // Replay rejection: second redeem MUST fail
        try {
            service.redeemPairingToken(pairingToken, "Attacker Phone", "10.0.0.99");
            fail("Expected replay redemption to be rejected");
        } catch (MobileRemoteAccessService.PairingException expected) {
            assertNotNull(expected.getReasonCode());
        }

        // Device token validation works & survives reload
        assertTrue(service.validateDeviceToken(deviceToken, "192.168.1.51"));
        assertFalse(service.validateDeviceToken("wrong-token", "192.168.1.51"));

        MobileRemoteAccessService reloaded = new MobileRemoteAccessService(ai4jHome, new LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        });
        assertTrue(reloaded.validateDeviceToken(deviceToken, "192.168.1.52"));

        // Expired token rejection
        Map<String, Object> shortLived = reloaded.createPairingToken(60, "Temp Tablet", 4096);
        String expiredToken = String.valueOf(shortLived.get("pairingToken"));
        clock.addAndGet(61_000L);
        try {
            reloaded.redeemPairingToken(expiredToken, "Late Tablet", "192.168.1.60");
            fail("Expected expired pairing token to be rejected");
        } catch (MobileRemoteAccessService.PairingException expected) {
            assertEquals("EXPIRED_TOKEN", expected.getReasonCode());
        }

        // 1-click revocation immediately invalidates device token
        assertTrue(reloaded.revokeDevice(deviceId));
        assertFalse(reloaded.validateDeviceToken(deviceToken, "192.168.1.52"));
        assertEquals(0, reloaded.listDevices().size());
    }

    @Test
    public void testHttpDaemonRemotePairingEndpointsAndChannelsHealth() throws Exception {
        Path ws = tempFolder.newFolder("ws-remote").toPath();
        String adminToken = "admin-static-token-999";

        Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                "127.0.0.1",
                0,
                adminToken,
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

            // 1. Default status is disabled
            HttpRes statusRes = http("GET", daemon.getUrl() + "/remote/status", adminToken, null);
            assertEquals(200, statusRes.status);
            assertFalse(CliJson.parseObject(statusRes.body).get("enabled").asBoolean(true));

            // 2. Enable remote access via POST /remote/config
            HttpRes cfgRes = http("POST", daemon.getUrl() + "/remote/config", adminToken,
                    "{\"enabled\":true,\"publicUrl\":\"https://remote.ai4j.local\",\"allowedHosts\":[\"remote.ai4j.local\"]}");
            assertEquals(200, cfgRes.status);
            assertTrue(CliJson.parseObject(cfgRes.body).get("enabled").asBoolean(false));

            // 3. Create one-time pairing token
            HttpRes createRes = http("POST", daemon.getUrl() + "/remote/pair/create", adminToken,
                    "{\"ttlSeconds\":120,\"label\":\"Pixel Phone\"}");
            assertEquals(200, createRes.status);
            ObjectNode created = CliJson.parseObject(createRes.body);
            String pairingToken = CliJson.getString(created, "pairingToken");
            assertNotNull(pairingToken);
            assertTrue(CliJson.getString(created, "pairUrl").contains("?pair=" + pairingToken));

            // 4. Unauthenticated phone client redeems the pairing token
            HttpRes redeemRes = http("POST", daemon.getUrl() + "/remote/pair/redeem", null,
                    "{\"pairingToken\":\"" + pairingToken + "\",\"deviceName\":\"Pixel 9\"}");
            assertEquals(200, redeemRes.status);
            ObjectNode redeemed = CliJson.parseObject(redeemRes.body);
            String deviceId = CliJson.getString(redeemed, "deviceId");
            String deviceToken = CliJson.getString(redeemed, "deviceToken");
            assertNotNull(deviceId);
            assertNotNull(deviceToken);

            // 5. Replay attempt MUST return 401
            HttpRes replayRes = http("POST", daemon.getUrl() + "/remote/pair/redeem", null,
                    "{\"pairingToken\":\"" + pairingToken + "\",\"deviceName\":\"Replay\"}");
            assertEquals(401, replayRes.status);

            // 6. Paired device token authenticates normal API calls (GET /config)
            HttpRes configWithDeviceToken = http("GET", daemon.getUrl() + "/config", deviceToken, null);
            assertEquals(200, configWithDeviceToken.status);

            // 7. GET /remote/devices lists the paired device without secrets
            HttpRes devRes = http("GET", daemon.getUrl() + "/remote/devices", adminToken, null);
            assertEquals(200, devRes.status);
            ArrayNode devArr = CliJson.getArray(CliJson.parseObject(devRes.body), "devices");
            assertEquals(1, devArr.size());
            assertEquals(deviceId, CliJson.getString(CliJson.getObject(devArr, 0), "deviceId"));
            assertFalse(devRes.body.contains(deviceToken));

            // 8. Revoke device -> paired device token immediately returns 401
            HttpRes revokeRes = http("POST", daemon.getUrl() + "/remote/devices/revoke", adminToken,
                    "{\"deviceId\":\"" + deviceId + "\"}");
            assertEquals(200, revokeRes.status);
            assertTrue(CliJson.parseObject(revokeRes.body).get("ok").asBoolean(false));

            HttpRes afterRevoke = http("GET", daemon.getUrl() + "/config", deviceToken, null);
            assertEquals(401, afterRevoke.status);

            // 9. GET /remote/channels always returns structured entries for feishu, dingtalk, telegram
            HttpRes chRes = http("GET", daemon.getUrl() + "/remote/channels", adminToken, null);
            assertEquals(200, chRes.status);
            ArrayNode chArr = CliJson.getArray(CliJson.parseObject(chRes.body), "channels");
            assertNotNull(chArr);
            Set<String> channelIds = new HashSet<String>();
            for (int i = 0; i < chArr.size(); i++) {
                ObjectNode row = CliJson.getObject(chArr, i);
                channelIds.add(CliJson.getString(row, "channelId"));
                assertEquals("STOPPED", CliJson.getString(row, "status"));
            }
            assertTrue(channelIds.contains("feishu"));
            assertTrue(channelIds.contains("dingtalk"));
            assertTrue(channelIds.contains("telegram"));
        } finally {
            daemon.close();
        }
    }

    private static HttpRes http(String method, String urlStr, String bearerToken, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(5000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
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
        String body = readAll(stream);
        conn.disconnect();
        return new HttpRes(status, body);
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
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
