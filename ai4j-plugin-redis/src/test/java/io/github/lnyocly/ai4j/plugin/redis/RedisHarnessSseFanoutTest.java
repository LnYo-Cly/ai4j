package io.github.lnyocly.ai4j.plugin.redis;

import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import org.junit.Assert;
import org.junit.Test;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisPubSub;

import java.lang.reflect.Method;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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

    @Test
    public void jedisLivePsubscribePmessageAndCloseKeepsJedisPoolHealthy() throws Exception {
        Set<Long> existingWorkerIds = snapshotPsubWorkerThreadIds();
        try (FakeRespPubSubServer server = new FakeRespPubSubServer(false, null)) {
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(1);
            poolConfig.setMaxIdle(1);
            JedisPool pool = new JedisPool(poolConfig, "127.0.0.1", server.getPort(), 2_000);
            try (JedisClientAdapter jedisAdapter = new JedisClientAdapter(pool, true)) {
                final CountDownLatch messageLatch = new CountDownLatch(1);
                final AtomicReference<String> receivedChannel = new AtomicReference<String>();
                final AtomicReference<String> receivedPayload = new AtomicReference<String>();

                AutoCloseable handle = jedisAdapter.psubscribe(
                        "ai4j:harness:sse:tenant:*:sse",
                        (channel, payload) -> {
                            receivedChannel.set(channel);
                            receivedPayload.set(payload);
                            messageLatch.countDown();
                        });
                Assert.assertTrue("Server must send PSUBSCRIBE ack",
                        server.awaitPsubscribeAck(3L, TimeUnit.SECONDS));
                Thread workerThread = findNewPsubWorkerThread(existingWorkerIds);
                Assert.assertNotNull("Expected active ai4j-redis-psub worker thread", workerThread);

                server.sendPMessage(
                        "ai4j:harness:sse:tenant:*:sse",
                        "ai4j:harness:sse:tenant:tenant-a:sse",
                        "{\"replicaId\":\"hub_peer\",\"tenantId\":\"tenant-a\"}");

                Assert.assertTrue("Subscriber must receive PMESSAGE payload",
                        messageLatch.await(3L, TimeUnit.SECONDS));
                Assert.assertEquals("ai4j:harness:sse:tenant:tenant-a:sse", receivedChannel.get());
                Assert.assertEquals("{\"replicaId\":\"hub_peer\",\"tenantId\":\"tenant-a\"}", receivedPayload.get());

                handle.close();
                handle.close();

                Assert.assertFalse("Worker thread must exit after graceful close", workerThread.isAlive());
                Assert.assertEquals("Server must observe graceful PUNSUBSCRIBE", 1, server.getPunsubscribeCount());
                Assert.assertEquals("No active connections may remain borrowed", 0, pool.getNumActive());
                Assert.assertEquals("Healthy socket must be returned once to JedisPool", 1, pool.getNumIdle());

                // Verify JedisPool health: borrowing and issuing PING reuses the exact pooled connection cleanly.
                try (Jedis borrowed = pool.getResource()) {
                    Assert.assertEquals("PONG", borrowed.ping());
                }
                Assert.assertTrue("JedisClientAdapter.ping() must succeed after close", jedisAdapter.ping());
                Assert.assertEquals("Exact pooled connection must be reused without corruption or double-close",
                        1, server.getAcceptedConnections());
            }
        }
    }

    @Test
    public void jedisCloseRacingBeforePsubscribeAckTriggersOnPSubscribePunsubscribe() throws Exception {
        Set<Long> existingWorkerIds = snapshotPsubWorkerThreadIds();
        final CountDownLatch releasePsubscribeAck = new CountDownLatch(1);
        try (FakeRespPubSubServer server = new FakeRespPubSubServer(false, releasePsubscribeAck)) {
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(1);
            poolConfig.setMaxIdle(1);
            JedisPool pool = new JedisPool(poolConfig, "127.0.0.1", server.getPort(), 2_000);
            try (JedisClientAdapter jedisAdapter = new JedisClientAdapter(pool, true)) {
                AutoCloseable handle = jedisAdapter.psubscribe(
                        "ai4j:harness:sse:tenant:*:sse",
                        (channel, payload) -> {
                        });
                Assert.assertTrue("Server must receive PSUBSCRIBE before close race",
                        server.awaitPsubscribe(3L, TimeUnit.SECONDS));
                Thread workerThread = findNewPsubWorkerThread(existingWorkerIds);
                Assert.assertNotNull("Expected active ai4j-redis-psub worker thread", workerThread);

                // Release PSUBSCRIBE ack shortly after close() sets closed=true so onPSubscribe observes the race.
                Thread releaser = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Thread.sleep(40L);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                        releasePsubscribeAck.countDown();
                    }
                }, "fake-resp-ack-releaser");
                releaser.setDaemon(true);
                releaser.start();

                handle.close();

                Assert.assertFalse("Worker thread must exit cleanly after startup-close race", workerThread.isAlive());
                Assert.assertEquals("onPSubscribe must send PUNSUBSCRIBE when close() raced before ack",
                        1, server.getPunsubscribeCount());
                Assert.assertTrue("JedisPool must remain healthy for PING after startup-close race",
                        jedisAdapter.ping());
                Assert.assertEquals("Pooled socket must remain reusable without double-close",
                        1, server.getAcceptedConnections());
            }
        }
    }

    @Test
    public void jedisStalledSocketCloseUnwindsCleanlyWithoutLeakingWorkerThread() throws Exception {
        Set<Long> existingWorkerIds = snapshotPsubWorkerThreadIds();
        try (FakeRespPubSubServer stalledServer = new FakeRespPubSubServer(true, null)) {
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(1);
            poolConfig.setMaxIdle(1);
            JedisPool pool = new JedisPool(poolConfig, "127.0.0.1", stalledServer.getPort(), 10_000);
            try (JedisClientAdapter jedisAdapter = new JedisClientAdapter(pool, true)) {
                AutoCloseable handle = jedisAdapter.psubscribe(
                        "ai4j:harness:sse:tenant:*:sse",
                        (channel, payload) -> {
                        });
                Assert.assertTrue("Stalled server must receive PSUBSCRIBE request",
                        stalledServer.awaitPsubscribe(3L, TimeUnit.SECONDS));
                Thread workerThread = findNewPsubWorkerThread(existingWorkerIds);
                Assert.assertNotNull("Expected active ai4j-redis-psub worker thread", workerThread);

                long startMs = System.currentTimeMillis();
                handle.close();
                long elapsedMs = System.currentTimeMillis() - startMs;

                Assert.assertTrue("Stalled socket close() must unwind well within timeout, took " + elapsedMs + " ms",
                        elapsedMs < 1_500L);
                Assert.assertFalse("Worker thread must not leak after stalled socket close()", workerThread.isAlive());
                Assert.assertEquals("Broken stalled connection must not remain active in pool",
                        0, pool.getNumActive());
                Assert.assertEquals("Broken stalled connection must be evicted, not returned idle to pool",
                        0, pool.getNumIdle());
            }
        }
    }

    @Test
    public void jedisPatternPubSubSupportsBothJedis4StringAndJedis5ErasedObjectCallbacks() throws Exception {
        AtomicBoolean closed = new AtomicBoolean(false);
        AtomicReference<JedisClientAdapter.ActivePubSub> attemptRef =
                new AtomicReference<JedisClientAdapter.ActivePubSub>();
        long[] backoffMs = new long[]{4_000L};
        final List<String> delivered = new CopyOnWriteArrayList<String>();

        JedisPubSub pubSub = JedisClientAdapter.createPatternPubSub(
                closed,
                attemptRef,
                backoffMs,
                (channel, message) -> delivered.add(channel + "|" + message));
        JedisClientAdapter.ActivePubSub attempt = new JedisClientAdapter.ActivePubSub(pubSub);
        attemptRef.set(attempt);

        // 1. Direct Jedis 4.x (String, ...) dispatch
        pubSub.onPSubscribe("ai4j:harness:sse:tenant:*:sse", 1);
        Assert.assertTrue("Direct String onPSubscribe must mark attempt subscribed", attempt.subscribed.get());
        Assert.assertEquals(250L, backoffMs[0]);

        pubSub.onPMessage(
                "ai4j:harness:sse:tenant:*:sse",
                "ai4j:harness:sse:tenant:tenant-a:sse",
                "{\"mode\":\"jedis4\"}");
        Assert.assertEquals(1, delivered.size());
        Assert.assertEquals("ai4j:harness:sse:tenant:tenant-a:sse|{\"mode\":\"jedis4\"}", delivered.get(0));

        pubSub.onPUnsubscribe("ai4j:harness:sse:tenant:*:sse", 0);
        Assert.assertFalse("Direct String onPUnsubscribe(0) must clear subscribed flag", attempt.subscribed.get());

        // 2. Reflective Jedis 5.x JedisPubSubBase<T> erased (Object, ...) dispatch
        backoffMs[0] = 8_000L;
        Method onPSubObj = pubSub.getClass().getMethod("onPSubscribe", Object.class, int.class);
        Method onPMessageObj = pubSub.getClass().getMethod("onPMessage", Object.class, Object.class, Object.class);
        Method onPUnsubObj = pubSub.getClass().getMethod("onPUnsubscribe", Object.class, int.class);

        onPSubObj.invoke(pubSub, "ai4j:harness:sse:tenant:*:sse", Integer.valueOf(1));
        Assert.assertTrue("Erased Object onPSubscribe must mark attempt subscribed", attempt.subscribed.get());
        Assert.assertEquals(250L, backoffMs[0]);

        onPMessageObj.invoke(
                pubSub,
                "ai4j:harness:sse:tenant:*:sse",
                new StringBuilder("ai4j:harness:sse:tenant:tenant-b:sse"),
                "{\"mode\":\"jedis5-erased\"}");
        Assert.assertEquals(2, delivered.size());
        Assert.assertEquals("ai4j:harness:sse:tenant:tenant-b:sse|{\"mode\":\"jedis5-erased\"}", delivered.get(1));

        onPUnsubObj.invoke(pubSub, "ai4j:harness:sse:tenant:*:sse", Integer.valueOf(0));
        Assert.assertFalse("Erased Object onPUnsubscribe(0) must clear subscribed flag", attempt.subscribed.get());
    }

    private static Set<Long> snapshotPsubWorkerThreadIds() {
        Set<Long> ids = new HashSet<Long>();
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().startsWith("ai4j-redis-psub-") && thread.isAlive()) {
                ids.add(Long.valueOf(thread.getId()));
            }
        }
        return ids;
    }

    private static Thread findNewPsubWorkerThread(Set<Long> existingIds) {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().startsWith("ai4j-redis-psub-")
                    && thread.isAlive()
                    && !existingIds.contains(Long.valueOf(thread.getId()))) {
                return thread;
            }
        }
        return null;
    }

    /** Minimal deterministic loopback RESP server for testing live &amp; stalled Jedis Pub/Sub lifecycles. */
    private static final class FakeRespPubSubServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final boolean stallAfterPsubscribe;
        private final CountDownLatch releasePsubscribeAck;
        private final AtomicBoolean stopped = new AtomicBoolean(false);
        private final AtomicInteger acceptedConnections = new AtomicInteger(0);
        private final AtomicInteger punsubscribeCount = new AtomicInteger(0);
        private final CountDownLatch psubscribeReceived = new CountDownLatch(1);
        private final CountDownLatch psubscribeAckSent = new CountDownLatch(1);
        private final List<Socket> clientSockets = new CopyOnWriteArrayList<Socket>();
        private final AtomicReference<OutputStream> activeSubscriberOut = new AtomicReference<OutputStream>();
        private final Object writeLock = new Object();
        private final Thread acceptThread;

        FakeRespPubSubServer(boolean stallAfterPsubscribe, CountDownLatch releasePsubscribeAck) throws IOException {
            this.stallAfterPsubscribe = stallAfterPsubscribe;
            this.releasePsubscribeAck = releasePsubscribeAck;
            this.serverSocket = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
            this.acceptThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop();
                }
            }, "fake-resp-accept");
            this.acceptThread.setDaemon(true);
            this.acceptThread.start();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        int getAcceptedConnections() {
            return acceptedConnections.get();
        }

        int getPunsubscribeCount() {
            return punsubscribeCount.get();
        }

        boolean awaitPsubscribe(long timeout, TimeUnit unit) throws InterruptedException {
            return psubscribeReceived.await(timeout, unit);
        }

        boolean awaitPsubscribeAck(long timeout, TimeUnit unit) throws InterruptedException {
            return psubscribeAckSent.await(timeout, unit);
        }

        void sendPMessage(String pattern, String channel, String payload) throws IOException {
            OutputStream out = activeSubscriberOut.get();
            Assert.assertNotNull("Active subscriber output stream must exist", out);
            synchronized (writeLock) {
                writeRespArray(out, "pmessage", pattern, channel, payload);
                out.flush();
            }
        }

        private void acceptLoop() {
            while (!stopped.get()) {
                try {
                    final Socket socket = serverSocket.accept();
                    acceptedConnections.incrementAndGet();
                    clientSockets.add(socket);
                    Thread handlerThread = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            handleClient(socket);
                        }
                    }, "fake-resp-client-" + acceptedConnections.get());
                    handlerThread.setDaemon(true);
                    handlerThread.start();
                } catch (IOException ex) {
                    if (stopped.get()) {
                        break;
                    }
                }
            }
        }

        private void handleClient(Socket socket) {
            try (Socket managed = socket) {
                BufferedInputStream in = new BufferedInputStream(managed.getInputStream());
                OutputStream out = managed.getOutputStream();
                String subscribedPattern = "*";
                while (!stopped.get()) {
                    List<String> command = readRespCommand(in);
                    if (command == null || command.isEmpty()) {
                        break;
                    }
                    String verb = command.get(0).toUpperCase(Locale.ROOT);
                    if ("PING".equals(verb)) {
                        synchronized (writeLock) {
                            out.write("+PONG\r\n".getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        }
                    } else if ("PSUBSCRIBE".equals(verb)) {
                        if (command.size() > 1) {
                            subscribedPattern = command.get(1);
                        }
                        activeSubscriberOut.set(out);
                        psubscribeReceived.countDown();
                        if (stallAfterPsubscribe) {
                            // Blackhole socket: keep connection open and never send any bytes until closed.
                            while (!stopped.get() && in.read() != -1) {
                                // Drain any client bytes without replying.
                            }
                            break;
                        }
                        if (releasePsubscribeAck != null) {
                            try {
                                releasePsubscribeAck.await(2L, TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                        synchronized (writeLock) {
                            writeRespSubscribeReply(out, "psubscribe", subscribedPattern, 1);
                            out.flush();
                        }
                        psubscribeAckSent.countDown();
                    } else if ("PUNSUBSCRIBE".equals(verb)) {
                        punsubscribeCount.incrementAndGet();
                        synchronized (writeLock) {
                            writeRespSubscribeReply(out, "punsubscribe", subscribedPattern, 0);
                            out.flush();
                        }
                    } else {
                        synchronized (writeLock) {
                            out.write("+OK\r\n".getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        }
                    }
                }
            } catch (IOException ignored) {
                // Client disconnected or server closed.
            }
        }

        private static List<String> readRespCommand(InputStream in) throws IOException {
            String header = readLine(in);
            if (header == null) {
                return null;
            }
            if (!header.startsWith("*")) {
                return Collections.singletonList(header.trim());
            }
            int count = Integer.parseInt(header.substring(1).trim());
            List<String> args = new ArrayList<String>(count);
            for (int i = 0; i < count; i++) {
                String lenLine = readLine(in);
                if (lenLine == null || !lenLine.startsWith("$")) {
                    return null;
                }
                int len = Integer.parseInt(lenLine.substring(1).trim());
                byte[] buf = new byte[len];
                int offset = 0;
                while (offset < len) {
                    int read = in.read(buf, offset, len - offset);
                    if (read < 0) {
                        return null;
                    }
                    offset += read;
                }
                // Consume trailing CRLF
                if (in.read() < 0 || in.read() < 0) {
                    return null;
                }
                args.add(new String(buf, StandardCharsets.UTF_8));
            }
            return args;
        }

        private static String readLine(InputStream in) throws IOException {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            int prev = -1;
            int ch;
            while ((ch = in.read()) != -1) {
                if (ch == '\n' && prev == '\r') {
                    byte[] raw = buffer.toByteArray();
                    return new String(raw, 0, raw.length - 1, StandardCharsets.UTF_8);
                }
                buffer.write(ch);
                prev = ch;
            }
            return buffer.size() == 0 ? null : new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }

        private static void writeRespSubscribeReply(OutputStream out, String type, String pattern, int count)
                throws IOException {
            out.write("*3\r\n".getBytes(StandardCharsets.UTF_8));
            writeBulkString(out, type);
            writeBulkString(out, pattern);
            out.write((":" + count + "\r\n").getBytes(StandardCharsets.UTF_8));
        }

        private static void writeRespArray(OutputStream out, String... items) throws IOException {
            out.write(("*" + items.length + "\r\n").getBytes(StandardCharsets.UTF_8));
            for (String item : items) {
                writeBulkString(out, item);
            }
        }

        private static void writeBulkString(OutputStream out, String value) throws IOException {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            out.write(("$" + bytes.length + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
            out.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void close() throws IOException {
            stopped.set(true);
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // Ignore close error.
            }
            for (Socket socket : clientSockets) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // Ignore close error.
                }
            }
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
