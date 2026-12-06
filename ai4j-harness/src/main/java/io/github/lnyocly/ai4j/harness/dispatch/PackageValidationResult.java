package io.github.lnyocly.ai4j.harness.dispatch;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Validation result for declarative Agent or Squad identity packages.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PackageValidationResult {

    private boolean valid;
    private String packageType;
    private String name;
    private String schema;
    private String digest;
    private boolean zeroCredentialViolation;

    @Builder.Default
    private List<String> errors = new ArrayList<String>();

    @Builder.Default
    private List<String> warnings = new ArrayList<String>();
}
