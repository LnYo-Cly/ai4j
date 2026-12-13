package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Executable standalone pure-center control plane for {@code ai4j-harness}.
 *
 * <p>Strictly zero local execution boundary: this application never embeds
 * {@code ai4j-coding}, {@code ai4j-cli}, or any local shell executor.</p>
 */
@SpringBootApplication
@EnableConfigurationProperties(HarnessHubProperties.class)
public class HarnessHubApplication {

    private static final Logger log = LoggerFactory.getLogger(HarnessHubApplication.class);

    public static void main(String[] args) {
        HarnessHubCliArgs parsed = HarnessHubCliArgs.parse(args);
        if (parsed.isMigrateMode()) {
            int exitCode = executeMigrationCli(parsed.getMigrationOptions());
            if (exitCode != 0) {
                System.exit(exitCode);
            }
            return;
        }
        SpringApplication.run(HarnessHubApplication.class, parsed.toSpringArgsArray());
    }

    static int executeMigrationCli(H2ToPostgresMigrationOptions options) {
        try {
            JdbcToPostgresMigrator migrator = new JdbcToPostgresMigrator();
            H2ToPostgresMigrationReport report = migrator.migrate(options);
            log.info("JDBC -> PostgreSQL migration completed (verified={}, dryRun={}, tenants={}, migratedRows={}, durationMs={})",
                    Boolean.valueOf(report.isVerified()),
                    Boolean.valueOf(report.isDryRun()),
                    Integer.valueOf(report.getTenantsMigrated().size()),
                    Long.valueOf(report.getTotalMigratedRows()),
                    Long.valueOf(report.getDurationMs()));
            System.out.println(HarnessJson.toJson(report));
            return report.isVerified() ? 0 : 2;
        } catch (RuntimeException ex) {
            log.error("JDBC -> PostgreSQL migration failed: {}", ex.getMessage(), ex);
            System.err.println("Migration failed: " + ex.getMessage());
            return 1;
        }
    }
}
