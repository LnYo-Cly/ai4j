package io.github.lnyocly.ai4j.ambient.ceo;

/** Strict three-tier Resident CEO action matrix. */
public enum ResidentCeoAction {

    // Tier 0: automatic
    PEER_ASK(0, "peer_ask"),
    PEER_REPLY(0, "peer_reply"),
    RUNTIME_STEER(0, "runtime_steer"),

    // Tier 1: approval-gated / trusted-sender auto-delegate
    PROMOTE_AND_DISPATCH(1, "promote_and_dispatch"),
    START_AND_DISPATCH_EXISTING(1, "start_and_dispatch_existing"),
    DOC_SYNC_PLAN(1, "doc_sync_plan"),
    ARCHIVE_OR_CANCEL_UNLEASED(1, "archive_or_cancel_unleased"),

    // Tier 2: permanently fail-closed denied
    MERGE_PR(2, "merge_pr"),
    TASK_COMPLETE(2, "task_complete"),
    REVIEW_CONSENT(2, "review_consent"),
    FORCE_TAKEOVER(2, "force_takeover"),
    MODIFY_CI_GATE(2, "modify_ci_gate");

    private final int tier;
    private final String wireValue;

    ResidentCeoAction(int tier, String wireValue) {
        this.tier = tier;
        this.wireValue = wireValue;
    }

    public int tier() {
        return tier;
    }

    public String wireValue() {
        return wireValue;
    }

    public boolean isTier0() {
        return tier == 0;
    }

    public boolean isTier1() {
        return tier == 1;
    }

    public boolean isTier2() {
        return tier == 2;
    }

    public static ResidentCeoAction fromWire(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        for (ResidentCeoAction action : values()) {
            if (action.wireValue.equalsIgnoreCase(trimmed) || action.name().equalsIgnoreCase(trimmed)) {
                return action;
            }
        }
        return null;
    }
}
