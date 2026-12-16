package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.AgendaItem;
import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.SupervisoryAgenda;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapAdvisory;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.ProjectDeviceBindingRecord;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberRecord;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberService;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberStatus;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Enforces project-level ledger visibility and event filtering whenever a
 * {@link ProjectMemberStore} is wired onto {@link JdbcRbacAuthorizer}, while preserving
 * tenant-level behavior unchanged for standalone/single-owner deployments.
 */
final class HarnessProjectScopeGuard {

    private static final int MAX_FILTERED_PAGE_SCANS = 20;

    private HarnessProjectScopeGuard() {
    }

    static String normalizeProjectId(String rawScope) {
        return ProjectMemberService.normalizeProjectId(rawScope);
    }

    static boolean isProjectEnforcementActive(HarnessAuthorizer authorizer) {
        JdbcRbacAuthorizer rbac = KernelGovernanceGuard.unwrap(authorizer, JdbcRbacAuthorizer.class);
        return rbac != null && rbac.getProjectMemberStore() != null;
    }

    static VisibilityScope resolveVisibility(HarnessAuthorizer authorizer,
                                             String targetTenantId,
                                             AuthPrincipal principal) {
        JdbcRbacAuthorizer rbac = KernelGovernanceGuard.unwrap(authorizer, JdbcRbacAuthorizer.class);
        if (rbac == null || rbac.getProjectMemberStore() == null || principal == null) {
            return VisibilityScope.unrestrictedAll();
        }
        ProjectMemberStore memberStore = rbac.getProjectMemberStore();
        String normTenant = TenantContext.normalizeTenantId(targetTenantId);
        if (principal.isWorkerNode()) {
            Set<String> allowed = new LinkedHashSet<String>();
            String nodeId = HarnessCenterSupport.trimToNull(principal.getNodeId());
            if (nodeId != null) {
                for (ProjectDeviceBindingRecord binding : memberStore.listDeviceBindingsForNode(normTenant, nodeId)) {
                    if (binding == null || binding.isBlocked()) {
                        continue;
                    }
                    ProjectMemberRecord owner = memberStore.findMember(
                            normTenant, binding.getProjectId(), binding.getOwnerPrincipalId());
                    if (owner != null && owner.getStatus() == ProjectMemberStatus.ACTIVE) {
                        String pid = normalizeProjectId(binding.getProjectId());
                        if (pid != null) {
                            allowed.add(pid);
                        }
                    }
                }
            }
            return new VisibilityScope(false, allowed, Collections.<String>emptySet());
        }

        Set<String> allowed = new LinkedHashSet<String>();
        Set<String> revoked = new LinkedHashSet<String>();
        for (ProjectMemberRecord rec : memberStore.listMembershipsForPrincipal(normTenant, principal.getPrincipalId())) {
            if (rec == null) {
                continue;
            }
            String pid = normalizeProjectId(rec.getProjectId());
            if (pid == null) {
                continue;
            }
            if (rec.getStatus() == ProjectMemberStatus.ACTIVE) {
                allowed.add(pid);
            } else if (rec.getStatus() == ProjectMemberStatus.REVOKED) {
                revoked.add(pid);
            }
        }
        boolean admin = rbac.isTenantAdmin(normTenant, principal);
        return new VisibilityScope(admin, allowed, revoked);
    }

    static String resolveWorkProjectId(HarnessCommandGateway gateway, String workId) {
        String id = HarnessCenterSupport.trimToNull(workId);
        if (gateway == null || id == null) {
            return null;
        }
        WorkRecord work = gateway.getWork(id);
        return work == null ? null : normalizeProjectId(work.getScopeKey());
    }

    static String resolveTaskProjectId(HarnessCommandGateway gateway, String taskId) {
        String id = HarnessCenterSupport.trimToNull(taskId);
        if (gateway == null || id == null) {
            return null;
        }
        TaskRecord task = gateway.getTask(id);
        return task == null ? null : normalizeProjectId(task.getScopeKey());
    }

    static String resolveExecutionProjectId(HarnessCommandGateway gateway, String executionId) {
        String id = HarnessCenterSupport.trimToNull(executionId);
        if (gateway == null || id == null) {
            return null;
        }
        ExecutionRecord exec = gateway.getExecution(id);
        if (exec == null) {
            return null;
        }
        String direct = normalizeProjectId(exec.getScopeKey());
        return direct != null ? direct : resolveTaskProjectId(gateway, exec.getTaskId());
    }

    static String resolveEscalationProjectId(HarnessCommandGateway gateway, String escalationId) {
        String id = HarnessCenterSupport.trimToNull(escalationId);
        if (gateway == null || id == null) {
            return null;
        }
        EscalationRecord esc = gateway.getEscalation(id);
        if (esc == null) {
            return null;
        }
        String direct = normalizeProjectId(esc.getScopeKey());
        if (direct != null) {
            return direct;
        }
        String fromTask = resolveTaskProjectId(gateway, esc.getTaskId());
        return fromTask != null ? fromTask : resolveExecutionProjectId(gateway, esc.getExecutionId());
    }

    static String resolveSubmissionProjectId(HarnessCommandGateway gateway, SubmissionRecord submission) {
        if (gateway == null || submission == null) {
            return null;
        }
        return resolveTaskProjectId(gateway, submission.getTaskId());
    }

    static String resolveEventProjectId(HarnessCommandGateway gateway,
                                        String tenantId,
                                        HarnessEventRecord event) {
        if (event == null) {
            return null;
        }
        Map<String, Object> payload = event.getPayload();
        if (payload != null && !payload.isEmpty()) {
            String direct = normalizeProjectId(HarnessCenterSupport.firstNonBlank(
                    HarnessCenterSupport.asString(payload.get("projectId")),
                    HarnessCenterSupport.firstNonBlank(
                            HarnessCenterSupport.asString(payload.get("scopeKey")),
                            HarnessCenterSupport.asString(payload.get("scope")))));
            if (direct != null) {
                return direct;
            }
        }
        if (gateway == null || event.getEntityId() == null) {
            return null;
        }
        String entityType = HarnessCenterSupport.trimToNull(event.getEntityType());
        if (entityType == null) {
            return null;
        }
        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            if ("WORK".equalsIgnoreCase(entityType)) {
                return resolveWorkProjectId(gateway, event.getEntityId());
            }
            if ("TASK".equalsIgnoreCase(entityType)) {
                return resolveTaskProjectId(gateway, event.getEntityId());
            }
            if ("EXECUTION".equalsIgnoreCase(entityType)) {
                return resolveExecutionProjectId(gateway, event.getEntityId());
            }
            if ("SUBMISSION".equalsIgnoreCase(entityType)) {
                return resolveSubmissionProjectId(gateway, gateway.getSubmission(event.getEntityId()));
            }
            if ("ESCALATION".equalsIgnoreCase(entityType)) {
                return resolveEscalationProjectId(gateway, event.getEntityId());
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    static Predicate<HarnessEventRecord> buildEventFilter(final HarnessAuthorizer authorizer,
                                                          final HarnessCommandGateway gateway,
                                                          final String targetTenantId,
                                                          final AuthPrincipal principal,
                                                          final String requestedProjectId) {
        final String normRequested = normalizeProjectId(requestedProjectId);
        if (normRequested == null && !isProjectEnforcementActive(authorizer)) {
            return null;
        }
        return new Predicate<HarnessEventRecord>() {
            @Override
            public boolean test(HarnessEventRecord event) {
                if (event == null) {
                    return false;
                }
                VisibilityScope visibility = resolveVisibility(authorizer, targetTenantId, principal);
                String eventProjectId = resolveEventProjectId(gateway, targetTenantId, event);
                if (normRequested != null) {
                    return normRequested.equals(eventProjectId) && visibility.canAccessProject(normRequested);
                }
                if (!visibility.needsFiltering()) {
                    return true;
                }
                return eventProjectId != null && visibility.canAccessProject(eventProjectId);
            }
        };
    }

    static List<HarnessEventRecord> filterEvents(List<HarnessEventRecord> events,
                                                 Predicate<HarnessEventRecord> filter) {
        if (events == null || events.isEmpty() || filter == null) {
            return events == null ? Collections.<HarnessEventRecord>emptyList() : events;
        }
        List<HarnessEventRecord> out = new ArrayList<HarnessEventRecord>(events.size());
        for (HarnessEventRecord event : events) {
            if (filter.test(event)) {
                out.add(event);
            }
        }
        return out;
    }

    static <T> CursorPage<T> fetchFilteredPage(String initialCursor,
                                               int pageLimit,
                                               VisibilityScope visibility,
                                               Function<T, String> scopeExtractor,
                                               Function<String, CursorPage<T>> pageFetcher) {
        if (!visibility.needsFiltering()) {
            return pageFetcher.apply(initialCursor);
        }
        List<T> collected = new ArrayList<T>(pageLimit);
        String cursor = initialCursor;
        String nextCursor = null;
        boolean hasMore = false;
        for (int scan = 0; scan < MAX_FILTERED_PAGE_SCANS; scan++) {
            CursorPage<T> page = pageFetcher.apply(cursor);
            if (page == null) {
                hasMore = false;
                nextCursor = null;
                break;
            }
            if (page.getItems() != null) {
                for (T item : page.getItems()) {
                    if (item != null && visibility.canAccessProject(scopeExtractor.apply(item))) {
                        collected.add(item);
                    }
                }
            }
            nextCursor = page.getNextCursor();
            hasMore = page.isHasMore() && nextCursor != null;
            if (collected.size() >= pageLimit || !hasMore) {
                break;
            }
            cursor = nextCursor;
        }
        return new CursorPage<T>(collected, hasMore ? nextCursor : null, hasMore, -1L);
    }

    static SupervisoryAgenda filterAgenda(SupervisoryAgenda agenda,
                                          VisibilityScope visibility,
                                          HarnessCommandGateway gateway) {
        if (agenda == null || !visibility.needsFiltering()) {
            return agenda;
        }
        List<AgendaItem> awaiting = filterAgendaItems(agenda.getAwaitingRuling(), visibility, gateway);
        List<AgendaItem> answered = filterAgendaItems(agenda.getAnsweredPendingFollowUp(), visibility, gateway);
        List<SurfaceOverlapAdvisory> overlaps = new ArrayList<SurfaceOverlapAdvisory>();
        if (agenda.getSurfaceOverlaps() != null) {
            for (SurfaceOverlapAdvisory ov : agenda.getSurfaceOverlaps()) {
                if (ov == null) {
                    continue;
                }
                String srcPid = resolveTaskProjectId(gateway, ov.getTaskId());
                String dstPid = resolveTaskProjectId(gateway, ov.getTargetTaskId());
                boolean srcOk = srcPid == null || visibility.canAccessProject(srcPid);
                boolean dstOk = dstPid == null || visibility.canAccessProject(dstPid);
                if (srcOk && dstOk && (srcPid != null || dstPid != null)) {
                    overlaps.add(ov);
                }
            }
        }
        return agenda.toBuilder()
                .awaitingRuling(awaiting)
                .answeredPendingFollowUp(answered)
                .surfaceOverlaps(overlaps)
                .build();
    }

    private static List<AgendaItem> filterAgendaItems(List<AgendaItem> items,
                                                      VisibilityScope visibility,
                                                      HarnessCommandGateway gateway) {
        List<AgendaItem> out = new ArrayList<AgendaItem>();
        if (items == null) {
            return out;
        }
        for (AgendaItem item : items) {
            if (item == null) {
                continue;
            }
            String pid = normalizeProjectId(item.getScopeKey());
            if (pid == null) {
                pid = resolveTaskProjectId(gateway, item.getTaskId());
            }
            if (pid == null) {
                pid = resolveExecutionProjectId(gateway, item.getExecutionId());
            }
            if (visibility.canAccessProject(pid)) {
                out.add(item);
            }
        }
        return out;
    }

    static final class VisibilityScope {
        private static final VisibilityScope UNRESTRICTED_ALL =
                new VisibilityScope(true, Collections.<String>emptySet(), Collections.<String>emptySet());

        private final boolean unrestricted;
        private final Set<String> allowedProjectIds;
        private final Set<String> revokedProjectIds;

        VisibilityScope(boolean unrestricted, Set<String> allowedProjectIds, Set<String> revokedProjectIds) {
            this.unrestricted = unrestricted;
            this.allowedProjectIds = allowedProjectIds == null
                    ? Collections.<String>emptySet()
                    : Collections.unmodifiableSet(new LinkedHashSet<String>(allowedProjectIds));
            this.revokedProjectIds = revokedProjectIds == null
                    ? Collections.<String>emptySet()
                    : Collections.unmodifiableSet(new LinkedHashSet<String>(revokedProjectIds));
        }

        static VisibilityScope unrestrictedAll() {
            return UNRESTRICTED_ALL;
        }

        boolean needsFiltering() {
            return !unrestricted || !revokedProjectIds.isEmpty();
        }

        boolean canAccessProject(String rawScope) {
            String pid = normalizeProjectId(rawScope);
            if (pid == null) {
                return unrestricted;
            }
            if (revokedProjectIds.contains(pid)) {
                return false;
            }
            if (unrestricted) {
                return true;
            }
            return allowedProjectIds.contains(pid);
        }
    }
}
