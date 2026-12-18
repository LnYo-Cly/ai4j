package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationDecision;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.SingleOwnerAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/**
 * Verifies the Hub review authority model:
 * <ul>
 *   <li>an independent read-only Edge reviewer running as a WORKER_NODE may submit a review;</li>
 *   <li>the same execution Agent/Worker self-review is still rejected with {@code SELF_REVIEW_FORBIDDEN};</li>
 *   <li>a human task owner may sign {@code ContentPinnedConsent} and complete a task only after
 *       an independent review is {@code APPROVED}; Agents/Workers can never sign consent.</li>
 * </ul>
 */
public class EdgeReviewerAndOwnerConsentTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-edge-review-");
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                            // Best-effort cleanup.
                        }
                    });
        }
    }

    private HarnessCommandGateway newGateway(String name) {
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve(name))
                .harnessId(name)
                .build());
        HarnessContract contract = HarnessContract.builder()
                .requiresApprovedReview(true)
                .requiresIndependentReview(true)
                .requiresContentPinnedConsent(true)
                .requiresCompletionEvidence(false)
                .build();
        return new HarnessCommandGateway(store, contract, HarnessActor.agent("center"));
    }

    @Test
    public void edgeWorkerReviewerSubmitsIndependentReviewWhileSelfReviewRemainsForbidden() {
        HarnessCommandGateway gw = newGateway("edge-independent-review");
        try {
            HarnessActor owner = HarnessActor.owner("alice");
            HarnessActor implementerAgent = HarnessActor.agent("impl-agent");
            HarnessActor implementationEdge = HarnessActor.worker("fleet-node:impl-edge");
            HarnessActor reviewerEdge = HarnessActor.worker("fleet-node:reviewer-edge");

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-edge-review")
                    .scopeKey("repo-a")
                    .title("Edge review task")
                    .build(), owner);
            ExecutionRecord execution = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-edge-review")
                    .taskId(task.getTaskId())
                    .scopeKey("repo-a")
                    .agentId("impl-agent")
                    .build(), owner);
            ExecutionRecord claimed = gw.claimExecution(execution.getExecutionId(),
                    "fleet-node:impl-edge", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("implemented")
                    .build());

            SubmissionRecord submission = gw.submitTask(task.getTaskId(), execution.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("ready for independent review").build(),
                    implementationEdge);

            // Same execution Agent/Worker identities must never self-review.
            for (HarnessActor selfReviewer : new HarnessActor[]{implementerAgent, implementationEdge}) {
                try {
                    gw.submitExecutionReview(ExecutionReviewSpec.builder()
                            .submissionId(submission.getSubmissionId())
                            .submissionDigest(submission.getSubmissionDigest())
                            .verdict(ReviewVerdict.APPROVED)
                            .findingsSummary("self approval attempt")
                            .build(), selfReviewer);
                    Assert.fail("same execution identity must not self-review: " + selfReviewer);
                } catch (HarnessValidationException expected) {
                    Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN,
                            expected.getErrorCode());
                }
            }
            try {
                gw.reviewSubmission(submission.getSubmissionId(), ReviewVerdict.APPROVED,
                        "self legacy", "self approval attempt", implementerAgent);
                Assert.fail("same execution agent must not self-review via legacy review");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN,
                        expected.getErrorCode());
            }

            // Independent read-only Reviewer Agent on a different Edge node (worker kind) is allowed.
            ExecutionReviewRecord review = gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(submission.getSubmissionId())
                    .submissionDigest(submission.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .findingsSummary("independent edge review passed")
                    .build(), reviewerEdge);
            Assert.assertEquals(ReviewVerdict.APPROVED, review.getVerdict());
            Assert.assertEquals("fleet-node:reviewer-edge", review.getReviewer().getId());

            // Agents and Workers can never sign ContentPinnedConsent.
            for (HarnessActor nonHuman : new HarnessActor[]{implementerAgent, implementationEdge}) {
                try {
                    gw.reviewConsent(ContentPinnedConsentSpec.builder()
                            .submissionId(submission.getSubmissionId())
                            .submissionDigest(submission.getSubmissionDigest())
                            .approved(true)
                            .build(), nonHuman);
                    Assert.fail("agent/worker must never sign consent: " + nonHuman);
                } catch (HarnessValidationException expected) {
                    Assert.assertEquals(GovernanceReviewService.ERROR_CONSENT_AGENT_FORBIDDEN,
                            expected.getErrorCode());
                }
            }

            // Task owner signs consent and completes after the independent review.
            ContentPinnedConsentRecord consent = gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(submission.getSubmissionId())
                    .submissionDigest(submission.getSubmissionDigest())
                    .approved(true)
                    .rationale("reviewed independent evidence")
                    .build(), owner);
            Assert.assertTrue(consent.isApproved());
            TaskRecord done = gw.completeTask(task.getTaskId(), submission.getSubmissionId(), owner);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void ownerSubmitterMayConsentAndCompleteOnlyAfterIndependentApprovedReview() {
        HarnessCommandGateway gw = newGateway("owner-self-consent-gate");
        try {
            HarnessActor owner = HarnessActor.owner("alice");
            HarnessActor reviewerEdge = HarnessActor.worker("fleet-node:reviewer-edge");

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-owner-consent")
                    .scopeKey("repo-b")
                    .title("Owner consent task")
                    .build(), owner);
            ExecutionRecord execution = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-owner-consent")
                    .taskId(task.getTaskId())
                    .scopeKey("repo-b")
                    .agentId("impl-agent")
                    .build(), owner);
            ExecutionRecord claimed = gw.claimExecution(execution.getExecutionId(),
                    "fleet-node:impl-edge", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("owner submitted work")
                    .build());

            SubmissionRecord submission = gw.submitTask(task.getTaskId(), execution.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("owner submission").build(), owner);

            // Before independent review APPROVED, owner self-consent/completion is fenced.
            try {
                gw.reviewConsent(ContentPinnedConsentSpec.builder()
                        .submissionId(submission.getSubmissionId())
                        .submissionDigest(submission.getSubmissionDigest())
                        .approved(true)
                        .build(), owner);
                Assert.fail("owner self-consent before independent review must be rejected");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN,
                        expected.getErrorCode());
            }
            try {
                gw.completeTask(task.getTaskId(), submission.getSubmissionId(), owner);
                Assert.fail("owner self-complete before independent review must be rejected");
            } catch (HarnessValidationException expected) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN,
                        expected.getErrorCode());
            }

            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(submission.getSubmissionId())
                    .submissionDigest(submission.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .findingsSummary("independent reviewer approved")
                    .build(), reviewerEdge);

            ContentPinnedConsentRecord consent = gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(submission.getSubmissionId())
                    .submissionDigest(submission.getSubmissionDigest())
                    .approved(true)
                    .build(), owner);
            Assert.assertTrue(consent.isApproved());
            TaskRecord done = gw.completeTask(task.getTaskId(), submission.getSubmissionId(), owner);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            gw.close();
        }
    }

    @Test
    public void workerNodeReviewAuthGuardAllowsDistinctReviewerAndPreservesTenantFence() {
        HarnessAuthorizer guarded = KernelGovernanceGuard.wrap(new SingleOwnerAuthorizer("tenant-a"));
        AuthPrincipal edgeReviewer = AuthPrincipal.builder()
                .principalId("node:reviewer-edge")
                .tenantId("tenant-a")
                .nodeId("reviewer-edge")
                .role(TenantRole.WORKER_NODE)
                .build();

        AuthorizationDecision independent = guarded.evaluate(AuthorizationRequest.builder()
                .principal(edgeReviewer)
                .targetTenantId("tenant-a")
                .action(AuthAction.REVIEW_SUBMISSION)
                .submitterPrincipalId("fleet-node:impl-edge")
                .build());
        Assert.assertTrue("Edge WORKER_NODE reviewer must be allowed for a distinct submitter",
                independent.isAllowed());

        AuthorizationDecision selfReview = guarded.evaluate(AuthorizationRequest.builder()
                .principal(edgeReviewer)
                .targetTenantId("tenant-a")
                .action(AuthAction.REVIEW_SUBMISSION)
                .submitterPrincipalId("node:reviewer-edge")
                .build());
        Assert.assertFalse(selfReview.isAllowed());
        Assert.assertEquals(HarnessAuthorizationException.ERROR_SELF_REVIEW_DENIED,
                selfReview.getErrorCode());

        AuthorizationDecision crossTenant = guarded.evaluate(AuthorizationRequest.builder()
                .principal(edgeReviewer)
                .targetTenantId("tenant-b")
                .action(AuthAction.REVIEW_SUBMISSION)
                .submitterPrincipalId("fleet-node:impl-edge")
                .build());
        Assert.assertFalse(crossTenant.isAllowed());
        Assert.assertEquals(HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                crossTenant.getErrorCode());

        for (AuthAction privileged : new AuthAction[]{
                AuthAction.GRANT_REVIEW_CONSENT, AuthAction.COMPLETE_TASK,
                AuthAction.SEND_PEER_MESSAGE}) {
            AuthorizationDecision denied = guarded.evaluate(AuthorizationRequest.builder()
                    .principal(edgeReviewer)
                    .targetTenantId("tenant-a")
                    .action(privileged)
                    .build());
            Assert.assertFalse(privileged + " must remain denied for WORKER_NODE", denied.isAllowed());
            Assert.assertEquals(HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                    denied.getErrorCode());
        }
    }
}