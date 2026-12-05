package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.exception.AiAuthException;
import io.github.lnyocly.ai4j.exception.AiClientException;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Content;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.service.IChatService;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resilient VLM-based {@link LoadedDocumentProcessor} that persists extracted {@link MediaAsset}s
 * via an optional {@link MediaAssetStore}, generates structured visual descriptions concurrently
 * with bounded parallelism and exponential-backoff retries, injects descriptions alongside original
 * Markdown image links (preserving the original links intact), and degrades gracefully per image
 * on VLM failure without failing the document.
 */
public class VisionDescriptionDocumentProcessor implements LoadedDocumentProcessor {

    public static final String WARNINGS_METADATA_KEY = "ingestionWarnings";
    public static final String VISION_DURATION_MS_KEY = "visionDurationMs";
    public static final int DEFAULT_MAX_CONCURRENCY = 4;
    public static final int DEFAULT_MAX_RETRY_ATTEMPTS = 3;
    public static final long DEFAULT_RETRY_BACKOFF_MS = 250L;

    public static final String DEFAULT_PROMPT =
            "请用简洁、结构化的中文描述这张文档图片的核心信息，以便用于知识库检索。"
                    + "如果是流程图/架构图，请列出关键节点与流向；如果是图表/表格，请提取关键指标与数值；"
                    + "如果是产品或界面截图，请提取可见的型号、参数和文字标注。不要编造图片中不存在的内容。";

    private static final String DOCLING_IMAGE_PLACEHOLDER = "<!-- image -->";

    private final IChatService chatService;
    private final String model;
    private final MediaAssetStore mediaAssetStore;
    private final int maxConcurrency;
    private final int maxRetryAttempts;
    private final long retryBackoffMs;
    private final String prompt;

    public VisionDescriptionDocumentProcessor(IChatService chatService, String model) {
        this(chatService, model, null, DEFAULT_MAX_CONCURRENCY, DEFAULT_MAX_RETRY_ATTEMPTS, DEFAULT_RETRY_BACKOFF_MS, DEFAULT_PROMPT);
    }

    public VisionDescriptionDocumentProcessor(IChatService chatService, String model, MediaAssetStore mediaAssetStore) {
        this(chatService, model, mediaAssetStore, DEFAULT_MAX_CONCURRENCY, DEFAULT_MAX_RETRY_ATTEMPTS, DEFAULT_RETRY_BACKOFF_MS, DEFAULT_PROMPT);
    }

    public VisionDescriptionDocumentProcessor(IChatService chatService,
                                              String model,
                                              MediaAssetStore mediaAssetStore,
                                              int maxConcurrency,
                                              int maxRetryAttempts,
                                              long retryBackoffMs) {
        this(chatService, model, mediaAssetStore, maxConcurrency, maxRetryAttempts, retryBackoffMs, DEFAULT_PROMPT);
    }

    public VisionDescriptionDocumentProcessor(IChatService chatService,
                                              String model,
                                              MediaAssetStore mediaAssetStore,
                                              int maxConcurrency,
                                              int maxRetryAttempts,
                                              long retryBackoffMs,
                                              String prompt) {
        if (chatService == null) {
            throw new IllegalArgumentException("chatService is required");
        }
        if (isBlank(model)) {
            throw new IllegalArgumentException("model is required");
        }
        this.chatService = chatService;
        this.model = model.trim();
        this.mediaAssetStore = mediaAssetStore;
        this.maxConcurrency = Math.max(1, maxConcurrency);
        this.maxRetryAttempts = Math.max(1, maxRetryAttempts);
        this.retryBackoffMs = Math.max(0L, retryBackoffMs);
        this.prompt = isBlank(prompt) ? DEFAULT_PROMPT : prompt.trim();
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public LoadedDocument process(IngestionSource source, LoadedDocument document) throws Exception {
        if (document == null || document.getAssets() == null || document.getAssets().isEmpty()) {
            return document;
        }
        long startNanos = System.nanoTime();
        String documentIdHint = resolveDocumentIdHint(source, document);

        List<MediaAsset> sourceAssets = document.getAssets();
        int poolSize = Math.max(1, Math.min(maxConcurrency, sourceAssets.size()));
        final AtomicInteger threadCounter = new AtomicInteger(1);
        ExecutorService executor = Executors.newFixedThreadPool(poolSize, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread thread = new Thread(r, "ai4j-rag-vision-" + threadCounter.getAndIncrement());
                thread.setDaemon(true);
                return thread;
            }
        });

        List<AssetOutcome> outcomes = new ArrayList<AssetOutcome>(sourceAssets.size());
        try {
            List<Future<AssetOutcome>> futures = new ArrayList<Future<AssetOutcome>>(sourceAssets.size());
            for (final MediaAsset rawAsset : sourceAssets) {
                futures.add(executor.submit(new Callable<AssetOutcome>() {
                    @Override
                    public AssetOutcome call() {
                        return processSingleAsset(rawAsset, documentIdHint);
                    }
                }));
            }
            for (Future<AssetOutcome> future : futures) {
                try {
                    outcomes.add(future.get());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw ie;
                } catch (ExecutionException ee) {
                    Throwable cause = ee.getCause();
                    String msg = cause == null ? ee.getMessage() : cause.getMessage();
                    outcomes.add(new AssetOutcome(null, null, "Vision worker execution failed: " + msg));
                }
            }
        } finally {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(5L, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException ie) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        List<MediaAsset> updatedAssets = new ArrayList<MediaAsset>(outcomes.size());
        List<RagMediaRef> mediaRefs = new ArrayList<RagMediaRef>(outcomes.size());
        List<String> warnings = extractExistingWarnings(document.getMetadata());
        String markdown = document.getContent() == null ? "" : document.getContent();

        for (AssetOutcome outcome : outcomes) {
            if (outcome == null) {
                continue;
            }
            if (outcome.warning != null) {
                warnings.add(outcome.warning);
            }
            if (outcome.asset != null) {
                updatedAssets.add(outcome.asset);
            }
            if (outcome.mediaRef != null) {
                mediaRefs.add(outcome.mediaRef);
                if (!isBlank(outcome.mediaRef.getVisualDescription())) {
                    markdown = injectVisualDescription(markdown, outcome.asset, outcome.mediaRef);
                }
            }
        }

        long visionDurationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (document.getMetadata() != null) {
            metadata.putAll(document.getMetadata());
        }
        if (!mediaRefs.isEmpty()) {
            metadata.put(RagMetadataKeys.MEDIA_REFS, mediaRefs);
        }
        metadata.put(VISION_DURATION_MS_KEY, Long.valueOf(visionDurationMs));
        if (!warnings.isEmpty()) {
            metadata.put(WARNINGS_METADATA_KEY, warnings);
        }

        return document.toBuilder()
                .content(markdown)
                .assets(updatedAssets)
                .metadata(metadata)
                .build();
    }

    private AssetOutcome processSingleAsset(MediaAsset rawAsset, String documentIdHint) {
        if (rawAsset == null) {
            return null;
        }
        String assetId = isBlank(rawAsset.getAssetId()) ? UUID.randomUUID().toString() : rawAsset.getAssetId().trim();
        String docId = isBlank(rawAsset.getDocumentId()) ? documentIdHint : rawAsset.getDocumentId().trim();
        MediaAsset prepared = rawAsset.toBuilder()
                .assetId(assetId)
                .documentId(docId)
                .kind(isBlank(rawAsset.getKind()) ? "image" : rawAsset.getKind())
                .build();

        String visualDescription = prepared.getVisualDescription();
        String warning = null;
        if (isBlank(visualDescription)) {
            try {
                visualDescription = describeWithRetry(prepared);
            } catch (Exception failure) {
                String label = firstNonBlank(prepared.getOriginalRef(), prepared.getFileName(), assetId);
                warning = "VLM image description degraded for asset '" + label + "' (" + assetId + "): "
                        + (failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage());
                visualDescription = null;
            }
        }

        MediaAsset finalAsset = isBlank(visualDescription)
                ? prepared
                : prepared.toBuilder().visualDescription(visualDescription.trim()).build();

        RagMediaRef mediaRef;
        if (mediaAssetStore != null) {
            try {
                mediaRef = mediaAssetStore.save(finalAsset);
            } catch (Exception storeFailure) {
                String storeWarn = "Failed to persist media asset '" + assetId + "': " + storeFailure.getMessage();
                warning = warning == null ? storeWarn : (warning + "; " + storeWarn);
                mediaRef = toFallbackMediaRef(finalAsset, mediaAssetStore.resolveUrl(assetId));
            }
        } else {
            mediaRef = toFallbackMediaRef(finalAsset, finalAsset.getOriginalRef());
        }
        return new AssetOutcome(finalAsset, mediaRef, warning);
    }

    private String describeWithRetry(MediaAsset asset) throws Exception {
        String imageInput = buildVisionImageInput(asset);
        if (imageInput == null) {
            throw new IllegalStateException("MediaAsset has no binary bytes available for vision description");
        }
        String effectivePrompt = buildPromptForAsset(asset);
        Exception lastFailure = null;
        for (int attempt = 1; attempt <= maxRetryAttempts; attempt++) {
            try {
                ChatCompletion completion = ChatCompletion.builder()
                        .model(model)
                        .temperature(Float.valueOf(0.2f))
                        .message(ChatMessage.withUser(effectivePrompt, imageInput))
                        .build();
                ChatCompletionResponse response = chatService.chatCompletion(completion);
                String text = extractResponseText(response);
                if (isBlank(text)) {
                    throw new IllegalStateException("VLM returned empty image description");
                }
                return text.trim();
            } catch (Exception e) {
                lastFailure = e;
                if (isNonRetryable(e) || attempt >= maxRetryAttempts) {
                    throw e;
                }
                sleepBackoff(attempt);
            }
        }
        throw lastFailure == null ? new IllegalStateException("VLM image description failed") : lastFailure;
    }

    private String buildPromptForAsset(MediaAsset asset) {
        if (isBlank(asset.getCaption())) {
            return prompt;
        }
        return prompt + "\n原图图注参考：" + asset.getCaption().trim();
    }

    private static String buildVisionImageInput(MediaAsset asset) {
        byte[] bytes = asset.getBytes();
        if (bytes != null && bytes.length > 0) {
            String mimeType = isBlank(asset.getMimeType()) ? "image/png" : asset.getMimeType().trim();
            return "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);
        }
        String originalRef = asset.getOriginalRef();
        if (!isBlank(originalRef) && (originalRef.startsWith("http://") || originalRef.startsWith("https://"))) {
            return originalRef.trim();
        }
        return null;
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

    static String injectVisualDescription(String markdown, MediaAsset asset, RagMediaRef mediaRef) {
        if (mediaRef == null || isBlank(mediaRef.getVisualDescription())) {
            return markdown;
        }
        String cleanedDesc = mediaRef.getVisualDescription().replace("\r\n", "\n").replace('\r', '\n').trim();
        String captionPart = isBlank(mediaRef.getCaption()) ? "" : " - " + mediaRef.getCaption().trim();
        String annotation = "\n> [图片解析" + captionPart + " | assetId=" + mediaRef.getAssetId() + "]: "
                + cleanedDesc.replace("\n", "\n> ");

        String originalRef = asset == null ? null : asset.getOriginalRef();
        if (!isBlank(originalRef)) {
            Pattern linkPattern = Pattern.compile("!\\[([^\\]]*)\\]\\(\\s*" + Pattern.quote(originalRef.trim()) + "\\s*\\)");
            Matcher matcher = linkPattern.matcher(markdown);
            if (matcher.find()) {
                StringBuffer sb = new StringBuffer();
                matcher.appendReplacement(sb, Matcher.quoteReplacement(matcher.group(0) + annotation));
                matcher.appendTail(sb);
                return sb.toString();
            }
        }

        if (markdown.contains(DOCLING_IMAGE_PLACEHOLDER)) {
            String alt = isBlank(mediaRef.getCaption()) ? "" : mediaRef.getCaption().trim();
            String refTarget = firstNonBlank(mediaRef.getUrl(), originalRef, mediaRef.getAssetId());
            String replacement = "![" + alt + "](" + refTarget + ")" + annotation;
            int idx = markdown.indexOf(DOCLING_IMAGE_PLACEHOLDER);
            return markdown.substring(0, idx) + replacement + markdown.substring(idx + DOCLING_IMAGE_PLACEHOLDER.length());
        }

        String alt = isBlank(mediaRef.getCaption()) ? "" : mediaRef.getCaption().trim();
        String refTarget = firstNonBlank(originalRef, mediaRef.getUrl(), mediaRef.getAssetId());
        String prefix = markdown.isEmpty() ? "" : (markdown.endsWith("\n") ? "\n" : "\n\n");
        return markdown + prefix + "![" + alt + "](" + refTarget + ")" + annotation;
    }

    private void sleepBackoff(int attempt) throws InterruptedException {
        if (retryBackoffMs <= 0L) {
            return;
        }
        long shift = Math.min(attempt - 1, 6);
        long delay = retryBackoffMs * (1L << shift);
        Thread.sleep(delay);
    }

    private static boolean isNonRetryable(Exception e) {
        return e instanceof IllegalArgumentException
                || e instanceof AiAuthException
                || e instanceof AiClientException;
    }

    private static RagMediaRef toFallbackMediaRef(MediaAsset asset, String url) {
        return RagMediaRef.builder()
                .assetId(asset.getAssetId())
                .kind(isBlank(asset.getKind()) ? "image" : asset.getKind())
                .url(url)
                .mimeType(asset.getMimeType())
                .caption(asset.getCaption())
                .visualDescription(asset.getVisualDescription())
                .pageNumber(asset.getPageNumber())
                .bbox(asset.getBbox())
                .build();
    }

    private static String resolveDocumentIdHint(IngestionSource source, LoadedDocument document) {
        if (document != null && document.getMetadata() != null) {
            String id = stringValue(document.getMetadata().get(RagMetadataKeys.DOCUMENT_ID));
            if (id != null) {
                return id;
            }
        }
        if (source != null && source.getMetadata() != null) {
            String id = stringValue(source.getMetadata().get(RagMetadataKeys.DOCUMENT_ID));
            if (id != null) {
                return id;
            }
        }
        return null;
    }

    private static List<String> extractExistingWarnings(Map<String, Object> metadata) {
        List<String> warnings = new ArrayList<String>();
        if (metadata == null) {
            return warnings;
        }
        Object existing = metadata.get(WARNINGS_METADATA_KEY);
        if (existing instanceof Collection) {
            for (Object item : (Collection<?>) existing) {
                if (item != null && !String.valueOf(item).trim().isEmpty()) {
                    warnings.add(String.valueOf(item).trim());
                }
            }
        }
        return warnings;
    }

    private static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class AssetOutcome {
        final MediaAsset asset;
        final RagMediaRef mediaRef;
        final String warning;

        AssetOutcome(MediaAsset asset, RagMediaRef mediaRef, String warning) {
            this.asset = asset;
            this.mediaRef = mediaRef;
            this.warning = warning;
        }
    }

    public static final class Builder {
        private IChatService chatService;
        private String model;
        private MediaAssetStore mediaAssetStore;
        private int maxConcurrency = DEFAULT_MAX_CONCURRENCY;
        private int maxRetryAttempts = DEFAULT_MAX_RETRY_ATTEMPTS;
        private long retryBackoffMs = DEFAULT_RETRY_BACKOFF_MS;
        private String prompt = DEFAULT_PROMPT;

        public Builder chatService(IChatService chatService) {
            this.chatService = chatService;
            return this;
        }

        public Builder model(String model) {
            this.model = model;
            return this;
        }

        public Builder mediaAssetStore(MediaAssetStore mediaAssetStore) {
            this.mediaAssetStore = mediaAssetStore;
            return this;
        }

        public Builder maxConcurrency(int maxConcurrency) {
            this.maxConcurrency = maxConcurrency;
            return this;
        }

        public Builder maxRetryAttempts(int maxRetryAttempts) {
            this.maxRetryAttempts = maxRetryAttempts;
            return this;
        }

        public Builder retryBackoffMs(long retryBackoffMs) {
            this.retryBackoffMs = retryBackoffMs;
            return this;
        }

        public Builder prompt(String prompt) {
            this.prompt = prompt;
            return this;
        }

        public VisionDescriptionDocumentProcessor build() {
            return new VisionDescriptionDocumentProcessor(
                    chatService, model, mediaAssetStore, maxConcurrency, maxRetryAttempts, retryBackoffMs, prompt);
        }
    }
}
