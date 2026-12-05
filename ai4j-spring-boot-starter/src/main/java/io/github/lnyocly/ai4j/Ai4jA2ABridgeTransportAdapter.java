package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.agent.a2a.OkHttpA2ABridgeTransport;
import io.github.lnyocly.ai4j.harness.peer.CrossTenantA2ATransport;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.DisposableBean;

import java.io.IOException;
import java.util.Map;

/**
 * Classloader-isolated Spring adapter binding {@code ai4j-a2a}'s {@link OkHttpA2ABridgeTransport}
 * to {@link CrossTenantA2ATransport} with deterministic executor cleanup on bean destruction.
 */
final class Ai4jA2ABridgeTransportAdapter implements CrossTenantA2ATransport, DisposableBean {

    private final OkHttpA2ABridgeTransport delegate;

    Ai4jA2ABridgeTransportAdapter() {
        this.delegate = new OkHttpA2ABridgeTransport();
    }

    Ai4jA2ABridgeTransportAdapter(OkHttpClient client) {
        this.delegate = new OkHttpA2ABridgeTransport(client);
    }

    @Override
    public Map<String, Object> sendJsonRpc(String targetEndpoint,
                                           String bearerToken,
                                           Map<String, Object> jsonRpcPayload) throws IOException {
        return delegate.sendJsonRpc(targetEndpoint, bearerToken, jsonRpcPayload);
    }

    @Override
    public void destroy() {
        delegate.close();
    }
}
