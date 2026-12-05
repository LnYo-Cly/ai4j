package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.systemone.DecisionsVendor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persisted metadata for a registered Decisions Provider inside {@code HarnessState}.
 *
 * <p>Deliberately contains NO plaintext API key field: runtime secrets are referenced
 * exclusively via {@link #credentialRef} ({@code env:VAR} or {@code credential:v1:<id>})
 * and resolved out-of-band by {@link DecisionsCredentialResolver}.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DecisionsProviderRecord {

    private String providerId;

    private String name;

    private DecisionsVendor vendor;

    private String model;

    private String baseUrl;

    private Integer requestTimeoutMs;

    private Integer maxRetries;

    private String credentialRef;

    private boolean hasSecret;

    private String apiKeyMasked;

    @Builder.Default
    private boolean enabled = true;

    private long createdAtEpochMs;

    private long updatedAtEpochMs;

    private Long lastProbeAtEpochMs;

    private Boolean lastProbeOk;

    private String lastProbeMessage;

    @Builder.Default
    private Map<String, String> headers = new LinkedHashMap<String, String>();

    public DecisionsProviderRecord copy() {
        DecisionsProviderRecord copy = HarnessJson.copy(this, DecisionsProviderRecord.class);
        if (copy != null && copy.getHeaders() == null) {
            copy.setHeaders(new LinkedHashMap<String, String>());
        }
        return copy;
    }
}
