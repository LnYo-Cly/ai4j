package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Minimal Java 8 loopback HTTP client for {@code da session preview-bridge}.
 *
 * <p>Redirects are disabled so a loopback bridge cannot bounce requests to a non-loopback
 * host. The Bearer token is supplied per call and scrubbed from every error message and
 * returned payload; it is never stored on this client.</p>
 */
final class DaSessionBridgeHttpClient {

    private static final int DEFAULT_TIMEOUT_MS = 4000;

    private DaSessionBridgeHttpClient() {
    }

    static Map<String, Object> status(String baseUrl, String token) {
        return request(baseUrl, token, "GET", "/status", null, DEFAULT_TIMEOUT_MS);
    }

    static Map<String, Object> post(String baseUrl, String token, String path, Map<String, Object> body) {
        return request(baseUrl, token, "POST", path, body == null ? new LinkedHashMap<String, Object>() : body,
                DEFAULT_TIMEOUT_MS);
    }

    static Map<String, Object> request(String baseUrl, String token, String method, String path,
                                       Map<String, Object> body, int timeoutMs) {
        String safeBaseUrl = DaSessionBridgeSupport.validateLoopbackBaseUrl(baseUrl);
        HttpURLConnection connection = null;
        try {
            URL url = new URL(safeBaseUrl + path);
            connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Accept", "application/json");
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                byte[] bytes = CliJson.toJson(body).getBytes(StandardCharsets.UTF_8);
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String responseBody = stream == null ? ""
                    : DaSessionBridgeSupport.readStreamUtf8(stream,
                    DaSessionBridgeSupport.maxHttpResponseBytes());
            if (status < 200 || status >= 300) {
                String scrubbed = DaSessionBridgeSupport.scrubSecret(
                        DaSessionBridgeSupport.truncate(responseBody.trim(), 200), token);
                throw new DaSessionException(502, "BRIDGE_UPSTREAM_ERROR",
                        "preview-bridge " + method + " " + path + " returned HTTP " + status
                                + (scrubbed.isEmpty() ? "" : ": " + scrubbed));
            }
            return parseJsonMap(responseBody, token);
        } catch (DaSessionException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new DaSessionException(502, "BRIDGE_UNREACHABLE",
                    "preview-bridge " + method + " " + path + " failed: "
                            + DaSessionBridgeSupport.scrubSecret(
                            DaSessionBridgeSupport.safeMessage(ex), token));
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    static Map<String, Object> parseJsonMap(String body, String token) {
        String trimmed = DaSessionBridgeSupport.trimToNull(body);
        if (trimmed == null) {
            return new LinkedHashMap<String, Object>();
        }
        ObjectNode object = CliJson.parseObjectOrNull(trimmed);
        if (object != null) {
            return DaSessionBridgeSupport.sanitizeMap(CliJson.toPlainMap(object), token);
        }
        ArrayNode array = CliJson.parseArrayOrNull(trimmed);
        if (array != null) {
            Map<String, Object> wrapped = new LinkedHashMap<String, Object>();
            wrapped.put("items", CliJson.toPlainValue(array));
            return DaSessionBridgeSupport.sanitizeMap(wrapped, token);
        }
        Map<String, Object> raw = new LinkedHashMap<String, Object>();
        raw.put("raw", DaSessionBridgeSupport.scrubSecret(
                DaSessionBridgeSupport.truncate(trimmed, 512), token));
        return raw;
    }
}
