package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure filters selecting the active execution context from the append-only
 * Harness ledger. Superseded, falsified, rejected, invalidated, and revoked
 * records stay in the ledger for audit; callers pass {@code includeHistorical}
 * when they explicitly want the full audit view.
 */
public final class ActiveKnowledgeContext {

    private ActiveKnowledgeContext() {
    }

    /**
     * Metadata key marking a Fact distilled from the full audit history
     * ({@code includeHistorical=true}). Such facts stay in the audit ledger but
     * never enter the active execution context.
     */
    static final String FACT_METADATA_AUDIT_MODE = "auditMode";

    /** Active facts are valid and not superseded, invalidated, or audit-only. */
    public static boolean isActiveFact(FactRecord fact) {
        return fact != null && fact.isValid()
                && HarnessSupport.trimToNull(fact.getSupersededByFactId()) == null
                && !isAuditOnlyFact(fact);
    }

    static boolean isAuditOnlyFact(FactRecord fact) {
        if (fact == null || fact.getMetadata() == null) {
            return false;
        }
        Object flag = fact.getMetadata().get(FACT_METADATA_AUDIT_MODE);
        if (flag instanceof Boolean) {
            return ((Boolean) flag).booleanValue();
        }
        return flag != null && "true".equalsIgnoreCase(String.valueOf(flag));
    }

    /** Active decisions exclude SUPERSEDED, FALSIFIED, and REJECTED history. */
    public static boolean isActiveDecision(DecisionRecord decision) {
        if (decision == null) {
            return false;
        }
        DecisionStatus status = decision.getStatus();
        return status != DecisionStatus.SUPERSEDED
                && status != DecisionStatus.FALSIFIED
                && status != DecisionStatus.REJECTED;
    }

    public static List<FactRecord> activeFacts(List<FactRecord> facts) {
        List<FactRecord> active = new ArrayList<FactRecord>();
        if (facts == null) {
            return active;
        }
        for (FactRecord fact : facts) {
            if (isActiveFact(fact)) {
                active.add(fact);
            }
        }
        return active;
    }

    public static List<DecisionRecord> activeDecisions(List<DecisionRecord> decisions) {
        List<DecisionRecord> active = new ArrayList<DecisionRecord>();
        if (decisions == null) {
            return active;
        }
        for (DecisionRecord decision : decisions) {
            if (isActiveDecision(decision)) {
                active.add(decision);
            }
        }
        return active;
    }

    /** Active rules are enabled and their source decision is still active. */
    public static List<HarnessRule> activeRules(List<HarnessRule> rules, List<DecisionRecord> decisions) {
        List<HarnessRule> active = new ArrayList<HarnessRule>();
        if (rules == null) {
            return active;
        }
        Map<String, DecisionRecord> byId = new LinkedHashMap<String, DecisionRecord>();
        if (decisions != null) {
            for (DecisionRecord decision : decisions) {
                if (decision != null && decision.getDecisionId() != null) {
                    byId.put(decision.getDecisionId(), decision);
                }
            }
        }
        for (HarnessRule rule : rules) {
            if (rule == null || !rule.isEnabled()) {
                continue;
            }
            String decisionId = HarnessSupport.trimToNull(rule.getDecisionId());
            if (decisionId != null) {
                DecisionRecord decision = byId.get(decisionId);
                if (decision == null || !isActiveDecision(decision)) {
                    continue;
                }
            }
            active.add(rule);
        }
        return active;
    }

    static boolean isActiveToolRule(HarnessIncrementalStore.ReadContext ctx,
                                    HarnessRule rule,
                                    TaskRecord task,
                                    String scope,
                                    String tool,
                                    RuleKind kind) {
        if (ctx == null || rule == null || !rule.isEnabled() || rule.getKind() != kind
                || !tool.equals(rule.getPayload())
                || !HarnessSupport.safeEquals(HarnessSupport.normalizeScope(rule.getScopeKey()),
                HarnessSupport.normalizeScope(scope))
                || !rule.appliesTo(task)) {
            return false;
        }
        return decisionAllowsRule(ctx, rule);
    }

    static Set<String> activeAcceptanceChecks(HarnessIncrementalStore.ReadContext ctx, TaskRecord task) {
        Set<String> checks = new LinkedHashSet<String>();
        if (ctx == null || task == null) {
            return checks;
        }
        String taskScope = HarnessSupport.normalizeScope(task.getScopeKey());
        for (HarnessEntityRecord row : ctx.listEntitiesByType(
                HarnessEntityIndex.TYPE_RULE, task.getScopeKey(), "ENABLED")) {
            HarnessRule rule = row == null ? null : row.decode(HarnessRule.class);
            if (rule == null || !rule.isEnabled()
                    || rule.getKind() != RuleKind.REQUIRE_ACCEPTANCE_CHECK
                    || !HarnessSupport.safeEquals(HarnessSupport.normalizeScope(rule.getScopeKey()), taskScope)
                    || !rule.appliesTo(task) || !decisionAllowsRule(ctx, rule)) {
                continue;
            }
            String payload = HarnessSupport.trimToNull(rule.getPayload());
            if (payload != null) {
                checks.add(payload);
            }
        }
        return checks;
    }

    static Set<String> activeAcceptanceChecks(HarnessState state, TaskRecord task) {
        Set<String> checks = new LinkedHashSet<String>();
        if (state == null || task == null || state.getLearnedRules() == null) {
            return checks;
        }
        String taskScope = HarnessSupport.normalizeScope(task.getScopeKey());
        for (HarnessRule rule : state.getLearnedRules().values()) {
            if (rule == null || !rule.isEnabled()
                    || rule.getKind() != RuleKind.REQUIRE_ACCEPTANCE_CHECK
                    || !HarnessSupport.safeEquals(HarnessSupport.normalizeScope(rule.getScopeKey()), taskScope)
                    || !rule.appliesTo(task)) {
                continue;
            }
            String decisionId = HarnessSupport.trimToNull(rule.getDecisionId());
            if (decisionId != null) {
                DecisionRecord decision = state.getDecisions() == null ? null : state.getDecisions().get(decisionId);
                if (decision == null || !isActiveDecision(decision)) {
                    continue;
                }
            }
            String payload = HarnessSupport.trimToNull(rule.getPayload());
            if (payload != null) {
                checks.add(payload);
            }
        }
        return checks;
    }

    private static boolean decisionAllowsRule(HarnessIncrementalStore.ReadContext ctx, HarnessRule rule) {
        String decisionId = HarnessSupport.trimToNull(rule.getDecisionId());
        if (decisionId == null) {
            return true;
        }
        DecisionRecord decision = ctx.getEntityAs(
                HarnessEntityIndex.TYPE_DECISION, decisionId, DecisionRecord.class);
        return decision != null && isActiveDecision(decision);
    }
}