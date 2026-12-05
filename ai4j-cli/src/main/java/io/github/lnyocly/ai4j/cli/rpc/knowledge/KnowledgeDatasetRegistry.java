package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Thread-safe dataset metadata registry managing {@code personal/registry.json},
 * {@code workspaces/<repoHash>/registry.json}, and optional {@code <workspace>/.ai4j/knowledge.json}
 * synchronization, plus {@link RagPipelineProfile} merge and {@link KnowledgeDatasetModels.DatasetView}
 * projection helpers.
 */
final class KnowledgeDatasetRegistry {

    private static final TypeReference<LinkedHashMap<String, KnowledgeDatasetModels.DatasetRecord>> REGISTRY_TYPE =
            new TypeReference<LinkedHashMap<String, KnowledgeDatasetModels.DatasetRecord>>() {
            };

    private final KnowledgeStorageContext storage;
    private final Object lock = new Object();
    private final Map<String, KnowledgeDatasetModels.DatasetRecord> datasets =
            new LinkedHashMap<String, KnowledgeDatasetModels.DatasetRecord>();

    KnowledgeDatasetRegistry(KnowledgeStorageContext storage) {
        this.storage = storage;
        reload();
    }

    Object lock() {
        return lock;
    }

    void reload() {
        synchronized (lock) {
            datasets.clear();
            loadRegistryFileLocked(storage.getPersonalStores().registryFile);
            loadRegistryFileLocked(storage.getWorkspaceStores().registryFile);
            mergeWorkspaceManifestLocked();
        }
    }

    List<KnowledgeDatasetModels.DatasetRecord> snapshotAll() {
        synchronized (lock) {
            return new ArrayList<KnowledgeDatasetModels.DatasetRecord>(datasets.values());
        }
    }

    KnowledgeDatasetModels.DatasetRecord find(String datasetId) {
        synchronized (lock) {
            return datasets.get(trimToNull(datasetId));
        }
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
        KnowledgeDatasetModels.DatasetRecord rec = datasets.get(id);
        if (rec == null) {
            throw new IllegalArgumentException("Knowledge dataset not found: " + id);
        }
        return rec;
    }

    void putAndPersist(KnowledgeDatasetModels.DatasetRecord rec) throws IOException {
        synchronized (lock) {
            if (datasets.containsKey(rec.id)) {
                throw new IllegalArgumentException("Dataset already exists: " + rec.id);
            }
            datasets.put(rec.id, rec);
            saveLocked();
            if (rec.persistToManifest) {
                syncWorkspaceManifestLocked();
            }
        }
    }

    KnowledgeDatasetModels.DatasetRecord removeAndPersist(String datasetId) throws IOException {
        synchronized (lock) {
            KnowledgeDatasetModels.DatasetRecord removed = datasets.remove(trimToNull(datasetId));
            if (removed == null) {
                return null;
            }
            saveLocked();
            if (removed.persistToManifest) {
                syncWorkspaceManifestLocked();
            }
            return removed;
        }
    }

    List<KnowledgeDatasetModels.DatasetRecord> resolveTargets(List<String> datasetIds) {
        synchronized (lock) {
            if (datasetIds == null || datasetIds.isEmpty()) {
                return new ArrayList<KnowledgeDatasetModels.DatasetRecord>(datasets.values());
            }
            List<KnowledgeDatasetModels.DatasetRecord> out = new ArrayList<KnowledgeDatasetModels.DatasetRecord>();
            for (String id : datasetIds) {
                KnowledgeDatasetModels.DatasetRecord rec = datasets.get(trimToNull(id));
                if (rec != null) {
                    out.add(rec);
                }
            }
            return out;
        }
    }

    void saveLocked() {
        Map<String, KnowledgeDatasetModels.DatasetRecord> personal =
                new LinkedHashMap<String, KnowledgeDatasetModels.DatasetRecord>();
        Map<String, KnowledgeDatasetModels.DatasetRecord> workspace =
                new LinkedHashMap<String, KnowledgeDatasetModels.DatasetRecord>();
        for (Map.Entry<String, KnowledgeDatasetModels.DatasetRecord> e : datasets.entrySet()) {
            if (e.getValue().scope == KnowledgeDatasetModels.DatasetScope.PERSONAL) {
                personal.put(e.getKey(), e.getValue());
            } else {
                workspace.put(e.getKey(), e.getValue());
            }
        }
        writeRegistryQuietly(storage.getPersonalStores().registryFile, personal);
        writeRegistryQuietly(storage.getWorkspaceStores().registryFile, workspace);
    }

    void syncWorkspaceManifestLocked() throws IOException {
        WorkspaceKnowledgeManifest.ManifestDocument manifestDoc = new WorkspaceKnowledgeManifest.ManifestDocument();
        for (KnowledgeDatasetModels.DatasetRecord rec : datasets.values()) {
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
            boolean dirty = false;
            for (KnowledgeDatasetModels.DatasetRecord rec : datasets.values()) {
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
                    rec.reindexRequired = true;
                    dirty = true;
                }
            }
            if (dirty) {
                saveLocked();
            }
        }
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
        v.hasLocalCredential = storage.getCredentialsStore().hasToken(rec.id);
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
            try {
                Path dir = Paths.get(rec.linkedFolderPath);
                if (Files.isDirectory(dir)) {
                    v.dirtyCount = folderScanner.scanDiff(dir, storage.getWorkspacePath(), rec.fileManifest).dirtyCount();
                }
            } catch (IOException ignored) {
            }
        }
        return v;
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

    private void loadRegistryFileLocked(Path registryFile) {
        if (registryFile == null || !Files.isRegularFile(registryFile)) {
            return;
        }
        try {
            String json = new String(Files.readAllBytes(registryFile), StandardCharsets.UTF_8);
            if (json.trim().isEmpty()) {
                return;
            }
            Map<String, KnowledgeDatasetModels.DatasetRecord> loaded = JsonCodec.fromJson(json, REGISTRY_TYPE);
            if (loaded != null) {
                for (Map.Entry<String, KnowledgeDatasetModels.DatasetRecord> e : loaded.entrySet()) {
                    if (e.getValue() != null && !isBlank(e.getKey())) {
                        KnowledgeDatasetModels.DatasetRecord rec = e.getValue();
                        rec.id = e.getKey();
                        if (rec.profile == null) rec.profile = RagPipelineProfile.autoRouting();
                        if (rec.fileManifest == null) rec.fileManifest = new LinkedHashMap<String, KnowledgeDatasetModels.FileFingerprint>();
                        if (rec.sources == null) rec.sources = new LinkedHashMap<String, KnowledgeDatasetModels.SourceRecord>();
                        datasets.put(rec.id, rec);
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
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
                if (entry == null || isBlank(entry.id) || datasets.containsKey(entry.id.trim())) {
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
                datasets.put(rec.id, rec);
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static void writeRegistryQuietly(Path file, Map<String, KnowledgeDatasetModels.DatasetRecord> data) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(file, CliJson.toPrettyJsonBytes(data));
        } catch (IOException ignored) {
        }
    }

    private static String trimToNull(String v) {
        return isBlank(v) ? null : v.trim();
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}
