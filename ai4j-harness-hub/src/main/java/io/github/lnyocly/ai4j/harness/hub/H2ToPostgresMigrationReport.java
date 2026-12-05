package io.github.lnyocly.ai4j.harness.hub;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Structured report and integrity verification summary produced by {@link H2ToPostgresMigrator}.
 */
public final class H2ToPostgresMigrationReport {

    private final String sourceUrl;
    private final String targetUrl;
    private final boolean dryRun;
    private final boolean verified;
    private final long durationMs;
    private final long totalSourceRows;
    private final long totalMigratedRows;
    private final List<String> tenantsMigrated;
    private final Map<String, TableMigrationReport> tables;

    public H2ToPostgresMigrationReport(String sourceUrl,
                                       String targetUrl,
                                       boolean dryRun,
                                       boolean verified,
                                       long durationMs,
                                       long totalSourceRows,
                                       long totalMigratedRows,
                                       List<String> tenantsMigrated,
                                       Map<String, TableMigrationReport> tables) {
        this.sourceUrl = sourceUrl;
        this.targetUrl = targetUrl;
        this.dryRun = dryRun;
        this.verified = verified;
        this.durationMs = durationMs;
        this.totalSourceRows = totalSourceRows;
        this.totalMigratedRows = totalMigratedRows;
        this.tenantsMigrated = tenantsMigrated == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(tenantsMigrated));
        this.tables = tables == null
                ? Collections.<String, TableMigrationReport>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, TableMigrationReport>(tables));
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public String getTargetUrl() {
        return targetUrl;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    public boolean isVerified() {
        return verified;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public long getTotalSourceRows() {
        return totalSourceRows;
    }

    public long getTotalMigratedRows() {
        return totalMigratedRows;
    }

    public List<String> getTenantsMigrated() {
        return tenantsMigrated;
    }

    public Map<String, TableMigrationReport> getTables() {
        return tables;
    }

    public static final class TableMigrationReport {
        private final String tableName;
        private final boolean presentInSource;
        private final long sourceRows;
        private final long migratedRows;
        private final long targetRowsAfter;
        private final boolean verified;

        public TableMigrationReport(String tableName,
                                    boolean presentInSource,
                                    long sourceRows,
                                    long migratedRows,
                                    long targetRowsAfter,
                                    boolean verified) {
            this.tableName = tableName;
            this.presentInSource = presentInSource;
            this.sourceRows = sourceRows;
            this.migratedRows = migratedRows;
            this.targetRowsAfter = targetRowsAfter;
            this.verified = verified;
        }

        public String getTableName() {
            return tableName;
        }

        public boolean isPresentInSource() {
            return presentInSource;
        }

        public long getSourceRows() {
            return sourceRows;
        }

        public long getMigratedRows() {
            return migratedRows;
        }

        public long getTargetRowsAfter() {
            return targetRowsAfter;
        }

        public boolean isVerified() {
            return verified;
        }
    }
}
