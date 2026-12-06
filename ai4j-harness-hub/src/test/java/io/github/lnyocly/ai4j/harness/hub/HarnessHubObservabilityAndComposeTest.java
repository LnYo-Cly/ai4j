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
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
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

        HarnessSseFanoutBridge stubRedisBridge = new HarnessSseFanoutBridge() {
            @Override
            public String getReplicaId() {
                return "hub_metrics_1";
            }

            @Override
            public String getMode() {
                return MODE_REDIS_PUBSUB;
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
        } finally {
            registry.close();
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
        Assert.assertEquals("true", String.valueOf(env2.get("AI4J_HARNESS_REDIS_ENABLED")));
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
