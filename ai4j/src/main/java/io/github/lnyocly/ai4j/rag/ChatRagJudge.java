package io.github.lnyocly.ai4j.rag;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.codec.JsonCodecException;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.service.IChatService;

import java.util.Collections;
import java.util.List;

/**
 * {@link RagJudge} implementation backed by {@link IChatService}.
 *
 * <p>Aligned with {@code ModelClientRagJudge}: supports {@link RagJudgeRequest#getHits()} fallback
 * context assembly, configurable context truncation, lenient JSON parsing with camelCase/snake_case
 * field aliases, string-encoded score parsing, and fail-fast validation on malformed outputs.</p>
 */
public class ChatRagJudge implements RagJudge {

    private static final String SYSTEM_PROMPT = "You are a strict RAG answer quality judge. "
            + "Score faithfulness (grounding of the answer in retrieved context), "
            + "contextRelevance (relevance of retrieved context to the query), "
            + "and answerRelevance (how well the answer addresses the query), each in [0.0, 1.0]. "
            + "Return JSON only without markdown fences: "
            + "{\"faithfulnessScore\": number, \"contextRelevanceScore\": number, \"answerRelevanceScore\": number, \"reason\": string}.";

    private final IChatService chatService;
    private final String model;
    private final int maxContextChars;
    private final float temperature;
    private final int maxOutputTokens;

    public ChatRagJudge(IChatService chatService, String model) {
        this(builder().chatService(chatService).model(model));
    }

    private ChatRagJudge(Builder builder) {
        if (builder.chatService == null) {
            throw new IllegalArgumentException("chatService is required");
        }
        String normalizedModel = trimToNull(builder.model);
        if (normalizedModel == null) {
            throw new IllegalArgumentException("model is required");
        }
        this.chatService = builder.chatService;
        this.model = normalizedModel;
        this.maxContextChars = Math.max(256, builder.maxContextChars);
        this.temperature = builder.temperature;
        this.maxOutputTokens = Math.max(64, builder.maxOutputTokens);
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public RagJudgeEvaluation judge(RagJudgeRequest request) throws Exception {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        String query = trimToNull(request.getQuery());
        if (query == null) {
            throw new IllegalArgumentException("request.query must not be blank");
        }
        String answer = trimToNull(request.getAnswer());
        if (answer == null) {
            throw new IllegalArgumentException("request.answer must not be blank");
        }

        String contextText = resolveContextText(request);
        ChatCompletionResponse response = chatService.chatCompletion(ChatCompletion.builder()
                .model(model)
                .message(ChatMessage.withSystem(SYSTEM_PROMPT))
                .message(ChatMessage.withUser(userPrompt(query, contextText, answer)))
                .temperature(temperature)
                .maxCompletionTokens(Integer.valueOf(maxOutputTokens))
                .responseFormat(Collections.singletonMap("type", "json_object"))
                .build());
        String output = firstText(response);
        if (trimToNull(output) == null) {
            throw new IllegalStateException("ChatService returned empty judge output");
        }

        JsonNode json;
        try {
            json = JsonCodec.readTreeLenient(output);
        } catch (JsonCodecException e) {
            throw new IllegalStateException("Unable to parse JSON judge output: " + output, e);
        }
        if (json == null || !json.isObject()) {
            throw new IllegalStateException("Unable to parse JSON judge output: " + output);
        }

        Double faithfulness = scoreField(json, "faithfulnessScore", "faithfulness", "faithfulness_score");
        Double contextRelevance = scoreField(json, "contextRelevanceScore", "contextRelevance",
                "context_relevance", "context_relevance_score");
        Double answerRelevance = scoreField(json, "answerRelevanceScore", "answerRelevance",
                "answer_relevance", "answer_relevance_score");
        if (faithfulness == null && contextRelevance == null && answerRelevance == null) {
            throw new IllegalStateException("Judge JSON output contains no numeric score fields: " + output);
        }

        return RagJudgeEvaluation.builder()
                .faithfulnessScore(faithfulness)
                .contextRelevanceScore(contextRelevance)
                .answerRelevanceScore(answerRelevance)
                .reason(textField(json, "reason", "explanation", "rationale"))
                .rawOutput(output)
                .build();
    }

    private String resolveContextText(RagJudgeRequest request) {
        String direct = trimToNull(request.getContext());
        if (direct != null) {
            return truncate(direct, maxContextChars);
        }
        List<RagHit> hits = request.getHits();
        if (hits == null || hits.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hits.size(); i++) {
            RagHit hit = hits.get(i);
            if (hit == null || trimToNull(hit.getContent()) == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append('[').append(i + 1).append("] ");
            if (trimToNull(hit.getSourceName()) != null) {
                sb.append(hit.getSourceName().trim()).append(": ");
            }
            sb.append(hit.getContent().trim());
        }
        return truncate(sb.toString(), maxContextChars);
    }

    private String userPrompt(String query, String contextText, String answer) {
        return "Question:\n" + query
                + "\n\nAnswer:\n" + answer
                + "\n\nRetrieved context:\n" + (contextText.isEmpty() ? "(none)" : contextText)
                + "\n\nJudge:\n"
                + "- faithfulnessScore: answer is supported by retrieved context.\n"
                + "- contextRelevanceScore: retrieved context is relevant to the question.\n"
                + "- answerRelevanceScore: answer directly addresses the question.";
    }

    private String firstText(ChatCompletionResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return null;
        }
        Choice choice = response.getChoices().get(0);
        if (choice == null || choice.getMessage() == null || choice.getMessage().getContent() == null) {
            return null;
        }
        return choice.getMessage().getContent().getText();
    }

    private static Double scoreField(JsonNode root, String... names) {
        if (root == null || names == null) {
            return null;
        }
        for (String name : names) {
            JsonNode child = root.get(name);
            if (child == null || child.isNull()) {
                continue;
            }
            double value;
            if (child.isNumber()) {
                value = child.asDouble();
            } else if (child.isTextual()) {
                try {
                    value = Double.parseDouble(child.asText().trim());
                } catch (NumberFormatException ignored) {
                    continue;
                }
            } else {
                continue;
            }
            if (Double.isNaN(value) || Double.isInfinite(value)) {
                continue;
            }
            if (value < 0.0d) {
                return Double.valueOf(0.0d);
            }
            if (value > 1.0d) {
                return Double.valueOf(1.0d);
            }
            return Double.valueOf(value);
        }
        return null;
    }

    private static String textField(JsonNode root, String... names) {
        if (root == null || names == null) {
            return null;
        }
        for (String name : names) {
            JsonNode child = root.get(name);
            if (child != null && child.isTextual()) {
                String value = trimToNull(child.asText());
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxChars);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class Builder {

        private IChatService chatService;
        private String model;
        private int maxContextChars = 8000;
        private float temperature = 0.0f;
        private int maxOutputTokens = 400;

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

        public Builder maxContextChars(int maxContextChars) {
            this.maxContextChars = maxContextChars;
            return this;
        }

        public Builder temperature(float temperature) {
            this.temperature = temperature;
            return this;
        }

        public Builder maxOutputTokens(int maxOutputTokens) {
            this.maxOutputTokens = maxOutputTokens;
            return this;
        }

        public ChatRagJudge build() {
            return new ChatRagJudge(this);
        }
    }
}
