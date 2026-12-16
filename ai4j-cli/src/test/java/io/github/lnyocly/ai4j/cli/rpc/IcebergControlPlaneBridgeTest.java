package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEscalateSpec;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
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
import java.util.LinkedHashMap;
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

    @Test
    @SuppressWarnings("unchecked")
    public void testPrimarySessionIdRoundTripUpdateAndLegacyTolerance() throws Exception {
        Path ws = tempFolder.newFolder("ws-primary-session").toPath().toAbsolutePath().normalize();
        HarnessControlPlaneService cp = new HarnessControlPlaneService(
                ws,
                new Supplier<String>() { @Override public String get() { return "sess-active-default"; } },
                new Supplier<String>() { @Override public String get() { return "ai4j-agent"; } },
                null);
        String explicitTaskId;
        String fallbackTaskId;
        String blankTaskId;
        String legacyTaskId;
        try {
            // 1. Explicit primarySessionId + custom metadata preserved
            ObjectNode explicitParams = CliJson.newObject();
            explicitParams.put("title", "Explicit Origin Task");
            explicitParams.put("primarySessionId", "  sess-origin-1  ");
            ObjectNode extraMeta = CliJson.newObject();
            extraMeta.put("origin", "chat-drawer");
            explicitParams.set("metadata", extraMeta);
            Map<String, Object> explicitCreated = cp.createTask(explicitParams);
            Map<String, Object> explicitTask = (Map<String, Object>) explicitCreated.get("task");
            explicitTaskId = String.valueOf(explicitTask.get("taskId"));
            Assert.assertEquals("sess-origin-1", explicitTask.get("primarySessionId"));
            Map<String, Object> storedMeta = (Map<String, Object>) explicitTask.get("metadata");
            Assert.assertEquals("sess-origin-1", storedMeta.get("primarySessionId"));
            Assert.assertEquals("chat-drawer", storedMeta.get("origin"));

            // 2. Omitted primarySessionId falls back to active sessionIdSupplier without locking ExecutionRecord.sessionId
            ObjectNode fallbackParams = CliJson.newObject();
            fallbackParams.put("title", "Fallback Origin Task");
            fallbackParams.put("autoStart", true);
            Map<String, Object> fallbackCreated = cp.createTask(fallbackParams);
            Map<String, Object> fallbackTask = (Map<String, Object>) fallbackCreated.get("task");
            Map<String, Object> fallbackExec = (Map<String, Object>) fallbackCreated.get("execution");
            fallbackTaskId = String.valueOf(fallbackTask.get("taskId"));
            Assert.assertEquals("sess-active-default", fallbackTask.get("primarySessionId"));
            Assert.assertNotEquals("ExecutionRecord.sessionId must not lock onto primarySessionId",
                    "sess-active-default", fallbackExec.get("sessionId"));

            // 3. Explicit blank primarySessionId leaves field unset without falling back
            ObjectNode blankParams = CliJson.newObject();
            blankParams.put("title", "Unbound Blank Task");
            blankParams.put("primarySessionId", "   ");
            Map<String, Object> blankCreated = cp.createTask(blankParams);
            Map<String, Object> blankTask = (Map<String, Object>) blankCreated.get("task");
            blankTaskId = String.valueOf(blankTask.get("taskId"));
            Assert.assertNull(blankTask.get("primarySessionId"));

            // 4. Legacy task created directly without primarySessionId is tolerated safely
            Map<String, Object> legacyMeta = new LinkedHashMap<String, Object>();
            legacyMeta.put("customKey", "keep-me");
            TaskRecord legacyRecord = cp.getGateway().createTask(HarnessTaskSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .title("Legacy Metadata Task")
                    .goal("Zero migration check")
                    .metadata(legacyMeta)
                    .build(), HarnessActor.human("owner"));
            legacyTaskId = legacyRecord.getTaskId();

            Map<String, Object> initialOverview = cp.overview("owner");
            List<Map<String, Object>> initialTasks = (List<Map<String, Object>>) initialOverview.get("tasks");
            Map<String, Map<String, Object>> byId = new LinkedHashMap<String, Map<String, Object>>();
            for (Map<String, Object> row : initialTasks) {
                byId.put(String.valueOf(row.get("taskId")), row);
            }
            Assert.assertEquals("sess-origin-1", byId.get(explicitTaskId).get("primarySessionId"));
            Assert.assertEquals("sess-active-default", byId.get(fallbackTaskId).get("primarySessionId"));
            Assert.assertNull(byId.get(blankTaskId).get("primarySessionId"));
            Assert.assertNull(byId.get(legacyTaskId).get("primarySessionId"));

            // 5. startTask, updateTask, transitionTask, promoteTodo, startSquadRun bind & preserve metadata
            ObjectNode startP = CliJson.newObject();
            startP.put("taskId", legacyTaskId);
            startP.put("primarySessionId", "sess-started-2");
            Map<String, Object> started = cp.startTask(startP);
            Map<String, Object> startedTask = (Map<String, Object>) started.get("task");
            Map<String, Object> startedExec = (Map<String, Object>) started.get("execution");
            Assert.assertEquals("sess-started-2", startedTask.get("primarySessionId"));
            Assert.assertNotEquals("startTask must not lock ExecutionRecord.sessionId onto primarySessionId",
                    "sess-started-2", startedExec.get("sessionId"));
            Assert.assertEquals("keep-me", ((Map<String, Object>) startedTask.get("metadata")).get("customKey"));

            ObjectNode updateP = CliJson.newObject();
            updateP.put("taskId", legacyTaskId);
            updateP.put("primarySessionId", "sess-updated-3");
            Map<String, Object> updated = cp.updateTask(updateP);
            Map<String, Object> updatedTask = (Map<String, Object>) updated.get("task");
            Assert.assertEquals("sess-updated-3", updatedTask.get("primarySessionId"));
            Assert.assertEquals("keep-me", ((Map<String, Object>) updatedTask.get("metadata")).get("customKey"));

            ObjectNode transP = CliJson.newObject();
            transP.put("taskId", legacyTaskId);
            transP.put("status", "BLOCKED");
            transP.put("reason", "Need input");
            transP.put("primarySessionId", "sess-blocked-4");
            Map<String, Object> transitioned = cp.transitionTask(transP);
            Assert.assertEquals("sess-blocked-4", ((Map<String, Object>) transitioned.get("task")).get("primarySessionId"));

            ObjectNode clearP = CliJson.newObject();
            clearP.put("taskId", legacyTaskId);
            clearP.put("primarySessionId", "");
            Map<String, Object> cleared = cp.updateTask(clearP);
            Map<String, Object> clearedTask = (Map<String, Object>) cleared.get("task");
            Assert.assertNull("Synthetic lease sessionId must not leak into primarySessionId", clearedTask.get("primarySessionId"));
            Assert.assertNull(((Map<String, Object>) clearedTask.get("metadata")).get("primarySessionId"));
            Assert.assertEquals("keep-me", ((Map<String, Object>) clearedTask.get("metadata")).get("customKey"));

            ObjectNode todoP = CliJson.newObject();
            todoP.put("title", "Todo to promote");
            Map<String, Object> todoRes = cp.createTodo(todoP);
            String todoId = String.valueOf(((Map<String, Object>) todoRes.get("todo")).get("todoId"));
            ObjectNode promoteP = CliJson.newObject();
            promoteP.put("todoId", todoId);
            promoteP.put("primarySessionId", "sess-todo-5");
            Map<String, Object> promoted = cp.promoteTodo(promoteP);
            Assert.assertEquals("sess-todo-5", ((Map<String, Object>) promoted.get("task")).get("primarySessionId"));

            ObjectNode squadP = CliJson.newObject();
            squadP.put("taskId", blankTaskId);
            squadP.put("objective", "Coordinate review");
            squadP.put("primarySessionId", "sess-squad-6");
            cp.startSquadRun(squadP);
            Assert.assertEquals("sess-squad-6",
                    HarnessPrimarySessionSupport.extractPrimarySessionId(cp.getGateway().getTask(blankTaskId)));

            // 6. Overview projects primarySessionId onto linked escalations and decisions
            cp.getGateway().escalate(HarnessEscalateSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .taskId(explicitTaskId)
                    .question("Approve migration-free metadata?")
                    .options(Arrays.asList("yes", "no"))
                    .recommend("yes")
                    .createWait(false)
                    .build(), HarnessActor.agent("worker-1"));
            cp.getGateway().proposeDecision(HarnessDecisionSpec.builder()
                    .scopeKey(cp.getScopeKey())
                    .taskId(explicitTaskId)
                    .question("Keep session link in task metadata?")
                    .chosenOption("yes")
                    .build(), HarnessActor.agent("worker-1"));

            Map<String, Object> enrichedOverview = cp.overview("owner");
            List<Map<String, Object>> ovEscalations = (List<Map<String, Object>>) enrichedOverview.get("escalations");
            List<Map<String, Object>> ovDecisions = (List<Map<String, Object>>) enrichedOverview.get("decisions");
            Assert.assertEquals(1, ovEscalations.size());
            Assert.assertEquals("sess-origin-1", ovEscalations.get(0).get("primarySessionId"));
            Assert.assertEquals(1, ovDecisions.size());
            Assert.assertEquals("sess-origin-1", ovDecisions.get(0).get("primarySessionId"));
        } finally {
            cp.close();
        }

        // 7. Re-open fresh service on same workspace directory to prove durable zero-migration reload
        HarnessControlPlaneService reloaded = new HarnessControlPlaneService(ws, null, null, null);
        try {
            Map<String, Object> ov = reloaded.overview("owner");
            List<Map<String, Object>> tasks = (List<Map<String, Object>>) ov.get("tasks");
            String foundExplicit = null;
            String foundSquad = null;
            for (Map<String, Object> row : tasks) {
                if (explicitTaskId.equals(row.get("taskId"))) foundExplicit = (String) row.get("primarySessionId");
                if (blankTaskId.equals(row.get("taskId"))) foundSquad = (String) row.get("primarySessionId");
            }
            Assert.assertEquals("sess-origin-1", foundExplicit);
            Assert.assertEquals("sess-squad-6", foundSquad);
        } finally {
            reloaded.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testGlobalInboxProjectsPrimarySessionIdAcrossWorkspaces() throws Exception {
        Path ai4jHome = tempFolder.newFolder("ai4j-home-session").toPath();
        Path wsAlpha = tempFolder.newFolder("ws-sess-alpha").toPath().toAbsolutePath().normalize();
        Path wsBeta = tempFolder.newFolder("ws-sess-beta").toPath().toAbsolutePath().normalize();

        WorkspaceProvisioningService provisioner = new WorkspaceProvisioningService(ai4jHome);
        provisioner.registerLocal(wsAlpha, "Alpha");
        provisioner.registerLocal(wsBeta, "Beta");

        HarnessActor owner = HarnessActor.human("owner");
        HarnessActor worker = HarnessActor.agent("worker-1");

        // Alpha: approval + escalation on sess-alpha-review, running task on sess-alpha-run, legacy blocked task without session
        String alphaScope = wsAlpha.toString().replace('\\', '/');
        FileHarnessStore alphaStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(wsAlpha.resolve(".ai4j").resolve("harness"))
                .harnessId(HarnessControlPlaneStoreSupport.deriveHarnessId(alphaScope))
                .build());
        try (HarnessCommandGateway alphaGw = new HarnessCommandGateway(alphaStore)) {
            TaskRecord reviewTask = alphaGw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(alphaScope)
                    .title("Alpha Review Task")
                    .goal("Deliver feature")
                    .metadata(Collections.<String, Object>singletonMap("primarySessionId", "sess-alpha-review"))
                    .build(), owner);
            ExecutionRecord reviewExec = alphaGw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(alphaScope)
                    .taskId(reviewTask.getTaskId())
                    .inputSummary("Work")
                    .build(), worker);
            alphaGw.claimExecution(reviewExec.getExecutionId(), "local-daemon", 60000L);
            alphaGw.submitTask(reviewTask.getTaskId(), reviewExec.getExecutionId(),
                    HarnessSubmissionSpec.builder().completionClaim("Ready").build(), worker);
            alphaGw.escalate(HarnessEscalateSpec.builder()
                    .scopeKey(alphaScope)
                    .taskId(reviewTask.getTaskId())
                    .executionId(reviewExec.getExecutionId())
                    .question("Ship to beta?")
                    .options(Arrays.asList("ship", "hold"))
                    .recommend("ship")
                    .createWait(false)
                    .build(), worker);

            TaskRecord runningTask = alphaGw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(alphaScope)
                    .title("Alpha Running Worker")
                    .goal("Compile and verify")
                    .metadata(Collections.<String, Object>singletonMap("primarySessionId", "sess-alpha-run"))
                    .build(), owner);
            ExecutionRecord runningExec = alphaGw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(alphaScope)
                    .taskId(runningTask.getTaskId())
                    .sessionId("sess-alpha-run")
                    .inputSummary("Run")
                    .build(), worker);
            alphaGw.claimExecution(runningExec.getExecutionId(), "local-daemon", 60000L);

            TaskRecord legacyBlocked = alphaGw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(alphaScope)
                    .title("Alpha Legacy Blocked")
                    .goal("No primarySessionId")
                    .build(), owner);
            alphaGw.transitionTask(legacyBlocked.getTaskId(), TaskStatus.BLOCKED, "Legacy blocker");

            // Idle ACTIVE task with NO running execution must NOT falsely inflate runningTaskCount or runningSessionIds
            TaskRecord idleActiveTask = alphaGw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(alphaScope)
                    .title("Alpha Idle Active Ledger Task")
                    .goal("Persistent ledger item without active execution")
                    .metadata(Collections.<String, Object>singletonMap("primarySessionId", "sess-alpha-idle-active"))
                    .build(), owner);
            alphaGw.transitionTask(idleActiveTask.getTaskId(), TaskStatus.ACTIVE, "Open ledger task");
        }

        // Beta: decision linked to sess-beta-dec, failed execution falling back to execution.sessionId, and unlinked decision
        String betaScope = wsBeta.toString().replace('\\', '/');
        FileHarnessStore betaStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(wsBeta.resolve(".ai4j").resolve("harness"))
                .harnessId(HarnessControlPlaneStoreSupport.deriveHarnessId(betaScope))
                .build());
        try (HarnessCommandGateway betaGw = new HarnessCommandGateway(betaStore)) {
            TaskRecord decTask = betaGw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(betaScope)
                    .title("Beta Architecture Task")
                    .goal("Decide routing")
                    .metadata(Collections.<String, Object>singletonMap("primarySessionId", "sess-beta-dec"))
                    .build(), owner);
            betaGw.proposeDecision(HarnessDecisionSpec.builder()
                    .scopeKey(betaScope)
                    .taskId(decTask.getTaskId())
                    .question("Use metadata map for primarySessionId?")
                    .chosenOption("metadata-map")
                    .build(), worker);
            betaGw.proposeDecision(HarnessDecisionSpec.builder()
                    .scopeKey(betaScope)
                    .question("Scope-wide decision without task")
                    .chosenOption("default")
                    .build(), worker);

            TaskRecord execFallbackTask = betaGw.createTask(HarnessTaskSpec.builder()
                    .scopeKey(betaScope)
                    .title("Beta Failed Exec Fallback")
                    .goal("Check execution sessionId fallback")
                    .build(), owner);
            ExecutionRecord failExec = betaGw.createExecution(HarnessExecutionSpec.builder()
                    .scopeKey(betaScope)
                    .taskId(execFallbackTask.getTaskId())
                    .sessionId("sess-beta-exec-fallback")
                    .inputSummary("Attempt")
                    .build(), worker);
            ExecutionRecord claimedFail = betaGw.claimExecution(failExec.getExecutionId(), "local-daemon", 60000L);
            betaGw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimedFail.getExecutionId())
                    .leaseId(claimedFail.getLeaseId())
                    .fencingToken(claimedFail.getFencingToken())
                    .status(ExecutionStatus.FAILED)
                    .error("Simulated test crash")
                    .build());
        }

        Map<String, Object> inbox = MultiWorkspaceInboxAggregator.buildGlobalInbox(
                new ConcurrentHashMap<String, TuiBridgeService>(), provisioner);
        List<Map<String, Object>> items = (List<Map<String, Object>>) inbox.get("items");
        Assert.assertEquals(6, items.size());

        Map<String, Object> byTitle = new LinkedHashMap<String, Object>();
        for (Map<String, Object> item : items) {
            byTitle.put(item.get("category") + ":" + item.get("title"), item.get("primarySessionId"));
        }
        Assert.assertEquals("sess-alpha-review", byTitle.get("approval:Alpha Review Task"));
        Assert.assertEquals("sess-alpha-review", byTitle.get("escalation:Ship to beta?"));
        Assert.assertNull(byTitle.get("exception:Alpha Legacy Blocked"));
        Assert.assertEquals("sess-beta-dec", byTitle.get("decision:Use metadata map for primarySessionId?"));
        Assert.assertNull(byTitle.get("decision:Scope-wide decision without task"));
        Assert.assertEquals("sess-beta-exec-fallback", byTitle.get("exception:Beta Failed Exec Fallback"));

        List<Map<String, Object>> summaries = (List<Map<String, Object>>) inbox.get("workspaceSummaries");
        Assert.assertNotNull(summaries);
        Assert.assertEquals(2, summaries.size());
        Map<String, Map<String, Object>> sumByName = new LinkedHashMap<String, Map<String, Object>>();
        for (Map<String, Object> s : summaries) {
            sumByName.put(String.valueOf(s.get("workspaceName")), s);
        }
        Map<String, Object> alphaSum = sumByName.get("Alpha");
        Assert.assertEquals(Collections.singletonList("sess-alpha-run"), alphaSum.get("runningSessionIds"));
        Assert.assertEquals(Collections.singletonList("sess-alpha-review"), alphaSum.get("pendingSessionIds"));
        Assert.assertEquals(Integer.valueOf(1), alphaSum.get("runningTaskCount"));
        Assert.assertEquals(Integer.valueOf(3), alphaSum.get("pendingItemCount"));

        Map<String, Object> betaSum = sumByName.get("Beta");
        Assert.assertEquals(Collections.<String>emptyList(), betaSum.get("runningSessionIds"));
        List<String> betaPending = (List<String>) betaSum.get("pendingSessionIds");
        Assert.assertTrue(betaPending.contains("sess-beta-dec"));
        Assert.assertTrue(betaPending.contains("sess-beta-exec-fallback"));
        Assert.assertEquals(Integer.valueOf(0), betaSum.get("runningTaskCount"));
        Assert.assertEquals(Integer.valueOf(3), betaSum.get("pendingItemCount"));
    }
}
