package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Verifies incremental 7-table JDBC persistence, single-entity optimistic locking,
 * zero full-state load/update on hot Gateway/Agenda/Knowledge paths, strict
 * multi-tenant fail-closed isolation, PostgreSQL DDL/RLS policy contracts, and
 * lossless idempotent migration from legacy {@code ai4j_harness_state}.
 */
public class JdbcHarnessIncrementalStoreTest {

    private static JdbcDataSource newH2(String prefix) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + prefix + "_" + UUID.randomUUID().toString().replace("-", "")
                + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        return ds;
    }

    @Test
    public void sevenCoreTablesCreatedWithoutLegacyStateTableAndHotPathsBypassFullState() throws Exception {
        JdbcDataSource ds = newH2("inc_hotpath");
        JdbcHarnessStore rawStore = new JdbcHarnessStore(ds, "hot-harness");
        try {
            try (Connection conn = ds.getConnection()) {
                Assert.assertTrue(HarnessSqlDialect.H2.allCoreTablesExist(conn));
                Assert.assertFalse("fresh incremental schema must not create legacy ai4j_harness_state",
                        HarnessSqlDialect.H2.legacyStateTableExists(conn));
            }

            // Wrap store so any accidental call to load() or update() on hot paths fails immediately.
            NoFullStateStoreSpy spyStore = new NoFullStateStoreSpy(rawStore);
            HarnessCommandGateway gateway = new HarnessCommandGateway(spyStore);
            HarnessActor human = HarnessActor.human("owner-1");

            TaskRecord parent = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-parent")
                    .title("Parent task")
                    .scopeKey("scope-a")
                    .build(), human);
            Assert.assertEquals(1L, parent.getVersion());

            TaskRecord child = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-child")
                    .parentTaskId("task-parent")
                    .title("Child task")
                    .scopeKey("scope-a")
                    .idempotencyKey("idem-child-1")
                    .build(), human);
            Assert.assertEquals("task-child", child.getTaskId());

            // Idempotent createTask replay hits incremental idempotency index without load()/update().
            TaskRecord childReplay = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-child-other")
                    .title("Child task replay")
                    .scopeKey("scope-a")
                    .idempotencyKey("idem-child-1")
                    .build(), human);
            Assert.assertEquals("task-child", childReplay.getTaskId());

            TaskRecord updated = gateway.updateTask("task-child", "Child updated", "Goal", "Plan",
                    Collections.<String, Object>singletonMap("k", "v"), human);
            Assert.assertEquals(2L, updated.getVersion());

            TaskRecord active = gateway.transitionTask("task-child", TaskStatus.ACTIVE, null, human);
            Assert.assertEquals(TaskStatus.ACTIVE, active.getStatus());

            FactRecord fact = gateway.recordFact(HarnessFactSpec.builder()
                    .factId("fact-1")
                    .taskId("task-child")
                    .statement("Incremental entities avoid state_json")
                    .build(), human);
            Assert.assertTrue(fact.isValid());

            DecisionRecord dec = gateway.proposeDecision(HarnessDecisionSpec.builder()
                    .decisionId("dec-1")
                    .taskId("task-child")
                    .question("Use incremental tables?")
                    .chosenOption("Yes")
                    .factIds(Collections.singletonList("fact-1"))
                    .build(), human);
            DecisionRecord resolved = gateway.resolveDecision("dec-1", DecisionStatus.ACCEPTED, "Approved", human);
            Assert.assertEquals(DecisionStatus.ACCEPTED, resolved.getStatus());

            ExecutionRecord exe = gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-1")
                    .taskId("task-child")
                    .build(), human);
            Assert.assertEquals(ExecutionStatus.READY, exe.getStatus());

            ReadSetEntry readEntry = gateway.recordFactRead("exe-1", "fact-1", human);
            Assert.assertEquals("fact-1", readEntry.getEntityId());

            CheckpointRecord cp = gateway.recordCheckpoint("exe-1", "Checkpoint 1",
                    Collections.<String, Object>singletonMap("step", 1), human);
            Assert.assertEquals(cp.getCheckpointId(), gateway.getExecution("exe-1").getCheckpointId());

            EvidenceRecord ev = gateway.recordEvidence(HarnessEvidenceSpec.builder()
                    .evidenceId("ev-1")
                    .taskId("task-child")
                    .executionId("exe-1")
                    .kind("test-log")
                    .summary("All green")
                    .build(), human);
            Assert.assertEquals("ev-1", ev.getEvidenceId());

            EscalationRecord esc = gateway.escalate(HarnessEscalateSpec.builder()
                    .escalationId("esc-1")
                    .taskId("task-child")
                    .executionId("exe-1")
                    .targetActorId("owner-1")
                    .question("Proceed with deployment?")
                    .createWait(true)
                    .build(), human);
            SupervisoryAgenda agendaBefore = gateway.projectAgenda("owner-1", "scope-a");
            Assert.assertEquals(1, agendaBefore.getAwaitingRuling().size());
            Assert.assertEquals("esc-1", agendaBefore.getAwaitingRuling().get(0).getEscalationId());

            gateway.answerEscalation("esc-1", "Yes", "Proceed", "Safe", human);
            SupervisoryAgenda agendaAfterAnswer = gateway.projectAgenda("owner-1", "scope-a");
            Assert.assertEquals(0, agendaAfterAnswer.getAwaitingRuling().size());
            Assert.assertEquals(1, agendaAfterAnswer.getAnsweredPendingFollowUp().size());

            gateway.followUpEscalation("esc-1", "Applied ruling", human);
            SubmissionRecord sub = gateway.submitTask("task-child", "exe-1",
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Done")
                            .evidenceIds(Collections.singletonList("ev-1"))
                            .build(), human);
            ReviewRecord rev = gateway.reviewSubmission(sub.getSubmissionId(),
                    ReviewVerdict.APPROVED, "Clean", "LGTM", HarnessActor.human("reviewer-1"));
            Assert.assertEquals(ReviewVerdict.APPROVED, rev.getVerdict());

            Assert.assertEquals("hot paths must not call full-state load()", 0, spyStore.loadCalls);
            Assert.assertEquals("hot paths must not call full-state update()", 0, spyStore.updateCalls);
            Assert.assertTrue("incremental events should be appended",
                    rawStore.listEventsSince(0L, 100).size() >= 12);
        } finally {
            rawStore.close();
        }
    }

    @Test
    public void singleEntityOptimisticLockRejectsStaleVersionWithoutBlockingPeerEntity() {
        JdbcDataSource ds = newH2("inc_optlock");
        JdbcHarnessStore store = new JdbcHarnessStore(ds, "optlock-harness");
        try {
            HarnessCommandGateway gateway = new HarnessCommandGateway(store);
            gateway.createTask(HarnessTaskSpec.builder().taskId("t1").title("Task 1").build());
            gateway.createTask(HarnessTaskSpec.builder().taskId("t2").title("Task 2").build());

            // Advance t1 from v1 -> v2.
            TaskRecord v2 = gateway.updateTask("t1", "Task 1 v2", null, null, null);
            Assert.assertEquals(2L, v2.getVersion());

            // Stale optimistic update expecting v1 must fail with VERSION_CONFLICT.
            try {
                store.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                    @Override
                    public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                        TaskRecord stale = TaskRecord.builder()
                                .taskId("t1").title("Stale overwrite").status(TaskStatus.ACTIVE).version(2L).build();
                        HarnessEntityRecord rec = HarnessEntityIndex.fromTask(
                                ctx.getTenantId(), ctx.getHarnessId(), stale);
                        rec.setEntityVersion(2L);
                        ctx.updateEntityOptimistic(rec, 1L);
                        return null;
                    }
                });
                Assert.fail("expected VERSION_CONFLICT for stale expectedVersion=1");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals("VERSION_CONFLICT", expected.getErrorCode());
            }

            // Confirm t1 was untouched and peer entity t2 updates cleanly at v1 -> v2.
            Assert.assertEquals("Task 1 v2", gateway.getTask("t1").getTitle());
            TaskRecord t2v2 = gateway.updateTask("t2", "Task 2 v2", null, null, null);
            Assert.assertEquals(2L, t2v2.getVersion());
            Assert.assertEquals("Task 2 v2", gateway.getTask("t2").getTitle());
        } finally {
            store.close();
        }
    }

    @Test
    public void multiTenantStoreFailsClosedWithoutTenantContextAndIsolatesAllTables() {
        JdbcDataSource ds = newH2("inc_tenant");
        JdbcHarnessStore multi = JdbcHarnessStore.multiTenant(ds, "shared-harness");
        try {
            // Fail closed when TenantContext is absent.
            try {
                multi.getEntity(HarnessEntityIndex.TYPE_TASK, "any");
                Assert.fail("missing TenantContext must fail closed");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(TenantContext.ERROR_TENANT_REQUIRED, expected.getErrorCode());
            }

            // Pinned tenant store rejects mismatched thread TenantContext.
            JdbcHarnessStore pinnedA = JdbcHarnessStore.forTenant(ds, "tenant-a", "shared-harness");
            try (TenantContext.Scope ignored = TenantContext.open("tenant-b")) {
                try {
                    pinnedA.getEntity(HarnessEntityIndex.TYPE_TASK, "any");
                    Assert.fail("mismatched TenantContext must throw TENANT_MISMATCH");
                } catch (HarnessConflictException expected) {
                    Assert.assertEquals(TenantContext.ERROR_TENANT_MISMATCH, expected.getErrorCode());
                }
            } finally {
                pinnedA.close();
            }

            HarnessCommandGateway gateway = new HarnessCommandGateway(multi);
            TenantContext.runWithTenant("tenant-a", new Runnable() {
                @Override
                public void run() {
                    gateway.createTask(HarnessTaskSpec.builder().taskId("task-shared-id").title("Tenant A").build());
                    gateway.createTask(HarnessTaskSpec.builder().taskId("task-a-2").title("Tenant A 2").build());
                    gateway.addDependency("task-a-2", "task-shared-id");
                    multi.putBlob(HarnessBlobRecord.builder()
                            .blobId("blob-shared").sha256("aaaa").storageBackend("local")
                            .storageKey("tenant-a/shared-harness/aaaa").sizeBytes(10L)
                            .createdAtEpochMs(HarnessSupport.now()).build());
                    multi.upsertNode(FleetNodeRecord.builder()
                            .nodeId("node-shared").displayName("Node A")
                            .topology(FleetTopology.FLEET_EDGE).status(FleetNodeStatus.ACTIVE)
                            .joinedAtEpochMs(HarnessSupport.now()).build());
                }
            });

            TenantContext.runWithTenant("tenant-b", new Runnable() {
                @Override
                public void run() {
                    gateway.createTask(HarnessTaskSpec.builder().taskId("task-shared-id").title("Tenant B").build());
                    multi.putBlob(HarnessBlobRecord.builder()
                            .blobId("blob-shared").sha256("bbbb").storageBackend("local")
                            .storageKey("tenant-b/shared-harness/bbbb").sizeBytes(20L)
                            .createdAtEpochMs(HarnessSupport.now()).build());
                    multi.upsertNode(FleetNodeRecord.builder()
                            .nodeId("node-shared").displayName("Node B")
                            .topology(FleetTopology.FLEET_EDGE).status(FleetNodeStatus.ACTIVE)
                            .joinedAtEpochMs(HarnessSupport.now()).build());
                }
            });

            // Verify strict isolation across entities, relations, blobs, nodes, and events.
            TenantContext.runWithTenant("tenant-a", new Runnable() {
                @Override
                public void run() {
                    Assert.assertEquals("Tenant A", gateway.getTask("task-shared-id").getTitle());
                    Assert.assertEquals(2, gateway.listTasks().size());
                    Assert.assertEquals(1, gateway.listRelations().size());
                    Assert.assertEquals("aaaa", multi.getBlob("blob-shared").getSha256());
                    Assert.assertEquals("Node A", multi.getNode("node-shared").getDisplayName());
                    Assert.assertEquals(3, multi.listEventsSince(0L, 50).size());
                }
            });
            TenantContext.runWithTenant("tenant-b", new Runnable() {
                @Override
                public void run() {
                    Assert.assertEquals("Tenant B", gateway.getTask("task-shared-id").getTitle());
                    Assert.assertEquals(1, gateway.listTasks().size());
                    Assert.assertEquals(0, gateway.listRelations().size());
                    Assert.assertEquals("bbbb", multi.getBlob("blob-shared").getSha256());
                    Assert.assertEquals("Node B", multi.getNode("node-shared").getDisplayName());
                    Assert.assertEquals(1, multi.listEventsSince(0L, 50).size());
                }
            });
        } finally {
            multi.close();
        }
    }

    @Test
    public void legacyStateMigratesLosslesslyIdempotentlyAndKeepsLegacyBackupReadOnly() throws Exception {
        JdbcDataSource ds = newH2("inc_legacy_mig");
        String harnessId = "legacy-harness";

        // Build a rich legacy HarnessState covering Task, Work, Decision, Fact, Relation, Lease, FleetNode, Event.
        HarnessState legacy = HarnessState.empty(harnessId);
        legacy.setVersion(9L);
        legacy.setUpdatedAtEpochMs(1700000100000L);
        legacy.getWorks().put("work-1", WorkRecord.builder()
                .workId("work-1").title("Work 1").status(WorkStatus.ACTIVE)
                .taskIds(Arrays.asList("task-1", "task-2")).version(2L)
                .createdAtEpochMs(1700000000000L).updatedAtEpochMs(1700000050000L).build());
        legacy.getTasks().put("task-1", TaskRecord.builder()
                .taskId("task-1").workId("work-1").title("Migrated Task 1").status(TaskStatus.DONE)
                .version(3L).createdAtEpochMs(1700000000000L).updatedAtEpochMs(1700000050000L).build());
        legacy.getTasks().put("task-2", TaskRecord.builder()
                .taskId("task-2").workId("work-1").title("Migrated Task 2").status(TaskStatus.ACTIVE)
                .version(2L).createdAtEpochMs(1700000001000L).updatedAtEpochMs(1700000060000L).build());
        legacy.getDecisions().put("dec-1", DecisionRecord.builder()
                .decisionId("dec-1").taskId("task-1").question("Use PG RLS?").chosenOption("Yes")
                .status(DecisionStatus.ACCEPTED).version(2L).createdAtEpochMs(1700000002000L).build());
        legacy.getFacts().put("fact-1", FactRecord.builder()
                .factId("fact-1").taskId("task-1").statement("PG supports FORCE RLS")
                .valid(true).version(1L).createdAtEpochMs(1700000003000L).build());
        legacy.getRelations().put("rel-1", RelationRecord.builder()
                .relationId("rel-1").type(RelationType.DEPENDS_ON)
                .fromKind(EntityKind.TASK).fromId("task-2")
                .toKind(EntityKind.TASK).toId("task-1")
                .createdAtEpochMs(1700000004000L).build());
        legacy.getExecutions().put("exe-1", ExecutionRecord.builder()
                .executionId("exe-1").taskId("task-2").status(ExecutionStatus.RUNNING)
                .attempt(1).version(1L).createdAtEpochMs(1700000005000L).updatedAtEpochMs(1700000005000L).build());
        legacy.getLeases().put("lease-1", LeaseRecord.builder()
                .leaseId("lease-1").executionId("exe-1").workerId("worker-1").fencingToken(4L)
                .acquiredAtEpochMs(1700000005000L).expiresAtEpochMs(1700000065000L).build());
        legacy.getFleetNodes().put("node-1", FleetNodeRecord.builder()
                .nodeId("node-1").displayName("Legacy Edge").topology(FleetTopology.FLEET_EDGE)
                .status(FleetNodeStatus.ACTIVE).joinedAtEpochMs(1700000006000L).build());
        legacy.getEvents().add(HarnessEventRecord.builder()
                .seq(1L).eventId("evt-legacy-1").harnessId(harnessId)
                .entityType("TASK").entityId("task-1").eventType("task.created")
                .entityVersion(1L).writerEpoch(7L).actor("human:owner")
                .timestampEpochMs(1700000000000L).payloadJson("{\"title\":\"Migrated Task 1\"}").build());
        legacy.getEvents().add(HarnessEventRecord.builder()
                .seq(2L).eventId("evt-legacy-2").harnessId(harnessId)
                .entityType("DECISION").entityId("dec-1").eventType("decision.resolved")
                .entityVersion(2L).writerEpoch(7L).actor("human:owner")
                .timestampEpochMs(1700000002000L).payloadJson("{\"status\":\"ACCEPTED\"}").build());

        String legacyJson = HarnessJson.toJson(legacy);
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE ai4j_harness_state ("
                    + "harness_id VARCHAR(255) PRIMARY KEY, "
                    + "version BIGINT NOT NULL, "
                    + "state_json CLOB NOT NULL, "
                    + "updated_at BIGINT NOT NULL)");
            st.execute("CREATE TABLE ai4j_harness_writer_epoch ("
                    + "harness_id VARCHAR(255) PRIMARY KEY, "
                    + "writer_epoch BIGINT NOT NULL, "
                    + "holder_node_id VARCHAR(255), "
                    + "acquired_at BIGINT NOT NULL)");
            try (PreparedStatement insState = conn.prepareStatement(
                    "INSERT INTO ai4j_harness_state (harness_id, version, state_json, updated_at) VALUES (?, ?, ?, ?)")) {
                insState.setString(1, harnessId);
                insState.setLong(2, 9L);
                insState.setString(3, legacyJson);
                insState.setLong(4, 1700000100000L);
                insState.executeUpdate();
            }
            try (PreparedStatement insEpoch = conn.prepareStatement(
                    "INSERT INTO ai4j_harness_writer_epoch (harness_id, writer_epoch, holder_node_id, acquired_at) "
                            + "VALUES (?, ?, ?, ?)")) {
                insEpoch.setString(1, harnessId);
                insEpoch.setLong(2, 7L);
                insEpoch.setString(3, "legacy-node-1");
                insEpoch.setLong(4, 1700000090000L);
                insEpoch.executeUpdate();
            }
        }

        // First boot automatically migrates legacy rows once.
        JdbcHarnessStore store1 = new JdbcHarnessStore(ds, harnessId);
        try {
            HarnessCommandGateway gw = new HarnessCommandGateway(store1);
            Assert.assertEquals("Migrated Task 1", gw.getTask("task-1").getTitle());
            Assert.assertEquals(TaskStatus.DONE, gw.getTask("task-1").getStatus());
            Assert.assertEquals("Migrated Task 2", gw.getTask("task-2").getTitle());
            Assert.assertEquals(1, gw.listDecisionsInScope(null).size());
            Assert.assertEquals(1, gw.listFactsInScope(null).size());
            Assert.assertEquals(1, gw.listRelations().size());
            Assert.assertNotNull(store1.getEntity(HarnessEntityIndex.TYPE_WORK, "work-1"));
            Assert.assertNotNull(store1.getLease("lease-1"));
            Assert.assertNotNull(store1.getNode("node-1"));
            Assert.assertEquals(2, store1.listEventsSince(0L, 50).size());

            WriterEpochFence epoch = store1.currentWriterEpoch();
            Assert.assertEquals(7L, epoch.getEpoch());
            Assert.assertEquals("legacy-node-1", epoch.getHolderNodeId());

            // Perform new incremental writes after migration.
            gw.createTask(HarnessTaskSpec.builder().taskId("task-3").title("Post-migration task").build());
            gw.updateTask("task-2", "Migrated Task 2 Edited", null, null, null);

            // Legacy table MUST remain completely untouched as a read-only backup.
            try (Connection conn = ds.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "SELECT version, state_json FROM ai4j_harness_state WHERE harness_id = ?")) {
                ps.setString(1, harnessId);
                try (ResultSet rs = ps.executeQuery()) {
                    Assert.assertTrue(rs.next());
                    Assert.assertEquals(9L, rs.getLong("version"));
                    Assert.assertEquals(legacyJson, rs.getString("state_json"));
                }
            }
        } finally {
            store1.close();
        }

        // Second boot & explicit migrateLegacyState() must be idempotent with zero duplicate events/entities.
        JdbcHarnessStore store2 = new JdbcHarnessStore(ds, harnessId);
        try {
            LegacyStateMigrator.MigrationReport report = store2.migrateLegacyState();
            Assert.assertTrue(report.isLegacyTablePresent());
            Assert.assertTrue(report.isAlreadyMigrated());
            Assert.assertFalse(report.isMigrated());

            HarnessCommandGateway gw2 = new HarnessCommandGateway(store2);
            Assert.assertEquals(3, gw2.listTasks().size());
            Assert.assertEquals("Migrated Task 2 Edited", gw2.getTask("task-2").getTitle());
            Assert.assertEquals(4, store2.listEventsSince(0L, 50).size());
        } finally {
            store2.close();
        }

        // F-01 negative check: a second tenant opening the same harnessId MUST receive zero legacy rows
        // and explicit migrateLegacyState() MUST fail closed with TENANT_MISMATCH.
        JdbcHarnessStore otherForTenant = JdbcHarnessStore.forTenant(ds, "tenant-other", harnessId);
        try {
            HarnessCommandGateway otherGw = new HarnessCommandGateway(otherForTenant);
            Assert.assertEquals(0, otherGw.listTasks().size());
            Assert.assertEquals(0, otherGw.listDecisionsInScope(null).size());
            Assert.assertEquals(0, otherGw.listFactsInScope(null).size());
            Assert.assertEquals(0, otherGw.listRelations().size());
            Assert.assertEquals(0, otherForTenant.listNodes(null).size());
            Assert.assertEquals(0, otherForTenant.listEventsSince(0L, 50).size());
            try {
                otherForTenant.migrateLegacyState();
                Assert.fail("non-owner tenant migrateLegacyState() must fail closed");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(TenantContext.ERROR_TENANT_MISMATCH, expected.getErrorCode());
            }
        } finally {
            otherForTenant.close();
        }

        try (TenantContext.Scope ignored = TenantContext.open("tenant-other-2")) {
            JdbcHarnessStore multiOther = JdbcHarnessStore.multiTenant(ds, harnessId);
            try {
                Assert.assertEquals(0, new HarnessCommandGateway(multiOther).listTasks().size());
                Assert.assertEquals(0, multiOther.listEventsSince(0L, 50).size());
            } finally {
                multiOther.close();
            }
            JdbcHarnessStore builderOther = JdbcHarnessStore.builder()
                    .dataSource(ds)
                    .tenantId("tenant-other-2")
                    .harnessId(harnessId)
                    .autoMigrateLegacyState(true)
                    .build();
            try {
                Assert.assertEquals(0, new HarnessCommandGateway(builderOther).listTasks().size());
                Assert.assertEquals(0, builderOther.listEventsSince(0L, 50).size());
            } finally {
                builderOther.close();
            }
        }
    }

    @Test
    public void optimisticLockAdvancesEntityVersionOnCheckpointEscalateAndCompatUpdate() {
        JdbcDataSource ds = newH2("inc_opt_advance");
        JdbcHarnessStore store = new JdbcHarnessStore(ds, "opt-advance-harness");
        try {
            HarnessCommandGateway gateway = new HarnessCommandGateway(store);
            HarnessActor human = HarnessActor.human("owner-1");
            gateway.createTask(HarnessTaskSpec.builder().taskId("t-opt").title("Opt Task").build(), human);
            gateway.transitionTask("t-opt", TaskStatus.ACTIVE, null, human);
            ExecutionRecord exe = gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-opt").taskId("t-opt").build(), human);
            Assert.assertEquals(1L, exe.getVersion());
            Assert.assertEquals(1L, store.getEntity(HarnessEntityIndex.TYPE_EXECUTION, "exe-opt").getEntityVersion());

            // recordCheckpoint MUST strictly advance ExecutionRecord version & entity_version (1 -> 2).
            gateway.recordCheckpoint("exe-opt", "cp-1", Collections.<String, Object>singletonMap("step", 1), human);
            HarnessEntityRecord afterCp = store.getEntity(HarnessEntityIndex.TYPE_EXECUTION, "exe-opt");
            Assert.assertEquals(2L, afterCp.getEntityVersion());
            Assert.assertEquals(2L, afterCp.decode(ExecutionRecord.class).getVersion());
            assertStaleOptimisticUpdateRejected(store, afterCp, 1L);

            // escalate(createWait=true) MUST strictly advance ExecutionRecord version & entity_version (2 -> 3).
            EscalationRecord esc = gateway.escalate(HarnessEscalateSpec.builder()
                    .escalationId("esc-opt")
                    .taskId("t-opt")
                    .executionId("exe-opt")
                    .question("Approve?")
                    .createWait(true)
                    .build(), human);
            Assert.assertNotNull(esc.getWaitId());
            HarnessEntityRecord afterEsc = store.getEntity(HarnessEntityIndex.TYPE_EXECUTION, "exe-opt");
            Assert.assertEquals(3L, afterEsc.getEntityVersion());
            Assert.assertEquals(3L, afterEsc.decode(ExecutionRecord.class).getVersion());
            assertStaleOptimisticUpdateRejected(store, afterEsc, 2L);

            // syncIncrementalDelta via store.update() MUST advance entity_version on unversioned POJOs (WaitRecord 1 -> 2).
            final String waitId = esc.getWaitId();
            HarnessEntityRecord waitBefore = store.getEntity(HarnessEntityIndex.TYPE_WAIT, waitId);
            Assert.assertEquals(1L, waitBefore.getEntityVersion());
            store.update(new HarnessStateMutation() {
                @Override
                public HarnessState apply(HarnessState state) {
                    WaitRecord w = state.getWaits().get(waitId);
                    w.setStatus(WaitStatus.DELIVERED);
                    w.setResolvedAtEpochMs(HarnessSupport.now());
                    return state;
                }
            });
            HarnessEntityRecord waitAfter = store.getEntity(HarnessEntityIndex.TYPE_WAIT, waitId);
            Assert.assertEquals(2L, waitAfter.getEntityVersion());
            assertStaleOptimisticUpdateRejected(store, waitAfter, 1L);
        } finally {
            store.close();
        }
    }

    @Test
    public void dedicatedTableEntitiesClearOnRebuildAndNeverResurrectFromShadowRows() throws Exception {
        JdbcDataSource ds = newH2("inc_dedicated");
        JdbcHarnessStore store = new JdbcHarnessStore(ds, "ded-harness");
        try {
            RelationRecord rel = RelationRecord.builder()
                    .relationId("rel-ev-1")
                    .type(RelationType.DEPENDS_ON)
                    .fromKind(EntityKind.TASK).fromId("task-b")
                    .toKind(EntityKind.TASK).toId("task-a")
                    .createdAtEpochMs(1700000001000L)
                    .build();
            LeaseRecord lease = LeaseRecord.builder()
                    .leaseId("lease-ev-1")
                    .executionId("exe-1")
                    .workerId("worker-1")
                    .fencingToken(1L)
                    .acquiredAtEpochMs(1700000002000L)
                    .expiresAtEpochMs(1700000062000L)
                    .build();
            FleetNodeRecord node = FleetNodeRecord.builder()
                    .nodeId("node-ev-1")
                    .displayName("Edge 1")
                    .topology(FleetTopology.FLEET_EDGE)
                    .status(FleetNodeStatus.ACTIVE)
                    .joinedAtEpochMs(1700000003000L)
                    .build();

            MutationReceipt r1 = store.appendEventAndProject(HarnessEventRecord.builder()
                    .entityType(HarnessEntityIndex.TYPE_RELATION)
                    .entityId("rel-ev-1")
                    .eventType("relation.created")
                    .expectedVersion(0L)
                    .payloadJson(HarnessJson.toJson(rel))
                    .build());
            Assert.assertEquals(MutationReceipt.Outcome.APPLIED, r1.getOutcome());
            Assert.assertEquals(1L, r1.getEntityVersion());

            // Update lease v1 -> v2 via appendEventAndProject with CAS expectedVersion=1.
            MutationReceipt l1 = store.appendEventAndProject(HarnessEventRecord.builder()
                    .entityType(HarnessEntityIndex.TYPE_LEASE)
                    .entityId("lease-ev-1")
                    .eventType("lease.acquired")
                    .expectedVersion(0L)
                    .payloadJson(HarnessJson.toJson(lease))
                    .build());
            Assert.assertEquals(MutationReceipt.Outcome.APPLIED, l1.getOutcome());
            lease.setFencingToken(2L);
            MutationReceipt l2 = store.appendEventAndProject(HarnessEventRecord.builder()
                    .entityType(HarnessEntityIndex.TYPE_LEASE)
                    .entityId("lease-ev-1")
                    .eventType("lease.renewed")
                    .expectedVersion(1L)
                    .payloadJson(HarnessJson.toJson(lease))
                    .build());
            Assert.assertEquals(MutationReceipt.Outcome.APPLIED, l2.getOutcome());
            Assert.assertEquals(2L, l2.getEntityVersion());
            // Stale expectedVersion=1 on dedicated lease table must return VERSION_CONFLICT.
            MutationReceipt lStale = store.appendEventAndProject(HarnessEventRecord.builder()
                    .entityType(HarnessEntityIndex.TYPE_LEASE)
                    .entityId("lease-ev-1")
                    .eventType("lease.renewed")
                    .expectedVersion(1L)
                    .payloadJson(HarnessJson.toJson(lease))
                    .build());
            Assert.assertEquals(MutationReceipt.Outcome.VERSION_CONFLICT, lStale.getOutcome());

            MutationReceipt n1 = store.appendEventAndProject(HarnessEventRecord.builder()
                    .entityType(HarnessEntityIndex.TYPE_FLEET_NODE)
                    .entityId("node-ev-1")
                    .eventType("fleet.node_joined")
                    .expectedVersion(0L)
                    .payloadJson(HarnessJson.toJson(node))
                    .build());
            Assert.assertEquals(MutationReceipt.Outcome.APPLIED, n1.getOutcome());

            // Verify ZERO shadow rows exist in ai4j_harness_entities for dedicated types.
            try (Connection conn = ds.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "SELECT COUNT(*) FROM ai4j_harness_entities "
                                 + "WHERE entity_type IN ('RELATION','LEASE','FLEET_NODE')")) {
                try (ResultSet rs = ps.executeQuery()) {
                    Assert.assertTrue(rs.next());
                    Assert.assertEquals("dedicated types must never create shadow rows in ai4j_harness_entities",
                            0, rs.getInt(1));
                }
            }

            // Delete all three via store.update() and confirm load() does NOT resurrect any of them.
            store.update(new HarnessStateMutation() {
                @Override
                public HarnessState apply(HarnessState state) {
                    state.getRelations().remove("rel-ev-1");
                    state.getLeases().remove("lease-ev-1");
                    state.getFleetNodes().remove("node-ev-1");
                    return state;
                }
            });
            HarnessState afterDelete = store.load();
            Assert.assertTrue("deleted relation must not resurrect", afterDelete.getRelations().isEmpty());
            Assert.assertTrue("deleted lease must not resurrect", afterDelete.getLeases().isEmpty());
            Assert.assertTrue("deleted node must not resurrect", afterDelete.getFleetNodes().isEmpty());
            Assert.assertNull(store.getRelation("rel-ev-1"));
            Assert.assertNull(store.getLease("lease-ev-1"));
            Assert.assertNull(store.getNode("node-ev-1"));

            // Seed stale rows in dedicated tables that have NO backing events, then run rebuildEntitiesFromEvents().
            store.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                @Override
                public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                    ctx.insertRelation(RelationRecord.builder()
                            .relationId("rel-stale")
                            .type(RelationType.DEPENDS_ON)
                            .fromKind(EntityKind.TASK).fromId("x")
                            .toKind(EntityKind.TASK).toId("y")
                            .createdAtEpochMs(HarnessSupport.now())
                            .build());
                    ctx.upsertLease(LeaseRecord.builder()
                            .leaseId("lease-stale").executionId("exe-stale").workerId("w-stale")
                            .fencingToken(9L).acquiredAtEpochMs(HarnessSupport.now())
                            .expiresAtEpochMs(HarnessSupport.now() + 60_000L).build(),
                            null, null, null, 0, null);
                    ctx.upsertNode(FleetNodeRecord.builder()
                            .nodeId("node-stale").displayName("Stale Node")
                            .topology(FleetTopology.FLEET_EDGE).status(FleetNodeStatus.ACTIVE)
                            .joinedAtEpochMs(HarnessSupport.now()).build());
                    return null;
                }
            });
            Assert.assertNotNull(store.getRelation("rel-stale"));
            Assert.assertNotNull(store.getLease("lease-stale"));
            Assert.assertNotNull(store.getNode("node-stale"));

            store.rebuildEntitiesFromEvents();
            Assert.assertNull("rebuild must clear stale relation row", store.getRelation("rel-stale"));
            Assert.assertNull("rebuild must clear stale lease row", store.getLease("lease-stale"));
            Assert.assertNull("rebuild must clear stale node row", store.getNode("node-stale"));
            Assert.assertNotNull("rebuild must restore event-backed relation", store.getRelation("rel-ev-1"));
            Assert.assertNotNull("rebuild must restore event-backed lease", store.getLease("lease-ev-1"));
            Assert.assertEquals(2L, store.getLease("lease-ev-1").getFencingToken());
            Assert.assertNotNull("rebuild must restore event-backed node", store.getNode("node-ev-1"));
        } finally {
            store.close();
        }
    }

    @Test
    public void concurrentStoreUpdateInWriteTransactionAndAppendEventDoNotDeadlock() throws Exception {
        JdbcDataSource ds = newH2("inc_conc");
        final JdbcHarnessStore store = new JdbcHarnessStore(ds, "conc-harness");
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            final HarnessCommandGateway gateway = new HarnessCommandGateway(store);
            gateway.createTask(HarnessTaskSpec.builder().taskId("task-conc").title("Init").build());

            final int iterations = 20;
            final CountDownLatch startGate = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<Future<?>>();

            futures.add(pool.submit(new Runnable() {
                @Override
                public void run() {
                    awaitLatch(startGate);
                    for (int i = 0; i < iterations; i++) {
                        final int idx = i;
                        store.update(new HarnessStateMutation() {
                            @Override
                            public HarnessState apply(HarnessState state) {
                                TaskRecord t = state.getTasks().get("task-conc");
                                if (t != null) {
                                    t.setGoal("compat-" + idx);
                                }
                                return state;
                            }
                        });
                    }
                }
            }));

            futures.add(pool.submit(new Runnable() {
                @Override
                public void run() {
                    awaitLatch(startGate);
                    for (int i = 0; i < iterations; i++) {
                        gateway.updateTask("task-conc", "inc-" + i, null, null, null);
                    }
                }
            }));

            futures.add(pool.submit(new Runnable() {
                @Override
                public void run() {
                    awaitLatch(startGate);
                    for (int i = 0; i < iterations; i++) {
                        MutationReceipt receipt = store.appendEventAndProject(HarnessEventRecord.builder()
                                .entityType(HarnessEntityIndex.TYPE_TASK)
                                .entityId("task-conc")
                                .eventType("task.note")
                                .payloadJson("{\"plan\":\"evt-" + i + "\"}")
                                .build());
                        Assert.assertEquals(MutationReceipt.Outcome.APPLIED, receipt.getOutcome());
                    }
                }
            }));

            startGate.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
            Assert.assertNotNull(gateway.getTask("task-conc"));
            Assert.assertTrue("expected events from concurrent writers",
                    store.listEventsSince(0L, 100).size() >= iterations * 2);
        } finally {
            pool.shutdownNow();
            store.close();
        }
    }

    private static void assertStaleOptimisticUpdateRejected(JdbcHarnessStore store,
                                                            final HarnessEntityRecord current,
                                                            final long staleExpectedVersion) {
        try {
            store.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                @Override
                public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                    HarnessEntityRecord staleCopy = current.copy();
                    staleCopy.setEntityVersion(staleExpectedVersion + 1L);
                    ctx.updateEntityOptimistic(staleCopy, staleExpectedVersion);
                    return null;
                }
            });
            Assert.fail("expected VERSION_CONFLICT for stale expectedVersion=" + staleExpectedVersion);
        } catch (HarnessConflictException expected) {
            Assert.assertEquals("VERSION_CONFLICT", expected.getErrorCode());
        }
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

    @Test
    public void postgresqlDialectDdlCoversSevenTablesPartialIndexesAndForceRls() {
        List<String> coreDdl = HarnessSqlDialect.POSTGRESQL.coreSchemaDdl();
        String joinedCore = joinSql(coreDdl);
        for (String table : HarnessSqlDialect.allCoreTableNames()) {
            Assert.assertTrue("missing table DDL: " + table, joinedCore.contains("CREATE TABLE IF NOT EXISTS " + table));
        }
        Assert.assertTrue("missing JSONB column in PG DDL", joinedCore.contains("JSONB"));
        Assert.assertTrue("missing PG active entity partial index",
                joinedCore.contains("idx_ai4j_harness_entities_active") && joinedCore.contains("WHERE status IN"));
        Assert.assertTrue("missing PG active lease partial index",
                joinedCore.contains("idx_ai4j_harness_leases_active") && joinedCore.contains("WHERE released_at = 0"));
        Assert.assertTrue("missing bidirectional relation indexes",
                joinedCore.contains("idx_ai4j_harness_relations_from")
                        && joinedCore.contains("idx_ai4j_harness_relations_to"));

        List<String> rlsDdl = HarnessSqlDialect.POSTGRESQL.rlsPolicyDdl();
        Assert.assertEquals("3 statements (ENABLE + FORCE + POLICY) per 7 tables", 21, rlsDdl.size());
        String joinedRls = joinSql(rlsDdl);
        for (String table : HarnessSqlDialect.allCoreTableNames()) {
            Assert.assertTrue(joinedRls.contains("ALTER TABLE " + table + " ENABLE ROW LEVEL SECURITY"));
            Assert.assertTrue(joinedRls.contains("ALTER TABLE " + table + " FORCE ROW LEVEL SECURITY"));
            Assert.assertTrue(joinedRls.contains("p_" + table + "_tenant_isolation"));
        }
        Assert.assertTrue(joinedRls.contains("NULLIF(current_setting('app.tenant_id', true), '')"));
        Assert.assertTrue("H2 must return empty RLS DDL", HarnessSqlDialect.H2.rlsPolicyDdl().isEmpty());
    }

    private static String joinSql(List<String> statements) {
        StringBuilder sb = new StringBuilder();
        for (String s : statements) {
            sb.append(s).append(";\n");
        }
        return sb.toString();
    }

    /**
     * Delegating spy proving incremental hot paths never invoke full-state {@code load()} or {@code update()}.
     */
    static final class NoFullStateStoreSpy implements HarnessIncrementalStore {

        private final HarnessIncrementalStore delegate;
        int loadCalls;
        int updateCalls;

        NoFullStateStoreSpy(HarnessIncrementalStore delegate) {
            this.delegate = delegate;
        }

        int getLoadCalls() {
            return loadCalls;
        }

        int getUpdateCalls() {
            return updateCalls;
        }

        @Override
        public HarnessState load() {
            loadCalls++;
            throw new AssertionError("Hot path unexpectedly called full-state load()");
        }

        @Override
        public HarnessState update(HarnessStateMutation mutation) {
            updateCalls++;
            throw new AssertionError("Hot path unexpectedly called full-state update()");
        }

        @Override public void close() { delegate.close(); }
        @Override public String resolveTenantId() { return delegate.resolveTenantId(); }
        @Override public String getHarnessId() { return delegate.getHarnessId(); }
        @Override public HarnessSqlDialect getDialect() { return delegate.getDialect(); }
        @Override public <T> T inReadTransaction(ReadTransactionAction<T> action) { return delegate.inReadTransaction(action); }
        @Override public <T> T inWriteTransaction(WriteTransactionAction<T> action) { return delegate.inWriteTransaction(action); }
        @Override public HarnessEntityRecord getEntity(String entityType, String entityId) { return delegate.getEntity(entityType, entityId); }
        @Override public List<HarnessEntityRecord> listEntitiesByType(String entityType, String scopeKey, String statusFilter) { return delegate.listEntitiesByType(entityType, scopeKey, statusFilter); }
        @Override public List<HarnessEntityRecord> listEntitiesByTask(String entityType, String taskId) { return delegate.listEntitiesByTask(entityType, taskId); }
        @Override public List<HarnessEntityRecord> listEntitiesByExecution(String entityType, String executionId) { return delegate.listEntitiesByExecution(entityType, executionId); }
        @Override public List<HarnessEntityRecord> listEntitiesByRef(String entityType, String refId) { return delegate.listEntitiesByRef(entityType, refId); }
        @Override public CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType, String scopeKey, String statusFilter, String cursor, int limit) { return delegate.listEntitiesPage(entityType, scopeKey, statusFilter, cursor, limit); }
        @Override public CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType, String statusFilter, String cursor, int limit) { return delegate.listEntitiesPage(entityType, statusFilter, cursor, limit); }
        @Override public RelationRecord getRelation(String relationId) { return delegate.getRelation(relationId); }
        @Override public List<RelationRecord> listRelations(String scopeKey) { return delegate.listRelations(scopeKey); }
        @Override public List<RelationRecord> listRelationsFrom(EntityKind fromKind, String fromId, RelationType type) { return delegate.listRelationsFrom(fromKind, fromId, type); }
        @Override public List<RelationRecord> listRelationsTo(EntityKind toKind, String toId, RelationType type) { return delegate.listRelationsTo(toKind, toId, type); }
        @Override public LeaseRecord getLease(String leaseId) { return delegate.getLease(leaseId); }
        @Override public List<LeaseRecord> listLeasesByExecution(String executionId) { return delegate.listLeasesByExecution(executionId); }
        @Override public LeaseHeartbeatResult heartbeatLease(String executionId, String leaseId, long fencingToken, String workerId, long leaseDurationMillis) { return delegate.heartbeatLease(executionId, leaseId, fencingToken, workerId, leaseDurationMillis); }
        @Override public ClaimedLeaseSlot claimNextReadyLease(LeaseClaimRequest request) { return delegate.claimNextReadyLease(request); }
        @Override public List<ClaimedLeaseSlot> releaseExpiredActiveLeases(long nowEpochMs, int limit) { return delegate.releaseExpiredActiveLeases(nowEpochMs, limit); }
        @Override public void releaseLeaseRow(String leaseId, long releasedAtEpochMs) { delegate.releaseLeaseRow(leaseId, releasedAtEpochMs); }
        @Override public void requeueClaimedLease(ClaimedLeaseSlot slot, long releasedAtEpochMs) { delegate.requeueClaimedLease(slot, releasedAtEpochMs); }
        @Override public HarnessBlobRecord getBlob(String blobId) { return delegate.getBlob(blobId); }
        @Override public HarnessBlobRecord findBlobBySha256(String sha256) { return delegate.findBlobBySha256(sha256); }
        @Override public List<HarnessBlobRecord> listBlobsByEntity(String entityType, String entityId) { return delegate.listBlobsByEntity(entityType, entityId); }
        @Override public void putBlob(HarnessBlobRecord blob) { delegate.putBlob(blob); }
        @Override public FleetNodeRecord getNode(String nodeId) { return delegate.getNode(nodeId); }
        @Override public List<FleetNodeRecord> listNodes(String statusFilter) { return delegate.listNodes(statusFilter); }
        @Override public void upsertNode(FleetNodeRecord node) { delegate.upsertNode(node); }
        @Override public MutationReceipt appendEventAndProject(HarnessEventRecord event) { return delegate.appendEventAndProject(event); }
        @Override public MutationReceipt appendEventAndProject(HarnessEventRecord event, String entityStatus, String entityPayloadJson) { return delegate.appendEventAndProject(event, entityStatus, entityPayloadJson); }
        @Override public List<HarnessEventRecord> listEventsSince(long afterSeq, int limit) { return delegate.listEventsSince(afterSeq, limit); }
        @Override public int rebuildEntitiesFromEvents() { return delegate.rebuildEntitiesFromEvents(); }
        @Override public WriterEpochFence claimWriterEpoch(String nodeId, long expectedEpoch) { return delegate.claimWriterEpoch(nodeId, expectedEpoch); }
        @Override public WriterEpochFence currentWriterEpoch() { return delegate.currentWriterEpoch(); }
    }
}
