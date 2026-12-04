package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;

/**
 * Automatic, one-time, idempotent, lossless migrator from the legacy monolithic
 * {@code ai4j_harness_state} (and optional {@code ai4j_harness_writer_epoch})
 * tables into the 7 incremental multi-tenant tables.
 *
 * <p>The legacy {@code ai4j_harness_state} table is treated strictly as a
 * read-only backup and is never modified or dropped.</p>
 */
public final class LegacyStateMigrator {

    private static final String SQL_READ_LEGACY_STATE =
            "SELECT version, state_json, updated_at FROM ai4j_harness_state WHERE harness_id = ?";

    private static final String SQL_READ_LEGACY_EPOCH =
            "SELECT writer_epoch, holder_node_id, acquired_at FROM ai4j_harness_writer_epoch WHERE harness_id = ?";

    private LegacyStateMigrator() {
    }

    /**
     * Migrates legacy {@code ai4j_harness_state} data for {@code (tenantId, harnessId)}
     * inside a tenant-fenced ACID transaction if not already migrated.
     * Restricted by default to {@link TenantContext#DEFAULT_TENANT_ID}.
     */
    public static MigrationReport migrateIfNeeded(DataSource dataSource,
                                                  HarnessSqlDialect dialect,
                                                  String tenantId,
                                                  final String harnessId) {
        return migrateIfNeeded(dataSource, dialect, tenantId, harnessId, TenantContext.DEFAULT_TENANT_ID);
    }

    /**
     * Migrates legacy {@code ai4j_harness_state} data for {@code (tenantId, harnessId)}
     * only when {@code tenantId} matches {@code allowedTargetTenantId}, preventing
     * any second tenant from reading the un-fenced legacy backup table.
     */
    public static MigrationReport migrateIfNeeded(DataSource dataSource,
                                                  HarnessSqlDialect dialect,
                                                  String tenantId,
                                                  final String harnessId,
                                                  String allowedTargetTenantId) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        if (dialect == null) {
            throw new IllegalArgumentException("dialect is required");
        }
        final String targetTenant = normalizeAllowedTargetTenant(allowedTargetTenantId);
        final String normalizedCaller = TenantContext.normalizeTenantId(tenantId);
        if (!targetTenant.equals(normalizedCaller)) {
            throw new HarnessConflictException(TenantContext.ERROR_TENANT_MISMATCH,
                    "legacy ai4j_harness_state migration is restricted to designated target tenant "
                            + targetTenant + " (attempted by tenant " + normalizedCaller + ")");
        }
        final String effectiveHarnessId = harnessId == null || harnessId.trim().isEmpty()
                ? "default" : harnessId.trim();
        return TenantContext.executeInTransaction(dataSource, dialect, normalizedCaller, false,
                "legacy ai4j_harness_state migration failed",
                new TenantContext.TenantConnectionAction<MigrationReport>() {
                    @Override
                    public MigrationReport run(Connection connection, String effectiveTenantId) throws SQLException {
                        return migrateInTransaction(
                                connection, dialect, effectiveTenantId, effectiveHarnessId, targetTenant);
                    }
                });
    }

    static MigrationReport migrateInTransaction(Connection connection,
                                                HarnessSqlDialect dialect,
                                                String tenantId,
                                                String harnessId,
                                                String allowedTargetTenantId) throws SQLException {
        String targetTenant = normalizeAllowedTargetTenant(allowedTargetTenantId);
        String normalizedCaller = TenantContext.normalizeTenantId(tenantId);
        if (!targetTenant.equals(normalizedCaller)) {
            throw new HarnessConflictException(TenantContext.ERROR_TENANT_MISMATCH,
                    "legacy ai4j_harness_state migration is restricted to designated target tenant "
                            + targetTenant + " (attempted by tenant " + normalizedCaller + ")");
        }
        if (!dialect.legacyStateTableExists(connection)) {
            return MigrationReport.builder()
                    .tenantId(tenantId)
                    .harnessId(harnessId)
                    .legacyTablePresent(false)
                    .migrated(false)
                    .alreadyMigrated(false)
                    .build();
        }

        JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.lockHeadRow(
                connection, dialect, tenantId, harnessId);
        if (head.legacyMigratedAt != null) {
            return MigrationReport.builder()
                    .tenantId(tenantId)
                    .harnessId(harnessId)
                    .legacyTablePresent(true)
                    .migrated(false)
                    .alreadyMigrated(true)
                    .legacyVersion(head.stateVersion)
                    .build();
        }

        long legacyVersion = 0L;
        long legacyUpdatedAt = 0L;
        String legacyJson = null;
        try (PreparedStatement st = connection.prepareStatement(SQL_READ_LEGACY_STATE)) {
            st.setString(1, harnessId);
            try (ResultSet rs = st.executeQuery()) {
                if (rs.next()) {
                    legacyVersion = rs.getLong("version");
                    legacyJson = rs.getString("state_json");
                    legacyUpdatedAt = rs.getLong("updated_at");
                }
            }
        }

        long now = HarnessSupport.now();
        long migratedEpoch = head.writerEpoch;
        String migratedHolder = head.holderNodeId;
        long migratedEpochAt = head.epochAcquiredAt;
        if (dialect.legacyWriterEpochTableExists(connection)) {
            try (PreparedStatement st = connection.prepareStatement(SQL_READ_LEGACY_EPOCH)) {
                st.setString(1, harnessId);
                try (ResultSet rs = st.executeQuery()) {
                    if (rs.next()) {
                        long legacyEpoch = rs.getLong("writer_epoch");
                        if (legacyEpoch >= migratedEpoch) {
                            migratedEpoch = legacyEpoch;
                            migratedHolder = rs.getString("holder_node_id");
                            migratedEpochAt = rs.getLong("acquired_at");
                        }
                    }
                }
            }
        }

        if (legacyJson == null) {
            JdbcHarnessTableOps.markHeadLegacyMigrated(connection, tenantId, harnessId,
                    head.stateVersion, head.headSeq, migratedEpoch, migratedHolder, migratedEpochAt,
                    now, Math.max(head.updatedAt, now));
            return MigrationReport.builder()
                    .tenantId(tenantId)
                    .harnessId(harnessId)
                    .legacyTablePresent(true)
                    .migrated(false)
                    .alreadyMigrated(false)
                    .build();
        }

        HarnessState legacy = decodeLegacyState(legacyJson, harnessId);
        legacy.setVersion(Math.max(legacy.getVersion(), legacyVersion));
        legacy.ensureCollections();

        Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> entities =
                HarnessEntityIndex.extractTableEntitiesFromState(tenantId, harnessId, legacy);
        int entityCount = 0;
        for (HarnessEntityRecord entity : entities.values()) {
            if (JdbcHarnessTableOps.insertEntityIfAbsent(connection, dialect, tenantId, harnessId, entity)) {
                entityCount++;
            }
        }

        int relationCount = 0;
        for (RelationRecord relation : legacy.getRelations().values()) {
            if (relation != null && relation.getRelationId() != null) {
                if (JdbcHarnessTableOps.insertRelationIfAbsent(connection, dialect, tenantId, harnessId, relation)) {
                    relationCount++;
                }
            }
        }

        int leaseCount = 0;
        for (LeaseRecord lease : legacy.getLeases().values()) {
            if (lease != null && lease.getLeaseId() != null) {
                ExecutionRecord exec = lease.getExecutionId() == null
                        ? null : legacy.getExecutions().get(lease.getExecutionId());
                String taskId = exec == null ? null : exec.getTaskId();
                String scopeKey = exec == null ? null : exec.getScopeKey();
                String nodeId = exec == null ? null : exec.getAssignedNodeId();
                JdbcHarnessTableOps.upsertLease(connection, dialect, tenantId, harnessId, lease,
                        taskId, scopeKey, nodeId, 0,
                        exec == null ? null : exec.getRequiredTags());
                leaseCount++;
            }
        }

        int nodeCount = 0;
        for (FleetNodeRecord node : legacy.getFleetNodes().values()) {
            if (node != null && node.getNodeId() != null) {
                JdbcHarnessTableOps.upsertNode(connection, dialect, tenantId, harnessId, node);
                nodeCount++;
            }
        }

        Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> allProjected =
                HarnessProjectionEngine.extractEntitiesFromState(harnessId, legacy);
        int eventCount = 0;
        long nextSeq = 1L;
        long maxSeq = head.headSeq;
        for (HarnessEventRecord raw : legacy.getEvents()) {
            if (raw == null) {
                continue;
            }
            long seq = raw.getSeq() > 0L ? raw.getSeq() : nextSeq;
            nextSeq = Math.max(nextSeq, seq + 1L);
            maxSeq = Math.max(maxSeq, seq);
            HarnessEventRecord enriched = HarnessProjectionEngine.enrichEventForLedger(
                    harnessId, seq, raw, allProjected);
            if (JdbcHarnessTableOps.insertEventIfAbsent(connection, dialect, tenantId, harnessId, enriched)) {
                eventCount++;
            }
        }

        long resolvedVersion = Math.max(head.stateVersion, legacyVersion);
        long resolvedUpdatedAt = Math.max(head.updatedAt, Math.max(legacyUpdatedAt, legacy.getUpdatedAtEpochMs()));
        JdbcHarnessTableOps.markHeadLegacyMigrated(connection, tenantId, harnessId,
                resolvedVersion, maxSeq, migratedEpoch, migratedHolder, migratedEpochAt,
                now, resolvedUpdatedAt);

        return MigrationReport.builder()
                .tenantId(tenantId)
                .harnessId(harnessId)
                .legacyTablePresent(true)
                .migrated(true)
                .alreadyMigrated(false)
                .legacyVersion(resolvedVersion)
                .migratedTasks(legacy.getTasks().size())
                .migratedWorks(legacy.getWorks().size())
                .migratedDecisions(legacy.getDecisions().size())
                .migratedFacts(legacy.getFacts().size())
                .migratedRelations(relationCount)
                .migratedLeases(leaseCount)
                .migratedNodes(nodeCount)
                .migratedEvents(eventCount)
                .migratedEntities(entityCount)
                .build();
    }

    private static String normalizeAllowedTargetTenant(String allowedTargetTenantId) {
        if (allowedTargetTenantId == null || allowedTargetTenantId.trim().isEmpty()) {
            return TenantContext.DEFAULT_TENANT_ID;
        }
        return TenantContext.normalizeTenantId(allowedTargetTenantId);
    }

    private static HarnessState decodeLegacyState(String json, String harnessId) {
        try {
            if (json == null || json.trim().isEmpty()) {
                throw new IllegalArgumentException("legacy state JSON is empty");
            }
            HarnessState state = HarnessJson.fromJson(json, HarnessState.class);
            if (state == null) {
                throw new IllegalArgumentException("legacy state JSON decoded to null");
            }
            if (state.getHarnessId() != null && !state.getHarnessId().trim().isEmpty()
                    && !harnessId.equals(state.getHarnessId())) {
                throw new HarnessConflictException("Legacy Harness id mismatch: expected " + harnessId
                        + ", found " + state.getHarnessId());
            }
            state.setHarnessId(harnessId);
            state.ensureCollections();
            return state;
        } catch (HarnessConflictException error) {
            throw new HarnessStoreException(error.getMessage(), error);
        } catch (RuntimeException error) {
            throw new HarnessStoreException("cannot decode legacy JDBC Harness state for " + harnessId, error);
        }
    }

    /** Structured report describing the outcome of a legacy migration attempt. */
    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MigrationReport {
        private String tenantId;
        private String harnessId;
        private boolean legacyTablePresent;
        private boolean migrated;
        private boolean alreadyMigrated;
        private long legacyVersion;
        private int migratedTasks;
        private int migratedWorks;
        private int migratedDecisions;
        private int migratedFacts;
        private int migratedRelations;
        private int migratedLeases;
        private int migratedNodes;
        private int migratedEvents;
        private int migratedEntities;
    }
}
