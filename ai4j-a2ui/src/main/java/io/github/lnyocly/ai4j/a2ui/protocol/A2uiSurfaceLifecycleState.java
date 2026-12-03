package io.github.lnyocly.ai4j.a2ui.protocol;

/**
 * Explicit lifecycle state machine for an A2UI surface (D3 anti-corruption boundary).
 *
 * <ul>
 *   <li>{@link #ACTIVE}: Live surface accepting user edits, RPC checks, and actions.</li>
 *   <li>{@link #SUBMITTED}: Blocking form or single-shot interaction already submitted; inputs locked.</li>
 *   <li>{@link #EXPIRED}: Blocking wait cancelled, timed out, or invalidated across daemon restart.</li>
 *   <li>{@link #ARCHIVED}: Historical/rewound/forked surface retained for visual replay with actions disabled.</li>
 * </ul>
 */
public enum A2uiSurfaceLifecycleState {
    ACTIVE("active"),
    SUBMITTED("submitted"),
    EXPIRED("expired"),
    ARCHIVED("archived");

    private final String wireValue;

    A2uiSurfaceLifecycleState(String wireValue) {
        this.wireValue = wireValue;
    }

    public String getWireValue() {
        return wireValue;
    }

    public boolean acceptsActions() {
        return this == ACTIVE;
    }
}
