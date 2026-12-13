package io.github.lnyocly.ai4j.harness.hub;

import javax.sql.DataSource;

/**
 * Configuration options for {@link H2ToPostgresMigrator}.
 */
public final class H2ToPostgresMigrationOptions {

    private final String fromH2;
    private final String fromSqlite;
    private final String toPostgres;
    private final String h2Username;
    private final String h2Password;
    private final String postgresUsername;
    private final String postgresPassword;
    private final DataSource sourceDataSource;
    private final DataSource targetDataSource;
    private final boolean dryRun;
    private final boolean autoInitializeTargetSchema;

    private H2ToPostgresMigrationOptions(Builder builder) {
        this.fromH2 = builder.fromH2;
        this.fromSqlite = builder.fromSqlite;
        this.toPostgres = builder.toPostgres;
        this.h2Username = builder.h2Username;
        this.h2Password = builder.h2Password;
        this.postgresUsername = builder.postgresUsername;
        this.postgresPassword = builder.postgresPassword;
        this.sourceDataSource = builder.sourceDataSource;
        this.targetDataSource = builder.targetDataSource;
        this.dryRun = builder.dryRun;
        this.autoInitializeTargetSchema = builder.autoInitializeTargetSchema;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getFromH2() {
        return fromH2;
    }

    public String getFromSqlite() {
        return fromSqlite;
    }

    public String getToPostgres() {
        return toPostgres;
    }

    public String getH2Username() {
        return h2Username;
    }

    public String getH2Password() {
        return h2Password;
    }

    public String getPostgresUsername() {
        return postgresUsername;
    }

    public String getPostgresPassword() {
        return postgresPassword;
    }

    public DataSource getSourceDataSource() {
        return sourceDataSource;
    }

    public DataSource getTargetDataSource() {
        return targetDataSource;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    public boolean isAutoInitializeTargetSchema() {
        return autoInitializeTargetSchema;
    }

    public static final class Builder {
        private String fromH2;
        private String fromSqlite;
        private String toPostgres;
        private String h2Username = "sa";
        private String h2Password = "";
        private String postgresUsername = "postgres";
        private String postgresPassword = "";
        private DataSource sourceDataSource;
        private DataSource targetDataSource;
        private boolean dryRun = false;
        private boolean autoInitializeTargetSchema = true;

        private Builder() {
        }

        public Builder fromH2(String fromH2) {
            this.fromH2 = fromH2;
            return this;
        }

        public Builder fromSqlite(String fromSqlite) {
            this.fromSqlite = fromSqlite;
            return this;
        }

        public Builder toPostgres(String toPostgres) {
            this.toPostgres = toPostgres;
            return this;
        }

        public Builder h2Username(String h2Username) {
            this.h2Username = h2Username;
            return this;
        }

        public Builder h2Password(String h2Password) {
            this.h2Password = h2Password;
            return this;
        }

        public Builder postgresUsername(String postgresUsername) {
            this.postgresUsername = postgresUsername;
            return this;
        }

        public Builder postgresPassword(String postgresPassword) {
            this.postgresPassword = postgresPassword;
            return this;
        }

        public Builder sourceDataSource(DataSource sourceDataSource) {
            this.sourceDataSource = sourceDataSource;
            return this;
        }

        public Builder targetDataSource(DataSource targetDataSource) {
            this.targetDataSource = targetDataSource;
            return this;
        }

        public Builder dryRun(boolean dryRun) {
            this.dryRun = dryRun;
            return this;
        }

        public Builder autoInitializeTargetSchema(boolean autoInitializeTargetSchema) {
            this.autoInitializeTargetSchema = autoInitializeTargetSchema;
            return this;
        }

        public H2ToPostgresMigrationOptions build() {
            return new H2ToPostgresMigrationOptions(this);
        }
    }
}
