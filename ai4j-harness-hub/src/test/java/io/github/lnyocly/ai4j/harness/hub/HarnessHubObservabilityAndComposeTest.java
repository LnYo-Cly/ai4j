package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.HarnessCenterSseHub;
import io.github.lnyocly.ai4j.HarnessSseFanoutBridge;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.yaml.snakeyaml.Yaml;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * Verifies {@link HarnessHubObservabilityConfiguration} SSE fanout metrics
 * ({@code sse_fanout_mode} tag and {@code ai4j.harness.hub.sse.subscribers} gauge)
 * and validates {@code deploy/harness-hub/docker-compose.yml} YAML structure &amp; HA profile.
 */
public class HarnessHubObservabilityAndComposeTest {

    @Test
    public void exposesSseFanoutModeTagAndLiveSubscriberGauge() {
        HarnessHubObservabilityConfiguration config = new HarnessHubObservabilityConfiguration();
        HarnessHubStorageInfo storageInfo = new HarnessHubStorageInfo(
                "postgresql", "POSTGRESQL", "jdbc:postgresql://pg/hub", "/var/lib/ai4j/harness-hub");
        HarnessHubProperties props = new HarnessHubProperties();

        final AtomicReference<String> liveMode = new AtomicReference<String>(HarnessSseFanoutBridge.MODE_REDIS_PUBSUB);
        HarnessSseFanoutBridge stubRedisBridge = new HarnessSseFanoutBridge() {
            @Override
            public String getReplicaId() {
                return "hub_metrics_1";
            }

            @Override
            public String getMode() {
                return liveMode.get();
            }

            @Override
            public void publish(String tenantId, List<HarnessEventRecord> events) {
            }

            @Override
            public AutoCloseable subscribe(BiConsumer<String, List<HarnessEventRecord>> remoteEventConsumer) {
                return () -> {
                };
            }
        };

        HarnessCenterSseHub sseHub = new HarnessCenterSseHub(0L, stubRedisBridge);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        try {
            MeterBinder binder = config.harnessHubInfoMeterBinder(storageInfo, props, singleProvider(sseHub));
            binder.bindTo(registry);

            Gauge statusGauge = registry.find("ai4j.harness.hub.status")
                    .tag("storage_mode", "postgresql")
                    .tag("dialect", "POSTGRESQL")
                    .tag("sse_fanout_mode", HarnessSseFanoutBridge.MODE_REDIS_PUBSUB)
                    .gauge();
            Assert.assertNotNull("Expected ai4j.harness.hub.status with sse_fanout_mode=REDIS_PUBSUB", statusGauge);
            Assert.assertEquals(1.0d, statusGauge.value(), 0.0001d);

            Gauge subscribersGauge = registry.find("ai4j.harness.hub.sse.subscribers").gauge();
            Assert.assertNotNull("Expected ai4j.harness.hub.sse.subscribers gauge", subscribersGauge);
            Assert.assertEquals(0.0d, subscribersGauge.value(), 0.0001d);

            Gauge degradedGauge = registry.find("ai4j.harness.hub.sse.fanout.degraded").gauge();
            Assert.assertNotNull("Expected ai4j.harness.hub.sse.fanout.degraded live gauge", degradedGauge);
            Assert.assertEquals(0.0d, degradedGauge.value(), 0.0001d);

            // Runtime Redis outage -> live gauge flips 0.0 -> 1.0 -> 0.0 on recovery
            liveMode.set(HarnessSseFanoutBridge.MODE_REDIS_DEGRADED);
            Assert.assertEquals(1.0d, degradedGauge.value(), 0.0001d);

            liveMode.set(HarnessSseFanoutBridge.MODE_REDIS_PUBSUB);
            Assert.assertEquals(0.0d, degradedGauge.value(), 0.0001d);

            SseEmitter emitter = sseHub.subscribe("tenant-a", null);
            Assert.assertNotNull(emitter);
            Assert.assertEquals(1.0d, subscribersGauge.value(), 0.0001d);

            sseHub.destroy();
            Assert.assertEquals(0.0d, subscribersGauge.value(), 0.0001d);
        } finally {
            sseHub.destroy();
            registry.close();
        }
    }

    @Test
    public void fallsBackToLocalOnlyWhenSseHubBeanIsAbsent() {
        HarnessHubObservabilityConfiguration config = new HarnessHubObservabilityConfiguration();
        HarnessHubStorageInfo storageInfo = new HarnessHubStorageInfo(
                "h2-file", "H2_PG_MODE", "jdbc:h2:file:/tmp/hub", "/tmp/hub");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        try {
            MeterBinder binder = config.harnessHubInfoMeterBinder(storageInfo, new HarnessHubProperties(), singleProvider(null));
            binder.bindTo(registry);

            Gauge statusGauge = registry.find("ai4j.harness.hub.status")
                    .tag("sse_fanout_mode", HarnessSseFanoutBridge.MODE_LOCAL_ONLY)
                    .gauge();
            Assert.assertNotNull(statusGauge);
            Assert.assertEquals(1.0d, statusGauge.value(), 0.0001d);

            Gauge subscribersGauge = registry.find("ai4j.harness.hub.sse.subscribers").gauge();
            Assert.assertNotNull(subscribersGauge);
            Assert.assertEquals(0.0d, subscribersGauge.value(), 0.0001d);

            Gauge degradedGauge = registry.find("ai4j.harness.hub.sse.fanout.degraded").gauge();
            Assert.assertNotNull(degradedGauge);
            Assert.assertEquals(0.0d, degradedGauge.value(), 0.0001d);
        } finally {
            registry.close();
        }
    }

    @Test
    public void prometheusScrapeExportsHttpHistogramBucketsAndLiveDegradedGauge() throws Exception {
        Path tempRoot = Files.createTempDirectory("ai4j-hub-obs-");
        ConfigurableApplicationContext ctx = null;
        try {
            HarnessHubCliArgs cli = HarnessHubCliArgs.parse(new String[]{
                    "--server.port=0",
                    "--no-ui",
                    "--ai4j.harness.hub.data-dir=" + tempRoot.resolve("data").toAbsolutePath()
            });
            ctx = SpringApplication.run(HarnessHubApplication.class, cli.toSpringArgsArray());
            String portStr = ctx.getEnvironment().getProperty("local.server.port");
            Assert.assertNotNull("Expected resolved local.server.port", portStr);
            int port = Integer.parseInt(portStr);

            // Trigger a completed HTTP request so http.server.requests histogram buckets are populated
            String authBody = httpGet("http://127.0.0.1:" + port + "/api/auth/methods");
            Assert.assertTrue(authBody.contains("auth-local"));

            String scrape = httpGet("http://127.0.0.1:" + port + "/actuator/prometheus");
            Assert.assertTrue("Expected http_server_requests_seconds_bucket histogram in /actuator/prometheus",
                    scrape.contains("http_server_requests_seconds_bucket"));
            Assert.assertTrue("Expected ai4j_harness_hub_sse_fanout_degraded gauge in /actuator/prometheus",
                    scrape.contains("ai4j_harness_hub_sse_fanout_degraded 0.0"));
            Assert.assertTrue("Expected backwards-compatible ai4j_harness_hub_status gauge",
                    scrape.contains("ai4j_harness_hub_status"));
        } finally {
            if (ctx != null) {
                ctx.close();
            }
            deleteRecursively(tempRoot);
        }
    }

    private static String httpGet(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        try {
            int status = conn.getResponseCode();
            Assert.assertEquals("Expected HTTP 200 from " + urlStr, 200, status);
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            });
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void dockerComposeYamlParsesCleanlyAndDefinesHaProfileReplica() throws Exception {
        Path composePath = resolveRepoRoot().resolve("deploy").resolve("harness-hub").resolve("docker-compose.yml");
        Assert.assertTrue("Expected docker-compose.yml at " + composePath, Files.isRegularFile(composePath));

        Map<String, Object> root;
        try (InputStream in = Files.newInputStream(composePath)) {
            root = new Yaml().load(in);
        }
        Assert.assertNotNull(root);
        Map<String, Object> services = (Map<String, Object>) root.get("services");
        Assert.assertNotNull(services);
        Assert.assertTrue(services.containsKey("postgres"));
        Assert.assertTrue(services.containsKey("redis"));
        Assert.assertTrue(services.containsKey("ai4j-harness-hub"));
        Assert.assertTrue("Expected ha profile second replica harness-hub-2", services.containsKey("harness-hub-2"));

        Map<String, Object> primary = (Map<String, Object>) services.get("ai4j-harness-hub");
        Assert.assertNull("Default single-replica hub must remain profile-free for out-of-the-box up",
                primary.get("profiles"));

        Map<String, Object> replica2 = (Map<String, Object>) services.get("harness-hub-2");
        List<String> profiles = (List<String>) replica2.get("profiles");
        Assert.assertNotNull(profiles);
        Assert.assertTrue(profiles.contains("ha"));

        Map<String, Object> env2 = (Map<String, Object>) replica2.get("environment");
        String redisEnabled2 = String.valueOf(env2.get("AI4J_HARNESS_REDIS_ENABLED"));
        Assert.assertTrue("Expected HA replica Redis enabled by default, got: " + redisEnabled2,
                "true".equals(redisEnabled2) || "${AI4J_HARNESS_REDIS_ENABLED:-true}".equals(redisEnabled2));
        Assert.assertTrue(String.valueOf(env2.get("AI4J_HARNESS_DB_URL")).contains("jdbc:postgresql://postgres:5432/"));
    }

    private static Path resolveRepoRoot() throws URISyntaxException {
        URL location = HarnessHubApplication.class.getProtectionDomain().getCodeSource().getLocation();
        Path classesDir = location != null ? Paths.get(location.toURI()) : Paths.get("target", "classes").toAbsolutePath();
        // target/classes -> target -> ai4j-harness-hub -> repo root
        return classesDir.getParent().getParent().getParent();
    }

    private static ObjectProvider<HarnessCenterSseHub> singleProvider(final HarnessCenterSseHub value) {
        return new ObjectProvider<HarnessCenterSseHub>() {
            @Override
            public HarnessCenterSseHub getObject(Object... args) {
                return value;
            }

            @Override
            public HarnessCenterSseHub getIfAvailable() {
                return value;
            }

            @Override
            public HarnessCenterSseHub getIfUnique() {
                return value;
            }

            @Override
            public HarnessCenterSseHub getObject() {
                return value;
            }
        };
    }
}
