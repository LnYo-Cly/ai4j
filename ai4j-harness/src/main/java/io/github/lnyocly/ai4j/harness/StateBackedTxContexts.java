package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Package-private {@link HarnessIncrementalStore.ReadContext} and
 * {@link HarnessIncrementalStore.WriteContext} implementations used by
 * {@link StateBackedIncrementalStore}.
 */
final class StateBackedTxContexts {

    private StateBackedTxContexts() {
    }

    static final class ReadySlot {
        final String leaseId;
        final String executionId;
        final String taskId;
        final String scopeKey;
        final String targetNodeId;
        final int priority;
        final List<String> requiredTags;
        final long createdAtEpochMs;

        ReadySlot(String leaseId, String executionId, String taskId, String scopeKey,
                  String targetNodeId, int priority, List<String> requiredTags, long createdAtEpochMs) {
            this.leaseId = leaseId;
            this.executionId = executionId;
            this.taskId = taskId;
            this.scopeKey = scopeKey;
            this.targetNodeId = targetNodeId;
            this.priority = priority;
            this.requiredTags = HarnessSupport.copyList(requiredTags);
            this.createdAtEpochMs = createdAtEpochMs;
        }
    }

    static class StateReadContext implements HarnessIncrementalStore.ReadContext {
        final String tenantId;
        final String harnessId;
        final HarnessState state;
        final WriterEpochFence writerEpoch;
        final Map<String, Long> baseVersionOverrides;
        final Map<String, HarnessBlobRecord> baseBlobsById;

        StateReadContext(String tenantId,
                         String harnessId,
                         HarnessState state,
                         WriterEpochFence writerEpoch,
                         Map<String, Long> baseVersionOverrides,
                         Map<String, HarnessBlobRecord> baseBlobsById) {
            this.tenantId = tenantId;
            this.harnessId = harnessId;
            this.state = state;
            this.writerEpoch = writerEpoch;
            this.baseVersionOverrides = baseVersionOverrides;
            this.baseBlobsById = baseBlobsById;
        }

        Map<String, Long> effectiveVersions() { return baseVersionOverrides; }

        @Override public String getTenantId() { return tenantId; }
        @Override public String getHarnessId() { return harnessId; }
        @Override public long currentStateVersion() { return state.getVersion(); }
        @Override public long currentHeadSeq() { return maxEventSeq(state); }
        @Override public WriterEpochFence currentWriterEpoch() { return writerEpoch; }

        @Override
        public HarnessEntityRecord getEntity(String entityType, String entityId) {
            return StateBackedEntityOps.getEntity(tenantId, harnessId, state, entityType, entityId, effectiveVersions());
        }

        @Override
        public <T> T getEntityAs(String entityType, String entityId, Class<T> type) {
            HarnessEntityRecord rec = getEntity(entityType, entityId);
            return rec == null || rec.getPayloadJson() == null ? null : HarnessJson.fromJson(rec.getPayloadJson(), type);
        }

        @Override
        public boolean entityExists(String entityType, String entityId) {
            return getEntity(entityType, entityId) != null;
        }

        @Override
        public List<HarnessEntityRecord> listEntitiesByType(String entityType, String scopeKey, String statusFilter) {
            return StateBackedEntityOps.listEntitiesByType(
                    tenantId, harnessId, state, entityType, scopeKey, statusFilter, effectiveVersions());
        }

        @Override
        public List<HarnessEntityRecord> listEntitiesByTask(String entityType, String taskId) {
            return StateBackedEntityOps.listEntitiesByTask(
                    tenantId, harnessId, state, entityType, taskId, effectiveVersions());
        }

        @Override
        public List<HarnessEntityRecord> listEntitiesByExecution(String entityType, String executionId) {
            return StateBackedEntityOps.listEntitiesByExecution(
                    tenantId, harnessId, state, entityType, executionId, effectiveVersions());
        }

        @Override
        public List<HarnessEntityRecord> listEntitiesByRef(String entityType, String refId) {
            return StateBackedEntityOps.listEntitiesByRef(
                    tenantId, harnessId, state, entityType, refId, effectiveVersions());
        }

        @Override
        public String getIdempotencyTarget(String key) {
            return key == null || key.trim().isEmpty() ? null : state.getIdempotency().get(key);
        }

        @Override
        public RelationRecord getRelation(String relationId) {
            RelationRecord r = state.getRelations().get(relationId);
            return r == null ? null : r.copy();
        }

        @Override
        public RelationRecord findRelation(RelationType type, EntityKind fromKind, String fromId,
                                           EntityKind toKind, String toId) {
            for (RelationRecord r : state.getRelations().values()) {
                if (r != null && type == r.getType() && fromKind == r.getFromKind() && toKind == r.getToKind()
                        && HarnessSupport.safeEquals(fromId, r.getFromId())
                        && HarnessSupport.safeEquals(toId, r.getToId())) {
                    return r.copy();
                }
            }
            return null;
        }

        @Override
        public List<RelationRecord> listRelations(String scopeKey) {
            String normalized = HarnessSupport.normalizeScope(scopeKey);
            List<RelationRecord> out = new ArrayList<RelationRecord>();
            for (RelationRecord r : state.getRelations().values()) {
                if (r != null && (normalized == null || normalized.equals(HarnessSupport.normalizeScope(r.getScopeKey())))) {
                    out.add(r.copy());
                }
            }
            return out;
        }

        @Override
        public List<RelationRecord> listRelationsFrom(EntityKind fromKind, String fromId, RelationType type) {
            List<RelationRecord> out = new ArrayList<RelationRecord>();
            for (RelationRecord r : state.getRelations().values()) {
                if (r != null && fromKind == r.getFromKind() && HarnessSupport.safeEquals(fromId, r.getFromId())
                        && (type == null || type == r.getType())) {
                    out.add(r.copy());
                }
            }
            return out;
        }

        @Override
        public List<RelationRecord> listRelationsTo(EntityKind toKind, String toId, RelationType type) {
            List<RelationRecord> out = new ArrayList<RelationRecord>();
            for (RelationRecord r : state.getRelations().values()) {
                if (r != null && toKind == r.getToKind() && HarnessSupport.safeEquals(toId, r.getToId())
                        && (type == null || type == r.getType())) {
                    out.add(r.copy());
                }
            }
            return out;
        }

        @Override
        public LeaseRecord getLease(String leaseId) {
            LeaseRecord r = state.getLeases().get(leaseId);
            return r == null ? null : r.copy();
        }

        @Override
        public List<LeaseRecord> listLeasesByExecution(String executionId) {
            List<LeaseRecord> out = new ArrayList<LeaseRecord>();
            for (LeaseRecord r : state.getLeases().values()) {
                if (r != null && HarnessSupport.safeEquals(executionId, r.getExecutionId())) {
                    out.add(r.copy());
                }
            }
            return out;
        }

        @Override
        public HarnessBlobRecord getBlob(String blobId) {
            HarnessBlobRecord r = baseBlobsById.get(blobId);
            return r == null ? null : r.copy();
        }

        @Override
        public HarnessBlobRecord findBlobBySha256(String sha256) {
            for (HarnessBlobRecord r : baseBlobsById.values()) {
                if (r != null && HarnessSupport.safeEquals(sha256, r.getSha256())) {
                    return r.copy();
                }
            }
            return null;
        }

        @Override
        public List<HarnessBlobRecord> listBlobsByEntity(String entityType, String entityId) {
            List<HarnessBlobRecord> out = new ArrayList<HarnessBlobRecord>();
            for (HarnessBlobRecord r : baseBlobsById.values()) {
                if (r != null && HarnessSupport.safeEquals(entityType, r.getEntityType())
                        && HarnessSupport.safeEquals(entityId, r.getEntityId())) {
                    out.add(r.copy());
                }
            }
            return out;
        }

        @Override
        public FleetNodeRecord getNode(String nodeId) {
            FleetNodeRecord r = state.getFleetNodes().get(nodeId);
            return r == null ? null : r.copy();
        }

        @Override
        public List<FleetNodeRecord> listNodes(String statusFilter) {
            String filter = HarnessSupport.trimToNull(statusFilter);
            List<FleetNodeRecord> out = new ArrayList<FleetNodeRecord>();
            for (FleetNodeRecord r : state.getFleetNodes().values()) {
                if (r != null && (filter == null || (r.getStatus() != null && filter.equals(r.getStatus().name())))) {
                    out.add(r.copy());
                }
            }
            return out;
        }

        @Override
        public List<HarnessEventRecord> listLatestEvents(int limit) {
            int effectiveLimit = limit <= 0 ? 100 : limit;
            List<HarnessEventRecord> out = new ArrayList<HarnessEventRecord>();
            if (state.getEvents() != null) {
                for (HarnessEventRecord e : state.getEvents()) {
                    if (e != null) {
                        out.add(HarnessEventUpcasterChain.standard().upcast(e));
                    }
                }
            }
            Collections.sort(out, Comparator.comparingLong(HarnessEventRecord::getSeq));
            return out.size() > effectiveLimit
                    ? new ArrayList<HarnessEventRecord>(out.subList(out.size() - effectiveLimit, out.size()))
                    : out;
        }
    }

    static final class StateWriteContext extends StateReadContext implements HarnessIncrementalStore.WriteContext {
        final Map<String, ReadySlot> liveReadySlots;
        final Set<String> liveBootstrappedExecIds;
        final Map<String, Long> stagedVersions;
        final Set<String> stagedDeletedVersions;
        final List<HarnessBlobRecord> stagedBlobs;
        final List<Runnable> stagedReadyOps;
        final Map<String, Long> workingVersions;
        long headSeq;
        boolean wroteAnything;

        StateWriteContext(String tenantId,
                          String harnessId,
                          HarnessState state,
                          WriterEpochFence epoch,
                          Map<String, Long> baseVersionOverrides,
                          Map<String, HarnessBlobRecord> baseBlobsById,
                          Map<String, ReadySlot> liveReadySlots,
                          Set<String> liveBootstrappedExecIds,
                          Map<String, Long> stagedVersions,
                          Set<String> stagedDeletedVersions,
                          List<HarnessBlobRecord> stagedBlobs,
                          List<Runnable> stagedReadyOps) {
            super(tenantId, harnessId, state, epoch, baseVersionOverrides, baseBlobsById);
            this.liveReadySlots = liveReadySlots;
            this.liveBootstrappedExecIds = liveBootstrappedExecIds;
            this.stagedVersions = stagedVersions;
            this.stagedDeletedVersions = stagedDeletedVersions;
            this.stagedBlobs = stagedBlobs;
            this.stagedReadyOps = stagedReadyOps;
            this.workingVersions = new HashMap<String, Long>(baseVersionOverrides);
            this.headSeq = maxEventSeq(state);
        }

        @Override Map<String, Long> effectiveVersions() { return workingVersions; }
        @Override public long currentHeadSeq() { return headSeq; }

        @Override
        public void insertEntity(HarnessEntityRecord entity) {
            if (entity == null) throw new HarnessValidationException("entity is required");
            rejectDedicated(entity.getEntityType());
            if (getEntity(entity.getEntityType(), entity.getEntityId()) != null) {
                throw new HarnessConflictException("VERSION_CONFLICT",
                        "entity already exists: " + entity.getEntityType() + ":" + entity.getEntityId());
            }
            StateBackedEntityOps.applyEntity(state, entity);
            recordVersion(entity);
            wroteAnything = true;
        }

        @Override
        public void updateEntityOptimistic(HarnessEntityRecord entity, long expectedVersion) {
            if (entity == null) throw new HarnessValidationException("entity is required");
            rejectDedicated(entity.getEntityType());
            HarnessEntityRecord current = getEntity(entity.getEntityType(), entity.getEntityId());
            if (current == null || current.getEntityVersion() != expectedVersion) {
                throw new HarnessConflictException("VERSION_CONFLICT",
                        "optimistic lock conflict on " + entity.getEntityType() + ":" + entity.getEntityId()
                                + " (expected version " + expectedVersion + ")");
            }
            StateBackedEntityOps.applyEntity(state, entity);
            recordVersion(entity);
            wroteAnything = true;
        }

        @Override
        public void upsertEntity(HarnessEntityRecord entity) {
            if (entity == null) throw new HarnessValidationException("entity is required");
            rejectDedicated(entity.getEntityType());
            StateBackedEntityOps.applyEntity(state, entity);
            recordVersion(entity);
            wroteAnything = true;
        }

        @Override
        public void deleteEntity(String entityType, String entityId) {
            StateBackedEntityOps.deleteEntity(state, entityType, entityId);
            String key = StateBackedEntityOps.versionKey(entityType, entityId);
            workingVersions.remove(key);
            stagedVersions.remove(key);
            stagedDeletedVersions.add(key);
            wroteAnything = true;
        }

        @Override
        public void putIdempotency(String key, String targetId) {
            if (key == null || key.trim().isEmpty() || targetId == null) return;
            state.getIdempotency().put(key, targetId);
            wroteAnything = true;
        }

        @Override
        public void insertRelation(RelationRecord relation) {
            if (relation == null) throw new HarnessValidationException("relation is required");
            state.getRelations().put(relation.getRelationId(), relation.copy());
            wroteAnything = true;
        }

        @Override
        public void upsertLease(LeaseRecord lease, String taskId, String scopeKey,
                                String nodeId, int priority, List<String> requiredTags) {
            if (lease == null) throw new HarnessValidationException("lease is required");
            state.getLeases().put(lease.getLeaseId(), lease.copy());
            wroteAnything = true;
        }

        @Override
        public void enqueueReadyLease(String executionId, final String taskId, final String scopeKey,
                                      final String targetNodeId, final int priority, final List<String> requiredTags) {
            final String execKey = HarnessSupport.requireText(executionId, "execution id");
            final String leaseId = HarnessSupport.valueOrGenerated(null, "lease_");
            final long createdAt = HarnessSupport.now();
            final List<String> tagsCopy = HarnessSupport.copyList(requiredTags);
            stagedReadyOps.add(() -> {
                removeReadySlotsForExecution(liveReadySlots, execKey);
                liveBootstrappedExecIds.add(execKey);
                liveReadySlots.put(leaseId, new ReadySlot(
                        leaseId, execKey, HarnessSupport.trimToNull(taskId),
                        HarnessSupport.normalizeScope(scopeKey), HarnessSupport.trimToNull(targetNodeId),
                        priority, tagsCopy, createdAt));
            });
            wroteAnything = true;
        }

        @Override
        public void releaseReadyLeasesForExecution(String executionId, long releasedAtEpochMs) {
            final String execKey = HarnessSupport.requireText(executionId, "execution id");
            stagedReadyOps.add(() -> {
                liveBootstrappedExecIds.add(execKey);
                removeReadySlotsForExecution(liveReadySlots, execKey);
            });
            wroteAnything = true;
        }

        @Override
        public void releaseReadyLeasesForTask(String taskId, long releasedAtEpochMs) {
            final String taskKey = HarnessSupport.requireText(taskId, "task id");
            stagedReadyOps.add(() -> {
                Iterator<ReadySlot> it = liveReadySlots.values().iterator();
                while (it.hasNext()) {
                    ReadySlot s = it.next();
                    if (s != null && taskKey.equals(s.taskId)) {
                        liveBootstrappedExecIds.add(s.executionId);
                        it.remove();
                    }
                }
            });
            wroteAnything = true;
        }

        @Override
        public long nextFencingTokenForExecution(String executionId) {
            return maxFencingToken(state, HarnessSupport.requireText(executionId, "execution id")) + 1L;
        }

        @Override
        public HarnessBlobRecord getBlob(String blobId) {
            for (int i = stagedBlobs.size() - 1; i >= 0; i--) {
                HarnessBlobRecord rec = stagedBlobs.get(i);
                if (rec != null && HarnessSupport.safeEquals(blobId, rec.getBlobId())) {
                    return rec.copy();
                }
            }
            return super.getBlob(blobId);
        }

        @Override
        public HarnessBlobRecord findBlobBySha256(String sha256) {
            for (int i = stagedBlobs.size() - 1; i >= 0; i--) {
                HarnessBlobRecord rec = stagedBlobs.get(i);
                if (rec != null && HarnessSupport.safeEquals(sha256, rec.getSha256())) {
                    return rec.copy();
                }
            }
            return super.findBlobBySha256(sha256);
        }

        @Override
        public List<HarnessBlobRecord> listBlobsByEntity(String entityType, String entityId) {
            Map<String, HarnessBlobRecord> merged = new LinkedHashMap<String, HarnessBlobRecord>();
            for (HarnessBlobRecord r : baseBlobsById.values()) {
                if (r != null && HarnessSupport.safeEquals(entityType, r.getEntityType())
                        && HarnessSupport.safeEquals(entityId, r.getEntityId())) {
                    merged.put(r.getBlobId(), r.copy());
                }
            }
            for (HarnessBlobRecord r : stagedBlobs) {
                if (r == null) {
                    continue;
                }
                if (HarnessSupport.safeEquals(entityType, r.getEntityType())
                        && HarnessSupport.safeEquals(entityId, r.getEntityId())) {
                    merged.put(r.getBlobId(), r.copy());
                } else {
                    merged.remove(r.getBlobId());
                }
            }
            return new ArrayList<HarnessBlobRecord>(merged.values());
        }

        @Override
        public void putBlob(HarnessBlobRecord blob) {
            if (blob == null) throw new HarnessValidationException("blob is required");
            stagedBlobs.add(blob.copy());
            wroteAnything = true;
        }

        @Override
        public void upsertNode(FleetNodeRecord node) {
            if (node == null) throw new HarnessValidationException("node is required");
            state.getFleetNodes().put(node.getNodeId(), node.copy());
            wroteAnything = true;
        }

        @Override
        public HarnessEventRecord appendEvent(String eventType, String entityType, String entityId,
                                              long entityVersion, String actor, Map<String, Object> payload,
                                              String entitySnapshotPayloadJson, String idempotencyKey) {
            long now = HarnessSupport.now();
            long seq = ++headSeq;
            String resolvedType = HarnessSupport.trimToNull(entityType);
            if (resolvedType == null) resolvedType = HarnessProjectionEngine.inferEntityType(eventType);
            String resolvedId = HarnessSupport.trimToNull(entityId);
            if (resolvedId == null) resolvedId = harnessId;
            String rawPayloadJson = payload == null || payload.isEmpty() ? "{}" : HarnessJson.toJson(payload);
            String mergedPayloadJson = entitySnapshotPayloadJson != null
                    ? HarnessProjectionEngine.mergeJsonPayload(entitySnapshotPayloadJson, rawPayloadJson)
                    : rawPayloadJson;
            HarnessEventRecord record = HarnessEventRecord.builder()
                    .seq(seq)
                    .eventId("evt_" + seq + "_" + UUID.randomUUID().toString().replace("-", ""))
                    .harnessId(harnessId)
                    .entityType(resolvedType)
                    .entityId(resolvedId)
                    .eventType(HarnessSupport.requireText(eventType, "event type"))
                    .entityVersion(Math.max(1L, entityVersion))
                    .writerEpoch(writerEpoch.getEpoch())
                    .actor(HarnessSupport.trimToNull(actor))
                    .idempotencyKey(HarnessSupport.trimToNull(idempotencyKey))
                    .timestampEpochMs(now)
                    .payloadJson(mergedPayloadJson)
                    .build();
            state.getEvents().add(record);
            wroteAnything = true;
            return record;
        }

        private void recordVersion(HarnessEntityRecord entity) {
            String key = StateBackedEntityOps.versionKey(entity.getEntityType(), entity.getEntityId());
            long ver = Math.max(1L, entity.getEntityVersion());
            workingVersions.put(key, Long.valueOf(ver));
            stagedVersions.put(key, Long.valueOf(ver));
            stagedDeletedVersions.remove(key);
        }

        private void rejectDedicated(String entityType) {
            if (HarnessEntityIndex.isDedicatedTableType(entityType)) {
                throw new HarnessValidationException("dedicated-table entity type " + entityType
                        + " must be written through its typed relation/lease/node API");
            }
        }
    }

    static void removeReadySlotsForExecution(Map<String, ReadySlot> slots, String executionId) {
        Iterator<ReadySlot> it = slots.values().iterator();
        while (it.hasNext()) {
            ReadySlot s = it.next();
            if (s != null && executionId.equals(s.executionId)) {
                it.remove();
            }
        }
    }

    static long maxFencingToken(HarnessState state, String executionId) {
        long max = 0L;
        for (LeaseRecord lease : state.getLeases().values()) {
            if (lease != null && executionId.equals(lease.getExecutionId()) && lease.getFencingToken() > max) {
                max = lease.getFencingToken();
            }
        }
        return max;
    }

    static long maxEventSeq(HarnessState state) {
        long max = 0L;
        for (HarnessEventRecord e : state.getEvents()) {
            if (e != null && e.getSeq() > max) {
                max = e.getSeq();
            }
        }
        return max;
    }
}
