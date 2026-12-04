package io.github.lnyocly.ai4j.plugin.redis;

import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class RedisTenantWakeAndDegradationTest {

    @Test
    public void isolatesWakeChannelsAndQueuesStrictlyPerTenant() {
        InMemoryRedisClientAdapter client = new InMemoryRedisClientAdapter();
        RedisHarnessLeaseNotifier notifier = new RedisHarnessLeaseNotifier(client, "ai4j:harness:lease:", 120L);

        Assert.assertEquals("ai4j:harness:lease:tenant:tenant-a:wake", notifier.getTenantWakeChannel("tenant-a"));
        Assert.assertEquals("ai4j:harness:lease:tenant:tenant-b:wake", notifier.getTenantWakeChannel("tenant-b"));

        RedisHarnessLeaseNotifier.WakeSignal wakeA = notifier.publishWake(
                "tenant-a", "exe-a-1", "scope-a", "node-a1", "execution.created");
        Assert.assertEquals("tenant-a", wakeA.getTenantId());
        Assert.assertEquals("exe-a-1", wakeA.getExecutionId());

        // Tenant B must NEVER see Tenant A's wake signals
        Assert.assertTrue(notifier.pollWakes("tenant-b", 10).isEmpty());

        // Published Pub/Sub channel must carry tenant-a prefix only
        Assert.assertEquals(1, client.getPublishedMessages().size());
        Assert.assertEquals("ai4j:harness:lease:tenant:tenant-a:wake",
                client.getPublishedMessages().get(0).channel);

        // Tenant A receives and consumes its own wake signal cleanly
        List<RedisHarnessLeaseNotifier.WakeSignal> polledA = notifier.pollWakes("tenant-a", 10);
        Assert.assertEquals(1, polledA.size());
        Assert.assertEquals("exe-a-1", polledA.get(0).getExecutionId());
        Assert.assertTrue(notifier.pollWakes("tenant-a", 10).isEmpty());

        // Blank or invalid tenantId must fail closed
        try {
            notifier.publishWake("   ", "exe-bad", "scope", null, "execution.created");
            Assert.fail("Expected HarnessValidationException for blank tenantId");
        } catch (HarnessValidationException expected) {
            Assert.assertEquals(TenantContext.ERROR_TENANT_REQUIRED, expected.getErrorCode());
        }

        try {
            notifier.publishWake("tenant-a", RedisHarnessLeaseNotifier.WakeSignal.builder()
                    .tenantId("tenant-b")
                    .executionId("exe-mismatch")
                    .build());
            Assert.fail("Expected IllegalArgumentException for mismatched signal tenantId");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("does not match"));
        }
    }

    @Test
    public void degradesToDbShortPollingWhenRedisFailsAndRecoversAutomatically() {
        final InMemoryRedisClientAdapter delegate = new InMemoryRedisClientAdapter();
        final AtomicBoolean redisDown = new AtomicBoolean(false);
        RedisClientAdapter flakyClient = new FlakyRedisClientAdapter(delegate, redisDown);

        RedisHarnessLeaseNotifier notifier = new RedisHarnessLeaseNotifier(flakyClient, "ai4j:harness:lease:", 60L);
        final AtomicLong clock = new AtomicLong(10_000L);
        final AtomicInteger dbPollCounter = new AtomicInteger(0);

        RedisWakeablePollCoordinator coordinator = new RedisWakeablePollCoordinator(
                notifier, "tenant-prod", 1_000L, 5_000L, 16, clock::get);

        // 1. Initial baseline poll executes DB check once in WAKE_ACCELERATED mode
        RedisWakeablePollCoordinator.PollCycleResult<String> initial =
                coordinator.pollOnce(() -> "db-poll-" + dbPollCounter.incrementAndGet());
        Assert.assertEquals(RedisWakeablePollCoordinator.Mode.WAKE_ACCELERATED, initial.getMode());
        Assert.assertTrue(initial.isDbPolled());
        Assert.assertFalse(initial.isDegraded());
        Assert.assertEquals(1, dbPollCounter.get());

        // 2. Within fallback interval with no wakes -> skips redundant DB poll
        clock.addAndGet(200L);
        RedisWakeablePollCoordinator.PollCycleResult<String> idle =
                coordinator.pollOnce(() -> "db-poll-" + dbPollCounter.incrementAndGet());
        Assert.assertFalse(idle.isDbPolled());
        Assert.assertEquals(1, dbPollCounter.get());

        // 3. Tenant wake arrives -> immediately triggers DB poll without waiting for fallback interval
        Assert.assertTrue(coordinator.tryPublishWake("exe-99", "scope-1", "node-1", "execution.created"));
        clock.addAndGet(50L);
        RedisWakeablePollCoordinator.PollCycleResult<String> woken =
                coordinator.pollOnce(() -> "db-poll-" + dbPollCounter.incrementAndGet());
        Assert.assertEquals(RedisWakeablePollCoordinator.Mode.WAKE_ACCELERATED, woken.getMode());
        Assert.assertTrue(woken.isTriggeredByWake());
        Assert.assertEquals(1, woken.getWakesConsumed());
        Assert.assertTrue(woken.isDbPolled());
        Assert.assertEquals(2, dbPollCounter.get());

        // 4. Redis goes down -> coordinator catches outage, degrades without throwing, and polls DB immediately
        redisDown.set(true);
        clock.addAndGet(100L);
        RedisWakeablePollCoordinator.PollCycleResult<String> degradedFirst =
                coordinator.pollOnce(() -> "db-poll-" + dbPollCounter.incrementAndGet());
        Assert.assertEquals(RedisWakeablePollCoordinator.Mode.DB_POLL_DEGRADED, degradedFirst.getMode());
        Assert.assertTrue(degradedFirst.isDegraded());
        Assert.assertTrue(degradedFirst.isDbPolled());
        Assert.assertNotNull(degradedFirst.getRedisError());
        Assert.assertEquals(1L, coordinator.getDegradedTransitions());
        Assert.assertEquals(3, dbPollCounter.get());

        // tryPublishWake must also swallow outage safely without throwing
        Assert.assertFalse(coordinator.tryPublishWake("exe-100", "scope-1", null, "execution.created"));

        // 5. While degraded, short DB polling continues every fallbackPollIntervalMs (1000ms)
        clock.addAndGet(1_000L);
        RedisWakeablePollCoordinator.PollCycleResult<String> degradedTick =
                coordinator.pollOnce(() -> "db-poll-" + dbPollCounter.incrementAndGet());
        Assert.assertEquals(RedisWakeablePollCoordinator.Mode.DB_POLL_DEGRADED, degradedTick.getMode());
        Assert.assertTrue(degradedTick.isDbPolled());
        Assert.assertEquals(4, dbPollCounter.get());

        // 6. Redis recovers -> after recoveryProbeIntervalMs, coordinator automatically switches back to WAKE_ACCELERATED
        redisDown.set(false);
        clock.addAndGet(5_000L);
        Assert.assertTrue(coordinator.tryPublishWake("exe-101", "scope-1", "node-1", "execution.created"));
        Assert.assertEquals(RedisWakeablePollCoordinator.Mode.WAKE_ACCELERATED, coordinator.getMode());
        Assert.assertEquals(1L, coordinator.getRecoveredTransitions());

        // Also test probe-driven recovery via pollOnce directly
        redisDown.set(true);
        clock.addAndGet(200L);
        coordinator.pollOnce(() -> "db-poll-" + dbPollCounter.incrementAndGet());
        Assert.assertTrue(coordinator.isDegraded());

        redisDown.set(false);
        notifier.publishWake("tenant-prod", "exe-102", "scope-1", "node-1", "execution.created");
        clock.addAndGet(5_100L);
        RedisWakeablePollCoordinator.PollCycleResult<String> recovered =
                coordinator.pollOnce(() -> "db-poll-" + dbPollCounter.incrementAndGet());
        Assert.assertEquals(RedisWakeablePollCoordinator.Mode.WAKE_ACCELERATED, recovered.getMode());
        Assert.assertFalse(recovered.isDegraded());
        Assert.assertTrue(recovered.isTriggeredByWake());
        Assert.assertEquals(2, recovered.getWakesConsumed());
        Assert.assertEquals("exe-101", recovered.getWakes().get(0).getExecutionId());
        Assert.assertEquals("exe-102", recovered.getWakes().get(1).getExecutionId());
        Assert.assertEquals(2L, coordinator.getRecoveredTransitions());
        Assert.assertNull(coordinator.getLastRedisError());

        Map<String, Object> snap = coordinator.statusSnapshot();
        Assert.assertEquals("WAKE_ACCELERATED", snap.get("mode"));
        Assert.assertEquals(Boolean.FALSE, snap.get("degraded"));
    }

    private static final class FlakyRedisClientAdapter implements RedisClientAdapter {
        private final RedisClientAdapter delegate;
        private final AtomicBoolean down;

        private FlakyRedisClientAdapter(RedisClientAdapter delegate, AtomicBoolean down) {
            this.delegate = delegate;
            this.down = down;
        }

        private void checkUp() {
            if (down.get()) {
                throw new IllegalStateException("Simulated Redis connection refused / timeout");
            }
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
        @Override public long publish(String channel, String message) { checkUp(); return delegate.publish(channel, message); }
        @Override public boolean ping() { checkUp(); return delegate.ping(); }
        @Override public void close() { delegate.close(); }
    }
}
