package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.TenantContext;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Live PostgreSQL non-superuser ({@code NOSUPERUSER NOBYPASSRLS}) {@code FORCE ROW LEVEL SECURITY}
 * integration test for {@code ai4j_harness_peer_inbox} and {@link JdbcPeerInboxStore}.
 */
public class PostgreSqlPeerInboxRlsIntegrationTest {

    private static final String APP_ROLE = "ai4j_peer_rls_app";
    private static final String APP_PASSWORD = "ai4j_peer_rls_pass";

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
            prepareSchemaAndRole(externalUrl, adminUser, adminPassword);
            return;
        }
        pgBinDir = resolvePgBinDir();
        if (pgBinDir == null) {
            skipReason = "Skipping live PostgreSQL PeerInbox FORCE RLS test: set AI4J_TEST_PG_URL or AI4J_TEST_PG_BIN.";
            return;
        }

        ephemeralDataDir = Files.createTempDirectory("ai4j-pg-peer-rls-");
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
        String conf = "\nlisten_addresses = '127.0.0.1'\nport = " + port
                + "\nfsync = off\nsynchronous_commit = off\nfull_page_writes = off\nmax_connections = 30\n";
        Files.write(ephemeralDataDir.resolve("postgresql.auto.conf"), conf.getBytes(StandardCharsets.UTF_8));
        runProcess(Arrays.asList(
                executablePath(pgBinDir, "pg_ctl"),
                "-D", ephemeralDataDir.toString(),
                "-l", logFile.toString(),
                "-w", "-t", "30", "start"
        ), "pg_ctl start");
        ownsEphemeralCluster = true;

        String jdbcUrl = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        adminDataSource = buildPgDataSource(jdbcUrl, "postgres", "", null);
        prepareSchemaAndRole(jdbcUrl, "postgres", "");
    }

    @AfterClass
    public static void tearDownPostgres() {
        TenantContext.clear();
        if (adminDataSource != null && testSchema != null && !ownsEphemeralCluster) {
            try (Connection conn = adminDataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute("DROP SCHEMA IF EXISTS " + testSchema + " CASCADE");
            } catch (Exception ignored) {
                // Best effort cleanup.
            }
        }
        if (ownsEphemeralCluster && pgBinDir != null && ephemeralDataDir != null) {
            try {
                runProcess(Arrays.asList(
                        executablePath(pgBinDir, "pg_ctl"),
                        "-D", ephemeralDataDir.toString(),
                        "-m", "immediate", "-w", "stop"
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
                                // Best effort cleanup.
                            }
                        });
            } catch (Exception ignored) {
                // Best effort cleanup.
            }
        }
    }

    private static void prepareSchemaAndRole(String baseUrl, String adminUser, String adminPassword) throws SQLException {
        testSchema = "ai4j_peer_rls_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection conn = adminDataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("DO $$ BEGIN "
                    + "IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + APP_ROLE + "') THEN "
                    + "CREATE ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASSWORD
                    + "' NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE; "
                    + "ELSE ALTER ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASSWORD + "' NOSUPERUSER NOBYPASSRLS; "
                    + "END IF; END $$");
            st.execute("CREATE SCHEMA " + testSchema + " AUTHORIZATION " + APP_ROLE);
            st.execute("GRANT USAGE, CREATE ON SCHEMA " + testSchema + " TO " + APP_ROLE);
        }
        appDataSource = buildPgDataSource(baseUrl, APP_ROLE, APP_PASSWORD, testSchema);
        adminDataSource = buildPgDataSource(baseUrl, adminUser, adminPassword, testSchema);
    }

    @Test
    public void pgForceRlsEnforcesStrictTenantIsolationOnPeerInbox() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        String harnessId = "pg-peer-" + UUID.randomUUID().toString().substring(0, 8);
        JdbcPeerInboxStore store = new JdbcPeerInboxStore(
                appDataSource, HarnessSqlDialect.POSTGRESQL, harnessId, true, null, true);
        Assert.assertTrue("ai4j_harness_peer_inbox must enforce PG FORCE RLS", store.isRlsEnforced());

        // Second store with autoInitializeSchema=false verifies RLS cleanly with zero DDL.
        JdbcPeerInboxStore verifyOnly = new JdbcPeerInboxStore(
                appDataSource, HarnessSqlDialect.POSTGRESQL, harnessId, true, null, false);
        Assert.assertTrue(verifyOnly.isRlsEnforced());

        final String[] msgIdA = new String[1];
        TenantContext.runWithTenant("tenant-a", new Runnable() {
            @Override
            public void run() {
                PeerSendResult sent = store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-a1")
                        .recipientActorId("ceo-a2")
                        .topic("pg-handoff")
                        .body("handoff in tenant-a")
                        .payload(Collections.<String, Object>singletonMap("phase", "wave2"))
                        .idempotencyKey("pg-idem-a1")
                        .build());
                Assert.assertFalse(sent.isIdempotentReplay());
                msgIdA[0] = sent.getMessage().getMessageId();

                // PG ON CONFLICT idempotent replay returns same messageId without aborting tx.
                PeerSendResult replay = store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-a1")
                        .recipientActorId("ceo-a2")
                        .body("handoff in tenant-a")
                        .idempotencyKey("pg-idem-a1")
                        .build());
                Assert.assertTrue(replay.isIdempotentReplay());
                Assert.assertEquals(msgIdA[0], replay.getMessage().getMessageId());

                PeerSendResult reply = store.reply(msgIdA[0], PeerSendRequest.builder()
                        .senderActorId("ceo-a2")
                        .body("received in tenant-a")
                        .build());
                Assert.assertEquals(msgIdA[0], reply.getMessage().getReplyToMessageId());
                Assert.assertEquals(PeerMessageStatus.REPLIED, store.getMessage(msgIdA[0]).getStatus());
            }
        });

        TenantContext.runWithTenant("tenant-b", new Runnable() {
            @Override
            public void run() {
                PeerSendResult sentB = store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-b1")
                        .recipientActorId("ceo-a2")
                        .topic("pg-handoff-b")
                        .body("handoff in tenant-b")
                        .build());
                Assert.assertEquals("tenant-b", sentB.getMessage().getTenantId());
                // Even with same recipientActorId, tenant-b sees ONLY its own message.
                CursorPage<PeerMessageRecord> pageB = store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-a2")
                        .build());
                Assert.assertEquals(1, pageB.size());
                Assert.assertEquals("tenant-b", pageB.getItems().get(0).getTenantId());
            }
        });

        // Raw SQL omitting WHERE tenant_id under app.tenant_id='tenant-a' must see ONLY tenant-a.
        try (Connection conn = appDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                HarnessSqlDialect.POSTGRESQL.applyTenantContext(conn, "tenant-a");
                Set<String> seen = new LinkedHashSet<String>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT tenant_id FROM ai4j_harness_peer_inbox WHERE harness_id = ?")) {
                    ps.setString(1, harnessId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            seen.add(rs.getString(1));
                        }
                    }
                }
                Assert.assertEquals("PG FORCE RLS leak on ai4j_harness_peer_inbox",
                        Collections.singleton("tenant-a"), seen);

                // Forged cross-tenant INSERT under app.tenant_id='tenant-a' must fail with SQLState 42501.
                try (PreparedStatement ins = conn.prepareStatement(
                        "INSERT INTO ai4j_harness_peer_inbox "
                                + "(tenant_id, harness_id, message_id, sender_actor_id, recipient_actor_id, "
                                + "message_type, status, body, payload_json, metadata_json, created_at, updated_at) "
                                + "VALUES ('tenant-b', ?, 'forged-1', 'x', 'y', 'MESSAGE', 'UNREAD', 'forged', "
                                + "CAST('{}' AS jsonb), CAST('{}' AS jsonb), 1, 1)")) {
                    ins.setString(1, harnessId);
                    ins.executeUpdate();
                    Assert.fail("PG RLS WITH CHECK must reject cross-tenant INSERT into ai4j_harness_peer_inbox");
                } catch (SQLException expected) {
                    Assert.assertEquals("42501", expected.getSQLState());
                }
            } finally {
                conn.rollback();
            }
        }

        // Raw SQL with UNBOUND app.tenant_id must fail closed and return 0 rows!
        try (Connection conn = appDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM ai4j_harness_peer_inbox WHERE harness_id = ?")) {
                ps.setString(1, harnessId);
                try (ResultSet rs = ps.executeQuery()) {
                    Assert.assertTrue(rs.next());
                    Assert.assertEquals("Unbound app.tenant_id must see 0 rows under PG FORCE RLS",
                            0, rs.getInt(1));
                }
            } finally {
                conn.rollback();
            }
        }
    }

    private static DataSource buildPgDataSource(String jdbcUrl, String user, String password, String schema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(jdbcUrl);
        if (user != null) {
            ds.setUser(user);
        }
        if (password != null) {
            ds.setPassword(password);
        }
        if (schema != null && !schema.trim().isEmpty()) {
            ds.setCurrentSchema(schema);
        }
        return ds;
    }

    private static Path resolvePgBinDir() {
        String envBin = trimToNull(System.getenv("AI4J_TEST_PG_BIN"));
        if (envBin != null && hasPgBinaries(Paths.get(envBin))) {
            return Paths.get(envBin);
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String seg : pathEnv.split(File.pathSeparator)) {
                String trimmed = trimToNull(seg);
                if (trimmed != null && hasPgBinaries(Paths.get(trimmed))) {
                    return Paths.get(trimmed);
                }
            }
        }
        return null;
    }

    private static boolean hasPgBinaries(Path dir) {
        return dir != null
                && Files.isRegularFile(Paths.get(executablePath(dir, "initdb")))
                && Files.isRegularFile(Paths.get(executablePath(dir, "pg_ctl")));
    }

    private static String executablePath(Path dir, String name) {
        boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");
        return dir.resolve(win ? name + ".exe" : name).toString();
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    private static void runProcess(List<String> command, String label) throws IOException, InterruptedException {
        Path tmp = Files.createTempFile("ai4j-pg-peer-", ".log");
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            pb.redirectOutput(tmp.toFile());
            int exit = pb.start().waitFor();
            if (exit != 0) {
                throw new IOException(label + " failed (exit=" + exit + "): "
                        + new String(Files.readAllBytes(tmp), StandardCharsets.UTF_8));
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (Exception ignored) {
                // Ignore Windows handle lock.
            }
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    private static String firstNonBlank(String a, String b) {
        String t = trimToNull(a);
        return t == null ? b : t;
    }
}
