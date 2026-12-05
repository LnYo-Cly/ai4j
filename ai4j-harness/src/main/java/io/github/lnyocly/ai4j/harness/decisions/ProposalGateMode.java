package io.github.lnyocly.ai4j.harness.decisions;

import java.util.Locale;

/**
 * Governance gate mode controlling proposal and delegation confidence checks,
 * aligned with HA {@code --gate-mode}.
 */
public enum ProposalGateMode {

    OFF("off"),
    SECONDARY_GUARD("secondary-guard"),
    AUTO_PROMOTE("auto-promote");

    private final String code;

    ProposalGateMode(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public static ProposalGateMode fromCode(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return OFF;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        for (ProposalGateMode mode : values()) {
            if (mode.code.equals(normalized)) {
                return mode;
            }
        }
        throw new IllegalArgumentException("Unsupported ProposalGateMode: " + raw);
    }
}
