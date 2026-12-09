package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.AgentBlueprintRecord;
import io.github.lnyocly.ai4j.harness.ExecutionExclusionMatcher;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.LeaseRecord;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapAdvisory;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapReport;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TaskSurfaceOverlapEngine;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure control-plane scheduling &amp; governance coordinator for M2:
 * capability-tag candidate matching, Hub-to-Edge identity-package dispatch,
 * automatic independent review dispatch with hard self-review blocking, and
 * atomic disconnected/stale execution takeover recovery.
 */
public class HarnessDispatchService {

    public static final String DEFAULT_REVIEW_TAG = "review";

    public static final String ERROR_NO_ELIGIBLE_NODE = "NO_ELIGIBLE_NODE";
    public static final String ERROR_SELF_REVIEW_FORBIDDEN = HarnessLeaseCoordinator.ERROR_SELF_REVIEW_FORBIDDEN;
    public static final String ERROR_TASK_NOT_FOUND = "TASK_NOT_FOUND";
    public static final String ERROR_TASK_NOT_IN_REVIEW = "TASK_NOT_IN_REVIEW";
    public static final String ERROR_SUBMISSION_NOT_FOUND = "SUBMISSION_NOT_FOUND";
    public static final String ERROR_EXECUTION_NOT_FOUND = HarnessRecoveryCoordinator.ERROR_EXECUTION_NOT_FOUND;
    public static final String ERROR_RECOVERY_PRECONDITION_FAILED =
            HarnessRecoveryCoordinator.ERROR_RECOVERY_PRECONDITION_FAILED;
    public static final String ERROR_EXECUTION_LEASE_STILL_ACTIVE =
            HarnessRecoveryCoordinator.ERROR_EXECUTION_LEASE_STILL_ACTIVE;
    public static final String ERROR_EXECUTION_NOT_RECOVERABLE =
            HarnessRecoveryCoordinator.ERROR_EXECUTION_NOT_RECOVERABLE;

    private final HarnessCommandGateway gateway;
    private final IdentityPackageService packageService;
    private final HarnessRecoveryCoordinator recoveryCoordinator;

    public HarnessDispatchService(HarnessCommandGateway gateway) {
        this(gateway, new IdentityPackageService(gateway));
    }

    public HarnessDispatchService(HarnessCommandGateway gateway, IdentityPackageService packageService) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        this.gateway = gateway;
        this.packageService = packageService == null ? new IdentityPackageService(gateway) : packageService;
        this.recoveryCoordinator = new HarnessRecoveryCoordinator(gateway);
    }

    public IdentityPackageService getPackageService() {
        return packageService;
    }

    /**
     * Evaluates all fleet nodes in the active tenant against scope, agent, tags,
     * remaining concurrency capacity, exclusion lists, and optional heartbeat staleness.
     */
    public List<DispatchCandidateMatch> matchCandidates(DispatchCandidateQuery query) {
        DispatchCandidateQuery effective = query == null ? DispatchCandidateQuery.builder().build() : query;
        String scopeKey = HarnessSupport.normalizeScope(effective.getScopeKey());
        String targetNodeId = HarnessSupport.trimToNull(effective.getTargetNodeId());
        String agentId = HarnessSupport.trimToNull(effective.getAgentId());
        String squadId = HarnessSupport.trimToNull(effective.getSquadId());
        long now = effective.getNowEpochMs() > 0L ? effective.getNowEpochMs() : HarnessSupport.now();
        long staleThreshold = effective.getStaleNodeThresholdMs();

        List<String> mergedTags = new ArrayList<String>();
        if (squadId != null) {
            SquadPackageDetail squadDetail = packageService.getSquadPackage(squadId);
            if (squadDetail != null && squadDetail.getActive() != null) {
                mergedTags.addAll(squadDetail.getActive().getRequiredTags());
                if (agentId == null) {
                    agentId = HarnessSupport.trimToNull(squadDetail.getActive().getLeaderAgentId());
                }
            }
        }
        if (agentId != null) {
            AgentBlueprintRecord agentBp = gateway.getActiveAgentBlueprint(agentId);
            if (agentBp != null) {
                mergedTags.addAll(IdentityPackageService.extractAgentRequiredTags(agentBp));
            }
        }
        if (effective.getRequiredTags() != null) {
            mergedTags.addAll(effective.getRequiredTags());
        }
        List<String> requiredTags = IdentityPackageService.normalizeDistinctStrings(mergedTags);

        Set<String> excludedNodes = new LinkedHashSet<String>();
        if (effective.getExcludedNodeIds() != null) {
            for (String node : effective.getExcludedNodeIds()) {
                String trimmed = HarnessSupport.trimToNull(node);
                if (trimmed != null) {
                    excludedNodes.add(trimmed);
                }
            }
        }

        DispatchCandidateQuery scoringQuery = effective.toBuilder()
                .scopeKey(scopeKey)
                .agentId(agentId)
                .requiredTags(requiredTags)
                .build();

        List<FleetNodeRecord> nodes = loadTenantNodes();
        Map<String, Integer> liveRunningCounts = countLiveRunningExecutionsByNode();
        List<DispatchCandidateMatch> matches = new ArrayList<DispatchCandidateMatch>(nodes.size());

        for (FleetNodeRecord node : nodes) {
            if (node == null || HarnessSupport.trimToNull(node.getNodeId()) == null) {
                continue;
            }
            List<String> mismatches = new ArrayList<String>();
            boolean stale = false;
            if (node.getStatus() != FleetNodeStatus.ACTIVE) {
                mismatches.add("NODE_NOT_ACTIVE:" + (node.getStatus() == null ? "UNKNOWN" : node.getStatus().name()));
            }
            DispatchNodeScorer.checkHealthEligibility(node, now, mismatches);
            if (staleThreshold > 0L && node.getLastHeartbeatEpochMs() > 0L
                    && (now - node.getLastHeartbeatEpochMs()) > staleThreshold) {
                stale = true;
                mismatches.add("NODE_HEARTBEAT_STALE");
            }
            if (targetNodeId != null && !targetNodeId.equals(node.getNodeId())) {
                mismatches.add("TARGET_NODE_MISMATCH");
            }
            if (excludedNodes.contains(node.getNodeId())) {
                mismatches.add("NODE_EXCLUDED");
            }
            if (!node.supportsScope(scopeKey)) {
                mismatches.add("SCOPE_NOT_ALLOWED");
            }
            if (agentId != null && node.getAllowedAgents() != null && !node.getAllowedAgents().isEmpty()
                    && !node.getAllowedAgents().contains(agentId)) {
                mismatches.add("AGENT_NOT_ALLOWED");
            }
            for (String tag : requiredTags) {
                if (!node.supportsTags(Collections.singletonList(tag))) {
                    mismatches.add("MISSING_TAG:" + tag);
                }
            }
            int maxConcurrent = node.getMaxConcurrentExecutions() > 0 ? node.getMaxConcurrentExecutions() : 4;
            Integer liveRunning = liveRunningCounts.get(node.getNodeId());
            int activeCount = Math.max(0, Math.max(node.getActiveExecutions(),
                    liveRunning == null ? 0 : liveRunning.intValue()));
            int remaining = Math.max(0, maxConcurrent - activeCount);
            if (activeCount >= maxConcurrent) {
                mismatches.add("CAPACITY_EXHAUSTED");
            }

            boolean eligible = mismatches.isEmpty();
            double score = eligible
                    ? DispatchNodeScorer.scoreCandidate(node, scoringQuery, remaining, maxConcurrent)
                    : DispatchNodeScorer.INELIGIBLE_SCORE;

            matches.add(DispatchCandidateMatch.builder()
                    .nodeId(node.getNodeId())
                    .displayName(node.getDisplayName())
                    .status(node.getStatus())
                    .eligible(eligible)
                    .stale(stale)
                    .activeExecutions(activeCount)
                    .maxConcurrentExecutions(maxConcurrent)
                    .remainingCapacity(remaining)
                    .lastHeartbeatEpochMs(node.getLastHeartbeatEpochMs())
                    .score(score)
                    .tags(HarnessSupport.copyList(node.getTags()))
                    .allowedAgents(HarnessSupport.copyList(node.getAllowedAgents()))
                    .allowedScopeKeys(HarnessSupport.copyList(node.getAllowedScopeKeys()))
                    .mismatchReasons(mismatches)
                    .build());
        }

        DispatchNodeScorer.sortCandidates(matches);
        return matches;
    }

    /**
     * Resolves optional Agent/Squad identity packages, merges required capability tags and target model,
     * validates candidate node eligibility when requested, creates a {@code READY} execution, and
     * records {@code execution.dispatched}.
     */
    public DispatchResult dispatch(DispatchRequest request, HarnessActor actor) {
        if (request == null) {
            throw new HarnessValidationException("dispatch request is required");
        }
        HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, gateway.getDefaultActor());
        String taskId = HarnessSupport.trimToNull(request.getTaskId());
        TaskRecord task = null;
        if (taskId != null) {
            task = gateway.getTask(taskId);
            if (task == null) {
                throw new HarnessValidationException(ERROR_TASK_NOT_FOUND, "task not found: " + taskId);
            }
        }
        String scopeKey = HarnessSupport.normalizeScope(request.getScopeKey());
        if (scopeKey == null && task != null) {
            scopeKey = HarnessSupport.normalizeScope(task.getScopeKey());
        }

        String resolvedSquadId = HarnessSupport.trimToNull(request.getSquadId());
        String resolvedAgentId = HarnessSupport.trimToNull(request.getAgentId());
        if (resolvedAgentId == null && task != null) {
            resolvedAgentId = HarnessSupport.trimToNull(task.getAssignedAgentId());
        }
        String effectiveTargetModel = HarnessSupport.trimToNull(request.getTargetModel());
        List<String> mergedTags = new ArrayList<String>();

        if (resolvedSquadId != null) {
            SquadPackageDetail squadDetail = packageService.getSquadPackage(resolvedSquadId);
            if (squadDetail == null || squadDetail.getActive() == null) {
                throw new HarnessValidationException(IdentityPackageService.ERROR_SQUAD_PACKAGE_NOT_FOUND,
                        "active squad package not found: " + resolvedSquadId);
            }
            SquadPackageRecord squad = squadDetail.getActive();
            mergedTags.addAll(squad.getRequiredTags());
            if (resolvedAgentId == null) {
                resolvedAgentId = HarnessSupport.trimToNull(squad.getLeaderAgentId());
            }
        }
        if (resolvedAgentId != null) {
            AgentBlueprintRecord bp = gateway.getActiveAgentBlueprint(resolvedAgentId);
            if (bp == null && HarnessSupport.trimToNull(request.getAgentId()) != null) {
                throw new HarnessValidationException(IdentityPackageService.ERROR_AGENT_PACKAGE_NOT_FOUND,
                        "active agent package not found: " + resolvedAgentId);
            }
            if (bp != null) {
                mergedTags.addAll(IdentityPackageService.extractAgentRequiredTags(bp));
                if (effectiveTargetModel == null) {
                    effectiveTargetModel = HarnessSupport.trimToNull(bp.getModel());
                }
            }
        }
        if (request.getRequiredTags() != null) {
            mergedTags.addAll(request.getRequiredTags());
        }
        if (task != null && task.getRequiredTags() != null) {
            mergedTags.addAll(task.getRequiredTags());
        }
        List<String> effectiveRequiredTags = IdentityPackageService.normalizeDistinctStrings(mergedTags);
        String effectiveTargetNode = HarnessSupport.trimToNull(request.getTargetNodeId());
        if (effectiveTargetNode == null && task != null) {
            effectiveTargetNode = HarnessSupport.trimToNull(task.getTargetNodeId());
        }
        List<String> excludedNodes = IdentityPackageService.normalizeDistinctStrings(request.getExcludedNodeIds());
        List<String> excludedActors = IdentityPackageService.normalizeDistinctStrings(request.getExcludedActors());

        List<DispatchCandidateMatch> candidates = matchCandidates(DispatchCandidateQuery.builder()
                .scopeKey(scopeKey)
                .agentId(resolvedAgentId)
                .squadId(resolvedSquadId)
                .targetNodeId(effectiveTargetNode)
                .requiredTags(effectiveRequiredTags)
                .excludedNodeIds(excludedNodes)
                .staleNodeThresholdMs(request.getStaleNodeThresholdMs())
                .build());
        int eligibleCount = countEligible(candidates);
        if (request.isRequireEligibleNode() && eligibleCount == 0) {
            throw new HarnessConflictException(ERROR_NO_ELIGIBLE_NODE,
                    "no eligible ACTIVE fleet node matches dispatch criteria (agent=" + resolvedAgentId
                            + ", squad=" + resolvedSquadId + ", targetNode=" + effectiveTargetNode
                            + ", requiredTags=" + effectiveRequiredTags + ")");
        }

        HarnessExecutionSpec spec = HarnessExecutionSpec.builder()
                .executionId(HarnessSupport.trimToNull(request.getExecutionId()))
                .parentExecutionId(HarnessSupport.trimToNull(request.getParentExecutionId()))
                .taskId(taskId)
                .scopeKey(scopeKey)
                .sessionId(HarnessSupport.trimToNull(request.getSessionId()))
                .runId(HarnessSupport.trimToNull(request.getRunId()))
                .inputSummary(request.getInputSummary())
                .idempotencyKey(HarnessSupport.trimToNull(request.getIdempotencyKey()))
                .targetNodeId(effectiveTargetNode)
                .requiredTags(effectiveRequiredTags)
                .targetModel(effectiveTargetModel)
                .priority(request.getPriority())
                .executionKind(ExecutionRecord.KIND_IMPLEMENTATION)
                .agentId(resolvedAgentId)
                .squadId(resolvedSquadId)
                .excludedActors(excludedActors)
                .excludedNodeIds(excludedNodes)
                .build();
        ExecutionRecord execution = gateway.createExecution(spec, effectiveActor);

        Map<String, Object> evtPayload = new LinkedHashMap<String, Object>();
        evtPayload.put("executionId", execution.getExecutionId());
        evtPayload.put("taskId", execution.getTaskId());
        evtPayload.put("executionKind", execution.getExecutionKind());
        evtPayload.put("agentId", resolvedAgentId);
        evtPayload.put("squadId", resolvedSquadId);
        evtPayload.put("targetNodeId", effectiveTargetNode);
        evtPayload.put("requiredTags", effectiveRequiredTags);
        evtPayload.put("targetModel", effectiveTargetModel);
        evtPayload.put("eligibleNodeCount", Integer.valueOf(eligibleCount));
        gateway.recordEvent("execution.dispatched", execution.getExecutionId(), evtPayload, effectiveActor);

        SurfaceOverlapReport overlapReport = taskId == null
                ? SurfaceOverlapReport.empty(TaskSurfaceOverlapEngine.MAX_OVERLAP_CANDIDATE_TASKS)
                : gateway.findTaskSurfaceOverlaps(taskId);
        String collisionXml = TaskSurfaceOverlapEngine.renderCollisionContextXml(overlapReport);

        return DispatchResult.builder()
                .execution(execution)
                .resolvedAgentId(resolvedAgentId)
                .resolvedSquadId(resolvedSquadId)
                .effectiveTargetModel(effectiveTargetModel)
                .effectiveRequiredTags(effectiveRequiredTags)
                .eligibleNodeCount(eligibleCount)
                .candidates(candidates)
                .surfaceOverlaps(overlapReport == null
                        ? new ArrayList<SurfaceOverlapAdvisory>() : overlapReport.getOverlaps())
                .surfaceOverlapsTruncated(overlapReport != null && overlapReport.isTruncated())
                .collisionContextXml(collisionXml)
                .build();
    }

    /**
     * Dispatches an independent {@code REVIEW} execution for an {@code IN_REVIEW} task submission,
     * strictly preventing self-review (same submitter actor or same implementation node when
     * {@code strictNodeIsolation=true}) and idempotently reusing any active review execution
     * matching {@code (taskId, submissionId, submissionDigest)}.
     */
    public ReviewDispatchResult dispatchReview(ReviewDispatchRequest request, HarnessActor actor) {
        if (request == null) {
            throw new HarnessValidationException("review dispatch request is required");
        }
        String taskId = HarnessSupport.requireText(request.getTaskId(), "taskId");
        HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, gateway.getDefaultActor());

        TaskRecord task = gateway.getTask(taskId);
        if (task == null) {
            throw new HarnessValidationException(ERROR_TASK_NOT_FOUND, "task not found: " + taskId);
        }
        if (!TaskStatus.IN_REVIEW.equals(task.getStatus())) {
            throw new HarnessConflictException(ERROR_TASK_NOT_IN_REVIEW,
                    "task must be IN_REVIEW to dispatch independent review (status=" + task.getStatus()
                            + "): " + taskId);
        }

        String submissionId = HarnessSupport.trimToNull(request.getSubmissionId());
        if (submissionId == null) {
            submissionId = HarnessSupport.trimToNull(task.getSubmissionId());
        }
        if (submissionId == null) {
            throw new HarnessValidationException(ERROR_SUBMISSION_NOT_FOUND,
                    "task has no active submission: " + taskId);
        }
        SubmissionRecord submission = gateway.getSubmission(submissionId);
        if (submission == null) {
            throw new HarnessValidationException(ERROR_SUBMISSION_NOT_FOUND,
                    "submission not found: " + submissionId);
        }
        if (!taskId.equals(submission.getTaskId())) {
            throw new HarnessValidationException("submission " + submissionId + " does not belong to task " + taskId);
        }
        if (task.getSubmissionId() != null && !submissionId.equals(task.getSubmissionId())) {
            throw new HarnessConflictException("submission is no longer current for task: " + taskId);
        }
        String submissionDigest = HarnessSupport.trimToNull(submission.getSubmissionDigest());
        if (submissionDigest == null) {
            submissionDigest = HarnessDigests.computeSubmissionDigest(submission);
        }

        String submitterKey = submission.getSubmitter() == null
                ? null : HarnessSupport.actorKey(submission.getSubmitter(), null);
        String submitterId = submission.getSubmitter() == null
                ? null : HarnessSupport.trimToNull(submission.getSubmitter().getId());
        String implExecId = HarnessSupport.trimToNull(submission.getExecutionId());
        if (implExecId == null) {
            implExecId = HarnessSupport.trimToNull(task.getLastExecutionId());
        }
        ExecutionRecord implExecution = implExecId == null ? null : gateway.getExecution(implExecId);
        String implWorkerId = resolveImplementationWorkerId(implExecution, implExecId);
        String implementationNodeId = resolveImplementationNodeId(implExecution, implWorkerId);
        String implAgentId = implExecution == null ? null : HarnessSupport.trimToNull(implExecution.getAgentId());

        // Resolve reviewer agent package & enforce explicit self-review hard block.
        String requestedReviewer = HarnessSupport.trimToNull(request.getReviewerAgentId());
        if (requestedReviewer != null) {
            if (ExecutionExclusionMatcher.sameActor(requestedReviewer, submitterKey)
                    || ExecutionExclusionMatcher.sameActor(requestedReviewer, submitterId)
                    || ExecutionExclusionMatcher.sameActor(requestedReviewer, implAgentId)
                    || ExecutionExclusionMatcher.sameActor(requestedReviewer, implWorkerId)) {
                throw new HarnessConflictException(ERROR_SELF_REVIEW_FORBIDDEN,
                        "reviewerAgentId '" + requestedReviewer + "' cannot match the implementation submitter/agent");
            }
        }
        AgentBlueprintRecord reviewerBlueprint = null;
        String resolvedReviewerAgentId = requestedReviewer;
        if (requestedReviewer != null) {
            reviewerBlueprint = gateway.getActiveAgentBlueprint(requestedReviewer);
        } else {
            reviewerBlueprint = selectEligibleReviewerPackage(
                    task.getScopeKey(), submitterKey, submitterId, implAgentId, implWorkerId);
            if (reviewerBlueprint != null) {
                resolvedReviewerAgentId = reviewerBlueprint.getName();
            }
        }

        String explicitTargetNode = HarnessSupport.trimToNull(request.getTargetNodeId());
        if (request.isStrictNodeIsolation() && implementationNodeId != null
                && explicitTargetNode != null && implementationNodeId.equals(explicitTargetNode)) {
            throw new HarnessConflictException(ERROR_SELF_REVIEW_FORBIDDEN,
                    "strictNodeIsolation forbids dispatching review to implementation node: " + implementationNodeId);
        }

        // Build required tags (default includes "review").
        List<String> tagSeed = new ArrayList<String>();
        if (request.getRequiredTags() == null || request.getRequiredTags().isEmpty()) {
            tagSeed.add(DEFAULT_REVIEW_TAG);
        } else {
            tagSeed.addAll(request.getRequiredTags());
        }
        if (reviewerBlueprint != null) {
            tagSeed.addAll(IdentityPackageService.extractAgentRequiredTags(reviewerBlueprint));
        }
        List<String> effectiveRequiredTags = IdentityPackageService.normalizeDistinctStrings(tagSeed);

        String effectiveTargetModel = HarnessSupport.trimToNull(request.getTargetModel());
        if (effectiveTargetModel == null && reviewerBlueprint != null) {
            effectiveTargetModel = HarnessSupport.trimToNull(reviewerBlueprint.getModel());
        }

        // Build excludedActors (always excludes original submitter + implementation worker/agent).
        List<String> excludedActorSeed = new ArrayList<String>();
        if (request.getExcludedActors() != null) {
            excludedActorSeed.addAll(request.getExcludedActors());
        }
        if (submitterKey != null) excludedActorSeed.add(submitterKey);
        if (submitterId != null) excludedActorSeed.add(submitterId);
        if (implWorkerId != null) excludedActorSeed.add(implWorkerId);
        if (implAgentId != null) excludedActorSeed.add(implAgentId);
        List<String> excludedActors = IdentityPackageService.normalizeDistinctStrings(excludedActorSeed);

        // Decide excludedNodeIds: always exclude impl node under strictNodeIsolation OR when another eligible node exists.
        List<String> baseExcludedNodes = IdentityPackageService.normalizeDistinctStrings(request.getExcludedNodeIds());
        List<String> excludedNodes = new ArrayList<String>(baseExcludedNodes);
        if (implementationNodeId != null && !excludedNodes.contains(implementationNodeId)) {
            if (request.isStrictNodeIsolation()) {
                excludedNodes.add(implementationNodeId);
            } else {
                List<String> probeExcluded = new ArrayList<String>(excludedNodes);
                probeExcluded.add(implementationNodeId);
                List<DispatchCandidateMatch> otherNodes = matchCandidates(DispatchCandidateQuery.builder()
                        .scopeKey(task.getScopeKey())
                        .agentId(resolvedReviewerAgentId)
                        .targetNodeId(explicitTargetNode)
                        .requiredTags(effectiveRequiredTags)
                        .excludedNodeIds(probeExcluded)
                        .staleNodeThresholdMs(request.getStaleNodeThresholdMs())
                        .build());
                if (countEligible(otherNodes) > 0) {
                    excludedNodes.add(implementationNodeId);
                }
            }
        }

        // Idempotent reuse of an already active (READY/RUNNING) REVIEW execution for the exact same digest.
        ExecutionRecord existingReview = findActiveReviewExecution(taskId, submissionId, submissionDigest);
        List<DispatchCandidateMatch> candidates = matchCandidates(DispatchCandidateQuery.builder()
                .scopeKey(task.getScopeKey())
                .agentId(resolvedReviewerAgentId)
                .targetNodeId(explicitTargetNode)
                .requiredTags(effectiveRequiredTags)
                .excludedNodeIds(excludedNodes)
                .staleNodeThresholdMs(request.getStaleNodeThresholdMs())
                .build());
        int eligibleCount = countEligible(candidates);
        if (existingReview != null) {
            return ReviewDispatchResult.builder()
                    .execution(existingReview.copy())
                    .taskId(taskId)
                    .submissionId(submissionId)
                    .submissionDigest(submissionDigest)
                    .reviewerAgentId(existingReview.getAgentId())
                    .submitterActor(submitterKey != null ? submitterKey : submitterId)
                    .implementationNodeId(implementationNodeId)
                    .excludedActors(HarnessSupport.copyList(existingReview.getExcludedActors()))
                    .excludedNodeIds(HarnessSupport.copyList(existingReview.getExcludedNodeIds()))
                    .alreadyDispatched(true)
                    .eligibleNodeCount(eligibleCount)
                    .candidates(candidates)
                    .build();
        }

        if (request.isRequireEligibleNode() && eligibleCount == 0) {
            throw new HarnessConflictException(ERROR_NO_ELIGIBLE_NODE,
                    "no eligible independent reviewer fleet node available for task " + taskId
                            + " (excludedNodes=" + excludedNodes + ", requiredTags=" + effectiveRequiredTags + ")");
        }

        String summary = HarnessSupport.trimToNull(request.getInputSummary());
        if (summary == null) {
            summary = "Independent review for task " + taskId + " submission " + submissionId
                    + " (digest=" + submissionDigest + ")";
        }

        String candidateExecutionId = HarnessSupport.valueOrGenerated(null, "exe_");
        HarnessExecutionSpec spec = HarnessExecutionSpec.builder()
                .executionId(candidateExecutionId)
                .taskId(taskId)
                .scopeKey(task.getScopeKey())
                .inputSummary(summary)
                .idempotencyKey(HarnessSupport.trimToNull(request.getIdempotencyKey()))
                .targetNodeId(explicitTargetNode)
                .requiredTags(effectiveRequiredTags)
                .targetModel(effectiveTargetModel)
                .priority(request.getPriority() != 0 ? request.getPriority() : task.getPriority())
                .executionKind(ExecutionRecord.KIND_REVIEW)
                .agentId(resolvedReviewerAgentId)
                .reviewSubmissionId(submissionId)
                .reviewSubmissionDigest(submissionDigest)
                .excludedActors(excludedActors)
                .excludedNodeIds(excludedNodes)
                .build();
        ExecutionRecord reviewExecution = gateway.createExecution(spec, effectiveActor);
        boolean alreadyDispatched = !candidateExecutionId.equals(reviewExecution.getExecutionId());
        if (alreadyDispatched) {
            return ReviewDispatchResult.builder()
                    .execution(reviewExecution)
                    .taskId(taskId)
                    .submissionId(submissionId)
                    .submissionDigest(submissionDigest)
                    .reviewerAgentId(reviewExecution.getAgentId())
                    .submitterActor(submitterKey != null ? submitterKey : submitterId)
                    .implementationNodeId(implementationNodeId)
                    .excludedActors(HarnessSupport.copyList(reviewExecution.getExcludedActors()))
                    .excludedNodeIds(HarnessSupport.copyList(reviewExecution.getExcludedNodeIds()))
                    .alreadyDispatched(true)
                    .eligibleNodeCount(eligibleCount)
                    .candidates(candidates)
                    .build();
        }

        Map<String, Object> evtPayload = new LinkedHashMap<String, Object>();
        evtPayload.put("executionId", reviewExecution.getExecutionId());
        evtPayload.put("taskId", taskId);
        evtPayload.put("submissionId", submissionId);
        evtPayload.put("submissionDigest", submissionDigest);
        evtPayload.put("reviewerAgentId", resolvedReviewerAgentId);
        evtPayload.put("submitterActor", submitterKey != null ? submitterKey : submitterId);
        evtPayload.put("implementationNodeId", implementationNodeId);
        evtPayload.put("excludedActors", excludedActors);
        evtPayload.put("excludedNodeIds", excludedNodes);
        evtPayload.put("targetNodeId", explicitTargetNode);
        evtPayload.put("requiredTags", effectiveRequiredTags);
        gateway.recordEvent("review.dispatched", reviewExecution.getExecutionId(), evtPayload, effectiveActor);

        return ReviewDispatchResult.builder()
                .execution(reviewExecution)
                .taskId(taskId)
                .submissionId(submissionId)
                .submissionDigest(submissionDigest)
                .reviewerAgentId(resolvedReviewerAgentId)
                .submitterActor(submitterKey != null ? submitterKey : submitterId)
                .implementationNodeId(implementationNodeId)
                .excludedActors(excludedActors)
                .excludedNodeIds(excludedNodes)
                .alreadyDispatched(false)
                .eligibleNodeCount(eligibleCount)
                .candidates(candidates)
                .build();
    }

    /** Atomically recovers a single disconnected/expired {@code RUNNING} execution. */
    public RecoverExecutionResult recoverExecution(RecoverExecutionRequest request, HarnessActor actor) {
        return recoveryCoordinator.recoverExecution(request, actor);
    }

    /** Atomically scans and recovers expired leases and executions on revoked/unregistered/stale nodes. */
    public RecoverDispatchReport recoverStaleDispatches(RecoverStaleRequest request, HarnessActor actor) {
        return recoveryCoordinator.recoverStaleDispatches(request, actor);
    }

    private AgentBlueprintRecord selectEligibleReviewerPackage(String scopeKey,
                                                               String submitterKey,
                                                               String submitterId,
                                                               String implAgentId,
                                                               String implWorkerId) {
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        if (normalizedScope != null) {
            AgentBlueprintRecord scoped = findFirstEligibleReviewer(
                    packageService.listActiveAgentPackages(normalizedScope),
                    submitterKey, submitterId, implAgentId, implWorkerId, false);
            if (scoped != null) {
                return scoped;
            }
            return findFirstEligibleReviewer(
                    packageService.listActiveAgentPackages(null),
                    submitterKey, submitterId, implAgentId, implWorkerId, true);
        }
        return findFirstEligibleReviewer(
                packageService.listActiveAgentPackages(null),
                submitterKey, submitterId, implAgentId, implWorkerId, false);
    }

    private static AgentBlueprintRecord findFirstEligibleReviewer(List<AgentBlueprintRecord> candidates,
                                                                  String submitterKey,
                                                                  String submitterId,
                                                                  String implAgentId,
                                                                  String implWorkerId,
                                                                  boolean tenantGlobalOnly) {
        for (AgentBlueprintRecord bp : candidates) {
            if (bp == null || !IdentityPackageService.isReviewEligible(bp)) {
                continue;
            }
            if (tenantGlobalOnly && HarnessSupport.normalizeScope(bp.getScopeKey()) != null) {
                continue;
            }
            if (ExecutionExclusionMatcher.sameActor(bp.getName(), submitterKey)
                    || ExecutionExclusionMatcher.sameActor(bp.getName(), submitterId)
                    || ExecutionExclusionMatcher.sameActor(bp.getName(), implAgentId)
                    || ExecutionExclusionMatcher.sameActor(bp.getName(), implWorkerId)) {
                continue;
            }
            return bp;
        }
        return null;
    }

    private ExecutionRecord findActiveReviewExecution(String taskId,
                                                      String submissionId,
                                                      String submissionDigest) {
        HarnessStore store = gateway.getStore();
        List<ExecutionRecord> taskExecutions = new ArrayList<ExecutionRecord>();
        if (store instanceof HarnessIncrementalStore) {
            for (HarnessEntityRecord row : ((HarnessIncrementalStore) store)
                    .listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION, taskId)) {
                ExecutionRecord exec = row == null ? null : row.decode(ExecutionRecord.class);
                if (exec != null) {
                    taskExecutions.add(exec);
                }
            }
        } else {
            for (ExecutionRecord exec : gateway.getState().getExecutions().values()) {
                if (exec != null && taskId.equals(exec.getTaskId())) {
                    taskExecutions.add(exec);
                }
            }
        }
        for (ExecutionRecord exec : taskExecutions) {
            if (exec.reviewExecution()
                    && (exec.getStatus() == ExecutionStatus.READY || exec.getStatus() == ExecutionStatus.RUNNING)
                    && submissionId.equals(HarnessSupport.trimToNull(exec.getReviewSubmissionId()))
                    && submissionDigest.equals(HarnessSupport.trimToNull(exec.getReviewSubmissionDigest()))) {
                return exec;
            }
        }
        return null;
    }

    private List<FleetNodeRecord> loadTenantNodes() {
        HarnessStore store = gateway.getStore();
        if (store instanceof HarnessIncrementalStore) {
            List<FleetNodeRecord> nodes = ((HarnessIncrementalStore) store).listNodes(null);
            return nodes == null ? Collections.<FleetNodeRecord>emptyList() : nodes;
        }
        return new ArrayList<FleetNodeRecord>(gateway.getState().getFleetNodes().values());
    }

    private Map<String, Integer> countLiveRunningExecutionsByNode() {
        Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
        HarnessStore store = gateway.getStore();
        if (store instanceof HarnessIncrementalStore) {
            List<HarnessEntityRecord> rows = ((HarnessIncrementalStore) store)
                    .listEntitiesByType(HarnessEntityIndex.TYPE_EXECUTION, null, ExecutionStatus.RUNNING.name());
            for (HarnessEntityRecord row : rows) {
                ExecutionRecord exec = row == null ? null : row.decode(ExecutionRecord.class);
                if (exec != null && exec.getStatus() == ExecutionStatus.RUNNING) {
                    String nodeId = HarnessRecoveryCoordinator.resolveExecutionNodeId(exec);
                    if (nodeId != null) {
                        Integer prev = counts.get(nodeId);
                        counts.put(nodeId, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
                    }
                }
            }
            return counts;
        }
        for (ExecutionRecord exec : gateway.getState().getExecutions().values()) {
            if (exec != null && exec.getStatus() == ExecutionStatus.RUNNING) {
                String nodeId = HarnessRecoveryCoordinator.resolveExecutionNodeId(exec);
                if (nodeId != null) {
                    Integer prev = counts.get(nodeId);
                    counts.put(nodeId, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
                }
            }
        }
        return counts;
    }

    private String resolveImplementationWorkerId(ExecutionRecord implExecution, String implExecId) {
        if (implExecution != null) {
            String direct = HarnessSupport.trimToNull(implExecution.getWorkerId());
            if (direct != null) {
                return direct;
            }
        }
        if (implExecId == null) {
            return null;
        }
        List<LeaseRecord> leases;
        HarnessStore store = gateway.getStore();
        if (store instanceof HarnessIncrementalStore) {
            leases = ((HarnessIncrementalStore) store).listLeasesByExecution(implExecId);
        } else {
            leases = new ArrayList<LeaseRecord>();
            for (LeaseRecord lease : gateway.getState().getLeases().values()) {
                if (lease != null && implExecId.equals(lease.getExecutionId())) {
                    leases.add(lease);
                }
            }
        }
        if (leases == null || leases.isEmpty()) {
            return null;
        }
        LeaseRecord latest = null;
        for (LeaseRecord lease : leases) {
            if (lease == null || HarnessSupport.trimToNull(lease.getWorkerId()) == null) {
                continue;
            }
            if (latest == null || compareLeaseRecency(lease, latest) > 0) {
                latest = lease;
            }
        }
        return latest == null ? null : HarnessSupport.trimToNull(latest.getWorkerId());
    }

    private static int compareLeaseRecency(LeaseRecord left, LeaseRecord right) {
        int tokenCmp = Long.compare(left.getFencingToken(), right.getFencingToken());
        if (tokenCmp != 0) {
            return tokenCmp;
        }
        int acqCmp = Long.compare(left.getAcquiredAtEpochMs(), right.getAcquiredAtEpochMs());
        if (acqCmp != 0) {
            return acqCmp;
        }
        return Long.compare(left.getReleasedAtEpochMs(), right.getReleasedAtEpochMs());
    }

    private static String resolveImplementationNodeId(ExecutionRecord implExecution, String implWorkerId) {
        if (implExecution != null) {
            String assigned = HarnessRecoveryCoordinator.resolveExecutionNodeId(implExecution);
            if (assigned != null) {
                return assigned;
            }
        }
        String fromWorker = ExecutionExclusionMatcher.extractNodeIdFromWorkerId(implWorkerId);
        if (fromWorker != null) {
            return fromWorker;
        }
        return implExecution == null ? null : HarnessSupport.trimToNull(implExecution.getTargetNodeId());
    }

    private static int countEligible(List<DispatchCandidateMatch> candidates) {
        int count = 0;
        for (DispatchCandidateMatch match : candidates) {
            if (match != null && match.isEligible()) {
                count++;
            }
        }
        return count;
    }
}
