package io.github.lnyocly.ai4j.harness.hub;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * Dual-mode storage configuration for {@code ai4j-harness-hub}:
 * <ul>
 *   <li>Default (no {@code AI4J_HARNESS_DB_URL} / {@code spring.datasource.url}):
 *       single-file pure-Java H2 ({@code MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;AUTO_SERVER=FALSE})
 *       persisted under {@code ai4j.harness.hub.data-dir} (default {@code ~/.ai4j/harness-hub}).</li>
 *   <li>External PostgreSQL ({@code jdbc:postgresql://...}):
 *       HikariCP pool targeting PostgreSQL 15+ with {@code FORCE ROW LEVEL SECURITY} enforced by
 *       {@code JdbcHarnessStore} and {@code AiHarnessAutoConfiguration}.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class HarnessHubDataSourceConfiguration {

    private static final Logger log = LoggerFactory.getLogger(HarnessHubDataSourceConfiguration.class);

    public static final String H2_DB_FILE_BASENAME = "harness-hub";
    public static final String H2_JDBC_OPTIONS = ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;AUTO_SERVER=FALSE";

    @Bean
    @ConditionalOnMissingBean(HarnessHubStorageInfo.class)
    public HarnessHubStorageInfo harnessHubStorageInfo(HarnessHubProperties properties, Environment environment) {
        String configuredUrl = resolveExplicitJdbcUrl(properties, environment);
        Path resolvedDataDir = resolveDataDir(properties);
        if (configuredUrl == null) {
            String h2Url = buildDefaultH2JdbcUrl(resolvedDataDir);
            return new HarnessHubStorageInfo("h2-file", "H2", sanitizeJdbcUrl(h2Url), resolvedDataDir.toString());
        }
        String lower = configuredUrl.toLowerCase(Locale.ROOT);
        if (lower.startsWith("jdbc:postgresql:")) {
            return new HarnessHubStorageInfo("postgresql", "POSTGRESQL",
                    sanitizeJdbcUrl(configuredUrl), resolvedDataDir.toString());
        }
        if (lower.startsWith("jdbc:h2:")) {
            return new HarnessHubStorageInfo("h2-custom", "H2",
                    sanitizeJdbcUrl(configuredUrl), resolvedDataDir.toString());
        }
        return new HarnessHubStorageInfo("custom", "UNKNOWN",
                sanitizeJdbcUrl(configuredUrl), resolvedDataDir.toString());
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(DataSource.class)
    public HikariDataSource harnessHubDataSource(HarnessHubProperties properties,
                                                 Environment environment,
                                                 HarnessHubStorageInfo storageInfo) {
        HarnessHubProperties effective = properties == null ? new HarnessHubProperties() : properties;
        HarnessHubProperties.Db db = effective.getDb() == null ? new HarnessHubProperties.Db() : effective.getDb();

        String explicitUrl = resolveExplicitJdbcUrl(effective, environment);
        String jdbcUrl;
        String username;
        String password;
        String driverClassName;
        String poolName;

        if (explicitUrl == null) {
            Path dataDir = resolveDataDir(effective);
            ensureDirectoryExists(dataDir);
            jdbcUrl = buildDefaultH2JdbcUrl(dataDir);
            username = firstNonBlank(resolveUsername(db, environment), "sa");
            password = resolvePassword(db, environment);
            driverClassName = "org.h2.Driver";
            poolName = "ai4j-harness-hub-h2";
        } else {
            jdbcUrl = explicitUrl;
            username = resolveUsername(db, environment);
            password = resolvePassword(db, environment);
            String lower = explicitUrl.toLowerCase(Locale.ROOT);
            if (lower.startsWith("jdbc:postgresql:")) {
                driverClassName = "org.postgresql.Driver";
                poolName = "ai4j-harness-hub-pg";
            } else if (lower.startsWith("jdbc:h2:")) {
                driverClassName = "org.h2.Driver";
                poolName = "ai4j-harness-hub-h2";
                if (username == null) {
                    username = "sa";
                }
            } else {
                driverClassName = firstNonBlank(environment == null ? null
                        : environment.getProperty("spring.datasource.driver-class-name"), null);
                poolName = "ai4j-harness-hub-jdbc";
            }
        }

        HikariConfig config = new HikariConfig();
        config.setPoolName(poolName);
        config.setJdbcUrl(jdbcUrl);
        if (driverClassName != null) {
            config.setDriverClassName(driverClassName);
        }
        if (username != null) {
            config.setUsername(username);
        }
        if (password != null) {
            config.setPassword(password);
        }
        config.setMaximumPoolSize(Math.max(2, db.getMaxPoolSize()));
        config.setMinimumIdle(Math.max(1, Math.min(db.getMinIdle(), config.getMaximumPoolSize())));
        config.setConnectionTimeout(Math.max(1_000L, db.getConnectionTimeoutMs()));

        log.info("Initializing ai4j-harness-hub DataSource (mode={}, dialect={}, url={})",
                storageInfo.getMode(), storageInfo.getDialect(), storageInfo.getSanitizedUrl());
        return new HikariDataSource(config);
    }

    public static String buildDefaultH2JdbcUrl(Path dataDir) {
        Path normalized = dataDir.toAbsolutePath().normalize().resolve(H2_DB_FILE_BASENAME);
        String unixPath = normalized.toString().replace('\\', '/');
        return "jdbc:h2:file:" + unixPath + H2_JDBC_OPTIONS;
    }

    public static Path resolveDataDir(HarnessHubProperties properties) {
        String configured = properties == null ? null : trimToNull(properties.getDataDir());
        if (configured != null) {
            return Paths.get(configured).toAbsolutePath().normalize();
        }
        String fromEnv = trimToNull(System.getenv("AI4J_HARNESS_HUB_DATA_DIR"));
        if (fromEnv != null) {
            return Paths.get(fromEnv).toAbsolutePath().normalize();
        }
        String userHome = trimToNull(System.getProperty("user.home"));
        Path base = userHome == null ? Paths.get(".") : Paths.get(userHome);
        return base.resolve(".ai4j").resolve("harness-hub").toAbsolutePath().normalize();
    }

    public static String sanitizeJdbcUrl(String jdbcUrl) {
        if (jdbcUrl == null) {
            return "";
        }
        String sanitized = jdbcUrl.replaceAll("(?i)(password=)[^;&\\s]+", "$1***");
        return sanitized.replaceAll("://([^:@/\\s]+):([^@/\\s]+)@", "://$1:***@");
    }

    private static String resolveExplicitJdbcUrl(HarnessHubProperties properties, Environment environment) {
        String springUrl = environment == null ? null : trimToNull(environment.getProperty("spring.datasource.url"));
        if (springUrl != null) {
            return springUrl;
        }
        if (properties != null && properties.getDb() != null) {
            String hubUrl = trimToNull(properties.getDb().getUrl());
            if (hubUrl != null) {
                return hubUrl;
            }
        }
        return trimToNull(System.getenv("AI4J_HARNESS_DB_URL"));
    }

    private static String resolveUsername(HarnessHubProperties.Db db, Environment environment) {
        String springUser = environment == null ? null : trimToNull(environment.getProperty("spring.datasource.username"));
        if (springUser != null) {
            return springUser;
        }
        if (db != null) {
            String hubUser = trimToNull(db.getUsername());
            if (hubUser != null) {
                return hubUser;
            }
        }
        return trimToNull(System.getenv("AI4J_HARNESS_DB_USERNAME"));
    }

    private static String resolvePassword(HarnessHubProperties.Db db, Environment environment) {
        if (environment != null) {
            String springPass = environment.getProperty("spring.datasource.password");
            if (springPass != null && !springPass.isEmpty()) {
                return springPass;
            }
        }
        if (db != null && db.getPassword() != null && !db.getPassword().isEmpty()) {
            return db.getPassword();
        }
        String envPass = System.getenv("AI4J_HARNESS_DB_PASSWORD");
        return envPass == null ? "" : envPass;
    }

    private static void ensureDirectoryExists(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot create ai4j-harness-hub data directory: " + dir, ex);
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String firstNonBlank(String primary, String fallback) {
        String trimmed = trimToNull(primary);
        return trimmed != null ? trimmed : fallback;
    }
}
