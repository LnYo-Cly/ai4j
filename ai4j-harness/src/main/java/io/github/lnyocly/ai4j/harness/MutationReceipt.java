package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.projection.ReceiptFacets;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Atomic outcome returned by {@code appendEventAndProject} and fenced gateway mutations.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class MutationReceipt {

    public enum Outcome {
        APPLIED,
        IDEMPOTENT_REPLAY,
        VERSION_CONFLICT,
        EPOCH_FENCED
    }

    private Outcome outcome;
    private long seq;
    private String entityType;
    private String entityId;
    private long entityVersion;
    private long writerEpoch;
    private String idempotencyKey;
    private String message;
    private ReceiptFacets facets;

    /** Backward-compatible 8-argument constructor before layered {@link ReceiptFacets}. */
    public MutationReceipt(Outcome outcome,
                           long seq,
                           String entityType,
                           String entityId,
                           long entityVersion,
                           long writerEpoch,
                           String idempotencyKey,
                           String message) {
        this(outcome, seq, entityType, entityId, entityVersion, writerEpoch, idempotencyKey, message, null);
    }

    public boolean isApplied() {
        return Outcome.APPLIED == outcome;
    }

    public boolean isIdempotentReplay() {
        return Outcome.IDEMPOTENT_REPLAY == outcome;
    }

    public boolean isAccepted() {
        return Outcome.APPLIED == outcome || Outcome.IDEMPOTENT_REPLAY == outcome;
    }

    /**
     * Returns explicit layered {@link ReceiptFacets} if attached, or derives truthful local
     * durability/projection facets from this receipt.
     */
    public ReceiptFacets effectiveFacets() {
        return facets != null ? facets : ReceiptFacets.fromMutationReceipt(this);
    }

    /** Populates {@code facets} when absent and returns {@code this}. */
    public MutationReceipt withComputedFacets() {
        if (this.facets == null) {
            this.facets = ReceiptFacets.fromMutationReceipt(this);
        }
        return this;
    }
}
