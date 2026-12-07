package io.github.lnyocly.ai4j.cli.doctor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.provider.CliProviderProfile;
import io.github.lnyocly.ai4j.cli.provider.CliProvidersConfig;
import io.github.lnyocly.ai4j.cli.rpc.DocumentParserMinerUClient;
import io.github.lnyocly.ai4j.cli.rpc.SecretMaskingService;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeModelDiscoveryService;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.RagModelEndpointResolver;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.RagModelsConfig;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.WorkspaceKnowledgeManifest;
import io.github.lnyocly.ai4j.codec.JsonCodec;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Structured Knowledge Base health checks for {@code ai4j-cli doctor} and {@code GET /doctor}:
 * <ul>
 *   <li>{@code kb_storage}: writability of workspace {@code .ai4j/knowledge} and personal {@code ~/.ai4j/knowledge}</li>
 *   <li>{@code kb_manifest}: {@code .ai4j/knowledge.json} JSON / schema / path-safety validation</li>
 *   <li>{@code kb_rag_models}: {@code ragModels} configuration, URL normalization, and API key checks</li>
 *   <li>{@code kb_ollama}: fast bounded loopback Ollama probe (non-blocking info/warn)</li>
 *   <li>{@code kb_mineru}: MinerU document parser configuration status</li>
 * </ul>
 */
final class Ai4jDoctorKnowledgeChecks {

    private static final int DEFAULT_OLLAMA_PROBE_TIMEOUT_MS = 400;
    private static final int MAX_OLLAMA_PROBE_TIMEOUT_MS = KnowledgeModelDiscoveryService.MAX_OLLAMA_TIMEOUT_MS;
    private static final Pattern ENV_REF_PATTERN = Pattern.compile("^\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\}$");
    private static final List<String> OLLAMA_EMBED_PREFIXES = Collections.unmodifiableList(Arrays.asList(
            "nomic-embed-text", "bge-m3", "bge-large", "bge-small", "mxbai-embed-large",
            "snowflake-arctic-embed", "all-minilm", "qwen3-embedding", "paraphrase-multilingual"
    ));

    private Ai4jDoctorKnowledgeChecks() {
    }

    static List<Map<String, Object>> runAll(Path ai4jHome,
                                            Path workspace,
                                            Map<String, String> env,
                                            Properties properties) {
        ObjectNode settingsRoot = loadSettingsRoot(ai4jHome);
        RagModelsConfig ragModels = loadRagModelsConfig(settingsRoot);

        List<Map<String, Object>> checks = new ArrayList<Map<String, Object>>(5);
        checks.add(checkStorage(ai4jHome, workspace, properties));
        checks.add(checkManifest(workspace));
        checks.add(checkRagModels(ai4jHome, ragModels, env));
        checks.add(checkOllama(ragModels, properties));
        checks.add(checkMinerU(settingsRoot, env));
        return checks;
    }

    static Map<String, Object> checkStorage(Path ai4jHome, Path workspace, Properties properties) {
        Path personalDir = resolvePersonalKnowledgeDir(ai4jHome, properties);
        Path workspaceDir = workspace.resolve(".ai4j").resolve("knowledge").toAbsolutePath().normalize();

        DirWritability personal = inspectDirWritable(personalDir);
        DirWritability ws = inspectDirWritable(workspaceDir);

        List<String> issues = new ArrayList<String>();
        if (!personal.writable) {
            issues.add("personal knowledge dir not writable (" + personal.reason + "): " + personalDir);
        }
        if (!ws.writable) {
            issues.add("workspace knowledge dir not writable (" + ws.reason + "): " + workspaceDir);
        }

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("personalDir", personalDir.toString());
        details.put("personalExists", Boolean.valueOf(personal.exists));
        details.put("personalWritable", Boolean.valueOf(personal.writable));
        details.put("workspaceDir", workspaceDir.toString());
        details.put("workspaceExists", Boolean.valueOf(ws.exists));
        details.put("workspaceWritable", Boolean.valueOf(ws.writable));
        if (!issues.isEmpty()) {
            details.put("issues", issues);
        }

        String status = issues.isEmpty() ? Ai4jDoctorService.STATUS_OK : Ai4jDoctorService.STATUS_FAIL;
        String summary = issues.isEmpty()
                ? "Personal & workspace knowledge storage directories are writable"
                : joinIssues(issues);
        return buildCheck("kb_storage", "Knowledge Storage", status, summary, details);
    }

    static Map<String, Object> checkManifest(Path workspace) {
        WorkspaceKnowledgeManifest manifest = new WorkspaceKnowledgeManifest(workspace);
        Path file = manifest.getManifestFile();
        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("path", file.toString());

        if (!Files.exists(file)) {
            details.put("exists", Boolean.FALSE);
            details.put("valid", Boolean.TRUE);
            details.put("datasetCount", Integer.valueOf(0));
            return buildCheck("kb_manifest", "Knowledge Manifest", Ai4jDoctorService.STATUS_OK,
                    "Not present (optional .ai4j/knowledge.json)", details);
        }
        details.put("exists", Boolean.TRUE);
        if (!Files.isRegularFile(file)) {
            details.put("valid", Boolean.FALSE);
            details.put("error", "Manifest path exists but is not a regular file");
            return buildCheck("kb_manifest", "Knowledge Manifest", Ai4jDoctorService.STATUS_WARN,
                    "Invalid .ai4j/knowledge.json: path is not a regular file", details);
        }
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            if (raw.trim().isEmpty()) {
                details.put("valid", Boolean.TRUE);
                details.put("datasetCount", Integer.valueOf(0));
                return buildCheck("kb_manifest", "Knowledge Manifest", Ai4jDoctorService.STATUS_OK,
                        "Empty .ai4j/knowledge.json", details);
            }
            WorkspaceKnowledgeManifest.validateRawManifestJson(raw);
            WorkspaceKnowledgeManifest.ManifestDocument doc = manifest.load();
            int count = doc == null || doc.datasets == null ? 0 : doc.datasets.size();
            details.put("valid", Boolean.TRUE);
            details.put("schemaVersion", Integer.valueOf(doc == null ? WorkspaceKnowledgeManifest.CURRENT_SCHEMA_VERSION : doc.schemaVersion));
            details.put("datasetCount", Integer.valueOf(count));
            return buildCheck("kb_manifest", "Knowledge Manifest", Ai4jDoctorService.STATUS_OK,
                    "Valid .ai4j/knowledge.json (" + count + " dataset(s))", details);
        } catch (IOException | RuntimeException ex) {
            String safeErr = SecretMaskingService.mask(safeMessage(ex), true);
            details.put("valid", Boolean.FALSE);
            details.put("error", safeErr);
            return buildCheck("kb_manifest", "Knowledge Manifest", Ai4jDoctorService.STATUS_WARN,
                    "Invalid .ai4j/knowledge.json: " + safeErr, details);
        }
    }

    static Map<String, Object> checkRagModels(Path ai4jHome, RagModelsConfig cfg, Map<String, String> env) {
        RagModelsConfig safeCfg = cfg == null ? RagModelsConfig.empty() : cfg;
        CliProvidersConfig providersCfg = loadProvidersConfig(ai4jHome);
        List<String> issues = new ArrayList<String>();

        Map<String, Object> embDetails = new LinkedHashMap<String, Object>();
        boolean embConfigured = safeCfg.isEmbeddingConfigured();
        embDetails.put("configured", Boolean.valueOf(embConfigured));
        if (embConfigured) {
            RagModelsConfig.EmbeddingConfig e = safeCfg.getEmbedding();
            String rawProvider = e.getProvider();
            String rawBaseUrl = e.getBaseUrl();
            String rawApiKey = e.getApiKey();
            String reuseProfile = e.getReuseProviderProfile();
            if (!isBlank(reuseProfile)) {
                embDetails.put("reuseProviderProfile", reuseProfile);
                CliProviderProfile profile = findProfile(providersCfg, reuseProfile);
                if (profile == null) {
                    issues.add("embedding.reuseProviderProfile '" + reuseProfile + "' not found");
                } else {
                    if (isBlank(rawProvider)) rawProvider = profile.getProvider();
                    if (isBlank(rawBaseUrl)) rawBaseUrl = profile.getBaseUrl();
                    if (isBlank(rawApiKey)) rawApiKey = profile.getApiKey();
                }
            }
            String normProvider = RagModelEndpointResolver.normalizeProvider(rawProvider);
            embDetails.put("provider", normProvider);
            embDetails.put("model", e.getModel());
            if (!isBlank(rawBaseUrl) && !isValidHttpUrl(rawBaseUrl)) {
                issues.add("Malformed embedding baseUrl: " + sanitizeUrlForDisplay(rawBaseUrl));
                embDetails.put("baseUrlValid", Boolean.FALSE);
            } else {
                RagModelEndpointResolver.ResolvedEndpoint ep =
                        RagModelEndpointResolver.resolveEmbeddingEndpoint(normProvider, rawBaseUrl, null);
                String fullUrl = ep.fullUrl();
                embDetails.put("baseUrlValid", Boolean.valueOf(isValidHttpUrl(fullUrl)));
                embDetails.put("normalizedUrl", sanitizeUrlForDisplay(fullUrl));
                if (!isValidHttpUrl(fullUrl)) {
                    issues.add("Normalized embedding URL is invalid: " + sanitizeUrlForDisplay(fullUrl));
                }
            }
            boolean isLocal = "ollama".equals(normProvider);
            boolean keyOk = isLocal || !isBlank(resolveSecretFromEnvOnly(rawApiKey, e.getApiKeyRef(), normProvider, env));
            embDetails.put("apiKeyConfigured", Boolean.valueOf(keyOk));
            if (!keyOk) {
                issues.add("Missing API key for embedding provider '" + normProvider + "'");
            }
        }

        Map<String, Object> rrDetails = new LinkedHashMap<String, Object>();
        boolean rrConfigured = safeCfg.isRerankerConfigured();
        rrDetails.put("configured", Boolean.valueOf(rrConfigured));
        if (rrConfigured) {
            RagModelsConfig.RerankerConfig r = safeCfg.getReranker();
            String normProvider = RagModelEndpointResolver.normalizeProvider(r.getProvider());
            rrDetails.put("provider", normProvider);
            rrDetails.put("model", r.getModel());
            if (!isBlank(r.getBaseUrl()) && !isValidHttpUrl(r.getBaseUrl())) {
                issues.add("Malformed reranker baseUrl: " + sanitizeUrlForDisplay(r.getBaseUrl()));
                rrDetails.put("baseUrlValid", Boolean.FALSE);
            } else {
                RagModelEndpointResolver.ResolvedEndpoint ep =
                        RagModelEndpointResolver.resolveRerankEndpoint(normProvider, r.getBaseUrl(), null);
                String fullUrl = ep.fullUrl();
                rrDetails.put("baseUrlValid", Boolean.valueOf(isValidHttpUrl(fullUrl)));
                rrDetails.put("normalizedUrl", sanitizeUrlForDisplay(fullUrl));
                if (!isValidHttpUrl(fullUrl)) {
                    issues.add("Normalized reranker URL is invalid: " + sanitizeUrlForDisplay(fullUrl));
                }
            }
            boolean isLocal = "ollama".equals(normProvider);
            boolean keyOk = isLocal || !isBlank(resolveSecretFromEnvOnly(r.getApiKey(), r.getApiKeyRef(), normProvider, env));
            rrDetails.put("apiKeyConfigured", Boolean.valueOf(keyOk));
            if (!keyOk) {
                issues.add("Missing API key for reranker provider '" + normProvider + "'");
            }
        }

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("embedding", embDetails);
        details.put("reranker", rrDetails);
        details.put("wikiCompilerModel", safeCfg.getWikiCompilerModel());
        if (!issues.isEmpty()) {
            details.put("issues", issues);
        }

        if (!embConfigured && !rrConfigured) {
            return buildCheck("kb_rag_models", "Knowledge RAG Models", Ai4jDoctorService.STATUS_OK,
                    "Pure BM25F lexical mode (no embedding or reranker configured)", details);
        }
        if (!issues.isEmpty()) {
            return buildCheck("kb_rag_models", "Knowledge RAG Models", Ai4jDoctorService.STATUS_WARN,
                    joinIssues(issues), details);
        }
        StringBuilder sum = new StringBuilder();
        if (embConfigured) {
            sum.append("Embedding=").append(embDetails.get("provider")).append('/').append(embDetails.get("model"));
        }
        if (rrConfigured) {
            if (sum.length() > 0) sum.append(", ");
            sum.append("Reranker=").append(rrDetails.get("provider")).append('/').append(rrDetails.get("model"));
        }
        return buildCheck("kb_rag_models", "Knowledge RAG Models", Ai4jDoctorService.STATUS_OK,
                sum.toString(), details);
    }

    static Map<String, Object> checkOllama(RagModelsConfig cfg, Properties properties) {
        String rawUrl = properties == null ? null : trimToNull(properties.getProperty("ai4j.doctor.ollama.url"));
        boolean configuredAsRagProvider = isOllamaConfiguredInRag(cfg);
        if (rawUrl == null && cfg != null && cfg.isEmbeddingConfigured()
                && "ollama".equalsIgnoreCase(cfg.getEmbedding().getProvider())
                && !isBlank(cfg.getEmbedding().getBaseUrl())
                && isLoopbackHttpUrl(cfg.getEmbedding().getBaseUrl())) {
            rawUrl = cfg.getEmbedding().getBaseUrl().trim();
        }
        if (rawUrl == null && cfg != null && cfg.isRerankerConfigured()
                && "ollama".equalsIgnoreCase(cfg.getReranker().getProvider())
                && !isBlank(cfg.getReranker().getBaseUrl())
                && isLoopbackHttpUrl(cfg.getReranker().getBaseUrl())) {
            rawUrl = cfg.getReranker().getBaseUrl().trim();
        }
        String base = normalizeOllamaRootUrl(rawUrl);
        int timeoutMs = resolveOllamaTimeoutMs(properties);

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("baseUrl", sanitizeUrlForDisplay(base));
        details.put("configuredAsRagProvider", Boolean.valueOf(configuredAsRagProvider));

        if (!isLoopbackHttpUrl(base)) {
            details.put("reachable", Boolean.FALSE);
            details.put("skippedNonLoopback", Boolean.TRUE);
            return buildCheck("kb_ollama", "Local Ollama (KB)", Ai4jDoctorService.STATUS_OK,
                    "Skipped non-loopback Ollama probe (" + sanitizeUrlForDisplay(base) + ")", details);
        }

        long startNs = System.nanoTime();
        boolean reachable = false;
        int totalModels = 0;
        List<String> embeddingModels = new ArrayList<String>();
        HttpURLConnection conn = null;
        try {
            URL url = new URL(base + "/api/tags");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("Accept", "application/json");
            int status = conn.getResponseCode();
            if (status >= 200 && status < 300) {
                reachable = true;
                String body = readUtf8(conn.getInputStream());
                JsonNode root = JsonCodec.readTree(body);
                JsonNode modelsNode = root == null ? null : root.get("models");
                if (modelsNode != null && modelsNode.isArray()) {
                    totalModels = modelsNode.size();
                    for (JsonNode item : modelsNode) {
                        String name = item == null ? null : trimToNull(item.path("name").asText(null));
                        if (name != null && isOllamaEmbeddingModel(name) && !embeddingModels.contains(name)) {
                            embeddingModels.add(name);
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
        details.put("reachable", Boolean.valueOf(reachable));
        details.put("probeMs", Long.valueOf(probeMs));
        details.put("allModelCount", Integer.valueOf(totalModels));
        details.put("installedEmbeddingModels", embeddingModels);

        if (reachable) {
            return buildCheck("kb_ollama", "Local Ollama (KB)", Ai4jDoctorService.STATUS_OK,
                    "Reachable at " + base + " (" + embeddingModels.size() + " embedding model(s), " + totalModels + " total)",
                    details);
        }
        if (configuredAsRagProvider) {
            return buildCheck("kb_ollama", "Local Ollama (KB)", Ai4jDoctorService.STATUS_WARN,
                    "Not reachable at " + base + " (configured as RAG model provider)", details);
        }
        details.put("level", "info");
        return buildCheck("kb_ollama", "Local Ollama (KB)", Ai4jDoctorService.STATUS_OK,
                "Not running at " + base + " (optional local embedding backend)", details);
    }

    static Map<String, Object> checkMinerU(ObjectNode settingsRoot) {
        return checkMinerU(settingsRoot, Collections.<String, String>emptyMap());
    }

    static Map<String, Object> checkMinerU(ObjectNode settingsRoot, Map<String, String> env) {
        ObjectNode section = extractSection(settingsRoot, "docParser");
        boolean enabled = section != null && section.has("mineruEnabled") && section.get("mineruEnabled").asBoolean(false);
        String mode = section == null ? null : CliJson.getString(section, "mineruMode");
        String baseUrl = section == null ? null : CliJson.getString(section, "mineruBaseUrl");
        String liteBaseUrl = section == null ? null : CliJson.getString(section, "mineruLiteBaseUrl");
        String endpoint = section == null ? null : CliJson.getString(section, "mineruEndpoint");
        String apiKey = section == null ? null : CliJson.getString(section, "mineruApiKey");

        DocumentParserMinerUClient.Config config = new DocumentParserMinerUClient.Config(
                enabled, mode, baseUrl, liteBaseUrl, endpoint, apiKey, env);
        DocumentParserMinerUClient.EffectiveStatus status = DocumentParserMinerUClient.resolveEffectiveStatus(config);

        Map<String, Object> details = new LinkedHashMap<String, Object>();
        details.put("enabled", Boolean.valueOf(status.isEnabled()));
        details.put("configuredMode", status.getConfiguredMode());
        details.put("effectiveMode", status.getEffectiveMode());
        details.put("endpoint", sanitizeUrlForDisplay(status.getEffectiveUrl()));
        details.put("v4BaseUrl", sanitizeUrlForDisplay(status.getV4BaseUrl()));
        details.put("liteBaseUrl", sanitizeUrlForDisplay(status.getLiteBaseUrl()));
        details.put("apiKeyConfigured", Boolean.valueOf(status.isApiKeyConfigured()));
        details.put("apiKeySource", status.getApiKeySource());

        if (!status.isEnabled()) {
            details.put("level", "info");
            return buildCheck("kb_mineru", "MinerU Document Parser", Ai4jDoctorService.STATUS_OK,
                    "Disabled (using built-in document parser fallback)", details);
        }
        details.put("endpointValid", Boolean.valueOf(status.isValid()));
        if (!status.isValid()) {
            return buildCheck("kb_mineru", "MinerU Document Parser", Ai4jDoctorService.STATUS_WARN,
                    status.getReason(), details);
        }
        return buildCheck("kb_mineru", "MinerU Document Parser", Ai4jDoctorService.STATUS_OK,
                "Enabled [" + status.getEffectiveMode() + "] (" + sanitizeUrlForDisplay(status.getEffectiveUrl())
                        + ", apiKeyConfigured=" + status.isApiKeyConfigured()
                        + ", apiKeySource=" + status.getApiKeySource() + ")", details);
    }

    private static Path resolvePersonalKnowledgeDir(Path ai4jHome, Properties properties) {
        String propOverride = properties == null ? null : trimToNull(properties.getProperty("ai4j.knowledge.home"));
        if (propOverride != null) {
            return Paths.get(propOverride).toAbsolutePath().normalize();
        }
        return ai4jHome.resolve("knowledge").toAbsolutePath().normalize();
    }

    private static DirWritability inspectDirWritable(Path dir) {
        if (dir == null) {
            return new DirWritability(false, false, "null path");
        }
        if (Files.exists(dir)) {
            if (!Files.isDirectory(dir)) {
                return new DirWritability(true, false, "path exists as regular file");
            }
            boolean ok = Files.isReadable(dir) && Files.isWritable(dir) && canWriteProbeFile(dir);
            return new DirWritability(true, ok, ok ? "ok" : "directory not writable");
        }
        Path cursor = dir.getParent();
        while (cursor != null && !Files.exists(cursor)) {
            cursor = cursor.getParent();
        }
        if (cursor == null) {
            return new DirWritability(false, false, "no existing parent directory");
        }
        if (!Files.isDirectory(cursor)) {
            return new DirWritability(false, false, "ancestor is a regular file: " + cursor.getFileName());
        }
        boolean ok = Files.isWritable(cursor) && canWriteProbeFile(cursor);
        return new DirWritability(false, ok, ok ? "creatable" : "parent directory not writable");
    }

    private static boolean canWriteProbeFile(Path dir) {
        Path probe = null;
        try {
            probe = Files.createTempFile(dir, ".ai4j-doctor-", ".tmp");
            return true;
        } catch (IOException | SecurityException ex) {
            return false;
        } finally {
            if (probe != null) {
                try {
                    Files.deleteIfExists(probe);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static ObjectNode loadSettingsRoot(Path ai4jHome) {
        if (ai4jHome == null) {
            return null;
        }
        Path settingsFile = ai4jHome.resolve("settings.json");
        if (!Files.isRegularFile(settingsFile)) {
            return null;
        }
        try {
            return CliJson.parseObjectOrNull(new String(Files.readAllBytes(settingsFile), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static ObjectNode extractSection(ObjectNode settingsRoot, String sectionName) {
        if (settingsRoot == null || isBlank(sectionName)) {
            return null;
        }
        ObjectNode vals = CliJson.getObject(settingsRoot, "values");
        ObjectNode base = vals != null ? vals : settingsRoot;
        return CliJson.getObject(base, sectionName);
    }

    private static RagModelsConfig loadRagModelsConfig(ObjectNode settingsRoot) {
        ObjectNode section = extractSection(settingsRoot, "ragModels");
        if (section == null) {
            return RagModelsConfig.empty();
        }
        return RagModelsConfig.fromSectionMap(CliJson.toPlainMap(section));
    }

    private static CliProvidersConfig loadProvidersConfig(Path ai4jHome) {
        if (ai4jHome == null) {
            return null;
        }
        Path providersFile = ai4jHome.resolve("providers.json");
        if (!Files.isRegularFile(providersFile)) {
            return null;
        }
        try {
            return CliJson.fromJson(Files.readAllBytes(providersFile), CliProvidersConfig.class);
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static CliProviderProfile findProfile(CliProvidersConfig cfg, String name) {
        if (cfg == null || cfg.getProfiles() == null || isBlank(name)) {
            return null;
        }
        return cfg.getProfiles().get(name.trim());
    }

    private static String resolveSecretFromEnvOnly(String rawApiKey,
                                                   String apiKeyRef,
                                                   String provider,
                                                   Map<String, String> env) {
        String key = resolvePlaceholderOrLiteralEnvOnly(rawApiKey, env);
        if (!isBlank(key)) {
            return key;
        }
        String ref = trimToNull(apiKeyRef);
        if (ref != null) {
            Matcher m = ENV_REF_PATTERN.matcher(ref);
            String envName = m.matches() ? m.group(1) : ref;
            String fromEnv = env == null ? null : trimToNull(env.get(envName));
            if (fromEnv != null) {
                return fromEnv;
            }
        }
        if (env == null) {
            return null;
        }
        if ("openai".equals(provider)) return trimToNull(env.get("OPENAI_API_KEY"));
        if ("jina".equals(provider)) return trimToNull(env.get("JINA_API_KEY"));
        if ("siliconflow".equals(provider)) return trimToNull(env.get("SILICONFLOW_API_KEY"));
        if ("dashscope".equals(provider) || "qwen".equals(provider)) return trimToNull(env.get("DASHSCOPE_API_KEY"));
        if ("zhipu".equals(provider)) return trimToNull(env.get("ZHIPU_API_KEY"));
        if ("openrouter".equals(provider)) return trimToNull(env.get("OPENROUTER_API_KEY"));
        if ("gemini".equals(provider)) return trimToNull(env.get("GEMINI_API_KEY"));
        return null;
    }

    private static String resolvePlaceholderOrLiteralEnvOnly(String value, Map<String, String> env) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            return null;
        }
        Matcher m = ENV_REF_PATTERN.matcher(trimmed);
        if (m.matches()) {
            return env == null ? null : trimToNull(env.get(m.group(1)));
        }
        return trimmed;
    }

    private static boolean isOllamaConfiguredInRag(RagModelsConfig cfg) {
        if (cfg == null) {
            return false;
        }
        if (cfg.isEmbeddingConfigured() && "ollama".equalsIgnoreCase(cfg.getEmbedding().getProvider())) {
            return true;
        }
        return cfg.isRerankerConfigured() && "ollama".equalsIgnoreCase(cfg.getReranker().getProvider());
    }

    private static int resolveOllamaTimeoutMs(Properties properties) {
        if (properties != null) {
            String raw = trimToNull(properties.getProperty("ai4j.doctor.ollama.timeoutMs"));
            if (raw != null) {
                try {
                    int parsed = Integer.parseInt(raw);
                    return Math.max(50, Math.min(MAX_OLLAMA_PROBE_TIMEOUT_MS, parsed));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return DEFAULT_OLLAMA_PROBE_TIMEOUT_MS;
    }

    private static boolean isValidHttpUrl(String raw) {
        if (isBlank(raw)) {
            return false;
        }
        String trimmed = raw.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isWhitespace(trimmed.charAt(i))) {
                return false;
            }
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) && !isBlank(host);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean isLoopbackHttpUrl(String raw) {
        if (!isValidHttpUrl(raw)) {
            return false;
        }
        try {
            String host = URI.create(raw.trim()).getHost();
            if (host == null) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            return "127.0.0.1".equals(lower) || "localhost".equals(lower) || "::1".equals(lower) || "[::1]".equals(lower);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean isOllamaEmbeddingModel(String modelName) {
        String lower = modelName.toLowerCase(Locale.ROOT);
        if (lower.contains("embed")) {
            return true;
        }
        for (String prefix : OLLAMA_EMBED_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static String sanitizeUrlForDisplay(String raw) {
        if (isBlank(raw)) {
            return "";
        }
        String trimmed = raw.trim();
        try {
            URI uri = URI.create(trimmed);
            if (uri.getUserInfo() != null) {
                return SecretMaskingService.mask(trimmed.replace(uri.getUserInfo() + "@", "****@"), true);
            }
        } catch (IllegalArgumentException ignored) {
        }
        return SecretMaskingService.mask(trimmed, true);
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

    private static String joinIssues(List<String> issues) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < issues.size(); i++) {
            if (i > 0) sb.append("; ");
            sb.append(issues.get(i));
        }
        return sb.toString();
    }

    private static Map<String, Object> buildCheck(String id,
                                                  String name,
                                                  String status,
                                                  String summary,
                                                  Map<String, Object> details) {
        Map<String, Object> check = new LinkedHashMap<String, Object>();
        check.put("id", id);
        check.put("name", name);
        check.put("status", status);
        check.put("summary", summary);
        check.put("details", details);
        return check;
    }

    static String normalizeOllamaRootUrl(String rawUrl) {
        String candidate = isBlank(rawUrl) ? KnowledgeModelDiscoveryService.DEFAULT_OLLAMA_BASE_URL : rawUrl.trim();
        RagModelEndpointResolver.ResolvedEndpoint resolved =
                RagModelEndpointResolver.resolveEmbeddingEndpoint("ollama", candidate, null);
        String root = stripTrailingSlashes(resolved == null || isBlank(resolved.apiHost) ? candidate : resolved.apiHost);
        String lower = root.toLowerCase(Locale.ROOT);
        if (lower.endsWith("/api/tags")) {
            root = stripTrailingSlashes(root.substring(0, root.length() - "/api/tags".length()));
        } else if (lower.endsWith("/api/rerank")) {
            root = stripTrailingSlashes(root.substring(0, root.length() - "/api/rerank".length()));
        } else if (lower.endsWith("/api")) {
            root = stripTrailingSlashes(root.substring(0, root.length() - "/api".length()));
        }
        return root;
    }

    private static String stripTrailingSlashes(String value) {
        if (value == null) return "";
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    private static String safeMessage(Throwable ex) {
        if (ex == null) return "unknown error";
        String msg = ex.getMessage();
        return isBlank(msg) ? ex.getClass().getSimpleName() : msg.trim();
    }

    private static String trimToNull(String v) {
        return isBlank(v) ? null : v.trim();
    }

    private static String trimOrEmpty(String v) {
        return v == null ? "" : v.trim();
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }

    private static final class DirWritability {
        final boolean exists;
        final boolean writable;
        final String reason;

        DirWritability(boolean exists, boolean writable, String reason) {
            this.exists = exists;
            this.writable = writable;
            this.reason = reason;
        }
    }
}
