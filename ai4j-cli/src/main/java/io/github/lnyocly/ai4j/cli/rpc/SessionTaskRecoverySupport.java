package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.ReviewFinding;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Cross-session governed task recovery & weak-link projection helpers (W06 / T09).
 *
 * <p>Guarantees that archiving or deleting a chat session never closes or mutates linked Harness tasks,
 * and assembles the full recovery context (results, constraints, evidence, honest deliverables, and
 * unfinished items) so any brand-new session can resume an archived session's governed task cleanly.
 */
final class SessionTaskRecoverySupport {

    private SessionTaskRecoverySupport() {
    }

    static final class SessionTaskLink {
        final String sessionId;
        final String title;
        final boolean archived;
        final long archivedAt;
        final long updatedAt;
        final String lastTaskId;

        SessionTaskLink(String sessionId,
                        String title,
                        boolean archived,
                        long archivedAt,
                        long updatedAt,
                        String lastTaskId) {
            this.sessionId = sessionId;
            this.title = title;
            this.archived = archived;
            this.archivedAt = archivedAt;
            this.updatedAt = updatedAt;
            this.lastTaskId = lastTaskId;
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("sessionId", sessionId);
            if (title != null) {
                map.put("title", title);
            }
            map.put("archived", Boolean.valueOf(archived));
            if (archived && archivedAt > 0L) {
                map.put("archivedAt", Long.valueOf(archivedAt));
            }
            if (updatedAt > 0L) {
                map.put("updatedAt", Long.valueOf(updatedAt));
            }
            if (lastTaskId != null) {
                map.put("lastTaskId", lastTaskId);
            }
            return map;
        }
    }

    @SuppressWarnings("unchecked")
    static void recordWeakLinkFromTaskResult(SessionMetadataStore store, Map<String, Object> result) {
        if (store == null || result == null) {
            return;
        }
        Object rawTask = result.get("task");
        if (!(rawTask instanceof Map)) {
            return;
        }
        Map<String, Object> taskMap = (Map<String, Object>) rawTask;
        String taskId = asTrimmedString(taskMap.get("taskId"));
        String primarySessionId = asTrimmedString(taskMap.get(HarnessPrimarySessionSupport.METADATA_KEY));
        if (taskId != null && primarySessionId != null) {
            store.linkTask(primarySessionId, taskId);
        }
    }

    static List<SessionTaskLink> findSessionLinksForTask(Map<String, SessionMetadataStore.SessionMeta> snapshot,
                                                         String taskId) {
        String cleanTaskId = trimToNull(taskId);
        if (cleanTaskId == null || snapshot == null || snapshot.isEmpty()) {
            return Collections.emptyList();
        }
        List<SessionTaskLink> out = new ArrayList<SessionTaskLink>();
        for (Map.Entry<String, SessionMetadataStore.SessionMeta> entry : snapshot.entrySet()) {
            SessionMetadataStore.SessionMeta m = entry.getValue();
            if (m == null) {
                continue;
            }
            boolean matches = cleanTaskId.equals(m.lastTaskId)
                    || (m.linkedTaskIds != null && m.linkedTaskIds.contains(cleanTaskId));
            if (matches) {
                out.add(new SessionTaskLink(
                        entry.getKey(), m.title, m.archived, m.archivedAt, m.updatedAt, m.lastTaskId));
            }
        }
        Collections.sort(out, new Comparator<SessionTaskLink>() {
            @Override
            public int compare(SessionTaskLink a, SessionTaskLink b) {
                int byTime = Long.compare(b.updatedAt, a.updatedAt);
                if (byTime != 0) {
                    return byTime;
                }
                if (a.archived != b.archived) {
                    return a.archived ? 1 : -1;
                }
                return a.sessionId.compareTo(b.sessionId);
            }
        });
        return out;
    }

    static List<Map<String, Object>> findResumableTasks(Map<String, SessionMetadataStore.SessionMeta> snapshot) {
        if (snapshot == null || snapshot.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map.Entry<String, SessionMetadataStore.SessionMeta>> ordered =
                new ArrayList<Map.Entry<String, SessionMetadataStore.SessionMeta>>(snapshot.size());
        for (Map.Entry<String, SessionMetadataStore.SessionMeta> e : snapshot.entrySet()) {
            if (e.getValue() != null) {
                ordered.add(new AbstractMap.SimpleImmutableEntry<String, SessionMetadataStore.SessionMeta>(
                        e.getKey(), e.getValue()));
            }
        }
        Collections.sort(ordered, new Comparator<Map.Entry<String, SessionMetadataStore.SessionMeta>>() {
            @Override
            public int compare(Map.Entry<String, SessionMetadataStore.SessionMeta> a,
                               Map.Entry<String, SessionMetadataStore.SessionMeta> b) {
                return Long.compare(b.getValue().updatedAt, a.getValue().updatedAt);
            }
        });
        Map<String, List<SessionTaskLink>> byTask = new LinkedHashMap<String, List<SessionTaskLink>>();
        for (Map.Entry<String, SessionMetadataStore.SessionMeta> e : ordered) {
            SessionMetadataStore.SessionMeta m = e.getValue();
            Set<String> taskIds = new LinkedHashSet<String>();
            if (trimToNull(m.lastTaskId) != null) {
                taskIds.add(trimToNull(m.lastTaskId));
            }
            if (m.linkedTaskIds != null) {
                for (int i = m.linkedTaskIds.size() - 1; i >= 0; i--) {
                    String tid = trimToNull(m.linkedTaskIds.get(i));
                    if (tid != null) {
                        taskIds.add(tid);
                    }
                }
            }
            SessionTaskLink link = new SessionTaskLink(
                    e.getKey(), m.title, m.archived, m.archivedAt, m.updatedAt, m.lastTaskId);
            for (String tid : taskIds) {
                List<SessionTaskLink> list = byTask.get(tid);
                if (list == null) {
                    list = new ArrayList<SessionTaskLink>();
                    byTask.put(tid, list);
                }
                list.add(link);
            }
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(byTask.size());
        for (Map.Entry<String, List<SessionTaskLink>> entry : byTask.entrySet()) {
            List<SessionTaskLink> links = entry.getValue();
            List<String> allIds = new ArrayList<String>(links.size());
            List<String> archivedIds = new ArrayList<String>();
            List<String> activeIds = new ArrayList<String>();
            for (SessionTaskLink l : links) {
                allIds.add(l.sessionId);
                if (l.archived) {
                    archivedIds.add(l.sessionId);
                } else {
                    activeIds.add(l.sessionId);
                }
            }
            SessionTaskLink latest = links.get(0);
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("taskId", entry.getKey());
            item.put("sessionIds", allIds);
            item.put("archivedSessionIds", archivedIds);
            item.put("activeSessionIds", activeIds);
            item.put("lastSessionId", latest.sessionId);
            if (latest.title != null) {
                item.put("lastSessionTitle", latest.title);
            }
            item.put("lastSessionArchived", Boolean.valueOf(latest.archived));
            if (latest.archivedAt > 0L) {
                item.put("lastSessionArchivedAt", Long.valueOf(latest.archivedAt));
            }
            if (latest.updatedAt > 0L) {
                item.put("updatedAt", Long.valueOf(latest.updatedAt));
            }
            out.add(item);
        }
        return out;
    }

    static void applySessionLinkRecoveryFields(Map<String, Object> taskMap,
                                               String taskId,
                                               String primarySessionId,
                                               String status,
                                               SessionMetadataStore store) {
        if (taskMap == null) {
            return;
        }
        String cleanTaskId = trimToNull(taskId);
        String cleanPrimary = trimToNull(primarySessionId);
        List<SessionTaskLink> links = (store == null || cleanTaskId == null)
                ? Collections.<SessionTaskLink>emptyList()
                : store.findSessionLinksForTask(cleanTaskId);

        LinkedHashSet<String> sessionIdSet = new LinkedHashSet<String>();
        if (cleanPrimary != null) {
            sessionIdSet.add(cleanPrimary);
        }
        List<Map<String, Object>> linkedSessions = new ArrayList<Map<String, Object>>();
        SessionMetadataStore.SessionMeta primaryMeta = (store != null && cleanPrimary != null)
                ? store.get(cleanPrimary)
                : null;
        boolean primaryIncluded = false;
        for (SessionTaskLink link : links) {
            sessionIdSet.add(link.sessionId);
            linkedSessions.add(link.toMap());
            if (cleanPrimary != null && cleanPrimary.equals(link.sessionId)) {
                primaryIncluded = true;
            }
        }
        if (cleanPrimary != null && !primaryIncluded && primaryMeta != null) {
            linkedSessions.add(0, new SessionTaskLink(
                    cleanPrimary, primaryMeta.title, primaryMeta.archived,
                    primaryMeta.archivedAt, primaryMeta.updatedAt, primaryMeta.lastTaskId).toMap());
        }
        if (!sessionIdSet.isEmpty()) {
            taskMap.put("linkedSessionIds", new ArrayList<String>(sessionIdSet));
        }
        if (!linkedSessions.isEmpty()) {
            taskMap.put("linkedSessions", linkedSessions);
        }

        boolean primaryArchived = false;
        long primaryArchivedAt = 0L;
        String primarySessionTitle = null;
        if (primaryMeta != null) {
            primaryArchived = primaryMeta.archived;
            primaryArchivedAt = primaryMeta.archivedAt;
            primarySessionTitle = primaryMeta.title;
        } else if (!links.isEmpty()) {
            boolean allArchived = true;
            for (SessionTaskLink link : links) {
                if (!link.archived) {
                    allArchived = false;
                    break;
                }
            }
            if (allArchived) {
                primaryArchived = true;
                primaryArchivedAt = links.get(0).archivedAt;
                primarySessionTitle = links.get(0).title;
            }
        }
        taskMap.put("primarySessionArchived", Boolean.valueOf(primaryArchived));
        if (primaryArchived && primaryArchivedAt > 0L) {
            taskMap.put("primarySessionArchivedAt", Long.valueOf(primaryArchivedAt));
        }
        if (primarySessionTitle != null) {
            taskMap.put("primarySessionTitle", primarySessionTitle);
        }
        boolean cancelled = status != null && "CANCELLED".equalsIgnoreCase(status.trim());
        taskMap.put("resumableAcrossSessions", Boolean.valueOf(!cancelled));
    }

    static Map<String, Object> buildTaskRecoverySnapshot(TaskRecord task,
                                                         Collection<ExecutionRecord> executions,
                                                         Collection<SubmissionRecord> submissions,
                                                         Collection<EvidenceRecord> evidence,
                                                         Collection<DecisionRecord> decisions,
                                                         Collection<FactRecord> facts,
                                                         Collection<ExecutionReviewRecord> reviews,
                                                         SessionMetadataStore metadataStore) {
        if (task == null) {
            return null;
        }
        Map<String, Object> taskMap = HarnessPrimarySessionSupport.toTaskMap(task, executions, metadataStore);
        List<Map<String, Object>> subMaps = new ArrayList<Map<String, Object>>();
        if (submissions != null) {
            for (SubmissionRecord sub : submissions) {
                if (sub != null && task.getTaskId() != null && task.getTaskId().equals(sub.getTaskId())) {
                    subMaps.add(toPlainMap(sub));
                }
            }
        }
        stampSubmissionVersionsAndDeliverables(subMaps);
        List<Map<String, Object>> evMaps = new ArrayList<Map<String, Object>>();
        if (evidence != null) {
            for (EvidenceRecord ev : evidence) {
                if (ev != null) {
                    evMaps.add(toPlainMap(ev));
                }
            }
        }
        List<Map<String, Object>> decMaps = new ArrayList<Map<String, Object>>();
        if (decisions != null) {
            for (DecisionRecord dec : decisions) {
                if (dec != null) {
                    decMaps.add(toPlainMap(dec));
                }
            }
        }
        List<Map<String, Object>> factMaps = new ArrayList<Map<String, Object>>();
        if (facts != null) {
            for (FactRecord fact : facts) {
                if (fact != null) {
                    factMaps.add(toPlainMap(fact));
                }
            }
        }
        List<Map<String, Object>> revMaps = new ArrayList<Map<String, Object>>();
        if (reviews != null) {
            for (ExecutionReviewRecord rev : reviews) {
                if (rev != null) {
                    revMaps.add(toPlainMap(rev));
                }
            }
        }
        attachResumableContextToTaskMap(taskMap, subMaps, evMaps, decMaps, factMaps, revMaps);
        return taskMap;
    }

    @SuppressWarnings("unchecked")
    static void enrichOverviewMaps(Map<String, Object> overviewOut) {
        if (overviewOut == null) {
            return;
        }
        List<Map<String, Object>> submissions = asMapList(overviewOut.get("submissions"));
        stampSubmissionVersionsAndDeliverables(submissions);

        List<Map<String, Object>> tasks = asMapList(overviewOut.get("tasks"));
        if (tasks.isEmpty()) {
            return;
        }
        List<Map<String, Object>> evidence = asMapList(overviewOut.get("evidence"));
        List<Map<String, Object>> decisions = asMapList(overviewOut.get("decisions"));
        List<Map<String, Object>> facts = asMapList(overviewOut.get("facts"));
        List<Map<String, Object>> reviews = asMapList(overviewOut.get("executionReviews"));
        String scopeKey = asTrimmedString(overviewOut.get("scopeKey"));
        SessionMetadataStore store = SessionMetadataStore.resolveForScope(scopeKey);

        List<Map<String, Object>> resumableTasks = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> taskMap : tasks) {
            String taskId = asTrimmedString(taskMap.get("taskId"));
            String primarySessionId = asTrimmedString(taskMap.get(HarnessPrimarySessionSupport.METADATA_KEY));
            String status = asTrimmedString(taskMap.get("status"));
            applySessionLinkRecoveryFields(taskMap, taskId, primarySessionId, status, store);
            attachResumableContextToTaskMap(taskMap, submissions, evidence, decisions, facts, reviews);
            if (!"CANCELLED".equalsIgnoreCase(status == null ? "" : status)) {
                Map<String, Object> summary = new LinkedHashMap<String, Object>();
                summary.put("taskId", taskId);
                summary.put("title", asTrimmedString(taskMap.get("title")));
                summary.put("status", status);
                if (primarySessionId != null) {
                    summary.put("primarySessionId", primarySessionId);
                }
                summary.put("primarySessionArchived", Boolean.valueOf(Boolean.TRUE.equals(taskMap.get("primarySessionArchived"))));
                if (taskMap.get("primarySessionArchivedAt") != null) {
                    summary.put("primarySessionArchivedAt", taskMap.get("primarySessionArchivedAt"));
                }
                if (taskMap.get("linkedSessionIds") != null) {
                    summary.put("linkedSessionIds", taskMap.get("linkedSessionIds"));
                }
                if (taskMap.get("latestSubmissionVersion") != null) {
                    summary.put("latestSubmissionVersion", taskMap.get("latestSubmissionVersion"));
                }
                if (taskMap.get("resumableContext") != null) {
                    summary.put("resumableContext", taskMap.get("resumableContext"));
                }
                resumableTasks.add(summary);
            }
        }
        overviewOut.put("resumableTasks", resumableTasks);
    }

    static void stampSubmissionVersionsAndDeliverables(List<Map<String, Object>> submissions) {
        if (submissions == null || submissions.isEmpty()) {
            return;
        }
        Map<String, List<Map<String, Object>>> byTask = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (Map<String, Object> sub : submissions) {
            if (sub == null) {
                continue;
            }
            String tid = asTrimmedString(sub.get("taskId"));
            String bucket = tid == null ? "__global__" : tid;
            List<Map<String, Object>> list = byTask.get(bucket);
            if (list == null) {
                list = new ArrayList<Map<String, Object>>();
                byTask.put(bucket, list);
            }
            list.add(sub);
        }
        for (List<Map<String, Object>> list : byTask.values()) {
            List<Map<String, Object>> chronological = new ArrayList<Map<String, Object>>(list);
            Collections.sort(chronological, new Comparator<Map<String, Object>>() {
                @Override
                public int compare(Map<String, Object> a, Map<String, Object> b) {
                    long ta = asLong(a.get("createdAtEpochMs"));
                    long tb = asLong(b.get("createdAtEpochMs"));
                    int cmp = Long.compare(ta, tb);
                    if (cmp != 0) {
                        return cmp;
                    }
                    String ida = asTrimmedString(a.get("submissionId"));
                    String idb = asTrimmedString(b.get("submissionId"));
                    return (ida == null ? "" : ida).compareTo(idb == null ? "" : idb);
                }
            });
            for (int i = 0; i < chronological.size(); i++) {
                Map<String, Object> sub = chronological.get(i);
                String existingVer = SessionDeliverableSupport.normalizeSubmissionVersion(sub.get("submissionVersion"));
                String version = existingVer != null ? existingVer : ("v" + (i + 1));
                sub.put("submissionVersion", version);
                String producer = SessionDeliverableSupport.resolveActorLabel(sub.get("producer"), sub.get("submitter"));
                if (producer != null) {
                    sub.put("producer", producer);
                }
                String verification = asTrimmedString(sub.get("verificationSummary"));
                if (verification == null) {
                    verification = asTrimmedString(sub.get("verificationNotes"));
                }
                if (verification != null) {
                    sub.put("verificationSummary", verification);
                }
                List<String> uncovered = SessionDeliverableSupport.collectUncoveredItems(sub);
                if (!uncovered.isEmpty()) {
                    sub.put("uncoveredItems", uncovered);
                }
                List<Map<String, Object>> items = SessionDeliverableSupport.buildSubmissionDeliverables(sub, version);
                sub.put("deliverableItems", items);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void attachResumableContextToTaskMap(Map<String, Object> taskMap,
                                                        List<Map<String, Object>> allSubmissions,
                                                        List<Map<String, Object>> allEvidence,
                                                        List<Map<String, Object>> allDecisions,
                                                        List<Map<String, Object>> allFacts,
                                                        List<Map<String, Object>> allReviews) {
        String taskId = asTrimmedString(taskMap.get("taskId"));
        if (taskId == null) {
            return;
        }
        List<Map<String, Object>> taskSubs = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> sub : allSubmissions) {
            if (taskId.equals(asTrimmedString(sub.get("taskId")))) {
                taskSubs.add(sub);
            }
        }
        String preferredSubId = asTrimmedString(taskMap.get("submissionId"));
        Map<String, Object> latestSub = null;
        for (Map<String, Object> sub : taskSubs) {
            if (preferredSubId != null && preferredSubId.equals(asTrimmedString(sub.get("submissionId")))) {
                latestSub = sub;
                break;
            }
        }
        if (latestSub == null && !taskSubs.isEmpty()) {
            latestSub = taskSubs.get(taskSubs.size() - 1);
            long bestTs = asLong(latestSub.get("createdAtEpochMs"));
            for (Map<String, Object> sub : taskSubs) {
                long ts = asLong(sub.get("createdAtEpochMs"));
                if (ts >= bestTs) {
                    bestTs = ts;
                    latestSub = sub;
                }
            }
        }

        // Results: completion claims + verified facts
        LinkedHashSet<String> results = new LinkedHashSet<String>();
        if (latestSub != null) {
            String claim = asTrimmedString(latestSub.get("completionClaim"));
            if (claim != null) {
                results.add(claim);
            }
            String latestVer = asTrimmedString(latestSub.get("submissionVersion"));
            if (latestVer != null) {
                taskMap.put("latestSubmissionVersion", latestVer);
            }
        }
        for (Map<String, Object> fact : allFacts) {
            if (taskId.equals(asTrimmedString(fact.get("taskId")))) {
                String stmt = asTrimmedString(fact.get("statement"));
                if (stmt != null) {
                    results.add(stmt);
                }
            }
        }

        // Constraints / restrictions: task metadata constraints/restrictions + task decisions
        LinkedHashSet<String> constraints = new LinkedHashSet<String>();
        Object rawMeta = taskMap.get("metadata");
        if (rawMeta instanceof Map) {
            Map<String, Object> meta = (Map<String, Object>) rawMeta;
            addStringValues(constraints, meta.get("constraints"));
            addStringValues(constraints, meta.get("restrictions"));
        }
        for (Map<String, Object> dec : allDecisions) {
            if (!taskId.equals(asTrimmedString(dec.get("taskId")))) {
                continue;
            }
            String q = asTrimmedString(dec.get("question"));
            String chosen = asTrimmedString(dec.get("chosenOption"));
            String st = asTrimmedString(dec.get("status"));
            if (q != null || chosen != null) {
                StringBuilder sb = new StringBuilder();
                if (st != null && !DecisionStatus.PROPOSED.name().equalsIgnoreCase(st)) {
                    sb.append("[").append(st.toUpperCase(Locale.ROOT)).append("] ");
                }
                if (q != null) {
                    sb.append(q);
                }
                if (chosen != null) {
                    if (q != null) {
                        sb.append(": ");
                    }
                    sb.append(chosen);
                }
                constraints.add(sb.toString());
            }
        }

        // Evidence: task-scoped + linked from latest submission
        Set<String> latestSubEvIds = new LinkedHashSet<String>();
        if (latestSub != null) {
            addStringValues(latestSubEvIds, latestSub.get("evidenceIds"));
        }
        List<Map<String, Object>> taskEvidence = new ArrayList<Map<String, Object>>();
        Set<String> seenEvIds = new LinkedHashSet<String>();
        for (Map<String, Object> ev : allEvidence) {
            String evId = asTrimmedString(ev.get("evidenceId"));
            boolean match = taskId.equals(asTrimmedString(ev.get("taskId")))
                    || (evId != null && latestSubEvIds.contains(evId));
            if (!match) {
                continue;
            }
            String key = evId != null ? evId : String.valueOf(taskEvidence.size());
            if (!seenEvIds.add(key)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            if (evId != null) row.put("evidenceId", evId);
            String kind = asTrimmedString(ev.get("kind"));
            if (kind != null) row.put("kind", kind);
            String summary = asTrimmedString(ev.get("summary"));
            if (summary != null) row.put("summary", summary);
            String location = asTrimmedString(ev.get("location"));
            if (location != null) row.put("location", location);
            long createdAt = asLong(ev.get("createdAtEpochMs"));
            if (createdAt > 0L) row.put("createdAtEpochMs", Long.valueOf(createdAt));
            taskEvidence.add(row);
        }

        // Deliverables: latest submission first, then earlier submission versions
        List<Map<String, Object>> taskDeliverables = new ArrayList<Map<String, Object>>();
        if (latestSub != null) {
            taskDeliverables.addAll(asMapList(latestSub.get("deliverableItems")));
        }
        for (int i = taskSubs.size() - 1; i >= 0; i--) {
            Map<String, Object> sub = taskSubs.get(i);
            if (sub == latestSub) {
                continue;
            }
            taskDeliverables.addAll(asMapList(sub.get("deliverableItems")));
        }
        if (!taskDeliverables.isEmpty()) {
            taskMap.put("deliverableItems", taskDeliverables);
        }

        // Unfinished items: blockedReason + knownGaps + residualRisks + blocking findings + unchecked plan items
        LinkedHashSet<String> unfinished = new LinkedHashSet<String>();
        String blockedReason = asTrimmedString(taskMap.get("blockedReason"));
        if (blockedReason != null) {
            unfinished.add(blockedReason);
        }
        if (latestSub != null) {
            unfinished.addAll(SessionDeliverableSupport.collectUncoveredItems(latestSub));
        }
        String latestSubId = latestSub == null ? null : asTrimmedString(latestSub.get("submissionId"));
        for (Map<String, Object> rev : allReviews) {
            boolean match = taskId.equals(asTrimmedString(rev.get("taskId")))
                    || (latestSubId != null && latestSubId.equals(asTrimmedString(rev.get("submissionId"))));
            if (!match) {
                continue;
            }
            for (Map<String, Object> finding : asMapList(rev.get("findings"))) {
                String sev = asTrimmedString(finding.get("severity"));
                boolean blocking = Boolean.TRUE.equals(finding.get("blocking"))
                        || ReviewFinding.Severity.CRITICAL.name().equalsIgnoreCase(sev)
                        || ReviewFinding.Severity.ERROR.name().equalsIgnoreCase(sev);
                if (blocking) {
                    String fs = asTrimmedString(finding.get("summary"));
                    if (fs != null) {
                        unfinished.add(fs);
                    }
                }
            }
        }
        extractUncheckedPlanItems(asTrimmedString(taskMap.get("plan")), unfinished);

        Map<String, Object> ctx = new LinkedHashMap<String, Object>();
        String originSid = asTrimmedString(taskMap.get(HarnessPrimarySessionSupport.METADATA_KEY));
        if (originSid != null) {
            ctx.put("originSessionId", originSid);
        }
        String originTitle = asTrimmedString(taskMap.get("primarySessionTitle"));
        if (originTitle != null) {
            ctx.put("originSessionTitle", originTitle);
        }
        ctx.put("originSessionArchived", Boolean.valueOf(Boolean.TRUE.equals(taskMap.get("primarySessionArchived"))));
        if (taskMap.get("primarySessionArchivedAt") != null) {
            ctx.put("originSessionArchivedAt", taskMap.get("primarySessionArchivedAt"));
        }
        if (taskMap.get("latestSubmissionVersion") != null) {
            ctx.put("latestSubmissionVersion", taskMap.get("latestSubmissionVersion"));
        }
        ctx.put("results", new ArrayList<String>(results));
        ctx.put("constraints", new ArrayList<String>(constraints));
        ctx.put("evidence", taskEvidence);
        ctx.put("deliverables", taskDeliverables);
        ctx.put("unfinishedItems", new ArrayList<String>(unfinished));
        taskMap.put("resumableContext", ctx);
    }

    private static void extractUncheckedPlanItems(String plan, Set<String> target) {
        if (plan == null || plan.trim().isEmpty()) {
            return;
        }
        for (String line : plan.replace('\r', '\n').split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("- [ ] ") || trimmed.startsWith("* [ ] ")) {
                String text = trimmed.substring(6).trim();
                if (!text.isEmpty()) {
                    target.add(text);
                }
            }
        }
    }

    private static void addStringValues(Set<String> target, Object raw) {
        if (raw == null) {
            return;
        }
        if (raw instanceof String) {
            String v = trimToNull((String) raw);
            if (v != null) {
                target.add(v);
            }
            return;
        }
        if (raw instanceof Collection) {
            for (Object item : (Collection<?>) raw) {
                if (item != null) {
                    String v = trimToNull(String.valueOf(item));
                    if (v != null) {
                        target.add(v);
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object raw) {
        if (!(raw instanceof Collection)) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Object item : (Collection<?>) raw) {
            if (item instanceof Map) {
                out.add((Map<String, Object>) item);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> toPlainMap(Object value) {
        Object plain = HarnessJson.convert(value, Object.class);
        return plain instanceof Map
                ? new LinkedHashMap<String, Object>((Map<String, Object>) plain)
                : new LinkedHashMap<String, Object>();
    }

    private static long asLong(Object raw) {
        if (raw instanceof Number) {
            return ((Number) raw).longValue();
        }
        if (raw instanceof String) {
            try {
                return Long.parseLong(((String) raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return 0L;
    }

    private static String asTrimmedString(Object raw) {
        return raw == null ? null : trimToNull(String.valueOf(raw));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }
}
