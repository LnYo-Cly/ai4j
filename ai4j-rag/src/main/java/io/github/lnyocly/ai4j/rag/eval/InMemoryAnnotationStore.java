package io.github.lnyocly.ai4j.rag.eval;

import io.github.lnyocly.ai4j.rag.RagHit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Thread-safe in-memory {@link AnnotationStore} preserving insertion order with copy-on-write and copy-on-read.
 */
public class InMemoryAnnotationStore implements AnnotationStore {

    private final ConcurrentHashMap<String, AnnotationCase> store =
            new ConcurrentHashMap<String, AnnotationCase>();
    private final Queue<String> insertionOrder = new ConcurrentLinkedQueue<String>();

    @Override
    public AnnotationCase save(AnnotationCase annotationCase) {
        if (annotationCase == null) {
            throw new IllegalArgumentException("annotationCase must not be null");
        }
        AnnotationCase copy = copyOf(annotationCase);
        String id = trimToNull(copy.getAnnotationId());
        if (id == null && copy.getEvalCase() != null) {
            id = trimToNull(copy.getEvalCase().getCaseId());
        }
        if (id == null) {
            id = "ann-" + UUID.randomUUID().toString().substring(0, 8);
        }
        copy.setAnnotationId(id);
        if (copy.getStatus() == null) {
            copy.setStatus(AnnotationCase.Status.DRAFT);
        }
        if (copy.getSourceType() == null) {
            copy.setSourceType(AnnotationCase.SourceType.MANUAL);
        }
        if (copy.getFailureAttribution() == null) {
            copy.setFailureAttribution(FailureAttribution.NONE);
        }
        long now = System.currentTimeMillis();
        AnnotationCase previous = store.get(id);
        if (copy.getCreatedAtEpochMs() <= 0L) {
            copy.setCreatedAtEpochMs(previous != null && previous.getCreatedAtEpochMs() > 0L
                    ? previous.getCreatedAtEpochMs()
                    : now);
        }
        if (copy.getUpdatedAtEpochMs() <= 0L) {
            copy.setUpdatedAtEpochMs(now);
        }
        AnnotationCase existing = store.put(id, copy);
        if (existing == null) {
            insertionOrder.add(id);
        }
        return copyOf(copy);
    }

    @Override
    public List<AnnotationCase> saveAll(List<AnnotationCase> cases) {
        if (cases == null || cases.isEmpty()) {
            return Collections.emptyList();
        }
        List<AnnotationCase> saved = new ArrayList<AnnotationCase>(cases.size());
        for (AnnotationCase item : cases) {
            if (item != null) {
                saved.add(save(item));
            }
        }
        return saved;
    }

    @Override
    public AnnotationCase findById(String caseId) {
        String key = trimToNull(caseId);
        if (key == null) {
            return null;
        }
        AnnotationCase found = store.get(key);
        return found == null ? null : copyOf(found);
    }

    @Override
    public List<AnnotationCase> listAll() {
        if (store.isEmpty()) {
            return Collections.emptyList();
        }
        List<AnnotationCase> results = new ArrayList<AnnotationCase>(store.size());
        for (String id : insertionOrder) {
            AnnotationCase item = store.get(id);
            if (item != null) {
                results.add(copyOf(item));
            }
        }
        return results;
    }

    @Override
    public List<AnnotationCase> listByStatus(AnnotationCase.Status status) {
        if (status == null) {
            return listAll();
        }
        if (store.isEmpty()) {
            return Collections.emptyList();
        }
        List<AnnotationCase> results = new ArrayList<AnnotationCase>();
        for (String id : insertionOrder) {
            AnnotationCase item = store.get(id);
            if (item != null && item.getStatus() == status) {
                results.add(copyOf(item));
            }
        }
        return results;
    }

    private static AnnotationCase copyOf(AnnotationCase source) {
        return source.toBuilder()
                .evalCase(source.getEvalCase() == null ? null : source.getEvalCase().toBuilder().build())
                .candidateHits(source.getCandidateHits() == null
                        ? Collections.<RagHit>emptyList()
                        : new ArrayList<RagHit>(source.getCandidateHits()))
                .positiveChunkIds(source.getPositiveChunkIds() == null
                        ? Collections.<String>emptyList()
                        : new ArrayList<String>(source.getPositiveChunkIds()))
                .hardNegativeChunkIds(source.getHardNegativeChunkIds() == null
                        ? Collections.<String>emptyList()
                        : new ArrayList<String>(source.getHardNegativeChunkIds()))
                .build();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
