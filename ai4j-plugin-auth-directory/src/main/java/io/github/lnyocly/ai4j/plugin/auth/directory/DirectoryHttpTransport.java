package io.github.lnyocly.ai4j.plugin.auth.directory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

/**
 * Shared OkHttp + Jackson JSON transport with HTTP 429 exponential backoff retry and
 * automatic secret/token redaction in logs and error messages.
 */
public final class DirectoryHttpTransport {

    private static final Logger LOG = LoggerFactory.getLogger(DirectoryHttpTransport.class);
    private static final MediaType JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final long MAX_BACKOFF_MS = 30_000L;
    private static final Set<String> SENSITIVE_QUERY_KEYS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "appsecret",
                    "app_secret",
                    "corpsecret",
                    "access_token",
                    "tenant_access_token",
                    "secret",
                    "token"
            )));

    private final OkHttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final BackoffSleeper sleeper;

    public DirectoryHttpTransport(OkHttpClient httpClient) {
        this(httpClient, defaultSleeper());
    }

    public DirectoryHttpTransport(OkHttpClient httpClient, BackoffSleeper sleeper) {
        if (httpClient == null) {
            throw new IllegalArgumentException("httpClient is required");
        }
        this.httpClient = httpClient;
        this.objectMapper = new ObjectMapper();
        this.sleeper = sleeper == null ? defaultSleeper() : sleeper;
    }

    public static OkHttpClient createDefaultClient(long connectTimeoutMs, long readTimeoutMs) {
        return new OkHttpClient.Builder()
                .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .build();
    }

    public OkHttpClient getHttpClient() {
        return httpClient;
    }

    public ObjectMapper getObjectMapper() {
        return objectMapper;
    }

    public JsonNode getJson(TenantDirectoryConfig config,
                            HttpUrl url,
                            Map<String, String> headers,
                            RateLimitChecker rateLimitChecker) {
        Request.Builder builder = new Request.Builder().url(url).get();
        applyHeaders(builder, headers);
        return executeWithRetry(config, builder.build(), rateLimitChecker);
    }

    public JsonNode postJson(TenantDirectoryConfig config,
                             HttpUrl url,
                             Map<String, String> headers,
                             Object bodyPayload,
                             RateLimitChecker rateLimitChecker) {
        String json;
        try {
            json = objectMapper.writeValueAsString(bodyPayload);
        } catch (IOException error) {
            throw new DirectorySyncException(
                    DirectorySyncException.ERROR_API_ERROR,
                    config.getTenantId(),
                    0,
                    "failed to serialize request body for " + sanitizeUrl(url),
                    error);
        }
        RequestBody body = RequestBody.create(json.getBytes(StandardCharsets.UTF_8), JSON_MEDIA_TYPE);
        Request.Builder builder = new Request.Builder().url(url).post(body);
        applyHeaders(builder, headers);
        return executeWithRetry(config, builder.build(), rateLimitChecker);
    }

    private JsonNode executeWithRetry(TenantDirectoryConfig config,
                                      Request request,
                                      RateLimitChecker rateLimitChecker) {
        int maxRetries = config.getMaxRetries();
        String safeUrl = sanitizeUrl(request.url());
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try (Response response = httpClient.newCall(request).execute()) {
                int code = response.code();
                String rawBody = readBody(response);

                if (code == 429) {
                    if (attempt < maxRetries) {
                        long waitMs = computeBackoffMs(config.getInitialBackoffMs(), attempt,
                                response.header("Retry-After"));
                        LOG.warn("Directory API rate limited (HTTP 429) for tenant={} url={} attempt={}/{}, retrying in {}ms",
                                config.getTenantId(), safeUrl, Integer.valueOf(attempt + 1),
                                Integer.valueOf(maxRetries + 1), Long.valueOf(waitMs));
                        sleep(waitMs, config.getTenantId());
                        continue;
                    }
                    throw new DirectorySyncException(
                            DirectorySyncException.ERROR_RATE_LIMITED,
                            config.getTenantId(),
                            429,
                            "directory API rate limited (HTTP 429) after " + (maxRetries + 1)
                                    + " attempts for tenant '" + config.getTenantId() + "' at " + safeUrl);
                }

                if (code < 200 || code >= 300) {
                    throw new DirectorySyncException(
                            DirectorySyncException.ERROR_HTTP_ERROR,
                            config.getTenantId(),
                            code,
                            "directory API returned HTTP " + code + " for tenant '"
                                    + config.getTenantId() + "' at " + safeUrl);
                }

                JsonNode root = parseJson(rawBody, config.getTenantId(), safeUrl, code);
                if (rateLimitChecker != null && rateLimitChecker.isRateLimited(root)) {
                    if (attempt < maxRetries) {
                        long waitMs = computeBackoffMs(config.getInitialBackoffMs(), attempt, null);
                        LOG.warn("Directory API rate limited (platform code) for tenant={} url={} attempt={}/{}, retrying in {}ms",
                                config.getTenantId(), safeUrl, Integer.valueOf(attempt + 1),
                                Integer.valueOf(maxRetries + 1), Long.valueOf(waitMs));
                        sleep(waitMs, config.getTenantId());
                        continue;
                    }
                    throw new DirectorySyncException(
                            DirectorySyncException.ERROR_RATE_LIMITED,
                            config.getTenantId(),
                            code,
                            "directory API rate limited by platform after " + (maxRetries + 1)
                                    + " attempts for tenant '" + config.getTenantId() + "' at " + safeUrl);
                }
                return root;
            } catch (DirectorySyncException error) {
                throw error;
            } catch (IOException error) {
                throw new DirectorySyncException(
                        DirectorySyncException.ERROR_HTTP_ERROR,
                        config.getTenantId(),
                        0,
                        "network failure calling directory API for tenant '" + config.getTenantId()
                                + "' at " + safeUrl + ": " + sanitizeErrorText(error.getMessage()),
                        error);
            }
        }
        throw new DirectorySyncException(
                DirectorySyncException.ERROR_RATE_LIMITED,
                config.getTenantId(),
                429,
                "directory API retries exhausted for tenant '" + config.getTenantId() + "' at " + safeUrl);
    }

    private JsonNode parseJson(String rawBody, String tenantId, String safeUrl, int httpCode) {
        if (rawBody == null || rawBody.trim().isEmpty()) {
            throw new DirectorySyncException(
                    DirectorySyncException.ERROR_API_ERROR,
                    tenantId,
                    httpCode,
                    "directory API returned empty response body for tenant '" + tenantId + "' at " + safeUrl);
        }
        try {
            return objectMapper.readTree(rawBody);
        } catch (IOException error) {
            throw new DirectorySyncException(
                    DirectorySyncException.ERROR_API_ERROR,
                    tenantId,
                    httpCode,
                    "directory API returned invalid JSON for tenant '" + tenantId + "' at " + safeUrl,
                    error);
        }
    }

    private static String readBody(Response response) throws IOException {
        ResponseBody body = response.body();
        return body == null ? "" : body.string();
    }

    private void sleep(long waitMs, String tenantId) {
        if (waitMs <= 0L) {
            return;
        }
        try {
            sleeper.sleep(waitMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new DirectorySyncException(
                    DirectorySyncException.ERROR_RATE_LIMITED,
                    tenantId,
                    429,
                    "directory sync interrupted during rate-limit backoff for tenant '" + tenantId + "'",
                    interrupted);
        }
    }

    static long computeBackoffMs(long initialBackoffMs, int attempt, String retryAfterHeader) {
        if (retryAfterHeader != null && !retryAfterHeader.trim().isEmpty()) {
            try {
                long seconds = Long.parseLong(retryAfterHeader.trim());
                if (seconds >= 0L) {
                    long headerMs = seconds * 1000L;
                    if (initialBackoffMs == 0L) {
                        return 0L;
                    }
                    return Math.min(headerMs, MAX_BACKOFF_MS);
                }
            } catch (NumberFormatException ignored) {
                // Fall back to exponential backoff.
            }
        }
        if (initialBackoffMs <= 0L) {
            return 0L;
        }
        long shift = Math.min(attempt, 10);
        long computed = initialBackoffMs * (1L << shift);
        return Math.min(computed, MAX_BACKOFF_MS);
    }

    /** Strips sensitive query parameter values before logging or placing a URL into an exception. */
    public static String sanitizeUrl(HttpUrl url) {
        if (url == null) {
            return "";
        }
        if (url.querySize() == 0) {
            return url.toString();
        }
        HttpUrl.Builder sanitized = url.newBuilder().query(null);
        for (int i = 0; i < url.querySize(); i++) {
            String name = url.queryParameterName(i);
            String value = url.queryParameterValue(i);
            if (SENSITIVE_QUERY_KEYS.contains(name.toLowerCase(Locale.ROOT))) {
                sanitized.addQueryParameter(name, "***");
            } else {
                sanitized.addQueryParameter(name, value);
            }
        }
        return sanitized.build().toString();
    }

    private static String sanitizeErrorText(String message) {
        if (message == null) {
            return "unknown I/O error";
        }
        return message.replaceAll("(?i)(appsecret|app_secret|corpsecret|access_token|secret)=[^&\\s]+", "$1=***");
    }

    private static void applyHeaders(Request.Builder builder, Map<String, String> headers) {
        if (headers == null) {
            return;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                builder.header(entry.getKey(), entry.getValue());
            }
        }
    }

    private static BackoffSleeper defaultSleeper() {
        return new BackoffSleeper() {
            @Override
            public void sleep(long millis) throws InterruptedException {
                Thread.sleep(millis);
            }
        };
    }

    public interface RateLimitChecker {
        boolean isRateLimited(JsonNode root);
    }

    public interface BackoffSleeper {
        void sleep(long millis) throws InterruptedException;
    }
}
