package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.express.A2uiExpressStreamCompiler;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionHandler;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiFunctionRegistry;
import io.github.lnyocly.ai4j.a2ui.rpc.A2uiSessionDispatcher;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;

/**
 * Per-workspace Studio A2UI v1.0 runtime bridge owned by {@link TuiBridgeService}.
 *
 * <p>Enforces D1 (static KV-cache-safe Express prompt &amp; compact history), D2 (isolated
 * default-deny {@link A2uiFunctionRegistry} physically separated from Coding Agent tools),
 * and D3 ({@code active / submitted / expired / archived} surface lifecycle state machine).</p>
 */
final class TuiA2uiBridge {

    interface HostHooks {
        void emitEvent(String type, Map<String, Object> data);

        void emitToolPhaseUpdate(String callId, String phase, String message);

        default void onSurfaceUpserted(String turnId, A2uiSurfaceSnapshot snapshot, A2uiEnvelope envelope, String callId) {
        }

        default void onSurfaceStateChanged(String surfaceId, A2uiSurfaceLifecycleState state, String reason, Map<String, Object> dataModel) {
        }
    }

    private static final int MAX_SEARCH_RESULTS = 20;
    private static final int MAX_SEARCH_VISITED = 4000;

    private final Path workspacePath;
    private final HostHooks hooks;
    private final A2uiCatalogRegistry catalogRegistry;
    private final A2uiMacroRegistry macroRegistry;
    private final A2uiFunctionRegistry functionRegistry;
    private final A2uiSessionDispatcher dispatcher;
    private final Map<String, String> surfaceTurnIds = new ConcurrentHashMap<String, String>();
    private final Map<String, String> surfaceCallIds = new ConcurrentHashMap<String, String>();
    private final java.util.concurrent.atomic.AtomicInteger turnSequence = new java.util.concurrent.atomic.AtomicInteger(0);
    private final Object streamLock = new Object();
    private volatile boolean enabled = true;
    private TurnCompilerState activeTurnCompiler;

    TuiA2uiBridge(Path workspacePath, HostHooks hooks) {
        this.workspacePath = workspacePath == null ? null : workspacePath.toAbsolutePath().normalize();
        this.hooks = hooks;
        this.catalogRegistry = A2uiCatalogRegistry.withStudioDefaults();
        this.macroRegistry = A2uiMacroRegistry.withDefaults();
        this.functionRegistry = createIsolatedStudioRegistry(this.workspacePath);
        this.dispatcher = new A2uiSessionDispatcher(this.functionRegistry);
    }

    A2uiCatalogRegistry getCatalogRegistry() {
        return catalogRegistry;
    }

    A2uiFunctionRegistry getFunctionRegistry() {
        return functionRegistry;
    }

    A2uiSessionDispatcher getDispatcher() {
        return dispatcher;
    }

    boolean isEnabled() {
        return enabled;
    }

    /**
     * Toggles A2UI prompt injection and streaming compilation at runtime (controlled from Settings).
     * Disabling archives any active inline surfaces cleanly (D3).
     */
    void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            synchronized (streamLock) {
                activeTurnCompiler = null;
            }
            archiveActiveSurfaces("a2ui_disabled");
        }
    }

    /** Fixed immutable KV-cache-safe static prompt appendix including Studio RPC &amp; tool boundaries (D1). */
    String buildStaticExpressPrompt() {
        String base = catalogRegistry.buildStaticExpressPrompt(catalogRegistry.registeredCatalogIds());
        String studioAddendum = "<studio_a2ui_rules>\n"
                + "- Blocking multi-field input that materially blocks correctness (not routine reversible choices): call `ask_user(question, fields=[...])`; the host renders an interactive form automatically.\n"
                + "- Non-blocking structured overviews (architecture/module breakdowns, API route or gate matrices, KPI dashboards, charts, citations, or follow-up actions): proactively emit an inline `<a2ui title=\"...\">...</a2ui>` block alongside concise Markdown prose.\n"
                + "- Read-only Studio RPCs callable via `@call(name, ..., mode=\"rpc\")`: "
                + "`studio.validatePath(path)`, `studio.validateForm(required, field, regex)`, `studio.searchFiles(query)`.\n"
                + "- Keep permission approvals, workspace trust, and credential/secret prompts on the host's native approval flow rather than `<a2ui>`.\n"
                + "</studio_a2ui_rules>\n";
        return base + studioAddendum;
    }

    /** Archives all active non-blocking surfaces (D3) and notifies listeners. */
    void archiveActiveSurfaces(String reason) {
        List<String> archived = dispatcher.archiveActiveSurfaces();
        for (String surfaceId : archived) {
            emitSurfaceState(surfaceId, A2uiSurfaceLifecycleState.ARCHIVED, reason);
        }
    }

    /**
     * Archives previously active non-blocking surfaces (D3) and prepares a streaming compiler
     * for {@code turnId} when A2UI is enabled.
     */
    void onTurnStarted(String turnId) {
        archiveActiveSurfaces("superseded_by_new_turn");
        synchronized (streamLock) {
            if (!enabled) {
                activeTurnCompiler = null;
                return;
            }
            activeTurnCompiler = new TurnCompilerState(
                    turnId, turnSequence.incrementAndGet(), catalogRegistry, macroRegistry, this);
        }
    }

    /**
     * Feeds an incremental assistant delta through the turn's A2UI Express stream compiler.
     * Emits {@code a2ui.surface} SSE events for completed blocks and returns only clean Markdown prose.
     */
    String filterAssistantDelta(String turnId, String delta) {
        if (delta == null || delta.isEmpty()) {
            return "";
        }
        if (!enabled) {
            return delta;
        }
        synchronized (streamLock) {
            if (activeTurnCompiler == null || (turnId != null && !turnId.equals(activeTurnCompiler.turnId))) {
                activeTurnCompiler = new TurnCompilerState(
                        turnId, turnSequence.incrementAndGet(), catalogRegistry, macroRegistry, this);
            }
            return activeTurnCompiler.feed(delta);
        }
    }

    /**
     * Flushes any trailing Express stream buffer at turn completion and returns clean final text
     * plus compact D1 history summary and emitted surface IDs.
     */
    TurnFinishResult finishTurn(String turnId, String rawFinalOutput, boolean cancelled) {
        String trailing = "";
        String compactHistory = rawFinalOutput == null ? "" : rawFinalOutput;
        String compiledProse = null;
        boolean sawStreamInput = false;
        List<String> surfaceIds = Collections.emptyList();
        synchronized (streamLock) {
            if (activeTurnCompiler != null) {
                trailing = activeTurnCompiler.finish();
                sawStreamInput = activeTurnCompiler.sawInput;
                compiledProse = activeTurnCompiler.fullEmittedProse.toString();
                compactHistory = activeTurnCompiler.compiler.getCompactHistoryText();
                surfaceIds = new ArrayList<String>(activeTurnCompiler.emittedSurfaceIds);
                activeTurnCompiler = null;
            }
        }
        if (!trailing.isEmpty() && hooks != null) {
            Map<String, Object> deltaEvent = new LinkedHashMap<String, Object>();
            deltaEvent.put("turnId", turnId);
            deltaEvent.put("delta", trailing);
            hooks.emitEvent("assistant.delta", deltaEvent);
        }
        if (cancelled) {
            expirePendingBlockingSurfaces("Turn cancelled by user");
        }
        String cleanFinal;
        if (sawStreamInput) {
            cleanFinal = compiledProse == null ? "" : compiledProse.trim();
        } else {
            cleanFinal = rawFinalOutput == null ? "" : rawFinalOutput;
            if (!surfaceIds.isEmpty()) {
                cleanFinal = stripRawA2uiTags(cleanFinal);
            }
        }
        return new TurnFinishResult(cleanFinal, trailing, compactHistory, surfaceIds);
    }

    /**
     * Blocks an {@code ask_user} tool call on a declarative A2UI v1.0 form surface until the user
     * submits an action or the session cancels/restarts (D3).
     */
    String askUserA2uiForm(String callId, String turnId, A2uiEnvelope createSurface, String fallbackQuestion) throws Exception {
        if (createSurface == null || createSurface.getCreateSurface() == null) {
            throw new IllegalArgumentException("A2UI createSurface envelope is required");
        }
        A2uiOperations.CreateSurfaceOp op = createSurface.getCreateSurface();
        String surfaceId = op.getSurfaceId();
        if (surfaceId == null || surfaceId.trim().isEmpty()) {
            surfaceId = "ask_" + UUID.randomUUID().toString().substring(0, 8);
            op.setSurfaceId(surfaceId);
        }
        op.setBlocking(Boolean.TRUE);
        op.setSendDataModel(Boolean.TRUE);

        if (turnId != null && !turnId.trim().isEmpty()) {
            surfaceTurnIds.put(surfaceId, turnId.trim());
        }
        if (callId != null && !callId.trim().isEmpty()) {
            surfaceCallIds.put(surfaceId, callId.trim());
        }

        CompletableFuture<A2uiOperations.A2uiActionEvent> future = dispatcher.registerBlockingSurface(createSurface);
        emitToolPhase(callId, "awaiting_approval", "Awaiting structured form input...");
        emitSurfaceEnvelope(createSurface, surfaceId, A2uiSurfaceLifecycleState.ACTIVE, true, callId, turnId);
        if (hooks != null) {
            hooks.onSurfaceUpserted(turnId, dispatcher.getSurface(surfaceId), createSurface, callId);
        }

        try {
            A2uiOperations.A2uiActionEvent action = future.get();
            emitToolPhase(callId, "running", "Form submitted · continuing...");
            Map<String, Object> compactAnswer = new LinkedHashMap<String, Object>();
            compactAnswer.put("surfaceId", surfaceId);
            compactAnswer.put("question", fallbackQuestion == null ? op.getTitle() : fallbackQuestion);
            compactAnswer.put("action", action == null ? "submitForm" : action.getName());
            compactAnswer.put("values", action != null && action.getDataModel() != null
                    ? action.getDataModel()
                    : Collections.<String, Object>emptyMap());
            if (action != null && action.getContext() != null && !action.getContext().isEmpty()) {
                compactAnswer.put("context", action.getContext());
            }
            return CliJson.toJson(compactAnswer);
        } catch (ExecutionException ex) {
            emitToolPhase(callId, "running", "Form expired");
            Map<String, Object> expired = new LinkedHashMap<String, Object>();
            expired.put("surfaceId", surfaceId);
            expired.put("expired", Boolean.TRUE);
            expired.put("reason", ex.getCause() == null ? "Surface expired" : ex.getCause().getMessage());
            return CliJson.toJson(expired);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            expirePendingBlockingSurfaces("Interrupted while awaiting form input");
            throw ex;
        }
    }

    void expirePendingBlockingSurfaces(String reason) {
        List<String> expired = dispatcher.expirePendingBlockingSurfaces(reason);
        for (String surfaceId : expired) {
            emitSurfaceState(surfaceId, A2uiSurfaceLifecycleState.EXPIRED, reason);
        }
    }

    /** Handles {@code POST /a2ui/action} from Studio UI. */
    Map<String, Object> handleAction(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("JSON body is required");
        }
        A2uiEnvelope envelope = parseInboundActionEnvelope(body);
        A2uiSessionDispatcher.DispatchOutcome outcome =
                dispatcher.handleInbound(envelope, A2uiFunctionRegistry.CALLER_STUDIO);

        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("ok", Boolean.valueOf(outcome.isAccepted()));
        res.put("surfaceId", outcome.getSurfaceId() != null ? outcome.getSurfaceId() : envelope.resolvedSurfaceId());
        if (outcome.getSurfaceState() != null) {
            res.put("state", outcome.getSurfaceState().getWireValue());
            if (outcome.getSurfaceState() == A2uiSurfaceLifecycleState.SUBMITTED) {
                emitSurfaceState(outcome.getSurfaceId(), A2uiSurfaceLifecycleState.SUBMITTED, "submitted");
            }
        }
        if (!outcome.isAccepted()) {
            res.put("errorCode", outcome.getErrorCode());
            res.put("errorMessage", outcome.getErrorMessage());
        } else if (envelope.getAction() != null) {
            A2uiOperations.A2uiActionEvent act = envelope.getAction();
            res.put("actionName", act.getName());
            if (act.getDataModel() != null) {
                res.put("dataModel", act.getDataModel());
            }
            if (outcome.getSurfaceState() != A2uiSurfaceLifecycleState.SUBMITTED) {
                res.put("followupMessage", buildCompactActionFollowup(act));
            }
        }
        return res;
    }

    /** Handles {@code POST /a2ui/rpc} ({@code callAgentFunction}) via isolated allowlist (D2). */
    Map<String, Object> handleRpc(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("JSON body is required");
        }
        A2uiEnvelope envelope = parseInboundRpcEnvelope(body);
        A2uiSessionDispatcher.DispatchOutcome outcome =
                dispatcher.handleInbound(envelope, A2uiFunctionRegistry.CALLER_STUDIO);

        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("ok", Boolean.valueOf(outcome.isAccepted()));
        A2uiEnvelope respEnv = outcome.getResponseEnvelope();
        if (respEnv != null) {
            res.put("envelope", A2uiJson.toMap(respEnv));
            A2uiOperations.FunctionResponseOp fnResp = respEnv.getAgentFunctionResponse();
            if (fnResp != null) {
                res.put("callId", fnResp.getCallId());
                res.put("surfaceId", fnResp.getSurfaceId());
                res.put("result", fnResp.getResult());
                if (!fnResp.isOk()) {
                    res.put("errorCode", fnResp.getErrorCode());
                    res.put("errorMessage", fnResp.getErrorMessage());
                }
                if (fnResp.getDataModelUpdates() != null && !fnResp.getDataModelUpdates().isEmpty()) {
                    res.put("dataModelUpdates", fnResp.getDataModelUpdates());
                }
            }
        } else if (!outcome.isAccepted()) {
            res.put("errorCode", outcome.getErrorCode());
            res.put("errorMessage", outcome.getErrorMessage());
        }
        return res;
    }

    /** Lists all persisted merged surface snapshots with D3 lifecycle states for replay. */
    Map<String, Object> listSurfacesPayload() {
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        for (A2uiSurfaceSnapshot snap : dispatcher.snapshotSurfaces()) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("surfaceId", snap.getSurfaceId());
            item.put("catalogId", snap.getCatalogId());
            item.put("rootId", snap.getRootId());
            item.put("title", snap.getTitle());
            item.put("blocking", Boolean.valueOf(snap.isBlocking()));
            item.put("state", snap.getState().getWireValue());
            String turnId = surfaceTurnIds.get(snap.getSurfaceId());
            if (turnId != null) {
                item.put("turnId", turnId);
            }
            String callId = surfaceCallIds.get(snap.getSurfaceId());
            if (callId != null) {
                item.put("callId", callId);
            }
            item.put("envelope", A2uiJson.toMap(snap.toCreateSurfaceEnvelope()));
            items.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("version", A2uiVersion.V1_0);
        out.put("catalogIds", catalogRegistry.registeredCatalogIds());
        out.put("surfaces", items);
        return out;
    }

    /** Hydrates persisted A2UI surfaces on session resume or daemon restart. */
    void restorePersistedSurfaces(List<A2uiTrajectorySupport.RestoredSurface> restored) {
        clearPersistedSurfaces();
        if (restored == null || restored.isEmpty()) {
            return;
        }
        for (A2uiTrajectorySupport.RestoredSurface item : restored) {
            if (item == null || item.snapshot == null) {
                continue;
            }
            dispatcher.restoreSnapshot(item.snapshot);
            if (item.turnId != null && !item.turnId.trim().isEmpty()) {
                surfaceTurnIds.put(item.surfaceId, item.turnId.trim());
            }
            if (item.callId != null && !item.callId.trim().isEmpty()) {
                surfaceCallIds.put(item.surfaceId, item.callId.trim());
            }
        }
        int minSeq = restored.size();
        while (true) {
            int cur = turnSequence.get();
            if (cur >= minSeq || turnSequence.compareAndSet(cur, minSeq)) {
                break;
            }
        }
    }

    /** Clears all tracked surfaces when resetting or switching away to an empty session. */
    void clearPersistedSurfaces() {
        synchronized (streamLock) {
            activeTurnCompiler = null;
        }
        dispatcher.clearSurfaces();
        surfaceTurnIds.clear();
        surfaceCallIds.clear();
    }

    private void onInlineStreamingStart(String turnId, String surfaceId, String title) {
        if (hooks == null || surfaceId == null) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("surfaceId", surfaceId);
        data.put("state", "streaming");
        if (turnId != null && !turnId.trim().isEmpty()) {
            data.put("turnId", turnId.trim());
        }
        if (title != null && !title.trim().isEmpty()) {
            data.put("title", title.trim());
        }
        hooks.emitEvent("a2ui.streaming", data);
    }

    private void onInlineStreamingAbort(String turnId, String surfaceId, String reason) {
        if (hooks == null || surfaceId == null) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("surfaceId", surfaceId);
        data.put("state", "aborted");
        if (turnId != null && !turnId.trim().isEmpty()) {
            data.put("turnId", turnId.trim());
        }
        if (reason != null && !reason.trim().isEmpty()) {
            data.put("reason", reason.trim());
        }
        hooks.emitEvent("a2ui.streaming", data);
    }

    private void onInlineSurfaceEmitted(String turnId, A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
        String surfaceId = envelope.resolvedSurfaceId();
        if (surfaceId != null && turnId != null && !turnId.trim().isEmpty()) {
            surfaceTurnIds.put(surfaceId, turnId.trim());
        }
        dispatcher.trackOutbound(envelope);
        A2uiSurfaceSnapshot tracked = dispatcher.getSurface(surfaceId);
        emitSurfaceEnvelope(envelope, surfaceId, A2uiSurfaceLifecycleState.ACTIVE,
                snapshot != null && snapshot.isBlocking(), null, turnId);
        if (hooks != null) {
            hooks.onSurfaceUpserted(turnId, tracked != null ? tracked : snapshot, envelope, null);
        }
    }

    private void emitSurfaceEnvelope(A2uiEnvelope envelope,
                                     String surfaceId,
                                     A2uiSurfaceLifecycleState state,
                                     boolean blocking,
                                     String callId,
                                     String turnId) {
        if (hooks == null) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("surfaceId", surfaceId);
        data.put("state", state.getWireValue());
        data.put("blocking", Boolean.valueOf(blocking));
        if (callId != null && !callId.trim().isEmpty()) {
            data.put("callId", callId);
        }
        if (turnId != null && !turnId.trim().isEmpty()) {
            data.put("turnId", turnId);
        }
        data.put("envelope", A2uiJson.toMap(envelope));
        hooks.emitEvent("a2ui.surface", data);
    }

    private void emitSurfaceState(String surfaceId, A2uiSurfaceLifecycleState state, String reason) {
        if (hooks == null || surfaceId == null) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("surfaceId", surfaceId);
        data.put("state", state.getWireValue());
        if (reason != null && !reason.trim().isEmpty()) {
            data.put("reason", reason);
        }
        hooks.emitEvent("a2ui.state", data);
        A2uiSurfaceSnapshot snap = dispatcher.getSurface(surfaceId);
        hooks.onSurfaceStateChanged(surfaceId, state, reason, snap == null ? null : snap.getDataModel());
    }

    private void emitToolPhase(String callId, String phase, String message) {
        if (hooks != null && callId != null && !callId.trim().isEmpty()) {
            hooks.emitToolPhaseUpdate(callId, phase, message);
        }
    }

    private static A2uiEnvelope parseInboundActionEnvelope(ObjectNode body) {
        if (body.has("action") && body.get("action").isObject()) {
            return A2uiJson.fromTree(body);
        }
        A2uiOperations.A2uiActionEvent act = new A2uiOperations.A2uiActionEvent();
        act.setSurfaceId(CliJson.getString(body, "surfaceId"));
        act.setName(CliJson.getString(body, "name"));
        act.setSourceComponentId(CliJson.getString(body, "sourceComponentId"));
        if (body.has("context") && body.get("context").isObject()) {
            act.setContext(A2uiJson.toMap(body.get("context")));
        }
        if (body.has("dataModel") && body.get("dataModel").isObject()) {
            act.setDataModel(A2uiJson.toMap(body.get("dataModel")));
        }
        return A2uiEnvelope.action(act);
    }

    private static A2uiEnvelope parseInboundRpcEnvelope(ObjectNode body) {
        if (body.has("callAgentFunction") && body.get("callAgentFunction").isObject()) {
            return A2uiJson.fromTree(body);
        }
        A2uiOperations.CallAgentFunctionOp op = new A2uiOperations.CallAgentFunctionOp();
        String callId = CliJson.getString(body, "callId");
        op.setCallId(callId == null || callId.trim().isEmpty() ? "rpc_" + UUID.randomUUID().toString().substring(0, 8) : callId);
        op.setSurfaceId(CliJson.getString(body, "surfaceId"));
        op.setCatalogId(CliJson.getString(body, "catalogId"));
        op.setSourceComponentId(CliJson.getString(body, "sourceComponentId"));
        op.setName(CliJson.getString(body, "name"));
        if (body.has("args") && body.get("args").isObject()) {
            op.setArgs(A2uiJson.toMap(body.get("args")));
        }
        if (body.has("dataModel") && body.get("dataModel").isObject()) {
            op.setDataModel(A2uiJson.toMap(body.get("dataModel")));
        }
        return A2uiEnvelope.callAgentFunction(op);
    }

    private static String buildCompactActionFollowup(A2uiOperations.A2uiActionEvent act) {
        StringBuilder sb = new StringBuilder();
        sb.append("[A2UI action surface=").append(act.getSurfaceId() == null ? "unknown" : act.getSurfaceId())
                .append(" name=").append(act.getName() == null ? "action" : act.getName()).append("]");
        if (act.getContext() != null && !act.getContext().isEmpty()) {
            sb.append(" context=").append(CliJson.toJson(act.getContext()));
        }
        if (act.getDataModel() != null && !act.getDataModel().isEmpty()) {
            sb.append(" values=").append(CliJson.toJson(act.getDataModel()));
        }
        return sb.toString();
    }

    private static String stripRawA2uiTags(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.replaceAll("(?is)<a2ui\\b[^>]*>.*?</a2ui>", "").trim();
    }

    private static A2uiFunctionRegistry createIsolatedStudioRegistry(final Path workspaceRoot) {
        A2uiFunctionRegistry registry = new A2uiFunctionRegistry();
        String[] callers = new String[]{A2uiFunctionRegistry.CALLER_STUDIO, A2uiFunctionRegistry.CALLER_RENDERER};

        registry.register(A2uiVersion.STUDIO_CATALOG_ID, "studio.validatePath", new A2uiFunctionHandler() {
            @Override
            public ExecutionResult execute(InvocationContext ctx) {
                Object rawPath = ctx.getArgs().get("path");
                String input = rawPath == null ? "" : String.valueOf(rawPath).trim();
                Map<String, Object> result = new LinkedHashMap<String, Object>();
                if (input.isEmpty()) {
                    result.put("valid", Boolean.FALSE);
                    result.put("message", "Path is required");
                    return ExecutionResult.of(result);
                }
                if (workspaceRoot == null) {
                    result.put("valid", Boolean.FALSE);
                    result.put("message", "Workspace root unavailable");
                    return ExecutionResult.of(result);
                }
                try {
                    Path resolved = workspaceRoot.resolve(input).normalize();
                    if (!resolved.startsWith(workspaceRoot)) {
                        result.put("valid", Boolean.FALSE);
                        result.put("message", "Path escapes workspace boundary");
                        return ExecutionResult.of(result);
                    }
                    boolean exists = Files.exists(resolved);
                    result.put("valid", Boolean.TRUE);
                    result.put("exists", Boolean.valueOf(exists));
                    result.put("isDirectory", Boolean.valueOf(exists && Files.isDirectory(resolved)));
                    result.put("relativePath", workspaceRoot.relativize(resolved).toString().replace('\\', '/'));
                    result.put("message", exists ? "Path exists in workspace" : "Valid new path inside workspace");
                    return ExecutionResult.of(result);
                } catch (Exception ex) {
                    result.put("valid", Boolean.FALSE);
                    result.put("message", "Invalid path syntax");
                    return ExecutionResult.of(result);
                }
            }
        }, callers);

        registry.register(A2uiVersion.STUDIO_CATALOG_ID, "studio.validateForm", new A2uiFunctionHandler() {
            @Override
            public ExecutionResult execute(InvocationContext ctx) {
                Map<String, Object> values = ctx.getDataModel();
                Object rulesObj = ctx.getArgs().get("required");
                List<String> errors = new ArrayList<String>();
                if (rulesObj instanceof List) {
                    for (Object item : (List<?>) rulesObj) {
                        String key = item == null ? "" : String.valueOf(item).trim();
                        if (key.isEmpty()) {
                            continue;
                        }
                        Object val = values.get(key);
                        if (val == null || String.valueOf(val).trim().isEmpty()) {
                            errors.add(key + " is required");
                        }
                    }
                }
                Object patternField = ctx.getArgs().get("field");
                Object regexObj = ctx.getArgs().get("regex");
                if (patternField != null && regexObj != null) {
                    String f = String.valueOf(patternField);
                    String v = values.get(f) == null ? "" : String.valueOf(values.get(f));
                    if (!Pattern.matches(String.valueOf(regexObj), v)) {
                        errors.add(f + " does not match required format");
                    }
                }
                Map<String, Object> result = new LinkedHashMap<String, Object>();
                result.put("valid", Boolean.valueOf(errors.isEmpty()));
                result.put("errors", errors);
                return ExecutionResult.of(result);
            }
        }, callers);

        registry.register(A2uiVersion.STUDIO_CATALOG_ID, "studio.searchFiles", new A2uiFunctionHandler() {
            @Override
            public ExecutionResult execute(InvocationContext ctx) throws Exception {
                String query = ctx.getArgs().get("query") == null
                        ? ""
                        : String.valueOf(ctx.getArgs().get("query")).trim().toLowerCase(Locale.ROOT);
                final List<String> matches = new ArrayList<String>();
                if (workspaceRoot != null && Files.isDirectory(workspaceRoot) && !query.isEmpty()) {
                    final int[] visited = new int[]{0};
                    final String q = query;
                    Files.walkFileTree(workspaceRoot, new SimpleFileVisitor<Path>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                            Path name = dir.getFileName();
                            if (name != null) {
                                String n = name.toString();
                                if (".git".equals(n) || "node_modules".equals(n) || "target".equals(n) || ".worktrees".equals(n)) {
                                    return FileVisitResult.SKIP_SUBTREE;
                                }
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            visited[0]++;
                            if (visited[0] > MAX_SEARCH_VISITED || matches.size() >= MAX_SEARCH_RESULTS) {
                                return FileVisitResult.TERMINATE;
                            }
                            String rel = workspaceRoot.relativize(file).toString().replace('\\', '/');
                            if (rel.toLowerCase(Locale.ROOT).contains(q)) {
                                matches.add(rel);
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            return FileVisitResult.CONTINUE;
                        }
                    });
                }
                Map<String, Object> result = new LinkedHashMap<String, Object>();
                result.put("matches", matches);
                return ExecutionResult.of(result);
            }
        }, callers);

        return registry;
    }

    static final class TurnFinishResult {
        final String cleanFinalOutput;
        final String trailingProse;
        final String compactHistoryText;
        final List<String> surfaceIds;

        TurnFinishResult(String cleanFinalOutput, String trailingProse, String compactHistoryText, List<String> surfaceIds) {
            this.cleanFinalOutput = cleanFinalOutput;
            this.trailingProse = trailingProse;
            this.compactHistoryText = compactHistoryText;
            this.surfaceIds = Collections.unmodifiableList(surfaceIds);
        }
    }

    private static final class TurnCompilerState {
        final String turnId;
        final StringBuilder stepOut = new StringBuilder();
        final StringBuilder fullEmittedProse = new StringBuilder();
        final List<String> emittedSurfaceIds = new ArrayList<String>();
        final A2uiExpressStreamCompiler compiler;
        boolean sawInput;

        TurnCompilerState(final String turnId,
                          int turnSeq,
                          A2uiCatalogRegistry catalogs,
                          A2uiMacroRegistry macros,
                          final TuiA2uiBridge owner) {
            this.turnId = turnId;
            Set<String> negotiated = new LinkedHashSet<String>(catalogs.registeredCatalogIds());
            this.compiler = new A2uiExpressStreamCompiler(
                    catalogs,
                    macros,
                    A2uiVersion.BASIC_CATALOG_ID,
                    negotiated,
                    new A2uiExpressStreamCompiler.Sink() {
                        @Override
                        public void onTextDelta(String text) {
                            stepOut.append(text);
                            fullEmittedProse.append(text);
                        }

                        @Override
                        public void onA2uiStreamingStart(String surfaceId, String title) {
                            owner.onInlineStreamingStart(turnId, surfaceId, title);
                        }

                        @Override
                        public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                            String sid = envelope.resolvedSurfaceId();
                            if (sid != null) {
                                emittedSurfaceIds.add(sid);
                            }
                            owner.onInlineSurfaceEmitted(turnId, envelope, snapshot);
                        }

                        @Override
                        public void onA2uiStreamingAbort(String surfaceId, String reason) {
                            owner.onInlineStreamingAbort(turnId, surfaceId, reason);
                        }

                        @Override
                        public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                            // Validation fallback text is delivered via onFallbackText.
                        }

                        @Override
                        public void onFallbackText(String markdownFallback) {
                            stepOut.append(markdownFallback);
                            fullEmittedProse.append(markdownFallback);
                        }
                    }).withSurfaceIdPrefix("a2ui-t" + turnSeq);
        }

        String feed(String delta) {
            sawInput = true;
            stepOut.setLength(0);
            compiler.feed(delta);
            return stepOut.toString();
        }

        String finish() {
            stepOut.setLength(0);
            compiler.finish();
            return stepOut.toString();
        }
    }
}
