package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.List;

/**
 * Extended CQRS event ledger and projection store contract implemented by
 * durable stores such as {@link JdbcHarnessStore} and {@link FileHarnessStore}.
 */
public interface HarnessEventStore extends HarnessStore {

    MutationReceipt appendEventAndProject(HarnessEventRecord event);

    MutationReceipt appendEventAndProject(HarnessEventRecord event,
                                          String entityStatus,
                                          String entityPayloadJson);

    CursorPage<HarnessEntityRecord> listEntitiesPage(String entityType,
                                                     String statusFilter,
                                                     String cursor,
                                                     int limit);

    List<HarnessEventRecord> listEventsSince(long afterSeq, int limit);

    /**
     * Returns the most recent {@code limit} events in ascending sequence order
     * ({@code ORDER BY seq DESC LIMIT ?} reversed to ASC).
     */
    default List<HarnessEventRecord> listLatestEvents(int limit) {
        int effectiveLimit = limit <= 0 ? 100 : limit;
        List<HarnessEventRecord> all = listEventsSince(0L, Integer.MAX_VALUE);
        if (all == null || all.isEmpty()) {
            return new ArrayList<HarnessEventRecord>();
        }
        if (all.size() <= effectiveLimit) {
            return new ArrayList<HarnessEventRecord>(all);
        }
        return new ArrayList<HarnessEventRecord>(all.subList(all.size() - effectiveLimit, all.size()));
    }

    int rebuildEntitiesFromEvents();

    WriterEpochFence claimWriterEpoch(String nodeId, long expectedEpoch);

    WriterEpochFence currentWriterEpoch();
}
