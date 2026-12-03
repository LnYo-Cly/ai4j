package io.github.lnyocly.ai4j.a2ui.protocol;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * Top-level A2UI v1.0 wire envelope carrying {@code "version": "1.0"} and a single
 * {@code agent_to_renderer} or {@code renderer_to_agent} command payload.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class A2uiEnvelope {

    private String version = A2uiVersion.V1_0;

    // agent_to_renderer
    private A2uiOperations.CreateSurfaceOp createSurface;
    private A2uiOperations.UpdateComponentsOp updateComponents;
    private A2uiOperations.UpdateDataModelOp updateDataModel;
    private A2uiOperations.DeleteSurfaceOp deleteSurface;
    private A2uiOperations.CallRendererFunctionOp callRendererFunction;
    private A2uiOperations.FunctionResponseOp agentFunctionResponse;

    // renderer_to_agent
    private A2uiOperations.A2uiActionEvent action;
    private A2uiOperations.CallAgentFunctionOp callAgentFunction;
    private A2uiOperations.FunctionResponseOp rendererFunctionResponse;
    private A2uiOperations.A2uiErrorReport error;

    public A2uiEnvelope() {
    }

    public static A2uiEnvelope createSurface(A2uiOperations.CreateSurfaceOp op) {
        A2uiEnvelope env = new A2uiEnvelope();
        env.setCreateSurface(op);
        return env;
    }

    public static A2uiEnvelope createSurface(String surfaceId,
                                             String catalogId,
                                             List<A2uiComponent> components,
                                             Map<String, Object> dataModel) {
        A2uiOperations.CreateSurfaceOp op = new A2uiOperations.CreateSurfaceOp(surfaceId, catalogId);
        op.setComponents(components);
        op.setDataModel(dataModel);
        return createSurface(op);
    }

    public static A2uiEnvelope updateComponents(String surfaceId, List<A2uiComponent> components) {
        A2uiEnvelope env = new A2uiEnvelope();
        env.setUpdateComponents(new A2uiOperations.UpdateComponentsOp(surfaceId, components));
        return env;
    }

    public static A2uiEnvelope updateDataModel(String surfaceId, String path, Object value) {
        A2uiEnvelope env = new A2uiEnvelope();
        env.setUpdateDataModel(new A2uiOperations.UpdateDataModelOp(surfaceId, path, value));
        return env;
    }

    public static A2uiEnvelope deleteSurface(String surfaceId) {
        A2uiEnvelope env = new A2uiEnvelope();
        env.setDeleteSurface(new A2uiOperations.DeleteSurfaceOp(surfaceId));
        return env;
    }

    public static A2uiEnvelope callRendererFunction(A2uiOperations.CallRendererFunctionOp op) {
        A2uiEnvelope env = new A2uiEnvelope();
        env.setCallRendererFunction(op);
        return env;
    }

    public static A2uiEnvelope agentFunctionResponse(A2uiOperations.FunctionResponseOp resp) {
        A2uiEnvelope env = new A2uiEnvelope();
        env.setAgentFunctionResponse(resp);
        return env;
    }

    public static A2uiEnvelope action(A2uiOperations.A2uiActionEvent action) {
        A2uiEnvelope env = new A2uiEnvelope();
        env.setAction(action);
        return env;
    }

    public static A2uiEnvelope callAgentFunction(A2uiOperations.CallAgentFunctionOp op) {
        A2uiEnvelope env = new A2uiEnvelope();
        env.setCallAgentFunction(op);
        return env;
    }

    public static A2uiEnvelope rendererFunctionResponse(A2uiOperations.FunctionResponseOp resp) {
        A2uiEnvelope env = new A2uiEnvelope();
        env.setRendererFunctionResponse(resp);
        return env;
    }

    public static A2uiEnvelope error(A2uiOperations.A2uiErrorReport error) {
        A2uiEnvelope env = new A2uiEnvelope();
        env.setError(error);
        return env;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = A2uiVersion.normalizeVersion(version);
    }

    public A2uiOperations.CreateSurfaceOp getCreateSurface() {
        return createSurface;
    }

    public void setCreateSurface(A2uiOperations.CreateSurfaceOp createSurface) {
        this.createSurface = createSurface;
    }

    public A2uiOperations.UpdateComponentsOp getUpdateComponents() {
        return updateComponents;
    }

    public void setUpdateComponents(A2uiOperations.UpdateComponentsOp updateComponents) {
        this.updateComponents = updateComponents;
    }

    public A2uiOperations.UpdateDataModelOp getUpdateDataModel() {
        return updateDataModel;
    }

    public void setUpdateDataModel(A2uiOperations.UpdateDataModelOp updateDataModel) {
        this.updateDataModel = updateDataModel;
    }

    public A2uiOperations.DeleteSurfaceOp getDeleteSurface() {
        return deleteSurface;
    }

    public void setDeleteSurface(A2uiOperations.DeleteSurfaceOp deleteSurface) {
        this.deleteSurface = deleteSurface;
    }

    public A2uiOperations.CallRendererFunctionOp getCallRendererFunction() {
        return callRendererFunction;
    }

    public void setCallRendererFunction(A2uiOperations.CallRendererFunctionOp callRendererFunction) {
        this.callRendererFunction = callRendererFunction;
    }

    public A2uiOperations.FunctionResponseOp getAgentFunctionResponse() {
        return agentFunctionResponse;
    }

    public void setAgentFunctionResponse(A2uiOperations.FunctionResponseOp agentFunctionResponse) {
        this.agentFunctionResponse = agentFunctionResponse;
    }

    public A2uiOperations.A2uiActionEvent getAction() {
        return action;
    }

    public void setAction(A2uiOperations.A2uiActionEvent action) {
        this.action = action;
    }

    public A2uiOperations.CallAgentFunctionOp getCallAgentFunction() {
        return callAgentFunction;
    }

    public void setCallAgentFunction(A2uiOperations.CallAgentFunctionOp callAgentFunction) {
        this.callAgentFunction = callAgentFunction;
    }

    public A2uiOperations.FunctionResponseOp getRendererFunctionResponse() {
        return rendererFunctionResponse;
    }

    public void setRendererFunctionResponse(A2uiOperations.FunctionResponseOp rendererFunctionResponse) {
        this.rendererFunctionResponse = rendererFunctionResponse;
    }

    public A2uiOperations.A2uiErrorReport getError() {
        return error;
    }

    public void setError(A2uiOperations.A2uiErrorReport error) {
        this.error = error;
    }

    @JsonIgnore
    public String resolvedSurfaceId() {
        if (createSurface != null) {
            return createSurface.getSurfaceId();
        }
        if (updateComponents != null) {
            return updateComponents.getSurfaceId();
        }
        if (updateDataModel != null) {
            return updateDataModel.getSurfaceId();
        }
        if (deleteSurface != null) {
            return deleteSurface.getSurfaceId();
        }
        if (callRendererFunction != null) {
            return callRendererFunction.getSurfaceId();
        }
        if (agentFunctionResponse != null) {
            return agentFunctionResponse.getSurfaceId();
        }
        if (action != null) {
            return action.getSurfaceId();
        }
        if (callAgentFunction != null) {
            return callAgentFunction.getSurfaceId();
        }
        if (rendererFunctionResponse != null) {
            return rendererFunctionResponse.getSurfaceId();
        }
        if (error != null) {
            return error.getSurfaceId();
        }
        return null;
    }

    @JsonIgnore
    public String operationKind() {
        if (createSurface != null) {
            return "createSurface";
        }
        if (updateComponents != null) {
            return "updateComponents";
        }
        if (updateDataModel != null) {
            return "updateDataModel";
        }
        if (deleteSurface != null) {
            return "deleteSurface";
        }
        if (callRendererFunction != null) {
            return "callRendererFunction";
        }
        if (agentFunctionResponse != null) {
            return "agentFunctionResponse";
        }
        if (action != null) {
            return "action";
        }
        if (callAgentFunction != null) {
            return "callAgentFunction";
        }
        if (rendererFunctionResponse != null) {
            return "rendererFunctionResponse";
        }
        if (error != null) {
            return "error";
        }
        return "empty";
    }

    @JsonIgnore
    public int payloadCount() {
        int count = 0;
        if (createSurface != null) count++;
        if (updateComponents != null) count++;
        if (updateDataModel != null) count++;
        if (deleteSurface != null) count++;
        if (callRendererFunction != null) count++;
        if (agentFunctionResponse != null) count++;
        if (action != null) count++;
        if (callAgentFunction != null) count++;
        if (rendererFunctionResponse != null) count++;
        if (error != null) count++;
        return count;
    }
}
