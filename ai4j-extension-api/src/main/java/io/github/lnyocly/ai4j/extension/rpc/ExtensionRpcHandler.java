package io.github.lnyocly.ai4j.extension.rpc;

import java.util.Map;

/**
 * Handler for an extension-contributed HTTP/RPC endpoint.
 */
@FunctionalInterface
public interface ExtensionRpcHandler {

    Map<String, Object> handle(String method,
                               String path,
                               Map<String, String> query,
                               Map<String, Object> body) throws Exception;
}
