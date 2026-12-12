package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.fleet.OrphanHandoffExport;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Exports active/in-progress team tasks and executions owned by a revoked member or their
 * bound devices into {@link OrphanHandoffExport} records while strictly excluding private sessions.
 */
final class ProjectMemberHandoffExporter {

    private static final String[] ACTOR_PREFIXES = new String[]{
            "human:", "owner:", "agent:", "worker:", "user:", "node:", "fleet-node:", "fleet-worker:", "edge-worker:"
    };

    private ProjectMemberHandoffExporter() {
    }

    static List<OrphanHandoffExport> exportActiveWork(HarnessCommandGateway gateway,
                                                      String tenantId,
                                                      String projectId,
                                                      String targetPrincipalId,
                                                      List<String> blockedDevices,
                                                      long nowEpochMs) {
        if (gateway == null) {
            return Collections.emptyList();
        }
        Set<String> deviceSet = new LinkedHashSet<String>();
        if (blockedDevices != null) {
            for (String dev : blockedDevices) {
                if (dev != null && !dev.trim().isEmpty()) {
                    deviceSet.add(dev.trim().toLowerCase(Locale.ROOT));
                }
            }
        }

        List<OrphanHandoffExport> exports = new ArrayList<OrphanHandoffExport>();
        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            List<TaskRecord> allTasks = gateway.listTasks();
            Map<String, TaskRecord> projectTasks = new LinkedHashMap<String, TaskRecord>();
            Set<String> privateTaskIds = new LinkedHashSet<String>();
            for (TaskRecord task : allTasks) {
                if (task == null) {
                    continue;
                }
                if (isPrivateScopeOrMetadata(task.getScopeKey(), task.getMetadata())) {
                    if (task.getTaskId() != null) {
                        privateTaskIds.add(task.getTaskId());
                    }
                    continue;
                }
                if (belongsToProject(task, projectId)) {
                    projectTasks.put(task.getTaskId(), task);
                }
            }

            Set<String> exportedTaskIds = new LinkedHashSet<String>();
            List<ExecutionRecord> allExecutions = gateway.listExecutions();
            for (ExecutionRecord exec : allExecutions) {
                if (exec == null || !isActiveExecution(exec.getStatus())) {
                    continue;
                }
                if (exec.getTaskId() != null && privateTaskIds.contains(exec.getTaskId())) {
                    continue;
                }
                TaskRecord task = exec.getTaskId() == null ? null : projectTasks.get(exec.getTaskId());
                if (isPrivateScopeOrMetadata(exec.getScopeKey(), task == null ? null : task.getMetadata())) {
                    continue;
                }
                boolean execInProject = task != null || projectId.equals(HarnessSupport.trimToNull(exec.getScopeKey()));
                if (!execInProject) {
                    continue;
                }
                boolean owned = matchesPrincipalOrDevices(exec.getWorkerId(), targetPrincipalId, deviceSet)
                        || matchesPrincipalOrDevices(exec.getAssignedNodeId(), targetPrincipalId, deviceSet)
                        || matchesPrincipalOrDevices(exec.getTargetNodeId(), targetPrincipalId, deviceSet)
                        || (task != null && isTaskOwnedBy(task, targetPrincipalId, deviceSet));
                if (!owned) {
                    continue;
                }
                exports.add(OrphanHandoffExport.builder()
                        .exportId("handoff_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                        .scopeKey(HarnessSupport.trimToNull(exec.getScopeKey()) != null ? exec.getScopeKey() : projectId)
                        .executionId(exec.getExecutionId())
                        .taskId(exec.getTaskId())
                        .handoffId(exec.getHandoffId())
                        .checkpointId(exec.getCheckpointId())
                        .previousNodeId(firstNonBlank(exec.getAssignedNodeId(), exec.getTargetNodeId()))
                        .previousWorkerId(firstNonBlank(exec.getWorkerId(), targetPrincipalId))
                        .previousLeaseId(exec.getLeaseId())
                        .previousFencingToken(exec.getFencingToken())
                        .status(OrphanHandoffExport.Status.PENDING_TAKEOVER)
                        .exportedAtEpochMs(nowEpochMs)
                        .requiredTags(HarnessSupport.copyList(exec.getRequiredTags()))
                        .build());
                if (exec.getTaskId() != null) {
                    exportedTaskIds.add(exec.getTaskId());
                }
            }

            for (TaskRecord task : projectTasks.values()) {
                if (exportedTaskIds.contains(task.getTaskId()) || !isActiveTask(task.getStatus())) {
                    continue;
                }
                if (!isTaskOwnedBy(task, targetPrincipalId, deviceSet)) {
                    continue;
                }
                exports.add(OrphanHandoffExport.builder()
                        .exportId("handoff_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12))
                        .scopeKey(HarnessSupport.trimToNull(task.getScopeKey()) != null ? task.getScopeKey() : projectId)
                        .executionId(task.getLastExecutionId())
                        .taskId(task.getTaskId())
                        .previousNodeId(task.getTargetNodeId())
                        .previousWorkerId(targetPrincipalId)
                        .status(OrphanHandoffExport.Status.PENDING_TAKEOVER)
                        .exportedAtEpochMs(nowEpochMs)
                        .requiredTags(HarnessSupport.copyList(task.getRequiredTags()))
                        .build());
            }
        }
        return Collections.unmodifiableList(exports);
    }

    static boolean isPrivateScopeOrMetadata(String scopeKey, Map<String, Object> metadata) {
        String normScope = HarnessSupport.trimToNull(scopeKey);
        if (normScope != null) {
            String lower = normScope.toLowerCase(Locale.ROOT);
            if (lower.startsWith("private:") || lower.startsWith("personal:") || lower.startsWith("local-private:")) {
                return true;
            }
        }
        if (metadata != null && !metadata.isEmpty()) {
            Object visibility = metadata.get("visibility");
            if (visibility != null && "PRIVATE".equalsIgnoreCase(String.valueOf(visibility).trim())) {
                return true;
            }
            Object privFlag = metadata.get("privateSession");
            if (privFlag instanceof Boolean && ((Boolean) privFlag).booleanValue()) {
                return true;
            }
            if (privFlag != null && "true".equalsIgnoreCase(String.valueOf(privFlag).trim())) {
                return true;
            }
            Object sessionScope = metadata.get("sessionScope");
            if (sessionScope != null && "PRIVATE".equalsIgnoreCase(String.valueOf(sessionScope).trim())) {
                return true;
            }
        }
        return false;
    }

    private static boolean belongsToProject(TaskRecord task, String projectId) {
        if (projectId.equals(HarnessSupport.trimToNull(task.getScopeKey()))
                || projectId.equals(HarnessSupport.trimToNull(task.getWorkId()))) {
            return true;
        }
        Map<String, Object> meta = task.getMetadata();
        if (meta != null) {
            Object p1 = meta.get("projectId");
            if (p1 != null && projectId.equals(String.valueOf(p1).trim())) {
                return true;
            }
            Object p2 = meta.get("project_id");
            if (p2 != null && projectId.equals(String.valueOf(p2).trim())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTaskOwnedBy(TaskRecord task, String principalId, Set<String> deviceSet) {
        if (matchesPrincipalOrDevices(task.getCreatedBy(), principalId, deviceSet)
                || matchesPrincipalOrDevices(task.getAssignedAgentId(), principalId, deviceSet)
                || matchesPrincipalOrDevices(task.getTargetNodeId(), principalId, deviceSet)) {
            return true;
        }
        Map<String, Object> meta = task.getMetadata();
        if (meta != null) {
            for (String key : new String[]{"ownerPrincipalId", "assigneePrincipalId", "principalId"}) {
                Object val = meta.get(key);
                if (val != null && matchesPrincipalOrDevices(String.valueOf(val), principalId, deviceSet)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isActiveTask(TaskStatus status) {
        return status == TaskStatus.PLANNED
                || status == TaskStatus.ACTIVE
                || status == TaskStatus.WAITING
                || status == TaskStatus.BLOCKED
                || status == TaskStatus.IN_REVIEW;
    }

    private static boolean isActiveExecution(ExecutionStatus status) {
        return status == ExecutionStatus.READY
                || status == ExecutionStatus.RUNNING
                || status == ExecutionStatus.WAITING
                || status == ExecutionStatus.UNKNOWN;
    }

    private static boolean matchesPrincipalOrDevices(String candidate, String principalId, Set<String> deviceSet) {
        String trimmed = HarnessSupport.trimToNull(candidate);
        if (trimmed == null) {
            return false;
        }
        String canonical = stripPrefix(trimmed).toLowerCase(Locale.ROOT);
        String canonicalPrincipal = stripPrefix(principalId).toLowerCase(Locale.ROOT);
        if (canonical.equals(canonicalPrincipal) || trimmed.equalsIgnoreCase(principalId)) {
            return true;
        }
        return deviceSet.contains(canonical) || deviceSet.contains(trimmed.toLowerCase(Locale.ROOT));
    }

    private static String stripPrefix(String raw) {
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String prefix : ACTOR_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return trimmed;
    }

    private static String firstNonBlank(String a, String b) {
        String t = HarnessSupport.trimToNull(a);
        return t != null ? t : HarnessSupport.trimToNull(b);
    }
}
