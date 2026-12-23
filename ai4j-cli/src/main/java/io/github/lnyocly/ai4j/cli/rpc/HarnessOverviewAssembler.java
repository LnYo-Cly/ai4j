package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.*;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsProviderRecord;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsSettingsRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.OrphanHandoffExport;
import io.github.lnyocly.ai4j.harness.projection.EvidenceViewModel;
import io.github.lnyocly.ai4j.harness.projection.HarnessProjectionService;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Single-read-transaction, pre-indexed overview projection assembler for
 * {@link HarnessControlPlaneService#overview(String)}.
 *
 * <p>Replaces monolithic {@code gateway.getState()} dumps, redundant per-entity SQL
 * transactions, N+1 {@code getWorkProgress} loops, and O(T*(S+R+E+X+C)) scans with
 * one consolidated read transaction plus O(N) hash-index enrichment and bounded
 * reverse-tail event queries ({@code ORDER BY seq DESC LIMIT 400}).</p>
 */
final class HarnessOverviewAssembler {

    private static final int OVERVIEW_EVENT_LIMIT = 400;
    private static final int MAX_SCHEDULE_RUNS = 60;

    private HarnessOverviewAssembler() {
    }

    static Map<String, Object> buildOverview(final HarnessControlPlaneService cp, String actorId) {
        final String effectiveActor = safeTrim(actorId) == null ? "owner" : safeTrim(actorId);
        final HarnessCommandGateway gateway = cp.getGateway();
        final String scopeKey = cp.getScopeKey();

        final OverviewSnapshot snap = gateway.incrementalStore().inReadTransaction(ctx -> loadSnapshot(ctx, scopeKey));
        final SupervisoryAgenda agenda = gateway.projectAgenda(effectiveActor, scopeKey);
        final Map<String, EvidenceViewModel> evidenceViews = HarnessEvidenceDaSupport.indexByEvidenceId(
                new HarnessProjectionService(gateway).listEvidence(scopeKey, null));

        final List<HarnessEventRecord> rawEvents = new ArrayList<HarnessEventRecord>(snap.latestEvents);
        Collections.reverse(rawEvents);

        // Pre-index all related collections once in O(N) for O(1) per-task/work/escalation/decision lookup
        final Map<String, TaskRecord> tasksById = indexTasksById(snap.tasks);
        final Map<String, List<TaskRecord>> tasksByWorkId = indexTasksByWorkId(snap.tasks);
        final Map<String, ExecutionRecord> execsById = indexExecutionsById(snap.executions);
        final Map<String, List<ExecutionRecord>> execsByTask = indexExecutionsByTask(snap.executions);
        final Map<String, SubmissionRecord> subsById = indexSubmissionsById(snap.submissions);
        final Map<String, List<SubmissionRecord>> subsByTask = indexSubmissionsByTask(snap.submissions);
        final Map<String, List<ExecutionReviewRecord>> reviewsBySub = indexReviewsBySubmission(snap.reviews);
        final Map<String, List<ExecutionReviewRecord>> reviewsByTask = indexReviewsByTask(snap.reviews);
        final Map<String, List<EvidenceRecord>> evidenceByTask = indexEvidenceByTask(snap.evidence);
        final Set<String> approvedConsentSubIds = indexApprovedConsentSubmissionIds(snap.consents);

        List<Map<String, Object>> projectedEvents = projectEventsForUi(
                rawEvents, tasksById, execsById, subsById, snap.reviews, snap.consents);

        Map<String, Object> workProgress = new LinkedHashMap<String, Object>();
        for (WorkRecord w : snap.works) {
            if (w == null || w.getWorkId() == null) {
                continue;
            }
            WorkProgress wp = computeWorkProgress(w, tasksById, snap.extraWorkTasksById);
            workProgress.put(w.getWorkId(), enrichWorkProgress(w, wp, tasksById, tasksByWorkId));
        }

        List<Map<String, Object>> enrichedTasks = enrichTasksForUi(
                cp.getWorkspacePath(), cp.getStoreDir(), snap.tasks,
                execsById, execsByTask, subsById, subsByTask, reviewsBySub, reviewsByTask, evidenceByTask);
        List<Map<String, Object>> builtinPresets = BuiltinHarnessPresets.listSummaries();
        List<Map<String, Object>> builtinVerticals =
                HarnessControlPlaneStoreSupport.buildBuiltinVerticalCatalog(HarnessControlPlaneService.DEFAULT_VERTICALS);

        int activeTasks = 0;
        int inReviewTasks = 0;
        int doneTasks = 0;
        int pendingConsentCount = 0;
        for (TaskRecord t : snap.tasks) {
            if (t.getStatus() == TaskStatus.ACTIVE || t.getStatus() == TaskStatus.PLANNED) {
                activeTasks++;
            } else if (t.getStatus() == TaskStatus.IN_REVIEW) {
                inReviewTasks++;
                if (t.getSubmissionId() != null && !approvedConsentSubIds.contains(t.getSubmissionId())) {
                    pendingConsentCount++;
                }
            } else if (t.getStatus() == TaskStatus.DONE) {
                doneTasks++;
            }
        }
        int awaitingRulingCount = (agenda == null || agenda.getAwaitingRuling() == null)
                ? 0 : agenda.getAwaitingRuling().size();

        Map<String, Object> stats = new LinkedHashMap<String, Object>();
        stats.put("totalTasks", snap.tasks.size());
        stats.put("activeTasks", activeTasks);
        stats.put("inReviewTasks", inReviewTasks);
        stats.put("doneTasks", doneTasks);
        stats.put("awaitingRuling", Math.max(awaitingRulingCount, pendingConsentCount));
        stats.put("openEscalations", countOpenEscalations(snap.escalations));
        stats.put("facts", snap.facts.size());
        stats.put("decisions", snap.decisions.size());
        stats.put("evidence", snap.evidence.size());
        stats.put("fleetNodes", snap.fleetNodes.size());
        stats.put("remoteConnections", cp.getRemoteNodeCount() + 1);
        stats.put("blueprints", snap.blueprints.size());
        stats.put("squadRuns", snap.squadRuns.size());
        stats.put("schedules", snap.schedules.size());
        stats.put("learnedRules", snap.learnedRules.size());
        stats.put("presets", builtinPresets.size());
        stats.put("verticals", builtinVerticals.size());
        stats.put("stateVersion", snap.stateVersion);
        stats.put("writerEpoch", snap.fence == null ? 0L : snap.fence.getEpoch());

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("harnessId", snap.harnessId);
        out.put("scopeKey", scopeKey);
        out.put("activeTaskId", cp.getActiveTaskId());
        out.put("activeExecutionId", cp.getActiveExecutionId());
        out.put("closeoutSettings", cp.getCloseoutSettings());
        out.put("activeGoal", cp.getActiveGoal());
        out.put("verticals", HarnessControlPlaneService.DEFAULT_VERTICALS);
        out.put("verticalCatalog", builtinVerticals);
        out.put("presets", builtinPresets);
        out.put("stats", stats);
        out.put("agenda", toPlainObject(agenda));
        out.put("tasks", enrichedTasks);
        out.put("executions", toPlainObject(snap.executions));
        out.put("submissions", toPlainObject(snap.submissions));
        out.put("executionReviews", toPlainObject(snap.reviews));
        out.put("consents", toPlainObject(snap.consents));
        out.put("escalations", HarnessPrimarySessionSupport.enrichEscalationsIndexed(
                snap.escalations, tasksById, execsById, execsByTask));
        out.put("facts", toPlainObject(snap.facts));
        out.put("decisions", HarnessPrimarySessionSupport.enrichDecisionsIndexed(
                snap.decisions, tasksById, execsById, execsByTask));
        List<Map<String, Object>> evidenceWire = toWireList(snap.evidence);
        HarnessEvidenceDaSupport.attach(evidenceWire, evidenceViews);
        out.put("evidence", evidenceWire);
        out.put("relations", toPlainObject(snap.relations));
        out.put("works", toPlainObject(snap.works));
        out.put("workProgress", workProgress);
        out.put("todos", toPlainObject(snap.todos));
        out.put("agentBlueprints", toPlainObject(snap.blueprints));
        out.put("squadRuns", toPlainObject(snap.squadRuns));
        out.put("schedules", toPlainObject(snap.schedules));
        out.put("scheduleRuns", toPlainObject(snap.scheduleRuns));
        out.put("learnedRules", toPlainObject(snap.learnedRules));
        out.put("fleetNodes", toPlainObject(snap.fleetNodes));
        out.put("orphans", toPlainObject(snap.orphans));
        out.put("remoteNodes", cp.listAllNodesWithLocal());
        out.put("events", projectedEvents);
        out.put("storage", cp.storageStatus());
        cp.getDecisionsRuntime().enrichOverview(out, snap.decisionsSettings, snap.decisionsProviders, rawEvents);
        HarnessOverlapBridgeSupport.enrichOverview(out, agenda);
        return out;
    }

    static List<Map<String, Object>> enrichTasksForUi(final HarnessCommandGateway gateway,
                                                      final Path workspacePath,
                                                      final Path storeDir,
                                                      final String scopeKey,
                                                      final List<TaskRecord> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return new ArrayList<Map<String, Object>>();
        }
        final Set<String> taskIds = new LinkedHashSet<String>(tasks.size() * 2);
        for (TaskRecord t : tasks) {
            if (t != null && t.getTaskId() != null) {
                taskIds.add(t.getTaskId());
            }
        }
        TaskEnrichBatch batch = gateway.incrementalStore().inReadTransaction(ctx -> {
            List<ExecutionRecord> execs = filterByScopeMatch(
                    decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_EXECUTION, null, null), ExecutionRecord.class),
                    scopeKey, ExecutionRecord::getScopeKey);
            List<SubmissionRecord> subs = new ArrayList<SubmissionRecord>();
            for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_SUBMISSION, null, null)) {
                if (row != null && row.getTaskId() != null && taskIds.contains(row.getTaskId())) {
                    SubmissionRecord sub = row.decode(SubmissionRecord.class);
                    if (sub != null) subs.add(sub);
                }
            }
            List<ExecutionReviewRecord> reviews = filterByScopeMatch(
                    decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_EXECUTION_REVIEW, null, null), ExecutionReviewRecord.class),
                    scopeKey, ExecutionReviewRecord::getScopeKey);
            List<EvidenceRecord> evidence = filterVisibleScope(
                    decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_EVIDENCE, scopeKey, null), EvidenceRecord.class),
                    scopeKey, EvidenceRecord::getScopeKey);
            return new TaskEnrichBatch(execs, subs, reviews, evidence);
        });
        return enrichTasksForUi(
                workspacePath, storeDir, tasks,
                indexExecutionsById(batch.executions), indexExecutionsByTask(batch.executions),
                indexSubmissionsById(batch.submissions), indexSubmissionsByTask(batch.submissions),
                indexReviewsBySubmission(batch.reviews), indexReviewsByTask(batch.reviews),
                indexEvidenceByTask(batch.evidence));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> enrichTasksForUi(Path workspacePath,
                                                              Path storeDir,
                                                              List<TaskRecord> tasks,
                                                              Map<String, ExecutionRecord> execsById,
                                                              Map<String, List<ExecutionRecord>> execsByTask,
                                                              Map<String, SubmissionRecord> subsById,
                                                              Map<String, List<SubmissionRecord>> subsByTask,
                                                              Map<String, List<ExecutionReviewRecord>> reviewsBySub,
                                                              Map<String, List<ExecutionReviewRecord>> reviewsByTask,
                                                              Map<String, List<EvidenceRecord>> evidenceByTask) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(tasks.size());
        Path tasksRoot = storeDir.resolve("tasks");
        boolean tasksRootExists = Files.isDirectory(tasksRoot);
        for (TaskRecord t : tasks) {
            if (t == null) {
                continue;
            }
            Object plain = toPlainObject(t);
            Map<String, Object> item = plain instanceof Map
                    ? new LinkedHashMap<String, Object>((Map<String, Object>) plain)
                    : new LinkedHashMap<String, Object>();
            if (tasksRootExists && t.getTaskId() != null) {
                Path taskDir = resolveBuiltinTaskDir(storeDir, t.getTaskId());
                if (Files.isDirectory(taskDir)) {
                    item.put("packagePath", workspacePath.relativize(taskDir).toString().replace('\\', '/'));
                    List<String> artifactNames = listTaskArtifactNames(taskDir);
                    if (!artifactNames.isEmpty()) item.put("artifactNames", artifactNames);
                }
            }
            MultiWorkspaceInboxAggregator.applyTaskGovernanceFieldsIndexed(
                    item, t, subsById, subsByTask, reviewsBySub, reviewsByTask, evidenceByTask);
            HarnessPrimarySessionSupport.applyPrimarySessionField(
                    item, HarnessPrimarySessionSupport.resolveForTaskIndexed(t, null, execsById, execsByTask));
            list.add(item);
        }
        return list;
    }

    private static OverviewSnapshot loadSnapshot(HarnessIncrementalStore.ReadContext ctx, String scopeKey) {
        OverviewSnapshot snap = new OverviewSnapshot();
        snap.harnessId = ctx.getHarnessId();
        snap.stateVersion = ctx.currentStateVersion();
        snap.fence = ctx.currentWriterEpoch();

        snap.tasks = filterVisibleScope(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_TASK, scopeKey, null), TaskRecord.class),
                scopeKey, TaskRecord::getScopeKey);
        Set<String> scopeTaskIds = new LinkedHashSet<String>(snap.tasks.size() * 2);
        for (TaskRecord t : snap.tasks) {
            if (t.getTaskId() != null) scopeTaskIds.add(t.getTaskId());
        }

        snap.executions = filterByScopeMatch(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_EXECUTION, null, null), ExecutionRecord.class),
                scopeKey, ExecutionRecord::getScopeKey);
        Collections.sort(snap.executions, (a, b) -> Long.compare(b.getUpdatedAtEpochMs(), a.getUpdatedAtEpochMs()));

        snap.submissions = new ArrayList<SubmissionRecord>();
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_SUBMISSION, null, null)) {
            if (row != null && row.getTaskId() != null && scopeTaskIds.contains(row.getTaskId())) {
                SubmissionRecord s = row.decode(SubmissionRecord.class);
                if (s != null) snap.submissions.add(s);
            }
        }
        Collections.sort(snap.submissions, (a, b) -> Long.compare(b.getCreatedAtEpochMs(), a.getCreatedAtEpochMs()));

        snap.reviews = filterByScopeMatch(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_EXECUTION_REVIEW, null, null), ExecutionReviewRecord.class),
                scopeKey, ExecutionReviewRecord::getScopeKey);
        Collections.sort(snap.reviews, (a, b) -> Long.compare(b.getCreatedAtEpochMs(), a.getCreatedAtEpochMs()));

        snap.consents = filterByScopeMatch(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_CONSENT, null, null), ContentPinnedConsentRecord.class),
                scopeKey, ContentPinnedConsentRecord::getScopeKey);
        Collections.sort(snap.consents, (a, b) -> Long.compare(b.getConsentedAtEpochMs(), a.getConsentedAtEpochMs()));

        snap.escalations = filterVisibleScope(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_ESCALATION, scopeKey, null), EscalationRecord.class),
                scopeKey, EscalationRecord::getScopeKey);
        snap.facts = filterVisibleScope(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_FACT, scopeKey, null), FactRecord.class),
                scopeKey, FactRecord::getScopeKey);
        snap.decisions = filterVisibleScope(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_DECISION, scopeKey, null), DecisionRecord.class),
                scopeKey, DecisionRecord::getScopeKey);
        snap.evidence = filterVisibleScope(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_EVIDENCE, scopeKey, null), EvidenceRecord.class),
                scopeKey, EvidenceRecord::getScopeKey);

        snap.relations = new ArrayList<RelationRecord>();
        for (RelationRecord r : ctx.listRelations(scopeKey)) {
            if (r != null && HarnessSupport.visibleScope(r.getScopeKey(), scopeKey)) {
                snap.relations.add(r);
            }
        }

        snap.works = filterByScopeMatch(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_WORK, null, null), WorkRecord.class),
                scopeKey, WorkRecord::getScopeKey);
        for (WorkRecord w : snap.works) {
            if (w.getTaskIds() == null) continue;
            for (String tid : w.getTaskIds()) {
                if (tid != null && !scopeTaskIds.contains(tid) && !snap.extraWorkTasksById.containsKey(tid)) {
                    TaskRecord extra = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, tid, TaskRecord.class);
                    if (extra != null) {
                        snap.extraWorkTasksById.put(tid, extra);
                    }
                }
            }
        }

        snap.todos = filterByScopeMatch(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_TODO, null, null), TodoRecord.class),
                scopeKey, TodoRecord::getScopeKey);
        snap.blueprints = filterByScopeMatch(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_AGENT_BLUEPRINT, null, null), AgentBlueprintRecord.class),
                scopeKey, AgentBlueprintRecord::getScopeKey);
        snap.squadRuns = filterByScopeMatch(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_SQUAD_RUN, null, null), SquadRunRecord.class),
                scopeKey, SquadRunRecord::getScopeKey);
        snap.schedules = filterByScopeMatch(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_SCHEDULE, null, null), ScheduleRecord.class),
                scopeKey, ScheduleRecord::getScopeKey);

        List<ScheduleRunRecord> allScheduleRuns = filterByScopeMatch(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_SCHEDULE_RUN, null, null), ScheduleRunRecord.class),
                scopeKey, ScheduleRunRecord::getScopeKey);
        Collections.sort(allScheduleRuns, (a, b) -> Long.compare(b.getCreatedAtEpochMs(), a.getCreatedAtEpochMs()));
        snap.scheduleRuns = allScheduleRuns.size() > MAX_SCHEDULE_RUNS
                ? new ArrayList<ScheduleRunRecord>(allScheduleRuns.subList(0, MAX_SCHEDULE_RUNS))
                : allScheduleRuns;

        snap.learnedRules = filterByScopeMatch(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_RULE, null, null), HarnessRule.class),
                scopeKey, HarnessRule::getScopeKey);

        snap.fleetNodes = new ArrayList<FleetNodeRecord>();
        for (FleetNodeRecord n : ctx.listNodes(null)) {
            if (n != null) {
                FleetNodeRecord sanitized = n.copy();
                sanitized.setCredentialToken(sanitized.getCredentialToken() == null ? null : "***");
                snap.fleetNodes.add(sanitized);
            }
        }

        snap.orphans = filterVisibleScope(
                decodeRows(ctx.listEntitiesByType(HarnessEntityIndex.TYPE_ORPHAN_EXPORT, null, null), OrphanHandoffExport.class),
                scopeKey, OrphanHandoffExport::getScopeKey);

        DecisionsSettingsRecord loadedSettings = ctx.getEntityAs(
                HarnessEntityIndex.TYPE_DECISIONS_SETTINGS,
                DecisionsSettingsRecord.SINGLETON_ENTITY_ID,
                DecisionsSettingsRecord.class);
        snap.decisionsSettings = loadedSettings == null ? DecisionsSettingsRecord.defaults() : loadedSettings.copy();
        snap.decisionsProviders = decodeRows(
                ctx.listEntitiesByType(HarnessEntityIndex.TYPE_DECISIONS_PROVIDER, null, null),
                DecisionsProviderRecord.class);
        snap.latestEvents = ctx.listLatestEvents(OVERVIEW_EVENT_LIMIT);
        return snap;
    }

    private static WorkProgress computeWorkProgress(WorkRecord work,
                                                    Map<String, TaskRecord> tasksById,
                                                    Map<String, TaskRecord> extraWorkTasksById) {
        int total = 0;
        int done = 0;
        int active = 0;
        int blocked = 0;
        int inReview = 0;
        int cancelled = 0;
        if (work.getTaskIds() != null) {
            for (String taskId : work.getTaskIds()) {
                TaskRecord task = tasksById.get(taskId);
                if (task == null) {
                    task = extraWorkTasksById.get(taskId);
                }
                if (task == null) continue;
                total++;
                if (task.getStatus() == TaskStatus.DONE) done++;
                else if (task.getStatus() == TaskStatus.CANCELLED) cancelled++;
                else if (task.getStatus() == TaskStatus.BLOCKED) blocked++;
                else if (task.getStatus() == TaskStatus.IN_REVIEW) inReview++;
                else active++;
            }
        }
        boolean allDone = total > 0 && done + cancelled == total && done > 0;
        WorkStatus computedStatus = allDone ? WorkStatus.DONE : work.getStatus();
        return WorkProgress.builder()
                .workId(work.getWorkId()).status(computedStatus).totalTasks(total).doneTasks(done)
                .activeTasks(active).blockedTasks(blocked).inReviewTasks(inReview)
                .cancelledTasks(cancelled).allDone(allDone).build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> enrichWorkProgress(WorkRecord work,
                                                          WorkProgress wp,
                                                          Map<String, TaskRecord> tasksById,
                                                          Map<String, List<TaskRecord>> tasksByWorkId) {
        Object plain = toPlainObject(wp);
        Map<String, Object> m = plain instanceof Map
                ? new LinkedHashMap<String, Object>((Map<String, Object>) plain)
                : new LinkedHashMap<String, Object>();
        int total = wp.getTotalTasks();
        int done = wp.getDoneTasks();
        int active = wp.getActiveTasks();
        int inReview = wp.getInReviewTasks();
        int blocked = wp.getBlockedTasks();
        int cancelled = wp.getCancelledTasks();
        int planned = Math.max(0, total - done - active - inReview - blocked - cancelled);
        m.put("executingTasks", Integer.valueOf(active));
        m.put("pendingTasks", Integer.valueOf(inReview));
        m.put("plannedTasks", Integer.valueOf(planned));
        m.put("completionRatio", Double.valueOf(total > 0 ? ((double) done / (double) total) : 0.0d));
        long lastActivity = work.getUpdatedAtEpochMs();
        List<TaskRecord> directTasks = tasksByWorkId.get(work.getWorkId());
        if (directTasks != null) {
            for (TaskRecord t : directTasks) {
                lastActivity = Math.max(lastActivity, t.getUpdatedAtEpochMs());
            }
        }
        if (work.getTaskIds() != null) {
            for (String tid : work.getTaskIds()) {
                TaskRecord t = tasksById.get(tid);
                if (t != null) {
                    lastActivity = Math.max(lastActivity, t.getUpdatedAtEpochMs());
                }
            }
        }
        if (lastActivity > 0L) {
            m.put("lastActivityAtEpochMs", Long.valueOf(lastActivity));
        }
        return m;
    }

    private static List<Map<String, Object>> projectEventsForUi(List<HarnessEventRecord> events,
                                                                Map<String, TaskRecord> tasksById,
                                                                Map<String, ExecutionRecord> execsById,
                                                                Map<String, SubmissionRecord> subsById,
                                                                List<ExecutionReviewRecord> reviews,
                                                                List<ContentPinnedConsentRecord> consents) {
        Map<String, String> reviewToTask = new LinkedHashMap<String, String>();
        for (ExecutionReviewRecord r : reviews) {
            if (r != null && r.getReviewId() != null && r.getSubmissionId() != null) {
                SubmissionRecord s = subsById.get(r.getSubmissionId());
                if (s != null && s.getTaskId() != null) reviewToTask.put(r.getReviewId(), s.getTaskId());
            }
        }
        Map<String, String> consentToTask = new LinkedHashMap<String, String>();
        for (ContentPinnedConsentRecord c : consents) {
            if (c != null && c.getConsentId() != null && c.getSubmissionId() != null) {
                SubmissionRecord s = subsById.get(c.getSubmissionId());
                if (s != null && s.getTaskId() != null) consentToTask.put(c.getConsentId(), s.getTaskId());
            }
        }

        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(events.size());
        for (HarnessEventRecord ev : events) {
            if (ev == null) continue;
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("eventId", ev.getEventId());
            item.put("sequence", Long.valueOf(ev.getSequence()));
            item.put("type", ev.getEventType());
            item.put("eventType", ev.getEventType());
            item.put("timestampEpochMs", Long.valueOf(ev.getTimestampEpochMs()));
            item.put("createdAtEpochMs", Long.valueOf(ev.getTimestampEpochMs()));
            if (ev.getActor() != null && !ev.getActor().trim().isEmpty()) {
                item.put("actor", ev.getActor());
                item.put("actorLabel", ev.getActor());
            }
            String rawEntityId = ev.getEntityId();
            String resolvedTaskId = null;
            if (rawEntityId != null) {
                if (tasksById.containsKey(rawEntityId)) {
                    resolvedTaskId = rawEntityId;
                } else if (execsById.containsKey(rawEntityId)) {
                    resolvedTaskId = execsById.get(rawEntityId).getTaskId();
                } else if (subsById.containsKey(rawEntityId)) {
                    resolvedTaskId = subsById.get(rawEntityId).getTaskId();
                } else if (reviewToTask.containsKey(rawEntityId)) {
                    resolvedTaskId = reviewToTask.get(rawEntityId);
                } else if (consentToTask.containsKey(rawEntityId)) {
                    resolvedTaskId = consentToTask.get(rawEntityId);
                }
            }
            if (resolvedTaskId == null && ev.getPayload() != null) {
                Object ptid = ev.getPayload().get("taskId");
                if (ptid != null && !String.valueOf(ptid).trim().isEmpty()) {
                    resolvedTaskId = String.valueOf(ptid).trim();
                } else {
                    Object psid = ev.getPayload().get("submissionId");
                    SubmissionRecord sub = psid == null ? null : subsById.get(String.valueOf(psid));
                    if (sub != null && sub.getTaskId() != null) {
                        resolvedTaskId = sub.getTaskId();
                    }
                }
            }
            if (resolvedTaskId != null) {
                item.put("entityType", "task");
                item.put("entityId", resolvedTaskId);
                item.put("entityRefs", Collections.singletonList("task/" + resolvedTaskId));
            } else {
                item.put("entityType", ev.getEntityType() == null ? "entity" : ev.getEntityType().toLowerCase(Locale.ROOT));
                item.put("entityId", rawEntityId);
            }
            out.add(item);
        }
        return out;
    }

    private static Path resolveBuiltinTaskDir(Path storeDir, String taskId) {
        String safeId = taskId.replaceAll("[^a-zA-Z0-9._-]", "_");
        return storeDir.resolve("tasks").resolve(safeId).normalize();
    }

    private static List<String> listTaskArtifactNames(Path taskDir) {
        List<String> names = new ArrayList<String>();
        try {
            Path artifacts = taskDir.resolve("artifacts");
            if (Files.isDirectory(artifacts)) {
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(artifacts)) {
                    for (Path p : ds) {
                        Path fnPath = p.getFileName();
                        if (Files.isRegularFile(p) && fnPath != null && !fnPath.toString().startsWith(".")) {
                            names.add("artifacts/" + fnPath.toString());
                        }
                        if (names.size() >= 12) break;
                    }
                }
            }
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(taskDir)) {
                for (Path p : ds) {
                    Path fnPath = Files.isRegularFile(p) ? p.getFileName() : null;
                    if (fnPath != null) {
                        String fn = fnPath.toString();
                        String lower = fn.toLowerCase(Locale.ROOT);
                        if (!fn.startsWith(".") && (lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".md"))) {
                            names.add(fn);
                        }
                    }
                    if (names.size() >= 16) break;
                }
            }
        } catch (IOException ignored) {
        }
        return names;
    }

    private static <T> List<T> decodeRows(List<HarnessEntityRecord> rows, Class<T> type) {
        List<T> out = new ArrayList<T>(rows == null ? 0 : rows.size());
        if (rows == null) return out;
        for (HarnessEntityRecord row : rows) {
            if (row != null) {
                T decoded = row.decode(type);
                if (decoded != null) out.add(decoded);
            }
        }
        return out;
    }

    private static <T> List<T> filterVisibleScope(List<T> items, String scopeKey, java.util.function.Function<T, String> extractor) {
        List<T> out = new ArrayList<T>(items.size());
        for (T item : items) {
            if (item != null && HarnessSupport.visibleScope(extractor.apply(item), scopeKey)) {
                out.add(item);
            }
        }
        return out;
    }

    private static <T> List<T> filterByScopeMatch(List<T> items, String scopeKey, java.util.function.Function<T, String> extractor) {
        String normalizedTarget = HarnessSupport.normalizeScope(scopeKey);
        List<T> out = new ArrayList<T>(items.size());
        for (T item : items) {
            if (item == null) continue;
            String candidate = HarnessSupport.normalizeScope(extractor.apply(item));
            if (candidate == null || normalizedTarget == null || normalizedTarget.equals(candidate)) {
                out.add(item);
            }
        }
        return out;
    }

    private static Map<String, TaskRecord> indexTasksById(List<TaskRecord> tasks) {
        Map<String, TaskRecord> map = new LinkedHashMap<String, TaskRecord>(tasks.size() * 2);
        for (TaskRecord t : tasks) {
            if (t != null && t.getTaskId() != null) map.put(t.getTaskId(), t);
        }
        return map;
    }

    private static Map<String, List<TaskRecord>> indexTasksByWorkId(List<TaskRecord> tasks) {
        Map<String, List<TaskRecord>> map = new LinkedHashMap<String, List<TaskRecord>>();
        for (TaskRecord t : tasks) {
            if (t != null && t.getWorkId() != null) addBucket(map, t.getWorkId(), t);
        }
        return map;
    }

    private static Map<String, ExecutionRecord> indexExecutionsById(List<ExecutionRecord> execs) {
        Map<String, ExecutionRecord> map = new LinkedHashMap<String, ExecutionRecord>(execs.size() * 2);
        for (ExecutionRecord e : execs) {
            if (e != null && e.getExecutionId() != null) map.put(e.getExecutionId(), e);
        }
        return map;
    }

    private static Map<String, List<ExecutionRecord>> indexExecutionsByTask(List<ExecutionRecord> execs) {
        Map<String, List<ExecutionRecord>> map = new LinkedHashMap<String, List<ExecutionRecord>>();
        for (ExecutionRecord e : execs) {
            if (e != null && e.getTaskId() != null) addBucket(map, e.getTaskId(), e);
        }
        return map;
    }

    private static Map<String, SubmissionRecord> indexSubmissionsById(List<SubmissionRecord> subs) {
        Map<String, SubmissionRecord> map = new LinkedHashMap<String, SubmissionRecord>(subs.size() * 2);
        for (SubmissionRecord s : subs) {
            if (s != null && s.getSubmissionId() != null) map.put(s.getSubmissionId(), s);
        }
        return map;
    }

    private static Map<String, List<SubmissionRecord>> indexSubmissionsByTask(List<SubmissionRecord> subs) {
        Map<String, List<SubmissionRecord>> map = new LinkedHashMap<String, List<SubmissionRecord>>();
        for (SubmissionRecord s : subs) {
            if (s != null && s.getTaskId() != null) addBucket(map, s.getTaskId(), s);
        }
        return map;
    }

    private static Map<String, List<ExecutionReviewRecord>> indexReviewsBySubmission(List<ExecutionReviewRecord> reviews) {
        Map<String, List<ExecutionReviewRecord>> map = new LinkedHashMap<String, List<ExecutionReviewRecord>>();
        for (ExecutionReviewRecord r : reviews) {
            if (r != null && r.getSubmissionId() != null) addBucket(map, r.getSubmissionId(), r);
        }
        return map;
    }

    private static Map<String, List<ExecutionReviewRecord>> indexReviewsByTask(List<ExecutionReviewRecord> reviews) {
        Map<String, List<ExecutionReviewRecord>> map = new LinkedHashMap<String, List<ExecutionReviewRecord>>();
        for (ExecutionReviewRecord r : reviews) {
            if (r != null && r.getTaskId() != null) addBucket(map, r.getTaskId(), r);
        }
        return map;
    }

    private static Map<String, List<EvidenceRecord>> indexEvidenceByTask(List<EvidenceRecord> evidence) {
        Map<String, List<EvidenceRecord>> map = new LinkedHashMap<String, List<EvidenceRecord>>();
        for (EvidenceRecord e : evidence) {
            if (e != null && e.getTaskId() != null) addBucket(map, e.getTaskId(), e);
        }
        return map;
    }

    private static Set<String> indexApprovedConsentSubmissionIds(List<ContentPinnedConsentRecord> consents) {
        Set<String> set = new LinkedHashSet<String>();
        for (ContentPinnedConsentRecord c : consents) {
            if (c != null && c.isApproved() && c.getSubmissionId() != null) {
                set.add(c.getSubmissionId());
            }
        }
        return set;
    }

    private static <T> void addBucket(Map<String, List<T>> map, String key, T item) {
        List<T> list = map.get(key);
        if (list == null) {
            list = new ArrayList<T>();
            map.put(key, list);
        }
        list.add(item);
    }

    private static int countOpenEscalations(List<EscalationRecord> list) {
        int count = 0;
        for (EscalationRecord e : list) {
            if (e != null && e.getStatus() != null && "OPEN".equals(e.getStatus().name())) {
                count++;
            }
        }
        return count;
    }

    private static Object toPlainObject(Object value) {
        return value == null ? null : HarnessJson.convert(value, Object.class);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> toWireList(List<?> records) {
        Object plain = toPlainObject(records);
        return plain instanceof List
                ? (List<Map<String, Object>>) plain
                : new ArrayList<Map<String, Object>>();
    }

    private static String safeTrim(String text) {
        if (text == null) return null;
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static final class OverviewSnapshot {
        String harnessId;
        long stateVersion;
        WriterEpochFence fence;
        List<TaskRecord> tasks;
        List<ExecutionRecord> executions;
        List<SubmissionRecord> submissions;
        List<ExecutionReviewRecord> reviews;
        List<ContentPinnedConsentRecord> consents;
        List<EscalationRecord> escalations;
        List<FactRecord> facts;
        List<DecisionRecord> decisions;
        List<EvidenceRecord> evidence;
        List<RelationRecord> relations;
        List<WorkRecord> works;
        Map<String, TaskRecord> extraWorkTasksById = new LinkedHashMap<String, TaskRecord>();
        List<TodoRecord> todos;
        List<AgentBlueprintRecord> blueprints;
        List<SquadRunRecord> squadRuns;
        List<ScheduleRecord> schedules;
        List<ScheduleRunRecord> scheduleRuns;
        List<HarnessRule> learnedRules;
        List<FleetNodeRecord> fleetNodes;
        List<OrphanHandoffExport> orphans;
        DecisionsSettingsRecord decisionsSettings;
        List<DecisionsProviderRecord> decisionsProviders;
        List<HarnessEventRecord> latestEvents;
    }

    private static final class TaskEnrichBatch {
        final List<ExecutionRecord> executions;
        final List<SubmissionRecord> submissions;
        final List<ExecutionReviewRecord> reviews;
        final List<EvidenceRecord> evidence;

        TaskEnrichBatch(List<ExecutionRecord> executions,
                        List<SubmissionRecord> submissions,
                        List<ExecutionReviewRecord> reviews,
                        List<EvidenceRecord> evidence) {
            this.executions = executions;
            this.submissions = submissions;
            this.reviews = reviews;
            this.evidence = evidence;
        }
    }
}
