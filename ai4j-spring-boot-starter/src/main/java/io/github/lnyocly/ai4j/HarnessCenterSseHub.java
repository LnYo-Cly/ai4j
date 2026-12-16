package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * Strictly tenant-isolated Server-Sent Events (SSE) hub backed by Spring WebMVC
 * {@link SseEmitter} (zero {@code javax.servlet}/{@code jakarta.servlet} references).
 *
 * <p>Every subscriber bucket is keyed by normalized {@code tenantId}; events published
 * for tenant A are never delivered to subscribers authenticated under tenant B.
 * When wired with an optional {@link HarnessSseFanoutBridge}, events published on any
 * stateless Hub replica are broadcast to peer replicas with per-subscriber monotonic
 * {@code seq} and bounded {@code eventId} idempotent deduplication, falling back
 * seamlessly to local delivery whenever Redis is absent or degraded.</p>
 */
public class HarnessCenterSseHub implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(HarnessCenterSseHub.class);
    private static final int MAX_RECENT_EVENT_IDS = 512;
    private static final int FANOUT_QUEUE_CAPACITY = 4096;

    private final long defaultTimeoutMillis;
    private final HarnessSseFanoutBridge fanoutBridge;
    private final ExecutorService fanoutExecutor;
    private final String replicaId;
    private final AtomicReference<AutoCloseable> fanoutSubscription = new AtomicReference<AutoCloseable>();
    private final CopyOnWriteArrayList<BiConsumer<String, List<HarnessEventRecord>>> remoteEventListeners =
            new CopyOnWriteArrayList<BiConsumer<String, List<HarnessEventRecord>>>();
    private final Map<String, CopyOnWriteArrayList<TenantSubscriber>> subscribersByTenant =
            new ConcurrentHashMap<String, CopyOnWriteArrayList<TenantSubscriber>>();

    public HarnessCenterSseHub() {
        this(0L, null);
    }

    public HarnessCenterSseHub(long defaultTimeoutMillis) {
        this(defaultTimeoutMillis, null);
    }

    public HarnessCenterSseHub(long defaultTimeoutMillis, HarnessSseFanoutBridge fanoutBridge) {
        this(defaultTimeoutMillis, fanoutBridge, false);
    }

    public HarnessCenterSseHub(long defaultTimeoutMillis,
                               HarnessSseFanoutBridge fanoutBridge,
                               boolean asyncFanout) {
        this.defaultTimeoutMillis = Math.max(0L, defaultTimeoutMillis);
        this.fanoutBridge = fanoutBridge;
        String bridgeReplicaId = fanoutBridge == null ? null : fanoutBridge.getReplicaId();
        this.replicaId = hasText(bridgeReplicaId)
                ? bridgeReplicaId.trim()
                : "hub_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        this.fanoutExecutor = (fanoutBridge != null && asyncFanout) ? createFanoutExecutor(this.replicaId) : null;
        if (fanoutBridge != null) {
            try {
                AutoCloseable handle = fanoutBridge.subscribe(new BiConsumer<String, List<HarnessEventRecord>>() {
                    @Override
                    public void accept(String tenantId, List<HarnessEventRecord> remoteEvents) {
                        deliverRemoteEvents(tenantId, remoteEvents);
                    }
                });
                this.fanoutSubscription.set(handle);
            } catch (RuntimeException ex) {
                log.warn("Failed to attach HarnessCenterSseHub remote fanout subscription (continuing locally): {}",
                        ex.getMessage());
            }
        }
    }

    /**
     * Subscribes a caller authenticated under {@code tenantId}, immediately replaying any
     * incremental {@code catchUpEvents} before registering for live tenant-scoped broadcasts.
     */
    public SseEmitter subscribe(String tenantId, List<HarnessEventRecord> catchUpEvents) {
        return subscribe(tenantId, catchUpEvents, null);
    }

    /**
     * Subscribes a caller under {@code tenantId} with an optional delivery observer
     * (useful for deterministic in-process tests and metrics).
     */
    public SseEmitter subscribe(String tenantId,
                                List<HarnessEventRecord> catchUpEvents,
                                BiConsumer<String, Map<String, Object>> deliveryObserver) {
        return subscribe(tenantId, catchUpEvents, deliveryObserver, null);
    }

    /**
     * Subscribes a caller under {@code tenantId} with optional delivery observer and per-event
     * authorization/scope filter (re-evaluated on both catch-up and live broadcasts).
     */
    public SseEmitter subscribe(String tenantId,
                                List<HarnessEventRecord> catchUpEvents,
                                BiConsumer<String, Map<String, Object>> deliveryObserver,
                                Predicate<HarnessEventRecord> eventFilter) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final SseEmitter emitter = new SseEmitter(defaultTimeoutMillis);
        final TenantSubscriber subscriber = new TenantSubscriber(
                "sse_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                normTenant,
                emitter,
                deliveryObserver,
                eventFilter);

        final CopyOnWriteArrayList<TenantSubscriber> bucket = subscribersByTenant.computeIfAbsent(
                normTenant, key -> new CopyOnWriteArrayList<TenantSubscriber>());

        emitter.onCompletion(new Runnable() {
            @Override
            public void run() {
                removeSubscriber(normTenant, subscriber);
            }
        });
        emitter.onTimeout(new Runnable() {
            @Override
            public void run() {
                removeSubscriber(normTenant, subscriber);
                try {
                    emitter.complete();
                } catch (IllegalStateException ignored) {
                    // Already completed.
                }
            }
        });
        emitter.onError(new java.util.function.Consumer<Throwable>() {
            @Override
            public void accept(Throwable throwable) {
                removeSubscriber(normTenant, subscriber);
            }
        });

        // Send initial handshake frame or catch-up backlog strictly BEFORE registering in the live
        // subscriber bucket so concurrent publishEvents calls cannot interleave ahead of catch-up frames.
        boolean initialDelivered = true;
        if (catchUpEvents != null && !catchUpEvents.isEmpty()) {
            for (HarnessEventRecord event : catchUpEvents) {
                if (event == null) {
                    continue;
                }
                DeliveryOutcome outcome = deliverEventToSubscriber(subscriber, normTenant, event);
                if (outcome == DeliveryOutcome.FAILED) {
                    initialDelivered = false;
                    break;
                }
            }
        } else {
            Map<String, Object> hello = new LinkedHashMap<String, Object>();
            hello.put("tenantId", normTenant);
            hello.put("eventType", "connected");
            hello.put("timestampEpochMs", Long.valueOf(System.currentTimeMillis()));
            synchronized (subscriber) {
                initialDelivered = sendFrame(subscriber, normTenant, null, "connected", hello);
            }
        }

        if (initialDelivered) {
            bucket.add(subscriber);
        }

        return emitter;
    }

    /**
     * Registers a listener invoked whenever remote events arrive from a peer replica via
     * {@link #deliverRemoteEvents(String, List)} (used for instant cross-replica L1 cache invalidation).
     */
    public void addRemoteEventListener(BiConsumer<String, List<HarnessEventRecord>> listener) {
        if (listener != null) {
            remoteEventListeners.addIfAbsent(listener);
        }
    }

    /**
     * Returns {@code true} when either a cross-replica fanout bridge is active or at least one
     * local SSE subscriber is listening for {@code tenantId}. Callers can skip post-write
     * {@code eventsSince} reads when no consumer exists.
     */
    public boolean hasEventConsumers(String tenantId) {
        return fanoutBridge != null || subscriberCount(tenantId) > 0;
    }

    /**
     * Broadcasts incremental ledger events exclusively to subscribers bound to {@code tenantId},
     * then asynchronously fans them out to peer replicas via the optional {@link HarnessSseFanoutBridge}
     * so Redis network RTT never stalls HTTP write latency.
     *
     * @return number of successful local subscriber deliveries
     */
    public int publishEvents(String tenantId, List<HarnessEventRecord> events) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        if (events == null || events.isEmpty()) {
            return 0;
        }
        int delivered = deliverLocalEvents(normTenant, events);
        if (fanoutBridge != null) {
            final List<HarnessEventRecord> snapshot = Collections.unmodifiableList(
                    new java.util.ArrayList<HarnessEventRecord>(events));
            Runnable task = new Runnable() {
                @Override
                public void run() {
                    try {
                        fanoutBridge.publish(normTenant, snapshot);
                    } catch (RuntimeException ex) {
                        log.warn("Harness SSE fanout publish failed for tenant '{}' (local delivery unaffected): {}",
                                normTenant, ex.getMessage());
                    }
                }
            };
            if (fanoutExecutor != null && !fanoutExecutor.isShutdown()) {
                try {
                    fanoutExecutor.execute(task);
                } catch (RuntimeException ex) {
                    task.run();
                }
            } else {
                task.run();
            }
        }
        return delivered;
    }

    /**
     * Delivers remote events received from a peer Hub replica strictly to local subscribers
     * bound to {@code tenantId}. Notifies remote listeners (e.g., L1 cache invalidation) first,
     * and never re-publishes to {@link HarnessSseFanoutBridge}.
     *
     * @return number of successful local subscriber deliveries
     */
    public int deliverRemoteEvents(String tenantId, List<HarnessEventRecord> events) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        if (events == null || events.isEmpty()) {
            return 0;
        }
        for (BiConsumer<String, List<HarnessEventRecord>> listener : remoteEventListeners) {
            try {
                listener.accept(normTenant, events);
            } catch (RuntimeException ex) {
                log.warn("Harness SSE remote event listener failed for tenant '{}': {}", normTenant, ex.getMessage());
            }
        }
        return deliverLocalEvents(normTenant, events);
    }

    /** Broadcasts a synthetic control-plane event (e.g. node onboarding) strictly to {@code tenantId}. */
    public int publishEvent(String tenantId,
                            String eventType,
                            String entityType,
                            String entityId,
                            long seq,
                            Map<String, Object> payload) {
        HarnessEventRecord record = HarnessEventRecord.builder()
                .seq(seq)
                .eventId("evt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                .entityType(entityType)
                .entityId(entityId)
                .eventType(eventType)
                .timestampEpochMs(System.currentTimeMillis())
                .payload(payload == null ? Collections.<String, Object>emptyMap() : payload)
                .build();
        return publishEvents(tenantId, Collections.singletonList(record));
    }

    public String getReplicaId() {
        return replicaId;
    }

    public String getFanoutMode() {
        if (fanoutBridge == null) {
            return HarnessSseFanoutBridge.MODE_LOCAL_ONLY;
        }
        String mode = fanoutBridge.getMode();
        return hasText(mode) ? mode.trim() : HarnessSseFanoutBridge.MODE_LOCAL_ONLY;
    }

    public Map<String, Object> fanoutStatus() {
        Map<String, Object> status = new LinkedHashMap<String, Object>();
        status.put("replicaId", replicaId);
        status.put("mode", getFanoutMode());
        status.put("degraded", Boolean.valueOf(HarnessSseFanoutBridge.MODE_REDIS_DEGRADED.equals(getFanoutMode())));
        status.put("subscribers", Integer.valueOf(totalSubscriberCount()));
        if (fanoutBridge != null) {
            Map<String, Object> bridgeSnapshot = fanoutBridge.statusSnapshot();
            if (bridgeSnapshot != null && !bridgeSnapshot.isEmpty()) {
                status.putAll(bridgeSnapshot);
            }
        }
        status.put("subscribers", Integer.valueOf(totalSubscriberCount()));
        return status;
    }

    public int subscriberCount(String tenantId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        CopyOnWriteArrayList<TenantSubscriber> bucket = subscribersByTenant.get(normTenant);
        return bucket == null ? 0 : bucket.size();
    }

    public int totalSubscriberCount() {
        int total = 0;
        for (CopyOnWriteArrayList<TenantSubscriber> bucket : subscribersByTenant.values()) {
            total += bucket.size();
        }
        return total;
    }

    @Override
    public void destroy() {
        AutoCloseable handle = fanoutSubscription.getAndSet(null);
        if (handle != null) {
            try {
                handle.close();
            } catch (Exception ex) {
                log.debug("Error closing Harness SSE fanout subscription on shutdown: {}", ex.getMessage());
            }
        }
        if (fanoutExecutor != null) {
            fanoutExecutor.shutdown();
            try {
                if (!fanoutExecutor.awaitTermination(2L, TimeUnit.SECONDS)) {
                    fanoutExecutor.shutdownNow();
                }
            } catch (InterruptedException interrupted) {
                fanoutExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        for (Map.Entry<String, CopyOnWriteArrayList<TenantSubscriber>> entry : subscribersByTenant.entrySet()) {
            for (TenantSubscriber subscriber : entry.getValue()) {
                try {
                    subscriber.emitter.complete();
                } catch (RuntimeException ignored) {
                    // Best-effort shutdown cleanup.
                }
            }
        }
        subscribersByTenant.clear();
    }

    private int deliverLocalEvents(String normTenant, List<HarnessEventRecord> events) {
        CopyOnWriteArrayList<TenantSubscriber> bucket = subscribersByTenant.get(normTenant);
        if (bucket == null || bucket.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        for (HarnessEventRecord event : events) {
            if (event == null) {
                continue;
            }
            for (TenantSubscriber subscriber : bucket) {
                if (deliverEventToSubscriber(subscriber, normTenant, event) == DeliveryOutcome.DELIVERED) {
                    delivered++;
                }
            }
        }
        return delivered;
    }

    private DeliveryOutcome deliverEventToSubscriber(TenantSubscriber subscriber,
                                                     String targetTenantId,
                                                     HarnessEventRecord event) {
        // Hard defensive fence: never cross tenant boundaries even if invoked programmatically.
        if (!targetTenantId.equals(subscriber.tenantId)) {
            return DeliveryOutcome.FAILED;
        }
        if (subscriber.eventFilter != null && !subscriber.eventFilter.test(event)) {
            return DeliveryOutcome.SKIPPED_FILTERED;
        }
        Map<String, Object> frame = toEventEnvelope(targetTenantId, event);
        String sseEventId = event.getSeq() > 0L
                ? String.valueOf(event.getSeq())
                : (hasText(event.getEventId()) ? event.getEventId().trim() : null);
        String eventName = resolveEventName(event.getEventType());
        synchronized (subscriber) {
            if (!subscriber.shouldDeliver(event)) {
                return DeliveryOutcome.SKIPPED_DUPLICATE;
            }
            if (!sendFrame(subscriber, targetTenantId, sseEventId, eventName, frame)) {
                return DeliveryOutcome.FAILED;
            }
            subscriber.markDelivered(event);
            return DeliveryOutcome.DELIVERED;
        }
    }

    private boolean sendFrame(TenantSubscriber subscriber,
                              String targetTenantId,
                              String eventId,
                              String eventName,
                              Map<String, Object> frame) {
        if (!targetTenantId.equals(subscriber.tenantId)) {
            return false;
        }
        try {
            SseEmitter.SseEventBuilder builder = SseEmitter.event()
                    .name(eventName)
                    .data(frame, MediaType.APPLICATION_JSON);
            if (hasText(eventId)) {
                builder.id(eventId);
            }
            subscriber.emitter.send(builder);
            if (subscriber.observer != null) {
                subscriber.observer.accept(eventName,
                        Collections.unmodifiableMap(new LinkedHashMap<String, Object>(frame)));
            }
            return true;
        } catch (IOException | IllegalStateException ex) {
            log.debug("Removing closed Harness SSE subscriber {} for tenant '{}'", subscriber.id, targetTenantId);
            removeSubscriber(targetTenantId, subscriber);
            return false;
        }
    }

    private void removeSubscriber(String tenantId, TenantSubscriber subscriber) {
        CopyOnWriteArrayList<TenantSubscriber> bucket = subscribersByTenant.get(tenantId);
        if (bucket != null) {
            bucket.remove(subscriber);
            if (bucket.isEmpty()) {
                subscribersByTenant.remove(tenantId, bucket);
            }
        }
    }

    private static Map<String, Object> toEventEnvelope(String tenantId, HarnessEventRecord event) {
        Map<String, Object> frame = new LinkedHashMap<String, Object>();
        frame.put("tenantId", tenantId);
        frame.put("seq", Long.valueOf(event.getSeq()));
        frame.put("eventId", event.getEventId());
        frame.put("entityType", event.getEntityType());
        frame.put("entityId", event.getEntityId());
        frame.put("eventType", resolveEventName(event.getEventType()));
        frame.put("entityVersion", Long.valueOf(event.getEntityVersion()));
        frame.put("writerEpoch", Long.valueOf(event.getWriterEpoch()));
        frame.put("actor", event.getActor());
        frame.put("timestampEpochMs", Long.valueOf(event.getTimestampEpochMs()));
        frame.put("payload", event.getPayload() == null ? Collections.emptyMap() : event.getPayload());
        return frame;
    }

    private static String resolveEventName(String eventType) {
        if (!hasText(eventType)) {
            return "harness.event";
        }
        return eventType.trim();
    }

    private static ExecutorService createFanoutExecutor(final String replicaId) {
        return new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(FANOUT_QUEUE_CAPACITY),
                new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "ai4j-sse-fanout-" + replicaId);
                        t.setDaemon(true);
                        return t;
                    }
                },
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private enum DeliveryOutcome {
        DELIVERED,
        SKIPPED_DUPLICATE,
        SKIPPED_FILTERED,
        FAILED
    }

    private static final class TenantSubscriber {
        private final String id;
        private final String tenantId;
        private final SseEmitter emitter;
        private final BiConsumer<String, Map<String, Object>> observer;
        private final Predicate<HarnessEventRecord> eventFilter;
        private long lastDeliveredSeq = 0L;
        private final LinkedHashSet<String> recentEventIds = new LinkedHashSet<String>();

        private TenantSubscriber(String id,
                                 String tenantId,
                                 SseEmitter emitter,
                                 BiConsumer<String, Map<String, Object>> observer,
                                 Predicate<HarnessEventRecord> eventFilter) {
            this.id = id;
            this.tenantId = tenantId;
            this.emitter = emitter;
            this.observer = observer;
            this.eventFilter = eventFilter;
        }

        private boolean shouldDeliver(HarnessEventRecord event) {
            long seq = event.getSeq();
            if (seq > 0L) {
                return seq > lastDeliveredSeq;
            }
            String eventId = hasText(event.getEventId()) ? event.getEventId().trim() : null;
            return eventId == null || !recentEventIds.contains(eventId);
        }

        private void markDelivered(HarnessEventRecord event) {
            long seq = event.getSeq();
            if (seq > 0L) {
                if (seq > lastDeliveredSeq) {
                    lastDeliveredSeq = seq;
                }
                return;
            }
            String eventId = hasText(event.getEventId()) ? event.getEventId().trim() : null;
            if (eventId != null) {
                recentEventIds.add(eventId);
                if (recentEventIds.size() > MAX_RECENT_EVENT_IDS) {
                    Iterator<String> iterator = recentEventIds.iterator();
                    if (iterator.hasNext()) {
                        iterator.next();
                        iterator.remove();
                    }
                }
            }
        }
    }
}
