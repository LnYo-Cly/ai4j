package io.github.lnyocly.ai4j.rag.multihop;

import io.github.lnyocly.ai4j.client.ModelClient;
import io.github.lnyocly.ai4j.model.Message;
import io.github.lnyocly.ai4j.model.MessageRole;
import io.github.lnyocly.ai4j.model.ModelItem;
import io.github.lnyocly.ai4j.model.ModelRequest;
import io.github.lnyocly.ai4j.model.ModelResult;
import io.github.lnyocly.ai4j.model.Protocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;

/**
 * {@link MultiHopBridgePlanner} backed by the next-generation {@link ModelClient}.
 */
public class ModelClientMultiHopBridgePlanner implements MultiHopBridgePlanner {

    private static final Logger log = LoggerFactory.getLogger(ModelClientMultiHopBridgePlanner.class);

    private final ModelClient modelClient;
    private final String model;
    private final double temperature;
    private final int maxOutputTokens;
    private final int maxEvidenceHits;
    private final int maxSnippetChars;

    public ModelClientMultiHopBridgePlanner(ModelClient modelClient, String model) {
        this(builder().modelClient(modelClient).model(model));
    }

    private ModelClientMultiHopBridgePlanner(Builder builder) {
        if (builder.modelClient == null) {
            throw new IllegalArgumentException("modelClient must not be null");
        }
        if (builder.model == null || builder.model.trim().isEmpty()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        this.modelClient = builder.modelClient;
        this.model = builder.model.trim();
        this.temperature = builder.temperature;
        this.maxOutputTokens = Math.max(64, builder.maxOutputTokens);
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
            ModelRequest.Builder reqBuilder = ModelRequest.builder()
                    .model(model)
                    .message(Message.system().text(MultiHopBridgePromptSupport.systemPrompt()).build())
                    .message(Message.user()
                            .text(MultiHopBridgePromptSupport.userPrompt(request, maxEvidenceHits, maxSnippetChars))
                            .build())
                    .temperature(Double.valueOf(temperature))
                    .maxOutputTokens(Integer.valueOf(maxOutputTokens));
            if (modelClient.endpoint() != null && modelClient.endpoint().getProtocol() == Protocol.CHAT_COMPLETIONS) {
                reqBuilder.providerOption("response_format", Collections.singletonMap("type", "json_object"));
            }

            ModelResult result = modelClient.create(reqBuilder.build());
            String raw = extractAssistantText(result);
            return MultiHopBridgePromptSupport.parseDecision(
                    raw,
                    request.getExecutedQueries(),
                    request.getMaxFollowUpQueries());
        } catch (Exception e) {
            log.debug("ModelClientMultiHopBridgePlanner failed; early-stopping gracefully", e);
            String msg = e.getMessage();
            return MultiHopDecision.sufficient(msg == null || msg.trim().isEmpty()
                    ? "planner_error"
                    : "planner_error: " + msg.trim());
        }
    }

    private static String extractAssistantText(ModelResult result) {
        if (result == null || result.getItems() == null) {
            return null;
        }
        String fallback = null;
        for (ModelItem item : result.getItems()) {
            if (!(item instanceof Message)) {
                continue;
            }
            Message message = (Message) item;
            String text = message.textContent();
            if (text == null || text.trim().isEmpty()) {
                continue;
            }
            String trimmed = text.trim();
            if (message.getRole() == MessageRole.ASSISTANT) {
                return trimmed;
            }
            if (fallback == null) {
                fallback = trimmed;
            }
        }
        return fallback;
    }

    public static final class Builder {
        private ModelClient modelClient;
        private String model;
        private double temperature = 0.0d;
        private int maxOutputTokens = 512;
        private int maxEvidenceHits = MultiHopBridgePromptSupport.DEFAULT_MAX_EVIDENCE_HITS;
        private int maxSnippetChars = MultiHopBridgePromptSupport.DEFAULT_MAX_SNIPPET_CHARS;

        private Builder() {
        }

        public Builder modelClient(ModelClient modelClient) {
            this.modelClient = modelClient;
            return this;
        }

        public Builder model(String model) {
            this.model = model;
            return this;
        }

        public Builder temperature(double temperature) {
            this.temperature = temperature;
            return this;
        }

        public Builder maxOutputTokens(int maxOutputTokens) {
            this.maxOutputTokens = maxOutputTokens;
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

        public ModelClientMultiHopBridgePlanner build() {
            return new ModelClientMultiHopBridgePlanner(this);
        }
    }
}
