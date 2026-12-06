package io.github.lnyocly.ai4j.plugin.redis;

import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import org.junit.Assert;
import org.junit.Test;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.net.ServerSocket;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * Verifies multi-replica tenant-isolated Redis Pub/Sub SSE fanout:
 * cross-replica delivery, self-echo suppression, fail-closed cross-tenant rejection,
 * Redis outage degradation &amp; automatic recovery, LOCAL_ONLY fallback, and clean resource teardown.
 */
public class RedisHarnessSseFanoutTest {

    @Test
    public void dualReplicaDeliverySelfEchoSuppressionAndZeroCredentialEnvelope() throws Exception {
        InMemoryPubSubBroker broker = new InMemoryPubSubBroker();
        RedisHarnessSseFanout replicaA = new RedisHarnessSseFanout(broker.newClient(), "ai4j:harness:sse:", "hub_replica_a");
        RedisHarnessSseFanout replicaB = new RedisHarnessSseFanout(broker.newClient(), "ai4j:harness:sse:", "hub_replica_b");

        final List<DeliveredBatch> receivedByA = new CopyOnWriteArrayList<DeliveredBatch>();
        final List<DeliveredBatch> receivedByB = new CopyOnWriteArrayList<DeliveredBatch>();

        try (AutoCloseable subA = replicaA.subscribe((tenant, events) -> receivedByA.add(new DeliveredBatch(tenant, events)));
             AutoCloseable subB = replicaB.subscribe((tenant, events) -> receivedByB.add(new DeliveredBatch(tenant, events)))) {

            Assert.assertEquals(RedisHarnessSseFanout.MODE_REDIS_PUBSUB, replicaA.getMode());
            Assert.assertEquals(RedisHarnessSseFanout.MODE_REDIS_PUBSUB, replicaB.getMode());
            Assert.assertEquals("ai4j:harness:sse:tenant:tenant-a:sse", replicaA.getTenantSseChannel("tenant-a"));
            Assert.assertEquals("ai4j:harness:sse:tenant:*:sse", replicaA.getSseChannelPattern());

            HarnessEventRecord ev1 = HarnessEventRecord.builder()
                    .seq(10L)
                    .eventId("evt_10")
                    .entityType("TASK")
                    .entityId("task_1")
                    .eventType("task.created")
                    .timestampEpochMs(1_700_000_010L)
                    .payload(Collections.<String, Object>singletonMap("title", "HA SSE"))
                    .build();
            HarnessEventRecord ev2 = HarnessEventRecord.builder()
                    .seq(11L)
                    .eventId("evt_11")
                    .entityType("TASK")
                    .entityId("task_1")
                    .eventType("task.updated")
                    .timestampEpochMs(1_700_000_011L)
                    .build();

            replicaA.publish("tenant-a", Arrays.asList(ev1, ev2));

            // Replica A suppresses its own echo; Replica B receives the remote batch cleanly.
            Assert.assertTrue("Replica A must drop its own self-echo", receivedByA.isEmpty());
            Assert.assertEquals(1, receivedByB.size());
            Assert.assertEquals("tenant-a", receivedByB.get(0).tenantId);
            Assert.assertEquals(2, receivedByB.get(0).events.size());
            Assert.assertEquals(10L, receivedByB.get(0).events.get(0).getSeq());
            Assert.assertEquals(11L, receivedByB.get(0).events.get(1).getSeq());

            // Verify counters & statusSnapshot contract.
            Map<String, Object> snapA = replicaA.statusSnapshot();
            Assert.assertEquals("hub_replica_a", snapA.get("replicaId"));
            Assert.assertEquals(RedisHarnessSseFanout.MODE_REDIS_PUBSUB, snapA.get("mode"));
            Assert.assertEquals(Boolean.FALSE, snapA.get("degraded"));
            Assert.assertEquals(Long.valueOf(1L), snapA.get("publishedCount"));
            Assert.assertEquals(Long.valueOf(0L), snapA.get("remoteReceivedCount"));
            Assert.assertEquals(Long.valueOf(1L), snapA.get("droppedSelfEchoCount"));
            Assert.assertEquals(Long.valueOf(0L), snapA.get("rejectedCrossTenantCount"));
            Assert.assertEquals(Long.valueOf(0L), snapA.get("publishFailureCount"));
            Assert.assertTrue(snapA.containsKey("lastError"));
            Assert.assertNull(snapA.get("lastError"));

            Map<String, Object> snapB = replicaB.statusSnapshot();
            Assert.assertEquals("hub_replica_b", snapB.get("replicaId"));
            Assert.assertEquals(Long.valueOf(1L), snapB.get("remoteReceivedCount"));
            Assert.assertEquals(Long.valueOf(0L), snapB.get("droppedSelfEchoCount"));

            // Verify published wire payload carries zero credentials.
            Assert.assertEquals(1, broker.publishedPayloads.size());
            String rawWire = broker.publishedPayloads.get(0);
            Assert.assertTrue(rawWire.contains("\"replicaId\":\"hub_replica_a\""));
            Assert.assertTrue(rawWire.contains("\"tenantId\":\"tenant-a\""));
            Assert.assertFalse(rawWire.contains("password"));
            Assert.assertFalse(rawWire.contains("Authorization"));
            Assert.assertFalse(rawWire.contains("Bearer "));
        } finally {
            replicaA.close();
            replicaB.close();
        }
        Assert.assertEquals("All subscriptions must be unregistered after close", 0, broker.activeSubscriberCount());
    }

    @Test
    public void rejectsForgedCrossTenantAndMalformedPayloadsFailClosed() throws Exception {
        InMemoryPubSubBroker broker = new InMemoryPubSubBroker();
        RedisClientAdapter rawPublisher = broker.newClient();
        RedisHarnessSseFanout replicaB = new RedisHarnessSseFanout(broker.newClient(), "ai4j:harness:sse:", "hub_b");
        final List<DeliveredBatch> delivered = new CopyOnWriteArrayList<DeliveredBatch>();

        try (AutoCloseable sub = replicaB.subscribe((tenant, events) -> delivered.add(new DeliveredBatch(tenant, events)))) {
            HarnessEventRecord forgedEvent = HarnessEventRecord.builder()
                    .seq(99L)
                    .eventId("evt_forged")
                    .eventType("task.created")
                    .build();

            // 1. Cross-tenant spoof: channel says tenant-a, envelope claims tenant-b -> MUST drop!
            RedisHarnessSseFanout.SseFanoutEnvelope crossTenantSpoof = new RedisHarnessSseFanout.SseFanoutEnvelope(
                    "hub_attacker", "tenant-b", System.currentTimeMillis(), Collections.singletonList(forgedEvent));
            rawPublisher.publish("ai4j:harness:sse:tenant:tenant-a:sse", JsonCodec.toJson(crossTenantSpoof));

            // 2. Missing envelope tenantId -> MUST drop!
            RedisHarnessSseFanout.SseFanoutEnvelope missingTenant = new RedisHarnessSseFanout.SseFanoutEnvelope(
                    "hub_attacker", "   ", System.currentTimeMillis(), Collections.singletonList(forgedEvent));
            rawPublisher.publish("ai4j:harness:sse:tenant:tenant-a:sse", JsonCodec.toJson(missingTenant));

            // 3. Malformed JSON -> MUST drop!
            rawPublisher.publish("ai4j:harness:sse:tenant:tenant-a:sse", "{not-valid-json");

            // 4. Empty payload -> MUST drop!
            rawPublisher.publish("ai4j:harness:sse:tenant:tenant-a:sse", "   ");

            // 5. Direct invalid channel -> MUST drop!
            replicaB.handleIncomingMessage("ai4j:harness:sse:bad-channel", JsonCodec.toJson(crossTenantSpoof),
                    (tenant, events) -> delivered.add(new DeliveredBatch(tenant, events)));

            Assert.assertTrue("No forged or malformed frames may ever be delivered", delivered.isEmpty());
            Assert.assertEquals(5L, replicaB.getRejectedCrossTenantCount());

            // 6. Publishing with blank tenantId fails closed with HarnessValidationException.
            try {
                replicaB.publish("  ", Collections.singletonList(forgedEvent));
                Assert.fail("Expected HarnessValidationException for blank tenantId");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(TenantContext.ERROR_TENANT_REQUIRED, expected.getErrorCode());
            }
        } finally {
            replicaB.close();
        }
    }

    @Test
    public void degradesWithoutThrowingOnRedisOutageAndRecoversAutomatically() throws Exception {
        InMemoryPubSubBroker broker = new InMemoryPubSubBroker();
        RedisHarnessSseFanout replicaA = new RedisHarnessSseFanout(broker.newClient(), "ai4j:harness:sse:", "hub_a");
        RedisHarnessSseFanout replicaB = new RedisHarnessSseFanout(broker.newClient(), "ai4j:harness:sse:", "hub_b");
        final List<DeliveredBatch> receivedByB = new CopyOnWriteArrayList<DeliveredBatch>();

        try (AutoCloseable subB = replicaB.subscribe((tenant, events) -> receivedByB.add(new DeliveredBatch(tenant, events)))) {
            HarnessEventRecord ev1 = HarnessEventRecord.builder().seq(1L).eventId("evt_1").eventType("task.created").build();
            HarnessEventRecord ev2 = HarnessEventRecord.builder().seq(2L).eventId("evt_2").eventType("task.updated").build();

            // Simulate Redis outage -> publish must NEVER throw; mode transitions to REDIS_DEGRADED.
            broker.down.set(true);
            replicaA.publish("tenant-a", Collections.singletonList(ev1));

            Assert.assertEquals(RedisHarnessSseFanout.MODE_REDIS_DEGRADED, replicaA.getMode());
            Assert.assertTrue(replicaA.isDegraded());
            Assert.assertEquals(1L, replicaA.getPublishFailureCount());
            Assert.assertNotNull(replicaA.getLastError());
            Assert.assertTrue(receivedByB.isEmpty());

            // Also verify initial subscribe while Redis is down degrades cleanly and auto-attaches on recovery.
            final List<DeliveredBatch> receivedByC = new CopyOnWriteArrayList<DeliveredBatch>();
            RedisHarnessSseFanout replicaC = new RedisHarnessSseFanout(broker.newClient(), "ai4j:harness:sse:", "hub_c");
            try (AutoCloseable subC = replicaC.subscribe((tenant, events) -> receivedByC.add(new DeliveredBatch(tenant, events)))) {
                Assert.assertEquals(RedisHarnessSseFanout.MODE_REDIS_DEGRADED, replicaC.getMode());

                // Redis recovers!
                broker.down.set(false);
                replicaC.publish("tenant-a", Collections.singletonList(ev1));
                Assert.assertEquals(RedisHarnessSseFanout.MODE_REDIS_PUBSUB, replicaC.getMode());
                Assert.assertNull(replicaC.getLastError());

                // Replica A publishes next event -> recovers automatically and reaches both B and C!
                replicaA.publish("tenant-a", Collections.singletonList(ev2));
                Assert.assertEquals(RedisHarnessSseFanout.MODE_REDIS_PUBSUB, replicaA.getMode());
                Assert.assertFalse(replicaA.isDegraded());
                Assert.assertNull(replicaA.getLastError());
                Assert.assertEquals(2, receivedByB.size());
                Assert.assertEquals(1, receivedByC.size());
                Assert.assertEquals(2L, receivedByC.get(0).events.get(0).getSeq());
            } finally {
                replicaC.close();
            }
        } finally {
            replicaA.close();
            replicaB.close();
        }
    }

    @Test
    public void fallsBackToLocalOnlyWhenPubSubUnsupportedOrDisabledAndClosesJedisGracefully() throws Exception {
        // Default InMemoryRedisClientAdapter does not override supportsPubSubSubscribe() -> false -> LOCAL_ONLY.
        InMemoryRedisClientAdapter basicAdapter = new InMemoryRedisClientAdapter();
        Assert.assertFalse(basicAdapter.supportsPubSubSubscribe());
        try {
            basicAdapter.psubscribe("ai4j:*", (ch, msg) -> {
            });
            Assert.fail("Expected UnsupportedOperationException from default psubscribe");
        } catch (UnsupportedOperationException expected) {
            // Expected default contract.
        }

        try (RedisHarnessSseFanout localFanout = new RedisHarnessSseFanout(basicAdapter, "ai4j:harness:sse:", "hub_local")) {
            Assert.assertEquals(RedisHarnessSseFanout.MODE_LOCAL_ONLY, localFanout.getMode());
            Assert.assertFalse(localFanout.isDegraded());
            try (AutoCloseable noop = localFanout.subscribe((tenant, events) -> {
            })) {
                localFanout.publish("tenant-a", Collections.singletonList(
                        HarnessEventRecord.builder().seq(1L).eventId("evt_1").eventType("task.created").build()));
            }
            Assert.assertEquals(0L, localFanout.getPublishedCount());
            Assert.assertTrue(basicAdapter.getPublishedMessages().isEmpty());
        }

        // Verify JedisClientAdapter advertises Pub/Sub support and shuts down its daemon thread cleanly.
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }
        JedisPoolConfig poolConfig = new JedisPoolConfig();
        JedisPool pool = new JedisPool(poolConfig, "127.0.0.1", unusedPort, 200);
        try (JedisClientAdapter jedisAdapter = new JedisClientAdapter(pool, true)) {
            Assert.assertTrue(jedisAdapter.supportsPubSubSubscribe());
            AutoCloseable handle = jedisAdapter.psubscribe("ai4j:harness:sse:tenant:*:sse", (ch, msg) -> {
            });
            // Wait briefly for daemon loop to enter connect/backoff, then close cleanly.
            Thread.sleep(100L);
            handle.close();
            // Idempotent second close must not fail.
            handle.close();
        }
    }

    private static final class DeliveredBatch {
        final String tenantId;
        final List<HarnessEventRecord> events;

        DeliveredBatch(String tenantId, List<HarnessEventRecord> events) {
            this.tenantId = tenantId;
            this.events = events;
        }
    }

    /** Thread-safe in-memory Redis Pub/Sub broker for deterministic multi-replica tests. */
    static final class InMemoryPubSubBroker {
        final AtomicBoolean down = new AtomicBoolean(false);
        final List<String> publishedPayloads = new CopyOnWriteArrayList<String>();
        private final List<PatternSubscription> subscriptions = new CopyOnWriteArrayList<PatternSubscription>();
        private final AtomicInteger subSeq = new AtomicInteger(0);

        int activeSubscriberCount() {
            return subscriptions.size();
        }

        RedisClientAdapter newClient() {
            return new BrokerClient();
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

        private final class PatternSubscription implements AutoCloseable {
            final int id = subSeq.incrementAndGet();
            final Pattern regex;
            final BiConsumer<String, String> handler;

            PatternSubscription(String pattern, BiConsumer<String, String> handler) {
                this.regex = globToRegex(pattern);
                this.handler = handler;
            }

            @Override
            public void close() {
                subscriptions.remove(this);
            }
        }

        private final class BrokerClient implements RedisClientAdapter {
            private final InMemoryRedisClientAdapter delegate = new InMemoryRedisClientAdapter();

            private void checkUp() {
                if (down.get()) {
                    throw new IllegalStateException("Simulated Redis connection refused");
                }
            }

            @Override
            public boolean supportsPubSubSubscribe() {
                return true;
            }

            @Override
            public AutoCloseable psubscribe(String channelPattern, BiConsumer<String, String> messageHandler) {
                checkUp();
                PatternSubscription sub = new PatternSubscription(channelPattern, messageHandler);
                subscriptions.add(sub);
                return sub;
            }

            @Override
            public long publish(String channel, String message) {
                checkUp();
                publishedPayloads.add(message);
                long delivered = 0L;
                for (PatternSubscription sub : subscriptions) {
                    if (sub.regex.matcher(channel).matches()) {
                        sub.handler.accept(channel, message);
                        delivered++;
                    }
                }
                return delivered;
            }

            @Override public String get(String key) { checkUp(); return delegate.get(key); }
            @Override public void set(String key, String value) { checkUp(); delegate.set(key, value); }
            @Override public void setex(String key, long ttlSeconds, String value) { checkUp(); delegate.setex(key, ttlSeconds, value); }
            @Override public boolean setIfAbsent(String key, String value, long ttlSeconds) { checkUp(); return delegate.setIfAbsent(key, value, ttlSeconds); }
            @Override public boolean del(String key) { checkUp(); return delegate.del(key); }
            @Override public boolean expire(String key, long ttlSeconds) { checkUp(); return delegate.expire(key, ttlSeconds); }
            @Override public List<String> scanKeys(String pattern) { checkUp(); return delegate.scanKeys(pattern); }
            @Override public long rpush(String key, String... values) { checkUp(); return delegate.rpush(key, values); }
            @Override public List<String> lrange(String key, long start, long stop) { checkUp(); return delegate.lrange(key, start, stop); }
            @Override public void ltrim(String key, long start, long stop) { checkUp(); delegate.ltrim(key, start, stop); }
            @Override public void hset(String key, String field, String value) { checkUp(); delegate.hset(key, field, value); }
            @Override public String hget(String key, String field) { checkUp(); return delegate.hget(key, field); }
            @Override public Map<String, String> hgetAll(String key) { checkUp(); return delegate.hgetAll(key); }
            @Override public long hdel(String key, String... fields) { checkUp(); return delegate.hdel(key, fields); }
            @Override public boolean ping() { checkUp(); return delegate.ping(); }
            @Override public void close() { delegate.close(); }
        }
    }
}
