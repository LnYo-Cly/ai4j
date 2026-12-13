package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;

import java.util.List;
import java.util.Map;

/**
 * Incremental, single-entity optimistic-lock and multi-tenant storage contract
 * extending {@link HarnessEventStore}.
 *
 * <p>Stores implementing this interface (such as {@link JdbcHarnessStore}) allow
 * {@link HarnessCommandGateway}, {@link HarnessProjectionEngine},
 * {@link AgendaQueryService}, and {@link KnowledgeLedgerService} to execute
 * targeted single-entity reads and optimistic-lock writes without loading or
 * serializing a monolithic {@link HarnessState} JSON document.</p>
 */
public interface HarnessIncrementalStore extends HarnessEventStore {

    /** Resolves the active tenant id for the current execution, failing closed if missing. */
    String resolveTenantId();

    /** Returns the logical harness id bound to this store. */
    String getHarnessId();

    /** Returns the SQL dialect when backed by JDBC, or {@code null} otherwise. */
    HarnessSqlDialect getDialect();

    /** Runs a targeted read unit inside a single tenant-fenced transaction. */
    <T> T inReadTransaction(ReadTransactionAction<T> action);

    /** Runs an incremental write unit inside a single tenant-fenced ACID transaction. */
    <T> T inWriteTransaction(WriteTransactionAction<T> action);

    HarnessEntityRecord getEntity(String entityType, String entityId);

    List<HarnessEntityRecord> listEntitiesByType(String entityType, String scopeKey, String statusFilter);

    List<HarnessEntityRecord> listEntitiesByTask(String entityType, String taskId);

    List<HarnessEntityRecord> listEntitiesByExecution(String entityType, String executionId);

    List<HarnessEntityRecord> listEntitiesByRef(String entityType, String refId);

    CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType,
                                                     String scopeKey,
                                                     String statusFilter,
                                                     String cursor,
                                                     int limit);

    RelationRecord getRelation(String relationId);

    List<RelationRecord> listRelations(String scopeKey);

    List<RelationRecord> listRelationsFrom(EntityKind fromKind, String fromId, RelationType type);

    List<RelationRecord> listRelationsTo(EntityKind toKind, String toId, RelationType type);

    LeaseRecord getLease(String leaseId);

    List<LeaseRecord> listLeasesByExecution(String executionId);

    /**
     * Lightweight single-SQL heartbeat renewal on {@code ai4j_harness_leases}
     * without locking {@code ai4j_harness_heads} or writing {@code ai4j_harness_events}.
     * Throws {@link HarnessConflictException} with code {@code EPOCH_FENCED} if expired,
     * released, or mismatched on worker / fencing token.
     */
    LeaseHeartbeatResult heartbeatLease(String executionId,
                                        String leaseId,
                                        long fencingToken,
                                        String workerId,
                                        long leaseDurationMillis);

    /**
     * Atomically claims the highest-priority eligible {@code READY} lease slot
     * directly on {@code ai4j_harness_leases} ({@code FOR UPDATE SKIP LOCKED} on PG,
     * atomic CAS on H2) without locking {@code ai4j_harness_heads}.
     */
    ClaimedLeaseSlot claimNextReadyLease(LeaseClaimRequest request);

    /**
     * Atomically locates and marks expired {@code ACTIVE} leases as {@code RELEASED}
     * ({@code FOR UPDATE SKIP LOCKED} on PG, atomic CAS on H2).
     */
    List<ClaimedLeaseSlot> releaseExpiredActiveLeases(long nowEpochMs, int limit);

    /** Releases a single lease row by id (used to compensate if an ineligible slot was claimed). */
    void releaseLeaseRow(String leaseId, long releasedAtEpochMs);

    /**
     * Atomically marks a claimed lease row {@code RELEASED} (preserving its monotonic
     * {@code fencing_token} history) and re-enqueues a fresh {@code READY} slot on
     * {@code ai4j_harness_leases} so recoverable Phase 2 activation conflicts never strand
     * a still-{@code READY} execution.
     */
    void requeueClaimedLease(ClaimedLeaseSlot slot, long releasedAtEpochMs);

    HarnessBlobRecord getBlob(String blobId);

    HarnessBlobRecord findBlobBySha256(String sha256);

    List<HarnessBlobRecord> listBlobsByEntity(String entityType, String entityId);

    void putBlob(HarnessBlobRecord blob);

    FleetNodeRecord getNode(String nodeId);

    List<FleetNodeRecord> listNodes(String statusFilter);

    void upsertNode(FleetNodeRecord node);

    /** Read-only action executed inside a tenant-fenced transaction. */
    interface ReadTransactionAction<T> {
        T execute(ReadContext ctx);
    }

    /** Read/write action executed inside a tenant-fenced ACID transaction. */
    interface WriteTransactionAction<T> {
        T execute(WriteContext ctx);
    }

    /** Targeted incremental read operations available inside a transaction. */
    interface ReadContext {

        String getTenantId();

        String getHarnessId();

        long currentStateVersion();

        long currentHeadSeq();

        WriterEpochFence currentWriterEpoch();

        HarnessEntityRecord getEntity(String entityType, String entityId);

        <T> T getEntityAs(String entityType, String entityId, Class<T> type);

        boolean entityExists(String entityType, String entityId);

        List<HarnessEntityRecord> listEntitiesByType(String entityType, String scopeKey, String statusFilter);

        List<HarnessEntityRecord> listEntitiesByTask(String entityType, String taskId);

        List<HarnessEntityRecord> listEntitiesByExecution(String entityType, String executionId);

        List<HarnessEntityRecord> listEntitiesByRef(String entityType, String refId);

        String getIdempotencyTarget(String key);

        RelationRecord getRelation(String relationId);

        RelationRecord findRelation(RelationType type,
                                    EntityKind fromKind,
                                    String fromId,
                                    EntityKind toKind,
                                    String toId);

        List<RelationRecord> listRelations(String scopeKey);

        List<RelationRecord> listRelationsFrom(EntityKind fromKind, String fromId, RelationType type);

        List<RelationRecord> listRelationsTo(EntityKind toKind, String toId, RelationType type);

        LeaseRecord getLease(String leaseId);

        List<LeaseRecord> listLeasesByExecution(String executionId);

        HarnessBlobRecord getBlob(String blobId);

        HarnessBlobRecord findBlobBySha256(String sha256);

        List<HarnessBlobRecord> listBlobsByEntity(String entityType, String entityId);

        FleetNodeRecord getNode(String nodeId);

        List<FleetNodeRecord> listNodes(String statusFilter);

        /**
         * Returns the most recent {@code limit} events inside the active read transaction
         * in ascending sequence order.
         */
        default List<HarnessEventRecord> listLatestEvents(int limit) {
            return java.util.Collections.emptyList();
        }
    }

    /**
     * Targeted incremental write operations with per-entity optimistic locking
     * ({@code entity_version}) and atomic event sequence allocation.
     */
    interface WriteContext extends ReadContext {

        /** Inserts a brand-new entity row, throwing {@link HarnessConflictException} on duplicate. */
        void insertEntity(HarnessEntityRecord entity);

        /**
         * Updates an existing entity row only if its stored {@code entity_version}
         * equals {@code expectedVersion}; otherwise throws {@link HarnessConflictException}
         * with error code {@code VERSION_CONFLICT}.
         */
        void updateEntityOptimistic(HarnessEntityRecord entity, long expectedVersion);

        /** Inserts or replaces an entity row (used for unversioned auxiliary records). */
        void upsertEntity(HarnessEntityRecord entity);

        void deleteEntity(String entityType, String entityId);

        void putIdempotency(String key, String targetId);

        void insertRelation(RelationRecord relation);

        void upsertLease(LeaseRecord lease,
                         String taskId,
                         String scopeKey,
                         String nodeId,
                         int priority,
                         List<String> requiredTags);

        void enqueueReadyLease(String executionId,
                               String taskId,
                               String scopeKey,
                               String targetNodeId,
                               int priority,
                               List<String> requiredTags);

        void releaseReadyLeasesForExecution(String executionId, long releasedAtEpochMs);

        void releaseReadyLeasesForTask(String taskId, long releasedAtEpochMs);

        long nextFencingTokenForExecution(String executionId);

        void putBlob(HarnessBlobRecord blob);

        void upsertNode(FleetNodeRecord node);

        /**
         * Atomically allocates the next {@code seq} from {@code ai4j_harness_heads}
         * and appends one event row to {@code ai4j_harness_events}.
         */
        HarnessEventRecord appendEvent(String eventType,
                                       String entityType,
                                       String entityId,
                                       long entityVersion,
                                       String actor,
                                       Map<String, Object> payload,
                                       String entitySnapshotPayloadJson,
                                       String idempotencyKey);
    }
}
