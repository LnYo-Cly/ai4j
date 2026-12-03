package io.github.lnyocly.ai4j.a2ui.rpc;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Handler invoked by A2UI v1.0 {@code callAgentFunction} RPC messages without triggering an LLM turn.
 */
public interface A2uiFunctionHandler {

    ExecutionResult execute(InvocationContext context) throws Exception;

    final class InvocationContext {
        private final String callId;
        private final String surfaceId;
        private final String sourceComponentId;
        private final String callerId;
        private final String catalogId;
        private final String functionName;
        private final Map<String, Object> args;
        private final Map<String, Object> dataModel;

        public InvocationContext(String callId,
                                 String surfaceId,
                                 String sourceComponentId,
                                 String callerId,
                                 String catalogId,
                                 String functionName,
                                 Map<String, Object> args,
                                 Map<String, Object> dataModel) {
            this.callId = callId;
            this.surfaceId = surfaceId;
            this.sourceComponentId = sourceComponentId;
            this.callerId = callerId;
            this.catalogId = catalogId;
            this.functionName = functionName;
            this.args = args == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(args));
            this.dataModel = dataModel == null
                    ? Collections.<String, Object>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(dataModel));
        }

        public String getCallId() {
            return callId;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public String getSourceComponentId() {
            return sourceComponentId;
        }

        public String getCallerId() {
            return callerId;
        }

        public String getCatalogId() {
            return catalogId;
        }

        public String getFunctionName() {
            return functionName;
        }

        public Map<String, Object> getArgs() {
            return args;
        }

        public Map<String, Object> getDataModel() {
            return dataModel;
        }
    }

    final class ExecutionResult {
        private final Object result;
        private final List<A2uiOperations.UpdateDataModelOp> dataModelUpdates;

        public ExecutionResult(Object result, List<A2uiOperations.UpdateDataModelOp> dataModelUpdates) {
            this.result = result;
            this.dataModelUpdates = dataModelUpdates == null
                    ? Collections.<A2uiOperations.UpdateDataModelOp>emptyList()
                    : Collections.unmodifiableList(new ArrayList<A2uiOperations.UpdateDataModelOp>(dataModelUpdates));
        }

        public static ExecutionResult of(Object result) {
            return new ExecutionResult(result, Collections.<A2uiOperations.UpdateDataModelOp>emptyList());
        }

        public static ExecutionResult of(Object result, List<A2uiOperations.UpdateDataModelOp> updates) {
            return new ExecutionResult(result, updates);
        }

        public Object getResult() {
            return result;
        }

        public List<A2uiOperations.UpdateDataModelOp> getDataModelUpdates() {
            return dataModelUpdates;
        }
    }
}
