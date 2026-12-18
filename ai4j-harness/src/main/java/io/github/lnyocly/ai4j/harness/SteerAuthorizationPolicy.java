package io.github.lnyocly.ai4j.harness;

import java.util.Locale;

/**
 * Authorization policy for safe-point {@code steer} injection.
 *
 * <p>Human/owner/system supervisors keep existing unrestricted steer authority. A
 * non-privileged supervisor (an Agent or Worker identity) may steer an execution only when
 * it is directly affiliated with that execution and the execution is not bound to a foreign
 * owner subject (cross-subject foreign lease fence):</p>
 * <ul>
 *   <li><strong>Parent Commander</strong>: the execution declares {@code parentExecutionId}
 *       whose parent execution {@code agentId}/{@code workerId} matches the actor.</li>
 *   <li><strong>Resident CEO</strong>: the actor identity uses the project-person binding
 *       convention {@code resident-ceo:<personId>} and the execution task's owner
 *       ({@code createdBy} canonical id) is that same person.</li>
 * </ul>
 *
 * <p>Any other actor, or a supervisor crossing into another owner's execution/lease, is
 * rejected fail-closed ({@code STEER_FORBIDDEN} / {@code FOREIGN_LEASE}).</p>
 */
final class SteerAuthorizationPolicy {

    static final String ERROR_STEER_FORBIDDEN = "STEER_FORBIDDEN";
    static final String ERROR_FOREIGN_LEASE = "FOREIGN_LEASE";
    static final String RESIDENT_CEO_PREFIX = "resident-ceo:";

    private static final String RESIDENT_CEO_ALT_PREFIX = "resident_ceo:";

    private SteerAuthorizationPolicy() {
    }

    static void assertCanSteer(HarnessState state, ExecutionRecord execution, HarnessActor actor) {
        if (execution == null) {
            throw new HarnessValidationException("execution is required for steer authorization");
        }
        if (actor == null || actor.isUnknown()) {
            throw forbidden("an unknown actor cannot inject safe-point steer instructions");
        }
        if (actor.isPrivilegedSupervisor(true)) {
            return;
        }
        if (isResidentCeoActor(actor)) {
            String supervisorSubject = residentCeoSubject(actor);
            String targetSubject = executionOwnerSubject(state, execution);
            assertSameOwnerSubject(actor, execution, supervisorSubject, targetSubject);
            return;
        }
        if (isParentCommander(state, execution, actor)) {
            String supervisorSubject = parentCommanderSubject(state, execution);
            String targetSubject = executionOwnerSubject(state, execution);
            assertSameOwnerSubject(actor, execution, supervisorSubject, targetSubject);
            return;
        }
        throw forbidden("actor " + actor.resolveKind().wireValue() + ":" + actor.getId()
                + " is not an affiliated Resident CEO or parent Commander for execution "
                + execution.getExecutionId());
    }

    static boolean isResidentCeoActor(HarnessActor actor) {
        String actorId = actor == null ? null : HarnessSupport.trimToNull(actor.getId());
        if (actorId == null) {
            return false;
        }
        String lower = actorId.toLowerCase(Locale.ROOT);
        return lower.startsWith(RESIDENT_CEO_PREFIX) || lower.startsWith(RESIDENT_CEO_ALT_PREFIX);
    }

    static String residentCeoSubject(HarnessActor actor) {
        String actorId = actor == null ? null : HarnessSupport.trimToNull(actor.getId());
        if (actorId == null) {
            return null;
        }
        String lower = actorId.toLowerCase(Locale.ROOT);
        String rest = lower.startsWith(RESIDENT_CEO_PREFIX)
                ? actorId.substring(RESIDENT_CEO_PREFIX.length())
                : (lower.startsWith(RESIDENT_CEO_ALT_PREFIX)
                        ? actorId.substring(RESIDENT_CEO_ALT_PREFIX.length()) : null);
        return normalizeSubject(rest);
    }

    private static boolean isParentCommander(HarnessState state, ExecutionRecord execution, HarnessActor actor) {
        ExecutionRecord parent = parentExecution(state, execution);
        if (parent == null || actor == null) {
            return false;
        }
        String actorId = HarnessSupport.trimToNull(actor.getId());
        if (actorId == null) {
            return false;
        }
        return ExecutionExclusionMatcher.sameActor(actorId, parent.getAgentId())
                || ExecutionExclusionMatcher.sameActor(actorId, parent.getWorkerId());
    }

    private static String parentCommanderSubject(HarnessState state, ExecutionRecord execution) {
        ExecutionRecord parent = parentExecution(state, execution);
        return parent == null ? null : executionOwnerSubject(state, parent);
    }

    private static ExecutionRecord parentExecution(HarnessState state, ExecutionRecord execution) {
        if (state == null || execution == null) {
            return null;
        }
        String parentId = HarnessSupport.trimToNull(execution.getParentExecutionId());
        return parentId == null ? null : state.getExecutions().get(parentId);
    }

    private static String executionOwnerSubject(HarnessState state, ExecutionRecord execution) {
        if (state == null || execution == null) {
            return null;
        }
        String taskId = HarnessSupport.trimToNull(execution.getTaskId());
        TaskRecord task = taskId == null ? null : state.getTasks().get(taskId);
        return task == null ? null : normalizeSubject(task.getCreatedBy());
    }

    private static void assertSameOwnerSubject(HarnessActor actor,
                                               ExecutionRecord execution,
                                               String supervisorSubject,
                                               String targetSubject) {
        if (supervisorSubject == null || targetSubject == null) {
            throw foreignLease(actor, execution, supervisorSubject, targetSubject);
        }
        if (!supervisorSubject.equals(targetSubject)) {
            throw foreignLease(actor, execution, supervisorSubject, targetSubject);
        }
    }

    private static String normalizeSubject(String raw) {
        String trimmed = HarnessSupport.trimToNull(raw);
        if (trimmed == null) {
            return null;
        }
        String stripped = VersionedGovernanceSupport.stripActorPrefix(trimmed);
        String normalized = HarnessSupport.trimToNull(stripped);
        return normalized == null ? null : normalized.toLowerCase(Locale.ROOT);
    }

    private static HarnessValidationException forbidden(String message) {
        return new HarnessValidationException(ERROR_STEER_FORBIDDEN, message);
    }

    private static HarnessValidationException foreignLease(HarnessActor actor,
                                                           ExecutionRecord execution,
                                                           String supervisorSubject,
                                                           String targetSubject) {
        return new HarnessValidationException(ERROR_FOREIGN_LEASE,
                "foreign lease fence rejected steer by " + (actor == null ? "null" : actor.resolveKind().wireValue() + ":" + actor.getId())
                        + " on execution " + execution.getExecutionId()
                        + ": supervisor subject '" + supervisorSubject
                        + "' does not own task subject '" + targetSubject + "'");
    }
}
