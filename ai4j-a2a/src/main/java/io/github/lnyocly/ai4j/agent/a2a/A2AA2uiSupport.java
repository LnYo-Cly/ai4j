package io.github.lnyocly.ai4j.agent.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.express.A2uiExpressStreamCompiler;
import io.github.lnyocly.ai4j.a2ui.macro.A2uiMacroRegistry;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Official A2UI 1.0 Extension support ({@value A2uiVersion#A2A_EXTENSION_URI}) for {@link A2AServer}
 * and {@link A2AClient}.
 *
 * <p>Implements capability negotiation via {@code X-A2A-Extensions} and
 * {@code a2uiRendererCapabilities} (with inbound alias {@code a2uiClientCapabilities}),
 * structured {@code application/a2ui+json} {@code DataPart} encoding/decoding (with inbound alias
 * {@code application/json+a2ui}), and graceful plain-text degradation for non-A2UI peers.</p>
 */
public final class A2AA2uiSupport {

    private A2AA2uiSupport() {
    }

    public static void advertiseExtension(AgentCard card, List<String> supportedCatalogIds) {
        if (card == null) {
            return;
        }
        List<String> catalogIds = (supportedCatalogIds == null || supportedCatalogIds.isEmpty())
                ? Collections.singletonList(A2uiVersion.BASIC_CATALOG_ID)
                : new ArrayList<String>(supportedCatalogIds);

        List<AgentCard.Extension> filtered = new ArrayList<AgentCard.Extension>();
        for (AgentCard.Extension existing : card.getExtensions()) {
            if (!A2uiVersion.A2A_EXTENSION_URI.equals(existing.getUri())) {
                filtered.add(existing);
            }
        }
        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put("supportedCatalogIds", catalogIds);
        params.put("acceptsInlineCatalogs", Boolean.FALSE);
        filtered.add(new AgentCard.Extension(
                A2uiVersion.A2A_EXTENSION_URI,
                "A2UI 1.0 declarative generative UI extension",
                false,
                params
        ));
        card.setExtensions(filtered);

        if (!card.getDefaultInputModes().contains(A2uiVersion.MIME_TYPE)) {
            card.getDefaultInputModes().add(A2uiVersion.MIME_TYPE);
        }
        if (!card.getDefaultOutputModes().contains(A2uiVersion.MIME_TYPE)) {
            card.getDefaultOutputModes().add(A2uiVersion.MIME_TYPE);
        }
    }

    public static void appendExtensionsToCapabilities(AgentCard card, Map<String, Object> capabilities) {
        if (card == null || capabilities == null || card.getExtensions().isEmpty()) {
            return;
        }
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (AgentCard.Extension ext : card.getExtensions()) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("uri", ext.getUri());
            if (ext.getDescription() != null && !ext.getDescription().isEmpty()) {
                item.put("description", ext.getDescription());
            }
            item.put("required", Boolean.valueOf(ext.isRequired()));
            if (ext.getParams() != null && !ext.getParams().isEmpty()) {
                item.put("params", ext.getParams());
            }
            list.add(item);
        }
        capabilities.put("extensions", list);
    }

    public static boolean supportsA2ui(AgentCard card) {
        if (card == null) {
            return false;
        }
        for (AgentCard.Extension ext : card.getExtensions()) {
            if (A2uiVersion.A2A_EXTENSION_URI.equals(ext.getUri())) {
                return true;
            }
        }
        return false;
    }

    public static NegotiatedRequest negotiateRequest(HttpExchange exchange,
                                                     ObjectNode root,
                                                     A2uiCatalogRegistry serverCatalogs) {
        boolean extensionHeaderPresent = false;
        if (exchange != null && exchange.getRequestHeaders() != null) {
            List<String> headers = exchange.getRequestHeaders().get(A2uiVersion.A2A_EXTENSIONS_HEADER);
            if (headers != null) {
                for (String header : headers) {
                    if (header != null && header.contains(A2uiVersion.A2A_EXTENSION_URI)) {
                        extensionHeaderPresent = true;
                        break;
                    }
                }
            }
        }

        ObjectNode params = A2AJson.objectField(root, "params");
        ObjectNode message = A2AJson.objectField(params, "message");
        ObjectNode configuration = A2AJson.objectField(params, "configuration");

        List<String> requestedCatalogs = extractRendererCatalogs(
                A2AJson.objectField(params, "metadata"),
                A2AJson.objectField(configuration, "metadata"),
                A2AJson.objectField(message, "metadata")
        );

        List<A2uiEnvelope> inboundA2ui = new ArrayList<A2uiEnvelope>();
        StringBuilder textBuilder = new StringBuilder();
        ArrayNode parts = A2AJson.arrayField(message, "parts");
        if (parts != null) {
            for (int i = 0; i < parts.size(); i++) {
                ObjectNode part = A2AJson.objectAt(parts, i);
                if (part == null) {
                    continue;
                }
                String text = A2AJson.text(part, "text");
                if (text != null && !text.trim().isEmpty()) {
                    if (textBuilder.length() > 0) {
                        textBuilder.append('\n');
                    }
                    textBuilder.append(text);
                    continue;
                }
                A2uiEnvelope dataEnvelope = tryExtractA2uiDataPart(part);
                if (dataEnvelope != null) {
                    inboundA2ui.add(dataEnvelope);
                }
            }
        }

        boolean a2uiActive = extensionHeaderPresent || !requestedCatalogs.isEmpty() || !inboundA2ui.isEmpty();
        Set<String> negotiatedCatalogs = new LinkedHashSet<String>();
        if (a2uiActive && serverCatalogs != null) {
            negotiatedCatalogs.addAll(serverCatalogs.negotiate(requestedCatalogs));
            if (negotiatedCatalogs.isEmpty()) {
                negotiatedCatalogs.add(A2uiVersion.BASIC_CATALOG_ID);
            }
        }

        String promptText = textBuilder.toString().trim();
        if (promptText.isEmpty() && !inboundA2ui.isEmpty()) {
            promptText = summarizeInboundEnvelopes(inboundA2ui);
        }

        return new NegotiatedRequest(a2uiActive, negotiatedCatalogs, promptText, inboundA2ui);
    }

    public static CompiledOutput compileAgentOutput(String rawOutput,
                                                    NegotiatedRequest negotiated,
                                                    A2uiCatalogRegistry catalogRegistry) {
        String text = rawOutput == null ? "" : rawOutput;
        if (!text.contains("<a2ui") && !text.contains("<A2UI")) {
            return new CompiledOutput(text, Collections.<A2uiEnvelope>emptyList());
        }
        final StringBuilder plain = new StringBuilder();
        final List<A2uiEnvelope> envelopes = new ArrayList<A2uiEnvelope>();
        A2uiCatalogRegistry catalogs = catalogRegistry == null ? A2uiCatalogRegistry.withStudioDefaults() : catalogRegistry;
        Set<String> allowedCatalogs = (negotiated != null && negotiated.isA2uiActive() && !negotiated.getNegotiatedCatalogs().isEmpty())
                ? negotiated.getNegotiatedCatalogs()
                : null;

        A2uiExpressStreamCompiler compiler = new A2uiExpressStreamCompiler(
                catalogs,
                A2uiMacroRegistry.withDefaults(),
                A2uiVersion.BASIC_CATALOG_ID,
                allowedCatalogs,
                new A2uiExpressStreamCompiler.Sink() {
                    @Override
                    public void onTextDelta(String delta) {
                        plain.append(delta);
                    }

                    @Override
                    public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                        if (negotiated != null && negotiated.isA2uiActive()) {
                            envelopes.add(envelope);
                        } else {
                            if (plain.length() > 0) {
                                plain.append('\n');
                            }
                            plain.append(snapshot.toCompactSummary());
                        }
                    }

                    @Override
                    public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                    }

                    @Override
                    public void onFallbackText(String markdownFallback) {
                        plain.append(markdownFallback);
                    }
                });
        compiler.feed(text);
        compiler.finish();
        return new CompiledOutput(plain.toString().trim(), envelopes);
    }

    public static Map<String, Object> buildArtifact(String taskId,
                                                    String text,
                                                    List<A2uiEnvelope> a2uiEnvelopes) {
        List<Object> parts = new ArrayList<Object>();
        if (text != null && !text.isEmpty()) {
            Map<String, Object> textPart = new LinkedHashMap<String, Object>();
            textPart.put("text", text);
            textPart.put("mediaType", "text/plain");
            parts.add(textPart);
        }
        if (a2uiEnvelopes != null) {
            for (A2uiEnvelope env : a2uiEnvelopes) {
                if (env != null) {
                    parts.add(toA2uiDataPart(env));
                }
            }
        }
        if (parts.isEmpty()) {
            Map<String, Object> emptyText = new LinkedHashMap<String, Object>();
            emptyText.put("text", "");
            emptyText.put("mediaType", "text/plain");
            parts.add(emptyText);
        }
        Map<String, Object> artifact = new LinkedHashMap<String, Object>();
        artifact.put("artifactId", "artifact-" + taskId);
        artifact.put("parts", parts);
        return artifact;
    }

    public static Map<String, Object> toA2uiDataPart(A2uiEnvelope envelope) {
        Map<String, Object> part = new LinkedHashMap<String, Object>();
        part.put("kind", "data");
        part.put("mediaType", A2uiVersion.MIME_TYPE);
        part.put("mimeType", A2uiVersion.MIME_TYPE);
        part.put("data", A2uiJson.toMap(envelope));
        return part;
    }

    public static Map<String, Object> buildClientSendParams(String messageText,
                                                            A2uiEnvelope inboundEnvelope,
                                                            List<String> supportedCatalogIds,
                                                            boolean returnImmediately) {
        List<Object> parts = new ArrayList<Object>();
        if (messageText != null && !messageText.trim().isEmpty()) {
            Map<String, Object> textPart = new LinkedHashMap<String, Object>();
            textPart.put("text", messageText);
            textPart.put("mediaType", "text/plain");
            parts.add(textPart);
        }
        if (inboundEnvelope != null) {
            parts.add(toA2uiDataPart(inboundEnvelope));
        }

        Map<String, Object> a2aMessage = new LinkedHashMap<String, Object>();
        a2aMessage.put("messageId", UUID.randomUUID().toString());
        a2aMessage.put("role", "ROLE_USER");
        a2aMessage.put("parts", parts);

        List<String> catalogs = (supportedCatalogIds == null || supportedCatalogIds.isEmpty())
                ? Collections.singletonList(A2uiVersion.BASIC_CATALOG_ID)
                : new ArrayList<String>(supportedCatalogIds);
        Map<String, Object> caps = new LinkedHashMap<String, Object>();
        caps.put("supportedCatalogIds", catalogs);
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put(A2uiVersion.RENDERER_CAPABILITIES_KEY, caps);
        a2aMessage.put("metadata", metadata);

        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put("message", a2aMessage);
        params.put("metadata", metadata);
        if (returnImmediately) {
            Map<String, Object> configuration = new LinkedHashMap<String, Object>();
            configuration.put("returnImmediately", Boolean.TRUE);
            params.put("configuration", configuration);
        }
        return params;
    }

    public static List<A2uiEnvelope> extractA2uiEnvelopes(JsonNode responseNode) {
        List<A2uiEnvelope> result = new ArrayList<A2uiEnvelope>();
        if (responseNode == null || !responseNode.isObject()) {
            return result;
        }
        ObjectNode root = (ObjectNode) responseNode;
        ObjectNode task = A2AJson.objectField(root, "task");
        if (task != null) {
            collectFromArtifacts(A2AJson.arrayField(task, "artifacts"), result);
        }
        ObjectNode artifactUpdate = A2AJson.objectField(root, "artifactUpdate");
        if (artifactUpdate != null) {
            collectFromArtifact(A2AJson.objectField(artifactUpdate, "artifact"), result);
        }
        collectFromArtifacts(A2AJson.arrayField(root, "artifacts"), result);
        return result;
    }

    private static void collectFromArtifacts(ArrayNode artifacts, List<A2uiEnvelope> out) {
        if (artifacts == null) {
            return;
        }
        for (int i = 0; i < artifacts.size(); i++) {
            collectFromArtifact(A2AJson.objectAt(artifacts, i), out);
        }
    }

    private static void collectFromArtifact(ObjectNode artifact, List<A2uiEnvelope> out) {
        if (artifact == null) {
            return;
        }
        ArrayNode parts = A2AJson.arrayField(artifact, "parts");
        if (parts == null) {
            return;
        }
        for (int i = 0; i < parts.size(); i++) {
            A2uiEnvelope env = tryExtractA2uiDataPart(A2AJson.objectAt(parts, i));
            if (env != null) {
                out.add(env);
            }
        }
    }

    private static A2uiEnvelope tryExtractA2uiDataPart(ObjectNode part) {
        if (part == null) {
            return null;
        }
        String mime = A2AJson.text(part, "mediaType");
        if (mime == null) {
            mime = A2AJson.text(part, "mimeType");
        }
        JsonNode data = part.get("data");
        if (data == null || !data.isObject()) {
            return null;
        }
        if (mime != null && !A2uiVersion.isA2uiMimeType(mime)) {
            return null;
        }
        try {
            return A2uiJson.fromTree(data);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static List<String> extractRendererCatalogs(ObjectNode... metadataNodes) {
        List<String> ids = new ArrayList<String>();
        for (ObjectNode meta : metadataNodes) {
            if (meta == null) {
                continue;
            }
            ObjectNode caps = A2AJson.objectField(meta, A2uiVersion.RENDERER_CAPABILITIES_KEY);
            if (caps == null) {
                caps = A2AJson.objectField(meta, A2uiVersion.LEGACY_CLIENT_CAPABILITIES_KEY);
            }
            if (caps == null) {
                continue;
            }
            ArrayNode arr = A2AJson.arrayField(caps, "supportedCatalogIds");
            if (arr != null) {
                for (int i = 0; i < arr.size(); i++) {
                    JsonNode item = arr.get(i);
                    if (item != null && item.isTextual() && !item.asText().trim().isEmpty()) {
                        ids.add(item.asText().trim());
                    }
                }
            }
        }
        return ids;
    }

    private static String summarizeInboundEnvelopes(List<A2uiEnvelope> inbound) {
        StringBuilder sb = new StringBuilder();
        for (A2uiEnvelope env : inbound) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            if (env.getAction() != null) {
                A2uiOperations.A2uiActionEvent act = env.getAction();
                sb.append("[A2UI action surface=").append(act.getSurfaceId())
                        .append(" name=").append(act.getName());
                if (act.getDataModel() != null && !act.getDataModel().isEmpty()) {
                    sb.append(" data=").append(A2uiJson.toJson(act.getDataModel()));
                }
                sb.append(']');
            } else {
                sb.append("[A2UI ").append(env.operationKind())
                        .append(" surface=").append(env.resolvedSurfaceId()).append(']');
            }
        }
        return sb.toString();
    }

    public static final class NegotiatedRequest {
        private final boolean a2uiActive;
        private final Set<String> negotiatedCatalogs;
        private final String promptText;
        private final List<A2uiEnvelope> inboundEnvelopes;

        public NegotiatedRequest(boolean a2uiActive,
                                 Set<String> negotiatedCatalogs,
                                 String promptText,
                                 List<A2uiEnvelope> inboundEnvelopes) {
            this.a2uiActive = a2uiActive;
            this.negotiatedCatalogs = Collections.unmodifiableSet(new LinkedHashSet<String>(negotiatedCatalogs));
            this.promptText = promptText == null ? "" : promptText;
            this.inboundEnvelopes = Collections.unmodifiableList(new ArrayList<A2uiEnvelope>(inboundEnvelopes));
        }

        public boolean isA2uiActive() {
            return a2uiActive;
        }

        public Set<String> getNegotiatedCatalogs() {
            return negotiatedCatalogs;
        }

        public String getPromptText() {
            return promptText;
        }

        public List<A2uiEnvelope> getInboundEnvelopes() {
            return inboundEnvelopes;
        }
    }

    public static final class CompiledOutput {
        private final String plainText;
        private final List<A2uiEnvelope> a2uiEnvelopes;

        public CompiledOutput(String plainText, List<A2uiEnvelope> a2uiEnvelopes) {
            this.plainText = plainText == null ? "" : plainText;
            this.a2uiEnvelopes = Collections.unmodifiableList(new ArrayList<A2uiEnvelope>(a2uiEnvelopes));
        }

        public String getPlainText() {
            return plainText;
        }

        public List<A2uiEnvelope> getA2uiEnvelopes() {
            return a2uiEnvelopes;
        }
    }
}
