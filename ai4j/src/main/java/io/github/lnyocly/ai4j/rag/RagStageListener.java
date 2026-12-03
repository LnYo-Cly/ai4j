package io.github.lnyocly.ai4j.rag;

/**
 * Optional real-time stage progress callback invoked by {@link DefaultRagService}
 * as each retrieval stage ({@code plan}, {@code retrieve}, {@code rerank}, {@code assemble})
 * starts and finishes.
 */
public interface RagStageListener {

    default void onStageStarted(String stage) {
    }

    default void onStageFinished(String stage, long elapsedMs, int hitCount) {
    }
}
