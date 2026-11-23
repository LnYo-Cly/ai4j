package io.github.lnyocly.ai4j.plugin.channel;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.constant.Constants;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Shared OkHttp JSON helper and transport exception for channel adapters.
 */
public final class ChannelHttpSupport {

    private static final MediaType JSON_MEDIA_TYPE = MediaType.get(Constants.APPLICATION_JSON);

    private ChannelHttpSupport() {
    }

    public static OkHttpClient defaultClient() {
        return new OkHttpClient.Builder()
                .connectTimeout(15L, TimeUnit.SECONDS)
                .readTimeout(45L, TimeUnit.SECONDS)
                .writeTimeout(30L, TimeUnit.SECONDS)
                .build();
    }

    public static JsonNode postJson(OkHttpClient client,
                                    String url,
                                    Map<String, String> headers,
                                    Object payload) {
        String bodyJson = JsonCodec.toJson(payload);
        Request.Builder builder = new Request.Builder()
                .url(url)
                .post(RequestBody.create(bodyJson, JSON_MEDIA_TYPE));
        applyHeaders(builder, headers);
        return executeJson(client, builder.build());
    }

    public static JsonNode getJson(OkHttpClient client,
                                   String url,
                                   Map<String, String> headers) {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .get();
        applyHeaders(builder, headers);
        return executeJson(client, builder.build());
    }

    private static void applyHeaders(Request.Builder builder, Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                builder.header(entry.getKey(), entry.getValue());
            }
        }
    }

    private static JsonNode executeJson(OkHttpClient client, Request request) {
        OkHttpClient effective = client == null ? defaultClient() : client;
        try (Response response = effective.newCall(request).execute()) {
            ResponseBody body = response.body();
            String raw = body == null ? "" : body.string();
            if (!response.isSuccessful()) {
                throw new ChannelTransportException(
                        response.code(),
                        "Channel HTTP " + response.code() + " failed for " + request.url() + ": " + raw
                );
            }
            if (raw.trim().isEmpty()) {
                return JsonCodec.createObjectNode();
            }
            return JsonCodec.readTree(raw);
        } catch (IOException ex) {
            throw new ChannelTransportException("Channel HTTP IO error calling " + request.url(), ex);
        }
    }

    public static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static String requireNonBlank(String value, String fieldName) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return trimmed;
    }

    public static String stripTrailingSlashes(String url) {
        String trimmed = requireNonBlank(url, "url");
        int end = trimmed.length();
        while (end > 0 && trimmed.charAt(end - 1) == '/') {
            end--;
        }
        return trimmed.substring(0, end);
    }

    public static String stringMeta(Map<String, Object> metadata, String key) {
        if (metadata == null || key == null) {
            return null;
        }
        Object val = metadata.get(key);
        return val == null ? null : trimToNull(String.valueOf(val));
    }
}
