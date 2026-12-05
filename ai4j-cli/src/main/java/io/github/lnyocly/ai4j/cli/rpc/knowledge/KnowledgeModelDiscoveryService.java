package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.cli.config.CliWorkspaceConfig;
import io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.cli.provider.CliProvidersConfig;
import io.github.lnyocly.ai4j.codec.JsonCodec;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Discovers reusable Chat Provider credentials (from {@link CliProviderConfigManager} and env vars)
 * and silently probes local Ollama ({@code http://127.0.0.1:11434/api/tags}, {@code <= 1200ms}
 * timeout) to propose 1-click Embedding presets without ever leaking plaintext API keys.
 */
public final class KnowledgeModelDiscoveryService {

    public static final String DEFAULT_OLLAMA_BASE_URL = "http://127.0.0.1:11434";
    public static final int MAX_OLLAMA_TIMEOUT_MS = 1200;

    private static final List<String> KNOWN_OLLAMA_EMBED_PREFIXES = Collections.unmodifiableList(Arrays.asList(
            "nomic-embed-text", "bge-m3", "bge-large", "bge-small", "mxbai-embed-large",
            "snowflake-arctic-embed", "all-minilm", "qwen3-embedding", "paraphrase-multilingual"
    ));

    private static final List<String> SUGGESTED_OLLAMA_PULLS = Collections.unmodifiableList(Arrays.asList(
            "nomic-embed-text", "bge-m3"
    ));

    private static final Map<String, ProviderEmbeddingPreset> PROVIDER_PRESETS = buildPresets();

    private final Path workspacePath;
    private final Map<String, String> env;
    private volatile CliProviderConfigManager providerConfigManager;
    private volatile String ollamaBaseUrl = DEFAULT_OLLAMA_BASE_URL;
    private volatile int ollamaTimeoutMs = MAX_OLLAMA_TIMEOUT_MS;

    public KnowledgeModelDiscoveryService(Path workspacePath, Map<String, String> env) {
        this(workspacePath, new CliProviderConfigManager(workspacePath), env);
    }

    public KnowledgeModelDiscoveryService(Path workspacePath,
                                          CliProviderConfigManager providerConfigManager,
                                          Map<String, String> env) {
        this.workspacePath = workspacePath;
        this.providerConfigManager = providerConfigManager == null
                ? new CliProviderConfigManager(workspacePath)
                : providerConfigManager;
        this.env = env == null ? Collections.<String, String>emptyMap() : new LinkedHashMap<String, String>(env);
    }

    public void setProviderConfigManager(CliProviderConfigManager providerConfigManager) {
        if (providerConfigManager != null) {
            this.providerConfigManager = providerConfigManager;
        }
    }

    public void setOllamaBaseUrl(String ollamaBaseUrl) {
        this.ollamaBaseUrl = isBlank(ollamaBaseUrl) ? DEFAULT_OLLAMA_BASE_URL : stripTrailingSlash(ollamaBaseUrl.trim());
    }

    public void setOllamaTimeoutMs(int timeoutMs) {
        if (timeoutMs <= 0) {
            this.ollamaTimeoutMs = MAX_OLLAMA_TIMEOUT_MS;
        } else {
            this.ollamaTimeoutMs = Math.min(MAX_OLLAMA_TIMEOUT_MS, timeoutMs);
        }
    }

    public Map<String, Object> discover(RagModelsConfig currentConfig) {
        List<Map<String, Object>> reusableProviders = new ArrayList<Map<String, Object>>();
        Set<String> coveredProviders = new LinkedHashSet<String>();

        CliProviderConfigManager mgr = this.providerConfigManager;
        if (mgr != null) {
            try {
                CliProvidersConfig providersCfg = mgr.loadProvidersConfig();
                CliWorkspaceConfig wsCfg = mgr.loadWorkspaceConfig();
                String activeProfile = wsCfg == null ? null : trimToNull(wsCfg.getActiveProfile());
                String defaultProfile = providersCfg == null ? null : trimToNull(providersCfg.getDefaultProfile());
                Map<String, CliProviderProfile> profiles = providersCfg == null ? null : providersCfg.getProfiles();
                if (profiles != null) {
                    for (Map.Entry<String, CliProviderProfile> entry : profiles.entrySet()) {
                        String profileName = trimToNull(entry.getKey());
                        CliProviderProfile profile = entry.getValue();
                        if (profileName == null || profile == null) {
                            continue;
                        }
                        String normProvider = normalizeProviderKey(profile.getProvider());
                        ProviderEmbeddingPreset preset = resolvePreset(normProvider);
                        if (preset == null) {
                            continue;
                        }
                        String resolvedKey = firstNonBlank(profile.getApiKey(), lookupEnv(preset.envVar, env));
                        boolean keyReady = "ollama".equals(preset.provider) || !isBlank(resolvedKey);
                        if (!keyReady) {
                            continue;
                        }
                        boolean isActive = profileName.equals(activeProfile)
                                || (activeProfile == null && profileName.equals(defaultProfile));
                        Map<String, Object> row = new LinkedHashMap<String, Object>();
                        row.put("id", "profile:" + profileName);
                        row.put("source", "provider_profile");
                        row.put("profileName", profileName);
                        row.put("reuseProviderProfile", profileName);
                        row.put("provider", preset.provider);
                        row.put("recommendedModel", preset.model);
                        row.put("dimensions", Integer.valueOf(preset.dimensions));
                        row.put("baseUrl", firstNonBlank(profile.getBaseUrl(), preset.defaultBaseUrl));
                        row.put("apiKeyConfigured", Boolean.valueOf(!"ollama".equals(preset.provider)));
                        row.put("secretMasked", "ollama".equals(preset.provider) ? "" : maskSecret(resolvedKey));
                        row.put("active", Boolean.valueOf(isActive));
                        row.put("label", "Reuse " + profileName + " (" + preset.provider + " / " + preset.model + ")");
                        reusableProviders.add(row);
                        coveredProviders.add(preset.provider);
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }

        for (ProviderEmbeddingPreset preset : PROVIDER_PRESETS.values()) {
            if (isBlank(preset.envVar) || coveredProviders.contains(preset.provider)) {
                continue;
            }
            String envVal = lookupEnv(preset.envVar, env);
            if (isBlank(envVal)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("id", "env:" + preset.provider);
            row.put("source", "env");
            row.put("provider", preset.provider);
            row.put("recommendedModel", preset.model);
            row.put("dimensions", Integer.valueOf(preset.dimensions));
            row.put("baseUrl", preset.defaultBaseUrl);
            row.put("apiKeyRef", "${" + preset.envVar + "}");
            row.put("apiKeyConfigured", Boolean.TRUE);
            row.put("secretMasked", maskSecret(envVal));
            row.put("active", Boolean.FALSE);
            row.put("label", "Use " + preset.envVar + " (" + preset.provider + " / " + preset.model + ")");
            reusableProviders.add(row);
            coveredProviders.add(preset.provider);
        }

        Map<String, Object> ollama = probeLocalOllama();
        boolean ollamaReachable = Boolean.TRUE.equals(ollama.get("reachable"));

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("workspacePath", workspacePath == null ? null : workspacePath.toString());
        out.put("reusableProviders", reusableProviders);
        out.put("ollama", ollama);
        out.put("hasReusableOption", Boolean.valueOf(!reusableProviders.isEmpty() || ollamaReachable));
        out.put("current", sanitizeConfig(currentConfig));
        return out;
    }

    public Map<String, Object> apply(Map<String, Object> requestBody,
                                     KnowledgeBaseService knowledgeService,
                                     Consumer<Map<String, Object>> persistPatchCallback) {
        if (requestBody == null) {
            throw new IllegalArgumentException("Apply model configuration body is required");
        }
        RagModelsConfig current = knowledgeService.getRagModelsConfig();
        Map<String, Object> nextSection = toSectionMap(current);
        @SuppressWarnings("unchecked")
        Map<String, Object> embMap = (Map<String, Object>) nextSection.get("embedding");

        boolean clearEmbedding = parseBoolean(requestBody.get("clearEmbedding"));
        String reuseProfile = trimToNull(asString(requestBody.get("reuseProviderProfile")));
        String provider = trimToNull(asString(requestBody.get("provider")));
        String model = trimToNull(asString(requestBody.get("model")));
        String baseUrl = trimToNull(asString(requestBody.get("baseUrl")));
        String apiKeyRef = trimToNull(asString(requestBody.get("apiKeyRef")));
        String apiKey = trimToNull(asString(requestBody.get("apiKey")));
        Integer dimensions = parsePositiveInt(requestBody.get("dimensions"));

        if (clearEmbedding) {
            embMap.put("provider", "");
            embMap.put("model", "");
            embMap.put("baseUrl", "");
            embMap.put("apiKeyRef", "");
            embMap.put("apiKey", "");
            embMap.put("dimensions", null);
            embMap.put("reuseProviderProfile", "");
        } else if (reuseProfile != null) {
            CliProviderProfile profile = providerConfigManager == null ? null : providerConfigManager.getProfile(reuseProfile);
            if (profile == null) {
                throw new IllegalArgumentException("Chat provider profile not found: " + reuseProfile);
            }
            String resolvedProvider = normalizeProviderKey(firstNonBlank(provider, profile.getProvider()));
            ProviderEmbeddingPreset preset = resolvePreset(resolvedProvider);
            String effectiveProvider = preset != null ? preset.provider : (isBlank(resolvedProvider) ? "openai" : resolvedProvider);
            String effectiveModel = firstNonBlank(model, preset == null ? null : preset.model);
            if (isBlank(effectiveModel)) {
                throw new IllegalArgumentException("model is required for provider profile: " + reuseProfile);
            }
            String effectiveBaseUrl = firstNonBlank(baseUrl, profile.getBaseUrl(), preset == null ? null : preset.defaultBaseUrl);
            Integer effectiveDims = dimensions != null ? dimensions : (preset == null ? null : Integer.valueOf(preset.dimensions));

            // Keep credential server-side via reuseProviderProfile without copying raw API key into settings
            embMap.put("provider", effectiveProvider);
            embMap.put("model", effectiveModel);
            embMap.put("baseUrl", effectiveBaseUrl == null ? "" : effectiveBaseUrl);
            embMap.put("apiKeyRef", apiKeyRef == null ? "" : apiKeyRef);
            embMap.put("apiKey", "");
            embMap.put("dimensions", effectiveDims);
            embMap.put("reuseProviderProfile", reuseProfile);
        } else if (provider != null || model != null || baseUrl != null || apiKeyRef != null || apiKey != null || dimensions != null) {
            String normProvider = normalizeProviderKey(firstNonBlank(provider, asString(embMap.get("provider"))));
            ProviderEmbeddingPreset preset = resolvePreset(normProvider);
            String effectiveProvider = preset != null ? preset.provider : (isBlank(normProvider) ? "openai" : normProvider);
            String effectiveModel = firstNonBlank(model, asString(embMap.get("model")), preset == null ? null : preset.model);
            String effectiveBaseUrl = firstNonBlank(baseUrl,
                    "ollama".equals(effectiveProvider) ? (stripTrailingSlash(this.ollamaBaseUrl) + "/") : null,
                    preset == null ? null : preset.defaultBaseUrl,
                    asString(embMap.get("baseUrl")));
            Integer effectiveDims = dimensions != null ? dimensions : (preset == null ? null : Integer.valueOf(preset.dimensions));
            embMap.put("provider", effectiveProvider);
            embMap.put("model", effectiveModel == null ? "" : effectiveModel);
            embMap.put("baseUrl", effectiveBaseUrl == null ? "" : effectiveBaseUrl);
            if (apiKeyRef != null) {
                embMap.put("apiKeyRef", apiKeyRef);
            } else if ("ollama".equals(effectiveProvider)) {
                embMap.put("apiKeyRef", "");
            }
            if (apiKey != null) {
                embMap.put("apiKey", apiKey);
            } else if ("ollama".equals(effectiveProvider) || apiKeyRef != null) {
                embMap.put("apiKey", "");
            }
            embMap.put("dimensions", effectiveDims);
            embMap.put("reuseProviderProfile", "");
        }

        if (requestBody.containsKey("wikiCompilerModel")) {
            String compilerModel = asString(requestBody.get("wikiCompilerModel"));
            nextSection.put("wikiCompilerModel", compilerModel == null ? "" : compilerModel.trim());
        }

        RagModelsConfig nextConfig = RagModelsConfig.fromSectionMap(nextSection);
        knowledgeService.updateRagModelsConfig(nextConfig);
        if (persistPatchCallback != null) {
            persistPatchCallback.accept(nextSection);
        }

        List<String> datasetsRequiringReindex = new ArrayList<String>();
        for (KnowledgeDatasetModels.DatasetRecord rec : knowledgeService.getRegistry().snapshotAll()) {
            if (rec != null && rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE && rec.reindexRequired) {
                datasetsRequiringReindex.add(rec.id);
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("applied", Boolean.TRUE);
        out.put("embeddingConfigured", Boolean.valueOf(nextConfig.isEmbeddingConfigured()));
        out.put("wikiCompilerModel", nextConfig.getWikiCompilerModel());
        out.put("ragModels", sanitizeConfig(nextConfig));
        out.put("reindexRequired", Boolean.valueOf(!datasetsRequiringReindex.isEmpty()));
        out.put("datasetsRequiringReindex", datasetsRequiringReindex);
        return out;
    }

    private Map<String, Object> probeLocalOllama() {
        long startNs = System.nanoTime();
        String base = stripTrailingSlash(this.ollamaBaseUrl);
        int timeout = Math.min(MAX_OLLAMA_TIMEOUT_MS, Math.max(100, this.ollamaTimeoutMs));

        boolean reachable = false;
        List<String> installedEmbeddingModels = new ArrayList<String>();
        int allModelCount = 0;

        HttpURLConnection conn = null;
        try {
            URL url = new URL(base + "/api/tags");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeout);
            conn.setReadTimeout(timeout);
            conn.setRequestProperty("Accept", "application/json");
            int status = conn.getResponseCode();
            if (status >= 200 && status < 300) {
                reachable = true;
                String body = readUtf8(conn.getInputStream());
                JsonNode root = JsonCodec.readTree(body);
                JsonNode modelsNode = root == null ? null : root.get("models");
                if (modelsNode != null && modelsNode.isArray()) {
                    allModelCount = modelsNode.size();
                    for (JsonNode item : modelsNode) {
                        String name = item == null ? null : trimToNull(item.path("name").asText(null));
                        if (name != null && isOllamaEmbeddingModel(name) && !installedEmbeddingModels.contains(name)) {
                            installedEmbeddingModels.add(name);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            reachable = false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }

        long probeMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("reachable", Boolean.valueOf(reachable));
        out.put("baseUrl", base);
        out.put("probeMs", Long.valueOf(probeMs));
        out.put("installedModels", installedEmbeddingModels);
        out.put("allModelCount", Integer.valueOf(allModelCount));
        out.put("suggestedPullModels", reachable ? SUGGESTED_OLLAMA_PULLS : Collections.<String>emptyList());
        out.put("recommendedModel", installedEmbeddingModels.isEmpty() ? "nomic-embed-text" : installedEmbeddingModels.get(0));
        return out;
    }

    public static Map<String, Object> sanitizeConfig(RagModelsConfig cfg) {
        RagModelsConfig safe = cfg == null ? RagModelsConfig.empty() : cfg;
        RagModelsConfig.EmbeddingConfig e = safe.getEmbedding();
        RagModelsConfig.RerankerConfig r = safe.getReranker();

        Map<String, Object> emb = new LinkedHashMap<String, Object>();
        emb.put("provider", e == null ? "" : e.getProvider());
        emb.put("model", e == null ? "" : e.getModel());
        emb.put("baseUrl", e == null ? "" : e.getBaseUrl());
        emb.put("apiKeyRef", e == null ? "" : e.getApiKeyRef());
        emb.put("reuseProviderProfile", e == null ? "" : e.getReuseProviderProfile());
        emb.put("dimensions", e == null ? null : e.getDimensions());
        boolean embKeySet = e != null && (!isBlank(e.getApiKey()) || !isBlank(e.getApiKeyRef()) || !isBlank(e.getReuseProviderProfile()));
        emb.put("apiKeyConfigured", Boolean.valueOf(embKeySet));
        emb.put("secretMasked", e != null && !isBlank(e.getApiKey()) ? maskSecret(e.getApiKey()) : "");

        Map<String, Object> rr = new LinkedHashMap<String, Object>();
        rr.put("enabled", Boolean.valueOf(r != null && r.isEnabled()));
        rr.put("provider", r == null ? "" : r.getProvider());
        rr.put("model", r == null ? "" : r.getModel());
        rr.put("baseUrl", r == null ? "" : r.getBaseUrl());
        rr.put("apiKeyRef", r == null ? "" : r.getApiKeyRef());
        boolean rrKeySet = r != null && (!isBlank(r.getApiKey()) || !isBlank(r.getApiKeyRef()));
        rr.put("apiKeyConfigured", Boolean.valueOf(rrKeySet));
        rr.put("secretMasked", r != null && !isBlank(r.getApiKey()) ? maskSecret(r.getApiKey()) : "");

        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("embedding", emb);
        root.put("reranker", rr);
        root.put("wikiCompilerModel", safe.getWikiCompilerModel());
        return root;
    }

    static String maskSecret(String secret) {
        if (isBlank(secret)) {
            return "";
        }
        String s = secret.trim();
        if (s.length() <= 6) {
            return "******";
        }
        return s.substring(0, 3) + "****" + s.substring(s.length() - 4);
    }

    private static boolean isOllamaEmbeddingModel(String modelName) {
        String lower = modelName.toLowerCase(Locale.ROOT);
        if (lower.contains("embed")) {
            return true;
        }
        for (String prefix : KNOWN_OLLAMA_EMBED_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> toSectionMap(RagModelsConfig cfg) {
        Map<String, Object> root = RagModelsConfig.createDefaultSectionMap();
        if (cfg == null) {
            return root;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> emb = (Map<String, Object>) root.get("embedding");
        if (cfg.getEmbedding() != null) {
            emb.put("provider", cfg.getEmbedding().getProvider());
            emb.put("model", cfg.getEmbedding().getModel());
            emb.put("baseUrl", cfg.getEmbedding().getBaseUrl());
            emb.put("apiKeyRef", cfg.getEmbedding().getApiKeyRef());
            emb.put("apiKey", cfg.getEmbedding().getApiKey());
            emb.put("dimensions", cfg.getEmbedding().getDimensions());
            emb.put("reuseProviderProfile", cfg.getEmbedding().getReuseProviderProfile());
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> rr = (Map<String, Object>) root.get("reranker");
        if (cfg.getReranker() != null) {
            rr.put("enabled", Boolean.valueOf(cfg.getReranker().isEnabled()));
            rr.put("provider", cfg.getReranker().getProvider());
            rr.put("model", cfg.getReranker().getModel());
            rr.put("baseUrl", cfg.getReranker().getBaseUrl());
            rr.put("apiKeyRef", cfg.getReranker().getApiKeyRef());
            rr.put("apiKey", cfg.getReranker().getApiKey());
        }
        root.put("wikiCompilerModel", cfg.getWikiCompilerModel());
        return root;
    }

    private static Map<String, ProviderEmbeddingPreset> buildPresets() {
        Map<String, ProviderEmbeddingPreset> map = new LinkedHashMap<String, ProviderEmbeddingPreset>();
        map.put("openai", new ProviderEmbeddingPreset("openai", "text-embedding-3-small", 1536, "https://api.openai.com/", "OPENAI_API_KEY"));
        map.put("dashscope", new ProviderEmbeddingPreset("dashscope", "text-embedding-v3", 1024, "https://dashscope.aliyuncs.com/compatible-mode/", "DASHSCOPE_API_KEY"));
        map.put("siliconflow", new ProviderEmbeddingPreset("siliconflow", "BAAI/bge-m3", 1024, "https://api.siliconflow.cn/", "SILICONFLOW_API_KEY"));
        map.put("zhipu", new ProviderEmbeddingPreset("zhipu", "embedding-3", 2048, "https://open.bigmodel.cn/api/paas/", "ZHIPU_API_KEY"));
        map.put("openrouter", new ProviderEmbeddingPreset("openrouter", "openai/text-embedding-3-small", 1536, "https://openrouter.ai/api/v1/", "OPENROUTER_API_KEY"));
        map.put("gemini", new ProviderEmbeddingPreset("gemini", "text-embedding-004", 768, "https://generativelanguage.googleapis.com/v1beta/openai/", "GEMINI_API_KEY"));
        map.put("ollama", new ProviderEmbeddingPreset("ollama", "nomic-embed-text", 768, "http://127.0.0.1:11434/", ""));
        return Collections.unmodifiableMap(map);
    }

    private static ProviderEmbeddingPreset resolvePreset(String normalizedProvider) {
        if (isBlank(normalizedProvider)) {
            return null;
        }
        if ("qwen".equals(normalizedProvider) || "bailian".equals(normalizedProvider) || "dashscope".equals(normalizedProvider)) {
            return PROVIDER_PRESETS.get("dashscope");
        }
        return PROVIDER_PRESETS.get(normalizedProvider);
    }

    private static String normalizeProviderKey(String raw) {
        return isBlank(raw) ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String lookupEnv(String varName, Map<String, String> env) {
        if (isBlank(varName)) {
            return null;
        }
        if (env != null && env.containsKey(varName)) {
            return trimToNull(env.get(varName));
        }
        return null;
    }

    private static String readUtf8(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream closeable = in) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = closeable.read(buf)) >= 0) {
                if (n > 0) {
                    baos.write(buf, 0, n);
                }
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String stripTrailingSlash(String url) {
        String s = url;
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static boolean parseBoolean(Object v) {
        if (v instanceof Boolean) {
            return ((Boolean) v).booleanValue();
        }
        return v != null && Boolean.parseBoolean(String.valueOf(v).trim());
    }

    private static Integer parsePositiveInt(Object v) {
        if (v == null) return null;
        if (v instanceof Number) {
            int n = ((Number) v).intValue();
            return n > 0 ? Integer.valueOf(n) : null;
        }
        try {
            int n = Integer.parseInt(String.valueOf(v).trim());
            return n > 0 ? Integer.valueOf(n) : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String asString(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) return null;
        for (String v : vals) {
            if (!isBlank(v)) return v.trim();
        }
        return null;
    }

    private static String trimToNull(String v) {
        return isBlank(v) ? null : v.trim();
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }

    private static final class ProviderEmbeddingPreset {
        final String provider;
        final String model;
        final int dimensions;
        final String defaultBaseUrl;
        final String envVar;

        ProviderEmbeddingPreset(String provider, String model, int dimensions, String defaultBaseUrl, String envVar) {
            this.provider = provider;
            this.model = model;
            this.dimensions = dimensions;
            this.defaultBaseUrl = defaultBaseUrl;
            this.envVar = envVar;
        }
    }
}
