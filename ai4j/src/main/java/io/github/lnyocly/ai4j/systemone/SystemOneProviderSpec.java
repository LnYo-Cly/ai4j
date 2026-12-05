package io.github.lnyocly.ai4j.systemone;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runtime specification for constructing an {@code ISystemOneService} across
 * supported decision-model vendors.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@ToString(exclude = "apiKey")
public class SystemOneProviderSpec {

    public static final int DEFAULT_REQUEST_TIMEOUT_MS = 15000;
    public static final int DEFAULT_MAX_RETRIES = 1;
    public static final int MAX_ALLOWED_RETRIES = 5;

    private DecisionsVendor vendor;

    private String baseUrl;

    private String apiKey;

    private String model;

    private Integer requestTimeoutMs;

    private Integer maxRetries;

    private Map<String, String> headers;

    public String resolveBaseUrl() {
        String explicit = trimToNull(baseUrl);
        if (explicit != null) {
            return explicit;
        }
        return vendor == null ? null : vendor.getDefaultBaseUrl();
    }

    public String resolveModel() {
        String explicit = trimToNull(model);
        if (explicit != null) {
            return explicit;
        }
        return vendor == null ? null : vendor.getDefaultModel();
    }

    public int resolveRequestTimeoutMs() {
        if (requestTimeoutMs == null || requestTimeoutMs.intValue() <= 0) {
            return DEFAULT_REQUEST_TIMEOUT_MS;
        }
        return requestTimeoutMs.intValue();
    }

    public int resolveMaxRetries() {
        if (maxRetries == null || maxRetries.intValue() < 0) {
            return DEFAULT_MAX_RETRIES;
        }
        return Math.min(maxRetries.intValue(), MAX_ALLOWED_RETRIES);
    }

    public Map<String, String> resolveHeaders() {
        if (headers == null || headers.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> copy = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = trimToNull(entry.getKey());
            String val = trimToNull(entry.getValue());
            if (key != null && val != null) {
                copy.put(key, val);
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
