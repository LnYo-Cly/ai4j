package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.BlockerExplanation;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.MutationReceipt;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SqliteHarnessStoreFactory;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.WitnessRequest;
import io.github.lnyocly.ai4j.harness.WitnessResult;
import io.github.lnyocly.ai4j.harness.WitnessRunSpec;
import io.github.lnyocly.ai4j.harness.WitnessRunner;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.runtime.HostingCredentialRef;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeInstanceRecord;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeInstanceRegistryService;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeIsolationMode;
import io.github.lnyocly.ai4j.harness.runtime.RuntimePermissionMode;
import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Verifies typed {@link RuntimeInstanceRecord}, unified three-client projection view models,
 * {@link AttentionSummary}, watermarked {@link DossierSynthesisService}, {@link CapabilityAvailability},
 * {@link ReceiptFacets}, and {@link BlockerExplanation} across SQLite and {@link FileHarnessStore}.
 */
public class RuntimeInstanceAndProjectionTest {

    @Test
    public void runtimeInstancesProjectionsDossierAndFacetsWorkOnSqlite() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-proj-sqlite-");
        try {
            HarnessStore store = SqliteHarnessStoreFactory.open(
                    tmp.resolve("harness.db"), tmp.resolve("native-tmp"), "tenant-proj", "h-proj");
            try {
                runFullProjectionFlow(store);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    @Test
    public void runtimeInstancesProjectionsDossierAndFacetsWorkOnFileStore() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-proj-file-");
        try {
            FileHarnessStore store = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("ledger"), "default"));
            try {
                runFullProjectionFlow(store);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    private void runFullProjectionFlow(HarnessStore store) {
        HarnessActor agent = HarnessActor.agent("agent-coder");
        HarnessActor human = HarnessActor.human("human-lead");

        HarnessContract contract = HarnessContract.builder()
                .requiresApprovedReview(true)
                .requiresIndependentReview(true)
                .requiresContentPinnedConsent(true)
                .requiredWitnessGate("ci-check")
                .build();
        HarnessCommandGateway gateway = new HarnessCommandGateway(store, contract, agent);
        RuntimeInstanceRegistryService runtimeRegistry = new RuntimeInstanceRegistryService(gateway);
        HarnessProjectionService projectionService = new HarnessProjectionService(gateway);
        DossierSynthesisService dossierService = new DossierSynthesisService(gateway);

        // 1. Typed RuntimeInstanceRecord + HostingCredentialRef validation
        try {
            runtimeRegistry.registerInstance(RuntimeInstanceRecord.builder()
                    .instanceId("rti-bad-secret")
                    .scopeKey("proj-scope")
                    .runtimeKind("codex-cli")
                    .hostingCredential(HostingCredentialRef.builder()
                            .provider("openai")
                            .alias("sk-live-secret-12345678901234567890123456")
                            .build())
                    .build(), human);
            Assert.fail("Raw plaintext secret in HostingCredentialRef must be rejected");
        } catch (IllegalArgumentException expected) {
            // Expected
        }

        RuntimeInstanceRecord registered = runtimeRegistry.registerInstance(RuntimeInstanceRecord.builder()
                .instanceId("rti-worker-1")
                .scopeKey("proj-scope")
                .nodeId("node-dev-1")
                .displayName("Local Sandbox Runner")
                .runtimeKind("codex-cli")
                .model("gpt-5.4")
                .permissionMode(RuntimePermissionMode.WORKSPACE_WRITE)
                .isolationMode(RuntimeIsolationMode.ENFORCED)
                .maxConcurrentExecutions(2)
                .tags(Arrays.asList("java8", "sqlite"))
                .hostingCredential(HostingCredentialRef.builder()
                        .credentialRefId("cred_ref_01")
                        .provider("openai")
                        .alias("team-dev-key")
                        .envVarName("OPENAI_API_KEY")
                        .secretStoreKey("vault/ai4j/dev")
                        .build())
                .build(), human);
        Assert.assertEquals(RuntimePermissionMode.WORKSPACE_WRITE, registered.getPermissionMode());
        Assert.assertEquals(RuntimeIsolationMode.ENFORCED, registered.getIsolationMode());
        Assert.assertEquals(RuntimeInstanceRecord.Status.READY, registered.getStatus());

        RuntimeInstanceRecord busy = runtimeRegistry.heartbeat(
                registered.getInstanceId(), 2, null, agent);
        Assert.assertEquals(RuntimeInstanceRecord.Status.BUSY, busy.getStatus());
        Assert.assertEquals(2, busy.getActiveExecutions());

        // 2. Create Work + Tasks + Execution + Evidence + Submission + Escalations
        WorkRecord work = gateway.createWork("work_alpha", "proj-scope",
                "Convergence Track", "Deliver three-client projection parity", null, human);
        TaskRecord task1 = gateway.createTask(HarnessTaskSpec.builder()
                .scopeKey("proj-scope")
                .workId(work.getWorkId())
                .title("Implement projection service")
                .goal("Unify GUI/TUI/CLI view models")
                .build(), human);
        gateway.attachTaskToWork(work.getWorkId(), task1.getTaskId(), human);

        ExecutionRecord exec1 = gateway.createExecution(HarnessExecutionSpec.builder()
                .taskId(task1.getTaskId())
                .scopeKey("proj-scope")
                .build(), agent);
        exec1 = gateway.claimExecution(exec1.getExecutionId(), "rti-worker-1", 60_000L);
        gateway.recordEvidence(HarnessEvidenceSpec.builder()
                .taskId(task1.getTaskId())
                .executionId(exec1.getExecutionId())
                .scopeKey("proj-scope")
                .kind("unit_test")
                .location("target/surefire-reports/proj.txt")
                .summary("Projection tests passed")
                .build(), agent);
        SubmissionRecord sub1 = gateway.submitTask(task1.getTaskId(), exec1.getExecutionId(),
                HarnessSubmissionSpec.builder()
                        .completionClaim("Projection ready")
                        .build(), agent);

        EscalationRecord esc1 = gateway.escalate(task1.getTaskId(), exec1.getExecutionId(),
                "Should we enable strict mode?", Arrays.asList("yes", "no"), "yes",
                "Architecture decision needed", human.getId(), agent);
        EscalationRecord esc2 = gateway.escalate(task1.getTaskId(), exec1.getExecutionId(),
                "Confirm release window", Arrays.asList("now", "later"), "now",
                "Release coordination", human.getId(), agent);
        gateway.answerEscalation(esc2.getEscalationId(), "Approved for now", "now", "Clear", human);

        // 3. Unified view models
        WorkViewModel workView = projectionService.projectWork(work.getWorkId(), human);
        Assert.assertNotNull(workView);
        Assert.assertEquals(1, workView.getTotalTasks());
        Assert.assertEquals(0, workView.getCompletedTasks());
        Assert.assertEquals(1, workView.getOpenEscalations());

        TaskViewModel taskViewForAgent = projectionService.projectTask(task1.getTaskId(), agent, true, false);
        Assert.assertNotNull(taskViewForAgent);
        Assert.assertEquals(1, taskViewForAgent.getEvidenceCount());
        Assert.assertEquals(1, taskViewForAgent.getOpenEscalationCount());
        Assert.assertEquals(Collections.singletonList("ci-check"), taskViewForAgent.getPendingWitnessGates());

        // CapabilityAvailability must explain WHY approve/consent/complete/sync are unavailable
        Map<String, CapabilityAvailability> caps = indexCapabilities(taskViewForAgent.getCapabilities());
        Assert.assertFalse(caps.get(CapabilityEvaluator.ACTION_APPROVE).isAvailable());
        Assert.assertEquals("SELF_REVIEW_FORBIDDEN", caps.get(CapabilityEvaluator.ACTION_APPROVE).getReasonCode());
        Assert.assertNotNull(caps.get(CapabilityEvaluator.ACTION_APPROVE).getNextStep());

        Assert.assertFalse(caps.get(CapabilityEvaluator.ACTION_CONSENT).isAvailable());
        Assert.assertEquals("HUMAN_ACTOR_REQUIRED", caps.get(CapabilityEvaluator.ACTION_CONSENT).getReasonCode());

        Assert.assertFalse(caps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
        Assert.assertEquals("COMPLETION_ACTOR_FORBIDDEN", caps.get(CapabilityEvaluator.ACTION_COMPLETE).getReasonCode());

        // Authorized human viewing the same task with open escalation sees OPEN_ESCALATIONS
        TaskViewModel taskViewForHumanBlocked = projectionService.projectTask(task1.getTaskId(), human, true, false);
        Map<String, CapabilityAvailability> humanBlockedCaps = indexCapabilities(taskViewForHumanBlocked.getCapabilities());
        Assert.assertFalse(humanBlockedCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
        Assert.assertEquals("OPEN_ESCALATIONS", humanBlockedCaps.get(CapabilityEvaluator.ACTION_COMPLETE).getReasonCode());

        Assert.assertFalse(caps.get(CapabilityEvaluator.ACTION_SYNC).isAvailable());
        Assert.assertEquals("GIT_INDEX_LOCKED", caps.get(CapabilityEvaluator.ACTION_SYNC).getReasonCode());

        // NeedsYou + AttentionSummary
        List<NeedsYouItem> needsYou = projectionService.projectNeedsYou("proj-scope");
        Assert.assertFalse(needsYou.isEmpty());
        boolean sawEscalation = false;
        boolean sawPendingReview = false;
        for (NeedsYouItem item : needsYou) {
            if (item.getKind() == NeedsYouItem.Kind.ESCALATION && esc1.getEscalationId().equals(item.getEntityRef())) {
                sawEscalation = true;
            }
            if (item.getKind() == NeedsYouItem.Kind.PENDING_REVIEW && sub1.getSubmissionId().equals(item.getEntityRef())) {
                sawPendingReview = true;
            }
        }
        Assert.assertTrue("NeedsYou must include open escalation", sawEscalation);
        Assert.assertTrue("NeedsYou must include pending review", sawPendingReview);

        AttentionSummary attention = projectionService.summarizeAttention("proj-scope");
        Assert.assertEquals(1, attention.getOpenEscalationCount());
        Assert.assertEquals(1L, attention.getAnsweredEscalationCount());
        Assert.assertTrue(attention.getTotalNeedsYouCount() >= 2);

        // WorkerViewModel, EvidenceViewModel, FleetViewModel
        List<WorkerViewModel> workers = projectionService.listWorkers("proj-scope");
        Assert.assertEquals(1, workers.size());
        Assert.assertEquals("rti-worker-1", workers.get(0).getInstanceId());
        Assert.assertEquals(RuntimePermissionMode.WORKSPACE_WRITE, workers.get(0).getPermissionMode());

        List<EvidenceViewModel> evidence = projectionService.listEvidence("proj-scope", task1.getTaskId());
        Assert.assertEquals(1, evidence.size());
        Assert.assertEquals("unit_test", evidence.get(0).getKind());

        FleetViewModel fleet = projectionService.projectFleet("proj-scope");
        Assert.assertEquals(1, fleet.getTotalRuntimeInstances());
        Assert.assertEquals(1, fleet.getBusyRuntimeInstances());
        Assert.assertEquals(2, fleet.getTotalCapacitySlots());

        // BlockerExplanation for BOTH Task and Work
        BlockerExplanation taskBlocker = projectionService.explainBlocker(task1.getTaskId());
        Assert.assertNotNull(taskBlocker);
        Assert.assertTrue(taskBlocker.isBlocked());

        BlockerExplanation workBlocker = projectionService.explainBlocker(work.getWorkId());
        Assert.assertNotNull(workBlocker);
        Assert.assertTrue(workBlocker.isBlocked());
        Assert.assertFalse(workBlocker.getBlockers().isEmpty());

        // 4. Watermarked DossierSynthesisService: bounded paging + optimistic watermark CAS
        gateway.recordFact(HarnessFactSpec.builder()
                .scopeKey("proj-scope")
                .taskId(task1.getTaskId())
                .statement("SQLite WAL mode enabled")
                .source("test")
                .build(), agent);
        gateway.proposeDecision(HarnessDecisionSpec.builder()
                .scopeKey("proj-scope")
                .taskId(task1.getTaskId())
                .question("Which store for desktop?")
                .chosenOption("SQLite")
                .rationale("Zero-ops embedded WAL store")
                .build(), human);

        DossierSynthesisService.DossierSourcePage page1 = dossierService.pageSources("proj-scope", 0L, 2);
        Assert.assertEquals(2, page1.getItems().size());
        Assert.assertTrue("Expected bounded paging hasMore=true", page1.isHasMore());
        Assert.assertTrue(page1.getNextWatermark() > 0L);

        DossierSlotRecord slot1 = dossierService.upsertSlot("slot_overview", "proj-scope",
                work.getWorkId(), task1.getTaskId(), "executive_summary", "Executive Summary",
                0L, 100L, "# Summary v1", Collections.singletonList(task1.getTaskId()), agent);
        Assert.assertEquals(100L, slot1.getWatermark());

        // Stale expectedWatermark MUST throw WATERMARK_CONFLICT
        try {
            dossierService.upsertSlot("slot_overview", "proj-scope",
                    work.getWorkId(), task1.getTaskId(), "executive_summary", "Executive Summary",
                    50L, 200L, "# Stale update", Collections.singletonList(task1.getTaskId()), agent);
            Assert.fail("Stale expectedWatermark must throw WATERMARK_CONFLICT");
        } catch (HarnessConflictException expected) {
            Assert.assertEquals("WATERMARK_CONFLICT", expected.getErrorCode());
        }

        DossierSlotRecord slot2 = dossierService.upsertSlot("slot_overview", "proj-scope",
                work.getWorkId(), task1.getTaskId(), "executive_summary", "Executive Summary",
                100L, 200L, "# Summary v2", Collections.singletonList(task1.getTaskId()), agent);
        Assert.assertEquals(200L, slot2.getWatermark());
        Assert.assertEquals(2L, slot2.getVersion());

        // 5. Layered ReceiptFacets on MutationReceipt + backward-compatible 8-arg constructor
        MutationReceipt fenced = gateway.executeFencedMutation(
                "CUSTOM_NOTE", "note_1", "custom.note.recorded", null,
                gateway.currentWriterEpoch().getEpoch(), "idem-note-1",
                Collections.<String, Object>singletonMap("text", "hello"), human);
        Assert.assertTrue(fenced.isApplied());
        Assert.assertNotNull("MutationReceipt must carry layered ReceiptFacets", fenced.getFacets());
        ReceiptFacets facets = fenced.effectiveFacets();
        Assert.assertTrue(facets.isAccepted());
        Assert.assertTrue(facets.isDurable());
        Assert.assertTrue(facets.isProjected());
        Assert.assertTrue(facets.isCenterConfirmed());
        Assert.assertTrue(facets.isReplicaCaughtUp());
        Assert.assertTrue(facets.getRevision() > 0L);
        Assert.assertNotNull(facets.getCutDigest());

        // Backward-compatible 8-arg constructor still computes truthful effectiveFacets()
        MutationReceipt legacy = new MutationReceipt(MutationReceipt.Outcome.APPLIED, 7L,
                "TASK", "t_1", 2L, 1L, "k1", "ok");
        Assert.assertTrue(legacy.effectiveFacets().isDurable());
        Assert.assertEquals(7L, legacy.effectiveFacets().getRevision());

        // 6. F-06: When ALL completion prerequisites are satisfied, Agent/Worker/Unknown MUST see complete unavailable,
        //    while authorized Human/Owner sees complete available=true!
        gateway.answerEscalation(esc1.getEscalationId(), "Enable strict mode", "yes", "Decided", human);
        gateway.witnessRerun(WitnessRunSpec.builder()
                .gateName("ci-check")
                .taskId(task1.getTaskId())
                .executionId(exec1.getExecutionId())
                .submissionId(sub1.getSubmissionId())
                .command("mvn test")
                .build(), new WitnessRunner() {
            @Override
            public WitnessResult run(WitnessRequest request) {
                return WitnessResult.builder()
                        .exitCode(0)
                        .passed(true)
                        .output("OK")
                        .summary("ci-check passed")
                        .build();
            }
        }, human);
        HarnessActor reviewer = HarnessActor.agent("agent-reviewer");
        gateway.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(sub1.getSubmissionId())
                .submissionDigest(sub1.getSubmissionDigest())
                .verdict(ReviewVerdict.APPROVED)
                .rationale("Reviewed cleanly")
                .build(), reviewer);
        gateway.reviewConsent(ContentPinnedConsentSpec.builder()
                .submissionId(sub1.getSubmissionId())
                .submissionDigest(sub1.getSubmissionDigest())
                .approved(true)
                .rationale("Approved by human lead")
                .build(), human);

        Map<String, CapabilityAvailability> readyAgentCaps = indexCapabilities(
                projectionService.projectTask(task1.getTaskId(), agent, false, false).getCapabilities());
        Assert.assertFalse("Agent must NOT see complete as available",
                readyAgentCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
        Assert.assertEquals("COMPLETION_ACTOR_FORBIDDEN",
                readyAgentCaps.get(CapabilityEvaluator.ACTION_COMPLETE).getReasonCode());

        Map<String, CapabilityAvailability> readyWorkerCaps = indexCapabilities(
                projectionService.projectTask(task1.getTaskId(), HarnessActor.worker("worker-1"), false, false)
                        .getCapabilities());
        Assert.assertFalse("Worker must NOT see complete as available",
                readyWorkerCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
        Assert.assertEquals("COMPLETION_ACTOR_FORBIDDEN",
                readyWorkerCaps.get(CapabilityEvaluator.ACTION_COMPLETE).getReasonCode());

        Map<String, CapabilityAvailability> readyUnknownCaps = indexCapabilities(
                projectionService.projectTask(task1.getTaskId(), HarnessActor.unknown("spoofed"), false, false)
                        .getCapabilities());
        Assert.assertFalse("Unknown actor kind must fail closed on complete capability",
                readyUnknownCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
        Assert.assertEquals("COMPLETION_ACTOR_FORBIDDEN",
                readyUnknownCaps.get(CapabilityEvaluator.ACTION_COMPLETE).getReasonCode());

        Map<String, CapabilityAvailability> readyHumanCaps = indexCapabilities(
                projectionService.projectTask(task1.getTaskId(), human, false, false).getCapabilities());
        Assert.assertTrue("Authorized human must see complete available=true when prerequisites are met",
                readyHumanCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());

        Map<String, CapabilityAvailability> readyOwnerCaps = indexCapabilities(
                projectionService.projectTask(task1.getTaskId(), HarnessActor.owner("owner-1"), false, false)
                        .getCapabilities());
        Assert.assertTrue("Authorized owner must see complete available=true when prerequisites are met",
                readyOwnerCaps.get(CapabilityEvaluator.ACTION_COMPLETE).isAvailable());
    }

    private static Map<String, CapabilityAvailability> indexCapabilities(List<CapabilityAvailability> list) {
        Map<String, CapabilityAvailability> map = new LinkedHashMap<String, CapabilityAvailability>();
        for (CapabilityAvailability item : list) {
            map.put(item.getAction(), item);
        }
        return map;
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
            // Best-effort temp cleanup.
        }
    }
}
