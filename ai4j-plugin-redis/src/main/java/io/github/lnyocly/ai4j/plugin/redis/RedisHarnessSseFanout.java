package io.github.lnyocly.ai4j.plugin.redis;

import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * Tenant-isolated multi-replica Redis Pub/Sub SSE event fanout broadcaster.
 *
 * <p>Events are published to strictly tenant-scoped channels
 * ({@code <keyPrefix>tenant:<tenantId>:sse}) using a zero-credential envelope
 * ({@code replicaId}, {@code tenantId}, {@code publishedAtEpochMs}, {@code events}).
 * Incoming remote frames fail closed whenever the channel tenant does not strictly
 * match the envelope tenant, silently drop self-echo frames matching the local
 * {@code replicaId}, and seamlessly degrade to {@link #MODE_REDIS_DEGRADED} on any
 * Redis outage without propagating exceptions to callers.</p>
 */
public class RedisHarnessSseFanout implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RedisHarnessSseFanout.class);

    public static final String DEFAULT_KEY_PREFIX = "ai4j:harness:sse:";
    public static final String MODE_LOCAL_ONLY = "LOCAL_ONLY";
    public static final String MODE_REDIS_PUBSUB = "REDIS_PUBSUB";
    public static final String MODE_REDIS_DEGRADED = "REDIS_DEGRADED";

    private static final String CHANNEL_TENANT_SEGMENT = "tenant:";
    private static final String CHANNEL_SUFFIX = ":sse";

    private final RedisClientAdapter client;
    private final String keyPrefix;
    private final String replicaId;
    private final boolean pubSubEnabled;

    private final AtomicBoolean degraded = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong publishedCount = new AtomicLong(0L);
    private final AtomicLong remoteReceivedCount = new AtomicLong(0L);
    private final AtomicLong droppedSelfEchoCount = new AtomicLong(0L);
    private final AtomicLong rejectedCrossTenantCount = new AtomicLong(0L);
    private final AtomicLong publishFailureCount = new AtomicLong(0L);
    private volatile String lastError;

    private final Set<ManagedSubscription> activeSubscriptions =
            Collections.newSetFromMap(new ConcurrentHashMap<ManagedSubscription, Boolean>());

    public RedisHarnessSseFanout(RedisClientAdapter client) {
        this(client, DEFAULT_KEY_PREFIX, null, true);
    }

    public RedisHarnessSseFanout(RedisClientAdapter client, String keyPrefix) {
        this(client, keyPrefix, null, true);
    }

    public RedisHarnessSseFanout(RedisClientAdapter client, String keyPrefix, String replicaId) {
        this(client, keyPrefix, replicaId, true);
    }

    public RedisHarnessSseFanout(RedisClientAdapter client,
                                 String keyPrefix,
                                 String replicaId,
                                 boolean enabled) {
        if (client == null) {
            throw new IllegalArgumentException("RedisClientAdapter must not be null");
        }
        this.client = client;
        this.keyPrefix = RedisConfig.normalizePrefix(keyPrefix, DEFAULT_KEY_PREFIX);
        this.replicaId = hasText(replicaId) ? replicaId.trim() : generateReplicaId();
        this.pubSubEnabled = enabled && client.supportsPubSubSubscribe();
    }

    public String getReplicaId() {
        return replicaId;
    }

    public String getKeyPrefix() {
        return keyPrefix;
    }

    /**
     * Returns the strictly tenant-isolated Pub/Sub channel:
     * {@code <keyPrefix>tenant:<tenantId>:sse}.
     */
    public String getTenantSseChannel(String tenantId) {
        String normalizedTenant = TenantContext.normalizeTenantId(tenantId);
        return keyPrefix + CHANNEL_TENANT_SEGMENT + normalizedTenant + CHANNEL_SUFFIX;
    }

    /**
     * Returns the Redis Pub/Sub pattern subscribed across all tenant SSE channels:
     * {@code <keyPrefix>tenant:*:sse}.
     */
    public String getSseChannelPattern() {
        return keyPrefix + CHANNEL_TENANT_SEGMENT + "*" + CHANNEL_SUFFIX;
    }

    public String getMode() {
        if (!pubSubEnabled) {
            return MODE_LOCAL_ONLY;
        }
        return degraded.get() ? MODE_REDIS_DEGRADED : MODE_REDIS_PUBSUB;
    }

    public boolean isDegraded() {
        return pubSubEnabled && degraded.get();
    }

    public long getPublishedCount() {
        return publishedCount.get();
    }

    public long getRemoteReceivedCount() {
        return remoteReceivedCount.get();
    }

    public long getDroppedSelfEchoCount() {
        return droppedSelfEchoCount.get();
    }

    public long getRejectedCrossTenantCount() {
        return rejectedCrossTenantCount.get();
    }

    public long getPublishFailureCount() {
        return publishFailureCount.get();
    }

    public String getLastError() {
        return lastError;
    }

    /**
     * Best-effort publishes a batch of tenant-scoped events to Redis Pub/Sub.
     *
     * <p>Never throws Redis/transport exceptions; on failure switches status to
     * {@link #MODE_REDIS_DEGRADED}, increments {@code publishFailureCount}, and
     * automatically recovers to {@link #MODE_REDIS_PUBSUB} once Redis succeeds again.</p>
     */
    public void publish(String tenantId, List<HarnessEventRecord> events) {
        if (closed.get() || events == null || events.isEmpty()) {
            return;
        }
        String normalizedTenant = TenantContext.normalizeTenantId(tenantId);
        if (!pubSubEnabled) {
            return;
        }
        List<HarnessEventRecord> sanitizedEvents = new ArrayList<HarnessEventRecord>(events.size());
        for (HarnessEventRecord event : events) {
            if (event != null) {
                sanitizedEvents.add(event);
            }
        }
        if (sanitizedEvents.isEmpty()) {
            return;
        }

        SseFanoutEnvelope envelope = new SseFanoutEnvelope(
                replicaId,
                normalizedTenant,
                System.currentTimeMillis(),
                sanitizedEvents);
        String channel = getTenantSseChannel(normalizedTenant);
        try {
            String payload = JsonCodec.toJson(envelope);
            client.publish(channel, payload);
            publishedCount.incrementAndGet();
            markRecoveredIfDegraded("publish");
            ensureDeferredSubscriptionsAttached();
        } catch (RuntimeException ex) {
            publishFailureCount.incrementAndGet();
            markDegraded("publish", ex);
        }
    }

    /**
     * Subscribes to remote tenant-isolated SSE fanout frames on {@link #getSseChannelPattern()}.
     *
     * <p>When Pub/Sub is disabled or unsupported by the adapter, returns a no-op handle in
     * {@link #MODE_LOCAL_ONLY} mode. If the underlying adapter throws during initial subscribe,
     * switches to {@link #MODE_REDIS_DEGRADED} and re-attaches automatically once Redis recovers.</p>
     */
    public AutoCloseable subscribe(final BiConsumer<String, List<HarnessEventRecord>> remoteEventConsumer) {
        if (remoteEventConsumer == null) {
            throw new IllegalArgumentException("remoteEventConsumer must not be null");
        }
        if (closed.get() || !pubSubEnabled) {
            return NO_OP_CLOSEABLE;
        }
        ManagedSubscription subscription = new ManagedSubscription(remoteEventConsumer);
        activeSubscriptions.add(subscription);
        subscription.tryAttach();
        return subscription;
    }

    /**
     * Returns an immutable-friendly status snapshot for diagnostics and observability.
     */
    public Map<String, Object> statusSnapshot() {
        Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("replicaId", replicaId);
        snapshot.put("mode", getMode());
        snapshot.put("degraded", Boolean.valueOf(isDegraded()));
        snapshot.put("publishedCount", Long.valueOf(publishedCount.get()));
        snapshot.put("remoteReceivedCount", Long.valueOf(remoteReceivedCount.get()));
        snapshot.put("droppedSelfEchoCount", Long.valueOf(droppedSelfEchoCount.get()));
        snapshot.put("rejectedCrossTenantCount", Long.valueOf(rejectedCrossTenantCount.get()));
        snapshot.put("publishFailureCount", Long.valueOf(publishFailureCount.get()));
        snapshot.put("lastError", lastError);
        return snapshot;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        List<ManagedSubscription> snapshot = new ArrayList<ManagedSubscription>(activeSubscriptions);
        activeSubscriptions.clear();
        for (ManagedSubscription subscription : snapshot) {
            subscription.close();
        }
    }

    void handleIncomingMessage(String channel,
                               String rawMessage,
                               BiConsumer<String, List<HarnessEventRecord>> consumer) {
        if (closed.get()) {
            return;
        }
        String channelTenant = extractTenantFromChannel(channel);
        if (channelTenant == null) {
            rejectedCrossTenantCount.incrementAndGet();
            log.warn("Rejected Redis SSE fanout message with invalid channel '{}'", channel);
            return;
        }
        if (!hasText(rawMessage)) {
            rejectedCrossTenantCount.incrementAndGet();
            log.warn("Rejected empty Redis SSE fanout payload on channel '{}'", channel);
            return;
        }

        SseFanoutEnvelope envelope;
        try {
            envelope = JsonCodec.fromJson(rawMessage, SseFanoutEnvelope.class);
        } catch (RuntimeException ex) {
            rejectedCrossTenantCount.incrementAndGet();
            log.warn("Rejected malformed Redis SSE fanout JSON on channel '{}': {}", channel, ex.getMessage());
            return;
        }
        if (envelope == null) {
            rejectedCrossTenantCount.incrementAndGet();
            return;
        }

        String envelopeTenant;
        try {
            envelopeTenant = TenantContext.normalizeTenantId(envelope.getTenantId());
        } catch (HarnessValidationException ex) {
            rejectedCrossTenantCount.incrementAndGet();
            log.warn("Rejected Redis SSE fanout message with invalid envelope tenantId on channel '{}'", channel);
            return;
        }

        // Fail-closed tenant boundary fence: channel tenant MUST strictly equal envelope tenant.
        if (!channelTenant.equals(envelopeTenant)) {
            rejectedCrossTenantCount.incrementAndGet();
            log.warn("Rejected cross-tenant Redis SSE fanout envelope: channelTenant='{}', envelopeTenant='{}'",
                    channelTenant, envelopeTenant);
            return;
        }

        // Self-echo suppression: discard frames emitted by this replica.
        if (hasText(envelope.getReplicaId()) && replicaId.equals(envelope.getReplicaId().trim())) {
            droppedSelfEchoCount.incrementAndGet();
            return;
        }

        List<HarnessEventRecord> rawEvents = envelope.getEvents();
        if (rawEvents == null || rawEvents.isEmpty()) {
            return;
        }
        List<HarnessEventRecord> validEvents = new ArrayList<HarnessEventRecord>(rawEvents.size());
        for (HarnessEventRecord event : rawEvents) {
            if (event != null) {
                validEvents.add(event);
            }
        }
        if (validEvents.isEmpty()) {
            return;
        }

        markRecoveredIfDegraded("subscribe");
        remoteReceivedCount.incrementAndGet();
        try {
            consumer.accept(channelTenant, Collections.unmodifiableList(validEvents));
        } catch (RuntimeException ex) {
            log.warn("Remote SSE event consumer failed for tenant '{}': {}", channelTenant, ex.getMessage());
        }
    }

    String extractTenantFromChannel(String channel) {
        if (!hasText(channel)) {
            return null;
        }
        String prefix = keyPrefix + CHANNEL_TENANT_SEGMENT;
        if (!channel.startsWith(prefix) || !channel.endsWith(CHANNEL_SUFFIX)) {
            return null;
        }
        int start = prefix.length();
        int end = channel.length() - CHANNEL_SUFFIX.length();
        if (end <= start) {
            return null;
        }
        String candidate = channel.substring(start, end);
        try {
            String normalized = TenantContext.normalizeTenantId(candidate);
            if (!getTenantSseChannel(normalized).equals(channel)) {
                return null;
            }
            return normalized;
        } catch (HarnessValidationException ex) {
            return null;
        }
    }

    private void ensureDeferredSubscriptionsAttached() {
        for (ManagedSubscription subscription : activeSubscriptions) {
            subscription.tryAttach();
        }
    }

    private void markDegraded(String operation, RuntimeException ex) {
        String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        lastError = message;
        if (degraded.compareAndSet(false, true)) {
            log.warn("Redis SSE fanout degraded to {} during {} (replicaId='{}'): {}",
                    MODE_REDIS_DEGRADED, operation, replicaId, message);
        } else {
            log.debug("Redis SSE fanout remains {} during {} (replicaId='{}'): {}",
                    MODE_REDIS_DEGRADED, operation, replicaId, message);
        }
    }

    private void markRecoveredIfDegraded(String operation) {
        if (degraded.compareAndSet(true, false)) {
            lastError = null;
            log.info("Redis SSE fanout recovered to {} during {} (replicaId='{}')",
                    MODE_REDIS_PUBSUB, operation, replicaId);
        }
    }

    private static String generateReplicaId() {
        return "hub_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static final AutoCloseable NO_OP_CLOSEABLE = new AutoCloseable() {
        @Override
        public void close() {
            // No-op handle for LOCAL_ONLY mode.
        }
    };

    private final class ManagedSubscription implements AutoCloseable {

        private final BiConsumer<String, List<HarnessEventRecord>> consumer;
        private final AtomicBoolean subscriptionClosed = new AtomicBoolean(false);
        private AutoCloseable delegate;

        private ManagedSubscription(BiConsumer<String, List<HarnessEventRecord>> consumer) {
            this.consumer = consumer;
        }

        private synchronized void tryAttach() {
            if (subscriptionClosed.get() || closed.get() || delegate != null) {
                return;
            }
            try {
                this.delegate = client.psubscribe(getSseChannelPattern(), new BiConsumer<String, String>() {
                    @Override
                    public void accept(String channel, String message) {
                        handleIncomingMessage(channel, message, consumer);
                    }
                });
                markRecoveredIfDegraded("psubscribe");
            } catch (RuntimeException ex) {
                markDegraded("psubscribe", ex);
            }
        }

        @Override
        public void close() {
            if (!subscriptionClosed.compareAndSet(false, true)) {
                return;
            }
            activeSubscriptions.remove(this);
            AutoCloseable toClose;
            synchronized (this) {
                toClose = this.delegate;
                this.delegate = null;
            }
            if (toClose != null) {
                try {
                    toClose.close();
                } catch (Exception ex) {
                    log.debug("Error closing Redis SSE fanout subscription: {}", ex.getMessage());
                }
            }
        }
    }

    /**
     * Zero-credential JSON envelope transported across Redis Pub/Sub between stateless Hub replicas.
     */
    public static class SseFanoutEnvelope {

        private String replicaId;
        private String tenantId;
        private long publishedAtEpochMs;
        private List<HarnessEventRecord> events;

        public SseFanoutEnvelope() {
        }

        public SseFanoutEnvelope(String replicaId,
                                 String tenantId,
                                 long publishedAtEpochMs,
                                 List<HarnessEventRecord> events) {
            this.replicaId = replicaId;
            this.tenantId = tenantId;
            this.publishedAtEpochMs = publishedAtEpochMs;
            this.events = events == null
                    ? Collections.<HarnessEventRecord>emptyList()
                    : new ArrayList<HarnessEventRecord>(events);
        }

        public String getReplicaId() {
            return replicaId;
        }

        public void setReplicaId(String replicaId) {
            this.replicaId = replicaId;
        }

        public String getTenantId() {
            return tenantId;
        }

        public void setTenantId(String tenantId) {
            this.tenantId = tenantId;
        }

        public long getPublishedAtEpochMs() {
            return publishedAtEpochMs;
        }

        public void setPublishedAtEpochMs(long publishedAtEpochMs) {
            this.publishedAtEpochMs = publishedAtEpochMs;
        }

        public List<HarnessEventRecord> getEvents() {
            return events;
        }

        public void setEvents(List<HarnessEventRecord> events) {
            this.events = events;
        }
    }
}
