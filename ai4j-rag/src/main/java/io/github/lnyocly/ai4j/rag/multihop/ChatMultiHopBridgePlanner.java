package io.github.lnyocly.ai4j.rag.multihop;

import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.chat.enums.ChatMessageType;
import io.github.lnyocly.ai4j.service.IChatService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;

/**
 * {@link MultiHopBridgePlanner} backed by {@link IChatService} (aligned with {@code RagPipeline}
 * and Spring Boot auto-configuration).
 */
public class ChatMultiHopBridgePlanner implements MultiHopBridgePlanner {

    private static final Logger log = LoggerFactory.getLogger(ChatMultiHopBridgePlanner.class);

    private final IChatService chatService;
    private final String model;
    private final float temperature;
    private final int maxTokens;
    private final int maxEvidenceHits;
    private final int maxSnippetChars;

    public ChatMultiHopBridgePlanner(IChatService chatService, String model) {
        this(builder().chatService(chatService).model(model));
    }

    private ChatMultiHopBridgePlanner(Builder builder) {
        if (builder.chatService == null) {
            throw new IllegalArgumentException("chatService must not be null");
        }
        if (builder.model == null || builder.model.trim().isEmpty()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        this.chatService = builder.chatService;
        this.model = builder.model.trim();
        this.temperature = builder.temperature;
        this.maxTokens = Math.max(64, builder.maxTokens);
        this.maxEvidenceHits = Math.max(1, builder.maxEvidenceHits);
        this.maxSnippetChars = Math.max(80, builder.maxSnippetChars);
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public MultiHopDecision planNextHop(MultiHopPlanRequest request) {
        if (request == null || request.getOriginalQuery() == null || request.getOriginalQuery().trim().isEmpty()) {
            return MultiHopDecision.sufficient("blank_query");
        }
        try {
            ChatMessage sys = new ChatMessage(ChatMessageType.SYSTEM,
                    MultiHopBridgePromptSupport.systemPrompt());
            ChatMessage usr = new ChatMessage(ChatMessageType.USER,
                    MultiHopBridgePromptSupport.userPrompt(request, maxEvidenceHits, maxSnippetChars));
            ChatCompletion completion = ChatCompletion.builder()
                    .model(model)
                    .messages(Arrays.asList(sys, usr))
                    .temperature(Float.valueOf(temperature))
                    .maxTokens(Integer.valueOf(maxTokens))
                    .stream(Boolean.FALSE)
                    .build();

            ChatCompletionResponse response = chatService.chatCompletion(completion);
            String raw = extractText(response);
            return MultiHopBridgePromptSupport.parseDecision(
                    raw,
                    request.getExecutedQueries(),
                    request.getMaxFollowUpQueries());
        } catch (Exception e) {
            log.debug("ChatMultiHopBridgePlanner failed; early-stopping gracefully", e);
            String msg = e.getMessage();
            return MultiHopDecision.sufficient(msg == null || msg.trim().isEmpty()
                    ? "planner_error"
                    : "planner_error: " + msg.trim());
        }
    }

    private static String extractText(ChatCompletionResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return null;
        }
        Choice first = response.getChoices().get(0);
        if (first == null || first.getMessage() == null || first.getMessage().getContent() == null) {
            return null;
        }
        return first.getMessage().getContent().getText();
    }

    public static final class Builder {
        private IChatService chatService;
        private String model;
        private float temperature = 0.0f;
        private int maxTokens = 512;
        private int maxEvidenceHits = MultiHopBridgePromptSupport.DEFAULT_MAX_EVIDENCE_HITS;
        private int maxSnippetChars = MultiHopBridgePromptSupport.DEFAULT_MAX_SNIPPET_CHARS;

        private Builder() {
        }

        public Builder chatService(IChatService chatService) {
            this.chatService = chatService;
            return this;
        }

        public Builder model(String model) {
            this.model = model;
            return this;
        }

        public Builder temperature(float temperature) {
            this.temperature = temperature;
            return this;
        }

        public Builder maxTokens(int maxTokens) {
            this.maxTokens = maxTokens;
            return this;
        }

        public Builder maxEvidenceHits(int maxEvidenceHits) {
            this.maxEvidenceHits = maxEvidenceHits;
            return this;
        }

        public Builder maxSnippetChars(int maxSnippetChars) {
            this.maxSnippetChars = maxSnippetChars;
            return this;
        }

        public ChatMultiHopBridgePlanner build() {
            return new ChatMultiHopBridgePlanner(this);
        }
    }
}
