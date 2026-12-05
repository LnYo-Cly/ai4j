package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEventJournal;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.service.ISystemOneService;
import io.github.lnyocly.ai4j.systemone.SystemOneProviderSpec;
import io.github.lnyocly.ai4j.systemone.entity.NoulCriteria;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneRequest;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneResponse;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Confidence-based risk guardrail and auto-promotion gate for Dream/delegation proposals.
 *
 * <p>Semantics aligned with HA CEO gate modes:
 * <ul>
 *   <li>{@link ProposalGateMode#OFF}: bypasses evaluation directly to {@link ProposalGateOutcome#ALLOW_MANUAL}.</li>
 *   <li>{@link ProposalGateMode#SECONDARY_GUARD}: evaluates risk via Noul + Choice questions; high-risk
 *       proposals return {@link ProposalGateOutcome#BLOCKED}, safe proposals retain human approval
 *       ({@link ProposalGateOutcome#ALLOW_MANUAL}).</li>
 *   <li>{@link ProposalGateMode#AUTO_PROMOTE}: returns {@link ProposalGateOutcome#AUTO_PROMOTE} ONLY when
 *       not risk-blocked, recommended action is {@code promote}, and {@code confidence >= minConfidence};
 *       otherwise falls back to {@link ProposalGateOutcome#ALLOW_MANUAL}.</li>
 *   <li>Any missing/disabled provider, timeout, or evaluation failure safely degrades to
 *       {@link ProposalGateOutcome#DEGRADED_MANUAL} and NEVER auto-promotes.</li>
 * </ul></p>
 */
public class ProposalGateEvaluator {

    public static final String EVENT_PROPOSAL_GATE_EVALUATED = "decisions.gate.evaluated";
    public static final String QUESTION_HIGH_RISK = "high_risk";
    public static final String QUESTION_ACTION = "action";
    public static final double DEFAULT_RISK_BLOCK_THRESHOLD = 0.70;

    private final DecisionsProviderRegistryService registryService;
    private final HarnessEventJournal eventJournal;
    private final HarnessActor defaultActor;
    private final double riskBlockThreshold;

    public ProposalGateEvaluator(HarnessCommandGateway gateway,
                                 DecisionsProviderRegistryService registryService) {
        this(registryService,
                gateway == null ? null : gateway.getEventJournal(),
                gateway == null ? HarnessActor.agent("harness-decisions") : gateway.getDefaultActor(),
                DEFAULT_RISK_BLOCK_THRESHOLD);
    }

    public ProposalGateEvaluator(DecisionsProviderRegistryService registryService,
                                 HarnessEventJournal eventJournal,
                                 HarnessActor defaultActor) {
        this(registryService, eventJournal, defaultActor, DEFAULT_RISK_BLOCK_THRESHOLD);
    }

    public ProposalGateEvaluator(DecisionsProviderRegistryService registryService,
                                 HarnessEventJournal eventJournal,
                                 HarnessActor defaultActor,
                                 double riskBlockThreshold) {
        if (registryService == null) {
            throw new IllegalArgumentException("DecisionsProviderRegistryService is required");
        }
        this.registryService = registryService;
        this.eventJournal = eventJournal;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-decisions"));
        this.riskBlockThreshold = riskBlockThreshold;
    }

    /**
     * Evaluates {@code request} using the currently persisted {@link DecisionsSettingsRecord#getProposalGatePolicy()}.
     */
    public ProposalGateEvaluation evaluate(ProposalGateRequest request, HarnessActor actor) {
        DecisionsSettingsRecord settings = registryService.getSettings();
        ProposalGatePolicy policy = settings == null ? null : settings.getProposalGatePolicy();
        return evaluate(request, policy, actor);
    }

    /**
     * Evaluates {@code request} against an explicit {@link ProposalGatePolicy}.
     */
    public ProposalGateEvaluation evaluate(ProposalGateRequest request,
                                           ProposalGatePolicy policyOverride,
                                           HarnessActor actor) {
        ProposalGatePolicy effectivePolicy = policyOverride == null
                ? ProposalGatePolicy.builder().build()
                : policyOverride.normalized();
        ProposalGateMode mode = effectivePolicy.getMode();

        if (request != null && request.isBypass()) {
            ProposalGateEvaluation bypassed = ProposalGateEvaluation.builder()
                    .outcome(ProposalGateOutcome.BYPASSED)
                    .mode(mode)
                    .rationale("Proposal explicitly bypassed gate")
                    .latencyMs(0L)
                    .build();
            recordAudit(request, bypassed, actor);
            return bypassed;
        }

        if (mode == ProposalGateMode.OFF) {
            ProposalGateEvaluation off = ProposalGateEvaluation.builder()
                    .outcome(ProposalGateOutcome.ALLOW_MANUAL)
                    .mode(ProposalGateMode.OFF)
                    .rationale("Proposal gate mode is OFF; bypassed to manual approval")
                    .latencyMs(0L)
                    .build();
            recordAudit(request, off, actor);
            return off;
        }

        DecisionsProviderRecord provider = registryService.resolveActiveProvider(effectivePolicy.getProviderId());
        if (provider == null) {
            ProposalGateEvaluation degraded = ProposalGateEvaluation.builder()
                    .outcome(ProposalGateOutcome.DEGRADED_MANUAL)
                    .mode(mode)
                    .rationale("No enabled decisions provider available; degraded safely to manual approval")
                    .latencyMs(0L)
                    .build();
            recordAudit(request, degraded, actor);
            return degraded;
        }

        long startNanos = System.nanoTime();
        String secretForRedaction = null;
        try {
            SystemOneProviderSpec runtimeSpec = registryService.buildRuntimeSpec(provider);
            secretForRedaction = runtimeSpec.getApiKey();
            ISystemOneService service = registryService.createService(provider);
            SystemOneRequest systemOneRequest = buildGateRequest(request, runtimeSpec.resolveModel());
            SystemOneResponse response = service.evaluate(systemOneRequest);
            long latencyMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
            ProposalGateEvaluation evaluated = interpretResponse(
                    mode, effectivePolicy, provider, response, latencyMs);
            recordAudit(request, evaluated, actor);
            return evaluated;
        } catch (Exception error) {
            long latencyMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
            String safeError = DecisionsSecretSupport.redact(
                    error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(),
                    secretForRedaction);
            ProposalGateEvaluation degraded = ProposalGateEvaluation.builder()
                    .outcome(ProposalGateOutcome.DEGRADED_MANUAL)
                    .mode(mode)
                    .providerId(provider.getProviderId())
                    .model(provider.getModel())
                    .latencyMs(latencyMs)
                    .rationale("Decisions provider failed (" + safeError + "); degraded safely to manual approval")
                    .build();
            recordAudit(request, degraded, actor);
            return degraded;
        }
    }

    private ProposalGateEvaluation interpretResponse(ProposalGateMode mode,
                                                     ProposalGatePolicy policy,
                                                     DecisionsProviderRecord provider,
                                                     SystemOneResponse response,
                                                     long latencyMs) {
        if (response == null) {
            return ProposalGateEvaluation.builder()
                    .outcome(ProposalGateOutcome.DEGRADED_MANUAL)
                    .mode(mode)
                    .providerId(provider.getProviderId())
                    .model(provider.getModel())
                    .latencyMs(latencyMs)
                    .rationale("Decisions provider returned null response; degraded safely to manual approval")
                    .build();
        }
        String resolvedModel = response.getModel() != null ? response.getModel() : provider.getModel();
        Double highRisk = response.noul(QUESTION_HIGH_RISK);
        String action = response.choice(QUESTION_ACTION);
        Double actionConfidence = response.confidence(QUESTION_ACTION);

        if (!isValidUnitProbability(highRisk)
                || !isValidUnitProbability(actionConfidence)
                || !isAllowedGateAction(action)) {
            return ProposalGateEvaluation.builder()
                    .outcome(ProposalGateOutcome.DEGRADED_MANUAL)
                    .mode(mode)
                    .riskProbability(isValidUnitProbability(highRisk) ? highRisk : null)
                    .providerId(provider.getProviderId())
                    .model(resolvedModel)
                    .latencyMs(latencyMs)
                    .rationale("Decisions response missing or out-of-range high_risk/action/confidence "
                            + "(action=" + action + ", highRisk=" + highRisk + ", confidence=" + actionConfidence
                            + "); degraded safely to manual approval")
                    .build();
        }

        boolean highRiskBlocked = "block".equalsIgnoreCase(action)
                || highRisk.doubleValue() >= riskBlockThreshold;
        if (highRiskBlocked) {
            double blockConfidence = Math.max(highRisk.doubleValue(), actionConfidence.doubleValue());
            return ProposalGateEvaluation.builder()
                    .outcome(ProposalGateOutcome.BLOCKED)
                    .mode(mode)
                    .confidence(Double.valueOf(blockConfidence))
                    .riskProbability(highRisk)
                    .providerId(provider.getProviderId())
                    .model(resolvedModel)
                    .latencyMs(latencyMs)
                    .rationale("Blocked by decisions guardrail (action=" + action
                            + ", highRisk=" + highRisk + ", threshold=" + riskBlockThreshold + ")")
                    .build();
        }

        if (mode == ProposalGateMode.SECONDARY_GUARD) {
            return ProposalGateEvaluation.builder()
                    .outcome(ProposalGateOutcome.ALLOW_MANUAL)
                    .mode(mode)
                    .confidence(actionConfidence)
                    .riskProbability(highRisk)
                    .providerId(provider.getProviderId())
                    .model(resolvedModel)
                    .latencyMs(latencyMs)
                    .rationale("Secondary guard passed with no high-risk hit; routed to manual approval")
                    .build();
        }

        // AUTO_PROMOTE mode
        if ("promote".equalsIgnoreCase(action)
                && actionConfidence.doubleValue() >= policy.getMinConfidence()) {
            return ProposalGateEvaluation.builder()
                    .outcome(ProposalGateOutcome.AUTO_PROMOTE)
                    .mode(mode)
                    .confidence(actionConfidence)
                    .riskProbability(highRisk)
                    .providerId(provider.getProviderId())
                    .model(resolvedModel)
                    .latencyMs(latencyMs)
                    .rationale("Auto-promoted (confidence=" + actionConfidence
                            + " >= minConfidence=" + policy.getMinConfidence() + ")")
                    .build();
        }

        return ProposalGateEvaluation.builder()
                .outcome(ProposalGateOutcome.ALLOW_MANUAL)
                .mode(mode)
                .confidence(actionConfidence)
                .riskProbability(highRisk)
                .providerId(provider.getProviderId())
                .model(resolvedModel)
                .latencyMs(latencyMs)
                .rationale("Confidence or action below auto-promote bar (action=" + action
                        + ", confidence=" + actionConfidence + ", minConfidence=" + policy.getMinConfidence()
                        + "); fell back to manual approval")
                .build();
    }

    private static boolean isValidUnitProbability(Double value) {
        if (value == null) {
            return false;
        }
        double d = value.doubleValue();
        return !Double.isNaN(d) && !Double.isInfinite(d) && d >= 0.0 && d <= 1.0;
    }

    private static boolean isAllowedGateAction(String action) {
        return action != null
                && ("block".equalsIgnoreCase(action)
                || "manual".equalsIgnoreCase(action)
                || "promote".equalsIgnoreCase(action));
    }

    private static SystemOneRequest buildGateRequest(ProposalGateRequest request, String model) {
        Map<String, Object> state = new LinkedHashMap<String, Object>();
        if (request != null) {
            state.put("proposalId", request.getProposalId());
            state.put("kind", request.getKind());
            state.put("title", request.getTitle());
            state.put("summary", request.getSummary());
            if (request.getContext() != null) {
                state.put("context", request.getContext());
            }
            if (request.getMetadata() != null && !request.getMetadata().isEmpty()) {
                state.put("metadata", request.getMetadata());
            }
        }
        Map<String, Object> actionOptions = new LinkedHashMap<String, Object>();
        actionOptions.put("block", "Block due to high operational, security, destructive, or policy risk");
        actionOptions.put("manual", "Route to human approval because uncertainty or impact requires review");
        actionOptions.put("promote", "Safe, well-scoped, and eligible for automatic promotion");

        return SystemOneRequest.builder()
                .state(state)
                .model(model)
                .noul(QUESTION_HIGH_RISK,
                        "Does approving or executing this proposal pose a high operational, security, destructive, or policy risk?",
                        new NoulCriteria("High risk, destructive, unsafe, or out of policy",
                                "Low risk, reversible, and safe within policy"))
                .choice(QUESTION_ACTION,
                        "Choose whether to block, require manual approval, or auto-promote this proposal.",
                        actionOptions)
                .build();
    }

    private void recordAudit(ProposalGateRequest request, ProposalGateEvaluation evaluation, HarnessActor actor) {
        if (eventJournal == null) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            String proposalId = request == null ? null : HarnessSupport.trimToNull(request.getProposalId());
            payload.put("proposalId", proposalId);
            payload.put("mode", evaluation.getMode() == null ? null : evaluation.getMode().getCode());
            payload.put("outcome", evaluation.getOutcome() == null ? null : evaluation.getOutcome().name());
            payload.put("confidence", evaluation.getConfidence());
            payload.put("riskProbability", evaluation.getRiskProbability());
            payload.put("providerId", evaluation.getProviderId());
            payload.put("model", evaluation.getModel());
            payload.put("latencyMs", Long.valueOf(evaluation.getLatencyMs()));
            payload.put("rationale", evaluation.getRationale());
            eventJournal.recordEvent(
                    EVENT_PROPOSAL_GATE_EVALUATED,
                    proposalId == null ? "proposal_gate" : proposalId,
                    payload,
                    actor == null ? defaultActor : actor);
        } catch (RuntimeException ignored) {
            // Gate audit failure must not alter or break the evaluated verdict.
        }
    }
}
