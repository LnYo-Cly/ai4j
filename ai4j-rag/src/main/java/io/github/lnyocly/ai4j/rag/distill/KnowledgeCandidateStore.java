package io.github.lnyocly.ai4j.rag.distill;

import java.util.List;

/**
 * Pluggable persistence SPI for distilled {@link KnowledgeCandidate} governance records.
 */
public interface KnowledgeCandidateStore {

    KnowledgeCandidate save(KnowledgeCandidate candidate);

    List<KnowledgeCandidate> saveAll(List<KnowledgeCandidate> candidates);

    KnowledgeCandidate findById(String candidateId);

    List<KnowledgeCandidate> listAll();

    List<KnowledgeCandidate> listByStatus(KnowledgeCandidate.Status status);
}
