package io.github.lnyocly.ai4j.ambient.ceo;

/** Resident CEO autonomy mode. */
public enum ResidentCeoPolicyMode {

    /** Every Tier 1 action becomes a pending-approval proposal; only Tier 0 executes automatically. */
    ADVISORY_ONLY("advisory-only"),

    /** Tier 1 actions from {@code auto-delegate} trusted senders auto-run unless a high-confidence overlap exists. */
    APPROVAL_GATED("approval-gated");

    private final String wireValue;

    ResidentCeoPolicyMode(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    public static ResidentCeoPolicyMode fromWire(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        for (ResidentCeoPolicyMode mode : values()) {
            if (mode.wireValue.equalsIgnoreCase(trimmed) || mode.name().equalsIgnoreCase(trimmed)) {
                return mode;
            }
        }
        return null;
    }
}
