package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ConcurrentMap;

/**
 * Multi-workspace governance inbox aggregator ({@code GET /harness/inbox}),
 * path/artifact memory tracer ({@code POST /harness/trace}), and shared task
 * governance enrichment helpers.
 */
final class MultiWorkspaceInboxAggregator {

    private static final int DEFAULT_TRACE_LIMIT = 50;
    private static final int MAX_TRACE_LIMIT = 500;
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private MultiWorkspaceInboxAggregator() { }

    static Map<String, Object> buildGlobalInbox(ConcurrentMap<String, TuiBridgeService> activeWorkspaces,
                                                WorkspaceProvisioningService provisioner) {
        Map<String, WorkspaceEntry> entries = collectUniqueWorkspaces(activeWorkspaces, provisioner);
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> workspaceSummaries = new ArrayList<Map<String, Object>>();
        int[] categoryCounts = new int[4];
        int scanned = 0;
        for (WorkspaceEntry entry : entries.values()) {
            scanned++;
            boolean active = entry.service != null && entry.service.getHarnessControlPlane() != null;
            HarnessState state = active
                    ? entry.service.getHarnessControlPlane().getGateway().getState()
                    : loadStateReadOnly(entry.workspacePath.resolve(".ai4j").resolve("harness"));
            Set<String> runningSessionIds = new LinkedHashSet<String>();
            Set<String> pendingSessionIds = new LinkedHashSet<String>();
            int[] wsCounters = new int[2];
            if (state != null) {
                collectWorkspaceItems(entry, state, active, items, categoryCounts,
                        runningSessionIds, pendingSessionIds, wsCounters);
            }
            if (entry.service != null && entry.service.getHarnessOrchestrator() != null) {
                collectRuntimePoolAlerts(entry, state, items, categoryCounts, pendingSessionIds, wsCounters);
            }
            Map<String, Object> wsSummary = new LinkedHashMap<String, Object>();
            wsSummary.put("workspacePath", entry.workspacePath.toString());
            wsSummary.put("workspaceName", entry.workspaceName);
            wsSummary.put("scopeKey", entry.scopeKey);
            wsSummary.put("runningSessionIds", new ArrayList<String>(runningSessionIds));
            wsSummary.put("pendingSessionIds", new ArrayList<String>(pendingSessionIds));
            wsSummary.put("runningTaskCount", Integer.valueOf(wsCounters[0]));
            wsSummary.put("pendingItemCount", Integer.valueOf(wsCounters[1]));
            workspaceSummaries.add(wsSummary);
        }
        Collections.sort(items, new Comparator<Map<String, Object>>() {
            @Override public int compare(Map<String, Object> a, Map<String, Object> b) {
                int c = Long.compare(longField(b, "updatedAtEpochMs"), longField(a, "updatedAtEpochMs"));
                if (c != 0) return c;
                c = Long.compare(longField(b, "createdAtEpochMs"), longField(a, "createdAtEpochMs"));
                return c != 0 ? c : String.valueOf(a.get("id")).compareTo(String.valueOf(b.get("id")));
            }
        });
        Map<String, Object> counts = new LinkedHashMap<String, Object>();
        counts.put("escalation", Integer.valueOf(categoryCounts[0]));
        counts.put("decision", Integer.valueOf(categoryCounts[1]));
        counts.put("approval", Integer.valueOf(categoryCounts[2]));
        counts.put("exception", Integer.valueOf(categoryCounts[3]));
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("workspacesScanned", Integer.valueOf(scanned));
        out.put("totalCount", Integer.valueOf(items.size()));
        out.put("counts", counts);
        out.put("items", items);
        out.put("workspaceSummaries", workspaceSummaries);
        return out;
    }

    static Map<String, Object> tracePath(HarnessControlPlaneService controlPlane, ObjectNode params) {
        String rawQuery = firstNonBlank(optStr(params, "query"), optStr(params, "path"));
        int limit = (params != null && params.has("limit") && params.get("limit").isNumber())
                ? Math.max(1, Math.min(MAX_TRACE_LIMIT, params.get("limit").asInt(DEFAULT_TRACE_LIMIT))) : DEFAULT_TRACE_LIMIT;
        List<Map<String, Object>> decisionsOut = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> factsOut = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> tasksOut = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> evidenceOut = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> submissionsOut = new ArrayList<Map<String, Object>>();

        if (controlPlane != null && rawQuery != null) {
            String needle = normalizeSearch(rawQuery), scopeKey = controlPlane.getScopeKey();
            HarnessCommandGateway gateway = controlPlane.getGateway();
            HarnessState state = gateway.getState();
            for (DecisionRecord d : gateway.listDecisionsInScope(scopeKey)) {
                if (!decisionMatches(d, needle)) continue;
                Map<String, Object> row = toPlainMap(d);
                List<String> alts = d.getRejected() == null ? Collections.<String>emptyList() : new ArrayList<String>(d.getRejected());
                row.put("alternatives", alts);
                String whyNot = d.getStatus() == DecisionStatus.REJECTED ? firstNonBlank(d.getRationale(), joinNonBlank(alts)) : joinNonBlank(alts);
                if (whyNot != null) row.put("whyNot", whyNot);
                row.put("_sortTs", Long.valueOf(decisionUpdatedAt(d)));
                decisionsOut.add(row);
            }
            for (FactRecord f : gateway.listFactsInScope(scopeKey)) if (factMatches(f, needle)) addTagged(factsOut, f, f.getCreatedAtEpochMs());
            Set<String> scopeTaskIds = new LinkedHashSet<String>();
            Collection<ExecutionRecord> stateExecs = state == null || state.getExecutions() == null
                    ? Collections.<ExecutionRecord>emptyList() : state.getExecutions().values();
            for (TaskRecord t : gateway.listTasks(scopeKey)) {
                if (t == null) continue;
                if (t.getTaskId() != null) scopeTaskIds.add(t.getTaskId());
                if (taskMatches(t, needle)) {
                    Map<String, Object> row = toPlainMap(t);
                    HarnessPrimarySessionSupport.applyPrimarySessionField(
                            row, HarnessPrimarySessionSupport.resolveForTask(t, null, stateExecs));
                    row.put("_sortTs", Long.valueOf(maxLong(t.getUpdatedAtEpochMs(), t.getCreatedAtEpochMs(), 0L)));
                    tasksOut.add(row);
                }
            }
            for (EvidenceRecord e : gateway.listEvidenceInScope(scopeKey)) if (evidenceMatches(e, needle)) addTagged(evidenceOut, e, e.getCreatedAtEpochMs());
            if (state != null && state.getSubmissions() != null) {
                for (SubmissionRecord s : state.getSubmissions().values()) {
                    if (s != null && (scopeTaskIds.isEmpty() || scopeTaskIds.contains(s.getTaskId())) && submissionMatches(s, needle)) addTagged(submissionsOut, s, s.getCreatedAtEpochMs());
                }
            }
            decisionsOut = sortAndTrim(decisionsOut, limit); factsOut = sortAndTrim(factsOut, limit);
            tasksOut = sortAndTrim(tasksOut, limit); evidenceOut = sortAndTrim(evidenceOut, limit);
            submissionsOut = sortAndTrim(submissionsOut, limit);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("query", rawQuery == null ? "" : rawQuery);
        out.put("totalMatches", Integer.valueOf(decisionsOut.size() + factsOut.size() + tasksOut.size() + evidenceOut.size() + submissionsOut.size()));
        out.put("decisions", decisionsOut); out.put("facts", factsOut);
        out.put("tasks", tasksOut); out.put("evidence", evidenceOut); out.put("submissions", submissionsOut);
        return out;
    }

    static void applyTaskGovernanceFieldsIndexed(Map<String, Object> target,
                                                 TaskRecord task,
                                                 Map<String, SubmissionRecord> subsById,
                                                 Map<String, List<SubmissionRecord>> subsByTask,
                                                 Map<String, List<ExecutionReviewRecord>> reviewsBySub,
                                                 Map<String, List<ExecutionReviewRecord>> reviewsByTask,
                                                 Map<String, List<EvidenceRecord>> evidenceByTask) {
        if (target == null || task == null) return;
        String taskId = task.getTaskId();
        String boundSubId = trimToNull(task.getSubmissionId());
        SubmissionRecord boundSub = (boundSubId != null && subsById != null) ? subsById.get(boundSubId) : null;
        Collection<SubmissionRecord> taskSubs = boundSub != null
                ? Collections.singletonList(boundSub)
                : (subsByTask != null && taskId != null ? subsByTask.get(taskId) : Collections.<SubmissionRecord>emptyList());
        SubmissionRecord sub = boundSub != null ? boundSub : resolveSubmissionForTask(task, taskSubs);
        String subId = sub != null ? sub.getSubmissionId() : boundSubId;
        Collection<ExecutionReviewRecord> relevantReviews = subId != null
                ? (reviewsBySub == null ? Collections.<ExecutionReviewRecord>emptyList() : reviewsBySub.get(subId))
                : (reviewsByTask != null && taskId != null ? reviewsByTask.get(taskId) : Collections.<ExecutionReviewRecord>emptyList());
        Collection<EvidenceRecord> taskEvidence = (evidenceByTask != null && taskId != null)
                ? evidenceByTask.get(taskId)
                : Collections.<EvidenceRecord>emptyList();
        applyTaskGovernanceFields(target, task,
                sub != null ? Collections.singletonList(sub) : Collections.<SubmissionRecord>emptyList(),
                relevantReviews, taskEvidence);
    }

    static void applyTaskGovernanceFields(Map<String, Object> target, TaskRecord task,
                                          Collection<SubmissionRecord> submissions,
                                          Collection<ExecutionReviewRecord> reviews,
                                          Collection<EvidenceRecord> evidence) {
        if (target == null || task == null) return;
        SubmissionRecord sub = resolveSubmissionForTask(task, submissions);
        String subId = sub != null ? sub.getSubmissionId() : trimToNull(task.getSubmissionId());
        ReviewSummary rev = summarizeReviews(task.getTaskId(), subId, reviews);
        String diffStat = extractTaskDiffStat(task, sub, evidence);
        if (sub != null) {
            if (trimToNull(sub.getSubmissionDigest()) != null) target.put("submissionDigest", sub.getSubmissionDigest());
            if (trimToNull(sub.getCommitSha()) != null) target.put("commitSha", sub.getCommitSha());
            if (trimToNull(sub.getTreeHash()) != null) target.put("treeHash", sub.getTreeHash());
        }
        target.put("evidenceCount", Integer.valueOf(countTaskEvidence(task.getTaskId(), sub, evidence)));
        if (rev.verdict != null) target.put("reviewVerdict", rev.verdict);
        target.put("blockingFindingsCount", Integer.valueOf(rev.blockingFindingsCount));
        if (diffStat != null) target.put("diffStat", diffStat);
        HarnessPrimarySessionSupport.applyPrimarySessionField(
                target, HarnessPrimarySessionSupport.extractPrimarySessionId(task));
    }

    private static Map<String, WorkspaceEntry> collectUniqueWorkspaces(
            ConcurrentMap<String, TuiBridgeService> activeWorkspaces, WorkspaceProvisioningService provisioner) {
        Map<String, WorkspaceEntry> entries = new LinkedHashMap<String, WorkspaceEntry>();
        if (activeWorkspaces != null) {
            for (TuiBridgeService svc : activeWorkspaces.values()) {
                if (svc == null || svc.getHarnessControlPlane() == null) continue;
                HarnessControlPlaneService cp = svc.getHarnessControlPlane();
                Path wsPath = DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(cp.getWorkspacePath());
                if (DaemonWorkspaceSupport.isNoProjectPath(wsPath)) continue;
                entries.put(DaemonWorkspaceSupport.canonicalWorkspaceKey(wsPath),
                        new WorkspaceEntry(wsPath, defaultWorkspaceName(wsPath), cp.getScopeKey(), svc));
            }
        }
        if (provisioner != null) {
            for (WorkspaceProvisioningService.WorkspaceRecord rec : provisioner.listRecords()) {
                if (rec == null || trimToNull(rec.path) == null) continue;
                Path wsPath = DaemonWorkspaceSupport.resolveCanonicalWorkspacePath(Paths.get(rec.path));
                if (DaemonWorkspaceSupport.isNoProjectPath(wsPath)) continue;
                String key = DaemonWorkspaceSupport.canonicalWorkspaceKey(wsPath);
                WorkspaceEntry existing = entries.get(key);
                if (existing != null) { if (trimToNull(rec.name) != null) existing.workspaceName = rec.name.trim(); }
                else entries.put(key, new WorkspaceEntry(wsPath, firstNonBlank(rec.name, defaultWorkspaceName(wsPath)), wsPath.toString().replace('\\', '/'), null));
            }
        }
        return entries;
    }

    private static HarnessState loadStateReadOnly(Path storeDir) {
        if (storeDir == null || !Files.isDirectory(storeDir)) return null;
        Path stateFile = storeDir.resolve("state.json"), journalFile = storeDir.resolve("journal.jsonl");
        boolean hasState = Files.isRegularFile(stateFile), hasJournal = Files.isRegularFile(journalFile);
        if (!hasState && !hasJournal) return null;
        try {
            HarnessState latest = hasState
                    ? HarnessJson.fromJson(new String(Files.readAllBytes(stateFile), StandardCharsets.UTF_8), HarnessState.class) : null;
            if (hasJournal) {
                for (String line : Files.readAllLines(journalFile, StandardCharsets.UTF_8)) {
                    if (line == null || line.trim().isEmpty()) continue;
                    try {
                        Map<String, Object> env = HarnessJson.parseMap(line);
                        if (env == null || env.get("state") == null || !(env.get("version") instanceof Number)) continue;
                        long ver = ((Number) env.get("version")).longValue();
                        if (latest == null || ver > latest.getVersion()) {
                            Object raw = env.get("state");
                            HarnessState cand = raw instanceof String
                                    ? HarnessJson.fromJson((String) raw, HarnessState.class) : HarnessJson.convert(raw, HarnessState.class);
                            if (cand != null && cand.getVersion() == ver) latest = cand;
                        }
                    } catch (RuntimeException ignored) { }
                }
            }
            if (latest != null) latest.ensureCollections();
            return latest;
        } catch (IOException | RuntimeException ignored) { return null; }
    }

    private static void collectWorkspaceItems(WorkspaceEntry entry, HarnessState state, boolean filterByScope,
                                              List<Map<String, Object>> items, int[] counts,
                                              Set<String> runningSessionIds, Set<String> pendingSessionIds,
                                              int[] wsCounters) {
        state.ensureCollections();
        Map<String, TaskRecord> tasksById = state.getTasks();
        Map<String, ExecutionRecord> execsById = state.getExecutions();
        Collection<ExecutionRecord> executions = execsById.values();
        Collection<SubmissionRecord> submissions = state.getSubmissions().values();
        Collection<ExecutionReviewRecord> reviews = state.getExecutionReviews().values();
        Collection<ContentPinnedConsentRecord> consents = state.getConsents().values();
        Collection<EvidenceRecord> evidence = state.getEvidence().values();

        for (EscalationRecord esc : state.getEscalations().values()) {
            if (esc == null || esc.getStatus() != EscalationStatus.OPEN) continue;
            if (filterByScope && !scopeMatches(entry.scopeKey, esc.getScopeKey())) continue;
            long updated = maxLong(esc.getCreatedAtEpochMs(), esc.getAnsweredAtEpochMs(), esc.getFollowedUpAtEpochMs());
            Map<String, Object> item = baseInboxItem("escalation:" + esc.getEscalationId(), "escalation", entry, esc.getScopeKey(),
                    firstNonBlank(esc.getQuestion(), "Escalation " + esc.getEscalationId()),
                    firstNonBlank(esc.getReason(), esc.getRecommend(), esc.getQuestion(), ""),
                    esc.getStatus().name(), esc.getCreatedAtEpochMs(), updated);
            item.put("escalationId", esc.getEscalationId()); item.put("taskId", esc.getTaskId());
            item.put("executionId", esc.getExecutionId()); item.put("question", esc.getQuestion());
            item.put("options", esc.getOptions() == null ? Collections.<String>emptyList() : new ArrayList<String>(esc.getOptions()));
            item.put("recommendedOption", esc.getRecommend());
            String primarySessionId = HarnessPrimarySessionSupport.resolveForEscalation(esc, tasksById, execsById, executions);
            HarnessPrimarySessionSupport.applyPrimarySessionField(item, primarySessionId);
            if (primarySessionId != null) pendingSessionIds.add(primarySessionId);
            items.add(item); counts[0]++; wsCounters[1]++;
        }
        for (DecisionRecord dec : state.getDecisions().values()) {
            if (dec == null || dec.getStatus() != DecisionStatus.PROPOSED) continue;
            if (filterByScope && !scopeMatches(entry.scopeKey, dec.getScopeKey())) continue;
            Map<String, Object> item = baseInboxItem("decision:" + dec.getDecisionId(), "decision", entry, dec.getScopeKey(),
                    firstNonBlank(dec.getQuestion(), "Decision " + dec.getDecisionId()),
                    firstNonBlank(dec.getRationale(), dec.getChosenOption(), dec.getQuestion(), ""),
                    dec.getStatus().name(), dec.getCreatedAtEpochMs(), decisionUpdatedAt(dec));
            item.put("decisionId", dec.getDecisionId()); item.put("taskId", dec.getTaskId());
            item.put("question", dec.getQuestion()); item.put("chosenOption", dec.getChosenOption());
            item.put("rationale", dec.getRationale());
            item.put("alternatives", dec.getRejected() == null ? Collections.<String>emptyList() : new ArrayList<String>(dec.getRejected()));
            String primarySessionId = HarnessPrimarySessionSupport.resolveForDecision(dec, tasksById, executions);
            HarnessPrimarySessionSupport.applyPrimarySessionField(item, primarySessionId);
            if (primarySessionId != null) pendingSessionIds.add(primarySessionId);
            items.add(item); counts[1]++; wsCounters[1]++;
        }
        for (TaskRecord task : tasksById.values()) {
            if (task == null || (filterByScope && !scopeMatches(entry.scopeKey, task.getScopeKey()))) continue;
            ExecutionRecord latestExec = resolveLatestExecutionForTask(task, executions);
            boolean isFailedOrUnknownExec = latestExec != null
                    && (latestExec.getStatus() == ExecutionStatus.FAILED || latestExec.getStatus() == ExecutionStatus.UNKNOWN);
            boolean isRunningTask = !isFailedOrUnknownExec
                    && latestExec != null
                    && latestExec.getStatus() == ExecutionStatus.RUNNING
                    && (task.getStatus() == TaskStatus.ACTIVE || task.getStatus() == TaskStatus.PLANNED);
            if (isRunningTask) {
                wsCounters[0]++;
                String runSessionId = HarnessPrimarySessionSupport.resolveForTask(task, latestExec, executions);
                if (runSessionId != null) runningSessionIds.add(runSessionId);
            }
            if (task.getStatus() == TaskStatus.IN_REVIEW) {
                SubmissionRecord sub = resolveSubmissionForTask(task, submissions);
                String subId = sub != null ? sub.getSubmissionId() : trimToNull(task.getSubmissionId());
                String subDigest = sub == null ? null : trimToNull(sub.getSubmissionDigest());
                if (!hasApprovedConsent(subId, subDigest, consents)) {
                    ReviewSummary rev = summarizeReviews(task.getTaskId(), subId, reviews);
                    long updated = maxLong(task.getUpdatedAtEpochMs(), task.getCreatedAtEpochMs(), sub == null ? 0L : sub.getCreatedAtEpochMs());
                    Map<String, Object> item = baseInboxItem("approval:" + task.getTaskId() + (subId == null ? "" : ":" + subId),
                            "approval", entry, task.getScopeKey(), firstNonBlank(task.getTitle(), task.getTaskId()),
                            firstNonBlank(sub == null ? null : sub.getCompletionClaim(), task.getGoal(), ""),
                            task.getStatus().name(), task.getCreatedAtEpochMs(), updated);
                    item.put("taskId", task.getTaskId()); item.put("submissionId", subId); item.put("submissionDigest", subDigest);
                    item.put("commitSha", sub == null ? null : sub.getCommitSha()); item.put("treeHash", sub == null ? null : sub.getTreeHash());
                    item.put("evidenceCount", Integer.valueOf(countTaskEvidence(task.getTaskId(), sub, evidence)));
                    item.put("reviewVerdict", rev.verdict); item.put("blockingFindingsCount", Integer.valueOf(rev.blockingFindingsCount));
                    item.put("diffStat", extractTaskDiffStat(task, sub, evidence));
                    item.put("completionClaim", sub == null ? null : sub.getCompletionClaim());
                    ExecutionRecord subExec = (sub == null || trimToNull(sub.getExecutionId()) == null)
                            ? latestExec : execsById.get(sub.getExecutionId());
                    String primarySessionId = HarnessPrimarySessionSupport.resolveForTask(task, subExec, executions);
                    HarnessPrimarySessionSupport.applyPrimarySessionField(item, primarySessionId);
                    if (primarySessionId != null) pendingSessionIds.add(primarySessionId);
                    items.add(item); counts[2]++; wsCounters[1]++;
                }
            }
            boolean isBlocked = task.getStatus() == TaskStatus.BLOCKED;
            boolean isOpenFailed = task.getStatus() != TaskStatus.DONE && task.getStatus() != TaskStatus.CANCELLED
                    && task.getStatus() != TaskStatus.IN_REVIEW && latestExec != null
                    && (latestExec.getStatus() == ExecutionStatus.FAILED || latestExec.getStatus() == ExecutionStatus.UNKNOWN);
            if (isBlocked || isOpenFailed) {
                long execTs = latestExec == null ? 0L : maxLong(latestExec.getUpdatedAtEpochMs(), latestExec.getFinishedAtEpochMs(), latestExec.getCreatedAtEpochMs());
                Map<String, Object> item = baseInboxItem("exception:" + task.getTaskId(), "exception", entry, task.getScopeKey(),
                        firstNonBlank(task.getTitle(), task.getTaskId()),
                        firstNonBlank(task.getBlockedReason(), latestExec == null ? null : latestExec.getError(), task.getGoal(), ""),
                        (isBlocked || latestExec == null || latestExec.getStatus() == null) ? TaskStatus.BLOCKED.name() : latestExec.getStatus().name(),
                        task.getCreatedAtEpochMs(), maxLong(task.getUpdatedAtEpochMs(), task.getCreatedAtEpochMs(), execTs));
                item.put("taskId", task.getTaskId());
                item.put("executionId", latestExec != null ? latestExec.getExecutionId() : task.getLastExecutionId());
                item.put("blockedReason", task.getBlockedReason());
                item.put("error", latestExec == null ? null : latestExec.getError());
                String primarySessionId = HarnessPrimarySessionSupport.resolveForTask(task, latestExec, executions);
                HarnessPrimarySessionSupport.applyPrimarySessionField(item, primarySessionId);
                if (primarySessionId != null) pendingSessionIds.add(primarySessionId);
                items.add(item); counts[3]++; wsCounters[1]++;
            }
        }
    }

    private static void collectRuntimePoolAlerts(WorkspaceEntry entry, HarnessState state,
                                                 List<Map<String, Object>> items, int[] counts,
                                                 Set<String> pendingSessionIds, int[] wsCounters) {
        List<Map<String, Object>> alerts = entry.service.getHarnessOrchestrator().getActivePoolAlerts();
        if (alerts == null || alerts.isEmpty()) {
            return;
        }
        String wsPathStr = entry.workspacePath.toString();
        for (Map<String, Object> alert : alerts) {
            if (alert == null) {
                continue;
            }
            String poolGroup = firstNonBlank(alert.get("poolGroup") == null ? null : String.valueOf(alert.get("poolGroup")), "default");
            String reason = firstNonBlank(alert.get("reason") == null ? null : String.valueOf(alert.get("reason")),
                    "All runtime accounts in pool '" + poolGroup + "' are unavailable");
            long detectedAt = longField(alert, "detectedAtEpochMs");
            String id = "local::" + wsPathStr + "::exception::pool:" + poolGroup;
            Map<String, Object> item = baseInboxItem(id, "exception", entry, entry.scopeKey,
                    "Runtime pool exhausted: " + poolGroup,
                    reason,
                    "POOL_EXHAUSTED",
                    detectedAt,
                    detectedAt);
            item.put("blockedReason", reason);
            item.put("poolGroup", poolGroup);
            if (alert.get("affectedRuntimeIds") != null) {
                item.put("affectedRuntimeIds", alert.get("affectedRuntimeIds"));
            }
            String alertTaskId = alert.get("taskId") == null ? null : trimToNull(String.valueOf(alert.get("taskId")));
            if (alertTaskId != null) {
                item.put("taskId", alertTaskId);
            }
            String primarySessionId = alert.get(HarnessPrimarySessionSupport.METADATA_KEY) instanceof String
                    ? trimToNull((String) alert.get(HarnessPrimarySessionSupport.METADATA_KEY))
                    : null;
            if (primarySessionId == null && alertTaskId != null && state != null && state.getTasks() != null) {
                TaskRecord task = state.getTasks().get(alertTaskId);
                Collection<ExecutionRecord> execs = state.getExecutions() == null
                        ? Collections.<ExecutionRecord>emptyList() : state.getExecutions().values();
                primarySessionId = HarnessPrimarySessionSupport.resolveForTask(task, null, execs);
            }
            HarnessPrimarySessionSupport.applyPrimarySessionField(item, primarySessionId);
            if (primarySessionId != null) pendingSessionIds.add(primarySessionId);
            items.add(item);
            counts[3]++;
            wsCounters[1]++;
        }
    }

    private static Map<String, Object> baseInboxItem(String id, String category, WorkspaceEntry entry, String recordScopeKey,
                                                     String title, String summary, String status, long createdAt, long updatedAt) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", id); m.put("category", category); m.put("source", "local");
        m.put("workspacePath", entry.workspacePath.toString()); m.put("workspaceName", entry.workspaceName);
        m.put("scopeKey", firstNonBlank(recordScopeKey, entry.scopeKey));
        m.put("title", title); m.put("summary", summary); m.put("status", status);
        m.put("createdAtEpochMs", Long.valueOf(createdAt));
        m.put("updatedAtEpochMs", Long.valueOf(updatedAt > 0L ? updatedAt : createdAt));
        return m;
    }

    private static SubmissionRecord resolveSubmissionForTask(TaskRecord task, Collection<SubmissionRecord> submissions) {
        if (task == null || submissions == null) return null;
        String boundId = trimToNull(task.getSubmissionId());
        SubmissionRecord latest = null;
        for (SubmissionRecord s : submissions) {
            if (s == null) continue;
            if (boundId != null && boundId.equals(s.getSubmissionId())) return s;
            if (task.getTaskId() != null && task.getTaskId().equals(s.getTaskId())
                    && (latest == null || s.getCreatedAtEpochMs() >= latest.getCreatedAtEpochMs())) latest = s;
        }
        return latest;
    }

    private static ExecutionRecord resolveLatestExecutionForTask(TaskRecord task, Collection<ExecutionRecord> executions) {
        if (task == null || executions == null) return null;
        String boundId = trimToNull(task.getLastExecutionId());
        ExecutionRecord latest = null;
        for (ExecutionRecord e : executions) {
            if (e == null) continue;
            if (boundId != null && boundId.equals(e.getExecutionId())) return e;
            if (task.getTaskId() != null && task.getTaskId().equals(e.getTaskId())) {
                long eTs = maxLong(e.getUpdatedAtEpochMs(), e.getFinishedAtEpochMs(), e.getCreatedAtEpochMs());
                long cTs = latest == null ? -1L : maxLong(latest.getUpdatedAtEpochMs(), latest.getFinishedAtEpochMs(), latest.getCreatedAtEpochMs());
                if (latest == null || eTs >= cTs) latest = e;
            }
        }
        return latest;
    }

    private static boolean hasApprovedConsent(String subId, String subDigest, Collection<ContentPinnedConsentRecord> consents) {
        if (subId == null || consents == null) return false;
        for (ContentPinnedConsentRecord c : consents) {
            if (c == null || !c.isApproved() || !subId.equals(c.getSubmissionId())) continue;
            String cd = trimToNull(c.getSubmissionDigest());
            if (subDigest == null || cd == null || subDigest.equals(cd)) return true;
        }
        return false;
    }

    private static ReviewSummary summarizeReviews(String taskId, String subId, Collection<ExecutionReviewRecord> reviews) {
        if (reviews == null) return new ReviewSummary(null, 0);
        ExecutionReviewRecord latestActive = null, latestAny = null;
        Set<String> blockingIds = new LinkedHashSet<String>();
        int unnamedBlocking = 0;
        for (ExecutionReviewRecord r : reviews) {
            if (r == null) continue;
            if (!(subId != null ? subId.equals(r.getSubmissionId()) : (taskId != null && taskId.equals(r.getTaskId())))) continue;
            if (latestAny == null || r.getCreatedAtEpochMs() >= latestAny.getCreatedAtEpochMs()) latestAny = r;
            if (r.getVerdict() == ReviewVerdict.DISMISSED) continue;
            if (latestActive == null || r.getCreatedAtEpochMs() >= latestActive.getCreatedAtEpochMs()) latestActive = r;
            if (r.getFindings() != null) {
                for (ReviewFinding f : r.getFindings()) {
                    if (f != null && f.isBlocking()) {
                        String fid = trimToNull(f.getFindingId());
                        if (fid != null) blockingIds.add(fid); else unnamedBlocking++;
                    }
                }
            }
        }
        ExecutionReviewRecord chosen = latestActive != null ? latestActive : latestAny;
        return new ReviewSummary((chosen != null && chosen.getVerdict() != null) ? chosen.getVerdict().name() : null, blockingIds.size() + unnamedBlocking);
    }

    private static int countTaskEvidence(String taskId, SubmissionRecord sub, Collection<EvidenceRecord> evidence) {
        Set<String> ids = new LinkedHashSet<String>();
        int unnamed = 0;
        if (evidence != null && taskId != null) {
            for (EvidenceRecord e : evidence) {
                if (e != null && taskId.equals(e.getTaskId())) {
                    String eid = trimToNull(e.getEvidenceId());
                    if (eid != null) ids.add(eid); else unnamed++;
                }
            }
        }
        if (sub != null && sub.getEvidenceIds() != null) {
            for (String eid : sub.getEvidenceIds()) { String c = trimToNull(eid); if (c != null) ids.add(c); }
        }
        return ids.size() + unnamed;
    }

    private static String extractTaskDiffStat(TaskRecord task, SubmissionRecord sub, Collection<EvidenceRecord> evidence) {
        String taskId = task == null ? null : task.getTaskId(), execId = sub == null ? null : trimToNull(sub.getExecutionId());
        EvidenceRecord bestExec = null, bestTask = null;
        if (evidence != null && taskId != null) {
            for (EvidenceRecord e : evidence) {
                if (e == null || !taskId.equals(e.getTaskId()) || !isDiffKind(e.getKind()) || trimToNull(e.getSummary()) == null) continue;
                if (execId != null && execId.equals(e.getExecutionId()) && (bestExec == null || e.getCreatedAtEpochMs() >= bestExec.getCreatedAtEpochMs())) bestExec = e;
                if (bestTask == null || e.getCreatedAtEpochMs() >= bestTask.getCreatedAtEpochMs()) bestTask = e;
            }
        }
        EvidenceRecord chosen = bestExec != null ? bestExec : bestTask;
        if (chosen != null) return chosen.getSummary().trim();
        if (task != null && task.getMetadata() != null) {
            Object raw = task.getMetadata().get("diffStat") != null ? task.getMetadata().get("diffStat") : task.getMetadata().get("gitDiffStat");
            if (raw != null && trimToNull(String.valueOf(raw)) != null) return String.valueOf(raw).trim();
        }
        return null;
    }

    private static boolean isDiffKind(String kind) {
        String k = trimToNull(kind); if (k == null) return false;
        String l = k.toLowerCase(Locale.ROOT);
        return "git-diff".equals(l) || "diff".equals(l) || "diff-stat".equals(l) || "diffstat".equals(l);
    }

    private static boolean decisionMatches(DecisionRecord d, String needle) {
        if (d == null) return false;
        if (anyMatch(needle, d.getDecisionId(), d.getTaskId(), d.getQuestion(), d.getChosenOption(),
                d.getRationale(), d.getReckonSummary(), d.getStatus() == null ? null : d.getStatus().name())
                || listContainsNeedle(d.getRejected(), needle)) return true;
        if (d.getClaims() != null) for (DecisionClaim c : d.getClaims()) if (c != null && anyMatch(needle, c.getStatement(), c.getFalsifiableBy(), c.getVerificationMetric())) return true;
        return false;
    }

    private static boolean factMatches(FactRecord f, String n) { return f != null && (anyMatch(n, f.getFactId(), f.getTaskId(), f.getStatement(), f.getSource(), f.getObservedCommit(), f.getFactTypeId(), f.getTypedPayloadJson()) || mapContainsNeedle(f.getMetadata(), n)); }
    private static boolean taskMatches(TaskRecord t, String n) { return t != null && (anyMatch(n, t.getTaskId(), t.getTitle(), t.getGoal(), t.getPlan(), t.getBlockedReason()) || listContainsNeedle(t.getTags(), n) || listContainsNeedle(t.getRequiredTags(), n) || mapContainsNeedle(t.getMetadata(), n)); }
    private static boolean evidenceMatches(EvidenceRecord e, String n) {
        if (e == null) return false;
        if (anyMatch(n, e.getEvidenceId(), e.getTaskId(), e.getExecutionId(), e.getKind(), e.getLocation(), e.getSummary(), e.getContentRef())) return true;
        HarnessProvenance p = e.getProvenance();
        return p != null && anyMatch(n, p.getSourceType(), p.getSourceId());
    }
    private static boolean submissionMatches(SubmissionRecord s, String n) { return s != null && (anyMatch(n, s.getSubmissionId(), s.getTaskId(), s.getCompletionClaim(), s.getVerificationNotes(), s.getCommitSha(), s.getTreeHash(), s.getSubmissionDigest()) || listContainsNeedle(s.getDeliverables(), n) || listContainsNeedle(s.getKnownGaps(), n) || listContainsNeedle(s.getResidualRisks(), n)); }
    private static void addTagged(List<Map<String, Object>> list, Object record, long ts) { Map<String, Object> r = toPlainMap(record); r.put("_sortTs", Long.valueOf(ts)); list.add(r); }

    private static List<Map<String, Object>> sortAndTrim(List<Map<String, Object>> rows, int limit) {
        Collections.sort(rows, new Comparator<Map<String, Object>>() {
            @Override public int compare(Map<String, Object> a, Map<String, Object> b) { return Long.compare(longField(b, "_sortTs"), longField(a, "_sortTs")); }
        });
        List<Map<String, Object>> trimmed = rows.size() > limit ? new ArrayList<Map<String, Object>>(rows.subList(0, limit)) : rows;
        for (Map<String, Object> row : trimmed) row.remove("_sortTs");
        return trimmed;
    }

    private static boolean scopeMatches(String exp, String cand) {
        if (cand == null || cand.trim().isEmpty() || exp == null) return true;
        String e = exp.replace('\\', '/'), c = cand.trim().replace('\\', '/');
        return IS_WINDOWS ? e.equalsIgnoreCase(c) : e.equals(c);
    }

    private static boolean anyMatch(String needle, String... fields) { for (String f : fields) if (f != null && normalizeSearch(f).contains(needle)) return true; return false; }
    private static String normalizeSearch(String text) { return text.replace('\\', '/').toLowerCase(Locale.ROOT); }
    private static boolean mapContainsNeedle(Map<String, Object> m, String n) { return m != null && !m.isEmpty() && normalizeSearch(HarnessJson.toJson(m)).contains(n); }
    private static boolean listContainsNeedle(List<String> list, String n) { if (list == null) return false; for (String s : list) if (s != null && normalizeSearch(s).contains(n)) return true; return false; }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> toPlainMap(Object v) { Object p = HarnessJson.convert(v, Object.class); return p instanceof Map ? new LinkedHashMap<String, Object>((Map<String, Object>) p) : new LinkedHashMap<String, Object>(); }
    private static long decisionUpdatedAt(DecisionRecord d) { return d == null ? 0L : maxLong(d.getCreatedAtEpochMs(), d.getResolvedAtEpochMs(), d.getAmendedAtEpochMs()); }
    private static long maxLong(long a, long b, long c) { return Math.max(a, Math.max(b, c)); }
    private static long longField(Map<String, Object> m, String k) { Object v = m == null ? null : m.get(k); return v instanceof Number ? ((Number) v).longValue() : 0L; }
    private static String defaultWorkspaceName(Path p) { Path fn = p.getFileName(); return fn == null ? p.toString() : fn.toString(); }
    private static String optStr(ObjectNode p, String k) { if (p == null || !p.has(k)) return null; JsonNode n = p.get(k); return (n == null || n.isNull()) ? null : trimToNull(CliJson.getString(p, k)); }
    private static String joinNonBlank(List<String> items) { if (items == null || items.isEmpty()) return null; StringBuilder sb = new StringBuilder(); for (String s : items) { String c = trimToNull(s); if (c != null) { if (sb.length() > 0) sb.append("; "); sb.append(c); } } return sb.length() == 0 ? null : sb.toString(); }
    private static String firstNonBlank(String... values) { if (values == null) return null; for (String v : values) { String c = trimToNull(v); if (c != null) return c; } return null; }
    private static String trimToNull(String value) { if (value == null) return null; String t = value.trim(); return t.isEmpty() ? null : t; }

    private static final class WorkspaceEntry {
        final Path workspacePath; String workspaceName; final String scopeKey; final TuiBridgeService service;
        WorkspaceEntry(Path p, String n, String s, TuiBridgeService svc) { workspacePath = p; workspaceName = n; scopeKey = s; service = svc; }
    }

    private static final class ReviewSummary {
        final String verdict; final int blockingFindingsCount;
        ReviewSummary(String v, int c) { verdict = v; blockingFindingsCount = c; }
    }
}
