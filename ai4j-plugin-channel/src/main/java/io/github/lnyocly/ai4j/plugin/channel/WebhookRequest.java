package io.github.lnyocly.ai4j.plugin.channel;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Container-neutral inbound HTTP webhook request envelope for channel plugins.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class WebhookRequest {

    @Builder.Default
    private String method = "POST";
    private String path;
    @Builder.Default
    private Map<String, String> headers = new LinkedHashMap<String, String>();
    @Builder.Default
    private Map<String, String> queryParams = new LinkedHashMap<String, String>();
    private String rawBody;
    private long receivedAtEpochMs;

    /**
     * Performs case-insensitive HTTP header lookup.
     */
    public String header(String name) {
        if (name == null || headers == null || headers.isEmpty()) {
            return null;
        }
        String direct = headers.get(name);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * Performs exact query-parameter lookup.
     */
    public String queryParam(String name) {
        if (name == null || queryParams == null) {
            return null;
        }
        return queryParams.get(name);
    }
}
