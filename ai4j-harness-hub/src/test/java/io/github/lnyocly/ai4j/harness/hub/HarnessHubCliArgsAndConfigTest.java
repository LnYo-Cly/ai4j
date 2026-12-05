package io.github.lnyocly.ai4j.harness.hub;

import org.junit.Assert;
import org.junit.Test;

import java.nio.file.Paths;

/**
 * Unit tests for CLI flag translation, URL normalization/redaction, and SPA path routing guards.
 */
public class HarnessHubCliArgsAndConfigTest {

    @Test
    public void parseServerArgsShouldTranslateNoUiAndAliases() {
        HarnessHubCliArgs parsed = HarnessHubCliArgs.parse(new String[]{
                "--server.port=9091",
                "--ai4j.harness.hub.data-dir=/tmp/hub-data",
                "--no-ui"
        });
        Assert.assertFalse(parsed.isMigrateMode());
        Assert.assertEquals(3, parsed.getSpringArgs().size());
        Assert.assertEquals("--server.port=9091", parsed.getSpringArgs().get(0));
        Assert.assertEquals("--ai4j.harness.hub.data-dir=/tmp/hub-data", parsed.getSpringArgs().get(1));
        Assert.assertEquals("--ai4j.harness.hub.ui.enabled=false", parsed.getSpringArgs().get(2));
    }

    @Test
    public void parseMigrateSubcommandShouldPopulateOptions() {
        HarnessHubCliArgs parsed = HarnessHubCliArgs.parse(new String[]{
                "migrate",
                "--from-h2", "/var/lib/ai4j/harness-hub/harness-hub.mv.db",
                "--to-pg", "jdbc:postgresql://127.0.0.1:5432/ai4j",
                "--pg-user", "ai4j_app",
                "--pg-password", "test-pass",
                "--dry-run",
                "--no-auto-init"
        });
        Assert.assertTrue(parsed.isMigrateMode());
        H2ToPostgresMigrationOptions opts = parsed.getMigrationOptions();
        Assert.assertNotNull(opts);
        Assert.assertEquals("/var/lib/ai4j/harness-hub/harness-hub.mv.db", opts.getFromH2());
        Assert.assertEquals("jdbc:postgresql://127.0.0.1:5432/ai4j", opts.getToPostgres());
        Assert.assertEquals("ai4j_app", opts.getPostgresUsername());
        Assert.assertEquals("test-pass", opts.getPostgresPassword());
        Assert.assertTrue(opts.isDryRun());
        Assert.assertFalse(opts.isAutoInitializeTargetSchema());
    }

    @Test
    public void parsePropertyDrivenMigrateModeShouldWork() {
        HarnessHubCliArgs parsed = HarnessHubCliArgs.parse(new String[]{
                "--ai4j.harness.hub.migrate.enabled=true",
                "--ai4j.harness.hub.migrate.from-h2=jdbc:h2:mem:src",
                "--ai4j.harness.hub.migrate.to-pg=jdbc:postgresql://localhost:5432/dst"
        });
        Assert.assertTrue(parsed.isMigrateMode());
        Assert.assertEquals("jdbc:h2:mem:src", parsed.getMigrationOptions().getFromH2());
        Assert.assertEquals("jdbc:postgresql://localhost:5432/dst", parsed.getMigrationOptions().getToPostgres());
    }

    @Test
    public void sanitizeJdbcUrlShouldMaskPasswords() {
        String masked1 = HarnessHubDataSourceConfiguration.sanitizeJdbcUrl(
                "jdbc:postgresql://user:s3cr3t@db.internal:5432/ai4j?password=topsecret&sslmode=require");
        Assert.assertFalse(masked1.contains("s3cr3t"));
        Assert.assertFalse(masked1.contains("topsecret"));
        Assert.assertTrue(masked1.contains("***"));
    }

    @Test
    public void normalizeH2SourceUrlShouldAcceptPathAndMvDbSuffix() {
        String url = H2ToPostgresMigrator.normalizeH2SourceUrl("target/tmp-hub/harness-hub.mv.db");
        Assert.assertTrue(url.startsWith("jdbc:h2:file:"));
        Assert.assertFalse(url.contains(".mv.db"));
        Assert.assertTrue(url.contains("MODE=PostgreSQL"));
        Assert.assertTrue(url.contains("DATABASE_TO_LOWER=TRUE"));

        String direct = H2ToPostgresMigrator.normalizeH2SourceUrl("jdbc:h2:mem:unit;MODE=PostgreSQL");
        Assert.assertEquals("jdbc:h2:mem:unit;MODE=PostgreSQL", direct);
    }

    @Test
    public void buildDefaultH2UrlShouldUseForwardSlashesAndPostgresMode() {
        String url = HarnessHubDataSourceConfiguration.buildDefaultH2JdbcUrl(Paths.get("target/test-h2-dir"));
        Assert.assertTrue(url.startsWith("jdbc:h2:file:"));
        Assert.assertFalse(url.contains("\\"));
        Assert.assertTrue(url.endsWith("/harness-hub;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;AUTO_SERVER=FALSE"));
    }

    @Test
    public void spaPathGuardsShouldProtectApiActuatorAndStaticAssets() {
        Assert.assertTrue(HarnessHubWebUiConfiguration.isReservedPath("api/public/harness/board"));
        Assert.assertTrue(HarnessHubWebUiConfiguration.isReservedPath("/api/auth/methods"));
        Assert.assertTrue(HarnessHubWebUiConfiguration.isReservedPath("actuator/health/readiness"));
        Assert.assertFalse(HarnessHubWebUiConfiguration.isReservedPath("works/work_123"));

        Assert.assertTrue(HarnessHubWebUiConfiguration.hasStaticAssetExtension("assets/index.js"));
        Assert.assertTrue(HarnessHubWebUiConfiguration.hasStaticAssetExtension("styles/app.css"));
        Assert.assertTrue(HarnessHubWebUiConfiguration.hasStaticAssetExtension("favicon.ico"));
        Assert.assertFalse(HarnessHubWebUiConfiguration.hasStaticAssetExtension("works/work_123"));
        Assert.assertFalse(HarnessHubWebUiConfiguration.hasStaticAssetExtension("tasks/release-v2.8"));
    }
}
