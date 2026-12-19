package io.github.lnyocly.ai4j.harness;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * W10 domain &amp; storage verification covering {@code T11} (cross-machine Hub blob exposure +
 * {@code LOCAL_ONLY} / host-path guard), {@code T16} (self-review block for both agent &amp; human
 * submitters, versioned submissions {@code v1 -> v2}, stale version rejection while keeping
 * {@code v1} artifacts/diff readable), and {@code T17} (gate-witnessed completion blocking until
 * all required gates pass).
 */
public class ArtifactAndVersionedReviewTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-w10-domain-");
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

    private HarnessCommandGateway newJdbcGateway(HarnessContract contract) {
        String dbName = "w10_" + UUID.randomUUID().toString().replace("-", "");
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        JdbcHarnessStore store = new JdbcHarnessStore(ds, dbName);
        HarnessCommandGateway gw = new HarnessCommandGateway(store, contract, HarnessActor.agent("center"));
        gw.setBlobStore(new LocalHarnessBlobStore(tempDir.resolve("blobs-" + dbName)));
        return gw;
    }

    @Test
    public void selfReviewIsBlockedForBothAgentAndHumanSubmittersUnlessPolicyDisablesIt() {
        HarnessContract strict = HarnessContract.builder()
                .requiresIndependentReview(true)
                .requiresApprovedReview(true)
                .build();
        HarnessCommandGateway gw = newJdbcGateway(strict);

        // Case 1: Agent submitter cannot self-review via execution review OR legacy review
        HarnessActor agentBuilder = HarnessActor.agent("builder-01");
        TaskRecord taskA = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task-self-agent").scopeKey("repo-a").title("Agent task").build(), agentBuilder);
        ExecutionRecord execA = gw.createExecution(HarnessExecutionSpec.builder()
                .executionId("exec-self-agent").taskId(taskA.getTaskId()).scopeKey("repo-a")
                .agentId("builder-01").build());
        ExecutionRecord claimedA = gw.claimExecution(execA.getExecutionId(), "worker-a", 60_000L);
        gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(claimedA.getExecutionId())
                .leaseId(claimedA.getLeaseId())
                .fencingToken(claimedA.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("done")
                .build());
        SubmissionRecord subA = gw.submitTask(taskA.getTaskId(), execA.getExecutionId(),
                HarnessSubmissionSpec.builder().completionClaim("v1 agent claim").build(), agentBuilder);

        try {
            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(subA.getSubmissionId())
                    .submissionDigest(subA.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .findingsSummary("self LGTM")
                    .build(), agentBuilder);
            Assert.fail("Agent self-review must be rejected with SELF_REVIEW_FORBIDDEN");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, ex.getErrorCode());
        }

        try {
            gw.reviewSubmission(subA.getSubmissionId(), ReviewVerdict.APPROVED, "self", "nope", agentBuilder);
            Assert.fail("Legacy agent self-review must be rejected with SELF_REVIEW_FORBIDDEN");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, ex.getErrorCode());
        }

        // Case 2: Human submitter also cannot self-review (even with human:* / owner:* prefix variation)
        HarnessActor humanAlice = HarnessActor.human("alice");
        TaskRecord taskH = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task-self-human").scopeKey("repo-a").title("Human task").build(), humanAlice);
        SubmissionRecord subH = gw.submitTask(taskH.getTaskId(), null,
                HarnessSubmissionSpec.builder().completionClaim("v1 human claim").build(), humanAlice);

        try {
            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(subH.getSubmissionId())
                    .submissionDigest(subH.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .findingsSummary("human self approve")
                    .build(), HarnessActor.owner("alice"));
            Assert.fail("Human self-review (even with owner: prefix) must be rejected");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, ex.getErrorCode());
        }

        // Independent reviewer succeeds
        ExecutionReviewRecord okReview = gw.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(subH.getSubmissionId())
                .submissionDigest(subH.getSubmissionDigest())
                .verdict(ReviewVerdict.APPROVED)
                .findingsSummary("independent check ok")
                .build(), HarnessActor.human("bob"));
        Assert.assertEquals(ReviewVerdict.APPROVED, okReview.getVerdict());

        // Case 3: Policy opt-out (requiresIndependentReview = false) explicitly allows self-review
        HarnessCommandGateway relaxedGw = newJdbcGateway(HarnessContract.builder()
                .requiresIndependentReview(false)
                .requiresApprovedReview(true)
                .build());
        TaskRecord relaxedTask = relaxedGw.createTask(HarnessTaskSpec.builder()
                .taskId("task-relaxed").scopeKey("repo-a").title("Relaxed").build(), humanAlice);
        SubmissionRecord relaxedSub = relaxedGw.submitTask(relaxedTask.getTaskId(), null,
                HarnessSubmissionSpec.builder().completionClaim("solo mode").build(), humanAlice);
        ExecutionReviewRecord selfOk = relaxedGw.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(relaxedSub.getSubmissionId())
                .submissionDigest(relaxedSub.getSubmissionDigest())
                .verdict(ReviewVerdict.APPROVED)
                .findingsSummary("solo policy allowed")
                .build(), humanAlice);
        Assert.assertEquals(ReviewVerdict.APPROVED, selfOk.getVerdict());
    }

    @Test
    public void versionedSubmissionSupersedesV1RejectsStaleActionsAndKeepsV1ArtifactsReadable() {
        HarnessContract contract = HarnessContract.builder()
                .requiresIndependentReview(true)
                .requiresApprovedReview(true)
                .requiresContentPinnedConsent(true)
                .build();
        HarnessCommandGateway gw = newJdbcGateway(contract);
        ArtifactStoreService artifactService = new ArtifactStoreService(gw);

        HarnessActor builder = HarnessActor.agent("builder-v");
        HarnessActor reviewer = HarnessActor.agent("reviewer-v");
        HarnessActor owner = HarnessActor.owner("owner-v");

        TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task-ver-1").scopeKey("repo-v").title("Versioned review").build(), builder);

        // Publish v1 artifact and submit v1
        TypedArtifactRecord v1Art = artifactService.publishArtifact(
                ArtifactStoreService.PublishArtifactRequest.builder()
                        .artifactId("art-v1-report")
                        .scopeKey("repo-v")
                        .taskId(task.getTaskId())
                        .submissionVersion(1)
                        .name("report.txt")
                        .contentType("text/plain")
                        .content("v1-output-bytes".getBytes(StandardCharsets.UTF_8))
                        .availabilityScope(ArtifactAvailabilityScope.CENTER_PUBLISHED)
                        .build(), builder);
        SubmissionRecord v1 = gw.submitTask(task.getTaskId(), null,
                HarnessSubmissionSpec.builder()
                        .completionClaim("first attempt")
                        .artifactIds(Collections.singletonList(v1Art.getArtifactId()))
                        .diffText("--- a/file.txt\n+++ b/file.txt\n+v1")
                        .build(), builder);
        Assert.assertEquals(1, v1.effectiveSubmissionVersion());
        Assert.assertNull(v1.getPreviousSubmissionId());

        // Reviewer requests changes on v1
        ExecutionReviewRecord v1Changes = gw.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(v1.getSubmissionId())
                .expectedSubmissionVersion(Integer.valueOf(1))
                .submissionDigest(v1.getSubmissionDigest())
                .verdict(ReviewVerdict.CHANGES_REQUESTED)
                .findingsSummary("please add edge test")
                .build(), reviewer);
        Assert.assertEquals(ReviewVerdict.CHANGES_REQUESTED, v1Changes.getVerdict());

        // Publish v2 updated artifact + new artifact and submit v2
        TypedArtifactRecord v2ArtUpdated = artifactService.publishArtifact(
                ArtifactStoreService.PublishArtifactRequest.builder()
                        .artifactId("art-v2-report")
                        .scopeKey("repo-v")
                        .taskId(task.getTaskId())
                        .submissionVersion(2)
                        .name("report.txt")
                        .contentType("text/plain")
                        .content("v2-improved-bytes".getBytes(StandardCharsets.UTF_8))
                        .availabilityScope(ArtifactAvailabilityScope.CENTER_PUBLISHED)
                        .build(), builder);
        TypedArtifactRecord v2ArtAdded = artifactService.publishArtifact(
                ArtifactStoreService.PublishArtifactRequest.builder()
                        .artifactId("art-v2-edge")
                        .scopeKey("repo-v")
                        .taskId(task.getTaskId())
                        .submissionVersion(2)
                        .name("edge-cases.log")
                        .contentType("text/plain")
                        .content("all edge cases green".getBytes(StandardCharsets.UTF_8))
                        .availabilityScope(ArtifactAvailabilityScope.CENTER_PUBLISHED)
                        .build(), builder);

        SubmissionRecord v2 = gw.submitTask(task.getTaskId(), null,
                HarnessSubmissionSpec.builder()
                        .completionClaim("second attempt with edge tests")
                        .artifactIds(Arrays.asList(v2ArtUpdated.getArtifactId(), v2ArtAdded.getArtifactId()))
                        .diffText("--- a/file.txt\n+++ b/file.txt\n-v1\n+v2")
                        .build(), builder);
        Assert.assertEquals(2, v2.effectiveSubmissionVersion());
        Assert.assertEquals(v1.getSubmissionId(), v2.getPreviousSubmissionId());

        // Re-read v1: marked superseded, still readable along with its exact artifacts!
        SubmissionRecord v1Reloaded = gw.getSubmission(v1.getSubmissionId());
        Assert.assertEquals(v2.getSubmissionId(), v1Reloaded.getSupersededBySubmissionId());
        List<TypedArtifactRecord> v1Arts = artifactService.listArtifactsForSubmission(v1.getSubmissionId());
        Assert.assertEquals(1, v1Arts.size());
        Assert.assertEquals("art-v1-report", v1Arts.get(0).getArtifactId());
        Assert.assertArrayEquals("v1-output-bytes".getBytes(StandardCharsets.UTF_8),
                artifactService.readArtifactContent("art-v1-report").getBytes());

        // Diff between v1 and v2 reports changed report.txt + added edge-cases.log
        ArtifactStoreService.SubmissionDiffResult diff = artifactService.computeSubmissionDiff(v2.getSubmissionId());
        Assert.assertEquals(v1.getSubmissionId(), diff.getFromSubmissionId());
        Assert.assertEquals(v2.getSubmissionId(), diff.getToSubmissionId());
        Assert.assertEquals(1, diff.getFromVersion());
        Assert.assertEquals(2, diff.getToVersion());
        Assert.assertEquals(1, diff.getChangedArtifacts().size());
        Assert.assertEquals("report.txt", diff.getChangedArtifacts().get(0).getName());
        Assert.assertEquals(1, diff.getAddedArtifacts().size());
        Assert.assertEquals("edge-cases.log", diff.getAddedArtifacts().get(0).getName());
        Assert.assertTrue(diff.getDiffText().contains("+v2"));

        // Stale v1 review, consent, and complete MUST all fail with STALE_SUBMISSION_VERSION
        try {
            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(v1.getSubmissionId())
                    .submissionDigest(v1.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .findingsSummary("stale approval")
                    .build(), reviewer);
            Assert.fail("Reviewing superseded v1 must fail with STALE_SUBMISSION_VERSION");
        } catch (HarnessConflictException ex) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION, ex.getErrorCode());
        }

        try {
            gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(v1.getSubmissionId())
                    .submissionDigest(v1.getSubmissionDigest())
                    .approved(true)
                    .rationale("stale consent")
                    .build(), owner);
            Assert.fail("Consenting to superseded v1 must fail with STALE_SUBMISSION_VERSION");
        } catch (HarnessConflictException ex) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION, ex.getErrorCode());
        }

        try {
            gw.completeTask(task.getTaskId(), v1.getSubmissionId(), owner);
            Assert.fail("Completing with superseded v1 must fail with STALE_SUBMISSION_VERSION");
        } catch (HarnessConflictException ex) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION, ex.getErrorCode());
        }

        // Mismatched expectedSubmissionVersion on v2 also rejected with STALE_SUBMISSION_VERSION
        try {
            gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(v2.getSubmissionId())
                    .expectedSubmissionVersion(Integer.valueOf(1))
                    .submissionDigest(v2.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .findingsSummary("wrong version")
                    .build(), reviewer);
            Assert.fail("Mismatched expectedSubmissionVersion must fail with STALE_SUBMISSION_VERSION");
        } catch (HarnessConflictException ex) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION, ex.getErrorCode());
        }
    }

    @Test
    public void completionBlocksWithGateUnsatisfiedUntilWitnessReviewAndConsentAllPass() {
        HarnessContract contract = HarnessContract.builder()
                .requiresIndependentReview(true)
                .requiresApprovedReview(true)
                .requiresContentPinnedConsent(true)
                .requiresCompletionEvidence(false)
                .requiredWitnessGate("mvn-verify")
                .build();
        HarnessCommandGateway gw = newJdbcGateway(contract);

        HarnessActor builder = HarnessActor.agent("builder-g");
        HarnessActor reviewer = HarnessActor.agent("reviewer-g");
        HarnessActor owner = HarnessActor.owner("owner-g");

        TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                .taskId("task-gate-1").scopeKey("repo-g").title("Gated task").build(), builder);
        ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                .executionId("exec-gate-1").taskId(task.getTaskId()).scopeKey("repo-g").build());
        ExecutionRecord claimed = gw.claimExecution(exec.getExecutionId(), "worker-g", 60_000L);
        gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(claimed.getExecutionId())
                .leaseId(claimed.getLeaseId())
                .fencingToken(claimed.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("built")
                .build());
        SubmissionRecord sub = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                HarnessSubmissionSpec.builder().completionClaim("ready").build(), builder);

        // 1. All 3 gates missing initially -> evaluateSubmissionGates lists all 3, completeTask fails with GATE_UNSATISFIED
        VersionedGovernanceSupport.GateSummary initialSummary = gw.evaluateSubmissionGates(sub.getSubmissionId());
        Assert.assertFalse(initialSummary.isReady());
        Assert.assertEquals(3, initialSummary.getRequiredCount());
        Assert.assertEquals(0, initialSummary.getSatisfiedCount());
        Assert.assertTrue(initialSummary.getMissingGates().contains("independent_review"));
        Assert.assertTrue(initialSummary.getMissingGates().contains("owner_consent"));
        Assert.assertTrue(initialSummary.getMissingGates().contains("witness:mvn-verify"));

        try {
            gw.completeTask(task.getTaskId(), sub.getSubmissionId(), owner);
            Assert.fail("Completion must fail with GATE_UNSATISFIED while gates are missing");
        } catch (HarnessStoreException ex) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED, ex.getErrorCode());
        }

        // 2. Approve independent review + owner consent, witness still missing -> still GATE_UNSATISFIED
        gw.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(sub.getSubmissionId())
                .expectedSubmissionVersion(Integer.valueOf(1))
                .submissionDigest(sub.getSubmissionDigest())
                .verdict(ReviewVerdict.APPROVED)
                .findingsSummary("clean diff")
                .build(), reviewer);
        gw.reviewConsent(ContentPinnedConsentSpec.builder()
                .submissionId(sub.getSubmissionId())
                .expectedSubmissionVersion(Integer.valueOf(1))
                .submissionDigest(sub.getSubmissionDigest())
                .approved(true)
                .rationale("ship it")
                .build(), owner);

        VersionedGovernanceSupport.GateSummary midSummary = gw.evaluateSubmissionGates(sub.getSubmissionId());
        Assert.assertFalse(midSummary.isReady());
        Assert.assertEquals(2, midSummary.getSatisfiedCount());
        Assert.assertEquals(Collections.singletonList("witness:mvn-verify"), midSummary.getMissingGates());

        try {
            gw.completeTask(task.getTaskId(), sub.getSubmissionId(), owner);
            Assert.fail("Completion must remain blocked while witness:mvn-verify is missing");
        } catch (HarnessConflictException ex) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED, ex.getErrorCode());
        }

        // 3. Witness run passes -> all 3 gates satisfied -> completeTask succeeds!
        gw.witnessRerun(WitnessRunSpec.builder()
                .taskId(task.getTaskId())
                .executionId(exec.getExecutionId())
                .submissionId(sub.getSubmissionId())
                .gateName("mvn-verify")
                .command("mvn test")
                .build(), req -> WitnessResult.builder()
                .passed(true)
                .exitCode(0)
                .output("all green")
                .summary("mvn-verify passed")
                .build(), HarnessActor.system("ci-witness"));

        VersionedGovernanceSupport.GateSummary readySummary = gw.evaluateSubmissionGates(sub.getSubmissionId());
        Assert.assertTrue(readySummary.isReady());
        Assert.assertEquals(3, readySummary.getSatisfiedCount());
        Assert.assertTrue(readySummary.getMissingGates().isEmpty());

        TaskRecord done = gw.completeTask(task.getTaskId(), sub.getSubmissionId(), owner);
        Assert.assertEquals(TaskStatus.DONE, done.getStatus());
    }

    @Test
    public void blobStoreDedupLocalOnlyGuardAndHostLocalPathRejection() {
        HarnessCommandGateway gw = newJdbcGateway(HarnessContract.builder().build());
        ArtifactStoreService artifactService = new ArtifactStoreService(gw);
        HarnessActor uploader = HarnessActor.agent("edge-worker-1");

        byte[] payload = "binary-or-utf8-artifact-content-\u4e2d\u6587".getBytes(StandardCharsets.UTF_8);

        // 1. CENTER_PUBLISHED stores in HarnessBlobStore and deduplicates identical content
        TypedArtifactRecord first = artifactService.publishArtifact(
                ArtifactStoreService.PublishArtifactRequest.builder()
                        .artifactId("art-center-1")
                        .scopeKey("repo-b")
                        .name("summary.md")
                        .contentType("text/markdown")
                        .content(payload)
                        .availabilityScope(ArtifactAvailabilityScope.CENTER_PUBLISHED)
                        .build(), uploader);
        TypedArtifactRecord second = artifactService.publishArtifact(
                ArtifactStoreService.PublishArtifactRequest.builder()
                        .artifactId("art-center-2")
                        .scopeKey("repo-b")
                        .name("summary-copy.md")
                        .contentType("text/markdown")
                        .content(payload)
                        .availabilityScope(ArtifactAvailabilityScope.CENTER_PUBLISHED)
                        .build(), uploader);
        Assert.assertTrue(first.isDownloadable());
        Assert.assertEquals(first.getSha256(), second.getSha256());
        Assert.assertEquals(first.getBlobUri(), second.getBlobUri());
        Assert.assertFalse(VersionedGovernanceSupport.isHostLocalPath(first.getBlobUri()));

        ArtifactStoreService.ArtifactContentResult fetched = artifactService.readArtifactContent("art-center-1");
        Assert.assertArrayEquals(payload, fetched.getBytes());
        Assert.assertEquals("\"" + first.getSha256() + "\"", fetched.getEtag());

        // 2. LOCAL_ONLY preserves metadata without blob bytes and blocks remote content download
        TypedArtifactRecord localOnly = artifactService.publishArtifact(
                ArtifactStoreService.PublishArtifactRequest.builder()
                        .artifactId("art-local-1")
                        .scopeKey("repo-b")
                        .name("local-debug.dump")
                        .contentType("application/octet-stream")
                        .sizeBytes(4096L)
                        .availabilityScope(ArtifactAvailabilityScope.LOCAL_ONLY)
                        .build(), uploader);
        Assert.assertEquals(ArtifactAvailabilityScope.LOCAL_ONLY, localOnly.effectiveAvailabilityScope());
        Assert.assertFalse(localOnly.isDownloadable());
        Assert.assertNull(localOnly.getBlobUri());

        try {
            artifactService.readArtifactContent("art-local-1");
            Assert.fail("LOCAL_ONLY artifact content download must fail with ARTIFACT_LOCAL_ONLY");
        } catch (HarnessConflictException ex) {
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_ARTIFACT_LOCAL_ONLY, ex.getErrorCode());
        }

        // 3. Rejects host OS local paths as blobUri
        try {
            artifactService.publishArtifact(
                    ArtifactStoreService.PublishArtifactRequest.builder()
                            .artifactId("art-bad-win-path")
                            .scopeKey("repo-b")
                            .name("secret.txt")
                            .blobUri("C:\\Users\\alice\\secret.txt")
                            .availabilityScope(ArtifactAvailabilityScope.LOCAL_ONLY)
                            .build(), uploader);
            Assert.fail("Windows host local path must be rejected");
        } catch (HarnessValidationException expected) {
            Assert.assertTrue(expected.getMessage().contains("host OS local paths"));
        }

        try {
            artifactService.publishArtifact(
                    ArtifactStoreService.PublishArtifactRequest.builder()
                            .artifactId("art-bad-unix-path")
                            .scopeKey("repo-b")
                            .name("secret.txt")
                            .blobUri("file:///etc/passwd")
                            .availabilityScope(ArtifactAvailabilityScope.LOCAL_ONLY)
                            .build(), uploader);
            Assert.fail("file:// URI must be rejected");
        } catch (HarnessValidationException expected) {
            Assert.assertTrue(expected.getMessage().contains("host OS local paths"));
        }
    }

    @Test
    public void postSubmissionArtifactUploadRecomputesDigestAcrossJdbcAndFileStoresAndBlocksPostConsentMutation() {
        HarnessContract contract = HarnessContract.builder()
                .requiresIndependentReview(true)
                .requiresApprovedReview(true)
                .requiresContentPinnedConsent(true)
                .requiresCompletionEvidence(false)
                .build();

        // Test both JdbcHarnessStore (incremental path) and FileHarnessStore (full-state path)
        FileHarnessStore fileStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(tempDir.resolve("file-f1-store"))
                .harnessId("file-f1")
                .build());
        HarnessCommandGateway fileGw = new HarnessCommandGateway(fileStore, contract, HarnessActor.agent("center"));
        fileGw.setBlobStore(new LocalHarnessBlobStore(tempDir.resolve("blobs-file-f1")));

        for (HarnessCommandGateway gw : Arrays.asList(newJdbcGateway(contract), fileGw)) {
            ArtifactStoreService artifactService = new ArtifactStoreService(gw);
            HarnessActor builder = HarnessActor.agent("builder-f1");
            HarnessActor reviewer = HarnessActor.agent("reviewer-f1");
            HarnessActor owner = HarnessActor.owner("owner-f1");

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-f1-post").scopeKey("repo-f1").title("Post-submit artifact").build(), builder);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-f1-post").taskId(task.getTaskId()).scopeKey("repo-f1").build());
            ExecutionRecord claimed = gw.claimExecution(exec.getExecutionId(), "worker-f1", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("done")
                    .build());
            SubmissionRecord subBefore = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("initial submission").build(), builder);
            String digestBefore = subBefore.getSubmissionDigest();

            // Attach artifact AFTER submitTask referencing submissionId
            TypedArtifactRecord lateArt = artifactService.publishArtifact(
                    ArtifactStoreService.PublishArtifactRequest.builder()
                            .artifactId("art-post-1")
                            .scopeKey("repo-f1")
                            .taskId(task.getTaskId())
                            .submissionId(subBefore.getSubmissionId())
                            .name("late-log.txt")
                            .contentType("text/plain")
                            .content("late artifact bytes".getBytes(StandardCharsets.UTF_8))
                            .availabilityScope(ArtifactAvailabilityScope.CENTER_PUBLISHED)
                            .build(), builder);
            Assert.assertEquals(subBefore.getSubmissionId(), lateArt.getSubmissionId());

            SubmissionRecord subAfter = gw.getSubmission(subBefore.getSubmissionId());
            Assert.assertNotNull(subAfter);
            Assert.assertTrue(subAfter.getArtifactIds().contains("art-post-1"));
            String expectedDigest = HarnessDigests.computeSubmissionDigest(subAfter);
            Assert.assertEquals(expectedDigest, subAfter.getSubmissionDigest());
            Assert.assertNotEquals("Attaching artifact must recompute submissionDigest", digestBefore, expectedDigest);

            // Review + Consent + Complete using the synchronized digest MUST succeed cleanly
            ExecutionReviewRecord rev = gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(subAfter.getSubmissionId())
                    .expectedSubmissionVersion(Integer.valueOf(1))
                    .submissionDigest(subAfter.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .findingsSummary("post-upload verified")
                    .build(), reviewer);
            Assert.assertEquals(ReviewVerdict.APPROVED, rev.getVerdict());

            ContentPinnedConsentRecord consent = gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(subAfter.getSubmissionId())
                    .expectedSubmissionVersion(Integer.valueOf(1))
                    .submissionDigest(subAfter.getSubmissionDigest())
                    .approved(true)
                    .rationale("approved post-upload digest")
                    .build(), owner);
            Assert.assertTrue(consent.isApproved());

            // Attaching another artifact AFTER approved owner consent MUST be rejected with conflict
            try {
                artifactService.publishArtifact(
                        ArtifactStoreService.PublishArtifactRequest.builder()
                                .artifactId("art-post-after-consent")
                                .scopeKey("repo-f1")
                                .taskId(task.getTaskId())
                                .submissionId(subAfter.getSubmissionId())
                                .name("tamper.txt")
                                .contentType("text/plain")
                                .content("tamper".getBytes(StandardCharsets.UTF_8))
                                .availabilityScope(ArtifactAvailabilityScope.CENTER_PUBLISHED)
                                .build(), builder);
                Assert.fail("Attaching artifact after owner consent must be rejected");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals("SUBMISSION_CONSENTED", expected.getErrorCode());
            }

            TaskRecord done = gw.completeTask(task.getTaskId(), subAfter.getSubmissionId(), owner);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        }
    }
}
