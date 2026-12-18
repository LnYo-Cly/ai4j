package io.github.lnyocly.ai4j.harness.thread;

/**
 * Persistent lifecycle of a long-running Commander {@code TaskThread}.
 *
 * <pre>
 *   RUNNING -&gt; THREAD_WAITING -&gt; CONVERGING -&gt; CLOSED
 *                  ^                   |
 *                  +-------------------+
 * </pre>
 *
 * <ul>
 *   <li>{@link #RUNNING}: the Commander holds an active LLM execution slot.</li>
 *   <li>{@link #THREAD_WAITING}: zero-cost idle wait. No LLM slot is held while the parent
 *       task lease and the tracked child set remain intact.</li>
 *   <li>{@link #CONVERGING}: a single-flight mailbox batch is being processed by one
 *       Commander turn.</li>
 *   <li>{@link #CLOSED}: terminal; the parent lease has been released.</li>
 * </ul>
 */
public enum TaskThreadStatus {
    RUNNING,
    THREAD_WAITING,
    CONVERGING,
    CLOSED
}
