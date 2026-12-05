package io.github.lnyocly.ai4j.rag.eval;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Thread-safe in-memory {@link FeedbackStore} preserving insertion order with copy-on-write and copy-on-read.
 */
public class InMemoryFeedbackStore implements FeedbackStore {

    private final ConcurrentHashMap<String, FeedbackRecord> store =
            new ConcurrentHashMap<String, FeedbackRecord>();
    private final Queue<String> insertionOrder = new ConcurrentLinkedQueue<String>();

    @Override
    public FeedbackRecord save(FeedbackRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("record must not be null");
        }
        FeedbackRecord copy = copyOf(record);
        String id = trimToNull(copy.getFeedbackId());
        if (id == null) {
            id = "fb-" + UUID.randomUUID().toString().substring(0, 8);
        }
        copy.setFeedbackId(id);
        if (copy.getTimestampEpochMs() <= 0L) {
            copy.setTimestampEpochMs(System.currentTimeMillis());
        }
        FeedbackRecord existing = store.put(id, copy);
        if (existing == null) {
            insertionOrder.add(id);
        }
        return copyOf(copy);
    }

    @Override
    public FeedbackRecord findById(String feedbackId) {
        String key = trimToNull(feedbackId);
        if (key == null) {
            return null;
        }
        FeedbackRecord found = store.get(key);
        return found == null ? null : copyOf(found);
    }

    @Override
    public List<FeedbackRecord> listAll() {
        if (store.isEmpty()) {
            return Collections.emptyList();
        }
        List<FeedbackRecord> results = new ArrayList<FeedbackRecord>(store.size());
        for (String id : insertionOrder) {
            FeedbackRecord record = store.get(id);
            if (record != null) {
                results.add(copyOf(record));
            }
        }
        return results;
    }

    @Override
    public List<FeedbackRecord> listByDataset(String dataset) {
        String target = trimToNull(dataset);
        if (target == null) {
            return listAll();
        }
        if (store.isEmpty()) {
            return Collections.emptyList();
        }
        List<FeedbackRecord> results = new ArrayList<FeedbackRecord>();
        for (String id : insertionOrder) {
            FeedbackRecord record = store.get(id);
            if (record != null && target.equals(trimToNull(record.getDataset()))) {
                results.add(copyOf(record));
            }
        }
        return results;
    }

    private static FeedbackRecord copyOf(FeedbackRecord source) {
        return source.toBuilder().build();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
