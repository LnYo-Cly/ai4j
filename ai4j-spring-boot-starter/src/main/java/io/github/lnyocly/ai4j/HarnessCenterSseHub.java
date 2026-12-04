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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * Strictly tenant-isolated Server-Sent Events (SSE) hub backed by Spring WebMVC
 * {@link SseEmitter} (zero {@code javax.servlet}/{@code jakarta.servlet} references).
 *
 * <p>Every subscriber bucket is keyed by normalized {@code tenantId}; events published
 * for tenant A are never delivered to subscribers authenticated under tenant B.</p>
 */
public class HarnessCenterSseHub implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(HarnessCenterSseHub.class);

    private final long defaultTimeoutMillis;
    private final Map<String, CopyOnWriteArrayList<TenantSubscriber>> subscribersByTenant =
            new ConcurrentHashMap<String, CopyOnWriteArrayList<TenantSubscriber>>();

    public HarnessCenterSseHub() {
        this(0L);
    }

    public HarnessCenterSseHub(long defaultTimeoutMillis) {
        this.defaultTimeoutMillis = Math.max(0L, defaultTimeoutMillis);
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
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final SseEmitter emitter = new SseEmitter(defaultTimeoutMillis);
        final TenantSubscriber subscriber = new TenantSubscriber(
                "sse_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                normTenant,
                emitter,
                deliveryObserver);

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
                Map<String, Object> frame = toEventEnvelope(normTenant, event);
                if (!deliverToSubscriber(subscriber, normTenant, String.valueOf(event.getSeq()),
                        resolveEventName(event.getEventType()), frame)) {
                    initialDelivered = false;
                    break;
                }
            }
        } else {
            Map<String, Object> hello = new LinkedHashMap<String, Object>();
            hello.put("tenantId", normTenant);
            hello.put("eventType", "connected");
            hello.put("timestampEpochMs", Long.valueOf(System.currentTimeMillis()));
            initialDelivered = deliverToSubscriber(subscriber, normTenant, null, "connected", hello);
        }

        if (initialDelivered) {
            bucket.add(subscriber);
        }

        return emitter;
    }

    /**
     * Broadcasts incremental ledger events exclusively to subscribers bound to {@code tenantId}.
     *
     * @return number of successful subscriber deliveries
     */
    public int publishEvents(String tenantId, List<HarnessEventRecord> events) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        if (events == null || events.isEmpty()) {
            return 0;
        }
        CopyOnWriteArrayList<TenantSubscriber> bucket = subscribersByTenant.get(normTenant);
        if (bucket == null || bucket.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        for (HarnessEventRecord event : events) {
            if (event == null) {
                continue;
            }
            Map<String, Object> frame = toEventEnvelope(normTenant, event);
            String eventId = event.getSeq() > 0L ? String.valueOf(event.getSeq()) : event.getEventId();
            String eventName = resolveEventName(event.getEventType());
            for (TenantSubscriber subscriber : bucket) {
                if (deliverToSubscriber(subscriber, normTenant, eventId, eventName, frame)) {
                    delivered++;
                }
            }
        }
        return delivered;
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

    private boolean deliverToSubscriber(TenantSubscriber subscriber,
                                        String targetTenantId,
                                        String eventId,
                                        String eventName,
                                        Map<String, Object> frame) {
        // Hard defensive fence: never cross tenant boundaries even if invoked programmatically.
        if (!targetTenantId.equals(subscriber.tenantId)) {
            return false;
        }
        try {
            SseEmitter.SseEventBuilder builder = SseEmitter.event()
                    .name(eventName)
                    .data(frame, MediaType.APPLICATION_JSON);
            if (eventId != null && !eventId.trim().isEmpty()) {
                builder.id(eventId);
            }
            subscriber.emitter.send(builder);
            if (subscriber.observer != null) {
                subscriber.observer.accept(eventName, Collections.unmodifiableMap(new LinkedHashMap<String, Object>(frame)));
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
        if (eventType == null || eventType.trim().isEmpty()) {
            return "harness.event";
        }
        return eventType.trim();
    }

    private static final class TenantSubscriber {
        private final String id;
        private final String tenantId;
        private final SseEmitter emitter;
        private final BiConsumer<String, Map<String, Object>> observer;

        private TenantSubscriber(String id,
                                 String tenantId,
                                 SseEmitter emitter,
                                 BiConsumer<String, Map<String, Object>> observer) {
            this.id = id;
            this.tenantId = tenantId;
            this.emitter = emitter;
            this.observer = observer;
        }
    }
}
