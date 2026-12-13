package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Structured capability availability verdict for GUI/TUI/CLI action buttons.
 * Explains not only whether an action is enabled, but WHY it is unavailable and
 * what exact next step unblocks it.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class CapabilityAvailability {

    private String action;
    private boolean available;
    private String reasonCode;
    private String explanation;
    private String nextStep;

    public static CapabilityAvailability allowed(String action, String explanation) {
        return CapabilityAvailability.builder()
                .action(action)
                .available(true)
                .reasonCode("ALLOWED")
                .explanation(explanation)
                .nextStep(null)
                .build();
    }

    public static CapabilityAvailability unavailable(String action,
                                                     String reasonCode,
                                                     String explanation,
                                                     String nextStep) {
        return CapabilityAvailability.builder()
                .action(action)
                .available(false)
                .reasonCode(reasonCode)
                .explanation(explanation)
                .nextStep(nextStep)
                .build();
    }

    public CapabilityAvailability copy() {
        return HarnessJson.copy(this, CapabilityAvailability.class);
    }
}
