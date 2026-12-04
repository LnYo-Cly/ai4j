package io.github.lnyocly.ai4j.harness;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Pure Java 8 S3 / MinIO compatible {@link HarnessBlobStore} implementation
 * using AWS SigV4 ({@link AwsSigV4Signer}) over {@link HttpURLConnection}.
 *
 * <p>Introduces zero AWS SDK or external HTTP client dependencies. Objects are
 * stored under {@code [keyPrefix/]<tenantId>/<harnessId>/<sha256>} with
 * content-addressed {@code HEAD}-before-{@code PUT} deduplication and strict
 * tenant boundary checks.</p>
 */
public final class S3HarnessBlobStore implements HarnessBlobStore {

    public static final String BACKEND_ID = "s3";
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;
    private static final int DEFAULT_READ_TIMEOUT_MS = 30_000;

    private final URI endpoint;
    private final String bucket;
    private final String region;
    private final String accessKey;
    private final String secretKey;
    private final String sessionToken;
    private final String keyPrefix;
    private final boolean pathStyleAccess;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    private S3HarnessBlobStore(Builder builder) {
        String rawEndpoint = HarnessSupport.requireText(builder.endpoint, "s3 endpoint");
        this.endpoint = URI.create(rawEndpoint.endsWith("/")
                ? rawEndpoint.substring(0, rawEndpoint.length() - 1) : rawEndpoint);
        if (this.endpoint.getScheme() == null || this.endpoint.getHost() == null) {
            throw new HarnessValidationException("s3 endpoint must include scheme and host: " + rawEndpoint);
        }
        this.bucket = HarnessBlobKeys.requireSafeSegment(builder.bucket, "s3 bucket");
        this.region = HarnessSupport.trimToNull(builder.region) == null ? "us-east-1" : builder.region.trim();
        this.accessKey = HarnessSupport.requireText(builder.accessKey, "s3 accessKey");
        this.secretKey = HarnessSupport.requireText(builder.secretKey, "s3 secretKey");
        this.sessionToken = HarnessSupport.trimToNull(builder.sessionToken);
        this.keyPrefix = normalizePrefix(builder.keyPrefix);
        this.pathStyleAccess = builder.pathStyleAccess;
        this.connectTimeoutMs = builder.connectTimeoutMs > 0 ? builder.connectTimeoutMs : DEFAULT_CONNECT_TIMEOUT_MS;
        this.readTimeoutMs = builder.readTimeoutMs > 0 ? builder.readTimeoutMs : DEFAULT_READ_TIMEOUT_MS;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public String getBackendId() {
        return BACKEND_ID;
    }

    @Override
    public HarnessBlobRecord put(String tenantId,
                                 String harnessId,
                                 byte[] content,
                                 String contentType,
                                 String entityType,
                                 String entityId,
                                 String createdBy,
                                 Map<String, Object> metadata) {
        String safeTenant = HarnessBlobKeys.requireSafeTenantId(tenantId);
        String safeHarness = HarnessBlobKeys.requireSafeHarnessId(harnessId);
        byte[] bytes = content == null ? new byte[0] : content;
        String sha256 = HarnessBlobKeys.sha256Hex(bytes);
        String key = HarnessBlobKeys.storageKey(safeTenant, safeHarness, sha256);
        String effectiveContentType = HarnessSupport.trimToNull(contentType) == null
                ? "application/octet-stream" : contentType.trim();

        if (!exists(safeTenant, safeHarness, sha256)) {
            Response resp = execute("PUT", key, effectiveContentType, bytes);
            if (resp.statusCode < 200 || resp.statusCode >= 300) {
                throw new HarnessStoreException("S3 PUT failed (" + resp.statusCode + ") for " + key
                        + ": " + resp.bodyText());
            }
        }

        return HarnessBlobRecord.builder()
                .blobId(HarnessSupport.valueOrGenerated(null, "blob_"))
                .tenantId(safeTenant)
                .harnessId(safeHarness)
                .sha256(sha256)
                .storageBackend(BACKEND_ID)
                .storageKey(key)
                .contentType(effectiveContentType)
                .sizeBytes(bytes.length)
                .entityType(HarnessSupport.trimToNull(entityType))
                .entityId(HarnessSupport.trimToNull(entityId))
                .createdBy(HarnessSupport.trimToNull(createdBy))
                .createdAtEpochMs(HarnessSupport.now())
                .metadata(HarnessSupport.copyMap(metadata))
                .build();
    }

    @Override
    public byte[] get(String tenantId, String harnessId, String sha256) {
        String key = HarnessBlobKeys.storageKey(tenantId, harnessId, sha256);
        Response resp = execute("GET", key, null, null);
        if (resp.statusCode == 404) {
            throw new HarnessConflictException(HarnessBlobKeys.ERROR_BLOB_NOT_FOUND,
                    "S3 blob not found: " + key);
        }
        if (resp.statusCode < 200 || resp.statusCode >= 300) {
            throw new HarnessStoreException("S3 GET failed (" + resp.statusCode + ") for " + key
                    + ": " + resp.bodyText());
        }
        return resp.body;
    }

    @Override
    public byte[] get(String callerTenantId, HarnessBlobRecord record) {
        HarnessBlobKeys.assertTenantMatch(callerTenantId, record);
        return get(record.getTenantId(), record.getHarnessId(), record.getSha256());
    }

    @Override
    public boolean exists(String tenantId, String harnessId, String sha256) {
        String key = HarnessBlobKeys.storageKey(tenantId, harnessId, sha256);
        Response resp = execute("HEAD", key, null, null);
        if (resp.statusCode == 404) {
            return false;
        }
        if (resp.statusCode >= 200 && resp.statusCode < 300) {
            return true;
        }
        throw new HarnessStoreException("S3 HEAD failed (" + resp.statusCode + ") for " + key
                + ": " + resp.bodyText());
    }

    @Override
    public boolean delete(String tenantId, String harnessId, String sha256) {
        String key = HarnessBlobKeys.storageKey(tenantId, harnessId, sha256);
        Response resp = execute("DELETE", key, null, null);
        if (resp.statusCode == 404) {
            return false;
        }
        if (resp.statusCode >= 200 && resp.statusCode < 300) {
            return true;
        }
        throw new HarnessStoreException("S3 DELETE failed (" + resp.statusCode + ") for " + key
                + ": " + resp.bodyText());
    }

    @Override
    public void close() {
        // Stateless HttpURLConnection client.
    }

    private Response execute(String method, String storageKey, String contentType, byte[] body) {
        String objectKey = keyPrefix == null ? storageKey : keyPrefix + "/" + storageKey;
        String targetHost;
        String canonicalUri;
        String basePath = endpoint.getRawPath() == null ? "" : endpoint.getRawPath();
        while (basePath.endsWith("/")) {
            basePath = basePath.substring(0, basePath.length() - 1);
        }
        if (pathStyleAccess) {
            targetHost = formatHostHeader(endpoint.getHost(), endpoint.getPort(), endpoint.getScheme());
            canonicalUri = basePath + "/" + bucket + "/" + objectKey;
        } else {
            String virtualHost = bucket + "." + endpoint.getHost();
            targetHost = formatHostHeader(virtualHost, endpoint.getPort(), endpoint.getScheme());
            canonicalUri = basePath + "/" + objectKey;
        }
        String encodedUri = AwsSigV4Signer.encodeUriPath(canonicalUri);
        String fullUrl = endpoint.getScheme() + "://" + targetHost + encodedUri;

        Map<String, String> signedHeaders = AwsSigV4Signer.signHeaders(
                method, canonicalUri, "", targetHost, region,
                accessKey, secretKey, sessionToken, contentType, body, HarnessSupport.now());

        HttpURLConnection conn = null;
        try {
            URL url = new URL(fullUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            for (Map.Entry<String, String> header : signedHeaders.entrySet()) {
                if (!"Host".equalsIgnoreCase(header.getKey())) {
                    conn.setRequestProperty(header.getKey(), header.getValue());
                }
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Length", String.valueOf(body.length));
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                    out.flush();
                }
            }
            int status = conn.getResponseCode();
            byte[] responseBytes = readStream(conn, status);
            return new Response(status, "HEAD".equals(method) ? new byte[0] : responseBytes);
        } catch (IOException e) {
            throw new HarnessStoreException("S3 " + method + " I/O failure for " + storageKey
                    + ": " + e.getMessage(), e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static byte[] readStream(HttpURLConnection conn, int status) throws IOException {
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (stream == null) {
            return new byte[0];
        }
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String formatHostHeader(String host, int port, String scheme) {
        if (port <= 0) {
            return host;
        }
        if (("http".equalsIgnoreCase(scheme) && port == 80)
                || ("https".equalsIgnoreCase(scheme) && port == 443)) {
            return host;
        }
        return host + ":" + port;
    }

    private static String normalizePrefix(String raw) {
        String trimmed = HarnessSupport.trimToNull(raw);
        if (trimmed == null) {
            return null;
        }
        String stripped = trimmed;
        while (stripped.startsWith("/")) {
            stripped = stripped.substring(1);
        }
        while (stripped.endsWith("/")) {
            stripped = stripped.substring(0, stripped.length() - 1);
        }
        if (stripped.isEmpty()) {
            return null;
        }
        String[] parts = stripped.split("/");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            String safe = HarnessBlobKeys.requireSafeSegment(part, "s3 keyPrefix segment");
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(safe);
        }
        return sb.toString();
    }

    private static final class Response {
        final int statusCode;
        final byte[] body;

        Response(int statusCode, byte[] body) {
            this.statusCode = statusCode;
            this.body = body == null ? new byte[0] : body;
        }

        String bodyText() {
            return body.length == 0 ? "" : new String(body, StandardCharsets.UTF_8);
        }
    }

    public static final class Builder {
        private String endpoint;
        private String bucket;
        private String region = "us-east-1";
        private String accessKey;
        private String secretKey;
        private String sessionToken;
        private String keyPrefix;
        private boolean pathStyleAccess = true;
        private int connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MS;
        private int readTimeoutMs = DEFAULT_READ_TIMEOUT_MS;

        public Builder endpoint(String endpoint) {
            this.endpoint = endpoint;
            return this;
        }

        public Builder bucket(String bucket) {
            this.bucket = bucket;
            return this;
        }

        public Builder region(String region) {
            this.region = region;
            return this;
        }

        public Builder accessKey(String accessKey) {
            this.accessKey = accessKey;
            return this;
        }

        public Builder secretKey(String secretKey) {
            this.secretKey = secretKey;
            return this;
        }

        public Builder sessionToken(String sessionToken) {
            this.sessionToken = sessionToken;
            return this;
        }

        public Builder keyPrefix(String keyPrefix) {
            this.keyPrefix = keyPrefix;
            return this;
        }

        public Builder pathStyleAccess(boolean pathStyleAccess) {
            this.pathStyleAccess = pathStyleAccess;
            return this;
        }

        public Builder connectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
            return this;
        }

        public Builder readTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
            return this;
        }

        public S3HarnessBlobStore build() {
            return new S3HarnessBlobStore(this);
        }
    }
}
