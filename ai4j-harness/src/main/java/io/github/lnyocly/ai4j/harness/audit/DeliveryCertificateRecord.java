package io.github.lnyocly.ai4j.harness.audit;

import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tamper-evident completion certificate cryptographically binding a completed task
 * to its canonical submission, reviews, human/owner consent, witness/completion gates,
 * evidence digests, frozen contract digest, and hash-chained audit slice root.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DeliveryCertificateRecord {

    public static final String SCHEMA_VERSION = "delivery-certificate/v1";

    @Builder.Default
    private String schemaVersion = SCHEMA_VERSION;
    private String certificateId;
    private String harnessId;
    private String scopeKey;
    private String workId;
    private String taskId;
    private String taskTitle;
    private String taskStatus;
    private String executionId;
    private String submissionId;
    private int submissionVersion;
    private String submissionDigest;
    private String commitSha;
    private String treeHash;
    private String diffDigest;
    private String frozenContractDigest;
    private String submitterActor;
    private String completerActor;
    private String consenterActor;
    private String consentId;
    private String consentDigest;
    private boolean allGatesPassed;
    private String auditSliceId;
    private long auditFirstSeq;
    private long auditLastSeq;
    private String auditRootHash;
    private String auditChainTipHash;
    private long issuedAtEpochMs;
    private String issuedBy;
    private String completionDigest;

    @Builder.Default
    private List<String> reviewerActors = new ArrayList<String>();

    @Builder.Default
    private List<String> reviewIds = new ArrayList<String>();

    @Builder.Default
    private List<String> reviewDigests = new ArrayList<String>();

    @Builder.Default
    private List<String> evidenceIds = new ArrayList<String>();

    @Builder.Default
    private List<String> evidenceDigests = new ArrayList<String>();

    @Builder.Default
    private List<String> gateRunIds = new ArrayList<String>();

    @Builder.Default
    private List<String> gateDigests = new ArrayList<String>();

    public DeliveryCertificateRecord copy() {
        return HarnessJson.copy(this, DeliveryCertificateRecord.class);
    }

    public String computeCompletionDigest() {
        Map<String, Object> canonical = new LinkedHashMap<String, Object>();
        canonical.put("schemaVersion", schemaVersion == null ? SCHEMA_VERSION : schemaVersion);
        canonical.put("certificateId", certificateId);
        canonical.put("harnessId", harnessId);
        canonical.put("scopeKey", scopeKey);
        canonical.put("workId", workId);
        canonical.put("taskId", taskId);
        canonical.put("taskTitle", taskTitle);
        canonical.put("taskStatus", taskStatus);
        canonical.put("executionId", executionId);
        canonical.put("submissionId", submissionId);
        canonical.put("submissionVersion", Integer.valueOf(submissionVersion));
        canonical.put("submissionDigest", submissionDigest);
        canonical.put("commitSha", commitSha);
        canonical.put("treeHash", treeHash);
        canonical.put("diffDigest", diffDigest);
        canonical.put("frozenContractDigest", frozenContractDigest);
        canonical.put("submitterActor", submitterActor);
        canonical.put("completerActor", completerActor);
        canonical.put("consenterActor", consenterActor);
        canonical.put("consentId", consentId);
        canonical.put("consentDigest", consentDigest);
        canonical.put("allGatesPassed", Boolean.valueOf(allGatesPassed));
        canonical.put("auditSliceId", auditSliceId);
        canonical.put("auditFirstSeq", Long.valueOf(auditFirstSeq));
        canonical.put("auditLastSeq", Long.valueOf(auditLastSeq));
        canonical.put("auditRootHash", auditRootHash);
        canonical.put("auditChainTipHash", auditChainTipHash);
        canonical.put("issuedAtEpochMs", Long.valueOf(issuedAtEpochMs));
        canonical.put("issuedBy", issuedBy);
        canonical.put("reviewerActors", sortedCopy(reviewerActors));
        canonical.put("reviewIds", sortedCopy(reviewIds));
        canonical.put("reviewDigests", sortedCopy(reviewDigests));
        canonical.put("evidenceIds", sortedCopy(evidenceIds));
        canonical.put("evidenceDigests", sortedCopy(evidenceDigests));
        canonical.put("gateRunIds", sortedCopy(gateRunIds));
        canonical.put("gateDigests", sortedCopy(gateDigests));
        return HarnessDigests.sha256Hex(HarnessJson.toJson(canonical));
    }

    private static List<String> sortedCopy(List<String> input) {
        if (input == null || input.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>(input.size());
        for (String item : input) {
            if (item != null) {
                out.add(item);
            }
        }
        Collections.sort(out);
        return out;
    }
}
