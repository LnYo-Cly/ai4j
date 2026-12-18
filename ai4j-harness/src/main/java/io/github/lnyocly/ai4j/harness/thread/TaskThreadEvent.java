package io.github.lnyocly.ai4j.harness.thread;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One durable mailbox item addressed to a Commander {@code TaskThread}.
 *
 * <p>Events are persisted in the thread's FIFO mailbox before any wake-up happens, so a
 * daemon restart never loses a child completion, a {@code runtime_report}, a parent steer
 * or a TTL expiration.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class TaskThreadEvent {

    /** Event kinds that may wake a {@code THREAD_WAITING} Commander. */
    public enum Type {
        CHILD_COMPLETED,
        CHILD_FAILED,
        RUNTIME_REPORT,
        PARENT_STEER,
        TTL_EXPIRED
    }

    public static final String REPORT_QUESTION = "question";
    public static final String REPORT_BLOCKER = "blocker";

    private String eventId;
    private Type type;
    private String childExecutionId;
    private String childActorId;
    private String summary;
    /** For {@link Type#RUNTIME_REPORT}: {@code question}, {@code blocker}, {@code milestone} or {@code converged}. */
    private String reportKind;
    /** Optional action requested by the reporting child (e.g. {@code merge_pr}, {@code runtime_steer}). */
    private String requestedAction;
    private Map<String, Object> payload;
    private long createdAtEpochMs;
    private long sequence;

    public static TaskThreadEvent childCompleted(String eventId,
                                                 String childExecutionId,
                                                 String summary,
                                                 long nowMs) {
        return TaskThreadEvent.builder()
                .eventId(eventId)
                .type(Type.CHILD_COMPLETED)
                .childExecutionId(childExecutionId)
                .summary(summary)
                .createdAtEpochMs(nowMs)
                .build();
    }

    public static TaskThreadEvent childFailed(String eventId,
                                              String childExecutionId,
                                              String summary,
                                              long nowMs) {
        return TaskThreadEvent.builder()
                .eventId(eventId)
                .type(Type.CHILD_FAILED)
                .childExecutionId(childExecutionId)
                .summary(summary)
                .createdAtEpochMs(nowMs)
                .build();
    }

    public static TaskThreadEvent runtimeReport(String eventId,
                                                String childExecutionId,
                                                String childActorId,
                                                String reportKind,
                                                String summary,
                                                String requestedAction,
                                                Map<String, Object> payload,
                                                long nowMs) {
        return TaskThreadEvent.builder()
                .eventId(eventId)
                .type(Type.RUNTIME_REPORT)
                .childExecutionId(childExecutionId)
                .childActorId(childActorId)
                .reportKind(reportKind)
                .summary(summary)
                .requestedAction(requestedAction)
                .payload(payload == null ? null : new LinkedHashMap<String, Object>(payload))
                .createdAtEpochMs(nowMs)
                .build();
    }

    public static TaskThreadEvent parentSteer(String eventId, String summary, long nowMs) {
        return TaskThreadEvent.builder()
                .eventId(eventId)
                .type(Type.PARENT_STEER)
                .summary(summary)
                .createdAtEpochMs(nowMs)
                .build();
    }

    public static TaskThreadEvent ttlExpired(String eventId, String reason, long nowMs) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("reason", reason);
        return TaskThreadEvent.builder()
                .eventId(eventId)
                .type(Type.TTL_EXPIRED)
                .summary("TTL expired: " + reason)
                .payload(payload)
                .createdAtEpochMs(nowMs)
                .build();
    }
}
