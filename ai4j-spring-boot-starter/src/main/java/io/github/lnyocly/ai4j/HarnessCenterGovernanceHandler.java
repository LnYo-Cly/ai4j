package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.ContentPinnedConsentSpec;
import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewSpec;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FindingDisposition;
import io.github.lnyocly.ai4j.harness.HarnessBudgetPolicy;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessArchiveQuerySupport;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.ReviewRecord;
import io.github.lnyocly.ai4j.harness.ReviewVerdict;
import io.github.lnyocly.ai4j.harness.SteerRecord;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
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
import io.github.lnyocly.ai4j.harness.dispatch.HarnessDispatchService;
import io.github.lnyocly.ai4j.harness.dispatch.ReviewDispatchRequest;
import io.github.lnyocly.ai4j.harness.dispatch.ReviewDispatchResult;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Handles cursor-paginated ledger reads, governance mutations, and tenant-isolated SSE streaming
 * on behalf of {@link HarnessCenterController}.
 */
final class HarnessCenterGovernanceHandler {

    private final HarnessCenterSupport support;
    private final HarnessDispatchService dispatchService;

    HarnessCenterGovernanceHandler(HarnessCenterSupport support) {
        this.support = support;
        this.dispatchService = new HarnessDispatchService(support.gateway);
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
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "work", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<CursorPage<WorkRecord>>() {
                    @Override
                    public CursorPage<WorkRecord> execute(AuthPrincipal principal) {
                        if (includeArchived && support.gateway.getStore() instanceof JdbcHarnessStore) {
                            return JdbcHarnessArchiveQuerySupport.listWorksPage(
                                    (JdbcHarnessStore) support.gateway.getStore(),
                                    HarnessCenterSupport.trimToNull(scope), parsedStatus,
                                    HarnessCenterSupport.trimToNull(cursor), pageLimit, true);
                        }
                        return support.gateway.listWorksPage(
                                HarnessCenterSupport.trimToNull(scope), parsedStatus,
                                HarnessCenterSupport.trimToNull(cursor), pageLimit);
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
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "task", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<CursorPage<TaskRecord>>() {
                    @Override
                    public CursorPage<TaskRecord> execute(AuthPrincipal principal) {
                        if (includeArchived && support.gateway.getStore() instanceof JdbcHarnessStore) {
                            return JdbcHarnessArchiveQuerySupport.listTasksPage(
                                    (JdbcHarnessStore) support.gateway.getStore(),
                                    HarnessCenterSupport.trimToNull(scope), parsedStatus,
                                    HarnessCenterSupport.trimToNull(cursor), pageLimit, true);
                        }
                        return support.gateway.listTasksPage(
                                HarnessCenterSupport.trimToNull(scope), parsedStatus,
                                HarnessCenterSupport.trimToNull(cursor), pageLimit);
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
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "execution", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<CursorPage<ExecutionRecord>>() {
                    @Override
                    public CursorPage<ExecutionRecord> execute(AuthPrincipal principal) {
                        if (includeArchived && support.gateway.getStore() instanceof JdbcHarnessStore) {
                            return JdbcHarnessArchiveQuerySupport.listExecutionsPage(
                                    (JdbcHarnessStore) support.gateway.getStore(),
                                    HarnessCenterSupport.trimToNull(scope), parsedStatus,
                                    HarnessCenterSupport.trimToNull(cursor), pageLimit, true);
                        }
                        return support.gateway.listExecutionsPage(
                                HarnessCenterSupport.trimToNull(scope), parsedStatus,
                                HarnessCenterSupport.trimToNull(cursor), pageLimit);
                    }
                });
    }

    SupervisoryAgenda agenda(String authorization,
                             String tenantHeader,
                             String tenantParam,
                             final String scope,
                             final String actorId) {
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "agenda", null, null, null,
                new HarnessCenterSupport.AuthenticatedSupplier<SupervisoryAgenda>() {
                    @Override
                    public SupervisoryAgenda execute(AuthPrincipal principal) {
                        String effectiveActorId = HarnessCenterSupport.firstNonBlank(actorId, principal.getPrincipalId());
                        return support.gateway.projectAgenda(effectiveActorId, HarnessCenterSupport.trimToNull(scope));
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
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.CREATE_WORK, "work",
                HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("workId"))),
                null, null, "works:create", idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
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
                null, null, "tasks:create", idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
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
                null, null, "executions:create", idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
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
        if (body == null) {
            throw new HarnessValidationException("submission payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String executionId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("executionId")));
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.SUBMIT_TASK, "task", taskId, null, null,
                "tasks:submit:" + taskId, idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        HarnessSubmissionSpec spec = HarnessSubmissionSpec.builder()
                                .completionClaim(HarnessCenterSupport.firstNonBlank(
                                        HarnessCenterSupport.asString(body.get("completionClaim")),
                                        HarnessCenterSupport.asString(body.get("summary"))))
                                .verificationNotes(HarnessCenterSupport.asString(body.get("verificationNotes")))
                                .commitSha(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("commitSha"))))
                                .treeHash(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("treeHash"))))
                                .diffDigest(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("diffDigest"))))
                                .leaseId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("leaseId"))))
                                .fencingToken(HarnessCenterSupport.asLong(body.get("fencingToken"), 0L))
                                .deliverables(HarnessCenterSupport.asStringList(body.get("deliverables")))
                                .evidenceIds(HarnessCenterSupport.asStringList(body.get("evidenceIds")))
                                .knownGaps(HarnessCenterSupport.asStringList(body.get("knownGaps")))
                                .residualRisks(HarnessCenterSupport.asStringList(body.get("residualRisks")))
                                .build();
                        SubmissionRecord submission = support.gateway.submitTask(
                                taskId, executionId, spec, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("submission", submission);
                        if (HarnessCenterSupport.asBoolean(body.get("autoDispatchReview"), false)) {
                            ReviewDispatchRequest reviewReq = ReviewDispatchRequest.builder()
                                    .taskId(taskId)
                                    .submissionId(submission.getSubmissionId())
                                    .reviewerAgentId(HarnessCenterSupport.trimToNull(
                                            HarnessCenterSupport.asString(body.get("reviewerAgentId"))))
                                    .targetNodeId(HarnessCenterSupport.trimToNull(
                                            HarnessCenterSupport.asString(body.get("reviewTargetNodeId"))))
                                    .requiredTags(HarnessCenterSupport.asStringList(body.get("reviewRequiredTags")))
                                    .strictNodeIsolation(HarnessCenterSupport.asBoolean(
                                            body.get("strictNodeIsolation"), false))
                                    .requireEligibleNode(HarnessCenterSupport.asBoolean(
                                            body.get("requireEligibleNode"), false))
                                    .build();
                            ReviewDispatchResult reviewDispatch = dispatchService.dispatchReview(
                                    reviewReq, principal.toHarnessActor());
                            out.put("reviewDispatch", reviewDispatch);
                            if (!reviewDispatch.isAlreadyDispatched() && reviewDispatch.getExecution() != null) {
                                ExecutionRecord reviewExec = reviewDispatch.getExecution();
                                support.publishWakeSafely(principal.getTenantId(), reviewExec.getExecutionId(),
                                        reviewExec.getScopeKey(), reviewExec.getTargetNodeId(), "review.dispatched");
                            }
                        }
                        return new HarnessCenterSupport.MutationResult(submission.getSubmissionId(), out);
                    }
                });
    }

    ResponseEntity<Map<String, Object>> reviewSubmission(String authorization,
                                                         String idemHeader,
                                                         String tenantHeader,
                                                         final String submissionId,
                                                         final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("review payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final ReviewVerdict verdict = HarnessCenterSupport.parseEnum(
                ReviewVerdict.class, HarnessCenterSupport.asString(body.get("verdict")), "review verdict");
        if (verdict == null) {
            throw new HarnessValidationException("verdict is required");
        }
        final HarnessCenterSupport.VerifiedAuth verified =
                support.authenticateBearer(HarnessCenterSupport.requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            final SubmissionRecord submission = support.gateway.getSubmission(submissionId);
            String submitterId = HarnessCenterSupport.resolveSubmitterId(submission);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(
                    HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                    verified.principal);
            support.authorizer.check(AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.REVIEW_SUBMISSION)
                    .resourceType("submission")
                    .resourceId(submissionId)
                    .submitterPrincipalId(submitterId)
                    .build());

            return support.runIdempotentInActiveContext(verified.principal, "submissions:review:" + submissionId,
                    idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                        @Override
                        public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                            boolean typedExecutionReview = HarnessCenterSupport.asBoolean(body.get("executionReview"), false)
                                    || HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("submissionDigest"))) != null
                                    || body.get("findings") instanceof Collection;
                            Map<String, Object> out = new LinkedHashMap<String, Object>();
                            if (typedExecutionReview) {
                                List<ReviewFinding> findings = HarnessCenterSupport.convertList(
                                        body.get("findings"), ReviewFinding.class);
                                String digest = HarnessCenterSupport.firstNonBlank(
                                        HarnessCenterSupport.asString(body.get("submissionDigest")),
                                        submission == null ? null : submission.getSubmissionDigest());
                                ExecutionReviewSpec spec = ExecutionReviewSpec.builder()
                                        .reviewId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("reviewId"))))
                                        .submissionId(submissionId)
                                        .submissionDigest(digest)
                                        .verdict(verdict)
                                        .findingsSummary(HarnessCenterSupport.firstNonBlank(
                                                HarnessCenterSupport.asString(body.get("findingsSummary")),
                                                HarnessCenterSupport.asString(body.get("summary"))))
                                        .rationale(HarnessCenterSupport.asString(body.get("rationale")))
                                        .findings(findings)
                                        .build();
                                ExecutionReviewRecord record = support.gateway.submitExecutionReview(
                                        spec, principal.toHarnessActor());
                                out.put("review", record);
                                return new HarnessCenterSupport.MutationResult(record.getReviewId(), out);
                            }
                            ReviewRecord record = support.gateway.reviewSubmission(
                                    submissionId,
                                    verdict,
                                    HarnessCenterSupport.firstNonBlank(
                                            HarnessCenterSupport.asString(body.get("findingsSummary")),
                                            HarnessCenterSupport.asString(body.get("findings"))),
                                    HarnessCenterSupport.asString(body.get("rationale")),
                                    principal.toHarnessActor());
                            out.put("review", record);
                            return new HarnessCenterSupport.MutationResult(record.getReviewId(), out);
                        }
                    });
        }
    }

    ResponseEntity<Map<String, Object>> grantReviewConsent(String authorization,
                                                           String idemHeader,
                                                           String tenantHeader,
                                                           final String submissionId,
                                                           final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("consent payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final HarnessCenterSupport.VerifiedAuth verified =
                support.authenticateBearer(HarnessCenterSupport.requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            final SubmissionRecord submission = support.gateway.getSubmission(submissionId);
            String submitterId = HarnessCenterSupport.resolveSubmitterId(submission);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(
                    HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                    verified.principal);
            support.authorizer.check(AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.GRANT_REVIEW_CONSENT)
                    .resourceType("submission")
                    .resourceId(submissionId)
                    .submitterPrincipalId(submitterId)
                    .build());

            return support.runIdempotentInActiveContext(verified.principal, "submissions:consent:" + submissionId,
                    idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                        @Override
                        public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                            String digest = HarnessCenterSupport.firstNonBlank(
                                    HarnessCenterSupport.asString(body.get("submissionDigest")),
                                    submission == null ? null : submission.getSubmissionDigest());
                            ContentPinnedConsentSpec spec = ContentPinnedConsentSpec.builder()
                                    .consentId(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("consentId"))))
                                    .submissionId(submissionId)
                                    .submissionDigest(digest)
                                    .approved(HarnessCenterSupport.asBoolean(body.get("approved"), true))
                                    .rationale(HarnessCenterSupport.asString(body.get("rationale")))
                                    .dispositions(HarnessCenterSupport.convertList(
                                            body.get("dispositions"), FindingDisposition.class))
                                    .build();
                            ContentPinnedConsentRecord record = support.gateway.reviewConsent(
                                    spec, principal.toHarnessActor());
                            Map<String, Object> out = new LinkedHashMap<String, Object>();
                            out.put("consent", record);
                            return new HarnessCenterSupport.MutationResult(record.getConsentId(), out);
                        }
                    });
        }
    }

    ResponseEntity<Map<String, Object>> completeTask(String authorization,
                                                     String idemHeader,
                                                     String tenantHeader,
                                                     final String taskId,
                                                     Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("complete task payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String submissionId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("submissionId")));
        if (submissionId == null) {
            throw new HarnessValidationException("submissionId is required");
        }
        final HarnessCenterSupport.VerifiedAuth verified =
                support.authenticateBearer(HarnessCenterSupport.requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            SubmissionRecord submission = support.gateway.getSubmission(submissionId);
            String submitterId = HarnessCenterSupport.resolveSubmitterId(submission);
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(
                    HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                    verified.principal);
            support.authorizer.check(AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.COMPLETE_TASK)
                    .resourceType("task")
                    .resourceId(taskId)
                    .submitterPrincipalId(submitterId)
                    .build());

            return support.runIdempotentInActiveContext(verified.principal, "tasks:complete:" + taskId,
                    idempotencyKey, new HarnessCenterSupport.IdempotentAction() {
                        @Override
                        public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                            TaskRecord completed = support.gateway.completeTask(
                                    taskId, submissionId, principal.toHarnessActor());
                            Map<String, Object> out = new LinkedHashMap<String, Object>();
                            out.put("task", completed);
                            return new HarnessCenterSupport.MutationResult(completed.getTaskId(), out);
                        }
                    });
        }
    }

    Map<String, Object> issueSseTicket(String authorization,
                                       String tenantHeader,
                                       String tenantParam) {
        final HarnessCenterSupport.VerifiedAuth verified =
                support.authenticateBearer(HarnessCenterSupport.requireBearerToken(authorization));
        try (AuthContext.Scope ignored = AuthContext.open(verified.principal)) {
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(
                    HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader), verified.principal);
            support.authorizer.check(AuthorizationRequest.builder()
                    .principal(verified.principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.READ_LEDGER)
                    .resourceType("event_stream")
                    .build());
            HarnessSseTicketStore.IssuedTicket issued =
                    support.sseTicketStore.issue(verified.principal, targetTenant);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ticket", issued.ticket);
            out.put("expiresAtEpochMs", Long.valueOf(issued.expiresAtEpochMs));
            out.put("ttlSeconds", Long.valueOf(issued.ttlSeconds));
            out.put("tenantId", issued.tenantId);
            return out;
        }
    }

    SseEmitter streamEvents(String authorization,
                            String lastEventIdHeader,
                            String tenantHeader,
                            String sseTicket,
                            String queryToken,
                            String tenantParam,
                            Long afterSeqParam,
                            Integer limitParam) {
        if (HarnessCenterSupport.trimToNull(queryToken) != null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "long-lived Bearer token in URL query parameter is forbidden; use Authorization header or POST /events/ticket");
        }
        final AuthPrincipal principal;
        String ticketTenant = null;
        String trimmedTicket = HarnessCenterSupport.trimToNull(sseTicket);
        String headerBearer = HarnessCenterSupport.extractBearerTokenOrNull(authorization);
        if (trimmedTicket != null) {
            HarnessSseTicketStore.IssuedTicket consumed = support.sseTicketStore.consume(trimmedTicket);
            principal = consumed.principal;
            ticketTenant = consumed.tenantId;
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
            String targetTenant = HarnessCenterSupport.resolveTargetTenant(
                    requestedTenant != null ? requestedTenant : ticketTenant, principal);
            support.authorizer.check(AuthorizationRequest.builder()
                    .principal(principal)
                    .targetTenantId(targetTenant)
                    .action(AuthAction.READ_LEDGER)
                    .resourceType("event_stream")
                    .build());

            Long effectiveAfterSeq = HarnessCenterSupport.resolveAfterSeq(afterSeqParam, lastEventIdHeader);
            List<HarnessEventRecord> catchUp = Collections.emptyList();
            if (effectiveAfterSeq != null) {
                int catchUpLimit = support.clampLimit(limitParam);
                catchUp = support.gateway.eventsSince(Math.max(0L, effectiveAfterSeq.longValue()), catchUpLimit);
            }
            return support.sseHub.subscribe(principal.getTenantId(), catchUp);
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
