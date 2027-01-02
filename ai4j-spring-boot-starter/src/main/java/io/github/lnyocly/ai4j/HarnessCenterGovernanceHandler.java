package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessBudgetPolicy;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessArchiveQuerySupport;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.SupervisoryAgenda;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapAdvisory;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapReport;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import io.github.lnyocly.ai4j.harness.WorkStatus;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthorizationRequest;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Handles cursor-paginated ledger reads, governance mutations, and tenant-isolated SSE streaming
 * on behalf of {@link HarnessCenterController}.
 */
final class HarnessCenterGovernanceHandler {

    private final HarnessCenterSupport support;
    private final HarnessArtifactReviewService artifactReviewService;

    HarnessCenterGovernanceHandler(HarnessCenterSupport support) {
        this.support = support;
        this.artifactReviewService = new HarnessArtifactReviewService(support, null);
    }

    CursorPage<WorkRecord> listWorks(String authorization,
                                     String tenantHeader,
                                     String tenantParam,
                                     final String scope,
                                     String status,
                                     final String cursor,
                                     Integer limit,
                                     final boolean includeArchived) {
        final WorkStatus parsedStatus = HarnessCenterSupport.parseEnum(WorkStatus.class, status, "work status");
        final int pageLimit = support.clampLimit(limit);
        final String trimmedScope = HarnessCenterSupport.trimToNull(scope);
        final String scopedProjectId = HarnessProjectScopeGuard.normalizeProjectId(trimmedScope);
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "work", null, null, null, scopedProjectId,
                new HarnessCenterSupport.AuthenticatedSupplier<CursorPage<WorkRecord>>() {
                    @Override
                    public CursorPage<WorkRecord> execute(AuthPrincipal principal) {
                        final JdbcHarnessStore jdbcStore = includeArchived ? support.jdbcStoreOrNull() : null;
                        Function<String, CursorPage<WorkRecord>> fetcher = new Function<String, CursorPage<WorkRecord>>() {
                            @Override
                            public CursorPage<WorkRecord> apply(String cur) {
                                if (jdbcStore != null) {
                                    return JdbcHarnessArchiveQuerySupport.listWorksPage(
                                            jdbcStore, trimmedScope, parsedStatus, cur, pageLimit, true);
                                }
                                return support.gateway.listWorksPage(trimmedScope, parsedStatus, cur, pageLimit);
                            }
                        };
                        if (scopedProjectId != null) {
                            return fetcher.apply(HarnessCenterSupport.trimToNull(cursor));
                        }
                        HarnessProjectScopeGuard.VisibilityScope visibility =
                                HarnessProjectScopeGuard.resolveVisibility(support.authorizer, principal.getTenantId(), principal);
                        return HarnessProjectScopeGuard.fetchFilteredPage(
                                HarnessCenterSupport.trimToNull(cursor), pageLimit, visibility,
                                new Function<WorkRecord, String>() {
                                    @Override
                                    public String apply(WorkRecord item) {
                                        return item.getScopeKey();
                                    }
                                },
                                fetcher);
                    }
                });
    }

    CursorPage<TaskRecord> listTasks(String authorization,
                                     String tenantHeader,
                                     String tenantParam,
                                     final String scope,
                                     String status,
                                     final String cursor,
                                     Integer limit,
                                     final boolean includeArchived) {
        final TaskStatus parsedStatus = HarnessCenterSupport.parseEnum(TaskStatus.class, status, "task status");
        final int pageLimit = support.clampLimit(limit);
        final String trimmedScope = HarnessCenterSupport.trimToNull(scope);
        final String scopedProjectId = HarnessProjectScopeGuard.normalizeProjectId(trimmedScope);
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "task", null, null, null, scopedProjectId,
                new HarnessCenterSupport.AuthenticatedSupplier<CursorPage<TaskRecord>>() {
                    @Override
                    public CursorPage<TaskRecord> execute(AuthPrincipal principal) {
                        final JdbcHarnessStore jdbcStore = includeArchived ? support.jdbcStoreOrNull() : null;
                        Function<String, CursorPage<TaskRecord>> fetcher = new Function<String, CursorPage<TaskRecord>>() {
                            @Override
                            public CursorPage<TaskRecord> apply(String cur) {
                                if (jdbcStore != null) {
                                    return JdbcHarnessArchiveQuerySupport.listTasksPage(
                                            jdbcStore, trimmedScope, parsedStatus, cur, pageLimit, true);
                                }
                                return support.gateway.listTasksPage(trimmedScope, parsedStatus, cur, pageLimit);
                            }
                        };
                        if (scopedProjectId != null) {
                            return fetcher.apply(HarnessCenterSupport.trimToNull(cursor));
                        }
                        HarnessProjectScopeGuard.VisibilityScope visibility =
                                HarnessProjectScopeGuard.resolveVisibility(support.authorizer, principal.getTenantId(), principal);
                        return HarnessProjectScopeGuard.fetchFilteredPage(
                                HarnessCenterSupport.trimToNull(cursor), pageLimit, visibility,
                                new Function<TaskRecord, String>() {
                                    @Override
                                    public String apply(TaskRecord item) {
                                        return item.getScopeKey();
                                    }
                                },
                                fetcher);
                    }
                });
    }

    CursorPage<ExecutionRecord> listExecutions(String authorization,
                                               String tenantHeader,
                                               String tenantParam,
                                               final String scope,
                                               String status,
                                               final String cursor,
                                               Integer limit,
                                               final boolean includeArchived) {
        final ExecutionStatus parsedStatus = HarnessCenterSupport.parseEnum(
                ExecutionStatus.class, status, "execution status");
        final int pageLimit = support.clampLimit(limit);
        final String trimmedScope = HarnessCenterSupport.trimToNull(scope);
        final String scopedProjectId = HarnessProjectScopeGuard.normalizeProjectId(trimmedScope);
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "execution", null, null, null, scopedProjectId,
                new HarnessCenterSupport.AuthenticatedSupplier<CursorPage<ExecutionRecord>>() {
                    @Override
                    public CursorPage<ExecutionRecord> execute(AuthPrincipal principal) {
                        final JdbcHarnessStore jdbcStore = includeArchived ? support.jdbcStoreOrNull() : null;
                        Function<String, CursorPage<ExecutionRecord>> fetcher = new Function<String, CursorPage<ExecutionRecord>>() {
                            @Override
                            public CursorPage<ExecutionRecord> apply(String cur) {
                                if (jdbcStore != null) {
                                    return JdbcHarnessArchiveQuerySupport.listExecutionsPage(
                                            jdbcStore, trimmedScope, parsedStatus, cur, pageLimit, true);
                                }
                                return support.gateway.listExecutionsPage(trimmedScope, parsedStatus, cur, pageLimit);
                            }
                        };
                        if (scopedProjectId != null) {
                            return fetcher.apply(HarnessCenterSupport.trimToNull(cursor));
                        }
                        HarnessProjectScopeGuard.VisibilityScope visibility =
                                HarnessProjectScopeGuard.resolveVisibility(support.authorizer, principal.getTenantId(), principal);
                        return HarnessProjectScopeGuard.fetchFilteredPage(
                                HarnessCenterSupport.trimToNull(cursor), pageLimit, visibility,
                                new Function<ExecutionRecord, String>() {
                                    @Override
                                    public String apply(ExecutionRecord item) {
                                        String direct = item.getScopeKey();
                                        return HarnessCenterSupport.trimToNull(direct) != null
                                                ? direct
                                                : HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, item.getTaskId());
                                    }
                                },
                                fetcher);
                    }
                });
    }

    SupervisoryAgenda agenda(String authorization,
                             String tenantHeader,
                             String tenantParam,
                             final String scope,
                             final String actorId) {
        final String trimmedScope = HarnessCenterSupport.trimToNull(scope);
        final String scopedProjectId = HarnessProjectScopeGuard.normalizeProjectId(trimmedScope);
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "agenda", null, null, null, scopedProjectId,
                new HarnessCenterSupport.AuthenticatedSupplier<SupervisoryAgenda>() {
                    @Override
                    public SupervisoryAgenda execute(AuthPrincipal principal) {
                        String effectiveActorId = HarnessCenterSupport.firstNonBlank(actorId, principal.getPrincipalId());
                        SupervisoryAgenda raw = support.gateway.projectAgenda(effectiveActorId, trimmedScope);
                        if (scopedProjectId != null) {
                            return raw;
                        }
                        HarnessProjectScopeGuard.VisibilityScope visibility =
                                HarnessProjectScopeGuard.resolveVisibility(support.authorizer, principal.getTenantId(), principal);
                        return HarnessProjectScopeGuard.filterAgenda(raw, visibility, support.gateway);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> createWork(String authorization,
                                                   String idemHeader,
                                                   String tenantHeader,
                                                   final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("work payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String workProjectId = HarnessProjectScopeGuard.normalizeProjectId(HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("scopeKey")),
                HarnessCenterSupport.asString(body.get("projectId"))));
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_WORK, "work",
                HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("workId"))),
                null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return workProjectId;
                    }
                },
                "works:create", idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        HarnessBudgetPolicy policy = HarnessCenterSupport.parseBudgetPolicy(body.get("budgetPolicy"));
                        WorkRecord work = support.gateway.createWork(
                                HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("workId"))),
                                HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scopeKey"))),
                                HarnessCenterSupport.asString(body.get("title")),
                                HarnessCenterSupport.asString(body.get("goal")),
                                policy,
                                HarnessCenterSupport.asObjectMap(body.get("metadata")),
                                principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("work", work);
                        return new HarnessCenterSupport.MutationResult(work.getWorkId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> createTask(String authorization,
                                                   String idemHeader,
                                                   String tenantHeader,
                                                   final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("task payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_TASK, "task",
                HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("taskId"))),
                null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        String direct = HarnessProjectScopeGuard.normalizeProjectId(HarnessCenterSupport.firstNonBlank(
                                HarnessCenterSupport.asString(body.get("scopeKey")),
                                HarnessCenterSupport.asString(body.get("projectId"))));
                        if (direct != null) {
                            return direct;
                        }
                        return HarnessProjectScopeGuard.resolveWorkProjectId(
                                support.gateway, HarnessCenterSupport.asString(body.get("workId")));
                    }
                },
                "tasks:create", idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        HarnessTaskSpec spec = HarnessTaskSpec.builder()
                                .taskId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("taskId"))))
                                .scopeKey(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scopeKey"))))
                                .title(HarnessCenterSupport.asString(body.get("title")))
                                .goal(HarnessCenterSupport.asString(body.get("goal")))
                                .plan(HarnessCenterSupport.asString(body.get("plan")))
                                .parentTaskId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("parentTaskId"))))
                                .workId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("workId"))))
                                .verticalKind(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("verticalKind"))))
                                .targetNodeId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("targetNodeId"))))
                                .requiredTags(HarnessCenterSupport.asStringList(body.get("requiredTags")))
                                .assignedAgentId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("assignedAgentId"))))
                                .priority(HarnessCenterSupport.asInt(body.get("priority"), 0))
                                .budgetPolicy(HarnessCenterSupport.parseBudgetPolicy(body.get("budgetPolicy")))
                                .idempotencyKey(idempotencyKey)
                                .tags(HarnessCenterSupport.asStringList(body.get("tags")))
                                .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                                .build();
                        SurfaceOverlapReport preview = support.gateway.previewCreateTaskOverlaps(
                                spec.getScopeKey(), spec.getTitle(), spec.getGoal(), spec.getPlan(), spec.getParentTaskId());
                        TaskRecord task = support.gateway.createTask(spec, principal.toHarnessActor());
                        List<SurfaceOverlapAdvisory> hits = new ArrayList<SurfaceOverlapAdvisory>();
                        for (SurfaceOverlapAdvisory ov : preview.getOverlaps()) {
                            if (ov != null && !task.getTaskId().equals(ov.getTargetTaskId())) {
                                hits.add(ov);
                            }
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("task", task);
                        out.put("overlappingTasks", hits);
                        out.put("overlapsTruncated", Boolean.valueOf(preview.isTruncated()));
                        return new HarnessCenterSupport.MutationResult(task.getTaskId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> createExecution(String authorization,
                                                        String idemHeader,
                                                        String tenantHeader,
                                                        final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("execution payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_TASK, "execution",
                HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("executionId"))),
                null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        String direct = HarnessProjectScopeGuard.normalizeProjectId(HarnessCenterSupport.firstNonBlank(
                                HarnessCenterSupport.asString(body.get("scopeKey")),
                                HarnessCenterSupport.asString(body.get("projectId"))));
                        if (direct != null) {
                            return direct;
                        }
                        return HarnessProjectScopeGuard.resolveTaskProjectId(
                                support.gateway, HarnessCenterSupport.asString(body.get("taskId")));
                    }
                },
                "executions:create", idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        HarnessExecutionSpec spec = HarnessExecutionSpec.builder()
                                .executionId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("executionId"))))
                                .parentExecutionId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("parentExecutionId"))))
                                .taskId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("taskId"))))
                                .scopeKey(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scopeKey"))))
                                .sessionId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("sessionId"))))
                                .runId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("runId"))))
                                .inputSummary(HarnessCenterSupport.asString(body.get("inputSummary")))
                                .idempotencyKey(idempotencyKey)
                                .targetNodeId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("targetNodeId"))))
                                .requiredTags(HarnessCenterSupport.asStringList(body.get("requiredTags")))
                                .targetModel(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("targetModel"))))
                                .priority(HarnessCenterSupport.asInt(body.get("priority"), 0))
                                .build();
                        ExecutionRecord execution = support.gateway.createExecution(spec, principal.toHarnessActor());
                        support.publishWakeSafely(principal.getTenantId(), execution.getExecutionId(),
                                execution.getScopeKey(), execution.getTargetNodeId(), "execution.created");
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("execution", execution);
                        return new HarnessCenterSupport.MutationResult(execution.getExecutionId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> updateTask(String authorization,
                                                       String idemHeader,
                                                       String tenantHeader,
                                                       final String taskId,
                                                       Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("task update payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        if (body.get("metadata") != null && !(body.get("metadata") instanceof Map)) {
            throw new HarnessValidationException("metadata must be an object");
        }
        if (body.get("title") == null && body.get("goal") == null && body.get("plan") == null && body.get("metadata") == null) {
            throw new HarnessValidationException("task update requires title, goal, plan or metadata");
        }
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.UPDATE_TASK, "task", taskId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                "tasks:update:" + taskId, idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        TaskRecord task = support.gateway.updateTask(
                                taskId, HarnessCenterSupport.asString(body.get("title")),
                                HarnessCenterSupport.asString(body.get("goal")),
                                HarnessCenterSupport.asString(body.get("plan")),
                                body.get("metadata") == null ? null : HarnessCenterSupport.asObjectMap(body.get("metadata")),
                                principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("task", task);
                        return new HarnessCenterSupport.MutationResult(task.getTaskId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> transitionTask(String authorization,
                                                       String idemHeader,
                                                       String tenantHeader,
                                                       final String taskId,
                                                       Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("task transition payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String rawStatus = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("targetStatus")),
                HarnessCenterSupport.asString(body.get("status")));
        final TaskStatus targetStatus = HarnessCenterSupport.parseEnum(TaskStatus.class, rawStatus, "targetStatus");
        if (targetStatus == null) {
            throw new HarnessValidationException("targetStatus is required");
        }
        final String reason = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("reason")));
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.UPDATE_TASK, "task", taskId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                "tasks:transition:" + taskId, idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        TaskRecord task = support.gateway.transitionTask(
                                taskId, targetStatus, reason, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("task", task);
                        return new HarnessCenterSupport.MutationResult(task.getTaskId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> updateTaskBudget(String authorization,
                                                         String idemHeader,
                                                         String tenantHeader,
                                                         final String taskId,
                                                         Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("task budget payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final HarnessBudgetPolicy policy = HarnessCenterSupport.parseBudgetPolicy(
                body.containsKey("policy") ? body.get("policy") : body);
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.UPDATE_TASK, "task", taskId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                "tasks:budget:" + taskId, idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        TaskRecord task = support.gateway.setTaskBudgetPolicy(taskId, policy, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("task", task);
                        return new HarnessCenterSupport.MutationResult(task.getTaskId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> updateWorkBudget(String authorization,
                                                         String idemHeader,
                                                         String tenantHeader,
                                                         final String workId,
                                                         Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("work budget payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final HarnessBudgetPolicy policy = HarnessCenterSupport.parseBudgetPolicy(
                body.containsKey("policy") ? body.get("policy") : body);
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_WORK, "work", workId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveWorkProjectId(support.gateway, workId);
                    }
                },
                "works:budget:" + workId, idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        WorkRecord work = support.gateway.setWorkBudgetPolicy(workId, policy, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("work", work);
                        return new HarnessCenterSupport.MutationResult(work.getWorkId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> steerExecution(String authorization,
                                                       String idemHeader,
                                                       String tenantHeader,
                                                       final String executionId,
                                                       Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("steer payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String expectedTaskId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("expectedTaskId")));
        final long expectedVersion = HarnessCenterSupport.asLong(body.get("expectedVersion"), 0L);
        final String instructions = HarnessCenterSupport.asString(body.get("instructions"));
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.STEER_EXECUTION, "execution", executionId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveExecutionProjectId(support.gateway, executionId);
                    }
                },
                "executions:steer:" + executionId, idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        SteerRecord steer = support.gateway.steer(executionId, expectedTaskId, expectedVersion,
                                instructions, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("steer", steer);
                        return new HarnessCenterSupport.MutationResult(steer.getSteerId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> answerEscalation(String authorization,
                                                         String idemHeader,
                                                         String tenantHeader,
                                                         final String escalationId,
                                                         Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("escalation answer payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String answer = HarnessCenterSupport.asString(body.get("answer"));
        final String selectedOption = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("selectedOption")));
        final String rationale = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("rationale")));
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.RESOLVE_ESCALATION, "escalation", escalationId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveEscalationProjectId(support.gateway, escalationId);
                    }
                },
                "escalations:answer:" + escalationId, idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        EscalationRecord escalation = support.gateway.answerEscalation(
                                escalationId, answer, selectedOption, rationale, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("escalation", escalation);
                        return new HarnessCenterSupport.MutationResult(escalation.getEscalationId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> submitTask(String authorization,
                                                   String idemHeader,
                                                   String tenantHeader,
                                                   final String taskId,
                                                   final Map<String, Object> body) {
        return artifactReviewService.submitTask(authorization, idemHeader, tenantHeader, taskId, body);
    }

    ResponseEntity<Map<String, Object>> recordAcceptance(String authorization, String idemHeader,
            String tenantHeader, String submissionId, Map<String, Object> body) {
        return artifactReviewService.recordAcceptance(authorization, idemHeader, tenantHeader, submissionId, body);
    }

    ResponseEntity<Map<String, Object>> reviewSubmission(String authorization,
                                                         String idemHeader,
                                                         String tenantHeader,
                                                         final String submissionId,
                                                         final Map<String, Object> body) {
        return artifactReviewService.reviewSubmission(authorization, idemHeader, tenantHeader, submissionId, body);
    }

    ResponseEntity<Map<String, Object>> grantReviewConsent(String authorization,
                                                           String idemHeader,
                                                           String tenantHeader,
                                                           final String submissionId,
                                                           final Map<String, Object> body) {
        return artifactReviewService.grantReviewConsent(authorization, idemHeader, tenantHeader, submissionId, body);
    }

    ResponseEntity<Map<String, Object>> completeTask(String authorization,
                                                     String idemHeader,
                                                     String tenantHeader,
                                                     final String taskId,
                                                     Map<String, Object> body) {
        return artifactReviewService.completeTask(authorization, idemHeader, tenantHeader, taskId, body);
    }

    Map<String, Object> issueSseTicket(String authorization,
                                       String tenantHeader,
                                       String tenantParam,
                                       String projectIdParam,
                                       String scopeParam,
                                       Map<String, Object> body) {
        final HarnessCenterSupport.VerifiedAuth verified =
                support.authenticateBearer(HarnessCenterSupport.requireBearerToken(authorization));
        String bodyProject = body == null ? null : HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("projectId")),
                HarnessCenterSupport.asString(body.get("scope")));
        String bodyTenant = body == null ? null : HarnessCenterSupport.asString(body.get("tenantId"));
        String requestedProject = HarnessProjectScopeGuard.normalizeProjectId(HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.firstNonBlank(projectIdParam, scopeParam), bodyProject));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(
                    HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.firstNonBlank(tenantParam, bodyTenant), tenantHeader),
                    verified.principal);
            AuthorizationRequest.Builder authReq = AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.READ_LEDGER)
                    .resourceType("event_stream");
            if (requestedProject != null) {
                authReq.attribute("projectId", requestedProject);
            }
            support.authorizer.check(authReq.build());
            HarnessSseTicketStore.IssuedTicket issued =
                    support.sseTicketStore.issue(verified.principal, targetTenant, requestedProject);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ticket", issued.ticket);
            out.put("expiresAtEpochMs", Long.valueOf(issued.expiresAtEpochMs));
            out.put("ttlSeconds", Long.valueOf(issued.ttlSeconds));
            out.put("tenantId", issued.tenantId);
            if (issued.projectId != null) {
                out.put("projectId", issued.projectId);
            }
            return out;
        }
    }

    SseEmitter streamEvents(String authorization,
                            String lastEventIdHeader,
                            String tenantHeader,
                            String sseTicket,
                            String queryToken,
                            String tenantParam,
                            String projectIdParam,
                            String scopeParam,
                            Long afterSeqParam,
                            Integer limitParam) {
        if (HarnessCenterSupport.trimToNull(queryToken) != null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "long-lived Bearer token in URL query parameter is forbidden; use Authorization header or POST /events/ticket");
        }
        final AuthPrincipal principal;
        String ticketTenant = null;
        String ticketProject = null;
        String trimmedTicket = HarnessCenterSupport.trimToNull(sseTicket);
        String headerBearer = HarnessCenterSupport.extractBearerTokenOrNull(authorization);
        if (trimmedTicket != null) {
            HarnessSseTicketStore.IssuedTicket consumed = support.sseTicketStore.consume(trimmedTicket);
            principal = consumed.principal;
            ticketTenant = consumed.tenantId;
            ticketProject = consumed.projectId;
        } else if (headerBearer != null) {
            principal = support.authenticateBearer(headerBearer).principal;
        } else {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "Authorization Bearer header or short-lived SSE ticket is required for SSE stream");
        }
        try (AuthContext.Scope ignored = AuthContext.open(principal)) {
            String requestedTenant = HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader);
            if (ticketTenant != null && requestedTenant != null && !ticketTenant.equals(requestedTenant)) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_FORBIDDEN,
                        "SSE ticket tenant mismatch");
            }
            String requestedProject = HarnessProjectScopeGuard.normalizeProjectId(
                    HarnessCenterSupport.firstNonBlank(projectIdParam, scopeParam));
            if (ticketProject != null && requestedProject != null && !ticketProject.equals(requestedProject)) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_FORBIDDEN,
                        "SSE ticket project mismatch");
            }
            String effectiveProject = requestedProject != null ? requestedProject : ticketProject;
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(
                    requestedTenant != null ? requestedTenant : ticketTenant, principal);
            AuthorizationRequest.Builder authReq = AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.READ_LEDGER)
                    .resourceType("event_stream");
            if (effectiveProject != null) {
                authReq.attribute("projectId", effectiveProject);
            }
            support.authorizer.check(authReq.build());

            Predicate<HarnessEventRecord> eventFilter = HarnessProjectScopeGuard.buildEventFilter(
                    support.authorizer, support.gateway, targetTenant, principal, effectiveProject);
            Long effectiveAfterSeq = HarnessCenterSupport.resolveAfterSeq(afterSeqParam, lastEventIdHeader);
            List<HarnessEventRecord> catchUp = Collections.emptyList();
            if (effectiveAfterSeq != null) {
                int catchUpLimit = support.clampLimit(limitParam);
                catchUp = HarnessProjectScopeGuard.filterEvents(
                        support.gateway.eventsSince(Math.max(0L, effectiveAfterSeq.longValue()), catchUpLimit),
                        eventFilter);
            }
            return support.sseHub.subscribe(principal.getTenantId(), catchUp, null, eventFilter);
        }
    }

    SurfaceOverlapReport previewOverlaps(String authorization, String tenantHeader, Map<String, Object> body) {
        return new HarnessCenterOverlapHandler(support).previewOverlaps(authorization, tenantHeader, body);
    }

    Map<String, Object> taskOverlaps(String authorization, String tenantHeader, String tenantParam, String taskId) {
        return new HarnessCenterOverlapHandler(support).taskOverlaps(authorization, tenantHeader, tenantParam, taskId);
    }

    ResponseEntity<Map<String, Object>> createRelation(String authorization, String idemHeader, String tenantHeader, Map<String, Object> body) {
        return new HarnessCenterOverlapHandler(support).createRelation(authorization, idemHeader, tenantHeader, body);
    }
}
