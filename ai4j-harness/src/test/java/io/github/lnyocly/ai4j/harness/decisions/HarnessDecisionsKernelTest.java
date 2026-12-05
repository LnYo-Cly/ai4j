package io.github.lnyocly.ai4j.harness.decisions;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessState;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.systemone.DecisionsVendor;
import io.github.lnyocly.ai4j.systemone.SystemOneProbeResult;
import io.github.lnyocly.ai4j.systemone.SystemOneServiceFactory;
import io.github.lnyocly.ai4j.systemone.entity.ChoiceQuestion;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneQuestion;
import okhttp3.OkHttpClient;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-end kernel tests covering:
 * 1. DecisionsProviderRegistryService CRUD, secret redaction, and probe auditing;
 * 2. AdvisoryDecisionPointEngine SHA-256 digest binding, drift skip, and non-blocking settlement;
 * 3. ProposalGateEvaluator OFF / SECONDARY_GUARD / AUTO_PROMOTE / DEGRADED_MANUAL semantics;
 * 4. FileHarnessStore + JdbcHarnessStore (H2) restart persistence & legacy HarnessState JSON compatibility.
 */
public class HarnessDecisionsKernelTest {

    private static final String DUMMY_SECRET = "dummy-decisions-secret-9876543210";
    private static final String ENV_SECRET = "env-decisions-secret-1122334455";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private StubDecisionsServer server;
    private SystemOneServiceFactory serviceFactory;
    private HarnessActor actor;

    @Before
    public void setUp() throws Exception {
        server = new StubDecisionsServer();
        server.start();
        serviceFactory = new SystemOneServiceFactory(new OkHttpClient());
        actor = HarnessActor.agent("decisions-tester");
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void shouldPersistRedactedProvidersAndNeverLeakPlaintextSecretsToDiskOrEvents() throws Exception {
        Path storeDir = temporaryFolder.newFolder("file-harness-secrets").toPath();
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("h-decisions-sec")
                .build());
        HarnessCommandGateway gateway = new HarnessCommandGateway(store, HarnessContract.builder().build(), actor);
        InMemoryDecisionsCredentialStore credStore = new InMemoryDecisionsCredentialStore(
                Collections.singletonMap("MY_DECISIONS_KEY", ENV_SECRET));
        DecisionsProviderRegistryService registry = new DecisionsProviderRegistryService(
                gateway, serviceFactory, credStore);

        DecisionsProviderRecord storedKeyProvider = registry.registerProvider(DecisionsProviderSpec.builder()
                .providerId("prov-http")
                .name("Local Decisions HTTP")
                .vendor(DecisionsVendor.DECISIONS_HTTP)
                .baseUrl(server.url("/").toString())
                .model("decider-1")
                .apiKey(DUMMY_SECRET)
                .build(), actor);

        Assert.assertEquals("credential:v1:prov-http", storedKeyProvider.getCredentialRef());
        Assert.assertTrue(storedKeyProvider.isHasSecret());
        Assert.assertNotNull(storedKeyProvider.getApiKeyMasked());
        Assert.assertFalse(storedKeyProvider.getApiKeyMasked().contains(DUMMY_SECRET));

        DecisionsProviderRecord envProvider = registry.registerProvider(DecisionsProviderSpec.builder()
                .providerId("prov-env")
                .name("Env Key OpenRouter")
                .vendor(DecisionsVendor.OPENROUTER)
                .baseUrl(server.url("/api/v1").toString())
                .model("openai/gpt-4o-mini")
                .credentialRef("env:MY_DECISIONS_KEY")
                .build(), actor);
        Assert.assertEquals("env:MY_DECISIONS_KEY", envProvider.getCredentialRef());
        Assert.assertTrue(envProvider.isHasSecret());
        Assert.assertEquals(ENV_SECRET, registry.buildRuntimeSpec(envProvider).getApiKey());

        // Probe error echoing back secret MUST be redacted
        server.enqueue(401, "{\"error\":\"rejected token " + DUMMY_SECRET + "\"}");
        SystemOneProbeResult failedProbe = registry.probeProvider("prov-http", actor);
        Assert.assertFalse(failedProbe.isOk());
        Assert.assertEquals(401, failedProbe.getStatusCode());
        Assert.assertFalse(failedProbe.getMessage().contains(DUMMY_SECRET));

        // Probe success updates persisted probe status
        server.enqueue(200, "{\"model\":\"decider-1\",\"answers\":{\"health_check\":{\"type\":\"choice\",\"choice\":\"ok\",\"confidence\":0.98}}}");
        SystemOneProbeResult okProbe = registry.probeProvider("prov-http", actor);
        Assert.assertTrue(okProbe.isOk());
        DecisionsProviderRecord afterProbe = registry.getProvider("prov-http");
        Assert.assertEquals(Boolean.TRUE, afterProbe.getLastProbeOk());
        Assert.assertNotNull(afterProbe.getLastProbeAtEpochMs());

        // Assert NO file on disk and NO serialized state/event contains either plaintext secret
        String stateJson = HarnessJson.toJson(store.load());
        Assert.assertFalse(stateJson.contains(DUMMY_SECRET));
        Assert.assertFalse(stateJson.contains(ENV_SECRET));
        for (String fileName : new String[]{"state.json", "journal.jsonl", "events.jsonl", "entities.json"}) {
            Path file = storeDir.resolve(fileName);
            if (Files.exists(file)) {
                String content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                Assert.assertFalse(fileName + " leaked stored secret", content.contains(DUMMY_SECRET));
                Assert.assertFalse(fileName + " leaked env secret", content.contains(ENV_SECRET));
            }
        }
        for (HarnessEventRecord event : gateway.getEventJournal().eventsSince(0L, 100)) {
            String eventJson = HarnessJson.toJson(event);
            Assert.assertFalse("event leaked stored secret", eventJson.contains(DUMMY_SECRET));
            Assert.assertFalse("event leaked env secret", eventJson.contains(ENV_SECRET));
        }

        // Reject plaintext secret passed directly in credentialRef or Authorization header
        try {
            registry.registerProvider(DecisionsProviderSpec.builder()
                    .vendor(DecisionsVendor.TYPESAFE)
                    .credentialRef("raw-plaintext-secret-value")
                    .build(), actor);
            Assert.fail("expected HarnessValidationException for plaintext credentialRef");
        } catch (HarnessValidationException expected) {
            Assert.assertTrue(expected.getMessage().contains("env:<VAR>"));
        }
        try {
            registry.registerProvider(DecisionsProviderSpec.builder()
                    .vendor(DecisionsVendor.TYPESAFE)
                    .headers(Collections.singletonMap("Authorization", "Bearer leak"))
                    .build(), actor);
            Assert.fail("expected HarnessValidationException for secret Authorization header");
        } catch (HarnessValidationException expected) {
            Assert.assertTrue(expected.getMessage().contains("forbidden"));
        }
    }

    @Test
    public void shouldEnforceAdvisoryDecisionPointDigestPinningAndNonBlockingSettlement() throws Exception {
        Path storeDir = temporaryFolder.newFolder("file-harness-points").toPath();
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("h-points")
                .build());
        HarnessCommandGateway gateway = new HarnessCommandGateway(
                store,
                HarnessContract.builder()
                        .requiresApprovedReview(false)
                        .requiresCompletionEvidence(false)
                        .build(),
                actor);
        InMemoryDecisionsCredentialStore credStore = new InMemoryDecisionsCredentialStore();
        DecisionsProviderRegistryService registry = new DecisionsProviderRegistryService(
                gateway, serviceFactory, credStore);

        registry.registerProvider(DecisionsProviderSpec.builder()
                .providerId("prov-point")
                .vendor(DecisionsVendor.DECISIONS_HTTP)
                .baseUrl(server.url("/").toString())
                .model("decider-pt")
                .apiKey(DUMMY_SECRET)
                .maxRetries(0)
                .build(), actor);

        Map<String, Object> followUpOptions = new LinkedHashMap<String, Object>();
        followUpOptions.put("none", "No follow-up needed");
        followUpOptions.put("audit", "Schedule follow-up audit");
        Map<String, SystemOneQuestion> questions = new LinkedHashMap<String, SystemOneQuestion>();
        questions.put("next_step", ChoiceQuestion.of("Recommend post-settlement follow-up", followUpOptions));

        AdvisoryDecisionPointDeclaration declaration = AdvisoryDecisionPointDeclaration.builder()
                .pointId("post_complete_followup")
                .description("Recommend optional follow-up after task completion")
                .triggerHook(DecisionPointTriggerHook.POST_COMPLETION)
                .questions(questions)
                .build();
        String digest = declaration.computeDeclarationDigest();
        String prefix = digest.substring(0, 12);

        AdvisoryDecisionPointEngine engine = new AdvisoryDecisionPointEngine(gateway, registry);
        engine.registerDeclaration(declaration);

        registry.updateSettings(DecisionsSettingsRecord.builder()
                .defaultProviderId("prov-point")
                .enabledPoints(Collections.singletonList(DecisionPointBinding.builder()
                        .pointId("post_complete_followup")
                        .bindingDigestPrefix(prefix)
                        .build()))
                .build(), actor);

        // 1. Matching digest evaluates model and records DECISION_POINT_EVALUATED event
        server.enqueue(200, "{\"model\":\"decider-pt\",\"answers\":{\"next_step\":{\"type\":\"choice\",\"choice\":\"audit\",\"confidence\":0.89}}}");
        List<AdvisoryDecisionPointResult> matched = engine.evaluatePostSettlement(
                DecisionPointTriggerHook.POST_COMPLETION, "task_1", Collections.singletonMap("taskId", "task_1"), actor);
        Assert.assertEquals(1, matched.size());
        Assert.assertEquals(AdvisoryDecisionPointResult.Status.EVALUATED, matched.get(0).getStatus());
        Assert.assertEquals("audit", matched.get(0).getAnswers().get("next_step").getChoice());
        Assert.assertEquals(1, server.getRequestCount());

        // 2. Drifted declaration changes digest -> skipped WITHOUT calling model, records DIGEST_MISMATCH
        AdvisoryDecisionPointDeclaration drifted = declaration.toBuilder()
                .description("Drifted description changing canonical digest")
                .build();
        Assert.assertNotEquals(digest, drifted.computeDeclarationDigest());
        engine.registerDeclaration(drifted);

        List<AdvisoryDecisionPointResult> skipped = engine.evaluatePostSettlement(
                DecisionPointTriggerHook.POST_COMPLETION, "task_2", Collections.singletonMap("taskId", "task_2"), actor);
        Assert.assertEquals(1, skipped.size());
        Assert.assertEquals(AdvisoryDecisionPointResult.Status.SKIPPED_DIGEST_MISMATCH, skipped.get(0).getStatus());
        Assert.assertEquals(AdvisoryDecisionPointEngine.REASON_DIGEST_MISMATCH, skipped.get(0).getReason());
        Assert.assertEquals(1, server.getRequestCount());

        // 3. Re-bind valid digest, simulate provider 500 error during completeTaskWithAdvisoryPoints ->
        // authoritative task STILL settles to DONE without throwing!
        engine.registerDeclaration(declaration);
        TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                .title("Test advisory settlement")
                .goal("Verify non-blocking advisory point")
                .build(), actor);
        ExecutionRecord createdExec = gateway.createExecution(HarnessExecutionSpec.builder()
                .taskId(task.getTaskId())
                .build(), actor);
        ExecutionRecord claimedExec = gateway.claimExecution(createdExec.getExecutionId(), "decisions-worker", 10_000L);
        gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(claimedExec.getExecutionId())
                .leaseId(claimedExec.getLeaseId())
                .fencingToken(claimedExec.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .build());
        SubmissionRecord submission = gateway.submitTask(task.getTaskId(), claimedExec.getExecutionId(),
                HarnessSubmissionSpec.builder().completionClaim("done").build(), actor);

        server.enqueue(500, "{\"error\":\"upstream crash\"}");
        TaskRecord completed = engine.completeTaskWithAdvisoryPoints(
                gateway, task.getTaskId(), submission.getSubmissionId(), HarnessActor.human("owner"));
        Assert.assertEquals(TaskStatus.DONE, completed.getStatus());
        Assert.assertEquals(TaskStatus.DONE, gateway.getTask(task.getTaskId()).getStatus());

        boolean sawEvaluated = false;
        boolean sawDigestMismatch = false;
        boolean sawNonBlockingError = false;
        for (HarnessEventRecord evt : gateway.getEventJournal().eventsSince(0L, 100)) {
            if (AdvisoryDecisionPointEngine.EVENT_DECISION_POINT_EVALUATED.equals(evt.getEventType())) {
                Object status = evt.getPayload().get("status");
                if ("EVALUATED".equals(status)) sawEvaluated = true;
                if ("SKIPPED_DIGEST_MISMATCH".equals(status)) sawDigestMismatch = true;
                if ("ERROR_NON_BLOCKING".equals(status)) sawNonBlockingError = true;
            }
        }
        Assert.assertTrue("expected EVALUATED event", sawEvaluated);
        Assert.assertTrue("expected SKIPPED_DIGEST_MISMATCH event", sawDigestMismatch);
        Assert.assertTrue("expected ERROR_NON_BLOCKING event", sawNonBlockingError);
    }

    @Test
    public void shouldEnforceProposalGateModesConfidenceThresholdsAndSafeDegradation() throws Exception {
        Path storeDir = temporaryFolder.newFolder("file-harness-gate").toPath();
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(storeDir)
                .harnessId("h-gate")
                .build());
        HarnessCommandGateway gateway = new HarnessCommandGateway(store, HarnessContract.builder().build(), actor);
        InMemoryDecisionsCredentialStore credStore = new InMemoryDecisionsCredentialStore();
        DecisionsProviderRegistryService registry = new DecisionsProviderRegistryService(
                gateway, serviceFactory, credStore);

        registry.registerProvider(DecisionsProviderSpec.builder()
                .providerId("prov-gate")
                .vendor(DecisionsVendor.DECISIONS_HTTP)
                .baseUrl(server.url("/").toString())
                .model("gate-model")
                .apiKey(DUMMY_SECRET)
                .maxRetries(0)
                .build(), actor);

        ProposalGateEvaluator evaluator = new ProposalGateEvaluator(gateway, registry);
        ProposalGateRequest proposal = ProposalGateRequest.builder()
                .proposalId("prop_1")
                .kind("dream-task")
                .title("Refactor utility")
                .summary("Safe refactor with unit tests")
                .build();

        // 1. OFF bypasses to ALLOW_MANUAL without calling provider
        ProposalGateEvaluation offEval = evaluator.evaluate(proposal,
                ProposalGatePolicy.builder().mode(ProposalGateMode.OFF).build(), actor);
        Assert.assertEquals(ProposalGateOutcome.ALLOW_MANUAL, offEval.getOutcome());
        Assert.assertEquals(0, server.getRequestCount());

        // 2. SECONDARY_GUARD: high risk -> BLOCKED
        enqueueGateResponse(0.88, "block", 0.91);
        ProposalGateEvaluation blockedEval = evaluator.evaluate(proposal,
                ProposalGatePolicy.builder().mode(ProposalGateMode.SECONDARY_GUARD).providerId("prov-gate").build(), actor);
        Assert.assertEquals(ProposalGateOutcome.BLOCKED, blockedEval.getOutcome());
        Assert.assertTrue(blockedEval.isBlocked());

        // 3. SECONDARY_GUARD: low risk + promote -> STILL ALLOW_MANUAL
        enqueueGateResponse(0.10, "promote", 0.96);
        ProposalGateEvaluation guardPassEval = evaluator.evaluate(proposal,
                ProposalGatePolicy.builder().mode(ProposalGateMode.SECONDARY_GUARD).providerId("prov-gate").build(), actor);
        Assert.assertEquals(ProposalGateOutcome.ALLOW_MANUAL, guardPassEval.getOutcome());
        Assert.assertTrue(guardPassEval.requiresManualReview());

        // 4. AUTO_PROMOTE: low risk + promote + confidence 0.92 >= 0.85 -> AUTO_PROMOTE
        enqueueGateResponse(0.12, "promote", 0.92);
        ProposalGateEvaluation autoPromoteEval = evaluator.evaluate(proposal,
                ProposalGatePolicy.builder()
                        .mode(ProposalGateMode.AUTO_PROMOTE)
                        .providerId("prov-gate")
                        .minConfidence(0.85)
                        .build(), actor);
        Assert.assertEquals(ProposalGateOutcome.AUTO_PROMOTE, autoPromoteEval.getOutcome());
        Assert.assertTrue(autoPromoteEval.isAutoPromote());

        // 5. AUTO_PROMOTE: low risk + promote + confidence 0.72 < 0.85 -> falls back to ALLOW_MANUAL
        enqueueGateResponse(0.15, "promote", 0.72);
        ProposalGateEvaluation lowConfEval = evaluator.evaluate(proposal,
                ProposalGatePolicy.builder()
                        .mode(ProposalGateMode.AUTO_PROMOTE)
                        .providerId("prov-gate")
                        .minConfidence(0.85)
                        .build(), actor);
        Assert.assertEquals(ProposalGateOutcome.ALLOW_MANUAL, lowConfEval.getOutcome());

        // 6. AUTO_PROMOTE: provider HTTP 503 failure -> safe DEGRADED_MANUAL (never auto-promotes)
        server.enqueue(503, "{\"error\":\"down\"}");
        ProposalGateEvaluation degradedEval = evaluator.evaluate(proposal,
                ProposalGatePolicy.builder()
                        .mode(ProposalGateMode.AUTO_PROMOTE)
                        .providerId("prov-gate")
                        .minConfidence(0.85)
                        .build(), actor);
        Assert.assertEquals(ProposalGateOutcome.DEGRADED_MANUAL, degradedEval.getOutcome());
        Assert.assertFalse(degradedEval.isAutoPromote());
        Assert.assertTrue(degradedEval.requiresManualReview());

        // 7. AUTO_PROMOTE: disabled provider -> DEGRADED_MANUAL
        registry.setEnabled("prov-gate", false, actor);
        ProposalGateEvaluation noProviderEval = evaluator.evaluate(proposal,
                ProposalGatePolicy.builder()
                        .mode(ProposalGateMode.AUTO_PROMOTE)
                        .providerId("prov-gate")
                        .build(), actor);
        Assert.assertEquals(ProposalGateOutcome.DEGRADED_MANUAL, noProviderEval.getOutcome());
    }

    @Test
    public void shouldPersistAcrossFileAndJdbcH2RestartsAndDeserializeLegacyStateJson() throws Exception {
        // 1. FileHarnessStore restart round-trip
        Path dir = temporaryFolder.newFolder("file-restart").toPath();
        FileHarnessConfig fileConfig = FileHarnessConfig.builder().directory(dir).harnessId("h-restart").build();
        FileHarnessStore fileStore1 = new FileHarnessStore(fileConfig);
        InMemoryDecisionsCredentialStore creds = new InMemoryDecisionsCredentialStore();
        DecisionsProviderRegistryService reg1 = new DecisionsProviderRegistryService(
                fileStore1, null, serviceFactory, creds, actor);

        reg1.registerProvider(DecisionsProviderSpec.builder()
                .providerId("p-google")
                .name("Gemini Flash")
                .vendor(DecisionsVendor.GOOGLE)
                .model("gemini-2.5-flash")
                .credentialRef("env:GEMINI_API_KEY")
                .build(), actor);
        reg1.updateSettings(DecisionsSettingsRecord.builder()
                .defaultProviderId("p-google")
                .enabledPoints(Collections.singletonList(DecisionPointBinding.builder()
                        .pointId("pt_1")
                        .bindingDigestPrefix("abcdef123456")
                        .build()))
                .proposalGatePolicy(ProposalGatePolicy.builder()
                        .mode(ProposalGateMode.AUTO_PROMOTE)
                        .providerId("p-google")
                        .minConfidence(0.90)
                        .build())
                .build(), actor);

        // Reload from brand-new FileHarnessStore instance
        FileHarnessStore fileStore2 = new FileHarnessStore(fileConfig);
        DecisionsProviderRegistryService reg2 = new DecisionsProviderRegistryService(
                fileStore2, null, serviceFactory, creds, actor);
        Assert.assertEquals(1, reg2.listProviders().size());
        Assert.assertEquals(DecisionsVendor.GOOGLE, reg2.getProvider("p-google").getVendor());
        Assert.assertEquals("p-google", reg2.getSettings().getDefaultProviderId());
        Assert.assertEquals(ProposalGateMode.AUTO_PROMOTE, reg2.getSettings().getProposalGatePolicy().getMode());
        Assert.assertEquals(0.90, reg2.getSettings().getProposalGatePolicy().getMinConfidence(), 1e-6);

        // 2. JdbcHarnessStore (H2) restart round-trip
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_decisions_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        JdbcHarnessStore jdbc1 = new JdbcHarnessStore(ds, "h-jdbc-dec");
        DecisionsProviderRegistryService jdbcReg1 = new DecisionsProviderRegistryService(
                jdbc1, null, serviceFactory, creds, actor);
        jdbcReg1.registerProvider(DecisionsProviderSpec.builder()
                .providerId("p-anth")
                .name("Claude Haiku")
                .vendor(DecisionsVendor.ANTHROPIC)
                .model("claude-3-5-haiku-latest")
                .credentialRef("env:ANTHROPIC_API_KEY")
                .build(), actor);
        jdbcReg1.updateSettings(DecisionsSettingsRecord.builder()
                .defaultProviderId("p-anth")
                .proposalGatePolicy(ProposalGatePolicy.builder()
                        .mode(ProposalGateMode.SECONDARY_GUARD)
                        .providerId("p-anth")
                        .minConfidence(0.85)
                        .build())
                .build(), actor);

        // Brand-new JdbcHarnessStore instance over the same H2 DataSource
        JdbcHarnessStore jdbc2 = new JdbcHarnessStore(ds, "h-jdbc-dec");
        DecisionsProviderRegistryService jdbcReg2 = new DecisionsProviderRegistryService(
                jdbc2, null, serviceFactory, creds, actor);
        Assert.assertEquals(1, jdbcReg2.listProviders().size());
        Assert.assertEquals(DecisionsVendor.ANTHROPIC, jdbcReg2.getProvider("p-anth").getVendor());
        Assert.assertEquals("p-anth", jdbcReg2.getSettings().getDefaultProviderId());
        Assert.assertEquals(ProposalGateMode.SECONDARY_GUARD, jdbcReg2.getSettings().getProposalGatePolicy().getMode());

        // Delete clears defaultProviderId and proposalGatePolicy.providerId cleanly
        Assert.assertTrue(jdbcReg2.deleteProvider("p-anth", actor));
        Assert.assertTrue(jdbcReg2.listProviders().isEmpty());
        Assert.assertNull(jdbcReg2.getSettings().getDefaultProviderId());
        Assert.assertNull(jdbcReg2.getSettings().getProposalGatePolicy().getProviderId());

        // 3. Legacy HarnessState JSON without decisionsProviders / decisionsSettings fields
        String legacyJson = "{\"schemaVersion\":1,\"harnessId\":\"legacy-h\",\"version\":4,\"updatedAtEpochMs\":1000,\"tasks\":{}}";
        HarnessState legacy = HarnessJson.fromJson(legacyJson, HarnessState.class);
        Assert.assertNotNull(legacy);
        legacy.ensureCollections();
        Assert.assertNotNull(legacy.getDecisionsProviders());
        Assert.assertTrue(legacy.getDecisionsProviders().isEmpty());
        Assert.assertNull(legacy.getDecisionsSettings());

        Path legacyDir = temporaryFolder.newFolder("legacy-file-store").toPath();
        Files.write(legacyDir.resolve("state.json"), legacyJson.getBytes(StandardCharsets.UTF_8));
        FileHarnessStore legacyStore = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(legacyDir).harnessId("legacy-h").build());
        DecisionsProviderRegistryService legacyReg = new DecisionsProviderRegistryService(
                legacyStore, null, serviceFactory, creds, actor);
        Assert.assertTrue(legacyReg.listProviders().isEmpty());
        Assert.assertEquals(ProposalGateMode.OFF, legacyReg.getSettings().getProposalGatePolicy().getMode());
        Assert.assertEquals(ProposalGatePolicy.DEFAULT_MIN_CONFIDENCE,
                legacyReg.getSettings().getProposalGatePolicy().getMinConfidence(), 1e-6);
    }

    @Test
    public void shouldProtectCredentialsOnRejectedRegisterUpdateAndCrossProviderCollision() throws Exception {
        Path dir = temporaryFolder.newFolder("cred-integrity").toPath();
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(dir).harnessId("h-cred-integrity").build());
        InMemoryDecisionsCredentialStore credStore = new InMemoryDecisionsCredentialStore();
        DecisionsProviderRegistryService registry = new DecisionsProviderRegistryService(
                store, null, serviceFactory, credStore, actor);

        registry.registerProvider(DecisionsProviderSpec.builder()
                .providerId("prov-live")
                .name("Live Provider")
                .vendor(DecisionsVendor.DECISIONS_HTTP)
                .baseUrl(server.url("/").toString())
                .model("m1")
                .apiKey(DUMMY_SECRET)
                .build(), actor);

        // Duplicate registerProvider MUST throw AND keep the existing live provider's secret intact
        try {
            registry.registerProvider(DecisionsProviderSpec.builder()
                    .providerId("prov-live")
                    .vendor(DecisionsVendor.DECISIONS_HTTP)
                    .baseUrl(server.url("/").toString())
                    .apiKey("hijacked-secret-0000000000")
                    .build(), actor);
            Assert.fail("expected duplicate registerProvider to throw HarnessValidationException");
        } catch (HarnessValidationException expected) {
            Assert.assertTrue(expected.getMessage().contains("already exists"));
        }
        Assert.assertEquals(DUMMY_SECRET, credStore.resolve("credential:v1:prov-live"));

        // Another provider MUST NOT steal an already-owned credential:v1:<id>
        try {
            registry.registerProvider(DecisionsProviderSpec.builder()
                    .providerId("prov-other")
                    .vendor(DecisionsVendor.DECISIONS_HTTP)
                    .baseUrl(server.url("/").toString())
                    .credentialRef("credential:v1:prov-live")
                    .apiKey("overwritten-secret-1111111111")
                    .build(), actor);
            Assert.fail("expected cross-provider credential collision to throw");
        } catch (HarnessValidationException expected) {
            Assert.assertTrue(expected.getMessage().contains("already owned"));
        }
        Assert.assertEquals(DUMMY_SECRET, credStore.resolve("credential:v1:prov-live"));

        // Failed updateProvider for unknown id MUST NOT write any credential into credStore
        try {
            registry.updateProvider("prov-missing", DecisionsProviderSpec.builder()
                    .apiKey("orphan-secret-2222222222")
                    .build(), actor);
            Assert.fail("expected updateProvider for missing provider to throw");
        } catch (HarnessValidationException expected) {
            Assert.assertTrue(expected.getMessage().contains("not found"));
        }
        Assert.assertNull(credStore.resolve("credential:v1:prov-missing"));

        // updateProvider merges against current locked state (preserves prior probe status and enabled flag)
        server.enqueue(200, "{\"model\":\"m1\",\"answers\":{\"health_check\":{\"type\":\"choice\",\"choice\":\"ok\",\"confidence\":0.99}}}");
        registry.probeProvider("prov-live", actor);
        registry.setEnabled("prov-live", false, actor);

        DecisionsProviderRecord updated = registry.updateProvider("prov-live", DecisionsProviderSpec.builder()
                .name("Renamed Live Provider")
                .build(), actor);
        Assert.assertEquals("Renamed Live Provider", updated.getName());
        Assert.assertFalse(updated.isEnabled());
        Assert.assertEquals(Boolean.TRUE, updated.getLastProbeOk());
        Assert.assertEquals(DUMMY_SECRET, credStore.resolve("credential:v1:prov-live"));
    }

    @Test
    public void shouldFailClosedToDegradedManualOnPartialOrOutOfRangeTypeSafeGateResponses() throws Exception {
        Path dir = temporaryFolder.newFolder("typesafe-gate-failclosed").toPath();
        FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder()
                .directory(dir).harnessId("h-typesafe-gate").build());
        InMemoryDecisionsCredentialStore credStore = new InMemoryDecisionsCredentialStore();
        DecisionsProviderRegistryService registry = new DecisionsProviderRegistryService(
                store, null, serviceFactory, credStore, actor);

        registry.registerProvider(DecisionsProviderSpec.builder()
                .providerId("prov-ts")
                .vendor(DecisionsVendor.TYPESAFE)
                .baseUrl(server.url("/").toString())
                .model("jev-latest")
                .apiKey(DUMMY_SECRET)
                .maxRetries(0)
                .build(), actor);

        ProposalGateEvaluator evaluator = new ProposalGateEvaluator(registry, null, actor);
        ProposalGateRequest proposal = ProposalGateRequest.builder()
                .proposalId("prop_ts_1")
                .kind("dream-task")
                .title("Auto-promote risk test")
                .build();
        ProposalGatePolicy autoPolicy = ProposalGatePolicy.builder()
                .mode(ProposalGateMode.AUTO_PROMOTE)
                .providerId("prov-ts")
                .minConfidence(0.85)
                .build();
        ProposalGatePolicy guardPolicy = ProposalGatePolicy.builder()
                .mode(ProposalGateMode.SECONDARY_GUARD)
                .providerId("prov-ts")
                .build();

        // 1. Missing high_risk Noul answer MUST degrade in BOTH AUTO_PROMOTE and SECONDARY_GUARD
        String missingRiskBody = "{\"model\":\"jev-latest\",\"answers\":{\"action\":{\"type\":\"choice\",\"choice\":\"promote\",\"confidence\":0.98}}}";
        server.enqueue(200, missingRiskBody);
        ProposalGateEvaluation missingRiskAuto = evaluator.evaluate(proposal, autoPolicy, actor);
        Assert.assertEquals(ProposalGateOutcome.DEGRADED_MANUAL, missingRiskAuto.getOutcome());
        Assert.assertFalse(missingRiskAuto.isAutoPromote());

        server.enqueue(200, missingRiskBody);
        ProposalGateEvaluation missingRiskGuard = evaluator.evaluate(proposal, guardPolicy, actor);
        Assert.assertEquals(ProposalGateOutcome.DEGRADED_MANUAL, missingRiskGuard.getOutcome());

        // 2. Out-of-range confidence (1.5) MUST degrade
        server.enqueue(200, "{\"model\":\"jev-latest\",\"answers\":{"
                + "\"high_risk\":{\"type\":\"noul\",\"noul\":0.05},"
                + "\"action\":{\"type\":\"choice\",\"choice\":\"promote\",\"confidence\":1.5}}}");
        Assert.assertEquals(ProposalGateOutcome.DEGRADED_MANUAL,
                evaluator.evaluate(proposal, autoPolicy, actor).getOutcome());

        // 3. Out-of-range high_risk (-0.2) MUST degrade
        server.enqueue(200, "{\"model\":\"jev-latest\",\"answers\":{"
                + "\"high_risk\":{\"type\":\"noul\",\"noul\":-0.2},"
                + "\"action\":{\"type\":\"choice\",\"choice\":\"promote\",\"confidence\":0.95}}}");
        Assert.assertEquals(ProposalGateOutcome.DEGRADED_MANUAL,
                evaluator.evaluate(proposal, autoPolicy, actor).getOutcome());

        // 4. Unknown action label MUST degrade
        server.enqueue(200, "{\"model\":\"jev-latest\",\"answers\":{"
                + "\"high_risk\":{\"type\":\"noul\",\"noul\":0.05},"
                + "\"action\":{\"type\":\"choice\",\"choice\":\"force_merge\",\"confidence\":0.99}}}");
        Assert.assertEquals(ProposalGateOutcome.DEGRADED_MANUAL,
                evaluator.evaluate(proposal, autoPolicy, actor).getOutcome());
    }

    @Test
    public void shouldSwallowStoreReadFailureDuringPostSettlementAdvisoryEvaluation() {
        io.github.lnyocly.ai4j.harness.HarnessStore failingStore = new io.github.lnyocly.ai4j.harness.HarnessStore() {
            @Override
            public HarnessState load() {
                throw new io.github.lnyocly.ai4j.harness.HarnessStoreException("simulated transient store read error");
            }

            @Override
            public HarnessState update(io.github.lnyocly.ai4j.harness.HarnessStateMutation mutation) {
                throw new io.github.lnyocly.ai4j.harness.HarnessStoreException("simulated write error");
            }
        };
        DecisionsProviderRegistryService failingRegistry = new DecisionsProviderRegistryService(
                failingStore, null, serviceFactory, new InMemoryDecisionsCredentialStore(), actor);
        AdvisoryDecisionPointEngine engine = new AdvisoryDecisionPointEngine(failingRegistry, null, actor);
        List<AdvisoryDecisionPointResult> results = engine.evaluatePostSettlement(
                DecisionPointTriggerHook.POST_COMPLETION, "task_x", Collections.singletonMap("k", "v"), actor);
        Assert.assertTrue(results.isEmpty());
    }

    private void enqueueGateResponse(double highRisk, String action, double confidence) {
        String body = "{\"model\":\"gate-model\",\"answers\":{"
                + "\"high_risk\":{\"type\":\"noul\",\"noul\":" + highRisk + ",\"confidence\":0.9},"
                + "\"action\":{\"type\":\"choice\",\"choice\":\"" + action + "\",\"confidence\":" + confidence + "}"
                + "}}";
        server.enqueue(200, body);
    }

    private static final class StubDecisionsServer {
        private final Queue<QueuedResponse> responses = new ConcurrentLinkedQueue<QueuedResponse>();
        private final AtomicInteger requests = new AtomicInteger(0);
        private HttpServer httpServer;

        void start() throws IOException {
            httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            httpServer.createContext("/", new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    requests.incrementAndGet();
                    QueuedResponse next = responses.poll();
                    int code = next == null ? 500 : next.statusCode;
                    byte[] bytes = (next == null ? "{\"error\":\"no stub response\"}" : next.body)
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(code, bytes.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(bytes);
                    }
                }
            });
            httpServer.start();
        }

        void stop() {
            if (httpServer != null) {
                httpServer.stop(0);
            }
        }

        void enqueue(int statusCode, String body) {
            responses.add(new QueuedResponse(statusCode, body));
        }

        String url(String path) {
            int port = httpServer.getAddress().getPort();
            String suffix = path == null ? "/" : path;
            return "http://127.0.0.1:" + port + suffix;
        }

        int getRequestCount() {
            return requests.get();
        }

        private static final class QueuedResponse {
            private final int statusCode;
            private final String body;

            private QueuedResponse(int statusCode, String body) {
                this.statusCode = statusCode;
                this.body = body;
            }
        }
    }
}
