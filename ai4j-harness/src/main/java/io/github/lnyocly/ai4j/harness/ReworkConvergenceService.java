package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dispatches {@code CHANGES_REQUESTED} rework iterations on the <em>existing</em> task
 * branch and PR (never opening duplicate branches/PRs), injects the exact structured
 * {@link ReviewFinding}s into the Worker prompt, flags rebase when the branch is behind
 * {@code origin/main}, and enforces a configurable return budget plus a three-round
 * non-convergence circuit breaker (HEAD not advancing or blocking findings not strictly
 * decreasing) that escalates to human review instead of looping indefinitely.
 */
public class ReworkConvergenceService {

    public static final int DEFAULT_RETURN_BUDGET = 3;
    public static final int DEFAULT_NON_CONVERGENCE_ROUNDS = 3;
    public static final String STATUS_REWORK_DISPATCHED = "REWORK_DISPATCHED";
    public static final String STATUS_CIRCUIT_OPEN = "CIRCUIT_OPEN";
    public static final String ERROR_REWORK_BUDGET_EXHAUSTED = "REWORK_BUDGET_EXHAUSTED";
    public static final String ERROR_REWORK_NON_CONVERGENT = "REWORK_NON_CONVERGENT";
    public static final String ERROR_REWORK_BRANCH_REUSE_REQUIRED = "REWORK_BRANCH_REUSE_REQUIRED";
    public static final String ERROR_REWORK_PR_REUSE_REQUIRED = "REWORK_PR_REUSE_REQUIRED";
    public static final String ENTITY_TYPE = HarnessEntityIndex.TYPE_REWORK_ITERATION;

    private final HarnessCommandGateway gateway;
    private final HarnessIncrementalStore incrementalStore;
    private final HarnessActor defaultActor;
    private final int returnBudget;
    private final int nonConvergenceRounds;

    public ReworkConvergenceService(HarnessCommandGateway gateway) {
        this(gateway, DEFAULT_RETURN_BUDGET, DEFAULT_NON_CONVERGENCE_ROUNDS);
    }

    public ReworkConvergenceService(HarnessCommandGateway gateway,
                                    int returnBudget,
                                    int nonConvergenceRounds) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        this.gateway = gateway;
        this.incrementalStore = gateway.incrementalStore();
        this.defaultActor = gateway.getDefaultActor();
        this.returnBudget = returnBudget > 0 ? returnBudget : DEFAULT_RETURN_BUDGET;
        this.nonConvergenceRounds = nonConvergenceRounds > 0
                ? nonConvergenceRounds : DEFAULT_NON_CONVERGENCE_ROUNDS;
    }

    public int getReturnBudget() {
        return returnBudget;
    }

    public int getNonConvergenceRounds() {
        return nonConvergenceRounds;
    }

    public ReworkDispatchDecision dispatch(final ReworkDispatchRequest request, HarnessActor actor) {
        if (request == null) {
            throw new HarnessValidationException("rework dispatch request is required");
        }
        final String taskId = HarnessSupport.requireText(request.getTaskId(), "taskId");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final List<ReviewFinding> findings = normalizeFindings(request.getFindings());

        ReworkIterationRecord recorded = incrementalStore.inWriteTransaction(ctx -> {
            TaskRecord task = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, taskId, TaskRecord.class);
            if (task == null) {
                throw new HarnessValidationException("task not found: " + taskId);
            }
            ReworkIterationRecord latest = latestIterationInCtx(ctx, taskId);
            if (latest != null && latest.isCircuitOpen()) {
                return latest.copy();
            }

            int previousRound = latest == null ? 0 : latest.getRound();
            int attemptedRound = previousRound + 1;
            String previousBranch = latest == null ? null : HarnessSupport.trimToNull(latest.getBranchName());
            String requestedBranch = HarnessSupport.trimToNull(request.getBranchName());
            if (previousBranch != null && requestedBranch != null && !previousBranch.equals(requestedBranch)) {
                throw new HarnessConflictException(ERROR_REWORK_BRANCH_REUSE_REQUIRED,
                        "rework must reuse existing task branch '" + previousBranch
                                + "'; requested new branch '" + requestedBranch + "' is forbidden");
            }
            String branchName = previousBranch != null ? previousBranch : requestedBranch;
            if (branchName == null) {
                throw new HarnessValidationException("rework requires the existing task branchName");
            }

            String previousPr = latest == null ? null : HarnessSupport.trimToNull(latest.getPrUrl());
            String requestedPr = HarnessSupport.trimToNull(request.getPrUrl());
            if (previousPr != null && requestedPr != null && !previousPr.equals(requestedPr)) {
                throw new HarnessConflictException(ERROR_REWORK_PR_REUSE_REQUIRED,
                        "rework must reuse existing PR '" + previousPr
                                + "'; opening duplicate PR '" + requestedPr + "' is forbidden");
            }
            String prUrl = previousPr != null ? previousPr : requestedPr;

            String headCommitSha = HarnessSupport.trimToNull(request.getHeadCommitSha());
            String previousHead = latest == null ? null : HarnessSupport.trimToNull(latest.getHeadCommitSha());
            Integer previousBlocking = latest == null
                    ? null : Integer.valueOf(latest.getBlockingFindingCount());
            int blockingCount = countBlockingFindings(findings);

            boolean headAdvanced = true;
            boolean blockingDecreased = true;
            boolean nonConvergent = false;
            int previousStreak = latest == null ? 0 : latest.getConsecutiveNonConvergentRounds();
            if (latest != null) {
                headAdvanced = headCommitSha != null && !headCommitSha.equals(previousHead);
                blockingDecreased = blockingCount < (previousBlocking == null ? 0 : previousBlocking.intValue());
                nonConvergent = !headAdvanced || !blockingDecreased;
            }
            int streak = nonConvergent ? previousStreak + 1 : 0;

            boolean nonConvergentTrip = nonConvergent && streak >= nonConvergenceRounds;
            boolean budgetTrip = attemptedRound > returnBudget;
            String errorCode = nonConvergentTrip ? ERROR_REWORK_NON_CONVERGENT
                    : (budgetTrip ? ERROR_REWORK_BUDGET_EXHAUSTED : null);
            boolean circuitOpen = errorCode != null;
            boolean rebaseRequired = isRebaseRequired(request);
            long now = HarnessSupport.now();

            String workerPrompt = circuitOpen ? null
                    : buildWorkerPrompt(attemptedRound, returnBudget, branchName, prUrl,
                            rebaseRequired, findings);
            List<ReviewFinding> injected = circuitOpen
                    ? new ArrayList<ReviewFinding>() : copyFindings(findings);

            ReworkIterationRecord record = ReworkIterationRecord.builder()
                    .iterationId(HarnessSupport.valueOrGenerated(null, "rw_"))
                    .taskId(taskId)
                    .executionId(HarnessSupport.trimToNull(request.getExecutionId()))
                    .reviewId(HarnessSupport.trimToNull(request.getReviewId()))
                    .submissionId(HarnessSupport.trimToNull(request.getSubmissionId()))
                    .scopeKey(task.getScopeKey())
                    .round(attemptedRound)
                    .returnBudget(returnBudget)
                    .status(circuitOpen ? STATUS_CIRCUIT_OPEN : STATUS_REWORK_DISPATCHED)
                    .errorCode(errorCode)
                    .circuitOpen(circuitOpen)
                    .dispatchAllowed(!circuitOpen)
                    .humanEscalationRequired(circuitOpen)
                    .escalationId(null)
                    .branchName(branchName)
                    .prUrl(prUrl)
                    .reusesSameBranch(true)
                    .reusesSamePr(prUrl != null)
                    .rebaseRequired(rebaseRequired)
                    .headCommitSha(headCommitSha)
                    .previousHeadCommitSha(previousHead)
                    .headAdvanced(headAdvanced)
                    .blockingFindingCount(blockingCount)
                    .previousBlockingFindingCount(previousBlocking)
                    .blockingFindingsDecreased(blockingDecreased)
                    .nonConvergentRound(nonConvergent)
                    .consecutiveNonConvergentRounds(streak)
                    .workerPrompt(workerPrompt)
                    .injectedFindings(injected)
                    .findingIds(findingIds(findings))
                    .requestedBy(HarnessSupport.actorKey(effectiveActor, defaultActor))
                    .createdAtEpochMs(now)
                    .version(1L)
                    .build();

            HarnessEntityRecord entity = HarnessEntityIndex.fromExtension(
                    ctx.getTenantId(), ctx.getHarnessId(), ENTITY_TYPE,
                    record.getIterationId(), 1L, task.getScopeKey(), taskId,
                    record.getExecutionId(), record.getReviewId(),
                    record.getStatus(), now, record);
            ctx.insertEntity(entity);
            Map<String, Object> payload = new LinkedHashMap<String, Object>();
            payload.put("taskId", taskId);
            payload.put("round", Integer.valueOf(attemptedRound));
            payload.put("status", record.getStatus());
            payload.put("branchName", branchName);
            payload.put("prUrl", prUrl);
            payload.put("rebaseRequired", Boolean.valueOf(rebaseRequired));
            payload.put("headCommitSha", headCommitSha);
            payload.put("blockingFindingCount", Integer.valueOf(blockingCount));
            payload.put("consecutiveNonConvergentRounds", Integer.valueOf(streak));
            payload.put("errorCode", errorCode);
            ctx.appendEvent(circuitOpen ? "rework.circuit_open" : "rework.dispatched",
                    ENTITY_TYPE, record.getIterationId(), 1L,
                    HarnessSupport.actorKey(effectiveActor, defaultActor),
                    payload, entity.getPayloadJson(), null);
            return record.copy();
        });

        if (recorded.isCircuitOpen() && HarnessSupport.trimToNull(recorded.getEscalationId()) == null) {
            String escalationId = escalateCircuitOpen(recorded, request, effectiveActor);
            persistEscalationId(recorded.getIterationId(), escalationId);
            recorded.setEscalationId(escalationId);
        }
        return toDecision(recorded);
    }

    public List<ReworkIterationRecord> listIterations(String taskId) {
        final String taskKey = HarnessSupport.requireText(taskId, "taskId");
        return incrementalStore.inReadTransaction(ctx -> listIterationsInCtx(ctx, taskKey));
    }

    public ReworkIterationRecord latestIteration(String taskId) {
        final String taskKey = HarnessSupport.requireText(taskId, "taskId");
        return incrementalStore.inReadTransaction(ctx -> latestIterationInCtx(ctx, taskKey));
    }

    private String escalateCircuitOpen(ReworkIterationRecord record,
                                       ReworkDispatchRequest request,
                                       HarnessActor actor) {
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        meta.put("taskId", record.getTaskId());
        meta.put("iterationId", record.getIterationId());
        meta.put("round", Integer.valueOf(record.getRound()));
        meta.put("returnBudget", Integer.valueOf(record.getReturnBudget()));
        meta.put("errorCode", record.getErrorCode());
        meta.put("consecutiveNonConvergentRounds",
                Integer.valueOf(record.getConsecutiveNonConvergentRounds()));
        meta.put("branchName", record.getBranchName());
        meta.put("prUrl", record.getPrUrl());
        meta.put("blockingFindingCount", Integer.valueOf(record.getBlockingFindingCount()));
        String question = "Rework circuit breaker tripped (" + record.getErrorCode()
                + ") on task " + record.getTaskId() + " at round " + record.getRound()
                + " (budget " + record.getReturnBudget() + "): human review required before further rework";
        String reason = "Automatic rework loop stopped to prevent infinite ping-pong: " + record.getErrorCode()
                + ", headCommitSha=" + record.getHeadCommitSha()
                + ", headAdvanced=" + record.isHeadAdvanced()
                + ", blockingFindingCount=" + record.getBlockingFindingCount()
                + ", consecutiveNonConvergentRounds=" + record.getConsecutiveNonConvergentRounds();
        HarnessEscalateSpec spec = HarnessEscalateSpec.builder()
                .scopeKey(record.getScopeKey())
                .taskId(record.getTaskId())
                .executionId(record.getExecutionId())
                .targetActorId(HarnessSupport.trimToNull(request.getEscalationTargetActorId()))
                .question(question)
                .recommend("Inspect the rework branch and PR, then either resolve manually or explicitly continue")
                .reason(reason)
                .createWait(false)
                .options(new ArrayList<String>(Arrays.asList(
                        "CONTINUE_REWORK_AFTER_HUMAN_REVIEW", "CLOSE_TASK_OR_MANUAL_FIX")))
                .metadata(meta)
                .build();
        EscalationRecord escalation = gateway.escalate(spec, actor);
        return escalation == null ? null : escalation.getEscalationId();
    }

    private void persistEscalationId(final String iterationId, final String escalationId) {
        if (HarnessSupport.trimToNull(iterationId) == null || HarnessSupport.trimToNull(escalationId) == null) {
            return;
        }
        incrementalStore.inWriteTransaction(ctx -> {
            HarnessEntityRecord row = ctx.getEntity(ENTITY_TYPE, iterationId);
            if (row == null) {
                return null;
            }
            ReworkIterationRecord record = row.decode(ReworkIterationRecord.class);
            if (record == null) {
                return null;
            }
            record.setEscalationId(escalationId);
            record.setVersion(Math.max(1L, record.getVersion()) + 1L);
            HarnessEntityRecord updated = HarnessEntityIndex.fromExtension(
                    ctx.getTenantId(), ctx.getHarnessId(), ENTITY_TYPE,
                    record.getIterationId(), record.getVersion(), record.getScopeKey(),
                    record.getTaskId(), record.getExecutionId(), record.getReviewId(),
                    record.getStatus(), record.getCreatedAtEpochMs(), record);
            updated.setEntityVersion(Math.max(record.getVersion(), row.getEntityVersion() + 1L));
            ctx.updateEntityOptimistic(updated, row.getEntityVersion());
            return null;
        });
    }

    private static List<ReworkIterationRecord> listIterationsInCtx(HarnessIncrementalStore.ReadContext ctx,
                                                                   String taskId) {
        List<ReworkIterationRecord> out = new ArrayList<ReworkIterationRecord>();
        for (HarnessEntityRecord row : ctx.listEntitiesByTask(ENTITY_TYPE, taskId)) {
            ReworkIterationRecord record = row == null ? null : row.decode(ReworkIterationRecord.class);
            if (record != null && taskId.equals(record.getTaskId())) {
                out.add(record);
            }
        }
        Collections.sort(out, new Comparator<ReworkIterationRecord>() {
            @Override
            public int compare(ReworkIterationRecord left, ReworkIterationRecord right) {
                int roundCmp = Integer.compare(left.getRound(), right.getRound());
                if (roundCmp != 0) return roundCmp;
                return Long.compare(left.getCreatedAtEpochMs(), right.getCreatedAtEpochMs());
            }
        });
        return out;
    }

    private static ReworkIterationRecord latestIterationInCtx(HarnessIncrementalStore.ReadContext ctx,
                                                              String taskId) {
        List<ReworkIterationRecord> list = listIterationsInCtx(ctx, taskId);
        return list.isEmpty() ? null : list.get(list.size() - 1);
    }

    private static ReworkDispatchDecision toDecision(ReworkIterationRecord record) {
        return ReworkDispatchDecision.builder()
                .taskId(record.getTaskId())
                .status(record.getStatus())
                .dispatchAllowed(record.isDispatchAllowed())
                .circuitOpen(record.isCircuitOpen())
                .errorCode(record.getErrorCode())
                .humanEscalationRequired(record.isHumanEscalationRequired())
                .escalationId(record.getEscalationId())
                .iteration(record.getIterationId() == null ? null : record.copy())
                .round(record.getRound())
                .returnBudget(record.getReturnBudget())
                .consecutiveNonConvergentRounds(record.getConsecutiveNonConvergentRounds())
                .branchName(record.getBranchName())
                .prUrl(record.getPrUrl())
                .reusesSameBranch(record.isReusesSameBranch())
                .reusesSamePr(record.isReusesSamePr())
                .rebaseRequired(record.isRebaseRequired())
                .headCommitSha(record.getHeadCommitSha())
                .workerPrompt(record.getWorkerPrompt())
                .injectedFindings(copyFindings(record.getInjectedFindings()))
                .build();
    }

    private static boolean isRebaseRequired(ReworkDispatchRequest request) {
        if (request.isRebaseRequired()) {
            return true;
        }
        String originMain = HarnessSupport.trimToNull(request.getOriginMainHeadSha());
        String base = HarnessSupport.trimToNull(request.getBaseCommitSha());
        return originMain != null && base != null && !originMain.equals(base);
    }

    private static String buildWorkerPrompt(int round,
                                            int budget,
                                            String branchName,
                                            String prUrl,
                                            boolean rebaseRequired,
                                            List<ReviewFinding> findings) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("Rework round ").append(round).append('/').append(budget)
                .append(" on existing task branch '").append(branchName).append('\'');
        if (prUrl != null) {
            prompt.append(" and existing PR ").append(prUrl);
        }
        prompt.append(" (reuse the same branch and PR; do not open a new branch or duplicate PR).");
        if (rebaseRequired) {
            prompt.append(" Branch is behind origin/main: rebase onto origin/main before continuing.");
        }
        if (findings.isEmpty()) {
            prompt.append(" No structured findings were provided; re-verify the review summary manually.");
            return prompt.toString();
        }
        prompt.append(" Address these exact review findings:");
        for (ReviewFinding finding : findings) {
            prompt.append("\n- [").append(finding.getSeverity() == null ? "WARN" : finding.getSeverity().name())
                    .append(finding.isBlocking() ? ", blocking" : ", non-blocking").append("] ");
            String findingId = HarnessSupport.trimToNull(finding.getFindingId());
            if (findingId != null) {
                prompt.append(findingId).append(": ");
            }
            prompt.append(finding.getSummary() == null ? "" : finding.getSummary());
            String location = HarnessSupport.trimToNull(finding.getLocation());
            if (location != null) {
                prompt.append(" @ ").append(location);
            }
            String category = HarnessSupport.trimToNull(finding.getCategory());
            if (category != null) {
                prompt.append(" (").append(category).append(')');
            }
        }
        return prompt.toString();
    }

    private static List<ReviewFinding> normalizeFindings(List<ReviewFinding> raw) {
        List<ReviewFinding> out = new ArrayList<ReviewFinding>();
        if (raw == null) {
            return out;
        }
        for (ReviewFinding finding : raw) {
            if (finding != null) {
                out.add(finding.toBuilder().build());
            }
        }
        return out;
    }

    private static List<ReviewFinding> copyFindings(List<ReviewFinding> raw) {
        List<ReviewFinding> out = new ArrayList<ReviewFinding>();
        if (raw == null) {
            return out;
        }
        for (ReviewFinding finding : raw) {
            if (finding != null) {
                out.add(finding.toBuilder().build());
            }
        }
        return out;
    }

    private static List<String> findingIds(List<ReviewFinding> findings) {
        List<String> ids = new ArrayList<String>();
        for (ReviewFinding finding : findings) {
            String id = HarnessSupport.trimToNull(finding.getFindingId());
            if (id != null) {
                ids.add(id);
            }
        }
        return ids;
    }

    private static int countBlockingFindings(List<ReviewFinding> findings) {
        int count = 0;
        for (ReviewFinding finding : findings) {
            if (finding != null && finding.isBlocking()) {
                count++;
            }
        }
        return count;
    }
}