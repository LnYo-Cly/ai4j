package io.github.lnyocly.ai4j.a2ui.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Merged surface snapshot persisted in trajectory ledgers (D3) and used to produce compact
 * semantic summaries for LLM conversation history (D1).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class A2uiSurfaceSnapshot {

    private String surfaceId;
    private String catalogId;
    private String rootId;
    private String title;
    private boolean blocking;
    private A2uiSurfaceLifecycleState state = A2uiSurfaceLifecycleState.ACTIVE;
    private final Map<String, A2uiComponent> componentsById = new LinkedHashMap<String, A2uiComponent>();
    private final Map<String, Object> dataModel = new LinkedHashMap<String, Object>();

    public A2uiSurfaceSnapshot() {
    }

    public A2uiSurfaceSnapshot(String surfaceId, String catalogId) {
        this.surfaceId = surfaceId;
        this.catalogId = catalogId == null || catalogId.trim().isEmpty()
                ? A2uiVersion.BASIC_CATALOG_ID
                : catalogId.trim();
        this.rootId = "root";
    }

    public void apply(A2uiEnvelope envelope) {
        if (envelope == null) {
            return;
        }
        if (envelope.getCreateSurface() != null) {
            A2uiOperations.CreateSurfaceOp op = envelope.getCreateSurface();
            this.surfaceId = op.getSurfaceId();
            if (op.getCatalogId() != null && !op.getCatalogId().trim().isEmpty()) {
                this.catalogId = op.getCatalogId().trim();
            }
            if (op.getRootId() != null && !op.getRootId().trim().isEmpty()) {
                this.rootId = op.getRootId().trim();
            }
            if (op.getTitle() != null) {
                this.title = op.getTitle();
            }
            if (op.getBlocking() != null) {
                this.blocking = op.getBlocking().booleanValue();
            }
            this.componentsById.clear();
            if (op.getComponents() != null) {
                for (A2uiComponent comp : op.getComponents()) {
                    if (comp != null && comp.getId() != null) {
                        this.componentsById.put(comp.getId(), comp);
                    }
                }
            }
            this.dataModel.clear();
            if (op.getDataModel() != null) {
                this.dataModel.putAll(op.getDataModel());
            }
            return;
        }
        if (envelope.getUpdateComponents() != null) {
            List<A2uiComponent> comps = envelope.getUpdateComponents().getComponents();
            if (comps != null) {
                for (A2uiComponent comp : comps) {
                    if (comp != null && comp.getId() != null) {
                        this.componentsById.put(comp.getId(), comp);
                    }
                }
            }
            return;
        }
        if (envelope.getUpdateDataModel() != null) {
            A2uiOperations.UpdateDataModelOp op = envelope.getUpdateDataModel();
            A2uiJson.setPointer(this.dataModel, op.getPath(), op.effectivePayload());
        }
    }

    /**
     * Converts this merged snapshot back into a single atomic v1.0 {@code createSurface} envelope
     * suitable for compact trajectory persistence or replay.
     */
    public A2uiEnvelope toCreateSurfaceEnvelope() {
        A2uiOperations.CreateSurfaceOp op = new A2uiOperations.CreateSurfaceOp(surfaceId, catalogId);
        op.setRootId(rootId);
        op.setTitle(title);
        op.setBlocking(blocking ? Boolean.TRUE : null);
        op.setComponents(new ArrayList<A2uiComponent>(componentsById.values()));
        if (!dataModel.isEmpty()) {
            op.setDataModel(dataModel);
        }
        return A2uiEnvelope.createSurface(op);
    }

    /**
     * Builds a compact D1 semantic summary for LLM conversation history without dumping raw
     * component wire JSON into the prompt context.
     */
    public String toCompactSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("[A2UI surface=").append(surfaceId == null ? "unknown" : surfaceId);
        if (title != null && !title.trim().isEmpty()) {
            sb.append(" title=\"").append(title.trim()).append('"');
        }
        sb.append(" state=").append(state.getWireValue());
        sb.append(" components=").append(componentsById.size());
        if (!dataModel.isEmpty()) {
            sb.append(" keys=").append(dataModel.keySet());
        }
        sb.append(']');
        return sb.toString();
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

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public boolean isBlocking() {
        return blocking;
    }

    public void setBlocking(boolean blocking) {
        this.blocking = blocking;
    }

    public A2uiSurfaceLifecycleState getState() {
        return state;
    }

    public void setState(A2uiSurfaceLifecycleState state) {
        this.state = state == null ? A2uiSurfaceLifecycleState.ACTIVE : state;
    }

    public List<A2uiComponent> getComponents() {
        return Collections.unmodifiableList(new ArrayList<A2uiComponent>(componentsById.values()));
    }

    public void setComponents(List<A2uiComponent> components) {
        this.componentsById.clear();
        if (components != null) {
            for (A2uiComponent comp : components) {
                if (comp != null && comp.getId() != null) {
                    this.componentsById.put(comp.getId(), comp);
                }
            }
        }
    }

    public Map<String, Object> getDataModel() {
        return Collections.unmodifiableMap(dataModel);
    }

    public void setDataModel(Map<String, Object> dataModel) {
        this.dataModel.clear();
        if (dataModel != null) {
            this.dataModel.putAll(dataModel);
        }
    }
}
