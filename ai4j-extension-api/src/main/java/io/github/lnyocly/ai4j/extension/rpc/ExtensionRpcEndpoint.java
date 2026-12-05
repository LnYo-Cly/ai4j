package io.github.lnyocly.ai4j.extension.rpc;

import io.github.lnyocly.ai4j.extension.ExtensionManifest;

import java.util.Locale;
import java.util.Objects;

/**
 * Registered RPC endpoint descriptor pairing an HTTP method and normalized path with its handler.
 */
public final class ExtensionRpcEndpoint {

    private final String method;
    private final String path;
    private final ExtensionRpcHandler handler;
    private final String extensionId;

    public ExtensionRpcEndpoint(String method, String path, ExtensionRpcHandler handler) {
        this(method, path, handler, null);
    }

    public ExtensionRpcEndpoint(String method, String path, ExtensionRpcHandler handler, String extensionId) {
        this.method = normalizeMethod(method);
        this.path = normalizePath(path);
        if (handler == null) {
            throw new IllegalArgumentException("rpc handler must not be null for " + this.method + " " + this.path);
        }
        this.handler = handler;
        this.extensionId = ExtensionManifest.emptyToNull(extensionId);
    }

    public String getMethod() {
        return method;
    }

    public String getPath() {
        return path;
    }

    public ExtensionRpcHandler getHandler() {
        return handler;
    }

    public String getExtensionId() {
        return extensionId;
    }

    public String key() {
        return method + " " + path;
    }

    public static String normalizeMethod(String method) {
        if (method == null || method.trim().isEmpty()) {
            throw new IllegalArgumentException("rpc method must not be blank");
        }
        return method.trim().toUpperCase(Locale.ROOT);
    }

    public static String normalizePath(String path) {
        if (path == null || path.trim().isEmpty()) {
            throw new IllegalArgumentException("rpc path must not be blank");
        }
        String normalized = path.trim();
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ExtensionRpcEndpoint)) {
            return false;
        }
        ExtensionRpcEndpoint that = (ExtensionRpcEndpoint) other;
        return Objects.equals(method, that.method)
                && Objects.equals(path, that.path)
                && Objects.equals(handler, that.handler)
                && Objects.equals(extensionId, that.extensionId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(method, path, handler, extensionId);
    }

    @Override
    public String toString() {
        return "ExtensionRpcEndpoint{"
                + "method='" + method + '\''
                + ", path='" + path + '\''
                + ", extensionId='" + extensionId + '\''
                + '}';
    }
}
