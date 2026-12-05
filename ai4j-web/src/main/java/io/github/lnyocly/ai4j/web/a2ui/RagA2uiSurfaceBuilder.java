package io.github.lnyocly.ai4j.web.a2ui;

import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiDynamicValue;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.web.codec.AguiSseCodec;
import io.github.lnyocly.ai4j.web.sse.AiSseSink;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds standard A2UI v1.0 surfaces for RAG entity disambiguation and citation evidence cards,
 * emitted cleanly over AG-UI {@code ACTIVITY_SNAPSHOT(a2ui-surface)} without disturbing existing
 * AG-UI state/custom streams.
 */
public final class RagA2uiSurfaceBuilder {

    public static final String DEFAULT_DISAMBIGUATION_ACTION = "rag.selectEntity";

    private RagA2uiSurfaceBuilder() {
    }

    public static A2uiEnvelope buildDisambiguationSurface(String surfaceId,
                                                          String query,
                                                          List<String> candidateEntities,
                                                          String actionName) {
        String sid = isBlank(surfaceId) ? "rag-disambiguation" : surfaceId.trim();
        String act = isBlank(actionName) ? DEFAULT_DISAMBIGUATION_ACTION : actionName.trim();
        List<String> options = new ArrayList<String>();
        if (candidateEntities != null) {
            for (String entity : candidateEntities) {
                if (!isBlank(entity)) {
                    options.add(entity.trim());
                }
            }
        }
        String promptText = isBlank(query)
                ? "Multiple matching entities were found. Select one to narrow retrieval:"
                : "Multiple entities match \"" + query.trim() + "\". Choose the target entity:";

        List<A2uiComponent> components = new ArrayList<A2uiComponent>();
        components.add(A2uiComponent.of("root", "Card").withChild("col"));
        components.add(A2uiComponent.of("col", "Column")
                .withChildren(Arrays.asList("title", "prompt", "picker", "confirm"))
                .prop("gap", "sm"));
        components.add(A2uiComponent.of("title", "Text").prop("text", "Clarify Target Entity").prop("variant", "h3"));
        components.add(A2uiComponent.of("prompt", "Text").prop("text", promptText).prop("variant", "body"));
        components.add(A2uiComponent.of("picker", "ChoicePicker")
                .prop("label", "Candidate Entity")
                .prop("options", options)
                .prop("value", A2uiDynamicValue.path("/rag/selectedEntity"))
                .prop("multiple", Boolean.FALSE));

        Map<String, Object> callArgs = new LinkedHashMap<String, Object>();
        if (!isBlank(query)) {
            callArgs.put("query", query.trim());
        }
        components.add(A2uiComponent.of("confirm", "Button")
                .prop("label", "Confirm & Search")
                .prop("variant", "primary")
                .prop("action", A2uiDynamicValue.call(act, callArgs)));

        Map<String, Object> ragData = new LinkedHashMap<String, Object>();
        ragData.put("selectedEntity", options.isEmpty() ? "" : options.get(0));
        ragData.put("query", query == null ? "" : query);
        Map<String, Object> dataModel = new LinkedHashMap<String, Object>();
        dataModel.put("rag", ragData);

        A2uiOperations.CreateSurfaceOp op = new A2uiOperations.CreateSurfaceOp(sid, A2uiVersion.BASIC_CATALOG_ID);
        op.setRootId("root");
        op.setTitle("RAG Disambiguation");
        op.setComponents(components);
        op.setDataModel(dataModel);
        return A2uiEnvelope.createSurface(op);
    }

    public static A2uiEnvelope buildCitationsSurface(String surfaceId,
                                                     RagResult result,
                                                     boolean useStudioCatalog) {
        String sid = isBlank(surfaceId) ? "rag-citations" : surfaceId.trim();
        List<RagCitation> citations = resolveCitations(result);

        List<A2uiComponent> components = new ArrayList<A2uiComponent>();
        List<String> colChildren = new ArrayList<String>();
        colChildren.add("heading");

        components.add(A2uiComponent.of("root", "Card").withChild("col"));
        components.add(A2uiComponent.of("heading", "Text")
                .prop("text", "Sources (" + citations.size() + ")")
                .prop("variant", "h3"));

        int idx = 0;
        for (RagCitation citation : citations) {
            if (citation == null) {
                continue;
            }
            idx++;
            String cardId = "cite_" + idx;
            colChildren.add(cardId);
            String title = firstNonBlank(citation.getSourceName(), citation.getSourcePath(), "Source " + idx);
            if (citation.getPageNumber() != null) {
                title = title + " (p." + citation.getPageNumber() + ")";
            }
            if (useStudioCatalog) {
                A2uiComponent comp = A2uiComponent.of(cardId, "RagCitationCard")
                        .withCatalogId(A2uiVersion.STUDIO_CATALOG_ID)
                        .prop("citationId", firstNonBlank(citation.getCitationId(), "S" + idx))
                        .prop("sourceTitle", title)
                        .prop("snippet", citation.getSnippet() == null ? "" : citation.getSnippet());
                if (!isBlank(citation.getSectionTitle())) {
                    comp.prop("sectionTitle", citation.getSectionTitle());
                }
                if (!isBlank(citation.getSourceUri())) {
                    comp.prop("sourceUri", citation.getSourceUri());
                }
                components.add(comp);
            } else {
                String innerCol = cardId + "_col";
                String titleId = cardId + "_t";
                String snippetId = cardId + "_s";
                components.add(A2uiComponent.of(cardId, "Card").withChild(innerCol));
                components.add(A2uiComponent.of(innerCol, "Column")
                        .withChildren(Arrays.asList(titleId, snippetId))
                        .prop("gap", "xs"));
                components.add(A2uiComponent.of(titleId, "Text")
                        .prop("text", "[" + firstNonBlank(citation.getCitationId(), "S" + idx) + "] " + title)
                        .prop("variant", "caption"));
                components.add(A2uiComponent.of(snippetId, "Text")
                        .prop("text", citation.getSnippet() == null ? "" : citation.getSnippet())
                        .prop("variant", "body"));
            }
        }

        components.add(1, A2uiComponent.of("col", "Column").withChildren(colChildren).prop("gap", "sm"));

        A2uiOperations.CreateSurfaceOp op = new A2uiOperations.CreateSurfaceOp(sid, A2uiVersion.BASIC_CATALOG_ID);
        op.setRootId("root");
        op.setTitle("RAG Citations");
        op.setComponents(components);
        return A2uiEnvelope.createSurface(op);
    }

    public static void emitDisambiguation(AiSseSink sink,
                                          AguiSseCodec codec,
                                          String messageId,
                                          String surfaceId,
                                          String query,
                                          List<String> candidateEntities,
                                          String actionName) throws IOException {
        A2uiEnvelope env = buildDisambiguationSurface(surfaceId, query, candidateEntities, actionName);
        sink.send(codec.a2uiSurfaceSnapshot(messageId, Collections.singletonList(env)));
    }

    public static void emitCitations(AiSseSink sink,
                                     AguiSseCodec codec,
                                     String messageId,
                                     String surfaceId,
                                     RagResult result,
                                     boolean useStudioCatalog) throws IOException {
        A2uiEnvelope env = buildCitationsSurface(surfaceId, result, useStudioCatalog);
        sink.send(codec.a2uiSurfaceSnapshot(messageId, Collections.singletonList(env)));
    }

    private static List<RagCitation> resolveCitations(RagResult result) {
        if (result == null) {
            return Collections.emptyList();
        }
        if (result.getCitations() != null && !result.getCitations().isEmpty()) {
            return result.getCitations();
        }
        if (result.getSources() != null && !result.getSources().isEmpty()) {
            return result.getSources();
        }
        return Collections.emptyList();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return "";
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
