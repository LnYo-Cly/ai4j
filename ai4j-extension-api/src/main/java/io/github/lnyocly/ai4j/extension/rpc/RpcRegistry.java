package io.github.lnyocly.ai4j.extension.rpc;

import io.github.lnyocly.ai4j.extension.Disposable;

import java.util.List;

/**
 * Microkernel registry for extension-contributed RPC endpoints.
 */
public interface RpcRegistry {

    Disposable registerEndpoint(String method, String path, ExtensionRpcHandler handler);

    List<ExtensionRpcEndpoint> listEndpoints();
}
