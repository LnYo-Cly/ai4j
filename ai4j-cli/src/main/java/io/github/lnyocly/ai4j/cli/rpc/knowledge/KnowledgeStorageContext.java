package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.rag.LocalFileLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileMediaAssetStore;
import io.github.lnyocly.ai4j.vector.store.LocalFileVectorStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Manages the isolated local disk storage layout under {@code ~/.ai4j/knowledge/}:
 * <ul>
 *   <li>{@code personal/} — Personal scope datasets, indexes, sources, and assets</li>
 *   <li>{@code workspaces/<repoHash>/} — Workspace scope indexes, sources, and session mounts
 *       (kept outside the repository so {@code git status} stays clean)</li>
 *   <li>{@code credentials.json} — Machine-local remote Bearer tokens (never committed to repo)</li>
 * </ul>
 */
public final class KnowledgeStorageContext {

    private final Path knowledgeRoot;
    private final Path workspacePath;
    private final String repoHash;
    private final SharedPersonalKnowledgeContext sharedPersonal;
    private final ScopeStores personalStores;
    private final ScopeStores workspaceStores;
    private final WorkspaceKnowledgeManifest workspaceManifest;
    private final WorkspaceKnowledgeManifest.LocalCredentialsStore credentialsStore;
    private final Path sessionMountsFile;
    private final ConcurrentHashMap<String, ReentrantLock> workspaceDatasetLocks =
            new ConcurrentHashMap<String, ReentrantLock>();
    private final ConcurrentHashMap<String, ReentrantLock> workspaceWikiLocks =
            new ConcurrentHashMap<String, ReentrantLock>();
    private final ConcurrentHashMap<String, ReentrantLock> workspaceWikiCompileLocks =
            new ConcurrentHashMap<String, ReentrantLock>();

    public KnowledgeStorageContext(Path workspacePath) {
        this(resolveDefaultKnowledgeRoot(), workspacePath, null);
    }

    public KnowledgeStorageContext(Path knowledgeRoot, Path workspacePath) {
        this(knowledgeRoot, workspacePath, null);
    }

    public KnowledgeStorageContext(Path knowledgeRoot,
                                   Path workspacePath,
                                   SharedPersonalKnowledgeContext sharedPersonal) {
        if (knowledgeRoot == null) {
            throw new IllegalArgumentException("knowledgeRoot is required");
        }
        if (workspacePath == null) {
            throw new IllegalArgumentException("workspacePath is required");
        }
        this.knowledgeRoot = knowledgeRoot.toAbsolutePath().normalize();
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
        this.repoHash = computeWorkspaceHash(this.workspacePath);
        this.sharedPersonal = sharedPersonal != null
                ? sharedPersonal
                : new SharedPersonalKnowledgeContext(this.knowledgeRoot);
        this.personalStores = this.sharedPersonal.getPersonalStores();
        this.workspaceStores = new ScopeStores(this.knowledgeRoot.resolve("workspaces").resolve(this.repoHash));
        this.workspaceManifest = new WorkspaceKnowledgeManifest(this.workspacePath);
        this.credentialsStore = this.sharedPersonal.getCredentialsStore();
        this.sessionMountsFile = this.workspaceStores.scopeDir.resolve("session-mounts.json");
    }

    public SharedPersonalKnowledgeContext getSharedPersonal() {
        return sharedPersonal;
    }

    ReentrantLock datasetLock(KnowledgeDatasetModels.DatasetScope scope, String datasetId) {
        if (scope == KnowledgeDatasetModels.DatasetScope.PERSONAL) {
            return sharedPersonal.personalDatasetLock(datasetId);
        }
        return SharedPersonalKnowledgeContext.lockForKey(workspaceDatasetLocks, datasetId);
    }

    ReentrantLock wikiLock(KnowledgeDatasetModels.DatasetScope scope, String datasetId) {
        if (scope == KnowledgeDatasetModels.DatasetScope.PERSONAL) {
            return sharedPersonal.personalWikiLock(datasetId);
        }
        return SharedPersonalKnowledgeContext.lockForKey(workspaceWikiLocks, datasetId);
    }

    ReentrantLock wikiCompileLock(KnowledgeDatasetModels.DatasetScope scope, String datasetId) {
        if (scope == KnowledgeDatasetModels.DatasetScope.PERSONAL) {
            return sharedPersonal.personalWikiCompileLock(datasetId);
        }
        return SharedPersonalKnowledgeContext.lockForKey(workspaceWikiCompileLocks, datasetId);
    }

    public static Path resolveDefaultKnowledgeRoot() {
        String override = System.getProperty("ai4j.knowledge.home");
        if (override != null && !override.trim().isEmpty()) {
            return Paths.get(override.trim()).toAbsolutePath().normalize();
        }
        return Paths.get(System.getProperty("user.home", "."), ".ai4j", "knowledge")
                .toAbsolutePath().normalize();
    }

    public static String computeWorkspaceHash(Path workspacePath) {
        String normalized = workspacePath.toAbsolutePath().normalize().toString().replace('\\', '/');
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            normalized = normalized.toLowerCase(Locale.ROOT);
        }
        String hex = DocumentParserService.sha256Hex(normalized.getBytes(StandardCharsets.UTF_8));
        return hex.substring(0, Math.min(16, hex.length()));
    }

    public Path getKnowledgeRoot() {
        return knowledgeRoot;
    }

    public Path getWorkspacePath() {
        return workspacePath;
    }

    public String getRepoHash() {
        return repoHash;
    }

    public ScopeStores getPersonalStores() {
        return personalStores;
    }

    public ScopeStores getWorkspaceStores() {
        return workspaceStores;
    }

    public ScopeStores storesFor(KnowledgeDatasetModels.DatasetScope scope) {
        if (scope == KnowledgeDatasetModels.DatasetScope.PERSONAL) {
            return personalStores;
        }
        return workspaceStores;
    }

    public WorkspaceKnowledgeManifest getWorkspaceManifest() {
        return workspaceManifest;
    }

    public WorkspaceKnowledgeManifest.LocalCredentialsStore getCredentialsStore() {
        return credentialsStore;
    }

    public Path getSessionMountsFile() {
        return sessionMountsFile;
    }

    public static Path saveSourceCopy(ScopeStores stores, String datasetId, String documentId, String fileName, byte[] bytes)
            throws IOException {
        Path dsDir = stores.sourcesDir.resolve(safeSegment(datasetId)).normalize();
        if (!dsDir.startsWith(stores.sourcesDir)) {
            throw new IllegalArgumentException("Invalid datasetId for source storage");
        }
        Files.createDirectories(dsDir);
        String ext = DocumentParserLoaderAdapter.extractExtension(fileName);
        String suffix = ext.isEmpty() ? ".txt" : ("." + ext);
        Path target = dsDir.resolve(safeSegment(documentId) + suffix).normalize();
        if (!target.startsWith(dsDir)) {
            throw new IllegalArgumentException("Invalid documentId for source storage");
        }
        Files.write(target, bytes == null ? new byte[0] : bytes);
        return target;
    }

    public static void deleteSourceCopyQuietly(Path storedSourcePath) {
        if (storedSourcePath != null) {
            try {
                Files.deleteIfExists(storedSourcePath);
            } catch (IOException ignored) {
            }
        }
    }

    public static String safeSegment(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "default";
        }
        String clean = raw.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        while (clean.contains("..")) {
            clean = clean.replace("..", "_");
        }
        return clean.isEmpty() ? "default" : clean;
    }

    public static final class ScopeStores {
        public final Path scopeDir;
        public final Path registryFile;
        public final Path sourcesDir;
        public final Path shadowRootDir;
        public final LocalFileVectorStore vectorStore;
        public final LocalFileLexicalIndexStore lexicalStore;
        public final LocalFileDocumentChunkStore chunkStore;
        public final LocalFileMediaAssetStore mediaStore;

        public ScopeStores(Path scopeDir) {
            this.scopeDir = scopeDir.toAbsolutePath().normalize();
            this.registryFile = this.scopeDir.resolve("registry.json");
            this.sourcesDir = this.scopeDir.resolve("sources");
            this.shadowRootDir = this.scopeDir.resolve(".shadow-rebuild");
            this.vectorStore = new LocalFileVectorStore(this.scopeDir.resolve("vectors"));
            this.lexicalStore = new LocalFileLexicalIndexStore(this.scopeDir.resolve("lexical"));
            this.chunkStore = new LocalFileDocumentChunkStore(this.scopeDir.resolve("chunks"));
            this.mediaStore = new LocalFileMediaAssetStore(
                    this.scopeDir.resolve("assets"), "/api/knowledge/assets/");
        }
    }
}
