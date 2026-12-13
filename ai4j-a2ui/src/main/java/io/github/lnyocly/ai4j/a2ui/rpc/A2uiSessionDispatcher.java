package io.github.lnyocly.ai4j.a2ui.rpc;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-session A2UI v1.0 dispatcher enforcing the D3 surface lifecycle state machine
 * ({@code active} / {@code submitted} / {@code expired} / {@code archived}), D2 RPC isolation,
 * action idempotency deduplication, and optimistic surface version checks.
 */
public class A2uiSessionDispatcher {

    public static final String ERROR_VERSION_CONFLICT = "A2UI_VERSION_CONFLICT";
    public static final String ERROR_IDEMPOTENCY_KEY_CONFLICT = "A2UI_IDEMPOTENCY_KEY_CONFLICT";
    public static final String ERROR_UNKNOWN_COMPONENT_ACTION = "A2UI_UNKNOWN_COMPONENT_ACTION";

    public interface ActionHandler {
        DispatchOutcome onAction(A2uiOperations.A2uiActionEvent action, A2uiSurfaceSnapshot snapshot);
    }

    public interface ErrorHandler {
        void onRendererError(A2uiOperations.A2uiErrorReport error);
    }

    public static final class CachedActionRecord {
        private final String surfaceId;
        private final String idempotencyKey;
        private final String actionName;
        private final DispatchOutcome outcome;
        private final Map<String, Object> responsePayload;

        CachedActionRecord(String surfaceId,
                           String idempotencyKey,
                           String actionName,
                           DispatchOutcome outcome,
                           Map<String, Object> responsePayload) {
            this.surfaceId = surfaceId;
            this.idempotencyKey = idempotencyKey;
            this.actionName = actionName;
            this.outcome = outcome;
            this.responsePayload = responsePayload == null
                    ? null
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(responsePayload));
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public String getIdempotencyKey() {
            return idempotencyKey;
        }

        public String getActionName() {
            return actionName;
        }

        public DispatchOutcome getOutcome() {
            return outcome;
        }

        public Map<String, Object> getResponsePayload() {
            return responsePayload;
        }
    }

    public enum ReservationStatus {
        OWNER,
        REENTRANT_OWNER,
        REPLAY,
        CONFLICT
    }

    public static final class IdempotencyReservation {
        private final ReservationStatus status;
        private final String cacheKey;
        private final InFlightAction inFlight;
        private final CachedActionRecord cached;
        private final String conflictingActionName;

        private IdempotencyReservation(ReservationStatus status,
                                       String cacheKey,
                                       InFlightAction inFlight,
                                       CachedActionRecord cached,
                                       String conflictingActionName) {
            this.status = status;
            this.cacheKey = cacheKey;
            this.inFlight = inFlight;
            this.cached = cached;
            this.conflictingActionName = conflictingActionName;
        }

        public ReservationStatus getStatus() {
            return status;
        }

        public CachedActionRecord getCached() {
            return cached;
        }

        public String getConflictingActionName() {
            return conflictingActionName;
        }
    }

    private static final class InFlightAction {
        final String actionName;
        final long ownerThreadId;
        final CompletableFuture<CachedActionRecord> future = new CompletableFuture<CachedActionRecord>();

        InFlightAction(String actionName, long ownerThreadId) {
            this.actionName = actionName;
            this.ownerThreadId = ownerThreadId;
        }
    }

    private final A2uiFunctionRegistry functionRegistry;
    private final Map<String, A2uiSurfaceSnapshot> surfaces = new ConcurrentHashMap<String, A2uiSurfaceSnapshot>();
    private final Map<String, CompletableFuture<A2uiOperations.A2uiActionEvent>> blockingWaits =
            new ConcurrentHashMap<String, CompletableFuture<A2uiOperations.A2uiActionEvent>>();
    private final Map<String, CachedActionRecord> idempotentActions =
            new ConcurrentHashMap<String, CachedActionRecord>();
    private final ConcurrentHashMap<String, InFlightAction> inFlightIdempotentActions =
            new ConcurrentHashMap<String, InFlightAction>();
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
        String idempotencyKey = resolveIdempotencyKey(action);
        Long expectedVersion = resolveExpectedVersion(action);
        A2uiSurfaceSnapshot snap = surfaceId == null ? null : surfaces.get(surfaceId);

        IdempotencyReservation reservation = null;
        if (idempotencyKey != null) {
            reservation = acquireIdempotencySlot(surfaceId, idempotencyKey, action.getName());
            if (reservation.getStatus() == ReservationStatus.CONFLICT) {
                return DispatchOutcome.rejected(
                        ERROR_IDEMPOTENCY_KEY_CONFLICT,
                        "Idempotency key '" + idempotencyKey + "' was already used for action '"
                                + reservation.getConflictingActionName() + "'",
                        surfaceId,
                        snap == null ? null : Long.valueOf(snap.getVersion()));
            }
            if (reservation.getStatus() == ReservationStatus.REPLAY && reservation.getCached() != null) {
                DispatchOutcome cachedOutcome = reservation.getCached().outcome;
                if (cachedOutcome != null) {
                    return cachedOutcome.asIdempotentReplay(
                            snap == null ? cachedOutcome.getCurrentVersion() : Long.valueOf(snap.getVersion()));
                }
            }
        }

        boolean completedSlot = false;
        try {
            CompletableFuture<A2uiOperations.A2uiActionEvent> pending = null;
            if (snap != null) {
                synchronized (snap) {
                    if (expectedVersion != null && expectedVersion.longValue() != snap.getVersion()) {
                        return DispatchOutcome.versionConflict(surfaceId, expectedVersion.longValue(), snap.getVersion());
                    }
                    if (!snap.getState().acceptsActions()) {
                        return DispatchOutcome.rejected("SURFACE_NOT_ACTIVE",
                                "Surface '" + surfaceId + "' is " + snap.getState().getWireValue() + " and no longer accepts actions",
                                surfaceId,
                                Long.valueOf(snap.getVersion()));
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
                                "Blocking surface '" + surfaceId + "' is no longer awaiting submission",
                                surfaceId,
                                Long.valueOf(snap.getVersion()));
                    }
                }
            } else if (surfaceId != null) {
                pending = blockingWaits.remove(surfaceId);
            }

            DispatchOutcome outcome;
            if (pending != null) {
                pending.complete(action);
                outcome = DispatchOutcome.accepted(surfaceId, A2uiSurfaceLifecycleState.SUBMITTED,
                        snap == null ? null : Long.valueOf(snap.getVersion()));
            } else {
                ActionHandler handler = this.actionHandler;
                if (handler != null) {
                    outcome = handler.onAction(action, snap);
                    if (outcome != null && outcome.isAccepted() && snap != null && outcome.getCurrentVersion() == null) {
                        outcome = outcome.withCurrentVersion(Long.valueOf(snap.getVersion()));
                    }
                } else {
                    outcome = DispatchOutcome.accepted(surfaceId,
                            snap == null ? null : snap.getState(),
                            snap == null ? null : Long.valueOf(snap.getVersion()));
                }
            }

            if (reservation != null && reservation.getStatus() == ReservationStatus.OWNER
                    && outcome != null && outcome.isAccepted()) {
                completeIdempotencySlot(reservation,
                        new CachedActionRecord(surfaceId, idempotencyKey, action.getName(), outcome, null));
                completedSlot = true;
            }
            return outcome;
        } finally {
            if (reservation != null && reservation.getStatus() == ReservationStatus.OWNER && !completedSlot) {
                releaseIdempotencySlotOnFailure(reservation);
            }
        }
    }

    /**
     * Coordinates concurrent duplicate submissions per {@code (surfaceId, idempotencyKey)} so only one
     * execution runs while concurrent callers await the in-flight result and receive an idempotent replay.
     */
    public IdempotencyReservation acquireIdempotencySlot(String surfaceId, String idempotencyKey, String actionName) {
        String key = trimToNull(idempotencyKey);
        if (key == null) {
            return new IdempotencyReservation(ReservationStatus.REENTRANT_OWNER, null, null, null, null);
        }
        String cacheKey = idempotencyCacheKey(surfaceId, key);
        long selfThread = Thread.currentThread().getId();
        while (true) {
            CachedActionRecord cached = idempotentActions.get(cacheKey);
            if (cached != null) {
                if (cached.actionName != null && actionName != null && !cached.actionName.equals(actionName)) {
                    return new IdempotencyReservation(ReservationStatus.CONFLICT, cacheKey, null, null, cached.actionName);
                }
                return new IdempotencyReservation(ReservationStatus.REPLAY, cacheKey, null, cached, null);
            }
            InFlightAction mine = new InFlightAction(actionName, selfThread);
            InFlightAction existing = inFlightIdempotentActions.putIfAbsent(cacheKey, mine);
            if (existing == null) {
                // Re-check cache in case a concurrent completer finished right before our putIfAbsent.
                CachedActionRecord raced = idempotentActions.get(cacheKey);
                if (raced != null) {
                    inFlightIdempotentActions.remove(cacheKey, mine);
                    mine.future.complete(raced);
                    if (raced.actionName != null && actionName != null && !raced.actionName.equals(actionName)) {
                        return new IdempotencyReservation(ReservationStatus.CONFLICT, cacheKey, null, null, raced.actionName);
                    }
                    return new IdempotencyReservation(ReservationStatus.REPLAY, cacheKey, null, raced, null);
                }
                return new IdempotencyReservation(ReservationStatus.OWNER, cacheKey, mine, null, null);
            }
            if (existing.ownerThreadId == selfThread) {
                return new IdempotencyReservation(ReservationStatus.REENTRANT_OWNER, cacheKey, existing, null, null);
            }
            if (existing.actionName != null && actionName != null && !existing.actionName.equals(actionName)) {
                return new IdempotencyReservation(ReservationStatus.CONFLICT, cacheKey, null, null, existing.actionName);
            }
            try {
                CachedActionRecord completed = existing.future.get();
                if (completed != null) {
                    if (completed.actionName != null && actionName != null && !completed.actionName.equals(actionName)) {
                        return new IdempotencyReservation(ReservationStatus.CONFLICT, cacheKey, null, null, completed.actionName);
                    }
                    return new IdempotencyReservation(ReservationStatus.REPLAY, cacheKey, null, completed, null);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return new IdempotencyReservation(ReservationStatus.REENTRANT_OWNER, cacheKey, null, null, null);
            } catch (Exception ignored) {
                // First attempt failed and released slot; retry loop to let caller attempt cleanly.
            }
        }
    }

    public void completeIdempotencySlot(IdempotencyReservation reservation, CachedActionRecord record) {
        if (reservation == null || reservation.getStatus() != ReservationStatus.OWNER || reservation.cacheKey == null) {
            return;
        }
        if (record != null) {
            idempotentActions.put(reservation.cacheKey, record);
        }
        if (reservation.inFlight != null) {
            inFlightIdempotentActions.remove(reservation.cacheKey, reservation.inFlight);
            reservation.inFlight.future.complete(record);
        }
    }

    public void completeIdempotencySlotWithPayload(IdempotencyReservation reservation,
                                                   String surfaceId,
                                                   String idempotencyKey,
                                                   String actionName,
                                                   Map<String, Object> responsePayload) {
        String key = trimToNull(idempotencyKey);
        A2uiSurfaceSnapshot snap = surfaceId == null ? null : surfaces.get(surfaceId);
        DispatchOutcome synthetic = DispatchOutcome.accepted(
                surfaceId,
                snap == null ? null : snap.getState(),
                snap == null ? null : Long.valueOf(snap.getVersion()));
        CachedActionRecord record = new CachedActionRecord(surfaceId, key, actionName, synthetic, responsePayload);
        if (reservation != null && reservation.getStatus() == ReservationStatus.OWNER) {
            completeIdempotencySlot(reservation, record);
        } else if (key != null && responsePayload != null) {
            idempotentActions.put(idempotencyCacheKey(surfaceId, key), record);
        }
    }

    public void releaseIdempotencySlotOnFailure(IdempotencyReservation reservation) {
        if (reservation == null || reservation.getStatus() != ReservationStatus.OWNER
                || reservation.cacheKey == null || reservation.inFlight == null) {
            return;
        }
        inFlightIdempotentActions.remove(reservation.cacheKey, reservation.inFlight);
        reservation.inFlight.future.complete(null);
    }

    public CachedActionRecord lookupIdempotentAction(String surfaceId, String idempotencyKey) {
        String key = trimToNull(idempotencyKey);
        if (key == null) {
            return null;
        }
        return idempotentActions.get(idempotencyCacheKey(surfaceId, key));
    }

    public void recordIdempotentActionPayload(String surfaceId,
                                              String idempotencyKey,
                                              String actionName,
                                              Map<String, Object> responsePayload) {
        String key = trimToNull(idempotencyKey);
        if (key == null || responsePayload == null) {
            return;
        }
        A2uiSurfaceSnapshot snap = surfaceId == null ? null : surfaces.get(surfaceId);
        DispatchOutcome synthetic = DispatchOutcome.accepted(
                surfaceId,
                snap == null ? null : snap.getState(),
                snap == null ? null : Long.valueOf(snap.getVersion()));
        idempotentActions.put(
                idempotencyCacheKey(surfaceId, key),
                new CachedActionRecord(surfaceId, key, actionName, synthetic, responsePayload));
    }

    public Long getSurfaceVersion(String surfaceId) {
        A2uiSurfaceSnapshot snap = getSurface(surfaceId);
        return snap == null ? null : Long.valueOf(snap.getVersion());
    }

    private static String idempotencyCacheKey(String surfaceId, String idempotencyKey) {
        return (surfaceId == null ? "" : surfaceId.trim()) + "::" + idempotencyKey.trim();
    }

    private static String resolveIdempotencyKey(A2uiOperations.A2uiActionEvent action) {
        if (action == null) {
            return null;
        }
        String direct = trimToNull(action.getIdempotencyKey());
        if (direct != null) {
            return direct;
        }
        Map<String, Object> ctx = action.getContext();
        if (ctx != null && ctx.get("idempotencyKey") instanceof String) {
            return trimToNull((String) ctx.get("idempotencyKey"));
        }
        return null;
    }

    private static Long resolveExpectedVersion(A2uiOperations.A2uiActionEvent action) {
        if (action == null) {
            return null;
        }
        if (action.getExpectedVersion() != null) {
            return action.getExpectedVersion();
        }
        Map<String, Object> ctx = action.getContext();
        if (ctx != null && ctx.get("expectedVersion") instanceof Number) {
            return Long.valueOf(((Number) ctx.get("expectedVersion")).longValue());
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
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
        idempotentActions.clear();
        for (InFlightAction pending : inFlightIdempotentActions.values()) {
            pending.future.complete(null);
        }
        inFlightIdempotentActions.clear();
    }

    public List<A2uiSurfaceSnapshot> snapshotSurfaces() {
        return Collections.unmodifiableList(new ArrayList<A2uiSurfaceSnapshot>(surfaces.values()));
    }

    public static final class DispatchOutcome {
        private final boolean accepted;
        private final boolean idempotentReplay;
        private final String surfaceId;
        private final A2uiSurfaceLifecycleState surfaceState;
        private final Long currentVersion;
        private final String errorCode;
        private final String errorMessage;
        private final A2uiEnvelope responseEnvelope;

        private DispatchOutcome(boolean accepted,
                                boolean idempotentReplay,
                                String surfaceId,
                                A2uiSurfaceLifecycleState surfaceState,
                                Long currentVersion,
                                String errorCode,
                                String errorMessage,
                                A2uiEnvelope responseEnvelope) {
            this.accepted = accepted;
            this.idempotentReplay = idempotentReplay;
            this.surfaceId = surfaceId;
            this.surfaceState = surfaceState;
            this.currentVersion = currentVersion;
            this.errorCode = errorCode;
            this.errorMessage = errorMessage;
            this.responseEnvelope = responseEnvelope;
        }

        public static DispatchOutcome accepted(String surfaceId, A2uiSurfaceLifecycleState state) {
            return new DispatchOutcome(true, false, surfaceId, state, null, null, null, null);
        }

        public static DispatchOutcome accepted(String surfaceId, A2uiSurfaceLifecycleState state, Long currentVersion) {
            return new DispatchOutcome(true, false, surfaceId, state, currentVersion, null, null, null);
        }

        public static DispatchOutcome versionConflict(String surfaceId, long expectedVersion, long currentVersion) {
            return new DispatchOutcome(
                    false,
                    false,
                    surfaceId,
                    null,
                    Long.valueOf(currentVersion),
                    ERROR_VERSION_CONFLICT,
                    "Surface '" + surfaceId + "' expected version " + expectedVersion + " but current version is " + currentVersion,
                    null
            );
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
                    false,
                    responseEnvelope == null ? null : responseEnvelope.resolvedSurfaceId(),
                    null,
                    null,
                    code,
                    msg,
                    responseEnvelope);
        }

        public static DispatchOutcome rejected(String errorCode, String errorMessage) {
            return new DispatchOutcome(false, false, null, null, null, errorCode, errorMessage, null);
        }

        public static DispatchOutcome rejected(String errorCode, String errorMessage, String surfaceId, Long currentVersion) {
            return new DispatchOutcome(false, false, surfaceId, null, currentVersion, errorCode, errorMessage, null);
        }

        public DispatchOutcome asIdempotentReplay(Long latestVersion) {
            return new DispatchOutcome(
                    this.accepted,
                    true,
                    this.surfaceId,
                    this.surfaceState,
                    latestVersion != null ? latestVersion : this.currentVersion,
                    this.errorCode,
                    this.errorMessage,
                    this.responseEnvelope
            );
        }

        public DispatchOutcome withCurrentVersion(Long latestVersion) {
            return new DispatchOutcome(
                    this.accepted,
                    this.idempotentReplay,
                    this.surfaceId,
                    this.surfaceState,
                    latestVersion,
                    this.errorCode,
                    this.errorMessage,
                    this.responseEnvelope
            );
        }

        public boolean isAccepted() {
            return accepted;
        }

        public boolean isIdempotentReplay() {
            return idempotentReplay;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public A2uiSurfaceLifecycleState getSurfaceState() {
            return surfaceState;
        }

        public Long getCurrentVersion() {
            return currentVersion;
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
