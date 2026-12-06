package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.AgentBlueprintRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.LeaseClaimRequest;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Live PostgreSQL 15+ non-superuser {@code FORCE ROW LEVEL SECURITY} integration test for M2:
 * tenant isolation of {@code AGENT_BLUEPRINT} &amp; {@code SQUAD_PACKAGE} inside {@code ai4j_harness_entities}
 * (zero new DDL tables), native PG {@code FOR UPDATE OF l SKIP LOCKED} self-review exclusion filtering,
 * and concurrent atomic {@code recoverStaleDispatches} fencing.
 */
public class PostgreSqlDispatchRlsIntegrationTest {

    private static final String APP_ROLE = "ai4j_dispatch_rls_app";
    private static final String APP_PASSWORD = "ai4j_dispatch_rls_pass";
    private static final HarnessActor ADMIN = HarnessActor.human("pg-admin");
    private static final HarnessActor CODER = HarnessActor.agent("pg-coder");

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
            prepareSchemaAndNonSuperuserRole(externalUrl, adminUser, adminPassword);
            return;
        }
        pgBinDir = resolvePgBinDir();
        if (pgBinDir == null) {
            skipReason = "Skipping live PostgreSQL M2 dispatch RLS test: set AI4J_TEST_PG_URL or AI4J_TEST_PG_BIN";
            return;
        }
        ephemeralDataDir = Files.createTempDirectory("ai4j-pg-m2-dispatch-");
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
                + "max_connections = 40\n";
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
        prepareSchemaAndNonSuperuserRole(jdbcUrl, "postgres", "");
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
                        "-m", "immediate",
                        "-w",
                        "stop"
                ), "pg_ctl stop");
            } catch (Exception ignored) {
                // Best effort stop.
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
                                // Best effort delete.
                            }
                        });
            } catch (Exception ignored) {
                // Best effort delete.
            }
        }
    }

    @Test
    public void testPgForceRlsPackageIsolationSkipLockedReviewExclusionAndConcurrentRecovery() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        // Confirm zero new DDL tables: still strictly the 7 core tables in schema.
        try (Connection conn = appDataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = current_schema()");
             ResultSet rs = ps.executeQuery()) {
            Assert.assertTrue(rs.next());
            Assert.assertEquals(7, rs.getInt(1));
        }

        final String harnessId = "pg-m2-" + UUID.randomUUID().toString().substring(0, 8);
        JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(appDataSource)
                .harnessId(harnessId)
                .requireTenantContext(true)
                .autoInitializeSchema(false)
                .build();
        final HarnessCommandGateway gw = new HarnessCommandGateway(store, HarnessContract.builder().build(), ADMIN);
        try {
            final IdentityPackageService pkgService = new IdentityPackageService(gw);
            final HarnessDispatchService dispatchService = new HarnessDispatchService(gw, pkgService);
            FleetCenterService fleet = new FleetCenterService(gw);

            // 1. Tenant-A installs Agent + Squad packages; Tenant-B cannot see them under PG FORCE RLS.
            try (TenantContext.Scope ignored = TenantContext.open("tenant-pg-a")) {
                AgentBlueprintRecord coderPkg = pkgService.installAgentPackage(AgentPackageManifest.builder()
                        .name("pg-coder")
                        .role("coder")
                        .requiredTags(Collections.singletonList("pg-java"))
                        .reviewEligible(false)
                        .build(), ADMIN);
                Assert.assertEquals("pg-coder@v1", coderPkg.getBlueprintId());

                pkgService.installAgentPackage(AgentPackageManifest.builder()
                        .name("pg-reviewer")
                        .role("reviewer")
                        .requiredTags(Collections.singletonList("review"))
                        .reviewEligible(true)
                        .build(), ADMIN);

                SquadPackageRecord squadPkg = pkgService.installSquadPackage(SquadPackageManifest.builder()
                        .name("pg-squad")
                        .leaderAgentId("pg-coder")
                        .memberAgentIds(Collections.singletonList("pg-reviewer"))
                        .requiredTags(Collections.singletonList("pg-java"))
                        .defaultLeaderTurnBudget(5)
                        .build(), ADMIN);
                Assert.assertEquals("pg-squad@v1", squadPkg.getSquadPackageId());
            }

            try (TenantContext.Scope ignored = TenantContext.open("tenant-pg-b")) {
                Assert.assertTrue("PG FORCE RLS must hide tenant-a agent packages",
                        pkgService.listActiveAgentPackages(null).isEmpty());
                Assert.assertTrue("PG FORCE RLS must hide tenant-a squad packages",
                        pkgService.listActiveSquadPackages(null).isEmpty());
                Assert.assertNull(pkgService.getSquadPackage("pg-squad"));
            }

            // 2. PG native FOR UPDATE OF l SKIP LOCKED excludes impl node & submitter actor without losing slot.
            try (TenantContext.Scope ignored = TenantContext.open("tenant-pg-a")) {
                fleet.edgeJoin(EdgeJoinRequest.builder()
                        .nodeId("pg-node-impl")
                        .tags(Arrays.asList("pg-java", "review"))
                        .maxConcurrentExecutions(4)
                        .build());
                fleet.edgeJoin(EdgeJoinRequest.builder()
                        .nodeId("pg-node-rev")
                        .tags(Arrays.asList("pg-java", "review"))
                        .maxConcurrentExecutions(4)
                        .build());

                TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                        .taskId("pg-task-1")
                        .title("PG Review Isolation")
                        .build(), ADMIN);
                dispatchService.dispatch(DispatchRequest.builder()
                        .taskId(task.getTaskId())
                        .squadId("pg-squad")
                        .targetNodeId("pg-node-impl")
                        .requireEligibleNode(true)
                        .build(), ADMIN);

                ExecutionRecord implClaimed = gw.claimNextExecution(LeaseClaimRequest.builder()
                        .workerId("edge-worker:pg-node-impl")
                        .nodeId("pg-node-impl")
                        .workerTags(Arrays.asList("pg-java", "review"))
                        .leaseDurationMillis(60_000L)
                        .build());
                Assert.assertNotNull(implClaimed);

                gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                        .executionId(implClaimed.getExecutionId())
                        .leaseId(implClaimed.getLeaseId())
                        .fencingToken(implClaimed.getFencingToken())
                        .status(ExecutionStatus.SUCCEEDED)
                        .outputText("Done")
                        .build());
                gw.submitTask(task.getTaskId(), implClaimed.getExecutionId(),
                        HarnessSubmissionSpec.builder().completionClaim("Ready").build(), CODER);

                // Concurrent PG dispatchReview across 6 threads without identical idempotency keys -> strictly 1 execution
                int reviewThreads = 6;
                ExecutorService reviewPool = Executors.newFixedThreadPool(reviewThreads);
                final CountDownLatch revReady = new CountDownLatch(reviewThreads);
                final CountDownLatch revStart = new CountDownLatch(1);
                List<Future<ReviewDispatchResult>> revFutures = new ArrayList<Future<ReviewDispatchResult>>();
                for (int i = 0; i < reviewThreads; i++) {
                    final int idx = i;
                    revFutures.add(reviewPool.submit(new Callable<ReviewDispatchResult>() {
                        @Override
                        public ReviewDispatchResult call() throws Exception {
                            try (TenantContext.Scope s = TenantContext.open("tenant-pg-a")) {
                                revReady.countDown();
                                revStart.await(5L, TimeUnit.SECONDS);
                                return dispatchService.dispatchReview(ReviewDispatchRequest.builder()
                                        .taskId(task.getTaskId())
                                        .idempotencyKey("pg-rev-idem-" + idx)
                                        .strictNodeIsolation(true)
                                        .requireEligibleNode(true)
                                        .build(), ADMIN);
                            }
                        }
                    }));
                }
                Assert.assertTrue(revReady.await(5L, TimeUnit.SECONDS));
                revStart.countDown();

                ReviewDispatchResult rev = null;
                int freshReviewCount = 0;
                int reusedReviewCount = 0;
                for (Future<ReviewDispatchResult> future : revFutures) {
                    ReviewDispatchResult r = future.get(20L, TimeUnit.SECONDS);
                    if (rev == null) {
                        rev = r;
                    } else {
                        Assert.assertEquals(rev.getExecution().getExecutionId(), r.getExecution().getExecutionId());
                    }
                    if (r.isAlreadyDispatched()) {
                        reusedReviewCount++;
                    } else {
                        freshReviewCount++;
                    }
                }
                reviewPool.shutdownNow();
                Assert.assertNotNull(rev);
                Assert.assertEquals("Strictly 1 concurrent PG dispatchReview must create execution", 1, freshReviewCount);
                Assert.assertEquals(reviewThreads - 1, reusedReviewCount);
                Assert.assertEquals("pg-reviewer", rev.getReviewerAgentId());

                // Excluded implementation node gets NULL on PG SKIP LOCKED query; READY slot remains intact!
                Assert.assertNull(gw.claimNextExecution(LeaseClaimRequest.builder()
                        .workerId("edge-worker:pg-node-impl")
                        .nodeId("pg-node-impl")
                        .workerTags(Arrays.asList("pg-java", "review"))
                        .leaseDurationMillis(60_000L)
                        .build()));
                // Excluded submitter actor on another node also gets NULL!
                Assert.assertNull(gw.claimNextExecution(LeaseClaimRequest.builder()
                        .workerId("pg-coder")
                        .nodeId("pg-node-rev")
                        .actorId("agent:pg-coder")
                        .workerTags(Arrays.asList("pg-java", "review"))
                        .leaseDurationMillis(60_000L)
                        .build()));

                // Independent reviewer node claims the REVIEW execution cleanly!
                ExecutionRecord revClaimed = gw.claimNextExecution(LeaseClaimRequest.builder()
                        .workerId("edge-worker:pg-node-rev")
                        .nodeId("pg-node-rev")
                        .actorId("agent:pg-reviewer")
                        .workerTags(Arrays.asList("pg-java", "review"))
                        .leaseDurationMillis(5_000L)
                        .build());
                Assert.assertNotNull(revClaimed);
                Assert.assertEquals(rev.getExecution().getExecutionId(), revClaimed.getExecutionId());

                // 3. Concurrent PG recovery across 6 threads -> strictly 1 recovery + EPOCH_FENCED on late outcome
                fleet.revokeNode("pg-node-rev", "disconnected", ADMIN);
                int threads = 6;
                ExecutorService pool = Executors.newFixedThreadPool(threads);
                final CountDownLatch ready = new CountDownLatch(threads);
                final CountDownLatch start = new CountDownLatch(1);
                List<Future<RecoverDispatchReport>> futures = new ArrayList<Future<RecoverDispatchReport>>();
                for (int i = 0; i < threads; i++) {
                    futures.add(pool.submit(new Callable<RecoverDispatchReport>() {
                        @Override
                        public RecoverDispatchReport call() throws Exception {
                            try (TenantContext.Scope s = TenantContext.open("tenant-pg-a")) {
                                ready.countDown();
                                start.await(5L, TimeUnit.SECONDS);
                                return dispatchService.recoverStaleDispatches(RecoverStaleRequest.builder()
                                        .mode(RecoverMode.REQUEUE)
                                        .staleNodeThresholdMs(60_000L)
                                        .build(), ADMIN);
                            }
                        }
                    }));
                }
                Assert.assertTrue(ready.await(5L, TimeUnit.SECONDS));
                start.countDown();
                int recoveredSum = 0;
                for (Future<RecoverDispatchReport> future : futures) {
                    recoveredSum += future.get(20L, TimeUnit.SECONDS).getRecoveredCount();
                }
                pool.shutdownNow();
                Assert.assertEquals(1, recoveredSum);

                // New healthy node claims with strictly higher fencingToken; old worker late outcome gets EPOCH_FENCED
                fleet.edgeJoin(EdgeJoinRequest.builder()
                        .nodeId("pg-node-rev2")
                        .tags(Arrays.asList("pg-java", "review"))
                        .maxConcurrentExecutions(4)
                        .build());
                ExecutionRecord reclaimed = gw.claimNextExecution(LeaseClaimRequest.builder()
                        .workerId("edge-worker:pg-node-rev2")
                        .nodeId("pg-node-rev2")
                        .actorId("agent:pg-reviewer")
                        .workerTags(Arrays.asList("pg-java", "review"))
                        .leaseDurationMillis(60_000L)
                        .build());
                Assert.assertNotNull(reclaimed);
                Assert.assertTrue(reclaimed.getFencingToken() > revClaimed.getFencingToken());

                try {
                    gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                            .executionId(revClaimed.getExecutionId())
                            .leaseId(revClaimed.getLeaseId())
                            .fencingToken(revClaimed.getFencingToken())
                            .status(ExecutionStatus.SUCCEEDED)
                            .outputText("Late zombie review")
                            .build());
                    Assert.fail("Expected EPOCH_FENCED on PostgreSQL");
                } catch (HarnessConflictException ex) {
                    Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, ex.getErrorCode());
                }
            }
        } finally {
            gw.close();
        }
    }

    private static void prepareSchemaAndNonSuperuserRole(String baseJdbcUrl,
                                                         String adminUser,
                                                         String adminPassword) throws SQLException {
        testSchema = "ai4j_m2_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection conn = adminDataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("DO $$ BEGIN "
                    + "IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + APP_ROLE + "') THEN "
                    + "CREATE ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASSWORD
                    + "' NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE; "
                    + "ELSE "
                    + "ALTER ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASSWORD + "' NOSUPERUSER NOBYPASSRLS; "
                    + "END IF; END $$");
            st.execute("CREATE SCHEMA " + testSchema + " AUTHORIZATION " + APP_ROLE);
            st.execute("GRANT USAGE, CREATE ON SCHEMA " + testSchema + " TO " + APP_ROLE);
        }
        appDataSource = buildPgDataSource(baseJdbcUrl, APP_ROLE, APP_PASSWORD, testSchema);
        adminDataSource = buildPgDataSource(baseJdbcUrl, adminUser, adminPassword, testSchema);
        try (Connection conn = appDataSource.getConnection()) {
            HarnessSqlDialect.POSTGRESQL.executeCoreSchemaDdl(conn);
            HarnessSqlDialect.POSTGRESQL.executeRlsPolicyDdl(conn);
        }
    }

    private static DataSource buildPgDataSource(String jdbcUrl, String user, String password, String schema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(jdbcUrl);
        ds.setUser(user);
        ds.setPassword(password == null ? "" : password);
        if (schema != null) {
            ds.setCurrentSchema(schema);
        }
        return ds;
    }

    private static Path resolvePgBinDir() {
        String envBin = trimToNull(System.getenv("AI4J_TEST_PG_BIN"));
        if (envBin != null) {
            Path p = Paths.get(envBin);
            if (hasPgExecutables(p)) {
                return p;
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String entry : pathEnv.split(File.pathSeparator)) {
                String trimmed = trimToNull(entry);
                if (trimmed != null) {
                    Path p = Paths.get(trimmed);
                    if (hasPgExecutables(p)) {
                        return p;
                    }
                }
            }
        }
        return null;
    }

    private static boolean hasPgExecutables(Path dir) {
        return Files.exists(Paths.get(executablePath(dir, "initdb")))
                && Files.exists(Paths.get(executablePath(dir, "pg_ctl")));
    }

    private static String executablePath(Path dir, String name) {
        boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");
        return dir.resolve(win ? name + ".exe" : name).toString();
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void runProcess(List<String> command, String label) throws IOException, InterruptedException {
        Path tmpOut = Files.createTempFile("ai4j-pg-m2-cmd-", ".log");
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            pb.redirectOutput(tmpOut.toFile());
            Process process = pb.start();
            int exit = process.waitFor();
            if (exit != 0) {
                String out = new String(Files.readAllBytes(tmpOut), StandardCharsets.UTF_8);
                throw new IllegalStateException(label + " failed with exit " + exit + ":\n" + out);
            }
        } finally {
            try {
                Files.deleteIfExists(tmpOut);
            } catch (Exception ignored) {
                // On Windows, postgres.exe child may hold the log handle until stop.
            }
        }
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String a, String b) {
        String first = trimToNull(a);
        return first != null ? first : trimToNull(b);
    }
}
