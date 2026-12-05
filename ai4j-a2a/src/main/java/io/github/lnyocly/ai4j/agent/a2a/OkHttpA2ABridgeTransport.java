package io.github.lnyocly.ai4j.agent.a2a;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * OkHttp-backed A2A 1.0 JSON-RPC 2.0 HTTP transport for cross-tenant peer bridging.
 *
 * <p>Accepts an injectable {@link OkHttpClient} for deterministic offline {@code MockWebServer}
 * tests and shuts down internally created executors cleanly on {@link #close()}.</p>
 */
public final class OkHttpA2ABridgeTransport implements AutoCloseable {

    private static final MediaType JSON_MEDIA_TYPE = MediaType.get("application/json; charset=utf-8");

    private final OkHttpClient client;
    private final boolean ownsClient;

    public OkHttpA2ABridgeTransport() {
        this(new OkHttpClient.Builder()
                .connectTimeout(10L, TimeUnit.SECONDS)
                .readTimeout(30L, TimeUnit.SECONDS)
                .writeTimeout(30L, TimeUnit.SECONDS)
                .build(), true);
    }

    public OkHttpA2ABridgeTransport(OkHttpClient client) {
        this(requireClient(client), false);
    }

    private OkHttpA2ABridgeTransport(OkHttpClient client, boolean ownsClient) {
        this.client = client;
        this.ownsClient = ownsClient;
    }

    private static OkHttpClient requireClient(OkHttpClient client) {
        if (client == null) {
            throw new IllegalArgumentException("OkHttpClient is required");
        }
        return client;
    }

    /** Sends an A2A 1.0 JSON-RPC 2.0 request authenticated by a scoped Bearer token. */
    public Map<String, Object> sendJsonRpc(String targetEndpoint,
                                           String bearerToken,
                                           Map<String, Object> jsonRpcPayload) throws IOException {
        if (targetEndpoint == null || targetEndpoint.trim().isEmpty()) {
            throw new IllegalArgumentException("targetEndpoint is required");
        }
        if (bearerToken == null || bearerToken.trim().isEmpty()) {
            throw new IllegalArgumentException("bearerToken is required");
        }
        if (jsonRpcPayload == null) {
            throw new IllegalArgumentException("jsonRpcPayload is required");
        }
        String jsonBody = A2AJson.toJson(jsonRpcPayload);
        Request request = new Request.Builder()
                .url(targetEndpoint.trim())
                .header("Authorization", "Bearer " + bearerToken.trim())
                .header("Accept", "application/json")
                .header(A2ABridgeProtocol.A2A_VERSION_HEADER, A2ABridgeProtocol.A2A_PROTOCOL_VERSION)
                .header(A2ABridgeProtocol.A2A_EXTENSIONS_HEADER, A2ABridgeProtocol.EXTENSION_URI)
                .post(RequestBody.create(jsonBody, JSON_MEDIA_TYPE))
                .build();

        try (Response response = client.newCall(request).execute()) {
            ResponseBody body = response.body();
            String responseText = body == null ? "" : body.string();
            if (!response.isSuccessful()) {
                throw new IOException("A2A bridge HTTP " + response.code() + ": " + responseText);
            }
            Map<String, Object> parsed = A2AJson.parseMap(responseText);
            if (parsed == null) {
                throw new IOException("A2A bridge returned an empty JSON-RPC response");
            }
            Object error = parsed.get("error");
            if (error != null) {
                throw new IOException("A2A bridge JSON-RPC error: " + A2AJson.toJson(error));
            }
            return parsed;
        }
    }

    @Override
    public void close() {
        if (ownsClient) {
            client.dispatcher().executorService().shutdown();
            client.connectionPool().evictAll();
        }
    }
}
