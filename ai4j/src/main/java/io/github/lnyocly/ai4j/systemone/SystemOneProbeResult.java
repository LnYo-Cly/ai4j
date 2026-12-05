package io.github.lnyocly.ai4j.systemone;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Connectivity and structured-evaluation health probe result for a decisions provider.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class SystemOneProbeResult {

    private boolean ok;

    private DecisionsVendor vendor;

    private String model;

    private long latencyMs;

    private int statusCode;

    private String message;
}
