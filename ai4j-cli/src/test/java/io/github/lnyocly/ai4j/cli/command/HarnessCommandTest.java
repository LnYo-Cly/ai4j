package io.github.lnyocly.ai4j.cli.command;

import io.github.lnyocly.ai4j.cli.Ai4jCli;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.FileToJdbcHarnessMigrator;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.LeaseClaimRequest;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.tui.StreamsTerminalIO;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class HarnessCommandTest {

    @Test
    public void migrateDryRunInspectsWithoutWritingToTarget() throws Exception {
        Path workspace = createPopulatedStandaloneWorkspace("h-cli-dry");
        String h2Url = "jdbc:h2:mem:cli_mig_dry_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = new Ai4jCli().run(new String[]{
                "harness", "migrate",
                "--from", workspace.toString(),
                "--to-jdbc", h2Url,
                "--tenant", "tenant-dry",
                "--user", "sa",
                "--dry-run",
                "--json"
        }, new ByteArrayInputStream(new byte[0]), out, err);

        Assert.assertEquals("stderr=" + err.toString("UTF-8"), 0, exit);
        FileToJdbcHarnessMigrator.MigrationReport report = HarnessJson.fromJson(
                out.toString("UTF-8").trim(), FileToJdbcHarnessMigrator.MigrationReport.class);
        Assert.assertTrue(report.isDryRun());
        Assert.assertFalse(report.isMigrated());
        Assert.assertTrue(report.isVerified());
        Assert.assertEquals("tenant-dry", report.getTenantId());
        Assert.assertEquals("h-cli-dry", report.getHarnessId());
        Assert.assertEquals(2, report.getSourceTasks());
        Assert.assertEquals(1, report.getSourceWorks());
        Assert.assertEquals(1, report.getSourceDecisions());
        Assert.assertEquals(1, report.getSourceFacts());
        Assert.assertEquals(1, report.getSourceExecutions());
        Assert.assertTrue(report.getSourceEvents() > 0);

        // Verify dry-run performed zero DDL / writes against target H2.
        try (Connection conn = DriverManager.getConnection(h2Url, "sa", "");
             ResultSet tables = conn.getMetaData().getTables(null, null, "AI4J_HARNESS_HEADS", null)) {
            Assert.assertFalse("dry-run must not create tables", tables.next());
        }
    }

    @Test
    public void migrateEndToEndRoundTripAndIdempotentRerun() throws Exception {
        Path workspace = createPopulatedStandaloneWorkspace("h-cli-live");
        String h2Url = "jdbc:h2:mem:cli_mig_live_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";

        Map<String, String> env = new HashMap<String, String>();
        env.put("TEST_DB_PASS", "");

        ByteArrayOutputStream out1 = new ByteArrayOutputStream();
        ByteArrayOutputStream err1 = new ByteArrayOutputStream();
        StreamsTerminalIO terminal1 = new StreamsTerminalIO(new ByteArrayInputStream(new byte[0]), out1, err1);
        HarnessCommand command = new HarnessCommand(env, workspace);
        int exit1 = command.run(Arrays.asList(
                "migrate",
                "--from", ".ai4j/harness",
                "--to-jdbc", h2Url,
                "--tenant", "tenant-cloud",
                "--user", "sa",
                "--password-env", "TEST_DB_PASS",
                "--json"
        ), terminal1);
        terminal1.close();

        Assert.assertEquals("stderr=" + err1.toString("UTF-8"), 0, exit1);
        FileToJdbcHarnessMigrator.MigrationReport first = HarnessJson.fromJson(
                out1.toString("UTF-8").trim(), FileToJdbcHarnessMigrator.MigrationReport.class);
        Assert.assertFalse(first.isDryRun());
        Assert.assertTrue(first.isMigrated());
        Assert.assertFalse(first.isAlreadyMigrated());
        Assert.assertTrue(first.isVerified());
        Assert.assertTrue(first.getInsertedEntities() > 0);
        Assert.assertTrue(first.getInsertedEvents() > 0);
        Assert.assertEquals(1, first.getEnqueuedReadySlots());

        // Verify migrated JDBC ledger directly & claim the READY execution.
        DriverManagerDataSource ds = new DriverManagerDataSource(h2Url, "sa", "");
        JdbcHarnessStore targetStore = JdbcHarnessStore.forTenant(ds, "tenant-cloud", "h-cli-live");
        try {
            HarnessCommandGateway targetGw = new HarnessCommandGateway(targetStore);
            Assert.assertEquals(2, targetGw.listTasks().size());
            Assert.assertNotNull(targetGw.getWork("work-cli-1"));
            Assert.assertEquals(1, targetGw.currentWriterEpoch().getEpoch());

            ExecutionRecord claimed = targetGw.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("worker-cloud-1")
                    .workerTags(Collections.singletonList("gpu"))
                    .leaseDurationMillis(30_000L)
                    .build());
            Assert.assertNotNull("migrated READY execution should be claimable immediately", claimed);
            Assert.assertEquals("exe-cli-1", claimed.getExecutionId());
        } finally {
            targetStore.close();
        }

        // Second run must be an idempotent no-op with 0 duplicate inserts.
        ByteArrayOutputStream out2 = new ByteArrayOutputStream();
        ByteArrayOutputStream err2 = new ByteArrayOutputStream();
        StreamsTerminalIO terminal2 = new StreamsTerminalIO(new ByteArrayInputStream(new byte[0]), out2, err2);
        int exit2 = command.run(Arrays.asList(
                "migrate",
                "--from", workspace.toString(),
                "--to-jdbc", h2Url,
                "--tenant", "tenant-cloud",
                "--user", "sa",
                "--password-env", "TEST_DB_PASS",
                "--json"
        ), terminal2);
        terminal2.close();

        Assert.assertEquals("stderr=" + err2.toString("UTF-8"), 0, exit2);
        FileToJdbcHarnessMigrator.MigrationReport second = HarnessJson.fromJson(
                out2.toString("UTF-8").trim(), FileToJdbcHarnessMigrator.MigrationReport.class);
        Assert.assertTrue(second.isVerified());
        Assert.assertTrue(second.isAlreadyMigrated());
        Assert.assertFalse(second.isMigrated());
        Assert.assertEquals(0, second.getInsertedEntities());
        Assert.assertEquals(0, second.getInsertedEvents());
        Assert.assertEquals(0, second.getInsertedRelations());
    }

    @Test
    public void usageErrorsAndSecretMasking() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = new Ai4jCli().run(new String[]{"harness", "migrate"},
                new ByteArrayInputStream(new byte[0]), out, err);
        Assert.assertEquals(2, exit);

        Assert.assertEquals("jdbc:postgresql://host:5432/db?user=u&password=***&ssl=true",
                HarnessCommand.sanitizeJdbcUrl("jdbc:postgresql://host:5432/db?user=u&password=superSecret123&ssl=true"));

        // Failure error output must never leak the configured password.
        Path emptyDir = Files.createTempDirectory("ai4j-cli-empty-");
        ByteArrayOutputStream outErr = new ByteArrayOutputStream();
        ByteArrayOutputStream errErr = new ByteArrayOutputStream();
        int failExit = new Ai4jCli().run(new String[]{
                "harness", "migrate",
                "--from", emptyDir.toString(),
                "--to-jdbc", "jdbc:h2:mem:unused",
                "--password", "TOP_SECRET_PASS_999"
        }, new ByteArrayInputStream(new byte[0]), outErr, errErr);
        Assert.assertEquals(1, failExit);
        String combined = outErr.toString(StandardCharsets.UTF_8.name())
                + errErr.toString(StandardCharsets.UTF_8.name());
        Assert.assertFalse("password leaked in CLI output", combined.contains("TOP_SECRET_PASS_999"));
    }

    private Path createPopulatedStandaloneWorkspace(String harnessId) throws Exception {
        Path workspace = Files.createTempDirectory("ai4j-cli-mig-src-");
        Path harnessDir = workspace.resolve(".ai4j").resolve("harness");
        FileHarnessStore fileStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(harnessDir)
                .harnessId(harnessId)
                .build());
        try {
            HarnessCommandGateway gw = new HarnessCommandGateway(fileStore);
            HarnessActor human = HarnessActor.human("ops-1");
            WorkRecord work = gw.createWork("work-cli-1", "scope-a", "Cloud Migration Work",
                    "Move local ledger to PG", null, human);
            TaskRecord t1 = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-cli-1")
                    .scopeKey("scope-a")
                    .title("Primary task")
                    .priority(10)
                    .requiredTags(Collections.singletonList("gpu"))
                    .build(), human);
            TaskRecord t2 = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-cli-2")
                    .scopeKey("scope-a")
                    .title("Dependent task")
                    .build(), human);
            gw.attachTaskToWork(work.getWorkId(), t1.getTaskId(), human);
            gw.addDependency(t2.getTaskId(), t1.getTaskId(), human);

            FactRecord fact = gw.recordFact(HarnessFactSpec.builder()
                    .taskId(t1.getTaskId())
                    .statement("Standalone ledger verified")
                    .build(), human);
            DecisionRecord dec = gw.proposeDecision(HarnessDecisionSpec.builder()
                    .taskId(t1.getTaskId())
                    .question("Target DB?")
                    .chosenOption("PostgreSQL")
                    .factIds(Collections.singletonList(fact.getFactId()))
                    .build(), human);
            Assert.assertNotNull(dec);
            gw.claimWriterEpoch("node-local-1", 0L);

            ExecutionRecord exe = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-cli-1")
                    .taskId(t1.getTaskId())
                    .build(), human);
            Assert.assertNotNull(exe);
        } finally {
            fileStore.close();
        }
        return workspace;
    }
}
