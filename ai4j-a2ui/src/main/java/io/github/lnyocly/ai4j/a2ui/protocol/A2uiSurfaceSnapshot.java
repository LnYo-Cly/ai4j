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
    private volatile long version = 1L;
    private boolean initialized;
    private volatile A2uiSurfaceLifecycleState state = A2uiSurfaceLifecycleState.ACTIVE;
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

    public synchronized void apply(A2uiEnvelope envelope) {
        if (envelope == null) {
            return;
        }
        if (envelope.getCreateSurface() != null) {
            A2uiOperations.CreateSurfaceOp op = envelope.getCreateSurface();
            if (this.initialized) {
                this.version++;
            } else {
                this.initialized = true;
                if (this.version < 1L) {
                    this.version = 1L;
                }
            }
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
            this.blocking = Boolean.TRUE.equals(op.getBlocking());
            this.state = A2uiSurfaceLifecycleState.ACTIVE;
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
                this.initialized = true;
                this.version++;
            }
            return;
        }
        if (envelope.getUpdateDataModel() != null) {
            A2uiOperations.UpdateDataModelOp op = envelope.getUpdateDataModel();
            A2uiJson.setPointer(this.dataModel, op.getPath(), op.effectivePayload());
            this.initialized = true;
            this.version++;
        }
    }

    /**
     * Converts this merged snapshot back into a single atomic v1.0 {@code createSurface} envelope
     * suitable for compact trajectory persistence or replay.
     */
    public synchronized A2uiEnvelope toCreateSurfaceEnvelope() {
        A2uiOperations.CreateSurfaceOp op = new A2uiOperations.CreateSurfaceOp(surfaceId, catalogId);
        op.setRootId(rootId);
        op.setTitle(title);
        op.setBlocking(blocking ? Boolean.TRUE : null);
        op.setComponents(new ArrayList<A2uiComponent>(componentsById.values()));
        if (!dataModel.isEmpty()) {
            op.setDataModel(new LinkedHashMap<String, Object>(dataModel));
        }
        return A2uiEnvelope.createSurface(op);
    }

    /**
     * Builds a compact D1 semantic summary for LLM conversation history without dumping raw
     * component wire JSON into the prompt context.
     */
    public synchronized String toCompactSummary() {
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

    public synchronized String getSurfaceId() {
        return surfaceId;
    }

    public synchronized void setSurfaceId(String surfaceId) {
        this.surfaceId = surfaceId;
    }

    public synchronized String getCatalogId() {
        return catalogId;
    }

    public synchronized void setCatalogId(String catalogId) {
        this.catalogId = catalogId;
    }

    public synchronized String getRootId() {
        return rootId;
    }

    public synchronized void setRootId(String rootId) {
        this.rootId = rootId;
    }

    public synchronized String getTitle() {
        return title;
    }

    public synchronized void setTitle(String title) {
        this.title = title;
    }

    public synchronized boolean isBlocking() {
        return blocking;
    }

    public synchronized void setBlocking(boolean blocking) {
        this.blocking = blocking;
    }

    public synchronized long getVersion() {
        return version;
    }

    public synchronized void setVersion(long version) {
        if (version >= 1L) {
            this.version = version;
        }
    }

    public synchronized long bumpVersion() {
        this.version++;
        return this.version;
    }

    public synchronized A2uiSurfaceLifecycleState getState() {
        return state;
    }

    public synchronized void setState(A2uiSurfaceLifecycleState state) {
        A2uiSurfaceLifecycleState next = state == null ? A2uiSurfaceLifecycleState.ACTIVE : state;
        if (this.state != next) {
            this.state = next;
            this.version++;
        }
    }

    public synchronized List<A2uiComponent> getComponents() {
        return Collections.unmodifiableList(new ArrayList<A2uiComponent>(componentsById.values()));
    }

    public synchronized void setComponents(List<A2uiComponent> components) {
        this.componentsById.clear();
        if (components != null) {
            for (A2uiComponent comp : components) {
                if (comp != null && comp.getId() != null) {
                    this.componentsById.put(comp.getId(), comp);
                }
            }
        }
    }

    public synchronized Map<String, Object> getDataModel() {
        return Collections.unmodifiableMap(new LinkedHashMap<String, Object>(dataModel));
    }

    public synchronized void setDataModel(Map<String, Object> dataModel) {
        this.dataModel.clear();
        if (dataModel != null) {
            this.dataModel.putAll(dataModel);
        }
    }
}
