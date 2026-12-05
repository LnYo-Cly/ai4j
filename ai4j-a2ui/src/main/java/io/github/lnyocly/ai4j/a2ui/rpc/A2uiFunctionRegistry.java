package io.github.lnyocly.ai4j.a2ui.rpc;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default-deny allowlist registry for A2UI v1.0 {@code callAgentFunction} RPC handlers (D2).
 *
 * <p>Physically isolated from any Coding Agent tool registry: only explicitly registered,
 * caller-authorized read-only/validation functions may be invoked from renderer RPC.</p>
 */
public class A2uiFunctionRegistry {

    public static final String CALLER_RENDERER = "renderer";
    public static final String CALLER_STUDIO = "studio";
    public static final String CALLER_A2A = "a2a";

    private final Map<String, Registration> registrations = new ConcurrentHashMap<String, Registration>();

    public A2uiFunctionRegistry register(String functionName,
                                         A2uiFunctionHandler handler,
                                         String... allowedCallers) {
        return register(A2uiVersion.BASIC_CATALOG_ID, functionName, handler, allowedCallers);
    }

    public A2uiFunctionRegistry register(String catalogId,
                                         String functionName,
                                         A2uiFunctionHandler handler,
                                         String... allowedCallers) {
        if (functionName == null || functionName.trim().isEmpty()) {
            throw new IllegalArgumentException("functionName must not be blank");
        }
        if (handler == null) {
            throw new IllegalArgumentException("handler must not be null");
        }
        String effectiveCatalog = (catalogId == null || catalogId.trim().isEmpty())
                ? A2uiVersion.BASIC_CATALOG_ID
                : catalogId.trim();
        Set<String> callers = new LinkedHashSet<String>();
        if (allowedCallers != null) {
            for (String caller : allowedCallers) {
                if (caller != null && !caller.trim().isEmpty()) {
                    callers.add(caller.trim());
                }
            }
        }
        if (callers.isEmpty()) {
            throw new IllegalArgumentException("At least one explicit allowedCaller is required (default-deny policy)");
        }
        Registration reg = new Registration(effectiveCatalog, functionName.trim(), handler, callers);
        registrations.put(keyOf(effectiveCatalog, functionName.trim()), reg);
        return this;
    }

    public boolean unregister(String catalogId, String functionName) {
        if (functionName == null || functionName.trim().isEmpty()) {
            return false;
        }
        String effectiveCatalog = (catalogId == null || catalogId.trim().isEmpty())
                ? A2uiVersion.BASIC_CATALOG_ID
                : catalogId.trim();
        return registrations.remove(keyOf(effectiveCatalog, functionName.trim())) != null;
    }

    public A2uiOperations.FunctionResponseOp invoke(A2uiOperations.CallAgentFunctionOp request,
                                                    String callerId) {
        if (request == null) {
            return A2uiOperations.FunctionResponseOp.error(null, null, "INVALID_REQUEST", "callAgentFunction payload is required");
        }
        String callId = request.getCallId();
        String surfaceId = request.getSurfaceId();
        String name = request.getName() == null ? "" : request.getName().trim();
        if (name.isEmpty()) {
            return A2uiOperations.FunctionResponseOp.error(callId, surfaceId, "MISSING_FUNCTION_NAME", "Function name is required");
        }
        String effectiveCaller = callerId == null ? "" : callerId.trim();
        if (effectiveCaller.isEmpty()) {
            return A2uiOperations.FunctionResponseOp.error(callId, surfaceId, "CALLER_DENIED", "Caller identity is required");
        }

        Registration reg = lookup(request.getCatalogId(), name);
        if (reg == null) {
            return A2uiOperations.FunctionResponseOp.error(
                    callId, surfaceId, "FUNCTION_NOT_ALLOWED",
                    "Function '" + name + "' is not registered in the A2UI RPC allowlist");
        }
        if (!reg.allowsCaller(effectiveCaller)) {
            return A2uiOperations.FunctionResponseOp.error(
                    callId, surfaceId, "CALLER_DENIED",
                    "Caller '" + effectiveCaller + "' is not permitted to invoke '" + name + "'");
        }

        A2uiFunctionHandler.InvocationContext ctx = new A2uiFunctionHandler.InvocationContext(
                callId,
                surfaceId,
                request.getSourceComponentId(),
                effectiveCaller,
                reg.catalogId,
                reg.functionName,
                request.getArgs(),
                request.getDataModel()
        );
        try {
            A2uiFunctionHandler.ExecutionResult execResult = reg.handler.execute(ctx);
            A2uiOperations.FunctionResponseOp resp = A2uiOperations.FunctionResponseOp.success(
                    callId,
                    surfaceId,
                    execResult == null ? null : execResult.getResult()
            );
            if (execResult != null && !execResult.getDataModelUpdates().isEmpty()) {
                resp.setDataModelUpdates(execResult.getDataModelUpdates());
            }
            return resp;
        } catch (Exception ex) {
            String msg = ex.getMessage() == null || ex.getMessage().trim().isEmpty()
                    ? ex.getClass().getSimpleName()
                    : ex.getMessage();
            return A2uiOperations.FunctionResponseOp.error(callId, surfaceId, "FUNCTION_EXECUTION_ERROR", msg);
        }
    }

    public Set<String> registeredFunctionKeys() {
        return Collections.unmodifiableSet(new LinkedHashSet<String>(registrations.keySet()));
    }

    private Registration lookup(String catalogId, String functionName) {
        if (catalogId != null && !catalogId.trim().isEmpty()) {
            return registrations.get(keyOf(catalogId.trim(), functionName));
        }
        Registration basic = registrations.get(keyOf(A2uiVersion.BASIC_CATALOG_ID, functionName));
        if (basic != null) {
            return basic;
        }
        Registration studio = registrations.get(keyOf(A2uiVersion.STUDIO_CATALOG_ID, functionName));
        if (studio != null) {
            return studio;
        }
        for (Registration reg : registrations.values()) {
            if (reg.functionName.equals(functionName)) {
                return reg;
            }
        }
        return null;
    }

    private static String keyOf(String catalogId, String functionName) {
        return catalogId + "::" + functionName;
    }

    private static final class Registration {
        private final String catalogId;
        private final String functionName;
        private final A2uiFunctionHandler handler;
        private final Set<String> allowedCallers;

        private Registration(String catalogId,
                             String functionName,
                             A2uiFunctionHandler handler,
                             Set<String> allowedCallers) {
            this.catalogId = catalogId;
            this.functionName = functionName;
            this.handler = handler;
            this.allowedCallers = Collections.unmodifiableSet(new LinkedHashSet<String>(allowedCallers));
        }

        private boolean allowsCaller(String caller) {
            return allowedCallers.contains(caller);
        }
    }

    public static String[] callers(String... values) {
        return values == null ? new String[0] : Arrays.copyOf(values, values.length);
    }
}
