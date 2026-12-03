package io.github.lnyocly.ai4j.rag.eval;

import java.util.List;

/**
 * Pluggable persistence SPI for online user feedback records captured from production RAG runs.
 */
public interface FeedbackStore {

    FeedbackRecord save(FeedbackRecord record);

    FeedbackRecord findById(String feedbackId);

    List<FeedbackRecord> listAll();

    List<FeedbackRecord> listByDataset(String dataset);
}
