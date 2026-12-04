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
