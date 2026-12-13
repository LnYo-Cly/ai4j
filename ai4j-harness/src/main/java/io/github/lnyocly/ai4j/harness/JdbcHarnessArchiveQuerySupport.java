package io.github.lnyocly.ai4j.harness;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Archive-aware cursor pagination support for {@link JdbcHarnessStore}.
 *
 * <p>When {@code ai4j_harness_archive_index} exists in the active schema and
 * {@code includeArchived == false} (the default for hot queries), rows marked
 * {@code ARCHIVED} or {@code PURGED} are transparently excluded via an indexed
 * primary-key {@code NOT EXISTS} probe. Callers may pass {@code includeArchived=true}
 * to inspect soft-archived rows explicitly.</p>
 */
public final class JdbcHarnessArchiveQuerySupport {

    private static final String PG_ARCHIVE_TABLE_EXISTS =
            "SELECT COUNT(*) FROM information_schema.tables "
                    + "WHERE table_schema = current_schema() AND table_name = 'ai4j_harness_archive_index'";

    private static final String H2_ARCHIVE_TABLE_EXISTS =
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                    + "WHERE TABLE_SCHEMA = SCHEMA() AND UPPER(TABLE_NAME) = 'AI4J_HARNESS_ARCHIVE_INDEX'";

    private static final String ENTITY_COLS =
            "e.tenant_id, e.harness_id, e.entity_type, e.entity_id, e.entity_version, e.scope_key, "
                    + "e.task_id, e.execution_id, e.ref_id, e.status, e.updated_at, e.payload_json";

    private static final String NOT_ARCHIVED_PREDICATE =
            " AND NOT EXISTS (SELECT 1 FROM ai4j_harness_archive_index a "
                    + "WHERE a.tenant_id = e.tenant_id AND a.harness_id = e.harness_id "
                    + "AND a.entity_type = e.entity_type AND a.entity_id = e.entity_id "
                    + "AND a.archive_state IN ('ARCHIVED', 'PURGED'))";

    private static final String SQL_PAGE_BASE =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities e "
                    + "WHERE e.tenant_id = ? AND e.harness_id = ? AND e.entity_type <> 'IDEMPOTENCY'"
                    + NOT_ARCHIVED_PREDICATE;

    private static final String SQL_PAGE_ORDER = " ORDER BY e.entity_type ASC, e.entity_id ASC LIMIT ?";
    private static final String SQL_PAGE_CURSOR = " AND (e.entity_type > ? OR (e.entity_type = ? AND e.entity_id > ?))";

    private static final String SQL_PAGE_ALL = SQL_PAGE_BASE + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_ALL_C = SQL_PAGE_BASE + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_S = SQL_PAGE_BASE + " AND e.status = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_S_C = SQL_PAGE_BASE + " AND e.status = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_K = SQL_PAGE_BASE + " AND e.scope_key = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_K_C = SQL_PAGE_BASE + " AND e.scope_key = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_KS = SQL_PAGE_BASE + " AND e.scope_key = ? AND e.status = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_KS_C =
            SQL_PAGE_BASE + " AND e.scope_key = ? AND e.status = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_T = SQL_PAGE_BASE + " AND e.entity_type = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_T_C = SQL_PAGE_BASE + " AND e.entity_type = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TS = SQL_PAGE_BASE + " AND e.entity_type = ? AND e.status = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TS_C =
            SQL_PAGE_BASE + " AND e.entity_type = ? AND e.status = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TK = SQL_PAGE_BASE + " AND e.entity_type = ? AND e.scope_key = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TK_C =
            SQL_PAGE_BASE + " AND e.entity_type = ? AND e.scope_key = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TKS =
            SQL_PAGE_BASE + " AND e.entity_type = ? AND e.scope_key = ? AND e.status = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TKS_C =
            SQL_PAGE_BASE + " AND e.entity_type = ? AND e.scope_key = ? AND e.status = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;

    private static final String SQL_COUNT_BASE =
            "SELECT COUNT(*) FROM ai4j_harness_entities e "
                    + "WHERE e.tenant_id = ? AND e.harness_id = ? AND e.entity_type <> 'IDEMPOTENCY'"
                    + NOT_ARCHIVED_PREDICATE;

    private static final String SQL_COUNT_ALL = SQL_COUNT_BASE;
    private static final String SQL_COUNT_S = SQL_COUNT_BASE + " AND e.status = ?";
    private static final String SQL_COUNT_K = SQL_COUNT_BASE + " AND e.scope_key = ?";
    private static final String SQL_COUNT_KS = SQL_COUNT_BASE + " AND e.scope_key = ? AND e.status = ?";
    private static final String SQL_COUNT_T = SQL_COUNT_BASE + " AND e.entity_type = ?";
    private static final String SQL_COUNT_TS = SQL_COUNT_BASE + " AND e.entity_type = ? AND e.status = ?";
    private static final String SQL_COUNT_TK = SQL_COUNT_BASE + " AND e.entity_type = ? AND e.scope_key = ?";
    private static final String SQL_COUNT_TKS =
            SQL_COUNT_BASE + " AND e.entity_type = ? AND e.scope_key = ? AND e.status = ?";

    private JdbcHarnessArchiveQuerySupport() {
    }

    /**
     * Queries a cursor page of entities from {@link JdbcHarnessStore}, excluding soft-archived
     * rows by default unless {@code includeArchived == true}.
     */
    public static CursorPage<HarnessEntityRecord> listEntitiesPage(final JdbcHarnessStore store,
                                                                   String entityType,
                                                                   String scopeKey,
                                                                   String statusFilter,
                                                                   final String cursor,
                                                                   int limit,
                                                                   final boolean includeArchived) {
        if (store == null) {
            throw new IllegalArgumentException("JdbcHarnessStore is required");
        }
        final String normalizedType = HarnessSupport.trimToNull(entityType);
        final String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        final String normalizedStatus = HarnessSupport.trimToNull(statusFilter);
        final HarnessProjectionEngine.EntityCursor parsedCursor = HarnessProjectionEngine.decodeCursor(cursor);
        final int effectiveLimit = HarnessProjectionEngine.effectivePageLimit(limit);
        final int fetchLimit = effectiveLimit + 1;

        return TenantContext.executeInTransaction(
                store.getDataSource(), store.getDialect(), store.resolveTenantId(), true,
                "cannot query JDBC Harness entities page",
                new TenantContext.TenantConnectionAction<CursorPage<HarnessEntityRecord>>() {
                    @Override
                    public CursorPage<HarnessEntityRecord> run(Connection connection, String tenantId) throws SQLException {
                        if (HarnessEntityIndex.isDedicatedTableType(normalizedType)) {
                            List<HarnessEntityRecord> all = store.loadDedicatedTableAsEntities(
                                    connection, tenantId, normalizedType, normalizedScope, normalizedStatus);
                            return HarnessProjectionEngine.paginateEntities(
                                    all, normalizedType, normalizedStatus, cursor, effectiveLimit);
                        }
                        boolean excludeArchived = !includeArchived
                                && archiveIndexTableExists(connection, store.getDialect());
                        long totalCount = excludeArchived
                                ? countHotEntities(connection, tenantId, store.getHarnessId(),
                                        normalizedType, normalizedScope, normalizedStatus)
                                : JdbcHarnessTableOps.countEntities(connection, tenantId, store.getHarnessId(),
                                        normalizedType, normalizedScope, normalizedStatus);
                        List<HarnessEntityRecord> rows = excludeArchived
                                ? queryHotEntityPage(connection, tenantId, store.getHarnessId(),
                                        normalizedType, normalizedScope, normalizedStatus, parsedCursor, fetchLimit)
                                : JdbcHarnessTableOps.queryEntityPage(connection, tenantId, store.getHarnessId(),
                                        normalizedType, normalizedScope, normalizedStatus, parsedCursor, fetchLimit);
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

    /** Convenience cursor query for {@link WorkRecord} with explicit {@code includeArchived} toggle. */
    public static CursorPage<WorkRecord> listWorksPage(JdbcHarnessStore store,
                                                       String scopeKey,
                                                       WorkStatus status,
                                                       String cursor,
                                                       int limit,
                                                       boolean includeArchived) {
        CursorPage<HarnessEntityRecord> page = listEntitiesPage(
                store, HarnessEntityIndex.TYPE_WORK, scopeKey,
                status == null ? null : status.name(), cursor, limit, includeArchived);
        return decodePage(page, WorkRecord.class);
    }

    /** Convenience cursor query for {@link TaskRecord} with explicit {@code includeArchived} toggle. */
    public static CursorPage<TaskRecord> listTasksPage(JdbcHarnessStore store,
                                                       String scopeKey,
                                                       TaskStatus status,
                                                       String cursor,
                                                       int limit,
                                                       boolean includeArchived) {
        CursorPage<HarnessEntityRecord> page = listEntitiesPage(
                store, HarnessEntityIndex.TYPE_TASK, scopeKey,
                status == null ? null : status.name(), cursor, limit, includeArchived);
        return decodePage(page, TaskRecord.class);
    }

    /** Convenience cursor query for {@link ExecutionRecord} with explicit {@code includeArchived} toggle. */
    public static CursorPage<ExecutionRecord> listExecutionsPage(JdbcHarnessStore store,
                                                                 String scopeKey,
                                                                 ExecutionStatus status,
                                                                 String cursor,
                                                                 int limit,
                                                                 boolean includeArchived) {
        CursorPage<HarnessEntityRecord> page = listEntitiesPage(
                store, HarnessEntityIndex.TYPE_EXECUTION, scopeKey,
                status == null ? null : status.name(), cursor, limit, includeArchived);
        return decodePage(page, ExecutionRecord.class);
    }

    static boolean archiveIndexTableExists(Connection connection, HarnessSqlDialect dialect) throws SQLException {
        String sql = dialect == HarnessSqlDialect.POSTGRESQL
                ? PG_ARCHIVE_TABLE_EXISTS
                : (dialect == HarnessSqlDialect.SQLITE
                        ? SqliteHarnessSqlDialectSupport.SQLITE_TABLE_EXISTS_ARCHIVE
                        : H2_ARCHIVE_TABLE_EXISTS);
        try (PreparedStatement st = connection.prepareStatement(sql);
             ResultSet rs = st.executeQuery()) {
            return rs.next() && rs.getInt(1) > 0;
        }
    }

    private static <T> CursorPage<T> decodePage(CursorPage<HarnessEntityRecord> page, Class<T> type) {
        List<T> items = new ArrayList<T>(page.size());
        if (page.getItems() != null) {
            for (HarnessEntityRecord row : page.getItems()) {
                T decoded = row == null ? null : row.decode(type);
                if (decoded != null) {
                    items.add(decoded);
                }
            }
        }
        return CursorPage.<T>builder()
                .items(items)
                .nextCursor(page.getNextCursor())
                .hasMore(page.isHasMore())
                .totalCount(page.getTotalCount())
                .build();
    }

    private static long countHotEntities(Connection connection,
                                         String tenantId,
                                         String harnessId,
                                         String entityType,
                                         String scopeKey,
                                         String status) throws SQLException {
        try (PreparedStatement st = prepareHotCount(connection, entityType != null,
                scopeKey != null, status != null)) {
            int idx = 1;
            st.setString(idx++, tenantId);
            st.setString(idx++, harnessId);
            if (entityType != null) st.setString(idx++, entityType);
            if (scopeKey != null) st.setString(idx++, scopeKey);
            if (status != null) st.setString(idx, status);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static List<HarnessEntityRecord> queryHotEntityPage(Connection connection,
                                                                String tenantId,
                                                                String harnessId,
                                                                String entityType,
                                                                String scopeKey,
                                                                String status,
                                                                HarnessProjectionEngine.EntityCursor cursor,
                                                                int fetchLimit) throws SQLException {
        try (PreparedStatement st = prepareHotPage(connection, entityType != null,
                scopeKey != null, status != null, cursor != null)) {
            int idx = 1;
            st.setString(idx++, tenantId);
            st.setString(idx++, harnessId);
            if (entityType != null) st.setString(idx++, entityType);
            if (scopeKey != null) st.setString(idx++, scopeKey);
            if (status != null) st.setString(idx++, status);
            if (cursor != null) {
                st.setString(idx++, cursor.entityType);
                st.setString(idx++, cursor.entityType);
                st.setString(idx++, cursor.entityId);
            }
            st.setInt(idx, fetchLimit);
            try (ResultSet rs = st.executeQuery()) {
                List<HarnessEntityRecord> rows = new ArrayList<HarnessEntityRecord>();
                while (rs.next()) {
                    rows.add(HarnessEntityRecord.builder()
                            .tenantId(rs.getString("tenant_id"))
                            .harnessId(rs.getString("harness_id"))
                            .entityType(rs.getString("entity_type"))
                            .entityId(rs.getString("entity_id"))
                            .entityVersion(rs.getLong("entity_version"))
                            .scopeKey(rs.getString("scope_key"))
                            .taskId(rs.getString("task_id"))
                            .executionId(rs.getString("execution_id"))
                            .refId(rs.getString("ref_id"))
                            .status(rs.getString("status"))
                            .updatedAtEpochMs(rs.getLong("updated_at"))
                            .payloadJson(rs.getString("payload_json"))
                            .build());
                }
                return rows;
            }
        }
    }

    private static PreparedStatement prepareHotCount(Connection connection,
                                                     boolean hasType,
                                                     boolean hasScope,
                                                     boolean hasStatus) throws SQLException {
        if (hasType && hasScope && hasStatus) return connection.prepareStatement(SQL_COUNT_TKS);
        if (hasType && hasScope) return connection.prepareStatement(SQL_COUNT_TK);
        if (hasType && hasStatus) return connection.prepareStatement(SQL_COUNT_TS);
        if (hasType) return connection.prepareStatement(SQL_COUNT_T);
        if (hasScope && hasStatus) return connection.prepareStatement(SQL_COUNT_KS);
        if (hasScope) return connection.prepareStatement(SQL_COUNT_K);
        if (hasStatus) return connection.prepareStatement(SQL_COUNT_S);
        return connection.prepareStatement(SQL_COUNT_ALL);
    }

    private static PreparedStatement prepareHotPage(Connection connection,
                                                    boolean hasType,
                                                    boolean hasScope,
                                                    boolean hasStatus,
                                                    boolean hasCursor) throws SQLException {
        if (hasType && hasScope && hasStatus) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_TKS_C : SQL_PAGE_TKS);
        }
        if (hasType && hasScope) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_TK_C : SQL_PAGE_TK);
        }
        if (hasType && hasStatus) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_TS_C : SQL_PAGE_TS);
        }
        if (hasType) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_T_C : SQL_PAGE_T);
        }
        if (hasScope && hasStatus) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_KS_C : SQL_PAGE_KS);
        }
        if (hasScope) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_K_C : SQL_PAGE_K);
        }
        if (hasStatus) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_S_C : SQL_PAGE_S);
        }
        return connection.prepareStatement(hasCursor ? SQL_PAGE_ALL_C : SQL_PAGE_ALL);
    }
}
