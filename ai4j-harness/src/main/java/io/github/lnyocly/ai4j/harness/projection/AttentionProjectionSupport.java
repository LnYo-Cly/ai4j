package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.EscalationStatus;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FrozenTaskContract;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.ReckonStatus;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.WaitRecord;
import io.github.lnyocly.ai4j.harness.WaitStatus;
import io.github.lnyocly.ai4j.harness.WaitType;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import io.github.lnyocly.ai4j.harness.peer.ContinuationPacketRecord;
import io.github.lnyocly.ai4j.harness.runtime.RuntimeInstanceRecord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-private projection support computing {@link NeedsYouItem}, {@link AttentionSummary},
 * {@link WorkerViewModel}, and {@link FleetViewModel} from incremental store transactions.
 */
final class AttentionProjectionSupport {

    static final long DEFAULT_STALE_HEARTBEAT_MS = 120_000L;

    private AttentionProjectionSupport() {
    }

    static List<NeedsYouItem> collectNeedsYou(HarnessIncrementalStore.ReadContext ctx,
                                              HarnessContract contract,
                                              String scopeKey,
                                              long now) {
        List<NeedsYouItem> items = new ArrayList<NeedsYouItem>();
        collectOpenEscalations(ctx, scopeKey, now, items);
        collectTaskAttentionItems(ctx, contract, scopeKey, now, items);
        collectPendingHandoffs(ctx, scopeKey, now, items);
        collectFalsifiedDecisions(ctx, scopeKey, now, items);
        collectPendingNodes(ctx, scopeKey, now, items);
        Collections.sort(items, new Comparator<NeedsYouItem>() {
            @Override
            public int compare(NeedsYouItem a, NeedsYouItem b) {
                int u = a.getUrgency().ordinal() - b.getUrgency().ordinal();
                return u != 0 ? u : Long.compare(b.getWaitAgeMs(), a.getWaitAgeMs());
            }
        });
        return items;
    }

    static AttentionSummary buildAttentionSummary(HarnessIncrementalStore.ReadContext ctx,
                                                  HarnessContract contract,
                                                  String scopeKey,
                                                  long now) {
        List<NeedsYouItem> items = collectNeedsYou(ctx, contract, scopeKey, now);
        int openEscalations = 0;
        int pendingConsents = 0;
        int pendingReviews = 0;
        int pendingHandoffs = 0;
        int blockedTasks = 0;
        long oldestWaitAge = 0L;
        for (NeedsYouItem item : items) {
            if (item.getWaitAgeMs() > oldestWaitAge) {
                oldestWaitAge = item.getWaitAgeMs();
            }
            if (item.getKind() == NeedsYouItem.Kind.ESCALATION) {
                openEscalations++;
            } else if (item.getKind() == NeedsYouItem.Kind.PENDING_CONSENT) {
                pendingConsents++;
            } else if (item.getKind() == NeedsYouItem.Kind.PENDING_REVIEW) {
                pendingReviews++;
            } else if (item.getKind() == NeedsYouItem.Kind.PENDING_HANDOFF) {
                pendingHandoffs++;
            } else if (item.getKind() == NeedsYouItem.Kind.BLOCKED_TASK) {
                blockedTasks++;
            }
        }

        int openHumanWaits = 0;
        for (HarnessEntityRecord waitRow : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_WAIT, scopeKey, null)) {
            WaitRecord wait = waitRow.decode(WaitRecord.class);
            if (wait != null && wait.getStatus() == WaitStatus.OPEN
                    && (wait.getType() == WaitType.APPROVAL
                    || wait.getType() == WaitType.USER_INPUT
                    || wait.getType() == WaitType.ESCALATION)) {
                openHumanWaits++;
                long age = Math.max(0L, now - wait.getCreatedAtEpochMs());
                if (age > oldestWaitAge) {
                    oldestWaitAge = age;
                }
            }
        }

        List<Long> latencies = new ArrayList<Long>();
        for (HarnessEntityRecord escRow : ctx.listEntitiesByType(
                HarnessEntityIndex.TYPE_ESCALATION, scopeKey, null)) {
            EscalationRecord esc = escRow.decode(EscalationRecord.class);
            if (esc != null && esc.getAnsweredAtEpochMs() > 0L
                    && esc.getCreatedAtEpochMs() > 0L
                    && esc.getAnsweredAtEpochMs() >= esc.getCreatedAtEpochMs()) {
                latencies.add(Long.valueOf(esc.getAnsweredAtEpochMs() - esc.getCreatedAtEpochMs()));
            }
        }
        Collections.sort(latencies);
        long avgLatency = 0L;
        long p95Latency = 0L;
        if (!latencies.isEmpty()) {
            long sum = 0L;
            for (Long l : latencies) {
                sum += l.longValue();
            }
            avgLatency = sum / latencies.size();
            int p95Idx = Math.min(latencies.size() - 1, (int) Math.ceil(latencies.size() * 0.95d) - 1);
            p95Latency = latencies.get(Math.max(0, p95Idx)).longValue();
        }

        List<NeedsYouItem> topUrgent = items.size() > 10
                ? new ArrayList<NeedsYouItem>(items.subList(0, 10))
                : new ArrayList<NeedsYouItem>(items);
        return AttentionSummary.builder()
                .scopeKey(scopeKey)
                .totalNeedsYouCount(items.size())
                .openEscalationCount(openEscalations)
                .openHumanWaitCount(openHumanWaits)
                .pendingConsentCount(pendingConsents)
                .pendingReviewCount(pendingReviews)
                .pendingHandoffCount(pendingHandoffs)
                .blockedTaskCount(blockedTasks)
                .oldestOpenWaitAgeMs(oldestWaitAge)
                .answeredEscalationCount(latencies.size())
                .averageResponseLatencyMs(avgLatency)
                .p95ResponseLatencyMs(p95Latency)
                .computedAtEpochMs(now)
                .topUrgentItems(topUrgent)
                .build();
    }

    static List<WorkerViewModel> buildWorkers(HarnessIncrementalStore.ReadContext ctx, String scopeKey, long now) {
        Map<String, List<String>> activeExecsByWorker = new LinkedHashMap<String, List<String>>();
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_EXECUTION, scopeKey, null)) {
            ExecutionRecord exec = row.decode(ExecutionRecord.class);
            if (exec != null && (exec.getStatus() == ExecutionStatus.RUNNING
                    || exec.getStatus() == ExecutionStatus.WAITING)) {
                String w = HarnessSupport.trimToNull(exec.getWorkerId());
                if (w != null) {
                    List<String> list = activeExecsByWorker.get(w);
                    if (list == null) {
                        list = new ArrayList<String>();
                        activeExecsByWorker.put(w, list);
                    }
                    list.add(exec.getExecutionId());
                }
            }
        }

        List<WorkerViewModel> workers = new ArrayList<WorkerViewModel>();
        Set<String> seenNodeIds = new LinkedHashSet<String>();
        for (HarnessEntityRecord row : ctx.listEntitiesByType(
                HarnessEntityIndex.TYPE_RUNTIME_INSTANCE, scopeKey, null)) {
            RuntimeInstanceRecord rti = row.decode(RuntimeInstanceRecord.class);
            if (rti == null) {
                continue;
            }
            if (rti.getNodeId() != null) {
                seenNodeIds.add(rti.getNodeId());
            }
            List<String> execIds = activeExecsByWorker.get(rti.getInstanceId());
            if (execIds == null && rti.getNodeId() != null) {
                execIds = activeExecsByWorker.get(rti.getNodeId());
            }
            int activeCount = execIds != null
                    ? Math.max(rti.getActiveExecutions(), execIds.size())
                    : rti.getActiveExecutions();
            boolean stale = rti.getLastHeartbeatEpochMs() > 0L
                    && (now - rti.getLastHeartbeatEpochMs()) > DEFAULT_STALE_HEARTBEAT_MS;
            workers.add(WorkerViewModel.builder()
                    .workerId(rti.getInstanceId())
                    .instanceId(rti.getInstanceId())
                    .nodeId(rti.getNodeId())
                    .scopeKey(rti.getScopeKey())
                    .displayName(rti.getDisplayName())
                    .runtimeKind(rti.getRuntimeKind())
                    .model(rti.getModel())
                    .status(rti.getStatus() == null ? null : rti.getStatus().name())
                    .permissionMode(rti.getPermissionMode())
                    .isolationMode(rti.getIsolationMode())
                    .activeExecutions(activeCount)
                    .maxConcurrentExecutions(rti.getMaxConcurrentExecutions())
                    .lastHeartbeatEpochMs(rti.getLastHeartbeatEpochMs())
                    .stale(stale)
                    .activeExecutionIds(execIds == null ? new ArrayList<String>() : new ArrayList<String>(execIds))
                    .tags(rti.getTags() == null ? new ArrayList<String>() : new ArrayList<String>(rti.getTags()))
                    .build());
        }

        for (FleetNodeRecord node : ctx.listNodes(null)) {
            if (node == null || seenNodeIds.contains(node.getNodeId())) {
                continue;
            }
            if (scopeKey != null && !node.supportsScope(scopeKey)) {
                continue;
            }
            List<String> execIds = activeExecsByWorker.get(node.getNodeId());
            boolean stale = node.getLastHeartbeatEpochMs() > 0L
                    && (now - node.getLastHeartbeatEpochMs()) > DEFAULT_STALE_HEARTBEAT_MS;
            workers.add(WorkerViewModel.builder()
                    .workerId(node.getNodeId())
                    .nodeId(node.getNodeId())
                    .scopeKey(scopeKey)
                    .displayName(node.getDisplayName() != null ? node.getDisplayName() : node.getNodeId())
                    .runtimeKind("fleet-node")
                    .status(node.getStatus() == null ? null : node.getStatus().name())
                    .activeExecutions(Math.max(node.getActiveExecutions(), execIds == null ? 0 : execIds.size()))
                    .maxConcurrentExecutions(node.getMaxConcurrentExecutions())
                    .lastHeartbeatEpochMs(node.getLastHeartbeatEpochMs())
                    .stale(stale)
                    .activeExecutionIds(execIds == null ? new ArrayList<String>() : new ArrayList<String>(execIds))
                    .tags(node.getTags() == null ? new ArrayList<String>() : new ArrayList<String>(node.getTags()))
                    .build());
        }
        return workers;
    }

    static FleetViewModel buildFleetView(HarnessIncrementalStore.ReadContext ctx, String scopeKey, long now) {
        List<FleetNodeRecord> nodes = ctx.listNodes(null);
        int totalNodes = 0;
        int activeNodes = 0;
        int pendingApproval = 0;
        int drainingNodes = 0;
        int revokedNodes = 0;
        for (FleetNodeRecord node : nodes) {
            if (node == null || (scopeKey != null && !node.supportsScope(scopeKey))) {
                continue;
            }
            totalNodes++;
            if (node.getStatus() == FleetNodeStatus.ACTIVE) {
                activeNodes++;
            } else if (node.getStatus() == FleetNodeStatus.PENDING_APPROVAL) {
                pendingApproval++;
            } else if (node.getStatus() == FleetNodeStatus.DRAINING) {
                drainingNodes++;
            } else if (node.getStatus() == FleetNodeStatus.REVOKED) {
                revokedNodes++;
            }
        }
        List<WorkerViewModel> workers = buildWorkers(ctx, scopeKey, now);
        int totalInstances = 0;
        int readyInstances = 0;
        int busyInstances = 0;
        int totalCapacity = 0;
        int usedCapacity = 0;
        for (WorkerViewModel w : workers) {
            if (w.getInstanceId() != null) {
                totalInstances++;
                if (RuntimeInstanceRecord.Status.READY.name().equals(w.getStatus())) {
                    readyInstances++;
                } else if (RuntimeInstanceRecord.Status.BUSY.name().equals(w.getStatus())) {
                    busyInstances++;
                }
            }
            totalCapacity += Math.max(0, w.getMaxConcurrentExecutions());
            usedCapacity += Math.max(0, w.getActiveExecutions());
        }
        return FleetViewModel.builder()
                .scopeKey(scopeKey)
                .totalNodes(totalNodes)
                .activeNodes(activeNodes)
                .pendingApprovalNodes(pendingApproval)
                .drainingNodes(drainingNodes)
                .revokedNodes(revokedNodes)
                .totalRuntimeInstances(totalInstances)
                .readyRuntimeInstances(readyInstances)
                .busyRuntimeInstances(busyInstances)
                .totalCapacitySlots(totalCapacity)
                .usedCapacitySlots(usedCapacity)
                .projectedAtEpochMs(now)
                .workers(workers)
                .build();
    }

    private static void collectOpenEscalations(HarnessIncrementalStore.ReadContext ctx,
                                               String scopeKey,
                                               long now,
                                               List<NeedsYouItem> items) {
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_ESCALATION, scopeKey, null)) {
            EscalationRecord esc = row.decode(EscalationRecord.class);
            if (esc != null && esc.getStatus() == EscalationStatus.OPEN) {
                items.add(NeedsYouItem.builder()
                        .itemId("ny_esc_" + esc.getEscalationId())
                        .kind(NeedsYouItem.Kind.ESCALATION)
                        .urgency(NeedsYouItem.Urgency.CRITICAL)
                        .scopeKey(esc.getScopeKey())
                        .taskId(esc.getTaskId())
                        .executionId(esc.getExecutionId())
                        .entityRef(esc.getEscalationId())
                        .title("Escalation: " + esc.getQuestion())
                        .reason(esc.getReason() != null ? esc.getReason() : esc.getQuestion())
                        .recommendedAction("Answer escalation " + esc.getEscalationId())
                        .waitingSinceEpochMs(esc.getCreatedAtEpochMs())
                        .waitAgeMs(Math.max(0L, now - esc.getCreatedAtEpochMs()))
                        .build());
            }
        }
    }

    private static void collectTaskAttentionItems(HarnessIncrementalStore.ReadContext ctx,
                                                  HarnessContract contract,
                                                  String scopeKey,
                                                  long now,
                                                  List<NeedsYouItem> items) {
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_TASK, scopeKey, null)) {
            TaskRecord task = row.decode(TaskRecord.class);
            if (task == null || task.getStatus() == TaskStatus.DONE || task.getStatus() == TaskStatus.CANCELLED) {
                continue;
            }
            List<SubmissionRecord> submissions = HarnessProjectionService.decodeList(
                    ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_SUBMISSION, task.getTaskId()),
                    SubmissionRecord.class);
            SubmissionRecord latestSub = HarnessProjectionService.selectLatestSubmission(submissions, task.getSubmissionId());
            if (latestSub != null) {
                List<ExecutionReviewRecord> reviews = HarnessProjectionService.decodeList(
                        ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_EXECUTION_REVIEW, task.getTaskId()),
                        ExecutionReviewRecord.class);
                List<ContentPinnedConsentRecord> consents = HarnessProjectionService.decodeList(
                        ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_CONSENT, task.getTaskId()),
                        ContentPinnedConsentRecord.class);
                FrozenTaskContract frozen = task.getFrozenContract();
                boolean reviewReq = frozen != null ? frozen.isApprovedReviewRequired()
                        : (contract != null && contract.requiresApprovedReview(task, latestSub));
                boolean consentReq = frozen != null ? frozen.isContentPinnedConsentRequired()
                        : (contract != null && contract.requiresContentPinnedConsent(task, latestSub));
                if (reviewReq && !CapabilityEvaluator.hasApprovedReview(latestSub, reviews)) {
                    items.add(NeedsYouItem.builder()
                            .itemId("ny_rev_" + latestSub.getSubmissionId())
                            .kind(NeedsYouItem.Kind.PENDING_REVIEW)
                            .urgency(NeedsYouItem.Urgency.HIGH)
                            .scopeKey(task.getScopeKey())
                            .workId(task.getWorkId())
                            .taskId(task.getTaskId())
                            .executionId(latestSub.getExecutionId())
                            .entityRef(latestSub.getSubmissionId())
                            .title("Review needed: " + task.getTitle())
                            .reason("Submission " + latestSub.getSubmissionId() + " awaits independent review.")
                            .recommendedAction("Record review for submission " + latestSub.getSubmissionId())
                            .waitingSinceEpochMs(latestSub.getCreatedAtEpochMs())
                            .waitAgeMs(Math.max(0L, now - latestSub.getCreatedAtEpochMs()))
                            .build());
                } else if (consentReq && !CapabilityEvaluator.hasMatchingConsent(latestSub, consents)) {
                    items.add(NeedsYouItem.builder()
                            .itemId("ny_con_" + latestSub.getSubmissionId())
                            .kind(NeedsYouItem.Kind.PENDING_CONSENT)
                            .urgency(NeedsYouItem.Urgency.HIGH)
                            .scopeKey(task.getScopeKey())
                            .workId(task.getWorkId())
                            .taskId(task.getTaskId())
                            .executionId(latestSub.getExecutionId())
                            .entityRef(latestSub.getSubmissionId())
                            .title("Human consent needed: " + task.getTitle())
                            .reason("Submission " + latestSub.getSubmissionId() + " requires human content-pinned consent.")
                            .recommendedAction("Grant consent bound to digest " + latestSub.getSubmissionDigest())
                            .waitingSinceEpochMs(latestSub.getCreatedAtEpochMs())
                            .waitAgeMs(Math.max(0L, now - latestSub.getCreatedAtEpochMs()))
                            .build());
                }
            }
            if (task.getStatus() == TaskStatus.BLOCKED) {
                items.add(NeedsYouItem.builder()
                        .itemId("ny_blk_" + task.getTaskId())
                        .kind(NeedsYouItem.Kind.BLOCKED_TASK)
                        .urgency(NeedsYouItem.Urgency.NORMAL)
                        .scopeKey(task.getScopeKey())
                        .workId(task.getWorkId())
                        .taskId(task.getTaskId())
                        .entityRef(task.getTaskId())
                        .title("Blocked task: " + task.getTitle())
                        .reason(task.getBlockedReason() != null ? task.getBlockedReason() : "Task is BLOCKED")
                        .recommendedAction("Inspect explain(" + task.getTaskId() + ") and unblock dependencies")
                        .waitingSinceEpochMs(task.getUpdatedAtEpochMs())
                        .waitAgeMs(Math.max(0L, now - task.getUpdatedAtEpochMs()))
                        .build());
            }
        }
    }

    private static void collectPendingHandoffs(HarnessIncrementalStore.ReadContext ctx,
                                               String scopeKey,
                                               long now,
                                               List<NeedsYouItem> items) {
        for (HarnessEntityRecord row : ctx.listEntitiesByType(
                HarnessEntityIndex.TYPE_CONTINUATION_PACKET, scopeKey, null)) {
            ContinuationPacketRecord pkt = row.decode(ContinuationPacketRecord.class);
            if (pkt != null && pkt.getStatus() == ContinuationPacketRecord.Status.HANDOFF_PENDING) {
                items.add(NeedsYouItem.builder()
                        .itemId("ny_hnd_" + pkt.getPacketId())
                        .kind(NeedsYouItem.Kind.PENDING_HANDOFF)
                        .urgency(NeedsYouItem.Urgency.HIGH)
                        .scopeKey(pkt.getScopeKey())
                        .taskId(pkt.getTaskId())
                        .executionId(pkt.getExecutionId())
                        .entityRef(pkt.getPacketId())
                        .title("Pending peer handoff: " + pkt.getExecutionId())
                        .reason(pkt.getSummary() != null ? pkt.getSummary() : "Awaiting handoff acceptance")
                        .recommendedAction("Accept handoff packet " + pkt.getPacketId())
                        .waitingSinceEpochMs(pkt.getCreatedAtEpochMs())
                        .waitAgeMs(Math.max(0L, now - pkt.getCreatedAtEpochMs()))
                        .build());
            }
        }
    }

    private static void collectFalsifiedDecisions(HarnessIncrementalStore.ReadContext ctx,
                                                  String scopeKey,
                                                  long now,
                                                  List<NeedsYouItem> items) {
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_DECISION, scopeKey, null)) {
            DecisionRecord dec = row.decode(DecisionRecord.class);
            if (dec != null && dec.getReckonStatus() == ReckonStatus.FALSIFIED) {
                long since = dec.getReckonedAtEpochMs() > 0L ? dec.getReckonedAtEpochMs() : dec.getCreatedAtEpochMs();
                items.add(NeedsYouItem.builder()
                        .itemId("ny_dec_" + dec.getDecisionId())
                        .kind(NeedsYouItem.Kind.FALSIFIED_DECISION)
                        .urgency(NeedsYouItem.Urgency.NORMAL)
                        .scopeKey(dec.getScopeKey())
                        .taskId(dec.getTaskId())
                        .entityRef(dec.getDecisionId())
                        .title("Falsified decision: " + dec.getQuestion())
                        .reason(dec.getReckonSummary() != null ? dec.getReckonSummary() : "Decision was falsified")
                        .recommendedAction("Amend or supersede decision " + dec.getDecisionId())
                        .waitingSinceEpochMs(since)
                        .waitAgeMs(Math.max(0L, now - since))
                        .build());
            }
        }
    }

    private static void collectPendingNodes(HarnessIncrementalStore.ReadContext ctx,
                                            String scopeKey,
                                            long now,
                                            List<NeedsYouItem> items) {
        for (FleetNodeRecord node : ctx.listNodes(FleetNodeStatus.PENDING_APPROVAL.name())) {
            if (node != null && (scopeKey == null || node.supportsScope(scopeKey))) {
                items.add(NeedsYouItem.builder()
                        .itemId("ny_node_" + node.getNodeId())
                        .kind(NeedsYouItem.Kind.PENDING_NODE_APPROVAL)
                        .urgency(NeedsYouItem.Urgency.HIGH)
                        .scopeKey(scopeKey)
                        .entityRef(node.getNodeId())
                        .title("Fleet node pending approval: " + node.getNodeId())
                        .reason("Node " + node.getNodeId() + " requested fleet onboarding.")
                        .recommendedAction("Approve or revoke fleet node " + node.getNodeId())
                        .waitingSinceEpochMs(node.getJoinedAtEpochMs())
                        .waitAgeMs(Math.max(0L, now - node.getJoinedAtEpochMs()))
                        .build());
            }
        }
    }
}
