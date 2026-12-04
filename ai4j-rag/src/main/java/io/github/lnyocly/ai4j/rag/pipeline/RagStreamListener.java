package io.github.lnyocly.ai4j.rag.pipeline;

import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagMediaRef;

import java.util.List;

/**
 * Streaming callback contract for {@link RagPipeline#askStream(RagAskRequest, RagStreamListener)}.
 * Stage progress and citations are emitted before answer deltas begin streaming.
 */
public interface RagStreamListener {

    default void onCancelHandle(Runnable cancelHandle) {
    }

    default void onStageStarted(String stage) {
    }

    default void onStage(String stage, long elapsedMs, int hitCount) {
    }

    default void onCitations(List<RagCitation> citations,
                             List<RagMediaRef> mediaRefs,
                             RagConfidenceStatus status,
                             List<String> candidateEntities) {
    }

    default void onDelta(String delta) {
    }

    default void onComplete(RagAskResponse response) {
    }

    default void onError(Throwable error) {
    }
}
