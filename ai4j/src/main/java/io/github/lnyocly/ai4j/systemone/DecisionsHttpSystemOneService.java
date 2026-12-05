package io.github.lnyocly.ai4j.systemone;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.constant.Constants;
import io.github.lnyocly.ai4j.exception.HttpErrorDecoder;
import io.github.lnyocly.ai4j.network.UrlUtils;
import io.github.lnyocly.ai4j.service.ISystemOneService;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneModelCard;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneRequest;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneResponse;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Generic HTTP decisions service aligned with HA's {@code decisions-http} protocol.
 *
 * <p>Targets {@code POST {baseUrl}/v1/decisions} by default, or posts directly when
 * {@code baseUrl} already ends with {@code /decisions} or {@code /v1/systemone}.
 * Supports per-spec timeout, bounded retries on transient failures, and strict
 * answer/confidence validation.</p>
 */
public class DecisionsHttpSystemOneService implements ISystemOneService {

    private static final String DEFAULT_DECISIONS_PATH = "v1/decisions";
    private static final String DEFAULT_MODELS_PATH = "v1/models";

    private final OkHttpClient okHttpClient;
    private final SystemOneProviderSpec spec;
    private final ObjectMapper objectMapper = JsonCodec.mapper();

    public DecisionsHttpSystemOneService(OkHttpClient baseClient, SystemOneProviderSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("SystemOneProviderSpec is required");
        }
        String baseUrl = spec.resolveBaseUrl();
        if (StringUtils.isBlank(baseUrl)) {
            throw new IllegalArgumentException("baseUrl is required for decisions-http provider");
        }
        this.spec = spec;
        this.okHttpClient = SystemOneRetrySupport.deriveClient(
                baseClient, spec.resolveRequestTimeoutMs(), spec.resolveHeaders(), false);
    }

    @Override
    public SystemOneResponse evaluate(final String baseUrl,
                                      final String apiKey,
                                      final SystemOneRequest request) throws Exception {
        if (request == null || request.getQuestions() == null || request.getQuestions().isEmpty()) {
            throw new IllegalArgumentException("SystemOne request requires at least one question");
        }
        final String targetBase = StringUtils.isNotBlank(baseUrl) ? baseUrl.trim() : spec.resolveBaseUrl();
        if (StringUtils.isBlank(targetBase)) {
            throw new IllegalArgumentException("baseUrl is required for decisions-http evaluation");
        }
        final String effectiveModel = StringUtils.isNotBlank(request.getModel())
                ? request.getModel().trim() : spec.resolveModel();
        final SystemOneRequest outbound = request.toBuilder().model(effectiveModel).build();
        final String endpointUrl = resolveDecisionsEndpoint(targetBase);
        final String effectiveKey = StringUtils.isNotBlank(apiKey) ? apiKey.trim() : spec.getApiKey();
        final String requestJson = objectMapper.writeValueAsString(outbound);

        return SystemOneRetrySupport.executeWithRetry(spec.resolveMaxRetries(),
                new SystemOneRetrySupport.RetryableCall<SystemOneResponse>() {
                    @Override
                    public SystemOneResponse run() throws Exception {
                        Request.Builder builder = new Request.Builder()
                                .url(endpointUrl)
                                .post(RequestBody.create(requestJson, MediaType.get(Constants.JSON_CONTENT_TYPE)));
                        applyAuthAndHeaders(builder, effectiveKey);
                        try (Response response = okHttpClient.newCall(builder.build()).execute()) {
                            ResponseBody body = response.body();
                            if (response.isSuccessful() && body != null) {
                                JsonNode root = objectMapper.readTree(body.string());
                                return SystemOnePromptCodec.parseValidatedResponse(
                                        root, outbound, effectiveModel, null);
                            }
                            throw HttpErrorDecoder.decode(response);
                        }
                    }
                });
    }

    @Override
    public SystemOneResponse evaluate(SystemOneRequest request) throws Exception {
        return evaluate(null, null, request);
    }

    @Override
    public List<SystemOneModelCard> listModels() throws Exception {
        String modelsUrl = resolveModelsEndpoint(spec.resolveBaseUrl());
        Request.Builder builder = new Request.Builder().url(modelsUrl).get();
        applyAuthAndHeaders(builder, spec.getApiKey());
        try (Response response = okHttpClient.newCall(builder.build()).execute()) {
            if (response.code() == 404) {
                return Collections.emptyList();
            }
            ResponseBody body = response.body();
            if (response.isSuccessful() && body != null) {
                JsonNode root = objectMapper.readTree(body.string());
                JsonNode listNode = root.isArray() ? root : root.get("models");
                if (listNode == null) {
                    listNode = root.get("data");
                }
                if (listNode == null || !listNode.isArray()) {
                    return Collections.emptyList();
                }
                return Arrays.asList(objectMapper.treeToValue(listNode, SystemOneModelCard[].class));
            }
            throw HttpErrorDecoder.decode(response);
        }
    }

    private void applyAuthAndHeaders(Request.Builder builder, String apiKey) {
        if (StringUtils.isNotBlank(apiKey)) {
            builder.header("Authorization", "Bearer " + apiKey.trim());
        }
        for (Map.Entry<String, String> entry : spec.resolveHeaders().entrySet()) {
            builder.header(entry.getKey(), entry.getValue());
        }
    }

    static String resolveDecisionsEndpoint(String rawBaseUrl) {
        String trimmed = rawBaseUrl == null ? "" : rawBaseUrl.trim();
        int queryIdx = trimmed.indexOf('?');
        String pathPart = queryIdx >= 0 ? trimmed.substring(0, queryIdx) : trimmed;
        String queryPart = queryIdx >= 0 ? trimmed.substring(queryIdx) : "";
        String clean = SystemOneRetrySupport.stripTrailingSlash(pathPart);
        String resolved;
        if (clean.endsWith("/decisions") || clean.endsWith("/systemone")) {
            resolved = clean;
        } else if (clean.endsWith("/v1")) {
            resolved = clean + "/decisions";
        } else {
            resolved = UrlUtils.concatUrl(clean, DEFAULT_DECISIONS_PATH);
        }
        return resolved + queryPart;
    }

    private static String resolveModelsEndpoint(String rawBaseUrl) {
        String trimmed = rawBaseUrl == null ? "" : rawBaseUrl.trim();
        int queryIdx = trimmed.indexOf('?');
        String pathPart = queryIdx >= 0 ? trimmed.substring(0, queryIdx) : trimmed;
        String queryPart = queryIdx >= 0 ? trimmed.substring(queryIdx) : "";
        String clean = SystemOneRetrySupport.stripTrailingSlash(pathPart);
        String resolved;
        if (clean.endsWith("/v1/decisions")) {
            resolved = clean.substring(0, clean.length() - "/decisions".length()) + "/models";
        } else if (clean.endsWith("/decisions")) {
            resolved = clean.substring(0, clean.length() - "/decisions".length()) + "/models";
        } else if (clean.endsWith("/v1")) {
            resolved = clean + "/models";
        } else {
            resolved = UrlUtils.concatUrl(clean, DEFAULT_MODELS_PATH);
        }
        return resolved + queryPart;
    }
}
