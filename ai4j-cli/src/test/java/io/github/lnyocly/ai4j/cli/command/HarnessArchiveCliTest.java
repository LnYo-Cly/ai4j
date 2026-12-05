package io.github.lnyocly.ai4j.cli.command;

import io.github.lnyocly.ai4j.harness.ArchiveRestoreResult;
import io.github.lnyocly.ai4j.harness.ColdArchiveResult;
import io.github.lnyocly.ai4j.harness.DistillationResult;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.tui.StreamsTerminalIO;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;

public class HarnessArchiveCliTest {

    @Test
    public void distillArchivePurgeAndRestoreRoundTripViaCli() throws Exception {
        String h2Url = "jdbc:h2:mem:cli_arch_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Path workDir = Files.createTempDirectory("ai4j-cli-archive-");
        Path blobDir = workDir.resolve("blobs");

        // Seed terminal task into H2 ledger for tenant-cli.
        DriverManagerDataSource ds = new DriverManagerDataSource(h2Url, "sa", "");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "h-cli-arch")) {
            HarnessCommandGateway gw = new HarnessCommandGateway(store, new HarnessContract() {
                @Override
                public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                    return false;
                }
            }, HarnessActor.agent("cli-agent"));
            HarnessActor human = HarnessActor.human("cli-owner");
            TenantContext.runWithTenant("tenant-cli", new Runnable() {
                @Override
                public void run() {
                    gw.createTask(HarnessTaskSpec.builder()
                            .taskId("task-cli-done").scopeKey("s1").title("CLI Archivable Task").build(), human);
                    ExecutionRecord exe = gw.createExecution(HarnessExecutionSpec.builder()
                            .executionId("exe-cli-done").taskId("task-cli-done").build(), human);
                    ExecutionRecord claimed = gw.claimExecution(exe.getExecutionId(), "cli-worker", 60_000L);
                    gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                            .executionId(claimed.getExecutionId())
                            .leaseId(claimed.getLeaseId())
                            .fencingToken(claimed.getFencingToken())
                            .status(ExecutionStatus.SUCCEEDED)
                            .outputText("done")
                            .build());
                    if (gw.getTask("task-cli-done").getStatus() == TaskStatus.PLANNED) {
                        gw.transitionTask("task-cli-done", TaskStatus.ACTIVE, "start", human);
                    }
                    SubmissionRecord sub = gw.submitTask("task-cli-done", exe.getExecutionId(),
                            HarnessSubmissionSpec.builder().completionClaim("done").build(),
                            HarnessActor.agent("cli-worker"));
                    gw.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.APPROVED, "ok", "ok",
                            HarnessActor.human("cli-reviewer"));
                    gw.completeTask("task-cli-done", sub.getSubmissionId(), human);
                }
            });
        }

        HarnessCommand command = new HarnessCommand(Collections.<String, String>emptyMap(), workDir);

        // 1. ai4j-cli harness distill
        CliRun distill1 = run(command, Arrays.asList(
                "distill", "--jdbc", h2Url, "--user", "sa",
                "--tenant", "tenant-cli", "--harness-id", "h-cli-arch", "--json"));
        Assert.assertEquals(distill1.err, 0, distill1.exit);
        DistillationResult d1 = HarnessJson.fromJson(distill1.out.trim(), DistillationResult.class);
        Assert.assertEquals(1, d1.getDistilledTasks());
        Assert.assertEquals(1, d1.getCreatedFactIds().size());

        // Repeat distill is strictly idempotent.
        CliRun distill2 = run(command, Arrays.asList(
                "distill", "--jdbc", h2Url, "--user", "sa",
                "--tenant", "tenant-cli", "--harness-id", "h-cli-arch", "--json"));
        Assert.assertEquals(distill2.err, 0, distill2.exit);
        DistillationResult d2 = HarnessJson.fromJson(distill2.out.trim(), DistillationResult.class);
        Assert.assertEquals(0, d2.getCreatedFactIds().size());

        // 2. ai4j-cli harness archive --older-than-days 0 (Phase 1 soft archive)
        CliRun archive1 = run(command, Arrays.asList(
                "archive", "--jdbc", h2Url, "--user", "sa",
                "--tenant", "tenant-cli", "--harness-id", "h-cli-arch",
                "--blob-dir", blobDir.toString(),
                "--older-than-days", "0", "--json"));
        Assert.assertEquals(archive1.err, 0, archive1.exit);
        ColdArchiveResult a1 = HarnessJson.fromJson(archive1.out.trim(), ColdArchiveResult.class);
        Assert.assertFalse(a1.isPurged());
        Assert.assertEquals(2, a1.getArchivedEntities());
        Assert.assertNotNull(a1.getManifestSha256());

        // 3. ai4j-cli harness archive --purge (Phase 2 physical purge)
        CliRun archive2 = run(command, Arrays.asList(
                "archive", "--jdbc", h2Url, "--user", "sa",
                "--tenant", "tenant-cli", "--harness-id", "h-cli-arch",
                "--blob-dir", blobDir.toString(),
                "--purge", "--json"));
        Assert.assertEquals(archive2.err, 0, archive2.exit);
        ColdArchiveResult a2 = HarnessJson.fromJson(archive2.out.trim(), ColdArchiveResult.class);
        Assert.assertTrue(a2.isPurged());
        Assert.assertEquals(2, a2.getPurgedEntities());

        // 4. ai4j-cli harness restore --manifest <sha256>
        CliRun restore = run(command, Arrays.asList(
                "restore", "--jdbc", h2Url, "--user", "sa",
                "--tenant", "tenant-cli", "--harness-id", "h-cli-arch",
                "--blob-dir", blobDir.toString(),
                "--manifest", a1.getManifestSha256(), "--json"));
        Assert.assertEquals(restore.err, 0, restore.exit);
        ArchiveRestoreResult r1 = HarnessJson.fromJson(restore.out.trim(), ArchiveRestoreResult.class);
        Assert.assertEquals(2, r1.getRestoredEntities());
        Assert.assertFalse(r1.isAlreadyRestored());

        // 5. Usage error on restore without --manifest.
        CliRun badRestore = run(command, Arrays.asList("restore", "--jdbc", h2Url));
        Assert.assertEquals(2, badRestore.exit);
    }

    private static CliRun run(HarnessCommand command, java.util.List<String> args) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        StreamsTerminalIO io = new StreamsTerminalIO(new ByteArrayInputStream(new byte[0]), out, err);
        int exit = command.run(args, io);
        io.close();
        return new CliRun(exit, out.toString(StandardCharsets.UTF_8.name()),
                err.toString(StandardCharsets.UTF_8.name()));
    }

    private static final class CliRun {
        final int exit;
        final String out;
        final String err;

        CliRun(int exit, String out, String err) {
            this.exit = exit;
            this.out = out;
            this.err = err;
        }
    }
}
