package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.document.mineru.MinerUConfig;
import io.github.lnyocly.ai4j.document.mineru.MinerUDocumentParser;
import io.github.lnyocly.ai4j.document.mineru.MinerUExtractResult;
import io.github.lnyocly.ai4j.document.mineru.MinerUService;
import io.github.lnyocly.ai4j.document.mineru.entity.MinerUTaskStatus;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocument;
import io.github.lnyocly.ai4j.rag.ingestion.MinerUDocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.SelfHostedMinerUDocumentLoader;
import okhttp3.OkHttpClient;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Unified MinerU client for CLI/Desktop document parsing and {@code doctor} diagnostics.
 *
 * <p>Supports four execution paths with shared resolution via {@link DocumentParserMinerUResolver}:</p>
 * <ul>
 *   <li>{@code cloud-v4}: official MinerU cloud v4 API ({@code https://mineru.net/api/v4}) with API key</li>
 *   <li>{@code cloud-lite}: official MinerU cloud v1 Agent API ({@code https://mineru.net/api/v1/agent}) token-free</li>
 *   <li>{@code self-hosted}: self-hosted MinerU HTTP {@code POST /file_parse} multipart API</li>
 *   <li>{@code custom}: legacy custom JSON HTTP endpoint ({@code file_name} / {@code mime_type} / {@code content_base64})</li>
 * </ul>
 */
public final class DocumentParserMinerUClient {

    public static final String MODE_AUTO = "auto";
    public static final String MODE_CLOUD = "cloud";
    public static final String MODE_SELF_HOSTED = "self-hosted";
    public static final String MODE_CUSTOM = "custom";

    public static final String EFFECTIVE_DISABLED = "disabled";
    public static final String EFFECTIVE_CLOUD_V4 = "cloud-v4";
    public static final String EFFECTIVE_CLOUD_LITE = "cloud-lite";
    public static final String EFFECTIVE_SELF_HOSTED = "self-hosted";
    public static final String EFFECTIVE_CUSTOM = "custom";
    public static final String EFFECTIVE_INVALID = "invalid";

    private static final long DEFAULT_POLL_INTERVAL_MS = 3000L;
    private static final long DEFAULT_POLL_TIMEOUT_MS = 600000L;

    public static final class Config {
        private final boolean enabled;
        private final String mode;
        private final String baseUrl;
        private final String liteBaseUrl;
        private final String endpoint;
        private final String apiKey;
        private final Map<String, String> env;
        private final long pollIntervalMs;
        private final long pollTimeoutMs;

        public Config(boolean enabled, String mode, String baseUrl, String liteBaseUrl,
                      String endpoint, String apiKey, Map<String, String> env) {
            this(enabled, mode, baseUrl, liteBaseUrl, endpoint, apiKey, env,
                    DEFAULT_POLL_INTERVAL_MS, DEFAULT_POLL_TIMEOUT_MS);
        }

        public Config(boolean enabled, String mode, String baseUrl, String liteBaseUrl,
                      String endpoint, String apiKey, Map<String, String> env,
                      long pollIntervalMs, long pollTimeoutMs) {
            this.enabled = enabled;
            this.mode = DocumentParserMinerUResolver.normalizeConfiguredMode(mode);
            this.baseUrl = DocumentParserMinerUResolver.trimToNull(baseUrl);
            this.liteBaseUrl = DocumentParserMinerUResolver.trimToNull(liteBaseUrl);
            this.endpoint = DocumentParserMinerUResolver.trimToNull(endpoint);
            this.apiKey = DocumentParserMinerUResolver.trimToNull(apiKey);
            this.env = env == null
                    ? Collections.<String, String>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<String, String>(env));
            this.pollIntervalMs = pollIntervalMs > 0L ? pollIntervalMs : DEFAULT_POLL_INTERVAL_MS;
            this.pollTimeoutMs = pollTimeoutMs > 0L ? pollTimeoutMs : DEFAULT_POLL_TIMEOUT_MS;
        }

        public static Config disabled() {
            return new Config(false, MODE_AUTO, MinerUConfig.DEFAULT_BASE_URL,
                    MinerUConfig.DEFAULT_LITE_BASE_URL, null, null, Collections.<String, String>emptyMap());
        }

        public static Config legacy(boolean enabled, String endpoint, String apiKey) {
            return new Config(enabled, MODE_AUTO, MinerUConfig.DEFAULT_BASE_URL,
                    MinerUConfig.DEFAULT_LITE_BASE_URL, endpoint, apiKey, Collections.<String, String>emptyMap());
        }

        public boolean isEnabled() { return enabled; }
        public String getMode() { return mode; }
        public String getBaseUrl() { return baseUrl; }
        public String getLiteBaseUrl() { return liteBaseUrl; }
        public String getEndpoint() { return endpoint; }
        public String getApiKey() { return apiKey; }
        public Map<String, String> getEnv() { return env; }
        public long getPollIntervalMs() { return pollIntervalMs; }
        public long getPollTimeoutMs() { return pollTimeoutMs; }
    }

    public static final class EffectiveStatus {
        private final boolean enabled;
        private final String configuredMode;
        private final String effectiveMode;
        private final String effectiveUrl;
        private final String v4BaseUrl;
        private final String liteBaseUrl;
        private final boolean apiKeyConfigured;
        private final String apiKeySource;
        private final boolean valid;
        private final String reason;
        private final String cacheKey;

        EffectiveStatus(boolean enabled, String configuredMode, String effectiveMode, String effectiveUrl,
                        String v4BaseUrl, String liteBaseUrl, boolean apiKeyConfigured, String apiKeySource,
                        boolean valid, String reason, String cacheKey) {
            this.enabled = enabled;
            this.configuredMode = configuredMode;
            this.effectiveMode = effectiveMode;
            this.effectiveUrl = effectiveUrl == null ? "" : effectiveUrl;
            this.v4BaseUrl = v4BaseUrl;
            this.liteBaseUrl = liteBaseUrl;
            this.apiKeyConfigured = apiKeyConfigured;
            this.apiKeySource = apiKeySource;
            this.valid = valid;
            this.reason = reason;
            this.cacheKey = cacheKey;
        }

        public boolean isEnabled() { return enabled; }
        public String getConfiguredMode() { return configuredMode; }
        public String getEffectiveMode() { return effectiveMode; }
        public String getEffectiveUrl() { return effectiveUrl; }
        public String getV4BaseUrl() { return v4BaseUrl; }
        public String getLiteBaseUrl() { return liteBaseUrl; }
        public boolean isApiKeyConfigured() { return apiKeyConfigured; }
        public String getApiKeySource() { return apiKeySource; }
        public boolean isValid() { return valid; }
        public String getReason() { return reason; }
        public String getCacheKey() { return cacheKey; }

        public boolean supportsStructuredLayout() {
            return EFFECTIVE_CLOUD_V4.equals(effectiveMode) || EFFECTIVE_SELF_HOSTED.equals(effectiveMode);
        }
    }

    static final class ParseOutcome {
        private final String markdown;
        private final LoadedDocument loadedDocument;
        private final String engineMode;
        private final String effectiveUrl;

        ParseOutcome(String markdown, LoadedDocument loadedDocument, String engineMode, String effectiveUrl) {
            this.markdown = markdown;
            this.loadedDocument = loadedDocument;
            this.engineMode = engineMode;
            this.effectiveUrl = effectiveUrl;
        }

        String getMarkdown() { return markdown; }
        LoadedDocument getLoadedDocument() { return loadedDocument; }
        String getEngineMode() { return engineMode; }
        String getEffectiveUrl() { return effectiveUrl; }
    }

    private final OkHttpClient sharedClient;

    DocumentParserMinerUClient() {
        this.sharedClient = new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .readTimeout(300, TimeUnit.SECONDS)
                .build();
    }

    public static String normalizeConfiguredMode(String rawMode) {
        return DocumentParserMinerUResolver.normalizeConfiguredMode(rawMode);
    }

    public static EffectiveStatus resolveEffectiveStatus(Config config) {
        return DocumentParserMinerUResolver.resolveEffectiveStatus(config);
    }

    ParseOutcome parse(Config config, Path file, String fileName, String mimeType,
                       byte[] bytes, IngestionSource source) {
        EffectiveStatus status = resolveEffectiveStatus(config);
        if (!status.isEnabled() || !status.isValid()) {
            return null;
        }
        DocumentParserMinerUResolver.ResolvedKey key = DocumentParserMinerUResolver.resolveApiKey(config);
        try {
            if (EFFECTIVE_CLOUD_V4.equals(status.getEffectiveMode())) {
                return parseCloudV4(config, status, key.value, file, fileName, bytes, source);
            }
            if (EFFECTIVE_CLOUD_LITE.equals(status.getEffectiveMode())) {
                return parseCloudLite(config, status, fileName, bytes);
            }
            if (EFFECTIVE_SELF_HOSTED.equals(status.getEffectiveMode())) {
                return parseSelfHosted(status, key.value, file, fileName, source);
            }
            if (EFFECTIVE_CUSTOM.equals(status.getEffectiveMode())) {
                return parseCustomJson(status.getEffectiveUrl(), key.value, fileName, mimeType, bytes);
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    private ParseOutcome parseCloudV4(Config config, EffectiveStatus status, String apiKey,
                                      Path file, String fileName, byte[] bytes,
                                      IngestionSource source) throws IOException {
        if (bytes == null || bytes.length == 0 || bytes.length > MinerUDocumentParser.MAX_PRECISE_BYTES) {
            return null;
        }
        MinerUConfig minerUConfig = new MinerUConfig();
        minerUConfig.setApiKey(apiKey);
        minerUConfig.setBaseUrl(status.getEffectiveUrl());
        minerUConfig.setLiteBaseUrl(status.getLiteBaseUrl());
        minerUConfig.setPollIntervalMs(config.getPollIntervalMs());
        minerUConfig.setPollTimeoutMs(config.getPollTimeoutMs());

        MinerUService service = new MinerUService(minerUConfig, sharedClient);
        MinerUTaskStatus taskStatus = service.uploadAndWait(fileName, bytes);
        MinerUExtractResult extractResult = service.downloadAndExtract(taskStatus.getFullZipUrl());
        String markdown = extractResult == null ? null : extractResult.getMarkdown();
        if (DocumentParserMinerUResolver.trimToNull(markdown) == null) {
            return null;
        }
        IngestionSource effectiveSource = buildEffectiveSource(file, fileName, source);
        LoadedDocument loaded = MinerUDocumentLoader.toLoadedDocument(effectiveSource, extractResult);
        return new ParseOutcome(markdown, loaded, EFFECTIVE_CLOUD_V4, status.getEffectiveUrl());
    }

    private ParseOutcome parseCloudLite(Config config, EffectiveStatus status,
                                        String fileName, byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0 || bytes.length > MinerUDocumentParser.MAX_LITE_BYTES) {
            return null;
        }
        MinerUConfig minerUConfig = new MinerUConfig();
        minerUConfig.setApiKey(null);
        minerUConfig.setBaseUrl(status.getV4BaseUrl());
        minerUConfig.setLiteBaseUrl(status.getEffectiveUrl());
        minerUConfig.setPollIntervalMs(config.getPollIntervalMs());
        minerUConfig.setPollTimeoutMs(config.getPollTimeoutMs());

        MinerUService service = new MinerUService(minerUConfig, sharedClient);
        String markdown = service.liteParseByFile(fileName, bytes);
        if (DocumentParserMinerUResolver.trimToNull(markdown) == null) {
            return null;
        }
        return new ParseOutcome(markdown, null, EFFECTIVE_CLOUD_LITE, status.getEffectiveUrl());
    }

    private ParseOutcome parseSelfHosted(EffectiveStatus status, String apiKey,
                                         Path file, String fileName,
                                         IngestionSource source) throws Exception {
        if (file == null) {
            return null;
        }
        String effectiveUrl = status.getEffectiveUrl();
        String baseUrl = DocumentParserMinerUResolver.stripTrailingFileParse(effectiveUrl);
        SelfHostedMinerUDocumentLoader loader = SelfHostedMinerUDocumentLoader.builder()
                .baseUrl(baseUrl)
                .parsePath(SelfHostedMinerUDocumentLoader.DEFAULT_PARSE_PATH)
                .apiKey(apiKey)
                .okHttpClient(sharedClient)
                .build();
        IngestionSource effectiveSource = buildEffectiveSource(file, fileName, source);
        LoadedDocument loaded = loader.load(effectiveSource);
        if (loaded == null || DocumentParserMinerUResolver.trimToNull(loaded.getContent()) == null) {
            return null;
        }
        return new ParseOutcome(loaded.getContent(), loaded, EFFECTIVE_SELF_HOSTED, effectiveUrl);
    }

    private ParseOutcome parseCustomJson(String endpoint, String apiKey, String fileName,
                                         String mimeType, byte[] bytes) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Accept", "application/json, text/markdown, text/plain");
            if (apiKey != null) {
                conn.setRequestProperty("Authorization", "Bearer " + apiKey);
            }
            Map<String, Object> reqBody = new LinkedHashMap<String, Object>();
            reqBody.put("file_name", fileName);
            reqBody.put("mime_type", mimeType);
            reqBody.put("content_base64", Base64.getEncoder().encodeToString(bytes));
            byte[] payload = CliJson.toJson(reqBody).getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                return null;
            }
            String respText;
            try (InputStream is = conn.getInputStream()) {
                respText = new String(readAllBytes(is), StandardCharsets.UTF_8);
            }
            String md = extractCustomMarkdown(respText, conn.getContentType());
            if (DocumentParserMinerUResolver.trimToNull(md) == null) {
                return null;
            }
            return new ParseOutcome(md, null, EFFECTIVE_CUSTOM, endpoint);
        } catch (IOException | RuntimeException ignored) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String extractCustomMarkdown(String respText, String contentType) {
        if (contentType != null && (contentType.contains("text/markdown") || contentType.contains("text/plain"))) {
            return respText;
        }
        ObjectNode obj = CliJson.parseObjectOrNull(respText);
        if (obj == null) {
            return respText;
        }
        String direct = firstNonBlank(
                CliJson.getString(obj, "markdown"),
                CliJson.getString(obj, "md_content"),
                CliJson.getString(obj, "content"),
                CliJson.getString(obj, "text"));
        if (direct != null) {
            return direct;
        }
        JsonNode dataNode = obj.has("data") ? obj.get("data") : obj.get("result");
        if (dataNode != null && dataNode.isObject()) {
            return firstNonBlank(
                    CliJson.getString(dataNode, "markdown"),
                    CliJson.getString(dataNode, "md_content"),
                    CliJson.getString(dataNode, "content"),
                    CliJson.getString(dataNode, "text"));
        }
        return null;
    }

    private static IngestionSource buildEffectiveSource(Path file, String fileName, IngestionSource original) {
        if (original != null) {
            if (original.getFile() != null) {
                return original;
            }
            if (file != null) {
                return IngestionSource.builder()
                        .file(file.toFile())
                        .name(firstNonBlank(original.getName(), fileName))
                        .path(firstNonBlank(original.getPath(), file.toString()))
                        .uri(original.getUri())
                        .metadata(original.getMetadata())
                        .build();
            }
            return original;
        }
        return IngestionSource.builder()
                .file(file == null ? null : file.toFile())
                .name(fileName)
                .path(file == null ? null : file.toString())
                .build();
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) {
                baos.write(buf, 0, n);
            }
        }
        return baos.toByteArray();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }
}
