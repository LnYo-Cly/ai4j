package io.github.lnyocly.ai4j.coding;

import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.memory.InMemoryAgentMemory;
import io.github.lnyocly.ai4j.agent.memory.MemorySnapshot;
import io.github.lnyocly.ai4j.coding.compact.CodingSessionCompactor;
import io.github.lnyocly.ai4j.coding.process.StoredProcessSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Runs post-turn automatic compaction under an optional elapsed-time guard. */
final class CodingSessionAutoCompactGuard {

    private static final CodingSessionCompactor COMPACTOR = new CodingSessionCompactor();

    private CodingSessionAutoCompactGuard() {
    }

    static CodingSessionCompactResult compact(String sessionId,
                                              AgentContext context,
                                              InMemoryAgentMemory inMemoryMemory,
                                              CodingAgentOptions options,
                                              CodingSessionCheckpoint checkpoint,
                                              List<StoredProcessSnapshot> processSnapshots,
                                              long timeoutMs) throws Exception {
        if (timeoutMs <= 0L) {
            return COMPACTOR.compact(
                    sessionId,
                    context,
                    inMemoryMemory,
                    options,
                    null,
                    processSnapshots,
                    checkpoint,
                    false
            );
        }
        final CodingSessionCheckpoint previousCheckpoint = copyCheckpoint(checkpoint);
        final InMemoryAgentMemory detachedMemory = new InMemoryAgentMemory();
        detachedMemory.restore(inMemoryMemory.snapshot());
        FutureTask<CompactComputation> task = new FutureTask<CompactComputation>(
                new Callable<CompactComputation>() {
                    @Override
                    public CompactComputation call() throws Exception {
                        CodingSessionCompactResult result = COMPACTOR.compact(
                                sessionId,
                                context,
                                detachedMemory,
                                options,
                                null,
                                processSnapshots,
                                previousCheckpoint,
                                false
                        );
                        return new CompactComputation(result,
                                result == null ? null : detachedMemory.snapshot());
                    }
                });
        Thread worker = new Thread(task, "ai4j-coding-auto-compact");
        worker.setDaemon(true);
        worker.start();
        try {
            CompactComputation computation = task.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (computation == null || computation.result == null) {
                return null;
            }
            if (computation.memorySnapshot != null) {
                inMemoryMemory.restore(computation.memorySnapshot);
            }
            return computation.result;
        } catch (TimeoutException timeout) {
            task.cancel(true);
            worker.interrupt();
            throw new IllegalStateException(
                    "Automatic compaction timed out after " + timeoutMs + " ms", timeout);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw new IllegalStateException("Automatic compaction failed", cause);
        } catch (InterruptedException interrupted) {
            task.cancel(true);
            worker.interrupt();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Automatic compaction was interrupted", interrupted);
        }
    }

    static CodingSessionCheckpoint copyCheckpoint(CodingSessionCheckpoint source) {
        if (source == null) {
            return null;
        }
        return source.toBuilder()
                .constraints(source.getConstraints() == null ? new ArrayList<String>() : new ArrayList<String>(source.getConstraints()))
                .doneItems(source.getDoneItems() == null ? new ArrayList<String>() : new ArrayList<String>(source.getDoneItems()))
                .inProgressItems(source.getInProgressItems() == null ? new ArrayList<String>() : new ArrayList<String>(source.getInProgressItems()))
                .blockedItems(source.getBlockedItems() == null ? new ArrayList<String>() : new ArrayList<String>(source.getBlockedItems()))
                .keyDecisions(source.getKeyDecisions() == null ? new ArrayList<String>() : new ArrayList<String>(source.getKeyDecisions()))
                .nextSteps(source.getNextSteps() == null ? new ArrayList<String>() : new ArrayList<String>(source.getNextSteps()))
                .criticalContext(source.getCriticalContext() == null ? new ArrayList<String>() : new ArrayList<String>(source.getCriticalContext()))
                .processSnapshots(copyProcesses(source.getProcessSnapshots()))
                .build();
    }

    private static List<StoredProcessSnapshot> copyProcesses(List<StoredProcessSnapshot> processSnapshots) {
        if (processSnapshots == null || processSnapshots.isEmpty()) {
            return Collections.emptyList();
        }
        List<StoredProcessSnapshot> copies = new ArrayList<StoredProcessSnapshot>();
        for (StoredProcessSnapshot snapshot : processSnapshots) {
            if (snapshot != null) {
                copies.add(snapshot.toBuilder().build());
            }
        }
        return copies;
    }

    private static final class CompactComputation {
        private final CodingSessionCompactResult result;
        private final MemorySnapshot memorySnapshot;

        private CompactComputation(CodingSessionCompactResult result, MemorySnapshot memorySnapshot) {
            this.result = result;
            this.memorySnapshot = memorySnapshot;
        }
    }
}
