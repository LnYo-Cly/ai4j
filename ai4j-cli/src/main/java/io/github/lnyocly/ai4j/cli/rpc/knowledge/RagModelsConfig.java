package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.config.OllamaConfig;
import io.github.lnyocly.ai4j.config.OpenAiConfig;
import io.github.lnyocly.ai4j.platform.ollama.embedding.OllamaEmbeddingService;
import io.github.lnyocly.ai4j.platform.openai.embedding.OpenAiEmbeddingService;
import io.github.lnyocly.ai4j.platform.standard.rerank.StandardRerankService;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IRerankService;
import okhttp3.OkHttpClient;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Optional Embedding and Reranker model configuration stored under {@code settings.ragModels}.
 *
 * <p>When no embedding model is configured, local knowledge bases automatically operate in
 * pure BM25 lexical mode without blocking creation, ingestion, or search.</p>
 */
public final class RagModelsConfig {

    private static final Pattern ENV_REF_PATTERN = Pattern.compile("^\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\}$");

    private final EmbeddingConfig embedding;
    private final RerankerConfig reranker;

    public RagModelsConfig(EmbeddingConfig embedding, RerankerConfig reranker) {
        this.embedding = embedding == null ? EmbeddingConfig.empty() : embedding;
        this.reranker = reranker == null ? RerankerConfig.empty() : reranker;
    }

    public static RagModelsConfig empty() {
        return new RagModelsConfig(EmbeddingConfig.empty(), RerankerConfig.empty());
    }

    public EmbeddingConfig getEmbedding() {
        return embedding;
    }

    public RerankerConfig getReranker() {
        return reranker;
    }

    public boolean isEmbeddingConfigured() {
        return embedding != null && !isBlank(embedding.getModel());
    }

    public boolean isRerankerConfigured() {
        return reranker != null && reranker.isEnabled() && !isBlank(reranker.getModel());
    }

    public IEmbeddingService createEmbeddingService(Map<String, String> env) {
        if (!isEmbeddingConfigured()) {
            return null;
        }
        String provider = normalizeProvider(embedding.getProvider());
        String baseUrl = resolveBaseUrl(provider, embedding.getBaseUrl(), false);
        String apiKey = resolveSecret(embedding.getApiKey(), embedding.getApiKeyRef(), provider, env);
        OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(15L, TimeUnit.SECONDS)
                .readTimeout(60L, TimeUnit.SECONDS)
                .writeTimeout(60L, TimeUnit.SECONDS)
                .build();
        Configuration cfg = new Configuration();
        cfg.setOkHttpClient(client);
        if ("ollama".equals(provider)) {
            OllamaConfig ollama = new OllamaConfig();
            ollama.setApiHost(baseUrl);
            if (apiKey != null) {
                ollama.setApiKey(apiKey);
            }
            cfg.setOllamaConfig(ollama);
            return new OllamaEmbeddingService(cfg, ollama);
        }
        OpenAiConfig openAi = new OpenAiConfig();
        openAi.setApiHost(baseUrl);
        openAi.setApiKey(apiKey == null ? "" : apiKey);
        cfg.setOpenAiConfig(openAi);
        return new OpenAiEmbeddingService(cfg, openAi);
    }

    public IRerankService createRerankService(Map<String, String> env) {
        if (!isRerankerConfigured()) {
            return null;
        }
        String provider = normalizeProvider(reranker.getProvider());
        String baseUrl = resolveBaseUrl(provider, reranker.getBaseUrl(), true);
        String apiKey = resolveSecret(reranker.getApiKey(), reranker.getApiKeyRef(), provider, env);
        String rerankPath = resolveRerankPath(provider, baseUrl);
        OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(15L, TimeUnit.SECONDS)
                .readTimeout(45L, TimeUnit.SECONDS)
                .writeTimeout(45L, TimeUnit.SECONDS)
                .build();
        return new StandardRerankService(client, baseUrl, apiKey, rerankPath);
    }

    public static Map<String, Object> createDefaultSectionMap() {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        Map<String, Object> emb = new LinkedHashMap<String, Object>();
        emb.put("provider", "");
        emb.put("model", "");
        emb.put("baseUrl", "");
        emb.put("apiKeyRef", "");
        emb.put("apiKey", "");
        emb.put("dimensions", null);
        root.put("embedding", emb);

        Map<String, Object> rerank = new LinkedHashMap<String, Object>();
        rerank.put("enabled", Boolean.FALSE);
        rerank.put("provider", "");
        rerank.put("model", "");
        rerank.put("baseUrl", "");
        rerank.put("apiKeyRef", "");
        rerank.put("apiKey", "");
        root.put("reranker", rerank);
        return root;
    }

    @SuppressWarnings("unchecked")
    public static void mergePatch(Map<String, Object> target, Map<String, Object> patch) {
        if (target == null) {
            return;
        }
        ensureStructure(target);
        if (patch == null || patch.isEmpty()) {
            return;
        }
        Object rawEmb = patch.get("embedding");
        if (rawEmb instanceof Map) {
            mergeEmbeddingMap((Map<String, Object>) target.get("embedding"), (Map<?, ?>) rawEmb);
        }
        Object rawRerank = patch.get("reranker");
        if (rawRerank instanceof Map) {
            mergeRerankerMap((Map<String, Object>) target.get("reranker"), (Map<?, ?>) rawRerank);
        }
    }

    @SuppressWarnings("unchecked")
    public static void ensureStructure(Map<String, Object> section) {
        if (section == null) {
            return;
        }
        Map<String, Object> defaults = createDefaultSectionMap();
        if (!(section.get("embedding") instanceof Map)) {
            section.put("embedding", defaults.get("embedding"));
        } else {
            Map<String, Object> emb = new LinkedHashMap<String, Object>((Map<String, Object>) defaults.get("embedding"));
            mergeEmbeddingMap(emb, (Map<?, ?>) section.get("embedding"));
            section.put("embedding", emb);
        }
        if (!(section.get("reranker") instanceof Map)) {
            section.put("reranker", defaults.get("reranker"));
        } else {
            Map<String, Object> rr = new LinkedHashMap<String, Object>((Map<String, Object>) defaults.get("reranker"));
            mergeRerankerMap(rr, (Map<?, ?>) section.get("reranker"));
            section.put("reranker", rr);
        }
    }

    public static RagModelsConfig fromSectionMap(Map<String, Object> section) {
        if (section == null || section.isEmpty()) {
            return empty();
        }
        Map<?, ?> embMap = section.get("embedding") instanceof Map ? (Map<?, ?>) section.get("embedding") : null;
        Map<?, ?> rrMap = section.get("reranker") instanceof Map ? (Map<?, ?>) section.get("reranker") : null;
        EmbeddingConfig emb = embMap == null
                ? EmbeddingConfig.empty()
                : new EmbeddingConfig(
                        strOrEmpty(embMap.get("provider")),
                        strOrEmpty(embMap.get("model")),
                        strOrEmpty(embMap.get("baseUrl")),
                        strOrEmpty(embMap.get("apiKeyRef")),
                        strOrEmpty(embMap.get("apiKey")),
                        parsePositiveInt(embMap.get("dimensions"))
                );
        RerankerConfig rr = rrMap == null
                ? RerankerConfig.empty()
                : new RerankerConfig(
                        parseBoolean(rrMap.get("enabled")),
                        strOrEmpty(rrMap.get("provider")),
                        strOrEmpty(rrMap.get("model")),
                        strOrEmpty(rrMap.get("baseUrl")),
                        strOrEmpty(rrMap.get("apiKeyRef")),
                        strOrEmpty(rrMap.get("apiKey"))
                );
        return new RagModelsConfig(emb, rr);
    }

    private static void mergeEmbeddingMap(Map<String, Object> dst, Map<?, ?> src) {
        if (src.containsKey("provider")) dst.put("provider", strOrEmpty(src.get("provider")));
        if (src.containsKey("model")) dst.put("model", strOrEmpty(src.get("model")));
        if (src.containsKey("baseUrl")) dst.put("baseUrl", strOrEmpty(src.get("baseUrl")));
        if (src.containsKey("apiKeyRef")) dst.put("apiKeyRef", strOrEmpty(src.get("apiKeyRef")));
        if (src.containsKey("apiKey")) dst.put("apiKey", strOrEmpty(src.get("apiKey")));
        if (src.containsKey("dimensions")) dst.put("dimensions", parsePositiveInt(src.get("dimensions")));
    }

    private static void mergeRerankerMap(Map<String, Object> dst, Map<?, ?> src) {
        if (src.containsKey("enabled")) dst.put("enabled", Boolean.valueOf(parseBoolean(src.get("enabled"))));
        if (src.containsKey("provider")) dst.put("provider", strOrEmpty(src.get("provider")));
        if (src.containsKey("model")) dst.put("model", strOrEmpty(src.get("model")));
        if (src.containsKey("baseUrl")) dst.put("baseUrl", strOrEmpty(src.get("baseUrl")));
        if (src.containsKey("apiKeyRef")) dst.put("apiKeyRef", strOrEmpty(src.get("apiKeyRef")));
        if (src.containsKey("apiKey")) dst.put("apiKey", strOrEmpty(src.get("apiKey")));
    }

    public static String resolveSecret(String rawApiKey, String apiKeyRef, String provider, Map<String, String> env) {
        String key = resolvePlaceholderOrLiteral(rawApiKey, env);
        if (!isBlank(key)) {
            return key;
        }
        String ref = trimToNull(apiKeyRef);
        if (ref != null) {
            String fromPlaceholder = resolvePlaceholderOrLiteral(ref, env);
            if (!isBlank(fromPlaceholder) && !fromPlaceholder.equals(ref)) {
                return fromPlaceholder;
            }
            String fromEnv = lookupEnv(ref, env);
            if (!isBlank(fromEnv)) {
                return fromEnv;
            }
        }
        if ("openai".equals(provider)) {
            return lookupEnv("OPENAI_API_KEY", env);
        }
        if ("jina".equals(provider)) {
            return lookupEnv("JINA_API_KEY", env);
        }
        if ("siliconflow".equals(provider)) {
            return lookupEnv("SILICONFLOW_API_KEY", env);
        }
        if ("dashscope".equals(provider) || "qwen".equals(provider)) {
            return lookupEnv("DASHSCOPE_API_KEY", env);
        }
        if ("zhipu".equals(provider)) {
            return lookupEnv("ZHIPU_API_KEY", env);
        }
        return null;
    }

    public static String resolvePlaceholderOrLiteral(String value, Map<String, String> env) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            return null;
        }
        Matcher matcher = ENV_REF_PATTERN.matcher(trimmed);
        if (matcher.matches()) {
            return lookupEnv(matcher.group(1), env);
        }
        return trimmed;
    }

    private static String lookupEnv(String varName, Map<String, String> env) {
        if (isBlank(varName)) {
            return null;
        }
        if (env != null) {
            String v = trimToNull(env.get(varName));
            if (v != null) {
                return v;
            }
        }
        return trimToNull(System.getenv(varName));
    }

    private static String normalizeProvider(String provider) {
        return isBlank(provider) ? "openai" : provider.trim().toLowerCase(Locale.ROOT);
    }

    private static String resolveBaseUrl(String provider, String configured, boolean rerank) {
        String trimmed = trimToNull(configured);
        if (trimmed != null) {
            return trimmed;
        }
        if ("ollama".equals(provider)) {
            return "http://127.0.0.1:11434/";
        }
        if ("jina".equals(provider)) {
            return "https://api.jina.ai/";
        }
        if ("siliconflow".equals(provider)) {
            return "https://api.siliconflow.cn/";
        }
        if ("dashscope".equals(provider) || "qwen".equals(provider)) {
            return "https://dashscope.aliyuncs.com/compatible-mode/";
        }
        if ("zhipu".equals(provider)) {
            return "https://open.bigmodel.cn/api/paas/";
        }
        return rerank ? "https://api.jina.ai/" : "https://api.openai.com/";
    }

    private static String resolveRerankPath(String provider, String baseUrl) {
        String lower = baseUrl == null ? "" : baseUrl.toLowerCase(Locale.ROOT);
        if (lower.endsWith("/rerank") || lower.endsWith("/v1/rerank")) {
            return "";
        }
        if ("ollama".equals(provider)) {
            return "api/rerank";
        }
        return "v1/rerank";
    }

    private static String strOrEmpty(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static boolean parseBoolean(Object value) {
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value).trim());
    }

    private static Integer parsePositiveInt(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            int n = ((Number) value).intValue();
            return n > 0 ? Integer.valueOf(n) : null;
        }
        String s = String.valueOf(value).trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            int n = Integer.parseInt(s);
            return n > 0 ? Integer.valueOf(n) : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public static final class EmbeddingConfig {
        private final String provider;
        private final String model;
        private final String baseUrl;
        private final String apiKeyRef;
        private final String apiKey;
        private final Integer dimensions;

        public EmbeddingConfig(String provider, String model, String baseUrl, String apiKeyRef, String apiKey, Integer dimensions) {
            this.provider = provider == null ? "" : provider.trim();
            this.model = model == null ? "" : model.trim();
            this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
            this.apiKeyRef = apiKeyRef == null ? "" : apiKeyRef.trim();
            this.apiKey = apiKey == null ? "" : apiKey.trim();
            this.dimensions = dimensions;
        }

        public static EmbeddingConfig empty() {
            return new EmbeddingConfig("", "", "", "", "", null);
        }

        public String getProvider() { return provider; }
        public String getModel() { return model; }
        public String getBaseUrl() { return baseUrl; }
        public String getApiKeyRef() { return apiKeyRef; }
        public String getApiKey() { return apiKey; }
        public Integer getDimensions() { return dimensions; }
    }

    public static final class RerankerConfig {
        private final boolean enabled;
        private final String provider;
        private final String model;
        private final String baseUrl;
        private final String apiKeyRef;
        private final String apiKey;

        public RerankerConfig(boolean enabled, String provider, String model, String baseUrl, String apiKeyRef, String apiKey) {
            this.enabled = enabled;
            this.provider = provider == null ? "" : provider.trim();
            this.model = model == null ? "" : model.trim();
            this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
            this.apiKeyRef = apiKeyRef == null ? "" : apiKeyRef.trim();
            this.apiKey = apiKey == null ? "" : apiKey.trim();
        }

        public static RerankerConfig empty() {
            return new RerankerConfig(false, "", "", "", "", "");
        }

        public boolean isEnabled() { return enabled; }
        public String getProvider() { return provider; }
        public String getModel() { return model; }
        public String getBaseUrl() { return baseUrl; }
        public String getApiKeyRef() { return apiKeyRef; }
        public String getApiKey() { return apiKey; }
    }
}
