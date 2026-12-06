package io.github.lnyocly.ai4j.plugin.redis;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisPubSub;
import redis.clients.jedis.params.ScanParams;
import redis.clients.jedis.params.SetParams;
import redis.clients.jedis.resps.ScanResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * {@link RedisClientAdapter} backed by {@link JedisPool}.
 */
public class JedisClientAdapter implements RedisClientAdapter {

    private static final Logger log = LoggerFactory.getLogger(JedisClientAdapter.class);
    private static final AtomicLong SUBSCRIPTION_THREAD_SEQ = new AtomicLong(0L);
    private static final long INITIAL_RECONNECT_BACKOFF_MS = 250L;
    private static final long MAX_RECONNECT_BACKOFF_MS = 10_000L;
    private static final long CLOSE_JOIN_TIMEOUT_MS = 2_000L;

    private final JedisPool pool;
    private final boolean ownsPool;
    private final Set<AutoCloseable> activeSubscriptions =
            Collections.newSetFromMap(new ConcurrentHashMap<AutoCloseable, Boolean>());

    public JedisClientAdapter(RedisConfig config) {
        RedisConfig resolved = config == null ? RedisConfig.builder().build() : config;
        JedisPoolConfig poolConfig = new JedisPoolConfig();
        DefaultJedisClientConfig.Builder clientConfigBuilder = DefaultJedisClientConfig.builder()
                .connectionTimeoutMillis(resolved.getTimeoutMillis())
                .socketTimeoutMillis(resolved.getTimeoutMillis())
                .database(resolved.getDatabase())
                .ssl(resolved.isSsl());
        if (resolved.getUsername() != null) {
            clientConfigBuilder.user(resolved.getUsername());
        }
        if (resolved.getPassword() != null) {
            clientConfigBuilder.password(resolved.getPassword());
        }
        this.pool = new JedisPool(
                poolConfig,
                new HostAndPort(resolved.getHost(), resolved.getPort()),
                clientConfigBuilder.build()
        );
        this.ownsPool = true;
    }

    public JedisClientAdapter(JedisPool pool) {
        this(pool, false);
    }

    public JedisClientAdapter(JedisPool pool, boolean ownsPool) {
        if (pool == null) {
            throw new IllegalArgumentException("JedisPool must not be null");
        }
        this.pool = pool;
        this.ownsPool = ownsPool;
    }

    @Override
    public String get(String key) {
        try (Jedis jedis = pool.getResource()) {
            return jedis.get(key);
        }
    }

    @Override
    public void set(String key, String value) {
        try (Jedis jedis = pool.getResource()) {
            jedis.set(key, value);
        }
    }

    @Override
    public void setex(String key, long ttlSeconds, String value) {
        if (ttlSeconds <= 0L) {
            set(key, value);
            return;
        }
        try (Jedis jedis = pool.getResource()) {
            jedis.setex(key, ttlSeconds, value);
        }
    }

    @Override
    public boolean setIfAbsent(String key, String value, long ttlSeconds) {
        SetParams params = SetParams.setParams().nx();
        if (ttlSeconds > 0L) {
            params.ex(ttlSeconds);
        }
        try (Jedis jedis = pool.getResource()) {
            String reply = jedis.set(key, value, params);
            return "OK".equalsIgnoreCase(reply);
        }
    }

    @Override
    public boolean del(String key) {
        try (Jedis jedis = pool.getResource()) {
            return jedis.del(key) > 0L;
        }
    }

    @Override
    public boolean expire(String key, long ttlSeconds) {
        if (ttlSeconds <= 0L) {
            return false;
        }
        try (Jedis jedis = pool.getResource()) {
            return jedis.expire(key, ttlSeconds) > 0L;
        }
    }

    @Override
    public List<String> scanKeys(String pattern) {
        String match = pattern == null || pattern.trim().isEmpty() ? "*" : pattern;
        Set<String> keys = new LinkedHashSet<String>();
        ScanParams params = new ScanParams().match(match).count(200);
        String cursor = ScanParams.SCAN_POINTER_START;
        try (Jedis jedis = pool.getResource()) {
            do {
                ScanResult<String> result = jedis.scan(cursor, params);
                if (result.getResult() != null) {
                    keys.addAll(result.getResult());
                }
                cursor = result.getCursor();
            } while (!ScanParams.SCAN_POINTER_START.equals(cursor));
        }
        return new ArrayList<String>(keys);
    }

    @Override
    public long rpush(String key, String... values) {
        if (values == null || values.length == 0) {
            return 0L;
        }
        try (Jedis jedis = pool.getResource()) {
            return jedis.rpush(key, values);
        }
    }

    @Override
    public List<String> lrange(String key, long start, long stop) {
        try (Jedis jedis = pool.getResource()) {
            List<String> values = jedis.lrange(key, start, stop);
            return values == null ? Collections.<String>emptyList() : values;
        }
    }

    @Override
    public void ltrim(String key, long start, long stop) {
        try (Jedis jedis = pool.getResource()) {
            jedis.ltrim(key, start, stop);
        }
    }

    @Override
    public void hset(String key, String field, String value) {
        try (Jedis jedis = pool.getResource()) {
            jedis.hset(key, field, value);
        }
    }

    @Override
    public String hget(String key, String field) {
        try (Jedis jedis = pool.getResource()) {
            return jedis.hget(key, field);
        }
    }

    @Override
    public Map<String, String> hgetAll(String key) {
        try (Jedis jedis = pool.getResource()) {
            Map<String, String> map = jedis.hgetAll(key);
            return map == null ? Collections.<String, String>emptyMap() : map;
        }
    }

    @Override
    public long hdel(String key, String... fields) {
        if (fields == null || fields.length == 0) {
            return 0L;
        }
        try (Jedis jedis = pool.getResource()) {
            return jedis.hdel(key, fields);
        }
    }

    @Override
    public long publish(String channel, String message) {
        try (Jedis jedis = pool.getResource()) {
            return jedis.publish(channel, message);
        }
    }

    @Override
    public boolean supportsPubSubSubscribe() {
        return true;
    }

    @Override
    public AutoCloseable psubscribe(String channelPattern, BiConsumer<String, String> messageHandler) {
        if (channelPattern == null || channelPattern.trim().isEmpty()) {
            throw new IllegalArgumentException("channelPattern must not be blank");
        }
        if (messageHandler == null) {
            throw new IllegalArgumentException("messageHandler must not be null");
        }
        JedisPatternSubscription subscription = new JedisPatternSubscription(
                channelPattern.trim(),
                messageHandler);
        activeSubscriptions.add(subscription);
        subscription.start();
        return subscription;
    }

    @Override
    public boolean ping() {
        try (Jedis jedis = pool.getResource()) {
            return "PONG".equalsIgnoreCase(jedis.ping());
        }
    }

    @Override
    public void close() {
        List<AutoCloseable> subscriptions = new ArrayList<AutoCloseable>(activeSubscriptions);
        activeSubscriptions.clear();
        for (AutoCloseable subscription : subscriptions) {
            try {
                subscription.close();
            } catch (Exception ignored) {
                // Best-effort cleanup of Pub/Sub subscriptions before closing pool.
            }
        }
        if (ownsPool) {
            pool.close();
        }
    }

    private final class JedisPatternSubscription implements AutoCloseable {

        private final String pattern;
        private final BiConsumer<String, String> handler;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final AtomicReference<JedisPubSub> activePubSub = new AtomicReference<JedisPubSub>();
        private final AtomicReference<Jedis> activeJedis = new AtomicReference<Jedis>();
        private final Thread workerThread;

        private JedisPatternSubscription(String pattern, BiConsumer<String, String> handler) {
            this.pattern = pattern;
            this.handler = handler;
            this.workerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    runLoop();
                }
            }, "ai4j-redis-psub-" + SUBSCRIPTION_THREAD_SEQ.incrementAndGet());
            this.workerThread.setDaemon(true);
        }

        private void start() {
            workerThread.start();
        }

        private void runLoop() {
            final long[] backoffMs = new long[]{INITIAL_RECONNECT_BACKOFF_MS};
            while (!closed.get() && !pool.isClosed()) {
                Jedis jedis = null;
                try {
                    jedis = pool.getResource();
                    if (closed.get()) {
                        break;
                    }
                    JedisPubSub pubSub = new JedisPubSub() {
                        @Override
                        public void onPSubscribe(String subscribedPattern, int subscribedChannels) {
                            backoffMs[0] = INITIAL_RECONNECT_BACKOFF_MS;
                            log.debug("Redis psubscribe active on pattern '{}'", subscribedPattern);
                        }

                        @Override
                        public void onPMessage(String matchedPattern, String channel, String message) {
                            if (closed.get()) {
                                return;
                            }
                            try {
                                handler.accept(channel, message);
                            } catch (RuntimeException ex) {
                                log.warn("Redis Pub/Sub handler error on channel '{}': {}", channel, ex.getMessage());
                            }
                        }
                    };
                    activeJedis.set(jedis);
                    activePubSub.set(pubSub);
                    if (closed.get()) {
                        break;
                    }
                    jedis.psubscribe(pubSub, pattern);
                } catch (RuntimeException ex) {
                    if (closed.get() || pool.isClosed()) {
                        break;
                    }
                    log.warn("Redis psubscribe disconnected for pattern '{}'; retrying in {} ms: {}",
                            pattern, Long.valueOf(backoffMs[0]), ex.getMessage());
                } finally {
                    activePubSub.set(null);
                    activeJedis.set(null);
                    if (jedis != null) {
                        try {
                            jedis.close();
                        } catch (RuntimeException ignored) {
                            // Ignore teardown error on broken connection.
                        }
                    }
                }
                if (closed.get() || pool.isClosed()) {
                    break;
                }
                if (!sleepBackoff(backoffMs[0])) {
                    break;
                }
                backoffMs[0] = Math.min(MAX_RECONNECT_BACKOFF_MS, backoffMs[0] * 2L);
            }
            activeSubscriptions.remove(this);
        }

        private boolean sleepBackoff(long delayMs) {
            try {
                Thread.sleep(delayMs);
                return !closed.get();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            activeSubscriptions.remove(this);
            JedisPubSub pubSub = activePubSub.getAndSet(null);
            if (pubSub != null) {
                try {
                    if (pubSub.isSubscribed()) {
                        pubSub.punsubscribe();
                    }
                } catch (RuntimeException ignored) {
                    // Best-effort graceful punsubscribe.
                }
            }
            Jedis jedis = activeJedis.getAndSet(null);
            if (jedis != null) {
                try {
                    jedis.close();
                } catch (RuntimeException ignored) {
                    // Interrupts blocked socket read/connect if Redis is unreachable.
                }
            }
            workerThread.interrupt();
            if (Thread.currentThread() != workerThread) {
                try {
                    workerThread.join(CLOSE_JOIN_TIMEOUT_MS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
