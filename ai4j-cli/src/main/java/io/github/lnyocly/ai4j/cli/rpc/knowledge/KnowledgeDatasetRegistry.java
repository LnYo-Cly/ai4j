package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe dataset metadata registry managing the daemon-shared {@code personal/registry.json}
 * partition, per-workspace {@code workspaces/<repoHash>/registry.json}, and optional
 * {@code <workspace>/.ai4j/knowledge.json} synchronization, plus {@link RagPipelineProfile} merge
 * and {@link KnowledgeDatasetModels.DatasetView} projection helpers.
 */
final class KnowledgeDatasetRegistry {

    static final long DEFAULT_DIRTY_CACHE_TTL_MS = 5_000L;

    private final KnowledgeStorageContext storage;
    private final SharedPersonalKnowledgeContext sharedPersonal;
    private final Object lock;
    private final Map<String, KnowledgeDatasetModels.DatasetRecord> workspaceDatasets =
            new LinkedHashMap<String, KnowledgeDatasetModels.DatasetRecord>();
    private final ConcurrentHashMap<String, CachedDirtyCount> dirtyCountCache =
            new ConcurrentHashMap<String, CachedDirtyCount>();
    private volatile long dirtyCacheTtlMs = DEFAULT_DIRTY_CACHE_TTL_MS;

    KnowledgeDatasetRegistry(KnowledgeStorageContext storage) {
        this.storage = storage;
        this.sharedPersonal = storage.getSharedPersonal();
        this.lock = this.sharedPersonal.registryLock();
        reloadWorkspacePartition();
    }

    Object lock() {
        return lock;
    }

    void reload() {
        synchronized (lock) {
            sharedPersonal.reloadPersonalRegistry();
            reloadWorkspacePartitionLocked();
        }
    }

    private void reloadWorkspacePartition() {
        synchronized (lock) {
            reloadWorkspacePartitionLocked();
        }
    }

    private void reloadWorkspacePartitionLocked() {
        workspaceDatasets.clear();
        SharedPersonalKnowledgeContext.loadRegistryFileInto(
                storage.getWorkspaceStores().registryFile, workspaceDatasets);
        mergeWorkspaceManifestLocked();
    }

    List<KnowledgeDatasetModels.DatasetRecord> snapshotAll() {
        synchronized (lock) {
            Map<String, KnowledgeDatasetModels.DatasetRecord> combined =
                    new LinkedHashMap<String, KnowledgeDatasetModels.DatasetRecord>(sharedPersonal.personalDatasetsLocked());
            combined.putAll(workspaceDatasets);
            return new ArrayList<KnowledgeDatasetModels.DatasetRecord>(combined.values());
        }
    }

    KnowledgeDatasetModels.DatasetRecord find(String datasetId) {
        synchronized (lock) {
            return findLocked(datasetId);
        }
    }

    private KnowledgeDatasetModels.DatasetRecord findLocked(String datasetId) {
        String id = trimToNull(datasetId);
        if (id == null) {
            return null;
        }
        KnowledgeDatasetModels.DatasetRecord ws = workspaceDatasets.get(id);
        if (ws != null) {
            return ws;
        }
        return sharedPersonal.personalDatasetsLocked().get(id);
    }

    KnowledgeDatasetModels.DatasetRecord require(String datasetId) {
        synchronized (lock) {
            return requireLocked(datasetId);
        }
    }

    KnowledgeDatasetModels.DatasetRecord requireLocked(String datasetId) {
        String id = trimToNull(datasetId);
        if (id == null) {
            throw new IllegalArgumentException("datasetId is required");
        }
        KnowledgeDatasetModels.DatasetRecord rec = findLocked(id);
        if (rec == null) {
            throw new IllegalArgumentException("Knowledge dataset not found: " + id);
        }
        return rec;
    }

    void putAndPersist(KnowledgeDatasetModels.DatasetRecord rec) throws IOException {
        SharedPersonalKnowledgeContext.validateDatasetId(rec.id);
        synchronized (lock) {
            if (findLocked(rec.id) != null) {
                throw new IllegalArgumentException("Dataset already exists: " + rec.id);
            }
            if (rec.scope == KnowledgeDatasetModels.DatasetScope.PERSONAL) {
                sharedPersonal.personalDatasetsLocked().put(rec.id, rec);
            } else {
                workspaceDatasets.put(rec.id, rec);
            }
            saveLocked(rec.scope);
            invalidateDirtyCache(rec.id);
            if (rec.persistToManifest) {
                syncWorkspaceManifestLocked();
            }
        }
    }

    KnowledgeDatasetModels.DatasetRecord removeAndPersist(String datasetId) throws IOException {
        synchronized (lock) {
            String id = trimToNull(datasetId);
            if (id == null) {
                return null;
            }
            KnowledgeDatasetModels.DatasetRecord removed = workspaceDatasets.remove(id);
            if (removed == null) {
                removed = sharedPersonal.personalDatasetsLocked().remove(id);
            }
            if (removed == null) {
                return null;
            }
            saveLocked(removed.scope);
            invalidateDirtyCache(removed.id);
            if (removed.persistToManifest) {
                syncWorkspaceManifestLocked();
            }
            return removed;
        }
    }

    List<KnowledgeDatasetModels.DatasetRecord> resolveTargets(List<String> datasetIds) {
        synchronized (lock) {
            if (datasetIds == null || datasetIds.isEmpty()) {
                return snapshotAll();
            }
            List<KnowledgeDatasetModels.DatasetRecord> out = new ArrayList<KnowledgeDatasetModels.DatasetRecord>();
            for (String id : datasetIds) {
                KnowledgeDatasetModels.DatasetRecord rec = findLocked(id);
                if (rec != null) {
                    out.add(rec);
                }
            }
            return out;
        }
    }

    void saveLocked() {
        saveLocked(KnowledgeDatasetModels.DatasetScope.PERSONAL);
        saveLocked(KnowledgeDatasetModels.DatasetScope.WORKSPACE);
    }

    void saveLocked(KnowledgeDatasetModels.DatasetScope mutatedScope) {
        if (mutatedScope == KnowledgeDatasetModels.DatasetScope.PERSONAL) {
            sharedPersonal.savePersonalRegistryLocked();
        } else {
            SharedPersonalKnowledgeContext.writeRegistryAtomicallyQuietly(
                    storage.getWorkspaceStores().registryFile, workspaceDatasets);
        }
    }

    void syncWorkspaceManifestLocked() throws IOException {
        WorkspaceKnowledgeManifest.ManifestDocument manifestDoc = new WorkspaceKnowledgeManifest.ManifestDocument();
        for (KnowledgeDatasetModels.DatasetRecord rec : snapshotAll()) {
            if (rec.persistToManifest) {
                manifestDoc.datasets.add(
                        WorkspaceKnowledgeManifest.fromDatasetRecord(rec, storage.getWorkspacePath()));
            }
        }
        if (!manifestDoc.datasets.isEmpty() || storage.getWorkspaceManifest().exists()) {
            storage.getWorkspaceManifest().save(manifestDoc);
        }
    }

    void onEmbeddingConfigChanged(String nextModel, Integer nextDim) {
        synchronized (lock) {
            boolean personalDirty = applyEmbeddingChangeLocked(
                    sharedPersonal.personalDatasetsLocked().values(), nextModel, nextDim);
            boolean workspaceDirty = applyEmbeddingChangeLocked(
                    workspaceDatasets.values(), nextModel, nextDim);
            if (personalDirty) {
                saveLocked(KnowledgeDatasetModels.DatasetScope.PERSONAL);
            }
            if (workspaceDirty) {
                saveLocked(KnowledgeDatasetModels.DatasetScope.WORKSPACE);
            }
        }
    }

    private boolean applyEmbeddingChangeLocked(Iterable<KnowledgeDatasetModels.DatasetRecord> records,
                                               String nextModel,
                                               Integer nextDim) {
        boolean dirty = false;
        for (KnowledgeDatasetModels.DatasetRecord rec : records) {
            if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                continue;
            }
            if (rec.profile != null) {
                rec.profile = rec.profile.toBuilder()
                        .embeddingModel(isBlank(nextModel) ? null : nextModel)
                        .embeddingDimensions(nextDim)
                        .build();
            }
            if (rec.indexedProfile != null && rec.indexedProfile.requiresReindex(rec.profile)) {
                if (!rec.reindexRequired) {
                    rec.reindexRequired = true;
                    dirty = true;
                }
            }
        }
        return dirty;
    }

    KnowledgeDatasetModels.DatasetView buildView(KnowledgeDatasetModels.DatasetRecord rec,
                                                 boolean checkDirty,
                                                 boolean embeddingConfigured,
                                                 LinkedFolderScanner folderScanner) {
        return buildView(rec, checkDirty, embeddingConfigured, folderScanner, null);
    }

    KnowledgeDatasetModels.DatasetView buildView(KnowledgeDatasetModels.DatasetRecord rec,
                                                 boolean checkDirty,
                                                 boolean embeddingConfigured,
                                                 LinkedFolderScanner folderScanner,
                                                 KnowledgeWikiService wikiService) {
        KnowledgeDatasetModels.DatasetView v = new KnowledgeDatasetModels.DatasetView();
        v.id = rec.id;
        v.name = rec.name;
        v.description = rec.description;
        v.scope = rec.scope;
        v.sourceType = rec.sourceType;
        v.profile = rec.profile;
        v.indexedProfile = rec.indexedProfile;
        v.linkedFolderPath = rec.linkedFolderPath;
        v.manifestRelativePath = rec.manifestRelativePath;
        v.persistToManifest = rec.persistToManifest;
        v.autoSync = rec.autoSync;
        v.readOnly = rec.readOnly;
        v.reindexRequired = rec.reindexRequired;
        v.obsidianVault = rec.obsidianVault
                || (!isBlank(rec.linkedFolderPath) && LinkedFolderScanner.isObsidianVault(Paths.get(rec.linkedFolderPath)));
        v.wikiMirrorDir = rec.wikiMirrorDir;
        v.autoCompileWikiOnSync = rec.autoCompileWikiOnSync;
        v.autoMountWorkspace = rec.autoMountWorkspace;
        v.remote = rec.remote == null ? null : rec.remote.copy();
        v.hasLocalCredential = storage.getCredentialsStore().hasToken(rec.scope, storage.getRepoHash(), rec.id);
        v.createdAt = rec.createdAt;
        v.updatedAt = rec.updatedAt;
        v.lastSyncedAt = rec.lastSyncedAt;

        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            v.effectiveRetrievalMode = "REMOTE";
            v.recommendedStrategy = "HYBRID_OR_BM25";
            return v;
        }
        KnowledgeStorageContext.ScopeStores stores = storage.storesFor(rec.scope);
        try {
            List<LocalFileDocumentChunkStore.DocumentSummary> docs = stores.chunkStore.listDocuments(rec.id);
            v.documentCount = docs.size();
            int chunks = 0;
            for (LocalFileDocumentChunkStore.DocumentSummary ds : docs) {
                chunks += ds.getChunkCount();
            }
            v.chunkCount = chunks;
            v.vectorCount = stores.vectorStore.size(rec.id);
            v.vectorDimension = stores.vectorStore.getDimension(rec.id);
        } catch (IOException ignored) {
        }
        boolean embReady = embeddingConfigured && v.vectorCount > 0;
        v.effectiveRetrievalMode = embReady && rec.profile != null
                ? rec.profile.effectiveRetrievalMode().name()
                : RagPipelineProfile.RetrievalMode.LEXICAL_ONLY.name();
        if (wikiService != null) {
            KnowledgeWikiService.WikiViewSummary ws = wikiService.summarizeForView(rec, embReady);
            v.totalChars = ws.totalChars;
            v.hasWiki = ws.hasWiki;
            v.wikiRevision = ws.wikiRevision;
            v.wikiPageCount = ws.wikiPageCount;
            v.recommendedStrategy = ws.recommendedStrategy;
            v.starterQuestions = ws.starterQuestions;
        }
        if (checkDirty && !isBlank(rec.linkedFolderPath) && folderScanner != null) {
            v.dirtyCount = resolveCachedDirtyCount(rec, folderScanner);
        }
        return v;
    }

    void setDirtyCacheTtlMs(long ttlMs) {
        this.dirtyCacheTtlMs = Math.max(0L, ttlMs);
    }

    void invalidateDirtyCache(String datasetId) {
        if (isBlank(datasetId)) {
            return;
        }
        String suffix = ":" + datasetId.trim();
        for (String key : new ArrayList<String>(dirtyCountCache.keySet())) {
            if (key.endsWith(suffix)) {
                dirtyCountCache.remove(key);
            }
        }
    }

    void invalidateAllDirtyCache() {
        dirtyCountCache.clear();
    }

    void cacheDirtyCount(KnowledgeDatasetModels.DatasetRecord rec, int dirtyCount) {
        if (rec == null || isBlank(rec.id)) {
            return;
        }
        dirtyCountCache.put(dirtyCacheKey(rec), new CachedDirtyCount(
                dirtyCount, System.currentTimeMillis(), rec.linkedFolderPath, rec.updatedAt, rec.lastSyncedAt));
    }

    private int resolveCachedDirtyCount(KnowledgeDatasetModels.DatasetRecord rec, LinkedFolderScanner folderScanner) {
        String key = dirtyCacheKey(rec);
        long ttl = this.dirtyCacheTtlMs;
        long now = System.currentTimeMillis();
        if (ttl > 0L) {
            CachedDirtyCount cached = dirtyCountCache.get(key);
            if (cached != null
                    && (now - cached.cachedAtMs) < ttl
                    && Objects.equals(cached.linkedFolderPath, rec.linkedFolderPath)
                    && cached.recordUpdatedAt == rec.updatedAt
                    && cached.lastSyncedAt == rec.lastSyncedAt) {
                return cached.dirtyCount;
            }
        }
        try {
            Path dir = Paths.get(rec.linkedFolderPath);
            if (Files.isDirectory(dir)) {
                Map<String, KnowledgeDatasetModels.FileFingerprint> manifestSnapshot;
                synchronized (lock) {
                    manifestSnapshot = rec.fileManifest == null
                            ? Collections.<String, KnowledgeDatasetModels.FileFingerprint>emptyMap()
                            : new LinkedHashMap<String, KnowledgeDatasetModels.FileFingerprint>(rec.fileManifest);
                }
                int dirty = folderScanner.scanDiff(dir, storage.getWorkspacePath(), manifestSnapshot).dirtyCount();
                if (ttl > 0L) {
                    dirtyCountCache.put(key, new CachedDirtyCount(
                            dirty, System.currentTimeMillis(), rec.linkedFolderPath, rec.updatedAt, rec.lastSyncedAt));
                }
                return dirty;
            }
        } catch (IOException ignored) {
        }
        return 0;
    }

    private static String dirtyCacheKey(KnowledgeDatasetModels.DatasetRecord rec) {
        String scopeName = rec.scope == null ? "PERSONAL" : rec.scope.name();
        return scopeName + ":" + rec.id;
    }

    private static final class CachedDirtyCount {
        final int dirtyCount;
        final long cachedAtMs;
        final String linkedFolderPath;
        final long recordUpdatedAt;
        final long lastSyncedAt;

        CachedDirtyCount(int dirtyCount, long cachedAtMs, String linkedFolderPath, long recordUpdatedAt, long lastSyncedAt) {
            this.dirtyCount = dirtyCount;
            this.cachedAtMs = cachedAtMs;
            this.linkedFolderPath = linkedFolderPath;
            this.recordUpdatedAt = recordUpdatedAt;
            this.lastSyncedAt = lastSyncedAt;
        }
    }

    void resolveAndAssignLinkedFolder(KnowledgeDatasetModels.DatasetRecord rec,
                                      String rawLinkedPath,
                                      String rawManifestRelPath) {
        if (!isBlank(rawManifestRelPath)) {
            WorkspaceKnowledgeManifest.validateRelativeWorkspacePath("relativePath", rawManifestRelPath);
            Path wsRoot = storage.getWorkspacePath().toAbsolutePath().normalize();
            String rel = rawManifestRelPath.trim().replace('\\', '/');
            Path resolved = wsRoot.resolve(rel).normalize();
            if (!resolved.startsWith(wsRoot)) {
                throw new IllegalArgumentException(
                        "Rejected .ai4j/knowledge.json: relativePath escapes workspace root: " + rawManifestRelPath);
            }
            rec.manifestRelativePath = rel;
            rec.linkedFolderPath = resolved.toString();
            rec.obsidianVault = LinkedFolderScanner.isObsidianVault(resolved);
            rec.sourceType = KnowledgeDatasetModels.DatasetSourceType.LINKED_FOLDER;
        } else if (!isBlank(rawLinkedPath)) {
            Path p = Paths.get(rawLinkedPath.trim());
            Path resolved = p.isAbsolute() ? p.toAbsolutePath().normalize() : storage.getWorkspacePath().resolve(p).normalize();
            rec.linkedFolderPath = resolved.toString();
            rec.obsidianVault = LinkedFolderScanner.isObsidianVault(resolved);
            if (resolved.startsWith(storage.getWorkspacePath())) {
                String rel = storage.getWorkspacePath().relativize(resolved).toString().replace('\\', '/');
                rec.manifestRelativePath = rel.isEmpty() ? "." : rel;
            }
            rec.sourceType = KnowledgeDatasetModels.DatasetSourceType.LINKED_FOLDER;
        }
    }

    static RagPipelineProfile resolveProfileForCreate(RagPipelineProfile.Preset preset,
                                                      RagPipelineProfile custom,
                                                      RagModelsConfig ragModelsConfig) {
        RagPipelineProfile base = preset != null ? RagPipelineProfile.forPreset(preset) : RagPipelineProfile.autoRouting();
        RagPipelineProfile merged = mergeProfileUpdate(base, preset, custom);
        if (isBlank(merged.getEmbeddingModel()) && ragModelsConfig != null && ragModelsConfig.isEmbeddingConfigured()) {
            merged = merged.toBuilder()
                    .embeddingModel(ragModelsConfig.getEmbedding().getModel())
                    .embeddingDimensions(ragModelsConfig.getEmbedding().getDimensions())
                    .build();
        }
        return merged;
    }

    static RagPipelineProfile mergeProfileUpdate(RagPipelineProfile current,
                                                 RagPipelineProfile.Preset preset,
                                                 RagPipelineProfile patch) {
        RagPipelineProfile base = preset != null
                ? RagPipelineProfile.forPreset(preset)
                : (current != null ? current : RagPipelineProfile.autoRouting());
        if (patch == null) {
            return base;
        }
        RagPipelineProfile.RagPipelineProfileBuilder b = base.toBuilder();
        if (patch.getPreset() != null) b.preset(patch.getPreset());
        if (patch.getChunker() != null) b.chunker(patch.getChunker());
        if (patch.getChunkSize() != null) b.chunkSize(patch.getChunkSize());
        if (patch.getChunkOverlap() != null) b.chunkOverlap(patch.getChunkOverlap());
        if (patch.getEmbeddingModel() != null) b.embeddingModel(patch.getEmbeddingModel());
        if (patch.getEmbeddingDimensions() != null) b.embeddingDimensions(patch.getEmbeddingDimensions());
        if (patch.getEnableVisionDescription() != null) b.enableVisionDescription(patch.getEnableVisionDescription());
        if (patch.getEnableRedactor() != null) b.enableRedactor(patch.getEnableRedactor());
        if (patch.getRetrievalMode() != null) b.retrievalMode(patch.getRetrievalMode());
        if (patch.getTopK() != null) b.topK(patch.getTopK());
        if (patch.getSearchTopK() != null) b.searchTopK(patch.getSearchTopK());
        if (patch.getHybridVectorWeight() != null) b.hybridVectorWeight(patch.getHybridVectorWeight());
        if (patch.getEnableQueryPlanner() != null) b.enableQueryPlanner(patch.getEnableQueryPlanner());
        if (patch.getEnableReranker() != null) b.enableReranker(patch.getEnableReranker());
        if (patch.getRerankerModel() != null) b.rerankerModel(patch.getRerankerModel());
        if (patch.getConfidenceThreshold() != null) b.confidenceThreshold(patch.getConfidenceThreshold());
        if (patch.getAutoAbstain() != null) b.autoAbstain(patch.getAutoAbstain());
        return b.build();
    }

    static RagPipelineProfile mergeRetrievalOverride(RagPipelineProfile base, RagPipelineProfile override) {
        if (override == null) {
            return base == null ? RagPipelineProfile.autoRouting() : base;
        }
        RagPipelineProfile.RagPipelineProfileBuilder b = (base == null ? RagPipelineProfile.autoRouting() : base).toBuilder();
        if (override.getRetrievalMode() != null) b.retrievalMode(override.getRetrievalMode());
        if (override.getTopK() != null) b.topK(override.getTopK());
        if (override.getSearchTopK() != null) b.searchTopK(override.getSearchTopK());
        if (override.getHybridVectorWeight() != null) b.hybridVectorWeight(override.getHybridVectorWeight());
        if (override.getEnableQueryPlanner() != null) b.enableQueryPlanner(override.getEnableQueryPlanner());
        if (override.getEnableReranker() != null) b.enableReranker(override.getEnableReranker());
        if (override.getRerankerModel() != null) b.rerankerModel(override.getRerankerModel());
        if (override.getConfidenceThreshold() != null) b.confidenceThreshold(override.getConfidenceThreshold());
        if (override.getAutoAbstain() != null) b.autoAbstain(override.getAutoAbstain());
        return b.build();
    }

    static String sanitizeId(String raw) {
        String clean = raw.trim().replaceAll("[^A-Za-z0-9._-]", "-").toLowerCase(Locale.ROOT);
        while (clean.contains("..")) {
            clean = clean.replace("..", "-");
        }
        return clean.isEmpty() ? ("kb-" + UUID.randomUUID().toString().substring(0, 8)) : clean;
    }

    static String sanitizeAndValidateDatasetId(String raw) {
        SharedPersonalKnowledgeContext.validateDatasetId(raw);
        String clean = sanitizeId(raw);
        SharedPersonalKnowledgeContext.validateDatasetId(clean);
        return clean;
    }

    private void mergeWorkspaceManifestLocked() {
        if (!storage.getWorkspaceManifest().exists()) {
            return;
        }
        try {
            WorkspaceKnowledgeManifest.ManifestDocument doc = storage.getWorkspaceManifest().load();
            if (doc == null || doc.datasets == null) {
                return;
            }
            Path wsRoot = storage.getWorkspacePath().toAbsolutePath().normalize();
            for (WorkspaceKnowledgeManifest.ManifestDatasetEntry entry : doc.datasets) {
                if (entry == null || isBlank(entry.id)
                        || SharedPersonalKnowledgeContext.isReservedDatasetId(entry.id)
                        || findLocked(entry.id.trim()) != null) {
                    continue;
                }
                try {
                    WorkspaceKnowledgeManifest.validateEntry(entry);
                } catch (IllegalArgumentException invalid) {
                    continue;
                }
                KnowledgeDatasetModels.DatasetRecord rec = new KnowledgeDatasetModels.DatasetRecord();
                rec.id = entry.id.trim();
                rec.name = isBlank(entry.name) ? rec.id : entry.name.trim();
                rec.description = entry.description;
                rec.scope = entry.scope == null ? KnowledgeDatasetModels.DatasetScope.WORKSPACE : entry.scope;
                rec.sourceType = entry.sourceType == null
                        ? KnowledgeDatasetModels.DatasetSourceType.LINKED_FOLDER : entry.sourceType;
                rec.profile = entry.profile == null ? RagPipelineProfile.autoRouting() : entry.profile;
                rec.indexedProfile = rec.profile.toBuilder().build();
                rec.autoSync = entry.autoSync;
                rec.readOnly = entry.readOnly;
                rec.persistToManifest = true;
                rec.remote = entry.remote == null ? null : entry.remote.copy();
                if (!isBlank(entry.relativePath)) {
                    String rel = entry.relativePath.trim();
                    try {
                        WorkspaceKnowledgeManifest.validateRelativeWorkspacePath("relativePath", rel);
                    } catch (IllegalArgumentException invalidPath) {
                        continue;
                    }
                    Path resolved = wsRoot.resolve(rel).normalize();
                    if (!resolved.startsWith(wsRoot)) {
                        continue;
                    }
                    rec.manifestRelativePath = rel.replace('\\', '/');
                    rec.linkedFolderPath = resolved.toString();
                }
                rec.createdAt = System.currentTimeMillis();
                rec.updatedAt = rec.createdAt;
                if (rec.scope == KnowledgeDatasetModels.DatasetScope.PERSONAL) {
                    sharedPersonal.personalDatasetsLocked().put(rec.id, rec);
                } else {
                    workspaceDatasets.put(rec.id, rec);
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static String trimToNull(String v) {
        return isBlank(v) ? null : v.trim();
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}
