package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable creation-time governance contract snapshot pinned onto a {@link TaskRecord}
 * when created from a preset. Preserves review, evidence, consent, acceptance, and
 * witness gate requirements even if preset definitions later evolve, until explicitly
 * migrated via {@code migrateTaskContract}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class FrozenTaskContract {

    private String contractSnapshotId;
    private String presetKey;
    private String contractDigest;
    private long frozenAtEpochMs;
    private int migrationCount;
    private String migratedFromPreset;
    private String migrationRationale;
    private String migratedBy;
    private long migratedAtEpochMs;
    private boolean approvedReviewRequired;
    private boolean independentReviewRequired;
    private boolean completionEvidenceRequired;
    private boolean contentPinnedConsentRequired;

    @Builder.Default
    private Set<String> requiredWitnessGates = new LinkedHashSet<String>();

    @Builder.Default
    private Set<String> requiredAcceptanceChecks = new LinkedHashSet<String>();

    @Builder.Default
    private List<String> completionGateNames = new ArrayList<String>();

    public FrozenTaskContract copy() {
        return HarnessJson.copy(this, FrozenTaskContract.class);
    }

    public String computeCanonicalDigest() {
        Map<String, Object> canonical = new LinkedHashMap<String, Object>();
        canonical.put("presetKey", HarnessSupport.trimToNull(presetKey));
        canonical.put("approvedReviewRequired", Boolean.valueOf(approvedReviewRequired));
        canonical.put("independentReviewRequired", Boolean.valueOf(independentReviewRequired));
        canonical.put("completionEvidenceRequired", Boolean.valueOf(completionEvidenceRequired));
        canonical.put("contentPinnedConsentRequired", Boolean.valueOf(contentPinnedConsentRequired));
        List<String> sortedWitnesses = sortedStrings(requiredWitnessGates);
        List<String> sortedChecks = sortedStrings(requiredAcceptanceChecks);
        List<String> sortedGates = sortedStrings(completionGateNames);
        canonical.put("requiredWitnessGates", sortedWitnesses);
        canonical.put("requiredAcceptanceChecks", sortedChecks);
        canonical.put("completionGateNames", sortedGates);
        return HarnessDigests.sha256Hex(HarnessJson.toJson(canonical));
    }

    /**
     * Captures a creation-time frozen contract snapshot when a task declares a known preset.
     * Returns {@code null} when no preset is declared or when an unknown preset is configured
     * under {@link UnknownPresetPolicy#FAIL_CLOSED} (preserving fail-closed rejection).
     */
    public static FrozenTaskContract captureForCreation(HarnessContract contract, TaskRecord task) {
        if (contract == null || task == null) {
            return null;
        }
        String presetKey = resolvePresetKey(contract, task);
        if (presetKey == null) {
            return null;
        }
        if (contract instanceof PresetHarnessContract) {
            PresetHarnessContract presetContract = (PresetHarnessContract) contract;
            if (!presetContract.hasPreset(presetKey)
                    && presetContract.getUnknownPresetPolicy() != UnknownPresetPolicy.FALLBACK_TO_BASE) {
                return null;
            }
        }
        return captureNow(contract, task, presetKey, 0, null, null, null, 0L);
    }

    /** Captures a fresh snapshot from the live contract (used during explicit contract migration). */
    public static FrozenTaskContract captureForMigration(HarnessContract contract,
                                                         TaskRecord task,
                                                         String targetPresetKey,
                                                         String rationale,
                                                         String migratedBy) {
        if (contract == null || task == null) {
            throw new HarnessValidationException("contract and task are required for contract migration");
        }
        String effectivePreset = HarnessSupport.trimToNull(targetPresetKey);
        if (effectivePreset == null) {
            effectivePreset = resolvePresetKey(contract, task);
        }
        if (effectivePreset != null && contract instanceof PresetHarnessContract) {
            PresetHarnessContract presetContract = (PresetHarnessContract) contract;
            if (!presetContract.hasPreset(effectivePreset)
                    && presetContract.getUnknownPresetPolicy() != UnknownPresetPolicy.FALLBACK_TO_BASE) {
                throw new HarnessValidationException("unknown target preset for contract migration: " + effectivePreset);
            }
        }
        FrozenTaskContract prior = task.getFrozenContract();
        int nextMigration = prior == null ? 1 : prior.getMigrationCount() + 1;
        String fromPreset = prior != null ? prior.getPresetKey() : HarnessRule.presetOf(task);
        long now = HarnessSupport.now();
        return captureNow(contract, task, effectivePreset, nextMigration, fromPreset, rationale, migratedBy, now);
    }

    private static FrozenTaskContract captureNow(HarnessContract contract,
                                                 TaskRecord task,
                                                 String presetKey,
                                                 int migrationCount,
                                                 String migratedFromPreset,
                                                 String migrationRationale,
                                                 String migratedBy,
                                                 long migratedAtEpochMs) {
        long now = HarnessSupport.now();
        Set<String> witnessGates = new LinkedHashSet<String>();
        Set<String> liveWitnesses = contract.requiredWitnessGates(task, null);
        if (liveWitnesses != null) {
            for (String g : liveWitnesses) {
                String trimmed = HarnessSupport.trimToNull(g);
                if (trimmed != null) witnessGates.add(trimmed);
            }
        }
        Set<String> acceptanceChecks = new LinkedHashSet<String>();
        Set<String> liveChecks = contract.requiredAcceptanceChecks(task, null);
        if (liveChecks != null) {
            for (String c : liveChecks) {
                String trimmed = HarnessSupport.trimToNull(c);
                if (trimmed != null) acceptanceChecks.add(trimmed);
            }
        }
        List<String> gateNames = new ArrayList<String>();
        List<HarnessGate> liveGates = contract.completionGates(task);
        if (liveGates != null) {
            for (HarnessGate gate : liveGates) {
                if (gate != null && HarnessSupport.trimToNull(gate.getName()) != null) {
                    gateNames.add(gate.getName().trim());
                }
            }
        }
        FrozenTaskContract snapshot = FrozenTaskContract.builder()
                .contractSnapshotId(HarnessSupport.valueOrGenerated(null, "fcon_"))
                .presetKey(presetKey)
                .frozenAtEpochMs(now)
                .migrationCount(migrationCount)
                .migratedFromPreset(migratedFromPreset)
                .migrationRationale(HarnessSupport.trimToNull(migrationRationale))
                .migratedBy(HarnessSupport.trimToNull(migratedBy))
                .migratedAtEpochMs(migratedAtEpochMs)
                .approvedReviewRequired(contract.requiresApprovedReview(task, null))
                .independentReviewRequired(contract.requiresIndependentReview(task, null))
                .completionEvidenceRequired(contract.requiresCompletionEvidence(task, null))
                .contentPinnedConsentRequired(contract.requiresContentPinnedConsent(task, null))
                .requiredWitnessGates(witnessGates)
                .requiredAcceptanceChecks(acceptanceChecks)
                .completionGateNames(gateNames)
                .build();
        snapshot.setContractDigest(snapshot.computeCanonicalDigest());
        return snapshot;
    }

    public static String resolvePresetKey(HarnessContract contract, TaskRecord task) {
        if (task == null) {
            return null;
        }
        if (contract instanceof PresetHarnessContract) {
            return ((PresetHarnessContract) contract).presetKeyOf(task);
        }
        return HarnessRule.presetOf(task);
    }

    public static boolean effectiveRequiresApprovedReview(HarnessContract contract,
                                                          TaskRecord task,
                                                          SubmissionRecord submission) {
        if (task != null && task.getFrozenContract() != null) {
            return task.getFrozenContract().isApprovedReviewRequired();
        }
        return contract == null || contract.requiresApprovedReview(task, submission);
    }

    public static boolean effectiveRequiresIndependentReview(HarnessContract contract,
                                                             TaskRecord task,
                                                             SubmissionRecord submission) {
        if (task != null && task.getFrozenContract() != null) {
            return task.getFrozenContract().isIndependentReviewRequired();
        }
        return contract == null || contract.requiresIndependentReview(task, submission);
    }

    public static boolean effectiveRequiresCompletionEvidence(HarnessContract contract,
                                                              TaskRecord task,
                                                              SubmissionRecord submission) {
        if (task != null && task.getFrozenContract() != null) {
            return task.getFrozenContract().isCompletionEvidenceRequired();
        }
        return contract == null || contract.requiresCompletionEvidence(task, submission);
    }

    public static boolean effectiveRequiresContentPinnedConsent(HarnessContract contract,
                                                                TaskRecord task,
                                                                SubmissionRecord submission) {
        if (task != null && task.getFrozenContract() != null) {
            return task.getFrozenContract().isContentPinnedConsentRequired();
        }
        return contract != null && contract.requiresContentPinnedConsent(task, submission);
    }

    public static Set<String> effectiveRequiredWitnessGates(HarnessContract contract,
                                                            TaskRecord task,
                                                            SubmissionRecord submission) {
        if (task != null && task.getFrozenContract() != null) {
            Set<String> frozen = task.getFrozenContract().getRequiredWitnessGates();
            return frozen == null ? Collections.<String>emptySet() : new LinkedHashSet<String>(frozen);
        }
        Set<String> live = contract == null ? null : contract.requiredWitnessGates(task, submission);
        return live == null ? Collections.<String>emptySet() : new LinkedHashSet<String>(live);
    }

    public static Set<String> effectiveRequiredAcceptanceChecks(HarnessContract contract,
                                                                TaskRecord task,
                                                                SubmissionRecord submission) {
        if (task != null && task.getFrozenContract() != null) {
            Set<String> frozen = task.getFrozenContract().getRequiredAcceptanceChecks();
            return frozen == null ? Collections.<String>emptySet() : new LinkedHashSet<String>(frozen);
        }
        Set<String> live = contract == null ? null : contract.requiredAcceptanceChecks(task, submission);
        return live == null ? Collections.<String>emptySet() : new LinkedHashSet<String>(live);
    }

    private static List<String> sortedStrings(Iterable<String> items) {
        List<String> out = new ArrayList<String>();
        if (items != null) {
            for (String item : items) {
                String trimmed = HarnessSupport.trimToNull(item);
                if (trimmed != null) {
                    out.add(trimmed);
                }
            }
        }
        Collections.sort(out);
        return out;
    }
}
