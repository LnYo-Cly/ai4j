package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.ambient.memory.MemoryObservation;
import io.github.lnyocly.ai4j.ambient.memory.MemoryProvenanceGate;
import io.github.lnyocly.ai4j.ambient.memory.MemoryTargetLayer;
import io.github.lnyocly.ai4j.ambient.memory.ProvenanceDecision;
import io.github.lnyocly.ai4j.ambient.memory.TrustLevel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Project-aware {@link MemoryProvenanceGate} enforcing D23's per-project
 * {@code forbidGlobalMemory} switch: when enabled for a sensitive/company project,
 * any write or promotion targeting the personal {@code GLOBAL} memory scope is
 * deterministically rejected so business details never leak out of {@code PROJECT} scope.
 */
public final class ProjectScopedMemoryProvenanceGate extends MemoryProvenanceGate {

    public static final String REJECT_GLOBAL_REASON =
            "Project policy forbids writing or promoting memory to GLOBAL scope (D23)";

    private final ProjectIsolationPolicyStore policyStore;
    private final AtomicInteger rejectedGlobalCount = new AtomicInteger(0);
    private final List<ProvenanceDecision> rejectedGlobalDecisions = new ArrayList<ProvenanceDecision>();

    public ProjectScopedMemoryProvenanceGate(ProjectIsolationPolicyStore policyStore) {
        this.policyStore = policyStore;
    }

    public boolean isForbidGlobalMemory() {
        return policyStore != null && policyStore.isForbidGlobalMemory();
    }

    public int getRejectedGlobalCount() {
        return rejectedGlobalCount.get();
    }

    public synchronized List<ProvenanceDecision> getRejectedGlobalDecisions() {
        return Collections.unmodifiableList(new ArrayList<ProvenanceDecision>(rejectedGlobalDecisions));
    }

    @Override
    public synchronized ProvenanceDecision evaluateAndApply(MemoryObservation rawObservation) {
        if (rawObservation != null && isForbidGlobalMemory() && isGlobalObservation(rawObservation)) {
            return recordGlobalRejection(rawObservation, REJECT_GLOBAL_REASON);
        }
        return super.evaluateAndApply(rawObservation);
    }

    @Override
    public synchronized ProvenanceDecision promoteQuarantined(String quarantineId,
                                                              TrustLevel promoterTrust,
                                                              MemoryTargetLayer targetLayer,
                                                              String subjectKeyOverride) {
        return promoteQuarantinedToScope(quarantineId, promoterTrust, targetLayer, subjectKeyOverride, null);
    }

    /**
     * Explicit scope-aware promotion of a quarantined reference. When {@code forbidGlobalMemory}
     * is active for this project, promoting either a {@code GLOBAL}-scoped reference or into a
     * {@code GLOBAL} target scope is rejected without mutating authoritative memory.
     */
    public synchronized ProvenanceDecision promoteQuarantinedToScope(String quarantineId,
                                                                     TrustLevel promoterTrust,
                                                                     MemoryTargetLayer targetLayer,
                                                                     String subjectKeyOverride,
                                                                     String targetScope) {
        if (isForbidGlobalMemory()) {
            QuarantinedReference matched = findQuarantinedById(quarantineId);
            boolean targetIsGlobal = isGlobalScope(targetScope)
                    || (matched != null && (isGlobalScope(matched.getScopeKey())
                    || isGlobalObservation(matched.getObservation())));
            if (targetIsGlobal) {
                MemoryObservation obs = matched != null && matched.getObservation() != null
                        ? matched.getObservation()
                        : MemoryObservation.builder()
                                .scopeKey(targetScope == null ? "GLOBAL" : targetScope)
                                .subjectKey(subjectKeyOverride)
                                .statement(quarantineId == null ? "promotion" : quarantineId)
                                .trustLevel(promoterTrust == null ? TrustLevel.OWNER_DIRECT : promoterTrust)
                                .targetLayer(targetLayer == null ? MemoryTargetLayer.DURABLE_FACT : targetLayer)
                                .build();
                return recordGlobalRejection(obs, REJECT_GLOBAL_REASON);
            }
        }
        return super.promoteQuarantined(quarantineId, promoterTrust, targetLayer, subjectKeyOverride);
    }

    /**
     * Evaluates an experience distillation commit targeting {@code targetScope} from {@code sourceScope}.
     * When {@code forbidGlobalMemory} is enabled for the current project, promoting PROJECT/WORKSPACE
     * experience into PERSONAL/GLOBAL scope is deterministically rejected with zero mutation.
     */
    public synchronized ProvenanceDecision evaluateKnowledgeDistillPromotion(String sourceScope,
                                                                             String targetScope,
                                                                             String candidateId) {
        String normSource = sourceScope == null ? "" : sourceScope.trim().toUpperCase(Locale.ROOT);
        String normTarget = targetScope == null ? "" : targetScope.trim().toUpperCase(Locale.ROOT);
        boolean fromProject = "PROJECT".equals(normSource) || "WORKSPACE".equals(normSource);
        boolean toGlobal = isGlobalScope(targetScope) || "PERSONAL".equals(normTarget);
        MemoryObservation obs = MemoryObservation.builder()
                .scopeKey(normTarget.isEmpty() ? "PROJECT" : normTarget)
                .subjectKey(candidateId == null || candidateId.trim().isEmpty() ? "knowledge-distill" : candidateId.trim())
                .statement("distill:" + (candidateId == null ? "candidate" : candidateId))
                .trustLevel(TrustLevel.OWNER_DIRECT)
                .targetLayer(MemoryTargetLayer.QUARANTINE_REFERENCE)
                .build();
        if (isForbidGlobalMemory() && (fromProject || normSource.isEmpty()) && toGlobal) {
            return recordGlobalRejection(obs, REJECT_GLOBAL_REASON);
        }
        return ProvenanceDecision.builder()
                .outcome(ProvenanceDecision.Outcome.ALLOWED)
                .effectiveLayer(MemoryTargetLayer.QUARANTINE_REFERENCE)
                .reason("Distilled knowledge accepted as reference-only evidence")
                .compositeKey(obs.getScopeKey() + "::" + obs.getSubjectKey())
                .observation(obs)
                .build();
    }

    public static boolean isGlobalScope(String scopeKey) {
        if (scopeKey == null) {
            return false;
        }
        String norm = scopeKey.trim().toLowerCase(Locale.ROOT);
        return "global".equals(norm)
                || norm.startsWith("global:")
                || norm.startsWith("global/")
                || "user:global".equals(norm);
    }

    public static boolean isGlobalObservation(MemoryObservation obs) {
        if (obs == null) {
            return false;
        }
        if (isGlobalScope(obs.getScopeKey())) {
            return true;
        }
        Map<String, Object> meta = obs.getMetadata();
        if (meta != null) {
            if (isGlobalScope(asString(meta.get("scope")))
                    || isGlobalScope(asString(meta.get("targetScope")))
                    || isGlobalScope(asString(meta.get("memoryScope")))) {
                return true;
            }
        }
        return false;
    }

    private QuarantinedReference findQuarantinedById(String quarantineId) {
        if (quarantineId == null || quarantineId.trim().isEmpty()) {
            return null;
        }
        String id = quarantineId.trim();
        for (ProvenanceDecision d : getAuditTrail()) {
            if (d != null && d.isQuarantined() && id.equals(d.getQuarantineId())) {
                String scope = d.getObservation() == null ? null : d.getObservation().getScopeKey();
                for (QuarantinedReference ref : listQuarantinedReferences(scope)) {
                    if (ref != null && id.equals(ref.getQuarantineId())) {
                        return ref;
                    }
                }
            }
        }
        return null;
    }

    private ProvenanceDecision recordGlobalRejection(MemoryObservation obs, String reason) {
        rejectedGlobalCount.incrementAndGet();
        MemoryTargetLayer layer = obs.getTargetLayer() == null ? MemoryTargetLayer.DURABLE_FACT : obs.getTargetLayer();
        String scope = obs.getScopeKey() == null ? "GLOBAL" : obs.getScopeKey();
        String subj = obs.getSubjectKey() == null ? "global-write" : obs.getSubjectKey();
        ProvenanceDecision decision = ProvenanceDecision.builder()
                .outcome(ProvenanceDecision.Outcome.REJECTED_PROTECTED_TARGET)
                .effectiveLayer(layer)
                .reason(reason)
                .compositeKey(scope + "::" + subj)
                .observation(obs)
                .build();
        rejectedGlobalDecisions.add(decision);
        return decision;
    }

    private static String asString(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }
}
