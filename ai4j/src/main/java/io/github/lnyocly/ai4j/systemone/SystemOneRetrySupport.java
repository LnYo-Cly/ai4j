package io.github.lnyocly.ai4j.systemone;

import io.github.lnyocly.ai4j.exception.AiHttpException;
import io.github.lnyocly.ai4j.exception.AiRateLimitException;
import io.github.lnyocly.ai4j.exception.AiServerErrorException;
import io.github.lnyocly.ai4j.exception.AiTimeoutException;
import io.github.lnyocly.ai4j.platform.anthropic.errors.AnthropicApiException;
import io.github.lnyocly.ai4j.transport.OkHttpModelTransport;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Package-private HTTP client derivation, bounded retry, and error-redaction helpers
 * shared across System One vendor adapters.
 */
final class SystemOneRetrySupport {

    private static final long BASE_RETRY_BACKOFF_MS = 100L;
    private static final long MAX_RETRY_BACKOFF_MS = 500L;

    private SystemOneRetrySupport() {
    }

    static OkHttpClient deriveClient(OkHttpClient baseClient,
                                     int timeoutMs,
                                     final Map<String, String> extraHeaders,
                                     final boolean rewritePerplexityPath) {
        OkHttpClient source = baseClient == null ? new OkHttpClient() : baseClient;
        long effectiveTimeout = timeoutMs > 0 ? timeoutMs : SystemOneProviderSpec.DEFAULT_REQUEST_TIMEOUT_MS;
        OkHttpClient.Builder builder = source.newBuilder()
                .connectTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                .readTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                .writeTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                .callTimeout(effectiveTimeout, TimeUnit.MILLISECONDS);
        if ((extraHeaders != null && !extraHeaders.isEmpty()) || rewritePerplexityPath) {
            builder.addInterceptor(new Interceptor() {
                @Override
                public Response intercept(Chain chain) throws IOException {
                    Request original = chain.request();
                    Request.Builder reqBuilder = original.newBuilder();
                    if (rewritePerplexityPath) {
                        HttpUrl url = original.url();
                        String encodedPath = url.encodedPath();
                        if (encodedPath.endsWith("/v1/chat/completions")) {
                            String rewritten = encodedPath.substring(0, encodedPath.length() - "/v1/chat/completions".length())
                                    + "/chat/completions";
                            reqBuilder.url(url.newBuilder().encodedPath(rewritten).build());
                        }
                        if ("api.perplexity.ai".equalsIgnoreCase(url.host()) && original.header("X-Pplx-Integration") == null) {
                            reqBuilder.header("X-Pplx-Integration", "ai4j");
                        }
                    }
                    if (extraHeaders != null) {
                        for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                            if (original.header(entry.getKey()) == null) {
                                reqBuilder.header(entry.getKey(), entry.getValue());
                            }
                        }
                    }
                    return chain.proceed(reqBuilder.build());
                }
            });
        }
        return builder.build();
    }

    static <T> T executeWithRetry(int maxRetries, RetryableCall<T> call) throws Exception {
        int retries = Math.max(0, Math.min(maxRetries, SystemOneProviderSpec.MAX_ALLOWED_RETRIES));
        int attempt = 0;
        while (true) {
            try {
                return call.run();
            } catch (Exception error) {
                if (attempt >= retries || !isRetryable(error)) {
                    throw error;
                }
                attempt++;
                sleepBackoff(attempt);
            }
        }
    }

    static boolean isRetryable(Throwable error) {
        if (error == null) {
            return false;
        }
        if (error instanceof IOException || error instanceof OkHttpModelTransport.ModelTransportIOException) {
            return true;
        }
        if (error instanceof AiRateLimitException
                || error instanceof AiTimeoutException
                || error instanceof AiServerErrorException) {
            return true;
        }
        if (error instanceof AiHttpException) {
            int code = ((AiHttpException) error).getStatusCode();
            return code == 408 || code == 429 || code >= 500;
        }
        if (error instanceof AnthropicApiException) {
            int status = ((AnthropicApiException) error).getStatus();
            return status == 408 || status == 429 || status >= 500;
        }
        return false;
    }

    static int extractStatusCode(Throwable error) {
        if (error instanceof AiHttpException) {
            return ((AiHttpException) error).getStatusCode();
        }
        if (error instanceof AnthropicApiException) {
            return ((AnthropicApiException) error).getStatus();
        }
        return 0;
    }

    static String redactSecret(String text, String secret) {
        if (text == null || text.trim().isEmpty()) {
            return "unknown error";
        }
        String sanitized = text.trim();
        if (secret != null && !secret.trim().isEmpty()) {
            sanitized = sanitized.replace(secret.trim(), "***");
        }
        return sanitized;
    }

    static String stripTrailingSlash(String value) {
        String s = value == null ? "" : value.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    static String stripTrailingSegment(String baseUrl, String segment) {
        String clean = stripTrailingSlash(baseUrl);
        if (clean.endsWith(segment)) {
            return clean.substring(0, clean.length() - segment.length());
        }
        return clean;
    }

    private static void sleepBackoff(int attempt) throws InterruptedException {
        long delayMs = Math.min(BASE_RETRY_BACKOFF_MS * attempt, MAX_RETRY_BACKOFF_MS);
        Thread.sleep(delayMs);
    }

    interface RetryableCall<T> {
        T run() throws Exception;
    }
}
