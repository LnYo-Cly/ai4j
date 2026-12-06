package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.plugin.redis.RedisClientAdapter;
import io.github.lnyocly.ai4j.plugin.redis.RedisHarnessLeaseNotifier;
import io.github.lnyocly.ai4j.plugin.redis.RedisHarnessSseFanout;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * Verifies multi-replica {@link HarnessCenterSseHub} cross-node SSE fanout via
 * {@link HarnessSseFanoutBridge}, strict tenant isolation, {@code seq}/{@code eventId}
 * idempotent deduplication, Redis outage degradation, {@code LOCAL_ONLY} zero-regression
 * behavior, and Boot 2/3/4 Spring auto-configuration wiring.
 */
public class HarnessCenterSseFanoutTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AiHarnessAutoConfiguration.class,
                    AiHarnessWebAutoConfiguration.class));

    @Test
    public void dualReplicaSseHubsDeliverCrossNodeWithTenantIsolationAndZeroBroadcastStorm() {
        InMemoryPubSubBus bus = new InMemoryPubSubBus();
        RedisHarnessSseFanout fanoutA = new RedisHarnessSseFanout(bus.newClient(), "ai4j:harness:sse:", "hub_a");
        RedisHarnessSseFanout fanoutB = new RedisHarnessSseFanout(bus.newClient(), "ai4j:harness:sse:", "hub_b");

        HarnessCenterSseHub hubA = new HarnessCenterSseHub(0L, adapt(fanoutA));
        HarnessCenterSseHub hubB = new HarnessCenterSseHub(0L, adapt(fanoutB));

        final List<Map<String, Object>> hubATenantA = new CopyOnWriteArrayList<Map<String, Object>>();
        final List<Map<String, Object>> hubBTenantA = new CopyOnWriteArrayList<Map<String, Object>>();
        final List<Map<String, Object>> hubBTenantB = new CopyOnWriteArrayList<Map<String, Object>>();
        final List<Map<String, Object>> hubBTenantC = new CopyOnWriteArrayList<Map<String, Object>>();

        try {
            Assert.assertEquals("hub_a", hubA.getReplicaId());
            Assert.assertEquals("hub_b", hubB.getReplicaId());
            Assert.assertEquals(HarnessSseFanoutBridge.MODE_REDIS_PUBSUB, hubA.getFanoutMode());
            Assert.assertEquals(HarnessSseFanoutBridge.MODE_REDIS_PUBSUB, hubB.getFanoutMode());

            hubA.subscribe("tenant-a", null, (eventName, frame) -> {
                if (!"connected".equals(eventName)) {
                    hubATenantA.add(frame);
                }
            });
            hubB.subscribe("tenant-a", null, (eventName, frame) -> {
                if (!"connected".equals(eventName)) {
                    hubBTenantA.add(frame);
                }
            });
            hubB.subscribe("tenant-b", null, (eventName, frame) -> {
                if (!"connected".equals(eventName)) {
                    hubBTenantB.add(frame);
                }
            });
            // Tenant C has a subscriber ONLY on Replica B (0 local subscribers on Replica A).
            hubB.subscribe("tenant-c", null, (eventName, frame) -> {
                if (!"connected".equals(eventName)) {
                    hubBTenantC.add(frame);
                }
            });

            HarnessEventRecord ev1 = HarnessEventRecord.builder()
                    .seq(1L).eventId("evt_1").entityType("TASK").entityId("task_1").eventType("task.created").build();
            HarnessEventRecord ev2 = HarnessEventRecord.builder()
                    .seq(2L).eventId("evt_2").entityType("TASK").entityId("task_1").eventType("task.updated").build();

            int localDelivered = hubA.publishEvents("tenant-a", Arrays.asList(ev1, ev2));
            Assert.assertEquals(2, localDelivered);

            // Both Replica A and Replica B tenant-a subscribers receive [seq=1, seq=2] exactly once.
            Assert.assertEquals(2, hubATenantA.size());
            Assert.assertEquals(Long.valueOf(1L), hubATenantA.get(0).get("seq"));
            Assert.assertEquals(Long.valueOf(2L), hubATenantA.get(1).get("seq"));

            Assert.assertEquals(2, hubBTenantA.size());
            Assert.assertEquals(Long.valueOf(1L), hubBTenantA.get(0).get("seq"));
            Assert.assertEquals(Long.valueOf(2L), hubBTenantA.get(1).get("seq"));

            // Tenant B MUST NEVER see Tenant A events.
            Assert.assertTrue("Cross-tenant leakage detected on Replica B", hubBTenantB.isEmpty());

            // Zero broadcast storm: Replica B's fanout must NEVER re-publish remote events back to Redis.
            Assert.assertEquals(1L, fanoutA.getPublishedCount());
            Assert.assertEquals(1L, fanoutA.getDroppedSelfEchoCount());
            Assert.assertEquals(0L, fanoutB.getPublishedCount());
            Assert.assertEquals(1L, fanoutB.getRemoteReceivedCount());

            // Publish for Tenant C on Replica A (which has 0 local subscribers) -> Replica B MUST still receive it!
            int localTenantC = hubA.publishEvent("tenant-c", "peer.message_received", "PEER_MESSAGE", "msg_1", 0L,
                    Collections.<String, Object>singletonMap("messageId", "msg_1"));
            Assert.assertEquals(0, localTenantC);
            Assert.assertEquals(1, hubBTenantC.size());
            Assert.assertEquals("peer.message_received", hubBTenantC.get(0).get("eventType"));
        } finally {
            hubA.destroy();
            hubB.destroy();
            fanoutA.close();
            fanoutB.close();
        }
        Assert.assertEquals(0, bus.activeSubscriptions());
    }

    @Test
    public void deduplicatesMonotonicSeqAndSyntheticZeroSeqEventIdsPerSubscriber() {
        HarnessCenterSseHub hub = new HarnessCenterSseHub(0L);
        final List<Map<String, Object>> received = new CopyOnWriteArrayList<Map<String, Object>>();
        try {
            HarnessEventRecord catchUp1 = HarnessEventRecord.builder()
                    .seq(1L).eventId("evt_1").eventType("task.created").build();
            HarnessEventRecord catchUp2 = HarnessEventRecord.builder()
                    .seq(2L).eventId("evt_2").eventType("task.updated").build();

            hub.subscribe("tenant-a", Arrays.asList(catchUp1, catchUp2), (name, frame) -> received.add(frame));
            Assert.assertEquals(2, received.size());

            // Duplicate / stale seq <= 2 must be dropped (both local and remote delivery).
            Assert.assertEquals(0, hub.publishEvents("tenant-a", Arrays.asList(catchUp1, catchUp2)));
            Assert.assertEquals(0, hub.deliverRemoteEvents("tenant-a", Collections.singletonList(catchUp2)));
            Assert.assertEquals(2, received.size());

            // Strictly newer seq=3 is delivered once; re-delivery of seq=3 is dropped.
            HarnessEventRecord seq3 = HarnessEventRecord.builder()
                    .seq(3L).eventId("evt_3").eventType("task.completed").build();
            Assert.assertEquals(1, hub.publishEvents("tenant-a", Collections.singletonList(seq3)));
            Assert.assertEquals(0, hub.deliverRemoteEvents("tenant-a", Collections.singletonList(seq3)));
            Assert.assertEquals(3, received.size());
            Assert.assertEquals(Long.valueOf(3L), received.get(2).get("seq"));

            // Synthetic seq=0 events deduplicate by eventId ring.
            HarnessEventRecord peer1 = HarnessEventRecord.builder()
                    .seq(0L).eventId("evt_peer_101").eventType("peer.message_received").build();
            HarnessEventRecord peer2 = HarnessEventRecord.builder()
                    .seq(0L).eventId("evt_peer_102").eventType("peer.message_received").build();
            Assert.assertEquals(1, hub.publishEvents("tenant-a", Collections.singletonList(peer1)));
            Assert.assertEquals(0, hub.deliverRemoteEvents("tenant-a", Collections.singletonList(peer1)));
            Assert.assertEquals(1, hub.deliverRemoteEvents("tenant-a", Collections.singletonList(peer2)));
            Assert.assertEquals(5, received.size());
            Assert.assertEquals("evt_peer_101", received.get(3).get("eventId"));
            Assert.assertEquals("evt_peer_102", received.get(4).get("eventId"));
        } finally {
            hub.destroy();
        }
    }

    @Test
    public void degradesGracefullyToLocalDeliveryOnRedisOutageAndRecovers() {
        InMemoryPubSubBus bus = new InMemoryPubSubBus();
        RedisHarnessSseFanout fanoutA = new RedisHarnessSseFanout(bus.newClient(), "ai4j:harness:sse:", "hub_a");
        RedisHarnessSseFanout fanoutB = new RedisHarnessSseFanout(bus.newClient(), "ai4j:harness:sse:", "hub_b");
        HarnessCenterSseHub hubA = new HarnessCenterSseHub(0L, adapt(fanoutA));
        HarnessCenterSseHub hubB = new HarnessCenterSseHub(0L, adapt(fanoutB));

        final List<Map<String, Object>> localA = new CopyOnWriteArrayList<Map<String, Object>>();
        final List<Map<String, Object>> remoteB = new CopyOnWriteArrayList<Map<String, Object>>();

        try {
            hubA.subscribe("tenant-a", null, (name, frame) -> {
                if (!"connected".equals(name)) {
                    localA.add(frame);
                }
            });
            hubB.subscribe("tenant-a", null, (name, frame) -> {
                if (!"connected".equals(name)) {
                    remoteB.add(frame);
                }
            });

            // Redis goes down: Hub A still delivers locally without error, enters REDIS_DEGRADED.
            bus.down.set(true);
            HarnessEventRecord ev1 = HarnessEventRecord.builder().seq(1L).eventId("evt_1").eventType("task.created").build();
            Assert.assertEquals(1, hubA.publishEvents("tenant-a", Collections.singletonList(ev1)));
            Assert.assertEquals(1, localA.size());
            Assert.assertTrue(remoteB.isEmpty());
            Assert.assertEquals(HarnessSseFanoutBridge.MODE_REDIS_DEGRADED, hubA.getFanoutMode());
            Assert.assertEquals(Boolean.TRUE, hubA.fanoutStatus().get("degraded"));

            // Redis recovers: Hub A returns to REDIS_PUBSUB and reaches Hub B again.
            bus.down.set(false);
            HarnessEventRecord ev2 = HarnessEventRecord.builder().seq(2L).eventId("evt_2").eventType("task.updated").build();
            Assert.assertEquals(1, hubA.publishEvents("tenant-a", Collections.singletonList(ev2)));
            Assert.assertEquals(HarnessSseFanoutBridge.MODE_REDIS_PUBSUB, hubA.getFanoutMode());
            Assert.assertEquals(Boolean.FALSE, hubA.fanoutStatus().get("degraded"));
            Assert.assertEquals(2, localA.size());
            Assert.assertEquals(1, remoteB.size());
            Assert.assertEquals(Long.valueOf(2L), remoteB.get(0).get("seq"));
        } finally {
            hubA.destroy();
            hubB.destroy();
            fanoutA.close();
            fanoutB.close();
        }
    }

    @Test
    public void localOnlyDefaultModeAndSpringAutoConfigurationWiringAcrossProfiles() throws Exception {
        // 1. Default no-Redis HarnessCenterSseHub remains LOCAL_ONLY with zero regressions.
        HarnessCenterSseHub standalone = new HarnessCenterSseHub();
        try {
            Assert.assertEquals(HarnessSseFanoutBridge.MODE_LOCAL_ONLY, standalone.getFanoutMode());
            Assert.assertNotNull(standalone.getReplicaId());
            Assert.assertEquals(Boolean.FALSE, standalone.fanoutStatus().get("degraded"));
            Assert.assertEquals(Integer.valueOf(0), standalone.fanoutStatus().get("subscribers"));
        } finally {
            standalone.destroy();
        }

        // 2. Spring auto-configuration wires RedisHarnessSseFanout & HarnessSseFanoutBridge when Redis enabled.
        File localDir1 = temporaryFolder.newFolder("sse-autoconf-redis");
        File blobDir1 = temporaryFolder.newFolder("sse-autoconf-redis-blobs");
        InMemoryPubSubBus bus = new InMemoryPubSubBus();
        contextRunner
                .withBean(RedisClientAdapter.class, bus::newClient)
                .withPropertyValues(
                        "ai4j.harness.local-directory=" + localDir1.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.blob.local-dir=" + blobDir1.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.web.enabled=true",
                        "ai4j.harness.redis.enabled=true",
                        "ai4j.harness.redis.sse-fanout-enabled=true",
                        "ai4j.harness.redis.sse-key-prefix=ai4j:custom:sse:")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    RedisHarnessSseFanout fanout = context.getBean(RedisHarnessSseFanout.class);
                    HarnessSseFanoutBridge bridge = context.getBean(HarnessSseFanoutBridge.class);
                    HarnessCenterSseHub hub = context.getBean(HarnessCenterSseHub.class);
                    Assert.assertEquals("ai4j:custom:sse:", fanout.getKeyPrefix());
                    Assert.assertEquals(fanout.getReplicaId(), bridge.getReplicaId());
                    Assert.assertEquals(fanout.getReplicaId(), hub.getReplicaId());
                    Assert.assertEquals(HarnessSseFanoutBridge.MODE_REDIS_PUBSUB, hub.getFanoutMode());
                });

        // 3. Disabling sse-fanout-enabled keeps Redis wake active while keeping SSE LOCAL_ONLY.
        File localDir2 = temporaryFolder.newFolder("sse-autoconf-disabled");
        File blobDir2 = temporaryFolder.newFolder("sse-autoconf-disabled-blobs");
        contextRunner
                .withBean(RedisClientAdapter.class, bus::newClient)
                .withPropertyValues(
                        "ai4j.harness.local-directory=" + localDir2.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.blob.local-dir=" + blobDir2.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.web.enabled=true",
                        "ai4j.harness.redis.enabled=true",
                        "ai4j.harness.redis.sse-fanout-enabled=false")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertNotNull(context.getBean(RedisHarnessLeaseNotifier.class));
                    Assert.assertEquals(0, context.getBeansOfType(RedisHarnessSseFanout.class).size());
                    Assert.assertEquals(0, context.getBeansOfType(HarnessSseFanoutBridge.class).size());
                    Assert.assertEquals(HarnessSseFanoutBridge.MODE_LOCAL_ONLY,
                            context.getBean(HarnessCenterSseHub.class).getFanoutMode());
                });

        // 4. Absence of ai4j-plugin-redis on classpath boots cleanly in LOCAL_ONLY mode.
        File localDir3 = temporaryFolder.newFolder("sse-autoconf-no-plugin");
        File blobDir3 = temporaryFolder.newFolder("sse-autoconf-no-plugin-blobs");
        contextRunner
                .withClassLoader(new FilteredClassLoader(RedisHarnessLeaseNotifier.class, RedisHarnessSseFanout.class))
                .withPropertyValues(
                        "ai4j.harness.local-directory=" + localDir3.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.blob.local-dir=" + blobDir3.getAbsolutePath().replace('\\', '/'),
                        "ai4j.harness.web.enabled=true",
                        "ai4j.harness.redis.enabled=true")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertEquals(0, context.getBeansOfType(HarnessSseFanoutBridge.class).size());
                    Assert.assertEquals(HarnessSseFanoutBridge.MODE_LOCAL_ONLY,
                            context.getBean(HarnessCenterSseHub.class).getFanoutMode());
                });

        // 5. Verify configuration metadata publishes new SSE fanout properties.
        try (InputStream in = AiHarnessAutoConfiguration.class.getClassLoader()
                .getResourceAsStream("META-INF/spring-configuration-metadata.json")) {
            Assert.assertNotNull(in);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            String json = new String(out.toByteArray(), StandardCharsets.UTF_8);
            Assert.assertTrue(json.contains("ai4j.harness.redis.sse-fanout-enabled"));
            Assert.assertTrue(json.contains("ai4j.harness.redis.sse-key-prefix"));
        }
    }

    private static HarnessSseFanoutBridge adapt(final RedisHarnessSseFanout fanout) {
        return new HarnessSseFanoutBridge() {
            @Override
            public String getReplicaId() {
                return fanout.getReplicaId();
            }

            @Override
            public String getMode() {
                return fanout.getMode();
            }

            @Override
            public void publish(String tenantId, List<HarnessEventRecord> events) {
                fanout.publish(tenantId, events);
            }

            @Override
            public AutoCloseable subscribe(BiConsumer<String, List<HarnessEventRecord>> remoteEventConsumer) {
                return fanout.subscribe(remoteEventConsumer);
            }

            @Override
            public Map<String, Object> statusSnapshot() {
                return fanout.statusSnapshot();
            }
        };
    }

    private static final class InMemoryPubSubBus {
        final AtomicBoolean down = new AtomicBoolean(false);
        private final List<SubEntry> subs = new CopyOnWriteArrayList<SubEntry>();

        int activeSubscriptions() {
            return subs.size();
        }

        RedisClientAdapter newClient() {
            return new RedisClientAdapter() {
                private void checkUp() {
                    if (down.get()) {
                        throw new IllegalStateException("Simulated Redis outage");
                    }
                }

                @Override
                public boolean supportsPubSubSubscribe() {
                    return true;
                }

                @Override
                public AutoCloseable psubscribe(String channelPattern, BiConsumer<String, String> messageHandler) {
                    checkUp();
                    SubEntry entry = new SubEntry(globToRegex(channelPattern), messageHandler);
                    subs.add(entry);
                    return () -> subs.remove(entry);
                }

                @Override
                public long publish(String channel, String message) {
                    checkUp();
                    long count = 0L;
                    for (SubEntry entry : subs) {
                        if (entry.regex.matcher(channel).matches()) {
                            entry.handler.accept(channel, message);
                            count++;
                        }
                    }
                    return count;
                }

                @Override public String get(String key) { checkUp(); return null; }
                @Override public void set(String key, String value) { checkUp(); }
                @Override public void setex(String key, long ttlSeconds, String value) { checkUp(); }
                @Override public boolean setIfAbsent(String key, String value, long ttlSeconds) { checkUp(); return true; }
                @Override public boolean del(String key) { checkUp(); return false; }
                @Override public boolean expire(String key, long ttlSeconds) { checkUp(); return false; }
                @Override public List<String> scanKeys(String pattern) { checkUp(); return Collections.emptyList(); }
                @Override public long rpush(String key, String... values) { checkUp(); return 0L; }
                @Override public List<String> lrange(String key, long start, long stop) { checkUp(); return Collections.emptyList(); }
                @Override public void ltrim(String key, long start, long stop) { checkUp(); }
                @Override public void hset(String key, String field, String value) { checkUp(); }
                @Override public String hget(String key, String field) { checkUp(); return null; }
                @Override public Map<String, String> hgetAll(String key) { checkUp(); return Collections.emptyMap(); }
                @Override public long hdel(String key, String... fields) { checkUp(); return 0L; }
                @Override public boolean ping() { checkUp(); return true; }
                @Override public void close() { }
            };
        }

        private static Pattern globToRegex(String glob) {
            StringBuilder regex = new StringBuilder("^");
            for (int i = 0; i < glob.length(); i++) {
                char c = glob.charAt(i);
                if (c == '*') {
                    regex.append(".*");
                } else if (c == '?') {
                    regex.append('.');
                } else {
                    regex.append(Pattern.quote(String.valueOf(c)));
                }
            }
            regex.append('$');
            return Pattern.compile(regex.toString());
        }

        private static final class SubEntry {
            final Pattern regex;
            final BiConsumer<String, String> handler;

            SubEntry(Pattern regex, BiConsumer<String, String> handler) {
                this.regex = regex;
                this.handler = handler;
            }
        }
    }
}
