package io.github.lnyocly.ai4j.harness;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Two-phase safe cold-archive and manifest-restore service backed by
 * {@link JdbcHarnessStore}, {@link JdbcHarnessWatermarkStore}, and {@link HarnessBlobStore}.
 *
 * <p><b>Phase 1 (default, {@code purge=false}):</b> Exports eligible terminal entities, their
 * events, and relations as deterministic JSONL + {@link ArchiveManifest} to
 * {@link HarnessBlobStore} under {@code <tenantId>/<harnessId>/<sha256>}, and marks them
 * {@link ArchiveState#ARCHIVED} in {@code ai4j_harness_archive_index} so hot cursors skip
 * them while leaving all database rows untouched.</p>
 *
 * <p><b>Phase 2 (explicit {@code purge=true} or {@link #purge(String, HarnessActor)}):</b>
 * Fetches and verifies both manifest and bundle SHA-256 digests from {@link HarnessBlobStore}
 * before physically deleting cold rows and advancing {@code archive_state} to
 * {@link ArchiveState#PURGED}. Any active entity or integrity mismatch fails closed with zero
 * partial deletes.</p>
 *
 * <p><b>Restore ({@link #restore(String)}):</b> Re-verifies manifest &amp; bundle SHA-256 and
 * tenant ownership, idempotently restores entities/events/relations, and removes their archive
 * index entries so hot cursors immediately see them again.</p>
 */
public final class HarnessColdArchiveService {

    public static final String ERROR_ARCHIVE_ACTIVE_ENTITY_DENIED = "ARCHIVE_ACTIVE_ENTITY_DENIED";
    public static final String ERROR_ARCHIVE_INTEGRITY_FAILED = "ARCHIVE_INTEGRITY_FAILED";
    public static final String ERROR_ARCHIVE_TENANT_MISMATCH = "ARCHIVE_TENANT_MISMATCH";
    public static final String ERROR_ARCHIVE_NOT_SOFT_ARCHIVED = "ARCHIVE_NOT_SOFT_ARCHIVED";
    public static final String ERROR_ARCHIVE_PARTIAL_MANIFEST_PURGE_DENIED = "ARCHIVE_PARTIAL_MANIFEST_PURGE_DENIED";

    private final JdbcHarnessStore store;
    private final JdbcHarnessWatermarkStore watermarkStore;
    private final HarnessBlobStore blobStore;
    private final HarnessActor defaultActor;

    public HarnessColdArchiveService(JdbcHarnessStore store, HarnessBlobStore blobStore) {
        this(store, new JdbcHarnessWatermarkStore(store), blobStore, null);
    }

    public HarnessColdArchiveService(JdbcHarnessStore store,
                                     JdbcHarnessWatermarkStore watermarkStore,
                                     HarnessBlobStore blobStore,
                                     HarnessActor defaultActor) {
        if (store == null) {
            throw new IllegalArgumentException("JdbcHarnessStore is required");
        }
        if (blobStore == null) {
            throw new IllegalArgumentException("HarnessBlobStore is required");
        }
        this.store = store;
        this.watermarkStore = watermarkStore == null ? new JdbcHarnessWatermarkStore(store) : watermarkStore;
        this.blobStore = blobStore;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-archiver"));
    }

    public JdbcHarnessWatermarkStore getWatermarkStore() {
        return watermarkStore;
    }

    public HarnessBlobStore getBlobStore() {
        return blobStore;
    }

    /** Lists archive index records for the active tenant (optionally filtered by {@link ArchiveState}). */
    public List<ArchiveIndexRecord> listArchives(ArchiveState stateFilter) {
        return watermarkStore.listArchiveIndex(stateFilter);
    }

    /**
     * Executes Phase 1 soft archive (default) and, when {@code options.isPurge()} is true,
     * executes Phase 2 SHA-256 verified physical purge.
     */
    public ColdArchiveResult archive(ColdArchiveOptions rawOptions) {
        final ColdArchiveOptions opts = rawOptions == null
                ? ColdArchiveOptions.builder().build() : rawOptions;
        final String tenantId = store.resolveTenantId();
        final String harnessId = store.getHarnessId();
        final HarnessSqlDialect dialect = store.getDialect();
        final long now = HarnessSupport.now();
        final long cutoffMs = ColdArchiveSupport.resolveCutoffEpochMs(opts, now);
        final HarnessActor actor = HarnessSupport.normalizeActor(opts.getActor(), defaultActor);
        final String actorKey = HarnessSupport.actorKey(actor, defaultActor);
        final String scopeFilter = HarnessSupport.normalizeScope(opts.getScopeKey());

        String explicitManifest = HarnessSupport.trimToNull(opts.getManifestSha256());
        if (explicitManifest != null) {
            if (!opts.isPurge()) {
                throw new HarnessValidationException("manifestSha256 option requires purge=true");
            }
            if (opts.isDryRun()) {
                ArchiveBundleCodec.VerifiedArchive verified = ArchiveBundleCodec.loadAndVerify(
                        blobStore, tenantId, harnessId, explicitManifest);
                return ColdArchiveResult.builder()
                        .tenantId(tenantId)
                        .harnessId(harnessId)
                        .dryRun(true)
                        .purged(false)
                        .archivedBeforeEpochMs(verified.manifest.getArchivedBeforeEpochMs())
                        .manifestSha256(verified.manifestSha256)
                        .bundleSha256(verified.manifest.getBundleSha256())
                        .bundleStorageKey(verified.manifest.getBundleStorageKey())
                        .bundleSizeBytes(verified.manifest.getBundleSizeBytes())
                        .entities(verified.manifest.getEntities())
                        .executedAtEpochMs(now)
                        .build();
            }
            return purge(explicitManifest, actor);
        }

        final List<String> explicitEntityIds = opts.getEntityIds() == null
                ? Collections.<String>emptyList() : opts.getEntityIds();
        final boolean hasExplicitCutoff = opts.getArchivedBeforeEpochMs() != null || opts.getOlderThanMs() != null;
        final boolean willPurge = opts.isPurge() && !opts.isDryRun();
        final ColdArchiveSupport.ArchiveSnapshot snapshot = TenantContext.executeInTransaction(
                store.getDataSource(), dialect, tenantId, true,
                "failed to scan cold-archive candidates",
                new TenantContext.TenantConnectionAction<ColdArchiveSupport.ArchiveSnapshot>() {
                    @Override
                    public ColdArchiveSupport.ArchiveSnapshot run(Connection connection, String activeTenant)
                            throws SQLException {
                        return ColdArchiveSupport.collectSnapshot(connection, activeTenant, harnessId,
                                cutoffMs, hasExplicitCutoff, scopeFilter, explicitEntityIds, willPurge);
                    }
                });

        ColdArchiveResult.ColdArchiveResultBuilder resultBuilder = ColdArchiveResult.builder()
                .tenantId(tenantId)
                .harnessId(harnessId)
                .dryRun(opts.isDryRun())
                .purged(false)
                .archivedBeforeEpochMs(cutoffMs)
                .archivedEntities(snapshot.entities.size())
                .archivedEvents(snapshot.events.size())
                .archivedRelations(snapshot.relations.size())
                .entities(snapshot.entityRefs)
                .executedAtEpochMs(now);

        String createdManifestSha = null;
        if (!snapshot.entities.isEmpty()) {
            byte[] jsonlBytes = ArchiveBundleCodec.encodeJsonl(
                    snapshot.entities, snapshot.events, snapshot.relations);
            String bundleSha = HarnessBlobKeys.sha256Hex(jsonlBytes);
            String bundleStorageKey = HarnessBlobKeys.storageKey(tenantId, harnessId, bundleSha);

            String manifestId = "arch_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            List<Long> eventSeqs = new ArrayList<Long>(snapshot.events.size());
            for (HarnessEventRecord evt : snapshot.events) {
                eventSeqs.add(Long.valueOf(evt.getSeq()));
            }
            List<String> relationIds = new ArrayList<String>(snapshot.relations.size());
            for (RelationRecord rel : snapshot.relations) {
                relationIds.add(rel.getRelationId());
            }

            ArchiveManifest manifest = ArchiveManifest.builder()
                    .schemaVersion(ArchiveManifest.SCHEMA_VERSION)
                    .manifestId(manifestId)
                    .tenantId(tenantId)
                    .harnessId(harnessId)
                    .createdAtEpochMs(now)
                    .archivedBeforeEpochMs(cutoffMs)
                    .createdBy(actorKey)
                    .bundleSha256(bundleSha)
                    .bundleStorageKey(bundleStorageKey)
                    .bundleSizeBytes(jsonlBytes.length)
                    .entityCount(snapshot.entities.size())
                    .eventCount(snapshot.events.size())
                    .relationCount(snapshot.relations.size())
                    .entities(snapshot.entityRefs)
                    .eventSeqs(eventSeqs)
                    .relationIds(relationIds)
                    .build();
            byte[] manifestBytes = HarnessJson.toJson(manifest).getBytes(StandardCharsets.UTF_8);
            String expectedManifestSha = HarnessBlobKeys.sha256Hex(manifestBytes);

            resultBuilder.manifestSha256(expectedManifestSha)
                    .manifestStorageKey(HarnessBlobKeys.storageKey(tenantId, harnessId, expectedManifestSha))
                    .bundleSha256(bundleSha)
                    .bundleStorageKey(bundleStorageKey)
                    .bundleSizeBytes(jsonlBytes.length);

            if (!opts.isDryRun()) {
                final HarnessBlobRecord bundleBlob = blobStore.put(
                        tenantId, harnessId, jsonlBytes, "application/x-ndjson",
                        "ARCHIVE_BUNDLE", manifestId, actorKey,
                        HarnessSupport.mapOf("manifestId", manifestId, "entityCount", snapshot.entities.size()));
                if (!bundleSha.equals(bundleBlob.getSha256())) {
                    throw new HarnessConflictException(ERROR_ARCHIVE_INTEGRITY_FAILED,
                            "BlobStore returned unexpected bundle SHA-256");
                }
                final HarnessBlobRecord manifestBlob = blobStore.put(
                        tenantId, harnessId, manifestBytes, "application/json",
                        "ARCHIVE_MANIFEST", manifestId, actorKey,
                        HarnessSupport.mapOf("manifestId", manifestId, "bundleSha256", bundleSha));
                createdManifestSha = manifestBlob.getSha256();
                if (!expectedManifestSha.equals(createdManifestSha)) {
                    throw new HarnessConflictException(ERROR_ARCHIVE_INTEGRITY_FAILED,
                            "BlobStore returned unexpected manifest SHA-256");
                }
                persistSoftArchiveIndex(tenantId, harnessId, dialect, snapshot,
                        bundleBlob, manifestBlob, createdManifestSha, bundleSha, cutoffMs, now);
            }
        }

        ColdArchiveResult phase1Result = resultBuilder.build();
        if (!opts.isPurge() || opts.isDryRun()) {
            return phase1Result;
        }

        Set<String> manifestsToPurge = new LinkedHashSet<String>();
        if (createdManifestSha != null) {
            manifestsToPurge.add(createdManifestSha);
        }
        manifestsToPurge.addAll(snapshot.alreadyArchivedManifests);
        if (manifestsToPurge.isEmpty()) {
            return phase1Result;
        }

        int totalPurgedEntities = 0;
        int totalPurgedEvents = 0;
        int totalPurgedRelations = 0;
        List<String> purgedManifests = new ArrayList<String>();
        String lastManifestSha = phase1Result.getManifestSha256();
        String lastBundleSha = phase1Result.getBundleSha256();
        for (String manifestSha : manifestsToPurge) {
            ColdArchiveResult purged = purge(manifestSha, actor);
            totalPurgedEntities += purged.getPurgedEntities();
            totalPurgedEvents += purged.getPurgedEvents();
            totalPurgedRelations += purged.getPurgedRelations();
            purgedManifests.add(manifestSha);
            if (lastManifestSha == null) {
                lastManifestSha = purged.getManifestSha256();
                lastBundleSha = purged.getBundleSha256();
            }
        }
        return phase1Result.toBuilder()
                .purged(true)
                .manifestSha256(lastManifestSha)
                .bundleSha256(lastBundleSha)
                .purgedEntities(totalPurgedEntities)
                .purgedEvents(totalPurgedEvents)
                .purgedRelations(totalPurgedRelations)
                .purgedManifestSha256s(purgedManifests)
                .build();
    }

    /**
     * Phase 2 physical purge for a specific soft-archived manifest.
     * Strictly verifies manifest &amp; bundle existence and SHA-256 digests in {@link HarnessBlobStore}
     * before physically deleting any database rows.
     */
    public ColdArchiveResult purge(String manifestSha256, HarnessActor actor) {
        final String tenantId = store.resolveTenantId();
        final String harnessId = store.getHarnessId();
        final HarnessSqlDialect dialect = store.getDialect();
        final long now = HarnessSupport.now();

        final ArchiveBundleCodec.VerifiedArchive verified = ArchiveBundleCodec.loadAndVerify(
                blobStore, tenantId, harnessId, manifestSha256);

        final int[] counts = TenantContext.executeInTransaction(
                store.getDataSource(), dialect, tenantId, false,
                "failed to execute Phase 2 verified physical purge",
                new TenantContext.TenantConnectionAction<int[]>() {
                    @Override
                    public int[] run(Connection connection, String activeTenant) throws SQLException {
                        JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.lockHeadRow(
                                connection, dialect, activeTenant, harnessId);
                        List<ArchiveIndexRecord> indexRows = JdbcHarnessWatermarkStore.listArchiveIndexByManifest(
                                connection, activeTenant, harnessId, verified.manifestSha256);
                        if (indexRows.isEmpty()) {
                            throw new HarnessConflictException(ERROR_ARCHIVE_NOT_SOFT_ARCHIVED,
                                    "manifest is not registered in archive index as ARCHIVED: "
                                            + verified.manifestSha256);
                        }
                        Map<String, ArchiveIndexRecord> byKey = new LinkedHashMap<String, ArchiveIndexRecord>();
                        for (ArchiveIndexRecord row : indexRows) {
                            byKey.put(row.getEntityType() + ":" + row.getEntityId(), row);
                        }

                        for (ArchiveManifest.ArchivedEntityRef ref : verified.manifest.getEntities()) {
                            String key = ref.getEntityType() + ":" + ref.getEntityId();
                            ArchiveIndexRecord idx = byKey.get(key);
                            if (idx == null || idx.getArchiveState() != ArchiveState.ARCHIVED) {
                                throw new HarnessConflictException(ERROR_ARCHIVE_NOT_SOFT_ARCHIVED,
                                        "entity is not in ARCHIVED state for purge: " + key);
                            }
                            if (!verified.manifest.getBundleSha256().equals(idx.getBundleSha256())) {
                                throw new HarnessConflictException(ERROR_ARCHIVE_INTEGRITY_FAILED,
                                        "archive index bundle SHA-256 disagrees with manifest for " + key);
                            }
                            HarnessEntityRecord live = JdbcHarnessTableOps.getEntity(
                                    connection, activeTenant, harnessId,
                                    ref.getEntityType(), ref.getEntityId(), false);
                            if (live != null && !ColdArchiveSupport.isTerminalStatus(
                                    live.getEntityType(), live.getStatus())) {
                                throw new HarnessConflictException(ERROR_ARCHIVE_ACTIVE_ENTITY_DENIED,
                                        "refusing to purge active entity " + key + " (status=" + live.getStatus() + ")");
                            }
                        }

                        int deletedEntities = 0;
                        int deletedEvents = 0;
                        int deletedRelations = 0;

                        for (ArchiveManifest.ArchivedEntityRef ref : verified.manifest.getEntities()) {
                            if (JdbcHarnessTableOps.entityExists(connection, activeTenant, harnessId,
                                    ref.getEntityType(), ref.getEntityId())) {
                                JdbcHarnessTableOps.deleteEntity(connection, activeTenant, harnessId,
                                        ref.getEntityType(), ref.getEntityId());
                                deletedEntities++;
                            }
                            JdbcHarnessWatermarkStore.markPurged(connection, activeTenant, harnessId,
                                    ref.getEntityType(), ref.getEntityId(), verified.manifestSha256, now);
                        }
                        if (verified.manifest.getEventSeqs() != null) {
                            for (Long seq : verified.manifest.getEventSeqs()) {
                                if (seq != null) {
                                    deletedEvents += ColdArchiveSupport.deleteEventBySeq(
                                            connection, activeTenant, harnessId, seq.longValue());
                                }
                            }
                        }
                        if (verified.manifest.getRelationIds() != null) {
                            for (String relId : verified.manifest.getRelationIds()) {
                                if (relId != null && JdbcHarnessTableOps.getRelation(
                                        connection, activeTenant, harnessId, relId) != null) {
                                    JdbcHarnessTableOps.deleteRelation(connection, activeTenant, harnessId, relId);
                                    deletedRelations++;
                                }
                            }
                        }
                        if (deletedEntities > 0 || deletedEvents > 0 || deletedRelations > 0) {
                            JdbcHarnessTableOps.updateHeadCounters(connection, activeTenant, harnessId,
                                    head.stateVersion + 1L, head.headSeq, now);
                        }
                        return new int[]{deletedEntities, deletedEvents, deletedRelations};
                    }
                });

        return ColdArchiveResult.builder()
                .tenantId(tenantId)
                .harnessId(harnessId)
                .dryRun(false)
                .purged(true)
                .archivedBeforeEpochMs(verified.manifest.getArchivedBeforeEpochMs())
                .manifestSha256(verified.manifestSha256)
                .manifestStorageKey(HarnessBlobKeys.storageKey(tenantId, harnessId, verified.manifestSha256))
                .bundleSha256(verified.manifest.getBundleSha256())
                .bundleStorageKey(verified.manifest.getBundleStorageKey())
                .bundleSizeBytes(verified.manifest.getBundleSizeBytes())
                .purgedEntities(counts[0])
                .purgedEvents(counts[1])
                .purgedRelations(counts[2])
                .purgedManifestSha256s(Collections.singletonList(verified.manifestSha256))
                .entities(verified.manifest.getEntities())
                .executedAtEpochMs(now)
                .build();
    }

    /** Idempotently restores archived entities, events, and relations by manifest SHA-256. */
    public ArchiveRestoreResult restore(String manifestSha256) {
        return restore(manifestSha256, defaultActor);
    }

    /** Idempotently restores archived entities, events, and relations by manifest SHA-256. */
    public ArchiveRestoreResult restore(String manifestSha256, HarnessActor actor) {
        final String tenantId = store.resolveTenantId();
        final String harnessId = store.getHarnessId();
        final HarnessSqlDialect dialect = store.getDialect();
        final long now = HarnessSupport.now();

        final ArchiveBundleCodec.VerifiedArchive verified = ArchiveBundleCodec.loadAndVerify(
                blobStore, tenantId, harnessId, manifestSha256);

        return TenantContext.executeInTransaction(store.getDataSource(), dialect, tenantId, false,
                "failed to restore archive manifest " + verified.manifestSha256,
                new TenantContext.TenantConnectionAction<ArchiveRestoreResult>() {
                    @Override
                    public ArchiveRestoreResult run(Connection connection, String activeTenant) throws SQLException {
                        JdbcHarnessTableOps.HeadRow head = JdbcHarnessTableOps.lockHeadRow(
                                connection, dialect, activeTenant, harnessId);
                        int restoredEntities = 0;
                        int restoredEvents = 0;
                        int restoredRelations = 0;
                        long maxSeq = head.headSeq;

                        for (HarnessEntityRecord entity : verified.bundle.entities) {
                            boolean existed = JdbcHarnessTableOps.entityExists(
                                    connection, activeTenant, harnessId,
                                    entity.getEntityType(), entity.getEntityId());
                            HarnessEntityRecord normalized = entity.toBuilder()
                                    .tenantId(activeTenant)
                                    .harnessId(harnessId)
                                    .build();
                            JdbcHarnessTableOps.upsertEntity(connection, dialect, activeTenant, harnessId, normalized);
                            if (!existed) {
                                restoredEntities++;
                            }
                        }

                        for (HarnessEventRecord event : verified.bundle.events) {
                            HarnessEventRecord normalized = event.toBuilder()
                                    .harnessId(harnessId)
                                    .build();
                            if (JdbcHarnessTableOps.insertEventIfAbsent(
                                    connection, dialect, activeTenant, harnessId, normalized)) {
                                restoredEvents++;
                            }
                            if (normalized.getSeq() > maxSeq) {
                                maxSeq = normalized.getSeq();
                            }
                        }

                        for (RelationRecord relation : verified.bundle.relations) {
                            boolean existed = JdbcHarnessTableOps.getRelation(
                                    connection, activeTenant, harnessId, relation.getRelationId()) != null;
                            JdbcHarnessTableOps.upsertRelation(connection, dialect, activeTenant, harnessId, relation);
                            if (!existed) {
                                restoredRelations++;
                            }
                        }

                        int unarchived = JdbcHarnessWatermarkStore.deleteArchiveIndexByManifest(
                                connection, activeTenant, harnessId, verified.manifestSha256);
                        for (HarnessEntityRecord entity : verified.bundle.entities) {
                            unarchived += JdbcHarnessWatermarkStore.deleteArchiveIndexEntity(
                                    connection, activeTenant, harnessId,
                                    entity.getEntityType(), entity.getEntityId());
                        }

                        boolean changed = restoredEntities > 0 || restoredEvents > 0
                                || restoredRelations > 0 || unarchived > 0;
                        if (changed) {
                            JdbcHarnessTableOps.updateHeadCounters(connection, activeTenant, harnessId,
                                    head.stateVersion + 1L, maxSeq, now);
                        }

                        return ArchiveRestoreResult.builder()
                                .tenantId(activeTenant)
                                .harnessId(harnessId)
                                .manifestSha256(verified.manifestSha256)
                                .bundleSha256(verified.manifest.getBundleSha256())
                                .restoredEntities(restoredEntities)
                                .restoredEvents(restoredEvents)
                                .restoredRelations(restoredRelations)
                                .unarchivedIndexRows(unarchived)
                                .alreadyRestored(!changed)
                                .restoredAtEpochMs(now)
                                .build();
                    }
                });
    }

    private void persistSoftArchiveIndex(String tenantId,
                                         final String harnessId,
                                         final HarnessSqlDialect dialect,
                                         final ColdArchiveSupport.ArchiveSnapshot snapshot,
                                         final HarnessBlobRecord bundleBlob,
                                         final HarnessBlobRecord manifestBlob,
                                         final String manifestSha,
                                         final String bundleSha,
                                         final long cutoffMs,
                                         final long now) {
        TenantContext.executeInTransaction(store.getDataSource(), dialect, tenantId, false,
                "failed to persist Phase 1 soft-archive index",
                new TenantContext.TenantConnectionAction<Void>() {
                    @Override
                    public Void run(Connection connection, String activeTenant) throws SQLException {
                        JdbcHarnessTableOps.lockHeadRow(connection, dialect, activeTenant, harnessId);
                        for (ArchiveManifest.ArchivedEntityRef ref : snapshot.entityRefs) {
                            HarnessEntityRecord live = JdbcHarnessTableOps.getEntity(
                                    connection, activeTenant, harnessId,
                                    ref.getEntityType(), ref.getEntityId(), false);
                            if (live != null && !ColdArchiveSupport.isTerminalStatus(
                                    live.getEntityType(), live.getStatus())) {
                                throw new HarnessConflictException(ERROR_ARCHIVE_ACTIVE_ENTITY_DENIED,
                                        "refusing to archive active entity "
                                                + live.getEntityType() + ":" + live.getEntityId()
                                                + " (status=" + live.getStatus() + ")");
                            }
                        }
                        JdbcHarnessTableOps.upsertBlob(connection, dialect, activeTenant, harnessId, bundleBlob);
                        JdbcHarnessTableOps.upsertBlob(connection, dialect, activeTenant, harnessId, manifestBlob);
                        for (ArchiveManifest.ArchivedEntityRef ref : snapshot.entityRefs) {
                            ArchiveIndexRecord indexRow = ArchiveIndexRecord.builder()
                                    .tenantId(activeTenant)
                                    .harnessId(harnessId)
                                    .entityType(ref.getEntityType())
                                    .entityId(ref.getEntityId())
                                    .archiveState(ArchiveState.ARCHIVED)
                                    .manifestSha256(manifestSha)
                                    .bundleSha256(bundleSha)
                                    .archivedAtEpochMs(now)
                                    .purgedAtEpochMs(null)
                                    .build();
                            JdbcHarnessWatermarkStore.upsertArchiveIndex(connection, dialect, indexRow);
                        }
                        WatermarkRecord existingWm = JdbcHarnessWatermarkStore.getWatermark(
                                connection, activeTenant, harnessId,
                                JdbcHarnessWatermarkStore.PIPELINE_COLD_ARCHIVE);
                        long prevCutoff = existingWm == null ? 0L : existingWm.getLastArchivedBeforeMs();
                        WatermarkRecord updatedWm = WatermarkRecord.builder()
                                .tenantId(activeTenant)
                                .harnessId(harnessId)
                                .pipelineName(JdbcHarnessWatermarkStore.PIPELINE_COLD_ARCHIVE)
                                .lastEventSeq(existingWm == null ? 0L : existingWm.getLastEventSeq())
                                .lastArchivedBeforeMs(Math.max(prevCutoff, cutoffMs))
                                .lastRunAtEpochMs(now)
                                .metadataJson(HarnessJson.toJson(HarnessSupport.mapOf(
                                        "lastManifestSha256", manifestSha,
                                        "archivedEntities", snapshot.entities.size())))
                                .build();
                        JdbcHarnessWatermarkStore.upsertWatermark(connection, dialect, updatedWm);
                        return null;
                    }
                });
    }
}
