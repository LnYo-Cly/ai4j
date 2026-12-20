package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ordered, deterministic, idempotent executor for {@link HarnessEventUpcaster}
 * steps. Reading, replay, and archive restore boundaries call {@link #upcast}
 * so physical persisted events are never rewritten in place.
 */
public final class HarnessEventUpcasterChain {

    private static final HarnessEventUpcasterChain STANDARD = new HarnessEventUpcasterChain(
            Collections.<HarnessEventUpcaster>singletonList(new LegacyEventV1ToV2Upcaster()));

    private final List<HarnessEventUpcaster> upcasters;
    private final int targetVersion;
    private final Map<Integer, HarnessEventUpcaster> byFromVersion;

    private HarnessEventUpcasterChain(List<HarnessEventUpcaster> steps) {
        List<HarnessEventUpcaster> ordered = steps == null
                ? Collections.<HarnessEventUpcaster>emptyList()
                : new ArrayList<HarnessEventUpcaster>(steps);
        Collections.sort(ordered, new Comparator<HarnessEventUpcaster>() {
            @Override
            public int compare(HarnessEventUpcaster left, HarnessEventUpcaster right) {
                return Integer.compare(left.fromVersion(), right.fromVersion());
            }
        });
        Map<Integer, HarnessEventUpcaster> index = new LinkedHashMap<Integer, HarnessEventUpcaster>();
        int expectedFrom = ordered.isEmpty() ? 0 : ordered.get(0).fromVersion();
        int maxTo = expectedFrom;
        for (HarnessEventUpcaster step : ordered) {
            if (step == null) {
                throw new HarnessValidationException("event upcaster step must not be null");
            }
            int from = step.fromVersion();
            int to = step.toVersion();
            if (from < HarnessEventRecord.LEGACY_SCHEMA_VERSION || to <= from) {
                throw new HarnessValidationException("invalid event upcaster version range: "
                        + from + " -> " + to);
            }
            if (index.containsKey(Integer.valueOf(from))) {
                throw new HarnessValidationException("duplicate event upcaster for schema version " + from);
            }
            if (from != expectedFrom) {
                throw new HarnessValidationException("non-contiguous event upcaster chain: expected fromVersion "
                        + expectedFrom + " but found " + from);
            }
            index.put(Integer.valueOf(from), step);
            expectedFrom = to;
            maxTo = Math.max(maxTo, to);
        }
        this.upcasters = Collections.unmodifiableList(ordered);
        this.byFromVersion = Collections.unmodifiableMap(index);
        this.targetVersion = maxTo;
    }

    /** Builds a validated chain from {@code steps}; steps are sorted by {@code fromVersion}. */
    public static HarnessEventUpcasterChain of(List<HarnessEventUpcaster> steps) {
        return new HarnessEventUpcasterChain(steps);
    }

    /** Returns the frozen built-in chain covering all released event schema versions. */
    public static HarnessEventUpcasterChain standard() {
        return STANDARD;
    }

    /** Returns the highest schema version this chain knows how to produce. */
    public int targetVersion() {
        return targetVersion;
    }

    /** Returns the ordered upcaster steps of this chain. */
    public List<HarnessEventUpcaster> upcasters() {
        return upcasters;
    }

    /**
     * Returns an upgraded copy of {@code event}. Records already at or above the
     * target version are copied unchanged, so calling this twice is strictly
     * idempotent and never mutates the input.
     */
    public HarnessEventRecord upcast(HarnessEventRecord event) {
        if (event == null) {
            return null;
        }
        int version = event.getSchemaVersion();
        if (version >= targetVersion || upcasters.isEmpty()) {
            return event.toBuilder().build();
        }
        HarnessEventRecord current = event;
        while (version < targetVersion) {
            HarnessEventUpcaster step = byFromVersion.get(Integer.valueOf(version));
            if (step == null) {
                throw new HarnessValidationException("no HarnessEventUpcaster registered for schema version "
                        + version + " -> " + targetVersion);
            }
            HarnessEventRecord next = step.upcast(current);
            if (next == null) {
                throw new HarnessValidationException("event upcaster returned null for schema version "
                        + version + " -> " + step.toVersion());
            }
            next.setSchemaVersion(step.toVersion());
            int nextVersion = next.getSchemaVersion();
            if (nextVersion <= version) {
                throw new HarnessValidationException("event upcaster did not advance schema version from "
                        + version + " (got " + nextVersion + ")");
            }
            current = next;
            version = nextVersion;
        }
        return current;
    }

    /** Upgrades every record in {@code events} while preserving order. */
    public List<HarnessEventRecord> upcastAll(List<HarnessEventRecord> events) {
        if (events == null || events.isEmpty()) {
            return new ArrayList<HarnessEventRecord>();
        }
        List<HarnessEventRecord> upgraded = new ArrayList<HarnessEventRecord>(events.size());
        for (HarnessEventRecord event : events) {
            upgraded.add(upcast(event));
        }
        return upgraded;
    }

    /**
     * Built-in deterministic upgrade from legacy 1.x alias events to the 2.0 event
     * envelope. Only fills blank derived fields and never rewrites physical storage.
     * Legacy events without an explicit {@code entityVersion} keep {@code 0} so
     * projections increment the entity version once per event instead of pinning
     * every legacy event for the same entity to version 1.
     */
    static final class LegacyEventV1ToV2Upcaster implements HarnessEventUpcaster {

        @Override
        public int fromVersion() {
            return HarnessEventRecord.LEGACY_SCHEMA_VERSION;
        }

        @Override
        public int toVersion() {
            return HarnessEventRecord.CURRENT_SCHEMA_VERSION;
        }

        @Override
        public HarnessEventRecord upcast(HarnessEventRecord event) {
            if (event == null) {
                return null;
            }
            String entityType = HarnessSupport.trimToNull(event.getEntityType());
            if (entityType == null) {
                entityType = HarnessProjectionEngine.inferEntityType(event.getEventType());
            }
            String eventId = HarnessSupport.trimToNull(event.getEventId());
            if (eventId == null && event.getSeq() > 0L) {
                eventId = "evt_v1_" + event.getSeq();
            }
            String payloadJson = event.getPayloadJson();
            if (payloadJson == null || payloadJson.trim().isEmpty()) {
                Map<String, Object> payload = event.getPayload();
                payloadJson = payload == null || payload.isEmpty()
                        ? "{}" : HarnessJson.toJson(payload);
            }
            String eventType = HarnessSupport.trimToNull(event.getEventType());
            return event.toBuilder()
                    .eventId(eventId)
                    .entityType(entityType)
                    .eventType(eventType == null ? "event" : eventType)
                    .writerEpoch(Math.max(0L, event.getWriterEpoch()))
                    .payloadJson(payloadJson)
                    .schemaVersion(toVersion())
                    .build();
        }
    }
}