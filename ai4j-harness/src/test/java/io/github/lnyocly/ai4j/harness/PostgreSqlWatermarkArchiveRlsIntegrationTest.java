package io.github.lnyocly.ai4j.harness;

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
 * Live PostgreSQL non-superuser {@code FORCE ROW LEVEL SECURITY} integration test for
 * {@code ai4j_harness_watermarks}, {@code ai4j_harness_archive_index},
 * {@link HarnessDistillationService}, and {@link HarnessColdArchiveService}.
 *
 * <p>Executes against {@code AI4J_TEST_PG_URL} or an ephemeral PostgreSQL cluster from
 * {@code AI4J_TEST_PG_BIN} / {@code PATH}; skips transparently via {@link Assume#assumeTrue}
 * when PostgreSQL binaries are unavailable on the host.</p>
 */
public class PostgreSqlWatermarkArchiveRlsIntegrationTest {

    private static final String APP_ROLE = "ai4j_wm_rls_app";
    private static final String APP_PASSWORD = "ai4j_wm_rls_pass";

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
            skipReason = "Skipping live PostgreSQL watermark/archive FORCE RLS test: set AI4J_TEST_PG_URL or AI4J_TEST_PG_BIN.";
            return;
        }

        ephemeralDataDir = Files.createTempDirectory("ai4j-pg-wm-rls-");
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
        testSchema = "ai4j_wm_rls_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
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
    public void pgForceRlsBlocksCrossTenantDistillArchiveAndRawSql() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        String harnessId = "pg-wm-" + UUID.randomUUID().toString().substring(0, 8);
        Path blobDir = Files.createTempDirectory("ai4j-pg-arch-blobs-");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(appDataSource, harnessId);
             LocalHarnessBlobStore blobStore = new LocalHarnessBlobStore(blobDir)) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            Assert.assertTrue("both watermark/archive tables must enforce PG FORCE RLS", wmStore.isRlsEnforced());

            HarnessCommandGateway gw = new HarnessCommandGateway(store, new HarnessContract() {
                @Override
                public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                    return false;
                }
            }, HarnessActor.agent("pg-agent"));
            HarnessDistillationService distiller = new HarnessDistillationService(store, wmStore);
            HarnessColdArchiveService archiver = new HarnessColdArchiveService(store, wmStore, blobStore, null);
            HarnessActor human = HarnessActor.human("pg-owner");

            final String[] manifestA = new String[1];
            TenantContext.runWithTenant("tenant-a", new Runnable() {
                @Override
                public void run() {
                    gw.createTask(HarnessTaskSpec.builder().taskId("pg-t-a").title("A task").build(), human);
                    completeTask(gw, "pg-t-a", human);
                    DistillationResult dist = distiller.distill();
                    Assert.assertEquals(1, dist.getDistilledTasks());
                    ColdArchiveResult arch = archiver.archive(ColdArchiveOptions.builder()
                            .olderThanMs(Long.valueOf(0L)).build());
                    manifestA[0] = arch.getManifestSha256();
                    Assert.assertEquals(0, gw.listTasksPage(null, null, null, 20).size());
                }
            });

            TenantContext.runWithTenant("tenant-b", new Runnable() {
                @Override
                public void run() {
                    gw.createTask(HarnessTaskSpec.builder().taskId("pg-t-b").title("B task").build(), human);
                    completeTask(gw, "pg-t-b", human);
                    DistillationResult dist = distiller.distill();
                    Assert.assertEquals(1, dist.getDistilledTasks());
                    ColdArchiveResult arch = archiver.archive(ColdArchiveOptions.builder()
                            .olderThanMs(Long.valueOf(0L)).build());
                    Assert.assertNotNull(arch.getManifestSha256());
                }
            });

            // Raw SQL omitting WHERE tenant_id under app.tenant_id = 'tenant-a' must see ONLY tenant-a.
            try (Connection conn = appDataSource.getConnection()) {
                conn.setAutoCommit(false);
                try {
                    HarnessSqlDialect.POSTGRESQL.applyTenantContext(conn, "tenant-a");
                    for (String table : JdbcHarnessWatermarkStore.allTableNames()) {
                        Set<String> seen = new LinkedHashSet<String>();
                        try (PreparedStatement ps = conn.prepareStatement(
                                "SELECT tenant_id FROM " + table + " WHERE harness_id = ?")) {
                            ps.setString(1, harnessId);
                            try (ResultSet rs = ps.executeQuery()) {
                                while (rs.next()) {
                                    seen.add(rs.getString(1));
                                }
                            }
                        }
                        Assert.assertEquals("PG FORCE RLS leak on " + table, Collections.singleton("tenant-a"), seen);
                    }
                    try (PreparedStatement ins = conn.prepareStatement(
                            "INSERT INTO ai4j_harness_watermarks "
                                    + "(tenant_id, harness_id, pipeline_name, last_event_seq, last_archived_before_ms, last_run_at, metadata_json) "
                                    + "VALUES ('tenant-b', ?, 'forged', 1, 0, 1, CAST('{}' AS jsonb))")) {
                        ins.setString(1, harnessId);
                        ins.executeUpdate();
                        Assert.fail("PG RLS WITH CHECK must reject cross-tenant watermark INSERT");
                    } catch (SQLException expected) {
                        Assert.assertEquals("42501", expected.getSQLState());
                    }
                } finally {
                    conn.rollback();
                }
            }

            // Phase 2 purge + restore on tenant-a succeeds cleanly on PG.
            TenantContext.runWithTenant("tenant-a", new Runnable() {
                @Override
                public void run() {
                    ColdArchiveResult purged = archiver.purge(manifestA[0], human);
                    Assert.assertTrue(purged.isPurged());
                    Assert.assertNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "pg-t-a"));
                    ArchiveRestoreResult restored = archiver.restore(manifestA[0]);
                    Assert.assertEquals(2, restored.getRestoredEntities());
                    Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_TASK, "pg-t-a"));
                }
            });
        }
    }

    private static void completeTask(HarnessCommandGateway gw, String taskId, HarnessActor owner) {
        ExecutionRecord exe = gw.createExecution(HarnessExecutionSpec.builder()
                .executionId("exe_" + taskId).taskId(taskId).build(), owner);
        ExecutionRecord claimed = gw.claimExecution(exe.getExecutionId(), "pg-worker", 60_000L);
        gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(claimed.getExecutionId())
                .leaseId(claimed.getLeaseId())
                .fencingToken(claimed.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("done")
                .build());
        if (gw.getTask(taskId).getStatus() == TaskStatus.PLANNED) {
            gw.transitionTask(taskId, TaskStatus.ACTIVE, "run", owner);
        }
        SubmissionRecord sub = gw.submitTask(taskId, exe.getExecutionId(),
                HarnessSubmissionSpec.builder().completionClaim("done").build(),
                HarnessActor.agent("pg-worker"));
        gw.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.APPROVED, "ok", "ok",
                HarnessActor.human("pg-reviewer"));
        gw.completeTask(taskId, sub.getSubmissionId(), owner);
    }

    private static DataSource buildPgDataSource(String jdbcUrl, String user, String password, String schema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(jdbcUrl);
        if (user != null) ds.setUser(user);
        if (password != null) ds.setPassword(password);
        if (schema != null && !schema.trim().isEmpty()) ds.setCurrentSchema(schema);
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
        Path tmp = Files.createTempFile("ai4j-pg-wm-", ".log");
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
