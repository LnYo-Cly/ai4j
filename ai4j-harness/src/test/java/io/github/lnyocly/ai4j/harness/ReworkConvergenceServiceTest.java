package io.github.lnyocly.ai4j.harness;

import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Verifies {@link ReworkConvergenceService}: same-branch/same-PR findings injection,
 * rebase flagging, return-budget enforcement, and the three-round non-convergence
 * circuit breaker that escalates to human review instead of looping.
 */
public class ReworkConvergenceServiceTest {

    @Test
    public void dispatchesReworkOnSameBranchAndPrWithExactFindingsAndRebaseFlag() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-rework-same-");
        FileHarnessStore store = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("ledger"), "default"));
        try {
            HarnessActor owner = HarnessActor.owner("owner-1");
            HarnessActor worker = HarnessActor.agent("worker-1");
            HarnessCommandGateway gateway = new HarnessCommandGateway(
                    store, HarnessContract.builder().build(), worker);
            ReworkConvergenceService service = new ReworkConvergenceService(gateway);
            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-rework-1").scopeKey("repo/rework")
                    .title("Rework task").goal("Deliver").build(), owner);

            ExecutionReviewRecord review = ExecutionReviewRecord.builder()
                    .reviewId("rev-1")
                    .taskId("task-rework-1")
                    .verdict(ReviewVerdict.CHANGES_REQUESTED)
                    .findings(new ArrayList<ReviewFinding>(Arrays.asList(
                            finding("f1", ReviewFinding.Severity.ERROR, "Fix null pointer", "Foo.java:10", true),
                            finding("f2", ReviewFinding.Severity.WARN, "Rename variable", "Bar.java:4", false))))
                    .build();

            ReworkDispatchRequest round1 = ReworkDispatchRequest.builder()
                    .taskId("task-rework-1")
                    .reviewId(review.getReviewId())
                    .branchName("task/rework-1")
                    .prUrl("https://github.com/org/repo/pull/42")
                    .headCommitSha("aaa111")
                    .baseCommitSha("base0")
                    .originMainHeadSha("origin9")
                    .findings(review.getFindings())
                    .build();
            ReworkDispatchDecision decision1 = service.dispatch(round1, owner);
            Assert.assertTrue(decision1.isDispatchAllowed());
            Assert.assertFalse(decision1.isCircuitOpen());
            Assert.assertEquals(ReworkConvergenceService.STATUS_REWORK_DISPATCHED, decision1.getStatus());
            Assert.assertEquals(1, decision1.getRound());
            Assert.assertEquals("task/rework-1", decision1.getBranchName());
            Assert.assertEquals("https://github.com/org/repo/pull/42", decision1.getPrUrl());
            Assert.assertTrue(decision1.isReusesSameBranch());
            Assert.assertTrue(decision1.isReusesSamePr());
            Assert.assertTrue("origin/main HEAD moving past base must require rebase", decision1.isRebaseRequired());
            Assert.assertEquals(2, decision1.getInjectedFindings().size());
            Assert.assertNotNull(decision1.getWorkerPrompt());
            Assert.assertTrue(decision1.getWorkerPrompt().contains("Fix null pointer"));
            Assert.assertTrue(decision1.getWorkerPrompt().contains("Rename variable"));
            Assert.assertTrue(decision1.getWorkerPrompt().contains("rebase onto origin/main"));
            Assert.assertTrue(decision1.getWorkerPrompt().contains("task/rework-1"));
            Assert.assertTrue(decision1.getWorkerPrompt().contains("https://github.com/org/repo/pull/42"));

            // Duplicate branch/PR attempts are rejected: rework must reuse the same task branch and PR.
            try {
                service.dispatch(round1.toBuilder().branchName("task/rework-duplicate").build(), owner);
                Assert.fail("switching to a new branch during rework must be rejected");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(ReworkConvergenceService.ERROR_REWORK_BRANCH_REUSE_REQUIRED,
                        expected.getErrorCode());
            }
            try {
                service.dispatch(round1.toBuilder()
                        .prUrl("https://github.com/org/repo/pull/999").build(), owner);
                Assert.fail("opening a duplicate PR during rework must be rejected");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(ReworkConvergenceService.ERROR_REWORK_PR_REUSE_REQUIRED,
                        expected.getErrorCode());
            }

            // Round 2 converges: HEAD advanced and blocking findings strictly decreased.
            ReworkDispatchRequest round2 = round1.toBuilder()
                    .headCommitSha("bbb222")
                    .baseCommitSha("origin9")
                    .originMainHeadSha("origin9")
                    .findings(Collections.singletonList(
                            finding("f2", ReviewFinding.Severity.WARN, "Rename variable", "Bar.java:4", false)))
                    .build();
            ReworkDispatchDecision decision2 = service.dispatch(round2, owner);
            Assert.assertTrue(decision2.isDispatchAllowed());
            Assert.assertEquals(2, decision2.getRound());
            Assert.assertFalse(decision2.isRebaseRequired());
            Assert.assertEquals("task/rework-1", decision2.getBranchName());
            Assert.assertEquals("https://github.com/org/repo/pull/42", decision2.getPrUrl());
            Assert.assertTrue(decision2.isReusesSamePr());
            Assert.assertEquals(1, decision2.getInjectedFindings().size());
            Assert.assertEquals("f2", decision2.getInjectedFindings().get(0).getFindingId());
            Assert.assertEquals(0, decision2.getConsecutiveNonConvergentRounds());

            List<ReworkIterationRecord> iterations = service.listIterations("task-rework-1");
            Assert.assertEquals(2, iterations.size());
            Assert.assertEquals("https://github.com/org/repo/pull/42", iterations.get(0).getPrUrl());
            Assert.assertEquals("https://github.com/org/repo/pull/42", iterations.get(1).getPrUrl());
        } finally {
            store.close();
            deleteQuietly(tmp);
        }
    }

    @Test
    public void tripsNonConvergenceCircuitAfterThreeRoundsAndEscalatesHuman() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-rework-breach-");
        FileHarnessStore store = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("ledger"), "default"));
        try {
            HarnessActor owner = HarnessActor.owner("owner-1");
            HarnessActor worker = HarnessActor.agent("worker-1");
            HarnessCommandGateway gateway = new HarnessCommandGateway(
                    store, HarnessContract.builder().build(), worker);
            ReworkConvergenceService service = new ReworkConvergenceService(gateway, 10, 3);
            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-rework-2").scopeKey("repo/rework")
                    .title("Non convergent rework").goal("Deliver").build(), owner);

            List<ReviewFinding> stickyFindings = new ArrayList<ReviewFinding>(Arrays.asList(
                    finding("f1", ReviewFinding.Severity.ERROR, "Broken parser", "Parser.java:1", true),
                    finding("f2", ReviewFinding.Severity.ERROR, "Missing tests", "ParserTest.java:1", true),
                    finding("f3", ReviewFinding.Severity.ERROR, "Leaking resource", "Parser.java:9", true)));
            ReworkDispatchRequest base = ReworkDispatchRequest.builder()
                    .taskId("task-rework-2")
                    .branchName("task/rework-2")
                    .prUrl("https://github.com/org/repo/pull/88")
                    .headCommitSha("stuck-sha")
                    .findings(stickyFindings)
                    .build();

            ReworkDispatchDecision r1 = service.dispatch(base, owner);
            Assert.assertTrue(r1.isDispatchAllowed());
            Assert.assertEquals(0, r1.getConsecutiveNonConvergentRounds());

            ReworkDispatchDecision r2 = service.dispatch(base, owner);
            Assert.assertTrue(r2.isDispatchAllowed());
            Assert.assertEquals(1, r2.getConsecutiveNonConvergentRounds());

            ReworkDispatchDecision r3 = service.dispatch(base, owner);
            Assert.assertTrue(r3.isDispatchAllowed());
            Assert.assertEquals(2, r3.getConsecutiveNonConvergentRounds());

            ReworkDispatchDecision r4 = service.dispatch(base, owner);
            Assert.assertFalse(r4.isDispatchAllowed());
            Assert.assertTrue(r4.isCircuitOpen());
            Assert.assertEquals(ReworkConvergenceService.STATUS_CIRCUIT_OPEN, r4.getStatus());
            Assert.assertEquals(ReworkConvergenceService.ERROR_REWORK_NON_CONVERGENT, r4.getErrorCode());
            Assert.assertTrue(r4.isHumanEscalationRequired());
            Assert.assertNotNull(r4.getEscalationId());
            Assert.assertNull(r4.getWorkerPrompt());
            Assert.assertTrue(r4.getInjectedFindings().isEmpty());
            Assert.assertEquals(3, r4.getConsecutiveNonConvergentRounds());
            Assert.assertEquals("task/rework-2", r4.getBranchName());
            Assert.assertEquals("https://github.com/org/repo/pull/88", r4.getPrUrl());

            List<EscalationRecord> escalations = gateway.listEscalations("repo/rework");
            Assert.assertEquals(1, escalations.size());
            Assert.assertTrue(escalations.get(0).getQuestion().contains("REWORK_NON_CONVERGENT"));
            Assert.assertEquals(r4.getEscalationId(), escalations.get(0).getEscalationId());

            // Further dispatch calls stay circuit-open and never raise duplicate escalations.
            ReworkDispatchDecision r5 = service.dispatch(base, owner);
            Assert.assertTrue(r5.isCircuitOpen());
            Assert.assertEquals(r4.getEscalationId(), r5.getEscalationId());
            Assert.assertEquals(1, gateway.listEscalations("repo/rework").size());
        } finally {
            store.close();
            deleteQuietly(tmp);
        }
    }

    @Test
    public void tripsReturnBudgetWhenConvergentRoundsExceedBudget() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-rework-budget-");
        FileHarnessStore store = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("ledger"), "default"));
        try {
            HarnessActor owner = HarnessActor.owner("owner-1");
            HarnessActor worker = HarnessActor.agent("worker-1");
            HarnessCommandGateway gateway = new HarnessCommandGateway(
                    store, HarnessContract.builder().build(), worker);
            ReworkConvergenceService service = new ReworkConvergenceService(gateway, 2, 5);
            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-rework-3").scopeKey("repo/rework")
                    .title("Budgeted rework").goal("Deliver").build(), owner);

            ReworkDispatchRequest round1 = ReworkDispatchRequest.builder()
                    .taskId("task-rework-3")
                    .branchName("task/rework-3")
                    .prUrl("https://github.com/org/repo/pull/99")
                    .headCommitSha("h1")
                    .findings(new ArrayList<ReviewFinding>(Arrays.asList(
                            finding("f1", ReviewFinding.Severity.ERROR, "Issue one", "A.java:1", true),
                            finding("f2", ReviewFinding.Severity.ERROR, "Issue two", "B.java:2", true))))
                    .build();
            ReworkDispatchDecision d1 = service.dispatch(round1, owner);
            Assert.assertTrue(d1.isDispatchAllowed());
            Assert.assertEquals(0, d1.getConsecutiveNonConvergentRounds());

            ReworkDispatchDecision d2 = service.dispatch(round1.toBuilder()
                    .headCommitSha("h2")
                    .findings(Collections.singletonList(
                            finding("f2", ReviewFinding.Severity.ERROR, "Issue two", "B.java:2", true)))
                    .build(), owner);
            Assert.assertTrue(d2.isDispatchAllowed());
            Assert.assertEquals(0, d2.getConsecutiveNonConvergentRounds());

            ReworkDispatchDecision d3 = service.dispatch(round1.toBuilder()
                    .headCommitSha("h3")
                    .findings(new ArrayList<ReviewFinding>())
                    .build(), owner);
            Assert.assertFalse(d3.isDispatchAllowed());
            Assert.assertTrue(d3.isCircuitOpen());
            Assert.assertEquals(ReworkConvergenceService.ERROR_REWORK_BUDGET_EXHAUSTED, d3.getErrorCode());
            Assert.assertTrue(d3.isHumanEscalationRequired());
            Assert.assertNotNull(d3.getEscalationId());
            Assert.assertEquals(3, d3.getRound());
            Assert.assertEquals(2, d3.getReturnBudget());
            Assert.assertEquals(1, gateway.listEscalations("repo/rework").size());
        } finally {
            store.close();
            deleteQuietly(tmp);
        }
    }

    private static ReviewFinding finding(String id, ReviewFinding.Severity severity, String summary,
                                         String location, boolean blocking) {
        return ReviewFinding.builder()
                .findingId(id)
                .severity(severity)
                .summary(summary)
                .location(location)
                .blocking(blocking)
                .build();
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                    Files.deleteIfExists(d);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            // best-effort cleanup
        }
    }
}