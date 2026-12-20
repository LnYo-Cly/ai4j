package io.github.lnyocly.ai4j.harness;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Package-private candidate selection, terminal-state validation, and event SQL
 * helpers for {@link HarnessColdArchiveService}.
 */
final class ColdArchiveSupport {

    private static final String SQL_EVENTS_BY_ENTITY =
            "SELECT tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                    + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                    + "timestamp_epoch_ms, payload_json, schema_version "
                    + "FROM ai4j_harness_events "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ? "
                    + "ORDER BY seq ASC";

    private static final String SQL_DELETE_EVENT_BY_SEQ =
            "DELETE FROM ai4j_harness_events WHERE tenant_id = ? AND harness_id = ? AND seq = ?";

    private ColdArchiveSupport() {
    }

    static ArchiveSnapshot collectSnapshot(Connection connection,
                                           String tenantId,
                                           String harnessId,
                                           long cutoffMs,
                                           boolean hasExplicitCutoff,
                                           String scopeFilter,
                                           List<String> explicitEntityIds,
                                           boolean selectPurgeManifests) throws SQLException {
        Map<String, HarnessEntityRecord> selected = new LinkedHashMap<String, HarnessEntityRecord>();
        Set<String> alreadyArchivedManifests = new LinkedHashSet<String>();

        if (explicitEntityIds != null && !explicitEntityIds.isEmpty()) {
            Set<String> requestedKeys = new LinkedHashSet<String>();
            Set<String> candidateManifests = new LinkedHashSet<String>();
            for (String rawRef : explicitEntityIds) {
                String trimmed = HarnessSupport.trimToNull(rawRef);
                if (trimmed == null) {
                    continue;
                }
                HarnessEntityRecord entity = resolveExplicitEntity(connection, tenantId, harnessId, trimmed);
                if (entity == null) {
                    throw new HarnessValidationException("archive target entity not found: " + trimmed);
                }
                if (!isTerminalStatus(entity.getEntityType(), entity.getStatus())) {
                    throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_ACTIVE_ENTITY_DENIED,
                            "cannot archive active/non-terminal entity "
                                    + entity.getEntityType() + ":" + entity.getEntityId()
                                    + " (status=" + entity.getStatus() + ")");
                }
                if (HarnessEntityIndex.TYPE_WORK.equals(entity.getEntityType())
                        && hasActiveChildTasks(connection, tenantId, harnessId, entity)) {
                    throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_ACTIVE_ENTITY_DENIED,
                            "cannot archive work " + entity.getEntityId() + " with active/non-terminal child tasks");
                }
                if (HarnessEntityIndex.TYPE_TASK.equals(entity.getEntityType())
                        && hasActiveExecutions(connection, tenantId, harnessId, entity.getEntityId())) {
                    throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_ACTIVE_ENTITY_DENIED,
                            "cannot archive task " + entity.getEntityId() + " with active/non-terminal executions");
                }
                if (scopeFilter != null) {
                    String entityScope = resolveEntityScope(connection, tenantId, harnessId, entity);
                    if (!scopeFilter.equals(entityScope)) {
                        throw new HarnessValidationException("archive target entity "
                                + entity.getEntityType() + ":" + entity.getEntityId()
                                + " is outside requested scope " + scopeFilter);
                    }
                }
                if (hasExplicitCutoff && entity.getUpdatedAtEpochMs() > cutoffMs) {
                    continue;
                }
                requestedKeys.add(entityKey(entity.getEntityType(), entity.getEntityId()));
                if (HarnessEntityIndex.TYPE_TASK.equals(entity.getEntityType())) {
                    collectRequestedTaskExecutions(connection, tenantId, harnessId, entity.getEntityId(),
                            requestedKeys, candidateManifests);
                }
                ArchiveIndexRecord existingIdx = JdbcHarnessWatermarkStore.getArchiveIndex(
                        connection, tenantId, harnessId, entity.getEntityType(), entity.getEntityId());
                if (existingIdx != null) {
                    if (existingIdx.getArchiveState() == ArchiveState.ARCHIVED) {
                        candidateManifests.add(existingIdx.getManifestSha256());
                    }
                    continue;
                }
                addEntityWithTerminalChildren(connection, tenantId, harnessId, entity, selected);
            }
            if (selectPurgeManifests) {
                for (String manifestSha : candidateManifests) {
                    validateAndCollectExplicitPurgeManifest(connection, tenantId, harnessId,
                            manifestSha, requestedKeys, alreadyArchivedManifests);
                }
            }
        } else {
            collectEligibleByCutoff(connection, tenantId, harnessId,
                    HarnessEntityIndex.TYPE_WORK, cutoffMs, scopeFilter, selected);
            collectEligibleByCutoff(connection, tenantId, harnessId,
                    HarnessEntityIndex.TYPE_TASK, cutoffMs, scopeFilter, selected);
            if (selectPurgeManifests) {
                collectEligibleArchivedManifests(connection, tenantId, harnessId,
                        cutoffMs, scopeFilter, alreadyArchivedManifests);
            }
        }

        List<HarnessEntityRecord> entities = new ArrayList<HarnessEntityRecord>(selected.values());
        List<ArchiveManifest.ArchivedEntityRef> refs = new ArrayList<ArchiveManifest.ArchivedEntityRef>(entities.size());
        Map<Long, HarnessEventRecord> eventsBySeq = new LinkedHashMap<Long, HarnessEventRecord>();
        Map<String, RelationRecord> relationsById = new LinkedHashMap<String, RelationRecord>();

        for (HarnessEntityRecord entity : entities) {
            refs.add(ArchiveManifest.ArchivedEntityRef.builder()
                    .entityType(entity.getEntityType())
                    .entityId(entity.getEntityId())
                    .status(entity.getStatus())
                    .entityVersion(entity.getEntityVersion())
                    .updatedAtEpochMs(entity.getUpdatedAtEpochMs())
                    .build());
            for (HarnessEventRecord evt : listEventsForEntity(
                    connection, tenantId, harnessId, entity.getEntityType(), entity.getEntityId())) {
                eventsBySeq.put(Long.valueOf(evt.getSeq()), evt);
            }
            EntityKind kind = parseEntityKind(entity.getEntityType());
            if (kind != null) {
                for (RelationRecord rel : JdbcHarnessTableOps.listRelationsFrom(
                        connection, tenantId, harnessId, kind, entity.getEntityId(), null)) {
                    relationsById.put(rel.getRelationId(), rel);
                }
                for (RelationRecord rel : JdbcHarnessTableOps.listRelationsTo(
                        connection, tenantId, harnessId, kind, entity.getEntityId(), null)) {
                    relationsById.put(rel.getRelationId(), rel);
                }
            }
        }

        return new ArchiveSnapshot(
                entities,
                new ArrayList<HarnessEventRecord>(eventsBySeq.values()),
                new ArrayList<RelationRecord>(relationsById.values()),
                refs,
                alreadyArchivedManifests);
    }

    static boolean isTerminalStatus(String entityType, String status) {
        if (status == null) {
            return false;
        }
        if (HarnessEntityIndex.TYPE_WORK.equals(entityType)) {
            return WorkStatus.DONE.name().equals(status) || WorkStatus.CANCELLED.name().equals(status);
        }
        if (HarnessEntityIndex.TYPE_TASK.equals(entityType)) {
            return TaskStatus.DONE.name().equals(status) || TaskStatus.CANCELLED.name().equals(status);
        }
        if (HarnessEntityIndex.TYPE_EXECUTION.equals(entityType)) {
            return ExecutionStatus.SUCCEEDED.name().equals(status)
                    || ExecutionStatus.FAILED.name().equals(status)
                    || ExecutionStatus.CANCELLED.name().equals(status);
        }
        return false;
    }

    static long resolveCutoffEpochMs(ColdArchiveOptions opts, long now) {
        if (opts.getArchivedBeforeEpochMs() != null) {
            return opts.getArchivedBeforeEpochMs().longValue();
        }
        if (opts.getOlderThanMs() != null) {
            long age = Math.max(0L, opts.getOlderThanMs().longValue());
            return now - age;
        }
        return now;
    }

    static int deleteEventBySeq(Connection connection,
                                String tenantId,
                                String harnessId,
                                long seq) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_DELETE_EVENT_BY_SEQ)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setLong(3, seq);
            return st.executeUpdate();
        }
    }

    private static void collectEligibleByCutoff(Connection connection,
                                                String tenantId,
                                                String harnessId,
                                                String entityType,
                                                long cutoffMs,
                                                String scopeFilter,
                                                Map<String, HarnessEntityRecord> selected) throws SQLException {
        for (HarnessEntityRecord row : JdbcHarnessTableOps.listEntitiesByType(
                connection, tenantId, harnessId, entityType, scopeFilter, null)) {
            if (row == null || !isTerminalStatus(entityType, row.getStatus())) {
                continue;
            }
            if (row.getUpdatedAtEpochMs() > cutoffMs) {
                continue;
            }
            if (JdbcHarnessWatermarkStore.getArchiveIndex(
                    connection, tenantId, harnessId, entityType, row.getEntityId()) != null) {
                continue;
            }
            if (HarnessEntityIndex.TYPE_WORK.equals(entityType)
                    && hasActiveChildTasks(connection, tenantId, harnessId, row)) {
                continue;
            }
            if (HarnessEntityIndex.TYPE_TASK.equals(entityType)
                    && hasActiveExecutions(connection, tenantId, harnessId, row.getEntityId())) {
                continue;
            }
            addEntityWithTerminalChildren(connection, tenantId, harnessId, row, selected);
        }
    }

    private static void addEntityWithTerminalChildren(Connection connection,
                                                      String tenantId,
                                                      String harnessId,
                                                      HarnessEntityRecord entity,
                                                      Map<String, HarnessEntityRecord> selected) throws SQLException {
        selected.put(entity.getEntityType() + ":" + entity.getEntityId(), entity);
        if (HarnessEntityIndex.TYPE_TASK.equals(entity.getEntityType())) {
            for (HarnessEntityRecord exec : JdbcHarnessTableOps.listEntitiesByTask(
                    connection, tenantId, harnessId, HarnessEntityIndex.TYPE_EXECUTION, entity.getEntityId())) {
                if (exec == null) {
                    continue;
                }
                if (!isTerminalStatus(HarnessEntityIndex.TYPE_EXECUTION, exec.getStatus())) {
                    throw new HarnessConflictException(HarnessColdArchiveService.ERROR_ARCHIVE_ACTIVE_ENTITY_DENIED,
                            "cannot archive task " + entity.getEntityId()
                                    + " with active execution " + exec.getEntityId()
                                    + " (status=" + exec.getStatus() + ")");
                }
                if (JdbcHarnessWatermarkStore.getArchiveIndex(
                        connection, tenantId, harnessId, HarnessEntityIndex.TYPE_EXECUTION, exec.getEntityId()) == null) {
                    selected.put(exec.getEntityType() + ":" + exec.getEntityId(), exec);
                }
            }
        }
    }

    private static HarnessEntityRecord resolveExplicitEntity(Connection connection,
                                                             String tenantId,
                                                             String harnessId,
                                                             String rawRef) throws SQLException {
        int colon = rawRef.indexOf(':');
        if (colon > 0 && colon < rawRef.length() - 1) {
            String type = rawRef.substring(0, colon).trim().toUpperCase(Locale.ROOT);
            String id = rawRef.substring(colon + 1).trim();
            return JdbcHarnessTableOps.getEntity(connection, tenantId, harnessId, type, id, false);
        }
        HarnessEntityRecord task = JdbcHarnessTableOps.getEntity(
                connection, tenantId, harnessId, HarnessEntityIndex.TYPE_TASK, rawRef, false);
        if (task != null) {
            return task;
        }
        HarnessEntityRecord work = JdbcHarnessTableOps.getEntity(
                connection, tenantId, harnessId, HarnessEntityIndex.TYPE_WORK, rawRef, false);
        if (work != null) {
            return work;
        }
        return JdbcHarnessTableOps.getEntity(
                connection, tenantId, harnessId, HarnessEntityIndex.TYPE_EXECUTION, rawRef, false);
    }

    private static boolean hasActiveChildTasks(Connection connection,
                                               String tenantId,
                                               String harnessId,
                                               HarnessEntityRecord workRow) throws SQLException {
        WorkRecord work = workRow.decode(WorkRecord.class);
        if (work != null && work.getTaskIds() != null) {
            for (String tid : work.getTaskIds()) {
                HarnessEntityRecord t = JdbcHarnessTableOps.getEntity(
                        connection, tenantId, harnessId, HarnessEntityIndex.TYPE_TASK, tid, false);
                if (t != null && !isTerminalStatus(HarnessEntityIndex.TYPE_TASK, t.getStatus())) {
                    return true;
                }
            }
        }
        for (HarnessEntityRecord t : JdbcHarnessTableOps.listEntitiesByRef(
                connection, tenantId, harnessId, HarnessEntityIndex.TYPE_TASK, workRow.getEntityId())) {
            if (t != null && !isTerminalStatus(HarnessEntityIndex.TYPE_TASK, t.getStatus())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasActiveExecutions(Connection connection,
                                               String tenantId,
                                               String harnessId,
                                               String taskId) throws SQLException {
        for (HarnessEntityRecord exec : JdbcHarnessTableOps.listEntitiesByTask(
                connection, tenantId, harnessId, HarnessEntityIndex.TYPE_EXECUTION, taskId)) {
            if (exec != null && !isTerminalStatus(HarnessEntityIndex.TYPE_EXECUTION, exec.getStatus())) {
                return true;
            }
        }
        return false;
    }

    private static List<HarnessEventRecord> listEventsForEntity(Connection connection,
                                                                String tenantId,
                                                                String harnessId,
                                                                String entityType,
                                                                String entityId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_EVENTS_BY_ENTITY)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, entityType);
            st.setString(4, entityId);
            try (ResultSet rs = st.executeQuery()) {
                List<HarnessEventRecord> out = new ArrayList<HarnessEventRecord>();
                while (rs.next()) {
                    long rawExpected = rs.getLong("expected_version");
                    Long expectedVersion = rs.wasNull() ? null : Long.valueOf(rawExpected);
                    int schemaVersion = rs.getInt("schema_version");
                    if (rs.wasNull() || schemaVersion <= 0) {
                        schemaVersion = HarnessEventRecord.LEGACY_SCHEMA_VERSION;
                    }
                    out.add(HarnessEventRecord.builder()
                            .schemaVersion(schemaVersion)
                            .harnessId(rs.getString("harness_id")).seq(rs.getLong("seq"))
                            .eventId(rs.getString("event_id"))
                            .entityType(rs.getString("entity_type"))
                            .entityId(rs.getString("entity_id"))
                            .eventType(rs.getString("event_type"))
                            .expectedVersion(expectedVersion)
                            .entityVersion(rs.getLong("entity_version"))
                            .writerEpoch(rs.getLong("writer_epoch"))
                            .actor(rs.getString("actor"))
                            .idempotencyKey(rs.getString("idempotency_key"))
                            .timestampEpochMs(rs.getLong("timestamp_epoch_ms"))
                            .payloadJson(rs.getString("payload_json"))
                            .build());
                }
                return out;
            }
        }
    }

    private static void collectRequestedTaskExecutions(Connection connection,
                                                       String tenantId,
                                                       String harnessId,
                                                       String taskId,
                                                       Set<String> requestedKeys,
                                                       Set<String> candidateManifests) throws SQLException {
        for (HarnessEntityRecord exec : JdbcHarnessTableOps.listEntitiesByTask(
                connection, tenantId, harnessId, HarnessEntityIndex.TYPE_EXECUTION, taskId)) {
            if (exec == null) {
                continue;
            }
            requestedKeys.add(entityKey(exec.getEntityType(), exec.getEntityId()));
            ArchiveIndexRecord execIdx = JdbcHarnessWatermarkStore.getArchiveIndex(
                    connection, tenantId, harnessId, exec.getEntityType(), exec.getEntityId());
            if (execIdx != null && execIdx.getArchiveState() == ArchiveState.ARCHIVED) {
                candidateManifests.add(execIdx.getManifestSha256());
            }
        }
    }

    private static void validateAndCollectExplicitPurgeManifest(Connection connection,
                                                                String tenantId,
                                                                String harnessId,
                                                                String manifestSha,
                                                                Set<String> requestedKeys,
                                                                Set<String> eligibleOut) throws SQLException {
        List<ArchiveIndexRecord> manifestRows = JdbcHarnessWatermarkStore.listArchiveIndexByManifest(
                connection, tenantId, harnessId, manifestSha);
        if (manifestRows.isEmpty()) {
            return;
        }
        for (ArchiveIndexRecord row : manifestRows) {
            String key = entityKey(row.getEntityType(), row.getEntityId());
            if (!requestedKeys.contains(key)) {
                throw new HarnessConflictException(
                        HarnessColdArchiveService.ERROR_ARCHIVE_PARTIAL_MANIFEST_PURGE_DENIED,
                        "refusing to purge shared archive manifest " + manifestSha
                                + " because it also contains unrequested entity " + key
                                + "; pass manifestSha256 explicitly or include all entities in the manifest");
            }
            if (row.getArchiveState() != ArchiveState.ARCHIVED) {
                return;
            }
        }
        eligibleOut.add(manifestSha);
    }

    private static void collectEligibleArchivedManifests(Connection connection,
                                                         String tenantId,
                                                         String harnessId,
                                                         long cutoffMs,
                                                         String scopeFilter,
                                                         Set<String> eligibleOut) throws SQLException {
        List<String> archivedManifests = JdbcHarnessWatermarkStore.listManifestSha256ByState(
                connection, tenantId, harnessId, ArchiveState.ARCHIVED);
        for (String manifestSha : archivedManifests) {
            if (isManifestEligibleForFilteredPurge(connection, tenantId, harnessId,
                    manifestSha, cutoffMs, scopeFilter)) {
                eligibleOut.add(manifestSha);
            }
        }
    }

    private static boolean isManifestEligibleForFilteredPurge(Connection connection,
                                                              String tenantId,
                                                              String harnessId,
                                                              String manifestSha,
                                                              long cutoffMs,
                                                              String scopeFilter) throws SQLException {
        List<ArchiveIndexRecord> manifestRows = JdbcHarnessWatermarkStore.listArchiveIndexByManifest(
                connection, tenantId, harnessId, manifestSha);
        if (manifestRows.isEmpty()) {
            return false;
        }
        for (ArchiveIndexRecord row : manifestRows) {
            if (row.getArchiveState() != ArchiveState.ARCHIVED) {
                return false;
            }
            HarnessEntityRecord live = JdbcHarnessTableOps.getEntity(
                    connection, tenantId, harnessId, row.getEntityType(), row.getEntityId(), false);
            if (live == null) {
                return false;
            }
            if (!isTerminalStatus(live.getEntityType(), live.getStatus())) {
                return false;
            }
            if (live.getUpdatedAtEpochMs() > cutoffMs) {
                return false;
            }
            if (scopeFilter != null) {
                String entityScope = resolveEntityScope(connection, tenantId, harnessId, live);
                if (!scopeFilter.equals(entityScope)) {
                    return false;
                }
            }
            if (HarnessEntityIndex.TYPE_WORK.equals(live.getEntityType())
                    && hasActiveChildTasks(connection, tenantId, harnessId, live)) {
                return false;
            }
            if (HarnessEntityIndex.TYPE_TASK.equals(live.getEntityType())
                    && hasActiveExecutions(connection, tenantId, harnessId, live.getEntityId())) {
                return false;
            }
        }
        return true;
    }

    private static String resolveEntityScope(Connection connection,
                                             String tenantId,
                                             String harnessId,
                                             HarnessEntityRecord entity) throws SQLException {
        String direct = HarnessSupport.normalizeScope(entity.getScopeKey());
        if (direct != null) {
            return direct;
        }
        if (HarnessEntityIndex.TYPE_EXECUTION.equals(entity.getEntityType())
                && HarnessSupport.trimToNull(entity.getTaskId()) != null) {
            HarnessEntityRecord parentTask = JdbcHarnessTableOps.getEntity(
                    connection, tenantId, harnessId, HarnessEntityIndex.TYPE_TASK, entity.getTaskId(), false);
            if (parentTask != null) {
                return HarnessSupport.normalizeScope(parentTask.getScopeKey());
            }
        }
        return null;
    }

    private static String entityKey(String entityType, String entityId) {
        return entityType + ":" + entityId;
    }

    private static EntityKind parseEntityKind(String entityType) {
        if (entityType == null) {
            return null;
        }
        try {
            return EntityKind.valueOf(entityType);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    static final class ArchiveSnapshot {
        final List<HarnessEntityRecord> entities;
        final List<HarnessEventRecord> events;
        final List<RelationRecord> relations;
        final List<ArchiveManifest.ArchivedEntityRef> entityRefs;
        final Set<String> alreadyArchivedManifests;

        ArchiveSnapshot(List<HarnessEntityRecord> entities,
                        List<HarnessEventRecord> events,
                        List<RelationRecord> relations,
                        List<ArchiveManifest.ArchivedEntityRef> entityRefs,
                        Set<String> alreadyArchivedManifests) {
            this.entities = entities;
            this.events = events;
            this.relations = relations;
            this.entityRefs = entityRefs;
            this.alreadyArchivedManifests = alreadyArchivedManifests;
        }
    }
}
