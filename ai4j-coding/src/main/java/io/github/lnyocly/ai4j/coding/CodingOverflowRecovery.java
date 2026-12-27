package io.github.lnyocly.ai4j.coding;

import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.context.ContextProjection;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.exception.AiHttpException;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** One attempt per execution session, scoped to the failed model request (never replay the tools). */
final class CodingOverflowRecovery implements AgentModelClient {
    private static final Pattern AUTH = Pattern.compile("\\b(401|403)\\b");
    private static final Pattern LIMIT = Pattern.compile(
            "\\b413\\b|context_length_exceeded|maximum context length|context (?:window|length) (?:exceeded|too (?:large|long))"
                    + "|prompt is too long|input is too long|request entity too large|payload too large|上下文.{0,8}(?:超限|过长|超过)");
    private final AgentContext context;
    private final BooleanSupplier compact;
    private boolean attempted;

    CodingOverflowRecovery(AgentContext context, BooleanSupplier compact) {
        this.context = context;
        this.compact = compact;
    }

    static CodingAgentOptions smallerBudget(CodingAgentOptions options, int before) {
        int target = Math.max(1, before / 2);
        return options.toBuilder().compactContextWindowTokens(target).compactReserveTokens(0)
                .compactKeepRecentTokens(Math.min(options.getCompactKeepRecentTokens(), target / 2))
                .toolResultMicroCompactKeepRecent(0).build();
    }

    static boolean overflow(Throwable error) {
        boolean exceeded = false;
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof InterruptedException || e instanceof CancellationException) return false;
            if (e instanceof AiHttpException) {
                int status = ((AiHttpException) e).getStatusCode();
                if (status == 401 || status == 403) return false;
                exceeded |= status == 413;
            }
            String message = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            if (AUTH.matcher(message).find()) return false;
            exceeded |= LIMIT.matcher(message).find();
        }
        return exceeded;
    }

    private AgentPrompt recover(AgentPrompt prompt, Exception failure) throws Exception {
        if (attempted || Thread.currentThread().isInterrupted() || !overflow(failure)) throw failure;
        attempted = true;
        if (!compact.getAsBoolean() || Thread.currentThread().isInterrupted()) throw failure;
        List<Object> items = context.getMemory().getItems();
        if (context.getContextProjector() != null) {
            ContextProjection projection = context.getContextProjector().project(items, context.getContextBudget());
            if (projection != null) items = projection.getItems();
        }
        return prompt.toBuilder().items(items).build();
    }

    @Override
    public AgentModelResult create(AgentPrompt prompt) throws Exception {
        try {
            return context.getModelClient().create(prompt);
        } catch (Exception failure) {
            return context.getModelClient().create(recover(prompt, failure));
        }
    }

    @Override
    public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) throws Exception {
        AgentModelClient model = context.getModelClient();
        if (attempted) return model.createStream(prompt, listener);
        StreamAttempt stream = new StreamAttempt(listener);
        AgentPrompt retry;
        try {
            AgentModelResult result = model.createStream(prompt, stream);
            if (stream.failure != null) listener.onError(stream.failure);
            return result;
        } catch (Exception failure) {
            try {
                if (stream.started) throw failure;
                retry = recover(prompt, failure);
            } catch (Exception terminal) {
                if (stream.failure != null) listener.onError(stream.failure);
                throw terminal;
            }
        }
        return model.createStream(retry, listener);
    }

    /** Delay the first terminal callback until the request is known to be unrecoverable. */
    private static final class StreamAttempt implements AgentModelStreamListener {
        final AgentModelStreamListener delegate;
        boolean started;
        Throwable failure;
        StreamAttempt(AgentModelStreamListener delegate) { this.delegate = delegate; }
        public void onError(Throwable t) { failure = t; }
        public void onReasoningDelta(String s) { started = true; delegate.onReasoningDelta(s); }
        public void onDeltaText(String s) { started = true; delegate.onDeltaText(s); }
        public void onToolCall(AgentToolCall call) { started = true; delegate.onToolCall(call); }
        public void onEvent(Object event) { started = true; delegate.onEvent(event); }
        public void onComplete(AgentModelResult result) { started = true; delegate.onComplete(result); }
        public void onRetry(String message, int attempt, int maxAttempts, Throwable cause) {
            delegate.onRetry(message, attempt, maxAttempts, cause);
        }
    }
}
