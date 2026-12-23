package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolExecution;
import io.github.lnyocly.ai4j.harness.projection.DossierSynthesisService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Verifies that active execution context and distillation exclude superseded,
 * falsified, rejected, invalidated, and revoked workflow preferences while
 * audit queries keep the full append-only ledger history.
 */
public class ActiveKnowledgeContextHygieneTest {

    @Test
    public void activeContextExcludesSupersededAndFalsifiedWhileAuditKeepsHistory() throws Exception {
        Path dir = Files.createTempDirectory("ai4j-context-hygiene-");
        HarnessCommandGateway gateway = new HarnessCommandGateway(
                new FileHarnessStore(FileHarnessConfig.builder().directory(dir).harnessId("hygiene").build()),
                HarnessContract.builder().requiresApprovedReview(false).requiresCompletionEvidence(false).build(),
                HarnessActor.human("owner"));
        try {
            HarnessActor owner = HarnessActor.human("owner");
            HarnessActor agent = HarnessActor.agent("worker");
            TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-hyg").scopeKey("hyg-scope").title("Hygiene").build(), owner);
            ExecutionRecord execution = gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-hyg").taskId(task.getTaskId()).scopeKey("hyg-scope").build(), owner);

            // Fact superseded by replacement: audit keeps both, active context returns only replacement.
            FactRecord oldFact = gateway.recordFact(HarnessFactSpec.builder()
                    .factId("fact-old").scopeKey("hyg-scope").taskId(task.getTaskId())
                    .statement("Use legacy retry loop").source("review").confidence("HIGH").build(), owner);
            FactRecord newFact = gateway.supersedeFact(oldFact.getFactId(), HarnessFactSpec.builder()
                    .factId("fact-new").taskId(task.getTaskId())
                    .statement("Use capped exponential backoff").source("review").confidence("HIGH").build(),
                    "legacy loop deprecated", owner);
            Assert.assertEquals(2, gateway.listFactsInScope("hyg-scope").size());
            List<FactRecord> activeFacts = gateway.getProjectionEngine().listActiveFactsInScope("hyg-scope");
            Assert.assertEquals(1, activeFacts.size());
            Assert.assertEquals(newFact.getFactId(), activeFacts.get(0).getFactId());

            // Falsified decision: promoted rule remains enabled but must not bind active context.
            DecisionRecord falsified = gateway.proposeDecision(HarnessDecisionSpec.builder()
                    .decisionId("dec-falsified").scopeKey("hyg-scope").taskId(task.getTaskId())
                    .question("Use legacy refund preference?").chosenOption("legacy-refund")
                    .rejected(Collections.singletonList("new-refund"))
                    .claims(Collections.singletonList(DecisionClaim.builder()
                            .claimId("c1").statement("legacy refund remains valid").build()))
                    .build(), agent);
            gateway.resolveDecision(falsified.getDecisionId(), DecisionStatus.ACCEPTED, "legacy", owner);
            HarnessRule rule = gateway.promoteLesson(falsified.getDecisionId(), HarnessRuleSpec.builder()
                    .ruleId("rule-legacy-refund").kind(RuleKind.REQUIRE_APPROVAL_FOR_TOOL)
                    .payload("legacy-refund").build(), owner);
            Assert.assertTrue(gateway.toolRequiresApproval(execution.getExecutionId(), "legacy-refund"));

            gateway.reckonDecision(falsified.getDecisionId(),
                    Collections.singletonList(DecisionFulfillment.builder()
                            .claimId("c1").satisfied(false).notes("no longer valid").observer(owner).build()),
                    false, "falsified by incident", owner);
            Assert.assertEquals(1,
                    gateway.listDecisionsInScope("hyg-scope").stream()
                            .filter(d -> d.getDecisionId().equals("dec-falsified")).count());
            Assert.assertFalse("falsified decision must not be active",
                    containsDecision(gateway.getProjectionEngine().listActiveDecisionsInScope("hyg-scope"), "dec-falsified"));
            Assert.assertFalse("enabled rule of falsified decision must not bind tool approval",
                    gateway.toolRequiresApproval(execution.getExecutionId(), "legacy-refund"));
            Assert.assertTrue("audit rule listing keeps revoked-by-falsification history",
                    containsRule(gateway.listLearnedRulesInScope("hyg-scope"), rule.getRuleId()));
            Assert.assertFalse("active rule listing excludes falsified decision rule",
                    containsRule(gateway.getProjectionEngine().listActiveLearnedRulesInScope("hyg-scope"), rule.getRuleId()));

            // Rejected decision: audit keeps it, active excludes it.
            DecisionRecord rejected = gateway.proposeDecision(HarnessDecisionSpec.builder()
                    .decisionId("dec-rejected").scopeKey("hyg-scope").question("Old flow?")
                    .chosenOption("old-flow").build(), agent);
            gateway.resolveDecision(rejected.getDecisionId(), DecisionStatus.REJECTED, "no", owner);

            // SUPERSEDED decision stored in ledger (external/legacy evolution): audit keeps, active excludes.
            DecisionRecord accepted = gateway.proposeDecision(HarnessDecisionSpec.builder()
                    .decisionId("dec-active").scopeKey("hyg-scope").question("New flow?")
                    .chosenOption("new-flow").build(), agent);
            gateway.resolveDecision(accepted.getDecisionId(), DecisionStatus.ACCEPTED, "yes", owner);
            DecisionRecord superseded = gateway.proposeDecision(HarnessDecisionSpec.builder()
                    .decisionId("dec-superseded").scopeKey("hyg-scope").question("Old preference?")
                    .chosenOption("old-preference").build(), agent);
            gateway.resolveDecision(superseded.getDecisionId(), DecisionStatus.ACCEPTED, "old", owner);
            markDecisionStatus(gateway, "dec-superseded", DecisionStatus.SUPERSEDED);

            List<DecisionRecord> auditDecisions = gateway.listDecisionsInScope("hyg-scope");
            Assert.assertEquals(4, auditDecisions.size());
            List<DecisionRecord> activeDecisions = gateway.getProjectionEngine().listActiveDecisionsInScope("hyg-scope");
            Assert.assertEquals(1, activeDecisions.size());
            Assert.assertEquals("dec-active", activeDecisions.get(0).getDecisionId());

            // Context tool view defaults to active context; includeHistorical returns the audit full set.
            HarnessExecutionContext context = new HarnessExecutionContext(
                    gateway, execution.getExecutionId(), task.getTaskId(), execution.getSessionId(),
                    execution.getScopeKey(), execution.getRunId(), agent, null);
            HarnessManagementToolExecutor tools = new HarnessManagementToolExecutor(context);
            Map<String, Object> activeView = HarnessJson.parseMap(
                    invoke(tools, HarnessToolNames.CONTEXT_GET, "{}"));
            Assert.assertEquals(1, ((List<?>) activeView.get("facts")).size());
            Assert.assertEquals("fact-new", HarnessJson.convert(((List<?>) activeView.get("facts")).get(0), FactRecord.class).getFactId());
            Assert.assertEquals(1, ((List<?>) activeView.get("decisions")).size());
            Assert.assertEquals("dec-active", HarnessJson.convert(((List<?>) activeView.get("decisions")).get(0), DecisionRecord.class).getDecisionId());
            Assert.assertTrue(((List<?>) activeView.get("learnedRules")).isEmpty());
            String activeViewJson = HarnessJson.toJson(activeView);
            Assert.assertFalse(activeViewJson.contains("dec-superseded"));
            Assert.assertFalse(activeViewJson.contains("dec-falsified"));
            Assert.assertFalse(activeViewJson.contains("legacy-refund"));
            Assert.assertFalse(activeViewJson.contains("Use legacy retry loop"));

            Map<String, Object> auditView = HarnessJson.parseMap(
                    invoke(tools, HarnessToolNames.CONTEXT_GET, "{\"includeHistorical\":true}"));
            Assert.assertEquals(2, ((List<?>) auditView.get("facts")).size());
            Assert.assertEquals(4, ((List<?>) auditView.get("decisions")).size());
            Assert.assertEquals(1, ((List<?>) auditView.get("learnedRules")).size());

            // Dossier source paging shares the exact same active/audit boundary as context assembly.
            DossierSynthesisService dossier = new DossierSynthesisService(gateway);
            List<DossierSynthesisService.DossierSourceItem> activeSources =
                    dossier.pageSources("hyg-scope", 0L, 200).getItems();
            List<DossierSynthesisService.DossierSourceItem> auditSources =
                    dossier.pageSources("hyg-scope", 0L, 200, true).getItems();
            Assert.assertEquals(1, countType(activeSources, HarnessEntityIndex.TYPE_FACT));
            Assert.assertEquals(2, countType(auditSources, HarnessEntityIndex.TYPE_FACT));
            Assert.assertEquals(1, countType(activeSources, HarnessEntityIndex.TYPE_DECISION));
            Assert.assertEquals(4, countType(auditSources, HarnessEntityIndex.TYPE_DECISION));
            Assert.assertEquals(0, countType(activeSources, HarnessEntityIndex.TYPE_RULE));
            Assert.assertEquals(1, countType(auditSources, HarnessEntityIndex.TYPE_RULE));
        } finally {
            gateway.close();
        }
    }

    @Test
    public void distillationExcludesSupersededDecisionsAndSupportsAuditOptIn() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:distill_hygiene_" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "h-distill-hyg")) {
            HarnessCommandGateway gateway = new HarnessCommandGateway(store, new HarnessContract() {
                @Override
                public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                    return false;
                }
            }, HarnessActor.agent("test-agent"));
            HarnessDistillationService distiller = new HarnessDistillationService(
                    store, new JdbcHarnessWatermarkStore(store));
            HarnessActor owner = HarnessActor.human("owner-distill");

            TenantContext.runWithTenant("tenant-hyg", new Runnable() {
                @Override
                public void run() {
                    gateway.createTask(HarnessTaskSpec.builder()
                            .taskId("task-distill").scopeKey("scope-distill")
                            .title("Terminal task").build(), owner);
                    DecisionRecord stale = gateway.proposeDecision(HarnessDecisionSpec.builder()
                            .decisionId("dec-stale").taskId("task-distill").scopeKey("scope-distill")
                            .question("Old question").chosenOption("old-preference").build(), owner);
                    gateway.resolveDecision(stale.getDecisionId(), DecisionStatus.ACCEPTED, "old", owner);
                    markDecisionStatus(gateway, stale.getDecisionId(), DecisionStatus.SUPERSEDED);
                    DecisionRecord current = gateway.proposeDecision(HarnessDecisionSpec.builder()
                            .decisionId("dec-current").taskId("task-distill").scopeKey("scope-distill")
                            .question("Current question").chosenOption("new-preference").build(), owner);
                    gateway.resolveDecision(current.getDecisionId(), DecisionStatus.ACCEPTED, "new", owner);

                    ExecutionRecord exe = gateway.createExecution(HarnessExecutionSpec.builder()
                            .executionId("exe_distill").taskId("task-distill").build(), owner);
                    ExecutionRecord claimed = gateway.claimExecution(exe.getExecutionId(), "worker-1", 60_000L);
                    gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                            .executionId(claimed.getExecutionId())
                            .leaseId(claimed.getLeaseId())
                            .fencingToken(claimed.getFencingToken())
                            .status(ExecutionStatus.SUCCEEDED).outputText("done").build());
                    SubmissionRecord sub = gateway.submitTask("task-distill", exe.getExecutionId(),
                            HarnessSubmissionSpec.builder().completionClaim("done").build(),
                            HarnessActor.agent("worker-1"));
                    gateway.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.APPROVED, "ok", "ok",
                            HarnessActor.human("reviewer-1"));
                    gateway.completeTask("task-distill", sub.getSubmissionId(), owner);

                    DistillationResult active = distiller.distill(DistillationOptions.builder()
                            .pipelineName("pipeline-active").dryRun(true).build());
                    Assert.assertEquals(1, active.getCreatedFacts().size());
                    String activeStatement = active.getCreatedFacts().get(0).getStatement();
                    Assert.assertTrue("active statement keeps current decision: " + activeStatement,
                            activeStatement.contains("dec-current"));
                    Assert.assertFalse("active statement drops superseded decision: " + activeStatement,
                            activeStatement.contains("dec-stale"));
                    Assert.assertFalse("active statement drops old preference: " + activeStatement,
                            activeStatement.contains("old-preference"));

                    DistillationResult audit = distiller.distill(DistillationOptions.builder()
                            .pipelineName("pipeline-audit").dryRun(true).includeHistorical(true).build());
                    Assert.assertEquals(1, audit.getCreatedFacts().size());
                    String auditStatement = audit.getCreatedFacts().get(0).getStatement();
                    Assert.assertTrue("audit statement keeps superseded decision: " + auditStatement,
                            auditStatement.contains("dec-stale"));
                    Assert.assertTrue(auditStatement.contains("old-preference"));

                    // Audit ledger itself still retains the superseded decision.
                    Assert.assertEquals(2, gateway.listDecisionsInScope("scope-distill").size());
                    Assert.assertEquals(1, gateway.getProjectionEngine().listActiveDecisionsInScope("scope-distill").size());
                }
            });
        }
    }

    @Test
    public void auditDistillationIsIsolatedFromActivePipelineAndActiveContext() throws Exception {
        // --- Scenario 1: active default pipeline runs first, then an audit run ---
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:distill_audit_isolated_" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "h-distill-audit")) {
            JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            HarnessCommandGateway gateway = newDistillationGateway(store);
            HarnessDistillationService distiller = new HarnessDistillationService(store, wmStore);
            final HarnessActor owner = HarnessActor.human("owner-audit");
            final HarnessActor agent = HarnessActor.agent("worker-audit");

            TenantContext.runWithTenant("tenant-audit", new Runnable() {
                @Override
                public void run() {
                    ExecutionRecord execution = seedTerminalTaskWithSupersededDecision(
                            gateway, owner, "task-audit-1", "scope-audit",
                            "dec-audit-stale-1", "dec-audit-current-1");

                    // 1. Active default pipeline writes the active fact and advances its watermark.
                    DistillationResult active = distiller.distill();
                    Assert.assertEquals(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION, active.getPipelineName());
                    Assert.assertEquals(1, active.getCreatedFacts().size());
                    String activeStatement = active.getCreatedFacts().get(0).getStatement();
                    Assert.assertTrue("active statement keeps current decision: " + activeStatement,
                            activeStatement.contains("dec-audit-current-1"));
                    Assert.assertFalse("active statement drops superseded decision: " + activeStatement,
                            activeStatement.contains("dec-audit-stale-1"));
                    Assert.assertFalse("active statement drops old preference: " + activeStatement,
                            activeStatement.contains("old-preference"));

                    // 2. A later audit run (even with a distinct explicit pipeline) still distills the entity.
                    DistillationResult audit = distiller.distill(DistillationOptions.builder()
                            .pipelineName("pipeline-audit").includeHistorical(true).build());
                    Assert.assertEquals(1, audit.getCreatedFacts().size());
                    String auditStatement = audit.getCreatedFacts().get(0).getStatement();
                    Assert.assertTrue("audit statement keeps superseded decision: " + auditStatement,
                            auditStatement.contains("dec-audit-stale-1"));
                    Assert.assertTrue(auditStatement.contains("old-preference"));
                    Assert.assertNotEquals(active.getCreatedFacts().get(0).getFactId(),
                            audit.getCreatedFacts().get(0).getFactId());

                    // 3. The audit fact stays in the audit ledger but never enters active context.
                    Assert.assertEquals(2, gateway.listFactsInScope("scope-audit").size());
                    List<FactRecord> activeFacts =
                            gateway.getProjectionEngine().listActiveFactsInScope("scope-audit");
                    Assert.assertEquals(1, activeFacts.size());
                    Assert.assertEquals(active.getCreatedFacts().get(0).getFactId(),
                            activeFacts.get(0).getFactId());
                    HarnessExecutionContext context = new HarnessExecutionContext(
                            gateway, execution.getExecutionId(), execution.getTaskId(),
                            execution.getSessionId(), "scope-audit", execution.getRunId(), agent, null);
                    HarnessManagementToolExecutor tools = new HarnessManagementToolExecutor(context);
                    String activeViewJson = invoke(tools, HarnessToolNames.CONTEXT_GET, "{}");
                    Map<String, Object> activeView = HarnessJson.parseMap(activeViewJson);
                    Assert.assertEquals(1, ((List<?>) activeView.get("facts")).size());
                    Assert.assertFalse("active context view must not contain audit-only facts: " + activeViewJson,
                            activeViewJson.contains("dec-audit-stale-1"));
                    Assert.assertFalse(activeViewJson.contains("old-preference"));
                    Map<String, Object> auditView = HarnessJson.parseMap(
                            invoke(tools, HarnessToolNames.CONTEXT_GET, "{\"includeHistorical\":true}"));
                    Assert.assertEquals(2, ((List<?>) auditView.get("facts")).size());

                    // 4. Repeating the audit run is idempotent.
                    DistillationResult auditRepeat = distiller.distill(DistillationOptions.builder()
                            .pipelineName("pipeline-audit").includeHistorical(true).build());
                    Assert.assertEquals(0, auditRepeat.getCreatedFacts().size());
                    Assert.assertEquals(2, gateway.listFactsInScope("scope-audit").size());
                }
            });
        }

        // --- Scenario 2: audit default-pipeline run first, then the active default pipeline ---
        JdbcDataSource ds2 = new JdbcDataSource();
        ds2.setURL("jdbc:h2:mem:distill_audit_first_" + System.nanoTime()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds2.setUser("sa");
        ds2.setPassword("");
        try (JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds2, "h-distill-audit-first")) {
            final JdbcHarnessWatermarkStore wmStore = new JdbcHarnessWatermarkStore(store);
            final HarnessCommandGateway gateway = newDistillationGateway(store);
            final HarnessDistillationService distiller = new HarnessDistillationService(store, wmStore);
            final HarnessActor owner = HarnessActor.human("owner-audit-first");
            final HarnessActor agent = HarnessActor.agent("worker-audit-first");

            TenantContext.runWithTenant("tenant-audit-first", new Runnable() {
                @Override
                public void run() {
                    ExecutionRecord execution = seedTerminalTaskWithSupersededDecision(
                            gateway, owner, "task-audit-first", "scope-audit-first",
                            "dec-audit-first-stale", "dec-audit-first-current");

                    // 1. Audit run with the default pipeline name must NOT advance the active watermark.
                    DistillationResult auditFirst = distiller.distill(DistillationOptions.builder()
                            .includeHistorical(true).build());
                    Assert.assertNotEquals(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION,
                            auditFirst.getPipelineName());
                    Assert.assertEquals(1, auditFirst.getCreatedFacts().size());
                    Assert.assertTrue(auditFirst.getCreatedFacts().get(0).getStatement().contains("old-preference"));
                    Assert.assertNull("audit run must not advance the shared active watermark",
                            wmStore.getWatermark(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION));
                    Assert.assertEquals(1, gateway.listFactsInScope("scope-audit-first").size());
                    Assert.assertTrue("audit-only fact must not enter the active fact set",
                            gateway.getProjectionEngine().listActiveFactsInScope("scope-audit-first").isEmpty());

                    // 2. The active default pipeline still distills the entity afterwards.
                    DistillationResult active = distiller.distill();
                    Assert.assertEquals(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION, active.getPipelineName());
                    Assert.assertEquals(1, active.getCreatedFacts().size());
                    String activeStatement = active.getCreatedFacts().get(0).getStatement();
                    Assert.assertTrue("active statement keeps current decision: " + activeStatement,
                            activeStatement.contains("dec-audit-first-current"));
                    Assert.assertFalse("active statement drops superseded decision: " + activeStatement,
                            activeStatement.contains("dec-audit-first-stale"));
                    Assert.assertFalse(activeStatement.contains("old-preference"));
                    Assert.assertNotNull(wmStore.getWatermark(JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION));

                    // 3. Active context exposes only the active fact; audit ledger keeps both.
                    List<FactRecord> activeFacts =
                            gateway.getProjectionEngine().listActiveFactsInScope("scope-audit-first");
                    Assert.assertEquals(1, activeFacts.size());
                    Assert.assertEquals(active.getCreatedFacts().get(0).getFactId(),
                            activeFacts.get(0).getFactId());
                    Assert.assertEquals(2, gateway.listFactsInScope("scope-audit-first").size());
                    HarnessExecutionContext context = new HarnessExecutionContext(
                            gateway, execution.getExecutionId(), execution.getTaskId(),
                            execution.getSessionId(), "scope-audit-first", execution.getRunId(), agent, null);
                    HarnessManagementToolExecutor tools = new HarnessManagementToolExecutor(context);
                    String activeViewJson = invoke(tools, HarnessToolNames.CONTEXT_GET, "{}");
                    Assert.assertFalse("active context view must not contain superseded preference: " + activeViewJson,
                            activeViewJson.contains("old-preference"));
                    Assert.assertTrue(activeViewJson.contains("dec-audit-first-current"));
                }
            });
        }
    }

    private static HarnessCommandGateway newDistillationGateway(JdbcHarnessStore store) {
        return new HarnessCommandGateway(store, new HarnessContract() {
            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }
        }, HarnessActor.agent("test-agent"));
    }

    private static ExecutionRecord seedTerminalTaskWithSupersededDecision(HarnessCommandGateway gateway,
                                                                         HarnessActor owner,
                                                                         String taskId,
                                                                         String scopeKey,
                                                                         String staleDecisionId,
                                                                         String currentDecisionId) {
        gateway.createTask(HarnessTaskSpec.builder()
                .taskId(taskId).scopeKey(scopeKey).title("Terminal task " + taskId).build(), owner);
        DecisionRecord stale = gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId(staleDecisionId).taskId(taskId).scopeKey(scopeKey)
                .question("Old question").chosenOption("old-preference").build(), owner);
        gateway.resolveDecision(stale.getDecisionId(), DecisionStatus.ACCEPTED, "old", owner);
        markDecisionStatus(gateway, stale.getDecisionId(), DecisionStatus.SUPERSEDED);
        DecisionRecord current = gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId(currentDecisionId).taskId(taskId).scopeKey(scopeKey)
                .question("Current question").chosenOption("new-preference").build(), owner);
        gateway.resolveDecision(current.getDecisionId(), DecisionStatus.ACCEPTED, "new", owner);

        ExecutionRecord exe = gateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("exe_" + taskId).taskId(taskId).scopeKey(scopeKey).build(), owner);
        ExecutionRecord claimed = gateway.claimExecution(exe.getExecutionId(), "worker-1", 60_000L);
        gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(claimed.getExecutionId())
                .leaseId(claimed.getLeaseId())
                .fencingToken(claimed.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED).outputText("done").build());
        SubmissionRecord sub = gateway.submitTask(taskId, exe.getExecutionId(),
                HarnessSubmissionSpec.builder().completionClaim("done").build(),
                HarnessActor.agent("worker-1"));
        gateway.reviewSubmission(sub.getSubmissionId(), ReviewVerdict.APPROVED, "ok", "ok",
                HarnessActor.human("reviewer-1"));
        gateway.completeTask(taskId, sub.getSubmissionId(), owner);
        return gateway.getExecution(exe.getExecutionId());
    }

    private static void markDecisionStatus(final HarnessCommandGateway gateway,
                                           final String decisionId,
                                           final DecisionStatus status) {
        gateway.incrementalStore().inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<Void>() {
            @Override
            public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_DECISION, decisionId);
                DecisionRecord decision = row.decode(DecisionRecord.class);
                decision.setStatus(status);
                decision.setVersion(Math.max(1L, decision.getVersion()) + 1L);
                HarnessEntityRecord updated = HarnessEntityIndex.fromDecision(
                        ctx.getTenantId(), ctx.getHarnessId(), decision);
                updated.setEntityVersion(row.getEntityVersion() + 1L);
                ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                ctx.appendEvent("decision.superseded", HarnessEntityIndex.TYPE_DECISION, decisionId,
                        updated.getEntityVersion(), "human:owner",
                        HarnessSupport.mapOf("status", status.name()), updated.getPayloadJson(), null);
                return null;
            }
        });
    }

    private static String invoke(HarnessManagementToolExecutor tools, String name, String arguments) {
        AgentToolCall call = AgentToolCall.builder()
                .name(name).callId("call-" + name).arguments(arguments).type("function_call").build();
        try {
            AgentToolExecution execution = tools.start(call);
            Assert.assertNotNull("tool execution missing: " + name, execution);
            return execution.await().getOutput();
        } catch (Exception error) {
            throw new AssertionError("tool call failed: " + name, error);
        }
    }

    private static boolean containsDecision(List<DecisionRecord> decisions, String id) {
        for (DecisionRecord decision : decisions) {
            if (decision != null && id.equals(decision.getDecisionId())) {
                return true;
            }
        }
        return false;
    }

    private static long countType(List<DossierSynthesisService.DossierSourceItem> items, String entityType) {
        long count = 0L;
        for (DossierSynthesisService.DossierSourceItem item : items) {
            if (entityType.equals(item.getEntityType())) {
                count++;
            }
        }
        return count;
    }

    private static boolean containsRule(List<HarnessRule> rules, String id) {
        for (HarnessRule rule : rules) {
            if (rule != null && id.equals(rule.getRuleId())) {
                return true;
            }
        }
        return false;
    }
}