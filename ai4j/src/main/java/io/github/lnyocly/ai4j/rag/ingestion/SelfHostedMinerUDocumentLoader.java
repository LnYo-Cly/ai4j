package io.github.lnyocly.ai4j.rag.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.document.TikaUtil;
import io.github.lnyocly.ai4j.document.mineru.MinerUExtractResult;
import io.github.lnyocly.ai4j.exception.HttpErrorDecoder;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Document loader for enterprise self-hosted MinerU HTTP services (e.g. {@code POST /file_parse}).
 *
 * <p>Sends a multipart file upload and handles both JSON responses (flat {@code md_content} /
 * {@code content_list} / {@code images}, MinerU 2.x {@code results.<doc>} map, or {@code data} envelope)
 * and ZIP archive responses, emitting a {@link LoadedDocument} with Markdown, normalized
 * {@link LoadedLayoutBlock}s, and binary {@link MediaAsset}s.</p>
 */
public class SelfHostedMinerUDocumentLoader implements DocumentLoader {

    public static final String DEFAULT_PARSE_PATH = "/file_parse";
    public static final long DEFAULT_CONNECT_TIMEOUT_SECONDS = 30L;
    public static final long DEFAULT_WRITE_TIMEOUT_SECONDS = 120L;
    public static final long DEFAULT_READ_TIMEOUT_SECONDS = 300L;

    private static final long DEFAULT_READ_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(DEFAULT_READ_TIMEOUT_SECONDS);
    private static final MediaType OCTET_STREAM = MediaType.get("application/octet-stream");

    private final String baseUrl;
    private final String parsePath;
    private final String apiKey;
    private final String backend;
    private final String langList;
    private final String parseMethod;
    private final Map<String, String> extraHeaders;
    private final OkHttpClient okHttpClient;

    public SelfHostedMinerUDocumentLoader(String baseUrl) {
        this(builder().baseUrl(baseUrl));
    }

    public SelfHostedMinerUDocumentLoader(String baseUrl, OkHttpClient okHttpClient) {
        this(builder().baseUrl(baseUrl).okHttpClient(okHttpClient));
    }

    private SelfHostedMinerUDocumentLoader(Builder builder) {
        if (StringUtils.isBlank(builder.baseUrl)) {
            throw new IllegalArgumentException("baseUrl is required");
        }
        String trimmed = builder.baseUrl.trim();
        this.baseUrl = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        String path = StringUtils.isBlank(builder.parsePath) ? DEFAULT_PARSE_PATH : builder.parsePath.trim();
        this.parsePath = path.startsWith("/") ? path : "/" + path;
        this.apiKey = builder.apiKey;
        this.backend = builder.backend;
        this.langList = builder.langList;
        this.parseMethod = builder.parseMethod;
        this.extraHeaders = builder.extraHeaders == null
                ? Collections.<String, String>emptyMap()
                : new LinkedHashMap<String, String>(builder.extraHeaders);
        this.okHttpClient = resolveHttpClient(builder.okHttpClient, builder.readTimeoutMillis);
    }

    private static OkHttpClient resolveHttpClient(OkHttpClient supplied, Long explicitReadTimeoutMillis) {
        if (supplied == null) {
            long readTimeoutMs = explicitReadTimeoutMillis != null
                    ? explicitReadTimeoutMillis.longValue()
                    : DEFAULT_READ_TIMEOUT_MILLIS;
            return new OkHttpClient.Builder()
                    .connectTimeout(DEFAULT_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .writeTimeout(DEFAULT_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                    .build();
        }
        if (explicitReadTimeoutMillis != null) {
            return supplied.newBuilder()
                    .readTimeout(explicitReadTimeoutMillis.longValue(), TimeUnit.MILLISECONDS)
                    .build();
        }
        int existingReadMs = supplied.readTimeoutMillis();
        if (existingReadMs > 0 && existingReadMs < DEFAULT_READ_TIMEOUT_MILLIS) {
            return supplied.newBuilder()
                    .readTimeout(DEFAULT_READ_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                    .build();
        }
        return supplied;
    }

    public long getReadTimeoutMillis() {
        return okHttpClient.readTimeoutMillis();
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public boolean supports(IngestionSource source) {
        return source != null && source.getFile() != null;
    }

    @Override
    public LoadedDocument load(IngestionSource source) throws Exception {
        if (source == null || source.getFile() == null) {
            throw new IllegalArgumentException("SelfHostedMinerUDocumentLoader requires a file source");
        }
        File file = source.getFile();
        byte[] fileBytes = Files.readAllBytes(file.toPath());
        String mimeType = detectMimeTypeSafe(file);
        MediaType fileMediaType = mimeType == null ? OCTET_STREAM : MediaType.parse(mimeType);
        if (fileMediaType == null) {
            fileMediaType = OCTET_STREAM;
        }

        MultipartBody.Builder multipart = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("files", file.getName(), RequestBody.create(fileBytes, fileMediaType))
                .addFormDataPart("return_md", "true")
                .addFormDataPart("return_content_list", "true")
                .addFormDataPart("return_images", "true");
        if (StringUtils.isNotBlank(backend)) {
            multipart.addFormDataPart("backend", backend.trim());
        }
        if (StringUtils.isNotBlank(langList)) {
            multipart.addFormDataPart("lang_list", langList.trim());
        }
        if (StringUtils.isNotBlank(parseMethod)) {
            multipart.addFormDataPart("parse_method", parseMethod.trim());
        }

        String endpoint = baseUrl + parsePath;
        Request.Builder requestBuilder = new Request.Builder()
                .url(endpoint)
                .post(multipart.build());
        if (StringUtils.isNotBlank(apiKey)) {
            requestBuilder.header("Authorization", "Bearer " + apiKey.trim());
        }
        for (Map.Entry<String, String> header : extraHeaders.entrySet()) {
            if (StringUtils.isNotBlank(header.getKey()) && header.getValue() != null) {
                requestBuilder.header(header.getKey().trim(), header.getValue());
            }
        }

        byte[] responseBytes;
        String contentType;
        try (Response response = okHttpClient.newCall(requestBuilder.build()).execute()) {
            if (!response.isSuccessful()) {
                throw HttpErrorDecoder.decode(response);
            }
            contentType = response.header("Content-Type");
            ResponseBody body = response.body();
            responseBytes = body == null ? new byte[0] : body.bytes();
        }

        MinerUExtractResult extractResult = parseResponse(responseBytes, contentType);
        LoadedDocument loaded = MinerUDocumentLoader.toLoadedDocument(source, extractResult);
        Map<String, Object> metadata = new LinkedHashMap<String, Object>(loaded.getMetadata());
        metadata.put("parser", "mineru-self-hosted");
        metadata.put("endpoint", endpoint);
        if (mimeType != null) {
            metadata.put("mimeType", mimeType);
        }
        return loaded.toBuilder()
                .mimeType(mimeType == null ? loaded.getMimeType() : mimeType)
                .metadata(metadata)
                .build();
    }

    static MinerUExtractResult parseResponse(byte[] responseBytes, String contentType) throws IOException {
        if (responseBytes == null || responseBytes.length == 0) {
            throw new IOException("Self-hosted MinerU returned an empty response");
        }
        boolean looksZip = (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("zip"))
                || (responseBytes.length >= 2 && responseBytes[0] == 0x50 && responseBytes[1] == 0x4B);
        if (looksZip) {
            return MinerUExtractResult.fromZip(responseBytes);
        }

        String json = new String(responseBytes, StandardCharsets.UTF_8);
        JsonNode root = JsonCodec.readTree(json);
        JsonNode payload = unwrapPayload(root);

        String markdown = firstText(payload, "md_content", "markdown", "full_md");
        String contentListJson = extractContentListJson(payload);
        Map<String, byte[]> images = extractImages(payload.get("images"));

        return MinerUExtractResult.builder()
                .markdown(markdown)
                .contentListJson(contentListJson)
                .images(images)
                .build();
    }

    private static JsonNode unwrapPayload(JsonNode root) {
        if (root == null || !root.isObject()) {
            return root;
        }
        JsonNode results = root.get("results");
        if (results != null && results.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = results.fields();
            if (fields.hasNext()) {
                JsonNode first = fields.next().getValue();
                if (first != null && first.isObject()) {
                    return first;
                }
            }
        }
        JsonNode data = root.get("data");
        if (data != null && data.isObject()) {
            return data;
        }
        return root;
    }

    private static String extractContentListJson(JsonNode payload) {
        if (payload == null) {
            return null;
        }
        JsonNode node = payload.get("content_list");
        if (node == null) {
            node = payload.get("content_list_json");
        }
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        return JsonCodec.toJson(node);
    }

    private static Map<String, byte[]> extractImages(JsonNode imagesNode) {
        if (imagesNode == null || !imagesNode.isObject()) {
            return new LinkedHashMap<String, byte[]>();
        }
        Map<String, byte[]> images = new LinkedHashMap<String, byte[]>();
        Iterator<Map.Entry<String, JsonNode>> fields = imagesNode.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            JsonNode value = entry.getValue();
            if (value == null || !value.isTextual()) {
                continue;
            }
            byte[] decoded = decodeBase64Payload(value.asText());
            if (decoded != null && decoded.length > 0) {
                images.put(entry.getKey(), decoded);
            }
        }
        return images;
    }

    static byte[] decodeBase64Payload(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        String candidate = raw.trim();
        int comma = candidate.indexOf(',');
        if (candidate.startsWith("data:") && comma >= 0) {
            candidate = candidate.substring(comma + 1);
        }
        try {
            return Base64.getMimeDecoder().decode(candidate);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String firstText(JsonNode node, String... fieldNames) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String field : fieldNames) {
            JsonNode child = node.get(field);
            if (child != null && child.isTextual()) {
                return child.asText();
            }
        }
        return null;
    }

    private static String detectMimeTypeSafe(File file) {
        try {
            return TikaUtil.detectMimeType(file);
        } catch (IOException ignored) {
            return null;
        }
    }

    public static final class Builder {
        private String baseUrl;
        private String parsePath = DEFAULT_PARSE_PATH;
        private String apiKey;
        private String backend;
        private String langList;
        private String parseMethod;
        private Map<String, String> extraHeaders;
        private OkHttpClient okHttpClient;
        private Long readTimeoutMillis;

        public Builder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        public Builder parsePath(String parsePath) {
            this.parsePath = parsePath;
            return this;
        }

        public Builder apiKey(String apiKey) {
            this.apiKey = apiKey;
            return this;
        }

        public Builder backend(String backend) {
            this.backend = backend;
            return this;
        }

        public Builder langList(String langList) {
            this.langList = langList;
            return this;
        }

        public Builder parseMethod(String parseMethod) {
            this.parseMethod = parseMethod;
            return this;
        }

        public Builder extraHeaders(Map<String, String> extraHeaders) {
            this.extraHeaders = extraHeaders;
            return this;
        }

        public Builder okHttpClient(OkHttpClient okHttpClient) {
            this.okHttpClient = okHttpClient;
            return this;
        }

        public Builder readTimeoutSeconds(long readTimeoutSeconds) {
            return readTimeout(readTimeoutSeconds, TimeUnit.SECONDS);
        }

        public Builder readTimeout(long timeout, TimeUnit unit) {
            if (unit == null) {
                throw new IllegalArgumentException("unit is required");
            }
            if (timeout <= 0L) {
                throw new IllegalArgumentException("readTimeout must be positive");
            }
            this.readTimeoutMillis = Long.valueOf(unit.toMillis(timeout));
            return this;
        }

        public SelfHostedMinerUDocumentLoader build() {
            return new SelfHostedMinerUDocumentLoader(this);
        }
    }
}
