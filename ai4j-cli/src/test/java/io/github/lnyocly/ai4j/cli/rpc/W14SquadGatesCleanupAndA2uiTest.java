package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiSessionDispatcher;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.dispatch.SquadPackageManifest;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class W14SquadGatesCleanupAndA2uiTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void equivalentGatesEnforcedIdenticallyAcrossDirectParallelAndPredefinedSquad() throws Exception {
        List<String> required = Arrays.asList("tests_passed", "code_health", "evidence_recorded");

        Map<String, Boolean> allPass = new LinkedHashMap<String, Boolean>();
        allPass.put("tests_passed", Boolean.TRUE);
        allPass.put("code_health", Boolean.TRUE);
        allPass.put("evidence_recorded", Boolean.TRUE);

        Map<String, Boolean> missingOne = new LinkedHashMap<String, Boolean>();
        missingOne.put("tests_passed", Boolean.TRUE);
        missingOne.put("code_health", Boolean.FALSE);

        for (HarnessTeamGateAndCleanupSupport.ExecutionMode mode : HarnessTeamGateAndCleanupSupport.ExecutionMode.values()) {
            // 1. All gates passed + independent review approved => PASS
            HarnessTeamGateAndCleanupSupport.GateVerificationResult ok =
                    HarnessTeamGateAndCleanupSupport.verifyEquivalentGates(mode, required, allPass, true);
            Assert.assertTrue("Mode " + mode + " should pass when all gates + review pass", ok.passed);
            Assert.assertTrue(ok.missingGates.isEmpty());
            Assert.assertTrue(ok.failedGates.isEmpty());
            Assert.assertTrue(ok.independentReviewApproved);

            // 2. All gates passed WITHOUT independent review => FAIL (zero shortcuts for direct or Squad!)
            HarnessTeamGateAndCleanupSupport.GateVerificationResult noReview =
                    HarnessTeamGateAndCleanupSupport.verifyEquivalentGates(mode, required, allPass, false);
            Assert.assertFalse("Mode " + mode + " must NOT bypass independent review", noReview.passed);
            Assert.assertFalse(noReview.independentReviewApproved);

            // 3. Failed/missing gates WITH independent review => FAIL identically
            HarnessTeamGateAndCleanupSupport.GateVerificationResult incomplete =
                    HarnessTeamGateAndCleanupSupport.verifyEquivalentGates(mode, required, missingOne, true);
            Assert.assertFalse("Mode " + mode + " must fail on failed/missing gates", incomplete.passed);
            Assert.assertEquals(Collections.singletonList("evidence_recorded"), incomplete.missingGates);
            Assert.assertEquals(Collections.singletonList("code_health"), incomplete.failedGates);
        }

        // Verify HarnessTeamExecutor rejects enforceGates=true identically for DIRECT & PREDEFINED_SQUAD
        for (String modeName : Arrays.asList("DIRECT", "PARALLEL_SUBAGENT", "PREDEFINED_SQUAD")) {
            ObjectNode params = CliJson.newObject();
            params.put("executionMode", modeName);
            params.put("enforceGates", true);
            params.put("independentReviewApproved", false);
            ArrayNode req = params.putArray("requiredGates");
            req.add("tests_passed");
            ObjectNode ev = params.putObject("gateEvidence");
            ev.put("tests_passed", true);

            try {
                HarnessTeamExecutor.execute(
                        "Gate parity check " + modeName,
                        "lead",
                        Collections.singletonList("worker-1"),
                        2,
                        params,
                        null,
                        null,
                        new HarnessTeamExecutor.RuntimeInvoker() {
                            @Override
                            public String invoke(String role, String systemPrompt, String userPrompt) {
                                return "done-" + role;
                            }
                        },
                        null
                );
                Assert.fail("Expected enforceGates failure for mode " + modeName);
            } catch (IllegalStateException expected) {
                Assert.assertTrue(expected.getMessage().contains("Completion gates failed"));
                Assert.assertTrue(expected.getMessage().contains(modeName));
            }

            // F1 regression: enforceGates=true with ALL gate/review fields omitted must still fail closed!
            ObjectNode omittedParams = CliJson.newObject();
            omittedParams.put("executionMode", modeName);
            omittedParams.put("enforceGates", true);
            try {
                HarnessTeamExecutor.execute(
                        "Gate fail-closed check " + modeName,
                        "lead",
                        Collections.singletonList("worker-1"),
                        2,
                        omittedParams,
                        null,
                        null,
                        new HarnessTeamExecutor.RuntimeInvoker() {
                            @Override
                            public String invoke(String role, String systemPrompt, String userPrompt) {
                                return "done-" + role;
                            }
                        },
                        null
                );
                Assert.fail("Expected enforceGates=true with omitted fields to fail closed for mode " + modeName);
            } catch (IllegalStateException expected) {
                Assert.assertTrue(expected.getMessage().contains("Completion gates failed"));
                Assert.assertTrue(expected.getMessage().contains("independentReview=required"));
            }
        }
    }

    @Test
    public void partialSubtaskFailureRemainsVisibleAndTemporaryResourcesAreReclaimedDeterministically() throws Exception {
        final String runId = "w14-run-partial-fail";
        HarnessTeamGateAndCleanupSupport.clearRunTracking(runId);

        Path tempWorkdir = tmp.newFolder("ephemeral-subagent-workdir").toPath();
        Files.write(tempWorkdir.resolve("scratch.txt"), "temp".getBytes(StandardCharsets.UTF_8));
        final AtomicInteger leaseReleaseCount = new AtomicInteger(0);

        HarnessTeamGateAndCleanupSupport.registerTemporaryWorkdir(runId, "workdir:critic", "critic", tempWorkdir);
        HarnessTeamGateAndCleanupSupport.registerTemporaryResource(runId, "lease:critic", "temp-lease", "critic", new Runnable() {
            @Override
            public void run() {
                leaseReleaseCount.incrementAndGet();
            }
        });

        ObjectNode params = CliJson.newObject();
        params.put("runId", runId);
        params.put("parallel", true);

        HarnessTeamExecutor.ExecutionResult result = HarnessTeamExecutor.execute(
                "Audit partial failure visibility",
                "ceo-lead",
                Arrays.asList("analyst", "critic"),
                4,
                params,
                null,
                null,
                new HarnessTeamExecutor.RuntimeInvoker() {
                    @Override
                    public String invoke(String role, String systemPrompt, String userPrompt) throws Exception {
                        if ("critic".equals(role)) {
                            throw new RuntimeException("Simulated subagent timeout");
                        }
                        if ("ceo-lead".equals(role)) {
                            Assert.assertTrue("Synthesis input must visibly include failed subtask marker",
                                    userPrompt.contains("[FAILED_SUBTASK]"));
                            return "SYNTHESIS_WITH_VISIBLE_FAILURE";
                        }
                        return "analyst-ok";
                    }
                },
                null
        );

        Assert.assertEquals(HarnessTeamGateAndCleanupSupport.ExecutionMode.PARALLEL_SUBAGENT, result.executionMode);
        Assert.assertEquals("Failed subtask must remain explicitly visible", 1, result.failedSubtasks.size());
        Map<String, Object> failed = result.failedSubtasks.get(0);
        Assert.assertEquals("critic", failed.get("role"));
        Assert.assertEquals("FAILED", failed.get("status"));
        Assert.assertTrue(String.valueOf(failed.get("errorReason")).contains("Simulated subagent timeout"));
        Assert.assertNotNull(failed.get("subtaskId"));
        @SuppressWarnings("unchecked")
        List<String> reclaimedForCritic = (List<String>) failed.get("reclaimedResources");
        Assert.assertTrue("Reclaimed resource IDs must include critic lease", reclaimedForCritic.contains("lease:critic"));
        Assert.assertTrue("Reclaimed resource IDs must include critic workdir", reclaimedForCritic.contains("workdir:critic"));

        // Verify deterministic cleanup ran and temp workdir was removed
        Assert.assertFalse("Temp workdir must be deleted on reclamation", Files.exists(tempWorkdir));
        Assert.assertEquals("Lease releaser must execute strictly once", 1, leaseReleaseCount.get());
        Assert.assertEquals(0, HarnessTeamGateAndCleanupSupport.activeTemporaryResourceCount(runId));
        Assert.assertNotNull(result.cleanupReport);
        Assert.assertFalse(result.cleanupReport.alreadyReclaimed);
        Assert.assertTrue(result.cleanupReport.reclaimedCount >= 4);

        // Verify idempotency of repeated reclamation
        HarnessTeamGateAndCleanupSupport.CleanupReport second =
                HarnessTeamGateAndCleanupSupport.reclaimTemporaryResources(runId);
        Assert.assertTrue(second.alreadyReclaimed);
        Assert.assertEquals(0, second.reclaimedCount);
        Assert.assertEquals("Repeated reclaim must not double-release", 1, leaseReleaseCount.get());

        HarnessTeamGateAndCleanupSupport.clearRunTracking(runId);
    }

    @Test
    public void sanitizeSquadDefinitionStripsSecretsTokensHeadersPathsAndPrivateContext() {
        String fakeOpenAiKey = "sk-proj-" + "AbCdEfGhIjKlMnOpQrStUvWxYz123456";
        String fakeWinPath = "C:\\" + "Users\\alice\\private-repo";

        HarnessTeamGateAndCleanupSupport.SquadDefinition raw = new HarnessTeamGateAndCleanupSupport.SquadDefinition();
        raw.id = "squad-release";
        raw.name = "release-squad";
        raw.displayName = "Release Review Squad";
        raw.description = "Reviews PRs before release";
        raw.leaderAgentId = "lead-agent";
        raw.memberAgentIds.addAll(Arrays.asList("reviewer-a", "reviewer-b"));
        raw.requiredTags.addAll(Arrays.asList("java", "review", fakeOpenAiKey));
        raw.reviewPolicy = "independent-required";
        raw.workspacePath = fakeWinPath;
        raw.privateContext = "Personal notes about Alice's credentials";
        raw.headers.put("Authorization", "Bearer top-secret-token-value");
        raw.headers.put("X-Api-Key", fakeOpenAiKey);
        raw.headers.put("X-Custom-Role", "reviewer");
        raw.env.put("OPENAI_API_KEY", fakeOpenAiKey);
        raw.env.put("AI4J_LOG_LEVEL", "info");
        raw.personalMemory.put("diary", "private memory");
        raw.metadata.put("apiKey", fakeOpenAiKey);
        raw.metadata.put("privateMemory", "do not export");
        raw.metadata.put("localPath", "/home/alice/secrets");
        raw.metadata.put("safeCategory", "verification");

        HarnessTeamGateAndCleanupSupport.SquadDefinition clean =
                HarnessTeamGateAndCleanupSupport.sanitizeSquadDefinitionForSave(raw);

        Assert.assertEquals("release-squad", clean.name);
        Assert.assertEquals("lead-agent", clean.leaderAgentId);
        Assert.assertEquals(Arrays.asList("reviewer-a", "reviewer-b"), clean.memberAgentIds);
        Assert.assertEquals(Arrays.asList("java", "review"), clean.requiredTags);
        Assert.assertNull("workspacePath must be stripped", clean.workspacePath);
        Assert.assertNull("privateContext must be stripped", clean.privateContext);
        Assert.assertTrue("personalMemory must be emptied", clean.personalMemory.isEmpty());
        Assert.assertFalse(clean.headers.containsKey("Authorization"));
        Assert.assertFalse(clean.headers.containsKey("X-Api-Key"));
        Assert.assertEquals("reviewer", clean.headers.get("X-Custom-Role"));
        Assert.assertFalse(clean.env.containsKey("OPENAI_API_KEY"));
        Assert.assertEquals("info", clean.env.get("AI4J_LOG_LEVEL"));
        Assert.assertFalse(clean.metadata.containsKey("apiKey"));
        Assert.assertFalse(clean.metadata.containsKey("privateMemory"));
        Assert.assertFalse(clean.metadata.containsKey("localPath"));
        Assert.assertEquals("verification", clean.metadata.get("safeCategory"));
        // Original must not be mutated
        Assert.assertEquals(fakeWinPath, raw.workspacePath);

        // Also verify SquadPackageManifest sanitization
        Map<String, Object> manifestMeta = new LinkedHashMap<String, Object>();
        manifestMeta.put("authorization", "Bearer secret-99999999");
        manifestMeta.put("personalMemory", "private");
        manifestMeta.put("teamSize", Integer.valueOf(3));
        SquadPackageManifest manifest = SquadPackageManifest.builder()
                .name("release-squad")
                .leaderAgentId("lead-agent")
                .scopeKey(fakeWinPath)
                .metadata(manifestMeta)
                .build();
        SquadPackageManifest cleanManifest = HarnessTeamGateAndCleanupSupport.sanitizeSquadManifestForSave(manifest);
        Assert.assertNull(cleanManifest.getScopeKey());
        Assert.assertFalse(cleanManifest.getMetadata().containsKey("authorization"));
        Assert.assertFalse(cleanManifest.getMetadata().containsKey("personalMemory"));
        Assert.assertEquals(Integer.valueOf(3), cleanManifest.getMetadata().get("teamSize"));
    }

    @Test
    public void a2uiActionEnforcesIdempotencyVersionConflictsAndFailClosedUnknownComponents() throws Exception {
        final TuiA2uiBridge bridge = new TuiA2uiBridge(tmp.getRoot().toPath(), null);

        // Register a surface with a known button AND an unknown component type
        A2uiOperations.CreateSurfaceOp createOp = new A2uiOperations.CreateSurfaceOp("approval_s1", A2uiVersion.BASIC_CATALOG_ID);
        createOp.setTitle("Release Approval");
        A2uiComponent root = new A2uiComponent("root", "Column");
        root.setChildren(Arrays.asList("approve_btn", "mystery_comp"));
        A2uiComponent btn = new A2uiComponent("approve_btn", "Button");
        btn.setProperty("label", "Approve");
        A2uiComponent mystery = new A2uiComponent("mystery_comp", "FutureUnrecognizedWidget");
        mystery.setProperty("summary", "Do not auto-approve");
        createOp.setComponents(Arrays.asList(root, btn, mystery));

        final AtomicInteger executions = new AtomicInteger(0);
        bridge.getDispatcher().trackOutbound(A2uiEnvelope.createSurface(createOp));
        bridge.getDispatcher().onAction(new A2uiSessionDispatcher.ActionHandler() {
            @Override
            public A2uiSessionDispatcher.DispatchOutcome onAction(A2uiOperations.A2uiActionEvent action,
                                                                  io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot snapshot) {
                executions.incrementAndGet();
                return A2uiSessionDispatcher.DispatchOutcome.accepted(
                        action.getSurfaceId(),
                        snapshot == null ? null : snapshot.getState(),
                        snapshot == null ? null : Long.valueOf(snapshot.getVersion()));
            }
        });

        // 1. GET /a2ui/surfaces exposes version=1
        A2uiDaemonHandler.Response listResp = A2uiDaemonHandler.handle("GET", "/a2ui/surfaces", null, bridge);
        Assert.assertEquals(200, listResp.status);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> surfaces = (List<Map<String, Object>>) listResp.payload.get("surfaces");
        Assert.assertEquals(Long.valueOf(1L), surfaces.get(0).get("version"));

        // 2. Stale/mismatched expectedVersion => 409 A2UI_VERSION_CONFLICT with currentVersion & autoApproved=false
        ObjectNode staleReq = CliJson.parseObjectOrNull(
                "{\"surfaceId\":\"approval_s1\",\"name\":\"approve\",\"sourceComponentId\":\"approve_btn\","
                        + "\"idempotencyKey\":\"idem-stale\",\"expectedVersion\":99}");
        A2uiDaemonHandler.Response conflictResp = A2uiDaemonHandler.handle("POST", "/a2ui/action", staleReq, bridge);
        Assert.assertEquals(409, conflictResp.status);
        Assert.assertEquals("A2UI_VERSION_CONFLICT", conflictResp.payload.get("errorCode"));
        Assert.assertEquals(Long.valueOf(1L), conflictResp.payload.get("currentVersion"));
        Assert.assertEquals(Boolean.FALSE, conflictResp.payload.get("autoApproved"));
        Assert.assertEquals(Boolean.FALSE, conflictResp.payload.get("handled"));
        Assert.assertEquals("Stale version action must never execute", 0, executions.get());

        // 3. Unknown component action => 400 A2UI_UNKNOWN_COMPONENT_ACTION & autoApproved=false
        ObjectNode unknownCompReq = CliJson.parseObjectOrNull(
                "{\"surfaceId\":\"approval_s1\",\"name\":\"approve\",\"sourceComponentId\":\"mystery_comp\","
                        + "\"idempotencyKey\":\"idem-unknown\",\"expectedVersion\":1}");
        A2uiDaemonHandler.Response unknownResp = A2uiDaemonHandler.handle("POST", "/a2ui/action", unknownCompReq, bridge);
        Assert.assertEquals(400, unknownResp.status);
        Assert.assertEquals("A2UI_UNKNOWN_COMPONENT_ACTION", unknownResp.payload.get("errorCode"));
        Assert.assertEquals(Boolean.FALSE, unknownResp.payload.get("autoApproved"));
        Assert.assertEquals(0, executions.get());

        // 4. Malformed payload / blank idempotencyKey => 400 & autoApproved=false
        ObjectNode blankKeyReq = CliJson.parseObjectOrNull(
                "{\"surfaceId\":\"approval_s1\",\"name\":\"approve\",\"idempotencyKey\":\"   \"}");
        A2uiDaemonHandler.Response blankKeyResp = A2uiDaemonHandler.handle("POST", "/a2ui/action", blankKeyReq, bridge);
        Assert.assertEquals(400, blankKeyResp.status);
        Assert.assertEquals(Boolean.FALSE, blankKeyResp.payload.get("autoApproved"));
        Assert.assertEquals(0, executions.get());

        // 5. Duplicate approval click with same idempotencyKey executes strictly ONCE and replays cleanly
        ObjectNode okReq = CliJson.parseObjectOrNull(
                "{\"surfaceId\":\"approval_s1\",\"name\":\"approve\",\"sourceComponentId\":\"approve_btn\","
                        + "\"idempotencyKey\":\"idem-click-1\",\"expectedVersion\":1}");
        A2uiDaemonHandler.Response first = A2uiDaemonHandler.handle("POST", "/a2ui/action", okReq, bridge);
        Assert.assertEquals(200, first.status);
        Assert.assertEquals(Boolean.TRUE, first.payload.get("handled"));
        Assert.assertEquals(Boolean.FALSE, first.payload.get("idempotentReplay"));
        Assert.assertEquals(Boolean.FALSE, first.payload.get("autoApproved"));
        Assert.assertEquals(1, executions.get());

        A2uiDaemonHandler.Response replay = A2uiDaemonHandler.handle("POST", "/a2ui/action", okReq, bridge);
        Assert.assertEquals(200, replay.status);
        Assert.assertEquals(Boolean.TRUE, replay.payload.get("handled"));
        Assert.assertEquals(Boolean.TRUE, replay.payload.get("idempotentReplay"));
        Assert.assertEquals(Boolean.FALSE, replay.payload.get("autoApproved"));
        Assert.assertEquals("Duplicate click with same idempotencyKey must execute strictly once", 1, executions.get());

        // 6. Reusing same idempotencyKey for a different action name => 409 A2UI_IDEMPOTENCY_KEY_CONFLICT
        ObjectNode keyReuseReq = CliJson.parseObjectOrNull(
                "{\"surfaceId\":\"approval_s1\",\"name\":\"reject\",\"sourceComponentId\":\"approve_btn\","
                        + "\"idempotencyKey\":\"idem-click-1\",\"expectedVersion\":1}");
        A2uiDaemonHandler.Response keyConflict = A2uiDaemonHandler.handle("POST", "/a2ui/action", keyReuseReq, bridge);
        Assert.assertEquals(409, keyConflict.status);
        Assert.assertEquals("A2UI_IDEMPOTENCY_KEY_CONFLICT", keyConflict.payload.get("errorCode"));
        Assert.assertEquals(Boolean.FALSE, keyConflict.payload.get("autoApproved"));

        // 7. Blocking form double-click with same idempotencyKey executes once and returns idempotentReplay=true
        String formArgs = "{\"surfaceId\":\"blocking_s2\",\"question\":\"Confirm?\",\"fields\":[{\"name\":\"ok\",\"type\":\"boolean\",\"defaultValue\":true}]}";
        final A2uiEnvelope formEnv = A2uiHostTools.tryCompileSurface(CliJson.parseObjectOrNull(formArgs), "Confirm?");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<String> pending = pool.submit(() -> bridge.askUserA2uiForm("call-w14", "turn-w14", formEnv, "Confirm?"));
            long deadline = System.currentTimeMillis() + 3000L;
            while (bridge.getDispatcher().getSurface("blocking_s2") == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(15L);
            }
            ObjectNode formSubmit = CliJson.parseObjectOrNull(
                    "{\"surfaceId\":\"blocking_s2\",\"name\":\"submitForm\",\"idempotencyKey\":\"idem-form-1\","
                            + "\"expectedVersion\":1,\"dataModel\":{\"ok\":true}}");
            A2uiDaemonHandler.Response formFirst = A2uiDaemonHandler.handle("POST", "/a2ui/action", formSubmit, bridge);
            Assert.assertEquals(200, formFirst.status);
            Assert.assertEquals("submitted", formFirst.payload.get("state"));
            Assert.assertEquals(Boolean.FALSE, formFirst.payload.get("idempotentReplay"));

            A2uiDaemonHandler.Response formSecond = A2uiDaemonHandler.handle("POST", "/a2ui/action", formSubmit, bridge);
            Assert.assertEquals(200, formSecond.status);
            Assert.assertEquals(Boolean.TRUE, formSecond.payload.get("handled"));
            Assert.assertEquals(Boolean.TRUE, formSecond.payload.get("idempotentReplay"));
            Assert.assertNotNull(pending.get(3, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void concurrentDuplicateA2uiActionsExecuteStrictlyOnceAndReleaseReservationOnFailure() throws Exception {
        final TuiA2uiBridge bridge = new TuiA2uiBridge(tmp.getRoot().toPath(), null);
        A2uiOperations.CreateSurfaceOp createOp = new A2uiOperations.CreateSurfaceOp("concurrent_s1", A2uiVersion.BASIC_CATALOG_ID);
        A2uiComponent root = new A2uiComponent("root", "Button");
        root.setProperty("label", "Approve");
        createOp.setComponents(Collections.singletonList(root));

        final AtomicInteger executions = new AtomicInteger(0);
        final java.util.concurrent.CountDownLatch enteredHandler = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch releaseHandler = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicBoolean shouldFail = new java.util.concurrent.atomic.AtomicBoolean(false);

        bridge.getDispatcher().trackOutbound(A2uiEnvelope.createSurface(createOp));
        bridge.getDispatcher().onAction(new A2uiSessionDispatcher.ActionHandler() {
            @Override
            public A2uiSessionDispatcher.DispatchOutcome onAction(A2uiOperations.A2uiActionEvent action,
                                                                  io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot snapshot) {
                executions.incrementAndGet();
                enteredHandler.countDown();
                try {
                    releaseHandler.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                if (shouldFail.get()) {
                    return A2uiSessionDispatcher.DispatchOutcome.rejected("TEMP_FAILURE", "Simulated transient failure");
                }
                return A2uiSessionDispatcher.DispatchOutcome.accepted(
                        action.getSurfaceId(), snapshot.getState(), Long.valueOf(snapshot.getVersion()));
            }
        });

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            final ObjectNode body = CliJson.parseObjectOrNull(
                    "{\"surfaceId\":\"concurrent_s1\",\"name\":\"approve\",\"sourceComponentId\":\"root\","
                            + "\"idempotencyKey\":\"idem-concurrent-1\",\"expectedVersion\":1}");

            Future<A2uiDaemonHandler.Response> f1 = pool.submit(() -> A2uiDaemonHandler.handle("POST", "/a2ui/action", body, bridge));
            Assert.assertTrue("First request should enter handler", enteredHandler.await(3, TimeUnit.SECONDS));

            // Launch 3 concurrent duplicate clicks while f1 is still in flight
            Future<A2uiDaemonHandler.Response> f2 = pool.submit(() -> A2uiDaemonHandler.handle("POST", "/a2ui/action", body, bridge));
            Future<A2uiDaemonHandler.Response> f3 = pool.submit(() -> A2uiDaemonHandler.handle("POST", "/a2ui/action", body, bridge));
            Future<A2uiDaemonHandler.Response> f4 = pool.submit(() -> A2uiDaemonHandler.handle("POST", "/a2ui/action", body, bridge));

            Thread.sleep(60L);
            Assert.assertEquals("Concurrent duplicates must await in-flight execution", 1, executions.get());
            releaseHandler.countDown();

            List<A2uiDaemonHandler.Response> responses = Arrays.asList(
                    f1.get(3, TimeUnit.SECONDS),
                    f2.get(3, TimeUnit.SECONDS),
                    f3.get(3, TimeUnit.SECONDS),
                    f4.get(3, TimeUnit.SECONDS));
            int replays = 0;
            for (A2uiDaemonHandler.Response r : responses) {
                Assert.assertEquals(200, r.status);
                Assert.assertEquals(Boolean.TRUE, r.payload.get("handled"));
                Assert.assertEquals(Boolean.FALSE, r.payload.get("autoApproved"));
                if (Boolean.TRUE.equals(r.payload.get("idempotentReplay"))) {
                    replays++;
                }
            }
            Assert.assertEquals("Action handler must execute strictly once across 4 concurrent clicks", 1, executions.get());
            Assert.assertEquals("3 concurrent waiters must receive idempotentReplay=true", 3, replays);

            // Verify failed attempt releases reservation so retry with same key succeeds once failure clears
            shouldFail.set(true);
            ObjectNode retryBody = CliJson.parseObjectOrNull(
                    "{\"surfaceId\":\"concurrent_s1\",\"name\":\"approve\",\"sourceComponentId\":\"root\","
                            + "\"idempotencyKey\":\"idem-retry-after-fail\",\"expectedVersion\":1}");
            A2uiDaemonHandler.Response failed = A2uiDaemonHandler.handle("POST", "/a2ui/action", retryBody, bridge);
            Assert.assertEquals(409, failed.status);
            Assert.assertEquals(Boolean.FALSE, failed.payload.get("handled"));

            shouldFail.set(false);
            A2uiDaemonHandler.Response retriedOk = A2uiDaemonHandler.handle("POST", "/a2ui/action", retryBody, bridge);
            Assert.assertEquals(200, retriedOk.status);
            Assert.assertEquals(Boolean.TRUE, retriedOk.payload.get("handled"));
            Assert.assertEquals(Boolean.FALSE, retriedOk.payload.get("idempotentReplay"));
        } finally {
            pool.shutdownNow();
        }
    }
}
