package io.github.lnyocly.ai4j.web.a2ui;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiSessionDispatcher;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Transport-neutral inbound handler processing A2UI v1.0 {@code renderer_to_agent} payloads
 * ({@code action}, {@code callAgentFunction}, {@code error}) without coupling to Servlet APIs.
 */
public class A2uiInboundHandler {

    public static final int DEFAULT_MAX_SESSIONS = 1024;

    private final A2uiFunctionRegistry functionRegistry;
    private final int maxSessions;
    private final Map<String, A2uiSessionDispatcher> sessions =
            new ConcurrentHashMap<String, A2uiSessionDispatcher>();
    private final ConcurrentLinkedQueue<String> sessionOrder = new ConcurrentLinkedQueue<String>();
    private volatile A2uiSessionDispatcher.ActionHandler defaultActionHandler;
    private volatile A2uiSessionDispatcher.ErrorHandler defaultErrorHandler;

    public A2uiInboundHandler(A2uiFunctionRegistry functionRegistry) {
        this(functionRegistry, DEFAULT_MAX_SESSIONS);
    }

    public A2uiInboundHandler(A2uiFunctionRegistry functionRegistry, int maxSessions) {
        this.functionRegistry = functionRegistry == null ? new A2uiFunctionRegistry() : functionRegistry;
        this.maxSessions = maxSessions > 0 ? maxSessions : DEFAULT_MAX_SESSIONS;
    }

    public A2uiInboundHandler onDefaultAction(A2uiSessionDispatcher.ActionHandler handler) {
        this.defaultActionHandler = handler;
        return this;
    }

    public A2uiInboundHandler onDefaultError(A2uiSessionDispatcher.ErrorHandler handler) {
        this.defaultErrorHandler = handler;
        return this;
    }

    public A2uiSessionDispatcher getOrCreateSession(String sessionId) {
        String key = (sessionId == null || sessionId.trim().isEmpty()) ? "default" : sessionId.trim();
        A2uiSessionDispatcher existing = sessions.get(key);
        if (existing != null) {
            return existing;
        }
        A2uiSessionDispatcher created = new A2uiSessionDispatcher(functionRegistry);
        if (defaultActionHandler != null) {
            created.onAction(defaultActionHandler);
        }
        if (defaultErrorHandler != null) {
            created.onError(defaultErrorHandler);
        }
        A2uiSessionDispatcher prev = sessions.putIfAbsent(key, created);
        if (prev != null) {
            return prev;
        }
        sessionOrder.add(key);
        evictIfNeeded();
        return created;
    }

    public InboundResponse handleJson(String sessionId, String callerId, String rawJson) {
        A2uiEnvelope envelope;
        try {
            envelope = A2uiJson.parseEnvelope(rawJson);
        } catch (IllegalArgumentException ex) {
            return InboundResponse.badRequest("INVALID_A2UI_JSON", ex.getMessage());
        }
        return handleEnvelope(sessionId, callerId, envelope);
    }

    public InboundResponse handleEnvelope(String sessionId, String callerId, A2uiEnvelope envelope) {
        if (envelope == null) {
            return InboundResponse.badRequest("NULL_ENVELOPE", "Envelope must not be null");
        }
        String effectiveCaller = (callerId == null || callerId.trim().isEmpty())
                ? A2uiFunctionRegistry.CALLER_RENDERER
                : callerId.trim();
        A2uiSessionDispatcher dispatcher = getOrCreateSession(sessionId);
        A2uiSessionDispatcher.DispatchOutcome outcome = dispatcher.handleInbound(envelope, effectiveCaller);

        if (outcome.getResponseEnvelope() != null) {
            int status = outcome.isAccepted() ? 200
                    : ("CALLER_DENIED".equals(outcome.getErrorCode()) || "FUNCTION_NOT_ALLOWED".equals(outcome.getErrorCode())
                            ? 403 : 400);
            return new InboundResponse(
                    status,
                    outcome.isAccepted(),
                    outcome.getSurfaceId(),
                    outcome.getSurfaceState() == null ? null : outcome.getSurfaceState().getWireValue(),
                    outcome.getResponseEnvelope(),
                    outcome.getErrorCode(),
                    outcome.getErrorMessage()
            );
        }

        if (!outcome.isAccepted()) {
            String code = outcome.getErrorCode();
            int status = ("SURFACE_NOT_ACTIVE".equals(code)
                    || A2uiSessionDispatcher.ERROR_VERSION_CONFLICT.equals(code)
                    || A2uiSessionDispatcher.ERROR_IDEMPOTENCY_KEY_CONFLICT.equals(code))
                    ? 409 : 400;
            return new InboundResponse(
                    status,
                    false,
                    false,
                    outcome.getSurfaceId(),
                    null,
                    outcome.getCurrentVersion(),
                    null,
                    code,
                    outcome.getErrorMessage()
            );
        }
        return new InboundResponse(
                200,
                true,
                outcome.isIdempotentReplay(),
                outcome.getSurfaceId(),
                outcome.getSurfaceState() == null ? null : outcome.getSurfaceState().getWireValue(),
                outcome.getCurrentVersion(),
                null,
                null,
                null
        );
    }

    public void removeSession(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) {
            return;
        }
        A2uiSessionDispatcher removed = sessions.remove(sessionId.trim());
        if (removed != null) {
            removed.expirePendingBlockingSurfaces("Session closed");
        }
    }

    private void evictIfNeeded() {
        while (sessions.size() > maxSessions) {
            String oldest = sessionOrder.poll();
            if (oldest == null) {
                break;
            }
            A2uiSessionDispatcher removed = sessions.remove(oldest);
            if (removed != null) {
                removed.expirePendingBlockingSurfaces("Session evicted");
            }
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static final class InboundResponse {
        private final int httpStatus;
        private final boolean accepted;
        private final boolean idempotentReplay;
        private final boolean autoApproved;
        private final String surfaceId;
        private final String surfaceState;
        private final Long currentVersion;
        private final A2uiEnvelope envelope;
        private final String errorCode;
        private final String errorMessage;

        public InboundResponse(int httpStatus,
                               boolean accepted,
                               String surfaceId,
                               String surfaceState,
                               A2uiEnvelope envelope,
                               String errorCode,
                               String errorMessage) {
            this(httpStatus, accepted, false, surfaceId, surfaceState, null, envelope, errorCode, errorMessage);
        }

        public InboundResponse(int httpStatus,
                               boolean accepted,
                               boolean idempotentReplay,
                               String surfaceId,
                               String surfaceState,
                               Long currentVersion,
                               A2uiEnvelope envelope,
                               String errorCode,
                               String errorMessage) {
            this.httpStatus = httpStatus;
            this.accepted = accepted;
            this.idempotentReplay = idempotentReplay;
            this.autoApproved = false;
            this.surfaceId = surfaceId;
            this.surfaceState = surfaceState;
            this.currentVersion = currentVersion;
            this.envelope = envelope;
            this.errorCode = errorCode;
            this.errorMessage = errorMessage;
        }

        public static InboundResponse badRequest(String code, String message) {
            return new InboundResponse(400, false, false, null, null, null, null, code, message);
        }

        public int getHttpStatus() {
            return httpStatus;
        }

        public boolean isAccepted() {
            return accepted;
        }

        public boolean isIdempotentReplay() {
            return idempotentReplay;
        }

        public boolean isAutoApproved() {
            return autoApproved;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public String getSurfaceState() {
            return surfaceState;
        }

        public Long getCurrentVersion() {
            return currentVersion;
        }

        public A2uiEnvelope getEnvelope() {
            return envelope;
        }

        public String getErrorCode() {
            return errorCode;
        }

        public String getErrorMessage() {
            return errorMessage;
        }
    }
}
