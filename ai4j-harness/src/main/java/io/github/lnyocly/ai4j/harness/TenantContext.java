package io.github.lnyocly.ai4j.harness;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.regex.Pattern;

/**
 * Thread-scoped tenant identity carrier and fail-closed PostgreSQL RLS
 * transaction wrapper for multi-tenant Harness ledgers.
 *
 * <p>Every JDBC read or write transaction executes inside an explicit SQL
 * transaction ({@code autoCommit=false}) whose first statement binds
 * {@code app.tenant_id} via {@code set_config('app.tenant_id', ?, true)}
 * (equivalent to {@code SET LOCAL app.tenant_id = ?}) on PostgreSQL. Missing
 * or invalid tenant identifiers fail closed before any SQL statement runs.</p>
 */
public final class TenantContext {

    public static final String DEFAULT_TENANT_ID = "default";
    public static final String PG_TENANT_SETTING = "app.tenant_id";
    public static final String ERROR_TENANT_REQUIRED = "TENANT_REQUIRED";
    public static final String ERROR_TENANT_MISMATCH = "TENANT_MISMATCH";

    private static final Pattern SAFE_TENANT_ID = Pattern.compile("^[A-Za-z0-9._:@/-]{1,128}$");
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<String>();

    private TenantContext() {
    }

    /** Returns the currently bound tenant id on this thread, or {@code null} if unbound. */
    public static String currentTenantId() {
        return CURRENT.get();
    }

    /**
     * Returns the currently bound tenant id on this thread, failing closed with
     * {@link HarnessValidationException} ({@link #ERROR_TENANT_REQUIRED}) when absent.
     */
    public static String requireTenantId() {
        String current = CURRENT.get();
        if (current == null || current.trim().isEmpty()) {
            throw new HarnessValidationException(ERROR_TENANT_REQUIRED,
                    "tenant_id is required in TenantContext before accessing multi-tenant Harness ledger");
        }
        return normalizeTenantId(current);
    }

    /**
     * Validates and trims a tenant id. Rejects null, blank, overly long, or
     * unsafe characters to fail closed at the boundary.
     */
    public static String normalizeTenantId(String tenantId) {
        if (tenantId == null) {
            throw new HarnessValidationException(ERROR_TENANT_REQUIRED,
                    "tenant_id is required and must not be null");
        }
        String trimmed = tenantId.trim();
        if (trimmed.isEmpty()) {
            throw new HarnessValidationException(ERROR_TENANT_REQUIRED,
                    "tenant_id is required and must not be blank");
        }
        if (!SAFE_TENANT_ID.matcher(trimmed).matches()) {
            throw new HarnessValidationException(ERROR_TENANT_REQUIRED,
                    "tenant_id contains invalid characters or exceeds 128 chars: " + trimmed);
        }
        return trimmed;
    }

    /**
     * Binds {@code tenantId} on the current thread until the returned {@link Scope}
     * is closed, restoring any previously bound tenant id.
     */
    public static Scope open(String tenantId) {
        final String normalized = normalizeTenantId(tenantId);
        final String previous = CURRENT.get();
        CURRENT.set(normalized);
        return new Scope(previous);
    }

    /** Executes {@code action} with {@code tenantId} bound on the current thread. */
    public static <T> T callWithTenant(String tenantId, TenantAction<T> action) {
        if (action == null) {
            throw new IllegalArgumentException("tenant action is required");
        }
        try (Scope ignored = open(tenantId)) {
            return action.run();
        }
    }

    /** Executes {@code action} with {@code tenantId} bound on the current thread. */
    public static void runWithTenant(String tenantId, Runnable action) {
        if (action == null) {
            throw new IllegalArgumentException("tenant action is required");
        }
        try (Scope ignored = open(tenantId)) {
            action.run();
        }
    }

    /** Clears any tenant id bound on the current thread. */
    public static void clear() {
        CURRENT.remove();
    }

    /**
     * Executes a JDBC callback inside an explicit transaction with fail-closed
     * tenant context binding. On PostgreSQL, the very first statement executed
     * in the transaction is {@code SELECT set_config('app.tenant_id', ?, true)}
     * ({@code SET LOCAL}) so Row-Level Security applies identically to reads
     * and writes and resets automatically on commit or rollback.
     */
    public static <T> T executeInTransaction(DataSource dataSource,
                                             HarnessSqlDialect dialect,
                                             String tenantId,
                                             boolean readOnly,
                                             String failureMessage,
                                             TenantConnectionAction<T> action) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        if (dialect == null) {
            throw new IllegalArgumentException("sql dialect is required");
        }
        if (action == null) {
            throw new IllegalArgumentException("transaction action is required");
        }
        final String effectiveTenantId = normalizeTenantId(tenantId);
        try (Connection connection = openConnection(dataSource, readOnly)) {
            boolean previousAutoCommit = connection.getAutoCommit();
            boolean previousReadOnly = false;
            boolean readOnlyChanged = false;
            connection.setAutoCommit(false);
            if (readOnly) {
                try {
                    previousReadOnly = connection.isReadOnly();
                    if (!previousReadOnly) {
                        connection.setReadOnly(true);
                        readOnlyChanged = true;
                    }
                } catch (SQLException ignored) {
                    // Some drivers/pools ignore or disallow read-only toggle; transaction isolation still holds.
                }
            }
            boolean committed = false;
            try {
                dialect.applyTenantContext(connection, effectiveTenantId);
                T result = action.run(connection, effectiveTenantId);
                connection.commit();
                committed = true;
                return result;
            } catch (HarnessStoreException error) {
                rollbackQuietly(connection, committed);
                throw error;
            } catch (RuntimeException error) {
                rollbackQuietly(connection, committed);
                throw error;
            } catch (SQLException error) {
                rollbackQuietly(connection, committed);
                throw new HarnessStoreException(
                        failureMessage == null ? "JDBC Harness tenant transaction failed" : failureMessage,
                        error);
            } finally {
                if (readOnlyChanged) {
                    try {
                        connection.setReadOnly(previousReadOnly);
                    } catch (SQLException ignored) {
                        // Best-effort pool state restoration.
                    }
                }
                try {
                    connection.setAutoCommit(previousAutoCommit);
                } catch (SQLException ignored) {
                    // Closing or returning to pool remains responsible for connection reset.
                }
            }
        } catch (HarnessStoreException error) {
            throw error;
        } catch (SQLException error) {
            throw new HarnessStoreException(
                    failureMessage == null ? "JDBC Harness tenant transaction failed" : failureMessage,
                    error);
        }
    }

    private static Connection openConnection(DataSource dataSource, boolean readOnly) throws SQLException {
        if (dataSource instanceof SqliteHarnessDataSource) {
            SqliteHarnessDataSource sqliteDs = (SqliteHarnessDataSource) dataSource;
            return readOnly ? sqliteDs.openReadConnection() : sqliteDs.openWriteConnection();
        }
        return dataSource.getConnection();
    }

    private static void rollbackQuietly(Connection connection, boolean committed) {
        if (committed) {
            return;
        }
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // Preserve the original failure.
        }
    }

    /** Auto-restoring thread-local tenant binding handle. */
    public static final class Scope implements AutoCloseable {

        private final String previous;
        private boolean closed;

        private Scope(String previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /** Typed Java 8 action executed within a {@link TenantContext}. */
    public interface TenantAction<T> {
        T run();
    }

    /** JDBC callback executed inside a tenant-fenced SQL transaction. */
    public interface TenantConnectionAction<T> {
        T run(Connection connection, String tenantId) throws SQLException;
    }
}
