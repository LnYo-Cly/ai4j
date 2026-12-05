package io.github.lnyocly.ai4j.agent.runtime;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.util.AgentJson;
import io.github.lnyocly.ai4j.agent.AgentExecutionStatus;
import io.github.lnyocly.ai4j.agent.AgentOptions;
import io.github.lnyocly.ai4j.agent.AgentRequest;
import io.github.lnyocly.ai4j.agent.AgentResult;
import io.github.lnyocly.ai4j.agent.context.ContextProjection;
import io.github.lnyocly.ai4j.agent.context.ContextProjector;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventPublisher;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.agent.event.AgentListener;
import io.github.lnyocly.ai4j.agent.lifecycle.AgentLifecycleHookDispatcher;
import io.github.lnyocly.ai4j.agent.memory.AgentMemory;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.subagent.HandoffPolicyException;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCallSanitizer;
import io.github.lnyocly.ai4j.agent.tool.AgentToolExecution;
import io.github.lnyocly.ai4j.agent.tool.AgentToolExecutionStatus;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.agent.interceptor.ToolInterceptor;
import io.github.lnyocly.ai4j.agent.interceptor.ToolCallDecision;
import io.github.lnyocly.ai4j.agent.interceptor.PromptInterceptor;
import io.github.lnyocly.ai4j.agent.interceptor.PromptDecision;
import io.github.lnyocly.ai4j.agent.sandbox.SandboxProvider;
import io.github.lnyocly.ai4j.agent.sandbox.SandboxSession;
import io.github.lnyocly.ai4j.agent.sandbox.SandboxResult;
import io.github.lnyocly.ai4j.agent.skill.AgentSkillRuntimeSupport;
import io.github.lnyocly.ai4j.agent.compact.CompactPolicy;
import io.github.lnyocly.ai4j.agent.control.AgentControlFlowException;
import io.github.lnyocly.ai4j.agent.compact.CompactResult;
import io.github.lnyocly.ai4j.agent.interceptor.ModelRequestHook;
import io.github.lnyocly.ai4j.agent.memory.MemorySnapshot;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.agent.tool.AgentToolVisibility;
import io.github.lnyocly.ai4j.extension.lifecycle.AgentLifecycleEventType;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.response.entity.ResponseItem;
import io.github.lnyocly.ai4j.platform.openai.tool.ToolCall;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public abstract class BaseAgentRuntime implements io.github.lnyocly.ai4j.agent.AgentRuntime {

    private final ConcurrentHashMap<Thread, AtomicInteger> runningThreadDepths =
            new ConcurrentHashMap<Thread, AtomicInteger>();
    private final Set<Thread> cancelledThreads = Collections.newSetFromMap(
            new ConcurrentHashMap<Thread, Boolean>());

    @Override
    public void cancel() {
        for (Thread thread : runningThreadDepths.keySet()) {
            if (thread != null) {
                cancelledThreads.add(thread);
                thread.interrupt();
            }
        }
    }

    /** Marks the current invocation as independently cancellable (re-entrant for nested runs). */
    protected final void beginRun() {
        Thread current = Thread.currentThread();
        AtomicInteger depth = runningThreadDepths.get(current);
        if (depth == null) {
            cancelledThreads.remove(current);
            runningThreadDepths.put(current, new AtomicInteger(1));
        } else {
            depth.incrementAndGet();
        }
    }

    /** Clears one re-entrant invocation level; removes thread state only when the outermost run ends. */
    protected final void finishRun() {
        Thread current = Thread.currentThread();
        AtomicInteger depth = runningThreadDepths.get(current);
        if (depth == null) {
            cancelledThreads.remove(current);
            return;
        }
        if (depth.decrementAndGet() <= 0) {
            runningThreadDepths.remove(current);
            cancelledThreads.remove(current);
        }
    }

    protected String runtimeName() {
        return "base";
    }

    protected String runtimeInstructions() {
        return null;
    }

    @Override
    public AgentResult run(AgentContext context, AgentRequest request) throws Exception {
        beginRun();
        try {
            return runInternal(context, request, null);
        } finally {
            finishRun();
        }
    }

    @Override
    public void runStream(AgentContext context, AgentRequest request, AgentListener listener) throws Exception {
        beginRun();
        try {
            runInternal(context, request, listener);
        } finally {
            finishRun();
        }
    }

    @Override
    public AgentResult runStreamResult(AgentContext context, AgentRequest request, AgentListener listener) throws Exception {
        beginRun();
        try {
            return runInternal(context, request, listener);
        } finally {
            finishRun();
        }
    }

    protected AgentResult runInternal(AgentContext context, AgentRequest request, AgentListener listener) throws Exception {
        context = AgentSkillRuntimeSupport.apply(context, request);
        AgentOptions options = context.getOptions();
        int maxSteps = options == null ? AgentOptions.DEFAULT_MAX_STEPS : options.getMaxSteps();
        long wallClockTimeoutMs = options == null ? AgentOptions.DEFAULT_WALL_CLOCK_TIMEOUT_MS : options.getWallClockTimeoutMillis();
        long maxTokenBudget = options == null ? AgentOptions.UNLIMITED_TOKEN_BUDGET : options.getMaxTokenBudget();
        long startTime = System.currentTimeMillis();
        boolean stream = listener != null && options != null && options.isStream();
        String sessionId = request == null ? null : trimToNull(request.getMetadataString(AgentRequest.METADATA_KEY_SESSION_ID));
        if (sessionId == null) {
            sessionId = trimToNull(context.getSessionId());
        }
        String runId = request == null ? null : trimToNull(request.getMetadataString(AgentRequest.METADATA_KEY_RUN_ID));
        if (runId == null) {
            runId = UUID.randomUUID().toString();
        }
        String turnId = request == null ? null : trimToNull(request.getMetadataString(AgentRequest.METADATA_KEY_TURN_ID));
        if (turnId == null) {
            turnId = "turn_" + UUID.randomUUID().toString().replace("-", "");
        }

        AgentMemory memory = context.getMemory();
        if (memory == null) {
            throw new IllegalStateException("memory is required");
        }

        if (request != null && request.getInput() != null) {
            Object rawInput = request.getInput();
            Object effectiveInput = rawInput;
            PromptInterceptor promptInterceptor = context.getPromptInterceptor();
            if (promptInterceptor != null && rawInput instanceof String) {
                PromptDecision decision = promptInterceptor.beforePrompt((String) rawInput, context);
                if (decision == null) {
                    decision = PromptDecision.allow();
                }
                switch (decision.getType()) {
                    case BLOCK:
                        String reason = decision.getReason() == null ? "blocked by prompt interceptor" : decision.getReason();
                        publish(context, listener, AgentEventType.FINAL_OUTPUT, 0, "PROMPT_BLOCKED: " + reason, null, runId, sessionId, turnId);
                        return AgentResult.builder()
                                .runId(runId)
                                .sessionId(sessionId)
                                .turnId(turnId)
                                .outputText("PROMPT_BLOCKED: " + reason)
                                .steps(0)
                                .executionStatus(AgentExecutionStatus.COMPLETED)
                                .build();
                    case MODIFY:
                        effectiveInput = decision.getModifiedInput();
                        break;
                    case ALLOW:
                    default:
                        break;
                }
            }
            memory.addUserInput(effectiveInput);
            publish(context, listener, AgentEventType.USER_INPUT, 0, null, effectiveInput, runId, sessionId, turnId);
        }

        List<AgentToolCall> toolCalls = new ArrayList<>();
        List<AgentToolResult> toolResults = new ArrayList<>();
        int step = 0;
        AgentModelResult lastResult = null;
        AgentUsageAccumulator usage = new AgentUsageAccumulator();
        boolean stepLimited = maxSteps > 0;

        while (!stepLimited || step < maxSteps) {
            throwIfInterrupted();
            throwIfCancelled();
            if (wallClockTimeoutMs > 0 && System.currentTimeMillis() - startTime >= wallClockTimeoutMs) {
                throw new TimeoutException("Agent run exceeded wall-clock timeout of " + wallClockTimeoutMs + " ms");
            }
            // auto-compaction: if the policy says the context is too large, compact before building
            // the prompt for this step (same trigger point as pi: before the model call).
            autoCompactIfNecessary(context, listener, step, runId, sessionId, turnId);
            publish(context, listener, AgentEventType.STEP_START, step, runtimeName(), null, runId, sessionId, turnId);
            dispatchLifecycle(context, AgentLifecycleEventType.BEFORE_TURN, step, runtimeName(), null);

            AgentPrompt prompt = buildPrompt(context, memory, stream, step, listener, runId, sessionId, turnId);
            AgentModelResult modelResult = executeModel(context, prompt, listener, step, stream, runId, sessionId, turnId);
            throwIfInterrupted();
            lastResult = modelResult;
            if (modelResult != null) {
                usage.add(modelResult);
                if (usage.exceeds(maxTokenBudget)) {
                    throw new TimeoutException("Agent run exceeded token budget of " + maxTokenBudget + " tokens");
                }
            }

            List<AgentToolCall> calls = normalizeToolCalls(modelResult == null ? null : modelResult.getToolCalls(), step);
            if (modelResult != null && modelResult.getMemoryItems() != null) {
                // A provider may omit a call id (or return a protocol-specific item whose id
                // is not copied into AgentToolCall). Normalize the call first, then align the
                // provider memory item before it is persisted. Otherwise the next request can
                // contain assistant id=null and function_call_output.call_id=synthetic-id.
                List<Object> alignedItems = alignMemoryItems(modelResult.getMemoryItems(), calls);
                memory.addOutputItems(alignedItems);
                publish(context, listener, AgentEventType.MEMORY_ITEMS_APPENDED, step, null, alignedItems, runId, sessionId, turnId);
            }
            if (calls == null || calls.isEmpty()) {
                String outputText = modelResult == null ? "" : modelResult.getOutputText();
                publish(context, listener, AgentEventType.FINAL_OUTPUT, step, outputText, modelResult == null ? null : modelResult.getRawResponse(), runId, sessionId, turnId);
                dispatchLifecycle(context, AgentLifecycleEventType.AFTER_TURN, step, runtimeName(), modelResult);
                publish(context, listener, AgentEventType.STEP_END, step, runtimeName(), null, runId, sessionId, turnId);
                AgentResult.AgentResultBuilder result = AgentResult.builder()
                        .runId(runId)
                        .sessionId(sessionId)
                        .turnId(turnId)
                        .outputText(outputText)
                        .rawResponse(modelResult == null ? null : modelResult.getRawResponse())
                        .toolCalls(toolCalls)
                        .toolResults(toolResults)
                        .steps(step + 1)
                        .executionStatus(AgentExecutionStatus.COMPLETED);
                return usage.applyTo(result, context).build();
            }

            List<AgentToolCall> validatedCalls = new ArrayList<AgentToolCall>();
            for (AgentToolCall call : calls) {
                toolCalls.add(call);
                publish(context, listener, AgentEventType.TOOL_CALL, step, call.getName(), call, runId, sessionId, turnId);
                String validationError = AgentToolCallSanitizer.validationError(call);
                if (validationError == null) {
                    validatedCalls.add(call);
                    continue;
                }
                String output = buildToolValidationErrorOutput(call, validationError);
                AgentToolResult toolResult = AgentToolResult.builder()
                        .name(call.getName())
                        .callId(call.getCallId())
                        .output(output)
                        .ok(Boolean.FALSE)
                        .error(validationError)
                        .status(AgentToolExecutionStatus.FAILED)
                        .build();
                toolResults.add(toolResult);
                memory.addToolOutput(call.getCallId(), output);
                publish(context, listener, AgentEventType.TOOL_RESULT, step, output, toolResult, runId, sessionId, turnId);
            }

            boolean parallelExecution = Boolean.TRUE.equals(context.getParallelToolCalls()) && validatedCalls.size() > 1;
            List<AgentToolResult> executed;
            try {
                executed = parallelExecution
                        ? executeToolCallsInParallel(context, validatedCalls, step, listener, runId, sessionId, turnId)
                        : executeToolCallsSequential(context, validatedCalls, step, listener, runId, sessionId, turnId);
            } catch (AgentControlFlowException controlFlow) {
                // #262: 宿主介入中断——已进历史的 tool_use 必须有配对 tool_result，
                // 否则 anthropic_messages 等协议在恢复回合时按 invalid params 400 拒绝。
                for (AgentToolCall unmatchedCall : validatedCalls) {
                    String interruptedOutput = "HOST_INPUT_REQUIRED: tool execution interrupted for host mediation; "
                            + "the conversation continues with a follow-up host/user message.";
                    memory.addToolOutput(unmatchedCall.getCallId(), interruptedOutput);
                    publish(context, listener, AgentEventType.TOOL_RESULT, step, interruptedOutput,
                            AgentToolResult.builder()
                                    .name(unmatchedCall.getName())
                                    .callId(unmatchedCall.getCallId())
                                    .output(interruptedOutput)
                                    .ok(Boolean.FALSE)
                                    .build(),
                            runId, sessionId, turnId);
                }
                throw controlFlow;
            }
            throwIfInterrupted();

            for (int i = 0; i < validatedCalls.size(); i++) {
                AgentToolCall call = validatedCalls.get(i);
                AgentToolResult toolResult = executed.get(i);  // 已含 output + 可选 trace（RagTool 暴露的 RagResult）
                toolResults.add(toolResult);
                memory.addToolOutput(call.getCallId(), toolResult.getOutput());
                publish(context, listener, AgentEventType.TOOL_RESULT, step, toolResult.getOutput(), toolResult, runId, sessionId, turnId);
            }

            dispatchLifecycle(context, AgentLifecycleEventType.AFTER_TURN, step, runtimeName(), modelResult);
            publish(context, listener, AgentEventType.STEP_END, step, runtimeName(), null, runId, sessionId, turnId);
            AgentToolResult waitingResult = firstWaiting(executed);
            if (waitingResult != null) {
                AgentResult.AgentResultBuilder waiting = AgentResult.builder()
                        .runId(runId)
                        .sessionId(sessionId)
                        .turnId(turnId)
                        .outputText(modelResult == null ? "" : modelResult.getOutputText())
                        .rawResponse(modelResult == null ? null : modelResult.getRawResponse())
                        .toolCalls(toolCalls)
                        .toolResults(toolResults)
                        .steps(step + 1)
                        .executionStatus(AgentExecutionStatus.WAITING)
                        .operationId(waitingResult.getOperationId())
                        .waitId(waitingResult.getWaitId());
                return usage.applyTo(waiting, context).build();
            }
            step += 1;
        }

        String outputText = lastResult == null ? "" : lastResult.getOutputText();
        AgentResult.AgentResultBuilder result = AgentResult.builder()
                .runId(runId)
                .sessionId(sessionId)
                .turnId(turnId)
                .outputText(outputText)
                .rawResponse(lastResult == null ? null : lastResult.getRawResponse())
                .toolCalls(toolCalls)
                .toolResults(toolResults)
                .steps(step)
                .executionStatus(AgentExecutionStatus.CONTINUATION_REQUIRED);
        return usage.applyTo(result, context).build();
    }

    private AgentToolResult firstWaiting(List<AgentToolResult> results) {
        if (results == null) {
            return null;
        }
        for (AgentToolResult result : results) {
            if (result != null && result.isWaiting()) {
                return result;
            }
        }
        return null;
    }

    /**
     * Checks if the CompactPolicy says the context is too large; if so, fires BEFORE_COMPACT,
     * runs the compaction, restores the memory, and fires ON_COMPACT. Called at the top of each
     * step (before the prompt is built) — the same trigger point pi uses.
     */
    private void autoCompactIfNecessary(AgentContext context, AgentListener listener,
                                        int step, String runId, String sessionId, String turnId) {
        CompactPolicy policy = context == null ? null : context.getCompactPolicy();
        if (policy == null) {
            return;
        }
        AgentMemory memory = context.getMemory();
        if (memory == null) {
            return;
        }
        MemorySnapshot snapshot = memory.snapshot();
        if (snapshot == null || !policy.shouldCompact(snapshot)) {
            return;
        }
        dispatchLifecycle(context, AgentLifecycleEventType.BEFORE_COMPACT, step, runtimeName(), snapshot);
        try {
            CompactResult result = policy.compact(snapshot);
            if (result != null && result.getMemory() != null) {
                memory.restore(result.getMemory());
            }
            publish(context, listener, AgentEventType.MEMORY_COMPRESS, step, "compacted",
                    result, runId, sessionId, turnId);
            dispatchLifecycle(context, AgentLifecycleEventType.ON_COMPACT, step, runtimeName(), result);
        } catch (Exception e) {
            // compaction failure must not break the run — log and continue with un-compacted memory
        }
    }

    protected final void throwIfInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Agent run interrupted");
        }
    }

    protected final void throwIfCancelled() throws InterruptedException {
        throwIfInterrupted();
        if (cancelledThreads.contains(Thread.currentThread())) {
            throw new InterruptedException("Agent run cancelled");
        }
    }

    private List<AgentToolCall> normalizeToolCalls(List<AgentToolCall> calls, int step) {
        List<AgentToolCall> normalized = new ArrayList<AgentToolCall>();
        if (calls == null || calls.isEmpty()) {
            return normalized;
        }
        int index = 0;
        for (AgentToolCall call : calls) {
            if (call == null) {
                index++;
                continue;
            }
            String callId = trimToNull(call.getCallId());
            if (callId == null) {
                callId = "tool_step_" + step + "_" + index;
            }
            normalized.add(AgentToolCall.builder()
                    .callId(callId)
                    .name(trimToNull(call.getName()))
                    .arguments(call.getArguments())
                    .type(call.getType())
                    .metadata(call.getMetadata() == null
                            ? null : new LinkedHashMap<String, Object>(call.getMetadata()))
                    .build());
            index++;
        }
        return normalized;
    }

    /**
     * Keeps the protocol-specific assistant item and the runtime's normalized calls on the same
     * call-id. AgentModelClient implementations normally return maps, but ChatMessage and
     * Responses ResponseItem values are also valid memory entries, so all three representations
     * are aligned here without imposing one provider format on the generic runtime.
     */
    private List<Object> alignMemoryItems(List<Object> memoryItems, List<AgentToolCall> normalizedCalls) {
        if (memoryItems == null || memoryItems.isEmpty()
                || normalizedCalls == null || normalizedCalls.isEmpty()) {
            return memoryItems;
        }
        ToolCallMatcher matcher = new ToolCallMatcher(normalizedCalls);
        List<Object> aligned = new ArrayList<Object>(memoryItems.size());
        for (Object item : memoryItems) {
            if (item instanceof Map) {
                aligned.add(alignMap((Map<?, ?>) item, matcher));
            } else if (item instanceof ChatMessage) {
                aligned.add(alignChatMessage((ChatMessage) item, matcher));
            } else if (item instanceof ResponseItem) {
                aligned.add(alignResponseItem((ResponseItem) item, matcher));
            } else {
                aligned.add(item);
            }
        }
        return aligned;
    }

    private ChatMessage alignChatMessage(ChatMessage message, ToolCallMatcher matcher) {
        if (message == null || message.getToolCalls() == null) {
            return message;
        }
        for (ToolCall toolCall : message.getToolCalls()) {
            if (toolCall == null) {
                continue;
            }
            ToolCall.Function function = toolCall.getFunction();
            AgentToolCall normalized = matcher.match(toolCall.getId(),
                    function == null ? null : function.getName(),
                    function == null ? null : function.getArguments());
            if (normalized != null) {
                toolCall.setId(normalized.getCallId());
            }
        }
        return message;
    }

    private ResponseItem alignResponseItem(ResponseItem item, ToolCallMatcher matcher) {
        if (item == null || !"function_call".equals(item.getType())) {
            return item;
        }
        AgentToolCall normalized = matcher.match(item.getCallId(), item.getName(), item.getArguments());
        if (normalized != null) {
            item.setCallId(normalized.getCallId());
        }
        return item;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> alignMap(Map<?, ?> source, ToolCallMatcher matcher) {
        Map<String, Object> copy = new LinkedHashMap<String, Object>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() != null) {
                copy.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }

        Object rawToolCalls = source.get("tool_calls");
        if (rawToolCalls instanceof List) {
            List<Object> calls = new ArrayList<Object>();
            for (Object rawCall : (List<Object>) rawToolCalls) {
                if (!(rawCall instanceof Map)) {
                    calls.add(rawCall);
                    continue;
                }
                Map<?, ?> callMap = (Map<?, ?>) rawCall;
                Map<String, Object> callCopy = new LinkedHashMap<String, Object>();
                for (Map.Entry<?, ?> entry : callMap.entrySet()) {
                    if (entry.getKey() != null) {
                        callCopy.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                }
                Map<?, ?> function = callMap.get("function") instanceof Map
                        ? (Map<?, ?>) callMap.get("function") : null;
                AgentToolCall normalized = matcher.match(
                        stringValue(callMap.get("id")),
                        stringValue(function == null ? callMap.get("name") : function.get("name")),
                        stringValue(function == null ? callMap.get("arguments") : function.get("arguments")));
                if (normalized != null) {
                    callCopy.put("id", normalized.getCallId());
                }
                calls.add(callCopy);
            }
            copy.put("tool_calls", calls);
        }

        String type = stringValue(source.get("type"));
        if ("function_call".equals(type)) {
            AgentToolCall normalized = matcher.match(stringValue(source.get("call_id")),
                    stringValue(source.get("name")), stringValue(source.get("arguments")));
            if (normalized != null) {
                copy.put("call_id", normalized.getCallId());
            }
        } else if ("tool_use".equals(type)) {
            AgentToolCall normalized = matcher.match(stringValue(source.get("id")),
                    stringValue(source.get("name")), stringValue(source.get("input")));
            if (normalized != null) {
                copy.put("id", normalized.getCallId());
            }
        }

        Object rawContent = source.get("content");
        if (rawContent instanceof List) {
            List<Object> content = new ArrayList<Object>();
            for (Object part : (List<Object>) rawContent) {
                content.add(part instanceof Map ? alignMap((Map<?, ?>) part, matcher) : part);
            }
            copy.put("content", content);
        }
        return copy;
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static final class ToolCallMatcher {
        private final List<AgentToolCall> calls;
        private final boolean[] matched;

        private ToolCallMatcher(List<AgentToolCall> calls) {
            this.calls = calls;
            this.matched = new boolean[calls.size()];
        }

        private AgentToolCall match(String callId, String name, String arguments) {
            String normalizedId = trim(callId);
            if (normalizedId != null) {
                for (int i = 0; i < calls.size(); i++) {
                    AgentToolCall candidate = calls.get(i);
                    if (!matched[i] && normalizedId.equals(trim(candidate.getCallId()))) {
                        return use(i);
                    }
                }
            }
            String normalizedName = trim(name);
            String normalizedArguments = trim(arguments);
            if (normalizedName != null) {
                for (int i = 0; i < calls.size(); i++) {
                    AgentToolCall candidate = calls.get(i);
                    if (matched[i] || !normalizedName.equals(trim(candidate.getName()))) {
                        continue;
                    }
                    if (normalizedArguments == null
                            || normalizedArguments.equals(trim(candidate.getArguments()))) {
                        return use(i);
                    }
                }
            }
            for (int i = 0; i < calls.size(); i++) {
                if (!matched[i]) {
                    return use(i);
                }
            }
            return null;
        }

        private AgentToolCall use(int index) {
            matched[index] = true;
            return calls.get(index);
        }

        private static String trim(String value) {
            if (value == null) {
                return null;
            }
            String trimmed = value.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
    }

    protected AgentPrompt buildPrompt(AgentContext context, AgentMemory memory, boolean stream) {
        return buildPrompt(context, memory, stream, 0, null, null, context.getSessionId(), null);
    }

    protected AgentPrompt buildPrompt(AgentContext context,
                                      AgentMemory memory,
                                      boolean stream,
                                      int step,
                                      AgentListener listener) {
        return buildPrompt(context, memory, stream, step, listener, null, context.getSessionId(), null);
    }

    protected AgentPrompt buildPrompt(AgentContext context,
                                      AgentMemory memory,
                                      boolean stream,
                                      int step,
                                      AgentListener listener,
                                      String runId,
                                      String sessionId,
                                      String turnId) {
        if (context.getModel() == null || context.getModel().trim().isEmpty()) {
            throw new IllegalStateException("model is required");
        }
        AgentOptions options = context.getOptions();
        String systemPrompt = mergeText(context.getSystemPrompt(), runtimeInstructions());

        List<Object> tools = visibleTools(context);
        List<Object> promptItems = projectItems(context, memory.getItems(), step, listener, runId, sessionId, turnId);
        AgentPrompt.AgentPromptBuilder builder = AgentPrompt.builder()
                .model(context.getModel())
                .items(promptItems)
                .systemPrompt(systemPrompt)
                .instructions(context.getInstructions())
                .tools(tools)
                .toolChoice(context.getToolChoice())
                .parallelToolCalls(context.getParallelToolCalls())
                .temperature(context.getTemperature())
                .topP(context.getTopP())
                .maxOutputTokens(context.getMaxOutputTokens())
                .reasoning(context.getReasoning())
                .store(context.getStore())
                .stream(stream)
                .user(context.getUser())
                .extraBody(context.getExtraBody())
                .streamExecution(options == null ? null : options.getStreamExecution());

        return builder.build();
    }

    /**
     * Returns the model-facing registry snapshot. The executor continues to
     * use the full context registry; visibility is intentionally a request
     * projection rather than an authorization mechanism.
     */
    protected List<Object> visibleTools(AgentContext context) {
        if (context == null || context.getToolRegistry() == null) {
            return null;
        }
        List<Object> registered = context.getToolRegistry().getTools();
        AgentToolVisibility visibility = context.getToolVisibility();
        return visibility == null ? registered : visibility.filter(registered);
    }

    protected List<Object> projectItems(AgentContext context, List<Object> items, int step, AgentListener listener) {
        return projectItems(context, items, step, listener, null, context.getSessionId(), null);
    }

    protected List<Object> projectItems(AgentContext context,
                                        List<Object> items,
                                        int step,
                                        AgentListener listener,
                                        String runId,
                                        String sessionId,
                                        String turnId) {
        ContextProjector projector = context.getContextProjector();
        if (projector == null) {
            return items;
        }
        ContextProjection projection = projector.project(items, context.getContextBudget());
        if (projection != null && projection.getReport() != null) {
            publish(context, listener, AgentEventType.MEMORY_COMPRESS, step, "context projection", projection.getReport(), runId, sessionId, turnId);
        }
        return projection == null ? items : projection.getItems();
    }

    protected AgentModelResult executeModel(AgentContext context, AgentPrompt prompt, AgentListener listener, int step, boolean stream, String runId, String sessionId, String turnId) throws Exception {
        // beforeModelRequest interception: allow modifying the full prompt (system, items, temperature, etc.)
        ModelRequestHook modelHook = context.getModelRequestHook();
        if (modelHook != null) {
            AgentPrompt modified = modelHook.beforeModelRequest(prompt, context);
            if (modified != null) {
                prompt = modified;
            }
        }
        dispatchLifecycle(context, AgentLifecycleEventType.BEFORE_MODEL_REQUEST, step, runtimeName(), prompt);
        publish(context, listener, AgentEventType.MODEL_REQUEST, step, null, prompt, runId, sessionId, turnId);
        AgentModelResult result;
        if (stream) {
            final boolean[] streamedReasoning = new boolean[]{false};
            final boolean[] streamedText = new boolean[]{false};
            AgentModelStreamListener streamListener = new AgentModelStreamListener() {
                @Override
                public void onReasoningDelta(String delta) {
                    if (delta != null && !delta.isEmpty()) {
                        streamedReasoning[0] = true;
                        publish(context, listener, AgentEventType.MODEL_REASONING, step, delta, null, runId, sessionId, turnId);
                    }
                }

                @Override
                public void onDeltaText(String delta) {
                    if (delta != null && !delta.isEmpty()) {
                        streamedText[0] = true;
                        publish(context, listener, AgentEventType.MODEL_RESPONSE, step, delta, null, runId, sessionId, turnId);
                    }
                }

                @Override
                public void onToolCall(AgentToolCall call) {
                    if (call != null) {
                        publish(context, listener, AgentEventType.TOOL_CALL, step, call.getName(), call, runId, sessionId, turnId);
                    }
                }

                @Override
                public void onEvent(Object event) {
                    publish(context, listener, AgentEventType.MODEL_RESPONSE, step, null, event, runId, sessionId, turnId);
                }

                @Override
                public void onError(Throwable t) {
                    publish(context, listener, AgentEventType.ERROR, step, t == null ? null : t.getMessage(), t, runId, sessionId, turnId);
                }

                @Override
                public void onRetry(String message, int attempt, int maxAttempts, Throwable cause) {
                    publish(context, listener, AgentEventType.MODEL_RETRY, step, message, retryPayload(attempt, maxAttempts, cause), runId, sessionId, turnId);
                }
            };
            result = context.getModelClient().createStream(prompt, streamListener);
            if (!streamedReasoning[0] && result != null && result.getReasoningText() != null && !result.getReasoningText().isEmpty()) {
                publish(context, listener, AgentEventType.MODEL_REASONING, step, result.getReasoningText(), null, runId, sessionId, turnId);
            }
            if (!streamedText[0] && result != null && result.getOutputText() != null && !result.getOutputText().isEmpty()) {
                publish(context, listener, AgentEventType.MODEL_RESPONSE, step, result.getOutputText(), null, runId, sessionId, turnId);
            }
            publish(context, listener, AgentEventType.MODEL_RESPONSE, step, null, result == null ? null : result.getRawResponse(), runId, sessionId, turnId);
        } else {
            result = context.getModelClient().create(prompt);
            if (result != null && result.getReasoningText() != null && !result.getReasoningText().isEmpty()) {
                publish(context, listener, AgentEventType.MODEL_REASONING, step, result.getReasoningText(), null, runId, sessionId, turnId);
            }
            if (result != null && result.getOutputText() != null && !result.getOutputText().isEmpty()) {
                publish(context, listener, AgentEventType.MODEL_RESPONSE, step, result.getOutputText(), null, runId, sessionId, turnId);
            }
            publish(context, listener, AgentEventType.MODEL_RESPONSE, step, null, result == null ? null : result.getRawResponse(), runId, sessionId, turnId);
        }
        dispatchLifecycle(context, AgentLifecycleEventType.AFTER_MODEL_RESPONSE, step, runtimeName(), result);
        return result;
    }

    protected AgentModelResult executeModel(AgentContext context, AgentPrompt prompt, AgentListener listener, int step, boolean stream) throws Exception {
        return executeModel(context, prompt, listener, step, stream, null, context.getSessionId(), null);
    }

    private Map<String, Object> retryPayload(int attempt, int maxAttempts, Throwable cause) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("attempt", attempt);
        payload.put("maxAttempts", maxAttempts);
        if (cause != null && cause.getMessage() != null && !cause.getMessage().trim().isEmpty()) {
            payload.put("reason", cause.getMessage().trim());
        }
        return payload;
    }

    protected String executeTool(AgentContext context, AgentToolCall call) throws Exception {
        return executeTool(context, call, null, null);
    }

    protected String executeTool(AgentContext context,
                                 AgentToolCall call,
                                 Integer step,
                                 AgentListener listener) throws Exception {
        return executeTool(context, call, step, listener, null, context.getSessionId(), null);
    }

    protected String executeTool(AgentContext context,
                                 AgentToolCall call,
                                 Integer step,
                                 AgentListener listener,
                                 String runId,
                                 String sessionId,
                                 String turnId) throws Exception {
        AgentToolResult result = executeToolResult(context, call, step, listener, runId, sessionId, turnId);
        return result == null ? null : result.getOutput();
    }

    /**
     * Executes a tool while preserving structured asynchronous state. The
     * legacy string method above remains the compatibility surface used by
     * older custom runtimes.
     */
    protected AgentToolResult executeToolResult(AgentContext context,
                                                AgentToolCall call,
                                                Integer step,
                                                AgentListener listener,
                                                String runId,
                                                String sessionId,
                                                String turnId) throws Exception {
        ToolExecutor executor = context.getToolExecutor();
        if (executor == null) {
            throw new IllegalStateException("toolExecutor is required");
        }
        AgentToolCall effectiveCall = call;
        ToolInterceptor interceptor = context.getToolInterceptor();
        if (interceptor != null) {
            ToolCallDecision decision = interceptor.beforeToolCall(call, context);
            if (decision == null) {
                decision = ToolCallDecision.allow();
            }
            switch (decision.getType()) {
                case BLOCK:
                    return result(call, buildBlockedOutput(call, decision.getReason()), AgentToolExecutionStatus.FAILED);
                case MODIFY:
                    effectiveCall = decision.getModifiedCall();
                    break;
                case ROUTE_TO:
                    return result(call, routeToSandbox(context, call, decision), AgentToolExecutionStatus.COMPLETED);
                case ALLOW:
                default:
                    break;
            }
        }
        final AgentToolCall callToRun = effectiveCall;
        try {
            dispatchLifecycle(context, AgentLifecycleEventType.BEFORE_TOOL_CALL, step == null ? 0 : step, callToRun == null ? null : callToRun.getName(), callToRun);
            AgentToolResult toolResult = AgentToolExecutionScope.runWithEmitter(new AgentToolExecutionScope.EventEmitter() {
                @Override
                public void emit(AgentEventType type, String message, Object payload) {
                    publish(context, listener, type, step == null ? 0 : step, message, payload, runId, sessionId, turnId);
                }
            }, new AgentToolExecutionScope.ScopeCallable<AgentToolResult>() {
                @Override
                public AgentToolResult call() throws Exception {
                    return executeToolInvocation(executor, callToRun);
                }
            });
            toolResult = normalizeToolResult(callToRun, toolResult);
            // PostToolUse interception: a hook may veto the result (e.g. output leaked a secret).
            if (interceptor != null) {
                ToolCallDecision after = interceptor.afterToolCall(callToRun, toolResult.getOutput(), context);
                if (after != null && after.getType() == ToolCallDecision.Type.BLOCK) {
                    return result(callToRun, buildBlockedOutput(callToRun, after.getReason()), AgentToolExecutionStatus.FAILED);
                }
            }
            return toolResult;
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            throw interruptedException;
        } catch (HandoffPolicyException handoffPolicyException) {
            throw handoffPolicyException;
        } catch (AgentControlFlowException controlFlowException) {
            // #262: 宿主介入（审批/用户输入）必须中断循环并抛给调用方，禁止降级为 TOOL_ERROR。
            throw controlFlowException;
        } catch (Exception ex) {
            return result(callToRun, buildToolErrorOutput(callToRun, ex), AgentToolExecutionStatus.FAILED);
        } finally {
            dispatchLifecycle(context, AgentLifecycleEventType.AFTER_TOOL_CALL, step == null ? 0 : step, callToRun == null ? null : callToRun.getName(), callToRun);
        }
    }

    private AgentToolResult executeToolInvocation(ToolExecutor executor,
                                                  AgentToolCall call) throws Exception {
        if (executor instanceof io.github.lnyocly.ai4j.agent.tool.AsyncToolExecutor) {
            AgentToolExecution execution = ((io.github.lnyocly.ai4j.agent.tool.AsyncToolExecutor) executor).start(call);
            if (execution == null) {
                return result(call, null, AgentToolExecutionStatus.COMPLETED);
            }
            AgentToolResult initial = execution.isPending()
                    ? execution.getInitialResult()
                    : execution.await();
            return normalizeToolResult(call, initial);
        }
        return result(call, executor.execute(call), AgentToolExecutionStatus.COMPLETED);
    }

    private AgentToolResult normalizeToolResult(AgentToolCall call, AgentToolResult source) {
        AgentToolResult result = source == null ? new AgentToolResult() : source;
        if (result.getName() == null && call != null) {
            result.setName(call.getName());
        }
        if (result.getCallId() == null && call != null) {
            result.setCallId(call.getCallId());
        }
        if (result.getOutput() == null) {
            result.setOutput("");
        }
        if (result.getStatus() == null) {
            result.setStatus(result.getOutput() != null && result.getOutput().startsWith("TOOL_ERROR")
                    ? AgentToolExecutionStatus.FAILED
                    : AgentToolExecutionStatus.COMPLETED);
        }
        if (result.isFailed() && result.getOk() == null) {
            result.setOk(Boolean.FALSE);
        }
        return result;
    }

    private AgentToolResult result(AgentToolCall call, String output, AgentToolExecutionStatus status) {
        return AgentToolResult.builder()
                .name(call == null ? null : call.getName())
                .callId(call == null ? null : call.getCallId())
                .output(output)
                .status(status)
                .ok(AgentToolExecutionStatus.FAILED.equals(status) ? Boolean.FALSE : null)
                .error(AgentToolExecutionStatus.FAILED.equals(status) ? output : null)
                .build();
    }

    protected String buildBlockedOutput(AgentToolCall call, String reason) {
        ObjectNode payload = AgentJson.createObjectNode();
        payload.put("blocked", true);
        payload.put("reason", reason == null ? "blocked by tool interceptor" : reason);
        if (call != null) {
            payload.put("tool", call.getName());
            if (call.getCallId() != null) {
                payload.put("callId", call.getCallId());
            }
        }
        return "TOOL_BLOCKED: " + AgentJson.toJson(payload);
    }

    /**
     * Honors a {@link ToolCallDecision.Type#ROUTE_TO}: create a sandbox session from the decision's
     * spec (via the configured {@link SandboxProvider}), run the decision's command there, and feed
     * the output back as the tool result. Uses the ai4j Sandbox SPI (Daytona/E2B).
     */
    protected String routeToSandbox(AgentContext context, AgentToolCall call, ToolCallDecision decision) {
        SandboxProvider provider = context == null ? null : context.getSandboxProvider();
        if (provider == null) {
            return buildBlockedOutput(call, "route-to-sandbox requested but no sandbox provider is configured");
        }
        SandboxSession session = null;
        try {
            session = provider.createSession(decision.getSandboxSpec());
            SandboxResult result = session.execute(decision.getSandboxCommand());
            return buildSandboxOutput(call, result);
        } catch (Exception e) {
            return buildToolErrorOutput(call, e);
        } finally {
            if (session != null) {
                try {
                    session.close();
                } catch (Exception ignored) {
                    // best-effort close
                }
            }
        }
    }

    protected String buildSandboxOutput(AgentToolCall call, SandboxResult result) {
        ObjectNode payload = AgentJson.createObjectNode();
        payload.put("routed", true);
        if (result != null) {
            if (result.getExitCode() != null) {
                payload.put("exitCode", result.getExitCode());
            }
            if (result.getStdout() != null) {
                payload.put("stdout", result.getStdout());
            }
            if (result.getStderr() != null) {
                payload.put("stderr", result.getStderr());
            }
        }
        if (call != null && call.getName() != null) {
            payload.put("tool", call.getName());
        }
        return "SANDBOX_RESULT: " + AgentJson.toJson(payload);
    }

    protected String buildToolErrorOutput(AgentToolCall call, Exception error) {
        ObjectNode payload = AgentJson.createObjectNode();
        if (error != null) {
            payload.put("errorType", error.getClass().getName());
        }
        payload.put("error", safeToolErrorMessage(error));
        if (call != null) {
            if (call.getName() != null) {
                payload.put("tool", call.getName());
            }
            if (call.getCallId() != null) {
                payload.put("callId", call.getCallId());
            }
        }
        return "TOOL_ERROR: " + AgentJson.toJson(payload);
    }

    protected String buildToolValidationErrorOutput(AgentToolCall call, String validationError) {
        return buildToolErrorOutput(call, new IllegalArgumentException(validationError));
    }

    private String safeToolErrorMessage(Exception error) {
        if (error == null || error.getMessage() == null || error.getMessage().trim().isEmpty()) {
            return error == null ? "unknown tool failure" : error.getClass().getSimpleName();
        }
        return error.getMessage().trim();
    }

    protected String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private List<AgentToolResult> executeToolCallsSequential(AgentContext context,
                                                             List<AgentToolCall> calls,
                                                             Integer step,
                                                             AgentListener listener,
                                                             String runId,
                                                             String sessionId,
                                                             String turnId) throws Exception {
        List<AgentToolResult> results = new ArrayList<>();
        for (AgentToolCall call : calls) {
            results.add(runToolAndCaptureTrace(context, call, step, listener, runId, sessionId, turnId));
        }
        return results;
    }

    private List<AgentToolResult> executeToolCallsInParallel(AgentContext context,
                                                             List<AgentToolCall> calls,
                                                             Integer step,
                                                             AgentListener listener,
                                                             String runId,
                                                             String sessionId,
                                                             String turnId) throws Exception {
        Integer cap = context == null ? null : context.getMaxParallelToolCalls();
        int poolSize = (cap == null || cap <= 0) ? calls.size() : Math.min(calls.size(), cap);
        Long timeoutMillis = context == null ? null : context.getToolCallTimeoutMillis();
        ExecutorService executor = Executors.newFixedThreadPool(poolSize, new ToolCallThreadFactory());
        try {
            List<Future<AgentToolResult>> futures = new ArrayList<>();
            for (AgentToolCall call : calls) {
                futures.add(executor.submit(() -> runToolAndCaptureTrace(context, call, step, listener, runId, sessionId, turnId)));
            }
            List<AgentToolResult> results = new ArrayList<>();
            for (int i = 0; i < futures.size(); i++) {
                results.add(waitForFuture(futures.get(i), calls.get(i), timeoutMillis));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    /** Daemon threads for per-turn tool dispatch so a leaked worker cannot block JVM shutdown. */
    private static final class ToolCallThreadFactory implements ThreadFactory {
        private final AtomicInteger sequence = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "ai4j-tool-exec-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }

    /** Runs one tool call and, if the executor is traceable, attaches its sub-trace to the result. */
    private AgentToolResult runToolAndCaptureTrace(AgentContext context,
                                                   AgentToolCall call,
                                                   Integer step,
                                                   AgentListener listener,
                                                   String runId,
                                                   String sessionId,
                                                   String turnId) throws Exception {
        AgentToolResult toolResult = executeToolResult(context, call, step, listener, runId, sessionId, turnId);
        Object trace = toolTrace(context);
        if (toolResult == null) {
            toolResult = result(call, null, AgentToolExecutionStatus.COMPLETED);
        }
        toolResult.setName(call.getName());
        toolResult.setCallId(call.getCallId());
        if (trace != null) {
            toolResult.setTrace(trace);
        }
        // #264: 运行时 TOOL_ERROR 输出带上 ok=false，供 AgentTraceListener 标 ERROR
        if (toolResult.getOutput() != null && toolResult.getOutput().startsWith("TOOL_ERROR")) {
            toolResult.setOk(Boolean.FALSE);
            toolResult.setError(toolResult.getOutput());
            toolResult.setStatus(AgentToolExecutionStatus.FAILED);
        }
        return toolResult;
    }

    /** Returns the executor's last sub-trace (if it is a TraceableToolExecutor), else null. */
    private static Object toolTrace(AgentContext context) {
        ToolExecutor executor = context == null ? null : context.getToolExecutor();
        return executor instanceof TraceableToolExecutor ? ((TraceableToolExecutor) executor).lastTrace() : null;
    }

    /**
     * Waits for one tool call. When {@code timeoutMillis} is positive, a call that overruns the
     * budget is cancelled and converted to a FAILED tool result (same convention as a tool that
     * throws); sibling futures keep waiting normally.
     */
    private AgentToolResult waitForFuture(Future<AgentToolResult> future,
                                          AgentToolCall call,
                                          Long timeoutMillis) throws Exception {
        try {
            if (timeoutMillis == null || timeoutMillis <= 0) {
                return future.get();
            }
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            future.cancel(true);
            return result(call,
                    buildToolErrorOutput(call, new TimeoutException(
                            "tool call exceeded toolCallTimeoutMillis of " + timeoutMillis + " ms")),
                    AgentToolExecutionStatus.FAILED);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw new RuntimeException(cause);
        }
    }

    protected void publish(AgentContext context,
                           AgentListener listener,
                           AgentEventType type,
                           int step,
                           String message,
                           Object payload,
                           String runId,
                           String sessionId,
                           String turnId) {
        if (context == null) {
            return;
        }
        AgentEvent event = AgentEvent.builder()
                .eventId(UUID.randomUUID().toString())
                .runId(runId)
                .sessionId(sessionId == null ? context.getSessionId() : sessionId)
                .turnId(turnId)
                .type(type)
                .step(step)
                .message(message)
                .payload(payload)
                .build();
        AgentEventPublisher publisher = context.getEventPublisher();
        if (publisher != null) {
            publisher.publish(event);
        }
        if (listener != null) {
            listener.onEvent(event);
        }
    }

    protected void publish(AgentContext context, AgentListener listener, AgentEventType type, int step, String message, Object payload) {
        publish(context, listener, type, step, message, payload, null, context.getSessionId(), null);
    }

    protected void dispatchLifecycle(AgentContext context,
                                     AgentLifecycleEventType type,
                                     int step,
                                     String message,
                                     Object payload) {
        AgentLifecycleHookDispatcher dispatcher = context == null ? null : context.getLifecycleHooks();
        if (dispatcher != null) {
            dispatcher.dispatch(context, type, runtimeName(), step, message, payload);
        }
    }

    private String mergeText(String base, String extra) {
        if (base == null || base.trim().isEmpty()) {
            return extra;
        }
        if (extra == null || extra.trim().isEmpty()) {
            return base;
        }
        return base + "\n" + extra;
    }
}
