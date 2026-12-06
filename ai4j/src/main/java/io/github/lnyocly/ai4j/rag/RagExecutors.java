package io.github.lnyocly.ai4j.rag;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared bounded daemon executor for blocking parallel RAG retrieval I/O so sub-retrievers,
 * query-plan fan-out, multi-entity routing, and multi-hop follow-up queries never occupy
 * {@link java.util.concurrent.ForkJoinPool#commonPool()}.
 *
 * <p>Uses a {@link SynchronousQueue} with {@link ThreadPoolExecutor.CallerRunsPolicy} to cap
 * concurrency strictly while remaining deadlock-free under nested parallel fan-out.</p>
 */
public final class RagExecutors {

    public static final String THREAD_NAME_PREFIX = "ai4j-rag-io-";

    private static final int MAX_POOL_SIZE = Math.max(8, Math.min(64, Runtime.getRuntime().availableProcessors() * 4));
    private static final int CORE_POOL_SIZE = Math.min(4, MAX_POOL_SIZE);

    private static final ExecutorService RETRIEVAL_EXECUTOR = createBoundedIoExecutor(
            THREAD_NAME_PREFIX, CORE_POOL_SIZE, MAX_POOL_SIZE);

    private RagExecutors() {
    }

    /**
     * Returns the shared bounded daemon {@link Executor} for blocking RAG retrieval I/O.
     */
    public static Executor retrievalExecutor() {
        return RETRIEVAL_EXECUTOR;
    }

    static ExecutorService createBoundedIoExecutor(final String threadPrefix, int coreSize, int maxSize) {
        int safeMax = Math.max(1, maxSize);
        int safeCore = Math.max(1, Math.min(coreSize, safeMax));
        final AtomicInteger seq = new AtomicInteger(1);
        ThreadFactory factory = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, threadPrefix + seq.getAndIncrement());
                t.setDaemon(true);
                return t;
            }
        };
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                safeCore,
                safeMax,
                60L,
                TimeUnit.SECONDS,
                new SynchronousQueue<Runnable>(),
                factory,
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }
}
