package io.github.lnyocly.ai4j.harness.thread;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Executes one serialized Commander turn for a {@code TaskThread} batch of mailbox events.
 *
 * <p>The runtime invokes this only after acquiring the thread's single LLM execution slot and
 * transitioning it to {@link TaskThreadStatus#CONVERGING}. Implementations must be re-entrant
 * with respect to different threads (the runtime guarantees one concurrent turn per thread).</p>
 */
public interface TaskThreadTurnExecutor {

    /** Immutable input for a single Commander turn. */
    final class TurnContext {
        private final TaskThreadRecord thread;
        private final List<TaskThreadEvent> batch;
        private final boolean finalTurn;

        public TurnContext(TaskThreadRecord thread, List<TaskThreadEvent> batch, boolean finalTurn) {
            this.thread = thread == null ? null : thread.copy();
            this.batch = batch == null
                    ? Collections.<TaskThreadEvent>emptyList()
                    : Collections.unmodifiableList(new ArrayList<TaskThreadEvent>(batch));
            this.finalTurn = finalTurn;
        }

        public TaskThreadRecord getThread() {
            return thread;
        }

        public List<TaskThreadEvent> getBatch() {
            return batch;
        }

        /** True when this is the final convergence turn (TTL expiration or requested close). */
        public boolean isFinalTurn() {
            return finalTurn;
        }
    }

    /** Outcome of one Commander turn. */
    final class TurnOutcome {
        private final String summary;
        private final boolean closeThread;

        private TurnOutcome(String summary, boolean closeThread) {
            this.summary = summary;
            this.closeThread = closeThread;
        }

        public static TurnOutcome keepWaiting(String summary) {
            return new TurnOutcome(summary, false);
        }

        public static TurnOutcome close(String summary) {
            return new TurnOutcome(summary, true);
        }

        public String getSummary() {
            return summary;
        }

        public boolean isCloseThread() {
            return closeThread;
        }
    }

    TurnOutcome execute(TurnContext context);
}
