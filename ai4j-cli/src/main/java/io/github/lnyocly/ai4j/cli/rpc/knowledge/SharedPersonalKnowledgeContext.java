package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Daemon-level shared container for {@code PERSONAL} scope knowledge storage, in-memory registry
 * partition, machine-local remote credentials store, and per-dataset concurrency locks.
 *
 * <p>Injected by {@code Ai4jHttpDaemonServer} into every workspace's {@code TuiBridgeService} so
 * multiple workspaces sharing a single JVM daemon never maintain diverging {@code personal/}
 * caches or clobber each other's {@code personal/registry.json}.</p>
 */
public final class SharedPersonalKnowledgeContext {

    private static final TypeReference<LinkedHashMap<String, KnowledgeDatasetModels.DatasetRecord>> REGISTRY_TYPE =
            new TypeReference<LinkedHashMap<String, KnowledgeDatasetModels.DatasetRecord>>() {
            };

    public static final Set<String> RESERVED_DATASET_IDS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "personal", "workspaces", "eval", "sources", "vectors",
                    "lexical", "chunks", "assets", "wiki", "credentials",
                    ".shadow-rebuild", ".", ".."
            ))
    );

    private final Path knowledgeRoot;
    private final KnowledgeStorageContext.ScopeStores personalStores;
    private final WorkspaceKnowledgeManifest.LocalCredentialsStore credentialsStore;
    private final Object registryLock = new Object();
    private final Map<String, KnowledgeDatasetModels.DatasetRecord> personalDatasets =
            new LinkedHashMap<String, KnowledgeDatasetModels.DatasetRecord>();
    private final ConcurrentHashMap<String, ReentrantLock> personalDatasetLocks =
            new ConcurrentHashMap<String, ReentrantLock>();
    private final ConcurrentHashMap<String, ReentrantLock> personalWikiLocks =
            new ConcurrentHashMap<String, ReentrantLock>();
    private final ConcurrentHashMap<String, ReentrantLock> personalWikiCompileLocks =
            new ConcurrentHashMap<String, ReentrantLock>();

    public SharedPersonalKnowledgeContext(Path knowledgeRoot) {
        if (knowledgeRoot == null) {
            throw new IllegalArgumentException("knowledgeRoot is required");
        }
        this.knowledgeRoot = knowledgeRoot.toAbsolutePath().normalize();
        this.personalStores = new KnowledgeStorageContext.ScopeStores(this.knowledgeRoot.resolve("personal"));
        this.credentialsStore = new WorkspaceKnowledgeManifest.LocalCredentialsStore(
                this.knowledgeRoot.resolve("credentials.json"));
        reloadPersonalRegistry();
    }

    public Path getKnowledgeRoot() {
        return knowledgeRoot;
    }

    public KnowledgeStorageContext.ScopeStores getPersonalStores() {
        return personalStores;
    }

    public WorkspaceKnowledgeManifest.LocalCredentialsStore getCredentialsStore() {
        return credentialsStore;
    }

    Object registryLock() {
        return registryLock;
    }

    Map<String, KnowledgeDatasetModels.DatasetRecord> personalDatasetsLocked() {
        return personalDatasets;
    }

    void reloadPersonalRegistry() {
        synchronized (registryLock) {
            personalDatasets.clear();
            loadRegistryFileInto(personalStores.registryFile, personalDatasets);
        }
    }

    void savePersonalRegistryLocked() {
        writeRegistryAtomicallyQuietly(personalStores.registryFile, personalDatasets);
    }

    ReentrantLock personalDatasetLock(String datasetId) {
        return lockForKey(personalDatasetLocks, datasetId);
    }

    ReentrantLock personalWikiLock(String datasetId) {
        return lockForKey(personalWikiLocks, datasetId);
    }

    ReentrantLock personalWikiCompileLock(String datasetId) {
        return lockForKey(personalWikiCompileLocks, datasetId);
    }

    public static String validateDatasetId(String rawDatasetId) {
        if (rawDatasetId == null || rawDatasetId.trim().isEmpty()) {
            throw new IllegalArgumentException("datasetId is required");
        }
        String trimmed = rawDatasetId.trim();
        if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..")
                || trimmed.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid datasetId: " + rawDatasetId);
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (RESERVED_DATASET_IDS.contains(lower)) {
            throw new IllegalArgumentException("Reserved datasetId is not allowed: " + trimmed);
        }
        String safe = KnowledgeStorageContext.safeSegment(trimmed);
        if (RESERVED_DATASET_IDS.contains(safe.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Reserved datasetId is not allowed: " + trimmed);
        }
        return trimmed;
    }

    static boolean isReservedDatasetId(String candidate) {
        if (candidate == null || candidate.trim().isEmpty()) {
            return false;
        }
        String lower = candidate.trim().toLowerCase(Locale.ROOT);
        if (RESERVED_DATASET_IDS.contains(lower)) {
            return true;
        }
        String safe = KnowledgeStorageContext.safeSegment(candidate.trim());
        return RESERVED_DATASET_IDS.contains(safe.toLowerCase(Locale.ROOT));
    }

    static void loadRegistryFileInto(Path registryFile, Map<String, KnowledgeDatasetModels.DatasetRecord> target) {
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
                    if (e.getValue() != null && e.getKey() != null && !e.getKey().trim().isEmpty()) {
                        KnowledgeDatasetModels.DatasetRecord rec = e.getValue();
                        rec.id = e.getKey().trim();
                        if (rec.profile == null) {
                            rec.profile = RagPipelineProfile.autoRouting();
                        }
                        if (rec.fileManifest == null) {
                            rec.fileManifest = new LinkedHashMap<String, KnowledgeDatasetModels.FileFingerprint>();
                        }
                        if (rec.sources == null) {
                            rec.sources = new LinkedHashMap<String, KnowledgeDatasetModels.SourceRecord>();
                        }
                        target.put(rec.id, rec);
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    static void writeRegistryAtomicallyQuietly(Path file, Map<String, KnowledgeDatasetModels.DatasetRecord> data) {
        if (file == null) {
            return;
        }
        Path tmp = null;
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path namePath = file.getFileName();
            String baseName = namePath == null ? "registry.json" : namePath.toString();
            tmp = file.resolveSibling("." + baseName + ".tmp-" + UUID.randomUUID().toString().substring(0, 8));
            Files.write(tmp, CliJson.toPrettyJsonBytes(data));
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    static ReentrantLock lockForKey(ConcurrentHashMap<String, ReentrantLock> map, String rawKey) {
        String key = rawKey == null ? "" : rawKey.trim();
        ReentrantLock existing = map.get(key);
        if (existing != null) {
            return existing;
        }
        ReentrantLock created = new ReentrantLock();
        ReentrantLock race = map.putIfAbsent(key, created);
        return race != null ? race : created;
    }
}
