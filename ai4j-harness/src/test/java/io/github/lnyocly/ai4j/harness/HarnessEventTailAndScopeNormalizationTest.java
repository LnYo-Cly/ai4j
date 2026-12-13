package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.projection.HarnessProjectionService;
import io.github.lnyocly.ai4j.harness.projection.TaskViewModel;
import io.github.lnyocly.ai4j.harness.projection.WorkViewModel;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * Verifies reverse-tail {@link HarnessCommandGateway#latestEvents(int)} beyond 400 events,
 * Windows path canonicalization in {@link HarnessSupport#normalizeScope(String)}, and
 * batch-indexed {@link HarnessProjectionService} list projections.
 */
public class HarnessEventTailAndScopeNormalizationTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void latestEventsReturnsNewestFourHundredInAscendingOrderOnSqliteAndFileStores() throws Exception {
        Path tmp = tempFolder.newFolder("event-tail").toPath();

        // 1. Embedded SQLite (JdbcHarnessStore)
        HarnessStore sqliteStore = SqliteHarnessStoreFactory.open(
                tmp.resolve("tail.db"), tmp.resolve("native-tmp"), "tenant-tail", "h-tail");
        try {
            verifyLatestEventsTail(sqliteStore, 450, 400);
        } finally {
            sqliteStore.close();
        }

        // 2. Legacy FileHarnessStore
        FileHarnessStore fileStore = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("file-ledger"), "h-file-tail"));
        try {
            verifyLatestEventsTail(fileStore, 430, 400);
        } finally {
            fileStore.close();
        }
    }

    private void verifyLatestEventsTail(HarnessStore store, int totalEvents, int tailLimit) {
        HarnessActor actor = HarnessActor.human("owner");
        HarnessCommandGateway gateway = new HarnessCommandGateway(store, HarnessContract.builder().build(), actor);
        for (int i = 1; i <= totalEvents; i++) {
            gateway.recordEvent("custom.tick", "ent_" + i,
                    HarnessSupport.mapOf("index", Integer.valueOf(i)), actor);
        }

        // Old eventsSince(0L, 400) returns oldest 400 (seq 1..400)
        List<HarnessEventRecord> oldest = gateway.eventsSince(0L, tailLimit);
        Assert.assertEquals(tailLimit, oldest.size());
        Assert.assertEquals(1L, oldest.get(0).getSeq());
        Assert.assertEquals(tailLimit, oldest.get(oldest.size() - 1).getSeq());

        // New latestEvents(400) returns newest 400 in ascending order (seq total-399..total)
        List<HarnessEventRecord> newest = gateway.latestEvents(tailLimit);
        Assert.assertEquals(tailLimit, newest.size());
        long expectedFirstSeq = totalEvents - tailLimit + 1L;
        Assert.assertEquals(expectedFirstSeq, newest.get(0).getSeq());
        Assert.assertEquals((long) totalEvents, newest.get(newest.size() - 1).getSeq());
        Assert.assertEquals("ent_" + totalEvents, newest.get(newest.size() - 1).getEntityId());
        for (int i = 1; i < newest.size(); i++) {
            Assert.assertTrue("latestEvents must stay strictly ascending by seq",
                    newest.get(i).getSeq() > newest.get(i - 1).getSeq());
        }
    }

    @Test
    public void normalizeScopeCanonicalizesWindowsSlashesAndDriveLetterWithoutBreakingLogicalScopes() throws Exception {
        Assert.assertNull(HarnessSupport.normalizeScope(null));
        Assert.assertNull(HarnessSupport.normalizeScope("   "));
        Assert.assertEquals("C:/Projects/ai4j-sdk", HarnessSupport.normalizeScope("c:\\Projects\\ai4j-sdk"));
        Assert.assertEquals("C:/Projects/ai4j-sdk", HarnessSupport.normalizeScope("c:/Projects/ai4j-sdk/"));
        Assert.assertEquals("C:/Projects/ai4j-sdk", HarnessSupport.normalizeScope("C:\\Projects\\ai4j-sdk\\"));
        Assert.assertEquals("C:/", HarnessSupport.normalizeScope("c:\\"));
        Assert.assertEquals("//fileserver/share/repo", HarnessSupport.normalizeScope("\\\\fileserver\\share\\repo\\"));
        Assert.assertEquals("/Users/alice/repo", HarnessSupport.normalizeScope("/Users/alice/repo"));
        Assert.assertEquals("doc-scope", HarnessSupport.normalizeScope("doc-scope"));
        Assert.assertEquals("ns:logical", HarnessSupport.normalizeScope("ns:logical"));

        Path tmp = tempFolder.newFolder("scope-norm").toPath();
        HarnessStore store = SqliteHarnessStoreFactory.open(
                tmp.resolve("scope.db"), tmp.resolve("native-tmp"), "tenant-scope", "h-scope");
        try {
            HarnessActor human = HarnessActor.human("owner");
            HarnessCommandGateway gw = new HarnessCommandGateway(store, HarnessContract.builder().build(), human);
            TaskRecord created = gw.createTask(HarnessTaskSpec.builder()
                    .title("Windows scoped task")
                    .scopeKey("c:\\Workspace\\MyApp\\")
                    .build(), human);
            Assert.assertEquals("C:/Workspace/MyApp", created.getScopeKey());

            // Querying with uppercase forward-slash or lowercase backslash must find the same task
            Assert.assertEquals(1, gw.listTasks("C:/Workspace/MyApp").size());
            Assert.assertEquals(1, gw.listTasks("c:/Workspace/MyApp/").size());
            Assert.assertEquals(1, gw.listTasks("C:\\Workspace\\MyApp").size());
        } finally {
            store.close();
        }
    }

    @Test
    public void batchProjectionListTasksAndListWorksMatchSingleEntityViews() throws Exception {
        Path tmp = tempFolder.newFolder("proj-batch").toPath();
        HarnessStore store = SqliteHarnessStoreFactory.open(
                tmp.resolve("proj.db"), tmp.resolve("native-tmp"), "tenant-proj", "h-proj");
        try {
            HarnessActor human = HarnessActor.human("owner");
            HarnessActor agent = HarnessActor.agent("worker-1");
            HarnessContract contract = HarnessContract.builder()
                    .requiresApprovedReview(false)
                    .requiresCompletionEvidence(false)
                    .build();
            HarnessCommandGateway gw = new HarnessCommandGateway(store, contract, human);
            String scope = "C:/Workspaces/batch-proj";

            WorkRecord w1 = gw.createWork("work_b1", scope, "Batch Work 1", "Goal 1", null, human);
            WorkRecord w2 = gw.createWork("work_b2", scope, "Batch Work 2", "Goal 2", null, human);

            TaskRecord t1 = gw.createTask(HarnessTaskSpec.builder().scopeKey(scope).workId(w1.getWorkId()).title("Task 1").build(), human);
            TaskRecord t2 = gw.createTask(HarnessTaskSpec.builder().scopeKey(scope).workId(w1.getWorkId()).title("Task 2").build(), human);
            TaskRecord t3 = gw.createTask(HarnessTaskSpec.builder().scopeKey(scope).workId(w2.getWorkId()).title("Task 3").build(), human);

            ExecutionRecord e1 = gw.createExecution(HarnessExecutionSpec.builder().taskId(t1.getTaskId()).scopeKey(scope).build(), agent);
            e1 = gw.claimExecution(e1.getExecutionId(), "worker-1", 60_000L);
            gw.recordEvidence(HarnessEvidenceSpec.builder()
                    .taskId(t1.getTaskId()).executionId(e1.getExecutionId()).scopeKey(scope)
                    .kind("test").location("surefire").summary("ok").build(), agent);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(e1.getExecutionId()).leaseId(e1.getLeaseId()).fencingToken(e1.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED).outputText("done").build());
            SubmissionRecord sub1 = gw.submitTask(t1.getTaskId(), e1.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("done").build(), agent);
            gw.completeTask(t1.getTaskId(), sub1.getSubmissionId(), human);

            gw.escalate(t2.getTaskId(), null, "Need decision", Collections.singletonList("yes"), "yes", "blocked", "owner", agent);

            HarnessProjectionService proj = new HarnessProjectionService(gw);
            List<TaskViewModel> listedTasks = proj.listTasks("c:\\Workspaces\\batch-proj", human);
            Assert.assertEquals(3, listedTasks.size());
            for (TaskViewModel batchView : listedTasks) {
                TaskViewModel singleView = proj.projectTask(batchView.getTaskId(), human);
                Assert.assertEquals(singleView.getStatus(), batchView.getStatus());
                Assert.assertEquals(singleView.getEvidenceCount(), batchView.getEvidenceCount());
                Assert.assertEquals(singleView.getOpenEscalationCount(), batchView.getOpenEscalationCount());
                Assert.assertEquals(singleView.getLatestSubmissionId(), batchView.getLatestSubmissionId());
                Assert.assertEquals(singleView.getActiveExecutionId(), batchView.getActiveExecutionId());
            }

            List<WorkViewModel> listedWorks = proj.listWorks(scope, human);
            Assert.assertEquals(2, listedWorks.size());
            for (WorkViewModel batchWork : listedWorks) {
                WorkViewModel singleWork = proj.projectWork(batchWork.getWorkId(), human);
                Assert.assertEquals(singleWork.getTotalTasks(), batchWork.getTotalTasks());
                Assert.assertEquals(singleWork.getCompletedTasks(), batchWork.getCompletedTasks());
                Assert.assertEquals(singleWork.getOpenEscalations(), batchWork.getOpenEscalations());
                Assert.assertEquals(singleWork.getProgressRatio(), batchWork.getProgressRatio(), 0.0001d);
            }
            Assert.assertNotNull(t3);
        } finally {
            store.close();
        }
    }
}
