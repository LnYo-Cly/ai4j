package io.github.lnyocly.ai4j.platform.anthropic.chat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.config.AnthropicConfig;
import io.github.lnyocly.ai4j.constant.Constants;
import io.github.lnyocly.ai4j.network.UrlUtils;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicChatCompletion;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicCacheCreation;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicContentBlock;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicMessage;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicOutputTokensDetails;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicServerToolUsage;
import io.github.lnyocly.ai4j.platform.anthropic.chat.entity.AnthropicUsage;
import io.github.lnyocly.ai4j.platform.anthropic.errors.AnthropicApiException;
import io.github.lnyocly.ai4j.platform.anthropic.stream.AnthropicStreamHandler;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.service.IMessagesService;
import io.github.lnyocly.ai4j.tool.ToolUtil;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.sse.EventSource;
import okhttp3.sse.EventSourceListener;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Anthropic Messages 原生服务（{@code /v1/messages}），实现 {@link IMessagesService}。
 * <p>
 * 原生 in {@link AnthropicChatCompletion} → 原生 out {@link AnthropicChatCompletionResponse}，零 OpenAI 转换。
 * {@code messages(...)} 为单轮语义；{@code messagesStream(...)} 以 {@link AnthropicStreamHandler} 回调暴露原生事件。
 * 鉴权 {@code x-api-key} + {@code anthropic-version}；错误抛 {@link AnthropicApiException}。
 * <p>
 * 统一 OpenAI 适配器 {@link AnthropicChatService} 委托本类的传输与 SSE 解析，只额外做 OpenAI↔Anthropic 翻译。
 */
@Slf4j
public class AnthropicMessagesService implements IMessagesService {

    private static final MediaType JSON_MEDIA_TYPE = MediaType.get(Constants.APPLICATION_JSON);
    /** Safety-net upper bound for a single streaming call (10 min). Fine-grained stall detection
     *  still relies on the caller's OkHttpClient read timeout; this only prevents indefinite block. */
    private static final long STREAM_TIMEOUT_MS = 600_000L;

    private final AnthropicConfig anthropicConfig;
    private final OkHttpClient okHttpClient;
    private final EventSource.Factory factory;
    private final ObjectMapper objectMapper;

    public AnthropicMessagesService(Configuration configuration) {
        this.anthropicConfig = configuration.getAnthropicConfig();
        this.okHttpClient = configuration.getOkHttpClient();
        this.factory = configuration.createRequestFactory();
        this.objectMapper = JsonCodec.mapper();
    }

    @Override
    public AnthropicChatCompletionResponse messages(String baseUrl, String apiKey, AnthropicChatCompletion request) throws Exception {
        return executeRequest(resolveBaseUrl(baseUrl), resolveApiKey(apiKey), request);
    }

    @Override
    public AnthropicChatCompletionResponse messages(AnthropicChatCompletion request) throws Exception {
        return messages(null, null, request);
    }

    @Override
    public void messagesStream(String baseUrl, String apiKey, AnthropicChatCompletion request, final AnthropicStreamHandler handler) throws Exception {
        request.setStream(Boolean.TRUE);
        Request httpRequest = buildRequest(resolveBaseUrl(baseUrl), resolveApiKey(apiKey), request);
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Throwable> errorRef = new AtomicReference<Throwable>();
        EventSourceListener listener = toEventListener(handler, new Runnable() {
            @Override
            public void run() {
                latch.countDown();
            }
        }, errorRef);
        EventSource eventSource = factory.newEventSource(httpRequest, listener);
        long timeoutMs = anthropicConfig.getStreamTimeoutMillis() > 0
                ? anthropicConfig.getStreamTimeoutMillis() : STREAM_TIMEOUT_MS;
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            eventSource.cancel();
            throw new AnthropicApiException(0, "stream_timeout",
                    "anthropic stream timed out after " + timeoutMs + "ms", null);
        }
        Throwable err = errorRef.get();
        if (err != null) {
            if (err instanceof Exception) {
                throw (Exception) err;
            }
            throw new RuntimeException(err);
        }
    }

    @Override
    public void messagesStream(AnthropicChatCompletion request, AnthropicStreamHandler handler) throws Exception {
        messagesStream(null, null, request, handler);
    }

    // ---- transport (shared with the unified adapter) ----

    public AnthropicChatCompletionResponse executeRequest(String baseUrl, String apiKey, AnthropicChatCompletion request) throws Exception {
        Request httpRequest = buildRequest(baseUrl, apiKey, request);
        try (Response response = okHttpClient.newCall(httpRequest).execute()) {
            if (response.isSuccessful() && response.body() != null) {
                return objectMapper.readValue(response.body().string(), AnthropicChatCompletionResponse.class);
            }
            throw decodeError(response);
        }
    }

    public Request buildRequest(String baseUrl, String apiKey, AnthropicChatCompletion request) throws JsonProcessingException {
        String body = objectMapper.writeValueAsString(request);
        Request.Builder builder = new Request.Builder()
                .header("x-api-key", apiKey)
                .header("anthropic-version", anthropicConfig.getApiVersion())
                .header("Content-Type", Constants.APPLICATION_JSON)
                .url(UrlUtils.concatUrl(baseUrl, anthropicConfig.getChatCompletionUrl()))
                .post(RequestBody.create(body, JSON_MEDIA_TYPE));
        List<String> betaFeatures = anthropicConfig.getBetaFeatures();
        if (betaFeatures != null && !betaFeatures.isEmpty()) {
            builder.header("anthropic-beta", String.join(",", betaFeatures));
        }
        return builder.build();
    }

    public EventSource.Factory getFactory() {
        return factory;
    }

    /**
     * 把 Anthropic SSE 事件解析为 {@link AnthropicStreamHandler} 回调。供 {@link #messagesStream} 与
     * 统一适配器（桥接到 OpenAI chunk）共用，避免事件解析重复。
     *
     * @param completeSink message_stop 时调用（可为 null）
     * @param errorRef    onFailure 时写入异常（可为 null）
     */
    public EventSourceListener toEventListener(final AnthropicStreamHandler handler,
                                               final Runnable completeSink,
                                               final AtomicReference<Throwable> errorRef) {
        return new EventSourceListener() {
            private final Map<Integer, String[]> toolBlocks = new HashMap<Integer, String[]>();
            private final Map<Integer, StringBuilder> toolInputs = new HashMap<Integer, StringBuilder>();
            private final AtomicBoolean terminated = new AtomicBoolean(false);
            private volatile String requestId;

            @Override
            public void onOpen(@NotNull EventSource eventSource, @NotNull Response response) {
                if (response != null) {
                    this.requestId = response.header("request-id");
                }
            }

            @Override
            public void onClosed(@NotNull EventSource eventSource) {
                if (!terminated.compareAndSet(false, true)) {
                    return;
                }
                AnthropicApiException incomplete = new AnthropicApiException(
                        0,
                        "incomplete_stream",
                        "anthropic stream closed before message_stop",
                        requestId
                );
                if (errorRef != null) {
                    errorRef.compareAndSet(null, incomplete);
                }
                safeError(handler, incomplete);
                if (completeSink != null) {
                    completeSink.run();
                }
            }

            @Override
            public void onFailure(@NotNull EventSource eventSource, @Nullable Throwable t, @Nullable Response response) {
                if (!terminated.compareAndSet(false, true)) {
                    return;
                }
                Throwable resolved = t;
                if (resolved == null && response != null) {
                    resolved = decodeError(response);
                }
                if (resolved == null) {
                    resolved = new AnthropicApiException(0, null, "anthropic stream failed", requestId);
                }
                if (errorRef != null) {
                    errorRef.compareAndSet(null, resolved);
                }
                safeError(handler, resolved);
                if (completeSink != null) {
                    completeSink.run();
                }
            }

            @Override
            public void onEvent(@NotNull EventSource eventSource, @Nullable String id, @Nullable String type, @NotNull String data) {
                if ("[DONE]".equalsIgnoreCase(data)) {
                    return;
                }
                JsonNode node;
                try {
                    node = objectMapper.readTree(data);
                } catch (JsonProcessingException e) {
                    safeError(handler, new AnthropicApiException(0, "parse_error", "anthropic stream json parse error", requestId, e));
                    return;
                }
                String eventType = node.path("type").asText();
                if ("error".equals(eventType) || "error".equals(type)) {
                    if (!terminated.compareAndSet(false, true)) {
                        return;
                    }
                    AnthropicApiException apiError = decodeStreamError(node, data, requestId);
                    if (errorRef != null) {
                        errorRef.compareAndSet(null, apiError);
                    }
                    safeError(handler, apiError);
                    if (eventSource != null) {
                        try {
                            eventSource.cancel();
                        } catch (Exception ignored) {
                        }
                    }
                    if (completeSink != null) {
                        completeSink.run();
                    }
                    return;
                }
                if ("message_start".equals(eventType)) {
                    JsonNode message = node.path("message");
                    safeStart(handler, message.path("id").asText(null), message.path("model").asText(null));
                    safeUsage(handler, parseUsage(message.path("usage")));
                } else if ("content_block_start".equals(eventType)) {
                    int idx = node.path("index").asInt();
                    JsonNode block = node.path("content_block");
                    String blockType = block.path("type").asText();
                    if ("tool_use".equals(blockType)) {
                        String toolId = block.path("id").asText(null);
                        String name = block.path("name").asText(null);
                        toolBlocks.put(idx, new String[]{toolId, name});
                        toolInputs.put(idx, new StringBuilder());
                        handler.onToolUseStart(idx, toolId, name);
                    }
                } else if ("content_block_delta".equals(eventType)) {
                    int idx = node.path("index").asInt();
                    JsonNode delta = node.path("delta");
                    String deltaType = delta.path("type").asText();
                    if ("text_delta".equals(deltaType)) {
                        handler.onDeltaText(delta.path("text").asText(""));
                    } else if ("thinking_delta".equals(deltaType)) {
                        handler.onThinkingDelta(delta.path("thinking").asText(""));
                    } else if ("input_json_delta".equals(deltaType)) {
                        String partial = delta.path("partial_json").asText("");
                        StringBuilder acc = toolInputs.get(idx);
                        if (acc != null) {
                            acc.append(partial);
                        }
                        handler.onToolUseDelta(idx, partial);
                    }
                } else if ("content_block_stop".equals(eventType)) {
                    int idx = node.path("index").asInt();
                    String[] meta = toolBlocks.get(idx);
                    if (meta != null) {
                        String inputJson = toolInputs.containsKey(idx) ? toolInputs.get(idx).toString() : "";
                        handler.onToolUseComplete(idx, meta[0], meta[1], inputJson);
                    }
                } else if ("message_delta".equals(eventType)) {
                    String stopReason = node.path("delta").path("stop_reason").asText(null);
                    AnthropicUsage usage = parseUsage(node.path("usage"));
                    safeUsage(handler, usage);
                    long out = usage == null ? 0L : usage.getOutputTokens();
                    long in = usage == null ? 0L : usage.getInputTokens();
                    handler.onStopReason(stopReason, in, out);
                } else if ("message_stop".equals(eventType)) {
                    if (terminated.compareAndSet(false, true)) {
                        handler.onComplete();
                        if (completeSink != null) {
                            completeSink.run();
                        }
                    }
                }
            }
        };
    }

    /** 工具循环辅助：把 assistant 原始回复 + 每个 tool_use 的结果（经 ToolUtil.invoke）追加回 messages。供统一适配器循环复用。 */
    public static List<AnthropicMessage> appendToolResults(List<AnthropicMessage> messages, AnthropicChatCompletionResponse response) {
        List<AnthropicMessage> updated = new ArrayList<AnthropicMessage>(messages);
        AnthropicMessage assistant = new AnthropicMessage();
        assistant.setRole("assistant");
        assistant.setContent(response.getContent());
        updated.add(assistant);
        if (response.getContent() != null) {
            for (AnthropicContentBlock block : response.getContent()) {
                if (block != null && "tool_use".equals(block.getType())) {
                    String args = writeJson(block.getInput());
                    String result = ToolUtil.invoke(block.getName(), args);
                    AnthropicMessage toolResult = new AnthropicMessage();
                    toolResult.setRole("user");
                    AnthropicContentBlock rb = new AnthropicContentBlock();
                    rb.setType("tool_result");
                    rb.setToolUseId(block.getId());
                    rb.setContent(result);
                    toolResult.setContent(Collections.singletonList(rb));
                    updated.add(toolResult);
                }
            }
        }
        return updated;
    }

    // ---- helpers ----

    private AnthropicApiException decodeStreamError(JsonNode node, String rawData, String requestId) {
        JsonNode err = node.path("error");
        String errType = null;
        String errMessage = null;
        if (err.isObject()) {
            errType = err.path("type").asText(null);
            errMessage = err.path("message").asText(null);
        } else if (err.isTextual()) {
            errMessage = err.asText();
        }
        if (errMessage == null || errMessage.trim().isEmpty()) {
            errMessage = node.path("message").asText(null);
        }
        if (errMessage == null || errMessage.trim().isEmpty()) {
            errMessage = (rawData != null && !rawData.trim().isEmpty()) ? rawData.trim() : "anthropic stream error";
        }
        if (errType == null || errType.trim().isEmpty()) {
            errType = "stream_error";
        }
        return AnthropicApiException.of(0, errType, errMessage, requestId);
    }

    private AnthropicApiException decodeError(Response response) {
        int status = response.code();
        String type = null;
        String message = null;
        try {
            if (response.body() != null) {
                String raw = response.body().string();
                JsonNode node = objectMapper.readTree(raw);
                JsonNode err = node.path("error");
                type = err.path("type").asText(null);
                String msg = err.path("message").asText(null);
                message = msg != null ? msg : node.path("message").asText(null);
            }
        } catch (Exception ignored) {
        }
        String requestId = response.header("request-id");
        return AnthropicApiException.of(status, type, message, requestId);
    }

    private String resolveBaseUrl(String baseUrl) {
        return (baseUrl == null || baseUrl.isEmpty()) ? anthropicConfig.getApiHost() : baseUrl;
    }

    private String resolveApiKey(String apiKey) {
        return (apiKey == null || apiKey.isEmpty()) ? anthropicConfig.getApiKey() : apiKey;
    }

    private AnthropicUsage parseUsage(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        AnthropicUsage usage = new AnthropicUsage();
        usage.setInputTokens(node.path("input_tokens").asLong(0L));
        usage.setOutputTokens(node.path("output_tokens").asLong(0L));
        if (node.hasNonNull("cache_read_input_tokens")) {
            usage.setCacheReadInputTokens(Long.valueOf(node.path("cache_read_input_tokens").asLong()));
        }
        if (node.hasNonNull("cache_creation_input_tokens")) {
            usage.setCacheCreationInputTokens(Long.valueOf(node.path("cache_creation_input_tokens").asLong()));
        }
        JsonNode cacheCreation = node.path("cache_creation");
        if (cacheCreation.isObject()) {
            AnthropicCacheCreation details = new AnthropicCacheCreation();
            if (cacheCreation.hasNonNull("ephemeral_5m_input_tokens")) {
                details.setEphemeral5mInputTokens(Long.valueOf(cacheCreation.path("ephemeral_5m_input_tokens").asLong()));
            }
            if (cacheCreation.hasNonNull("ephemeral_1h_input_tokens")) {
                details.setEphemeral1hInputTokens(Long.valueOf(cacheCreation.path("ephemeral_1h_input_tokens").asLong()));
            }
            usage.setCacheCreation(details);
        }
        JsonNode outputDetails = node.path("output_tokens_details");
        if (outputDetails.isObject()) {
            AnthropicOutputTokensDetails details = new AnthropicOutputTokensDetails();
            if (outputDetails.hasNonNull("thinking_tokens")) {
                details.setThinkingTokens(Long.valueOf(outputDetails.path("thinking_tokens").asLong()));
            }
            usage.setOutputTokensDetails(details);
        }
        JsonNode serverToolUse = node.path("server_tool_use");
        if (serverToolUse.isObject()) {
            AnthropicServerToolUsage details = new AnthropicServerToolUsage();
            if (serverToolUse.hasNonNull("web_fetch_requests")) {
                details.setWebFetchRequests(Long.valueOf(serverToolUse.path("web_fetch_requests").asLong()));
            }
            if (serverToolUse.hasNonNull("web_search_requests")) {
                details.setWebSearchRequests(Long.valueOf(serverToolUse.path("web_search_requests").asLong()));
            }
            usage.setServerToolUse(details);
        }
        if (node.hasNonNull("inference_geo")) {
            usage.setInferenceGeo(node.path("inference_geo").asText());
        }
        if (node.hasNonNull("service_tier")) {
            usage.setServiceTier(node.path("service_tier").asText());
        }
        return usage;
    }

    private static String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String) {
            return (String) value;
        }
        try {
            return JsonCodec.toJson(value);
        } catch (RuntimeException e) {
            return String.valueOf(value);
        }
    }

    private static void safeStart(AnthropicStreamHandler handler, String messageId, String model) {
        try {
            handler.onStart(messageId, model);
        } catch (Throwable t) {
            safeError(handler, t);
        }
    }

    private static void safeUsage(AnthropicStreamHandler handler, AnthropicUsage usage) {
        if (usage == null) {
            return;
        }
        try {
            handler.onUsage(usage);
        } catch (Throwable t) {
            safeError(handler, t);
        }
    }

    private static void safeError(AnthropicStreamHandler handler, Throwable t) {
        try {
            handler.onError(t);
        } catch (Throwable ignored) {
        }
    }
}
