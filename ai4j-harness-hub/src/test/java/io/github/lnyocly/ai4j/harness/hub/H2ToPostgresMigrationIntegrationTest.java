package io.github.lnyocly.ai4j.harness.hub;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.lnyocly.ai4j.harness.EntityKind;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessBlobRecord;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessRelationSpec;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.RelationType;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.WatermarkRecord;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.harness.peer.PeerInboxQuery;
import io.github.lnyocly.ai4j.harness.peer.PeerSendRequest;
import io.github.lnyocly.ai4j.plugin.auth.directory.DirectoryMemberRecord;
import io.github.lnyocly.ai4j.plugin.auth.directory.DirectoryMemberStatus;
import io.github.lnyocly.ai4j.plugin.auth.directory.JdbcDirectoryCacheStore;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URL;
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
import java.util.Map;
import java.util.UUID;

/**
 * Live PostgreSQL 15+ integration test verifying:
 * <ol>
 *   <li>Populating all 13 Harness JDBC tables in a single-file H2 database across two tenants</li>
 *   <li>Dry-run and real transactional migration into a non-superuser {@code NOBYPASSRLS} PostgreSQL schema
 *       enforcing {@code FORCE ROW LEVEL SECURITY}</li>
 *   <li>Idempotent re-execution of migration without duplicates or errors</li>
 *   <li>Strict PostgreSQL {@code FORCE RLS} cross-tenant isolation on migrated data</li>
 *   <li>Booting {@code ai4j-harness-hub} directly on the migrated PostgreSQL database and verifying
 *       {@code /actuator/health/readiness} and tenant-scoped {@code /api/public/harness/board}</li>
 * </ol>
 */
public class H2ToPostgresMigrationIntegrationTest {

    private static final String APP_ROLE = "ai4j_hub_mig_app";
    private static final String APP_PASS = "ai4j_hub_mig_pass";

    private static Path ephemeralPgDir;
    private static Path pgBinDir;
    private static boolean ownsCluster;
    private static String pgJdbcUrlWithSchema;
    private static String testSchema;
    private static DataSource adminDs;
    private static DataSource appPgDs;
    private static String skipReason;

    @BeforeClass
    public static void setUpPostgres() throws Exception {
        String externalUrl = trimToNull(System.getenv("AI4J_TEST_PG_URL"));
        if (externalUrl != null) {
            String adminUser = firstNonBlank(System.getenv("AI4J_TEST_PG_USER"), "postgres");
            String adminPass = System.getenv("AI4J_TEST_PG_PASSWORD");
            adminDs = buildPgDataSource(externalUrl, adminUser, adminPass, null);
            prepareSchemaAndAppRole(externalUrl, adminUser, adminPass);
            return;
        }

        pgBinDir = resolvePgBinDir();
        if (pgBinDir == null) {
            skipReason = "Skipping live PostgreSQL H2->PG migration test: set AI4J_TEST_PG_BIN or AI4J_TEST_PG_URL.";
            return;
        }

        ephemeralPgDir = Files.createTempDirectory("ai4j-hub-pg-mig-");
        int port = findFreePort();
        Path logFile = ephemeralPgDir.resolve("postgres.log");

        runProcess(Arrays.asList(
                executablePath(pgBinDir, "initdb"),
                "-D", ephemeralPgDir.toString(),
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
                + "max_connections = 50\n";
        Files.write(ephemeralPgDir.resolve("postgresql.auto.conf"),
                confAppend.getBytes(StandardCharsets.UTF_8));

        runProcess(Arrays.asList(
                executablePath(pgBinDir, "pg_ctl"),
                "-D", ephemeralPgDir.toString(),
                "-l", logFile.toString(),
                "-w", "-t", "30", "start"
        ), "pg_ctl start");
        ownsCluster = true;

        String jdbcUrl = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        adminDs = buildPgDataSource(jdbcUrl, "postgres", "", null);
        prepareSchemaAndAppRole(jdbcUrl, "postgres", "");
    }

    @AfterClass
    public static void tearDownPostgres() {
        if (adminDs != null && testSchema != null && !ownsCluster) {
            try (Connection conn = adminDs.getConnection(); Statement st = conn.createStatement()) {
                st.execute("DROP SCHEMA IF EXISTS " + testSchema + " CASCADE");
            } catch (Exception ignored) {
                // Best effort cleanup.
            }
        }
        if (ownsCluster && pgBinDir != null && ephemeralPgDir != null) {
            try {
                runProcess(Arrays.asList(
                        executablePath(pgBinDir, "pg_ctl"),
                        "-D", ephemeralPgDir.toString(),
                        "-m", "immediate", "-w", "stop"
                ), "pg_ctl stop");
            } catch (Exception ignored) {
                // Best effort shutdown.
            }
        }
        deleteRecursively(ephemeralPgDir);
    }

    private static void prepareSchemaAndAppRole(String baseJdbcUrl,
                                                String adminUser,
                                                String adminPass) throws SQLException {
        testSchema = "ai4j_hub_mig_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        try (Connection conn = adminDs.getConnection(); Statement st = conn.createStatement()) {
            st.execute("DO $$ BEGIN "
                    + "IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + APP_ROLE + "') THEN "
                    + "CREATE ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASS + "' NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE; "
                    + "ELSE "
                    + "ALTER ROLE " + APP_ROLE + " LOGIN PASSWORD '" + APP_PASS + "' NOSUPERUSER NOBYPASSRLS; "
                    + "END IF; END $$");
            st.execute("CREATE SCHEMA " + testSchema + " AUTHORIZATION " + APP_ROLE);
            st.execute("GRANT USAGE, CREATE ON SCHEMA " + testSchema + " TO " + APP_ROLE);
        }
        String sep = baseJdbcUrl.contains("?") ? "&" : "?";
        pgJdbcUrlWithSchema = baseJdbcUrl + sep + "currentSchema=" + testSchema;
        appPgDs = buildPgDataSource(baseJdbcUrl, APP_ROLE, APP_PASS, testSchema);
        adminDs = buildPgDataSource(baseJdbcUrl, adminUser, adminPass, testSchema);
    }

    @Test
    public void full13TableH2ToPostgresForceRlsMigrationAndHubBoot() throws Exception {
        Assume.assumeTrue(skipReason == null ? "" : skipReason, skipReason == null);

        Path tempDir = Files.createTempDirectory("ai4j-h2-mig-src-");
        String h2JdbcUrl = HarnessHubDataSourceConfiguration.buildDefaultH2JdbcUrl(tempDir);

        String alphaWorkId;
        String betaWorkId;

        // 1. Populate all 13 tables in H2 across two tenants (tenant-alpha, tenant-beta)
        HikariDataSource h2Ds = openH2(h2JdbcUrl);
        try {
            JdbcHarnessStore h2Store = JdbcHarnessStore.multiTenant(h2Ds, "default");
            HarnessCommandGateway gateway = new HarnessCommandGateway(
                    h2Store, HarnessContract.builder().build(), HarnessActor.agent("hub-test"));
            JdbcNodeOnboardingStore onboarding = new JdbcNodeOnboardingStore(h2Ds, HarnessSqlDialect.H2, "default", null);
            JdbcHarnessWatermarkStore watermarkStore = new JdbcHarnessWatermarkStore(h2Store, true);
            JdbcRbacAuthorizer rbac = new JdbcRbacAuthorizer(h2Ds, HarnessSqlDialect.H2, true, true);
            JdbcPeerInboxStore peerInbox = new JdbcPeerInboxStore(h2Store, true);
            JdbcDirectoryCacheStore directoryCache = new JdbcDirectoryCacheStore(h2Ds, HarnessSqlDialect.H2, true);

            alphaWorkId = populateTenantData("tenant-alpha", h2Ds, gateway, h2Store, onboarding, watermarkStore, rbac, peerInbox, directoryCache);
            betaWorkId = populateTenantData("tenant-beta", h2Ds, gateway, h2Store, onboarding, watermarkStore, rbac, peerInbox, directoryCache);
        } finally {
            h2Ds.close();
        }

        try {
            H2ToPostgresMigrator migrator = new H2ToPostgresMigrator();

            // 2. Dry-run migration: validates all rows and rolls back cleanly
            H2ToPostgresMigrationReport dryReport = migrator.migrate(H2ToPostgresMigrationOptions.builder()
                    .fromH2(tempDir.resolve("harness-hub.mv.db").toString())
                    .toPostgres(pgJdbcUrlWithSchema)
                    .postgresUsername(APP_ROLE)
                    .postgresPassword(APP_PASS)
                    .dryRun(true)
                    .autoInitializeTargetSchema(true)
                    .build());
            Assert.assertTrue(dryReport.isDryRun());
            Assert.assertTrue(dryReport.isVerified());
            Assert.assertEquals(Arrays.asList("tenant-alpha", "tenant-beta"), dryReport.getTenantsMigrated());
            Assert.assertTrue(dryReport.getTotalSourceRows() > 20L);

            // Confirm dry-run did not commit rows to PG
            try (Connection conn = appPgDs.getConnection()) {
                conn.setAutoCommit(false);
                try (PreparedStatement ps = conn.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                    ps.setString(1, "tenant-alpha");
                    ps.executeQuery();
                }
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM ai4j_harness_entities")) {
                    Assert.assertTrue(rs.next());
                    Assert.assertEquals(0L, rs.getLong(1));
                }
                conn.rollback();
            }

            // 3. Real migration via CLI entrypoint path (non-superuser NOBYPASSRLS role!)
            H2ToPostgresMigrationReport realReport = migrator.migrate(H2ToPostgresMigrationOptions.builder()
                    .fromH2(h2JdbcUrl)
                    .toPostgres(pgJdbcUrlWithSchema)
                    .postgresUsername(APP_ROLE)
                    .postgresPassword(APP_PASS)
                    .dryRun(false)
                    .autoInitializeTargetSchema(true)
                    .build());
            Assert.assertFalse(realReport.isDryRun());
            Assert.assertTrue("Real migration must verify cleanly", realReport.isVerified());
            Assert.assertEquals(Arrays.asList("tenant-alpha", "tenant-beta"), realReport.getTenantsMigrated());
            for (H2ToPostgresMigrationReport.TableMigrationReport tbl : realReport.getTables().values()) {
                Assert.assertTrue("Expected table present in H2: " + tbl.getTableName(), tbl.isPresentInSource());
                Assert.assertTrue("Expected non-zero rows in " + tbl.getTableName(), tbl.getSourceRows() > 0L);
                Assert.assertEquals("Target count mismatch on " + tbl.getTableName(),
                        tbl.getSourceRows(), tbl.getTargetRowsAfter());
                Assert.assertTrue("Table not verified: " + tbl.getTableName(), tbl.isVerified());
            }

            // 4. Idempotent re-run must succeed with identical counts
            H2ToPostgresMigrationReport secondReport = migrator.migrate(H2ToPostgresMigrationOptions.builder()
                    .fromH2(h2JdbcUrl)
                    .toPostgres(pgJdbcUrlWithSchema)
                    .postgresUsername(APP_ROLE)
                    .postgresPassword(APP_PASS)
                    .dryRun(false)
                    .autoInitializeTargetSchema(true)
                    .build());
            Assert.assertTrue(secondReport.isVerified());
            Assert.assertEquals(realReport.getTotalMigratedRows(), secondReport.getTotalMigratedRows());

            // 5. Verify PostgreSQL FORCE RLS enforcement & tenant isolation
            try (Connection conn = appPgDs.getConnection()) {
                Assert.assertTrue("All 7 core tables must enforce FORCE RLS",
                        HarnessSqlDialect.POSTGRESQL.allRlsPoliciesEnforced(conn));

                // Without app.tenant_id set, FORCE RLS must fail closed (0 rows visible even to table owner)
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM ai4j_harness_entities")) {
                    Assert.assertTrue(rs.next());
                    Assert.assertEquals("FORCE RLS must return 0 rows without app.tenant_id", 0L, rs.getLong(1));
                }
            }

            // 5b. Event envelope schema_version must survive migration at rest
            try (Connection conn = appPgDs.getConnection()) {
                conn.setAutoCommit(false);
                try {
                    try (PreparedStatement ps = conn.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
                        ps.setString(1, "tenant-alpha");
                        ps.executeQuery();
                    }
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT COUNT(*), MIN(schema_version), MAX(schema_version) FROM ai4j_harness_events")) {
                        Assert.assertTrue(rs.next());
                        Assert.assertTrue("migrated ledger must contain events", rs.getLong(1) > 0L);
                        Assert.assertEquals("migrated events must persist schema_version=2 at rest",
                                2, rs.getInt(2));
                        Assert.assertEquals(2, rs.getInt(3));
                    }
                } finally {
                    conn.rollback();
                    conn.setAutoCommit(true);
                }
            }

            JdbcHarnessStore pgStore = JdbcHarnessStore.multiTenant(appPgDs, "default");
            HarnessCommandGateway pgGateway = new HarnessCommandGateway(
                    pgStore, HarnessContract.builder().build(), HarnessActor.agent("hub-verify"));
            JdbcPeerInboxStore pgPeerInbox = new JdbcPeerInboxStore(pgStore, false);
            JdbcDirectoryCacheStore pgDir = new JdbcDirectoryCacheStore(appPgDs, HarnessSqlDialect.POSTGRESQL, false);

            try (TenantContext.Scope ignored = TenantContext.open("tenant-alpha")) {
                List<WorkRecord> alphaWorks = pgGateway.listWorksPage(null, null, null, 50).getItems();
                Assert.assertEquals(1, alphaWorks.size());
                Assert.assertEquals(alphaWorkId, alphaWorks.get(0).getWorkId());
                Assert.assertEquals(1, pgPeerInbox.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("agent:worker-tenant-alpha").limit(20).build()).getItems().size());
                Assert.assertEquals(1, pgDir.listDepartments("tenant-alpha").size());
            }
            try (TenantContext.Scope ignored = TenantContext.open("tenant-beta")) {
                List<WorkRecord> betaWorks = pgGateway.listWorksPage(null, null, null, 50).getItems();
                Assert.assertEquals(1, betaWorks.size());
                Assert.assertEquals(betaWorkId, betaWorks.get(0).getWorkId());
            }

            // 6. Boot ai4j-harness-hub directly against migrated PG and verify public board isolation
            ConfigurableApplicationContext hubCtx = null;
            try {
                HarnessHubCliArgs hubCli = HarnessHubCliArgs.parse(new String[]{
                        "--server.port=0",
                        "--ai4j.harness.multi-tenant=true",
                        "--ai4j.harness.hub.db.url=" + pgJdbcUrlWithSchema,
                        "--ai4j.harness.hub.db.username=" + APP_ROLE,
                        "--ai4j.harness.hub.db.password=" + APP_PASS,
                        "--ai4j.harness.hub.public-board.enabled=true",
                        "--ai4j.harness.hub.public-board.tenant-id=tenant-alpha",
                        "--ai4j.harness.hub.public-board.title=Alpha PG Board",
                        "--no-ui"
                });
                hubCtx = SpringApplication.run(HarnessHubApplication.class, hubCli.toSpringArgsArray());
                int port = Integer.parseInt(hubCtx.getEnvironment().getProperty("local.server.port"));

                HttpResult readiness = httpGet("http://127.0.0.1:" + port + "/actuator/health/readiness");
                Assert.assertEquals(200, readiness.status);
                Assert.assertTrue(readiness.body.contains("\"UP\""));

                HttpResult board = httpGet("http://127.0.0.1:" + port + "/api/public/harness/board");
                Assert.assertEquals(200, board.status);
                Assert.assertTrue("Must show tenant-alpha work", board.body.contains(alphaWorkId));
                Assert.assertFalse("Must NEVER leak tenant-beta work", board.body.contains(betaWorkId));
                Map<String, Object> parsed = HarnessJson.parseMap(board.body);
                Assert.assertEquals("tenant-alpha", parsed.get("tenantId"));
                Assert.assertEquals("Alpha PG Board", parsed.get("title"));
            } finally {
                if (hubCtx != null) {
                    hubCtx.close();
                }
            }
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static String populateTenantData(String tenantId,
                                             DataSource h2Ds,
                                             HarnessCommandGateway gateway,
                                             JdbcHarnessStore store,
                                             JdbcNodeOnboardingStore onboarding,
                                             JdbcHarnessWatermarkStore watermarkStore,
                                             JdbcRbacAuthorizer rbac,
                                             JdbcPeerInboxStore peerInbox,
                                             JdbcDirectoryCacheStore directoryCache) throws SQLException {
        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            HarnessActor owner = HarnessActor.human("owner-" + tenantId);
            WorkRecord work = gateway.createWork(
                    "work-" + tenantId,
                    "scope-" + tenantId,
                    "Work " + tenantId,
                    "Goal",
                    Collections.<String, Object>emptyMap(),
                    owner);
            TaskRecord t1 = gateway.createTask(HarnessTaskSpec.builder()
                    .scopeKey("scope-" + tenantId)
                    .workId(work.getWorkId())
                    .title("Task 1 " + tenantId)
                    .priority(10)
                    .build(), owner);
            TaskRecord t2 = gateway.createTask(HarnessTaskSpec.builder()
                    .scopeKey("scope-" + tenantId)
                    .workId(work.getWorkId())
                    .title("Task 2 " + tenantId)
                    .priority(5)
                    .build(), owner);
            gateway.transitionTask(t1.getTaskId(), TaskStatus.ACTIVE, null, owner);
            gateway.createExecution(HarnessExecutionSpec.builder()
                    .taskId(t1.getTaskId())
                    .scopeKey("scope-" + tenantId)
                    .inputSummary("Exec for " + tenantId)
                    .idempotencyKey("exec-" + tenantId)
                    .build(), owner);
            gateway.addRelation(HarnessRelationSpec.builder()
                    .type(RelationType.DEPENDS_ON)
                    .scopeKey("scope-" + tenantId)
                    .fromKind(EntityKind.TASK)
                    .fromId(t2.getTaskId())
                    .toKind(EntityKind.TASK)
                    .toId(t1.getTaskId())
                    .build(), owner);

            store.putBlob(HarnessBlobRecord.builder()
                    .tenantId(tenantId)
                    .harnessId("default")
                    .blobId("blob-" + tenantId)
                    .sha256("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
                    .storageBackend("local")
                    .storageKey(tenantId + "/blob.json")
                    .contentType("application/json")
                    .sizeBytes(42L)
                    .entityType("TASK")
                    .entityId(t1.getTaskId())
                    .createdBy("owner-" + tenantId)
                    .createdAtEpochMs(System.currentTimeMillis())
                    .build());

            AuthPrincipal admin = AuthPrincipal.builder()
                    .principalId("admin-" + tenantId)
                    .tenantId(tenantId)
                    .displayName("Admin " + tenantId)
                    .role(TenantRole.TENANT_ADMIN)
                    .build();
            onboarding.issueInvite(tenantId, "node-" + tenantId, 60_000L, admin);
            List<FleetNodeRecord> nodes = onboarding.listNodes(tenantId, null);
            Assert.assertFalse(nodes.isEmpty());

            watermarkStore.upsertWatermark(WatermarkRecord.builder()
                    .tenantId(tenantId)
                    .harnessId("default")
                    .pipelineName(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION)
                    .lastEventSeq(3L)
                    .lastRunAtEpochMs(System.currentTimeMillis())
                    .build());
            try (Connection c = h2Ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "INSERT INTO ai4j_harness_archive_index "
                                 + "(tenant_id, harness_id, entity_type, entity_id, archive_state, "
                                 + "manifest_sha256, bundle_sha256, archived_at, purged_at) "
                                 + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL)")) {
                ps.setString(1, tenantId);
                ps.setString(2, "default");
                ps.setString(3, "TASK");
                ps.setString(4, t2.getTaskId());
                ps.setString(5, "ARCHIVED");
                ps.setString(6, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
                ps.setString(7, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
                ps.setLong(8, System.currentTimeMillis());
                ps.executeUpdate();
            }

            rbac.grantRole(tenantId, "admin-" + tenantId, TenantRole.TENANT_ADMIN, "dept-1", "system");

            peerInbox.send(PeerSendRequest.builder()
                    .senderActorId("agent:lead-" + tenantId)
                    .recipientActorId("agent:worker-" + tenantId)
                    .topic("handoff")
                    .body("Ready for migration " + tenantId)
                    .idempotencyKey("peer-" + tenantId)
                    .build());

            long syncedAt = System.currentTimeMillis();
            DepartmentInfo dept = DepartmentInfo.builder()
                    .tenantId(tenantId)
                    .departmentId("dept-" + tenantId)
                    .name("Engineering " + tenantId)
                    .path("/Engineering " + tenantId)
                    .build();
            DirectoryMemberRecord member = DirectoryMemberRecord.builder()
                    .tenantId(tenantId)
                    .principalId("admin-" + tenantId)
                    .displayName("Admin " + tenantId)
                    .email("admin@" + tenantId + ".example")
                    .departmentId("dept-" + tenantId)
                    .departmentPath("/Engineering " + tenantId)
                    .status(DirectoryMemberStatus.ACTIVE)
                    .syncedAtEpochMs(syncedAt)
                    .build();
            directoryCache.replaceTenantSnapshot(
                    tenantId,
                    Collections.singletonList(dept),
                    Collections.singletonList(member),
                    syncedAt);
            return work.getWorkId();
        }
    }

    private static HikariDataSource openH2(String jdbcUrl) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(jdbcUrl);
        cfg.setDriverClassName("org.h2.Driver");
        cfg.setUsername("sa");
        cfg.setPassword("");
        cfg.setMaximumPoolSize(4);
        return new HikariDataSource(cfg);
    }

    private static DataSource buildPgDataSource(String jdbcUrl, String user, String password, String schema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(jdbcUrl);
        ds.setUser(user);
        ds.setPassword(password == null ? "" : password);
        if (schema != null && !schema.trim().isEmpty()) {
            ds.setCurrentSchema(schema.trim());
        }
        return ds;
    }

    private static Path resolvePgBinDir() {
        String envBin = trimToNull(System.getenv("AI4J_TEST_PG_BIN"));
        if (envBin != null) {
            Path p = Paths.get(envBin);
            if (Files.isExecutable(Paths.get(executablePath(p, "initdb")))
                    && Files.isExecutable(Paths.get(executablePath(p, "pg_ctl")))) {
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
                Path candidate = Paths.get(trimmed);
                if (Files.isExecutable(Paths.get(executablePath(candidate, "initdb")))
                        && Files.isExecutable(Paths.get(executablePath(candidate, "pg_ctl")))) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static String executablePath(Path binDir, String baseName) {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        return binDir.resolve(windows ? baseName + ".exe" : baseName).toString();
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    private static void runProcess(List<String> command, String label) throws Exception {
        Path tmpOut = Files.createTempFile("ai4j-hub-pg-cmd-", ".log");
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            pb.redirectOutput(tmpOut.toFile());
            Process process = pb.start();
            int exit = process.waitFor();
            if (exit != 0) {
                String out = new String(Files.readAllBytes(tmpOut), StandardCharsets.UTF_8);
                throw new IllegalStateException(label + " exited with code " + exit + ":\n" + out);
            }
        } finally {
            try {
                Files.deleteIfExists(tmpOut);
            } catch (Exception ignored) {
                // On Windows, a background child may still hold the handle.
            }
        }
    }

    private static HttpResult httpGet(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = stream == null ? "" : readAll(stream);
        conn.disconnect();
        return new HttpResult(status, body);
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream closed = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = closed.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            Files.walk(root)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // Best effort cleanup.
                        }
                    });
        } catch (IOException ignored) {
            // Best effort cleanup.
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

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}
