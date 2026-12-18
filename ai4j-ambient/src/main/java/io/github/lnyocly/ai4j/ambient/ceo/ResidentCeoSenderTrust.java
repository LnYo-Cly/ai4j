package io.github.lnyocly.ai4j.ambient.ceo;

/** Trust level granted to a sender inside a single project/person Resident CEO profile. */
public enum ResidentCeoSenderTrust {

    /** Sender may ask/reply but every Tier 1 action still requires human approval. */
    MANUAL("manual"),

    /** Sender's Tier 1 actions may auto-execute under an {@code approval-gated} profile. */
    AUTO_DELEGATE("auto-delegate");

    private final String wireValue;

    ResidentCeoSenderTrust(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    public static ResidentCeoSenderTrust fromWire(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        for (ResidentCeoSenderTrust trust : values()) {
            if (trust.wireValue.equalsIgnoreCase(trimmed) || trust.name().equalsIgnoreCase(trimmed)) {
                return trust;
            }
        }
        return null;
    }
}
