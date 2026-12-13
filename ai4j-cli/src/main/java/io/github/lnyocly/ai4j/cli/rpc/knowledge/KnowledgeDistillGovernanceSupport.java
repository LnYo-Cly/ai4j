package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.ambient.memory.ProvenanceDecision;
import io.github.lnyocly.ai4j.cli.rpc.ProjectIsolationPolicyStore;
import io.github.lnyocly.ai4j.cli.rpc.ProjectScopedMemoryProvenanceGate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistillDesensitizer;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Governance, desensitization, explicit confirmation, scope-isolation, and Non-Decision
 * invariant enforcement for {@link KnowledgeDistillService} ({@code T19}).
 */
public final class KnowledgeDistillGovernanceSupport {

    public static final String CODE_CONFIRMATION_REQUIRED = "CONFIRMATION_REQUIRED";
    public static final String CODE_SCOPE_ISOLATION_DENIED = "PROJECT_SCOPE_ISOLATION_DENIED";

    private static final Set<String> VALID_SCOPES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("PERSONAL", "PROJECT", "TEAM")));

    private KnowledgeDistillGovernanceSupport() {
    }

    public static final class ConfirmationRequiredException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ConfirmationRequiredException(String message) {
            super(message);
        }
    }

    public static final class ResolvedDistillGovernance {
        public final String targetScope;
        public final boolean autoActivateDecision;
        public final String effectType;

        ResolvedDistillGovernance(String targetScope) {
            this.targetScope = targetScope;
            this.autoActivateDecision = false;
            this.effectType = KnowledgeDistillDesensitizer.EFFECT_TYPE_REFERENCE_ONLY;
        }
    }

    /**
     * Runs deterministic desensitization over every preview candidate in-place and returns
     * all detected redactions for explicit user inspection before commit.
     */
    public static List<KnowledgeDistillDesensitizer.RedactedItem> desensitizePreviewCandidates(
            List<KnowledgeDistillModels.DistillCandidateView> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return Collections.emptyList();
        }
        List<KnowledgeDistillDesensitizer.RedactedItem> allItems =
                new ArrayList<KnowledgeDistillDesensitizer.RedactedItem>();
        for (KnowledgeDistillModels.DistillCandidateView cand : candidates) {
            if (cand == null) {
                continue;
            }
            if (cand.title != null) {
                KnowledgeDistillDesensitizer.DesensitizeResult r =
                        KnowledgeDistillDesensitizer.desensitize("title", cand.title);
                cand.title = r.getDesensitizedText();
                allItems.addAll(r.getRedactedItems());
            }
            if (cand.question != null) {
                KnowledgeDistillDesensitizer.DesensitizeResult r =
                        KnowledgeDistillDesensitizer.desensitize("question", cand.question);
                cand.question = r.getDesensitizedText();
                allItems.addAll(r.getRedactedItems());
            }
            if (cand.canonicalAnswer != null) {
                KnowledgeDistillDesensitizer.DesensitizeResult r =
                        KnowledgeDistillDesensitizer.desensitize("canonicalAnswer", cand.canonicalAnswer);
                cand.canonicalAnswer = r.getDesensitizedText();
                allItems.addAll(r.getRedactedItems());
            }
        }
        return allItems;
    }

    /**
     * Enforces explicit confirmation, validates target scope ({@code PERSONAL | PROJECT | TEAM}),
     * and checks {@link ProjectScopedMemoryProvenanceGate} to prevent {@code PROJECT -> GLOBAL/PERSONAL}
     * leakage when {@code forbidGlobalMemory} is enabled.
     */
    public static ResolvedDistillGovernance validateCommit(KnowledgeDistillModels.DistillCommitRequest request,
                                                           KnowledgeDatasetModels.DatasetRecord dataset,
                                                           Path workspacePath) {
        boolean explicitScopeSupplied = request.targetScope != null && !request.targetScope.trim().isEmpty();
        if (Boolean.FALSE.equals(request.confirmed)
                || (explicitScopeSupplied && !Boolean.TRUE.equals(request.confirmed))) {
            throw new ConfirmationRequiredException(
                    "Explicit user confirmation (confirmed=true) is required before committing distilled knowledge.");
        }

        String resolvedScope = resolveTargetScope(request.targetScope, dataset);
        if (workspacePath != null) {
            ProjectIsolationPolicyStore policyStore = new ProjectIsolationPolicyStore(workspacePath);
            ProjectScopedMemoryProvenanceGate gate = new ProjectScopedMemoryProvenanceGate(policyStore);
            String sourceScope = request.sourceScope != null && !request.sourceScope.trim().isEmpty()
                    ? request.sourceScope.trim()
                    : (dataset != null && dataset.scope == KnowledgeDatasetModels.DatasetScope.WORKSPACE ? "PROJECT" : null);
            String candId = request.candidates != null && !request.candidates.isEmpty() && request.candidates.get(0) != null
                    ? request.candidates.get(0).candidateId
                    : "distill-batch";
            ProvenanceDecision decision = gate.evaluateKnowledgeDistillPromotion(sourceScope, resolvedScope, candId);
            if (decision != null && decision.getOutcome() == ProvenanceDecision.Outcome.REJECTED_PROTECTED_TARGET) {
                throw new KnowledgeDocumentVersionService.KnowledgeAccessDeniedException(
                        CODE_SCOPE_ISOLATION_DENIED, decision.getReason());
            }
        }

        // Defense-in-depth: desensitize candidate payload on commit too.
        desensitizePreviewCandidates(request.candidates);
        return new ResolvedDistillGovernance(resolvedScope);
    }

    private static String resolveTargetScope(String rawScope, KnowledgeDatasetModels.DatasetRecord dataset) {
        if (rawScope == null || rawScope.trim().isEmpty()) {
            if (dataset != null && dataset.scope == KnowledgeDatasetModels.DatasetScope.WORKSPACE) {
                return "PROJECT";
            }
            return "PERSONAL";
        }
        String upper = rawScope.trim().toUpperCase(Locale.ROOT);
        if ("WORKSPACE".equals(upper)) {
            upper = "PROJECT";
        }
        if ("GLOBAL".equals(upper)) {
            upper = "PERSONAL";
        }
        if (!VALID_SCOPES.contains(upper)) {
            throw new IllegalArgumentException(
                    "Unsupported distill targetScope: " + rawScope + " (expected PERSONAL, PROJECT, or TEAM)");
        }
        return upper;
    }
}
