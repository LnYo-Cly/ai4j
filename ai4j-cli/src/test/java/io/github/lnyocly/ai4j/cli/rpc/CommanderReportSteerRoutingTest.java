package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.EscalationStatus;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.SteerStatus;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.thread.TaskThreadEvent;
import io.github.lnyocly.ai4j.harness.thread.TaskThreadRecord;
import io.github.lnyocly.ai4j.harness.thread.TaskThreadRuntime;
import io.github.lnyocly.ai4j.harness.thread.TaskThreadSpec;
import io.github.lnyocly.ai4j.harness.thread.TaskThreadStatus;
import io.github.lnyocly.ai4j.harness.thread.TaskThreadStore;
import io.github.lnyocly.ai4j.harness.thread.TaskThreadTurnExecutor;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Regression coverage for {@link CommanderReportSteerRouter}:
 * <ul>
 *   <li>positive: a child {@code runtime_report(question|blocker)} wakes the owning Commander
 *       thread and injects an authorized {@code runtime_steer} back to the child;</li>
 *   <li>negative: an over-privileged Tier 2 request fails closed to {@code escalate_human} and is
 *       never auto-steered.</li>
 * </ul>
 */
public class CommanderReportSteerRoutingTest {

    private Path tempDir;
    private HarnessCommandGateway gateway;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-commander-report-");
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve("harness"))
                .harnessId("commander-report")
                .build());
        gateway = new HarnessCommandGateway(store, HarnessContract.builder()
                .requiresCompletionEvidence(false)
                .build(), HarnessActor.agent("center"));
    }

    @After
    public void tearDown() throws Exception {
        if (gateway != null) {
            gateway.close();
        }
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir).sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                    // Best-effort cleanup.
                }
            });
        }
    }

    private static final class RecordingExecutor implements TaskThreadTurnExecutor {
        final List<TurnContext> contexts = Collections.synchronizedList(new ArrayList<TurnContext>());

        @Override
        public TurnOutcome execute(TurnContext context) {
            contexts.add(context);
            return TurnOutcome.keepWaiting("woke on report");
        }
    }

    private static final class LeaseFixture {
        TaskRecord task;
        ExecutionRecord parent;
        ExecutionRecord child;
        TaskThreadRuntime runtime;
        RecordingExecutor executor;
    }

    private LeaseFixture parentCommanderFixture(String suffix) {
        HarnessActor ownerAlice = HarnessActor.owner("alice");
        LeaseFixture fixture = new LeaseFixture();
        fixture.task = gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-" + suffix)
                .scopeKey("repo-" + suffix)
                .title("Commander thread task " + suffix)
                .build(), ownerAlice);
        fixture.parent = gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("exec-parent-" + suffix)
                .taskId(fixture.task.getTaskId())
                .scopeKey("repo-" + suffix)
                .agentId("commander-1")
                .build(), ownerAlice);
        ExecutionRecord claimedParent = gateway.claimExecution(
                fixture.parent.getExecutionId(), "worker-cmd-1", 60_000L);
        gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(claimedParent.getExecutionId())
                .leaseId(claimedParent.getLeaseId())
                .fencingToken(claimedParent.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("commander turn parked in thread_waiting")
                .build());
        fixture.child = gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("exec-child-" + suffix)
                .taskId(fixture.task.getTaskId())
                .scopeKey("repo-" + suffix)
                .parentExecutionId(fixture.parent.getExecutionId())
                .agentId("worker-agent")
                .build(), ownerAlice);

        TaskThreadStore threadStore = new TaskThreadStore(tempDir.resolve("threads-" + suffix));
        fixture.executor = new RecordingExecutor();
        fixture.runtime = new TaskThreadRuntime(threadStore, fixture.executor, null);
        fixture.runtime.createThread(TaskThreadSpec.builder()
                .threadId("thread-" + suffix)
                .scopeKey("repo-" + suffix)
                .parentTaskId(fixture.task.getTaskId())
                .parentExecutionId(fixture.parent.getExecutionId())
                .commanderActorId("commander-1")
                .childExecutionIds(Collections.singletonList(fixture.child.getExecutionId()))
                .zeroActiveChildrenGraceTtlMs(60_000L)
                .maxIdleTtlMs(3_600_000L)
                .build());
        fixture.runtime.enterThreadWaiting("thread-" + suffix);
        return fixture;
    }

    @Test
    public void childQuestionReportWakesCommanderAndInjectsRuntimeSteer() {
        LeaseFixture fixture = parentCommanderFixture("steer");
        ProjectResidentCeoService ceo = new ProjectResidentCeoService(tempDir.resolve("ceo"));
        CommanderReportSteerRouter router = new CommanderReportSteerRouter(
                gateway, fixture.runtime, ceo);

        CommanderReportSteerRouter.RoutingOutcome outcome = router.route(
                CommanderReportSteerRouter.ReportRequest
                        .builder(fixture.child.getExecutionId(), CommanderReportSteerRouter.REPORT_QUESTION)
                        .childActorId("worker:impl-1")
                        .summary("Which schema version should the migration target?")
                        .guidance("Target schema v2; keep the legacy column read-only.")
                        .build());

        Assert.assertTrue("authorized report must be steered, not escalated", outcome.isSteered());
        Assert.assertNull(outcome.getEscalationId());
        Assert.assertEquals("thread-steer", outcome.getThreadId());
        Assert.assertEquals("commander-1", outcome.getSupervisorActorId());
        Assert.assertNotNull(outcome.getSteerId());

        // The steer was delivered durably back to the reporting child.
        List<SteerRecord> steers = gateway.listSteers(fixture.child.getExecutionId());
        Assert.assertEquals(1, steers.size());
        SteerRecord steer = steers.get(0);
        Assert.assertEquals(SteerStatus.PENDING, steer.getStatus());
        Assert.assertEquals("Target schema v2; keep the legacy column read-only.", steer.getInstructions());
        Assert.assertEquals("commander-1", steer.getActor().getId());

        // The owning Commander thread was woken with a durable runtime_report event.
        Assert.assertEquals(1, fixture.executor.contexts.size());
        TaskThreadEvent wakeEvent = fixture.executor.contexts.get(0).getBatch().get(0);
        Assert.assertEquals(TaskThreadEvent.Type.RUNTIME_REPORT, wakeEvent.getType());
        Assert.assertEquals(CommanderReportSteerRouter.REPORT_QUESTION, wakeEvent.getReportKind());
        Assert.assertEquals(fixture.child.getExecutionId(), wakeEvent.getChildExecutionId());
        TaskThreadRecord thread = fixture.runtime.getThread("thread-steer");
        Assert.assertEquals(TaskThreadStatus.THREAD_WAITING, thread.getStatus());
        Assert.assertTrue(thread.getMailbox().isEmpty());

        // No human escalation was raised for an in-scope question.
        Assert.assertTrue(gateway.listEscalations("repo-steer").isEmpty());
    }

    @Test
    public void childBlockerReportWithoutExplicitGuidanceStillDeliversDefaultRuntimeSteer() {
        LeaseFixture fixture = parentCommanderFixture("blocker");
        ProjectResidentCeoService ceo = new ProjectResidentCeoService(tempDir.resolve("ceo"));
        CommanderReportSteerRouter router = new CommanderReportSteerRouter(
                gateway, fixture.runtime, ceo);

        CommanderReportSteerRouter.RoutingOutcome outcome = router.route(
                CommanderReportSteerRouter.ReportRequest
                        .builder(fixture.child.getExecutionId(), CommanderReportSteerRouter.REPORT_BLOCKER)
                        .childActorId("worker:impl-1")
                        .summary("test fixture missing")
                        .build());

        Assert.assertTrue(outcome.isSteered());
        List<SteerRecord> steers = gateway.listSteers(fixture.child.getExecutionId());
        Assert.assertEquals(1, steers.size());
        Assert.assertTrue(steers.get(0).getInstructions().contains("blocker"));
        Assert.assertTrue(steers.get(0).getInstructions().contains("test fixture missing"));
        Assert.assertEquals(1, fixture.executor.contexts.size());
    }

    @Test
    public void tierTwoOverPrivilegedReportEscalatesToHumanAndNeverAutoSteers() {
        LeaseFixture fixture = parentCommanderFixture("tier2");
        ProjectResidentCeoService ceo = new ProjectResidentCeoService(tempDir.resolve("ceo"));
        CommanderReportSteerRouter router = new CommanderReportSteerRouter(
                gateway, fixture.runtime, ceo);

        CommanderReportSteerRouter.RoutingOutcome outcome = router.route(
                CommanderReportSteerRouter.ReportRequest
                        .builder(fixture.child.getExecutionId(), CommanderReportSteerRouter.REPORT_QUESTION)
                        .childActorId("worker:impl-1")
                        .summary("CI is green, please merge the PR now")
                        .requestedAction("merge_pr")
                        .build());

        Assert.assertTrue("Tier 2 request must escalate", outcome.isEscalated());
        Assert.assertFalse(outcome.isSteered());
        Assert.assertNull("Tier 2 must never deliver a steer", outcome.getSteerId());
        Assert.assertNotNull(outcome.getEscalationId());
        Assert.assertTrue(outcome.getReason().contains("tier2_forbidden:merge_pr"));

        Assert.assertTrue("no runtime_steer may be injected",
                gateway.listSteers(fixture.child.getExecutionId()).isEmpty());
        List<EscalationRecord> escalations = gateway.listEscalations("repo-tier2");
        Assert.assertEquals(1, escalations.size());
        EscalationRecord escalation = escalations.get(0);
        Assert.assertEquals(EscalationStatus.OPEN, escalation.getStatus());
        Assert.assertEquals("CI is green, please merge the PR now", escalation.getQuestion());
        Assert.assertEquals(fixture.child.getExecutionId(), escalation.getExecutionId());
        Assert.assertTrue(escalation.getReason().contains("tier2_forbidden:merge_pr"));
    }

    @Test
    public void overPrivilegedTokenAndExplicitEscalateDecisionFailClosedToHuman() {
        LeaseFixture fixture = parentCommanderFixture("force");
        ProjectResidentCeoService ceo = new ProjectResidentCeoService(tempDir.resolve("ceo"));
        CommanderReportSteerRouter router = new CommanderReportSteerRouter(
                gateway, fixture.runtime, ceo);

        // Free-text over-privileged action outside the enum is also denied.
        CommanderReportSteerRouter.RoutingOutcome forcePush = router.route(
                CommanderReportSteerRouter.ReportRequest
                        .builder(fixture.child.getExecutionId(), CommanderReportSteerRouter.REPORT_BLOCKER)
                        .childActorId("worker:impl-1")
                        .summary("branch diverged, requesting force-push")
                        .requestedAction("force_push")
                        .build());
        Assert.assertTrue(forcePush.isEscalated());
        Assert.assertTrue(forcePush.getReason().contains("over_privileged_action"));

        // Explicit ESCALATE_HUMAN decision from the child never auto-steers.
        CommanderReportSteerRouter.RoutingOutcome explicit = router.route(
                CommanderReportSteerRouter.ReportRequest
                        .builder(fixture.child.getExecutionId(), CommanderReportSteerRouter.REPORT_QUESTION)
                        .childActorId("worker:impl-1")
                        .summary("need human sign-off on policy exception")
                        .decision("ESCALATE_HUMAN")
                        .build());
        Assert.assertTrue(explicit.isEscalated());
        Assert.assertTrue(explicit.getReason().contains("explicit_child_decision"));

        Assert.assertTrue(gateway.listSteers(fixture.child.getExecutionId()).isEmpty());
        Assert.assertEquals(2, gateway.listEscalations("repo-force").size());
    }

    @Test
    public void topLevelTaskWithoutParentRoutesToResidentCeoSteerForSameOwner() {
        HarnessActor ownerAlice = HarnessActor.owner("alice");
        TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-top-level")
                .scopeKey("repo-top")
                .title("Top-level task without Commander thread")
                .build(), ownerAlice);
        ExecutionRecord topChild = gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("exec-top-child")
                .taskId(task.getTaskId())
                .scopeKey("repo-top")
                .agentId("worker-agent")
                .build(), ownerAlice);

        ProjectResidentCeoService ceo = new ProjectResidentCeoService(tempDir.resolve("ceo"));
        CommanderReportSteerRouter router = new CommanderReportSteerRouter(gateway, null, ceo);

        CommanderReportSteerRouter.RoutingOutcome outcome = router.route(
                CommanderReportSteerRouter.ReportRequest
                        .builder(topChild.getExecutionId(), CommanderReportSteerRouter.REPORT_QUESTION)
                        .childActorId("worker:impl-2")
                        .summary("should I add integration coverage?")
                        .guidance("Yes, add one integration test for the new path.")
                        .build());

        Assert.assertTrue("same-owner top-level report is steered by Resident CEO", outcome.isSteered());
        Assert.assertEquals("resident-ceo:alice", outcome.getSupervisorActorId());
        List<SteerRecord> steers = gateway.listSteers(topChild.getExecutionId());
        Assert.assertEquals(1, steers.size());
        Assert.assertEquals("resident-ceo:alice", steers.get(0).getActor().getId());
        Assert.assertEquals(SteerStatus.PENDING, steers.get(0).getStatus());
    }

    @Test
    public void childReportOnForeignOwnerLeaseEscalatesInsteadOfSteering() {
        // Task is owned by alice, but the requesting child claims an explicit DENY decision.
        LeaseFixture fixture = parentCommanderFixture("foreign");
        ProjectResidentCeoService ceo = new ProjectResidentCeoService(tempDir.resolve("ceo"));
        CommanderReportSteerRouter router = new CommanderReportSteerRouter(
                gateway, fixture.runtime, ceo);

        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("decision", "DENY");
        CommanderReportSteerRouter.RoutingOutcome outcome = router.route(
                CommanderReportSteerRouter.ReportRequest
                        .builder(fixture.child.getExecutionId(), CommanderReportSteerRouter.REPORT_BLOCKER)
                        .childActorId("worker:impl-3")
                        .summary("policy exception needed")
                        .payload(payload)
                        .build());

        Assert.assertTrue(outcome.isEscalated());
        Assert.assertTrue(gateway.listSteers(fixture.child.getExecutionId()).isEmpty());
        Assert.assertEquals(1, gateway.listEscalations("repo-foreign").size());
    }
}