package io.github.lnyocly.ai4j.cli.rpc;

import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runtime-adaptive executor factory for {@link Ai4jHttpDaemonServer}.
 *
 * <p>Compiles strictly to Java 8 bytecode so {@code ai4j-cli} remains universally compatible, while
 * transparently activating JDK 21+/25 Virtual Threads ({@code Executors.newVirtualThreadPerTaskExecutor()})
 * whenever running on modern JVMs (such as the AI4J Studio bundled JDK 25 LTS jlink runtime).
 */
final class DaemonRuntimeExecutors {

    private DaemonRuntimeExecutors() {
    }

    static WorkerPoolHandle createHttpWorkerPool(String fallbackPrefix) {
        ExecutorService virtualPool = tryCreateVirtualThreadExecutor();
        if (virtualPool != null) {
            return new WorkerPoolHandle(virtualPool, true);
        }
        return new WorkerPoolHandle(
                Executors.newCachedThreadPool(new DaemonThreadFactory(fallbackPrefix)),
                false
        );
    }

    static String javaRuntimeVersion() {
        return System.getProperty("java.version", "unknown");
    }

    private static ExecutorService tryCreateVirtualThreadExecutor() {
        try {
            Method method = Executors.class.getMethod("newVirtualThreadPerTaskExecutor");
            Object result = method.invoke(null);
            if (result instanceof ExecutorService) {
                return (ExecutorService) result;
            }
        } catch (Throwable ignored) {
            // Expected on JDK 8-20; gracefully fall back to cached daemon platform threads.
        }
        return null;
    }

    static final class WorkerPoolHandle {
        final ExecutorService executor;
        final boolean virtualThreads;

        WorkerPoolHandle(ExecutorService executor, boolean virtualThreads) {
            this.executor = executor;
            this.virtualThreads = virtualThreads;
        }
    }

    static final class DaemonThreadFactory implements ThreadFactory {
        private final String prefix;
        private final AtomicInteger counter = new AtomicInteger(1);

        DaemonThreadFactory(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, prefix + "-" + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        }
    }
}
