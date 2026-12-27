package io.github.lnyocly.ai4j.coding;

import io.github.lnyocly.ai4j.agent.AgentRequest;
import io.github.lnyocly.ai4j.agent.AgentResult;
import io.github.lnyocly.ai4j.agent.AgentSession;
import io.github.lnyocly.ai4j.agent.compact.CompactPolicy;
import io.github.lnyocly.ai4j.agent.compact.CompactResult;
import io.github.lnyocly.ai4j.agent.event.AgentListener;
import io.github.lnyocly.ai4j.agent.memory.AgentMemory;
import io.github.lnyocly.ai4j.agent.memory.InMemoryAgentMemory;
import io.github.lnyocly.ai4j.agent.memory.MemorySnapshot;
import io.github.lnyocly.ai4j.agent.sandbox.SandboxStatus;
import io.github.lnyocly.ai4j.coding.loop.CodingAgentLoopController;
import io.github.lnyocly.ai4j.coding.loop.CodingLoopDecision;
import io.github.lnyocly.ai4j.coding.compact.CodingSessionCompactor;
import io.github.lnyocly.ai4j.coding.compact.CodingToolResultMicroCompactResult;
import io.github.lnyocly.ai4j.coding.compact.CodingToolResultMicroCompactor;
import io.github.lnyocly.ai4j.coding.delegate.CodingDelegateRequest;
import io.github.lnyocly.ai4j.coding.delegate.CodingDelegateResult;
import io.github.lnyocly.ai4j.coding.process.BashProcessLogChunk;
import io.github.lnyocly.ai4j.coding.process.BashProcessInfo;
import io.github.lnyocly.ai4j.coding.process.StoredProcessSnapshot;
import io.github.lnyocly.ai4j.coding.process.SessionProcessRegistry;
import io.github.lnyocly.ai4j.coding.runtime.CodingRuntime;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

public class CodingSession implements AutoCloseable {

    private static final CodingSessionCompactor COMPACTOR = new CodingSessionCompactor();
    private static final CodingToolResultMicroCompactor TOOL_RESULT_MICRO_COMPACTOR = new CodingToolResultMicroCompactor();
    private static final CodingAgentLoopController LOOP_CONTROLLER = new CodingAgentLoopController();

    private final String sessionId;
    private final AgentSession delegate;
    private final WorkspaceContext workspaceContext;
    private volatile CodingAgentOptions options;
    private final SessionProcessRegistry processRegistry;
    private final CodingRuntime runtime;
    private CodingSessionCheckpoint checkpoint;
    private CodingSessionCompactResult lastAutoCompactResult;
    private CodingSessionCompactResult latestCompactResult;
    private Exception lastAutoCompactError;
    private final List<CodingSessionCompactResult> pendingAutoCompactResults = new ArrayList<CodingSessionCompactResult>();
    private final List<Exception> pendingAutoCompactErrors = new ArrayList<Exception>();
    private final List<CodingLoopDecision> pendingLoopDecisions = new ArrayList<CodingLoopDecision>();
    private int consecutiveAutoCompactFailures;
    private boolean autoCompactCircuitBreakerOpen;

    public CodingSession(AgentSession delegate,
                         WorkspaceContext workspaceContext,
                         CodingAgentOptions options,
                         SessionProcessRegistry processRegistry) {
        this(UUID.randomUUID().toString(), delegate, workspaceContext, options, processRegistry, null);
    }

    public CodingSession(String sessionId,
                         AgentSession delegate,
                         WorkspaceContext workspaceContext,
                         CodingAgentOptions options,
                         SessionProcessRegistry processRegistry) {
        this(sessionId, delegate, workspaceContext, options, processRegistry, null);
    }

    public CodingSession(AgentSession delegate,
                         WorkspaceContext workspaceContext,
                         CodingAgentOptions options,
                         SessionProcessRegistry processRegistry,
                         CodingRuntime runtime) {
        this(UUID.randomUUID().toString(), delegate, workspaceContext, options, processRegistry, runtime);
    }

    public CodingSession(String sessionId,
                         AgentSession delegate,
                         WorkspaceContext workspaceContext,
                         CodingAgentOptions options,
                         SessionProcessRegistry processRegistry,
                         CodingRuntime runtime) {
        this.sessionId = sessionId;
        this.delegate = delegate;
        this.workspaceContext = workspaceContext;
        this.options = options;
        this.processRegistry = processRegistry;
        this.runtime = runtime;
    }

    public CodingAgentResult run(String input) throws Exception {
        return run(CodingAgentRequest.builder().input(input).build());
    }

    public CodingAgentResult run(CodingAgentRequest request) throws Exception {
        clearPendingLoopArtifacts();
        return LOOP_CONTROLLER.run(this, request);
    }

    public CodingAgentResult runStream(CodingAgentRequest request, AgentListener listener) throws Exception {
        clearPendingLoopArtifacts();
        return LOOP_CONTROLLER.runStream(this, request, listener);
    }

    public String getSessionId() {
        return sessionId;
    }

    public AgentSession getDelegate() {
        return delegate;
    }

    public WorkspaceContext getWorkspaceContext() {
        return workspaceContext;
    }

    public CodingAgentOptions getOptions() {
        return options;
    }

    public void updateCompactionOptions(boolean autoCompactEnabled,
                                        int compactContextWindowTokens,
                                        int compactReserveTokens) {
        CodingAgentOptions current = this.options;
        int summaryMaxTokens = current == null ? 8192 : current.getCompactSummaryMaxOutputTokens();
        updateCompactionOptions(autoCompactEnabled, compactContextWindowTokens, compactReserveTokens, summaryMaxTokens);
    }

    public void updateCompactionOptions(boolean autoCompactEnabled,
                                        int compactContextWindowTokens,
                                        int compactReserveTokens,
                                        int compactSummaryMaxOutputTokens) {
        CodingAgentOptions base = this.options == null ? CodingAgentOptions.builder().build() : this.options;
        this.options = base.toBuilder()
                .autoCompactEnabled(autoCompactEnabled)
                .compactContextWindowTokens(Math.max(1024, compactContextWindowTokens))
                .compactReserveTokens(Math.max(0, compactReserveTokens))
                .compactSummaryMaxOutputTokens(Math.max(128, compactSummaryMaxOutputTokens))
                .build();
    }

    public CodingRuntime getRuntime() {
        return runtime;
    }

    public CodingDelegateResult delegate(CodingDelegateRequest request) throws Exception {
        if (runtime == null) {
            throw new IllegalStateException("coding runtime is unavailable for this session");
        }
        return runtime.delegate(this, request);
    }

    public CodingSessionSnapshot snapshot() {
        MemorySnapshot snapshot = exportMemory();
        List<Object> items = snapshot == null || snapshot.getItems() == null
                ? Collections.<Object>emptyList()
                : snapshot.getItems();
        List<BashProcessInfo> processes = listProcessInfos();
        List<StoredProcessSnapshot> processSnapshots = exportProcessSnapshots();
        CodingSessionCheckpoint effectiveCheckpoint = resolveCheckpoint(snapshot, processSnapshots, items.size(), false);
        String renderedSummary = CodingSessionCheckpointFormatter.render(effectiveCheckpoint);
        return CodingSessionSnapshot.builder()
                .sessionId(sessionId)
                .workspaceRoot(workspaceContext == null ? null : workspaceContext.getRootPath())
                .memoryItemCount(items.size())
                .summary(renderedSummary)
                .checkpointGoal(effectiveCheckpoint == null ? null : effectiveCheckpoint.getGoal())
                .checkpointGeneratedAtEpochMs(effectiveCheckpoint == null ? 0L : effectiveCheckpoint.getGeneratedAtEpochMs())
                .checkpointSplitTurn(effectiveCheckpoint != null && effectiveCheckpoint.isSplitTurn())
                .processCount(processes.size())
                .activeProcessCount(processRegistry == null ? 0 : processRegistry.activeCount())
                .restoredProcessCount(processRegistry == null ? 0 : processRegistry.restoredCount())
                .estimatedContextTokens(COMPACTOR.estimateContextTokens(items, renderedSummary))
                .lastCompactMode(resolveCompactMode(latestCompactResult))
                .lastCompactBeforeItemCount(latestCompactResult == null ? 0 : latestCompactResult.getBeforeItemCount())
                .lastCompactAfterItemCount(latestCompactResult == null ? 0 : latestCompactResult.getAfterItemCount())
                .lastCompactTokensBefore(latestCompactResult == null ? 0 : latestCompactResult.getEstimatedTokensBefore())
                .lastCompactTokensAfter(latestCompactResult == null ? 0 : latestCompactResult.getEstimatedTokensAfter())
                .lastCompactStrategy(latestCompactResult == null ? null : latestCompactResult.getStrategy())
                .lastCompactSummary(latestCompactResult == null ? null : latestCompactResult.getSummary())
                .autoCompactFailureCount(consecutiveAutoCompactFailures)
                .autoCompactCircuitBreakerOpen(autoCompactCircuitBreakerOpen)
                .processes(processes)
                .build();
    }

    public CodingSessionState exportState() {
        MemorySnapshot snapshot = exportMemory();
        List<Object> items = snapshot == null || snapshot.getItems() == null
                ? Collections.<Object>emptyList()
                : snapshot.getItems();
        List<StoredProcessSnapshot> processSnapshots = exportProcessSnapshots();
        return CodingSessionState.builder()
                .sessionId(sessionId)
                .runId(getRunId())
                .workspaceRoot(workspaceContext == null ? null : workspaceContext.getRootPath())
                .memorySnapshot(snapshot)
                .processCount(processSnapshots.size())
                .checkpoint(resolveCheckpoint(snapshot, processSnapshots, items.size(), false))
                .latestCompactResult(copyCompactResult(latestCompactResult))
                .autoCompactFailureCount(consecutiveAutoCompactFailures)
                .autoCompactCircuitBreakerOpen(autoCompactCircuitBreakerOpen)
                .processSnapshots(processSnapshots)
                .build();
    }

    public void restore(CodingSessionState state) {
        if (state == null) {
            return;
        }
        AgentMemory memory = resolveMemory();
        if (!(memory instanceof InMemoryAgentMemory)) {
            throw new IllegalStateException("restore is only supported for InMemoryAgentMemory");
        }
        ((InMemoryAgentMemory) memory).restore(state.getMemorySnapshot());
        if (processRegistry != null) {
            processRegistry.restoreSnapshots(state.getProcessSnapshots());
        }
        clearPendingLoopArtifacts();
        checkpoint = copyCheckpoint(state.getCheckpoint());
        latestCompactResult = copyCompactResult(state.getLatestCompactResult());
        if (checkpoint == null) {
            checkpoint = latestCompactResult == null ? null : copyCheckpoint(latestCompactResult.getCheckpoint());
        }
        if (checkpoint == null) {
            checkpoint = resolveCheckpoint(state.getMemorySnapshot(), state.getProcessSnapshots(), 0, false);
        }
        consecutiveAutoCompactFailures = Math.max(0, state.getAutoCompactFailureCount());
        autoCompactCircuitBreakerOpen = state.isAutoCompactCircuitBreakerOpen();
    }

    public int getMemoryItemCount() {
        MemorySnapshot snapshot = exportMemory();
        List<Object> items = snapshot == null ? null : snapshot.getItems();
        return items == null ? 0 : items.size();
    }

    public void truncateMemoryToItemCount(int targetCount) {
        AgentMemory memory = resolveMemory();
        if (memory == null) {
            return;
        }
        int clampedTarget = Math.max(0, targetCount);
        MemorySnapshot snapshot = exportMemory();
        List<Object> items = snapshot == null || snapshot.getItems() == null
                ? Collections.<Object>emptyList()
                : snapshot.getItems();
        if (clampedTarget >= items.size()) {
            return;
        }
        List<Object> truncated = new ArrayList<Object>(clampedTarget);
        for (int i = 0; i < clampedTarget; i++) {
            truncated.add(items.get(i));
        }
        MemorySnapshot nextSnapshot = MemorySnapshot.from(
                truncated,
                snapshot == null ? null : snapshot.getSummary()
        );
        if (memory instanceof InMemoryAgentMemory) {
            ((InMemoryAgentMemory) memory).restore(nextSnapshot);
        } else {
            memory.restore(nextSnapshot);
        }
        clearPendingLoopArtifacts();
    }

    public List<Object> copyMemoryItemsUpTo(int targetCount) {
        int clampedTarget = Math.max(0, targetCount);
        if (clampedTarget == 0) {
            return new ArrayList<Object>();
        }
        MemorySnapshot snapshot = exportMemory();
        List<Object> items = snapshot == null || snapshot.getItems() == null
                ? Collections.<Object>emptyList()
                : snapshot.getItems();
        int limit = Math.min(clampedTarget, items.size());
        List<Object> copied = new ArrayList<Object>(limit);
        for (int i = 0; i < limit; i++) {
            copied.add(deepCopyMemoryItem(items.get(i)));
        }
        return copied;
    }

    public CodingSessionCompactResult compact() {
        return compact(null);
    }

    public CodingSessionCompactResult compact(String summary) {
        InMemoryAgentMemory inMemoryMemory = requireInMemoryMemory();
        try {
            CodingSessionCompactResult result = COMPACTOR.compact(
                    sessionId,
                    delegate == null ? null : delegate.getContext(),
                    inMemoryMemory,
                    options,
                    summary,
                    exportProcessSnapshots(),
                    checkpoint,
                    true
            );
            checkpoint = result == null ? null : result.getCheckpoint();
            latestCompactResult = copyCompactResult(result);
            clearPendingLoopArtifacts();
            resetAutoCompactFailureTracking();
            return result;
        } catch (Exception ex) {
            throw propagateCompactException(ex);
        }
    }

    public List<BashProcessInfo> listProcesses() {
        return listProcessInfos();
    }

    public BashProcessInfo processStatus(String processId) {
        requireProcessRegistry();
        return processRegistry.status(processId);
    }

    public BashProcessLogChunk processLogs(String processId, Long offset, Integer limit) {
        requireProcessRegistry();
        return processRegistry.logs(processId, offset, limit);
    }

    public int writeProcess(String processId, String input) throws IOException {
        requireProcessRegistry();
        return processRegistry.write(processId, input);
    }

    public BashProcessInfo stopProcess(String processId) {
        requireProcessRegistry();
        return processRegistry.stop(processId);
    }

    public CodingSessionCompactResult drainLastAutoCompactResult() {
        CodingSessionCompactResult result = lastAutoCompactResult;
        lastAutoCompactResult = null;
        if (!pendingAutoCompactResults.isEmpty()) {
            pendingAutoCompactResults.remove(pendingAutoCompactResults.size() - 1);
        }
        return result;
    }

    public Exception drainLastAutoCompactError() {
        Exception error = lastAutoCompactError;
        lastAutoCompactError = null;
        if (!pendingAutoCompactErrors.isEmpty()) {
            pendingAutoCompactErrors.remove(pendingAutoCompactErrors.size() - 1);
        }
        return error;
    }

    public void clearAutoCompactState() {
        lastAutoCompactResult = null;
        lastAutoCompactError = null;
        pendingAutoCompactResults.clear();
        pendingAutoCompactErrors.clear();
    }

    public CodingSessionCompactResult getLastAutoCompactResult() {
        return copyCompactResult(lastAutoCompactResult);
    }

    public Exception getLastAutoCompactError() {
        return lastAutoCompactError;
    }

    public List<CodingSessionCompactResult> drainAutoCompactResults() {
        if (pendingAutoCompactResults.isEmpty()) {
            return Collections.emptyList();
        }
        List<CodingSessionCompactResult> drained = new ArrayList<CodingSessionCompactResult>();
        for (CodingSessionCompactResult result : pendingAutoCompactResults) {
            drained.add(copyCompactResult(result));
        }
        pendingAutoCompactResults.clear();
        lastAutoCompactResult = null;
        return drained;
    }

    public List<Exception> drainAutoCompactErrors() {
        if (pendingAutoCompactErrors.isEmpty()) {
            return Collections.emptyList();
        }
        List<Exception> drained = new ArrayList<Exception>(pendingAutoCompactErrors);
        pendingAutoCompactErrors.clear();
        lastAutoCompactError = null;
        return drained;
    }

    public void recordLoopDecision(CodingLoopDecision decision) {
        if (decision != null) {
            pendingLoopDecisions.add(decision.toBuilder().build());
        }
    }

    public List<CodingLoopDecision> drainLoopDecisions() {
        if (pendingLoopDecisions.isEmpty()) {
            return Collections.emptyList();
        }
        List<CodingLoopDecision> drained = new ArrayList<CodingLoopDecision>();
        for (CodingLoopDecision decision : pendingLoopDecisions) {
            drained.add(decision == null ? null : decision.toBuilder().build());
        }
        pendingLoopDecisions.clear();
        return drained;
    }

    public void clearPendingLoopArtifacts() {
        clearAutoCompactState();
        pendingLoopDecisions.clear();
    }

    private void maybeAutoCompact(CodingAgentOptions options) {
        // One failed summary attempt per turn, even if more tool steps follow.
        if (lastAutoCompactError != null || options == null || !options.isAutoCompactEnabled()) {
            return;
        }
        InMemoryAgentMemory inMemoryMemory;
        try {
            inMemoryMemory = requireInMemoryMemory();
        } catch (Exception ex) {
            lastAutoCompactError = ex;
            pendingAutoCompactErrors.add(ex);
            return;
        }
        if (autoCompactCircuitBreakerOpen) {
            lastAutoCompactError = new IllegalStateException(
                    "Automatic compaction is paused after " + consecutiveAutoCompactFailures
                            + " consecutive failures. Run a manual compact or reduce context to reset."
            );
            pendingAutoCompactErrors.add(lastAutoCompactError);
            return;
        }
        try {
            MemorySnapshot snapshot = inMemoryMemory.snapshot();
            CodingToolResultMicroCompactResult microCompactResult = TOOL_RESULT_MICRO_COMPACTOR.compact(
                    snapshot,
                    options,
                    targetTokens(options)
            );
            if (microCompactResult != null
                    && microCompactResult.getAfterTokens() <= targetTokens(options)) {
                inMemoryMemory.restore(MemorySnapshot.from(
                        microCompactResult.getItems(),
                        snapshot == null ? null : snapshot.getSummary()
                ));
                lastAutoCompactResult = buildMicroCompactResult(snapshot, microCompactResult);
                latestCompactResult = copyCompactResult(lastAutoCompactResult);
                pendingAutoCompactResults.add(copyCompactResult(lastAutoCompactResult));
                resetAutoCompactFailureTracking();
                return;
            }
            CodingSessionCompactResult result = compactWithTimeout(inMemoryMemory, options);
            if (result == null) {
                return;
            }
            lastAutoCompactResult = result;
            checkpoint = result.getCheckpoint();
            latestCompactResult = copyCompactResult(result);
            pendingAutoCompactResults.add(copyCompactResult(result));
            resetAutoCompactFailureTracking();
        } catch (Exception ex) {
            recordAutoCompactFailure(ex);
        }
    }

    private CodingSessionCompactResult compactWithTimeout(InMemoryAgentMemory memory, CodingAgentOptions budget) throws Exception {
        return CodingSessionAutoCompactGuard.compact(sessionId, delegate == null ? null : delegate.getContext(),
                memory, budget, checkpoint, exportProcessSnapshots(), budget.getAutoCompactTimeoutMs());
    }

    private InMemoryAgentMemory requireInMemoryMemory() {
        AgentMemory memory = resolveMemory();
        if (!(memory instanceof InMemoryAgentMemory)) {
            throw new IllegalStateException("compact is only supported for InMemoryAgentMemory");
        }
        return (InMemoryAgentMemory) memory;
    }

    private void requireProcessRegistry() {
        if (processRegistry == null) {
            throw new IllegalStateException("process registry is unavailable");
        }
    }

    private List<BashProcessInfo> listProcessInfos() {
        if (processRegistry == null) {
            return Collections.emptyList();
        }
        return new ArrayList<BashProcessInfo>(processRegistry.list());
    }

    private List<StoredProcessSnapshot> exportProcessSnapshots() {
        if (processRegistry == null) {
            return Collections.emptyList();
        }
        return processRegistry.exportSnapshots();
    }

    @Override
    public void close() {
        if (processRegistry != null) {
            processRegistry.close();
        }
    }

    private AgentMemory resolveMemory() {
        return delegate == null || delegate.getContext() == null ? null : delegate.getContext().getMemory();
    }

    private MemorySnapshot exportMemory() {
        AgentMemory memory = resolveMemory();
        if (memory == null) {
            return MemorySnapshot.from(Collections.emptyList(), null);
        }
        if (memory instanceof InMemoryAgentMemory) {
            return ((InMemoryAgentMemory) memory).snapshot();
        }
        return MemorySnapshot.from(memory.getItems(), memory.getSummary());
    }

    private Object deepCopyMemoryItem(Object item) {
        if (item instanceof java.util.Map) {
            java.util.Map<?, ?> source = (java.util.Map<?, ?>) item;
            java.util.Map<Object, Object> copy = new java.util.LinkedHashMap<Object, Object>();
            for (java.util.Map.Entry<?, ?> entry : source.entrySet()) {
                copy.put(entry.getKey(), deepCopyMemoryItem(entry.getValue()));
            }
            return copy;
        }
        if (item instanceof List) {
            List<?> source = (List<?>) item;
            List<Object> copy = new ArrayList<Object>(source.size());
            for (Object element : source) {
                copy.add(deepCopyMemoryItem(element));
            }
            return copy;
        }
        return item;
    }

    private CodingSessionCheckpoint resolveCheckpoint(MemorySnapshot snapshot,
                                                      List<StoredProcessSnapshot> processSnapshots,
                                                      int sourceItemCount,
                                                      boolean splitTurn) {
        if (checkpoint != null) {
            checkpoint = checkpoint.toBuilder()
                    .processSnapshots(copyProcesses(processSnapshots))
                    .sourceItemCount(sourceItemCount)
                    .splitTurn(splitTurn)
                    .build();
            return checkpoint;
        }
        String summary = snapshot == null ? null : snapshot.getSummary();
        checkpoint = CodingSessionCheckpointFormatter.create(summary, processSnapshots, sourceItemCount, splitTurn);
        return checkpoint;
    }

    private List<StoredProcessSnapshot> copyProcesses(List<StoredProcessSnapshot> processSnapshots) {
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

    private RuntimeException propagateCompactException(Exception ex) {
        if (ex instanceof RuntimeException) {
            return (RuntimeException) ex;
        }
        return new IllegalStateException("Failed to compact coding session", ex);
    }

    private String resolveCompactMode(CodingSessionCompactResult result) {
        if (result == null) {
            return null;
        }
        return result.isAutomatic() ? "auto" : "manual";
    }

    private static int targetTokens(CodingAgentOptions options) {
        return Math.max(0, options.getCompactContextWindowTokens() - options.getCompactReserveTokens());
    }

    private void resetAutoCompactFailureTracking() {
        consecutiveAutoCompactFailures = 0;
        autoCompactCircuitBreakerOpen = false;
    }

    private void recordAutoCompactFailure(Exception ex) {
        consecutiveAutoCompactFailures += 1;
        int threshold = options == null ? 0 : Math.max(0, options.getAutoCompactMaxConsecutiveFailures());
        if (threshold > 0 && consecutiveAutoCompactFailures >= threshold) {
            autoCompactCircuitBreakerOpen = true;
            lastAutoCompactError = new IllegalStateException(
                    "Automatic compaction failed " + consecutiveAutoCompactFailures
                            + " consecutive times; circuit breaker opened.",
                    ex
            );
        } else {
            lastAutoCompactError = ex;
        }
        pendingAutoCompactErrors.add(lastAutoCompactError);
    }

    private CodingSessionCompactResult buildMicroCompactResult(MemorySnapshot snapshot,
                                                               CodingToolResultMicroCompactResult microCompactResult) {
        List<Object> rawItems = snapshot == null || snapshot.getItems() == null
                ? Collections.<Object>emptyList()
                : snapshot.getItems();
        return CodingSessionCompactResult.builder()
                .sessionId(sessionId)
                .beforeItemCount(rawItems.size())
                .afterItemCount(microCompactResult.getItems() == null ? 0 : microCompactResult.getItems().size())
                .summary(microCompactResult.getSummary())
                .automatic(true)
                .splitTurn(false)
                .estimatedTokensBefore(microCompactResult.getBeforeTokens())
                .estimatedTokensAfter(microCompactResult.getAfterTokens())
                .strategy("tool-result-micro")
                .compactedToolResultCount(microCompactResult.getCompactedToolResultCount())
                .checkpoint(checkpoint == null ? null : checkpoint.toBuilder().build())
                .build();
    }

    private CodingSessionCompactResult copyCompactResult(CodingSessionCompactResult result) {
        if (result == null) {
            return null;
        }
        return result.toBuilder()
                .checkpoint(copyCheckpoint(result.getCheckpoint()))
                .build();
    }

    private CodingSessionCheckpoint copyCheckpoint(CodingSessionCheckpoint source) {
        return CodingSessionAutoCompactGuard.copyCheckpoint(source);
    }

    public CodingAgentResult runSingleTurn(CodingAgentRequest request, String hiddenInstructions) throws Exception {
        final String turnId = resolveTurnId(request);
        AgentResult result = CodingSessionScope.runWithSession(this, new CodingSessionScope.SessionCallable<AgentResult>() {
            @Override
            public AgentResult call() throws Exception {
                AgentSession executionSession = resolveExecutionSession(hiddenInstructions);
                Object input = request == null ? null : request.getInput();
                return executionSession.run(AgentRequest.builder()
                        .input(input)
                        .metadata(enrichAgentMetadata(request, turnId, executionSession))
                        .build());
            }
        });
        maybeAutoCompact(options);
        return CodingAgentResult.from(sessionId, result);
    }

    public CodingAgentResult runSingleTurnStream(CodingAgentRequest request,
                                                 AgentListener listener,
                                                 String hiddenInstructions) throws Exception {
        final String turnId = resolveTurnId(request);
        AgentResult result = CodingSessionScope.runWithSession(this, new CodingSessionScope.SessionCallable<AgentResult>() {
            @Override
            public AgentResult call() throws Exception {
                AgentSession executionSession = resolveExecutionSession(hiddenInstructions);
                Object input = request == null ? null : request.getInput();
                return executionSession.runStreamResult(AgentRequest.builder()
                        .input(input)
                        .metadata(enrichAgentMetadata(request, turnId, executionSession))
                        .build(), listener);
            }
        });
        maybeAutoCompact(options);
        return CodingAgentResult.from(sessionId, result);
    }

    private AgentSession resolveExecutionSession(String hiddenInstructions) {
        lastAutoCompactResult = null;
        lastAutoCompactError = null;
        if (delegate == null || delegate.getContext() == null) {
            return delegate;
        }
        CompactPolicy policy = delegate.getContext().getCompactPolicy();
        io.github.lnyocly.ai4j.agent.model.AgentModelClient client = delegate.getContext().getModelClient();
        if (policy == null && options != null && options.isAutoCompactEnabled() && resolveMemory() instanceof InMemoryAgentMemory) {
            client = new CodingOverflowRecovery(delegate.getContext(), () -> {
                if (autoCompactCircuitBreakerOpen || lastAutoCompactError != null || !options.isAutoCompactEnabled()) return false;
                MemorySnapshot snapshot = resolveMemory().snapshot();
                if (snapshot.getItems().size() < 2) return false;
                CodingSessionCompactResult prior = lastAutoCompactResult;
                maybeAutoCompact(CodingOverflowRecovery.smallerBudget(options,
                        COMPACTOR.estimateContextTokens(snapshot.getItems(), snapshot.getSummary())));
                return lastAutoCompactResult != prior && lastAutoCompactResult.getEstimatedTokensAfter()
                        < lastAutoCompactResult.getEstimatedTokensBefore();
            });
            policy = new CompactPolicy() {
                @Override
                public boolean shouldCompact(MemorySnapshot snapshot) {
                    return options != null && options.isAutoCompactEnabled() && lastAutoCompactError == null
                            && !autoCompactCircuitBreakerOpen && snapshot.getItems().size() > 1
                            && COMPACTOR.estimateContextTokens(snapshot.getItems(), snapshot.getSummary()) >= targetTokens(options);
                }

                @Override
                public CompactResult compact(MemorySnapshot snapshot) {
                    maybeAutoCompact(options);
                    if (lastAutoCompactError != null || lastAutoCompactResult == null) {
                        throw new IllegalStateException("No compaction result", lastAutoCompactError);
                    }
                    // The coding guard has already restored this session's shared memory.
                    return CompactResult.builder().summary(lastAutoCompactResult.getSummary()).build();
                }
            };
        } else if (isBlank(hiddenInstructions)) {
            return delegate;
        }
        return new AgentSession(
                delegate.getRuntime(),
                delegate.getContext().toBuilder()
                        .modelClient(client).compactPolicy(policy)
                        .instructions(mergeText(delegate.getContext().getInstructions(), hiddenInstructions))
                        .build(),
                delegate.getMetadata(),
                delegate.getEventLog(),
                delegate.getStore(),
                delegate.getRunId()
        );
    }

    private java.util.Map<String, Object> enrichAgentMetadata(CodingAgentRequest request, String turnId, AgentSession executionSession) {
        java.util.Map<String, Object> metadata = request == null || request.getMetadata() == null
                ? new java.util.LinkedHashMap<String, Object>()
                : new java.util.LinkedHashMap<String, Object>(request.getMetadata());
        metadata.put(AgentRequest.METADATA_KEY_SESSION_ID, sessionId);
        if (executionSession != null && executionSession.getRunId() != null) {
            metadata.put(AgentRequest.METADATA_KEY_RUN_ID, executionSession.getRunId());
        }
        if (turnId != null) {
            metadata.put(AgentRequest.METADATA_KEY_TURN_ID, turnId);
        }
        return metadata;
    }

    public void updateSandboxStatus(SandboxStatus status) {
        if (delegate != null) {
            delegate.updateSandboxStatus(status);
        }
    }

    public void clearSandbox() {
        if (delegate != null) {
            delegate.clearSandbox();
        }
    }

    private String resolveTurnId(CodingAgentRequest request) {
        String turnId = request == null ? null : trimToNull(request.getMetadataString(CodingAgentRequest.METADATA_KEY_TURN_ID));
        return turnId == null ? newTurnId() : turnId;
    }

    private String mergeText(String base, String extra) {
        if (isBlank(base)) {
            return extra;
        }
        if (isBlank(extra)) {
            return base;
        }
        return base + "\n\n" + extra;
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public String getRunId() {
        return delegate == null ? null : delegate.getRunId();
    }

    private String newTurnId() {
        return UUID.randomUUID().toString();
    }
}
