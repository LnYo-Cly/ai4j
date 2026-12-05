package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.fleet.NodeApprovalResult;
import io.github.lnyocly.ai4j.harness.fleet.NodeEnrollmentRequest;
import io.github.lnyocly.ai4j.harness.fleet.NodeInviteIssueResult;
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
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Live PostgreSQL 15 non-superuser ({@code NOSUPERUSER NOBYPASSRLS}) {@code FORCE ROW LEVEL SECURITY}
 * integration tests for {@link JdbcRbacAuthorizer} ({@code ai4j_harness_tenant_roles}) and
 * {@link JdbcNodeOnboardingStore} ({@code ai4j_harness_nodes}).
 */
public class PostgreSqlAuthRlsIntegrationTest {

    private static final String APP_ROLE = "ai4j_auth_rls_app";
    private static final String APP_PASSWORD = "ai4j_auth_rls_pass";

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
            skipReason = "Skipping live PostgreSQL Auth FORCE RLS test: set AI4J_TEST_PG_URL or AI4J_TEST_PG_BIN.";
            return;
        }

        ephemeralDataDir = Files.createTempDirectory("ai4j-pg-auth-rls-");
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
    public void rbacRolesTableEnforcesPostgreSqlForceRlsAndFailClosedWithoutTenant() throws Exception {
        Assume.assumeTrue(skipReason, appDataSource != null);

        JdbcRbacAuthorizer rbac = new JdbcRbacAuthorizer(appDataSource);
        Assert.assertEquals(HarnessSqlDialect.POSTGRESQL, rbac.getDialect());
        Assert.assertTrue("ai4j_harness_tenant_roles must enforce FORCE RLS", rbac.isRlsEnforced());

        rbac.grantRole("tenant-alpha", "alice", TenantRole.TENANT_ADMIN, "dept-a", "bootstrap");
        rbac.grantRole("tenant-beta", "bob", TenantRole.WORK_OWNER, "dept-b", "bootstrap");

        // Direct SQL without WHERE tenant_id under tenant-alpha MUST see only tenant-alpha
        try (Connection conn = appDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement setTenant = conn.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                setTenant.setString(1, "tenant-alpha");
                try (ResultSet rs = setTenant.executeQuery()) {
                    Assert.assertTrue(rs.next());
                }
            }
            try (PreparedStatement selectAll = conn.prepareStatement(
                    "SELECT tenant_id, principal_id FROM ai4j_harness_tenant_roles");
                 ResultSet rs = selectAll.executeQuery()) {
                int count = 0;
                while (rs.next()) {
                    count++;
                    Assert.assertEquals("tenant-alpha", rs.getString(1));
                    Assert.assertEquals("alice", rs.getString(2));
                }
                Assert.assertEquals(1, count);
            }

            // Cross-tenant INSERT under tenant-alpha for tenant-beta MUST fail with 42501
            try (PreparedStatement insertCross = conn.prepareStatement(
                    "INSERT INTO ai4j_harness_tenant_roles (tenant_id, principal_id, role_name, granted_at, updated_at) "
                            + "VALUES ('tenant-beta', 'intruder', 'TENANT_ADMIN', 1, 1)")) {
                insertCross.executeUpdate();
                Assert.fail("Expected PostgreSQL RLS WITH CHECK violation (42501)");
            } catch (SQLException expected) {
                Assert.assertEquals("42501", expected.getSQLState());
            }
            conn.rollback();
        }

        // Without app.tenant_id bound, SELECT returns 0 rows (fail-closed)
        try (Connection conn = appDataSource.getConnection();
             PreparedStatement selectUnbound = conn.prepareStatement("SELECT COUNT(*) FROM ai4j_harness_tenant_roles");
             ResultSet rs = selectUnbound.executeQuery()) {
            Assert.assertTrue(rs.next());
            Assert.assertEquals(0, rs.getInt(1));
        }
    }

    @Test
    public void nodeOnboardingOnPostgreSqlEnforcesRlsIsolationAcrossTenants() {
        Assume.assumeTrue(skipReason, appDataSource != null);

        JdbcHarnessStore.multiTenant(appDataSource, "pg-auth-harness");
        JdbcRbacAuthorizer rbac = new JdbcRbacAuthorizer(appDataSource);
        rbac.grantRole("tenant-alpha", "admin-alpha", TenantRole.TENANT_ADMIN, "ops", "bootstrap");
        rbac.grantRole("tenant-beta", "admin-beta", TenantRole.TENANT_ADMIN, "ops", "bootstrap");

        JdbcNodeOnboardingStore onboarding = new JdbcNodeOnboardingStore(
                appDataSource, HarnessSqlDialect.POSTGRESQL, "pg-auth-harness", rbac);
        AuthPrincipal adminAlpha = AuthPrincipal.builder()
                .principalId("admin-alpha").tenantId("tenant-alpha").role(TenantRole.TENANT_ADMIN).build();

        NodeInviteIssueResult invite = onboarding.issueInvite("tenant-alpha", null, 60_000L, adminAlpha);

        // Tenant-beta CANNOT see or consume tenant-alpha's invite code (PG FORCE RLS blocks visibility)
        try {
            onboarding.applyWithInvite("tenant-beta", NodeEnrollmentRequest.builder()
                    .inviteCode(invite.getInviteCode())
                    .nodeId("cross-node")
                    .build());
            Assert.fail("Expected INVITE_INVALID under tenant-beta RLS");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(JdbcNodeOnboardingStore.ERROR_INVITE_INVALID, ex.getErrorCode());
        }

        // Tenant-alpha consumes invite, approves, verifies token, then revokes
        FleetNodeRecord pending = onboarding.applyWithInvite("tenant-alpha", NodeEnrollmentRequest.builder()
                .inviteCode(invite.getInviteCode())
                .nodeId("pg-node-01")
                .protocolVersion("1.2.0")
                .build());
        Assert.assertEquals(FleetNodeStatus.PENDING_APPROVAL, pending.getStatus());

        NodeApprovalResult approved = onboarding.approveNode("tenant-alpha", "pg-node-01", adminAlpha);
        AuthPrincipal verified = onboarding.authenticateNodeToken(
                "tenant-alpha", "pg-node-01", approved.getCredentialToken());
        Assert.assertTrue(verified.isWorkerNode());
        Assert.assertEquals("tenant-alpha", verified.getTenantId());

        // Tenant-beta cannot authenticate with tenant-alpha's node token
        try {
            onboarding.authenticateNodeToken("tenant-beta", "pg-node-01", approved.getCredentialToken());
            Assert.fail("Expected cross-tenant token rejection");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_INVALID_TOKEN, ex.getErrorCode());
        }

        onboarding.revokeNode("tenant-alpha", "pg-node-01", "rotated", adminAlpha);
        try {
            onboarding.authenticateNodeToken("tenant-alpha", "pg-node-01", approved.getCredentialToken());
            Assert.fail("Expected AUTH_TOKEN_REVOKED");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_TOKEN_REVOKED, ex.getErrorCode());
        }
    }

    private static void prepareSchemaAndNonSuperuserRole(String jdbcUrl) throws SQLException {
        testSchema = "ai4j_auth_rls_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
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
        Path tmpOut = Files.createTempFile("ai4j-pg-auth-cmd-", ".log");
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
                // On Windows, a background child may still hold the file handle; ignore.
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
