package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Live PostgreSQL non-superuser ({@code NOSUPERUSER NOBYPASSRLS}) {@code FORCE ROW LEVEL SECURITY}
 * integration test for {@link JdbcDirectoryCacheStore} ({@code ai4j_harness_directory_depts} and
 * {@code ai4j_harness_directory_members}).
 */
public class PostgreSqlDirectoryRlsIntegrationTest {

    private static final String APP_ROLE = "ai4j_dir_rls_app";
    private static final String APP_PASSWORD = "ai4j_dir_rls_pass";

    private static Path ephemeralDataDir;
    private static Path pgBinDir;
    private static boolean ownsEphemeralCluster;

    private static DataSource adminDataSource;
    private static DataSource appDataSource;
    private static String testSchema;
    private static String skipReason;

    @BeforeClass
    public static void setUpPostgres() throws Exception {
        String externalUrl = trimToNull(System.getenv("AI4J_TEST_PG_URL"));
        if (externalUrl != null) {
            String adminUser = firstNonBlank(System.getenv("AI4J_TEST_PG_USER"), "postgres");
            String adminPassword = System.getenv("AI4J_TEST_PG_PASSWORD");
            adminDataSource = buildPgDataSource(externalUrl, adminUser, adminPassword, null);
            prepareSchemaAndNonSuperuserRole(externalUrl);
            return;
        }

        pgBinDir = resolvePgBinDir();
        if (pgBinDir == null) {
            skipReason = "Skipping live PostgreSQL Directory FORCE RLS test: set AI4J_TEST_PG_URL or AI4J_TEST_PG_BIN.";
            return;
        }

        ephemeralDataDir = Files.createTempDirectory("ai4j-pg-dir-rls-");
        int port = findFreePort();
        Path logFile = ephemeralDataDir.resolve("postgres.log");

        runProcess(Arrays.asList(
                executablePath(pgBinDir, "initdb"),
                "-D", ephemeralDataDir.toString(),
                "-U", "postgres",
                "-A", "trust",
                "--encoding=UTF8",
                "--no-locale"
        ), "initdb");

        String confAppend = "\nlisten_addresses = '127.0.0.1'\n"
                + "port = " + port + "\n"
                + "fsync = off\n"
                + "synchronous_commit = off\n"
                + "full_page_writes = off\n"
                + "max_connections = 30\n";
        Files.write(ephemeralDataDir.resolve("postgresql.auto.conf"),
                confAppend.getBytes(StandardCharsets.UTF_8));

        runProcess(Arrays.asList(
                executablePath(pgBinDir, "pg_ctl"),
                "-D", ephemeralDataDir.toString(),
                "-l", logFile.toString(),
                "-w",
                "-t", "30",
                "start"
        ), "pg_ctl start");
        ownsEphemeralCluster = true;

        String jdbcUrl = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        adminDataSource = buildPgDataSource(jdbcUrl, "postgres", "", null);
        prepareSchemaAndNonSuperuserRole(jdbcUrl);
    }

    @AfterClass
    public static void tearDownPostgres() {
        if (adminDataSource != null && testSchema != null && !ownsEphemeralCluster) {
            try (Connection conn = adminDataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute("DROP SCHEMA IF EXISTS " + testSchema + " CASCADE");
            } catch (Exception ignored) {
                // Best effort cleanup for external PG.
            }
        }
        if (ownsEphemeralCluster && pgBinDir != null && ephemeralDataDir != null) {
            try {
                runProcess(Arrays.asList(
                        executablePath(pgBinDir, "pg_ctl"),
                        "-D", ephemeralDataDir.toString(),
                        "-m", "immediate",
                        "-w",
                        "stop"
                ), "pg_ctl stop");
            } catch (Exception ignored) {
                // Best effort shutdown.
            }
        }
        if (ephemeralDataDir != null && Files.exists(ephemeralDataDir)) {
            try {
                Files.walk(ephemeralDataDir)
                        .sorted(Comparator.reverseOrder())
                        .forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (Exception ignored) {
                                // Best effort temp cleanup.
                            }
                        });
            } catch (Exception ignored) {
                // Best effort.
            }
        }
    }

    @Test
    public void directoryMirrorTablesEnforcePostgreSqlForceRlsAndFailClosedWithoutTenant() throws Exception {
        Assume.assumeTrue(skipReason, appDataSource != null);

        JdbcDirectoryCacheStore store = new JdbcDirectoryCacheStore(appDataSource);
        Assert.assertEquals(HarnessSqlDialect.POSTGRESQL, store.getDialect());
        Assert.assertTrue("directory mirror tables must enforce FORCE RLS", store.isRlsEnforced());

        // Populate tenant-alpha and tenant-beta snapshots
        DepartmentInfo alphaDept = DepartmentInfo.builder()
                .tenantId("tenant-alpha").departmentId("d-a").name("Alpha Eng").path("/d-a").build();
        DirectoryMemberRecord alphaAlice = DirectoryMemberRecord.builder()
                .tenantId("tenant-alpha").principalId("ou_alice").displayName("Alice")
                .departmentId("d-a").departmentPath("/d-a")
                .authProvider("feishu").externalIdType("open_id").externalId("ou_alice").build();
        DirectoryMemberRecord alphaBob = DirectoryMemberRecord.builder()
                .tenantId("tenant-alpha").principalId("ou_bob").displayName("Bob")
                .departmentId("d-a").departmentPath("/d-a")
                .authProvider("feishu").externalIdType("open_id").externalId("ou_bob").build();

        store.replaceTenantSnapshot("tenant-alpha",
                Collections.singletonList(alphaDept),
                Arrays.asList(alphaAlice, alphaBob),
                1_760_000_000_000L);

        DepartmentInfo betaDept = DepartmentInfo.builder()
                .tenantId("tenant-beta").departmentId("d-b").name("Beta Ops").path("/d-b").build();
        DirectoryMemberRecord betaCarol = DirectoryMemberRecord.builder()
                .tenantId("tenant-beta").principalId("wc_carol").displayName("wc_carol")
                .departmentId("d-b").departmentPath("/d-b")
                .authProvider("wecom").externalIdType("userid").externalId("wc_carol").build();

        store.replaceTenantSnapshot("tenant-beta",
                Collections.singletonList(betaDept),
                Collections.singletonList(betaCarol),
                1_760_000_000_100L);

        // Soft offboard Bob on tenant-alpha and verify audit retention
        DirectoryCacheStore.SnapshotDiff diff = store.replaceTenantSnapshot("tenant-alpha",
                Collections.singletonList(alphaDept),
                Collections.singletonList(alphaAlice),
                1_760_000_000_200L);
        Assert.assertEquals(1, diff.getNewlyOffboarded().size());
        Assert.assertEquals("ou_bob", diff.getNewlyOffboarded().get(0).getPrincipalId());
        Assert.assertFalse(store.findMember("tenant-alpha", "ou_bob", false).isPresent());
        Assert.assertTrue(store.findMember("tenant-alpha", "ou_bob", true).isPresent());
        Assert.assertEquals(DirectoryMemberStatus.DISABLED,
                store.findMember("tenant-alpha", "ou_bob", true).get().getStatus());

        // Direct SQL without WHERE tenant_id under tenant-alpha MUST see only tenant-alpha rows
        try (Connection conn = appDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement setTenant = conn.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                setTenant.setString(1, "tenant-alpha");
                try (ResultSet rs = setTenant.executeQuery()) {
                    Assert.assertTrue(rs.next());
                }
            }
            try (PreparedStatement selectDepts = conn.prepareStatement(
                    "SELECT tenant_id, department_id FROM ai4j_harness_directory_depts");
                 ResultSet rs = selectDepts.executeQuery()) {
                int count = 0;
                while (rs.next()) {
                    count++;
                    Assert.assertEquals("tenant-alpha", rs.getString(1));
                    Assert.assertEquals("d-a", rs.getString(2));
                }
                Assert.assertEquals(1, count);
            }
            try (PreparedStatement selectMembers = conn.prepareStatement(
                    "SELECT tenant_id, principal_id FROM ai4j_harness_directory_members");
                 ResultSet rs = selectMembers.executeQuery()) {
                int count = 0;
                while (rs.next()) {
                    count++;
                    Assert.assertEquals("tenant-alpha", rs.getString(1));
                }
                Assert.assertEquals(2, count);
            }

            // Cross-tenant INSERT into depts under tenant-alpha for tenant-beta MUST fail with 42501
            try (PreparedStatement insertCrossDept = conn.prepareStatement(
                    "INSERT INTO ai4j_harness_directory_depts (tenant_id, department_id, name, path, synced_at) "
                            + "VALUES ('tenant-beta', 'intruder-dept', 'Evil', '/evil', 1)")) {
                insertCrossDept.executeUpdate();
                Assert.fail("Expected PostgreSQL RLS WITH CHECK violation (42501) on depts");
            } catch (SQLException expected) {
                Assert.assertEquals("42501", expected.getSQLState());
            }
            conn.rollback();
        }

        // Cross-tenant INSERT into members under tenant-alpha for tenant-beta MUST fail with 42501
        try (Connection conn = appDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement setTenant = conn.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                setTenant.setString(1, "tenant-alpha");
                try (ResultSet rs = setTenant.executeQuery()) {
                    Assert.assertTrue(rs.next());
                }
            }
            try (PreparedStatement insertCrossMember = conn.prepareStatement(
                    "INSERT INTO ai4j_harness_directory_members (tenant_id, principal_id, display_name, status, synced_at, disabled_at) "
                            + "VALUES ('tenant-beta', 'intruder', 'Evil', 'ACTIVE', 1, 0)")) {
                insertCrossMember.executeUpdate();
                Assert.fail("Expected PostgreSQL RLS WITH CHECK violation (42501) on members");
            } catch (SQLException expected) {
                Assert.assertEquals("42501", expected.getSQLState());
            }
            conn.rollback();
        }

        // Without app.tenant_id bound, SELECT returns 0 rows on BOTH tables (fail-closed)
        try (Connection conn = appDataSource.getConnection()) {
            try (PreparedStatement s1 = conn.prepareStatement("SELECT COUNT(*) FROM ai4j_harness_directory_depts");
                 ResultSet rs = s1.executeQuery()) {
                Assert.assertTrue(rs.next());
                Assert.assertEquals(0, rs.getInt(1));
            }
            try (PreparedStatement s2 = conn.prepareStatement("SELECT COUNT(*) FROM ai4j_harness_directory_members");
                 ResultSet rs = s2.executeQuery()) {
                Assert.assertTrue(rs.next());
                Assert.assertEquals(0, rs.getInt(1));
            }
        }
    }

    private static void prepareSchemaAndNonSuperuserRole(String jdbcUrl) throws SQLException {
        testSchema = "ai4j_dir_rls_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection conn = adminDataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + APP_ROLE + "') "
                    + "THEN CREATE ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASSWORD
                    + "' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS; END IF; END $$");
            st.execute("CREATE SCHEMA " + testSchema + " AUTHORIZATION " + APP_ROLE);
            st.execute("GRANT ALL ON SCHEMA " + testSchema + " TO " + APP_ROLE);
        }
        appDataSource = buildPgDataSource(jdbcUrl, APP_ROLE, APP_PASSWORD, testSchema);
    }

    private static DataSource buildPgDataSource(String jdbcUrl, String user, String password, String currentSchema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(jdbcUrl);
        ds.setUser(user);
        ds.setPassword(password == null ? "" : password);
        if (currentSchema != null) {
            ds.setCurrentSchema(currentSchema);
        }
        return ds;
    }

    private static Path resolvePgBinDir() {
        String configured = trimToNull(System.getenv("AI4J_TEST_PG_BIN"));
        if (configured != null) {
            Path p = Paths.get(configured);
            if (Files.isRegularFile(Paths.get(executablePath(p, "initdb")))
                    && Files.isRegularFile(Paths.get(executablePath(p, "pg_ctl")))) {
                return p;
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String entry : pathEnv.split(File.pathSeparator)) {
                String trimmed = trimToNull(entry);
                if (trimmed == null) {
                    continue;
                }
                Path dir = Paths.get(trimmed);
                if (Files.isRegularFile(Paths.get(executablePath(dir, "initdb")))
                        && Files.isRegularFile(Paths.get(executablePath(dir, "pg_ctl")))) {
                    return dir;
                }
            }
        }
        return null;
    }

    private static String executablePath(Path binDir, String name) {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        return binDir.resolve(windows ? name + ".exe" : name).toString();
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void runProcess(List<String> command, String label) throws IOException, InterruptedException {
        Path tmpOut = Files.createTempFile("ai4j-pg-dir-cmd-", ".log");
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            pb.redirectOutput(tmpOut.toFile());
            Process process = pb.start();
            int code = process.waitFor();
            if (code != 0) {
                String output = new String(Files.readAllBytes(tmpOut), StandardCharsets.UTF_8);
                throw new IOException(label + " failed with exit code " + code + ":\n" + output);
            }
        } finally {
            try {
                Files.deleteIfExists(tmpOut);
            } catch (Exception ignored) {
                // Best effort temp cleanup.
            }
        }
    }

    private static String firstNonBlank(String value, String fallback) {
        String trimmed = trimToNull(value);
        return trimmed == null ? fallback : trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
