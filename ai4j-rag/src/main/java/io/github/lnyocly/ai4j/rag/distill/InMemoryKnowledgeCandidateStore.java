package io.github.lnyocly.ai4j.rag.distill;

import io.github.lnyocly.ai4j.rag.RagCitation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Thread-safe in-memory {@link KnowledgeCandidateStore} preserving insertion order with copy-on-write and copy-on-read.
 */
public class InMemoryKnowledgeCandidateStore implements KnowledgeCandidateStore {

    private final ConcurrentHashMap<String, KnowledgeCandidate> store =
            new ConcurrentHashMap<String, KnowledgeCandidate>();
    private final Queue<String> insertionOrder = new ConcurrentLinkedQueue<String>();

    @Override
    public KnowledgeCandidate save(KnowledgeCandidate candidate) {
        if (candidate == null) {
            throw new IllegalArgumentException("candidate must not be null");
        }
        KnowledgeCandidate copy = copyOf(candidate);
        String id = trimToNull(copy.getCandidateId());
        if (id == null) {
            id = "kc-" + UUID.randomUUID().toString().substring(0, 8);
        }
        copy.setCandidateId(id);
        if (copy.getStatus() == null) {
            copy.setStatus(KnowledgeCandidate.Status.PENDING_REVIEW);
        }
        if (copy.getLayer() == null) {
            copy.setLayer(KnowledgeLayer.VERIFIED_QA);
        }
        KnowledgeCandidate existing = store.put(id, copy);
        if (existing == null) {
            insertionOrder.add(id);
        }
        return copyOf(copy);
    }

    @Override
    public List<KnowledgeCandidate> saveAll(List<KnowledgeCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return Collections.emptyList();
        }
        List<KnowledgeCandidate> saved = new ArrayList<KnowledgeCandidate>(candidates.size());
        for (KnowledgeCandidate candidate : candidates) {
            if (candidate != null) {
                saved.add(save(candidate));
            }
        }
        return saved;
    }

    @Override
    public KnowledgeCandidate findById(String candidateId) {
        String key = trimToNull(candidateId);
        if (key == null) {
            return null;
        }
        KnowledgeCandidate found = store.get(key);
        return found == null ? null : copyOf(found);
    }

    @Override
    public List<KnowledgeCandidate> listAll() {
        if (store.isEmpty()) {
            return Collections.emptyList();
        }
        List<KnowledgeCandidate> results = new ArrayList<KnowledgeCandidate>(store.size());
        for (String id : insertionOrder) {
            KnowledgeCandidate candidate = store.get(id);
            if (candidate != null) {
                results.add(copyOf(candidate));
            }
        }
        return results;
    }

    @Override
    public List<KnowledgeCandidate> listByStatus(KnowledgeCandidate.Status status) {
        if (status == null) {
            return listAll();
        }
        if (store.isEmpty()) {
            return Collections.emptyList();
        }
        List<KnowledgeCandidate> results = new ArrayList<KnowledgeCandidate>();
        for (String id : insertionOrder) {
            KnowledgeCandidate candidate = store.get(id);
            if (candidate != null && candidate.getStatus() == status) {
                results.add(copyOf(candidate));
            }
        }
        return results;
    }

    private static KnowledgeCandidate copyOf(KnowledgeCandidate source) {
        return source.toBuilder()
                .applicabilityEntities(source.getApplicabilityEntities() == null
                        ? Collections.<String>emptyList()
                        : new ArrayList<String>(source.getApplicabilityEntities()))
                .conflictingCitations(source.getConflictingCitations() == null
                        ? Collections.<RagCitation>emptyList()
                        : new ArrayList<RagCitation>(source.getConflictingCitations()))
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
