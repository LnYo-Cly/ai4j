package io.github.lnyocly.ai4j.harness.thread;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Durable state of one persistent Commander {@code TaskThread}.
 *
 * <p>Every field that drives restart-safe zombie prevention ({@code zeroActiveChildrenDeadlineEpochMs}
 * and {@code idleDeadlineEpochMs}) is persisted on disk so a restarted daemon restores both
 * TTL timers immediately without replaying history.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class TaskThreadRecord {

    private String threadId;
    private String scopeKey;
    private String parentTaskId;
    private String parentExecutionId;
    private String commanderActorId;
    private TaskThreadStatus status;
    @Builder.Default
    private List<String> childExecutionIds = new ArrayList<String>();
    @Builder.Default
    private List<String> activeChildExecutionIds = new ArrayList<String>();
    @Builder.Default
    private List<TaskThreadEvent> mailbox = new ArrayList<TaskThreadEvent>();

    /** Grace window after the last active child finished/disappeared. 0 disables the timer. */
    private long zeroActiveChildrenGraceTtlMs;
    /** Overall idle cap while {@code THREAD_WAITING}. 0 disables the timer. */
    private long maxIdleTtlMs;
    private long createdAtEpochMs;
    private long updatedAtEpochMs;
    private long waitingSinceEpochMs;
    private long zeroActiveChildrenSinceEpochMs;
    private long zeroActiveChildrenDeadlineEpochMs;
    private long idleDeadlineEpochMs;
    private long closedAtEpochMs;
    private long lastTurnAtEpochMs;
    private int turnCount;
    private int processedEventCount;
    private long nextSequence;
    private boolean closeRequested;
    private String closedReason;
    private boolean parentLeaseReleased;
    private String lastTurnSummary;
    private String lastError;
    private long version;

    public TaskThreadRecord copy() {
        TaskThreadRecord copy = new TaskThreadRecord();
        copy.threadId = threadId;
        copy.scopeKey = scopeKey;
        copy.parentTaskId = parentTaskId;
        copy.parentExecutionId = parentExecutionId;
        copy.commanderActorId = commanderActorId;
        copy.status = status;
        copy.childExecutionIds = childExecutionIds == null
                ? new ArrayList<String>() : new ArrayList<String>(childExecutionIds);
        copy.activeChildExecutionIds = activeChildExecutionIds == null
                ? new ArrayList<String>() : new ArrayList<String>(activeChildExecutionIds);
        copy.mailbox = mailbox == null ? new ArrayList<TaskThreadEvent>() : new ArrayList<TaskThreadEvent>(mailbox);
        copy.zeroActiveChildrenGraceTtlMs = zeroActiveChildrenGraceTtlMs;
        copy.maxIdleTtlMs = maxIdleTtlMs;
        copy.createdAtEpochMs = createdAtEpochMs;
        copy.updatedAtEpochMs = updatedAtEpochMs;
        copy.waitingSinceEpochMs = waitingSinceEpochMs;
        copy.zeroActiveChildrenSinceEpochMs = zeroActiveChildrenSinceEpochMs;
        copy.zeroActiveChildrenDeadlineEpochMs = zeroActiveChildrenDeadlineEpochMs;
        copy.idleDeadlineEpochMs = idleDeadlineEpochMs;
        copy.closedAtEpochMs = closedAtEpochMs;
        copy.lastTurnAtEpochMs = lastTurnAtEpochMs;
        copy.turnCount = turnCount;
        copy.processedEventCount = processedEventCount;
        copy.nextSequence = nextSequence;
        copy.closeRequested = closeRequested;
        copy.closedReason = closedReason;
        copy.parentLeaseReleased = parentLeaseReleased;
        copy.lastTurnSummary = lastTurnSummary;
        copy.lastError = lastError;
        copy.version = version;
        return copy;
    }

    public boolean hasActiveChildren() {
        return activeChildExecutionIds != null && !activeChildExecutionIds.isEmpty();
    }

    public int pendingMailboxSize() {
        return mailbox == null ? 0 : mailbox.size();
    }
}
