package io.github.lnyocly.ai4j.systemone;

import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicChatCompletion;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicContentBlock;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicMessage;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicUsage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Content;
import io.github.lnyocly.ai4j.platform.openai.usage.Usage;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.service.ISystemOneService;
import io.github.lnyocly.ai4j.service.nativeapi.ChatCompletionsNativeClient;
import io.github.lnyocly.ai4j.service.nativeapi.GeminiNativeClient;
import io.github.lnyocly.ai4j.service.nativeapi.MessagesNativeClient;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneModelCard;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneRequest;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneResponse;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneUsage;
import okhttp3.OkHttpClient;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Adapts {@link ISystemOneService} over mainstream LLM vendors by reusing {@code ai4j}'s
 * existing protocol-native clients ({@link ChatCompletionsNativeClient},
 * {@link MessagesNativeClient}, and {@link GeminiNativeClient}).
 *
 * <p>Covers {@link DecisionsVendor#OPENAI_COMPATIBLE}, {@link DecisionsVendor#OPENROUTER},
 * {@link DecisionsVendor#PERPLEXITY}, {@link DecisionsVendor#ANTHROPIC}, and
 * {@link DecisionsVendor#GOOGLE}.</p>
 */
public class ChatBackedSystemOneService implements ISystemOneService {

    private static final int DEFAULT_ANTHROPIC_MAX_TOKENS = 1024;

    private final OkHttpClient baseClient;
    private final SystemOneProviderSpec spec;

    public ChatBackedSystemOneService(OkHttpClient baseClient, SystemOneProviderSpec spec) {
        if (spec == null || spec.getVendor() == null) {
            throw new IllegalArgumentException("SystemOneProviderSpec with vendor is required");
        }
        if (!spec.getVendor().isChatBacked()) {
            throw new IllegalArgumentException("Vendor is not chat-backed: " + spec.getVendor());
        }
        this.baseClient = baseClient == null ? new OkHttpClient() : baseClient;
        this.spec = spec;
    }

    @Override
    public SystemOneResponse evaluate(final String baseUrlOverride,
                                      final String apiKeyOverride,
                                      final SystemOneRequest request) throws Exception {
        if (request == null || request.getQuestions() == null || request.getQuestions().isEmpty()) {
            throw new IllegalArgumentException("SystemOne request requires at least one question");
        }
        final DecisionsVendor vendor = spec.getVendor();
        final String effectiveBaseUrl = StringUtils.isNotBlank(baseUrlOverride)
                ? baseUrlOverride.trim() : spec.resolveBaseUrl();
        if (StringUtils.isBlank(effectiveBaseUrl)) {
            throw new IllegalArgumentException("baseUrl is required for vendor " + vendor.getCode());
        }
        final String effectiveApiKey = StringUtils.isNotBlank(apiKeyOverride)
                ? apiKeyOverride.trim() : (spec.getApiKey() == null ? "" : spec.getApiKey().trim());
        final String effectiveModel = StringUtils.isNotBlank(request.getModel())
                ? request.getModel().trim() : spec.resolveModel();
        if (StringUtils.isBlank(effectiveModel)) {
            throw new IllegalArgumentException("model is required for vendor " + vendor.getCode());
        }

        final String userPayload = SystemOnePromptCodec.buildUserPayload(request);
        final boolean rewritePerplexity = vendor == DecisionsVendor.PERPLEXITY
                && !SystemOneRetrySupport.stripTrailingSlash(effectiveBaseUrl).endsWith("/v1");
        final Configuration config = buildConfiguration(rewritePerplexity);

        return SystemOneRetrySupport.executeWithRetry(spec.resolveMaxRetries(),
                new SystemOneRetrySupport.RetryableCall<SystemOneResponse>() {
                    @Override
                    public SystemOneResponse run() throws Exception {
                        switch (vendor) {
                            case OPENAI_COMPATIBLE:
                            case OPENROUTER:
                            case PERPLEXITY:
                                return evaluateViaChatCompletions(
                                        vendor, effectiveBaseUrl, effectiveApiKey, effectiveModel,
                                        userPayload, request, config);
                            case ANTHROPIC:
                                return evaluateViaAnthropic(
                                        effectiveBaseUrl, effectiveApiKey, effectiveModel,
                                        userPayload, request, config);
                            case GOOGLE:
                                return evaluateViaGemini(
                                        effectiveBaseUrl, effectiveApiKey, effectiveModel,
                                        userPayload, request, config);
                            default:
                                throw new IllegalStateException("Unexpected chat-backed vendor: " + vendor);
                        }
                    }
                });
    }

    @Override
    public SystemOneResponse evaluate(SystemOneRequest request) throws Exception {
        return evaluate(null, null, request);
    }

    @Override
    public List<SystemOneModelCard> listModels() {
        String model = spec.resolveModel();
        if (StringUtils.isBlank(model)) {
            return Collections.emptyList();
        }
        SystemOneModelCard card = new SystemOneModelCard();
        card.setName(model);
        card.setDescription(spec.getVendor().getCode() + " chat-backed decisions model");
        return Collections.singletonList(card);
    }

    private Configuration buildConfiguration(boolean rewritePerplexityPath) {
        Configuration configuration = new Configuration();
        configuration.setOkHttpClient(SystemOneRetrySupport.deriveClient(
                baseClient, spec.resolveRequestTimeoutMs(), spec.resolveHeaders(), rewritePerplexityPath));
        return configuration;
    }

    private SystemOneResponse evaluateViaChatCompletions(DecisionsVendor vendor,
                                                         String baseUrl,
                                                         String apiKey,
                                                         String model,
                                                         String userPayload,
                                                         SystemOneRequest request,
                                                         Configuration configuration) throws Exception {
        String normalizedBase = SystemOneRetrySupport.stripTrailingSegment(baseUrl, "/v1");
        ChatCompletionsNativeClient client = ChatCompletionsNativeClient.of(normalizedBase, apiKey, configuration);
        ChatCompletion.ChatCompletionBuilder builder = ChatCompletion.builder()
                .model(model)
                .temperature(0.0f)
                .messages(Arrays.asList(
                        ChatMessage.withSystem(SystemOnePromptCodec.SYSTEM_PROMPT),
                        ChatMessage.withUser(userPayload)));
        if (vendor != DecisionsVendor.PERPLEXITY) {
            builder.responseFormat(Collections.singletonMap("type", "json_object"));
        }
        ChatCompletionResponse response = client.chatCompletion(builder.build());
        String contentText = extractOpenAiText(response);
        String resolvedModel = response != null && StringUtils.isNotBlank(response.getModel())
                ? response.getModel() : model;
        SystemOneUsage usage = toOpenAiUsage(response == null ? null : response.getUsage());
        return SystemOnePromptCodec.parseStrictChatResponse(contentText, request, resolvedModel, usage);
    }

    private SystemOneResponse evaluateViaAnthropic(String baseUrl,
                                                   String apiKey,
                                                   String model,
                                                   String userPayload,
                                                   SystemOneRequest request,
                                                   Configuration configuration) throws Exception {
        String normalizedBase = SystemOneRetrySupport.stripTrailingSegment(baseUrl, "/v1");
        MessagesNativeClient client = MessagesNativeClient.of(normalizedBase, apiKey, configuration);
        AnthropicChatCompletion completion = new AnthropicChatCompletion();
        completion.setModel(model);
        completion.setSystem(SystemOnePromptCodec.SYSTEM_PROMPT);
        completion.setMaxTokens(Integer.valueOf(DEFAULT_ANTHROPIC_MAX_TOKENS));
        completion.setTemperature(Double.valueOf(0.0));
        completion.setMessages(Collections.singletonList(new AnthropicMessage("user", userPayload)));

        AnthropicChatCompletionResponse response = client.messages(completion);
        String contentText = extractAnthropicText(response);
        String resolvedModel = response != null && StringUtils.isNotBlank(response.getModel())
                ? response.getModel() : model;
        SystemOneUsage usage = toAnthropicUsage(response == null ? null : response.getUsage());
        return SystemOnePromptCodec.parseStrictChatResponse(contentText, request, resolvedModel, usage);
    }

    private SystemOneResponse evaluateViaGemini(String baseUrl,
                                                String apiKey,
                                                String model,
                                                String userPayload,
                                                SystemOneRequest request,
                                                Configuration configuration) throws Exception {
        String normalizedBase = SystemOneRetrySupport.stripTrailingSegment(baseUrl, "/v1beta");
        GeminiNativeClient client = GeminiNativeClient.of(normalizedBase, apiKey, configuration);

        Map<String, Object> body = new LinkedHashMap<String, Object>();
        Map<String, Object> systemInstruction = new LinkedHashMap<String, Object>();
        systemInstruction.put("parts", Collections.singletonList(
                Collections.<String, Object>singletonMap("text", SystemOnePromptCodec.SYSTEM_PROMPT)));
        body.put("systemInstruction", systemInstruction);

        Map<String, Object> userContent = new LinkedHashMap<String, Object>();
        userContent.put("role", "user");
        userContent.put("parts", Collections.singletonList(
                Collections.<String, Object>singletonMap("text", userPayload)));
        body.put("contents", Collections.singletonList(userContent));

        Map<String, Object> genConfig = new LinkedHashMap<String, Object>();
        genConfig.put("temperature", Double.valueOf(0.0));
        genConfig.put("responseMimeType", "application/json");
        body.put("generationConfig", genConfig);

        Map<String, Object> response = client.generateContent(model, body);
        String contentText = extractGeminiText(response);
        SystemOneUsage usage = toGeminiUsage(response);
        return SystemOnePromptCodec.parseStrictChatResponse(contentText, request, model, usage);
    }

    private static String extractOpenAiText(ChatCompletionResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            throw new IllegalStateException("OpenAI-compatible decisions response has no choices");
        }
        Choice first = response.getChoices().get(0);
        if (first == null || first.getMessage() == null || first.getMessage().getContent() == null) {
            throw new IllegalStateException("OpenAI-compatible decisions response has no message content");
        }
        Content content = first.getMessage().getContent();
        if (content.getText() != null) {
            return content.getText();
        }
        if (content.getMultiModals() != null) {
            StringBuilder sb = new StringBuilder();
            for (Content.MultiModal part : content.getMultiModals()) {
                if (part != null && part.getText() != null) {
                    sb.append(part.getText());
                }
            }
            return sb.toString();
        }
        throw new IllegalStateException("OpenAI-compatible decisions response message content is empty");
    }

    private static String extractAnthropicText(AnthropicChatCompletionResponse response) {
        if (response == null || response.getContent() == null || response.getContent().isEmpty()) {
            throw new IllegalStateException("Anthropic decisions response has no content blocks");
        }
        StringBuilder sb = new StringBuilder();
        for (AnthropicContentBlock block : response.getContent()) {
            if (block != null && "text".equals(block.getType()) && block.getText() != null) {
                sb.append(block.getText());
            }
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static String extractGeminiText(Map<String, Object> response) {
        if (response == null) {
            throw new IllegalStateException("Gemini decisions response is null");
        }
        Object rawCandidates = response.get("candidates");
        if (!(rawCandidates instanceof List) || ((List<?>) rawCandidates).isEmpty()) {
            throw new IllegalStateException("Gemini decisions response has no candidates");
        }
        Object firstCandidate = ((List<?>) rawCandidates).get(0);
        if (!(firstCandidate instanceof Map)) {
            throw new IllegalStateException("Gemini decisions candidate is not an object");
        }
        Object rawContent = ((Map<String, Object>) firstCandidate).get("content");
        if (!(rawContent instanceof Map)) {
            throw new IllegalStateException("Gemini decisions candidate is missing content");
        }
        Object rawParts = ((Map<String, Object>) rawContent).get("parts");
        if (!(rawParts instanceof List)) {
            throw new IllegalStateException("Gemini decisions candidate is missing parts");
        }
        StringBuilder sb = new StringBuilder();
        for (Object partObj : (List<?>) rawParts) {
            if (partObj instanceof Map) {
                Object text = ((Map<String, Object>) partObj).get("text");
                if (text instanceof String) {
                    sb.append((String) text);
                }
            }
        }
        return sb.toString();
    }

    private static SystemOneUsage toOpenAiUsage(Usage usage) {
        if (usage == null) {
            return null;
        }
        SystemOneUsage result = new SystemOneUsage();
        result.setInputTokens(Long.valueOf(usage.getPromptTokens()));
        result.setOutputTokens(Long.valueOf(usage.getCompletionTokens()));
        return result;
    }

    private static SystemOneUsage toAnthropicUsage(AnthropicUsage usage) {
        if (usage == null) {
            return null;
        }
        SystemOneUsage result = new SystemOneUsage();
        result.setInputTokens(Long.valueOf(usage.getInputTokens()));
        result.setOutputTokens(Long.valueOf(usage.getOutputTokens()));
        return result;
    }

    @SuppressWarnings("unchecked")
    private static SystemOneUsage toGeminiUsage(Map<String, Object> response) {
        if (response == null) {
            return null;
        }
        Object rawMeta = response.get("usageMetadata");
        if (!(rawMeta instanceof Map)) {
            return null;
        }
        Map<String, Object> meta = (Map<String, Object>) rawMeta;
        Long input = asLong(meta.get("promptTokenCount"));
        Long output = asLong(meta.get("candidatesTokenCount"));
        if (input == null && output == null) {
            return null;
        }
        SystemOneUsage usage = new SystemOneUsage();
        usage.setInputTokens(input);
        usage.setOutputTokens(output);
        return usage;
    }

    private static Long asLong(Object value) {
        if (value instanceof Number) {
            return Long.valueOf(((Number) value).longValue());
        }
        return null;
    }
}
