package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.WorkRecord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Package-private directory query helper building authorized {@link ProjectBindingSpec} views
 * for {@link ProjectMemberService}.
 */
final class ProjectDirectoryQuerySupport {

    private ProjectDirectoryQuerySupport() {
    }

    static List<ProjectBindingSpec> listAuthorizedProjects(ProjectMemberStore store,
                                                           HarnessCommandGateway gateway,
                                                           String defaultCenterId,
                                                           long nowEpochMs,
                                                           AuthPrincipal caller,
                                                           boolean tenantAdmin) {
        String tenantId = caller.getTenantId();
        List<ProjectBindingSpec> result = new ArrayList<ProjectBindingSpec>();
        if (caller.isWorkerNode()) {
            String nodeId = HarnessSupport.trimToNull(caller.getNodeId());
            if (nodeId == null) {
                return Collections.emptyList();
            }
            for (ProjectDeviceBindingRecord binding : store.listDeviceBindingsForNode(tenantId, nodeId)) {
                if (binding == null || binding.isBlocked()) {
                    continue;
                }
                ProjectMemberRecord owner = store.findMember(tenantId, binding.getProjectId(), binding.getOwnerPrincipalId());
                if (owner != null && owner.getStatus() == ProjectMemberStatus.ACTIVE) {
                    result.add(buildBindingSpec(store, defaultCenterId, nowEpochMs, tenantId,
                            binding.getProjectId(), caller, owner));
                }
            }
            return Collections.unmodifiableList(result);
        }

        Map<String, ProjectMemberRecord> byProject = new LinkedHashMap<String, ProjectMemberRecord>();
        for (ProjectMemberRecord rec : store.listMembershipsForPrincipal(tenantId, caller.getPrincipalId())) {
            if (rec != null && rec.getProjectId() != null) {
                byProject.put(rec.getProjectId(), rec);
            }
        }
        Set<String> visibleIds = new TreeSet<String>();
        if (tenantAdmin) {
            visibleIds.addAll(store.listProjectIds(tenantId));
            collectLedgerScopeProjectIds(gateway, tenantId, visibleIds);
            for (Map.Entry<String, ProjectMemberRecord> entry : byProject.entrySet()) {
                if (entry.getValue().getStatus() == ProjectMemberStatus.REVOKED) {
                    visibleIds.remove(entry.getKey());
                }
            }
        } else {
            for (ProjectMemberRecord rec : byProject.values()) {
                if (rec.getStatus() == ProjectMemberStatus.ACTIVE) {
                    visibleIds.add(rec.getProjectId());
                }
            }
        }
        for (String projectId : visibleIds) {
            result.add(buildBindingSpec(store, defaultCenterId, nowEpochMs, tenantId,
                    projectId, caller, byProject.get(projectId)));
        }
        return Collections.unmodifiableList(result);
    }

    static ProjectBindingSpec buildBindingSpec(ProjectMemberStore store,
                                               String defaultCenterId,
                                               long nowEpochMs,
                                               String tenantId,
                                               String projectId,
                                               AuthPrincipal caller,
                                               ProjectMemberRecord resolvedMember) {
        ProjectBindingSpec stored = store.findBindingSpec(tenantId, projectId);
        String effectivePrincipal = resolvedMember != null ? resolvedMember.getPrincipalId() : caller.getPrincipalId();
        List<String> activeDevices = new ArrayList<String>();
        for (ProjectDeviceBindingRecord binding : store.listDeviceBindingsForPrincipal(tenantId, projectId, effectivePrincipal)) {
            if (!binding.isBlocked()) {
                activeDevices.add(binding.getNodeId());
            }
        }
        return ProjectBindingSpec.builder()
                .centerId(stored != null && HarnessSupport.trimToNull(stored.getCenterId()) != null
                        ? stored.getCenterId() : defaultCenterId)
                .tenantId(tenantId)
                .projectId(projectId)
                .allowedRepoRemotes(stored == null
                        ? new ArrayList<String>() : HarnessSupport.copyList(stored.getAllowedRepoRemotes()))
                .repoFingerprint(stored == null ? null : stored.getRepoFingerprint())
                .memberStatus(resolvedMember == null ? ProjectMemberStatus.ACTIVE : resolvedMember.getStatus())
                .memberRole(resolvedMember == null ? ProjectMemberRole.ADMIN : resolvedMember.getRole())
                .approvalRequired(stored != null && stored.isApprovalRequired())
                .deviceBound(!activeDevices.isEmpty())
                .boundDeviceIds(activeDevices)
                .privateSessionsIsolated(true)
                .updatedAtEpochMs(stored == null ? nowEpochMs : stored.getUpdatedAtEpochMs())
                .build();
    }

    private static void collectLedgerScopeProjectIds(HarnessCommandGateway gateway,
                                                     String tenantId,
                                                     Set<String> target) {
        if (gateway == null) {
            return;
        }
        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            String cursor = null;
            for (int pageIdx = 0; pageIdx < 10; pageIdx++) {
                CursorPage<WorkRecord> page = gateway.listWorksPage(null, null, cursor, 200);
                if (page == null || page.getItems() == null) {
                    break;
                }
                for (WorkRecord work : page.getItems()) {
                    if (work != null && !ProjectMemberService.isPrivateScopeOrMetadata(work.getScopeKey(), work.getMetadata())) {
                        String pid = ProjectMemberService.normalizeProjectId(work.getScopeKey());
                        if (pid != null && !"default".equalsIgnoreCase(pid) && !"global".equalsIgnoreCase(pid)) {
                            target.add(pid);
                        }
                    }
                }
                if (!page.isHasMore() || page.getNextCursor() == null) {
                    break;
                }
                cursor = page.getNextCursor();
            }
            for (TaskRecord task : gateway.listTasks()) {
                if (task != null && !ProjectMemberService.isPrivateScopeOrMetadata(task.getScopeKey(), task.getMetadata())) {
                    String pid = ProjectMemberService.normalizeProjectId(task.getScopeKey());
                    if (pid != null && !"default".equalsIgnoreCase(pid) && !"global".equalsIgnoreCase(pid)) {
                        target.add(pid);
                    }
                }
            }
        }
    }
}
