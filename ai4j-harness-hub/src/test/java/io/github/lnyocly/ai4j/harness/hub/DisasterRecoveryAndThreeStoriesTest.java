package io.github.lnyocly.ai4j.harness.hub;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.lnyocly.ai4j.HarnessA2aDirectoryService;
import io.github.lnyocly.ai4j.harness.ArtifactAvailabilityScope;
import io.github.lnyocly.ai4j.harness.ArtifactStoreService;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.DistillationOptions;
import io.github.lnyocly.ai4j.harness.DistillationResult;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.EscalationStatus;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HandoffRecord;
import io.github.lnyocly.ai4j.harness.HandoffStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessDistillationService;
import io.github.lnyocly.ai4j.harness.HarnessEscalateSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.LocalHarnessBlobStore;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.ScheduleContext;
import io.github.lnyocly.ai4j.harness.ScheduleHandler;
import io.github.lnyocly.ai4j.harness.ScheduleMode;
import io.github.lnyocly.ai4j.harness.ScheduleRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunRecord;
import io.github.lnyocly.ai4j.harness.ScheduleRunStatus;
import io.github.lnyocly.ai4j.harness.ScheduleSpec;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TypedArtifactRecord;
import io.github.lnyocly.ai4j.harness.VersionedGovernanceSupport;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinRequest;
import io.github.lnyocly.ai4j.harness.fleet.EdgeJoinResponse;
import io.github.lnyocly.ai4j.harness.fleet.ExecutionOutcomeRequest;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;
import io.github.lnyocly.ai4j.harness.fleet.LeaseEpochFencingSupport;
import io.github.lnyocly.ai4j.harness.peer.A2aExpertDirectoryRecords;
import io.github.lnyocly.ai4j.harness.peer.A2aPayloadIntegrityGuard;
import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * End-to-end W17 verification covering:
 * <ul>
 *   <li>{@code T28}: Full JDBC + {@code HarnessBlobStore} backup, isolated empty-DB restore drill,
 *       SHA-256 blob verification, read-back fidelity, and post-restore stale authority fencing.</li>
 *   <li>{@code T29} Story A: Order Slow Query (governed single-agent task without Squad, A2A frozen
 *       sanitized read-only expert analysis with non-monetary quota, v1 -> changes requested -> v2
 *       invalidating v1 consent -> independent review -> owner completion -> knowledge distillation
 *       preview/commit with zero private chat leak).</li>
 *   <li>{@code T29} Story B: Next-Day Handoff (offline local patch, {@code LOCAL_ONLY} warning,
 *       reassignment + stale reconnect {@code EPOCH_FENCED} rejection, artifact share &amp; approval).</li>
 *   <li>{@code T29} Story C: Nightly Patrol (read-only {@code DETECT} while desktop offline,
 *       deduplicated single pending escalation, Channel A approval invalidating Channel B,
 *       next run reverting to read-only, and all-hosts-offline missed run without blind external write).</li>
 * </ul>
 */
public class DisasterRecoveryAndThreeStoriesTest {

    @Test
    public void t28FullBackupAndIsolatedEmptyDbRestoreDrillWithStaleAuthorityFencing() throws Exception {
        Path tempRoot = Files.createTempDirectory("ai4j-w17-t28-");
        HikariDataSource srcDs = openH2(tempRoot.resolve("src-db"), "src-dr");
        HikariDataSource dstDs = openH2(tempRoot.resolve("dst-db"), "dst-dr");
        LocalHarnessBlobStore srcBlobs = new LocalHarnessBlobStore(tempRoot.resolve("src-blobs"));
        LocalHarnessBlobStore dstBlobs = new LocalHarnessBlobStore(tempRoot.resolve("dst-blobs"));
        Path backupDir = tempRoot.resolve("backup-bundle");

        try {
            JdbcHarnessStore srcStore = JdbcHarnessStore.forTenant(srcDs, "pilot-tenant", "hub-dr");
            HarnessCommandGateway srcGw = new HarnessCommandGateway(
                    srcStore, HarnessContract.builder().build(), HarnessActor.owner("owner-alice"));
            srcGw.setBlobStore(srcBlobs);
            ArtifactStoreService srcArtifacts = new ArtifactStoreService(srcGw);
            FleetCenterService srcFleet = new FleetCenterService(srcGw);

            srcGw.claimWriterEpoch("hub-primary", 0L);
            EdgeJoinResponse staleNodeJoin = srcFleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("edge-pre-restore-01")
                    .displayName("Pre-Restore Node")
                    .topology(FleetTopology.FLEET_EDGE)
                    .build());
            long preRestoreEpoch = staleNodeJoin.getNode().getWriterEpochAtJoin();
            Assert.assertTrue(preRestoreEpoch >= 1L);

            srcGw.createWork("work-dr-01", "proj/orders", "Order DR Work", "Verify backup/restore",
                    null, HarnessActor.owner("owner-alice"));
            TaskRecord task = srcGw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-dr-01")
                    .scopeKey("proj/orders")
                    .title("Index orders.created_at")
                    .goal("Eliminate full table scan")
                    .build(), HarnessActor.owner("owner-alice"));
            ExecutionRecord exec = srcGw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-dr-01")
                    .taskId(task.getTaskId())
                    .agentId("agent-zhangsan")
                    .build(), HarnessActor.owner("owner-alice"));
            ExecutionRecord claimed = srcGw.claimExecution(exec.getExecutionId(),
                    "fleet-worker:edge-pre-restore-01", 60_000L);
            long staleLeaseEpoch = claimed.getFencingToken();

            SubmissionRecord sub = srcGw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Index verified on staging")
                            .verificationNotes("Added composite index migration")
                            .build(), HarnessActor.agent("agent-zhangsan"));

            DecisionRecord proposed = srcGw.proposeDecision(HarnessDecisionSpec.builder()
                    .decisionId("dec-dr-01")
                    .scopeKey("proj/orders")
                    .taskId(task.getTaskId())
                    .question("Use CONCURRENTLY for index creation?")
                    .chosenOption("YES_CONCURRENTLY")
                    .rationale("Zero write lock during peak order traffic")
                    .build(), HarnessActor.agent("agent-zhangsan"));
            srcGw.resolveDecision(proposed.getDecisionId(), DecisionStatus.ACCEPTED,
                    "Approved by DBA lead", HarnessActor.owner("owner-alice"));

            byte[] migrationSql = "CREATE INDEX CONCURRENTLY idx_orders_created ON orders(created_at);\n"
                    .getBytes(StandardCharsets.UTF_8);
            TypedArtifactRecord art = srcArtifacts.publishArtifact(ArtifactStoreService.PublishArtifactRequest.builder()
                    .artifactId("art-dr-01")
                    .scopeKey("proj/orders")
                    .taskId(task.getTaskId())
                    .executionId(exec.getExecutionId())
                    .submissionId(sub.getSubmissionId())
                    .name("001_orders_idx.sql")
                    .contentType("text/sql")
                    .availabilityScope(ArtifactAvailabilityScope.CENTER_PUBLISHED)
                    .content(migrationSql)
                    .build(), HarnessActor.agent("agent-zhangsan"));

            // 1. Export versioned backup bundle
            HarnessDisasterRecoveryService dr = new HarnessDisasterRecoveryService();
            HarnessBackupManifest manifest = dr.exportBackup(srcDs, srcBlobs, backupDir);
            Assert.assertEquals(HarnessBackupManifest.SCHEMA_VERSION, manifest.getSchemaVersion());
            Assert.assertEquals(Collections.singletonList("pilot-tenant"), manifest.getTenants());
            Assert.assertEquals(1, manifest.getBlobs().size());
            Assert.assertEquals(art.getSha256(), manifest.getBlobs().get(0).getSha256());
            Assert.assertTrue(manifest.getPreviousAuthorityEpoch() >= preRestoreEpoch);

            // 2. Negative check: corrupted blob payload must fail closed with BLOB_INTEGRITY_MISMATCH
            Path tamperedDir = tempRoot.resolve("backup-tampered");
            copyDirectory(backupDir, tamperedDir);
            Path tamperedBlob = tamperedDir.resolve(manifest.getBlobs().get(0).getRelativeFile());
            Files.write(tamperedBlob, "CORRUPTED_BYTES".getBytes(StandardCharsets.UTF_8));
            HikariDataSource badDs = openH2(tempRoot.resolve("bad-db"), "bad-dr");
            LocalHarnessBlobStore badBlobs = new LocalHarnessBlobStore(tempRoot.resolve("bad-blobs"));
            try {
                dr.restoreIntoEmptyTarget(tamperedDir, badDs, badBlobs);
                Assert.fail("Expected BLOB_INTEGRITY_MISMATCH on tampered backup");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessDisasterRecoveryService.ERROR_BLOB_INTEGRITY_MISMATCH, ex.getErrorCode());
            } finally {
                badDs.close();
                badBlobs.close();
            }

            // 3. Restore into isolated empty target DB + empty target blob store
            HarnessBackupManifest.RestoreReport report = dr.restoreIntoEmptyTarget(backupDir, dstDs, dstBlobs);
            Assert.assertTrue(report.isVerified());
            Assert.assertEquals(1, report.getBlobsRestored());
            Assert.assertEquals(1, report.getBlobsVerified());
            Assert.assertTrue("restoreAuthorityEpoch must strictly exceed previousAuthorityEpoch",
                    report.getRestoreAuthorityEpoch() > report.getPreviousAuthorityEpoch());
            Assert.assertTrue("Pre-restore active node must be fenced", report.getFencedStaleNodes() >= 1);
            Assert.assertEquals(1L, report.getSubmissionsReadable());
            Assert.assertEquals(1L, report.getDecisionsReadable());
            Assert.assertEquals(1L, report.getArtifactsReadable());

            // 4. Negative check: restoring again into non-empty target DB must fail closed
            try {
                dr.restoreIntoEmptyTarget(backupDir, dstDs, dstBlobs);
                Assert.fail("Expected TARGET_DATABASE_NOT_EMPTY when restoring over populated target");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessDisasterRecoveryService.ERROR_TARGET_NOT_EMPTY, ex.getErrorCode());
            }

            // 5. Read back submissions, decisions, and artifact bytes verbatim from restored target
            JdbcHarnessStore dstStore = JdbcHarnessStore.forTenant(dstDs, "pilot-tenant", "hub-dr");
            HarnessCommandGateway dstGw = new HarnessCommandGateway(
                    dstStore, HarnessContract.builder().build(), HarnessActor.owner("owner-alice"));
            dstGw.setBlobStore(dstBlobs);
            ArtifactStoreService dstArtifacts = new ArtifactStoreService(dstGw);
            FleetCenterService dstFleet = new FleetCenterService(dstGw);

            SubmissionRecord restoredSub = dstGw.getSubmission(sub.getSubmissionId());
            Assert.assertNotNull(restoredSub);
            Assert.assertEquals("Index verified on staging", restoredSub.getCompletionClaim());

            List<DecisionRecord> restoredDecisions = dstGw.listDecisionsInScope("proj/orders");
            Assert.assertEquals(1, restoredDecisions.size());
            Assert.assertEquals("YES_CONCURRENTLY", restoredDecisions.get(0).getChosenOption());
            Assert.assertEquals(DecisionStatus.ACCEPTED, restoredDecisions.get(0).getStatus());

            ArtifactStoreService.ArtifactContentResult restoredBlob = dstArtifacts.readArtifactContent("art-dr-01");
            Assert.assertArrayEquals(migrationSql, restoredBlob.getBytes());
            Assert.assertEquals(art.getSha256(), restoredBlob.getSha256());

            // 5b. Event envelope schema_version survives the backup/restore round-trip at rest
            try (Connection conn = dstDs.getConnection();
                 Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT COUNT(*), MIN(schema_version), MAX(schema_version) FROM ai4j_harness_events")) {
                Assert.assertTrue(rs.next());
                Assert.assertTrue("restored ledger must contain events", rs.getLong(1) > 0L);
                Assert.assertEquals("restored events must persist schema_version=2 at rest",
                        2, rs.getInt(2));
                Assert.assertEquals(2, rs.getInt(3));
            }

            // 6. Stale pre-restore epoch and node authority MUST be rejected with EPOCH_FENCED / STALE_AUTHORITY_AFTER_RESTORE
            try {
                dr.verifyPostRestoreWriteAuthority(dstGw, "edge-pre-restore-01", preRestoreEpoch);
                Assert.fail("Expected stale pre-restore epoch rejection");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessDisasterRecoveryService.ERROR_EPOCH_FENCED, ex.getErrorCode());
                Assert.assertTrue(ex.getMessage().contains(HarnessDisasterRecoveryService.ERROR_STALE_AUTHORITY_AFTER_RESTORE));
            }
            try {
                dr.verifyPostRestoreWriteAuthority(dstGw, "edge-pre-restore-01", report.getRestoreAuthorityEpoch());
                Assert.fail("Expected stale pre-restore revoked node rejection");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(HarnessDisasterRecoveryService.ERROR_STALE_AUTHORITY_AFTER_RESTORE, ex.getErrorCode());
            }

            try {
                LeaseEpochFencingSupport.persistOutcomeFenced(dstGw, "edge-pre-restore-01",
                        ExecutionOutcomeRequest.builder()
                                .nodeId("edge-pre-restore-01")
                                .leaseEpoch(staleLeaseEpoch)
                                .sourceEventId("evt-stale-pre-restore-1")
                                .outcome(HarnessExecutionOutcome.builder()
                                        .executionId("exec-dr-01")
                                        .leaseId(claimed.getLeaseId())
                                        .fencingToken(staleLeaseEpoch)
                                        .status(io.github.lnyocly.ai4j.harness.ExecutionStatus.SUCCEEDED)
                                        .outputText("stale write after restore")
                                        .build())
                                .build());
                Assert.fail("Expected stale lease outcome rejection after restore");
            } catch (RuntimeException ex) {
                Assert.assertTrue("Expected EPOCH_FENCED or lease conflict, got: " + ex.getMessage(),
                        ex.getMessage().contains("EPOCH_FENCED")
                                || ex.getMessage().contains("fenced")
                                || ex.getMessage().contains("lease"));
            }

            // 7. Newly re-enrolled post-restore authorized node succeeds!
            EdgeJoinResponse freshNode = dstFleet.edgeJoin(EdgeJoinRequest.builder()
                    .nodeId("edge-post-restore-02")
                    .displayName("Post-Restore Authorized Node")
                    .topology(FleetTopology.FLEET_EDGE)
                    .build());
            Assert.assertEquals(report.getRestoreAuthorityEpoch(), freshNode.getNode().getWriterEpochAtJoin());
            dr.verifyPostRestoreWriteAuthority(dstGw, "edge-post-restore-02", report.getRestoreAuthorityEpoch());

            TaskRecord postRestoreTask = dstGw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-dr-post-02")
                    .scopeKey("proj/orders")
                    .title("Verify post-restore writes")
                    .build(), HarnessActor.owner("owner-alice"));
            Assert.assertEquals("task-dr-post-02", postRestoreTask.getTaskId());
        } finally {
            srcDs.close();
            dstDs.close();
            srcBlobs.close();
            dstBlobs.close();
            deleteRecursively(tempRoot);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void t29StoryAOrderSlowQueryGovernanceA2aReviewAndDistillation() throws Exception {
        Path tempRoot = Files.createTempDirectory("ai4j-w17-story-a-");
        HikariDataSource ds = openH2(tempRoot.resolve("story-a-db"), "story-a");
        LocalHarnessBlobStore blobs = new LocalHarnessBlobStore(tempRoot.resolve("story-a-blobs"));
        try {
            JdbcHarnessStore store = JdbcHarnessStore.forTenant(ds, "pilot-orders", "hub-story-a");
            HarnessContract contract = HarnessContract.builder()
                    .requiresIndependentReview(true)
                    .requiresContentPinnedConsent(true)
                    .requiresCompletionEvidence(false)
                    .build();
            HarnessCommandGateway gw = new HarnessCommandGateway(store, contract, HarnessActor.owner("owner-pm"));
            gw.setBlobStore(blobs);

            HarnessActor zhangSan = HarnessActor.agent("zhangsan");
            HarnessActor wangWu = HarnessActor.human("wangwu");
            HarnessActor ownerPm = HarnessActor.owner("owner-pm");

            // 1. Zhang San creates governed task WITHOUT Squad
            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-slow-query-01")
                    .scopeKey("proj/orders")
                    .title("Fix order history slow query P99 > 2.4s")
                    .goal("Add covering index without table lock")
                    .build(), zhangSan);
            Assert.assertEquals(TaskStatus.PLANNED, task.getStatus());
            Assert.assertNull("Single-agent task must not require a Squad", task.getMetadata().get("squadId"));

            // 2. A2A frozen sanitized payload expert analysis (no DB write, non-monetary quota counted)
            HarnessA2aDirectoryService a2a = new HarnessA2aDirectoryService();
            AuthPrincipal dbaLiSi = AuthPrincipal.builder()
                    .tenantId("pilot-orders").principalId("lisi").displayName("DBA Li Si")
                    .roles(Collections.singletonList(TenantRole.MEMBER)).build();
            AuthPrincipal callerZhangSan = AuthPrincipal.builder()
                    .tenantId("pilot-orders").principalId("zhangsan").displayName("Zhang San")
                    .roles(Collections.singletonList(TenantRole.MEMBER)).build();

            Map<String, Object> badSvc = new LinkedHashMap<String, Object>();
            badSvc.put("name", "Unsafe DBA");
            badSvc.put("executionHost", "dba-workstation-01");
            badSvc.put("allowedTools", Arrays.asList("explain_plan", "sql_write"));
            try {
                a2a.publishService(dbaLiSi, badSvc);
                Assert.fail("Write tool must be forbidden in single-expert read-only A2A");
            } catch (HarnessA2aDirectoryService.A2aDirectoryException ex) {
                Assert.assertEquals(A2aPayloadIntegrityGuard.ERROR_CAPABILITY_FORBIDDEN, ex.getErrorCode());
            }

            Map<String, Object> svcReq = new LinkedHashMap<String, Object>();
            svcReq.put("name", "SQL Explain Plan Expert");
            svcReq.put("executionHost", "dba-workstation-01");
            svcReq.put("shareMode", "REMOTE_A2A_INVOCATION");
            svcReq.put("allowedTools", Collections.singletonList("explain_plan"));
            A2aExpertDirectoryRecords.ServiceRecord dbaSvc = a2a.publishService(dbaLiSi, svcReq);

            Map<String, Object> grantReq = new LinkedHashMap<String, Object>();
            grantReq.put("granteePrincipalId", "zhangsan");
            grantReq.put("dailyCallLimit", Integer.valueOf(3));
            grantReq.put("maxConcurrency", Integer.valueOf(1));
            grantReq.put("allowedTools", Collections.singletonList("explain_plan"));
            Map<String, Object> grant = a2a.createGrant(dbaLiSi, dbaSvc.getServiceId(), grantReq);
            String grantId = String.valueOf(grant.get("grantId"));

            String sanitizedSql = "EXPLAIN SELECT id, status FROM orders WHERE user_id = $1 ORDER BY created_at DESC LIMIT 20;";
            String frozenDigest = A2aPayloadIntegrityGuard.formatDigest(sanitizedSql.getBytes(StandardCharsets.UTF_8));
            Map<String, Object> invReq = new LinkedHashMap<String, Object>();
            invReq.put("serviceId", dbaSvc.getServiceId());
            invReq.put("grantId", grantId);
            invReq.put("frozenPayload", sanitizedSql);
            invReq.put("payloadDigest", frozenDigest);
            invReq.put("requestedTools", Collections.singletonList("explain_plan"));
            Map<String, Object> invocation = a2a.createInvocation(callerZhangSan, "idem-slow-query-1", invReq);
            Map<String, Object> invObj = (Map<String, Object>) invocation.get("invocation");
            String invId = String.valueOf(invObj.get("invocationId"));
            Assert.assertEquals(1, ((Number) invocation.get("dailyCallsUsed")).intValue());
            a2a.completeInvocation(dbaLiSi, invId, "Seq Scan on orders -> add (user_id, created_at DESC) index");

            List<Map<String, Object>> grantsAfter = a2a.listGrants(dbaLiSi, dbaSvc.getServiceId());
            Assert.assertEquals(1, ((Number) grantsAfter.get(0).get("dailyCallsUsed")).intValue());

            // 3. Submit v1 -> independent reviewer Wang Wu requests changes
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-sq-01")
                    .taskId(task.getTaskId())
                    .agentId("zhangsan")
                    .build(), zhangSan);
            ExecutionRecord claimedExec = gw.claimExecution(exec.getExecutionId(), "worker-zhangsan", 60_000L);
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimedExec.getExecutionId())
                    .leaseId(claimedExec.getLeaseId())
                    .fencingToken(claimedExec.getFencingToken())
                    .status(io.github.lnyocly.ai4j.harness.ExecutionStatus.SUCCEEDED)
                    .outputText("Covering index migration validated")
                    .build());
            SubmissionRecord v1 = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Partial index draft")
                            .verificationNotes("v1: CREATE INDEX idx_orders_user ON orders(user_id)")
                            .build(), zhangSan);
            Assert.assertEquals(1, v1.effectiveSubmissionVersion());

            try {
                gw.submitExecutionReview(ExecutionReviewSpec.builder()
                        .submissionId(v1.getSubmissionId())
                        .verdict(ReviewVerdict.APPROVED)
                        .rationale("LGTM myself")
                        .build(), zhangSan);
                Assert.fail("Self-review must be rejected");
            } catch (HarnessValidationException ex) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, ex.getErrorCode());
            }

            ExecutionReviewRecord reqChanges = gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(v1.getSubmissionId())
                    .verdict(ReviewVerdict.CHANGES_REQUESTED)
                    .findingsSummary("Missing created_at DESC and CONCURRENTLY")
                    .findings(Collections.singletonList(ReviewFinding.builder()
                            .findingId("f-sq-1")
                            .severity(ReviewFinding.Severity.ERROR)
                            .summary("Add CONCURRENTLY + created_at DESC")
                            .build()))
                    .build(), wangWu);
            Assert.assertEquals(ReviewVerdict.CHANGES_REQUESTED, reqChanges.getVerdict());

            // 4. Submit v2 -> v1 consent invalidated -> Wang Wu approves v2 -> authorized owner completes
            SubmissionRecord v2 = gw.submitTask(task.getTaskId(), exec.getExecutionId(),
                    HarnessSubmissionSpec.builder()
                            .completionClaim("P99 reduced from 2400ms to 18ms")
                            .verificationNotes("v2: CREATE INDEX CONCURRENTLY idx_orders_user_created ON orders(user_id, created_at DESC)")
                            .build(), zhangSan);
            Assert.assertEquals(2, v2.effectiveSubmissionVersion());

            try {
                gw.reviewConsent(ContentPinnedConsentSpec.builder()
                        .submissionId(v1.getSubmissionId())
                        .submissionDigest(HarnessDigests.computeSubmissionDigest(v1))
                        .approved(true)
                        .rationale("stale v1 consent")
                        .build(), ownerPm);
                Assert.fail("Consent against superseded v1 must be rejected");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION, ex.getErrorCode());
            }

            ExecutionReviewRecord v2Approval = gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(v2.getSubmissionId())
                    .expectedSubmissionVersion(Integer.valueOf(2))
                    .verdict(ReviewVerdict.APPROVED)
                    .rationale("Verified CONCURRENTLY and P99 improvement")
                    .build(), wangWu);
            Assert.assertEquals(ReviewVerdict.APPROVED, v2Approval.getVerdict());

            ContentPinnedConsentRecord consent = gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(v2.getSubmissionId())
                    .expectedSubmissionVersion(Integer.valueOf(2))
                    .submissionDigest(HarnessDigests.computeSubmissionDigest(v2))
                    .approved(true)
                    .rationale("Owner approves production rollout")
                    .build(), ownerPm);
            Assert.assertTrue(consent.isApproved());

            TaskRecord completed = gw.completeTask(task.getTaskId(), v2.getSubmissionId(), ownerPm);
            Assert.assertEquals(TaskStatus.DONE, completed.getStatus());

            // 5. Knowledge distillation preview -> commit (zero private chat leak!)
            gw.recordFact(HarnessFactSpec.builder()
                    .factId("fact-private-chat-01")
                    .scopeKey("private:zhangsan-scratch")
                    .statement("PRIVATE_CHAT_SECRET: my personal lunch order & draft rant")
                    .source("private-chat")
                    .build(), zhangSan);

            HarnessDistillationService distiller = new HarnessDistillationService(store);
            DistillationResult preview = distiller.distill(DistillationOptions.builder()
                    .scopeKey("proj/orders")
                    .dryRun(true)
                    .build());
            Assert.assertTrue(preview.isDryRun());
            Assert.assertTrue("Preview should identify completed task for distillation",
                    preview.getDistilledTasks() >= 1 || preview.getScannedTasks() >= 1);

            DistillationResult committed = distiller.distill(DistillationOptions.builder()
                    .scopeKey("proj/orders")
                    .dryRun(false)
                    .build());
            Assert.assertFalse(committed.isDryRun());
            Assert.assertTrue(committed.getDistilledTasks() >= 1);
            Assert.assertFalse(committed.getCreatedFactIds().isEmpty());

            for (String factId : committed.getCreatedFactIds()) {
                FactRecord distilled = gw.getState().getFacts().get(factId);
                Assert.assertNotNull(distilled);
                Assert.assertEquals(HarnessDistillationService.SOURCE_DISTILLATION_WATERMARK, distilled.getSource());
                Assert.assertFalse("Private chat must never leak into distilled project knowledge",
                        distilled.getStatement().contains("PRIVATE_CHAT_SECRET"));
            }
        } finally {
            ds.close();
            blobs.close();
            deleteRecursively(tempRoot);
        }
    }

    @Test
    public void t29StoryBNextDayHandoffLocalOnlyAndStaleEpochFencing() throws Exception {
        Path tempRoot = Files.createTempDirectory("ai4j-w17-story-b-");
        HikariDataSource ds = openH2(tempRoot.resolve("story-b-db"), "story-b");
        LocalHarnessBlobStore blobs = new LocalHarnessBlobStore(tempRoot.resolve("story-b-blobs"));
        try {
            JdbcHarnessStore store = JdbcHarnessStore.forTenant(ds, "pilot-orders", "hub-story-b");
            HarnessContract contract = HarnessContract.builder()
                    .requiresIndependentReview(true)
                    .requiresContentPinnedConsent(true)
                    .requiresCompletionEvidence(false)
                    .build();
            HarnessCommandGateway gw = new HarnessCommandGateway(store, contract, HarnessActor.owner("owner-pm"));
            gw.setBlobStore(blobs);
            ArtifactStoreService artifacts = new ArtifactStoreService(gw);

            HarnessActor ownerPm = HarnessActor.owner("owner-pm");
            HarnessActor zhangSan = HarnessActor.agent("zhangsan");
            HarnessActor zhaoLiu = HarnessActor.agent("zhaoliu");
            HarnessActor wangWu = HarnessActor.human("wangwu");

            TaskRecord task = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-handoff-01")
                    .scopeKey("proj/orders")
                    .title("Refactor refund retry backoff")
                    .build(), ownerPm);
            ExecutionRecord exec = gw.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-handoff-01")
                    .taskId(task.getTaskId())
                    .agentId("zhangsan")
                    .build(), ownerPm);
            ExecutionRecord zhangLease = gw.claimExecution(exec.getExecutionId(), "worker-zhangsan", 60_000L);
            long staleEpoch = zhangLease.getFencingToken();

            // Zhang San registers a LOCAL_ONLY patch before going offline
            TypedArtifactRecord localPatch = artifacts.publishArtifact(ArtifactStoreService.PublishArtifactRequest.builder()
                    .artifactId("art-local-patch-01")
                    .scopeKey("proj/orders")
                    .taskId(task.getTaskId())
                    .executionId(exec.getExecutionId())
                    .name("refund-backoff.patch")
                    .availabilityScope(ArtifactAvailabilityScope.LOCAL_ONLY)
                    .build(), zhangSan);
            Assert.assertEquals(ArtifactAvailabilityScope.LOCAL_ONLY, localPatch.getAvailabilityScope());

            // Next day: Zhang San offline -> owner exports handoff & reassigns to Zhao Liu
            HandoffRecord exported = gw.exportHandoff(exec.getExecutionId(), "node-zhaoliu", "gpt-5",
                    "Zhang San offline; next-day handoff to Zhao Liu", 3_600_000L, ownerPm);
            Assert.assertEquals(HandoffStatus.EXPORTED, exported.getStatus());

            HandoffRecord claimed = gw.claimHandoff(exported.getHandoffId(),
                    "node-zhaoliu", "worker-zhaoliu", 60_000L, zhaoLiu);
            Assert.assertEquals(HandoffStatus.CLAIMED, claimed.getStatus());
            Assert.assertEquals("node-zhaoliu", claimed.getClaimedByNodeId());

            // Zhao Liu sees handoff summary & LOCAL_ONLY warning when attempting to fetch patch
            HandoffRecord readBackHandoff = gw.getHandoff(exported.getHandoffId());
            Assert.assertTrue(readBackHandoff.getReason().contains("next-day handoff"));
            try {
                artifacts.readArtifactContent(localPatch.getArtifactId());
                Assert.fail("LOCAL_ONLY artifact read must fail with ARTIFACT_LOCAL_ONLY");
            } catch (HarnessConflictException ex) {
                Assert.assertEquals(VersionedGovernanceSupport.ERROR_ARTIFACT_LOCAL_ONLY, ex.getErrorCode());
            }

            // Zhang San reconnects with stale pre-handoff lease epoch -> strictly rejected EPOCH_FENCED!
            try {
                LeaseEpochFencingSupport.persistOutcomeFenced(gw, "node-zhangsan",
                        ExecutionOutcomeRequest.builder()
                                .nodeId("node-zhangsan")
                                .leaseEpoch(staleEpoch)
                                .sourceEventId("evt-zhangsan-late-submit")
                                .outcome(HarnessExecutionOutcome.builder()
                                        .executionId(exec.getExecutionId())
                                        .leaseId(zhangLease.getLeaseId())
                                        .fencingToken(staleEpoch)
                                        .status(io.github.lnyocly.ai4j.harness.ExecutionStatus.SUCCEEDED)
                                        .outputText("Late submission from reconnected Zhang San")
                                        .build())
                                .build());
                Assert.fail("Stale pre-handoff execution write must be rejected with EPOCH_FENCED");
            } catch (LeaseEpochFencingSupport.LeaseEpochFencedException ex) {
                Assert.assertEquals("EPOCH_FENCED", ex.getArchivedRecord().getErrorCode());
                Assert.assertTrue(ex.getArchivedRecord().isLocalWorkPreserved());
            }

            // Zhang San shares the patch cleanly as CENTER_PUBLISHED artifact
            byte[] patchBytes = "diff --git a/RefundRetry.java b/RefundRetry.java\n+backoffMs = 500;\n"
                    .getBytes(StandardCharsets.UTF_8);
            TypedArtifactRecord sharedPatch = artifacts.publishArtifact(ArtifactStoreService.PublishArtifactRequest.builder()
                    .artifactId("art-shared-patch-02")
                    .scopeKey("proj/orders")
                    .taskId(task.getTaskId())
                    .name("refund-backoff-shared.patch")
                    .contentType("text/x-diff")
                    .availabilityScope(ArtifactAvailabilityScope.CENTER_PUBLISHED)
                    .content(patchBytes)
                    .build(), zhangSan);

            // Zhao Liu downloads patch verbatim, verifies, completes execution, and submits
            Assert.assertArrayEquals(patchBytes, artifacts.readArtifactContent(sharedPatch.getArtifactId()).getBytes());
            ExecutionRecord zhaoExec = gw.getExecution(claimed.getExecutionId());
            gw.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(zhaoExec.getExecutionId())
                    .leaseId(zhaoExec.getLeaseId())
                    .fencingToken(zhaoExec.getFencingToken())
                    .status(io.github.lnyocly.ai4j.harness.ExecutionStatus.SUCCEEDED)
                    .outputText("Applied shared patch and verified unit tests")
                    .build());
            SubmissionRecord sub = gw.submitTask(task.getTaskId(), claimed.getExecutionId(),
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Refund retry backoff verified")
                            .verificationNotes("Applied shared patch and verified unit tests")
                            .build(), zhaoLiu);

            // Independent reviewer Wang Wu approves -> owner consents & completes
            ExecutionReviewRecord review = gw.submitExecutionReview(ExecutionReviewSpec.builder()
                    .submissionId(sub.getSubmissionId())
                    .verdict(ReviewVerdict.APPROVED)
                    .rationale("Clean handoff verification")
                    .build(), wangWu);
            Assert.assertEquals(ReviewVerdict.APPROVED, review.getVerdict());

            gw.reviewConsent(ContentPinnedConsentSpec.builder()
                    .submissionId(sub.getSubmissionId())
                    .submissionDigest(HarnessDigests.computeSubmissionDigest(sub))
                    .approved(true)
                    .rationale("Owner approves handoff completion")
                    .build(), ownerPm);
            TaskRecord done = gw.completeTask(task.getTaskId(), sub.getSubmissionId(), ownerPm);
            Assert.assertEquals(TaskStatus.DONE, done.getStatus());
        } finally {
            ds.close();
            blobs.close();
            deleteRecursively(tempRoot);
        }
    }

    @Test
    public void t29StoryCNightlyPatrolReadOnlyEscalationDedupAndAllHostsOffline() throws Exception {
        Path tempRoot = Files.createTempDirectory("ai4j-w17-story-c-");
        HikariDataSource ds = openH2(tempRoot.resolve("story-c-db"), "story-c");
        try {
            JdbcHarnessStore store = JdbcHarnessStore.forTenant(ds, "pilot-ops", "hub-story-c");
            HarnessCommandGateway gw = new HarnessCommandGateway(
                    store, HarnessContract.builder().build(), HarnessActor.owner("ops-owner"));
            HarnessActor patrolNode = HarnessActor.worker("fleet-node:headless-patrol-01");
            HarnessActor channelA = HarnessActor.human("ops-oncall-channel-a");
            HarnessActor channelB = HarnessActor.human("ops-oncall-channel-b");

            TaskRecord patrolTask = gw.createTask(HarnessTaskSpec.builder()
                    .taskId("task-patrol-orders")
                    .scopeKey("proj/orders")
                    .title("Nightly read-only patrol")
                    .build(), HarnessActor.owner("ops-owner"));

            // 1. Register nightly read-only (DETECT) schedule
            ScheduleRecord schedule = gw.createSchedule(ScheduleSpec.builder()
                    .scheduleId("sched-nightly-patrol")
                    .scopeKey("proj/orders")
                    .name("Nightly Order Patrol")
                    .mode(ScheduleMode.DETECT)
                    .cronExpression("0 2 * * *")
                    .targetNodeId("headless-patrol-01")
                    .enabled(true)
                    .build(), HarnessActor.owner("ops-owner"));
            Assert.assertEquals(ScheduleMode.DETECT, schedule.getMode());

            // 2. Desktop offline while headless node runs tick 1 -> failure emits 1 deduplicated escalation
            final AtomicInteger externalWriteCount = new AtomicInteger(0);
            final AtomicInteger tick1HandlerRuns = new AtomicInteger(0);
            final String[] escalationIdHolder = new String[1];
            final java.util.function.BiConsumer<ScheduleContext, Boolean> patrolWriteSink =
                    new java.util.function.BiConsumer<ScheduleContext, Boolean>() {
                        @Override
                        public void accept(ScheduleContext ctx, Boolean approvedWrite) {
                            if (Boolean.TRUE.equals(approvedWrite) && ctx.getMode() == ScheduleMode.REMEDIATE) {
                                externalWriteCount.incrementAndGet();
                            }
                        }
                    };
            ScheduleHandler detectHandler = new ScheduleHandler() {
                @Override
                public String run(ScheduleContext context) {
                    tick1HandlerRuns.incrementAndGet();
                    Assert.assertEquals("Nightly patrol must execute read-only DETECT mode",
                            ScheduleMode.DETECT, context.getMode());
                    patrolWriteSink.accept(context, Boolean.FALSE);
                    EscalationRecord esc = gw.escalate(HarnessEscalateSpec.builder()
                            .escalationId("esc-patrol-20261213")
                            .taskId(patrolTask.getTaskId())
                            .question("Order dead-letter queue > 500; approve single-shot remediation?")
                            .options(Arrays.asList("APPROVE_ONCE", "DISMISS"))
                            .build(), patrolNode);
                    escalationIdHolder[0] = esc.getEscalationId();
                    return "DETECTED_ANOMALY:dlq=542";
                }
            };

            ScheduleRunRecord tick1 = gw.triggerSchedule(schedule.getScheduleId(),
                    "2026-12-13T02:00Z", "headless-patrol-01", detectHandler, patrolNode);
            Assert.assertEquals(ScheduleRunStatus.COMPLETED, tick1.getStatus());

            // Duplicate trigger for same tick key must deduplicate without re-running handler or adding escalations
            ScheduleRunRecord tick1Dup = gw.triggerSchedule(schedule.getScheduleId(),
                    "2026-12-13T02:00Z", "headless-patrol-01", detectHandler, patrolNode);
            Assert.assertEquals(tick1.getScheduleRunId(), tick1Dup.getScheduleRunId());
            Assert.assertEquals(1, tick1HandlerRuns.get());
            Assert.assertEquals(0, externalWriteCount.get());
            Assert.assertEquals(1, gw.getState().getEscalations().size());
            Assert.assertEquals(EscalationStatus.OPEN,
                    gw.getState().getEscalations().get(escalationIdHolder[0]).getStatus());

            // 3. Approved once on Channel A invalidates Channel B and authorizes exactly 1 write-capable remediation
            EscalationRecord answeredA = gw.answerEscalation(escalationIdHolder[0],
                    "Approved single-shot replay via Feishu Channel A", "APPROVE_ONCE",
                    "On-call verified DLQ backlog", channelA);
            Assert.assertEquals(EscalationStatus.ANSWERED, answeredA.getStatus());

            ScheduleRecord oneShotWriteSchedule = gw.createSchedule(ScheduleSpec.builder()
                    .scheduleId("sched-patrol-oneshot-write")
                    .scopeKey("proj/orders")
                    .name("One-Shot Approved DLQ Replay")
                    .mode(ScheduleMode.REMEDIATE)
                    .cronExpression("0 2 * * *")
                    .targetNodeId("headless-patrol-01")
                    .enabled(true)
                    .build(), HarnessActor.owner("ops-owner"));
            ScheduleRunRecord approvedWriteRun = gw.triggerSchedule(oneShotWriteSchedule.getScheduleId(),
                    "2026-12-13T02:05Z", "headless-patrol-01", new ScheduleHandler() {
                        @Override
                        public String run(ScheduleContext context) {
                            Assert.assertEquals(ScheduleMode.REMEDIATE, context.getMode());
                            patrolWriteSink.accept(context, Boolean.TRUE);
                            return "REMEDIATED:dlq_replayed=542";
                        }
                    }, patrolNode);
            Assert.assertEquals(ScheduleRunStatus.COMPLETED, approvedWriteRun.getStatus());
            Assert.assertEquals("Single-shot approved remediation must record exactly 1 external write",
                    1, externalWriteCount.get());

            try {
                gw.answerEscalation(escalationIdHolder[0],
                        "Late duplicate click via DingTalk Channel B", "APPROVE_ONCE",
                        "Duplicate channel B click", channelB);
                Assert.fail("Channel B approval after Channel A must be rejected");
            } catch (RuntimeException ex) {
                Assert.assertTrue("Expected already-answered/conflict error on Channel B, got: " + ex.getMessage(),
                        ex instanceof HarnessConflictException || ex instanceof HarnessValidationException);
            }
            Assert.assertEquals("Rejected Channel B approval must not trigger any additional write",
                    1, externalWriteCount.get());

            // 4. Next nightly run (tick 2) reverts to read-only DETECT mode (0 additional writes)
            ScheduleRunRecord tick2 = gw.triggerSchedule(schedule.getScheduleId(),
                    "2026-12-14T02:00Z", "headless-patrol-01", new ScheduleHandler() {
                        @Override
                        public String run(ScheduleContext context) {
                            Assert.assertEquals(ScheduleMode.DETECT, context.getMode());
                            patrolWriteSink.accept(context, Boolean.FALSE);
                            return "HEALTHY:dlq=0";
                        }
                    }, patrolNode);
            Assert.assertEquals(ScheduleRunStatus.COMPLETED, tick2.getStatus());
            Assert.assertEquals(ScheduleMode.DETECT,
                    gw.getState().getSchedules().get(schedule.getScheduleId()).getMode());
            Assert.assertEquals("Next read-only DETECT run must not increment external writes",
                    1, externalWriteCount.get());

            // 5. All hosts offline on tick 3 -> records missed/failed run with ZERO blind duplicate external writes
            int writesBeforeOffline = externalWriteCount.get();
            ScheduleRunRecord tick3Offline = gw.triggerSchedule(schedule.getScheduleId(),
                    "2026-12-15T02:00Z", "offline-watchdog", new ScheduleHandler() {
                        @Override
                        public String run(ScheduleContext context) {
                            throw new IllegalStateException("MISSED_RUN: ALL_HOSTS_OFFLINE");
                        }
                    }, HarnessActor.system("patrol-scheduler"));
            Assert.assertEquals(ScheduleRunStatus.FAILED, tick3Offline.getStatus());
            Assert.assertTrue(tick3Offline.getError().contains("ALL_HOSTS_OFFLINE"));
            Assert.assertEquals("All-hosts-offline must perform zero blind duplicate external writes",
                    writesBeforeOffline, externalWriteCount.get());
        } finally {
            ds.close();
            deleteRecursively(tempRoot);
        }
    }

    private static HikariDataSource openH2(Path dir, String poolName) throws IOException {
        Files.createDirectories(dir);
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName(poolName);
        cfg.setJdbcUrl(HarnessHubDataSourceConfiguration.buildDefaultH2JdbcUrl(dir));
        cfg.setDriverClassName("org.h2.Driver");
        cfg.setUsername("sa");
        cfg.setPassword("");
        cfg.setMaximumPoolSize(4);
        return new HikariDataSource(cfg);
    }

    private static void copyDirectory(Path src, Path dst) throws IOException {
        try (Stream<Path> walk = Files.walk(src)) {
            walk.forEach(p -> {
                try {
                    Path rel = src.relativize(p);
                    Path target = dst.resolve(rel);
                    if (Files.isDirectory(p)) {
                        Files.createDirectories(target);
                    } else {
                        Files.createDirectories(target.getParent());
                        Files.copy(p, target);
                    }
                } catch (IOException ex) {
                    throw new IllegalStateException(ex);
                }
            });
        }
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort cleanup.
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }
}
