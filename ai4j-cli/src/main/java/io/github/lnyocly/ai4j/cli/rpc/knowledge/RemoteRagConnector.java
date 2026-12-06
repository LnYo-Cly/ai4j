package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Thin HTTP connector to remote enterprise {@code ai4j-spring-boot-starter} {@code /api/rag}
 * endpoints ({@code /search}, {@code /assets/{assetId}}, optional {@code /ingest} and
 * {@code /documents/{dataset}/{documentId}}).
 *
 * <p>Attaches Bearer token resolved from {@code ~/.ai4j/knowledge/credentials.json} or
 * {@code ${ENV_VAR}} placeholders, respects remote {@code readOnly} policy, and intentionally
 * maintains zero local enterprise org/user/role tables (ACL is enforced server-side).</p>
 */
public final class RemoteRagConnector {

    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 8_000;
    private static final int DEFAULT_READ_TIMEOUT_MS = 30_000;
    private static final Pattern ENV_PLACEHOLDER_PATTERN = Pattern.compile("^\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\}$");
    private static final Pattern BARE_ENV_VAR_PATTERN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

    public RagResult search(KnowledgeDatasetModels.RemoteConfig remote,
                            String bearerToken,
                            RagQuery query) throws IOException {
        validateRemoteConfig(remote);
        if (query == null || isBlank(query.getQuery())) {
            throw new IllegalArgumentException("query is required");
        }
        String effectiveDataset = firstNonBlank(remote.remoteDataset, query.getDataset());
        RagQuery payload = query.toBuilder()
                .dataset(effectiveDataset)
                .includeTrace(true)
                .build();

        String targetUrl = joinUrl(remote.endpointUrl, "/search");
        HttpResult res = executeJson("POST", targetUrl, bearerToken, JsonCodec.toJson(payload), resolveTimeout(remote));
        if (res.status < 200 || res.status >= 300) {
            throw new IOException("Remote /api/rag/search failed with HTTP " + res.status + ": " + res.bodyAsString());
        }
        RagResult parsed = JsonCodec.fromJson(res.bodyAsString(), RagResult.class);
        return parsed == null ? RagResult.builder().query(query.getQuery()).build() : parsed;
    }

    public RemoteAsset fetchAsset(KnowledgeDatasetModels.RemoteConfig remote,
                                  String bearerToken,
                                  String assetId) throws IOException {
        validateRemoteConfig(remote);
        if (isBlank(assetId)) {
            throw new IllegalArgumentException("assetId is required");
        }
        String encoded = URLEncoder.encode(assetId.trim(), "UTF-8").replace("+", "%20");
        String targetUrl = joinUrl(remote.endpointUrl, "/assets/" + encoded);
        HttpResult res = executeRaw("GET", targetUrl, bearerToken, null, null, resolveTimeout(remote));
        if (res.status == 404) {
            return null;
        }
        if (res.status < 200 || res.status >= 300) {
            throw new IOException("Remote /api/rag/assets failed with HTTP " + res.status + ": " + res.bodyAsString());
        }
        String contentType = isBlank(res.contentType) ? "application/octet-stream" : res.contentType;
        return new RemoteAsset(res.bytes, contentType);
    }

    public IngestionResult ingest(KnowledgeDatasetModels.RemoteConfig remote,
                                  String bearerToken,
                                  Map<String, Object> ingestPayload) throws IOException {
        validateRemoteConfig(remote);
        if (remote.readOnly) {
            throw new IllegalStateException("Remote knowledge dataset is configured as read-only");
        }
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        if (ingestPayload != null) {
            body.putAll(ingestPayload);
        }
        if (!body.containsKey("dataset") && !isBlank(remote.remoteDataset)) {
            body.put("dataset", remote.remoteDataset.trim());
        }
        String targetUrl = joinUrl(remote.endpointUrl, "/ingest");
        HttpResult res = executeJson("POST", targetUrl, bearerToken, JsonCodec.toJson(body), resolveTimeout(remote));
        if (res.status < 200 || res.status >= 300) {
            throw new IOException("Remote /api/rag/ingest failed with HTTP " + res.status + ": " + res.bodyAsString());
        }
        return JsonCodec.fromJson(res.bodyAsString(), IngestionResult.class);
    }

    public boolean deleteDocument(KnowledgeDatasetModels.RemoteConfig remote,
                                  String bearerToken,
                                  String documentId) throws IOException {
        validateRemoteConfig(remote);
        if (remote.readOnly) {
            throw new IllegalStateException("Remote knowledge dataset is configured as read-only");
        }
        if (isBlank(documentId)) {
            throw new IllegalArgumentException("documentId is required");
        }
        String ds = firstNonBlank(remote.remoteDataset, "default");
        String encDs = URLEncoder.encode(ds, "UTF-8").replace("+", "%20");
        String encDoc = URLEncoder.encode(documentId.trim(), "UTF-8").replace("+", "%20");
        String targetUrl = joinUrl(remote.endpointUrl, "/documents/" + encDs + "/" + encDoc);
        HttpResult res = executeRaw("DELETE", targetUrl, bearerToken, null, null, resolveTimeout(remote));
        if (res.status == 404) {
            return false;
        }
        if (res.status < 200 || res.status >= 300) {
            throw new IOException("Remote /api/rag/documents delete failed with HTTP " + res.status + ": " + res.bodyAsString());
        }
        return true;
    }

    public String resolveToken(String datasetId,
                               KnowledgeDatasetModels.RemoteConfig remote,
                               WorkspaceKnowledgeManifest.LocalCredentialsStore credentialsStore,
                               Map<String, String> env) {
        return resolveToken(KnowledgeDatasetModels.DatasetScope.REMOTE, null, datasetId, remote, credentialsStore, env);
    }

    public String resolveToken(KnowledgeDatasetModels.DatasetScope scope,
                               String repoHash,
                               String datasetId,
                               KnowledgeDatasetModels.RemoteConfig remote,
                               WorkspaceKnowledgeManifest.LocalCredentialsStore credentialsStore,
                               Map<String, String> env) {
        if (credentialsStore != null) {
            String stored = repoHash == null
                    ? credentialsStore.getToken(datasetId)
                    : credentialsStore.getToken(scope, repoHash, datasetId);
            if (!isBlank(stored)) {
                return RagModelsConfig.resolvePlaceholderOrLiteral(stored, env);
            }
        }
        if (remote != null && !isBlank(remote.authEnvVar)) {
            return resolveEnvVarReference(remote.authEnvVar, env);
        }
        return null;
    }

    private static String resolveEnvVarReference(String rawRef, Map<String, String> env) {
        String trimmed = rawRef == null ? null : rawRef.trim();
        if (trimmed == null || trimmed.isEmpty()) {
            return null;
        }
        Matcher placeholder = ENV_PLACEHOLDER_PATTERN.matcher(trimmed);
        if (placeholder.matches()) {
            return lookupEnvVar(placeholder.group(1), env);
        }
        if (BARE_ENV_VAR_PATTERN.matcher(trimmed).matches()) {
            return lookupEnvVar(trimmed, env);
        }
        return RagModelsConfig.resolvePlaceholderOrLiteral(trimmed, env);
    }

    private static String lookupEnvVar(String varName, Map<String, String> env) {
        if (isBlank(varName)) {
            return null;
        }
        if (env != null && env.containsKey(varName)) {
            String val = env.get(varName);
            return isBlank(val) ? null : val.trim();
        }
        String sys = System.getenv(varName);
        return isBlank(sys) ? null : sys.trim();
    }

    private static void validateRemoteConfig(KnowledgeDatasetModels.RemoteConfig remote) {
        if (remote == null || isBlank(remote.endpointUrl)) {
            throw new IllegalArgumentException("remote.endpointUrl is required");
        }
        String lower = remote.endpointUrl.trim().toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw new IllegalArgumentException("remote.endpointUrl must use http:// or https://");
        }
    }

    private static int resolveTimeout(KnowledgeDatasetModels.RemoteConfig remote) {
        if (remote != null && remote.timeoutMs != null && remote.timeoutMs.intValue() > 0) {
            return Math.min(120_000, Math.max(1_000, remote.timeoutMs.intValue()));
        }
        return DEFAULT_READ_TIMEOUT_MS;
    }

    private static HttpResult executeJson(String method,
                                          String targetUrl,
                                          String bearerToken,
                                          String jsonBody,
                                          int readTimeoutMs) throws IOException {
        byte[] payload = jsonBody == null ? new byte[0] : jsonBody.getBytes(StandardCharsets.UTF_8);
        return executeRaw(method, targetUrl, bearerToken, "application/json; charset=UTF-8", payload, readTimeoutMs);
    }

    private static HttpResult executeRaw(String method,
                                         String targetUrl,
                                         String bearerToken,
                                         String contentType,
                                         byte[] payload,
                                         int readTimeoutMs) throws IOException {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(targetUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(DEFAULT_CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("Accept", "application/json, */*");
            if (!isBlank(bearerToken)) {
                String tok = bearerToken.trim();
                String header = tok.regionMatches(true, 0, "Bearer ", 0, 7) ? tok : ("Bearer " + tok);
                conn.setRequestProperty("Authorization", header);
            }
            if (payload != null) {
                conn.setDoOutput(true);
                if (!isBlank(contentType)) {
                    conn.setRequestProperty("Content-Type", contentType);
                }
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload);
                }
            }
            int status = conn.getResponseCode();
            InputStream stream = status >= 200 && status < 400 ? conn.getInputStream() : conn.getErrorStream();
            byte[] bytes = readAll(stream);
            return new HttpResult(status, conn.getContentType(), bytes);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String joinUrl(String baseUrl, String suffix) {
        String base = baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String path = suffix.startsWith("/") ? suffix : ("/" + suffix);
        return base + path;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        try (InputStream closeable = in) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = closeable.read(buf)) >= 0) {
                if (n > 0) {
                    baos.write(buf, 0, n);
                }
            }
            return baos.toByteArray();
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (!isBlank(a)) return a.trim();
        if (!isBlank(b)) return b.trim();
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class HttpResult {
        final int status;
        final String contentType;
        final byte[] bytes;

        HttpResult(int status, String contentType, byte[] bytes) {
            this.status = status;
            this.contentType = contentType;
            this.bytes = bytes == null ? new byte[0] : bytes;
        }

        String bodyAsString() {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    public static final class RemoteAsset {
        public final byte[] bytes;
        public final String contentType;

        public RemoteAsset(byte[] bytes, String contentType) {
            this.bytes = bytes == null ? new byte[0] : bytes;
            this.contentType = contentType;
        }
    }
}
