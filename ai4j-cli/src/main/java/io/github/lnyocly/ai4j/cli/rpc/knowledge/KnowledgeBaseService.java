package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager;
import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IRerankService;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Unified Knowledge Base runtime for {@code ai4j-cli} managing {@code PERSONAL}, {@code WORKSPACE},
 * and {@code REMOTE} datasets, optional {@code .ai4j/knowledge.json} manifest sync with strict
 * secret hygiene, Linked Folder incremental sync + optional autoSync, inline Markdown notes,
 * live non-mutating chunk preview, shadow reindexing with atomic swap, and multi-dataset search.
 */
public final class KnowledgeBaseService implements Closeable {

    private final KnowledgeStorageContext storage;
    private final KnowledgeDatasetRegistry registry;
    private final KnowledgeExecutionEngine engine;
    private final KnowledgeSearchCoordinator searchCoordinator;
    private final KnowledgeSyncCoordinator syncCoordinator;
    private final RemoteRagConnector remoteConnector;
    private final Map<String, String> env;
    private final RagModelsConfig.ClientCache modelClientCache;
    private final KnowledgeEvalDatasetStore evalDatasetStore;
    private final KnowledgeAutoTuneService autoTuneService;
    private final KnowledgeDistillService distillService;
    private final KnowledgeWikiService wikiService;
    private final KnowledgeModelDiscoveryService modelDiscoveryService;
    private final KnowledgeDocumentVersionService versionService;

    private volatile LinkedFolderScanner folderScanner = new LinkedFolderScanner();
    private volatile IEmbeddingService embeddingServiceOverride;
    private volatile IRerankService rerankServiceOverride;
    private volatile IChatService chatServiceOverride;
    private volatile String chatModelOverride;
    private volatile Supplier<AgentModelClient> liveModelClientSupplier;
    private volatile Supplier<String> activeModelNameSupplier;
    private volatile Function<String, List<KnowledgeDistillModels.ConversationTurn>> sessionTurnLoader;
    private volatile Consumer<Map<String, Object>> ragModelsSettingsPersister;
    private volatile KnowledgeExecutionEngine.ShadowFaultInjector shadowFaultInjector;
    private final List<KnowledgeSessionBinder> sessionBinders = new java.util.concurrent.CopyOnWriteArrayList<KnowledgeSessionBinder>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public KnowledgeBaseService(Path workspacePath, DocumentParserService parserService, Map<String, String> env) {
        this(new KnowledgeStorageContext(workspacePath), parserService, env);
    }

    public KnowledgeBaseService(KnowledgeStorageContext storage, DocumentParserService parserService, Map<String, String> env) {
        if (storage == null) {
            throw new IllegalArgumentException("storage is required");
        }
        if (parserService == null) {
            throw new IllegalArgumentException("parserService is required");
        }
        this.storage = storage;
        this.registry = new KnowledgeDatasetRegistry(storage);
        this.engine = new KnowledgeExecutionEngine(new DocumentParserLoaderAdapter(parserService));
        this.remoteConnector = new RemoteRagConnector();
        this.env = env == null ? Collections.<String, String>emptyMap() : new LinkedHashMap<String, String>(env);
        this.modelClientCache = new RagModelsConfig.ClientCache(this.env);
        this.searchCoordinator = new KnowledgeSearchCoordinator(storage, engine, remoteConnector, this.env);
        this.syncCoordinator = new KnowledgeSyncCoordinator(storage, registry, engine);
        this.evalDatasetStore = new KnowledgeEvalDatasetStore(this);
        this.autoTuneService = new KnowledgeAutoTuneService(this, this.evalDatasetStore);
        this.distillService = new KnowledgeDistillService(this);
        this.wikiService = new KnowledgeWikiService(this);
        this.modelDiscoveryService = new KnowledgeModelDiscoveryService(storage.getWorkspacePath(), this.env);
        this.versionService = new KnowledgeDocumentVersionService(this.storage);
        this.syncCoordinator.startAutoSyncSchedulerIfNeeded(this, this.closed);
    }

    public KnowledgeStorageContext getStorage() { return storage; }
    public KnowledgeEvalDatasetStore getEvalDatasetStore() { return evalDatasetStore; }
    public KnowledgeAutoTuneService getAutoTuneService() { return autoTuneService; }
    public KnowledgeDistillService getDistillService() { return distillService; }
    public KnowledgeWikiService getWikiService() { return wikiService; }
    public KnowledgeModelDiscoveryService getModelDiscoveryService() { return modelDiscoveryService; }
    public KnowledgeDocumentVersionService getVersionService() { return versionService; }
    public void setProviderConfigManager(CliProviderConfigManager mgr) { this.modelClientCache.setProviderConfigManager(mgr); this.modelDiscoveryService.setProviderConfigManager(mgr); }
    public void setRagModelsSettingsPersister(Consumer<Map<String, Object>> persister) { this.ragModelsSettingsPersister = persister; }
    public Map<String, Object> applyDiscoveredModels(Map<String, Object> body) { return modelDiscoveryService.apply(body, this, ragModelsSettingsPersister); }
    public void setLiveModelSupplier(Supplier<AgentModelClient> clientSup, Supplier<String> modelSup) { this.liveModelClientSupplier = clientSup; this.activeModelNameSupplier = modelSup; }
    public void setChatServiceOverride(IChatService chatService, String modelName) { this.chatServiceOverride = chatService; this.chatModelOverride = modelName; }
    public void setSessionTurnLoader(Function<String, List<KnowledgeDistillModels.ConversationTurn>> loader) { this.sessionTurnLoader = loader; }
    KnowledgeDatasetRegistry getRegistry() { return registry; }
    KnowledgeExecutionEngine getEngine() { return engine; }
    KnowledgeSyncCoordinator getSyncCoordinator() { return syncCoordinator; }
    KnowledgeModelClientAdapter.ResolvedLlm resolveLiveLlm() {
        AgentModelClient live = liveModelClientSupplier == null ? null : liveModelClientSupplier.get();
        String liveModel = activeModelNameSupplier == null ? null : activeModelNameSupplier.get();
        return KnowledgeModelClientAdapter.resolve(chatServiceOverride, chatModelOverride, live, liveModel);
    }
    List<KnowledgeDistillModels.ConversationTurn> loadSessionTurns(String sessionId) {
        Function<String, List<KnowledgeDistillModels.ConversationTurn>> loader = this.sessionTurnLoader;
        return loader == null ? null : loader.apply(sessionId);
    }

    void registerSessionBinder(KnowledgeSessionBinder binder) { if (binder != null && !sessionBinders.contains(binder)) sessionBinders.add(binder); }
    public void resetSessionObservations(String sessionId) { for (KnowledgeSessionBinder binder : sessionBinders) binder.resetSessionObservations(sessionId); }
    public void setFolderScanner(LinkedFolderScanner folderScanner) { if (folderScanner != null) this.folderScanner = folderScanner; }
    public void setEmbeddingServiceOverride(IEmbeddingService embeddingService) { this.embeddingServiceOverride = embeddingService; }
    public void setRerankServiceOverride(IRerankService rerankService) { this.rerankServiceOverride = rerankService; }
    public void setShadowFaultInjector(KnowledgeExecutionEngine.ShadowFaultInjector injector) { this.shadowFaultInjector = injector; }
    public void updateRagModelsConfig(Map<String, Object> sectionMap) { updateRagModelsConfig(RagModelsConfig.fromSectionMap(sectionMap)); }

    public void updateRagModelsConfig(RagModelsConfig nextConfig) {
        RagModelsConfig resolved = nextConfig == null ? RagModelsConfig.empty() : nextConfig;
        boolean changed = modelClientCache.updateConfig(resolved);
        if (changed) {
            String nextModel = resolved.getEmbedding() == null ? "" : resolved.getEmbedding().getModel();
            Integer nextDim = resolved.getEmbedding() == null ? null : resolved.getEmbedding().getDimensions();
            registry.onEmbeddingConfigChanged(nextModel, nextDim);
        }
    }

    public RagModelsConfig getRagModelsConfig() { return modelClientCache.getConfig(); }

    public List<Map<String, Object>> listPresets() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (RagPipelineProfile.Preset preset : RagPipelineProfile.Preset.values()) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("id", preset.name());
            row.put("displayName", preset.getDisplayName());
            row.put("description", preset.getDescription());
            row.put("profile", RagPipelineProfile.forPreset(preset));
            out.add(row);
        }
        return out;
    }

    public List<KnowledgeDatasetModels.DatasetView> listDatasets(KnowledgeDatasetModels.DatasetScope filterScope) {
        boolean embReady = isEmbeddingConfiguredOrOverridden();
        List<KnowledgeDatasetModels.DatasetView> out = new ArrayList<KnowledgeDatasetModels.DatasetView>();
        for (KnowledgeDatasetModels.DatasetRecord rec : registry.snapshotAll()) {
            if (filterScope != null && rec.scope != filterScope) {
                continue;
            }
            out.add(registry.buildView(rec, true, embReady, folderScanner, wikiService));
        }
        return out;
    }

    public KnowledgeDatasetModels.DatasetView getDataset(String datasetId) {
        return registry.buildView(registry.require(datasetId), true, isEmbeddingConfiguredOrOverridden(), folderScanner, wikiService);
    }

    public KnowledgeDatasetModels.DatasetView createDataset(CreateDatasetRequest req) throws IOException {
        if (req == null || isBlank(req.name)) {
            throw new IllegalArgumentException("Dataset name is required");
        }
        KnowledgeDatasetModels.DatasetScope scope = req.scope == null
                ? KnowledgeDatasetModels.DatasetScope.PERSONAL : req.scope;
        KnowledgeDatasetModels.DatasetSourceType sourceType = req.sourceType != null
                ? req.sourceType
                : (scope == KnowledgeDatasetModels.DatasetScope.REMOTE
                ? KnowledgeDatasetModels.DatasetSourceType.REMOTE
                : (!isBlank(req.linkedFolderPath) || !isBlank(req.manifestRelativePath)
                ? KnowledgeDatasetModels.DatasetSourceType.LINKED_FOLDER
                : KnowledgeDatasetModels.DatasetSourceType.UPLOAD));

        String id = !isBlank(req.id)
                ? KnowledgeDatasetRegistry.sanitizeAndValidateDatasetId(req.id)
                : ("kb-" + UUID.randomUUID().toString().substring(0, 8));
        RagPipelineProfile profile = KnowledgeDatasetRegistry.resolveProfileForCreate(
                req.preset, req.profile, getRagModelsConfig());

        KnowledgeDatasetModels.DatasetRecord rec = new KnowledgeDatasetModels.DatasetRecord();
        rec.id = id;
        rec.name = req.name.trim();
        rec.description = trimToNull(req.description);
        rec.scope = scope;
        rec.sourceType = sourceType;
        rec.profile = profile;
        rec.indexedProfile = profile.toBuilder()
                .embeddingModel(isEmbeddingConfiguredOrOverridden() ? resolveEmbeddingModel(profile) : null)
                .build();
        rec.autoSync = req.autoSync;
        rec.autoCompileWikiOnSync = req.autoCompileWikiOnSync;
        rec.autoMountWorkspace = req.autoMountWorkspace;
        if (!isBlank(req.wikiMirrorDir)) {
            rec.wikiMirrorDir = wikiService.getMirrorService().validateMirrorDirectory(req.wikiMirrorDir, false).toString();
        }
        rec.readOnly = scope == KnowledgeDatasetModels.DatasetScope.REMOTE
                ? (req.remote == null || req.remote.readOnly) : req.readOnly;
        rec.persistToManifest = req.persistToManifest;
        rec.createdAt = System.currentTimeMillis();
        rec.updatedAt = rec.createdAt;

        if (scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            if (req.remote == null || isBlank(req.remote.endpointUrl)) {
                throw new IllegalArgumentException("remote.endpointUrl is required for REMOTE datasets");
            }
            rec.remote = req.remote.copy();
            rec.readOnly = rec.remote.readOnly;
            if (!isBlank(req.remoteBearerToken)) {
                storage.getCredentialsStore().saveToken(scope, storage.getRepoHash(), id, req.remoteBearerToken);
            }
        } else {
            registry.resolveAndAssignLinkedFolder(rec, req.linkedFolderPath, req.manifestRelativePath);
        }

        if (rec.persistToManifest) {
            WorkspaceKnowledgeManifest.validateEntry(
                    WorkspaceKnowledgeManifest.fromDatasetRecord(rec, storage.getWorkspacePath()));
        }
        registry.putAndPersist(rec);
        if (rec.autoSync && !isBlank(rec.linkedFolderPath) && rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
            syncCoordinator.ensureAutoSyncScheduler(this, closed);
        }
        return registry.buildView(rec, true, isEmbeddingConfiguredOrOverridden(), folderScanner, wikiService);
    }

    public KnowledgeDatasetModels.DatasetView updateDataset(String datasetId, UpdateDatasetRequest req) throws IOException {
        if (req == null) {
            return getDataset(datasetId);
        }
        KnowledgeDatasetModels.DatasetRecord existing = registry.require(datasetId);
        ReentrantLock dsLock = storage.datasetLock(existing.scope, existing.id);
        dsLock.lock();
        KnowledgeDatasetModels.DatasetRecord rec;
        try {
            synchronized (registry.lock()) {
                rec = registry.requireLocked(datasetId);
                if (!isBlank(req.name)) rec.name = req.name.trim();
                if (req.description != null) rec.description = trimToNull(req.description);
                if (req.autoSync != null) rec.autoSync = req.autoSync.booleanValue();
                if (req.autoCompileWikiOnSync != null) rec.autoCompileWikiOnSync = req.autoCompileWikiOnSync.booleanValue();
                if (req.autoMountWorkspace != null) rec.autoMountWorkspace = req.autoMountWorkspace.booleanValue();
                if (req.wikiMirrorDir != null) {
                    rec.wikiMirrorDir = isBlank(req.wikiMirrorDir)
                            ? null : wikiService.getMirrorService().validateMirrorDirectory(req.wikiMirrorDir, false).toString();
                }
                if (req.readOnly != null) {
                    rec.readOnly = req.readOnly.booleanValue();
                    if (rec.remote != null) rec.remote.readOnly = rec.readOnly;
                }
                if (req.linkedFolderPath != null || req.manifestRelativePath != null) {
                    registry.resolveAndAssignLinkedFolder(rec, req.linkedFolderPath, req.manifestRelativePath);
                }
                if (req.remote != null && rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                    rec.remote = req.remote.copy();
                    rec.readOnly = rec.remote.readOnly;
                }
                if (req.remoteBearerToken != null && rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                    storage.getCredentialsStore().saveToken(rec.scope, storage.getRepoHash(), rec.id, req.remoteBearerToken);
                }
                if (req.persistToManifest != null) rec.persistToManifest = req.persistToManifest.booleanValue();
                if (req.preset != null || req.profile != null) {
                    RagPipelineProfile nextProfile = KnowledgeDatasetRegistry.mergeProfileUpdate(rec.profile, req.preset, req.profile);
                    rec.profile = nextProfile;
                    if (rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
                        RagPipelineProfile baseline = rec.indexedProfile != null ? rec.indexedProfile : nextProfile;
                        if (baseline.requiresReindex(nextProfile)) rec.reindexRequired = true;
                    }
                }
                rec.updatedAt = System.currentTimeMillis();
                if (rec.persistToManifest) WorkspaceKnowledgeManifest.fromDatasetRecord(rec, storage.getWorkspacePath());
                registry.saveLocked(rec.scope);
                registry.invalidateDirtyCache(rec.id);
                if (rec.persistToManifest || Boolean.FALSE.equals(req.persistToManifest)) {
                    registry.syncWorkspaceManifestLocked();
                }
            }
        } finally {
            dsLock.unlock();
        }
        if (rec.autoSync && !isBlank(rec.linkedFolderPath) && rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
            syncCoordinator.ensureAutoSyncScheduler(this, closed);
        }
        return registry.buildView(rec, true, isEmbeddingConfiguredOrOverridden(), folderScanner, wikiService);
    }

    public boolean deleteDataset(String datasetId) throws IOException {
        KnowledgeDatasetModels.DatasetRecord existing = registry.find(datasetId);
        if (existing == null) {
            return false;
        }
        ReentrantLock dsLock = storage.datasetLock(existing.scope, existing.id);
        dsLock.lock();
        try {
            KnowledgeDatasetModels.DatasetRecord removed = registry.removeAndPersist(datasetId);
            if (removed == null) {
                return false;
            }
            KnowledgeSessionBinder.pruneDeletedDataset(sessionBinders, storage.getSessionMountsFile(), removed.id);
            storage.getCredentialsStore().removeToken(removed.scope, storage.getRepoHash(), removed.id);
            evalDatasetStore.deleteDatasetArtifacts(removed.scope, removed.id);
            wikiService.getStore().deleteDatasetArtifacts(removed.scope, removed.id);
            versionService.deleteDataset(removed.scope, removed.id);
            if (removed.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
                KnowledgeStorageContext.ScopeStores stores = storage.storesFor(removed.scope);
                for (LocalFileDocumentChunkStore.DocumentSummary docSummary : stores.chunkStore.listDocuments(removed.id)) {
                    stores.mediaStore.deleteByDocument(removed.id, docSummary.getDocumentId());
                }
                stores.vectorStore.delete(VectorDeleteRequest.builder().dataset(removed.id).deleteAll(true).build());
                stores.lexicalStore.deleteDataset(removed.id);
                stores.chunkStore.deleteDataset(removed.id);
                if (removed.sources != null) {
                    for (KnowledgeDatasetModels.SourceRecord sr : new ArrayList<KnowledgeDatasetModels.SourceRecord>(removed.sources.values())) {
                        if (sr != null) {
                            if (!isBlank(sr.documentId)) stores.mediaStore.deleteByDocument(removed.id, sr.documentId);
                            if (!isBlank(sr.storedSourceFile)) KnowledgeStorageContext.deleteSourceCopyQuietly(Paths.get(sr.storedSourceFile));
                        }
                    }
                }
            }
            return true;
        } finally {
            dsLock.unlock();
        }
    }

    public IngestionResult uploadLocalFileDocument(String datasetId,
                                                   String localFilePath,
                                                   String fileName,
                                                   String title,
                                                   String documentId,
                                                   String mimeType) throws Exception {
        KnowledgeLocalPathSupport.ValidatedLocalFile local =
                KnowledgeLocalPathSupport.readValidatedLocalFile(localFilePath, fileName);
        return uploadBytesInternal(datasetId, local.fileName, title, documentId, null, local.bytes, mimeType);
    }

    public IngestionResult uploadDocument(String datasetId,
                                          String fileName,
                                          String title,
                                          String documentId,
                                          String rawContent,
                                          String contentBase64,
                                          String mimeType) throws Exception {
        byte[] bytes = !isBlank(contentBase64)
                ? decodeBase64Bytes(contentBase64)
                : (rawContent != null ? rawContent.getBytes(StandardCharsets.UTF_8) : null);
        return uploadBytesInternal(datasetId, fileName, title, documentId, rawContent, bytes, mimeType);
    }

    private IngestionResult uploadBytesInternal(String datasetId,
                                                String fileName,
                                                String title,
                                                String documentId,
                                                String rawContent,
                                                byte[] bytes,
                                                String mimeType) throws Exception {
        KnowledgeDatasetModels.DatasetRecord existing = registry.require(datasetId);
        ReentrantLock dsLock = storage.datasetLock(existing.scope, existing.id);
        dsLock.lock();
        try {
            KnowledgeDatasetModels.DatasetRecord rec = registry.require(datasetId);
            if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                return ingestRemote(rec, documentId, firstNonBlank(title, fileName), fileName,
                        rawContent != null ? rawContent : (bytes == null ? null : new String(bytes, StandardCharsets.UTF_8)));
            }
            if (rec.readOnly) throw new IllegalStateException("Dataset is read-only: " + rec.id);
            if (bytes == null) throw new IllegalArgumentException("Either content, contentBase64, or localFilePath is required");
            if (bytes.length > DocumentParserService.MAX_UPLOAD_BYTES) {
                throw new KnowledgeLocalPathSupport.PayloadTooLargeException("Uploaded document exceeds 20 MiB limit");
            }
            String safeFile = firstNonBlank(fileName, "document.md");
            String docId = !isBlank(documentId)
                    ? KnowledgeDatasetRegistry.sanitizeId(documentId)
                    : ("doc-" + UUID.randomUUID().toString().substring(0, 8));
            KnowledgeStorageContext.ScopeStores stores = storage.storesFor(rec.scope);
            Path storedCopy = KnowledgeStorageContext.saveSourceCopy(stores, rec.id, docId, safeFile, bytes);

            IngestionSource.IngestionSourceBuilder sb = IngestionSource.builder()
                    .name(safeFile).path(storedCopy.toString()).file(storedCopy.toFile());
            if (rawContent != null && !DocumentParserService.isDocumentExtension(DocumentParserLoaderAdapter.extractExtension(safeFile))) {
                sb.content(rawContent);
            }
            RagDocument ragDoc = RagDocument.builder().documentId(docId).title(firstNonBlank(title, safeFile))
                    .sourceName(safeFile).sourcePath(safeFile)
                    .metadata(Collections.<String, Object>singletonMap("sourceKind", "upload")).build();

            IEmbeddingService emb = resolveEmbeddingService();
            String embModel = resolveEmbeddingModel(rec.profile);
            KnowledgeSyncCoordinator.IncrementalIngestPlan ingestPlan =
                    KnowledgeSyncCoordinator.resolveIncrementalIngestPlan(stores, rec, emb, embModel);
            IngestionResult result = engine.ingestDocument(stores, rec.id, ragDoc, sb.build(),
                    ingestPlan.profile, ingestPlan.embeddingService, ingestPlan.embeddingModel, true);
            LocalFileDocumentChunkStore.StoredDocument storedUpload = stores.chunkStore.getDocument(rec.id, docId);
            versionService.recordIngestedDocument(rec.scope, rec.id, docId, ragDoc.getTitle(), safeFile,
                    storedUpload == null ? rawContent : storedUpload.getNormalizedContent(), result.getChunks(), ragDoc.getMetadata());

            synchronized (registry.lock()) {
                KnowledgeDatasetModels.SourceRecord sr = new KnowledgeDatasetModels.SourceRecord();
                sr.documentId = docId; sr.title = ragDoc.getTitle(); sr.sourceName = safeFile; sr.sourceKind = "upload";
                sr.storedSourceFile = storedCopy.toString();
                sr.mimeType = firstNonBlank(mimeType, DocumentParserService.detectMimeType(safeFile));
                sr.updatedAt = System.currentTimeMillis();
                rec.sources.put(docId, sr);
                if (!ingestPlan.preserveIndexedBaseline) {
                    rec.indexedProfile = KnowledgeSyncCoordinator.effectiveIndexedProfile(
                            ingestPlan.profile, ingestPlan.embeddingService, ingestPlan.embeddingModel);
                    rec.reindexRequired = false;
                }
                rec.updatedAt = sr.updatedAt;
                registry.saveLocked(rec.scope);
                registry.invalidateDirtyCache(rec.id);
            }
            wikiService.onDatasetDocumentsChanged(rec.id, false);
            return result;
        } finally {
            dsLock.unlock();
        }
    }

    public IngestionResult upsertInlineNote(String datasetId,
                                            String documentId,
                                            String title,
                                            String markdownContent,
                                            List<String> tags) throws Exception {
        return upsertInlineNoteWithMetadata(datasetId, documentId, title, markdownContent, tags, null, null, null, null);
    }

    IngestionResult upsertInlineNoteWithMetadata(String datasetId,
                                                 String documentId,
                                                 String title,
                                                 String markdownContent,
                                                 List<String> tags,
                                                 String knowledgeLayer,
                                                 String version,
                                                 List<String> entityKeys,
                                                 Map<String, Object> extraMeta) throws Exception {
        if (markdownContent == null || markdownContent.trim().isEmpty()) {
            throw new IllegalArgumentException("Note content is required");
        }
        KnowledgeDatasetModels.DatasetRecord existing = registry.require(datasetId);
        ReentrantLock dsLock = storage.datasetLock(existing.scope, existing.id);
        dsLock.lock();
        try {
            KnowledgeDatasetModels.DatasetRecord rec = registry.require(datasetId);
            if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                return ingestRemote(rec, documentId, firstNonBlank(title, "Note"),
                        firstNonBlank(title, "note") + ".md", markdownContent);
            }
            if (rec.readOnly) throw new IllegalStateException("Dataset is read-only: " + rec.id);

            String docId = !isBlank(documentId)
                    ? KnowledgeDatasetRegistry.sanitizeId(documentId)
                    : ("note-" + UUID.randomUUID().toString().substring(0, 8));
            String resolvedTitle = firstNonBlank(title, docId);
            String fileName = KnowledgeDatasetRegistry.sanitizeId(resolvedTitle) + ".md";
            KnowledgeStorageContext.ScopeStores stores = storage.storesFor(rec.scope);
            Path storedCopy = KnowledgeStorageContext.saveSourceCopy(
                    stores, rec.id, docId, fileName, markdownContent.getBytes(StandardCharsets.UTF_8));

            Map<String, Object> meta = new LinkedHashMap<String, Object>();
            meta.put("sourceKind", "note");
            if (tags != null && !tags.isEmpty()) meta.put("tags", new ArrayList<String>(tags));
            if (extraMeta != null && !extraMeta.isEmpty()) meta.putAll(extraMeta);

            IngestionSource source = IngestionSource.builder().name(fileName).content(markdownContent).metadata(meta).build();
            RagDocument ragDoc = RagDocument.builder().documentId(docId).title(resolvedTitle).sourceName(fileName)
                    .knowledgeLayer(trimToNull(knowledgeLayer)).version(trimToNull(version))
                    .entityKeys(entityKeys == null || entityKeys.isEmpty() ? null : new ArrayList<String>(entityKeys))
                    .entityLabel(entityKeys == null || entityKeys.isEmpty() ? null : entityKeys.get(0))
                    .metadata(meta).build();

            IEmbeddingService emb = resolveEmbeddingService();
            String embModel = resolveEmbeddingModel(rec.profile);
            KnowledgeSyncCoordinator.IncrementalIngestPlan ingestPlan =
                    KnowledgeSyncCoordinator.resolveIncrementalIngestPlan(stores, rec, emb, embModel);
            IngestionResult result = engine.ingestDocument(stores, rec.id, ragDoc, source,
                    ingestPlan.profile, ingestPlan.embeddingService, ingestPlan.embeddingModel, true);
            versionService.recordIngestedDocument(rec.scope, rec.id, docId, resolvedTitle, fileName, markdownContent, result.getChunks(), meta);

            synchronized (registry.lock()) {
                KnowledgeDatasetModels.SourceRecord sr = new KnowledgeDatasetModels.SourceRecord();
                sr.documentId = docId; sr.title = resolvedTitle; sr.sourceName = fileName; sr.sourceKind = "note";
                sr.storedSourceFile = storedCopy.toString(); sr.mimeType = "text/markdown";
                sr.tags = tags == null ? null : new ArrayList<String>(tags);
                sr.updatedAt = System.currentTimeMillis();
                rec.sources.put(docId, sr);
                if (!ingestPlan.preserveIndexedBaseline) {
                    rec.indexedProfile = KnowledgeSyncCoordinator.effectiveIndexedProfile(
                            ingestPlan.profile, ingestPlan.embeddingService, ingestPlan.embeddingModel);
                    rec.reindexRequired = false;
                }
                rec.updatedAt = sr.updatedAt;
                registry.saveLocked(rec.scope);
                registry.invalidateDirtyCache(rec.id);
            }
            wikiService.onDatasetDocumentsChanged(rec.id, false);
            return result;
        } finally {
            dsLock.unlock();
        }
    }

    public boolean deleteDocument(String datasetId, String documentId) throws Exception {
        return deleteDocumentInternal(datasetId, documentId, false);
    }

    boolean deleteDocumentInternal(String datasetId, String documentId, boolean bypassReadOnly) throws Exception {
        if (isBlank(documentId)) {
            return false;
        }
        KnowledgeDatasetModels.DatasetRecord existing = registry.require(datasetId);
        ReentrantLock dsLock = storage.datasetLock(existing.scope, existing.id);
        dsLock.lock();
        try {
            KnowledgeDatasetModels.DatasetRecord rec = registry.require(datasetId);
            String docId = documentId.trim();
            if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                String token = remoteConnector.resolveToken(
                        rec.scope, storage.getRepoHash(), rec.id, rec.remote, storage.getCredentialsStore(), env);
                return remoteConnector.deleteDocument(rec.remote, token, docId);
            }
            if (!bypassReadOnly && rec.readOnly) {
                throw new IllegalStateException("Dataset is read-only: " + rec.id);
            }
            KnowledgeStorageContext.ScopeStores stores = storage.storesFor(rec.scope);
            boolean vDel = stores.vectorStore.delete(VectorDeleteRequest.builder()
                    .dataset(rec.id)
                    .filter(Collections.<String, Object>singletonMap(RagMetadataKeys.DOCUMENT_ID, docId))
                    .build());
            boolean lDel = stores.lexicalStore.deleteByDocument(rec.id, docId);
            boolean cDel = stores.chunkStore.deleteByDocument(rec.id, docId);
            boolean mDel = stores.mediaStore.deleteByDocument(rec.id, docId);
            versionService.deleteDocument(rec.scope, rec.id, docId);
            synchronized (registry.lock()) {
                KnowledgeDatasetModels.SourceRecord sr = rec.sources.remove(docId);
                if (sr != null && !isBlank(sr.storedSourceFile)) {
                    KnowledgeStorageContext.deleteSourceCopyQuietly(Paths.get(sr.storedSourceFile));
                }
                if (rec.fileManifest != null) {
                    String matchedRel = null;
                    for (Map.Entry<String, KnowledgeDatasetModels.FileFingerprint> e : rec.fileManifest.entrySet()) {
                        if (e.getValue() != null && docId.equals(e.getValue().documentId)) {
                            matchedRel = e.getKey();
                            break;
                        }
                    }
                    if (matchedRel != null) rec.fileManifest.remove(matchedRel);
                }
                rec.updatedAt = System.currentTimeMillis();
                registry.saveLocked(rec.scope);
                registry.invalidateDirtyCache(rec.id);
            }
            boolean deletedAny = vDel || lDel || cDel || mDel;
            if (deletedAny) {
                wikiService.onDatasetDocumentsChanged(rec.id, false);
            }
            return deletedAny;
        } finally {
            dsLock.unlock();
        }
    }

    public List<LocalFileDocumentChunkStore.DocumentSummary> listDocuments(String datasetId) throws IOException {
        KnowledgeDatasetModels.DatasetRecord rec = registry.require(datasetId);
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return Collections.emptyList();
        }
        return storage.storesFor(rec.scope).chunkStore.listDocuments(rec.id);
    }

    public Map<String, Object> getDocumentDetail(String datasetId, String documentId) throws IOException {
        return searchCoordinator.getDocumentDetail(registry.require(datasetId), documentId);
    }

    public Map<String, Object> previewDocumentChunks(String datasetId,
                                                     String documentId,
                                                     String fileName,
                                                     String content,
                                                     String contentBase64,
                                                     RagPipelineProfile.Preset preset,
                                                     RagPipelineProfile customProfile) throws Exception {
        return searchCoordinator.previewDocumentChunks(
                registry.require(datasetId), documentId, fileName, content, contentBase64, preset, customProfile);
    }

    public KnowledgeDatasetModels.SyncStatus getSyncStatus(String datasetId) throws IOException {
        KnowledgeDatasetModels.DatasetRecord rec = registry.require(datasetId);
        KnowledgeDatasetModels.SyncStatus status = syncCoordinator.getSyncStatus(rec, folderScanner);
        registry.cacheDirtyCount(rec, status.dirtyCount);
        return status;
    }

    public Map<String, Object> syncLinkedFolder(String datasetId, Consumer<KnowledgeDatasetModels.ProgressEvent> progressSink) throws Exception {
        return syncLinkedFolder(datasetId, progressSink, null);
    }

    public Map<String, Object> syncLinkedFolder(String datasetId, Consumer<KnowledgeDatasetModels.ProgressEvent> progressSink, AtomicBoolean cancelled) throws Exception {
        KnowledgeDatasetModels.DatasetRecord existing = registry.require(datasetId);
        ReentrantLock dsLock = storage.datasetLock(existing.scope, existing.id);
        dsLock.lock();
        try {
            KnowledgeDatasetModels.DatasetRecord rec = registry.require(datasetId);
            Map<String, Object> out = syncCoordinator.syncLinkedFolder(
                    rec, folderScanner, resolveEmbeddingService(), resolveEmbeddingModel(rec.profile),
                    new KnowledgeSyncCoordinator.DocumentDeleter() {
                        @Override public boolean delete(String dsId, String docId) throws Exception { return deleteDocumentInternal(dsId, docId, true); }
                    }, progressSink, cancelled);
            registry.invalidateDirtyCache(rec.id);
            wikiService.onDatasetDocumentsChanged(rec.id, true);
            return out;
        } finally {
            dsLock.unlock();
        }
    }

    public Map<String, Object> reindexDatasetShadow(String datasetId, Consumer<KnowledgeDatasetModels.ProgressEvent> progressSink, AtomicBoolean cancelled) throws Exception {
        KnowledgeDatasetModels.DatasetRecord existing = registry.require(datasetId);
        ReentrantLock dsLock = storage.datasetLock(existing.scope, existing.id);
        dsLock.lock();
        try {
            KnowledgeDatasetModels.DatasetRecord rec = registry.require(datasetId);
            Map<String, Object> out = syncCoordinator.reindexDatasetShadow(
                    rec, resolveEmbeddingService(), resolveEmbeddingModel(rec.profile),
                    progressSink, cancelled, shadowFaultInjector);
            registry.invalidateDirtyCache(rec.id);
            return out;
        } finally {
            dsLock.unlock();
        }
    }

    public KnowledgeDatasetModels.SearchResponse search(KnowledgeDatasetModels.SearchRequest req) {
        if (req == null || isBlank(req.query)) {
            throw new IllegalArgumentException("query is required");
        }
        List<KnowledgeDatasetModels.DatasetRecord> targets = registry.resolveTargets(req.datasetIds);
        RagModelsConfig cfg = getRagModelsConfig();
        return searchCoordinator.search(
                targets,
                req,
                resolveEmbeddingService(),
                cfg != null && cfg.isEmbeddingConfigured() ? cfg.getEmbedding().getModel() : null,
                resolveRerankService(),
                cfg != null && cfg.getReranker() != null ? cfg.getReranker().getModel() : null,
                lexicalExpansion -> KnowledgeModelClientAdapter.buildQueryPlanner(resolveLiveLlm(), Boolean.TRUE.equals(lexicalExpansion)));
    }

    public RemoteRagConnector.RemoteAsset loadAsset(String datasetId, String assetId) throws IOException {
        return searchCoordinator.loadAsset(registry.require(datasetId), assetId);
    }

    public List<LocalFileDocumentChunkStore.StoredDocument> loadAllStoredDocuments(List<String> datasetIds) {
        List<LocalFileDocumentChunkStore.StoredDocument> out = new ArrayList<LocalFileDocumentChunkStore.StoredDocument>();
        for (KnowledgeDatasetModels.DatasetRecord rec : registry.resolveTargets(datasetIds)) {
            if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                continue;
            }
            try {
                LocalFileDocumentChunkStore store = storage.storesFor(rec.scope).chunkStore;
                for (LocalFileDocumentChunkStore.DocumentSummary s : store.listDocuments(rec.id)) {
                    LocalFileDocumentChunkStore.StoredDocument doc = store.getDocument(rec.id, s.getDocumentId());
                    if (doc != null) {
                        out.add(doc);
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    public KnowledgeDatasetModels.DatasetRecord findDatasetRecord(String datasetId) {
        return registry.find(datasetId);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        syncCoordinator.shutdownAutoSyncScheduler();
        wikiService.shutdown();
        modelClientCache.close();
    }

    boolean isAutoSyncSchedulerActive() {
        return syncCoordinator.isAutoSyncSchedulerActive();
    }

    RagModelsConfig.ManagedService<IEmbeddingService> peekCachedEmbeddingService() {
        return modelClientCache.peekCachedEmbedding();
    }

    RagModelsConfig.ManagedService<IRerankService> peekCachedRerankService() {
        return modelClientCache.peekCachedRerank();
    }

    private boolean isEmbeddingConfiguredOrOverridden() {
        return embeddingServiceOverride != null || modelClientCache.isEmbeddingConfigured();
    }

    IEmbeddingService resolveEmbeddingService() {
        IEmbeddingService override = this.embeddingServiceOverride;
        return override != null ? override : modelClientCache.getEmbeddingService();
    }

    IRerankService resolveRerankService() {
        IRerankService override = this.rerankServiceOverride;
        return override != null ? override : modelClientCache.getRerankService();
    }

    String resolveEmbeddingModel(RagPipelineProfile profile) {
        if (profile != null && !isBlank(profile.getEmbeddingModel())) {
            return profile.getEmbeddingModel().trim();
        }
        RagModelsConfig cfg = getRagModelsConfig();
        return cfg != null && cfg.isEmbeddingConfigured() ? cfg.getEmbedding().getModel() : null;
    }

    private IngestionResult ingestRemote(KnowledgeDatasetModels.DatasetRecord rec, String docId,
                                         String title, String sourceName, String content) throws IOException {
        String token = remoteConnector.resolveToken(
                rec.scope, storage.getRepoHash(), rec.id, rec.remote, storage.getCredentialsStore(), env);
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("dataset", rec.remote.remoteDataset);
        payload.put("documentId", trimToNull(docId));
        payload.put("title", title);
        payload.put("sourceName", sourceName);
        payload.put("content", content);
        payload.put("replaceExisting", Boolean.TRUE);
        return remoteConnector.ingest(rec.remote, token, payload);
    }

    private static byte[] decodeBase64Bytes(String raw) {
        String clean = raw.trim();
        int idx = clean.indexOf(";base64,");
        if (clean.startsWith("data:") && idx > 0) clean = clean.substring(idx + ";base64,".length());
        return Base64.getMimeDecoder().decode(clean);
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) return null;
        for (String v : vals) if (!isBlank(v)) return v.trim();
        return null;
    }

    private static String trimToNull(String v) { return isBlank(v) ? null : v.trim(); }
    private static boolean isBlank(String v) { return v == null || v.trim().isEmpty(); }

    public static final class CreateDatasetRequest {
        public String id;
        public String name;
        public String description;
        public KnowledgeDatasetModels.DatasetScope scope;
        public KnowledgeDatasetModels.DatasetSourceType sourceType;
        public RagPipelineProfile.Preset preset;
        public RagPipelineProfile profile;
        public String linkedFolderPath;
        public String manifestRelativePath;
        public boolean persistToManifest;
        public boolean autoSync;
        public String wikiMirrorDir;
        public boolean autoCompileWikiOnSync;
        public boolean autoMountWorkspace;
        public boolean readOnly;
        public KnowledgeDatasetModels.RemoteConfig remote;
        public String remoteBearerToken;
    }

    public static final class UpdateDatasetRequest {
        public String name;
        public String description;
        public RagPipelineProfile.Preset preset;
        public RagPipelineProfile profile;
        public String linkedFolderPath;
        public String manifestRelativePath;
        public Boolean persistToManifest;
        public Boolean autoSync;
        public String wikiMirrorDir;
        public Boolean autoCompileWikiOnSync;
        public Boolean autoMountWorkspace;
        public Boolean readOnly;
        public KnowledgeDatasetModels.RemoteConfig remote;
        public String remoteBearerToken;
    }
}
