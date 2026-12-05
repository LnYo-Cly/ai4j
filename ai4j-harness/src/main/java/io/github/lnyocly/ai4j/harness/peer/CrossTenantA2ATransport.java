package io.github.lnyocly.ai4j.harness.peer;

import java.io.IOException;
import java.util.Map;

/**
 * Pluggable transport abstraction for outbound cross-tenant A2A JSON-RPC 2.0 requests.
 * Production deployments bind {@code ai4j-a2a}'s HTTP/JSON-RPC adapter while unit tests
 * may inject a loopback {@code MockWebServer} or in-process transport.
 */
public interface CrossTenantA2ATransport {

    /**
     * Dispatches a JSON-RPC 2.0 {@code SendMessage} payload with an explicit scoped Bearer token
     * to the allowlisted {@code targetEndpoint} and returns the parsed JSON-RPC response object.
     */
    Map<String, Object> sendJsonRpc(String targetEndpoint,
                                    String bearerToken,
                                    Map<String, Object> jsonRpcPayload) throws IOException;
}
