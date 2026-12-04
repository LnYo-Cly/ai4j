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
    private final String legacyMigrationTargetTenantId;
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
        this.legacyMigrationTargetTenantId = builder.legacyMigrationTargetTenantId == null
                || builder.legacyMigrationTargetTenantId.trim().isEmpty()
                ? TenantContext.DEFAULT_TENANT_ID
                : TenantContext.normalizeTenantId(builder.legacyMigrationTargetTenantId);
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
                .autoMigrateLegacyState(false)
                .build();
    }

    /** Creates a store pinned to a single explicit {@code tenantId}. */
    public static JdbcHarnessStore forTenant(DataSource dataSource, String tenantId, String harnessId) {
        return builder()
                .dataSource(dataSource)
                .tenantId(tenantId)
                .harnessId(harnessId)
                .autoMigrateLegacyState(false)
                .build();
    }

    private void initializeOnStartup() {
        if (autoInitializeSchema) {
            try (Connection connection = dataSource.getConnection()) {
                synchronized (SCHEMA_INIT_LOCK) {
                    if (!dialect.allCoreTablesExist(connection) || !dialect.allRlsPoliciesEnforced(connection)) {
                        executeSchemaAndRlsAtomically(connection);
                    }
                }
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot initialize JDBC Harness schema", error);
            }
        } else if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (Connection connection = dataSource.getConnection()) {
                if (!dialect.allRlsPoliciesEnforced(connection)) {
                    throw new HarnessStoreException(
                            "PostgreSQL FORCE ROW LEVEL SECURITY and tenant isolation policies "
                                    + "are not enforced on all 7 core tables in current schema");
                }
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot verify PostgreSQL FORCE RLS schema readiness", error);
            }
        }
        if (autoMigrateLegacyState && canResolveTenantNow()) {
            String tenantId = resolveTenantId();
            if (isLegacyMigrationAllowedFor(tenantId)) {
                TenantContext.executeInTransaction(dataSource, dialect, tenantId, false,
                        "cannot initialize JDBC Harness head/migration",
                        new TenantContext.TenantConnectionAction<Void>() {
                            @Override
                            public Void run(Connection connection, String effectiveTenantId) throws SQLException {
                                JdbcHarnessTableOps.ensureHeadRow(connection, dialect, effectiveTenantId, harnessId);
                                LegacyStateMigrator.migrateInTransaction(
                                        connection, dialect, effectiveTenantId, harnessId,
                                        legacyMigrationTargetTenantId);
                                return null;
                            }
                        });
            }
        }
    }

    /** Explicitly runs idempotent DDL for all 7 core tables, indexes, and PG FORCE RLS policies. */
    public void initializeSchema() {
        try (Connection connection = dataSource.getConnection()) {
            synchronized (SCHEMA_INIT_LOCK) {
                executeSchemaAndRlsAtomically(connection);
            }
        } catch (SQLException error) {
            throw new HarnessStoreException("cannot initialize JDBC Harness schema", error);
        }
    }

    private void executeSchemaAndRlsAtomically(Connection connection) throws SQLException {
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            boolean originalAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                dialect.executeCoreSchemaDdl(connection);
                dialect.executeRlsPolicyDdl(connection);
                if (!dialect.allRlsPoliciesEnforced(connection)) {
                    throw new HarnessStoreException(
                            "PostgreSQL FORCE ROW LEVEL SECURITY verification failed after schema initialization");
                }
                connection.commit();
            } catch (SQLException error) {
                rollbackQuietly(connection);
                throw error;
            } catch (RuntimeException error) {
                rollbackQuietly(connection);
                throw error;
            } finally {
                restoreAutoCommitQuietly(connection, originalAutoCommit);
            }
            return;
        }
        dialect.executeCoreSchemaDdl(connection);
        dialect.executeRlsPolicyDdl(connection);
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // Preserve primary failure.
        }
    }

    private static void restoreAutoCommitQuietly(Connection connection, boolean originalAutoCommit) {
        try {
            if (connection.getAutoCommit() != originalAutoCommit) {
                connection.setAutoCommit(originalAutoCommit);
            }
        } catch (SQLException ignored) {
            // Preserve primary outcome.
        }
    }

    /** Explicitly runs one-time idempotent migration from legacy {@code ai4j_harness_state}. */
    public LegacyStateMigrator.MigrationReport migrateLegacyState() {
        String tenantId = resolveTenantId();
        if (!isLegacyMigrationAllowedFor(tenantId)) {
            throw new HarnessConflictException(TenantContext.ERROR_TENANT_MISMATCH,
                    "legacy ai4j_harness_state migration is restricted to designated target tenant "
                            + legacyMigrationTargetTenantId + " (attempted by tenant " + tenantId + ")");
        }
        return LegacyStateMigrator.migrateIfNeeded(
                dataSource, dialect, tenantId, harnessId, legacyMigrationTargetTenantId);
    }

    public String getLegacyMigrationTargetTenantId() {
        return legacyMigrationTargetTenantId;
    }

    private boolean isLegacyMigrationAllowedFor(String tenantId) {
        return legacyMigrationTargetTenantId.equals(tenantId);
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
                        // Total lock order: lock ai4j_harness_heads FIRST before touching entity/dedicated tables
                        // so concurrent inWriteTransaction, update(), and appendEventAndProject() cannot AB-BA deadlock.
                        JdbcHarnessTableOps.HeadRow lockedHead = JdbcHarnessTableOps.lockHeadRow(
                                connection, dialect, tenantId, harnessId);
                        JdbcWriteContext ctx = new JdbcWriteContext(connection, tenantId, lockedHead);
                        T result = action.execute(ctx);
                        if (ctx.wroteAnything) {
                            JdbcHarnessTableOps.updateHeadCounters(
                                    connection, tenantId, harnessId,
                                    lockedHead.stateVersion + 1L, ctx.headSeq, HarnessSupport.now());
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
    public LeaseHeartbeatResult heartbeatLease(final String executionId,
                                               final String leaseId,
                                               final long fencingToken,
                                               final String workerId,
                                               final long leaseDurationMillis) {
        final String leaseKey = HarnessSupport.requireText(leaseId, "lease id");
        final String worker = HarnessSupport.requireText(workerId, "worker id");
        final String execKey = HarnessSupport.trimToNull(executionId);
        final long duration = leaseDurationMillis <= 0L ? 60_000L : leaseDurationMillis;
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "JDBC Harness heartbeat lease failed",
                new TenantContext.TenantConnectionAction<LeaseHeartbeatResult>() {
                    @Override
                    public LeaseHeartbeatResult run(Connection connection, String tenantId) throws SQLException {
                        long now = HarnessSupport.now();
                        long newExpiresAt = now + duration;
                        int updated = JdbcHarnessTableOps.heartbeatLease(
                                connection, tenantId, harnessId, execKey, leaseKey, worker,
                                fencingToken, newExpiresAt, now);
                        if (updated != 1) {
                            throw new HarnessConflictException(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                                    "execution lease is expired or fenced (EPOCH_FENCED): "
                                            + (execKey == null ? leaseKey : execKey));
                        }
                        return LeaseHeartbeatResult.builder()
                                .leaseId(leaseKey)
                                .executionId(execKey)
                                .workerId(worker)
                                .fencingToken(fencingToken)
                                .expiresAtEpochMs(newExpiresAt)
                                .updatedAtEpochMs(now)
                                .build();
                    }
                });
    }

    @Override
    public ClaimedLeaseSlot claimNextReadyLease(final LeaseClaimRequest request) {
        if (request == null) {
            throw new HarnessValidationException("lease claim request is required");
        }
        final String worker = HarnessSupport.requireText(request.getWorkerId(), "worker id");
        final String nodeId = HarnessSupport.trimToNull(request.getNodeId());
        final String scopeKey = HarnessSupport.normalizeScope(request.getScopeKey());
        final List<String> workerTags = HarnessSupport.copyList(request.getWorkerTags());
        final long duration = request.getLeaseDurationMillis() <= 0L ? 60_000L : request.getLeaseDurationMillis();
        final String tenantId = resolveTenantId();
        int maxAttempts = dialect == HarnessSqlDialect.POSTGRESQL ? 2 : 12;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            try {
                return TenantContext.executeInTransaction(dataSource, dialect, tenantId, false,
                        "JDBC Harness claimNextReadyLease failed",
                        new TenantContext.TenantConnectionAction<ClaimedLeaseSlot>() {
                            @Override
                            public ClaimedLeaseSlot run(Connection connection, String effectiveTenantId) throws SQLException {
                                return JdbcHarnessTableOps.claimNextReadyLease(
                                        connection, dialect, effectiveTenantId, harnessId,
                                        worker, nodeId, scopeKey, workerTags, duration, HarnessSupport.now());
                            }
                        });
            } catch (HarnessStoreException error) {
                if (attempt + 1 < maxAttempts && error.getCause() instanceof SQLException
                        && HarnessSqlDialect.isRetryableLockError((SQLException) error.getCause())) {
                    continue;
                }
                throw error;
            }
        }
        return null;
    }

    @Override
    public List<ClaimedLeaseSlot> releaseExpiredActiveLeases(final long nowEpochMs, final int limit) {
        final long effectiveNow = nowEpochMs <= 0L ? HarnessSupport.now() : nowEpochMs;
        final int effectiveLimit = limit <= 0 ? 50 : limit;
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "JDBC Harness releaseExpiredActiveLeases failed",
                new TenantContext.TenantConnectionAction<List<ClaimedLeaseSlot>>() {
                    @Override
                    public List<ClaimedLeaseSlot> run(Connection connection, String tenantId) throws SQLException {
                        return JdbcHarnessTableOps.releaseExpiredActiveLeases(
                                connection, dialect, tenantId, harnessId, effectiveNow, effectiveLimit);
                    }
                });
    }

    @Override
    public void releaseLeaseRow(final String leaseId, final long releasedAtEpochMs) {
        final String id = HarnessSupport.requireText(leaseId, "lease id");
        final long effectiveReleasedAt = releasedAtEpochMs <= 0L ? HarnessSupport.now() : releasedAtEpochMs;
        TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "JDBC Harness releaseLeaseRow failed",
                new TenantContext.TenantConnectionAction<Void>() {
                    @Override
                    public Void run(Connection connection, String tenantId) throws SQLException {
                        JdbcHarnessTableOps.releaseLeaseById(connection, tenantId, harnessId, id, effectiveReleasedAt);
                        return null;
                    }
                });
    }

    @Override
    public void requeueClaimedLease(final ClaimedLeaseSlot slot, final long releasedAtEpochMs) {
        if (slot == null) {
            return;
        }
        final String id = HarnessSupport.requireText(slot.getLeaseId(), "lease id");
        final String executionId = HarnessSupport.requireText(slot.getExecutionId(), "execution id");
        final long effectiveReleasedAt = releasedAtEpochMs <= 0L ? HarnessSupport.now() : releasedAtEpochMs;
        TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "JDBC Harness requeueClaimedLease failed",
                new TenantContext.TenantConnectionAction<Void>() {
                    @Override
                    public Void run(Connection connection, String tenantId) throws SQLException {
                        JdbcHarnessTableOps.releaseLeaseById(connection, tenantId, harnessId, id, effectiveReleasedAt);
                        JdbcHarnessTableOps.enqueueReadyLease(connection, dialect, tenantId, harnessId,
                                executionId, slot.getTaskId(), slot.getScopeKey(), slot.getTargetNodeId(),
                                slot.getPriority(), slot.getRequiredTags());
                        return null;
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
    public List<HarnessBlobRecord> listBlobsByEntity(final String entityType, final String entityId) {
        final String type = HarnessSupport.requireText(entityType, "entity type");
        final String id = HarnessSupport.requireText(entityId, "entity id");
        return inReadTransaction(new ReadTransactionAction<List<HarnessBlobRecord>>() {
            @Override
            public List<HarnessBlobRecord> execute(ReadContext ctx) {
                return ctx.listBlobsByEntity(type, id);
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
                        // Total lock order: lock ai4j_harness_heads FIRST to match update() and inWriteTransaction()
                        // and validate writer_epoch before touching any entity/dedicated table.
                        JdbcHarnessTableOps.HeadRow lockedHead = JdbcHarnessTableOps.lockHeadRow(
                                connection, dialect, tenantId, harnessId);
                        long currentEpoch = lockedHead.writerEpoch;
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

                        boolean dedicated = HarnessEntityIndex.isDedicatedTableType(entityType);
                        HarnessEntityRecord currentEntity = dedicated
                                ? getDedicatedTableEntity(connection, tenantId, entityType, entityId)
                                : JdbcHarnessTableOps.getEntity(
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

                        // Single authoritative table per entity type: dedicated-table entities write ONLY
                        // to their dedicated table (never shadow rows in ai4j_harness_entities).
                        if (dedicated) {
                            writeDedicatedTableEntity(connection, tenantId, nextEntity, true);
                        } else if (currentEntity == null) {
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
                        JdbcHarnessTableOps.deleteAllRelations(connection, tenantId, harnessId);
                        JdbcHarnessTableOps.deleteAllLeases(connection, tenantId, harnessId);
                        JdbcHarnessTableOps.deleteAllNodes(connection, tenantId, harnessId);
                        List<HarnessEventRecord> events = JdbcHarnessTableOps.listAllEvents(
                                connection, tenantId, harnessId);
                        Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> rebuilt =
                                HarnessProjectionEngine.foldEvents(harnessId, events);
                        for (HarnessEntityRecord entity : rebuilt.values()) {
                            entity.setTenantId(tenantId);
                            if (HarnessEntityIndex.isDedicatedTableType(entity.getEntityType())) {
                                writeDedicatedTableEntity(connection, tenantId, entity, false);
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
            if (entity != null && HarnessEntityIndex.isDedicatedTableType(entity.getEntityType())) {
                continue;
            }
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
                        : Math.max(nextEntity.getEntityVersion(), storedVer.longValue() + 1L);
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
        Map<String, Long> existingRelVersions = nextRels.isEmpty()
                ? Collections.<String, Long>emptyMap()
                : JdbcHarnessTableOps.selectRelationVersions(connection, tenantId, harnessId);
        for (Map.Entry<String, RelationRecord> entry : nextRels.entrySet()) {
            RelationRecord prev = prevRels.get(entry.getKey());
            RelationRecord curr = entry.getValue();
            if (curr != null && (prev == null || !HarnessJson.toJson(prev).equals(HarnessJson.toJson(curr)))) {
                Long storedVer = existingRelVersions.get(entry.getKey());
                long resolvedVersion = storedVer == null ? 1L : storedVer.longValue() + 1L;
                JdbcHarnessTableOps.upsertRelation(connection, dialect, tenantId, harnessId, curr, resolvedVersion);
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
        Map<String, Long> existingLeaseVersions = nextLeases.isEmpty()
                ? Collections.<String, Long>emptyMap()
                : JdbcHarnessTableOps.selectLeaseVersions(connection, tenantId, harnessId);
        for (Map.Entry<String, LeaseRecord> entry : nextLeases.entrySet()) {
            LeaseRecord prev = prevLeases.get(entry.getKey());
            LeaseRecord curr = entry.getValue();
            if (curr != null && (prev == null || !HarnessJson.toJson(prev).equals(HarnessJson.toJson(curr)))) {
                ExecutionRecord exec = curr.getExecutionId() == null
                        ? null : next.getExecutions().get(curr.getExecutionId());
                Long storedVer = existingLeaseVersions.get(entry.getKey());
                long resolvedVersion = storedVer == null ? 1L : storedVer.longValue() + 1L;
                JdbcHarnessTableOps.upsertLease(connection, dialect, tenantId, harnessId, curr,
                        exec == null ? null : exec.getTaskId(),
                        exec == null ? null : exec.getScopeKey(),
                        exec == null ? null : exec.getAssignedNodeId(),
                        0,
                        exec == null ? null : exec.getRequiredTags(),
                        resolvedVersion);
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
        Map<String, Long> existingNodeVersions = nextNodes.isEmpty()
                ? Collections.<String, Long>emptyMap()
                : JdbcHarnessTableOps.selectNodeVersions(connection, tenantId, harnessId);
        for (Map.Entry<String, FleetNodeRecord> entry : nextNodes.entrySet()) {
            FleetNodeRecord prev = prevNodes.get(entry.getKey());
            FleetNodeRecord curr = entry.getValue();
            if (curr != null && (prev == null || !HarnessJson.toJson(prev).equals(HarnessJson.toJson(curr)))) {
                Long storedVer = existingNodeVersions.get(entry.getKey());
                if (storedVer != null && curr.getVersion() <= storedVer.longValue()) {
                    curr.setVersion(storedVer.longValue() + 1L);
                }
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

    private HarnessEntityRecord getDedicatedTableEntity(Connection connection,
                                                        String tenantId,
                                                        String entityType,
                                                        String entityId) throws SQLException {
        if (HarnessEntityIndex.TYPE_RELATION.equals(entityType)) {
            return JdbcHarnessTableOps.getRelationEntity(connection, tenantId, harnessId, entityId);
        }
        if (HarnessEntityIndex.TYPE_LEASE.equals(entityType)) {
            return JdbcHarnessTableOps.getLeaseEntity(connection, tenantId, harnessId, entityId);
        }
        if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(entityType)) {
            return JdbcHarnessTableOps.getNodeEntity(connection, tenantId, harnessId, entityId);
        }
        return null;
    }

    private void writeDedicatedTableEntity(Connection connection,
                                           String tenantId,
                                           HarnessEntityRecord entity,
                                           boolean strict) throws SQLException {
        if (entity == null || entity.getPayloadJson() == null) {
            if (strict) {
                throw new HarnessValidationException("dedicated entity payload is required");
            }
            return;
        }
        String type = entity.getEntityType();
        long version = Math.max(1L, entity.getEntityVersion());
        if (HarnessEntityIndex.TYPE_RELATION.equals(type)) {
            try {
                RelationRecord rel = HarnessJson.fromJson(entity.getPayloadJson(), RelationRecord.class);
                if (rel == null || rel.getType() == null || rel.getFromKind() == null || rel.getToKind() == null
                        || rel.getFromId() == null || rel.getToId() == null) {
                    if (strict) {
                        throw new HarnessValidationException(
                                "RELATION event payload must include type, fromKind, fromId, toKind, and toId");
                    }
                    return;
                }
                if (rel.getRelationId() == null) {
                    rel.setRelationId(entity.getEntityId());
                }
                if (rel.getCreatedAtEpochMs() <= 0L) {
                    rel.setCreatedAtEpochMs(entity.getUpdatedAtEpochMs() > 0L
                            ? entity.getUpdatedAtEpochMs() : HarnessSupport.now());
                }
                JdbcHarnessTableOps.upsertRelation(connection, dialect, tenantId, harnessId, rel, version);
            } catch (HarnessValidationException error) {
                throw error;
            } catch (RuntimeException error) {
                if (strict) {
                    HarnessValidationException wrapped = new HarnessValidationException(
                            "invalid RELATION event payload: " + error.getMessage());
                    wrapped.initCause(error);
                    throw wrapped;
                }
            }
        } else if (HarnessEntityIndex.TYPE_LEASE.equals(type)) {
            try {
                LeaseRecord lease = HarnessJson.fromJson(entity.getPayloadJson(), LeaseRecord.class);
                if (lease == null || lease.getExecutionId() == null) {
                    if (strict) {
                        throw new HarnessValidationException("LEASE event payload must include executionId");
                    }
                    return;
                }
                if (lease.getLeaseId() == null) {
                    lease.setLeaseId(entity.getEntityId());
                }
                JdbcHarnessTableOps.upsertLease(connection, dialect, tenantId, harnessId, lease,
                        null, null, null, 0, null, version);
            } catch (HarnessValidationException error) {
                throw error;
            } catch (RuntimeException error) {
                if (strict) {
                    HarnessValidationException wrapped = new HarnessValidationException(
                            "invalid LEASE event payload: " + error.getMessage());
                    wrapped.initCause(error);
                    throw wrapped;
                }
            }
        } else if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(type)) {
            try {
                FleetNodeRecord node = HarnessJson.fromJson(entity.getPayloadJson(), FleetNodeRecord.class);
                if (node == null) {
                    if (strict) {
                        throw new HarnessValidationException("FLEET_NODE event payload is invalid");
                    }
                    return;
                }
                if (node.getNodeId() == null) {
                    node.setNodeId(entity.getEntityId());
                }
                node.setVersion(Math.max(version, node.getVersion()));
                JdbcHarnessTableOps.upsertNode(connection, dialect, tenantId, harnessId, node);
            } catch (HarnessValidationException error) {
                throw error;
            } catch (RuntimeException error) {
                if (strict) {
                    HarnessValidationException wrapped = new HarnessValidationException(
                            "invalid FLEET_NODE event payload: " + error.getMessage());
                    wrapped.initCause(error);
                    throw wrapped;
                }
            }
        }
    }

    private List<HarnessEntityRecord> loadDedicatedTableAsEntities(Connection connection,
                                                                   String tenantId,
                                                                   String entityType,
                                                                   String scopeKey,
                                                                   String statusFilter) throws SQLException {
        if (HarnessEntityIndex.TYPE_RELATION.equals(entityType)) {
            return JdbcHarnessTableOps.listRelationEntities(
                    connection, tenantId, harnessId, scopeKey, statusFilter);
        }
        if (HarnessEntityIndex.TYPE_LEASE.equals(entityType)) {
            return JdbcHarnessTableOps.listLeaseEntities(connection, tenantId, harnessId, statusFilter);
        }
        if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(entityType)) {
            return JdbcHarnessTableOps.listNodeEntities(connection, tenantId, harnessId, statusFilter);
        }
        return Collections.emptyList();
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
                if (HarnessEntityIndex.isDedicatedTableType(entityType)) {
                    return getDedicatedTableEntity(connection, tenantId, entityType, entityId);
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
        public List<HarnessBlobRecord> listBlobsByEntity(String entityType, String entityId) {
            try {
                return JdbcHarnessTableOps.listBlobsByEntity(connection, tenantId, harnessId, entityType, entityId);
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot list blobs for entity " + entityType + ":" + entityId, error);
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

        final long lockedStateVersion;
        final WriterEpochFence lockedWriterEpoch;
        long headSeq;
        boolean wroteAnything;

        JdbcWriteContext(Connection connection, String tenantId, JdbcHarnessTableOps.HeadRow lockedHead) {
            super(connection, tenantId);
            this.lockedStateVersion = lockedHead.stateVersion;
            this.headSeq = lockedHead.headSeq;
            this.lockedWriterEpoch = new WriterEpochFence(
                    lockedHead.writerEpoch, lockedHead.holderNodeId, lockedHead.epochAcquiredAt);
        }

        @Override
        public long currentStateVersion() {
            return lockedStateVersion;
        }

        @Override
        public long currentHeadSeq() {
            return headSeq;
        }

        @Override
        public WriterEpochFence currentWriterEpoch() {
            return lockedWriterEpoch;
        }

        @Override
        public void insertEntity(HarnessEntityRecord entity) {
            if (entity == null) {
                throw new HarnessValidationException("entity is required");
            }
            rejectDedicatedTableEntityWrite(entity.getEntityType());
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
            rejectDedicatedTableEntityWrite(entity.getEntityType());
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
            rejectDedicatedTableEntityWrite(entity.getEntityType());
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
                if (HarnessEntityIndex.TYPE_RELATION.equals(entityType)) {
                    JdbcHarnessTableOps.deleteRelation(connection, tenantId, harnessId, entityId);
                } else if (HarnessEntityIndex.TYPE_LEASE.equals(entityType)) {
                    JdbcHarnessTableOps.deleteLease(connection, tenantId, harnessId, entityId);
                } else if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(entityType)) {
                    JdbcHarnessTableOps.deleteNode(connection, tenantId, harnessId, entityId);
                } else {
                    JdbcHarnessTableOps.deleteEntity(connection, tenantId, harnessId, entityType, entityId);
                }
                wroteAnything = true;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot delete entity " + entityType + ":" + entityId, error);
            }
        }

        private void rejectDedicatedTableEntityWrite(String entityType) {
            if (HarnessEntityIndex.isDedicatedTableType(entityType)) {
                throw new HarnessValidationException(
                        "dedicated-table entity type " + entityType
                                + " must be written through its typed relation/lease/node API");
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
        public void enqueueReadyLease(String executionId,
                                      String taskId,
                                      String scopeKey,
                                      String targetNodeId,
                                      int priority,
                                      List<String> requiredTags) {
            String execKey = HarnessSupport.requireText(executionId, "execution id");
            try {
                JdbcHarnessTableOps.enqueueReadyLease(connection, dialect, tenantId, harnessId,
                        execKey, taskId, scopeKey, targetNodeId, priority, requiredTags);
                wroteAnything = true;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot enqueue ready lease for execution " + execKey, error);
            }
        }

        @Override
        public void releaseReadyLeasesForExecution(String executionId, long releasedAtEpochMs) {
            String execKey = HarnessSupport.requireText(executionId, "execution id");
            try {
                if (JdbcHarnessTableOps.releaseReadyLeasesForExecution(
                        connection, tenantId, harnessId, execKey, releasedAtEpochMs) > 0) {
                    wroteAnything = true;
                }
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot release ready leases for execution " + execKey, error);
            }
        }

        @Override
        public void releaseReadyLeasesForTask(String taskId, long releasedAtEpochMs) {
            String taskKey = HarnessSupport.requireText(taskId, "task id");
            try {
                if (JdbcHarnessTableOps.releaseReadyLeasesForTask(
                        connection, tenantId, harnessId, taskKey, releasedAtEpochMs) > 0) {
                    wroteAnything = true;
                }
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot release ready leases for task " + taskKey, error);
            }
        }

        @Override
        public long nextFencingTokenForExecution(String executionId) {
            String execKey = HarnessSupport.requireText(executionId, "execution id");
            try {
                return JdbcHarnessTableOps.selectMaxFencingTokenForExecution(
                        connection, tenantId, harnessId, execKey) + 1L;
            } catch (SQLException error) {
                throw new HarnessStoreException("cannot compute next fencing token for execution " + execKey, error);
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
                long seq = ++headSeq;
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
                        .writerEpoch(lockedWriterEpoch.getEpoch())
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
        private String legacyMigrationTargetTenantId = TenantContext.DEFAULT_TENANT_ID;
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

        /**
         * Designates the single tenant permitted to migrate the read-only legacy
         * {@code ai4j_harness_state} backup table (defaults to {@link TenantContext#DEFAULT_TENANT_ID}).
         */
        public Builder legacyMigrationTargetTenantId(String legacyMigrationTargetTenantId) {
            this.legacyMigrationTargetTenantId = legacyMigrationTargetTenantId;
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
