package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.StateBackedTxContexts.ReadySlot;
import io.github.lnyocly.ai4j.harness.StateBackedTxContexts.StateReadContext;
import io.github.lnyocly.ai4j.harness.StateBackedTxContexts.StateWriteContext;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Transactional {@link HarnessIncrementalStore} adapter over any state-backed
 * {@link HarnessStore} (such as {@link FileHarnessStore} or custom test stores)
 * so all services obey one uniform incremental contract with identical optimistic
 * locking, lease queueing, fencing, and event projection semantics.
 */
final class StateBackedIncrementalStore implements HarnessIncrementalStore {

    /**
     * Per-store adapter side state cached in {@link HarnessIncrementalAccess}.
     * Holds <em>no</em> strong reference to {@link HarnessStore} or
     * {@link StateBackedIncrementalStore} so {@link java.util.WeakHashMap} entries
     * reclaim cleanly once the underlying store becomes unreachable.
     */
    static final class AdapterState {
        final ReentrantLock txLock = new ReentrantLock();
        final Map<String, Long> entityVersionOverrides = new HashMap<String, Long>();
        final Map<String, HarnessBlobRecord> blobsById = new LinkedHashMap<String, HarnessBlobRecord>();
        final Map<String, ReadySlot> readySlots = new LinkedHashMap<String, ReadySlot>();
        final Set<String> bootstrappedReadyExecIds = new HashSet<String>();
        volatile WriterEpochFence fallbackEpoch = new WriterEpochFence(0L, null, 0L);
        volatile String cachedHarnessId;
        WeakReference<StateBackedIncrementalStore> wrapperRef;
    }

    private final HarnessStore delegate;
    private final AdapterState adapterState;
    private final ReentrantLock txLock;
    private final Map<String, Long> entityVersionOverrides;
    private final Map<String, HarnessBlobRecord> blobsById;
    private final Map<String, ReadySlot> readySlots;
    private final Set<String> bootstrappedReadyExecIds;

    StateBackedIncrementalStore(HarnessStore delegate) {
        this(delegate, new AdapterState());
    }

    StateBackedIncrementalStore(HarnessStore delegate, AdapterState adapterState) {
        if (delegate == null) {
            throw new IllegalArgumentException("HarnessStore delegate is required");
        }
        if (adapterState == null) {
            throw new IllegalArgumentException("AdapterState is required");
        }
        this.delegate = delegate;
        this.adapterState = adapterState;
        this.txLock = adapterState.txLock;
        this.entityVersionOverrides = adapterState.entityVersionOverrides;
        this.blobsById = adapterState.blobsById;
        this.readySlots = adapterState.readySlots;
        this.bootstrappedReadyExecIds = adapterState.bootstrappedReadyExecIds;
    }

    @Override public String resolveTenantId() {
        String current = TenantContext.currentTenantId();
        return current == null ? TenantContext.DEFAULT_TENANT_ID : current;
    }
    @Override public HarnessSqlDialect getDialect() { return null; }
    @Override @SuppressWarnings("deprecation") public HarnessState load() { return delegate.load(); }
    @Override public HarnessState update(HarnessStateMutation mutation) { return delegate.update(mutation); }
    @Override public void close() {
        HarnessIncrementalAccess.evict(delegate);
        delegate.close();
    }

    @Override
    public String getHarnessId() {
        String id = adapterState.cachedHarnessId;
        if (id != null) {
            return id;
        }
        String resolved = HarnessSupport.trimToNull(loadSnapshot().getHarnessId());
        adapterState.cachedHarnessId = resolved == null ? "default" : resolved;
        return adapterState.cachedHarnessId;
    }

    @Override
    public <T> T inReadTransaction(ReadTransactionAction<T> action) {
        if (action == null) {
            throw new IllegalArgumentException("read transaction action is required");
        }
        txLock.lock();
        try {
            HarnessState state = loadSnapshot();
            StateReadContext ctx = new StateReadContext(
                    resolveTenantId(), resolveHarnessId(state), state, currentWriterEpoch(),
                    entityVersionOverrides, blobsById);
            return action.execute(ctx);
        } finally {
            txLock.unlock();
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T inWriteTransaction(WriteTransactionAction<T> action) {
        if (action == null) {
            throw new IllegalArgumentException("write transaction action is required");
        }
        txLock.lock();
        try {
            final Object[] resultHolder = new Object[1];
            final RuntimeException[] userError = new RuntimeException[1];
            final Map<String, Long> stagedVersions = new HashMap<String, Long>();
            final Set<String> stagedDeletedVersions = new HashSet<String>();
            final List<HarnessBlobRecord> stagedBlobs = new ArrayList<HarnessBlobRecord>();
            final List<Runnable> stagedReadyOps = new ArrayList<Runnable>();
            final WriterEpochFence currentEpoch = currentWriterEpoch();
            final String tenantId = resolveTenantId();
            try {
                delegate.update(state -> {
                    state.ensureCollections();
                    StateWriteContext ctx = new StateWriteContext(
                            tenantId, resolveHarnessId(state), state, currentEpoch,
                            entityVersionOverrides, blobsById, readySlots, bootstrappedReadyExecIds,
                            stagedVersions, stagedDeletedVersions, stagedBlobs, stagedReadyOps);
                    try {
                        resultHolder[0] = action.execute(ctx);
                    } catch (RuntimeException error) {
                        userError[0] = error;
                        throw new AbortTransactionSignal();
                    }
                    if (!ctx.wroteAnything) {
                        throw new NoOpWriteSignal();
                    }
                    return state;
                });
                commitStagedSideState(stagedVersions, stagedDeletedVersions, stagedBlobs, stagedReadyOps);
                return (T) resultHolder[0];
            } catch (NoOpWriteSignal ignored) {
                return (T) resultHolder[0];
            } catch (AbortTransactionSignal ignored) {
                throw userError[0];
            }
        } finally {
            txLock.unlock();
        }
    }

    @Override public HarnessEntityRecord getEntity(String entityType, String entityId) {
        return inReadTransaction(ctx -> ctx.getEntity(entityType, entityId));
    }
    @Override public List<HarnessEntityRecord> listEntitiesByType(String entityType, String scopeKey, String statusFilter) {
        return inReadTransaction(ctx -> ctx.listEntitiesByType(entityType, scopeKey, statusFilter));
    }
    @Override public List<HarnessEntityRecord> listEntitiesByTask(String entityType, String taskId) {
        return inReadTransaction(ctx -> ctx.listEntitiesByTask(entityType, taskId));
    }
    @Override public List<HarnessEntityRecord> listEntitiesByExecution(String entityType, String executionId) {
        return inReadTransaction(ctx -> ctx.listEntitiesByExecution(entityType, executionId));
    }
    @Override public List<HarnessEntityRecord> listEntitiesByRef(String entityType, String refId) {
        return inReadTransaction(ctx -> ctx.listEntitiesByRef(entityType, refId));
    }

    @Override
    public CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType, String statusFilter, String cursor, int limit) {
        if (delegate instanceof HarnessEventStore) {
            return ((HarnessEventStore) delegate).listEntitiesPage(entityType, statusFilter, cursor, limit);
        }
        return listEntitiesPage(entityType, null, statusFilter, cursor, limit);
    }

    @Override
    public CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType, String scopeKey,
                                                            String statusFilter, String cursor, int limit) {
        HarnessProjectionEngine.decodeCursor(cursor);
        if (HarnessSupport.normalizeScope(scopeKey) == null && delegate instanceof HarnessEventStore) {
            return ((HarnessEventStore) delegate).listEntitiesPage(entityType, statusFilter, cursor, limit);
        }
        List<HarnessEntityRecord> matching = listEntitiesByType(entityType, scopeKey, statusFilter);
        return HarnessProjectionEngine.paginateEntities(matching, entityType, statusFilter, cursor, limit);
    }

    @Override public RelationRecord getRelation(String relationId) { return inReadTransaction(ctx -> ctx.getRelation(relationId)); }
    @Override public List<RelationRecord> listRelations(String scopeKey) { return inReadTransaction(ctx -> ctx.listRelations(scopeKey)); }
    @Override public List<RelationRecord> listRelationsFrom(EntityKind fromKind, String fromId, RelationType type) {
        return inReadTransaction(ctx -> ctx.listRelationsFrom(fromKind, fromId, type));
    }
    @Override public List<RelationRecord> listRelationsTo(EntityKind toKind, String toId, RelationType type) {
        return inReadTransaction(ctx -> ctx.listRelationsTo(toKind, toId, type));
    }
    @Override public LeaseRecord getLease(String leaseId) { return inReadTransaction(ctx -> ctx.getLease(leaseId)); }
    @Override public List<LeaseRecord> listLeasesByExecution(String executionId) {
        return inReadTransaction(ctx -> ctx.listLeasesByExecution(executionId));
    }

    @Override
    public LeaseHeartbeatResult heartbeatLease(String executionId, String leaseId, long fencingToken,
                                               String workerId, long leaseDurationMillis) {
        String leaseKey = HarnessSupport.requireText(leaseId, "lease id");
        String worker = HarnessSupport.requireText(workerId, "worker id");
        String execKey = HarnessSupport.trimToNull(executionId);
        long duration = leaseDurationMillis <= 0L ? 60_000L : leaseDurationMillis;
        return inWriteTransaction(ctx -> {
            StateWriteContext wctx = (StateWriteContext) ctx;
            long now = HarnessSupport.now();
            LeaseRecord lease = wctx.state.getLeases().get(leaseKey);
            if (lease == null || lease.getReleasedAtEpochMs() > 0L || lease.getExpiresAtEpochMs() <= now
                    || !worker.equals(lease.getWorkerId()) || lease.getFencingToken() != fencingToken
                    || (execKey != null && !execKey.equals(lease.getExecutionId()))) {
                throw new HarnessConflictException(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                        "execution lease is expired or fenced (EPOCH_FENCED): "
                                + (execKey == null ? leaseKey : execKey));
            }
            long newExpiresAt = now + duration;
            lease.setExpiresAtEpochMs(newExpiresAt);
            wctx.wroteAnything = true;
            return LeaseHeartbeatResult.builder()
                    .leaseId(leaseKey).executionId(lease.getExecutionId()).workerId(worker)
                    .fencingToken(fencingToken).expiresAtEpochMs(newExpiresAt).updatedAtEpochMs(now).build();
        });
    }

    @Override
    public ClaimedLeaseSlot claimNextReadyLease(LeaseClaimRequest request) {
        if (request == null) {
            throw new HarnessValidationException("lease claim request is required");
        }
        String worker = HarnessSupport.requireText(request.getWorkerId(), "worker id");
        String nodeId = HarnessSupport.trimToNull(request.getNodeId());
        String actorId = HarnessSupport.trimToNull(request.getActorId());
        String scopeKey = HarnessSupport.normalizeScope(request.getScopeKey());
        Set<String> workerTagSet = normalizeTagSet(request.getWorkerTags());
        long duration = request.getLeaseDurationMillis() <= 0L ? 60_000L : request.getLeaseDurationMillis();

        return inWriteTransaction(ctx -> {
            StateWriteContext wctx = (StateWriteContext) ctx;
            Map<String, ReadySlot> pendingBootstraps = computeMissingReadySlots(wctx.state);
            List<ReadySlot> candidates = new ArrayList<ReadySlot>();
            collectCandidateSlots(readySlots.values(), scopeKey, nodeId, worker, actorId,
                    workerTagSet, wctx.state, candidates);
            collectCandidateSlots(pendingBootstraps.values(), scopeKey, nodeId, worker, actorId,
                    workerTagSet, wctx.state, candidates);
            if (candidates.isEmpty()) {
                return null;
            }
            Collections.sort(candidates, (left, right) -> {
                int prio = Integer.compare(right.priority, left.priority);
                if (prio != 0) return prio;
                int created = Long.compare(left.createdAtEpochMs, right.createdAtEpochMs);
                return created != 0 ? created : left.leaseId.compareTo(right.leaseId);
            });
            ReadySlot chosen = candidates.get(0);
            long now = HarnessSupport.now();
            long expiresAt = now + duration;
            long token = StateBackedTxContexts.maxFencingToken(wctx.state, chosen.executionId) + 1L;
            String effectiveNode = nodeId != null ? nodeId : chosen.targetNodeId;
            LeaseRecord lease = LeaseRecord.builder()
                    .leaseId(chosen.leaseId).executionId(chosen.executionId).workerId(worker)
                    .fencingToken(token).acquiredAtEpochMs(now).expiresAtEpochMs(expiresAt)
                    .releasedAtEpochMs(0L).build();
            wctx.state.getLeases().put(chosen.leaseId, lease);
            final Map<String, ReadySlot> committedBootstraps = pendingBootstraps;
            wctx.stagedReadyOps.add(() -> {
                for (ReadySlot bootstrapped : committedBootstraps.values()) {
                    bootstrappedReadyExecIds.add(bootstrapped.executionId);
                    if (!chosen.leaseId.equals(bootstrapped.leaseId)) {
                        readySlots.put(bootstrapped.leaseId, bootstrapped);
                    }
                }
                readySlots.remove(chosen.leaseId);
            });
            wctx.wroteAnything = true;
            return new ClaimedLeaseSlot(chosen.leaseId, chosen.executionId, chosen.taskId, chosen.scopeKey,
                    worker, effectiveNode, chosen.targetNodeId, token,
                    chosen.priority, chosen.requiredTags, now, expiresAt);
        });
    }

    @Override
    public List<ClaimedLeaseSlot> releaseExpiredActiveLeases(long nowEpochMs, int limit) {
        long effectiveNow = nowEpochMs <= 0L ? HarnessSupport.now() : nowEpochMs;
        int effectiveLimit = limit <= 0 ? 50 : limit;
        return inWriteTransaction(ctx -> {
            StateWriteContext wctx = (StateWriteContext) ctx;
            List<ClaimedLeaseSlot> expired = new ArrayList<ClaimedLeaseSlot>();
            for (LeaseRecord lease : wctx.state.getLeases().values()) {
                if (expired.size() >= effectiveLimit) break;
                if (lease == null || lease.getReleasedAtEpochMs() > 0L
                        || lease.getExpiresAtEpochMs() <= 0L || lease.getExpiresAtEpochMs() > effectiveNow) {
                    continue;
                }
                lease.setReleasedAtEpochMs(effectiveNow);
                ExecutionRecord exec = lease.getExecutionId() == null
                        ? null : wctx.state.getExecutions().get(lease.getExecutionId());
                expired.add(new ClaimedLeaseSlot(
                        lease.getLeaseId(), lease.getExecutionId(),
                        exec == null ? null : exec.getTaskId(), exec == null ? null : exec.getScopeKey(),
                        lease.getWorkerId(), exec == null ? null : exec.getAssignedNodeId(),
                        exec == null ? null : exec.getTargetNodeId(), lease.getFencingToken(),
                        exec == null ? 0 : exec.getPriority(),
                        exec == null ? Collections.<String>emptyList() : exec.getRequiredTags(),
                        lease.getAcquiredAtEpochMs(), lease.getExpiresAtEpochMs()));
                wctx.wroteAnything = true;
            }
            return expired;
        });
    }

    @Override
    public void releaseLeaseRow(String leaseId, long releasedAtEpochMs) {
        String id = HarnessSupport.requireText(leaseId, "lease id");
        long effectiveReleasedAt = releasedAtEpochMs <= 0L ? HarnessSupport.now() : releasedAtEpochMs;
        txLock.lock();
        try {
            readySlots.remove(id);
            inWriteTransaction(ctx -> {
                StateWriteContext wctx = (StateWriteContext) ctx;
                LeaseRecord lease = wctx.state.getLeases().get(id);
                if (lease != null && lease.getReleasedAtEpochMs() <= 0L) {
                    lease.setReleasedAtEpochMs(effectiveReleasedAt);
                    wctx.wroteAnything = true;
                }
                return null;
            });
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public void requeueClaimedLease(ClaimedLeaseSlot slot, long releasedAtEpochMs) {
        if (slot == null) return;
        String id = HarnessSupport.requireText(slot.getLeaseId(), "lease id");
        String execId = HarnessSupport.requireText(slot.getExecutionId(), "execution id");
        long effectiveReleasedAt = releasedAtEpochMs <= 0L ? HarnessSupport.now() : releasedAtEpochMs;
        inWriteTransaction(ctx -> {
            StateWriteContext wctx = (StateWriteContext) ctx;
            LeaseRecord lease = wctx.state.getLeases().get(id);
            if (lease != null && lease.getReleasedAtEpochMs() <= 0L) {
                lease.setReleasedAtEpochMs(effectiveReleasedAt);
                wctx.wroteAnything = true;
            }
            ctx.enqueueReadyLease(execId, slot.getTaskId(), slot.getScopeKey(),
                    slot.getTargetNodeId(), slot.getPriority(), slot.getRequiredTags());
            return null;
        });
    }

    @Override
    public HarnessBlobRecord getBlob(String blobId) {
        String id = HarnessSupport.requireText(blobId, "blob id");
        txLock.lock();
        try {
            HarnessBlobRecord rec = blobsById.get(id);
            return rec == null ? null : rec.copy();
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public HarnessBlobRecord findBlobBySha256(String sha256) {
        String hash = HarnessSupport.requireText(sha256, "sha256");
        txLock.lock();
        try {
            for (HarnessBlobRecord rec : blobsById.values()) {
                if (rec != null && hash.equals(rec.getSha256())) return rec.copy();
            }
            return null;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public List<HarnessBlobRecord> listBlobsByEntity(String entityType, String entityId) {
        String type = HarnessSupport.requireText(entityType, "entity type");
        String id = HarnessSupport.requireText(entityId, "entity id");
        txLock.lock();
        try {
            List<HarnessBlobRecord> out = new ArrayList<HarnessBlobRecord>();
            for (HarnessBlobRecord rec : blobsById.values()) {
                if (rec != null && type.equals(rec.getEntityType()) && id.equals(rec.getEntityId())) {
                    out.add(rec.copy());
                }
            }
            return out;
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public void putBlob(HarnessBlobRecord blob) {
        if (blob == null) throw new HarnessValidationException("blob record is required");
        txLock.lock();
        try {
            blobsById.put(blob.getBlobId(), blob.copy());
        } finally {
            txLock.unlock();
        }
    }

    @Override public FleetNodeRecord getNode(String nodeId) { return inReadTransaction(ctx -> ctx.getNode(nodeId)); }
    @Override public List<FleetNodeRecord> listNodes(String statusFilter) { return inReadTransaction(ctx -> ctx.listNodes(statusFilter)); }

    @Override
    public void upsertNode(FleetNodeRecord node) {
        if (node == null) throw new HarnessValidationException("node record is required");
        inWriteTransaction(ctx -> { ctx.upsertNode(node); return null; });
    }

    @Override public MutationReceipt appendEventAndProject(HarnessEventRecord event) {
        return appendEventAndProject(event, null, null);
    }

    @Override
    public MutationReceipt appendEventAndProject(HarnessEventRecord event, String entityStatus, String entityPayloadJson) {
        if (delegate instanceof HarnessEventStore) {
            return ((HarnessEventStore) delegate).appendEventAndProject(event, entityStatus, entityPayloadJson);
        }
        return appendEventFallback(event, entityStatus, entityPayloadJson);
    }

    @Override
    public List<HarnessEventRecord> listEventsSince(long afterSeq, int limit) {
        if (delegate instanceof HarnessEventStore) {
            return ((HarnessEventStore) delegate).listEventsSince(afterSeq, limit);
        }
        int effectiveLimit = limit <= 0 ? 100 : limit;
        List<HarnessEventRecord> out = new ArrayList<HarnessEventRecord>();
        for (HarnessEventRecord e : loadSnapshot().getEvents()) {
            if (e != null && e.getSeq() > afterSeq) {
                out.add(HarnessEventUpcasterChain.standard().upcast(e));
            }
        }
        Collections.sort(out, Comparator.comparingLong(HarnessEventRecord::getSeq));
        return out.size() > effectiveLimit ? new ArrayList<HarnessEventRecord>(out.subList(0, effectiveLimit)) : out;
    }

    @Override
    public List<HarnessEventRecord> listLatestEvents(int limit) {
        if (delegate instanceof HarnessEventStore) {
            return ((HarnessEventStore) delegate).listLatestEvents(limit);
        }
        int effectiveLimit = limit <= 0 ? 100 : limit;
        List<HarnessEventRecord> out = new ArrayList<HarnessEventRecord>();
        for (HarnessEventRecord e : loadSnapshot().getEvents()) {
            if (e != null) out.add(HarnessEventUpcasterChain.standard().upcast(e));
        }
        Collections.sort(out, Comparator.comparingLong(HarnessEventRecord::getSeq));
        return out.size() > effectiveLimit
                ? new ArrayList<HarnessEventRecord>(out.subList(out.size() - effectiveLimit, out.size()))
                : out;
    }

    @Override
    public int rebuildEntitiesFromEvents() {
        if (delegate instanceof HarnessEventStore) {
            return ((HarnessEventStore) delegate).rebuildEntitiesFromEvents();
        }
        HarnessState state = loadSnapshot();
        return HarnessProjectionEngine.foldEvents(resolveHarnessId(state), state.getEvents()).size();
    }

    @Override
    public WriterEpochFence claimWriterEpoch(String nodeId, long expectedEpoch) {
        if (delegate instanceof HarnessEventStore) {
            return ((HarnessEventStore) delegate).claimWriterEpoch(nodeId, expectedEpoch);
        }
        String holder = HarnessSupport.requireText(nodeId, "node id");
        if (expectedEpoch < 0L) throw new HarnessValidationException("expected writer epoch must be >= 0");
        txLock.lock();
        try {
            if (adapterState.fallbackEpoch.getEpoch() != expectedEpoch) {
                throw new HarnessConflictException("writer epoch mismatch: expected "
                        + expectedEpoch + ", current " + adapterState.fallbackEpoch.getEpoch());
            }
            adapterState.fallbackEpoch = new WriterEpochFence(expectedEpoch + 1L, holder, System.currentTimeMillis());
            return adapterState.fallbackEpoch.copy();
        } finally {
            txLock.unlock();
        }
    }

    @Override
    public WriterEpochFence currentWriterEpoch() {
        return delegate instanceof HarnessEventStore
                ? ((HarnessEventStore) delegate).currentWriterEpoch()
                : adapterState.fallbackEpoch.copy();
    }

    @SuppressWarnings("deprecation")
    private HarnessState loadSnapshot() {
        HarnessState state = delegate.load();
        if (state == null) state = HarnessState.empty("default");
        state.ensureCollections();
        return state;
    }

    private String resolveHarnessId(HarnessState state) {
        String id = HarnessSupport.trimToNull(state.getHarnessId());
        if (id == null) id = adapterState.cachedHarnessId != null ? adapterState.cachedHarnessId : "default";
        adapterState.cachedHarnessId = id;
        return id;
    }

    private void commitStagedSideState(Map<String, Long> stagedVersions, Set<String> stagedDeletedVersions,
                                       List<HarnessBlobRecord> stagedBlobs, List<Runnable> stagedReadyOps) {
        for (String deleted : stagedDeletedVersions) entityVersionOverrides.remove(deleted);
        entityVersionOverrides.putAll(stagedVersions);
        for (HarnessBlobRecord blob : stagedBlobs) blobsById.put(blob.getBlobId(), blob.copy());
        for (Runnable op : stagedReadyOps) op.run();
    }

    private Map<String, ReadySlot> computeMissingReadySlots(HarnessState state) {
        Set<String> activeLeaseExecs = new HashSet<String>();
        for (LeaseRecord lease : state.getLeases().values()) {
            if (lease != null && lease.getReleasedAtEpochMs() <= 0L && lease.getExecutionId() != null) {
                activeLeaseExecs.add(lease.getExecutionId());
            }
        }
        Set<String> queuedExecs = new HashSet<String>();
        for (ReadySlot slot : readySlots.values()) {
            if (slot != null) queuedExecs.add(slot.executionId);
        }
        Map<String, ReadySlot> pending = new LinkedHashMap<String, ReadySlot>();
        for (ExecutionRecord exec : state.getExecutions().values()) {
            if (exec == null || !ExecutionStatus.READY.equals(exec.getStatus()) || exec.getExecutionId() == null) {
                continue;
            }
            String execId = exec.getExecutionId();
            if (bootstrappedReadyExecIds.contains(execId) || queuedExecs.contains(execId)
                    || activeLeaseExecs.contains(execId)) {
                continue;
            }
            String leaseId = HarnessSupport.valueOrGenerated(null, "lease_");
            pending.put(leaseId, new ReadySlot(
                    leaseId, execId, exec.getTaskId(), HarnessSupport.normalizeScope(exec.getScopeKey()),
                    HarnessSupport.trimToNull(exec.getTargetNodeId()), exec.getPriority(),
                    exec.getRequiredTags(), exec.getUpdatedAtEpochMs()));
        }
        return pending;
    }

    private static void collectCandidateSlots(Iterable<ReadySlot> source,
                                              String scopeKey,
                                              String nodeId,
                                              String worker,
                                              String actorId,
                                              Set<String> workerTagSet,
                                              HarnessState state,
                                              List<ReadySlot> out) {
        for (ReadySlot slot : source) {
            if (slot == null) continue;
            if (scopeKey != null && !scopeKey.equals(HarnessSupport.normalizeScope(slot.scopeKey))) continue;
            if (slot.targetNodeId != null && !slot.targetNodeId.equals(nodeId)) continue;
            if (!tagsSatisfied(slot.requiredTags, workerTagSet)) continue;
            ExecutionRecord exec = state.getExecutions().get(slot.executionId);
            if (ExecutionExclusionMatcher.isExcluded(exec, nodeId, worker, actorId)) continue;
            out.add(slot);
        }
    }

    private static Set<String> normalizeTagSet(List<String> tags) {
        Set<String> set = new LinkedHashSet<String>();
        if (tags != null) {
            for (String tag : tags) {
                String trimmed = HarnessSupport.trimToNull(tag);
                if (trimmed != null) set.add(trimmed.toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }

    private static boolean tagsSatisfied(List<String> requiredTags, Set<String> workerTags) {
        if (requiredTags == null || requiredTags.isEmpty()) return true;
        for (String req : requiredTags) {
            String trimmed = HarnessSupport.trimToNull(req);
            if (trimmed != null && !workerTags.contains(trimmed.toLowerCase(Locale.ROOT))) return false;
        }
        return true;
    }

    private MutationReceipt appendEventFallback(HarnessEventRecord event, String entityStatus, String entityPayloadJson) {
        if (event == null) throw new HarnessValidationException("event record is required");
        String entityType = HarnessSupport.requireText(event.getEntityType(), "entity type");
        String entityId = HarnessSupport.requireText(event.getEntityId(), "entity id");
        String eventType = HarnessSupport.requireText(event.getEventType(), "event type");
        String idempotencyKey = HarnessSupport.trimToNull(event.getIdempotencyKey());
        return inWriteTransaction(ctx -> {
            StateWriteContext wctx = (StateWriteContext) ctx;
            WriterEpochFence fence = ctx.currentWriterEpoch();
            if (event.getWriterEpoch() < fence.getEpoch()) {
                return MutationReceipt.builder().outcome(MutationReceipt.Outcome.EPOCH_FENCED)
                        .entityType(entityType).entityId(entityId).writerEpoch(fence.getEpoch())
                        .idempotencyKey(idempotencyKey).build();
            }
            if (idempotencyKey != null) {
                for (HarnessEventRecord existing : wctx.state.getEvents()) {
                    if (existing != null && idempotencyKey.equals(existing.getIdempotencyKey())) {
                        return MutationReceipt.builder().outcome(MutationReceipt.Outcome.IDEMPOTENT_REPLAY)
                                .seq(existing.getSeq()).entityType(existing.getEntityType())
                                .entityId(existing.getEntityId()).entityVersion(existing.getEntityVersion())
                                .writerEpoch(existing.getWriterEpoch()).idempotencyKey(idempotencyKey).build();
                    }
                }
            }
            HarnessEntityRecord current = ctx.getEntity(entityType, entityId);
            long currentVer = current == null ? 0L : current.getEntityVersion();
            if (event.getExpectedVersion() != null && event.getExpectedVersion().longValue() != currentVer) {
                return MutationReceipt.builder().outcome(MutationReceipt.Outcome.VERSION_CONFLICT)
                        .entityType(entityType).entityId(entityId).entityVersion(currentVer)
                        .writerEpoch(fence.getEpoch()).idempotencyKey(idempotencyKey).build();
            }
            long nextVer = currentVer + 1L;
            long now = event.getTimestampEpochMs() > 0L ? event.getTimestampEpochMs() : HarnessSupport.now();
            String payload = entityPayloadJson != null ? entityPayloadJson : event.getPayloadJson();
            HarnessEventRecord appended = ctx.appendEvent(eventType, entityType, entityId, nextVer,
                    event.getActor(), Collections.<String, Object>emptyMap(), payload, idempotencyKey);
            if (payload != null) {
                HarnessEntityRecord nextEntity = HarnessEntityRecord.builder()
                        .tenantId(ctx.getTenantId()).harnessId(ctx.getHarnessId())
                        .entityType(entityType).entityId(entityId).entityVersion(nextVer)
                        .status(entityStatus).updatedAtEpochMs(now).payloadJson(payload).build();
                StateBackedEntityOps.applyEntity(wctx.state, nextEntity);
            }
            return MutationReceipt.builder().outcome(MutationReceipt.Outcome.APPLIED)
                    .seq(appended.getSeq()).entityType(entityType).entityId(entityId)
                    .entityVersion(nextVer).writerEpoch(fence.getEpoch()).idempotencyKey(idempotencyKey).build();
        });
    }

    private static final class NoOpWriteSignal extends HarnessStoreException {
        private static final long serialVersionUID = 1L;
        NoOpWriteSignal() { super("no-op write"); }
    }

    private static final class AbortTransactionSignal extends HarnessStoreException {
        private static final long serialVersionUID = 1L;
        AbortTransactionSignal() { super("abort transaction"); }
    }
}
