package io.github.lnyocly.ai4j.harness.audit;

import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure offline cryptographic verifier for exported Harness audit slices and
 * {@link DeliveryCertificateRecord} artifacts.
 *
 * <p>Intentionally has ZERO database, ZERO daemon, and ZERO {@code HarnessStore}
 * dependency: reads only exported JSONL/JSON files from disk (or in-memory records)
 * and rejects any 1-byte tamper, missing actor attribution, broken {@code prevChainHash}
 * link, broken cross-slice {@code prevRootHash} continuity, or tampered certificate
 * completion binding fail-closed.</p>
 */
public final class HarnessOfflineAuditVerifier {

    public static final String ERROR_EMPTY_SLICE = "EMPTY_AUDIT_SLICE";

    public HarnessOfflineAuditVerifier() {
    }

    /** Verifies a single exported JSONL slice against its accompanying {@link AuditManifest}. */
    public AuditVerificationResult verifySlice(Path manifestFile, Path entriesFile) {
        return verifySlices(Collections.singletonList(new SliceFiles(manifestFile, entriesFile)));
    }

    /**
     * Verifies an ordered sequence of exported audit slices including raw-byte
     * {@code entriesDigest}, per-line {@code prevChainHash -> chainHash}, mandatory
     * {@code actor} attribution, {@code manifest.rootHash}, and cross-slice
     * {@code prevRootHash} / {@code firstPrevChainHash} continuity.
     */
    public AuditVerificationResult verifySlices(List<SliceFiles> orderedSlices) {
        List<String> failures = new ArrayList<String>();
        if (orderedSlices == null || orderedSlices.isEmpty()) {
            failures.add("at least one audit slice is required");
            return fail(failures);
        }

        int totalEntries = 0;
        AuditManifest previousManifest = null;
        String chainTip = AuditChainRecord.GENESIS_HASH;
        String latestRoot = AuditChainRecord.GENESIS_HASH;

        for (int s = 0; s < orderedSlices.size(); s++) {
            SliceFiles slice = orderedSlices.get(s);
            if (slice == null || slice.getManifestPath() == null || slice.getEntriesPath() == null) {
                failures.add("slice[" + s + "] manifestPath and entriesPath are required");
                continue;
            }
            AuditManifest manifest = readJsonFile(slice.getManifestPath(), AuditManifest.class,
                    "slice[" + s + "] manifest", failures);
            byte[] rawEntries = readRawBytes(slice.getEntriesPath(), "slice[" + s + "] entries", failures);
            if (manifest == null || rawEntries == null) {
                continue;
            }

            // 1. Cross-slice continuity
            if (previousManifest == null) {
                if (!AuditChainRecord.GENESIS_HASH.equals(manifest.getPrevRootHash())) {
                    failures.add("slice[0] prevRootHash must equal GENESIS_HASH");
                }
                if (!AuditChainRecord.GENESIS_HASH.equals(manifest.getFirstPrevChainHash())) {
                    failures.add("slice[0] firstPrevChainHash must equal GENESIS_HASH");
                }
            } else {
                if (!safeEquals(previousManifest.getRootHash(), manifest.getPrevRootHash())) {
                    failures.add("slice[" + s + "] prevRootHash continuity broken: expected "
                            + previousManifest.getRootHash() + " got " + manifest.getPrevRootHash());
                }
                if (!safeEquals(previousManifest.getLastChainHash(), manifest.getFirstPrevChainHash())) {
                    failures.add("slice[" + s + "] firstPrevChainHash continuity broken: expected "
                            + previousManifest.getLastChainHash() + " got " + manifest.getFirstPrevChainHash());
                }
                if (manifest.getFirstSeq() <= previousManifest.getLastSeq()) {
                    failures.add("slice[" + s + "] firstSeq " + manifest.getFirstSeq()
                            + " does not advance past previous lastSeq " + previousManifest.getLastSeq());
                }
            }

            // 2. Raw-byte entriesDigest verification (detects any 1-byte tamper) and non-empty manifest guard
            if (manifest.getEntryCount() <= 0) {
                failures.add(ERROR_EMPTY_SLICE + ": slice[" + s + "] manifest entryCount must be > 0 (got "
                        + manifest.getEntryCount() + ")");
            }
            if (manifest.getLastSeq() < manifest.getFirstSeq()) {
                failures.add("slice[" + s + "] manifest lastSeq " + manifest.getLastSeq()
                        + " precedes firstSeq " + manifest.getFirstSeq());
            }
            if (isBlank(manifest.getLastChainHash())) {
                failures.add("slice[" + s + "] manifest missing lastChainHash");
            }
            String computedEntriesDigest = HarnessDigests.sha256Hex(rawEntries);
            if (!safeEquals(computedEntriesDigest, manifest.getEntriesDigest())) {
                failures.add("slice[" + s + "] entriesDigest mismatch: expected "
                        + manifest.getEntriesDigest() + " computed " + computedEntriesDigest);
            }

            // 3. Parse JSONL entries and verify per-entry hash chain + actor attribution
            String text = new String(rawEntries, StandardCharsets.UTF_8);
            String[] lines = text.split("\n", -1);
            List<AuditChainRecord> entries = new ArrayList<AuditChainRecord>();
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (i == lines.length - 1 && line.isEmpty()) {
                    continue; // standard trailing newline
                }
                if (line.trim().isEmpty()) {
                    failures.add("slice[" + s + "] blank line inside JSONL at line " + (i + 1));
                    continue;
                }
                try {
                    AuditChainRecord rec = HarnessJson.fromJson(line, AuditChainRecord.class);
                    if (rec == null) {
                        failures.add("slice[" + s + "] null record at line " + (i + 1));
                    } else {
                        entries.add(rec);
                    }
                } catch (RuntimeException error) {
                    failures.add("slice[" + s + "] malformed JSONL at line " + (i + 1) + ": " + error.getMessage());
                }
            }

            if (entries.isEmpty()) {
                failures.add(ERROR_EMPTY_SLICE + ": slice[" + s + "] entries JSONL contains zero audit records");
            }
            if (entries.size() != manifest.getEntryCount()) {
                failures.add("slice[" + s + "] entryCount mismatch: manifest="
                        + manifest.getEntryCount() + " actual=" + entries.size());
            }

            String expectedPrevHash = manifest.getFirstPrevChainHash();
            long prevSeq = previousManifest == null ? -1L : previousManifest.getLastSeq();
            for (int i = 0; i < entries.size(); i++) {
                AuditChainRecord rec = entries.get(i);
                if (rec.getSeq() <= prevSeq) {
                    failures.add("slice[" + s + "] entry[" + i + "] non-monotonic seq " + rec.getSeq());
                }
                if (isBlank(rec.getActor())) {
                    failures.add("slice[" + s + "] entry[" + i + "] seq=" + rec.getSeq()
                            + " missing actor attribution");
                }
                String expectedPayloadDigest = AuditChainRecord.computePayloadDigest(rec.getPayloadJson());
                if (!safeEquals(expectedPayloadDigest, rec.getPayloadDigest())) {
                    failures.add("slice[" + s + "] entry[" + i + "] seq=" + rec.getSeq()
                            + " payloadDigest mismatch");
                }
                if (!safeEquals(expectedPrevHash, rec.getPrevChainHash())) {
                    failures.add("slice[" + s + "] entry[" + i + "] seq=" + rec.getSeq()
                            + " broken prevChainHash link: expected " + expectedPrevHash
                            + " got " + rec.getPrevChainHash());
                }
                String recomputedChainHash = AuditChainRecord.computeChainHash(rec);
                if (!safeEquals(recomputedChainHash, rec.getChainHash())) {
                    failures.add("slice[" + s + "] entry[" + i + "] seq=" + rec.getSeq()
                            + " chainHash mismatch (tampered entry)");
                }
                expectedPrevHash = rec.getChainHash();
                prevSeq = rec.getSeq();
            }

            if (!entries.isEmpty()) {
                if (entries.get(0).getSeq() != manifest.getFirstSeq()) {
                    failures.add("slice[" + s + "] firstSeq mismatch");
                }
                AuditChainRecord last = entries.get(entries.size() - 1);
                if (last.getSeq() != manifest.getLastSeq()) {
                    failures.add("slice[" + s + "] lastSeq mismatch");
                }
                if (!safeEquals(last.getChainHash(), manifest.getLastChainHash())) {
                    failures.add("slice[" + s + "] lastChainHash mismatch");
                }
            } else if (!safeEquals(manifest.getFirstPrevChainHash(), manifest.getLastChainHash())) {
                failures.add("slice[" + s + "] forged lastChainHash on empty slice: expected "
                        + manifest.getFirstPrevChainHash() + " got " + manifest.getLastChainHash());
            }

            // 4. Manifest rootHash verification
            if (isBlank(manifest.getExportedBy())) {
                failures.add("slice[" + s + "] manifest missing exportedBy attribution");
            }
            String recomputedRoot = manifest.computeRootHash();
            if (!safeEquals(recomputedRoot, manifest.getRootHash())) {
                failures.add("slice[" + s + "] manifest rootHash mismatch: expected "
                        + manifest.getRootHash() + " computed " + recomputedRoot);
            }

            totalEntries += entries.size();
            previousManifest = manifest;
            chainTip = manifest.getLastChainHash();
            latestRoot = manifest.getRootHash();
        }

        return AuditVerificationResult.builder()
                .valid(failures.isEmpty())
                .verifiedSliceCount(failures.isEmpty() ? orderedSlices.size() : 0)
                .verifiedEntryCount(failures.isEmpty() ? totalEntries : 0)
                .certificateVerified(false)
                .chainTipHash(chainTip)
                .latestRootHash(latestRoot)
                .failures(failures)
                .build();
    }

    /** Verifies a {@link DeliveryCertificateRecord} file offline and optionally checks its bound audit manifest. */
    public AuditVerificationResult verifyDeliveryCertificate(Path certificateFile, AuditManifest boundManifest) {
        List<String> failures = new ArrayList<String>();
        if (certificateFile == null) {
            failures.add("certificate file path is required");
            return fail(failures);
        }
        DeliveryCertificateRecord cert = readJsonFile(
                certificateFile, DeliveryCertificateRecord.class, "delivery certificate", failures);
        if (cert == null) {
            return fail(failures);
        }
        return verifyDeliveryCertificate(cert, boundManifest);
    }

    /** Verifies a {@link DeliveryCertificateRecord} instance offline against canonical completion binding. */
    public AuditVerificationResult verifyDeliveryCertificate(DeliveryCertificateRecord cert,
                                                             AuditManifest boundManifest) {
        List<String> failures = new ArrayList<String>();
        if (cert == null) {
            failures.add("delivery certificate is required");
            return fail(failures);
        }
        if (isBlank(cert.getCertificateId())) failures.add("certificate missing certificateId");
        if (isBlank(cert.getTaskId())) failures.add("certificate missing taskId");
        if (isBlank(cert.getSubmissionId())) failures.add("certificate missing submissionId");
        if (isBlank(cert.getSubmissionDigest())) failures.add("certificate missing submissionDigest");
        if (isBlank(cert.getIssuedBy())) failures.add("certificate missing issuedBy attribution");
        if (!"DONE".equals(cert.getTaskStatus())) {
            failures.add("certificate taskStatus must be DONE (got " + cert.getTaskStatus() + ")");
        }
        if (!cert.isAllGatesPassed()) {
            failures.add("certificate indicates not all gates passed");
        }
        String recomputedDigest = cert.computeCompletionDigest();
        if (!safeEquals(recomputedDigest, cert.getCompletionDigest())) {
            failures.add("certificate completionDigest mismatch: expected "
                    + cert.getCompletionDigest() + " computed " + recomputedDigest);
        }
        if (boundManifest != null) {
            if (!safeEquals(boundManifest.getRootHash(), cert.getAuditRootHash())) {
                failures.add("certificate auditRootHash does not match bound manifest rootHash");
            }
            if (!safeEquals(boundManifest.getLastChainHash(), cert.getAuditChainTipHash())) {
                failures.add("certificate auditChainTipHash does not match bound manifest lastChainHash");
            }
            if (!safeEquals(boundManifest.getSliceId(), cert.getAuditSliceId())) {
                failures.add("certificate auditSliceId does not match bound manifest sliceId");
            }
        }
        return AuditVerificationResult.builder()
                .valid(failures.isEmpty())
                .verifiedSliceCount(boundManifest != null && failures.isEmpty() ? 1 : 0)
                .verifiedEntryCount(0)
                .certificateVerified(failures.isEmpty())
                .chainTipHash(cert.getAuditChainTipHash())
                .latestRootHash(cert.getAuditRootHash())
                .failures(failures)
                .build();
    }

    /** Verifies an entire ordered audit slice chain plus a bound {@link DeliveryCertificateRecord} file offline. */
    public AuditVerificationResult verifyBundle(List<SliceFiles> orderedSlices, Path certificateFile) {
        AuditVerificationResult sliceResult = verifySlices(orderedSlices);
        List<String> failures = new ArrayList<String>(sliceResult.getFailures());
        AuditManifest lastManifest = null;
        if (orderedSlices != null && !orderedSlices.isEmpty()) {
            SliceFiles last = orderedSlices.get(orderedSlices.size() - 1);
            if (last != null && last.getManifestPath() != null) {
                lastManifest = readJsonFile(last.getManifestPath(), AuditManifest.class, "last manifest", failures);
            }
        }
        AuditVerificationResult certResult = verifyDeliveryCertificate(certificateFile, lastManifest);
        failures.addAll(certResult.getFailures());
        return AuditVerificationResult.builder()
                .valid(failures.isEmpty())
                .verifiedSliceCount(failures.isEmpty() ? sliceResult.getVerifiedSliceCount() : 0)
                .verifiedEntryCount(failures.isEmpty() ? sliceResult.getVerifiedEntryCount() : 0)
                .certificateVerified(failures.isEmpty() && certResult.isCertificateVerified())
                .chainTipHash(sliceResult.getChainTipHash())
                .latestRootHash(sliceResult.getLatestRootHash())
                .failures(failures)
                .build();
    }

    private static <T> T readJsonFile(Path path, Class<T> type, String label, List<String> failures) {
        byte[] bytes = readRawBytes(path, label, failures);
        if (bytes == null) {
            return null;
        }
        try {
            T parsed = HarnessJson.fromJson(new String(bytes, StandardCharsets.UTF_8), type);
            if (parsed == null) {
                failures.add(label + " parsed as null: " + path);
            }
            return parsed;
        } catch (RuntimeException error) {
            failures.add("malformed JSON in " + label + ": " + error.getMessage());
            return null;
        }
    }

    private static byte[] readRawBytes(Path path, String label, List<String> failures) {
        if (!Files.exists(path)) {
            failures.add(label + " file not found: " + path);
            return null;
        }
        try {
            return Files.readAllBytes(path);
        } catch (IOException error) {
            failures.add("cannot read " + label + ": " + error.getMessage());
            return null;
        }
    }

    private static AuditVerificationResult fail(List<String> failures) {
        return AuditVerificationResult.builder()
                .valid(false)
                .verifiedSliceCount(0)
                .verifiedEntryCount(0)
                .certificateVerified(false)
                .failures(failures)
                .build();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static boolean safeEquals(String left, String right) {
        return left == null ? right == null : left.equals(right);
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SliceFiles {
        private Path manifestPath;
        private Path entriesPath;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AuditVerificationResult {
        private boolean valid;
        private int verifiedSliceCount;
        private int verifiedEntryCount;
        private boolean certificateVerified;
        private String chainTipHash;
        private String latestRootHash;
        @Builder.Default
        private List<String> failures = new ArrayList<String>();
    }
}
