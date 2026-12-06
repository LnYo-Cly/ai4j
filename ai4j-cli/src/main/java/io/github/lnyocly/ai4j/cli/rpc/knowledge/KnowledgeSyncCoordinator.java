package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.service.IEmbeddingService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Coordinates Linked Folder dirty-check, incremental synchronization, background autoSync,
 * and atomic shadow reindexing.
 */
final class KnowledgeSyncCoordinator {

    private final KnowledgeStorageContext storage;
    private final KnowledgeDatasetRegistry registry;
    private final KnowledgeExecutionEngine engine;
    private volatile ScheduledExecutorService autoSyncScheduler;

    KnowledgeSyncCoordinator(KnowledgeStorageContext storage,
                             KnowledgeDatasetRegistry registry,
                             KnowledgeExecutionEngine engine) {
        this.storage = storage;
        this.registry = registry;
        this.engine = engine;
    }

    interface DocumentDeleter {
        boolean delete(String datasetId, String documentId) throws Exception;
    }

    KnowledgeDatasetModels.SyncStatus getSyncStatus(KnowledgeDatasetModels.DatasetRecord rec,
                                                    LinkedFolderScanner folderScanner) throws IOException {
        KnowledgeDatasetModels.SyncStatus status = new KnowledgeDatasetModels.SyncStatus();
        status.datasetId = rec.id;
        status.linkedFolderPath = rec.linkedFolderPath;
        status.autoSync = rec.autoSync;
        status.checkedAt = System.currentTimeMillis();
        if (isBlank(rec.linkedFolderPath)) {
            return status;
        }
        Path root = Paths.get(rec.linkedFolderPath);
        if (!Files.isDirectory(root)) {
            return status;
        }
        Map<String, KnowledgeDatasetModels.FileFingerprint> manifestSnapshot = snapshotFileManifest(rec);
        LinkedFolderScanner.ScanDiff diff = folderScanner.scanDiff(root, storage.getWorkspacePath(), manifestSnapshot);
        for (LinkedFolderScanner.ScannedFile f : diff.added) status.added.add(f.relativePath);
        for (LinkedFolderScanner.ScannedFile f : diff.modified) status.modified.add(f.relativePath);
        status.deleted.addAll(diff.deleted);
        status.addedCount = diff.added.size();
        status.modifiedCount = diff.modified.size();
        status.deletedCount = diff.deleted.size();
        status.unchangedCount = diff.unchanged.size();
        status.skippedCount = diff.skippedCount;
        status.dirtyCount = diff.dirtyCount();
        return status;
    }

    Map<String, Object> syncLinkedFolder(KnowledgeDatasetModels.DatasetRecord rec,
                                         LinkedFolderScanner folderScanner,
                                         IEmbeddingService emb,
                                         String embModel,
                                         DocumentDeleter deleter,
                                         Consumer<KnowledgeDatasetModels.ProgressEvent> progressSink) throws Exception {
        return syncLinkedFolder(rec, folderScanner, emb, embModel, deleter, progressSink, null);
    }

    Map<String, Object> syncLinkedFolder(KnowledgeDatasetModels.DatasetRecord rec,
                                         LinkedFolderScanner folderScanner,
                                         IEmbeddingService emb,
                                         String embModel,
                                         DocumentDeleter deleter,
                                         Consumer<KnowledgeDatasetModels.ProgressEvent> progressSink,
                                         AtomicBoolean cancelled) throws Exception {
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE || isBlank(rec.linkedFolderPath)) {
            throw new IllegalArgumentException("Dataset does not have a local linked folder: " + rec.id);
        }
        Path root = Paths.get(rec.linkedFolderPath);
        emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                rec.id, "sync", "scanning", 0, 1, rec.linkedFolderPath, "Scanning linked folder for changes"));
        if (cancelled != null && cancelled.get()) {
            emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                    rec.id, "sync", "cancelled", 0, 1, null, "Linked folder sync cancelled"));
            throw new IllegalStateException("Linked folder sync cancelled");
        }
        Map<String, KnowledgeDatasetModels.FileFingerprint> manifestSnapshot = snapshotFileManifest(rec);
        LinkedFolderScanner.ScanDiff diff = folderScanner.scanDiff(root, storage.getWorkspacePath(), manifestSnapshot);

        int totalWork = diff.added.size() + diff.modified.size() + diff.deleted.size();
        int done = 0;
        int indexedCount = 0;
        int deletedCount = 0;
        List<String> errors = new ArrayList<String>();
        KnowledgeStorageContext.ScopeStores stores = storage.storesFor(rec.scope);
        IncrementalIngestPlan ingestPlan = resolveIncrementalIngestPlan(stores, rec, emb, embModel);

        for (String delRel : diff.deleted) {
            if (cancelled != null && cancelled.get()) {
                persistPartialSyncAndThrowCancelled(rec, done, totalWork, progressSink);
            }
            KnowledgeDatasetModels.FileFingerprint old = manifestSnapshot.get(delRel);
            if (old != null && !isBlank(old.documentId)) {
                deleter.delete(rec.id, old.documentId);
                deletedCount++;
            }
            synchronized (registry.lock()) {
                rec.fileManifest.remove(delRel);
            }
            done++;
            emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                    rec.id, "sync", "indexing", done, Math.max(1, totalWork), delRel,
                    "Removed deleted file " + delRel));
        }

        List<LinkedFolderScanner.ScannedFile> toIndex = new ArrayList<LinkedFolderScanner.ScannedFile>(
                diff.added.size() + diff.modified.size());
        toIndex.addAll(diff.added);
        toIndex.addAll(diff.modified);

        for (LinkedFolderScanner.ScannedFile sf : toIndex) {
            if (cancelled != null && cancelled.get()) {
                persistPartialSyncAndThrowCancelled(rec, done, totalWork, progressSink);
            }
            try {
                String docId = documentIdForRelativePath(sf.relativePath);
                Path fileNameObj = sf.absolutePath.getFileName();
                String fileName = fileNameObj == null ? sf.relativePath : fileNameObj.toString();
                Map<String, Object> meta = new LinkedHashMap<String, Object>();
                meta.put("sourceKind", "linked_file");
                meta.put("relativePath", sf.relativePath);
                meta.put("sha256", sf.sha256);

                IngestionSource source = IngestionSource.builder()
                        .name(fileName).path(sf.absolutePath.toString()).file(sf.absolutePath.toFile()).metadata(meta).build();
                RagDocument doc = RagDocument.builder()
                        .documentId(docId).title(sf.relativePath).sourceName(fileName).sourcePath(sf.relativePath).metadata(meta).build();

                engine.ingestDocument(stores, rec.id, doc, source,
                        ingestPlan.profile, ingestPlan.embeddingService, ingestPlan.embeddingModel, true);
                synchronized (registry.lock()) {
                    rec.fileManifest.put(sf.relativePath,
                            new KnowledgeDatasetModels.FileFingerprint(sf.relativePath, docId, sf.mtimeMs, sf.sizeBytes, sf.sha256));
                    KnowledgeDatasetModels.SourceRecord sr = new KnowledgeDatasetModels.SourceRecord();
                    sr.documentId = docId;
                    sr.title = sf.relativePath;
                    sr.sourceName = fileName;
                    sr.sourceKind = "linked_file";
                    sr.relativePath = sf.relativePath;
                    sr.updatedAt = System.currentTimeMillis();
                    rec.sources.put(docId, sr);
                }
                indexedCount++;
            } catch (Exception ex) {
                errors.add(sf.relativePath + ": " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
            }
            done++;
            emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                    rec.id, "sync", "indexing", done, Math.max(1, totalWork), sf.relativePath,
                    "Synced " + sf.relativePath + " (" + done + "/" + Math.max(1, totalWork) + ")"));
        }

        synchronized (registry.lock()) {
            rec.obsidianVault = LinkedFolderScanner.isObsidianVault(root);
            rec.lastSyncedAt = System.currentTimeMillis();
            rec.updatedAt = rec.lastSyncedAt;
            if (!ingestPlan.preserveIndexedBaseline) {
                rec.indexedProfile = effectiveIndexedProfile(
                        ingestPlan.profile, ingestPlan.embeddingService, ingestPlan.embeddingModel);
                rec.reindexRequired = false;
            }
            registry.saveLocked(rec.scope);
        }
        emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                rec.id, "sync", "completed", Math.max(1, totalWork), Math.max(1, totalWork), null,
                "Incremental sync finished (indexed=" + indexedCount + ", deleted=" + deletedCount + ")"));

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", rec.id);
        out.put("obsidianVault", Boolean.valueOf(rec.obsidianVault));
        out.put("indexedCount", Integer.valueOf(indexedCount));
        out.put("deletedCount", Integer.valueOf(deletedCount));
        out.put("unchangedCount", Integer.valueOf(diff.unchanged.size()));
        out.put("skippedCount", Integer.valueOf(diff.skippedCount));
        out.put("errors", errors);
        out.put("syncedAt", Long.valueOf(rec.lastSyncedAt));
        return out;
    }

    Map<String, Object> reindexDatasetShadow(KnowledgeDatasetModels.DatasetRecord rec,
                                             IEmbeddingService emb,
                                             String embModel,
                                             Consumer<KnowledgeDatasetModels.ProgressEvent> progressSink,
                                             AtomicBoolean cancelled,
                                             KnowledgeExecutionEngine.ShadowFaultInjector faultInjector) throws Exception {
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            throw new IllegalArgumentException("Shadow reindex is only applicable to local datasets");
        }
        KnowledgeStorageContext.ScopeStores stores = storage.storesFor(rec.scope);
        List<KnowledgeExecutionEngine.ReindexInput> inputs = collectReindexInputs(rec, stores);
        KnowledgeExecutionEngine.ShadowRebuildOutcome outcome = engine.shadowRebuild(
                stores, rec.id, inputs, rec.profile, emb, embModel, progressSink, cancelled, faultInjector);

        synchronized (registry.lock()) {
            rec.indexedProfile = effectiveIndexedProfile(rec.profile, emb, embModel);
            rec.reindexRequired = false;
            rec.updatedAt = System.currentTimeMillis();
            registry.saveLocked(rec.scope);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", rec.id);
        out.put("documentCount", Integer.valueOf(outcome.documentCount));
        out.put("chunkCount", Integer.valueOf(outcome.chunkCount));
        out.put("hasVectors", Boolean.valueOf(outcome.hasVectors));
        out.put("reindexRequired", Boolean.FALSE);
        return out;
    }

    List<KnowledgeExecutionEngine.ReindexInput> collectReindexInputs(KnowledgeDatasetModels.DatasetRecord rec,
                                                                     KnowledgeStorageContext.ScopeStores stores)
            throws IOException {
        Map<String, KnowledgeDatasetModels.SourceRecord> sourcesSnapshot = snapshotSources(rec);
        List<KnowledgeExecutionEngine.ReindexInput> inputs = new ArrayList<KnowledgeExecutionEngine.ReindexInput>();
        for (LocalFileDocumentChunkStore.DocumentSummary summary : stores.chunkStore.listDocuments(rec.id)) {
            String docId = summary.getDocumentId();
            KnowledgeDatasetModels.SourceRecord sr = sourcesSnapshot.get(docId);
            if (sr != null && "linked_file".equals(sr.sourceKind)
                    && !isBlank(rec.linkedFolderPath) && !isBlank(sr.relativePath)) {
                Path file = Paths.get(rec.linkedFolderPath).resolve(sr.relativePath).normalize();
                if (Files.isRegularFile(file)) {
                    inputs.add(new KnowledgeExecutionEngine.ReindexInput(
                            RagDocument.builder().documentId(docId).title(sr.title).sourceName(sr.sourceName)
                                    .sourcePath(sr.relativePath).metadata(summary.getMetadata()).build(),
                            IngestionSource.builder().name(sr.sourceName).path(file.toString()).file(file.toFile()).build()));
                    continue;
                }
            }
            if (sr != null && !isBlank(sr.storedSourceFile)) {
                Path stored = Paths.get(sr.storedSourceFile);
                if (Files.isRegularFile(stored)) {
                    inputs.add(new KnowledgeExecutionEngine.ReindexInput(
                            RagDocument.builder().documentId(docId).title(sr.title).sourceName(sr.sourceName)
                                    .metadata(summary.getMetadata()).build(),
                            IngestionSource.builder().name(sr.sourceName).path(stored.toString()).file(stored.toFile()).build()));
                    continue;
                }
            }
            LocalFileDocumentChunkStore.StoredDocument fullDoc = stores.chunkStore.getDocument(rec.id, docId);
            if (fullDoc != null && fullDoc.getNormalizedContent() != null) {
                inputs.add(new KnowledgeExecutionEngine.ReindexInput(
                        RagDocument.builder().documentId(docId).title(fullDoc.getTitle())
                                .sourceName(fullDoc.getSourceName()).sourcePath(fullDoc.getSourcePath())
                                .metadata(fullDoc.getMetadata()).build(),
                        IngestionSource.builder().name(fullDoc.getSourceName()).content(fullDoc.getNormalizedContent()).build()));
            }
        }
        return inputs;
    }

    static IncrementalIngestPlan resolveIncrementalIngestPlan(KnowledgeStorageContext.ScopeStores stores,
                                                              KnowledgeDatasetModels.DatasetRecord rec,
                                                              IEmbeddingService configuredEmbeddingService,
                                                              String configuredEmbeddingModel) {
        boolean hasExistingDocs = hasExistingDocuments(stores, rec);
        boolean preserveBaseline = rec.reindexRequired && hasExistingDocs;
        if (!preserveBaseline) {
            return new IncrementalIngestPlan(rec.profile, configuredEmbeddingService, configuredEmbeddingModel, false);
        }
        RagPipelineProfile liveProfile = rec.indexedProfile != null ? rec.indexedProfile : rec.profile;
        String liveEmbModel = liveProfile == null ? null : trimToNull(liveProfile.getEmbeddingModel());
        String pendingEmbModel = rec.profile == null ? null : trimToNull(rec.profile.getEmbeddingModel());
        Integer liveDim = liveProfile == null ? null : liveProfile.getEmbeddingDimensions();
        Integer pendingDim = rec.profile == null ? null : rec.profile.getEmbeddingDimensions();
        String configuredTrimmed = trimToNull(configuredEmbeddingModel);
        boolean embeddingChanged = !Objects.equals(liveEmbModel, pendingEmbModel)
                || !Objects.equals(liveDim, pendingDim)
                || (configuredTrimmed != null && !Objects.equals(liveEmbModel, configuredTrimmed));
        if (liveEmbModel == null || embeddingChanged) {
            return new IncrementalIngestPlan(liveProfile, null, null, true);
        }
        return new IncrementalIngestPlan(liveProfile, configuredEmbeddingService, liveEmbModel, true);
    }

    private static boolean hasExistingDocuments(KnowledgeStorageContext.ScopeStores stores,
                                                KnowledgeDatasetModels.DatasetRecord rec) {
        if (rec.sources != null && !rec.sources.isEmpty()) {
            return true;
        }
        try {
            return stores != null && !stores.chunkStore.listDocuments(rec.id).isEmpty();
        } catch (IOException ignored) {
            return false;
        }
    }

    static RagPipelineProfile effectiveIndexedProfile(RagPipelineProfile profile,
                                                      IEmbeddingService emb,
                                                      String embModel) {
        RagPipelineProfile base = profile == null ? RagPipelineProfile.autoRouting() : profile;
        return base.toBuilder().embeddingModel(emb != null && !isBlank(embModel) ? embModel : null).build();
    }

    private static String trimToNull(String v) {
        return isBlank(v) ? null : v.trim();
    }

    static final class IncrementalIngestPlan {
        final RagPipelineProfile profile;
        final IEmbeddingService embeddingService;
        final String embeddingModel;
        final boolean preserveIndexedBaseline;

        IncrementalIngestPlan(RagPipelineProfile profile,
                              IEmbeddingService embeddingService,
                              String embeddingModel,
                              boolean preserveIndexedBaseline) {
            this.profile = profile;
            this.embeddingService = embeddingService;
            this.embeddingModel = embeddingModel;
            this.preserveIndexedBaseline = preserveIndexedBaseline;
        }
    }

    private static String documentIdForRelativePath(String relativePath) {
        return "file-" + DocumentParserService.sha256Hex(relativePath.getBytes(StandardCharsets.UTF_8)).substring(0, 12);
    }

    private static void emit(Consumer<KnowledgeDatasetModels.ProgressEvent> sink, KnowledgeDatasetModels.ProgressEvent ev) {
        if (sink != null && ev != null) sink.accept(ev);
    }

    private void persistPartialSyncAndThrowCancelled(KnowledgeDatasetModels.DatasetRecord rec,
                                                     int done,
                                                     int totalWork,
                                                     Consumer<KnowledgeDatasetModels.ProgressEvent> progressSink) {
        synchronized (registry.lock()) {
            rec.updatedAt = System.currentTimeMillis();
            registry.saveLocked(rec.scope);
            registry.invalidateDirtyCache(rec.id);
        }
        emit(progressSink, KnowledgeDatasetModels.ProgressEvent.of(
                rec.id, "sync", "cancelled", done, Math.max(1, totalWork), null,
                "Linked folder sync cancelled after " + done + "/" + Math.max(1, totalWork)));
        throw new IllegalStateException("Linked folder sync cancelled");
    }

    void startAutoSyncSchedulerIfNeeded(final KnowledgeBaseService service, final AtomicBoolean closed) {
        for (KnowledgeDatasetModels.DatasetRecord rec : registry.snapshotAll()) {
            if (rec != null
                    && rec.autoSync
                    && !isBlank(rec.linkedFolderPath)
                    && rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
                ensureAutoSyncScheduler(service, closed);
                return;
            }
        }
    }

    synchronized void ensureAutoSyncScheduler(final KnowledgeBaseService service, final AtomicBoolean closed) {
        if ((closed != null && closed.get()) || autoSyncScheduler != null) {
            return;
        }
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ai4j-kb-autosync");
                t.setDaemon(true);
                return t;
            }
        });
        scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                if (closed != null && closed.get()) {
                    return;
                }
                for (KnowledgeDatasetModels.DatasetRecord rec : registry.snapshotAll()) {
                    if (rec.autoSync && !isBlank(rec.linkedFolderPath)
                            && rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
                        try {
                            if (service.getSyncStatus(rec.id).dirtyCount > 0) {
                                service.syncLinkedFolder(rec.id, null);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }, 30L, 30L, TimeUnit.SECONDS);
        autoSyncScheduler = scheduler;
    }

    boolean isAutoSyncSchedulerActive() {
        ScheduledExecutorService sched = this.autoSyncScheduler;
        return sched != null && !sched.isShutdown();
    }

    void shutdownAutoSyncScheduler() {
        ScheduledExecutorService sched = this.autoSyncScheduler;
        if (sched != null) {
            sched.shutdownNow();
        }
    }

    private Map<String, KnowledgeDatasetModels.FileFingerprint> snapshotFileManifest(
            KnowledgeDatasetModels.DatasetRecord rec) {
        synchronized (registry.lock()) {
            return rec == null || rec.fileManifest == null
                    ? new LinkedHashMap<String, KnowledgeDatasetModels.FileFingerprint>()
                    : new LinkedHashMap<String, KnowledgeDatasetModels.FileFingerprint>(rec.fileManifest);
        }
    }

    private Map<String, KnowledgeDatasetModels.SourceRecord> snapshotSources(
            KnowledgeDatasetModels.DatasetRecord rec) {
        synchronized (registry.lock()) {
            return rec == null || rec.sources == null
                    ? new LinkedHashMap<String, KnowledgeDatasetModels.SourceRecord>()
                    : new LinkedHashMap<String, KnowledgeDatasetModels.SourceRecord>(rec.sources);
        }
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}
