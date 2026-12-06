package io.github.lnyocly.ai4j.a2ui.rpc;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-session A2UI v1.0 dispatcher enforcing the D3 surface lifecycle state machine
 * ({@code active} / {@code submitted} / {@code expired} / {@code archived}) and D2 RPC isolation.
 */
public class A2uiSessionDispatcher {

    public interface ActionHandler {
        DispatchOutcome onAction(A2uiOperations.A2uiActionEvent action, A2uiSurfaceSnapshot snapshot);
    }

    public interface ErrorHandler {
        void onRendererError(A2uiOperations.A2uiErrorReport error);
    }

    private final A2uiFunctionRegistry functionRegistry;
    private final Map<String, A2uiSurfaceSnapshot> surfaces = new ConcurrentHashMap<String, A2uiSurfaceSnapshot>();
    private final Map<String, CompletableFuture<A2uiOperations.A2uiActionEvent>> blockingWaits =
            new ConcurrentHashMap<String, CompletableFuture<A2uiOperations.A2uiActionEvent>>();
    private volatile ActionHandler actionHandler;
    private volatile ErrorHandler errorHandler;

    public A2uiSessionDispatcher(A2uiFunctionRegistry functionRegistry) {
        this.functionRegistry = functionRegistry == null ? new A2uiFunctionRegistry() : functionRegistry;
    }

    public A2uiSessionDispatcher onAction(ActionHandler handler) {
        this.actionHandler = handler;
        return this;
    }

    public A2uiSessionDispatcher onError(ErrorHandler handler) {
        this.errorHandler = handler;
        return this;
    }

    public void trackOutbound(A2uiEnvelope envelope) {
        if (envelope == null) {
            return;
        }
        String surfaceId = envelope.resolvedSurfaceId();
        if (surfaceId == null || surfaceId.trim().isEmpty()) {
            return;
        }
        if (envelope.getDeleteSurface() != null) {
            surfaces.remove(surfaceId);
            CompletableFuture<A2uiOperations.A2uiActionEvent> pending = blockingWaits.remove(surfaceId);
            if (pending != null) {
                pending.cancel(false);
            }
            return;
        }
        A2uiSurfaceSnapshot snapshot = surfaces.get(surfaceId);
        if (snapshot == null) {
            snapshot = new A2uiSurfaceSnapshot(surfaceId, null);
            surfaces.put(surfaceId, snapshot);
        }
        snapshot.apply(envelope);
    }

    /**
     * Registers a blocking form/question surface and returns a future settled when the user
     * submits an {@code action} or when {@link #expirePendingBlockingSurfaces(String)} is invoked.
     */
    public CompletableFuture<A2uiOperations.A2uiActionEvent> registerBlockingSurface(A2uiEnvelope createEnvelope) {
        if (createEnvelope == null || createEnvelope.getCreateSurface() == null) {
            throw new IllegalArgumentException("Blocking surface requires a createSurface envelope");
        }
        createEnvelope.getCreateSurface().setBlocking(Boolean.TRUE);
        trackOutbound(createEnvelope);
        String surfaceId = createEnvelope.getCreateSurface().getSurfaceId();
        CompletableFuture<A2uiOperations.A2uiActionEvent> future = new CompletableFuture<A2uiOperations.A2uiActionEvent>();
        blockingWaits.put(surfaceId, future);
        return future;
    }

    /**
     * Archives all active non-blocking surfaces (for example when a new user turn begins or on rewind/fork).
     */
    public List<String> archiveActiveSurfaces() {
        List<String> archived = new ArrayList<String>();
        for (Map.Entry<String, A2uiSurfaceSnapshot> entry : surfaces.entrySet()) {
            A2uiSurfaceSnapshot snap = entry.getValue();
            synchronized (snap) {
                if (snap.getState() == A2uiSurfaceLifecycleState.ACTIVE && !snap.isBlocking()) {
                    snap.setState(A2uiSurfaceLifecycleState.ARCHIVED);
                    archived.add(entry.getKey());
                }
            }
        }
        return archived;
    }

    /**
     * Transitions all pending blocking surfaces to {@link A2uiSurfaceLifecycleState#EXPIRED} and
     * completes their futures exceptionally so blocked tool threads never hang across cancellation or restart.
     */
    public List<String> expirePendingBlockingSurfaces(String reason) {
        List<String> expired = new ArrayList<String>();
        String msg = (reason == null || reason.trim().isEmpty()) ? "Surface expired" : reason.trim();
        for (String surfaceId : new ArrayList<String>(blockingWaits.keySet())) {
            A2uiSurfaceSnapshot snap = surfaces.get(surfaceId);
            CompletableFuture<A2uiOperations.A2uiActionEvent> future;
            if (snap != null) {
                synchronized (snap) {
                    future = blockingWaits.remove(surfaceId);
                    if (future == null) {
                        continue;
                    }
                    if (snap.getState() == A2uiSurfaceLifecycleState.ACTIVE) {
                        snap.setState(A2uiSurfaceLifecycleState.EXPIRED);
                    }
                }
            } else {
                future = blockingWaits.remove(surfaceId);
                if (future == null) {
                    continue;
                }
            }
            if (!future.isDone()) {
                future.completeExceptionally(new IllegalStateException(msg));
            }
            expired.add(surfaceId);
        }
        return expired;
    }

    public DispatchOutcome handleInbound(A2uiEnvelope envelope, String callerId) {
        if (envelope == null || envelope.payloadCount() != 1) {
            return DispatchOutcome.rejected("INVALID_ENVELOPE", "Inbound A2UI envelope must carry one payload");
        }
        if (envelope.getCallAgentFunction() != null) {
            A2uiOperations.CallAgentFunctionOp op = envelope.getCallAgentFunction();
            A2uiSurfaceSnapshot snap = op.getSurfaceId() == null ? null : surfaces.get(op.getSurfaceId());
            if (snap != null && !snap.getState().acceptsActions()) {
                A2uiOperations.FunctionResponseOp denied = A2uiOperations.FunctionResponseOp.error(
                        op.getCallId(), op.getSurfaceId(), "SURFACE_NOT_ACTIVE",
                        "Surface '" + op.getSurfaceId() + "' is in state '" + snap.getState().getWireValue() + "'");
                return DispatchOutcome.rpcResponse(A2uiEnvelope.agentFunctionResponse(denied));
            }
            A2uiOperations.FunctionResponseOp resp = functionRegistry.invoke(op, callerId);
            return DispatchOutcome.rpcResponse(A2uiEnvelope.agentFunctionResponse(resp));
        }
        if (envelope.getAction() != null) {
            return handleAction(envelope.getAction());
        }
        if (envelope.getError() != null) {
            ErrorHandler handler = this.errorHandler;
            if (handler != null) {
                handler.onRendererError(envelope.getError());
            }
            return DispatchOutcome.accepted(envelope.getError().getSurfaceId(), null);
        }
        return DispatchOutcome.rejected("UNSUPPORTED_INBOUND_OP",
                "Unsupported inbound operation: " + envelope.operationKind());
    }

    private DispatchOutcome handleAction(A2uiOperations.A2uiActionEvent action) {
        String surfaceId = action.getSurfaceId();
        A2uiSurfaceSnapshot snap = surfaceId == null ? null : surfaces.get(surfaceId);
        CompletableFuture<A2uiOperations.A2uiActionEvent> pending = null;
        if (snap != null) {
            synchronized (snap) {
                if (!snap.getState().acceptsActions()) {
                    return DispatchOutcome.rejected("SURFACE_NOT_ACTIVE",
                            "Surface '" + surfaceId + "' is " + snap.getState().getWireValue() + " and no longer accepts actions");
                }
                if (action.getDataModel() != null) {
                    snap.setDataModel(action.getDataModel());
                }
                if (surfaceId != null) {
                    pending = blockingWaits.remove(surfaceId);
                }
                if (pending != null) {
                    snap.setState(A2uiSurfaceLifecycleState.SUBMITTED);
                } else if (snap.isBlocking()) {
                    return DispatchOutcome.rejected("SURFACE_NOT_ACTIVE",
                            "Blocking surface '" + surfaceId + "' is no longer awaiting submission");
                }
            }
        } else if (surfaceId != null) {
            pending = blockingWaits.remove(surfaceId);
        }

        if (pending != null) {
            pending.complete(action);
            return DispatchOutcome.accepted(surfaceId, A2uiSurfaceLifecycleState.SUBMITTED);
        }

        ActionHandler handler = this.actionHandler;
        if (handler != null) {
            return handler.onAction(action, snap);
        }
        return DispatchOutcome.accepted(surfaceId, snap == null ? null : snap.getState());
    }

    public A2uiSurfaceSnapshot getSurface(String surfaceId) {
        return surfaceId == null ? null : surfaces.get(surfaceId);
    }

    /**
     * Hydrates a previously persisted surface snapshot (preserving its lifecycle state and data model)
     * during session resume or daemon restart replay.
     */
    public void restoreSnapshot(A2uiSurfaceSnapshot snapshot) {
        if (snapshot == null || snapshot.getSurfaceId() == null || snapshot.getSurfaceId().trim().isEmpty()) {
            return;
        }
        surfaces.put(snapshot.getSurfaceId().trim(), snapshot);
    }

    /**
     * Clears all tracked surfaces (expiring any pending blocking waits first), used on session switches or clears.
     */
    public void clearSurfaces() {
        expirePendingBlockingSurfaces("Session cleared");
        surfaces.clear();
    }

    public List<A2uiSurfaceSnapshot> snapshotSurfaces() {
        return Collections.unmodifiableList(new ArrayList<A2uiSurfaceSnapshot>(surfaces.values()));
    }

    public static final class DispatchOutcome {
        private final boolean accepted;
        private final String surfaceId;
        private final A2uiSurfaceLifecycleState surfaceState;
        private final String errorCode;
        private final String errorMessage;
        private final A2uiEnvelope responseEnvelope;

        private DispatchOutcome(boolean accepted,
                                String surfaceId,
                                A2uiSurfaceLifecycleState surfaceState,
                                String errorCode,
                                String errorMessage,
                                A2uiEnvelope responseEnvelope) {
            this.accepted = accepted;
            this.surfaceId = surfaceId;
            this.surfaceState = surfaceState;
            this.errorCode = errorCode;
            this.errorMessage = errorMessage;
            this.responseEnvelope = responseEnvelope;
        }

        public static DispatchOutcome accepted(String surfaceId, A2uiSurfaceLifecycleState state) {
            return new DispatchOutcome(true, surfaceId, state, null, null, null);
        }

        public static DispatchOutcome rpcResponse(A2uiEnvelope responseEnvelope) {
            boolean ok = responseEnvelope != null
                    && responseEnvelope.getAgentFunctionResponse() != null
                    && responseEnvelope.getAgentFunctionResponse().isOk();
            String code = ok || responseEnvelope == null || responseEnvelope.getAgentFunctionResponse() == null
                    ? null
                    : responseEnvelope.getAgentFunctionResponse().getErrorCode();
            String msg = ok || responseEnvelope == null || responseEnvelope.getAgentFunctionResponse() == null
                    ? null
                    : responseEnvelope.getAgentFunctionResponse().getErrorMessage();
            return new DispatchOutcome(ok,
                    responseEnvelope == null ? null : responseEnvelope.resolvedSurfaceId(),
                    null,
                    code,
                    msg,
                    responseEnvelope);
        }

        public static DispatchOutcome rejected(String errorCode, String errorMessage) {
            return new DispatchOutcome(false, null, null, errorCode, errorMessage, null);
        }

        public boolean isAccepted() {
            return accepted;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public A2uiSurfaceLifecycleState getSurfaceState() {
            return surfaceState;
        }

        public String getErrorCode() {
            return errorCode;
        }

        public String getErrorMessage() {
            return errorMessage;
        }

        public A2uiEnvelope getResponseEnvelope() {
            return responseEnvelope;
        }
    }
}
