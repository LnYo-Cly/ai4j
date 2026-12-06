package io.github.lnyocly.ai4j.rag.ingestion;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * File-system backed {@link MediaAssetStore} that persists raw asset bytes alongside a JSON sidecar
 * under a configured root directory, deletes cleanly by {@code documentId}, and exposes ONLY safe
 * relative or HTTP preview URLs (never raw local filesystem paths) in {@link RagMediaRef#getUrl()}.
 */
public class LocalFileMediaAssetStore implements MediaAssetStore {

    private static final String META_SUFFIX = ".meta.json";
    private static final String DATA_SUFFIX = ".bin";

    private final Path rootDir;
    private final String urlPrefix;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    public LocalFileMediaAssetStore(Path rootDir) {
        this(rootDir, InMemoryMediaAssetStore.DEFAULT_URL_PREFIX);
    }

    public LocalFileMediaAssetStore(File rootDir) {
        this(rootDir == null ? null : rootDir.toPath(), InMemoryMediaAssetStore.DEFAULT_URL_PREFIX);
    }

    public LocalFileMediaAssetStore(File rootDir, String urlPrefix) {
        this(rootDir == null ? null : rootDir.toPath(), urlPrefix);
    }

    public LocalFileMediaAssetStore(Path rootDir, String urlPrefix) {
        if (rootDir == null) {
            throw new IllegalArgumentException("rootDir is required");
        }
        this.rootDir = rootDir.toAbsolutePath().normalize();
        this.urlPrefix = InMemoryMediaAssetStore.normalizeUrlPrefix(urlPrefix);
    }

    @Override
    public RagMediaRef save(MediaAsset asset) throws IOException {
        if (asset == null) {
            throw new IllegalArgumentException("asset is required");
        }
        String assetId = isBlank(asset.getAssetId())
                ? UUID.randomUUID().toString()
                : asset.getAssetId().trim();
        String storageKey = toStorageKey(assetId);
        Path dataPath = safeResolve(storageKey + DATA_SUFFIX);
        Path metaPath = safeResolve(storageKey + META_SUFFIX);

        byte[] bytes = asset.getBytes();
        AssetSidecar sidecar = AssetSidecar.builder()
                .assetId(assetId)
                .dataset(isBlank(asset.getDataset()) ? null : asset.getDataset().trim())
                .documentId(asset.getDocumentId())
                .fileName(asset.getFileName())
                .kind(isBlank(asset.getKind()) ? "image" : asset.getKind())
                .mimeType(asset.getMimeType())
                .originalRef(asset.getOriginalRef())
                .caption(asset.getCaption())
                .visualDescription(asset.getVisualDescription())
                .pageNumber(asset.getPageNumber())
                .bbox(asset.getBbox())
                .build();
        String sidecarJson = JsonCodec.toJson(sidecar);

        lock.writeLock().lock();
        try {
            Files.createDirectories(rootDir);
            LocalFileStoreSupport.atomicWriteBytes(dataPath, bytes == null ? new byte[0] : bytes);
            LocalFileStoreSupport.atomicWriteUtf8(metaPath, sidecarJson);
        } finally {
            lock.writeLock().unlock();
        }
        return toMediaRef(sidecar);
    }

    @Override
    public MediaAsset load(String assetId) throws IOException {
        if (isBlank(assetId)) {
            return null;
        }
        String storageKey = toStorageKey(assetId.trim());
        lock.readLock().lock();
        try {
            if (!Files.isDirectory(rootDir)) {
                return null;
            }
            Path metaPath = safeResolve(storageKey + META_SUFFIX);
            if (!Files.isRegularFile(metaPath)) {
                return null;
            }
            AssetSidecar sidecar = readSidecar(metaPath);
            if (sidecar == null) {
                return null;
            }
            Path dataPath = safeResolve(storageKey + DATA_SUFFIX);
            byte[] bytes = Files.isRegularFile(dataPath) ? Files.readAllBytes(dataPath) : new byte[0];
            return MediaAsset.builder()
                    .assetId(sidecar.getAssetId())
                    .dataset(sidecar.getDataset())
                    .documentId(sidecar.getDocumentId())
                    .fileName(sidecar.getFileName())
                    .kind(isBlank(sidecar.getKind()) ? "image" : sidecar.getKind())
                    .mimeType(sidecar.getMimeType())
                    .bytes(bytes)
                    .originalRef(sidecar.getOriginalRef())
                    .caption(sidecar.getCaption())
                    .visualDescription(sidecar.getVisualDescription())
                    .pageNumber(sidecar.getPageNumber())
                    .bbox(sidecar.getBbox())
                    .build();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<RagMediaRef> listByDocument(String documentId) throws IOException {
        return listByDocument(null, documentId);
    }

    @Override
    public List<RagMediaRef> listByDocument(String dataset, String documentId) throws IOException {
        if (isBlank(documentId)) {
            return Collections.emptyList();
        }
        String targetDocId = documentId.trim();
        String targetDataset = isBlank(dataset) ? null : dataset.trim();
        List<RagMediaRef> refs = new ArrayList<RagMediaRef>();
        lock.readLock().lock();
        try {
            if (!Files.isDirectory(rootDir)) {
                return Collections.emptyList();
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(rootDir, "*" + META_SUFFIX)) {
                for (Path metaPath : stream) {
                    AssetSidecar sidecar = readSidecar(metaPath);
                    if (sidecar != null && targetDocId.equals(sidecar.getDocumentId())
                            && matchesDataset(sidecar, targetDataset)) {
                        refs.add(toMediaRef(sidecar));
                    }
                }
            }
        } finally {
            lock.readLock().unlock();
        }
        Collections.sort(refs, new Comparator<RagMediaRef>() {
            @Override
            public int compare(RagMediaRef a, RagMediaRef b) {
                Integer pageA = a.getPageNumber();
                Integer pageB = b.getPageNumber();
                if (pageA != null && pageB != null) {
                    int cmp = Integer.compare(pageA.intValue(), pageB.intValue());
                    if (cmp != 0) {
                        return cmp;
                    }
                } else if (pageA != null) {
                    return -1;
                } else if (pageB != null) {
                    return 1;
                }
                String idA = a.getAssetId() == null ? "" : a.getAssetId();
                String idB = b.getAssetId() == null ? "" : b.getAssetId();
                return idA.compareTo(idB);
            }
        });
        return refs;
    }

    @Override
    public boolean deleteByDocument(String documentId) throws IOException {
        return deleteByDocument(null, documentId);
    }

    @Override
    public boolean deleteByDocument(String dataset, String documentId) throws IOException {
        if (isBlank(documentId)) {
            return false;
        }
        String targetDocId = documentId.trim();
        String targetDataset = isBlank(dataset) ? null : dataset.trim();
        lock.writeLock().lock();
        try {
            if (!Files.isDirectory(rootDir)) {
                return false;
            }
            List<Path> metasToDelete = new ArrayList<Path>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(rootDir, "*" + META_SUFFIX)) {
                for (Path metaPath : stream) {
                    AssetSidecar sidecar = readSidecar(metaPath);
                    if (sidecar != null && targetDocId.equals(sidecar.getDocumentId())
                            && matchesDataset(sidecar, targetDataset)) {
                        metasToDelete.add(metaPath);
                    }
                }
            }
            boolean deletedAny = false;
            for (Path metaPath : metasToDelete) {
                Path fileNamePath = metaPath.getFileName();
                if (fileNamePath != null) {
                    String metaName = fileNamePath.toString();
                    if (metaName.endsWith(META_SUFFIX)) {
                        String prefix = metaName.substring(0, metaName.length() - META_SUFFIX.length());
                        Path dataPath = safeResolve(prefix + DATA_SUFFIX);
                        if (Files.deleteIfExists(dataPath)) {
                            deletedAny = true;
                        }
                    }
                }
                if (Files.deleteIfExists(metaPath)) {
                    deletedAny = true;
                }
            }
            return deletedAny;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public boolean deleteByIds(List<String> assetIds) throws IOException {
        if (assetIds == null || assetIds.isEmpty()) {
            return false;
        }
        lock.writeLock().lock();
        try {
            if (!Files.isDirectory(rootDir)) {
                return false;
            }
            boolean deletedAny = false;
            for (String rawId : assetIds) {
                if (isBlank(rawId)) {
                    continue;
                }
                String storageKey = toStorageKey(rawId.trim());
                Path dataPath = safeResolve(storageKey + DATA_SUFFIX);
                Path metaPath = safeResolve(storageKey + META_SUFFIX);
                if (Files.deleteIfExists(dataPath)) {
                    deletedAny = true;
                }
                if (Files.deleteIfExists(metaPath)) {
                    deletedAny = true;
                }
            }
            return deletedAny;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Atomically replaces all media assets belonging to {@code datasetId} with those built
     * in {@code sourceStore} for the same dataset.
     */
    public void replaceDatasetFrom(String datasetId, LocalFileMediaAssetStore sourceStore) throws IOException {
        replaceDatasetFrom(datasetId, sourceStore, datasetId);
    }

    /**
     * Atomically replaces all media assets belonging to {@code targetDatasetId} with those built
     * in {@code sourceStore} under {@code sourceDatasetId}. Assets belonging to other datasets
     * in this store remain completely untouched. If {@code sourceStore} has no directory or 0
     * assets for {@code sourceDatasetId}, stale assets for {@code targetDatasetId} are removed.
     */
    public void replaceDatasetFrom(String targetDatasetId,
                                   LocalFileMediaAssetStore sourceStore,
                                   String sourceDatasetId) throws IOException {
        if (sourceStore == null) {
            throw new IllegalArgumentException("sourceStore is required");
        }
        String normalizedTarget = LocalFileStoreSupport.validateSafeIdentifier("targetDatasetId", targetDatasetId);
        String normalizedSource = LocalFileStoreSupport.validateSafeIdentifier("sourceDatasetId", sourceDatasetId);
        if (sourceStore == this && normalizedTarget.equals(normalizedSource)) {
            return;
        }

        // Phase 1: read & validate all source assets before acquiring live write lock.
        List<StagedAsset> staged = new ArrayList<StagedAsset>();
        sourceStore.lock.readLock().lock();
        try {
            if (Files.isDirectory(sourceStore.rootDir)) {
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(sourceStore.rootDir, "*" + META_SUFFIX)) {
                    for (Path metaPath : stream) {
                        AssetSidecar sidecar = sourceStore.readSidecar(metaPath);
                        if (sidecar == null || isBlank(sidecar.getAssetId())) {
                            continue;
                        }
                        String actualDataset = isBlank(sidecar.getDataset()) ? null : sidecar.getDataset().trim();
                        if (!normalizedSource.equals(actualDataset)) {
                            continue;
                        }
                        String storageKey = toStorageKey(sidecar.getAssetId().trim());
                        Path dataPath = sourceStore.safeResolve(storageKey + DATA_SUFFIX);
                        byte[] bytes = Files.isRegularFile(dataPath) ? Files.readAllBytes(dataPath) : new byte[0];
                        AssetSidecar rebound = AssetSidecar.builder()
                                .assetId(sidecar.getAssetId().trim())
                                .dataset(normalizedTarget)
                                .documentId(sidecar.getDocumentId())
                                .fileName(sidecar.getFileName())
                                .kind(isBlank(sidecar.getKind()) ? "image" : sidecar.getKind())
                                .mimeType(sidecar.getMimeType())
                                .originalRef(sidecar.getOriginalRef())
                                .caption(sidecar.getCaption())
                                .visualDescription(sidecar.getVisualDescription())
                                .pageNumber(sidecar.getPageNumber())
                                .bbox(sidecar.getBbox())
                                .build();
                        staged.add(new StagedAsset(storageKey, rebound, bytes));
                    }
                }
            }
        } finally {
            sourceStore.lock.readLock().unlock();
        }

        // Phase 2: atomically stage/replace live files, then prune stale keys for targetDatasetId only.
        lock.writeLock().lock();
        try {
            Set<String> oldTargetKeys = new LinkedHashSet<String>();
            if (Files.isDirectory(rootDir)) {
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(rootDir, "*" + META_SUFFIX)) {
                    for (Path metaPath : stream) {
                        AssetSidecar existing = readSidecar(metaPath);
                        if (existing == null) {
                            continue;
                        }
                        String existingDs = isBlank(existing.getDataset()) ? null : existing.getDataset().trim();
                        if (normalizedTarget.equals(existingDs)) {
                            Path fileNamePath = metaPath.getFileName();
                            if (fileNamePath != null) {
                                String metaName = fileNamePath.toString();
                                if (metaName.endsWith(META_SUFFIX)) {
                                    oldTargetKeys.add(metaName.substring(0, metaName.length() - META_SUFFIX.length()));
                                }
                            }
                        }
                    }
                }
            }

            if (!staged.isEmpty()) {
                Files.createDirectories(rootDir);
            }
            Set<String> newKeys = new LinkedHashSet<String>();
            List<String> addedNewKeys = new ArrayList<String>();
            try {
                for (StagedAsset item : staged) {
                    Path dataPath = safeResolve(item.storageKey + DATA_SUFFIX);
                    Path metaPath = safeResolve(item.storageKey + META_SUFFIX);
                    if (!oldTargetKeys.contains(item.storageKey)) {
                        addedNewKeys.add(item.storageKey);
                    }
                    LocalFileStoreSupport.atomicWriteBytes(dataPath, item.bytes);
                    LocalFileStoreSupport.atomicWriteUtf8(metaPath, JsonCodec.toJson(item.sidecar));
                    newKeys.add(item.storageKey);
                }
            } catch (IOException writeFailure) {
                for (String key : addedNewKeys) {
                    LocalFileStoreSupport.deleteQuietly(safeResolve(key + META_SUFFIX));
                    LocalFileStoreSupport.deleteQuietly(safeResolve(key + DATA_SUFFIX));
                }
                throw writeFailure;
            }

            for (String staleKey : oldTargetKeys) {
                if (!newKeys.contains(staleKey)) {
                    Files.deleteIfExists(safeResolve(staleKey + META_SUFFIX));
                    Files.deleteIfExists(safeResolve(staleKey + DATA_SUFFIX));
                }
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    private static final class StagedAsset {
        final String storageKey;
        final AssetSidecar sidecar;
        final byte[] bytes;

        StagedAsset(String storageKey, AssetSidecar sidecar, byte[] bytes) {
            this.storageKey = storageKey;
            this.sidecar = sidecar;
            this.bytes = bytes;
        }
    }

    private static boolean matchesDataset(AssetSidecar sidecar, String targetDataset) {
        if (targetDataset == null) {
            return true;
        }
        String actual = isBlank(sidecar.getDataset()) ? null : sidecar.getDataset().trim();
        return actual == null || targetDataset.equals(actual);
    }

    @Override
    public String resolveUrl(String assetId) {
        if (isBlank(assetId)) {
            return null;
        }
        return urlPrefix + InMemoryMediaAssetStore.encodeUrlSegment(assetId.trim());
    }

    public Path getRootDir() {
        return rootDir;
    }

    public String getUrlPrefix() {
        return urlPrefix;
    }

    private AssetSidecar readSidecar(Path metaPath) throws IOException {
        String json = new String(Files.readAllBytes(metaPath), StandardCharsets.UTF_8);
        if (json.trim().isEmpty()) {
            return null;
        }
        return JsonCodec.fromJson(json, AssetSidecar.class);
    }

    private RagMediaRef toMediaRef(AssetSidecar sidecar) {
        return RagMediaRef.builder()
                .assetId(sidecar.getAssetId())
                .kind(isBlank(sidecar.getKind()) ? "image" : sidecar.getKind())
                .url(resolveUrl(sidecar.getAssetId()))
                .mimeType(sidecar.getMimeType())
                .caption(sidecar.getCaption())
                .visualDescription(sidecar.getVisualDescription())
                .pageNumber(sidecar.getPageNumber())
                .bbox(sidecar.getBbox())
                .build();
    }

    private Path safeResolve(String fileName) {
        Path resolved = rootDir.resolve(fileName).normalize();
        if (!resolved.startsWith(rootDir)) {
            throw new IllegalArgumentException("Invalid asset path outside rootDir");
        }
        return resolved;
    }

    private static String toStorageKey(String assetId) {
        if (assetId.matches("[A-Za-z0-9._-]{1,120}") && !assetId.contains("..")) {
            return assetId;
        }
        return "asset_" + sha256Hex(assetId);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                String hex = Integer.toHexString(b & 0xff);
                if (hex.length() == 1) {
                    sb.append('0');
                }
                sb.append(hex);
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    static class AssetSidecar {
        private String assetId;
        private String dataset;
        private String documentId;
        private String fileName;
        private String kind;
        private String mimeType;
        private String originalRef;
        private String caption;
        private String visualDescription;
        private Integer pageNumber;
        private RagBoundingBox bbox;
    }
}
