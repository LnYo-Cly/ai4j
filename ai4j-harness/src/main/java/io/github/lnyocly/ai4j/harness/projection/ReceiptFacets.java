package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.MutationReceipt;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Layered durability, projection, and replication confirmation facets attached
 * to a {@link MutationReceipt} so GUI/TUI/CLI clients can truthfully render
 * local acceptance vs durable commit vs projection vs center/replica catch-up.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ReceiptFacets {

    private boolean accepted;
    private boolean durable;
    private boolean projected;
    private boolean centerConfirmed;
    private boolean replicaCaughtUp;
    private long revision;
    private String cutDigest;

    public static ReceiptFacets fromMutationReceipt(MutationReceipt receipt) {
        if (receipt == null) {
            return ReceiptFacets.builder().build();
        }
        boolean accepted = receipt.isAccepted();
        long revision = receipt.getSeq() > 0L ? receipt.getSeq() : Math.max(0L, receipt.getEntityVersion());
        boolean durable = accepted && (receipt.getSeq() > 0L || receipt.getEntityVersion() > 0L);
        String canonical = (receipt.getOutcome() == null ? "UNKNOWN" : receipt.getOutcome().name())
                + "|" + receipt.getSeq()
                + "|" + safe(receipt.getEntityType())
                + "|" + safe(receipt.getEntityId())
                + "|" + receipt.getEntityVersion()
                + "|" + receipt.getWriterEpoch();
        return ReceiptFacets.builder()
                .accepted(accepted)
                .durable(durable)
                .projected(accepted)
                .centerConfirmed(durable)
                .replicaCaughtUp(durable)
                .revision(revision)
                .cutDigest(HarnessDigests.sha256Hex(canonical))
                .build();
    }

    public static ReceiptFacets of(boolean accepted,
                                   boolean durable,
                                   boolean projected,
                                   boolean centerConfirmed,
                                   boolean replicaCaughtUp,
                                   long revision,
                                   String cutDigest) {
        return ReceiptFacets.builder()
                .accepted(accepted)
                .durable(durable)
                .projected(projected)
                .centerConfirmed(centerConfirmed)
                .replicaCaughtUp(replicaCaughtUp)
                .revision(revision)
                .cutDigest(cutDigest)
                .build();
    }

    public ReceiptFacets copy() {
        return HarnessJson.copy(this, ReceiptFacets.class);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
