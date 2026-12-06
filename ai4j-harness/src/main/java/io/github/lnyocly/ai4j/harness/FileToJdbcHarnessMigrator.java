package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lossless, idempotent, read-only-source migrator from a standalone
 * {@code .ai4j/harness/} ({@link FileHarnessStore}) directory into a central
 * multi-tenant incremental JDBC ledger ({@link JdbcHarnessStore}, PostgreSQL or H2).
 *
 * <p>Guarantees:</p>
 * <ul>
 *   <li>Source directory files ({@code state.json}, {@code journal.jsonl},
 *       {@code events.jsonl}, {@code entities.json}, {@code writer-epoch.json})
 *       are strictly read-only and never mutated or deleted.</li>
 *   <li>{@code dryRun=true} reports exact entity/relation/lease/node/event
 *       counts and performs zero writes to the target database.</li>
 *   <li>All inserts run inside one tenant-fenced ACID transaction
 *       ({@link TenantContext#executeInTransaction}) with {@code ON CONFLICT DO NOTHING}
 *       idempotency, so repeating the migration produces zero duplicate rows.</li>
 *   <li>Optional post-migration round-trip verification reloads the target
 *       ledger via {@link JdbcHarnessStore} and compares every core collection
 *       against the source snapshot.</li>
 * </ul>
 */
public final class FileToJdbcHarnessMigrator {

    private FileToJdbcHarnessMigrator() {
    }

    public static MigrationReport migrate(Path sourcePath,
                                          DataSource targetDataSource,
                                          String tenantId,
                                          String targetHarnessId,
                                          boolean dryRun) {
        return migrate(sourcePath, targetDataSource, null, tenantId, targetHarnessId, dryRun, true);
    }

    public static MigrationReport migrate(Path sourcePath,
                                          DataSource targetDataSource,
                                          HarnessSqlDialect dialect,
                                          String tenantId,
                                          String targetHarnessId,
                                          boolean dryRun,
                                          boolean verifyRoundTrip) {
        if (sourcePath == null) {
            throw new HarnessValidationException("source harness directory is required");
        }
        if (!dryRun && targetDataSource == null) {
            throw new HarnessValidationException("target JDBC DataSource is required");
        }
        final Path resolvedDir = resolveSourceDirectory(sourcePath);
        final String normalizedTenant = TenantContext.normalizeTenantId(
                tenantId == null || tenantId.trim().isEmpty()
                        ? TenantContext.DEFAULT_TENANT_ID : tenantId);

        SourceSnapshot source = readSourceReadOnly(resolvedDir);
        final String effectiveHarnessId = HarnessSupport.trimToNull(targetHarnessId) != null
                ? targetHarnessId.trim() : source.detectedHarnessId;

        HarnessState normalizedState = source.state.copy();
        normalizedState.setHarnessId(effectiveHarnessId);
        normalizedState.ensureCollections();

        Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> entities =
                HarnessEntityIndex.extractTableEntitiesFromState(normalizedTenant, effectiveHarnessId, normalizedState);
        List<HarnessEventRecord> canonicalEvents = buildCanonicalEvents(
                effectiveHarnessId, normalizedState, source.cqrsEvents);

        HarnessSqlDialect effectiveDialect = dialect;
        if (effectiveDialect == null && targetDataSource != null) {
            effectiveDialect = HarnessSqlDialect.detect(targetDataSource);
        }

        if (dryRun) {
            if (targetDataSource != null) {
                verifyTargetReachable(targetDataSource);
            }
            return MigrationReport.builder()
                    .sourceDirectory(resolvedDir.toString())
                    .tenantId(normalizedTenant)
                    .sourceHarnessId(source.detectedHarnessId)
                    .harnessId(effectiveHarnessId)
                    .dialect(effectiveDialect == null ? "NONE" : effectiveDialect.name())
                    .dryRun(true)
                    .migrated(false)
                    .verified(true)
                    .sourceVersion(normalizedState.getVersion())
                    .sourceWriterEpoch(source.writerEpoch.getEpoch())
                    .sourceTasks(normalizedState.getTasks().size())
                    .sourceWorks(normalizedState.getWorks().size())
                    .sourceDecisions(normalizedState.getDecisions().size())
                    .sourceFacts(normalizedState.getFacts().size())
                    .sourceExecutions(normalizedState.getExecutions().size())
                    .sourceRelations(normalizedState.getRelations().size())
                    .sourceLeases(normalizedState.getLeases().size())
                    .sourceNodes(normalizedState.getFleetNodes().size())
                    .sourceEvents(canonicalEvents.size())
                    .sourceEntities(entities.size())
                    .build();
        }

        final HarnessSqlDialect resolvedDialect = effectiveDialect;
        // Ensure target schema & FORCE RLS policies exist (no-op when already provisioned by DBA).
        JdbcHarnessStore targetStore = JdbcHarnessStore.builder()
                .dataSource(targetDataSource)
                .dialect(resolvedDialect)
                .tenantId(normalizedTenant)
                .harnessId(effectiveHarnessId)
                .autoInitializeSchema(true)
                .autoMigrateLegacyState(false)
                .build();

        final SourceSnapshot finalSource = source;
        final HarnessState finalState = normalizedState;
        final Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> finalEntities = entities;
        final List<HarnessEventRecord> finalEvents = canonicalEvents;

        MigrationCounts counts = TenantContext.executeInTransaction(targetDataSource, resolvedDialect,
                normalizedTenant, false, "file-to-jdbc Harness migration failed",
                new TenantContext.TenantConnectionAction<MigrationCounts>() {
                    @Override
                    public MigrationCounts run(Connection connection, String effectiveTenantId) throws SQLException {
                        JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.lockHeadRow(
                                connection, resolvedDialect, effectiveTenantId, effectiveHarnessId);

                        MigrationCounts c = new MigrationCounts();
                        for (HarnessEntityRecord entity : finalEntities.values()) {
                            if (JdbcHarnessTableOps.insertEntityIfAbsent(
                                    connection, resolvedDialect, effectiveTenantId, effectiveHarnessId, entity)) {
                                c.insertedEntities++;
                            } else {
                                c.skippedEntities++;
                            }
                        }

                        for (RelationRecord relation : finalState.getRelations().values()) {
                            if (relation == null || relation.getRelationId() == null) {
                                continue;
                            }
                            if (JdbcHarnessTableOps.insertRelationIfAbsent(
                                    connection, resolvedDialect, effectiveTenantId, effectiveHarnessId, relation)) {
                                c.insertedRelations++;
                            } else {
                                c.skippedRelations++;
                            }
                        }

                        for (LeaseRecord lease : finalState.getLeases().values()) {
                            if (lease == null || lease.getLeaseId() == null) {
                                continue;
                            }
                            ExecutionRecord exec = lease.getExecutionId() == null
                                    ? null : finalState.getExecutions().get(lease.getExecutionId());
                            if (JdbcHarnessTableOps.insertLeaseIfAbsent(
                                    connection, resolvedDialect, effectiveTenantId, effectiveHarnessId, lease,
                                    exec == null ? null : exec.getTaskId(),
                                    exec == null ? null : exec.getScopeKey(),
                                    exec == null ? null : exec.getAssignedNodeId(),
                                    exec == null ? 0 : exec.getPriority(),
                                    exec == null ? null : exec.getRequiredTags())) {
                                c.insertedLeases++;
                            } else {
                                c.skippedLeases++;
                            }
                        }

                        // Ensure runnable READY executions from standalone file ledger get READY dispatch slots,
                        // only when the target execution itself is still in READY status.
                        for (ExecutionRecord exec : finalState.getExecutions().values()) {
                            if (exec == null || exec.getExecutionId() == null
                                    || !ExecutionStatus.READY.equals(exec.getStatus())) {
                                continue;
                            }
                            HarnessEntityRecord targetExecRow = JdbcHarnessTableOps.getEntity(
                                    connection, effectiveTenantId, effectiveHarnessId,
                                    HarnessEntityIndex.TYPE_EXECUTION, exec.getExecutionId(), false);
                            if (targetExecRow == null || !ExecutionStatus.READY.name().equals(targetExecRow.getStatus())) {
                                continue;
                            }
                            TaskRecord task = exec.getTaskId() == null
                                    ? null : finalState.getTasks().get(exec.getTaskId());
                            boolean taskBlocksReadySlot = task != null && (exec.reviewExecution()
                                    ? !TaskStatus.IN_REVIEW.equals(task.getStatus())
                                    : (TaskStatus.BLOCKED.equals(task.getStatus())
                                    || TaskStatus.CANCELLED.equals(task.getStatus())
                                    || TaskStatus.DONE.equals(task.getStatus())
                                    || TaskStatus.IN_REVIEW.equals(task.getStatus())));
                            if (taskBlocksReadySlot) {
                                continue;
                            }
                            if (JdbcHarnessTableOps.enqueueReadyLease(
                                    connection, resolvedDialect, effectiveTenantId, effectiveHarnessId,
                                    exec.getExecutionId(), exec.getTaskId(),
                                    exec.getScopeKey(), exec.getTargetNodeId(),
                                    exec.getPriority(), exec.getRequiredTags())) {
                                c.enqueuedReadySlots++;
                            }
                        }

                        for (FleetNodeRecord node : finalState.getFleetNodes().values()) {
                            if (node == null || node.getNodeId() == null) {
                                continue;
                            }
                            if (JdbcHarnessTableOps.insertNodeIfAbsent(
                                    connection, resolvedDialect, effectiveTenantId, effectiveHarnessId, node)) {
                                c.insertedNodes++;
                            } else {
                                c.skippedNodes++;
                            }
                        }

                        long maxSeq = head.headSeq;
                        for (HarnessEventRecord event : finalEvents) {
                            maxSeq = Math.max(maxSeq, event.getSeq());
                            if (JdbcHarnessTableOps.insertEventIfAbsent(
                                    connection, resolvedDialect, effectiveTenantId, effectiveHarnessId, event)) {
                                c.insertedEvents++;
                            } else {
                                c.skippedEvents++;
                            }
                        }

                        long resolvedVersion = Math.max(head.stateVersion, finalState.getVersion());
                        long resolvedEpoch = Math.max(head.writerEpoch, finalSource.writerEpoch.getEpoch());
                        String resolvedHolder = finalSource.writerEpoch.getEpoch() > head.writerEpoch
                                ? finalSource.writerEpoch.getHolderNodeId() : head.holderNodeId;
                        long resolvedEpochAt = finalSource.writerEpoch.getEpoch() > head.writerEpoch
                                ? finalSource.writerEpoch.getAcquiredAtEpochMs() : head.epochAcquiredAt;
                        long resolvedUpdatedAt = Math.max(head.updatedAt,
                                Math.max(finalState.getUpdatedAtEpochMs(), HarnessSupport.now()));

                        JdbcHarnessTableOps.updateHeadRow(connection, effectiveTenantId, effectiveHarnessId,
                                resolvedVersion, maxSeq, resolvedEpoch, resolvedHolder, resolvedEpochAt,
                                resolvedUpdatedAt);
                        return c;
                    }
                });

        List<String> mismatches = Collections.emptyList();
        boolean verified = true;
        if (verifyRoundTrip) {
            mismatches = verifyRoundTripConsistency(finalState, finalSource.writerEpoch,
                    finalEvents, targetStore);
            verified = mismatches.isEmpty();
        }

        boolean alreadyMigrated = counts.totalInserted() == 0 && (finalEntities.size() + finalEvents.size()
                + finalState.getRelations().size() + finalState.getLeases().size()
                + finalState.getFleetNodes().size()) > 0;

        return MigrationReport.builder()
                .sourceDirectory(resolvedDir.toString())
                .tenantId(normalizedTenant)
                .sourceHarnessId(source.detectedHarnessId)
                .harnessId(effectiveHarnessId)
                .dialect(resolvedDialect.name())
                .dryRun(false)
                .migrated(counts.totalInserted() > 0)
                .alreadyMigrated(alreadyMigrated)
                .verified(verified)
                .verificationErrors(mismatches)
                .sourceVersion(finalState.getVersion())
                .sourceWriterEpoch(finalSource.writerEpoch.getEpoch())
                .sourceTasks(finalState.getTasks().size())
                .sourceWorks(finalState.getWorks().size())
                .sourceDecisions(finalState.getDecisions().size())
                .sourceFacts(finalState.getFacts().size())
                .sourceExecutions(finalState.getExecutions().size())
                .sourceRelations(finalState.getRelations().size())
                .sourceLeases(finalState.getLeases().size())
                .sourceNodes(finalState.getFleetNodes().size())
                .sourceEvents(finalEvents.size())
                .sourceEntities(finalEntities.size())
                .insertedEntities(counts.insertedEntities)
                .skippedEntities(counts.skippedEntities)
                .insertedRelations(counts.insertedRelations)
                .skippedRelations(counts.skippedRelations)
                .insertedLeases(counts.insertedLeases)
                .skippedLeases(counts.skippedLeases)
                .enqueuedReadySlots(counts.enqueuedReadySlots)
                .insertedNodes(counts.insertedNodes)
                .skippedNodes(counts.skippedNodes)
                .insertedEvents(counts.insertedEvents)
                .skippedEvents(counts.skippedEvents)
                .build();
    }

    /**
     * Resolves either a direct Harness store directory (containing {@code state.json} /
     * {@code events.jsonl} / {@code journal.jsonl}) or a workspace root containing
     * {@code .ai4j/harness/}.
     */
    public static Path resolveSourceDirectory(Path input) {
        Path normalized = input.toAbsolutePath().normalize();
        if (!Files.exists(normalized) || !Files.isDirectory(normalized)) {
            throw new HarnessValidationException("source Harness directory does not exist: " + normalized);
        }
        if (hasLedgerArtifacts(normalized)) {
            return normalized;
        }
        Path dotAi4jHarness = normalized.resolve(".ai4j").resolve("harness");
        if (Files.isDirectory(dotAi4jHarness) && hasLedgerArtifacts(dotAi4jHarness)) {
            return dotAi4jHarness;
        }
        Path directHarness = normalized.resolve("harness");
        if (Files.isDirectory(directHarness) && hasLedgerArtifacts(directHarness)) {
            return directHarness;
        }
        throw new HarnessValidationException(
                "no standalone Harness ledger files (state.json / journal.jsonl / events.jsonl) found in: "
                        + normalized);
    }

    private static boolean hasLedgerArtifacts(Path dir) {
        return Files.isRegularFile(dir.resolve("state.json"))
                || Files.isRegularFile(dir.resolve("journal.jsonl"))
                || Files.isRegularFile(dir.resolve("events.jsonl"))
                || Files.isRegularFile(dir.resolve("entities.json"))
                || Files.isRegularFile(dir.resolve("writer-epoch.json"));
    }

    private static SourceSnapshot readSourceReadOnly(Path dir) {
        Path stateFile = dir.resolve("state.json");
        Path journalFile = dir.resolve("journal.jsonl");
        Path eventsFile = dir.resolve("events.jsonl");
        Path writerEpochFile = dir.resolve("writer-epoch.json");
        try {
            HarnessState state = null;
            if (Files.isRegularFile(stateFile)) {
                String json = new String(Files.readAllBytes(stateFile), StandardCharsets.UTF_8);
                if (!json.trim().isEmpty()) {
                    state = HarnessJson.fromJson(json, HarnessState.class);
                }
            }
            if (Files.isRegularFile(journalFile)) {
                List<String> lines = Files.readAllLines(journalFile, StandardCharsets.UTF_8);
                int lastNonBlank = lastNonBlankIndex(lines);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (line.trim().isEmpty()) {
                        continue;
                    }
                    try {
                        Map<String, Object> envelope = HarnessJson.parseMap(line);
                        if (envelope != null && envelope.containsKey("state")) {
                            HarnessState candidate = HarnessJson.convert(envelope.get("state"), HarnessState.class);
                            if (candidate != null && (state == null || candidate.getVersion() >= state.getVersion())) {
                                state = candidate;
                            }
                        }
                    } catch (RuntimeException error) {
                        if (i == lastNonBlank) {
                            continue;
                        }
                        throw new HarnessStoreException("corrupt source journal line " + (i + 1), error);
                    }
                }
            }

            List<HarnessEventRecord> cqrsEvents = new ArrayList<HarnessEventRecord>();
            if (Files.isRegularFile(eventsFile)) {
                List<String> lines = Files.readAllLines(eventsFile, StandardCharsets.UTF_8);
                int lastNonBlank = lastNonBlankIndex(lines);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (line.trim().isEmpty()) {
                        continue;
                    }
                    try {
                        HarnessEventRecord event = HarnessJson.fromJson(line, HarnessEventRecord.class);
                        if (event != null) {
                            cqrsEvents.add(event);
                        }
                    } catch (RuntimeException error) {
                        if (i == lastNonBlank) {
                            continue;
                        }
                        throw new HarnessStoreException("corrupt source events.jsonl line " + (i + 1), error);
                    }
                }
            }

            WriterEpochFence epoch = new WriterEpochFence(0L, null, 0L);
            if (Files.isRegularFile(writerEpochFile)) {
                String json = new String(Files.readAllBytes(writerEpochFile), StandardCharsets.UTF_8);
                if (!json.trim().isEmpty()) {
                    WriterEpochFence decoded = HarnessJson.fromJson(json, WriterEpochFence.class);
                    if (decoded != null) {
                        epoch = decoded;
                    }
                }
            }

            String detectedHarnessId = null;
            if (state != null && HarnessSupport.trimToNull(state.getHarnessId()) != null) {
                detectedHarnessId = state.getHarnessId().trim();
            } else {
                for (HarnessEventRecord e : cqrsEvents) {
                    if (e != null && HarnessSupport.trimToNull(e.getHarnessId()) != null) {
                        detectedHarnessId = e.getHarnessId().trim();
                        break;
                    }
                }
            }
            if (detectedHarnessId == null) {
                detectedHarnessId = "default";
            }

            if (state == null) {
                state = HarnessState.empty(detectedHarnessId);
                if (!cqrsEvents.isEmpty()) {
                    Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> folded =
                            HarnessProjectionEngine.foldEvents(detectedHarnessId, cqrsEvents);
                    for (HarnessEntityRecord entity : folded.values()) {
                        HarnessProjectionEngine.applyProjectedEntity(state, entity);
                    }
                    state.setEvents(new ArrayList<HarnessEventRecord>(cqrsEvents));
                }
            }
            state.ensureCollections();
            return new SourceSnapshot(detectedHarnessId, state, cqrsEvents, epoch);
        } catch (IOException error) {
            throw new HarnessStoreException("failed to read standalone Harness directory: " + dir, error);
        }
    }

    private static List<HarnessEventRecord> buildCanonicalEvents(String harnessId,
                                                                 HarnessState state,
                                                                 List<HarnessEventRecord> cqrsEvents) {
        Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> allProjected =
                HarnessProjectionEngine.extractEntitiesFromState(harnessId, state);
        List<HarnessEventRecord> rawSource = (cqrsEvents != null && !cqrsEvents.isEmpty())
                ? cqrsEvents
                : (state.getEvents() == null ? Collections.<HarnessEventRecord>emptyList() : state.getEvents());
        List<HarnessEventRecord> ordered = new ArrayList<HarnessEventRecord>(rawSource.size());
        long nextSeq = 1L;
        for (HarnessEventRecord raw : rawSource) {
            if (raw == null) {
                continue;
            }
            long seq = raw.getSeq() > 0L ? raw.getSeq() : nextSeq;
            nextSeq = Math.max(nextSeq, seq + 1L);
            HarnessEventRecord enriched = HarnessProjectionEngine.enrichEventForLedger(
                    harnessId, seq, raw, allProjected);
            enriched.setHarnessId(harnessId);
            ordered.add(enriched);
        }
        Collections.sort(ordered, new Comparator<HarnessEventRecord>() {
            @Override
            public int compare(HarnessEventRecord left, HarnessEventRecord right) {
                return Long.compare(left.getSeq(), right.getSeq());
            }
        });
        return ordered;
    }

    private static List<String> verifyRoundTripConsistency(HarnessState expected,
                                                           WriterEpochFence expectedEpoch,
                                                           List<HarnessEventRecord> expectedEvents,
                                                           JdbcHarnessStore targetStore) {
        List<String> mismatches = new ArrayList<String>();
        HarnessState loaded = targetStore.load();
        loaded.ensureCollections();
        verifyMapKeys("tasks", expected.getTasks(), loaded.getTasks(), mismatches);
        verifyMapKeys("works", expected.getWorks(), loaded.getWorks(), mismatches);
        verifyMapKeys("executions", expected.getExecutions(), loaded.getExecutions(), mismatches);
        verifyMapKeys("facts", expected.getFacts(), loaded.getFacts(), mismatches);
        verifyMapKeys("decisions", expected.getDecisions(), loaded.getDecisions(), mismatches);
        verifyMapKeys("evidence", expected.getEvidence(), loaded.getEvidence(), mismatches);
        verifyMapKeys("relations", expected.getRelations(), loaded.getRelations(), mismatches);
        verifyMapKeys("leases", expected.getLeases(), loaded.getLeases(), mismatches);
        verifyMapKeys("escalations", expected.getEscalations(), loaded.getEscalations(), mismatches);
        verifyMapKeys("checkpoints", expected.getCheckpoints(), loaded.getCheckpoints(), mismatches);
        verifyMapKeys("waits", expected.getWaits(), loaded.getWaits(), mismatches);
        verifyMapKeys("wakeups", expected.getWakeups(), loaded.getWakeups(), mismatches);
        verifyMapKeys("submissions", expected.getSubmissions(), loaded.getSubmissions(), mismatches);
        verifyMapKeys("reviews", expected.getReviews(), loaded.getReviews(), mismatches);
        verifyMapKeys("typedArtifacts", expected.getTypedArtifacts(), loaded.getTypedArtifacts(), mismatches);
        verifyMapKeys("fleetNodes", expected.getFleetNodes(), loaded.getFleetNodes(), mismatches);

        if (loaded.getVersion() < expected.getVersion()) {
            mismatches.add("state version mismatch: expected >= " + expected.getVersion()
                    + " but target has " + loaded.getVersion());
        }
        WriterEpochFence targetEpoch = targetStore.currentWriterEpoch();
        if (targetEpoch.getEpoch() < expectedEpoch.getEpoch()) {
            mismatches.add("writerEpoch mismatch: expected >= " + expectedEpoch.getEpoch()
                    + " but target has " + targetEpoch.getEpoch());
        }
        List<HarnessEventRecord> targetEvents = targetStore.listEventsSince(0L,
                Math.max(100, expectedEvents.size() + 10));
        if (targetEvents.size() < expectedEvents.size()) {
            mismatches.add("events count mismatch: expected >= " + expectedEvents.size()
                    + " but target has " + targetEvents.size());
        }
        return mismatches;
    }

    private static <T> void verifyMapKeys(String name,
                                          Map<String, T> expected,
                                          Map<String, T> actual,
                                          List<String> mismatches) {
        if (expected == null || expected.isEmpty()) {
            return;
        }
        for (String key : expected.keySet()) {
            if (actual == null || !actual.containsKey(key)) {
                mismatches.add("missing " + name + " entry in target JDBC store: " + key);
            }
        }
    }

    private static void verifyTargetReachable(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection()) {
            if (connection == null) {
                throw new HarnessStoreException("target DataSource returned null connection");
            }
        } catch (SQLException e) {
            throw new HarnessStoreException("cannot connect to target JDBC database: " + e.getMessage(), e);
        }
    }

    private static int lastNonBlankIndex(List<String> lines) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (!lines.get(i).trim().isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    private static final class SourceSnapshot {
        final String detectedHarnessId;
        final HarnessState state;
        final List<HarnessEventRecord> cqrsEvents;
        final WriterEpochFence writerEpoch;

        SourceSnapshot(String detectedHarnessId,
                       HarnessState state,
                       List<HarnessEventRecord> cqrsEvents,
                       WriterEpochFence writerEpoch) {
            this.detectedHarnessId = detectedHarnessId;
            this.state = state;
            this.cqrsEvents = cqrsEvents;
            this.writerEpoch = writerEpoch;
        }
    }

    private static final class MigrationCounts {
        int insertedEntities;
        int skippedEntities;
        int insertedRelations;
        int skippedRelations;
        int insertedLeases;
        int skippedLeases;
        int enqueuedReadySlots;
        int insertedNodes;
        int skippedNodes;
        int insertedEvents;
        int skippedEvents;

        int totalInserted() {
            return insertedEntities + insertedRelations + insertedLeases
                    + enqueuedReadySlots + insertedNodes + insertedEvents;
        }
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MigrationReport {
        private String sourceDirectory;
        private String tenantId;
        private String sourceHarnessId;
        private String harnessId;
        private String dialect;
        private boolean dryRun;
        private boolean migrated;
        private boolean alreadyMigrated;
        private boolean verified;
        private long sourceVersion;
        private long sourceWriterEpoch;
        private int sourceTasks;
        private int sourceWorks;
        private int sourceDecisions;
        private int sourceFacts;
        private int sourceExecutions;
        private int sourceRelations;
        private int sourceLeases;
        private int sourceNodes;
        private int sourceEvents;
        private int sourceEntities;
        private int insertedEntities;
        private int skippedEntities;
        private int insertedRelations;
        private int skippedRelations;
        private int insertedLeases;
        private int skippedLeases;
        private int enqueuedReadySlots;
        private int insertedNodes;
        private int skippedNodes;
        private int insertedEvents;
        private int skippedEvents;

        @Builder.Default
        private List<String> verificationErrors = new ArrayList<String>();
    }
}
