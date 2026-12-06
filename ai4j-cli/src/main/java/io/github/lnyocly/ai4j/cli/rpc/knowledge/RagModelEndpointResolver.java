package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.network.UrlUtils;

import java.net.URI;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Normalizes Embedding and Reranker endpoint URLs across OpenAI-compatible, Ollama, OpenRouter,
 * Gemini, Zhipu, DashScope, Jina, SiliconFlow, and version-suffixed custom gateways so paths like
 * {@code /v1/v1/embeddings}, {@code /v4/v1/embeddings}, or {@code /v1/v1/rerank} are never produced.
 */
public final class RagModelEndpointResolver {

    private static final Pattern VERSIONED_API_SUFFIX = Pattern.compile(
            ".*/v\\d+(?:(?:alpha|beta)\\d*)?(?:/openai)?$",
            Pattern.CASE_INSENSITIVE
    );

    private RagModelEndpointResolver() {
    }

    public static String normalizeProvider(String provider) {
        if (isBlank(provider)) {
            return "openai";
        }
        String lower = provider.trim().toLowerCase(Locale.ROOT);
        if ("qwen".equals(lower) || "bailian".equals(lower)) {
            return "dashscope";
        }
        return lower;
    }

    public static String defaultBaseUrl(String normalizedProvider, boolean rerank) {
        if ("ollama".equals(normalizedProvider)) {
            return "http://127.0.0.1:11434/";
        }
        if ("jina".equals(normalizedProvider)) {
            return "https://api.jina.ai/";
        }
        if ("siliconflow".equals(normalizedProvider)) {
            return "https://api.siliconflow.cn/";
        }
        if ("dashscope".equals(normalizedProvider)) {
            return "https://dashscope.aliyuncs.com/compatible-mode/";
        }
        if ("zhipu".equals(normalizedProvider)) {
            return "https://open.bigmodel.cn/api/paas/v4/";
        }
        if ("openrouter".equals(normalizedProvider)) {
            return "https://openrouter.ai/api/v1/";
        }
        if ("gemini".equals(normalizedProvider)) {
            return "https://generativelanguage.googleapis.com/v1beta/openai/";
        }
        return rerank ? "https://api.jina.ai/" : "https://api.openai.com/";
    }

    public static ResolvedEndpoint resolveEmbeddingEndpoint(String rawProvider, String configuredBaseUrl, String apiKey) {
        String provider = normalizeProvider(rawProvider);
        String base = isBlank(configuredBaseUrl) ? defaultBaseUrl(provider, false) : configuredBaseUrl.trim();
        String noSlash = stripTrailingSlashes(base);
        String urlPath = extractPathNoTrailingSlash(noSlash);
        String lowerPath = urlPath.toLowerCase(Locale.ROOT);

        if ("ollama".equals(provider)) {
            if (lowerPath.endsWith("/api/embed")) {
                return new ResolvedEndpoint(provider, stripSuffix(noSlash, "/api/embed") + "/", "api/embed", apiKey);
            }
            if (lowerPath.endsWith("/api/embeddings")) {
                return new ResolvedEndpoint(provider, stripSuffix(noSlash, "/api/embeddings") + "/", "api/embeddings", apiKey);
            }
            if (lowerPath.endsWith("/api")) {
                return new ResolvedEndpoint(provider, noSlash + "/", "embed", apiKey);
            }
            if (lowerPath.endsWith("/v1/embeddings")) {
                return new ResolvedEndpoint(provider, stripSuffix(noSlash, "/v1/embeddings") + "/", "api/embed", apiKey);
            }
            if (lowerPath.endsWith("/v1")) {
                return new ResolvedEndpoint(provider, stripSuffix(noSlash, "/v1") + "/", "api/embed", apiKey);
            }
            return new ResolvedEndpoint(provider, noSlash + "/", "api/embed", apiKey);
        }

        if (lowerPath.endsWith("/embeddings")) {
            return new ResolvedEndpoint(provider, stripSuffix(noSlash, "/embeddings") + "/", "embeddings", apiKey);
        }
        if ("zhipu".equals(provider) && lowerPath.endsWith("/api/paas")) {
            return new ResolvedEndpoint(provider, noSlash + "/v4/", "embeddings", apiKey);
        }
        if (hasVersionedApiSuffix(lowerPath)) {
            return new ResolvedEndpoint(provider, noSlash + "/", "embeddings", apiKey);
        }
        return new ResolvedEndpoint(provider, noSlash + "/", "v1/embeddings", apiKey);
    }

    public static ResolvedEndpoint resolveRerankEndpoint(String rawProvider, String configuredBaseUrl, String apiKey) {
        String provider = normalizeProvider(rawProvider);
        String base = isBlank(configuredBaseUrl) ? defaultBaseUrl(provider, true) : configuredBaseUrl.trim();
        String noSlash = stripTrailingSlashes(base);
        String urlPath = extractPathNoTrailingSlash(noSlash);
        String lowerPath = urlPath.toLowerCase(Locale.ROOT);

        if ("ollama".equals(provider)) {
            if (lowerPath.endsWith("/api/rerank")) {
                return new ResolvedEndpoint(provider, stripSuffix(noSlash, "/api/rerank") + "/", "api/rerank", apiKey);
            }
            if (lowerPath.endsWith("/rerank")) {
                return new ResolvedEndpoint(provider, stripSuffix(noSlash, "/rerank") + "/", "rerank", apiKey);
            }
            if (lowerPath.endsWith("/api")) {
                return new ResolvedEndpoint(provider, noSlash + "/", "rerank", apiKey);
            }
            return new ResolvedEndpoint(provider, noSlash + "/", "api/rerank", apiKey);
        }

        if (lowerPath.endsWith("/rerank")) {
            return new ResolvedEndpoint(provider, stripSuffix(noSlash, "/rerank") + "/", "rerank", apiKey);
        }
        if ("zhipu".equals(provider) && lowerPath.endsWith("/api/paas")) {
            return new ResolvedEndpoint(provider, noSlash + "/v4/", "rerank", apiKey);
        }
        if (hasVersionedApiSuffix(lowerPath)) {
            return new ResolvedEndpoint(provider, noSlash + "/", "rerank", apiKey);
        }
        return new ResolvedEndpoint(provider, noSlash + "/", "v1/rerank", apiKey);
    }

    static boolean hasVersionedApiSuffix(String lowerPath) {
        return lowerPath != null && !lowerPath.isEmpty() && VERSIONED_API_SUFFIX.matcher(lowerPath).matches();
    }

    private static String extractPathNoTrailingSlash(String urlNoTrailingSlash) {
        if (isBlank(urlNoTrailingSlash)) {
            return "";
        }
        try {
            URI uri = URI.create(urlNoTrailingSlash);
            String path = uri.getPath();
            if (path == null) {
                return "";
            }
            return stripTrailingSlashes(path);
        } catch (IllegalArgumentException ignored) {
            int schemeIdx = urlNoTrailingSlash.indexOf("://");
            int pathStart = schemeIdx >= 0
                    ? urlNoTrailingSlash.indexOf('/', schemeIdx + 3)
                    : urlNoTrailingSlash.indexOf('/');
            return pathStart < 0 ? "" : stripTrailingSlashes(urlNoTrailingSlash.substring(pathStart));
        }
    }

    private static String stripSuffix(String value, String suffix) {
        if (value == null || suffix == null || value.length() < suffix.length()) {
            return value == null ? "" : value;
        }
        return stripTrailingSlashes(value.substring(0, value.length() - suffix.length()));
    }

    private static String stripTrailingSlashes(String value) {
        if (value == null) {
            return "";
        }
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public static final class ResolvedEndpoint {
        public final String provider;
        public final String apiHost;
        public final String path;
        public final String apiKey;

        ResolvedEndpoint(String provider, String apiHost, String path, String apiKey) {
            this.provider = provider == null ? "" : provider;
            this.apiHost = apiHost == null ? "" : apiHost;
            this.path = path == null ? "" : path;
            this.apiKey = apiKey == null ? "" : apiKey;
        }

        public String fullUrl() {
            return UrlUtils.concatUrl(apiHost, path);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ResolvedEndpoint)) {
                return false;
            }
            ResolvedEndpoint that = (ResolvedEndpoint) o;
            return Objects.equals(provider, that.provider)
                    && Objects.equals(apiHost, that.apiHost)
                    && Objects.equals(path, that.path)
                    && Objects.equals(apiKey, that.apiKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(provider, apiHost, path, apiKey);
        }
    }
}
