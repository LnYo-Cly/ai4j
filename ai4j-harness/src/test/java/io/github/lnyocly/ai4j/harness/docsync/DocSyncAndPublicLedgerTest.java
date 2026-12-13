package io.github.lnyocly.ai4j.harness.docsync;

import io.github.lnyocly.ai4j.harness.DecisionClaim;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessRule;
import io.github.lnyocly.ai4j.harness.HarnessRuleSpec;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.RuleKind;
import io.github.lnyocly.ai4j.harness.SqliteHarnessStoreFactory;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.WorkStatus;
import io.github.lnyocly.ai4j.harness.audit.DeliveryCertificateRecord;
import io.github.lnyocly.ai4j.harness.audit.HarnessAuditExporter;
import io.github.lnyocly.ai4j.harness.runtime.HostingCredentialRef;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeInstanceRecord;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeInstanceRegistryService;
import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
 * Verifies bidirectional Markdown {@link DocSyncService} (frontmatter protection vs
 * free prose edit + 3-way conflict resolution), {@link PublicLedgerSyncService}
 * (strict per-ID whitelist, fail-closed secret/local-path sanitization, idempotent
 * clone-import into fresh SQLite), and {@link DocSyncGuard} (echo-loop suppression,
 * debounce window, and {@code .git/index.lock} pause) on SQLite and {@link FileHarnessStore}.
 */
public class DocSyncAndPublicLedgerTest {

    @Test
    public void docSyncPublicLedgerAndGuardWorkOnSqlite() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-docsync-sqlite-");
        try {
            HarnessStore store = SqliteHarnessStoreFactory.open(
                    tmp.resolve("source.db"), tmp.resolve("native-tmp"), "tenant-doc", "h-doc");
            try {
                runDocSyncAndPublicLedgerFlow(store, tmp);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    @Test
    public void docSyncPublicLedgerAndGuardWorkOnFileStore() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-docsync-file-");
        try {
            FileHarnessStore store = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("ledger"), "default"));
            try {
                runDocSyncAndPublicLedgerFlow(store, tmp);
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    @Test
    public void publicLedgerExportAndReimportPreservesLocalPathScopeKey() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-public-local-scope-");
        try {
            HarnessStore store = SqliteHarnessStoreFactory.open(
                    tmp.resolve("local.db"), tmp.resolve("native-tmp"), "tenant-local", "h-local");
            try {
                HarnessActor human = HarnessActor.human("human-editor");
                HarnessContract contract = HarnessContract.builder()
                        .requiresApprovedReview(false)
                        .requiresCompletionEvidence(false)
                        .build();
                HarnessCommandGateway gateway = new HarnessCommandGateway(store, contract, human);
                String localScope = fakeLocalWorkspaceScope();

                WorkRecord work = gateway.createWork("work_local_scope", localScope,
                        "Local Workspace Plan", "Initial local workspace goal.", null, human);
                DecisionRecord decision = gateway.proposeDecision(HarnessDecisionSpec.builder()
                        .decisionId("dec_local_scope")
                        .scopeKey(localScope)
                        .question("Should re-import preserve local scope keys?")
                        .chosenOption("Preserve live workspace scopeKey")
                        .rationale("Initial local decision rationale.")
                        .build(), human);
                gateway.resolveDecision(decision.getDecisionId(), DecisionStatus.ACCEPTED,
                        "Initial local decision rationale.", human);
                HarnessRule rule = gateway.promoteLesson(decision.getDecisionId(), HarnessRuleSpec.builder()
                        .kind(RuleKind.REQUIRE_APPROVAL_FOR_TOOL)
                        .payload("publish_release")
                        .build(), human);
                FactRecord fact = gateway.recordFact(HarnessFactSpec.builder()
                        .factId("fact_local_scope")
                        .scopeKey(localScope)
                        .source("audit")
                        .statement("Initial local fact statement.")
                        .build(), human);

                Path publicDir = tmp.resolve(".harness-public");
                PublicLedgerSyncService publicSync = new PublicLedgerSyncService(gateway, new DocSyncGuard());

                // PUBLIC_EXPORT_STRICT_REJECT must succeed on a normal workspace whose scopeKey is a local absolute path!
                PublicLedgerSyncService.PublicExportResult exported = publicSync.exportToPublicDir(
                        publicDir, localScope, PublicLedgerSyncService.PublicSyncMode.PUBLIC_EXPORT_STRICT_REJECT);
                Assert.assertFalse(exported.isPausedByGitLock());
                Assert.assertEquals(4, exported.getExportedCount());
                Assert.assertEquals(0, exported.getRedactedCount());

                Path workFile = publicDir.resolve("works/"
                        + PublicLedgerSanitizer.prefixedFileStem("work_", work.getWorkId()) + "/summary.md");
                Path decFile = publicDir.resolve("decisions/"
                        + PublicLedgerSanitizer.prefixedFileStem("dec_", decision.getDecisionId()) + ".md");
                Path ruleFile = publicDir.resolve("rules/"
                        + PublicLedgerSanitizer.prefixedFileStem("rule_", rule.getRuleId()) + ".md");
                Path factFile = publicDir.resolve("facts/"
                        + PublicLedgerSanitizer.prefixedFileStem("fact_", fact.getFactId()) + ".md");

                // Machine-local absolute scope_key must be omitted (never leaked raw and never poisoned with [REDACTED_LOCAL_PATH])
                for (Path exportedFile : Arrays.asList(workFile, decFile, ruleFile, factFile)) {
                    String text = readUtf8(exportedFile);
                    Assert.assertFalse("Must not leak raw local path: " + exportedFile, text.contains(localScope));
                    Assert.assertFalse("Must not emit [REDACTED_LOCAL_PATH] as scope_key: " + exportedFile,
                            text.contains(PublicLedgerSanitizer.REDACTED_PATH));
                }

                // Re-import into the same store MUST be idempotent and MUST NOT overwrite local scopeKey
                PublicLedgerSyncService.PublicImportResult reimport =
                        publicSync.importIntoStore(publicDir, human);
                Assert.assertEquals(0, reimport.getImportedCount());
                Assert.assertEquals(0, reimport.getUpdatedCount());
                Assert.assertEquals(4, reimport.getUnchangedCount());

                Assert.assertEquals(localScope, gateway.getWork(work.getWorkId()).getScopeKey());
                Assert.assertEquals(localScope, loadDecision(gateway, decision.getDecisionId()).getScopeKey());
                Assert.assertEquals(localScope, loadRule(gateway, rule.getRuleId()).getScopeKey());
                Assert.assertEquals(localScope, loadFact(gateway, fact.getFactId()).getScopeKey());

                // Update exported files' title/body while scope_key stays omitted -> updates apply AND preserve local scopeKey
                writeUtf8(workFile, readUtf8(workFile)
                        .replace("title: Local Workspace Plan", "title: Local Workspace Plan v2")
                        .replace("Initial local workspace goal.", "Updated local workspace goal v2."));
                writeUtf8(decFile, readUtf8(decFile)
                        .replace("Initial local decision rationale.", "Updated local decision rationale v2."));
                writeUtf8(ruleFile, readUtf8(ruleFile)
                        .replace("publish_release", "publish_release_v2"));
                writeUtf8(factFile, readUtf8(factFile)
                        .replace("Initial local fact statement.", "Updated local fact statement v2."));

                PublicLedgerSyncService.PublicImportResult updatedImport =
                        publicSync.importIntoStore(publicDir, human);
                Assert.assertEquals(0, updatedImport.getImportedCount());
                Assert.assertEquals(4, updatedImport.getUpdatedCount());
                Assert.assertEquals(0, updatedImport.getUnchangedCount());

                WorkRecord updatedWork = gateway.getWork(work.getWorkId());
                Assert.assertEquals("Local Workspace Plan v2", updatedWork.getTitle());
                Assert.assertEquals("Updated local workspace goal v2.", updatedWork.getGoal());
                Assert.assertEquals(localScope, updatedWork.getScopeKey());

                DecisionRecord updatedDecision = loadDecision(gateway, decision.getDecisionId());
                Assert.assertEquals("Updated local decision rationale v2.", updatedDecision.getRationale());
                Assert.assertEquals(localScope, updatedDecision.getScopeKey());

                HarnessRule updatedRule = loadRule(gateway, rule.getRuleId());
                Assert.assertEquals("publish_release_v2", updatedRule.getPayload());
                Assert.assertEquals(localScope, updatedRule.getScopeKey());

                FactRecord updatedFact = loadFact(gateway, fact.getFactId());
                Assert.assertEquals("Updated local fact statement v2.", updatedFact.getStatement());
                Assert.assertEquals(localScope, updatedFact.getScopeKey());

                Assert.assertEquals(localScope, gateway.incrementalStore()
                        .getEntity(HarnessEntityIndex.TYPE_WORK, work.getWorkId()).getScopeKey());
                Assert.assertEquals(localScope, gateway.incrementalStore()
                        .getEntity(HarnessEntityIndex.TYPE_DECISION, decision.getDecisionId()).getScopeKey());
                Assert.assertEquals(localScope, gateway.incrementalStore()
                        .getEntity(HarnessEntityIndex.TYPE_RULE, rule.getRuleId()).getScopeKey());
                Assert.assertEquals(localScope, gateway.incrementalStore()
                        .getEntity(HarnessEntityIndex.TYPE_FACT, fact.getFactId()).getScopeKey());

                // Re-importing again after update MUST once again be idempotent
                PublicLedgerSyncService.PublicImportResult postUpdateReimport =
                        publicSync.importIntoStore(publicDir, human);
                Assert.assertEquals(0, postUpdateReimport.getImportedCount());
                Assert.assertEquals(0, postUpdateReimport.getUpdatedCount());
                Assert.assertEquals(4, postUpdateReimport.getUnchangedCount());

                // Fresh workspace import MUST NEVER poison records with literal "[REDACTED_LOCAL_PATH]"
                // (verify both omitted scope_key AND legacy files with literal scope_key: [REDACTED_LOCAL_PATH])
                writeUtf8(factFile, readUtf8(factFile).replace(
                        "entity_id: " + fact.getFactId() + "\n",
                        "entity_id: " + fact.getFactId() + "\nscope_key: " + PublicLedgerSanitizer.REDACTED_PATH + "\n"));

                HarnessStore freshGlobalStore = SqliteHarnessStoreFactory.open(
                        tmp.resolve("fresh-global.db"), tmp.resolve("native-tmp-fg"), "tenant-fg", "h-fg");
                try {
                    HarnessCommandGateway freshGlobalGw = new HarnessCommandGateway(freshGlobalStore, contract, human);
                    PublicLedgerSyncService.PublicImportResult freshGlobalImport =
                            new PublicLedgerSyncService(freshGlobalGw, new DocSyncGuard()).importIntoStore(publicDir, human);
                    Assert.assertEquals(4, freshGlobalImport.getImportedCount());
                    Assert.assertNull(freshGlobalGw.getWork(work.getWorkId()).getScopeKey());
                    Assert.assertNull(loadDecision(freshGlobalGw, decision.getDecisionId()).getScopeKey());
                    Assert.assertNull(loadRule(freshGlobalGw, rule.getRuleId()).getScopeKey());
                    Assert.assertNull(loadFact(freshGlobalGw, fact.getFactId()).getScopeKey());
                    Assert.assertNull(freshGlobalGw.incrementalStore()
                            .getEntity(HarnessEntityIndex.TYPE_FACT, fact.getFactId()).getScopeKey());
                } finally {
                    freshGlobalStore.close();
                }

                // Fresh workspace import with explicit targetScopeKey binds omitted/redacted records to target workspace
                String targetWorkspaceScope = "D:/Projects/target-workspace";
                HarnessStore freshScopedStore = SqliteHarnessStoreFactory.open(
                        tmp.resolve("fresh-scoped.db"), tmp.resolve("native-tmp-fs"), "tenant-fs", "h-fs");
                try {
                    HarnessCommandGateway freshScopedGw = new HarnessCommandGateway(freshScopedStore, contract, human);
                    PublicLedgerSyncService.PublicImportResult freshScopedImport =
                            new PublicLedgerSyncService(freshScopedGw, new DocSyncGuard())
                                    .importIntoStore(publicDir, human, targetWorkspaceScope);
                    Assert.assertEquals(4, freshScopedImport.getImportedCount());
                    Assert.assertEquals(targetWorkspaceScope, freshScopedGw.getWork(work.getWorkId()).getScopeKey());
                    Assert.assertEquals(targetWorkspaceScope, loadDecision(freshScopedGw, decision.getDecisionId()).getScopeKey());
                    Assert.assertEquals(targetWorkspaceScope, loadRule(freshScopedGw, rule.getRuleId()).getScopeKey());
                    Assert.assertEquals(targetWorkspaceScope, loadFact(freshScopedGw, fact.getFactId()).getScopeKey());
                    Assert.assertEquals(1, freshScopedGw.listFactsInScope(targetWorkspaceScope).size());
                    Assert.assertEquals(1, freshScopedGw.listDecisionsInScope(targetWorkspaceScope).size());
                } finally {
                    freshScopedStore.close();
                }
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    private void runDocSyncAndPublicLedgerFlow(HarnessStore store, Path tmp) throws Exception {
        HarnessActor human = HarnessActor.human("human-editor");
        HarnessActor agent = HarnessActor.agent("agent-worker");
        HarnessContract contract = HarnessContract.builder()
                .requiresApprovedReview(false)
                .requiresCompletionEvidence(false)
                .build();
        HarnessCommandGateway gateway = new HarnessCommandGateway(store, contract, human);

        WorkRecord work = gateway.createWork("work_oss", "doc-scope",
                "Open Source Release", "Initial public roadmap summary", null, human);
        DecisionRecord decision = gateway.proposeDecision(HarnessDecisionSpec.builder()
                .decisionId("dec_arch_01")
                .scopeKey("doc-scope")
                .question("How should public git sync work?")
                .chosenOption("Per-ID whitelisted files")
                .rationale("Initial architectural rationale for per-ID public files.")
                .build(), human);
        gateway.resolveDecision(decision.getDecisionId(), DecisionStatus.ACCEPTED,
                "Initial architectural rationale for per-ID public files.", human);
        HarnessRule rule = gateway.promoteLesson(decision.getDecisionId(), HarnessRuleSpec.builder()
                .kind(RuleKind.REQUIRE_APPROVAL_FOR_TOOL)
                .payload("deploy_release")
                .build(), human);
        FactRecord fact = gateway.recordFact(HarnessFactSpec.builder()
                .factId("fact_env_01")
                .scopeKey("doc-scope")
                .source("audit")
                .statement("Verified build under local path " + fakeWindowsUserPath()
                        + " using token " + fakeOpenAiSecret() + " and /Users/alice/private/repo")
                .build(), human);

        // Also create private runtime entities that MUST NEVER leak to public export
        TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                .scopeKey("doc-scope")
                .workId(work.getWorkId())
                .title("Private execution task")
                .build(), human);
        ExecutionRecord exec = gateway.createExecution(HarnessExecutionSpec.builder()
                .taskId(task.getTaskId())
                .scopeKey("doc-scope")
                .build(), agent);
        exec = gateway.claimExecution(exec.getExecutionId(), "w-priv", 60_000L);
        gateway.recordEvidence(HarnessEvidenceSpec.builder()
                .taskId(task.getTaskId())
                .executionId(exec.getExecutionId())
                .scopeKey("doc-scope")
                .kind("log")
                .location("target/private.log")
                .summary("done")
                .build(), agent);
        gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(exec.getExecutionId())
                .leaseId(exec.getLeaseId())
                .fencingToken(exec.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("done")
                .build());
        SubmissionRecord sub = gateway.submitTask(task.getTaskId(), exec.getExecutionId(),
                HarnessSubmissionSpec.builder().completionClaim("done").build(), agent);
        gateway.completeTask(task.getTaskId(), sub.getSubmissionId(), human);
        gateway.escalate(task.getTaskId(), exec.getExecutionId(),
                "Private escalation", Collections.singletonList("ok"), "ok", "private", human.getId(), agent);
        new RuntimeInstanceRegistryService(gateway).registerInstance(RuntimeInstanceRecord.builder()
                .instanceId("rti-private-1")
                .scopeKey("doc-scope")
                .runtimeKind("codex-cli")
                .hostingCredential(HostingCredentialRef.builder()
                        .provider("openai")
                        .alias("private-key-alias")
                        .envVarName("OPENAI_API_KEY")
                        .build())
                .build(), human);

        HarnessAuditExporter auditExporter = new HarnessAuditExporter(gateway);
        HarnessAuditExporter.AuditExportResult slice = auditExporter.exportSlice(
                tmp.resolve("audit-slices"), 0L, 500, null, human);
        DeliveryCertificateRecord cert = auditExporter.issueDeliveryCertificate(
                task.getTaskId(), slice.getManifest(), null, human);

        // ---- 1. Bidirectional DocSyncService + Refresh-Region-Policy ----
        Path docsRoot = tmp.resolve("derived-docs");
        DocSyncGuard guard = new DocSyncGuard(400L, 5_000L);
        DocSyncService docSync = new DocSyncService(gateway, guard);

        DocSyncModels.DocMaterializeResult mat = docSync.docMaterialize(docsRoot, "doc-scope", human);
        Assert.assertFalse(mat.isPausedByGitLock());
        Assert.assertTrue(mat.getMaterializedCount() >= 4);

        Path decisionFile = docsRoot.resolve("decisions/dec_arch_01.md");
        Assert.assertTrue(Files.isRegularFile(decisionFile));
        String originalDecisionMd = readUtf8(decisionFile);

        // Guardrail #6: immediate echo-loop suppression via contentSha256
        Assert.assertTrue("Materialized file write must suppress watcher echo",
                guard.shouldSuppressEcho(decisionFile, originalDecisionMd));
        Assert.assertFalse("Edited content must NOT be suppressed as echo",
                guard.shouldSuppressEcho(decisionFile, originalDecisionMd + "\nEdited line"));

        // Guardrail #6: debounce window
        Assert.assertFalse(guard.shouldDebounce(decisionFile, 1_000L));
        Assert.assertTrue("Rapid second event inside 400ms window must debounce",
                guard.shouldDebounce(decisionFile, 1_200L));
        Assert.assertFalse(guard.isDebounceElapsed(decisionFile, 1_400L));
        Assert.assertTrue("Event after 400ms quiet window must proceed",
                guard.isDebounceElapsed(decisionFile, 1_700L));

        // Free prose edit -> dryRun + submit pushes cleanly into canonical DecisionRecord
        String editedProse = originalDecisionMd.replace(
                "Initial architectural rationale for per-ID public files.",
                "Updated prose rationale edited freely in IDE.");
        writeUtf8(decisionFile, editedProse);
        DocSyncModels.DocSyncPlan plan = docSync.docSyncDryRun(docsRoot, "doc-scope");
        Assert.assertEquals(1, plan.getPushCount());

        DocSyncModels.DocSyncResult pushRes = docSync.docSyncSubmit(docsRoot, "doc-scope", human);
        Assert.assertTrue(pushRes.isClean());
        Assert.assertEquals(1, pushRes.getPushedToCenterCount());
        Assert.assertEquals("Updated prose rationale edited freely in IDE.",
                loadDecision(gateway, decision.getDecisionId()).getRationale());

        // Machine-managed YAML frontmatter edit -> REJECTED by refresh-region-policy!
        String currentMd = readUtf8(decisionFile);
        String tamperedFm = currentMd.replace("status: ACCEPTED", "status: REJECTED");
        writeUtf8(decisionFile, tamperedFm);
        DocSyncModels.DocSyncResult fmRes = docSync.docSyncSubmit(docsRoot, "doc-scope", human);
        Assert.assertFalse(fmRes.isClean());
        Assert.assertEquals(1, fmRes.getFrontmatterViolationCount());
        Assert.assertEquals(DecisionStatus.ACCEPTED, loadDecision(gateway, decision.getDecisionId()).getStatus());

        // Discard local restores authoritative center frontmatter & body
        String decisionDocId = "doc_DECISION_" + decision.getDecisionId();
        DocSyncModels.DocConflictResolutionResult discarded =
                docSync.docConflictDiscardLocal(docsRoot, decisionDocId, human);
        Assert.assertEquals(DocSyncRecord.Status.CLEAN, discarded.getResultingStatus());
        Assert.assertTrue(readUtf8(decisionFile).contains("status: ACCEPTED"));

        // 3-way conflict: diverge BOTH local Markdown prose AND canonical center WorkRecord
        Path workFile = docsRoot.resolve("works/work_oss/summary.md");
        String workMd = readUtf8(workFile);
        writeUtf8(workFile, workMd.replace("Initial public roadmap summary", "Local editor work goal"));
        gateway.incrementalStore().inWriteTransaction(ctx -> {
            WorkRecord w = ctx.getEntityAs("WORK", work.getWorkId(), WorkRecord.class);
            WorkRecord updated = w.toBuilder().goal("Center updated work goal").version(w.getVersion() + 1L).build();
            ctx.updateEntityOptimistic(
                    io.github.lnyocly.ai4j.harness.HarnessEntityIndex.fromWork(
                            ctx.getTenantId(), ctx.getHarnessId(), updated),
                    w.getVersion());
            return null;
        });

        DocSyncModels.DocSyncResult conflictRes = docSync.docSyncSubmit(docsRoot, "doc-scope", human);
        Assert.assertFalse(conflictRes.isClean());
        Assert.assertEquals(1, conflictRes.getConflictCount());

        // Resolve via docConflictResolve (merged prose)
        String workDocId = "doc_WORK_" + work.getWorkId();
        DocSyncModels.DocConflictResolutionResult resolved = docSync.docConflictResolve(
                docsRoot, workDocId, "Merged roadmap goal combining local and center.", human);
        Assert.assertEquals(DocSyncRecord.Status.CLEAN, resolved.getResultingStatus());
        Assert.assertEquals("Merged roadmap goal combining local and center.",
                gateway.getWork(work.getWorkId()).getGoal());

        // Also verify docConflictOverwriteCenter (keeps center frontmatter, applies local prose)
        String latestWorkMd = readUtf8(workFile);
        writeUtf8(workFile, latestWorkMd.replace("Merged roadmap goal combining local and center.",
                "Local wins prose override."));
        DocSyncModels.DocConflictResolutionResult overwritten =
                docSync.docConflictOverwriteCenter(docsRoot, workDocId, human);
        Assert.assertEquals(DocSyncRecord.Status.CLEAN, overwritten.getResultingStatus());
        Assert.assertEquals("Local wins prose override.", gateway.getWork(work.getWorkId()).getGoal());

        // F-03: Center-side frontmatter-only change (e.g. Task status/title update) MUST be detected as CENTER_MODIFIED (NOT CLEAN) and refresh frontmatter
        TaskRecord fmTask = gateway.createTask(HarnessTaskSpec.builder()
                .scopeKey("doc-scope")
                .workId(work.getWorkId())
                .title("Initial task title")
                .goal("Initial task prose body")
                .build(), human);
        docSync.docMaterialize(docsRoot, "doc-scope", human);
        Path fmTaskFile = docsRoot.resolve("tasks/" + PublicLedgerSanitizer.prefixedFileStem("task_", fmTask.getTaskId()) + ".md");
        Assert.assertTrue(Files.isRegularFile(fmTaskFile));
        Assert.assertTrue(readUtf8(fmTaskFile).contains("status: PLANNED"));

        gateway.incrementalStore().inWriteTransaction(ctx -> {
            TaskRecord cur = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, fmTask.getTaskId(), TaskRecord.class);
            TaskRecord updated = cur.toBuilder()
                    .status(TaskStatus.IN_REVIEW)
                    .title("Center updated task title")
                    .version(cur.getVersion() + 1L)
                    .build();
            ctx.updateEntityOptimistic(
                    HarnessEntityIndex.fromTask(ctx.getTenantId(), ctx.getHarnessId(), updated),
                    cur.getVersion());
            return null;
        });

        DocSyncModels.DocStatusReport fmStatus = docSync.docStatus(docsRoot, "doc-scope");
        Assert.assertTrue("Center frontmatter change must increment centerModifiedCount",
                fmStatus.getCenterModifiedCount() >= 1);
        DocSyncModels.DocStatusEntry fmEntry = findStatusEntry(fmStatus, fmTask.getTaskId());
        Assert.assertNotNull(fmEntry);
        Assert.assertEquals("Center status/title change must report CENTER_MODIFIED, not CLEAN",
                DocSyncRecord.Status.CENTER_MODIFIED, fmEntry.getStatus());

        DocSyncModels.DocSyncResult fmPullRes = docSync.docSyncSubmit(docsRoot, "doc-scope", human);
        Assert.assertTrue(fmPullRes.isClean());
        Assert.assertEquals(1, fmPullRes.getPulledToLocalCount());
        String refreshedTaskMd = readUtf8(fmTaskFile);
        Assert.assertTrue("Refreshed frontmatter must show IN_REVIEW", refreshedTaskMd.contains("status: IN_REVIEW"));
        Assert.assertTrue("Refreshed frontmatter must show updated title",
                refreshedTaskMd.contains("title: Center updated task title"));
        Assert.assertTrue("Authored prose must be preserved", refreshedTaskMd.contains("Initial task prose body"));
        Assert.assertEquals(DocSyncRecord.Status.CLEAN,
                findStatusEntry(docSync.docStatus(docsRoot, "doc-scope"), fmTask.getTaskId()).getStatus());

        // F-03 disjoint Refresh-Region Policy: center updates frontmatter ONLY while local edits prose ONLY -> clean push + frontmatter refresh without clobbering prose
        gateway.incrementalStore().inWriteTransaction(ctx -> {
            TaskRecord cur = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, fmTask.getTaskId(), TaskRecord.class);
            TaskRecord updated = cur.toBuilder()
                    .title("Center title while local edited prose")
                    .version(cur.getVersion() + 1L)
                    .build();
            ctx.updateEntityOptimistic(
                    HarnessEntityIndex.fromTask(ctx.getTenantId(), ctx.getHarnessId(), updated),
                    cur.getVersion());
            return null;
        });
        writeUtf8(fmTaskFile, refreshedTaskMd.replace("Initial task prose body", "Local authored prose preserved cleanly"));
        DocSyncModels.DocSyncResult disjointRes = docSync.docSyncSubmit(docsRoot, "doc-scope", human);
        Assert.assertTrue("Disjoint center frontmatter + local prose edits must not conflict", disjointRes.isClean());
        Assert.assertEquals(1, disjointRes.getPushedToCenterCount());
        String mergedTaskMd = readUtf8(fmTaskFile);
        Assert.assertTrue(mergedTaskMd.contains("title: Center title while local edited prose"));
        Assert.assertTrue(mergedTaskMd.contains("Local authored prose preserved cleanly"));
        TaskRecord centerTaskAfterMerge = gateway.getTask(fmTask.getTaskId());
        Assert.assertEquals("Center title while local edited prose", centerTaskAfterMerge.getTitle());
        Assert.assertEquals("Local authored prose preserved cleanly", centerTaskAfterMerge.getPlan());

        // ---- 2. .git/index.lock pause & resume (Guardrail #6) ----
        Path gitDir = docsRoot.resolve(".git");
        Files.createDirectories(gitDir);
        Path indexLock = gitDir.resolve("index.lock");
        writeUtf8(indexLock, "locked");
        Assert.assertTrue(guard.isGitLocked(docsRoot));
        Assert.assertTrue(docSync.docMaterialize(docsRoot, "doc-scope", human).isPausedByGitLock());
        Assert.assertTrue(docSync.docSyncSubmit(docsRoot, "doc-scope", human).isPausedByGitLock());
        Files.deleteIfExists(indexLock);
        Assert.assertFalse(guard.isGitLocked(docsRoot));
        Assert.assertFalse(docSync.docStatus(docsRoot, "doc-scope").isGitLocked());

        // ---- 3. Open-Source Public-Safe Per-ID Export & Idempotent Fresh SQLite Import ----
        Path publicDir = tmp.resolve("public-repo");
        PublicLedgerSyncService publicSync = new PublicLedgerSyncService(gateway, new DocSyncGuard());

        // Strict-reject mode MUST fail closed on dirty secret/local path in fact
        try {
            publicSync.exportToPublicDir(publicDir, "doc-scope",
                    PublicLedgerSyncService.PublicSyncMode.PUBLIC_EXPORT_STRICT_REJECT);
            Assert.fail("PUBLIC_EXPORT_STRICT_REJECT must reject secrets and local paths");
        } catch (IllegalArgumentException expected) {
            // Expected fail-closed rejection
        }

        // .git/index.lock pauses public export cleanly
        Files.createDirectories(publicDir.resolve(".git"));
        Path publicLock = publicDir.resolve(".git/index.lock");
        writeUtf8(publicLock, "git-commit-in-progress");
        Assert.assertTrue(publicSync.exportToPublicDir(publicDir, "doc-scope",
                PublicLedgerSyncService.PublicSyncMode.PUBLIC_EXPORT_REDACT).isPausedByGitLock());
        Files.deleteIfExists(publicLock);

        // Redact mode exports ONLY strictly whitelisted per-ID files and strips secrets/paths
        PublicLedgerSyncService.PublicExportResult exported = publicSync.exportToPublicDir(
                publicDir, "doc-scope", PublicLedgerSyncService.PublicSyncMode.PUBLIC_EXPORT_REDACT);
        Assert.assertFalse(exported.isPausedByGitLock());
        Assert.assertEquals(5, exported.getExportedCount());
        Assert.assertTrue(exported.getRedactedCount() >= 1);

        List<String> exportedFiles = exported.getExportedFiles();
        for (String rel : exportedFiles) {
            Assert.assertTrue("Exported file must obey strict whitelist: " + rel,
                    PublicLedgerSanitizer.isWhitelistedPublicPath(rel));
            String content = readUtf8(publicDir.resolve(rel));
            Assert.assertTrue("Zero residual secrets/local paths may exist in " + rel,
                    PublicLedgerSanitizer.detectViolations(content).isEmpty());
        }
        String exportedFact = readUtf8(publicDir.resolve("facts/fact_env_01.md"));
        Assert.assertTrue(exportedFact.contains(PublicLedgerSanitizer.REDACTED_SECRET));
        Assert.assertTrue(exportedFact.contains(PublicLedgerSanitizer.REDACTED_PATH));
        Assert.assertFalse(Files.exists(publicDir.resolve("tasks")));
        Assert.assertFalse(Files.exists(publicDir.resolve("leases")));
        Assert.assertFalse(Files.exists(publicDir.resolve("escalations")));
        Assert.assertFalse(Files.exists(publicDir.resolve("runtime")));

        // Idempotent clone-import into a brand-new fresh embedded SQLite DB!
        HarnessStore freshSqlite = SqliteHarnessStoreFactory.open(
                tmp.resolve("fresh-clone.db"), tmp.resolve("native-tmp-clone"), "tenant-clone", "h-clone");
        try {
            HarnessCommandGateway freshGw = new HarnessCommandGateway(freshSqlite, contract, human);
            PublicLedgerSyncService freshImportSync = new PublicLedgerSyncService(freshGw, new DocSyncGuard());

            // Also drop an unrecognized non-whitelisted file to ensure import ignores it cleanly
            writeUtf8(publicDir.resolve("README.md"), "# Public Ledger\n");

            PublicLedgerSyncService.PublicImportResult firstImport =
                    freshImportSync.importIntoStore(publicDir, human);
            Assert.assertFalse(firstImport.isPausedByGitLock());
            Assert.assertEquals(5, firstImport.getImportedCount());
            Assert.assertEquals(0, firstImport.getUpdatedCount());
            Assert.assertEquals(1, firstImport.getSkippedNonWhitelistedCount());

            Assert.assertNotNull(loadDecision(freshGw, decision.getDecisionId()));
            Assert.assertNotNull(freshGw.getWork(work.getWorkId()));
            Assert.assertEquals("Local wins prose override.", freshGw.getWork(work.getWorkId()).getGoal());
            Assert.assertNotNull(freshGw.incrementalStore().getEntity("RULE", rule.getRuleId()));
            Assert.assertNotNull(freshGw.incrementalStore().getEntity("FACT", fact.getFactId()));
            Assert.assertNotNull(freshGw.incrementalStore().getEntity(
                    "DELIVERY_CERTIFICATE", cert.getCertificateId()));

            // Second import on the exact same directory MUST be 100% idempotent (0 inserts, 0 updates)!
            PublicLedgerSyncService.PublicImportResult secondImport =
                    freshImportSync.importIntoStore(publicDir, human);
            Assert.assertEquals(0, secondImport.getImportedCount());
            Assert.assertEquals(0, secondImport.getUpdatedCount());
            Assert.assertEquals(5, secondImport.getUnchangedCount());

            // F-02: Importing an UPDATED public Work, Decision, and Fact MUST preserve non-public local fields (taskIds, claims, evidenceIds, metadata)!
            freshGw.incrementalStore().inWriteTransaction(ctx -> {
                WorkRecord localWork = ctx.getEntityAs(HarnessEntityIndex.TYPE_WORK, work.getWorkId(), WorkRecord.class);
                Map<String, Object> localWorkMeta = new LinkedHashMap<String, Object>();
                localWorkMeta.put("localOwnerTeam", "platform-core");
                WorkRecord enrichedWork = localWork.toBuilder()
                        .taskIds(Arrays.asList("task_local_1", "task_local_2"))
                        .metadata(localWorkMeta)
                        .build();
                ctx.upsertEntity(HarnessEntityIndex.fromWork(ctx.getTenantId(), ctx.getHarnessId(), enrichedWork));

                DecisionRecord localDec = ctx.getEntityAs(
                        HarnessEntityIndex.TYPE_DECISION, decision.getDecisionId(), DecisionRecord.class);
                DecisionClaim localClaim = DecisionClaim.builder()
                        .claimId("claim_local_1")
                        .statement("Per-ID files avoid merge conflicts")
                        .falsifiableBy("Concurrent PR merge benchmark")
                        .verificationMetric("0 merge conflicts")
                        .build();
                DecisionRecord enrichedDec = localDec.toBuilder()
                        .taskId("task_local_1")
                        .rejected(Collections.singletonList("Single monolithic ledger file"))
                        .claims(Collections.singletonList(localClaim))
                        .factIds(Collections.singletonList("fact_local_ref"))
                        .evidenceIds(Arrays.asList("ev_local_1", "ev_local_2"))
                        .build();
                ctx.upsertEntity(HarnessEntityIndex.fromDecision(ctx.getTenantId(), ctx.getHarnessId(), enrichedDec));

                FactRecord localFact = ctx.getEntityAs(
                        HarnessEntityIndex.TYPE_FACT, fact.getFactId(), FactRecord.class);
                FactRecord enrichedFact = localFact.toBuilder()
                        .taskId("task_local_1")
                        .evidenceIds(Collections.singletonList("ev_fact_local_1"))
                        .build();
                ctx.upsertEntity(HarnessEntityIndex.fromFact(ctx.getTenantId(), ctx.getHarnessId(), enrichedFact));
                return null;
            });

            Path pubWorkFile = publicDir.resolve("works/work_oss/summary.md");
            writeUtf8(pubWorkFile, readUtf8(pubWorkFile)
                    .replace("title: Open Source Release", "title: Open Source Release v2")
                    .replace("Local wins prose override.", "Updated public roadmap goal v2."));
            Path pubDecFile = publicDir.resolve("decisions/dec_arch_01.md");
            writeUtf8(pubDecFile, readUtf8(pubDecFile)
                    .replace("Updated prose rationale edited freely in IDE.", "Updated public rationale v2."));
            Path pubFactFile = publicDir.resolve("facts/fact_env_01.md");
            writeUtf8(pubFactFile, readUtf8(pubFactFile) + "\nAdditional public observation.\n");

            PublicLedgerSyncService.PublicImportResult updatedImport =
                    freshImportSync.importIntoStore(publicDir, human);
            Assert.assertEquals(0, updatedImport.getImportedCount());
            Assert.assertEquals(3, updatedImport.getUpdatedCount());
            Assert.assertEquals(2, updatedImport.getUnchangedCount());

            WorkRecord mergedWork = freshGw.getWork(work.getWorkId());
            Assert.assertEquals("Open Source Release v2", mergedWork.getTitle());
            Assert.assertEquals("Updated public roadmap goal v2.", mergedWork.getGoal());
            Assert.assertEquals("Local WorkRecord.taskIds must be preserved on UPDATED import",
                    Arrays.asList("task_local_1", "task_local_2"), mergedWork.getTaskIds());
            Assert.assertEquals("platform-core", mergedWork.getMetadata().get("localOwnerTeam"));

            DecisionRecord mergedDec = loadDecision(freshGw, decision.getDecisionId());
            Assert.assertEquals("Updated public rationale v2.", mergedDec.getRationale());
            Assert.assertEquals("task_local_1", mergedDec.getTaskId());
            Assert.assertEquals("Local DecisionRecord.claims must be preserved on UPDATED import",
                    1, mergedDec.getClaims().size());
            Assert.assertEquals("claim_local_1", mergedDec.getClaims().get(0).getClaimId());
            Assert.assertEquals("Local DecisionRecord.evidenceIds must be preserved on UPDATED import",
                    Arrays.asList("ev_local_1", "ev_local_2"), mergedDec.getEvidenceIds());
            Assert.assertEquals(Collections.singletonList("fact_local_ref"), mergedDec.getFactIds());
            Assert.assertEquals(Collections.singletonList("Single monolithic ledger file"), mergedDec.getRejected());

            FactRecord mergedFact = freshGw.incrementalStore()
                    .getEntity(HarnessEntityIndex.TYPE_FACT, fact.getFactId())
                    .decode(FactRecord.class);
            Assert.assertTrue(mergedFact.getStatement().contains("Additional public observation."));
            Assert.assertEquals("task_local_1", mergedFact.getTaskId());
            Assert.assertEquals("Local FactRecord.evidenceIds must be preserved on UPDATED import",
                    Collections.singletonList("ev_fact_local_1"), mergedFact.getEvidenceIds());
        } finally {
            freshSqlite.close();
        }
    }

    private static DocSyncModels.DocStatusEntry findStatusEntry(DocSyncModels.DocStatusReport report, String entityId) {
        if (report == null || report.getEntries() == null) {
            return null;
        }
        for (DocSyncModels.DocStatusEntry entry : report.getEntries()) {
            if (entityId.equals(entry.getEntityId())) {
                return entry;
            }
        }
        return null;
    }

    private static DecisionRecord loadDecision(HarnessCommandGateway gateway, String decisionId) {
        io.github.lnyocly.ai4j.harness.HarnessEntityRecord row =
                gateway.incrementalStore().getEntity("DECISION", decisionId);
        return row == null ? null : row.decode(DecisionRecord.class);
    }

    private static HarnessRule loadRule(HarnessCommandGateway gateway, String ruleId) {
        io.github.lnyocly.ai4j.harness.HarnessEntityRecord row =
                gateway.incrementalStore().getEntity(HarnessEntityIndex.TYPE_RULE, ruleId);
        return row == null ? null : row.decode(HarnessRule.class);
    }

    private static FactRecord loadFact(HarnessCommandGateway gateway, String factId) {
        io.github.lnyocly.ai4j.harness.HarnessEntityRecord row =
                gateway.incrementalStore().getEntity(HarnessEntityIndex.TYPE_FACT, factId);
        return row == null ? null : row.decode(FactRecord.class);
    }

    private static String fakeOpenAiSecret() {
        return "sk-" + "proj-" + "TestKeyValue0123456789ABCDEFGH";
    }

    private static String fakeWindowsUserPath() {
        return "C:" + "\\Users\\" + "devuser\\" + "workspace\\secret.env";
    }

    private static String fakeLocalWorkspaceScope() {
        return "C:/" + "Users/" + "demo/workspace/repo";
    }

    private static String readUtf8(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static void writeUtf8(Path path, String content) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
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
