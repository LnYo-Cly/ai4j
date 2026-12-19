package io.github.lnyocly.ai4j.harness;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Watermark-driven incremental knowledge distillation service for multi-tenant JDBC Harness ledgers.
 *
 * <p>Scans terminal ({@code DONE} / {@code CANCELLED}) {@link WorkRecord} and {@link TaskRecord}
 * entities observed after the tenant's persisted watermark in {@code ai4j_harness_watermarks},
 * distills them (together with linked {@link DecisionRecord}s and {@link EvidenceRecord}s) into
 * traceable verified {@link FactRecord}s with {@code source="distillation:watermark"}, and
 * atomically advances the watermark within the same tenant-fenced SQL transaction.</p>
 */
public final class HarnessDistillationService {

    public static final String SOURCE_DISTILLATION_WATERMARK = "distillation:watermark";
    static final String AUDIT_PIPELINE_SUFFIX = ":audit";
    private static final int EVENT_SCAN_BATCH_SIZE = 500;
    private static final int MAX_ITEMS_CEILING = 1000;

    private final JdbcHarnessStore store;
    private final JdbcHarnessWatermarkStore watermarkStore;
    private final DistillationSummarizer defaultSummarizer;
    private final HarnessActor defaultActor;

    public HarnessDistillationService(JdbcHarnessStore store) {
        this(store, new JdbcHarnessWatermarkStore(store), DistillationSummarizer.DETERMINISTIC, null);
    }

    public HarnessDistillationService(JdbcHarnessStore store, JdbcHarnessWatermarkStore watermarkStore) {
        this(store, watermarkStore, DistillationSummarizer.DETERMINISTIC, null);
    }

    public HarnessDistillationService(JdbcHarnessStore store,
                                      JdbcHarnessWatermarkStore watermarkStore,
                                      DistillationSummarizer defaultSummarizer,
                                      HarnessActor defaultActor) {
        if (store == null) {
            throw new IllegalArgumentException("JdbcHarnessStore is required");
        }
        this.store = store;
        this.watermarkStore = watermarkStore == null ? new JdbcHarnessWatermarkStore(store) : watermarkStore;
        this.defaultSummarizer = defaultSummarizer == null
                ? DistillationSummarizer.DETERMINISTIC : defaultSummarizer;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-distiller"));
    }

    public JdbcHarnessWatermarkStore getWatermarkStore() {
        return watermarkStore;
    }

    /** Runs incremental distillation with default options for the active tenant. */
    public DistillationResult distill() {
        return distill(DistillationOptions.builder().build());
    }

    /**
     * Runs watermark-based incremental knowledge distillation for the active tenant.
     * Repeated executions are strictly idempotent (zero duplicate Facts).
     */
    public DistillationResult distill(DistillationOptions rawOptions) {
        final DistillationOptions opts = rawOptions == null
                ? DistillationOptions.builder().build() : rawOptions;
        final String scopeFilter = HarnessSupport.normalizeScope(opts.getScopeKey());
        final int maxItems = clampMaxItems(opts.getMaxItems());
        final boolean includeWorks = opts.isIncludeWorks();
        final boolean includeTasks = opts.isIncludeTasks();
        final boolean dryRun = opts.isDryRun();
        final boolean includeHistorical = opts.isIncludeHistorical();
        final String pipelineName = resolveEffectivePipelineName(
                opts.getPipelineName(), scopeFilter, includeWorks, includeTasks, includeHistorical);
        final HarnessActor actor = HarnessSupport.normalizeActor(opts.getActor(), defaultActor);
        final DistillationSummarizer summarizer = opts.getSummarizer() == null
                ? defaultSummarizer : opts.getSummarizer();

        final String tenantId = store.resolveTenantId();
        final String harnessId = store.getHarnessId();
        final HarnessSqlDialect dialect = store.getDialect();

        return TenantContext.executeInTransaction(store.getDataSource(), dialect, tenantId, dryRun,
                "incremental knowledge distillation failed",
                new TenantContext.TenantConnectionAction<DistillationResult>() {
                    @Override
                    public DistillationResult run(Connection connection, String activeTenant) throws SQLException {
                        long now = HarnessSupport.now();
                        JdbcHarnessTableOps.HeadRow head = dryRun
                                ? JdbcHarnessTableOps.selectHead(connection, activeTenant, harnessId, false)
                                : JdbcHarnessTableOps.lockHeadRow(connection, dialect, activeTenant, harnessId);
                        long headSeq = head == null ? 0L : head.headSeq;
                        long stateVersion = head == null ? 0L : head.stateVersion;
                        long writerEpoch = head == null ? 0L : head.writerEpoch;

                        WatermarkRecord existingWm = JdbcHarnessWatermarkStore.getWatermark(
                                connection, activeTenant, harnessId, pipelineName);
                        long prevWatermarkSeq = existingWm == null ? 0L : Math.max(0L, existingWm.getLastEventSeq());

                        Set<String> candidateWorkIds = new TreeSet<String>();
                        Set<String> candidateTaskIds = new TreeSet<String>();
                        long scannedMaxSeq = scanEventsAfterWatermark(
                                connection, activeTenant, harnessId, prevWatermarkSeq,
                                includeWorks, includeTasks, candidateWorkIds, candidateTaskIds);

                        if (prevWatermarkSeq == 0L) {
                            collectInitialTerminalEntities(connection, activeTenant, harnessId,
                                    includeWorks, includeTasks, candidateWorkIds, candidateTaskIds);
                        }

                        List<Candidate> eligible = collectEligibleCandidates(
                                connection, activeTenant, harnessId, scopeFilter,
                                candidateWorkIds, candidateTaskIds);

                        int scannedWorks = 0;
                        int scannedTasks = 0;
                        for (Candidate c : eligible) {
                            if (HarnessEntityIndex.TYPE_WORK.equals(c.entityType)) {
                                scannedWorks++;
                            } else {
                                scannedTasks++;
                            }
                        }

                        List<Candidate> pending = new ArrayList<Candidate>();
                        int skippedAlready = 0;
                        for (Candidate candidate : eligible) {
                            String idemKey = distillationIdempotencyKey(
                                    candidate.entityType, candidate.entityId, includeHistorical);
                            String deterministicFactId = deterministicFactId(
                                    activeTenant, harnessId, candidate.entityType, candidate.entityId,
                                    includeHistorical);
                            if (isAlreadyDistilled(connection, activeTenant, harnessId, idemKey, deterministicFactId)) {
                                skippedAlready++;
                                continue;
                            }
                            pending.add(candidate);
                        }

                        boolean truncated = pending.size() > maxItems;
                        int limit = truncated ? maxItems : pending.size();
                        int distilledWorks = 0;
                        int distilledTasks = 0;
                        List<String> createdFactIds = new ArrayList<String>();
                        List<FactRecord> createdFacts = new ArrayList<FactRecord>();
                        long nextSeq = headSeq;
                        boolean wroteAnything = false;

                        for (int i = 0; i < limit; i++) {
                            Candidate candidate = pending.get(i);
                            String idemKey = distillationIdempotencyKey(
                                    candidate.entityType, candidate.entityId, includeHistorical);
                            String deterministicFactId = deterministicFactId(
                                    activeTenant, harnessId, candidate.entityType, candidate.entityId,
                                    includeHistorical);

                            long effectiveWatermarkForFact = Math.max(prevWatermarkSeq, Math.max(headSeq, scannedMaxSeq));
                            FactRecord fact = buildDistilledFact(
                                    connection, activeTenant, harnessId, candidate, deterministicFactId,
                                    idemKey, pipelineName, effectiveWatermarkForFact, actor, summarizer,
                                    includeHistorical, now);

                            if (!dryRun) {
                                HarnessEntityRecord factEntity = HarnessEntityIndex.fromFact(
                                        activeTenant, harnessId, fact);
                                boolean inserted = JdbcHarnessTableOps.insertEntityIfAbsent(
                                        connection, dialect, activeTenant, harnessId, factEntity);
                                if (!inserted) {
                                    skippedAlready++;
                                    continue;
                                }
                                HarnessEntityRecord idemEntity = HarnessEntityIndex.fromIdempotency(
                                        activeTenant, harnessId, idemKey, fact.getFactId());
                                JdbcHarnessTableOps.upsertEntity(connection, dialect, activeTenant, harnessId, idemEntity);

                                RelationRecord derivedRel = RelationRecord.builder()
                                        .relationId("rel_distill_" + deterministicFactId.substring("fact_distill_".length()))
                                        .scopeKey(fact.getScopeKey())
                                        .type(RelationType.DERIVED_FROM)
                                        .fromKind(EntityKind.FACT)
                                        .fromId(fact.getFactId())
                                        .toKind(HarnessEntityIndex.TYPE_WORK.equals(candidate.entityType)
                                                ? EntityKind.WORK : EntityKind.TASK)
                                        .toId(candidate.entityId)
                                        .createdBy(HarnessSupport.actorKey(actor, defaultActor))
                                        .createdAtEpochMs(now)
                                        .metadata(HarnessSupport.mapOf(
                                                "pipelineName", pipelineName,
                                                "source", SOURCE_DISTILLATION_WATERMARK))
                                        .build();
                                JdbcHarnessTableOps.upsertRelation(connection, dialect, activeTenant, harnessId, derivedRel);

                                nextSeq++;
                                HarnessEventRecord event = HarnessEventRecord.builder()
                                        .seq(nextSeq)
                                        .eventId("evt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16))
                                        .harnessId(harnessId)
                                        .entityType(HarnessEntityIndex.TYPE_FACT)
                                        .entityId(fact.getFactId())
                                        .eventType("fact.distilled")
                                        .entityVersion(1L)
                                        .writerEpoch(writerEpoch)
                                        .actor(HarnessSupport.actorKey(actor, defaultActor))
                                        .idempotencyKey(idemKey)
                                        .timestampEpochMs(now)
                                        .payloadJson(HarnessJson.toJson(HarnessSupport.mapOf(
                                                "factId", fact.getFactId(),
                                                "distilledFromEntityType", candidate.entityType,
                                                "distilledFromEntityId", candidate.entityId,
                                                "pipelineName", pipelineName,
                                                "source", SOURCE_DISTILLATION_WATERMARK)))
                                        .build();
                                JdbcHarnessTableOps.insertEvent(connection, dialect, activeTenant, harnessId, event);
                                wroteAnything = true;
                            }

                            createdFactIds.add(fact.getFactId());
                            createdFacts.add(fact.copy());
                            if (HarnessEntityIndex.TYPE_WORK.equals(candidate.entityType)) {
                                distilledWorks++;
                            } else {
                                distilledTasks++;
                            }
                        }

                        long newWatermarkSeq = prevWatermarkSeq;
                        if (!dryRun) {
                            if (wroteAnything) {
                                JdbcHarnessTableOps.updateHeadCounters(
                                        connection, activeTenant, harnessId, stateVersion + 1L, nextSeq, now);
                            }
                            if (!truncated) {
                                newWatermarkSeq = Math.max(prevWatermarkSeq, Math.max(nextSeq, scannedMaxSeq));
                            }
                            Map<String, Object> wmMeta = new LinkedHashMap<String, Object>();
                            wmMeta.put("distilledWorks", Integer.valueOf(distilledWorks));
                            wmMeta.put("distilledTasks", Integer.valueOf(distilledTasks));
                            wmMeta.put("skippedAlreadyDistilled", Integer.valueOf(skippedAlready));
                            wmMeta.put("truncated", Boolean.valueOf(truncated));
                            if (scopeFilter != null) {
                                wmMeta.put("scopeKey", scopeFilter);
                            }
                            wmMeta.put("includeWorks", Boolean.valueOf(includeWorks));
                            wmMeta.put("includeTasks", Boolean.valueOf(includeTasks));
                            WatermarkRecord updatedWm = WatermarkRecord.builder()
                                    .tenantId(activeTenant)
                                    .harnessId(harnessId)
                                    .pipelineName(pipelineName)
                                    .lastEventSeq(newWatermarkSeq)
                                    .lastArchivedBeforeMs(existingWm == null ? 0L : existingWm.getLastArchivedBeforeMs())
                                    .lastRunAtEpochMs(now)
                                    .metadataJson(HarnessJson.toJson(wmMeta))
                                    .build();
                            JdbcHarnessWatermarkStore.upsertWatermark(connection, dialect, updatedWm);
                        } else if (!truncated) {
                            newWatermarkSeq = Math.max(prevWatermarkSeq, Math.max(headSeq, scannedMaxSeq));
                        }

                        return DistillationResult.builder()
                                .tenantId(activeTenant)
                                .harnessId(harnessId)
                                .pipelineName(pipelineName)
                                .dryRun(dryRun)
                                .previousWatermarkSeq(prevWatermarkSeq)
                                .newWatermarkSeq(newWatermarkSeq)
                                .scannedWorks(scannedWorks)
                                .scannedTasks(scannedTasks)
                                .distilledWorks(distilledWorks)
                                .distilledTasks(distilledTasks)
                                .skippedAlreadyDistilled(skippedAlready)
                                .createdFactIds(createdFactIds)
                                .createdFacts(createdFacts)
                                .runAtEpochMs(now)
                                .build();
                    }
                });
    }

    public static String distillationIdempotencyKey(String entityType, String entityId) {
        return "distillation:" + entityType + ":" + entityId;
    }

    /**
     * Audit-mode distillation (includeHistorical=true) uses a distinct idempotency
     * key so audit facts never collide with or block the active pipeline's facts.
     */
    static String distillationIdempotencyKey(String entityType, String entityId, boolean includeHistorical) {
        if (!includeHistorical) {
            return distillationIdempotencyKey(entityType, entityId);
        }
        return "distillation:audit:" + entityType + ":" + entityId;
    }

    /**
     * Resolves the watermark pipeline key for a distillation run.
     * Filtered runs using the shared default pipeline derive an isolated, bounded pipeline key
     * so they never advance the shared unfiltered {@code "distillation"} watermark past excluded
     * scopes or entity types. Audit runs ({@code includeHistorical=true}) always append
     * {@code :audit} so they keep a separate watermark and never advance the active
     * pipeline's watermark.
     */
    static String resolveEffectivePipelineName(String rawPipelineName,
                                               String normalizedScope,
                                               boolean includeWorks,
                                               boolean includeTasks,
                                               boolean includeHistorical) {
        String base = HarnessSupport.trimToNull(rawPipelineName);
        if (base == null) {
            base = JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION;
        }
        boolean filtered = normalizedScope != null || !includeWorks || !includeTasks;
        String resolved;
        if (!filtered || !JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION.equals(base)) {
            resolved = base;
        } else if (normalizedScope == null) {
            if (includeWorks && !includeTasks) {
                resolved = JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION + ":works";
            } else if (!includeWorks && includeTasks) {
                resolved = JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION + ":tasks";
            } else {
                resolved = JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION + ":none";
            }
        } else {
            String descriptor = "w=" + includeWorks + "|t=" + includeTasks + "|s=" + normalizedScope;
            String digest = HarnessBlobKeys.sha256Hex(descriptor.getBytes(StandardCharsets.UTF_8)).substring(0, 16);
            resolved = JdbcHarnessWatermarkStore.PIPELINE_DISTILLATION + ":scope:" + digest;
        }
        return includeHistorical ? resolved + AUDIT_PIPELINE_SUFFIX : resolved;
    }

    static String deterministicFactId(String tenantId, String harnessId, String entityType, String entityId) {
        return deterministicFactId(tenantId, harnessId, entityType, entityId, false);
    }

    static String deterministicFactId(String tenantId, String harnessId, String entityType, String entityId,
                                      boolean includeHistorical) {
        String raw = tenantId + "|" + harnessId + "|" + (includeHistorical ? "audit|" : "")
                + entityType + "|" + entityId;
        return "fact_distill_" + HarnessBlobKeys.sha256Hex(raw.getBytes(StandardCharsets.UTF_8)).substring(0, 24);
    }

    private static long scanEventsAfterWatermark(Connection connection,
                                                 String tenantId,
                                                 String harnessId,
                                                 long prevWatermarkSeq,
                                                 boolean includeWorks,
                                                 boolean includeTasks,
                                                 Set<String> candidateWorkIds,
                                                 Set<String> candidateTaskIds) throws SQLException {
        long cursorSeq = prevWatermarkSeq;
        while (true) {
            List<HarnessEventRecord> batch = JdbcHarnessTableOps.listEventsSince(
                    connection, tenantId, harnessId, cursorSeq, EVENT_SCAN_BATCH_SIZE);
            if (batch.isEmpty()) {
                break;
            }
            for (HarnessEventRecord evt : batch) {
                if (evt.getSeq() > cursorSeq) {
                    cursorSeq = evt.getSeq();
                }
                if (includeWorks && HarnessEntityIndex.TYPE_WORK.equals(evt.getEntityType())
                        && evt.getEntityId() != null) {
                    candidateWorkIds.add(evt.getEntityId());
                } else if (includeTasks && HarnessEntityIndex.TYPE_TASK.equals(evt.getEntityType())
                        && evt.getEntityId() != null) {
                    candidateTaskIds.add(evt.getEntityId());
                }
            }
            if (batch.size() < EVENT_SCAN_BATCH_SIZE) {
                break;
            }
        }
        return cursorSeq;
    }

    private static void collectInitialTerminalEntities(Connection connection,
                                                       String tenantId,
                                                       String harnessId,
                                                       boolean includeWorks,
                                                       boolean includeTasks,
                                                       Set<String> candidateWorkIds,
                                                       Set<String> candidateTaskIds) throws SQLException {
        if (includeWorks) {
            for (HarnessEntityRecord row : JdbcHarnessTableOps.listEntitiesByType(
                    connection, tenantId, harnessId, HarnessEntityIndex.TYPE_WORK, null, WorkStatus.DONE.name())) {
                candidateWorkIds.add(row.getEntityId());
            }
            for (HarnessEntityRecord row : JdbcHarnessTableOps.listEntitiesByType(
                    connection, tenantId, harnessId, HarnessEntityIndex.TYPE_WORK, null, WorkStatus.CANCELLED.name())) {
                candidateWorkIds.add(row.getEntityId());
            }
        }
        if (includeTasks) {
            for (HarnessEntityRecord row : JdbcHarnessTableOps.listEntitiesByType(
                    connection, tenantId, harnessId, HarnessEntityIndex.TYPE_TASK, null, TaskStatus.DONE.name())) {
                candidateTaskIds.add(row.getEntityId());
            }
            for (HarnessEntityRecord row : JdbcHarnessTableOps.listEntitiesByType(
                    connection, tenantId, harnessId, HarnessEntityIndex.TYPE_TASK, null, TaskStatus.CANCELLED.name())) {
                candidateTaskIds.add(row.getEntityId());
            }
        }
    }

    private static List<Candidate> collectEligibleCandidates(Connection connection,
                                                             String tenantId,
                                                             String harnessId,
                                                             String scopeFilter,
                                                             Set<String> candidateWorkIds,
                                                             Set<String> candidateTaskIds) throws SQLException {
        List<Candidate> eligible = new ArrayList<Candidate>();
        for (String workId : candidateWorkIds) {
            HarnessEntityRecord row = JdbcHarnessTableOps.getEntity(
                    connection, tenantId, harnessId, HarnessEntityIndex.TYPE_WORK, workId, false);
            if (row == null || !isTerminalWorkStatus(row.getStatus())) {
                continue;
            }
            WorkRecord work = row.decode(WorkRecord.class);
            if (work == null || !isTerminalWorkStatus(work.getStatus() == null ? row.getStatus() : work.getStatus().name())) {
                continue;
            }
            if (scopeFilter != null && !HarnessSupport.visibleScope(work.getScopeKey(), scopeFilter)) {
                continue;
            }
            eligible.add(new Candidate(HarnessEntityIndex.TYPE_WORK, workId, row.getEntityVersion(),
                    work.getStatus() == null ? row.getStatus() : work.getStatus().name(), work, null));
        }
        for (String taskId : candidateTaskIds) {
            HarnessEntityRecord row = JdbcHarnessTableOps.getEntity(
                    connection, tenantId, harnessId, HarnessEntityIndex.TYPE_TASK, taskId, false);
            if (row == null || !isTerminalTaskStatus(row.getStatus())) {
                continue;
            }
            TaskRecord task = row.decode(TaskRecord.class);
            if (task == null || !isTerminalTaskStatus(task.getStatus() == null ? row.getStatus() : task.getStatus().name())) {
                continue;
            }
            if (scopeFilter != null && !HarnessSupport.visibleScope(task.getScopeKey(), scopeFilter)) {
                continue;
            }
            eligible.add(new Candidate(HarnessEntityIndex.TYPE_TASK, taskId, row.getEntityVersion(),
                    task.getStatus() == null ? row.getStatus() : task.getStatus().name(), null, task));
        }
        Collections.sort(eligible, new Comparator<Candidate>() {
            @Override
            public int compare(Candidate a, Candidate b) {
                int cmp = a.entityType.compareTo(b.entityType);
                return cmp != 0 ? cmp : a.entityId.compareTo(b.entityId);
            }
        });
        return eligible;
    }

    private static boolean isAlreadyDistilled(Connection connection,
                                              String tenantId,
                                              String harnessId,
                                              String idemKey,
                                              String deterministicFactId) throws SQLException {
        if (JdbcHarnessTableOps.entityExists(connection, tenantId, harnessId,
                HarnessEntityIndex.TYPE_FACT, deterministicFactId)) {
            return true;
        }
        return JdbcHarnessTableOps.entityExists(connection, tenantId, harnessId,
                HarnessEntityIndex.TYPE_IDEMPOTENCY, idemKey);
    }

    private FactRecord buildDistilledFact(Connection connection,
                                          String tenantId,
                                          String harnessId,
                                          Candidate candidate,
                                          String factId,
                                          String idemKey,
                                          String pipelineName,
                                          long watermarkSeq,
                                          HarnessActor actor,
                                          DistillationSummarizer summarizer,
                                          boolean includeHistorical,
                                          long now) throws SQLException {
        List<String> sourceRefs = new ArrayList<String>();
        sourceRefs.add(candidate.entityType + ":" + candidate.entityId);
        Set<String> evidenceIdSet = new LinkedHashSet<String>();
        List<DecisionRecord> decisions = new ArrayList<DecisionRecord>();
        List<EvidenceRecord> evidence = new ArrayList<EvidenceRecord>();
        String scopeKey;
        String taskId = null;
        String statement;

        if (HarnessEntityIndex.TYPE_WORK.equals(candidate.entityType)) {
            WorkRecord work = candidate.work;
            scopeKey = work.getScopeKey();
            List<TaskRecord> tasks = loadWorkTasks(connection, tenantId, harnessId, work);
            for (TaskRecord t : tasks) {
                sourceRefs.add(HarnessEntityIndex.TYPE_TASK + ":" + t.getTaskId());
                collectTaskLinkedRecords(connection, tenantId, harnessId, t.getTaskId(), decisions, evidence);
            }
            if (!includeHistorical) {
                decisions = ActiveKnowledgeContext.activeDecisions(decisions);
            }
            statement = summarizer.summarizeWork(work, tasks, decisions, evidence);
        } else {
            TaskRecord task = candidate.task;
            scopeKey = task.getScopeKey();
            taskId = task.getTaskId();
            if (task.getWorkId() != null && !task.getWorkId().trim().isEmpty()) {
                sourceRefs.add(HarnessEntityIndex.TYPE_WORK + ":" + task.getWorkId().trim());
            }
            collectTaskLinkedRecords(connection, tenantId, harnessId, task.getTaskId(), decisions, evidence);
            if (!includeHistorical) {
                decisions = ActiveKnowledgeContext.activeDecisions(decisions);
            }
            statement = summarizer.summarizeTask(task, decisions, evidence);
        }

        for (DecisionRecord d : decisions) {
            sourceRefs.add(HarnessEntityIndex.TYPE_DECISION + ":" + d.getDecisionId());
        }
        for (EvidenceRecord e : evidence) {
            evidenceIdSet.add(e.getEvidenceId());
            sourceRefs.add(HarnessEntityIndex.TYPE_EVIDENCE + ":" + e.getEvidenceId());
        }

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("distilledFromEntityType", candidate.entityType);
        metadata.put("distilledFromEntityId", candidate.entityId);
        metadata.put("distilledFromStatus", candidate.status);
        metadata.put("distilledFromVersion", Long.valueOf(candidate.entityVersion));
        metadata.put("sourceEntityRefs", new ArrayList<String>(new LinkedHashSet<String>(sourceRefs)));
        metadata.put("idempotencyKey", idemKey);
        metadata.put("pipelineName", pipelineName);
        metadata.put("watermarkSeq", Long.valueOf(watermarkSeq));
        if (includeHistorical) {
            metadata.put(ActiveKnowledgeContext.FACT_METADATA_AUDIT_MODE, Boolean.TRUE);
        }

        return FactRecord.builder()
                .factId(factId)
                .scopeKey(HarnessSupport.normalizeScope(scopeKey))
                .taskId(taskId)
                .statement(HarnessSupport.requireText(statement, "distilled fact statement"))
                .source(SOURCE_DISTILLATION_WATERMARK)
                .confidence("VERIFIED")
                .valid(true)
                .version(1L)
                .createdAtEpochMs(now)
                .provenance(HarnessSupport.provenance(actor, defaultActor, null, null, "fact", factId))
                .evidenceIds(new ArrayList<String>(evidenceIdSet))
                .metadata(metadata)
                .build();
    }

    private static List<TaskRecord> loadWorkTasks(Connection connection,
                                                  String tenantId,
                                                  String harnessId,
                                                  WorkRecord work) throws SQLException {
        Map<String, TaskRecord> byId = new LinkedHashMap<String, TaskRecord>();
        if (work.getTaskIds() != null) {
            for (String tid : work.getTaskIds()) {
                if (tid == null || tid.trim().isEmpty()) {
                    continue;
                }
                HarnessEntityRecord row = JdbcHarnessTableOps.getEntity(
                        connection, tenantId, harnessId, HarnessEntityIndex.TYPE_TASK, tid.trim(), false);
                TaskRecord task = row == null ? null : row.decode(TaskRecord.class);
                if (task != null) {
                    byId.put(task.getTaskId(), task);
                }
            }
        }
        for (HarnessEntityRecord row : JdbcHarnessTableOps.listEntitiesByRef(
                connection, tenantId, harnessId, HarnessEntityIndex.TYPE_TASK, work.getWorkId())) {
            TaskRecord task = row == null ? null : row.decode(TaskRecord.class);
            if (task != null && !byId.containsKey(task.getTaskId())) {
                byId.put(task.getTaskId(), task);
            }
        }
        return new ArrayList<TaskRecord>(byId.values());
    }

    private static void collectTaskLinkedRecords(Connection connection,
                                                 String tenantId,
                                                 String harnessId,
                                                 String taskId,
                                                 List<DecisionRecord> decisionsOut,
                                                 List<EvidenceRecord> evidenceOut) throws SQLException {
        Set<String> seenDecisions = new LinkedHashSet<String>();
        for (DecisionRecord existing : decisionsOut) {
            seenDecisions.add(existing.getDecisionId());
        }
        for (HarnessEntityRecord row : JdbcHarnessTableOps.listEntitiesByTask(
                connection, tenantId, harnessId, HarnessEntityIndex.TYPE_DECISION, taskId)) {
            DecisionRecord dec = row == null ? null : row.decode(DecisionRecord.class);
            if (dec != null && seenDecisions.add(dec.getDecisionId())) {
                decisionsOut.add(dec);
            }
        }
        Set<String> seenEvidence = new LinkedHashSet<String>();
        for (EvidenceRecord existing : evidenceOut) {
            seenEvidence.add(existing.getEvidenceId());
        }
        for (HarnessEntityRecord row : JdbcHarnessTableOps.listEntitiesByTask(
                connection, tenantId, harnessId, HarnessEntityIndex.TYPE_EVIDENCE, taskId)) {
            EvidenceRecord ev = row == null ? null : row.decode(EvidenceRecord.class);
            if (ev != null && seenEvidence.add(ev.getEvidenceId())) {
                evidenceOut.add(ev);
            }
        }
    }

    private static boolean isTerminalWorkStatus(String status) {
        return WorkStatus.DONE.name().equals(status) || WorkStatus.CANCELLED.name().equals(status);
    }

    private static boolean isTerminalTaskStatus(String status) {
        return TaskStatus.DONE.name().equals(status) || TaskStatus.CANCELLED.name().equals(status);
    }

    private static int clampMaxItems(int raw) {
        if (raw <= 0) {
            return 100;
        }
        return Math.min(raw, MAX_ITEMS_CEILING);
    }

    private static final class Candidate {
        final String entityType;
        final String entityId;
        final long entityVersion;
        final String status;
        final WorkRecord work;
        final TaskRecord task;

        Candidate(String entityType,
                  String entityId,
                  long entityVersion,
                  String status,
                  WorkRecord work,
                  TaskRecord task) {
            this.entityType = entityType;
            this.entityId = entityId;
            this.entityVersion = entityVersion;
            this.status = status;
            this.work = work;
            this.task = task;
        }
    }
}
