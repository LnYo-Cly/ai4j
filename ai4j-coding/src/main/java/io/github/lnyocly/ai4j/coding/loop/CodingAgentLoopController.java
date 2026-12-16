package io.github.lnyocly.ai4j.coding.loop;

import io.github.lnyocly.ai4j.agent.AgentExecutionStatus;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.agent.event.AgentListener;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.coding.CodingAgentRequest;
import io.github.lnyocly.ai4j.coding.CodingAgentResult;
import io.github.lnyocly.ai4j.coding.CodingSession;
import io.github.lnyocly.ai4j.coding.CodingSessionCompactResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public class CodingAgentLoopController {

    private static final String TOOL_ERROR_PREFIX = "TOOL_ERROR:";
    private static final String APPROVAL_REJECTED_PREFIX = "[approval-rejected]";
    private static final Pattern QUESTION_PATTERN = Pattern.compile(
            "(\\?|？|\\b(could you|can you|would you like|do you want|which|what|please confirm|need your input|need approval)\\b|请确认|请提供|你希望|是否需要)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern COMPLETION_PATTERN = Pattern.compile(
            "^(done|completed|finished|implemented|updated|fixed|resolved|summary:|here('| i)s|已完成|完成了|已经|已实现|已修复|已更新|总结)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern CODE_FENCE_PATTERN = Pattern.compile("```[\\s\\S]*?```");
    private static final Pattern INLINE_CODE_PATTERN = Pattern.compile("`[^`\\r\\n]*`");
    private static final Pattern CONTINUE_PATTERN = Pattern.compile(
            "\\b(continuing with|proceeding to|then I will|I'll next|I will next|next I will|next step\\b|still need to|remaining work)\\b|接下来(?:我|将|会|继续)|下一步(?:我|将|会|继续)|继续(?:排查|处理|实现|修改|检查|推进|执行)|仍需(?:处理|完成|修改|排查|补充)",
            Pattern.CASE_INSENSITIVE
    );

    public CodingAgentResult run(CodingSession session, CodingAgentRequest request) throws Exception {
        return execute(session, request, null, false);
    }

    public CodingAgentResult runStream(CodingSession session,
                                       CodingAgentRequest request,
                                       AgentListener listener) throws Exception {
        return execute(session, request, listener, true);
    }

    private CodingAgentResult execute(CodingSession session,
                                      CodingAgentRequest request,
                                      AgentListener listener,
                                      boolean stream) throws Exception {
        if (session == null) {
            throw new IllegalArgumentException("session is required");
        }
        CodingLoopPolicy policy = CodingLoopPolicy.from(session.getOptions());
        List<io.github.lnyocly.ai4j.agent.tool.AgentToolCall> aggregatedCalls = new ArrayList<io.github.lnyocly.ai4j.agent.tool.AgentToolCall>();
        List<AgentToolResult> aggregatedResults = new ArrayList<AgentToolResult>();
        CodingAgentResult lastResult = null;
        int totalSteps = 0;
        Long totalInputTokens = null;
        Long totalOutputTokens = null;
        Long totalTokens = null;
        Long totalUncachedInputTokens = null;
        Long totalCacheReadInputTokens = null;
        Long totalCacheWriteInputTokens = null;
        Long totalCacheCreationInputTokens = null;
        Long totalReasoningTokens = null;
        CostBucket inputCost = new CostBucket();
        CostBucket cacheReadInputCost = new CostBucket();
        CostBucket cacheCreationInputCost = new CostBucket();
        CostBucket outputCost = new CostBucket();
        CostBucket totalCost = new CostBucket();
        String currency = null;
        boolean currencyMismatch = false;
        int turns = 0;
        int autoFollowUps = 0;
        String continuationPrompt = null;
        final boolean[] turnError = new boolean[]{false};

        while (true) {
            throwIfInterrupted();
            turnError[0] = false;
            if (hasPositiveLimit(policy.getMaxTotalTurns()) && turns >= policy.getMaxTotalTurns()) {
                CodingLoopDecision forcedStop = stopDecision(turns, CodingStopReason.MAX_TOTAL_TURNS_REACHED,
                        "Stopped after reaching the total turn limit.");
                session.recordLoopDecision(forcedStop);
                return aggregate(session, lastResult, aggregatedCalls, aggregatedResults, totalSteps,
                        totalInputTokens, totalOutputTokens, totalTokens, totalUncachedInputTokens,
                        totalCacheReadInputTokens, totalCacheWriteInputTokens, totalCacheCreationInputTokens, totalReasoningTokens,
                        inputCost, cacheReadInputCost, cacheCreationInputCost, outputCost, totalCost,
                        currencyMismatch ? null : currency, !currencyMismatch, turns, autoFollowUps, forcedStop);
            }

            AgentListener effectiveListener = listener == null ? null
                    : new ErrorTrackingAgentListener(new StepOffsetAgentListener(listener, totalSteps), turnError);
            CodingAgentResult turnResult = stream
                    ? session.runSingleTurnStream(turnRequest(request, continuationPrompt), effectiveListener, continuationPrompt)
                    : session.runSingleTurn(turnRequest(request, continuationPrompt), continuationPrompt);
            turns += 1;
            totalSteps += turnResult == null ? 0 : turnResult.getSteps();
            totalInputTokens = sumTokens(totalInputTokens, turnResult == null ? null : turnResult.getInputTokens());
            totalOutputTokens = sumTokens(totalOutputTokens, turnResult == null ? null : turnResult.getOutputTokens());
            totalTokens = sumTokens(totalTokens, turnResult == null ? null : turnResult.getTotalTokens());
            totalUncachedInputTokens = sumTokens(totalUncachedInputTokens,
                    turnResult == null ? null : turnResult.getUncachedInputTokens());
            totalCacheReadInputTokens = sumTokens(totalCacheReadInputTokens,
                    turnResult == null ? null : turnResult.getCacheReadInputTokens());
            totalCacheWriteInputTokens = sumTokens(totalCacheWriteInputTokens,
                    turnResult == null ? null : turnResult.getCacheWriteInputTokens());
            totalCacheCreationInputTokens = sumTokens(totalCacheCreationInputTokens,
                    turnResult == null ? null : turnResult.getCacheCreationInputTokens());
            totalReasoningTokens = sumTokens(totalReasoningTokens,
                    turnResult == null ? null : turnResult.getReasoningTokens());
            addCost(inputCost, effectiveInputTokens(turnResult), turnResult == null ? null : turnResult.getInputCost());
            addCost(cacheReadInputCost, turnResult == null ? null : turnResult.getCacheReadInputTokens(),
                    turnResult == null ? null : turnResult.getCacheReadInputCost());
            addCost(cacheCreationInputCost, turnResult == null ? null : turnResult.getCacheCreationInputTokens(),
                    turnResult == null ? null : turnResult.getCacheCreationInputCost());
            addCost(outputCost, turnResult == null ? null : turnResult.getOutputTokens(),
                    turnResult == null ? null : turnResult.getOutputCost());
            addCost(totalCost, hasUsage(turnResult), turnResult == null ? null : turnResult.getTotalCost());
            if (hasKnownCost(turnResult)) {
                String turnCurrency = turnResult.getCurrency();
                if (isBlank(turnCurrency)) {
                    currencyMismatch = true;
                } else if (currency == null) {
                    currency = turnCurrency;
                } else if (!currency.equals(turnCurrency)) {
                    currencyMismatch = true;
                }
            }
            if (turnResult != null && turnResult.getToolCalls() != null) {
                aggregatedCalls.addAll(turnResult.getToolCalls());
            }
            if (turnResult != null && turnResult.getToolResults() != null) {
                aggregatedResults.addAll(turnResult.getToolResults());
            }
            lastResult = turnResult;

            CodingLoopDecision decision = decide(
                    policy,
                    turnResult,
                    session.getLastAutoCompactResult(),
                    session.getLastAutoCompactError(),
                    turns,
                    autoFollowUps,
                    turnError[0]
            );
            session.recordLoopDecision(decision);

            if (!decision.isContinueLoop()) {
                return aggregate(session, lastResult, aggregatedCalls, aggregatedResults, totalSteps,
                        totalInputTokens, totalOutputTokens, totalTokens, totalUncachedInputTokens,
                        totalCacheReadInputTokens, totalCacheWriteInputTokens, totalCacheCreationInputTokens, totalReasoningTokens,
                        inputCost, cacheReadInputCost, cacheCreationInputCost, outputCost, totalCost,
                        currencyMismatch ? null : currency, !currencyMismatch, turns, autoFollowUps, decision);
            }

            autoFollowUps += 1;
            continuationPrompt = decision.getContinuationPrompt();
            request = null;
        }
    }

    private CodingAgentRequest turnRequest(CodingAgentRequest request, String continuationPrompt) {
        return request;
    }

    private CodingLoopDecision decide(CodingLoopPolicy policy,
                                      CodingAgentResult result,
                                      CodingSessionCompactResult compactResult,
                                      Exception compactError,
                                      int turnNumber,
                                      int autoFollowUpsSoFar,
                                      boolean turnError) {
        String outputText = result == null || result.getOutputText() == null ? "" : result.getOutputText().trim();
        boolean compactApplied = compactResult != null;
        boolean approvalBlocked = hasApprovalBlockedResult(result);
        boolean toolError = hasToolError(result);
        boolean explicitQuestion = policy.isStopOnExplicitQuestion() && looksLikeQuestion(outputText);
        boolean candidateContinue = shouldContinue(policy, result, compactApplied, outputText);

        // Structured runtime status is authoritative. Text heuristics must not
        // auto-follow a durable wait or a lower-level execution boundary.
        if (result != null && AgentExecutionStatus.WAITING.equals(result.getExecutionStatus())) {
            return stopDecision(turnNumber, CodingStopReason.NEEDS_USER_INPUT,
                    "Stopped because a tool is waiting for durable external completion.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }
        if (result != null && AgentExecutionStatus.FAILED.equals(result.getExecutionStatus())) {
            return stopDecision(turnNumber, CodingStopReason.ERROR,
                    "Stopped because the Agent slice failed.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }
        if (result != null && AgentExecutionStatus.CONTINUATION_REQUIRED.equals(result.getExecutionStatus())
                && !policy.isAutoContinueEnabled()) {
            return stopDecision(turnNumber, CodingStopReason.CONTINUATION_REQUIRED,
                    "Stopped at the Agent slice boundary; the Harness can resume the coding session.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }

        if (approvalBlocked && policy.isStopOnApprovalBlock()) {
            return stopDecision(turnNumber, CodingStopReason.BLOCKED_BY_APPROVAL, "Stopped because tool approval was rejected.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }
        if (explicitQuestion) {
            return stopDecision(turnNumber, CodingStopReason.NEEDS_USER_INPUT, "Stopped because the assistant asked for user input.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }
        if (toolError && !looksLikeCompleted(outputText)) {
            return stopDecision(turnNumber, CodingStopReason.BLOCKED_BY_TOOL_ERROR, "Stopped because a tool failed and the task could not continue safely.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }
        if (turnError && outputText.isEmpty()
                && (result == null || result.getToolCalls() == null || result.getToolCalls().isEmpty())) {
            return stopDecision(turnNumber, CodingStopReason.ERROR,
                    "Stopped because the model reported an error before producing output.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }
        if (compactError != null && candidateContinue) {
            return stopDecision(turnNumber, CodingStopReason.ERROR, "Stopped because automatic compaction failed before continuation.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }
        if (!candidateContinue || !policy.isAutoContinueEnabled()) {
            return stopDecision(turnNumber, CodingStopReason.COMPLETED, "Stopped after the assistant completed the current task turn.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }
        if (hasPositiveLimit(policy.getMaxAutoFollowUps()) && autoFollowUpsSoFar >= policy.getMaxAutoFollowUps()) {
            return stopDecision(turnNumber, CodingStopReason.MAX_AUTO_FOLLOWUPS_REACHED,
                    "Stopped after reaching the auto-follow-up limit.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }
        if (hasPositiveLimit(policy.getMaxTotalTurns()) && turnNumber >= policy.getMaxTotalTurns()) {
            return stopDecision(turnNumber, CodingStopReason.MAX_TOTAL_TURNS_REACHED,
                    "Stopped after reaching the total turn limit.")
                    .toBuilder()
                    .compactApplied(compactApplied)
                    .build();
        }
        String continueReason = resolveContinueReason(result, compactApplied, outputText);
        CodingLoopDecision seedDecision = CodingLoopDecision.builder()
                .turnNumber(turnNumber)
                .continueLoop(true)
                .continueReason(continueReason)
                .summary(buildContinueSummary(turnNumber, continueReason, compactApplied))
                .compactApplied(compactApplied)
                .build();
        return seedDecision.toBuilder()
                .continuationPrompt(CodingContinuationPrompt.build(seedDecision, result, compactResult, turnNumber + 1))
                .build();
    }

    private boolean shouldContinue(CodingLoopPolicy policy,
                                   CodingAgentResult result,
                                   boolean compactApplied,
                                   String outputText) {
        if (!policy.isAutoContinueEnabled()) {
            return false;
        }
        if (result != null && AgentExecutionStatus.CONTINUATION_REQUIRED.equals(result.getExecutionStatus())) {
            return true;
        }
        if (looksLikeCompleted(outputText)) {
            return false;
        }
        if (result != null && result.getToolCalls() != null && !result.getToolCalls().isEmpty()) {
            return outputText.isEmpty() || looksTransitional(outputText);
        }
        if (compactApplied && policy.isContinueAfterCompact()) {
            return outputText.isEmpty() || looksTransitional(outputText);
        }
        return outputText.isEmpty() || looksTransitional(outputText);
    }

    private String resolveContinueReason(CodingAgentResult result, boolean compactApplied, String outputText) {
        if (compactApplied) {
            return CodingLoopDecision.CONTINUE_AFTER_COMPACTION;
        }
        if (result != null && result.getToolCalls() != null && !result.getToolCalls().isEmpty()) {
            return CodingLoopDecision.CONTINUE_AFTER_TOOL_WORK;
        }
        if (outputText.isEmpty() || looksTransitional(outputText)) {
            return CodingLoopDecision.CONTINUE_AUTONOMOUS_WORK;
        }
        return CodingLoopDecision.CONTINUE_AFTER_TOOL_WORK;
    }

    private String buildContinueSummary(int turnNumber, String continueReason, boolean compactApplied) {
        StringBuilder summary = new StringBuilder();
        summary.append("Auto-continue after turn ").append(turnNumber);
        if (continueReason != null && !continueReason.trim().isEmpty()) {
            summary.append(" (").append(continueReason).append(")");
        }
        if (compactApplied) {
            summary.append(" with compacted context");
        }
        summary.append(".");
        return summary.toString();
    }

    private CodingLoopDecision stopDecision(int turnNumber, CodingStopReason stopReason, String summary) {
        return CodingLoopDecision.builder()
                .turnNumber(turnNumber)
                .continueLoop(false)
                .stopReason(stopReason)
                .summary(summary)
                .build();
    }

    private Long sumTokens(Long total, Long value) {
        if (total == null) {
            return value;
        }
        return value == null ? total : total + value;
    }

    private Long effectiveInputTokens(CodingAgentResult result) {
        if (result == null) {
            return null;
        }
        return result.getUncachedInputTokens() == null
                ? result.getInputTokens() : result.getUncachedInputTokens();
    }

    private boolean hasUsage(CodingAgentResult result) {
        return result != null && (result.getInputTokens() != null || result.getOutputTokens() != null
                || result.getTotalTokens() != null || result.getUncachedInputTokens() != null
                || result.getCacheReadInputTokens() != null || result.getCacheWriteInputTokens() != null
                || result.getCacheCreationInputTokens() != null);
    }

    private boolean hasKnownCost(CodingAgentResult result) {
        return result != null && (result.getInputCost() != null || result.getCacheReadInputCost() != null
                || result.getCacheCreationInputCost() != null || result.getOutputCost() != null
                || result.getTotalCost() != null);
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private void addCost(CostBucket bucket, Long tokens, Double cost) {
        if (tokens == null) {
            return;
        }
        if (cost == null) {
            bucket.unknown = bucket.unknown || tokens.longValue() > 0L;
            return;
        }
        bucket.value += cost.doubleValue();
        bucket.present = true;
    }

    private void addCost(CostBucket bucket, boolean present, Double cost) {
        if (!present) {
            return;
        }
        if (cost == null) {
            bucket.unknown = true;
            return;
        }
        bucket.value += cost.doubleValue();
        bucket.present = true;
    }

    private CodingAgentResult aggregate(CodingSession session,
                                        CodingAgentResult lastResult,
                                        List<io.github.lnyocly.ai4j.agent.tool.AgentToolCall> aggregatedCalls,
                                        List<AgentToolResult> aggregatedResults,
                                        int totalSteps,
                                        Long totalInputTokens,
                                        Long totalOutputTokens,
                                        Long totalTokens,
                                        Long totalUncachedInputTokens,
                                        Long totalCacheReadInputTokens,
                                        Long totalCacheWriteInputTokens,
                                        Long totalCacheCreationInputTokens,
                                        Long totalReasoningTokens,
                                        CostBucket inputCost,
                                        CostBucket cacheReadInputCost,
                                        CostBucket cacheCreationInputCost,
                                        CostBucket outputCost,
                                        CostBucket totalCost,
                                        String currency,
                                        boolean costsComparable,
                                        int turns,
                                        int autoFollowUps,
                                        CodingLoopDecision decision) {
        return CodingAgentResult.builder()
                .runId(lastResult == null ? (session == null ? null : session.getRunId()) : lastResult.getRunId())
                .sessionId(session == null ? null : session.getSessionId())
                .turnId(lastResult == null ? null : lastResult.getTurnId())
                .outputText(lastResult == null ? null : lastResult.getOutputText())
                .rawResponse(lastResult == null ? null : lastResult.getRawResponse())
                .toolCalls(aggregatedCalls.isEmpty() ? Collections.<io.github.lnyocly.ai4j.agent.tool.AgentToolCall>emptyList() : aggregatedCalls)
                .toolResults(aggregatedResults.isEmpty() ? Collections.<AgentToolResult>emptyList() : aggregatedResults)
                .steps(totalSteps)
                .inputTokens(totalInputTokens)
                .outputTokens(totalOutputTokens)
                .totalTokens(totalTokens)
                .uncachedInputTokens(totalUncachedInputTokens)
                .cacheReadInputTokens(totalCacheReadInputTokens)
                .cacheWriteInputTokens(totalCacheWriteInputTokens)
                .cacheCreationInputTokens(totalCacheCreationInputTokens)
                .reasoningTokens(totalReasoningTokens)
                .inputCost(costsComparable ? inputCost.valueOrNull() : null)
                .cacheReadInputCost(costsComparable ? cacheReadInputCost.valueOrNull() : null)
                .cacheCreationInputCost(costsComparable ? cacheCreationInputCost.valueOrNull() : null)
                .outputCost(costsComparable ? outputCost.valueOrNull() : null)
                .totalCost(costsComparable ? totalCost.valueOrNull() : null)
                .currency(currency)
                .turns(turns)
                .stopReason(decision == null ? null : decision.getStopReason())
                .autoContinued(autoFollowUps > 0)
                .autoFollowUpCount(autoFollowUps)
                .lastCompactApplied(decision != null && decision.isCompactApplied())
                .executionStatus(effectiveStatus(lastResult))
                .operationId(lastResult == null ? null : lastResult.getOperationId())
                .waitId(lastResult == null ? null : lastResult.getWaitId())
                .build();
    }

    private AgentExecutionStatus effectiveStatus(CodingAgentResult result) {
        return result == null || result.getExecutionStatus() == null
                ? AgentExecutionStatus.COMPLETED : result.getExecutionStatus();
    }

    private boolean hasApprovalBlockedResult(CodingAgentResult result) {
        if (result == null || result.getToolResults() == null) {
            return false;
        }
        for (AgentToolResult toolResult : result.getToolResults()) {
            if (toolResult != null
                    && toolResult.getOutput() != null
                    && toolResult.getOutput().startsWith(APPROVAL_REJECTED_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasToolError(CodingAgentResult result) {
        if (result == null || result.getToolResults() == null) {
            return false;
        }
        for (AgentToolResult toolResult : result.getToolResults()) {
            if (toolResult != null
                    && toolResult.getOutput() != null
                    && toolResult.getOutput().startsWith(TOOL_ERROR_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    private boolean looksLikeQuestion(String text) {
        return text != null && !text.trim().isEmpty() && QUESTION_PATTERN.matcher(text).find();
    }

    private boolean looksLikeCompleted(String text) {
        return text != null && !text.trim().isEmpty() && COMPLETION_PATTERN.matcher(text.trim()).find();
    }

    private boolean looksTransitional(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        String withoutCode = INLINE_CODE_PATTERN.matcher(
                CODE_FENCE_PATTERN.matcher(text).replaceAll(" ")
        ).replaceAll(" ");
        String normalized = withoutCode.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return false;
        }
        return CONTINUE_PATTERN.matcher(normalized).find();
    }

    private boolean hasPositiveLimit(int limit) {
        return limit > 0;
    }

    private void throwIfInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Coding agent loop interrupted");
        }
    }

    private static final class ErrorTrackingAgentListener implements AgentListener {

        private final AgentListener delegate;
        private final boolean[] errorSeen;

        private ErrorTrackingAgentListener(AgentListener delegate, boolean[] errorSeen) {
            this.delegate = delegate;
            this.errorSeen = errorSeen;
        }

        @Override
        public void onEvent(AgentEvent event) {
            if (event != null && AgentEventType.ERROR == event.getType() && errorSeen != null) {
                errorSeen[0] = true;
            }
            if (delegate != null) {
                delegate.onEvent(event);
            }
        }
    }

    private static final class StepOffsetAgentListener implements AgentListener {

        private final AgentListener delegate;
        private final int stepOffset;

        private StepOffsetAgentListener(AgentListener delegate, int stepOffset) {
            this.delegate = delegate;
            this.stepOffset = Math.max(0, stepOffset);
        }

        @Override
        public void onEvent(AgentEvent event) {
            if (delegate == null) {
                return;
            }
            if (event == null) {
                delegate.onEvent(null);
                return;
            }
            Integer originalStep = event.getStep();
            int adjustedStep = originalStep == null ? stepOffset : originalStep + stepOffset;
            delegate.onEvent(AgentEvent.builder()
                    .eventId(event.getEventId())
                    .runId(event.getRunId())
                    .sessionId(event.getSessionId())
                    .turnId(event.getTurnId())
                    .type(event.getType())
                    .step(adjustedStep)
                    .message(event.getMessage())
                    .payload(event.getPayload())
                    .build());
        }
    }

    private static final class CostBucket {
        private double value;
        private boolean present;
        private boolean unknown;

        private Double valueOrNull() {
            return unknown || !present ? null : Double.valueOf(value);
        }
    }
}
