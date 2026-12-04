package io.github.lnyocly.ai4j.harness;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.UUID;

public class HarnessControlPlaneProtocolTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void parsesProtocolVersionsAndFormatsUpgradeGuidance() {
        Assert.assertEquals(1, HarnessControlPlaneProtocol.parseProtocolVersion("1"));
        Assert.assertEquals(2, HarnessControlPlaneProtocol.parseProtocolVersion("v2"));
        Assert.assertEquals(3, HarnessControlPlaneProtocol.parseProtocolVersion("V3.4"));
        Assert.assertEquals(-1, HarnessControlPlaneProtocol.parseProtocolVersion(null));
        Assert.assertEquals(-1, HarnessControlPlaneProtocol.parseProtocolVersion(""));
        Assert.assertEquals(-1, HarnessControlPlaneProtocol.parseProtocolVersion("0"));
        Assert.assertEquals(-1, HarnessControlPlaneProtocol.parseProtocolVersion("-1"));
        Assert.assertEquals(-1, HarnessControlPlaneProtocol.parseProtocolVersion("abc"));

        Assert.assertTrue(HarnessControlPlaneProtocol.isSupportedProtocolVersion(1, 1));
        Assert.assertTrue(HarnessControlPlaneProtocol.isSupportedProtocolVersion(2, 1));
        Assert.assertFalse(HarnessControlPlaneProtocol.isSupportedProtocolVersion(1, 2));
        Assert.assertFalse(HarnessControlPlaneProtocol.isSupportedProtocolVersion(-1, 1));

        String guidance = HarnessControlPlaneProtocol.upgradeGuidance(1, 2);
        Assert.assertTrue(guidance.contains(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION));
        Assert.assertTrue(guidance.contains("2"));
    }

    @Test
    public void paginatesWorksExecutionsAndReadsSubmissionOnJdbcAndFileStores() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:cp_proto_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        JdbcHarnessStore jdbcStore = JdbcHarnessStore.forTenant(ds, "tenant-a", "cp-proto");
        verifyReadHelpers(new HarnessCommandGateway(jdbcStore));

        FileHarnessStore fileStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(temporaryFolder.newFolder("file-cp-proto").toPath())
                .harnessId("cp-proto-file")
                .build());
        verifyReadHelpers(new HarnessCommandGateway(fileStore));
    }

    private void verifyReadHelpers(HarnessCommandGateway gateway) {
        try {
            HarnessActor owner = HarnessActor.human("owner-1");
            WorkRecord w1 = gateway.createWork(null, "scope-a", "Work A1", "Goal A1", null, owner);
            WorkRecord w2 = gateway.createWork(null, "scope-a", "Work A2", "Goal A2", null, owner);
            gateway.createWork(null, "scope-b", "Work B1", "Goal B1", null, owner);

            CursorPage<WorkRecord> firstWorkPage = gateway.listWorksPage("scope-a", WorkStatus.OPEN, null, 1);
            Assert.assertEquals(1, firstWorkPage.size());
            Assert.assertTrue(firstWorkPage.isHasMore());
            Assert.assertNotNull(firstWorkPage.getNextCursor());

            CursorPage<WorkRecord> secondWorkPage = gateway.listWorksPage(
                    "scope-a", WorkStatus.OPEN, firstWorkPage.getNextCursor(), 1);
            Assert.assertEquals(1, secondWorkPage.size());
            Assert.assertFalse(secondWorkPage.isHasMore());
            Assert.assertNotEquals(firstWorkPage.getItems().get(0).getWorkId(),
                    secondWorkPage.getItems().get(0).getWorkId());
            Assert.assertTrue(w1.getWorkId().equals(firstWorkPage.getItems().get(0).getWorkId())
                    || w2.getWorkId().equals(firstWorkPage.getItems().get(0).getWorkId()));

            TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                    .scopeKey("scope-a")
                    .workId(w1.getWorkId())
                    .title("Task 1")
                    .build(), owner);
            ExecutionRecord e1 = gateway.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey("scope-a")
                    .taskId(task.getTaskId())
                    .inputSummary("Exec 1")
                    .build(), owner);
            gateway.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey("scope-b")
                    .inputSummary("Exec B")
                    .build(), owner);

            CursorPage<ExecutionRecord> execPage = gateway.listExecutionsPage(
                    "scope-a", ExecutionStatus.READY, null, 10);
            Assert.assertEquals(1, execPage.size());
            Assert.assertEquals(e1.getExecutionId(), execPage.getItems().get(0).getExecutionId());

            SubmissionRecord sub = gateway.submitTask(task.getTaskId(), e1.getExecutionId(),
                    HarnessSubmissionSpec.builder()
                            .completionClaim("done")
                            .build(), HarnessActor.agent("worker-1"));
            SubmissionRecord loaded = gateway.getSubmission(sub.getSubmissionId());
            Assert.assertNotNull(loaded);
            Assert.assertEquals(sub.getSubmissionId(), loaded.getSubmissionId());
            Assert.assertEquals("worker-1", loaded.getSubmitter().getId());
            Assert.assertNull(gateway.getSubmission("missing-sub"));
        } finally {
            gateway.close();
        }
    }
}
