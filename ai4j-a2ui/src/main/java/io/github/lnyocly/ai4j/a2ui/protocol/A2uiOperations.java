package io.github.lnyocly.ai4j.a2ui.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strongly-typed A2UI v1.0 wire payload records for {@code agent_to_renderer} and
 * {@code renderer_to_agent} envelopes.
 */
public final class A2uiOperations {

    private A2uiOperations() {
    }

    /**
     * {@code createSurface}: initializes a new surface, optionally bundling initial
     * components and dataModel in a single atomic v1.0 message.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CreateSurfaceOp {
        private String surfaceId;
        private String catalogId;
        private String rootId;
        private Boolean sendDataModel;
        private Boolean blocking;
        private String title;
        private List<A2uiComponent> components;
        private Map<String, Object> dataModel;
        private Map<String, Object> theme;

        public CreateSurfaceOp() {
        }

        public CreateSurfaceOp(String surfaceId, String catalogId) {
            this.surfaceId = surfaceId;
            this.catalogId = catalogId;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public void setSurfaceId(String surfaceId) {
            this.surfaceId = surfaceId;
        }

        public String getCatalogId() {
            return catalogId;
        }

        public void setCatalogId(String catalogId) {
            this.catalogId = catalogId;
        }

        public String getRootId() {
            return rootId;
        }

        public void setRootId(String rootId) {
            this.rootId = rootId;
        }

        public Boolean getSendDataModel() {
            return sendDataModel;
        }

        public void setSendDataModel(Boolean sendDataModel) {
            this.sendDataModel = sendDataModel;
        }

        public Boolean getBlocking() {
            return blocking;
        }

        public void setBlocking(Boolean blocking) {
            this.blocking = blocking;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public List<A2uiComponent> getComponents() {
            return components == null ? null : Collections.unmodifiableList(components);
        }

        public void setComponents(List<A2uiComponent> components) {
            this.components = components == null ? null : new ArrayList<A2uiComponent>(components);
        }

        public Map<String, Object> getDataModel() {
            return dataModel == null ? null : Collections.unmodifiableMap(dataModel);
        }

        public void setDataModel(Map<String, Object> dataModel) {
            this.dataModel = dataModel == null ? null : new LinkedHashMap<String, Object>(dataModel);
        }

        public Map<String, Object> getTheme() {
            return theme == null ? null : Collections.unmodifiableMap(theme);
        }

        public void setTheme(Map<String, Object> theme) {
            this.theme = theme == null ? null : new LinkedHashMap<String, Object>(theme);
        }
    }

    /** {@code updateComponents}: streams flat component definitions to add or replace inside a surface. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class UpdateComponentsOp {
        private String surfaceId;
        private List<A2uiComponent> components;

        public UpdateComponentsOp() {
        }

        public UpdateComponentsOp(String surfaceId, List<A2uiComponent> components) {
            this.surfaceId = surfaceId;
            setComponents(components);
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public void setSurfaceId(String surfaceId) {
            this.surfaceId = surfaceId;
        }

        public List<A2uiComponent> getComponents() {
            return components == null ? null : Collections.unmodifiableList(components);
        }

        public void setComponents(List<A2uiComponent> components) {
            this.components = components == null ? null : new ArrayList<A2uiComponent>(components);
        }
    }

    /** {@code updateDataModel}: updates reactive surface state at a JSON pointer path. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class UpdateDataModelOp {
        private String surfaceId;
        private String path;
        private Object value;
        private Object contents;

        public UpdateDataModelOp() {
        }

        public UpdateDataModelOp(String surfaceId, String path, Object value) {
            this.surfaceId = surfaceId;
            this.path = path;
            this.value = value;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public void setSurfaceId(String surfaceId) {
            this.surfaceId = surfaceId;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public Object getValue() {
            return value;
        }

        public void setValue(Object value) {
            this.value = value;
        }

        /** Compatibility alias accepted alongside {@code value} on inbound AG-UI/A2UI bridges. */
        public Object getContents() {
            return contents;
        }

        public void setContents(Object contents) {
            this.contents = contents;
        }

        public Object effectivePayload() {
            return value != null ? value : contents;
        }
    }

    /** {@code deleteSurface}: tears down a surface and frees its local state. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DeleteSurfaceOp {
        private String surfaceId;

        public DeleteSurfaceOp() {
        }

        public DeleteSurfaceOp(String surfaceId) {
            this.surfaceId = surfaceId;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public void setSurfaceId(String surfaceId) {
            this.surfaceId = surfaceId;
        }
    }

    /** {@code callRendererFunction}: agent-to-renderer bidirectional RPC invocation. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CallRendererFunctionOp {
        private String callId;
        private String surfaceId;
        private String catalogId;
        private String name;
        private Map<String, Object> args;
        private Boolean requireUserActivation;

        public CallRendererFunctionOp() {
        }

        public String getCallId() {
            return callId;
        }

        public void setCallId(String callId) {
            this.callId = callId;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public void setSurfaceId(String surfaceId) {
            this.surfaceId = surfaceId;
        }

        public String getCatalogId() {
            return catalogId;
        }

        public void setCatalogId(String catalogId) {
            this.catalogId = catalogId;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public Map<String, Object> getArgs() {
            return args == null ? null : Collections.unmodifiableMap(args);
        }

        public void setArgs(Map<String, Object> args) {
            this.args = args == null ? null : new LinkedHashMap<String, Object>(args);
        }

        public Boolean getRequireUserActivation() {
            return requireUserActivation;
        }

        public void setRequireUserActivation(Boolean requireUserActivation) {
            this.requireUserActivation = requireUserActivation;
        }
    }

    /** {@code callAgentFunction}: renderer-to-agent direct RPC invocation without triggering an LLM turn. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CallAgentFunctionOp {
        private String callId;
        private String surfaceId;
        private String sourceComponentId;
        private String catalogId;
        private String name;
        private Map<String, Object> args;
        private Map<String, Object> dataModel;

        public CallAgentFunctionOp() {
        }

        public String getCallId() {
            return callId;
        }

        public void setCallId(String callId) {
            this.callId = callId;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public void setSurfaceId(String surfaceId) {
            this.surfaceId = surfaceId;
        }

        public String getSourceComponentId() {
            return sourceComponentId;
        }

        public void setSourceComponentId(String sourceComponentId) {
            this.sourceComponentId = sourceComponentId;
        }

        public String getCatalogId() {
            return catalogId;
        }

        public void setCatalogId(String catalogId) {
            this.catalogId = catalogId;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public Map<String, Object> getArgs() {
            return args == null ? null : Collections.unmodifiableMap(args);
        }

        public void setArgs(Map<String, Object> args) {
            this.args = args == null ? null : new LinkedHashMap<String, Object>(args);
        }

        public Map<String, Object> getDataModel() {
            return dataModel == null ? null : Collections.unmodifiableMap(dataModel);
        }

        public void setDataModel(Map<String, Object> dataModel) {
            this.dataModel = dataModel == null ? null : new LinkedHashMap<String, Object>(dataModel);
        }
    }

    /** Shared {@code agentFunctionResponse} / {@code rendererFunctionResponse} payload. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class FunctionResponseOp {
        private String callId;
        private String surfaceId;
        private boolean ok;
        private Object result;
        private String errorCode;
        private String errorMessage;
        private List<UpdateDataModelOp> dataModelUpdates;

        public FunctionResponseOp() {
        }

        public static FunctionResponseOp success(String callId, String surfaceId, Object result) {
            FunctionResponseOp resp = new FunctionResponseOp();
            resp.setCallId(callId);
            resp.setSurfaceId(surfaceId);
            resp.setOk(true);
            resp.setResult(result);
            return resp;
        }

        public static FunctionResponseOp error(String callId,
                                               String surfaceId,
                                               String errorCode,
                                               String errorMessage) {
            FunctionResponseOp resp = new FunctionResponseOp();
            resp.setCallId(callId);
            resp.setSurfaceId(surfaceId);
            resp.setOk(false);
            resp.setErrorCode(errorCode);
            resp.setErrorMessage(errorMessage);
            return resp;
        }

        public String getCallId() {
            return callId;
        }

        public void setCallId(String callId) {
            this.callId = callId;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public void setSurfaceId(String surfaceId) {
            this.surfaceId = surfaceId;
        }

        public boolean isOk() {
            return ok;
        }

        public void setOk(boolean ok) {
            this.ok = ok;
        }

        public Object getResult() {
            return result;
        }

        public void setResult(Object result) {
            this.result = result;
        }

        public String getErrorCode() {
            return errorCode;
        }

        public void setErrorCode(String errorCode) {
            this.errorCode = errorCode;
        }

        public String getErrorMessage() {
            return errorMessage;
        }

        public void setErrorMessage(String errorMessage) {
            this.errorMessage = errorMessage;
        }

        public List<UpdateDataModelOp> getDataModelUpdates() {
            return dataModelUpdates == null ? null : Collections.unmodifiableList(dataModelUpdates);
        }

        public void setDataModelUpdates(List<UpdateDataModelOp> dataModelUpdates) {
            this.dataModelUpdates = dataModelUpdates == null ? null : new ArrayList<UpdateDataModelOp>(dataModelUpdates);
        }
    }

    /** {@code action}: renderer-to-agent user interaction payload. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class A2uiActionEvent {
        private String surfaceId;
        private String sourceComponentId;
        private String name;
        private String idempotencyKey;
        private Long expectedVersion;
        private Map<String, Object> context;
        private Map<String, Object> dataModel;
        private String timestamp;

        public A2uiActionEvent() {
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public void setSurfaceId(String surfaceId) {
            this.surfaceId = surfaceId;
        }

        public String getSourceComponentId() {
            return sourceComponentId;
        }

        public void setSourceComponentId(String sourceComponentId) {
            this.sourceComponentId = sourceComponentId;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getIdempotencyKey() {
            return idempotencyKey;
        }

        public void setIdempotencyKey(String idempotencyKey) {
            this.idempotencyKey = idempotencyKey;
        }

        public Long getExpectedVersion() {
            return expectedVersion;
        }

        public void setExpectedVersion(Long expectedVersion) {
            this.expectedVersion = expectedVersion;
        }

        public Map<String, Object> getContext() {
            return context == null ? null : Collections.unmodifiableMap(context);
        }

        public void setContext(Map<String, Object> context) {
            this.context = context == null ? null : new LinkedHashMap<String, Object>(context);
        }

        public Map<String, Object> getDataModel() {
            return dataModel == null ? null : Collections.unmodifiableMap(dataModel);
        }

        public void setDataModel(Map<String, Object> dataModel) {
            this.dataModel = dataModel == null ? null : new LinkedHashMap<String, Object>(dataModel);
        }

        public String getTimestamp() {
            return timestamp;
        }

        public void setTimestamp(String timestamp) {
            this.timestamp = timestamp;
        }
    }

    /** {@code error}: validation or renderer fault report. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class A2uiErrorReport {
        private String surfaceId;
        private String componentId;
        private String code;
        private String message;
        private Map<String, Object> details;

        public A2uiErrorReport() {
        }

        public A2uiErrorReport(String surfaceId, String componentId, String code, String message) {
            this.surfaceId = surfaceId;
            this.componentId = componentId;
            this.code = code;
            this.message = message;
        }

        public String getSurfaceId() {
            return surfaceId;
        }

        public void setSurfaceId(String surfaceId) {
            this.surfaceId = surfaceId;
        }

        public String getComponentId() {
            return componentId;
        }

        public void setComponentId(String componentId) {
            this.componentId = componentId;
        }

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }

        public Map<String, Object> getDetails() {
            return details == null ? null : Collections.unmodifiableMap(details);
        }

        public void setDetails(Map<String, Object> details) {
            this.details = details == null ? null : new LinkedHashMap<String, Object>(details);
        }
    }
}
