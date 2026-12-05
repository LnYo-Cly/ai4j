package io.github.lnyocly.ai4j.harness.decisions;

import io.github.lnyocly.ai4j.systemone.DecisionsVendor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.util.Map;

/**
 * Command specification for registering or updating a {@link DecisionsProviderRecord}.
 *
 * <p>The optional {@link #apiKey} input is never stored on {@link DecisionsProviderRecord}:
 * when provided it is written exclusively into an external {@link DecisionsCredentialStore}
 * under a {@code credential:v1:<id>} reference.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@ToString(exclude = "apiKey")
public class DecisionsProviderSpec {

    private String providerId;

    private String name;

    private DecisionsVendor vendor;

    private String model;

    private String baseUrl;

    private Integer requestTimeoutMs;

    private Integer maxRetries;

    private String credentialRef;

    private String apiKey;

    private Boolean enabled;

    private Map<String, String> headers;
}
