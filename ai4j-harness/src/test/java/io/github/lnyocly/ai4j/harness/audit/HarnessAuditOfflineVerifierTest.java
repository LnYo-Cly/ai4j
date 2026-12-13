package io.github.lnyocly.ai4j.harness.audit;

import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SqliteHarnessDataSource;
import io.github.lnyocly.ai4j.harness.SqliteHarnessStoreFactory;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.WitnessRequest;
import io.github.lnyocly.ai4j.harness.WitnessResult;
import io.github.lnyocly.ai4j.harness.WitnessRunSpec;
import io.github.lnyocly.ai4j.harness.WitnessRunner;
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
import java.util.List;

/**
 * Verifies SHA-256 hash-chained event slices, cross-slice manifest continuity,
 * tamper-evident {@link DeliveryCertificateRecord}, and pure offline verification
 * via {@link HarnessOfflineAuditVerifier} across SQLite and FileHarnessStore.
 */
public class HarnessAuditOfflineVerifierTest {

    @Test
    public void sqliteHashChainAndDeliveryCertificateVerifyAndRejectTamperOffline() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-audit-sqlite-");
        try (SqliteHarnessDataSource ds = SqliteHarnessStoreFactory.createDataSource(
                tmp.resolve("harness.db"), tmp.resolve("native-tmp"))) {
            HarnessStore store = SqliteHarnessStoreFactory.open(
                    tmp.resolve("harness.db"), tmp.resolve("native-tmp"), "tenant-audit", "h-audit");
            try {
                runAuditVerificationFlow(store, tmp.resolve("audit-out"));
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    @Test
    public void fileStoreHashChainAndDeliveryCertificateVerifyAndRejectTamperOffline() throws Exception {
        Path tmp = Files.createTempDirectory("ai4j-audit-file-");
        try {
            FileHarnessStore store = new FileHarnessStore(new FileHarnessConfig(tmp.resolve("ledger"), "default"));
            try {
                runAuditVerificationFlow(store, tmp.resolve("audit-out"));
            } finally {
                store.close();
            }
        } finally {
            deleteQuietly(tmp);
        }
    }

    private void runAuditVerificationFlow(HarnessStore store, Path exportDir) throws Exception {
        HarnessActor worker = HarnessActor.agent("agent-impl");
        HarnessActor reviewer = HarnessActor.agent("agent-qa");
        HarnessActor human = HarnessActor.human("owner-alice");

        HarnessContract contract = HarnessContract.builder()
                .requiresApprovedReview(true)
                .requiresIndependentReview(true)
                .requiresContentPinnedConsent(true)
                .requiresCompletionEvidence(true)
                .requiredWitnessGate("unit-tests")
                .build();
        HarnessCommandGateway gateway = new HarnessCommandGateway(store, contract, worker);
        HarnessAuditExporter exporter = new HarnessAuditExporter(gateway);
        HarnessOfflineAuditVerifier verifier = new HarnessOfflineAuditVerifier();

        // Phase 1 events -> Slice 1
        TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                .scopeKey("audit-scope")
                .title("Implement cryptographic audit chain")
                .goal("Produce verifiable hash chain and delivery certificate")
                .build(), human);
        ExecutionRecord exec = gateway.createExecution(HarnessExecutionSpec.builder()
                .taskId(task.getTaskId())
                .scopeKey("audit-scope")
                .build(), worker);
        exec = gateway.claimExecution(exec.getExecutionId(), "worker-1", 60_000L);

        HarnessAuditExporter.AuditExportResult slice1 = exporter.exportSlice(
                exportDir, 0L, 100, null, human);
        Assert.assertNotNull(slice1.getManifest());
        Assert.assertTrue(slice1.getManifest().getEntryCount() >= 2);
        Assert.assertEquals(AuditChainRecord.GENESIS_HASH, slice1.getManifest().getPrevRootHash());

        // Phase 2 events (evidence, submission, witness, independent review, human consent, completion) -> Slice 2
        io.github.lnyocly.ai4j.harness.EvidenceRecord ev = gateway.recordEvidence(HarnessEvidenceSpec.builder()
                .taskId(task.getTaskId())
                .executionId(exec.getExecutionId())
                .scopeKey("audit-scope")
                .kind("test_report")
                .location("target/surefire-reports/audit.txt")
                .summary("All audit tests green")
                .build(), worker);
        gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(exec.getExecutionId())
                .leaseId(exec.getLeaseId())
                .fencingToken(exec.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("Audit implementation complete")
                .build());
        SubmissionRecord submission = gateway.submitTask(task.getTaskId(), exec.getExecutionId(),
                HarnessSubmissionSpec.builder()
                        .completionClaim("Audit chain implemented and tested")
                        .verificationNotes("mvn test passed")
                        .evidenceIds(Collections.singletonList(ev.getEvidenceId()))
                        .deliverables(Collections.singletonList("HarnessOfflineAuditVerifier.java"))
                        .build(), worker);
        // F-04: Historical failed gate run followed by passing witnessRerun MUST resolve allGatesPassed=true!
        gateway.witnessRerun(WitnessRunSpec.builder()
                .gateName("unit-tests")
                .taskId(task.getTaskId())
                .executionId(exec.getExecutionId())
                .submissionId(submission.getSubmissionId())
                .command("mvn test")
                .build(), new WitnessRunner() {
            @Override
            public WitnessResult run(WitnessRequest request) {
                return WitnessResult.builder()
                        .exitCode(1)
                        .passed(false)
                        .output("FAIL: flaky assertion")
                        .summary("unit-tests failed initially")
                        .build();
            }
        }, human);
        gateway.witnessRerun(WitnessRunSpec.builder()
                .gateName("unit-tests")
                .taskId(task.getTaskId())
                .executionId(exec.getExecutionId())
                .submissionId(submission.getSubmissionId())
                .command("mvn test")
                .build(), new WitnessRunner() {
            @Override
            public WitnessResult run(WitnessRequest request) {
                return WitnessResult.builder()
                        .exitCode(0)
                        .passed(true)
                        .output("OK")
                        .summary("unit-tests passed on rerun")
                        .build();
            }
        }, human);
        gateway.submitExecutionReview(ExecutionReviewSpec.builder()
                .submissionId(submission.getSubmissionId())
                .submissionDigest(submission.getSubmissionDigest())
                .verdict(ReviewVerdict.APPROVED)
                .findingsSummary("Clean implementation")
                .rationale("Verified hash chain math")
                .build(), reviewer);
        gateway.reviewConsent(ContentPinnedConsentSpec.builder()
                .submissionId(submission.getSubmissionId())
                .submissionDigest(submission.getSubmissionDigest())
                .approved(true)
                .rationale("Human sign-off verified")
                .build(), human);
        gateway.recordAcceptance(io.github.lnyocly.ai4j.harness.AcceptanceRecord.builder()
                .acceptanceId("acc_audit_1")
                .taskId(task.getTaskId())
                .executionId(exec.getExecutionId())
                .submissionId(submission.getSubmissionId())
                .checkId("audit-acceptance")
                .status(io.github.lnyocly.ai4j.harness.HarnessAcceptanceStatus.PASS)
                .summary("Acceptance checks passed")
                .build(), reviewer);
        TaskRecord completed = gateway.completeTask(task.getTaskId(), submission.getSubmissionId(), human);
        Assert.assertEquals(TaskStatus.DONE, completed.getStatus());

        HarnessAuditExporter.AuditExportResult slice2 = exporter.exportSlice(
                exportDir, slice1.getManifest().getLastSeq(), 500, slice1.getManifest(), human);
        Assert.assertEquals(slice1.getManifest().getRootHash(), slice2.getManifest().getPrevRootHash());
        Assert.assertEquals(slice1.getManifest().getLastChainHash(), slice2.getManifest().getFirstPrevChainHash());

        Path certPath = exportDir.resolve("cert_" + task.getTaskId() + ".json");
        DeliveryCertificateRecord cert = exporter.issueDeliveryCertificate(
                task.getTaskId(), slice2.getManifest(), certPath, human);
        Assert.assertNotNull(cert.getCompletionDigest());
        Assert.assertEquals(slice2.getManifest().getRootHash(), cert.getAuditRootHash());
        Assert.assertTrue(Files.isRegularFile(certPath));

        // 1. Valid multi-slice + certificate offline verification passes
        List<HarnessOfflineAuditVerifier.SliceFiles> validSlices = Arrays.asList(
                new HarnessOfflineAuditVerifier.SliceFiles(slice1.getManifestPath(), slice1.getEntriesPath()),
                new HarnessOfflineAuditVerifier.SliceFiles(slice2.getManifestPath(), slice2.getEntriesPath()));
        HarnessOfflineAuditVerifier.AuditVerificationResult validResult = verifier.verifyBundle(validSlices, certPath);
        Assert.assertTrue("Expected valid offline bundle verification, failures=" + validResult.getFailures(),
                validResult.isValid());
        Assert.assertTrue(validResult.isCertificateVerified());
        Assert.assertEquals(2, validResult.getVerifiedSliceCount());
        Assert.assertEquals(slice1.getManifest().getEntryCount() + slice2.getManifest().getEntryCount(),
                validResult.getVerifiedEntryCount());

        // 2. 1-byte tamper in JSONL entries MUST fail closed
        Path tamperedEntries = exportDir.resolve("tampered-entries.jsonl");
        byte[] raw = Files.readAllBytes(slice2.getEntriesPath());
        byte[] flipped = Arrays.copyOf(raw, raw.length);
        int idx = Math.min(20, flipped.length - 1);
        flipped[idx] = (byte) (flipped[idx] == 'a' ? 'b' : 'a');
        Files.write(tamperedEntries, flipped);
        HarnessOfflineAuditVerifier.AuditVerificationResult tamperedRes = verifier.verifySlices(Arrays.asList(
                new HarnessOfflineAuditVerifier.SliceFiles(slice1.getManifestPath(), slice1.getEntriesPath()),
                new HarnessOfflineAuditVerifier.SliceFiles(slice2.getManifestPath(), tamperedEntries)));
        Assert.assertFalse("1-byte tamper must be rejected", tamperedRes.isValid());
        Assert.assertFalse(tamperedRes.getFailures().isEmpty());

        // 3. Broken prevChainHash link MUST fail closed
        Path brokenChainEntries = exportDir.resolve("broken-chain.jsonl");
        String[] lines = new String(raw, StandardCharsets.UTF_8).split("\n");
        AuditChainRecord firstRec = HarnessJson.fromJson(lines[0], AuditChainRecord.class);
        firstRec.setPrevChainHash("0000000000000000000000000000000000000000000000000000000000000000");
        firstRec.setChainHash(AuditChainRecord.computeChainHash(firstRec));
        lines[0] = HarnessJson.toJson(firstRec);
        StringBuilder rebuilt = new StringBuilder();
        for (String line : lines) {
            if (!line.isEmpty()) {
                rebuilt.append(line).append('\n');
            }
        }
        Files.write(brokenChainEntries, rebuilt.toString().getBytes(StandardCharsets.UTF_8));
        HarnessOfflineAuditVerifier.AuditVerificationResult brokenLinkRes = verifier.verifySlices(Arrays.asList(
                new HarnessOfflineAuditVerifier.SliceFiles(slice1.getManifestPath(), slice1.getEntriesPath()),
                new HarnessOfflineAuditVerifier.SliceFiles(slice2.getManifestPath(), brokenChainEntries)));
        Assert.assertFalse("Broken prevChainHash must be rejected", brokenLinkRes.isValid());

        // 4. Missing actor attribution MUST fail closed
        Path missingActorEntries = exportDir.resolve("missing-actor.jsonl");
        String[] lines2 = new String(raw, StandardCharsets.UTF_8).split("\n");
        AuditChainRecord noActor = HarnessJson.fromJson(lines2[0], AuditChainRecord.class);
        noActor.setActor("");
        noActor.setChainHash(AuditChainRecord.computeChainHash(noActor));
        lines2[0] = HarnessJson.toJson(noActor);
        StringBuilder rebuilt2 = new StringBuilder();
        for (String line : lines2) {
            if (!line.isEmpty()) {
                rebuilt2.append(line).append('\n');
            }
        }
        Files.write(missingActorEntries, rebuilt2.toString().getBytes(StandardCharsets.UTF_8));
        HarnessOfflineAuditVerifier.AuditVerificationResult missingActorRes = verifier.verifySlice(
                slice2.getManifestPath(), missingActorEntries);
        Assert.assertFalse("Missing actor attribution must be rejected", missingActorRes.isValid());

        // 5. Broken cross-slice prevRootHash continuity MUST fail closed
        AuditManifest badPrevRoot = slice2.getManifest().copy();
        badPrevRoot.setPrevRootHash("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff");
        badPrevRoot.setRootHash(badPrevRoot.computeRootHash());
        Path badManifestPath = exportDir.resolve("bad-prev-root.manifest.json");
        Files.write(badManifestPath, HarnessJson.toPrettyJson(badPrevRoot).getBytes(StandardCharsets.UTF_8));
        HarnessOfflineAuditVerifier.AuditVerificationResult badContinuity = verifier.verifySlices(Arrays.asList(
                new HarnessOfflineAuditVerifier.SliceFiles(slice1.getManifestPath(), slice1.getEntriesPath()),
                new HarnessOfflineAuditVerifier.SliceFiles(badManifestPath, slice2.getEntriesPath())));
        Assert.assertFalse("Broken cross-slice prevRootHash must be rejected", badContinuity.isValid());

        // 6. Tampered DeliveryCertificate (1-field tamper) MUST fail closed
        DeliveryCertificateRecord tamperedCert = cert.copy();
        tamperedCert.setSubmissionDigest("deadbeef00000000000000000000000000000000000000000000000000000000");
        HarnessOfflineAuditVerifier.AuditVerificationResult tamperedCertRes =
                verifier.verifyDeliveryCertificate(tamperedCert, slice2.getManifest());
        Assert.assertFalse("Tampered DeliveryCertificate must be rejected", tamperedCertRes.isValid());

        // 7. Certificate bound to wrong manifest rootHash MUST fail closed
        HarnessOfflineAuditVerifier.AuditVerificationResult mismatchedManifestRes =
                verifier.verifyDeliveryCertificate(cert, slice1.getManifest());
        Assert.assertFalse("Certificate bound to mismatched manifest must be rejected",
                mismatchedManifestRes.isValid());

        // 8. F-04 negative check: if a LATER witnessRerun FAILS after an earlier pass, allGatesPassed MUST fail closed
        gateway.witnessRerun(WitnessRunSpec.builder()
                .gateName("unit-tests")
                .taskId(task.getTaskId())
                .executionId(exec.getExecutionId())
                .submissionId(submission.getSubmissionId())
                .command("mvn test")
                .build(), new WitnessRunner() {
            @Override
            public WitnessResult run(WitnessRequest request) {
                return WitnessResult.builder()
                        .exitCode(1)
                        .passed(false)
                        .output("FAIL: regression")
                        .summary("unit-tests regressed on later rerun")
                        .build();
            }
        }, human);
        DeliveryCertificateRecord failedLatestCert = exporter.issueDeliveryCertificate(
                task.getTaskId(), slice2.getManifest(), null, human);
        Assert.assertFalse("Latest failed gate run must produce allGatesPassed=false",
                failedLatestCert.isAllGatesPassed());
        Assert.assertFalse("Offline verifier must reject certificate with allGatesPassed=false",
                verifier.verifyDeliveryCertificate(failedLatestCert, slice2.getManifest()).isValid());

        // 9. F-05: Empty audit slice (entryCount=0 / empty JSONL) with forged lastChainHash MUST fail closed
        Path emptyEntriesPath = exportDir.resolve("empty-forged.jsonl");
        Files.write(emptyEntriesPath, new byte[0]);
        AuditManifest forgedEmptyManifest = AuditManifest.builder()
                .schemaVersion(AuditManifest.SCHEMA_VERSION)
                .sliceId("slice_0_0")
                .harnessId(slice1.getManifest().getHarnessId())
                .tenantId(slice1.getManifest().getTenantId())
                .entriesFileName("empty-forged.jsonl")
                .firstSeq(0L)
                .lastSeq(0L)
                .entryCount(0)
                .prevRootHash(AuditChainRecord.GENESIS_HASH)
                .firstPrevChainHash(AuditChainRecord.GENESIS_HASH)
                .lastChainHash("deadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeef")
                .entriesDigest(HarnessDigests.sha256Hex(new byte[0]))
                .exportedAtEpochMs(System.currentTimeMillis())
                .exportedBy("human:owner-alice")
                .build();
        forgedEmptyManifest.setRootHash(forgedEmptyManifest.computeRootHash());
        Path forgedEmptyManifestPath = exportDir.resolve("empty-forged.manifest.json");
        Files.write(forgedEmptyManifestPath,
                HarnessJson.toPrettyJson(forgedEmptyManifest).getBytes(StandardCharsets.UTF_8));
        HarnessOfflineAuditVerifier.AuditVerificationResult emptyForgedRes = verifier.verifySlice(
                forgedEmptyManifestPath, emptyEntriesPath);
        Assert.assertFalse("Empty slice with forged lastChainHash must return valid=false",
                emptyForgedRes.isValid());
        boolean sawEmptyCode = false;
        for (String failure : emptyForgedRes.getFailures()) {
            if (failure != null && failure.contains(HarnessOfflineAuditVerifier.ERROR_EMPTY_SLICE)) {
                sawEmptyCode = true;
            }
        }
        Assert.assertTrue("Failures must include explicit EMPTY_AUDIT_SLICE code, got: "
                + emptyForgedRes.getFailures(), sawEmptyCode);

        // Even an empty slice whose lastChainHash == GENESIS_HASH MUST be rejected fail-closed
        AuditManifest genesisEmptyManifest = forgedEmptyManifest.toBuilder()
                .lastChainHash(AuditChainRecord.GENESIS_HASH)
                .build();
        genesisEmptyManifest.setRootHash(genesisEmptyManifest.computeRootHash());
        Path genesisEmptyManifestPath = exportDir.resolve("empty-genesis.manifest.json");
        Files.write(genesisEmptyManifestPath,
                HarnessJson.toPrettyJson(genesisEmptyManifest).getBytes(StandardCharsets.UTF_8));
        HarnessOfflineAuditVerifier.AuditVerificationResult emptyGenesisRes = verifier.verifySlice(
                genesisEmptyManifestPath, emptyEntriesPath);
        Assert.assertFalse("Empty slice must never verify as valid=true", emptyGenesisRes.isValid());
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
