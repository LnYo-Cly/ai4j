package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Cross-ledger global Worker concurrency cap ({@code machineMaxConcurrent}) shared across all
 * local and remote ledgers running on the same machine (D22).
 *
 * <p>Uses a fair FIFO wait queue backed by {@link ReentrantLock} so excess Worker dispatches
 * queue cleanly instead of oversubscribing, and dynamic cap updates wake queued waiters
 * immediately.</p>
 */
public final class MachineConcurrencyLimiter {

    public static final int DEFAULT_MAX_CONCURRENT = 4;
    public static final int MIN_MAX_CONCURRENT = 1;
    public static final int MAX_MAX_CONCURRENT = 64;
    private static final String POLICY_FILENAME = "runtime-pool-policy.json";

    private static final ConcurrentHashMap<String, MachineConcurrencyLimiter> SHARED_BY_CONFIG_DIR =
            new ConcurrentHashMap<String, MachineConcurrencyLimiter>();

    public static final class Permit implements AutoCloseable {
        private final MachineConcurrencyLimiter owner;
        private final String ledgerKey;
        private final AtomicBoolean released = new AtomicBoolean(false);

        Permit(MachineConcurrencyLimiter owner, String ledgerKey) {
            this.owner = owner;
            this.ledgerKey = ledgerKey;
        }

        public String getLedgerKey() {
            return ledgerKey;
        }

        public void release() {
            if (released.compareAndSet(false, true)) {
                owner.releaseInternal(ledgerKey);
            }
        }

        @Override
        public void close() {
            release();
        }
    }

    private static final class Waiter {
        final Condition condition;
        final String ledgerKey;
        final String taskId;

        Waiter(Condition condition, String ledgerKey, String taskId) {
            this.condition = condition;
            this.ledgerKey = ledgerKey;
            this.taskId = taskId;
        }
    }

    public static final class ResourceWaitEntry {
        private final String queueId;
        private final String ledgerKey;
        private final String taskId;
        private final String executionId;
        private final String dispatchKind;
        private final String reason;
        private final List<Map<String, Object>> unmetConstraints;
        private final long queuedAtEpochMs;
        private final int position;

        ResourceWaitEntry(String queueId,
                          String ledgerKey,
                          String taskId,
                          String executionId,
                          String dispatchKind,
                          String reason,
                          List<Map<String, Object>> unmetConstraints,
                          long queuedAtEpochMs,
                          int position) {
            this.queueId = queueId;
            this.ledgerKey = ledgerKey;
            this.taskId = taskId;
            this.executionId = executionId;
            this.dispatchKind = dispatchKind;
            this.reason = reason;
            this.unmetConstraints = copyConstraints(unmetConstraints);
            this.queuedAtEpochMs = queuedAtEpochMs;
            this.position = position;
        }

        public String getQueueId() { return queueId; }
        public String getLedgerKey() { return ledgerKey; }
        public String getTaskId() { return taskId; }
        public String getExecutionId() { return executionId; }
        public String getDispatchKind() { return dispatchKind; }
        public String getReason() { return reason; }
        public List<Map<String, Object>> getUnmetConstraints() { return unmetConstraints; }
        public long getQueuedAtEpochMs() { return queuedAtEpochMs; }
        public int getPosition() { return position; }

        ResourceWaitEntry withPosition(int pos) {
            return new ResourceWaitEntry(queueId, ledgerKey, taskId, executionId, dispatchKind,
                    reason, unmetConstraints, queuedAtEpochMs, pos);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("queueId", queueId);
            m.put("status", "WAITING_RESOURCE");
            m.put("ledgerKey", ledgerKey);
            if (taskId != null) m.put("taskId", taskId);
            if (executionId != null) m.put("executionId", executionId);
            if (dispatchKind != null) m.put("dispatchKind", dispatchKind);
            if (reason != null) m.put("reason", reason);
            m.put("unmetConstraints", unmetConstraints);
            m.put("queuedAtEpochMs", Long.valueOf(queuedAtEpochMs));
            m.put("queuePosition", Integer.valueOf(position));
            return m;
        }

        private static List<Map<String, Object>> copyConstraints(List<Map<String, Object>> raw) {
            if (raw == null || raw.isEmpty()) {
                return Collections.emptyList();
            }
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(raw.size());
            for (Map<String, Object> item : raw) {
                if (item != null) {
                    out.add(Collections.unmodifiableMap(new LinkedHashMap<String, Object>(item)));
                }
            }
            return Collections.unmodifiableList(out);
        }
    }

    private final Path policyFile;
    private final ReentrantLock lock = new ReentrantLock(true);
    private final Deque<Waiter> waitQueue = new ArrayDeque<Waiter>();
    private final Deque<ResourceWaitEntry> resourceWaitQueue = new ArrayDeque<ResourceWaitEntry>();
    private final Map<String, Integer> activeByLedger = new LinkedHashMap<String, Integer>();

    private int maxConcurrent;
    private int activeCount = 0;
    private int peakActiveCount = 0;
    private long totalQueuedDispatches = 0L;

    public MachineConcurrencyLimiter(int maxConcurrent) {
        this(maxConcurrent, null);
    }

    private MachineConcurrencyLimiter(int initialMaxConcurrent, Path policyFile) {
        this.policyFile = policyFile;
        this.maxConcurrent = clamp(initialMaxConcurrent);
        if (this.policyFile != null) {
            loadFromDiskLocked();
        }
    }

    public static MachineConcurrencyLimiter forConfigDir(Path configDir) {
        if (configDir == null) {
            return new MachineConcurrencyLimiter(DEFAULT_MAX_CONCURRENT);
        }
        Path normalized = configDir.toAbsolutePath().normalize();
        String key = normalized.toString();
        MachineConcurrencyLimiter existing = SHARED_BY_CONFIG_DIR.get(key);
        if (existing != null) {
            return existing;
        }
        MachineConcurrencyLimiter created = new MachineConcurrencyLimiter(
                DEFAULT_MAX_CONCURRENT, normalized.resolve(POLICY_FILENAME));
        MachineConcurrencyLimiter raced = SHARED_BY_CONFIG_DIR.putIfAbsent(key, created);
        return raced != null ? raced : created;
    }

    public static int clamp(int value) {
        return Math.max(MIN_MAX_CONCURRENT, Math.min(MAX_MAX_CONCURRENT, value));
    }

    public int getMaxConcurrent() {
        lock.lock();
        try {
            return maxConcurrent;
        } finally {
            lock.unlock();
        }
    }

    public void setMaxConcurrent(int newMaxConcurrent) {
        int clamped = clamp(newMaxConcurrent);
        lock.lock();
        try {
            this.maxConcurrent = clamped;
            saveToDiskLocked();
            signalEligibleWaitersLocked();
        } finally {
            lock.unlock();
        }
    }

    public int getActiveCount() {
        lock.lock();
        try {
            return activeCount;
        } finally {
            lock.unlock();
        }
    }

    public int getQueuedCount() {
        lock.lock();
        try {
            return waitQueue.size() + resourceWaitQueue.size();
        } finally {
            lock.unlock();
        }
    }

    public int getResourceQueuedCount() {
        lock.lock();
        try {
            return resourceWaitQueue.size();
        } finally {
            lock.unlock();
        }
    }

    public ResourceWaitEntry enqueueResourceWait(String ledgerKey,
                                                 String taskId,
                                                 String executionId,
                                                 String dispatchKind,
                                                 String reason,
                                                 List<Map<String, Object>> unmetConstraints) {
        String normLedger = normalizeLedgerKey(ledgerKey);
        lock.lock();
        try {
            String queueId = "rq_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            int position = resourceWaitQueue.size() + 1;
            ResourceWaitEntry entry = new ResourceWaitEntry(
                    queueId, normLedger, taskId, executionId, dispatchKind,
                    reason, unmetConstraints, System.currentTimeMillis(), position);
            resourceWaitQueue.addLast(entry);
            totalQueuedDispatches++;
            return entry;
        } finally {
            lock.unlock();
        }
    }

    public boolean removeResourceWait(String queueId) {
        if (queueId == null || queueId.trim().isEmpty()) {
            return false;
        }
        String target = queueId.trim();
        lock.lock();
        try {
            Iterator<ResourceWaitEntry> it = resourceWaitQueue.iterator();
            while (it.hasNext()) {
                ResourceWaitEntry e = it.next();
                if (target.equals(e.getQueueId())) {
                    it.remove();
                    return true;
                }
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    public int getResourceWaitPosition(String queueId) {
        ResourceWaitEntry entry = findResourceWait(queueId);
        return entry == null ? -1 : entry.getPosition();
    }

    public ResourceWaitEntry findResourceWait(String queueId) {
        if (queueId == null || queueId.trim().isEmpty()) {
            return null;
        }
        String target = queueId.trim();
        lock.lock();
        try {
            int pos = 1;
            for (ResourceWaitEntry e : resourceWaitQueue) {
                if (target.equals(e.getQueueId())) {
                    return e.withPosition(pos);
                }
                pos++;
            }
            return null;
        } finally {
            lock.unlock();
        }
    }

    public List<ResourceWaitEntry> listResourceWaits() {
        lock.lock();
        try {
            List<ResourceWaitEntry> out = new ArrayList<ResourceWaitEntry>(resourceWaitQueue.size());
            int pos = 1;
            for (ResourceWaitEntry e : resourceWaitQueue) {
                out.add(e.withPosition(pos++));
            }
            return Collections.unmodifiableList(out);
        } finally {
            lock.unlock();
        }
    }

    public int getPeakActiveCount() {
        lock.lock();
        try {
            return peakActiveCount;
        } finally {
            lock.unlock();
        }
    }

    public long getTotalQueuedDispatches() {
        lock.lock();
        try {
            return totalQueuedDispatches;
        } finally {
            lock.unlock();
        }
    }

    public int remainingSlots() {
        lock.lock();
        try {
            return Math.max(0, maxConcurrent - activeCount);
        } finally {
            lock.unlock();
        }
    }

    public boolean hasAvailableSlot() {
        return remainingSlots() > 0;
    }

    public Permit tryAcquire(String ledgerKey, String taskId) {
        String normLedger = normalizeLedgerKey(ledgerKey);
        lock.lock();
        try {
            if (activeCount < maxConcurrent && waitQueue.isEmpty()) {
                incrementActiveLocked(normLedger);
                return new Permit(this, normLedger);
            }
            return null;
        } finally {
            lock.unlock();
        }
    }

    public Permit acquire(String ledgerKey, String taskId) throws InterruptedException {
        return acquire(ledgerKey, taskId, 0L, null, null);
    }

    public Permit acquire(String ledgerKey,
                          String taskId,
                          long timeoutMs,
                          Runnable onQueued,
                          Runnable onAcquired) throws InterruptedException {
        String normLedger = normalizeLedgerKey(ledgerKey);
        boolean wasQueued = false;
        lock.lock();
        try {
            if (activeCount < maxConcurrent && waitQueue.isEmpty()) {
                incrementActiveLocked(normLedger);
            } else {
                wasQueued = true;
                totalQueuedDispatches++;
                Waiter waiter = new Waiter(lock.newCondition(), normLedger, taskId);
                waitQueue.addLast(waiter);
                if (onQueued != null) {
                    lock.unlock();
                    try {
                        onQueued.run();
                    } catch (RuntimeException ignored) {
                    } finally {
                        lock.lock();
                    }
                }
                long deadlineNanos = timeoutMs > 0L ? (System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)) : 0L;
                try {
                    while (!(waitQueue.peekFirst() == waiter && activeCount < maxConcurrent)) {
                        if (timeoutMs > 0L) {
                            long remaining = deadlineNanos - System.nanoTime();
                            if (remaining <= 0L) {
                                waitQueue.remove(waiter);
                                signalEligibleWaitersLocked();
                                throw new IllegalStateException(
                                        "Timed out waiting for machine concurrency slot (machineMaxConcurrent="
                                                + maxConcurrent + ", active=" + activeCount + ")");
                            }
                            waiter.condition.awaitNanos(remaining);
                        } else {
                            waiter.condition.await();
                        }
                    }
                    waitQueue.removeFirst();
                    incrementActiveLocked(normLedger);
                    signalEligibleWaitersLocked();
                } catch (InterruptedException ex) {
                    waitQueue.remove(waiter);
                    signalEligibleWaitersLocked();
                    throw ex;
                }
            }
        } finally {
            lock.unlock();
        }
        if (wasQueued && onAcquired != null) {
            try {
                onAcquired.run();
            } catch (RuntimeException ignored) {
            }
        }
        return new Permit(this, normLedger);
    }

    public Map<String, Object> snapshot() {
        lock.lock();
        try {
            int totalQueued = waitQueue.size() + resourceWaitQueue.size();
            List<Map<String, Object>> resourceWaits = new ArrayList<Map<String, Object>>(resourceWaitQueue.size());
            int pos = 1;
            for (ResourceWaitEntry e : resourceWaitQueue) {
                resourceWaits.add(e.withPosition(pos++).toMap());
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("machineMaxConcurrent", Integer.valueOf(maxConcurrent));
            out.put("machineActiveWorkers", Integer.valueOf(activeCount));
            out.put("machineQueuedWorkers", Integer.valueOf(totalQueued));
            out.put("resourceQueuedWorkers", Integer.valueOf(resourceWaitQueue.size()));
            out.put("resourceWaitQueue", resourceWaits);
            out.put("peakMachineActiveWorkers", Integer.valueOf(peakActiveCount));
            out.put("totalQueuedDispatches", Long.valueOf(totalQueuedDispatches));
            out.put("activeByLedger", new LinkedHashMap<String, Integer>(activeByLedger));
            return out;
        } finally {
            lock.unlock();
        }
    }

    private void incrementActiveLocked(String ledgerKey) {
        activeCount++;
        if (activeCount > peakActiveCount) {
            peakActiveCount = activeCount;
        }
        Integer prev = activeByLedger.get(ledgerKey);
        activeByLedger.put(ledgerKey, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
    }

    private void releaseInternal(String ledgerKey) {
        lock.lock();
        try {
            if (activeCount > 0) {
                activeCount--;
            }
            Integer prev = activeByLedger.get(ledgerKey);
            if (prev != null) {
                int next = prev.intValue() - 1;
                if (next <= 0) {
                    activeByLedger.remove(ledgerKey);
                } else {
                    activeByLedger.put(ledgerKey, Integer.valueOf(next));
                }
            }
            signalEligibleWaitersLocked();
        } finally {
            lock.unlock();
        }
    }

    private void signalEligibleWaitersLocked() {
        if (activeCount < maxConcurrent && !waitQueue.isEmpty()) {
            Waiter head = waitQueue.peekFirst();
            if (head != null) {
                head.condition.signal();
            }
        }
    }

    private void loadFromDiskLocked() {
        if (policyFile == null || !Files.isRegularFile(policyFile)) {
            return;
        }
        try {
            byte[] raw = Files.readAllBytes(policyFile);
            ObjectNode root = CliJson.parseObject(raw);
            if (root != null && root.has("machineMaxConcurrent") && root.get("machineMaxConcurrent").isNumber()) {
                this.maxConcurrent = clamp(root.get("machineMaxConcurrent").asInt(DEFAULT_MAX_CONCURRENT));
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void saveToDiskLocked() {
        if (policyFile == null) {
            return;
        }
        try {
            Path parent = policyFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> doc = new LinkedHashMap<String, Object>();
            doc.put("machineMaxConcurrent", Integer.valueOf(maxConcurrent));
            Files.write(policyFile, CliJson.toPrettyJson(doc).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private static String normalizeLedgerKey(String ledgerKey) {
        if (ledgerKey == null) {
            return "local:default";
        }
        String t = ledgerKey.trim();
        return t.isEmpty() ? "local:default" : t;
    }
}
