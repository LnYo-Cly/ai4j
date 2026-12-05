package io.github.lnyocly.ai4j.cli.rpc;

import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runtime-adaptive executor factory for {@code ai4j-cli}.
 *
 * <p>Compiles strictly to Java 8 bytecode so {@code ai4j-cli} remains universally compatible, while
 * transparently activating JDK 21+/25 Virtual Threads ({@code Executors.newVirtualThreadPerTaskExecutor()})
 * across HTTP/SSE, ACP prompts, MCP connections, Harness workers, PTC callbacks, and async title
 * generation whenever running on modern JVMs (such as the AI4J Studio bundled JDK 25 LTS runtime).
 */
public final class DaemonRuntimeExecutors {

    private static final Method VIRTUAL_EXECUTOR_METHOD = resolveVirtualExecutorMethod();

    private DaemonRuntimeExecutors() {
    }

    public static boolean isVirtualThreadsSupported() {
        return VIRTUAL_EXECUTOR_METHOD != null;
    }

    public static WorkerPoolHandle createHttpWorkerPool(String fallbackPrefix) {
        ExecutorService virtualPool = tryCreateVirtualThreadExecutor();
        if (virtualPool != null) {
            return new WorkerPoolHandle(virtualPool, true);
        }
        return new WorkerPoolHandle(
                Executors.newCachedThreadPool(new DaemonThreadFactory(fallbackPrefix)),
                false
        );
    }

    public static ExecutorService newIoExecutor(String fallbackPrefix) {
        ExecutorService virtualPool = tryCreateVirtualThreadExecutor();
        if (virtualPool != null) {
            return virtualPool;
        }
        return Executors.newCachedThreadPool(new DaemonThreadFactory(fallbackPrefix));
    }

    public static ExecutorService newBoundedFallbackIoExecutor(int fallbackThreads, String fallbackPrefix) {
        ExecutorService virtualPool = tryCreateVirtualThreadExecutor();
        if (virtualPool != null) {
            return virtualPool;
        }
        return Executors.newFixedThreadPool(Math.max(1, fallbackThreads), new DaemonThreadFactory(fallbackPrefix));
    }

    public static String javaRuntimeVersion() {
        return System.getProperty("java.version", "unknown");
    }

    private static Method resolveVirtualExecutorMethod() {
        try {
            return Executors.class.getMethod("newVirtualThreadPerTaskExecutor");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ExecutorService tryCreateVirtualThreadExecutor() {
        if (VIRTUAL_EXECUTOR_METHOD == null) {
            return null;
        }
        try {
            Object result = VIRTUAL_EXECUTOR_METHOD.invoke(null);
            if (result instanceof ExecutorService) {
                return (ExecutorService) result;
            }
        } catch (Throwable ignored) {
            // Gracefully fall back to platform daemon threads.
        }
        return null;
    }

    public static final class WorkerPoolHandle {
        public final ExecutorService executor;
        public final boolean virtualThreads;

        WorkerPoolHandle(ExecutorService executor, boolean virtualThreads) {
            this.executor = executor;
            this.virtualThreads = virtualThreads;
        }
    }

    public static final class DaemonThreadFactory implements ThreadFactory {
        private final String prefix;
        private final AtomicInteger counter = new AtomicInteger(1);

        public DaemonThreadFactory(String prefix) {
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
