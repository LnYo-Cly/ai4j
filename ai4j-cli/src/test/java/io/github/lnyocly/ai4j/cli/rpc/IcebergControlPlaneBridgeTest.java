package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEscalateSpec;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public class IcebergControlPlaneBridgeTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testHarnessPostRouteMappings() {
        Assert.assertNull("Legacy /harness/backend route must be removed",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/backend"));
        Assert.assertEquals("harness.trace",
                Ai4jHttpDaemonServer.mapHarnessPostPathToRpc("/harness/trace"));
    }

    @Test
    public void testEventThrottleCoalescesRapidCalls() throws Exception {
        final AtomicInteger overviewEmits = new AtomicInteger(0);
        final AtomicInteger agentsEmits = new AtomicInteger(0);
        try (HarnessEventThrottleSupport throttle = new HarnessEventThrottleSupport(
                80L,
                80L,
                new Runnable() {
                    @Override
                    public void run() {
                        overviewEmits.incrementAndGet();
                    }
                },
                new Runnable() {
                    @Override
                    public void run() {
                        agentsEmits.incrementAndGet();
                    }
                })) {
            for (int i = 0; i < 25; i++) {
                throttle.requestOverviewEmit();
                throttle.requestAgentsEmit();
            }
            Assert.assertTrue("Leading overview emit should fire immediately", overviewEmits.get() >= 1);
            Assert.assertTrue("Leading agents emit should fire immediately", agentsEmits.get() >= 1);
            Thread.sleep(240L);
            Assert.assertTrue("Overview emits should coalesce to leading+trailing (<= 3), got " + overviewEmits.get(),
                    overviewEmits.get() >= 2 && overviewEmits.get() <= 3);
            Assert.assertTrue("Agents emits should coalesce to leading+trailing (<= 3), got " + agentsEmits.get(),
                    agentsEmits.get() >= 2 && agentsEmits.get() <= 3);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testBuildGlobalInboxAcrossMultipleWorkspaces() throws Exception {
        Path ai4jHome = tempFolder.newFolder("ai4j-home").toPath();
        Path wsAlpha = tempFolder.newFolder("ws-alpha").toPath().toAbsolutePath().normalize();
        Path wsBeta = tempFolder.newFolder("ws-beta").toPath().toAbsolutePath().normalize();
        Path wsEmpty = tempFolder.newFolder("ws-empty").toPath().toAbsolutePath().normalize();

        WorkspaceProvisioningService provisioner = new WorkspaceProvisioningService(ai4jHome);
        provisioner.registerLocal(wsAlpha, "Alpha");
        provisioner.registerLocal(wsBeta, "Beta");
        provisioner.registerLocal(wsEmpty, "Empty");

        // Seed Alpha with: 1 pending-approval IN_REVIEW task (+ evidence + review), 1 already-consented IN_REVIEW task, 1 OPEN escalation
        String alphaScope = wsAlpha.toString().replace('\\', '/');
        FileHarnessStore alphaStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(wsAlpha.resolve(".ai4j").resolve("harness"))
                .harnessId(HarnessControlPlaneStoreSupport.deriveHarnessId(alphaScope))
                .build());
        HarnessActor owner = HarnessActor.human("owner");
        HarnessActor worker = HarnessActor.agent("worker-1");
        HarnessActor reviewer = HarnessActor.human("qa-reviewer");
        SubmissionRecord approvalSub;
        try (HarnessCommandGateway alphaGw = new HarnessCommandGateway(alphaStore)) {
            TaskRecord approvalTask = alphaGw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(alphaScope)
                    .title("Implement Iceberg Inbox")
                    .goal("Aggregate governance items across workspaces")
                    .build(), owner);
            ExecutionRecord approvalExec = alphaGw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(alphaScope)
                    .taskId(approvalTask.getTaskId())
                    .inputSummary("Build aggregator")
                    .build(), worker);
            alphaGw.claimExecution(approvalExec.getExecutionId(), "local-daemon", 60000L);
            EvidenceRecord testEv = alphaGw.recordEvidence(HarnessEvidenceSpec.builder()
                    .scopeKey(alphaScope)
                    .taskId(approvalTask.getTaskId())
                    .executionId(approvalExec.getExecutionId())
                    .kind("verify-command")
                    .location("cmd://mvn test")
                    .summary("[EXIT 0] all tests passed")
                    .build(), worker);
            EvidenceRecord diffEv = alphaGw.recordEvidence(HarnessEvidenceSpec.builder()
                    .scopeKey(alphaScope)
                    .taskId(approvalTask.getTaskId())
                    .executionId(approvalExec.getExecutionId())
                    .kind("git-diff")
                    .location("git://main")
                    .summary("2 files changed, 40 insertions(+)")
                    .build(), worker);
            approvalSub = alphaGw.submitTask(approvalTask.getTaskId(), approvalExec.getExecutionId(),
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Inbox aggregator ready for owner review")
                            .commitSha("abc1234")
                            .treeHash("tree5678")
                            .evidenceIds(Arrays.asList(testEv.getEvidenceId(), diffEv.getEvidenceId()))
                            .build(), worker);
            alphaGw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(approvalSub.getSubmissionId())
                    .submissionDigest(approvalSub.getSubmissionDigest())
                    .verdict(ReviewVerdict.APPROVED)
                    .findingsSummary("Approved with one non-blocking style note")
                    .findings(Collections.singletonList(
                            ReviewFinding.builder().findingId("F-2").severity(ReviewFinding.Severity.INFO)
                                    .summary("Optional style note").blocking(false).build()))
                    .build(), reviewer);

            // Consented IN_REVIEW task should NOT show up as a pending approval
            TaskRecord consentedTask = alphaGw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(alphaScope)
                    .title("Already Approved Task")
                    .goal("Should not appear in approval inbox")
                    .build(), owner);
            ExecutionRecord consentedExec = alphaGw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(alphaScope)
                    .taskId(consentedTask.getTaskId())
                    .inputSummary("Done")
                    .build(), worker);
            alphaGw.claimExecution(consentedExec.getExecutionId(), "local-daemon", 60000L);
            SubmissionRecord consentedSub = alphaGw.submitTask(consentedTask.getTaskId(), consentedExec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("Signed off").build(), worker);
            alphaGw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(consentedSub.getSubmissionId())
                    .submissionDigest(consentedSub.getSubmissionDigest())
                    .approved(true)
                    .rationale("Human owner approved")
                    .build(), owner);

            alphaGw.escalate(HarnessEscalateSpec.builder()
                    .scopeKey(alphaScope)
                    .taskId(approvalTask.getTaskId())
                    .executionId(approvalExec.getExecutionId())
                    .question("Should we enable strict consent on Alpha?")
                    .options(Arrays.asList("strict", "standard"))
                    .recommend("strict")
                    .reason("Production repository policy")
                    .createWait(false)
                    .build(), worker);
        }

        // Seed Beta with: 1 PROPOSED decision, 1 BLOCKED exception task
        String betaScope = wsBeta.toString().replace('\\', '/');
        FileHarnessStore betaStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(wsBeta.resolve(".ai4j").resolve("harness"))
                .harnessId(HarnessControlPlaneStoreSupport.deriveHarnessId(betaScope))
                .build());
        try (HarnessCommandGateway betaGw = new HarnessCommandGateway(betaStore)) {
            betaGw.proposeDecision(HarnessDecisionSpec.builder()
                    .scopeKey(betaScope)
                    .question("Select event throttle interval")
                    .chosenOption("350ms")
                    .rejected(Arrays.asList("0ms", "2000ms"))
                    .rationale("Balances responsiveness and serialization overhead")
                    .build(), worker);
            TaskRecord blockedTask = betaGw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(betaScope)
                    .title("Deploy Beta Indexer")
                    .goal("Run nightly indexing")
                    .build(), owner);
            betaGw.transitionTask(blockedTask.getTaskId(), TaskStatus.BLOCKED, "Missing upstream credential");
        }

        Map<String, Object> inbox = MultiWorkspaceInboxAggregator.buildGlobalInbox(
                new ConcurrentHashMap<String, TuiBridgeService>(), provisioner);

        Assert.assertEquals(Integer.valueOf(3), inbox.get("workspacesScanned"));
        Assert.assertTrue("Inactive workspace without harness dir must not be mutated",
                Files.notExists(wsEmpty.resolve(".ai4j").resolve("harness")));
        Assert.assertEquals(Integer.valueOf(4), inbox.get("totalCount"));

        Map<String, Object> counts = (Map<String, Object>) inbox.get("counts");
        Assert.assertEquals(Integer.valueOf(1), counts.get("escalation"));
        Assert.assertEquals(Integer.valueOf(1), counts.get("decision"));
        Assert.assertEquals(Integer.valueOf(1), counts.get("approval"));
        Assert.assertEquals(Integer.valueOf(1), counts.get("exception"));

        List<Map<String, Object>> items = (List<Map<String, Object>>) inbox.get("items");
        Assert.assertEquals(4, items.size());
        long prevUpdated = Long.MAX_VALUE;
        Map<String, Object> approvalItem = null;
        Map<String, Object> escalationItem = null;
        Map<String, Object> decisionItem = null;
        Map<String, Object> exceptionItem = null;
        for (Map<String, Object> item : items) {
            Assert.assertEquals("local", item.get("source"));
            long curUpdated = ((Number) item.get("updatedAtEpochMs")).longValue();
            Assert.assertTrue("Items must be sorted descending by updatedAtEpochMs", curUpdated <= prevUpdated);
            prevUpdated = curUpdated;
            String cat = String.valueOf(item.get("category"));
            if ("approval".equals(cat)) approvalItem = item;
            else if ("escalation".equals(cat)) escalationItem = item;
            else if ("decision".equals(cat)) decisionItem = item;
            else if ("exception".equals(cat)) exceptionItem = item;
        }

        Assert.assertNotNull(approvalItem);
        Assert.assertEquals("Alpha", approvalItem.get("workspaceName"));
        Assert.assertEquals(approvalSub.getSubmissionDigest(), approvalItem.get("submissionDigest"));
        Assert.assertEquals("abc1234", approvalItem.get("commitSha"));
        Assert.assertEquals("tree5678", approvalItem.get("treeHash"));
        Assert.assertEquals(Integer.valueOf(2), approvalItem.get("evidenceCount"));
        Assert.assertEquals("APPROVED", approvalItem.get("reviewVerdict"));
        Assert.assertEquals(Integer.valueOf(0), approvalItem.get("blockingFindingsCount"));
        Assert.assertEquals("2 files changed, 40 insertions(+)", approvalItem.get("diffStat"));

        Assert.assertNotNull(escalationItem);
        Assert.assertEquals("strict", escalationItem.get("recommendedOption"));
        Assert.assertNotNull(decisionItem);
        Assert.assertEquals("Beta", decisionItem.get("workspaceName"));
        Assert.assertEquals("350ms", decisionItem.get("chosenOption"));
        Assert.assertNotNull(exceptionItem);
        Assert.assertEquals("Missing upstream credential", exceptionItem.get("blockedReason"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testTracePathNormalizesSeparatorsAndOverviewEnrichesTasks() throws Exception {
        Path ws = tempFolder.newFolder("ws-trace").toPath().toAbsolutePath().normalize();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(
                ws,
                new Supplier<String>() { @Override public String get() { return "sess-1"; } },
                new Supplier<String>() { @Override public String get() { return "ai4j-agent"; } },
                null);
        try {
            HarnessCommandGateway gw = cp.getGateway();
            String scope = cp.getScopeKey();
            HarnessActor owner = HarnessActor.human("owner");
            HarnessActor worker = HarnessActor.agent("worker-trace");

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(scope)
                    .title("Refactor PaymentRouter")
                    .goal("Migrate src/main/java/com/acme/PaymentRouter.java to async queue")
                    .tags(Collections.singletonList("src/main/java/com/acme/PaymentRouter.java"))
                    .build(), owner);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(scope)
                    .taskId(task.getTaskId())
                    .inputSummary("Refactor router")
                    .build(), worker);
            gw.claimExecution(exec.getExecutionId(), "local-daemon", 60000L);
            EvidenceRecord diffEv = gw.recordEvidence(HarnessEvidenceSpec.builder()
                    .scopeKey(scope)
                    .taskId(task.getTaskId())
                    .executionId(exec.getExecutionId())
                    .kind("git-diff")
                    .location("src\\main\\java\\com\\acme\\PaymentRouter.java")
                    .summary("1 file changed, 18 insertions(+)")
                    .build(), worker);
            SubmissionRecord sub = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Updated PaymentRouter cleanly")
                            .verificationNotes("Verified src/main/java/com/acme/PaymentRouter.java")
                            .commitSha("feed123")
                            .treeHash("beef456")
                            .deliverables(Collections.singletonList("src/main/java/com/acme/PaymentRouter.java"))
                            .evidenceIds(Collections.singletonList(diffEv.getEvidenceId()))
                            .build(), worker);
            gw.recordFact(HarnessFactSpec.builder()
                    .scopeKey(scope)
                    .taskId(task.getTaskId())
                    .statement("src/main/java/com/acme/PaymentRouter.java requires idempotent retries")
                    .source("code-audit")
                    .observedCommit("feed123")
                    .build(), worker);
            DecisionRecord dec = gw.proposeDecision(HarnessDecisionSpec.builder()
                    .scopeKey(scope)
                    .taskId(task.getTaskId())
                    .question("Keep synchronous lock in PaymentRouter?")
                    .chosenOption("sync-lock")
                    .rejected(Collections.singletonList("unbounded-queue"))
                    .rationale("Initial proposal for src/main/java/com/acme/PaymentRouter.java")
                    .build(), worker);
            gw.resolveDecision(dec.getDecisionId(), DecisionStatus.REJECTED,
                    "Rejected sync-lock for src\\main\\java\\com\\acme\\PaymentRouter.java due to deadlock risk", owner);

            ObjectNode query = CliJson.newObject();
            query.put("path", "src\\main\\java\\com\\acme\\paymentrouter.java");
            Map<String, Object> trace = MultiWorkspaceInboxAggregator.tracePath(cp, query);

            Assert.assertEquals(Integer.valueOf(5), trace.get("totalMatches"));
            List<Map<String, Object>> decisions = (List<Map<String, Object>>) trace.get("decisions");
            Assert.assertEquals(1, decisions.size());
            Assert.assertEquals("REJECTED", decisions.get(0).get("status"));
            Assert.assertTrue(String.valueOf(decisions.get(0).get("whyNot")).contains("deadlock risk"));
            Assert.assertEquals(1, ((List<?>) trace.get("facts")).size());
            Assert.assertEquals(1, ((List<?>) trace.get("tasks")).size());
            Assert.assertEquals(1, ((List<?>) trace.get("evidence")).size());
            Assert.assertEquals(1, ((List<?>) trace.get("submissions")).size());

            // Verify HarnessControlPlaneService.overview enriches real task governance fields
            Map<String, Object> ov = cp.overview("owner");
            List<Map<String, Object>> ovTasks = (List<Map<String, Object>>) ov.get("tasks");
            Assert.assertEquals(1, ovTasks.size());
            Map<String, Object> enriched = ovTasks.get(0);
            Assert.assertEquals(sub.getSubmissionDigest(), enriched.get("submissionDigest"));
            Assert.assertEquals("feed123", enriched.get("commitSha"));
            Assert.assertEquals("beef456", enriched.get("treeHash"));
            Assert.assertEquals(Integer.valueOf(1), enriched.get("evidenceCount"));
            Assert.assertEquals(Integer.valueOf(0), enriched.get("blockingFindingsCount"));
            Assert.assertEquals("1 file changed, 18 insertions(+)", enriched.get("diffStat"));
        } finally {
            cp.close();
        }
    }
}
