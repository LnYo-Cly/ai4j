package io.github.lnyocly.ai4j.web.agent;

import io.github.lnyocly.ai4j.web.sse.AiSseEvent;
import io.github.lnyocly.ai4j.web.sse.AiSseSink;

import java.io.IOException;

/**
 * Package-private {@link AiSseSink} wrapper that stamps strictly monotonic numeric SSE event IDs
 * on outgoing frames and drops non-monotonic regressions.
 */
final class MonotonicAiSseSink implements AiSseSink {

    private final AiSseSink delegate;
    private long lastSeq;

    MonotonicAiSseSink(AiSseSink delegate) {
        this.delegate = delegate;
    }

    synchronized long getLastEmittedSeq() {
        return lastSeq;
    }

    @Override
    public synchronized void send(AiSseEvent event) throws IOException {
        if (event == null) {
            return;
        }
        String id = event.getId();
        if (id != null && id.matches("\\d+")) {
            long parsed = Long.parseLong(id);
            if (parsed <= lastSeq) {
                return;
            }
            lastSeq = parsed;
            delegate.send(event);
            return;
        }
        long next = ++lastSeq;
        delegate.send(id != null ? event : event.toBuilder().id(String.valueOf(next)).build());
    }

    @Override
    public void sendComment(String comment) throws IOException {
        delegate.sendComment(comment);
    }

    @Override
    public void complete() {
        delegate.complete();
    }

    @Override
    public void completeWithError(Throwable error) {
        delegate.completeWithError(error);
    }

    @Override
    public boolean isClosed() {
        return delegate.isClosed();
    }

    @Override
    public void onCancel(Runnable callback) {
        delegate.onCancel(callback);
    }
}
