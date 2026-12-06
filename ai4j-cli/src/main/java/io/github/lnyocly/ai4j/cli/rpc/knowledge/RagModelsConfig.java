package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.config.OllamaConfig;
import io.github.lnyocly.ai4j.config.OpenAiConfig;
import io.github.lnyocly.ai4j.platform.ollama.embedding.OllamaEmbeddingService;
import io.github.lnyocly.ai4j.platform.openai.embedding.OpenAiEmbeddingService;
import io.github.lnyocly.ai4j.platform.standard.rerank.StandardRerankService;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IRerankService;
import okhttp3.OkHttpClient;

import java.io.Closeable;
import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Optional Embedding, Reranker, and Knowledge Wiki Compiler model configuration stored under
 * {@code settings.ragModels}.
 *
 * <p>When no embedding model is configured, local knowledge bases automatically operate in
 * pure BM25F lexical mode without blocking creation, ingestion, or search.</p>
 */
public final class RagModelsConfig {

    private static final Pattern ENV_REF_PATTERN = Pattern.compile("^\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\}$");

    private final EmbeddingConfig embedding;
    private final RerankerConfig reranker;
    private final String wikiCompilerModel;

    public RagModelsConfig(EmbeddingConfig embedding, RerankerConfig reranker) {
        this(embedding, reranker, "");
    }

    public RagModelsConfig(EmbeddingConfig embedding, RerankerConfig reranker, String wikiCompilerModel) {
        this.embedding = embedding == null ? EmbeddingConfig.empty() : embedding;
        this.reranker = reranker == null ? RerankerConfig.empty() : reranker;
        this.wikiCompilerModel = wikiCompilerModel == null ? "" : wikiCompilerModel.trim();
    }

    public static RagModelsConfig empty() {
        return new RagModelsConfig(EmbeddingConfig.empty(), RerankerConfig.empty(), "");
    }

    public EmbeddingConfig getEmbedding() {
        return embedding;
    }

    public RerankerConfig getReranker() {
        return reranker;
    }

    public String getWikiCompilerModel() {
        return wikiCompilerModel;
    }

    public boolean hasWikiCompilerModel() {
        return !isBlank(wikiCompilerModel);
    }

    public boolean isEmbeddingConfigured() {
        return embedding != null && !isBlank(embedding.getModel());
    }

    public boolean isRerankerConfigured() {
        return reranker != null && reranker.isEnabled() && !isBlank(reranker.getModel());
    }

    public boolean sameEmbeddingConfig(RagModelsConfig other) {
        if (this == other) {
            return true;
        }
        if (other == null) {
            return false;
        }
        EmbeddingConfig a = this.embedding;
        EmbeddingConfig b = other.embedding;
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return Objects.equals(a.provider, b.provider)
                && Objects.equals(a.model, b.model)
                && Objects.equals(a.baseUrl, b.baseUrl)
                && Objects.equals(a.apiKeyRef, b.apiKeyRef)
                && Objects.equals(a.apiKey, b.apiKey)
                && Objects.equals(a.dimensions, b.dimensions)
                && Objects.equals(a.reuseProviderProfile, b.reuseProviderProfile);
    }

    public boolean sameRerankerConfig(RagModelsConfig other) {
        if (this == other) {
            return true;
        }
        if (other == null) {
            return false;
        }
        RerankerConfig a = this.reranker;
        RerankerConfig b = other.reranker;
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.enabled == b.enabled
                && Objects.equals(a.provider, b.provider)
                && Objects.equals(a.model, b.model)
                && Objects.equals(a.baseUrl, b.baseUrl)
                && Objects.equals(a.apiKeyRef, b.apiKeyRef)
                && Objects.equals(a.apiKey, b.apiKey);
    }

    public IEmbeddingService createEmbeddingService(Map<String, String> env) {
        ManagedService<IEmbeddingService> managed = createManagedEmbeddingService(env);
        return managed == null ? null : managed.service;
    }

    ManagedService<IEmbeddingService> createManagedEmbeddingService(Map<String, String> env) {
        return createManagedEmbeddingService(env, null);
    }

    RagModelEndpointResolver.ResolvedEndpoint resolveEffectiveEmbeddingEndpoint(
            Map<String, String> env,
            CliProviderConfigManager providerConfigManager) {
        if (!isEmbeddingConfigured()) {
            return null;
        }
        String rawProvider = embedding.getProvider();
        String rawBaseUrl = embedding.getBaseUrl();
        String rawApiKey = embedding.getApiKey();
        if (!isBlank(embedding.getReuseProviderProfile()) && providerConfigManager != null) {
            CliProviderProfile profile = providerConfigManager.getProfile(embedding.getReuseProviderProfile());
            if (profile != null) {
                if (isBlank(rawProvider)) rawProvider = profile.getProvider();
                if (isBlank(rawBaseUrl)) rawBaseUrl = profile.getBaseUrl();
                if (isBlank(rawApiKey)) rawApiKey = profile.getApiKey();
            }
        }
        String provider = RagModelEndpointResolver.normalizeProvider(rawProvider);
        String apiKey = resolveSecret(rawApiKey, embedding.getApiKeyRef(), provider, env);
        return RagModelEndpointResolver.resolveEmbeddingEndpoint(provider, rawBaseUrl, apiKey);
    }

    RagModelEndpointResolver.ResolvedEndpoint resolveEffectiveRerankEndpoint(Map<String, String> env) {
        if (!isRerankerConfigured()) {
            return null;
        }
        String provider = RagModelEndpointResolver.normalizeProvider(reranker.getProvider());
        String apiKey = resolveSecret(reranker.getApiKey(), reranker.getApiKeyRef(), provider, env);
        return RagModelEndpointResolver.resolveRerankEndpoint(provider, reranker.getBaseUrl(), apiKey);
    }

    ManagedService<IEmbeddingService> createManagedEmbeddingService(Map<String, String> env,
                                                                    CliProviderConfigManager providerConfigManager) {
        RagModelEndpointResolver.ResolvedEndpoint endpoint = resolveEffectiveEmbeddingEndpoint(env, providerConfigManager);
        if (endpoint == null) {
            return null;
        }
        OkHttpClient client = io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance()
                .applyTo(new OkHttpClient.Builder(), io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.Scope.MODEL)
                .connectTimeout(15L, TimeUnit.SECONDS)
                .readTimeout(60L, TimeUnit.SECONDS)
                .writeTimeout(60L, TimeUnit.SECONDS)
                .build();
        io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance().registerClient(client);
        Configuration cfg = new Configuration();
        cfg.setOkHttpClient(client);
        if ("ollama".equals(endpoint.provider)) {
            OllamaConfig ollama = new OllamaConfig();
            ollama.setApiHost(endpoint.apiHost);
            ollama.setEmbeddingUrl(endpoint.path);
            if (!isBlank(endpoint.apiKey)) {
                ollama.setApiKey(endpoint.apiKey);
            }
            cfg.setOllamaConfig(ollama);
            return new ManagedService<IEmbeddingService>(new OllamaEmbeddingService(cfg, ollama), client);
        }
        OpenAiConfig openAi = new OpenAiConfig();
        openAi.setApiHost(endpoint.apiHost);
        openAi.setEmbeddingUrl(endpoint.path);
        openAi.setApiKey(endpoint.apiKey == null ? "" : endpoint.apiKey);
        cfg.setOpenAiConfig(openAi);
        return new ManagedService<IEmbeddingService>(new OpenAiEmbeddingService(cfg, openAi), client);
    }

    public IRerankService createRerankService(Map<String, String> env) {
        ManagedService<IRerankService> managed = createManagedRerankService(env);
        return managed == null ? null : managed.service;
    }

    ManagedService<IRerankService> createManagedRerankService(Map<String, String> env) {
        RagModelEndpointResolver.ResolvedEndpoint endpoint = resolveEffectiveRerankEndpoint(env);
        if (endpoint == null) {
            return null;
        }
        OkHttpClient client = io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance()
                .applyTo(new OkHttpClient.Builder(), io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.Scope.MODEL)
                .connectTimeout(15L, TimeUnit.SECONDS)
                .readTimeout(45L, TimeUnit.SECONDS)
                .writeTimeout(45L, TimeUnit.SECONDS)
                .build();
        io.github.lnyocly.ai4j.cli.net.DynamicProxyManager.getInstance().registerClient(client);
        return new ManagedService<IRerankService>(
                new StandardRerankService(client, endpoint.apiHost, endpoint.apiKey, endpoint.path), client);
    }

    static void shutdownOkHttpClientQuietly(OkHttpClient client) {
        if (client == null) {
            return;
        }
        try {
            client.dispatcher().executorService().shutdown();
        } catch (RuntimeException ignored) {
        }
        try {
            client.connectionPool().evictAll();
        } catch (RuntimeException ignored) {
        }
        okhttp3.Cache cache = client.cache();
        if (cache != null) {
            try {
                cache.close();
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }

    static final class ManagedService<T> implements Closeable {
        final T service;
        final OkHttpClient client;

        ManagedService(T service, OkHttpClient client) {
            this.service = service;
            this.client = client;
        }

        @Override
        public void close() {
            shutdownOkHttpClientQuietly(client);
        }
    }

    /**
     * Thread-safe cache for active Embedding and Reranker service clients.
     * Reuses underlying {@link OkHttpClient} instances until configuration changes,
     * avoids client allocation on read-only metadata queries, and cleanly shuts down
     * evicted/closed HTTP connection pools and dispatchers.
     */
    static final class ClientCache implements Closeable {
        private final Map<String, String> env;
        private final Object lock = new Object();
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private volatile CliProviderConfigManager providerConfigManager;
        private volatile RagModelsConfig activeConfig = RagModelsConfig.empty();
        private ManagedService<IEmbeddingService> cachedEmbedding;
        private RagModelsConfig cachedEmbeddingConfig;
        private RagModelEndpointResolver.ResolvedEndpoint cachedEmbeddingEndpoint;
        private ManagedService<IRerankService> cachedRerank;
        private RagModelsConfig cachedRerankConfig;
        private RagModelEndpointResolver.ResolvedEndpoint cachedRerankEndpoint;

        ClientCache(Map<String, String> env) {
            this.env = env == null
                    ? Collections.<String, String>emptyMap()
                    : new LinkedHashMap<String, String>(env);
        }

        void setProviderConfigManager(CliProviderConfigManager providerConfigManager) {
            this.providerConfigManager = providerConfigManager;
        }

        RagModelsConfig getConfig() {
            return activeConfig;
        }

        boolean isEmbeddingConfigured() {
            RagModelsConfig cfg = this.activeConfig;
            return cfg != null && cfg.isEmbeddingConfigured();
        }

        boolean updateConfig(RagModelsConfig nextConfig) {
            RagModelsConfig resolved = nextConfig == null ? RagModelsConfig.empty() : nextConfig;
            RagModelsConfig previous = this.activeConfig;
            this.activeConfig = resolved;
            RagModelEndpointResolver.ResolvedEndpoint nextEmbEndpoint =
                    resolved.resolveEffectiveEmbeddingEndpoint(env, providerConfigManager);
            RagModelEndpointResolver.ResolvedEndpoint nextRrEndpoint =
                    resolved.resolveEffectiveRerankEndpoint(env);
            synchronized (lock) {
                if (cachedEmbedding != null
                        && (!resolved.sameEmbeddingConfig(cachedEmbeddingConfig)
                        || !Objects.equals(nextEmbEndpoint, cachedEmbeddingEndpoint))) {
                    cachedEmbedding.close();
                    cachedEmbedding = null;
                    cachedEmbeddingConfig = null;
                    cachedEmbeddingEndpoint = null;
                }
                if (cachedRerank != null
                        && (!resolved.sameRerankerConfig(cachedRerankConfig)
                        || !Objects.equals(nextRrEndpoint, cachedRerankEndpoint))) {
                    cachedRerank.close();
                    cachedRerank = null;
                    cachedRerankConfig = null;
                    cachedRerankEndpoint = null;
                }
            }
            String prevModel = previous == null || previous.getEmbedding() == null ? "" : previous.getEmbedding().getModel();
            String nextModel = resolved.getEmbedding() == null ? "" : resolved.getEmbedding().getModel();
            Integer prevDim = previous == null || previous.getEmbedding() == null ? null : previous.getEmbedding().getDimensions();
            Integer nextDim = resolved.getEmbedding() == null ? null : resolved.getEmbedding().getDimensions();
            return !prevModel.equals(nextModel) || !Objects.equals(prevDim, nextDim);
        }

        IEmbeddingService getEmbeddingService() {
            RagModelsConfig cfg = this.activeConfig;
            if (cfg == null || !cfg.isEmbeddingConfigured() || closed.get()) {
                return null;
            }
            RagModelEndpointResolver.ResolvedEndpoint resolvedEndpoint =
                    cfg.resolveEffectiveEmbeddingEndpoint(env, providerConfigManager);
            synchronized (lock) {
                if (closed.get()) {
                    return null;
                }
                if (cachedEmbedding != null
                        && cfg.sameEmbeddingConfig(cachedEmbeddingConfig)
                        && Objects.equals(resolvedEndpoint, cachedEmbeddingEndpoint)) {
                    return cachedEmbedding.service;
                }
                ManagedService<IEmbeddingService> old = cachedEmbedding;
                cachedEmbedding = cfg.createManagedEmbeddingService(env, providerConfigManager);
                cachedEmbeddingConfig = cfg;
                cachedEmbeddingEndpoint = resolvedEndpoint;
                if (old != null) {
                    old.close();
                }
                return cachedEmbedding == null ? null : cachedEmbedding.service;
            }
        }

        IRerankService getRerankService() {
            RagModelsConfig cfg = this.activeConfig;
            if (cfg == null || !cfg.isRerankerConfigured() || closed.get()) {
                return null;
            }
            RagModelEndpointResolver.ResolvedEndpoint resolvedEndpoint =
                    cfg.resolveEffectiveRerankEndpoint(env);
            synchronized (lock) {
                if (closed.get()) {
                    return null;
                }
                if (cachedRerank != null
                        && cfg.sameRerankerConfig(cachedRerankConfig)
                        && Objects.equals(resolvedEndpoint, cachedRerankEndpoint)) {
                    return cachedRerank.service;
                }
                ManagedService<IRerankService> old = cachedRerank;
                cachedRerank = cfg.createManagedRerankService(env);
                cachedRerankConfig = cfg;
                cachedRerankEndpoint = resolvedEndpoint;
                if (old != null) {
                    old.close();
                }
                return cachedRerank == null ? null : cachedRerank.service;
            }
        }

        ManagedService<IEmbeddingService> peekCachedEmbedding() {
            synchronized (lock) {
                return cachedEmbedding;
            }
        }

        ManagedService<IRerankService> peekCachedRerank() {
            synchronized (lock) {
                return cachedRerank;
            }
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            synchronized (lock) {
                if (cachedEmbedding != null) {
                    cachedEmbedding.close();
                    cachedEmbedding = null;
                    cachedEmbeddingConfig = null;
                    cachedEmbeddingEndpoint = null;
                }
                if (cachedRerank != null) {
                    cachedRerank.close();
                    cachedRerank = null;
                    cachedRerankConfig = null;
                    cachedRerankEndpoint = null;
                }
            }
        }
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
        emb.put("reuseProviderProfile", "");
        root.put("embedding", emb);

        Map<String, Object> rerank = new LinkedHashMap<String, Object>();
        rerank.put("enabled", Boolean.FALSE);
        rerank.put("provider", "");
        rerank.put("model", "");
        rerank.put("baseUrl", "");
        rerank.put("apiKeyRef", "");
        rerank.put("apiKey", "");
        root.put("reranker", rerank);
        root.put("wikiCompilerModel", "");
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
        if (patch.containsKey("wikiCompilerModel")) {
            target.put("wikiCompilerModel", strOrEmpty(patch.get("wikiCompilerModel")));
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
        if (!section.containsKey("wikiCompilerModel") || section.get("wikiCompilerModel") == null) {
            section.put("wikiCompilerModel", "");
        } else {
            section.put("wikiCompilerModel", strOrEmpty(section.get("wikiCompilerModel")));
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
                        parsePositiveInt(embMap.get("dimensions")),
                        strOrEmpty(embMap.get("reuseProviderProfile"))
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
        return new RagModelsConfig(emb, rr, strOrEmpty(section.get("wikiCompilerModel")));
    }

    private static void mergeEmbeddingMap(Map<String, Object> dst, Map<?, ?> src) {
        if (src.containsKey("provider")) dst.put("provider", strOrEmpty(src.get("provider")));
        if (src.containsKey("model")) dst.put("model", strOrEmpty(src.get("model")));
        if (src.containsKey("baseUrl")) dst.put("baseUrl", strOrEmpty(src.get("baseUrl")));
        if (src.containsKey("apiKeyRef")) dst.put("apiKeyRef", strOrEmpty(src.get("apiKeyRef")));
        if (src.containsKey("apiKey")) dst.put("apiKey", strOrEmpty(src.get("apiKey")));
        if (src.containsKey("dimensions")) dst.put("dimensions", parsePositiveInt(src.get("dimensions")));
        if (src.containsKey("reuseProviderProfile")) dst.put("reuseProviderProfile", strOrEmpty(src.get("reuseProviderProfile")));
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
        if ("openrouter".equals(provider)) {
            return lookupEnv("OPENROUTER_API_KEY", env);
        }
        if ("gemini".equals(provider)) {
            return lookupEnv("GEMINI_API_KEY", env);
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
        private final String reuseProviderProfile;

        public EmbeddingConfig(String provider, String model, String baseUrl, String apiKeyRef, String apiKey, Integer dimensions) {
            this(provider, model, baseUrl, apiKeyRef, apiKey, dimensions, "");
        }

        public EmbeddingConfig(String provider, String model, String baseUrl, String apiKeyRef, String apiKey,
                               Integer dimensions, String reuseProviderProfile) {
            this.provider = provider == null ? "" : provider.trim();
            this.model = model == null ? "" : model.trim();
            this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
            this.apiKeyRef = apiKeyRef == null ? "" : apiKeyRef.trim();
            this.apiKey = apiKey == null ? "" : apiKey.trim();
            this.dimensions = dimensions;
            this.reuseProviderProfile = reuseProviderProfile == null ? "" : reuseProviderProfile.trim();
        }

        public static EmbeddingConfig empty() {
            return new EmbeddingConfig("", "", "", "", "", null, "");
        }

        public String getProvider() { return provider; }
        public String getModel() { return model; }
        public String getBaseUrl() { return baseUrl; }
        public String getApiKeyRef() { return apiKeyRef; }
        public String getApiKey() { return apiKey; }
        public Integer getDimensions() { return dimensions; }
        public String getReuseProviderProfile() { return reuseProviderProfile; }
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
