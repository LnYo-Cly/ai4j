package io.github.lnyocly.ai4j.agent.rag;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.agent.util.AgentJson;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Content;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAssetStore;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Standalone decoupled VLM inspection tool ({@code inspect_image}) so text-only flagship models
 * (e.g. DeepSeek-R1 / Qwen3 text) can inspect original document figures, architecture diagrams,
 * and image-rendered tables on demand via {@code [IMG:assetId]} hints.
 */
public class VisionInspectTool {

    public static final String DEFAULT_TOOL_NAME = "inspect_image";
    public static final String DEFAULT_DESCRIPTION =
            "Inspect an original document figure, chart, or diagram by asset_id using a vision model. "
                    + "Use this when retrieved text references [IMG:assetId] and visual details are needed.";
    public static final String DEFAULT_SYSTEM_PROMPT =
            "You are a precise document figure analyst. Answer the user's question based strictly on what is "
                    + "visible in the provided image. Extract exact numbers, labels, and relationships without inventing details.";

    @FunctionalInterface
    public interface AssetAuthorizer {
        boolean isAllowed(MediaAsset asset) throws Exception;
    }

    private final IChatService visionChatService;
    private final String visionModel;
    private final MediaAssetStore mediaAssetStore;
    private final String systemPrompt;
    private final Float temperature;
    private final String name;
    private final String description;
    private final DocumentChunkStore documentChunkStore;
    private final String dataset;
    private final FilterExpression filterExpression;
    private final Supplier<FilterExpression> filterExpressionSupplier;
    private final AssetAuthorizer assetAuthorizer;

    public VisionInspectTool(IChatService visionChatService,
                             String visionModel,
                             MediaAssetStore mediaAssetStore) {
        this(visionChatService, visionModel, mediaAssetStore,
                DEFAULT_SYSTEM_PROMPT, Float.valueOf(0.1f), DEFAULT_TOOL_NAME, DEFAULT_DESCRIPTION);
    }

    public VisionInspectTool(IChatService visionChatService,
                             String visionModel,
                             MediaAssetStore mediaAssetStore,
                             String systemPrompt,
                             Float temperature,
                             String name,
                             String description) {
        this(visionChatService, visionModel, mediaAssetStore, systemPrompt, temperature, name, description,
                null, null, null, null, null);
    }

    private VisionInspectTool(IChatService visionChatService,
                              String visionModel,
                              MediaAssetStore mediaAssetStore,
                              String systemPrompt,
                              Float temperature,
                              String name,
                              String description,
                              DocumentChunkStore documentChunkStore,
                              String dataset,
                              FilterExpression filterExpression,
                              Supplier<FilterExpression> filterExpressionSupplier,
                              AssetAuthorizer assetAuthorizer) {
        if (visionChatService == null) {
            throw new IllegalArgumentException("visionChatService is required");
        }
        if (isBlank(visionModel)) {
            throw new IllegalArgumentException("visionModel is required");
        }
        if (mediaAssetStore == null) {
            throw new IllegalArgumentException("mediaAssetStore is required");
        }
        this.visionChatService = visionChatService;
        this.visionModel = visionModel.trim();
        this.mediaAssetStore = mediaAssetStore;
        this.systemPrompt = isBlank(systemPrompt) ? DEFAULT_SYSTEM_PROMPT : systemPrompt.trim();
        this.temperature = temperature == null ? Float.valueOf(0.1f) : temperature;
        this.name = isBlank(name) ? DEFAULT_TOOL_NAME : name.trim();
        this.description = isBlank(description) ? DEFAULT_DESCRIPTION : description;
        this.documentChunkStore = documentChunkStore;
        this.dataset = isBlank(dataset) ? null : dataset.trim();
        this.filterExpression = filterExpression;
        this.filterExpressionSupplier = filterExpressionSupplier;
        this.assetAuthorizer = assetAuthorizer;
    }

    /**
     * Returns a copy of this tool with additional fail-closed ACL filtering and chunk-store ownership
     * context AND-combined with any existing filters.
     */
    public VisionInspectTool withAcl(DocumentChunkStore extraChunkStore,
                                     String extraDataset,
                                     FilterExpression extraFilter,
                                     final Supplier<FilterExpression> extraSupplier) {
        if (extraChunkStore == null && isBlank(extraDataset) && extraFilter == null && extraSupplier == null) {
            return this;
        }
        DocumentChunkStore resolvedStore = this.documentChunkStore != null ? this.documentChunkStore : extraChunkStore;
        String resolvedDataset = !isBlank(this.dataset) ? this.dataset : extraDataset;
        FilterExpression mergedFilter = FilterExpression.and(this.filterExpression, extraFilter);
        final Supplier<FilterExpression> baseSupplier = this.filterExpressionSupplier;
        Supplier<FilterExpression> mergedSupplier;
        if (baseSupplier == null) {
            mergedSupplier = extraSupplier;
        } else if (extraSupplier == null) {
            mergedSupplier = baseSupplier;
        } else {
            mergedSupplier = new Supplier<FilterExpression>() {
                @Override
                public FilterExpression get() {
                    return FilterExpression.and(baseSupplier.get(), extraSupplier.get());
                }
            };
        }
        return new VisionInspectTool(
                visionChatService,
                visionModel,
                mediaAssetStore,
                systemPrompt,
                temperature,
                name,
                description,
                resolvedStore,
                resolvedDataset,
                mergedFilter,
                mergedSupplier,
                assetAuthorizer);
    }

    public String getName() {
        return name;
    }

    public String getVisionModel() {
        return visionModel;
    }

    public MediaAssetStore getMediaAssetStore() {
        return mediaAssetStore;
    }

    /**
     * Fixed-schema tool definition with deterministic alphabetical property ordering for KV-cache stability.
     */
    public Tool tool() {
        Tool.Function fn = new Tool.Function();
        fn.setName(name);
        fn.setDescription(description);

        Tool.Function.Parameter param = new Tool.Function.Parameter();
        param.setType("object");
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();

        Tool.Function.Property assetIdProp = new Tool.Function.Property();
        assetIdProp.setType("string");
        assetIdProp.setDescription("The media asset ID from a [IMG:assetId] reference in retrieved context.");
        props.put("asset_id", assetIdProp);

        Tool.Function.Property questionProp = new Tool.Function.Property();
        questionProp.setType("string");
        questionProp.setDescription("The specific question to answer by visually inspecting the image.");
        props.put("question", questionProp);

        param.setProperties(props);
        param.setRequired(Arrays.asList("asset_id", "question"));
        fn.setParameters(param);
        return new Tool("function", fn);
    }

    public TraceableToolExecutor executor() {
        return new VisionInspectToolExecutor();
    }

    /**
     * Directly inspects a stored media asset and returns the structured trace containing
     * {@code assetId}, {@code question}, {@code answer}, and {@code mediaUrl}.
     */
    public VisionInspectTrace inspect(String assetId, String question) throws Exception {
        if (isBlank(assetId)) {
            throw new IllegalArgumentException("asset_id is required");
        }
        if (isBlank(question)) {
            throw new IllegalArgumentException("question is required");
        }
        String trimmedAssetId = assetId.trim();
        String trimmedQuestion = question.trim();

        MediaAsset asset = mediaAssetStore.load(trimmedAssetId);
        if (asset == null) {
            throw new IllegalArgumentException("Media asset not found: " + trimmedAssetId);
        }
        authorizeAssetOrThrow(asset, trimmedAssetId);
        String mediaUrl = mediaAssetStore.resolveUrl(trimmedAssetId);

        String imageInput = resolveImageInput(asset, mediaUrl);
        if (imageInput == null) {
            throw new IllegalStateException("Media asset has neither binary bytes nor a resolvable URL: " + trimmedAssetId);
        }

        String userPrompt = buildUserPrompt(trimmedQuestion, asset);
        List<ChatMessage> messages = new ArrayList<ChatMessage>(2);
        if (!isBlank(systemPrompt)) {
            messages.add(ChatMessage.withSystem(systemPrompt));
        }
        messages.add(ChatMessage.withUser(userPrompt, imageInput));

        ChatCompletion completion = ChatCompletion.builder()
                .model(visionModel)
                .temperature(temperature)
                .messages(messages)
                .build();

        ChatCompletionResponse response = visionChatService.chatCompletion(completion);
        String answer = extractResponseText(response);
        if (answer == null) {
            answer = "";
        }

        return VisionInspectTrace.builder()
                .assetId(trimmedAssetId)
                .question(trimmedQuestion)
                .answer(answer.trim())
                .mediaUrl(mediaUrl)
                .mimeType(asset.getMimeType())
                .build();
    }

    private void authorizeAssetOrThrow(MediaAsset asset, String assetId) throws Exception {
        if (assetAuthorizer != null && !assetAuthorizer.isAllowed(asset)) {
            throw new IllegalArgumentException("Access denied for media asset: " + assetId);
        }
        FilterExpression dynamicFilter = filterExpressionSupplier == null ? null : filterExpressionSupplier.get();
        FilterExpression effectiveFilter = FilterExpression.and(filterExpression, dynamicFilter);
        if (effectiveFilter == null) {
            return;
        }
        if (documentChunkStore == null || isBlank(dataset) || isBlank(asset.getDocumentId())) {
            throw new IllegalArgumentException("Access denied for media asset: " + assetId);
        }
        if (!isBlank(asset.getDataset()) && !dataset.equals(asset.getDataset().trim())) {
            throw new IllegalArgumentException("Access denied for media asset: " + assetId);
        }
        List<RagChunk> chunks = documentChunkStore.listByDocument(dataset, asset.getDocumentId().trim());
        if (chunks == null || chunks.isEmpty()) {
            throw new IllegalArgumentException("Access denied for media asset: " + assetId);
        }
        boolean sawExplicitRef = false;
        boolean matchedExplicitRef = false;
        boolean matchedAny = false;
        for (RagChunk chunk : chunks) {
            if (chunk == null) {
                continue;
            }
            boolean refsAsset = chunkReferencesAsset(chunk, assetId);
            if (refsAsset) {
                sawExplicitRef = true;
            }
            if (FilterEvaluator.matches(chunk.getMetadata(), effectiveFilter)) {
                matchedAny = true;
                if (refsAsset) {
                    matchedExplicitRef = true;
                }
            }
        }
        if (!(sawExplicitRef ? matchedExplicitRef : matchedAny)) {
            throw new IllegalArgumentException("Access denied for media asset: " + assetId);
        }
    }

    private static boolean chunkReferencesAsset(RagChunk chunk, String assetId) {
        if (chunk.getMediaRefs() == null || chunk.getMediaRefs().isEmpty()) {
            return false;
        }
        for (RagMediaRef ref : chunk.getMediaRefs()) {
            if (ref != null && !isBlank(ref.getAssetId()) && assetId.equals(ref.getAssetId().trim())) {
                return true;
            }
        }
        return false;
    }

    private static String buildUserPrompt(String question, MediaAsset asset) {
        if (asset == null || isBlank(asset.getCaption())) {
            return question;
        }
        return question + "\nImage caption hint: " + asset.getCaption().trim();
    }

    private static String resolveImageInput(MediaAsset asset, String resolvedUrl) {
        byte[] bytes = asset.getBytes();
        if (bytes != null && bytes.length > 0) {
            String mimeType = isBlank(asset.getMimeType()) ? "image/png" : asset.getMimeType().trim();
            return "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);
        }
        String originalRef = asset.getOriginalRef();
        if (isHttpOrDataUrl(originalRef)) {
            return originalRef.trim();
        }
        if (!isBlank(resolvedUrl)) {
            return resolvedUrl.trim();
        }
        return null;
    }

    private static boolean isHttpOrDataUrl(String value) {
        if (isBlank(value)) {
            return false;
        }
        String trimmed = value.trim();
        return trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("data:");
    }

    private static String extractResponseText(ChatCompletionResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return null;
        }
        Choice choice = response.getChoices().get(0);
        if (choice == null || choice.getMessage() == null || choice.getMessage().getContent() == null) {
            return null;
        }
        Content content = choice.getMessage().getContent();
        if (!isBlank(content.getText())) {
            return content.getText();
        }
        if (content.getMultiModals() != null) {
            StringBuilder sb = new StringBuilder();
            for (Content.MultiModal part : content.getMultiModals()) {
                if (part != null && !isBlank(part.getText())) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(part.getText().trim());
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private class VisionInspectToolExecutor implements TraceableToolExecutor {
        private final ThreadLocal<VisionInspectTrace> lastTrace = new ThreadLocal<VisionInspectTrace>();

        @Override
        public String execute(AgentToolCall call) throws Exception {
            String arguments = call == null ? null : call.getArguments();
            ObjectNode argsObj = isBlank(arguments) ? null : AgentJson.parseObjectStrictOrNull(arguments);
            String assetId = AgentJson.text(argsObj, "asset_id");
            String question = AgentJson.text(argsObj, "question");
            if (isBlank(assetId) || isBlank(question)) {
                lastTrace.remove();
                return "TOOL_ERROR: asset_id and question are required";
            }
            try {
                VisionInspectTrace trace = inspect(assetId, question);
                lastTrace.set(trace);
                return trace.getAnswer() == null ? "" : trace.getAnswer();
            } catch (IllegalArgumentException e) {
                lastTrace.remove();
                return "TOOL_ERROR: " + e.getMessage();
            }
        }

        @Override
        public Object lastTrace() {
            return lastTrace.get();
        }
    }

    @Data
    @lombok.Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class VisionInspectTrace {
        private String assetId;
        private String question;
        private String answer;
        private String mediaUrl;
        private String mimeType;
    }

    public static Builder builder(IChatService visionChatService) {
        return new Builder(visionChatService);
    }

    public static final class Builder {
        private final IChatService visionChatService;
        private String visionModel;
        private MediaAssetStore mediaAssetStore;
        private String systemPrompt = DEFAULT_SYSTEM_PROMPT;
        private Float temperature = Float.valueOf(0.1f);
        private String name = DEFAULT_TOOL_NAME;
        private String description = DEFAULT_DESCRIPTION;
        private DocumentChunkStore documentChunkStore;
        private String dataset;
        private FilterExpression filterExpression;
        private Supplier<FilterExpression> filterExpressionSupplier;
        private AssetAuthorizer assetAuthorizer;

        public Builder(IChatService visionChatService) {
            this.visionChatService = visionChatService;
        }

        public Builder visionModel(String visionModel) {
            this.visionModel = visionModel;
            return this;
        }

        public Builder mediaAssetStore(MediaAssetStore mediaAssetStore) {
            this.mediaAssetStore = mediaAssetStore;
            return this;
        }

        public Builder systemPrompt(String systemPrompt) {
            this.systemPrompt = systemPrompt;
            return this;
        }

        public Builder temperature(Float temperature) {
            this.temperature = temperature;
            return this;
        }

        public Builder name(String name) {
            this.name = name;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder documentChunkStore(DocumentChunkStore documentChunkStore) {
            this.documentChunkStore = documentChunkStore;
            return this;
        }

        public Builder dataset(String dataset) {
            this.dataset = dataset;
            return this;
        }

        public Builder filterExpression(FilterExpression filterExpression) {
            this.filterExpression = filterExpression;
            return this;
        }

        public Builder filterExpressionSupplier(Supplier<FilterExpression> filterExpressionSupplier) {
            this.filterExpressionSupplier = filterExpressionSupplier;
            return this;
        }

        public Builder assetAuthorizer(AssetAuthorizer assetAuthorizer) {
            this.assetAuthorizer = assetAuthorizer;
            return this;
        }

        public VisionInspectTool build() {
            return new VisionInspectTool(
                    visionChatService,
                    visionModel,
                    mediaAssetStore,
                    systemPrompt,
                    temperature,
                    name,
                    description,
                    documentChunkStore,
                    dataset,
                    filterExpression,
                    filterExpressionSupplier,
                    assetAuthorizer);
        }
    }
}
