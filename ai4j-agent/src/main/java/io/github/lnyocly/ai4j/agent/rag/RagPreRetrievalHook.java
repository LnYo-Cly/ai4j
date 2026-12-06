package io.github.lnyocly.ai4j.agent.rag;

import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.interceptor.PromptDecision;
import io.github.lnyocly.ai4j.agent.interceptor.PromptInterceptor;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.util.AgentInputItem;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Append-only KV-Cache-Safe pre-retrieval helper for low-latency deterministic QA.
 *
 * <p>Runs {@link RagService#search(RagQuery)} and appends a grounded context block to the
 * <strong>latest user message</strong> — NEVER mutating the static System Prompt prefix —
 * while returning both the enriched user prompt and the full side-channel {@link RagResult}
 * (citations, bboxes, mediaRefs, trace).</p>
 *
 * <p>Can be used standalone via {@link #enrich(String)} / {@link #enrichPrompt(AgentPrompt)} or
 * registered directly as a {@link PromptInterceptor} on {@code Agents.react().promptInterceptor(hook)}.</p>
 */
public class RagPreRetrievalHook implements PromptInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RagPreRetrievalHook.class);
    public static final String DEFAULT_CONTEXT_OPEN_TAG = "<retrieved_context>";
    public static final String DEFAULT_CONTEXT_CLOSE_TAG = "</retrieved_context>";

    private final RagService ragService;
    private final String dataset;
    private final String embeddingModel;
    private final int topK;
    private final Map<String, Object> filter;
    private final FilterExpression filterExpression;
    private final Supplier<FilterExpression> filterExpressionSupplier;
    private final Function<AgentContext, FilterExpression> contextFilterResolver;
    private final Float minRerankScore;
    private final Float confidenceThreshold;
    private final List<String> entityHints;
    private final String contextOpenTag;
    private final String contextCloseTag;
    private final ThreadLocal<RagResult> lastResult = new ThreadLocal<RagResult>();

    private RagPreRetrievalHook(Builder builder) {
        if (builder.ragService == null) {
            throw new IllegalArgumentException("ragService is required");
        }
        if (isBlank(builder.dataset)) {
            throw new IllegalArgumentException("dataset is required");
        }
        this.ragService = builder.ragService;
        this.dataset = builder.dataset.trim();
        this.embeddingModel = isBlank(builder.embeddingModel) ? null : builder.embeddingModel.trim();
        this.topK = builder.topK <= 0 ? 5 : builder.topK;
        this.filter = builder.filter == null || builder.filter.isEmpty()
                ? null
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(builder.filter));
        this.filterExpression = builder.filterExpression;
        this.filterExpressionSupplier = builder.filterExpressionSupplier;
        this.contextFilterResolver = builder.contextFilterResolver;
        this.minRerankScore = builder.minRerankScore;
        this.confidenceThreshold = builder.confidenceThreshold;
        this.entityHints = builder.entityHints == null || builder.entityHints.isEmpty()
                ? null
                : Collections.unmodifiableList(new ArrayList<String>(builder.entityHints));
        this.contextOpenTag = isBlank(builder.contextOpenTag) ? DEFAULT_CONTEXT_OPEN_TAG : builder.contextOpenTag;
        this.contextCloseTag = isBlank(builder.contextCloseTag) ? DEFAULT_CONTEXT_CLOSE_TAG : builder.contextCloseTag;
    }

    /**
     * Runs retrieval for {@code userMessage} and returns both the append-only enriched user message
     * and the full side-channel {@link RagResult}.
     */
    public PreRetrievalResult enrich(String userMessage) throws Exception {
        return enrich(userMessage, null);
    }

    /**
     * Runs retrieval for {@code userMessage} with an optional per-request {@link FilterExpression}
     * intersected (AND) with any fixed server-side filter and dynamic supplier bound on this hook.
     */
    public PreRetrievalResult enrich(String userMessage, FilterExpression requestFilter) throws Exception {
        if (isBlank(userMessage)) {
            lastResult.remove();
            return PreRetrievalResult.builder()
                    .originalUserMessage(userMessage == null ? "" : userMessage)
                    .enrichedUserMessage(userMessage == null ? "" : userMessage)
                    .formattedContext("")
                    .ragResult(null)
                    .build();
        }

        FilterExpression dynamicFilter = this.filterExpressionSupplier == null
                ? null
                : this.filterExpressionSupplier.get();
        FilterExpression combinedExpr = FilterExpression.and(
                this.filterExpression, dynamicFilter, requestFilter);
        RagQuery query = RagQuery.builder()
                .query(userMessage.trim())
                .dataset(dataset)
                .embeddingModel(embeddingModel)
                .topK(Integer.valueOf(topK))
                .filter(filter == null ? null : new HashMap<String, Object>(filter))
                .filterExpression(combinedExpr)
                .minRerankScore(minRerankScore)
                .confidenceThreshold(confidenceThreshold)
                .entityHints(entityHints == null ? null : new ArrayList<String>(entityHints))
                .build();

        RagResult ragResult = ragService.search(query);
        lastResult.set(ragResult);

        String formatted = RagTool.formatLlmContext(ragResult);
        String enriched = appendContextBlock(userMessage, formatted);
        return PreRetrievalResult.builder()
                .originalUserMessage(userMessage)
                .enrichedUserMessage(enriched)
                .formattedContext(formatted)
                .ragResult(ragResult)
                .build();
    }

    /**
     * Enriches an {@link AgentPrompt} in append-only KV-cache-safe style: leaves
     * {@code systemPrompt} and {@code instructions} byte-identical and appends retrieved
     * context only to the latest user message item.
     */
    public EnrichedPromptResult enrichPrompt(AgentPrompt prompt) throws Exception {
        return enrichPrompt(prompt, null);
    }

    public EnrichedPromptResult enrichPrompt(AgentPrompt prompt, FilterExpression requestFilter) throws Exception {
        if (prompt == null) {
            throw new IllegalArgumentException("prompt is required");
        }
        List<Object> originalItems = prompt.getItems() == null
                ? Collections.<Object>emptyList()
                : prompt.getItems();
        int latestUserIndex = findLatestUserItemIndex(originalItems);
        String userQuery = latestUserIndex >= 0 ? extractItemText(originalItems.get(latestUserIndex)) : null;
        PreRetrievalResult pre = enrich(userQuery, requestFilter);

        if (latestUserIndex < 0 || pre.getEnrichedUserMessage().equals(pre.getOriginalUserMessage())) {
            return EnrichedPromptResult.builder()
                    .prompt(prompt)
                    .preRetrievalResult(pre)
                    .build();
        }

        List<Object> updatedItems = new ArrayList<Object>(originalItems);
        updatedItems.set(latestUserIndex, enrichUserItemPreservingMultimodal(originalItems.get(latestUserIndex), pre));
        AgentPrompt enrichedPrompt = prompt.toBuilder()
                .items(updatedItems)
                .build();
        return EnrichedPromptResult.builder()
                .prompt(enrichedPrompt)
                .preRetrievalResult(pre)
                .build();
    }

    /**
     * {@link PromptInterceptor} hook: runs append-only pre-retrieval on the user's input without
     * ever altering the Agent's System Prompt. Side-channel {@link RagResult} is exposed via
     * {@link #lastResult()} on the calling thread.
     */
    @Override
    public PromptDecision beforePrompt(String input, AgentContext context) {
        if (isBlank(input)) {
            lastResult.remove();
            return PromptDecision.allow();
        }
        try {
            FilterExpression resolvedContextFilter = this.contextFilterResolver == null
                    ? null
                    : this.contextFilterResolver.apply(context);
            PreRetrievalResult result = enrich(input, resolvedContextFilter);
            if (result.getEnrichedUserMessage() == null || result.getEnrichedUserMessage().equals(input)) {
                return PromptDecision.allow();
            }
            return PromptDecision.modify(result.getEnrichedUserMessage());
        } catch (Exception e) {
            log.warn("Pre-retrieval failed for dataset '{}'; continuing with unmodified prompt: {}",
                    dataset, e.getMessage(), e);
            lastResult.remove();
            return PromptDecision.allow();
        }
    }

    private Object enrichUserItemPreservingMultimodal(Object originalUserItem, PreRetrievalResult pre) {
        if (!(originalUserItem instanceof Map)) {
            return AgentInputItem.userMessage(pre.getEnrichedUserMessage());
        }
        Map<Object, Object> copiedItem = new LinkedHashMap<Object, Object>((Map<?, ?>) originalUserItem);
        Object content = copiedItem.get("content");
        if (content instanceof List) {
            List<Object> copiedParts = new ArrayList<Object>((List<?>) content);
            String contextBlock = formatContextBlock(pre.getFormattedContext());
            if (!isBlank(contextBlock)) {
                copiedParts.add(AgentInputItem.inputText(contextBlock));
            }
            copiedItem.put("content", copiedParts);
            return copiedItem;
        }
        if (content instanceof String) {
            copiedItem.put("content", pre.getEnrichedUserMessage());
            return copiedItem;
        }
        return AgentInputItem.userMessage(pre.getEnrichedUserMessage());
    }

    private String formatContextBlock(String formattedContext) {
        if (isBlank(formattedContext)) {
            return "";
        }
        return contextOpenTag + "\n" + formattedContext + "\n" + contextCloseTag;
    }

    /** Side-channel full {@link RagResult} from the most recent enrichment on this thread. */
    public RagResult lastResult() {
        return lastResult.get();
    }

    public void clearLastResult() {
        lastResult.remove();
    }

    private String appendContextBlock(String userMessage, String formattedContext) {
        if (isBlank(formattedContext)) {
            return userMessage;
        }
        StringBuilder sb = new StringBuilder(userMessage);
        if (!userMessage.endsWith("\n")) {
            sb.append('\n');
        }
        sb.append('\n')
                .append(contextOpenTag).append('\n')
                .append(formattedContext).append('\n')
                .append(contextCloseTag);
        return sb.toString();
    }

    private static int findLatestUserItemIndex(List<Object> items) {
        for (int i = items.size() - 1; i >= 0; i--) {
            Object item = items.get(i);
            if (item instanceof Map) {
                Object role = ((Map<?, ?>) item).get("role");
                if ("user".equals(role)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String extractItemText(Object item) {
        if (item == null) {
            return null;
        }
        if (item instanceof String) {
            return (String) item;
        }
        if (item instanceof Map) {
            Object content = ((Map<?, ?>) item).get("content");
            if (content instanceof String) {
                return (String) content;
            }
            if (content instanceof List) {
                StringBuilder sb = new StringBuilder();
                for (Object part : (List<?>) content) {
                    if (part instanceof Map) {
                        Object text = ((Map<?, ?>) part).get("text");
                        if (text != null) {
                            if (sb.length() > 0) {
                                sb.append('\n');
                            }
                            sb.append(text);
                        }
                    } else if (part instanceof String) {
                        if (sb.length() > 0) {
                            sb.append('\n');
                        }
                        sb.append(part);
                    }
                }
                return sb.toString();
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    @Data
    @lombok.Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PreRetrievalResult {
        private String originalUserMessage;
        private String enrichedUserMessage;
        private String formattedContext;
        private RagResult ragResult;
    }

    @Data
    @lombok.Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EnrichedPromptResult {
        private AgentPrompt prompt;
        private PreRetrievalResult preRetrievalResult;
    }

    public static Builder builder(RagService ragService) {
        return new Builder(ragService);
    }

    public static final class Builder {
        private final RagService ragService;
        private String dataset;
        private String embeddingModel;
        private int topK = 5;
        private Map<String, Object> filter;
        private FilterExpression filterExpression;
        private Supplier<FilterExpression> filterExpressionSupplier;
        private Function<AgentContext, FilterExpression> contextFilterResolver;
        private Float minRerankScore;
        private Float confidenceThreshold;
        private List<String> entityHints;
        private String contextOpenTag = DEFAULT_CONTEXT_OPEN_TAG;
        private String contextCloseTag = DEFAULT_CONTEXT_CLOSE_TAG;

        public Builder(RagService ragService) {
            this.ragService = ragService;
        }

        public Builder dataset(String dataset) {
            this.dataset = dataset;
            return this;
        }

        public Builder embeddingModel(String embeddingModel) {
            this.embeddingModel = embeddingModel;
            return this;
        }

        public Builder topK(int topK) {
            this.topK = topK;
            return this;
        }

        public Builder filter(Map<String, Object> filter) {
            this.filter = filter;
            return this;
        }

        public Builder filterExpression(FilterExpression filterExpression) {
            this.filterExpression = filterExpression;
            return this;
        }

        /**
         * Bind a dynamic per-request server-side ACL/metadata filter supplier (e.g. reading from
         * {@link ThreadLocal} or security context). Intersected via logical {@code AND} with any
         * static {@link #filterExpression(FilterExpression)} and per-request filter.
         */
        public Builder filterExpressionSupplier(Supplier<FilterExpression> filterExpressionSupplier) {
            this.filterExpressionSupplier = filterExpressionSupplier;
            return this;
        }

        /**
         * Bind a context-driven per-request ACL/metadata filter resolver invoked by
         * {@link #beforePrompt(String, AgentContext)} to derive a {@link FilterExpression} from the
         * active {@link AgentContext} (e.g. {@code context.getUser()} or {@code context.getSessionId()}).
         */
        public Builder contextFilterResolver(Function<AgentContext, FilterExpression> contextFilterResolver) {
            this.contextFilterResolver = contextFilterResolver;
            return this;
        }

        public Builder minRerankScore(Float minRerankScore) {
            this.minRerankScore = minRerankScore;
            return this;
        }

        public Builder confidenceThreshold(Float confidenceThreshold) {
            this.confidenceThreshold = confidenceThreshold;
            return this;
        }

        public Builder entityHints(List<String> entityHints) {
            this.entityHints = entityHints;
            return this;
        }

        public Builder contextTags(String openTag, String closeTag) {
            this.contextOpenTag = openTag;
            this.contextCloseTag = closeTag;
            return this;
        }

        public RagPreRetrievalHook build() {
            return new RagPreRetrievalHook(this);
        }
    }
}
