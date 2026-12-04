package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Multi-tenant, incremental JDBC Harness store backed by 7 core tables
 * ({@code heads / events / entities / leases / relations / blobs / nodes}).
 *
 * <p>Hot paths never read or write the legacy monolithic {@code ai4j_harness_state}
 * JSON snapshot. On PostgreSQL, every table enables {@code ENABLE + FORCE ROW LEVEL SECURITY}
 * and every read/write transaction binds {@code app.tenant_id} as its first statement
 * via {@code set_config('app.tenant_id', ?, true)} (fail-closed if absent). Legacy
 * {@code ai4j_harness_state} rows are migrated automatically once and kept untouched
 * as a read-only backup.</p>
 */
public final class JdbcHarnessStore implements HarnessIncrementalStore {

    private static final int DEFAULT_JOURNAL_RETENTION_VERSIONS = 128;
    private static final int DEFAULT_EVENT_LIMIT = 100;
    private static final Object SCHEMA_INIT_LOCK = new Object();

    private final DataSource dataSource;
    private final String harnessId;
    private final String pinnedTenantId;
    private final boolean requireTenantContext;
    private final HarnessSqlDialect dialect;
    private final boolean autoInitializeSchema;
    private final boolean autoMigrateLegacyState;
    private final int journalRetentionVersions;

    public JdbcHarnessStore(DataSource dataSource, String harnessId) {
        this(dataSource, harnessId, DEFAULT_JOURNAL_RETENTION_VERSIONS);
    }

    public JdbcHarnessStore(DataSource dataSource,
                            String harnessId,
                            int journalRetentionVersions) {
        this(builder()
                .dataSource(dataSource)
                .harnessId(harnessId)
                .journalRetentionVersions(journalRetentionVersions));
    }

    private JdbcHarnessStore(Builder builder) {
        if (builder.dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        this.dataSource = builder.dataSource;
        this.harnessId = builder.harnessId == null || builder.harnessId.trim().isEmpty()
                ? "default" : builder.harnessId.trim();
        this.pinnedTenantId = builder.tenantId == null ? null : TenantContext.normalizeTenantId(builder.tenantId);
        this.requireTenantContext = builder.requireTenantContext;
        this.dialect = builder.dialect == null ? HarnessSqlDialect.detect(this.dataSource) : builder.dialect;
        this.autoInitializeSchema = builder.autoInitializeSchema;
        this.autoMigrateLegacyState = builder.autoMigrateLegacyState;
        this.journalRetentionVersions = builder.journalRetentionVersions;
        initializeOnStartup();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Creates a multi-tenant store that fails closed unless {@link TenantContext} is bound. */
    public static JdbcHarnessStore multiTenant(DataSource dataSource, String harnessId) {
        return builder()
                .dataSource(dataSource)
                .harnessId(harnessId)
                .requireTenantContext(true)
                .build();
    }

    /** Creates a store pinned to a single explicit {@code tenantId}. */
    public static JdbcHarnessStore forTenant(DataSource dataSource, String tenantId, String harnessId) {
        return builder()
                .dataSource(dataSource)
                .tenantId(tenantId)
                .harnessId(harnessId)
                .build();
    }

    private void initializeOnStartup() {
        if (autoInitializeSchema) {
            try (Connection connection = dataSource.getConnection()) {
                synchronized (SCHEMA_INIT_LOCK) {
                    if (!dialect.allCoreTablesExist(connection)) {
                        dialect.executeCoreSchemaDdl(connection);
                        dialect.executeRlsPolicyDdl(connection);
                    }
                }
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot initialize JDBC Harness schema", error);
            }
        }
        if (autoMigrateLegacyState && canResolveTenantNow()) {
            String tenantId = resolveTenantId();
            TenantContext.executeInTransaction(dataSource, dialect, tenantId, false,
                    "cannot initialize JDBC Harness head/migration",
                    new TenantContext.TenantConnectionAction<Void>() {
                        @Override
                        public Void run(Connection connection, String effectiveTenantId) throws SQLException {
                            JdbcHarnessTableOps.ensureHeadRow(connection, dialect, effectiveTenantId, harnessId);
                            LegacyStateMigrator.migrateInTransaction(
                                    connection, dialect, effectiveTenantId, harnessId);
                            return null;
                        }
                    });
        }
    }

    /** Explicitly runs idempotent DDL for all 7 core tables, indexes, and PG FORCE RLS policies. */
    public void initializeSchema() {
        try (Connection connection = dataSource.getConnection()) {
            synchronized (SCHEMA_INIT_LOCK) {
                dialect.executeCoreSchemaDdl(connection);
                dialect.executeRlsPolicyDdl(connection);
            }
        } catch (SQLException error) {
            throw new HarnessStoreException("cannot initialize JDBC Harness schema", error);
        }
    }

    /** Explicitly runs one-time idempotent migration from legacy {@code ai4j_harness_state}. */
    public LegacyStateMigrator.MigrationReport migrateLegacyState() {
        return LegacyStateMigrator.migrateIfNeeded(dataSource, dialect, resolveTenantId(), harnessId);
    }

    public DataSource getDataSource() {
        return dataSource;
    }

    public int getJournalRetentionVersions() {
        return journalRetentionVersions;
    }

    @Override
    public String getHarnessId() {
        return harnessId;
    }

    @Override
    public HarnessSqlDialect getDialect() {
        return dialect;
    }

    @Override
    public String resolveTenantId() {
        String threadTenant = TenantContext.currentTenantId();
        if (requireTenantContext) {
            String required = TenantContext.requireTenantId();
            if (pinnedTenantId != null && !pinnedTenantId.equals(required)) {
                throw new HarnessConflictException(TenantContext.ERROR_TENANT_MISMATCH,
                        "TenantContext mismatch: store pinned to " + pinnedTenantId + " but context is " + required);
            }
            return required;
        }
        if (pinnedTenantId != null) {
            if (threadTenant != null && !threadTenant.trim().isEmpty()) {
                String normalizedThread = TenantContext.normalizeTenantId(threadTenant);
                if (!pinnedTenantId.equals(normalizedThread)) {
                    throw new HarnessConflictException(TenantContext.ERROR_TENANT_MISMATCH,
                            "TenantContext mismatch: store pinned to " + pinnedTenantId
                                    + " but context is " + normalizedThread);
                }
            }
            return pinnedTenantId;
        }
        if (threadTenant != null && !threadTenant.trim().isEmpty()) {
            return TenantContext.normalizeTenantId(threadTenant);
        }
        return TenantContext.DEFAULT_TENANT_ID;
    }

    private boolean canResolveTenantNow() {
        return !requireTenantContext || TenantContext.currentTenantId() != null;
    }

    // ---- Incremental transaction entrypoints ----

    @Override
    public <T> T inReadTransaction(final ReadTransactionAction<T> action) {
        if (action == null) {
            throw new IllegalArgumentException("read transaction action is required");
        }
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "JDBC Harness read transaction failed",
                new TenantContext.TenantConnectionAction<T>() {
                    @Override
                    public T run(Connection connection, String tenantId) {
                        return action.execute(new JdbcReadContext(connection, tenantId));
                    }
                });
    }

    @Override
    public <T> T inWriteTransaction(final WriteTransactionAction<T> action) {
        if (action == null) {
            throw new IllegalArgumentException("write transaction action is required");
        }
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "JDBC Harness write transaction failed",
                new TenantContext.TenantConnectionAction<T>() {
                    @Override
                    public T run(Connection connection, String tenantId) throws SQLException {
                        JdbcWriteContext ctx = new JdbcWriteContext(connection, tenantId);
                        T result = action.execute(ctx);
                        if (ctx.wroteAnything) {
                            JdbcHarnessTableOps.bumpHeadStateVersion(
                                    connection, dialect, tenantId, harnessId, HarnessSupport.now());
                        }
                        return result;
                    }
                });
    }

    // ---- Direct single-entity & indexed reads ----

    @Override
    public HarnessEntityRecord getEntity(final String entityType, final String entityId) {
        final String type = HarnessSupport.requireText(entityType, "entity type");
        final String id = HarnessSupport.requireText(entityId, "entity id");
        return inReadTransaction(new ReadTransactionAction<HarnessEntityRecord>() {
            @Override
            public HarnessEntityRecord execute(ReadContext ctx) {
                return ctx.getEntity(type, id);
            }
        });
    }

    @Override
    public List<HarnessEntityRecord> listEntitiesByType(final String entityType,
                                                        final String scopeKey,
                                                        final String statusFilter) {
        final String type = HarnessSupport.requireText(entityType, "entity type");
        return inReadTransaction(new ReadTransactionAction<List<HarnessEntityRecord>>() {
            @Override
            public List<HarnessEntityRecord> execute(ReadContext ctx) {
                return ctx.listEntitiesByType(type, scopeKey, statusFilter);
            }
        });
    }

    @Override
    public List<HarnessEntityRecord> listEntitiesByTask(final String entityType, final String taskId) {
        final String type = HarnessSupport.requireText(entityType, "entity type");
        final String tid = HarnessSupport.requireText(taskId, "task id");
        return inReadTransaction(new ReadTransactionAction<List<HarnessEntityRecord>>() {
            @Override
            public List<HarnessEntityRecord> execute(ReadContext ctx) {
                return ctx.listEntitiesByTask(type, tid);
            }
        });
    }

    @Override
    public List<HarnessEntityRecord> listEntitiesByExecution(final String entityType, final String executionId) {
        final String type = HarnessSupport.requireText(entityType, "entity type");
        final String eid = HarnessSupport.requireText(executionId, "execution id");
        return inReadTransaction(new ReadTransactionAction<List<HarnessEntityRecord>>() {
            @Override
            public List<HarnessEntityRecord> execute(ReadContext ctx) {
                return ctx.listEntitiesByExecution(type, eid);
            }
        });
    }

    @Override
    public List<HarnessEntityRecord> listEntitiesByRef(final String entityType, final String refId) {
        final String type = HarnessSupport.requireText(entityType, "entity type");
        final String rid = HarnessSupport.requireText(refId, "ref id");
        return inReadTransaction(new ReadTransactionAction<List<HarnessEntityRecord>>() {
            @Override
            public List<HarnessEntityRecord> execute(ReadContext ctx) {
                return ctx.listEntitiesByRef(type, rid);
            }
        });
    }

    @Override
    public CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType,
                                                            String statusFilter,
                                                            String cursor,
                                                            int limit) {
        return listEntitiesPage(entityType, null, statusFilter, cursor, limit);
    }

    @Override
    public CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType,
                                                            String scopeKey,
                                                            String statusFilter,
                                                            String cursor,
                                                            int limit) {
        final String normalizedType = HarnessSupport.trimToNull(entityType);
        final String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        final String normalizedStatus = HarnessSupport.trimToNull(statusFilter);
        final HarnessProjectionEngine.EntityCursor parsedCursor = HarnessProjectionEngine.decodeCursor(cursor);
        final int effectiveLimit = HarnessProjectionEngine.effectivePageLimit(limit);
        final int fetchLimit = effectiveLimit + 1;

        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "cannot query JDBC Harness entities page",
                new TenantContext.TenantConnectionAction<CursorPage<HarnessEntityRecord>>() {
                    @Override
                    public CursorPage<HarnessEntityRecord> run(Connection connection, String tenantId) throws SQLException {
                        if (HarnessEntityIndex.isDedicatedTableType(normalizedType)) {
                            List<HarnessEntityRecord> all = loadDedicatedTableAsEntities(
                                    connection, tenantId, normalizedType, normalizedScope, normalizedStatus);
                            return HarnessProjectionEngine.paginateEntities(
                                    all, normalizedType, normalizedStatus, cursor, effectiveLimit);
                        }
                        long totalCount = JdbcHarnessTableOps.countEntities(
                                connection, tenantId, harnessId, normalizedType, normalizedScope, normalizedStatus);
                        List<HarnessEntityRecord> rows = JdbcHarnessTableOps.queryEntityPage(
                                connection, tenantId, harnessId, normalizedType, normalizedScope,
                                normalizedStatus, parsedCursor, fetchLimit);
                        boolean hasMore = rows.size() > effectiveLimit;
                        List<HarnessEntityRecord> items = hasMore
                                ? new ArrayList<HarnessEntityRecord>(rows.subList(0, effectiveLimit))
                                : rows;
                        String nextCursor = null;
                        if (hasMore && !items.isEmpty()) {
                            HarnessEntityRecord last = items.get(items.size() - 1);
                            nextCursor = HarnessProjectionEngine.encodeCursor(
                                    last.getEntityType(), last.getEntityId());
                        }
                        return CursorPage.<HarnessEntityRecord>builder()
                                .items(items)
                                .nextCursor(nextCursor)
                                .hasMore(hasMore)
                                .totalCount(totalCount)
                                .build();
                    }
                });
    }

    // ---- Relation / Lease / Blob / Node direct methods ----

    @Override
    public RelationRecord getRelation(final String relationId) {
        final String id = HarnessSupport.requireText(relationId, "relation id");
        return inReadTransaction(new ReadTransactionAction<RelationRecord>() {
            @Override
            public RelationRecord execute(ReadContext ctx) {
                return ctx.getRelation(id);
            }
        });
    }

    @Override
    public List<RelationRecord> listRelations(final String scopeKey) {
        return inReadTransaction(new ReadTransactionAction<List<RelationRecord>>() {
            @Override
            public List<RelationRecord> execute(ReadContext ctx) {
                return ctx.listRelations(scopeKey);
            }
        });
    }

    @Override
    public List<RelationRecord> listRelationsFrom(final EntityKind fromKind,
                                                  final String fromId,
                                                  final RelationType type) {
        return inReadTransaction(new ReadTransactionAction<List<RelationRecord>>() {
            @Override
            public List<RelationRecord> execute(ReadContext ctx) {
                return ctx.listRelationsFrom(fromKind, fromId, type);
            }
        });
    }

    @Override
    public List<RelationRecord> listRelationsTo(final EntityKind toKind,
                                                final String toId,
                                                final RelationType type) {
        return inReadTransaction(new ReadTransactionAction<List<RelationRecord>>() {
            @Override
            public List<RelationRecord> execute(ReadContext ctx) {
                return ctx.listRelationsTo(toKind, toId, type);
            }
        });
    }

    @Override
    public LeaseRecord getLease(final String leaseId) {
        final String id = HarnessSupport.requireText(leaseId, "lease id");
        return inReadTransaction(new ReadTransactionAction<LeaseRecord>() {
            @Override
            public LeaseRecord execute(ReadContext ctx) {
                return ctx.getLease(id);
            }
        });
    }

    @Override
    public List<LeaseRecord> listLeasesByExecution(final String executionId) {
        final String id = HarnessSupport.requireText(executionId, "execution id");
        return inReadTransaction(new ReadTransactionAction<List<LeaseRecord>>() {
            @Override
            public List<LeaseRecord> execute(ReadContext ctx) {
                return ctx.listLeasesByExecution(id);
            }
        });
    }

    @Override
    public HarnessBlobRecord getBlob(final String blobId) {
        final String id = HarnessSupport.requireText(blobId, "blob id");
        return inReadTransaction(new ReadTransactionAction<HarnessBlobRecord>() {
            @Override
            public HarnessBlobRecord execute(ReadContext ctx) {
                return ctx.getBlob(id);
            }
        });
    }

    @Override
    public HarnessBlobRecord findBlobBySha256(final String sha256) {
        final String hash = HarnessSupport.requireText(sha256, "sha256");
        return inReadTransaction(new ReadTransactionAction<HarnessBlobRecord>() {
            @Override
            public HarnessBlobRecord execute(ReadContext ctx) {
                return ctx.findBlobBySha256(hash);
            }
        });
    }

    @Override
    public void putBlob(final HarnessBlobRecord blob) {
        if (blob == null) {
            throw new HarnessValidationException("blob record is required");
        }
        inWriteTransaction(new WriteTransactionAction<Void>() {
            @Override
            public Void execute(WriteContext ctx) {
                ctx.putBlob(blob);
                return null;
            }
        });
    }

    @Override
    public FleetNodeRecord getNode(final String nodeId) {
        final String id = HarnessSupport.requireText(nodeId, "node id");
        return inReadTransaction(new ReadTransactionAction<FleetNodeRecord>() {
            @Override
            public FleetNodeRecord execute(ReadContext ctx) {
                return ctx.getNode(id);
            }
        });
    }

    @Override
    public List<FleetNodeRecord> listNodes(final String statusFilter) {
        return inReadTransaction(new ReadTransactionAction<List<FleetNodeRecord>>() {
            @Override
            public List<FleetNodeRecord> execute(ReadContext ctx) {
                return ctx.listNodes(statusFilter);
            }
        });
    }

    @Override
    public void upsertNode(final FleetNodeRecord node) {
        if (node == null) {
            throw new HarnessValidationException("node record is required");
        }
        inWriteTransaction(new WriteTransactionAction<Void>() {
            @Override
            public Void execute(WriteContext ctx) {
                ctx.upsertNode(node);
                return null;
            }
        });
    }

    // ---- HarnessStore compat methods (assembled purely from incremental tables; zero ai4j_harness_state I/O) ----

    @Override
    public HarnessState load() {
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "cannot load JDBC Harness state",
                new TenantContext.TenantConnectionAction<HarnessState>() {
                    @Override
                    public HarnessState run(Connection connection, String tenantId) throws SQLException {
                        return assembleStateFromIncrementalTables(connection, tenantId);
                    }
                });
    }

    @Override
    public HarnessState update(final HarnessStateMutation mutation) {
        if (mutation == null) {
            throw new IllegalArgumentException("Harness mutation is required");
        }
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "JDBC Harness update failed",
                new TenantContext.TenantConnectionAction<HarnessState>() {
                    @Override
                    public HarnessState run(Connection connection, String tenantId) throws SQLException {
                        JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.lockHeadRow(
                                connection, dialect, tenantId, harnessId);
                        HarnessState current = assembleStateFromIncrementalTables(connection, tenantId);
                        current.setVersion(head.stateVersion);
                        HarnessState next = mutation.apply(current.copy());
                        if (next == null) {
                            throw new HarnessStoreException("Harness mutation returned null");
                        }
                        next.ensureCollections();
                        next.setHarnessId(harnessId);
                        long nextVersion = head.stateVersion + 1L;
                        long now = System.currentTimeMillis();
                        next.setVersion(nextVersion);
                        next.setUpdatedAtEpochMs(now);

                        long nextHeadSeq = syncIncrementalDelta(connection, tenantId, current, next, head.headSeq);
                        JdbcHarnessTableOps.updateHeadCounters(
                                connection, tenantId, harnessId, nextVersion, nextHeadSeq, now);
                        return next.copy();
                    }
                });
    }

    // ---- HarnessEventStore CQRS fenced append, event tail, rebuild, writer epoch ----

    @Override
    public MutationReceipt appendEventAndProject(HarnessEventRecord event) {
        return appendEventAndProject(event, null, null);
    }

    @Override
    public MutationReceipt appendEventAndProject(final HarnessEventRecord event,
                                                 final String entityStatus,
                                                 final String entityPayloadJson) {
        if (event == null) {
            throw new HarnessValidationException("event record is required");
        }
        final String entityType = HarnessSupport.requireText(event.getEntityType(), "entity type");
        final String entityId = HarnessSupport.requireText(event.getEntityId(), "entity id");
        final String eventType = HarnessSupport.requireText(event.getEventType(), "event type");
        final String idempotencyKey = HarnessSupport.trimToNull(event.getIdempotencyKey());
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "JDBC Harness appendEventAndProject failed",
                new TenantContext.TenantConnectionAction<MutationReceipt>() {
                    @Override
                    public MutationReceipt run(Connection connection, String tenantId) throws SQLException {
                        JdbcHarnessTableOps.ensureHeadRow(connection, dialect, tenantId, harnessId);
                        JdbcHarnessTableOps.HeadRow currentHead = JdbcHarnessTableOps.selectHead(
                                connection, tenantId, harnessId, false);
                        long currentEpoch = currentHead == null ? 0L : currentHead.writerEpoch;
                        if (event.getWriterEpoch() < currentEpoch) {
                            return MutationReceipt.builder()
                                    .outcome(MutationReceipt.Outcome.EPOCH_FENCED)
                                    .entityType(entityType)
                                    .entityId(entityId)
                                    .writerEpoch(currentEpoch)
                                    .idempotencyKey(idempotencyKey)
                                    .message("writer epoch " + event.getWriterEpoch()
                                            + " is fenced by current epoch " + currentEpoch)
                                    .build();
                        }
                        if (idempotencyKey != null) {
                            HarnessEventRecord duplicate = JdbcHarnessTableOps.findEventByIdempotencyKey(
                                    connection, tenantId, harnessId, idempotencyKey);
                            if (duplicate != null) {
                                return MutationReceipt.builder()
                                        .outcome(MutationReceipt.Outcome.IDEMPOTENT_REPLAY)
                                        .seq(duplicate.getSeq())
                                        .entityType(duplicate.getEntityType())
                                        .entityId(duplicate.getEntityId())
                                        .entityVersion(duplicate.getEntityVersion())
                                        .writerEpoch(duplicate.getWriterEpoch())
                                        .idempotencyKey(idempotencyKey)
                                        .message("idempotent replay for key: " + idempotencyKey)
                                        .build();
                            }
                        }

                        // Single-entity row lock + optimistic CAS (zero ai4j_harness_state lock!)
                        HarnessEntityRecord currentEntity = JdbcHarnessTableOps.getEntity(
                                connection, tenantId, harnessId, entityType, entityId, true);
                        long currentEntityVersion = currentEntity == null ? 0L : currentEntity.getEntityVersion();
                        if (event.getExpectedVersion() != null
                                && event.getExpectedVersion().longValue() != currentEntityVersion) {
                            return MutationReceipt.builder()
                                    .outcome(MutationReceipt.Outcome.VERSION_CONFLICT)
                                    .entityType(entityType)
                                    .entityId(entityId)
                                    .entityVersion(currentEntityVersion)
                                    .writerEpoch(currentEpoch)
                                    .idempotencyKey(idempotencyKey)
                                    .message("expected version " + event.getExpectedVersion()
                                            + " but current version is " + currentEntityVersion)
                                    .build();
                        }

                        long nextEntityVersion = currentEntityVersion + 1L;
                        long ts = event.getTimestampEpochMs() > 0L
                                ? event.getTimestampEpochMs() : System.currentTimeMillis();
                        String eventId = HarnessSupport.trimToNull(event.getEventId());
                        if (eventId == null) {
                            eventId = "evt_" + UUID.randomUUID().toString().replace("-", "");
                        }
                        String payloadJson = event.getPayloadJson();
                        if (payloadJson == null || payloadJson.trim().isEmpty()) {
                            payloadJson = entityPayloadJson != null ? entityPayloadJson : "{}";
                        }

                        HarnessEventRecord draftEvent = HarnessEventRecord.builder()
                                .eventId(eventId)
                                .harnessId(harnessId)
                                .entityType(entityType)
                                .entityId(entityId)
                                .eventType(eventType)
                                .expectedVersion(event.getExpectedVersion())
                                .entityVersion(nextEntityVersion)
                                .writerEpoch(event.getWriterEpoch())
                                .actor(HarnessSupport.trimToNull(event.getActor()))
                                .idempotencyKey(idempotencyKey)
                                .timestampEpochMs(ts)
                                .payloadJson(payloadJson)
                                .build();

                        HarnessEntityRecord nextEntity = HarnessProjectionEngine.projectEvent(
                                harnessId, currentEntity, draftEvent, entityStatus, entityPayloadJson);
                        nextEntity.setTenantId(tenantId);

                        // Apply entity write atomically with CAS before allocating head seq.
                        if (currentEntity == null) {
                            boolean inserted = JdbcHarnessTableOps.insertEntityIfAbsent(
                                    connection, dialect, tenantId, harnessId, nextEntity);
                            if (!inserted) {
                                HarnessEntityRecord winner = JdbcHarnessTableOps.getEntity(
                                        connection, tenantId, harnessId, entityType, entityId, false);
                                long winnerVersion = winner == null ? 1L : winner.getEntityVersion();
                                return MutationReceipt.builder()
                                        .outcome(MutationReceipt.Outcome.VERSION_CONFLICT)
                                        .entityType(entityType)
                                        .entityId(entityId)
                                        .entityVersion(winnerVersion)
                                        .writerEpoch(currentEpoch)
                                        .idempotencyKey(idempotencyKey)
                                        .message("concurrent insert conflict on " + entityType + ":" + entityId)
                                        .build();
                            }
                        } else {
                            int updated = JdbcHarnessTableOps.updateEntityOptimistic(
                                    connection, dialect, tenantId, harnessId, nextEntity, currentEntityVersion);
                            if (updated != 1) {
                                HarnessEntityRecord latest = JdbcHarnessTableOps.getEntity(
                                        connection, tenantId, harnessId, entityType, entityId, false);
                                long latestVersion = latest == null ? currentEntityVersion : latest.getEntityVersion();
                                return MutationReceipt.builder()
                                        .outcome(MutationReceipt.Outcome.VERSION_CONFLICT)
                                        .entityType(entityType)
                                        .entityId(entityId)
                                        .entityVersion(latestVersion)
                                        .writerEpoch(currentEpoch)
                                        .idempotencyKey(idempotencyKey)
                                        .message("optimistic lock conflict on " + entityType + ":" + entityId)
                                        .build();
                            }
                        }

                        syncDedicatedTableIfApplicable(connection, tenantId, nextEntity);

                        // Lock head briefly to re-verify writer_epoch and allocate seq + state_version.
                        JdbcHarnessTableOps.HeadRow lockedHead = JdbcHarnessTableOps.lockHeadRow(
                                connection, dialect, tenantId, harnessId);
                        if (event.getWriterEpoch() < lockedHead.writerEpoch) {
                            // Roll back by throwing? No — returning EPOCH_FENCED must NOT commit the entity write!
                            connection.rollback();
                            return MutationReceipt.builder()
                                    .outcome(MutationReceipt.Outcome.EPOCH_FENCED)
                                    .entityType(entityType)
                                    .entityId(entityId)
                                    .writerEpoch(lockedHead.writerEpoch)
                                    .idempotencyKey(idempotencyKey)
                                    .message("writer epoch " + event.getWriterEpoch()
                                            + " is fenced by current epoch " + lockedHead.writerEpoch)
                                    .build();
                        }
                        long nextSeq = lockedHead.headSeq + 1L;
                        long nextStateVersion = lockedHead.stateVersion + 1L;
                        HarnessEventRecord storedEvent = draftEvent.toBuilder().seq(nextSeq).build();
                        JdbcHarnessTableOps.insertEvent(connection, dialect, tenantId, harnessId, storedEvent);
                        JdbcHarnessTableOps.updateHeadCounters(
                                connection, tenantId, harnessId, nextStateVersion, nextSeq, ts);

                        return MutationReceipt.builder()
                                .outcome(MutationReceipt.Outcome.APPLIED)
                                .seq(nextSeq)
                                .entityType(entityType)
                                .entityId(entityId)
                                .entityVersion(nextEntity.getEntityVersion())
                                .writerEpoch(storedEvent.getWriterEpoch())
                                .idempotencyKey(idempotencyKey)
                                .message("applied")
                                .build();
                    }
                });
    }

    @Override
    public List<HarnessEventRecord> listEventsSince(final long afterSeq, int limit) {
        final int effectiveLimit = limit <= 0 ? DEFAULT_EVENT_LIMIT : limit;
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "cannot query JDBC Harness events",
                new TenantContext.TenantConnectionAction<List<HarnessEventRecord>>() {
                    @Override
                    public List<HarnessEventRecord> run(Connection connection, String tenantId) throws SQLException {
                        return JdbcHarnessTableOps.listEventsSince(
                                connection, tenantId, harnessId, afterSeq, effectiveLimit);
                    }
                });
    }

    @Override
    public int rebuildEntitiesFromEvents() {
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "JDBC Harness rebuildEntitiesFromEvents failed",
                new TenantContext.TenantConnectionAction<Integer>() {
                    @Override
                    public Integer run(Connection connection, String tenantId) throws SQLException {
                        JdbcHarnessTableOps.lockHeadRow(connection, dialect, tenantId, harnessId);
                        JdbcHarnessTableOps.deleteAllDomainEntities(connection, tenantId, harnessId);
                        List<HarnessEventRecord> events = JdbcHarnessTableOps.listAllEvents(
                                connection, tenantId, harnessId);
                        Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> rebuilt =
                                HarnessProjectionEngine.foldEvents(harnessId, events);
                        for (HarnessEntityRecord entity : rebuilt.values()) {
                            entity.setTenantId(tenantId);
                            if (HarnessEntityIndex.isDedicatedTableType(entity.getEntityType())) {
                                syncDedicatedTableIfApplicable(connection, tenantId, entity);
                            } else {
                                JdbcHarnessTableOps.upsertEntity(connection, dialect, tenantId, harnessId, entity);
                            }
                        }
                        return rebuilt.size();
                    }
                });
    }

    @Override
    public WriterEpochFence claimWriterEpoch(String nodeId, final long expectedEpoch) {
        final String holder = HarnessSupport.requireText(nodeId, "node id");
        if (expectedEpoch < 0L) {
            throw new HarnessValidationException("expected writer epoch must be >= 0");
        }
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "JDBC Harness claimWriterEpoch failed",
                new TenantContext.TenantConnectionAction<WriterEpochFence>() {
                    @Override
                    public WriterEpochFence run(Connection connection, String tenantId) throws SQLException {
                        JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.lockHeadRow(
                                connection, dialect, tenantId, harnessId);
                        if (head.writerEpoch != expectedEpoch) {
                            throw new HarnessConflictException("writer epoch mismatch for " + harnessId
                                    + ": expected " + expectedEpoch + ", current " + head.writerEpoch);
                        }
                        long nextEpoch = expectedEpoch + 1L;
                        long acquiredAt = System.currentTimeMillis();
                        int updated = JdbcHarnessTableOps.claimHeadWriterEpoch(
                                connection, tenantId, harnessId, expectedEpoch, nextEpoch, holder, acquiredAt);
                        if (updated != 1) {
                            throw new HarnessConflictException("writer epoch compare-and-set failed for " + harnessId);
                        }
                        return new WriterEpochFence(nextEpoch, holder, acquiredAt);
                    }
                });
    }

    @Override
    public WriterEpochFence currentWriterEpoch() {
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "cannot load JDBC Harness writer epoch",
                new TenantContext.TenantConnectionAction<WriterEpochFence>() {
                    @Override
                    public WriterEpochFence run(Connection connection, String tenantId) throws SQLException {
                        JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.selectHead(
                                connection, tenantId, harnessId, false);
                        if (head == null) {
                            return new WriterEpochFence(0L, null, 0L);
                        }
                        return new WriterEpochFence(head.writerEpoch, head.holderNodeId, head.epochAcquiredAt);
                    }
                });
    }

    // ---- Internal incremental assembly & delta sync ----

    private HarnessState assembleStateFromIncrementalTables(Connection connection,
                                                            String tenantId) throws SQLException {
        JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.selectHead(connection, tenantId, harnessId, false);
        HarnessState state = HarnessState.empty(harnessId);
        if (head != null) {
            state.setSchemaVersion(head.schemaVersion);
            state.setVersion(head.stateVersion);
            state.setUpdatedAtEpochMs(head.updatedAt);
        }
        state.ensureCollections();

        List<HarnessEntityRecord> entities = JdbcHarnessTableOps.listAllEntities(connection, tenantId, harnessId);
        for (HarnessEntityRecord entity : entities) {
            HarnessEntityIndex.applyEntityStrict(state, entity, harnessId);
        }
        for (RelationRecord relation : JdbcHarnessTableOps.listRelations(connection, tenantId, harnessId, null)) {
            if (relation != null && relation.getRelationId() != null) {
                state.getRelations().put(relation.getRelationId(), relation);
            }
        }
        for (LeaseRecord lease : JdbcHarnessTableOps.listAllLeases(connection, tenantId, harnessId)) {
            if (lease != null && lease.getLeaseId() != null) {
                state.getLeases().put(lease.getLeaseId(), lease);
            }
        }
        for (FleetNodeRecord node : JdbcHarnessTableOps.listNodes(connection, tenantId, harnessId, null)) {
            if (node != null && node.getNodeId() != null) {
                state.getFleetNodes().put(node.getNodeId(), node);
            }
        }
        List<HarnessEventRecord> events = JdbcHarnessTableOps.listAllEvents(connection, tenantId, harnessId);
        state.setEvents(events);
        return state;
    }

    private long syncIncrementalDelta(Connection connection,
                                      String tenantId,
                                      HarnessState previous,
                                      HarnessState next,
                                      long currentHeadSeq) throws SQLException {
        Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> before =
                HarnessEntityIndex.extractTableEntitiesFromState(tenantId, harnessId, previous);
        Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> after =
                HarnessEntityIndex.extractTableEntitiesFromState(tenantId, harnessId, next);
        Map<HarnessProjectionEngine.EntityKey, Long> existingVersions =
                JdbcHarnessTableOps.selectEntityVersions(connection, tenantId, harnessId);

        for (Map.Entry<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> entry : after.entrySet()) {
            HarnessEntityRecord prevEntity = before.get(entry.getKey());
            HarnessEntityRecord nextEntity = entry.getValue();
            if (prevEntity == null
                    || !HarnessSupport.safeEquals(prevEntity.getStatus(), nextEntity.getStatus())
                    || !HarnessSupport.safeEquals(prevEntity.getPayloadJson(), nextEntity.getPayloadJson())) {
                Long storedVer = existingVersions.get(entry.getKey());
                long resolvedVersion = storedVer == null
                        ? nextEntity.getEntityVersion()
                        : Math.max(nextEntity.getEntityVersion(), storedVer.longValue());
                nextEntity.setEntityVersion(resolvedVersion);
                JdbcHarnessTableOps.upsertEntity(connection, dialect, tenantId, harnessId, nextEntity);
            }
        }
        for (HarnessProjectionEngine.EntityKey key : before.keySet()) {
            if (!after.containsKey(key)) {
                JdbcHarnessTableOps.deleteEntity(connection, tenantId, harnessId, key.entityType, key.entityId);
            }
        }

        // Relations delta
        Map<String, RelationRecord> prevRels = previous.getRelations();
        Map<String, RelationRecord> nextRels = next.getRelations();
        for (Map.Entry<String, RelationRecord> entry : nextRels.entrySet()) {
            RelationRecord prev = prevRels.get(entry.getKey());
            RelationRecord curr = entry.getValue();
            if (curr != null && (prev == null || !HarnessJson.toJson(prev).equals(HarnessJson.toJson(curr)))) {
                JdbcHarnessTableOps.upsertRelation(connection, dialect, tenantId, harnessId, curr);
            }
        }
        for (String relId : prevRels.keySet()) {
            if (!nextRels.containsKey(relId)) {
                JdbcHarnessTableOps.deleteRelation(connection, tenantId, harnessId, relId);
            }
        }

        // Leases delta
        Map<String, LeaseRecord> prevLeases = previous.getLeases();
        Map<String, LeaseRecord> nextLeases = next.getLeases();
        for (Map.Entry<String, LeaseRecord> entry : nextLeases.entrySet()) {
            LeaseRecord prev = prevLeases.get(entry.getKey());
            LeaseRecord curr = entry.getValue();
            if (curr != null && (prev == null || !HarnessJson.toJson(prev).equals(HarnessJson.toJson(curr)))) {
                ExecutionRecord exec = curr.getExecutionId() == null
                        ? null : next.getExecutions().get(curr.getExecutionId());
                JdbcHarnessTableOps.upsertLease(connection, dialect, tenantId, harnessId, curr,
                        exec == null ? null : exec.getTaskId(),
                        exec == null ? null : exec.getScopeKey(),
                        exec == null ? null : exec.getAssignedNodeId(),
                        0,
                        exec == null ? null : exec.getRequiredTags());
            }
        }
        for (String leaseId : prevLeases.keySet()) {
            if (!nextLeases.containsKey(leaseId)) {
                JdbcHarnessTableOps.deleteLease(connection, tenantId, harnessId, leaseId);
            }
        }

        // Fleet nodes delta
        Map<String, FleetNodeRecord> prevNodes = previous.getFleetNodes();
        Map<String, FleetNodeRecord> nextNodes = next.getFleetNodes();
        for (Map.Entry<String, FleetNodeRecord> entry : nextNodes.entrySet()) {
            FleetNodeRecord prev = prevNodes.get(entry.getKey());
            FleetNodeRecord curr = entry.getValue();
            if (curr != null && (prev == null || !HarnessJson.toJson(prev).equals(HarnessJson.toJson(curr)))) {
                JdbcHarnessTableOps.upsertNode(connection, dialect, tenantId, harnessId, curr);
            }
        }
        for (String nodeId : prevNodes.keySet()) {
            if (!nextNodes.containsKey(nodeId)) {
                JdbcHarnessTableOps.deleteNode(connection, tenantId, harnessId, nodeId);
            }
        }

        // Append newly added events
        long maxSeq = currentHeadSeq;
        int prevEvents = previous.getEvents() == null ? 0 : previous.getEvents().size();
        List<HarnessEventRecord> nextEvents = next.getEvents();
        if (nextEvents != null && nextEvents.size() > prevEvents) {
            Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> allProjected =
                    HarnessProjectionEngine.extractEntitiesFromState(harnessId, next);
            for (int i = prevEvents; i < nextEvents.size(); i++) {
                HarnessEventRecord raw = nextEvents.get(i);
                if (raw == null) {
                    continue;
                }
                long seq = Math.max(maxSeq + 1L, raw.getSeq());
                maxSeq = seq;
                HarnessEventRecord enriched = HarnessProjectionEngine.enrichEventForLedger(
                        harnessId, seq, raw, allProjected);
                JdbcHarnessTableOps.insertEvent(connection, dialect, tenantId, harnessId, enriched);
            }
        }
        return maxSeq;
    }

    private void syncDedicatedTableIfApplicable(Connection connection,
                                                String tenantId,
                                                HarnessEntityRecord entity) throws SQLException {
        if (entity == null || entity.getPayloadJson() == null) {
            return;
        }
        String type = entity.getEntityType();
        if (HarnessEntityIndex.TYPE_RELATION.equals(type)) {
            try {
                RelationRecord rel = HarnessJson.fromJson(entity.getPayloadJson(), RelationRecord.class);
                if (rel != null && rel.getType() != null && rel.getFromKind() != null && rel.getToKind() != null
                        && rel.getFromId() != null && rel.getToId() != null) {
                    if (rel.getRelationId() == null) {
                        rel.setRelationId(entity.getEntityId());
                    }
                    JdbcHarnessTableOps.upsertRelation(connection, dialect, tenantId, harnessId, rel);
                }
            } catch (RuntimeException ignored) {
                // Raw partial event payload; leave entity projection row intact.
            }
        } else if (HarnessEntityIndex.TYPE_LEASE.equals(type)) {
            try {
                LeaseRecord lease = HarnessJson.fromJson(entity.getPayloadJson(), LeaseRecord.class);
                if (lease != null && lease.getExecutionId() != null) {
                    if (lease.getLeaseId() == null) {
                        lease.setLeaseId(entity.getEntityId());
                    }
                    JdbcHarnessTableOps.upsertLease(connection, dialect, tenantId, harnessId, lease,
                            null, null, null, 0, null);
                }
            } catch (RuntimeException ignored) {
                // Raw partial event payload.
            }
        } else if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(type)) {
            try {
                FleetNodeRecord node = HarnessJson.fromJson(entity.getPayloadJson(), FleetNodeRecord.class);
                if (node != null) {
                    if (node.getNodeId() == null) {
                        node.setNodeId(entity.getEntityId());
                    }
                    JdbcHarnessTableOps.upsertNode(connection, dialect, tenantId, harnessId, node);
                }
            } catch (RuntimeException ignored) {
                // Raw partial event payload.
            }
        }
    }

    private List<HarnessEntityRecord> loadDedicatedTableAsEntities(Connection connection,
                                                                   String tenantId,
                                                                   String entityType,
                                                                   String scopeKey,
                                                                   String statusFilter) throws SQLException {
        List<HarnessEntityRecord> result = new ArrayList<HarnessEntityRecord>();
        if (HarnessEntityIndex.TYPE_RELATION.equals(entityType)) {
            for (RelationRecord r : JdbcHarnessTableOps.listRelations(connection, tenantId, harnessId, scopeKey)) {
                String st = r.getType() == null ? null : r.getType().name();
                if (statusFilter != null && !statusFilter.equals(st)) {
                    continue;
                }
                result.add(HarnessEntityRecord.builder()
                        .tenantId(tenantId)
                        .harnessId(harnessId)
                        .entityType(HarnessEntityIndex.TYPE_RELATION)
                        .entityId(r.getRelationId())
                        .entityVersion(1L)
                        .scopeKey(r.getScopeKey())
                        .status(st)
                        .updatedAtEpochMs(r.getCreatedAtEpochMs())
                        .payloadJson(HarnessJson.toJson(r))
                        .build());
            }
        } else if (HarnessEntityIndex.TYPE_LEASE.equals(entityType)) {
            for (LeaseRecord r : JdbcHarnessTableOps.listAllLeases(connection, tenantId, harnessId)) {
                String st = r.getReleasedAtEpochMs() > 0L ? "RELEASED" : "ACTIVE";
                if (statusFilter != null && !statusFilter.equals(st)) {
                    continue;
                }
                result.add(HarnessEntityRecord.builder()
                        .tenantId(tenantId)
                        .harnessId(harnessId)
                        .entityType(HarnessEntityIndex.TYPE_LEASE)
                        .entityId(r.getLeaseId())
                        .entityVersion(1L)
                        .executionId(r.getExecutionId())
                        .status(st)
                        .updatedAtEpochMs(Math.max(r.getAcquiredAtEpochMs(), r.getReleasedAtEpochMs()))
                        .payloadJson(HarnessJson.toJson(r))
                        .build());
            }
        } else if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(entityType)) {
            for (FleetNodeRecord r : JdbcHarnessTableOps.listNodes(connection, tenantId, harnessId, statusFilter)) {
                String st = r.getStatus() == null ? null : r.getStatus().name();
                result.add(HarnessEntityRecord.builder()
                        .tenantId(tenantId)
                        .harnessId(harnessId)
                        .entityType(HarnessEntityIndex.TYPE_FLEET_NODE)
                        .entityId(r.getNodeId())
                        .entityVersion(Math.max(1L, r.getVersion()))
                        .status(st)
                        .updatedAtEpochMs(Math.max(r.getJoinedAtEpochMs(), r.getLastHeartbeatEpochMs()))
                        .payloadJson(HarnessJson.toJson(r))
                        .build());
            }
        }
        return result;
    }

    // ---- Transaction Context implementations ----

    private class JdbcReadContext implements ReadContext {

        final Connection connection;
        final String tenantId;

        JdbcReadContext(Connection connection, String tenantId) {
            this.connection = connection;
            this.tenantId = tenantId;
        }

        @Override
        public String getTenantId() {
            return tenantId;
        }

        @Override
        public String getHarnessId() {
            return harnessId;
        }

        @Override
        public long currentStateVersion() {
            try {
                JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.selectHead(
                        connection, tenantId, harnessId, false);
                return head == null ? 0L : head.stateVersion;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot read state version", error);
            }
        }

        @Override
        public long currentHeadSeq() {
            try {
                JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.selectHead(
                        connection, tenantId, harnessId, false);
                return head == null ? 0L : head.headSeq;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot read head seq", error);
            }
        }

        @Override
        public WriterEpochFence currentWriterEpoch() {
            return readCurrentWriterEpoch();
        }

        final WriterEpochFence readCurrentWriterEpoch() {
            try {
                JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.selectHead(
                        connection, tenantId, harnessId, false);
                if (head == null) {
                    return new WriterEpochFence(0L, null, 0L);
                }
                return new WriterEpochFence(head.writerEpoch, head.holderNodeId, head.epochAcquiredAt);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot read writer epoch", error);
            }
        }

        @Override
        public HarnessEntityRecord getEntity(String entityType, String entityId) {
            try {
                if (HarnessEntityIndex.TYPE_RELATION.equals(entityType)) {
                    RelationRecord r = JdbcHarnessTableOps.getRelation(connection, tenantId, harnessId, entityId);
                    if (r == null) return null;
                    return HarnessEntityRecord.builder()
                            .tenantId(tenantId).harnessId(harnessId)
                            .entityType(HarnessEntityIndex.TYPE_RELATION).entityId(r.getRelationId())
                            .entityVersion(1L).scopeKey(r.getScopeKey())
                            .status(r.getType() == null ? null : r.getType().name())
                            .updatedAtEpochMs(r.getCreatedAtEpochMs()).payloadJson(HarnessJson.toJson(r)).build();
                }
                if (HarnessEntityIndex.TYPE_LEASE.equals(entityType)) {
                    LeaseRecord r = JdbcHarnessTableOps.getLease(connection, tenantId, harnessId, entityId);
                    if (r == null) return null;
                    return HarnessEntityRecord.builder()
                            .tenantId(tenantId).harnessId(harnessId)
                            .entityType(HarnessEntityIndex.TYPE_LEASE).entityId(r.getLeaseId())
                            .entityVersion(1L).executionId(r.getExecutionId())
                            .status(r.getReleasedAtEpochMs() > 0L ? "RELEASED" : "ACTIVE")
                            .updatedAtEpochMs(Math.max(r.getAcquiredAtEpochMs(), r.getReleasedAtEpochMs()))
                            .payloadJson(HarnessJson.toJson(r)).build();
                }
                if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(entityType)) {
                    FleetNodeRecord r = JdbcHarnessTableOps.getNode(connection, tenantId, harnessId, entityId);
                    if (r == null) return null;
                    return HarnessEntityRecord.builder()
                            .tenantId(tenantId).harnessId(harnessId)
                            .entityType(HarnessEntityIndex.TYPE_FLEET_NODE).entityId(r.getNodeId())
                            .entityVersion(Math.max(1L, r.getVersion()))
                            .status(r.getStatus() == null ? null : r.getStatus().name())
                            .updatedAtEpochMs(Math.max(r.getJoinedAtEpochMs(), r.getLastHeartbeatEpochMs()))
                            .payloadJson(HarnessJson.toJson(r)).build();
                }
                return JdbcHarnessTableOps.getEntity(connection, tenantId, harnessId, entityType, entityId, false);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot read entity " + entityType + ":" + entityId, error);
            }
        }

        @Override
        public <T> T getEntityAs(String entityType, String entityId, Class<T> type) {
            HarnessEntityRecord record = getEntity(entityType, entityId);
            if (record == null || record.getPayloadJson() == null) {
                return null;
            }
            try {
                return HarnessJson.fromJson(record.getPayloadJson(), type);
            } catch (RuntimeException error) {
                throw new HarnessStoreException("cannot decode JDBC Harness entity "
                        + entityType + ":" + entityId, error);
            }
        }

        @Override
        public boolean entityExists(String entityType, String entityId) {
            try {
                if (HarnessEntityIndex.TYPE_RELATION.equals(entityType)) {
                    return JdbcHarnessTableOps.getRelation(connection, tenantId, harnessId, entityId) != null;
                }
                if (HarnessEntityIndex.TYPE_LEASE.equals(entityType)) {
                    return JdbcHarnessTableOps.getLease(connection, tenantId, harnessId, entityId) != null;
                }
                if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(entityType)) {
                    return JdbcHarnessTableOps.getNode(connection, tenantId, harnessId, entityId) != null;
                }
                return JdbcHarnessTableOps.entityExists(connection, tenantId, harnessId, entityType, entityId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot check entity existence " + entityType + ":" + entityId, error);
            }
        }

        @Override
        public List<HarnessEntityRecord> listEntitiesByType(String entityType,
                                                            String scopeKey,
                                                            String statusFilter) {
            try {
                if (HarnessEntityIndex.isDedicatedTableType(entityType)) {
                    return loadDedicatedTableAsEntities(connection, tenantId, entityType, scopeKey, statusFilter);
                }
                return JdbcHarnessTableOps.listEntitiesByType(
                        connection, tenantId, harnessId, entityType, scopeKey, statusFilter);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot list entities of type " + entityType, error);
            }
        }

        @Override
        public List<HarnessEntityRecord> listEntitiesByTask(String entityType, String taskId) {
            try {
                return JdbcHarnessTableOps.listEntitiesByTask(connection, tenantId, harnessId, entityType, taskId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot list entities by task " + taskId, error);
            }
        }

        @Override
        public List<HarnessEntityRecord> listEntitiesByExecution(String entityType, String executionId) {
            try {
                return JdbcHarnessTableOps.listEntitiesByExecution(
                        connection, tenantId, harnessId, entityType, executionId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot list entities by execution " + executionId, error);
            }
        }

        @Override
        public List<HarnessEntityRecord> listEntitiesByRef(String entityType, String refId) {
            try {
                return JdbcHarnessTableOps.listEntitiesByRef(connection, tenantId, harnessId, entityType, refId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot list entities by ref " + refId, error);
            }
        }

        @Override
        public String getIdempotencyTarget(String key) {
            if (key == null || key.trim().isEmpty()) {
                return null;
            }
            HarnessEntityRecord record = getEntity(HarnessEntityIndex.TYPE_IDEMPOTENCY, key);
            return record == null ? null : record.getRefId();
        }

        @Override
        public RelationRecord getRelation(String relationId) {
            try {
                return JdbcHarnessTableOps.getRelation(connection, tenantId, harnessId, relationId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot read relation " + relationId, error);
            }
        }

        @Override
        public RelationRecord findRelation(RelationType type,
                                           EntityKind fromKind,
                                           String fromId,
                                           EntityKind toKind,
                                           String toId) {
            try {
                return JdbcHarnessTableOps.findRelation(
                        connection, tenantId, harnessId, type, fromKind, fromId, toKind, toId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot find relation", error);
            }
        }

        @Override
        public List<RelationRecord> listRelations(String scopeKey) {
            try {
                return JdbcHarnessTableOps.listRelations(connection, tenantId, harnessId, scopeKey);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot list relations", error);
            }
        }

        @Override
        public List<RelationRecord> listRelationsFrom(EntityKind fromKind, String fromId, RelationType type) {
            try {
                return JdbcHarnessTableOps.listRelationsFrom(
                        connection, tenantId, harnessId, fromKind, fromId, type);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot list outgoing relations", error);
            }
        }

        @Override
        public List<RelationRecord> listRelationsTo(EntityKind toKind, String toId, RelationType type) {
            try {
                return JdbcHarnessTableOps.listRelationsTo(
                        connection, tenantId, harnessId, toKind, toId, type);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot list incoming relations", error);
            }
        }

        @Override
        public LeaseRecord getLease(String leaseId) {
            try {
                return JdbcHarnessTableOps.getLease(connection, tenantId, harnessId, leaseId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot read lease " + leaseId, error);
            }
        }

        @Override
        public List<LeaseRecord> listLeasesByExecution(String executionId) {
            try {
                return JdbcHarnessTableOps.listLeasesByExecution(connection, tenantId, harnessId, executionId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot list leases for execution " + executionId, error);
            }
        }

        @Override
        public HarnessBlobRecord getBlob(String blobId) {
            try {
                return JdbcHarnessTableOps.getBlob(connection, tenantId, harnessId, blobId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot read blob " + blobId, error);
            }
        }

        @Override
        public HarnessBlobRecord findBlobBySha256(String sha256) {
            try {
                return JdbcHarnessTableOps.findBlobBySha256(connection, tenantId, harnessId, sha256);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot find blob by sha256", error);
            }
        }

        @Override
        public FleetNodeRecord getNode(String nodeId) {
            try {
                return JdbcHarnessTableOps.getNode(connection, tenantId, harnessId, nodeId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot read node " + nodeId, error);
            }
        }

        @Override
        public List<FleetNodeRecord> listNodes(String statusFilter) {
            try {
                return JdbcHarnessTableOps.listNodes(connection, tenantId, harnessId, statusFilter);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot list nodes", error);
            }
        }
    }

    private final class JdbcWriteContext extends JdbcReadContext implements WriteContext {

        boolean wroteAnything;

        JdbcWriteContext(Connection connection, String tenantId) {
            super(connection, tenantId);
        }

        @Override
        public void insertEntity(HarnessEntityRecord entity) {
            if (entity == null) {
                throw new HarnessValidationException("entity is required");
            }
            try {
                boolean inserted = JdbcHarnessTableOps.insertEntityIfAbsent(
                        connection, dialect, tenantId, harnessId, entity);
                if (!inserted) {
                    throw new HarnessConflictException("VERSION_CONFLICT",
                            "entity already exists: " + entity.getEntityType() + ":" + entity.getEntityId());
                }
                wroteAnything = true;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot insert entity "
                        + entity.getEntityType() + ":" + entity.getEntityId(), error);
            }
        }

        @Override
        public void updateEntityOptimistic(HarnessEntityRecord entity, long expectedVersion) {
            if (entity == null) {
                throw new HarnessValidationException("entity is required");
            }
            try {
                int updated = JdbcHarnessTableOps.updateEntityOptimistic(
                        connection, dialect, tenantId, harnessId, entity, expectedVersion);
                if (updated != 1) {
                    throw new HarnessConflictException("VERSION_CONFLICT",
                            "optimistic lock conflict on " + entity.getEntityType() + ":" + entity.getEntityId()
                                    + " (expected version " + expectedVersion + ")");
                }
                wroteAnything = true;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot update entity "
                        + entity.getEntityType() + ":" + entity.getEntityId(), error);
            }
        }

        @Override
        public void upsertEntity(HarnessEntityRecord entity) {
            if (entity == null) {
                throw new HarnessValidationException("entity is required");
            }
            try {
                JdbcHarnessTableOps.upsertEntity(connection, dialect, tenantId, harnessId, entity);
                wroteAnything = true;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot upsert entity "
                        + entity.getEntityType() + ":" + entity.getEntityId(), error);
            }
        }

        @Override
        public void deleteEntity(String entityType, String entityId) {
            try {
                JdbcHarnessTableOps.deleteEntity(connection, tenantId, harnessId, entityType, entityId);
                wroteAnything = true;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot delete entity " + entityType + ":" + entityId, error);
            }
        }

        @Override
        public void putIdempotency(String key, String targetId) {
            if (key == null || key.trim().isEmpty() || targetId == null) {
                return;
            }
            upsertEntity(HarnessEntityIndex.fromIdempotency(tenantId, harnessId, key, targetId));
        }

        @Override
        public void insertRelation(RelationRecord relation) {
            if (relation == null) {
                throw new HarnessValidationException("relation is required");
            }
            try {
                JdbcHarnessTableOps.upsertRelation(connection, dialect, tenantId, harnessId, relation);
                wroteAnything = true;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot insert relation " + relation.getRelationId(), error);
            }
        }

        @Override
        public void upsertLease(LeaseRecord lease,
                                String taskId,
                                String scopeKey,
                                String nodeId,
                                int priority,
                                List<String> requiredTags) {
            if (lease == null) {
                throw new HarnessValidationException("lease is required");
            }
            try {
                JdbcHarnessTableOps.upsertLease(connection, dialect, tenantId, harnessId,
                        lease, taskId, scopeKey, nodeId, priority, requiredTags);
                wroteAnything = true;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot upsert lease " + lease.getLeaseId(), error);
            }
        }

        @Override
        public void putBlob(HarnessBlobRecord blob) {
            if (blob == null) {
                throw new HarnessValidationException("blob is required");
            }
            try {
                JdbcHarnessTableOps.upsertBlob(connection, dialect, tenantId, harnessId, blob);
                wroteAnything = true;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot upsert blob " + blob.getBlobId(), error);
            }
        }

        @Override
        public void upsertNode(FleetNodeRecord node) {
            if (node == null) {
                throw new HarnessValidationException("node is required");
            }
            try {
                JdbcHarnessTableOps.upsertNode(connection, dialect, tenantId, harnessId, node);
                wroteAnything = true;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot upsert node " + node.getNodeId(), error);
            }
        }

        @Override
        public HarnessEventRecord appendEvent(String eventType,
                                              String entityType,
                                              String entityId,
                                              long entityVersion,
                                              String actor,
                                              Map<String, Object> payload,
                                              String entitySnapshotPayloadJson,
                                              String idempotencyKey) {
            try {
                long now = HarnessSupport.now();
                long seq = JdbcHarnessTableOps.allocateNextSeq(connection, dialect, tenantId, harnessId, now);
                String resolvedEntityType = HarnessSupport.trimToNull(entityType);
                if (resolvedEntityType == null) {
                    resolvedEntityType = HarnessProjectionEngine.inferEntityType(eventType);
                }
                String resolvedEntityId = HarnessSupport.trimToNull(entityId);
                if (resolvedEntityId == null) {
                    resolvedEntityId = harnessId;
                }
                String rawPayloadJson = payload == null || payload.isEmpty()
                        ? "{}" : HarnessJson.toJson(payload);
                String mergedPayloadJson = entitySnapshotPayloadJson != null
                        ? HarnessProjectionEngine.mergeJsonPayload(entitySnapshotPayloadJson, rawPayloadJson)
                        : rawPayloadJson;
                HarnessEventRecord record = HarnessEventRecord.builder()
                        .seq(seq)
                        .eventId("evt_" + seq + "_" + UUID.randomUUID().toString().replace("-", ""))
                        .harnessId(harnessId)
                        .entityType(resolvedEntityType)
                        .entityId(resolvedEntityId)
                        .eventType(HarnessSupport.requireText(eventType, "event type"))
                        .entityVersion(Math.max(1L, entityVersion))
                        .writerEpoch(readCurrentWriterEpoch().getEpoch())
                        .actor(HarnessSupport.trimToNull(actor))
                        .idempotencyKey(HarnessSupport.trimToNull(idempotencyKey))
                        .timestampEpochMs(now)
                        .payloadJson(mergedPayloadJson)
                        .build();
                JdbcHarnessTableOps.insertEvent(connection, dialect, tenantId, harnessId, record);
                wroteAnything = true;
                return record;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot append Harness event " + eventType, error);
            }
        }
    }

    /** Fluent builder for {@link JdbcHarnessStore}. */
    public static final class Builder {

        private DataSource dataSource;
        private String harnessId = "default";
        private String tenantId;
        private boolean requireTenantContext;
        private HarnessSqlDialect dialect;
        private boolean autoInitializeSchema = true;
        private boolean autoMigrateLegacyState = true;
        private int journalRetentionVersions = DEFAULT_JOURNAL_RETENTION_VERSIONS;

        private Builder() {
        }

        public Builder dataSource(DataSource dataSource) {
            this.dataSource = dataSource;
            return this;
        }

        public Builder harnessId(String harnessId) {
            this.harnessId = harnessId;
            return this;
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        public Builder requireTenantContext(boolean requireTenantContext) {
            this.requireTenantContext = requireTenantContext;
            return this;
        }

        public Builder dialect(HarnessSqlDialect dialect) {
            this.dialect = dialect;
            return this;
        }

        public Builder autoInitializeSchema(boolean autoInitializeSchema) {
            this.autoInitializeSchema = autoInitializeSchema;
            return this;
        }

        public Builder autoMigrateLegacyState(boolean autoMigrateLegacyState) {
            this.autoMigrateLegacyState = autoMigrateLegacyState;
            return this;
        }

        public Builder journalRetentionVersions(int journalRetentionVersions) {
            this.journalRetentionVersions = journalRetentionVersions;
            return this;
        }

        public JdbcHarnessStore build() {
            return new JdbcHarnessStore(this);
        }
    }
}
