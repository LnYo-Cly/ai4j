package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;

/**
 * Smooth, idempotent, tenant-transactional migrator copying all Harness JDBC ledger tables
 * from a single-file H2 database to a PostgreSQL 15+ database enforcing {@code FORCE ROW LEVEL SECURITY}.
 *
 * <p>Delegates execution to {@link JdbcToPostgresMigrator} while enforcing H2 as the source dialect
 * and preserving 100% API compatibility with existing callers.</p>
 */
public final class H2ToPostgresMigrator {

    private final JdbcToPostgresMigrator delegate = new JdbcToPostgresMigrator();

    public H2ToPostgresMigrationReport migrate(H2ToPostgresMigrationOptions options) {
        return delegate.migrate(options, HarnessSqlDialect.H2);
    }

    static String normalizeH2SourceUrl(String raw) {
        return JdbcToPostgresMigrator.normalizeH2SourceUrl(raw);
    }
}
