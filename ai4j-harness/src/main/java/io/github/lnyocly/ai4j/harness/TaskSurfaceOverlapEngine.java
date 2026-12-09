package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure read-only bounded cross-task and cross-edge write-surface overlap engine (RFC #4998).
 *
 * <p>Guarantees zero DB schema migrations, zero WAL writes, bounded candidate reads
 * ({@link #MAX_OVERLAP_CANDIDATE_TASKS} + 1 truncation probe), parent/child and
 * {@code DEPENDS_ON} exclusions, content-addressed extraction caching, 8 KiB hotspot-first
 * {@code <collision>} XML budgeting, and 2 KiB bounded Resident CEO / Ambient wake digests.</p>
 */
public final class TaskSurfaceOverlapEngine {

    public static final int MAX_OVERLAP_CANDIDATE_TASKS = 64;
    public static final int MAX_CREATE_OVERLAP_HINTS = 3;
    public static final int DISPATCH_COLLISION_BUDGET_BYTES = 8192;
    public static final int WAKE_DIGEST_BUDGET_BYTES = 2048;
    public static final int MAX_WAKE_IN_FLIGHT_TASKS = 15;

    private TaskSurfaceOverlapEngine() {
    }

    /** Snapshot data used by pure overlap computations. */
    static final class CandidateEntry {
        final TaskRecord task;
        final String nodeId;
        final DeclaredWriteSurfaceExtractor.ExtractedSurface planSurface;
        final Set<String> submittedFiles;

        CandidateEntry(TaskRecord task,
                       String nodeId,
                       DeclaredWriteSurfaceExtractor.ExtractedSurface planSurface,
                       Set<String> submittedFiles) {
            this.task = task;
            this.nodeId = nodeId;
            this.planSurface = planSurface;
            this.submittedFiles = submittedFiles;
        }
    }

    public static SurfaceOverlapReport computeAgendaOverlaps(HarnessStore store, String scopeKey) {
        if (store == null) {
            return SurfaceOverlapReport.empty(MAX_OVERLAP_CANDIDATE_TASKS);
        }
        final String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        if (store instanceof HarnessIncrementalStore) {
            return ((HarnessIncrementalStore) store).inReadTransaction(
                    new HarnessIncrementalStore.ReadTransactionAction<SurfaceOverlapReport>() {
                        @Override
                        public SurfaceOverlapReport execute(HarnessIncrementalStore.ReadContext ctx) {
                            return computeAgendaOverlapsInContext(ctx, normalizedScope);
                        }
                    });
        }
        HarnessState state = store.load();
        return computeAgendaOverlapsFromState(state, normalizedScope);
    }

    public static SurfaceOverlapReport computeAgendaOverlapsInContext(HarnessIncrementalStore.ReadContext ctx,
                                                                      String normalizedScope) {
        List<TaskRecord> eligible = collectActiveCandidatesFromContext(ctx, normalizedScope, false);
        boolean truncated = eligible.size() > MAX_OVERLAP_CANDIDATE_TASKS;
        List<TaskRecord> bounded = truncated ? eligible.subList(0, MAX_OVERLAP_CANDIDATE_TASKS) : eligible;
        if (bounded.size() < 2) {
            return SurfaceOverlapReport.builder()
                    .overlaps(new ArrayList<SurfaceOverlapAdvisory>())
                    .truncated(truncated)
                    .candidateCount(bounded.size())
                    .cap(MAX_OVERLAP_CANDIDATE_TASKS)
                    .build();
        }
        List<RelationRecord> relations = ctx.listRelations(normalizedScope);
        List<CandidateEntry> entries = hydrateEntriesFromContext(ctx, bounded);
        List<SurfaceOverlapAdvisory> pairs = computePairwiseOverlaps(entries, relations);
        return SurfaceOverlapReport.builder()
                .overlaps(pairs)
                .truncated(truncated)
                .candidateCount(bounded.size())
                .cap(MAX_OVERLAP_CANDIDATE_TASKS)
                .build();
    }

    public static SurfaceOverlapReport computeAgendaOverlapsFromState(HarnessState state, String normalizedScope) {
        if (state == null) {
            return SurfaceOverlapReport.empty(MAX_OVERLAP_CANDIDATE_TASKS);
        }
        state.ensureCollections();
        List<TaskRecord> eligible = collectActiveCandidatesFromState(state, normalizedScope, false);
        boolean truncated = eligible.size() > MAX_OVERLAP_CANDIDATE_TASKS;
        List<TaskRecord> bounded = truncated ? eligible.subList(0, MAX_OVERLAP_CANDIDATE_TASKS) : eligible;
        if (bounded.size() < 2) {
            return SurfaceOverlapReport.builder()
                    .overlaps(new ArrayList<SurfaceOverlapAdvisory>())
                    .truncated(truncated)
                    .candidateCount(bounded.size())
                    .cap(MAX_OVERLAP_CANDIDATE_TASKS)
                    .build();
        }
        List<RelationRecord> relations = new ArrayList<RelationRecord>(state.getRelations().values());
        List<CandidateEntry> entries = hydrateEntriesFromState(state, bounded);
        List<SurfaceOverlapAdvisory> pairs = computePairwiseOverlaps(entries, relations);
        return SurfaceOverlapReport.builder()
                .overlaps(pairs)
                .truncated(truncated)
                .candidateCount(bounded.size())
                .cap(MAX_OVERLAP_CANDIDATE_TASKS)
                .build();
    }

    public static SurfaceOverlapReport findOverlapsForTask(HarnessStore store,
                                                           final String taskId,
                                                           String scopeKey) {
        String cleanId = HarnessSupport.trimToNull(taskId);
        if (store == null || cleanId == null) {
            return SurfaceOverlapReport.empty(MAX_OVERLAP_CANDIDATE_TASKS);
        }
        final String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        if (store instanceof HarnessIncrementalStore) {
            return ((HarnessIncrementalStore) store).inReadTransaction(
                    new HarnessIncrementalStore.ReadTransactionAction<SurfaceOverlapReport>() {
                        @Override
                        public SurfaceOverlapReport execute(HarnessIncrementalStore.ReadContext ctx) {
                            TaskRecord target = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, cleanId, TaskRecord.class);
                            if (target == null) {
                                return SurfaceOverlapReport.empty(MAX_OVERLAP_CANDIDATE_TASKS);
                            }
                            String effectiveScope = normalizedScope != null
                                    ? normalizedScope : HarnessSupport.normalizeScope(target.getScopeKey());
                            List<TaskRecord> others = collectActiveCandidatesFromContext(ctx, effectiveScope, false);
                            boolean truncated = others.size() > MAX_OVERLAP_CANDIDATE_TASKS;
                            List<TaskRecord> bounded = truncated ? others.subList(0, MAX_OVERLAP_CANDIDATE_TASKS) : others;
                            List<RelationRecord> relations = ctx.listRelations(effectiveScope);
                            CandidateEntry targetEntry = hydrateSingleFromContext(ctx, target);
                            List<CandidateEntry> peerEntries = hydrateEntriesFromContext(ctx, bounded);
                            List<SurfaceOverlapAdvisory> hits = findPeerOverlaps(targetEntry, peerEntries, relations);
                            return SurfaceOverlapReport.builder()
                                    .overlaps(hits)
                                    .truncated(truncated)
                                    .candidateCount(bounded.size())
                                    .cap(MAX_OVERLAP_CANDIDATE_TASKS)
                                    .build();
                        }
                    });
        }
        HarnessState state = store.load();
        if (state == null) {
            return SurfaceOverlapReport.empty(MAX_OVERLAP_CANDIDATE_TASKS);
        }
        state.ensureCollections();
        TaskRecord target = state.getTasks().get(cleanId);
        if (target == null) {
            return SurfaceOverlapReport.empty(MAX_OVERLAP_CANDIDATE_TASKS);
        }
        String effectiveScope = normalizedScope != null
                ? normalizedScope : HarnessSupport.normalizeScope(target.getScopeKey());
        List<TaskRecord> others = collectActiveCandidatesFromState(state, effectiveScope, false);
        boolean truncated = others.size() > MAX_OVERLAP_CANDIDATE_TASKS;
        List<TaskRecord> bounded = truncated ? others.subList(0, MAX_OVERLAP_CANDIDATE_TASKS) : others;
        List<RelationRecord> relations = new ArrayList<RelationRecord>(state.getRelations().values());
        CandidateEntry targetEntry = hydrateSingleFromState(state, target);
        List<CandidateEntry> peerEntries = hydrateEntriesFromState(state, bounded);
        List<SurfaceOverlapAdvisory> hits = findPeerOverlaps(targetEntry, peerEntries, relations);
        return SurfaceOverlapReport.builder()
                .overlaps(hits)
                .truncated(truncated)
                .candidateCount(bounded.size())
                .cap(MAX_OVERLAP_CANDIDATE_TASKS)
                .build();
    }

    /**
     * Lightweight advisory overlap preview for {@code task create}: checks active/in-review/blocked
     * plus recently updated {@code PLANNED} leaf tasks via exact/prefix paths AND zero-LLM token overlap.
     */
    public static SurfaceOverlapReport previewCreateOverlaps(HarnessStore store,
                                                             String scopeKey,
                                                             String draftTitle,
                                                             String draftGoal,
                                                             String draftPlan,
                                                             String parentTaskId,
                                                             String excludeTaskId) {
        if (store == null) {
            return SurfaceOverlapReport.empty(MAX_OVERLAP_CANDIDATE_TASKS);
        }
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        String combinedDraft = joinNonBlank(draftGoal, draftTitle, draftPlan);
        DeclaredWriteSurfaceExtractor.ExtractedSurface draftSurface =
                DeclaredWriteSurfaceExtractor.extractCached(combinedDraft);
        Set<String> draftTokens = DeclaredWriteSurfaceExtractor.extractOverlapTokens(draftTitle, draftGoal);

        if (draftSurface.isEmpty() && draftTokens.isEmpty()) {
            return SurfaceOverlapReport.empty(MAX_OVERLAP_CANDIDATE_TASKS);
        }

        final String cleanExclude = HarnessSupport.trimToNull(excludeTaskId);
        List<TaskRecord> candidates;
        List<RelationRecord> relations;
        List<CandidateEntry> entries;
        boolean truncated;

        if (store instanceof HarnessIncrementalStore) {
            final String effScope = normalizedScope;
            final List<CandidateEntry> loadedEntries = new ArrayList<CandidateEntry>();
            final List<RelationRecord> loadedRels = new ArrayList<RelationRecord>();
            final boolean[] truncFlag = new boolean[1];
            final int[] candCount = new int[1];
            ((HarnessIncrementalStore) store).inReadTransaction(
                    new HarnessIncrementalStore.ReadTransactionAction<Void>() {
                        @Override
                        public Void execute(HarnessIncrementalStore.ReadContext ctx) {
                            List<TaskRecord> raw = removeExcludedTask(
                                    collectActiveCandidatesFromContext(ctx, effScope, true), cleanExclude);
                            truncFlag[0] = raw.size() > MAX_OVERLAP_CANDIDATE_TASKS;
                            List<TaskRecord> bounded = truncFlag[0] ? raw.subList(0, MAX_OVERLAP_CANDIDATE_TASKS) : raw;
                            candCount[0] = bounded.size();
                            loadedRels.addAll(ctx.listRelations(effScope));
                            loadedEntries.addAll(hydrateEntriesFromContext(ctx, bounded));
                            return null;
                        }
                    });
            entries = loadedEntries;
            relations = loadedRels;
            truncated = truncFlag[0];
            candidates = null;
        } else {
            HarnessState state = store.load();
            if (state == null) {
                return SurfaceOverlapReport.empty(MAX_OVERLAP_CANDIDATE_TASKS);
            }
            state.ensureCollections();
            candidates = removeExcludedTask(
                    collectActiveCandidatesFromState(state, normalizedScope, true), cleanExclude);
            truncated = candidates.size() > MAX_OVERLAP_CANDIDATE_TASKS;
            List<TaskRecord> bounded = truncated ? candidates.subList(0, MAX_OVERLAP_CANDIDATE_TASKS) : candidates;
            relations = new ArrayList<RelationRecord>(state.getRelations().values());
            entries = hydrateEntriesFromState(state, bounded);
        }

        Set<String> excludedIds = new HashSet<String>();
        if (cleanExclude != null) {
            excludedIds.add(cleanExclude);
        }
        String cleanParent = HarnessSupport.trimToNull(parentTaskId);
        if (cleanParent != null) {
            excludedIds.add(cleanParent);
            excludedIds.addAll(collectAncestorIds(cleanParent, relations));
        }

        TaskRecord syntheticDraft = TaskRecord.builder()
                .taskId("__draft__")
                .title(draftTitle == null ? "" : draftTitle)
                .goal(draftGoal == null ? "" : draftGoal)
                .plan(draftPlan == null ? "" : draftPlan)
                .status(TaskStatus.PLANNED)
                .build();
        CandidateEntry draftEntry = new CandidateEntry(
                syntheticDraft, null, draftSurface, Collections.<String>emptySet());

        List<SurfaceOverlapAdvisory> matches = new ArrayList<SurfaceOverlapAdvisory>();
        for (CandidateEntry peer : entries) {
            String peerId = peer.task.getTaskId();
            if (peerId == null || excludedIds.contains(peerId)) {
                continue;
            }
            SurfaceOverlapAdvisory surfaceHit = matchPair(draftEntry, peer);
            int tokenScore = countTokenIntersection(draftTokens,
                    DeclaredWriteSurfaceExtractor.extractOverlapTokens(peer.task.getTitle(), peer.task.getGoal()));

            boolean hasNonHotspotPath = surfaceHit != null
                    && !SurfaceOverlapAdvisory.CONFIDENCE_LOW.equals(surfaceHit.getConfidence());
            if (hasNonHotspotPath) {
                surfaceHit.setTokenOverlapScore(tokenScore);
                matches.add(surfaceHit);
            } else if (tokenScore >= 2) {
                List<String> sharedPaths = surfaceHit == null ? Collections.<String>emptyList() : surfaceHit.getPaths();
                matches.add(SurfaceOverlapAdvisory.builder()
                        .taskId("__draft__")
                        .title(syntheticDraft.getTitle())
                        .status(TaskStatus.PLANNED.name())
                        .targetTaskId(peerId)
                        .targetTitle(peer.task.getTitle())
                        .targetStatus(peer.task.getStatus() == null ? "PLANNED" : peer.task.getStatus().name())
                        .targetNodeId(peer.nodeId)
                        .paths(new ArrayList<String>(sharedPaths))
                        .confidence(sharedPaths.isEmpty() ? SurfaceOverlapAdvisory.CONFIDENCE_LOW : surfaceHit.getConfidence())
                        .source(sharedPaths.isEmpty() ? SurfaceOverlapAdvisory.SOURCE_TOKEN_HINT : surfaceHit.getSource())
                        .tokenOverlapScore(tokenScore)
                        .build());
            }
        }

        sortAdvisories(matches);
        List<SurfaceOverlapAdvisory> top = matches.size() > MAX_CREATE_OVERLAP_HINTS
                ? new ArrayList<SurfaceOverlapAdvisory>(matches.subList(0, MAX_CREATE_OVERLAP_HINTS))
                : matches;
        return SurfaceOverlapReport.builder()
                .overlaps(top)
                .truncated(truncated)
                .candidateCount(entries.size())
                .cap(MAX_OVERLAP_CANDIDATE_TASKS)
                .build();
    }

    /**
     * Renders backward-compatible {@code <collision>} XML lines under an 8 KiB UTF-8 byte budget,
     * keeping high/medium business collisions first and shedding low-confidence hotspots first.
     */
    public static String renderCollisionContextXml(SurfaceOverlapReport report) {
        return SurfaceOverlapContextRenderer.renderCollisionContextXml(report);
    }

    /**
     * Builds a strictly bounded ({@code <= 2048} UTF-8 bytes) Active Fleet &amp; Surface Overlap
     * digest for Resident CEO / Ambient daemon wakes without leaking foreign plan bodies.
     */
    public static String buildResidentWakeDigest(HarnessStore store, String scopeKey) {
        if (store == null) {
            return "";
        }
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        HarnessState state = store.load();
        if (state == null) {
            return "";
        }
        state.ensureCollections();
        List<TaskRecord> activeTasks = collectActiveCandidatesFromState(state, normalizedScope, false);
        SurfaceOverlapReport report = computeAgendaOverlapsFromState(state, normalizedScope);
        return SurfaceOverlapContextRenderer.renderResidentWakeDigest(state, activeTasks, report);
    }

    // ---- Internal Helpers ----

    private static List<TaskRecord> collectActiveCandidatesFromContext(HarnessIncrementalStore.ReadContext ctx,
                                                                       String normalizedScope,
                                                                       boolean includePlanned) {
        List<TaskRecord> out = new ArrayList<TaskRecord>();
        TaskStatus[] statuses = new TaskStatus[]{
                TaskStatus.ACTIVE, TaskStatus.IN_REVIEW, TaskStatus.WAITING, TaskStatus.BLOCKED, TaskStatus.PLANNED
        };
        Set<String> seen = new HashSet<String>();
        for (TaskStatus status : statuses) {
            List<HarnessEntityRecord> rows = ctx.listEntitiesByType(
                    HarnessEntityIndex.TYPE_TASK, normalizedScope, status.name());
            for (HarnessEntityRecord row : rows) {
                TaskRecord t = row == null ? null : row.decode(TaskRecord.class);
                if (!isEligibleCandidate(t, normalizedScope, includePlanned)) {
                    continue;
                }
                if (seen.add(t.getTaskId())) {
                    out.add(t);
                }
            }
        }
        sortTasksByRecent(out);
        return out;
    }

    private static List<TaskRecord> collectActiveCandidatesFromState(HarnessState state,
                                                                     String normalizedScope,
                                                                     boolean includePlanned) {
        List<TaskRecord> out = new ArrayList<TaskRecord>();
        for (TaskRecord t : state.getTasks().values()) {
            if (isEligibleCandidate(t, normalizedScope, includePlanned)) {
                out.add(t);
            }
        }
        sortTasksByRecent(out);
        return out;
    }

    private static boolean isEligibleCandidate(TaskRecord t, String normalizedScope, boolean includePlanned) {
        if (t == null || t.getTaskId() == null || t.getStatus() == null) {
            return false;
        }
        if (!HarnessSupport.visibleScope(t.getScopeKey(), normalizedScope)) {
            return false;
        }
        TaskStatus s = t.getStatus();
        if (s == TaskStatus.DONE || s == TaskStatus.CANCELLED) {
            return false;
        }
        if (s == TaskStatus.PLANNED) {
            return includePlanned || t.getLastExecutionId() != null;
        }
        if (s == TaskStatus.BLOCKED) {
            return includePlanned || t.getLastExecutionId() != null || t.getSubmissionId() != null;
        }
        return s == TaskStatus.ACTIVE || s == TaskStatus.IN_REVIEW || s == TaskStatus.WAITING;
    }

    private static List<CandidateEntry> hydrateEntriesFromContext(HarnessIncrementalStore.ReadContext ctx,
                                                                  List<TaskRecord> tasks) {
        List<CandidateEntry> list = new ArrayList<CandidateEntry>(tasks.size());
        for (TaskRecord t : tasks) {
            list.add(hydrateSingleFromContext(ctx, t));
        }
        return list;
    }

    private static CandidateEntry hydrateSingleFromContext(HarnessIncrementalStore.ReadContext ctx, TaskRecord t) {
        String nodeId = HarnessSupport.trimToNull(t.getTargetNodeId());
        if (t.getLastExecutionId() != null) {
            ExecutionRecord exec = ctx.getEntityAs(
                    HarnessEntityIndex.TYPE_EXECUTION, t.getLastExecutionId(), ExecutionRecord.class);
            if (exec != null) {
                String assigned = HarnessSupport.trimToNull(exec.getAssignedNodeId());
                if (assigned != null) {
                    nodeId = assigned;
                } else if (HarnessSupport.trimToNull(exec.getTargetNodeId()) != null) {
                    nodeId = exec.getTargetNodeId().trim();
                }
            }
        }
        Set<String> submitted = new LinkedHashSet<String>();
        if (t.getSubmissionId() != null) {
            SubmissionRecord sub = ctx.getEntityAs(
                    HarnessEntityIndex.TYPE_SUBMISSION, t.getSubmissionId(), SubmissionRecord.class);
            collectSubmissionPaths(sub, submitted);
        }
        DeclaredWriteSurfaceExtractor.ExtractedSurface surface =
                DeclaredWriteSurfaceExtractor.extractCached(joinNonBlank(t.getGoal(), t.getPlan()));
        return new CandidateEntry(t, nodeId, surface, submitted);
    }

    private static List<CandidateEntry> hydrateEntriesFromState(HarnessState state, List<TaskRecord> tasks) {
        List<CandidateEntry> list = new ArrayList<CandidateEntry>(tasks.size());
        for (TaskRecord t : tasks) {
            list.add(hydrateSingleFromState(state, t));
        }
        return list;
    }

    private static CandidateEntry hydrateSingleFromState(HarnessState state, TaskRecord t) {
        String nodeId = resolveTaskNodeFromState(state, t);
        Set<String> submitted = new LinkedHashSet<String>();
        if (t.getSubmissionId() != null) {
            collectSubmissionPaths(state.getSubmissions().get(t.getSubmissionId()), submitted);
        }
        DeclaredWriteSurfaceExtractor.ExtractedSurface surface =
                DeclaredWriteSurfaceExtractor.extractCached(joinNonBlank(t.getGoal(), t.getPlan()));
        return new CandidateEntry(t, nodeId, surface, submitted);
    }

    static String resolveTaskNodeFromState(HarnessState state, TaskRecord t) {
        String nodeId = HarnessSupport.trimToNull(t.getTargetNodeId());
        if (t.getLastExecutionId() != null && state.getExecutions() != null) {
            ExecutionRecord exec = state.getExecutions().get(t.getLastExecutionId());
            if (exec != null) {
                String assigned = HarnessSupport.trimToNull(exec.getAssignedNodeId());
                if (assigned != null) {
                    return assigned;
                }
                if (HarnessSupport.trimToNull(exec.getTargetNodeId()) != null) {
                    return exec.getTargetNodeId().trim();
                }
            }
        }
        return nodeId;
    }

    private static void collectSubmissionPaths(SubmissionRecord sub, Set<String> out) {
        if (sub == null || sub.getDeliverables() == null) {
            return;
        }
        for (String d : sub.getDeliverables()) {
            String norm = DeclaredWriteSurfaceExtractor.normalizeRepoPath(d);
            if (norm != null) {
                out.add(norm);
            }
        }
    }

    private static List<SurfaceOverlapAdvisory> computePairwiseOverlaps(List<CandidateEntry> entries,
                                                                        List<RelationRecord> relations) {
        SurfaceOverlapRelationGraph graph = new SurfaceOverlapRelationGraph(relations);
        List<SurfaceOverlapAdvisory> results = new ArrayList<SurfaceOverlapAdvisory>();
        for (int i = 0; i < entries.size(); i++) {
            CandidateEntry a = entries.get(i);
            for (int j = i + 1; j < entries.size(); j++) {
                CandidateEntry b = entries.get(j);
                String idA = a.task.getTaskId();
                String idB = b.task.getTaskId();
                if (idA == null || idB == null || idA.equals(idB)) {
                    continue;
                }
                if (graph.isExcludedPair(idA, idB)) {
                    continue;
                }
                SurfaceOverlapAdvisory hit = matchPair(a, b);
                if (hit != null) {
                    results.add(hit);
                }
            }
        }
        sortAdvisories(results);
        return results;
    }

    private static List<SurfaceOverlapAdvisory> findPeerOverlaps(CandidateEntry target,
                                                                 List<CandidateEntry> peers,
                                                                 List<RelationRecord> relations) {
        SurfaceOverlapRelationGraph graph = new SurfaceOverlapRelationGraph(relations);
        List<SurfaceOverlapAdvisory> results = new ArrayList<SurfaceOverlapAdvisory>();
        String targetId = target.task.getTaskId();
        for (CandidateEntry peer : peers) {
            String peerId = peer.task.getTaskId();
            if (peerId == null || peerId.equals(targetId)) {
                continue;
            }
            if (graph.isExcludedPair(targetId, peerId)) {
                continue;
            }
            SurfaceOverlapAdvisory hit = matchPair(target, peer);
            if (hit != null) {
                results.add(hit);
            }
        }
        sortAdvisories(results);
        return results;
    }

    private static SurfaceOverlapAdvisory matchPair(CandidateEntry a, CandidateEntry b) {
        Set<String> highPaths = new LinkedHashSet<String>();
        Set<String> mediumPaths = new LinkedHashSet<String>();
        Set<String> lowPaths = new LinkedHashSet<String>();
        boolean fromSubmitBundle = false;

        Set<String> aAllBusiness = new LinkedHashSet<String>(a.planSurface.getBusinessFiles());
        for (String sf : a.submittedFiles) {
            if (!DeclaredWriteSurfaceExtractor.isHotspotManifestPath(sf)) {
                aAllBusiness.add(sf);
            }
        }
        Set<String> bAllBusiness = new LinkedHashSet<String>(b.planSurface.getBusinessFiles());
        for (String sf : b.submittedFiles) {
            if (!DeclaredWriteSurfaceExtractor.isHotspotManifestPath(sf)) {
                bAllBusiness.add(sf);
            }
        }

        // 1. Exact business file hits -> HIGH confidence
        for (String f : aAllBusiness) {
            if (bAllBusiness.contains(f)) {
                highPaths.add(f);
                if (a.submittedFiles.contains(f) || b.submittedFiles.contains(f)) {
                    fromSubmitBundle = true;
                }
            }
        }

        // 2. Directory prefix / glob hits -> MEDIUM confidence
        for (String dir : a.planSurface.getDirectoryPrefixes()) {
            for (String bf : bAllBusiness) {
                if (bf.startsWith(dir)) {
                    mediumPaths.add(bf);
                    if (b.submittedFiles.contains(bf)) {
                        fromSubmitBundle = true;
                    }
                }
            }
            for (String bDir : b.planSurface.getDirectoryPrefixes()) {
                if (dir.startsWith(bDir) || bDir.startsWith(dir)) {
                    mediumPaths.add(dir.length() >= bDir.length() ? dir : bDir);
                }
            }
        }
        for (String dir : b.planSurface.getDirectoryPrefixes()) {
            for (String af : aAllBusiness) {
                if (af.startsWith(dir)) {
                    mediumPaths.add(af);
                    if (a.submittedFiles.contains(af)) {
                        fromSubmitBundle = true;
                    }
                }
            }
        }

        // 3. Hotspot manifest hits -> LOW confidence
        Set<String> aHotspots = new LinkedHashSet<String>(a.planSurface.getHotspotFiles());
        for (String sf : a.submittedFiles) {
            if (DeclaredWriteSurfaceExtractor.isHotspotManifestPath(sf)) {
                aHotspots.add(sf);
            }
        }
        Set<String> bHotspots = new LinkedHashSet<String>(b.planSurface.getHotspotFiles());
        for (String sf : b.submittedFiles) {
            if (DeclaredWriteSurfaceExtractor.isHotspotManifestPath(sf)) {
                bHotspots.add(sf);
            }
        }
        for (String h : aHotspots) {
            if (bHotspots.contains(h)) {
                lowPaths.add(h);
                if (a.submittedFiles.contains(h) || b.submittedFiles.contains(h)) {
                    fromSubmitBundle = true;
                }
            }
        }

        if (highPaths.isEmpty() && mediumPaths.isEmpty() && lowPaths.isEmpty()) {
            return null;
        }
        List<String> orderedPaths = new ArrayList<String>();
        orderedPaths.addAll(highPaths);
        for (String mp : mediumPaths) {
            if (!highPaths.contains(mp)) {
                orderedPaths.add(mp);
            }
        }
        for (String lp : lowPaths) {
            if (!highPaths.contains(lp) && !mediumPaths.contains(lp)) {
                orderedPaths.add(lp);
            }
        }

        String confidence = !highPaths.isEmpty()
                ? SurfaceOverlapAdvisory.CONFIDENCE_HIGH
                : (!mediumPaths.isEmpty()
                        ? SurfaceOverlapAdvisory.CONFIDENCE_MEDIUM
                        : SurfaceOverlapAdvisory.CONFIDENCE_LOW);
        String source = fromSubmitBundle
                ? SurfaceOverlapAdvisory.SOURCE_SUBMIT_BUNDLE
                : SurfaceOverlapAdvisory.SOURCE_ACTIVE_PLAN;

        return SurfaceOverlapAdvisory.builder()
                .taskId(a.task.getTaskId())
                .title(a.task.getTitle())
                .status(a.task.getStatus() == null ? "ACTIVE" : a.task.getStatus().name())
                .nodeId(a.nodeId)
                .targetTaskId(b.task.getTaskId())
                .targetTitle(b.task.getTitle())
                .targetStatus(b.task.getStatus() == null ? "ACTIVE" : b.task.getStatus().name())
                .targetNodeId(b.nodeId)
                .paths(orderedPaths)
                .confidence(confidence)
                .source(source)
                .build();
    }

    private static Set<String> collectAncestorIds(String rootId, List<RelationRecord> relations) {
        SurfaceOverlapRelationGraph graph = new SurfaceOverlapRelationGraph(relations);
        return new HashSet<String>(graph.ancestorsOf(rootId));
    }

    private static List<TaskRecord> removeExcludedTask(List<TaskRecord> tasks, String excludeTaskId) {
        if (excludeTaskId == null || tasks == null || tasks.isEmpty()) {
            return tasks;
        }
        List<TaskRecord> filtered = new ArrayList<TaskRecord>(tasks.size());
        for (TaskRecord t : tasks) {
            if (t != null && !excludeTaskId.equals(t.getTaskId())) {
                filtered.add(t);
            }
        }
        return filtered;
    }

    private static void sortTasksByRecent(List<TaskRecord> tasks) {
        Collections.sort(tasks, new Comparator<TaskRecord>() {
            @Override
            public int compare(TaskRecord a, TaskRecord b) {
                int cmp = Long.compare(b.getUpdatedAtEpochMs(), a.getUpdatedAtEpochMs());
                if (cmp != 0) {
                    return cmp;
                }
                return String.valueOf(a.getTaskId()).compareTo(String.valueOf(b.getTaskId()));
            }
        });
    }

    static void sortAdvisories(List<SurfaceOverlapAdvisory> list) {
        Collections.sort(list, new Comparator<SurfaceOverlapAdvisory>() {
            @Override
            public int compare(SurfaceOverlapAdvisory a, SurfaceOverlapAdvisory b) {
                int conf = Integer.compare(confidenceRank(b.getConfidence()), confidenceRank(a.getConfidence()));
                if (conf != 0) return conf;
                int src = Integer.compare(sourceRank(b.getSource()), sourceRank(a.getSource()));
                if (src != 0) return src;
                int tok = Integer.compare(b.getTokenOverlapScore(), a.getTokenOverlapScore());
                if (tok != 0) return tok;
                int pathCmp = Integer.compare(
                        b.getPaths() == null ? 0 : b.getPaths().size(),
                        a.getPaths() == null ? 0 : a.getPaths().size());
                if (pathCmp != 0) return pathCmp;
                return String.valueOf(a.getTargetTaskId()).compareTo(String.valueOf(b.getTargetTaskId()));
            }
        });
    }

    private static int confidenceRank(String conf) {
        if (SurfaceOverlapAdvisory.CONFIDENCE_HIGH.equalsIgnoreCase(conf)) return 3;
        if (SurfaceOverlapAdvisory.CONFIDENCE_MEDIUM.equalsIgnoreCase(conf)) return 2;
        return 1;
    }

    private static int sourceRank(String src) {
        if (SurfaceOverlapAdvisory.SOURCE_WORKTREE_DIRTY.equalsIgnoreCase(src)) return 5;
        if (SurfaceOverlapAdvisory.SOURCE_SUBMIT_BUNDLE.equalsIgnoreCase(src)) return 4;
        if (SurfaceOverlapAdvisory.SOURCE_BRANCH_DIFF.equalsIgnoreCase(src)) return 3;
        if (SurfaceOverlapAdvisory.SOURCE_ACTIVE_PLAN.equalsIgnoreCase(src)) return 2;
        return 1;
    }

    private static int countTokenIntersection(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (String tok : a) {
            if (b.contains(tok)) {
                count++;
            }
        }
        return count;
    }

    private static String joinNonBlank(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.trim().isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(p.trim());
            }
        }
        return sb.toString();
    }
}
