package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Cohesive event journal collaborator managing durable event appends,
 * idempotent fenced mutations, event-stream tailing, and entity rebuilds.
 */
public final class HarnessEventJournal {

    private final HarnessStore store;
    private final HarnessActor defaultActor;

    public HarnessEventJournal(HarnessStore store, HarnessActor defaultActor) {
        if (store == null) {
            throw new IllegalArgumentException("Harness store is required");
        }
        this.store = store;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-agent"));
    }

    public HarnessEventRecord recordEvent(String type,
                                          String entityId,
                                          Map<String, Object> payload,
                                          HarnessActor actor) {
        final String eventType = HarnessSupport.requireText(type, "event type");
        final String eventEntityId = HarnessSupport.trimToNull(entityId);
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return HarnessIncrementalAccess.of(store).inWriteTransaction(ctx -> {
            String entityType = HarnessProjectionEngine.inferEntityType(eventType);
            HarnessEntityRecord matched = eventEntityId == null ? null : ctx.getEntity(entityType, eventEntityId);
            long version = matched == null ? 1L : matched.getEntityVersion();
            String snapshotJson = matched == null ? null : matched.getPayloadJson();
            return ctx.appendEvent(eventType, entityType, eventEntityId, version,
                    HarnessSupport.actorKey(effectiveActor, defaultActor),
                    HarnessSupport.copyMap(payload), snapshotJson, null).copy();
        });
    }

    public List<HarnessEventRecord> eventsSince(long afterSeq, int limit) {
        return HarnessEventUpcasterChain.standard()
                .upcastAll(HarnessIncrementalAccess.of(store).listEventsSince(afterSeq, limit));
    }

    public List<HarnessEventRecord> latestEvents(int limit) {
        return HarnessEventUpcasterChain.standard()
                .upcastAll(HarnessIncrementalAccess.of(store).listLatestEvents(limit));
    }

    public MutationReceipt appendEventAndProject(HarnessEventRecord event) {
        return appendEventAndProject(event, null, null);
    }

    public MutationReceipt appendEventAndProject(HarnessEventRecord event,
                                                 String entityStatus,
                                                 String entityPayloadJson) {
        if (event == null) {
            throw new HarnessValidationException("event record is required");
        }
        HarnessSupport.requireText(event.getEntityType(), "entity type");
        HarnessSupport.requireText(event.getEntityId(), "entity id");
        HarnessSupport.requireText(event.getEventType(), "event type");
        MutationReceipt receipt = HarnessIncrementalAccess.of(store).appendEventAndProject(
                event, entityStatus, entityPayloadJson);
        return receipt == null ? null : receipt.withComputedFacets();
    }

    public MutationReceipt executeFencedMutation(String entityType,
                                                 String entityId,
                                                 String eventType,
                                                 Long expectedVersion,
                                                 long writerEpoch,
                                                 String idempotencyKey,
                                                 Map<String, Object> payload,
                                                 HarnessActor actor) {
        HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        String payloadJson = payload == null ? "{}" : HarnessJson.toJson(payload);
        HarnessEventRecord event = HarnessEventRecord.builder()
                .eventId("evt_" + UUID.randomUUID().toString().replace("-", ""))
                .entityType(HarnessSupport.requireText(entityType, "entity type"))
                .entityId(HarnessSupport.requireText(entityId, "entity id"))
                .eventType(HarnessSupport.requireText(eventType, "event type"))
                .expectedVersion(expectedVersion)
                .writerEpoch(writerEpoch)
                .actor(HarnessSupport.actorKey(effectiveActor, defaultActor))
                .idempotencyKey(HarnessSupport.trimToNull(idempotencyKey))
                .timestampEpochMs(HarnessSupport.now())
                .payloadJson(payloadJson)
                .build();
        return appendEventAndProject(event, null, null);
    }

    public int rebuildEntitiesFromEvents() {
        return HarnessIncrementalAccess.of(store).rebuildEntitiesFromEvents();
    }

    synchronized WriterEpochFence claimFallbackEpoch(String nodeId, long expectedEpoch) {
        return HarnessIncrementalAccess.of(store).claimWriterEpoch(nodeId, expectedEpoch);
    }

    WriterEpochFence currentFallbackEpoch() {
        return HarnessIncrementalAccess.of(store).currentWriterEpoch();
    }

    public HarnessEventRecord addEvent(HarnessState state,
                                       String type,
                                       String entityId,
                                       HarnessActor actor,
                                       Map<String, Object> payload) {
        List<HarnessEventRecord> events = state.getEvents();
        long sequence = 1L;
        if (events != null && !events.isEmpty()) {
            sequence = events.get(events.size() - 1).getSequence() + 1L;
        }
        if (events == null) {
            events = new ArrayList<HarnessEventRecord>();
            state.setEvents(events);
        }
        HarnessEventRecord event = HarnessEventRecord.builder()
                .sequence(sequence)
                .eventId("evt_" + sequence + "_" + UUID.randomUUID().toString().replace("-", ""))
                .harnessId(state.getHarnessId())
                .entityType(HarnessProjectionEngine.inferEntityType(type))
                .entityId(entityId)
                .type(type)
                .actorId(HarnessSupport.actorKey(actor, defaultActor))
                .recordedAtEpochMs(HarnessSupport.now())
                .payload(HarnessSupport.copyMap(payload))
                .build();
        events.add(event);
        return event;
    }
}
