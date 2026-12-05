package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEventJournal;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.service.ISystemOneService;
import io.github.lnyocly.ai4j.systemone.SystemOneProviderSpec;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneAnswer;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneRequest;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneResponse;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

/**
 * Executes declared read-only Advisory Decision Points strictly after settlement.
 *
 * <p>Guarantees two HA invariants:
 * <ol>
 *   <li>Digest pinning: a point is evaluated ONLY when its live SHA-256 declaration
 *       digest starts with the configured {@code bindingDigestPrefix}; mismatches are
 *       skipped and audited with {@code DIGEST_MISMATCH}.</li>
 *   <li>Non-blocking advisory isolation: provider failures, timeouts, or parse errors
 *       are recorded as {@code ERROR_NON_BLOCKING} audit events and NEVER abort or
 *       mutate settled authoritative task state.</li>
 * </ol></p>
 */
public class AdvisoryDecisionPointEngine {

    public static final String EVENT_DECISION_POINT_EVALUATED = "DECISION_POINT_EVALUATED";
    public static final String REASON_DIGEST_MISMATCH = "DIGEST_MISMATCH";
    public static final String REASON_NO_ACTIVE_PROVIDER = "NO_ACTIVE_PROVIDER";

    private final DecisionsProviderRegistryService registryService;
    private final HarnessEventJournal eventJournal;
    private final HarnessActor defaultActor;
    private final ConcurrentMap<String, AdvisoryDecisionPointDeclaration> declarations =
            new ConcurrentHashMap<String, AdvisoryDecisionPointDeclaration>();

    public AdvisoryDecisionPointEngine(HarnessCommandGateway gateway,
                                       DecisionsProviderRegistryService registryService) {
        this(registryService,
                gateway == null ? null : gateway.getEventJournal(),
                gateway == null ? HarnessActor.agent("harness-decisions") : gateway.getDefaultActor());
    }

    public AdvisoryDecisionPointEngine(DecisionsProviderRegistryService registryService,
                                       HarnessEventJournal eventJournal,
                                       HarnessActor defaultActor) {
        if (registryService == null) {
            throw new IllegalArgumentException("DecisionsProviderRegistryService is required");
        }
        this.registryService = registryService;
        this.eventJournal = eventJournal;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-decisions"));
    }

    public AdvisoryDecisionPointDeclaration registerDeclaration(AdvisoryDecisionPointDeclaration declaration) {
        if (declaration == null) {
            throw new HarnessValidationException("AdvisoryDecisionPointDeclaration is required");
        }
        String pointId = HarnessSupport.requireText(declaration.getPointId(), "pointId");
        if (declaration.getQuestions() == null || declaration.getQuestions().isEmpty()) {
            throw new HarnessValidationException("AdvisoryDecisionPointDeclaration requires at least one question");
        }
        AdvisoryDecisionPointDeclaration copy = declaration.toBuilder()
                .pointId(pointId)
                .triggerHook(declaration.getTriggerHook() == null
                        ? DecisionPointTriggerHook.POST_SETTLEMENT : declaration.getTriggerHook())
                .questions(new LinkedHashMap<String, io.github.lnyocly.ai4j.systemone.entity.SystemOneQuestion>(
                        declaration.getQuestions()))
                .build();
        declarations.put(pointId, copy);
        return copy;
    }

    public AdvisoryDecisionPointDeclaration getDeclaration(String pointId) {
        String id = HarnessSupport.trimToNull(pointId);
        return id == null ? null : declarations.get(id);
    }

    public List<AdvisoryDecisionPointDeclaration> listDeclarations() {
        return new ArrayList<AdvisoryDecisionPointDeclaration>(declarations.values());
    }

    /**
     * Evaluates all enabled Advisory Decision Points bound to {@code hook} in a
     * strictly non-blocking post-settlement pass.
     */
    public List<AdvisoryDecisionPointResult> evaluatePostSettlement(DecisionPointTriggerHook hook,
                                                                    String entityId,
                                                                    Object stateSnapshot,
                                                                    HarnessActor actor) {
        DecisionPointTriggerHook effectiveHook = hook == null ? DecisionPointTriggerHook.POST_SETTLEMENT : hook;
        DecisionsSettingsRecord settings;
        try {
            settings = registryService.getSettings();
        } catch (RuntimeException error) {
            // Post-settlement advisory evaluation must never abort or throw over settled state.
            return Collections.emptyList();
        }
        if (settings == null || settings.getEnabledPoints() == null || settings.getEnabledPoints().isEmpty()) {
            return Collections.emptyList();
        }
        List<AdvisoryDecisionPointResult> results = new ArrayList<AdvisoryDecisionPointResult>();
        for (DecisionPointBinding binding : settings.getEnabledPoints()) {
            if (binding == null || HarnessSupport.trimToNull(binding.getPointId()) == null) {
                continue;
            }
            AdvisoryDecisionPointDeclaration declaration = declarations.get(binding.getPointId().trim());
            if (declaration == null || !matchesHook(declaration.getTriggerHook(), effectiveHook)) {
                continue;
            }
            results.add(evaluateSinglePoint(declaration, binding, effectiveHook, entityId, stateSnapshot, actor));
        }
        return results;
    }

    /**
     * Authoritatively submits a task via {@code gateway} and then runs non-blocking
     * post-submission Advisory Decision Points without modifying gateway settlement.
     */
    public SubmissionRecord submitTaskWithAdvisoryPoints(HarnessCommandGateway gateway,
                                                         String taskId,
                                                         String executionId,
                                                         HarnessSubmissionSpec spec,
                                                         HarnessActor actor) {
        SubmissionRecord submission = gateway.submitTask(taskId, executionId, spec, actor);
        Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("taskId", submission.getTaskId());
        snapshot.put("executionId", submission.getExecutionId());
        snapshot.put("submissionId", submission.getSubmissionId());
        snapshot.put("completionClaim", submission.getCompletionClaim());
        snapshot.put("deliverables", submission.getDeliverables());
        snapshot.put("knownGaps", submission.getKnownGaps());
        snapshot.put("residualRisks", submission.getResidualRisks());
        evaluatePostSettlement(DecisionPointTriggerHook.POST_SUBMISSION, submission.getSubmissionId(), snapshot, actor);
        return submission;
    }

    /**
     * Authoritatively completes a task via {@code gateway} and then runs non-blocking
     * post-completion Advisory Decision Points strictly after task settlement.
     */
    public TaskRecord completeTaskWithAdvisoryPoints(HarnessCommandGateway gateway,
                                                     String taskId,
                                                     String submissionId,
                                                     HarnessActor actor) {
        TaskRecord completed = gateway.completeTask(taskId, submissionId, actor);
        Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("taskId", completed.getTaskId());
        snapshot.put("status", completed.getStatus() == null ? null : completed.getStatus().name());
        snapshot.put("submissionId", submissionId);
        snapshot.put("title", completed.getTitle());
        snapshot.put("goal", completed.getGoal());
        evaluatePostSettlement(DecisionPointTriggerHook.POST_COMPLETION, completed.getTaskId(), snapshot, actor);
        return completed;
    }

    private AdvisoryDecisionPointResult evaluateSinglePoint(AdvisoryDecisionPointDeclaration declaration,
                                                            DecisionPointBinding binding,
                                                            DecisionPointTriggerHook hook,
                                                            String entityId,
                                                            Object stateSnapshot,
                                                            HarnessActor actor) {
        String pointId = declaration.getPointId();
        String declarationDigest = declaration.computeDeclarationDigest();
        String bindingPrefix = HarnessSupport.trimToNull(binding.getBindingDigestPrefix());

        if (!declaration.matchesBindingDigestPrefix(bindingPrefix)) {
            AdvisoryDecisionPointResult skipped = AdvisoryDecisionPointResult.builder()
                    .pointId(pointId)
                    .triggerHook(hook)
                    .status(AdvisoryDecisionPointResult.Status.SKIPPED_DIGEST_MISMATCH)
                    .declarationDigest(declarationDigest)
                    .bindingDigestPrefix(bindingPrefix)
                    .reason(REASON_DIGEST_MISMATCH)
                    .build();
            recordAuditEvent(entityId, skipped, actor);
            return skipped;
        }

        DecisionsProviderRecord provider = registryService.resolveActiveProvider(binding.getProviderId());
        if (provider == null) {
            AdvisoryDecisionPointResult skipped = AdvisoryDecisionPointResult.builder()
                    .pointId(pointId)
                    .triggerHook(hook)
                    .status(AdvisoryDecisionPointResult.Status.SKIPPED_NO_PROVIDER)
                    .declarationDigest(declarationDigest)
                    .bindingDigestPrefix(bindingPrefix)
                    .reason(REASON_NO_ACTIVE_PROVIDER)
                    .build();
            recordAuditEvent(entityId, skipped, actor);
            return skipped;
        }

        long startNanos = System.nanoTime();
        String secretForRedaction = null;
        try {
            SystemOneProviderSpec runtimeSpec = registryService.buildRuntimeSpec(provider);
            secretForRedaction = runtimeSpec.getApiKey();
            ISystemOneService service = registryService.createService(provider);
            SystemOneRequest request = SystemOneRequest.of(
                    stateSnapshot, runtimeSpec.resolveModel(), declaration.getQuestions());
            SystemOneResponse response = service.evaluate(request);
            long latencyMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
            Map<String, SystemOneAnswer> answers = response == null || response.getAnswers() == null
                    ? new LinkedHashMap<String, SystemOneAnswer>()
                    : new LinkedHashMap<String, SystemOneAnswer>(response.getAnswers());
            AdvisoryDecisionPointResult evaluated = AdvisoryDecisionPointResult.builder()
                    .pointId(pointId)
                    .triggerHook(hook)
                    .status(AdvisoryDecisionPointResult.Status.EVALUATED)
                    .declarationDigest(declarationDigest)
                    .bindingDigestPrefix(bindingPrefix)
                    .providerId(provider.getProviderId())
                    .model(response != null && response.getModel() != null ? response.getModel() : provider.getModel())
                    .answers(answers)
                    .latencyMs(latencyMs)
                    .reason("ok")
                    .build();
            recordAuditEvent(entityId, evaluated, actor);
            return evaluated;
        } catch (Exception error) {
            long latencyMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
            String safeReason = DecisionsSecretSupport.redact(
                    error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(),
                    secretForRedaction);
            AdvisoryDecisionPointResult failed = AdvisoryDecisionPointResult.builder()
                    .pointId(pointId)
                    .triggerHook(hook)
                    .status(AdvisoryDecisionPointResult.Status.ERROR_NON_BLOCKING)
                    .declarationDigest(declarationDigest)
                    .bindingDigestPrefix(bindingPrefix)
                    .providerId(provider.getProviderId())
                    .model(provider.getModel())
                    .latencyMs(latencyMs)
                    .reason(safeReason)
                    .build();
            recordAuditEvent(entityId, failed, actor);
            return failed;
        }
    }

    private void recordAuditEvent(String entityId, AdvisoryDecisionPointResult result, HarnessActor actor) {
        if (eventJournal == null) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("pointId", result.getPointId());
            payload.put("triggerHook", result.getTriggerHook() == null ? null : result.getTriggerHook().name());
            payload.put("status", result.getStatus() == null ? null : result.getStatus().name());
            payload.put("declarationDigest", result.getDeclarationDigest());
            payload.put("bindingDigestPrefix", result.getBindingDigestPrefix());
            payload.put("providerId", result.getProviderId());
            payload.put("model", result.getModel());
            payload.put("latencyMs", Long.valueOf(result.getLatencyMs()));
            payload.put("reason", result.getReason());
            if (result.getAnswers() != null && !result.getAnswers().isEmpty()) {
                payload.put("answers", result.getAnswers());
            }
            String targetEntity = HarnessSupport.trimToNull(entityId) == null
                    ? result.getPointId() : entityId.trim();
            eventJournal.recordEvent(EVENT_DECISION_POINT_EVALUATED, targetEntity, payload,
                    actor == null ? defaultActor : actor);
        } catch (RuntimeException ignored) {
            // Advisory audit failure must never interrupt settled authoritative state.
        }
    }

    private static boolean matchesHook(DecisionPointTriggerHook declared, DecisionPointTriggerHook triggered) {
        DecisionPointTriggerHook eff = declared == null ? DecisionPointTriggerHook.POST_SETTLEMENT : declared;
        if (eff == DecisionPointTriggerHook.POST_SETTLEMENT) {
            return true;
        }
        return eff == triggered;
    }
}
