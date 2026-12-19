package io.github.lnyocly.ai4j.harness;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;
import org.sqlite.SQLiteConfig;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Verifies embedded SQLite canonical store hardening ({@link SqliteHarnessDataSource},
 * {@link SqliteHarnessStoreFactory}), concurrent read/write safety under single-writer
 * {@code BEGIN IMMEDIATE}, 24/7 {@code checkpointAndVacuum()} maintenance, and
 * {@link HarnessSchemaMigrator} versioned DDL + frozen-sample legacy upgrades on SQLite and H2.
 */
public class SqliteHarnessStoreAndMigratorTest {

    @Test
    public void sqliteDataSourceEnforcesTmpdirPragmasDefaultPathAndMaintenance() throws Exception {
        Path tmpRoot = Files.createTempDirectory("ai4j-sqlite-ds-test-");
        Path dbFile = tmpRoot.resolve("harness.db");
        Path nativeTmp = tmpRoot.resolve("native-tmp");
        try (SqliteHarnessDataSource ds = SqliteHarnessStoreFactory.createDataSource(dbFile, nativeTmp)) {
            Assert.assertTrue("Configured native tmpdir must exist", Files.isDirectory(nativeTmp));
            Assert.assertEquals(nativeTmp.toAbsolutePath().normalize().toString(),
                    System.getProperty(SqliteHarnessDataSource.SQLITE_TMPDIR_PROPERTY));

            Path defaultPath = SqliteHarnessStoreFactory.defaultDatabasePath("ws-alpha_01");
            Assert.assertTrue(defaultPath.toString().replace('\\', '/')
                    .endsWith("/.ai4j/workspaces/ws-alpha_01/harness.db"));

            try {
                SqliteHarnessStoreFactory.defaultDatabasePath("../escape");
                Assert.fail("Path traversal workspaceId must be rejected");
            } catch (HarnessValidationException expected) {
                // expected
            }

            // Per-connection PRAGMAs on standard write/read connections
            try (Connection writeConn = ds.openWriteConnection(); Statement st = writeConn.createStatement()) {
                Assert.assertEquals("wal", queryString(st, "PRAGMA journal_mode").toLowerCase());
                Assert.assertEquals(2, queryInt(st, "PRAGMA auto_vacuum")); // 2 == INCREMENTAL
                Assert.assertEquals(5000, queryInt(st, "PRAGMA busy_timeout"));
                Assert.assertEquals(1, queryInt(st, "PRAGMA foreign_keys"));
                Assert.assertEquals(2, queryInt(st, "PRAGMA synchronous")); // 2 == FULL
                Assert.assertEquals(0, queryInt(st, "PRAGMA query_only"));
            }

            try (Connection readConn = ds.openReadConnection(); Statement st = readConn.createStatement()) {
                Assert.assertEquals(5000, queryInt(st, "PRAGMA busy_timeout"));
                Assert.assertEquals(1, queryInt(st, "PRAGMA foreign_keys"));
                Assert.assertEquals(2, queryInt(st, "PRAGMA synchronous"));
                Assert.assertEquals(1, queryInt(st, "PRAGMA query_only"));
            }

            JdbcHarnessStore store = JdbcHarnessStore.builder()
                    .dataSource(ds)
                    .dialect(HarnessSqlDialect.SQLITE)
                    .harnessId("default")
                    .autoInitializeSchema(true)
                    .build();
            HarnessCommandGateway gateway = new HarnessCommandGateway(
                    store, HarnessContract.builder().build(), HarnessActor.human("owner-1"));
            TaskRecord created = gateway.createTask(
                    HarnessTaskSpec.builder().title("SQLite WAL task").scopeKey("proj-1").build(),
                    HarnessActor.human("owner-1"));
            Assert.assertNotNull(created.getTaskId());
            Assert.assertEquals("SQLite WAL task", gateway.getTask(created.getTaskId()).getTitle());

            SqliteHarnessDataSource.MaintenanceReport maint = ds.checkpointAndVacuum();
            Assert.assertEquals("wal", maint.getJournalMode().toLowerCase());
            Assert.assertEquals(2, maint.getAutoVacuumMode());
            Assert.assertEquals(0, maint.getCheckpointBusy());
        } finally {
            deleteQuietly(tmpRoot);
        }
    }

    @Test
    public void readOnlySqliteDataSourceFailsClosedOnMissingPathAndNeverMutatesNonWalFile() throws Exception {
        Path tmpRoot = Files.createTempDirectory("ai4j-sqlite-ro-test-");
        Path nativeTmp = tmpRoot.resolve("native-tmp");
        try {
            // 1. Missing nested path must throw IllegalArgumentException and create zero directories/files
            Path missingParent = tmpRoot.resolve("never-created-dir");
            Path missingDb = missingParent.resolve("missing.db");
            try {
                SqliteHarnessDataSource.openReadOnly(missingDb, nativeTmp);
                Assert.fail("Expected missing SQLite file to be rejected");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("does not exist"));
            }
            Assert.assertFalse("Missing parent directory must not be created", Files.exists(missingParent));
            Assert.assertFalse("Missing db file must not be created", Files.exists(missingDb));

            // 2. Directory path must also fail closed
            try {
                SqliteHarnessDataSource.openReadOnly(tmpRoot, nativeTmp);
                Assert.fail("Expected directory path to be rejected");
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("regular file"));
            }

            // 3. Create a non-WAL (journal_mode=delete) SQLite DB and verify openReadOnly does NOT mutate it
            Path nonWalDb = tmpRoot.resolve("plain-delete.db");
            String rawUrl = "jdbc:sqlite:" + nonWalDb.toString().replace('\\', '/');
            SQLiteConfig rawCfg = new SQLiteConfig();
            try (Connection c = rawCfg.createConnection(rawUrl); Statement st = c.createStatement()) {
                st.execute("PRAGMA journal_mode=DELETE");
                st.execute("CREATE TABLE probe (id INTEGER PRIMARY KEY, val TEXT)");
                st.execute("INSERT INTO probe (id, val) VALUES (1, 'ok')");
                Assert.assertEquals("delete", queryString(st, "PRAGMA journal_mode").toLowerCase());
            }

            try (SqliteHarnessDataSource roDs = SqliteHarnessDataSource.openReadOnly(nonWalDb, nativeTmp)) {
                Assert.assertTrue(roDs.isReadOnly());
                try (Connection c = roDs.openReadConnection(); Statement st = c.createStatement()) {
                    Assert.assertEquals("ok", queryString(st, "SELECT val FROM probe WHERE id = 1"));
                    Assert.assertEquals(1, queryInt(st, "PRAGMA query_only"));
                }
                try {
                    roDs.openWriteConnection();
                    Assert.fail("Read-only DataSource must reject openWriteConnection");
                } catch (SQLException expected) {
                    Assert.assertTrue(expected.getMessage().contains("read-only"));
                }
                try {
                    roDs.checkpointAndVacuum();
                    Assert.fail("Read-only DataSource must reject checkpointAndVacuum");
                } catch (HarnessStoreException expected) {
                    Assert.assertTrue(expected.getMessage().contains("read-only"));
                }
            }

            // Re-inspect with raw driver: journal_mode must remain DELETE and no WAL sidecars created
            try (Connection c = rawCfg.createConnection(rawUrl); Statement st = c.createStatement()) {
                Assert.assertEquals("delete", queryString(st, "PRAGMA journal_mode").toLowerCase());
            }
            Assert.assertFalse("WAL file must not be created for read-only inspection",
                    Files.exists(tmpRoot.resolve("plain-delete.db-wal")));
            Assert.assertFalse("SHM file must not be created for read-only inspection",
                    Files.exists(tmpRoot.resolve("plain-delete.db-shm")));
        } finally {
            deleteQuietly(tmpRoot);
        }
    }

    @Test
    public void sqliteConcurrentWritersAndReadersNeverHitBusyDeadlock() throws Exception {
        Path tmpRoot = Files.createTempDirectory("ai4j-sqlite-conc-test-");
        Path dbFile = tmpRoot.resolve("concurrent.db");
        Path nativeTmp = tmpRoot.resolve("native-tmp");
        try (SqliteHarnessDataSource ds = SqliteHarnessStoreFactory.createDataSource(dbFile, nativeTmp)) {
            final JdbcHarnessStore store = JdbcHarnessStore.builder()
                    .dataSource(ds)
                    .dialect(HarnessSqlDialect.SQLITE)
                    .harnessId("conc")
                    .autoInitializeSchema(true)
                    .build();
            final HarnessCommandGateway gateway = new HarnessCommandGateway(
                    store, HarnessContract.builder().build(), HarnessActor.human("owner-conc"));

            int writerThreads = 6;
            int tasksPerWriter = 10;
            int readerThreads = 4;
            ExecutorService pool = Executors.newFixedThreadPool(writerThreads + readerThreads);
            try {
                List<Future<Integer>> futures = new ArrayList<Future<Integer>>();
                for (int w = 0; w < writerThreads; w++) {
                    final int writerIdx = w;
                    futures.add(pool.submit(new Callable<Integer>() {
                        @Override
                        public Integer call() {
                            int created = 0;
                            for (int i = 0; i < tasksPerWriter; i++) {
                                gateway.createTask(HarnessTaskSpec.builder()
                                        .title("W" + writerIdx + "-T" + i)
                                        .scopeKey("scope-conc")
                                        .build(), HarnessActor.human("owner-" + writerIdx));
                                created++;
                            }
                            return Integer.valueOf(created);
                        }
                    }));
                }
                for (int r = 0; r < readerThreads; r++) {
                    futures.add(pool.submit(new Callable<Integer>() {
                        @Override
                        public Integer call() {
                            int scans = 0;
                            for (int i = 0; i < 20; i++) {
                                List<TaskRecord> list = gateway.listTasks("scope-conc");
                                Assert.assertNotNull(list);
                                scans++;
                            }
                            return Integer.valueOf(scans);
                        }
                    }));
                }
                int totalCreated = 0;
                for (int i = 0; i < writerThreads; i++) {
                    totalCreated += futures.get(i).get().intValue();
                }
                for (int i = writerThreads; i < futures.size(); i++) {
                    Assert.assertEquals(20, futures.get(i).get().intValue());
                }
                Assert.assertEquals(writerThreads * tasksPerWriter, totalCreated);
                Assert.assertEquals(writerThreads * tasksPerWriter, gateway.listTasks("scope-conc").size());
            } finally {
                pool.shutdownNow();
            }
        } finally {
            deleteQuietly(tmpRoot);
        }
    }

    @Test
    public void frozenLegacySchemaUpgradePreservesDataOnSqliteAndH2() throws Exception {
        Path tmpRoot = Files.createTempDirectory("ai4j-frozen-upgrade-");
        Path sqliteDb = tmpRoot.resolve("frozen-legacy.db");
        Path nativeTmp = tmpRoot.resolve("native-tmp");
        try (SqliteHarnessDataSource sqliteDs = SqliteHarnessStoreFactory.createDataSource(sqliteDb, nativeTmp)) {
            verifyFrozenUpgrade(sqliteDs, HarnessSqlDialect.SQLITE);
        } finally {
            deleteQuietly(tmpRoot);
        }

        JdbcDataSource h2Ds = new JdbcDataSource();
        h2Ds.setURL("jdbc:h2:mem:frozen_upgrade_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        h2Ds.setUser("sa");
        h2Ds.setPassword("");
        verifyFrozenUpgrade(h2Ds, HarnessSqlDialect.H2);
    }

    private static void verifyFrozenUpgrade(DataSource ds, HarnessSqlDialect dialect) throws Exception {
        // 1. Create a FROZEN older schema fixture (v1 shape: missing ai4j_harness_schema_migrations,
        //    missing legacy_migrated_at on heads, missing ref_id on entities, schema_version=1)
        //    and seed real records across heads, entities, events, relations, leases, nodes.
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE ai4j_harness_heads ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "schema_version INTEGER NOT NULL DEFAULT 1, "
                    + "state_version BIGINT NOT NULL DEFAULT 0, "
                    + "head_seq BIGINT NOT NULL DEFAULT 0, "
                    + "writer_epoch BIGINT NOT NULL DEFAULT 0, "
                    + "holder_node_id VARCHAR(255), "
                    + "epoch_acquired_at BIGINT NOT NULL DEFAULT 0, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id, harness_id))");
            st.executeUpdate("CREATE TABLE ai4j_harness_entities ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "entity_type VARCHAR(128) NOT NULL, "
                    + "entity_id VARCHAR(255) NOT NULL, "
                    + "entity_version BIGINT NOT NULL, "
                    + "scope_key VARCHAR(255), "
                    + "task_id VARCHAR(255), "
                    + "execution_id VARCHAR(255), "
                    + "status VARCHAR(128), "
                    + "updated_at BIGINT NOT NULL, "
                    + "payload_json TEXT NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, entity_type, entity_id))");
            st.executeUpdate("CREATE TABLE ai4j_harness_events ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "seq BIGINT NOT NULL, "
                    + "event_id VARCHAR(255) NOT NULL, "
                    + "entity_type VARCHAR(128) NOT NULL, "
                    + "entity_id VARCHAR(255) NOT NULL, "
                    + "event_type VARCHAR(255) NOT NULL, "
                    + "expected_version BIGINT, "
                    + "entity_version BIGINT NOT NULL, "
                    + "writer_epoch BIGINT NOT NULL, "
                    + "actor VARCHAR(255), "
                    + "idempotency_key VARCHAR(255), "
                    + "timestamp_epoch_ms BIGINT NOT NULL, "
                    + "payload_json TEXT NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, seq))");
        }

        TaskRecord frozenTask = TaskRecord.builder()
                .taskId("task_frozen_1")
                .scopeKey("legacy-scope")
                .title("Frozen v1 task")
                .goal("Survive schema upgrade losslessly")
                .status(TaskStatus.ACTIVE)
                .priority(7)
                .createdAtEpochMs(1700000001000L)
                .updatedAtEpochMs(1700000002000L)
                .version(3L)
                .build();
        try (Connection conn = ds.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO ai4j_harness_heads "
                            + "(tenant_id, harness_id, schema_version, state_version, head_seq, writer_epoch, "
                            + "holder_node_id, epoch_acquired_at, updated_at) "
                            + "VALUES ('default', 'frozen-h', 1, 5, 1, 2, 'node-legacy', 1700000000000, 1700000002000)")) {
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO ai4j_harness_entities "
                            + "(tenant_id, harness_id, entity_type, entity_id, entity_version, scope_key, "
                            + "task_id, execution_id, status, updated_at, payload_json) "
                            + "VALUES ('default', 'frozen-h', 'TASK', 'task_frozen_1', 3, 'legacy-scope', "
                            + "'task_frozen_1', NULL, 'ACTIVE', 1700000002000, ?)")) {
                ps.setString(1, HarnessJson.toJson(frozenTask));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO ai4j_harness_events "
                            + "(tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                            + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                            + "timestamp_epoch_ms, payload_json) "
                            + "VALUES ('default', 'frozen-h', 1, 'evt_frozen_1', 'TASK', 'task_frozen_1', "
                            + "'task.created', NULL, 1, 2, 'human:legacy', 'idem-frozen-1', 1700000001000, '{}')")) {
                ps.executeUpdate();
            }
        }

        Assert.assertEquals(0, HarnessSchemaMigrator.currentVersion(ds, dialect));

        // 2. Run ordered versioned migrations (v1 -> v2)
        HarnessSchemaMigrator.MigrationReport report = HarnessSchemaMigrator.migrate(ds, dialect);
        Assert.assertTrue(report.isChanged());
        Assert.assertEquals(0, report.getPreviousVersion());
        Assert.assertEquals(HarnessSchemaMigrator.LATEST_VERSION, report.getCurrentVersion());
        Assert.assertEquals(3, report.getAppliedVersions().size());

        // 3. Re-running migration must be a no-op (idempotent)
        HarnessSchemaMigrator.MigrationReport second = HarnessSchemaMigrator.migrate(ds, dialect);
        Assert.assertFalse(second.isChanged());
        Assert.assertEquals(HarnessSchemaMigrator.LATEST_VERSION, second.getCurrentVersion());

        List<HarnessSchemaMigrator.AppliedMigration> applied = HarnessSchemaMigrator.listApplied(ds, dialect);
        Assert.assertEquals(3, applied.size());
        Assert.assertEquals(1, applied.get(0).getVersion());
        Assert.assertEquals(2, applied.get(1).getVersion());
        Assert.assertEquals(3, applied.get(2).getVersion());
        Assert.assertEquals(64, applied.get(0).getChecksum().length());

        // 4. Open JdbcHarnessStore over upgraded DB and verify lossless preservation + new writes!
        JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(ds)
                .dialect(dialect)
                .harnessId("frozen-h")
                .autoInitializeSchema(true)
                .build();
        HarnessCommandGateway gateway = new HarnessCommandGateway(
                store, HarnessContract.builder().build(), HarnessActor.human("owner-upgrade"));

        TaskRecord preserved = gateway.getTask("task_frozen_1");
        Assert.assertNotNull("Frozen task must survive upgrade losslessly", preserved);
        Assert.assertEquals("Frozen v1 task", preserved.getTitle());
        Assert.assertEquals(TaskStatus.ACTIVE, preserved.getStatus());
        Assert.assertEquals(3L, preserved.getVersion());

        WriterEpochFence epoch = store.currentWriterEpoch();
        Assert.assertEquals(2L, epoch.getEpoch());
        Assert.assertEquals("node-legacy", epoch.getHolderNodeId());

        List<HarnessEventRecord> events = store.listEventsSince(0L, 10);
        Assert.assertEquals(1, events.size());
        Assert.assertEquals("evt_frozen_1", events.get(0).getEventId());

        // Verify heads.schema_version was advanced to 2 and new ref_id column works
        try (Connection conn = ds.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT schema_version, legacy_migrated_at FROM ai4j_harness_heads "
                             + "WHERE tenant_id = 'default' AND harness_id = 'frozen-h'");
             ResultSet rs = ps.executeQuery()) {
            Assert.assertTrue(rs.next());
            Assert.assertEquals(2, rs.getInt("schema_version"));
        }

        // Write a new task post-upgrade using the newly evolved ref_id column & v2 indexes
        TaskRecord createdAfter = gateway.createTask(HarnessTaskSpec.builder()
                .title("Post-upgrade task")
                .scopeKey("legacy-scope")
                .workId("work_post_1")
                .build(), HarnessActor.human("owner-upgrade"));
        Assert.assertEquals(1, store.listEntitiesByRef(HarnessEntityIndex.TYPE_TASK, "work_post_1").size());
        Assert.assertEquals(createdAfter.getTaskId(),
                store.listEntitiesByRef(HarnessEntityIndex.TYPE_TASK, "work_post_1").get(0).getEntityId());

        // 5. Verify checksum tampering fails closed
        try (Connection conn = ds.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE ai4j_harness_schema_migrations SET checksum = 'tampered' WHERE version = 1")) {
            ps.executeUpdate();
        }
        try {
            HarnessSchemaMigrator.migrate(ds, dialect);
            Assert.fail("Checksum mismatch must fail closed");
        } catch (HarnessStoreException expected) {
            Assert.assertTrue(expected.getMessage().contains("checksum mismatch"));
        }
    }

    private static String queryString(Statement st, String sql) throws SQLException {
        try (ResultSet rs = st.executeQuery(sql)) {
            Assert.assertTrue(rs.next());
            return rs.getString(1);
        }
    }

    private static int queryInt(Statement st, String sql) throws SQLException {
        try (ResultSet rs = st.executeQuery(sql)) {
            Assert.assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private static void deleteQuietly(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            List<Path> paths = new ArrayList<Path>();
            Files.walk(root).forEach(paths::add);
            Collections.reverse(paths);
            for (Path p : paths) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best effort cleanup on Windows.
                }
            }
        } catch (IOException ignored) {
            // Best effort cleanup.
        }
    }
}
