package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Live PostgreSQL non-superuser {@code FORCE ROW LEVEL SECURITY} integration tests.
 *
 * <p>Resolves a PostgreSQL instance via:
 * <ol>
 *   <li>External connection environment variables: {@code AI4J_TEST_PG_URL},
 *       {@code AI4J_TEST_PG_USER} (admin), {@code AI4J_TEST_PG_PASSWORD}; or</li>
 *   <li>An isolated ephemeral local PostgreSQL cluster initialized with
 *       {@code initdb}/{@code pg_ctl} resolved from {@code AI4J_TEST_PG_BIN}
 *       (or system {@code PATH}).</li>
 * </ol>
 * When neither external PostgreSQL nor local PostgreSQL binaries are available,
 * tests skip transparently via {@link Assume#assumeTrue} rather than faking results.</p>
 */
public class PostgreSqlRlsIntegrationTest {

    private static final String APP_ROLE = "ai4j_rls_app";
    private static final String APP_PASSWORD = "ai4j_rls_app_pass";

    private static Path ephemeralDataDir;
    private static Path pgBinDir;
    private static boolean ownsEphemeralCluster;

    private static DataSource adminDataSource;
    private static DataSource appDataSource;
    private static String baseJdbcUrlForTests;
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
            skipReason = "Skipping live PostgreSQL FORCE RLS test: set AI4J_TEST_PG_URL or AI4J_TEST_PG_BIN "
                    + "(or put initdb/pg_ctl on PATH) to execute against PostgreSQL.";
            return;
        }

        ephemeralDataDir = Files.createTempDirectory("ai4j-pg-rls-test-");
        int port = findFreePort();
        Path logFile = ephemeralDataDir.resolve("postgres.log");

        // Initialize ephemeral localhost-only cluster (UTF8, trust auth on loopback only).
        runProcess(Arrays.asList(
                executablePath(pgBinDir, "initdb"),
                "-D", ephemeralDataDir.toString(),
                "-U", "postgres",
                "-A", "trust",
                "--encoding=UTF8",
                "--no-locale"
        ), "initdb");

        // Configure loopback-only port and fast ephemeral test fsync=off.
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
                // Best effort cluster shutdown.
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
                // Best effort temp cleanup.
            }
        }
    }

    private static void prepareSchemaAndNonSuperuserRole(String baseJdbcUrl,
                                                         String adminUser,
                                                         String adminPassword) throws SQLException {
        testSchema = "ai4j_rls_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection conn = adminDataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("DO $$ BEGIN "
                    + "IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + APP_ROLE + "') THEN "
                    + "CREATE ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASSWORD + "' NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE; "
                    + "ELSE "
                    + "ALTER ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASSWORD + "' NOSUPERUSER NOBYPASSRLS; "
                    + "END IF; END $$");
            st.execute("CREATE SCHEMA " + testSchema + " AUTHORIZATION " + APP_ROLE);
            st.execute("GRANT USAGE, CREATE ON SCHEMA " + testSchema + " TO " + APP_ROLE);
        }

        // Bind appDataSource to the isolated schema as the non-superuser NOBYPASSRLS role.
        // Because APP_ROLE owns the tables too, FORCE ROW LEVEL SECURITY is genuinely tested
        // (plain ENABLE RLS alone would be bypassed by a table owner!).
        baseJdbcUrlForTests = baseJdbcUrl;
        appDataSource = buildPgDataSource(baseJdbcUrl, APP_ROLE, APP_PASSWORD, testSchema);
        adminDataSource = buildPgDataSource(baseJdbcUrl, adminUser, adminPassword, testSchema);

        try (Connection conn = appDataSource.getConnection()) {
            Assert.assertEquals(HarnessSqlDialect.POSTGRESQL, HarnessSqlDialect.detect(conn));
            HarnessSqlDialect.POSTGRESQL.executeCoreSchemaDdl(conn);
            HarnessSqlDialect.POSTGRESQL.executeRlsPolicyDdl(conn);
        }
    }

    @Test
    public void allSevenTablesEnableAndForceRlsAndActivePartialIndexesExist() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        try (Connection conn = appDataSource.getConnection()) {
            // Confirm connection executes strictly as non-superuser NOBYPASSRLS.
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT current_user, current_setting('is_superuser'), rolsuper, rolbypassrls "
                            + "FROM pg_roles WHERE rolname = current_user");
                 ResultSet rs = ps.executeQuery()) {
                Assert.assertTrue(rs.next());
                Assert.assertEquals(APP_ROLE, rs.getString(1));
                Assert.assertEquals("off", rs.getString(2));
                Assert.assertFalse("app role must not be superuser", rs.getBoolean(3));
                Assert.assertFalse("app role must not have BYPASSRLS", rs.getBoolean(4));
            }

            // Confirm ENABLE + FORCE RLS on all 7 core tables.
            for (String table : HarnessSqlDialect.allCoreTableNames()) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT c.relrowsecurity, c.relforcerowsecurity "
                                + "FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
                                + "WHERE n.nspname = current_schema() AND c.relname = ?")) {
                    ps.setString(1, table);
                    try (ResultSet rs = ps.executeQuery()) {
                        Assert.assertTrue("table missing in PG: " + table, rs.next());
                        Assert.assertTrue("ENABLE RLS missing on " + table, rs.getBoolean(1));
                        Assert.assertTrue("FORCE RLS missing on " + table, rs.getBoolean(2));
                    }
                }
            }

            // Confirm tenant isolation policy exists for all 7 tables.
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM pg_policies WHERE schemaname = current_schema()");
                 ResultSet rs = ps.executeQuery()) {
                Assert.assertTrue(rs.next());
                Assert.assertEquals(7, rs.getInt(1));
            }

            // Confirm PG active partial indexes exist.
            Set<String> indexes = new LinkedHashSet<String>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT indexname FROM pg_indexes WHERE schemaname = current_schema()");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    indexes.add(rs.getString(1));
                }
            }
            Assert.assertTrue("missing idx_ai4j_harness_entities_active",
                    indexes.contains("idx_ai4j_harness_entities_active"));
            Assert.assertTrue("missing idx_ai4j_harness_leases_active",
                    indexes.contains("idx_ai4j_harness_leases_active"));
            Assert.assertTrue("missing idx_ai4j_harness_relations_from",
                    indexes.contains("idx_ai4j_harness_relations_from"));
            Assert.assertTrue("missing idx_ai4j_harness_relations_to",
                    indexes.contains("idx_ai4j_harness_relations_to"));
        }
    }

    @Test
    public void nonSuperuserRlsBlocksCrossTenantSelectUpdateDeleteAndInsertWithoutWhereTenantId() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        final String harnessId = "rls-neg-" + UUID.randomUUID().toString().substring(0, 8);
        JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(appDataSource)
                .harnessId(harnessId)
                .requireTenantContext(true)
                .autoInitializeSchema(false)
                .autoMigrateLegacyState(false)
                .build();
        try {
            HarnessCommandGateway gateway = new HarnessCommandGateway(store);

            // Seed Tenant A across all 7 tables.
            TenantContext.runWithTenant("tenant-a", new Runnable() {
                @Override
                public void run() {
                    gateway.createTask(HarnessTaskSpec.builder().taskId("task-a-1").title("Secret A1").build());
                    gateway.createTask(HarnessTaskSpec.builder().taskId("task-a-2").title("Secret A2").build());
                    gateway.addDependency("task-a-2", "task-a-1");
                    ExecutionRecord exeA = gateway.createExecution(HarnessExecutionSpec.builder()
                            .executionId("exe-a-1").taskId("task-a-1").build());
                    store.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                        @Override
                        public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                            ctx.upsertLease(LeaseRecord.builder()
                                    .leaseId("lease-a-1").executionId(exeA.getExecutionId())
                                    .workerId("worker-a").fencingToken(1L)
                                    .acquiredAtEpochMs(HarnessSupport.now())
                                    .expiresAtEpochMs(HarnessSupport.now() + 60_000L).build(),
                                    "task-a-1", null, "node-a", 1, Collections.singletonList("gpu"));
                            ctx.putBlob(HarnessBlobRecord.builder()
                                    .blobId("blob-a-1").sha256("sha-a").storageBackend("local")
                                    .storageKey("tenant-a/" + harnessId + "/sha-a").sizeBytes(42L)
                                    .createdAtEpochMs(HarnessSupport.now()).build());
                            ctx.upsertNode(FleetNodeRecord.builder()
                                    .nodeId("node-a").displayName("Edge A")
                                    .topology(FleetTopology.FLEET_EDGE).status(FleetNodeStatus.ACTIVE)
                                    .joinedAtEpochMs(HarnessSupport.now()).build());
                            return null;
                        }
                    });
                }
            });

            // Seed Tenant B across all 7 tables under the SAME harnessId.
            TenantContext.runWithTenant("tenant-b", new Runnable() {
                @Override
                public void run() {
                    gateway.createTask(HarnessTaskSpec.builder().taskId("task-b-1").title("Secret B1").build());
                    gateway.createTask(HarnessTaskSpec.builder().taskId("task-b-2").title("Secret B2").build());
                    gateway.addDependency("task-b-2", "task-b-1");
                    ExecutionRecord exeB = gateway.createExecution(HarnessExecutionSpec.builder()
                            .executionId("exe-b-1").taskId("task-b-1").build());
                    store.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                        @Override
                        public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                            ctx.upsertLease(LeaseRecord.builder()
                                    .leaseId("lease-b-1").executionId(exeB.getExecutionId())
                                    .workerId("worker-b").fencingToken(1L)
                                    .acquiredAtEpochMs(HarnessSupport.now())
                                    .expiresAtEpochMs(HarnessSupport.now() + 60_000L).build(),
                                    "task-b-1", null, "node-b", 1, Collections.singletonList("cpu"));
                            ctx.putBlob(HarnessBlobRecord.builder()
                                    .blobId("blob-b-1").sha256("sha-b").storageBackend("local")
                                    .storageKey("tenant-b/" + harnessId + "/sha-b").sizeBytes(99L)
                                    .createdAtEpochMs(HarnessSupport.now()).build());
                            ctx.upsertNode(FleetNodeRecord.builder()
                                    .nodeId("node-b").displayName("Edge B")
                                    .topology(FleetTopology.FLEET_EDGE).status(FleetNodeStatus.ACTIVE)
                                    .joinedAtEpochMs(HarnessSupport.now()).build());
                            return null;
                        }
                    });
                }
            });

            // NEGATIVE PROOF: Raw SQL under app.tenant_id = 'tenant-a' DELIBERATELY OMITTING WHERE tenant_id = ?
            try (Connection conn = appDataSource.getConnection()) {
                conn.setAutoCommit(false);
                try {
                    HarnessSqlDialect.POSTGRESQL.applyTenantContext(conn, "tenant-a");

                    // 1. SELECT without WHERE tenant_id across ALL 7 core tables sees ONLY tenant-a.
                    for (String table : HarnessSqlDialect.allCoreTableNames()) {
                        Set<String> seenTenants = new LinkedHashSet<String>();
                        try (PreparedStatement ps = conn.prepareStatement(
                                "SELECT tenant_id FROM " + table + " WHERE harness_id = ?")) {
                            ps.setString(1, harnessId);
                            try (ResultSet rs = ps.executeQuery()) {
                                while (rs.next()) {
                                    seenTenants.add(rs.getString(1));
                                }
                            }
                        }
                        Assert.assertEquals("RLS leak on SELECT from " + table,
                                Collections.singleton("tenant-a"), seenTenants);
                    }

                    // 2. UPDATE targeting tenant-b's entity_id without WHERE tenant_id must affect 0 rows.
                    try (PreparedStatement upd = conn.prepareStatement(
                            "UPDATE ai4j_harness_entities SET status = 'TAMPERED' "
                                    + "WHERE harness_id = ? AND entity_id = 'task-b-1'")) {
                        upd.setString(1, harnessId);
                        Assert.assertEquals("RLS must block cross-tenant UPDATE", 0, upd.executeUpdate());
                    }

                    // 3. DELETE targeting tenant-b's entity_id without WHERE tenant_id must affect 0 rows.
                    try (PreparedStatement del = conn.prepareStatement(
                            "DELETE FROM ai4j_harness_entities "
                                    + "WHERE harness_id = ? AND entity_id = 'task-b-1'")) {
                        del.setString(1, harnessId);
                        Assert.assertEquals("RLS must block cross-tenant DELETE", 0, del.executeUpdate());
                    }

                    // 4. INSERT forging tenant_id = 'tenant-b' inside tenant-a tx must be rejected by WITH CHECK (42501).
                    try (PreparedStatement ins = conn.prepareStatement(
                            "INSERT INTO ai4j_harness_entities "
                                    + "(tenant_id, harness_id, entity_type, entity_id, entity_version, status, updated_at, payload_json) "
                                    + "VALUES ('tenant-b', ?, 'TASK', 'forged-task', 1, 'PLANNED', 1, CAST('{}' AS jsonb))")) {
                        ins.setString(1, harnessId);
                        ins.executeUpdate();
                        Assert.fail("PG RLS WITH CHECK must reject cross-tenant INSERT");
                    } catch (SQLException expected) {
                        Assert.assertEquals("expected PostgreSQL insufficient_privilege / RLS violation (42501)",
                                "42501", expected.getSQLState());
                    }
                } finally {
                    conn.rollback();
                }
            }

            // Confirm Tenant B's data remained completely intact.
            TenantContext.runWithTenant("tenant-b", new Runnable() {
                @Override
                public void run() {
                    TaskRecord b1 = gateway.getTask("task-b-1");
                    Assert.assertNotNull(b1);
                    Assert.assertEquals("Secret B1", b1.getTitle());
                    Assert.assertEquals(TaskStatus.PLANNED, b1.getStatus());
                }
            });
        } finally {
            store.close();
        }
    }

    @Test
    public void unsetTenantContextFailsClosedInApplicationAndRawPostgresqlRls() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        final String harnessId = "rls-fc-" + UUID.randomUUID().toString().substring(0, 8);
        JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(appDataSource)
                .harnessId(harnessId)
                .requireTenantContext(true)
                .autoInitializeSchema(false)
                .autoMigrateLegacyState(false)
                .build();
        try {
            HarnessCommandGateway gateway = new HarnessCommandGateway(store);
            TenantContext.runWithTenant("tenant-fc", new Runnable() {
                @Override
                public void run() {
                    gateway.createTask(HarnessTaskSpec.builder().taskId("task-fc").title("Fail-closed").build());
                }
            });

            // Application layer fails closed when TenantContext is unbound.
            try {
                gateway.getTask("task-fc");
                Assert.fail("unbound TenantContext must throw TENANT_REQUIRED");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(TenantContext.ERROR_TENANT_REQUIRED, expected.getErrorCode());
            }

            // Database layer ALSO fails closed when raw SQL omits SET LOCAL app.tenant_id.
            try (Connection conn = appDataSource.getConnection()) {
                conn.setAutoCommit(false);
                try {
                    try (PreparedStatement sel = conn.prepareStatement(
                            "SELECT COUNT(*) FROM ai4j_harness_entities WHERE harness_id = ?")) {
                        sel.setString(1, harnessId);
                        try (ResultSet rs = sel.executeQuery()) {
                            Assert.assertTrue(rs.next());
                            Assert.assertEquals("raw SQL without app.tenant_id must see 0 rows", 0, rs.getInt(1));
                        }
                    }
                    try (PreparedStatement ins = conn.prepareStatement(
                            "INSERT INTO ai4j_harness_entities "
                                    + "(tenant_id, harness_id, entity_type, entity_id, entity_version, status, updated_at, payload_json) "
                                    + "VALUES ('tenant-fc', ?, 'TASK', 'unset-insert', 1, 'PLANNED', 1, CAST('{}' AS jsonb))")) {
                        ins.setString(1, harnessId);
                        ins.executeUpdate();
                        Assert.fail("raw INSERT without app.tenant_id must be rejected by RLS");
                    } catch (SQLException expected) {
                        Assert.assertEquals("42501", expected.getSQLState());
                    }
                } finally {
                    conn.rollback();
                }
            }
        } finally {
            store.close();
        }
    }

    @Test
    public void postgresqlLegacyStateMigratesLosslesslyIntoJsonbAndIsIdempotent() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        final String harnessId = "pg-legacy-" + UUID.randomUUID().toString().substring(0, 8);
        HarnessState legacy = HarnessState.empty(harnessId);
        legacy.setVersion(5L);
        legacy.setUpdatedAtEpochMs(1700000200000L);
        legacy.getWorks().put("w-pg", WorkRecord.builder()
                .workId("w-pg").title("PG Work").status(WorkStatus.ACTIVE).version(1L)
                .createdAtEpochMs(1700000000000L).updatedAtEpochMs(1700000000000L).build());
        legacy.getTasks().put("t-pg-1", TaskRecord.builder()
                .taskId("t-pg-1").workId("w-pg").title("PG Legacy Task").status(TaskStatus.ACTIVE)
                .version(2L).createdAtEpochMs(1700000000000L).updatedAtEpochMs(1700000100000L).build());
        legacy.getDecisions().put("d-pg-1", DecisionRecord.builder()
                .decisionId("d-pg-1").taskId("t-pg-1").question("Use JSONB?").chosenOption("Yes")
                .status(DecisionStatus.ACCEPTED).version(1L).createdAtEpochMs(1700000001000L).build());
        legacy.getFacts().put("f-pg-1", FactRecord.builder()
                .factId("f-pg-1").taskId("t-pg-1").statement("JSONB verified")
                .valid(true).version(1L).createdAtEpochMs(1700000002000L).build());
        legacy.getRelations().put("r-pg-1", RelationRecord.builder()
                .relationId("r-pg-1").type(RelationType.SUPPORTS)
                .fromKind(EntityKind.DECISION).fromId("d-pg-1")
                .toKind(EntityKind.FACT).toId("f-pg-1")
                .createdAtEpochMs(1700000003000L).build());
        legacy.getEvents().add(HarnessEventRecord.builder()
                .seq(1L).eventId("evt-pg-1").harnessId(harnessId)
                .entityType("TASK").entityId("t-pg-1").eventType("task.created")
                .entityVersion(1L).writerEpoch(3L).actor("human:owner")
                .timestampEpochMs(1700000000000L).payloadJson("{\"title\":\"PG Legacy Task\"}").build());

        String legacyJson = HarnessJson.toJson(legacy);
        try (Connection conn = appDataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS ai4j_harness_state ("
                    + "harness_id VARCHAR(255) PRIMARY KEY, "
                    + "version BIGINT NOT NULL, "
                    + "state_json TEXT NOT NULL, "
                    + "updated_at BIGINT NOT NULL)");
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO ai4j_harness_state (harness_id, version, state_json, updated_at) "
                            + "VALUES (?, ?, ?, ?) ON CONFLICT (harness_id) DO NOTHING")) {
                ps.setString(1, harnessId);
                ps.setLong(2, 5L);
                ps.setString(3, legacyJson);
                ps.setLong(4, 1700000200000L);
                ps.executeUpdate();
            }
        }

        try (TenantContext.Scope ignored = TenantContext.open("tenant-mig-pg")) {
            JdbcHarnessStore store = JdbcHarnessStore.builder()
                    .dataSource(appDataSource)
                    .harnessId(harnessId)
                    .requireTenantContext(true)
                    .autoInitializeSchema(false)
                    .autoMigrateLegacyState(true)
                    .legacyMigrationTargetTenantId("tenant-mig-pg")
                    .build();
            try {
                HarnessCommandGateway gw = new HarnessCommandGateway(store);
                Assert.assertEquals("PG Legacy Task", gw.getTask("t-pg-1").getTitle());
                Assert.assertEquals(1, gw.listDecisionsInScope(null).size());
                Assert.assertEquals(1, gw.listFactsInScope(null).size());
                Assert.assertEquals(1, gw.listRelations().size());
                Assert.assertNotNull(store.getEntity(HarnessEntityIndex.TYPE_WORK, "w-pg"));
                Assert.assertEquals(1, store.listEventsSince(0L, 20).size());

                // Idempotent re-run reports alreadyMigrated=true.
                LegacyStateMigrator.MigrationReport second = store.migrateLegacyState();
                Assert.assertTrue(second.isAlreadyMigrated());
                Assert.assertFalse(second.isMigrated());
                Assert.assertEquals(1, store.listEventsSince(0L, 20).size());
            } finally {
                store.close();
            }
        }

        // F-01 negative check on live PG: second tenant opening same harnessId MUST see 0 legacy rows
        // and explicit migrateLegacyState() MUST fail closed with TENANT_MISMATCH.
        JdbcHarnessStore secondTenantStore = JdbcHarnessStore.builder()
                .dataSource(appDataSource)
                .tenantId("tenant-second-pg")
                .harnessId(harnessId)
                .autoInitializeSchema(false)
                .autoMigrateLegacyState(true)
                .legacyMigrationTargetTenantId("tenant-mig-pg")
                .build();
        try {
            HarnessCommandGateway gw2 = new HarnessCommandGateway(secondTenantStore);
            Assert.assertEquals(0, gw2.listTasks().size());
            Assert.assertEquals(0, gw2.listDecisionsInScope(null).size());
            Assert.assertEquals(0, gw2.listFactsInScope(null).size());
            Assert.assertEquals(0, gw2.listRelations().size());
            Assert.assertEquals(0, secondTenantStore.listEventsSince(0L, 20).size());
            try {
                secondTenantStore.migrateLegacyState();
                Assert.fail("second tenant must not be allowed to migrate legacy backup");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(TenantContext.ERROR_TENANT_MISMATCH, expected.getErrorCode());
            }
        } finally {
            secondTenantStore.close();
        }
    }

    @Test
    public void preExistingTablesWithoutRlsFailClosedOrReceiveForceRlsAtomicallyOnStartup() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        String freshSchema = "ai4j_rls_pre_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        try (Connection adminConn = adminDataSource.getConnection(); Statement st = adminConn.createStatement()) {
            st.execute("CREATE SCHEMA " + freshSchema + " AUTHORIZATION " + APP_ROLE);
            st.execute("GRANT USAGE, CREATE ON SCHEMA " + freshSchema + " TO " + APP_ROLE);
        }
        try {
            DataSource freshAppDs = buildPgDataSource(baseJdbcUrlForTests, APP_ROLE, APP_PASSWORD, freshSchema);

            // Pre-create all 7 tables WITHOUT applying RLS policies (simulates partial init or operator pre-DDL).
            try (Connection conn = freshAppDs.getConnection()) {
                HarnessSqlDialect.POSTGRESQL.executeCoreSchemaDdl(conn);
                Assert.assertTrue(HarnessSqlDialect.POSTGRESQL.allCoreTablesExist(conn));
                Assert.assertFalse("RLS must not be active yet",
                        HarnessSqlDialect.POSTGRESQL.allRlsPoliciesEnforced(conn));
                // N-02 check: legacy table check must be scoped strictly to current_schema().
                Assert.assertFalse("fresh schema must not detect legacy table from another schema",
                        HarnessSqlDialect.POSTGRESQL.legacyStateTableExists(conn));
            }

            // autoInitializeSchema=false MUST fail closed when RLS is missing on pre-existing PG tables.
            try {
                JdbcHarnessStore.builder()
                        .dataSource(freshAppDs)
                        .harnessId("pre-rls-fc")
                        .requireTenantContext(true)
                        .autoInitializeSchema(false)
                        .autoMigrateLegacyState(false)
                        .build();
                Assert.fail("PostgreSQL store with autoInitializeSchema=false must fail closed when RLS is missing");
            } catch (HarnessStoreException expected) {
                Assert.assertTrue(expected.getMessage().contains("FORCE ROW LEVEL SECURITY"));
            }

            // autoInitializeSchema=true MUST detect missing RLS even when all 7 tables exist and enforce FORCE RLS.
            JdbcHarnessStore store = JdbcHarnessStore.builder()
                    .dataSource(freshAppDs)
                    .harnessId("pre-rls-auto")
                    .requireTenantContext(true)
                    .autoInitializeSchema(true)
                    .autoMigrateLegacyState(false)
                    .build();
            try {
                try (Connection conn = freshAppDs.getConnection()) {
                    Assert.assertTrue("autoInitializeSchema=true must enforce ENABLE+FORCE RLS and all 7 policies",
                            HarnessSqlDialect.POSTGRESQL.allRlsPoliciesEnforced(conn));
                }
                HarnessCommandGateway gw = new HarnessCommandGateway(store);
                TenantContext.runWithTenant("tenant-pre-a", new Runnable() {
                    @Override
                    public void run() {
                        gw.createTask(HarnessTaskSpec.builder().taskId("t-pre-a").title("Pre A").build());
                    }
                });
                TenantContext.runWithTenant("tenant-pre-b", new Runnable() {
                    @Override
                    public void run() {
                        gw.createTask(HarnessTaskSpec.builder().taskId("t-pre-b").title("Pre B").build());
                    }
                });
                // Verify raw SQL without WHERE tenant_id sees only tenant-pre-a.
                try (Connection conn = freshAppDs.getConnection()) {
                    conn.setAutoCommit(false);
                    try {
                        HarnessSqlDialect.POSTGRESQL.applyTenantContext(conn, "tenant-pre-a");
                        try (PreparedStatement ps = conn.prepareStatement(
                                "SELECT entity_id FROM ai4j_harness_entities WHERE harness_id = 'pre-rls-auto'");
                             ResultSet rs = ps.executeQuery()) {
                            List<String> ids = new ArrayList<String>();
                            while (rs.next()) {
                                ids.add(rs.getString(1));
                            }
                            Assert.assertEquals(Collections.singletonList("t-pre-a"), ids);
                        }
                    } finally {
                        conn.rollback();
                    }
                }
            } finally {
                store.close();
            }
        } finally {
            try (Connection adminConn = adminDataSource.getConnection(); Statement st = adminConn.createStatement()) {
                st.execute("DROP SCHEMA IF EXISTS " + freshSchema + " CASCADE");
            } catch (Exception ignored) {
                // Best effort schema cleanup.
            }
        }
    }

    @Test
    public void concurrentPostgresqlUpdateInWriteTransactionAndAppendEventDoNotDeadlock() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        final String harnessId = "pg-conc-" + UUID.randomUUID().toString().substring(0, 8);
        final JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(appDataSource)
                .harnessId(harnessId)
                .requireTenantContext(true)
                .autoInitializeSchema(false)
                .autoMigrateLegacyState(false)
                .build();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            final HarnessCommandGateway gateway = new HarnessCommandGateway(store);
            TenantContext.runWithTenant("tenant-conc-pg", new Runnable() {
                @Override
                public void run() {
                    gateway.createTask(HarnessTaskSpec.builder().taskId("task-pg-conc").title("PG Init").build());
                }
            });

            final int iterations = 15;
            final CountDownLatch startGate = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<Future<?>>();

            futures.add(pool.submit(new Runnable() {
                @Override
                public void run() {
                    awaitLatch(startGate);
                    TenantContext.runWithTenant("tenant-conc-pg", new Runnable() {
                        @Override
                        public void run() {
                            for (int i = 0; i < iterations; i++) {
                                final int idx = i;
                                store.update(new HarnessStateMutation() {
                                    @Override
                                    public HarnessState apply(HarnessState state) {
                                        TaskRecord t = state.getTasks().get("task-pg-conc");
                                        if (t != null) {
                                            t.setGoal("pg-compat-" + idx);
                                        }
                                        return state;
                                    }
                                });
                            }
                        }
                    });
                }
            }));

            futures.add(pool.submit(new Runnable() {
                @Override
                public void run() {
                    awaitLatch(startGate);
                    TenantContext.runWithTenant("tenant-conc-pg", new Runnable() {
                        @Override
                        public void run() {
                            for (int i = 0; i < iterations; i++) {
                                gateway.updateTask("task-pg-conc", "pg-inc-" + i, null, null, null);
                            }
                        }
                    });
                }
            }));

            futures.add(pool.submit(new Runnable() {
                @Override
                public void run() {
                    awaitLatch(startGate);
                    TenantContext.runWithTenant("tenant-conc-pg", new Runnable() {
                        @Override
                        public void run() {
                            for (int i = 0; i < iterations; i++) {
                                MutationReceipt receipt = store.appendEventAndProject(HarnessEventRecord.builder()
                                        .entityType(HarnessEntityIndex.TYPE_TASK)
                                        .entityId("task-pg-conc")
                                        .eventType("task.note")
                                        .payloadJson("{\"plan\":\"pg-evt-" + i + "\"}")
                                        .build());
                                Assert.assertEquals(MutationReceipt.Outcome.APPLIED, receipt.getOutcome());
                            }
                        }
                    });
                }
            }));

            startGate.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }

            TenantContext.runWithTenant("tenant-conc-pg", new Runnable() {
                @Override
                public void run() {
                    Assert.assertNotNull(gateway.getTask("task-pg-conc"));
                    Assert.assertTrue(store.listEventsSince(0L, 100).size() >= iterations * 2);
                }
            });
        } finally {
            pool.shutdownNow();
            store.close();
        }
    }

    @Test
    public void postgresSkipLockedConcurrentClaimZeroDoubleClaimsAndJsonbTagIsolation() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        String harnessId = "pg-sched-" + UUID.randomUUID().toString().substring(0, 8);
        final JdbcHarnessStore store = JdbcHarnessStore.multiTenant(appDataSource, harnessId);
        final HarnessCommandGateway gateway = new HarnessCommandGateway(store);
        final String tenantA = "tenant-pg-sched-a";
        final String tenantB = "tenant-pg-sched-b";

        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            // Seed 12 READY tasks in Tenant A (10 GPU+linux, 2 cpu-only) and 4 in Tenant B
            TenantContext.runWithTenant(tenantA, new Runnable() {
                @Override
                public void run() {
                    HarnessActor human = HarnessActor.human("pg-ops");
                    for (int i = 1; i <= 10; i++) {
                        gateway.createTask(HarnessTaskSpec.builder()
                                .taskId("pg-gpu-" + i)
                                .scopeKey("prod")
                                .title("PG GPU " + i)
                                .priority(i * 5)
                                .requiredTags(Arrays.asList("gpu", "linux"))
                                .build(), human);
                        gateway.createExecution(HarnessExecutionSpec.builder()
                                .executionId("pg-exe-gpu-" + i)
                                .taskId("pg-gpu-" + i)
                                .build(), human);
                    }
                    for (int i = 1; i <= 2; i++) {
                        gateway.createTask(HarnessTaskSpec.builder()
                                .taskId("pg-tpu-" + i)
                                .scopeKey("prod")
                                .title("PG TPU " + i)
                                .priority(999)
                                .requiredTags(Collections.singletonList("tpu"))
                                .build(), human);
                        gateway.createExecution(HarnessExecutionSpec.builder()
                                .executionId("pg-exe-tpu-" + i)
                                .taskId("pg-tpu-" + i)
                                .build(), human);
                    }
                }
            });
            TenantContext.runWithTenant(tenantB, new Runnable() {
                @Override
                public void run() {
                    HarnessActor human = HarnessActor.human("pg-ops-b");
                    for (int i = 1; i <= 4; i++) {
                        gateway.createTask(HarnessTaskSpec.builder()
                                .taskId("pg-b-" + i)
                                .scopeKey("prod")
                                .title("Tenant B " + i)
                                .priority(500)
                                .requiredTags(Arrays.asList("gpu", "linux"))
                                .build(), human);
                        gateway.createExecution(HarnessExecutionSpec.builder()
                                .executionId("pg-exe-b-" + i)
                                .taskId("pg-b-" + i)
                                .build(), human);
                    }
                }
            });

            // 16 threads race on Tenant A using PG native FOR UPDATE SKIP LOCKED + JSONB @>
            final int workers = 16;
            final CountDownLatch ready = new CountDownLatch(workers);
            final CountDownLatch start = new CountDownLatch(1);
            List<Future<ExecutionRecord>> futures = new ArrayList<Future<ExecutionRecord>>();
            for (int w = 0; w < workers; w++) {
                final String workerId = "pg-worker-" + w;
                futures.add(pool.submit(new java.util.concurrent.Callable<ExecutionRecord>() {
                    @Override
                    public ExecutionRecord call() {
                        ready.countDown();
                        awaitLatch(start);
                        return TenantContext.callWithTenant(tenantA, new TenantContext.TenantAction<ExecutionRecord>() {
                            @Override
                            public ExecutionRecord run() {
                                return gateway.claimNextExecution(LeaseClaimRequest.builder()
                                        .workerId(workerId)
                                        .nodeId("pg-node-1")
                                        .scopeKey("prod")
                                        .workerTags(Arrays.asList("gpu", "linux", "nvme"))
                                        .leaseDurationMillis(30_000L)
                                        .build());
                            }
                        });
                    }
                }));
            }
            awaitLatch(ready);
            start.countDown();

            Set<String> claimed = new LinkedHashSet<String>();
            for (Future<ExecutionRecord> future : futures) {
                ExecutionRecord rec = future.get(30, TimeUnit.SECONDS);
                if (rec != null) {
                    Assert.assertTrue("PostgreSQL SKIP LOCKED double-claimed " + rec.getExecutionId(),
                            claimed.add(rec.getExecutionId()));
                    Assert.assertTrue("unexpected execution claimed: " + rec.getExecutionId(),
                            rec.getExecutionId().startsWith("pg-exe-gpu-"));
                    Assert.assertEquals(1L, rec.getFencingToken());
                }
            }
            Assert.assertEquals("all 10 GPU tasks in tenant A should be claimed exactly once", 10, claimed.size());

            // Tenant B's 4 tasks must still be completely untouched under FORCE RLS
            TenantContext.runWithTenant(tenantB, new Runnable() {
                @Override
                public void run() {
                    int claimedB = 0;
                    while (true) {
                        ExecutionRecord r = gateway.claimNextExecution(LeaseClaimRequest.builder()
                                .workerId("pg-worker-b")
                                .scopeKey("prod")
                                .workerTags(Arrays.asList("gpu", "linux"))
                                .leaseDurationMillis(30_000L)
                                .build());
                        if (r == null) {
                            break;
                        }
                        claimedB++;
                    }
                    Assert.assertEquals(4, claimedB);
                }
            });
        } finally {
            pool.shutdownNow();
            store.close();
        }
    }

    @Test
    public void postgresLightweightHeartbeatWritesZeroEventsAndReclaimsOrphans() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        final String harnessId = "pg-hb-" + UUID.randomUUID().toString().substring(0, 8);
        final String tenant = "tenant-pg-hb";
        final JdbcHarnessStore store = JdbcHarnessStore.forTenant(appDataSource, tenant, harnessId);
        try {
            HarnessCommandGateway gateway = new HarnessCommandGateway(store);
            HarnessActor human = HarnessActor.human("pg-hb-ops");

            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("pg-hb-task").title("PG Heartbeat Task").build(), human);
            gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("pg-hb-exe").taskId("pg-hb-task").build(), human);

            ExecutionRecord claimed = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("pg-hb-worker-1")
                    .leaseDurationMillis(5_000L)
                    .build());
            Assert.assertNotNull(claimed);

            long[] beforeCounts = queryPgEventCountAndHeadVersion(tenant, harnessId);
            LeaseRecord beforeLease = store.getLease(claimed.getLeaseId());

            Thread.sleep(20L);
            LeaseHeartbeatResult hb = gateway.heartbeatLease(
                    claimed.getExecutionId(), claimed.getLeaseId(),
                    claimed.getFencingToken(), "pg-hb-worker-1", 60_000L);
            Assert.assertTrue(hb.getExpiresAtEpochMs() > beforeLease.getExpiresAtEpochMs());

            long[] afterCounts = queryPgEventCountAndHeadVersion(tenant, harnessId);
            Assert.assertEquals("PG heartbeat must write 0 rows to ai4j_harness_events",
                    beforeCounts[0], afterCounts[0]);
            Assert.assertEquals("PG heartbeat must not touch ai4j_harness_heads.state_version",
                    beforeCounts[1], afterCounts[1]);

            // Shorten lease via heartbeat and let it expire, then verify EPOCH_FENCED + orphan reclaim
            gateway.heartbeatLease(claimed.getExecutionId(), claimed.getLeaseId(),
                    claimed.getFencingToken(), "pg-hb-worker-1", 100L);
            Thread.sleep(220L);
            try {
                gateway.heartbeatLease(claimed.getExecutionId(), claimed.getLeaseId(),
                        claimed.getFencingToken(), "pg-hb-worker-1", 30_000L);
                Assert.fail("expired PG lease heartbeat must throw EPOCH_FENCED");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, expected.getErrorCode());
            }

            LeaseReclaimResult reclaimed = gateway.reclaimExpiredLeases(true, 10);
            Assert.assertEquals(1, reclaimed.getReclaimedCount());
            Assert.assertEquals(1, reclaimed.getRequeuedCount());

            ExecutionRecord reclaimedExec = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("pg-hb-worker-2")
                    .leaseDurationMillis(30_000L)
                    .build());
            Assert.assertNotNull(reclaimedExec);
            Assert.assertTrue(reclaimedExec.getFencingToken() > claimed.getFencingToken());
        } finally {
            store.close();
        }
    }

    @Test
    public void postgresFileToJdbcMigrationRoundTripWithForceRls() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        Path workspace = Files.createTempDirectory("ai4j-pg-mig-src-");
        String harnessId = "pg-mig-" + UUID.randomUUID().toString().substring(0, 8);
        try {
            FileHarnessStore localStore = new FileHarnessStore(FileHarnessConfig.builder()
                    .directory(workspace.resolve(".ai4j").resolve("harness"))
                    .harnessId(harnessId)
                    .build());
            try {
                HarnessCommandGateway localGw = new HarnessCommandGateway(localStore);
                HarnessActor human = HarnessActor.human("pg-mig-user");
                WorkRecord w = localGw.createWork("pg-mig-work", "s1", "PG Work", "Move to PG",
                        HarnessBudgetPolicy.builder().maxTokens(2000L).build(), null, human);
                TaskRecord t = localGw.createTask(HarnessTaskSpec.builder()
                        .taskId("pg-mig-task").scopeKey("s1").title("PG Migrated Task").priority(7).build(), human);
                localGw.attachTaskToWork(w.getWorkId(), t.getTaskId(), human);
                localGw.createExecution(HarnessExecutionSpec.builder()
                        .executionId("pg-mig-exe").taskId(t.getTaskId()).build(), human);
            } finally {
                localStore.close();
            }

            // Migrate directly into live PG 15 as non-superuser NOBYPASSRLS role under FORCE RLS
            FileToJdbcHarnessMigrator.MigrationReport report = FileToJdbcHarnessMigrator.migrate(
                    workspace, appDataSource, HarnessSqlDialect.POSTGRESQL, "tenant-pg-mig", null, false, true);
            Assert.assertTrue("PG migration verification errors: " + report.getVerificationErrors(),
                    report.isVerified());
            Assert.assertTrue(report.isMigrated());
            Assert.assertEquals("POSTGRESQL", report.getDialect());
            Assert.assertEquals(1, report.getEnqueuedReadySlots());

            // Second run must be idempotent no-op
            FileToJdbcHarnessMigrator.MigrationReport second = FileToJdbcHarnessMigrator.migrate(
                    workspace, appDataSource, HarnessSqlDialect.POSTGRESQL, "tenant-pg-mig", null, false, true);
            Assert.assertTrue(second.isVerified());
            Assert.assertTrue(second.isAlreadyMigrated());
            Assert.assertEquals(0, second.getInsertedEntities());

            // Different tenant under FORCE RLS sees ZERO migrated records
            JdbcHarnessStore otherTenantStore = JdbcHarnessStore.forTenant(appDataSource, "tenant-pg-other", harnessId);
            try {
                Assert.assertTrue(otherTenantStore.load().getTasks().isEmpty());
            } finally {
                otherTenantStore.close();
            }
        } finally {
            Files.walk(workspace)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                            // Best effort cleanup.
                        }
                    });
        }
    }

    private static long[] queryPgEventCountAndHeadVersion(final String tenantId, final String harnessId) {
        return TenantContext.executeInTransaction(appDataSource, HarnessSqlDialect.POSTGRESQL, tenantId, true,
                "failed to query PG event count and head version",
                new TenantContext.TenantConnectionAction<long[]>() {
                    @Override
                    public long[] run(Connection conn, String effectiveTenant) throws SQLException {
                        long events = 0L;
                        try (PreparedStatement ps = conn.prepareStatement(
                                "SELECT COUNT(*) FROM ai4j_harness_events WHERE tenant_id = ? AND harness_id = ?")) {
                            ps.setString(1, effectiveTenant);
                            ps.setString(2, harnessId);
                            try (ResultSet rs = ps.executeQuery()) {
                                if (rs.next()) {
                                    events = rs.getLong(1);
                                }
                            }
                        }
                        long stateVer = 0L;
                        try (PreparedStatement ps = conn.prepareStatement(
                                "SELECT state_version FROM ai4j_harness_heads WHERE tenant_id = ? AND harness_id = ?")) {
                            ps.setString(1, effectiveTenant);
                            ps.setString(2, harnessId);
                            try (ResultSet rs = ps.executeQuery()) {
                                if (rs.next()) {
                                    stateVer = rs.getLong(1);
                                }
                            }
                        }
                        return new long[]{events, stateVer};
                    }
                });
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("timed out waiting for start latch");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    // ---- Infrastructure helpers ----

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
        if (envBin != null) {
            Path candidate = Paths.get(envBin);
            if (hasPgBinaries(candidate)) {
                return candidate;
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String segment : pathEnv.split(File.pathSeparator)) {
                String trimmed = trimToNull(segment);
                if (trimmed != null) {
                    Path candidate = Paths.get(trimmed);
                    if (hasPgBinaries(candidate)) {
                        return candidate;
                    }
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
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        return dir.resolve(windows ? name + ".exe" : name).toString();
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    private static void runProcess(List<String> command, String label) throws IOException, InterruptedException {
        Path tmpOut = Files.createTempFile("ai4j-pg-cmd-", ".log");
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            pb.redirectOutput(tmpOut.toFile());
            Process process = pb.start();
            int exit = process.waitFor();
            if (exit != 0) {
                String out = new String(Files.readAllBytes(tmpOut), StandardCharsets.UTF_8);
                throw new IOException(label + " failed (exit=" + exit + "):\n" + out);
            }
        } finally {
            try {
                Files.deleteIfExists(tmpOut);
            } catch (Exception ignored) {
                // On Windows, a background child may still hold the file handle; ignore.
            }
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
        String p = trimToNull(primary);
        return p == null ? fallback : p;
    }
}
